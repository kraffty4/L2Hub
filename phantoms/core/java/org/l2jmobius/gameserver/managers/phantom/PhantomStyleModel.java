// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Обучение стилю боя без сервера (docs/PHANTOMS.md, раздел 4.199): привычки того, за кем смотрят, счёт одного боя и проверка приёма у ученика.
 * Приём проверяется боями через один: с ним и без него, в той же пати и на том же месте. Нет заметной пользы — забыт.
 */
final class PhantomStyleModel
{
	/** Чему можно научиться. Значение приёма — строка, чтобы хранить все одинаково. */
	enum Kind
	{
		/** Порядок ударов по новой цели: id умений через запятую. */
		ORDER,
		/** При каком HP товарища, %, лечить сильным хилом. */
		HEAL,
		/** При каком своём HP, %, отбегать от того, кто бьёт вплотную; 0 — не отбегать. */
		RETREAT,
		/** Кого из дерущихся с пати бить первым: {@link Pick}. */
		TARGET
	}

	enum Pick
	{
		NEAR,
		/** У кого меньше HP. */
		WEAK,
		/** Кто бьёт товарища. */
		GUARD,
		/** Кто старше уровнем. */
		STRONG
	}

	private static final int KEEP = 40;
	private static final int MIN_PULLS = 8;
	private static final int MIN_HEALS = 10;
	private static final int MIN_RETREATS = 5;
	private static final int MIN_STOOD = 15;
	private static final int MIN_PICKS = 6;
	static final int MAX_ORDER = 4;

	/** Боёв с приёмом и без — не меньше стольких на решение и не больше стольких на раздумья. */
	static final int MIN_FIGHTS = 6;
	static final int MAX_FIGHTS = 20;
	/** Дальше старые бои забываются: пешка растёт, споты меняются. */
	private static final int WINDOW = 20;
	/** Польза меньше этой доли — не польза. */
	private static final double MIN_GAIN = 0.05;
	/** Каждый такой бой выученный приём выключен: сравнить, полезен ли он ещё. */
	private static final int CONTROL = 4;
	private static final int MAX_DROPPED = 8;
	private static final long DROPPED_FOR = 14 * 86400000L;

	private PhantomStyleModel()
	{
	}

	// ---------- Привычки ----------

	/** Моб, который дерётся с пати, глазами того, кто выбирает цель. */
	record Mob(int id, double distance, double hp, int level, boolean onMate)
	{
	}

	/** Чем цель выделялась среди остальных. {@code seen} — признаки, по которым выбор вообще был. */
	record Choice(Set<Pick> chosen, Set<Pick> seen)
	{
	}

	static Choice choice(int target, List<Mob> mobs)
	{
		final Set<Pick> chosen = EnumSet.noneOf(Pick.class);
		final Set<Pick> seen = EnumSet.noneOf(Pick.class);
		for (Pick pick : Pick.values())
		{
			final Mob best = best(pick, mobs);
			if (best != null)
			{
				seen.add(pick);
				if (best.id == target)
				{
					chosen.add(pick);
				}
			}
		}
		return new Choice(chosen, seen);
	}

	/** Явно первый по этому признаку; похожи — {@code null}. */
	private static Mob best(Pick pick, List<Mob> mobs)
	{
		Mob first = null;
		Mob second = null;
		for (Mob mob : mobs)
		{
			if ((first == null) || (rank(pick, mob) < rank(pick, first)))
			{
				second = first;
				first = mob;
			}
			else if ((second == null) || (rank(pick, mob) < rank(pick, second)))
			{
				second = mob;
			}
		}
		final double gap = switch (pick)
		{
			case NEAR -> 50;
			case WEAK -> 5;
			case GUARD, STRONG -> 1;
		};
		return (second != null) && ((rank(pick, second) - rank(pick, first)) >= gap) ? first : null;
	}

