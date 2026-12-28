// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.regex.Pattern;

/** L2Hub: расчёт заказа пешки живому мастеру ({@link PhantomPlayerCrafter}), без сервера. */
final class PhantomPlayerCrafterModel
{
	/** Больше стольких обычных плат за работу пешка не даст. */
	private static final double HIGHEST = 2.2;
	/** Столько заказов ведёт один мастер. */
	static final int MAX_LOAD = 5;

	private static final Pattern MAKES = Pattern.compile("^(?:ну\\s+)?(?:(?:все\\s+)?готово|держи|крафчу|скрафтил[а]?|сделал[а]?|делаю|ready|done|crafting|crafted|here\\s+you\\s+go)(?:[\\s,.!].{0,40})?$", Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern OFFERS = Pattern.compile("^(?:(?:всем\\s+)?(?:с)?крафчу|крафтим|(?:принимаю|беру)\\s+заказы(?:\\s+на\\s+крафт)?|wts\\s+craft|crafting|i\\s+craft)(?:[\\s,.!].*)?$", Pattern.UNICODE_CHARACTER_CLASS);

	/**
	 * @param have сколько у заказчика есть своего
	 * @param shop почём недостающее у здешнего торговца; 0 — не продаёт
	 */
	record Part(int item, long count, long have, long shop, long reference)
	{
		long missing()
		{
			return Math.max(0, count - have);
		}
	}

	private PhantomPlayerCrafterModel()
	{
	}

	/** @return сколько аден уйдёт торговцу за недостающее; {@code -1} — чего-то здесь не продают */
	static long buy(List<Part> parts)
	{
		long sum = 0;
		for (Part part : parts)
		{
			if (part.missing() > 0)
			{
				if (part.shop <= 0)
				{
					return -1;
				}
				sum = Math.addExact(sum, Math.multiplyExact(part.missing(), part.shop));
			}
		}
		return sum;
	}

	/** Во что сырьё обходится заказчику: своё — столько, сколько за него дал бы торговец. */
	static long value(List<Part> parts)
	{
		long sum = Math.max(0, buy(parts));
		for (Part part : parts)
		{
			sum = Math.addExact(sum, Math.multiplyExact(Math.min(part.count, part.have), part.reference / 2));
		}
		return sum;
	}

	/**
	 * Самое большее, что заказчик отдаст за работу. Сгоревшее оплачивает он сам, поэтому при шансе ниже 100 % вещь должна обойтись дешевле.
	 * @param value во что обходится сырьё
	 * @param usual обычная плата
	 * @param chance шанс, %
	 * @param shop почём готовое в магазине; 0 — не продают
	 * @param overpay сколько можно переплатить против магазина, %
	 * @return 0 — заказывать незачем
	 */
	static long highest(long value, long usual, int chance, long shop, int overpay)
	{
		final long most = Math.round(usual * HIGHEST);
		return shop <= 0 ? most : Math.max(0, Math.min(most, (long) ((shop * ((100.0 + overpay) / 100) * chance) / 100) - value));
	}

	/** «Готово», «держи» — мастер делает заказ. */
	static boolean makes(String text)
	{
		return (text != null) && (text.length() <= 60) && !text.contains("?") && MAKES.matcher(clean(text)).matches();
	}

	/** «Крафчу, ресы ваши» в торговый чат — мастер принимает заказы. */
	static boolean offers(String text)
	{
		return (text != null) && (text.length() <= 120) && OFFERS.matcher(clean(text)).matches();
	}

	private static String clean(String text)
	{
		return text.strip().toLowerCase(java.util.Locale.ROOT).replace('ё', 'е').replaceFirst("^[!+]\\s*", "").replaceFirst("[!?.,)]+$", "").replaceAll("\\s+", " ");
	}
}