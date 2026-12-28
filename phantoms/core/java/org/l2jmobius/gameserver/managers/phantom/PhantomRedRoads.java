// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * Куда красному идти отмываться ({@link PhantomHunterManager#red}, docs/PHANTOMS.md, 4.246). Гейткипер его не возьмёт, поэтому дальнее место — перегонами через другие споты: каждый не длиннее {@link #LEG},
 * дорогу перегона ищет поток {@link PhantomTownRoads}. Считается вне общего тика.
 */
final class PhantomRedRoads
{
	/** Перегон по прямой; вся дорога по прямым перегонов: 60 000 — это минут шесть бега. */
	static final int LEG = 12000;
	static final int LONGEST = 60000;
	/** Уходит от людей: дальше этого место не ищет. */
	static final int MOVE = 18000;
	/** Мобы под стать; послабее, но опыт за них ещё идёт, а с ним и карма (MonsterExpMaxLevelDifference = 11). */
	static final int EVEN = 5;
	static final int WEAK = 9;
	/** Из мест не дальше ближнего во столько раз выбирает самое тихое. */
	private static final double SPREAD = 1.5;
	/** Через места на столько уровней старше дорога ещё идёт. */
	private static final int STRONGER = 3;
	private static final long FORGET = 1800000;
	private static final int CELL = 512;

	/** Место: на сколько мобы ниже него, сколько людей, можно ли там отмываться и можно ли пройти через него. */
	record Node(int x, int y, int below, int people, boolean goal, boolean way)
	{
	}

	/** @param road номера мест по порядку, последнее — цель; пусто — ногами не дойти. @param fly ближайшее подходящее, −1 — нет */
	record Plan(List<Integer> road, int fly, boolean stay)
	{
	}

	/** То же местами. {@code stay} — уходить нет смысла: там не тише. */
	record Route(List<HuntSpot> road, HuntSpot fly, boolean stay)
	{
	}

	private record Edge(Object from, HuntSpot to)
	{
	}

	/** Перегоны, где дороги не нашлось. */
	private static final Map<Edge, Long> BROKEN = new ConcurrentHashMap<>();

	private PhantomRedRoads()
	{
	}

	// ---------- Без сервера ----------

	/**
	 * @param avoid номер места, откуда он уходит; −1 — места у него нет
	 * @param broken перегон закрыт: откуда (−1 — где стоит) и куда
	 */
	static Plan plan(int x, int y, List<Node> nodes, int avoid, BiPredicate<Integer, Integer> broken)
	{
		final int count = nodes.size();
		final int longest = avoid < 0 ? LONGEST : MOVE;
		final double[] dist = new double[count];
		final int[] from = new int[count];
		final boolean[] done = new boolean[count];
		Arrays.fill(dist, Double.MAX_VALUE);
		reach(-1, x, y, 0, nodes, dist, from, done, broken);
		while (true)
		{
			int next = -1;
			for (int i = 0; i < count; i++)
			{
				if (!done[i] && (dist[i] <= longest) && ((next < 0) || (dist[i] < dist[next])))
				{
					next = i;
				}
			}
			if (next < 0)
			{
				break;
			}
			done[next] = true;
			if (nodes.get(next).way)
			{
				reach(next, nodes.get(next).x, nodes.get(next).y, dist[next], nodes, dist, from, done, broken);
			}
		}

		for (int below : new int[] { EVEN, WEAK })
		{
			final int goal = pick(nodes, below, i -> done[i] && (i != avoid) ? dist[i] : Double.MAX_VALUE);
			if (goal >= 0)
			{
				if ((avoid >= 0) && (nodes.get(goal).people >= nodes.get(avoid).people))
				{
					return new Plan(List.of(), -1, true);
				}
				final List<Integer> road = new ArrayList<>();
				for (int i = goal; i >= 0; i = from[i])
				{
					road.add(i);
				}
				Collections.reverse(road);
				return new Plan(road, -1, false);
			}
		}
		return avoid >= 0 ? new Plan(List.of(), -1, true) : new Plan(List.of(), pick(nodes, EVEN, i -> Math.hypot(nodes.get(i).x - x, nodes.get(i).y - y)), false);
	}

