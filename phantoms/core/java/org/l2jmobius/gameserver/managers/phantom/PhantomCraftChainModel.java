// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L2Hub: расчёты производства на заказ без сервера ({@link PhantomCraftChain}): что можно заказать, почём сырьё, кто берётся, что делать с заказом дальше.
 */
final class PhantomCraftChainModel
{
	/** За сырьё сдатчику платят от этой доли потолка в начале срока до всего потолка к его середине. */
	static final double FIRST_OFFER = 0.75;
	/** Надбавка к цене торговца: столько получает тот, кто сбегал в магазин за недостающим. */
	static final double ERRAND = 1.03;
	/** Бегать в магазин начинают после этой доли срока: сначала сырьё могут принести добытчики. */
	static final double ERRAND_AFTER = 0.25;
	/** Насколько дефицит удлиняет срок и поднимает цену сырья, которого нет у торговцев. */
	static final double SCARCE_TERM = 1.0;
	static final double SCARCE_PRICE = 0.5;
	/** Мастер ведёт столько заказов сразу. */
	static final int MAKER_LOAD = 2;
	/** Всё собрано, а мастер не появляется столько — заказ переходит другому. */
	static final long MAKER_WAIT = 2 * 3600000L;
	/** Всё собрано к самому сроку: столько ещё ждём мастера. */
	static final long LATE = 3 * 3600000L;

	/** Строка настройки: рецепт, распечатка у кузнеца и во что распечатывают — тяжёлое, лёгкое, мантия. */
	record Plan(int recipe, long unseal, List<Integer> variants)
	{
		/** @return что наденет заказчик в доспехе такого вида (0 тяжёлый, 1 лёгкий, 2 мантия); распечатки нет — сама вещь */
		int variant(int kind, int product)
		{
			return variants.isEmpty() ? product : variants.get(Math.min(kind, variants.size() - 1));
		}
	}

	/** Сколько нужно и сколько самое большее платят за штуку. */
	record Need(long count, long top)
	{
	}

	enum Step
	{
		/** Собирают сырьё. */
		GATHER,
		/** Всё собрано, ждёт мастера. */
		CRAFT,
		/** Срок вышел: вернуть заказчику сырьё и остаток. */
		RETURN
	}

	private PhantomCraftChainModel()
	{
	}

	/**
	 * @param text «рецепт» или «рецепт:цена распечатки:тяжёлое/лёгкое/мантия», через запятую
	 * @param wrong сюда — что не разобрано
	 */
	static Map<Integer, Plan> plans(String text, List<String> wrong)
	{
		final Map<Integer, Plan> plans = new LinkedHashMap<>();
		for (String part : text.split("[,;]"))
		{
			final String line = part.strip();
			if (line.isEmpty())
			{
				continue;
			}
			try
			{
				final String[] fields = line.split(":");
				final List<Integer> variants = new ArrayList<>();
				if (fields.length == 3)
				{
					for (String id : fields[2].split("/"))
					{
						variants.add(Integer.parseInt(id.strip()));
					}
				}
				final int recipe = Integer.parseInt(fields[0].strip());
				final long unseal = fields.length == 3 ? Long.parseLong(fields[1].strip()) : 0;
				if (((fields.length != 1) && (fields.length != 3)) || (recipe <= 0) || (unseal < 0) || variants.stream().anyMatch(id -> id <= 0))
				{
					throw new NumberFormatException();
				}
				plans.put(recipe, new Plan(recipe, unseal, List.copyOf(variants)));
			}
			catch (NumberFormatException e)
			{
				wrong.add(line);
			}
		}
		return plans;
	}

	/** Состав заказа одной строкой для базы: «вещь:сколько:потолок». Заказ живёт по нему, даже если датапак или цены сменились. */
	static String pack(Map<Integer, Need> needs)
	{
		final StringBuilder sb = new StringBuilder();
		needs.forEach((item, need) -> sb.append(sb.length() > 0 ? ";" : "").append(item).append(':').append(need.count).append(':').append(need.top));
		return sb.toString();
	}

	static Map<Integer, Need> unpack(String text)
	{
		final Map<Integer, Need> needs = new LinkedHashMap<>();
		for (String part : text.split(";"))
		{
			final String[] fields = part.split(":");
			needs.put(Integer.parseInt(fields[0]), new Need(Long.parseLong(fields[1]), Long.parseLong(fields[2])));
		}
		return needs;
	}

	/**
	 * Потолок цены за штуку сырья.
	 * @param shop почём у торговца; 0 — не продаёт никто
	 * @param reference цена предмета
	 * @param scarcity дефицит от 0 до 1; того, что продаёт торговец, не касается
	 */
	static long top(long shop, long reference, double scarcity)
	{
		return (long) Math.ceil((shop > 0 ? shop : Math.max(1, reference) * (1 + (SCARCE_PRICE * scarcity))) * ERRAND);
	}

	/**
	 * Заказывать ли, а не купить готовое.
	 * @param total сырьё по потолку, работа и распечатка
	 * @param shop цена готовой вещи; 0 — за адену её не продают
	 * @param overpay сколько можно переплатить против магазина, %
	 */
	static boolean worth(long total, long shop, int overpay)
	{
		return (shop <= 0) || ((total * 100) <= (shop * (100 + overpay)));
	}

	static long cost(Map<Integer, Need> needs)
	{
		long sum = 0;
		for (Need need : needs.values())
		{
			sum = Math.addExact(sum, Math.multiplyExact(need.count, need.top));
		}
		return sum;
	}

	/** Срок заказа. */
	static long term(int hours, double scarcity)
	{
		return Math.round(hours * 3600000.0 * (1 + (SCARCE_TERM * scarcity)));
	}

	/** Почём берут штуку сейчас: чем ближе срок, тем дороже. */
	static long offer(long top, long created, long expires, long now)
	{
		final double part = Math.max(0, Math.min(1, (2.0 * (now - created)) / Math.max(1, expires - created)));
		return Math.max(1, Math.min(top, Math.round(top * (FIRST_OFFER + ((1 - FIRST_OFFER) * part)))));
	}

	static boolean errands(long created, long expires, long now)
	{
		return (now - created) >= ((expires - created) * ERRAND_AFTER);
	}

	/**
	 * Берётся ли мастер.
	 * @param load сколько заказов он уже ведёт
	 * @param scarcity дефицит самого редкого из недостающего сырья
	 * @param cautious осторожный
	 * @param reckless рисковый
	 */
	static boolean takes(int load, double scarcity, boolean cautious, boolean reckless)
	{
		return (load < MAKER_LOAD) && (scarcity <= (cautious ? 0.4 : reckless ? 0.95 : 0.7));
	}

	/**
	 * @param full всё сырьё в резерве
	 */
	static Step step(boolean full, long expires, long now)
	{
		if (now >= (full ? expires + LATE : expires))
		{
			return Step.RETURN;
		}
		return full ? Step.CRAFT : Step.GATHER;
	}
}
