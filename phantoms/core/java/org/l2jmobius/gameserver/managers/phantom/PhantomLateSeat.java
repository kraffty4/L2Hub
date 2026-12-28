// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

/**
 * L2Hub: живой опоздал на командный бой и садится на место пешки (docs/PHANTOMS.md, раздел 4.235). Здесь только решение, кого заменить и до какого времени; саму замену делает скрипт ивента.
 */
public final class PhantomLateSeat
{
	/**
	 * Участник боя глазами опоздавшего.
	 * @param id номер персонажа
	 * @param team 0 — синие, 1 — красные
	 * @param live живой игрок
	 * @param busy пешка занята тем, что бросать нельзя: несёт флаг
	 */
	public record Seat(int id, int team, int level, int score, boolean live, boolean busy)
	{
	}

	private PhantomLateSeat()
	{
	}

	/**
	 * Место в команде, где меньше живых; поровну — в проигрывающей, при равном счёте — где пешек больше. В команде — пешка ближайшего уровня, при равных — с меньшим личным счётом.
	 * @param seats кто на арене
	 * @param scores счёт команд, синие и красные
	 * @param level уровень опоздавшего
	 * @param gap не дальше стольких уровней; 0 — без предела
	 * @return номер пешки или 0, если меняться не с кем
	 */
	public static int pick(List<Seat> seats, int[] scores, int level, int gap)
	{
		final int[] live = new int[2];
		final int[] pawns = new int[2];
		for (Seat seat : seats)
		{
			(seat.live() ? live : pawns)[seat.team()]++;
		}
		final int first = (live[0] != live[1]) ? (live[0] < live[1] ? 0 : 1) : (scores[0] != scores[1]) ? (scores[0] < scores[1] ? 0 : 1) : (pawns[0] >= pawns[1] ? 0 : 1);
		final int seat = pick(seats, first, level, gap);
		return seat != 0 ? seat : pick(seats, 1 - first, level, gap);
	}

	private static int pick(List<Seat> seats, int team, int level, int gap)
	{
		Seat best = null;
		for (Seat seat : seats)
		{
			final int distance = Math.abs(seat.level() - level);
			if (seat.live() || seat.busy() || (seat.team() != team) || ((gap > 0) && (distance > gap)))
			{
				continue;
			}
			final int was = best == null ? Integer.MAX_VALUE : Math.abs(best.level() - level);
			if ((distance < was) || ((distance == was) && (seat.score() < best.score())))
			{
				best = seat;
			}
		}
		return best == null ? 0 : best.id();
	}

	/**
	 * Доля награды опоздавшего: сколько от боя он застал. Пришедший до начала получает всё.
	 * @param left сколько осталось до конца боя, мс
	 * @param length весь бой, мс
	 */
	public static double share(long left, long length)
	{
		return length <= 0 ? 1 : Math.max(0, Math.min(1, (double) left / length));
	}
}
