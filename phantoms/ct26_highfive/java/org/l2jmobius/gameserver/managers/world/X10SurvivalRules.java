// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Арена выживания: волны, боссы, усиления и цена волны (docs/PHANTOMS.md, 4.235). Мира не касается, волны считаются с единицы. */
final class X10SurvivalRules
{
	/** Что берут после босса. Действует до конца забега, повторы складываются. */
	enum Boon
	{
		MIGHT(1.10),
		HASTE(1.08),
		GUARD(1.15),
		VIGOR(1.15),
		SWIFT(1.10),
		/** Проклятие жадности: меньше HP, больше награда за следующие волны. */
		GREED(0.85);

		final double factor;

		Boon(double factor)
		{
			this.factor = factor;
		}
	}

	/** Прибавка к цене волны за каждое проклятие жадности. */
	static final double GREED_BONUS = 0.25;

	private X10SurvivalRules()
	{
	}

	static int level(int partyLevel, int wave, int offset)
	{
		return Math.clamp((partyLevel - offset) + Math.max(0, wave - 1), 1, 85);
	}

	static boolean boss(int wave, int every)
	{
		return (wave > 0) && (every > 0) && ((wave % every) == 0);
	}

	static int size(int wave, int first, int growth, int cap)
	{
		return (int) Math.min(cap, first + ((long) Math.max(0, wave - 1) * growth));
	}

	/** Во сколько раз волна крепче первой. */
	static double growth(int wave, int percent)
	{
		return 1 + ((Math.max(0, wave - 1) * percent) / 100.0);
	}

	/**
	 * Цена волны для одного: сколько обычных мобов он убил бы той же работой. Поэтому она не больше, чем на споте за те же удары в той же пати.
	 * @param work волна в обычных мобах: сумма «HP моба к HP обычного того же уровня»
	 * @param players сколько народу вошло, пешки считаются
	 * @param greed сколько проклятий жадности взял
	 */
	static double worth(double work, int players, int greed)
	{
		return (work / Math.max(1, players)) * (1 + (greed * GREED_BONUS));
	}

	/** Три разных усиления и жадность последней. */
	static List<Boon> offer(Random random)
	{
		final List<Boon> good = new ArrayList<>(List.of(Boon.MIGHT, Boon.HASTE, Boon.GUARD, Boon.VIGOR, Boon.SWIFT));
		Collections.shuffle(good, random);
		final List<Boon> offer = new ArrayList<>(good.subList(0, 3));
		offer.add(Boon.GREED);
		return offer;
	}
}
