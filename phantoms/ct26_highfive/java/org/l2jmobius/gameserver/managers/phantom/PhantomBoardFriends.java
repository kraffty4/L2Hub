// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomBoardKit.t;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.handler.ChatHandler;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.Known;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.Pawn;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Face;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Look;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Near;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Seat;
import org.l2jmobius.gameserver.network.clientpackets.RequestFriendInvite;
import org.l2jmobius.gameserver.network.clientpackets.RequestJoinParty;
import org.l2jmobius.gameserver.network.enums.ChatType;

/**
 * L2Hub: доска Alt+B, друзья и с кем играть (docs/BOARD.md).
 * <ul>
 * <li>{@code friends [страница]} — друзья, новые знакомые, пешки твоего уровня, недавно вместе;</li>
 * <li>{@code friends see <id>} — один человек: позвать, написать, в друзья, качаться вместе, история;</li>
 * <li>{@code friends call|add|story <id>}, {@code say <id> <текст>}, {@code pact <id> <условие>} — действия;</li>
 * <li>{@code friends ignore [страница]} — чёрный список;</li>
 * <li>{@code friends consta [страница]}, {@code consta show|join <номер>}, {@code come}, {@code skip}, {@code leave} — постоянные пати.</li>
 * </ul>
 * Зовут и пишут теми же путями, что из игры ({@link RequestJoinParty#invite}, личка), поэтому отказ остаётся за тем, кого зовут.
 */
final class PhantomBoardFriends implements PhantomBoard.Page
{
	static final PhantomBoardFriends INSTANCE = new PhantomBoardFriends();

	private static final String FRIENDS = "_bbspage friends";
	private static final String CONSTA = FRIENDS + " consta";
	private static final int LIST = 4;
	/** Своего уровня: рядом с друзьями — трое, без друзей — столько. */
	private static final int NEAR = 3;
	private static final int NEAR_ALONE = 7;
	private static final int RECENT = 3;
	private static final int CONSTAS = 9;
	private static final int IGNORED = 22;
	/** Длина сообщения, как в чате клиента. */
	private static final int MESSAGE = 105;

	private PhantomBoardFriends()
	{
	}

	@Override
	public String html(Player player, String[] args)
	{
		final int id = PhantomBoardKit.number(args, 1);
		return switch (PhantomBoardKit.word(args, 0))
		{
			case "see" -> person(player, id, "");
			case "call" -> PhantomBoardKit.show(player, Tab.FRIENDS, "friends", list(player, 0, call(player, id)));
			case "add" -> after(player, id, add(player, id));
			case "say" -> after(player, id, say(player, id, args));
			case "pact" -> after(player, id, pact(player, id, PhantomBoardKit.word(args, 2)));
			case "story" -> after(player, id, story(player, id));
			case "consta" -> consta(player, args);
			case "ignore" -> ignore(player, id);
			default -> list(player, PhantomBoardKit.number(args, 0), "");
		};
	}

	private static String after(Player player, int id, String said)
	{
		return PhantomBoardKit.show(player, Tab.FRIENDS, "friends see " + id, person(player, id, said));
	}

	// ---------- Первый экран ----------

