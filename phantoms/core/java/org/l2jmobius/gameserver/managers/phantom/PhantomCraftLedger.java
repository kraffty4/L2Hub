// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * Заказ гному (4.162). У персонажа хранится только последний заказ. Все изменения — штатными методами
 * Mobius, через SQL только сверяем результат: storeMe у переменных бывает отложенным, а updateDatabase
 * у вещи может записать ошибку в лог и вернуться без исключения.
 */
final class PhantomCraftLedger
{
	private static final String KEY = "L2HubLeatherOrder1";

	private PhantomCraftLedger()
	{
	}

	static String read(Player owner)
	{
		return owner.getVariables().getString(KEY, "");
	}

	/** Перед каждым необратимым действием и после него. При расхождении вызывающий прекращает обработку. */
	static void save(Player owner, String before, String after) throws SQLException
	{
		if (!before.equals(read(owner)) || !before.equals(saved(owner)))
		{
			throw new SQLException("stale order");
		}
		owner.getVariables().set(KEY, after);
		owner.getVariables().saveNow();
		if (!after.equals(saved(owner)))
		{
			throw new SQLException("order not saved");
		}
	}

	private static String saved(Player owner) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT val FROM character_variables WHERE charId=? AND var=?"))
		{
			ps.setInt(1, owner.getObjectId());
			ps.setString(2, KEY);
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getString(1) : "";
			}
		}
	}

	/** В этом заказе все три предмета складываются в стопки: адена, шкуры и кожа. */
	static void verify(Player owner, int itemId, long expected) throws SQLException
	{
		final Item item = owner.getInventory().getItemByItemId(itemId);
		if ((item == null ? 0 : item.getCount()) != expected)
		{
			throw new SQLException("inventory mismatch");
		}
		if (item != null)
		{
			item.updateDatabase(true);
		}
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT COALESCE(SUM(count),0) FROM items WHERE owner_id=? AND item_id=? AND loc='INVENTORY'"))
		{
			ps.setInt(1, owner.getObjectId());
			ps.setInt(2, itemId);
			try (ResultSet rs = ps.executeQuery())
			{
				if (!rs.next() || (rs.getLong(1) != expected))
				{
					throw new SQLException("inventory not saved");
				}
			}
		}
	}
}
