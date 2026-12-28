// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.io.File;
import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.w3c.dom.Document;

import org.l2jmobius.commons.util.IXmlReader;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Каталог профессий подключается данными хроники. Сами персонажи создаются в личном пуле. */
final class ProfessionCompanionCatalog
{
	private static final Logger LOGGER = Logger.getLogger(ProfessionCompanionCatalog.class.getName());
	private static final File DATA = new File("data/L2HubProfessionCompanions.xml");
	private static final int PAGE_SIZE = 7;
	private static final Map<Integer, View> VIEWS = new ConcurrentHashMap<>();
	private static final View GROUPS = new View(null, 0, false);
	private static final Map<String, String> RACES = Map.of("HUMAN", "Люди", "ELF", "Эльфы", "DARK_ELF", "Тёмные эльфы",
		"ORC", "Орки", "DWARF", "Гномы", "KAMAEL", "Камаэли", "SYLPH", "Сильфы", "HIGH_ELF", "Высшие эльфы");

	private record View(Group group, int page, boolean roster)
	{
	}

	private enum Group
	{
		HEALER("Целитель"),
		BUFFER("Баффер"),
		BARD("Бард"),
		TANK("Танк"),
		WARRIOR("Воин"),
		ROGUE("Кинжальщик"),
		RANGED("Стрелок"),
		MAGE("Маг"),
		SUMMONER("Призыватель");

		private final String _label;

		Group(String label)
		{
			_label = label;
		}
	}

	private ProfessionCompanionCatalog()
	{
	}

	static void appendTemplates(Document document)
	{
		if (!DATA.isFile())
		{
			return;
		}
		// В одном документе проверяются имена обоих наборов шаблонов.
		new IXmlReader()
		{
			@Override
			public void load()
			{
				parseFile(DATA);
			}

			@Override
			public void parseDocument(Document professions, File file)
			{
				final var nodes = professions.getElementsByTagName("phantom");
				for (int i = 0; i < nodes.getLength(); i++)
				{
					document.getDocumentElement().appendChild(document.importNode(nodes.item(i), true));
				}
			}
		}.load();
	}

	static boolean blueprint(PhantomTemplate template)
	{
		return (template.getProfession() != null) && !PersonalCompanionPool.dynamic(template);
	}

	private static List<PhantomTemplate> catalog()
	{
		return PhantomData.getInstance().getTemplates().stream().filter(ProfessionCompanionCatalog::blueprint).toList();
	}

	/** Роль реального персонажа, включая новые профессии Essence, берётся из того же каталога. */
	static PhantomTemplate.Role accountRole(Player player)
	{
		final var roles = catalog().stream().filter(template -> template.getClassId(player.getLevel()) == player.getPlayerClass().getId())
			.map(PhantomTemplate::getRole).distinct().toList();
		return roles.size() == 1 ? roles.get(0) : PhantomTemplate.Role.valueOf(PhantomPartyRoles.role(player.getPlayerClass().name()));
	}

	static String label(PhantomTemplate template)
	{
		final PhantomTemplate.Profession profile = template.getProfession();
		return "en".equals(L2HubWorldConfig.LANGUAGE) ? profile.english() : profile.russian();
	}

	private static List<PhantomTemplate> groupList(List<PhantomTemplate> templates, Group group)
	{
		return templates.stream().filter(template -> group.name().equals(template.getProfession().group())).toList();
	}

	private static List<PhantomTemplate> ownedList(Player player)
	{
		return PhantomData.getInstance().getCompanions().stream()
			.filter(template -> (template.getProfession() != null) && (PersonalCompanionPool.ownerId(template) == player.getObjectId()))
			.sorted((a, b) -> a.getName().compareToIgnoreCase(b.getName()))
			.toList();
	}

	static void close(Player player)
	{
		VIEWS.remove(player.getObjectId());
	}

	static String navigate(Player player, String key)
	{
		final List<PhantomTemplate> templates = catalog();
		if (templates.isEmpty() || (key == null))
		{
			return tr("Каталог профессий недоступен.");
		}
		if ("roles".equals(key))
		{
			VIEWS.put(player.getObjectId(), GROUPS);
			return null;
		}

		final String[] parts = key.split("\\.", -1);
		if (parts.length == 2)
		{
			try
			{
				final int page = Integer.parseInt(parts[1]);
				final boolean roster = "owned".equals(parts[0]);
				final Group group = roster ? null : Group.valueOf(parts[0]);
				final int count = roster ? ownedList(player).size() : groupList(templates, group).size();
				if ((page >= 0) && (page < pageCount(count)))
				{
					VIEWS.put(player.getObjectId(), new View(group, page, roster));
					return null;
				}
			}
			catch (IllegalArgumentException ignored)
			{
				// Команда могла остаться в открытом клиенте после обновления каталога.
			}
		}
		return tr("Нет такой страницы профессий.");
	}

