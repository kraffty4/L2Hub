// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombMarch.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombProvision.Dive;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombProvision.Swimmer;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Claim;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Group;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Presence;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSurvey.Ready;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Passage;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombWalk.Move;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Gate;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Путь одной группы. Никакой общей телепортации и выдачи флага подземелья от имени лидера. */
final class PhantomCatacombRun
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCatacombRun.class.getName());
	private static final String TRAVEL = "L2HubCatacombReturn";
	static final long TICK = 2000;
	private final PhantomCatacombRooms _rooms;
	private Claim _claim;
	private final Group _team;
	private final PhantomCatacombMarch _march;
	private final Map<Integer, Walker> _party = new HashMap<>();
	private final Party _formed;
	private final Route _route;
	private final Passage _water;
	private Ready _ready;
	private boolean _approaching;
	private final long _start;
	private long _lastCheck;
	private long _inRoom;
	private volatile PhantomCatacombBattle _battle;
	private boolean _entered;
	private String _reason;

	enum Drive
	{
		LEADS, TOWN, RETURN, FREE
	}

	private static final class Walker
	{
		final Player player;
		final PhantomCatacombWalk walk = new PhantomCatacombWalk();
		Step step;
		long since;
		long drank;
		boolean recover;
		long retryExit;
		CompletableFuture<PhantomCatacombRoads.Leg> exit;

		Walker(Player actor)
		{
			player = actor;
		}
	}

	PhantomCatacombRun(PhantomCatacombRooms rooms, Claim claim, Party formed, List<Player> players, Ready ready, long now)
	{
		_rooms = rooms;
		_claim = claim;
		_team = claim.team;
		_formed = formed;
		_ready = ready;
		_route = ready.offer().route();
		_water = ready.water();
		_start = now;
		_march = new PhantomCatacombMarch(_team, ready.week());
		for (Player member : players)
		{
			_party.put(member.getObjectId(), new Walker(member));
		}
		if (!_party.keySet().equals(_team.ids()))
		{
			throw new IllegalArgumentException("Состав изменился до выхода");
		}
	}

	/** Восстановление не пересоздаёт пати, не даёт денег и не возобновляет охоту. */
	PhantomCatacombRun(Player player, Route route, Passage water, long now)
	{
		_rooms = null;
		_claim = null;
		_team = new Group(player.getObjectId(), Set.of(player.getObjectId()));
		_formed = null;
		_ready = null;
		_route = route;
		_water = water;
		_start = now;
		_march = new PhantomCatacombMarch(_team, PhantomDungeonPass.week());
		final Walker walker = new Walker(player);
		walker.recover = true;
		_party.put(player.getObjectId(), walker);
		_march.resume(player.getObjectId(), player.isIn7sDungeon(), PhantomCatacombWalk.wet(player),
			saved(player) < 0, nearGate(player));
	}

	static int saved(Player player)
	{
		return player.getVariables().getInt(TRAVEL, 0);
	}

	private int gate()
	{
		return _route.site().entrance().id();
	}

	/** Уже оказался на суше в городе после штатного воскрешения. Сам вход разрешает только привратник. */
	static void home(Player p)
	{
		if ((saved(p) != 0) && controlled(p) && p.isInsideZone(ZoneId.TOWN) && !p.isTeleporting() && !PhantomCatacombWalk.wet(p))
		{
			if (p.isIn7sDungeon())
			{
				PhantomCompat.leave7sDungeon(p);
			}
			mark(p, 0);
		}
	}

	private static void mark(Player p, int number)
	{
		if (number == saved(p))
		{
			return;
		}
		if (number == 0)
		{
			// Прежде чем снять метку, запишем сушу. Иначе в базе можно остаться в воде без пути назад.
			PhantomCompat.store(p);
			p.getVariables().remove(TRAVEL);
		}
		else
		{
			p.getVariables().set(TRAVEL, number);
		}
		// В High Five PlayerVariables.storeMe откладывает первую запись на минуту.
		// Даже после Player.store и падения игры координаты и знак пути могут разойтись.
		p.getVariables().saveNow();
	}

	private static boolean close(Player actor, Point point, int horizontal, int vertical)
	{
		return (Math.abs(actor.getZ() - point.z()) <= vertical) &&
			(Math.hypot(actor.getX() - point.x(), actor.getY() - point.y()) <= horizontal);
	}

	private boolean nearGate(Player actor)
	{
		return close(actor, _route.site().entrance().at(), 500, 160) || close(actor, _route.site().exit().to(), 500, 160);
	}

	static boolean controlled(Player actor)
	{
		return (actor != null) && (actor.getInstanceId() == 0) && actor.isOnline() && !actor.isAlikeDead() &&
			!PhantomGuests.is(actor) && !PhantomPilot.active(actor) && !PhantomCompanionManager.living(actor) &&
			PhantomHunterManager.getInstance().isHunter(actor) && !PhantomHunterLoot.hasHumanParty(actor);
	}

	private boolean together()
	{
		if (_party.size() != _team.ids().size())
		{
			return false;
		}
		for (Walker w : _party.values())
		{
			final Player p = w.player;
			if ((World.getPlayer(p.getObjectId()) != p) || !controlled(p) || (p.getParty() != _formed))
			{
				return false;
			}
		}
		return (_formed == null) || ((_formed.getLeader().getObjectId() == _team.leader()) &&
			(_formed.getMembers().size() == _party.size()));
	}

	private boolean occupied(PhantomCatacombPlan plan)
	{
		if (_ready == null)
		{
			return false;
		}
		final var area = plan.area();
		final List<Presence> present = new ArrayList<>();
		for (Walker w : _party.values())
		{
			if (!w.player.isIn7sDungeon())
			{
				continue;
			}
			for (Player seen : World.getVisibleObjectsInRange(w.player, Player.class, 3200))
			{
				if (!_team.ids().contains(seen.getObjectId()))
				{
					present.add(new Presence(seen.getObjectId(), PhantomCatacombWalk.position(seen), seen.isOnline() && !seen.isDead()));
				}
			}
		}
		return PhantomCatacombRooms.occupied(area, _team, present);
	}

	private void check(long now, boolean enabled)
	{
		if ((_march.reason() == null) && (!enabled || (now - _lastCheck >= TICK / 2)))
		{
			_lastCheck = now;
			_march.validate(enabled, together() ? _team : null, PhantomDungeonPass.week());
			if ((_rooms != null) && (_march.reason() == null))
			{
				boolean busy = occupied(_ready.plan());
				final Ready alternate = _approaching || !busy ? null : _ready.change();
				if (alternate != null)
				{
					final var next = PhantomCatacombRooms.Room.of(_route.site(), alternate.plan().area());
					final Claim replacement = _rooms.change(_claim, next, occupied(alternate.plan()), now);
					if (replacement != null)
					{
						LOGGER.info("Catacombs: change " + _claim.room.area() + " to " + next.area());
						_claim = replacement;
						_ready = alternate;
						busy = false;
					}
				}
				if (!_rooms.renew(_claim, _team, busy, now))
				{
					_march.cancel("зал занят");
				}
			}
		}
		if ((_march.reason() != null) && (_reason == null))
		{
			_reason = _march.reason();
			if (_rooms != null)
			{
				_rooms.clearPassage(_claim);
			}
			LOGGER.info("Catacombs: back gate=" + gate() + ", party=" + _team.leader() + ", reason=" + _reason);
		}
	}

	void killed(Monster mob)
	{
		final var battle = _battle;
		if (battle != null)
		{
			battle.killed(mob, System.currentTimeMillis());
		}
	}

	synchronized boolean sweepable(Player player, Monster mob)
	{
		return (_battle != null) && (_march.reason() == null) && (_march.step(player.getObjectId()) == Step.HUNT) &&
			controlled(player) && _battle.sweepable(player, mob);
	}

	synchronized void cancel(String reason)
	{
		_march.cancel(reason);
	}

	synchronized void remove(Player player)
	{
		final int id = player.getObjectId();
		final Walker w = _party.get(id);
		if ((w == null) || (w.player != player))
		{
			return;
		}
		_march.release(id);
		_party.remove(id);
		if (_party.isEmpty() && (_rooms != null))
		{
			_rooms.release(_claim);
		}
		if ((_formed != null) && (player.getParty() == _formed) && player.isOnline() &&
			!PhantomCompanionManager.living(player) && !PhantomPilot.active(player) && !PhantomHunterLoot.hasHumanParty(player))
		{
			player.leaveParty();
		}
	}

	private Npc gateNpc(boolean enter)
	{
		final Gate gate = enter ? _route.site().entrance() : _route.site().exit();
		for (var spawn : SpawnTable.getInstance().getSpawns(gate.id()))
		{
			for (Npc npc : spawn.getSpawnedNpcs())
			{
				if (npc.isSpawned() && !npc.isDead() && (npc.getInstanceId() == 0) &&
					(PhantomCatacombWalk.gap(gate.at(), PhantomCatacombSurvey.point(npc)) < 100))
				{
					return npc;
				}
			}
		}
		return null;
	}

	private void board(Player player)
	{
		final int id = player.getObjectId();
		final var offer = _ready.offer();
		if (!(World.findObject(offer.objectId()) instanceof Npc keeper) || !keeper.canInteract(player) ||
			!PhantomDungeonPass.admitted(player, _route.site(), _ready.week()) || !_march.request(id, Step.PAY))
		{
			cancel("не удалось обратиться к хранителю");
			return;
		}
		final PhantomDungeonPass pass = new PhantomDungeonPass(player, keeper);
		final long ordinary = player.getAdena();
		final long ancient = player.getAncientAdena();
		final var result = offer.fare() == null ? pass.toShore(_route, offer.tickets().get(id)) : pass.toLand(offer.fare());
		LOGGER.info("Catacombs: fare gate=" + gate() + ", actor=" + id + ", npc=" + keeper.getId() + ", " + result +
			", adena=" + (ordinary - player.getAdena()) + ", ancient=" + (ancient - player.getAncientAdena()));
		if (result == PhantomDungeonPass.Result.REQUESTED)
		{
			mark(player, gate());
			_march.sent(id, Step.PAY);
		}
		else
		{
			cancel("отказ при перелёте");
		}
	}

	private boolean prepared()
	{
		final List<Swimmer> line = new ArrayList<>();
		for (Walker w : _party.values())
		{
			final Player p = w.player;
			line.add(new Swimmer(p.getObjectId(), controlled(p), !PhantomCatacombWalk.wet(p) && !p.isMoving() &&
				!p.isCastingNow(), PhantomCatacombKit.breath(p), PhantomCatacombKit.bottles(p)));
		}
		return PhantomCatacombProvision.ready(List.copyOf(_team.ids()), line, _water, TICK, false);
	}

	private void prepare(Walker w, boolean back, long now)
	{
		final Player p = w.player;
		// Перед спуском не бросаем товарища на берегу. Как и при выходе, после
		// 30 секунд ожидания отменяем план. У выхода под ударами можно плыть.
		if (!back && p.isInCombat() && ((now - w.since) >= 30000))
		{
			cancel("бой перед заплывом");
			return;
		}
		if (p.isCastingNow() || w.walk.waitForMove(p, now) || (!back && p.isInCombat()))
		{
			return;
		}
		final Step step = back ? Step.AIR : Step.BREATHE;
		final Dive state = PhantomCatacombKit.prepare(p, _water, TICK, back);
		if (state == Dive.READY)
		{
			if (back || prepared())
			{
				_march.arrived(p.getObjectId(), step);
			}
		}
		else if (w.drank > 0)
		{
			if (now - w.drank > 15000)
			{
				cancel("не появился эффект дыхания");
			}
		}
		else if ((state == Dive.USE) && PhantomCatacombKit.drink(p, _water, TICK, back))
		{
			w.drank = now;
		}
		else
		{
			cancel("не хватает дыхания или запаса");
		}
	}

	private void cross(Walker w, boolean enter, long now)
	{
		final Player player = w.player;
		final int id = player.getObjectId();
		if (!enter && (now < w.retryExit))
		{
			return;
		}
		final Npc npc = gateNpc(enter);
		final Step step = enter ? Step.GATE : Step.LEAVE;
		if (npc == null)
		{
			cancel("нет привратника");
			return;
		}
		if (player.isCastingNow() || w.walk.waitForMove(player, now) || (enter && player.isInCombat()))
		{
			return;
		}
		if (!npc.canInteract(player))
		{
			if (w.walk.go(player, List.of(PhantomCatacombSurvey.point(npc)), false, now) == Move.BLOCKED)
			{
				cancel("недоступен привратник");
				w.walk.begin();
				w.retryExit = now + 10000;
			}
			return;
		}
		if (!_march.request(id, step))
		{
			return;
		}
		final var result = new PhantomDungeonPass(player, npc).through(_route.site(), enter, PhantomDungeonPass.week());
		LOGGER.info("Catacombs: " + (enter ? "enter " : "exit ") + gate() + ", actor=" + id + ", " + result);
		if (result == PhantomDungeonPass.Result.REQUESTED)
		{
			mark(player, enter ? gate() : -gate());
			_march.sent(id, step);
		}
		else
		{
			if (!enter && (result == PhantomDungeonPass.Result.REFUSED) && player.isIn7sDungeon() && _march.exitRefused(id))
			{
				w.retryExit = now + 10000;
			}
			cancel("отказ у привратника");
		}
	}

	private void travel(Walker w, List<Point> path, boolean water, long now)
	{
		final Player p = w.player;
		final Step which = w.step;
		if (w.recover && water)
		{
			if ((which == Step.BACK) && !nearGate(p) && PhantomCatacombWalk.ashore(p, _route.shore()))
			{
				LOGGER.info("Catacombs: restored on shore, gate=" + gate() + ", actor=" + p.getObjectId());
				_march.arrived(p.getObjectId(), Step.BACK);
				return;
			}
			if (!w.walk.resume(PhantomCatacombWalk.position(p), path))
			{
				cancel("изменилось место входа");
				return;
			}
			w.recover = false;
		}
		final Move result = w.walk.go(p, path, water, now);
		if (result == Move.ARRIVED)
		{
			if (water)
			{
				final boolean home = which == Step.BACK;
				if ((home && !close(p, _route.shore(), 150, 256)) || (!home && !nearGate(p)))
				{
					cancel("не подтверждён выход на берег");
					return;
				}
				LOGGER.info("Catacombs: dry " + which + ", gate=" + gate() + ", actor=" + p.getObjectId() +
					", bottles=" + PhantomCatacombKit.bottles(p));
			}
			_march.arrived(p.getObjectId(), which);
		}
		else if (result == Move.BLOCKED)
		{
			cancel("путь перекрыт на " + which);
			if (p.isMoving())
			{
				p.stopMove(null);
			}
			w.walk.begin();
			w.recover = water;
			if (which == Step.TO_EXIT)
			{
				w.exit = null;
			}
		}
	}

	private void toExit(Walker w, long now)
	{
		final Player p = w.player;
		if (p.isCastingNow() || w.walk.waitForMove(p, now))
		{
			return;
		}
		final Npc npc = gateNpc(false);
		if ((npc != null) && npc.canInteract(p))
		{
			_march.arrived(p.getObjectId(), Step.TO_EXIT);
			return;
		}
		if (w.exit == null)
		{
			final Point at = PhantomCatacombWalk.position(p);
			final CompletableFuture<PhantomCatacombRoads.Leg> answer = new CompletableFuture<>();
			w.exit = answer;
			ThreadPool.execute(() ->
			{
				try
				{
					answer.complete(PhantomCatacombRoads.toExit(new PhantomCatacombGeo(), _route.site(), at));
				}
				catch (RuntimeException e)
				{
					LOGGER.warning("Catacombs: " + e);
					answer.complete(null);
				}
			});
			return;
		}
		if (!w.exit.isDone())
		{
			return;
		}
		final var path = w.exit.getNow(null);
		if (path == null)
		{
			if ((now - w.since) >= 15000)
			{
				LOGGER.warning("Catacombs: exit blocked at " + gate() + ", actor=" + p.getObjectId());
				w.exit = null;
				w.since = now;
			}
			return;
		}
		travel(w, path.points(), false, now);
	}

	private void reset(Walker w, Step next, long now)
	{
		w.step = next;
		w.since = now;
		w.drank = 0;
		w.retryExit = 0;
		if (next != Step.HUNT)
		{
			w.walk.begin();
		}
	}

	/** Один ход одного персонажа. При передаче управления человеку к этому персонажу больше не обращаемся. */
	synchronized Drive drive(Player p, long now, boolean enabled)
	{
		final int id = p.getObjectId();
		final Walker w = _party.get(id);
		if ((w == null) || (w.player != p) || !controlled(p))
		{
			cancel("персонаж вышел из управления");
			return Drive.FREE;
		}
		check(now, enabled);
		if (p.isTeleporting())
		{
			// У пешки нет сетевого клиента, который прислал бы Appearing.
			p.onTeleported();
			return Drive.LEADS;
		}
		Step step = _march.step(id);
		if ((step == Step.OUT) && !p.isIn7sDungeon() && nearGate(p))
		{
			_march.arrived(id, Step.OUT);
			step = _march.step(id);
		}
		if ((_march.reason() == null) && (now - _start > 30 * 60000L))
		{
			cancel("истекло время похода");
		}
		if ((_march.reason() == null) && (w.step == step) && (step != Step.HUNT) && (now - w.since > 6 * 60000L))
		{
			cancel("задержка на " + step);
		}
		if ((_march.reason() == null) && ((step == Step.APPROACH) || (step == Step.HUNT)) && !p.isIn7sDungeon())
		{
			cancel("персонаж вышел из подземелья");
		}
		if (_march.reason() != null)
		{
			if (p.isIn7sDungeon())
			{
				PhantomCatacombHunt.returning(gate(), now);
			}
			step = _march.recall(id, p.isIn7sDungeon(), PhantomCatacombWalk.wet(p), nearGate(p));
		}
		if (w.step != step)
		{
			reset(w, step, now);
		}
		if (_march.waiting(id))
		{
			return Drive.LEADS;
		}
		switch (step)
		{
			case MEET ->
			{
				if ((World.findObject(_ready.offer().objectId()) instanceof Npc keeper) && keeper.canInteract(p))
				{
					_march.arrived(id, Step.MEET);
				}
				else
				{
					travel(w, _ready.approach().get(id), false, now);
				}
			}
			case PAY -> board(p);
			case FLIGHT ->
			{
				if (close(p, _ready.offer().landing(), 250, 400))
				{
					_march.arrived(id, step);
				}
				else if (now - w.since > 6000)
				{
					cancel("не подтверждена высадка");
				}
			}
			case LAND -> travel(w, _ready.land(), false, now);
			case BREATHE -> prepare(w, false, now);
			case SWIM -> travel(w, _water.into().stops(), true, now);
			case GATE ->
			{
				if (_rooms.pass(_claim, now))
				{
					cross(w, true, now);
				}
			}
			case THROUGH ->
			{
				if (p.isIn7sDungeon() && close(p, _route.site().entrance().to(), 250, 128))
				{
					_march.arrived(id, Step.THROUGH);
				}
				else if (now - w.since > 6000)
				{
					cancel("не подтверждён вход");
				}
			}
			case APPROACH ->
			{
				if (!enabled)
				{
					cancel("отбой до зала");
				}
				else
				{
					_approaching = true;
					travel(w, _ready.plan().approach(), false, now);
				}
			}
			case HUNT ->
			{
				if (!_entered)
				{
					_entered = true;
					_inRoom = now;
					_rooms.clearPassage(_claim);
					LOGGER.info("Catacombs: room=" + _claim.room.area() + ", gate=" + gate() + ", group=" +
						_team.ids().size() + ", elapsed=" + (now - _start));
				}
				hunt(w, now);
			}
			case TO_EXIT ->
			{
				if ((_battle == null) || _battle.leaving(p, now))
				{
					toExit(w, now);
				}
			}
			case LEAVE -> cross(w, false, now);
			case OUT ->
			{
				if (now - w.since > 6000)
				{
					cancel("не подтверждён выход");
				}
			}
			case AIR ->
			{
				if ((_water == null) || ((now - w.since > 30000) && !PhantomCatacombWalk.wet(p) && !p.isInCombat()))
				{
					// Уже снаружи, но шахта непроходима или пропал запас. В город с суши по правилам обычной охоты.
					LOGGER.warning("Catacombs: shore unreachable after the gate, actor=" + id);
					mark(p, 0);
					return Drive.RETURN;
				}
				prepare(w, true, now);
			}
			case BACK -> travel(w, _water.back().stops(), true, now);
			case HOME ->
			{
				if (p.isIn7sDungeon() || PhantomCatacombWalk.wet(p))
				{
					return Drive.LEADS;
				}
				mark(p, 0);
				if (p.isInCombat())
				{
					// На суше снова действует обычный ИИ охоты. Иначе под непрерывными
					// ударами ни защиты, ни выхода из уже отменённого похода не будет.
					return Drive.FREE;
				}
				LOGGER.info("Catacombs: home gate=" + gate() + ", actor=" + id + ", room=" + _entered + ", seconds=" +
					((now - _start) / 1000) + ", adena=" + p.getAdena() + ", ancient=" + p.getAncientAdena());
				return p.isInsideZone(ZoneId.TOWN) ? Drive.TOWN : Drive.RETURN;
			}
			case FREE ->
			{
				return Drive.FREE;
			}
		}
		return Drive.LEADS;
	}

	private void hunt(Walker w, long now)
	{
		if (_battle == null)
		{
			final Map<Player, List<Point>> positions = new HashMap<>();
			for (Walker member : _party.values())
			{
				positions.put(member.player, member.walk.trail(_ready.plan().shelterIndex()));
			}
			_battle = new PhantomCatacombBattle(_ready.plan().area(), _team, positions, _inRoom);
		}
		final String stop = _battle.hunt(w.player, now);
		if (stop != null)
		{
			cancel(stop);
		}
	}
}
