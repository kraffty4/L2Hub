// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Кто кого бьёт на обычном каче (раздел 4.222). Не все за одним мобом и не каждый сам по себе: у моба есть цена — сколько бойцов на него надо.
 * Обычного берёт один, на чемпиона идут вместе. Сначала помогают тому, кому тяжело, и только потом берут нового, и то если пачка его потянет.
 * О мире класс ничего не знает: на входе бойцы и мобы, на выходе цели. Проверяется тестом.
 */
final class PhantomPartyTargets
{
	/**
	 * @param target кого бьёт сейчас, 0 — никого
	 * @param healthy хватает сил взять нового: здоровье и мана в порядке
	 * @param ax откуда считается поводок: место того, за кем он ходит
	 * @param leash дальше этого от своего командира за мобом не пойдёт; моба, который бьёт своих, поводок не касается
	 */
	record Fighter(int id, int x, int y, int target, boolean healthy, int ax, int ay, int leash)
	{
		Fighter(int id, int x, int y, int target, boolean healthy)
		{
			this(id, x, y, target, healthy, 0, 0, Integer.MAX_VALUE);
		}

		boolean reaches(Mob mob)
		{
			return (mob.closedTo() != id) && ((leash == Integer.MAX_VALUE) || (mob.victim() != 0) || (distance(ax, ay, mob.x(), mob.y()) <= leash));
		}
	}

	/**
	 * @param need сколько бойцов на него надо ({@link #need})
	 * @param hp сколько процентов здоровья осталось
	 * @param victim кого из пати он бьёт, 0 — никого
	 * @param friends сколько родни прибежит вместе с ним
	 * @param asleep усыплён: не трогать
	 * @param closedTo кому из бойцов преграждён путь к мобу, 0 — никому
	 */
	record Mob(int id, int x, int y, int need, int hp, int victim, int friends, boolean asleep, int closedTo)
	{
		Mob(int id, int x, int y, int need, int hp, int victim, int friends, boolean asleep)
		{
			this(id, x, y, need, hp, victim, friends, asleep, 0);
		}

		boolean engaged(Map<Integer, Integer> hitters)
		{
			return (victim != 0) || hitters.containsKey(id);
		}
	}

	/** Дальше этого от середины пачки нового не берут: иначе мобы сойдутся с разных сторон. */
	static final int REACH = 1300;
	/** Помогать бегут не дальше этого. */
	static final int HELP_REACH = 1500;
	/** Моба добьют и без меня. */
	static final int DYING = 30;

	private PhantomPartyTargets()
	{
	}

	/**
	 * Сколько бойцов нужно на моба.
	 * @param health во сколько раз здоровья больше обычного для его уровня
	 * @param above на сколько уровней он выше бойцов
	 * @param known сколько раз такие мобы уже оказывались не по зубам одному
	 */
	static int need(double health, int above, boolean champion, boolean raid, int known)
	{
		if (raid)
		{
			return Integer.MAX_VALUE;
		}
		int need = health <= 1.6 ? 1 : health <= 3.2 ? 2 : health <= 5.2 ? 3 : 4;
		if (above >= 3)
		{
			need++;
		}
		if (champion)
		{
			need += 2;
		}
		return Math.min(9, need + Math.min(2, known));
	}

	/**
	 * @param capacity сколько бойцов-мест пачка держит разом ({@code PhantomPartyPlan.pull} для тяжёлых, число бойцов для обычных)
	 * @param mayPull новых брать можно: никто не лежит, лекарь при мане
	 * @return цель каждого бойца; нет в ответе — пока никого
	 */
	static Map<Integer, Integer> assign(List<Fighter> fighters, List<Mob> mobs, int capacity, boolean mayPull)
	{
		return assign(fighters, mobs, capacity, mayPull, middle(fighters, true), middle(fighters, false), 0);
	}

