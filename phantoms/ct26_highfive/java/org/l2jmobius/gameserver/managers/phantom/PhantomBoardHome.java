// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.stat.PlayerStat;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Meeting;
import org.l2jmobius.gameserver.managers.world.BoardTasks;
import org.l2jmobius.gameserver.network.serverpackets.PledgeCrest;
import org.l2jmobius.gameserver.util.HtmlUtil;

/**
 * L2Hub: доска Alt+B, главная (docs/BOARD.md): кто ты, что нового, что делать прямо сейчас и что было, пока тебя не было. Всё — из данных мира: нет данных, нет и строки.
 * <p>
 * {@code _bbspage home}, {@code home buffers [call <пешка>]} — позвать бафера, {@code home probe} — проба клиента: GM или {@code HuntersSelfTest = BOARDPROBE}.
 */
final class PhantomBoardHome implements PhantomBoard.Page
{
	static final PhantomBoardHome INSTANCE = new PhantomBoardHome();

	/** До этого уровня вместо «Твоего дня» — «С чего начать». */
	private static final int NOVICE = 20;
	private static final int BUFFERS = 8;

	/** Шаги новичка: сделанный исчезает. */
	enum Step
	{
		KIT,
		SPOT,
		FRIEND,
		/** Не дело, а веха: по ней одной новичком не считаем. */
		PROFESSION
	}

	private PhantomBoardHome()
	{
	}

	@Override
	public boolean tall(String[] args)
	{
		return (args.length > 0) && args[0].equals("probe");
	}

	@Override
	public String html(Player player, String[] args)
	{
		final boolean en = PhantomSpeech.en();
		final String what = args.length > 0 ? args[0] : "";
		if (what.equals("probe") && (player.isGM() || probing()))
		{
			return (args.length > 1) && args[1].equals("art") ? probeArt(player) : probe(en);
		}
		if (what.equals("buffers"))
		{
			return buffers(player, (args.length > 2) && args[1].equals("call") ? args[2] : "", en);
		}
		final StringBuilder sb = new StringBuilder(6144);
		sb.append(PhantomBoard.gap(10)).append(hero(player, en)).append(PhantomBoard.gap(8)).append(bars(player, en)).append(PhantomBoard.gap(12)).append(tiles(player, en)).append(PhantomBoard.gap(12));
		// Орда у ворот важнее новостей: карточка встаёт на их место, и страница не становится выше окна.
		final String horde = PhantomHorde.news();
		sb.append(horde.isEmpty() ? "" : PhantomBoard.box(en ? "The horde" : "Орда", PhantomBoard.color(PhantomBoard.HOT, PhantomBoard.clean(horde)))).append(today(player, en)).append(horde.isEmpty() ? news(player, en) : "");
		return sb.append(probing() ? PhantomBoard.button("Проба клиента", "_bbspage home probe", 160) : "").toString();
	}

	/** Проба клиента открыта всем: автор мира в игре не GM. */
	static boolean probing()
	{
		return "BOARDPROBE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
	}

	// ---------- Герой ----------

	private static String hero(Player player, boolean en)
	{
		final LocalDateTime now = LocalDateTime.now();
		final int day = PhantomWorldTime.today();
		final Clan clan = player.getClan();
		return "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td width=46><img src=\"" + (player.isMageClass() ? "icon.etc_crystal_ball_gold_i00" : "icon.weapon_sword_of_miracle_i00") + "\" width=32 height=32></td>" //
			+ "<td fixwidth=319><font name=\"hs12\" color=\"" + PhantomBoard.GOLD + "\">" + PhantomBoard.clean(player.getName()) + "</font><br1>" + PhantomBoard.color(PhantomBoard.TEXT, PhantomUi.className(player) + ", " + (en ? "level " + player.getLevel() : player.getLevel() + "-й уровень") + (clan == null ? "" : (en ? ", clan " : ", клан ") + PhantomBoard.clean(clan.getName()))) + "</td>" //
			+ "<td fixwidth=160 align=right>" + (day > 0 ? PhantomBoard.color(PhantomBoard.GOLD, (en ? "World day " : "День мира ") + day) + "<br1>" : "") + PhantomBoard.note(now.format(DateTimeFormatter.ofPattern(en ? "MMMM d" : "d MMMM", en ? Locale.ENGLISH : Locale.of("ru"))) + ", " + dayPart(now.getHour(), en)) + "</td></tr></table>";
	}

