// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.Random;

/** Голодные игры: номера вещей арены, сужение круга, кому что нужно и цена места (docs/PHANTOMS.md, 4.235). Мира не касается. */
final class X10HungerRules
{
	/** Порядок — как в tools/x10_hunger_items.py. */
	enum Slot
	{
		SWORD,
		BIG_SWORD,
		DAGGER,
		STAFF,
		FISTS,
		SPEAR,
		DUALS,
		RAPIER,
		ANCIENT_SWORD,
		SHIELD,
		HELMET,
		GLOVES,
		BOOTS,
		HEAVY_CHEST,
		HEAVY_LEGS,
		LIGHT_CHEST,
		LIGHT_LEGS,
		ROBE_CHEST,
		ROBE_LEGS;

		boolean weapon()
		{
			return ordinal() < SHIELD.ordinal();
		}

		boolean kamael()
		{
			return (this == RAPIER) || (this == ANCIENT_SWORD);
		}
	}

	enum Style
	{
		FIGHTER,
		MAGE,
		KAMAEL
	}

	static final int FIRST = 40100;
	static final int STEP = 20;
	static final int TIERS = 5;
	static final int POTION = 40200;
	/** Ниже D-грейда вещей на арене нет. */
	static final int MIN_LEVEL = 20;

	private static final int[] GRADE_LEVELS =
	{
		20,
		40,
		52,
		61,
		76
	};

	private X10HungerRules()
	{
	}

	/** Вещи одного грейда у всех в копии, чтобы штрафа за грейд не было ни у кого. */
	static int tier(int level)
	{
		int tier = 0;
		while (((tier + 1) < TIERS) && (level >= GRADE_LEVELS[tier + 1]))
		{
			tier++;
		}
		return tier;
	}

	static int item(int tier, Slot slot)
	{
		return FIRST + (tier * STEP) + slot.ordinal();
	}

	static boolean isEventItem(int id)
	{
		return (id == POTION) || (slot(id) != null);
	}

	static Slot slot(int id)
	{
		final int offset = id - FIRST;
		if ((offset < 0) || (offset >= (TIERS * STEP)) || ((offset % STEP) >= Slot.values().length))
		{
			return null;
		}
		return Slot.values()[offset % STEP];
	}

	/** Что упадёт на землю: 40 % оружие, 40 % броня, 20 % банки. */
	static int roll(int tier, Random random)
	{
		final int dice = random.nextInt(10);
		if (dice >= 8)
		{
			return POTION;
		}
		final Slot[] slots = Slot.values();
		final int weapons = Slot.SHIELD.ordinal();
		return item(tier, dice < 4 ? slots[random.nextInt(weapons)] : slots[weapons + random.nextInt(slots.length - weapons)]);
	}

	/**
	 * Нужна ли вещь: 0 — нет, 1 — сойдёт, 2 — своё.
	 * @param favourite оружие, к которому привык; {@code null} — любое
	 */
	static int use(Slot slot, Style style, Slot favourite)
	{
		if (slot.weapon())
		{
			if (slot.kamael() != (style == Style.KAMAEL))
			{
				return 0;
			}
			if (style == Style.MAGE)
			{
				return slot == Slot.STAFF ? 2 : 0;
			}
			return slot == Slot.STAFF ? 0 : (slot == favourite) || (favourite == null) ? 2 : 1;
		}
		return switch (slot)
		{
			case SHIELD -> style == Style.FIGHTER ? 1 : 0;
			case HEAVY_CHEST, HEAVY_LEGS -> style == Style.FIGHTER ? 2 : 0;
			case LIGHT_CHEST, LIGHT_LEGS -> style == Style.KAMAEL ? 2 : style == Style.FIGHTER ? 1 : 0;
			case ROBE_CHEST, ROBE_LEGS -> style == Style.MAGE ? 2 : 0;
			default -> 2;
		};
	}

	/** Круг стоит первую четверть боя, затем ровно сжимается к девяти десятым. */
	static int radius(long elapsed, long duration, int first, int last)
	{
		final double from = duration * 0.25;
		final double to = duration * 0.9;
		final double part = Math.clamp((elapsed - from) / Math.max(1, to - from), 0, 1);
		return (int) Math.round(first - ((first - last) * part));
	}

	/** Сколько процентов HP в секунду сжигает край: от 2 до 10. */
	static double burn(long elapsed, long duration)
	{
		return 2 + (8 * Math.clamp((double) elapsed / Math.max(1, duration), 0, 1));
	}

	/** Плата за время на арене; победителю — во столько раз больше. */
	static double mobs(long survived, double perMinute, boolean winner, int factor)
	{
		return ((Math.max(0, survived) * perMinute) / 60000) * (winner ? factor : 1);
	}
}
