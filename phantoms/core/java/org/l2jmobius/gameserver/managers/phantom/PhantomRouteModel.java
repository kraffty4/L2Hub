// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Память маршрутов без сервера: след живого игрока, копилка дорог к NPC и на споты, счёт удач и неудач (docs/PHANTOMS.md, раздел 4.199).
 * Проходимость по геодате проверяет {@link PhantomRoutes}; здесь — что считать дорогой, что с чем сливать и что забывать.
 */
final class PhantomRouteModel
{
	/** Всего дорог и дорог к одной цели. */
	static final int MAX_ROUTES = 400;
	static final int MAX_PER_GOAL = 3;
	static final int MAX_POINTS = 48;
	/** Короче — Mobius дойдёт сам, длиннее — уже прогулка, а не дорога. */
	static final int MIN_LENGTH = 300;
	static final int MAX_LENGTH = 20000;
	/** Столько разных пешек не дошли подряд — дорога выбывает. */
	static final int MAX_FAILERS = 3;
	/** Выбывшую не заводим заново, иначе следующий же проход игрока вернул бы её. */
	static final long RETIRED_FOR = 7 * 86400000L;
	/** Цели ближе этого и на том же этаже — одна: пешка встаёт рядом с NPC, а не на его точку. */
	static final int SAME_GOAL = 260;
	static final int SAME_FLOOR = 200;
	/** Начало новой дороги ближе этого к старой — та же дорога. */
	private static final int SAME_WAY = 500;

	record Point(int x, int y, int z)
	{
		double flat(Point other)
		{
			return Math.hypot(x - other.x, y - other.y);
		}

		boolean near(Point other, int range, int floor)
		{
			return (flat(other) <= range) && (Math.abs(z - other.z) <= floor);
		}
	}

	private PhantomRouteModel()
	{
	}

	static double length(List<Point> points)
	{
		double length = 0;
		for (int i = 1; i < points.size(); i++)
		{
			length += points.get(i - 1).flat(points.get(i));
		}
		return length;
	}

	// ---------- След ----------

	/** След одного живого игрока, только в памяти. Рвётся на всём, что не ходьба. */
	static final class Trail
	{
		private static final int SAMPLES = 900;
		private static final int SPACING = 60;
		/** Запас на рывок умением и неровный шаг таймера: рывок по проходимому месту — та же дорога, сквозь стену его отсеет геодата. */
		private static final int SLACK = 250;
		private static final long STALE = 5000;

		private final ArrayDeque<Point> _points = new ArrayDeque<>();
		private Point _last;
		private long _lastAt;
		private int _instance;

		/**
		 * @param walking на своих ногах или верхом по земле: не полёт, не корабль, не телепорт, живой
		 * @param speed скорость, единиц в секунду
		 * @return след оборвался
		 */
		boolean step(Point at, int instance, boolean walking, double speed, long now)
		{
			if (!walking || (instance != 0))
			{
				clear();
				return true;
			}
			boolean torn = false;
			final long gap = now - _lastAt;
			if ((_last == null) || (instance != _instance) || (gap <= 0) || (gap > STALE) || (at.flat(_last) > (((speed * gap) / 1000 * 1.5) + SLACK)))
			{
				// Телепорт, призыв, вход в мир: прежний путь сюда не ведёт.
				torn = _last != null;
				_points.clear();
				_points.add(at);
			}
			else if (at.flat(_points.getLast()) >= SPACING)
			{
				_points.add(at);
				if (_points.size() > SAMPLES)
				{
					_points.removeFirst();
				}
			}
			_last = at;
			_lastAt = now;
			_instance = instance;
			return torn;
		}

		/** Прошёл хоть что-то похожее на дорогу. Дёшево, без разбора петель. */
		boolean walked()
		{
			return (_points.size() * SPACING) >= MIN_LENGTH;
		}

		void clear()
		{
			_points.clear();
			_last = null;
		}

