// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomBoardKit.t;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.handler.ChatHandler;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.House;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.Sum;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Rank;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.FortSiege;
import org.l2jmobius.gameserver.network.enums.ChatType;

/**
 * L2Hub: доска Alt+B, клан (docs/BOARD.md).
 * <ul>
 * <li>{@code clan} — свой клан, а без него — как вступить и создать;</li>
 * <li>{@code clan of <id>} — страница любого клана;</li>
 * <li>{@code clan find [страница]} — кланы пешек, которые берут новых; {@code clan ask <id>} — написать главе;</li>
 * <li>{@code clan top [страница]} — сильнейшие кланы мира.</li>
 * </ul>
 * Набор, войны и правка объявления — на прежних страницах: {@code _bbshubclan}, {@code _bbshubwars}, {@code _bbsclan_clannotice_edit}.
 */
final class PhantomBoardClan implements PhantomBoard.Page
{
	static final PhantomBoardClan INSTANCE = new PhantomBoardClan();

	private static final String CLAN = "_bbspage clan";
	private static final int TOP = 12;
	private static final int FIND = 10;
	private static final int WARS = 2;
	private static final int NOTICE = 200;

	private PhantomBoardClan()
	{
	}

	@Override
	public String html(Player player, String[] args)
	{
		return switch (PhantomBoardKit.word(args, 0))
		{
			case "top" -> top(player, PhantomBoardKit.number(args, 1));
			case "find" -> find(player, PhantomBoardKit.number(args, 1), "");
			case "ask" -> PhantomBoardKit.show(player, Tab.CLAN, "clan find", find(player, 0, ask(player, PhantomBoardKit.number(args, 1))));
			case "of" -> of(player, PhantomBoardKit.number(args, 1));
			default -> player.getClan() == null ? alone(player) : card(player, player.getClan());
		};
	}

	// ---------- Страница клана ----------

	private static String of(Player player, int id)
	{
		final Clan clan = PhantomBoardPeople.sum().houses().containsKey(id) || ((player.getClan() != null) && (player.getClan().getId() == id)) ? ClanTable.getInstance().getClan(id) : null;
		return clan == null ? PhantomBoard.title(t("Клан", "Clan"), "") + PhantomBoardKit.said(t("Такого клана больше нет.", "This clan is gone.")) + top(player, 0) : card(player, clan);
	}

	private static String card(Player player, Clan clan)
	{
		final boolean own = clan == player.getClan();
		final String about = t("Клан ", "Level ") + clan.getLevel() + t("-го уровня, в игре ", " clan, online ") + clan.getOnlineMembersCount() + t(" из ", " of ") + clan.getMembersCount() + t(", глава ", ", leader ") + PhantomBoardKit.name(clan.getLeaderName(), 16) + (clan.getAllyId() == 0 ? "" : t(", союз ", ", alliance ") + PhantomBoardKit.name(clan.getAllyName(), 16));
		return PhantomBoard.title(PhantomBoardKit.name(clan.getName(), 16), about) + (own ? notice(player, clan) + applicants(player) : "") + PhantomBoard.box(t("Войны", "Wars"), wars(clan, own)) + PhantomBoard.box(t("Стены", "Walls"), walls(clan, own)) + PhantomBoard.box("", place(clan)) + (own ? "" : doors(player, clan));
	}

	/** Слово главы: читают здесь, правят на штатной странице. Она открывается клану со второго уровня. */
	private static String notice(Player player, Clan clan)
	{
		final String text = clan.isNoticeEnabled() ? PhantomBoardKit.name(clan.getNotice().replaceAll("\\s+", " "), NOTICE) : "";
		final boolean leader = player.isClanLeader();
		if (text.isEmpty() && !leader)
		{
			return "";
		}
		final String said = !text.isEmpty() ? text : clan.getLevel() < 2 ? PhantomBoard.note(t("Объявление откроется со 2-го уровня клана.", "The notice opens at clan level 2.")) : PhantomBoard.note(t("Пусто. Скажи своим, что сегодня делаем: увидят при входе.", "Empty. Tell your people the plan for today: they see it on login."));
		final String edit = !leader || (clan.getLevel() < 2) ? "" : PhantomBoardSheet.small(text.isEmpty() ? t("Написать", "Write") : t("Изменить", "Edit"), "_bbsclan_clannotice_edit;" + clan.getId() + ";cnotice", 100);
		return PhantomBoard.box(t("Слово главы", "Word of the leader"), PhantomBoardSheet.deed(said, edit, 100));
	}