	static String button(String title, String bypass, String action, String key, int width)
	{
		return PersonalBattleCatalog.button(escape(title), bypass, action, key, width);
	}

	private static String escape(String text)
	{
		return text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
	}

	static String menu(Player player, String bypass)
	{
		if (catalog().isEmpty())
		{
			return "";
		}
		final String choose = button(tr("Позвать по профессии"), bypass, "profession", "roles", 220);
		final String roster = ownedList(player).isEmpty() ? "" : "<br1>" + button(tr("Мои напарники"), bypass, "profession", "owned.0", 220);
		return choose + roster + "<br><br>";
	}

	static String render(Player player, String bypass)
	{
		final View view = VIEWS.get(player.getObjectId());
		if (view == null)
		{
			return null;
		}
		if (view.roster())
		{
			return renderRoster(player, bypass, view.page());
		}
		final StringBuilder html = new StringBuilder("<font color=LEVEL>");
		final List<PhantomTemplate> templates = catalog();
		if (view.group() == null)
		{
			html.append(tr("Выбери роль напарника")).append("</font><br><br><table width=280>");
			final List<Group> groups = new ArrayList<>();
			for (Group group : Group.values())
			{
				if (!groupList(templates, group).isEmpty())
				{
					groups.add(group);
				}
			}
			for (int i = 0; i < groups.size(); i++)
			{
				if ((i % 2) == 0)
				{
					html.append("<tr>");
				}
				final Group group = groups.get(i);
				final int count = groupList(templates, group).size();
				html.append("<td width=140>").append(button(tr(group._label) + " (" + count + ")", bypass, "profession", group.name() + ".0", 135)).append("</td>");
				if (((i % 2) == 1) || (i == (groups.size() - 1)))
				{
					html.append("</tr>");
				}
			}
			return html.append("</table><br>").append(button(tr("К напарникам"), bypass, "back", "menu", 130)).toString();
		}

		final Group group = view.group();
		final Collator collator = Collator.getInstance(Locale.forLanguageTag("en".equals(L2HubWorldConfig.LANGUAGE) ? "en" : "ru"));
		final List<PhantomTemplate> choices = new ArrayList<>(groupList(templates, group));
		choices.sort((a, b) -> collator.compare(label(a), label(b)));
		final int pages = pageCount(choices.size());
		final int page = Math.min(view.page(), pages - 1);
		html.append(tr(group._label)).append("</font><br><br>");
		html.append("<table width=280>");
		for (PhantomTemplate choice : choices.subList(page * PAGE_SIZE, Math.min(choices.size(), (page + 1) * PAGE_SIZE)))
		{
			final PhantomTemplate.Profession profile = choice.getProfession();
			html.append("<tr><td width=160>").append(escape(label(choice))).append("<br1><font color=808080>");
			html.append(escape(tr(RACES.getOrDefault(profile.race(), profile.race()))));
			html.append("</font></td><td width=120>").append(button(tr("Взять в пати"), bypass, "recruit", profile.key(), 116)).append("</td></tr>");
		}
		html.append("</table><br>");
		appendPages(html, bypass, group.name(), page, pages);
		return html.append(button(tr("Все роли"), bypass, "profession", "roles", 130)).toString();
	}

	private static int pageCount(int count)
	{
		return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
	}

	private static void appendPages(StringBuilder html, String bypass, String key, int page, int pages)
	{
		if (pages == 1)
		{
			return;
		}
		html.append("<table width=280><tr><td width=90>");
		if (page > 0)
		{
			html.append(button(tr("Назад"), bypass, "profession", key + "." + (page - 1), 80));
		}
		html.append("</td><td width=100 align=center>").append(page + 1).append(" / ").append(pages).append("</td><td width=90>");
		if ((page + 1) < pages)
		{
			html.append(button(tr("Дальше"), bypass, "profession", key + "." + (page + 1), 80));
		}
		html.append("</td></tr></table><br>");
	}

