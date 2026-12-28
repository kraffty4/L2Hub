// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import org.l2jmobius.gameserver.cache.HtmCache;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;
import org.l2jmobius.gameserver.handler.IParseBoardHandler;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravan.View;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;
import org.l2jmobius.gameserver.network.serverpackets.RadarControl;

/** Караван ({@link PhantomCaravan}) для живого: доска {@code _bbshubcaravan}, {@code .caravan} и окно у возницы. Решает караван, здесь только показ. */
final class PhantomCaravanCommand implements IParseBoardHandler, IVoicedCommandHandler
{
	static final String COMMAND = "_bbshubcaravan";
	private static final String VOICED = "caravan";
	private static final String NAVIGATION_PATH = "data/html/CommunityBoard/Custom/navigation.html";
	private static final PhantomCaravanCommand INSTANCE = new PhantomCaravanCommand();

	private PhantomCaravanCommand()
	{
	}

	static void register()
	{
		if (VoicedCommandHandler.getInstance().getHandler(VOICED) == null)
		{
			CommunityBoardHandler.getInstance().registerHandler(INSTANCE);
			VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
		}
	}

	/** Доска ({@code command} — вся строка кнопки). */
	@Override
	public boolean onCommand(String command, Player player)
	{
		if (!PhantomNear.isHuman(player))
		{
			return false;
		}
		final String[] args = command.strip().split("\\s+");
		final String body = body(player, args.length > 1 ? args[1] : "", "bypass " + COMMAND);
		final String tabs = PhantomBoard.wrap(player, command, tr("Караван"), body);
		if (tabs != null)
		{
			CommunityBoardHandler.separateAndSend(tabs, player);
			return true;
		}
		final String navigation = HtmCache.getInstance().getHtm(player, NAVIGATION_PATH);
		CommunityBoardHandler.separateAndSend("<html><body><table width=700><tr><td height=10></td></tr></table><table width=20><tr><td valign=top>" + (navigation != null ? navigation : "") + "</td><td valign=top><center>" //
			+ "<table border=0 cellpadding=0 cellspacing=0 width=555 background=\"L2UI_CT1.Windows_DF_TooltipBG\"><tr><td height=15></td></tr><tr><td align=center><font name=\"hs12\" color=\"CDB67F\">" + tr("Караван") + "</font></td></tr>" //
			+ "<tr><td height=10></td></tr><tr><td align=center>" + body + "</td></tr><tr><td height=15></td></tr></table></center></td></tr></table></body></html>", player);
		return true;
	}

	/** {@code .caravan}, {@code .caravan guard}, {@code rob}, {@code leave}, {@code where} */
	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if (!PhantomNear.isHuman(player))
		{
			return false;
		}
		show(player, params == null ? "" : params.strip());
		return true;
	}

	@Override
	public String[] getCommandList()
	{
		return new String[]
		{
			COMMAND,
			VOICED
		};
	}

	static void show(Player player, String action)
	{
		player.sendPacket(new NpcHtmlMessage("<html><body><center><font color=\"LEVEL\">" + tr("Караван") + "</font><br>" + body(player, action, "bypass voice ." + VOICED) + "</center></body></html>"));
	}

	private static String body(Player player, String action, String prefix)
	{
		final StringBuilder sb = new StringBuilder(2048);
		final View before = PhantomCaravan.getInstance().view(player, System.currentTimeMillis());
		if (action.equals("where") && (before != null))
		{
			player.sendPacket(new RadarControl(0, 1, before.x(), before.y(), before.z()));
			sb.append("<font color=\"LEVEL\">").append(tr("Метка с возницей — на карте.")).append("</font><br>");
		}
		else if (!action.isEmpty())
		{
			final String answer = PhantomCaravan.getInstance().ask(player, action);
			if (answer != null)
			{
				sb.append("<font color=\"LEVEL\">").append(answer).append("</font><br>");
			}
		}
		final View view = PhantomCaravan.getInstance().view(player, System.currentTimeMillis());
		if (view == null)
		{
			return sb.append(tr("Каравана сейчас нет. Когда соберётся, возница объявит в торговом чате.")).append("<br>").append(button(tr("Обновить"), prefix, "")).toString();
		}
		sb.append(String.format(tr("Из %s в %s, возница %s"), view.from(), view.to(), view.driver())).append("<br1>");
		sb.append(view.road() ? String.format(tr("В пути, пройдено %d%%."), view.percent()) : String.format(tr("Выходит через %d мин."), Math.max(1, Math.round(view.left() / 60000.0)))).append("<br1>");
		sb.append(tr("Охраны: ")).append(view.guards()).append("<br1>").append(tr("Груз: ")).append(String.join(", ", view.cargo())).append("<br>");
		sb.append("<font color=\"808080\">").append(tr("Охране — доля прибыли, если дойдёт и ты был рядом не меньше половины пути. Грабителям — часть груза, если возьмут возницу. Больше, чем за обычную охоту за то же время, не выйдет.")).append("</font><br>");
		if (view.guard() == null)
		{
			if (!view.road())
			{
				sb.append(button(tr("Пойду в охрану"), prefix, " guard"));
			}
			sb.append(button(tr("Хочу ограбить"), prefix, " rob"));
		}
		else
		{
			sb.append(tr(view.guard() ? "Ты в охране." : "Ты среди грабителей.")).append("<br1>").append(button(tr("Отказаться"), prefix, " leave"));
		}
		return sb.append(button(tr("Где возница"), prefix, " where")).append(button(tr("Обновить"), prefix, "")).toString();
	}

	private static String button(String label, String prefix, String args)
	{
		return "<button value=\"" + label + "\" action=\"" + prefix + args + "\" width=150 height=22 back=\"" + PhantomCompat.WIDE_BUTTON_BACK + "\" fore=\"" + PhantomCompat.WIDE_BUTTON_FORE + "\"><br1>";
	}
}
