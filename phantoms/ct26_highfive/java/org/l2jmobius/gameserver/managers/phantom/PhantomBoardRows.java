// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

/**
 * L2Hub: строки с воздухом для доски Alt+B (docs/BOARD.md, «Воздух»): текст слева, дело справа, каждый в своей ячейке. Из них собраны главная, «Мой день», закладки и прежние страницы вкладки Home: наборы,
 * «Мир сейчас», команды, ивенты и поручения x10. Эти страницы рисуют скрипты и {@code managers.world}, поэтому класс открытый. Слова приходят готовыми, на языке мира.
 */
public final class PhantomBoardRows
{
	/** Строка с кнопкой высотой 21: над и под ней остаётся по три точки. */
	static final int ROW = 27;
	/** Строка без кнопки. */
	static final int LINE = 20;

	/** Дело: надпись кнопки и команда. */
	public record Act(String label, String bypass)
	{
	}

	/**
	 * Ивент в списке.
	 * @param about когда, сколько идёт и чем платят
	 * @param state что с записью
	 * @param hot запись открыта или игрок уже записан
	 */
	public record Event(String title, String about, String state, boolean hot, List<Act> acts)
	{
	}

	/**
	 * Поручение x10.
	 * @param about что делать; переносы строк — {@code <br1>}
	 * @param state чем кончилось, вместо кнопок; пусто — ещё идёт
	 */
	public record Job(String title, int done, int goal, String about, String reward, String state, List<Act> acts)
	{
	}

	/** Набор: один на грейд. */
	public record Kit(String title, String from, String weapon, String shots, String state, List<Act> acts)
	{
	}

	private PhantomBoardRows()
	{
	}

	public static boolean on()
	{
		return PhantomBoard.on();
	}

	// ---------- Строки ----------

	/** Строка карточки. */
	static String row(String left, String right, int width)
	{
		return row(left, right, width, ROW);
	}

	/** @param width ширина правой ячейки; 0 — дела нет, текст во всю карточку */
	static String row(String left, String right, int width, int height)
	{
		return "<table width=" + PhantomBoard.CARD + " cellpadding=0 cellspacing=0><tr><td fixwidth=" + (PhantomBoard.CARD - width) + " height=" + height + ">" + left + "</td>" + (width > 0 ? "<td fixwidth=" + width + " align=right>" + right + "</td>" : "") + "</tr></table>";
	}

	static String line(String text)
	{
		return row(text, "", 0, LINE);
	}

	/** Пустая полоска внутри карточки. */
	static String space(int height)
	{
		return "<table width=" + PhantomBoard.CARD + " cellpadding=0 cellspacing=0><tr><td height=" + height + "></td></tr></table>";
	}

	/** Кнопка строки: ниже обычной. */
	static String small(String label, String bypass, int width)
	{
		return "<button value=\"" + label + "\" action=\"bypass " + plain(bypass) + "\" width=" + width + " height=21 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">";
	}

	/** Команда без «bypass»: прежние страницы передают её вместе с ним. */
	private static String plain(String bypass)
	{
		return bypass.startsWith("bypass ") ? bypass.substring(7) : bypass;
	}

	/** Кнопки в ряд, между ними восемь точек. */
	static String acts(List<Act> acts, int width)
	{
		if (acts.isEmpty())
		{
			return "";
		}
		final StringBuilder sb = new StringBuilder("<table width=" + ((acts.size() * (width + 8)) - 8) + " cellpadding=0 cellspacing=0><tr>");
		for (int i = 0; i < acts.size(); i++)
		{
			sb.append(i == 0 ? "" : "<td width=8>" + PhantomBoardClient.blank(8, 1) + "</td>").append("<td width=").append(width).append(">").append(small(acts.get(i).label(), acts.get(i).bypass(), width)).append("</td>");
		}
		return sb.append("</tr></table>").toString();
	}

	/** Кнопки столбиком. */
	private static String stack(List<Act> acts, int width)
	{
		final StringBuilder sb = new StringBuilder("<table width=" + width + " cellpadding=0 cellspacing=0>");
		for (int i = 0; i < acts.size(); i++)
		{
			sb.append(i == 0 ? "" : "<tr><td height=14></td></tr>").append("<tr><td width=").append(width).append(">").append(small(acts.get(i).label(), acts.get(i).bypass(), width)).append("</td></tr>");
		}
		return sb.append("</table>").toString();
	}

