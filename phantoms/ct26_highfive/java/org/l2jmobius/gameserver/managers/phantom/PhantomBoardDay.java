// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardRows.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Meeting;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Tradition;
import org.l2jmobius.gameserver.managers.world.BoardTasks;
import org.l2jmobius.gameserver.managers.world.BoardTasks.Row;
import org.l2jmobius.gameserver.network.serverpackets.ShowBoard;

/**
 * L2Hub: доска Alt+B, «Мой день» (docs/BOARD.md): записка себе, поручения с полосами, встречи и уговоры с пешками.
 * <p>
 * {@code _bbspage day [tasks|meetings] [действие]}: {@code save <текст>}, {@code clear}, {@code cancel <пешка>}, {@code free <пешка>}, {@code go|no <номер>}, {@code travel}.
 */
final class PhantomBoardDay implements PhantomBoard.Page
{
	static final PhantomBoardDay INSTANCE = new PhantomBoardDay();

	/** Записка игрока самому себе: личное, другу с миром не уходит ({@code worlds.PRIVATE_VARIABLES}). */
	private static final String NOTE = "L2HubBoardNote";
	private static final int NOTE_LENGTH = 100;
	private static final int ROWS = 5;
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

	private PhantomBoardDay()
	{
	}

	/** Встреч, вечеров и уговоров бывает много сразу: эта страница с прокруткой. */
	@Override
	public boolean tall(String[] args)
	{
		return (args.length > 0) && args[0].equals("meetings");
	}

	@Override
	public String html(Player player, String[] args)
	{
		final boolean en = PhantomSpeech.en();
		final String section = (args.length > 0) && (args[0].equals("tasks") || args[0].equals("meetings")) ? args[0] : "";
		final int at = section.isEmpty() ? 0 : 1;
		final String said = args.length > at ? act(player, java.util.Arrays.copyOfRange(args, at, args.length), en) : "";
		if (said == null)
		{
			return null;
		}
		final String answer = PhantomBoard.gap(5) + PhantomBoardRows.said(said);
		return switch (section)
		{
			case "tasks" -> PhantomBoard.title(en ? "Tasks" : "Поручения", en ? "What to do today and what it pays" : "Чем заняться сегодня и за что платят") + answer + tasks(player, ROWS, true, en);
			case "meetings" -> PhantomBoard.title(en ? "Meetings and pacts" : "Встречи и уговоры", en ? "What you promised and who waits for you" : "Что обещал ты и кто ждёт тебя") + answer + meetings(player, 8, en) + locals(player, en) + pacts(player, en);
			default -> PhantomBoard.title(Tab.DAY.title(), en ? "What you promised yourself and what others promised you" : "Что обещал себе и что обещали тебе") + answer + noteBox(player, en) + tasks(player, 3, false, en) + meetings(player, 2, en);
		};
	}

	/** @return что ответить; {@code null} — улетел, доска закрыта */
	private static String act(Player player, String[] args, boolean en)
	{
		final String what = args.length > 1 ? args[1] : "";
		switch (args[0])
		{
			case "save" ->
			{
				final String note = note(java.util.Arrays.copyOfRange(args, 1, args.length));
				if (note.isEmpty())
				{
					return en ? "Type something first." : "Сначала напиши что-нибудь.";
				}
				player.getVariables().set(NOTE, note);
				return en ? "Written down." : "Записал.";
			}
			case "clear" ->
			{
				player.getVariables().remove(NOTE);
				return en ? "The note is gone." : "Записка стёрта.";
			}
			case "cancel" ->
			{
				return PhantomMeetings.getInstance().cancel(what, player) ? (en ? "Meeting cancelled, no hard feelings." : "Встреча отменена, без обид.") : (en ? "No such meeting any more." : "Такой встречи уже нет.");
			}
			case "free" ->
			{
				return PhantomPact.getInstance().cancel(what, player) ? (en ? "Levels at their own pace again." : "Теперь качается как обычно.") : (en ? "No such pact any more." : "Такого уговора уже нет.");
			}
			case "go", "no" ->
			{
				final boolean comes = args[0].equals("go");
				if (!what.matches("\\d{1,9}") || !PhantomTraditions.getInstance().visit(Integer.parseInt(what), player, comes, System.currentTimeMillis()))
				{
					return en ? "It is not on today any more." : "Сегодня этого уже нет.";
				}
				return comes ? (en ? "They expect you. The host will call when it starts." : "Тебя ждут. Организатор позовёт, когда начнут.") : (en ? "Fine, another time." : "Хорошо, в другой раз.");
			}
			case "travel" ->
			{
				if (!BoardTasks.travels(player) || PhantomBoard.busy(player))
				{
					return "";
				}
				final String error = BoardTasks.travel(player);
				if (error != null)
				{
					return error;
				}
				player.sendPacket(new ShowBoard());
				return null;
			}
			default ->
			{
				return "";
			}
		}
	}

