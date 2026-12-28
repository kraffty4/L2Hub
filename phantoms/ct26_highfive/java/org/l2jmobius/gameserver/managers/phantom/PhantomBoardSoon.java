// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.world.X10World;

/** L2Hub: ближайший ивент для главной доски и живой строки (docs/BOARD.md): PvP-арены по расписанию и ивенты x10. Запись — прежними командами страницы ивентов. */
final class PhantomBoardSoon
{
	/**
	 * @param start ближайший старт, мс; 0 — неизвестен
	 * @param open запись открыта
	 * @param joined игрок записан
	 * @param page страница ивента
	 * @param join команда записи
	 */
	record Event(String title, long start, boolean open, boolean joined, String page, String join)
	{
	}

	private PhantomBoardSoon()
	{
	}

	/** @param player {@code null} — только расписание, для строки на всех */
	static Event next(Player player)
	{
		final List<Event> events = new ArrayList<>();
		for (PhantomEventBoard.Soon soon : PhantomEventBoard.soon(player))
		{
			events.add(new Event(soon.title(), soon.start(), soon.open(), soon.joined(), "_bbshubevents legacy", "_bbshubevents join " + soon.name()));
		}
		final X10World.Upcoming x10 = X10World.upcoming(player);
		if (x10 != null)
		{
			events.add(new Event(x10.title(), x10.start(), x10.open(), x10.joined(), "_bbshubevents " + x10.id(), "_bbshubevents " + x10.id() + " join"));
		}
		return pick(events, System.currentTimeMillis());
	}

	/** Куда уже записан, потом куда можно записаться сейчас, потом ближайший по времени. */
	static Event pick(List<Event> events, long now)
	{
		Event best = null;
		for (Event event : events)
		{
			if (!event.open() && (event.start() <= now))
			{
				continue;
			}
			if ((best == null) || (rank(event) < rank(best)) || ((rank(event) == rank(best)) && (event.start() < best.start())))
			{
				best = event;
			}
		}
		return best;
	}

	private static int rank(Event event)
	{
		return event.joined() ? 0 : event.open() ? 1 : 2;
	}

	static String when(long start)
	{
		return when(start, ZonedDateTime.now(ZoneId.systemDefault()), PhantomSpeech.en());
	}

	/** «в 23:00», «завтра в 14:00», «26.12 в 14:00». */
	static String when(long start, ZonedDateTime now, boolean en)
	{
		final ZonedDateTime at = Instant.ofEpochMilli(start).atZone(now.getZone());
		final String hour = (en ? "at " : "в ") + at.format(DateTimeFormatter.ofPattern("HH:mm"));
		final long days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate());
		return days == 0 ? hour : days == 1 ? (en ? "tomorrow " : "завтра ") + hour : at.format(DateTimeFormatter.ofPattern("dd.MM")) + " " + hour;
	}
}
