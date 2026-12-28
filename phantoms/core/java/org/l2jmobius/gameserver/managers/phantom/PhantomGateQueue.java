// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * L2Hub: ограничиваем только новые поиски пути к гейткиперу в тике охотников (4.166).
 * Уже готовые маршруты, движение, приглашения и бой идут своим чередом.
 */
final class PhantomGateQueue
{
	static final int LIMIT = 16;
	private final Set<Integer> _waiting = new LinkedHashSet<>();
	private final Set<Integer> _called = new HashSet<>();
	private final Set<Integer> _reserved = new HashSet<>();
	private int _free;
	private Thread _owner;

	void begin(boolean enabled)
	{
		_reserved.clear();
		if (!enabled)
		{
			_waiting.clear();
			_called.clear();
			_owner = null;
			return;
		}

		// Сначала резервируем очередь прошлого тика. Порядок обхода охотников на это не влияет.
		_free = LIMIT;
		final Iterator<Integer> it = _waiting.iterator();
		while (it.hasNext())
		{
			final Integer id = it.next();
			if (!_called.contains(id))
			{
				it.remove();
			}
			else if (_free > 0)
			{
				_reserved.add(id);
				it.remove();
				_free--;
			}
		}
		_called.clear();
		_owner = Thread.currentThread();
	}

	boolean allow(int id)
	{
		if (Thread.currentThread() != _owner)
		{
			return true;
		}
		if (!_called.add(id))
		{
			return false;
		}
		if (_reserved.remove(id))
		{
			return true;
		}
		if (_free > 0)
		{
			_free--;
			return true;
		}
		_waiting.add(id);
		return false;
	}

	void end()
	{
		_owner = null;
	}
}
