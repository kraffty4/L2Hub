// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Запрос на одну позицию. Цена всегда за единицу. Никакого поиска по подстроке в названиях. */
record PhantomMarketQuery(boolean buying, String name, long count, long limit)
{
	private static final Pattern INTENT = Pattern.compile("^(куплю|скупаю|покупаю|продам|продаю|wtb|wts|buying|selling)\\s+(.+)$");
	private static final Pattern PRICE = Pattern.compile("^(.+?)\\s+(по|до|от|for|at|@)\\s*([1-9][0-9]{0,11})([kк]{0,2}|m|м)$");
	private static final Pattern FIRST = Pattern.compile("^[xх]?([1-9][0-9]{0,8})[xх]?\\s+(.+)$");
	private static final Pattern LAST = Pattern.compile("^(.+?)\\s+[xх]([1-9][0-9]{0,8})$");
	private static final Pattern SPACE = Pattern.compile("\\s+");
	private static final Pattern PRICE_OF = Pattern.compile("^(?:а\\s+)?(?:почем|по чем|сколько (?:стоит|стоят|просишь за|хочешь за|за)|какая цена на|цена на|цена|прайс на|пц|pc|price of|price on|price for|price check|price|how much (?:is|are|for))\\s+(.+)$");
	private static final Pattern GOODS = Pattern.compile("^(?:а\\s+)?(?:(?:что|че|чем|почем)\\s+(?:продаешь|торгуешь|скупаешь|покупаешь|берешь|в лавке|есть|есть в лавке)|what (?:do you|are you|u) (?:sell|selling|buy|buying)|what'?s in (?:your|the) (?:shop|store))$");
	/** Название, под которое подходит всё. Разбор делает буквы строчными, поэтому игрок так написать не может. */
	private static final String ANYTHING = "ВСЁ";

	static PhantomMarketQuery parse(String text)
	{
		if ((text == null) || (text.length() > 180))
		{
			return null;
		}
		final Matcher intent = INTENT.matcher(clean(text).replaceFirst("^[!+]\\s*", "").replaceFirst("[!?.,]+$", ""));
		if (!intent.matches())
		{
			return null;
		}
		final boolean buying = switch (intent.group(1))
		{
			case "куплю", "скупаю", "покупаю", "wtb", "buying" -> true;
			default -> false;
		};
		String name = intent.group(2);
		long limit = 0;
		final Matcher price = PRICE.matcher(name);
		if (price.matches())
		{
			if (price.group(2).equals(buying ? "от" : "до"))
			{
				return null;
			}
			final String suffix = price.group(4);
			final long scale = switch (suffix)
			{
				case "" -> 1;
				case "k", "к" -> 1000;
				default -> 1000000;
			};
			limit = Long.parseLong(price.group(3)) * scale;
			name = price.group(1);
		}
		long count = 0;
		final Matcher first = FIRST.matcher(name);
		final Matcher last = LAST.matcher(name);
		if (first.matches())
		{
			count = Long.parseLong(first.group(1));
			name = first.group(2);
		}
		else if (last.matches())
		{
			count = Long.parseLong(last.group(2));
			name = last.group(1);
		}
		return new PhantomMarketQuery(buying, name, count, limit);
	}

	/**
	 * «Почём уголь», «сколько стоит EWD» ({@link PhantomMarketDeals}): спрашивает цену, купить не обещал.
	 * @return запрос на покупку этой вещи или {@code null}
	 */
	static PhantomMarketQuery price(String text)
	{
		if ((text == null) || (text.length() > 180))
		{
			return null;
		}
		final Matcher matcher = PRICE_OF.matcher(clean(text).replaceFirst("^[!+]\\s*", "").replaceFirst("[!?.,]+$", ""));
		return matcher.matches() ? parse("куплю " + matcher.group(1)) : null;
	}

	/** «Что продаёшь?» — вопрос хозяину лавки. */
	static boolean goods(String text)
	{
		return (text != null) && (text.length() <= 60) && GOODS.matcher(clean(text).replaceFirst("[!?.,)]+$", "")).matches();
	}

	/** Всё, что лежит в лавке, без предела цены. */
	static PhantomMarketQuery all(boolean buying)
	{
		return new PhantomMarketQuery(buying, ANYTHING, 0, 0);
	}

	/** Та же вещь без предела цены: проверить обещанное или спросить другую лавку. */
	static PhantomMarketQuery item(boolean buying, int id)
	{
		return new PhantomMarketQuery(buying, "#" + id, 0, 0);
	}

	private static String clean(String text)
	{
		return SPACE.matcher(text.strip().toLowerCase(Locale.ROOT).replace('ё', 'е')).replaceAll(" ");
	}

	boolean matches(int id, String item, long price)
	{
		if ((price <= 0) || ((limit > 0) && (buying ? price > limit : price < limit)))
		{
			return false;
		}
		if (name.equals(ANYTHING) || name.equals("#" + id) || name.equals(clean(item)))
		{
			return true;
		}
		return switch (name)
		{
			case "дк перчи", "дк перчатки", "перчи дк", "перчатки дк", "dc gloves" ->
				(id == 2472) || ((id >= 5765) && (id <= 5767));
			case "запечатанные дк перчи", "sealed dc gloves" -> id == 5290;
			case "уголь", "угля", "уголек" -> id == 1870;
			case "древесный уголь", "древесного угля" -> id == 1871;
			case "кожа", "кожу", "кожи" -> id == 1882;
			case "шкура", "шкуры", "шкур", "шкуру" -> id == 1867;
			case "нить", "нитки", "ниток", "нитей" -> id == 1868;
			case "железо", "железная руда", "железной руды" -> id == 1869;
			case "лак", "лака" -> id == 1865;
			case "кости", "костей", "кость" -> id == 1872;
			case "кокс", "кокса" -> id == 1879;
			case "сталь", "стали" -> id == 1880;
			case "соп", "сопов", "sop" -> id == 1875;
			case "костный порошок", "костного порошка", "cbp" -> id == 1881;
			case "ewd", "точка д оружие", "точку д оружие", "д веапон" -> id == 955;
			case "ead", "точка д броня", "точку д броня" -> id == 956;
			case "ewc" -> id == 951;
			case "eac" -> id == 952;
			case "ewb" -> id == 947;
			case "eab" -> id == 948;
			case "ewa" -> id == 729;
			case "eaa" -> id == 730;
			case "ews" -> id == 959;
			case "eas" -> id == 960;
			default -> false;
		};
	}

	/** Объект лавки и строка нужны для повторной проверки. У скупки вместо объекта сверяется товар. */
	record Quote(int store, int object, int item, String name, int enchant, long stock, long price, int distance)
	{
	}

	Comparator<Quote> preference()
	{
		final Comparator<Quote> price = Comparator.comparingLong(Quote::price);
		return Comparator.comparing((Quote q) -> q.stock() < count)
			.thenComparing(buying ? price : price.reversed())
			.thenComparingInt(Quote::distance)
			.thenComparingInt(Quote::store);
	}
}
