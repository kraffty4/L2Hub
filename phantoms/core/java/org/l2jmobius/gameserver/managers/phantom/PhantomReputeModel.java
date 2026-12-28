// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * L2Hub: доброе имя мастеров и торговцев (docs/PHANTOMS.md, раздел 4.200; мост — {@link PhantomRepute}). Без сервера и часов: время, имена и ключи людей передают снаружи.
 * <p>
 * У каждого исполнителя — мнения его заказчиков. Мнение складывается из исходов ({@link Outcome}) и цены, со временем забывается (вдвое за {@value #HALF_LIFE_DAYS} дней).
 * Оценка — среднее по разным заказчикам вместе с {@value #PRIOR} нейтральными голосами: один заказчик весит не больше одного голоса, сколько бы сделок ни сделал,
 * а новичок без истории стоит посередине, а не внизу.
 * <p>
 * Перепродажа туда-обратно имени не делает: у пары людей считается только новый прирост чистого потока денег. Купил, продал назад и купил снова — это одна сделка.
 */
final class PhantomReputeModel
{
	/** Чем занят исполнитель. Имя у каждого дела своё. */
	enum Kind
	{
		/** Работа на заказ. */
		CRAFT,
		/** Личная лавка. */
		TRADE,
		/** Услуги и поручения. */
		SERVICE
	}

	/** Чем кончилось дело. */
	enum Outcome
	{
		/** Сделано и в срок; дальше решает цена. */
		DONE(1),
		/** Сделано с опозданием или исполнителя не дождались. */
		LATE(0.35),
		/** Плату или вещь пришлось вернуть. */
		RETURNED(0.25),
		/** Не сделано по вине исполнителя. */
		FAILED(0),
		/** Не сложилось из-за заказчика: на имени исполнителя не отражается. */
		CUSTOMER(-1);

		final double quality;

		Outcome(double quality)
		{
			this.quality = quality;
		}
	}

	static final double HALF_LIFE_DAYS = 14;
	private static final double DAY = 86400000;
	/** Нейтральных голосов и сколько каждый из них ставит. */
	static final double PRIOR = 3;
	static final double NEUTRAL = 0.6;
	/** Сделка торговца дешевле этого имени не делает. */
	static final long MIN_DEAL = 1000;
	/** Мнение легче этого забыто. */
	private static final double FORGOTTEN = 0.05;
	static final int MAX_WORKERS = 300;
	static final int MAX_CUSTOMERS = 16;
	static final int MAX_PAIRS = 1500;
	/** Больше стольких сделок сразу мнение не помнит: иначе старый постоянный заказчик не заметил бы, что мастер испортился. */
	private static final double MEMORY = 3;
	/** Свой опыт хуже этого — больше не пойдёт, пока не забудется. */
	static final double BAD = 0.4;

	/** Мнение одного заказчика. */
	private static final class Opinion
	{
		double good;
		double bad;
		long at;
		int done;
		int broken;

		double weight(long now)
		{
			return (good + bad) * fade(at, now);
		}

		double quality()
		{
			return good / (good + bad);
		}

		void add(double quality, long now)
		{
			final double fade = fade(at, now);
			good = (good * fade) + quality;
			bad = (bad * fade) + (1 - quality);
			at = Math.max(at, now);
			final double extra = (good + bad) / MEMORY;
			if (extra > 1)
			{
				good /= extra;
				bad /= extra;
			}
		}
	}

	private static final class Worker
	{
		final Kind kind;
		final int id;
		String name;
		final Map<Long, Opinion> opinions = new HashMap<>();

		Worker(Kind kind, int id, String name)
		{
			this.kind = kind;
			this.id = id;
			this.name = name;
		}

		double voices(long now)
		{
			double sum = 0;
			for (Opinion opinion : opinions.values())
			{
				sum += Math.min(1, opinion.weight(now));
			}
			return sum;
		}
	}

	/** Сколько денег прошло между двумя людьми: чистый поток от меньшего ключа к большему и наибольшее, до чего он доходил. */
	private static final class Flow
	{
		long net;
		long peak;
		long at;
	}

	private record Pair(long a, long b)
	{
	}

	/**
	 * Что известно об исполнителе.
	 * @param score оценка, 0–1; без истории — {@value #NEUTRAL}
	 * @param people сколько разных заказчиков о нём помнят
	 * @param done сколько сделок удалось
	 * @param broken сколько сорвано или просрочено
	 */
	record Standing(String name, double score, int people, int done, int broken)
	{
		boolean fresh()
		{
			return people == 0;
		}
	}

	private final Map<String, Worker> _workers = new HashMap<>();
	private final Map<Pair, Flow> _flows = new HashMap<>();

	private static double fade(long at, long now)
	{
		return Math.pow(0.5, Math.max(0, now - at) / (HALF_LIFE_DAYS * DAY));
	}

	private static String key(Kind kind, int id)
	{
		return kind + ":" + id;
	}

	/**
	 * Чем считать дело, у которого был срок.
	 * @param ready когда исполнитель закончил; 0 — не закончил
	 * @param due срок
	 * @param met заказчик пришёл и сделал своё (принёс материалы, забрал работу)
	 * @return сделанное в срок — {@link Outcome#DONE}, даже если за ним не пришли; не сделанное из-за заказчика — {@link Outcome#CUSTOMER}
	 */
	static Outcome judge(long ready, long due, boolean met)
	{
		if (ready > 0)
		{
			return ready <= due ? Outcome.DONE : met ? Outcome.LATE : Outcome.CUSTOMER;
		}
		return met ? Outcome.FAILED : Outcome.CUSTOMER;
	}

	/**
	 * Как цена нравится заказчику.
	 * @param paid сколько заплатил
	 * @param usual сколько это стоит обычно; 0 — неизвестно
	 * @return 1 за обычную цену и дешевле, вдвое дороже обычного и больше — 0,35
	 */
	static double value(long paid, long usual)
	{
		return usual <= 0 ? 0.8 : Math.max(0.35, Math.min(1, 1 - (0.65 * (((double) paid / usual) - 1))));
	}

	/**
	 * Дело закончено.
	 * @param worker исполнитель (objectId героя)
	 * @param self кто он как человек: себе оценок не ставят
	 * @param customer заказчик-человек
	 * @param quality насколько доволен ценой ({@link #value}); важно только у {@link Outcome#DONE}
	 * @return имя исполнителя изменилось
	 */
	synchronized boolean report(Kind kind, int worker, String name, long self, long customer, Outcome outcome, double quality, long now)
	{
		if ((outcome == Outcome.CUSTOMER) || (self == customer))
		{
			return false;
		}
		final Worker w = _workers.computeIfAbsent(key(kind, worker), k -> new Worker(kind, worker, name));
		if (!name.isEmpty())
		{
			w.name = name;
		}
		final Opinion opinion = w.opinions.computeIfAbsent(customer, k -> new Opinion());
		opinion.add(outcome == Outcome.DONE ? quality : outcome.quality, now);
		if (outcome == Outcome.DONE)
		{
			opinion.done++;
		}
		else
		{
			opinion.broken++;
		}
		trim(w, now);
		return true;
	}

	/**
	 * Деньги прошли между двумя людьми в лавке.
	 * @param from кто заплатил
	 * @param to кому
	 * @return сделка новая, а не возврат прежней и не её повтор: можно ставить оценку
	 */
	synchronized boolean flow(long from, long to, long adena, long now)
	{
		if ((adena <= 0) || (from == to))
		{
			return false;
		}
		final Flow flow = _flows.computeIfAbsent(new Pair(Math.min(from, to), Math.max(from, to)), k -> new Flow());
		if ((now - flow.at) > (HALF_LIFE_DAYS * 4 * DAY))
		{
			flow.net = 0;
			flow.peak = 0;
		}
		flow.net += from < to ? adena : -adena;
		flow.at = now;
		final boolean fresh = (Math.abs(flow.net) - flow.peak) >= MIN_DEAL;
		if (fresh)
		{
			flow.peak = Math.abs(flow.net);
		}
		if (_flows.size() > MAX_PAIRS)
		{
			_flows.remove(_flows.entrySet().stream().min(Comparator.comparingLong(e -> e.getValue().at)).orElseThrow().getKey());
		}
		return fresh;
	}

	private void trim(Worker worker, long now)
	{
		worker.opinions.values().removeIf(opinion -> opinion.weight(now) < FORGOTTEN);
		if (worker.opinions.size() > MAX_CUSTOMERS)
		{
			worker.opinions.remove(worker.opinions.entrySet().stream().min(Comparator.comparingDouble(e -> e.getValue().weight(now))).orElseThrow().getKey());
		}
		if (_workers.size() > MAX_WORKERS)
		{
			_workers.remove(_workers.entrySet().stream().filter(e -> e.getValue() != worker).min(Comparator.comparingDouble(e -> e.getValue().voices(now))).orElseThrow().getKey());
		}
	}

	/** Забыть старое целиком: раз в сохранение. */
	synchronized void forget(long now)
	{
		for (Worker worker : _workers.values())
		{
			worker.opinions.values().removeIf(opinion -> opinion.weight(now) < FORGOTTEN);
		}
		_workers.values().removeIf(worker -> worker.opinions.isEmpty());
		_flows.values().removeIf(flow -> (now - flow.at) > (HALF_LIFE_DAYS * 4 * DAY));
	}

	synchronized Standing standing(Kind kind, int id, long now)
	{
		final Worker worker = _workers.get(key(kind, id));
		double votes = PRIOR;
		double sum = PRIOR * NEUTRAL;
		int people = 0;
		int done = 0;
		int broken = 0;
		if (worker != null)
		{
			for (Opinion opinion : worker.opinions.values())
			{
				final double weight = opinion.weight(now);
				if (weight < FORGOTTEN)
				{
					continue;
				}
				final double vote = Math.min(1, weight);
				votes += vote;
				sum += vote * opinion.quality();
				people++;
				done += opinion.done;
				broken += opinion.broken;
			}
		}
		return new Standing(worker == null ? "" : worker.name, sum / votes, people, done, broken);
	}

	/**
	 * Насколько этот заказчик доверяет исполнителю: свой опыт весит столько же, сколько общая молва.
	 * @return 0–1
	 */
	synchronized double trust(Kind kind, int id, long customer, long now)
	{
		final double score = standing(kind, id, now).score();
		final Double own = own(kind, id, customer, now);
		return own == null ? score : (score + own) / 2;
	}

	/** @return свой опыт заказчика, 0–1, или {@code null}, если не было или забылся */
	synchronized Double own(Kind kind, int id, long customer, long now)
	{
		final Worker worker = _workers.get(key(kind, id));
		final Opinion opinion = worker == null ? null : worker.opinions.get(customer);
		return (opinion == null) || (opinion.weight(now) < 0.25) ? null : opinion.quality();
	}

	// ---------- Файл ----------

	/** Строка на исполнителя и на пару людей. Названы только исполнители; заказчики — ключами. */
	synchronized List<String> save()
	{
		final List<String> lines = new ArrayList<>();
		for (Worker worker : _workers.values())
		{
			final StringBuilder sb = new StringBuilder("W|").append(worker.kind).append('|').append(worker.id).append('|').append(worker.name.replaceAll("[|\\s]", "")).append('|');
			for (Map.Entry<Long, Opinion> entry : worker.opinions.entrySet())
			{
				final Opinion o = entry.getValue();
				sb.append(String.format(Locale.ROOT, "%d,%.4f,%.4f,%d,%d,%d;", entry.getKey(), o.good, o.bad, o.at, o.done, o.broken));
			}
			lines.add(sb.toString());
		}
		_flows.forEach((pair, flow) -> lines.add("F|" + pair.a() + "|" + pair.b() + "|" + flow.net + "|" + flow.peak + "|" + flow.at));
		return lines;
	}

	/** @return сколько строк не разобрано: они пропущены, остальное прочитано */
	synchronized int load(List<String> lines)
	{
		_workers.clear();
		_flows.clear();
		int broken = 0;
		for (String line : lines)
		{
			try
			{
				final String[] parts = line.split("\\|", -1);
				if (parts[0].equals("W") && (_workers.size() < MAX_WORKERS))
				{
					final Worker worker = new Worker(Kind.valueOf(parts[1]), Integer.parseInt(parts[2]), parts[3]);
					for (String part : parts[4].split(";"))
					{
						if (part.isEmpty() || (worker.opinions.size() >= MAX_CUSTOMERS))
						{
							continue;
						}
						final String[] f = part.split(",");
						final Opinion o = new Opinion();
						o.good = Double.parseDouble(f[1]);
						o.bad = Double.parseDouble(f[2]);
						o.at = Long.parseLong(f[3]);
						o.done = Integer.parseInt(f[4]);
						o.broken = Integer.parseInt(f[5]);
						if (!(o.good >= 0) || !(o.bad >= 0) || !((o.good + o.bad) > 0) || Double.isInfinite(o.good + o.bad))
						{
							throw new IllegalArgumentException(part);
						}
						worker.opinions.put(Long.parseLong(f[0]), o);
					}
					_workers.put(key(worker.kind, worker.id), worker);
				}
				else if (parts[0].equals("F") && (_flows.size() < MAX_PAIRS))
				{
					final Flow flow = new Flow();
					flow.net = Long.parseLong(parts[3]);
					flow.peak = Long.parseLong(parts[4]);
					flow.at = Long.parseLong(parts[5]);
					_flows.put(new Pair(Long.parseLong(parts[1]), Long.parseLong(parts[2])), flow);
				}
			}
			catch (RuntimeException e)
			{
				broken++;
			}
		}
		return broken;
	}
}
