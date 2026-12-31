// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Action;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Balance;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Visit;

/** Расчёт по одному цвету. Проверка и исполнение используют один снимок, даже когда за первым обращением пришло второе. */
final class PhantomSealCounter
{
	private static final Set<Integer> SERVING = ConcurrentHashMap.newKeySet();

	private PhantomSealCounter()
	{
	}

	enum Result
	{
		BUSY, CHANGED, NO_ROOM, REFUSED, PAID, UNCERTAIN
	}

	/** Камни за все неоплаченные вклады могут пережить смену недели. Очки стороны и личный счёт относятся к текущей. */
	record Totals(Balance wallet, PhantomSealStones deposited, long side)
	{
		Totals after(Step step)
		{
			if (!wallet.equals(step.before()))
			{
				throw new IllegalArgumentException("Изменились остатки");
			}
			return switch (step.action())
			{
				case CONTRIBUTE -> new Totals(step.after(), deposited.plus(step.give()), Math.addExact(side, step.give().score()));
				case RECEIVE -> new Totals(step.after(), PhantomSealStones.EMPTY, side);
				case EXCHANGE -> new Totals(step.after(), deposited, side);
			};
		}
	}

	/** Проверку разрешённых действий делает сам счёт. Зависимости от NPC и настроек только здесь. */
	record Snapshot(Visit visit, Totals totals, long cap)
	{
		Step preview(Action action)
		{
			return PhantomSealAccount.next(visit, totals.wallet(), action, cap);
		}
	}

	interface Desk
	{
		/** Отсутствие участника или права видеть его кошелёк. */
		Snapshot read();

		boolean fits(Step step);

		/** Под замком повторно сверить снимок, сохранить одну операцию. false только при отказе до записи. */
		boolean post(Snapshot before, Step step, Totals expected) throws SQLException;

		/** Заблокировать покупки и позвать штатное восстановление. По тому же чеку повторно не выдавать. */
		void uncertain(Step step, Exception reason);
	}

	static Result serve(Desk desk, Step request)
	{
		if (request == null)
		{
			return Result.REFUSED;
		}
		final int id = request.visit().player();
		if (!SERVING.add(id))
		{
			return Result.BUSY;
		}
		try
		{
			final Snapshot before = desk.read();
			if ((before == null) || !request.equals(before.preview(request.action())))
			{
				return Result.CHANGED;
			}
			if (!desk.fits(request))
			{
				return Result.NO_ROOM;
			}
			final Totals expected = before.totals().after(request);
			try
			{
				return desk.post(before, request, expected) ? Result.PAID : Result.REFUSED;
			}
			catch (SQLException | RuntimeException e)
			{
				desk.uncertain(request, e);
				return Result.UNCERTAIN;
			}
		}
		finally
		{
			SERVING.remove(id);
		}
	}
}
