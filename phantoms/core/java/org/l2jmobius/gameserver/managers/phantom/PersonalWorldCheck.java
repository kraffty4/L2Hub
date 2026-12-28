// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;

/**
 * L2Hub: кто в базе стоит за номерами из файлов личной пачки (data/L2HubPersonal*.properties, data/L2HubSavedPersonalParties.properties). Файлы живут отдельно от базы: после отката бэкапа, вайпа или смены базы номера в них чужие (docs/PHANTOMS.md, раздел 4.144).
 */
final class PersonalWorldCheck
{
	private static final Logger LOGGER = Logger.getLogger(PersonalWorldCheck.class.getName());

	private static final String CHARACTER = "SELECT char_name, account_name FROM characters WHERE charId=?";
	private static final String HOLDER = "SELECT charId, account_name FROM characters WHERE char_name=?";

	record Row(String name, String account)
	{
		boolean phantom()
		{
			return PhantomsConfig.PHANTOM_ACCOUNT.equalsIgnoreCase(account);
		}
	}

	/** Чьё имя: номер персонажа и свой ли он, на аккаунте фантомов. */
	record Holder(int id, boolean phantom)
	{
	}

	private PersonalWorldCheck()
	{
	}

	/**
	 * @param names имена
	 * @return кто их носит, по имени в нижнем регистре; {@code null} — база не ответила: «свободно» тогда утверждать нельзя
	 */
	static Map<String, Holder> holders(Collection<String> names)
	{
		final Map<String, Holder> result = new HashMap<>();
		if (names.isEmpty())
		{
			return result;
		}
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(HOLDER))
		{
			for (String name : names)
			{
				ps.setString(1, name);
				try (ResultSet rs = ps.executeQuery())
				{
					if (rs.next())
					{
						result.put(name.toLowerCase(Locale.ROOT), new Holder(rs.getInt("charId"), PhantomsConfig.PHANTOM_ACCOUNT.equalsIgnoreCase(rs.getString("account_name"))));
					}
				}
			}
			return result;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PersonalWorldCheck.class.getSimpleName() + ": Could not check who holds companion names, they are used as is.", e);
			return null;
		}
	}

	/**
	 * @param name имя
	 * @return его носит персонаж игрока; база не ответила — {@code false}
	 */
	static boolean heldByPlayer(String name)
	{
		final Map<String, Holder> holders = holders(Set.of(name));
		final Holder holder = holders == null ? null : holders.get(name.toLowerCase(Locale.ROOT));
		return (holder != null) && !holder.phantom();
	}

	/**
	 * @param ids номера персонажей
	 * @return найденные персонажи по номеру; {@code null} — база не ответила: «нет в базе» тогда утверждать нельзя
	 */
	static Map<Integer, Row> read(Collection<Integer> ids)
	{
		final Map<Integer, Row> result = new HashMap<>();
		if (ids.isEmpty())
		{
			return result;
		}
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(CHARACTER))
		{
			for (int id : ids)
			{
				ps.setInt(1, id);
				try (ResultSet rs = ps.executeQuery())
				{
					if (rs.next())
					{
						result.put(id, new Row(rs.getString("char_name"), rs.getString("account_name")));
					}
				}
			}
			return result;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PersonalWorldCheck.class.getSimpleName() + ": Could not check stored character numbers, files are used as is.", e);
			return null;
		}
	}

	/**
	 * @param owners номера игроков, хозяев помощников
	 * @return те, кого в базе нет, и те, чей номер достался фантому; база не ответила — никого
	 */
	static Set<Integer> absentPlayers(Collection<Integer> owners)
	{
		final Map<Integer, Row> world = read(owners);
		final Set<Integer> result = new HashSet<>();
		if (world != null)
		{
			for (int owner : owners)
			{
				final Row row = world.get(owner);
				if ((row == null) || row.phantom())
				{
					result.add(owner);
				}
			}
		}
		return result;
	}
}