	private static String renderRoster(Player player, String bypass, int requestedPage)
	{
		final List<PhantomTemplate> owned = ownedList(player);
		final int pages = pageCount(owned.size());
		final int page = Math.min(requestedPage, pages - 1);
		final StringBuilder html = new StringBuilder("<font color=LEVEL>").append(tr("Мои напарники")).append("</font><br><br>");
		for (PhantomTemplate template : owned.subList(page * PAGE_SIZE, Math.min(owned.size(), (page + 1) * PAGE_SIZE)))
		{
			final Player actor = PhantomManager.getInstance().getPhantom(template);
			html.append(escape(template.getName())).append(" — ").append(escape(label(template))).append("<br1>");
			actions(html, bypass, player, template, actor);
		}
		appendPages(html, bypass, "owned", page, pages);
		return html.append(button(tr("К напарникам"), bypass, "back", "menu", 130)).toString();
	}

	static String recruit(Player owner, String key)
	{
		final PhantomTemplate source = catalog().stream().filter(template -> template.getProfession().key().equals(key)).findFirst().orElse(null);
		if (source == null)
		{
			return tr("Нет такой профессии напарника.");
		}
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		synchronized (companions)
		{
			final String unavailable = companions.checkProfessionAdmission(owner, source);
			if (unavailable != null)
			{
				return unavailable;
			}
			try
			{
				final PhantomTemplate companion = PersonalCompanionPool.acquireProfession(owner, key);
				return recall(owner, companion);
			}
			catch (IOException | IllegalArgumentException e)
			{
				LOGGER.log(Level.WARNING, "Could not recruit companion profession " + key, e);
				return tr("Не удалось позвать напарника. Подробности в журнале.");
			}
		}
	}

	static String recall(Player owner, PhantomTemplate companion)
	{
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		synchronized (companions)
		{
			final String error = companions.summon(owner, companion);
			if (error != null)
			{
				return error;
			}
			if (!companions.isPartiedWith(owner, companion))
			{
				companions.dismiss(owner, companion, true);
				return tr("Не удалось добавить напарника в пати.");
			}
			close(owner);
			return null;
		}
	}

	static void actions(StringBuilder html, String bypass, Player owner, PhantomTemplate template, Player actor)
	{
		final String name = template.getName();
		html.append("<table width=280><tr>");
		final boolean partied = PhantomCompanionManager.getInstance().isPartiedWith(owner, template);
		final boolean board = "bypass _bbshubbuddy".equals(bypass);
		if (!partied)
		{
			html.append("<td>").append(button(tr("Взять в пати"), bypass, "summon", name, 116)).append("</td>");
		}
		if (actor != null)
		{
			html.append("<td>").append(button(tr("Отпустить"), bypass, "dismiss", name, 92)).append("</td>");
			if (board && (PhantomUi.activeOwnedProfession(owner, name) == actor))
			{
				html.append("<td>").append(button(tr("Экипировка"), "bypass _bbshubcompgear", name, "combat", 114)).append("</td>");
			}
			if (PersonalCompanionPool.ownerId(template) == owner.getObjectId())
			{
				html.append("</tr><tr><td colspan=3>");
				final int clanId = actor.getClanId();
				if (clanId == 0)
				{
					html.append(button(tr("В клан"), bypass, "clan", name, 116));
				}
				else
				{
					html.append("<font color=808080>").append(clanId == owner.getClanId() ? tr("В твоём клане") : tr("В другом клане")).append("</font>");
				}
				html.append("</td>");
			}
		}
		// В Alt+B помещаются приказы для всех карточек полной пати.
		if (partied && board)
		{
			html.append("</tr><tr>");
			if (!PhantomSupport.isSupport(template))
			{
				html.append("<td>").append(button(tr("Цель лидера"), bypass, "assist", name, 100)).append("</td>");
			}
			html.append("<td>").append(button(tr("За лидером"), bypass, "follow", name, 98)).append("</td>")
				.append("<td>").append(button(tr("Стой"), bypass, "stay", name, 70)).append("</td>");
		}
		if (partied && (actor != null) && PhantomSupport.canBuff(actor))
		{
			html.append("</tr><tr><td colspan=3>").append(button(tr("Бафни"), bypass, "buff", name, 85)).append("</td>");
		}
		html.append("</tr></table><br>");
	}
}
