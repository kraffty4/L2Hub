// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Defender;
import org.l2jmobius.gameserver.entity.actor.instance.FortCommander;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.FortSiegeManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomFort.Battle;
import org.l2jmobius.gameserver.managers.phantom.PhantomFort.Soldier;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Commander;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Aim;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Arm;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Fetch;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Man;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Threat;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Word;
import org.l2jmobius.gameserver.mechanics.siege.SiegeClan;

/**
 * Войско одного клана на штурме форта (раздел 4.245): раз в секунду смотрит на своих, на командиров и на стражу и решает за всех — кому выходить, кому отходить, кого бить. Правила — {@link PhantomFortTactics}.
 */
final class PhantomFortHost
{
	private static final Logger LOGGER = Logger.getLogger(PhantomFortHost.class.getName());

	private static final long LOOK = 1000;
	/** «У точки сбора». */
	static final int CAMP_RANGE = 500;
	/** Крыша вокруг флагштока. */
	private static final int ROOF = 700;
	private static final int ROOF_HEIGHT = 250;
	/** Крепкий, как командир: командир повстанцев у флагштока. */
	private static final double HEAVY = 100000;
	/** Столько пачка бьёт стражника, а он цел: до него не достать, и на минуту о нём забывают. */
	private static final long STALL = 10000;
	private static final long FORGET = 60000;
	/** Стольких из стражи смотрят на прямую видимость. */
	private static final int WATCHED = 14;
	/** Лагерь ещё не стоит, и глава пошёл его ставить: дольше не ждут. */
	private static final long CAMP_WAIT = 90000;

	private static final long TRAIL = 3000;
	private static final long IDLE_SAY = 30000;
	private static final long BEHIND = 10000;
	private static final int TRAIL_MOVED = 200;

	private final Battle _battle;
	private final Clan _clan;
	private final Map<Party, long[]> _prey = new HashMap<>();
	private final Map<Integer, Long> _skip = new HashMap<>();
	private long _at;
	private long _since;
	private volatile List<Man> _men = List.of();
	private volatile Aim _aim = new Aim(0, false, false);
	private volatile boolean _roof;
	private boolean _regrouped;
	private volatile Word _word = Word.NONE;
	private long _wordAt;
	private boolean _fresh;
	/** Дорога к своим, до какого места и при открытом ли штабе она посчитана. */
	private volatile PhantomFortPath _home;
	private Location _homeTo;
	private boolean _homeOpen;
	private volatile boolean _homeBusy;
	/** Лагерь стоит. */
	private boolean _camped;
	/** Войско никого не бьёт с этого времени. */
	private long _quietSince;
	private long _idleSaid;
	private double _health;
	private boolean _hurt;
	/** Первый командир пал, десять минут идут. */
	private volatile boolean _running;
	private final Map<Integer, Double> _hp = new HashMap<>();
	private final PhantomFortTactics.Pace _pace = new PhantomFortTactics.Pace();
	private Set<Integer> _behind = Set.of();
	private long _behindAt;
	private volatile long _looseUntil;
	/** Дорога к живому главе: он бежит, и её то и дело считают заново. */
	private volatile PhantomFortPath _trail;
	private volatile Location _trailTo;
	private volatile boolean _trailBusy;
	private long _trailAt;
	private long _roofSince;
	/** Глава-пешка ждёт у лагеря попутчиков с этого времени. */
	private long _headSince;
	private volatile Location _muster;
	int waves;
	int retreats;

	PhantomFortHost(Battle battle, Clan clan)
	{
		_battle = battle;
		_clan = clan;
		_muster = battle.rally;
	}

	// ---------- Решения ----------

