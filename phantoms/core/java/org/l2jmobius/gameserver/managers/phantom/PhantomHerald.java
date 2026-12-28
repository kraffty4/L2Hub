// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Good;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Market;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Note;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldStory.Story;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Folk;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Legend;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Rumor;
import org.l2jmobius.gameserver.mechanics.siege.Castle;

/**
 * L2Hub: «Вестник Адена» с архивом (docs/PHANTOMS.md, «История мира»; ключ {@code HunterHerald}, по умолчанию выключен). Вёрстка и правила — {@link PhantomHeraldModel}.
 * Заметки ложатся в базу мира отдельно от летописи, где живут только последние 200 записей. Кончился день — номер закрыт: владельцы замков в нём те, что были тогда, опоздавшее не принимается.
 * Кончился день — у номера появляются свой порядковый номер и передовица, оба хранятся: старые номера удаляются, и счёт строк соврал бы.
 * Разворот на бумаге собирает {@code PhantomBoardHerald} (docs/BOARD.md) из {@link Issue}: свежий номер и сегодняшний день лежат в памяти, щелчок базу не трогает.
 * Прежняя страница доски ({@code L2HubBoard}, {@link #page}) работает, пока доска по вкладкам выключена.
 */
public final class PhantomHerald
{
	private static final Logger LOGGER = Logger.getLogger(PhantomHerald.class.getName());
	private static final long FLUSH_GAP = 300000;
	private static final int SHUTDOWN_SECONDS = 5;
	/** Вещей в итогах закрытого дня, остальные — одной строкой. */
	private static final int GOODS_KEPT = 50;
	private static final int HISTORY = 30;
	/** Столько закрытых номеров держим собранными: страница архива и ещё одна. */
	private static final int SHELF = 14;
	/** Рынок считается по базе — не чаще. */
	private static final long MARKET_GAP = 60000;
	/** Последний номер, о котором сказали в чат, и последний прочитанный. */
	private static final String TOLD = "L2HubHeraldTold";
	private static final String READ = "L2HubHeraldRead";

	private static final class Sales
	{
		final String name;
		long deals;
		long units;
		long adena;

		Sales(String name)
		{
			this.name = name;
		}
	}

	/** Строка закрытого номера. {@code lead} — заметка передовицы, 0 — заметок в тот день не было. */
	record Paper(int day, long closed, String castles, int number, int lead)
	{
	}

	/**
	 * Номер, собранный для чтения.
	 * @param number порядковый; 0 — день ещё идёт
	 * @param world день мира; 0 — неизвестен
	 * @param stories заметки словами редакции, новые первыми
	 * @param front они же для разворота: события одного вида сведены в одну заметку
	 * @param lead передовица; {@code null} — писать не о чем
	 */
	record Issue(int number, int day, int world, String castles, List<Note> notes, List<Story> stories, List<Story> front, Story lead, Market trade)
	{
		boolean closed()
		{
			return number > 0;
		}
	}

	/** День → вещь → продано с прошлой записи в базу. */
	private final Map<Integer, Map<Integer, Sales>> _sales = new HashMap<>();
	private int _today;
	private long _nextFlush;
	/** За какой день уже закрыты все прошлые; не вышло — повторится через пять минут. Трогает только поток архива. */
	private int _swept;
	/** Последний закрытый день; трогает только поток архива. */
	private int _closed = -1;
	/** Закрытые номера, свежие первыми. */
	private volatile List<Paper> _papers = List.of();
	/** Последний закрытый номер и сегодняшний день; {@code null} — архив ещё не прочитан или номеров нет. */
	private volatile Issue _fresh;
	private volatile Issue _now;
	private final Map<Integer, Issue> _shelf = new LinkedHashMap<>(16, 0.75f, true)
	{
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(Map.Entry<Integer, Issue> eldest)
		{
			return size() > SHELF;
		}
	};
	private int _marketDay;
	private long _marketUntil;
	private List<Market> _markets = List.of();