	private static String text(String text)
	{
		return PhantomBoard.color(PhantomBoard.TEXT, text);
	}

	/** Итог действия под заголовком. */
	public static String said(String text)
	{
		return text.isEmpty() ? "" : PhantomBoard.box("", PhantomBoard.color(PhantomBoard.HOT, text));
	}

	/** Сколько сделано, в процентах. */
	static int share(long done, long goal)
	{
		return goal <= 0 ? 0 : (int) Math.clamp((done * 100) / goal, 0, 100);
	}

	/** Полоса клиента: картинка поверх картинки, цвет не зависит от подложки. */
	static String gauge(int width, int percent, String name)
	{
		final int full = Math.clamp((width * (long) percent) / 100, 1, width);
		return "<table width=" + width + " cellpadding=0 cellspacing=0><tr><td background=\"L2UI_CT1.Gauges.Gauge_DF_Large_" + name + "_bg_Center\"><img src=\"L2UI_CT1.Gauges.Gauge_DF_Large_" + name + "_Center\" width=" + full + " height=17></td></tr></table>";
	}

	// ---------- Прежние страницы ----------

	/** Карточка прежней страницы. */
	public static String card(String head, String content)
	{
		return PhantomBoard.box(head, content);
	}

	/** Пояснение под заголовком страницы. */
	public static String about(String text)
	{
		return "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td>" + PhantomBoard.color(PhantomBoard.NOTE, text) + "</td></tr><tr><td height=10></td></tr></table>";
	}

	/** «Мир сейчас»: что это, пояснение под названием, справа — открыть. */
	public static String open(String label, String note, String bypass)
	{
		return row(text(label) + "<br1>" + PhantomBoard.note(note), small(PhantomSpeech.en() ? "Open" : "Открыть", bypass, 90), 100, 44);
	}

	/** Команда чата: имя, что делает, выполнить. */
	public static String command(String name, String about, String label, String bypass)
	{
		return "<table width=" + PhantomBoard.CARD + " cellpadding=0 cellspacing=0><tr><td fixwidth=125 height=" + ROW + ">" + PhantomBoard.color(PhantomBoard.GOLD, name) + "</td><td fixwidth=" + (bypass.isEmpty() ? 380 : 280) + ">" + text(about) + "</td>" + (bypass.isEmpty() ? "" : "<td fixwidth=100 align=right>" + small(label, bypass, 90) + "</td>") + "</tr></table>" + space(3);
	}

	public static String kits(List<Kit> kits)
	{
		final StringBuilder sb = new StringBuilder(4096);
		for (Kit kit : kits)
		{
			final String side = kit.state().isEmpty() ? "" : PhantomBoard.note(kit.state());
			sb.append(card(kit.title() + ", " + kit.from(), row(text(kit.weapon()) + "<br1>" + PhantomBoard.note(kit.shots()), side, side.isEmpty() ? 0 : 120, 36) + (kit.state().isEmpty() ? space(6) + acts(kit.acts(), 110) : "")));
		}
		return sb.toString();
	}

	/** Вкладки внутри страницы: открытая подчёркнута. */
	public static String tabs(List<Act> tabs, String open)
	{
		final int width = (PhantomBoard.INNER - ((tabs.size() - 1) * 8)) / tabs.size();
		final StringBuilder sb = new StringBuilder("<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr>");
		final StringBuilder marks = new StringBuilder();
		for (int i = 0; i < tabs.size(); i++)
		{
			final String gap = i == 0 ? "" : "<td width=8>" + PhantomBoardClient.blank(8, 1) + "</td>";
			sb.append(gap).append("<td width=").append(width).append(">").append(small(tabs.get(i).label(), tabs.get(i).bypass(), width)).append("</td>");
			marks.append(gap).append(PhantomBoardClient.mark(plain(tabs.get(i).bypass()).equals(plain(open)), width, 3));
		}
		return sb.append("</tr><tr>").append(marks).append("</tr><tr><td height=9></td></tr></table>").toString();
	}

