// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

/**
 * Автономная проверка правил покупки свитка заточки в лавке (раздел 4.158) без сервера, БД и JUnit: javac двух исходников
 * ({@link PhantomEnchantMarketModel} и этого), затем java с этим классом. Её же зовёт самопроверка {@code PhantomEnchantMarket.selfTest} на сервере.
 */
final class PhantomEnchantMarketModelTest
{
	/** Scroll: Enchant Weapon (D-Grade) в датапаке High Five. */
	private static final long EWD = 50000;
	/** HunterTeleportFee по умолчанию. */
	private static final long FEE = 15000;

	private PhantomEnchantMarketModelTest()
	{
	}

	public static void main(String[] args)
	{
		final List<String> failed = check();
		if (!failed.isEmpty())
		{
			throw new IllegalStateException(String.join("; ", failed));
		}
		System.out.println("PhantomEnchantMarketModelTest: all checks passed.");
	}

	static List<String> check()
	{
		final List<String> failed = new ArrayList<>();

		// Потолок охотника: сегодняшняя цена, магазин города, бюджет — меньшее.
		expect(failed, "потолок — сегодняшняя цена", PhantomEnchantMarketModel.limit(EWD, 0, 200000) == EWD);
		expect(failed, "потолок — магазин города дешевле", PhantomEnchantMarketModel.limit(EWD, 40000, 200000) == 40000);
		expect(failed, "потолок — бюджет", PhantomEnchantMarketModel.limit(EWD, 0, 30000) == 30000);
		expect(failed, "сегодня не покупает — и в лавке нет", PhantomEnchantMarketModel.limit(0, 40000, 200000) == 0);
		expect(failed, "бюджета нет — покупки нет", PhantomEnchantMarketModel.limit(EWD, 0, 0) == 0);

		// Предложение: в пределах потолков, свиток есть, дорога не дороже выгоды, денег хватает.
		final long limit = PhantomEnchantMarketModel.limit(EWD, 0, 200000);
		expect(failed, "дешевле магазина — берёт", PhantomEnchantMarketModel.acceptable(30000, 1, limit, EWD, 0, EWD, 100000));
		expect(failed, "ровно по цене — берёт", PhantomEnchantMarketModel.acceptable(EWD, 1, limit, EWD, 0, EWD, 100000));
		expect(failed, "дороже сегодняшней цены — нет", !PhantomEnchantMarketModel.acceptable(EWD + 1, 1, limit, EWD * 2, 0, EWD, 100000));
		expect(failed, "дороже потолка рынка — нет", !PhantomEnchantMarketModel.acceptable(30000, 1, limit, 29999, 0, EWD, 100000));
		expect(failed, "пустая строка лавки — нет", !PhantomEnchantMarketModel.acceptable(30000, 0, limit, EWD, 0, EWD, 100000));
		expect(failed, "цена 0 — нет", !PhantomEnchantMarketModel.acceptable(0, 1, limit, EWD, 0, EWD, 100000));
		expect(failed, "не хватает адены — нет", !PhantomEnchantMarketModel.acceptable(30000, 1, limit, EWD, 0, EWD, 29999));
		expect(failed, "дорога съела выгоду — нет", !PhantomEnchantMarketModel.acceptable(40000, 1, limit, EWD, FEE, EWD, 100000));
		expect(failed, "дорога окупается — берёт", PhantomEnchantMarketModel.acceptable(35000, 1, limit, EWD, FEE, EWD, 100000));
		expect(failed, "на цену и дорогу не хватает — нет", !PhantomEnchantMarketModel.acceptable(35000, 1, limit, EWD, FEE, EWD, 49999));
		expect(failed, "сверх бюджета — нет", !PhantomEnchantMarketModel.acceptable(30000, 1, PhantomEnchantMarketModel.limit(EWD, 0, 20000), EWD, 0, EWD, 100000));
		expect(failed, "дороже магазина города — нет", !PhantomEnchantMarketModel.acceptable(45000, 1, PhantomEnchantMarketModel.limit(EWD, 40000, 200000), EWD, 0, EWD, 100000));
		// Наценка за рейты у фантома поднимает потолок рынка, но не потолок охотника.
		expect(failed, "наценка фантома не выше сегодняшней цены", !PhantomEnchantMarketModel.acceptable(60000, 1, limit, EWD * 1.5, 0, EWD, 100000));

		// Выбор: дешевле; при равной цене — у живого.
		expect(failed, "первая — лучшая", PhantomEnchantMarketModel.better(30000, false, 0, false));
		expect(failed, "дешевле — лучше", PhantomEnchantMarketModel.better(29000, false, 30000, true));
		expect(failed, "дороже — хуже", !PhantomEnchantMarketModel.better(31000, true, 30000, false));
		expect(failed, "та же цена у живого — лучше", PhantomEnchantMarketModel.better(30000, true, 30000, false));
		expect(failed, "та же цена у фантома — не лучше", !PhantomEnchantMarketModel.better(30000, false, 30000, true));
		expect(failed, "та же цена, оба живые — первая", !PhantomEnchantMarketModel.better(30000, true, 30000, true));

		// Выдача, если в лавке не вышло: не больше прежнего бюджета и не больше свободного сейчас.
		expect(failed, "запасной бюджет — прежний", PhantomEnchantMarketModel.fallbackBudget(60000, 200000) == 60000);
		expect(failed, "запасной бюджет — свободное сейчас", PhantomEnchantMarketModel.fallbackBudget(60000, 40000) == 40000);
		expect(failed, "запасной бюджет — не меньше нуля", PhantomEnchantMarketModel.fallbackBudget(60000, -5000) == 0);

		// Сверка покупки и возврат денег.
		expect(failed, "сошлось", PhantomEnchantMarketModel.settled(0, 1, 100000, 70000, 30000));
		expect(failed, "свиток не пришёл — не сошлось", !PhantomEnchantMarketModel.settled(0, 0, 100000, 70000, 30000));
		expect(failed, "списали не ту сумму — не сошлось", !PhantomEnchantMarketModel.settled(0, 1, 100000, 60000, 30000));
		expect(failed, "ничего не ушло — не сошлось", !PhantomEnchantMarketModel.settled(2, 2, 100000, 100000, 30000));
		expect(failed, "деньги ушли, свиток нет — вернуть", PhantomEnchantMarketModel.refund(0, 0, 100000, 70000) == 30000);
		expect(failed, "ничего не ушло — нечего возвращать", PhantomEnchantMarketModel.refund(0, 0, 100000, 100000) == 0);
		expect(failed, "свиток пришёл — не возвращать", PhantomEnchantMarketModel.refund(0, 1, 100000, 70000) == 0);
		return failed;
	}

	private static void expect(List<String> failed, String what, boolean ok)
	{
		if (!ok)
		{
			failed.add(what);
		}
	}
}
