// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomAugment.Plan;
import org.l2jmobius.gameserver.managers.phantom.PhantomGemShop.Offer;

/** Один городской заход. Идём к конкретному продавцу, оплачиваем на месте, затем к мастеру. */
final class PhantomGemTrip implements PhantomTownStop.Errand
{
	private final Plan plan;
	private Npc smith;
	private final ArrayDeque<Location> points = new ArrayDeque<>();
	private Offer offer;
	private boolean done;
	private boolean applied;
	private PhantomTownPlan standalone;

	private PhantomGemTrip(Plan plan, Npc smith, Offer offer)
	{
		this.plan = plan;
		this.smith = smith;
		this.offer = offer;
	}

	private record Route(Npc smith, Offer offer, double distance)
	{
	}

	static PhantomGemTrip start(Player player)
	{
		// При отключённых походах по магазинам за сохранение цели отвечает сам поход к мастеру.
		final PhantomTownPlan memory = new PhantomTownPlan(player);
		final var candidates = new ArrayList<>(PhantomAugment.plans(player));
		candidates.sort(Comparator.comparing(p -> p.target().getObjectId() != memory.target()));
		final PhantomGemTrip trip = start(player, candidates, Long.MAX_VALUE);
		if (trip == null)
		{
			if (candidates.isEmpty() && (memory.target() != 0))
			{
				memory.smith(player, 0);
			}
			return null;
		}
		memory.smith(player, trip.targetId());
		trip.standalone = memory;
		return memory.saved() ? trip : null;
	}

	int targetId()
	{
		return plan.target().getObjectId();
	}

	boolean applied()
	{
		return applied;
	}

	static PhantomGemTrip start(Player player, List<Plan> plans, long remaining)
	{
		return start(player, plans, remaining, new HashSet<>());
	}

	static PhantomGemTrip start(Player player, List<Plan> plans, long remaining, Set<Npc> unreachable)
	{
		if (plans.isEmpty())
		{
			return null;
		}
		final String town = MapRegionData.getInstance().getClosestTownName(player);
		final List<Npc> smiths = smiths(player);
		if (smiths.isEmpty())
		{
			return null;
		}
		int attempts = 0;
		for (Plan plan : plans)
		{
			final List<Route> routes = new ArrayList<>();
			if (plan.missing(player) == 0)
			{
				for (Npc smith : smiths)
				{
					routes.add(new Route(smith, null, player.calculateDistance2D(smith)));
				}
			}
			else
			{
				for (var counter : PhantomGemShop.counters())
				{
					for (var spawn : SpawnTable.getInstance().getSpawns(counter.npcId()))
					{
						if (!(spawn.getLastSpawn() instanceof Merchant seller) || !inTown(player, seller, town))
						{
							continue;
						}
						final Offer offer = PhantomGemShop.quote(player, seller, counter.listId(), plan);
						if (offer != null)
						{
							for (Npc smith : smiths)
							{
								routes.add(new Route(smith, offer, player.calculateDistance2D(seller) + seller.calculateDistance2D(smith)));
							}
						}
					}
				}
			}
			routes.sort(Comparator.comparingLong((Route r) -> r.offer() == null ? 0 : r.offer().unit()).thenComparingDouble(Route::distance));
			for (Route route : routes)
			{
				if ((route.distance() > (player.getRunSpeed() * 105))
					|| (PhantomTownPlan.estimate(player, route.distance(), route.offer() == null ? 1 : 2) > remaining))
				{
					continue;
				}
				final PhantomGemTrip trip = new PhantomGemTrip(plan, route.smith(), route.offer());
				final Npc first = route.offer() == null ? route.smith() : route.offer().seller();
				if (unreachable.contains(first))
				{
					continue;
				}
				if (trip.path(player, first, false))
				{
					return trip;
				}
				// Разрешаем один запасной прилавок без повторного поиска той же дороги.
				unreachable.add(first);
				if (++attempts >= 2)
				{
					return null;
				}
			}
		}
		return null;
	}

	static List<Npc> smiths(Player player)
	{
		final String town = MapRegionData.getInstance().getClosestTownName(player);
		final List<Npc> smiths = new ArrayList<>();
		for (int id : PhantomAugment.SMITHS)
		{
			for (var spawn : SpawnTable.getInstance().getSpawns(id))
			{
				final Npc npc = spawn.getLastSpawn();
				if ((npc != null) && PhantomAugment.smith(npc) && inTown(player, npc, town))
				{
					smiths.add(npc);
				}
			}
		}
		smiths.sort(Comparator.comparingDouble(npc -> player.calculateDistance2D(npc)));
		return smiths;
	}