	static String dayPart(int hour, boolean en)
	{
		return hour < 5 ? (en ? "night" : "ночь") : hour < 12 ? (en ? "morning" : "утро") : hour < 17 ? (en ? "afternoon" : "день") : hour < 23 ? (en ? "evening" : "вечер") : (en ? "night" : "ночь");
	}

	/** Опыт внутри уровня в процентах; на последнем уровне полоса полная. */
	static int percent(long now, long from, long to)
	{
		return to <= from ? 100 : (int) Math.clamp(((now - from) * 100) / (to - from), 0, 99);
	}

	private static String bars(Player player, boolean en)
	{
		final ExperienceData table = ExperienceData.getInstance();
		final int level = player.getLevel();
		final int exp = level >= (table.getMaxLevel() - 1) ? 100 : percent(player.getExp(), table.getExpForLevel(level), table.getExpForLevel(level + 1));
		final boolean vitality = PlayerConfig.ENABLE_VITALITY;
		final int points = vitality ? (int) ((player.getStat().getVitalityPoints() * 100L) / PlayerStat.MAX_VITALITY_POINTS) : 0;
		return "<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr><td fixwidth=270 height=18>" + PhantomBoard.color(PhantomBoard.TEXT, (en ? "Experience " : "Опыт ") + exp + " %") + "</td><td fixwidth=255>" + (vitality ? PhantomBoard.color(PhantomBoard.TEXT, vitality(points, player.getStat().getVitalityMultiplier(), en)) : "") + "</td></tr>" //
			+ "<tr><td width=270>" + PhantomBoardRows.gauge(255, exp, "EXP") + "</td><td width=255>" + (vitality ? PhantomBoardRows.gauge(255, points, "MP") : "") + "</td></tr></table>";
	}

	/** «Виталити 45 %: опыт ×2»; множитель — тот, что сервер применяет сейчас. */
	static String vitality(int percent, double multiplier, boolean en)
	{
		final String times = multiplier == Math.rint(multiplier) ? String.valueOf((int) multiplier) : String.format(Locale.ROOT, "%.1f", multiplier);
		final String head = percent >= 100 ? (en ? "Vitality is full" : "Виталити полная") : (en ? "Vitality " : "Виталити ") + percent + " %";
		return multiplier <= 1 ? head + (en ? ", rest in town" : ", отдохни в городе") : head + (en ? ": experience x" : ": опыт x") + times;
	}

	// ---------- Плитки ----------

	private static String tiles(Player player, boolean en)
	{
		final StringBuilder sb = new StringBuilder("<table width=" + PhantomBoard.INNER + " cellpadding=0 cellspacing=0><tr>");
		final List<String> tiles = new ArrayList<>();
		if (PhantomBoardTown.buffs())
		{
			tiles.add(tile("icon.skill1068", en ? "Full buff" : "Фуллбаф", en ? "at once, by class" : "сразу, по классу", "_bbshubbuff set auto"));
		}
		else
		{
			final int ready = PhantomBoardFolk.buffers(player, BUFFERS + 1).size();
			tiles.add(tile("icon.skill1068", en ? "Find a buffer" : "Найти бафера", ready == 0 ? (en ? "all are busy" : "сейчас все заняты") : (en ? "will come: " : "придут: ") + (ready > BUFFERS ? BUFFERS + "+" : ready), "_bbspage home buffers"));
		}
		final HuntSpot spot = spot(HuntSpotData.getInstance().getSpots(), player);
		if (PhantomBoardTown.teleports())
		{
			final int price = CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE;
			tiles.add(tile("icon.etc_scroll_of_return_i00", en ? "Teleport" : "Телепорт", price > 0 ? money(price) : en ? "free" : "бесплатно", "_bbshubspots"));
		}
		else
		{
			tiles.add(tile("icon.etc_map_yellow_i00", en ? "Where to hunt" : "Куда качаться", spot == null ? (en ? "spots by level" : "споты по уровню") : (en ? "monsters " : "мобы ") + spot.min + "–" + spot.max, "_bbspage lands"));
		}
		final List<String> online = friendsOnline(player);
		tiles.add(tile("icon.skill1059", en ? "Get a party" : "Позвать в пати", online.isEmpty() ? (en ? "who is around" : "кто сейчас рядом") : online.size() == 1 ? online.get(0) + (en ? " is on" : " в игре") : (en ? "friends on: " : "друзей в игре: ") + online.size(), "_bbspage friends"));
		if (PhantomBoardTown.on("TownGmShop"))
		{
			tiles.add(tile("icon.etc_adena_i00", en ? "GM Shop" : "GM-шоп", en ? "everything at once" : "всё в одном месте", "_bbshubshop"));
		}
		else
		{
			final int stores = PhantomBoardFolk.stores();
			tiles.add(tile("icon.etc_adena_i00", en ? "Market" : "Рынок", stores == 0 ? (en ? "no stores yet" : "лавок пока нет") : (en ? "stores: " : "лавок: ") + stores, "_bbspage lands market"));
		}
		for (int i = 0; i < tiles.size(); i++)
		{
			sb.append(i == 0 ? "" : "<td width=11>" + PhantomBoardClient.blank(11, 1) + "</td>").append("<td width=123 valign=top>").append(tiles.get(i)).append("</td>");
		}
		return sb.append("</tr></table>").toString();
	}

