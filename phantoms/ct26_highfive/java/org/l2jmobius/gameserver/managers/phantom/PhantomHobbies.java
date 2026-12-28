// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntBinaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.RaceManager;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.games.MonsterRaceManager;
import org.l2jmobius.gameserver.managers.games.MonsterRaceManager.RaceState;
import org.l2jmobius.gameserver.managers.phantom.PhantomFishing.Drive;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/** Свободный вечер после городских дел. У рыбалки свой предел, у манора и скачек общий. */
public final class PhantomHobbies
{
	@FunctionalInterface
	public interface Buy { void buy(Player player, int castle, int seed, long count); }
	@FunctionalInterface
	public interface Sell { void sell(Player player, int castle, Item crop, long count); }

	public static void manor(Buy buy, Sell sell, IntBinaryOperator area)
	{
		PhantomManor.buy = buy;
		PhantomManor.sell = sell;
		PhantomManor.area = area;
	}

	private static final Logger LOG = Logger.getLogger(PhantomHobbies.class.getName());
	private static final String LAST = "L2HubHobbyLast";
	private static final Map<Integer, Trip> ACTIVE = new ConcurrentHashMap<>();
	private static final int TICKET = 4443;
	private static long _look;

	private PhantomHobbies()
	{
	}

	static abstract class Trip
	{
		final Player player;
		final Npc npc;
		final long since;
		long lastRide;
		long spent;
		long earned;

		Trip(Player player, Npc npc, long now)
		{
			this.player = player;
			this.npc = npc;
			since = now;
		}

		void finish()
		{
			// Касса скачек не включает боевые умения.
		}

		abstract String stage();
		abstract boolean step(long now);

		boolean ride(Location where, long now)
		{
			if (player.isInCombat() || player.isCastingNow() || player.isTeleporting() || ((now - lastRide) < 5000))
			{
				return true;
			}
			final long before = player.getAdena();
			if (!PhantomHunterManager.payTrip(player, where))
			{
				return false;
			}
			spent += before - player.getAdena();
			lastRide = now;
			player.getAI().setIntentionActive();
			player.teleToLocation(where, false);
			return true;
		}

		boolean near()
		{
			return npc.canInteract(player) && GeoEngine.getInstance().canSeeTarget(player, npc);
		}

		boolean approach(long now)
		{
			if (player.calculateDistance3D(npc) < 800)
			{
				if (!player.isMoving())
				{
					PhantomHunterManager.runTo(player, npc.getLocation());
				}
				return true;
			}
			final Location to = GeoEngine.getInstance().getValidLocation(npc, new Location(npc.getX() + Rnd.get(-65, 65), npc.getY() + Rnd.get(-65, 65), npc.getZ()));
			return ride(to, now);
		}

		void say(String line)
		{
			if (PhantomBanter.audience(player))
			{
				PhantomChat.getInstance().hunterSay(player, line, "HOBBY");
			}
		}
	}

	static boolean raceOn()
	{
		return PhantomHuntersConfig.HUNTER_RACES && GeneralConfig.ALLOW_RACE;
	}

	static void control(long now)
	{
		if (!ACTIVE.isEmpty())
		{
			ACTIVE.forEach((id, trip) ->
			{
				if (World.getPlayer(id) != trip.player)
				{
					synchronized (trip)
					{
						if (ACTIVE.remove(id, trip))
						{
							trip.finish();
						}
					}
				}
			});
		}
		if (PhantomManor.enabled() && (now >= _look))
		{
			_look = now + 300000;
			PhantomManor.plan();
		}
	}

	/** Нулевой коэффициент означает, что на победителя не ставили. Касса всё равно принимает билет. */
	private static boolean recorded(MonsterRaceManager races, int id)
	{
		final List<MonsterRaceManager.HistoryInfo> history = races.getHistory();
		return (id > 0) && (id < races.getRaceNumber()) && (id <= history.size()) && (history.get(id - 1).getRaceId() == id);
	}