	private PhantomHerald()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_HERALD;
	}

	private static ZoneId zone()
	{
		return ZoneId.systemDefault();
	}

	// ---------- Сбор ----------

	/** Из {@code PhantomHunterManager.control}, раз в 10 с. Первый проход закрывает и то, что не закрыто из-за выключенного сервера. */
	void control(long now)
	{
		if (!enabled())
		{
			return;
		}
		final int today = PhantomHeraldModel.day(LocalDate.now(zone()));
		if ((today != _today) || (now >= _nextFlush))
		{
			_today = today;
			_nextFlush = now + FLUSH_GAP;
			PhantomArchive.run("herald", 1, () ->
			{
				flush();
				if (_swept != today)
				{
					close(today, now);
					refresh(today);
					_swept = today;
				}
			});
		}
		announce();
	}

	/** Остановка сервера: сделки после последней записи — в базу, сам поток архива их не допишет. Зовёт {@code Shutdown}, когда новых сделок уже не будет. */
	public static void shutdown()
	{
		if (enabled())
		{
			PhantomArchive.finish("herald", SHUTDOWN_SECONDS, getInstance()::flush);
		}
	}

	/** Запись летописи — в сегодняшний номер. Зовёт скрипт {@code L2HubChronicle.add}. */
	public static void note(String kind, String text, String who)
	{
		final int section = PhantomHeraldModel.section(String.valueOf(kind));
		if (!enabled() || (section == 0) || (text == null) || text.isBlank())
		{
			return;
		}
		final long now = System.currentTimeMillis();
		getInstance().put(kind, section, PhantomHeraldModel.grade(kind), now, text, false, who, 0, place(text, who));
	}

	/** Где случилось: место знает новость модуля, а у записи самой летописи (уровень, рейд-босс) — город того, о ком она. */
	private static String place(String text, String who)
	{
		final String known = PhantomNews.where(text);
		if ((known != null) || (who == null) || who.isBlank())
		{
			return known == null ? "" : known;
		}
		// «пешки Лидера (5)» — лидер вторым словом.
		final String[] words = who.strip().split(" ");
		final Player player = World.getPlayer(words[Math.min(1, words.length - 1)]);
		try
		{
			final String town = player == null ? null : MapRegionData.getInstance().getClosestTownName(player);
			return town == null ? "" : town;
		}
		catch (RuntimeException e)
		{
			return "";
		}
	}

	/** Легенда: заметка с ссылкой и голоса сторон. */
	void legend(Legend legend)
	{
		if (!enabled())
		{
			return;
		}
		final boolean en = PhantomLegends.en();
		final int section = switch (legend.kind())
		{
			case SIEGE -> PhantomHeraldModel.CLANS;
			case EPIC -> PhantomHeraldModel.HUNT;
			case HERO -> PhantomHeraldModel.EVENTS;
			default -> PhantomHeraldModel.PEOPLE;
		};
		final long now = System.currentTimeMillis();
		put("legend_" + legend.kind().name().toLowerCase(java.util.Locale.ROOT), section, (legend.kind() == PhantomLegendModel.Kind.SIEGE) || (legend.kind() == PhantomLegendModel.Kind.EPIC) ? PhantomHeraldModel.BIG : 2, now, legend.outcome(), false, "", legend.id(), legend.place());
		for (Folk speaker : PhantomHeraldModel.speakers(legend))
		{
			put("interview", PhantomHeraldModel.TALKS, 1, now, PhantomHeraldModel.interview(legend, speaker, en), false, speaker.name(), legend.id(), legend.place());
		}
	}

	void rumor(Legend legend, Rumor rumor)
	{
		if (enabled())
		{
			final boolean en = PhantomLegends.en();
			put("rumor", PhantomHeraldModel.RUMORS, 1, System.currentTimeMillis(), rumor.name() + (en ? ", from " : ", со слов ") + rumor.teller() + ": «" + PhantomLegendModel.tell(legend, Role.HEARSAY, rumor.name(), rumor, en) + "»", true, rumor.name(), legend.id(), "");
		}
	}

	private void put(String kind, int section, int grade, long at, String text, boolean rumor, String who, int legend, String place)
	{
		// День — по времени события, а не записи: около полуночи очередь могла постоять.
		final int day = PhantomHeraldModel.day(java.time.Instant.ofEpochMilli(at).atZone(zone()).toLocalDate());
		PhantomArchive.run("herald note", 2, () -> insert(kind, day, section, grade, at, text, rumor, who, legend, place));
	}

	private void insert(String kind, int day, int section, int grade, long at, String text, boolean rumor, String who, int legend, String place) throws SQLException
	{
		if (day <= closed())
		{
			LOGGER.info("PhantomHerald: issue " + day + " is closed, late: " + text);
			return;
		}
		if (!PhantomHeraldModel.accept(section, grade, PhantomArchive.select("SELECT section, grade FROM l2hub_herald WHERE day = ?", rs -> new int[] { rs.getInt(1), rs.getInt(2) }, day)))
		{
			LOGGER.fine("PhantomHerald: no room in issue " + day + " for: " + text);
			return;
		}
		final Player player = (who == null) || who.isBlank() ? null : World.getPlayer(who);
		final PhantomTemplate reaper = PhantomData.getInstance().getReaper();
		if (PhantomManager.getInstance().isSecret(player) || PhantomOutcast.named(who, text) || ((reaper != null) && text.contains(reaper.getName())))
		{
			return;
		}
		// «пешки Лидера (5)» — не имя: такая заметка без ссылки на человека.
		final int id = player != null ? player.getObjectId() : (who == null) || who.isBlank() || (who.indexOf(' ') >= 0) ? 0 : Math.max(0, CharInfoTable.getInstance().getIdByName(who));
		final List<Clan> clans = new ArrayList<>();
		for (String name : PhantomHeraldModel.clans(text))
		{
			final Clan clan = ClanTable.getInstance().getClanByName(name);
			if ((clan != null) && !clans.contains(clan))
			{
				clans.add(clan);
			}
		}
		PhantomArchive.update("INSERT INTO l2hub_herald (day, section, grade, at, body, rumor, who, name, clan, clan_name, rival, legend, kind, place, world) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", day, section, grade, at, PhantomArchive.cut(text, PhantomHeraldModel.BODY), rumor ? 1 : 0, id, id > 0 ? PhantomArchive.cut(who, 35) : "", clans.isEmpty() ? 0 : clans.get(0).getId(), clans.isEmpty() ? "" : clans.get(0).getName(), clans.size() < 2 ? 0 : clans.get(1).getId(), legend, PhantomArchive.cut(kind, 24), PhantomArchive.cut(place, 64), PhantomWorldTime.today());
		if (day == PhantomHeraldModel.day(LocalDate.now(zone())))
		{
			_now = assemble(new Paper(day, 0, "", 0, 0));
		}
	}

	/** Сделка рынка ({@link PhantomMarketMemory#deal}): у каждой есть покупатель или продавец из мира, выдачу из воздуха не считаем. */
	static void trade(int item, long count, long price)
	{
		if (!enabled() || (count <= 0) || (price <= 0) || (price > (Long.MAX_VALUE / count)))
		{
			return;
		}
		final ItemTemplate template = ItemData.getInstance().getTemplate(item);
		final String name = template == null ? "#" + item : template.getName();
		final long adena = count * price;
		getInstance().sold(item, name, count, adena);
		PhantomLegends.getInstance().record("deal", adena, 0, "", PhantomLegends.en() ? "The biggest deal: " + name + " x" + count + " for " + PhantomHeraldModel.number(adena) + " adena" : "Самая крупная сделка: " + name + " ×" + count + " за " + PhantomHeraldModel.number(adena) + " адены");
	}

	private void sold(int item, String name, long count, long adena)
	{
		synchronized (_sales)
		{
			final Sales sales = _sales.computeIfAbsent(PhantomHeraldModel.day(LocalDate.now(zone())), day -> new HashMap<>()).computeIfAbsent(item, id -> new Sales(name));
			sales.deals++;
			sales.units += count;
			sales.adena += adena;
		}
	}

	// ---------- Поток архива ----------

	private int closed() throws SQLException
	{
		if (_closed < 0)
		{
			_closed = PhantomArchive.select("SELECT COALESCE(MAX(day), 0) FROM l2hub_herald_days", rs -> rs.getInt(1)).stream().findFirst().orElse(0);
		}
		return _closed;
	}

	private void flush() throws SQLException
	{
		final Map<Integer, Map<Integer, Sales>> sales;
		synchronized (_sales)
		{
			sales = new HashMap<>(_sales);
			_sales.clear();
		}
		try
		{
			for (Map.Entry<Integer, Map<Integer, Sales>> day : sales.entrySet())
			{
				// Записанное вычёркиваем сразу: при ошибке обратно вернётся только остаток.
				for (var rows = day.getValue().entrySet().iterator(); rows.hasNext();)
				{
					final Map.Entry<Integer, Sales> item = rows.next();
					final Sales row = item.getValue();
					if (day.getKey() > closed())
					{
						PhantomArchive.update("INSERT INTO l2hub_herald_trade (day, item, name, deals, units, adena) VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE deals = deals + VALUES(deals), units = units + VALUES(units), adena = adena + VALUES(adena)", day.getKey(), item.getKey(), PhantomArchive.cut(row.name, 100), row.deals, row.units, row.adena);
					}
					rows.remove();
				}
			}
		}
		catch (SQLException e)
		{
			synchronized (_sales)
			{
				sales.forEach((day, rows) -> rows.forEach((item, row) ->
				{
					final Sales total = _sales.computeIfAbsent(day, id -> new HashMap<>()).computeIfAbsent(item, id -> new Sales(row.name));
					total.deals += row.deals;
					total.units += row.units;
					total.adena += row.adena;
				}));
			}
			throw e;
		}
	}

	/** Закрыть всё до сегодняшнего дня и убрать номера старше {@code HunterHeraldDays}. */
	private void close(int today, long now) throws SQLException
	{
		number();
		final List<Integer> days = PhantomArchive.select("SELECT DISTINCT day FROM (SELECT day FROM l2hub_herald UNION SELECT day FROM l2hub_herald_trade) days WHERE day < ? AND day > ? ORDER BY day", rs -> rs.getInt(1), today, closed());
		for (int day : days)
		{
			final List<Good> goods = goods(day, day);
			if (goods.size() > GOODS_KEPT)
			{
				final Good edge = goods.get(GOODS_KEPT);
				long deals = 0;
				long units = 0;
				long adena = 0;
				for (Good good : goods.subList(GOODS_KEPT, goods.size()))
				{
					deals += good.deals();
					units += good.units();
					adena += good.adena();
					if (good != edge)
					{
						PhantomArchive.update("DELETE FROM l2hub_herald_trade WHERE day = ? AND item = ?", day, good.item());
					}
				}
				PhantomArchive.update("UPDATE l2hub_herald_trade SET item = 0, name = ?, deals = ?, units = ?, adena = ? WHERE day = ? AND item = ?", PhantomLegends.en() ? "Everything else" : "Остальное", deals, units, adena, day, edge.item());
			}
			final String topic = _papers.isEmpty() ? "" : topic(_papers.get(0));
			final Paper paper = new Paper(day, now, PhantomArchive.cut(castles(), 1000), (_papers.isEmpty() ? 0 : _papers.get(0).number()) + 1, lead(day, topic));
			PhantomArchive.update("INSERT INTO l2hub_herald_days (day, closed, castles, issue, lead_note) VALUES (?, ?, ?, ?, ?)", paper.day(), paper.closed(), paper.castles(), paper.number(), paper.lead());
			_closed = day;
			_papers = papers();
			LOGGER.info("PhantomHerald: issue " + day + " is closed, number " + paper.number() + ".");
		}
		final int oldest = PhantomHeraldModel.day(LocalDate.now(zone()).minusDays(PhantomHuntersConfig.HUNTER_HERALD_DAYS));
		for (String table : new String[] { "l2hub_herald", "l2hub_herald_trade" })
		{
			PhantomArchive.update("DELETE FROM " + table + " WHERE day < ?", oldest);
		}
		// Последний закрытый остаётся всегда: по нему идёт счёт номеров, а сервер мог простоять дольше срока.
		PhantomArchive.update("DELETE FROM l2hub_herald_days WHERE day < ?", Math.min(oldest, closed()));
	}

	/** Номера, закрытые до того, как у них появился порядковый: по дням, с первого. */
	private void number() throws SQLException
	{
		_papers = papers();
		final List<Paper> old = new ArrayList<>(_papers);
		old.removeIf(paper -> paper.number() > 0);
		if (old.isEmpty())
		{
			return;
		}
		int number = _papers.stream().mapToInt(Paper::number).max().orElse(0);
		String topic = "";
		old.sort(Comparator.comparingInt(Paper::day));
		for (Paper paper : old)
		{
			final Paper numbered = new Paper(paper.day(), paper.closed(), paper.castles(), ++number, lead(paper.day(), topic));
			PhantomArchive.update("UPDATE l2hub_herald_days SET issue = ?, lead_note = ? WHERE day = ?", numbered.number(), numbered.lead(), numbered.day());
			topic = topic(numbered);
		}
		_papers = papers();
		LOGGER.info("PhantomHerald: " + old.size() + " old issues got their numbers.");
	}

	private static List<Paper> papers() throws SQLException
	{
		return List.copyOf(PhantomArchive.select("SELECT day, closed, castles, issue, lead_note FROM l2hub_herald_days ORDER BY day DESC", rs -> new Paper(rs.getInt(1), rs.getLong(2), rs.getString(3), rs.getInt(4), rs.getInt(5))));
	}

	private static List<Note> notes(int day) throws SQLException
	{
		return PhantomArchive.select("SELECT * FROM l2hub_herald WHERE day = ?", PhantomHerald::read, day);
	}

	private static int lead(int day, String yesterday) throws SQLException
	{
		final Story lead = PhantomHeraldStory.lead(PhantomHeraldStory.digest(PhantomHeraldStory.stories(notes(day), PhantomLegends.en()), PhantomLegends.en()), yesterday);
		return lead == null ? 0 : lead.note().id();
	}

	private static String topic(Paper paper) throws SQLException
	{
		final Story lead = assemble(paper).lead();
		return lead == null ? "" : lead.art();
	}

	/** Собрать номер из базы. Передовица закрытого номера выбрана при закрытии и больше не меняется. */
	private static Issue assemble(Paper paper) throws SQLException
	{
		final boolean en = PhantomLegends.en();
		final List<Note> notes = notes(paper.day());
		final List<Story> stories = PhantomHeraldStory.stories(notes, en);
		final List<Story> front = PhantomHeraldStory.digest(stories, en);
		final Story lead = front.stream().filter(story -> story.from().stream().anyMatch(note -> note.id() == paper.lead())).findFirst().orElseGet(() -> PhantomHeraldStory.lead(front, ""));
		final List<Good> goods = goods(paper.day(), paper.day());
		final LocalDate date = PhantomHeraldModel.date(paper.day());
		return new Issue(paper.number(), paper.day(), notes.stream().mapToInt(Note::world).max().orElse(0), paper.number() > 0 ? paper.castles() : castles(), List.copyOf(notes), stories, front, lead, new Market(date, date, goods.stream().mapToLong(Good::deals).sum(), goods.stream().mapToLong(Good::adena).sum(), goods));
	}

	private void refresh(int today) throws SQLException
	{
		_now = assemble(new Paper(today, 0, "", 0, 0));
		_fresh = _papers.isEmpty() ? null : assemble(_papers.get(0));
		synchronized (_shelf)
		{
			_shelf.clear();
		}
	}

	// ---------- Для доски по вкладкам ----------

	/** Команда страниц газеты. Ключа доски по вкладкам мало: на хронике без вкладки его включают и руками, а {@code _bbspage} там никто не ждёт. */
	static String command()
	{
		return PhantomCompat.heraldPage() ? PhantomHeraldModel.TAB : PhantomHeraldModel.COMMAND;
	}

	/** @return последний закрытый номер; {@code null} — ещё ни одного или архив не прочитан */
	Issue fresh()
	{
		return _fresh;
	}

	/** @return сегодняшний день, пока он пишется; {@code null} — архив ещё не прочитан */
	Issue now()
	{
		return _now;
	}

	/** Закрытые номера, свежие первыми. */
	List<Paper> closedPapers()
	{
		return _papers;
	}

	/** @return номер этого дня; {@code null} — такого нет */
	Issue issue(int day) throws SQLException
	{
		for (Issue ready : new Issue[] { _fresh, _now })
		{
			if ((ready != null) && (ready.day() == day))
			{
				return ready;
			}
		}
		synchronized (_shelf)
		{
			final Issue kept = _shelf.get(day);
			if (kept != null)
			{
				return kept;
			}
		}
		for (Paper paper : _papers)
		{
			if (paper.day() == day)
			{
				final Issue issue = assemble(paper);
				synchronized (_shelf)
				{
					_shelf.put(day, issue);
				}
				return issue;
			}
		}
		return null;
	}

	/** Прочитал ли этот персонаж номер. Пробный (0) тоже считается: чужой счёт в новом мире начинается заново, поэтому сравниваем на равенство. */
	static boolean read(Player player, Issue issue)
	{
		return player.getVariables().getInt(READ, -1) == issue.number();
	}

	static void reading(Player player, Issue issue)
	{
		if (!read(player, issue))
		{
			player.getVariables().set(READ, issue.number());
		}
	}

	/** Вышел номер — одна строка в чат: вошедшему или тем, кто в игре. Один раз на номер, не посреди боя; прочитавшему не напоминаем. */
	private void announce()
	{
		final Issue issue = _fresh;
		if ((issue == null) || (issue.lead() == null) || !PhantomCompat.heraldPage())
		{
			return;
		}
		for (Player player : World.getPlayers())
		{
			if (!PhantomNear.isHuman(player) || player.isInCombat() || (player.getPvpFlag() > 0) || player.isDead() || (player.getVariables().getInt(TOLD, 0) == issue.number()))
			{
				continue;
			}
			player.getVariables().set(TOLD, issue.number());
			if (!read(player, issue))
			{
				player.sendMessage(PhantomHeraldModel.announcement(issue.number(), issue.lead().title(), PhantomHeraldStory.about(issue.stories(), player.getName()), PhantomLegends.en()));
			}
		}
	}

	/**
	 * Человек или клан в газете.
	 * @param name имя; у клана, которого больше нет, — прежнее; пусто — газета о нём не писала
	 * @param alive клан ещё есть; у человека всегда {@code true}
	 */
	record File(String name, boolean alive, List<Note> notes, List<Legend> legends)
	{
	}

	static File person(int id) throws SQLException
	{
		final List<Note> notes = PhantomArchive.select("SELECT * FROM l2hub_herald WHERE who = ? ORDER BY at DESC LIMIT 8", PhantomHerald::read, id);
		final List<Legend> legends = PhantomLegends.getInstance().of(id, 6);
		String name = notes.isEmpty() ? "" : notes.get(0).name();
		for (Legend legend : legends)
		{
			for (Folk one : legend.folk())
			{
				name = one.id() == id ? one.name() : name;
			}
		}
		return new File(name, true, notes, legends);
	}

	/** История клана — из заметок: имя и замки в них те, что были тогда. */
	static File clan(int id) throws SQLException
	{
		if (id == 0)
		{
			return new File("", true, List.of(), List.of());
		}
		final List<Note> notes = PhantomArchive.select("SELECT * FROM l2hub_herald WHERE (clan = ? OR rival = ?) AND rumor = 0 ORDER BY grade DESC, at DESC LIMIT " + HISTORY, PhantomHerald::read, id, id);
		final String name = notes.stream().filter(note -> note.clan() == id).map(Note::clanName).findFirst().orElse("");
		final Clan clan = ClanTable.getInstance().getClan(id);
		final List<Note> shown = new ArrayList<>(notes.subList(0, Math.min(12, notes.size())));
		shown.sort(Comparator.comparingLong(Note::at));
		return new File(clan != null ? clan.getName() : name, clan != null, shown, List.of());
	}

	/** Сделки за день и за неделю до него; считаются по базе не чаще раза в минуту. */
	synchronized List<Market> markets(int asked) throws SQLException
	{
		final long now = System.currentTimeMillis();
		if ((asked != _marketDay) || (now >= _marketUntil))
		{
			_markets = trades(asked);
			_marketDay = asked;
			_marketUntil = now + MARKET_GAP;
		}
		return _markets;
	}

	private static List<Market> trades(int asked) throws SQLException
	{
		final LocalDate today = LocalDate.now(zone());
		LocalDate date = PhantomHeraldModel.date(asked);
		if ((date == null) || date.isAfter(today))
		{
			date = today;
		}
		final List<Market> out = new ArrayList<>();
		for (LocalDate from : new LocalDate[] { date, date.minusDays(6) })
		{
			final List<Good> goods = goods(PhantomHeraldModel.day(from), PhantomHeraldModel.day(date));
			out.add(new Market(from, date, goods.stream().mapToLong(Good::deals).sum(), goods.stream().mapToLong(Good::adena).sum(), goods));
		}
		return List.copyOf(out);
	}

	private static String castles()
	{
		final StringBuilder sb = new StringBuilder();
		try
		{
			for (Castle castle : CastleManager.getInstance().getCastles())
			{
				final Clan owner = ClanTable.getInstance().getClan(castle.getOwnerId());
				if (owner != null)
				{
					sb.append(sb.length() > 0 ? ", " : "").append(castle.getName()).append(" — ").append(owner.getName());
				}
			}
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "PhantomHerald: castles: " + e, e);
		}
		return sb.toString();
	}

	private static List<Good> goods(int from, int to) throws SQLException
	{
		return PhantomArchive.select("SELECT item, MAX(name) name, SUM(deals) deals, SUM(units) units, SUM(adena) adena FROM l2hub_herald_trade WHERE day BETWEEN ? AND ? GROUP BY item ORDER BY item = 0, adena DESC", rs -> new Good(rs.getInt("item"), rs.getString("name"), rs.getLong("deals"), rs.getLong("units"), rs.getLong("adena")), from, to);
	}

	private static Note read(ResultSet rs) throws SQLException
	{
		return new Note(rs.getInt("id"), rs.getInt("day"), rs.getInt("section"), rs.getInt("grade"), rs.getLong("at"), rs.getString("body"), rs.getInt("rumor") != 0, rs.getInt("who"), rs.getString("name"), rs.getInt("clan"), rs.getString("clan_name"), rs.getInt("legend"), rs.getString("kind"), rs.getString("place"), rs.getInt("world"));
	}

	// ---------- Страница ----------

	/**
	 * Содержимое страницы доски Alt+B.
	 * @param args команда доски по словам
	 * @return {@code null} — ключ выключен или база не ответила: пусть покажет прежняя газета
	 */
	public static String page(Player player, String[] args)
	{
		if (!enabled())
		{
			return null;
		}
		try
		{
			return getInstance().content(args);
		}
		catch (SQLException | RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "PhantomHerald: " + e, e);
			return null;
		}
	}

	private static String button(String title, String args, int width)
	{
		return "<td>" + PhantomHeraldModel.button(PhantomHeraldModel.clean(title), args, width, PhantomCompat.BUTTON_BACK, PhantomCompat.BUTTON_FORE) + "</td>";
	}

	String content(String[] args) throws SQLException
	{
		final boolean en = PhantomLegends.en();
		final String what = args.length > 1 ? args[1].toLowerCase() : "";
		final int number = PhantomHeraldModel.number(args, 2);
		return switch (what)
		{
			case "archive" -> archive(number, en);
			case "legend" -> story(number, en);
			case "who" -> person(number, en);
			case "clan" -> clan(number, en);
			case "market" -> market(number, en);
			case "records" -> records(en);
			default -> issue(args, en);
		};
	}

	private static Paper paper(int day) throws SQLException
	{
		return PhantomArchive.select("SELECT day, closed, castles, issue, lead_note FROM l2hub_herald_days WHERE day = ?", rs -> new Paper(rs.getInt(1), rs.getLong(2), rs.getString(3), rs.getInt(4), rs.getInt(5)), day).stream().findFirst().orElse(null);
	}

	private static String issue(String[] args, boolean en) throws SQLException
	{
		final LocalDate today = LocalDate.now(zone());
		final int asked = PhantomHeraldModel.number(args, 1);
		LocalDate date = asked == 0 ? today : PhantomHeraldModel.date(asked);
		if ((date == null) || date.isAfter(today))
		{
			date = today;
		}
		final int day = PhantomHeraldModel.day(date);
		final int section = Math.min(PhantomHeraldModel.number(args, 2), PhantomHeraldModel.TALKS);
		final int page = Math.min(PhantomHeraldModel.number(args, 3), PhantomHeraldModel.NOTES_MAX);
		final Paper paper = paper(day);
		final List<Note> notes = notes(day);
		final StringBuilder out = new StringBuilder(6000).append("<table><tr>");
		for (int i = 0; i <= PhantomHeraldModel.TALKS; i++)
		{
			if (i == 4)
			{
				out.append("</tr></table><table><tr>");
			}
			out.append(button(PhantomHeraldModel.label(i, en), day + " " + i, 100));
		}
		out.append("</tr></table><table><tr>").append(button(en ? "Market" : "Экономика", "market " + day, 100)).append(button(en ? "Records" : "Рекорды", "records", 100)).append(button(en ? "Archive" : "Архив", "archive", 100));
		out.append(date.equals(today) ? "" : button(en ? "Today" : "Сегодня", "", 100)).append("</tr></table><br>");
		out.append(PhantomHeraldModel.issue(date, notes, paper != null ? paper.castles() : date.equals(today) ? castles() : "", paper != null, section, page, zone(), en));
		return out.append(turn(day + " " + section, page, (int) notes.stream().filter(note -> section == PhantomHeraldModel.FRONT ? !note.rumor() && (note.section() != PhantomHeraldModel.TALKS) : note.section() == section).count(), PhantomHeraldModel.PAGE, en)).toString();
	}

	private static String turn(String base, int page, int rows, int size, boolean en)
	{
		final int last = Math.max(0, (rows - 1) / size);
		final int at = Math.min(page, last);
		final StringBuilder out = new StringBuilder("<br><table><tr>");
		if (at > 0)
		{
			out.append(button(en ? "Previous" : "Назад", base + " " + (at - 1), 100));
		}
		if (at < last)
		{
			out.append(button(en ? "Next" : "Далее", base + " " + (at + 1), 100));
		}
		return out.append("</tr></table>").toString();
	}

	private static String back(boolean en)
	{
		return "<br><table><tr>" + button(en ? "Today" : "Сегодня", "", 100) + button(en ? "Archive" : "Архив", "archive", 100) + "</tr></table>";
	}

	private static String archive(int page, boolean en) throws SQLException
	{
		final List<int[]> days = PhantomArchive.select("SELECT day, COUNT(*) FROM l2hub_herald GROUP BY day ORDER BY day DESC", rs -> new int[] { rs.getInt(1), rs.getInt(2) });
		final int at = Math.min(page, Math.max(0, (days.size() - 1) / PhantomHeraldModel.DAYS));
		final StringBuilder out = new StringBuilder(2000).append(en ? "Archive, issues: " : "Архив, номеров: ").append(days.size()).append("<br><table width=380>");
		for (int[] day : days.subList(Math.min(days.size(), at * PhantomHeraldModel.DAYS), Math.min(days.size(), (at + 1) * PhantomHeraldModel.DAYS)))
		{
			final LocalDate date = PhantomHeraldModel.date(day[0]);
			if (date != null)
			{
				out.append("<tr>").append(button(PhantomHeraldModel.dated(date), String.valueOf(day[0]), 150)).append("<td>").append(en ? "Notes: " : "Заметок: ").append(day[1]).append("</td></tr>");
			}
		}
		return out.append("</table>").append(turn("archive", at, days.size(), PhantomHeraldModel.DAYS, en)).append(back(en)).toString();
	}

	private static String story(int id, boolean en)
	{
		final Legend legend = PhantomLegends.getInstance().legend(id);
		return (legend == null ? "<font color=\"D2C7B0\">" + (en ? "Nobody remembers this story any more." : "Эту историю уже никто не помнит.") + "</font>" : PhantomHeraldModel.legend(legend, PhantomLegends.getInstance().rumors(id, 3), zone(), en)) + back(en);
	}

	private static String history(String title, List<Note> notes, boolean en)
	{
		final StringBuilder out = new StringBuilder(6000).append("<font color=\"FFD47A\">").append(PhantomHeraldModel.clean(title)).append("</font><br><table width=500>");
		for (Note note : notes)
		{
			PhantomHeraldModel.row(out, note, false, true, zone(), en);
		}
		return out.append("</table>").append(notes.isEmpty() ? "<font color=\"D2C7B0\">" + (en ? "The paper has not written about them." : "Газета о них ещё не писала.") + "</font>" : "").toString();
	}

	private static String person(int id, boolean en) throws SQLException
	{
		final File file = person(id);
		final StringBuilder out = new StringBuilder();
		for (Legend legend : file.legends())
		{
			out.append("<tr>").append(button(PhantomHeraldModel.dated(legend.at(), zone()), "legend " + legend.id(), 100)).append("<td><font color=\"D2C7B0\">").append(PhantomHeraldModel.clean(legend.title())).append("</font></td></tr>");
		}
		return history(file.name(), file.notes(), en) + (out.isEmpty() ? "" : "<br><font color=\"D2C7B0\">" + (en ? "Was there:" : "Где был:") + "</font><br><table width=500>" + out + "</table>") + back(en);
	}

	private static String clan(int id, boolean en) throws SQLException
	{
		final File file = clan(id);
		return history(file.name().isEmpty() ? "" : (en ? "Clan " : "Клан ") + file.name() + (file.alive() ? "" : en ? " (no longer exists)" : " (больше нет)"), file.notes(), en) + back(en);
	}

	private static String market(int asked, boolean en) throws SQLException
	{
		final StringBuilder out = new StringBuilder(3000);
		for (Market market : trades(asked))
		{
			PhantomHeraldModel.market(out, market, market.to().equals(LocalDate.now(zone())), en);
		}
		out.append("<font color=\"B09878\">").append(en ? "Town stores and buyers, trades with at least one real character." : "Лавки и скупка, сделки, где хотя бы одна сторона — житель или игрок.").append("</font>");
		return out.append(back(en)).toString();
	}

	private static String records(boolean en)
	{
		final StringBuilder out = new StringBuilder(2000).append("<table width=500>");
		final List<PhantomLegends.Record> records = PhantomLegends.getInstance().records();
		for (PhantomLegends.Record record : records)
		{
			out.append("<tr><td width=90 valign=top><font color=\"B09878\">").append(PhantomHeraldModel.dated(record.at(), zone())).append("</font></td><td width=410><font color=\"D2C7B0\">").append(PhantomHeraldModel.clean(record.body())).append("</font></td></tr><tr><td height=6></td></tr>");
		}
		return out.append("</table>").append(records.isEmpty() ? "<font color=\"D2C7B0\">" + (en ? "No records yet." : "Рекордов пока нет.") + "</font>" : "").append(back(en)).toString();
	}

	public static PhantomHerald getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomHerald INSTANCE = new PhantomHerald();
	}
}
