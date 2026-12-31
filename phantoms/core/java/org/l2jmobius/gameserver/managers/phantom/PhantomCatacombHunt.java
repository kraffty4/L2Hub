// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;

/** В остальных хрониках остаётся старый способ добычи и сдачи камней. */
final class PhantomCatacombHunt
{
	private PhantomCatacombHunt()
	{
	}

	enum Drive
	{
		LEADS, TOWN, RETURN, FREE
	}

	static boolean actual()
	{
		return false;
	}

	static void killed(Player player, Monster mob)
	{
	}

	static boolean sweepable(Player player, Monster mob)
	{
		return true;
	}

	static boolean travelling(Player player)
	{
		return false;
	}

	static boolean busy(Player player)
	{
		return false;
	}

	static void control(List<Player> players, long now)
	{
	}

	static void restored(Player player)
	{
	}

	static Drive drive(Player player, long now)
	{
		return Drive.FREE;
	}

	static void leaving(Player player)
	{
	}
}
