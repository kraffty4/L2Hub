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

	/** Касса работает и у игрока есть строка адены, по которой сверяется исход. */
	public static boolean ready(Player player)
	{
		return PhantomCompat.walletReady() && (player.getAdena() > 0);
	}

	public static boolean adena(Player player, long amount, Entry entry)
	{
		return PhantomCompat.wallet(player, amount, entry::write);
	}
}