		/** След до нынешнего места без петель, не длиннее {@value PhantomRouteModel#MAX_LENGTH}. */
		List<Point> path()
		{
			final List<Point> path = new ArrayList<>(_points);
			if ((_last != null) && !path.isEmpty() && !path.get(path.size() - 1).equals(_last))
			{
				path.add(_last);
			}
			return straighten(path);
		}
	}

	/** Вернулся туда, где уже был, — петля между этими местами дороге не нужна. Идём от цели назад и лишнее не тащим. */
	static List<Point> straighten(List<Point> path)
	{
		final ArrayDeque<Point> kept = new ArrayDeque<>();
		double length = 0;
		int i = path.size() - 1;
		while (i >= 0)
		{
			final Point at = path.get(i);
			if (!kept.isEmpty())
			{
				length += at.flat(kept.getFirst());
				if (length > MAX_LENGTH)
				{
					break;
				}
			}
			kept.addFirst(at);
			int next = i - 1;
			for (int k = 0; k < (i - 1); k++)
			{
				if (path.get(k).near(at, 80, 40))
				{
					next = k;
					break;
				}
			}
			i = next;
		}
		return new ArrayList<>(kept);
	}

	// ---------- Дорога ----------

	static final class Route
	{
		final int id;
		/** Имя NPC или спота — только для журнала. */
		final String name;
		final Point goal;
		List<Point> points;
		/** Какие карты были при проверке: «регион:сумма». */
		String maps;
		int passes;
		int uses;
		long usedAt;
		/** Не прошла проверку на картах {@link #maps}: ждёт прежних карт или нового прохода. */
		boolean blocked;
		/** Когда выбыла; 0 — годна. */
		long retiredAt;
		final Set<Integer> failers = new HashSet<>();

		Route(int id, String name, Point goal, List<Point> points, String maps, long now)
		{
			this.id = id;
			this.name = name;
			this.goal = goal;
			this.points = List.copyOf(points);
			this.maps = maps;
			passes = 1;
			usedAt = now;
		}

		boolean usable()
		{
			return !blocked && (retiredAt == 0);
		}

		private void fresh(List<Point> way, String now)
		{
			points = List.copyOf(way);
			maps = now;
			blocked = false;
			failers.clear();
		}
	}

	// ---------- Копилка ----------

	static final class Book
	{
		private final TreeMap<Integer, Route> _routes = new TreeMap<>();
		private final Set<Integer> _dirty = new HashSet<>();
		private final Set<Integer> _gone = new HashSet<>();
		private int _nextId = 1;

		/** Живой прошёл к цели. Дорога уже проверена по геодате.
		 * @return новая или изменённая дорога; {@code null} — такая уже есть или недавно выбыла */
		Route learn(String name, Point goal, List<Point> way, String maps, long now)
		{
			final double length = length(way);
			if ((way.size() < 2) || (way.size() > MAX_POINTS) || (length < MIN_LENGTH) || (length > MAX_LENGTH))
			{
				return null;
			}
			final List<Route> known = to(goal);
			for (Route route : known)
			{
				final boolean longer = touches(way, route.points.get(0));
				if (!longer && !touches(route.points, way.get(0)))
				{
					continue;
				}
				if (route.retiredAt != 0)
				{
					if ((now - route.retiredAt) < RETIRED_FOR)
					{
						return null;
					}
				}
				// Прежняя целиком внутри новой, перестала проходить или новая заметно короче — берём новую.
				final boolean same = longer && touches(route.points, way.get(0));
				final boolean better = !route.usable() || (longer && !same) || (same && (length < (length(route.points) * 0.9)));
				if (route.retiredAt != 0)
				{
					route.retiredAt = 0;
					route.passes = 0;
				}
				route.passes++;
				route.usedAt = now;
				_dirty.add(route.id);
				if (better)
				{
					route.fresh(way, maps);
					return route;
				}
				return null;
			}
			if (known.size() >= MAX_PER_GOAL)
			{
				drop(weakest(known, now));
			}
			if (_routes.size() >= MAX_ROUTES)
			{
				drop(weakest(_routes.values(), now));
			}
			final Route route = new Route(_nextId++, name, goal, way, maps, now);
			_routes.put(route.id, route);
			_dirty.add(route.id);
			return route;
		}

