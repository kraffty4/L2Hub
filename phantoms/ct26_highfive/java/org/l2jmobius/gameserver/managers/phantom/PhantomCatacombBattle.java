// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Chest;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFight.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFight.Enemy;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFight.Member;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFight.Pace;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Group;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombWalk.Move;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/**
 * Один зал одной группы. Позиции, здоровье и мана снимаются в начале такта.
 * Общая цель выбирается один раз. Персонажи применяют свои навыки и подбирают настоящие вещи.
 */
final class PhantomCatacombBattle
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCatacombBattle.class.getName());
	private static final long TICK = PhantomCatacombRun.TICK;
	private final Area _room;
	private final Group _team;
	private final List<Player> _players;
	private final Map<Player, Track> _tracks = new LinkedHashMap<>();
	private final PhantomCatacombGeo _geo = new PhantomCatacombGeo();
	private final long _start;
	private long _observed;
	private long _active;
	private final PhantomCatacombDrops _drops;
	private long _pause;
	private int _amount;
	private int _kills;
	private int _pulls;
	private int _rests;
	private Monster _target;
	private double _hp;
	private List<Enemy> _near = List.of();
	private boolean _falling;
	private boolean _rest;
	private boolean _looting;
	private String _done;

	private static final class Track
	{
		final Player actor;
		final PhantomTemplate profile;
		final Pace pace = new Pace();
		final List<Point> trail;
		final PhantomCatacombWalk walk = new PhantomCatacombWalk();
		List<Point> reverse;
		double hp;
		double mp;
		boolean safe;
		boolean left;
		boolean toGate;
		long trying;

		Track(Player p, List<Point> path)
		{
			actor = p;
			profile = PhantomData.getInstance().getTemplate(p.getName());
			trail = new ArrayList<>(path);
			hp = p.getCurrentHp();
			mp = p.getCurrentMp();
		}

		void measure(long elapsed, int count, double damage)
		{
			final double health = actor.getCurrentHp();
			final double mana = actor.getCurrentMp();
			pace.sample(elapsed, count, Math.max(0, hp - health), Math.max(0, mp - mana), damage);
			hp = health;
			mp = mana;
		}

		/** Не заменяем путь хордой через угол. Добавляем точки, действительно пройденные этим участником. */
		boolean remember(Area room, PhantomCatacombGeo geo)
		{
			final Point here = PhantomCatacombWalk.position(actor);
			if (trail.isEmpty() || !room.onFloor(here.z()))
			{
				return false;
			}
			final Point last = trail.getLast();
			if (PhantomCatacombWalk.gap(last, here) <= 32)
			{
				return true;
			}
			if (!geo.clear(last, here) || !geo.clear(here, last))
			{
				return false;
			}
			// При возвращении по тем же шагам не тащим всю историю обходов в следующий бой.
			for (int i = trail.size() - 2; i >= 0; i--)
			{
				if (PhantomCatacombWalk.gap(trail.get(i), here) <= 32)
				{
					trail.subList(i + 1, trail.size()).clear();
					return true;
				}
			}
			trail.add(here);
			return true;
		}

		Member member()
		{
			double back = 0;
			for (int i = 1; i < trail.size(); i++)
			{
				back += trail.get(i - 1).distance(trail.get(i));
			}
			return new Member(hp, actor.getMaxHp(), mp, actor.getMaxMp(), PhantomHunterOutfit.isCaster(actor),
				profile.getRole() == PhantomTemplate.Role.HEALER, actor.getRunSpeed(), back, pace);
		}
	}

	PhantomCatacombBattle(Area area, Group team, Map<Player, List<Point>> paths, long now)
	{
		_room = area;
		_drops = new PhantomCatacombDrops(area);
		_team = team;
		_players = paths.keySet().stream().sorted(Comparator.comparingInt(p -> p.getObjectId() == team.leader() ? 0 : p.getObjectId())).toList();
		_start = now;
		_active = now;
		for (Player p : _players)
		{
			final var track = new Track(p, paths.get(p));
			if ((track.profile == null) || track.trail.isEmpty() || !_room.contains(PhantomCatacombWalk.position(p)))
			{
				_done = "нет пройденного пути отвода";
			}
			_tracks.put(p, track);
		}
	}

	/** Событие убийства включает и вторичные цели массовой атаки. */
	void killed(Monster mob, long now)
	{
		if (mob.isDead() && (mob.getInstanceId() == 0))
		{
			_drops.fell(mob.getObjectId(), PhantomCatacombSurvey.point(mob), now);
		}
	}

	/** Этот же отбор нужен внутри PhantomSpoil, где список строится повторно. */
	boolean sweepable(Player member, Monster mob)
	{
		final Point at = PhantomCatacombSurvey.point(mob);
		final Point here = PhantomCatacombWalk.position(member);
		return (_done == null) && !_falling && _team.ids().contains(member.getObjectId()) && member.isIn7sDungeon() &&
			(mob.getInstanceId() == 0) && mob.isDead() && mob.isSweepActive() &&
			(mob.getSpoilerObjectId() == member.getObjectId()) &&
			(belongs(_room, mob) || _drops.sweep(mob.getObjectId(), at, _observed)) &&
			_geo.clear(here, at) && PhantomCatacombFight.quiet(_room, List.of(here, at), _near);
	}

	private boolean ours(Monster mob)
	{
		final var victim = PhantomHunterOutfit.victimOf(mob);
		final Player player = victim == null ? null : victim.asPlayer();
		if (player != null)
		{
			return _team.ids().contains(player.getObjectId());
		}
		for (Player member : _players)
		{
			if (mob.getHating(member) > 0)
			{
				return true;
			}
		}
		return false;
	}

	/** Сундук может оказаться не на том этаже, где стоит его точка генерации. Смотрим, где он сейчас. */
	static boolean belongs(Area area, Monster mob)
	{
		return area.contains(PhantomCatacombSurvey.point(mob)) &&
			((mob instanceof Chest) || area.mobs().stream().anyMatch(m -> m.id() == mob.getId()));
	}

	private Enemy threat(Player leader, Monster mob)
	{
		final Point at = PhantomCatacombSurvey.point(mob);
		final var spawn = mob.getSpawn();
		final var home = spawn == null ? null : spawn.getLocation();
		final var origin = home == null ? at : new Point(home.getX(), home.getY(), home.getZ());
		final int chase = spawn == null ? 0 : spawn.getChaseRange();
		final boolean fighting = PhantomCompanionManager.fighting(mob);
		final boolean ours = fighting && ours(mob);
		final boolean avoid = !ours && (fighting || mob.isRaid() || mob.isRaidMinion() || !mob.isAutoAttackable(leader) ||
			(_room.contains(at) && !belongs(_room, mob)));
		final int aggro = mob.isAggressive() ? Math.min(mob.getAggroRange(), NpcConfig.MAX_AGGRO_RANGE) : 0;
		final boolean reach = _room.onFloor(at.z()) && _geo.clear(PhantomCatacombWalk.position(leader), at);
		return new Enemy(mob.getObjectId(), at, origin, aggro, chase, mob.getCurrentHp(), ours, avoid, reach,
			mob.isChampion() || mob.isRaid() || mob.isRaidMinion() || PhantomCatacombFight.groupOnly(mob.getId()));
	}

	private Map<Integer, Monster> scan()
	{
		final Map<Integer, Monster> visible = new LinkedHashMap<>();
		final Player leader = _players.getFirst();
		for (Player player : _players)
		{
			if (!PhantomCatacombRun.controlled(player) || !player.isIn7sDungeon())
			{
				continue;
			}
			for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, 3200))
			{
				if (!mob.isAlikeDead() && mob.isSpawned() && !mob.isFakePlayer() && (mob.getInstanceId() == 0) && _room.onFloor(mob.getZ()))
				{
					visible.putIfAbsent(mob.getObjectId(), mob);
				}
			}
		}
		final List<Enemy> seen = new ArrayList<>();
		for (Monster mob : visible.values())
		{
			seen.add(threat(leader, mob));
		}
		_near = seen;
		return visible;
	}

	private static void calm(Player p)
	{
		PhantomCompanionManager.calmDown(p);
		if (p.isMoving())
		{
			p.stopMove(null);
		}
		if (p.isSitting())
		{
			p.standUp();
		}
	}

	private boolean pull(long now)
	{
		for (Track track : _tracks.values())
		{
			if (!PhantomCatacombFight.quiet(_room, track.trail, _near))
			{
				return false;
			}
		}
		_falling = true;
		_pause = now;
		_pulls++;
		for (Track track : _tracks.values())
		{
			track.safe = false;
			track.reverse = null;
		}
		return true;
	}

	private void sample(long now)
	{
		final boolean slain = (_target != null) && _target.isDead();
		final double dealt = _target == null ? 0 : Math.max(0, _hp - (slain ? 0 : _target.getCurrentHp()));
		for (Track track : _tracks.values())
		{
			track.measure(now - _observed, _amount, dealt / _players.size());
		}
		if (slain)
		{
			_kills++;
			killed(_target, now);
		}
		if ((dealt > 0) || slain)
		{
			_active = now;
		}
		_observed = now;
	}

	private void decide(long now)
	{
		sample(now);
		if ((now - _start >= 12 * 60000L) || (now - _active > 90000))
		{
			_done = now - _active > 90000 ? "нет урона в зале" : "конец смены";
			return;
		}
		for (Track track : _tracks.values())
		{
			if (!PhantomCatacombRun.controlled(track.actor) || !track.actor.isIn7sDungeon() || PhantomHunterLoot.pressured(track.actor))
			{
				_done = "потеря участника или заполнена сумка";
				return;
			}
			if (!_falling && !track.remember(_room, _geo))
			{
				_done = "потеряна обратная дорога в зале";
				return;
			}
		}
		final var visible = scan();
		final boolean defending = _near.stream().anyMatch(Enemy::ours);
		_looting = false;
		_target = null;
		_amount = 0;
		if (_falling)
		{
			if (_tracks.values().stream().anyMatch(t -> !t.safe))
			{
				if (now - _pause > 45000)
				{
					_done = "не смогли отойти";
				}
				return;
			}
			_falling = false;
		}
		if (!defending && _drops.recent(now))
		{
			// У свипа свой срок. Только подходящий труп своей группы на этом этаже.
			for (Player member : _players)
			{
				if (member.isCastingNow() || (member.getKnownSkill(42) == null))
				{
					continue;
				}
				for (Monster mob : World.getVisibleObjectsInRange(member, Monster.class, 900))
				{
					if (sweepable(member, mob) && PhantomSpoil.tick(member, now))
					{
						_looting = true;
						return;
					}
				}
			}
			if (PhantomCatacombGround.pickup(_players, _team.ids(), _room, _near, _drops, now))
			{
				_looting = true;
				return;
			}
		}
		final List<Member> pack = _tracks.values().stream().map(Track::member).toList();
		final var path = _tracks.get(_players.getFirst()).trail;
		final var choice = PhantomCatacombFight.choose(_room, path, _near, pack, TICK / 1000.0);
		if (choice.act() == Act.LEAVE)
		{
			_done = "нет безопасной позиции";
		}
		else if (choice.act() == Act.WITHDRAW)
		{
			if ((_pulls != 0) || !pull(now))
			{
				_done = "сил на продолжение боя нет";
			}
		}
		else if (choice.act() == Act.REST)
		{
			if (!_rest)
			{
				_rest = true;
				_rests++;
				_pause = now;
			}
			if (now - _pause > 60000)
			{
				_done = "не восстановились";
			}
		}
		else if (choice.act() == Act.ATTACK)
		{
			_rest = false;
			final var victim = visible.get(choice.id());
			if ((victim == null) || victim.isAlikeDead())
			{
				return;
			}
			// Если уже напали, не тратим первые секунды боя на отход без лечения.
			// В укрытие уходим по решению WITHDRAW, пока хватает запаса на дорогу.
			if (defending && _drops.recent(now))
			{
				// Не замораживаем бой и лечение всей группы ради вещи прямо под ногами.
				PhantomCatacombGround.pickup(_players, _team.ids(), _room, _near, _drops, now, true);
			}
			_target = victim;
			_hp = victim.getCurrentHp();
			_amount = choice.count();
		}
		else if (now - _active > 30000)
		{
			_done = "зал пуст или нет подходящей цели";
		}
	}

	/** В укрытие по своим шагам, не к координатам лидера. Повторно проверяем соседей на обратном пути. */
	private boolean cover(Track track, long now)
	{
		final Player p = track.actor;
		if (track.safe || track.trail.isEmpty())
		{
			return true;
		}
		if (track.reverse == null)
		{
			calm(p);
			track.reverse = List.copyOf(track.trail.reversed());
			track.walk.begin();
			track.trying = now;
		}
		if (!PhantomCatacombFight.quiet(_room, PhantomCatacombWalk.position(p), track.reverse, track.walk.reached(), _near))
		{
			if (p.isMoving())
			{
				p.stopMove(null);
			}
			if (now - track.trying > 15000)
			{
				_done = "к укрытию подошли соседи";
				track.toGate = track.left;
			}
			return false;
		}
		final Move result = track.walk.go(p, track.reverse, false, now);
		if (result == Move.ARRIVED)
		{
			track.safe = true;
			track.trail.clear();
			track.trail.add(PhantomCatacombWalk.position(p));
			track.reverse = null;
			return true;
		}
		if ((result == Move.BLOCKED) || (now - track.trying > 60000))
		{
			_done = "перекрыт обратный след";
			track.toGate = track.left;
			track.reverse = null;
		}
		return false;
	}

	boolean leaving(Player player, long now)
	{
		final Track track = _tracks.get(player);
		if ((track == null) || !PhantomCatacombRun.controlled(player))
		{
			return true;
		}
		if (!track.left)
		{
			track.left = true;
			calm(player);
			track.safe = false;
			track.reverse = null;
			track.toGate = !track.remember(_room, _geo);
			LOGGER.info("Catacombs: leave " + _room.id() + ", actor=" + player.getObjectId() + ", kills=" + _kills +
				", pulls=" + _pulls + ", rests=" + _rests + ", seconds=" + ((now - _start) / 1000));
		}
		// В бою отводим только по своему следу. После отбоя при его потере заново ищем
		// путь к привратнику от текущей позиции. Не ждём бесконечно, когда освободится укрытие.
		if (track.safe || track.toGate)
		{
			return true;
		}
		if (_observed != now)
		{
			_observed = now;
			scan();
		}
		if (cover(track, now))
		{
			return true;
		}
		if (track.toGate)
		{
			calm(player);
		}
		return track.toGate;
	}

	String hunt(Player p, long now)
	{
		if ((_done == null) && (_observed != now))
		{
			decide(now);
		}
		if ((_done != null) || !PhantomCatacombRun.controlled(p))
		{
			return _done;
		}
		final Track track = _tracks.get(p);
		if (_falling)
		{
			cover(track, now);
			return _done;
		}
		if (_looting || p.isCastingNow())
		{
			return null;
		}
		final PhantomTemplate template = track.profile;
		if (PhantomSupport.isSupport(template) && PhantomSupport.act(p, _players.getFirst(), template.getRole(), now))
		{
			return null;
		}
		if (_target == null)
		{
			if (p.isAttackingNow() || (p.getTarget() instanceof Monster))
			{
				calm(p);
			}
			if (_rest && !p.isInCombat() && !p.isSitting() && !p.isMoving())
			{
				p.sitDown();
			}
			return null;
		}
		if (p.isSitting())
		{
			p.standUp();
			return null;
		}
		if (_target.isAlikeDead() || !PhantomCatacombRun.controlled(p) || !_room.onFloor(_target.getZ()) ||
			(!belongs(_room, _target) && !ours(_target)) || !_geo.clear(PhantomCatacombWalk.position(p), PhantomCatacombSurvey.point(_target)))
		{
			return null;
		}
		if (p.getTarget() != _target)
		{
			p.setTarget(_target);
		}
		PhantomClassCards.hunts(p, now);
		if (!PhantomTactics.tick(p, template, now))
		{
			PhantomCompanionManager.fight(p, _target);
		}
		return null;
	}
}
