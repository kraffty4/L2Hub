// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * L2Hub: правила мечты охотника (docs/PHANTOMS.md, раздел 4.201) — без сервера: что выбрать, что считать шагом, срывом и исполнением, когда сменить план.
 * Мир, деньги и чат — {@link PhantomDreams}.
 */
class PhantomDreamModel
{
	/** Номер — часть записи в базе: новые только в конец. */
	enum Kind
	{
		HERO,
		WEAPON,
		ENCHANT,
		NOBLE,
		CLAN,
		CASTLE,
		EPIC,
		RICH,
		CONSTA,
		REVENGE
	}

	enum Event
	{
		CHOSEN,
		STEP,
		SETBACK,
		DONE,
		/** Сорвалось слишком много раз. */
		TIRED,
		/** Больше невозможно: позвали в чужой клан, соперник ушёл, ключ выключили. */
		CLOSED
	}

	/** Сколько последних событий помнится. */
	static final int NOTES = 5;
	/** Дней отдыха после исполненной мечты. */
	private static final int REST = 2;
	static final int NOBLE_LEVEL = 76;
	/** Клан, о котором мечтают: такого уровня. */
	static final int CLAN_LEVEL = 3;
	/** Столько вечеров вместе — конста сложилась. */
	static final int CONSTA_EVENINGS = 3;
	private static final int CASTLE_OWNED = 100;

	/** @param value прогресс в этот момент, см. {@link #progress} */
	record Note(int day, Kind kind, Event event, long value)
	{
	}

	/**
	 * @param kind о чём мечтает; {@code null} — прошлая мечта кончилась, следующая не раньше дня {@code since}
	 * @param since день мира, когда выбрал
	 * @param goal цель: грейд, заточка, адена, id соперника — смотря по виду
	 * @param mark прогресс при последней проверке
	 * @param setbacks срывы на этом пути
	 * @param done сколько мечт исполнил за жизнь
	 */
	record Dream(Kind kind, int since, long goal, long mark, int setbacks, int done, List<Note> notes)
	{
		Note last()
		{
			return notes.isEmpty() ? null : notes.get(notes.size() - 1);
		}

		private Dream with(Kind nextKind, int nextSince, long nextGoal, long nextMark, int nextSetbacks, int nextDone, Note note)
		{
			final List<Note> next = new ArrayList<>(notes);
			final Note last = last();
			// Успехи подряд — одна строка истории, последняя.
			if ((last != null) && (note.event() == Event.STEP) && (last.event() == Event.STEP) && (last.kind() == note.kind()))
			{
				next.remove(next.size() - 1);
			}
			next.add(note);
			while (next.size() > NOTES)
			{
				next.remove(0);
			}
			return new Dream(nextKind, nextSince, nextGoal, nextMark, nextSetbacks, nextDone, List.copyOf(next));
		}
	}

	/** Характер: 1 — обычный. */
	record Nature(double social, double temper, double risk)
	{
	}

	/**
	 * Что есть у охотника сейчас.
	 * @param open что в этом мире и у него вообще возможно
	 * @param heroDream готовится к геройству ({@link PhantomHeroDream}): тогда мечта одна, эта
	 * @param weaponGrade грейд оружия в руках, 0 — без грейда
	 * @param bestGrade грейд, о котором есть смысл мечтать на его уровне
	 * @param clanLevel уровень клана, 0 — без клана
	 * @param evenings вечеров в своей консте, -1 — без консты
	 * @param rival id соперника, который впереди по счёту, 0 — нет такого
	 * @param score счёт с соперником: свои победы минус его
	 */
	record Facts(Set<Kind> open, boolean heroDream, int level, long adena, int weaponGrade, int bestGrade, int enchant, boolean noble, boolean hero, boolean leader, int clanLevel, boolean castle, boolean epic, int evenings, int rival, int score)
	{
	}

	/** @param event что случилось, {@code null} — ничего нового */
	record Turn(Dream dream, Event event)
	{
	}

	private PhantomDreamModel()
	{
	}

	/** Чем больше, тем ближе. Меньше прежнего — срыв. */
	static long progress(Kind kind, long goal, Facts f)
	{
		return switch (kind)
		{
			case HERO -> f.hero() ? 3 : f.noble() ? 2 : f.level() >= NOBLE_LEVEL ? 1 : 0;
			case WEAPON -> f.weaponGrade();
			case ENCHANT -> (f.weaponGrade() * 100L) + f.enchant();
			case NOBLE -> f.noble() ? 2 : f.level() >= NOBLE_LEVEL ? 1 : 0;
			case CLAN -> f.leader() ? 1 + f.clanLevel() : 0;
			case CASTLE -> f.castle() ? CASTLE_OWNED : f.clanLevel() > 0 ? 1 + f.clanLevel() : 0;
			case EPIC -> f.epic() ? 1 : 0;
			case RICH -> Math.min(4, (f.adena() * 4) / Math.max(1, goal));
			case CONSTA -> 1 + f.evenings();
			case REVENGE -> f.score();
		};
	}

