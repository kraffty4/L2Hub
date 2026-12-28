// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Точки подключения x10. High Five подставляет свою реализацию поверх этого файла. */
public final class X10World
{
	static void start()
	{
	}

	public static boolean enabled()
	{
		return false;
	}

	public static boolean contractsEnabled() { return false; }

	public static String board(Player player, String[] args)
	{
		return null;
	}

	public static void showContracts(Player player, boolean weekly, String params)
	{
	}

	public static boolean inPveEvent(Player player)
	{
		return false;
	}

	/** Голодные игры High Five (docs/PHANTOMS.md, 4.235). */
	public static boolean hungry(Player player)
	{
		return false;
	}

	public static boolean forage(Player player)
	{
		return false;
	}

	/** Самопроверка {@code HuntersSelfTest = EVENTS}: ивенты есть только у High Five. */
	public static void selfTest(java.util.List<Player> online)
	{
		java.util.logging.Logger.getLogger(X10World.class.getName()).info("SelfTest EVENTS: this chronicle has no such events.");
	}

	public static java.util.List<Player> pveAllies(Player player, int range)
	{
		return java.util.List.of();
	}

	public static boolean pveEnemy(Player player, Creature target)
	{
		return false;
	}

	public static Creature pveTarget(Player player)
	{
		return null;
	}

	/** Засада на караван (docs/PHANTOMS.md, 4.241): мобы без опыта и дропа; где их нет — засады нет. */
	public static java.util.List<Creature> ambush(int x, int y, int z, int level, int count)
	{
		return java.util.List.of();
	}

	public static void sic(Creature mob, Player prey)
	{
	}

	public static void dismiss(Creature mob)
	{
	}

	/** Адена с обычного моба этого уровня при рейтах мира. */
	public static long mobAdena(int level)
	{
		return 0;
	}

	private X10World()
	{
	}
}