	private static String list(Player player, int asked, String said)
	{
		final Map<Integer, Known> known = new HashMap<>();
		final List<Face> all = new ArrayList<>();
		for (int id : player.getFriendList())
		{
			final String name = CharInfoTable.getInstance().getNameById(id);
			if ((name != null) && !PhantomBiography.hidden(name))
			{
				all.add(new Face(id, name, online(player, id) != null ? 0 : 2));
			}
		}
		final boolean friends = !all.isEmpty();
		for (Known one : PhantomBoardPeople.known(player))
		{
			if (online(player, one.id()) != null)
			{
				known.put(one.id(), one);
				all.add(new Face(one.id(), one.name(), 1));
			}
		}
		final List<Face> faces = PhantomBoardPick.faces(all);
		final StringBuilder sb = new StringBuilder(8192);
		sb.append(PhantomBoard.title(t("Друзья", "Friends"), t("Кто в игре и с кем сходить", "Who is online and who to go with"))).append(PhantomBoardKit.said(said));
		if (faces.isEmpty())
		{
			sb.append(PhantomBoard.box(t("Друзья", "Friends"), t("Друзей пока нет, зато рядом качаются такие же. Позови любого: сходите вместе, и он появится здесь сам.", "No friends yet, but others like you hunt nearby. Invite anyone: hunt together, and they will show up here.")));
		}
		else
		{
			final int page = PhantomBoardPick.page(asked, faces.size(), LIST);
			final List<String> rows = new ArrayList<>();
			for (Face face : PhantomBoardPick.sheet(faces, page, LIST))
			{
				rows.add(face(player, face, known.get(face.id())));
			}
			final long online = faces.stream().filter(face -> face.part() == 0).count();
			sb.append(PhantomBoard.box(friends ? t("Друзей в игре: ", "Friends online: ") + online : t("Новые знакомые", "New acquaintances"), PhantomBoardSheet.list(rows) + PhantomBoardSheet.pager(page, faces.size(), LIST, FRIENDS)));
		}
		final Set<Integer> listed = faces.stream().map(Face::id).collect(Collectors.toCollection(HashSet::new));
		final List<String> together = together(player);
		// Со всеми тремя строчками внизу третья пешка на экран уже не влезает.
		final int most = faces.isEmpty() ? NEAR_ALONE : together.size() > 2 ? NEAR - 1 : NEAR;
		return sb.append(near(player, listed, most)).append(together.isEmpty() ? "" : PhantomBoard.box("", PhantomBoardSheet.list(together))).toString();
	}

	private static String face(Player player, Face face, Known known)
	{
		final String name = PhantomBoardKit.name(face.name(), 16);
		if (face.part() == 2)
		{
			return PhantomBoardSheet.row(PhantomBoardSheet.text(145, PhantomBoard.note(name)), PhantomBoardSheet.text(180, PhantomBoard.note(t("не в игре", "offline"))), PhantomBoardSheet.act(180, "<img src=\"L2UI.SquareBlank\" width=1 height=21>"));
		}
		final Player other = online(player, face.id());
		return people(face.id(), name, other == null ? 0 : other.getLevel(), known != null ? word(known.kind()) : doing(player, other));
	}

	private static String people(int id, String name, int level, String about)
	{
		return PhantomBoardSheet.row(PhantomBoardSheet.text(115, PhantomBoardSheet.name(name, FRIENDS + " see " + id)), PhantomBoardSheet.text(30, String.valueOf(level)), PhantomBoardSheet.text(180, PhantomBoard.note(about)), PhantomBoardSheet.act(85, PhantomBoardSheet.small(t("Позвать", "Invite"), FRIENDS + " call " + id, 80)), PhantomBoardSheet.act(95, PhantomBoardSheet.small(t("Написать", "Write"), FRIENDS + " see " + id, 85)));
	}

	/** Пешки, с которыми опыт в пати пойдёт: занятых не прячем, но свободные первыми. */
	private static String near(Player player, Set<Integer> listed, int most)
	{
		final Map<Integer, Pawn> pawns = PhantomBoardPeople.sum().pawns();
		final List<Near> all = new ArrayList<>();
		for (Pawn pawn : pawns.values())
		{
			if (!listed.contains(pawn.id()) && (pawn.id() != player.getObjectId()))
			{
				all.add(new Near(pawn.id(), pawn.level(), pawn.free(), (int) Math.hypot(player.getX() - pawn.x(), player.getY() - pawn.y())));
			}
		}
		final List<Near> near = PhantomBoardPick.near(all, player.getLevel(), most);
		if (near.isEmpty())
		{
			return PhantomBoard.box(t("Рядом с твоим уровнем", "Near your level"), PhantomBoardSheet.deed(PhantomBoard.note(t("Твоего уровня сейчас никого в игре.", "Nobody of your level is online.")), PhantomBoardSheet.small(t("Все пешки", "All hunters"), "_bbshubhunters all 0", 100), 100));
		}
		final List<String> rows = new ArrayList<>();
		for (Near one : near)
		{
			final Pawn pawn = pawns.get(one.id());
			rows.add(people(pawn.id(), PhantomBoardKit.name(pawn.name(), 16), pawn.level(), doing(pawn, 26)));
		}
		return PhantomBoard.box(t("Рядом с твоим уровнем", "Near your level"), PhantomBoardSheet.list(rows));
	}