	// ---------- Записка ----------

	/** Текст из поля: одна строка без служебных знаков. Пустое поле клиент присылает своим именем, «$note». */
	static String note(String[] words)
	{
		final String text = String.join(" ", words).replaceAll("\\p{Cntrl}", "").strip();
		return text.equals("$note") ? "" : text.length() > NOTE_LENGTH ? text.substring(0, NOTE_LENGTH).strip() : text;
	}

	/** @return записка игрока или пусто */
	static String note(Player player)
	{
		return player.getVariables().getString(NOTE, "");
	}

	private static String noteBox(Player player, boolean en)
	{
		final String note = note(player);
		final StringBuilder sb = new StringBuilder(PhantomBoardRows.row(note.isEmpty() ? PhantomBoard.note(en ? "Empty. For example: buy more shots" : "Пусто. Например: докупить соски") : text(PhantomBoard.clean(note)), "", 0, PhantomBoardRows.LINE));
		sb.append(PhantomBoardRows.space(6)).append("<table width=").append(PhantomBoard.CARD).append(" cellpadding=0 cellspacing=0><tr><td width=").append(note.isEmpty() ? 399 : 301).append("><edit var=\"note\" width=").append(note.isEmpty() ? 389 : 291).append(" height=15></td><td width=106 align=right>").append(PhantomBoardRows.small(en ? "Write down" : "Записать", "_bbspage day save $note", 98)).append("</td>");
		return PhantomBoard.box(en ? "Note to self" : "Записка себе", sb.append(note.isEmpty() ? "" : "<td width=98 align=right>" + PhantomBoardRows.small(en ? "Erase" : "Стереть", "_bbspage day clear", 90) + "</td>").append("</tr></table>").toString());
	}

	private static String text(String text)
	{
		return PhantomBoard.color(PhantomBoard.TEXT, text);
	}

	// ---------- Поручения ----------

	/** «1 из 3»: сколько сделано из взятых. */
	static String done(List<Row> rows, boolean en)
	{
		return rows.stream().filter(Row::over).count() + (en ? " of " : " из ") + rows.size();
	}

	/** Надпись кнопки: платный телепорт называет цену до нажатия. */
	static String travel(int fee, boolean en)
	{
		return (en ? "To the place of the day" : "На место дня") + (fee > 0 ? ", " + String.format(Locale.US, "%,d", fee).replace(',', ' ') + (en ? " adena" : " аден") : "");
	}

	private static String tasks(Player player, int limit, boolean own, boolean en)
	{
		if (!BoardTasks.enabled())
		{
			return own ? PhantomBoard.box("", text(en ? "Tasks are turned off in this world." : "В этом мире поручения выключены.")) : "";
		}
		final String locked = BoardTasks.locked(player);
		if (!locked.isEmpty())
		{
			return PhantomBoard.box(en ? "Tasks" : "Поручения дня", text(locked));
		}
		final List<Row> rows = BoardTasks.today(player);
		final StringBuilder sb = new StringBuilder();
		for (Row row : rows.subList(0, Math.min(limit, rows.size())))
		{
			sb.append("<table width=").append(PhantomBoard.CARD).append(" cellpadding=0 cellspacing=0><tr><td fixwidth=265 height=").append(PhantomBoardRows.ROW).append(">").append(row.paid() ? PhantomBoard.note(PhantomBoard.clean(row.title())) : text(PhantomBoard.clean(row.title()))).append("</td><td width=150>").append(PhantomBoardRows.gauge(140, PhantomBoardRows.share(row.done(), row.goal()), "EXP")) //
				.append("</td><td fixwidth=90 align=right>").append(row.paid() ? PhantomBoard.note(en ? "paid" : "получено") : row.over() ? PhantomBoard.color(PhantomBoard.GOOD, en ? "done" : "готово") : text(row.done() + " / " + row.goal())).append("</td></tr></table>");
		}
		if (rows.isEmpty())
		{
			sb.append(PhantomBoardRows.row(PhantomBoard.note(en ? "Nothing taken yet. Take up to five a day, kills in a party count too." : "Пока ничего не взято. Бери до пяти в день, убийства в пати тоже считаются."), "", 0));
		}
		final List<Act> buttons = new ArrayList<>();
		if (BoardTasks.contracts())
		{
			buttons.add(new Act(rows.stream().anyMatch(row -> row.over() && !row.paid()) ? (en ? "Get the reward" : "Забрать награду") : (en ? "Take tasks" : "Взять поручения"), "_bbshubevents daily"));
			if (own)
			{
				buttons.add(new Act(en ? "For the week" : "На неделю", "_bbshubevents weekly"));
			}
		}
		else if (BoardTasks.travels(player))
		{
			buttons.add(new Act(travel(BoardTasks.fee(player), en), "_bbspage day " + (own ? "tasks " : "") + "travel"));
		}
		if (!buttons.isEmpty())
		{
			sb.append(PhantomBoardRows.space(8)).append(PhantomBoardRows.acts(buttons, BoardTasks.contracts() ? 150 : 230));
		}
		return PhantomBoard.box((en ? "Today's tasks" : "Поручения дня") + (rows.isEmpty() ? "" : ": " + done(rows, en)), sb.toString());
	}

