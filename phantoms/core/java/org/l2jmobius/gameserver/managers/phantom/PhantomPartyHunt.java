// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Duty;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Field;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Mate;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Monsters;

/**
 * Обычный кач пачкой (ключ {@code PhantomPartyTargets}, раздел 4.230): раз в секунду смотрит на бойцов и мобов вокруг того, кто командует, и раздаёт цели одним решением на всех ({@link PhantomPartyTargets}).
 * До этого каждый выбирал себе моба сам: на чемпиона никто не собирался, а помочь товарищу было некому.
 */
final class PhantomPartyHunt
{
	private static final long STEP = 1000;
	/** Мобы дальше этого от ведущего пачке не видны; под ногами бегущего — только близкие. */
	private static final int SIGHT = 1500;
	private static final int RUN_SIGHT = 450;
	/** «Веди»: впереди пешка, она смотрит дальше, но от хозяина не убегает. */
	private static final int LEAD_SIGHT = 2500;
	private static final int LEAD_APART = 3000;
	/** Обычный моб здесь стоит стольких бойцов — место тяжёлое, врассыпную не играют. */
	private static final int HARD_NEED = 3;
	/** Тяжёлое место остаётся тяжёлым ещё столько: иначе от каждого слабого моба пачка меняла бы стиль. */
	private static final long HARD_HOLD = 15000;
	/** Сильнее пачки больше чем на столько не трогают. */
	private static final int LEVEL_UP = 6;
	private static final int HEALTHY_HP = 45;
	private static final int HEALTHY_MP = 15;
	/** Моб дольше этого под одним бойцом и всё ещё здоров — одному не по зубам. */
	private static final long TOO_LONG = 25000;
	private static final int STILL_HEALTHY = 60;
	/** Столько идёт к мобу, а тот цел и никого не бьёт — не дойти: уступ, вода, другой ярус. На минуту о нём забывают. */
	private static final long NO_WAY = 20000;
	private static final long FORGET = 60000;
	/** Столько ждут, пока все добьют своих и пойдут на чемпиона; не собрались — на минуту о нём забывают. */
	private static final long GATHER = 20000;
	/** Столько видов мобов помнит пачка: больше за один кач не встретить. */
	private static final int REMEMBERED = 64;

	private static final class Hunt
	{
		private long nextAt;
		private Map<Integer, Integer> targets = Map.of();
		private long hardUntil;
		/** Чемпион, на которого собираются, и до какого времени. */
		private int prize;
		private long prizeUntil;
		/** Все бьют одного ({@link PhantomPartyTargets#together}). */
		private boolean together;
		/** Когда взялись за моба: objectId → время. */
		private final Map<Integer, Long> since = new HashMap<>();
		/** Мобы, до которых не дойти: objectId → до какого времени не трогать. */
		private final Map<Integer, Long> skipped = new HashMap<>();
		/** Ведущий отказался сам. Остальные могут продолжить бой или заступиться за лекаря. */
		private final Map<Integer, Long> closed = new HashMap<>();
		/** Сколько раз такие мобы (npcId) оказывались не по зубам одному. */
		private final Map<Integer, Integer> tough = new HashMap<>();
	}

	private static final Map<Party, Map<Integer, Hunt>> HUNTS = Collections.synchronizedMap(new WeakHashMap<>());

	private PhantomPartyHunt()
	{
	}

	static boolean enabled()
	{
		return PhantomPartyConfig.PHANTOM_PARTY_TARGETS;
	}

	/**
	 * @param owner кто командует: вокруг него и качаются
	 * @return моб этого бойца или {@code null}: пока никого
	 */
	static Monster target(Player fighter, Player owner, long now)
	{
		final Hunt hunt = hunt(owner, now);
		final Integer id;
		if (hunt == null)
		{
			return null;
		}
		synchronized (hunt)
		{
			id = hunt.targets.get(fighter.getObjectId());
		}
		return (id != null) && (World.findObject(id) instanceof Monster monster) && !monster.isAlikeDead() ? monster : null;
	}

