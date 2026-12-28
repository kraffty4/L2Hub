// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.List;

/**
 * L2Hub: списки, сетки кнопок и листание на доске Alt+B с воздухом под настоящий клиент High Five (docs/BOARD.md, «Воздух»). Содержимое карточки — шириной {@link PhantomBoard#CARD}.
 * Открыт и прежним страницам из скриптов доски: споты, рейд-боссы, дроп, поиск вещи, недавно вместе.
 */
public final class PhantomBoardSheet
{
	public static final int CARD = PhantomBoard.CARD;
	/** Воздух между кнопками. */
	private static final int SPACE = 10;

	private PhantomBoardSheet()
	{
	}

	public static String card(String head, String content)
	{
		return PhantomBoard.box(head, content);
	}

	// ---------- Строки ----------

	/** Строки списка: между соседними — тонкая линия и воздух. */
	public static String list(Collection<String> rows)
	{
		return String.join(rule(), rows);
	}

	static String list(String... rows)
	{
		return list(List.of(rows));
	}

	/** Линия между строками: по четыре точки воздуха с каждой стороны. */
	public static String rule()
	{
		return rule(4);
	}

	/** Воздух держат пустые картинки: на прежней доске разметку никто не чинит. */
	private static String rule(int air)
	{
		final String space = "<tr><td>" + PhantomBoardClient.blank(1, air) + "</td></tr>";
		return "<table width=" + CARD + " cellpadding=0 cellspacing=0>" + space + "<tr><td>" + PhantomBoard.line(CARD) + "</td></tr>" + space + "</table>";
	}

	/** Линия потеснее: для таблиц без кнопок, шаг строки 22 точки. */
	static String thin()
	{
		return rule(3);
	}

	/** Воздух между двумя кусками одной карточки. */
	public static String gap(int height)
	{
		return "<table width=" + CARD + " cellpadding=0 cellspacing=0><tr><td>" + PhantomBoardClient.blank(1, height) + "</td></tr></table>";
	}

	/** Пометка выбранной кнопки между {@link #pressed} и рядом или сеткой; в страницу не попадает. */
	private static final String CHOSEN = "*";

	/** Одна строка списка: ячейки из {@link #text} и {@link #act}, вместе шириной {@link #CARD}. */
	public static String row(String... cells)
	{
		return "<table width=" + CARD + " cellpadding=0 cellspacing=0><tr>" + String.join("", cells) + "</tr></table>";
	}

	/** Ячейка с текстом: столбец держит ширину, какой бы длины ни было имя. */
	public static String text(int width, String text)
	{
		return text.isEmpty() ? "<td width=" + width + ">" + PhantomBoardClient.blank(width, 1) + "</td>" : "<td fixwidth=" + width + ">" + text + "</td>";
	}

	/** Ячейка с кнопкой: прижата к правому краю. Без кнопки место остаётся. */
	public static String act(int width, String button)
	{
		return "<td width=" + width + " align=right>" + (button.isEmpty() ? PhantomBoardClient.blank(width, 21) : button) + "</td>";
	}

	/** Слово на месте кнопки: строка остаётся такой же высокой, как соседние. */
	static String word(int width, String text)
	{
		return "<td fixwidth=" + (width - 1) + ">" + (text.isEmpty() ? "&nbsp;" : text) + "</td><td width=1>" + PhantomBoardClient.blank(1, 21) + "</td>";
	}

	/** Подпись столбца. */
	public static String head(int width, String text)
	{
		return text(width, text.isEmpty() ? "" : gray(text));
	}

	/** Текст слева, кнопка справа. Пустая кнопка — текст на всю ширину. */
	public static String deed(String text, String button, int width)
	{
		return button.isEmpty() ? row(text(CARD, text)) : row(text(CARD - width - SPACE, text), act(width + SPACE, button));
	}

	/** Имя — ссылкой своего цвета в своей ячейке: клиентская синяя режет глаз в каждой строке. */
	public static String name(String name, String page)
	{
		return PhantomBoard.color(PhantomBoard.HOT, PhantomBoard.link(name, page));
	}

	// ---------- Кнопки ----------

	/** Кнопка в строке списка. */
	public static String small(String label, String page, int width)
	{
		return PhantomBoardKit.small(label, page, width);
	}

	/** Кнопки в ряд по середине страницы, с воздухом между ними и под ними. */
	public static String buttons(String... buttons)
	{
		final String row = side(buttons);
		return row.isEmpty() ? "" : "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td align=center>" + row + "</td></tr></table>" + PhantomBoard.gap(10);
	}

	/** Кнопки в ряд от левого края, с воздухом между ними; выбранная ({@link #pressed}) подчёркнута. */
	static String side(String... buttons)
	{
		final StringBuilder sb = new StringBuilder();
		final StringBuilder marks = new StringBuilder();
		boolean marked = false;
		for (String button : buttons)
		{
			if (!button.isEmpty())
			{
				final String gap = sb.isEmpty() ? "" : "<td width=" + SPACE + ">" + PhantomBoardClient.blank(SPACE, 1) + "</td>";
				final boolean chosen = button.startsWith(CHOSEN);
				final int width = Integer.parseInt(wide(button));
				marked |= chosen;
				sb.append(gap).append("<td width=").append(width).append(">").append(chosen ? button.substring(CHOSEN.length()) : button).append("</td>");
				marks.append(gap).append(PhantomBoardClient.mark(chosen, width, 3));
			}
		}
		return sb.isEmpty() ? "" : "<table cellpadding=0 cellspacing=0><tr>" + sb + "</tr>" + (marked ? "<tr>" + marks + "</tr>" : "") + "</table>";
	}

