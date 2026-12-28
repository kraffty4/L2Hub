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
 * L2Hub: {@code .alts} — кого из настоящих героев можно позвать, {@code .alt имя} — позвать, {@code .alt} — отпустить; отчёт хозяину при входе (docs/PHANTOMS.md, раздел 4.198).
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
			send(player, list(player));
			return true;
		}
		final String refusal = name.isEmpty() ? PhantomAlts.dismiss(player) : PhantomAlts.summon(player, name);
		if (refusal != null)
		{
			player.sendMessage(refusal);
		}
		else if (!name.isEmpty())
		{
			player.sendMessage(name + tr(" с тобой. Отпустить: .alt"));
		}
		return true;
	}

	private static String list(Player player)
	{
		final List<Hero> own = new ArrayList<>();
		final List<Hero> other = new ArrayList<>();
		final List<Row> rows;
		try
		{
			rows = PhantomAlts.settings();
			for (Hero hero : PhantomAlts.heroes(null))
			{
				if (hero.id() != player.getObjectId())
				{
					(hero.account().equalsIgnoreCase(player.getAccountName()) ? own : other).add(hero);
				}
			}
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not read the list.", e);
			return tr("База не ответила, повтори позже.");
		}
		// Чужих запрещённых не показываем: они не зовутся, а чужой список персонажей — не наше дело.
		other.removeIf(hero -> !PhantomAlts.rights(rows, hero).contains(Right.SUMMON));

		final StringBuilder html = new StringBuilder(tr("Героя ведёт ИИ, опыт и добыча остаются ему. В игру он вернётся там, где его оставили.")).append("<br>");
		final Session mine = PhantomAlts.of(player);
		if (mine != null)
		{
			html.append(tr("С тобой: ")).append("<font color=\"LEVEL\">").append(mine.row.name()).append("</font> <a action=\"bypass voice .alt\">").append(tr("Отпустить")).append("</a><br>");
		}
		int shown = 0;
		shown += section(html, tr("Твой аккаунт"), own, rows, SHOWN);
		section(html, tr("Другие аккаунты"), other, rows, SHOWN - shown);
		if (own.isEmpty() && other.isEmpty())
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
		html.append("<font color=\"LEVEL\">").append(title).append("</font><br1><table width=270>");
		int shown = 0;
		for (Hero hero : heroes)
		{
			if (++shown > room)
			{
				break;
			}
			final String state = !PhantomAlts.rights(rows, hero).contains(Right.SUMMON) ? tr("запрещён") : hero.refusal() != null ? tr("занят") : null;
			html.append("<tr><td width=100>").append(hero.name()).append("</td><td width=30>").append(hero.level()).append("</td><td width=80>").append(className(hero.classId())).append("</td><td width=60>");
			html.append(state != null ? state : "<a action=\"bypass voice .alt " + hero.name() + "\">" + tr("Позвать") + "</a>").append("</td></tr>");
		}
		html.append("</table><br>");
		return shown;
	}

	private static String className(int id)
	{
		final PlayerClass playerClass = PlayerClass.getPlayerClass(id);
		return playerClass == null ? "" : ClassListData.getInstance().getClass(playerClass).getClassName();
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