// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Style;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Дуэль кланов у ворот (раздел 4.239): правила без мира, обвязка — {@link PhantomClanDuels}. Стороны складываются парами «один против одного», поэтому равны всегда: по числу, по лекарям и по
 * уровням. Кто-то не пришёл — вместе с ним садится и его пара.
 */
final class PhantomClanDuelModel
{
	/** С каждой стороны. */
	static final int MIN = 3;
	static final int MAX = 9;
	/** Больше двух лекарей на сторону — бой без конца. */
	private static final int HEALERS = 2;
	private static final int SUPPORTS = 2;
	/** Разница уровней в паре. */
	static final int PAIR_LEVELS = 4;
	/** Разница средних уровней сторон. */
	static final double TEAM_LEVELS = 1.5;

	/** Та же пара кланов — не чаще; проигравший может потребовать реванш раньше. */
	static final long PAIR_GAP = 24 * 3600000L;
	static final long REMATCH_FROM = 3600000L;
	static final long REMATCH_UNTIL = 3 * 86400000L;

	/** Место бойца в составе. */
	enum Seat
	{
		HEAL,
		SUPPORT,
		TANK,
		MELEE,
		RANGED;

		static Seat of(Kind kind)
		{
			return switch (kind)
			{
				case HEALER, ELDER -> HEAL;
				case BUFFER, SHAMAN, BARD -> SUPPORT;
				case TANK -> TANK;
				case MAGE, ARCHER, SUMMONER -> RANGED;
				default -> MELEE;
			};
		}

		boolean fights()
		{
			return (this != HEAL) && (this != SUPPORT);
		}
	}

	/** @param first живой, который сам встал за клан: место ему — раньше прочих */
	record Fighter(int id, Kind kind, int level, boolean first)
	{
		Seat seat()
		{
			return Seat.of(kind);
		}
	}

	record Pair(Fighter a, Fighter b)
	{
	}

	/** Из-за чего ссора. */
	enum Cause
	{
		/** Проигранная вылазка. */
		SORTIE,
		WAR,
		GRUDGE,
		/** Позвал живой. */
		CALLED,
		REMATCH
	}

	/**
	 * Счёт двух кланов. Записывается одной строкой.
	 * @param winner кто взял последнюю дуэль; 0 — ничья
	 * @param rematch у кого право на реванш; 0 — ни у кого
	 */
	record Score(int winner, int lowWins, int highWins, long at, int rematch)
	{
		static final Score NONE = new Score(0, 0, 0, 0, 0);

		/** @param again проигравший дрался по праву реванша: второй раз подряд его не дают, и он ждёт своего срока, как все */
		Score won(int clan, boolean low, int loser, boolean again, long now)
		{
			return new Score(clan, lowWins + (low ? 1 : 0), highWins + (low ? 0 : 1), now, again ? 0 : loser);
		}

		Score drawn(long now)
		{
			return new Score(0, lowWins, highWins, now, 0);
		}
	}

	/**
	 * Что с вызовом сейчас.
	 * @param pairs сколько пар в составе
	 * @param ready сколько пар на месте и готовы
	 * @param started бой по правилам Mobius идёт
	 * @param left сколько до назначенного начала, мс
	 */
	record Look(int pairs, int ready, boolean called, boolean started, long left)
	{
	}

	enum Act
	{
		WAIT,
		/** Все готовы. */
		START,
		/** Ждать дальше некого: выставить тех, чьи пары готовы. */
		TRIM,
		/** Не собрались. */
		OFF
	}

