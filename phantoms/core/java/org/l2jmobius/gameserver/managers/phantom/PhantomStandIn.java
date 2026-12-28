// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Подмена лекаря (раздел 4.224): кто лечит, когда бишопа и старейшины рядом нет, и когда вступает, если лекарь есть, но не справляется.
 * О мире не знает: на входе кто рядом, на выходе — с какого здоровья товарища лечить. Проверяется тестом.
 */
final class PhantomStandIn
{
	/**
	 * @param mp сколько процентов маны
	 * @param dead лежит
	 * @param heals пешка и умеет лечить: живой игрок решает за себя сам, у орка-мистика хила нет
	 */
	record Near(int id, Kind kind, int level, int mp, boolean dead, boolean heals)
	{
	}

	/** У лекаря маны меньше — считай, его нет. */
	static final int DRY = 25;
	/** Хил профета после 35-го не растёт: с этого уровня он уже не лекарь, а подмога. */
	private static final int BUFFER_HEALS = 50;
	/** Хил мага замирает на 14-м. До двадцатого он закрывает место лекаря, до тридцатого — на худой конец. */
	private static final int MAGE_HEALS = 20;
	private static final int MAGE_TRIES = 30;

	private PhantomStandIn()
	{
	}

	/** Настоящий лекарь на ногах и с маной. */
	static boolean covered(List<Near> pack)
	{
		return pack.stream().anyMatch(near -> !near.dead() && ((near.kind() == Kind.HEALER) || (near.kind() == Kind.ELDER)) && (near.mp() >= DRY));
	}

	/** @return id того, кто сейчас за лекаря, или 0: лекарь на месте либо подменить некем */
	static int chief(List<Near> pack)
	{
		return covered(pack) ? 0 : best(pack, DRY);
	}

	/** Кого пати ждёт с маной вместо лекаря: пусть он и высох. Лекарь в пати есть — ждут его самого. */
	static int awaited(List<Near> pack)
	{
		return pack.stream().anyMatch(near -> !near.dead() && ((near.kind() == Kind.HEALER) || (near.kind() == Kind.ELDER))) ? 0 : best(pack, 0);
	}

	private static int best(List<Near> pack, int mana)
	{
		Near best = null;
		for (Near near : pack)
		{
			if (!near.dead() && near.heals() && (near.mp() >= mana) && (worth(near) > 0) && ((best == null) || (worth(near) > worth(best)) || ((worth(near) == worth(best)) && ((near.level() > best.level()) || ((near.level() == best.level()) && (near.id() < best.id()))))))
			{
				best = near;
			}
		}
		return best == null ? 0 : best.id();
	}

	/** Заменяет лекаря по-настоящему: отдых пати можно считать как с лекарем. */
	static boolean replaces(Near near)
	{
		return ((near.kind() == Kind.BUFFER) && (near.level() <= BUFFER_HEALS)) || (near.kind() == Kind.SHAMAN) || ((near.kind() == Kind.MAGE) && (near.level() <= MAGE_HEALS));
	}

	private static int worth(Near near)
	{
		return switch (near.kind())
		{
			case BUFFER -> near.level() <= BUFFER_HEALS ? 40 : 20;
			// Chant of Life растёт до 74-го и лечит всю пати разом, но медленно.
			case SHAMAN -> 30;
			case MAGE -> near.level() <= MAGE_HEALS ? 15 : near.level() <= MAGE_TRIES ? 5 : 0;
			default -> 0;
		};
	}

	/**
	 * С какого здоровья товарища он лечит: главный — как лекарь, остальные вступают, только когда кто-то совсем плох.
	 * @return проценты; 0 — не его дело
	 */
	static int healsBelow(Near me, List<Near> pack)
	{
		if (!me.heals() || (worth(me) == 0))
		{
			return 0;
		}
		if (chief(pack) == me.id())
		{
			return switch (me.kind())
			{
				case BUFFER -> me.level() <= BUFFER_HEALS ? 75 : 65;
				case SHAMAN -> 75;
				// Маг, пока лечит, не бьёт: только когда дело плохо.
				default -> me.level() <= MAGE_HEALS ? 60 : 40;
			};
		}
		return switch (me.kind())
		{
			case BUFFER -> 40;
			case SHAMAN -> 50;
			default -> me.level() <= MAGE_HEALS ? 25 : 0;
		};
	}
}
