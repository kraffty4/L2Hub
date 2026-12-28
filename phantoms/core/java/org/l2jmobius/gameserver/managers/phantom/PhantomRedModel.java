// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.regex.Pattern;

/** Пешка с кармой ({@link PhantomRed}, docs/PHANTOMS.md, 4.246): решения без сервера — где отмываться, когда уходить, когда отбиваться, сколько это займёт. */
final class PhantomRedModel
{
	/** Столько людей рядом — уже не глухое место. */
	static final int CROWD = 3;
	/** На столько уровней сильнее себя соперника не ждёт. */
	static final int STRONGER = 2;
	/** Ниже этой доли HP уходит от любого, кто может напасть. */
	static final double HURT = 0.5;
	/** Белый не бьёт столько — драка кончилась, мс. */
	static final long BLOW = 6000;
	/** Уровень → минут на первые 720 кармы: опыт мобов датапака High Five при 180 мобах в час. */
	private static final int[][] WASH = { { 20, 53 }, { 40, 29 }, { 61, 20 }, { 76, 10 } };
	private static final int FIRST = 720;
	private static final Pattern RED = Pattern.compile("(?iu).*(?:красн(?:ый|ая|ым|ой)|карм[аыуе]|\\bred\\b|\\bkarma\\b).*");
	private static final Pattern WHY = Pattern.compile("(?iu).*(?:\\bч[её]\\b|\\bчего\\b|\\bчто\\b|\\bпочему\\b|\\bзачем\\b|\\bза ч[тё]о?\\b|\\bоткуда\\b|\\bкак\\b|\\bwhy\\b|\\bhow come\\b|\\bwhat\\b|\\?).*", Pattern.UNICODE_CHARACTER_CLASS);

	/** Место, куда он дойдёт: сколько там людей, далеко ли, на сколько уровней мобы ниже него. */
	record Place(int people, double distance, int below)
	{
	}

	/** Кто рядом и может напасть: на сколько уровней старше красного (младше — меньше нуля). */
	record Foe(int gap)
	{
	}

	private PhantomRedModel()
	{
	}

	/** @return номер самого тихого места, среди равных — ближнего и с мобами под стать; −1 — выбирать не из чего */
	static int quiet(List<Place> places)
	{
		int best = -1;
		for (int i = 0; i < places.size(); i++)
		{
			if ((best < 0) || better(places.get(i), places.get(best)))
			{
				best = i;
			}
		}
		return best;
	}

	private static boolean better(Place a, Place b)
	{
		return a.people != b.people ? a.people < b.people : cost(a) < cost(b);
	}

	/** Уровень вниз — это меньше опыта и дольше отмываться: как лишние полторы тысячи дороги. */
	private static double cost(Place place)
	{
		return place.distance + (1500.0 * Math.max(0, place.below - 3));
	}

	/** @return пора уходить: рядом сильный, их двое и больше или он ранен */
	static boolean leaves(double health, List<Foe> foes)
	{
		return (foes.size() > 1) || (!foes.isEmpty() && (health < HURT)) || foes.stream().anyMatch(foe -> foe.gap > STRONGER);
	}

	/**
	 * Его бьют: отбиваться или бежать. Нападающий на красного флага не получает, поэтому убитый в ответ — это новая карма.
	 * @param gap на сколько уровней нападающий старше
	 * @param attackers сколько персонажей уже бьют его вместе с этим
	 * @param last последний ли это разрешённый себе убитый: дальше красный теряет вещи ({@link #last})
	 * @param free бить этого можно без новой кармы: у него флаг или своя карма
	 */
	static boolean stands(int gap, double health, int attackers, boolean last, boolean free, boolean reckless)
	{
		return (gap <= STRONGER) && (health >= HURT) && (attackers <= 1) && (free || reckless || !last);
	}

	/**
	 * @param kills счётчик ПК
	 * @param drop с какого счётчика красный теряет вещи (PVP.ini, MinimumPKRequiredToDrop)
	 * @return ещё одно убийство — и он теряет вещи: обычная пешка на этом останавливается
	 */
	static boolean last(int kills, int drop)
	{
		return kills >= Math.max(1, drop - 1);
	}

	/** @return сколько примерно отмываться, мс */
	static long wash(int level, long karma)
	{
		double minutes = WASH[0][1];
		if (level >= WASH[WASH.length - 1][0])
		{
			minutes = WASH[WASH.length - 1][1];
		}
		else
		{
			for (int i = 1; i < WASH.length; i++)
			{
				if ((level >= WASH[i - 1][0]) && (level < WASH[i][0]))
				{
					minutes = WASH[i - 1][1] + (((double) (level - WASH[i - 1][0]) / (WASH[i][0] - WASH[i - 1][0])) * (WASH[i][1] - WASH[i - 1][1]));
				}
			}
		}
		return karma <= 0 ? 0 : (long) ((minutes * 60000 * karma) / FIRST);
	}

	/** @return на когда перенести дело: после отмывания и с запасом, до ровных десяти минут; раньше назначенного — никогда */
	static long later(long at, long now, long wash)
	{
		final long ten = 600000;
		final long free = now + wash + ten;
		return Math.max(at, ((free + ten) - 1) / ten * ten);
	}

	/** @return спрашивают, почему он красный. Длинное — разговор, на него ответят мозги */
	static boolean asks(String text)
	{
		return (text != null) && (text.length() <= 60) && RED.matcher(text).matches() && WHY.matcher(text).matches();
	}
}