	/** Меньше — раньше. */
	private static double rank(Pick pick, Mob mob)
	{
		return switch (pick)
		{
			case NEAR -> mob.distance;
			case WEAK -> mob.hp;
			case GUARD -> mob.onMate ? 0 : 1;
			case STRONG -> -mob.level;
		};
	}

	/**
	 * Кого бить по выученному; {@code null} — признак никого не выделяет, решать как обычно. Равных разводит расстояние.
	 * @param current нынешняя цель: из-за мелкой разницы её не бросают, иначе пешка металась бы между двумя мобами
	 */
	static Mob pick(Pick pick, List<Mob> mobs, int current)
	{
		Mob best = null;
		Mob kept = null;
		for (Mob mob : mobs)
		{
			if ((pick == Pick.GUARD) && !mob.onMate)
			{
				continue;
			}
			kept = mob.id == current ? mob : kept;
			if ((best == null) || (rank(pick, mob) < rank(pick, best)) || ((rank(pick, mob) == rank(pick, best)) && (mob.distance < best.distance)))
			{
				best = mob;
			}
		}
		return (kept != null) && ((rank(pick, kept) - rank(pick, best)) < (pick == Pick.WEAK ? 15 : 1)) ? kept : best;
	}

	/** Как дерётся живой. Только в памяти: копится, пока он в пати с пешкой. */
	static final class Habits
	{
		private final Deque<List<Integer>> _pulls = new ArrayDeque<>();
		private final Deque<Integer> _heals = new ArrayDeque<>();
		private final Deque<Integer> _retreats = new ArrayDeque<>();
		private final Deque<Integer> _stood = new ArrayDeque<>();
		private final Deque<Choice> _picks = new ArrayDeque<>();
		private final Set<Integer> _pull = new LinkedHashSet<>();
		private int _target;

		private static <T> void keep(Deque<T> deque, T value)
		{
			deque.add(value);
			if (deque.size() > KEEP)
			{
				deque.removeFirst();
			}
		}

		/** Удар умением по мобу. */
		synchronized void hit(int target, int skillId)
		{
			if (target != _target)
			{
				if (!_pull.isEmpty())
				{
					keep(_pulls, List.copyOf(_pull));
				}
				_pull.clear();
				_target = target;
			}
			_pull.add(skillId);
		}

		synchronized void healed(double hp)
		{
			keep(_heals, (int) hp);
		}

		synchronized void retreated(double hp)
		{
			keep(_retreats, (int) hp);
		}

		/** Его били вплотную, он не отошёл. @param hp до скольких просел */
		synchronized void stood(double hp)
		{
			keep(_stood, (int) hp);
		}

		synchronized void picked(Choice choice)
		{
			keep(_picks, choice);
		}

		/** @return привычка или {@code null}: видели мало или делает по-разному */
		synchronized String value(Kind kind)
		{
			return switch (kind)
			{
				case ORDER -> order();
				case HEAL -> _heals.size() < MIN_HEALS ? null : String.valueOf(round(high(_heals)));
				case RETREAT -> retreat();
				case TARGET -> target();
			};
		}

		private String order()
		{
			if (_pulls.size() < MIN_PULLS)
			{
				return null;
			}
			final Map<Integer, int[]> places = new HashMap<>();
			final Map<Integer, Integer> openers = new HashMap<>();
			for (List<Integer> pull : _pulls)
			{
				openers.merge(pull.get(0), 1, Integer::sum);
				for (int i = 0; i < pull.size(); i++)
				{
					final int[] place = places.computeIfAbsent(pull.get(i), id -> new int[2]);
					place[0]++;
					place[1] += i;
				}
			}
			// Начинает то одним, то другим — порядка нет.
			if ((Collections.max(openers.values()) * 2) < _pulls.size())
			{
				return null;
			}
			final List<Integer> order = new ArrayList<>(places.keySet());
			order.removeIf(id -> (places.get(id)[0] * 3) < _pulls.size());
			order.sort((a, b) -> Double.compare(place(places.get(a)), place(places.get(b))));
			return join(order.subList(0, Math.min(MAX_ORDER, order.size())));
		}