		private static boolean touches(List<Point> way, Point start)
		{
			for (int i = 1; i < way.size(); i++)
			{
				final Point from = way.get(i - 1);
				final Point to = way.get(i);
				final double dx = to.x - from.x;
				final double dy = to.y - from.y;
				final double share = Math.max(0, Math.min(1, (((start.x - from.x) * dx) + ((start.y - from.y) * dy)) / Math.max(1, (dx * dx) + (dy * dy))));
				if (new Point((int) (from.x + (dx * share)), (int) (from.y + (dy * share)), (int) (from.z + ((to.z - from.z) * share))).near(start, SAME_WAY, SAME_FLOOR))
				{
					return true;
				}
			}
			return false;
		}

		/** Свежая выбывшая держится до срока, иначе её тут же выучат снова; дальше — непроходимые, редкие, давние. */
		private static Route weakest(Iterable<Route> routes, long now)
		{
			final Comparator<Route> order = Comparator.comparingInt((Route route) -> route.blocked || ((route.retiredAt != 0) && ((now - route.retiredAt) >= RETIRED_FOR)) ? 0 : 1)
				.thenComparingInt(route -> Math.min(20, route.passes + route.uses)).thenComparingLong(route -> route.usedAt);
			Route weakest = null;
			for (Route route : routes)
			{
				if ((weakest == null) || (order.compare(route, weakest) < 0))
				{
					weakest = route;
				}
			}
			return weakest;
		}

		private void drop(Route route)
		{
			_routes.remove(route.id);
			_dirty.remove(route.id);
			_gone.add(route.id);
		}

		/** Все дороги к цели, годные и нет. */
		List<Route> to(Point goal)
		{
			final List<Route> found = new ArrayList<>();
			for (Route route : _routes.values())
			{
				if (route.goal.near(goal, SAME_GOAL, SAME_FLOOR))
				{
					found.add(route);
				}
			}
			return found;
		}

		Route get(int id)
		{
			return _routes.get(id);
		}

		int size()
		{
			return _routes.size();
		}

		/** Из базы, без пометки «сохранить». */
		void put(Route route)
		{
			_routes.put(route.id, route);
			_nextId = Math.max(_nextId, route.id + 1);
		}

		/** Пешка дошла: прежние неудачи были случайными. */
		void arrived(int id, long now)
		{
			final Route route = _routes.get(id);
			if (route != null)
			{
				route.uses++;
				route.usedAt = now;
				route.failers.clear();
				_dirty.add(id);
			}
		}

		/** @return выбыла этой неудачей */
		boolean failed(int id, int pawn, long now)
		{
			final Route route = _routes.get(id);
			if ((route == null) || (route.retiredAt != 0) || !route.failers.add(pawn))
			{
				return false;
			}
			_dirty.add(id);
			if (route.failers.size() < MAX_FAILERS)
			{
				return false;
			}
			route.retiredAt = now;
			return true;
		}

		/** Карты сменились, дорогу прошли заново по новой геодате. Прежние удачи и неудачи были на других картах. */
		void rechecked(int id, String maps, boolean passes)
		{
			final Route route = _routes.get(id);
			if (route == null)
			{
				return;
			}
			route.maps = maps;
			route.blocked = !passes;
			route.retiredAt = 0;
			route.failers.clear();
			route.passes = Math.min(route.passes, 1);
			route.uses = 0;
			_dirty.add(id);
		}

		/** Что записать в базу; {@code gone} пополняется тем, что стереть. */
		List<Route> takeDirty(Set<Integer> gone)
		{
			final List<Route> dirty = new ArrayList<>();
			for (int id : _dirty)
			{
				dirty.add(_routes.get(id));
			}
			gone.addAll(_gone);
			_dirty.clear();
			_gone.clear();
			return dirty;
		}

