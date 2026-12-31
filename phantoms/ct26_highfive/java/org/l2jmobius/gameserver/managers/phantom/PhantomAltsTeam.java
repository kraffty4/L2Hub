// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Hero;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;

/** Состав хранится у позвавшего персонажа. Дата в characters без времени, поэтому сверяем и метку из character_variables. */
final class PhantomAltsTeam
{
	private static final Logger LOGGER = Logger.getLogger(PhantomAltsTeam.class.getName());
	private static final String TEAM = "L2HubAltTeam";
	private static final String STAMP = "L2HubAltId";
	private static final int MAX = 8;

	private PhantomAltsTeam()
	{
	}

	static String key(Hero row)
	{
		return key(row, row.stamp());
	}

	private static String key(Hero row, String stamp)
	{
		// В ссылку попадают только цифры и метка, даже если переменную вручную меняли в базе.
		return row.id() + "@" + row.born() + (stamp.matches("[0-9a-f]{32}") ? "@" + stamp : "");
	}

	private static boolean valid(String key)
	{
		if ((key == null) || (key.length() > 54) || !key.matches("[1-9][0-9]{0,9}@[0-9]{4}-[0-9]{2}-[0-9]{2}(@[0-9a-f]{32})?"))
		{
			return false;
		}
		return Long.parseLong(key.substring(0, key.indexOf('@'))) <= Integer.MAX_VALUE;
	}

	static Set<String> saved(Player player)
	{
		final Set<String> found = new LinkedHashSet<>();
		for (String key : player.getVariables().getString(TEAM, "").split(",", MAX + 1))
		{
			if ((found.size() < MAX) && (key.length() > 21) && valid(key))
			{
				found.add(key);
			}
		}
		return found;
	}

	static String remember(Player player)
	{
		final List<String> keys = new ArrayList<>();
		for (Session session : PhantomAlts.of(player))
		{
			if (!session.lock.tryLock())
			{
				return tr("Сначала дождись, пока герои придут или уйдут.");
			}
			try
			{
				final Player hero = session.hero;
				if ((hero == null) || (PhantomAlts.session(hero) != session) || (session.ending != null) || (session.failSince != 0))
				{
					return tr("Сначала дождись, пока герои придут или уйдут.");
				}
				final String previous = hero.getVariables().getString(STAMP, "");
				String stamp = previous;
				if (!stamp.matches("[0-9a-f]{32}"))
				{
					// Ставим метку только по кнопке «Запомнить». Mobius удаляет её вместе с персонажем.
					stamp = UUID.randomUUID().toString().replace("-", "");
					hero.getVariables().set(STAMP, stamp);
					if (!hero.getVariables().saveNow())
					{
						hero.getVariables().set(STAMP, previous);
						return tr("База не ответила, повтори позже.");
					}
				}
				keys.add(key(session.row, stamp));
			}
			finally
			{
				session.lock.unlock();
			}
		}
		if (keys.isEmpty())
		{
			return tr("С тобой никого нет.");
		}
		final String value = String.join(",", keys);
		final String previous = player.getVariables().getString(TEAM, "");
		if (!value.equals(previous))
		{
			player.getVariables().set(TEAM, value);
			if (!player.getVariables().saveNow())
			{
				player.getVariables().set(TEAM, previous);
				return tr("База не ответила, повтори позже.");
			}
		}
		return tr("Состав сохранён") + " (" + keys.size() + ").";
	}

	/** Команды кнопок однонаправленные. Повтор старой кнопки не вызывает обратного действия. */
	static String dismiss(Player player, String ticket)
	{
		for (Session session : PhantomAlts.of(player))
		{
			if (ticket.equals(session.id + "@" + session.order))
			{
				return PhantomAlts.dismiss(player, session);
			}
		}
		return tr("Список изменился, открой .alts заново.");
	}

	static String call(Player player, String key)
	{
		if (valid(key))
		{
			final int id = Integer.parseInt(key.substring(0, key.indexOf('@')));
			try
			{
				final Hero row = PhantomAlts.byId(id);
				if ((row != null) && key(row).equals(key))
				{
					// Не показываем имя чужого закрытого героя по старой ссылке.
					if (!row.account().equalsIgnoreCase(player.getAccountName()) && !PhantomAlts.rights(PhantomAlts.settings(), row).contains(PhantomAltsModel.Right.SUMMON))
					{
						return tr("Этого героя звать запрещено в настройках мира.");
					}
					final String result = PhantomAlts.summon(player, row.name(), row);
					return row.name() + (result == null ? tr(" с тобой.") : ": " + result);
				}
			}
			catch (SQLException e)
			{
				LOGGER.log(Level.WARNING, "Alts: could not read the saved team.", e);
				return tr("База не ответила, повтори позже.");
			}
		}
		return tr("Этого героя больше нет. Обнови состав в .alts.");
	}

	/** Не заменять уже пришедших и не прекращать попытки из-за одного отказа. */
	static void recall(Player player)
	{
		final Set<String> keys = saved(player);
		if (keys.isEmpty())
		{
			player.sendMessage(tr("Сначала позови героев и запомни состав."));
			return;
		}
		for (String key : keys)
		{
			if (PhantomAlts.of(player).stream().noneMatch(session -> (session.hero != null) && key(session.row, session.hero.getVariables().getString(STAMP, "")).equals(key)))
			{
				player.sendMessage(call(player, key));
			}
		}
	}
}
