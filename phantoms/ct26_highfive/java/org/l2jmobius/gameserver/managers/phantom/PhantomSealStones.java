// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * Расчёт у жреца High Five без изменения сумки. Стоимость и очки одинаковы у каждого цвета
 * (SevenSigns.calcContributionScore и SevenSigns.calcAncientAdenaReward, сверяются в тесте).
 */
record PhantomSealStones(long blue, long green, long red)
{
	static final PhantomSealStones EMPTY = new PhantomSealStones(0, 0, 0);

	PhantomSealStones
	{
		if ((blue < 0) || (green < 0) || (red < 0))
		{
			throw new IllegalArgumentException("Не хватает камней");
		}
	}

	boolean empty()
	{
		return (blue == 0) && (green == 0) && (red == 0);
	}

	long score()
	{
		return Math.addExact(Math.multiplyExact(blue, 3),
			Math.addExact(Math.multiplyExact(green, 5), Math.multiplyExact(red, 10)));
	}

	PhantomSealStones minus(PhantomSealStones taken)
	{
		return new PhantomSealStones(blue - taken.blue, green - taken.green, red - taken.red);
	}

	PhantomSealStones plus(PhantomSealStones added)
	{
		return new PhantomSealStones(Math.addExact(blue, added.blue), Math.addExact(green, added.green), Math.addExact(red, added.red));
	}

	/** Ограничение личного вклада и тип INT отложенной выплаты проверяются независимо. */
	PhantomSealStones contribution(long cap, long scored, long owed)
	{
		if ((scored < 0) || (owed < 0) || (cap <= scored) || (owed >= Integer.MAX_VALUE))
		{
			return EMPTY;
		}
		final long room = Math.min(Math.min(cap, Integer.MAX_VALUE) - scored, Integer.MAX_VALUE - owed);
		if (room < 3)
		{
			return EMPTY;
		}
		// У жреца «внести все» означает сначала красные, затем зелёные, потом синие.
		final long r = Math.min(red, room / 10);
		final long g = Math.min(green, (room - (10 * r)) / 5);
		final long b = Math.min(blue, (room - (10 * r) - (5 * g)) / 3);
		return new PhantomSealStones(b, g, r);
	}
}
