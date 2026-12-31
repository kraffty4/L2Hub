// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Action;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.Snapshot;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.Totals;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/**
 * Проводка жреца в той же транзакции, что и вещи у PhantomTownLedger.
 * Изменение счёта в памяти только после фиксации. При потере ответа читаем строку
 * под замком до следующего сохранения или смены периода. Вещи повторно не выдаём.
 */
public final class PhantomSealBook implements PhantomTownLedger.Credit
{
	private static final Logger LOG = Logger.getLogger(PhantomSealBook.class.getName());
	private static final String LOCK = "SELECT cabal,seal,blue_stones,green_stones,red_stones,ancient_adena_amount,contribution_score " +
		"FROM seven_signs WHERE charId=? FOR UPDATE WAIT 2";
	private static final String WRITE = "UPDATE seven_signs SET cabal=?,seal=?,blue_stones=?,green_stones=?,red_stones=?," +
		"ancient_adena_amount=?,contribution_score=? WHERE charId=?";

	/** Защищено монитором SevenSigns. Только один неопределённый исход на всю таблицу соревнования. */
	private static PhantomSealBook _waiting;
	private static final long RETRY_NANOS = 3000000000L;
	private static long _checkAt;

	private final PhantomSealCounter.Desk _desk;
	private final Snapshot _before;
	private final Step _step;
	private final Row _after;
	private final long _score;
	private Row _stored;
	private boolean _written;

	private record Row(String cabal, int seal, long blue, long green, long red, long owed, long points)
	{
		static Row of(Step step, Totals values)
		{
			final var stones = values.deposited();
			return new Row(SevenSigns.getCabalShortName(step.visit().cabal()), step.visit().seal(),
				stones.blue(), stones.green(), stones.red(), values.wallet().owed(), values.wallet().score());
		}
	}

	PhantomSealBook(PhantomSealCounter.Desk desk, Snapshot before, Step step, Totals after)
	{
		_desk = desk;
		_before = before;
		_step = step;
		_after = Row.of(step, after);
		_score = after.side();
	}

	private int owner()
	{
		return _step.visit().player();
	}

	private static void check(boolean condition) throws SQLException
	{
		if (!condition)
		{
			throw new SQLException("PhantomSealBook: данные у жреца изменились");
		}
	}

