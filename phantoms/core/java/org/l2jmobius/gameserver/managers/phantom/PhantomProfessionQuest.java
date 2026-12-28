// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: первая профа охотника настоящим квестом (ключ {@code HunterProfessionQuests}, docs/PHANTOMS.md, раздел 4.152). Пока сделано только на High Five
 * ({@code phantoms/ct26_highfive/java}); здесь заглушка для остальных хроник: квестов нет, профа — прежним путём.
 * @author L2Hub
 */
public final class PhantomProfessionQuest
{
	private PhantomProfessionQuest()
	{
	}

	/** Поручение Алтрана есть только на High Five. */
	static String guildPause(Player player)
	{
		return "";
	}

	static boolean holds(Player player, PhantomTemplate template)
	{
		return false;
	}

	static boolean tick(Player player, PhantomTemplate template, long now)
	{
		return false;
	}
}
