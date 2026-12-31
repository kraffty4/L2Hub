// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.Map;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/**
 * Уже убитого противника не ищем по месту рождения. Когда он дошёл до укрытия,
 * его вещи тоже могут оказаться за границей зала. Право на подбор проверяется
 * отдельно у самой вещи. Идентификатор бросившего у Item живёт только до первой рассылки.
 */
final class PhantomCatacombDrops
{
	// DropProtection.PROTECTED_MILLIS_TIME. Если защита закончилась раньше, вещь не берём.
	private static final long WINDOW = 15000;
	private final Area _room;
	private final Map<Integer, Body> _fallen = new HashMap<>();

	private record Body(Point at, long until)
	{
		boolean close(Point p, int scatter)
		{
			return (Math.abs((long) at.x() - p.x()) <= scatter) && (Math.abs((long) at.y() - p.y()) <= scatter) &&
				(Math.abs((long) at.z() - p.z()) <= 96);
		}
	}

	PhantomCatacombDrops(Area room)
	{
		_room = room;
	}

	/** Событие убийства приходит с задержкой. Не продлеваем срок уже замеченной смерти. */
	synchronized void fell(int id, Point where, long now)
	{
		if (_room.onFloor(where.z()))
		{
			_fallen.values().removeIf(body -> body.until() <= now);
			_fallen.putIfAbsent(id, new Body(where, now + WINDOW));
		}
	}

	synchronized boolean recent(long now)
	{
		_fallen.values().removeIf(body -> body.until() <= now);
		return !_fallen.isEmpty();
	}

	synchronized boolean sweep(int id, Point at, long now)
	{
		final Body body = _fallen.get(id);
		return _room.onFloor(at.z()) && (body != null) && (body.until() > now) && body.at().equals(at);
	}

	synchronized boolean ground(Point at, int scatter, long now)
	{
		if (!_room.onFloor(at.z()))
		{
			return false;
		}
		for (Body body : _fallen.values())
		{
			if ((body.until() > now) && (_room.contains(at) || body.close(at, scatter)))
			{
				return true;
			}
		}
		return false;
	}
}
