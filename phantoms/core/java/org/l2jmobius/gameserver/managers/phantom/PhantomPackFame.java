// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Имя патилидера (ключ {@code HunterPackFame}, раздел 4.236): дождались конца похода — к нему идут охотнее, лёг во главе пачки — реже. Хранится у самого охотника, как связи конст ({@link PhantomConsta}).
 */
final class PhantomPackFame
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPackFame.class.getName());
	private static final String VARIABLE = "L2HubPackFame";
	/** Набралось больше — прошлое весит вдвое меньше: имя держат последние походы. */
	private static final int REMEMBERED = 12;

	/** @param good походы, которые кончились миром; @param bad кончились его смертью */
	record Fame(int good, int bad)
	{
		static Fame parse(String text)
		{
			final String[] parts = text == null ? new String[0] : text.split(";");
			try
			{
				return parts.length == 2 ? new Fame(Math.max(0, Integer.parseInt(parts[0])), Math.max(0, Integer.parseInt(parts[1]))) : new Fame(0, 0);
			}
			catch (NumberFormatException e)
			{
				return new Fame(0, 0);
			}
		}

		String text()
		{
			return good + ";" + bad;
		}

		Fame after(boolean won)
		{
			final Fame next = new Fame(good + (won ? 1 : 0), bad + (won ? 0 : 1));
			return (next.good + next.bad) > REMEMBERED ? new Fame(next.good / 2, next.bad / 2) : next;
		}

		/** @return во сколько раз чаще к нему идут: от половины до полутора; о новичке никто не знает — ровно один */
		double pull()
		{
			return 1 + ((0.5 * (good - bad)) / (good + bad + 2));
		}
	}

	private PhantomPackFame()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PACK_FAME && PhantomPackLeader.enabled();
	}

	static double pull(Player leader)
	{
		return enabled() ? of(leader).pull() : 1;
	}

	/** Пачка разошлась. */
	static void ended(Player leader, boolean won)
	{
		if (!enabled())
		{
			return;
		}
		final Fame fame = of(leader).after(won);
		leader.getVariables().set(VARIABLE, fame.text());
		LOGGER.info(PhantomPackFame.class.getSimpleName() + ": " + leader.getName() + (won ? " brought the pack back" : " died leading the pack") + ", " + fame.good() + " good, " + fame.bad() + " bad.");
	}

	private static Fame of(Player leader)
	{
		return Fame.parse(leader.getVariables().getString(VARIABLE, ""));
	}
}