	/** Заявки видит тот, кто вправе принимать. */
	private static String applicants(Player player)
	{
		final int waiting = PhantomClanBoard.getInstance().waiting(player);
		if (waiting < 0)
		{
			return "";
		}
		final String text = waiting == 0 ? PhantomBoard.note(t("Заявок в клан пока нет.", "No applications yet.")) : PhantomBoardSheet.gold(t("В клан просятся: ", "Want to join: ") + waiting);
		return PhantomBoard.box("", PhantomBoardSheet.deed(text, PhantomBoardSheet.small(waiting == 0 ? t("Набор", "Recruiting") : t("Ответить", "Answer"), "_bbshubclan", 100), 100));
	}

	/** Взаимные войны первыми: очки идут в них. */
	private static String wars(Clan clan, boolean own)
	{
		final Set<Integer> enemies = new LinkedHashSet<>(clan.getWarList());
		enemies.addAll(clan.getAttackerList());
		final List<Clan> found = new ArrayList<>();
		for (int id : enemies)
		{
			final Clan enemy = ClanTable.getInstance().getClan(id);
			if (enemy != null)
			{
				found.add(enemy);
			}
		}
		if (found.isEmpty())
		{
			return PhantomBoardSheet.deed(PhantomBoard.note(t("Войн нет.", "No wars.")), own ? PhantomBoardSheet.small(t("Кланы мира", "All clans"), "_bbshubwars", 100) : "", 100);
		}
		found.sort(Comparator.comparing((Clan enemy) -> !PhantomCompat.atWar(clan, enemy)).thenComparing(Clan::getName, String.CASE_INSENSITIVE_ORDER));
		final List<String> rows = new ArrayList<>();
		for (Clan enemy : found.subList(0, Math.min(WARS, found.size())))
		{
			final String more = (rows.size() == (WARS - 1)) && (found.size() > WARS) ? PhantomBoardSheet.small(t("Ещё ", "More: ") + (found.size() - WARS), "_bbshubwars", 100) : "";
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(180, PhantomBoardSheet.name(PhantomBoardKit.name(enemy.getName(), 16), CLAN + " of " + enemy.getId())), PhantomBoardSheet.text(215, war(clan, enemy, own)), PhantomBoardSheet.act(110, more)));
		}
		return PhantomBoardSheet.list(rows);
	}

	private static String war(Clan clan, Clan enemy, boolean own)
	{
		if (PhantomCompat.atWar(clan, enemy))
		{
			final String score = PhantomClanWars.getInstance().score(clan, enemy.getId());
			return score.isEmpty() ? t("война", "at war") : t("счёт ", "score ") + score;
		}
		return PhantomBoard.note(PhantomCompat.warDeclaredBy(clan, enemy) ? t("объявлена, ответа нет", "declared, no answer") : own ? t("объявили нам", "declared on us") : t("объявлена этому клану", "declared on this clan"));
	}

	/** Свой замок, форт и ближайшая осада, на которую клан записан. */
	private static String walls(Clan clan, boolean own)
	{
		final long now = System.currentTimeMillis();
		final List<String> rows = new ArrayList<>();
		long next = Long.MAX_VALUE;
		String siege = "";
		for (Castle castle : CastleManager.getInstance().getCastles())
		{
			final boolean mine = castle.getOwnerId() == clan.getId();
			final String name = PhantomBoardPick.town(castle.getName(), PhantomSpeech.en());
			if (mine)
			{
				rows.add(t("Замок ", "Castle ") + PhantomBoardSheet.gold(name) + t(", налог ", ", tax ") + castle.getTaxPercent() + " %");
			}
			if (!mine && !castle.getSiege().checkIsAttacker(clan) && !castle.getSiege().checkIsDefender(clan))
			{
				continue;
			}
			final long at = castle.getSiegeDate() == null ? 0 : castle.getSiegeDate().getTimeInMillis();
			final int state = PhantomBoardPick.siege(castle.getSiege().isInProgress(), at, now);
			if ((state == 1) || ((state == 0) && (at < next)))
			{
				next = state == 1 ? 0 : at;
				siege = state == 1 ? PhantomBoard.color(PhantomBoard.HOT, t("Идёт осада: ", "Under siege: ") + name) : t("Осада: ", "Siege: ") + name + ", " + PhantomBoardKit.day(at);
			}
		}
		for (Fort fort : FortManager.getInstance().getForts())
		{
			final FortSiege fight = PhantomBoardPeople.siege(fort);
			if (fort.getOwnerClan() == clan)
			{
				rows.add(t("Форт ", "Fort ") + PhantomBoardSheet.gold(PhantomBoard.clean(fort.getName())));
			}
			if ((fight != null) && (fight.checkIsAttacker(clan) || fight.checkIsDefender(clan)))
			{
				siege = PhantomBoard.color(PhantomBoard.HOT, t("Идёт бой за форт ", "Fighting for fort ") + PhantomBoard.clean(fort.getName()));
			}
		}
		if (rows.isEmpty())
		{
			rows.add(PhantomBoard.note(t("Ни замка, ни форта.", "No castle and no fort.")));
		}
		if (!siege.isEmpty())
		{
			rows.add(siege);
		}
		return PhantomBoardSheet.deed(String.join("<br1>", rows), own ? PhantomBoardSheet.small(t("Чьи стены", "Who owns"), "_bbspage lands", 100) : "", 100);
	}

	/** Место клана среди всех. */
	private static String place(Clan clan)
	{
		final Sum sum = PhantomBoardPeople.sum();
		final int rank = PhantomBoardPick.rank(sum.ranks(), clan.getId());
		final String text = rank == 0 ? PhantomBoard.note(t("Клан совсем свежий: место появится через минуту.", "The clan is brand new: its place shows up in a minute.")) : t("Место в мире: ", "Place in the world: ") + PhantomBoardSheet.gold(String.valueOf(rank)) + t(" из ", " of ") + sum.ranks().size() + t(", репутация ", ", reputation ") + PhantomBoardKit.money(clan.getReputationScore());
		return PhantomBoardSheet.deed(text, PhantomHuntersConfig.HUNTER_CLAN_TOP ? PhantomBoardSheet.small(t("Топ кланов", "Top clans"), CLAN + " top", 100) : "", 100);
	}

	/** Трое сильнейших. */
	private static String three(Player player, Sum sum)
	{
		final List<String> rows = new ArrayList<>();
		for (Rank rank : sum.ranks().subList(0, Math.min(3, sum.ranks().size())))
		{
			final House house = sum.houses().get(rank.id());
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(25, String.valueOf(PhantomBoardPick.rank(sum.ranks(), rank.id()))), PhantomBoardSheet.text(180, PhantomBoardSheet.name(PhantomBoardKit.name(house.name(), 16), CLAN + " of " + house.id())), PhantomBoardSheet.text(190, PhantomBoard.note(t("уровень ", "level ") + house.level() + t(", бойцов ", ", members ") + house.members())), PhantomBoardSheet.text(110, attitude(player, house))));
		}
		return String.join(PhantomBoardSheet.thin(), rows);
	}

	private static String attitude(Player player, House house)
	{
		final Clan own = player.getClan();
		if (own == null)
		{
			return "";
		}
		if (own.getId() == house.id())
		{
			return PhantomBoard.color(PhantomBoard.GOOD, t("твой", "yours"));
		}
		final Clan other = ClanTable.getInstance().getClan(house.id());
		return PhantomCompat.atWar(own, other) ? PhantomBoard.color(PhantomBoard.HOT, t("война", "at war")) : (other != null) && (own.getAllyId() != 0) && (own.getAllyId() == other.getAllyId()) ? PhantomBoard.color(PhantomBoard.GOOD, t("союзник", "ally")) : PhantomBoard.note(t("нейтрально", "neutral"));
	}

	/** Чужой клан: попроситься или объявить войну. Решают и отказывают прежние страницы и сам глава. */
	private static String doors(Player player, Clan clan)
	{
		final Clan own = player.getClan();
		final String join = (own == null) && PhantomHunterClans.getInstance().recruiting(clan) ? PhantomBoard.button(t("Попроситься", "Ask to join"), CLAN + " ask " + clan.getId(), 140) : "";
		final String war = (own != null) && !own.isAtWarWith(clan.getId()) ? PhantomBoard.button(t("Объявить войну", "Declare war"), "_bbshubwars confirm " + clan.getId(), 140) : "";
		return PhantomBoardSheet.buttons(join, war);
	}

	// ---------- Без клана ----------

	private static String alone(Player player)
	{
		final Sum sum = PhantomBoardPeople.sum();
		final String trial = PhantomClanTrials.getInstance().mine(player);
		final long now = System.currentTimeMillis();
		return PhantomBoard.title(t("Ты пока сам по себе", "You are on your own"), t("В одиночку можно, но замки берут кланами", "Alone is fine, but castles are taken by clans")) //
			+ PhantomBoard.gap(4) + PhantomBoardSheet.buttons(PhantomBoard.button(t("Найти клан", "Find a clan"), CLAN + " find", 200), PhantomBoard.button(t("Создать свой", "Create your own"), "_bbshubclan", 200)) //
			+ (trial == null ? "" : PhantomBoard.box(t("Твоё испытание", "Your trial"), PhantomBoard.clean(trial))) //
			+ (player.getClanJoinExpiryTime() > now ? PhantomBoard.box("", t("Вступить в другой клан можно с ", "You can join another clan from ") + PhantomBoardKit.day(player.getClanJoinExpiryTime()) + ".") : "") //
			+ PhantomBoard.box(t("Чтобы создать свой", "To create your own"), conditions(player, now)) + PhantomBoard.box(t("Кланы мира: ", "Clans of the world: ") + sum.ranks().size(), world(player, sum));
	}

	/** Всё, что проверит сервер: уровень, штраф, имя. Адены за создание не берут. */
	private static String conditions(Player player, long now)
	{
		final String level = switch (PhantomBoardPick.create(false, player.getLevel(), player.getClanCreateExpiryTime(), now))
		{
			case LEVEL -> t("Нужен 10-й уровень, у тебя пока ", "You need level 10, yours is ") + player.getLevel() + ".";
			case PENALTY -> t("После прошлого клана надо подождать: новый — с ", "After your last clan you have to wait: a new one from ") + PhantomBoardKit.day(player.getClanCreateExpiryTime()) + ".";
			default -> PhantomBoard.color(PhantomBoard.GOOD, t("Нужен 10-й уровень: у тебя ", "You need level 10: yours is ") + player.getLevel() + t(", хоть сейчас.", ", go ahead."));
		};
		return level + PhantomBoardSheet.under(t("Имя: от 2 до 16 букв и цифр, без пробелов. Это бесплатно, адена понадобится потом, на первые уровни клана.", "Name: 2 to 16 letters and digits, no spaces. It is free; adena is needed later, for the first clan levels."));
	}

	private static String world(Player player, Sum sum)
	{
		if (sum.ranks().isEmpty())
		{
			return PhantomHuntersConfig.HUNTER_CLANS ? t("Кланов ещё нет ни одного. Пешки соберут первые, когда подрастут. Успеешь раньше, и твой будет первым в истории мира.", "There are no clans yet. Hunters will found the first ones when they grow up. Be faster, and yours will be the first in this world.") : t("Кланов ещё нет ни одного. Твой будет первым.", "There are no clans yet. Yours will be the first.");
		}
		return three(player, sum);
	}

	private static String find(Player player, int asked, String said)
	{
		final List<House> open = new ArrayList<>();
		for (Rank rank : PhantomBoardPeople.sum().ranks())
		{
			if (PhantomHunterClans.getInstance().recruiting(ClanTable.getInstance().getClan(rank.id())))
			{
				open.add(PhantomBoardPeople.sum().houses().get(rank.id()));
			}
		}
		open.removeIf(Objects::isNull);
		final String title = PhantomBoard.title(t("Найти клан", "Find a clan"), t("Эти кланы берут новых. Решает глава, ответ придёт в личку", "These clans take new people. The leader decides and answers by whisper")) + PhantomBoardKit.said(said);
		if (open.isEmpty())
		{
			return title + PhantomBoard.box("", t("Сейчас никто не набирает. Сходи с пешками в пати: те, кто тебя запомнит, позовут сами. Или собери свой клан.", "Nobody is recruiting now. Party up with hunters: those who remember you will invite you. Or found your own clan.")) + PhantomBoardSheet.buttons(PhantomBoard.button(t("Создать свой", "Create your own"), "_bbshubclan", 160));
		}
		final int page = PhantomBoardPick.page(asked, open.size(), FIND);
		final List<String> rows = new ArrayList<>();
		for (House house : PhantomBoardPick.sheet(open, page, FIND))
		{
			final Clan clan = ClanTable.getInstance().getClan(house.id());
			final boolean here = (clan != null) && (clan.getLeader() != null) && (clan.getLeader().getPlayer() != null);
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(130, PhantomBoardSheet.name(PhantomBoardKit.name(house.name(), 16), CLAN + " of " + house.id())), PhantomBoardSheet.text(145, t("уровень ", "level ") + house.level() + t(", бойцов ", ", members ") + house.members()), PhantomBoardSheet.text(115, PhantomBoard.note(PhantomBoardKit.name(house.leader(), 16))), here ? PhantomBoardSheet.act(115, PhantomBoardSheet.small(t("Попроситься", "Ask"), CLAN + " ask " + house.id(), 105)) : PhantomBoardSheet.word(115, PhantomBoard.note(t("глава не в игре", "leader offline")))));
		}
		return title + PhantomBoard.box("", PhantomBoardSheet.list(rows) + PhantomBoardSheet.pager(page, open.size(), FIND, CLAN + " find"));
	}

	/** Письмо главе обычной личкой: ответ и отказ — его собственные ({@link PhantomHunterClans#onWhisper}). */
	private static String ask(Player player, int id)
	{
		final Clan clan = ClanTable.getInstance().getClan(id);
		if (player.getClan() != null)
		{
			return t("Ты уже в клане.", "You are already in a clan.");
		}
		if (!PhantomHunterClans.getInstance().recruiting(clan))
		{
			return t("Этот клан уже никого не берёт.", "This clan is not recruiting any more.");
		}
		final Player leader = clan.getLeader() == null ? null : World.getPlayer(clan.getLeader().getObjectId());
		if (!PhantomBoardPeople.shown(leader) || !leader.isOnline())
		{
			return t("Главы сейчас нет в игре.", "The leader is offline.");
		}
		final String busy = player.isChatBanned() ? t("Чат у тебя закрыт.", "Your chat is banned.") : PhantomBoardKit.waits(player);
		if (busy != null)
		{
			return busy;
		}
		ChatHandler.getInstance().getHandler(ChatType.WHISPER).onChat(ChatType.WHISPER, player, leader.getName(), t("возьмёшь в клан?", "can i join your clan?"));
		return t("Письмо ушло: ", "Message sent: ") + PhantomBoardKit.name(leader.getName(), 16) + t(". Ответ придёт в чат.", ". The answer will come in chat.");
	}

	// ---------- Сильнейшие ----------

	private static String top(Player player, int asked)
	{
		final String title = PhantomBoard.title(t("Сильнейшие кланы", "Strongest clans"), t("Уровень, состав и репутация; считаем раз в минуту", "Level, members and reputation; counted once a minute"));
		if (!PhantomHuntersConfig.HUNTER_CLAN_TOP)
		{
			return title + PhantomBoard.box("", t("Топ кланов выключен в настройках этого мира.", "The clan top is off in this world's settings."));
		}
		final Sum sum = PhantomBoardPeople.sum();
		if (sum.ranks().isEmpty())
		{
			return title + PhantomBoard.box("", world(player, sum)) + (player.getClan() == null ? PhantomBoardSheet.buttons(PhantomBoard.button(t("Создать клан", "Create a clan"), "_bbshubclan", 160)) : "");
		}
		final int page = PhantomBoardPick.page(asked, sum.ranks().size(), TOP);
		final List<String> rows = new ArrayList<>();
		rows.add(PhantomBoardSheet.row(PhantomBoardSheet.head(30, ""), PhantomBoardSheet.head(120, t("Клан", "Clan")), PhantomBoardSheet.head(40, t("Ур.", "Lv.")), PhantomBoardSheet.head(75, t("В игре", "Online")), PhantomBoardSheet.head(120, t("Глава", "Leader")), PhantomBoardSheet.head(120, t("Воюет с", "At war with"))));
		int place = page * TOP;
		for (Rank rank : PhantomBoardPick.sheet(sum.ranks(), page, TOP))
		{
			final House house = sum.houses().get(rank.id());
			final boolean own = (player.getClan() != null) && (player.getClan().getId() == house.id());
			final String name = PhantomBoardKit.name(house.name(), 16);
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(30, String.valueOf(++place)), PhantomBoardSheet.text(120, own ? PhantomBoardSheet.good(name) : PhantomBoardSheet.name(name, CLAN + " of " + house.id())), PhantomBoardSheet.text(40, String.valueOf(house.level())), PhantomBoardSheet.text(75, house.online() + " / " + house.members()), PhantomBoardSheet.text(120, PhantomBoard.note(PhantomBoardKit.name(house.leader(), 16))), PhantomBoardSheet.text(120, PhantomBoardKit.name(house.enemy(), 16))));
		}
		return title + PhantomBoard.box("", String.join(PhantomBoardSheet.thin(), rows) + PhantomBoardSheet.pager(page, sum.ranks().size(), TOP, CLAN + " top"));
	}
}