	/**
	 * @param cx середина, от которой берут новых: «веди» — ведущая пешка, а не точка между ней и отставшими
	 * @param prize чемпион, на которого пачка собирается: свободные не берут других, пока не освободятся все, кто на него нужен; 0 — никого не ждут
	 */
	static Map<Integer, Integer> assign(List<Fighter> fighters, List<Mob> mobs, int capacity, boolean mayPull, int cx, int cy, int prize)
	{
		final Map<Integer, Mob> byId = new HashMap<>();
		mobs.forEach(mob -> byId.put(mob.id(), mob));
		final Map<Integer, Integer> result = new HashMap<>();
		final Map<Integer, Integer> hitters = new HashMap<>();

		// Начатое не бросают: иначе вся пачка каждую секунду меняла бы цель.
		final List<Fighter> free = new ArrayList<>();
		for (Fighter fighter : fighters)
		{
			final Mob own = byId.get(fighter.target());
			if ((own != null) && !own.asleep() && fighter.reaches(own))
			{
				take(result, hitters, fighter, own);
			}
			else
			{
				free.add(fighter);
			}
		}

		// Кого бьют самого, тот отбивается первым делом.
		for (Fighter fighter : List.copyOf(free))
		{
			final Mob attacker = nearest(fighter, mobs.stream().filter(mob -> !mob.asleep() && (mob.victim() == fighter.id()) && fighter.reaches(mob)).toList());
			if (attacker != null)
			{
				take(result, hitters, fighter, attacker);
				free.remove(fighter);
			}
		}

		// Лишние у моба, на которого хватает и меньшего числа, переходят туда, где не хватает: один чемпион дороже трёх недобитых.
		final List<Mob> hard = mobs.stream().filter(mob -> !mob.asleep() && mob.engaged(hitters) && lacks(mob, hitters) && (mob.hp() > DYING))
			.sorted(Comparator.comparingInt((Mob mob) -> mob.victim() == 0 ? 1 : 0).thenComparingInt(mob -> -mob.need())).toList();
		for (Mob mob : hard)
		{
			while (lacks(mob, hitters))
			{
				final Fighter helper = helper(mob, fighters, free, result, hitters, byId);
				if (helper == null)
				{
					break;
				}
				release(result, hitters, helper);
				free.remove(helper);
				take(result, hitters, helper, mob);
			}
		}

		// Новые: только если старые закрыты, и моб по силам тем, кто остался.
		if (mayPull)
		{
			int busy = mobs.stream().filter(mob -> !mob.asleep() && mob.engaged(hitters)).mapToInt(mob -> Math.min(mob.need(), 9)).sum();
			final boolean uncovered = mobs.stream().anyMatch(mob -> !mob.asleep() && mob.engaged(hitters) && lacks(mob, hitters) && (mob.hp() > DYING));
			final Mob champion = byId.get(prize);
			if ((champion != null) && !champion.engaged(hitters))
			{
				final List<Fighter> team = free.stream().filter(fighter -> fighter.healthy() && fighter.reaches(champion)).sorted(Comparator.comparingDouble(fighter -> distance(fighter.x(), fighter.y(), champion.x(), champion.y()))).limit(champion.need()).toList();
				if (!uncovered && (team.size() == champion.need()))
				{
					team.forEach(fighter -> take(result, hitters, fighter, champion));
				}
				return result;
			}
			final Set<Integer> refused = new HashSet<>();
			while (!uncovered && free.stream().anyMatch(Fighter::healthy))
			{
				final int ready = (int) free.stream().filter(Fighter::healthy).count();
				final int room = capacity - busy;
				final List<Mob> fit = mobs.stream().filter(mob -> !mob.asleep() && !mob.engaged(hitters) && !refused.contains(mob.id()) && (mob.need() <= ready) && (mob.need() <= room) && (distance(cx, cy, mob.x(), mob.y()) <= REACH)).toList();
				final Mob next = choose(free, fit, room, busy == 0);
				if (next == null)
				{
					break;
				}
				// На толстого идут сразу все, кто на него нужен, а не один вперёд. Кому-то поводок не даёт дойти — вдвоём на того, на кого нужны трое, не лезут.
				final List<Fighter> team = free.stream().filter(fighter -> fighter.healthy() && fighter.reaches(next)).sorted(Comparator.comparingDouble(fighter -> distance(fighter.x(), fighter.y(), next.x(), next.y()))).limit(next.need()).toList();
				if (team.size() < next.need())
				{
					refused.add(next.id());
					continue;
				}
				for (Fighter fighter : team)
				{
					take(result, hitters, fighter, next);
					free.remove(fighter);
				}
				busy += next.need() + next.friends();
			}
		}
		return result;
	}

	/**
	 * Тяжёлое место: все бьют одного, и начинает тот, кто удержит. Пока моб в него не вцепился, остальные ждут: ударит первым маг — первым и ляжет.
	 * @param opener кто открывает
	 * @param pawn открывает пешка: ей моба выбирают, а живой выбирает сам
	 * @return цель каждого; ведущий уже идёт, а остальных в ответе нет — они ждут
	 */
	static Map<Integer, Integer> together(List<Fighter> fighters, List<Mob> mobs, int opener, boolean pawn, boolean mayPull)
	{
		return together(fighters, mobs, opener, pawn, mayPull, middle(fighters, true), middle(fighters, false));
	}