		private static double place(int[] place)
		{
			return (double) place[1] / place[0];
		}

		private String retreat()
		{
			if (_retreats.size() >= MIN_RETREATS)
			{
				final int at = high(_retreats);
				// Проседал ниже и не отходил — значит, отходы случайны.
				final long ignored = _stood.stream().filter(hp -> hp < (at - 10)).count();
				return (ignored * 2) > _retreats.size() ? null : String.valueOf(round(at));
			}
			return (_stood.size() >= MIN_STOOD) && ((_retreats.size() * 10) < _stood.size()) ? "0" : null;
		}

		private String target()
		{
			Pick best = null;
			double bestShare = 0;
			for (Pick pick : Pick.values())
			{
				final long seen = _picks.stream().filter(choice -> choice.seen.contains(pick)).count();
				final double share = seen < MIN_PICKS ? 0 : (double) _picks.stream().filter(choice -> choice.chosen.contains(pick)).count() / seen;
				if (share > bestShare)
				{
					best = pick;
					bestShare = share;
				}
			}
			return bestShare < 0.7 ? null : best.name();
		}

		/** Верхняя четверть: порог, а не среднее, иначе половина случаев осталась бы выше него. */
		private static int high(Deque<Integer> values)
		{
			final List<Integer> sorted = new ArrayList<>(values);
			Collections.sort(sorted);
			return sorted.get((sorted.size() * 3) / 4);
		}

		private static int round(int percent)
		{
			return ((percent + 2) / 5) * 5;
		}
	}

	static String join(List<Integer> ids)
	{
		final StringBuilder sb = new StringBuilder();
		ids.forEach(id -> sb.append(sb.length() > 0 ? "," : "").append(id));
		return sb.toString();
	}

	static List<Integer> split(String ids)
	{
		final List<Integer> list = new ArrayList<>();
		for (String id : ids.split(","))
		{
			list.add(Integer.parseInt(id));
		}
		return list;
	}

	// ---------- Бой ----------

	/** Чем кончился один бой пати. Урон — в мобах (доля их полного HP), потери — в полосках HP: бои с разными мобами сравнимы. */
	static final class Fight
	{
		final long since;
		private long _last;
		private double _own;
		private double _party;
		private double _lost;
		private double _mana;
		private int _deaths;
		private int _seconds;
		private int _low;

		Fight(long since)
		{
			this.since = since;
			_last = since;
		}

		synchronized void dealt(double part, boolean own, long now)
		{
			_party += part;
			_own += own ? part : 0;
			_last = now;
		}

		synchronized void taken(double part, long now)
		{
			_lost += part;
			_last = now;
		}

		/** @param low кому-то в пати совсем плохо; {@code mana} — доля маны, потраченная учеником за секунду */
		synchronized void second(boolean low, double mana, int deaths)
		{
			_seconds++;
			_low += low ? 1 : 0;
			_mana += Math.max(0, mana);
			_deaths += deaths;
		}

		synchronized long last()
		{
			return _last;
		}

		/** Был ли бой: короче — добили мимоходом. */
		synchronized boolean counts()
		{
			return ((_last - since) >= 4000) && (_party > 0);
		}

		synchronized double score(Kind kind)
		{
			final double minutes = Math.max(4000, _last - since) / 60000.0;
			return switch (kind)
			{
				case ORDER -> _own / minutes;
				case HEAL -> (10 * (1 - ((double) _low / Math.max(1, _seconds)))) - (5 * _deaths) - (3 * Math.min(1, _mana / minutes));
				case RETREAT, TARGET -> ((_party - _lost) / minutes) - (3 * _deaths);
			};
		}
	}

	// ---------- Приём ----------

	private static final class Tally
	{
		int count;
		double mean;
		double variance;

		void add(double value)
		{
			count++;
			final double weight = Math.min(count, WINDOW);
			final double before = value - mean;
			mean += before / weight;
			variance += ((before * (value - mean)) - variance) / weight;
		}

