// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub, High Five: дорога пешки к NPC квеста (docs/PHANTOMS.md, раздел 4.252).<br>
 * NPC стоит за прилавком, в комнате или на помосте, и прямой до его точки часто нет. Игроку она и не нужна: он говорит с 250. Поэтому пешка идёт к месту, откуда NPC видно и до него можно
 * дотянуться, а место у каждой своё, чтобы не стоять друг в друге.<br>
 * Здесь только геодата, без мира: все переходы первой волны проходит {@code tools/hunter_quests.py --roads}.
 */
final class PhantomQuestRoad
{
	/** На столько от NPC встают: ближе — внутри него, дальше 250 не поговорить. */
	private static final int[] RINGS =
	{
		70,
		110,
		160,
		220
	};
	private static final int TURNS = 16;
	/** Стольким у одного NPC хватает места, не вставая друг в друга. */
	static final int PLACES = 8;
	/** Выше или ниже — уже другой этаж. */
	private static final int FLOOR = 100;
	/** До NPC на помосте, куда хода нет, говорят снизу: серверу видимость не нужна, только 250 (так у камаэлей стоит Zenya). */
	private static final int BELOW = 180;
	private static final int REACH = 240;
	/** Как кончать дальний отрезок: шаг сетки и насколько выше или ниже места. Сперва на своём этаже, потом лишь бы поближе: деревни стоят на склонах. */
	private static final int[][] FAR =
	{
		{ 96, 250 },
		{ 48, 250 },
		{ 96, 100000 }
	};
	/** Последний отрезок ищется мелкой сеткой: у прилавка и в дверях крупная промахивается. */
	private static final int CLOSE = 900;
	private static final int[] STEPS =
	{
		96,
		48,
		32
	};
	/** Дальше этого и от пешки, и от NPC точка возврата не по пути. */
	private static final int SQUARE = 4500;
	/** Дольше этого в обход не искать: в Шутгарте два десятка точек, и ни с одной дороги нет. Что проверено, помнится, следующий продолжит. */
	private static final long PATIENCE = 2_000_000_000L;
	/** Сколько узлов раскрывать на каждой сетке: мелкой на то же место нужно больше. */
	private static final int[] NODES =
	{
		7200,
		20000,
		30000
	};

	/**
	 * Где говорят с этим NPC.
	 * @param stands места, от первого до любого — по прямой
	 * @param back оттуда можно и уйти: в зал вождя орков входят, спрыгнув, а с острова Нерупы пешком не выйти вовсе
	 */
	private record Post(List<Location> stands, boolean back)
	{
	}

	/** Куда однажды дошли, туда и следующему. */
	private static final Map<Long, Post> KNOWN = new ConcurrentHashMap<>();
	/** Откуда куда дороги нет: искать её стоит полсекунды, а стоит здесь каждый, кто поговорил с тем же NPC. */
	private static final Set<String> DEAD = ConcurrentHashMap.newKeySet();

	private PhantomQuestRoad()
	{
	}

	private static long key(Location npc)
	{
		return ((long) npc.getX() << 32) | (npc.getY() & 0xFFFFFFFFL);
	}

	/** Встал ли тут и можно говорить: NPC видно, он на том же этаже и до него дотянуться. */
	static boolean talks(GeoEngine geo, Location at, Location npc, int instance)
	{
		return (Math.hypot(Math.hypot(at.getX() - npc.getX(), at.getY() - npc.getY()), at.getZ() - npc.getZ()) <= REACH) && (Math.abs(at.getZ() - npc.getZ()) <= FLOOR) && geo.canSeeTarget(npc.getX(), npc.getY(), npc.getZ(), at.getX(), at.getY(), at.getZ(), instance);
	}

	/**
	 * Места вокруг NPC, ближние первыми, разобранные по кучкам: внутри кучки от первого места до любого — по прямой.
	 * @param below насколько ниже NPC искать; 0 — на его этаже
	 */
	private static List<List<Location>> stands(GeoEngine geo, Location npc, int below, int instance)
	{
		final List<List<Location>> groups = new ArrayList<>();
		for (int ring : RINGS)
		{
			for (int i = 0; i < TURNS; i++)
			{
				final double angle = (2 * Math.PI * i) / TURNS;
				final int x = npc.getX() + (int) (Math.cos(angle) * ring);
				final int y = npc.getY() + (int) (Math.sin(angle) * ring);
				final Location at = new Location(x, y, geo.getHeight(x, y, npc.getZ() - below));
				final int rise = Math.abs(at.getZ() - npc.getZ());
				// Снизу — это под помостом. На том же этаже, но не видно, — соседняя комната: через стену не говорят.
				if (below == 0 ? !talks(geo, at, npc, instance) : ((rise <= FLOOR) || (Math.hypot(ring, rise) > REACH)))
				{
					continue;
				}
				final List<Location> group = groups.stream().filter(other -> step(geo, other.get(0), at, instance) && step(geo, at, other.get(0), instance)).findFirst().orElse(null);
				if (group != null)
				{
					group.add(at);
				}
				else
				{
					groups.add(new ArrayList<>(List.of(at)));
				}
			}
		}
		// Одинокая точка — чаще щель между мебелью: сперва туда, где просторно.
		groups.sort((a, b) -> b.size() - a.size());
		return groups;
	}

