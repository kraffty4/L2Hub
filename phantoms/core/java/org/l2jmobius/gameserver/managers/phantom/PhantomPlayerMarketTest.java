// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;

/**
 * L2Hub: {@code HuntersSelfTest = PLAYERMARKET} (docs/PHANTOMS.md, раздел 4.228), только на копии базы. Живого играет охотник: заявка «куплю», заказ мастеру, продажа услуг.
 * В конце сверка: у троих участников книг вместе столько же аден, сколько было, и касса сходится сама с собой.
 */
final class PhantomPlayerMarketTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPlayerMarketTest.class.getName());
	private static final String TAG = "SelfTest PLAYERMARKET: ";
	/** Уголь; кожа из шести шкур — рецепт со стопроцентным шансом, оба предмета стопкой. */
	private static final int COAL = 1870;
	private static final int LEATHER_RECIPE = 25;
	private static final long PRICE = 500;
	private static final long FEE = 1000;
	private static final long PURSE = 50000;

	private PhantomPlayerMarketTest()
	{
	}

	static void start(List<Player> online)
	{
		final List<Player> hunters = List.copyOf(online);
		ThreadPool.execute(() -> run(hunters));
	}

	private static void run(List<Player> online)
	{
		final List<String> wrong = new ArrayList<>();
		final List<Player> team = online.stream().filter(player -> !player.isDead() && !player.isInParty() && !player.isInCombat() && !player.isInStoreMode() && (player.getAdena() > PURSE) && PhantomEscrow.present(player)).limit(3).toList();
		final RecipeList recipe = RecipeData.getInstance().getRecipeList(LEATHER_RECIPE);
		if (!PhantomEscrow.ready() || (team.size() < 3) || (recipe == null))
		{
			LOGGER.info(TAG + "WRONG: needs the escrow, a recipe and 3 free hunters with " + PURSE + " adena.");
			return;
		}
		team.forEach(PhantomFavors.getInstance()::freeze);
		try
		{
			synchronized (PhantomEscrow.DESK)
			{
				final long now = System.currentTimeMillis();
				PhantomEscrow.create();
				// Чужие долги — до замера: наши проходы выдают и их.
				PhantomEscrow.payOut(now);
				final int before = PhantomEscrow.audit(now);
				final long money = money(team);
				check(wrong, "buy request", PhantomRequests.deskTest(team.get(0), team.get(1), COAL, PRICE));
				check(wrong, "player crafter", PhantomPlayerCrafter.deskTest(team.get(1), team.get(2), recipe, FEE));
				final int after = PhantomEscrow.audit(now);
				final long left = money(team);
				check(wrong, "cash desk", (left == money) && (after == before) ? List.of() : List.of("аден было " + money + ", стало " + left + ", несошедшихся сделок " + before + " -> " + after));
			}
		}
		catch (SQLException | RuntimeException e)
		{
			wrong.add("ошибка " + e);
			PhantomEscrow.warn(TAG + "WRONG", e);
		}
		finally
		{
			team.forEach(PhantomFavors.getInstance()::unfreeze);
		}
		check(wrong, "services", PhantomServices.sellTest(online));
		try
		{
			synchronized (PhantomEscrow.DESK)
			{
				final int broken = PhantomEscrow.audit(System.currentTimeMillis());
				check(wrong, "cash desk after services", broken == 0 ? List.of() : List.of("не сошлось сделок: " + broken));
			}
		}
		catch (SQLException e)
		{
			wrong.add("ошибка " + e);
		}
		LOGGER.info(TAG + (wrong.isEmpty() ? "OK" : "WRONG " + wrong) + ".");
	}

	private static long money(List<Player> team)
	{
		return team.stream().mapToLong(Player::getAdena).sum();
	}

	private static void check(List<String> wrong, String what, List<String> found)
	{
		LOGGER.info(TAG + what + ": " + (found.isEmpty() ? "ok" : "WRONG " + found));
		wrong.addAll(found);
	}
}
