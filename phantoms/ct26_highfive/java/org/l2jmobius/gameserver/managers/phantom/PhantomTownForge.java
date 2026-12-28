// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashSet;
import java.util.Set;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.RecipeManager;

/** Один собственный крафт до разгрузки сумки. Заказы других персонажей живут отдельно. */
final class PhantomTownForge
{
	private PhantomTownForge()
	{
	}

	private static RecipeList recipe(Player player)
	{
		if (!PhantomHuntersConfig.HUNTER_CRAFT || !PlayerConfig.IS_CRAFTING_ENABLED || PlayerConfig.ALT_GAME_CREATION || !PhantomCraft.isCrafter(player))
		{
			return null;
		}
		final int shots = PhantomHunterOutfit.ordinaryShot(player);
		final int ammo = PhantomHunterOutfit.ammoId(player);
		final int level = PhantomCraft.createItemLevel(player);
		RecipeList material = null;
		for (RecipeList r : player.getDwarvenRecipeBook())
		{
			final int id = r.getItemId();
			final boolean supply = (id == shots) || (id == ammo);
			if ((!supply && ((id < 1875) || (id > 1895))) || !r.isDwarvenRecipe() || (r.getLevel() > level)
				|| (r.getSuccessRate() != 100) || (r.getCount() <= 0) || (r.getRecipes().length == 0)
				|| (RecipeData.getInstance().getRecipeList(r.getId()) != r))
			{
				continue;
			}
			final long limit = id == shots ? PhantomHunterOutfit.shotStock(player) : id == ammo ? PhantomHuntersConfig.HUNTER_AMMO_COUNT : 10;
			if ((PhantomHunterOutfit.count(player, id) >= limit) || !ingredients(player, r))
			{
				continue;
			}
			if (supply)
			{
				return r;
			}
			material = r;
		}
		return material;
	}

	private static boolean ingredients(Player player, RecipeList recipe)
	{
		for (var part : recipe.getRecipes())
		{
			final int id = part.getItemId();
			final var item = player.getInventory().getItemByItemId(id);
			if ((item == null) || (id == 57) || !item.isStackable() || item.isQuestItem() || (part.getQuantity() <= 0)
				|| (item.getCount() < part.getQuantity()) || ((id == PhantomCraftOrders.SKIN) && PhantomCraftOrders.keepsSkins(player))
				|| PhantomSummoner.crystalNeeds(player).containsKey(id) || PhantomSupport.supplyNeeds(player).containsKey(id))
			{
				return false;
			}
		}
		return true;
	}

	static Set<Integer> materials(Player player)
	{
		final RecipeList r = recipe(player);
		if (r == null)
		{
			return Set.of();
		}
		final Set<Integer> reserved = new HashSet<>();
		for (var part : r.getRecipes())
		{
			reserved.add(part.getItemId());
		}
		return reserved;
	}

	static void visit(Player player, Npc smith, PhantomTownStop.Shopping job)
	{
		if (!PhantomTownStop.safe(player) || !PhantomAugment.smith(smith) || !player.isInsideRadius3D(smith, Npc.INTERACTION_DISTANCE)
			|| !GeoEngine.getInstance().canSeeTarget(player, smith))
		{
			return;
		}
		final RecipeList r = recipe(player);
		if (r != null)
		{
			final long before = PhantomHunterOutfit.count(player, r.getItemId());
			RecipeManager.getInstance().requestMakeItem(player, r.getId());
			if (PhantomHunterOutfit.count(player, r.getItemId()) > before)
			{
				job.receipts().add("crafted " + r.getItemId());
			}
		}
	}
}