	/** Кошелёк x10: две валюты со значками. */
	public static String wallet(String coins, String tokens)
	{
		return "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td width=36><img src=\"icon.etc_coins_gold_i00\" width=24 height=24></td><td fixwidth=226 height=28>" + text(coins) + "</td><td width=36><img src=\"icon.etc_event_medal_i00\" width=24 height=24></td><td fixwidth=227>" + text(tokens) + "</td></tr><tr><td height=10></td></tr></table>";
	}

	public static String events(List<Event> events)
	{
		final StringBuilder sb = new StringBuilder(6144);
		for (Event event : events)
		{
			sb.append(card(event.title(), "<table width=" + PhantomBoard.CARD + " cellpadding=0 cellspacing=0><tr><td fixwidth=375 valign=top>" + text(event.about()) + "<br1>" + PhantomBoard.color(event.hot() ? PhantomBoard.GOOD : PhantomBoard.GRAY, event.state()) + "</td><td width=130 align=right valign=top>" + stack(event.acts(), 120) + "</td></tr></table>"));
		}
		return sb.toString();
	}

	public static String job(Job job)
	{
		final boolean over = job.done() >= job.goal();
		final StringBuilder sb = new StringBuilder(1024);
		sb.append("<table width=").append(PhantomBoard.CARD).append(" cellpadding=0 cellspacing=0><tr><td width=395>").append(gauge(380, share(job.done(), job.goal()), "EXP")).append("</td><td fixwidth=110 align=right height=").append(LINE).append(">").append(over ? PhantomBoard.color(PhantomBoard.GOOD, job.done() + " / " + job.goal()) : text(job.done() + " / " + job.goal())).append("</td></tr></table>");
		sb.append(space(4)).append(row(PhantomBoard.note(job.about()), "", 0, LINE)).append(space(6));
		return card(job.title(), sb.append(row(text(job.reward()), job.state().isEmpty() ? acts(job.acts(), 106) : PhantomBoard.note(job.state()), job.state().isEmpty() ? job.acts().size() * 114 : 160)).toString());
	}

	/** Товар или услуга: значок, что это, кнопка. */
	public static String good(String icon, String title, String about, String label, String bypass)
	{
		return "<table width=" + PhantomBoard.CARD + " cellpadding=0 cellspacing=0><tr>" + (icon.isEmpty() ? "" : "<td width=44 valign=top><img src=\"" + icon + "\" width=32 height=32></td>") + "<td fixwidth=" + (icon.isEmpty() ? 395 : 351) + " valign=top>" + text(title) + "<br1>" + PhantomBoard.note(about) + "</td><td width=110 align=right>" + small(label, bypass, 100) + "</td></tr></table>" + space(12);
	}

	/** Листание: номер посередине, кнопки по краям. */
	public static String pager(int page, int pages, String command)
	{
		final boolean en = PhantomSpeech.en();
		return pages < 2 ? "" : "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td width=175>" + (page > 0 ? small(en ? "Back" : "Назад", command + (page - 1), 110) : "") + "</td><td fixwidth=175 align=center height=" + ROW + ">" + PhantomBoard.note((page + 1) + " / " + pages) + "</td><td width=175 align=right>" + ((page + 1) < pages ? small(en ? "Next" : "Дальше", command + (page + 1), 110) : "") + "</td></tr><tr><td height=8></td></tr></table>";
	}

	/** Кнопки под списком, по середине. */
	public static String foot(List<Act> acts, int width)
	{
		return "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td align=center>" + acts(acts, width) + "</td></tr><tr><td height=10></td></tr></table>";
	}

	/** Прежняя страница с таблицами: ширина прежняя, по краям — поля доски, лишние переносы сняты. */
	public static String sheet(String html)
	{
		final String body = html.strip().replaceAll("^(?:<br1?>)+|(?:<br1?>)+$", "");
		return body.isEmpty() ? "" : "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td>" + body + "</td></tr><tr><td height=12></td></tr></table>";
	}

	/**
	 * Прежняя страница сплошным текстом: в карточку с полями, без лишних переносов по краям. Таблицы шириной в прежние 520 ужимаются под поля.
	 */
	public static String article(String html)
	{
		final String body = html.strip().replaceAll("^(?:<br1?>)+|(?:<br1?>)+$", "").replaceAll("width=(?:520|510)\\b", "width=" + PhantomBoard.CARD);
		return body.isEmpty() ? "" : card("", body);
	}
}
