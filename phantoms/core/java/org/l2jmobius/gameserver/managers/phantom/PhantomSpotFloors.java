// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * L2Hub: соседи входа в место охоты (ключ HunterSpotFloors, раздел 4.165). Таблица строится один раз на список спотов ({@link HuntSpotData#floors}).
 * Две записи с одинаковыми именем и XY остаются двумя спотами. Брони по-прежнему принадлежат самим охотникам.
 */
final class PhantomSpotFloors
{
	static final int RANGE = 2500;
	private static final int FLOOR_TOLERANCE = 64;
	private final Map<HuntSpot, Set<HuntSpot>> _near = new IdentityHashMap<>();

	PhantomSpotFloors(List<HuntSpot> spots)
	{
		for (int i = 0; i < spots.size(); i++)
		{
			final HuntSpot a = spots.get(i);
			final Set<HuntSpot> row = Collections.newSetFromMap(new IdentityHashMap<>());
			_near.put(a, row);
			for (int j = 0; j < i; j++)
			{
				final HuntSpot b = spots.get(j);
				if (samePlace(a, b))
				{
					row.add(b);
					_near.get(b).add(a);
				}
			}
		}
	}

	/** Только при включённом ключе: с выключенным соседей считают по горизонтали, без таблицы. */
	boolean near(HuntSpot a, HuntSpot b)
	{
		if (a == b)
		{
			return true;
		}
		final Set<HuntSpot> row = _near.get(a);
		// После перезагрузки XML старое назначение может дожить до следующего выбора.
		return ((row == null) || !_near.containsKey(b)) ? samePlace(a, b) : row.contains(b);
	}

	private static boolean samePlace(HuntSpot a, HuntSpot b)
	{
		final int x = a.entry.getX();
		final int y = a.entry.getY();
		final int u = b.entry.getX();
		final int v = b.entry.getY();
		final long dx = (long) x - u;
		final long dy = (long) y - v;
		return ((dx * dx) + (dy * dy) < (RANGE * RANGE)) && sameFloor(x, y, a.entry.getZ(), u, v, b.entry.getZ());
	}

	/** Для живого игрока и диагностики берём текущие координаты, а не вход у назначенного места. */
	static boolean close(int x, int y, int z, int u, int v, int w, int range)
	{
		return (Math.hypot(x - u, y - v) < range) && (!PhantomHuntersConfig.HUNTER_SPOT_FLOORS || sameFloor(x, y, z, u, v, w));
	}

	private static boolean sameFloor(int x, int y, int z, int u, int v, int w)
	{
		final long dz = Math.abs((long) z - w);
		if (dz > 800)
		{
			return false;
		}
		if (dz <= 400)
		{
			return true;
		}
		final GeoEngine geo = GeoEngine.getInstance();
		return !twoFloors(geo, x, y, z, w) || !twoFloors(geo, u, v, z, w);
	}

	private static boolean twoFloors(GeoEngine geo, int x, int y, int z, int w)
	{
		return geo.hasGeo(x, y) && floor(geo, x, y, z) && floor(geo, x, y, w);
	}

	private static boolean floor(GeoEngine geo, int x, int y, int z)
	{
		// Слои кратны 8. При отсутствии подходящего слоя Mobius может вернуть высоту запроса.
		final int probe = z | 1;
		final int height = geo.getHeight(x, y, probe);
		return (height != probe) && (Math.abs((long) height - z) <= FLOOR_TOLERANCE);
	}
}
