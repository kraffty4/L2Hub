// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Походы пешек (раздел 4.226): кто ведёт, когда ведущий лёг, сколько мест оставить живым, кого взять. Только решения, без мира: проверяет {@code launcher/tests/test_trips.py}.
 */
final class PhantomTripModel
{
	/** Что делать, когда ведущий лёг или пропал. */
	enum Step
	{
		/** Ведёт следующая пешка. */
		HAND_OVER,
		/** На ногах один лекарь: сперва пусть поднимет ведущего. */
		WAIT,
		/** Пешки лежат, живой на ногах: лидерство ему, и ждём, не поднимет ли. */
		LIVING,
		/** Поход кончен. */
		OVER
	}

	/** Столько лекарь поднимает ведущего. Из инстанса мёртвого выкидывает через минуту ({@code EjectDeadPlayerTime}), а проверка раз в 10 с. */
	static final long HEALER_WAIT = 30000;
	/** Столько пешки лежат рядом с живым. */
	static final long LIVING_WAIT = 60000;
	/** Больше стольких мест живым не держат. */
	static final int MAX_SEATS = 3;

	private PhantomTripModel()
	{
	}

	/**
	 * Ведущего нет на ногах.
	 * @param leaderHere лежит здесь же, а не пропал и не выкинут наружу
	 * @param fighterUp на ногах есть пешка, которая не лекарь
	 * @param healerUp на ногах есть пешка-лекарь
	 * @param livingUp на ногах есть живой игрок похода
	 * @param bodies есть кого поднимать
	 * @param down сколько ведущего уже нет на ногах, мс
	 */
	static Step step(boolean leaderHere, boolean fighterUp, boolean healerUp, boolean livingUp, boolean bodies, long down)
	{
		if (fighterUp)
		{
			return Step.HAND_OVER;
		}
		if (healerUp)
		{
			return leaderHere && (down < HEALER_WAIT) ? Step.WAIT : Step.HAND_OVER;
		}
		return livingUp && bodies && (down < LIVING_WAIT) ? Step.LIVING : Step.OVER;
	}

	/** @return кто ведёт дальше: старший не лекарь (лекарь нужен на ресах), нет таких — лекарь, нет никого — {@code null} */
	static <T> T next(Collection<T> up, Predicate<T> healer, ToIntFunction<T> level)
	{
		return up.stream().max(Comparator.comparing((T one) -> !healer.test(one)).thenComparingInt(level)).orElse(null);
	}

	/**
	 * Состав похода: первым — кто ведёт ({@link #next}), вторым — лекарь, если он есть и не ведёт сам, дальше наугад.
	 * @param fit все, кто подходит
	 * @param size сколько взять вместе с ведущим
	 */
	static <T> List<T> pick(Collection<T> fit, int size, Predicate<T> healer, ToIntFunction<T> level)
	{
		final List<T> rest = new ArrayList<>(fit);
		final List<T> team = new ArrayList<>();
		final T leader = next(rest, healer, level);
		if (leader == null)
		{
			return team;
		}
		team.add(leader);
		rest.remove(leader);
		Collections.shuffle(rest);
		if (!healer.test(leader))
		{
			rest.stream().filter(healer).findFirst().ifPresent(one ->
			{
				rest.remove(one);
				rest.add(0, one);
			});
		}
		team.addAll(rest.subList(0, Math.min(rest.size(), Math.max(0, size - 1))));
		return team;
	}

	/**
	 * Места живым: сколько их подойдёт, от одного до трёх, лишь бы пешкам хватило на их минимум.
	 * @param living сколько в сети живых подходящего уровня
	 * @param party сколько вмещает пати
	 * @param pawns минимум пешек вместе с ведущим
	 */
	static int seats(int living, int party, int pawns)
	{
		return Math.max(1, Math.min(Math.min(living, MAX_SEATS), party - pawns));
	}

	/** @return сколько пешек брать, чтобы живым осталось место; живых нет — сколько настроено */
	static int size(int configured, int living, int party, int pawns)
	{
		return living == 0 ? configured : Math.min(configured, party - seats(living, party, pawns));
	}

	/**
	 * @param free сколько мест в пати свободно
	 * @param seats сколько держат живым
	 * @param living сколько живых уже в пати
	 * @return оставшиеся места — живым, пешку не брать
	 */
	static boolean reserved(int free, int seats, int living)
	{
		return (living < seats) && (free <= (seats - living));
	}

	/**
	 * Когда снова пустят в зал: скрипт Камалоки сверяет откаты по имени зоны, а не по номеру, и один такой откат закрывает вход всей пати.
	 * @param times откаты игрока: шаблон инстанса и до какого времени; {@code null} — их нет
	 * @param zone имя зоны, куда идут
	 * @return время или 0 — можно идти
	 */
	static long closedUntil(Map<?, ?> times, String zone, IntFunction<String> names, long now)
	{
		long until = 0;
		if ((times != null) && (zone != null))
		{
			for (Map.Entry<?, ?> time : times.entrySet())
			{
				if ((time.getKey() instanceof Integer id) && (time.getValue() instanceof Long at) && (at > now) && zone.equals(names.apply(id)))
				{
					until = Math.max(until, at);
				}
			}
		}
		return until;
	}
}