		double error()
		{
			return variance / Math.min(Math.max(1, count - 1), WINDOW);
		}
	}

	static final class Trick
	{
		final Kind kind;
		final String value;
		/** Польза доказана; иначе — на проверке. */
		boolean accepted;
		private Tally _with = new Tally();
		private Tally _without = new Tally();

		Trick(Kind kind, String value)
		{
			this.kind = kind;
			this.value = value;
		}

		/** {@code null} — ещё не ясно. */
		private Boolean useful()
		{
			final int least = Math.min(_with.count, _without.count);
			final double gain = _with.mean - _without.mean;
			final double noise = 2 * Math.sqrt(_with.error() + _without.error());
			// Явный вред ждать не заставляет.
			if ((least >= (MIN_FIGHTS / 2)) && (gain < 0) && (-gain > Math.max(noise, 0.25 * Math.abs(_without.mean))))
			{
				return false;
			}
			if (least < MIN_FIGHTS)
			{
				return null;
			}
			if (gain >= Math.max(noise, Math.max(0.05, MIN_GAIN * Math.abs(_without.mean))))
			{
				return true;
			}
			if (accepted)
			{
				return gain > 0 ? null : false;
			}
			return (gain < -noise) || (least >= MAX_FIGHTS) ? false : null;
		}

		String describe()
		{
			return kind + " " + value + ", with " + _with.count + " fights " + number(_with.mean) + ", without " + _without.count + " fights " + number(_without.mean);
		}

		private static String number(double value)
		{
			return String.format(java.util.Locale.ROOT, "%.2f", value);
		}
	}

	enum Verdict
	{
		NONE,
		ACCEPTED,
		FORGOTTEN
	}

	record Result(Verdict verdict, Trick trick)
	{
		static final Result NONE = new Result(Verdict.NONE, null);
	}

	/** Ученик: что умеет, что пробует, от чего отказался. */
	static final class Learner
	{
		private final Map<Kind, Trick> _tricks = new EnumMap<>(Kind.class);
		private final Map<String, Long> _dropped = new LinkedHashMap<>();
		private int _fights;
		/** Какой приём сравнивают в этом бою и включён ли он. */
		private Kind _probe;
		private boolean _on;

		synchronized boolean trying()
		{
			return _tricks.values().stream().anyMatch(trick -> !trick.accepted);
		}

		synchronized boolean isEmpty()
		{
			return _tricks.isEmpty() && _dropped.isEmpty();
		}

		/** Пробовать приём. Один за раз, иначе не понять, что помогло; выученному — только замена другим значением после того, как его забудут. */
		synchronized boolean offer(Kind kind, String value, long now)
		{
			_dropped.values().removeIf(at -> (now - at) >= DROPPED_FOR);
			if ((value == null) || trying() || _tricks.containsKey(kind) || _dropped.containsKey(kind + " " + value))
			{
				return false;
			}
			_tricks.put(kind, new Trick(kind, value));
			begin();
			return true;
		}

		/** Следующий бой: с приёмом или без. */
		synchronized void begin()
		{
			_fights++;
			_probe = null;
			_on = true;
			final List<Trick> accepted = new ArrayList<>();
			for (Trick trick : _tricks.values())
			{
				if (!trick.accepted)
				{
					// С, без, без, с: усталость и мана к концу ложатся на обе половины поровну.
					_probe = trick.kind;
					_on = ((_fights % 4) == 0) || ((_fights % 4) == 3);
					return;
				}
				accepted.add(trick);
			}
			if (!accepted.isEmpty() && ((_fights % CONTROL) == 0))
			{
				_probe = accepted.get((_fights / CONTROL) % accepted.size()).kind;
				_on = false;
			}
		}

		/** @return что делать в этом бою или {@code null} — как обычно */
		synchronized String active(Kind kind)
		{
			final Trick trick = _tricks.get(kind);
			return (trick == null) || ((_probe == kind) && !_on) ? null : trick.value;
		}

