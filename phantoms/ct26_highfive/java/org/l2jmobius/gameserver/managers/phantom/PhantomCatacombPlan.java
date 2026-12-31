// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.Terrain;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.Trip;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Mob;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Site;

/** Кандидат для охоты. Бронь и фактическая проверка занятости — у группы при подходе. */
record PhantomCatacombPlan(Area area, Trip trip, List<Point> approach, int shelterIndex)
{
	PhantomCatacombPlan
	{
		approach = List.copyOf(approach);
		if ((shelterIndex < 0) || !approach.get(shelterIndex).equals(trip.shelter()) || !area.contains(approach.getLast()))
		{
			throw new IllegalArgumentException("Остановка до входа в зал потеряна");
		}
	}

	/** Предварительная сортировка по уровню мобов и длине пути до края, без поиска в геодате. */
	static List<Area> closest(Site site, int lowest, int highest, Set<String> skip)
	{
		final List<Area> choices = new ArrayList<>();
		for (Area item : site.areas())
		{
			if (skip.contains(item.id()))
			{
				continue;
			}
			final int min = item.mobs().stream().mapToInt(Mob::level).min().orElseThrow();
			final int max = item.mobs().stream().mapToInt(Mob::level).max().orElseThrow();
			// Как при подборе обычного спота для группы. Ни один монстр не слишком слаб
			// для старшего и не слишком силён для младшего.
			if ((min >= (highest - 5)) && (max <= (lowest + 3)))
			{
				choices.add(item);
			}
		}
		choices.sort(Comparator.comparingDouble(a -> a.distance(site.entrance().to())));
		return choices;
	}

	/** Вначале подходим со стороны входа, не ведём всю группу сразу через середину спавна.
	 * Находим ближайшую точку с запасом 32 (допуск ходьбы) и одной ячейкой геодаты.
	 * Это лишь кандидат. Для него заново проверяем пол, маршрут и обратный путь.
	 */
	static Point edge(Area area, Point entrance, Point center)
	{
		final Point from = new Point(entrance.x(), entrance.y(), center.z());
		if (area.contains(from) || !within(area, center))
		{
			return center;
		}
		Point outer = from;
		Point inner = center;
		while (outer.distance(inner) > 2)
		{
			final Point half = new Point((int) (((long) outer.x() + inner.x()) / 2),
				(int) (((long) outer.y() + inner.y()) / 2), center.z());
			if (within(area, half))
			{
				inner = half;
			}
			else
			{
				outer = half;
			}
		}
		return inner;
	}

	private static boolean within(Area area, Point point)
	{
		final int margin = 32 + 16;
		final int x = point.x();
		final int y = point.y();
		final int z = point.z();
		return area.contains(new Point(x - margin, y - margin, z)) && area.contains(new Point(x + margin, y - margin, z)) &&
			area.contains(new Point(x - margin, y + margin, z)) && area.contains(new Point(x + margin, y + margin, z));
	}

	/** Порядок точек сохраняется. Вставляем проверенную остановку на том же отрезке, где нашла её геодата. */
	static PhantomCatacombPlan find(Terrain terrain, Site site, Area area, int aggro, int reserve)
	{
		final List<Point> options = new ArrayList<>(area.probes());
		final Point near = edge(area, site.entrance().to(), options.getFirst());
		if (!near.equals(options.getFirst()))
		{
			options.addFirst(near);
		}
		for (Point target : options)
		{
			final Trip trip = PhantomCatacombRoads.check(terrain, site, area, target, aggro, reserve).trip();
			if ((trip == null) || (trip.shelter() == null) ||
				!trip.through().equals(List.of(area.id())) || !trip.returning().equals(List.of(area.id())))
			{
				continue;
			}
			final List<Point> path = new ArrayList<>(trip.approach().points());
			final Point pause = trip.shelter();
			for (int i = 1; i < path.size(); i++)
			{
				final Point prev = path.get(i - 1);
				final Point next = path.get(i);
				if (area.contains(prev))
				{
					break;
				}
				// Образец на линии округлён в целые мировые координаты.
				if ((prev.distance(pause) + pause.distance(next) - prev.distance(next) > 2) ||
					!terrain.clear(prev, pause) || !terrain.clear(pause, next))
				{
					continue;
				}
				if (!pause.equals(prev) && !pause.equals(next))
				{
					path.add(i, pause);
				}
				return new PhantomCatacombPlan(area, trip, path, pause.equals(prev) ? i - 1 : i);
			}
		}
		return null;
	}
}
