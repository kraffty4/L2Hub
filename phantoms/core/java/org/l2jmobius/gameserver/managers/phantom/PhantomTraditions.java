// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomPot.Stake;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Stage;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Tradition;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: традиции жителей (docs/PHANTOMS.md, «История мира»; ключ {@code HunterTraditions}, по умолчанию выключен). Житель сам заводит еженедельную встречу, турнир на опыт, праздник
 * или розыгрыш и платит за них своей аденой. Даты и шаги — {@link PhantomTraditionModel}, деньги — {@link PhantomPot}: у каждой суммы один исход.
 * Всё, что меняет состояние, идёт в потоке архива; тик охотника только ведёт приглашённых к месту ({@link #drive}).
 * Дату проспали вместе с сервером — взносы назад и следующая неделя; организатор ушёл насовсем или дважды не явился — роль у самого частого участника.
 */
final class PhantomTraditions
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTraditions.class.getName());
	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM HH:mm");
	/** Служебная строка книги рекордов: день, когда последний раз заводили новое. */
	private static final String FOUNDED = "tradition_day";

	private static final long PASS_GAP = 30000;
	private static final long HEIRS_GAP = 600000;
	private static final long POT_KEPT = 90L * 86400000;
	private static final int LEVEL_MIN = 20;
	private static final int LEVEL_GAP = 5;
	private static final int JOINS_PER_PASS = 2;
	/** Незнакомый заглянет на огонёк, % за проход; на одну дату таких не больше {@value #STRANGERS}. */
	private static final int STRANGER = 5;
	private static final int STRANGERS = 3;
	/** Позвали посреди боя с мобом: столько добивает, потом бросает и уходит. Ждать паузы на споте можно часами. */
	private static final long FIGHT_GRACE = 30000;
	private static final int PRESENT = 700;
	private static final int STAND = 150;
	private static final int WALK = 3000;
	private static final int EVENING_FROM = 18;
	private static final int EVENING_TO = 22;

	/** Кто был: {@code occurrence} — последняя дата, на которую записан; {@code start} — опыт на начало турнира, -1 — ещё не видели. */
	private record Entrant(int who, String name, int visits, long occurrence, long start)
	{
	}

	private static final class Call
	{
		final int x;
		final int y;
		final int z;
		volatile long until;
		/** Свой кач бросил ради встречи: потом его надо вернуть. */
		volatile boolean came;
		/** Когда застали в бою; 0 — не заставали. */
		volatile long fight;

		Call(int x, int y, int z, long until)
		{
			this.x = x;
			this.y = y;
			this.z = z;
			this.until = until;
		}
	}

	/** Трогает только поток архива. */
	private final Map<Integer, Tradition> _traditions = new HashMap<>();
	private final Map<Integer, Map<Integer, Entrant>> _folk = new HashMap<>();
	/** Традиция самопроверки. */
	private int _test;
	/** Дата, на которую организатора ждали и не дождались: традиция → дата. */
	private final Map<Integer, Long> _waited = new HashMap<>();
	private boolean _loaded;
	private int _foundedDay;
	private long _nextHeirs;

	/** Копия для окна {@link PhantomTodayCommand}: обновляет проход архива. */
	private volatile List<Tradition> _shown = List.of();
	/** Традиция → живые, которые сказали «приду»; до перезапуска. */
	private final Map<Integer, Map<Integer, Boolean>> _visitors = new ConcurrentHashMap<>();
	/** Кого позвали на место: читает тик охотника. */
	private final Map<Integer, Call> _calls = new ConcurrentHashMap<>();
	private final AtomicBoolean _busy = new AtomicBoolean();
	private long _nextPass;
	private volatile boolean _idle;

	private PhantomTraditions()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_TRADITIONS;
	}

	private static boolean en()
	{
		return PhantomLegends.en();
	}

	private static ZoneId zone()
	{
		return ZoneId.systemDefault();
	}

	private static String when(long at)
	{
		return Instant.ofEpochMilli(at).atZone(zone()).format(WHEN);
	}

	private static String title(Tradition tradition)
	{
		return PhantomTraditionModel.title(tradition.kind(), en());
	}

	private static String big(String text)
	{
		return text.substring(0, 1).toUpperCase() + text.substring(1);
	}

	// ---------- Проход ----------

	/** Из {@code PhantomHunterManager.control}, раз в 10 с. Выключили посреди сбора — взносы вернутся, решённое будет выдано. */
	void control(List<Player> world, long now)
	{
		final boolean on = enabled();
		if (on)
		{
			_idle = false;
		}
		if (_idle || (now < _nextPass) || !_busy.compareAndSet(false, true))
		{
			return;
		}
		_nextPass = now + PASS_GAP;
		final List<Player> people = List.copyOf(world);
		PhantomArchive.plain("traditions", 1, () ->
		{
			try
			{
				if (!on && !PhantomArchive.exists())
				{
					// Традиций здесь не заводили: базу больше не беспокоим.
					_idle = true;
					return;
				}
				PhantomArchive.tables();
				pass(on, people, now);
			}
			finally
			{
				_busy.set(false);
			}
		});
	}

	private void pass(boolean on, List<Player> world, long now) throws SQLException
	{
		if (!_loaded)
		{
			load(now);
		}
		for (int id : List.copyOf(_traditions.keySet()))
		{
			final Tradition tradition = _traditions.get(id);
			if (on)
			{
				step(tradition, world, now);
			}
			// Подарки праздника вносят до объявления: деньги бывают и у ждущей даты.
			else if ((giveBack(tradition) > 0) || (tradition.stage() != Stage.WAIT))
			{
				call(tradition, 0);
				save(tradition.again(PhantomTraditionModel.after(tradition, now, zone()), false, false));
				LOGGER.info("PhantomTraditions: #" + id + " is called off, HunterTraditions is off.");
			}
		}
		if (now >= _nextHeirs)
		{
			_nextHeirs = now + HEIRS_GAP;
			heirs();
			PhantomPot.sweep(now - POT_KEPT);
		}
		PhantomPot.deliver(who ->
		{
			final Player player = World.getPlayer(who);
			return PhantomManager.getInstance().isPhantom(player) && !PhantomTownStop.needsReload(player) ? player : null;
		});
		if (on)
		{
			found(world, now);
			_shown = List.copyOf(_traditions.values());
		}
		else
		{
			_idle = PhantomPot.open().isEmpty();
		}
	}

	private void load(long now) throws SQLException
	{
		for (Tradition tradition : PhantomArchive.select("SELECT * FROM l2hub_traditions", rs -> new Tradition(rs.getInt("id"), Kind.valueOf(rs.getString("kind")), rs.getInt("organizer"), rs.getString("name"), rs.getString("place"), rs.getInt("x"), rs.getInt("y"), rs.getInt("z"), rs.getInt("weekday"), rs.getInt("minute"), rs.getLong("fee"), rs.getLong("prize"), Stage.valueOf(rs.getString("stage")), rs.getLong("next_at"), rs.getInt("held"), rs.getInt("missed"), rs.getInt("absent"))))
		{
			_traditions.put(tradition.id(), tradition);
			_folk.put(tradition.id(), new HashMap<>());
		}
		PhantomArchive.select("SELECT * FROM l2hub_tradition_folk", rs ->
		{
			final Map<Integer, Entrant> folk = _folk.get(rs.getInt("tradition"));
			if (folk != null)
			{
				folk.put(rs.getInt("who"), new Entrant(rs.getInt("who"), rs.getString("name"), rs.getInt("visits"), rs.getLong("occurrence"), rs.getLong("start_score")));
			}
			return null;
		});
		_foundedDay = PhantomArchive.select("SELECT amount FROM l2hub_records WHERE kind = ?", rs -> rs.getInt(1), FOUNDED).stream().findFirst().orElse(0);
		_loaded = true;
		for (Tradition tradition : _traditions.values())
		{
			final long end = tradition.next() + tradition.kind().length;
			if ((tradition.stage() == Stage.RUN) && (now < end))
			{
				call(tradition, end);
			}
		}
		LOGGER.info("PhantomTraditions: " + _traditions.size() + " loaded, " + PhantomPot.open().size() + " stakes are not settled.");
	}

	private void save(Tradition tradition) throws SQLException
	{
		PhantomArchive.update("UPDATE l2hub_traditions SET organizer = ?, name = ?, fee = ?, prize = ?, stage = ?, next_at = ?, held = ?, missed = ?, absent = ? WHERE id = ?", tradition.organizer(), tradition.name(), tradition.fee(), tradition.prize(), tradition.stage().name(), tradition.next(), tradition.held(), tradition.missed(), tradition.absent(), tradition.id());
		_traditions.put(tradition.id(), tradition);
	}

	private void save(int tradition, Entrant entrant) throws SQLException
	{
		PhantomArchive.update("REPLACE INTO l2hub_tradition_folk (tradition, who, name, visits, occurrence, start_score, score) VALUES (?, ?, ?, ?, ?, ?, 0)", tradition, entrant.who(), entrant.name(), entrant.visits(), entrant.occurrence(), entrant.start());
		_folk.get(tradition).put(entrant.who(), entrant);
	}

	private static void news(Tradition tradition, String text, Player at)
	{
		LOGGER.info("PhantomTraditions: #" + tradition.id() + " " + text);
		PhantomNews.post("tradition", text, tradition.name(), at);
	}

	// ---------- Шаги ----------

	private void step(Tradition was, List<Player> world, long now) throws SQLException
	{
		final Tradition tradition = gone(was.organizer(), was.name()) ? handOver(was, "", now) : was;
		if (tradition == null)
		{
			return;
		}
		switch (PhantomTraditionModel.step(tradition, now))
		{
			case OPEN -> open(tradition, now);
			case START -> start(tradition, now);
			case FINISH -> finish(tradition, now, false);
			case INTERRUPTED -> finish(tradition, now, true);
			case MISSED -> missed(tradition, now);
			default ->
			{
				if (tradition.stage() == Stage.OPEN)
				{
					recruit(tradition, world);
				}
				else if ((tradition.stage() == Stage.RUN) && (tradition.kind() == Kind.TOURNAMENT))
				{
					// Кого на старте не было в мире — считаем с первой встречи.
					for (Entrant entrant : entrants(tradition))
					{
						final Player player = entrant.start() < 0 ? World.getPlayer(entrant.who()) : null;
						if (player != null)
						{
							save(tradition.id(), new Entrant(entrant.who(), entrant.name(), entrant.visits(), entrant.occurrence(), player.getExp()));
						}
					}
				}
			}
		}
	}

	private static List<String> purposes(Tradition tradition)
	{
		if (tradition.kind() != Kind.HOLIDAY)
		{
			return List.of(tradition.purpose());
		}
		// Подарки — каждый своим делом: одни вручат, остальные вернутся.
		final List<String> out = new ArrayList<>();
		for (int i = 0; i < PhantomTraditionModel.GIFTS; i++)
		{
			out.add(tradition.purpose() + ":" + i);
		}
		return out;
	}

	/** @return сколько взносов вернули этим вызовом */
	private static int giveBack(Tradition tradition) throws SQLException
	{
		int back = 0;
		for (String purpose : purposes(tradition))
		{
			back += PhantomPot.refund(purpose);
		}
		return back;
	}

	private List<Entrant> entrants(Tradition tradition)
	{
		return _folk.get(tradition.id()).values().stream().filter(entrant -> entrant.occurrence() == tradition.next()).sorted(Comparator.comparingInt(Entrant::who)).toList();
	}

	private void open(Tradition was, long now) throws SQLException
	{
		Tradition tradition = was;
		final Player organizer = World.getPlayer(tradition.organizer());
		if (!PhantomManager.getInstance().isPhantom(organizer))
		{
			_waited.put(tradition.id(), tradition.next());
			return;
		}
		if (tradition.kind().money())
		{
			final List<String> purposes = purposes(tradition);
			final List<Stake> stakes = new ArrayList<>();
			for (String purpose : purposes)
			{
				stakes.addAll(PhantomPot.stakes(purpose));
			}
			if (stakes.stream().anyMatch(stake -> !"HELD".equals(stake.state())))
			{
				// Деньги этой даты уже вернули, а записать не успели: второй раз на неё не собираем.
				giveBack(tradition);
				save(tradition.again(PhantomTraditionModel.after(tradition, now, zone()), false, false));
				return;
			}
			if (stakes.isEmpty())
			{
				// Доля кошелька — нынешнего и нынешнего организатора: за неделю мог и обеднеть, и смениться.
				final long prize = PhantomTraditionModel.prize(organizer.getAdena(), PhantomHuntersConfig.HUNTER_TRADITION_BUDGET);
				if (prize <= 0)
				{
					// Не по карману — такой же прогул: роль перейдёт к тому, кто потянет.
					_waited.put(tradition.id(), tradition.next());
					return;
				}
				if (prize != tradition.prize())
				{
					tradition = tradition.priced(prize);
					save(tradition);
				}
			}
			for (String purpose : purposes)
			{
				if (!PhantomPot.take(organizer, purpose, tradition.prize() / purposes.size()))
				{
					// Занят торгом или обеднел: окно сбора большое, попробуем в следующий проход.
					return;
				}
			}
		}
		join(tradition, organizer);
		save(tradition.stage(Stage.OPEN));
		final boolean en = en();
		final String fee = !tradition.kind().fee() ? "" : (en ? ", entry fee " : ", взнос ") + tradition.fee();
		final String where = tradition.kind() == Kind.TOURNAMENT ? "" : ", " + tradition.place();
		news(tradition, tradition.name() + (en ? " calls for " : " зовёт на ") + (en ? title(tradition) : accusative(tradition.kind())) + ": " + when(tradition.next()) + where + fee, organizer);
		if (PhantomBanter.audience(organizer))
		{
			PhantomChat.getInstance().hunterSay(organizer, (en ? "come to " : "приходите на ") + (en ? title(tradition) : accusative(tradition.kind())) + ", " + when(tradition.next()) + where + fee);
		}
	}

	private static String accusative(Kind kind)
	{
		return kind == Kind.MEETING ? "встречу знакомых" : PhantomTraditionModel.title(kind, false);
	}

	private void join(Tradition tradition, Player player) throws SQLException
	{
		final Entrant known = _folk.get(tradition.id()).get(player.getObjectId());
		save(tradition.id(), new Entrant(player.getObjectId(), player.getName(), known == null ? 0 : known.visits(), tradition.next(), -1));
	}

	/** Свои — друзья организатора и те, кто уже бывал; чужих — после них и не больше {@value #STRANGERS} на дату. По паре за проход, за два часа наберётся. */
	private void recruit(Tradition tradition, List<Player> world) throws SQLException
	{
		final Map<Integer, Entrant> folk = _folk.get(tradition.id());
		final Player organizer = World.getPlayer(tradition.organizer());
		final List<Player> people = new ArrayList<>(world);
		Collections.shuffle(people);
		final Map<Integer, Boolean> own = new HashMap<>();
		for (Player player : people)
		{
			own.put(player.getObjectId(), own(tradition, player, organizer));
		}
		people.sort(Comparator.comparingInt(player -> own.get(player.getObjectId()) ? 0 : 1));
		int size = 0;
		int strangers = 0;
		for (Entrant entrant : entrants(tradition))
		{
			size++;
			if ((entrant.who() != tradition.organizer()) && (entrant.visits() == 0) && !own.getOrDefault(entrant.who(), false))
			{
				strangers++;
			}
		}
		int left = JOINS_PER_PASS;
		for (Player player : people)
		{
			if ((left <= 0) || (size >= PhantomTraditionModel.FOLK_MAX))
			{
				return;
			}
			final Entrant known = folk.get(player.getObjectId());
			if (((known != null) && (known.occurrence() == tradition.next())) || !fits(player) || ((tradition.kind() == Kind.TOURNAMENT) && ((organizer == null) || (Math.abs(player.getLevel() - organizer.getLevel()) > LEVEL_GAP))))
			{
				continue;
			}
			if ((organizer != null) && PhantomRelations.getInstance().isEnemy(player, organizer))
			{
				continue;
			}
			final boolean stranger = !own.get(player.getObjectId());
			if (stranger && ((strangers >= STRANGERS) || (Rnd.get(100) >= STRANGER)))
			{
				continue;
			}
			if (tradition.kind().fee() && (!PhantomTraditionModel.affords(player.getAdena(), tradition.fee(), PhantomHuntersConfig.HUNTER_TRADITION_BUDGET) || !PhantomPot.take(player, tradition.purpose(), tradition.fee())))
			{
				continue;
			}
			join(tradition, player);
			LOGGER.info("PhantomTraditions: #" + tradition.id() + " " + player.getName() + " joins" + (tradition.kind().fee() ? " and pays " + tradition.fee() : "") + ".");
			size++;
			strangers += stranger ? 1 : 0;
			left--;
		}
	}

	private boolean own(Tradition tradition, Player player, Player organizer)
	{
		final Entrant known = _folk.get(tradition.id()).get(player.getObjectId());
		return ((known != null) && (known.visits() > 0)) || ((organizer != null) && PhantomRelations.getInstance().isFriend(player, organizer));
	}

	private static boolean fits(Player player)
	{
		return PhantomManager.getInstance().isPhantom(player) && !PhantomManager.getInstance().isSecret(player) && (player.getLevel() >= LEVEL_MIN) && player.isOnline() && !player.isDead() && !PhantomRed.is(player);
	}

	private void start(Tradition tradition, long now) throws SQLException
	{
		// Взнос мог лечь в базу перед самым падением, а запись участника — нет. Верим банку.
		if (tradition.kind().fee())
		{
			for (Stake stake : PhantomPot.stakes(tradition.purpose()))
			{
				final Entrant known = _folk.get(tradition.id()).get(stake.payer());
				if ((known == null) || (known.occurrence() != tradition.next()))
				{
					final String name = CharInfoTable.getInstance().getNameById(stake.payer());
					save(tradition.id(), new Entrant(stake.payer(), name == null ? "?" : name, known == null ? 0 : known.visits(), tradition.next(), -1));
				}
			}
		}
		final List<Entrant> entrants = entrants(tradition);
		final boolean en = en();
		if (entrants.size() < PhantomTraditionModel.FOLK_MIN)
		{
			giveBack(tradition);
			save(tradition.again(PhantomTraditionModel.after(tradition, now, zone()), false, false));
			news(tradition, big(title(tradition)) + (en ? " did not happen: too few people. " + tradition.name() + " will try again on " : ": народу не набралось. " + tradition.name() + " попробует ещё раз ") + when(_traditions.get(tradition.id()).next()), null);
			return;
		}
		if (tradition.kind() == Kind.TOURNAMENT)
		{
			for (Entrant entrant : entrants)
			{
				final Player player = World.getPlayer(entrant.who());
				save(tradition.id(), new Entrant(entrant.who(), entrant.name(), entrant.visits(), entrant.occurrence(), player == null ? -1 : player.getExp()));
			}
		}
		final Tradition run = tradition.stage(Stage.RUN);
		save(run);
		call(run, run.next() + run.kind().length);
		welcome(run);
		LOGGER.info("PhantomTraditions: #" + run.id() + " " + title(run) + " begins, " + entrants.size() + " people.");
	}

	/** Позвать на место до этого времени; 0 — отпустить. */
	private void call(Tradition tradition, long until)
	{
		if (tradition.kind() == Kind.TOURNAMENT)
		{
			return;
		}
		for (Entrant entrant : entrants(tradition))
		{
			if (until > 0)
			{
				_calls.put(entrant.who(), new Call(tradition.x(), tradition.y(), tradition.z(), until));
				continue;
			}
			// Тот же вызов: в нём отмечено, бросал ли он ради встречи свой кач.
			final Call call = _calls.get(entrant.who());
			if (call != null)
			{
				call.until = 0;
			}
		}
	}

	private void missed(Tradition tradition, long now) throws SQLException
	{
		giveBack(tradition);
		final Long waited = _waited.remove(tradition.id());
		// Сервер работал, а организатора весь сбор не было: это его прогул, а не сон мира.
		final boolean absent = (tradition.stage() == Stage.WAIT) && (waited != null) && (waited == tradition.next());
		final Tradition next = tradition.again(PhantomTraditionModel.after(tradition, now, zone()), false, absent);
		save(next);
		final boolean en = en();
		news(tradition, big(title(tradition)) + (en ? " did not happen on " : ": не состоялось, ") + when(tradition.next()) + (absent ? (!tradition.kind().money() || (World.getPlayer(tradition.organizer()) == null) ? (en ? ", " + tradition.name() + " did not show up in time" : ", " + tradition.name() + " вовремя не появился") : (en ? ", " + tradition.name() + " is short of adena" : ", у " + tradition.name() + " нет денег на банк")) : "") + (en ? ". Next: " : ". Следующая дата: ") + when(next.next()), null);
		if (next.absent() >= PhantomTraditionModel.ABSENT_MAX)
		{
			handOver(next, en ? " has not managed it for weeks" : " который раз не может собрать", now);
		}
	}

	private void finish(Tradition tradition, long now, boolean late) throws SQLException
	{
		final boolean en = en();
		final List<Entrant> entrants = entrants(tradition);
		final List<Entrant> present = new ArrayList<>();
		for (Entrant entrant : entrants)
		{
			final Player player = World.getPlayer(entrant.who());
			if ((player != null) && ((tradition.kind() == Kind.TOURNAMENT) || (player.calculateDistance2D(new Location(tradition.x(), tradition.y(), tradition.z())) <= PRESENT)))
			{
				present.add(entrant);
			}
		}
		LOGGER.info("PhantomTraditions: #" + tradition.id() + " ends, " + present.size() + " of " + entrants.size() + (tradition.kind() == Kind.TOURNAMENT ? " are in the world." : " are at the place."));
		final String result = switch (tradition.kind())
		{
			case MEETING -> late || (present.size() < 2) ? "" : (en ? "came: " : "пришли ") + names(present);
			case HOLIDAY -> gifts(tradition, present, late);
			default -> bank(tradition, entrants, late);
		};
		call(tradition, 0);
		final boolean done = !result.isEmpty();
		seen(tradition, done);
		if (done)
		{
			for (Entrant entrant : tradition.kind().fee() ? entrants : present)
			{
				save(tradition.id(), new Entrant(entrant.who(), entrant.name(), entrant.visits() + 1, entrant.occurrence(), entrant.start()));
			}
		}
		final Tradition next = tradition.again(PhantomTraditionModel.after(tradition, now, zone()), done, false);
		save(next);
		if (tradition.id() == _test)
		{
			_test = 0;
			PhantomHistoryTest.finished(tradition, done, purposes(tradition));
		}
		news(tradition, big(title(tradition)) + (en ? " by " : ", собирал" + (female(tradition.organizer()) ? "а " : " ")) + tradition.name() + ": " + (done ? result : (en ? "it fell apart" : "сорвалось") + (tradition.kind().money() ? (en ? ", the money is returned" : ", деньги вернули") : "")) + (en ? ". Next: " : ". Следующая дата: ") + when(next.next()), World.getPlayer(tradition.organizer()));
	}

	// ---------- Живые гости ----------

	/** Что сегодня у жителей: до конца встречи. */
	List<Tradition> today(long now)
	{
		if (!enabled())
		{
			return List.of();
		}
		final LocalDate day = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate();
		return _shown.stream().filter(tradition -> (now < (tradition.next() + tradition.kind().length)) && Instant.ofEpochMilli(tradition.next()).atZone(zone()).toLocalDate().equals(day)).sorted(Comparator.comparingLong(Tradition::next)).toList();
	}

	/** Живой сказал «приду»: гость, взносов с него не берут и на банк он не претендует. @return {@code false} — такой сегодня нет */
	boolean visit(int id, Player player, boolean comes, long now)
	{
		if (today(now).stream().noneMatch(tradition -> tradition.id() == id))
		{
			return false;
		}
		final Map<Integer, Boolean> visitors = _visitors.computeIfAbsent(id, key -> new ConcurrentHashMap<>());
		if (comes)
		{
			visitors.put(player.getObjectId(), Boolean.TRUE);
		}
		else
		{
			visitors.remove(player.getObjectId());
		}
		return true;
	}

	boolean visits(int id, Player player)
	{
		return _visitors.getOrDefault(id, Map.of()).containsKey(player.getObjectId());
	}

	/** Началось: организатор зовёт тех, кто обещал прийти. */
	private void welcome(Tradition tradition)
	{
		final Player organizer = World.getPlayer(tradition.organizer());
		for (int who : _visitors.getOrDefault(tradition.id(), Map.of()).keySet())
		{
			final Player player = World.getPlayer(who);
			if ((organizer != null) && (player != null) && player.isOnline())
			{
				PhantomCompanionManager.whisper(organizer, player, PhantomSpeech.format(tradition.kind() == Kind.TOURNAMENT ? "мы начали, болей за нас)" : "мы начинаем, подходи: %s", tradition.place()));
			}
		}
	}

	/** Кончилось: кто обещал и пришёл, тому организатор рад. Не пришёл — не беда, звал не он один. */
	private void seen(Tradition tradition, boolean done)
	{
		final Map<Integer, Boolean> visitors = _visitors.remove(tradition.id());
		final Player organizer = World.getPlayer(tradition.organizer());
		if ((visitors == null) || !done || (organizer == null) || (tradition.kind() == Kind.TOURNAMENT))
		{
			return;
		}
		for (int who : visitors.keySet())
		{
			final Player player = World.getPlayer(who);
			if ((player != null) && player.isOnline() && (player.getInstanceId() == 0) && (player.calculateDistance2D(new Location(tradition.x(), tradition.y(), tradition.z())) <= PRESENT))
			{
				PhantomRelations.getInstance().record(organizer, player, PhantomRelations.Kind.MEETING_KEPT);
				PhantomCompanionManager.whisper(organizer, player, PhantomSpeech.line("хорошо посидели) приходи ещё"));
			}
		}
	}

	private static boolean female(int who)
	{
		final Player player = World.getPlayer(who);
		return (player != null) && player.getAppearance().isFemale();
	}

	private static String names(List<Entrant> people)
	{
		final List<String> names = people.stream().map(Entrant::name).limit(8).toList();
		return people.size() + " (" + String.join(", ", names) + (people.size() > names.size() ? "…" : "") + ")";
	}

	/** @return кому подарки; пусто — праздника не вышло, всё вернулось организатору */
	private String gifts(Tradition tradition, List<Entrant> present, boolean late) throws SQLException
	{
		final List<Entrant> guests = new ArrayList<>(present);
		final List<String> purposes = purposes(tradition);
		final int giver = giver(PhantomPot.stakes(purposes.get(0)));
		guests.removeIf(entrant -> entrant.who() == giver);
		Collections.shuffle(guests);
		final List<String> lucky = new ArrayList<>();
		for (int i = 0; i < purposes.size(); i++)
		{
			final int before = PhantomTraditionModel.decided(PhantomPot.stakes(purposes.get(i)));
			if (before > 0)
			{
				guests.removeIf(entrant -> entrant.who() == before);
				lucky.add(name(tradition, before));
			}
		}
		for (String purpose : purposes)
		{
			if (!late && !guests.isEmpty() && (PhantomPot.pay(purpose, guests.get(0).who()) > 0))
			{
				lucky.add(guests.remove(0).name());
			}
		}
		giveBack(tradition);
		return lucky.isEmpty() ? "" : (en() ? "gifts of " : "подарки по ") + PhantomTraditionModel.gift(tradition.prize()) + (en() ? " adena: " : " адены: ") + String.join(", ", lucky);
	}

	/** Кто выложил банк или подарок: он платит до объявления, раньше всех. Роль посреди сбора могла перейти, а новый организатор — такой же участник со своим взносом. */
	private static int giver(List<Stake> stakes)
	{
		return stakes.isEmpty() ? 0 : stakes.get(0).payer();
	}

	private String name(Tradition tradition, int who)
	{
		final Entrant entrant = _folk.get(tradition.id()).get(who);
		return entrant == null ? "?" : entrant.name();
	}

	/** Весь банк одному. Решили раньше, до падения, — тот же победитель. @return пусто — банк вернулся */
	private String bank(Tradition tradition, List<Entrant> entrants, boolean late) throws SQLException
	{
		final List<Stake> stakes = PhantomPot.stakes(tradition.purpose());
		int winner = PhantomTraditionModel.decided(stakes);
		String how = "";
		if ((winner == 0) && !late)
		{
			if (tradition.kind() == Kind.RAFFLE)
			{
				// Кто выложил банк, сам не участвует: иначе скажут, что подстроил. Ушедшему насовсем банк тоже ни к чему.
				final int giver = giver(stakes);
				final List<Entrant> players = entrants.stream().filter(entrant -> (entrant.who() != giver) && !gone(entrant.who(), entrant.name()) && stakes.stream().anyMatch(stake -> stake.payer() == entrant.who())).toList();
				winner = players.isEmpty() ? 0 : players.get(Rnd.get(players.size())).who();
			}
			else
			{
				long best = 0;
				for (Entrant entrant : entrants)
				{
					final Player player = World.getPlayer(entrant.who());
					final long score = player == null ? 0 : PhantomTraditionModel.score(entrant.start(), player.getExp(), levelSize(entrant.start()));
					if (score > best)
					{
						best = score;
						winner = entrant.who();
					}
				}
				how = winner == 0 ? "" : (en() ? ", level progress " : ", прокачка ") + (best / 10) + "." + (best % 10) + "%";
			}
		}
		if (winner <= 0)
		{
			PhantomPot.refund(tradition.purpose());
			return "";
		}
		PhantomPot.pay(tradition.purpose(), winner);
		final long sum = stakes.stream().mapToLong(Stake::amount).sum();
		final String name = name(tradition, winner);
		PhantomLegends.getInstance().record("prize", sum, winner, name, en() ? name + " won " + PhantomHeraldModel.number(sum) + " adena: " + title(tradition) : name + " забрал" + (female(winner) ? "а" : "") + " банк " + PhantomHeraldModel.number(sum) + " адены: " + title(tradition));
		return (en() ? "winner " : "победил" + (female(winner) ? "а " : " ")) + name + how + (en() ? ", bank " : ", банк ") + sum + (en() ? " adena, " : " адены, участников ") + entrants.size() + (en() ? " people" : "");
	}

	private static long levelSize(long exp)
	{
		final ExperienceData table = ExperienceData.getInstance();
		int level = 1;
		while ((level < (table.getMaxLevel() - 1)) && (table.getExpForLevel(level + 1) <= exp))
		{
			level++;
		}
		return table.getExpForLevel(level + 1) - table.getExpForLevel(level);
	}

	// ---------- Роль организатора ----------

	/** Ушёл насовсем или персонажа больше нет. В перерыве — не ушёл. */
	private static boolean gone(int who, String name)
	{
		return PhantomLifecycle.getInstance().retired(name) || (CharInfoTable.getInstance().getNameById(who) == null);
	}

	/**
	 * Преемник — кто чаще бывал. Прежний ушёл насовсем — годится и тот, кого сейчас нет в игре: сразу после старта мир ещё пуст. Просто не справляется — только тот, кто в мире.
	 * Невыданное ушедшему отдаст ему {@link #heirs}.
	 * @return {@code null} — передать некому, традиции больше нет
	 */
	private Tradition handOver(Tradition tradition, String why, long now) throws SQLException
	{
		final List<Entrant> heirs = _folk.get(tradition.id()).values().stream().filter(entrant -> (entrant.who() != tradition.organizer()) && (why.isEmpty() || fits(World.getPlayer(entrant.who()))) && !gone(entrant.who(), entrant.name()))
			.sorted(Comparator.comparingInt((Entrant entrant) -> leads(entrant.who()) ? 1 : 0).thenComparing(Comparator.comparingInt(Entrant::visits).reversed()).thenComparingInt(Entrant::who)).toList();
		final boolean en = en();
		final boolean left = why.isEmpty();
		if (heirs.isEmpty())
		{
			if (!left)
			{
				return tradition;
			}
			call(tradition, 0);
			giveBack(tradition);
			PhantomArchive.update("DELETE FROM l2hub_traditions WHERE id = ?", tradition.id());
			PhantomArchive.update("DELETE FROM l2hub_tradition_folk WHERE tradition = ?", tradition.id());
			_traditions.remove(tradition.id());
			_folk.remove(tradition.id());
			news(tradition, big(title(tradition)) + (en ? " is no more: " + tradition.name() + " has left and nobody took over" : ": больше не собираются. " + tradition.name() + " не играет, а замены нет"), null);
			return null;
		}
		final Entrant heir = heirs.get(0);
		// Не успел объявить, а часть денег внёс: ему назад, новый начнёт со следующей даты.
		final Tradition led = ((tradition.stage() == Stage.WAIT) && (giveBack(tradition) > 0) ? tradition.again(PhantomTraditionModel.after(tradition, now, zone()), false, false) : tradition).led(heir.who(), heir.name());
		save(led);
		news(led, big(title(led)) + (en ? " is now run by " : ": теперь собирает ") + heir.name() + ". " + tradition.name() + (left ? (en ? " no longer plays" : " больше не играет") : why), World.getPlayer(heir.who()));
		return led;
	}

	private boolean leads(int who)
	{
		return _traditions.values().stream().anyMatch(tradition -> tradition.organizer() == who);
	}

	/** Невыданное тому, кого больше не будет, — нынешнему организатору этой традиции, а нет её — любому другому. */
	private void heirs() throws SQLException
	{
		for (Stake stake : PhantomPot.open())
		{
			final String name = "DUE".equals(stake.state()) ? CharInfoTable.getInstance().getNameById(stake.heir()) : "";
			if ((name != null) && (name.isEmpty() || !PhantomLifecycle.getInstance().retired(name)))
			{
				continue;
			}
			final String[] parts = stake.purpose().split(":");
			final Tradition own = parts.length < 2 ? null : _traditions.get(Integer.parseInt(parts[1]));
			final Tradition heir = own != null ? own : _traditions.values().stream().findFirst().orElse(null);
			if ((heir != null) && (PhantomPot.inherit(stake.heir(), heir.organizer()) > 0))
			{
				LOGGER.info("PhantomTraditions: adena of " + (name == null ? "#" + stake.heir() : name) + " goes to " + heir.name() + ".");
			}
		}
	}

	// ---------- Новая традиция ----------

	/** Раз в сутки по календарю, пока их меньше {@code HunterTraditionsMax}. */
	private void found(List<Player> world, long now) throws SQLException
	{
		final int today = PhantomHeraldModel.day(LocalDate.now(zone()));
		if ((_foundedDay >= today) || (_traditions.size() >= PhantomHuntersConfig.HUNTER_TRADITIONS_MAX))
		{
			return;
		}
		final List<Player> people = new ArrayList<>(world);
		Collections.shuffle(people);
		for (Player player : people)
		{
			if (fits(player) && PhantomTownStop.safe(player) && !leads(player.getObjectId()) && (create(player, now) != null))
			{
				_foundedDay = today;
				PhantomArchive.update("REPLACE INTO l2hub_records (kind, amount, who, name, at, body) VALUES (?, ?, 0, '', ?, '')", FOUNDED, (long) today, now);
				return;
			}
		}
	}

	private Tradition create(Player organizer, long now) throws SQLException
	{
		final long prize = PhantomPot.ready() ? PhantomTraditionModel.prize(organizer.getAdena(), PhantomHuntersConfig.HUNTER_TRADITION_BUDGET) : 0;
		Kind kind = Kind.MEETING;
		long least = Long.MAX_VALUE;
		long rarest = Long.MAX_VALUE;
		for (Kind one : Kind.values())
		{
			final long count = _traditions.values().stream().filter(tradition -> tradition.kind() == one).count();
			if (!one.money() || PhantomPot.ready())
			{
				rarest = Math.min(rarest, count);
			}
			if ((!one.money() || (prize > 0)) && (count < least))
			{
				kind = one;
				least = count;
			}
		}
		if (least > rarest)
		{
			// Такие уже есть, а чего нет — ему не по карману: пусть заведёт кто побогаче.
			return null;
		}
		final int weekday = Rnd.get(7) + 1;
		final int minute = (Rnd.get(EVENING_FROM, EVENING_TO) * 60) + (Rnd.get(2) * 30);
		return create(organizer, kind, kind.money() ? prize : 0, weekday, minute, PhantomTraditionModel.next(weekday, minute, now + 86400000, zone()));
	}

	private Tradition create(Player organizer, Kind kind, long prize, int weekday, int minute, long next) throws SQLException
	{
		String town = "";
		try
		{
			town = String.valueOf(MapRegionData.getInstance().getClosestTownName(organizer));
		}
		catch (RuntimeException e)
		{
			// Без названия места обойдёмся: координаты есть.
		}
		final int before = PhantomArchive.select("SELECT COALESCE(MAX(id), 0) FROM l2hub_traditions", rs -> rs.getInt(1)).get(0);
		PhantomArchive.update("INSERT INTO l2hub_traditions (kind, organizer, name, place, x, y, z, weekday, minute, fee, prize, stage, next_at, held, missed, absent) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'WAIT', ?, 0, 0, 0)", kind.name(), organizer.getObjectId(), organizer.getName(), PhantomArchive.cut(town, 64), organizer.getX(), organizer.getY(), organizer.getZ(), weekday, minute, kind.fee() ? PhantomTraditionModel.fee(prize) : 0L, prize, next);
		final int id = PhantomArchive.select("SELECT MAX(id) FROM l2hub_traditions WHERE id > ?", rs -> rs.getInt(1), before).get(0);
		final Tradition tradition = new Tradition(id, kind, organizer.getObjectId(), organizer.getName(), town, organizer.getX(), organizer.getY(), organizer.getZ(), weekday, minute, kind.fee() ? PhantomTraditionModel.fee(prize) : 0, prize, Stage.WAIT, next, 0, 0, 0);
		_traditions.put(id, tradition);
		_folk.put(id, new HashMap<>());
		final boolean en = en();
		news(tradition, tradition.name() + (en ? " starts a weekly tradition, " : (organizer.getAppearance().isFemale() ? " завела" : " завёл") + " еженедельную традицию: ") + title(tradition) + (en ? ". First time: " : ". Первый раз ") + when(next), organizer);
		return tradition;
	}

	/** Для {@link PhantomHistoryTest}: разовая дата через 11 минут, взносы собираются сразу. Дальше живёт как обычная. */
	void test(Player organizer, long now)
	{
		PhantomArchive.run("traditions test", 1, () ->
		{
			if (!_loaded)
			{
				load(now);
			}
			final long prize = PhantomPot.ready() ? PhantomTraditionModel.prize(organizer.getAdena(), PhantomHuntersConfig.HUNTER_TRADITION_BUDGET) : 0;
			final java.time.ZonedDateTime date = Instant.ofEpochMilli(now + PhantomTraditionModel.OPEN_LATEST + 90000).atZone(zone()).withSecond(0).withNano(0);
			_test = create(organizer, prize > 0 ? Kind.RAFFLE : Kind.MEETING, prize, date.getDayOfWeek().getValue(), (date.getHour() * 60) + date.getMinute(), date.toInstant().toEpochMilli()).id();
		});
	}

	// ---------- Тик охотника ----------

	/** Его позвали на место, и время ещё не вышло. */
	boolean awaits(Player player)
	{
		final Call call = _calls.get(player.getObjectId());
		return (call != null) && (System.currentTimeMillis() < call.until);
	}

	/**
	 * Приглашённый идёт к месту и стоит там до конца. Пати, рейд, ивенты и драка с персонажем важнее; бой с мобом — только {@value #FIGHT_GRACE} мс.
	 * @param called его ждёт живой, у него враг или проклятое оружие
	 */
	PhantomEvents.Drive drive(Player player, long now, boolean called)
	{
		final Call call = _calls.get(player.getObjectId());
		if (call == null)
		{
			return PhantomEvents.Drive.NONE;
		}
		// Место встречи — всегда город: красного там убьёт стража.
		final boolean busy = called || PhantomRed.is(player) || PhantomMeetings.goes(player.getName(), now) || player.isDead() || player.isInParty() || player.isInStoreMode() || player.isTeleporting() || player.isInDuel() || PhantomOutcast.getInstance().plays(player) || PhantomEvents.getInstance().isBusy(player) || PhantomOlympiad.getInstance().isBusy(player) || (PhantomRaid.getInstance().raidOf(player) != null)
			|| (player.isInCombat() && ((player.getPvpFlag() > 0) || ((player.getTarget() instanceof Player foe) && (foe != player))));
		if (now >= call.until)
		{
			_calls.remove(player.getObjectId(), call);
			return call.came && !busy ? PhantomEvents.Drive.DONE : PhantomEvents.Drive.NONE;
		}
		if (busy)
		{
			call.came = false;
			return PhantomEvents.Drive.NONE;
		}
		if (!call.came && player.isInCombat())
		{
			if (call.fight == 0)
			{
				call.fight = now;
			}
			if ((now - call.fight) < FIGHT_GRACE)
			{
				return PhantomEvents.Drive.NONE;
			}
		}
		call.came = true;
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		final int corner = Math.floorMod(player.getObjectId(), 8);
		final Location place = new Location(call.x + (int) (Math.cos((corner * Math.PI) / 4) * STAND), call.y + (int) (Math.sin((corner * Math.PI) / 4) * STAND), call.z);
		final double distance = player.calculateDistance2D(place);
		if (distance > STAND)
		{
			if (player.isSitting())
			{
				player.standUp();
			}
			else if (distance > WALK)
			{
				player.getAI().setIntentionActive();
				player.teleToLocation(new Location(call.x, call.y, call.z), true);
			}
			else if (!player.isMoving())
			{
				player.setRunning();
				PhantomHunterManager.runTo(player, place);
			}
		}
		return PhantomEvents.Drive.FIGHTS;
	}

	static PhantomTraditions getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomTraditions INSTANCE = new PhantomTraditions();
	}
}
