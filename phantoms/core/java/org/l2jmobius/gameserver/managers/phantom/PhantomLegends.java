package org.l2jmobius.gameserver.managers.phantom;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Folk;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Legend;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Rumor;
import org.l2jmobius.gameserver.mechanics.olympiad.Hero;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * L2Hub: легенды и слухи (docs/PHANTOMS.md, «История мира»; ключ {@code HunterLegends}, по умолчанию выключен). Правила — {@link PhantomLegendModel}.
 * Осада, эпик, геройство, громкая ссора и рекорд ложатся в базу с участниками, итогом и источником. Кто был — рассказывает по-своему, кто не был — узнаёт от соседа по городу,
 * и это уже слух: он помечен и через {@code HunterLegendRumorDays} дней стирается. Запись при этом не меняется.
 * Мозгам — короткий файл {@value #FILE}; без мозгов на вопрос отвечает заготовка ({@link #answer}).
 */
public final class PhantomLegends
{
	private static final Logger LOGGER = Logger.getLogger(PhantomLegends.class.getName());

	private static final String FILE = "./log/L2HubLegends.json";
	static final int LEGENDS_MAX = 1000;
	private static final int RUMORS_MAX = 3000;
	private static final int RUMORS_PER_HEAD = 4;
	private static final int FILE_LEGENDS = 30;
	private static final int FILE_RUMORS = 1000;
	private static final long SPREAD_GAP = 300000;
	private static final long HERO_GAP = 600000;
	private static final long FILE_GAP = 60000;
	/** Пересказов за один обход мира. */
	private static final int SPREAD_MAX = 20;
	private static final int TOLD_MAX = 12;
	private static final int CELL = 600;
	private static final int NEAR = 1500;
	private static final int BOSS_NEAR = 2500;
	private static final int WITNESSES = 10;
	private static final int QUARRELS_PER_DAY = 3;
	/** Каждый такой слух попадает в «Вестник», %. */
	private static final int PRINTED = 30;
	private static final String TOPIC = "LEGEND";
	/** Служебная строка книги рекордов: прежних героев при первом включении новостью не считаем. */
	private static final String HEROES = "heroes";

	private static final Pattern ASK = Pattern.compile("(?iu)(что|ч[ёе]|как(ие|их)).{0,12}(слышн|нов(ого|ост))|слух|слышал|легенд|расска[зж]|news|rumou?r|legend|heard|what.?s new");
	private static final Map<Kind, Pattern> ABOUT = Map.of(
		Kind.SIEGE, Pattern.compile("(?iu)осад|зам(ок|ка|ке)|siege|castle"),
		Kind.EPIC, Pattern.compile("(?iu)эпик|антарас|валакас|баюм|закен|фринт|epic|antharas|valakas|baium|zaken|frintezza"),
		Kind.HERO, Pattern.compile("(?iu)геро[йяеи]|олимп|\\bhero|olymp"),
		Kind.RECORD, Pattern.compile("(?iu)рекорд|record"),
		Kind.QUARREL, Pattern.compile("(?iu)поссор|ссор|поруга|quarrel|beef"));

	record Record(String kind, long amount, int who, String name, long at, String body)
	{
	}

	private final Map<Integer, Legend> _legends = new ConcurrentHashMap<>();
	/** Кто слышал → легенда → слух. */
	private final Map<Integer, Map<Integer, Rumor>> _rumors = new ConcurrentHashMap<>();
	private final Map<String, Record> _records = new ConcurrentHashMap<>();
	private boolean _asked;
	private volatile boolean _loaded;
	private volatile boolean _dirty = true;
	private boolean _emptied;
	private long _nextSpread;
	private long _nextHeroes;
	private long _nextFile;

	private PhantomLegends()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_LEGENDS;
	}

	static boolean en()
	{
		return "en".equals(L2HubWorldConfig.LANGUAGE);
	}

	boolean loaded()
	{
		return _loaded;
	}

	private static boolean secret(Player player)
	{
		return PhantomManager.getInstance().isSecret(player);
	}

	private static String town(Player player)
	{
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

	static Folk folk(Player player, Role role)
	{
		return new Folk(player.getObjectId(), player.getName(), role);
	}

	// ---------- Проход ----------

	/** Из {@code PhantomHunterManager.control}, раз в 10 с. */
	void control(List<Player> world, long now)
	{
		if (!enabled() && !PhantomHerald.enabled())
		{
			if (!_emptied)
			{
				_emptied = true;
				forget();
			}
			return;
		}
		if (!_asked)
		{
			_asked = true;
			PhantomArchive.run("legends", 100, this::load);
		}
		if (!_loaded)
		{
			return;
		}
		if (now >= _nextHeroes)
		{
			_nextHeroes = now + HERO_GAP;
			heroes(now);
		}
		if (!enabled())
		{
			if (!_emptied)
			{
				_emptied = true;
				forget();
			}
			return;
		}
		_emptied = false;
		if (now >= _nextSpread)
		{
			_nextSpread = now + SPREAD_GAP;
			fade(now);
			spread(world, now);
		}
		if (_dirty && (now >= _nextFile))
		{
			_nextFile = now + FILE_GAP;
			_dirty = false;
			PhantomArchive.run("legends for the brain", 1, () -> write(json(now)));
		}
	}

	private void load() throws SQLException
	{
		for (Legend legend : PhantomArchive.select("SELECT * FROM l2hub_legends", PhantomLegends::read))
		{
			_legends.put(legend.id(), legend);
		}
		for (Rumor rumor : PhantomArchive.select("SELECT * FROM l2hub_rumors", rs -> new Rumor(rs.getInt("legend"), rs.getInt("holder"), rs.getString("name"), rs.getString("teller"), rs.getInt("hops"), rs.getLong("at"))))
		{
			if (_legends.containsKey(rumor.legend()))
			{
				_rumors.computeIfAbsent(rumor.holder(), id -> new ConcurrentHashMap<>()).put(rumor.legend(), rumor);
			}
		}
		for (Record record : PhantomArchive.select("SELECT * FROM l2hub_records", rs -> new Record(rs.getString("kind"), rs.getLong("amount"), rs.getInt("who"), rs.getString("name"), rs.getLong("at"), rs.getString("body"))))
		{
			_records.put(record.kind(), record);
		}
		_loaded = true;
		LOGGER.info("PhantomLegends: " + _legends.size() + " legends, " + count() + " rumors, " + _records.size() + " records.");
	}

	private static Legend read(ResultSet rs) throws SQLException
	{
		Kind kind;
		try
		{
			kind = Kind.valueOf(rs.getString("kind"));
		}
		catch (IllegalArgumentException e)
		{
			kind = Kind.RECORD;
		}
		return new Legend(rs.getInt("id"), rs.getString("mark"), kind, rs.getLong("at"), rs.getString("place"), rs.getString("title"), rs.getString("outcome"), rs.getString("source"), PhantomLegendModel.decode(rs.getString("folk")));
	}

	// ---------- События ----------

	/** Записать легенду. Та же отметка второй раз не пишется: ни повтор события, ни перезапуск запись не меняют. */
	void add(String mark, Kind kind, long at, String place, String title, String outcome, String source, Collection<Folk> folk)
	{
		if (!enabled())
		{
			return;
		}
		final Legend draft = new Legend(0, PhantomArchive.cut(mark, 96), kind, at, PhantomArchive.cut(place, 64), PhantomArchive.cut(title, 160), PhantomArchive.cut(outcome, 300), PhantomArchive.cut(source, 80), PhantomLegendModel.crowd(folk));
		PhantomArchive.run("legend " + mark, 3, () -> insert(draft));
	}

	private void insert(Legend draft) throws SQLException
	{
		final int rows = PhantomArchive.update("INSERT IGNORE INTO l2hub_legends (mark, kind, at, place, title, outcome, source, folk) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", draft.mark(), draft.kind().name(), draft.at(), draft.place(), draft.title(), draft.outcome(), draft.source(), PhantomLegendModel.encode(draft.folk()));
		for (Legend legend : PhantomArchive.select("SELECT * FROM l2hub_legends WHERE mark = ?", PhantomLegends::read, draft.mark()))
		{
			if ((_legends.putIfAbsent(legend.id(), legend) == null) && (rows > 0))
			{
				LOGGER.info("PhantomLegends: new legend #" + legend.id() + " " + legend.kind() + ": " + legend.title() + ". " + legend.outcome() + " (" + legend.source() + ", " + legend.folk().size() + " people).");
				PhantomHerald.getInstance().legend(legend);
			}
		}
		for (int id : PhantomLegendModel.surplus(_legends.values(), LEGENDS_MAX))
		{
			PhantomArchive.update("DELETE FROM l2hub_rumors WHERE legend = ?", id);
			PhantomArchive.update("DELETE FROM l2hub_legends WHERE id = ?", id);
			_legends.remove(id);
			_rumors.values().forEach(known -> known.remove(id));
		}
		_dirty = true;
	}

	/** Осада кончилась ({@link PhantomSiege}). Имена кланов, пусто — стража. */
	void siege(int castle, String castleName, long started, long now, String before, String after, boolean held, Collection<Folk> folk)
	{
		final boolean en = en();
		final long minutes = Math.max(1, (now - started) / 60000);
		final String old = before.isEmpty() ? (en ? "the guards" : "стражи") : (en ? "clan " : "клана ") + before;
		final String outcome = held ? (en ? "The castle stayed with " + (after.isEmpty() ? "the guards" : "clan " + after) : "Замок остался за " + (after.isEmpty() ? "стражей" : "кланом " + after)) : (en ? "The castle went from " + old + " to " + (after.isEmpty() ? "the guards" : "clan " + after) : "Замок перешёл от " + old + " к " + (after.isEmpty() ? "страже" : "клану " + after));
		add("siege:" + castle + ":" + (started / 60000), Kind.SIEGE, now, castleName, (en ? "the siege of " : "осада замка ") + castleName, outcome + (en ? ", " + minutes + " min of fighting." : ", бой шёл " + minutes + " мин."), en ? "siege record" : "запись осады", folk);
		final long fighters = folk.stream().filter(one -> (one.role() == Role.WINNER) || (one.role() == Role.LOSER)).count();
		record("siege", fighters, 0, after, (en ? "The largest siege: " : "Самая людная осада: ") + castleName + (en ? ", fighters: " : ", бойцов: ") + fighters);
	}

	/** Эпик повержен: зовёт скрипт летописи ({@code L2HubChronicle.onKill}), он один видит любое убийство. */
	public static void epicKilled(WorldObject boss, Player killer, String text)
	{
		if (!enabled() || (killer == null))
		{
			return;
		}
		if (secret(killer))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final String raid = PhantomRaid.getInstance().raidOf(killer);
		final List<Folk> folk = new ArrayList<>();
		folk.add(folk(killer, Role.WINNER));
		for (Player player : World.getVisibleObjectsInRange(boss, Player.class, BOSS_NEAR))
		{
			if (!secret(player))
			{
				final boolean own = (player.isInParty() && (player.getParty() == killer.getParty())) || ((raid != null) && raid.equals(PhantomRaid.getInstance().raidOf(player)));
				folk.add(folk(player, own ? Role.WINNER : Role.WITNESS));
			}
		}
		final boolean en = en();
		getInstance().add("epic:" + boss.getName() + ":" + (now / 60000), Kind.EPIC, now, town(killer), (en ? "the fight with " : "бой с эпиком ") + boss.getName(), text + ".", en ? "kill record" : "запись об убийстве", folk);
	}

	/** Рейд на эпика лёг ({@link PhantomRaid}). */
	void epicFailed(String boss, Player leader, Collection<Integer> members, int hp, long started)
	{
		if (!enabled())
		{
			return;
		}
		final List<Folk> folk = new ArrayList<>();
		folk.add(folk(leader, Role.LOSER));
		for (int id : members)
		{
			final Player member = World.getPlayer(id);
			if ((member != null) && !secret(member))
			{
				folk.add(folk(member, Role.LOSER));
			}
		}
		final boolean en = en();
		add("epicfail:" + boss + ":" + (started / 60000), Kind.EPIC, System.currentTimeMillis(), town(leader), (en ? "the raid on " : "рейд на эпика ") + boss, en ? "The raid failed, " + boss + " survived with " + hp + "% HP." : "Рейд лёг, " + boss + " остался жив: " + hp + "% HP.", en ? "raid record" : "запись рейда", folk);
	}

	/** Ссора громкая, если не первая ({@link PhantomStories#quarrel}). */
	static void quarrel(Player hunter, Player other, int count, String text)
	{
		if (!enabled() || (count < 2) || secret(hunter) || secret(other))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (getInstance()._legends.values().stream().filter(legend -> (legend.kind() == Kind.QUARREL) && ((now - legend.at()) < 86400000)).count() >= QUARRELS_PER_DAY)
		{
			return;
		}
		final List<Folk> folk = new ArrayList<>();
		folk.add(folk(hunter, Role.WINNER));
		folk.add(folk(other, Role.LOSER));
		witnesses(hunter, folk);
		final boolean en = en();
		getInstance().add("quarrel:" + Math.min(hunter.getObjectId(), other.getObjectId()) + ":" + Math.max(hunter.getObjectId(), other.getObjectId()) + ":" + (now / 60000), Kind.QUARREL, now, town(hunter), (en ? "the quarrel of " : "ссора ") + hunter.getName() + (en ? " and " : " и ") + other.getName(), text + ".", en ? "bystanders" : "свидетели ссоры", folk);
	}

	private static void witnesses(Player at, List<Folk> folk)
	{
		int left = WITNESSES;
		for (Player player : World.getVisibleObjectsInRange(at, Player.class, NEAR))
		{
			if ((left > 0) && !secret(player))
			{
				folk.add(folk(player, Role.WITNESS));
				left--;
			}
		}
	}

	private void heroes(long now)
	{
		final Map<Integer, String> names = new HashMap<>();
		final Map<Integer, Integer> counts = new HashMap<>();
		try
		{
			for (Map.Entry<Integer, StatSet> entry : Hero.getInstance().getHeroes().entrySet())
			{
				if (Hero.getInstance().isHero(entry.getKey()))
				{
					names.put(entry.getKey(), entry.getValue().getString("char_name", ""));
					counts.put(entry.getKey(), entry.getValue().getInt("count", 1));
				}
			}
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "PhantomLegends: heroes: " + e, e);
			return;
		}
		PhantomArchive.run("heroes", 1, () ->
		{
			final boolean first = !_records.containsKey(HEROES);
			for (Map.Entry<Integer, String> hero : names.entrySet())
			{
				final int id = hero.getKey();
				final String name = hero.getValue();
				final Record known = _records.get("hero:" + id);
				final int count = counts.get(id);
				if (name.isEmpty() || ((known != null) && (known.amount() >= count)) || secret(World.getPlayer(id)))
				{
					continue;
				}
				keep(new Record("hero:" + id, count, id, name, now, ""));
				if (!first)
				{
					final boolean en = en();
					add("hero:" + id + ":" + count, Kind.HERO, now, "", en ? name + " becoming a hero" : "геройство " + name, en ? name + " is a hero of the Olympiad, time " + count + "." : name + " — герой Олимпиады, " + count + "-й раз.", en ? "Olympiad heroes" : "список героев Олимпиады", List.of(new Folk(id, name, Role.WINNER)));
				}
			}
			if (first)
			{
				keep(new Record(HEROES, names.size(), 0, "", now, ""));
			}
		});
	}

	// ---------- Рекорды ----------

	/**
	 * Рекорд мира. Первое значение просто записывается, побитое становится легендой: прежний держатель в ней — другая сторона.
	 * @param who номер персонажа или 0
	 */
	void record(String kind, long amount, int who, String name, String body)
	{
		if ((amount <= 0) || (!enabled() && !PhantomHerald.enabled()))
		{
			return;
		}
		final Record quick = _records.get(kind);
		if ((quick != null) && (quick.amount() >= amount))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		PhantomArchive.run("record " + kind, 2, () ->
		{
			final Record old = _records.get(kind);
			if (!_loaded || ((old != null) && (old.amount() >= amount)))
			{
				return;
			}
			keep(new Record(kind, amount, who, PhantomArchive.cut(name, 35), now, PhantomArchive.cut(body, 300)));
			if ((old == null) || (who == 0))
			{
				return;
			}
			final List<Folk> folk = new ArrayList<>();
			folk.add(new Folk(who, name, Role.WINNER));
			if ((old.who() != 0) && (old.who() != who))
			{
				folk.add(new Folk(old.who(), old.name(), Role.LOSER));
			}
			final boolean en = en();
			add("record:" + kind + ":" + amount, Kind.RECORD, now, "", (en ? "the world record by " : "рекорд мира от ") + name, body + (en ? ". The previous one: " : ". Прежний: ") + old.name() + ", " + old.amount() + ".", en ? "book of records" : "книга рекордов", folk);
		});
	}

	private void keep(Record record) throws SQLException
	{
		PhantomArchive.update("REPLACE INTO l2hub_records (kind, amount, who, name, at, body) VALUES (?, ?, ?, ?, ?, ?)", record.kind(), record.amount(), record.who(), record.name(), record.at(), record.body());
		_records.put(record.kind(), record);
	}

	// ---------- Слухи ----------

	private int count()
	{
		return _rumors.values().stream().mapToInt(Map::size).sum();
	}

	private void fade(long now)
	{
		boolean gone = false;
		for (Map<Integer, Rumor> known : _rumors.values())
		{
			gone |= known.values().removeIf(rumor -> PhantomLegendModel.faded(rumor, now, PhantomHuntersConfig.HUNTER_LEGEND_RUMOR_DAYS));
		}
		if (gone)
		{
			_rumors.values().removeIf(Map::isEmpty);
			_dirty = true;
			PhantomArchive.run("old rumors", 1, () -> PhantomArchive.update("DELETE FROM l2hub_rumors WHERE at <= ?", now - (PhantomHuntersConfig.HUNTER_LEGEND_RUMOR_DAYS * 86400000L)));
		}
	}

	/** Соседи по городу: клетки по {@value #CELL}, каждый со случайным одним — не все со всеми. */
	private void spread(List<Player> world, long now)
	{
		final List<Legend> fresh = _legends.values().stream().filter(legend -> PhantomLegendModel.told(legend, now, PhantomHuntersConfig.HUNTER_LEGEND_RUMOR_DAYS))
			.sorted(Comparator.comparingInt((Legend legend) -> -legend.kind().weight).thenComparing(Comparator.comparingLong(Legend::at).reversed())).limit(TOLD_MAX).toList();
		if (fresh.isEmpty())
		{
			return;
		}
		final Map<Long, List<Player>> cells = new HashMap<>();
		for (Player player : world)
		{
			if (!secret(player) && !player.isInCombat() && PhantomCompat.isInTown(player))
			{
				cells.computeIfAbsent((((long) Math.floorDiv(player.getX(), CELL)) << 32) ^ (Math.floorDiv(player.getY(), CELL) & 0xFFFFFFFFL), key -> new ArrayList<>()).add(player);
			}
		}
		int left = SPREAD_MAX;
		final List<List<Player>> crowds = new ArrayList<>(cells.values());
		Collections.shuffle(crowds);
		for (List<Player> crowd : crowds)
		{
			Collections.shuffle(crowd);
			for (int i = 0; ((i + 1) < crowd.size()) && (left > 0); i += 2)
			{
				if (retell(crowd.get(i), crowd.get(i + 1), fresh, now) || retell(crowd.get(i + 1), crowd.get(i), fresh, now))
				{
					left--;
				}
			}
		}
	}

	private Rumor known(int who, int legend)
	{
		final Map<Integer, Rumor> known = _rumors.get(who);
		return known == null ? null : known.get(legend);
	}

	private boolean retell(Player teller, Player listener, List<Legend> fresh, long now)
	{
		if (PhantomRelations.getInstance().isEnemy(teller, listener))
		{
			return false;
		}
		for (Legend legend : fresh)
		{
			final Role role = legend.role(teller.getObjectId());
			final Rumor heard = known(teller.getObjectId(), legend.id());
			if ((role == null) && (heard == null))
			{
				continue;
			}
			final int hops = role != null ? 1 : heard.hops() + 1;
			if (!PhantomLegendModel.news(legend, listener.getObjectId(), known(listener.getObjectId(), legend.id()), hops) || !hear(new Rumor(legend.id(), listener.getObjectId(), listener.getName(), teller.getName(), hops, now)))
			{
				continue;
			}
			final String text = PhantomLegendModel.tell(legend, role != null ? role : Role.HEARSAY, teller.getName(), heard, en());
			LOGGER.info("PhantomLegends: " + teller.getName() + " (" + (role != null ? role : Role.HEARSAY) + ") tells " + listener.getName() + " about #" + legend.id() + ": " + text);
			if (PhantomBanter.audience(teller) && PhantomQuiet.getInstance().allowed(teller, TOPIC, now))
			{
				PhantomChat.getInstance().hunterSay(teller, text, TOPIC);
			}
			if (Rnd.get(100) < PRINTED)
			{
				PhantomHerald.getInstance().rumor(legend, new Rumor(legend.id(), listener.getObjectId(), listener.getName(), teller.getName(), hops, now));
			}
			return true;
		}
		return false;
	}

	/** Запомнить слух. Голова не резиновая: пятый вытесняет самый старый. */
	private boolean hear(Rumor rumor)
	{
		final Map<Integer, Rumor> known = _rumors.computeIfAbsent(rumor.holder(), id -> new ConcurrentHashMap<>());
		if (!known.containsKey(rumor.legend()) && (count() >= RUMORS_MAX))
		{
			return false;
		}
		known.put(rumor.legend(), rumor);
		final Rumor extra = known.size() <= RUMORS_PER_HEAD ? null : known.values().stream().min(Comparator.comparingLong(Rumor::at)).orElse(null);
		if (extra != null)
		{
			known.remove(extra.legend());
		}
		_dirty = true;
		PhantomArchive.run("rumor", 1, () ->
		{
			PhantomArchive.update("REPLACE INTO l2hub_rumors (legend, holder, name, teller, hops, at) VALUES (?, ?, ?, ?, ?, ?)", rumor.legend(), rumor.holder(), rumor.name(), rumor.teller(), rumor.hops(), rumor.at());
			if (extra != null)
			{
				PhantomArchive.update("DELETE FROM l2hub_rumors WHERE legend = ? AND holder = ?", extra.legend(), extra.holder());
			}
		});
		return true;
	}

	/**
	 * Ответ без мозгов на «что слышно?», «что там с осадой?».
	 * @return рассказ от лица охотника или {@code null}: не о том спросили или он ничего не знает
	 */
	String answer(Player hunter, String text)
	{
		if (!enabled() || !_loaded || (text == null) || secret(hunter))
		{
			return null;
		}
		final List<Kind> asked = new ArrayList<>();
		for (Map.Entry<Kind, Pattern> about : ABOUT.entrySet())
		{
			if (about.getValue().matcher(text).find())
			{
				asked.add(about.getKey());
			}
		}
		if (asked.isEmpty() && !ASK.matcher(text).find())
		{
			return null;
		}
		final int me = hunter.getObjectId();
		return _legends.values().stream().filter(legend -> (asked.isEmpty() || asked.contains(legend.kind())) && ((legend.role(me) != null) || (known(me, legend.id()) != null)))
			.max(Comparator.comparingInt((Legend legend) -> legend.kind().weight).thenComparingLong(Legend::at))
			.map(legend -> PhantomLegendModel.tell(legend, legend.role(me) != null ? legend.role(me) : Role.HEARSAY, hunter.getName(), known(me, legend.id()), en())).orElse(null);
	}

	// ---------- Для «Вестника» и мозгов ----------

	Legend legend(int id)
	{
		return _legends.get(id);
	}

	/** Рекорды для страницы: без служебных строк. */
	List<Record> records()
	{
		return _records.values().stream().filter(record -> !record.body().isEmpty()).sorted(Comparator.comparing(Record::kind)).toList();
	}

	/** Легенды, где он был, новые впереди. */
	List<Legend> of(int who, int max)
	{
		return _legends.values().stream().filter(legend -> legend.role(who) != null).sorted(Comparator.comparingLong(Legend::at).reversed()).limit(max).toList();
	}

	/** Живые слухи о легенде, свежие впереди. */
	List<Rumor> rumors(int legend, int max)
	{
		return _rumors.values().stream().map(known -> known.get(legend)).filter(rumor -> rumor != null).sorted(Comparator.comparingLong(Rumor::at).reversed()).limit(max).toList();
	}

	String json(long now)
	{
		final List<Legend> told = _legends.values().stream().sorted(Comparator.comparingInt((Legend legend) -> -legend.kind().weight).thenComparing(Comparator.comparingLong(Legend::at).reversed())).limit(FILE_LEGENDS).toList();
		final StringBuilder sb = new StringBuilder("{\"version\":1,\"time\":").append(now).append(",\"legends\":[");
		boolean first = true;
		for (Legend legend : told)
		{
			sb.append(first ? "\n" : ",\n").append("{\"id\":").append(legend.id()).append(",\"time\":").append(legend.at()).append(',');
			first = false;
			FakePlayerBrain.field(sb, "kind", legend.kind().name()).append(',');
			FakePlayerBrain.field(sb, "title", legend.title()).append(',');
			FakePlayerBrain.field(sb, "outcome", legend.outcome()).append(',');
			FakePlayerBrain.field(sb, "source", legend.source()).append(",\"folk\":{");
			boolean head = true;
			for (Folk one : legend.folk())
			{
				FakePlayerBrain.field(sb.append(head ? "" : ","), one.name(), one.role().name());
				head = false;
			}
			sb.append("}}");
		}
		sb.append("\n],\"rumors\":[");
		first = true;
		int left = FILE_RUMORS;
		for (Legend legend : told)
		{
			for (Rumor rumor : rumors(legend.id(), left))
			{
				sb.append(first ? "\n" : ",\n").append("{\"legend\":").append(rumor.legend()).append(",\"hops\":").append(rumor.hops()).append(",\"time\":").append(rumor.at()).append(',');
				first = false;
				FakePlayerBrain.field(sb, "name", rumor.name()).append(',');
				FakePlayerBrain.field(sb, "teller", rumor.teller()).append('}');
				left--;
			}
		}
		return sb.append("\n]}\n").toString();
	}

	private static void write(String json)
	{
		try
		{
			final Path file = Path.of(FILE);
			final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, json, StandardCharsets.UTF_8);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (Exception e)
		{
			LOGGER.warning("PhantomLegends: " + FILE + ": " + e.getMessage());
		}
	}

	/** Ключ выключен: мозги о легендах молчат, сами записи остаются. */
	private void forget()
	{
		_dirty = true;
		if (Files.exists(Path.of(FILE)))
		{
			write("{\"version\":1,\"time\":" + System.currentTimeMillis() + ",\"legends\":[],\"rumors\":[]}\n");
		}
	}

	// ---------- Самопроверка ----------

	/** Для {@link PhantomHistoryTest}: рассказать сейчас, не дожидаясь пяти минут. */
	void hurry()
	{
		_nextSpread = 0;
		_nextFile = 0;
	}

	public static PhantomLegends getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomLegends INSTANCE = new PhantomLegends();
	}
}
