// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.mechanics.olympiad;

import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.OlympiadConfig;

/** Снимок для «Моего мира». Пакет нужен для чтения getMillisToCompEnd без изменения планировщика. */
public final class L2HubOlympiadForecast
{
	private static final Logger LOG = Logger.getLogger(L2HubOlympiadForecast.class.getName());

	private L2HubOlympiadForecast()
	{
	}

	/** Ближайшие бои для Alt+B. Ноль до объявления следующего окна, отрицательное значение во время боёв. */
	public static long competitionStart()
	{
		if (!OlympiadConfig.OLYMPIAD_ENABLED)
		{
			return 0;
		}
		final Olympiad olympiad = Olympiad.getInstance();
		final long now = System.currentTimeMillis();
		final long until = olympiad.getMillisToCompEnd();
		final long duration = OlympiadConfig.OLYMPIAD_CPERIOD;
		if (olympiad.isOlympiadEnd() || !scheduled(until, duration, olympiad.getMillisToOlympiadEnd()))
		{
			return 0;
		}
		if (olympiad.inCompPeriod())
		{
			return -1;
		}
		return until > duration ? now + until - duration : 0;
	}

	private static boolean scheduled(long until, long duration, long cycle)
	{
		return (until > 0) && (duration > 600000) && ((until - duration) < cycle) && (cycle > 0);
	}

	public static String snapshot()
	{
		if (!OlympiadConfig.OLYMPIAD_ENABLED)
		{
			return "null";
		}
		try
		{
			final Olympiad olympiad = Olympiad.getInstance();
			final long now = System.currentTimeMillis();
			final long until = olympiad.getMillisToCompEnd();
			final long cycle = olympiad.getMillisToOlympiadEnd();
			final long duration = OlympiadConfig.OLYMPIAD_CPERIOD;
			// Сезон: конец, условие геройства; после него — сутки у монументов.
			final String season = "{\"observed\":" + now + ",\"minMatches\":" + Math.max(1, OlympiadConfig.OLYMPIAD_MIN_MATCHES);
			if (olympiad.isOlympiadEnd())
			{
				return season + ",\"validationEnd\":" + (now + Math.max(0, olympiad.getMillisToValidationEnd())) + "}";
			}
			// getMillisToOlympiadEnd у прошедшего срока отрицательный: сервер был выключен, итог — через минуту после старта (L2HubOlympiadSeason).
			final String ending = season + ",\"seasonEnd\":" + (now + cycle);
			if (!scheduled(until, duration, cycle))
			{
				return ending + "}";
			}
			final boolean active = olympiad.inCompPeriod();
			final OlympiadManager manager = OlympiadManager.getInstance();
			int largest = 0;
			for (var group : manager.getRegisteredClassBased().values())
			{
				if (group != null)
				{
					largest = Math.max(largest, group.size());
				}
			}
			// Очереди не складываем. В классовой нужен один класс, в 3×3 учитываются целые команды.
			return ending + ",\"active\":" + active
				+ ",\"start\":" + (now + until - duration)
				+ ",\"close\":" + (now + Math.min(until - 600000, cycle))
				+ ",\"end\":" + (now + Math.min(until, cycle))
				+ ",\"open\":[" + manager.getRegisteredNonClassBased().size() + "," + OlympiadConfig.OLYMPIAD_NONCLASSED + "]"
				+ ",\"classed\":[" + largest + "," + OlympiadConfig.OLYMPIAD_CLASSED + "]"
				+ ",\"teams\":[" + manager.getRegisteredTeamsBased().size() + "," + OlympiadConfig.OLYMPIAD_TEAMS + "]}";
		}
		catch (RuntimeException e)
		{
			LOG.warning("L2HubOlympiadForecast: " + e.getMessage());
			return "null";
		}
	}
}
