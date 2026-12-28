// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;
import org.l2jmobius.gameserver.network.serverpackets.RadarControl;
import org.l2jmobius.gameserver.network.serverpackets.ShowMiniMap;

/** L2Hub: общее у земель, клана, почты и друзей на доске Alt+B (docs/BOARD.md): строки, листание, даты и «свободен ли ты сейчас». */
final class PhantomBoardKit
{
	private static final DateTimeFormatter DAY_RU = DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.of("ru"));
	private static final DateTimeFormatter DAY_EN = DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.ENGLISH);
	/** Просьбы с доски — не чаще: двойной щелчок не зовёт дважды. */
	private static final long GAP = 2000;
	private static final Map<Player, Long> ASKED = new WeakHashMap<>();

	private PhantomBoardKit()
	{
	}

	static String t(String ru, String en)
	{
		return PhantomSpeech.en() ? en : ru;
	}

	/**
	 * Показать страницу после действия под её собственной командой: в закладки и в подсветку меню попадает страница, а не нажатая кнопка.
	 * @return {@code null}: страница уже ушла
	 */
	static String show(Player player, Tab tab, String page, String content)
	{
		PhantomBoard.show(player, PhantomBoard.COMMAND + " " + page, content);
		return null;
	}

	/** Итог действия одной строкой под заголовком. */
	static String said(String text)
	{
		return (text == null) || text.isEmpty() ? "" : "<table width=" + PhantomBoard.INNER + "><tr><td>" + PhantomBoard.color(PhantomBoard.HOT, text) + "</td></tr><tr><td height=4></td></tr></table>";
	}

	/** Чужое имя или название: чистое и не длиннее {@code most}. */
	static String name(String text, int most)
	{
		return PhantomBoard.clean(PhantomBoardPick.cut(text, most));
	}

	/** Кнопка в строке таблицы: ниже обычной. */
	static String small(String label, String page, int width)
	{
		return "<button value=\"" + label + "\" action=\"bypass " + page + "\" width=" + width + " height=21 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">";
	}

	static String td(int width, String content)
	{
		return "<td width=" + width + ">" + content + "</td>";
	}

	static String row(String... cells)
	{
		return "<tr>" + String.join("", cells) + "</tr>";
	}

	static String table(int width, String rows)
	{
		return "<table width=" + width + " cellpadding=1 cellspacing=0>" + rows + "</table>";
	}

	/** Кнопки в ряд по середине страницы. */
	static String center(String... buttons)
	{
		final StringBuilder sb = new StringBuilder("<table width=" + PhantomBoard.INNER + "><tr><td align=center><table cellpadding=5 cellspacing=0><tr>");
		for (String button : buttons)
		{
			if (!button.isEmpty())
			{
				sb.append("<td>").append(button).append("</td>");
			}
		}
		return sb.append("</tr></table></td></tr></table>").toString();
	}

	/** Листание; одна страница — ничего. {@code page} дописывается к команде. */
	static String pager(int page, int count, int size, String command)
	{
		final int pages = PhantomBoardPick.pages(count, size);
		if (pages < 2)
		{
			return "";
		}
		return table(505, row(td(169, page > 0 ? small(t("Назад", "Back"), command + " " + (page - 1), 80) : ""), "<td width=167 align=center>" + PhantomBoard.note((page + 1) + " / " + pages) + "</td>", "<td width=169 align=right>" + ((page + 1) < pages ? small(t("Дальше", "Next"), command + " " + (page + 1), 80) : "") + "</td>"));
	}

	/** «3 января, 16:00». */
	static String day(long at)
	{
		final ZonedDateTime time = Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault());
		return (PhantomSpeech.en() ? DAY_EN : DAY_RU).format(time);
	}

	static String money(long amount)
	{
		return String.format(Locale.ROOT, "%,d", amount).replace(',', ' ');
	}

	static int number(String[] args, int index)
	{
		try
		{
			return args.length > index ? Math.max(0, Integer.parseInt(args[index])) : 0;
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	static String word(String[] args, int index)
	{
		return args.length > index ? args[index].toLowerCase(Locale.ROOT) : "";
	}

	/** Те же запреты, что у остальной доски (L2HubBoard.canUse). @return почему сейчас нельзя; {@code null} — свободен */
	static String busy(Player player)
	{
		if (CommunityBoardConfig.COMMUNITYBOARD_KARMA_DISABLED && (player.getKarma() > 0))
		{
			return t("С кармой доской пользоваться нельзя.", "You cannot use the board with karma.");
		}
		if (CommunityBoardConfig.COMMUNITYBOARD_COMBAT_DISABLED && (player.isCastingNow() || player.isInCombat() || player.isInDuel() || player.isInOlympiadMode() || player.isInsideZone(ZoneId.SIEGE) || player.isInsideZone(ZoneId.PVP) || (player.getPvpFlag() > 0) || player.isAlikeDead() || player.isOnEvent() || player.isInStoreMode()))
		{
			return t("Сейчас нельзя: идёт бой, ивент или открыта лавка.", "Not now: you are in a fight, in an event or running a store.");
		}
		if (CommunityBoardConfig.COMMUNITYBOARD_PEACE_ONLY && !player.isInsideZone(ZoneId.PEACE))
		{
			return t("Доской можно пользоваться только в мирной зоне.", "The board works only in a peace zone.");
		}
		return null;
	}

	/** {@link #busy} и защита от двойного щелчка: для просьб к другим. */
	static String waits(Player player)
	{
		final String busy = busy(player);
		if (busy != null)
		{
			return busy;
		}
		final long now = System.currentTimeMillis();
		synchronized (ASKED)
		{
			if (now < (ASKED.getOrDefault(player, 0L) + GAP))
			{
				return t("Не так быстро: прошлая просьба ещё в пути.", "Not so fast: your last request is still on its way.");
			}
			ASKED.put(player, now);
		}
		return null;
	}

	/** Метка на карте мира, как у рейд-боссов и лавок. */
	static void mark(Player player, int x, int y, int z)
	{
		player.sendPacket(new ShowMiniMap(-1));
		ThreadPool.schedule(() ->
		{
			player.getRadar().addMarker(x, y, z);
			player.sendPacket(new RadarControl(0, 2, x, y, z));
		}, 500);
	}
}
