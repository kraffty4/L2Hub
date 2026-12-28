// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Дороги внутри форта к одной цели (docs/PHANTOMS.md, 4.245): от цели по клеткам геодаты расходится поле расстояний, и из любой точки видно, куда шагать. Поиск Mobius из-за стен, лестниц и этажей
 * штаба почти нигде в фортах дороги не находит, а маршрут на каждого бойца стоил бы дороже одного поля на всех. Поле считается один раз на осаду, вне общего тика. Мира класс не знает.
 */
final class PhantomFortPath
{
	/** Клетка геодаты. */
	static final int CELL = 16;
	/** Выше одним шагом не подняться: как у Mobius. */
	private static final int CLIMB = 40;
	/** Спрыгнуть можно не выше стольких; соседние этажи ищутся через {@link #LAYER}. */
	private static final int DROP = 480;
	private static final int LAYER = 96;
	/** Прыгают, только когда обход длиннее 400. */
	private static final int JUMP = 250;
	/** Насколько поле шире самой дороги: бойца могло отнести в сторону. */
	private static final int SLACK = 1500;
	/** Вдоль двери — не дальше стольких клеток. */
	private static final int SIDE = 8;
	private static final int STRAIGHT = 10;
	private static final int DIAGONAL = 14;
	private static final int[] DX = { 0, 1, 1, 1, 0, -1, -1, -1 };
	private static final int[] DY = { -1, -1, 0, 1, 1, 1, 0, -1 };

	/** Пол и стены, координаты — в клетках. */
	interface Ground
	{
		int floor(int x, int y, int z);

		/** Можно ли шагнуть в соседнюю клетку; двери не в счёт. */
		boolean step(int x, int y, int z, int toX, int toY);
	}

	/** Хватит считать: сюда дорога уже есть. */
	interface Last
	{
		boolean at(int x, int y, int z);
	}

	/**
	 * Закрытая дверь: четыре угла в координатах мира.
	 * @param toll во сколько единиц пути обойдётся её выломать; меньше нуля — не выломать
	 */
	record Shut(int[] x, int[] y, int low, int high, int toll)
	{
		boolean between(int fromX, int fromY, int toX, int toY, int z)
		{
			if ((z <= low) || (z >= high))
			{
				return false;
			}
			for (int i = 0; i < 4; i++)
			{
				final int j = (i + 1) % 4;
				final double cut = ((double) (toY - fromY) * (x[i] - x[j])) - ((double) (toX - fromX) * (y[i] - y[j]));
				if (cut == 0)
				{
					continue;
				}
				final double along = (((double) (x[j] - x[i]) * (fromY - y[i])) - ((double) (y[j] - y[i]) * (fromX - x[i]))) / cut;
				final double across = (((double) (toX - fromX) * (fromY - y[i])) - ((double) (toY - fromY) * (fromX - x[i]))) / cut;
				if ((along >= 0) && (along <= 1) && (across >= 0) && (across <= 1))
				{
					return true;
				}
			}
			return false;
		}
	}

	record Spot(int x, int y, int z)
	{
	}

	private long[] _keys = new long[1 << 17];
	private int[] _cost = new int[1 << 17];
	private byte[] _way = new byte[1 << 17];
	private int _size;
	private Spot _entry;

