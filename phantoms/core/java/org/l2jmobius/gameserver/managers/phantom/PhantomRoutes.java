// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.CRC32;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomLearningModel.Lesson;
import org.l2jmobius.gameserver.managers.phantom.PhantomRouteModel.Book;
import org.l2jmobius.gameserver.managers.phantom.PhantomRouteModel.Outcome;
import org.l2jmobius.gameserver.managers.phantom.PhantomRouteModel.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomRouteModel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomRouteModel.Trail;
import org.l2jmobius.gameserver.managers.phantom.PhantomRouteModel.Walk;

/**
 * L2Hub: память маршрутов (docs/PHANTOMS.md, раздел 4.199; ключ {@code HunterRouteMemory}, по умолчанию выключен).
 * Живой дошёл ногами до NPC, с которым говорил, или до спота — дорога запоминается без имени игрока. Пешке она достаётся, только когда {@link PhantomPath} пути не нашёл,
 * и только если каждый отрезок проходим сейчас по геодате. Сменились карты — дорога и опыт спота перепроверяются.
 */
public final class PhantomRoutes
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRoutes.class.getName());

	private static final String TAIL = " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
	private static final String ROUTES_TABLE = "CREATE TABLE IF NOT EXISTS l2hub_routes (id INT NOT NULL PRIMARY KEY, name VARCHAR(80) NOT NULL, goal VARCHAR(40) NOT NULL, points VARCHAR(1200) NOT NULL, maps VARCHAR(400) NOT NULL, passes INT NOT NULL, uses INT NOT NULL, used_at BIGINT NOT NULL, blocked INT NOT NULL, retired_at BIGINT NOT NULL, failers VARCHAR(60) NOT NULL)" + TAIL;
	/** Когда у региона появились нынешние карты; 0 — с первого запуска с ключом, о прежних неизвестно. */
	private static final String MAPS_TABLE = "CREATE TABLE IF NOT EXISTS l2hub_route_maps (region VARCHAR(8) NOT NULL PRIMARY KEY, crc VARCHAR(8) NOT NULL, since BIGINT NOT NULL)" + TAIL;

	private static final long TICK = 1000;
	private static final long SPOT_CHECK = 5000;
	private static final long SAVE_INTERVAL = 60000;
	/** Один игрок у одной цели — не чаще. */
	private static final long SAME_ARRIVAL = 600000;
	private static final int NPC_REACH = 200;
	private static final int FLOOR = 100;
	/** Пробежал через спот мимо — не считается: пробыл столько. */
	private static final long SPOT_STAY = 10000;
	private static final int CELL = 16;
	/** За шаг в клетку вниз больше — обрыв, а не склон: крутая дорога у Руны теряет до 72. Вверх Mobius сам не пускает выше 40. */
	private static final int DROP = 80;
	/** Обход угла между двумя замерами: столько клеток. */
	private static final int AROUND_STEPS = 1500;
	private static final int SEGMENT = 1500;
	/** С пешкой до дороги: не дальше, столько точек примерить прямо и столько — поиском. */
	private static final int JOIN_RANGE = 3000;
	private static final int JOIN_STRAIGHT = 8;
	private static final int JOIN_SEARCH = 2;

	/** Маршрут пешки по выученной дороге: по нему видно, чья это заслуга и чья неудача. */
	private static final class Learned extends ArrayList<Location>
	{
		private static final long serialVersionUID = 1L;
		private final transient Route route;
		private final int reach;

		Learned(Route route, int reach)
		{
			this.route = route;
			this.reach = reach;
		}
	}

	private static final class Tracked
	{
		final Trail trail = new Trail();
		/** Цель → когда о ней уже сказано. */
		final Map<Object, Long> told = new HashMap<>();
		HuntSpot spot;
		long spotSince;
	}

	private final Book _book = new Book();
	private final Map<Integer, Tracked> _players = new ConcurrentHashMap<>();
	private final Map<Integer, Walk> _walks = new ConcurrentHashMap<>();
	private final Map<String, String> _crc = new ConcurrentHashMap<>();
	/** Регион → когда сменились его карты. Только сменившиеся. */
	private volatile Map<String, Long> _changed = Map.of();
	private volatile boolean _ready;
	private boolean _loading;
	private boolean _running;
	private long _nextSpots;
	private long _nextSave;
	private int _found;
	private int _refused;

	private PhantomRoutes()
	{
	}

	private static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_ROUTE_MEMORY;
	}

	// ---------- Врезки ----------

	/** Раз в проверку настроек (10 с): завести память и секундный тик. */
	static void control()
	{
		if (enabled())
		{
			getInstance().start();
		}
	}

	private synchronized void start()
	{
		if (!_ready && !_loading)
		{
			_loading = true;
			PhantomArchive.plain("routes", 1, this::load);
		}
		if (_ready && !_running)
		{
			_running = true;
			ThreadPool.scheduleAtFixedRate(this::tick, TICK, TICK);
		}
	}

	/** Обычный поиск пути не справился ({@link PhantomPath}). @return дорога, пройденная живым, или {@code null} */
	static List<Location> instead(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId)
	{
		return enabled() && (instanceId == 0) ? getInstance().find(new Point(sx, sy, sz), new Point(tx, ty, tz), reach) : null;
	}

	/** Пешка пошла по маршруту. Любому, не только выученному: прежняя дорога на этом кончилась. */
	static void follow(Player pawn, List<Location> way)
	{
		if (!enabled())
		{
			return;
		}
		final Map<Integer, Walk> walks = getInstance()._walks;
		if ((way instanceof Learned learned) && !learned.isEmpty())
		{
			walks.put(pawn.getObjectId(), new Walk(learned.route.id, point(learned.get(learned.size() - 1)), learned.reach, System.currentTimeMillis()));
			LOGGER.info("PhantomRoutes: " + pawn.getName() + " takes the way of players to " + learned.route.name + " (" + learned.size() + " points, #" + learned.route.id + ").");
		}
		else
		{
			walks.remove(pawn.getObjectId());
		}
	}

	/** Пешка встала на маршруте, хотя шла к точке. В бою и обездвиженной дорога ни при чём. */
	static void stuck(Player pawn)
	{
		if (enabled() && !pawn.isInCombat() && !pawn.isMovementDisabled() && !pawn.isDead())
		{
			getInstance().fail(pawn);
		}
	}

	private void fail(Player pawn)
	{
		final Walk walk = _walks.remove(pawn.getObjectId());
		if (walk == null)
		{
			return;
		}
		final boolean retired;
		final Route route;
		synchronized (this)
		{
			retired = _book.failed(walk.routeId, pawn.getObjectId(), System.currentTimeMillis());
			route = _book.get(walk.routeId);
		}
		if (route != null)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + pawn.getName() + " got stuck at " + pawn.getX() + ", " + pawn.getY() + ", " + pawn.getZ() + " on the way of players to " + route.name + " (#" + route.id + ")" + (retired ? ", the way is retired" : "") + ".");
		}
	}

	/**
	 * Опыт спота с других карт: мобы, проходы и обрывы могли измениться, поэтому прежняя уверенность снимается, а оценка остаётся первой догадкой.
	 * Дёшево: пока карты не менялись, ничего не делает.
	 */
	static void recheck(Map<String, Lesson> spots)
	{
		final Map<String, Long> changed = enabled() ? getInstance()._changed : Map.of();
		if (changed.isEmpty())
		{
			return;
		}
		spots.replaceAll((name, lesson) -> (lesson.attempts > 1) && (lesson.updated < changed.getOrDefault(name, 0L)) ? PhantomLearningModel.doubt(lesson) : lesson);
	}

	// ---------- Живые игроки и идущие пешки ----------

	private void tick()
	{
		try
		{
			final long now = System.currentTimeMillis();
			if (now >= _nextSave)
			{
				_nextSave = now + SAVE_INTERVAL;
				save();
			}
			if (!enabled())
			{
				_players.clear();
				_walks.clear();
				return;
			}
			final boolean spots = now >= _nextSpots;
			if (spots)
			{
				_nextSpots = now + SPOT_CHECK;
			}
			final Set<Integer> online = new HashSet<>();
			final Set<Integer> walking = new HashSet<>();
			for (Player player : World.getPlayers())
			{
				if (_walks.containsKey(player.getObjectId()))
				{
					walking.add(player.getObjectId());
					walk(player, now);
				}
				else if (PhantomNear.isVisibleHuman(player))
				{
					online.add(player.getObjectId());
					watch(player, spots, now);
				}
			}
			_players.keySet().retainAll(online);
			// Вышла из мира на полпути. Кто встал на дорогу за время обхода, того увидим в следующий раз.
			_walks.entrySet().removeIf(entry -> !walking.contains(entry.getKey()) && (World.getPlayer(entry.getKey()) == null));
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": tick failed.", e);
		}
	}

	private static boolean onFoot(Player player)
	{
		return !player.isDead() && !player.isTeleporting() && !player.isFlying() && !player.isInVehicle();
	}

	private void walk(Player pawn, long now)
	{
		final Walk walk = _walks.get(pawn.getObjectId());
		final Outcome outcome = walk == null ? Outcome.LEFT : walk.step(point(pawn.getLocation()), pawn.getInstanceId(), onFoot(pawn), pawn.getMoveSpeed(), now);
		if ((outcome == Outcome.GOING) || !_walks.remove(pawn.getObjectId(), walk) || (outcome != Outcome.ARRIVED))
		{
			return;
		}
		final Route route;
		synchronized (this)
		{
			_book.arrived(walk.routeId, now);
			route = _book.get(walk.routeId);
		}
		if (route != null)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + pawn.getName() + " reached " + route.name + " by the way of players (#" + route.id + ", " + route.uses + " times).");
		}
	}

	private void watch(Player player, boolean spots, long now)
	{
		final Tracked tracked = _players.computeIfAbsent(player.getObjectId(), id -> new Tracked());
		tracked.trail.step(point(player.getLocation()), player.getInstanceId(), onFoot(player), player.getMoveSpeed(), now);
		if (player.getInstanceId() != 0)
		{
			return;
		}
		// С этим NPC игрок говорил и стоит рядом: дошёл.
		final Npc npc = player.getLastFolkNPC();
		if ((npc != null) && (npc.getInstanceId() == 0) && (player.calculateDistance2D(npc) <= NPC_REACH) && (Math.abs(npc.getZ() - player.getZ()) <= FLOOR))
		{
			came(tracked, npc.getObjectId(), npc.getName(), point(npc.getLocation()), now);
		}
		if (spots)
		{
			spot(tracked, player, now);
		}
		if (tracked.told.size() > 200)
		{
			tracked.told.values().removeIf(at -> (now - at) >= SAME_ARRIVAL);
		}
	}

	private void spot(Tracked tracked, Player player, long now)
	{
		HuntSpot here = null;
		double best = Double.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			final double distance = player.calculateDistance2D(spot.entry);
			if ((distance <= spot.radius) && (distance < best) && (Math.abs(spot.entry.getZ() - player.getZ()) <= PhantomRouteModel.SAME_FLOOR))
			{
				here = spot;
				best = distance;
			}
		}
		if (here != tracked.spot)
		{
			tracked.spot = here;
			tracked.spotSince = now;
		}
		else if ((here != null) && ((now - tracked.spotSince) >= SPOT_STAY) && !player.isDead())
		{
			came(tracked, here, here.name, point(here.entry), now);
		}
	}

	private void came(Tracked tracked, Object key, String name, Point goal, long now)
	{
		final Long told = tracked.told.get(key);
		if (((told != null) && ((now - told) < SAME_ARRIVAL)) || !tracked.trail.walked())
		{
			return;
		}
		tracked.told.put(key, now);
		final List<Point> path = tracked.trail.path();
		if (PhantomRouteModel.length(path) >= PhantomRouteModel.MIN_LENGTH)
		{
			// Проверка по геодате — тысячи клеток: вне тика.
			ThreadPool.execute(() -> learn(name, goal, path, now));
		}
	}

	private void learn(String name, Point goal, List<Point> path, long now)
	{
		try
		{
			final List<Point> way = verified(path);
			if (PhantomRouteModel.length(way) < PhantomRouteModel.MIN_LENGTH)
			{
				return;
			}
			final Route route;
			synchronized (this)
			{
				route = _book.learn(name, goal, way, maps(way), now);
			}
			if (route != null)
			{
				LOGGER.info(getClass().getSimpleName() + ": remembered the way to " + name + ": " + way.size() + " points, " + (int) PhantomRouteModel.length(way) + " long (#" + route.id + ").");
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": the way to " + name + " is not checked.", e);
		}
	}

	// ---------- Геодата ----------

	private static Point point(Location at)
	{
		return new Point(at.getX(), at.getY(), at.getZ());
	}

	/**
	 * Проверенный хвост следа, от цели назад до первого места, где игрок прошёл не так, как пройдёт пешка: дверь, прыжок с обрыва, вода, стена, дыра в геодате. Прямые отрезки — до {@value #SEGMENT}.
	 */
	static List<Point> verified(List<Point> path)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final List<Point> raw = new ArrayList<>();
		for (int i = path.size() - 1; i >= 0; i--)
		{
			final Point at = path.get(i);
			if (!stands(geo, at))
			{
				break;
			}
			if (!raw.isEmpty())
			{
				final Point next = raw.get(0);
				if (!passes(geo, at, next, true))
				{
					// Между замерами секунда бега: угол дома срезан прямой. Путь вокруг — не длиннее двойного.
					final List<Point> around = around(geo, at, next);
					if (around == null)
					{
						break;
					}
					raw.addAll(0, around);
				}
			}
			raw.add(0, at);
		}
		if (raw.size() < 2)
		{
			return List.of();
		}
		final List<Point> way = new ArrayList<>();
		way.add(raw.get(0));
		int current = 0;
		while (current < (raw.size() - 1))
		{
			int best = current + 1;
			for (int k = raw.size() - 1; k > (current + 1); k--)
			{
				if ((raw.get(current).flat(raw.get(k)) <= SEGMENT) && passes(geo, raw.get(current), raw.get(k), true))
				{
					best = k;
					break;
				}
			}
			way.add(raw.get(best));
			current = best;
		}
		// Слишком извилисто для записи — ближняя к цели часть.
		return way.size() > PhantomRouteModel.MAX_POINTS ? new ArrayList<>(way.subList(way.size() - PhantomRouteModel.MAX_POINTS, way.size())) : way;
	}

	/** Вся запомненная дорога проходима на нынешних картах, без дверей и обрывов. */
	private static boolean walkable(List<Point> points)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		for (int i = 0; i < points.size(); i++)
		{
			if (!stands(geo, points.get(i)) || ((i > 0) && !passes(geo, points.get(i - 1), points.get(i), true)))
			{
				return false;
			}
		}
		return true;
	}

	/** По клеткам, теми же шагами, какие потом пройдёт пешка: крупная сетка срезала бы и угол, и край обрыва. @return клетки между двумя замерами или {@code null} */
	private static List<Point> around(GeoEngine geo, Point from, Point to)
	{
		final double limit = (from.flat(to) * 2) + 100;
		final Map<Point, Point> came = new HashMap<>(Map.of(from, from));
		final Map<Point, Double> cost = new HashMap<>(Map.of(from, 0.0));
		final PriorityQueue<Map.Entry<Double, Point>> open = new PriorityQueue<>(Map.Entry.comparingByKey());
		open.add(Map.entry(from.flat(to), from));
		for (int i = 0; (i < AROUND_STEPS) && !open.isEmpty(); i++)
		{
			final Point at = open.poll().getValue();
			if ((at.flat(to) < (2 * CELL)) && passes(geo, at, to, true))
			{
				final List<Point> cells = new ArrayList<>();
				for (Point cell = at; !cell.equals(from); cell = came.get(cell))
				{
					cells.add(0, cell);
				}
				return cells;
			}
			for (int side = 0; side < 9; side++)
			{
				final int x = at.x() + (((side % 3) - 1) * CELL);
				final int y = at.y() + (((side / 3) - 1) * CELL);
				final Point next = new Point(x, y, geo.getHeight(x, y, at.z()));
				final double length = cost.get(at) + at.flat(next);
				if (((length + next.flat(to)) <= limit) && (length < cost.getOrDefault(next, Double.MAX_VALUE)) && passes(geo, at, next, true))
				{
					cost.put(next, length);
					came.put(next, at);
					open.add(Map.entry(length + next.flat(to), next));
				}
			}
		}
		return null;
	}

	/** Под ногами — пол этого этажа, а не воздух и не вода над дном. */
	private static boolean stands(GeoEngine geo, Point at)
	{
		return geo.hasGeo(at.x(), at.y()) && PhantomPath.hasFloor(geo, at.x(), at.y(), at.z()) && (Math.abs(geo.getHeight(at.x(), at.y(), at.z()) - at.z()) <= FLOOR);
	}

	/**
	 * Пройдёт ли пешка по прямой. {@code canMoveToTarget} закрытые двери и стены видит, а прыжок с обрыва разрешает.
	 * @param anyDoor открытая дверь тоже помеха: завтра она закрыта
	 */
	private static boolean passes(GeoEngine geo, Point from, Point to, boolean anyDoor)
	{
		if (!geo.hasGeo(to.x(), to.y()) || !PhantomCompat.canMoveToTarget(geo, from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), 0))
		{
			return false;
		}
		final int steps = Math.max(1, (int) (from.flat(to) / CELL));
		int z = geo.getHeight(from.x(), from.y(), from.z());
		for (int i = 1; i <= steps; i++)
		{
			final int below = geo.getHeight(from.x() + (((to.x() - from.x()) * i) / steps), from.y() + (((to.y() - from.y()) * i) / steps), z);
			if ((z - below) > DROP)
			{
				return false;
			}
			z = below;
		}
		return !anyDoor || !door(from, to, DoorData.getInstance().getDoors());
	}

	/** Отрезок пересекает створку двери, открыта она или нет. */
	private static boolean door(Point from, Point to, Collection<Door> doors)
	{
		final int low = Math.min(from.z(), to.z()) - FLOOR;
		final int high = Math.max(from.z(), to.z()) + FLOOR;
		for (Door door : doors)
		{
			if ((door.getX(0) == 0) || (door.getZMin() > high) || (door.getZMax() < low) || (Math.abs(door.getX(0) - from.x()) > (2 * SEGMENT)) || (Math.abs(door.getY(0) - from.y()) > (2 * SEGMENT)))
			{
				continue;
			}
			for (int i = 0; i < 4; i++)
			{
				final int j = (i + 1) % 4;
				if (crosses(from.x(), from.y(), to.x(), to.y(), door.getX(i), door.getY(i), door.getX(j), door.getY(j)))
				{
					return true;
				}
			}
		}
		return false;
	}

	private static boolean crosses(long ax, long ay, long bx, long by, long cx, long cy, long dx, long dy)
	{
		return ((side(ax, ay, bx, by, cx, cy) * side(ax, ay, bx, by, dx, dy)) <= 0) && ((side(cx, cy, dx, dy, ax, ay) * side(cx, cy, dx, dy, bx, by)) <= 0) && ((ax != bx) || (ay != by));
	}

	private static int side(long ax, long ay, long bx, long by, long px, long py)
	{
		return Long.signum(((bx - ax) * (py - ay)) - ((by - ay) * (px - ax)));
	}

	// ---------- Пешке ----------

	private List<Location> find(Point from, Point target, int reach)
	{
		if (!_ready)
		{
			return null;
		}
		final List<Route> known;
		synchronized (this)
		{
			known = _book.to(target);
		}
		known.removeIf(route -> !route.usable() || !maps(route.points).equals(route.maps));
		if (known.isEmpty())
		{
			return null;
		}
		final List<Location> way = choose(known, from, target, reach);
		if (way == null)
		{
			_refused++;
			return null;
		}
		_found++;
		return way;
	}

	private static Learned choose(List<Route> known, Point from, Point target, int reach)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		List<Location> best = null;
		double bestLength = Double.MAX_VALUE;
		Route taken = null;
		for (Route route : known)
		{
			final List<Location> way = join(geo, from, target, reach, route.points);
			if (way == null)
			{
				continue;
			}
			double length = 0;
			Point last = from;
			for (Location at : way)
			{
				length += last.flat(point(at));
				last = point(at);
			}
			if (length < bestLength)
			{
				best = way;
				bestLength = length;
				taken = route;
			}
		}
		if (best == null)
		{
			return null;
		}
		final Learned learned = new Learned(taken, reach);
		learned.addAll(best);
		return learned;
	}

	/** Выйти на дорогу там, где до цели всего ближе, и дойти до цели. Каждый отрезок — по нынешней геодате и дверям. */
	private static List<Location> join(GeoEngine geo, Point from, Point target, int reach, List<Point> points)
	{
		final Point end = points.get(points.size() - 1);
		final boolean straight = passes(geo, end, target, false);
		// Сам NPC бывает за прилавком: рядом и на том же этаже — уже дошёл.
		if (!straight && !end.near(target, Math.max(reach, 150), reach > 0 ? 400 : FLOOR))
		{
			return null;
		}
		// Всё до последнего непроходимого отрезка бесполезно, после него — годится.
		int first = points.size() - 1;
		while ((first > 0) && passes(geo, points.get(first - 1), points.get(first), false))
		{
			first--;
		}
		final List<Integer> entries = new ArrayList<>();
		final Map<Integer, Double> cost = new HashMap<>();
		double left = 0;
		for (int i = points.size() - 1; i >= first; i--)
		{
			if (i < (points.size() - 1))
			{
				left += points.get(i).flat(points.get(i + 1));
			}
			if (from.flat(points.get(i)) <= JOIN_RANGE)
			{
				entries.add(i);
				cost.put(i, left + from.flat(points.get(i)));
			}
		}
		entries.sort(Comparator.comparing(cost::get));
		for (int k = 0; k < Math.min(JOIN_STRAIGHT, entries.size()); k++)
		{
			final Point entry = points.get(entries.get(k));
			if ((from.flat(entry) <= SEGMENT) && passes(geo, from, entry, false))
			{
				return way(List.of(location(entry)), points, entries.get(k), target, straight);
			}
		}
		// Прямо не видно: короткий поиск до ближайших к пешке точек.
		entries.sort(Comparator.comparingDouble(i -> from.flat(points.get(i))));
		for (int k = 0; k < Math.min(JOIN_SEARCH, entries.size()); k++)
		{
			final Point entry = points.get(entries.get(k));
			final List<Location> path = PhantomPath.join(from.x(), from.y(), from.z(), entry.x(), entry.y(), entry.z());
			if ((path != null) && point(path.get(path.size() - 1)).equals(entry))
			{
				return way(path, points, entries.get(k), target, straight);
			}
		}
		return null;
	}

	private static List<Location> way(List<Location> start, List<Point> points, int entry, Point target, boolean straight)
	{
		final List<Location> way = new ArrayList<>(start);
		for (int i = entry + 1; i < points.size(); i++)
		{
			way.add(location(points.get(i)));
		}
		if (straight)
		{
			way.add(location(target));
		}
		return way;
	}

	private static Location location(Point at)
	{
		return new Location(at.x(), at.y(), at.z());
	}

	// ---------- Карты ----------

	/** Подпись карт, по которым идёт дорога: «20_21:1a2b3c4d;…». Считается по содержимому файла, один раз за запуск: геодату сервер читает при старте. */
	private String maps(List<Point> points)
	{
		final StringBuilder sb = new StringBuilder();
		for (String region : PhantomRouteModel.regions(points))
		{
			sb.append(sb.length() > 0 ? ";" : "").append(region).append(':').append(_crc.computeIfAbsent(region, PhantomRoutes::crc));
		}
		return sb.toString();
	}

	private static String crc(String region)
	{
		final Path file = GeoEngineConfig.GEODATA_PATH.resolve(region + ".l2j");
		if (!Files.isRegularFile(file))
		{
			return "-";
		}
		final CRC32 crc = new CRC32();
		final byte[] buffer = new byte[1 << 16];
		try (InputStream in = Files.newInputStream(file))
		{
			for (int read = in.read(buffer); read >= 0; read = in.read(buffer))
			{
				crc.update(buffer, 0, read);
			}
		}
		catch (IOException e)
		{
			LOGGER.warning("PhantomRoutes: could not read " + file.getFileName() + ": " + e.getMessage());
			return "?";
		}
		return Long.toHexString(crc.getValue());
	}

	// ---------- База ----------

	private void load() throws SQLException
	{
		try
		{
			PhantomArchive.update(ROUTES_TABLE);
			PhantomArchive.update(MAPS_TABLE);
			final List<Route> stored = PhantomArchive.select("SELECT * FROM l2hub_routes ORDER BY id", rs ->
			{
				final List<Point> goal = PhantomRouteModel.decode(rs.getString("goal") + ";0,0,0");
				final List<Point> points = PhantomRouteModel.decode(rs.getString("points"));
				if ((goal == null) || (points == null))
				{
					return null;
				}
				final Route route = new Route(rs.getInt("id"), rs.getString("name"), goal.get(0), points, rs.getString("maps"), rs.getLong("used_at"));
				route.passes = rs.getInt("passes");
				route.uses = rs.getInt("uses");
				route.blocked = rs.getInt("blocked") != 0;
				route.retiredAt = rs.getLong("retired_at");
				PhantomRouteModel.decodeFailers(rs.getString("failers"), route.failers);
				return route;
			});
			final Map<String, String[]> maps = new HashMap<>();
			PhantomArchive.select("SELECT region, crc, since FROM l2hub_route_maps", rs -> maps.put(rs.getString("region"), new String[] { rs.getString("crc"), rs.getString("since") }));

			int broken = 0;
			int closed = 0;
			int again = 0;
			for (Route route : stored)
			{
				if (route == null)
				{
					broken++;
					continue;
				}
				_book.put(route);
				final String now = maps(route.points);
				if (!now.equals(route.maps) && !now.contains("?"))
				{
					// Другие карты: пройти дорогу заново, прежний счёт удач и неудач был не о них.
					final boolean passes = walkable(route.points);
					_book.rechecked(route.id, now, passes);
					again++;
					closed += passes ? 0 : 1;
				}
			}
			final Map<String, Long> changed = checkMaps(maps);
			_changed = changed;
			_ready = true;
			LOGGER.info(getClass().getSimpleName() + ": " + _book.size() + " ways of players" + (again > 0 ? ", geodata changed: rechecked " + again + ", closed now " + closed : "") + (broken > 0 ? ", unreadable " + broken : "") + (changed.isEmpty() ? "" : ", spots on new maps " + changed.size()) + ".");
		}
		finally
		{
			synchronized (this)
			{
				// Не вышло — следующая проверка настроек попробует снова.
				_loading = false;
			}
		}
	}

	/** Карты регионов со спотами против прежних. @return имя спота → когда сменились карты под ним */
	private Map<String, Long> checkMaps(Map<String, String[]> known) throws SQLException
	{
		final Map<String, Long> since = new HashMap<>();
		final Set<String> regions = new TreeSet<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			regions.add(PhantomRouteModel.region(spot.entry.getX(), spot.entry.getY()));
		}
		final long now = System.currentTimeMillis();
		for (String region : regions)
		{
			final String crc = _crc.computeIfAbsent(region, PhantomRoutes::crc);
			final String[] was = known.get(region);
			if (crc.equals("?"))
			{
				continue;
			}
			if ((was != null) && was[0].equals(crc))
			{
				since.put(region, Long.parseLong(was[1]));
				continue;
			}
			since.put(region, was == null ? 0 : now);
			PhantomArchive.update("REPLACE INTO l2hub_route_maps (region, crc, since) VALUES (?, ?, ?)", region, crc, since.get(region));
		}
		final Map<String, Long> spots = new HashMap<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			final long at = since.getOrDefault(PhantomRouteModel.region(spot.entry.getX(), spot.entry.getY()), 0L);
			if (at > 0)
			{
				spots.merge(spot.name, at, Math::max);
			}
		}
		return Map.copyOf(spots);
	}

	/** Раз в минуту и только изменившееся. */
	private void save()
	{
		final List<Object[]> rows = new ArrayList<>();
		final List<Integer> ids = new ArrayList<>();
		final Set<Integer> gone = new HashSet<>();
		final int size;
		synchronized (this)
		{
			size = _book.size();
			for (Route route : _book.takeDirty(gone))
			{
				ids.add(route.id);
				rows.add(new Object[] { route.id, PhantomArchive.cut(route.name, 80), PhantomRouteModel.encode(List.of(route.goal)), PhantomRouteModel.encode(route.points), route.maps, route.passes, route.uses, route.usedAt, route.blocked ? 1 : 0, route.retiredAt, PhantomRouteModel.encodeFailers(route.failers) });
			}
		}
		if ((_found + _refused) > 0)
		{
			LOGGER.info(getClass().getSimpleName() + ": ways of players given " + _found + ", known but closed or out of reach " + _refused + ", in memory " + size + ".");
			_found = _refused = 0;
		}
		if (rows.isEmpty() && gone.isEmpty())
		{
			return;
		}
		PhantomArchive.plain("routes", 1, () ->
		{
			try
			{
				for (int id : gone)
				{
					PhantomArchive.update("DELETE FROM l2hub_routes WHERE id=?", id);
				}
				for (Object[] row : rows)
				{
					PhantomArchive.update("REPLACE INTO l2hub_routes (id, name, goal, points, maps, passes, uses, used_at, blocked, retired_at, failers) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", row);
				}
			}
			catch (SQLException | RuntimeException e)
			{
				synchronized (this)
				{
					_book.giveBack(ids, gone);
				}
				throw e;
			}
		});
	}

	// ---------- Самопроверка ----------

	/** {@code HuntersSelfTest = ROUTES}: настоящая геодата сервера, своя пустая копилка. Мир и записи не трогает. */
	static void selfTest()
	{
		ThreadPool.execute(() ->
		{
			final List<String> wrong = new ArrayList<>();
			try
			{
				getInstance().selfTest(wrong);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "PhantomRoutes: SelfTest ROUTES: failed.", e);
				wrong.add(e.toString());
			}
			LOGGER.info("PhantomRoutes: SelfTest ROUTES: " + (wrong.isEmpty() ? "PASS" : "WRONG " + wrong) + ".");
		});
	}

	private void selfTest(List<String> wrong)
	{
		if (!_ready)
		{
			wrong.add("the memory is not loaded, HunterRouteMemory " + enabled());
			return;
		}
		// Два спота, между которыми есть непрямая дорога.
		final List<HuntSpot> spots = HuntSpotData.getInstance().getSpots();
		int tried = 0;
		for (HuntSpot a : spots)
		{
			for (HuntSpot b : spots)
			{
				final Point from = point(a.entry);
				final Point to = point(b.entry);
				if ((from.flat(to) < 2500) || (from.flat(to) > 6000))
				{
					continue;
				}
				if (++tried > 60)
				{
					wrong.add("no pair of spots with a way around in " + tried + " tries");
					return;
				}
				final List<Location> found = PhantomPath.join(from.x(), from.y(), from.z(), to.x(), to.y(), to.z());
				if ((found == null) || (found.size() < 4))
				{
					continue;
				}
				final List<Point> steps = walkOf(from, found);
				final List<Point> way = verified(steps);
				if ((way.size() < 3) || !way.get(0).near(from, 200, FLOOR))
				{
					// Дверь или спуск с обрыва: эту дорогу и не запомнили бы.
					continue;
				}
				selfTest(wrong, a.name + " -> " + b.name, steps, way, to);
				return;
			}
		}
		wrong.add("no two spots nearby");
	}

	/** Как бежал бы живой: замер раз в секунду. */
	private static List<Point> walkOf(Point from, List<Location> way)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final List<Point> steps = new ArrayList<>(List.of(from));
		Point last = from;
		for (Location location : way)
		{
			final Point to = point(location);
			final int count = Math.max(1, (int) (last.flat(to) / 150));
			int z = last.z();
			for (int i = 1; i <= count; i++)
			{
				final int x = last.x() + (((to.x() - last.x()) * i) / count);
				final int y = last.y() + (((to.y() - last.y()) * i) / count);
				z = geo.getHeight(x, y, z);
				steps.add(new Point(x, y, z));
			}
			last = to;
		}
		return steps;
	}

	private void selfTest(List<String> wrong, String name, List<Point> steps, List<Point> way, Point goal)
	{
		final long now = System.currentTimeMillis();
		final Trail trail = new Trail();
		for (int i = 0; i < steps.size(); i++)
		{
			trail.step(steps.get(i), 0, true, 150, now + (i * TICK));
		}
		final Book book = new Book();
		final Route route = book.learn(name, goal, verified(trail.path()), maps(way), now);
		if (route == null)
		{
			wrong.add("the way is not remembered: " + name);
			return;
		}
		LOGGER.info("PhantomRoutes: SelfTest ROUTES: " + name + ", " + steps.size() + " steps, " + route.points.size() + " points, " + (int) PhantomRouteModel.length(route.points) + " long, maps " + route.maps + ".");
		final Learned given = choose(List.of(route), steps.get(0), goal, 0);
		if (given == null)
		{
			wrong.add("the way is not given back");
		}
		else
		{
			Point last = steps.get(0);
			for (Location at : given)
			{
				if (!passes(GeoEngine.getInstance(), last, point(at), false))
				{
					wrong.add("a wall between " + last + " and " + point(at));
				}
				last = point(at);
			}
		}
		// Телепорт посреди пути: в след попадает только то, что после.
		final Trail torn = new Trail();
		final int middle = steps.size() / 2;
		for (int i = 0; i < steps.size(); i++)
		{
			torn.step(i == middle ? new Point(steps.get(i).x() + 5000, steps.get(i).y(), steps.get(i).z()) : steps.get(i), 0, true, 150, now + (i * TICK));
		}
		if (PhantomRouteModel.length(torn.path()) > (PhantomRouteModel.length(trail.path()) * 0.75))
		{
			wrong.add("a teleport is taken for a way");
		}
		for (int pawn = 1; pawn <= PhantomRouteModel.MAX_FAILERS; pawn++)
		{
			book.failed(route.id, 1, now);
			if (!route.usable())
			{
				wrong.add("one pawn retired the way");
			}
			book.failed(route.id, pawn, now);
		}
		if (route.usable())
		{
			wrong.add("three pawns did not retire the way");
		}
	}

	public static PhantomRoutes getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		private static final PhantomRoutes INSTANCE = new PhantomRoutes();
	}
}
