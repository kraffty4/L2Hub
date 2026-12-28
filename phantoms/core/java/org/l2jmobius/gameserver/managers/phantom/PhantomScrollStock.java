// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * Выгодная покупка и перепродажа свитков в Гиране (раздел 4.168, HunterEnchantStock и HunterEnchantResale).
 * Вещи и деньги остаются у Mobius. В переменной охотника только условия одной покупки на каждый вид свитка.
 */
final class PhantomScrollStock
{
	private static final String KEY = "L2HubScrollStock1_";
	private static final long KEEP_MS = 6 * 60 * 60 * 1000L;
	private static final int MAX_COUNT = 6;

	private PhantomScrollStock()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_ENCHANT_STOCK && PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES && PhantomHuntersConfig.HUNTER_ENCHANT;
	}

	/** Для перепродажи выбираем верхнюю часть того же разброса цен, что у обычной лавки (1,36–1,50 из 0,80–1,50). */
	private static boolean merchant(Player buyer)
	{
		if (!PhantomHuntersConfig.HUNTER_ENCHANT_RESALE)
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(buyer.getName());
		return (template != null) && (PhantomHunterManager.priceFactor(template) >= 1.36);
	}

	/** Сравниваем с ценой за штуку без ограничения кошельком. Вычисления целочисленные, без умножения больших цен. */
	static int quantity(long price, long usual, long budget, long available, boolean merchant)
	{
		if ((price <= 0) || (usual <= 0) || (price > usual) || (budget < price) || (available < 1))
		{
			return 0;
		}
		final long discount = usual - price;
		if (discount < Math.ceilDiv(usual, 4L))
		{
			return 1;
		}
		final int personal = price <= (usual / 4) ? 4 : price <= (usual / 2) ? 3 : 2;
		final int wanted = personal + (merchant && (asking(price, usual) > 0) ? 2 : 0);
		return (int) Math.min(wanted, Math.min(available, budget / price));
	}

	/** Наценка четверть с округлением вверх, но покупателю оставляем не менее 10 % выгоды. */
	static long asking(long paid, long usual)
	{
		if ((paid <= 0) || (paid >= usual))
		{
			return 0;
		}
		final long ceiling = usual - Math.ceilDiv(usual, 10L);
		final long margin = Math.min(ceiling - paid, Math.ceilDiv(paid, 4L));
		return margin > 0 ? paid + margin : 0;
	}

	static long usual(Player player, int id)
	{
		return PhantomEnchantMarketModel.limit(PhantomEnchant.marketPrice(id), PhantomHunterOutfit.townGoods(player).getOrDefault(id, 0L), Long.MAX_VALUE);
	}

	/** В Interlude каждый свиток занимает отдельную строку. У стопки номер при передаче может измениться. */
	record Order(int count, boolean resale, List<Integer> pieces)
	{
		static final Order SINGLE = new Order(1, false, List.of());
		static final Order SKIP = new Order(0, false, List.of());

		boolean received(Player buyer, int itemId)
		{
			for (int id : pieces)
			{
				final Item item = buyer.getInventory().getItemByObjectId(id);
				if ((item == null) || (item.getId() != itemId) || (item.getCount() != 1))
				{
					return false;
				}
			}
			return true;
		}
	}

	/** Под замком лавки. Телепорт уже оплачен. Ни исходный бюджет, ни оставшиеся свободные деньги не превышаем. */
	static Order order(Player buyer, Player seller, PhantomEnchantMarket.Need need, Item scroll, long price, long available, long localPrice)
	{
		if ((scroll == null) || (need.scrollId() != scroll.getId()) || (price <= 0)
			|| (price > need.limit()) || (System.currentTimeMillis() > need.until()) || (buyer.getInventory().getItemByItemId(need.scrollId()) != null))
		{
			return Order.SKIP;
		}
		final long budget = Math.min(Math.min(buyer.getAdena(), Inventory.MAX_ADENA - seller.getAdena()),
			PhantomEnchantMarketModel.fallbackBudget(need.budget(), PhantomHunterOutfit.spareAdena(buyer)));
		final long usual = Math.min(Math.min(need.usual(), localPrice), scroll.getTemplate().getReferencePrice());
		final boolean resale = merchant(buyer) && !PhantomManager.getInstance().isPhantom(seller);
		// Скидки нет — остаётся право купить одну штуку по уже согласованной цене.
		int count = quantity(price, Math.max(price, usual), budget, scroll.isStackable() ? Math.min(available, scroll.getCount()) : MAX_COUNT, resale);
		while ((count > 0) && (!buyer.getInventory().validateWeightByItemId(scroll.getId(), count) || !buyer.getInventory().validateCapacityByItemId(scroll.getId(), count)))
		{
			count--;
		}
		if (count < 2)
		{
			return count == 1 ? Order.SINGLE : Order.SKIP;
		}
		List<Integer> pieces = List.of();
		if (!scroll.isStackable())
		{
			final List<Integer> ids = new ArrayList<>();
			ids.add(scroll.getObjectId());
			for (TradeItem line : seller.getSellList().getItems())
			{
				if ((line.getPrice() != price) || (line.getCount() != 1) || (line.getItem().getId() != scroll.getId()) || ids.contains(line.getObjectId()))
				{
					continue;
				}
				final Item other = seller.getInventory().getItemByObjectId(line.getObjectId());
				if ((other != null) && (other.getId() == scroll.getId()) && (other.getCount() == 1) && !other.isStackable() && other.isTradeable())
				{
					ids.add(other.getObjectId());
					if (ids.size() == count)
					{
						break;
					}
				}
			}
			pieces = List.copyOf(ids);
			count = pieces.size();
		}
		return new Order(count, resale && (count >= 3) && (asking(price, usual) > 0), pieces);
	}

	private record Stock(List<Integer> objects, long paid, int excess, long until)
	{
		void save(Player owner, int itemId)
		{
			final StringJoiner ids = new StringJoiner(",");
			for (int id : objects)
			{
				ids.add(Integer.toString(id));
			}
			owner.getVariables().set(KEY + itemId, ids + ":" + paid + ":" + excess + ":" + until);
		}

		List<Item> remaining(Player owner, int itemId)
		{
			final List<Item> goods = new ArrayList<>();
			for (int id : objects)
			{
				final Item item = owner.getInventory().getItemByObjectId(id);
				if ((item != null) && (item.getId() == itemId) && (item.getCount() > 0) && item.isTradeable() && (item.isStackable() == (objects.size() == 1)))
				{
					goods.add(item);
				}
			}
			return goods;
		}

		long limit(Player owner, List<Item> goods, long price)
		{
			if (goods.isEmpty() || (price <= paid))
			{
				return 0;
			}
			final long extra = goods.get(0).isStackable() ? goods.get(0).getCount() - 1 : Math.min(goods.size() - 1, owner.getPrivateSellStoreLimit());
			return Math.min(Math.min(excess, extra), (Inventory.MAX_ADENA - owner.getAdena()) / price);
		}
	}

	/** До покупки сумка не содержала таких свитков. Один на первую попытку, ещё один обязательно себе. */
	static void remember(Player buyer, int itemId, Order order, long price)
	{
		final Item scroll = buyer.getInventory().getItemByItemId(itemId);
		if ((scroll != null) && (order.count() > 1) && (!order.pieces().isEmpty() || (scroll.getCount() == order.count())))
		{
			final List<Integer> ids = order.pieces().isEmpty() ? List.of(scroll.getObjectId()) : order.pieces();
			new Stock(ids, price, order.resale() ? order.count() - 2 : 0, System.currentTimeMillis() + KEEP_MS).save(buyer, itemId);
		}
	}

	private static Stock read(Player player, Item item, long now)
	{
		if (!PhantomEnchant.isScroll(item.getId()))
		{
			return null;
		}
		final String raw = player.getVariables().getString(KEY + item.getId(), "");
		if (raw.isEmpty())
		{
			return null;
		}
		final String[] parts = raw.split(":", -1);
		if (parts.length != 4)
		{
			return null;
		}
		try
		{
			final List<Integer> ids = new ArrayList<>();
			for (String field : parts[0].split(",", -1))
			{
				final int id = Integer.parseInt(field);
				if ((ids.size() == MAX_COUNT) || ids.contains(id))
				{
					return null;
				}
				ids.add(id);
			}
			final Stock stock = new Stock(List.copyOf(ids), Long.parseLong(parts[1]), Integer.parseInt(parts[2]), Long.parseLong(parts[3]));
			if (ids.contains(item.getObjectId()) && (item.isStackable() == (ids.size() == 1)) && (stock.paid() > 0)
				&& (stock.excess() >= 0) && (stock.excess() <= (MAX_COUNT - 2)) && (stock.until() > now))
			{
				return stock;
			}
		}
		catch (NumberFormatException ignored)
		{
			// Нечитаемая запись не даёт права выставить товар.
		}
		return null;
	}

	enum Intent
	{
		UNKNOWN, KEEP, RESELL
	}

	/** Только свежая пометка именно у этой партии. Сумма на прилавке не говорит, сколько куплено. */
	static Intent intent(Player buyer, int itemId, long price, long since)
	{
		final Item item = enabled() ? buyer.getInventory().getItemByItemId(itemId) : null;
		final Stock stock = item != null ? read(buyer, item, System.currentTimeMillis()) : null;
		if ((stock == null) || (stock.paid() != price) || ((stock.until() - KEEP_MS) < since))
		{
			return Intent.UNKNOWN;
		}
		return stock.excess() > 0 ? Intent.RESELL : Intent.KEEP;
	}

	static boolean keeps(Player player, Item item)
	{
		return enabled() && (read(player, item, System.currentTimeMillis()) != null);
	}

	/** Одна партия за открытие. В Interlude отдельное место на каждый свиток. */
	record Lot(Item item, long count, long price, Stock stock)
	{
		long paid()
		{
			return stock.paid();
		}

		long list(Player owner, TradeList list)
		{
			if (!enabled() || !PhantomHuntersConfig.HUNTER_ENCHANT_RESALE || !stock.equals(read(owner, item, System.currentTimeMillis())))
			{
				return 0;
			}
			final List<Item> goods = stock.remaining(owner, item.getId());
			if ((count <= 0) || (count > stock.limit(owner, goods, price)))
			{
				return 0;
			}
			long listed = 0;
			for (Item scroll : goods)
			{
				final long amount = scroll.isStackable() ? count : 1;
				if (PhantomCompat.addTradeItem(list, scroll.getObjectId(), amount, price) == null)
				{
					break;
				}
				listed += amount;
				if (listed == count)
				{
					break;
				}
			}
			if (listed > 0)
			{
				// После одного выставления непроданное тоже остаётся себе. Позднейший дроп не продастся по старой закупке.
				new Stock(stock.objects(), paid(), 0, stock.until()).save(owner, item.getId());
			}
			return listed;
		}
	}

	static Lot offer(Player player, long now)
	{
		if (!enabled() || !merchant(player) || (player.getPrivateSellStoreLimit() < 1))
		{
			return null;
		}
		for (Item item : player.getInventory().getItems())
		{
			final Stock stock = read(player, item, now);
			if ((stock == null) || (stock.excess() == 0) || !item.isTradeable())
			{
				continue;
			}
			final long price = asking(stock.paid(), Math.min(usual(player, item.getId()), item.getTemplate().getReferencePrice()));
			final long count = stock.limit(player, stock.remaining(player, item.getId()), price);
			if (count > 0)
			{
				return new Lot(item, count, price, stock);
			}
		}
		return null;
	}
}
