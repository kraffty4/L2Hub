// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Field;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Mate;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Monsters;

/**
 * По силам ли место этой пачке (раздел 4.223). Спрашивают только о местах, закрытых одиночке: стая у входа или гибнут на прилёте ({@link PhantomPacks}).
 * Поэтому пачке открыто всё, что открыто одному, и сверх того то, что она потянет. Ещё один человек ничего не закрывает: каждый только прибавляет.
 * О мире класс ничего не знает, проверяется перебором составов.
 */
final class PhantomPackPower
{
	/**
	 * @param weight во сколько раз моб с роднёй тяжелее обычного ({@link PhantomSpotWeights})
	 * @param health во сколько раз у моба больше здоровья
	 * @param entrance сколько злых мобов достают до входа
	 * @param closed одиночки гибнут здесь в первую минуту, сколько бы мобов ни стояло у входа
	 * @param level уровень мобов
	 * @param undead доля нежити: по ней бьют и бишоп со старейшиной
	 */
	record Place(double weight, double health, double entrance, boolean closed, int level, double undead)
	{
	}

	/**
	 * @param power какой вес по плечу
	 * @param hands сколько рук свободно под мобов
	 * @param load сколько рук займут те, кто встретит у входа, кроме повисших на танке
	 */
	record Verdict(boolean fits, double power, int hands, int load)
	{
	}

	/** Ниже мобов на столько — урона почти нет, на {@link #USELESS} — нет вовсе. */
	private static final int WEAK = 5;
	private static final int USELESS = 10;
	/** С этого веса нужен тот, кто держит или лечит. */
	static final double HEAVY = 3;
	/** Тяжелее — только полной пачке. */
	private static final double FULL_ONLY = 8;
	/** Столько бойцов справятся и без того, кто держит, если мобы не толще {@link #MANY_ENOUGH}. */
	private static final int MANY = 5;
	private static final double MANY_ENOUGH = 6;
	/** На месте, где гибнут, у входа ждут хотя бы стольких, даже если их не видно. */
	private static final int UNSEEN = 3;
	private static final double[] CAPS = {0, 1.5, 3, 6, FULL_ONLY};

	private PhantomPackPower()
	{
	}

	/** @param pack кто рядом и жив; @param freeBuffs бафы в мире бесплатные; @param standIns лекаря подменяют профет, шаман и маг ({@link PhantomStandIn}) */
	static Verdict judge(List<Mate> pack, Place place, boolean freeBuffs, boolean standIns)
	{
		final Field field = new Field(null, Monsters.EVEN, true, false, place.level());
		int here = 0;
		int hitters = 0;
		double people = 0;
		double damage = 0;
		double hold = 0;
		double heal = 0;
		double secondHeal = 0;
		boolean buffer = false;
		for (Mate mate : pack)
		{
			final int gap = mate.level() - place.level();
			if (gap < -USELESS)
			{
				continue;
			}
			final double worth = worth(gap, place.weight());
			here++;
			people += worth;
			final double hits = damage(mate, place.undead());
			damage += worth * hits;
			if ((hits >= 0.3) && (gap >= -WEAK))
			{
				hitters++;
			}
			hold = Math.max(hold, hold(mate, field));
			final double heals = heal(mate, standIns);
			secondHeal = Math.max(secondHeal, Math.min(heal, heals));
			heal = Math.max(heal, heals);
			buffer |= (mate.kind() == Kind.BUFFER) || (mate.kind() == Kind.SHAMAN) || (mate.kind() == Kind.BARD);
		}
		final double care = Math.min(1, heal + (secondHeal / 2));
		final boolean full = (here >= 5) && (hold == 1) && (care == 1) && buffer;

		double power = base(people) + (here < 2 ? 0 : here == 2 ? ((hold == 1) || (care >= 0.5) ? 1 : 0) : hold + ((here == 3 ? 2 : 3) * care));
		power *= freeBuffs ? 1.1 : buffer ? 1 : 0.9;
		// Лечить и держать можно сколько угодно, но кто-то должен и убивать.
		power = Math.min(power, 1 + (3 * damage));
		if (!full)
		{
			power = Math.min(power, CAPS[Math.min(here, CAPS.length - 1)]);
		}

		final boolean cared = care >= 0.5;
		final int hands = hitters + (cared ? 1 : 0);
		// Танк с лекарем за спиной стоит под несколькими сразу, пока остальные бьют по одному: этих мобов разбирать не надо.
		final int held = hold < 1 ? 0 : !cared ? 1 : here >= 5 ? 3 : 2;
		final int entrance = (int) Math.round(place.closed() ? Math.max(UNSEEN, place.entrance()) : place.entrance());
		final int load = Math.max(0, entrance - held) * PhantomPartyTargets.need(place.health(), 0, false, false, 0);
		// Чем толще мобы, тем больше нужно тех, кто бьёт: иначе одного ковыряли бы, пока не набегут остальные.
		final boolean safe = (place.weight() < HEAVY) || ((damage >= Math.max(1.5, place.weight() / 3)) && ((hold == 1) || cared || ((damage >= MANY) && (place.weight() <= MANY_ENOUGH))) && ((place.weight() <= FULL_ONLY) || full));
		return new Verdict((here >= 2) && safe && (place.weight() <= power) && (load <= hands), power, hands, load);
	}

