// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Meeting;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Tradition;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/**
 * L2Hub: окно «Чем заняться сегодня» (docs/PHANTOMS.md, раздел 4.229; ключ {@code HunterMeetings}) — {@code .today} и кнопка в разделе «Пешки» доски Alt+B.<br>
 * Свои встречи с пешками, сегодняшние традиции жителей с кнопкой «Приду», вечера конст и ссылки на рейд и ивенты. {@code cancel <пешка>}, {@code go <номер>}, {@code no <номер>}.
 */
final class PhantomTodayCommand implements IVoicedCommandHandler
{
	private static final String COMMAND = "today";
	private static final PhantomTodayCommand INSTANCE = new PhantomTodayCommand();
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
	/** Окно NpcHtml длинным не бывает. */
	private static final int ROWS = 8;

	static void register()
	{
		if (VoicedCommandHandler.getInstance().getHandler(COMMAND) == null)
		{
			VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
		}
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if ((player == null) || !player.isOnline() || !PhantomNear.getInstance().isLive(player))
		{
			return false;
		}
		if (!PhantomMeetings.enabled())
		{
			player.sendMessage(tr("Встречи выключены."));
			return true;
		}
		final long now = System.currentTimeMillis();
		final String[] arg = (params == null ? "" : params.strip()).split("\\s+");
		final String what = arg.length > 1 ? arg[1] : "";
		final String note = switch (arg[0])
		{
			case "cancel" -> PhantomMeetings.getInstance().cancel(what, player) ? tr("Встреча отменена, без обид.") : tr("Такой встречи уже нет.");
			case "go", "no" -> !what.matches("\\d{1,9}") || !PhantomTraditions.getInstance().visit(Integer.parseInt(what), player, arg[0].equals("go"), now) ? tr("Сегодня этого уже нет.") : arg[0].equals("go") ? tr("Тебя ждут. Организатор позовёт, когда начнут.") : tr("Хорошо, в другой раз.");
			default -> "";
		};
		player.sendPacket(new NpcHtmlMessage("<html><body><center><font color=\"LEVEL\">" + tr("Чем заняться сегодня") + "</font></center><br>" + (note.isEmpty() ? "" : "<font color=\"LEVEL\">" + note + "</font><br>") + page(player, now) + "</body></html>"));
		return true;
	}

	private static String page(Player player, long now)
	{
		final StringBuilder html = new StringBuilder(2048);
		title(html, tr("Твои встречи"));
		final List<Map.Entry<String, Meeting>> mine = PhantomMeetings.getInstance().mine(player);
		for (Map.Entry<String, Meeting> entry : mine.subList(0, Math.min(ROWS, mine.size())))
		{
			html.append("<font color=\"00FF99\">").append(entry.getKey()).append("</font>: ").append(PhantomMeetings.when(entry.getValue())).append(", ").append(entry.getValue().place).append(' ').append(link(tr("Отменить"), "voice .today cancel " + entry.getKey())).append("<br>");
		}
		if (mine.isEmpty())
		{
			html.append(tr("Пока ни одной. Скажи пешке: «давай завтра в восемь у Гирана».")).append("<br>");
		}

		title(html, tr("У жителей"));
		int rows = 0;
		for (Tradition tradition : PhantomTraditions.getInstance().today(now))
		{
			if (++rows > ROWS)
			{
				break;
			}
			final boolean comes = PhantomTraditions.getInstance().visits(tradition.id(), player);
			html.append(clock(tradition.next())).append(" — ").append(PhantomTraditionModel.title(tradition.kind(), PhantomSpeech.en())).append(", ").append(tradition.place()).append(". ").append(tr("Собирает ")).append(tradition.name()).append(". ").append(comes ? link(tr("Не приду"), "voice .today no " + tradition.id()) : link(tr("Приду"), "voice .today go " + tradition.id())).append("<br>");
		}
		if (PhantomConsta.enabled())
		{
			final Consta own = PhantomConsta.getInstance().of(player);
			for (Consta consta : PhantomConsta.getInstance().all())
			{
				final long at = PhantomConsta.nextAt(consta, now);
				if ((rows >= ROWS) || (at == 0) || !Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().equals(LocalDate.now()) || ((consta != own) && ((own != null) || (PhantomConsta.freeLive(consta) == 0))))
				{
					continue;
				}
				rows++;
				html.append(clock(at)).append(" — ").append(consta == own ? tr("вечер твоей консты") : tr("вечер консты, есть место")).append(", ").append(consta.leader).append(". ").append(link(tr("Подробнее"), "voice .consta show " + consta.id)).append("<br>");
			}
		}
		if (rows == 0)
		{
			html.append(tr("Сегодня никто ничего не собирает.")).append("<br>");
		}

		if (PhantomHuntersConfig.HUNTER_RAIDS)
		{
			html.append(link(tr("Рейд пешек"), "voice .raid")).append("<br>");
		}
		if (PhantomHuntersConfig.HUNTER_PVP_EVENTS)
		{
			html.append(link(tr("Ивенты и запись"), "_bbshubevents")).append("<br>");
		}
		return html.toString();
	}

	private static void title(StringBuilder html, String text)
	{
		html.append("<font color=\"LEVEL\">").append(text).append("</font><br1>");
	}

	private static String clock(long at)
	{
		return Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(CLOCK);
	}

	private static String link(String label, String action)
	{
		return "<a action=\"bypass " + action + "\">" + label + "</a>";
	}

	@Override
	public String[] getCommandList()
	{
		return new String[]
		{
			COMMAND
		};
	}
}
