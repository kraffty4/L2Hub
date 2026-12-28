// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;

/**
 * Войны на Alt+B (HunterClanWarMap, раздел 4.161). В памяти остаются только ключи пар и время урона.
 * Позиции и состав берём на один запрос доски, только для кланов со взаимной войной на текущей странице.
 */
final class PhantomWarContacts
{
	private static final int NEAR = 1200;
	private static final int HEIGHT = 400;
	static final int RECENT_SECONDS = 10;
	private static final int LIMIT = 2048;

	/** Один ключ на оба направления. Смена клана или инстанса не переносит бой на другую пару. */
	private record Pair(int first, int second, int firstClan, int secondClan, int instance)
	{
		static Pair of(int a, int b, int clanA, int clanB, int instance)
		{
			return a < b ? new Pair(a, b, clanA, clanB, instance) : new Pair(b, a, clanB, clanA, instance);
		}

		boolean atWar()
		{
			final ClanTable clans = ClanTable.getInstance();
			return PhantomCompat.atWar(clans.getClan(firstClan), clans.getClan(secondClan));
		}
	}

	private static final Map<Pair, Long> HITS = new LinkedHashMap<>();
	private static ConsumerEventListener _listener;
	private static volatile int _generation;

	static void start()
	{
		PhantomHuntersConfig.onWarMapChange(PhantomWarContacts::refresh);
	}

	private static synchronized void refresh()
	{
		if (PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP && (_listener == null))
		{
			final int generation = _generation;
			_listener = new ConsumerEventListener(Containers.Players(), EventType.ON_CREATURE_DAMAGE_RECEIVED, (OnCreatureDamageReceived event) -> onDamage(event, System.currentTimeMillis(), generation), PhantomWarContacts.class);
			Containers.Players().addListener(_listener);
		}
		else if (!PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP && (_listener != null))
		{
			Containers.Players().removeListener(_listener);
			_listener = null;
			synchronized (HITS)
			{
				_generation++;
				HITS.clear();
			}
		}
	}

	private static void onDamage(OnCreatureDamageReceived event, long now, int generation)
	{
		if (!(event.getTarget() instanceof Player target) || (target.getClanId() == 0) || (event.getDamage() <= 0) || event.isDamageOverTime())
		{
			return;
		}
		final Player attacker = event.getAttacker() instanceof Player player ? player : event.getAttacker() instanceof Summon summon ? summon.getOwner() : null;
		if ((attacker == null) || (attacker.getClanId() == 0) || (attacker.getClanId() == target.getClanId()) || (attacker.getInstanceId() != target.getInstanceId()) || CombatEventPolicy.sanctioned(attacker, target))
		{
			return;
		}
		final Pair pair = Pair.of(attacker.getObjectId(), target.getObjectId(), attacker.getClanId(), target.getClanId(), target.getInstanceId());
		synchronized (HITS)
		{
			// Очередь Mobius могла доставить событие прежней подписки уже после смены ключа.
			if ((generation != _generation) || !PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP || !pair.atWar())
			{
				return;
			}
			HITS.remove(pair);
			if (HITS.size() >= LIMIT)
			{
				HITS.remove(HITS.keySet().iterator().next());
			}
			HITS.put(pair, now);
		}
	}

	/** Война может начаться заново до следующего открытия доски. Порядок в Pair — по персонажам. */
	static void forgetWar(int a, int b)
	{
		synchronized (HITS)
		{
			HITS.keySet().removeIf(pair -> ((pair.firstClan == a) && (pair.secondClan == b)) || ((pair.firstClan == b) && (pair.secondClan == a)));
		}
	}

	private record Member(int id, String town, int x, int y, int z, int instance, int region)
	{
		boolean nearby(Member other)
		{
			final long dx = (long) x - other.x;
			final long dy = (long) y - other.y;
			return (Math.abs(z - other.z) <= HEIGHT) && (((dx * dx) + (dy * dy)) < (NEAR * NEAR));
		}
	}

	private final Map<Integer, List<Member>> _members = new HashMap<>();
	private final Set<Pair> _recent;

	PhantomWarContacts(long now)
	{
		synchronized (HITS)
		{
			// Игрок мог остановить войну в окне клана до очередного прохода охотников.
			HITS.entrySet().removeIf(hit -> ((now - hit.getValue()) >= (RECENT_SECONDS * 1000L)) || !hit.getKey().atWar());
			_recent = Set.copyOf(HITS.keySet());
		}
	}

	private List<Member> members(Clan clan)
	{
		return _members.computeIfAbsent(clan.getId(), id ->
		{
			final List<Member> result = new ArrayList<>();
			for (Player player : clan.getOnlineMembers(0))
			{
				if ((player.getClanId() == id) && player.isOnline() && !player.isAlikeDead() && !player.isTeleporting() && !CombatEventPolicy.sanctioned(player, null))
				{
					result.add(new Member(player.getObjectId(), MapRegionData.getInstance().getClosestTownName(player), player.getX(), player.getY(), player.getZ(), player.getInstanceId(), MapRegionData.getInstance().getMapRegionLocId(player)));
				}
			}
			return result;
		});
	}

	/** Один самый сильный признак на строку. Противник может быть на другой странице или скрыт фильтром. */
	String describe(Clan clan)
	{
		String area = "";
		String near = "";
		for (Clan enemy : ClanTable.getInstance().getClans())
		{
			if ((clan == enemy) || !PhantomCompat.atWar(clan, enemy))
			{
				continue;
			}
			final List<Member> enemies = members(enemy);
			if (enemies.isEmpty())
			{
				continue;
			}
			for (Member a : members(clan))
			{
				for (Member b : enemies)
				{
					if (a.instance != b.instance)
					{
						continue;
					}
					if (a.nearby(b))
					{
						if (!_recent.isEmpty() && _recent.contains(Pair.of(a.id, b.id, clan.getId(), enemy.getId(), a.instance)))
						{
							return label(tr("Идёт бой"), enemy, a);
						}
						if (near.isEmpty())
						{
							near = label(tr("Рядом"), enemy, a);
							if (_recent.isEmpty())
							{
								return near;
							}
						}
					}
					else if (area.isEmpty() && (a.region > 0) && (a.region == b.region))
					{
						area = label(tr("Один район"), enemy, a);
					}
				}
			}
		}
		return near.isEmpty() ? area : near;
	}

	private static String label(String status, Clan enemy, Member member)
	{
		return status + " · " + enemy.getName() + (member.region > 0 ? " · " + member.town : "");
	}
}
