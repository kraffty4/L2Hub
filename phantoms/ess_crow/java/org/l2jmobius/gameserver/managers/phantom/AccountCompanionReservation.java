package org.l2jmobius.gameserver.managers.phantom;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.l2jmobius.gameserver.entity.World;

/** Резерв одного ID на время загрузки игрока или жизни напарника аккаунта. */
public final class AccountCompanionReservation
{
	private static final ConcurrentMap<Integer, Object> ACTIVE = new ConcurrentHashMap<>();

	private AccountCompanionReservation()
	{
	}

	public static SummonLease trySummon(int characterId)
	{
		if (characterId <= 0)
		{
			return null;
		}

		final SummonLease lease = new SummonLease(characterId);
		if (ACTIVE.putIfAbsent(characterId, lease) != null)
		{
			return null;
		}

		if (World.getPlayer(characterId) != null)
		{
			ACTIVE.remove(characterId, lease);
			return null;
		}

		return lease;
	}

	/** Вход и операции со слотом пользуются одним резервом. Штатный вход вправе вытеснить офлайн-торговца. */
	public static LoginLease tryLogin(int characterId)
	{
		if (characterId <= 0)
		{
			return null;
		}

		final LoginLease lease = new LoginLease(characterId);
		return ACTIVE.putIfAbsent(characterId, lease) == null ? lease : null;
	}

	public static final class SummonLease
	{
		private final int _characterId;

		private SummonLease(int characterId)
		{
			_characterId = characterId;
		}

		/** Вызывать после подтверждённого сохранения и удаления из мира либо после отмены до появления. */
		public boolean release()
		{
			return (World.getPlayer(_characterId) == null) && ACTIVE.remove(_characterId, this);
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
			return (_characterId == characterId) && (ACTIVE.get(characterId) == this);
		}

		@Override
		public void close()
		{
			ACTIVE.remove(_characterId, this);
		}
	}
}
