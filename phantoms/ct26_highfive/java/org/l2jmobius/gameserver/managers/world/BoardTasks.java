// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomText;
import org.l2jmobius.gameserver.managers.world.WorldDaily.Day;
import org.l2jmobius.gameserver.managers.world.WorldDaily.Task;

/** L2Hub: поручения дня для доски Alt+B (docs/BOARD.md), одним видом у обоих наборов: x10 ({@link X10Contracts}) и простого ({@link WorldDaily}). Награды и правила — у них. */
public final class BoardTasks
{
	/**
	 * @param over выполнено
	 * @param paid награда уже получена
	 */
	public record Row(String title, int done, int goal, boolean over, boolean paid)
	{
	}

	private BoardTasks()
	{
	}

	/** Поручения берут и сдают на своей странице; у простого набора они выдаются сами. */
	public static boolean contracts()
	{
		return X10World.contractsEnabled();
	}

	public static boolean enabled()
	{
		return contracts() || WorldDaily.getInstance().isEnabled();
	}

	/** @return почему поручений пока нет (не дорос); пусто — есть */
	public static String locked(Player player)
	{
		return contracts() && !X10Contracts.open(player) ? X10Contracts.locked(player, false) : "";
	}

	/** @return взятые на сегодня; пусто — выключены, не дорос или ещё ничего не взял */
	public static List<Row> today(Player player)
	{
		if (contracts())
		{
			return X10Contracts.open(player) ? X10Contracts.board(player) : List.of();
		}
		final List<Row> rows = new ArrayList<>();
		if (WorldDaily.getInstance().isEnabled())
		{
			final Day day = WorldDaily.getInstance().day(player);
			synchronized (day)
			{
				for (Task task : day.tasks)
				{
					final var spot = WorldDaily.spot(task);
					rows.add(new Row(task.kind.title + (spot == null ? "" : ": " + PhantomText.spotName(spot.name)), Math.min(task.done, task.need), task.need, task.rewarded || (task.done >= task.need), task.rewarded));
				}
			}
		}
		return rows;
	}

	/** «Место дня» простого набора: туда можно улететь с доски. */
	public static boolean travels(Player player)
	{
		return !contracts() && WorldDaily.getInstance().isEnabled() && WorldDaily.getInstance().day(player).tasks.stream().anyMatch(task -> !task.rewarded && (WorldDaily.spot(task) != null));
	}

	/** @return сколько адены спишет {@link #travel}; 0 — бесплатно */
	public static int fee(Player player)
	{
		return WorldDaily.fee(player);
	}

	/** @return почему не улетел, или {@code null} */
	public static String travel(Player player)
	{
		return WorldDaily.getInstance().teleport(player);
	}
}
