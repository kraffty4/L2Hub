// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: поручения напарнику в чате (ключ {@code PhantomCompanionErrands}). Пока сделано только на High Five ({@code phantoms/ct26_highfive/java}): нужен кошелёк с одной транзакцией. Здесь заглушка.
 */
public final class PhantomErrands
{
	private PhantomErrands()
	{
	}

	static boolean onChat(Player speaker, Map<PhantomTemplate, Player> phantoms, Collection<PhantomTemplate> addressed, String text)
	{
		return false;
	}

	static boolean drive(Player phantom, Player owner, long now)
	{
		return false;
	}

	static void control(long now)
	{
	}

	static String activity(Player phantom)
	{
		return null;
	}

	static void selfTest(List<Player> online)
	{
	}
}