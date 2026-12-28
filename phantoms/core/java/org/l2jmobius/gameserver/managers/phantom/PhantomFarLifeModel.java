// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * L2Hub, HunterFarLife (раздел 4.202): расчёты упрощённой охоты вдали от игроков. Без сервера: темп по замерам, риск смерти, расход на убийство, итоги и сравнение двух режимов.
 */
final class PhantomFarLifeModel
{
	/** Вошли в упрощённый режим, когда ближайший живой не ближе этого; назад в полный — ближе {@link #LIVE_EXIT}. Клиент видит до ~4000. */
	static final int LIVE_ENTER = 10000;
	static final int LIVE_EXIT = 8000;
	/** Чужой персонаж рядом: спот делят, там мобов отжимают, ссорятся и знакомятся — только полный режим. «Отжал моба» считается на 1200. */
	static final int NEIGHBOUR_ENTER = 1500;
	static final int NEIGHBOUR_EXIT = 1200;
	/** Столько вокруг должно быть пусто подряд. */
	static final long QUIET = 120000;
	/** Замер полной охоты: не короче этого, а при редких убийствах — до {@link #MEASURE_SLOW}. */
	static final long MEASURE = 10 * 60000L;
	static final long MEASURE_SLOW = 30 * 60000L;
	static final int ENOUGH_KILLS = 15;
	static final int FEW_KILLS = 3;
	/** Столько упрощённо подряд, потом снова замер. */
	static final long FAR_MAX = 60 * 60000L;
	/** Больше этого между тиками не считается: сервер стоял. */
	static final long MAX_STEP = 10000;
	/** Сколько убийств может ждать моба. */
	static final int MAX_OWED = 3;
	/** Столько спокойных часов полной охоты нужно всему миру, чтобы знать, как часто охотники гибнут. */
	static final double RISK_HOURS = 2;
	/** Вес общей частоты смертей против частоты этого спота, часов. */
	static final double RISK_PRIOR = 3;
	static final int SUPPLIES = 4;

	private PhantomFarLifeModel()
	{
	}

	/** Сколько раз случилось событие, в среднем {@code mean} за шаг: без остатка в памяти, поэтому на переходах ничего не теряется и не удваивается. */
	static int poisson(double mean, Random random)
	{
		if (!(mean > 0))
		{
			return 0;
		}
		final double limit = Math.exp(-Math.min(mean, 20));
		double product = random.nextDouble();
		int count = 0;
		while (product > limit)
		{
			product *= random.nextDouble();
			count++;
		}
		return count;
	}

	/** Дробное количество целым числом, в среднем столько же. */
	static long round(double amount, Random random)
	{
		if (!(amount > 0))
		{
			return 0;
		}
		final long whole = (long) amount;
		return whole + (random.nextDouble() < (amount - whole) ? 1 : 0);
	}

	static double perHour(double amount, long ms)
	{
		return ms <= 0 ? 0 : (amount * 3600000.0) / ms;
	}

	/** Замер полной охоты одного охотника на одном месте. */
	static final class Meter
	{
		private String place = "";
		/** Всё, что помним (старое — вполовину), и только последний замер. */
		private double ms;
		private double kills;
		private final double[] used = new double[SUPPLIES];
		private long freshMs;
		private int freshKills;

		/** Спот, состав пати или оружие другие — темп другой. */
		void at(String where)
		{
			if (!place.equals(where))
			{
				place = where;
				ms = 0;
				kills = 0;
				Arrays.fill(used, 0);
				freshMs = 0;
				freshKills = 0;
			}
		}

		void add(long time, int killed, long[] spent)
		{
			ms += time;
			kills += killed;
			freshMs += time;
			freshKills += killed;
			for (int i = 0; i < SUPPLIES; i++)
			{
				used[i] += Math.max(0, spent[i]);
			}
		}

		/** Снова в полном режиме для замера: прежнее весит вдвое меньше. */
		void again()
		{
			ms /= 2;
			kills /= 2;
			for (int i = 0; i < SUPPLIES; i++)
			{
				used[i] /= 2;
			}
			freshMs = 0;
			freshKills = 0;
		}

		/** Срок замера от числа убийств почти не зависит: иначе удачливые входили бы раньше и темп выходил бы завышен. */
		boolean ready()
		{
			return (freshKills >= FEW_KILLS) && (freshMs >= (freshKills >= ENOUGH_KILLS ? MEASURE : MEASURE_SLOW));
		}

		double killsPerMs()
		{
			return ms <= 0 ? 0 : kills / ms;
		}

		/** Расход на одно убийство. */
		double perKill(int supply)
		{
			return kills <= 0 ? 0 : used[supply] / kills;
		}
	}

	/** Как часто охотники гибнут в полном режиме, когда рядом ни живых, ни чужих: по спотам и в целом. */
	static final class Risk
	{
		private final Map<String, double[]> places = new HashMap<>();
		private double hours;
		private double deaths;

		synchronized void lived(String place, long ms)
		{
			hours += ms / 3600000.0;
			places.computeIfAbsent(place, key -> new double[2])[0] += ms / 3600000.0;
		}

		synchronized void died(String place)
		{
			deaths++;
			places.computeIfAbsent(place, key -> new double[2])[1]++;
		}

