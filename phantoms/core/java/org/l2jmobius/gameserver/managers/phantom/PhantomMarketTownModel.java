// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L2Hub: где кроме Гирана быть рынку и сколько там лавок ({@link PhantomMarketTowns}), без сервера. Решает население: сколько охотников нужного уровня качается ближе всего к этому городу.
 */
final class PhantomMarketTownModel
{
	/** Столько охотников и такая доля мира должны жить рядом, чтобы рынок открылся. */
	static final int PEOPLE = 15;
	static final double SHARE = 0.1;
	/** Другой город забирает рынок, когда людей у него больше во столько раз. */
	static final double LEAD = 1.25;
	/** Рынок стоит в городе не меньше этого: настоящие часы, перезапуск не сбрасывает. */
	static final long STAY = 12 * 3600000L;
	/** Столько проверок подряд должны сказать одно и то же. */
	static final int VOTES = 3;
	/** Главный рынок — в Гиране: второму не больше этой доли лавок. */
	static final double SECOND_SHARE = 0.4;

	record Seat(int x, int y, int z, int heading)
	{
	}

	/**
	 * @param ru «Дион»
	 * @param in «в Дионе» — без предлога
	 * @param of «на площади Диона»
	 * @param min с какого уровня тут живут
	 */
	record Town(String id, String ru, String in, String of, String en, int min, int max, int x, int y, int z, List<Seat> seats)
	{
	}

	static final Town GIRAN = new Town("giran", "Гиран", "Гиране", "Гирана", "Giran", 1, 99, 82698, 148638, -3470, List.of());

	/** Охотник на каче: уровень и место. */
	record Person(int level, int x, int y)
	{
	}

	/**
	 * Что решено и что назревает.
	 * @param town второй рынок; пусто — его нет
	 * @param since с какого времени
	 * @param draft кого предлагают последние проверки
	 * @param votes сколько их подряд
	 */
	record State(String town, long since, String draft, int votes)
	{
		static final State NONE = new State("", 0, "", 0);
	}

	private PhantomMarketTownModel()
	{
	}

	/** @return город → сколько охотников его уровня качается к нему ближе, чем к другим рыночным городам и к Гирану */
	static Map<String, Integer> count(List<Town> towns, List<Person> people)
	{
		final Map<String, Integer> count = new LinkedHashMap<>();
		towns.forEach(town -> count.put(town.id, 0));
		for (Person person : people)
		{
			Town near = GIRAN;
			for (Town town : towns)
			{
				if (gap(town, person) < gap(near, person))
				{
					near = town;
				}
			}
			if ((near != GIRAN) && (person.level >= near.min) && (person.level <= near.max))
			{
				count.merge(near.id, 1, Integer::sum);
			}
		}
		return count;
	}

	private static double gap(Town town, Person person)
	{
		return Math.hypot(town.x - person.x, town.y - person.y);
	}

	private static boolean worthy(int here, int people)
	{
		return (here >= PEOPLE) && (here >= (people * SHARE));
	}

	/**
	 * Очередная проверка населения.
	 * @param count {@link #count}
	 * @param people сколько охотников на каче всего
	 */
	static State review(State state, Map<String, Integer> count, int people, long now)
	{
		// Мир ещё входит или опустел: пока народа нет, рынок не закрываем и не переносим.
		if (people < PEOPLE)
		{
			return state;
		}
		String best = "";
		int most = 0;
		for (Map.Entry<String, Integer> town : count.entrySet())
		{
			if (town.getValue() > most)
			{
				best = town.getKey();
				most = town.getValue();
			}
		}
		if (!worthy(most, people))
		{
			best = "";
		}
		final int here = count.getOrDefault(state.town, 0);
		if (best.equals(state.town) || (worthy(here, people) && (most < (here * LEAD))))
		{
			return state.votes == 0 ? state : new State(state.town, state.since, "", 0);
		}
		final int votes = best.equals(state.draft) && (state.votes > 0) ? Math.min(VOTES, state.votes + 1) : 1;
		if ((votes < VOTES) || (!state.town.isEmpty() && ((now - state.since) < STAY)))
		{
			return new State(state.town, state.since, best, votes);
		}
		return new State(best, now, "", 0);
	}

	/**
	 * Сколько лавок из общего числа мира отдать второму рынку. Общее число от этого не растёт.
	 * @param stores предел лавок на мир
	 * @param here сколько охотников живёт у второго рынка
	 * @param people сколько всего на каче
	 */
	static int quota(int stores, int here, int people)
	{
		final int most = (int) (stores * SECOND_SHARE);
		return (most <= 0) || (people <= 0) || (here <= 0) ? 0 : (int) Math.clamp(Math.round((double) stores * here / people), 1, most);
	}

	/**
	 * Садится ли охотник на втором рынке, а не в Гиране.
	 * @param at в каком городе он стоит сейчас; {@code null} — не на рынке
	 * @param second второй рынок
	 * @param here сколько лавок там уже
	 * @param giran сколько в Гиране
	 * @param quota {@link #quota}
	 * @param stores предел на мир
	 */
	static boolean second(Town at, Town second, int level, double toSecond, double toGiran, int here, int giran, int quota, int stores)
	{
		if (here >= quota)
		{
			return false;
		}
		// Где стоит, там и садится: дорога денег стоит. Полный Гиран — тоже повод сесть на втором.
		if ((at == second) || (giran >= (stores - quota)))
		{
			return true;
		}
		return (at == null) && (level >= second.min) && (level <= second.max) && (toSecond < toGiran);
	}

	static String save(State state)
	{
		return state.town + ":" + state.since;
	}

	/** Испорченная запись или город, которого больше нет, — рынка нет, выберут заново. */
	static State load(String text, List<Town> towns)
	{
		final String[] parts = text.split(":");
		if ((parts.length != 2) || !parts[1].matches("\\d{1,18}") || towns.stream().noneMatch(town -> town.id.equals(parts[0])))
		{
			return State.NONE;
		}
		return new State(parts[0], Long.parseLong(parts[1]), "", 0);
	}
}