		/** @return выученное, без проб */
		synchronized String learned(Kind kind)
		{
			final Trick trick = _tricks.get(kind);
			return (trick == null) || !trick.accepted ? null : trick.value;
		}

		synchronized Result finish(Fight fight, long now)
		{
			Result result = Result.NONE;
			for (Trick trick : List.copyOf(_tricks.values()))
			{
				if (trick.accepted && trying())
				{
					// Пока пробует новый, счёт старого не ведём: польза была бы чужой.
					continue;
				}
				final boolean probed = trick.kind == _probe;
				(probed && !_on ? trick._without : trick._with).add(fight.score(trick.kind));
				if (!trick.accepted || probed)
				{
					final Boolean useful = trick.useful();
					if (Objects.equals(useful, Boolean.TRUE) && !trick.accepted)
					{
						trick.accepted = true;
						result = new Result(Verdict.ACCEPTED, trick);
					}
					else if (Objects.equals(useful, Boolean.FALSE))
					{
						_tricks.remove(trick.kind);
						_dropped.put(trick.kind + " " + trick.value, now);
						while (_dropped.size() > MAX_DROPPED)
						{
							_dropped.remove(_dropped.keySet().iterator().next());
						}
						result = new Result(Verdict.FORGOTTEN, trick);
					}
				}
			}
			begin();
			return result;
		}

		synchronized String encode()
		{
			final StringBuilder sb = new StringBuilder();
			for (Trick trick : _tricks.values())
			{
				sb.append(sb.length() > 0 ? ";" : "").append(trick.kind).append('|').append(trick.value).append('|').append(trick.accepted ? 1 : 0);
				for (Tally tally : List.of(trick._with, trick._without))
				{
					sb.append('|').append(tally.count).append('|').append((float) tally.mean).append('|').append((float) tally.variance);
				}
			}
			_dropped.forEach((what, at) -> sb.append(sb.length() > 0 ? ";" : "").append("-|").append(what).append('|').append(at));
			return sb.toString();
		}

		/** Испорченная запись пропускается. */
		static Learner decode(String text)
		{
			final Learner learner = new Learner();
			for (String row : text.split(";"))
			{
				final String[] f = row.split("\\|");
				try
				{
					if ((f.length == 3) && f[0].equals("-"))
					{
						learner._dropped.put(f[1], Long.parseLong(f[2]));
					}
					else if (f.length == 9)
					{
						final Trick trick = new Trick(Kind.valueOf(f[0]), f[1]);
						check(trick);
						trick.accepted = f[2].equals("1");
						trick._with = tally(f, 3);
						trick._without = tally(f, 6);
						learner._tricks.put(trick.kind, trick);
					}
				}
				catch (IllegalArgumentException e)
				{
					// Одна строка не должна стоить остальных.
				}
			}
			learner.begin();
			return learner;
		}

		private static void check(Trick trick)
		{
			switch (trick.kind)
			{
				case ORDER -> split(trick.value);
				case HEAL, RETREAT -> Integer.parseInt(trick.value);
				case TARGET -> Pick.valueOf(trick.value);
			}
		}

		private static Tally tally(String[] f, int from)
		{
			final Tally tally = new Tally();
			tally.count = Integer.parseInt(f[from]);
			tally.mean = Double.parseDouble(f[from + 1]);
			tally.variance = Double.parseDouble(f[from + 2]);
			return tally;
		}
	}

	/** Ротация: сперва то, чем по этой цели ещё не бил, по порядку; дальше — с начала. За ней остальные удары пешки. */
	static List<Integer> rotation(List<Integer> order, Set<Integer> used, List<Integer> own)
	{
		final Set<Integer> queue = new LinkedHashSet<>();
		for (int id : order)
		{
			if (!used.contains(id))
			{
				queue.add(id);
			}
		}
		queue.addAll(order);
		queue.addAll(own);
		return new ArrayList<>(queue);
	}
}
