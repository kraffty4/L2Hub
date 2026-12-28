// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanAccess;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/** Clan directory and confirmed declarations using the existing Epilogue war rules. */
public final class CommunityClanWars
{
	private static final int PAGE_SIZE = 10;
	private static final String COMMAND = "bypass _bbshubwars";
	private static final Confirmations CONFIRMATIONS = new Confirmations();
	private static final Object DECLARE_LOCK = new Object();

	public record Entry(int id, String name, String leader, int level, int members, int online, int allyId, boolean hunter, boolean declared, boolean received)
	{
	}

	public record Viewer(Entry own, boolean authorized)
	{
	}

	private record Pending(int source, int target, long expires, String token)
	{
	}

	static final class Confirmations
	{
		private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();

		String issue(int playerId, int source, int target, long now)
		{
			pending.entrySet().removeIf(entry -> entry.getValue().expires() <= now);
			final String token = UUID.randomUUID().toString();
			pending.put(playerId, new Pending(source, target, now + 120000, token));
			return token;
		}

		boolean take(int playerId, int source, int target, String token, long now)
		{
			final Pending value = pending.remove(playerId);
			return (value != null) && (value.source() == source) && (value.target() == target) && (now < value.expires()) && value.token().equals(token);
		}
	}

	private CommunityClanWars()
	{
	}

	public static String board(Player player, String[] args)
	{
		final String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "all";
		final boolean request = action.equals("confirm") || action.equals("declare");
		final String filter = filter(args.length > (request ? 3 : 1) ? args[request ? 3 : 1] : "all");
		final int page = number(args.length > (request ? 4 : 2) ? args[request ? 4 : 2] : "0");
		final Clan own = player.getClan();
		final Viewer viewer = new Viewer(own == null ? null : entry(own, own), player.hasAccess(ClanAccess.WAR_DECLARATION));
		String message = "";
		if (request)
		{
			final Clan target = ClanTable.getInstance().getClan(number(args.length > 2 ? args[2] : "0"));
			final Entry selected = target == null ? null : entry(target, own);
			final String error = reason(viewer, selected, PlayerConfig.ALT_CLAN_MEMBERS_FOR_WAR);
			if (error != null)
			{
				message = error;
			}
			else if (action.equals("confirm"))
			{
				final String token = CONFIRMATIONS.issue(player.getObjectId(), own.getId(), target.getId(), System.currentTimeMillis());
				return confirmation(viewer.own(), selected, filter, page, token);
			}
			else
			{
				if (!CONFIRMATIONS.take(player.getObjectId(), own.getId(), target.getId(), args.length > 5 ? args[5] : "", System.currentTimeMillis()))
				{
					message = tr("Подтверждение истекло. Выбери клан и подтверди объявление войны заново.");
				}
				else
				{
					synchronized (DECLARE_LOCK)
					{
						final Clan current = player.getClan();
						final Clan currentTarget = ClanTable.getInstance().getClan(target.getId());
						final Viewer currentViewer = new Viewer(current == null ? null : entry(current, current), player.hasAccess(ClanAccess.WAR_DECLARATION));
						final String recheck = reason(currentViewer, currentTarget == null ? null : entry(currentTarget, current), PlayerConfig.ALT_CLAN_MEMBERS_FOR_WAR);
						if ((current == null) || (current.getId() != own.getId()))
						{
							message = tr("Твой клан изменился. Открой список заново.");
						}
						else if (recheck != null)
						{
							message = recheck;
						}
						else
						{
							ClanTable.getInstance().storeClanWars(current.getId(), currentTarget.getId());
							for (Clan clan : List.of(current, currentTarget))
							{
								for (Player member : clan.getOnlineMembers(0))
								{
									member.broadcastUserInfo();
								}
							}
							message = String.format(tr("Объявлена война клану «%s». Ответное объявление другой стороны необходимо для взаимного вара."), currentTarget.getName());
						}
					}
				}
			}
		}
		final Clan present = player.getClan();
		final List<Entry> clans = new ArrayList<>();
		for (Clan clan : ClanTable.getInstance().getClans())
		{
			clans.add(entry(clan, present));
		}
		return render(clans, new Viewer(present == null ? null : entry(present, present), player.hasAccess(ClanAccess.WAR_DECLARATION)), filter, page, PlayerConfig.ALT_CLAN_MEMBERS_FOR_WAR, message);
	}

	private static Entry entry(Clan clan, Clan own)
	{
		return new Entry(clan.getId(), clan.getName(), clan.getLeaderName(), clan.getLevel(), clan.getMembersCount(), clan.getOnlineMembers(0).size(), clan.getAllyId(), PhantomHunterClans.isHunterClan(clan), (own != null) && own.isAtWarWith(clan.getId()), (own != null) && clan.isAtWarWith(own.getId()));
	}

	static String reason(Viewer viewer, Entry target, int minimum)
	{
		if (target == null)
		{
			return tr("Клан больше не существует.");
		}
		final Entry own = viewer.own();
		if (own == null)
		{
			return tr("Для объявления войны нужно состоять в клане.");
		}
		if (own.id() == target.id())
		{
			return tr("Твой клан");
		}
		if (!viewer.authorized())
		{
			return tr("Нет права объявлять войну.");
		}
		if ((own.level() < ClanWarPolicy.minimumLevel()) || (own.members() < minimum))
		{
			return String.format(tr("Твоему клану нужны уровень %d и минимум %d участников."), ClanWarPolicy.minimumLevel(), minimum);
		}
		if ((own.allyId() != 0) && (own.allyId() == target.allyId()))
		{
			return tr("Клан в вашем альянсе.");
		}
		if ((target.level() < ClanWarPolicy.minimumLevel()) || (target.members() < minimum))
		{
			return String.format(tr("Сопернику нужны уровень %d и минимум %d участников."), ClanWarPolicy.minimumLevel(), minimum);
		}
		if (target.declared())
		{
			return target.received() ? tr("Взаимный вар") : tr("Вар уже объявлен");
		}
		return null;
	}