	/** После покупки ближайшая кузница может оказаться недоступной со стороны лавки. */
	private boolean toSmith(Player player)
	{
		if (path(player, smith, true))
		{
			return true;
		}
		for (Npc other : smiths(player))
		{
			if (other != smith)
			{
				smith = other;
				return path(player, other, true);
			}
		}
		return false;
	}

	static boolean inTown(Creature at, Npc npc, String town)
	{
		return (npc.getInstanceId() == at.getInstanceId()) && (at.calculateDistance2D(npc) <= 7500)
			&& town.equals(MapRegionData.getInstance().getClosestTownName(npc));
	}

	private boolean path(Player player, Npc npc, boolean afterPurchase)
	{
		return path(player, npc, afterPurchase, points);
	}

	static boolean path(Player player, Npc npc, boolean afterPurchase, ArrayDeque<Location> points)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		if (!afterPurchase && player.isInsideRadius3D(npc, 200) && geo.canSeeTarget(player, npc))
		{
			return true;
		}
		// В некоторых городах кузнец и торговец стоят рядом. После покупки подходим именно к мастеру.
		final double facing = Math.atan2(player.getY() - npc.getY(), player.getX() - npc.getX());
		// В Гиране до ГК от общего магазина всего 80. Весь ближний круг внутри запретных 300.
		// Дальний круг остаётся в пределах дистанции взаимодействия даже с учётом высоты.
		for (int radius : new int[] { 140, 240 })
		{
			Location around = null;
			final int turns = radius == 140 ? 8 : 16;
			for (int i = 0; i < turns; i++)
			{
				final int turn = (i % 2 == 0) ? -i / 2 : (i + 1) / 2;
				final double angle = facing + (turn * 2 * Math.PI / turns);
				final int x = npc.getX() + (int) (Math.cos(angle) * radius);
				final int y = npc.getY() + (int) (Math.sin(angle) * radius);
				final int z = geo.getHeight(x, y, npc.getZ());
				final Location at = new Location(x, y, z);
				if ((Math.abs(z - npc.getZ()) > 100) || (Math.hypot(radius, z - npc.getZ()) > (Npc.INTERACTION_DISTANCE - 2)) || (player.calculateDistance2D(at) <= 80)
					|| (ZoneManager.getInstance().getZone(x, y, z, PeaceZone.class) == null) || !geo.canSeeTarget(npc, at)
					|| !PhantomTownStop.free(player, npc, at))
				{
					continue;
				}
				if ((player.calculateDistance2D(at) <= 1500) && canReach(player, at))
				{
					points.add(at);
					return true;
				}
				if (around == null)
				{
					around = at;
				}
			}
			if ((around != null) && route(player, around, points, radius != 140))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean route(Player player, Location around, ArrayDeque<Location> points, boolean outer)
	{
		final List<Location> route = PhantomPath.findTown(player.getX(), player.getY(), player.getZ(), around.getX(), around.getY(), around.getZ(), player.getInstanceId(), outer);
		if ((route == null) || route.isEmpty())
		{
			return false;
		}
		for (Location at : route)
		{
			if (ZoneManager.getInstance().getZone(at.getX(), at.getY(), at.getZ(), PeaceZone.class) == null)
			{
				return false;
			}
		}
		points.addAll(route);
		PhantomRoutes.follow(player, route);
		return true;
	}

	static boolean canReach(Player player, Location at)
	{
		return PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), at.getX(), at.getY(), at.getZ(), player.getInstanceId());
	}

	@Override
	public Location next(Player player)
	{
		try (var timeout = new DatabaseFactoryWait())
		{
			return step(player);
		}
	}

	private Location step(Player player)
	{
		if (done || !PhantomTownStop.safe(player) || !plan.valid(player) || !PhantomAugment.smith(smith))
		{
			done = true;
			return null;
		}
		if (points.isEmpty() && (offer != null))
		{
			final Offer pending = offer;
			offer = null;
			if (!PhantomGemShop.buy(player, plan, pending) || !toSmith(player))
			{
				done = true;
				return null;
			}
		}
		if (!points.isEmpty())
		{
			final Location next = points.removeFirst();
			if (canReach(player, next))
			{
				return next;
			}
			done = true;
			return null;
		}
		done = true;
		applied = PhantomAugment.visit(player, smith, plan);
		if (applied)
		{
			player.getInventory().updateDatabase();
			if (standalone != null)
			{
				standalone.smith(player, 0);
			}
		}
		return null;
	}
}