	/** Чего стоит человек против этих мобов. На тяжёлых запас уровней спасает меньше. */
	private static double worth(int gap, double weight)
	{
		return gap < -WEAK ? 0.35 : Math.max(0.7, Math.min(weight >= HEAVY ? 1.2 : 1.4, 1 + (0.1 * gap)));
	}

	/** Между целыми — по прямой: двое не вдвое сильнее одного, дальше каждый прибавляет себя. */
	private static double base(double people)
	{
		return people <= 1 ? 1.5 * people : people <= 2 ? 1.5 + (0.7 * (people - 1)) : people <= 3 ? 2.2 + (0.8 * (people - 2)) : people;
	}

	private static double damage(Mate mate, double undead)
	{
		// Удары по нежити есть у лекарей с двадцатого, но сперва они лечат: в счёт идёт половина.
		final double smites = ((mate.kind() == Kind.HEALER) || (mate.kind() == Kind.ELDER)) && (mate.level() >= 20) ? undead / 2 : 0;
		if (!PhantomPartyPlan.fights(mate))
		{
			return smites;
		}
		return switch (mate.kind())
		{
			case TANK, BARD, SHAMAN, DWARF -> 0.5;
			case BUFFER, HEALER, ELDER -> Math.max(0.3, smites);
			default -> 1;
		};
	}

	/** Держит по-настоящему только танк с Агрессией; крепкий — наполовину. */
	private static double hold(Mate mate, Field field)
	{
		if (PhantomPartyPlan.tank(mate, field))
		{
			return 1;
		}
		return switch (mate.kind())
		{
			case TANK, WARRIOR, POLEARM, BARD, DWARF -> 0.5;
			case SUMMONER -> mate.servitor() ? 0.5 : 0;
			default -> 0;
		};
	}

	/** Хил против Greater Heal того же уровня. У профета он после 35-го не растёт, поэтому с годами стоит всё меньше. */
	private static double heal(Mate mate, boolean standIns)
	{
		if ((mate.kind() == Kind.HEALER) || (mate.kind() == Kind.ELDER))
		{
			return 1;
		}
		return !standIns ? 0 : switch (mate.kind())
		{
			case BUFFER -> Math.max(0.3, Math.min(0.8, 0.68 - (0.0145 * (mate.level() - 40))));
			// Chant of Life лечит понемногу: в бою помогает, но на тяжёлое место из-за него не идут.
			case MAGE -> mate.level() <= 20 ? 0.5 : 0;
			default -> 0;
		};
	}
}