	/** Плитка: значок, под ним кнопка и одна строка пояснения, вокруг — воздух. */
	private static String tile(String icon, String label, String about, String bypass)
	{
		return "<table width=123 bgcolor=1B1A17 cellpadding=0 cellspacing=0><tr><td height=8></td></tr><tr><td align=center><table width=32 cellpadding=0 cellspacing=0><tr><td width=32 height=32 background=\"" + icon + "\"><button value=\" \" action=\"bypass " + bypass + "\" width=32 height=32 back=\"L2UI_CT1.ItemWindow_DF_Frame_Down\" fore=\"L2UI_CT1.ItemWindow_DF_Frame\"></td></tr></table></td></tr>" //
			+ "<tr><td height=6></td></tr><tr><td align=center>" + PhantomBoard.button(label, bypass, 111) + "</td></tr><tr><td height=4></td></tr><tr><td align=center>" + PhantomBoard.note(about) + "</td></tr><tr><td height=8></td></tr></table>";
	}

	private static String money(int price)
	{
		return String.format(Locale.US, "%,d", price).replace(',', ' ') + " " + PhantomBoardLands.currency();
	}

	private static List<String> friendsOnline(Player player)
	{
		final List<String> online = new ArrayList<>();
		for (int id : player.getFriendList())
		{
			final Player friend = World.getPlayer(id);
			if ((friend != null) && friend.isOnline() && !friend.isInvisible() && PhantomBoardPeople.shown(friend))
			{
				online.add(PhantomBoard.clean(friend.getName()));
			}
		}
		return online;
	}

	private static HuntSpot spot(List<HuntSpot> spots, Player player)
	{
		final String role = HuntSpotData.role(player);
		final int level = player.getLevel();
		return spots.stream().filter(spot -> fits(spot.min, spot.max, spot.level, level) && !spot.against(role)).min(Comparator.comparingDouble(spot -> Math.hypot(spot.entry.getX() - player.getX(), spot.entry.getY() - player.getY()))).orElse(null);
	}

	/** Мобы по силам и ещё дают опыт: середина спота около своего уровня, верх — не выше его больше чем на пять. */
	static boolean fits(int min, int max, int middle, int level)
	{
		return (middle >= (level - 5)) && (middle <= (level + 2)) && (max <= (level + 5)) && (min <= (level + 1));
	}

	/** Стоит на споте своего уровня. */
	private static boolean onSpot(Player player)
	{
		return HuntSpotData.getInstance().getSpots().stream().anyMatch(spot -> fits(spot.min, spot.max, spot.level, player.getLevel()) && (Math.hypot(spot.entry.getX() - player.getX(), spot.entry.getY() - player.getY()) <= (spot.radius * 1.5)));
	}

	// ---------- Карточки ----------

