// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Group;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Room;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSurvey.Ready;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Одна разведка на мир, один хозяин решения у каждого участника. На выключении доводим начатые выходы. */
final class PhantomCatacombHunt
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCatacombHunt.class.getName());
	private static final PhantomCatacombRooms ROOMS = new PhantomCatacombRooms(90000);
	private static final Map<Player, PhantomSealVisit> VISITS = new ConcurrentHashMap<>();
	private static final Map<Player, PhantomCatacombRun> RUNS = new ConcurrentHashMap<>();
	private static final Map<Player, CompletableFuture<WayHome>> RETURNING = new ConcurrentHashMap<>();
	private static final Map<Player, Long> INTERRUPTED = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> NEXT = new HashMap<>();
	private static final Map<Integer, Long> NEXT_VISIT = new HashMap<>();
	private static final Map<String, Long> UNAVAILABLE = new HashMap<>();
	private static volatile List<Route> _catalog;
	private static volatile boolean _loading;
	private static long _retry;
	private static long _nextSearch;
	private static int _nextLeader;
	private static volatile Pending _pending;

	private PhantomCatacombHunt()
	{
	}

	enum Drive
	{
		LEADS, TOWN, RETURN, FREE
	}

	private record WayHome(Route route, PhantomCatacombSwim.Passage swim) {}

	private record Pending(List<Player> members, CompletableFuture<Ready> answer, long started) {}

	private static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_SEVEN_SIGNS && PhantomHuntersConfig.HUNTER_CATACOMBS;
	}

	static boolean actual()
	{
		return enabled() || !RUNS.isEmpty() || !RETURNING.isEmpty() || !VISITS.isEmpty() || !INTERRUPTED.isEmpty();
	}

	static void returning(int gate, long now)
	{
		// Последний вышедший или отключившийся не обязан снять запрет сам. Срок — три такта.
		ROOMS.returning(gate, now + (3 * PhantomCatacombRun.TICK));
	}

	static void killed(Player player, Monster mob)
	{
		final var run = RUNS.get(player);
		if (run != null)
		{
			run.killed(mob);
		}
	}

	static boolean sweepable(Player player, Monster mob)
	{
		final var run = RUNS.get(player);
		return (run == null) || run.sweepable(player, mob);
	}

	static boolean travelling(Player player)
	{
		return RUNS.containsKey(player) || RETURNING.containsKey(player);
	}

	static boolean busy(Player player)
	{
		final Pending search = _pending;
		return (player != null) && (travelling(player) || VISITS.containsKey(player) ||
			(INTERRUPTED.containsKey(player) && PhantomCatacombRun.controlled(player)) ||
			((search != null) && search.members().contains(player)));
	}

	private static List<Route> read() throws IOException
	{
		final var sites = PhantomCatacombs.read(Path.of("data/L2HubCatacombs.xml"));
		return PhantomCatacombTravel.read(Path.of("data/L2HubCatacombTravel.xml"), sites);
	}

	private static void load(long now)
	{
		if ((_catalog == null) && !_loading && (now >= _retry))
		{
			_loading = true;
			_retry = now + 60000;
			ThreadPool.execute(() ->
			{
				try
				{
					_catalog = read();
					LOGGER.info("Catacombs: sites=" + _catalog.size());
				}
				catch (IOException | RuntimeException e)
				{
					LOGGER.log(Level.WARNING, "Catacombs: catalog unavailable", e);
				}
				finally
				{
					_loading = false;
				}
			});
		}
	}

	private static boolean inTown(Player p)
	{
		return (World.getPlayer(p.getObjectId()) == p) && !busy(p) && (p.getLevel() >= PhantomHuntersConfig.HUNTER_SEVEN_SIGNS_LEVEL)
			&& PhantomHunterManager.getInstance().townForCatacombs(p) && !p.isInParty() && p.isInsideZone(ZoneId.TOWN)
			&& !p.isIn7sDungeon() && !p.isInStoreMode() && !p.isCursedWeaponEquipped() && !p.isCastingNow()
			&& !p.isAttackingNow() && !p.isMoving()
			&& PhantomCatacombKit.ready(p) && PhantomCatacombRun.controlled(p);
	}

	private static boolean available(Player p)
	{
		return inTown(p) && !PhantomHunterLoot.pressured(p);
	}

	private static boolean compatible(Player leader, Player p)
	{
		if ((Math.abs(leader.getLevel() - p.getLevel()) > 5) || (leader.calculateDistance2D(p) > PhantomGates.RANGE) ||
			PhantomCompat.atWar(leader.getClan(), p.getClan()))
		{
			return false;
		}
		final int a = PhantomCompat.sevenSignsCabal(leader);
		final int b = PhantomCompat.sevenSignsCabal(p);
		return (a == b) || (a == 0) || (b == 0);
	}

	/** У многих после покупок остаётся 5–15 секунд до ухода. Результат забирается на личном тике,
	 * а не через ещё один полный интервал сбора всей группы. */
	private static void finish(Pending pending, long now)
	{
		if (pending != _pending)
		{
			return;
		}
		_pending = null;
		final Ready route = pending.answer().getNow(null);
		if (enabled() && (route != null) && pending.members().stream().allMatch(PhantomCatacombHunt::available) &&
			begin(pending.members(), route, now))
		{
			LOGGER.info("Catacombs: booked " + route.plan().area().id() + ", members=" + pending.members().size() +
				", checked=" + (now - pending.started()) + " ms");
		}
	}

	/** На общем тике после рейдов и Камалоки. До записи ждём ответ на поиск дороги только короткое время. */
	static void control(List<Player> free, long now)
	{
		if (!enabled() && !actual() && (_pending == null))
		{
			return;
		}
		for (Player p : List.copyOf(RUNS.keySet()))
		{
			if (!p.isOnline() || (World.getPlayer(p.getObjectId()) != p))
			{
				leaving(p);
			}
		}
		INTERRUPTED.keySet().removeIf(p -> !p.isOnline() || (World.getPlayer(p.getObjectId()) != p));
		for (Player p : List.copyOf(RETURNING.keySet()))
		{
			if (!p.isOnline() || (World.getPlayer(p.getObjectId()) != p))
			{
				leaving(p);
			}
		}
		for (Player p : List.copyOf(VISITS.keySet()))
		{
			if (!p.isOnline() || (World.getPlayer(p.getObjectId()) != p))
			{
				leaving(p);
			}
		}
		final Pending waiting = _pending;
		if (waiting != null)
		{
			if (enabled() && !waiting.answer().isDone() && (now - waiting.started() < 20000))
			{
				return;
			}
			finish(waiting, now);
		}
		if (!enabled())
		{
			return;
		}
		load(now);
		if ((_catalog == null) || (now < _nextSearch))
		{
			return;
		}
		_nextSearch = now + 10000;
		NEXT.values().removeIf(t -> t <= now);
		NEXT_VISIT.values().removeIf(t -> t <= now);
		UNAVAILABLE.values().removeIf(t -> t <= now);
		final List<Player> town = new ArrayList<>();
		for (Player p : free)
		{
			if (inTown(p))
			{
				town.add(p);
			}
		}
		for (Player p : List.copyOf(town))
		{
			if (VISITS.size() >= 3)
			{
				break;
			}
			// Полчаса до следующей охоты и полный мешок не мешают сдать добычу после возвращения.
			if (NEXT_VISIT.containsKey(p.getObjectId()))
			{
				continue;
			}
			final var visit = PhantomSealVisit.ask(p, _catalog, now);
			if (visit != null)
			{
				VISITS.put(p, visit);
				town.remove(p);
				free.remove(p);
				NEXT_VISIT.put(p.getObjectId(), now + 60000);
				NEXT.merge(p.getObjectId(), now + 60000, Math::max);
			}
		}
		town.removeIf(p -> NEXT.containsKey(p.getObjectId()) || PhantomHunterLoot.pressured(p));
		if (town.size() < 2)
		{
			return;
		}
		// Не задерживаем одиночку в городе и не закрываем ей набор в следующем такте.
		// За один проход пробуем одного ведущего. Первый в списке может быть без пары.
		final Player leader = town.remove(Math.floorMod(_nextLeader++, town.size()));
		final List<Player> members = new ArrayList<>();
		members.add(leader);
		town.sort(Comparator.comparingInt(p -> Math.abs(leader.getLevel() - p.getLevel())));
		for (Player p : town)
		{
			if ((members.size() < 9) && compatible(leader, p))
			{
				members.add(p);
			}
		}
		// В High Five все носители камней относятся к групповым целям (groupOnly).
		// Если нет общего маршрута, ведущий не платит за поездку в одиночку.
		if (members.size() < 2)
		{
			return;
		}
		NEXT.put(leader.getObjectId(), now + 60000);
		final var week = PhantomDungeonPass.week();
		final var offers = PhantomCatacombSurvey.offers(_catalog, members, week, UNAVAILABLE.keySet());
		if (offers.isEmpty())
		{
			return;
		}
		final var request = PhantomCatacombSurvey.request(members, week, offers);
		final CompletableFuture<Ready> response = new CompletableFuture<>();
		_pending = new Pending(List.copyOf(members), response, now);
		free.removeAll(members);
		ThreadPool.execute(() ->
		{
			final long start = System.nanoTime();
			try
			{
				response.complete(PhantomCatacombSurvey.find(request));
			}
			catch (RuntimeException e)
			{
				LOGGER.log(Level.WARNING, "Catacombs: route", e);
				response.complete(null);
			}
			LOGGER.info("Catacombs: survey actor=" + leader.getObjectId() + ", found=" + (response.getNow(null) != null) +
				", ms=" + ((System.nanoTime() - start) / 1000000));
		});
	}

	/** Все условия клиента и все кошельки проверяются до покупки первого флакона. */
	static boolean begin(List<Player> players, Ready ready, long now)
	{
		if (players.isEmpty() || (players.size() > 9) || !enabled() || !ready.week().equals(PhantomDungeonPass.week()))
		{
			return false;
		}
		final Player leader = players.getFirst();
		final Set<Integer> ids = new LinkedHashSet<>();
		final List<PhantomCatacombKit.Purchase> prices = new ArrayList<>();
		final var offer = ready.offer();
		if (!(World.findObject(offer.objectId()) instanceof Npc keeper) || !keeper.isSpawned() || keeper.isDead())
		{
			return false;
		}
		for (Player p : players)
		{
			if (!ids.add(p.getObjectId()) || busy(p) || p.isInParty() || !PhantomCatacombRun.controlled(p) ||
				((p != leader) && !compatible(leader, p)) || !PhantomDungeonPass.admitted(p, offer.route().site(), ready.week()))
			{
				return false;
			}
			final var path = ready.approach().get(p.getObjectId());
			if ((path == null) || (PhantomCatacombWalk.gap(PhantomCatacombWalk.position(p), path.getFirst()) > 128))
			{
				return false;
			}
			if ((offer.fare() != null) && !offer.fare().matches(p, keeper))
			{
				return false;
			}
			final var ticket = offer.tickets().get(p.getObjectId());
			if ((offer.fare() == null) && ((ticket == null) || !ticket.valid(ready.week(), PhantomDungeonPass.visitor(p),
				keeper.getId(), p.getAncientAdena(), offer.route().shore(), offer.route().fares())))
			{
				return false;
			}
			final var order = PhantomCatacombKit.quote(p, ready.water(), PhantomCatacombRun.TICK, offer.reserve());
			if (order == null)
			{
				return false;
			}
			prices.add(order);
		}
		final Group group = new Group(leader.getObjectId(), ids);
		final Room goal = Room.of(offer.route().site(), ready.plan().area());
		final Room second = ready.alternate() == null ? null : Room.of(offer.route().site(), ready.alternate().area());
		final var claim = ROOMS.choose(goal, second, group, now);
		if (claim == null)
		{
			UNAVAILABLE.put(goal.area(), now + 60000);
			return false;
		}
		final Ready selected = claim.room.equals(goal) ? ready : ready.change();
		boolean started = false;
		Party party = null;
		try
		{
			for (int i = 0; i < players.size(); i++)
			{
				final var price = prices.get(i);
				if ((price.count() > 0) && !price.pay(players.get(i), ready.water(), PhantomCatacombRun.TICK))
				{
					return false;
				}
			}
			for (Player member : players)
			{
				PhantomHunterManager.getInstance().catacombStarts(member);
				member.setRunning();
			}
			if (players.size() > 1)
			{
				party = new Party(leader, ((leader.getObjectId() & 1) == 0) ?
					PartyDistributionType.RANDOM_INCLUDING_SPOIL : PartyDistributionType.BY_TURN_INCLUDING_SPOIL);
				leader.setParty(party);
				for (Player member : players)
				{
					if (member != leader)
					{
						member.joinParty(party);
						if (member.getParty() != party)
						{
							return false;
						}
					}
				}
			}
			final var run = new PhantomCatacombRun(ROOMS, claim, party, players, selected, now);
			for (Player member : players)
			{
				RUNS.put(member, run);
				NEXT.put(member.getObjectId(), now + (30 * 60000L));
			}
			started = true;
			return true;
		}
		finally
		{
			if (!started)
			{
				ROOMS.release(claim);
				if (party != null)
				{
					for (Player member : players)
					{
						if ((member.getParty() == party) && PhantomCatacombRun.controlled(member))
						{
							member.leaveParty();
						}
					}
				}
			}
		}
	}

	private static double distance(Route route, Point at)
	{
		final var site = route.site();
		if (site.areas().stream().anyMatch(area -> area.contains(at)))
		{
			return 0;
		}
		return PhantomCatacombWalk.gap(site.exit().at(), at);
	}

	/** Даже при отключённом ключе сначала заканчиваем прерванный переход. */
	static void restored(Player player)
	{
		final int previous = PhantomCatacombRun.saved(player);
		if ((previous == 0) || busy(player) || PhantomGuests.is(player))
		{
			return;
		}
		// Смерть могла быть записана в подземелье, а возрождение при входе уже прошло в городе.
		// После воскрешения на месте ещё предстоит выйти через своего привратника.
		if (!PhantomCatacombRun.controlled(player) || player.isTeleporting())
		{
			INTERRUPTED.put(player, 0L);
			return;
		}
		if (player.isInsideZone(ZoneId.TOWN) && !PhantomCatacombWalk.wet(player))
		{
			PhantomCatacombRun.home(player);
			return;
		}
		final Point at = PhantomCatacombWalk.position(player);
		final int gate = Math.abs(previous);
		final int objectId = player.getObjectId();
		final var list = new CompletableFuture<WayHome>();
		if (RETURNING.putIfAbsent(player, list) != null)
		{
			return;
		}
		ThreadPool.execute(() ->
		{
			try
			{
				final List<Route> routes = _catalog == null ? read() : _catalog;
				final Route route = routes.stream().filter(t -> gate == t.site().entrance().id()).findFirst()
					.orElseGet(() -> routes.stream().min(Comparator.comparingDouble(t -> distance(t, at))).orElseThrow());
				final var swim = PhantomCatacombSwim.plan(new PhantomCatacombGeo(), route);
				list.complete(new WayHome(route, swim));
			}
			catch (IOException | RuntimeException e)
			{
				LOGGER.log(Level.WARNING, "Catacombs: cannot restore " + objectId, e);
				list.complete(null);
			}
		});
	}

	static void leaving(Player player)
	{
		if (player != null)
		{
			final Pending waiting = _pending;
			if ((waiting != null) && waiting.members().contains(player))
			{
				_pending = null;
			}
			final var visit = VISITS.remove(player);
			if (visit != null)
			{
				visit.cancel();
			}
			RETURNING.remove(player);
			INTERRUPTED.remove(player);
			final var run = RUNS.remove(player);
			if (run != null)
			{
				run.remove(player);
			}
		}
	}

	static Drive drive(Player player, long now)
	{
		final Pending waiting = _pending;
		if ((waiting != null) && waiting.members().contains(player))
		{
			if (enabled() && !waiting.answer().isDone() && (now - waiting.started() < 20000) && PhantomCatacombRun.controlled(player))
			{
				return Drive.LEADS;
			}
			finish(waiting, now);
		}
		final var visit = VISITS.get(player);
		if (visit != null)
		{
			if (visit.drive(now, enabled()))
			{
				return Drive.LEADS;
			}
			visit.cancel();
			VISITS.remove(player, visit);
			return PhantomTownStop.needsReload(player) ? Drive.LEADS : Drive.FREE;
		}
		final Long retry = INTERRUPTED.get(player);
		if (retry != null)
		{
			if (!PhantomCatacombRun.controlled(player))
			{
				return Drive.FREE;
			}
			if ((retry > now) || player.isTeleporting())
			{
				return Drive.LEADS;
			}
			if (INTERRUPTED.remove(player, retry))
			{
				restored(player);
			}
		}
		final var pending = RETURNING.get(player);
		if (pending != null)
		{
			if (!PhantomCatacombRun.controlled(player))
			{
				if (RETURNING.remove(player, pending))
				{
					INTERRUPTED.put(player, 0L);
				}
				return Drive.FREE;
			}
			if (!pending.isDone())
			{
				return Drive.LEADS;
			}
			final var next = pending.getNow(null);
			if ((next == null) || ((next.swim() == null) && PhantomCatacombWalk.wet(player)))
			{
				if (RETURNING.remove(player, pending))
				{
					INTERRUPTED.put(player, now + 30000);
					LOGGER.warning("Catacombs: no safe path to restore " + player.getObjectId());
				}
				return Drive.LEADS;
			}
			// На рабочем потоке разведки считаем только дорогу. За это время охотник мог
			// закончить перелёт или сменить сторону ворот.
			final var run = new PhantomCatacombRun(player, next.route(), next.swim(), now);
			if (!RETURNING.remove(player, pending))
			{
				return Drive.FREE;
			}
			RUNS.put(player, run);
		}
		final var run = RUNS.get(player);
		if (run == null)
		{
			return Drive.FREE;
		}
		final Drive status;
		try
		{
			status = switch (run.drive(player, now, enabled()))
			{
				case LEADS -> Drive.LEADS;
				case FREE -> Drive.FREE;
				case TOWN -> Drive.TOWN;
				case RETURN -> Drive.RETURN;
			};
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "Catacombs: " + player.getObjectId(), e);
			run.cancel("прервано действие");
			return Drive.LEADS;
		}
		if (status != Drive.LEADS)
		{
			leaving(player);
			if ((status == Drive.FREE) && player.isOnline() && (World.getPlayer(player.getObjectId()) == player) &&
				(PhantomCatacombRun.saved(player) != 0))
			{
				INTERRUPTED.put(player, 0L);
			}
		}
		return status;
	}
}
