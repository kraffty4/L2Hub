// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;

/**
 * Плата нанятым защитникам города. До исхода лежит в общей кассе ({@link PhantomEscrow}, docs/PHANTOMS.md, раздел 4.190): отстоял или пал — заработал, дозор сорвался — деньги нанимателю.<br>
 * В памяти только исход каждого дозора. Перезапуск его забывает, и проход возвращает все открытые сделки: дозор разошёлся вместе с сервером.
 */
final class PhantomHordePay
{
	static final String KIND = "horde";

	enum End
	{
		WATCH,
		EARNED,
		BACK
	}

	private static final long TERM = 365 * 86400000L;
	private static final long GAP = 5000;
	private static final long WAIT = 30000;
	private static final Map<Integer, End> WATCH = new ConcurrentHashMap<>();
	private static final AtomicBoolean WORKING = new AtomicBoolean();
	/** Есть что закрыть. После старта — всегда: сделки могли остаться, даже если орду выключили. */
	private static volatile boolean _todo = true;
	private static volatile long _next;

	private PhantomHordePay()
	{
	}

	static void start()
	{
		PhantomEscrow.voice(KIND, paid -> paid.back() ? (PhantomSpeech.en() ? "The watch was interrupted. Your guard fee is back: " + paid.amount() + " adena." : "Дозор прерван. Плата за защитника вернулась: " + paid.amount() + " аден.")
			: (PhantomSpeech.en() ? "Earned on the watch: " : "Заработано в дозоре: ") + paid.amount() + (PhantomSpeech.en() ? " adena." : " аден."));
	}

	/**
	 * Только из рабочего потока и не держа замков орды и игроков.
	 * @return плата снята и лежит в кассе; иначе у нанимателя всё осталось или вернётся проходом
	 */
	static boolean take(Player buyer, Player guard, long fee) throws SQLException
	{
		synchronized (PhantomEscrow.DESK)
		{
			PhantomEscrow.create();
			final long now = System.currentTimeMillis();
			final int id = guard.getObjectId();
			boolean held = false;
			try
			{
				// Прошлая сделка с этим защитником ещё не закрыта: сначала её исход.
				close(now);
				WATCH.put(id, End.WATCH);
				held = PhantomEscrow.hold(buyer, fee, KIND, id, guard.getName(), now + TERM, now);
			}
			finally
			{
				if (!held)
				{
					WATCH.remove(id, End.WATCH);
					_todo = true; // ответ базы мог потеряться: если взнос записан, проход его вернёт
				}
			}
			return held;
		}
	}

	/** Дозор этого защитника кончен. Денег здесь не касаемся: их разносит проход. */
	static void end(int guard, boolean earned)
	{
		if (WATCH.replace(guard, End.WATCH, earned ? End.EARNED : End.BACK))
		{
			_todo = true;
		}
	}

	static void tick(long now)
	{
		if (!_todo || (now < _next) || !WORKING.compareAndSet(false, true))
		{
			return;
		}
		_next = now + GAP;
		ThreadPool.execute(() ->
		{
			try
			{
				synchronized (PhantomEscrow.DESK)
				{
					if (!PhantomEscrow.supported() || !PhantomEscrow.exists())
					{
						_todo = false;
						return;
					}
					close(System.currentTimeMillis());
				}
			}
			catch (SQLException | RuntimeException e)
			{
				_todo = true;
				PhantomEscrow.warn("horde", e);
			}
			finally
			{
				WORKING.set(false);
			}
		});
	}

	/** Сделка закрывается одной транзакцией, поэтому обрыв посередине ничего не удваивает: следующий проход прочитает базу и продолжит. */
	private static void close(long now) throws SQLException
	{
		_todo = false;
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			final End end = WATCH.getOrDefault(deal.subject(), End.BACK);
			if (end == End.WATCH)
			{
				continue;
			}
			PhantomEscrow.settle(deal.id(), end == End.EARNED ? (con, total) -> List.of(new Share(deal.subject(), deal.name(), total)) : null, true, now);
			WATCH.remove(deal.subject(), end);
		}
		PhantomEscrow.tell(PhantomEscrow.payOut(now));
		// Получателя нет в игре или его сумка занята: деньги ждут в кассе, заглянем снова. Другие виды сделок могут быть выключены, и больше никто не выдаст.
		if (waiting())
		{
			_next = now + WAIT;
			_todo = true;
		}
	}

	private static boolean waiting() throws SQLException
	{
		final boolean[] left = new boolean[1];
		PhantomEscrow.run(con ->
		{
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT 1 FROM l2hub_escrow_due d JOIN l2hub_escrow e ON e.id=d.deal WHERE e.kind=? AND d.rest>0 LIMIT 1", KIND);
				ResultSet rs = ps.executeQuery())
			{
				left[0] = rs.next();
			}
		});
		return left[0];
	}
}