	/** Что новичку осталось сделать; веха профессии — всегда последней. */
	static List<Step> steps(int level, boolean kit, boolean onSpot, boolean alone)
	{
		final List<Step> steps = new ArrayList<>();
		if (level >= NOVICE)
		{
			return steps;
		}
		if (kit)
		{
			steps.add(Step.KIT);
		}
		if (!onSpot)
		{
			steps.add(Step.SPOT);
		}
		if (alone)
		{
			steps.add(Step.FRIEND);
		}
		if (!steps.isEmpty())
		{
			steps.add(Step.PROFESSION);
		}
		return steps;
	}

	/** Набор без грейда ещё не взят: ни сам, ни сундуком при входе ({@code L2HubKits}). */
	private static boolean kit(Player player)
	{
		return PhantomBoardTown.on("TownStarterKits") && !player.getVariables().getBoolean("L2HubKit_ng", false) && !player.getVariables().getBoolean("L2HubKitBox_ng", false);
	}

	/** Больше дел с воздухом на главную не входит: остальные — на своих вкладках. */
	private static final int DEEDS = 3;

	/** «С чего начать» новичку, остальным — «Твой день». */
	private static String today(Player player, boolean en)
	{
		final List<Step> steps = player.getLevel() < NOVICE ? steps(player.getLevel(), kit(player), onSpot(player), player.getFriendList().isEmpty() && !player.isInParty()) : List.of();
		final List<String> rows = new ArrayList<>();
		for (Step step : steps)
		{
			final String number = PhantomBoard.color(PhantomBoard.TEXT, (rows.size() + 1) + ". " + switch (step)
			{
				case KIT -> en ? "Take the starter kit" : "Возьми стартовый набор";
				case SPOT -> en ? "Go to a spot for your level" : "Иди на спот своего уровня";
				case FRIEND -> en ? "Find someone to hunt with" : "Найди, с кем качаться";
				case PROFESSION -> en ? "First profession comes at level 20" : "На 20-м уровне — первая профессия";
			});
			rows.add(switch (step)
			{
				case KIT -> deed(number, en ? "Take" : "Взять", "_bbshubkits");
				case SPOT -> deed(number, en ? "Show" : "Показать", PhantomBoardTown.teleports() ? "_bbshubspots" : "_bbspage lands");
				case FRIEND -> deed(number, en ? "Find" : "Найти", "_bbshubhunters near");
				case PROFESSION -> PhantomBoardRows.row(number, "", 0);
			});
		}
		if (!rows.isEmpty())
		{
			return PhantomBoard.box(en ? "Where to start" : "С чего начать", String.join("", rows.subList(0, Math.min(DEEDS, rows.size()))));
		}

		final Map<Integer, Long> waits = PhantomRequests.enabled() ? PhantomRequests.getInstance().waits(player) : Map.of();
		if (!waits.isEmpty())
		{
			final Map.Entry<Integer, Long> first = waits.entrySet().iterator().next();
			final ItemTemplate item = ItemData.getInstance().getTemplate(first.getKey());
			rows.add(deed(text(en ? "Brought for you" : "Тебе собрали") + (item == null ? "" : text(": " + PhantomBoard.clean(cut(item.getName(), 30)) + " x" + first.getValue())), en ? "Take" : "Забрать", "_bbspage mail wanted"));
		}
		final PhantomBoardSoon.Event event = PhantomBoardSoon.next(player);
		if ((event != null) && (event.open() || event.joined()))
		{
			final String title = text(PhantomBoard.clean(cut(event.title(), 38)) + ": ") + PhantomBoard.color(PhantomBoard.GOOD, event.joined() ? (en ? "you are in" : "ты записан") : en ? "sign-up is open" : "запись открыта");
			rows.add(event.joined() ? deed(title, en ? "Open" : "Открыть", event.page()) : deed(title, en ? "Sign up" : "Записаться", event.join()));
		}
		final List<Map.Entry<String, Meeting>> meetings = PhantomMeetings.enabled() ? PhantomMeetings.getInstance().mine(player) : List.of();
		if (!meetings.isEmpty())
		{
			rows.add(deed(text((en ? "Meeting with " : "Встреча: ") + meetings.get(0).getKey() + ", " + PhantomMeetings.when(meetings.get(0).getValue())), en ? "Open" : "Открыть", "_bbspage day meetings"));
		}
		final List<BoardTasks.Row> tasks = BoardTasks.today(player);
		if (!tasks.isEmpty())
		{
			rows.add(deed(text((en ? "Today's tasks: " : "Поручения дня: ") + PhantomBoardDay.done(tasks, en)), en ? "Open" : "Открыть", "_bbspage day tasks"));
		}
		else if (BoardTasks.enabled() && BoardTasks.locked(player).isEmpty())
		{
			rows.add(deed(text(en ? "Today's tasks are waiting" : "Поручения дня ещё не взяты"), en ? "Take" : "Взять", "_bbshubevents daily"));
		}
		final String note = PhantomBoardDay.note(player);
		if (!note.isEmpty())
		{
			rows.add(deed(text((en ? "Note: " : "Записка: ") + PhantomBoard.clean(cut(note, 52))), en ? "Edit" : "Изменить", "_bbspage day"));
		}
		if (meetings.isEmpty() && PhantomMeetings.enabled() && (rows.size() < 2))
		{
			rows.add(PhantomBoardRows.row(PhantomBoard.note(en ? "No meetings yet. Tell a hunter: «let's meet at 8 pm»" : "Встреч пока нет. Скажи пешке: «давай в восемь у Гирана»"), "", 0));
		}
		return rows.isEmpty() ? "" : PhantomBoard.box(en ? "Your day" : "Твой день", String.join("", rows.subList(0, Math.min(DEEDS, rows.size()))));
	}

