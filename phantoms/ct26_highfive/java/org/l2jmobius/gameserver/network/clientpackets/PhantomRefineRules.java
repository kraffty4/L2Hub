// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.network.clientpackets;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;

/** Штатные правила кузницы доступны из того же пакета. Объект сетевого пакета не нужен. */
public final class PhantomRefineRules
{
	public static final int GRADE_ACC = AbstractRefinePacket.GRADE_ACC;
	public static final int GEMSTONE_D = AbstractRefinePacket.GEMSTONE_D;
	public static final int GEMSTONE_C = AbstractRefinePacket.GEMSTONE_C;
	public static final int GEMSTONE_B = AbstractRefinePacket.GEMSTONE_B;

	private PhantomRefineRules()
	{
	}

	public record LifeStone(int getLevel, int getGrade, int getPlayerLevel)
	{
	}

	public static LifeStone getLifeStone(int id)
	{
		final var stone = AbstractRefinePacket.getLifeStone(id);
		return stone == null ? null : new LifeStone(stone.getLevel(), stone.getGrade(), stone.getPlayerLevel());
	}

	public static boolean isValid(Player player)
	{
		return AbstractRefinePacket.isValid(player);
	}

	public static boolean isValid(Player player, Item target)
	{
		return AbstractRefinePacket.isValid(player, target);
	}

	public static boolean isValid(Player player, Item target, Item stone)
	{
		return AbstractRefinePacket.isValid(player, target, stone);
	}

	public static boolean isValid(Player player, Item target, Item stone, Item gems)
	{
		return AbstractRefinePacket.isValid(player, target, stone, gems);
	}

	public static int getGemStoneId(CrystalType grade)
	{
		return AbstractRefinePacket.getGemStoneId(grade);
	}

	public static int getGemStoneCount(CrystalType grade, int stoneGrade)
	{
		return AbstractRefinePacket.getGemStoneCount(grade, stoneGrade);
	}
}