	static boolean reached(Kind kind, long goal, long progress)
	{
		return switch (kind)
		{
			case HERO -> progress >= 3;
			case WEAPON, CLAN, CONSTA -> progress >= goal;
			case ENCHANT -> (progress % 100) >= goal;
			case NOBLE -> progress >= 2;
			case CASTLE -> progress >= CASTLE_OWNED;
			case EPIC -> progress >= 1;
			case RICH -> progress >= 4;
			case REVENGE -> progress > 0;
		};
	}

	static long goal(Kind kind, Facts f, long seed)
	{
		return switch (kind)
		{
			case WEAPON -> f.bestGrade();
			// Каждый третий замахивается на +16.
			case ENCHANT -> roll(seed, 11, 3) == 0 ? 16 : 10;
			case CLAN -> 1 + CLAN_LEVEL;
			case RICH -> f.level() >= 76 ? 300_000_000L : f.level() >= 61 ? 50_000_000L : f.level() >= 40 ? 10_000_000L : 1_000_000L;
			case CONSTA -> 1 + CONSTA_EVENINGS;
			case REVENGE -> f.rival();
			default -> 1;
		};
	}

	/** Насколько мечта ему по характеру; 0 — не для него. */
	static double weight(Kind kind, Facts f, Nature n)
	{
		return switch (kind)
		{
			case HERO -> f.heroDream() ? 1e9 : 0;
			case WEAPON -> f.bestGrade() > f.weaponGrade() ? 3 : 0;
			case ENCHANT -> f.weaponGrade() > 0 ? 2 * n.risk() * n.risk() : 0;
			case NOBLE -> f.level() >= 40 ? 2 : 0.5;
			case CLAN -> (f.clanLevel() == 0) || f.leader() ? 3 * n.social() : 0;
			case CASTLE -> f.clanLevel() > 0 ? 1.5 * n.social() : 0;
			case EPIC -> f.level() >= 40 ? 1.5 : 0.3;
			case RICH -> 2.5 * Math.max(0.2, 1.6 - n.risk());
			case CONSTA -> 2 * n.social();
			case REVENGE -> f.rival() != 0 ? 5 * n.temper() : 0;
		};
	}

	/** @return новая мечта или {@code null}, если мечтать не о чем */
	static Dream choose(Dream before, Facts f, Nature n, long seed, int day)
	{
		final List<Note> notes = before == null ? List.of() : before.notes();
		final int done = before == null ? 0 : before.done();
		final Kind last = notes.isEmpty() ? null : notes.get(notes.size() - 1).kind();
		final Map<Kind, Double> fitting = new EnumMap<>(Kind.class);
		double total = 0;
		for (Kind kind : Kind.values())
		{
			final long goal = goal(kind, f, seed);
			final double weight = !f.open().contains(kind) || (kind == last) || reached(kind, goal, progress(kind, goal, f)) ? 0 : weight(kind, f, n);
			if (weight > 0)
			{
				fitting.put(kind, weight);
				total += weight;
			}
		}
		if (fitting.isEmpty())
		{
			return null;
		}
		double point = (total * roll(seed, 31 + done + (notes.isEmpty() ? 0 : day), 10000)) / 10000;
		Kind chosen = null;
		for (Map.Entry<Kind, Double> entry : fitting.entrySet())
		{
			chosen = entry.getKey();
			point -= entry.getValue();
			if (point < 0)
			{
				break;
			}
		}
		final long goal = goal(chosen, f, seed);
		final long mark = progress(chosen, goal, f);
		return (before == null ? new Dream(null, 0, 0, 0, 0, 0, List.of()) : before).with(chosen, day, goal, mark, 0, done, new Note(day, chosen, Event.CHOSEN, mark));
	}

	/** Сколько срывов терпит: горячий бросает раньше упрямого. */
	static int patience(Nature n)
	{
		return Math.max(2, Math.min(8, (int) Math.round(7 - (2 * n.temper()))));
	}

