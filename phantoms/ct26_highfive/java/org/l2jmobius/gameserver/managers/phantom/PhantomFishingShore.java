// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub: места у воды для {@link PhantomFishing}. Проверки те же, что у навыка Fishing в Mobius: поплавок в 90–250 по курсу, под ним и рыбная зона, и вода,
 * дно не выше воды, поплавок виден с берега. Поиск идёт вне тика, один раз на рыбака.
 */
final class PhantomFishingShore
{
	/** Как далеко от рыбака-торговца искать берег. */
	private static final int RANGE = 2200;
	private static final int STEP = 64;
	/** Между соседними удочками. */
	private static final int SPACING = 140;
	private static final int LIMIT = 10;
	private static final int ROUTES = 60;
	/** Дальше этого пешком к воде не ходят. */
	private static final int LONGEST = 4500;
	private static final int DROP = 500;
	/** Бюджет поиска обратного пути и допустимая разница высот у прилавка. */
	private static final int HOME_NODES = 12000;
	private static final int HOME_STEP = 96;
	private static final int HOME_FLOOR = 100;
	static final int TURNS = 16;
	/** Куда может лечь поплавок. */
	private static final int[] CASTS =
	{
		100,
		150,
		200,
		245
	};
	static final int NO_WATER = Integer.MIN_VALUE;

	/** Зоны мира. Отдельно, чтобы поиск проверялся без сервера. */
	interface Water
	{
		/** @return высота воды в рыбной зоне или {@link #NO_WATER} */
		int surface(int x, int y);

		/** @return стоящий здесь персонаж уже в воде */
		boolean wet(int x, int y, int z);
	}

	/**
	 * @param way дорога от торговца, последняя точка — сам берег
	 * @param length её длина
	 */
	record Shore(Location at, int turn, List<Location> way, int length)
	{
	}

	private PhantomFishingShore()
	{
	}

	static int headingOf(int turn)
	{
		return (turn * 65536) / TURNS;
	}

