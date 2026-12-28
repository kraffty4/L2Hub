// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** L2Hub: заявка «куплю» без сервера ({@link PhantomRequests}): что сказано, какая вещь названа, отдаст ли пешка своё за такую цену. */
final class PhantomRequestModel
{
	/** Столько заявок открыто у одного человека. */
	static final int MAX_OPEN = 5;
	static final long MAX_COUNT = 1000000;
	/** Столько похожих вещей предлагаем, когда название не точное. */
	static final int MAX_ALIKE = 8;

	private static final Pattern SAID = Pattern.compile("^(?:хочу\\s+)?(?:(?:остав(?:лю|ить|ь)|созда(?:ть|й|м)|дам|leave|place|post)\\s+(?:a\\s+)?)?(?:заявк[ауи]|(?:buy\\s+)?request)(?:\\s*[:,-]+\\s*|\\s+)(?:(?:на|for)\\s+)?(.+)$");
	private static final Pattern BUYING = Pattern.compile("^(?:куплю|скупаю|покупаю|wtb|buying)\\s.*$");
	private static final Pattern SELLING = Pattern.compile("^(?:продам|продаю|wts|selling)\\s.*$");

	private static final Pattern AMOUNT = Pattern.compile(PhantomErrandModel.NUM, Pattern.UNICODE_CHARACTER_CLASS);

	/** Название и номер вещи. */
	record Named(int id, String name)
	{
	}

	private PhantomRequestModel()
	{
	}

	/**
	 * «Заявка: куплю 500 угля по 300».
	 * @return что и почём, или {@code null} — сказано не о заявке
	 */
	static PhantomMarketQuery said(String text)
	{
		if ((text == null) || (text.length() > 180))
		{
			return null;
		}
		final Matcher said = SAID.matcher(text.strip().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceFirst("^[!+]\\s*", ""));
		final PhantomMarketQuery query = said.matches() ? wanted(said.group(1)) : null;
		// «Заявка в клан» — не о товаре: нужны «куплю», число или цена.
		return (query != null) && ((query.count() > 0) || (query.limit() > 0) || BUYING.matcher(said.group(1)).matches()) ? query : null;
	}

	/** «500 угля по 300» или «куплю 500 угля по 300»: то, что написано после команды. */
	static PhantomMarketQuery wanted(String text)
	{
		final String line = text.strip();
		final String low = line.toLowerCase(Locale.ROOT);
		return line.isEmpty() || SELLING.matcher(low).matches() ? null : PhantomMarketQuery.parse(BUYING.matcher(low).matches() ? line : "куплю " + line);
	}

	/**
	 * Поля окна «сколько ; почём ; что»: пустое поле остаётся пустым и соседних не сдвигает.
	 * @return {@code null} — это не поля окна; {@code count} −1 — число не разобрать
	 */
	static PhantomMarketQuery fields(String text)
	{
		final String[] fields = text.split(";", 3);
		if (fields.length < 3)
		{
			return null;
		}
		final long count = amount(fields[0]);
		final long price = amount(fields[1]);
		return new PhantomMarketQuery(true, fields[2].strip(), (count < 0) || (price < 0) ? -1 : count, Math.max(0, price));
	}

	/** Число, как его пишут люди: «1 000», «1,000», «1к», «1.5кк». Пусто — 0, не число — −1. */
	static long amount(String field)
	{
		final String line = field.toLowerCase(Locale.ROOT).replaceAll("[\\s_]", "").replaceAll("[.,](?=\\d{3}(?!\\d))", "");
		final Matcher matcher = AMOUNT.matcher(line);
		return line.isEmpty() ? 0 : matcher.matches() ? PhantomErrandModel.number(matcher.group(1), matcher.group(2)) : -1;
	}

	/**
	 * Какая вещь названа. Точное имя, прозвище или номер — она одна; иначе всё, где есть каждое названное слово.
	 * @param all вещи, которые можно передать другому
	 */
	static List<Named> find(String name, List<Named> all)
	{
		final PhantomMarketQuery exact = new PhantomMarketQuery(true, name.strip().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\s+", " "), 0, 0);
		final List<Named> found = new ArrayList<>();
		for (Named item : all)
		{
			if (exact.matches(item.id, item.name, 1))
			{
				found.add(item);
			}
		}
		if (found.isEmpty() && (exact.name().length() > 2))
		{
			final String[] words = exact.name().split(" ");
			for (Named item : all)
			{
				final String full = item.name.toLowerCase(Locale.ROOT);
				boolean every = true;
				for (String word : words)
				{
					every &= full.contains(word);
				}
				if (every)
				{
					found.add(item);
				}
			}
			// Короткое название ближе к сказанному: «Adamantine Nugget» раньше рецепта с ним.
			found.sort((a, b) -> Integer.compare(a.name.length(), b.name.length()));
		}
		return found.size() > MAX_ALIKE ? List.copyOf(found.subList(0, MAX_ALIKE)) : found;
	}

	/** Дешевле этого пешка не отдаст: столько даёт любой торговец. */
	static long lowest(long reference)
	{
		return Math.max(1, reference / 2);
	}

	/** @return вся сумма; {@code -1} — столько не бывает */
	static long total(long count, long price, long most)
	{
		return (count <= 0) || (price <= 0) || (count > MAX_COUNT) || (price > (most / count)) ? -1 : count * price;
	}

	/** Сколько влезет по весу: делим пополам, пока не поместится. */
	static long fits(long rest, java.util.function.LongPredicate weight)
	{
		long count = rest;
		while ((count > 0) && !weight.test(count))
		{
			count /= 2;
		}
		return count;
	}
}