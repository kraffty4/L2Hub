// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.mechanics.siege;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Одна осада. Все операции под замком FortSiege. Числа для рубильников и блокировки — прикидка, см. docs/FORTS.md. */
final class FortPower
{
	enum Result { CLOSED, CARD, OPEN, LOCKED, WRONG, OFF }

	static final double LOW = 0.25;
	private static final int TRIES = 3;
	private static final long LOCK = 60000;
	private final int _units;
	private final Set<Integer> _down = new HashSet<>();
	private int _code;
	private int _errors;
	private long _until;
	private boolean _open;
	private volatile boolean _off;
	private volatile boolean _won;

	FortPower(int units, int code)
	{
		_units = units;
		reset(code);
	}

	void reset(int code)
	{
		_code = code;
		_down.clear();
		_errors = 0;
		_until = 0;
		_open = false;
		_off = _units == 0;
		_won = false;
	}

	boolean cut(int id, boolean smith, double hp)
	{
		return smith && (hp > 0) && (hp <= LOW) && (_down.size() < _units) && _down.add(id);
	}

	boolean down(int id)
	{
		return _down.contains(id);
	}

	int remaining()
	{
		return _units - _down.size();
	}

	Result enter(BooleanSupplier pay)
	{
		if (_open || _off || (remaining() != 0))
		{
			return Result.CLOSED;
		}
		_open = pay.getAsBoolean();
		return _open ? Result.OPEN : Result.CARD;
	}

	boolean off()
	{
		return _off;
	}

	boolean open()
	{
		return _open;
	}

	Result type(String answer, long now)
	{
		if (!_open || _off)
		{
			return Result.CLOSED;
		}
		if (now < _until)
		{
			return Result.LOCKED;
		}
		if (Integer.toString(_code).equals(answer))
		{
			_off = true;
			return Result.OFF;
		}
		if (++_errors >= TRIES)
		{
			_errors = 0;
			_until = now + LOCK;
			return Result.LOCKED;
		}
		return Result.WRONG;
	}

	/** Кузнец видит расшифровку, остальные — подсказку по одной цифре на блоках и у двери. */
	String hint(int index, boolean smith)
	{
		final String code = Integer.toString(_code);
		if (smith)
		{
			return code;
		}
		return new StringBuilder("***").replace(index, index + 1, code.substring(index, index + 1)).toString();
	}

	boolean win(boolean commandersGone, boolean captainSafe)
	{
		if (_won || !_off || !commandersGone || !captainSafe)
		{
			return false;
		}
		_won = true;
		return true;
	}

	boolean won()
	{
		return _won;
	}
}
