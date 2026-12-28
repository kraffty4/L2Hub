// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/** HunterSpotLoad. Стычка с мобом сбрасывает простой, но может не принести ни капли опыта. Смотрим на добычу за несколько респаунов. */
final class PhantomSpotPace
{
	/** Нижняя граница — опыт одного обычного моба этого места за шесть минут. */
	static final long WATCH = 6 * 60000L;
	/** Отдельный тик может уйти на тактику или баф. Долгое отсутствие — уже другое занятие. */
	private static final long GAP = 60000;
	private static final long STEP = 4000;
	private static final long RETRY = 60000;
	private static final long REST = 12 * 60000L;
	private static final long AVOID = 20 * 60000L;

	private HuntSpot _place;
	private long _arrival;
	private int _level;
	private boolean _party;
	private long _active;
	private long _window;
	private long _exp;
	private long _last;
	private long _next;
	private HuntSpot _previous;
	private long _left;

	void pause()
	{
		_place = null;
	}

	/** Время в дороге, в городе и на посторонних занятиях не считается. Первые решения после общего входа разнесены по минуте. */
	boolean poor(HuntSpot place, long arrival, int level, boolean party, long exp, double usual, long now, int order)
	{
		final long elapsed = now - _last;
		final boolean restart = (_place != place) || (_arrival != arrival) || (_level != level) || (_party != party) || (elapsed < 0) || (elapsed > GAP) || (exp < _exp);
		_last = now;
		if (restart)
		{
			_place = place;
			_arrival = arrival;
			_level = level;
			_party = party;
			_active = 0;
			_exp = exp;
			_next = 0;
			_window = WATCH + (Math.floorMod(order, 30) * 2000L);
			return false;
		}
		_active += Math.min(STEP, elapsed);
		if ((_active < _window) || (now < _next))
		{
			return false;
		}
		if ((usual <= 0) || ((exp - _exp) >= (usual * _active / WATCH)))
		{
			_active = 0;
			_exp = exp;
			_window = WATCH;
			return false;
		}
		return (_previous == null) || ((now - _left) >= REST);
	}

	/** Нет доступной замены — не перебирать весь мир каждые две секунды. */
	void tried(long now)
	{
		_next = now + RETRY;
	}

	HuntSpot previous(long now)
	{
		return ((now - _left) < AVOID) ? _previous : null;
	}

	long gained(long exp)
	{
		return exp - _exp;
	}

	long minutes()
	{
		return _active / 60000;
	}

	void left(long now)
	{
		_previous = _place;
		_left = now;
		pause();
	}
}
