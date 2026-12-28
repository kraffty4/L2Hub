// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;

/**
 * Штраф смерти (Death Penalty, скилл 5076): каждая смерть от моба с шансом 20 % добавляет уровень, на 15-м от атаки и её скорости остаётся четверть, от защиты — две пятых.
 * Сам он не проходит, живой снимает его у Black Judge за адену. Пешки к ней не ходили, и штраф копился в базе месяцами (раздел 4.216).
 * Теперь пешка платит в городе по тем же ценам. Накопленное раньше снимается один раз даром: это была наша ошибка, а не её смерти.
 */
final class PhantomDeathPenalty
{
	/** Цена уровня штрафа по грейду, как у Black Judge: без грейда, D, C, B, A, S. */
	private static final int[] COSTS =
	{
		3600,
		8640,
		25200,
		50400,
		86400,
		144000
	};
	/** Переменная персонажа: старое уже снято даром. */
	private static final String FORGIVEN = "L2HubPenaltyForgiven";

	private PhantomDeathPenalty()
	{
	}

	/**
	 * Дела в городе: снять столько уровней, на сколько хватает адены.
	 * @return что сделал — для лога; {@code null} — штрафа нет или не на что
	 */
	static String lift(Player player)
	{
		final int level = PhantomCompat.deathPenalty(player);
		// Метка ставится в первый же заход, со штрафом или без: даром снимается только накопленное до этой версии.
		// Герой хозяина платит, как все: прощение было для старых пешек.
		final boolean forgiven = PhantomGuests.is(player) || player.getVariables().getBoolean(FORGIVEN, false);
		if (!forgiven)
		{
			player.getVariables().set(FORGIVEN, true);
		}
		if (level <= 0)
		{
			return null;
		}
		if (!forgiven)
		{
			reduce(player, level);
			return "снят старый штраф смерти: " + level;
		}
		final int price = price(PhantomCompat.expertiseLevel(player));
		final int lifted = affordable(level, price, PhantomGuests.purse(player));
		if ((lifted <= 0) || !PhantomCompat.reduceAdena(player, ItemProcessType.FEE, (long) price * lifted, player, false))
		{
			return null;
		}
		reduce(player, lifted);
		return "снял штраф смерти: " + lifted + " из " + level + " за " + ((long) price * lifted);
	}

	/** Снять весь штраф даром: личному помощнику его вещи и расходники тоже выдают даром, а в самопроверке он мешает считать адену. */
	static void clear(Player player)
	{
		reduce(player, PhantomCompat.deathPenalty(player));
	}

	static int price(int expertise)
	{
		return COSTS[Math.clamp(expertise, 0, COSTS.length - 1)];
	}

	/** За каждый снятый уровень в кармане должно остаться ещё столько же: на сосы и дорогу. */
	static int affordable(int level, int price, long adena)
	{
		return (int) Math.min(level, adena / (price * 2L));
	}

	private static void reduce(Player player, int levels)
	{
		for (int i = 0; i < levels; i++)
		{
			PhantomCompat.reduceDeathPenalty(player);
		}
	}
}
