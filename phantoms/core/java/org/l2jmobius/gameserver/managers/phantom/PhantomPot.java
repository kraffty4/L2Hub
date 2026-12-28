// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.function.IntFunction;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: деньги традиций под присмотром базы (docs/PHANTOMS.md, «История мира»). Узкий набор — взять взнос, выплатить, вернуть, — чтобы позже подставить сюда общий «резерв оплаты».
 * <ul>
 * <li>{@link #take}: адена уходит из сумки и встаёт строкой {@code HELD} одной транзакцией. Один плательщик на одно дело платит один раз.</li>
 * <li>{@link #pay} и {@link #refund}: одно решение одним UPDATE — {@code HELD} становится {@code DUE} с получателем. Уже решённое второй раз не решается, поэтому исход у суммы один.</li>
 * <li>{@link #deliver}: {@code DUE} становится {@code DONE} и адена приходит в сумку, тоже одной транзакцией. Получателя нет в мире — строка ждёт.</li>
 * </ul>
 * Сумку и базу вместе меняет {@link PhantomCompat#purse}: где хроника так не умеет, денег у традиций нет.
 */
final class PhantomPot
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPot.class.getName());
	private static final int BATCH = 50;

	/** Запись в базе, которая ложится той же транзакцией, что и адена. */
	@FunctionalInterface
	interface Entry
	{
		void write(Connection con) throws SQLException;
	}

	record Stake(int id, String purpose, int payer, long amount, String state, int heir)
	{
	}

	private PhantomPot()
	{
	}

	/** @return хроника умеет менять сумку и базу одной транзакцией */
	static boolean ready()
	{
		return PhantomCompat.purseReady();
	}

	/**
	 * Взнос. Повторный вызов с тем же делом второй раз не списывает.
	 * @return взнос лежит в банке; {@code false} — не взят, адена на месте
	 * @throws SQLException исход неизвестен: спросить {@link #stakes} позже
	 */
	static boolean take(Player payer, String purpose, long amount) throws SQLException
	{
		if ((amount <= 0) || !ready() || PhantomGuests.is(payer))
		{
			return false;
		}
		if (held(purpose, payer.getObjectId()))
		{
			return true;
		}
		if (payer.isInStoreMode() || (payer.getActiveTradeList() != null))
		{
			return false;
		}
		final boolean taken = PhantomCompat.purse(payer, -amount, con ->
			one(PhantomArchive.update(con, "INSERT INTO l2hub_pot (purpose, payer, amount, state, heir, at) VALUES (?, ?, ?, 'HELD', 0, ?)", purpose, payer.getObjectId(), amount, System.currentTimeMillis())));
		// Отказ мог прийти и после фиксации: сумку тогда перечитают из базы, а взнос уже там.
		return taken || held(purpose, payer.getObjectId());
	}

	private static boolean held(String purpose, int payer) throws SQLException
	{
		return !PhantomArchive.select("SELECT id FROM l2hub_pot WHERE purpose = ? AND payer = ?", rs -> rs.getInt(1), purpose, payer).isEmpty();
	}

	/** Всё нерешённое по этому делу — одному получателю. @return сколько взносов решено этим вызовом */
	static int pay(String purpose, int heir) throws SQLException
	{
		return heir <= 0 ? 0 : PhantomArchive.update("UPDATE l2hub_pot SET state = 'DUE', heir = ? WHERE purpose = ? AND state = 'HELD'", heir, purpose);
	}

	/** Всё нерешённое по этому делу — назад плательщикам. */
	static int refund(String purpose) throws SQLException
	{
		return PhantomArchive.update("UPDATE l2hub_pot SET state = 'DUE', heir = payer WHERE purpose = ? AND state = 'HELD'", purpose);
	}

	static List<Stake> stakes(String purpose) throws SQLException
	{
		return PhantomArchive.select("SELECT id, purpose, payer, amount, state, heir FROM l2hub_pot WHERE purpose = ? ORDER BY id", PhantomPot::read, purpose);
	}

	/** Незакрытое: и лежащее, и ждущее получателя. */
	static List<Stake> open() throws SQLException
	{
		return PhantomArchive.select("SELECT id, purpose, payer, amount, state, heir FROM l2hub_pot WHERE state <> 'DONE' ORDER BY id", PhantomPot::read);
	}

	private static Stake read(java.sql.ResultSet rs) throws SQLException
	{
		return new Stake(rs.getInt("id"), rs.getString("purpose"), rs.getInt("payer"), rs.getLong("amount"), rs.getString("state"), rs.getInt("heir"));
	}

	/** Получатель ушёл насовсем: ещё не выданное — преемнику. */
	static int inherit(int gone, int heir) throws SQLException
	{
		return (heir <= 0) || (heir == gone) ? 0 : PhantomArchive.update("UPDATE l2hub_pot SET heir = ? WHERE state = 'DUE' AND heir = ?", heir, gone);
	}

	/**
	 * Выдать решённое тем, кто в мире. Сорвалось — строка остаётся {@code DUE} до следующего раза.
	 * @param world персонаж по номеру или {@code null}
	 * @return сколько строк выдано
	 */
	static int deliver(IntFunction<Player> world) throws SQLException
	{
		int done = 0;
		if (!ready())
		{
			return done;
		}
		for (Stake stake : PhantomArchive.select("SELECT id, purpose, payer, amount, state, heir FROM l2hub_pot WHERE state = 'DUE' ORDER BY at, id", PhantomPot::read))
		{
			final Player heir = world.apply(stake.heir());
			if ((heir == null) || heir.isInStoreMode() || (heir.getActiveTradeList() != null))
			{
				continue;
			}
			if (PhantomCompat.purse(heir, stake.amount(), con ->
				one(PhantomArchive.update(con, "UPDATE l2hub_pot SET state = 'DONE' WHERE id = ? AND state = 'DUE' AND heir = ?", stake.id(), stake.heir()))))
			{
				LOGGER.info("PhantomPot: " + heir.getName() + " gets " + stake.amount() + " adena (" + stake.purpose() + ").");
				done++;
			}
			if (done >= BATCH)
			{
				break;
			}
		}
		return done;
	}

	/** Выданное давно — в мусор: таблица не растёт. */
	static void sweep(long before) throws SQLException
	{
		PhantomArchive.update("DELETE FROM l2hub_pot WHERE state = 'DONE' AND at < ?", before);
	}

	private static void one(int rows) throws SQLException
	{
		if (rows != 1)
		{
			throw new SQLException("PhantomPot: stake has changed");
		}
	}
}
