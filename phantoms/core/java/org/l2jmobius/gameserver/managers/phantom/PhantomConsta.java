// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Candidate;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Goal;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Guest;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Outcome;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Seat;

/**
 * L2Hub: консты — постоянные пати охотников с местами для живых (ключ {@code HunterConsta}, по умолчанию выключен). Правила — в {@link PhantomConstaModel}, окно — {@link PhantomConstaCommand}.
 * <ul>
 * <li>Складывается сама из тех, кто часто бывал в одной пати ({@link #note}), вокруг лидера; роли — танк, лекарь, баффер, урон, часть мест — только для живых.</li>
 * <li>Собирается три вечера в неделю в свой час по настоящему календарю ({@link PhantomDayCycle}) пати охотников ({@link PhantomHunterParty#gather}); нет своего — после ожидания зовёт замену той же роли, место остаётся за своим.</li>
 * <li>Живого лидер зовёт обычным окном «вступить в пати?». Пропустил вечер — место его, пока пропусков подряд не больше {@code HunterConstaHold}.</li>
 * </ul>
 * Хранится в глобальных переменных мира. Меняется только под замком объекта; остальные потоки (мозги, вход в мир, окно) читают снимки {@link #_view} без замка: изнутри
 * напарников и чата сюда приходят уже с их замками.
 */
public final class PhantomConsta
{
	private static final Logger LOGGER = Logger.getLogger(PhantomConsta.class.getName());

	/** {@code L2HubConsta_<номер>_<кусок>}: значение переменной Mobius не длиннее 255 знаков. */
	private static final String VARIABLE = "L2HubConsta_";
	private static final int ROW = 240;
	/** {@code L2HubConstaNote_<objectId>} — что сказать живому, когда он войдёт: {@code gone:<лидер>} или {@code lost:<лидер>}. */
	private static final String NOTE = "L2HubConstaNote_";
	private static final String CHAR_NAME = "SELECT char_name FROM characters WHERE charId=?";
	/** У охотника: с кем и сколько получасов был в пати. */
	private static final String BONDS = "L2HubConstaBonds";

	private static final long GAP = 30000;
	private static final long FOUND_GAP = 600000;
	/** Столько ждут своих, прежде чем звать замену или вести без лидера. */
	private static final long GRACE = 600000;
	/** Не собрались за столько — пешки свободны для рейдов и всего прочего. */
	private static final long GIVE_UP = 2700000;
	/** Живого зовут не чаще и не больше раз за вечер. */
	private static final long ASK_GAP = 300000;
	private static final int ASKS = 6;
	/** После стольких приглашений без ответа место в пати за живым больше не держат и замену ради него не выводят: вернётся по кнопке. */
	private static final int HOLD_ASKS = 2;
	/** Не удалён ли персонаж живого, не переименован ли. */
	private static final long VERIFY_GAP = 3600000;
	/** Вечер закрыт не позже чем через столько минут после конца — сервер работал. */
	private static final int CLOSE_LATE = 5;
	private static final long SAVE_GAP = 300000;
	private static final long OFFER_GAP = 259200000;
	/** За столько минут до сбора пешки уже входят в игру, а живому напоминают. */
	private static final int EARLY = 30;
	private static final int LENGTH = 150;
	/** Часто играют вместе: столько получасов за три недели. */
	private static final int MIN_BOND = 2;
	private static final int MIN_LEVEL = 20;
	private static final int FOUND_GAP_LEVELS = 5;
	/** Свои за неделю разошлись в уровнях — всё равно идут вместе. */
	private static final int LEVEL_GAP = 9;
	private static final int CORES = 30;
	private static final int POOL = 40;
	/** Обида сильнее этой — не возьмут. */
	private static final double FRESH_GRUDGE = 1;
	private static final int SALT_SKIP = 21;
	private static final int SALT_WEEK = 22;
	private static final int SKIP = 10;
	private static final long SAY_COOLDOWN = 60000;

	/** Мест у бафферов-пешек в мире без бесплатных бафов. */
	private static final int BUFFER_SEATS = 3;
	/** Кто из живых умеет только бафать: у {@link PhantomBufferSets#classRole} они «лекари» или бойцы. */
	private static final Set<String> BUFFERS = Set.of("PROPHET", "HIEROPHANT", "ORC_SHAMAN", "OVERLORD", "DOMINATOR", "WARCRYER", "DOOMCRYER", "SWORDSINGER", "SWORD_MUSE", "BLADEDANCER", "SPECTRAL_DANCER");

	private static final String[] TAKEN_LINES = { "взяли тебя, место твоё. по вечерам вместе", "ок, ты с нами. время смотри в .consta", "добро пожаловать в консту)" };
	private static final String[] TRIAL_LINES = { "давай на пробу: сходишь вечер с нами, а там решим", "ок, приходи на сбор, посмотрим как пойдёт" };
	private static final String[] REFUSED_LINES = { "не, после того что было не возьмём", "в консту? с тобой? не" };
	private static final String[] REMIND_LINES = { "скоро сбор консты, ты с нами?", "сегодня собираемся, не теряйся)", "через полчаса сбор, место твоё ждёт" };
	private static final String[] CALL_LINES = { "мы собрались, кидаю пати", "конста в сборе, лови инвайт", "го к нам, твоё место свободно" };
	private static final String[] BACK_LINES = { "о, вернулся) место твоё никто не занял", "наконец-то, без тебя не то", "с возвращением, всё как раньше" };
	private static final String[] LOST_LINES = { "тебя долго не было, место пришлось отдать. захочешь назад — просись", "мы взяли другого, ты совсем пропал. без обид" };
	private static final String[] LEFT_LINES = { "жаль. если что, просись обратно", "понял, удачи. с тобой было норм" };
	private static final String[] OFFER_LINES = { "слушай, мы с тобой часто ходим. давай к нам в консту, пиши .consta", "у нас в консте есть место, .consta — и ты с нами" };
	private static final String[] THANKS_LINES = { "свой подошёл, спс что подменил", "спс за помощь, наш вернулся" };
	private static final String[] GOAL_LINES = { "есть! цель взяли, ставим новую", "красавцы, дошли все. дальше больше" };
	private static final String FOUND_SHOUT = "собрали консту, играем по вечерам. кто хочет к нам — .consta";

	/** Ответ живому. */
	public enum Answer
	{
		/** Взяли насовсем. */
		TAKEN,
		/** Взяли на пробу. */
		TRIAL,
		/** Уже в консте. */
		ALREADY,
		/** Мест для живых нет или консты больше нет. */
		FULL,
		/** Уровень далеко. */
		LEVEL,
		/** Враг или свежая обида. */
		REFUSED,
		/** Здесь уже другой персонаж той же личности. */
		TWIN,
		OFF
	}

	/** Ответ на «позовите меня». */
	enum Come
	{
		ASKED,
		/** Некуда звать, он уже в пати или занят другим окном. */
		NO,
		/** С кем-то из собравшихся враждует. */
		ENEMY
	}

	/** Вечер в памяти: после перезапуска начинается заново, время в пати и состав — из базы. */
	private static final class Night
	{
		final long since;
		int leader;
		long saved;
		boolean gaveUp;
		/** Когда пати консты в последний раз была вместе. */
		long together;
		final Map<Integer, Long> asked = new HashMap<>();
		final Map<Integer, Integer> asks = new HashMap<>();
		/** Живые, что были в пати на прошлом проходе: тот же ли это вход в игру, видно по объекту. */
		final Map<Integer, Player> with = new HashMap<>();
		/** Сегодня без него: сам отказался или вышел. */
		final Set<Integer> silent = ConcurrentHashMap.newKeySet();
		final Set<Integer> met = new HashSet<>();

		Night(long now)
		{
			since = now;
			saved = now;
			together = now;
		}
	}

	/** Кого сейчас зовёт этот поток: свой по консте проверен здесь и идёт при разнице до {@value #LEVEL_GAP} уровней, а не до пяти. */
	private static final ThreadLocal<String> CALLING = new ThreadLocal<>();

