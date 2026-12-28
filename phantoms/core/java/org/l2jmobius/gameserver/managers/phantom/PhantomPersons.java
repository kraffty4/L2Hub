// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomPersonModel.Candidate;
import org.l2jmobius.gameserver.managers.phantom.PhantomPersonModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomPersonModel.Person;

/**
 * L2Hub: за двумя охотниками стоит один человек (docs/PHANTOMS.md, раздел 4.188; ключ {@code HunterPersons}, по умолчанию выключен).
 * В мире всегда не больше одного героя. Характер, расписание, перерывы и память о людях — человека; сумка, деньги, опыт, клан и обучение споту — героя.
 * Кто сейчас играет, решает {@link #control} раз в 10 с по правилам {@link PhantomPersonModel}; вход и выход делает {@link PhantomHunterManager} обычным путём.
 * Человек хранится в глобальной переменной по имени основного героя. Память о людях переезжает к вошедшему герою ({@link #onEnter}).
 */
public final class PhantomPersons
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPersons.class.getName());

	private static final String VARIABLE = "L2HubPerson_";
	/** Когда этому игроку последний раз писали «это я», секунды Unix. */
	private static final String HELLO = "L2HubPersonHi_";
	private static final String FIND = "SELECT charId FROM characters WHERE char_name=? AND account_name=?";
	private static final String VARIABLES = "SELECT var, val FROM character_variables WHERE charId=?";
	private static final String FRIENDS = "SELECT friendId FROM character_friends WHERE charId=?";

	/** Меньше стольких мс герой в мире не проводит. */
	private static final long MIN_STAY = 300000;
	/** Между выходом одного героя и входом другого, мс. */
	private static final int PAUSE_MIN = 60000;
	private static final int PAUSE_MAX = 180000;
	/** Людей не хватает, а подобрать некого: искать снова не раньше, мс. */
	private static final long PICK_AGAIN = 600000;
	/** Просьба друга в силе столько, мс. */
	private static final long ASKED_FOR = 7200000;
	private static final long DAY = 86400;
	private static final int HELLO_CHANCE = 40;
	private static final int HELLO_DELAY_MIN = 30000;
	private static final int HELLO_DELAY_MAX = 90000;
	private static final long SAY_COOLDOWN = 60000;
	/** Хороший знакомый: благодарность от стольких очков и больше обиды. Друг — от 3. */
	private static final double ACQUAINTED = 2;
	private static final long CARRY_AGAIN = 60000;
	/** Переменная героя: счёт простоя мира при его первом входе. До этой отметки ему ничего не выплачивали. */
	private static final String PAID_FROM = "L2HubPersonPaidFrom";
	private static final int SOCIAL_ENTRIES = 30;

	private static final String[] HELLO_LINES = { "это я, %1$s, зашёл на %2$s", "о, привет. это %1$s, я сейчас на %2$s)" };
	private static final String[] HELLO_LINES_F = { "это я, %1$s, зашла на %2$s", "о, привет. это %1$s, я сейчас на %2$s)" };
	private static final String[] HERE_LINES = { "всё, я тут. это %1$s", "перезашёл, это %1$s. зови" };
	private static final String[] HERE_LINES_F = { "всё, я тут. это %1$s", "перезашла, это %1$s. зови" };
	private static final String[] OK_LINES = { "ок, ща перезайду, пара минут", "ща, дай пару минут" };
	private static final String[] LATER_LINES = { "ок, доделаю тут и перезайду", "ща закончу и перезайду" };
	private static final String[] BUSY_LINES = { "не могу, я тут с человеком договорился", "сорян, меня тут ждут этим персом" };

	/** Что человеку нужно от мира охотников. */
	interface Roster
	{
		/** Вся таблица охотников. */
		List<PhantomTemplate> all();

		/** Героя в мире не будет: сверх предела, запас или ушёл насовсем. */
		boolean gone(String name);

		/** Герой в мире или {@code null}. */
		Player online(String name);

		/** Герой входит, но не может (имя занято живым игроком): его очередь — другому. */
		boolean stuck(String name, long now);

		/** Ничем не занят: можно выйти ради другого героя. */
		boolean free(String name, long now);

		/** В игре есть живые. */
		boolean living();
	}

	/** Человек в мире: что помнится до перезапуска. */
	private static final class State
	{
		volatile Person person;
		/** Кому сейчас можно быть в мире: 0 или 1, −1 — перерыв между героями. */
		volatile int turn;
		int last = -1;
		long since;
		long seen;
		long entryAt;
		volatile int asked = -1;
		volatile long askedUntil;
		volatile int askedBy;
		volatile boolean hello;

		State(Person person)
		{
			this.person = person;
			turn = person.hero();
		}

		int index(String name)
		{
			return person.main().equals(name) ? 0 : 1;
		}
	}

	/**
	 * Герой не в мире: что о нём известно из базы.
	 * @param id 0 — такого персонажа ещё нет
	 */
	private record Offline(int id, Map<String, String> variables, Set<Integer> friends)
	{
		String text(String variable)
		{
			return variables.getOrDefault(variable, "");
		}

		long number(String variable, long missing)
		{
			try
			{
				return Long.parseLong(text(variable).strip());
			}
			catch (NumberFormatException e)
			{
				return missing;
			}
		}
	}

	/** Основной герой → человек, по записям мира. */
	private Map<String, Person> _all;
	private final Map<String, State> _states = new HashMap<>();
	/** Имя любого из двух героев → человек; ключ выключен — пусто. */
	private volatile Map<String, State> _byName = Map.of();
	private volatile Set<String> _shared;
	private final Map<String, Offline> _offline = new ConcurrentHashMap<>();
	private volatile Roster _roster;
	private long _pickAt;

	private PhantomPersons()
	{
	}

	private static State state(String name)
	{
		return name == null ? null : getInstance()._byName.get(name);
	}

	// ---------- Для остальных механик ----------

	/**
	 * @return имя человека: основной герой. У охотника без второго героя и при выключенном ключе — он сам
	 */
	static String person(String name)
	{
		final State s = state(name);
		return s == null ? name : s.person.main();
	}

	/** Все, кто когда-либо записан в пару: память у них уже могла стать общей, даже если ключ выключили или пары после старта ещё не собраны. */
	static boolean paired(String name)
	{
		return getInstance().shared().contains(name);
	}

	private Set<String> shared()
	{
		Set<String> shared = _shared;
		if (shared == null)
		{
			shared = ConcurrentHashMap.newKeySet();
			for (Person p : load().values())
			{
				shared.add(p.main());
				shared.add(p.twin());
			}
			_shared = shared;
		}
		return shared;
	}

	/**
	 * @return второй герой того же человека или {@code null}
	 */
	static String other(String name)
	{
		final State s = state(name);
		return s == null ? null : s.person.name(1 - s.index(name));
	}

	/**
	 * @return очередь этого героя; охотники без второго героя — всегда {@code true}
	 */
	static boolean plays(String name)
	{
		final State s = state(name);
		return (s == null) || (s.turn == s.index(name));
	}

	/** Герой, за которого человек сейчас не играет. */
	static boolean rests(String name)
	{
		final State s = state(name);
		// Смены идут и во время перерыва: играл последним тот, у кого память.
		return (s != null) && ((s.person.carrier() >= 0 ? s.person.carrier() : s.person.hero()) != s.index(name));
	}

	/** Друг попросил зайти этим героем: человек задержится в игре, даже если по расписанию ему пора. */
	static boolean expected(String name, long now)
	{
		final State s = state(name);
		return (s != null) && (now < s.askedUntil) && (s.asked == s.index(name));
	}

	/** Последняя проверка перед входом: второго героя в мире нет. */
	static boolean mayEnter(String name)
	{
		final String other = other(name);
		final Roster roster = getInstance()._roster;
		return (other == null) || (plays(name) && ((roster == null) || (roster.online(other) == null)));
	}

	// ---------- Кто играет ----------

	/**
	 * Раз в 10 с из {@code PhantomHunterManager.control}, до расписания.
	 */
	synchronized void control(Roster roster, long now)
	{
		_roster = roster;
		if (!PhantomHuntersConfig.HUNTER_PERSONS)
		{
			if (!_byName.isEmpty())
			{
				_byName = Map.of();
				_states.clear();
				_offline.clear();
				roster.all().forEach(template -> template.setPerson(null));
			}
			_pickAt = 0;
			return;
		}

		staff(roster, now);
		for (State s : new HashSet<>(_byName.values()))
		{
			turn(s, roster, now);
		}
	}

	/** Кто из записанных играет; не хватает — подобрать новых. */
	private void staff(Roster roster, long now)
	{
		if (_all == null)
		{
			_all = load();
		}
		final Map<String, PhantomTemplate> table = new HashMap<>();
		roster.all().forEach(template -> table.put(template.getName(), template));

		// Набор населения переименовывает и записи (population.py). Героя всё же нет в таблице — запись ждёт его возвращения.
		// Ушли насовсем оба — человек бросил игру. Записанные герои заняты всегда: двух людей за одним ником не бывает.
		final List<Person> people = new ArrayList<>();
		final Set<String> taken = new HashSet<>();
		final List<Person> records = new ArrayList<>(_all.values());
		records.sort(Comparator.comparingInt(Person::index));
		for (Person p : records)
		{
			final boolean clash = taken.contains(p.main()) || taken.contains(p.twin());
			taken.add(p.main());
			taken.add(p.twin());
			if (!clash && table.containsKey(p.main()) && table.containsKey(p.twin()) && (!roster.gone(p.main()) || !roster.gone(p.twin())))
			{
				people.add(p);
			}
		}
		final int lack = PhantomHuntersConfig.HUNTER_PERSON_COUNT - people.size();
		if ((lack > 0) && (now >= _pickAt))
		{
			_pickAt = now + PICK_AGAIN;
			final PhantomTemplate secret = PhantomData.getInstance().getReaper();
			final List<Candidate> free = new ArrayList<>();
			for (PhantomTemplate template : roster.all())
			{
				final String name = template.getName();
				if (!roster.gone(name) && !template.isReaper() && ((secret == null) || !secret.getName().equalsIgnoreCase(name)))
				{
					free.add(new Candidate(name, Kind.of(template), template.isFemale()));
				}
			}
			final int index = _all.values().stream().mapToInt(Person::index).max().orElse(-1) + 1;
			for (Person p : PhantomPersonModel.pick(free, taken, index, lack))
			{
				people.add(p);
				save(p);
				LOGGER.info(getClass().getSimpleName() + ": " + p.main() + " also plays " + p.twin() + ".");
			}
		}

		people.sort(Comparator.comparingInt(Person::index));
		final Map<String, State> byName = new HashMap<>();
		for (Person p : people.subList(0, Math.min(people.size(), PhantomHuntersConfig.HUNTER_PERSON_COUNT)))
		{
			final State s = _states.computeIfAbsent(p.main(), name -> new State(p));
			byName.put(p.main(), s);
			byName.put(p.twin(), s);
			table.get(p.twin()).setPerson(table.get(p.main()));
		}
		for (String name : _byName.keySet())
		{
			if (!byName.containsKey(name) && table.containsKey(name))
			{
				table.get(name).setPerson(null);
			}
		}
		_states.values().removeIf(s -> !byName.containsValue(s));
		_byName = byName;
	}

	private void turn(State s, Roster roster, long now)
	{
		Person p = s.person;
		final Player[] in =
		{
			roster.online(p.main()),
			roster.online(p.twin())
		};
		if ((in[0] != null) && (in[1] != null))
		{
			// Ключ включили, когда в мире были оба: лишний выйдет, как выходят по расписанию.
			s.turn = roster.gone(p.name(p.hero())) ? 1 - p.hero() : p.hero();
			s.seen = now;
			return;
		}

		final int here = in[0] != null ? 0 : in[1] != null ? 1 : -1;
		if (here >= 0)
		{
			_offline.remove(p.name(here));
			if (here != s.last)
			{
				s.last = here;
				s.since = now;
			}
			s.seen = now;
			if (p.hero() != here)
			{
				p = p.withHero(here);
				save(s, p);
			}
		}

		final boolean[] can =
		{
			!roster.gone(p.main()),
			!roster.gone(p.twin())
		};
		// Один не входит — играет второй. Не входят оба — дело не в герое (база, порт): пробуем как обычно.
		final boolean stuck = roster.stuck(p.main(), now);
		if (can[0] && can[1] && (stuck != roster.stuck(p.twin(), now)))
		{
			can[stuck ? 0 : 1] = false;
		}
		final boolean living = roster.living();
		final int asked = now < s.askedUntil ? s.asked : -1;
		final boolean[] meets =
		{
			can[0] && can[1] && ((living && meets(p.main(), in[0], asked < 0 ? 0 : s.askedBy)) || PhantomConsta.due(p.main(), now) || PhantomMeetings.due(p.main(), now)),
			can[0] && can[1] && ((living && meets(p.twin(), in[1], asked < 0 ? 0 : s.askedBy)) || PhantomConsta.due(p.twin(), now) || PhantomMeetings.due(p.twin(), now))
		};
		final int want = PhantomPersonModel.choose(p, can, meets, asked, now);
		if (here >= 0)
		{
			s.turn = (want >= 0) && (want != here) && ((want == asked) || ((now - s.since) >= MIN_STAY)) && roster.free(p.name(here), now) ? -1 : here;
			return;
		}

		s.last = -1;
		if (want < 0)
		{
			s.turn = -1;
			return;
		}
		if (want != p.hero())
		{
			save(s, p.withHero(want));
			if (s.seen > 0)
			{
				s.entryAt = Math.max(s.entryAt, s.seen + Rnd.get(PAUSE_MIN, PAUSE_MAX));
				s.hello = (now - s.seen) < PAUSE_MAX;
			}
			LOGGER.info(getClass().getSimpleName() + ": " + p.main() + " is going to play " + p.name(want) + ".");
		}
		s.turn = now >= s.entryAt ? want : -1;
	}

	/**
	 * Герой договорился с живым, который сейчас в игре: снова в пати ({@link PhantomPromises}), качаться вместе ({@link PhantomPact}) или закончить общий квест ({@link PhantomQuestTogether}).
	 * @param except тот, кто сам попросил зайти другим: его уговор героя не держит
	 */
	private boolean meets(String name, Player hero, int except)
	{
		if (PhantomPact.waitsOnline(name, except))
		{
			return true;
		}
		final Offline offline = hero == null ? offline(name) : null;
		if (PhantomQuestTogether.waitsOnline(hero, offline == null ? "" : offline.text(PhantomQuestTogether.DEAL), except, System.currentTimeMillis()))
		{
			return true;
		}
		return PhantomPromises.getInstance().waitsOnline(hero != null ? hero.getVariables().getString(PhantomPromises.VARIABLE, "") : offline != null ? offline.text(PhantomPromises.VARIABLE) : "", except);
	}

	// ---------- Память о людях ----------

	/**
	 * Герой входит в мир — до простоя и до первых слов: отношения, «кому писал» и друзья — человека.
	 */
	void onEnter(Player hunter)
	{
		final State s = state(hunter.getName());
		if (s == null)
		{
			return;
		}
		final Person p = s.person;
		final int me = s.index(hunter.getName());
		final String name = p.name(1 - me);
		_offline.remove(name);
		final Offline other = offline(name);
		if (other == null)
		{
			// База не ответила: своя память остаётся, сведёт следующий вход.
			return;
		}

		if (other.id() > 0)
		{
			final long otherPlayed = other.number(PhantomHunterManager.PLAYED_VARIABLE, 0);
			final double hours = PhantomHunterManager.getInstance().playedHours(hunter);
			final int how = PhantomPersonModel.handover(p, me, Math.round(hours * 3600), otherPlayed);
			PhantomRelations.getInstance().share(hunter, other.text(PhantomRelations.VARIABLE), otherPlayed / 3600.0, how, Set.of(hunter.getObjectId(), other.id()));
			final String social = hunter.getVariables().getString(PhantomInitiative.SOCIAL_VARIABLE, "");
			final String both = PhantomPersonModel.social(social, other.text(PhantomInitiative.SOCIAL_VARIABLE), how, SOCIAL_ENTRIES);
			if (!both.equals(social))
			{
				hunter.getVariables().set(PhantomInitiative.SOCIAL_VARIABLE, both);
			}
			// Простой мира человек отыграл одним героем: второму он уже не положен.
			final long paid = other.number(PhantomOfflineWorld.PAID, -1);
			final long own = hunter.getVariables().getLong(PhantomOfflineWorld.PAID, -1);
			if (own < 0)
			{
				// Новорождённому прошлое не оплатят, отметку ему поставит PhantomOfflineWorld. Это не выплата: простой остаётся за вторым.
				hunter.getVariables().set(PAID_FROM, GlobalVariablesManager.getInstance().getLong(PhantomWorldTime.DOWN_TOTAL, 0));
			}
			else if ((paid > own) && (paid > other.number(PAID_FROM, -1)))
			{
				hunter.getVariables().set(PhantomOfflineWorld.PAID, paid);
			}
			carry(s, hunter, me, otherPlayed);
		}

		if (s.hello)
		{
			s.hello = false;
			ThreadPool.schedule(() -> hello(s, hunter), Rnd.get(HELLO_DELAY_MIN, HELLO_DELAY_MAX));
		}
	}

	/**
	 * Память теперь у него. Сначала она сама, потом запись о ней: иначе убитый сервер оставил бы запись без памяти, и старая затёрла бы свежую.
	 */
	private void carry(State s, Player hunter, int me, long otherPlayed)
	{
		if (stored(hunter))
		{
			save(s, s.person.withCarrier(me, otherPlayed));
			return;
		}
		ThreadPool.schedule(() ->
		{
			if (hunter.isOnline() && (s.last == me))
			{
				carry(s, hunter, me, otherPlayed);
			}
		}, CARRY_AGAIN);
	}

	private static boolean stored(Player hunter)
	{
		try
		{
			return !hunter.getVariables().hasChanges() || hunter.getVariables().saveNow() || !hunter.getVariables().hasChanges();
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, PhantomPersons.class.getSimpleName() + ": memory of " + hunter.getName() + " was not stored, trying again.", e);
			return false;
		}
	}

	/**
	 * @return герой не в мире; {@code null} — база не ответила
	 */
	private Offline offline(String name)
	{
		final Offline known = _offline.get(name);
		if (known != null)
		{
			return known;
		}
		try (Connection con = DatabaseFactory.getConnection())
		{
			int id = 0;
			try (PreparedStatement ps = con.prepareStatement(FIND))
			{
				ps.setString(1, name);
				ps.setString(2, PhantomsConfig.PHANTOM_ACCOUNT);
				try (ResultSet rs = ps.executeQuery())
				{
					id = rs.next() ? rs.getInt("charId") : 0;
				}
			}
			final Map<String, String> variables = new HashMap<>();
			final Set<Integer> friends = new HashSet<>();
			if (id > 0)
			{
				try (PreparedStatement ps = con.prepareStatement(VARIABLES))
				{
					ps.setInt(1, id);
					try (ResultSet rs = ps.executeQuery())
					{
						while (rs.next())
						{
							variables.put(rs.getString("var"), rs.getString("val"));
						}
					}
				}
				try (PreparedStatement ps = con.prepareStatement(FRIENDS))
				{
					ps.setInt(1, id);
					try (ResultSet rs = ps.executeQuery())
					{
						while (rs.next())
						{
							friends.add(rs.getInt("friendId"));
						}
					}
				}
			}
			final Offline loaded = new Offline(id, variables, friends);
			_offline.put(name, loaded);
			return loaded;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": could not read " + name + " from the database.", e);
			return null;
		}
	}

	/**
	 * @return игрок — в друзьях у другого героя того же человека
	 */
	boolean friendOfOther(Player hunter, Player player)
	{
		final String other = other(hunter.getName());
		final Offline offline = other == null ? null : _offline.get(other);
		return (offline != null) && offline.friends().contains(player.getObjectId());
	}

	// ---------- Тайна ----------

	/**
	 * Можно ли сказать этому игроку, что оба героя — один человек: {@code friend} — да, {@code stranger} и {@code enemy} — нет.
	 */
	String tell(Player hunter, Player player)
	{
		if (PhantomManager.getInstance().isPhantom(player))
		{
			return "stranger";
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(hunter, player))
		{
			return "enemy";
		}
		final double gratitude = relations.gratitude(hunter, player);
		return hunter.getFriendList().contains(player.getObjectId()) || friendOfOther(hunter, player) || relations.isFriend(hunter, player) || ((gratitude >= ACQUAINTED) && (gratitude > relations.grudge(hunter, player))) ? "friend" : "stranger";
	}

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}): {@code "tell":"friend",}; у охотника без второго героя — ничего. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		if ((hunter != null) && (player != null) && (state(hunter.getName()) != null))
		{
			sb.append("\"tell\":\"").append(tell(hunter, player)).append("\",");
		}
	}

	/**
	 * Любому запросу мозгам от имени героя — кто он: {@code "person":{"main":…,"other":…}}. У остальных запрос не меняется.
	 */
	public static String enrich(String json)
	{
		final Map<String, State> people = getInstance()._byName;
		final int at = people.isEmpty() ? -1 : json.indexOf("\"fpc\":\"");
		final int end = at < 0 ? -1 : json.indexOf('"', at + 7);
		final String name = end < 0 ? null : json.substring(at + 7, end);
		final State s = name == null ? null : people.get(name);
		if (s == null)
		{
			return json;
		}
		return "{\"person\":{\"main\":\"" + s.person.main() + "\",\"other\":\"" + s.person.name(1 - s.index(name)) + "\"}," + json.substring(1);
	}

	// ---------- «Это я» ----------

	/** Перезашёл: тому, кто просил, — всегда; иначе твинк изредка пишет одному знакомому. */
	private void hello(State s, Player hunter)
	{
		if (!hunter.isOnline() || hunter.isDead() || (state(hunter.getName()) != s))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final int me = s.index(hunter.getName());
		final String other = s.person.name(1 - me);
		final Player asked = now < s.askedUntil ? World.getPlayer(s.askedBy) : null;
		if ((asked != null) && (s.asked == me) && "friend".equals(tell(hunter, asked)))
		{
			say(hunter, asked, "PERSON_HERE", asked.getName() + " просил тебя перезайти другим персонажем, и ты перезашёл: до этого ты был " + other + ". Скажи ему в личку одной короткой репликой, что ты уже тут", hunter.getAppearance().isFemale() ? HERE_LINES_F : HERE_LINES, other);
			return;
		}
		if ((me == 0) || (Rnd.get(100) >= HELLO_CHANCE))
		{
			return;
		}

		final PhantomRelations relations = PhantomRelations.getInstance();
		Player best = null;
		double most = -1;
		for (Player player : World.getPlayers())
		{
			if (!"friend".equals(tell(hunter, player)) || PhantomInitiative.ignored(hunter, player.getObjectId()) || !PhantomInitiative.getInstance().mayAddress(hunter, player, now) || (((now / 1000) - GlobalVariablesManager.getInstance().getLong(HELLO + player.getObjectId(), 0)) < DAY))
			{
				continue;
			}
			final double score = (friendOfOther(hunter, player) ? 3 : 0) + relations.gratitude(hunter, player);
			if (score > most)
			{
				best = player;
				most = score;
			}
		}
		if (best == null)
		{
			return;
		}
		// Ответа не ждёт: промолчит — не обида.
		PhantomInitiative.getInstance().book(hunter, best, now);
		GlobalVariablesManager.getInstance().set(HELLO + best.getObjectId(), now / 1000);
		PhantomGlobals.save(HELLO + best.getObjectId());
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		final String role = template == null ? "твинка" : role(Kind.of(template));
		say(hunter, best, "PERSON_HELLO", "ты перезашёл с персонажа " + other + " на своего второго, теперь ты на " + role + ". " + best.getName() + " знает тебя как " + other + ". Напиши ему в личку одну короткую реплику: что это ты и на ком зашёл", hunter.getAppearance().isFemale() ? HELLO_LINES_F : HELLO_LINES, other, PhantomSpeech.line(role));
	}

	private static String role(Kind kind)
	{
		return switch (kind)
		{
			case HEALER -> "хила";
			case BUFFER -> "баффера";
			case DWARF -> "гнома";
			case TANK -> "танка";
			default -> "основу";
		};
	}

	private static void say(Player hunter, Player player, String kind, String what, String[] lines, Object... args)
	{
		PhantomChat.getInstance().hunterEvent(hunter, player, kind, what, PhantomSpeech.format(lines[Rnd.get(lines.length)], args), SAY_COOLDOWN, true);
	}

	/**
	 * Друг просит зайти другим героем. Чужому и врагу герой про второго не скажет: его слова идут обычным разговором.
	 * @return просьба понята, ответ отправлен
	 */
	boolean onWhisper(Player player, Player hunter, String text)
	{
		final State s = state(hunter.getName());
		final Kind kind = s == null ? null : PhantomPersonModel.asked(text);
		if ((kind == null) || !"friend".equals(tell(hunter, player)))
		{
			return false;
		}
		final int me = s.index(hunter.getName());
		final PhantomTemplate other = PhantomData.getInstance().getTemplate(s.person.name(1 - me));
		final Roster roster = _roster;
		if ((other == null) || (roster == null) || roster.gone(other.getName()) || (Kind.of(other) != kind))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		if ((now < s.askedUntil) && (s.asked == (1 - me)) && (s.askedBy == player.getObjectId()))
		{
			// Уже обещал. На «ну зайди, ждём» отвечает обычный разговор.
			return false;
		}
		final Player first = (now < s.askedUntil) && (s.asked == me) && (s.askedBy != player.getObjectId()) ? World.getPlayer(s.askedBy) : null;
		if (((first != null) && first.isOnline()) || meets(hunter.getName(), hunter, player.getObjectId()))
		{
			say(hunter, player, "PERSON_ASKED", player.getName() + " просит тебя зайти другим твоим персонажем, " + other.getName() + ", а у тебя этим персонажем уговор с живым человеком, он в игре. Откажи одной короткой репликой, имени не называй", BUSY_LINES);
			return true;
		}
		s.askedBy = player.getObjectId();
		s.asked = 1 - me;
		s.askedUntil = now + ASKED_FOR;
		final boolean free = roster.free(hunter.getName(), now);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " asks " + hunter.getName() + " to play " + other.getName() + (free ? "." : ", busy for now."));
		say(hunter, player, "PERSON_ASKED", player.getName() + " просит тебя зайти другим твоим персонажем, " + other.getName() + ". Ты согласен: " + (free ? "выйдешь и зайдёшь через пару минут" : "но сначала закончишь то, чем занят; если ты в пати, зайдёшь, когда она разойдётся") + ". Ответь одной короткой репликой", free ? OK_LINES : LATER_LINES);
		return true;
	}

	// ---------- Хранение ----------

	private static Map<String, Person> load()
	{
		final Map<String, Person> all = new ConcurrentHashMap<>();
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Person p = PhantomPersonModel.decode(entry.getKey().substring(VARIABLE.length()), String.valueOf(entry.getValue()));
				if (p != null)
				{
					all.put(p.main(), p);
				}
			}
		}
		return all;
	}

	private void save(State s, Person p)
	{
		if (!p.equals(s.person))
		{
			s.person = p;
			save(p);
		}
	}

	private void save(Person p)
	{
		_all.put(p.main(), p);
		shared().addAll(List.of(p.main(), p.twin()));
		GlobalVariablesManager.getInstance().set(VARIABLE + p.main(), PhantomPersonModel.encode(p));
		PhantomGlobals.save(VARIABLE + p.main());
	}

	public static PhantomPersons getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomPersons INSTANCE = new PhantomPersons();
	}
}
