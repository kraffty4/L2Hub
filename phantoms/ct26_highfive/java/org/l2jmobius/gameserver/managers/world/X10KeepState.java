// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.ArrayList;
import java.util.List;

/**
 * Что было на персонаже до ивента: надетое (номера вещей) и бафы с остатком времени. Строка хранится в переменной персонажа.
 * @param gear номера надетых вещей; пусто — вещи ивент не трогал
 * @param buffs в прежнем порядке; у переключаемых навыков время 0
 */
record X10KeepState(List<Integer> gear, List<Buff> buffs)
{
	record Buff(int id, int level, int seconds)
	{
	}

	String encode()
	{
		final StringBuilder out = new StringBuilder("1;");
		for (int id : gear)
		{
			out.append(id).append(',');
		}
		out.append(';');
		for (Buff buff : buffs)
		{
			out.append(buff.id()).append(':').append(buff.level()).append(':').append(buff.seconds()).append(',');
		}
		return out.append(';').toString();
	}

	/** @return {@code null} — строка не наша или обрезана */
	static X10KeepState decode(String value)
	{
		// Точка с запятой в конце — знак, что строка записана целиком.
		if ((value == null) || !value.startsWith("1;") || !value.endsWith(";"))
		{
			return null;
		}
		final String[] parts = value.split(";", -1);
		if (parts.length != 4)
		{
			return null;
		}
		try
		{
			final List<Integer> gear = new ArrayList<>();
			for (String id : parts[1].split(","))
			{
				if (!id.isEmpty())
				{
					gear.add(Integer.parseInt(id));
				}
			}
			final List<Buff> buffs = new ArrayList<>();
			for (String buff : parts[2].split(","))
			{
				if (!buff.isEmpty())
				{
					final String[] fields = buff.split(":");
					buffs.add(new Buff(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2])));
				}
			}
			return new X10KeepState(gear, buffs);
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}
}
