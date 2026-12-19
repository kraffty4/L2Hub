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
			if (olympiad.isOlympiadEnd() || (until <= 0) || (duration <= 600000) || (until - duration >= cycle) || (cycle <= 0))
			{
				return "null";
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
			return "{\"observed\":" + now + ",\"active\":" + active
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
