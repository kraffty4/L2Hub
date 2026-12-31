// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.Terrain;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Water;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** От берега до внешнего привратника. Путь обратно ищется заново с места высадки после выхода. */
final class PhantomCatacombSwim
{
	private PhantomCatacombSwim()
	{
	}

	// Creature.moveToLocation ограничивает один шаг в воде по горизонтали.
	private static final int LIMIT = 700;

	record Way(List<Point> stops, int dive)
	{
		Way
		{
			stops = List.copyOf(stops);
			if ((dive <= 0) || (dive >= (stops.size() - 2)))
			{
				throw new IllegalArgumentException("Не хватает пути до воды или после неё");
			}
			for (int i = 1; i < stops.size(); i++)
			{
				final double length = stops.get(i).distance(stops.get(i - 1));
				if ((length < 1) || (length > LIMIT))
				{
					throw new IllegalArgumentException("Шаг в воде не пройдёт");
				}
			}
		}

		double length()
		{
			double result = 0;
			for (int i = 1; i < stops.size(); i++)
			{
				final Point a = stops.get(i - 1);
				final Point b = stops.get(i);
				result += Math.hypot(a.distance(b), (double) a.z() - b.z());
			}
			return result;
		}

		/** С запасом, считая оба сухих участка по скорости плавания и до одного тика между командами. */
		long budget(double speed, long tick)
		{
			if (!Double.isFinite(speed) || (speed <= 0) || (tick <= 0) || (tick > (Long.MAX_VALUE / stops.size())))
			{
				return Long.MAX_VALUE;
			}
			final double ms = Math.ceil((length() * 1000) / speed) + (stops.size() * tick);
			return (long) ms;
		}
	}

	record Passage(Way into, Way back)
	{
	}

	/**
	 * Время задачи воды в Player фиксируется при погружении. Бонус, который истечёт ещё до входа в воду,
	 * не учитываем. Принимаем решение на берегу, повторно сверяем после применения предмета.
	 */
	record Breath(double speed, long normal, long active, long effectLeft)
	{
		boolean enough(Way way, long tick)
		{
			final long need = way.budget(speed, tick);
			return (need < Long.MAX_VALUE) && ((normal > need) || ((active > need) && (effectLeft > need)));
		}

		/** На обратный путь учитываем только постоянное дыхание. Длительность охоты заранее не известна. */
		int potions(Passage passage, long tick)
		{
			final int in = enough(passage.into(), tick) ? 0 : 1;
			return in + (normal > passage.back().budget(speed, tick) ? 0 : 1);
		}
	}

	private static Point cell(Terrain terrain, int x, int y, int z)
	{
		return terrain.floor(new Point(((x >> 4) << 4) + 8, ((y >> 4) << 4) + 8, z));
	}

	/**
	 * Два разных слоя одной шахты. Диагональ целиком лежит в выпуклом объёме и имеет
	 * ненулевую проекцию. Вертикальный шаг ядро принимает только у летящего персонажа.
	 */
	static Passage plan(Terrain terrain, Route route)
	{
		final Water shaft = route.shaft();
		final Point center = shaft.center(shaft.low().z());
		final Point low = cell(terrain, center.x(), center.y(), center.z());
		final Point shore = terrain.floor(route.shore());
		final Point gate = terrain.floor(route.site().entrance().at());
		final Point exit = terrain.floor(route.site().exit().to());
		if ((low == null) || !shaft.contains(low) || (shore == null) || (gate == null) || (exit == null) ||
			(Math.abs(shore.z() - route.shore().z()) > 256) || (Math.abs(gate.z() - route.site().entrance().at().z()) > 128) ||
			(Math.abs(exit.z() - route.site().exit().to().z()) > 128))
		{
			return null;
		}
		final List<Point> candidates = new ArrayList<>();
		// Пробуем край колодца с разных сторон, с запасом от границы зоны и ближайшим к берегу первым.
		for (int side : new int[] { -1, 1 })
		{
			final int x = center.x() + ((side * (shaft.high().x() - shaft.low().x())) / 3);
			final int y = center.y() + ((side * (shaft.high().y() - shaft.low().y())) / 3);
			candidates.add(cell(terrain, x, center.y(), shaft.high().z()));
			candidates.add(cell(terrain, center.x(), y, shaft.high().z()));
		}
		candidates.removeIf(p -> (p == null) || !shaft.contains(p) || (Math.abs(p.z() - shaft.high().z()) > 320) ||
			(p.distance(low) > LIMIT) || (p.distance(low) < 1));
		candidates.sort(Comparator.comparingDouble(shore::distance));
		final List<Point> lower = steps(terrain, low, gate);
		final List<Point> returnLower = steps(terrain, exit, low);
		if ((lower == null) || (returnLower == null))
		{
			return null;
		}
		for (Point upper : candidates)
		{
			final List<Point> first = steps(terrain, shore, upper);
			final List<Point> last = steps(terrain, upper, shore);
			if ((first != null) && (last != null))
			{
				return new Passage(together(first, lower), together(returnLower, last));
			}
		}
		return null;
	}

	private static Way together(List<Point> a, List<Point> b)
	{
		final List<Point> full = new ArrayList<>(a);
		full.addAll(b);
		return new Way(full, a.size() - 1);
	}

	private static List<Point> steps(Terrain terrain, Point from, Point to)
	{
		for (boolean wide : new boolean[] { false, true })
		{
			final List<Point> raw = terrain.path(from, to, 16, wide);
			if (raw == null)
			{
				continue;
			}
			final List<Point> result = new ArrayList<>();
			result.add(from);
			boolean ok = true;
			for (Point p : raw)
			{
				if ((Math.abs(p.z() - from.z()) > 1024) || !append(terrain, result, p))
				{
					ok = false;
					break;
				}
			}
			if (ok && append(terrain, result, to) && (result.size() > 1))
			{
				return result;
			}
		}
		return null;
	}

	/** Проверяем каждый отрезок на текущих дверях и направлении. Длинный отрезок дробим до команды движения. */
	private static boolean append(Terrain terrain, List<Point> path, Point goal)
	{
		final Point start = path.getLast();
		if (start.equals(goal))
		{
			return true;
		}
		final int pieces = Math.max(1, (int) Math.ceil(start.distance(goal) / LIMIT));
		for (int i = 1; i <= pieces; i++)
		{
			final double f = i / (double) pieces;
			final Point next = i == pieces ? goal : terrain.floor(new Point(
				start.x() + (int) Math.round((goal.x() - start.x()) * f),
				start.y() + (int) Math.round((goal.y() - start.y()) * f),
				start.z() + (int) Math.round((goal.z() - start.z()) * f)));
			final Point last = path.getLast();
			if ((next == null) || !next.equals(terrain.floor(next)) || (next.distance(last) < 1) ||
				(next.distance(last) > LIMIT) || !terrain.clear(last, next))
			{
				return false;
			}
			path.add(next);
		}
		return true;
	}
}