	/** Выбранный фильтр: {@link #side} и {@link #grid} подчеркнут его. Зовут и скрипты датапака ({@code L2HubRecent}, патч 0765): менять подпись — искать и там. */
	public static String pressed(String button)
	{
		return CHOSEN + button;
	}

	/** Вкладки внутри страницы: открытая подчёркнута. */
	public static String tabs(String[] labels, String[] pages, int current)
	{
		final int width = ((PhantomBoard.INNER + 6) / labels.length) - 6;
		final StringBuilder sb = new StringBuilder("<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr>");
		final StringBuilder marks = new StringBuilder();
		for (int i = 0; i < labels.length; i++)
		{
			final String gap = i == 0 ? "" : "<td width=6>" + PhantomBoardClient.blank(6, 1) + "</td>";
			sb.append(gap).append("<td width=").append(width).append(">").append(PhantomBoard.button(labels[i], pages[i], width)).append("</td>");
			marks.append(gap).append(PhantomBoardClient.mark(i == current, width, 3));
		}
		return sb.append("</tr><tr>").append(marks).append("</tr></table>").append(PhantomBoard.gap(10)).toString();
	}

	/** Ширина кнопки: ячейка без неё сжалась бы под соседнюю. */
	private static String wide(String button)
	{
		final int at = button.indexOf(" width=") + 7;
		return button.substring(at, button.indexOf(' ', at));
	}

	/** Одинаковые кнопки сеткой внутри карточки: города, полосы уровней. */
	public static String grid(List<String> buttons, int columns)
	{
		final int cell = CARD / columns;
		final StringBuilder sb = new StringBuilder("<table width=" + CARD + " cellpadding=0 cellspacing=0>");
		boolean lined = false;
		for (int i = 0; i < buttons.size(); i += columns)
		{
			// Ближе четырнадцати точек ряды в клиенте касаются друг друга; три из них под выбранной занимает черта.
			sb.append(i == 0 ? "" : "<tr><td>" + PhantomBoardClient.blank(1, lined ? 11 : 14) + "</td></tr>").append("<tr>");
			final StringBuilder marks = new StringBuilder();
			boolean marked = false;
			for (int j = i; j < (i + columns); j++)
			{
				final String button = j < buttons.size() ? buttons.get(j) : PhantomBoardClient.blank(cell, 1);
				final boolean chosen = button.startsWith(CHOSEN);
				marked |= chosen;
				sb.append("<td width=").append(cell).append(" align=center>").append(chosen ? button.substring(CHOSEN.length()) : button).append("</td>");
				marks.append(PhantomBoardClient.mark(chosen, cell, 3));
			}
			sb.append("</tr>").append(marked ? "<tr>" + marks + "</tr>" : "");
			lined = marked;
		}
		return sb.append("</table>").toString();
	}

	/** Ширина кнопки, с которой {@link #grid} оставляет воздух. */
	public static int width(int columns)
	{
		return (CARD / columns) - SPACE;
	}

	/**
	 * Листание под списком; одна страница — ничего.
	 * @param page номер с нуля
	 * @param back команда назад, {@code next} — вперёд
	 */
	public static String pager(int page, int pages, String back, String next)
	{
		if (pages < 2)
		{
			return "";
		}
		final int side = 150;
		return rule() + row("<td width=" + side + ">" + (page > 0 ? small(t("Назад", "Back"), back, 90) : PhantomBoardClient.blank(side, 21)) + "</td>", "<td fixwidth=" + (CARD - (2 * side)) + " align=center>" + gray((page + 1) + t(" из ", " of ") + pages) + "</td>", act(side, (page + 1) < pages ? small(t("Дальше", "Next"), next, 90) : ""));
	}

	/** Листание, где номер страницы с нуля дописывается к команде. */
	static String pager(int page, int count, int size, String command)
	{
		return pager(page, PhantomBoardPick.pages(count, size), command + " " + (page - 1), command + " " + (page + 1));
	}

	/** Узкое содержимое по середине карточки. */
	public static String middle(String content)
	{
		return "<table width=" + CARD + " cellpadding=0 cellspacing=0><tr><td width=" + CARD + " align=center>" + content + "</td></tr></table>";
	}

	// ---------- Краски ----------

	/** Строка игроку на языке сервера. */
	public static String t(String ru, String en)
	{
		return PhantomBoardKit.t(ru, en);
	}

	public static String gray(String text)
	{
		return PhantomBoard.note(text);
	}

	public static String gold(String text)
	{
		return PhantomBoard.color(PhantomBoard.HOT, text);
	}

	public static String good(String text)
	{
		return PhantomBoard.color(PhantomBoard.GOOD, text);
	}

	/** Вторая строка в той же ячейке: пояснение под именем. */
	public static String under(String text)
	{
		return "<br1>" + gray(text);
	}

	/** «100 000». */
	public static String money(long amount)
	{
		return PhantomBoardKit.money(amount);
	}

	/** Чужой текст в разметку. */
	public static String clean(String text)
	{
		return PhantomBoard.clean(text);
	}
}