	/** Недавние встречи и консты: по строке, подробности — на своих страницах. Напарники и пешки стоят в меню слева. */
	private static List<String> together(Player player)
	{
		final List<String> rows = new ArrayList<>();
		if (PhantomBoardTown.recent())
		{
			final String recent = PhantomRecent.history(player).select("long").stream().filter(row -> !PhantomBiography.hidden(row.name())).limit(RECENT).map(row -> PhantomBoardKit.name(row.name(), 16)).collect(Collectors.joining(", "));
			if (!recent.isEmpty())
			{
				rows.add(PhantomBoardSheet.deed(PhantomBoard.note(t("Недавно вместе: ", "Played together: ")) + recent, PhantomBoardSheet.small(t("Все встречи", "All of them"), "_bbshubrecent", 110), 110));
			}
		}
		if (PhantomConsta.enabled())
		{
			final Consta own = PhantomConsta.getInstance().of(player);
			final long open = PhantomConsta.getInstance().all().stream().filter(one -> PhantomConsta.freeLive(one) > 0).count();
			if ((own != null) || (open > 0))
			{
				rows.add(PhantomBoardSheet.deed(own != null ? t("Твоя конста собирается ", "Your static party meets ") + PhantomConsta.nextTime(own, System.currentTimeMillis(), true) : t("Консты с местом для тебя: ", "Static parties with a seat for you: ") + open, PhantomBoardSheet.small(t("Консты", "Parties"), CONSTA, 110), 110));
			}
		}
		final int ignored = ignored(player).size();
		if (ignored > 0)
		{
			rows.add(PhantomBoardSheet.deed(PhantomBoard.note(t("В чёрном списке: ", "On your ignore list: ") + ignored), PhantomBoardSheet.small(t("Чёрный список", "Ignore list"), FRIENDS + " ignore", 110), 110));
		}
		return rows;
	}

	/** Имена из чёрного списка — те, что доска вправе назвать; они же и в счёте. */
	private static List<String> ignored(Player player)
	{
		final List<String> names = new ArrayList<>();
		for (int id : player.getBlockList().getBlockList())
		{
			final String name = CharInfoTable.getInstance().getNameById(id);
			if ((name != null) && !PhantomBiography.hidden(name))
			{
				names.add(name);
			}
		}
		names.sort(String.CASE_INSENSITIVE_ORDER);
		return names;
	}

