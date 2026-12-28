// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * L2Hub: вечер рыбака (ключ {@code HunterFishing}). Пока сделано только на High Five ({@code phantoms/ct26_highfive/java}); здесь заглушка: рыбаков нет.
 */
public final class PhantomFishing
{
	/** Что делает охотник на этом тике. */
	enum Drive
	{
		NONE,
		LEADS,
		DONE
	}

	private PhantomFishing()
	{
	}

	static void control(long now)
	{
	}

	static boolean start(Player player, PhantomTemplate template, long now)
	{
		return false;
	}

	static void restored(Player player, long now)
	{
	}

	static Drive drive(Player player, boolean free, long now)
	{
		return Drive.NONE;
	}

	static boolean busy(Player player)
	{
		return false;
	}

	static boolean keeps(Player player, Item item)
	{
		return false;
	}

	static boolean isRod(Item item)
	{
		return false;
	}

	static String stateForBrain(Player player)
	{
		return null;
	}

	static boolean activity(StringBuilder sb, Player player)
	{
		return false;
	}

	static boolean ready()
	{
		return true;
	}

	static String selfTest(Player player)
	{
		return "нет на этой хронике";
	}
}
