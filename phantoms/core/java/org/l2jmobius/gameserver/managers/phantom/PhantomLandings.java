// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * Места, где одиночки гибнут сразу после прилёта (ключ {@code HunterPackSpots}, раздел 4.217). {@link PhantomPacks} считает мобов вокруг входа и не видит остального: родню, которая сбегается к первому же бою, мобов с пятикратным
 * здоровьем, дальних магов. Поэтому здесь считается исход: сколько прилетело и сколько погибло в первую минуту. Прогон 2026-12-23: три таких места, 133 поездки, 126 смертей — почти половина всех ранних смертей мира.
 * Память живёт до перезапуска и выцветает: место открывается снова, а если ничего не изменилось, закрывается после первой же смерти.
 */
final class PhantomLandings
{
	private static final Logger LOGGER = Logger.getLogger(PhantomLandings.class.getName());
	/** Позже виновато не место прилёта, а сама охота. */
	static final long SOON = 60000;
	/** Меньше трёх свежих смертей — случайность. */
	private static final double DEATHS = 2.5;
	/** Пачек летает мало, и гибнут они целиком: двух таких прилётов хватает. */
	private static final double PACK_DEATHS = 1.5;
	private static final double SHARE = 0.4;
	/** За столько счёт выцветает вдвое: три смерти закрывают место на полчаса, пять — на два часа. */
	private static final long HALF_LIFE = 7200000;

	record Tally(double landed, double died, long at)
	{
		Tally faded(long now)
		{
			final double keep = Math.pow(0.5, Math.max(0, now - at) / (double) HALF_LIFE);
			return new Tally(landed * keep, died * keep, now);
		}

		boolean deadly(boolean pack)
		{
			return (died >= (pack ? PACK_DEATHS : DEATHS)) && (died >= (landed * SHARE));
		}
	}

	/** Одиночки и пачки считаются врозь: место, где гибнет один, пачка может и потянуть. */
	private static final Map<HuntSpot, Tally> TALLIES = new ConcurrentHashMap<>();
	private static final Map<HuntSpot, Tally> PACKS = new ConcurrentHashMap<>();

	private PhantomLandings()
	{
	}

	private static Map<HuntSpot, Tally> tallies(boolean pack)
	{
		return pack ? PACKS : TALLIES;
	}

	/** Прилетел один или привёл пачку. */
	static void landed(HuntSpot spot, boolean pack, long now)
	{
		tallies(pack).merge(spot, new Tally(1, 0, now), (old, one) -> add(old, 1, 0, now));
	}

	/** Мобы убили его в первую минуту. */
	static void died(HuntSpot spot, boolean pack, long now)
	{
		final boolean before = deadly(spot, pack, now);
		final Tally tally = tallies(pack).merge(spot, new Tally(1, 1, now), (old, one) -> add(old, 0, 1, now));
		if (!before && tally.deadly(pack) && (PhantomHuntersConfig.HUNTER_PACK_SPOTS || PhantomHuntersConfig.HUNTER_SPOT_LOAD))
		{
			LOGGER.info(PhantomLandings.class.getSimpleName() + ": " + spot.name + " (mobs " + spot.min + "-" + spot.max + ") is closed for " + (pack ? "parties" : "single hunters") + ", " + Math.round(tally.died()) + " of the last " + Math.round(tally.landed()) + " died within a minute after landing.");
		}
	}

	private static Tally add(Tally old, int landed, int died, long now)
	{
		final Tally faded = old.faded(now);
		return new Tally(faded.landed() + landed, faded.died() + died, now);
	}

	static boolean deadly(HuntSpot spot, boolean pack, long now)
	{
		final Tally tally = tallies(pack).get(spot);
		return (tally != null) && tally.faded(now).deadly(pack);
	}

	static long closed(long now)
	{
		return TALLIES.values().stream().filter(tally -> tally.faded(now).deadly(false)).count();
	}
}