	/** Один взгляд на себя. Отсчёт дней — по времени мира. */
	static Turn review(Dream dream, Facts f, Nature n, long seed, int day)
	{
		if ((dream == null) || (dream.kind() == null))
		{
			final Dream next = (dream != null) && (day < dream.since()) ? null : choose(dream, f, n, seed, day);
			return new Turn(next == null ? dream : next, next == null ? null : Event.CHOSEN);
		}
		final Kind kind = dream.kind();
		if (!f.open().contains(kind) || ((kind == Kind.HERO) && !f.heroDream()))
		{
			return new Turn(dream.with(null, day, 0, 0, 0, dream.done(), new Note(day, kind, Event.CLOSED, dream.mark())), Event.CLOSED);
		}
		final long now = progress(kind, dream.goal(), f);
		if (reached(kind, dream.goal(), now))
		{
			return new Turn(dream.with(null, day + REST + roll(seed, 53 + dream.done(), 3), 0, 0, 0, dream.done() + 1, new Note(day, kind, Event.DONE, now)), Event.DONE);
		}
		// Новое оружие выше грейдом с меньшей заточкой — не срыв: прогресс считает грейд старшим.
		if (now < dream.mark())
		{
			// Богатый тратит и на дело: это видно в истории, но руки от этого не опускаются.
			final int setbacks = dream.setbacks() + (kind == Kind.RICH ? 0 : 1);
			return setbacks > patience(n) ? new Turn(dream.with(null, day + 1, 0, 0, 0, dream.done(), new Note(day, kind, Event.TIRED, now)), Event.TIRED)
				: new Turn(dream.with(kind, dream.since(), dream.goal(), now, setbacks, dream.done(), new Note(day, kind, Event.SETBACK, now)), Event.SETBACK);
		}
		return now > dream.mark() ? new Turn(dream.with(kind, dream.since(), dream.goal(), now, dream.setbacks(), dream.done(), new Note(day, kind, Event.STEP, now)), Event.STEP) : new Turn(dream, null);
	}

	/** Дело сорвалось не по вещам и деньгам: рейд на эпика проигран, осада тоже. Терпение то же. */
	static Turn failed(Dream dream, Kind kind, Nature n, int day)
	{
		if ((dream == null) || (dream.kind() != kind))
		{
			return new Turn(dream, null);
		}
		return (dream.setbacks() + 1) > patience(n) ? new Turn(dream.with(null, day + 1, 0, 0, 0, dream.done(), new Note(day, kind, Event.TIRED, dream.mark())), Event.TIRED)
			: new Turn(dream.with(kind, dream.since(), dream.goal(), dream.mark(), dream.setbacks() + 1, dream.done(), new Note(day, kind, Event.SETBACK, dream.mark())), Event.SETBACK);
	}

	/** Устойчивый бросок 0…n−1: от имени и соли, а не от минуты. */
	static int roll(long seed, int salt, int n)
	{
		long x = (seed * 0x9E3779B97F4A7C15L) + (salt * 0xC2B2AE3D27D4EB4FL);
		x ^= x >>> 32;
		x *= 0xD6E8FEB86659FD93L;
		x ^= x >>> 32;
		return (int) Math.floorMod(x, (long) n);
	}

	static String encode(Dream d)
	{
		final StringBuilder sb = new StringBuilder("1;").append(d.kind() == null ? -1 : d.kind().ordinal()).append(';').append(d.since()).append(';').append(d.goal()).append(';').append(d.mark()).append(';').append(d.setbacks()).append(';').append(d.done()).append(';');
		for (int i = 0; i < d.notes().size(); i++)
		{
			final Note note = d.notes().get(i);
			sb.append(i == 0 ? "" : ",").append(note.day()).append('.').append(note.kind().ordinal()).append('.').append(note.event().ordinal()).append('.').append(note.value());
		}
		return sb.toString();
	}

	/** @return {@code null} — записи нет или она кривая: мечту выберет заново */
	static Dream decode(String stored)
	{
		try
		{
			final String[] p = stored.split(";", -1);
			if ((p.length != 8) || !p[0].equals("1"))
			{
				return null;
			}
			final int kind = Integer.parseInt(p[1]);
			final List<Note> notes = new ArrayList<>();
			for (String row : p[7].isEmpty() ? new String[0] : p[7].split(","))
			{
				final String[] n = row.split("\\.");
				notes.add(new Note(Integer.parseInt(n[0]), Kind.values()[Integer.parseInt(n[1])], Event.values()[Integer.parseInt(n[2])], Long.parseLong(n[3])));
			}
			final Dream dream = new Dream(kind == -1 ? null : Kind.values()[kind], Integer.parseInt(p[2]), Long.parseLong(p[3]), Long.parseLong(p[4]), Integer.parseInt(p[5]), Integer.parseInt(p[6]), List.copyOf(notes));
			return (dream.setbacks() < 0) || (dream.done() < 0) || (notes.size() > NOTES) ? null : dream;
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}
}