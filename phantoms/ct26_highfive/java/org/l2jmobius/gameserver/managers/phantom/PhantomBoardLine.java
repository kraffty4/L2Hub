// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.mechanics.siege.Castle;

/** L2Hub: живая строка внизу каждой страницы доски (docs/BOARD.md): день мира, кто держит замок, ближайший ивент. Собирается раз в минуту на всех, не на щелчок. */
final class PhantomBoardLine
{
	private static final long KEEP = 60000;

	/** @param holder хозяин; пусто — замок свободен */
	record Hold(String castle, String holder)
	{
	}

	private record Line(long at, boolean en, String text)
	{
	}

	private static volatile Line _line = new Line(0, false, "");

	private PhantomBoardLine()
	{
	}

	static String text(Player player)
	{
		final long now = System.currentTimeMillis();
		final boolean en = PhantomSpeech.en();
		Line line = _line;
		if ((Math.abs(now - line.at()) >= KEEP) || (line.en() != en))
		{
			synchronized (PhantomBoardLine.class)
			{
				line = _line;
				if ((Math.abs(now - line.at()) >= KEEP) || (line.en() != en))
				{
					line = new Line(now, en, collect(now, en));
					_line = line;
				}
			}
		}
		return line.text();
	}

	private static String collect(long now, boolean en)
	{
		final List<Hold> holds = new ArrayList<>();
		for (Castle castle : CastleManager.getInstance().getCastles())
		{
			final Clan owner = castle.getOwnerId() > 0 ? ClanTable.getInstance().getClan(castle.getOwnerId()) : null;
			holds.add(new Hold(castle(castle.getName(), en), owner == null ? "" : PhantomBoard.clean(owner.getName())));
		}
		final PhantomBoardSoon.Event event = PhantomBoardSoon.next(null);
		return line(PhantomWorldTime.today(), holds, now / KEEP, event == null ? "" : PhantomBoard.clean(event.title()), event == null ? "" : PhantomBoardSoon.when(event.start()), en);
	}

	/**
	 * @param day день мира; 0 — часов мира ещё нет
	 * @param turn которая минута: занятых замков больше одного — показываем по очереди
	 */
	static String line(int day, List<Hold> holds, long turn, String event, String when, boolean en)
	{
		final List<String> parts = new ArrayList<>();
		if (day > 0)
		{
			parts.add((en ? "World day " : "День мира ") + bright(String.valueOf(day)));
		}
		final List<Hold> held = holds.stream().filter(hold -> !hold.holder().isEmpty()).toList();
		if (!held.isEmpty())
		{
			final Hold hold = held.get((int) Math.floorMod(turn, (long) held.size()));
			parts.add(hold.castle() + (en ? " is held by " : " держит ") + bright(hold.holder()));
		}
		else if (!holds.isEmpty())
		{
			parts.add((en ? "castles are " : "замки ") + bright(en ? "free" : "свободны"));
		}
		if (!event.isEmpty())
		{
			parts.add((en ? "\u201c" + event + "\u201d " : "«" + event + "» ") + bright(when));
		}
		return PhantomBoard.note(parts.isEmpty() ? "L2HUB" : String.join(" · ", parts));
	}

	/** Краска меняется встык, а не внутри другой: вложенных font на доске ещё не было. */
	private static String bright(String text)
	{
		return "</font><font color=\"" + PhantomBoard.NOTE + "\">" + text + "</font><font color=\"" + PhantomBoard.GRAY + "\">";
	}

	/** Замок на языке мира; у Mobius имя английское. */
	static String castle(String name, boolean en)
	{
		return en ? name : switch (name)
		{
			case "Gludio" -> "Глудио";
			case "Dion" -> "Дион";
			case "Giran" -> "Гиран";
			case "Oren" -> "Орен";
			case "Aden" -> "Аден";
			case "Innadril" -> "Иннадрил";
			case "Goddard" -> "Годдард";
			case "Rune" -> "Руна";
			case "Schuttgart" -> "Шутгарт";
			default -> name;
		};
	}
}