	private static boolean step(GeoEngine geo, Location from, Location to, int instance)
	{
		return PhantomCompat.canMoveToTarget(geo, from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ(), instance);
	}

	/**
	 * @param who которое место занять, от 0 до {@value #PLACES}: у каждого своё
	 * @param square куда ставит свиток в деревне пешки и в деревне NPC: напрямую не вышло — через них
	 * @return точки дороги, последняя — место для разговора; {@code null} — пешком не дойти
	 */
	static List<Location> find(GeoEngine geo, Location from, Location npc, int who, int instance, List<Location> square)
	{
		final String way = (from.getX() >> 8) + " " + (from.getY() >> 8) + " " + (from.getZ() >> 7) + " " + key(npc) + (square.isEmpty() ? " alone" : "");
		if (DEAD.contains(way))
		{
			return null;
		}
		final long until = System.nanoTime() + PATIENCE;
		final Post known = KNOWN.get(key(npc));
		List<Location> best = known == null ? null : road(geo, from, known.stands(), who, instance);
		for (int below = 0; (known == null) && (best == null) && (below <= BELOW); below += BELOW)
		{
			for (List<Location> group : stands(geo, npc, below, instance))
			{
				final List<Location> road = road(geo, from, group, who, instance);
				final boolean back = (road != null) && (road(geo, group.get(0), List.of(from), 0, instance) != null);
				if ((road != null) && (back || (best == null)))
				{
					best = road;
					KNOWN.put(key(npc), new Post(List.copyOf(group), back));
				}
				if (back)
				{
					break;
				}
			}
		}
		if (best == null)
		{
			best = around(geo, from, npc, who, instance, square, until);
		}
		if ((best == null) && (square.isEmpty() || (System.nanoTime() < until)))
		{
			DEAD.add(way);
		}
		return best;
	}

	/** Через другую точку площади. У сетки поиска в клетке один этаж: над площадью камаэлей проход ярусом выше, и с трёх точек из четырёх он закрыт своей же землёй, а с четвёртой открыт. */
	private static List<Location> around(GeoEngine geo, Location from, Location npc, int who, int instance, List<Location> square, long until)
	{
		for (Location corner : square)
		{
			if (System.nanoTime() >= until)
			{
				return null;
			}
			final double far = Math.hypot(corner.getX() - from.getX(), corner.getY() - from.getY());
			if ((far < RINGS[0]) || ((far > SQUARE) && (Math.hypot(corner.getX() - npc.getX(), corner.getY() - npc.getY()) > SQUARE)))
			{
				continue;
			}
			final List<Location> onward = find(geo, corner, npc, who, instance, List.of());
			final List<Location> aside = onward == null ? null : road(geo, from, List.of(corner), 0, instance);
			if ((aside != null) && step(geo, aside.get(aside.size() - 1), corner, instance))
			{
				final List<Location> road = new ArrayList<>(aside);
				road.add(corner);
				road.addAll(onward);
				return road;
			}
		}
		return null;
	}

	/** @return от этого NPC ногами не уйти: только свитком */
	static boolean trap(Location npc)
	{
		final Post known = KNOWN.get(key(npc));
		return (known != null) && !known.back();
	}

	/** Дорога до первого места кучки, а от него — к своему. */
	private static List<Location> road(GeoEngine geo, Location from, List<Location> group, int who, int instance)
	{
		final Location gate = group.get(0);
		final Location own = group.get((Math.floorMod(who, PLACES) * group.size()) / PLACES);
		if ((Math.hypot(from.getX() - own.getX(), from.getY() - own.getY()) <= CLOSE) && step(geo, from, own, instance))
		{
			return new ArrayList<>(List.of(own));
		}
		if (Math.hypot(from.getX() - gate.getX(), from.getY() - gate.getY()) <= (CLOSE * 2))
		{
			return close(geo, from, gate, own, instance);
		}
		for (int[] way : FAR)
		{
			// Из тесного угла крупная сетка может и не выйти.
			final List<Location> far = PhantomPath.near(from.getX(), from.getY(), from.getZ(), gate.getX(), gate.getY(), gate.getZ(), CLOSE, instance, NODES[2], way[0], way[1]).points();
			final List<Location> close = far == null ? null : close(geo, far.get(far.size() - 1), gate, own, instance);
			if (close != null)
			{
				final List<Location> road = new ArrayList<>(far);
				road.addAll(close);
				return road;
			}
		}
		return null;
	}

	/** Последний отрезок. */
	private static List<Location> close(GeoEngine geo, Location at, Location gate, Location own, int instance)
	{
		for (int i = 0; i < STEPS.length; i++)
		{
			final List<Location> road = PhantomPath.near(at.getX(), at.getY(), at.getZ(), gate.getX(), gate.getY(), gate.getZ(), 20, instance, NODES[i], STEPS[i], FLOOR).points();
			if (road != null)
			{
				// Поиск кончается и рядом с местом, а не на нём.
				if (!step(geo, road.get(road.size() - 1), own, instance) && step(geo, road.get(road.size() - 1), gate, instance))
				{
					road.add(gate);
				}
				if (step(geo, road.get(road.size() - 1), own, instance))
				{
					road.add(own);
				}
				return road;
			}
		}
		return null;
	}
}
