// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: рынок услуг (ключ {@code HunterServices}). Пока сделано только на High Five ({@code phantoms/ct26_highfive/java}): нужен кошелёк с одной транзакцией. Здесь заглушка.
 */
public final class PhantomServices
{
	private PhantomServices()
	{
	}

	static boolean onWhisper(Player player, Player hunter, String text)
	{
		return false;
	}

	static boolean onChat(Player player, Map<PhantomTemplate, Player> phantoms, Collection<PhantomTemplate> addressed, String text)
	{
		return false;
	}

	static boolean onShout(Player player, String text)
	{
		return false;
	}

	static boolean hires(String text)
	{
		return false;
	}

	static boolean hired(Player worker)
	{
		return false;
	}

	static void dropped(Player worker)
	{
	}

	static boolean leads(Player worker)
	{
		return false;
	}

	static void tick(Player worker, Player customer, long now)
	{
	}

	static boolean lead(Player worker, Player customer, long now)
	{
		return false;
	}

	static void control(long now)
	{
	}

	/** Место по названию: спот или куда возит гейткипер. */
	static Map.Entry<String, Location> place(String said, Player near)
	{
		return null;
	}

	static String activity(Player worker)
	{
		return null;
	}

	static void selfTest(List<Player> online)
	{
	}

	static List<String> sellTest(List<Player> online)
	{
		return List.of();
	}
}