	private final Map<Integer, Consta> _constas = new TreeMap<>();
	private final Map<Integer, Integer> _rows = new HashMap<>();
	private final Map<Integer, Night> _nights = new HashMap<>();
	/** Напоминание: игрок → день вечера. */
	private final Map<Integer, Long> _reminded = new HashMap<>();
	private final Map<Integer, Long> _offered = new HashMap<>();
	/** Снимки для чтения без замка. */
	private final Map<Integer, Consta> _view = new ConcurrentHashMap<>();
	/** Имя персонажа → номер консты. */
	private final Map<String, Integer> _of = new ConcurrentHashMap<>();
	/** Пешки, которых сегодня ждёт конста: рейды и ивенты их не берут. */
	private volatile Set<String> _reserved = Set.of();
	/** objectId живого → что ему сказать при встрече. */
	private final Map<Integer, String> _notes = new ConcurrentHashMap<>();
	private long _nextVerify;
	private long _last;
	private long _nextFound;

	private PhantomConsta()
	{
		load();
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CONSTA;
	}

	/**
	 * Личность персонажа. Единственное место, где это решается: у двух героев одного человека ({@link PhantomPersons}) она общая. Кто с кем в одну консту не идёт, проверяет
	 * {@link PhantomConstaModel#free}.
	 */
	static String person(String name)
	{
		return key(PhantomPersons.person(name));
	}

	// ---------- Тик ----------

