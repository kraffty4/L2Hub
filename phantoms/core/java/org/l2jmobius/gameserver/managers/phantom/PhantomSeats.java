// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;

/**
 * L2Hub: места охотников в мире при пределе {@code HuntersMax} — {@link PhantomSeatModel} поверх таблицы и базы.
 */
final class PhantomSeats
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSeats.class.getName());

	/** План очереди этого мира. */
	private static final String VARIABLE = "L2HubHunterSeats";
	/** Уровень, на котором видна последняя профессия ветки. */
	private static final int LEAF_LEVEL = 85;
	private static final String CREATED = "SELECT char_name FROM characters WHERE account_name=?";

	private PhantomSeats()
	{
	}

	/**
	 * @param hunters таблица охотников
	 * @return место каждого, в порядке таблицы; база не ответила — места по таблице, план не пишется
	 */
	static int[] order(List<PhantomTemplate> hunters)
	{
		final List<PhantomSeatModel.Row> rows = new ArrayList<>(hunters.size());
		for (PhantomTemplate template : hunters)
		{
			rows.add(new PhantomSeatModel.Row(String.valueOf(template.getClassId(LEAF_LEVEL)), template.getStartLevel() > 0, template.isReserve()));
		}

		final Set<String> names = new HashSet<>();
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(CREATED))
		{
			ps.setString(1, PhantomsConfig.PHANTOM_ACCOUNT);
			try (ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					names.add(rs.getString("char_name").toLowerCase());
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomSeats.class.getSimpleName() + ": could not read the hunters of this world, seats go by the table.", e);
			return PhantomSeatModel.order(rows, new PhantomSeatModel.Plan(rows.size(), rows.size()));
		}

		final boolean[] created = new boolean[rows.size()];
		boolean any = false;
		for (int i = 0; i < created.length; i++)
		{
			created[i] = names.contains(hunters.get(i).getName().toLowerCase());
			any |= created[i];
		}
		// Охотников в базе нет — мир начат заново, прежний план не про него.
		PhantomSeatModel.Plan plan = any ? PhantomSeatModel.parse(GlobalVariablesManager.getInstance().getString(VARIABLE, null), rows.size()) : null;
		if (plan == null)
		{
			plan = PhantomSeatModel.first(rows, created);
			GlobalVariablesManager.getInstance().set(VARIABLE, plan.encode());
			PhantomGlobals.save(VARIABLE);
		}
		return PhantomSeatModel.order(rows, plan);
	}
}
