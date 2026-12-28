// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomBoardKit.t;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.House;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.Pawn;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Rank;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanBoard.Hopeful;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanBoard.Recruiting;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanBoard.Step;

/**
 * L2Hub: прежние страницы доски High Five в новом виде (docs/BOARD.md): пешки ({@code _bbshubhunters}), войны ({@code _bbshubwars}) и набор в клан ({@code _bbshubclan}). Команды прежние, решают и
 * отказывают по-прежнему {@link PhantomHunterUi} и {@link PhantomClanBoard}, здесь только показ.
 */
public final class PhantomBoardPawns
{
	private static final String HUNTERS = "_bbshubhunters";
	private static final String WARS = "_bbshubwars";
	private static final String RECRUIT = "_bbshubclan";
	private static final int PAWNS = 10;
	private static final int CLANS = 10;

	private PhantomBoardPawns()
	{
	}

	// ---------- Пешки ----------

	/**
	 * @param args {@code [near|all|store] [страница]} или {@code go <имя> <цена> [вкладка] [страница]}
	 * @return содержимое страницы; {@code null} — игрок улетел, доска закрыта
	 */
	public static String hunters(Player player, String[] args)
	{
		int i = 1;
		String said = "";
		if (PhantomBoardKit.word(args, 1).equals("go") && (args.length > 2))
		{
			said = fly(player, args[2], PhantomBoardKit.number(args, 3));
			if (said == null)
			{
				return null;
			}
			i = 4;
		}
		final String tab = Set.of("all", "store").contains(PhantomBoardKit.word(args, i)) ? PhantomBoardKit.word(args, i) : "near";
		final int level = player.getLevel();
		final List<Pawn> pawns = new ArrayList<>(PhantomBoardPeople.sum().pawns().values());
		pawns.removeIf(pawn -> (pawn.id() == player.getObjectId()) || (tab.equals("store") ? !pawn.store() : tab.equals("near") && (Math.abs(pawn.level() - level) > PhantomHunterUi.NEAR_LEVELS)));
		pawns.sort((tab.equals("near") ? Comparator.comparingInt((Pawn pawn) -> Math.abs(pawn.level() - level)) : tab.equals("all") ? Comparator.comparingInt((Pawn pawn) -> -pawn.level()) : Comparator.comparing(Pawn::name, String.CASE_INSENSITIVE_ORDER)).thenComparing(Pawn::name, String.CASE_INSENSITIVE_ORDER));
		final int page = PhantomBoardPick.page(PhantomBoardKit.number(args, i + 1), pawns.size(), PAWNS);
		final List<String> rows = new ArrayList<>();
		final List<Pawn> shown = PhantomBoardPick.sheet(pawns, page, PAWNS);
		final Map<String, Long> fees = PhantomHunterUi.fees(player, shown.stream().map(Pawn::name).toList());
		for (Pawn pawn : shown)
		{
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(112, PhantomBoardSheet.name(PhantomBoardKit.name(pawn.name(), 16), "_bbspage friends see " + pawn.id())), PhantomBoardSheet.text(28, String.valueOf(pawn.level())), PhantomBoardSheet.text(100, PhantomBoard.note(PhantomBoardKit.name(pawn.job(), 16))), PhantomBoardSheet.text(150, PhantomBoardFriends.doing(pawn, 24)), PhantomBoardSheet.act(115, road(pawn, fees.get(pawn.name()), tab + " " + page))));
		}
		final String empty = tab.equals("store") ? t("Сейчас никто не торгует.", "Nobody is trading now.") : tab.equals("near") ? t("На твоём уровне сейчас никого: загляни во «Все».", "Nobody of your level now: look at All.") : t("Пешек в мире нет.", "There are no hunters in the world.");
		return PhantomBoardKit.said(said) + PhantomBoardSheet.tabs(new String[]
		{
			t("Мой уровень", "My level"),
			t("Все", "All"),
			t("Лавки", "Stores")
		}, new String[]
		{
			HUNTERS + " near 0",
			HUNTERS + " all 0",
			HUNTERS + " store 0"
		}, tab.equals("near") ? 0 : tab.equals("all") ? 1 : 2) + PhantomBoard.box(t("Пешек: ", "Hunters: ") + pawns.size(), rows.isEmpty() ? PhantomBoard.note(empty) : PhantomBoardSheet.list(rows) + PhantomBoardSheet.pager(page, pawns.size(), PAWNS, HUNTERS + " " + tab)) //
			+ (PhantomBounty.enabled() ? PhantomBoardSheet.buttons(PhantomBoard.button(t("Награды за голову", "Bounties"), PhantomBountyBoard.COMMAND, 170)) : "");
	}

	/**
	 * Кнопка телепорта с ценой билета: на спот или к самой пешке. В пати и на зов — без кнопки.
	 * @param fee цена прямо сейчас: снимок мира живёт минуту, и по нему «нажми ещё раз» звало бы на прежнюю цену; {@code null} — лететь некуда
	 */
	private static String road(Pawn pawn, Long fee, String back)
	{
		if (fee == null)
		{
			return "";
		}
		return PhantomBoardSheet.small((pawn.hunts() ? t("На спот", "To spot") : t("К пешке", "Visit")) + (fee > 0 ? " " + PhantomBoardKit.money(fee) : ""), HUNTERS + " go " + pawn.name() + " " + fee + " " + back, 108);
	}

	/** @return сколько снимут за дорогу к этому продавцу: приписка к кнопке и число для команды; пусто — даром */
	public static long ticket(Player player, Player seller)
	{
		return PhantomFares.ticket(player, new Location(seller.getX(), seller.getY(), seller.getZ()));
	}

	/**
	 * Телепорт к пешке за цену, что стояла на кнопке.
	 * @return почему не вышло; {@code null} — улетел
	 */
	public static String fly(Player player, String name, long shown)
	{
		final String busy = PhantomBoardKit.busy(player);
		final long fee = busy != null ? 0 : PhantomHunterUi.fee(player, name);
		if ((busy == null) && (fee >= 0) && !PhantomBoardPick.agreed(shown, fee))
		{
			return t("Билет стоит уже ", "The ticket now costs ") + PhantomBoardKit.money(fee) + t(" аден. Подходит — нажми ещё раз.", " adena. Press again if that is fine.");
		}
		// Лететь некуда — причину назовёт сам телепорт.
		return busy != null ? busy : PhantomHunterUi.teleport(player, name, shown);
	}

	// ---------- Кланы и войны ----------

	/** @param args как у {@link PhantomClanBoard#wars} */
	public static String wars(Player player, String[] args)
	{
		final Step step = PhantomClanBoard.getInstance().step(player, args);
		if (step.target() != null)
		{
			return PhantomBoard.box(t("Объявить войну?", "Declare war?"), PhantomBoardSheet.gold(PhantomBoardKit.name(step.target().getName(), 16)) + t(", уровень ", ", level ") + step.target().getLevel() + t(", бойцов ", ", members ") + step.target().getMembersCount() + t(", в игре ", ", online ") + step.target().getOnlineMembersCount() + PhantomBoardSheet.under(t("Взаимной война станет, когда другая сторона ответит.", "The war becomes mutual when the other side answers."))) //
				+ PhantomBoardSheet.buttons(PhantomBoard.button(t("Подтвердить войну", "Confirm the war"), WARS + " declare " + step.target().getId() + " " + step.tab() + " " + step.page() + " " + step.token(), 170), PhantomBoard.button(t("Отмена", "Cancel"), WARS + " " + step.tab() + " " + step.page(), 110));
		}
		final PhantomBoardPeople.Sum sum = PhantomBoardPeople.sum();
		// Кто с кем рядом и где идёт бой (HunterClanWarMap): второй строкой под кланом.
		final PhantomWarContacts contacts = PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP ? new PhantomWarContacts(System.currentTimeMillis()) : null;
		final List<Rank> ranks = new ArrayList<>(sum.ranks());
		ranks.removeIf(rank -> !step.tab().equals("all") && (step.tab().equals("hunters") != PhantomHunterClans.isHunterClan(ClanTable.getInstance().getClan(rank.id()))));
		final int page = PhantomBoardPick.page(step.page(), ranks.size(), CLANS);
		final List<String> rows = new ArrayList<>();
		for (Rank rank : PhantomBoardPick.sheet(ranks, page, CLANS))
		{
			final House house = sum.houses().get(rank.id());
			if (house == null)
			{
				continue;
			}
			final Clan clan = ClanTable.getInstance().getClan(rank.id());
			final String contact = contacts == null || clan == null ? "" : contacts.describe(clan);
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(130, PhantomBoardSheet.name(PhantomBoardKit.name(house.name(), 16), "_bbspage clan of " + house.id())), PhantomBoardSheet.text(65, t("ур. ", "lv. ") + house.level()), PhantomBoardSheet.text(70, house.online() + " / " + house.members()), PhantomBoardSheet.text(110, PhantomBoard.note(PhantomBoardKit.name(house.leader(), 16))), war(player, clan, step.tab() + " " + page)) + (contact.isEmpty() ? "" : PhantomBoardSheet.row(PhantomBoardSheet.text(PhantomBoard.CARD, PhantomBoardSheet.gold(PhantomBoard.clean(contact))))));
		}
		return PhantomBoardKit.said(PhantomBoard.clean(step.message())) + PhantomBoardSheet.tabs(new String[]
		{
			t("Все", "All"),
			t("Кланы пешек", "Hunters' clans"),
			t("Кланы игроков", "Players' clans")
		}, new String[]
		{
			WARS + " all 0",
			WARS + " hunters 0",
			WARS + " players 0"
		}, step.tab().equals("all") ? 0 : step.tab().equals("hunters") ? 1 : 2) + PhantomBoard.box(t("Кланов: ", "Clans: ") + ranks.size(), (rows.isEmpty() ? PhantomBoard.note(t("Здесь кланов пока нет.", "No clans here yet.")) : PhantomBoardSheet.list(rows) + PhantomBoardSheet.pager(page, ranks.size(), CLANS, WARS + " " + step.tab()))) //
			+ PhantomBoard.box("", PhantomBoard.note(PhantomBoard.clean(PhantomClanWars.requirements())));
	}

	/** Последний столбец: объявить войну, ответить на объявленную или почему нельзя. */
	private static String war(Player player, Clan clan, String back)
	{
		final Clan own = player.getClan();
		if ((own == null) || (clan == null))
		{
			return PhantomBoardSheet.act(130, "");
		}
		final String refusal = PhantomClanBoard.refusal(player, own, clan);
		if (refusal != null)
		{
			final String text = own == clan ? PhantomBoardSheet.good(t("твой", "yours")) : PhantomCompat.atWar(own, clan) ? PhantomBoardSheet.gold(t("идёт война", "at war")) : PhantomCompat.warDeclaredBy(own, clan) ? PhantomBoard.note(t("объявлена", "declared")) : "";
			return PhantomBoardSheet.word(130, text);
		}
		return PhantomBoardSheet.act(130, PhantomBoardSheet.small(PhantomCompat.warDeclaredBy(clan, own) ? t("Ответить войной", "Answer with war") : t("Объявить войну", "Declare war"), WARS + " confirm " + clan.getId() + " " + back, 122));
	}

	// ---------- Набор ----------

	/** @param args как у {@link PhantomClanBoard#recruit} */
	public static String recruit(Player player, String[] args)
	{
		final Clan clan = player.getClan();
		if (clan == null)
		{
			return create();
		}
		final Recruiting now = PhantomClanBoard.getInstance().recruiting(player, args);
		if (now == null)
		{
			return PhantomBoard.box("", PhantomBoard.note(t("Набор пешек в клан выключен в настройках этого мира.", "Recruiting hunters is off in this world's settings.")));
		}
		final String state = now.open() ? now.room() > 0 ? PhantomBoardSheet.good(t("Набор открыт", "Recruiting is open")) : PhantomBoardSheet.gold(t("Набор приостановлен: в клане нет мест", "Recruiting is paused: the clan is full")) : PhantomBoard.note(t("Набор закрыт", "Recruiting is closed"));
		final StringBuilder sb = new StringBuilder(4096);
		sb.append(PhantomBoardKit.said(PhantomBoard.clean(now.message())));
		sb.append(PhantomBoard.box(PhantomBoardKit.name(clan.getName(), 16) + ", " + clan.getSubPledgeMembersCount(0) + " / " + clan.getMaxNrOfMembers(0), state + (now.leader() ? PhantomBoardSheet.gap(8) + filter(now) : now.recruiter() ? "" : PhantomBoardSheet.under(t("Принимает глава или тот, кому он дал право приглашать.", "The leader decides, or those allowed to invite.")))));
		final List<String> rows = new ArrayList<>();
		for (Hopeful one : now.hopefuls())
		{
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(115, PhantomBoardSheet.gold(PhantomBoardKit.name(one.name(), 16))), PhantomBoardSheet.text(30, String.valueOf(one.level())), PhantomBoardSheet.text(110, PhantomBoard.note(PhantomBoardKit.name(one.profession(), 17))), !now.recruiter() ? PhantomBoardSheet.text(250, "") : PhantomBoardSheet.act(80, PhantomBoardSheet.small(one.picked() ? t("Выбран", "Picked") : t("Выбрать", "Pick"), RECRUIT + " pick " + one.id(), 74)) + PhantomBoardSheet.act(82, PhantomBoardSheet.small(t("Принять", "Accept"), RECRUIT + " accept " + one.id(), 74)) + PhantomBoardSheet.act(88, PhantomBoardSheet.small(t("Отказать", "Refuse"), RECRUIT + " reject " + one.id(), 80))));
		}
		sb.append(PhantomBoard.box(t("Заявки: ", "Applications: ") + now.hopefuls().size() + t(" из ", " of ") + now.most(), rows.isEmpty() ? PhantomBoard.note(t("Пока никого. Заявки подают свободные пешки, пока глава в игре; каждая ждёт час.", "Nobody yet. Free hunters apply while the leader is online; each application waits an hour.")) : PhantomBoardSheet.list(rows)));
		sb.append(PhantomBoardSheet.buttons(now.recruiter() && !rows.isEmpty() ? PhantomBoard.button(t("Принять отмеченных", "Accept picked"), RECRUIT + " acceptpicked", 170) : "", PhantomBoard.button(t("Обновить", "Refresh"), RECRUIT + " view", 110)));
		return sb.toString();
	}

	private static String filter(Recruiting now)
	{
		return PhantomBoardSheet.row(PhantomBoardSheet.head(75, t("Уровень от", "Level from")), level("recruitmin", now.min()), PhantomBoardSheet.head(30, t("до", "to")), level("recruitmax", now.max()), PhantomBoardSheet.head(45, t("Роль", "Role")), "<td width=215><combobox var=\"recruitrole\" width=120 list=\"" + String.join(";", now.roles()) + "\"></td>") + PhantomBoardSheet.gap(8) //
			+ PhantomBoardSheet.side(PhantomBoardSheet.small(now.open() ? t("Сохранить", "Save") : t("Открыть набор", "Open recruiting"), RECRUIT + " open $recruitmin $recruitmax $recruitrole", 130), now.open() ? PhantomBoardSheet.small(t("Закрыть набор", "Close"), RECRUIT + " close", 130) : "");
	}

	private static String level(String field, int now)
	{
		return "<td width=70>" + PhantomClanBoard.levelCombo(field, now) + "</td>";
	}

	/** Клана нет: создать здесь же. Имя и уровень проверит сервер. */
	private static String create()
	{
		return PhantomBoard.box(t("Создать свой клан", "Create your own clan"), PhantomBoard.note(t("С 10-го уровня. Имя: от 2 до 16 букв и цифр, без пробелов.", "From level 10. Name: 2 to 16 letters and digits, no spaces.")) + PhantomBoardSheet.gap(8) + PhantomBoardSheet.row("<td width=215><edit var=\"clan_name\" width=200 height=15></td>", "<td width=290>" + PhantomBoardSheet.small(t("Создать", "Create"), RECRUIT + " create $clan_name", 110) + "</td>")) //
			+ PhantomBoard.box(t("Или вступить в готовый", "Or join an existing one"), PhantomBoardSheet.deed(PhantomBoard.note(t("Кланы пешек, которые берут новых.", "Hunter clans that take new people.")), PhantomBoardSheet.small(t("Найти клан", "Find a clan"), "_bbspage clan find", 110), 110));
	}
}
