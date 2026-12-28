// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomAugment.Plan;

/** Только штатный розничный список этого NPC. Цены и налог проверяются ещё раз у прилавка. */
final class PhantomGemShop
{
	private static final Logger LOG = Logger.getLogger(PhantomGemShop.class.getName());
	private static List<Counter> counters = List.of();
	private static long expires;

	private PhantomGemShop()
	{
	}

	record Counter(int npcId, int listId)
	{
	}

	record Offer(Merchant seller, int listId, long unit, int quantity)
	{
	}

	/** В памяти остаются только номера списков и NPC. Живые экземпляры берём для каждого похода. */
	static synchronized List<Counter> counters()
	{
		final long now = System.currentTimeMillis();
		if (now >= expires)
		{
			final List<Counter> found = new ArrayList<>();
			for (int id : PhantomHunterOutfit.fileIds("data/buylists", "data/buylists/custom"))
			{
				final var list = BuyListData.getInstance().getBuyList(id);
				if ((list != null) && (list.getNpcsAllowed() != null) && list.getProducts().stream().anyMatch(p -> PhantomAugment.gem(p.getItemId())))
				{
					for (int npcId : list.getNpcsAllowed())
					{
						found.add(new Counter(npcId, id));
					}
				}
			}
			counters = List.copyOf(found);
			expires = now + 1800000;
		}
		return counters;
	}

	static Offer quote(Player player, Merchant seller, int listId, Plan plan)
	{
		if (!seller.isSpawned() || seller.isDead() || (seller.getInstanceId() != 0) || (seller.getMpc() == null))
		{
			return null;
		}
		final var list = BuyListData.getInstance().getBuyList(listId);
		if ((list == null) || !list.isNpcAllowed(seller.getId()))
		{
			return null;
		}
		final var product = list.getProductByItemId(plan.gem());
		// В штатных списках H5 самоцветы бесконечные. Ограниченную партию чужой сборки не трогаем.
		if ((product == null) || product.hasLimitedStock() || (product.getPrice() <= 0))
		{
			return null;
		}
		final int missing = plan.missing(player);
		final long unit = (long) (product.getPrice() * (1 + seller.getMpc().getCastleTaxRate() + seller.getMpc().getBaseTaxRate()));
		return (missing > 0) && (unit > 0) && (unit <= PhantomWallet.budget(player).market(true) / missing)
			? new Offer(seller, listId, unit, missing) : null;
	}

	static boolean buy(Player player, Plan plan, Offer offer)
	{
		final Merchant seller = offer.seller();
		if (!PhantomTownStop.safe(player) || !plan.valid(player) || !seller.isSpawned() || seller.isDead() || (seller.getInstanceId() != 0)
			|| !player.isInsideRadius3D(seller, Npc.INTERACTION_DISTANCE) || !GeoEngine.getInstance().canSeeTarget(player, seller))
		{
			return false;
		}
		if (plan.missing(player) == 0)
		{
			return true;
		}
		final Offer current = quote(player, seller, offer.listId(), plan);
		if ((current == null) || (current.unit() != offer.unit()) || (current.quantity() > offer.quantity()))
		{
			return false;
		}
		final var inv = player.getInventory();
		final int count = current.quantity();
		final long cost = current.unit() * count;
		final double tax = seller.getMpc().getCastleTaxRate();
		if (((inv.getItemByItemId(plan.gem()) == null) && !inv.validateCapacityByItemId(plan.gem(), count))
			|| !inv.validateWeightByItemId(plan.gem(), count) || (PhantomTownLedger.buy(player, seller, plan.gem(), count, cost) == null))
		{
			return false;
		}
		if ((tax > 0) && (seller.getCastle() != null))
		{
			seller.getCastle().addToTreasury((long) (cost * tax));
		}
		// Перед отдельным переходом в кузницу сохраняем место, кошелёк и сумку,
		// включая уже существующую стопку самоцветов при LazyItemsUpdate.
		PhantomCompat.store(player);
		LOG.info("PhantomGemShop: " + player.getName() + " seller=" + seller.getId() + " item=" + plan.gem() + " count=" + count + " cost=" + cost);
		return plan.missing(player) == 0;
	}
}
