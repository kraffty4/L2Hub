// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.math.BigInteger;

/** Дележи резерва ({@link PhantomEscrow}): только числа, до последней адены. */
final class PhantomEscrowModel
{
	private PhantomEscrowModel()
	{
	}

	/**
	 * Взять {@code pay} со взносов поровну к их величине; остаток от деления добирается со старших взносов.
	 * @return сколько взято с каждого; сумма равна {@code pay}, с каждого не больше, чем в нём есть
	 */
	static long[] take(long[] rests, long pay)
	{
		long total = 0;
		for (long rest : rests)
		{
			total = Math.addExact(total, rest);
		}
		if ((pay < 0) || (pay > total))
		{
			throw new IllegalArgumentException("take " + pay + " of " + total);
		}
		final long[] taken = new long[rests.length];
		if (pay == 0)
		{
			return taken;
		}
		long left = pay;
		for (int i = 0; i < rests.length; i++)
		{
			taken[i] = BigInteger.valueOf(rests[i]).multiply(BigInteger.valueOf(pay)).divide(BigInteger.valueOf(total)).longValueExact();
			left -= taken[i];
		}
		for (int i = 0; left > 0; i = (i + 1) % rests.length)
		{
			if (taken[i] < rests[i])
			{
				taken[i]++;
				left--;
			}
		}
		return taken;
	}

	/**
	 * Поровну на всех; что не делится — первому.
	 * @return доли; нулевых нет: на всех не хватает — получает первый
	 */
	static long[] split(long total, int count)
	{
		if ((total <= 0) || (count <= 0))
		{
			return new long[0];
		}
		if (total < count)
		{
			return new long[]
			{
				total
			};
		}
		final long[] shares = new long[count];
		java.util.Arrays.fill(shares, total / count);
		shares[0] += total % count;
		return shares;
	}
}