	synchronized void look(Map<Integer, Soldier> soldiers, List<Npc> commanders, Player head, long now)
	{
		if ((now - _at) < LOOK)
		{
			return;
		}
		_at = now;
		final SiegeClan side = _battle.place.getAttackerClan(_clan);
		final Npc camp = side == null ? null : side.getFlag().stream().findAny().orElse(null);
		_camped = camp != null;
		_muster = camp == null ? _battle.rally : camp.getLocation();
		homeward(commanders.isEmpty());
		if (!commanders.isEmpty())
		{
			_roofSince = 0;
			_roof = false;
		}
		else
		{
			_roofSince = _roofSince == 0 ? now : _roofSince;
			final List<Defender> guards = roofGuards();
			_roof = PhantomFortTactics.roof(guards.size(), guards.stream().anyMatch(PhantomFortHost::heavy), now - _roofSince, (_battle.started + (FortSiegeManager.getInstance().getSiegeLength() * 60000L)) - now);
		}

		final PhantomFortPath road = road(commanders, head);
		final PhantomFortPath home = _home;
		final List<Player> players = new ArrayList<>();
		final List<Man> men = new ArrayList<>();
		for (Map.Entry<Integer, Soldier> entry : soldiers.entrySet())
		{
			final Player player = World.getPlayer(entry.getKey());
			if ((player == null) || (player.getClan() != _clan) || entry.getValue().poor)
			{
				continue;
			}
			players.add(player);
			final boolean out = entry.getValue().out;
			men.add(new Man(entry.getKey(), arm(player), !player.isDead(), out, near(player), !out || (road == null) || player.isDead() ? -1 : PhantomFort.left(road, player), (int) player.getCurrentHpPercent(), (int) player.getCurrentMpPercent(), !_battle.place.checkIfInZone(player) || ((home != null) && (PhantomFort.left(home, player) >= 0))));
		}
		_men = men;
		final int total = FortSiegeManager.getInstance().getCommanderSpawnList(_battle.fort.getResidenceId()).size();
		final Player eye = players.stream().filter(player -> !player.isDead()).findFirst().orElse(null);
		final Aim before = _aim;
		final boolean living = (head != null) && PhantomCompanionManager.living(head);
		behind(commanders, eye, now);
		final List<Commander> alive = commanders.stream().map(one -> new Commander(one.getObjectId(), one.getCurrentHp() / one.getMaxHp(), eye == null ? 0 : eye.calculateDistance2D(one), _behind.contains(one.getObjectId()))).toList();
		_running = !commanders.isEmpty() && (commanders.size() < total);
		double dealt = 0;
		for (Npc one : commanders)
		{
			final Double was = _hp.put(one.getObjectId(), one.getCurrentHp());
			dealt += was == null ? 0 : Math.max(0, was - one.getCurrentHp());
		}
		_pace.add(dealt, now);
		final Aim led = living && !head.isDead() && head.isInCombat() && (head.getTarget() instanceof FortCommander one) ? PhantomFortTactics.led(alive, total, one.getObjectId(), before.finishing()) : null;
		// При живом главе перед добиванием сами не расходятся: собирает он.
		_aim = led != null ? led : PhantomFortTactics.aim(alive, total, before.id(), before.finishing(), _regrouped || living || !canReturn(), men, rest(commanders, before.id()));
		if ((_word == Word.FOLLOW) && (!living || head.isDead()))
		{
			_word = Word.NONE;
		}
		if (_aim.finishing() && !before.finishing())
		{
			LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": " + _clan.getName() + " finishes the commanders off, " + state() + ".");
		}
		else if (!_aim.finishing() && before.finishing() && !commanders.isEmpty())
		{
			// Не успели, командиры встали снова: всё сначала.
			_regrouped = false;
		}
		waves(soldiers, commanders, head, now);
		// Дело к флагу: бить уже некого.
		final boolean flag = commanders.isEmpty() && !_roof;
		if (watch(soldiers, health(commanders), flag || PhantomFortTactics.holds(_word, now - _wordAt) || follows(), now))
		{
			anew(commanders);
		}
	}

	/** Кто из командиров сидит за своими воротами: на дороге к нему целых ворот больше, чем к остальным. Дорогу проходят целиком, поэтому не каждую секунду. */
	private void behind(List<Npc> commanders, Player eye, long now)
	{
		if ((eye == null) || commanders.isEmpty() || ((now - _behindAt) < BEHIND))
		{
			return;
		}
		_behindAt = now;
		final Map<Integer, Integer> gates = new HashMap<>();
		commanders.forEach(one -> gates.put(one.getObjectId(), PhantomFort.gates(_battle, _battle.roads.commanders().get(one.getId()), eye)));
		final int fewest = gates.values().stream().min(Integer::compare).orElse(0);
		_behind = gates.entrySet().stream().filter(one -> one.getValue() > fewest).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
	}

	/** Сколько секунд уйдёт на остальных, если этого добить сейчас. */
	private long rest(List<Npc> commanders, int current)
	{
		final Npc now = commanders.stream().filter(one -> one.getObjectId() == current).findFirst().orElse(null);
		if (now == null)
		{
			return Long.MAX_VALUE;
		}
		final List<Npc> others = commanders.stream().filter(one -> one != now).toList();
		return PhantomFortTactics.rest(others.stream().mapToDouble(Npc::getCurrentHp).sum(), _pace.rate(), PhantomFortTactics.tour(now.getX(), now.getY(), others.stream().map(one -> new double[] { one.getX(), one.getY() }).toList()));
	}

	/** Здоровье всего, что войску нужно сломать и убить: командиры, целые ворота, стража на крыше. */
	private double health(List<Npc> commanders)
	{
		return commanders.stream().mapToDouble(Npc::getCurrentHp).sum() + _battle.roads.doors().keySet().stream().filter(door -> door.isShowHp() && !door.isDead() && !door.isOpen()).mapToDouble(Creature::getCurrentHp).sum() + (_roof ? roofGuards().stream().mapToDouble(Creature::getCurrentHp).sum() : 0);
	}

	/**
	 * Сторож: войско впереди никого не бьёт. Раз в полминуты пишет, кто чем занят, а через две минуты всё забывает и начинает заново.
	 * @param ordered стоят по делу или по слову главы
	 * @return дорогу к командиру пора искать заново
	 */
	private boolean watch(Map<Integer, Soldier> soldiers, double health, boolean ordered, long now)
	{
		final int ahead = (int) _men.stream().filter(man -> man.alive() && man.out()).count();
		if (_hurt || (health < _health) || (ahead == 0) || ordered || (_quietSince == 0))
		{
			_quietSince = now;
			_idleSaid = now;
		}
		_hurt = false;
		_health = health;
		if ((now - _idleSaid) >= IDLE_SAY)
		{
			_idleSaid = now;
			LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": " + _clan.getName() + " hits nobody for " + ((now - _quietSince) / 1000) + " s, aim " + _aim.id() + ": " + deeds(soldiers) + ".");
		}
		if (!PhantomFortTactics.idles(ahead, ordered, now - _quietSince))
		{
			return false;
		}
		LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": " + _clan.getName() + " starts over: new roads, new aim, no ranks for a minute.");
		_quietSince = now;
		_looseUntil = now + PhantomFortTactics.LOOSE;
		_aim = new Aim(0, _aim.finishing(), false);
		_prey.clear();
		_skip.clear();
		for (Soldier soldier : soldiers.values())
		{
			soldier.fighter.ignoreUntil = 0;
			soldier.leg = null;
			soldier.gate = null;
		}
		return true;
	}

	/** Кто где и чем занят. */
	private String deeds(Map<Integer, Soldier> soldiers)
	{
		final List<String> deeds = new ArrayList<>();
		for (Man man : _men)
		{
			final Player player = World.getPlayer(man.id());
			final Soldier soldier = soldiers.get(man.id());
			if ((player != null) && (soldier != null))
			{
				deeds.add(player.getName() + " " + (man.alive() ? soldier.why : "dead") + (man.left() < 0 ? "" : ", " + man.left() + " left") + " at " + player.getX() + " " + player.getY());
			}
		}
		return String.join("; ", deeds);
	}

	private void anew(List<Npc> commanders)
	{
		final Location from = _muster;
		ThreadPool.execute(() -> commanders.forEach(commander -> PhantomFort.anew(_battle, commander, from)));
	}

	private void waves(Map<Integer, Soldier> soldiers, List<Npc> commanders, Player head, long now)
	{
		final boolean flag = (head != null) && PhantomFort.carries(head);
		final boolean last = _aim.finishing() && commanders.stream().anyMatch(one -> (one.getObjectId() == _aim.id()) && (one.getCurrentHpPercent() <= (PhantomFortTactics.LOW * 100)));
		if (_fresh)
		{
			// Слово главы — всем, кто на ногах, и сразу.
			_fresh = false;
			_since = 0;
			final boolean go = (_word == Word.STRIKE) || (_word == Word.FOLLOW);
			_men.stream().filter(man -> man.alive() && (go || man.way())).forEach(man -> send(soldiers, man, go));
			return;
		}
		// Глава-пешка до лагеря идёт его ставить: он не отстал.
		_men.stream().filter(man -> PhantomFortTactics.stuck(man) && (_camped || (head == null) || (man.id() != head.getObjectId()))).forEach(man -> send(soldiers, man, true));
		if (canReturn() && !PhantomFortTactics.obeys(_word, now - _wordAt) && (_aim.regroup() || PhantomFortTactics.falls(_men, flag, last)))
		{
			PhantomFort.shout(_clan, "нас мало, отходим к лагерю");
			_regrouped |= _aim.regroup();
			retreats++;
			LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": " + _clan.getName() + (_aim.regroup() ? " gathers before the last blow, " : " falls back, ") + state() + ".");
			// Дорога к лагерю — уже сбор: никто никого не держит. У кого её нет, тот дерётся дальше.
			_men.stream().filter(Man::way).forEach(man -> send(soldiers, man, false));
			_since = 0;
			return;
		}
		final long gathered = _men.stream().filter(man -> man.alive() && !man.out() && man.camp()).count();
		if (gathered == 0)
		{
			_since = 0;
			return;
		}
		if (_since == 0)
		{
			_since = now;
		}
		final boolean front = PhantomFortTactics.stands(_men);
		final Fetch fetch = (head == null) || PhantomCompanionManager.living(head) ? Fetch.NONE : PhantomFortTactics.fetch(_men, head.getObjectId(), front, commanders.size(), _roof, canReturn(), _headSince == 0 ? 0 : now - _headSince);
		_headSince = fetch == Fetch.HOLD ? (_headSince == 0 ? now : _headSince) : 0;
		if (fetch == Fetch.MEET)
		{
			LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": " + _clan.getName() + " comes back for the leader, " + state() + ".");
			_men.stream().filter(Man::way).forEach(man -> send(soldiers, man, false));
			_since = 0;
			return;
		}
		if (fetch == Fetch.HOLD)
		{
			return;
		}
		if (PhantomFortTactics.holds(_word, now - _wordAt) || pending(head, now) || ((fetch != Fetch.GO) && !PhantomFortTactics.ready(_men, front, now - _since)))
		{
			return;
		}
		waves++;
		PhantomFort.shout(_clan, "собрались, идём");
		LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": wave " + waves + " of " + _clan.getName() + ": " + gathered + " go after " + ((now - _since) / 1000) + " s, " + state() + ".");
		_men.stream().filter(man -> man.alive() && man.camp()).forEach(man -> send(soldiers, man, true));
		_since = 0;
	}

	/** Дорога к лагерю или к точке сбора. На Bayou и Western входят с уступа вниз, и назад дороги нет: там не отходят. */
	PhantomFortPath home()
	{
		return _home;
	}

	/** Лагерь встал или двери штаба открылись — дорогу назад считают заново, вне тика бойца. */
	synchronized void homeward(boolean open)
	{
		final Location to = _muster;
		if (_homeBusy || ((_homeTo != null) && (open == _homeOpen) && (Math.hypot(to.getX() - _homeTo.getX(), to.getY() - _homeTo.getY()) < TRAIL_MOVED)))
		{
			return;
		}
		_homeBusy = true;
		_homeTo = to;
		_homeOpen = open;
		ThreadPool.execute(() ->
		{
			try
			{
				_home = PhantomFort.home(_battle, to);
			}
			finally
			{
				_homeBusy = false;
			}
		});
	}

	/** Впереди есть те, кому есть дорога назад. */
	private boolean canReturn()
	{
		return _men.stream().anyMatch(man -> man.alive() && man.out() && man.way());
	}

	/** Сколько бойцов впереди отойти не могут; −1 — не может никто. */
	int cutOff()
	{
		final long cut = _men.stream().filter(man -> man.alive() && man.out() && !man.way()).count();
		return (cut > 0) && !canReturn() ? -1 : (int) cut;
	}

	/** Слово живого главы. */
	synchronized void order(Word word, long now)
	{
		_word = word;
		_wordAt = now;
		_fresh = true;
		LOGGER.info(PhantomFort.class.getSimpleName() + ": " + _battle.name + ": the leader of " + _clan.getName() + " says " + word + ", " + state() + ".");
	}

	/** Идут за живым главой. */
	boolean follows()
	{
		return _word == Word.FOLLOW;
	}

	/**
	 * Дорога к главе: в форте напрямик не пройти. Счёт занимает доли секунды, поэтому не в тике бойца.
	 * @return {@code null} — ещё не посчитана
	 */
	PhantomFortPath trail(Player head, long now)
	{
		synchronized (this)
		{
			final Location to = _trailTo;
			if (_trailBusy || ((now - _trailAt) < TRAIL) || ((to != null) && (head.calculateDistance3D(to) < TRAIL_MOVED)))
			{
				return _trail;
			}
			_trailBusy = true;
			_trailAt = now;
			_trailTo = head.getLocation();
		}
		ThreadPool.execute(() ->
		{
			try
			{
				_trail = PhantomFort.trail(_battle, _trailTo, _muster);
			}
			finally
			{
				_trailBusy = false;
			}
		});
		return _trail;
	}

	private static void send(Map<Integer, Soldier> soldiers, Man man, boolean out)
	{
		final Soldier soldier = soldiers.get(man.id());
		if (soldier != null)
		{
			soldier.out = out;
		}
	}

	/** Глава-пешка ещё может поставить лагерь: войско ждёт, чтобы погибшие вставали рядом, а не в городе. */
	boolean pending(Player head, long now)
	{
		return (head != null) && !head.isDead() && !PhantomCompanionManager.living(head) && ((now - _battle.started) < CAMP_WAIT) && PhantomFort.canCamp(_battle, head);
	}

	private PhantomFortPath road(List<Npc> commanders, Player head)
	{
		if (!commanders.isEmpty())
		{
			final Npc aim = commanders.stream().filter(one -> one.getObjectId() == _aim.id()).findFirst().orElse(commanders.get(0));
			return _battle.roads.commanders().get(aim.getId());
		}
		return _battle.roads.pole();
	}

	static Arm arm(Player player)
	{
		if (PhantomFort.carries(player))
		{
			// С флагом в руках он не боец: идёт за спинами.
			return Arm.SUPPORT;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		if ((template != null) && (template.getRole() == PhantomTemplate.Role.HEALER))
		{
			return Arm.HEALER;
		}
		if ((template != null) && (template.getRole() == PhantomTemplate.Role.BUFFER))
		{
			return Arm.SUPPORT;
		}
		return switch (PhantomPartyRoster.kindOf(player))
		{
			case TANK -> Arm.TANK;
			case HEALER, ELDER -> Arm.HEALER;
			case BUFFER, SHAMAN, BARD -> Arm.SUPPORT;
			case ARCHER, MAGE, SUMMONER -> Arm.RANGED;
			default -> Arm.MELEE;
		};
	}

	// ---------- Что делать бойцу ----------

	Location muster()
	{
		return _muster;
	}

	boolean near(Player player)
	{
		return player.calculateDistance2D(_muster) <= CAMP_RANGE;
	}

	int aim()
	{
		return _aim.id();
	}

	/** У флагштока ещё стража. */
	boolean roof()
	{
		return _roof;
	}

	Man man(Player player)
	{
		return _men.stream().filter(man -> man.id() == player.getObjectId()).findFirst().orElse(null);
	}

	/** Вырвался вперёд строя. */
	boolean waits(Player player, long now)
	{
		final Man me = man(player);
		return (now >= _looseUntil) && (me != null) && PhantomFortTactics.waits(me, _men);
	}

	List<Man> men()
	{
		return _men;
	}

	/** Стража у флагштока, командир повстанцев в том числе. */
	List<Defender> roofGuards()
	{
		final Creature pole = _battle.fort.getFlagPole();
		return World.getVisibleObjectsInRange(pole, Defender.class, ROOF).stream().filter(guard -> !guard.isDead() && !(guard instanceof FortCommander) && (Math.abs(guard.getZ() - pole.getZ()) <= ROOF_HEIGHT)).toList();
	}

	/**
	 * Общая цель его пачки среди стражи: решает один раз в секунду за всех.
	 * @return {@code null} — стража не мешает
	 */
	synchronized Defender prey(Player player, long now)
	{
		final Party party = player.getParty();
		if (party == null)
		{
			return pick(player, List.of(player), new long[4], now);
		}
		final long[] memory = _prey.computeIfAbsent(party, key -> new long[4]);
		if ((now - memory[0]) >= LOOK)
		{
			memory[0] = now;
			final List<Player> pack = party.getMembers().stream().filter(member -> !member.isDead() && (member.calculateDistance2D(player) <= PhantomFortTactics.FIGHTING)).toList();
			// Смотрят глазами того, кто впереди: танк или воин.
			final Player eye = pack.stream().filter(member -> (arm(member) == Arm.TANK) || (arm(member) == Arm.MELEE)).findFirst().orElse(player);
			final Defender prey = pick(eye, pack, memory, now);
			memory[1] = prey == null ? 0 : prey.getObjectId();
		}
		return memory[1] == 0 ? null : (Defender) World.findObject((int) memory[1]);
	}

	private static boolean heavy(Defender guard)
	{
		return guard.getMaxHp() > HEAVY;
	}

	/** @param memory когда смотрели, кого бьют, с какого времени, сколько у него было здоровья */
	private Defender pick(Player eye, List<Player> pack, long[] memory, long now)
	{
		_skip.values().removeIf(until -> now >= until);
		final Man me = man(eye);
		final boolean place = (me != null) && PhantomFortTactics.place(me.left());
		final Map<Integer, Defender> seen = new HashMap<>();
		final List<Threat> threats = new ArrayList<>();
		final List<Defender> guards = new ArrayList<>(World.getVisibleObjectsInRange(eye, Defender.class, PhantomFortTactics.FIGHTING));
		guards.removeIf(guard -> guard.isDead() || (guard instanceof FortCommander) || _skip.containsKey(guard.getObjectId()) || !guard.isAutoAttackable(eye));
		guards.sort(java.util.Comparator.comparingDouble(eye::calculateDistance3D));
		for (Defender guard : guards.subList(0, Math.min(WATCHED, guards.size())))
		{
			// Видит хотя бы один из троих: угол стены не прячет стражника от всей пачки.
			if (pack.stream().limit(3).noneMatch(member -> GeoEngine.getInstance().canSeeTarget(member, guard)) && !GeoEngine.getInstance().canSeeTarget(eye, guard))
			{
				continue;
			}
			final Creature victim = PhantomCompat.attackTarget(guard);
			final Player beaten = victim == null ? null : victim.asPlayer();
			final boolean fights = guard.isInCombat() && (beaten != null) && (beaten.getClan() == _clan);
			seen.put(guard.getObjectId(), guard);
			threats.add(new Threat(guard.getObjectId(), guard.getName().contains("Healer"), fights && soft(beaten), fights, heavy(guard), guard.getCurrentHp() / guard.getMaxHp(), eye.calculateDistance3D(guard)));
		}
		final int id = PhantomFortTactics.prey(threats, (int) memory[1], place ? PhantomFortTactics.ON_PLACE : PhantomFortTactics.ON_ROAD, place && _running);
		final Defender prey = seen.get(id);
		if (prey == null)
		{
			return null;
		}
		final long health = (long) prey.getCurrentHp();
		_hurt |= (memory[1] == id) && (health < memory[3]);
		if ((memory[1] != id) || (health < memory[3]))
		{
			memory[2] = now;
		}
		memory[3] = health;
		if ((now - memory[2]) > STALL)
		{
			_skip.put(id, now + FORGET);
			return null;
		}
		return prey;
	}

	static boolean soft(Player player)
	{
		final Arm arm = arm(player);
		return (arm == Arm.HEALER) || (arm == Arm.SUPPORT) || PhantomHunterOutfit.isCaster(player);
	}

	/** Крыша для лога: сколько там стражи и сколько здоровья у командира повстанцев. */
	private String roofState()
	{
		final List<Defender> guards = _roof ? roofGuards() : List.of();
		return guards.isEmpty() ? "" : ", roof guards " + guards.size() + guards.stream().filter(PhantomFortHost::heavy).map(guard -> " (" + guard.getName() + " " + (int) guard.getCurrentHpPercent() + "%)").collect(java.util.stream.Collectors.joining());
	}

	/** Для лога. */
	String state()
	{
		final long out = _men.stream().filter(man -> man.alive() && man.out()).count();
		final long healers = _men.stream().filter(man -> man.alive() && man.out() && (man.arm() == Arm.HEALER)).count();
		final long camp = _men.stream().filter(man -> man.alive() && !man.out()).count();
		return "out " + out + " of " + _men.size() + " (healers " + healers + "), camp " + camp + ", waves " + waves + ", retreats " + retreats + (_aim.finishing() ? ", finishing" : "") + ", " + (int) _pace.rate() + " damage per second" + roofState() + (_word == Word.NONE ? "" : ", told " + _word);
	}
}