		/** База не ответила: записать в другой раз. */
		void giveBack(List<Integer> dirty, Set<Integer> gone)
		{
			for (int id : dirty)
			{
				if (_routes.containsKey(id))
				{
					_dirty.add(id);
				}
			}
			for (int id : gone)
			{
				if (!_routes.containsKey(id))
				{
					_gone.add(id);
				}
			}
		}
	}

	// ---------- Кто идёт ----------

	enum Outcome
	{
		GOING,
		ARRIVED,
		/** Дорога ни при чём: телепорт, смерть, другие дела, вышло время. */
		LEFT
	}

	/** Пешка на выученной дороге. Дошла — видно по месту, а о том, что встала, говорит тот, кто её ведёт. */
	static final class Walk
	{
		private static final int REACH = 200;
		/** Дальше четверти часа не следим. */
		private static final long LIMIT = 900000;

		final int routeId;
		private final Point _end;
		private final int _reach;
		private final long _since;
		private final Trail _trail = new Trail();

		/** @param reach радиус спота: охотник останавливается, не доходя до точки */
		Walk(int routeId, Point end, int reach, long now)
		{
			this.routeId = routeId;
			_end = end;
			_reach = Math.max(REACH, (int) (reach * 1.3));
			_since = now;
		}

		Outcome step(Point at, int instance, boolean walking, double speed, long now)
		{
			if (_trail.step(at, instance, walking, speed, now) || ((now - _since) > LIMIT))
			{
				return Outcome.LEFT;
			}
			return at.near(_end, _reach, 2 * SAME_FLOOR) ? Outcome.ARRIVED : Outcome.GOING;
		}
	}

	// ---------- Запись ----------

	static String encode(List<Point> points)
	{
		final StringBuilder sb = new StringBuilder();
		for (Point point : points)
		{
			sb.append(sb.length() > 0 ? ";" : "").append(point.x()).append(',').append(point.y()).append(',').append(point.z());
		}
		return sb.toString();
	}

	/** @return точки или {@code null}, если запись испорчена */
	static List<Point> decode(String text)
	{
		final List<Point> points = new ArrayList<>();
		try
		{
			for (String row : text.split(";"))
			{
				final String[] fields = row.split(",", -1);
				if (fields.length != 3)
				{
					return null;
				}
				points.add(new Point(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2])));
			}
		}
		catch (NumberFormatException e)
		{
			return null;
		}
		return (points.size() < 2) || (points.size() > MAX_POINTS) ? null : points;
	}

	static String encodeFailers(Set<Integer> failers)
	{
		final StringBuilder sb = new StringBuilder();
		failers.forEach(id -> sb.append(sb.length() > 0 ? "," : "").append(id));
		return sb.toString();
	}

	static void decodeFailers(String text, Set<Integer> failers)
	{
		for (String id : text.split(","))
		{
			try
			{
				failers.add(Integer.parseInt(id));
			}
			catch (NumberFormatException e)
			{
				// Пусто или испорчено: одна неудача ничего не решает.
			}
		}
	}

	/** Регион карты, как в имени файла геодаты: 20_21. */
	static String region(int x, int y)
	{
		return ((x >> 15) + 20) + "_" + ((y >> 15) + 18);
	}

	/** Регионы, через которые идёт дорога. */
	static Set<String> regions(List<Point> points)
	{
		final Set<String> regions = new TreeSet<>();
		Point from = points.get(0);
		for (Point to : points)
		{
			final int steps = 1 + (int) (from.flat(to) / 500);
			for (int i = 0; i <= steps; i++)
			{
				regions.add(region(from.x + (((to.x - from.x) * i) / steps), from.y + (((to.y - from.y) * i) / steps)));
			}
			from = to;
		}
		return regions;
	}
}
