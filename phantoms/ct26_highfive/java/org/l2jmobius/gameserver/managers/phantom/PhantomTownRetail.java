// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.MultisellData;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/** Цены конкретного прилавка. В плане сохраняем продавца и цену, перед списанием проверяем их заново. */
final class PhantomTownRetail
{
	private static final Logger LOG = Logger.getLogger(PhantomTownRetail.class.getName());
	private static Map<Integer, List<Integer>> index = Map.of();
	private static long expires;

	// Позиция, а не цена. После перезагрузки мультиселла заново проверяем содержимое строки.
	private record Row(int listId, int index)
	{
		long price(int id)
		{
			final var list = MultisellData.getInstance().getList(listId);
			if ((list == null) || !list.isNpcAllowed(PhantomHunterOutfit.GM_SHOP) || list.getApplyTaxes()
				|| list.getMaintainEnchantment() || (list.getUseRate() != 1) || (index >= list.getEntries().size()))
			{
				return 0;
			}
			final var row = list.getEntries().get(index);
			if ((row.getIngredients().size() != 1) || (row.getProducts().size() != 1))
			{
				return 0;
			}
			final var cost = row.getIngredients().get(0);
			final var item = row.getProducts().get(0);
			return (cost.getItemId() == 57) && (item.getItemId() == id) && (item.getItemCount() == 1)
				&& (item.getEnchantLevel() == 0) ? cost.getItemCount() : 0;
		}
	}

	private static volatile Map<Integer, Row> generalGoods = Map.of();

	private PhantomTownRetail()
	{
	}

	record Stall(Merchant npc, List<Integer> lists)
	{
		boolean general()
		{
			return npc.getId() == PhantomHunterOutfit.GM_SHOP;
		}

		boolean open()
		{
			return npc.isSpawned() && !npc.isDead() && (npc.getInstanceId() == 0) && (general() ? PhantomLootSell.shopOn() : (npc.getMpc() != null));
		}

		boolean near(Player player)
		{
			return open() && PhantomTownStop.safe(player) && player.isInsideRadius3D(npc, Npc.INTERACTION_DISTANCE)
				&& GeoEngine.getInstance().canSeeTarget(player, npc);
		}

		long unit(int id)
		{
			if (general())
			{
				final Row row = generalGoods.get(id);
				return row != null ? row.price(id) : 0;
			}
			long best = 0;
			for (int listId : lists)
			{
				final var list = BuyListData.getInstance().getBuyList(listId);
				if ((list == null) || !list.isNpcAllowed(npc.getId()))
				{
					continue;
				}
				final var product = list.getProductByItemId(id);
				if ((product != null) && !product.hasLimitedStock() && (product.getPrice() > 0))
				{
					final long price = (long) (product.getPrice() * (1 + npc.getMpc().getCastleTaxRate() + npc.getMpc().getBaseTaxRate()));
					if ((price > 0) && ((best == 0) || (price < best)))
					{
						best = price;
					}
				}
			}
			return best;
		}

		Item buy(Player player, int id, long price, long count, long budget)
		{
			return near(player) ? deal(player, id, price, count, budget) : null;
		}

		/** Сделка без проверки места: рыбаки ({@code PhantomFishing}) торгуют и за городом. Подойти к продавцу — дело зовущего. */
		Item deal(Player player, int id, long price, long count, long budget)
		{
			if ((price <= 0) || (count <= 0) || (price > budget / count) || !open() || (unit(id) != price))
			{
				return null;
			}
			final var template = ItemData.getInstance().getTemplate(id);
			final var inv = player.getInventory();
			if ((template == null) || (!template.isStackable() && (count != 1)) || !template.checkCondition(player, player, false)
				|| ((!template.isStackable() || (inv.getItemByItemId(id) == null)) && !inv.validateCapacityByItemId(id, count))
				|| !inv.validateWeightByItemId(id, count))
			{
				return null;
			}
			final long cost = price * count;
			final Item added = PhantomTownLedger.buy(player, npc, id, count, cost);
			if (added == null)
			{
				return null;
			}
			tax(cost);
			LOG.info("PhantomTownRetail: " + player.getName() + " seller=" + npc.getId() + " item=" + id + " count=" + count + " cost=" + cost);
			return added;
		}

