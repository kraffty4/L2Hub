// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.entity.World;

/** RU/EN объявления прежних PvP без изменения их механики. */
public final class X10Announcements
{
	public static String translate(String message)
	{
		if ("en".equals(L2HubWorldConfig.LANGUAGE)) { return message.replace("Take a pawn's place.", "Take a pawn's place: Alt+B → Events → PvP arenas.").replaceAll("You can register at Giran .*?Event Manager\\.", "Sign up in Alt+B → Events → PvP arenas."); }
		return message.replace(" Event:", ":")
			.replace("Registration opened for ", "Запись открыта на ").replace(" minutes.", " мин.")
			.replaceAll("You can register at Giran .*?Event Manager\\.", "Запись: Alt+B → Ивенты → PvP-арены.")
			.replace("The fight is on. Late? Take a pawn's place.", "Бой начался. Опоздал? Займи место пешки: Alt+B → Ивенты → PvP-арены.")
			.replace("Event was canceled, not enough participants.", "Событие отменено: мало участников.")
			.replace("Event was canceled.", "Событие отменено.");
	}

	public static void broadcast(String message) { World.broadcastToAllOnlinePlayers(translate(message)); }
	private X10Announcements() { }
}