	private static String text(String text)
	{
		return PhantomBoard.color(PhantomBoard.TEXT, text);
	}

	/** Дело: что и одна кнопка справа. */
	private static String deed(String text, String label, String bypass)
	{
		return PhantomBoardRows.row(text, PhantomBoardRows.small(label, bypass, 90), 100);
	}

	/** «Пока тебя не было» и передовица «Вестника» последней строкой. */
	private static String news(Player player, boolean en)
	{
		final boolean open = PhantomBoardHerald.open();
		final PhantomBoardAway.News news = PhantomBoardAway.news(player, open ? 2 : 3);
		final StringBuilder sb = new StringBuilder();
		for (String line : news.lines())
		{
			sb.append(PhantomBoardRows.line(text(line)));
		}
		if (open)
		{
			final String headline = PhantomBoardHerald.headline(player);
			sb.append(PhantomBoardRows.row(headline == null ? PhantomBoard.note(en ? "The first issue is being written" : "Первый номер «Вестника» пишется") : headline, PhantomBoardRows.small(en ? "Read" : "Читать", "_bbspage herald", 90), 100));
		}
		return sb.isEmpty() ? "" : PhantomBoard.box(news.away() ? (en ? "While you were away" : "Пока тебя не было") : en ? "The world today" : "Чем живёт мир", sb.toString());
	}

	static String cut(String text, int length)
	{
		if (text.length() <= length)
		{
			return text;
		}
		// Не посреди слова, если до его начала недалеко.
		final int space = text.lastIndexOf(' ', length - 1);
		return text.substring(0, space > (length * 2) / 3 ? space : length - 1).strip() + "…";
	}

	// ---------- Найти бафера ----------

