// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.util.List;

import org.l2jmobius.gameserver.cache.HtmCache;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;
import org.l2jmobius.gameserver.handler.IParseBoardHandler;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomBounty.Wanted;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;

/**
 * Страница «Награды за голову» доски Alt+B и команда {@code .bounty} ({@link PhantomBounty}).
 * {@code _bbshubbounty} — список, {@code _bbshubbounty on <номер>} — взнос, {@code _bbshubbounty add <номер> <сумма>} — внести. Номер и сумму проверяет касса, а не страница.
 */
final class PhantomBountyBoard implements IParseBoardHandler, IVoicedCommandHandler
{
	static final String COMMAND = "_bbshubbounty";
	private static final String VOICED = "bounty";
	private static final String NAVIGATION_PATH = "data/html/CommunityBoard/Custom/navigation.html";
	private static final int ROWS = 10;
	private static final PhantomBountyBoard INSTANCE = new PhantomBountyBoard();

	private PhantomBountyBoard()
	{
	}

	static void register()
	{
		CommunityBoardHandler.getInstance().registerHandler(INSTANCE);
		VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
	}

	/** Доска ({@code command} — вся строка кнопки). */
	@Override
	public boolean onCommand(String command, Player player)
	{
		show(player, command.strip().split("\\s+"));
		return true;
	}

