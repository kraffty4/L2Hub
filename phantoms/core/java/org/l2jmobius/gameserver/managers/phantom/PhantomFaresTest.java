// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Town;

/**
 * L2Hub: {@code HuntersSelfTest = FARES} (docs/PHANTOMS.md, раздел 4.244), только на копии базы: меняет адену и продаёт вещи. Почём дорога до мест своего уровня из каждого рыночного города;
 * плата до адены и отказ, если не хватает одной; охотник без денег выходит из Гирана сам, а не в долг.
 */
final class PhantomFaresTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomFaresTest.class.getName());
	private static final String TAG = "SelfTest FARES: ";
	/** Столько ждёт, пока охотник без денег уйдёт из города. */
	private static final long LEAVE = 600000;
	/** За один замер ногами столько не пробежать. */
	private static final int JUMP = 3000;

	private PhantomFaresTest()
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
		final Player hunter = online.stream().filter(player -> (player.getLevel() > PlayerConfig.MAX_FREE_TELEPORT_LEVEL) && !player.isDead() && !player.isInParty() && !player.isInCombat() && !player.isInStoreMode() && !player.isMounted()).findFirst().orElse(null);
		if (!PhantomFares.enabled() || (PhantomHuntersConfig.HUNTER_TELEPORT_FEE <= 0) || (hunter == null))
		{
			LOGGER.info(TAG + "WRONG: needs HunterRealFares, HunterTeleportFee above 0 and a free hunter above level " + PlayerConfig.MAX_FREE_TELEPORT_LEVEL + ".");
			return;
		}
		final Map<Integer, Long> paid = new ConcurrentHashMap<>();
		PhantomFares.watch(paid);
		try
		{
			final List<Town> towns = new ArrayList<>(PhantomMarketTowns.towns());
			towns.add(0, PhantomMarketTownModel.GIRAN);
			for (Town town : towns)
			{
				final StringBuilder sb = new StringBuilder();
				for (int level = 45; level <= 85; level += 10)
				{
					final int top = level;
					final List<Long> prices = HuntSpotData.getInstance().getSpots().stream().filter(spot -> (spot.level <= top) && (spot.level >= (top - 3))).map(spot -> PhantomFares.price(town.x(), town.y(), spot.entry)).sorted().toList();
					sb.append(sb.isEmpty() ? "" : ", ").append(level).append(": ").append(prices.isEmpty() ? "no spots" : prices.get(0) + "/" + prices.get(prices.size() / 2) + "/" + prices.get(prices.size() - 1));
				}
				LOGGER.info(TAG + "from " + town.en() + ", cheapest/median/dearest by level: " + sb + ".");
			}

			final Location far = HuntSpotData.getInstance().getSpots().stream().map(spot -> spot.entry).filter(to -> PhantomFares.ticket(hunter, to) > 0).findFirst().orElse(null);
			PhantomFavors.getInstance().freeze(hunter);
			final long price = far == null ? 0 : PhantomFares.ticket(hunter, far);
			money(hunter, price - 1);
			check(wrong, (price > 0) && !PhantomHunterManager.payTrip(hunter, far) && (hunter.getAdena() == (price - 1)), "one adena short of " + price + ": stays, nothing is taken");
			money(hunter, price);
			check(wrong, PhantomHunterManager.payTrip(hunter, far) && (hunter.getAdena() == 0) && paid.getOrDefault(hunter.getObjectId(), 0L).equals(price), "exactly " + price + " is taken");

			// Без денег в Гиране: сдаёт, идёт ногами или платит, но в долг не летит.
			hunter.stopMove(null);
			hunter.teleToLocation(new Location(PhantomMarketTownModel.GIRAN.x(), PhantomMarketTownModel.GIRAN.y(), PhantomMarketTownModel.GIRAN.z()), false);
			sleep(3000);
			money(hunter, 0);
			paid.clear();
			PhantomFavors.getInstance().unfreeze(hunter);
			PhantomHunterManager.getInstance().leaveTown(hunter);
			final long until = System.currentTimeMillis() + LEAVE;
			Location before = hunter.getLocation();
			String left = null;
			while ((left == null) && (System.currentTimeMillis() < until))
			{
				sleep(500);
				final Location now = hunter.getLocation();
				final boolean jump = Math.hypot(now.getX() - before.getX(), now.getY() - before.getY()) > JUMP;
				before = now;
				if (jump && !PhantomCompat.isInTown(hunter))
				{
					left = paid.containsKey(hunter.getObjectId()) ? "pays " + paid.get(hunter.getObjectId()) : null;
					check(wrong, left != null, "a hunter without money does not fly on credit");
					break;
				}
				if (!PhantomCompat.isInTown(hunter) && (Math.hypot(now.getX() - PhantomMarketTownModel.GIRAN.x(), now.getY() - PhantomMarketTownModel.GIRAN.y()) > PhantomHunterManager.MARKET_WALK))
				{
					left = "walks";
				}
			}
			final HuntSpot spot = PhantomHunterManager.getInstance().huntSpot(hunter);
			check(wrong, left != null, "a hunter without money leaves Giran: " + (left == null ? "still there" : left + " to " + (spot == null ? "?" : spot.name)) + ", " + hunter.getAdena() + " adena");
		}
		catch (RuntimeException e)
		{
			wrong.add("error " + e);
			LOGGER.warning(TAG + e);
		}
		finally
		{
			PhantomFares.watch(null);
			PhantomFavors.getInstance().unfreeze(hunter);
			LOGGER.info(TAG + (wrong.isEmpty() ? "OK" : "WRONG " + wrong) + ".");
		}
	}

	private static void money(Player player, long adena)
	{
		final long more = Math.max(0, adena) - player.getAdena();
		if (more < 0)
		{
			PhantomCompat.reduceAdena(player, ItemProcessType.FEE, -more, player, false);
		}
		else if (more > 0)
		{
			PhantomCompat.addAdena(player, ItemProcessType.REWARD, more, null, false);
		}
	}

	private static void sleep(long time)
	{
		try
		{
			Thread.sleep(time);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
	}

	private static void check(List<String> wrong, boolean good, String what)
	{
		LOGGER.info(TAG + (good ? "ok " : "WRONG ") + what + ".");
		if (!good)
		{
			wrong.add(what);
		}
	}
}