	private static String buffers(Player player, String called, boolean en)
	{
		final StringBuilder sb = new StringBuilder(PhantomBoard.title(en ? "Find a buffer" : "Найти бафера", PhantomServices.enabled() ? (en ? "They name the price in a whisper, fly in, buff you and leave" : "Цену назовёт шёпотом, прилетит, забафает и уйдёт") : en ? "They come and join your party" : "Придёт сам и вступит к тебе в пати"));
		sb.append(PhantomBoard.gap(5));
		if (!called.isEmpty() && !PhantomBoard.busy(player))
		{
			sb.append(PhantomBoardRows.said(PhantomBoardFolk.call(player, called)));
		}
		final StringBuilder rows = new StringBuilder();
		for (Player buffer : PhantomBoardFolk.buffers(player, BUFFERS))
		{
			rows.append("<table width=").append(PhantomBoard.CARD).append(" cellpadding=0 cellspacing=0><tr><td fixwidth=150 height=").append(PhantomBoardRows.ROW).append(">").append(text(PhantomBoard.clean(buffer.getName()))).append("</td><td fixwidth=55>").append(PhantomBoard.note((en ? "lv. " : "ур. ") + buffer.getLevel())).append("</td><td fixwidth=200>").append(PhantomBoard.note(PhantomUi.className(buffer))) //
				.append("</td><td width=100 align=right>").append(PhantomBoardRows.small(en ? "Call" : "Позвать", "_bbspage home buffers call " + buffer.getName(), 90)).append("</td></tr></table>");
		}
		if (rows.isEmpty())
		{
			rows.append(PhantomBoardRows.line(text(en ? "Nobody can come right now." : "Сейчас прийти некому."))).append(PhantomBoardRows.row(PhantomBoard.note(en ? "They are busy, or you already have every buff they know. You can also shout «lf buffer» in the trade chat." : "Заняты, или на тебе уже всё, что они умеют. Ещё можно крикнуть «ищу бафера» в торговый чат."), "", 0));
		}
		return sb.append(PhantomBoard.box("", rows.toString())).append(PhantomBoard.button(en ? "Refresh" : "Обновить", "_bbspage home buffers", 120)).toString();
	}

	// ---------- Проба клиента ----------

	/**
	 * Вопросы к клиенту по номерам: на что смотреть, написано в карточке (docs/BOARD.md, «Что проверить в клиенте»). Видят GM и, пока стоит {@code HuntersSelfTest = BOARDPROBE}, все.
	 * Разметка идёт через {@link PhantomBoardClient#fit}, поэтому «как было» собрано так, чтобы он его не узнал.
	 */
	private static String probe(boolean en)
	{
		final String link = PhantomBoard.link("ссылка", "_bbspage home probe");
		final String gold = PhantomBoard.color(PhantomBoard.HOT, link);
		final String one = PhantomBoardClient.blank(1, 1);
		final StringBuilder sb = new StringBuilder(PhantomBoard.title("Проба клиента", "У каждой карточки номер. Напиши, где криво, и что видно вместо обещанного"));
		sb.append(PhantomBoard.box("1. Цветная ссылка после текста: слова не налезают друг на друга", PhantomBoardRows.line(PhantomBoard.color(PhantomBoard.TEXT, "Сначала обычные слова,&nbsp;") + gold) + PhantomBoardRows.line(PhantomBoard.color(PhantomBoard.TEXT, "Ссылка посередине,&nbsp;") + gold + PhantomBoard.color(PhantomBoard.TEXT, "&nbsp;и слова после неё"))));
		sb.append(PhantomBoard.box("2. Пробел перед ссылкой: в первой строке он есть, во второй съеден", PhantomBoardRows.line("С пробелом&nbsp;" + link) + PhantomBoardRows.line("Без пробела" + link)));
		sb.append(PhantomBoard.box("3. Столбцы: в обеих строках «19:44» целиком, «конец» на одном месте", "<table width=505 cellpadding=0 cellspacing=0><tr><td fixwidth=60 height=20>19:44</td><td fixwidth=345>fixwidth: длинный текст рядом с коротким столбцом</td><td fixwidth=100>конец</td></tr></table>" //
			+ "<table width=505 cellpadding=0 cellspacing=0><tr><td width=60 height=20>" + one + "19:44</td><td width=345>" + one + "width: длинный текст рядом с коротким столбцом</td><td width=100>" + one + "конец</td></tr></table>"));
		sb.append(PhantomBoard.box("4. Полосы на 0, 37 и 100 %: сверху наша, снизу полоса клиента", PhantomBoard.bar(500, 0, 100, "8A6A22") + PhantomBoardRows.space(6) + PhantomBoard.bar(500, 37, 100, "8A6A22") + PhantomBoardRows.space(6) + PhantomBoard.bar(500, 100, 100, "2F7D3B") + PhantomBoardRows.space(10) //
			+ PhantomBoardRows.gauge(500, 0, "EXP") + PhantomBoardRows.space(6) + PhantomBoardRows.gauge(500, 37, "EXP") + PhantomBoardRows.space(6) + PhantomBoardRows.gauge(500, 100, "MP") + PhantomBoardRows.space(10) + HtmlUtil.getExpGauge(500, 37, 100, true)));
		sb.append(PhantomBoard.box("5. Выбранный пункт меню: полоска слева", "<table width=505 cellpadding=0 cellspacing=0><tr>" + PhantomBoardClient.mark(true, 5, 30) + "<td width=500>" + press("Выбранный", "L2UI_CT1.OlympiadWnd_DF_Info_Down", "L2UI_CT1.OlympiadWnd_DF_Info") + "</td></tr></table>"));
		sb.append(PhantomBoard.box("6. Карточка с полями: слева и сверху ровно по столько же, сколько у этой", "<table width=300 bgcolor=2A261E cellpadding=0 cellspacing=0><tr><td height=8></td></tr><tr><td width=10>" + PhantomBoardClient.blank(10, 1) + "</td><td fixwidth=280>" + PhantomBoard.color(PhantomBoard.TEXT, "Текст отступает от края на десять точек и не прилипает ни к одной стороне") + "</td><td width=10>" + PhantomBoardClient.blank(10, 1) + "</td></tr><tr><td height=9></td></tr></table>"));
		sb.append(PhantomBoard.box("7. Строка с кнопкой: текст по середине кнопки, поле ввода не выше её", PhantomBoardRows.row(PhantomBoard.color(PhantomBoard.TEXT, "Текст слева"), PhantomBoardRows.small("Кнопка", "_bbspage home probe", 90), 100) + "<table width=505 cellpadding=0 cellspacing=0><tr><td width=405><edit var=\"probe\" width=390 height=15></td><td width=100 align=right>" + PhantomBoardRows.small("Кнопка", "_bbspage home probe", 90) + "</td></tr></table>"));
		sb.append(PhantomBoard.box("8. Шрифты: hs12 и hs15 кириллицей", "<font name=\"hs12\" color=\"" + PhantomBoard.GOLD + "\">Гиран сменил хозяина</font><br1><font name=\"hs15\" color=\"" + PhantomBoard.GOLD + "\">Вестник Адена</font>"));
		return sb.append(PhantomBoard.button(en ? "9–10. Images and crest" : "9–10. Рисунки и герб", "_bbspage home probe art", 220)).toString();
	}

