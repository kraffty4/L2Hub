// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding;
import org.l2jmobius.gameserver.util.LocationUtil;

/** Путь лидера по фактически пройденным точкам, когда прямой маршрут к месту в строю недоступен. */
final class AccountCompanionFollowTrail
{
	private static final int TRAIL_LIMIT = 180;
	private static final int WAYPOINT_RANGE = 1100;
	private static final Map<Player, Trail> TRAILS = Collections.synchronizedMap(new WeakHashMap<>());

	private static final class Trail
	{
		int instanceId;
		final List<Location> points = new ArrayList<>();
	}

	private AccountCompanionFollowTrail()
	{
	}

	static void remember(Player owner)
	{
		final Trail trail = TRAILS.computeIfAbsent(owner, ignored -> new Trail());
		final Location position = owner.getLocation();
		synchronized (trail)
		{
			final Location previous = trail.points.isEmpty() ? null : trail.points.getLast();
			if ((trail.instanceId != owner.getInstanceId()) || ((previous != null) && (LocationUtil.calculateDistance(previous, position, true, false) > 2500)))
			{
				trail.points.clear();
				trail.instanceId = owner.getInstanceId();
			}
			if (trail.points.isEmpty() || (LocationUtil.calculateDistance(trail.points.getLast(), position, true, false) >= 100))
			{
				trail.points.add(position);
				if (trail.points.size() > TRAIL_LIMIT)
				{
					trail.points.removeFirst();
				}
			}
		}
	}

	static Location destination(Player actor, Player owner, Location slot, Location previous)
	{
		if ((actor.getInstanceId() != owner.getInstanceId()) || (actor.calculateDistance3D(slot) <= 55) || reachable(actor, slot))
		{
			return slot;
		}
		// Не меняем доступную цель посреди движения по лестнице.
		if (actor.isMoving() && (previous != null) && (actor.calculateDistance3D(previous) > 55) && reachable(actor, previous))
		{
			return previous;
		}
		final Trail trail = TRAILS.get(owner);
		if (trail == null)
		{
			return slot;
		}
		final List<Location> points;
		synchronized (trail)
		{
			if (trail.instanceId != actor.getInstanceId())
			{
				return slot;
			}
			points = List.copyOf(trail.points);
		}
		// Выбираем последнюю достижимую точку маршрута, не прыгая через стену или перекрытие.
		for (int i = points.size() - 1; i >= 0; i--)
		{
			final Location point = points.get(i);
			final double distance = actor.calculateDistance3D(point);
			if ((distance > 80) && (distance <= WAYPOINT_RANGE) && reachable(actor, point))
			{
				// В широком проходе соседние участники идут сбоку от одной точки маршрута.
				final var party = actor.getParty();
				final int index = party == null ? 0 : Math.max(0, party.getMembers().indexOf(actor) - 1);
				final double direction = Math.atan2(point.getY() - actor.getY(), point.getX() - actor.getX()) + Math.PI / 2;
				final int offset = ((index % 2) == 0 ? 1 : -1) * (20 + 15 * (index / 2));
				final int x = point.getX() + (int) (offset * Math.cos(direction));
				final int y = point.getY() + (int) (offset * Math.sin(direction));
				final int z = GeoEngine.getInstance().getHeight(x, y, point.getZ());
				final Location separate = new Location(x, y, z);
				if ((Math.abs(z - point.getZ()) <= 48) && reachable(actor, separate))
				{
					return separate;
				}
				return point;
			}
		}
		int attempts = 0;
		for (int i = points.size() - 1; !actor.isMoving() && (i >= 0) && (attempts < 3); i--)
		{
			final Location point = points.get(i);
			final double distance = actor.calculateDistance3D(point);
			if ((distance <= 80) || (distance > 1600) || (Math.abs(actor.getZ() - point.getZ()) > 180))
			{
				continue;
			}
			attempts++;
			final var path = PathFinding.getInstance().findPath(actor.getX(), actor.getY(), actor.getZ(), point.getX(), point.getY(), point.getZ(), actor.getInstanceWorld(), true);
			if (path != null)
			{
				for (var node : path)
				{
					final Location waypoint = new Location(node.getX(), node.getY(), node.getZ());
					if ((actor.calculateDistance3D(waypoint) > 55) && reachable(actor, waypoint))
					{
						return waypoint;
					}
				}
			}
		}
		return slot;
	}

	private static boolean reachable(Player actor, Location destination)
	{
		return GeoEngine.getInstance().canMoveToTarget(actor.getX(), actor.getY(), actor.getZ(), destination.getX(), destination.getY(), destination.getZ(), actor.getInstanceWorld());
	}
}
