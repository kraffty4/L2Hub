// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Town;

/**
 * L2Hub: стоит ли лететь на рынок со своей лавкой (docs/PHANTOMS.md, раздел 4.240, только с {@code HunterMarketTowns} или {@code HunterRealFares}). До билета прикидывается, что даст лавка за вычетом дороги
 * туда и обратно и того, что торговец даст на месте. Не больше нуля или не хватает на билет — охотник не летит, товар копится. На рынке уже стоит или возят даром — считать нечего.
 * @param town где сесть
 * @param fare билет туда
 * @param kind ради чего летит: на месте откроет именно это
 */
record PhantomStoreTrip(Town town, long fare, Kind kind)
{
	enum Kind
	{
		/** Дорога ничего не стоит: что открыть, решит на месте, как раньше. */
		ANY,
		GOODS,
		WORKSHOP,
		BUY;

		/** Открывать ли мастерскую. Билет окупал товар — не она; ничего не стоил — через раз, иначе товар копился бы. */
		boolean workshop(boolean goods)
		{
			return (this == WORKSHOP) || ((this == ANY) && (!goods || Rnd.nextBoolean()));
		}
	}

	/** @return поездка или {@code null}: не окупится */
	static PhantomStoreTrip plan(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, Town town, long now)
	{
		final long fare = PhantomMarketTowns.enabled() || PhantomFares.enabled() ? PhantomMarketTowns.ticket(player, town) : 0;
		if (fare <= 0)
		{
			return new PhantomStoreTrip(town, 0, Kind.ANY);
		}
		if (player.getAdena() < fare)
		{
			return null;
		}

		final long road = PhantomMarketTowns.road(player, town, fare);
		final PhantomScrollStock.Lot scrolls = PhantomScrollStock.offer(player, now);
		final List<Item> goods = PhantomHunterOutfit.storeGoods(player);
		long best = 0;
		Kind kind = null;
		if ((scrolls != null) || !goods.isEmpty())
		{
			best = Math.max(0, goods(player, template, unsold, goods, scrolls, fare) - road);
			kind = best > 0 ? Kind.GOODS : null;
		}
		if (scrolls == null)
		{
			// Сколько закажут, заранее не знает никто: рассчитывает на одну работу.
			final long work = PhantomCraft.canOpenWorkshop(player) ? PhantomCraft.averageFee(player) - road : 0;
			if (work > best)
			{
				best = work;
				kind = Kind.WORKSHOP;
			}
			// Скупка: выгода — разница с магазином. Денег на заказ останется меньше на билет и на то, что дорога домой оттуда дороже: заказ — тот же, что выйдет на месте.
			final PhantomMarket.Order order = goods.isEmpty() ? PhantomMarket.buyOrder(player, template, fare + PhantomMarketTowns.grows(player, town, fare)) : null;
			if ((order != null) && ((((order.shopPrice() - order.price()) * order.count()) - road) > best))
			{
				kind = Kind.BUY;
			}
		}
		return kind == null ? null : new PhantomStoreTrip(town, fare, kind);
	}

	/** Насколько лавка выгоднее торговца на месте, если уйдёт всё, что в неё влезет. Цены — те же, что поставит {@code openStore}. */
	private static long goods(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, List<Item> goods, PhantomScrollStock.Lot scrolls, long fare)
	{
		long gain = scrolls == null ? 0 : (scrolls.price() - (scrolls.item().getTemplate().getReferencePrice() / 2)) * scrolls.count();
		final double factor = PhantomHunterManager.storeFactor(player, template, goods, unsold, fare);
		final int slots = Math.max(0, player.getPrivateSellStoreLimit() - (scrolls == null ? 0 : 1));
		for (Item item : goods.subList(0, Math.min(goods.size(), slots)))
		{
			gain += (PhantomHunterManager.storePrice(item, factor) - (item.getTemplate().getReferencePrice() / 2)) * item.getCount();
		}
		return gain;
	}
}