	static String render(List<Entry> entries, Viewer viewer, String requestedFilter, int requestedPage, int minimum, String message)
	{
		final String tab = filter(requestedFilter);
		final List<Entry> clans = entries.stream().filter(clan -> tab.equals("all") || (tab.equals("hunters") == clan.hunter())).sorted(Comparator.comparingInt(Entry::level).reversed().thenComparing(Comparator.comparingInt(Entry::members).reversed()).thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparingInt(Entry::id)).toList();
		final int pages = Math.max(1, (clans.size() + PAGE_SIZE - 1) / PAGE_SIZE);
		final int page = Math.max(0, Math.min(requestedPage, pages - 1));
		final StringBuilder out = new StringBuilder(9000);
		out.append("<table width=520><tr><td>").append(button(tr("Все"), COMMAND + " all 0", 110)).append("</td><td>").append(button(tr("Ботокланы"), COMMAND + " hunters 0", 130)).append("</td><td>").append(button(tr("Кланы игроков"), COMMAND + " players 0", 145)).append("</td></tr></table><br>");
		if (!message.isEmpty())
		{
			out.append("<font color=\"LEVEL\">").append(escape(message)).append("</font><br><br>");
		}
		out.append("<font color=\"AFAFAF\">").append(tr("Кланов: ")).append(clans.size()).append(tr(". Состав: всего участников / в сети.")).append("<br>").append(String.format(tr("Для объявления: оба клана от %d-го уровня и от %d участников."), ClanWarPolicy.minimumLevel(), minimum)).append("</font><br>");
		if (viewer.own() == null)
		{
			out.append("<font color=\"AFAFAF\">").append(tr("Ты не состоишь в клане. Список доступен для просмотра.")).append("</font><br>");
		}
		out.append("<table width=520 cellpadding=3 cellspacing=0><tr><td width=165>").append(tr("Клан / глава")).append("</td><td width=30>").append(tr("Ур.")).append("</td><td width=70>").append(tr("Состав")).append("</td><td width=255>").append(tr("Война")).append("</td></tr>");
		for (int i = page * PAGE_SIZE; i < Math.min(clans.size(), (page + 1) * PAGE_SIZE); i++)
		{
			final Entry clan = clans.get(i);
			out.append("<tr><td><font color=\"CDB67F\">").append(escape(clan.name())).append("</font><br><font color=\"909090\">").append(clan.hunter() ? tr("Боты") : tr("Игроки")).append("; ").append(escape(clan.leader())).append("</font></td><td>").append(clan.level()).append("</td><td>").append(clan.members()).append(" / ").append(clan.online()).append("</td><td>");
			final String error = reason(viewer, clan, minimum);
			if (error == null)
			{
				if (clan.received())
				{
					out.append(tr("Входящий вар")).append("<br>");
				}
				out.append(button(clan.received() ? tr("Ответить варом") : tr("Объявить вар"), COMMAND + " confirm " + clan.id() + " " + tab + " " + page, 145));
			}
			else
			{
				out.append("<font color=\"909090\">").append(escape(error)).append("</font>");
			}
			out.append("</td></tr>");
		}
		if (clans.isEmpty())
		{
			out.append("<tr><td>").append(tr("В этой категории кланов пока нет.")).append("</td></tr>");
		}
		out.append("</table><br><table width=520><tr><td width=150>");
		if (page > 0)
		{
			out.append(button(tr("Назад"), COMMAND + " " + tab + " " + (page - 1), 110));
		}
		out.append("</td><td width=220 align=center>").append(tr("Страница ")).append(page + 1).append(" / ").append(pages).append("</td><td width=150>");
		if ((page + 1) < pages)
		{
			out.append(button(tr("Далее"), COMMAND + " " + tab + " " + (page + 1), 110));
		}
		return out.append("</td></tr></table>").toString();
	}

	static String confirmation(Entry own, Entry target, String tab, int page, String token)
	{
		return "<br>" + tr("Объявить войну клану ") + "<font color=\"LEVEL\">" + escape(target.name()) + "</font>?<br><br>" + String.format(tr("Уровень: %d; участников: %d; в сети: %d."), target.level(), target.members(), target.online()) + "<br>" + tr("Твой клан: ") + escape(own.name()) + ".<br><br>" + tr("Для взаимного вара другая сторона должна ответить объявлением.") + "<br><br>" + button(tr("Подтвердить вар"), COMMAND + " declare " + target.id() + " " + filter(tab) + " " + Math.max(0, page) + " " + token, 180) + "<br>" + button(tr("Отмена"), COMMAND + " " + filter(tab) + " " + Math.max(0, page), 130);
	}

	private static String button(String label, String action, int width)
	{
		return "<button value=\"" + label + "\" action=\"" + action + "\" width=" + width + " height=25 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">";
	}

	static String escape(String value)
	{
		return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
	}

	private static String filter(String value)
	{
		return "hunters".equals(value) || "players".equals(value) ? value : "all";
	}

	private static int number(String value)
	{
		try
		{
			return Integer.parseInt(value);
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}
}
