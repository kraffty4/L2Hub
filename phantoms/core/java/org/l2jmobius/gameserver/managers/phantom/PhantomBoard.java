// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: доска Alt+B по вкладкам (ключ {@code HunterBoardTabs}, docs/BOARD.md). Сделана только на High Five ({@code phantoms/ct26_highfive/java}); здесь заглушка: страницы остаются в прежней рамке.
 */
public final class PhantomBoard
{
	private PhantomBoard()
	{
	}

	/** Самопроверка вкладок: здесь вкладок нет. */
	static void selfTest(java.util.List<Player> hunters)
	{
	}

	/** @return страница в новой рамке; {@code null} — рамка прежняя */
	public static String wrap(Player player, String command, String title, String content)
	{
		return null;
	}
}