		synchronized boolean known()
		{
			return hours >= RISK_HOURS;
		}

		/** @return смертей в час на этом месте: свои наблюдения, а мало их — ближе к общим */
		synchronized double perHour(String place)
		{
			final double all = hours <= 0 ? 0 : deaths / hours;
			final double[] own = places.get(place);
			return own == null ? all : (own[1] + (all * RISK_PRIOR)) / (own[0] + RISK_PRIOR);
		}

		static double chance(double perHour, long ms)
		{
			return 1 - Math.exp((-Math.max(0, perHour) * ms) / 3600000.0);
		}
	}

	/** Итог за время охоты: у режима, у отрезка одного охотника. */
	static final class Totals
	{
		long ms;
		long kills;
		long deaths;
		double exp;
		double sp;
		double adena;
		double loot;
		double spent;

		synchronized void add(long time, int killed, double exp, double sp, double adena, double loot, double spent)
		{
			ms += time;
			kills += killed;
			this.exp += exp;
			this.sp += sp;
			this.adena += adena;
			this.loot += loot;
			this.spent += spent;
		}

		synchronized void died()
		{
			deaths++;
		}

		synchronized Totals copy()
		{
			final Totals copy = new Totals();
			copy.ms = ms;
			copy.kills = kills;
			copy.deaths = deaths;
			copy.exp = exp;
			copy.sp = sp;
			copy.adena = adena;
			copy.loot = loot;
			copy.spent = spent;
			return copy;
		}

		Totals since(Totals before)
		{
			final Totals change = copy();
			change.ms -= before.ms;
			change.kills -= before.kills;
			change.deaths -= before.deaths;
			change.exp -= before.exp;
			change.sp -= before.sp;
			change.adena -= before.adena;
			change.loot -= before.loot;
			change.spent -= before.spent;
			return change;
		}

		double[] rates()
		{
			return new double[]
			{
				perHour(kills, ms),
				perHour(exp, ms),
				perHour(adena, ms),
				perHour(loot, ms),
				perHour(spent, ms)
			};
		}
	}

	/** Пары «упрощённо — полностью» одного и того же охотника на одном месте. */
	static final class Comparison
	{
		static final String[] NAMES =
		{
			"kills",
			"exp",
			"adena",
			"loot",
			"supplies"
		};
		/** Дроп вещей редкий и дорогой, расход у многих нулевой: их показываем, но не судим. */
		static final int JUDGED = 3;
		private int pairs;
		private final double[] far = new double[NAMES.length];
		private final double[] full = new double[NAMES.length];
		private final double[] farSquare = new double[NAMES.length];
		private final double[] fullSquare = new double[NAMES.length];
		private final double[] both = new double[NAMES.length];

		void add(Totals farTime, Totals fullTime)
		{
			final double[] a = farTime.rates();
			final double[] b = fullTime.rates();
			pairs++;
			for (int i = 0; i < NAMES.length; i++)
			{
				far[i] += a[i];
				full[i] += b[i];
				farSquare[i] += a[i] * a[i];
				fullSquare[i] += b[i] * b[i];
				both[i] += a[i] * b[i];
			}
		}

		int pairs()
		{
			return pairs;
		}

		double far(int i)
		{
			return pairs == 0 ? 0 : far[i] / pairs;
		}

		double full(int i)
		{
			return pairs == 0 ? 0 : full[i] / pairs;
		}

		/** @return во сколько раз упрощённый даёт больше полного */
		double ratio(int i)
		{
			return full[i] <= 0 ? Double.NaN : far[i] / full[i];
		}

		/** @return две стандартные ошибки отношения */
		double error(int i)
		{
			if ((pairs < 2) || (full[i] <= 0))
			{
				return Double.NaN;
			}
			final double r = ratio(i);
			final double squares = farSquare[i] - (2 * r * both[i]) + (r * r * fullSquare[i]);
			return (2 * Math.sqrt((Math.max(0, squares) / (pairs - 1)) * pairs)) / full[i];
		}

		/** @return {@code true} — разницы сверх допуска не видно, {@code false} — режим искажает, {@code null} — точности мало */
		Boolean same(int i, double tolerance)
		{
			final double r = ratio(i);
			final double error = error(i);
			if (Double.isNaN(r) || Double.isNaN(error))
			{
				return null;
			}
			if ((Math.abs(r - 1) - error) > tolerance)
			{
				return false;
			}
			return (Math.abs(r - 1) + error) <= (tolerance * 2) ? true : null;
		}
	}

	/** Сколько длился тик: среднее, p95 и худший за период. */
	static final class Ticks
	{
		private final long[] times = new long[4096];
		private int count;

		void add(long nanos)
		{
			times[count++ % times.length] = nanos;
		}

		/** @return {число, среднее, p95, худший}, мс; после чтения — с нуля */
		long[] take()
		{
			final int size = Math.min(count, times.length);
			final long[] sorted = Arrays.copyOf(times, size);
			Arrays.sort(sorted);
			long total = 0;
			for (long time : sorted)
			{
				total += time;
			}
			count = 0;
			return size == 0 ? new long[4] : new long[]
			{
				size,
				total / size / 1000000,
				sorted[Math.min(size - 1, (int) (size * 0.95))] / 1000000,
				sorted[size - 1] / 1000000
			};
		}
	}
}