	/**
	 * Из {@code PhantomHunterManager.control}, раньше рейдов: раз в {@value #GAP} мс — вечера, сбор, замены, раз в {@value #FOUND_GAP} мс — новая конста.
	 * @param hunting свободные охотники; те, кто нужен консте сегодня, из списка уходят
	 */
	void control(List<Player> hunting, long now)
	{
		if (!enabled())
		{
			_last = 0;
			_reserved = Set.of();
			return;
		}
		PhantomConstaCommand.register();
		if ((now - _last) >= GAP)
		{
			// Бесплатных бафов в мире нет — в составе и певец, и танцор, и шаман с профетом, но по одному.
			PhantomConstaModel.supports(PhantomRoles.buffsNeeded() ? BUFFER_SEATS : 1, this::buffSeat);
			final int seconds = _last == 0 ? 0 : (int) Math.min(90, (now - _last) / 1000);
			_last = now;
			synchronized (this)
			{
				for (Consta consta : new ArrayList<>(_constas.values()))
				{
					try
					{
						run(consta, hunting, now, seconds);
					}
					catch (Exception e)
					{
						LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": consta " + consta.id + " failed.", e);
					}
				}
				if (_nextFound == 0)
				{
					_nextFound = now + (FOUND_GAP / 5);
				}
				else if (now >= _nextFound)
				{
					_nextFound = now + FOUND_GAP;
					found(hunting, now);
				}
				reserve();
				tell();
				verify(now);
			}
		}
		hunting.removeIf(player -> player.isInParty() || _reserved.contains(key(player.getName())));
	}

	private void reserve()
	{
		final Set<String> names = new HashSet<>();
		for (Consta consta : _constas.values())
		{
			final Night night = _nights.get(consta.id);
			if ((consta.open != 0) && (night != null) && !night.gaveUp)
			{
				consta.seats.forEach(seat -> names.add(key(seat.name)));
			}
		}
		_reserved = names;
	}

	private void run(Consta consta, List<Player> hunting, long now, int seconds)
	{
		boolean changed = false;
		for (Seat seat : new ArrayList<>(consta.seats))
		{
			final int known = seat.charId;
			final Player player = player(seat);
			if (player != null)
			{
				changed |= (seat.level != player.getLevel()) || (seat.charId != known) || !seat.name.equals(player.getName());
				seat.level = player.getLevel();
				seat.name = player.getName();
			}
			if (!seat.live && PhantomLifecycle.getInstance().retired(seat.name))
			{
				PhantomConstaModel.remove(consta, seat.name);
				LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + seat.name + " left the game for good, the leader is " + consta.leader + ".");
				changed = true;
			}
		}

		final long day = PhantomDayCycle.day(now);
		final int minute = PhantomDayCycle.minuteOfDay(now);
		if ((consta.open != 0) && (PhantomConstaModel.evening(consta, day, minute) != consta.open))
		{
			finish(consta, (PhantomConstaModel.elapsed(consta, consta.open, day, minute) - consta.length) <= CLOSE_LATE);
			changed = true;
		}
		if (PhantomConstaModel.broken(consta))
		{
			dissolve(consta);
			return;
		}
		if (PhantomConstaModel.reached(consta))
		{
			reached(consta);
			changed = true;
		}
		if ((consta.open == 0) && PhantomConstaModel.open(consta, day, minute))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": evening " + (consta.evenings + 1) + " begins, waits for " + names(consta) + ".");
			changed = true;
		}
		if (consta.open != 0)
		{
			final Night night = _nights.computeIfAbsent(consta.id, id -> new Night(now));
			consta.worked += seconds;
			changed |= gather(consta, night, hunting, now, seconds, ((consta.length - PhantomConstaModel.elapsed(consta, consta.open, day, minute)) * 60000L) + now);
			if ((now - night.saved) >= SAVE_GAP)
			{
				night.saved = now;
				changed = true;
			}
		}
		else
		{
			remind(consta, day, minute);
		}
		offer(consta, now, day);
		if (changed)
		{
			store(consta);
		}
		else
		{
			view(consta);
		}
	}

	// ---------- Вечер ----------

	/** @return состав поменялся — записать сразу */
	private boolean gather(Consta consta, Night night, List<Player> hunting, long now, int seconds, long until)
	{
		final PhantomHunterParty parties = PhantomHunterParty.getInstance();
		final boolean late = (now - night.since) >= GRACE;
		Player leader = World.getPlayer(night.leader);
		final boolean kept = (leader != null) && parties.isConsta(leader);
		if (!kept)
		{
			leader = leader(consta, late, now);
			night.leader = leader == null ? 0 : leader.getObjectId();
		}
		if (leader == null)
		{
			giveUp(consta, night, now);
			return false;
		}

		// Свои, что уже в игре, и сегодняшние замены.
		final List<String> called = new ArrayList<>();
		consta.seats.stream().filter(seat -> !seat.live).forEach(seat -> called.add(seat.name));
		consta.guests.values().stream().filter(guest -> guest.here).forEach(guest -> called.add(guest.name));
		for (String name : called)
		{
			final Player member = pawn(name);
			if ((member == null) || (member == leader) || inParty(leader, member))
			{
				continue;
			}
			final boolean own = consta.seat(name) != null;
			if ((free(member) || parties.spare(member)) && (Math.abs(member.getLevel() - leader.getLevel()) <= (own ? LEVEL_GAP : FOUND_GAP_LEVELS)) && !hostile(leader, member) && (!own || makeRoom(consta, leader, name, now)))
			{
				if (own)
				{
					CALLING.set(key(name));
				}
				try
				{
					parties.gather(leader, member, until, now);
				}
				finally
				{
					CALLING.remove();
				}
			}
		}
		boolean changed = false;
		for (Guest guest : consta.guests.values())
		{
			final Player player = guest.here ? pawn(guest.name) : null;
			if (guest.here && ((player == null) || !inParty(leader, player)))
			{
				guest.here = false;
				guest.cover = "";
				changed = true;
			}
		}
		if (late)
		{
			changed |= substitute(consta, night, leader, hunting, until, now);
		}

		live(consta, night, leader, kept, now);
		if (parties.isConsta(leader) && leader.isInParty())
		{
			PhantomConstaModel.attend(consta, party(leader), seconds);
			night.together = now;
			night.gaveUp = false;
		}
		else
		{
			giveUp(consta, night, now);
		}
		return changed;
	}

	private void giveUp(Consta consta, Night night, long now)
	{
		if (!night.gaveUp && ((now - night.together) >= GIVE_UP))
		{
			night.gaveUp = true;
			LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": nobody to gather, hunters are free tonight.");
		}
	}

	/** Кто ведёт: постоянный лидер; не дождались — старший из тех, кто на каче. */
	private Player leader(Consta consta, boolean late, long now)
	{
		final List<String> ready = new ArrayList<>();
		for (Seat seat : consta.seats)
		{
			final Player player = seat.live ? null : pawn(seat.name);
			if (player == null)
			{
				continue;
			}
			if (free(player))
			{
				ready.add(seat.name);
			}
			else if (PhantomHunterParty.getInstance().spare(player))
			{
				// Качается в случайной пати пешек: отпросился, на следующем проходе свободен.
				PhantomHunterParty.getInstance().pull(player, now);
			}
		}
		final String name = PhantomConstaModel.lead(consta, ready);
		return name.isEmpty() || (!late && !name.equalsIgnoreCase(consta.leader)) ? null : pawn(name);
	}

	/** Замена отсутствующим и на пустые места: та же роль, близкий уровень, никому не враг; знакомые гости — первыми. Слоты живых, которых ещё ждут, не занимает. */
	private boolean substitute(Consta consta, Night night, Player leader, List<Player> hunting, long until, long now)
	{
		int slots = PhantomCompat.availablePartySlots(leader);
		final List<Player> own = new ArrayList<>();
		final Set<String> expected = new LinkedHashSet<>(party(leader));
		for (Seat seat : consta.seats)
		{
			final Player player = seat.live ? player(seat) : null;
			if ((player != null) && !night.silent.contains(player.getObjectId()))
			{
				own.add(player);
			}
			if ((player != null) && expected(consta, night, leader, player, now))
			{
				expected.add(seat.name);
				slots--;
			}
		}
		boolean changed = false;
		final long day = PhantomDayCycle.day(now);
		for (Map.Entry<Role, String> gap : PhantomConstaModel.gaps(consta, expected, PhantomCompat.partyMax(), liveSeats()))
		{
			if (slots <= 0)
			{
				break;
			}
			Player best = null;
			int bestScore = Integer.MIN_VALUE;
			for (Player player : hunting)
			{
				if ((role(player) != gap.getKey()) || (Math.abs(player.getLevel() - leader.getLevel()) > FOUND_GAP_LEVELS) || (player == leader) || taken(player.getName()) || !free(player) || !eligible(player) || !PhantomConstaModel.free(consta, player.getName(), PhantomConsta::person) || PhantomConstaModel.twin(consta, player.getName(), gap.getValue()) || hostileToAny(leader, player) || own.stream().anyMatch(live -> hostile(player, live)))
				{
					continue;
				}
				final Guest known = consta.guest(player.getName());
				final int score = (known == null ? 0 : known.evenings * 100) + (bond(leader, player, day) * 10) - Math.abs(player.getLevel() - leader.getLevel());
				if (score > bestScore)
				{
					best = player;
					bestScore = score;
				}
			}
			if (best == null)
			{
				continue;
			}
			final Guest guest = PhantomConstaModel.invite(consta, new Candidate(best.getName(), gap.getKey(), best.getLevel()), gap.getValue(), PhantomConsta::person);
			if (guest == null)
			{
				continue;
			}
			if (PhantomHunterParty.getInstance().gather(leader, best, until, now))
			{
				slots--;
				changed = true;
				LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + best.getName() + " (" + gap.getKey() + ") fills in for " + (gap.getValue().isEmpty() ? "an empty seat" : gap.getValue() + ", the seat stays his") + ".");
			}
			else
			{
				guest.here = false;
				guest.cover = "";
			}
		}
		return changed;
	}

	/** Живой в игре и ещё может прийти: место в пати ему оставляют. */
	private static boolean expected(Consta consta, Night night, Player leader, Player player, long now)
	{
		final int id = player.getObjectId();
		return PhantomNear.getInstance().isLive(player) && !player.isInParty() && !night.silent.contains(id) && !enemy(consta, leader, player)
			&& ((night.asks.getOrDefault(id, 0) < HOLD_ASKS) || ((now - night.asked.getOrDefault(id, 0L)) < ASK_GAP));
	}

	/** Пришёл свой, а пати полна: уступает замена. */
	private boolean makeRoom(Consta consta, Player leader, String name, long now)
	{
		if (PhantomCompat.availablePartySlots(leader) > 0)
		{
			return true;
		}
		final Guest guest = PhantomConstaModel.yields(consta, name);
		final Player player = guest == null ? null : pawn(guest.name);
		if (guest == null)
		{
			return false;
		}
		guest.here = false;
		guest.cover = "";
		if ((player != null) && inParty(leader, player))
		{
			PhantomCompanionManager.partySay(leader, line(THANKS_LINES));
			PhantomHunterParty.getInstance().pull(player, now);
			LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + guest.name + " makes room for " + name + ".");
		}
		return PhantomCompat.availablePartySlots(leader) > 0;
	}

	/** Живые со своим местом: позвать, поздороваться с вернувшимся, заметить, что ушёл сам. */
	private void live(Consta consta, Night night, Player leader, boolean kept, long now)
	{
		for (Seat seat : consta.seats)
		{
			if (!seat.live)
			{
				continue;
			}
			final Player player = player(seat);
			final int id = seat.charId;
			final Player before = night.with.get(id);
			if ((before != null) && (before != player))
			{
				// Вылетел или перезашёл, а не вышел из пати: позвать сразу и заново.
				night.with.remove(id);
				night.asked.remove(id);
				night.asks.remove(id);
			}
			if ((player == null) || !PhantomNear.getInstance().isLive(player))
			{
				continue;
			}
			if (inParty(leader, player))
			{
				night.with.put(id, player);
				night.silent.remove(id);
				if (night.met.add(id) && (seat.missed > 0) && (seat.tonight < PhantomConstaModel.ATTEND))
				{
					say(leader, player, "CONSTA_BACK", player.getName() + " — свой в вашей консте, пропустил прошлый сбор, и вот снова с вами на своём прежнем месте. Скажи ему одну короткую радостную реплику", BACK_LINES);
				}
				continue;
			}
			if (night.with.remove(id) != null)
			{
				if (kept)
				{
					// Пати цела, а он вышел: сегодня больше не звать.
					night.silent.add(id);
				}
				else
				{
					// Пати пересобирается: позвать сразу.
					night.asked.remove(id);
				}
			}
			if (night.silent.contains(id) || !PhantomHunterParty.getInstance().isConsta(leader) || player.isInParty() || busy(leader, player) || player.isInOlympiadMode() || PhantomEvents.getInstance().isBusy(player) || (night.asks.getOrDefault(id, 0) >= ASKS) || ((now - night.asked.getOrDefault(id, 0L)) < ASK_GAP) || enemy(consta, leader, player)
				|| ((night.asks.getOrDefault(id, 0) >= HOLD_ASKS) && (PhantomCompat.availablePartySlots(leader) == 0)))
			{
				continue;
			}
			night.asked.put(id, now);
			night.asks.merge(id, 1, Integer::sum);
			call(consta, leader, player, now);
		}
	}

	/** Открыто другое окно (обмен, чужое приглашение): приглашение не дойдёт, и замену ради него не выводить. */
	private static boolean busy(Player leader, Player player)
	{
		return leader.isProcessingRequest() || player.isProcessingRequest();
	}

	private boolean call(Consta consta, Player leader, Player player, long now)
	{
		if (busy(leader, player) || !makeRoom(consta, leader, player.getName(), now) || !PhantomCompat.askJoinParty(leader, player))
		{
			return false;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + leader.getName() + " invites " + player.getName() + " to his seat.");
		PhantomSaid.invited(leader, player);
		say(leader, player, "CONSTA_CALL", "сегодня вечер вашей консты, вы уже собрались, и ты только что кинул приглашение в пати игроку " + player.getName() + " — он в ней свой. Скажи ему это одной короткой репликой", CALL_LINES);
		return true;
	}

	private void remind(Consta consta, long day, int minute)
	{
		final long next = PhantomConstaModel.next(consta, day, minute);
		final int left = next < 0 ? Integer.MAX_VALUE : -PhantomConstaModel.elapsed(consta, next, day, minute);
		if ((left <= 0) || (left > EARLY))
		{
			return;
		}
		final Player leader = speaker(consta);
		for (Seat seat : consta.seats)
		{
			final Player player = seat.live ? player(seat) : null;
			if ((leader != null) && (player != null) && PhantomNear.getInstance().isLive(player) && consta.seats.stream().map(mate -> mate.live ? null : pawn(mate.name)).noneMatch(mate -> (mate != null) && hostile(mate, player)) && !Long.valueOf(next).equals(_reminded.put(player.getObjectId(), next)))
			{
				say(leader, player, "CONSTA_REMIND", "через " + left + " мин сбор вашей консты, а " + player.getName() + " в ней свой и сейчас в игре. Напомни ему одной короткой репликой", REMIND_LINES);
			}
		}
	}

	private void finish(Consta consta, boolean onTime)
	{
		final List<String> came = consta.seats.stream().filter(seat -> seat.tonight >= PhantomConstaModel.ATTEND).map(seat -> seat.name).toList();
		final Outcome outcome = PhantomConstaModel.close(consta, PhantomHuntersConfig.HUNTER_CONSTA_HOLD, PhantomCompat.partyMax(), liveSeats(), PhantomConsta::person, name -> _of.getOrDefault(key(name), consta.id) == consta.id, onTime);
		_nights.remove(consta.id);
		LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": evening is over, " + (outcome.held ? "held, came " + came : "not held, " + consta.failed + " in a row") + ".");
		for (Seat seat : outcome.joined)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + seat.name + " (" + seat.role + ") has a permanent seat now.");
		}
		for (Seat seat : outcome.lost)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + seat.name + " loses the seat, missed " + seat.missed + " evenings in a row.");
			final Player player = seat.live ? player(seat) : null;
			final Player leader = player == null ? null : speaker(consta);
			if (seat.live && (leader == null))
			{
				note(seat, "lost", consta.leader);
			}
			if (leader != null)
			{
				say(leader, player, "CONSTA_LOST", player.getName() + " был в вашей консте, но пропустил слишком много сборов подряд, и место отдали. Скажи ему об этом одной короткой репликой, без злости", LOST_LINES);
			}
		}
		if (!outcome.leader.isEmpty())
		{
			LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": the new leader is " + outcome.leader + ".");
		}
	}

	private void reached(Consta consta)
	{
		LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": goal reached: " + consta.goal + " " + consta.target + ".");
		final Player leader = speaker(consta);
		if ((leader != null) && leader.isInParty() && (consta.open != 0))
		{
			PhantomCompanionManager.partySay(leader, GOAL_LINES[Rnd.get(GOAL_LINES.length)]);
		}
		PhantomConstaModel.aim(consta, ExperienceData.getInstance().getMaxLevel() - 1);
	}

	private void dissolve(Consta consta)
	{
		LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + " falls apart: " + consta.count(false) + " hunters left, " + consta.failed + " evenings in a row not held.");
		consta.seats.stream().filter(seat -> seat.live).forEach(seat -> note(seat, "gone", consta.leader));
		_constas.remove(consta.id);
		_nights.remove(consta.id);
		_view.remove(consta.id);
		_of.values().removeIf(id -> id == consta.id);
		final List<String> names = new ArrayList<>();
		for (int i = 0; i < _rows.getOrDefault(consta.id, 0); i++)
		{
			names.add(VARIABLE + consta.id + "_" + i);
		}
		_rows.remove(consta.id);
		names.forEach(name -> GlobalVariablesManager.getInstance().remove(name));
		if (!names.isEmpty())
		{
			ThreadPool.execute(() -> PhantomGlobals.save(names.toArray(new String[0])));
		}
	}

	// ---------- Новая конста ----------

	/**
	 * Полчаса вместе в одной пати (из {@code PhantomHunterManager.together}): счёт лежит у охотника. Из него и складываются консты.
	 */
	static void note(Player hunter, Player member)
	{
		if (enabled())
		{
			hunter.getVariables().set(BONDS, PhantomConstaModel.bond(hunter.getVariables().getString(BONDS, ""), member.getObjectId(), PhantomDayCycle.day(System.currentTimeMillis())));
		}
	}

	private void found(List<Player> hunting, long now)
	{
		if (_constas.size() >= PhantomHuntersConfig.HUNTER_CONSTA_MAX)
		{
			return;
		}
		final long day = PhantomDayCycle.day(now);
		final List<Player> cores = new ArrayList<>(hunting);
		cores.removeIf(player -> !eligible(player) || taken(player.getName()));
		Collections.shuffle(cores);
		cores.sort(Comparator.comparing(player -> !PhantomDreams.wants(player, PhantomDreamModel.Kind.CONSTA)));
		for (Player core : cores.subList(0, Math.min(CORES, cores.size())))
		{
			// Знакомые и знакомые знакомых: всех охотников мира перебирать незачем.
			final Map<String, Player> pool = new HashMap<>();
			for (Player friend : friends(core, day))
			{
				pool.put(friend.getName(), friend);
				for (Player other : friends(friend, day))
				{
					if (pool.size() < POOL)
					{
						pool.putIfAbsent(other.getName(), other);
					}
				}
			}
			pool.remove(core.getName());
			if (pool.size() < (PhantomConstaModel.MIN_PAWNS - 1))
			{
				continue;
			}
			pool.put(core.getName(), core);
			final List<Candidate> candidates = new ArrayList<>();
			pool.values().stream().filter(player -> player != core).forEach(player -> candidates.add(candidate(player)));
			final List<Candidate> team = PhantomConstaModel.compose(candidate(core), candidates, (first, second) ->
			{
				final Player a = pool.get(first);
				final Player b = pool.get(second);
				return hostile(a, b) ? -1 : bond(a, b, day);
			}, MIN_BOND, FOUND_GAP_LEVELS, PhantomCompat.partyMax(), liveSeats(), PhantomConsta::person);
			if (!team.isEmpty())
			{
				create(team, now);
				return;
			}
		}
	}

	private Consta create(List<Candidate> team, long now)
	{
		int id = 1;
		while (_rows.containsKey(id))
		{
			id++;
		}
		final long day = PhantomDayCycle.day(now);
		final int minute = PhantomDayCycle.minuteOfDay(now);
		final Consta consta = new Consta(id);
		consta.founded = day;
		for (Candidate one : team)
		{
			PhantomConstaModel.admit(consta, one, false, false, day, PhantomCompat.partyMax(), liveSeats(), PhantomConsta::person);
		}
		consta.leader = team.get(0).name();
		final List<String> names = team.stream().map(Candidate::name).toList();
		PhantomConstaModel.schedule(consta, names, (name, on, at) -> !PhantomDayCycle.enabled() || PhantomDayCycle.wantsOnline(name, now + (((((on - day) * PhantomConstaModel.DAY) + at) - minute) * 60000L)), day, PhantomDayCycle.mix(consta.leader, 0, SALT_WEEK, 56), LENGTH);
		PhantomConstaModel.aim(consta, ExperienceData.getInstance().getMaxLevel() - 1);
		_constas.put(id, consta);
		store(consta);
		LOGGER.info(getClass().getSimpleName() + ": new " + title(consta) + ": " + names(consta) + "; gathers " + week(consta, now) + "; goal " + consta.goal + " " + consta.target + ".");
		final Player leader = pawn(consta.leader);
		if ((leader != null) && (liveSeats() > 0))
		{
			PhantomChat.getInstance().hunterShout(leader, FOUND_SHOUT);
		}
		return consta;
	}

	private List<Player> friends(Player hunter, long day)
	{
		final List<Player> friends = new ArrayList<>();
		for (int id : PhantomConstaModel.bonds(hunter.getVariables().getString(BONDS, ""), day).keySet())
		{
			final Player friend = World.getPlayer(id);
			if ((friend != null) && eligible(friend) && !taken(friend.getName()))
			{
				friends.add(friend);
			}
		}
		return friends;
	}

	/** Живому, с которым часто ходят, а места есть: позвать в консту самим. */
	private void offer(Consta consta, long now, long day)
	{
		if (freeLive(consta) == 0)
		{
			return;
		}
		for (Seat seat : consta.seats)
		{
			final Player hunter = seat.live ? null : pawn(seat.name);
			if (hunter == null)
			{
				continue;
			}
			for (Map.Entry<Integer, long[]> bond : PhantomConstaModel.bonds(hunter.getVariables().getString(BONDS, ""), day).entrySet())
			{
				final Player player = bond.getValue()[0] < MIN_BOND ? null : World.getPlayer(bond.getKey());
				if ((player != null) && PhantomNear.getInstance().isLive(player) && (own(player) == null) && ((now - _offered.getOrDefault(player.getObjectId(), 0L)) >= OFFER_GAP) && (check(consta, player) == null))
				{
					_offered.put(player.getObjectId(), now);
					say(hunter, player, "CONSTA_OFFER", "у тебя есть конста — постоянная пати, собирается по вечерам. Вы с игроком " + player.getName() + " часто ходите вместе, и место есть. Позови его одной короткой репликой и скажи, что просятся командой .consta", OFFER_LINES);
					return;
				}
			}
		}
	}

	// ---------- Живой ----------

	/** @return почему не возьмут или {@code null} */
	private Answer check(Consta consta, Player player)
	{
		if (!PhantomConstaModel.free(consta, player.getName(), PhantomConsta::person))
		{
			return Answer.TWIN;
		}
		if (!PhantomConstaModel.room(consta, role(player), true, PhantomCompat.partyMax(), liveSeats()))
		{
			return Answer.FULL;
		}
		final double level = consta.seats.stream().filter(seat -> !seat.live).mapToInt(seat -> seat.level).average().orElse(0);
		if (Math.abs(player.getLevel() - level) > LEVEL_GAP)
		{
			return Answer.LEVEL;
		}
		for (Seat seat : consta.seats)
		{
			final Player mate = seat.live ? null : pawn(seat.name);
			if ((mate != null) && (hostile(mate, player) || (PhantomRelations.getInstance().grudge(mate, player) >= FRESH_GRUDGE)))
			{
				return Answer.REFUSED;
			}
		}
		return null;
	}

	/**
	 * Живой просится в консту. Кого здесь знают по пати, берут сразу; незнакомого — на пробу: место станет постоянным после первого вечера.
	 */
	synchronized Answer apply(Player player, int id)
	{
		final Consta consta = _constas.get(id);
		if (!enabled() || (player == null) || PhantomManager.getInstance().isPhantom(player))
		{
			return Answer.OFF;
		}
		if (own(player) != null)
		{
			return Answer.ALREADY;
		}
		if (_of.containsKey(key(player.getName())))
		{
			// Место прежнего владельца имени: проверить, жив ли он, на ближайшем проходе.
			_nextVerify = 0;
			return Answer.FULL;
		}
		if (consta == null)
		{
			return Answer.FULL;
		}
		final Answer no = check(consta, player);
		final Player leader = speaker(consta);
		if (no != null)
		{
			if ((no == Answer.REFUSED) && (leader != null))
			{
				say(leader, player, "CONSTA_NO", player.getName() + " просится в вашу консту, а у вас на него обида. Откажи одной короткой репликой", REFUSED_LINES);
			}
			return no;
		}
		final long day = PhantomDayCycle.day(System.currentTimeMillis());
		boolean known = false;
		for (Seat seat : consta.seats)
		{
			final Player mate = seat.live ? null : pawn(seat.name);
			known |= (mate != null) && (bond(mate, player, day) >= 1);
		}
		final Seat seat = PhantomConstaModel.admit(consta, new Candidate(player.getName(), role(player), player.getLevel()), true, !known, day, PhantomCompat.partyMax(), liveSeats(), PhantomConsta::person);
		if (seat == null)
		{
			return Answer.FULL;
		}
		seat.charId = player.getObjectId();
		store(consta);
		LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + player.getName() + " (" + seat.role + ", level " + seat.level + ") " + (known ? "gets a permanent seat." : "is on trial."));
		if (leader != null)
		{
			say(leader, player, "CONSTA_JOIN", player.getName() + " попросился в вашу консту — постоянную пати, — и вы его взяли" + (known ? "" : " на пробу: сходит вечер, и место его") + ". Ответь одной короткой репликой", known ? TAKEN_LINES : TRIAL_LINES);
		}
		return known ? Answer.TAKEN : Answer.TRIAL;
	}

	/** Живой уходит из консты насовсем. */
	synchronized boolean leave(Player player)
	{
		final Consta consta = own(player);
		if (consta == null)
		{
			return false;
		}
		PhantomConstaModel.remove(consta, consta.seat(player.getName(), player.getObjectId()).name);
		store(consta);
		LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + player.getName() + " leaves.");
		final Player leader = speaker(consta);
		if (leader != null)
		{
			say(leader, player, "CONSTA_LEFT", player.getName() + " сказал, что уходит из вашей консты. Ответь одной короткой репликой, без обиды", LEFT_LINES);
		}
		return true;
	}

	/** «Сегодня без меня»: до конца вечера не звать. Место остаётся, вечер — пропуск. */
	synchronized boolean skip(Player player)
	{
		final Consta consta = own(player);
		final Night night = consta == null ? null : _nights.get(consta.id);
		return (night != null) && night.silent.add(player.getObjectId());
	}

	/** «Иду»: позвать ещё раз прямо сейчас. */
	synchronized Come come(Player player)
	{
		final Consta consta = enabled() ? own(player) : null;
		final Night night = consta == null ? null : _nights.get(consta.id);
		final Player leader = night == null ? null : World.getPlayer(night.leader);
		if ((leader == null) || player.isInParty() || !PhantomHunterParty.getInstance().isConsta(leader))
		{
			return Come.NO;
		}
		if (enemy(consta, leader, player))
		{
			return Come.ENEMY;
		}
		night.silent.remove(player.getObjectId());
		night.asks.remove(player.getObjectId());
		final long now = System.currentTimeMillis();
		night.asked.put(player.getObjectId(), now);
		return call(consta, leader, player, now) ? Come.ASKED : Come.NO;
	}

	private Consta own(Player player)
	{
		return find(_constas.values(), player);
	}

	private static Consta find(Collection<Consta> constas, Player player)
	{
		for (Consta consta : constas)
		{
			if (consta.seat(player.getName(), player.getObjectId()) != null)
			{
				return consta;
			}
		}
		return null;
	}

	// ---------- Кого уже нет ----------

	/**
	 * Полный или частичный сброс охотников ({@code PhantomHunterManager.reset}): у новых персонажей старых конст нет.
	 * @param names имена в нижнем регистре или {@code null} — все
	 */
	synchronized void onReset(Collection<String> names)
	{
		for (Consta consta : new ArrayList<>(_constas.values()))
		{
			if (names == null)
			{
				dissolve(consta);
				continue;
			}
			boolean changed = false;
			for (String name : names)
			{
				changed |= PhantomConstaModel.remove(consta, name) | (consta.guests.remove(name) != null);
			}
			if (changed && PhantomConstaModel.broken(consta))
			{
				dissolve(consta);
			}
			else if (changed)
			{
				store(consta);
			}
		}
	}

	private void note(Seat seat, String kind, String leader)
	{
		if (seat.charId != 0)
		{
			_notes.put(seat.charId, kind + ":" + leader);
			GlobalVariablesManager.getInstance().set(NOTE + seat.charId, kind + ":" + leader);
			ThreadPool.execute(() -> PhantomGlobals.save(NOTE + seat.charId));
		}
	}

	/** Место отдали или конста распалась, пока игрока не было: сказать, как только он в игре. */
	private void tell()
	{
		for (Map.Entry<Integer, String> entry : _notes.entrySet())
		{
			final Player player = World.getPlayer(entry.getKey().intValue());
			if ((player == null) || !PhantomNear.getInstance().isLive(player))
			{
				continue;
			}
			final String[] p = entry.getValue().split(":", 2);
			player.sendMessage(("gone".equals(p[0]) ? PhantomText.tr("Твоя конста распалась. Лидер был ") : PhantomText.tr("Тебя долго не было, и место в консте отдали. Лидер: ")) + p[p.length - 1] + ".");
			_notes.remove(entry.getKey());
			GlobalVariablesManager.getInstance().remove(NOTE + entry.getKey());
			ThreadPool.execute(() -> PhantomGlobals.save(NOTE + entry.getKey()));
		}
	}

	/** Раз в {@value #VERIFY_GAP} мс, запросы — вне тика: персонаж живого удалён — место свободно, переименован — имя новое. */
	private void verify(long now)
	{
		if (now < _nextVerify)
		{
			return;
		}
		_nextVerify = now + VERIFY_GAP;
		final Set<Integer> away = new HashSet<>();
		_constas.values().forEach(consta -> consta.seats.stream().filter(seat -> seat.live && (seat.charId != 0) && (player(seat) == null)).forEach(seat -> away.add(seat.charId)));
		if (!away.isEmpty())
		{
			ThreadPool.execute(() -> verified(away));
		}
	}

	private void verified(Set<Integer> away)
	{
		final Map<Integer, String> names = new HashMap<>();
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(CHAR_NAME))
		{
			for (int id : away)
			{
				ps.setInt(1, id);
				try (ResultSet rs = ps.executeQuery())
				{
					names.put(id, rs.next() ? rs.getString(1) : "");
				}
			}
		}
		catch (SQLException e)
		{
			// База не ответила: это не значит, что персонажа нет.
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": could not check the players of constas.", e);
			return;
		}
		synchronized (this)
		{
			for (Consta consta : _constas.values())
			{
				boolean changed = false;
				for (Seat seat : new ArrayList<>(consta.seats))
				{
					final String name = seat.live ? names.get(seat.charId) : null;
					if ((name == null) || name.equals(seat.name))
					{
						continue;
					}
					LOGGER.info(getClass().getSimpleName() + ": " + title(consta) + ": " + seat.name + (name.isEmpty() ? " is deleted, the seat is free." : " is " + name + " now."));
					if (name.isEmpty())
					{
						consta.seats.remove(seat);
					}
					else
					{
						seat.name = name;
					}
					changed = true;
				}
				if (changed)
				{
					store(consta);
				}
			}
		}
	}

	// ---------- Чтение без замка ----------

	/** @return консты мира, снимки */
	List<Consta> all()
	{
		final List<Consta> all = new ArrayList<>(_view.values());
		all.sort(Comparator.comparingInt(consta -> consta.id));
		return all;
	}

	/** @return снимок консты персонажа или {@code null} */
	Consta of(String name)
	{
		final Integer id = _of.get(key(name));
		return id == null ? null : _view.get(id);
	}

	/** @return снимок консты, где у этого персонажа место, или {@code null} */
	Consta of(Player player)
	{
		return find(_view.values(), player);
	}

	/** @return сколько ещё живых сюда возьмут */
	static int freeLive(Consta consta)
	{
		return PhantomConstaModel.freeLive(consta, PhantomCompat.partyMax(), liveSeats());
	}

	/** Вечер консты: пешка заходит в игру к сбору, даже если по своим суткам её бы не было. Раз в десять вечеров не выходит. */
	static boolean due(String name, long now)
	{
		if (!enabled())
		{
			return false;
		}
		final Consta consta = getInstance().of(name);
		if (consta == null)
		{
			return false;
		}
		final long at = now + (EARLY * 60000L);
		long evening = PhantomConstaModel.evening(consta, PhantomDayCycle.day(now), PhantomDayCycle.minuteOfDay(now));
		if (evening < 0)
		{
			evening = PhantomConstaModel.evening(consta, PhantomDayCycle.day(at), PhantomDayCycle.minuteOfDay(at));
		}
		return (evening > consta.closed) && (PhantomDayCycle.mix(name, evening, SALT_SKIP, 100) >= SKIP);
	}

	/** В консте есть живой со своим местом: старение ({@link PhantomLifecycle}) такую пешку из мира не уводит. */
	static boolean waits(String name)
	{
		final Consta consta = enabled() ? getInstance().of(name) : null;
		return (consta != null) && consta.seats.stream().anyMatch(seat -> seat.live && !seat.trial);
	}

	/** Лидер прямо сейчас зовёт этого своего: обычное «уровень близкий?» ({@code PhantomHunterManager.acceptsInvite}) не спрашивать. */
	static boolean calling(String name)
	{
		return key(name).equals(CALLING.get());
	}

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}): {@code "consta":{…},}; охотник не в консте или ключ выключен — ничего. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		final Consta consta = enabled() && (hunter != null) && (player != null) ? of(hunter.getName()) : null;
		if (consta == null)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final Seat seat = consta.seat(player.getName(), player.getObjectId());
		sb.append("\"consta\":{\"leader\":\"").append(consta.leader).append("\",\"next\":\"").append(nextTime(consta, now, false)).append("\",\"tonight\":").append(consta.open != 0);
		sb.append(",\"goal\":\"").append(consta.goal == Goal.LEVEL ? "level" : "evenings").append("\",\"target\":").append(consta.target).append(",\"member\":").append(seat != null);
		if (seat != null)
		{
			sb.append(",\"trial\":").append(seat.trial).append(",\"missed\":").append(seat.missed);
		}
		sb.append(",\"room\":").append((seat == null) && (of(player) == null) && (freeLive(consta) > 0)).append("},");
	}

	/** Для окна лаунчера и проверок ({@code L2HubHunters.json}): {@code ,"constas":[…]}. */
	void status(StringBuilder sb, long now)
	{
		if (!enabled())
		{
			return;
		}
		sb.append(",\"constas\":[");
		boolean first = true;
		for (Consta consta : all())
		{
			sb.append(first ? "" : ",").append("{\"id\":").append(consta.id).append(",\"leader\":\"").append(consta.leader).append("\",\"next\":").append(nextAt(consta, now)).append(",\"open\":").append(consta.open != 0);
			sb.append(",\"evenings\":").append(consta.evenings).append(",\"goal\":\"").append(consta.goal).append("\",\"target\":").append(consta.target).append(",\"seats\":[");
			first = false;
			boolean one = true;
			for (Seat seat : consta.seats)
			{
				sb.append(one ? "" : ",").append("{\"name\":\"").append(seat.name).append("\",\"role\":\"").append(seat.role).append("\",\"live\":").append(seat.live).append(",\"missed\":").append(seat.missed).append(",\"evenings\":").append(seat.evenings).append(",\"tonight\":").append(seat.tonight / 60).append('}');
				one = false;
			}
			sb.append("],\"guests\":[");
			one = true;
			for (Guest guest : consta.guests.values())
			{
				if (guest.here)
				{
					sb.append(one ? "" : ",").append("{\"name\":\"").append(guest.name).append("\",\"for\":\"").append(guest.cover).append("\"}");
					one = false;
				}
			}
			sb.append("]}");
		}
		sb.append(']');
	}

	/** Момент сбора ближайшего вечера; идущий — тоже. Часы — по календарю ПК, без сдвига суток. */
	static long nextAt(Consta consta, long now)
	{
		final long day = PhantomConstaModel.next(consta, PhantomDayCycle.day(now), PhantomDayCycle.minuteOfDay(now));
		return day < 0 ? 0 : start(consta, day).toInstant().toEpochMilli();
	}

	private static ZonedDateTime start(Consta consta, long day)
	{
		return LocalDate.ofEpochDay(day).atStartOfDay().plusMinutes(consta.start).minusHours(PhantomHuntersConfig.DAILY_RHYTHM_SHIFT).atZone(ZoneId.systemDefault());
	}

	/** Дни и час: «пн, ср, пт 20:00». */
	static String week(Consta consta, long now)
	{
		final Map<Integer, String> days = new TreeMap<>();
		String clock = "";
		final long today = PhantomDayCycle.day(now);
		for (long day = today; day < (today + 7); day++)
		{
			if (PhantomConstaModel.on(consta, day))
			{
				final ZonedDateTime start = start(consta, day);
				days.put(start.getDayOfWeek().getValue(), weekDay(start, true));
				clock = clock(start);
			}
		}
		return String.join(", ", days.values()) + " " + clock;
	}

	/** Ближайший сбор: «пт 20:00». */
	static String nextTime(Consta consta, long now, boolean window)
	{
		final long at = nextAt(consta, now);
		if (at == 0)
		{
			return "";
		}
		final ZonedDateTime start = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault());
		return weekDay(start, window) + " " + clock(start);
	}

	private static String weekDay(ZonedDateTime time, boolean window)
	{
		final String name = switch (time.getDayOfWeek())
		{
			case MONDAY -> "пн";
			case TUESDAY -> "вт";
			case WEDNESDAY -> "ср";
			case THURSDAY -> "чт";
			case FRIDAY -> "пт";
			case SATURDAY -> "сб";
			default -> "вс";
		};
		return window ? PhantomText.tr(name) : name;
	}

	private static String clock(ZonedDateTime time)
	{
		return String.format(Locale.ROOT, "%02d:%02d", time.getHour(), time.getMinute());
	}

	/** Сколько мест держим живым: пешкам остаётся не меньше трёх. */
	static int liveSeats()
	{
		return Math.max(0, Math.min(PhantomHuntersConfig.HUNTER_CONSTA_LIVE_SEATS, PhantomCompat.partyMax() - PhantomConstaModel.MIN_PAWNS));
	}

	// ---------- Мелочи ----------

	/** Пешка в мире или {@code null}. Не {@code World.getPlayer(имя)}: тот на каждое незнакомое имя ходит в базу. */
	private static Player pawn(String name)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
		return template == null ? null : PhantomManager.getInstance().getPhantom(template);
	}

	/** Чьё место: пешка — по имени, живой — по objectId. Записи без него — по имени среди тех, кто в игре. */
	static Player player(Seat seat)
	{
		if (!seat.live)
		{
			return pawn(seat.name);
		}
		if (seat.charId == 0)
		{
			for (Player player : World.getPlayers())
			{
				if (seat.name.equalsIgnoreCase(player.getName()))
				{
					seat.charId = player.getObjectId();
					return player;
				}
			}
			return null;
		}
		return World.getPlayer(seat.charId);
	}

	/** У пешки или у второго героя того же человека уже есть место в какой-то консте, или она сегодня кого-то подменяет: вечер у человека один. */
	private boolean taken(String name)
	{
		final String twin = PhantomPersons.other(name);
		return busy(name) || ((twin != null) && busy(twin));
	}

	private boolean busy(String name)
	{
		return _of.containsKey(key(name)) || _constas.values().stream().map(consta -> consta.guest(name)).anyMatch(guest -> (guest != null) && guest.here);
	}

	/** Живой враждует с лидером или с кем-то из своих, кто уже в пати. Мелкая обида своему не помеха, а враждебную замену не позовут вовсе. */
	private static boolean enemy(Consta consta, Player leader, Player player)
	{
		if (hostile(leader, player))
		{
			return true;
		}
		for (Seat seat : consta.seats)
		{
			final Player mate = seat.live ? null : pawn(seat.name);
			if ((mate != null) && inParty(leader, mate) && hostile(mate, player))
			{
				return true;
			}
		}
		return false;
	}


	/** Живого ищем по месту в консте: поиск по имени того, кого нет в мире, ушёл бы в базу. */
	private String buffSeat(String name)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
		if (template != null)
		{
			return PhantomRoles.buffSeat(template);
		}
		for (Consta consta : _constas.values())
		{
			final Seat seat = consta.seat(name);
			final Player player = (seat != null) && seat.live ? player(seat) : null;
			if (player != null)
			{
				return PhantomRoles.buffSeat(player);
			}
		}
		return "";
	}

	static Role role(Player player)
	{
		final PhantomTemplate template = PhantomManager.getInstance().isPhantom(player) ? PhantomData.getInstance().getTemplate(player.getName()) : null;
		if (template != null)
		{
			return Role.valueOf(template.getRole().name());
		}
		final String name = player.getPlayerClass().name();
		return BUFFERS.contains(name) ? Role.BUFFER : switch (PhantomBufferSets.classRole(player))
		{
			case "TANK" -> Role.TANK;
			case "HEALER" -> Role.HEALER;
			default -> Role.DAMAGE;
		};
	}

	private static Candidate candidate(Player player)
	{
		return new Candidate(player.getName(), role(player), player.getLevel());
	}

	/** Кого вообще берут в консту: обычный охотник не младше {@value #MIN_LEVEL}-го. */
	private static boolean eligible(Player player)
	{
		return PhantomHunterManager.getInstance().isHunter(player) && (player.getLevel() >= MIN_LEVEL) && !PhantomThanatos.is(player) && !PhantomManager.getInstance().isSecret(player) && !PhantomHunterManager.getInstance().isSpare(player.getName()) && !PhantomLifecycle.getInstance().retired(player.getName());
	}

	/** На каче, один и ничем не занят. */
	private static boolean free(Player player)
	{
		return !player.isInParty() && PhantomHunterManager.getInstance().isHunting(player) && !player.isTeleporting() && (player.getInstanceId() == 0) && !player.isCursedWeaponEquipped() && (PhantomRaid.getInstance().raidOf(player) == null) && !PhantomEvents.getInstance().isBusy(player) && !PhantomOlympiad.getInstance().isBusy(player) && !PhantomTrade.getInstance().holds(player);
	}

	private static boolean hostile(Player first, Player second)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		return relations.isEnemy(first, second) || relations.isEnemy(second, first) || PhantomCompat.atWar(first.getClan(), second.getClan());
	}

	private static boolean hostileToAny(Player leader, Player player)
	{
		if (!leader.isInParty())
		{
			return hostile(leader, player);
		}
		for (Player member : leader.getParty().getMembers())
		{
			if (hostile(member, player))
			{
				return true;
			}
		}
		return false;
	}

	/** Сколько получасов за три недели были в одной пати; друзьям — на один больше. */
	private static int bond(Player first, Player second, long day)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		return Math.max(points(first, second, day), points(second, first, day)) + (relations.isFriend(first, second) || relations.isFriend(second, first) ? 1 : 0);
	}

	private static int points(Player owner, Player other, long day)
	{
		if (!PhantomManager.getInstance().isPhantom(owner))
		{
			return 0;
		}
		final long[] row = PhantomConstaModel.bonds(owner.getVariables().getString(BONDS, ""), day).get(other.getObjectId());
		return row == null ? 0 : (int) row[0];
	}

	private static boolean inParty(Player leader, Player member)
	{
		return leader.isInParty() && member.isInParty() && (leader.getParty() == member.getParty());
	}

	private static Collection<String> party(Player leader)
	{
		final List<String> names = new ArrayList<>();
		if (leader.isInParty())
		{
			for (Player member : leader.getParty().getMembers())
			{
				if (member.isOnline())
				{
					names.add(member.getName());
				}
			}
		}
		else
		{
			names.add(leader.getName());
		}
		return names;
	}

	/** Кто говорит за консту: лидер, а его нет в игре — любой свой. */
	private static Player speaker(Consta consta)
	{
		final List<String> online = consta.seats.stream().filter(seat -> !seat.live && (pawn(seat.name) != null)).map(seat -> seat.name).toList();
		final String name = PhantomConstaModel.lead(consta, online);
		return name.isEmpty() ? null : pawn(name);
	}

	private static void say(Player hunter, Player player, String kind, String what, String[] lines)
	{
		PhantomChat.getInstance().hunterEvent(hunter, player, kind, what, lines[Rnd.get(lines.length)], SAY_COOLDOWN, true);
	}

	private static String line(String[] lines)
	{
		return lines[Rnd.get(lines.length)];
	}

	private static String title(Consta consta)
	{
		return "consta " + consta.id + " (" + consta.leader + ")";
	}

	private static String names(Consta consta)
	{
		final StringBuilder sb = new StringBuilder();
		for (Seat seat : consta.seats)
		{
			sb.append(sb.isEmpty() ? "" : ", ").append(seat.name).append(' ').append(seat.role).append(' ').append(seat.level).append(seat.live ? " (player)" : "");
		}
		return sb.toString();
	}

	private static String key(String name)
	{
		return name.toLowerCase(Locale.ROOT);
	}

	// ---------- Хранение ----------

	private void load()
	{
		final Map<Integer, Map<Integer, String>> found = new TreeMap<>();
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(NOTE))
			{
				try
				{
					_notes.put(Integer.parseInt(entry.getKey().substring(NOTE.length())), String.valueOf(entry.getValue()));
				}
				catch (NumberFormatException e)
				{
					// Не наша запись.
				}
				continue;
			}
			final String[] p = entry.getKey().startsWith(VARIABLE) ? entry.getKey().substring(VARIABLE.length()).split("_") : new String[0];
			try
			{
				if (p.length == 2)
				{
					found.computeIfAbsent(Integer.parseInt(p[0]), id -> new TreeMap<>()).put(Integer.parseInt(p[1]), String.valueOf(entry.getValue()));
				}
			}
			catch (NumberFormatException e)
			{
				// Не наша запись.
			}
		}
		for (Map.Entry<Integer, Map<Integer, String>> entry : found.entrySet())
		{
			final int last = entry.getValue().keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
			final List<String> rows = new ArrayList<>();
			for (int i = 0; i <= last; i++)
			{
				rows.add(entry.getValue().get(i));
			}
			// И у кривой записи номер занят: поверх неё ничего не пишем.
			_rows.put(entry.getKey(), last + 1);
			final Consta consta = PhantomConstaModel.decode(entry.getKey(), PhantomConstaModel.join(rows));
			if (consta == null)
			{
				LOGGER.warning(getClass().getSimpleName() + ": consta " + entry.getKey() + " is damaged and left alone.");
				continue;
			}
			_constas.put(consta.id, consta);
			view(consta);
		}
		if (!_constas.isEmpty())
		{
			LOGGER.info(getClass().getSimpleName() + ": " + _constas.size() + " constas.");
		}
	}

	private void view(Consta consta)
	{
		final Consta copy = PhantomConstaModel.decode(consta.id, PhantomConstaModel.encode(consta));
		if (copy == null)
		{
			return;
		}
		_view.put(consta.id, copy);
		final Set<String> names = new HashSet<>();
		copy.seats.forEach(seat -> names.add(key(seat.name)));
		_of.entrySet().removeIf(entry -> (entry.getValue() == consta.id) && !names.contains(entry.getKey()));
		names.forEach(name -> _of.put(name, consta.id));
	}

	/** Снимок и сразу в базу, одним запросом все куски. */
	private void store(Consta consta)
	{
		view(consta);
		final List<String> rows = PhantomConstaModel.split(PhantomConstaModel.encode(consta), ROW);
		final int before = _rows.getOrDefault(consta.id, 0);
		final List<String> names = new ArrayList<>();
		for (int i = 0; i < Math.max(before, rows.size()); i++)
		{
			final String name = VARIABLE + consta.id + "_" + i;
			names.add(name);
			if (i < rows.size())
			{
				GlobalVariablesManager.getInstance().set(name, rows.get(i));
			}
			else
			{
				GlobalVariablesManager.getInstance().remove(name);
			}
		}
		_rows.put(consta.id, rows.size());
		ThreadPool.execute(() -> PhantomGlobals.save(names.toArray(new String[0])));
	}

	// ---------- Самопроверка ----------

	/**
	 * Самопроверка CONSTA ({@code HuntersSelfTest}, только на копии базы; нужен {@code HunterConsta}): собрать консту из свободных на каче, начать вечер сейчас, через 4 минуты посмотреть пати,
	 * через 16 — закончить вечер, проверить стаж и запись, консту убрать.
	 * @param hunters охотники в мире
	 */
	static void selfTest(List<Player> hunters)
	{
		final String tag = "PhantomConsta: SelfTest CONSTA: ";
		final PhantomConsta self = getInstance();
		if (!enabled())
		{
			LOGGER.info(tag + "HunterConsta is off, done.");
			return;
		}
		final long now = System.currentTimeMillis();
		final List<Player> free = new ArrayList<>(hunters);
		free.removeIf(player -> !free(player) || !eligible(player) || self.taken(player.getName()));
		List<Candidate> team = List.of();
		for (Player core : free)
		{
			final List<Candidate> pool = new ArrayList<>();
			free.stream().filter(player -> (player != core) && !hostile(core, player)).forEach(player -> pool.add(candidate(player)));
			final List<Candidate> one = PhantomConstaModel.compose(candidate(core), pool, (a, b) -> MIN_BOND, MIN_BOND, FOUND_GAP_LEVELS, PhantomCompat.partyMax(), liveSeats(), PhantomConsta::person);
			team = one.size() > team.size() ? one : team;
		}
		if (team.isEmpty())
		{
			LOGGER.info(tag + "FAIL: no three free hunters of close level, " + free.size() + " free.");
			return;
		}
		final Consta consta;
		synchronized (self)
		{
			consta = self.create(team, now);
			consta.days = 127;
			consta.start = Math.max(0, PhantomDayCycle.minuteOfDay(now) - 1);
			consta.length = 60;
			self.store(consta);
		}
		LOGGER.info(tag + "started with " + team.size() + " hunters, waits 4 min.");
		ThreadPool.schedule(() ->
		{
			synchronized (self)
			{
				final Night night = self._nights.get(consta.id);
				final Player leader = night == null ? null : World.getPlayer(night.leader);
				final Collection<String> party = leader == null ? List.of() : party(leader);
				LOGGER.info(tag + (party.size() >= PhantomConstaModel.MIN_HELD ? "PASS" : "FAIL") + " gathered: " + party + ".");
			}
		}, 240000);
		ThreadPool.schedule(() ->
		{
			synchronized (self)
			{
				final int before = consta.seats.size();
				final Night night = self._nights.get(consta.id);
				final Player leader = night == null ? null : World.getPlayer(night.leader);
				self.finish(consta, true);
				if (leader != null)
				{
					PhantomHunterParty.getInstance().leaderLeaves(leader, System.currentTimeMillis());
				}
				self.store(consta);
				final Consta read = new PhantomConsta()._constas.get(consta.id);
				LOGGER.info(tag + (consta.evenings == 1 ? "PASS" : "FAIL") + " evening held: " + consta.evenings + ".");
				LOGGER.info(tag + (consta.seats.size() >= before ? "PASS" : "FAIL") + " seats kept: " + before + " -> " + consta.seats.size() + ".");
				LOGGER.info(tag + ((read != null) && PhantomConstaModel.encode(read).equals(PhantomConstaModel.encode(consta)) ? "PASS" : "FAIL") + " read back.");
				self.dissolve(consta);
				LOGGER.info(tag + "done.");
			}
		}, 960000);
	}

	public static PhantomConsta getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomConsta INSTANCE = new PhantomConsta();
	}
}
