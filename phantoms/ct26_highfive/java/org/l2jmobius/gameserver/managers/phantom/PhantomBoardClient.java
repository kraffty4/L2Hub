// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L2Hub: как доску рисует настоящий клиент High Five (docs/BOARD.md, «Чего клиент не умеет»). Правила сняты со скриншотов автора 2026-12-26:
 * до них страницы проверяли в браузере, и он показывал то, чего в игре нет. {@link #fit} чинит разметку перед отправкой, новые страницы пишут сразу так.
 */
final class PhantomBoardClient
{
	/** Пустая ячейка с высотой в клиенте схлопывается в ноль: отступ держит только картинка. */
	private static final Pattern EMPTY = Pattern.compile("<td([^>]*?)\\bheight=(\\d+)([^>]*)></td>");
	private static final Pattern WIDTH = Pattern.compile("\\bwidth=(\\d+)");
	/** Цвет внутри ссылки: такая ссылка рисуется с начала строки, поверх текста. Цвет снаружи — на своём месте. */
	private static final Pattern PAINTED = Pattern.compile("<a ([^>]*)><font color=\"?(\\w+)\"?>([^<]*)</font></a>");
	/** Пробел перед ссылкой клиент съедает. */
	private static final Pattern GLUED = Pattern.compile("(?<=[^\\s>]|</font>|</a>) (?=(?:<font [^>]*>)?<a )");
	/** Ширину столбца с текстом клиент считает подсказкой и сжимает его под соседа; fixwidth — держит. */
	private static final Pattern LOOSE = Pattern.compile("<td([^>]*?) width=(\\d+)([^>]*)>(?!<(?:table|img|button|edit)|</td>)");

	private PhantomBoardClient()
	{
	}

	static String blank(int width, int height)
	{
		return "<img src=\"L2UI.SquareBlank\" width=" + width + " height=" + height + ">";
	}

	/**
	 * Отметка выбранного: золотая полоска слева от пункта меню или под открытой вкладкой, а кнопка остаётся обычной. Нажатой её рисовать нельзя: под мышью клиент сам берёт картинку с «_Over» на конце имени —
	 * у одной нажатой её нет, и кнопка чернела, у Button_DF_Down под этим именем лежит стрелка прокрутки. Плашка вложенной таблицей схлопнулась и осталась без фона. Полоска — ячейка с фоном,
	 * размер держит картинка, как у полосы опыта; у невыбранного ячейка пустая, чтобы страница не росла.
	 */
	static String mark(boolean chosen, int width, int height)
	{
		return chosen ? "<td width=" + width + " height=" + height + " bgcolor=D8B060>" + blank(width, height) + "</td>" : "<td width=" + width + "></td>";
	}

	static String fit(String html)
	{
		final Matcher empty = EMPTY.matcher(html);
		final StringBuilder sb = new StringBuilder(html.length() + 1024);
		while (empty.find())
		{
			final Matcher width = WIDTH.matcher(empty.group());
			empty.appendReplacement(sb, Matcher.quoteReplacement("<td" + empty.group(1) + "height=" + empty.group(2) + empty.group(3) + ">" + blank(width.find() ? Integer.parseInt(width.group(1)) : 1, Integer.parseInt(empty.group(2))) + "</td>"));
		}
		String out = empty.appendTail(sb).toString();
		out = PAINTED.matcher(out).replaceAll("<font color=\"$2\"><a $1>$3</a></font>");
		out = GLUED.matcher(out).replaceAll("&nbsp;");
		return LOOSE.matcher(out).replaceAll("<td$1 fixwidth=$2$3>");
	}
}
