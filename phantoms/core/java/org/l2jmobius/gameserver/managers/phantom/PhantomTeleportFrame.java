// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/** Рамка телепорта без вкладок. В старой таблице шириной 20 меню и правая часть попадают друг на друга. */
public final class PhantomTeleportFrame
{
	private PhantomTeleportFrame()
	{
	}

	// В узкой колонке 255 точек. «Жук Шахт · Мифриловый Рудник, восточный вход»
	// при автоматическом переносе попадает на уровень. Переносим по смысловой границе.
	static String place(String label)
	{
		final StringBuilder name = new StringBuilder();
		int line = 0;
		for (String part : label.split(" · "))
		{
			if (line > 0)
			{
				if ((line + 3 + part.length()) > 37)
				{
					name.append("<br1>");
					line = 0;
				}
				else
				{
					name.append(" · ");
					line += 3;
				}
			}
			name.append(together(part));
			line += part.length();
		}
		return name.toString();
	}

	private static String together(String part)
	{
		return part.length() <= 35 ? part.replace(" ", "&nbsp;") : part;
	}

	public static String render(String navigation, String title, String content, boolean interlude)
	{
		final int menu = interlude ? 120 : 200;
		final int pane = interlude ? 500 : 555;
		String links = navigation == null ? "" : navigation;
		// В Interlude кнопки CH3. Для CT1 заменяем только фоны без изображения при наведении.
		if (!interlude)
		{
			links = links.replaceAll("L2UI_CT1\\.(?:OlympiadWnd_DF_Fight[13]None|HtmlWnd_DF_(?:Area|Campaign|Level))", "L2UI_CT1.Button_DF");
		}
		links = links.replaceAll("<td height=([0-9]+)></td>", "<td><img src=\"L2UI.SquareBlank\" width=1 height=$1></td>");
		return "<html><body><table width=" + (menu + pane) + " cellpadding=0 cellspacing=0><tr><td width=" + menu + " valign=top>" + links
			+ "</td><td width=" + pane + " valign=top><table width=" + pane + " cellpadding=0 cellspacing=0" + (interlude ? "" : " background=\"L2UI_CT1.Windows_DF_TooltipBG\"") + ">"
			+ "<tr><td><img src=\"L2UI.SquareBlank\" width=1 height=10></td></tr>"
			+ "<tr><td align=center><font name=\"hs12\" color=CDB67F>" + title + "</font></td></tr>"
			+ "<tr><td><img src=\"L2UI.SquareBlank\" width=1 height=8></td></tr>"
			+ "<tr><td align=center>" + content + "</td></tr></table></td></tr></table></body></html>";
	}
}
