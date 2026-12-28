// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.network.serverpackets.RecipeShopMsg;

/**
 * L2Hub: мастерские гномов-охотников (ключ {@code HunterCraft}). Охотник-ремесленник (Artisan, Warsmith, Maestro) садится в Гиране штатной лавкой крафта Mobius
 * ({@code PrivateStoreType.MANUFACTURE}): живой игрок выбирает рецепт, приносит свои материалы и платит за работу. Сам крафт, проверка материалов, шанс и MP — штатный код Mobius, здесь только
 * выбор ремесленников, рецепты и открытие мастерской.<br>
 * Упрощение V1: рецепты ремесленник получает бесплатно, по своему уровню Create Item (скилл 172). Мастерскую открывает только ремесленник-«мастер», его выбор стабилен по имени.
 */
final class PhantomCraft
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCraft.class.getName());

	private static final int CREATE_ITEM = 172;
	private static final int[] CRAFTER_CLASSES = { 56, 57, 118 };
	/** Плата за работу — не меньше этой суммы в адене. */
	private static final long MIN_FEE = 100;
	private static final String[] TITLES = { "Крафт, ресы ваши", "Крафчу недорого", "Крафт шмота и шотов", "Craft: your mats", "Мастерская, заходи" };

	/** Кто сейчас сидит мастерской (objectId): их не больше {@code HunterCraftMaxWorkshops}, остальные места на площади — лавкам продажи. */
	private static final Set<Integer> OPEN = ConcurrentHashMap.newKeySet();

	private PhantomCraft()
	{
	}

	/**
	 * Идёт ли охотник в мастерскую вместо обычной лавки. Детерминированно, без случайности: при одинаковом персонаже всегда одинаковый ответ.
	 */
	static boolean wantsWorkshop(Player player)
	{
		if (!PhantomHuntersConfig.HUNTER_CRAFT)
		{
			return false;
		}
		if (!isCrafter(player))
		{
			return false;
		}
		if (createItemLevel(player) < 1)
		{
			return false;
		}
		// Доля ремесленников, работающих мастерской; выбор стабилен по имени.
		return (Math.abs(player.getName().toLowerCase().hashCode()) % 100) < PhantomHuntersConfig.HUNTER_CRAFT_SHARE;
	}

	/**
	 * Пойти мастерской можно сейчас: ремесленник-«мастер», и на площади ещё есть место под мастерскую.
	 */
	static boolean canOpenWorkshop(Player player)
	{
		return wantsWorkshop(player) && roomForWorkshop();
	}

	/**
	 * Открыть мастерскую: записать рецепты в книгу, выставить платы и сесть лавкой крафта.
	 * @return открыл ли
	 */
	static boolean openWorkshop(Player player)
	{
		if (!canOpenWorkshop(player))
		{
			return false;
		}
		final int level = createItemLevel(player);
		final List<RecipeList> candidates = offered(level);
		final int limit = candidates.size();
		if (limit == 0)
		{
			return false;
		}

		clearWorkshop(player);
		for (int i = 0; i < limit; i++)
		{
			final RecipeList recipe = candidates.get(i);
			learn(player, recipe);
			addWorkshopItem(player, recipe, fee(recipe));
		}

		String title = PhantomSpeech.line(TITLES[Rnd.get(TITLES.length)]);
		if (title.length() > 29)
		{
			title = title.substring(0, 29);
		}
		setWorkshopTitle(player, title);
		player.sitDown();
		player.setPrivateStoreType(PrivateStoreType.MANUFACTURE);
		player.broadcastUserInfo();
		broadcastWorkshop(player);
		OPEN.add(player.getObjectId());

		LOGGER.info(PhantomCraft.class.getSimpleName() + ": " + player.getName() + " opens the workshop; " + limit + " recipes; Create Item " + level + ".");
		return true;
	}

	/** Что выставит мастерская: гномьи рецепты двух верхних ярусов по Create Item (старьё никому не нужно), дорогие товары первыми — на них больше плата за работу. */
	private static List<RecipeList> offered(int level)
	{
		final List<RecipeList> candidates = new ArrayList<>();
		for (RecipeList recipe : dwarvenRecipes())
		{
			final int recipeLevel = recipeLevel(recipe);
			if ((recipeLevel <= level) && (recipeLevel >= (level - 1)))
			{
				candidates.add(recipe);
			}
		}
		candidates.sort((a, b) -> Long.compare(productPrice(b), productPrice(a)));
		return candidates.subList(0, Math.max(0, Math.min(PhantomHuntersConfig.HUNTER_CRAFT_RECIPES, candidates.size())));
	}

	private static long fee(RecipeList recipe)
	{
		return Math.max(MIN_FEE, (productPrice(recipe) * PhantomHuntersConfig.HUNTER_CRAFT_FEE_PERCENT) / 100);
	}

	/** Средняя плата за одну работу в его мастерской: по ней решает, лететь ли на рынок ({@link PhantomStoreTrip}). */
	static long averageFee(Player player)
	{
		return (long) offered(createItemLevel(player)).stream().mapToLong(PhantomCraft::fee).average().orElse(0);
	}

	/**
	 * @return есть место под ещё одну мастерскую; заодно забывает тех, кто мастерскую уже свернул или вышел
	 */
	private static boolean roomForWorkshop()
	{
		OPEN.removeIf(objectId ->
		{
			final Player crafter = World.getPlayer(objectId);
			return (crafter == null) || (crafter.getPrivateStoreType() != PrivateStoreType.MANUFACTURE);
		});
		return OPEN.size() < PhantomHuntersConfig.HUNTER_CRAFT_MAX_WORKSHOPS;
	}

	/** Ремесленник ли: Artisan, Warsmith или Maestro. */
	static boolean isCrafter(Player player)
	{
		final int classId = player.getPlayerClass().getId();
		for (final int crafter : CRAFTER_CLASSES)
		{
			if (crafter == classId)
			{
				return true;
			}
		}
		return false;
	}

	static int createItemLevel(Player player)
	{
		final int level = player.getSkillLevel(CREATE_ITEM);
		return Math.max(level, 0);
	}

	/** Раздел 4.162. Заказ только по проверенному рецепту из датапака, без изменения книги мастера. */
	static RecipeList leatherRecipe(Player maker)
	{
		final RecipeList recipe = RecipeData.getInstance().getRecipeList(25);
		if ((recipe == null) || (recipe.getRecipeId() != 1814) || !recipe.isDwarvenRecipe() || (recipe.getSuccessRate() != 100)
			|| (recipe.getLevel() != 1) || !isCrafter(maker) || (createItemLevel(maker) < recipe.getLevel())
			|| (recipe.getItemId() != PhantomCraftOrders.LEATHER) || (recipe.getCount() != 1)
			|| (recipe.getRecipes().length != 1) || (recipe.getRecipes()[0].getItemId() != PhantomCraftOrders.SKIN) || (recipe.getRecipes()[0].getQuantity() != PhantomCraftOrders.SKINS)
			|| (recipe.getStatUse().length != 1) || !"MP".equals(recipe.getStatUse()[0].getType().name()) || (recipe.getStatUse()[0].getValue() != 10))
		{
			return null;
		}
		return recipe;
	}

	private static Collection<RecipeList> dwarvenRecipes()
	{
		final List<RecipeList> dwarven = new ArrayList<>();
		for (int recipeItemId : RecipeData.getInstance().getAllItemIds())
		{
			final RecipeList recipe = RecipeData.getInstance().getRecipeByItemId(recipeItemId);
			if ((recipe != null) && recipe.isDwarvenRecipe())
			{
				dwarven.add(recipe);
			}
		}
		return dwarven;
	}

	private static int recipeLevel(RecipeList recipe)
	{
		return recipe.getLevel();
	}

	private static long productPrice(RecipeList recipe)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(recipe.getItemId());
		return template == null ? 0 : template.getReferencePrice();
	}

	private static void learn(Player player, RecipeList recipe)
	{
		if (!player.hasRecipeList(recipe.getId()))
		{
			player.registerDwarvenRecipeList(recipe, true);
		}
	}

	private static void clearWorkshop(Player player)
	{
		player.getManufactureItems().clear();
	}

	private static void addWorkshopItem(Player player, RecipeList recipe, long fee)
	{
		PhantomCompat.addManufactureItem(player, recipe.getId(), fee);
	}

	private static void setWorkshopTitle(Player player, String title)
	{
		player.setStoreName(title);
	}

	private static void broadcastWorkshop(Player player)
	{
		player.broadcastPacket(new RecipeShopMsg(player));
	}
}