	private Row lock(Connection con) throws SQLException
	{
		try (var stmt = con.prepareStatement(LOCK))
		{
			stmt.setInt(1, owner());
			stmt.setQueryTimeout(2);
			try (var rs = stmt.executeQuery())
			{
				check(rs.next());
				return new Row(rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7));
			}
		}
	}

	private static void transactional(Connection con) throws SQLException
	{
		// Старые установленные таблицы могли остаться MyISAM.
		try (var stmt = con.prepareStatement("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() " +
			"AND TABLE_NAME IN ('items','seven_signs','seven_signs_status') AND ENGINE='InnoDB'"))
		{
			stmt.setQueryTimeout(2);
			try (var rs = stmt.executeQuery())
			{
				check(rs.next() && (rs.getInt(1) == 3));
			}
		}
	}

	@Override
	public void write(Connection con) throws SQLException
	{
		check(Thread.holdsLock(SevenSigns.getInstance()) && !_written && (_waiting == null) && _before.equals(_desk.read()));
		if (_step.action() == Action.EXCHANGE)
		{
			// Обмен остатков ничего не меняет в отложенной выплате. Обе стопки уже в этой транзакции.
			return;
		}
		transactional(con);
		_stored = lock(con);
		// При отложенной записи старая строка может быть от прошлой недели. Восстановлению
		// нужны два отличимых исхода. Свою запись считаем по действующему счёту сервера.
		check(!_stored.equals(_after));
		try (var stmt = con.prepareStatement(WRITE))
		{
			stmt.setString(1, _after.cabal());
			stmt.setInt(2, _after.seal());
			stmt.setInt(3, Math.toIntExact(_after.blue()));
			stmt.setInt(4, Math.toIntExact(_after.green()));
			stmt.setInt(5, Math.toIntExact(_after.red()));
			stmt.setLong(6, _after.owed());
			stmt.setLong(7, _after.points());
			stmt.setInt(8, owner());
			check(stmt.executeUpdate() == 1);
		}
		check(_after.equals(lock(con)));
		if (_step.action() == Action.CONTRIBUTE)
		{
			// В SevenSigns счёт стороны пока double. Не вносим величину, которую он округлит.
			check((_score >= 0) && (_score < (1L << 53)));
			final String column = _step.visit().cabal() == SevenSigns.CABAL_DAWN ? "dawn_stone_score" : "dusk_stone_score";
			try (var stmt = con.prepareStatement("UPDATE seven_signs_status SET " + column +
				"=? WHERE id=0 AND current_cycle=? AND active_period=?"))
			{
				stmt.setLong(1, _score);
				stmt.setInt(2, _step.visit().cycle());
				stmt.setInt(3, _step.visit().period());
				check(stmt.executeUpdate() == 1);
			}
		}
		_written = true;
	}

	/** Вызов под тем же монитором, что и проверка клиента перед списанием. */
	boolean finish(boolean paid, boolean blocked)
	{
		if (!_written)
		{
			return paid && (_step.action() == Action.EXCHANGE);
		}
		if (paid)
		{
			return reconcile(SevenSigns.getInstance());
		}
		if (blocked)
		{
			_waiting = this;
			_checkAt = 0;
			ready(SevenSigns.getInstance(), owner());
		}
		return false;
	}

	/** Можно повторять после исключения и до изменения полей, и после него. */
	private boolean reconcile(SevenSigns signs)
	{
		// При немедленном сохранении Mobius из addPlayerStoneContrib снова вызовет ready().
		// Пока держим монитор, никакой другой поток сюда не войдёт.
		_waiting = null;
		boolean done = false;
		try
		{
			final var visit = _step.visit();
			final var stones = signs.getStoneDeposit(owner());
			if ((stones != null) && (signs.getCurrentCycle() == visit.cycle()) && (signs.getCurrentPeriod() == visit.period()))
			{
				final Row current = new Row(SevenSigns.getCabalShortName(signs.getPlayerCabal(owner())), signs.getPlayerSeal(owner()),
					stones.blue(), stones.green(), stones.red(), signs.getPlayerAdenaCollect(owner()), signs.getPlayerContribScore(owner()));
				// Общий счёт мог вырасти за счёт других игроков. Добавляем только свой вклад.
				// При отложенной записи сравниваем с прежней памятью, а не со старой строкой из БД.
				done = current.equals(_after) || (current.equals(Row.of(_step, _before.totals())) && mirror(signs));
			}
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomSealBook: cannot restore account, owner=" + owner(), e);
		}
		finally
		{
			if (!done)
			{
				_waiting = this;
				_checkAt = System.nanoTime() + RETRY_NANOS;
			}
		}
		return done;
	}

	private boolean mirror(SevenSigns signs)
	{
		final var give = _step.give();
		if (_step.action() == Action.CONTRIBUTE)
		{
			return signs.addPlayerStoneContrib(owner(), give.blue(), give.green(), give.red()) == give.score();
		}
		return signs.getAncientAdenaReward(owner(), true) == _step.before().owed();
	}

	/**
	 * Сохранение другой личной строки не задерживаем. Для общей суммы или этой строки
	 * сначала дожидаемся снятия блокировки с затронутой записи. Просмотр сюда не заходит.
	 */
	public static boolean ready(SevenSigns signs, int player)
	{
		if (!Thread.holdsLock(signs))
		{
			throw new IllegalStateException("Нет блокировки счёта Семи Печатей");
		}
		final var pending = _waiting;
		if ((pending == null) || ((player != 0) && (player != pending.owner())))
		{
			return true;
		}
		final long now = System.nanoTime();
		if ((_checkAt != 0) && (now - _checkAt < 0))
		{
			return false;
		}
		_checkAt = now + RETRY_NANOS;
		final Row actual;
		try (var timeout = new DatabaseFactoryWait(true);
			Connection con = DatabaseFactory.getConnection())
		{
			con.setNetworkTimeout(Runnable::run, 3500);
			con.setAutoCommit(false);
			try
			{
				actual = pending.lock(con);
				check(actual.equals(pending._stored) || actual.equals(pending._after));
			}
			finally
			{
				con.rollback();
			}
		}
		catch (SQLException | RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomSealBook: awaiting database, owner=" + pending.owner(), e);
			return false;
		}
		if (actual.equals(pending._after) && !pending.reconcile(signs))
		{
			return false;
		}
		_waiting = null;
		LOG.info("PhantomSealBook: reconciled owner=" + pending.owner() + ", committed=" + actual.equals(pending._after));
		return true;
	}
}
