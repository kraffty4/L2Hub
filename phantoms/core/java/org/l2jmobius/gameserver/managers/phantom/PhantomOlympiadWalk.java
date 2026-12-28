// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/** Соперник уже на дистанции боя, но за препятствием. Намерение ATTACK ведёт по прямой и может упереться в колонну. */
final class PhantomOlympiadWalk
{
	private static final int PROGRESS = 48;
	private static final long STUCK = 3000;
	private static final long RETRY = 6000;
	private static final int SEARCH_LIMIT = 1800;
	private final Map<Integer, Approach> _waiting = new ConcurrentHashMap<>();

	/** В фоне остаются только координаты. Первую точку пути применяет сам боец под замком арены. */
	private static final class Approach
	{
		final int instance;
		final int game;
		final int rival;
		final Location from;
		final Location to;
		final long since;
		long requested;
		boolean walking;
		volatile Location turn;

		Approach(Player player, Player opponent, long now)
		{
			instance = player.getInstanceId();
			game = player.getOlympiadGameId();
			rival = opponent.getObjectId();
			from = new Location(player.getX(), player.getY(), player.getZ());
			to = new Location(opponent.getX(), opponent.getY(), opponent.getZ());
			since = now;
		}

		void search()
		{
			final List<Location> way = PhantomPath.find(from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ(), 0, instance, SEARCH_LIMIT);
			if ((way != null) && !way.isEmpty())
			{
				turn = way.get(0);
			}
		}
	}

	void clear(Player player)
	{
		if (!_waiting.isEmpty())
		{
			_waiting.remove(player.getObjectId());
		}
	}

	private static boolean blocked(GeoEngine geo, Player player, Player opponent)
	{
		if (!geo.canSeeTarget(player, opponent))
		{
			return true;
		}
		// У края колонны соперника видно, а пройти можно только в одну сторону. Стрелку и магу подходить не надо.
		return !PhantomTactics.ranged(player) && !PhantomCompanionManager.inReach(player, opponent, player.getPhysicalAttackRange())
			&& !PhantomCompat.canMoveToTarget(geo, player.getX(), player.getY(), player.getZ(), opponent.getX(), opponent.getY(), opponent.getZ(), player.getInstanceId());
	}

	boolean around(Player player, Player opponent, long now)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		if (player.isMovementDisabled() || player.isAttackingNow() || opponent.isAlikeDead() || (opponent.getInstanceId() != player.getInstanceId()) || !blocked(geo, player, opponent))
		{
			clear(player);
			return false;
		}

		final int id = player.getObjectId();
		final Approach route = _waiting.get(id);
		if ((route == null) || (route.rival != opponent.getObjectId()) || (route.instance != player.getInstanceId()) || (route.game != player.getOlympiadGameId())
			|| (opponent.calculateDistance3D(route.to) > 192) || ((route.requested != 0) && ((now - route.requested) >= RETRY)))
		{
			_waiting.put(id, new Approach(player, opponent, now));
			return false;
		}

		// Не сбивать поворот атакой по прямой. Свободный проход, смена цели и конец матча прерывают его сразу.
		final Location turn = route.turn;
		if (route.walking)
		{
			if (player.isMoving() && (player.calculateDistance2D(turn) > 24))
			{
				return true;
			}
			clear(player);
			return false;
		}

		// При упоре в стену isMoving бывает true, хотя координаты не меняются.
		if (player.calculateDistance3D(route.from) >= PROGRESS)
		{
			_waiting.put(id, new Approach(player, opponent, now));
			return false;
		}
		if (turn != null)
		{
			if ((player.calculateDistance2D(turn) > 24) && PhantomCompat.canMoveToTarget(geo, player.getX(), player.getY(), player.getZ(), turn.getX(), turn.getY(), turn.getZ(), route.instance))
			{
				player.setRunning();
				player.getAI().setIntentionMoveTo(turn);
				route.walking = true;
				return true;
			}
			return false;
		}
		if ((route.requested == 0) && ((now - route.since) >= STUCK))
		{
			route.requested = now;
			ThreadPool.execute(route::search);
		}
		return false;
	}
}
