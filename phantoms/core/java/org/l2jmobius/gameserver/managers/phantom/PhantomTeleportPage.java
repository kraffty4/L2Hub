// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Link;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Page;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Section;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Stop;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Turn;

/** Прежняя рамка доски. В Interlude у неё 500 точек и свои текстуры кнопок, в остальных хрониках 555. */
public final class PhantomTeleportPage
{
	@FunctionalInterface
	public interface Button
	{
		String draw(String label, String command, int width);
	}

	private static final String TABLE = "<table width=480 cellpadding=0 cellspacing=0>";

	private PhantomTeleportPage()
	{
	}

	private static String clean(String text)
	{
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "'");
	}

	private static String gap(int height)
	{
		return "<tr><td><img src=\"L2UI.SquareBlank\" width=1 height=" + height + "></td></tr>";
	}

	private static String choices(List<Link> links, int columns, Button button)
	{
		final StringBuilder html = new StringBuilder();
		final int width = 480 / columns;
		for (int i = 0; i < links.size(); i++)
		{
			if ((i % columns) == 0)
			{
				html.append(gap(8)).append("<tr><td>").append(TABLE).append("<tr>");
			}
			final Link link = links.get(i);
			final String label = clean(link.name());
			final String cell = link.command().isEmpty() ? "<font color=AAAAAA>" + label.replace(" ", "&nbsp;") + "</font>" : button.draw(label, link.command(), width - 8);
			html.append("<td width=").append(width).append(" align=center>").append(cell).append("</td>");
			if (((i % columns) == (columns - 1)) || (i == (links.size() - 1)))
			{
				html.append("</tr></table></td></tr>");
			}
		}
		return html.toString();
	}

	private static String row(Stop stop, Button button)
	{
		final Link link = stop.travel();
		final boolean town = stop.levels().isEmpty();
		final StringBuilder html = new StringBuilder(TABLE).append("<tr><td fixwidth=").append(town ? 262 : 255).append(">").append(PhantomTeleportFrame.place(clean(stop.place()))).append("</td>");
		if (!town)
		{
			html.append("<td fixwidth=55>").append(stop.levels()).append("</td><td fixwidth=72><font color=AAAAAA>").append(stop.population().replace(" ", "&nbsp;")).append("</font></td>");
		}
		return html.append("<td align=right>").append(button.draw(clean(link.name()), link.command(), town ? 210 : 95)).append("</td></tr></table>").toString();
	}

	public static String render(Page page, Button button, boolean en)
	{
		final StringBuilder html = new StringBuilder(TABLE);
		for (Section group : page.sections())
		{
			html.append(gap(8)).append("<tr><td align=center><font color=CDB67F>").append(group.heading().replace(" ", "&nbsp;")).append("</font></td></tr>");
			if (!group.note().isEmpty())
			{
				html.append(gap(8)).append("<tr><td align=center>").append(group.note()).append("</td></tr>");
			}
			if (!group.choices().isEmpty())
			{
				html.append(choices(group.choices(), group.columns(), button));
			}
			for (Stop stop : group.stops())
			{
				html.append(gap(6)).append("<tr><td>").append(row(stop, button)).append("</td></tr>");
			}
		}
		final Turn turn = page.turn();
		if ((turn != null) && (turn.pages() > 1))
		{
			html.append(gap(8)).append("<tr><td>").append(TABLE).append("<tr><td width=160>");
			if (turn.page() > 0)
			{
				html.append(button.draw(en ? "Back" : "Назад", turn.prefix() + " " + (turn.page() - 1), 105));
			}
			html.append("</td><td fixwidth=160 align=center>").append(turn.page() + 1).append(" / ").append(turn.pages()).append("</td><td width=160 align=right>");
			if (turn.page() + 1 < turn.pages())
			{
				html.append(button.draw(en ? "Next" : "Дальше", turn.prefix() + " " + (turn.page() + 1), 105));
			}
			html.append("</td></tr></table></td></tr>");
		}
		if (!page.bottom().isEmpty())
		{
			html.append(choices(page.bottom(), page.bottom().size(), button));
		}
		return html.append(gap(8)).append("</table>").toString();
	}
}
