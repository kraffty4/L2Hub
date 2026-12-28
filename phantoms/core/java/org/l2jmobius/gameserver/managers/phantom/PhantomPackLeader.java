// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Патилидеры (ключ {@code HunterPackLeaders}, раздел 4.233; слово автора 2026-12-24): нрав примерно у каждой пятнадцатой пешки. Раз в 20–40 минут собирает из пешек пачку по ролям, сперва своих,
 * и ведёт туда, где одному делать нечего, а пачке по силам. Живых не ждёт; крикнуть, куда идут, может {@link PhantomPackCall}.
 */
final class PhantomPackLeader
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPackLeader.class.getName());

	/** Один на столько пешек. */
	private static final int ONE_OF = 15;
	private static final int SALT_BORN = 8401;
	private static final int SALT_SIZE = 8402;
	private static final int MIN_LEVEL = 20;
	private static final int LEVEL_GAP = 5;
	/** Меньше троих — это не пачка, такие пати собираются и без патилидера. */
	static final int SMALLEST = 3;
	private static final int GAP_MIN = 1200000;
	private static final int GAP_MAX = 2400000;
	/** Столько ждут, пока все подтянутся. */
	private static final long ASSEMBLE = 60000;
	private static final int TOGETHER = 1500;
	/** Не больше одной пачки на столько пешек в игре: одиночек в мире остаётся большинство. */
	private static final int PACK_PER = 24;

	/** @param warmth 0 — друг, 1 — соклан, 2 — остальные */
	record Candidate(int id, Kind kind, int warmth, double distance)
	{
	}

	private static final class March
	{
		final long since;
		boolean placed;
		long moveAt;

		March(long since)
		{
			this.since = since;
		}
	}

	private static final Map<Integer, Long> NEXT = new ConcurrentHashMap<>();
	private static final Map<Integer, March> MARCHES = new ConcurrentHashMap<>();

	private PhantomPackLeader()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PACK_LEADERS && PhantomHuntersConfig.HUNTER_PARTIES;
	}

	static boolean born(String name)
	{
		return PhantomDayCycle.mix(name, 0, SALT_BORN, ONE_OF) == 0;
	}

	// ---------- Состав ----------

	/**
	 * Кого позвать: сперва лекарь, потом тот, кто держит, потом баффер и бард, остальное — бойцы, по возможности разные. На место берут своего раньше чужого, а ближнего раньше дальнего.
	 * @param size сколько людей вместе с ведущим
	 * @return кого звать, по порядку; пусто — не собрать
	 */
	static List<Integer> compose(Kind leader, List<Candidate> candidates, int size, boolean freeBuffs)
	{
		final List<Candidate> free = new ArrayList<>(candidates);
		free.sort(Comparator.comparingInt(Candidate::warmth).thenComparingDouble(Candidate::distance).thenComparingInt(Candidate::id));
		final List<Integer> result = new ArrayList<>();
		final Map<Kind, Integer> taken = new HashMap<>();
		taken.merge(leader, 1, Integer::sum);

		if (!heals(leader))
		{
			// Нет лекаря — подменит профет или шаман ({@link PhantomStandIn}).
			if (!take(free, result, taken, size, Kind.HEALER, Kind.ELDER))
			{
				take(free, result, taken, size, Kind.BUFFER, Kind.SHAMAN);
			}
		}
		if (leader != Kind.TANK)
		{
			take(free, result, taken, size, Kind.TANK);
		}
		if (!freeBuffs && !taken.containsKey(Kind.BUFFER) && !taken.containsKey(Kind.SHAMAN))
		{
			take(free, result, taken, size, Kind.SHAMAN, Kind.BUFFER);
		}
		// Одному бойцу бард ни к чему: место под него — с пятого человека.
		if ((size >= 5) && (leader != Kind.BARD))
		{
			take(free, result, taken, size, Kind.BARD);
		}
		for (int same = 1; (same <= 2) && ((result.size() + 1) < size); same++)
		{
			for (Candidate candidate : List.copyOf(free))
			{
				if (((result.size() + 1) < size) && fights(candidate.kind()) && (taken.getOrDefault(candidate.kind(), 0) < same))
				{
					result.add(candidate.id());
					taken.merge(candidate.kind(), 1, Integer::sum);
					free.remove(candidate);
				}
			}
		}
		final int fighters = taken.entrySet().stream().filter(entry -> fights(entry.getKey())).mapToInt(Map.Entry::getValue).sum();
		return ((result.size() + 1) < SMALLEST) || (fighters == 0) ? List.of() : result;
	}

	private static boolean take(List<Candidate> free, List<Integer> result, Map<Kind, Integer> taken, int size, Kind... kinds)
	{
		if ((result.size() + 1) >= size)
		{
			return false;
		}
		for (Kind kind : kinds)
		{
			for (Candidate candidate : free)
			{
				if (candidate.kind() == kind)
				{
					result.add(candidate.id());
					taken.merge(kind, 1, Integer::sum);
					free.remove(candidate);
					return true;
				}
			}
		}
		return false;
	}

	private static boolean heals(Kind kind)
	{
		return (kind == Kind.HEALER) || (kind == Kind.ELDER);
	}

	private static boolean fights(Kind kind)
	{
		return switch (kind)
		{
			case HEALER, ELDER, BUFFER, SHAMAN, BARD -> false;
			default -> true;
		};
	}

	// ---------- Сбор ----------

	/**
	 * Из {@link PhantomHunterParty#tick}: пора ли собирать.
	 * @return собрал
	 */
	static boolean gather(Player leader, long now)
	{
		if (!enabled() || (leader.getLevel() < MIN_LEVEL) || !born(leader.getName()) || leader.isInParty())
		{
			return false;
		}
		// Первый раз — не сразу: после входа мира все патилидеры собирали бы пачки в одну минуту.
		final long next = NEXT.computeIfAbsent(leader.getObjectId(), id -> now + Rnd.get(GAP_MAX));
		if (now < next)
		{
			return false;
		}
		NEXT.put(leader.getObjectId(), now + Rnd.get(GAP_MIN, GAP_MAX));
		return (PhantomHunterParty.getInstance().packs() < Math.max(1, PhantomHunterManager.getInstance().inWorld().size() / PACK_PER)) && assemble(leader, now);
	}

	/** Самопроверка PACKS: сразу и кого угодно, а не только прирождённого патилидера. */
	static boolean gatherForTest(Player leader, long now)
	{
		return assemble(leader, now);
	}

	private static boolean assemble(Player leader, long now)
	{
		final Kind kind = PhantomPartyRoster.kindOf(leader);
		final PhantomHunterParty parties = PhantomHunterParty.getInstance();
		if (!fights(kind))
		{
			return false;
		}

		// Самому не доехать до места для пачки — собирать незачем; кому не доехать, того не зовёт (раздел 4.244).
		final long fare = PhantomHunterManager.getInstance().packFare(leader);
		if (!pays(leader, fare))
		{
			return false;
		}
		final List<Candidate> candidates = new ArrayList<>();
		for (Player other : World.getPlayers())
		{
			if ((other != leader) && (PhantomRelations.isHunter(other) || PhantomGuests.is(other)) && (Math.abs(other.getLevel() - leader.getLevel()) <= LEVEL_GAP) && PhantomHunterManager.getInstance().freeForRaid(other, now) && PhantomHunterManager.getInstance().isHunting(other) && pays(other, fare) && parties.wouldJoin(leader, other, now))
			{
				candidates.add(new Candidate(other.getObjectId(), PhantomPartyRoster.kindOf(other), parties.warmth(leader, other), leader.calculateDistance2D(other)));
			}
		}
		final int size = 4 + PhantomDayCycle.mix(leader.getName(), 0, SALT_SIZE, 3);
		final List<Integer> crew = compose(kind, candidates, size, PhantomSupport.townBuffer());
		if (crew.isEmpty() || !parties.pack(leader, crew, now))
		{
			return false;
		}
		MARCHES.put(leader.getObjectId(), new March(now));
		LOGGER.info(PhantomPackLeader.class.getSimpleName() + ": " + leader.getName() + " (" + leader.getLevel() + " " + kind + ") gathers a pack of " + leader.getParty().getMemberCount() + " from " + candidates.size() + ": " + crew(leader) + ".");
		return true;
	}

	private static boolean pays(Player player, long fare)
	{
		return (fare <= 0) || PhantomHunterManager.teleportFree(player) || (player.getAdena() >= fare);
	}

	private static String crew(Player leader)
	{
		final List<String> names = new ArrayList<>();
		for (Player member : leader.getParty().getMembers())
		{
			names.add(member.getName() + ' ' + PhantomPartyRoster.kindOf(member));
		}
		return String.join(", ", names);
	}

	/** Пачки больше нет: старый поход не должен увести следующую пати. */
	static void forget(Player leader)
	{
		MARCHES.remove(leader.getObjectId());
		PhantomPackCall.close(leader);
		PhantomPackTown.forget(leader);
	}

	/** Пачка в городе (раздел 4.242): срок на нынешнем месте стоит. */
	static void pause(Player leader, long passed)
	{
		final March march = MARCHES.get(leader.getObjectId());
		if ((march != null) && march.placed)
		{
			march.moveAt += passed;
		}
	}

	/**
	 * Из тика ведущего охотника.
	 * @return пора вести пачку на новое место: собрались или засиделись на старом
	 */
	static boolean marches(Player leader, long now)
	{
		final March march = MARCHES.get(leader.getObjectId());
		if (march == null)
		{
			return false;
		}
		if (!leader.isInParty() || !PhantomHunterParty.getInstance().isLeader(leader))
		{
			MARCHES.remove(leader.getObjectId());
			return false;
		}
		// Боевой флаг между мобами не гаснет: что пати никто не бьёт, проверил вызвавший.
		if (PhantomPartyMind.holds(leader, now))
		{
			return false;
		}
		if (!march.placed)
		{
			final boolean here = leader.getParty().getMembers().stream().allMatch(member -> member.calculateDistance2D(leader) <= TOGETHER);
			if (!here && ((now - march.since) < ASSEMBLE))
			{
				return false;
			}
		}
		else if (now < march.moveAt)
		{
			return false;
		}
		march.placed = true;
		march.moveAt = now + Rnd.get(GAP_MIN, GAP_MAX);
		return true;
	}
}
