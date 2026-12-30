// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.instancezone.Instance;
import org.l2jmobius.gameserver.managers.InstanceManager;

/**
 * Где охотник лёг в походе. Запоминаем одну смерть на охотника, без ссылок на мир или пати.
 * Важен номер конкретного инстанса. Два похода в один зал могут начинаться в тех же координатах.
 */
record PhantomInstanceDeath(int room, int x, int y, int z)
{
	// У Разлома комнаты на общей карте. Выход в зал ожидания тоже прерывает серию.
	private static final int RIFT = -1;

	static int roomOf(Player player)
	{
		if (player.isOnEvent() || player.isInOlympiadMode())
		{
			return 0;
		}
		final int id = player.getInstanceId();
		if (id > 0)
		{
			return id;
		}
		return PhantomCompat.inRift(player) && !PhantomCompat.inRiftWaitingRoom(player) ? RIFT : 0;
	}

	/** В боевой комнате ответит только тик охотника. Иначе напарник успеет принять рес до учёта смерти. */
	static boolean handles(Player player)
	{
		return (roomOf(player) != 0) && PhantomRelations.isHunter(player);
	}

	static PhantomInstanceDeath at(Player player)
	{
		final int room = roomOf(player);
		return room == 0 ? null : new PhantomInstanceDeath(room, player.getX(), player.getY(), player.getZ());
	}

	/** В пределах работы одного лекаря, на одном этаже. В первой комнате Лабиринта между местами гибели мага было до 508 единиц. */
	boolean repeats(PhantomInstanceDeath previous)
	{
		return (previous != null) && (room == previous.room) && (Math.abs((long) z - previous.z) <= 400)
			&& (Math.hypot((double) x - previous.x, (double) y - previous.y) <= PhantomSupport.SUPPORT_RANGE);
	}

	String location(boolean details)
	{
		if (room == RIFT)
		{
			return "Dimensional Rift";
		}
		final Instance instance = InstanceManager.getInstance().getInstance(room);
		final int template = instance == null ? 0 : instance.getTemplateId();
		final String name = template > 0 ? PhantomCompat.instanceName(template) : null;
		if ((name == null) || name.isBlank() || "UnknownInstance".equals(name))
		{
			return "instance " + room + (details && (template > 0) ? " (template " + template + ")" : "");
		}
		return details ? name + " (instance " + room + ", template " + template + ")" : name;
	}
}
