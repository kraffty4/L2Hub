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
	private static final long BUDGET = 500_000_000L;
	private static final long MAX_WAIT = 30_000_000_000L;
	private final Map<Integer, Due> _pending = new LinkedHashMap<>();
	private final LongSupplier _clock;
	private boolean _enabled;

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
			_pending.put(id, new Due(player, _clock.getAsLong()));
		}
	}

	// После городских сделок по-прежнему пишем сразу. Этим покрыта и ожидавшая запись.
	void saveNow(Player player)
	{
		player.storeMe();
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
			// Как минимум один за проход. Просроченных на начало прохода не откладываем снова.
			if (_enabled && wrote && ((start - due.since()) < MAX_WAIT) && ((_clock.getAsLong() - start) >= BUDGET))
			{
				break;
			}
			it.remove();
			final Player player = due.player();
			try
			{
				if ((World.getPlayer(player.getObjectId()) == player) && PhantomManager.getInstance().isPhantom(player) && player.isOnline())
				{
					wrote = true;
					player.storeMe();
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "PhantomSaveQueue: " + player.getObjectId() + " store failed.", e);
			}
		}
	}
}