	/**
	 * @param goals клетки цели (координаты мира, высота — пола)
	 * @param radius дальше стольких от середины не считать
	 * @param last откуда идут бойцы: дальше поле расходится ещё на {@link #SLACK} и кончается
	 */
	PhantomFortPath(Ground ground, List<Shut> doors, List<Spot> goals, int centerX, int centerY, int radius, Last last)
	{
		long stop = Long.MAX_VALUE;
		final PriorityQueue<long[]> open = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
		for (Spot goal : goals)
		{
			final int x = goal.x() >> 4;
			final int y = goal.y() >> 4;
			final long key = key(x, y, ground.floor(x, y, goal.z()));
			if (put(key, 0, (byte) -1))
			{
				open.add(new long[] { 0, key });
			}
		}
		final int limit = radius >> 4;
		while (!open.isEmpty())
		{
			final long[] next = open.poll();
			final int slot = find(next[1]);
			if (_cost[slot] < next[0])
			{
				continue;
			}
			if (next[0] > stop)
			{
				break;
			}
			final int x = x(next[1]);
			final int y = y(next[1]);
			final int z = z(next[1]);
			if ((_entry == null) && last.at((x << 4) + 8, (y << 4) + 8, z))
			{
				_entry = new Spot((x << 4) + 8, (y << 4) + 8, z);
				stop = next[0] + SLACK;
			}
			for (int way = 0; way < 8; way++)
			{
				// Идём от цели назад: шаг делают из соседней клетки в эту.
				final int fromX = x - DX[way];
				final int fromY = y - DY[way];
				if ((Math.abs(fromX - (centerX >> 4)) > limit) || (Math.abs(fromY - (centerY >> 4)) > limit))
				{
					continue;
				}
				int above = Integer.MIN_VALUE;
				for (int up = 0; up <= DROP; up += LAYER)
				{
					final int fromZ = ground.floor(fromX, fromY, z + up);
					if (fromZ == above)
					{
						continue;
					}
					above = fromZ;
					// Вверх — только ступенька, вниз можно и спрыгнуть: из комнаты, где в форте воскресают, другого выхода нет.
					if (((z - fromZ) > CLIMB) || ((fromZ - z) > DROP) || (ground.floor(x, y, fromZ) != z) || !ground.step(fromX, fromY, fromZ, x, y))
					{
						continue;
					}
					final int step = (int) next[0] + ((DX[way] == 0) || (DY[way] == 0) ? STRAIGHT : DIAGONAL) + ((fromZ - z) > CLIMB ? JUMP : 0);
					final long key = key(fromX, fromY, fromZ);
					final int known = find(key);
					if ((_keys[known] == key) && (_cost[known] <= step))
					{
						continue;
					}
					final int toll = toll(doors, fromX, fromY, x, y, z);
					final int cost = step + ((toll * STRAIGHT) / CELL);
					if ((toll < 0) || ((_keys[known] == key) && (_cost[known] <= cost)))
					{
						continue;
					}
					put(key, cost, (byte) way);
					open.add(new long[] { cost, key });
				}
			}
		}
	}

	/**
	 * Где встать у двери, чтобы достать до её середины: по эту сторону, не дальше пары шагов. Дорога подводит к проёму, а середина створки бывает в столбе ворот или в стороне.
	 * @param doors закрытые двери: сквозь них не обходят
	 */
	static Spot beside(Ground ground, Collection<Shut> doors, int x, int y, int z, int toX, int toY)
	{
		final int startX = x >> 4;
		final int startY = y >> 4;
		final Spot start = spot(startX, startY, ground.floor(startX, startY, z));
		final Set<Long> seen = new HashSet<>();
		final Deque<Spot> open = new ArrayDeque<>();
		open.add(start);
		seen.add(key(startX, startY, 0));
		Spot best = start;
		while (!open.isEmpty())
		{
			final Spot at = open.poll();
			if (Math.hypot(at.x() - toX, at.y() - toY) < Math.hypot(best.x() - toX, best.y() - toY))
			{
				best = at;
			}
			final int atX = at.x() >> 4;
			final int atY = at.y() >> 4;
			for (int way = 0; way < 8; way++)
			{
				final int nextX = atX + DX[way];
				final int nextY = atY + DY[way];
				final int floor = ground.floor(nextX, nextY, at.z());
				final Spot next = spot(nextX, nextY, floor);
				if ((Math.max(Math.abs(nextX - startX), Math.abs(nextY - startY)) <= SIDE) && (Math.abs(floor - at.z()) <= CLIMB) && ground.step(atX, atY, at.z(), nextX, nextY) && doors.stream().noneMatch(door -> door.between(at.x(), at.y(), next.x(), next.y(), at.z())) && seen.add(key(nextX, nextY, 0)))
				{
					open.add(next);
				}
			}
		}
		return best;
	}

	private static Spot spot(int cellX, int cellY, int z)
	{
		return new Spot((cellX << 4) + 8, (cellY << 4) + 8, z);
	}

	private static int toll(List<Shut> doors, int fromX, int fromY, int x, int y, int z)
	{
		int toll = 0;
		for (Shut door : doors)
		{
			if ((Math.abs(((fromX << 4) + 8) - door.x()[0]) < 400) && (Math.abs(((fromY << 4) + 8) - door.y()[0]) < 400) && door.between((fromX << 4) + 8, (fromY << 4) + 8, (x << 4) + 8, (y << 4) + 8, z))
			{
				if (door.toll() < 0)
				{
					return -1;
				}
				toll += door.toll();
			}
		}
		return toll;
	}

	/** @return первая от цели клетка, на которой сказали «хватит»; {@code null} — туда дороги нет */
	Spot entry()
	{
		return _entry;
	}

