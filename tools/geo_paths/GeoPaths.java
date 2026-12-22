package org.l2jmobius.gameserver.managers.phantom;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;

import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub: проверка набора геодаты классами самого сервера без запуска мира (tools/geo_paths.py). Аргументы: папка набора, файл закрытых дверей.
 * На входе — по команде в строке, на выходе — по строке на команду (поля через «;»):<br>
 * path имя x y z tx ty tz reach — маршрут охотника ({@link PhantomPath}, сетка 96): итог, длина, самая низкая точка;<br>
 * move имя x y z tx ty tz — прямая ({@code canMoveToTarget});<br>
 * flood имя x y z tx ty reach окно потолок [путь] — заливка с клетки на клетку: есть ли дорога вообще, даже если сетка охотника в неё не попадает;<br>
 * steps имя x y z x y z … — какие шаги этой дороги закрыты на наборе, с высотой и маской клеток.
 */
public class GeoPaths
{
	private static final int EXPANDED = 30000; // как PhantomPath.MAX_EXPANDED
	private static GeoEngine _geo;

	public static void main(String[] args) throws Exception
	{
		GeoEngineConfig.GEODATA_PATH = Path.of(args[0]);
		GeoEngineConfig.PATHFINDING = 2;
		GeoEngineConfig.AVOID_OBSTRUCTED_PATH_NODES = true;
		DoorData.load(Path.of(args[1]));
		_geo = GeoEngine.getInstance();
		final Scanner in = new Scanner(System.in, "UTF-8");
		while (in.hasNextLine())
		{
			final String[] p = in.nextLine().trim().split("\\s+");
			if (p.length < 3)
			{
				continue;
			}
			final int[] v = new int[p.length - 2];
			for (int i = 0; i < v.length; i++)
			{
				v[i] = Integer.parseInt(p[i + 2]);
			}
			switch (p[0])
			{
				case "path":
				{
					path(p[1], v);
					break;
				}
				case "move":
				{
					System.out.println(p[1] + ";" + _geo.canMoveToTarget(v[0], v[1], v[2], v[3], v[4], _geo.getHeight(v[3], v[4], v[5]), 0));
					break;
				}
				case "flood":
				{
					flood(p[1], v);
					break;
				}
				case "steps":
				{
					steps(p[1], v);
					break;
				}
				default:
				{
					throw new IllegalArgumentException(p[0]);
				}
			}
		}
	}

	private static void path(String name, int[] v)
	{
		final PhantomPath.Result result = PhantomPath.search(v[0], v[1], v[2], v[3], v[4], v[5], v[6], 0, EXPANDED);
		double length = 0;
		int lowest = v[2];
		int x = v[0];
		int y = v[1];
		if (result.points() != null)
		{
			for (Location point : result.points())
			{
				length += Math.hypot(point.getX() - x, point.getY() - y);
				x = point.getX();
				y = point.getY();
				lowest = Math.min(lowest, point.getZ());
			}
		}
		System.out.println(String.format(Locale.ROOT, "%s;%s;%.0f;%d", name, result.state(), length, lowest));
	}

	private static int mask(int gx, int gy, int z)
	{
		int mask = 0;
		for (int bit = 1; bit < 16; bit <<= 1)
		{
			mask |= _geo.checkNearestNswe(gx, gy, z, bit) ? bit : 0;
		}
		return mask;
	}

	private static void steps(String name, int[] v)
	{
		int closed = 0;
		final StringBuilder out = new StringBuilder();
		for (int i = 0; (i + 5) < v.length; i += 3)
		{
			if (_geo.canMoveToTarget(v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4], v[i + 5], 0))
			{
				continue;
			}
			closed++;
			final int ax = GeoEngine.getGeoX(v[i]);
			final int ay = GeoEngine.getGeoY(v[i + 1]);
			final int bx = GeoEngine.getGeoX(v[i + 3]);
			final int by = GeoEngine.getGeoY(v[i + 4]);
			out.append(String.format(Locale.ROOT, " | %d,%d,%d высота %d маска %X -> %d,%d,%d высота %d маска %X", v[i], v[i + 1], v[i + 2], _geo.getNearestZ(ax, ay, v[i + 2]), mask(ax, ay, v[i + 2]), v[i + 3], v[i + 4], v[i + 5], _geo.getNearestZ(bx, by, v[i + 5]), mask(bx, by, v[i + 5])));
		}
		System.out.println(name + ";" + closed + ";" + ((v.length / 3) - 1) + out);
	}

	private static long key(int gx, int gy, int z)
	{
		return ((long) gx << 40) | ((long) gy << 20) | (z + 100000);
	}

	private static void flood(String name, int[] v)
	{
		final int window = v[6] / 16;
		final boolean trace = v.length > 8;
		final int cx = GeoEngine.getGeoX((v[0] + v[3]) / 2);
		final int cy = GeoEngine.getGeoY((v[1] + v[4]) / 2);
		final int sx = GeoEngine.getGeoX(v[0]);
		final int sy = GeoEngine.getGeoY(v[1]);
		final int[] start = { sx, sy, _geo.getNearestZ(sx, sy, v[2]) };
		final Set<Long> seen = new HashSet<>();
		final Map<int[], int[]> parents = new IdentityHashMap<>();
		final ArrayDeque<int[]> open = new ArrayDeque<>();
		seen.add(key(sx, sy, start[2]));
		open.add(start);
		int[] found = null;
		while (!open.isEmpty() && (seen.size() < v[7]))
		{
			final int[] cell = open.poll();
			final int x = GeoEngine.getWorldX(cell[0]);
			final int y = GeoEngine.getWorldY(cell[1]);
			if (Math.hypot(x - v[3], y - v[4]) <= v[5])
			{
				found = cell;
				break;
			}
			for (int dx = -1; dx <= 1; dx++)
			{
				for (int dy = -1; dy <= 1; dy++)
				{
					final int gx = cell[0] + dx;
					final int gy = cell[1] + dy;
					if (((dx == 0) && (dy == 0)) || (Math.abs(gx - cx) > window) || (Math.abs(gy - cy) > window))
					{
						continue;
					}
					final int z = _geo.getNearestZ(gx, gy, cell[2]);
					if (seen.contains(key(gx, gy, z)) || !_geo.canMoveToTarget(x, y, cell[2], GeoEngine.getWorldX(gx), GeoEngine.getWorldY(gy), z, 0))
					{
						continue;
					}
					seen.add(key(gx, gy, z));
					final int[] next = { gx, gy, z };
					open.add(next);
					if (trace)
					{
						parents.put(next, cell);
					}
				}
			}
		}
		final StringBuilder road = new StringBuilder();
		if (trace)
		{
			for (int[] cell = found; cell != null; cell = parents.get(cell))
			{
				road.insert(0, GeoEngine.getWorldX(cell[0]) + " " + GeoEngine.getWorldY(cell[1]) + " " + cell[2] + " ");
			}
		}
		System.out.println(name + ";" + (found != null ? "READY" : open.isEmpty() ? "CLOSED" : "LIMIT") + ";" + seen.size() + ";" + road.toString().trim());
	}
}
