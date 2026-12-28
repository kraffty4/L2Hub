// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * L2Hub: настоящие квесты охотников (ключ {@code HunterRealQuests}, docs/PHANTOMS.md, раздел 4.252). Пока только на High Five ({@code phantoms/ct26_highfive/java}); здесь заглушка: остаются
 * квесты-симуляция.
 */
public final class PhantomRealQuests
{
	private PhantomRealQuests()
	{
	}

	static void entered(Player player)
	{
	}

	static boolean keeps(Player player, Item item)
	{
		return false;
	}

	static boolean awaitsPet(Player player)
	{
		return false;
	}

	static String doing(Player player, HuntSpot spot)
	{
		return "";
	}

	static void released(Player player)
	{
	}

	static List<String> report(Player player, ReentrantLock session)
	{
		return List.of();
	}

	static String note(Player player)
	{
		return "";
	}

	static int paid(Player player)
	{
		return 0;
	}

	static List<HuntSpot> places(Player player, long now)
	{
		return List.of();
	}

	static boolean hunts(Player player, HuntSpot spot, long now)
	{
		return false;
	}

	static void ordered(Player player, HuntSpot target, long now)
	{
	}

	static boolean parting(Player player, long now)
	{
		return false;
	}

	static boolean wantsTown(Player player, long now)
	{
		return false;
	}

	static boolean town(Player player, long now)
	{
		return false;
	}

	static void selfTest(List<Player> world)
	{
	}

	static boolean testing(Player player, long now)
	{
		return false;
	}
}