	private static void reach(int at, int x, int y, double gone, List<Node> nodes, double[] dist, int[] from, boolean[] done, BiPredicate<Integer, Integer> broken)
	{
		for (int i = 0; i < nodes.size(); i++)
		{
			final double leg = done[i] ? Double.MAX_VALUE : Math.hypot(nodes.get(i).x - x, nodes.get(i).y - y);
			if ((leg <= LEG) && ((gone + leg) < dist[i]) && (nodes.get(i).goal || nodes.get(i).way) && !broken.test(at, i))
			{
				dist[i] = gone + leg;
				from[i] = at;
			}
		}
	}

	/** Самое тихое из ближних мест, где есть что бить. */
	private static int pick(List<Node> nodes, int below, java.util.function.IntToDoubleFunction far)
	{
		final List<Integer> fit = new ArrayList<>();
		double nearest = Double.MAX_VALUE;
		for (int i = 0; i < nodes.size(); i++)
		{
			if (nodes.get(i).goal && (nodes.get(i).below <= below) && (far.applyAsDouble(i) < Double.MAX_VALUE))
			{
				fit.add(i);
				nearest = Math.min(nearest, far.applyAsDouble(i));
			}
		}
		final double bound = Math.max(LEG, nearest * SPREAD);
		fit.removeIf(i -> far.applyAsDouble(i) > bound);
		final int best = PhantomRedModel.quiet(fit.stream().map(i -> new PhantomRedModel.Place(nodes.get(i).people, far.applyAsDouble(i), nodes.get(i).below)).toList());
		return best < 0 ? -1 : fit.get(best);
	}

	// ---------- На карте ----------

	/**
	 * @param level уровень, под который он берёт мобов
	 * @param avoid откуда уходит, или {@code null}
	 * @param people сколько людей на месте
	 * @param barred где отмываться нельзя: стартовые земли, стая
	 */
	static Route route(Player player, int level, HuntSpot avoid, ToIntFunction<HuntSpot> people, Predicate<HuntSpot> barred, long now)
	{
		BROKEN.values().removeIf(since -> (now - since) >= FORGET);
		final List<HuntSpot> spots = HuntSpotData.getInstance().getSpots();
		final Predicate<HuntSpot> closed = PhantomPacks.closed(player);
		final List<Node> nodes = new ArrayList<>(spots.size());
		int from = -1;
		for (HuntSpot spot : spots)
		{
			if (spot == avoid)
			{
				from = nodes.size();
			}
			final boolean goal = (spot.level <= level) && (spot.level >= (level - WEAK)) && !barred.test(spot);
			nodes.add(new Node(spot.entry.getX(), spot.entry.getY(), level - spot.level, goal || (spot == avoid) ? people.applyAsInt(spot) : 0, goal, (spot.level <= (level + STRONGER)) && !closed.test(spot)));
		}
		final Object here = cell(player);
		final Plan plan = plan(player.getX(), player.getY(), nodes, from, (a, b) -> BROKEN.containsKey(new Edge(a < 0 ? here : spots.get(a), spots.get(b))));
		return new Route(plan.road.stream().map(spots::get).toList(), plan.fly < 0 ? null : spots.get(plan.fly), plan.stay);
	}

	/** Дороги отсюда туда не нашлось: полчаса ведёт в обход. */
	static void broken(Player player, HuntSpot at, HuntSpot to, long now)
	{
		BROKEN.put(new Edge(cell(player), to), now);
		if (at != null)
		{
			BROKEN.put(new Edge(at, to), now);
		}
	}

	private static Object cell(Player player)
	{
		return List.of(Math.floorDiv(player.getX(), CELL), Math.floorDiv(player.getY(), CELL), Math.floorDiv(player.getZ(), CELL));
	}
}