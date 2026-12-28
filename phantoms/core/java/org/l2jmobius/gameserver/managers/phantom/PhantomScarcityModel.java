// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * L2Hub: дефицит сырья без сервера ({@link PhantomScarcity}): насколько чего не хватает и кто идёт это добывать.
 * <p>
 * Нехватка — доля спроса, которую не закроют запас и добыча за {@value #HORIZON} ч. Она сглаживается, а признак «дефицит» включается и снимается на разных порогах, поэтому не дрожит.
 * Добытчиков на предмет немного, нанимаются по одному с паузой, работают срок и потом отдыхают: весь мир на один спот не бросится, а насытился спрос — их отпускают.
 */
final class PhantomScarcityModel
{
	static final double ENTER = 0.35;
	static final double LEAVE = 0.15;
	/** Вес нового подсчёта. */
	static final double SMOOTH = 0.35;
	/** Часов добычи, которые считаем уже своими. */
	static final double HORIZON = 6;
	/** До скольких раз дефицит поднимает цену. */
	static final double PRICE = 0.5;

	static final int MAX_DIGGERS = 6;
	/** Больше этой доли мира добычей по спросу не занимается. */
	static final double WORLD_SHARE = 0.05;
	static final long HIRE_GAP = 5 * 60000L;
	static final long SPELL_MIN = 3600000L;
	static final long SPELL_MAX = 3 * 3600000L;
	static final long REST = 2 * 3600000L;

	static final class Good
	{
		final int item;
		/** Есть у торговца: дефицита не бывает. */
		boolean sold;
		long stock;
		long demand;
		/** Добыто и продано в час, сглажено. */
		double mined;
		double traded;
		double index;
		boolean scarce;
		long since;

		Good(int item)
		{
			this.item = item;
		}
	}

	private record Job(int item, long until)
	{
	}

	private final Map<Integer, Good> _goods = new TreeMap<>();
	private final Map<String, Job> _jobs = new HashMap<>();
	private final Map<String, Long> _rest = new HashMap<>();
	private final Map<Integer, Long> _hired = new HashMap<>();
	/** Что добывать и насколько срочно, от 0 до 1. */
	private Map<Integer, Double> _wanted = Map.of();

	/**
	 * Подсчёт по одному предмету.
	 * @param sold продаёт торговец
	 * @param stock сколько есть у пешек
	 * @param gained насколько прибавилось в сумках с прошлого подсчёта
	 * @param traded сколько за это время перепродано: переехавшее из сумки в сумку — не добыча
	 * @param hours сколько прошло
	 * @param demand сколько нужно: заказы и скупка
	 * @return {@code true} — дефицит начался или кончился
	 */
	synchronized boolean measure(int item, boolean sold, long stock, long gained, long traded, double hours, long demand, long now)
	{
		final Good good = _goods.computeIfAbsent(item, Good::new);
		good.sold = sold;
		good.stock = stock;
		good.demand = demand;
		if (hours > 0)
		{
			good.mined += SMOOTH * ((Math.max(0, gained - traded) / hours) - good.mined);
			good.traded += SMOOTH * ((traded / hours) - good.traded);
		}
		good.index += SMOOTH * (raw(stock, good.mined, demand) - good.index);
		final boolean scarce = !sold && (good.scarce ? good.index > LEAVE : good.index >= ENTER);
		if (sold)
		{
			good.index = 0;
		}
		if (scarce == good.scarce)
		{
			return false;
		}
		good.scarce = scarce;
		good.since = now;
		return true;
	}

	static double raw(long stock, double mined, long demand)
	{
		return demand <= 0 ? 0 : Math.max(0, Math.min(1, 1 - ((stock + (mined * HORIZON)) / demand)));
	}

	/** @return насколько не хватает; дефицита нет — 0 */
	synchronized double index(int item)
	{
		final Good good = _goods.get(item);
		return (good == null) || !good.scarce ? 0 : good.index;
	}

	/** Ни спроса, ни следа дефицита — забыть. */
	synchronized void forget()
	{
		_goods.values().removeIf(good -> !good.scarce && (good.demand <= 0) && (good.index < 0.01));
	}

	synchronized List<Good> goods()
	{
		return new ArrayList<>(_goods.values());
	}

	synchronized Good good(int item)
	{
		return _goods.get(item);
	}

	/**
	 * Цена продавца.
	 * @param ceiling цена торговца; 0 — не продаёт
	 */
	static long price(long price, double index, long ceiling)
	{
		final long raised = Math.max(1, Math.round(price * (1 + (PRICE * index))));
		return (ceiling > 0) && (raised > ceiling) ? Math.max(Math.min(price, raised), ceiling) : raised;
	}

	// ---------- Добытчики ----------

	synchronized void wanted(Map<Integer, Double> wanted)
	{
		_wanted = Map.copyOf(wanted);
	}

	synchronized Map<Integer, Double> wanted()
	{
		return _wanted;
	}

	static int limit(double weight)
	{
		return weight <= 0 ? 0 : 1 + (int) Math.floor((MAX_DIGGERS - 1) * Math.min(1, weight));
	}

	/** @return что добывает; {@code 0} — ничего. Срок вышел или сырья хватает — отпускает и даёт отдохнуть */
	synchronized int digging(String name, long now)
	{
		final Job job = _jobs.get(name);
		if (job == null)
		{
			return 0;
		}
		if ((now < job.until) && _wanted.containsKey(job.item))
		{
			return job.item;
		}
		_jobs.remove(name);
		_rest.put(name, now + REST);
		return 0;
	}

	/** @return этому человеку сейчас можно дать такую работу */
	synchronized boolean open(String name, int item, int world, long now)
	{
		_rest.values().removeIf(until -> until <= now);
		_jobs.entrySet().removeIf(entry ->
		{
			if ((now < entry.getValue().until) && _wanted.containsKey(entry.getValue().item))
			{
				return false;
			}
			_rest.put(entry.getKey(), now + REST);
			return true;
		});
		return !_jobs.containsKey(name) && !_rest.containsKey(name) && (now >= _hired.getOrDefault(item, 0L)) && (diggers(item) < limit(_wanted.getOrDefault(item, 0.0))) && (_jobs.size() < Math.max(2, world * WORLD_SHARE));
	}

	/**
	 * @param luck от 0 до 1: сколько проработает
	 */
	synchronized boolean hire(String name, int item, int world, double luck, long now)
	{
		if (!open(name, item, world, now))
		{
			return false;
		}
		_jobs.put(name, new Job(item, now + SPELL_MIN + Math.round((SPELL_MAX - SPELL_MIN) * luck)));
		_hired.put(item, now + HIRE_GAP);
		return true;
	}

	synchronized int diggers(int item)
	{
		return (int) _jobs.values().stream().filter(job -> job.item == item).count();
	}

	synchronized int diggers()
	{
		return _jobs.size();
	}

	/**
	 * Выгодно ли место добытчику.
	 * @param income сколько стоит обычная добыча с моба на этом месте
	 * @param bonus сколько даёт нужное сырьё с моба по цене скупки
	 * @param usual сколько даёт с моба среднее из подходящих мест
	 */
	static boolean pays(double income, double bonus, double usual)
	{
		return (bonus > 0) && ((income + bonus) >= (usual * 0.6));
	}

	// ---------- Файл ----------

	synchronized List<String> save()
	{
		final List<String> lines = new ArrayList<>();
		for (Good good : _goods.values())
		{
			lines.add(good.item + ";" + good.index + ";" + good.scarce + ";" + good.since + ";" + good.mined + ";" + good.traded);
		}
		return lines;
	}

	/** @return сколько строк не разобрано */
	synchronized int load(List<String> lines)
	{
		int broken = 0;
		for (String line : lines)
		{
			try
			{
				final String[] fields = line.split(";");
				final Good good = new Good(Integer.parseInt(fields[0]));
				good.index = number(fields[1], 1);
				good.scarce = Boolean.parseBoolean(fields[2]);
				good.since = Long.parseLong(fields[3]);
				good.mined = number(fields[4], 1e9);
				good.traded = number(fields[5], 1e9);
				_goods.put(good.item, good);
			}
			catch (RuntimeException e)
			{
				broken++;
			}
		}
		return broken;
	}

	private static double number(String text, double max)
	{
		final double value = Double.parseDouble(text);
		if (!(value >= 0) || (value > max))
		{
			throw new NumberFormatException(text);
		}
		return value;
	}
}