	private static final Pattern CALL = Pattern.compile("(?:вызыва\\p{L}*|вызов\\p{L}*|дуэл\\p{L}*|стенк\\p{L}*|забь?[её]\\p{L}* стрелк\\p{L}*|challenge|clan duel)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern NOT_CALL = Pattern.compile("(?:\\?|как |когда|почему|зачем|не надо|отмен|\\bhow\\b|\\bwhy\\b|\\bwhen\\b|cancel)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern JOIN = Pattern.compile("(?:^\\s*\\+\\s*$|я в деле|я с вами|я ид[уё]|я приду|я буду драться|встану за|возьмите меня|запиши\\p{L}* меня|(?:^|\\s)i'?m in(?:$|\\s|[!.])|count me in|i'?ll fight)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern LEAVE = Pattern.compile("(?:я передумал\\p{L}*|я не (?:приду|пойду|буду драться|смогу)|без меня|(?:^|\\s)i'?m out|count me out|can'?t make it)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private PhantomClanDuelModel()
	{
	}

	// ---------- Состав ----------

	/**
	 * Равные стороны: каждому находят противника по роли и уровню. Сперва живые, вставшие за клан, потом лекари, танки и остальные; не нашлось по роли — боец против бойца.
	 * @return пары; пусто — равных не набрать
	 */
	static List<Pair> match(Collection<Fighter> first, Collection<Fighter> second)
	{
		final List<Fighter> a = sorted(first);
		final List<Fighter> b = sorted(second);
		final List<Pair> pairs = new ArrayList<>();
		// Живой ждёт места раньше всех: пара ему — любая подходящая.
		for (Fighter one : List.copyOf(a))
		{
			if (one.first())
			{
				pair(one, a, b, pairs, true);
			}
		}
		for (Fighter other : List.copyOf(b))
		{
			if (other.first() && b.contains(other))
			{
				final Fighter one = nearest(other, a, true);
				if (one != null)
				{
					add(new Pair(one, other), a, b, pairs);
				}
			}
		}
		for (Seat seat : new Seat[] { Seat.HEAL, Seat.TANK, Seat.MELEE, Seat.RANGED, Seat.SUPPORT })
		{
			for (Fighter one : List.copyOf(a))
			{
				if (one.seat() == seat)
				{
					// Танку и бойцам место есть и против другого бойца, но сперва — против своего.
					pair(one, a, b, pairs, false);
				}
			}
		}
		for (Fighter one : List.copyOf(a))
		{
			if (one.seat().fights())
			{
				pair(one, a, b, pairs, true);
			}
		}
		while (Math.abs(lead(pairs)) > TEAM_LEVELS)
		{
			// Перевес по уровням: уходит пара, где он больше всего.
			final double lead = lead(pairs);
			final Pair worst = pairs.stream().max(Comparator.comparingDouble(pair -> (pair.a().level() - pair.b().level()) * Math.signum(lead))).orElseThrow();
			pairs.remove(worst);
		}
		return playable(pairs) ? pairs : List.of();
	}

	private static List<Fighter> sorted(Collection<Fighter> side)
	{
		final List<Fighter> sorted = new ArrayList<>(side);
		sorted.sort(Comparator.comparingInt((Fighter fighter) -> -fighter.level()).thenComparingInt(Fighter::id));
		return sorted;
	}

	private static void pair(Fighter one, List<Fighter> a, List<Fighter> b, List<Pair> pairs, boolean any)
	{
		final Fighter other = nearest(one, b, any);
		if (other != null)
		{
			add(new Pair(one, other), a, b, pairs);
		}
	}

	private static void add(Pair pair, List<Fighter> a, List<Fighter> b, List<Pair> pairs)
	{
		final Seat seat = pair.a().seat();
		final long same = pairs.stream().filter(old -> old.a().seat() == seat).count();
		if ((pairs.size() >= MAX) || ((seat == Seat.HEAL) && (same >= HEALERS)) || ((seat == Seat.SUPPORT) && (same >= SUPPORTS)))
		{
			return;
		}
		pairs.add(pair);
		a.remove(pair.a());
		b.remove(pair.b());
	}

	private static Fighter nearest(Fighter one, List<Fighter> side, boolean any)
	{
		return side.stream().filter(other -> equal(one, other, any)).min(Comparator.comparingInt((Fighter other) -> other.seat() == one.seat() ? 0 : 1).thenComparingInt(other -> Math.abs(other.level() - one.level())).thenComparingInt(Fighter::id)).orElse(null);
	}

	/**
	 * Ровня ли они: близкий уровень и то же место; лекарь — только против лекаря.
	 * @param any бойцу годится любой боец
	 */
	static boolean equal(Fighter one, Fighter other, boolean any)
	{
		return (Math.abs(one.level() - other.level()) <= PAIR_LEVELS) && ((one.seat() == other.seat()) || (any && one.seat().fights() && other.seat().fights()));
	}

	/** На сколько уровней первая сторона в среднем старше. */
	static double lead(Collection<Pair> pairs)
	{
		return pairs.stream().mapToInt(pair -> pair.a().level() - pair.b().level()).average().orElse(0);
	}

	/** Есть с кем драться: сторон не меньше троих, и бойцов не меньше двоих. */
	static boolean playable(Collection<Pair> pairs)
	{
		return (pairs.size() >= MIN) && (pairs.stream().filter(pair -> pair.a().seat().fights()).count() >= 2);
	}

	/**
	 * Живой просится за клан: на чьё место. Соперник остаётся тот же, поэтому стороны по-прежнему равны.
	 * @param first его клан — первая сторона
	 * @return номер пары или -1: ровни ему нет
	 */
	static int seat(List<Pair> pairs, Fighter living, boolean first)
	{
		int best = -1;
		int rank = Integer.MAX_VALUE;
		for (int i = 0; i < pairs.size(); i++)
		{
			final Fighter own = first ? pairs.get(i).a() : pairs.get(i).b();
			final Fighter foe = first ? pairs.get(i).b() : pairs.get(i).a();
			final int one = ((own.seat() == living.seat()) ? 0 : 100) + Math.abs(foe.level() - living.level());
			if (!own.first() && equal(living, foe, true) && (one < rank))
			{
				final List<Pair> after = new ArrayList<>(pairs);
				after.set(i, first ? new Pair(living, foe) : new Pair(foe, living));
				if (Math.abs(lead(after)) <= TEAM_LEVELS)
				{
					best = i;
					rank = one;
				}
			}
		}
		return best;
	}

	/** Остаются пары, где готовы оба. */
	static List<Pair> trim(List<Pair> pairs, IntPredicate ready)
	{
		return pairs.stream().filter(pair -> ready.test(pair.a().id()) && ready.test(pair.b().id())).toList();
	}

	/**
	 * Ждать больше некого: остаются пары, где готовы оба. Живой, который пришёл, а соперника не дождался, дерётся на месте пешки, если он ровня её сопернику. Одна пешка на стороне остаётся всегда: она ведёт.
	 */
	static List<Pair> keep(List<Pair> pairs, IntPredicate ready)
	{
		final List<Pair> kept = new ArrayList<>(trim(pairs, ready));
		for (Pair pair : pairs)
		{
			if (ready.test(pair.a().id()) == ready.test(pair.b().id()))
			{
				continue;
			}
			final boolean first = ready.test(pair.a().id());
			final Fighter own = first ? pair.a() : pair.b();
			final int seat = own.first() && (kept.stream().filter(one -> !(first ? one.a() : one.b()).first()).count() > 1) ? seat(kept, own, first) : -1;
			if (seat >= 0)
			{
				kept.set(seat, first ? new Pair(own, kept.get(seat).b()) : new Pair(kept.get(seat).a(), own));
			}
		}
		return kept;
	}

	// ---------- Вызов ----------

	/** Сколько обид до вызова: на дуэль зовут раньше, чем объявляют войну. */
	static double patience(double war)
	{
		return Math.max(3, war * 0.4);
	}

	/** Шанс, что вызов примут, %. От реванша не отказываются: это его право. */
	static int accepts(Style style, Cause cause)
	{
		if (cause == Cause.REMATCH)
		{
			return 100;
		}
		return style == null ? 60 : switch (style)
		{
			case WAR -> 95;
			case RAID -> 65;
			case FRIENDS -> 55;
			case TRADE -> 30;
		};
	}

	/** С какого времени этот клан может снова вызвать тот. */
	static long next(Score score, int challenger)
	{
		return score.at() == 0 ? 0 : score.at() + (score.rematch() == challenger ? REMATCH_FROM : PAIR_GAP);
	}

	/** Это реванш: право есть, и срок не вышел. */
	static boolean rematch(Score score, int challenger, long now)
	{
		return (score.at() != 0) && (score.rematch() == challenger) && (now >= (score.at() + REMATCH_FROM)) && (now <= (score.at() + REMATCH_UNTIL));
	}

	/**
	 * @param patience сколько ждать опоздавших после назначенного времени, мс
	 */
	static Act act(Look look, long patience)
	{
		if (look.called())
		{
			return Act.WAIT;
		}
		if (look.pairs() < MIN)
		{
			return Act.OFF;
		}
		if (look.left() > 0)
		{
			return Act.WAIT;
		}
		if (look.ready() == look.pairs())
		{
			return Act.START;
		}
		return look.left() > -patience ? Act.WAIT : look.ready() >= MIN ? Act.TRIM : Act.OFF;
	}

	/**
	 * Глава сдаётся: он последний, а против него трое и больше. Военный клан не сдаётся никогда, и за живого, который ещё стоит, не сдаются.
	 */
	static boolean surrenders(Style style, int alive, int foes, boolean living)
	{
		return (style != Style.WAR) && !living && (alive == 1) && (foes >= 3);
	}

	// ---------- Бой ----------

	/**
	 * Противник глазами бойца.
	 * @param hp здоровье, %
	 * @param marked его уже бьёт ведущий стороны
	 */
	record Foe(int id, Seat seat, double distance, double hp, boolean marked)
	{
	}

	/** Кого бить: одного всей стороной; лекаря раньше прочих, но не через всё поле; почти добитого не бросают. */
	static int target(Collection<Foe> foes)
	{
		return foes.stream().min(Comparator.comparingDouble(PhantomClanDuelModel::cost).thenComparingInt(Foe::id)).map(Foe::id).orElse(0);
	}

	private static double cost(Foe foe)
	{
		return foe.distance() + (foe.hp() * 3) - (foe.marked() ? 500 : 0) - (foe.seat() == Seat.HEAL ? 350 : foe.seat() == Seat.RANGED ? 150 : 0) + (foe.seat() == Seat.TANK ? 200 : 0);
	}

	// ---------- Слова ----------

	/** Живой зовёт свой клан на вызов; чей клан вызывают, ищет обвязка. */
	static boolean isCall(String text)
	{
		return (text != null) && (text.length() <= 120) && CALL.matcher(text).find() && !NOT_CALL.matcher(text).find();
	}

	static boolean isJoin(String text)
	{
		return (text != null) && (text.length() <= 80) && !isLeave(text) && JOIN.matcher(text).find();
	}

	static boolean isLeave(String text)
	{
		return (text != null) && LEAVE.matcher(text).find();
	}

	/** @return какой из кланов назван в тексте, самое длинное имя; {@code null} — никакой */
	static String named(String text, Collection<String> clans)
	{
		String best = null;
		final Set<String> words = new HashSet<>(List.of(text.toLowerCase().split("[^\\p{L}\\p{N}]+")));
		for (String clan : clans)
		{
			if (words.contains(clan.toLowerCase()) && ((best == null) || (clan.length() > best.length())))
			{
				best = clan;
			}
		}
		return best;
	}

	// ---------- Запись ----------

	static String encode(Score score)
	{
		return score.winner() + ";" + score.lowWins() + ";" + score.highWins() + ";" + score.at() + ";" + score.rematch();
	}

	static Score decode(String text)
	{
		final String[] parts = (text == null ? "" : text).split(";");
		if (parts.length == 5)
		{
			try
			{
				return new Score(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Long.parseLong(parts[3]), Integer.parseInt(parts[4]));
			}
			catch (NumberFormatException e)
			{
				// Кривая запись — счёт с начала.
			}
		}
		return Score.NONE;
	}
}
