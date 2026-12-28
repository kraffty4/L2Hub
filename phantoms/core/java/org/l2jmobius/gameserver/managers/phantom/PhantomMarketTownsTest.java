// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketQuery.Quote;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Person;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Seat;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Town;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * L2Hub: {@code HuntersSelfTest = MARKETTOWNS} (docs/PHANTOMS.md, раздел 4.240), только на копии базы. Где живёт народ этого мира; каждое место каждой площади — открывается ли там лавка и можно ли дойти;
 * настоящая лавка на втором рынке, ответ в чате из другого города с его названием, цена дороги в выборе.
 */
final class PhantomMarketTownsTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomMarketTownsTest.class.getName());
	private static final String TAG = "SelfTest MARKETTOWNS: ";
	private static final int COAL = 1870;
	private static final long PRICE = 77;

	private PhantomMarketTownsTest()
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
		for (int i = 0; (i < 40) && PhantomMarketTowns.towns().isEmpty() && PhantomMarketTowns.enabled(); i++)
		{
			sleep(500);
		}
		final List<Town> towns = PhantomMarketTowns.towns();
		final List<Player> team = online.stream().filter(player -> !player.isDead() && !player.isInParty() && !player.isInCombat() && !player.isInStoreMode() && !player.isMounted()).limit(2).toList();
		if (!PhantomMarketTowns.enabled() || towns.isEmpty() || (team.size() < 2))
		{
			LOGGER.info(TAG + "WRONG: needs HunterMarketTowns, data/L2HubMarketTowns.xml and 2 free hunters.");
			return;
		}
		final List<Person> people = online.stream().filter(player -> !player.isInsideZone(ZoneId.PEACE)).map(player -> new Person(player.getLevel(), player.getX(), player.getY())).toList();
		final Map<String, Integer> count = PhantomMarketTownModel.count(towns, people);
		LOGGER.info(TAG + "hunters near towns " + count + " of " + people.size() + ", the second market now: " + (PhantomMarketTowns.second() == null ? "none" : PhantomMarketTowns.second().en()) + ".");

		final Player seller = team.get(0);
		final Player asker = team.get(1);
		team.forEach(PhantomFavors.getInstance()::freeze);
		final List<Location> home = team.stream().map(player -> new Location(player.getX(), player.getY(), player.getZ())).toList();
		try
		{
			for (Town town : towns)
			{
				PhantomMarketTowns.force(town, 1, 1);
				int open = 0;
				final List<String> bad = new ArrayList<>();
				for (Seat seat : town.seats())
				{
					move(seller, new Location(seat.x(), seat.y(), seat.z()));
					final boolean fine = seller.canOpenPrivateStore() && seller.isInsideZone(ZoneId.PEACE) && PhantomMarketTowns.square(seller) && (Math.abs(seller.getZ() - seat.z()) < 32);
					final boolean way = PhantomPath.find(town.x(), town.y(), town.z(), seat.x(), seat.y(), seat.z(), 0, 0, 20000) != null;
					open += fine && way ? 1 : 0;
					if (!fine || !way)
					{
						bad.add(seat.x() + "," + seat.y() + (way ? "" : " no way"));
					}
				}
				check(wrong, open >= Math.min(10, town.seats().size()), town.en() + ": stores open on " + open + " of " + town.seats().size() + " seats" + (bad.isEmpty() ? "" : ", not on " + bad));
			}

			// Лавка на втором рынке: продаёт уголь, спрашивают из Гирана.
			final Town town = towns.get(0);
			PhantomMarketTowns.force(town, 1, 1);
			move(asker, new Location(PhantomMarketTownModel.GIRAN.x(), PhantomMarketTownModel.GIRAN.y(), PhantomMarketTownModel.GIRAN.z()));
			move(seller, PhantomMarketTowns.seat(town));
			final Item coal = PhantomCompat.addItem(seller, ItemProcessType.REWARD, COAL, 10, seller);
			final TradeList list = seller.getSellList();
			list.clear();
			PhantomCompat.addTradeItem(list, coal.getObjectId(), 10, PRICE);
			list.setTitle("market test");
			seller.sitDown();
			seller.setPrivateStoreType(PrivateStoreType.SELL);
			final List<Quote> found = new ArrayList<>();
			PhantomMarketChat.rows(asker, seller, PhantomMarketQuery.item(true, COAL), found);
			check(wrong, !found.isEmpty() && PhantomMarketChat.line(PhantomMarketQuery.item(true, COAL), found.get(0), seller).contains(PhantomSpeech.en() ? town.en() : town.ru()), "the store in " + town.en() + " answers from Giran: " + (found.isEmpty() ? "no" : PhantomMarketChat.line(PhantomMarketQuery.item(true, COAL), found.get(0), seller)));
			final long fare = PhantomMarketTowns.fare(asker, seller);
			check(wrong, (fare == 0) == PhantomHunterManager.teleportFree(asker), "fare from Giran " + fare + ", next to it " + PhantomMarketTowns.fare(seller, seller));
			for (Town to : towns)
			{
				// Прямой телепорт из Гирана есть во все города списка: цены нет — гейткипер не найден.
				final long price = PhantomMarketFares.price(asker, to);
				check(wrong, (price > 0) && (price != PhantomHuntersConfig.HUNTER_TELEPORT_FEE), "the gatekeeper takes " + price + " from Giran to " + to.en());
			}
			check(wrong, PhantomMarketFares.price(asker, PhantomMarketTownModel.GIRAN) == 0, "the trip inside Giran is free");
			check(wrong, PhantomMarketTowns.choose(seller, Map.of(), null) == town, "a seller who stands in " + town.en() + " stays there");
			check(wrong, PhantomMarketTowns.choose(asker, Map.of(), null) == PhantomMarketTownModel.GIRAN, "a seller who stands in Giran stays there");
		}
		catch (RuntimeException e)
		{
			wrong.add("error " + e);
			LOGGER.warning(TAG + e);
		}
		finally
		{
			PhantomMarketTowns.restore();
			seller.getSellList().clear();
			if (seller.isInStoreMode())
			{
				seller.setPrivateStoreType(PrivateStoreType.NONE);
			}
			for (int i = 0; i < team.size(); i++)
			{
				move(team.get(i), home.get(i));
				PhantomFavors.getInstance().unfreeze(team.get(i));
			}
			LOGGER.info(TAG + (wrong.isEmpty() ? "OK" : "WRONG " + wrong) + ".");
		}
	}

	private static void move(Player player, Location to)
	{
		player.stopMove(null);
		if (player.isSitting())
		{
			player.standUp();
		}
		player.teleToLocation(to, false);
		for (int i = 0; (i < 40) && player.isTeleporting(); i++)
		{
			sleep(100);
		}
		sleep(150);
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