	/** Клетки вокруг точки. Боец встаёт в середину клетки, поэтому и расстояние меряется от неё: до флагштока Нарселла от крайней клетки было бы дальше, чем достаёт умение. */
	static List<Spot> around(Ground ground, int x, int y, int z, int reach, int height)
	{
		final List<Spot> goals = new java.util.ArrayList<>();
		for (int cellX = (x - reach) >> 4; cellX <= ((x + reach) >> 4); cellX++)
		{
			for (int cellY = (y - reach) >> 4; cellY <= ((y + reach) >> 4); cellY++)
			{
				final int atX = (cellX << 4) + 8;
				final int atY = (cellY << 4) + 8;
				final int floor = ground.floor(cellX, cellY, z);
				if ((Math.hypot(atX - x, atY - y) <= reach) && (Math.abs(floor - z) <= height))
				{
					goals.add(new Spot(atX, atY, floor));
				}
			}
		}
		return goals;
	}

	// ---------- Куда шагать ----------

	/** @return сколько до цели отсюда, в единицах мира; −1 — дороги отсюда нет */
	int left(int x, int y, int z, Ground ground)
	{
		final int slot = near(x, y, z, ground);
		return slot < 0 ? -1 : (_cost[slot] * CELL) / STRAIGHT;
	}

	/**
	 * Точки дороги отсюда к цели, по клетке.
	 * @param length не дальше стольких
	 */
	List<Spot> walk(int x, int y, int z, Ground ground, int length)
	{
		final List<Spot> way = new java.util.ArrayList<>();
		int slot = near(x, y, z, ground);
		for (int left = length / CELL; (slot >= 0) && (left > 0); left--)
		{
			final long key = _keys[slot];
			way.add(new Spot((x(key) << 4) + 8, (y(key) << 4) + 8, z(key)));
			if (_way[slot] < 0)
			{
				break;
			}
			final int toX = x(key) + DX[_way[slot]];
			final int toY = y(key) + DY[_way[slot]];
			final long next = key(toX, toY, ground.floor(toX, toY, z(key)));
			slot = find(next);
			if (_keys[slot] != next)
			{
				break;
			}
		}
		return way;
	}

	/** Боец стоит где угодно, хоть вплотную к стене: берётся ближайшая клетка, от которой есть дорога. */
	private int near(int x, int y, int z, Ground ground)
	{
		final int cx = x >> 4;
		final int cy = y >> 4;
		for (int ring = 0; ring <= 4; ring++)
		{
			int best = -1;
			for (int dx = -ring; dx <= ring; dx++)
			{
				for (int dy = -ring; dy <= ring; dy++)
				{
					if (Math.max(Math.abs(dx), Math.abs(dy)) != ring)
					{
						continue;
					}
					final int floor = ground.floor(cx + dx, cy + dy, z);
					final long key = key(cx + dx, cy + dy, floor);
					final int slot = find(key);
					if ((_keys[slot] == key) && (Math.abs(floor - z) <= (2 * CLIMB)) && ((best < 0) || (_cost[slot] < _cost[best])))
					{
						best = slot;
					}
				}
			}
			if (best >= 0)
			{
				return best;
			}
		}
		return -1;
	}

	int size()
	{
		return _size;
	}

	// ---------- Клетки ----------

	private static long key(int x, int y, int z)
	{
		// Единица сверху: ключ никогда не ноль.
		return (1L << 62) | ((x & 0xFFFFFL) << 40) | ((y & 0xFFFFFL) << 20) | ((z + 32768) & 0xFFFFFL);
	}

	private static int x(long key)
	{
		return ((int) ((key >> 40) & 0xFFFFF) << 12) >> 12;
	}

	private static int y(long key)
	{
		return ((int) ((key >> 20) & 0xFFFFF) << 12) >> 12;
	}

	private static int z(long key)
	{
		return (int) (key & 0xFFFFF) - 32768;
	}

	private int find(long key)
	{
		int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 40) & (_keys.length - 1);
		while ((_keys[slot] != 0) && (_keys[slot] != key))
		{
			slot = (slot + 1) & (_keys.length - 1);
		}
		return slot;
	}

	private boolean put(long key, int cost, byte way)
	{
		if ((_size * 2) > _keys.length)
		{
			grow();
		}
		final int slot = find(key);
		final boolean fresh = _keys[slot] == 0;
		_size += fresh ? 1 : 0;
		_keys[slot] = key;
		_cost[slot] = cost;
		_way[slot] = way;
		return fresh;
	}

	private void grow()
	{
		final long[] keys = _keys;
		final int[] cost = _cost;
		final byte[] way = _way;
		_keys = new long[keys.length * 2];
		_cost = new int[keys.length * 2];
		_way = new byte[keys.length * 2];
		Arrays.fill(_way, (byte) -1);
		for (int i = 0; i < keys.length; i++)
		{
			if (keys[i] != 0)
			{
				final int slot = find(keys[i]);
				_keys[slot] = keys[i];
				_cost[slot] = cost[i];
				_way[slot] = way[i];
			}
		}
	}
}
