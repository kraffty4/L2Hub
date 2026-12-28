// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub: маршрут охотника ногами по геодате (docs/PHANTOMS.md, раздел 4.25).<br>
 * Поиск пути Mobius ({@code PathFinding}) — A* по клеткам 16×16 с потолком 7000 шагов: на отрезке до 1500 он находит обход дома, но не длинной стены,
 * обрыва или изгиба реки, и охотник упирался в них по дороге на спот. Здесь — свой A*, грубее: узлы сетки через {@link #STEP}, ребро — прямая,
 * которую разрешает геодата ({@code canMoveToTarget}), в окне вокруг старта и цели. Готовый путь сглажен по прямой видимости в отрезки до
 * {@link #SEGMENT}: каждый Mobius проходит прямо, без своего поиска.
 */
public final class PhantomPath
{
	/** Шаг сетки: 6 клеток геодаты — проход шире него найдётся. */
	private static final int STEP = 96;
	/** Окно поиска: прямоугольник старта и цели плюс столько с каждой стороны — обход стены уходит вбок. */
	private static final int MARGIN = 3000;
	/** Потолок раскрытых узлов за поиск. Исчерпанный бюджет ещё не означает, что дорога закрыта. */
	private static final int MAX_EXPANDED = 30000;
	/** То же для дороги из города: ищет свой поток, а не общий тик. */
	private static final int FAR_MARGIN = 9000;
	private static final int FAR_EXPANDED = 90000;
	/** Между соседними узлами вниз не больше: круче — обрыв. */
	private static final int FAR_DROP = 250;
	/** Отрезок пути не длиннее: дальше 3000 Mobius ведёт игрока без геодаты. */
	private static final int SEGMENT = 1500;
	/** Цель ближе стольких шагов сетки и видна прямо — путь найден. */
	private static final int GOAL_STEPS = 2;
	/** Сводка цены поиска в лог (раздел 4.30) — раз в столько: по ней решать, выносить ли поиск с общего тика охотников. */
	private static final long STATS_INTERVAL = 600000;

	private static final Logger LOGGER = Logger.getLogger(PhantomPath.class.getName());
	private static int _calls;
	private static int _failed;
	private static int _limited;
	private static int _retries;
	private static int _resumed;
	private static int _empty;
	private static int _occupied;
	private static long _totalNanos;
	private static long _maxNanos;
	private static long _statsSince = System.currentTimeMillis();

	private PhantomPath()
	{
	}

	/** Сроки памяти для коротких забегов и пустых мест. В БД эти сведения не попадают. */
	enum State
	{
		READY(180000),
		NO_PATH(60000),
		TEMPORARY(15000),
		EMPTY(90000);

		private final long _ttl;

		State(long ttl)
		{
			_ttl = ttl;
		}

		boolean expired(long since, long now)
		{
			return (now < since) || ((now - since) >= _ttl);
		}
	}

	/** EMPTY устанавливается уже на месте. Поиск пути ничего не знает о мобах на точке. */
	record Result(State state, List<Location> points, int expanded)
	{
		Result(State state, List<Location> points)
		{
			this(state, points, 0);
		}
	}

	static synchronized State idle(boolean seenMob)
	{
		if (seenMob)
		{
			_occupied++;
			return State.TEMPORARY;
		}
		_empty++;
		return State.EMPTY;
	}

	static synchronized void retried(State result)
	{
		_retries++;
		_resumed += result == State.READY ? 1 : 0;
	}

	/**
	 * Есть ли на клетке пол для этой высоты. {@link GeoEngine#getHeight} сам не скажет: в многослойной клетке, где ближайший слой выше больше чем на 1000, а ниже нет ни одного, он отвечает самой запрошенной высотой, и телепорт туда ставит за карту (подвал Крумы, 2026-11-01).
	 * Слои кратны 8, поэтому на нечётной высоте такой ответ виден сразу. Где геодаты нет вовсе, проверять нечего.
	 */
	public static boolean hasFloor(GeoEngine geo, int x, int y, int z)
	{
		final int probe = z | 1;
		return !geo.hasGeo(x, y) || (geo.getHeight(x, y, probe) != probe);
	}

	/**
	 * Как {@link #find(int, int, int, int, int, int, int, int)}, со сводкой цены: раз в {@link #STATS_INTERVAL} — сколько маршрутов, сколько без пути, среднее и худшее время.
	 */
	public static List<Location> find(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId)
	{
		return plan(sx, sy, sz, tx, ty, tz, reach, instanceId).points();
	}

	static Result plan(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId)
	{
		final Result path = usual(sx, sy, sz, tx, ty, tz, reach, instanceId);
		final List<Location> known = path.points() == null ? PhantomRoutes.instead(sx, sy, sz, tx, ty, tz, reach, instanceId) : null;
		return known == null ? path : new Result(State.READY, known);
	}

	/** Дорога, пройденная живым игроком ({@link PhantomRoutes}), — только когда свой поиск не справился. */
	private static List<Location> orKnown(List<Location> path, int sx, int sy, int sz, int tx, int ty, int tz, int instanceId)
	{
		return path != null ? path : PhantomRoutes.instead(sx, sy, sz, tx, ty, tz, 0, instanceId);
	}

	/** Недалеко, до точки известной дороги. */
	static List<Location> join(int sx, int sy, int sz, int tx, int ty, int tz)
	{
		return search(sx, sy, sz, tx, ty, tz, 0, 0, 2400).points();
	}

	private static Result usual(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId)
	{
		final long start = System.nanoTime();
		final Result path = search(sx, sy, sz, tx, ty, tz, reach, instanceId, MAX_EXPANDED);
		final long nanos = System.nanoTime() - start;
		synchronized (PhantomPath.class)
		{
			_calls++;
			_failed += path.points() == null ? 1 : 0;
			_limited += path.state() == State.TEMPORARY ? 1 : 0;
			_totalNanos += nanos;
			_maxNanos = Math.max(_maxNanos, nanos);
			final long now = System.currentTimeMillis();
			if ((now - _statsSince) >= STATS_INTERVAL)
			{
				LOGGER.info(PhantomPath.class.getSimpleName() + ": " + _calls + " routes in " + ((now - _statsSince) / 60000) + " min, no way " + _failed + ", avg " + String.format(Locale.ROOT, "%.1f", _totalNanos / 1e6 / _calls) + " ms, max " + String.format(Locale.ROOT, "%.1f", _maxNanos / 1e6) + " ms.");
				if ((_retries + _empty + _occupied) > 0)
				{
					LOGGER.info("PhantomPath: search limit " + _limited + ", walk retries " + _retries + ", rebuilt " + _resumed + ", idle empty " + _empty + ", idle with mobs " + _occupied + ".");
				}
				_limited = _retries = _resumed = _empty = _occupied = 0;
				_calls = 0;
				_failed = 0;
				_totalNanos = 0;
				_maxNanos = 0;
				_statsSince = now;
			}
		}
		return path;
	}

	/**
	 * С другим потолком раскрытых узлов и без сводки цены охотников: Танатосу — путь на весь перегон, до 45 тыс. (раздел 4.45); время выбора спота с поиском он пишет в свой лог (`picked in`).
	 */
	public static List<Location> find(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId, int maxExpanded)
	{
		return search(sx, sy, sz, tx, ty, tz, reach, instanceId, maxExpanded).points();
	}

	/**
	 * Поиск маршрута.
	 * @param reach дойти ближе этого к цели — уже на месте (охотнику — радиус спота): сама точка входа бывает в «кармане» геодаты, куда прямой нет
	 * @param maxExpanded потолок раскрытых узлов
	 * @return точки пути до цели или её окрестности, либо причина отказа. Исчерпанный бюджет не доказывает, что дороги нет.
	 */
	static Result search(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId, int maxExpanded)
	{
		return search(sx, sy, sz, tx, ty, tz, reach, instanceId, maxExpanded, STEP, MARGIN, Integer.MAX_VALUE, null);
	}

	/** К гейткиперу: обычная сетка, а не выпустила из тесного угла (прилавок, лестница) — мелкая. */
	static List<Location> findGate(int sx, int sy, int sz, int tx, int ty, int tz, int instanceId)
	{
		final List<Location> path = usual(sx, sy, sz, tx, ty, tz, 0, instanceId).points();
		return orKnown(path != null ? path : search(sx, sy, sz, tx, ty, tz, 0, instanceId, 5400, 48, MARGIN, Integer.MAX_VALUE, null).points(), sx, sy, sz, tx, ty, tz, instanceId);
	}

	/** Только для фонового повтора к входу на спот. Бережём тот же бюджет, обходим обрывы и не заканчиваем этажом ниже. */
	static Result wide(int sx, int sy, int sz, int tx, int ty, int tz, int reach)
	{
		final long start = System.nanoTime();
		final Result path = search(sx, sy, sz, tx, ty, tz, reach, 0, MAX_EXPANDED, STEP, FAR_MARGIN, Integer.MAX_VALUE, null, FAR_DROP);
		LOGGER.info("PhantomPath: spot " + tx + "," + ty + "," + tz + ", margin " + FAR_MARGIN + ", " + path.state() + ", nodes " + path.expanded() + "/" + MAX_EXPANDED + ", " + String.format(Locale.ROOT, "%.1f", (System.nanoTime() - start) / 1e6) + " ms.");
		return path;
	}

	/**
	 * К месту у NPC: не дальше {@code reach} от него и без прыжка с обрыва. Шаг сетки даёт вызывающий: в узкую дверь крупная не попадает.
	 * @param floor насколько выше или ниже места можно кончить: под помостом — уже не у NPC
	 */
	static Result near(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId, int maxExpanded, int step, int floor)
	{
		return search(sx, sy, sz, tx, ty, tz, reach, instanceId, maxExpanded, step, MARGIN, Integer.MAX_VALUE, null, floor);
	}

	/** В узких дверях магазина сетка с шагом 96 может не попасть в проход. Уточняем только сорванный городской маршрут. */
	static List<Location> findTown(int sx, int sy, int sz, int tx, int ty, int tz, int instanceId, boolean outer)
	{
		final List<Location> path = find(sx, sy, sz, tx, ty, tz, 0, instanceId, 2400);
		// На втором круге меняем сетку. Одинаковый шаг с той же позиции может снова пропустить дверь.
		return orKnown(path != null ? path : search(sx, sy, sz, tx, ty, tz, 0, instanceId, outer ? 7200 : 5400, outer ? 32 : 48, MARGIN, Integer.MAX_VALUE, null).points(), sx, sy, sz, tx, ty, tz, instanceId);
	}

	/**
	 * Дорога из города ({@link PhantomTownRoads}): окно шире, потому что гору у Руны обходят далеко сбоку. Длиннее {@code longest} не нужна, и поиск на этом кончается.
	 * @param closed куда не ступать или {@code null}
	 */
	static Result far(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId, int longest, Closed closed)
	{
		return search(sx, sy, sz, tx, ty, tz, reach, instanceId, FAR_EXPANDED, STEP, FAR_MARGIN, longest, closed);
	}

	/** Место, куда дороге нельзя. */
	interface Closed
	{
		boolean at(int x, int y, int z);
	}

	/** Прямая без обрыва и мимо закрытых мест. {@code canMoveToTarget} не видит ни того, ни другого. */
	static boolean gentle(GeoEngine geo, int x, int y, int z, Location to, int drop, Closed closed)
	{
		final int cells = Math.max(1, (int) Math.ceil(Math.hypot(to.getX() - x, to.getY() - y) / 16));
		int height = z;
		int before = z;
		for (int i = 1; i <= cells; i++)
		{
			final int px = x + (int) (((long) (to.getX() - x) * i) / cells);
			final int py = y + (int) (((long) (to.getY() - y) * i) / cells);
			height = geo.getHeight(px, py, height);
			if ((before - height) > drop)
			{
				return false;
			}
			// Как в поиске: спуск меряется на шаг сетки.
			if (((i % (STEP / 16)) == 0) || (i == cells))
			{
				if ((closed != null) && closed.at(px, py, height))
				{
					return false;
				}
				before = height;
			}
		}
		return true;
	}

	private static Result search(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId, int maxExpanded, int step, int margin, int longest, Closed closed)
	{
		return search(sx, sy, sz, tx, ty, tz, reach, instanceId, maxExpanded, step, margin, longest, closed, 0);
	}

	private static Result search(int sx, int sy, int sz, int tx, int ty, int tz, int reach, int instanceId, int maxExpanded, int step, int margin, int longest, Closed closed, int floor)
	{
		// Кончить надо у самой цели и на её этаже.
		final boolean spot = floor > 0;
		// Дорога из города и дальний обход — без прыжка с обрыва.
		final boolean careful = spot || (longest != Integer.MAX_VALUE);
		final int drop = FAR_DROP;
		final GeoEngine geo = GeoEngine.getInstance();
		final int minI = (Math.min(sx, tx) - margin - sx) / step;
		final int maxI = (Math.max(sx, tx) + margin - sx) / step;
		final int minJ = (Math.min(sy, ty) - margin - sy) / step;
		final int maxJ = (Math.max(sy, ty) + margin - sy) / step;
		final int width = (maxI - minI) + 1;
		final int size = width * ((maxJ - minJ) + 1);
		final float[] cost = new float[size];
		Arrays.fill(cost, Float.MAX_VALUE);
		final int[] parent = new int[size];
		final int[] heights = new int[size];
		final boolean[] done = new boolean[size];
		final PriorityQueue<float[]> open = new PriorityQueue<>((a, b) -> Float.compare(a[0], b[0]));
		final int start = (-minJ * width) - minI;
		cost[start] = 0;
		heights[start] = sz;
		parent[start] = -1;
		open.add(new float[] { (float) Math.hypot(tx - sx, ty - sy), start });
		int goal = -1;
		int expanded = 0;
		while (!open.isEmpty() && (expanded < maxExpanded))
		{
			final float[] nearest = open.poll();
			final int node = (int) nearest[1];
			if (done[node])
			{
				continue;
			}
			done[node] = true;
			expanded++;
			if ((nearest[0] - reach) > longest)
			{
				// Все остальные ещё длиннее.
				return new Result(State.NO_PATH, null, expanded);
			}
			final int ni = (node % width) + minI;
			final int nj = (node / width) + minJ;
			final int nx = sx + (ni * step);
			final int ny = sy + (nj * step);
			final int nz = heights[node];
			final double toTarget = Math.hypot(tx - nx, ty - ny);
			final int rise = Math.abs(nz - tz);
			if (((toTarget <= reach) && (!spot || (rise <= floor))) || ((toTarget <= (step * GOAL_STEPS)) && (!spot || (rise <= Math.max(floor, drop))) && PhantomCompat.canMoveToTarget(geo, nx, ny, nz, tx, ty, tz, instanceId)))
			{
				goal = node;
				break;
			}
			for (int di = -1; di <= 1; di++)
			{
				for (int dj = -1; dj <= 1; dj++)
				{
					final int i = ni + di;
					final int j = nj + dj;
					if (((di == 0) && (dj == 0)) || (i < minI) || (i > maxI) || (j < minJ) || (j > maxJ))
					{
						continue;
					}
					final int next = ((j - minJ) * width) + (i - minI);
					final float nextCost = cost[node] + (float) (step * Math.hypot(di, dj));
					if (done[next] || (nextCost >= cost[next]))
					{
						continue;
					}
					final int x = sx + (i * step);
					final int y = sy + (j * step);
					final int z = geo.getHeight(x, y, nz);
					if (!PhantomCompat.canMoveToTarget(geo, nx, ny, nz, x, y, z, instanceId) || (careful && !gentle(geo, nx, ny, nz, new Location(x, y, z), drop, closed)))
					{
						continue;
					}
					cost[next] = nextCost;
					heights[next] = z;
					parent[next] = node;
					open.add(new float[] { nextCost + (float) Math.hypot(tx - x, ty - y), next });
				}
			}
		}
		if (goal < 0)
		{
			return new Result(open.isEmpty() ? State.NO_PATH : State.TEMPORARY, null, expanded);
		}

		final List<Location> raw = new ArrayList<>();
		for (int node = goal; node >= 0; node = parent[node])
		{
			raw.add(0, new Location(sx + (((node % width) + minI) * step), sy + (((node / width) + minJ) * step), heights[node]));
		}
		// Сама цель — если видна прямо из последнего узла (или узел один — старт уже в reach).
		final Location last = raw.get(raw.size() - 1);
		final Location target = new Location(tx, ty, tz);
		if (((raw.size() < 2) && !spot) || (PhantomCompat.canMoveToTarget(geo, last.getX(), last.getY(), last.getZ(), tx, ty, tz, instanceId) && (!careful || gentle(geo, last.getX(), last.getY(), last.getZ(), target, drop, closed))))
		{
			raw.add(target);
		}
		if (spot && ((raw.size() < 2) || (Math.hypot(raw.get(raw.size() - 1).getX() - tx, raw.get(raw.size() - 1).getY() - ty) > reach)))
		{
			return new Result(State.NO_PATH, null, expanded);
		}
		// Сглаживание: из точки — к самой дальней, что видна прямо и не дальше SEGMENT.
		final List<Location> path = new ArrayList<>();
		int current = 0;
		while (current < (raw.size() - 1))
		{
			final Location from = raw.get(current);
			int best = current + 1;
			for (int k = raw.size() - 1; k > (current + 1); k--)
			{
				final Location to = raw.get(k);
				if ((Math.hypot(to.getX() - from.getX(), to.getY() - from.getY()) <= SEGMENT) && PhantomCompat.canMoveToTarget(geo, from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ(), instanceId) && (!careful || gentle(geo, from.getX(), from.getY(), from.getZ(), to, drop, closed)))
				{
					best = k;
					break;
				}
			}
			path.add(raw.get(best));
			current = best;
		}
		return new Result(State.READY, path, expanded);
	}
}
