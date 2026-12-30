// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Mob;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Site;

/** Проверка одной цели на текущей геодате. Не запускает движение или телепорт и не списывает плату. */
final class PhantomCatacombRoads
{
	private static final int GATE_REACH = 95;
	private static final int AREA_REACH = 64;
	private static final int CELL = 16;

	private PhantomCatacombRoads()
	{
	}

	interface Terrain
	{
		Point floor(Point hint);

		boolean clear(Point from, Point to);

		List<Point> path(Point from, Point to, int reach, boolean wide);
	}

	/** Точки содержат начало и фактический конец. Сглаженный путь бывает односторонним. */
	record Leg(List<Point> points, boolean wide)
	{
		Point end()
		{
			return points.getLast();
		}
	}

	/** Соседние зоны в порядке прохода. Укрытие — кандидат на подходе, а не гарантия против движущихся мобов. */
	record Trip(Leg approach, Leg leave, Leg outside, List<String> through, List<String> returning, Point shelter)
	{
	}

	record Result(Trip trip, String reason)
	{
		private static Result skip(String reason)
		{
			return new Result(null, reason);
		}
	}

	/** Вызов только в потоке расчёта дорог, не в общем тике. Храним отдельно от спотов открытого мира. */
	static Result check(Terrain terrain, Site site, Area area, Point hint, int aggroCap, int reserve)
	{
		if ((reserve < 0) || (aggroCap < 0) || !site.areas().contains(area))
		{
			throw new IllegalArgumentException("Проверьте зону и отступ для группы");
		}
		final Point start = landing(terrain, site.entrance().to());
		final Point inner = landing(terrain, site.exit().at());
		final Point outside = landing(terrain, site.exit().to());
		final Point outer = landing(terrain, site.entrance().at());
		if ((start == null) || (inner == null) || (outside == null) || (outer == null))
		{
			return Result.skip("Нет пола у привратника или в месте высадки");
		}
		final Point goal = terrain.floor(hint);
		if ((goal == null) || !area.contains(goal))
		{
			return Result.skip("Точка вне контура или этажа спавна");
		}
		final Leg approach = find(terrain, start, goal, area);
		if (approach == null)
		{
			return Result.skip("Нет подхода от внутренней высадки");
		}
		final Leg leave = find(terrain, approach.end(), inner, null);
		if (leave == null)
		{
			return Result.skip("Нет пути от фактической точки к выходному привратнику");
		}
		final Leg shore = find(terrain, outside, outer, null);
		if (shore == null)
		{
			return Result.skip("Нет пути с наружной высадки к воротам");
		}
		final List<Mark> in = trace(approach);
		final List<Mark> out = trace(leave);
		final Point shelter = shelter(terrain, site, area, in, aggroCap, reserve);
		return new Result(new Trip(approach, leave, shore, crossed(site, in), crossed(site, out), shelter), "");
	}

	private static Point landing(Terrain terrain, Point hint)
	{
		final Point floor = terrain.floor(hint);
		return ((floor == null) || (Math.abs(floor.z() - hint.z()) > 64)) ? null : floor;
	}

	/** Перед уходом строим заново из текущего положения, включая уход после смены геодаты или двери. */
	static Leg toExit(Terrain terrain, Site site, Point current)
	{
		final Point start = landing(terrain, current);
		final Point gate = landing(terrain, site.exit().at());
		return ((start == null) || (gate == null)) ? null : find(terrain, start, gate, null);
	}

	private static Leg find(Terrain terrain, Point start, Point goal, Area area)
	{
		final int reach = area == null ? GATE_REACH : AREA_REACH;
		for (int attempt = 0; attempt < 2; attempt++)
		{
			final boolean wide = attempt != 0;
			final List<Point> raw = terrain.path(start, goal, reach, wide);
			if (raw == null)
			{
				continue;
			}
			final List<Point> points = new ArrayList<>();
			points.add(start);
			boolean valid = true;
			for (Point p : raw)
			{
				final Point from = points.getLast();
				if ((Math.abs(p.z() - start.z()) > 320) || (from.distance(p) > 1500) || !p.equals(terrain.floor(p)) || !terrain.clear(from, p))
				{
					valid = false;
					break;
				}
				points.add(p);
			}
			final Point end = points.getLast();
			if (valid && (end.distance(goal) <= reach) && (Math.abs(end.z() - goal.z()) <= 64)
				&& ((area == null) ? terrain.clear(end, goal) : area.contains(end)))
			{
				return new Leg(List.copyOf(points), wide);
			}
		}
		return null;
	}

	/** От какой точки и к какой проложено движение через эту отметку. */
	private record Mark(Point at, Point from, Point to)
	{
	}

	/** Пробы по линии через клетку. Не заменяют реальные узлы маршрута. */
	private static List<Mark> trace(Leg leg)
	{
		final List<Mark> marks = new ArrayList<>();
		final Point first = leg.points().getFirst();
		marks.add(new Mark(first, first, first));
		for (int i = 1; i < leg.points().size(); i++)
		{
			final Point a = leg.points().get(i - 1);
			final Point b = leg.points().get(i);
			final int steps = Math.max(1, (int) Math.ceil(a.distance(b) / CELL));
			for (int n = 1; n <= steps; n++)
			{
				final double t = (double) n / steps;
				final Point at = new Point(a.x() + (int) Math.round(t * (b.x() - a.x())), a.y() + (int) Math.round(t * (b.y() - a.y())),
					a.z() + (int) Math.round(t * (b.z() - a.z())));
				marks.add(new Mark(at, a, b));
			}
		}
		return marks;
	}

	private static List<String> crossed(Site site, List<Mark> marks)
	{
		final List<String> result = new ArrayList<>();
		for (Mark mark : marks)
		{
			for (Area zone : site.areas())
			{
				if (zone.contains(mark.at()) && (result.isEmpty() || !result.getLast().equals(zone.id())))
				{
					result.add(zone.id());
				}
			}
		}
		return List.copyOf(result);
	}

	/** Ищем до первого входа. Через чужой спавн или за пределы погони отводить нельзя. */
	private static Point shelter(Terrain terrain, Site site, Area area, List<Mark> marks, int aggroCap, int reserve)
	{
		int first = 0;
		while ((first < marks.size()) && !area.contains(marks.get(first).at()))
		{
			first++;
		}
		final int chase = area.mobs().stream().mapToInt(Mob::chase).min().orElse(0);
		for (int i = first - 1; i >= 0; i--)
		{
			final Mark mark = marks.get(i);
			final Point p = landing(terrain, mark.at());
			if ((p == null) || !area.onFloor(p.z()))
			{
				return null;
			}
			for (Point v : area.corners())
			{
				if ((p.distance(v) + reserve) >= chase)
				{
					return null;
				}
			}
			boolean clear = true;
			for (Area zone : site.areas())
			{
				if (!zone.onFloor(p.z()))
				{
					continue;
				}
				final double gap = zone.distance(p);
				if (gap == 0)
				{
					return null;
				}
				if (gap <= (aggroCap + reserve))
				{
					final int aggro = zone.mobs().stream().mapToInt(Mob::aggro).max().orElse(0);
					if (gap <= (Math.min(aggro, aggroCap) + reserve))
					{
						clear = false;
					}
				}
			}
			// Вставляемая остановка должна делить исходный отрезок на два проходимых.
			if (clear && terrain.clear(mark.from(), p) && terrain.clear(p, mark.to()))
			{
				return p;
			}
		}
		return null;
	}
}
