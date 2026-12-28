// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * L2Hub: мир отвечает убийце (docs/PHANTOMS.md, раздел 4.246; ключ {@code HunterPkOutcry}). Друзья убитой пешки помнят, кто её убил, свидетели говорят, где его видели, а клан скидывается из казны
 * ({@link PhantomBounty}). Соклановцы помнят и без этого ({@code HunterClanShare}). Убийца — и пешка, и живой: судит не слово, а счётчик ПК сервера.
 */
final class PhantomPkOutcry
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPkOutcry.class.getName());

	/** Карма приходит после события о смерти. */
	private static final long KILL_DELAY = 1000;
	/** Друзей у убитой больше — помнят столько; один убийца поднимает их не чаще: иначе за вечер у него весь мир во врагах. */
	private static final int FRIENDS = 5;
	private static final long FRIENDS_GAP = 3600000;
	/** Место свидетели замечают не чаще; кричат о нём не чаще. Старше часа — уже не след. */
	private static final long LOOK_GAP = 60000;
	private static final long SHOUT_GAP = 1200000;
	private static final long COLD = 3600000;
	private static final int SHOUT_CHANCE = 25;

	private static final String[] SEEN_LINES = { "видел красного %s, крутится у %s", "%s с кармой у места %s, осторожнее там", "кто искал %s? он у %s" };

	/** Где видели и когда. */
	record Trace(String spot, long at)
	{
	}

	private final Map<Integer, Trace> _traces = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _raised = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _shouted = new ConcurrentHashMap<>();

	private PhantomPkOutcry()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PK_OUTCRY;
	}

	/** Пешку убили ({@code PhantomHunterManager.onKilled}); убийство или честный бой — скажет счётчик ПК через секунду. */
	void killed(Player victim, Player killer)
	{
		if (!enabled() || (killer == null) || (killer == victim) || (victim.getPvpFlag() != 0) || (PhantomCompat.karma(victim) > 0) || killer.isCursedWeaponEquipped() || !PhantomFriendDefence.fair(killer, victim))
		{
			return;
		}
		final int before = killer.getPkKills();
		ThreadPool.schedule(() ->
		{
			if ((killer.getPkKills() > before) && (PhantomCompat.karma(killer) > 0))
			{
				murder(victim, killer, System.currentTimeMillis());
			}
		}, KILL_DELAY);
	}

	private void murder(Player victim, Player killer, long now)
	{
		final HuntSpot spot = PhantomHunterManager.spotAt(killer);
		if (spot != null)
		{
			_traces.put(killer.getObjectId(), new Trace(spot.name, now));
		}
		if (now < _raised.getOrDefault(killer.getObjectId(), 0L))
		{
			return;
		}
		_raised.put(killer.getObjectId(), now + FRIENDS_GAP);
		int count = 0;
		final PhantomRelations relations = PhantomRelations.getInstance();
		for (Player friend : PhantomHunterManager.getInstance().inWorld())
		{
			// Друг обоим не судья, а соклановец узнаёт по-своему.
			if ((friend != victim) && (friend != killer) && ((friend.getClanId() == 0) || ((friend.getClanId() != victim.getClanId()) && (friend.getClanId() != killer.getClanId()))) && relations.isFriend(friend, victim) && !relations.isFriend(friend, killer))
			{
				relations.record(friend, killer, PhantomRelations.Kind.FRIEND_KILLED);
				if (++count >= FRIENDS)
				{
					break;
				}
			}
		}
		if (count > 0)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + count + " friends of " + victim.getName() + " remember " + killer.getName() + ".");
		}
	}

	/** Рядом с красным есть свидетели ({@link PhantomPk}, раз в 10 с): запомнить место, изредка — крикнуть о нём. */
	void seen(Player red, List<Player> around, long now)
	{
		final int id = red.getObjectId();
		final Trace last = _traces.get(id);
		if (!enabled() || around.isEmpty() || ((last != null) && ((now - last.at) < LOOK_GAP)))
		{
			return;
		}
		final HuntSpot spot = PhantomHunterManager.spotAt(red);
		if (spot == null)
		{
			return;
		}
		_traces.values().removeIf(trace -> (now - trace.at) > COLD);
		_shouted.values().removeIf(until -> now >= until);
		_raised.values().removeIf(until -> now >= until);
		_traces.put(id, new Trace(spot.name, now));
		if (!_shouted.containsKey(id) && (Rnd.get(100) < SHOUT_CHANCE))
		{
			_shouted.put(id, now + SHOUT_GAP);
			final Player witness = around.get(Rnd.get(around.size()));
			PhantomChat.getInstance().hunterShout(witness, PhantomSpeech.format(SEEN_LINES[Rnd.get(SEEN_LINES.length)], red.getName(), PhantomText.spotName(spot.name)));
		}
	}

	/** @return где его видели за последний час, или {@code null} */
	Trace trace(int id, long now)
	{
		final Trace trace = enabled() ? _traces.get(id) : null;
		return (trace != null) && ((now - trace.at) <= COLD) ? trace : null;
	}

	/** Самопроверка PKNATURE: след и память — с чистого листа. */
	void forget(int id)
	{
		_raised.remove(id);
		_shouted.remove(id);
		_traces.remove(id);
	}

	static PhantomPkOutcry getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomPkOutcry INSTANCE = new PhantomPkOutcry();
	}
}