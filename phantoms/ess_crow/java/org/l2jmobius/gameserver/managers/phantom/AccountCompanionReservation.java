// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.Map;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Резерв одного ID на время загрузки, выгрузки игрока или жизни напарника аккаунта. */
public final class AccountCompanionReservation
{
	private static final Map<Integer, Object> ACTIVE = new HashMap<>();
	private static final Map<Integer, LogoutLease> LOGOUTS = new HashMap<>();

	private AccountCompanionReservation()
	{
	}

	public static synchronized SummonLease trySummon(int characterId)
	{
		if ((characterId <= 0) || LOGOUTS.containsKey(characterId) || ACTIVE.containsKey(characterId)
			|| (World.getPlayer(characterId) != null) || (World.findObject(characterId) != null))
		{
			return null;
		}
		final SummonLease lease = new SummonLease(characterId);
		ACTIVE.put(characterId, lease);
		return lease;
	}

	/** Вход и операции со слотом пользуются одним резервом. Штатный вход вправе вытеснить офлайн-торговца. */
	public static synchronized LoginLease tryLogin(int characterId)
	{
		if ((characterId <= 0) || LOGOUTS.containsKey(characterId) || ACTIVE.containsKey(characterId))
		{
			return null;
		}
		final LoginLease lease = new LoginLease(characterId);
		ACTIVE.put(characterId, lease);
		return lease;
	}

	/** При штатном выходе World освобождается раньше сохранения и выгрузки всех предметов. */
	public static synchronized LogoutLease tryLogout(Player player)
	{
		final int id = player.getObjectId();
		final Player current = World.getPlayer(id);
		final var object = World.findObject(id);
		if ((ACTIVE.get(id) instanceof SummonLease) || LOGOUTS.containsKey(id)
			|| ((current != null) && (current != player)) || ((object != null) && (object != player))
			|| (!player.isOnline() && (current != player) && (object != player)))
		{
			return null;
		}
		final LogoutLease lease = new LogoutLease(id);
		LOGOUTS.put(id, lease);
		return lease;
	}

	public static final class LogoutLease implements AutoCloseable
	{
		private final int _characterId;

		private LogoutLease(int characterId)
		{
			_characterId = characterId;
		}

		@Override
		public void close()
		{
			synchronized (AccountCompanionReservation.class)
			{
				LOGOUTS.remove(_characterId, this);
			}
		}
	}

	public static final class SummonLease
	{
		private final int _characterId;

		private SummonLease(int characterId)
		{
			_characterId = characterId;
		}

		/** Освобождает только собственный резерв после прекращения записей и удаления объекта из мира. */
		public boolean release()
		{
			synchronized (AccountCompanionReservation.class)
			{
				if (ACTIVE.get(_characterId) != this)
				{
					return true;
				}
				return (World.getPlayer(_characterId) == null) && (World.findObject(_characterId) == null) && ACTIVE.remove(_characterId, this);
			}
		}
	}

	public static final class LoginLease implements AutoCloseable
	{
		private final int _characterId;

		private LoginLease(int characterId)
		{
			_characterId = characterId;
		}

		public boolean isFor(int characterId)
		{
			synchronized (AccountCompanionReservation.class)
			{
				return (_characterId == characterId) && (ACTIVE.get(characterId) == this);
			}
		}

		/** Старый вход, в том числе офлайн-торговля, может ещё выгружать вещи под своим резервом. */
		public boolean canLoad()
		{
			synchronized (AccountCompanionReservation.class)
			{
				return (ACTIVE.get(_characterId) == this) && !LOGOUTS.containsKey(_characterId);
			}
		}

		public int characterId()
		{
			return _characterId;
		}

		@Override
		public void close()
		{
			synchronized (AccountCompanionReservation.class)
			{
				ACTIVE.remove(_characterId, this);
			}
		}
	}
}
