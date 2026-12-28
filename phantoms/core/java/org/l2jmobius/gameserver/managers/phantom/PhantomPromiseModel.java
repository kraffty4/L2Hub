// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Договорённость «ещё раз вместе в пати» (docs/PHANTOMS.md, раздел 4.157, ключ {@code HunterPromises}): чистые правила без сервера и БД, их проверяет
 * {@link PhantomPromiseModelTest}. Игроки, пати, речь и переменные — в {@link PhantomPromises}.<br>
 * Время — секунды Unix. Срок идёт по часам, но без простоя сервера: {@code down} — сколько всего секунд сервер был выключен (копится в глобальной переменной),
 * у договорённости запомнено, сколько было при уговоре, и разница в срок не идёт. Сдержал — только по событию сервера: снова в одной пати
 * {@value #KEEP} с, не раньше чем через {@value #KEEP_AFTER} с после уговора (договорились не в пати — сразу). Не пришёл — только если был шанс: охотник уже напомнил, и после напоминания
 * оба были в мире, а охотник был свободен и пошёл бы в пати, суммарно {@value #CHANCE} с, и вместе они так и не ходили. Иначе срок кончается молча, без обиды.
 */
final class PhantomPromiseModel
{
	/** Сколько вместе в одной пати за одну встречу, чтобы пообещать «ещё раз», с. */
	static final long MAKE = 1800;
	/** Сколько снова вместе в пати, чтобы слово считалось сдержанным, с. */
	static final long KEEP = 1200;
	/** Пати раньше этого после уговора не в счёт и не напоминается: это та же встреча, а не «в следующий раз», с. */
	static final long KEEP_AFTER = 3600;
	/** Срок договорённости, с (без простоя сервера): трое суток. */
	static final long TERM = 259200;
	/** Шанс прийти: столько после напоминания оба в мире и охотник свободен — тогда «не пришёл» на игроке, с. */
	static final long CHANCE = 3600;
	/** Напоминание — не чаще, с. */
	static final long REMIND_GAP = 10800;
	/** Новый уговор с тем же игроком — не раньше, чем через столько после прошлого, с. */
	static final long PAIR_GAP = 72000;
	/** Открытых договорённостей у одного охотника — не больше. */
	static final int MAX_OPEN = 2;
	/** Записей у одного охотника — не больше: открытые и недавние итоги. */
	static final int ENTRIES = 6;
	/** Итог (сдержал, не пришёл) помнится для мозгов столько, с. */
	static final long RECENT = 259200;
	/** Срок вышел, «не пришёл» положен, а вместе в мире они так и не оказались: через столько после срока — забыть молча, с. */
	static final long STALE = 604800;

	enum State
	{
		OPEN("o", "open"),
		KEPT("k", "kept"),
		BROKEN("b", "broken"),
		EXPIRED("x", "expired");

		final String code;
		final String key;

		State(String code, String key)
		{
			this.code = code;
			this.key = key;
		}

		static State of(String code)
		{
			for (State state : values())
			{
				if (state.code.equals(code))
				{
					return state;
				}
			}
			return null;
		}
	}

	/**
	 * Договорённость охотника с одним игроком.
	 */
	static final class Promise
	{
		/** С кем (objectId игрока). */
		final int player;
		State state = State.OPEN;
		/** Когда договорились, с. */
		long made;
		/** Сколько секунд простоя сервера было накоплено на момент уговора. */
		long down;
		/** Сколько снова были вместе в пати после {@link PhantomPromiseModel#KEEP_AFTER}, с. */
		long party;
		/** Сколько после напоминания оба были в мире и охотник был свободен, с. */
		long joint;
		/** Когда напомнил последний раз, с; 0 — не напоминал. */
		long reminded;
		/** Когда решилось, с; 0 — открыта. */
		long resolved;
		/** Договорились, когда были не вместе: пати считается сразу, без {@link PhantomPromiseModel#KEEP_AFTER}. */
		boolean fresh;

		Promise(int player)
		{
			this.player = player;
		}

		@Override
		public boolean equals(Object o)
		{
			if (!(o instanceof Promise))
			{
				return false;
			}
			final Promise p = (Promise) o;
			return (player == p.player) && (state == p.state) && (made == p.made) && (down == p.down) && (party == p.party) && (joint == p.joint) && (reminded == p.reminded) && (resolved == p.resolved) && (fresh == p.fresh);
		}

		@Override
		public int hashCode()
		{
			return player;
		}

		@Override
		public String toString()
		{
			return serialize(List.of(this));
		}
	}

	private PhantomPromiseModel()
	{
	}

	// ---------- Срок ----------

	/** Пока ключ выключен, время стоит. При возврате отсчёт идёт с последнего сохранённого тика, как после перезапуска. */
	static final class Clock
	{
		private volatile boolean _running;
		private int _pauses;
		private long _last;
		volatile long down;

		boolean running(boolean enabled, int pauses)
		{
			return enabled && _running && (_pauses == pauses);
		}

		void pause()
		{
			_running = false;
			_last = 0;
		}

		void resume(int pauses, long now, long clock, long savedDown)
		{
			_pauses = pauses;
			down = savedDown + (clock > 0 ? Math.max(0, now - clock) : 0);
			_running = true;
		}

		long step(long now)
		{
			final long seconds = _last > 0 ? Math.max(0, now - _last) : 0;
			_last = now;
			return seconds;
		}
	}

	/**
	 * @return сколько прошло с уговора без простоя сервера, с
	 */
	static long elapsed(Promise p, long now, long down)
	{
		return Math.max(0, (now - p.made) - Math.max(0, down - p.down));
	}

	/**
	 * @return открыта, но срок вышел: пора решать ({@link #verdict})
	 */
	static boolean overdue(Promise p, long now, long down)
	{
		return (p.state == State.OPEN) && (elapsed(p, now, down) > TERM);
	}

	/**
	 * @return срок вышел так давно, что «не пришёл» уже некому сказать — забыть молча
	 */
	static boolean stale(Promise p, long now, long down)
	{
		return (p.state == State.OPEN) && (elapsed(p, now, down) > (TERM + STALE));
	}

	// ---------- Уговор ----------

	/**
	 * Можно ли договориться с этим игроком: открытой с ним нет, прошлая — не меньше {@value #PAIR_GAP} с назад, открытых у охотника меньше {@value #MAX_OPEN}.
	 */
	static boolean mayMake(Map<Integer, Promise> map, int player, long now)
	{
		final Promise last = map.get(player);
		if ((last != null) && ((last.state == State.OPEN) || ((now - last.made) < PAIR_GAP)))
		{
			return false;
		}
		int open = 0;
		for (Promise p : map.values())
		{
			if (p.state == State.OPEN)
			{
				open++;
			}
		}
		return open < MAX_OPEN;
	}

	/**
	 * Договорились: прошлая запись с тем же игроком заменяется, лишние выбывают ({@link #trim}).
	 * @return новая договорённость
	 */
	static Promise make(Map<Integer, Promise> map, int player, long now, long down)
	{
		final Promise p = new Promise(player);
		p.made = now;
		p.down = down;
		map.put(player, p);
		trim(map, now);
		return p;
	}

	// ---------- Ход времени ----------

	/**
	 * Снова вместе в пати {@code seconds} с. Пока не прошло {@value #KEEP_AFTER} с после уговора в пати или срок вышел — не в счёт.
	 * @return слово только что сдержано: благодарность и тёплая реплика — один раз
	 */
	static boolean partied(Promise p, long now, long down, long seconds)
	{
		if ((p.state != State.OPEN) || (seconds <= 0) || overdue(p, now, down) || (!p.fresh && (elapsed(p, now, down) < KEEP_AFTER)))
		{
			return false;
		}
		p.party += seconds;
		if (p.party < KEEP)
		{
			return false;
		}
		resolve(p, State.KEPT, now);
		return true;
	}

	/**
	 * Оба в мире, не вместе, охотник свободен и пошёл бы в пати: шанс прийти. Копится только после напоминания — без него игрок мог и забыть.
	 */
	static void joint(Promise p, long now, long down, long seconds)
	{
		if ((p.state == State.OPEN) && (p.reminded > 0) && (seconds > 0) && !overdue(p, now, down))
		{
			// Напоминание могло прозвучать на этом самом тике. Прошлая минута в час ожидания не входит.
			p.joint += Math.min(seconds, Math.max(0, now - p.reminded));
		}
	}

	/**
	 * @return можно напомнить: открыта, срок идёт, с уговора прошло {@value #KEEP_AFTER} с, прошлое напоминание — не ближе {@value #REMIND_GAP} с
	 */
	static boolean mayRemind(Promise p, long now, long down)
	{
		return (p.state == State.OPEN) && !overdue(p, now, down) && (elapsed(p, now, down) >= KEEP_AFTER) && ((now - p.reminded) >= REMIND_GAP);
	}

	static void reminded(Promise p, long now)
	{
		p.reminded = now;
	}

	/**
	 * Итог по сроку: «не пришёл» — только если охотник напомнил и шанс был ({@value #CHANCE} с); иначе истекла молча. Сходили, но недолго — позвать-то он позвал.
	 */
	static State verdict(Promise p)
	{
		return (p.reminded > 0) && (p.joint >= CHANCE) && (p.party <= 0) ? State.BROKEN : State.EXPIRED;
	}

	static void resolve(Promise p, State state, long now)
	{
		p.state = state;
		p.resolved = now;
	}

	// ---------- Хранение ----------

	/**
	 * Истёкшие молча и итоги старше {@value #RECENT} с выбывают; записей больше {@value #ENTRIES} — сначала самые старые итоги, потом самые старые открытые.
	 */
	static void trim(Map<Integer, Promise> map, long now)
	{
		map.values().removeIf(p -> (p.state == State.EXPIRED) || ((p.state != State.OPEN) && ((now - p.resolved) > RECENT)));
		if (map.size() <= ENTRIES)
		{
			return;
		}
		final List<Promise> order = new ArrayList<>(map.values());
		order.sort(Comparator.comparingInt((Promise p) -> p.state == State.OPEN ? 1 : 0).thenComparingLong(p -> p.made));
		for (int i = 0; map.size() > ENTRIES; i++)
		{
			map.remove(order.get(i).player);
		}
	}

	/**
	 * «игрок:состояние:уговор:простой:пати:шанс:напомнил:итог[:1 — договорились не в пати];…» — кривые записи пропускаются, пустая строка — пусто.
	 */
	static Map<Integer, Promise> parse(String stored)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		if ((stored == null) || stored.isEmpty())
		{
			return map;
		}
		for (String entry : stored.split(";"))
		{
			final String[] parts = entry.split(":");
			if ((parts.length != 8) && (parts.length != 9))
			{
				continue;
			}
			try
			{
				final State state = State.of(parts[1]);
				if (state == null)
				{
					continue;
				}
				final Promise p = new Promise(Integer.parseInt(parts[0]));
				p.state = state;
				p.made = Long.parseLong(parts[2]);
				p.down = Long.parseLong(parts[3]);
				p.party = Long.parseLong(parts[4]);
				p.joint = Long.parseLong(parts[5]);
				p.reminded = Long.parseLong(parts[6]);
				p.resolved = Long.parseLong(parts[7]);
				p.fresh = parts.length == 9;
				map.put(p.player, p);
			}
			catch (NumberFormatException e)
			{
				// кривая запись — пропуск
			}
		}
		return map;
	}

	static String serialize(Iterable<Promise> promises)
	{
		final StringBuilder sb = new StringBuilder(64);
		for (Promise p : promises)
		{
			sb.append(sb.length() > 0 ? ";" : "").append(p.player).append(':').append(p.state.code).append(':').append(p.made).append(':').append(p.down);
			sb.append(':').append(p.party).append(':').append(p.joint).append(':').append(p.reminded).append(':').append(p.resolved).append(p.fresh ? ":1" : "");
		}
		return sb.toString();
	}

	/**
	 * Для мозгов — в блок игрока: открытая или недавний итог (истёкшая молча — ничего).
	 * @return {@code "promise":{"state":"open","ago":с,"left":с,"reminded":true|false},} или {@code "promise":{"state":"kept|broken","ago":с},}; нечего — пусто
	 */
	static String json(Promise p, long now, long down)
	{
		if ((p == null) || (p.state == State.EXPIRED))
		{
			return "";
		}
		if (p.state == State.OPEN)
		{
			if (overdue(p, now, down))
			{
				return "";
			}
			return "\"promise\":{\"state\":\"open\",\"ago\":" + elapsed(p, now, down) + ",\"left\":" + Math.max(0, TERM - elapsed(p, now, down)) + ",\"reminded\":" + (p.reminded > 0) + "},";
		}
		return "\"promise\":{\"state\":\"" + p.state.key + "\",\"ago\":" + Math.max(0, now - p.resolved) + "},";
	}
}
