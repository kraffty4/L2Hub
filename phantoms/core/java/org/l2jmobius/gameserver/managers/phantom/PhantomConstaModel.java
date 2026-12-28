// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * L2Hub: правила консты — постоянной пати ({@link PhantomConsta}). Сервера здесь нет: день, минута и имена приходят снаружи, поэтому неделя вечеров проверяется тестом.
 * <ul>
 * <li>Место принадлежит персонажу, а не личности; {@link #free} — единственная проверка, что двое персонажей одной личности в одну консту не попали.</li>
 * <li>Замена места не занимает: она записана отдельно ({@link Guest}) и помнит, кого прикрывает. Своим гость становится, только если место его роли пустует.</li>
 * <li>Пропуск засчитывается, только когда конста в тот вечер собралась: выключенный сервер и сорвавшийся сбор ни у кого место не отнимают.</li>
 * </ul>
 */
final class PhantomConstaModel
{
	/** Столько секунд в пати за вечер — был. */
	static final int ATTEND = 600;
	/** Вечер состоялся, если собрались хотя бы стольким составом. */
	static final int MIN_HELD = 3;
	/** И хотя бы столько в нём своих: одни замены вечера не делают. */
	static final int MIN_OWN = 2;
	/** Меньше стольких пешек — это уже не конста. */
	static final int MIN_PAWNS = 3;
	/** Не собралась столько вечеров подряд — распалась. */
	static final int MAX_FAILED = 6;
	/** Столько секунд сервер должен проработать за вечер (десять минут ждут своих и {@link #ATTEND}), иначе вечер никому не засчитывается. */
	static final int WORKED = 1200;
	/** Гость сходил столько вечеров — берут насовсем, если место его роли пустует. */
	static final int GUEST_EVENINGS = 2;
	/** Место «на пробу»: пропустил больше — не взяли. */
	static final int TRIAL_HOLD = 1;
	/** Гость не показывался столько дней — забыт. */
	static final int GUEST_DAYS = 21;
	static final int MAX_GUESTS = 12;
	/** Позже чем за столько минут до конца не собираются. */
	static final int LATE = 20;
	/** Вечеров до цели, когда расти уже некуда. */
	static final int GOAL_EVENINGS = 10;
	static final int DAY = 1440;
	private static final int WEEK_EVENINGS = 3;
	private static final int FIRST_START = 1080;
	private static final int START_STEP = 30;
	private static final int STARTS = 8;

	/** Сколько дней помнится совместная игра. */
	static final int BOND_DAYS = 21;
	private static final int BOND_MAX = 20;
	private static final int BOND_LIMIT = 12;

	/** Сколько мест у бафферов-пешек: без бесплатных бафов в мире одного на пати мало ({@link #supports}). */
	private static volatile int _buffers = 1;
	/** Что бафает этот персонаж: два одинаковых места не занимают; пусто — не баффер. */
	private static volatile UnaryOperator<String> _seat = name -> "";

	enum Role
	{
		TANK,
		HEALER,
		BUFFER,
		DAMAGE
	}

	enum Goal
	{
		/** Всем своим дорасти до уровня. */
		LEVEL,
		/** Собраться столько вечеров всего (уровни кончились). */
		EVENINGS
	}

	/** Постоянное место. */
	static final class Seat
	{
		/** У пешки имя вечное, живой может переименоваться. */
		String name;
		final boolean live;
		/** objectId живого: место его, а не того, кто возьмёт освободившееся имя. У пешек 0: после сброса персонаж другой, имя то же. */
		int charId;
		Role role;
		int level;
		/** День, когда взяли. */
		final long since;
		/** День, когда был последний раз. */
		long last;
		/** Пропущено подряд состоявшихся вечеров. */
		int missed;
		int evenings;
		boolean trial;
		/** Секунд в пати за открытый вечер. */
		int tonight;

		Seat(String name, boolean live, Role role, int level, long since, boolean trial)
		{
			this.name = name;
			this.live = live;
			this.role = role;
			this.level = level;
			this.since = since;
			this.last = since;
			this.trial = trial;
		}
	}

	/** Приходящий на замену. */
	static final class Guest
	{
		final String name;
		Role role;
		int level;
		long last;
		int evenings;
		int tonight;
		/** Кого прикрывает сегодня; пусто — свободное место. */
		String cover = "";
		/** Сегодня в составе. */
		boolean here;

		Guest(String name, Role role, int level, long last)
		{
			this.name = name;
			this.role = role;
			this.level = level;
			this.last = last;
		}
	}

	static final class Consta
	{
		final int id;
		String leader = "";
		/** Дни недели, бит 0 — понедельник. */
		int days;
		/** Сбор, минута суток, и сколько минут играют. */
		int start;
		int length;
		Goal goal = Goal.LEVEL;
		int target;
		int evenings;
		int failed;
		long founded;
		/** Открытый вечер (номер дня); 0 — вечер не идёт. */
		long open;
		/** Последний закрытый вечер. */
		long closed;
		/** Сколько секунд открытого вечера сервер работал. */
		int worked;
		final List<Seat> seats = new ArrayList<>();
		final Map<String, Guest> guests = new LinkedHashMap<>();

		Consta(int id)
		{
			this.id = id;
		}

		Seat seat(String name)
		{
			for (Seat seat : seats)
			{
				if (seat.name.equalsIgnoreCase(name))
				{
					return seat;
				}
			}
			return null;
		}

		/** Место персонажа: живого — по objectId, имя решает только в старой записи без него. */
		Seat seat(String name, int charId)
		{
			for (Seat seat : seats)
			{
				if (seat.live && (seat.charId != 0) ? seat.charId == charId : seat.name.equalsIgnoreCase(name))
				{
					return seat;
				}
			}
			return null;
		}

		Guest guest(String name)
		{
			return guests.get(name.toLowerCase());
		}

		long count(boolean live)
		{
			return seats.stream().filter(seat -> seat.live == live).count();
		}
	}

	/** Чем кончился вечер. */
	static final class Outcome
	{
		/** Собрались. */
		boolean held;
		/** Кто потерял место: долго не приходил. */
		final List<Seat> lost = new ArrayList<>();
		/** Кто из гостей остался насовсем и кого после пробы взяли. */
		final List<Seat> joined = new ArrayList<>();
		/** Новый лидер или пустая строка. */
		String leader = "";
		boolean dissolved;
	}

	record Candidate(String name, Role role, int level)
	{
	}

	/** Сила связи двух персонажей; меньше нуля — вместе не пойдут. */
	interface Bond
	{
		int of(String first, String second);
	}

	/** Бывает ли персонаж в игре в этот день и минуту. */
	interface Habit
	{
		boolean online(String name, long day, int minute);
	}

	private PhantomConstaModel()
	{
	}

	// ---------- Состав ----------

	/**
	 * Единственная точка «можно ли этому персонажу в этот состав»: его там ещё нет, и там нет другого персонажа той же личности — ни на постоянном месте, ни на замене сегодня.
	 * @param person персонаж → личность
	 */
	static boolean free(Consta consta, String name, UnaryOperator<String> person)
	{
		final String who = person.apply(name);
		for (Seat seat : consta.seats)
		{
			if (person.apply(seat.name).equals(who))
			{
				return false;
			}
		}
		for (Guest guest : consta.guests.values())
		{
			if (guest.here && !guest.name.equalsIgnoreCase(name) && person.apply(guest.name).equals(who))
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * Сколько бафферов нужно пати и чем они отличаются.
	 * @param buffers мест у бафферов-пешек
	 * @param seat имя → певец, танцор, шаман, профет; пусто — не баффер
	 */
	static void supports(int buffers, UnaryOperator<String> seat)
	{
		_buffers = buffers;
		_seat = seat;
	}

	/**
	 * @param instead кого он прикрывает: этот не в счёт
	 * @return в составе уже есть такой же баффер: второй певец пати ничего не даст
	 */
	static boolean twin(Consta consta, String name, String instead)
	{
		final String seat = _seat.apply(name);
		return !seat.isEmpty() && (consta.seats.stream().anyMatch(one -> !one.name.equalsIgnoreCase(instead) && !one.name.equalsIgnoreCase(name) && seat.equals(_seat.apply(one.name))) || consta.guests.values().stream().anyMatch(guest -> guest.here && !guest.name.equalsIgnoreCase(name) && seat.equals(_seat.apply(guest.name))));
	}

	/**
	 * Есть ли постоянное место: у живых — свои, у пешек по одному танку и лекарю, бафферов — по {@link #supports}, остальное — урон. Живой в этих ролях место пешки тоже закрывает.
	 */
	static boolean room(Consta consta, Role role, boolean live, int partyMax, int liveSeats)
	{
		if (live)
		{
			return freeLive(consta, partyMax, liveSeats) > 0;
		}
		if (consta.seats.size() >= partyMax)
		{
			return false;
		}
		final int pawns = partyMax - liveSeats;
		if (consta.count(false) >= pawns)
		{
			return false;
		}
		final long same = consta.seats.stream().filter(seat -> (seat.role == role) && (!seat.live || (role != Role.DAMAGE))).count();
		return same < (role == Role.DAMAGE ? Math.max(1, pawns - 3) : role == Role.BUFFER ? _buffers : 1);
	}

	/** @return сколько ещё живых возьмут: и по их местам, и по пределу пати */
	static int freeLive(Consta consta, int partyMax, int liveSeats)
	{
		return (int) Math.max(0, Math.min(liveSeats - consta.count(true), partyMax - consta.seats.size()));
	}

	/**
	 * Взять насовсем. Всё, что даёт постоянное место, идёт через этот метод.
	 * @param trial на пробу: место станет постоянным после первого вечера
	 * @return место или {@code null}
	 */
	static Seat admit(Consta consta, Candidate who, boolean live, boolean trial, long day, int partyMax, int liveSeats, UnaryOperator<String> person)
	{
		if (!valid(who.name()) || !free(consta, who.name(), person) || !room(consta, who.role(), live, partyMax, liveSeats) || (!live && twin(consta, who.name(), "")))
		{
			return null;
		}
		final Seat seat = new Seat(who.name(), live, who.role(), who.level(), day, trial);
		final Guest guest = consta.guests.remove(who.name().toLowerCase());
		if (guest != null)
		{
			seat.evenings = guest.evenings;
			seat.tonight = guest.tonight;
		}
		consta.seats.add(seat);
		return seat;
	}

	/**
	 * Роли, которых сегодня не хватает: отсутствующие свои, затем пустые места пешек.
	 * @param present имена тех, кто в пати
	 * @return роль → кого прикрыть (пусто — свободное место); порядок — танк, лекарь, баффер, урон
	 */
	static List<Map.Entry<Role, String>> gaps(Consta consta, Collection<String> present, int partyMax, int liveSeats)
	{
		final List<Map.Entry<Role, String>> gaps = new ArrayList<>();
		for (Seat seat : consta.seats)
		{
			if (!contains(present, seat.name) && consta.guests.values().stream().noneMatch(guest -> guest.here && guest.cover.equalsIgnoreCase(seat.name)))
			{
				gaps.add(Map.entry(seat.role, seat.name));
			}
		}
		for (Role role : Role.values())
		{
			if (room(consta, role, false, partyMax, liveSeats) && consta.guests.values().stream().noneMatch(guest -> guest.here && guest.cover.isEmpty() && (guest.role == role)))
			{
				gaps.add(Map.entry(role, ""));
			}
		}
		gaps.sort(Comparator.comparing(Map.Entry::getKey));
		return gaps;
	}

	/**
	 * Позвать на замену на сегодня.
	 * @return гость или {@code null}: он свой или в составе его второй персонаж
	 */
	static Guest invite(Consta consta, Candidate who, String cover, UnaryOperator<String> person)
	{
		if (!valid(who.name()) || !free(consta, who.name(), person))
		{
			return null;
		}
		final Guest guest = consta.guests.computeIfAbsent(who.name().toLowerCase(), key -> new Guest(who.name(), who.role(), who.level(), consta.open));
		guest.role = who.role();
		guest.level = who.level();
		guest.cover = cover;
		guest.here = true;
		return guest;
	}

	/**
	 * Вернулся свой, а пати полна: кто из гостей уступит. Сначала тот, кто его и прикрывал.
	 * @return гость или {@code null}
	 */
	static Guest yields(Consta consta, String name)
	{
		final Seat seat = consta.seat(name);
		Guest best = null;
		int rank = Integer.MAX_VALUE;
		for (Guest guest : consta.guests.values())
		{
			if (!guest.here)
			{
				continue;
			}
			final int r = guest.cover.equalsIgnoreCase(name) ? 0 : guest.cover.isEmpty() ? 1 : (seat != null) && (guest.role == seat.role) ? 2 : 3;
			if (r < rank)
			{
				rank = r;
				best = guest;
			}
		}
		return best;
	}

	/**
	 * Собрать состав вокруг {@code core}: каждый следующий часто играет хотя бы с одним из уже взятых и ни с кем не враждует; сначала нужные роли, потом самые близкие.
	 * @return состав, первым — лидер; пусто — не набирается
	 */
	static List<Candidate> compose(Candidate core, List<Candidate> pool, Bond bond, int minBond, int levelGap, int partyMax, int liveSeats, UnaryOperator<String> person)
	{
		final Consta draft = new Consta(0);
		final List<Candidate> taken = new ArrayList<>();
		if (admit(draft, core, false, false, 1, partyMax, liveSeats, person) == null)
		{
			return List.of();
		}
		taken.add(core);
		while (true)
		{
			Candidate best = null;
			int bestScore = 0;
			for (Candidate candidate : pool)
			{
				if ((Math.abs(candidate.level() - core.level()) > levelGap) || !free(draft, candidate.name(), person) || !room(draft, candidate.role(), false, partyMax, liveSeats) || twin(draft, candidate.name(), ""))
				{
					continue;
				}
				int strength = 0;
				boolean enemy = false;
				for (Candidate mate : taken)
				{
					final int one = bond.of(mate.name(), candidate.name());
					enemy |= one < 0;
					strength = Math.max(strength, one);
				}
				final int score = strength + (candidate.role() == Role.DAMAGE ? 0 : 100);
				if (!enemy && (strength >= minBond) && (score > bestScore))
				{
					best = candidate;
					bestScore = score;
				}
			}
			if ((best == null) || (admit(draft, best, false, false, 1, partyMax, liveSeats, person) == null))
			{
				break;
			}
			taken.add(best);
		}
		if (taken.size() < MIN_PAWNS)
		{
			return List.of();
		}
		// Лекарь и баффер пати не ведут: ходят за лидером.
		taken.sort(Comparator.comparingInt(c -> leads(c.role()) ? 0 : 1));
		return taken;
	}

	private static boolean leads(Role role)
	{
		return (role == Role.TANK) || (role == Role.DAMAGE);
	}

	/**
	 * Кто ведёт сегодня: постоянный лидер, нет его — свой с наибольшим стажем.
	 * @param ready кто из пешек может вести
	 * @return имя или пустая строка
	 */
	static String lead(Consta consta, Collection<String> ready)
	{
		if (contains(ready, consta.leader))
		{
			return consta.leader;
		}
		return consta.seats.stream().filter(seat -> !seat.live && contains(ready, seat.name))
			.min(Comparator.comparingInt((Seat seat) -> leads(seat.role) ? 0 : 1).thenComparingInt(seat -> -seat.evenings).thenComparingLong(seat -> seat.since)).map(seat -> seat.name).orElse("");
	}

	/**
	 * Уйти или потерять место. Лидер — следующий по стажу.
	 * @return был ли такой
	 */
	static boolean remove(Consta consta, String name)
	{
		final boolean gone = consta.seats.removeIf(seat -> seat.name.equalsIgnoreCase(name));
		if (gone && consta.leader.equalsIgnoreCase(name))
		{
			consta.leader = lead(consta, consta.seats.stream().map(seat -> seat.name).toList());
		}
		return gone;
	}

	static boolean broken(Consta consta)
	{
		return (consta.count(false) < MIN_PAWNS) || (consta.failed >= MAX_FAILED);
	}

	// ---------- Вечера ----------

	/**
	 * @return день вечера, который сейчас идёт, или -1. Вечер, перешедший через полночь, — вчерашний.
	 */
	static long evening(Consta consta, long day, int minute)
	{
		if (on(consta, day) && (minute >= consta.start) && (minute < (consta.start + consta.length)))
		{
			return day;
		}
		return on(consta, day - 1) && ((minute + DAY) < (consta.start + consta.length)) ? day - 1 : -1;
	}

	/** @return сколько минут прошло от сбора вечера {@code evening} */
	static int elapsed(Consta consta, long evening, long day, int minute)
	{
		return (int) (((day - evening) * DAY) + minute) - consta.start;
	}

	/** @return день ближайшего вечера, который ещё не кончился */
	static long next(Consta consta, long day, int minute)
	{
		final long now = evening(consta, day, minute);
		if (now >= 0)
		{
			return now;
		}
		for (int i = 0; i <= 7; i++)
		{
			if (on(consta, day + i) && ((i > 0) || (minute < consta.start)))
			{
				return day + i;
			}
		}
		return -1;
	}

	static boolean on(Consta consta, long day)
	{
		// Первый день эпохи — четверг.
		return (consta.days & (1 << Math.floorMod(day + 3, 7))) != 0;
	}

	/**
	 * Начать вечер. Поздно, уже был или уже идёт — ничего.
	 * @return начался
	 */
	static boolean open(Consta consta, long day, int minute)
	{
		final long evening = evening(consta, day, minute);
		if ((evening < 0) || (consta.open != 0) || (evening <= consta.closed) || (elapsed(consta, evening, day, minute) > (consta.length - LATE)))
		{
			return false;
		}
		consta.open = evening;
		clear(consta);
		return true;
	}

	/** Время в пати: своим и гостям. */
	static void attend(Consta consta, Collection<String> present, int seconds)
	{
		if (consta.open == 0)
		{
			return;
		}
		for (Seat seat : consta.seats)
		{
			if (contains(present, seat.name))
			{
				seat.tonight += seconds;
			}
		}
		for (Guest guest : consta.guests.values())
		{
			if (contains(present, guest.name))
			{
				guest.tonight += seconds;
			}
		}
	}

	/**
	 * Вечер кончился: стаж, пропуски, потерянные места, гости насовсем.
	 * @param hold столько состоявшихся вечеров подряд можно пропустить
	 * @param vacant у персонажа нет места в другой консте
	 * @param onTime закрывают сразу после конца вечера; иначе сервер в это время стоял
	 */
	static Outcome close(Consta consta, int hold, int partyMax, int liveSeats, UnaryOperator<String> person, Predicate<String> vacant, boolean onTime)
	{
		final Outcome outcome = new Outcome();
		// Вечер прервали: кто был — был, а пропуск и срыв не считаются.
		final boolean whole = onTime && (consta.worked >= WORKED);
		final long day = consta.open;
		final long own = consta.seats.stream().filter(seat -> seat.tonight >= ATTEND).count();
		outcome.held = (own >= MIN_OWN) && ((own + consta.guests.values().stream().filter(guest -> guest.tonight >= ATTEND).count()) >= MIN_HELD);
		if (outcome.held)
		{
			consta.failed = 0;
			consta.evenings++;
			for (Seat seat : consta.seats)
			{
				if (seat.tonight >= ATTEND)
				{
					seat.missed = 0;
					seat.last = day;
					seat.evenings++;
					if (seat.trial)
					{
						seat.trial = false;
						outcome.joined.add(seat);
					}
				}
				// Взяли сегодня же, к концу вечера: это ещё не пропуск.
				else if (whole && (seat.since < day) && (++seat.missed > (seat.trial ? Math.min(TRIAL_HOLD, hold) : hold)))
				{
					outcome.lost.add(seat);
				}
			}
			final String was = consta.leader;
			for (Seat seat : outcome.lost)
			{
				remove(consta, seat.name);
			}
			outcome.leader = was.equals(consta.leader) ? "" : consta.leader;
			for (Guest guest : new ArrayList<>(consta.guests.values()))
			{
				if (guest.tonight < ATTEND)
				{
					continue;
				}
				guest.evenings++;
				guest.last = day;
				if ((guest.evenings >= GUEST_EVENINGS) && vacant.test(guest.name))
				{
					final Seat seat = admit(consta, new Candidate(guest.name, guest.role, guest.level), false, false, day, partyMax, liveSeats, person);
					if (seat != null)
					{
						outcome.joined.add(seat);
					}
				}
			}
		}
		else if (whole)
		{
			consta.failed++;
		}
		consta.guests.values().removeIf(guest -> (day - guest.last) > GUEST_DAYS);
		while (consta.guests.size() > MAX_GUESTS)
		{
			consta.guests.remove(consta.guests.values().stream().min(Comparator.comparingLong(guest -> guest.last)).get().name.toLowerCase());
		}
		consta.closed = day;
		consta.open = 0;
		clear(consta);
		outcome.dissolved = broken(consta);
		return outcome;
	}

	private static void clear(Consta consta)
	{
		consta.worked = 0;
		consta.seats.forEach(seat -> seat.tonight = 0);
		for (Guest guest : consta.guests.values())
		{
			guest.tonight = 0;
			guest.cover = "";
			guest.here = false;
		}
	}

	/**
	 * Своё расписание: три вечера в неделю в тот час, когда основатели чаще всего в игре. Всем всё равно — решает {@code seed}, чтобы консты не собирались разом.
	 */
	static void schedule(Consta consta, Collection<String> names, Habit habit, long today, int seed, int length)
	{
		int best = -1;
		for (int i = 0; i < STARTS; i++)
		{
			final int start = FIRST_START + (Math.floorMod(i + seed, STARTS) * START_STEP);
			final List<int[]> week = new ArrayList<>();
			for (int j = 0; j < 7; j++)
			{
				final int weekDay = Math.floorMod((j * 2) + seed, 7);
				int score = 0;
				for (long day = today + 1; day <= (today + 14); day++)
				{
					if (Math.floorMod(day + 3, 7) != weekDay)
					{
						continue;
					}
					for (String name : names)
					{
						score += (habit.online(name, day, start + 15) ? 1 : 0) + (habit.online(name, day, start + (length / 2)) ? 1 : 0);
					}
				}
				week.add(new int[]
				{
					weekDay,
					score
				});
			}
			week.sort(Comparator.comparingInt(row -> -row[1]));
			int total = 0;
			int days = 0;
			for (int[] row : week.subList(0, WEEK_EVENINGS))
			{
				total += row[1];
				days |= 1 << row[0];
			}
			if (total > best)
			{
				best = total;
				consta.start = start;
				consta.days = days;
			}
		}
		consta.length = length;
	}

	// ---------- Общая цель ----------

	/** Новая цель: ближайший «круглый» уровень для самого младшего, а кому расти некуда — десять вечеров. */
	static void aim(Consta consta, int maxLevel)
	{
		final int low = consta.seats.stream().filter(seat -> !seat.trial).mapToInt(seat -> seat.level).min().orElse(1);
		if (low >= maxLevel)
		{
			consta.goal = Goal.EVENINGS;
			consta.target = consta.evenings + GOAL_EVENINGS;
			return;
		}
		consta.goal = Goal.LEVEL;
		consta.target = Math.min(maxLevel, ((low / 5) + 1) * 5);
	}

	/** @return сколько уже есть к цели: своих нужного уровня или вечеров */
	static int progress(Consta consta)
	{
		return consta.goal == Goal.EVENINGS ? consta.evenings : (int) consta.seats.stream().filter(seat -> !seat.trial && (seat.level >= consta.target)).count();
	}

	static boolean reached(Consta consta)
	{
		return consta.goal == Goal.EVENINGS ? consta.evenings >= consta.target : !consta.seats.isEmpty() && consta.seats.stream().allMatch(seat -> seat.trial || (seat.level >= consta.target));
	}

	// ---------- Кто с кем часто играет ----------

	/**
	 * Ещё полчаса вместе. Счёт лежит у самого охотника строкой {@code id:очки:день;…}, старое и слабое выпадает.
	 */
	static String bond(String value, int other, long day)
	{
		final Map<Integer, long[]> map = bonds(value, day);
		final long[] row = map.computeIfAbsent(other, key -> new long[2]);
		row[0] = Math.min(BOND_MAX, row[0] + 1);
		row[1] = day;
		while (map.size() > BOND_LIMIT)
		{
			map.remove(map.entrySet().stream().filter(entry -> entry.getKey() != other).min(Comparator.comparingLong((Map.Entry<Integer, long[]> entry) -> entry.getValue()[0]).thenComparingLong(entry -> entry.getValue()[1])).get().getKey());
		}
		final StringBuilder sb = new StringBuilder();
		map.forEach((id, points) -> sb.append(sb.isEmpty() ? "" : ";").append(id).append(':').append(points[0]).append(':').append(points[1]));
		return sb.toString();
	}

	/** @return id → {очки, день}; кривое и забытое пропущено */
	static Map<Integer, long[]> bonds(String value, long day)
	{
		final Map<Integer, long[]> map = new LinkedHashMap<>();
		for (String part : (value == null ? "" : value).split(";"))
		{
			final String[] p = part.split(":");
			try
			{
				if ((p.length == 3) && (Long.parseLong(p[1]) > 0) && ((day - Long.parseLong(p[2])) <= BOND_DAYS))
				{
					map.put(Integer.parseInt(p[0]), new long[]
					{
						Long.parseLong(p[1]),
						Long.parseLong(p[2])
					});
				}
			}
			catch (NumberFormatException e)
			{
				// Кривая запись: этой пары просто нет.
			}
		}
		return map;
	}

	// ---------- Хранение ----------

	static String encode(Consta c)
	{
		final StringBuilder sb = new StringBuilder("1");
		for (Object field : new Object[]
		{
			c.leader,
			c.days,
			c.start,
			c.length,
			c.goal.name(),
			c.target,
			c.evenings,
			c.failed,
			c.founded,
			c.open,
			c.closed,
			c.worked
		})
		{
			sb.append(':').append(field);
		}
		for (Seat s : c.seats)
		{
			sb.append(";s:").append(s.name).append(':').append(s.live ? 1 : 0).append(':').append(s.role.name()).append(':').append(s.level).append(':').append(s.since).append(':').append(s.last).append(':').append(s.missed).append(':').append(s.evenings).append(':').append(s.trial ? 1 : 0).append(':').append(s.tonight).append(':').append(s.charId);
		}
		for (Guest g : c.guests.values())
		{
			sb.append(";g:").append(g.name).append(':').append(g.role.name()).append(':').append(g.level).append(':').append(g.last).append(':').append(g.evenings).append(':').append(g.tonight).append(':').append(g.here ? 1 : 0).append(':').append(g.cover);
		}
		return sb.toString();
	}

	/** @return конста или {@code null}, если шапка кривая; кривая строка места или гостя пропускается, остальные остаются при своих */
	static Consta decode(int id, String value)
	{
		if (value == null)
		{
			return null;
		}
		final String[] parts = value.split(";");
		final Consta c = new Consta(id);
		try
		{
			final String[] h = parts[0].split(":", -1);
			if ((h.length < 12) || !"1".equals(h[0]) || !valid(h[1]))
			{
				return null;
			}
			c.leader = h[1];
			c.days = Integer.parseInt(h[2]);
			c.start = Integer.parseInt(h[3]);
			c.length = Integer.parseInt(h[4]);
			c.goal = Goal.valueOf(h[5]);
			c.target = Integer.parseInt(h[6]);
			c.evenings = Integer.parseInt(h[7]);
			c.failed = Integer.parseInt(h[8]);
			c.founded = Long.parseLong(h[9]);
			c.open = Long.parseLong(h[10]);
			c.closed = Long.parseLong(h[11]);
			c.worked = h.length > 12 ? Integer.parseInt(h[12]) : 0;
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
		if ((id <= 0) || (c.days <= 0) || (c.days > 127) || (c.start < 0) || (c.start >= DAY) || (c.length <= 0) || (c.length > DAY))
		{
			return null;
		}
		for (int i = 1; i < parts.length; i++)
		{
			final String[] p = parts[i].split(":", -1);
			try
			{
				if ("s".equals(p[0]) && valid(p[1]) && (c.seat(p[1]) == null))
				{
					final Seat s = new Seat(p[1], "1".equals(p[2]), Role.valueOf(p[3]), Integer.parseInt(p[4]), Long.parseLong(p[5]), "1".equals(p[9]));
					s.last = Long.parseLong(p[6]);
					s.missed = Integer.parseInt(p[7]);
					s.evenings = Integer.parseInt(p[8]);
					s.tonight = Integer.parseInt(p[10]);
					s.charId = p.length > 11 ? Integer.parseInt(p[11]) : 0;
					c.seats.add(s);
				}
				else if ("g".equals(p[0]) && valid(p[1]))
				{
					final Guest g = new Guest(p[1], Role.valueOf(p[2]), Integer.parseInt(p[3]), Long.parseLong(p[4]));
					g.evenings = Integer.parseInt(p[5]);
					g.tonight = Integer.parseInt(p[6]);
					g.here = "1".equals(p[7]);
					g.cover = p[8];
					c.guests.put(p[1].toLowerCase(), g);
				}
			}
			catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e)
			{
				// Кривая строка: остальные места целы.
			}
		}
		// Лидера в составе нет — ведёт старший.
		if (c.seat(c.leader) == null)
		{
			c.leader = lead(c, c.seats.stream().map(seat -> seat.name).toList());
		}
		return c;
	}

	/** Значение глобальной переменной Mobius — не длиннее 255 знаков: строка режется на куски, в первом — сколько их. */
	static List<String> split(String value, int size)
	{
		final List<String> rows = new ArrayList<>();
		for (int i = 0; i < value.length(); i += size)
		{
			rows.add(value.substring(i, Math.min(value.length(), i + size)));
		}
		rows.set(0, rows.size() + "|" + rows.get(0));
		return rows;
	}

	/** @return исходная строка или {@code null}, если кусков не хватает */
	static String join(List<String> rows)
	{
		final int bar = rows.isEmpty() || (rows.get(0) == null) ? -1 : rows.get(0).indexOf('|');
		if (bar <= 0)
		{
			return null;
		}
		try
		{
			final int count = Integer.parseInt(rows.get(0).substring(0, bar));
			if ((count < 1) || (count > rows.size()))
			{
				return null;
			}
			final StringBuilder sb = new StringBuilder(rows.get(0).substring(bar + 1));
			for (int i = 1; i < count; i++)
			{
				if (rows.get(i) == null)
				{
					return null;
				}
				sb.append(rows.get(i));
			}
			return sb.toString();
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	private static boolean valid(String name)
	{
		return (name != null) && !name.isBlank() && (name.indexOf(':') < 0) && (name.indexOf(';') < 0);
	}

	static boolean contains(Collection<String> names, String name)
	{
		for (String one : names)
		{
			if (one.equalsIgnoreCase(name))
			{
				return true;
			}
		}
		return false;
	}
}