		/** Доля замка с состоявшейся покупки. */
		void tax(long cost)
		{
			final double tax = general() ? 0 : npc.getMpc().getCastleTaxRate();
			if ((tax > 0) && (npc.getCastle() != null))
			{
				npc.getCastle().addToTreasury((long) (cost * tax));
			}
		}
	}

	private static synchronized Map<Integer, List<Integer>> index()
	{
		final long now = System.currentTimeMillis();
		if (now >= expires)
		{
			final Map<Integer, List<Integer>> next = new HashMap<>();
			for (int id : PhantomHunterOutfit.fileIds("data/buylists", "data/buylists/custom"))
			{
				final var list = BuyListData.getInstance().getBuyList(id);
				if ((list != null) && (list.getNpcsAllowed() != null))
				{
					for (int npcId : list.getNpcsAllowed())
					{
						next.computeIfAbsent(npcId, k -> new ArrayList<>()).add(id);
					}
				}
			}
			final Map<Integer, Row> goods = new HashMap<>();
			for (int id : PhantomHunterOutfit.fileIds("data/multisell", "data/multisell/custom"))
			{
				final var list = MultisellData.getInstance().getList(id);
				if ((list == null) || !list.isNpcAllowed(PhantomHunterOutfit.GM_SHOP))
				{
					continue;
				}
				for (int i = 0; i < list.getEntries().size(); i++)
				{
					final var products = list.getEntries().get(i).getProducts();
					if (products.size() == 1)
					{
						final int item = products.get(0).getItemId();
						final Row row = new Row(id, i);
						final long price = row.price(item);
						if ((price > 0) && (!goods.containsKey(item) || (price < goods.get(item).price(item))))
						{
							goods.put(item, row);
						}
					}
				}
			}
			generalGoods = goods;
			next.put(PhantomHunterOutfit.GM_SHOP, List.of());
			index = next;
			expires = now + 1800000;
		}
		return index;
	}

	// В общем магазине несколько тысяч позиций. У идущих по одному городу общий справочник
	// для подбора вещей. Касса и маршрут всегда используют живой список продавца.
	private static final Map<List<Integer>, Map<Integer, Long>> catalogs = new HashMap<>();
	private static long refresh;

	static synchronized Map<Integer, Long> catalog(List<Stall> stalls)
	{
		final long now = System.currentTimeMillis();
		if (now >= refresh)
		{
			catalogs.clear();
			refresh = now + 60000;
		}
		final List<Integer> key = stalls.stream().map(s -> s.npc().getId()).sorted().toList();
		final var cached = catalogs.get(key);
		if (cached != null)
		{
			return cached;
		}
		final Map<Integer, Long> goods = new HashMap<>();
		for (Stall shop : stalls)
		{
			if (shop.general())
			{
				for (int id : generalGoods.keySet())
				{
					final long price = shop.unit(id);
					if (price > 0)
					{
						goods.merge(id, price, Math::min);
					}
				}
			}
			else
			{
				PhantomCompat.merchantGoods(shop.npc(), shop.lists(), goods);
			}
		}
		if (catalogs.size() < 32)
		{
			catalogs.put(key, goods);
		}
		return goods;
	}

	/** @param at кто-нибудь в этом городе: покупатель или местный NPC */
	static List<Stall> stalls(Creature at)
	{
		final List<Stall> result = new ArrayList<>();
		final String town = MapRegionData.getInstance().getClosestTownName(at);
		for (var entry : index().entrySet())
		{
			for (var spawn : SpawnTable.getInstance().getSpawns(entry.getKey()))
			{
				if ((spawn.getLastSpawn() instanceof Merchant merchant) && PhantomGemTrip.inTown(at, merchant, town))
				{
					final Stall shop = new Stall(merchant, entry.getValue());
					if (shop.open())
					{
						result.add(shop);
					}
				}
			}
		}
		return result;
	}
}
