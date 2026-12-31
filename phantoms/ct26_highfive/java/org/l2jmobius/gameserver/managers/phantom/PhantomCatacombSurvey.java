// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.SignsPriest;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Ticket;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Week;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombLand.Fare;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Passage;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Собираем предложения на месте. Поиск дорог пользуется снимком, не управляет NPC и не трогает сумки. */
final class PhantomCatacombSurvey
{
	private PhantomCatacombSurvey()
	{
	}

	record Offer(Route route, int objectId, Point start, Fare fare, Map<Integer, Ticket> tickets, List<Area> areas)
	{
		Point landing()
		{
			return fare == null ? route.shore() : fare.landing();
		}

		long reserve()
		{
			return fare == null ? 0 : fare.maximum();
		}
	}

	record Request(Week week, Map<Integer, Point> party, List<Offer> offers)
	{
	}

	record Ready(Week week, Offer offer, Map<Integer, List<Point>> approach, List<Point> land,
		Passage water, PhantomCatacombPlan plan, PhantomCatacombPlan alternate)
	{
		Ready change()
		{
			return alternate == null ? null : new Ready(week, offer, approach, land, water, alternate, null);
		}
	}

	/** Внешние жрецы не всегда попадают в видимый регион центральной площади. */
	static List<SignsPriest> priests(Player player, List<Route> routes, int side)
	{
		final List<SignsPriest> result = new ArrayList<>();
		if (side == 0)
		{
			return result;
		}
		final int[] ids = routes.stream().flatMap(r -> r.fares().stream()).mapToInt(f -> f.priest(side)).distinct().toArray();
		for (int id : ids)
		{
			for (var spawn : SpawnTable.getInstance().getSpawns(id))
			{
				for (Npc npc : spawn.getSpawnedNpcs())
				{
					if ((npc instanceof SignsPriest priest) && priest.isSpawned() && !priest.isDead() &&
						(priest.getInstanceId() == 0) && (PhantomSealDesk.side(priest) == side) &&
						(player.calculateDistance2D(priest) < PhantomGates.RANGE))
					{
						result.add(priest);
					}
				}
			}
		}
		result.sort(Comparator.comparingDouble(player::calculateDistance2D));
		return result;
	}

	static List<Offer> offers(List<Route> routes, List<Player> team, Week week, Set<String> excluded)
	{
		final Player leader = team.getFirst();
		final int low = team.stream().mapToInt(Player::getLevel).min().orElseThrow();
		final int high = team.stream().mapToInt(Player::getLevel).max().orElseThrow();
		final var priests = priests(leader, routes, PhantomDungeonPass.visitor(leader).cabal());
		// У жрецов и хранителей врат разные списки. Привратник может стоять за
		// границей видимости региона, поэтому пользуемся городским списком по спавнам.
		final List<Npc> keepers = PhantomGates.towns().stream()
			.filter(n -> !n.isDead() && (leader.calculateDistance2D(n) < PhantomGates.RANGE)).toList();
		final long budget = team.stream().mapToLong(p -> PhantomWallet.budget(p).market(true)).min().orElseThrow();
		final Map<Npc, List<Fare>> tickets = new HashMap<>();
		for (Npc keeper : keepers)
		{
			tickets.put(keeper, PhantomCatacombLand.choices(keeper).stream().filter(f -> f.maximum() <= budget).toList());
		}
		final List<Offer> result = new ArrayList<>();
		for (Route route : routes)
		{
			final List<Area> rooms = PhantomCatacombPlan.closest(route.site(), low, high, excluded);
			if (rooms.isEmpty() || !team.stream().allMatch(p -> PhantomDungeonPass.admitted(p, route.site(), week)))
			{
				continue;
			}
			for (Npc priest : priests)
			{
				final Map<Integer, Ticket> fares = new HashMap<>();
				for (Player p : team)
				{
					final Ticket ticket = PhantomCatacombFare.offer(week, PhantomDungeonPass.visitor(p), priest.getId(),
						route.shore(), route.fares());
					if ((ticket == null) || (p.getAncientAdena() < ticket.price()))
					{
						break;
					}
					fares.put(p.getObjectId(), ticket);
				}
				if (fares.size() == team.size())
				{
					result.add(new Offer(route, priest.getObjectId(), point(priest), null, Map.copyOf(fares), rooms));
				}
			}
			for (Npc keeper : keepers)
			{
				if (!keeper.isSpawned() || keeper.isDead())
				{
					continue;
				}
				for (Fare fare : tickets.get(keeper))
				{
					if (fare.landing().distance(route.shore()) < point(keeper).distance(route.shore()))
					{
						result.add(new Offer(route, keeper.getObjectId(), point(keeper), fare, Map.of(), rooms));
					}
				}
			}
		}
		result.sort(Comparator.comparingDouble(o -> o.landing().distance(o.route().shore())));
		return result;
	}

	static Point point(Npc npc)
	{
		return new Point(npc.getX(), npc.getY(), npc.getZ());
	}

	static Request request(List<Player> team, Week week, List<Offer> offers)
	{
		final Map<Integer, Point> party = new HashMap<>();
		for (Player player : team)
		{
			party.put(player.getObjectId(), PhantomCatacombWalk.position(player));
		}
		return new Request(week, Map.copyOf(party), List.copyOf(offers));
	}

	/** Один рабочий поток на всю разведку. Ограничено число проб за один поиск. */
	static Ready find(Request request)
	{
		final var terrain = new PhantomCatacombGeo();
		int attempts = 0;
		for (Offer offer : request.offers())
		{
			if (++attempts > 4)
			{
				break;
			}
			final Map<Integer, List<Point>> approach = new HashMap<>();
			for (var entry : request.party().entrySet())
			{
				final List<Point> path = PhantomCatacombLand.walk(terrain, entry.getValue(), offer.start(), 70);
				if (path == null)
				{
					break;
				}
				approach.put(entry.getKey(), path);
			}
			if (approach.size() != request.party().size())
			{
				continue;
			}
			final Route route = offer.route();
			final List<Point> land = PhantomCatacombLand.walk(terrain, offer.landing(), route.shore(), 16);
			if (land == null)
			{
				continue;
			}
			final Passage water = PhantomCatacombSwim.plan(terrain, route);
			if (water == null)
			{
				continue;
			}
			PhantomCatacombPlan first = null;
			int examined = 0;
			for (Area room : offer.areas())
			{
				if (++examined > 3)
				{
					break;
				}
				final var plan = PhantomCatacombPlan.find(terrain, route.site(), room, NpcConfig.MAX_AGGRO_RANGE, 300);
				if (plan != null)
				{
					if (first != null)
					{
						return new Ready(request.week(), offer, Map.copyOf(approach), land, water, first, plan);
					}
					first = plan;
				}
			}
			if (first != null)
			{
				return new Ready(request.week(), offer, Map.copyOf(approach), land, water, first, null);
			}
		}
		return null;
	}
}
