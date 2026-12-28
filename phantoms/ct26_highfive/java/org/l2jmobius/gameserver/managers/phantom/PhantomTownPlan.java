// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.LinkedHashSet;
import java.util.Set;

import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Приоритеты следующего визита. Не храним цены, количество, координаты или ссылки на объекты мира. */
final class PhantomTownPlan
{
	private static final String KEY = "L2HubTownPlan";
	private static final int LIMIT = 24;
	private final Set<Integer> previous = new LinkedHashSet<>();
	private final Set<Integer> pending = new LinkedHashSet<>();
	private int target;
	private boolean saved = true;

	PhantomTownPlan(Player player)
	{
		final String saved = player.getVariables().getString(KEY, "");
		if (!saved.isEmpty())
		{
			try
			{
				final String[] ids = saved.split(",", LIMIT + 2);
				target = Math.max(0, Integer.parseInt(ids[0]));
				for (int i = 1; (i < ids.length) && (i <= LIMIT); i++)
				{
					final int id = Integer.parseInt(ids[i]);
					if (id > 0)
					{
						previous.add(id);
					}
				}
			}
			catch (NumberFormatException e)
			{
				previous.clear();
				target = 0;
			}
			pending.addAll(previous);
		}
	}

	boolean saved()
	{
		return saved;
	}

	boolean carried(int id)
	{
		return previous.contains(id);
	}

	int target()
	{
		return target;
	}

	void smith(Player player, int objectId)
	{
		target = objectId;
		save(player);
	}

	/** Пересобираем список из актуальных нужд до выхода к продавцу, в том числе на случай прерывания. */
	void shopping(Player player, Set<Integer> ids)
	{
		pending.clear();
		for (int id : ids)
		{
			if (pending.size() >= LIMIT)
			{
				break;
			}
			pending.add(id);
		}
		save(player);
	}

	private void save(Player player)
	{
		try (var timeout = new DatabaseFactoryWait())
		{
			persist(player);
		}
	}

	private void persist(Player player)
	{
		final var vars = player.getVariables();
		final String before = vars.getString(KEY, "");
		final StringBuilder value = new StringBuilder();
		if ((target != 0) || !pending.isEmpty())
		{
			value.append(target);
			for (int id : pending)
			{
				value.append(',').append(id);
			}
		}
		if (!before.contentEquals(value))
		{
			if (value.isEmpty())
			{
				vars.remove(KEY);
			}
			else
			{
				vars.set(KEY, value.toString());
			}
		}
		else if (before.isEmpty() && saved)
		{
			return;
		}

		// HunterTownPlanLater: здесь только порядок следующего визита, без денег и вещей. Запишется вместе с остальными
		// переменными после города или при плановом сохранении. Обрыв сервера вернёт прежний план, и он сверится с сумкой заново.
		if (PhantomHuntersConfig.HUNTER_TOWN_PLAN_LATER)
		{
			saved = true;
			return;
		}

		// storeMe откладывает запись переменных на минуту. До следующей остановки
		// фиксируем план синхронно. saveNow также возвращает false, если изменений уже нет.
		saved = !vars.hasChanges() || vars.saveNow() || !vars.hasChanges();
	}

	// По прямой с запасом на обходы и три тика на каждую остановку. Реальный предел задаёт PhantomTownStop.
	static long estimate(Player player, double distance, int stops)
	{
		return (6000L * stops) + (long) Math.ceil(1350 * distance / Math.max(1, player.getRunSpeed()));
	}
}
