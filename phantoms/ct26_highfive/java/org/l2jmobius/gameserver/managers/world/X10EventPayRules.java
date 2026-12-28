// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

/** Цена обычного моба по уровням — медианы датапака High Five без рейтов (docs/PHANTOMS.md, 4.235). Мира не касается. */
final class X10EventPayRules
{
	static final int EXP = 1;
	static final int SP = 2;
	/** С учётом шанса: у обычного моба адена падает в 70 % случаев. */
	static final int ADENA = 3;
	static final int HP = 4;

	// @formatter:off
	/** Уровень, опыт, SP, адена, HP. Середины десятков, между ними линейно. */
	private static final int[][] MOBS =
	{
		{5, 178, 5, 25, 80},
		{15, 539, 22, 103, 247},
		{25, 1147, 56, 182, 435},
		{35, 2336, 134, 342, 737},
		{45, 4959, 348, 694, 1184},
		{55, 6965, 572, 985, 1571},
		{65, 10725, 1003, 1533, 2193},
		{75, 31302, 3318, 4148, 2871},
		{85, 82741, 8710, 6328, 10982}
	};
	// @formatter:on

	private X10EventPayRules()
	{
	}

	static double mob(int level, int column)
	{
		if (level <= MOBS[0][0])
		{
			return MOBS[0][column];
		}
		for (int i = 1; i < MOBS.length; i++)
		{
			if (level <= MOBS[i][0])
			{
				final double part = (double) (level - MOBS[i - 1][0]) / (MOBS[i][0] - MOBS[i - 1][0]);
				return MOBS[i - 1][column] + ((MOBS[i][column] - MOBS[i - 1][column]) * part);
			}
		}
		return MOBS[MOBS.length - 1][column];
	}

	static long pay(int level, int column, double mobs, double rate)
	{
		return Math.max(0, (long) (mob(level, column) * mobs * rate));
	}

	/**
	 * Цена в коинах не ниже той, по которой вещь выгодно сдать NPC: коин стоит столько, сколько адены приносит один обычный моб уровня этой вещи.
	 * @param coins цена каталога
	 * @param sale сколько аден даст NPC за штуку; 0 — не берёт
	 * @param mobAdena адена с обычного моба уровня вещи при рейтах мира
	 */
	static long fairCoins(long coins, long sale, long mobAdena)
	{
		final long worth = Math.max(1, mobAdena);
		return Math.max(coins, (sale + worth - 1) / worth);
	}

	/** Предохранитель: не больше стольких мобов за минуту участия, сколько бы ни набралось. */
	static double capped(double mobs, long millis, double perMinute)
	{
		return Math.max(0, Math.min(mobs, (millis * perMinute) / 60000));
	}
}
