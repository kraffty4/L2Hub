// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/**
 * L2Hub: окно напарников — одно и то же в .buddy (окно NPC) и на вкладке «Напарники» доски Alt+B.<br>
 * Кнопки шлют {@code <bypass> <действие> <имя>}: summon, invite, dismiss или приказ (assist, follow, stay, sit, stand, buff, heal, res).
 */
public final class PhantomUi
{
	/** Активный напарник из каталога, снаряжение которого вправе смотреть этот игрок. */
	public static Player activeOwnedProfession(Player owner, String name)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
		if ((template == null) || (template.getProfession() == null) || (PersonalCompanionPool.ownerId(template) != owner.getObjectId()))
		{
			return null;
		}
		final Player companion = PhantomManager.getInstance().getPhantom(template);
		final var party = owner.getParty();
		return (companion != null) && (party != null) && (companion.getParty() == party) && party.containsPlayer(owner) && party.containsPlayer(companion) ? companion : null;
	}

	private static final String BUTTON = "<button value=\"%s\" action=\"%s %s %s\" width=85 height=21 back=\"" + PhantomCompat.BUTTON_BACK + "\" fore=\"" + PhantomCompat.BUTTON_FORE + "\">";
	/** Блок с приказами — только у стольких своих, остальные напарники одной строкой: окно Interlude режется на 8192 знаках. */
	private static final int FULL_BLOCKS = 2;

	/** Кнопки приказов: действие → приказ и как он звучал бы словами (для мозгов). */
	private static final Map<String, Order> ORDERS = Map.of("assist", Order.ASSIST, "follow", Order.FOLLOW, "stay", Order.STAY, "sit", Order.SIT, "stand", Order.STAND, "buff", Order.BUFF, "heal", Order.HEAL, "res", Order.RES);
	private static final Map<Order, String> SAID = new EnumMap<>(Order.class);
	static
	{
		SAID.put(Order.ASSIST, "бей мою цель");
		SAID.put(Order.FOLLOW, "за мной");
		SAID.put(Order.STAY, "стой тут");
		SAID.put(Order.SIT, "сядь отдохни");
		SAID.put(Order.STAND, "встань");
		SAID.put(Order.BUFF, "бафни");
		SAID.put(Order.HEAL, "хильни");
		SAID.put(Order.RES, "рес");
		SAID.put(Order.HUNT, "кач тут");
		SAID.put(Order.LEAD, "веди");
		SAID.put(Order.MANA, "лей ману");
		SAID.put(Order.NOMANA, "хватит маны");
	}

	/** Те же приказы в английском мире: фразы, которые {@link PhantomOrders#parse} понимает как тот же приказ, — мозги отвечают по-английски. */
	private static final Map<Order, String> SAID_EN = new EnumMap<>(Order.class);
	static
	{
		SAID_EN.put(Order.ASSIST, "attack my target");
		SAID_EN.put(Order.FOLLOW, "follow me");
		SAID_EN.put(Order.STAY, "stay here");
		SAID_EN.put(Order.SIT, "sit down");
		SAID_EN.put(Order.STAND, "stand up");
		SAID_EN.put(Order.BUFF, "buff me");
		SAID_EN.put(Order.HEAL, "heal me");
		SAID_EN.put(Order.RES, "res me");
		SAID_EN.put(Order.HUNT, "farm here");
		SAID_EN.put(Order.LEAD, "lead the way");
		SAID_EN.put(Order.MANA, "watch the mana");
		SAID_EN.put(Order.NOMANA, "stop the mana");
	}

	private PhantomUi()
	{
	}

	/**
	 * Кнопка или команда: позвать, взять в пати, отпустить или приказ.
	 * @param player кто нажал
	 * @param action действие
	 * @param key имя напарника или роль (healer, buffer)
	 * @return текст ошибки для игрока или {@code null}
	 */
	public static String handle(Player player, String action, String key)
	{
		if ("account-summon".equalsIgnoreCase(action) || "account-clan".equalsIgnoreCase(action))
		{
			if (PhantomCompat.accountCompanionPilotEnabled() && (key != null))
			{
				final int objectId;
				try
				{
					objectId = Integer.parseInt(key);
				}
				catch (NumberFormatException e)
				{
					return tr("Неверная команда.");
				}
				return "account-clan".equalsIgnoreCase(action) ? PhantomCompat.joinAccountCompanionClan(player, objectId) : PhantomCompat.summonAccountCompanion(player, objectId);
			}
			return tr("Неверная команда.");
		}
		if ("account-recall".equalsIgnoreCase(action))
		{
			if (!PhantomCompat.accountCompanionPilotEnabled())
			{
				return tr("Неверная команда.");
			}
			if (key == null)
			{
				return PhantomCompat.recallAccountCompanion(player);
			}
			try
			{
				final int id = Integer.parseInt(key);
				return id > 0 ? PhantomCompat.recallAccountCompanion(player, id) : tr("Неверная команда.");
			}
			catch (NumberFormatException e)
			{
				return tr("Неверная команда.");
			}
		}
		if ("profession".equalsIgnoreCase(action))
		{
			return ProfessionCompanionCatalog.navigate(player, key);
		}
		if ("recruit".equalsIgnoreCase(action))
		{
			return ProfessionCompanionCatalog.recruit(player, key);
		}
		// Личная пачка (PersonalSavedParty, PersonalBattleCatalog): свой состав, выбор класса, страницы списка.
		if ("squad".equalsIgnoreCase(action))
		{
			return PersonalSavedParty.handle(player, key);
		}
		if ("add".equalsIgnoreCase(action))
		{
			return PersonalBattleCatalog.add(player, key);
		}
		if ("page".equalsIgnoreCase(action))
		{
			return PersonalBattleCatalog.setPage(player, key);
		}
		if ("classes".equalsIgnoreCase(action))
		{
			return PersonalBattleCatalog.open(player, key);
		}
		if ("back".equalsIgnoreCase(action))
		{
			ProfessionCompanionCatalog.close(player);
			PersonalBattleCatalog.back(player);
			PersonalSavedParty.close(player);
			return null;
		}
		final boolean summon = "summon".equalsIgnoreCase(action);
		final PhantomTemplate template = key == null ? null : find(player, key, summon);
		if (template == null)
		{
			return summon && (key != null) && (find(player, key, false) != null) ? tr("Свободных напарников такой роли нет: все заняты. Кто с кем — в .buddy") : tr("Нет такого напарника. Список — .buddy");
		}

		final String accessError = PersonalCompanionClans.access(player, template);
		if (accessError != null)
		{
			return accessError;
		}
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		switch (action.toLowerCase())
		{
			case "summon":
			{
				if (template.getProfession() != null)
				{
					return ProfessionCompanionCatalog.recall(player, template);
				}
				// Помощник с профилем пачки — через каталог: сразу в пати и в сохранённый состав.
				return PersonalCompanionNames.named(template.getName()) != null ? PersonalBattleCatalog.summon(player, template) : companions.summon(player, template);
			}
			case "clan":
			{
				if (PersonalCompanionNames.named(template.getName()) == null)
				{
					return tr("Эта кнопка предназначена для личных помощников.");
				}
				return PersonalCompanionClans.join(player, template);
			}
			case "selfbuff":
			{
				return PersonalCompanions.prepareNow(player, template);
			}
			case "invite":
			{
				return companions.invite(player, template);
			}
			case "dismiss":
			{
				return companions.dismiss(player, template);
			}
			case "hunt", "lead", "mana", "nomana":
			{
				if (!companions.isPartiedWith(player, template))
				{
					return template.getName() + tr(" не в пати с тобой — нажми «Позвать» или «В пати».");
				}
				final Order order = Order.valueOf(action.toUpperCase());
				PhantomChat.getInstance().command(player, template, order, (PhantomSpeech.en() ? SAID_EN : SAID).get(order));
				return null;
			}
			default:
			{
				final Order order = ORDERS.get(action.toLowerCase());
				if (order == null)
				{
					return tr("Не понял: ") + action + tr(". Можно summon, invite, dismiss, assist, follow, stay, sit, stand, buff, heal, res.");
				}

				if (!companions.isPartiedWith(player, template))
				{
					return template.getName() + tr(" не в пати с тобой — нажми «Позвать» или «В пати».");
				}

				PhantomChat.getInstance().command(player, template, order, (PhantomSpeech.en() ? SAID_EN : SAID).get(order));
				return null;
			}
		}
	}

	/**
	 * Окно открыто заново (.buddy без параметров, вкладка «Напарники» доски без действия): экран сохранённой пачки и
	 * выбора класса сервер помнит по игроку, и без сброса окно так и открывалось бы на нём — без «Позвать» и «Отпустить»
	 * у напарников — до кнопки «Назад» или перезапуска сервера.
	 * @param player кто открыл окно
	 */
	public static void reopen(Player player)
	{
		ProfessionCompanionCatalog.close(player);
		PersonalSavedParty.close(player);
		PersonalBattleCatalog.back(player);
	}

	/**
	 * @param player кто смотрит
	 * @param bypass начало действия кнопок: {@code bypass voice .buddy} или {@code bypass _bbshubbuddy}
	 * @return список напарников с состоянием и кнопками (без html и body)
	 */
	public static String render(Player player, String bypass)
	{
		final String professions = ProfessionCompanionCatalog.render(player, bypass);
		if (professions != null)
		{
			return professions;
		}
		if (PersonalSavedParty.open(player))
		{
			return PersonalSavedParty.board(player, bypass);
		}
		final String view = PersonalBattleCatalog.view(player);
		if (view != null)
		{
			return PersonalBattleCatalog.chooser(player, bypass, view);
		}
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		final StringBuilder sb = new StringBuilder(6144);
		sb.append(ProfessionCompanionCatalog.menu(player, bypass));
		if (PhantomCompat.accountCompanionPilotEnabled())
		{
			sb.append(PhantomCompat.accountCompanionMenu(player, bypass));
		}
		if (PersonalBattleCatalog.available())
		{
			sb.append(PersonalSavedParty.summary(player, bypass));
			sb.append(PersonalBattleCatalog.menu(bypass));
		}
		final List<PhantomTemplate> mine = new ArrayList<>();
		final List<PhantomTemplate> free = new ArrayList<>();
		final List<PhantomTemplate> busy = new ArrayList<>();
		for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
		{
			if (template.getProfession() != null)
			{
				if ((PersonalCompanionPool.ownerId(template) == player.getObjectId()) && companions.isOwner(player, template) && (PhantomManager.getInstance().getPhantom(template) != null))
				{
					mine.add(template);
				}
				continue;
			}
			if (!PersonalBattleCatalog.visible(player, template))
			{
				continue; // чертёж класса пачки и чужие экземпляры не показываются
			}
			if ((PhantomManager.getInstance().getPhantom(template) != null) && companions.isOwner(player, template))
			{
				mine.add(template);
			}
			else if (companions.busyWith(player, template) != null)
			{
				busy.add(template);
			}
			else
			{
				free.add(template);
			}
		}

		final int limit = PhantomCompanionManager.companionLimit();
		if (limit > 0)
		{
			sb.append("<table width=280><tr><td width=280>").append(tr("Напарников с тобой: ")).append(mine.size()).append(tr(" из ")).append(limit).append("</td></tr></table><br>");
		}
		else
		{
			sb.append("<table width=280><tr><td width=280>").append(tr("Свободных мест в пати: ")).append(PhantomCompat.availablePartySlots(player)).append("</td></tr></table><br>");
		}
		for (int i = 0; i < mine.size(); i++)
		{
			final PhantomTemplate template = mine.get(i);
			if (template.getProfession() != null)
			{
				row(sb, player, template, bypass, null, null);
				ProfessionCompanionCatalog.actions(sb, bypass, player, template, PhantomManager.getInstance().getPhantom(template));
			}
			else if (i < FULL_BLOCKS)
			{
				full(sb, player, template, bypass);
			}
			else
			{
				row(sb, player, template, bypass, tr("Отпустить"), "dismiss");
			}
		}
		final List<PhantomTemplate> others = new ArrayList<>(free);
		others.addAll(busy);
		for (PhantomTemplate template : PersonalBattleCatalog.listed(player, others))
		{
			final boolean taken = busy.contains(template);
			row(sb, player, template, bypass, taken ? null : tr("Позвать"), taken ? null : "summon");
		}
		sb.append(PersonalBattleCatalog.listPages(player, bypass, others.size()));
		sb.append("<br>");
		sb.append(tr("<table width=280><tr><td width=280><font color=\"808080\">«Позвать» — напарник прибежит, подтянется до твоего уровня и сразу вступит в пати. Идёт следом, отставший телепортируется к тебе. Хилер лечит и поднимает, баффер держит бафы, оба садятся на MP. Опыт и лут — тебе.</font></td></tr>"));
		sb.append(tr("<tr><td width=280><font color=\"808080\">Кнопки — то же, что словами в чате пати или шёпотом: «за мной», «стой», «бафни», «хил», «рес», «сядь», «встань», «пока». По имени — только одному: «Митяй, бафни». Просто поговорить с ними тоже можно.</font></td></tr></table><br>"));
		commands(sb);
		return sb.toString();
	}

	/**
	 * Свой напарник: состояние и все кнопки.
	 */
	private static void full(StringBuilder sb, Player player, PhantomTemplate template, String bypass)
	{
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		final String name = template.getName();
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		final boolean partied = companions.isPartiedWith(player, template);
		sb.append("<table width=280><tr><td width=280><font color=\"LEVEL\">").append(name).append("</font> — ").append(caption(template));
		if (phantom != null)
		{
			sb.append(", ").append(phantom.getLevel()).append(" ").append(className(phantom));
		}
		sb.append("</td></tr><tr><td width=280>").append(profile(player, template, phantom)).append("</td></tr>");
		sb.append("<tr><td width=280><font color=\"B09878\">").append(companions.describe(player, template)).append("</font></td></tr></table>");

		sb.append("<table width=280><tr>");
		cell(sb, bypass, tr("Позвать"), "summon", name);
		cell(sb, bypass, tr("Отпустить"), "dismiss", name);
		if (!partied)
		{
			cell(sb, bypass, tr("В пати"), "invite", name);
		}
		else
		{
			sb.append("<td></td>");
		}
		sb.append("</tr>");

		if (partied)
		{
			// Хилер и баффер с посохом не дерутся: вместо «Бей мою цель» — их работа по кнопке.
			sb.append("<tr>");
			switch (template.getRole())
			{
				case HEALER:
				{
					cell(sb, bypass, tr("За мной"), "follow", name);
					cell(sb, bypass, tr("Стой"), "stay", name);
					cell(sb, bypass, tr("Хильни"), "heal", name);
					sb.append("</tr><tr>");
					cell(sb, bypass, tr("Рес"), "res", name);
					cell(sb, bypass, tr("Сядь"), "sit", name);
					cell(sb, bypass, tr("Встань"), "stand", name);
					if (PersonalMana.able(phantom))
					{
						sb.append("</tr><tr>");
						final boolean mana = PersonalMana.duty(phantom);
						cell(sb, bypass, mana ? tr("Хватит маны") : tr("Лей ману"), mana ? "nomana" : "mana", name);
						sb.append("<td></td><td></td>");
					}
					break;
				}
				case BUFFER:
				{
					cell(sb, bypass, tr("За мной"), "follow", name);
					cell(sb, bypass, tr("Стой"), "stay", name);
					cell(sb, bypass, tr("Бафни"), "buff", name);
					sb.append("</tr><tr>");
					cell(sb, bypass, tr("Рес"), "res", name);
					cell(sb, bypass, tr("Сядь"), "sit", name);
					cell(sb, bypass, tr("Встань"), "stand", name);
					if (PersonalRoles.armed(phantom, template))
					{
						sb.append("</tr><tr>");
						fight(sb, bypass, name);
					}
					break;
				}
				default:
				{
					cell(sb, bypass, tr("За мной"), "follow", name);
					cell(sb, bypass, tr("Стой"), "stay", name);
					sb.append("<td></td></tr><tr>");
					fight(sb, bypass, name);
					break;
				}
			}
			sb.append("</tr>");
			if ((PhantomCompat.personalPrepareSupported() || (PhantomCompat.usesManualCompanionBuffsInPeace() && PhantomSupport.townBuffer())) && PersonalCompanions.personal(template))
			{
				sb.append("<tr>");
				cell(sb, bypass, tr("Бафы себе"), "selfbuff", name);
				sb.append("<td></td><td></td></tr>");
			}
		}
		// Свой помощник с профилем пачки — в клан владельца; членство остаётся и после отзыва.
		if ((phantom != null) && companions.isOwner(player, template) && (player.getClan() != null) && (PersonalCompanionNames.named(name) != null))
		{
			sb.append("<tr>");
			if (phantom.getClanId() == 0)
			{
				cell(sb, bypass, tr("В клан"), "clan", name);
			}
			else
			{
				sb.append("<td colspan=3><font color=808080>").append(phantom.getClanId() == player.getClanId() ? tr("В твоём клане") : tr("В другом клане")).append("</font></td>");
			}
			sb.append("</tr>");
		}
		sb.append("</table><br>");
	}

	/** Кнопки боя: чью цель бить. */
	private static void fight(StringBuilder sb, String bypass, String name)
	{
		cell(sb, bypass, tr("Бей мою цель"), "assist", name);
		cell(sb, bypass, tr("Кач тут"), "hunt", name);
		cell(sb, bypass, tr("Веди"), "lead", name);
	}

	/**
	 * Роль напарника или класс помощника пачки («воин — Гладиатор»).
	 */
	private static String caption(PhantomTemplate template)
	{
		if (template.getProfession() != null)
		{
			return ProfessionCompanionCatalog.label(template);
		}
		final String caption = PersonalBattleCatalog.caption(template);
		return caption == null ? roleName(template.getRole()) : caption;
	}

	/**
	 * Напарник одной строкой: имя, роль, состояние и не больше одной кнопки.
	 */
	private static void row(StringBuilder sb, Player player, PhantomTemplate template, String bypass, String label, String action)
	{
		sb.append("<table width=280><tr><td width=195><font color=\"LEVEL\">").append(template.getName()).append("</font> — ").append(caption(template));
		sb.append("<br1>").append(profile(player, template, PhantomManager.getInstance().getPhantom(template)));
		sb.append("<br1><font color=\"B09878\">").append(PhantomCompanionManager.getInstance().describe(player, template)).append("</font></td>");
		if (label != null)
		{
			cell(sb, bypass, label, action, template.getName());
		}
		sb.append("</tr></table>");
	}

	/**
	 * Шпаргалка приказов: напарникам и охотникам в пати (их понимает {@link PhantomOrders}), где искать охотников.
	 */
	private static void commands(StringBuilder sb)
	{
		sb.append(tr("<table width=280><tr><td width=280><font color=\"LEVEL\">Приказы в чате пати</font> <font color=\"808080\">(# перед текстом — в пати)</font></td></tr>"));
		order(sb, tr("за мной"), tr("идут следом"));
		order(sb, tr("стой"), tr("ждут на месте"));
		order(sb, tr("бей"), tr("бьют твою цель"));
		order(sb, tr("кач тут"), tr("сами бьют всех мобов вокруг тебя"));
		order(sb, tr("веди"), tr("пешка качается, ты идёшь за ней"));
		order(sb, tr("сядь / встань"), tr("отдых на HP и MP"));
		order(sb, tr("бафни / хил / рес"), tr("работа баффера и хилера"));
		order(sb, tr("лей ману / хватит маны"), tr("старейшина следит за маной пати"));
		order(sb, tr("пока"), tr("уходит из пати"));
		sb.append(tr("<tr><td width=280><font color=\"808080\">Пешку в пати — подойди и напиши «лфм» в общий чат. Где они сейчас — .hunters.</font></td></tr></table>"));
	}

	private static void order(StringBuilder sb, String phrase, String meaning)
	{
		sb.append("<tr><td width=280><font color=\"B09878\">").append(phrase).append("</font> — ").append(meaning).append("</td></tr>");
	}

	/**
	 * Имя напарника или его роль (healer, buffer). По роли — сперва свой той же роли, а когда зовут — сперва свободный, потому что своего уже позвали.
	 * @param player кто спрашивает
	 * @param key имя или роль
	 * @param free зовут: занятый другими по роли не подходит
	 * @return напарник или {@code null}
	 */
	private static PhantomTemplate find(Player player, String key, boolean free)
	{
		final PhantomTemplate byName = PhantomData.getInstance().getTemplate(PersonalCompanionNames.canonical(key));
		if ((byName != null) && !role(key) && !ProfessionCompanionCatalog.blueprint(byName))
		{
			return byName;
		}

		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		PhantomTemplate mine = null;
		PhantomTemplate idle = null;
		PhantomTemplate any = null;
		for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
		{
			if ((template.getProfession() != null) || !template.getRole().name().equalsIgnoreCase(key))
			{
				continue;
			}

			any = any == null ? template : any;
			if (companions.isOwner(player, template))
			{
				mine = mine == null ? template : mine;
			}
			else if ((idle == null) && (companions.busyWith(player, template) == null) && (PersonalCompanionClans.access(player, template) == null))
			{
				idle = template;
			}
		}
		if (free)
		{
			return idle != null ? idle : mine;
		}
		return mine != null ? mine : any;
	}

	private static void cell(StringBuilder sb, String bypass, String label, String action, String name)
	{
		sb.append("<td>").append(String.format(BUTTON, label, bypass, action, name)).append("</td>");
	}

	/** «healer» и «buffer» — ещё и внутренние коды первых личных помощников, а охотника могут звать Buffer: слово-роль всегда означает любого свободного. */
	private static boolean role(String key)
	{
		return PhantomData.getInstance().getCompanions().stream().anyMatch(template -> (template.getProfession() == null) && template.getRole().name().equalsIgnoreCase(key));
	}

	/** Смены профессии напарника: с каких уровней берётся следующий класс ветки (как в {@code PhantomTemplate}). */
	private static final int[] TIER_LEVELS =
	{
		1,
		20,
		40,
		76
	};

	/**
	 * Кто он в пати (отчёт автора 2026-11-06: шесть напарников, и не понятно, кто какой профы будет и кто за что отвечает): что делает по роли,
	 * каким классом придёт на твоём уровне (или какой он сейчас) и во что вырастет дальше.
	 */
	private static String profile(Player player, PhantomTemplate template, Player phantom)
	{
		final int level = phantom != null ? phantom.getLevel() : player.getLevel();
		final StringBuilder sb = new StringBuilder(160);
		sb.append("<font color=\"A3A0A3\">").append(PersonalRoles.job(template)).append("</font><br1>");
		sb.append(phantom != null ? tr("Класс: ") : tr("Придёт: ")).append(className(PlayerClass.getPlayerClass(template.getClassId(level))));
		int last = template.getClassId(level);
		for (int tier : TIER_LEVELS)
		{
			final int classId = template.getClassId(tier);
			if ((tier > level) && (classId != last))
			{
				sb.append(", ").append(tr("с ")).append(tier).append(" — ").append(className(PlayerClass.getPlayerClass(classId)));
				last = classId;
			}
		}
		return sb.toString();
	}

	private static String roleName(PhantomTemplate.Role role)
	{
		switch (role)
		{
			case HEALER:
			{
				return tr("хилер");
			}
			case BUFFER:
			{
				return tr("баффер");
			}
			case TANK:
			{
				return tr("танк");
			}
			default:
			{
				return tr("дамагер");
			}
		}
	}

	/** Текущий класс на языке окна. */
	static String className(Player phantom)
	{
		return className(phantom.getPlayerClass());
	}

	static String className(PlayerClass playerClass)
	{
		return playerClass == null ? "?" : PhantomClassNames.display(playerClass.getId(), storedClassName(playerClass));
	}

	/** Для записи биографии оставляем прежний формат при любом языке сервера. */
	static String storedClassName(Player phantom)
	{
		return storedClassName(phantom.getPlayerClass());
	}

	private static String storedClassName(PlayerClass playerClass)
	{
		if (playerClass == null)
		{
			return "?";
		}
		final StringBuilder sb = new StringBuilder();
		for (String word : playerClass.name().split("_"))
		{
			if (sb.length() > 0)
			{
				sb.append(' ');
			}
			sb.append(word.charAt(0)).append(word.substring(1).toLowerCase());
		}
		return sb.toString();
	}
}
