// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;

/**
 * L2Hub: доска Alt+B по вкладкам клиента (docs/BOARD.md). У каждой из восьми вкладок своя первая страница и своё короткое меню слева. Прежние страницы ({@code _bbshub…}) остаются
 * на своих командах и получают меню той вкладки, к которой относятся: {@link #frame}.
 * <p>
 * Команда — {@code _bbspage <вкладка> [что внутри]}. Вкладки клиента шлют свои штатные команды, их обработчики пересылают сюда. Здесь только рамка, меню и готовые куски разметки,
 * содержимое — в {@code PhantomBoard<Вкладка>}.
 */
public final class PhantomBoard
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBoard.class.getName());

	public static final String COMMAND = "_bbspage";
	/** Ширина правой части; внутри карточки остаётся {@link #INNER}. */
	public static final int PANE = 555;
	public static final int INNER = 525;
	/** Ширина содержимого карточки {@link #box}: по десять точек воздуха с краёв. */
	public static final int CARD = INNER - 20;
	/** Высота карточки, которая видна без прокрутки. */
	public static final int HEIGHT = 455;

	public static final String GOLD = "CDB67F";
	public static final String NOTE = "B09878";
	public static final String HOT = "FFD47A";
	public static final String TEXT = "D2C7B0";
	public static final String GRAY = "808080";
	public static final String GOOD = "88DD88";
	/** Бумага газеты и её краски. */
	public static final String PAPER = "CDBD95";
	public static final String INK = "2A2117";
	public static final String INK_RED = "7B3B1B";

	/** Вкладка клиента: подпись у неё английская и своя, поэтому смысл страницы держится этой подписи. */
	public enum Tab
	{
		HOME("home", "Главная", "Home"),
		FAVORITE("favorite", "Избранное", "Favorites"),
		HERALD("herald", "Вестник Адена", "Aden Herald"),
		LANDS("lands", "Земли", "Lands"),
		CLAN("clan", "Клан", "Clan"),
		DAY("day", "Мой день", "My day"),
		MAIL("mail", "Почта", "Mail"),
		FRIENDS("friends", "Друзья", "Friends");

		final String key;
		final String ru;
		final String en;

		Tab(String key, String ru, String en)
		{
			this.key = key;
			this.ru = ru;
			this.en = en;
		}

		public String title()
		{
			return PhantomSpeech.en() ? en : ru;
		}

		static Tab of(String key)
		{
			for (Tab tab : values())
			{
				if (tab.key.equalsIgnoreCase(key))
				{
					return tab;
				}
			}
			return HOME;
		}
	}

	/** Содержимое вкладки. */
	interface Page
	{
		/**
		 * @param args что внутри вкладки: слова команды после её имени
		 * @return разметка правой части без рамки; {@code null} — страница уже показана или закрыта
		 */
		String html(Player player, String[] args);

		/** Светлая бумага вместо тёмной рамки. */
		default boolean paper(String[] args)
		{
			return false;
		}

		/** Страница бывает выше {@link #HEIGHT}: у окна будет прокрутка. */
		default boolean tall(String[] args)
		{
			return false;
		}
	}

	/**
	 * Пункт левого меню.
	 * @param bypass команда; по ней же узнаётся вкладка прежней страницы и подсвечивается пункт
	 * @param shown показывать ли: выключенное в настройках мира не даёт ни кнопки, ни пустого места
	 */
	record Item(Tab tab, String ru, String en, String bypass, BooleanSupplier shown)
	{
		String label()
		{
			return PhantomSpeech.en() ? en : ru;
		}
	}

	private static final List<Item> MENU = List.of(
		item(Tab.HOME, "Главная", "Home", "_bbspage home"),
		item(Tab.HOME, "Баффер", "Buffer", "_bbshubbuff", PhantomBoardTown::buffer),
		item(Tab.HOME, "GM-шоп", "GM Shop", "_bbshubshop", () -> PhantomBoardTown.on("TownGmShop")),
		item(Tab.HOME, "Стартовый набор", "Starter kit", "_bbshubkits", () -> PhantomBoardTown.on("TownStarterKits")),
		item(Tab.HOME, "Ивенты", "Events", "_bbshubevents"),
		item(Tab.HOME, "Мир сейчас", "World now", "_bbshubworld"),
		item(Tab.HOME, "О сервере", "About the server", "_bbshubserver"),
		item(Tab.HOME, "Автобой", "Auto-play", "_bbshubplay", PhantomBoardTown::autoPlay),
		item(Tab.HOME, "Команды", "Commands", "_bbshubhelp"),
		// Только при HuntersSelfTest = BOARDPROBE: что умеет окно настоящего клиента.
		item(Tab.HOME, "Проба", "Client test", "_bbspage home probe", PhantomBoardHome::probing),
		item(Tab.FAVORITE, "Мои закладки", "My bookmarks", "_bbspage favorite"),
		item(Tab.FAVORITE, "Готовые", "Suggested", "_bbspage favorite ready"),
		item(Tab.HERALD, "Свежий номер", "Latest issue", "_bbspage herald"),
		item(Tab.HERALD, "Новости", "News", "_bbspage herald news"),
		item(Tab.HERALD, "Слухи и интервью", "Rumours", "_bbspage herald rumours"),
		item(Tab.HERALD, "Объявления", "Notices", "_bbspage herald ads"),
		item(Tab.HERALD, "Рынок", "Market", "_bbspage herald market"),
		item(Tab.HERALD, "Рекорды", "Records", "_bbspage herald records"),
		item(Tab.HERALD, "Архив", "Archive", "_bbspage herald archive"),
		item(Tab.LANDS, "Земли", "Lands", "_bbspage lands"),
		item(Tab.LANDS, "Телепорт", "Teleport", "_bbshubspots", PhantomBoardTown::teleports),
		item(Tab.LANDS, "Рейд-боссы", "Raid bosses", "_bbshubraids"),
		item(Tab.LANDS, "Поиск дропа", "Drop search", "_bbstop;dropsearch/main.html"),
		item(Tab.LANDS, "Рынок", "Market", "_bbspage lands market"),
		item(Tab.LANDS, "Поиск вещи", "Item search", "_bbshubfind"),
		item(Tab.CLAN, "Мой клан", "My clan", "_bbspage clan"),
		item(Tab.CLAN, "Набор", "Recruitment", "_bbshubclan"),
		item(Tab.CLAN, "Кланы и войны", "Clans and wars", "_bbshubwars"),
		item(Tab.CLAN, "Топ кланов", "Top clans", "_bbspage clan top", () -> PhantomHuntersConfig.HUNTER_CLAN_TOP),
		item(Tab.DAY, "Мой день", "My day", "_bbspage day"),
		item(Tab.DAY, "Поручения", "Tasks", "_bbspage day tasks"),
		item(Tab.DAY, "Встречи и уговоры", "Meetings", "_bbspage day meetings"),
		item(Tab.MAIL, "Почта", "Mail", "_bbspage mail"),
		item(Tab.MAIL, "Мне собрали", "Wanted items", "_bbspage mail wanted", PhantomRequests::enabled),
		item(Tab.MAIL, "Заказы", "Craft orders", "_bbspage mail orders", PhantomCraftChain::working),
		item(Tab.FRIENDS, "Друзья", "Friends", "_bbspage friends"),
		item(Tab.FRIENDS, "Напарники", "Companions", "_bbshubbuddy"),
		item(Tab.FRIENDS, "Недавно вместе", "Played together", "_bbshubrecent", PhantomBoardTown::recent),
		item(Tab.FRIENDS, "Пешки", "Hunters", "_bbshubhunters"),
		item(Tab.FRIENDS, "Консты", "Static parties", "_bbspage friends consta", PhantomConsta::enabled));

	/** Прежние страницы, которых в меню нет: первое слово команды → пункт, под которым они лежат. */
	private static final Map<String, String> KIN = Map.ofEntries(
		Map.entry("_bbshubworld", "_bbspage home"),
		Map.entry("_bbshubkarma", "_bbspage home"),
		Map.entry("_bbshubskills", "_bbspage home"),
		Map.entry("_bbshubyogi", "_bbshubevents"),
		Map.entry("_bbshubpaper", "_bbspage herald"),
		Map.entry("_bbshubbounty", "_bbspage herald ads"),
		Map.entry("_bbshubcaravan", "_bbspage lands market"),
		Map.entry("_bbshubfarm", "_bbshubspots"),
		Map.entry("_bbstop;gatekeeper/main.html", "_bbshubspots"),
		Map.entry("_bbs_search_item", "_bbstop;dropsearch/main.html"),
		Map.entry("_bbs_search_drop", "_bbstop;dropsearch/main.html"),
		Map.entry("_bbs_npc_trace", "_bbstop;dropsearch/main.html"));
	/** Те из них, что сами годятся в закладки; у них своё имя, а не имя пункта. */
	private static final Map<String, String[]> OWN = Map.of(
		"_bbshubworld", new String[] { "Мир", "World" },
		"_bbshubskills", new String[] { "Уровни навыков", "Skill levels" },
		"_bbshubyogi", new String[] { "Мастер заточки", "Master of Enchanting" },
		"_bbshubpaper", new String[] { "Вестник Адена", "Aden Herald" },
		"_bbshubbounty", new String[] { "Награды за голову", "Bounties" },
		"_bbshubcaravan", new String[] { "Караван", "Caravan" },
		"_bbshubfarm", new String[] { "Фарм-споты", "Farming areas" });
	/** Слова команд, которые открывают страницу. Всё прочее («go», «take», «join», ник) — действие, в закладки оно не идёт. */
	private static final Map<String, String[]> WORDS = Map.ofEntries(
		word("near", "мой уровень", "my level"), word("all", "все", "all"), word("store", "лавки", "stores"), word("hunters", "пешки", "hunters"), word("players", "игроки", "players"), //
		word("daily", "на день", "daily"), word("weekly", "на неделю", "weekly"), word("coins", "валюты", "currency"), word("shop", "магазин", "shop"), word("style", "стиль", "style"), word("legacy", "арены", "arenas"), //
		word("farm", "охота", "monster rush"), word("defence", "оборона", "defence"), word("hunt", "на сильнейшего", "the strongest"), word("survival", "выживание", "survival"), word("hunger", "голодные игры", "hunger games"), //
		word("spots", "споты", "spots"), word("recommended", "по уровню", "by level"), word("adena", "адена", "adena"), //
		word("forts", "форты", "fortresses"), word("castle", "замок", "castle"), word("ignore", "чёрный список", "ignore list"), word("find", "кто берёт к себе", "recruiting"), word("archive", "архив", "archive"), word("market", "рынок", "market"), word("records", "рекорды", "records"), word("legend", "легенда", "legend"), word("who", "человек", "person"), word("clan", "клан", "clan"), //
		word("buffs", "бафы", "buffs"), word("dances", "танцы", "dances"), word("songs", "песни", "songs"), word("chants", "чанты", "chants"), word("special", "особые", "special"), word("resist", "резисты", "resists"), word("schemes", "наборы", "sets"), //
		word("view", "навык", "skill"), word("page", "", ""), word("buffers", "баферы", "buffers"));
	/** Страницы, где первое число — уровень, а не номер страницы. */
	private static final Set<String> LEVELS = Set.of("_bbshubspots", "_bbshubraids");
	/** Страницы, где число — номер страницы; у прочих это номер вещи, фильтра или дня, и в имени закладки он ни к чему. */
	private static final Set<String> PAGED = Set.of(COMMAND, "_bbshubspots", "_bbshubraids", "_bbshubhunters", "_bbshubwars");
	/** Подвал страниц-файлов: «L2HUB · ДОСКА СООБЩЕСТВА». */
	private static final Pattern FOOTER = Pattern.compile("<font color=696969>[^<]*</font>");

	private PhantomBoard()
	{
	}

	private static Item item(Tab tab, String ru, String en, String bypass)
	{
		return item(tab, ru, en, bypass, () -> true);
	}

	private static Item item(Tab tab, String ru, String en, String bypass, BooleanSupplier shown)
	{
		return new Item(tab, ru, en, bypass, shown);
	}

	private static Map.Entry<String, String[]> word(String word, String ru, String en)
	{
		return Map.entry(word, new String[] { ru, en });
	}

	/** Доска по вкладкам включена; иначе вкладки клиента показывают прежние штатные страницы. */
	public static boolean on()
	{
		return PhantomHuntersConfig.HUNTER_BOARD_TABS;
	}

	private static Page page(Tab tab)
	{
		return switch (tab)
		{
			case HOME -> PhantomBoardHome.INSTANCE;
			case FAVORITE -> PhantomBoardFavorite.INSTANCE;
			case HERALD -> PhantomBoardHerald.INSTANCE;
			case LANDS -> PhantomBoardLands.INSTANCE;
			case CLAN -> PhantomBoardClan.INSTANCE;
			case DAY -> PhantomBoardDay.INSTANCE;
			case MAIL -> PhantomBoardMail.INSTANCE;
			case FRIENDS -> PhantomBoardFriends.INSTANCE;
		};
	}

	/**
	 * Открыть страницу вкладки.
	 * @param command {@code _bbspage <вкладка> [что внутри]}
	 */
	public static void open(Player player, String command)
	{
		if (!lets(player))
		{
			return;
		}
		final String html = render(player, command);
		if (html != null)
		{
			remember(player, command);
			CommunityBoardHandler.separateAndSend(html, player);
		}
	}

	static void selfTest(java.util.List<Player> hunters)
	{
		PhantomBoardTest.start(hunters);
	}

	/** Готовая страница в рамке; {@code null} — страница уже показана или закрыта. */
	static String render(Player player, String command)
	{
		final String[] words = command.strip().split("\\s+");
		final Tab tab = Tab.of(words.length > 1 ? words[1] : Tab.HOME.key);
		final String[] args = words.length > 2 ? java.util.Arrays.copyOfRange(words, 2, words.length) : new String[0];
		String content;
		boolean paper = false;
		boolean tall = false;
		try
		{
			final Page page = page(tab);
			content = page.html(player, args);
			paper = page.paper(args);
			tall = page.tall(args);
		}
		catch (RuntimeException e)
		{
			// Ошибка одной страницы не запирает доску: меню остаётся рабочим.
			LOGGER.log(Level.WARNING, PhantomBoard.class.getSimpleName() + ": " + command, e);
			content = title(tab.title(), "") + note(PhantomSpeech.en() ? "This page could not be opened. Try again." : "Страница не открылась. Попробуй ещё раз.");
		}
		return content == null ? null : frame(player, command, content, paper, tall);
	}

	/** Показать страницу после действия под её собственной командой: в закладки и в подсветку меню идёт страница, а не нажатая кнопка. */
	static void show(Player player, String page, String content)
	{
		remember(player, page);
		CommunityBoardHandler.separateAndSend(frame(player, page, content, false), player);
	}

	// ---------- Кого пускаем ----------

	/** Что ответить на щелчок по вкладке. */
	enum Gate
	{
		OPEN,
		/** Вместо доски — снятие кармы: иначе про него не узнать. */
		KARMA,
		/** Доска только в мирной зоне. */
		PEACE
	}

	static Gate gate(boolean karmaShuts, boolean karma, boolean peaceOnly, boolean peace)
	{
		return karmaShuts && karma ? Gate.KARMA : peaceOnly && !peace ? Gate.PEACE : Gate.OPEN;
	}

	/** Проверки прежней главной ({@code HomeBoard}). Читать доску в бою можно, как и раньше; дела со страниц спрашивают {@link #busy}. */
	private static boolean lets(Player player)
	{
		switch (gate(CommunityBoardConfig.COMMUNITYBOARD_KARMA_DISABLED, player.getKarma() > 0, CommunityBoardConfig.COMMUNITYBOARD_PEACE_ONLY, player.isInsideZone(ZoneId.PEACE)))
		{
			case KARMA ->
			{
				CommunityBoardHandler.getInstance().handleParseCommand("_bbshubkarma", player);
				return false;
			}
			case PEACE ->
			{
				player.sendMessage(PhantomSpeech.en() ? "The board works only in a peace zone." : "Доской можно пользоваться только в мирной зоне.");
				return false;
			}
			default ->
			{
				return true;
			}
		}
	}

	/** Дела с доски (позвать, забрать, улететь) в бою, на ивенте и из лавки закрыты, как у прежней доски. Ответ игроку уже дан. */
	static boolean busy(Player player)
	{
		if (CommunityBoardConfig.COMMUNITYBOARD_COMBAT_DISABLED && (player.isCastingNow() || player.isCastingSimultaneouslyNow() || player.isInCombat() || player.isInDuel() || player.isInOlympiadMode() || player.isInsideZone(ZoneId.SIEGE) || player.isInsideZone(ZoneId.PVP) || (player.getPvpFlag() > 0) || player.isAlikeDead() || player.isOnEvent() || player.isInStoreMode()))
		{
			player.sendMessage(PhantomSpeech.en() ? "Not now: you are in combat, dead or in an event." : "Сейчас нельзя: ты в бою, мёртв или на событии.");
			return true;
		}
		return false;
	}

	// ---------- «Add Fav.» ----------

	/** Последняя открытая страница: её возьмёт кнопка клиента «Add Fav.». */
	private static void remember(Player player, String command)
	{
		final String page = bookmark(command);
		if (page != null)
		{
			CommunityBoardHandler.getInstance().addBypass(player, name(page), page);
		}
	}

	/**
	 * Что из команды годится в закладки. Действие (телепорт, покупка, запись) превращается в страницу, на которой его нажали: закладка не должна ничего делать сама.
	 * @return команда страницы; {@code null} — запоминать нечего (сами закладки, снятие кармы)
	 */
	static String bookmark(String command)
	{
		final String asked = command.strip().replaceAll("\\s+", " ");
		final Item item = active(asked);
		final String first = asked.split(" ")[0];
		if ((item.tab() == Tab.FAVORITE) || first.equals("_bbshubkarma"))
		{
			return null;
		}
		final String base = asked.startsWith(item.bypass()) ? item.bypass() : OWN.containsKey(first) ? first : item.bypass();
		if (!asked.startsWith(base) || (asked.length() > 127))
		{
			return base;
		}
		// Разрешаем только страницы из каталога. Переход по go, как и раньше, не сохраняется.
		if (PhantomTeleportLands.bookmark(asked, false) != null)
		{
			return asked;
		}
		for (String word : asked.substring(base.length()).strip().split(" "))
		{
			if (!word.isEmpty() && !WORDS.containsKey(word) && !word.matches("\\d{1,9}"))
			{
				return base;
			}
		}
		return asked;
	}

	/** Имя закладки по её команде: «Споты: с 20 уровня», «Пешки: мой уровень, стр. 2». */
	static String name(String page)
	{
		final boolean en = PhantomSpeech.en();
		final String destination = PhantomTeleportLands.bookmark(page, en);
		if (destination != null)
		{
			return destination;
		}
		final Item item = active(page);
		final String first = page.split(" ")[0];
		final boolean menu = page.startsWith(item.bypass());
		final String base = menu ? item.bypass() : first;
		final List<String> more = new ArrayList<>();
		boolean level = LEVELS.contains(first);
		String last = "";
		for (String word : page.startsWith(base) ? page.substring(base.length()).strip().split(" ") : new String[0])
		{
			final String[] known = WORDS.get(word);
			final boolean castle = last.equals("castle");
			last = word;
			if (known != null)
			{
				if (!known[0].isEmpty())
				{
					more.add(known[en ? 1 : 0]);
				}
			}
			else if (word.matches("\\d{1,9}"))
			{
				final int number = Integer.parseInt(word);
				if (castle)
				{
					more.add(PhantomBoardLands.castleName(number, en));
				}
				else if (level)
				{
					more.add((en ? "from level " : "с ") + number + (en ? "" : " уровня"));
				}
				else if (word.matches("20\\d{6}"))
				{
					more.add(word.substring(6) + "." + word.substring(4, 6) + "." + word.substring(0, 4));
				}
				else if ((number > 0) && PAGED.contains(first))
				{
					more.add((en ? "p. " : "стр. ") + (number + 1));
				}
				level = false;
			}
		}
		final String label = !menu && OWN.containsKey(first) ? OWN.get(first)[en ? 1 : 0] : item.label();
		final String name = more.isEmpty() ? label : label + ": " + String.join(", ", more);
		return name.length() > 50 ? name.substring(0, 50) : name;
	}

	// ---------- Для скриптов доски ----------

	/** Страница прежней рамки: те же поправки под клиент, что у новой, — новая раскладка страниц стоит и без вкладок. */
	public static String fit(String html)
	{
		return PhantomBoardClient.fit(html);
	}

	/** Показывать ли эту пешку: скрытых не видно ни в списках, ни в счёте. */
	public static boolean shown(Player player)
	{
		return PhantomBoardPeople.shown(player);
	}

	/** То же по имени: пешки сейчас может не быть в мире. */
	public static boolean hidden(String name)
	{
		return PhantomBiography.hidden(name);
	}

	// ---------- Рамка ----------

	/**
	 * Прежняя страница в новой рамке: своё меню вкладки, живая строка, закладка. Длинные списки там обычны, поэтому с прокруткой.
	 * @param command команда страницы целиком
	 * @return страница или {@code null}: доска прежняя, рамка тоже
	 */
	public static String wrap(Player player, String command, String title, String content)
	{
		if (!on())
		{
			return null;
		}
		remember(player, command);
		return frame(player, command, title(title, "") + content + gap(8), false, true);
	}

	/** Страница-файл (поиск дропа, города): карточка у неё своя, меняются меню слева и подвал. */
	public static String dress(Player player, String command, String html)
	{
		remember(player, command);
		return PhantomBoardClient.fit(FOOTER.matcher(html.replace("%navigation%", menu(active(command)))).replaceFirst(Matcher.quoteReplacement(PhantomBoardLine.text(player))));
	}

	/** Рамка страницы, которая помещается без прокрутки. */
	public static String frame(Player player, String command, String content, boolean paper)
	{
		return frame(player, command, content, paper, false);
	}

	/**
	 * Рамка доски: слева меню вкладки, к которой относится команда, справа содержимое, внизу живая строка мира.
	 * @param command команда страницы, своя или прежняя {@code _bbshub…}
	 * @param paper светлая бумага вместо тёмной карточки
	 * @param tall содержимое бывает выше {@link #HEIGHT}: окно с прокруткой, карточка растёт сама. Без этого хвост длинной страницы не увидеть
	 */
	public static String frame(Player player, String command, String content, boolean paper, boolean tall)
	{
		final Item active = active(command);
		final StringBuilder sb = new StringBuilder(4096);
		sb.append(tall ? "<html>" : "<html noscrollbar>").append("<body><table width=755><tr><td height=8></td></tr></table><table width=755 cellpadding=0 cellspacing=0><tr><td width=200 valign=top>");
		sb.append(menu(active));
		sb.append("</td><td width=").append(PANE).append(" valign=top>");
		sb.append("<table border=0 cellpadding=0 cellspacing=0 width=").append(PANE).append(tall ? " " : " height=" + HEIGHT + " ").append(paper ? "bgcolor=" + PAPER : "background=\"L2UI_CT1.Windows_DF_TooltipBG\"").append("><tr><td valign=top align=center>");
		sb.append(content);
		sb.append("</td></tr></table><table width=").append(PANE).append("><tr><td height=6></td></tr></table>");
		sb.append("<table border=0 cellpadding=0 cellspacing=0 width=").append(PANE).append(" height=26 background=\"L2UI_CT1.Windows_DF_TooltipBG\"><tr><td align=center>");
		sb.append(PhantomBoardLine.text(player));
		return PhantomBoardClient.fit(sb.append("</td></tr></table></td></tr></table></body></html>").toString());
	}

	private static String menu(Item active)
	{
		final StringBuilder sb = new StringBuilder("<table cellpadding=0 cellspacing=0>");
		for (Item item : items(active.tab()))
		{
			sb.append("<tr>").append(PhantomBoardClient.mark(item.equals(active), 5, 30)).append("<td width=191><button value=\"").append(item.label()).append("\" action=\"bypass ").append(item.bypass()).append("\" width=191 height=30 back=\"L2UI_CT1.OlympiadWnd_DF_Info_Down\" fore=\"L2UI_CT1.OlympiadWnd_DF_Info\"></td></tr><tr><td height=4></td></tr>");
		}
		return sb.append("</table>").toString();
	}

	static List<Item> items(Tab tab)
	{
		final List<Item> items = new ArrayList<>();
		for (Item item : MENU)
		{
			if ((item.tab() == tab) && item.shown().getAsBoolean())
			{
				items.add(item);
			}
		}
		return items;
	}

	/** Пункт меню страницы: самое длинное совпадение начала команды, чтобы «herald archive 2» отметил «Архив», а не «Свежий номер». */
	static Item active(String command)
	{
		final String asked = command.strip();
		Item best = null;
		for (Item item : MENU)
		{
			if ((asked.equals(item.bypass()) || asked.startsWith(item.bypass() + " ") || asked.startsWith(item.bypass() + ";")) && ((best == null) || (item.bypass().length() > best.bypass().length())))
			{
				best = item;
			}
		}
		if (best == null)
		{
			final String kin = KIN.get(asked.split("\\s+")[0]);
			return kin != null ? active(kin) : MENU.get(0);
		}
		return best;
	}

	// ---------- Куски разметки ----------

	/** Заголовок страницы и строка «что здесь». */
	static String title(String title, String about)
	{
		return "<table width=" + INNER + "><tr><td height=8></td></tr><tr><td><font name=\"hs12\" color=\"" + GOLD + "\">" + title + "</font></td></tr>" + (about.isEmpty() ? "" : "<tr><td><font color=\"" + NOTE + "\">" + about + "</font></td></tr>") + "<tr><td height=6></td></tr></table>";
	}

	/** Карточка на всю ширину страницы. */
	static String box(String head, String content)
	{
		return box(head, content, INNER);
	}

	static String box(String head, String content, int width)
	{
		// Поля карточки держат пустые картинки: cellpadding тут на глаз не виден.
		final String side = "<td width=10>" + PhantomBoardClient.blank(10, 1) + "</td>";
		final int inside = width - 20;
		return "<table width=" + width + " bgcolor=1B1A17 cellpadding=0 cellspacing=0><tr><td height=8></td></tr>" + (head.isEmpty() ? "" : "<tr>" + side + "<td width=" + inside + "><font color=\"" + GOLD + "\">" + head + "</font></td>" + side + "</tr><tr><td height=5></td></tr>") + "<tr>" + side + "<td width=" + inside + ">" + content + "</td>" + side + "</tr><tr><td height=9></td></tr></table>" + gap(10, width);
	}

	/** Две карточки рядом. */
	static String pair(String left, String right)
	{
		final int half = INNER / 2;
		return "<table width=" + INNER + " cellpadding=0 cellspacing=0><tr><td width=" + half + " valign=top>" + left + "</td><td width=" + (INNER - half) + " valign=top>" + right + "</td></tr></table>";
	}

	static String gap(int height)
	{
		return gap(height, INNER);
	}

	private static String gap(int height, int width)
	{
		return "<table width=" + width + " cellpadding=0 cellspacing=0><tr><td height=" + height + "></td></tr></table>";
	}

	static String line(int width)
	{
		return "<img src=\"L2UI.SquareGray\" width=" + width + " height=1>";
	}

	static String button(String label, String bypass, int width)
	{
		return "<button value=\"" + label + "\" action=\"bypass " + bypass + "\" width=" + width + " height=25 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">";
	}

	static String link(String label, String bypass)
	{
		return "<a action=\"bypass " + bypass + "\">" + label + "</a>";
	}

	static String color(String color, String text)
	{
		return "<font color=\"" + color + "\">" + text + "</font>";
	}

	static String note(String text)
	{
		return color(GRAY, text);
	}

	/** Плитка главной: значок, подпись и строка под ней. */
	static String tile(String icon, String label, String about, String bypass, int width)
	{
		return "<table width=" + width + " bgcolor=2A261E cellpadding=2 cellspacing=0><tr><td align=center><table width=32 cellpadding=0 cellspacing=0><tr><td width=32 height=32 background=\"" + icon + "\"><button value=\" \" action=\"bypass " + bypass + "\" width=32 height=32 back=\"L2UI_CT1.ItemWindow_DF_Frame_Down\" fore=\"L2UI_CT1.ItemWindow_DF_Frame\"></td></tr></table></td></tr><tr><td align=center>" + button(label, bypass, width - 8) + "</td></tr><tr><td align=center>" + note(about) + "</td></tr></table>";
	}

	/** Полоса из двух ячеек: высоту держит пустая картинка, цвет — ячейка. */
	static String bar(int width, long now, long max, String color)
	{
		final int full = max <= 0 ? 0 : (int) Math.max(0, Math.min(width, (width * now) / max));
		return "<table width=" + width + " cellpadding=0 cellspacing=0><tr>" + (full > 0 ? "<td width=" + full + " height=6 bgcolor=" + color + "></td>" : "") + (full < width ? "<td width=" + (width - full) + " height=6 bgcolor=3A3528></td>" : "") + "</tr></table>";
	}

	/** Чужой текст (ник, клан, записка) в разметку: без знаков, что ломают страницу или подменяют команду. */
	static String clean(String text)
	{
		return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "'").replace("$", "");
	}
}
