// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Личный след. Следующая точка считается пройденной только после наблюдения персонажа рядом с ней. */
final class PhantomCatacombWalk
{
	enum Move
	{
		ARRIVED, MOVING, BLOCKED
	}

	private static final int CLOSE = 32;
	private final List<Point> _seen = new ArrayList<>();
	private int _next;
	private int _misses;
	private Point _goal;
	private Point _last;
	private long _since;
	private boolean _dived;

	void begin()
	{
		_seen.clear();
		_next = 0;
		_misses = 0;
		_goal = null;
		_last = null;
		_since = 0;
		_dived = false;
	}

	static Point position(Player p)
	{
		return new Point(p.getX(), p.getY(), p.getZ());
	}

	static boolean wet(Player p)
	{
		return p.isInsideZone(ZoneId.WATER) || p.isInWater();
	}

	static double gap(Point a, Point b)
	{
		return Math.hypot(a.distance(b), (double) a.z() - b.z());
	}

	int reached()
	{
		return _next;
	}

	List<Point> trail(int from)
	{
		return ((_seen.size() <= from) || (from < 0)) ? List.of() : List.copyOf(_seen.subList(from, _seen.size()));
	}

	/** Безопасный повтор при восстановлении похода. Стартуем от ближайшей точки на своём плече пути. */
	boolean resume(Point at, List<Point> steps)
	{
		begin();
		double distance = Double.MAX_VALUE;
		for (int i = 0; i < steps.size(); i++)
		{
			final double d = gap(steps.get(i), at);
			if (d < distance)
			{
				distance = d;
				_next = i;
			}
		}
		return !steps.isEmpty() && (distance <= 1200);
	}

	private void observe(Point here, long now)
	{
		if ((_last == null) || (gap(_last, here) > 8))
		{
			_last = here;
			_since = now;
			_misses = 0;
		}
	}

	/** У выхода ждали остановки до проверки движения. Зависший флаг не должен держать всю группу. */
	boolean waitForMove(Player p, long now)
	{
		if (!p.isMoving())
		{
			return false;
		}
		observe(position(p), now);
		if (now - _since > 15000)
		{
			p.stopMove(null);
			return p.isMoving();
		}
		return true;
	}

	/** На обратном пути при повторе уже оказались на своей последней точке и обсохли. */
	static boolean ashore(Player p, Point shore)
	{
		return !p.isMoving() && !p.isIn7sDungeon() && !wet(p) && (gap(position(p), shore) <= CLOSE);
	}

	Move go(Player p, List<Point> points, boolean water, long now)
	{
		if ((points == null) || points.isEmpty())
		{
			return Move.BLOCKED;
		}
		final Point here = position(p);
		_dived |= water && wet(p);
		observe(here, now);
		if (p.isMoving())
		{
			return now - _since > 15000 ? Move.BLOCKED : Move.MOVING;
		}
		while (_next < points.size())
		{
			final Point dest = points.get(_next);
			if (gap(here, dest) <= CLOSE)
			{
				_seen.add(here);
				_next++;
				_goal = null;
				_misses = 0;
				_since = now;
				continue;
			}
			if (!dest.equals(_goal))
			{
				_goal = dest;
				_misses = 0;
				_since = now;
			}
			if (p.isCastingNow() || p.isAttackingNow())
			{
				return now - _since > 15000 ? Move.BLOCKED : Move.MOVING;
			}
			if ((++_misses > 3) || ((now - _since) > 15000))
			{
				return Move.BLOCKED;
			}
			if (!water && !new PhantomCatacombGeo().clear(here, dest))
			{
				return Move.BLOCKED;
			}
			p.setRunning();
			p.moveToLocation(dest.x(), dest.y(), dest.z(), 0);
			return Move.MOVING;
		}
		return (water && (!_dived || wet(p))) ? Move.BLOCKED : Move.ARRIVED;
	}
}