	static synchronized boolean start(Player player, long now)
	{
		if ((!raceOn() && !PhantomManor.enabled()) || (ACTIVE.size() >= PhantomHuntersConfig.HUNTER_HOBBIES_MAX) || busy(player) || player.isInParty() || player.isDead() || player.isInCombat() || player.isInStoreMode() || player.isMounted() || (player.getInstanceId() != 0) || player.isCursedWeaponEquipped() || (PhantomCompat.karma(player) > 0))
		{
			return false;
		}
		final Item held = raceOn() ? player.getInventory().getItemByItemId(TICKET) : null;
		final boolean ticket = (held != null) && (held.getEnchantLevel() > 0) && ((held.getEnchantLevel() == MonsterRaceManager.getInstance().getRaceNumber()) || recorded(MonsterRaceManager.getInstance(), held.getEnchantLevel()));
		if ((!ticket && (((now - player.getVariables().getLong(LAST, 0)) < 86400000L) || (Rnd.get(100) >= 8))) || PhantomEvents.getInstance().isBusy(player) || PhantomOlympiad.getInstance().isBusy(player) || PhantomConsta.due(player.getName(), now) || !player.getInventory().validateCapacity(5))
		{
			return false;
		}
		Trip trip = null;
		if (!ticket && PhantomManor.enabled() && (!raceOn() || Rnd.nextBoolean()))
		{
			trip = PhantomManor.choose(player, now);
		}
		if ((trip == null) && raceOn() && (ticket || ((held == null) && (PhantomHunterOutfit.freeAdena(player) >= 10000) && (MonsterRaceManager.getInstance().getCurrentRaceState() == RaceState.ACCEPTING_BETS))))
		{
			for (var spawn : SpawnTable.getInstance().getSpawns(30995))
			{
				if ((spawn.getLastSpawn() instanceof RaceManager desk) && desk.isSpawned() && (desk.getInstanceId() == 0))
				{
					trip = new Race(player, desk, now);
					break;
				}
			}
		}
		if (trip == null)
		{
			return false;
		}
		if (!cheap(player, trip.npc))
		{
			player.getVariables().set(LAST, now); // сегодня не по карману, завтра посчитает снова
			return false;
		}
		ACTIVE.put(player.getObjectId(), trip);
		player.getVariables().set(LAST, now);
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		LOG.info("PhantomHobbies: " + player.getName() + " starts " + trip.stage());
		return true;
	}

	/** Дорога туда и обратно — не больше пятидесятой части свободных денег: за билетом в сотню аден не летят за двадцать тысяч. */
	private static boolean cheap(Player player, Npc npc)
	{
		return (PhantomFares.ticket(player, npc.getLocation()) * 100) <= PhantomHunterOutfit.freeAdena(player);
	}

	static boolean busy(Player player)
	{
		return !ACTIVE.isEmpty() && ACTIVE.containsKey(player.getObjectId());
	}

	static boolean keeps(Item item)
	{
		return ((item.getId() == TICKET) && raceOn()) || (PhantomManor.enabled() && PhantomManor.keeps(item.getId()));
	}

	static String state(Player player)
	{
		final Trip trip = ACTIVE.get(player.getObjectId());
		return trip == null ? null : trip instanceof Race ? "ты на скачках монстров, следишь за забегом" : "ты занимаешься манором, сеешь и сдаёшь урожай";
	}

	static boolean activity(StringBuilder sb, Player player)
	{
		final Trip trip = ACTIVE.get(player.getObjectId());
		if (trip == null)
		{
			return false;
		}
		final boolean race = trip instanceof Race;
		sb.append(",\"activity\":{");
		FakePlayerBrain.field(sb, "kind", race ? "races" : "manor").append(',');
		FakePlayerBrain.field(sb, "title", race ? "скачки" : "манор").append(',');
		FakePlayerBrain.field(sb, "stage", trip.stage()).append(',');
		FakePlayerBrain.field(sb, "npc", trip.npc.getName()).append(",\"since\":").append(trip.since);
		sb.append(",\"spent\":").append(trip.spent).append(",\"earned\":").append(trip.earned).append('}');
		return true;
	}