	/** @return место тяжёлое, моба уже открывает другой: стоять и ждать, пока тот не вцепится */
	static boolean waits(Player fighter, Player owner, long now)
	{
		final Hunt hunt = hunt(owner, now);
		if (hunt == null)
		{
			return false;
		}
		synchronized (hunt)
		{
			return hunt.together && !hunt.targets.isEmpty() && !hunt.targets.containsKey(fighter.getObjectId());
		}
	}

	private static Hunt hunt(Player owner, long now)
	{
		final Party party = owner.getParty();
		if (!enabled() || (party == null))
		{
			return null;
		}
		final Hunt hunt = HUNTS.computeIfAbsent(party, key -> new ConcurrentHashMap<>()).computeIfAbsent(owner.getObjectId(), key -> new Hunt());
		synchronized (hunt)
		{
			if (now >= hunt.nextAt)
			{
				hunt.nextAt = now + STEP;
				hunt.targets = share(hunt, party, owner, now);
			}
		}
		return hunt;
	}

	private static Map<Integer, Integer> share(Hunt hunt, Party party, Player owner, long now)
	{
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		final List<PhantomPartyTargets.Fighter> fighters = new ArrayList<>();
		final List<Integer> pawns = new ArrayList<>();
		// «Веди»: пачка крутится вокруг ведущей пешки, а не вокруг хозяина, который идёт следом.
		Player center = owner;
		int level = 0;
		for (Player member : party.getMembers())
		{
			if (member.isDead() || (member.getInstanceId() != owner.getInstanceId()))
			{
				continue;
			}
			final int target = member.getTarget() instanceof Monster monster ? monster.getObjectId() : 0;
			if (companions.hunts(member, owner))
			{
				pawns.add(member.getObjectId());
				if (companions.leads(member))
				{
					center = member;
				}
				// Ведущий и «веди» ходят, где хотят, остальных держит поводок: иначе боец бегал бы к далёкому мобу и обратно.
				final int leash = (member == owner) || companions.leads(member) ? Integer.MAX_VALUE : owner.isMoving() ? PhantomCompanionManager.HUNT_RUN_LEASH : PhantomCompanionManager.HUNT_LEASH;
				fighters.add(new PhantomPartyTargets.Fighter(member.getObjectId(), member.getX(), member.getY(), hunt.targets.getOrDefault(member.getObjectId(), 0), healthy(member), owner.getX(), owner.getY(), leash));
				level = Math.max(level, member.getLevel());
			}
			else if ((target != 0) && member.isInCombat())
			{
				// Живой и те, кто ходит за ним, цель выбирают сами; в счёт у моба идут.
				fighters.add(new PhantomPartyTargets.Fighter(member.getObjectId(), member.getX(), member.getY(), target, false));
				level = Math.max(level, member.getLevel());
			}
		}
		if (fighters.isEmpty())
		{
			return Map.of();
		}

		final List<Monster> near = new ArrayList<>();
		final boolean led = center != owner;
		for (Monster monster : World.getVisibleObjectsInRange(center, Monster.class, led ? LEAD_SIGHT : SIGHT))
		{
			if (PhantomCompanionManager.freeFor(center, monster, level + LEVEL_UP) && (!led || (monster.calculateDistance2D(owner) <= LEAD_APART)))
			{
				near.add(monster);
			}
		}
		final Map<Integer, Integer> hitters = new HashMap<>();
		fighters.forEach(fighter -> hitters.merge(fighter.target(), 1, Integer::sum));
		final List<PhantomPartyTargets.Mob> mobs = new ArrayList<>();
		final List<Integer> usual = new ArrayList<>();
		final List<PhantomPartyTargets.Mob> champions = new ArrayList<>();
		for (Monster monster : near)
		{
			final WorldObject beaten = PhantomHunterOutfit.victimOf(monster);
			final Player victim = beaten == null ? null : beaten.asPlayer();
			// Отошедший моб помнит, кого бил: пока он не дерётся, он не наш.
			final boolean ours = (victim != null) && party.containsPlayer(victim) && PhantomCompanionManager.fighting(monster);
			final int hp = (int) ((monster.getCurrentHp() * 100) / Math.max(1, monster.getMaxHp()));
			final boolean engaged = ours || hitters.containsKey(monster.getObjectId());
			if (!engaged && !led && owner.isMoving() && (monster.calculateDistance2D(owner) > RUN_SIGHT))
			{
				continue;
			}
			// Если кроме ведущего идти некому, такой моб не должен мешать ему брать других.
			final boolean walled = hunt.closed.containsKey(monster.getObjectId()) && pawns.contains(owner.getObjectId()) && !PhantomHunterManager.open(owner, monster);
			if ((walled && (pawns.size() == 1)) || unreachable(hunt, monster, hitters.getOrDefault(monster.getObjectId(), 0), hp, ours, now))
			{
				continue;
			}
			learn(hunt, monster, hitters.getOrDefault(monster.getObjectId(), 0), hp, now);
			final double health = PhantomSpotWeights.health(monster);
			final int above = monster.getLevel() - level;
			usual.add(PhantomPartyTargets.need(health, above, false, false, 0));
			final int need = PhantomPartyTargets.need(health, above, monster.isChampion(), monster.isRaid(), hunt.tough.getOrDefault(monster.getId(), 0));
			final PhantomPartyTargets.Mob mob = new PhantomPartyTargets.Mob(monster.getObjectId(), monster.getX(), monster.getY(), need, hp, ours ? victim.getObjectId() : 0, engaged ? 0 : relatives(monster, near), PhantomCompat.asleep(monster), walled ? owner.getObjectId() : 0);
			mobs.add(mob);
			if (monster.isChampion() && !engaged && !mob.asleep())
			{
				champions.add(mob);
			}
		}
		hunt.skipped.values().removeIf(until -> now >= until);
		hunt.closed.values().removeIf(until -> now >= until);
		hunt.since.keySet().removeIf(id -> near.stream().noneMatch(monster -> monster.getObjectId() == id));
		final boolean mayPull = !PhantomPartyMind.holds(owner, now);
		final int cx = led ? center.getX() : PhantomPartyTargets.middle(fighters, true);
		final int cy = led ? center.getY() : PhantomPartyTargets.middle(fighters, false);
		if (hard(usual))
		{
			hunt.hardUntil = now + HARD_HOLD;
		}
		// Тяжёлое место: стиль и кто открывает — по составу (раздел 4.221). Живой, который стоит без дела, не открывает.
		hunt.together = false;
		if ((now < hunt.hardUntil) && (fighters.size() > 1))
		{
			final List<Mate> mates = PhantomPartyRoster.near(owner, now).stream().filter(mate -> fighters.stream().anyMatch(fighter -> fighter.id() == mate.id()) || (!mate.human() && !PhantomPartyPlan.fights(mate))).toList();
			final Mate opens = PhantomPartyPlan.plan(mates, new Field(null, Monsters.HARD, true, false, level)).who(Duty.OPENS);
			if ((opens != null) && fighters.stream().anyMatch(fighter -> fighter.id() == opens.id()))
			{
				hunt.together = true;
				return PhantomPartyTargets.together(fighters, mobs, opens.id(), pawns.contains(opens.id()), mayPull, cx, cy);
			}
		}
		return PhantomPartyTargets.assign(fighters, mobs, fighters.size(), mayPull, cx, cy, mayPull ? prize(hunt, fighters, champions, cx, cy, now) : 0);
	}

