// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Караван ({@link PhantomCaravan}, docs/PHANTOMS.md, 4.241): дорога, цены, доли охраны и грабителей. Мира и базы не касается. */
final class PhantomCaravanModel
{
	enum Side
	{
		GUARD,
		ROBBER
	}

	/** Чем кончился путь. */
	enum End
	{
		ARRIVED,
		/** Возницу убили грабители. */
		ROBBED,
		/** Возницу убили мобы или посторонний. */
		LOST,
		/** Не собрались, застряли, началась осада, выключили: груз — вкладчикам. */
		BACK
	}

	/**
	 * Дорога между городами, проверенная геодатой (tools/caravan_roads.py).
	 * @param level с какого уровня берут в охрану
	 * @param points {x, y, z}; первая — у города отправления, последняя — у города прибытия
	 */
	record Road(String from, String to, int level, int[][] points)
	{
		String name()
		{
			return from + ">" + to;
		}

		double length()
		{
			return passed(points.length - 1);
		}

		/** @return сколько от начала до точки с этим номером */
		double passed(int index)
		{
			double length = 0;
			for (int i = 1; i <= index; i++)
			{
				length += step(i);
			}
			return length;
		}

		private double step(int i)
		{
			return Math.hypot(points[i][0] - points[i - 1][0], points[i][1] - points[i - 1][1]);
		}

		/** @return место на дороге на таком расстоянии от начала */
		int[] place(double at)
		{
			double left = Math.max(0, at);
			for (int i = 1; i < points.length; i++)
			{
				final double step = step(i);
				if (left <= step)
				{
					final double part = step == 0 ? 0 : left / step;
					return new int[]
					{
						(int) Math.round(points[i - 1][0] + ((points[i][0] - points[i - 1][0]) * part)),
						(int) Math.round(points[i - 1][1] + ((points[i][1] - points[i - 1][1]) * part)),
						(int) Math.round(points[i - 1][2] + ((points[i][2] - points[i - 1][2]) * part))
					};
				}
				left -= step;
			}
			return points[points.length - 1];
		}
	}

	/**
	 * Участник расчёта.
	 * @param live живой: ему больше обычного кача не платят
	 * @param seconds сколько шёл рядом с возницей
	 * @param cap предел награды в аденах, 0 — ничего
	 */
	record Man(int who, String name, boolean live, long seconds, long cap)
	{
	}

	/** Ближе стольких к вознице — охраняет. */
	static final int NEAR = 1500;
	/** Засады — не у самых ворот. */
	private static final double GATES = 0.12;

	private PhantomCaravanModel()
	{
	}

	/** Где по дороге засады: по одной на равный кусок пути, внутри куска — где выпадет. */
	static List<Double> ambushes(double length, int count, Random random)
	{
		final List<Double> places = new ArrayList<>();
		final double from = length * GATES;
		final double piece = (length * (1 - (GATES * 2))) / Math.max(1, count);
		for (int i = 0; i < count; i++)
		{
			places.add(from + (piece * (i + 0.2 + (random.nextDouble() * 0.6))));
		}
		return places;
	}

	// ---------- Цены ----------

	/** Почём берут у пешки: дороже NPC, дешевле рынка. */
	static long buyPrice(long reference)
	{
		return Math.max((reference / 2) + 1, Math.round(reference * 0.8));
	}

	/**
	 * Почём продают в городе прибытия: рыночная цена с дефицитом, но не дороже, чем потом дадут по заказу, — иначе покупателю незачем.
	 * @param offer сколько за штуку дают по заказам; 0 — заказов нет
	 */
	static long sellPrice(long market, long offer)
	{
		return offer > 0 ? Math.min(market, offer) : market;
	}

	/** Сколько штук взять: есть у продавца, нужно миру, по карману вкладчику. */
	static long count(long stack, long wanted, long price, long budget)
	{
		return price <= 0 ? 0 : Math.max(0, Math.min(Math.min(stack, wanted), budget / price));
	}

