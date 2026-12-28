// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Личная история встреч. Сохраняем последнюю встречу каждого вида и число общих дел. */
public final class PhantomRecentHistory
{
	private static final int LIMIT = 24;
	/** Между двумя убийствами прошло не больше этого — всё ещё вместе, мс. */
	private static final long GAP = 600000;
	private static final Set<String> KINDS = Set.of("hunt", "raid", "trade");
	private static final Set<String> ROLES = Set.of("fighter", "tank", "healer", "mage", "summoner", "dagger", "archer");

	/**
	 * @param together сколько секунд были вместе; у торговли 0, у записей до 1.5.21 счёт начинается с нуля
	 */
	public record Entry(int id, String name, String role, String kind, long time, int count, String place, long together)
	{
	}

	private final List<Entry> entries = new ArrayList<>();

	private static String clean(String text, int limit)
	{
		final StringBuilder out = new StringBuilder();
		for (int i = 0; (i < text.length()) && (out.length() < limit); i++)
		{
			final char c = text.charAt(i);
			out.append(Character.isISOControl(c) || Character.isSurrogate(c) || ("|<>\"&".indexOf(c) >= 0) ? ' ' : c);
		}
		return out.toString().strip();
	}

	static PhantomRecentHistory read(Object value)
	{
		final PhantomRecentHistory history = new PhantomRecentHistory();
		if (value instanceof Snapshot snapshot)
		{
			history.entries.addAll(snapshot.rows());
			return history;
		}
		if (!(value instanceof String stored) || stored.isEmpty())
		{
			return history;
		}
		final Set<Integer> contacts = new HashSet<>();
		final Set<String> seen = new HashSet<>();
		for (String line : stored.split("\n", (LIMIT * 3) + 1))
		{
			final String[] row = line.split("\\|", -1);
			if ((row.length < 7) || (row.length > 8) || !ROLES.contains(row[2]) || !KINDS.contains(row[3]))
			{
				continue;
			}
			try
			{
				final int id = Integer.parseInt(row[0]);
				final long time = Long.parseLong(row[4]);
				final int count = Integer.parseInt(row[5]);
				final long together = row.length > 7 ? Long.parseLong(row[7]) : 0;
				if ((id <= 0) || (time <= 0) || (count <= 0) || (together < 0) || row[1].isBlank() || !clean(row[1], 32).equals(row[1])
					|| ((contacts.size() >= LIMIT) && !contacts.contains(id)) || !seen.add(id + ":" + row[3]))
				{
					continue;
				}
				contacts.add(id);
				history.entries.add(new Entry(id, row[1], row[2], row[3], time, count, clean(row[6], 70), together));
			}
			catch (NumberFormatException ignored)
			{
				// Повреждение одной строки не должно мешать остальным.
			}
		}
		return history;
	}

	void add(int id, String name, String role, String kind, long time, String place)
	{
		if ((id <= 0) || name.isBlank() || !clean(name, 32).equals(name) || !ROLES.contains(role))
		{
			return;
		}
		int count = 1;
		long together = 0;
		for (var it = entries.iterator(); it.hasNext();)
		{
			final Entry row = it.next();
			if ((row.id() == id) && (!row.name().equals(name) || row.kind().equals(kind)))
			{
				if (row.name().equals(name))
				{
					count = Math.min(row.count(), Integer.MAX_VALUE - 1) + 1;
					final long passed = time - row.time();
					together = row.together() + (!"trade".equals(kind) && (passed > 0) && (passed <= GAP) ? (passed + 500) / 1000 : 0);
				}
				it.remove();
			}
		}
		entries.addFirst(new Entry(id, name, role, kind, time, count, clean(place, 70), together));
	}

	/**
	 * @return сколько секунд были вместе на охоте и в рейдах
	 */
	public long together(int id)
	{
		long sum = 0;
		for (Entry row : entries)
		{
			sum += row.id() == id ? row.together() : 0;
		}
		return sum;
	}

	// Сначала фильтруем, потом объединяем. Вчерашнего лекаря можно найти и после сегодняшней покупки.
	public List<Entry> select(String filter)
	{
		final Set<Integer> contacts = new HashSet<>();
		final List<Entry> result = new ArrayList<>();
		for (Entry row : entries)
		{
			// Дольше всех вместе: те же знакомые, что во всех, но без тех, с кем только торговали.
			if ("long".equals(filter))
			{
				if (!"trade".equals(row.kind()) && contacts.add(row.id()))
				{
					result.add(row);
				}
				continue;
			}
			if (("all".equals(filter) || row.kind().equals(filter) || (row.role().equals(filter) && !"trade".equals(row.kind()))) && contacts.add(row.id()))
			{
				result.add(row);
			}
		}
		if ("long".equals(filter))
		{
			result.sort(java.util.Comparator.comparingLong((Entry row) -> together(row.id())).reversed());
		}
		return result;
	}

	// PlayerVariables хранит Object, а при штатном сохранении вызывает String.valueOf.
	// Не отдаём изменяемый список потоку записи. После загрузки из БД значение снова строка.
	private record Snapshot(List<Entry> rows)
	{
		@Override
		public String toString()
		{
			final StringBuilder out = new StringBuilder();
			for (Entry row : rows)
			{
				out.append(row.id()).append('|').append(row.name()).append('|').append(row.role()).append('|').append(row.kind())
					.append('|').append(row.time()).append('|').append(row.count()).append('|').append(row.place()).append('|').append(row.together()).append('\n');
			}
			return out.toString();
		}
	}

	Object snapshot()
	{
		// Ограничиваем число знакомых до публикации, даже если мир долго не сохранялся.
		if (entries.size() > LIMIT)
		{
			final Set<Integer> contacts = new HashSet<>();
			for (var it = entries.iterator(); it.hasNext();)
			{
				final int id = it.next().id();
				if ((contacts.size() >= LIMIT) && !contacts.contains(id))
				{
					it.remove();
				}
				else
				{
					contacts.add(id);
				}
			}
		}
		return new Snapshot(List.copyOf(entries));
	}
}