	/** @return на такого идут вместе */
	static boolean tough(Monster monster, Player owner)
	{
		return PhantomPartyTargets.need(PhantomSpotWeights.health(monster), monster.getLevel() - owner.getLevel(), monster.isChampion(), monster.isRaid(), 0) >= HARD_NEED;
	}

	/** Чемпион по силам всей пачке: добивают своих и идут на него вместе. Бойцы освобождаются по одному, и без этого на него никогда не хватало бы людей. */
	private static int prize(Hunt hunt, List<PhantomPartyTargets.Fighter> fighters, List<PhantomPartyTargets.Mob> champions, int cx, int cy, long now)
	{
		for (PhantomPartyTargets.Mob mob : champions)
		{
			if ((mob.friends() > 1) || (Math.hypot(mob.x() - cx, mob.y() - cy) > PhantomPartyTargets.REACH) || (fighters.stream().filter(fighter -> fighter.healthy() && fighter.reaches(mob)).count() < mob.need()))
			{
				continue;
			}
			if (hunt.prize != mob.id())
			{
				hunt.prize = mob.id();
				hunt.prizeUntil = now + GATHER;
			}
			if (now < hunt.prizeUntil)
			{
				return mob.id();
			}
			if (now < (hunt.prizeUntil + FORGET))
			{
				return 0;
			}
			hunt.prize = 0;
		}
		return 0;
	}