	/** Гравюры и герб вместе с меню и первыми восемью карточками выходят за 16 250 знаков. */
	private static String probeArt(Player player)
	{
		final boolean en = PhantomSpeech.en();
		final StringBuilder sb = new StringBuilder(PhantomBoard.title(en ? "Client test" : "Проба клиента", en ? "Images and clan crest" : "Рисунки и герб клана"));
		sb.append(PhantomBoard.button(en ? "Back to 1–8" : "К карточкам 1–8", "_bbspage home probe", 180)).append(PhantomBoard.gap(8));
		final StringBuilder art = new StringBuilder();
		for (String name : new String[] { "quarrel", "siege" })
		{
			final String image = PhantomBoardArt.show(player, name);
			art.append(image.isEmpty() ? PhantomBoardRows.line(PhantomBoard.note(name + ": картинки нет")) : image + PhantomBoardRows.space(8));
		}
		sb.append(PhantomBoard.box("9. Рисунки газеты: целые, без щели посередине", art.toString()));
		final Clan clan = ClanTable.getInstance().getClans().stream().filter(other -> other.getCrestId() > 0).findFirst().orElse(null);
		if (clan != null)
		{
			player.sendPacket(new PledgeCrest(clan.getCrestId()));
			sb.append(PhantomBoard.box("10. Герб клана рядом с именем", "<table width=505 cellpadding=0 cellspacing=0><tr><td width=26><img src=\"Crest.crest_" + ServerConfig.SERVER_ID + "_" + clan.getCrestId() + "\" width=16 height=12></td><td fixwidth=479 height=20>" + PhantomBoard.color(PhantomBoard.TEXT, PhantomBoard.clean(clan.getName())) + "</td></tr></table>"));
		}
		return sb.toString();
	}

	private static String press(String label, String back, String fore)
	{
		return "<button value=\"" + label + "\" action=\"bypass _bbspage home probe\" width=196 height=30 back=\"" + back + "\" fore=\"" + fore + "\">";
	}
}
