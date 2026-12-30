// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Только открытый мир High Five (instanceId = 0). Инстансы сюжета Семи Печатей сюда не входят. */
final class PhantomCatacombGeo implements PhantomCatacombRoads.Terrain
{
	private final GeoEngine _geo = GeoEngine.getInstance();

	@Override
	public Point floor(Point p)
	{
		return _geo.hasGeo(p.x(), p.y()) ? new Point(p.x(), p.y(), _geo.getHeight(p.x(), p.y(), p.z())) : null;
	}

	@Override
	public boolean clear(Point a, Point b)
	{
		return _geo.canMoveToTarget(a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), 0);
	}

	@Override
	public List<Point> path(Point a, Point b, int reach, boolean wide)
	{
		final PhantomPath.Result result = wide
			? PhantomPath.wide(a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), reach)
			: PhantomPath.search(a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), reach, 0, 30000);
		return result.points() == null ? null : result.points().stream().map(p -> new Point(p.getX(), p.getY(), p.getZ())).toList();
	}
}