	static Drive drive(Player player, boolean free, long now)
	{
		final Trip trip = ACTIVE.get(player.getObjectId());
		if (trip == null)
		{
			return Drive.NONE;
		}
		synchronized (trip)
		{
			if (ACTIVE.get(player.getObjectId()) != trip)
			{
				return Drive.NONE;
			}
			final boolean away = !free || (trip.player != player) || player.isInParty() || player.isDead() || !player.isOnline();
			try
			{
				if (!away && trip.npc.isSpawned() && !trip.npc.isDead() && ((now - trip.since) < 1500000) && (trip instanceof Race ? raceOn() : PhantomManor.enabled()))
				{
					if (player.isTeleporting() || player.isCastingNow() || trip.step(now))
					{
						return Drive.LEADS;
					}
				}
			}
			catch (RuntimeException e)
			{
				LOG.log(Level.WARNING, "PhantomHobbies: " + player.getName() + " " + trip.stage(), e);
			}
			ACTIVE.remove(player.getObjectId(), trip);
			trip.finish();
			LOG.info("PhantomHobbies: " + player.getName() + " leaves " + trip.stage() + ", paid " + trip.spent + ", got " + trip.earned);
			return away ? Drive.NONE : Drive.DONE;
		}
	}

	public static boolean atRaces(Player player)
	{
		return ACTIVE.get(player.getObjectId()) instanceof Race;
	}

	public static boolean ticket(Player player, RaceManager npc, int lane, int price)
	{
		final Trip trip = ACTIVE.get(player.getObjectId());
		final MonsterRaceManager manager = MonsterRaceManager.getInstance();
		return (trip instanceof Race) && (trip.player == player) && (trip.npc == npc) && trip.near() && (price > 0) && (price <= (PhantomHunterOutfit.freeAdena(player) / 100)) && (manager.getCurrentRaceState() == RaceState.ACCEPTING_BETS) &&
			(player.getInventory().getItemByItemId(TICKET) == null) && player.getInventory().validateWeightByItemId(TICKET, 1) && player.getInventory().validateCapacity(1) &&
			(PhantomTownLedger.buy(player, npc, TICKET, 1, price, manager.getRaceNumber(), lane) != null);
	}

	private static final class Race extends Trip
	{
		private boolean _watching;

		Race(Player player, RaceManager npc, long now)
		{
			super(player, npc, now);
		}

		@Override
		String stage()
		{
			return _watching ? "RACE" : "TICKET";
		}

		@Override
		boolean step(long now)
		{
			if (!near())
			{
				return ((now - since) < 120000) && approach(now);
			}
			final MonsterRaceManager races = MonsterRaceManager.getInstance();
			final Item held = player.getInventory().getItemByItemId(TICKET);
			if (held == null)
			{
				if (_watching || (races.getCurrentRaceState() != RaceState.ACCEPTING_BETS))
				{
					return false;
				}
				final long before = player.getAdena();
				final int lane = Rnd.get(1, 8);
				player.setRaceTicket(0, lane);
				player.setRaceTicket(1, 1);
				try
				{
					npc.onBypassFeedback(player, "BuyTicket 21");
				}
				finally
				{
					player.setRaceTicket(0, 0);
					player.setRaceTicket(1, 0);
				}
				spent += before - player.getAdena();
				_watching = player.getInventory().getItemByItemId(TICKET) != null;
				if (_watching)
				{
					say("болею за " + lane + " дорожку");
				}
				return _watching;
			}
			_watching = true;
			final int id = held.getEnchantLevel();
			if (id == races.getRaceNumber())
			{
				return true;
			}
			if (!recorded(races, id))
			{
				return false;
			}
			final long before = player.getAdena();
			npc.onBypassFeedback(player, "CalculateWin " + held.getObjectId());
			earned = player.getAdena() - before;
			say(earned > 100 ? "вот это финиш! моя дорожка" : "эх, на соски больше бы хватило");
			return false;
		}
	}
}
