// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Creature;

/** В High Five подпись цели в .raid берётся у клиента. У прочих хроник по-прежнему у сервера. */
final class PhantomWorldNames
{
	private PhantomWorldNames()
	{
	}

	static String raid(Creature target, String fallback)
	{
		return fallback;
	}
}
