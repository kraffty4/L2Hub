// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;

import org.l2jmobius.gameserver.entity.actor.Player;

/** Дверь к кассе для ивентов High Five (docs/PHANTOMS.md, 4.235): адена и запись о выплате одной транзакцией. */
public final class PhantomEventPay
{
	/** Что записать той же транзакцией. */
	@FunctionalInterface
	public interface Entry
	{
		void write(Connection con) throws SQLException;
	}

	private PhantomEventPay()
	{
	}

	/** Касса работает. Пустой кошелёк не помеха: строку адены она создаст сама. */
	public static boolean ready(Player player)
	{
		return PhantomCompat.walletReady();
	}

	public static boolean adena(Player player, long amount, Entry entry)
	{
		return PhantomCompat.wallet(player, amount, entry::write);
	}

	/** Вещь в сумку и запись о плате одной фиксацией. Нестопочные — по одной. */
	public static boolean goods(Player player, int id, long count, Entry entry)
	{
		return PhantomTownLedger.goods(player, id, count, entry::write);
	}
}
