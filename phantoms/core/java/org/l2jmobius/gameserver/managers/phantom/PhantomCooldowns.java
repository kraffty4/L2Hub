// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Сроки в миллисекундах у общих менеджеров. Пары накапливаются и после ухода обоих персонажей. */
final class PhantomCooldowns
{
	private static final List<Map<?, Long>> TABLES = new CopyOnWriteArrayList<>();
	private static long _next;

	private PhantomCooldowns()
	{
	}

	/** Регистрируем таблицу один раз при создании менеджера, только для абсолютных сроков. */
	static <K> Map<K, Long> track(ConcurrentHashMap<K, Long> table)
	{
		TABLES.add(table);
		return table;
	}

	/** Вызывает общий тик, не каждый персонаж. При продлении между проверкой и удалением новая запись остаётся. */
	static void expire(long now)
	{
		if (now < _next)
		{
			return;
		}
		_next = now + 60000L;
		for (Map<?, Long> table : TABLES)
		{
			table.entrySet().removeIf(entry -> entry.getValue() <= now);
		}
	}
}