	static Map<Integer, Integer> together(List<Fighter> fighters, List<Mob> mobs, int opener, boolean pawn, boolean mayPull, int cx, int cy)
	{
		final Map<Integer, Integer> result = new HashMap<>();
		final Fighter first = fighters.stream().filter(fighter -> fighter.id() == opener).findFirst().orElse(null);
		if (first == null)
		{
			return result;
		}
		// Уже дерёмся: добить начатого открывшим, потом того, кому осталось меньше всех.
		final List<Mob> fought = mobs.stream().filter(mob -> !mob.asleep() && ((mob.victim() != 0) || ((mob.hp() < 100) && fighters.stream().anyMatch(fighter -> fighter.target() == mob.id())))).toList();
		final Mob focus = fought.stream().filter(mob -> mob.id() == first.target()).findFirst().orElseGet(() -> fought.stream().min(Comparator.comparingInt(Mob::hp).thenComparingInt(Mob::id)).orElse(null));
		if (focus != null)
		{
			fighters.stream().filter(fighter -> fighter.reaches(focus)).forEach(fighter -> result.put(fighter.id(), focus.id()));
			return result;
		}
		final Mob started = mobs.stream().filter(mob -> !mob.asleep() && (mob.id() == first.target()) && first.reaches(mob)).findFirst().orElse(null);
		if (started != null)
		{
			result.put(first.id(), started.id());
		}
		else if (pawn && mayPull && first.healthy())
		{
			final int healthy = (int) fighters.stream().filter(Fighter::healthy).count();
			// Крайний, у кого меньше родни: прибежит один, а не вся комната.
			mobs.stream().filter(mob -> !mob.asleep() && first.reaches(mob) && (mob.need() <= healthy) && (distance(cx, cy, mob.x(), mob.y()) <= REACH)).min(Comparator.comparingInt(Mob::friends).thenComparingDouble(mob -> distance(first.x(), first.y(), mob.x(), mob.y())))
				.ifPresent(mob -> result.put(first.id(), mob.id()));
		}
		return result;
	}

	/**
	 * Нового выбирает первый, кому есть до кого дойти. У половины мобов рядом родня: сперва берут тех, кто с роднёй помещается, а пока ни с кем не дерутся — и того, у кого её меньше. Стоять среди мобов хуже.
	 */
	private static Mob choose(List<Fighter> free, List<Mob> fit, int room, boolean idle)
	{
		for (boolean alone : new boolean[]
		{
			true,
			false
		})
		{
			for (Fighter fighter : free)
			{
				final Mob next = !fighter.healthy() || !(alone || idle) ? null : fit.stream().filter(mob -> fighter.reaches(mob) && (!alone || ((mob.need() + mob.friends()) <= room)))
					.min(Comparator.comparingInt((Mob mob) -> alone ? 0 : mob.friends()).thenComparingDouble(mob -> distance(fighter.x(), fighter.y(), mob.x(), mob.y()))).orElse(null);
				if (next != null)
				{
					return next;
				}
			}
		}
		return null;
	}

	/** Ближайший, кто может помочь: сперва свободный, потом лишний у другого моба. */
	private static Fighter helper(Mob mob, List<Fighter> fighters, List<Fighter> free, Map<Integer, Integer> result, Map<Integer, Integer> hitters, Map<Integer, Mob> byId)
	{
		Fighter best = null;
		double bestCost = Double.MAX_VALUE;
		for (Fighter fighter : fighters)
		{
			final Integer target = result.get(fighter.id());
			if ((target != null) && (target == mob.id()))
			{
				continue;
			}
			final Mob own = target == null ? null : byId.get(target);
			final boolean spare = (own != null) && (own.victim() != fighter.id()) && (hitters.getOrDefault(own.id(), 0) > own.need());
			if ((!free.contains(fighter) && !spare) || !fighter.reaches(mob))
			{
				continue;
			}
			final double distance = distance(fighter.x(), fighter.y(), mob.x(), mob.y());
			final double cost = distance + (spare ? HELP_REACH : 0);
			if ((distance <= HELP_REACH) && (cost < bestCost))
			{
				best = fighter;
				bestCost = cost;
			}
		}
		return best;
	}

	private static boolean lacks(Mob mob, Map<Integer, Integer> hitters)
	{
		return hitters.getOrDefault(mob.id(), 0) < mob.need();
	}

	private static void take(Map<Integer, Integer> result, Map<Integer, Integer> hitters, Fighter fighter, Mob mob)
	{
		result.put(fighter.id(), mob.id());
		hitters.merge(mob.id(), 1, Integer::sum);
	}

	private static void release(Map<Integer, Integer> result, Map<Integer, Integer> hitters, Fighter fighter)
	{
		final Integer old = result.remove(fighter.id());
		if (old != null)
		{
			hitters.merge(old, -1, Integer::sum);
		}
	}

	private static Mob nearest(Fighter fighter, List<Mob> mobs)
	{
		return mobs.stream().min(Comparator.comparingDouble(mob -> distance(fighter.x(), fighter.y(), mob.x(), mob.y()))).orElse(null);
	}

	static int middle(List<Fighter> fighters, boolean x)
	{
		return (int) fighters.stream().mapToInt(x ? Fighter::x : Fighter::y).average().orElse(0);
	}

	private static double distance(int x1, int y1, int x2, int y2)
	{
		return Math.hypot(x1 - x2, y1 - y2);
	}
}