	// ---------- Награда ----------

	/** Предел живому: столько обычных мобов его уровня в минуту, пока шёл рядом. Тот же расчёт, что у арены выживания (4.235). */
	static long cap(long mobAdena, long seconds, double perMinute)
	{
		return Math.max(0, (long) ((mobAdena * perMinute * seconds) / 60));
	}

	/** Шёл рядом не меньше половины пути. */
	static boolean earned(long seconds, long trip)
	{
		return (seconds > 0) && ((seconds * 2) >= trip);
	}

	/**
	 * Плата охране с одной проданной партии: доля прибыли по времени в пути, живым — не выше остатка их предела. Чего не выдали, остаётся вкладчику.
	 * @param profit выручка минус закупка; убыток — платить нечего
	 * @param got уже получили за прошлые партии
	 * @return кому сколько, без нулей
	 */
	static Map<Integer, Long> pay(long profit, int percent, List<Man> guards, Map<Integer, Long> got)
	{
		final Map<Integer, Long> pay = new LinkedHashMap<>();
		final long pool = profit <= 0 ? 0 : (profit * percent) / 100;
		final long total = guards.stream().mapToLong(Man::seconds).sum();
		if ((pool <= 0) || (total <= 0))
		{
			return pay;
		}
		for (Man man : guards)
		{
			long share = (pool * man.seconds()) / total;
			if (man.live())
			{
				share = Math.min(share, man.cap() - got.getOrDefault(man.who(), 0L));
			}
			if (share > 0)
			{
				pay.put(man.who(), share);
			}
		}
		return pay;
	}

	/**
	 * Добыча с одной партии: поровну, живым — не дороже остатка их предела, лишнее — пешкам. Остальное пропало.
	 * @param price почём брали штуку
	 * @param taken сколько каждый уже унёс, в аденах; дополняется
	 */
	static Map<Integer, Long> loot(long amount, int percent, long price, List<Man> robbers, Map<Integer, Long> taken)
	{
		final Map<Integer, Long> loot = new LinkedHashMap<>();
		long left = (amount * percent) / 100;
		int people = robbers.size();
		final List<Man> order = new ArrayList<>(robbers);
		order.sort((a, b) -> Boolean.compare(b.live(), a.live()));
		for (Man man : order)
		{
			long share = (left + people) - 1;
			share /= people--;
			if (man.live())
			{
				share = Math.min(share, Math.max(0, man.cap() - taken.getOrDefault(man.who(), 0L)) / Math.max(1, price));
			}
			if (share > 0)
			{
				loot.put(man.who(), share);
				taken.merge(man.who(), share * Math.max(1, price), Long::sum);
				left -= share;
			}
		}
		return loot;
	}

	// ---------- Ход ----------

	/** Возница ждёт отставших и раненых, но не вечно. */
	static boolean goes(boolean foes, boolean waits, long waited, long patience)
	{
		return !foes && (!waits || (waited >= patience));
	}

	/** Сколько мобов в засаде: по охраннику на моба и ещё один. */
	static int gang(int guards)
	{
		return Math.max(3, Math.min(8, guards + 1));
	}

	/** Дольше дорога не длится: шагом по {@code 60} в секунду и четверть часа на бои. */
	static long limit(double length)
	{
		return (long) ((length / 60) * 1000) + 900000;
	}

	// ---------- Слова ----------

	/** Город по-русски: откуда и куда. */
	static String town(String name, boolean from, boolean en)
	{
		final String plain = name.replace(" Castle Town", "").replace("Town of ", "");
		if (en)
		{
			return plain;
		}
		return switch (plain)
		{
			case "Oren" -> from ? "Орена" : "Орен";
			case "Giran" -> from ? "Гирана" : "Гиран";
			case "Dion" -> from ? "Диона" : "Дион";
			case "Gludio" -> "Глудио";
			default -> plain;
		};
	}
}
