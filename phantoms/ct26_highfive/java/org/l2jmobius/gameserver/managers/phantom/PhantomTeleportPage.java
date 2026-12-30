// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Link;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Page;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Section;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Stop;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportBook.Turn;

/** Содержимое страницы телепорта в рамке High Five. */
public final class PhantomTeleportPage
{
	private PhantomTeleportPage()
	{
	}

	private static String button(Link link, int width)
	{
		if (link.command().isEmpty())
		{
			return PhantomBoardSheet.gray(PhantomBoardSheet.clean(link.name()).replace(" ", "&nbsp;"));
		}
		return PhantomBoardSheet.small(PhantomBoardSheet.clean(link.name()), link.command(), width);
	}

	private static String row(Stop stop)
	{
		final String name = PhantomTeleportFrame.place(PhantomBoardSheet.clean(stop.place()));
		if (stop.levels().isEmpty())
		{
			return PhantomBoardSheet.deed(name, button(stop.travel(), 212), 212);
		}
		return PhantomBoardSheet.row(PhantomBoardSheet.text(267, name), PhantomBoardSheet.text(58, stop.levels()),
			PhantomBoardSheet.text(77, PhantomBoardSheet.gray(stop.population().replace(" ", "&nbsp;"))), PhantomBoardSheet.act(103, button(stop.travel(), 98)));
	}

	public static String render(Page page)
	{
		final StringBuilder html = new StringBuilder(4096);
		for (Section group : page.sections())
		{
			final StringBuilder content = new StringBuilder();
			if (!group.note().isEmpty())
			{
				content.append(PhantomBoardSheet.deed(PhantomBoardSheet.gray(group.note().replace(" ", "&nbsp;")), "", 0));
			}
			if (!group.choices().isEmpty())
			{
				final List<String> choices = new ArrayList<>();
				for (Link link : group.choices())
				{
					choices.add(button(link, PhantomBoardSheet.width(group.columns())));
				}
				content.append(PhantomBoardSheet.grid(choices, group.columns()));
			}
			if (!group.stops().isEmpty())
			{
				final List<String> rows = new ArrayList<>();
				for (Stop stop : group.stops())
				{
					rows.add(row(stop));
				}
				content.append(PhantomBoardSheet.list(rows));
			}
			final Turn turn = page.turn();
			if (turn != null)
			{
				content.append(PhantomBoardSheet.pager(turn.page(), turn.pages(), turn.prefix() + " " + (turn.page() - 1), turn.prefix() + " " + (turn.page() + 1)));
			}
			html.append(PhantomBoardSheet.card(group.heading().replace(" ", "&nbsp;"), content.toString()));
		}
		if (!page.bottom().isEmpty())
		{
			html.append(PhantomBoardSheet.buttons(page.bottom().stream().map(link -> button(link, 165)).toArray(String[]::new)));
		}
		return html.toString();
	}
}
