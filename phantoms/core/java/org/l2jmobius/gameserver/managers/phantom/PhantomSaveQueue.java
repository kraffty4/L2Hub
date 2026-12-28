// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Плановые сохранения и смены уровня в потоке тика охотников (§4.166, HunterTickBudget).
 * Храним ссылку только для проверки того же сеанса. Прежний объект после выхода писать нельзя.
 */
final class PhantomSaveQueue
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSaveQueue.class.getName());
	private static final int MAX_PENDING = 1024;
	private static final long BUDGET = 500_000_000L;
	private static final long MAX_WAIT = 30_000_000_000L;
	private final Map<Integer, Due> _pending = new LinkedHashMap<>();
	private final LongSupplier _clock;
	private boolean _enabled;
	private boolean _limitBacklog;

	void limitBacklog(boolean limit)
	{
		_limitBacklog = limit;
	}

	private record Due(Player player, long since)
	{
	}

	PhantomSaveQueue(LongSupplier clock)
	{
		_clock = clock;
	}

	void begin(boolean enabled)
	{
		_enabled = enabled;
	}

	void request(Player player)
	{
		if (!_enabled)
		{
			saveNow(player);
			return;
		}

		final int id = player.getObjectId();
		final Due old = _pending.get(id);
		if ((old == null) || (old.player() != player))
		{
			_pending.remove(id);
			if (_limitBacklog && (_pending.size() >= MAX_PENDING))
			{
				// При переполнении пишем старейшего сразу, не вытесняя его без сохранения.
				final var it = _pending.values().iterator();
				final Due oldest = it.next();
				it.remove();
				savePending(oldest.player());
			}
			_pending.put(id, new Due(player, _clock.getAsLong()));
		}
	}

	// После городских сделок по-прежнему пишем сразу. Этим покрыта и ожидавшая запись.
	void saveNow(Player player)
	{
		PhantomCompat.store(player);
		_pending.remove(player.getObjectId());
	}

	void end()
	{
		if (_pending.isEmpty())
		{
			return;
		}

		final long start = _clock.getAsLong();
		final var it = _pending.values().iterator();
		boolean wrote = false;
		while (it.hasNext())
		{
			final Due due = it.next();
			// Как минимум один за проход. В обычном режиме пишем всех просроченных.
			// С ограничением очереди (High Five) не списываем секунды ожидания всей очереди
			// за один тик. Просроченные остаются в начале, немедленные сохранения сделок не откладываем.
			if (_enabled && wrote && (_limitBacklog || ((start - due.since()) < MAX_WAIT)) && ((_clock.getAsLong() - start) >= BUDGET))
			{
				break;
			}
			it.remove();
			wrote |= savePending(due.player());
		}
	}

	private boolean savePending(Player player)
	{
		try
		{
			if ((World.getPlayer(player.getObjectId()) == player) && PhantomManager.getInstance().isPhantom(player) && player.isOnline())
			{
				PhantomCompat.storePlanned(player);
				return true;
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "PhantomSaveQueue: " + player.getObjectId() + " store failed.", e);
			return true;
		}
		return false;
	}
}
