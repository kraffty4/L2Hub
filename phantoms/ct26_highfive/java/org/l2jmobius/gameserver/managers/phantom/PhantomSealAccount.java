// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Objects;

/** Один шаг расчёта у жреца. Вклад меняет отложенную выплату, обмен меняет кошелёк, получение переносит остаток. */
final class PhantomSealAccount
{
	private PhantomSealAccount()
	{
	}

	enum Action
	{
		CONTRIBUTE, RECEIVE, EXCHANGE
	}

	/** Привязка к NPC и актуальному хозяину. В игре эти признаки нужно читать снова перед самим списанием. */
	record Visit(int player, int priest, int side, int cycle, int period, int winner, int cabal, int seal, boolean own)
	{
		boolean permits(Action action)
		{
			if (!own || (player <= 0) || (priest <= 0) || (cycle <= 0) || (winner < 0) || (winner > 2) ||
				((cabal != 1) && (cabal != 2)) || (side != cabal) || (seal < 1) || (seal > 3))
			{
				return false;
			}
			// Пункты диалога своей стороны 1b и 2a/2c. При ничьей у обоих только справка 2d.
			return action == Action.CONTRIBUTE ? period == 1 : (period == 3) && (winner == cabal);
		}
	}

	record Balance(PhantomSealStones stones, long purse, long owed, long score)
	{
		Balance
		{
			Objects.requireNonNull(stones);
			if ((purse < 0) || (owed < 0) || (owed > Integer.MAX_VALUE) || (score < 0) || (score > Integer.MAX_VALUE))
			{
				throw new IllegalArgumentException("Неверный остаток у жреца");
			}
		}
	}

	/** Один цвет за шаг. Отказ на зелёном не создаёт очки за неснятые зелёные и синие. */
	record Step(Visit visit, Balance before, Action action, PhantomSealStones give, Balance after)
	{
		boolean current(Visit now, Balance actual, long cap)
		{
			return equals(next(now, actual, action, cap));
		}
	}

	static Step next(Visit visit, Balance before, Action action, long cap)
	{
		if ((action == null) || !visit.permits(action))
		{
			return null;
		}
		if (action == Action.RECEIVE)
		{
			if ((before.owed < 3) || (before.purse > (Long.MAX_VALUE - before.owed)))
			{
				return null;
			}
			return new Step(visit, before, action, PhantomSealStones.EMPTY,
				new Balance(before.stones, before.purse + before.owed, 0, before.score));
		}
		final boolean donate = action == Action.CONTRIBUTE;
		final PhantomSealStones input = donate ? before.stones.contribution(cap, before.score, before.owed) : before.stones;
		if (input.empty())
		{
			return null;
		}
		final long available = Long.MAX_VALUE - before.purse;
		final PhantomSealStones give;
		if (input.red() > 0)
		{
			give = new PhantomSealStones(0, 0, Math.min(input.red(), donate ? Long.MAX_VALUE : available / 10));
		}
		else if (input.green() > 0)
		{
			give = new PhantomSealStones(0, Math.min(input.green(), donate ? Long.MAX_VALUE : available / 5), 0);
		}
		else
		{
			give = new PhantomSealStones(Math.min(input.blue(), donate ? Long.MAX_VALUE : available / 3), 0, 0);
		}
		if (give.empty())
		{
			return null;
		}
		final long amount = give.score();
		final PhantomSealStones left = before.stones.minus(give);
		final Balance after = donate ? new Balance(left, before.purse, before.owed + amount, before.score + amount)
			: new Balance(left, before.purse + amount, before.owed, before.score);
		return new Step(visit, before, action, give, after);
	}
}
