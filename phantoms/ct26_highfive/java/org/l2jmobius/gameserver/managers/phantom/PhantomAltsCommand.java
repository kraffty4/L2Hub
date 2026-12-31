// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.xml.ClassListData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Hero;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Leave;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Right;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Row;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Totals;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerLogin;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/**
 * L2Hub: {@code .alts} — кого из настоящих героев можно позвать, {@code .alt имя} — позвать или отпустить одного, {@code .alt} — отпустить всех; отчёт хозяину при входе (docs/PHANTOMS.md, раздел 4.198).
 */
final class PhantomAltsCommand implements IVoicedCommandHandler
{
	private static final Logger LOGGER = Logger.getLogger(PhantomAltsCommand.class.getName());
	private static final String LIST = "alts";
	private static final String CALL = "alt";
	private static final String LEAVE = "altleave";
	private static final PhantomAltsCommand INSTANCE = new PhantomAltsCommand();
	/** В окне NpcHtml больше не помещается. */
	private static final int SHOWN = 25;

	static void register()
	{
		if (VoicedCommandHandler.getInstance().getHandler(LIST) == null)
		{
			VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_PLAYER_LOGIN, (OnPlayerLogin event) -> onLogin(event.getPlayer()), INSTANCE));
		}
	}

	private static void onLogin(Player player)
	{
		final String report = PhantomAlts.takeReport(player.getObjectId());
		if (report != null)
		{
			send(player, report);
		}
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if ((player == null) || !player.isOnline() || !PhantomNear.getInstance().isLive(player))
		{
			return false;
		}
		if (!PhantomAlts.enabled())
		{
			player.sendMessage(tr("Свои герои под ИИ выключены в настройках сервера."));
			return true;
		}
		final String name = params == null ? "" : params.strip();
		if (LEAVE.equals(command))
		{
			for (Leave leave : Leave.values())
			{
				if (leave.name().equalsIgnoreCase(name))
				{
					player.sendMessage(PhantomAlts.choose(player, leave));
				}
			}
			return true;
		}
		if (LIST.equals(command))
		{
			String result = null;
			if (name.equals("save"))
			{
				result = PhantomAltsTeam.remember(player);
			}
			else if (name.equals("recall"))
			{
				PhantomAltsTeam.recall(player);
			}
			else if (name.equals("release"))
			{
				result = PhantomAlts.dismiss(player);
			}
			else if (name.startsWith("call "))
			{
				result = PhantomAltsTeam.call(player, name.substring(5));
			}
			else if (name.startsWith("dismiss "))
			{
				result = PhantomAltsTeam.dismiss(player, name.substring(8));
			}
			if (result != null)
			{
				player.sendMessage(result);
			}
			send(player, list(player));
			return true;
		}
		final Session current = name.isEmpty() ? null : PhantomAlts.called(player, name);
		final String result = name.isEmpty() ? PhantomAlts.dismiss(player)
			: current != null ? PhantomAlts.dismiss(player, current) : PhantomAlts.summon(player, name);
		if (result != null)
		{
			player.sendMessage(result);
		}
		else if (!name.isEmpty() && (current == null))
		{
			player.sendMessage(name + tr(" с тобой. Отпустить: .alt ") + name);
		}
		return true;
	}

	private static String link(String command, String caption)
	{
		return "<a action=\"bypass voice .alts " + command + "\">" + caption + "</a>";
	}

	private static String caption(String name)
	{
		return name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static String list(Player player)
	{
		final List<Session> mine = PhantomAlts.of(player);
		final StringBuilder html = new StringBuilder(link("recall", tr("Позвать состав"))).append(" (").append(PhantomAltsTeam.saved(player).size()).append(")");
		if (!mine.isEmpty())
		{
			html.append(" &nbsp; ").append(link("save", tr("Запомнить"))).append("<br>");
			html.append(tr("С тобой: ")).append(mine.size()).append(" &nbsp; ").append(link("release", tr("Отпустить всех"))).append("<br1>");
			for (Session session : mine)
			{
				html.append(caption(session.row.name())).append(" &nbsp; ");
				if ((session.ending == null) && (session.failSince == 0))
				{
					html.append(link("dismiss " + session.id + "@" + session.order, tr("Отпустить")));
				}
				else
				{
					html.append(tr("уходит"));
				}
				html.append("<br1>");
			}
		}
		html.append("<br>").append(tr("Героя ведёт ИИ, опыт и добыча остаются ему. В игру он вернётся там, где его оставили.")).append("<br>");
		final List<Hero> own = new ArrayList<>();
		final List<Hero> other = new ArrayList<>();
		final List<Row> rows;
		try
		{
			rows = PhantomAlts.settings();
			for (Hero hero : PhantomAlts.heroes(null))
			{
				if ((hero.id() != player.getObjectId()) && mine.stream().noneMatch(s -> s.id == hero.id()))
				{
					(hero.account().equalsIgnoreCase(player.getAccountName()) ? own : other).add(hero);
				}
			}
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not read the list.", e);
			return html.append(tr("База не ответила, повтори позже.")).toString();
		}
		// Чужие закрытые персонажи не видны даже при обновлении ранее открытого окна.
		other.removeIf(hero -> !PhantomAlts.rights(rows, hero).contains(Right.SUMMON));
		final int shown = section(html, tr("Твой аккаунт"), own, rows, SHOWN);
		section(html, tr("Другие аккаунты"), other, rows, SHOWN - shown);
		if (own.isEmpty() && other.isEmpty() && mine.isEmpty())
		{
			html.append(tr("Звать пока некого."));
		}
		return html.toString();
	}

	private static int section(StringBuilder html, String title, List<Hero> heroes, List<Row> rows, int room)
	{
		if (heroes.isEmpty() || (room <= 0))
		{
			return 0;
		}
		html.append("<font color=\"LEVEL\">").append(title).append("</font><br1><table width=270 cellpadding=2>");
		int shown = 0;
		for (Hero hero : heroes)
		{
			if (++shown > room)
			{
				break;
			}
			final String state = !PhantomAlts.rights(rows, hero).contains(Right.SUMMON) ? tr("запрещён") : hero.refusal() != null ? tr("занят") : null;
			html.append("<tr><td fixwidth=184>").append(caption(hero.name())).append("<br1><font color=\"B7B3AB\">")
				.append(hero.level()).append(" · ").append(caption(className(hero.classId()))).append("</font></td><td fixwidth=80 align=right>");
			html.append(state != null ? state : link("call " + PhantomAltsTeam.key(hero), tr("Позвать"))).append("</td></tr>");
		}
		html.append("</table><br>");
		return shown;
	}

	private static String className(int id)
	{
		final PlayerClass playerClass = PlayerClass.getPlayerClass(id);
		return playerClass == null ? "" : PhantomClassNames.display(id, ClassListData.getInstance().getClass(playerClass).getClassName());
	}

	/** Что было без хозяина. */
	static String report(Session session, Totals after)
	{
		final Totals before = session.before;
		final StringBuilder html = new StringBuilder();
		html.append(tr("Пока тебя не было, героя вёл ИИ, минут: ")).append(Math.max(1, (System.currentTimeMillis() - session.since) / 60000)).append("<br>");
		if (!session.company.isEmpty())
		{
			html.append(tr("Группа: ")).append(String.join(", ", session.company)).append("<br1>");
		}
		html.append(tr("Смертей: ")).append(session.deaths).append(session.deaths > 0 ? tr(" (опыт и вещи целы)") : "").append("<br1>");
		if (after.level() != before.level())
		{
			html.append(tr("Уровень: ")).append(before.level()).append(" → ").append(after.level()).append("<br1>");
		}
		html.append(tr("Опыт: ")).append(signed(after.exp() - before.exp())).append("<br1>");
		for (String line : PhantomRealQuests.report(session.hero, session.lock))
		{
			html.append(tr("Квест ")).append(line).append("<br1>");
		}
		final Map<Integer, Long> changed = PhantomAltsModel.changes(before, after);
		html.append(tr("Адена: ")).append(signed(changed.getOrDefault(PhantomAltsModel.ADENA, 0L))).append("<br1>");
		changed.remove(PhantomAltsModel.ADENA);
		int shown = 0;
		for (Map.Entry<Integer, Long> entry : changed.entrySet())
		{
			if (++shown > 15)
			{
				html.append(tr("и ещё видов вещей: ")).append(changed.size() - 15);
				break;
			}
			final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
			html.append(item == null ? String.valueOf(entry.getKey()) : item.getName()).append(": ").append(signed(entry.getValue())).append("<br1>");
		}
		return html.toString();
	}

	/** Вопрос на выходе. */
	static void ask(Player player, boolean pet)
	{
		final StringBuilder html = new StringBuilder(tr("Что делать с героем, пока тебя нет?")).append("<br><center>");
		if (pet)
		{
			html.append(tr("Сначала отзови питомца: без тебя он убежит.")).append("<br>");
		}
		else
		{
			button(html, tr("Продолжить с ИИ"), Leave.STAY);
		}
		button(html, tr("Вернуться в город"), Leave.TOWN);
		button(html, tr("Завершить"), Leave.QUIT);
		html.append("</center><br>").append(tr("Выбери и нажми выход ещё раз. Если просто нажать ещё раз, герой выйдет как обычно."));
		send(player, html.toString());
	}

	private static void button(StringBuilder html, String title, Leave leave)
	{
		html.append("<button value=\"").append(title).append("\" action=\"bypass voice .").append(LEAVE).append(' ').append(leave.name().toLowerCase(Locale.ROOT)).append("\" width=165 height=21 back=\"").append(PhantomCompat.WIDE_BUTTON_BACK).append("\" fore=\"").append(PhantomCompat.WIDE_BUTTON_FORE).append("\"><br1>");
	}

	private static String signed(long value)
	{
		return (value > 0 ? "+" : "") + String.format(Locale.US, "%,d", value);
	}

	static void send(Player player, String body)
	{
		player.sendPacket(new NpcHtmlMessage("<html><body><center><font color=\"LEVEL\">" + tr("Свои герои под ИИ") + "</font></center><br>" + body + "</body></html>"));
	}

	@Override
	public String[] getCommandList()
	{
		return new String[]
		{
			LIST,
			CALL,
			LEAVE
		};
	}
}