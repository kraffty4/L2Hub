// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * L2Hub: дорога из города на спот ногами (docs/PHANTOMS.md, раздел 4.237; ключ {@code HunterTownRoads}).<br>
 * Из нижней Руны в Forest of the Dead дорога есть, но она обходит гору и в окно {@link PhantomPath#find} не помещается. Широкий поиск стоит до 0,1 секунды, поэтому
 * его ведёт свой поток, а охотник пару секунд стоит. Мимо стай, которые ему не по силам, и мест, где на дороге недавно погибли, поиск идёт в обход. Дороги нет или она длиннее {@link #LONGEST} — он идёт к гейткиперу и платит, как раньше.
 */
final class PhantomTownRoads
{
	/** Длиннее ногами не идёт, берёт телепорт. Из любой точки нижней Руны до ближнего Forest of the Dead — 7000–16500, это до полутора минут бега. */
	static final int LONGEST = 18000;
	/** Больше стольких в очереди — остальные к гейткиперу: после входа в мир выходят сотни. */
	private static final int QUEUE = 64;
	/** Столько помнит, что отсюда дороги нет. */
	private static final long FORGET = 1800000;
	private static final int CELL = 512;
	/** Сводка в журнал. */
	private static final long STATS_INTERVAL = 600000;

	private static final Logger LOGGER = Logger.getLogger(PhantomTownRoads.class.getName());

	/** Ближе к стае дорога не подходит: до входа спота мобы достают на 450 (MaxAggroRange), и до дороги ещё на столько же. */
	static final int NEAR = 900;
	/** Другой этаж. */
	private static final int HEIGHT = 350;
	/** Стая на столько уровней старше опасна, даже если у входа агрится один моб. */
	private static final int STRONGER = 7;
	/** Место смерти закрыто и тем, кто старше погибшего на столько. */
	private static final int LEVELS = 5;

	/** Уровень и пати — потому что закрытые места у каждого свои. */
	private record Way(int x, int y, int z, int spotX, int spotY, int spotZ, int level, boolean pack)
	{
	}

	/** Погиб в дороге. */
	private record Grave(int x, int y, int z, int level, boolean pack, long at)
	{
	}

	private static final List<Grave> GRAVES = new CopyOnWriteArrayList<>();

	private static final Map<Way, Long> NONE = new ConcurrentHashMap<>();
	private static final ThreadPoolExecutor SEARCH = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(QUEUE), task ->
	{
		final Thread thread = new Thread(task, "PhantomTownRoads");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		return thread;
	});
	static
	{
		SEARCH.allowCoreThreadTimeOut(true);
	}

	// Пишет только поток поиска.
	private static long _since = System.currentTimeMillis();
	private static int _found;
	private static int _none;
	private static long _nanos;
	private static long _longest;

	private PhantomTownRoads()
	{
	}

	/**
	 * @return будущая дорога, внутри {@code null} — ногами не дойти; сам ответ {@code null} — это уже известно или очередь полна
	 */
	static CompletableFuture<List<Location>> ask(Player player, HuntSpot spot)
	{
		if (player.getInstanceId() != 0)
		{
			return null;
		}
		final int x = player.getX();
		final int y = player.getY();
		final int z = player.getZ();
		if (closed(player, spot))
		{
			return null;
		}
		final Way way = way(player, spot);
		final int level = player.getLevel();
		final boolean pack = player.isInParty();
		final Predicate<HuntSpot> closed = PhantomPacks.closed(player);
		final CompletableFuture<List<Location>> road = new CompletableFuture<>();
		try
		{
			SEARCH.execute(() ->
			{
				// Не дождался и ушёл к гейткиперу.
				if (road.isDone())
				{
					return;
				}
				final long started = System.nanoTime();
				List<Location> points = null;
				try
				{
					points = search(x, y, z, spot, danger(x, y, spot, level, pack, closed));
					if (points == null)
					{
						final long now = System.currentTimeMillis();
						NONE.values().removeIf(at -> (now - at) >= FORGET);
						NONE.put(way, now);
					}
					else
					{
						NONE.remove(way);
					}
				}
				catch (Exception e)
				{
					LOGGER.log(Level.WARNING, "PhantomTownRoads: no answer for " + spot.name + ".", e);
				}
				road.complete(points);
				count(points != null, System.nanoTime() - started);
			});
		}
		catch (RejectedExecutionException e)
		{
			return null;
		}
		return road;
	}

	private static Way way(Player player, HuntSpot spot)
	{
		return new Way(Math.floorDiv(player.getX(), CELL), Math.floorDiv(player.getY(), CELL), Math.floorDiv(player.getZ(), CELL), spot.entry.getX(), spot.entry.getY(), spot.entry.getZ(), player.getLevel() / LEVELS, player.isInParty());
	}

	/** Недавно искал отсюда и не нашёл. */
	static boolean closed(Player player, HuntSpot spot)
	{
		final Long since = NONE.get(way(player, spot));
		return (since != null) && ((System.currentTimeMillis() - since) < FORGET);
	}

	private static void count(boolean found, long nanos)
	{
		_found += found ? 1 : 0;
		_none += found ? 0 : 1;
		_nanos += nanos;
		_longest = Math.max(_longest, nanos);
		final long now = System.currentTimeMillis();
		if ((now - _since) >= STATS_INTERVAL)
		{
			LOGGER.info("PhantomTownRoads: " + _found + " roads out of towns in " + ((now - _since) / 60000) + " min, none " + _none + ", avg " + String.format(Locale.ROOT, "%.1f", _nanos / 1e6 / (_found + _none)) + " ms, max " + String.format(Locale.ROOT, "%.1f", _longest / 1e6) + " ms.");
			_since = now;
			_found = _none = 0;
			_nanos = _longest = 0;
		}
	}

	/** Погиб по дороге из города: полчаса это место обходят все, кто не сильнее. Смерть одиночки пачке не указ. */
	static void died(int x, int y, int z, int level, boolean pack)
	{
		final long now = System.currentTimeMillis();
		GRAVES.removeIf(grave -> (now - grave.at()) >= FORGET);
		GRAVES.add(new Grave(x, y, z, level, pack, now));
	}

	/** @return места, куда дороге нельзя, или {@code null} — таких нет. Свой спот не считается: его уже выбрали */
	private static PhantomPath.Closed danger(int x, int y, HuntSpot goal, int level, boolean pack, Predicate<HuntSpot> closed)
	{
		final List<Location> places = new ArrayList<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot != goal) && (Math.hypot(spot.entry.getX() - x, spot.entry.getY() - y) <= LONGEST) && (((PhantomPacks.pack(spot) >= 1) && ((spot.level - level) >= STRONGER)) || closed.test(spot)))
			{
				places.add(spot.entry);
			}
		}
		final long now = System.currentTimeMillis();
		for (Grave grave : GRAVES)
		{
			if (((now - grave.at()) < FORGET) && (level <= (grave.level() + LEVELS)) && (grave.pack() || !pack))
			{
				places.add(new Location(grave.x(), grave.y(), grave.z()));
			}
		}
		return places.isEmpty() ? null : (px, py, pz) ->
		{
			for (Location place : places)
			{
				if ((Math.abs(place.getZ() - pz) <= HEIGHT) && (Math.hypot(place.getX() - px, place.getY() - py) < NEAR))
				{
					return true;
				}
			}
			return false;
		};
	}

	private static List<Location> search(int x, int y, int z, HuntSpot spot, PhantomPath.Closed closed)
	{
		final Location to = spot.entry;
		final int reach = spot.radius;
		List<Location> points = PhantomPath.far(x, y, z, to.getX(), to.getY(), to.getZ(), reach, 0, LONGEST, closed).points();
		if (points == null)
		{
			points = PhantomRoutes.instead(x, y, z, to.getX(), to.getY(), to.getZ(), reach, 0);
			if ((points != null) && (closed != null) && !clear(x, y, z, points, closed))
			{
				return null;
			}
		}
		return (points == null) || points.isEmpty() || (length(x, y, points) > LONGEST) ? null : points;
	}

	private static boolean clear(int x, int y, int z, List<Location> points, PhantomPath.Closed closed)
	{
		for (Location point : points)
		{
			if (!PhantomPath.gentle(GeoEngine.getInstance(), x, y, z, point, Integer.MAX_VALUE, closed))
			{
				return false;
			}
			x = point.getX();
			y = point.getY();
			z = point.getZ();
		}
		return true;
	}

	/** Сколько осталось по дороге. В обход горы расстояние до спота по прямой растёт, хотя охотник идёт куда надо. */
	static int left(int x, int y, List<Location> road, int index)
	{
		return length(x, y, road.subList(index, road.size()));
	}

	static int length(int x, int y, List<Location> points)
	{
		double length = 0;
		for (Location point : points)
		{
			length += Math.hypot(point.getX() - x, point.getY() - y);
			x = point.getX();
			y = point.getY();
		}
		return (int) length;
	}

	/**
	 * Встал посреди дороги (драка увела, геодата не пустила). Обычный поиск отсюда до спота снова упрётся в своё окно, поэтому — коротким поиском назад на дорогу.
	 * @param index точка, к которой шёл
	 * @return остаток дороги или {@code null}
	 */
	static List<Location> resume(int x, int y, int z, List<Location> road, int index)
	{
		// Следующая раньше нынешней: к нынешней он только что не прошёл.
		for (int next = Math.min(index + 1, road.size() - 1); next >= index; next--)
		{
			final Location point = road.get(next);
			final List<Location> back = PhantomPath.join(x, y, z, point.getX(), point.getY(), point.getZ());
			if (back != null)
			{
				final List<Location> rest = new ArrayList<>(back);
				rest.addAll(road.subList(next + 1, road.size()));
				return rest;
			}
		}
		return null;
	}
}