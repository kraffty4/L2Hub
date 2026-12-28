// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.network.holders.RequestTrade;

/** Наблюдатель High Five. Нет опроса мира, отдельного тика или записи в БД под замком сделки. */
public final class PhantomRecent
{
	private static final Logger LOG = Logger.getLogger(PhantomRecent.class.getName());
	private static final String KEY = "L2HubRecentV1";
	private static final Object[] LOCKS = java.util.stream.Stream.generate(Object::new).limit(64).toArray();

	private PhantomRecent()
	{
	}

	public static boolean visible(Player viewer, Player other)
	{
		return (other != null) && (viewer != other) && other.isOnline() && !other.isInvisible()
			&& !PhantomManager.getInstance().isSecret(other) && !BlockList.isBlocked(viewer, other) && !BlockList.isBlocked(other, viewer);
	}

	public static PhantomRecentHistory history(Player viewer)
	{
		return PhantomRecentHistory.read(CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT ? viewer.getVariables().getSet().get(KEY) : null);
	}

	private static boolean human(Player player)
	{
		return (player != null) && (player.getClient() != null) && !PhantomManager.getInstance().isPhantom(player);
	}

	private static void remember(Player viewer, List<Player> members, Attackable target)
	{
		if (!human(viewer) || ((target != null) && viewer.isDead()))
		{
			return;
		}
		// PhantomMarket и PhantomEnchantMarket могут ещё держать внешний synchronized (list).
		// Здесь нельзя обращаться к лавкам или запускать ленивую загрузку переменных из БД.
		final PlayerVariables vars = viewer.getScript(PlayerVariables.class);
		if (vars == null)
		{
			return;
		}
		final String kind = target == null ? "trade" : target.isRaid() ? "raid" : "hunt";
		String town = null;
		final long now = System.currentTimeMillis();
		final var updates = new java.util.ArrayList<PhantomRecentHistory.Entry>();
		for (Player other : members)
		{
			if (!visible(viewer, other) || ((target != null) && (other.isDead() || (viewer.getParty() == null) || (viewer.getParty() != other.getParty()))))
			{
				continue;
			}
			String place = null;
			if (target != null)
			{
				final var spot = PhantomHunterManager.getInstance().huntSpot(other);
				if ((spot != null) && (viewer.calculateDistance2D(spot.entry) <= spot.radius) && (Math.abs(viewer.getZ() - spot.entry.getZ()) <= 300))
				{
					place = PhantomText.spotName(spot.name);
				}
			}
			if (place == null)
			{
				if (town == null)
				{
					town = MapRegionData.getInstance().getClosestTownName(viewer);
				}
				place = town;
			}
			if (target != null)
			{
				place += " · " + target.getName();
			}
			updates.add(new PhantomRecentHistory.Entry(other.getObjectId(), other.getName(), HuntSpotData.role(other), kind, now, 1, place, 0));
		}
		if (!updates.isEmpty())
		{
			synchronized (LOCKS[viewer.getObjectId() & 63])
			{
				final var history = PhantomRecentHistory.read(vars.getSet().get(KEY));
				for (var row : updates)
				{
					history.add(row.id(), row.name(), row.role(), row.kind(), row.time(), row.place());
				}
				vars.set(KEY, history.snapshot());
			}
		}
	}

	public static void reward(List<Player> members, Attackable target)
	{
		if (!CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT || (members.size() < 2) || (target == null))
		{
			return;
		}
		try
		{
			for (Player viewer : members)
			{
				remember(viewer, members, target);
			}
		}
		catch (RuntimeException ex)
		{
			LOG.warning("Recent party: " + ex);
		}
	}

	public static void trade(Player first, Player second, Iterable<RequestTrade> purchases)
	{
		if (!CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT)
		{
			return;
		}
		try
		{
			// При покупке Mobius может обнулить все строки и вернуть код успеха.
			if (purchases != null)
			{
				boolean bought = false;
				for (RequestTrade item : purchases)
				{
					if (item.getCount() > 0)
					{
						bought = true;
						break;
					}
				}
				if (!bought)
				{
					return;
				}
			}
			if (human(first))
			{
				remember(first, List.of(second), null);
			}
			if (human(second))
			{
				remember(second, List.of(first), null);
			}
		}
		catch (RuntimeException ex)
		{
			LOG.warning("Recent trade: " + ex);
		}
	}
}
