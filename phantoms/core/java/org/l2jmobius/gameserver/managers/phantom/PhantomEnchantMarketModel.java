// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * L2Hub: правила покупки свитка заточки в настоящей лавке (docs/PHANTOMS.md, раздел 4.158; ключ {@code HunterEnchantBuyFromStores}) — без сервера,
 * только числа: что охотник готов заплатить, годится ли лавка, какая из двух лучше, сколько тратить, если в лавках ничего не вышло.
 * Сервер зовёт это из {@link PhantomEnchantMarket}, проверка без сервера — {@link PhantomEnchantMarketModelTest}.
 */
final class PhantomEnchantMarketModel
{
	private PhantomEnchantMarketModel()
	{
	}

	/**
	 * Дороже этого охотник свиток в лавке не купит: не дороже, чем заплатил бы сегодня ({@code marketPrice}, то, что списала бы выдача из воздуха), не дороже NPC-магазина этого города,
	 * если свиток там продаётся, и в пределах бюджета заточки за заход.
	 * @param marketPrice цена сегодняшней выдачи ({@code PhantomEnchant.marketPrice}); 0 и меньше — сегодня он этот свиток не покупает вовсе
	 * @param townPrice цена в магазине города (NPC или GM-шоп), 0 — там не продают
	 * @param budget что осталось от бюджета заточки за этот заход
	 * @return потолок за штуку; 0 — покупки нет
	 */
	static long limit(long marketPrice, long townPrice, long budget)
	{
		if ((marketPrice <= 0) || (budget <= 0))
		{
			return 0;
		}
		final long shop = townPrice > 0 ? townPrice : Long.MAX_VALUE;
		return Math.min(marketPrice, Math.min(shop, budget));
	}

	/**
	 * Годится ли предложение лавки.
	 * @param price цена штуки в лавке
	 * @param count сколько штук в строке лавки
	 * @param limit потолок охотника ({@link #limit})
	 * @param ceiling потолок рынка для этого продавца ({@code PhantomMarket.priceCeiling}: у фантома — с наценкой за рейты, у живого — цена магазина)
	 * @param travel во что обойдётся дорога к лавке (телепорт в Гиран), 0 — дошёл бы пешком или телепорт даром
	 * @param marketPrice цена сегодняшней выдачи: свиток с дорогой не должен выйти дороже неё
	 * @param adena адена охотника сейчас
	 * @return брать
	 */
	static boolean acceptable(long price, long count, long limit, double ceiling, long travel, long marketPrice, long adena)
	{
		if ((price <= 0) || (count < 1) || (limit <= 0) || (price > limit) || (price > ceiling) || (travel < 0))
		{
			return false;
		}
		final long total = price + travel;
		return (total <= marketPrice) && (total <= adena);
	}

	/**
	 * Из двух подходящих лавок — дешевле; при равной цене — у живого игрока: ради него всё и затевалось.
	 * @param price цена этой лавки
	 * @param living продаёт живой
	 * @param bestPrice цена лучшей до неё; 0 — лучшей ещё нет
	 * @param bestLiving лучшая — у живого
	 * @return эта лучше
	 */
	static boolean better(long price, boolean living, long bestPrice, boolean bestLiving)
	{
		return (bestPrice <= 0) || (price < bestPrice) || ((price == bestPrice) && living && !bestLiving);
	}

	/**
	 * В лавке не вышло (лавку закрыли, цену поменяли, свиток купили раньше, не дошёл), — выдача, как раньше. Но шмот, банки и сосы к этому времени уже куплены:
	 * тратит не больше прежнего бюджета заточки и не больше того, что свободно сейчас, чтобы не залезть в отложенное на профу, сосы и телепорт.
	 * @param deferredBudget бюджет заточки на момент, когда охотник решил идти в лавку
	 * @param spareNow свободная адена сейчас ({@code PhantomHunterOutfit.spareAdena})
	 * @return бюджет выдачи
	 */
	static long fallbackBudget(long deferredBudget, long spareNow)
	{
		return Math.max(0, Math.min(deferredBudget, spareNow));
	}

	/**
	 * Покупка в лавке сошлась: у покупателя ровно на штуку больше, адены ровно на цену меньше.
	 * @param haveBefore свитков у покупателя до
	 * @param haveAfter после
	 * @param adenaBefore адена покупателя до
	 * @param adenaAfter после
	 * @param price цена
	 * @return сошлось
	 */
	static boolean settled(long haveBefore, long haveAfter, long adenaBefore, long adenaAfter, long price)
	{
		return settled(haveBefore, haveAfter, adenaBefore, adenaAfter, price, 1);
	}

	static boolean settled(long haveBefore, long haveAfter, long adenaBefore, long adenaAfter, long total, int count)
	{
		return (count > 0) && ((haveAfter - haveBefore) == count) && (adenaAfter == (adenaBefore - total));
	}

	/**
	 * Покупка не прошла, а адена у покупателя ушла (сервер списал деньги, а вещь не передал): сколько вернуть.
	 * @param haveBefore свитков у покупателя до
	 * @param haveAfter после
	 * @param adenaBefore адена покупателя до
	 * @param adenaAfter после
	 * @return сколько адены вернуть покупателю (и снять с продавца); 0 — нечего
	 */
	static long refund(long haveBefore, long haveAfter, long adenaBefore, long adenaAfter)
	{
		return (haveAfter == haveBefore) && (adenaAfter < adenaBefore) ? adenaBefore - adenaAfter : 0;
	}
}
