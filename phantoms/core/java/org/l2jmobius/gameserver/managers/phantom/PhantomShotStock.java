// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;

/** В хрониках без учебных наборов у заряда одна стопка. */
final class PhantomShotStock
{
	private PhantomShotStock()
	{
	}

	static long extra(Player player, int id)
	{
		return 0;
	}

	static int prefer(Player player, int id)
	{
		return id;
	}
}