	/** Чёрный список: только посмотреть, добавляют и убирают командами чата. */
	private static String ignore(Player player, int asked)
	{
		final List<String> names = ignored(player);
		final int page = PhantomBoardPick.page(asked, names.size(), IGNORED);
		final List<String> rows = new ArrayList<>();
		final List<String> shown = PhantomBoardPick.sheet(names, page, IGNORED);
		for (int i = 0; i < shown.size(); i += 2)
		{
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(253, PhantomBoardKit.name(shown.get(i), 16)), PhantomBoardSheet.text(252, (i + 1) < shown.size() ? PhantomBoardKit.name(shown.get(i + 1), 16) : "")));
		}
		return PhantomBoard.title(t("Чёрный список", "Ignore list"), t("Их слова до тебя не доходят. Добавить: /block имя, убрать: /unblock имя", "You do not hear them. To add: /block name, to remove: /unblock name")) + PhantomBoard.box("", rows.isEmpty() ? PhantomBoard.note(t("Здесь никого.", "Nobody here.")) : String.join(PhantomBoardSheet.thin(), rows) + PhantomBoardSheet.pager(page, names.size(), IGNORED, FRIENDS + " ignore")) + PhantomBoardSheet.buttons(PhantomBoard.button(t("К друзьям", "To friends"), FRIENDS, 130));
	}

	/** Кого видно в игре: не скрывшийся, не в чёрном списке, не лавка без хозяина. Незнакомого живого по чужому номеру не выдаём вовсе. */
	private static Player online(Player viewer, int id)
	{
		final Player other = World.getPlayer(id);
		return PhantomRecent.visible(viewer, other) && PhantomBoardPeople.shown(other) && (PhantomManager.getInstance().isPhantom(other) || !other.isInOfflineMode()) && (look(viewer, other) != Look.NONE) ? other : null;
	}

	private static Look look(Player viewer, Player other)
	{
		final int id = other.getObjectId();
		final boolean pawn = PhantomManager.getInstance().isPhantom(other);
		final boolean friend = viewer.getFriendList().contains(id);
		final boolean party = other.isInParty() && (other.getParty() == viewer.getParty());
		return PhantomBoardPick.look(pawn, friend, party, !pawn && PhantomRecent.history(viewer).select("all").stream().anyMatch(row -> (row.id() == id) && row.name().equals(other.getName())));
	}

	private static String doing(Player viewer, Player other)
	{
		final Pawn pawn = other == null ? null : PhantomBoardPeople.sum().pawns().get(other.getObjectId());
		if (pawn != null)
		{
			return doing(pawn, 26);
		}
		if ((other == null) || (look(viewer, other) != Look.FULL))
		{
			return "";
		}
		return (other.isInParty() && (other.getParty() == viewer.getParty())) ? t("в твоей пати", "in your party") : t("рядом: ", "near ") + PhantomBoardPick.town(MapRegionData.getInstance().getClosestTownName(other), PhantomSpeech.en());
	}

	/** Где пешка и что делает, одной строкой. */
	static String doing(Pawn pawn, int most)
	{
		final String town = PhantomBoardPick.town(pawn.town(), PhantomSpeech.en());
		if (pawn.dead())
		{
			return t("убили, встаёт", "dead, getting up");
		}
		if (pawn.store())
		{
			return t("в лавке: ", "in a store: ") + town;
		}
		if (!pawn.hunts())
		{
			return (pawn.party() ? t("в пати, ", "in a party, ") : t("в городе: ", "in town: ")) + town;
		}
		return PhantomBoardKit.name(PhantomText.spotName(pawn.spot().name), pawn.party() ? most - 8 : most).replace(" ·…", "…") + (pawn.party() ? t(", в пати", ", in a party") : "");
	}

	/** За что пешка помнит игрока. */
	private static String word(PhantomRelations.Kind kind)
	{
		return switch (kind)
		{
			case HUNTED -> t("били мобов вместе", "you hunted together");
			case HEALED -> t("помнит твой хил", "remembers your heal");
			case REVIVED -> t("помнит твой рес", "remembers your resurrection");
			case BUFFED -> t("помнит твой баф", "remembers your buff");
			case SAVED, DEFENDED, CLAN_HELP -> t("помнит твою помощь", "remembers your help");
			case GIFTED -> t("помнит твой подарок", "remembers your gift");
			case SOLD -> t("была сделка с тобой", "traded with you");
			case DUEL_WIN, DUEL_LOSS -> t("бились на дуэли", "had a duel with you");
			case PROMISE_KEPT, MEETING_KEPT -> t("вы встретились, как договорились", "you met as agreed");
			case APOLOGIZED, RECONCILED -> t("вы помирились", "you made peace");
			case RESPECTED -> t("честный соперник", "a fair rival");
			default -> t("вы знакомы", "you have met");
		};
	}

	// ---------- Один человек ----------

	private static String person(Player player, int id, String said)
	{
		final Player other = online(player, id);
		if (other == null)
		{
			return PhantomBoard.title(t("Друзья", "Friends"), "") + PhantomBoardKit.said(said) + PhantomBoard.box("", t("Сейчас не в игре.", "Not online right now.")) + PhantomBoardSheet.buttons(PhantomBoard.button(t("К друзьям", "To friends"), FRIENDS, 130));
		}
		final boolean hunter = PhantomRelations.isHunter(other);
		final Known known = PhantomBoardPeople.known(player).stream().filter(one -> one.id() == id).findFirst().orElse(null);
		final boolean friend = player.getFriendList().contains(id);
		final String name = PhantomBoardKit.name(other.getName(), 16);
		final StringBuilder sb = new StringBuilder(4096);
		final boolean full = look(player, other) == Look.FULL;
		sb.append(PhantomBoard.title(name, !full ? t("Вы играли вместе", "You played together") : other.getLevel() + t(" уровень, ", " level, ") + PhantomUi.className(other) + (other.getClan() == null ? "" : t(", клан ", ", clan ") + PhantomBoardKit.name(other.getClan().getName(), 16)))).append(PhantomBoardKit.said(said));
		sb.append(!full ? "" : PhantomBoard.box("", doing(player, other) + (friend ? "<br1>" + PhantomBoard.color(PhantomBoard.GOOD, t("У тебя в друзьях", "On your friend list")) : "") + (known == null ? "" : "<br1>" + PhantomBoard.note(word(known.kind()) + ", " + PhantomBoardKit.day(known.at())))));
		sb.append(PhantomBoardSheet.buttons(PhantomBoard.button(t("Позвать в пати", "Invite to party"), FRIENDS + " call " + id, 130), friend ? "" : PhantomBoard.button(t("В друзья", "Add friend"), FRIENDS + " add " + id, 110), hunter && PhantomBiography.enabled() ? PhantomBoard.button(t("История", "Story"), FRIENDS + " story " + id, 110) : ""));
		sb.append(PhantomBoard.box(t("Написать", "Write"), PhantomBoardSheet.row("<td width=395><edit var=\"msg\" width=385 height=15></td>", PhantomBoardSheet.act(110, PhantomBoardSheet.small(t("Отправить", "Send"), FRIENDS + " say " + id + " $msg", 100)))));
		return sb.append(hunter ? pacts(player, other) : "").append(PhantomBoardSheet.buttons(PhantomBoard.button(t("К друзьям", "To friends"), FRIENDS, 130))).toString();
	}

	/** Уговор качаться вместе ({@link PhantomPact}): что сейчас и что можно попросить. */
	private static String pacts(Player player, Player hunter)
	{
		if (!PhantomPact.enabled())
		{
			return "";
		}
		final String mode = PhantomPact.getInstance().mode(hunter.getName(), player);
		final String now = switch (mode)
		{
			case "pause" -> t("Без тебя опыт не набирает.", "Gains no experience without you.");
			case "slow" -> t("Без тебя качается медленнее.", "Levels slower without you.");
			case "gap" -> t("Далеко вперёд без тебя не уйдёт.", "Will not get far ahead of you.");
			default -> t("Можно попросить не убегать вперёд, пока тебя нет.", "You can ask not to run ahead while you are away.");
		};
		final String command = FRIENDS + " pact " + hunter.getObjectId() + " ";
		final List<String> buttons = new ArrayList<>();
		for (String[] one : new String[][]
		{
			{ "pause", t("Ждать меня", "Wait for me") },
			{ "slow", t("Медленнее", "Slow down") },
			{ "gap", t("Не отрываться", "Stay close") },
			{ "free", t("Как обычно", "Own pace") }
		})
		{
			if (one[0].equals("free") ? !mode.isEmpty() : !mode.equals(one[0]))
			{
				buttons.add(PhantomBoardSheet.small(one[1], command + one[0], PhantomBoardSheet.width(4)));
			}
		}
		return PhantomBoard.box(t("Качаться вместе", "Level together"), PhantomBoard.note(now) + PhantomBoardSheet.gap(7) + PhantomBoardSheet.grid(buttons, 4));
	}

	// ---------- Действия ----------

	private static String gone()
	{
		return t("Сейчас не в игре.", "Not online right now.");
	}

	private static String busy(Player player)
	{
		return player.isProcessingRequest() ? t("Ты ещё ждёшь ответа на прошлое приглашение.", "You are still waiting for an answer to your last invitation.") : PhantomBoardKit.waits(player);
	}

	private static String call(Player player, int id)
	{
		final Player other = online(player, id);
		final String busy = other == null ? gone() : busy(player);
		if (busy != null)
		{
			return busy;
		}
		final String name = PhantomBoardKit.name(other.getName(), 16);
		if (other.isInParty() && (other.getParty() == player.getParty()))
		{
			return name + t(" уже в твоей пати.", " is already in your party.");
		}
		RequestJoinParty.invite(player, other, PartyDistributionType.BY_TURN);
		return other.isInParty() && (other.getParty() == player.getParty()) ? name + t(" в твоей пати.", " joined your party.") : t("Приглашение ушло: ", "Invitation sent: ") + name + t(". Ответ в чате.", ". The answer is in chat.");
	}

	private static String add(Player player, int id)
	{
		final Player other = online(player, id);
		final String busy = other == null ? gone() : busy(player);
		if (busy != null)
		{
			return busy;
		}
		RequestFriendInvite.invite(player, other);
		return t("Просьба в друзья ушла, ответ придёт в чат.", "Friend request sent, the answer will come in chat.");
	}

	/** Обычная личка: запрет чата, чёрный список и ответ пешки — как в самом чате. Точка в начале — команда, не разговор; пустое поле клиент присылает своим именем. */
	private static String say(Player player, int id, String[] args)
	{
		final String joined = args.length < 3 ? "" : String.join(" ", List.of(args).subList(2, args.length)).strip();
		final String text = joined.length() > MESSAGE ? joined.substring(0, MESSAGE) : joined;
		if (text.isEmpty() || text.equals("$msg") || text.startsWith(".") || (text.indexOf(8) >= 0))
		{
			return t("Напиши что-нибудь в поле.", "Write something in the field.");
		}
		final Player other = online(player, id);
		final String busy = other == null ? gone() : player.isChatBanned() ? t("Чат у тебя закрыт.", "Your chat is banned.") : PhantomBoardKit.waits(player);
		if (busy != null)
		{
			return busy;
		}
		ChatHandler.getInstance().getHandler(ChatType.WHISPER).onChat(ChatType.WHISPER, player, other.getName(), text);
		return t("Отправлено, ответ придёт в чат.", "Sent, the answer will come in chat.");
	}

	private static String pact(Player player, int id, String mode)
	{
		final Player other = online(player, id);
		final String busy = (other == null) || !PhantomRelations.isHunter(other) ? gone() : PhantomBoardKit.waits(player);
		if (busy != null)
		{
			return busy;
		}
		if (mode.equals("free"))
		{
			return PhantomPact.getInstance().cancel(other.getName(), player) ? t("Теперь качается как обычно.", "Back to the usual pace.") : "";
		}
		return switch (PhantomPact.getInstance().make(other, player, mode))
		{
			case MADE -> t("Договорились.", "Agreed.");
			case TAKEN -> t("Уже ждёт другого друга.", "Already waits for someone else.");
			case REFUSED -> t("Не хочет: осталась обида.", "Holds a grudge and refuses.");
			case MANY -> t("Тебя уже ждут восемь друзей.", "Eight friends already wait for you.");
			case OFF -> t("Так договориться нельзя.", "Not available.");
		};
	}

	/** История открывается своим окном, а доска остаётся на той же странице. */
	private static String story(Player player, int id)
	{
		final Player other = online(player, id);
		final IVoicedCommandHandler handler = VoicedCommandHandler.getInstance().getHandler("bio");
		if ((other == null) || (handler == null))
		{
			return other == null ? gone() : t("Истории пешек выключены.", "Hunters' stories are off.");
		}
		handler.onCommand("bio", player, other.getName());
		return t("История открыта в окне рядом.", "The story is open in a window nearby.");
	}

	// ---------- Консты ----------

	private static String consta(Player player, String[] args)
	{
		if (!PhantomConsta.enabled())
		{
			return PhantomBoard.title(t("Консты", "Static parties"), "") + PhantomBoard.box("", t("Консты выключены в настройках этого мира.", "Static parties are off in this world's settings."));
		}
		final PhantomConsta constas = PhantomConsta.getInstance();
		final String action = PhantomBoardKit.word(args, 1);
		if (List.of("join", "come", "skip", "leave").contains(action))
		{
			final String busy = PhantomBoardKit.busy(player);
			if (busy != null)
			{
				return PhantomBoardKit.show(player, Tab.FRIENDS, "friends consta", constas(player, 0, busy));
			}
		}
		return switch (action)
		{
			case "show" -> one(player, PhantomBoardKit.number(args, 2), "");
			case "join" ->
			{
				final int id = PhantomBoardKit.number(args, 2);
				yield PhantomBoardKit.show(player, Tab.FRIENDS, "friends consta show " + id, one(player, id, joined(constas.apply(player, id))));
			}
			case "come" -> own(player, switch (constas.come(player))
			{
				case ASKED -> t("Лидер кинул тебе приглашение в пати.", "The leader sent you a party invitation.");
				case ENEMY -> t("Кто-то из собравшихся с тобой враждует, поэтому не позовут. Место пока твоё.", "Someone there holds a grudge against you, so no invitation. The seat is still yours.");
				default -> t("Сейчас позвать некуда: конста не собрана или ты уже в пати.", "Nowhere to invite you now: the party is not gathered or you are already in one.");
			});
			case "skip" -> own(player, constas.skip(player) ? t("Сегодня тебя больше не зовут. Место твоё, вечер — пропуск.", "You are excused today. The seat is yours, the evening is a miss.") : t("Сегодня тебя и так не ждут.", "They do not expect you today anyway."));
			case "leave" -> PhantomBoardKit.word(args, 2).equals("yes") ? PhantomBoardKit.show(player, Tab.FRIENDS, "friends consta", constas(player, 0, constas.leave(player) ? t("Ты больше не в консте.", "You left the static party.") : t("Ты не в консте.", "You are not in a static party."))) : sure();
			default -> constas(player, PhantomBoardKit.number(args, 1), "");
		};
	}

	private static String own(Player player, String said)
	{
		final Consta own = PhantomConsta.getInstance().of(player);
		return own == null ? PhantomBoardKit.show(player, Tab.FRIENDS, "friends consta", constas(player, 0, said)) : PhantomBoardKit.show(player, Tab.FRIENDS, "friends consta show " + own.id, one(player, own.id, said));
	}

	private static String sure()
	{
		return PhantomBoard.title(t("Консты", "Static parties"), "") + PhantomBoard.box("", t("Выйти из консты насовсем? Место отдадут.", "Leave the static party for good? Your seat will go to someone else.")) + PhantomBoardSheet.buttons(PhantomBoard.button(t("Выйти", "Leave"), CONSTA + " leave yes", 110), PhantomBoard.button(t("Остаться", "Stay"), CONSTA, 110));
	}

	private static String joined(PhantomConsta.Answer answer)
	{
		return switch (answer)
		{
			case TAKEN -> t("Тебя взяли, место твоё.", "You are in, the seat is yours.");
			case TRIAL -> t("Тебя взяли на пробу: сходи с ними один вечер, и место твоё.", "You are in on trial: go with them for one evening, and the seat is yours.");
			case ALREADY -> t("Ты уже в консте.", "You are already in a static party.");
			case FULL -> t("Свободных мест для игроков нет.", "No free seats for players.");
			case LEVEL -> t("Твой уровень слишком далёк от их уровня.", "Your level is too far from theirs.");
			case REFUSED -> t("Отказали: у кого-то из них на тебя обида.", "Refused: one of them holds a grudge against you.");
			case TWIN -> t("В этой консте уже есть твой персонаж.", "Your other character is already in this party.");
			default -> t("Консты выключены.", "Static parties are off.");
		};
	}

	private static double level(Consta consta)
	{
		return consta.seats.stream().mapToInt(seat -> seat.level).average().orElse(0);
	}

	/** Своя первой, потом те, где есть место, ближние по уровню раньше. */
	private static String constas(Player player, int asked, String said)
	{
		final Consta own = PhantomConsta.getInstance().of(player);
		final List<Consta> all = new ArrayList<>(PhantomConsta.getInstance().all());
		all.removeIf(one -> PhantomBiography.hidden(one.leader));
		all.sort(Comparator.comparing((Consta one) -> (own == null) || (one.id != own.id)).thenComparing(one -> PhantomConsta.freeLive(one) <= 0).thenComparingDouble(one -> Math.abs(level(one) - player.getLevel())).thenComparingInt(one -> one.id));
		final String title = PhantomBoard.title(t("Консты", "Static parties"), t("Постоянная пати: одни и те же люди три вечера в неделю", "The same people, three evenings a week")) + PhantomBoardKit.said(said);
		if (all.isEmpty())
		{
			return title + PhantomBoard.box("", t("Пока ни одной: они складываются сами из тех, кто часто играет вместе.", "None yet: they form by themselves from people who often play together.")) + PhantomBoardSheet.buttons(PhantomBoard.button(t("К друзьям", "To friends"), FRIENDS, 130));
		}
		final int page = PhantomBoardPick.page(asked, all.size(), CONSTAS);
		final long now = System.currentTimeMillis();
		final List<String> rows = new ArrayList<>();
		for (Consta one : PhantomBoardPick.sheet(all, page, CONSTAS))
		{
			final boolean mine = (own != null) && (one.id == own.id);
			final int free = PhantomConsta.freeLive(one);
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(120, mine ? PhantomBoardSheet.good(PhantomBoardKit.name(one.leader, 16)) : PhantomBoardSheet.gold(PhantomBoardKit.name(one.leader, 16))), PhantomBoardSheet.text(125, PhantomConsta.week(one, now)), PhantomBoardSheet.text(65, t("ур. ", "lv. ") + Math.round(level(one))), PhantomBoardSheet.text(85, mine ? PhantomBoardSheet.good(t("твоя", "yours")) : free > 0 ? t("мест ", "seats ") + free : PhantomBoard.note(t("мест нет", "full"))), PhantomBoardSheet.act(110, PhantomBoardSheet.small(t("Подробнее", "Details"), CONSTA + " show " + one.id, 100))));
		}
		return title + PhantomBoard.box("", PhantomBoardSheet.list(rows) + PhantomBoardSheet.pager(page, all.size(), CONSTAS, CONSTA));
	}

	private static String one(Player player, int id, String said)
	{
		final PhantomConsta constas = PhantomConsta.getInstance();
		final Consta consta = constas.all().stream().filter(one -> one.id == id).findFirst().orElse(null);
		if (consta == null)
		{
			return constas(player, 0, said.isEmpty() ? t("Такой консты больше нет.", "This static party is gone.") : said);
		}
		final long now = System.currentTimeMillis();
		final Consta own = constas.of(player);
		final List<String> rows = new ArrayList<>();
		for (Seat seat : consta.seats)
		{
			if (PhantomBiography.hidden(seat.name))
			{
				continue;
			}
			final String role = switch (seat.role)
			{
				case TANK -> t("танк", "tank");
				case HEALER -> t("лекарь", "healer");
				case BUFFER -> t("баффер", "buffer");
				default -> t("урон", "damage");
			};
			final String state = seat.trial ? t("на пробу", "on trial") : seat.missed > 0 ? t("пропусков ", "missed ") + seat.missed : PhantomConsta.player(seat) != null ? PhantomBoard.color(PhantomBoard.GOOD, t("в игре", "online")) : "";
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(175, seat.live ? PhantomBoardSheet.gold(PhantomBoardKit.name(seat.name, 16)) : PhantomBoardKit.name(seat.name, 16)), PhantomBoardSheet.text(110, PhantomBoard.note(role)), PhantomBoardSheet.text(80, String.valueOf(seat.level)), PhantomBoardSheet.text(140, state)));
		}
		final String meets = t("Сборы: ", "Evenings: ") + PhantomConsta.week(consta, now) + ". " + (consta.open != 0 ? PhantomBoard.color(PhantomBoard.GOOD, t("Сейчас играют.", "Playing right now.")) : t("Ближайший: ", "Next: ") + PhantomConsta.nextTime(consta, now, true) + ".");
		final String goal = consta.goal == PhantomConstaModel.Goal.LEVEL ? t("Цель: всем дорасти до уровня ", "Goal: everyone reaches level ") + consta.target : t("Цель: собраться вечеров ", "Goal: evenings together ") + consta.evenings + " / " + consta.target;
		final boolean mine = (own != null) && (own.id == id);
		final boolean gathers = mine && (consta.open != 0) && !player.isInParty();
		final String doors = PhantomBoardSheet.buttons(gathers ? PhantomBoard.button(t("Позвать меня", "Invite me"), CONSTA + " come", 120) : "", gathers ? PhantomBoard.button(t("Сегодня без меня", "Skip today"), CONSTA + " skip", 140) : "", mine ? PhantomBoard.button(t("Уйти", "Leave"), CONSTA + " leave", 90) : (own == null) && (PhantomConsta.freeLive(consta) > 0) ? PhantomBoard.button(t("Попроситься", "Ask to join"), CONSTA + " join " + id, 130) : "", PhantomBoard.button(t("Все консты", "All parties"), CONSTA, 120));
		return PhantomBoard.title(t("Конста, лидер ", "Static party of ") + PhantomBoardKit.name(consta.leader, 16), meets) + PhantomBoardKit.said(said) + PhantomBoard.box(goal, String.join(PhantomBoardSheet.thin(), rows)) + doors;
	}
}