	// ---------- Встречи и уговоры ----------

	private static String meetings(Player player, int limit, boolean en)
	{
		if (!PhantomMeetings.enabled())
		{
			return "";
		}
		final List<Map.Entry<String, Meeting>> mine = PhantomMeetings.getInstance().mine(player);
		final StringBuilder sb = new StringBuilder();
		for (Map.Entry<String, Meeting> entry : mine.subList(0, Math.min(limit, mine.size())))
		{
			sb.append(row(entry.getKey() + ", " + PhantomMeetings.when(entry.getValue()) + ", " + PhantomBoard.clean(entry.getValue().place), en ? "Cancel" : "Отменить", "_bbspage day meetings cancel " + entry.getKey()));
		}
		if (mine.isEmpty())
		{
			sb.append(PhantomBoardRows.line(PhantomBoard.note(en ? "None yet. Tell a hunter, and it shows up here:" : "Пока ни одной. Скажи пешке, и встреча появится здесь:"))).append(PhantomBoardRows.line(PhantomBoard.color(PhantomBoard.HOT, en ? "«let's meet tomorrow at 8 pm in Giran»" : "«давай завтра в восемь у Гирана»")));
		}
		return PhantomBoard.box(en ? "Your meetings" : "Твои встречи", sb.toString());
	}

	/** Что сегодня собирают жители и консты: туда можно прийти. */
	private static String locals(Player player, boolean en)
	{
		final long now = System.currentTimeMillis();
		final StringBuilder sb = new StringBuilder();
		int rows = 0;
		for (Tradition tradition : PhantomTraditions.getInstance().today(now))
		{
			if (++rows > 4)
			{
				break;
			}
			final boolean comes = PhantomTraditions.getInstance().visits(tradition.id(), player);
			sb.append(row(clock(tradition.next()) + " " + PhantomTraditionModel.title(tradition.kind(), en) + ", " + PhantomBoard.clean(tradition.place()) + (en ? ", host " : ", собирает ") + tradition.name(), comes ? (en ? "Not coming" : "Не приду") : (en ? "Coming" : "Приду"), "_bbspage day meetings " + (comes ? "no " : "go ") + tradition.id()));
		}
		final Consta own = PhantomConsta.enabled() ? PhantomConsta.getInstance().of(player) : null;
		final long evening = own == null ? 0 : PhantomConsta.nextAt(own, now);
		if ((evening > 0) && Instant.ofEpochMilli(evening).atZone(ZoneId.systemDefault()).toLocalDate().equals(LocalDate.now()))
		{
			sb.append(row(clock(evening) + (en ? " your static party's evening, leader " : " вечер твоей консты, ведёт ") + own.leader, en ? "Open" : "Открыть", "_bbspage friends consta"));
			rows++;
		}
		return rows == 0 ? "" : PhantomBoard.box(en ? "Happening today" : "Сегодня у жителей", sb.toString());
	}

	private static String pacts(Player player, boolean en)
	{
		if (!PhantomPact.enabled())
		{
			return "";
		}
		final Map<String, String> mine = PhantomPact.getInstance().mine(player);
		final StringBuilder sb = new StringBuilder();
		mine.entrySet().stream().limit(8).forEach(entry -> sb.append(row(entry.getKey() + ": " + pact(entry.getValue(), en), en ? "Let go" : "Отпустить", "_bbspage day meetings free " + entry.getKey())));
		if (mine.isEmpty())
		{
			sb.append(PhantomBoardRows.row(PhantomBoard.note(en ? "Nobody waits for you. You can ask a friend not to outlevel you." : "Никто не ждёт. Можно попросить друга не убегать вперёд по уровню."), PhantomBoardTown.recent() ? PhantomBoardRows.small(en ? "Ask" : "Попросить", "_bbshubrecent", 90) : "", 100));
		}
		return PhantomBoard.box(en ? "Level together" : "Уговор качаться вместе", sb.toString());
	}

	static String pact(String mode, boolean en)
	{
		return switch (mode)
		{
			case "pause" -> en ? "gains no experience without you" : "без тебя опыт не набирает";
			case "slow" -> en ? "levels slower without you" : "без тебя качается медленнее";
			default -> en ? "will not get far ahead of you" : "далеко вперёд без тебя не уйдёт";
		};
	}

	private static String row(String text, String label, String bypass)
	{
		return PhantomBoardRows.row(text(text), PhantomBoardRows.small(label, bypass, 90), 100);
	}

	private static String clock(long at)
	{
		return Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(CLOCK);
	}
}
