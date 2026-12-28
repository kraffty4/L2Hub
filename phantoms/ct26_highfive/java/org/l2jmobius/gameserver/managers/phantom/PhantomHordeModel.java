// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Properties;
import java.util.Arrays;

/** Один бит на бойца. Сохраняем номер бойца, чтобы при старте не заменить рядовым погибшего вождя. */
final class PhantomHordeModel
{
	final String town;
	final int size;
	int level;
	int[] forms;
	String tribe;
	int sector;
	long march;
	final int points;
	long taken;
	long alive;

	static boolean knownTown(String town)
	{
		return town.matches("gludio|dion|giran|oren|heine|aden|goddard|rune|schuttgart");
	}

	PhantomHordeModel(String town, int size, int level, long march, int points)
	{
		if (!knownTown(town) || (size < 3) || (size > 60) || (level < 0) || (level > 99) || (points < 3) || (points > 30))
		{
			throw new IllegalArgumentException(town);
		}
		this.town = town;
		this.size = size;
		this.level = level;
		this.march = march;
		this.points = points;
		alive = (1L << size) - 1;
	}

	void deploy(PhantomHordeTribes.Tribe group)
	{
		forms = group.column(size);
		tribe = group.name();
		sector = group.sector();
		level = group.level();
	}

	static int strength(int guards, int wave, int perWave, int min, int max)
	{
		return Math.clamp(((guards + wave - 1) / wave) * perWave, min, max);
	}

	int left()
	{
		return Long.bitCount(alive);
	}

	boolean has(int id)
	{
		return (id >= 0) && (id < size) && ((alive & (1L << id)) != 0);
	}

	boolean killed(int id)
	{
		if (!has(id))
		{
			return false;
		}
		alive &= ~(1L << id);
		return true;
	}

	boolean expired(long now, int days)
	{
		return (days > 0) && (taken > 0) && ((now - taken) >= (days * 86400000L));
	}

	Properties save()
	{
		final Properties data = new Properties();
		data.setProperty("town", town);
		data.setProperty("size", String.valueOf(size));
		data.setProperty("level", String.valueOf(level));
		if (forms != null)
		{
			data.setProperty("forms", Arrays.stream(forms).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
			data.setProperty("tribe", tribe);
			data.setProperty("sector", Integer.toString(sector));
		}
		data.setProperty("march", String.valueOf(march));
		data.setProperty("points", String.valueOf(points));
		data.setProperty("taken", String.valueOf(taken));
		data.setProperty("alive", String.valueOf(alive));
		return data;
	}

	static PhantomHordeModel load(Properties p)
	{
		final PhantomHordeModel m = new PhantomHordeModel(p.getProperty("town"), Integer.parseInt(p.getProperty("size")), Integer.parseInt(p.getProperty("level", "0")), Long.parseLong(p.getProperty("march")), Integer.parseInt(p.getProperty("points")));
		m.taken = Long.parseLong(p.getProperty("taken"));
		m.alive &= Long.parseLong(p.getProperty("alive"));
		if (p.containsKey("forms"))
		{
			m.forms = Arrays.stream(p.getProperty("forms").split(",")).mapToInt(Integer::parseInt).toArray();
			m.tribe = p.getProperty("tribe");
			m.sector = Integer.parseInt(p.getProperty("sector"));
			if ((m.forms.length != m.size) || (m.tribe == null) || (m.sector < 0) || (m.sector >= 8))
			{
				throw new IllegalArgumentException("Horde");
			}
		}
		return m;
	}
}