	/** @return сколько пробных забросов в эту сторону удаются */
	private static int casts(Water water, int x, int y, int z, int turn)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final double angle = (turn * 2 * Math.PI) / TURNS;
		int good = 0;
		for (int distance : CASTS)
		{
			final int bx = (int) (x + (Math.cos(angle) * distance));
			final int by = (int) (y + (Math.sin(angle) * distance));
			final int bz = water.surface(bx, by);
			if ((bz != NO_WATER) && (!geo.hasGeo(bx, by) || ((geo.getHeight(bx, by, bz) <= bz) && (geo.getHeight(bx, by, z) <= bz))) && geo.canSeeTarget(x, y, z, bx, by, bz, 0))
			{
				good++;
			}
		}
		return good;
	}

	/** @return куда бросать отсюда (0–{@value #TURNS}) или -1 — воды не достать */
	static int turn(Water water, int x, int y, int z)
	{
		int best = -1;
		int most = 0;
		for (int turn = 0; turn < TURNS; turn++)
		{
			final int good = casts(water, x, y, z, turn);
			if (good > most)
			{
				most = good;
				best = turn;
			}
		}
		return best;
	}

	private static boolean reaches(Water water, int x, int y)
	{
		for (int turn = 0; turn < TURNS; turn += 2)
		{
			final double angle = (turn * 2 * Math.PI) / TURNS;
			if (water.surface((int) (x + (Math.cos(angle) * 200)), (int) (y + (Math.sin(angle) * 200))) != NO_WATER)
			{
				return true;
			}
		}
		return false;
	}

	/** Берега вокруг торговца, ближние первыми, до каждого есть дорога ногами. */
	static List<Shore> scan(Water water, int x, int y, int z)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final List<int[]> spots = new ArrayList<>();
		for (int dx = -RANGE; dx <= RANGE; dx += STEP)
		{
			for (int dy = -RANGE; dy <= RANGE; dy += STEP)
			{
				final int distance = (int) Math.hypot(dx, dy);
				if ((distance < SPACING) || (distance > RANGE) || !geo.hasGeo(x + dx, y + dy) || !reaches(water, x + dx, y + dy))
				{
					continue;
				}
				final int ground = geo.getHeight(x + dx, y + dy, z);
				if ((Math.abs(ground - z) <= DROP) && !water.wet(x + dx, y + dy, ground))
				{
					spots.add(new int[]
					{
						x + dx,
						y + dy,
						ground,
						distance
					});
				}
			}
		}
		spots.sort((a, b) -> Integer.compare(a[3], b[3]));

		final List<Shore> shores = new ArrayList<>();
		final List<int[]> tried = new ArrayList<>();
		for (int[] spot : spots)
		{
			if ((shores.size() >= LIMIT) || (tried.size() >= ROUTES))
			{
				break;
			}
			if (tried.stream().anyMatch(other -> Math.hypot(other[0] - spot[0], other[1] - spot[1]) < SPACING))
			{
				continue;
			}
			final int turn = turn(water, spot[0], spot[1], spot[2]);
			if ((turn < 0) || (casts(water, spot[0], spot[1], spot[2], turn) < 2))
			{
				continue;
			}
			tried.add(spot);
			final Location at = new Location(spot[0], spot[1], spot[2]);
			final List<Location> way = way(x, y, z, at);
			final int length = way == null ? Integer.MAX_VALUE : length(x, y, way);
			if (length <= LONGEST)
			{
				// Поиск мог закончиться в 32 от края, за оградой. С последней доступной клетки поплавок до воды уже не достанет.
				final Location from = way.size() > 1 ? way.get(way.size() - 2) : new Location(x, y, z);
				if (geo.canMoveToTarget(from.getX(), from.getY(), from.getZ(), at.getX(), at.getY(), at.getZ(), 0))
				{
					shores.add(new Shore(at, turn, way, length));
				}
			}
		}
		shores.sort((a, b) -> Integer.compare(a.length(), b.length()));
		return shores;
	}

	static int length(int x, int y, List<Location> way)
	{
		double length = 0;
		for (Location point : way)
		{
			length += Math.hypot(point.getX() - x, point.getY() - y);
			x = point.getX();
			y = point.getY();
		}
		return (int) length;
	}

	/** Дорога посчитана от NPC. С того места, где стоит покупатель, до первого поворота может не быть прохода. */
	static List<Location> outward(int x, int y, int z, Shore shore, boolean atShop)
	{
		if (atShop && !shore.way().isEmpty())
		{
			final Location first = shore.way().getFirst();
			if (GeoEngine.getInstance().canMoveToTarget(x, y, z, first.getX(), first.getY(), first.getZ(), 0))
			{
				return shore.way();
			}
		}
		return way(x, y, z, shore.at());
	}

	/** Обратно можно встать рядом с торговцем, на его этаже. Точная клетка у прилавка бывает закрыта. */
	static List<Location> home(int x, int y, int z, Location keeper, int reach)
	{
		final List<Location> road = PhantomPath.near(x, y, z, keeper.getX(), keeper.getY(), keeper.getZ(), reach, 0, HOME_NODES, HOME_STEP, HOME_FLOOR).points();
		// Обычный поиск умеет ещё и подхватить дорогу, которой здесь ходил игрок.
		return road != null ? road : way(x, y, z, keeper);
	}

	/** @return та же дорога от берега к торговцу */
	static List<Location> back(List<Location> way, Location keeper)
	{
		final List<Location> back = new ArrayList<>(way.reversed());
		back.add(keeper);
		return List.copyOf(back);
	}

	/** @return дорога ногами, последняя точка — само место; {@code null} — не пройти */
	static List<Location> way(int x, int y, int z, Location to)
	{
		final List<Location> found = PhantomPath.find(x, y, z, to.getX(), to.getY(), to.getZ(), 32, 0);
		if (found == null)
		{
			return null;
		}
		final List<Location> way = new ArrayList<>(found);
		if (way.isEmpty() || (Math.hypot(way.get(way.size() - 1).getX() - to.getX(), way.get(way.size() - 1).getY() - to.getY()) > 8))
		{
			way.add(to);
		}
		return List.copyOf(way);
	}
}