	/** {@code .bounty} */
	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		show(player, new String[]
		{
			COMMAND
		});
		return true;
	}

	/** Один список на оба обработчика: доска ищет по началу команды, чат — по точному имени. */
	@Override
	public String[] getCommandList()
	{
		return new String[]
		{
			COMMAND,
			VOICED
		};
	}

	private static void show(Player player, String[] args)
	{
		if (PhantomManager.getInstance().isPhantom(player))
		{
			return;
		}
		final StringBuilder sb = new StringBuilder(8192);
		if (!PhantomBounty.enabled())
		{
			sb.append(tr("Награды за голову выключены."));
		}
		else
		{
			final int target = args.length > 2 ? (int) number(args[2]) : 0;
			String answer = null;
			if ((args.length > 1) && args[1].equals("add"))
			{
				answer = PhantomBounty.getInstance().offer(player, target, args.length > 3 ? number(String.join("", List.of(args).subList(3, args.length)).replaceAll("[.,_]", "")) : 0);
				if (answer == null)
				{
					answer = tr("Взнос принят, ответ придёт в чат.");
				}
			}
			if (answer != null)
			{
				sb.append("<font color=\"LEVEL\">").append(answer).append("</font><br>");
			}
			final Wanted wanted = (args.length > 1) && args[1].equals("on") ? PhantomBounty.getInstance().wanted(target) : null;
			sb.append(wanted != null ? form(wanted) : list());
		}
		final String tabs = PhantomBoard.wrap(player, String.join(" ", args), tr("Награды за голову"), sb.toString());
		CommunityBoardHandler.separateAndSend(tabs != null ? tabs : page(player, sb.toString()), player);
	}

	private static String form(Wanted wanted)
	{
		return "<font color=\"LEVEL\">" + wanted.name() + "</font><br>" + tr("Сколько аден внести:") + "<br1><edit var=\"adena\" width=150 height=15><br>" + button(tr("Внести"), " add " + wanted.id() + " $adena", 120) + "<br>" //
			+ "<font color=\"808080\">" + tr("Адена спишется сразу. Никто не заберёт награду в срок — взнос вернётся тебе, даже если ты был вне игры.") + "</font><br>" + button(tr("К списку"), "", 120);
	}

	private static String list()
	{
		final int w = PhantomCompat.BOARD_WIDTH;
		final long now = System.currentTimeMillis();
		final List<Deal> rewards = PhantomBounty.getInstance().rewards();
		final StringBuilder sb = new StringBuilder(8192);
		sb.append("<table width=").append(w).append("><tr><td><font color=\"B09878\">").append(tr("Награду получает тот, чей удар добил ПК, пока тот с кармой; в пати — поровну все, кто рядом. За себя, своих и дважды за неделю за одну голову не платят.")).append("</font></td></tr></table><br>");
		sb.append(row(w, tr("Кто"), tr("Награда"), tr("Скинулись"), tr("Осталось"), ""));
		for (Deal deal : rewards.subList(0, Math.min(ROWS, rewards.size())))
		{
			sb.append(row(w, "<font color=\"FF6060\">" + deal.name() + "</font>" + seen(deal.subject(), now), String.format("%,d", deal.total()).replace('\u00a0', ' '), String.valueOf(deal.payers().size()), left(deal.expires() - now), button(tr("Добавить"), " on " + deal.subject(), 80)));
		}
		if (rewards.isEmpty())
		{
			sb.append("<font color=\"808080\">").append(tr("Сейчас ни за кого не платят.")).append("</font><br>");
		}
		final List<Wanted> wanted = PhantomBounty.getInstance().wanted();
		if (!wanted.isEmpty())
		{
			sb.append("<br><font color=\"LEVEL\">").append(tr("В розыске, награды ещё нет")).append("</font><br1>");
			for (Wanted one : wanted.subList(0, Math.min(ROWS, wanted.size())))
			{
				sb.append(row(w, one.name() + seen(one.id(), now), tr("убийств: ") + one.kills(), "", "", button(tr("Назначить"), " on " + one.id(), 80)));
			}
		}
		return sb.append("<br>").append(button(tr("Обновить"), "", 120)).toString();
	}

	/** Где его видели за последний час. */
	private static String seen(int id, long now)
	{
		final PhantomPkOutcry.Trace trace = PhantomPkOutcry.getInstance().trace(id, now);
		return trace == null ? "" : "<br1><font color=\"808080\">" + String.format(tr("видели: %s, %s мин назад"), PhantomText.spotName(trace.spot()), Math.max(1, (now - trace.at()) / 60000)) + "</font>";
	}

	private static String row(int width, String... cells)
	{
		final int[] shares = { 28, 24, 14, 16, 18 };
		final StringBuilder sb = new StringBuilder("<table width=" + width + "><tr>");
		for (int i = 0; i < cells.length; i++)
		{
			sb.append("<td width=").append((width * shares[i]) / 100).append('>').append(cells[i]).append("</td>");
		}
		return sb.append("</tr></table>").toString();
	}

	private static String left(long millis)
	{
		final long hours = Math.max(0, millis) / 3600000;
		return hours >= 24 ? (hours / 24) + tr(" дн.") : hours > 0 ? hours + tr(" ч") : tr("меньше часа");
	}

	static String button(String label, String args, int width)
	{
		final boolean wide = width > 90;
		return "<button value=\"" + label + "\" action=\"bypass " + COMMAND + args + "\" width=" + width + " height=22 back=\"" + (wide ? PhantomCompat.WIDE_BUTTON_BACK : PhantomCompat.BUTTON_BACK) + "\" fore=\"" + (wide ? PhantomCompat.WIDE_BUTTON_FORE : PhantomCompat.BUTTON_FORE) + "\">";
	}

	/** Поле ввода: «50 000» и «50000» — одно и то же, буквы и минус — ноль. */
	private static long number(String text)
	{
		try
		{
			return Math.max(0, Long.parseLong(text));
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	private static String page(Player player, String content)
	{
		final String navigation = HtmCache.getInstance().getHtm(player, NAVIGATION_PATH);
		return "<html><body><table width=700><tr><td height=10></td></tr></table><table width=20><tr><td valign=top>" + (navigation != null ? navigation : "") + "</td><td valign=top><center>" //
			+ "<table border=0 cellpadding=0 cellspacing=0 width=555 background=\"L2UI_CT1.Windows_DF_TooltipBG\"><tr><td height=15></td></tr><tr><td align=center><font name=\"hs12\" color=\"CDB67F\">" + tr("Награды за голову") + "</font></td></tr>" //
			+ "<tr><td height=10></td></tr><tr><td align=center>" + content + "</td></tr><tr><td height=15></td></tr></table></center></td></tr></table></body></html>";
	}
}