	/** Больше половины здешних мобов одному не по зубам. */
	private static boolean hard(List<Integer> usual)
	{
		return !usual.isEmpty() && ((usual.stream().filter(need -> need >= HARD_NEED).count() * 2) > usual.size());
	}

	private static boolean healthy(Player member)
	{
		return ((member.getCurrentHp() * 100) >= (member.getMaxHp() * HEALTHY_HP)) && (!PhantomHunterOutfit.isCaster(member) || ((member.getCurrentMp() * 100) >= (member.getMaxMp() * HEALTHY_MP)));
	}

	/** Идут к нему давно, а он цел и спокоен: к такому не подойти. */
	private static boolean unreachable(Hunt hunt, Monster monster, int hitters, int hp, boolean ours, long now)
	{
		final int id = monster.getObjectId();
		if (ours)
		{
			hunt.skipped.remove(id);
			return false;
		}
		if ((hitters > 0) && (hp >= 100) && ((now - hunt.since.getOrDefault(id, now)) >= NO_WAY))
		{
			hunt.skipped.put(id, now + FORGET);
			hunt.since.remove(id);
		}
		return hunt.skipped.containsKey(id);
	}

	/** Ведущий проверил: прямо к этому мобу не пройти, а в обход он не ходит. До {@value #FORGET} мс проверяем прямую только для него. */
	static void skip(Player owner, Monster monster, long now)
	{
		final Hunt hunt = hunt(owner, now);
		if (hunt != null)
		{
			synchronized (hunt)
			{
				hunt.closed.put(monster.getObjectId(), now + FORGET);
				hunt.since.remove(monster.getObjectId());
				// Решение пересмотреть сразу: до следующего шага он держал бы того же.
				hunt.nextAt = 0;
			}
		}
	}

	/** Один возится слишком долго: в другой раз на такого сразу позовут второго. */
	private static void learn(Hunt hunt, Monster monster, int hitters, int hp, long now)
	{
		if (hitters == 0)
		{
			hunt.since.remove(monster.getObjectId());
			return;
		}
		final long since = hunt.since.computeIfAbsent(monster.getObjectId(), id -> now);
		if ((hitters == 1) && (hp > STILL_HEALTHY) && ((now - since) >= TOO_LONG) && ((hunt.tough.size() < REMEMBERED) || hunt.tough.containsKey(monster.getId())))
		{
			hunt.tough.merge(monster.getId(), 1, (old, one) -> Math.min(2, old + one));
			hunt.since.put(monster.getObjectId(), now);
		}
	}

	/** Сколько родни прибежит вместе с ним. */
	static int relatives(Monster monster, List<Monster> near)
	{
		final int range = monster.getTemplate().getClanHelpRange();
		return range <= 0 ? 0 : (int) near.stream().filter(other -> (other != monster) && (other.calculateDistance2D(monster) <= range) && other.isInMyClan(monster)).count();
	}
}
