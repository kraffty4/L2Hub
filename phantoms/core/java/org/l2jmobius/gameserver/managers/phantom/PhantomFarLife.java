// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomFarLifeModel.Comparison;
import org.l2jmobius.gameserver.managers.phantom.PhantomFarLifeModel.Meter;
import org.l2jmobius.gameserver.managers.phantom.PhantomFarLifeModel.Risk;
import org.l2jmobius.gameserver.managers.phantom.PhantomFarLifeModel.Ticks;
import org.l2jmobius.gameserver.managers.phantom.PhantomFarLifeModel.Totals;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * L2Hub, HunterFarLife (раздел 4.202): охотник или пати охотников, рядом с которыми давно нет ни живых, ни чужих пешек, охотятся без боя.
 * Автобой, автопредметы и ИИ персонажа стоят; в своём измеренном темпе охотник убивает настоящего моба своего спота настоящей смертью сервера, поэтому опыт, дроп, квесты,
 * делёж в пати и возрождение — штатные. Нет живого моба — нет и убийства. Решения, отношения и дела — в обычном тике менеджера.
 */
final class PhantomFarLife
{
	private static final Logger LOGGER = Logger.getLogger(PhantomFarLife.class.getName());

	private static final String STATUS_FILE = "./log/L2HubHuntersFar.json";
	private static final long STATUS_INTERVAL = 60000;
	/** Живой мог телепортироваться прямо к охотнику: клиент грузит место дольше, чем сторож замечает. */
	private static final long WATCH_INTERVAL = 500;
	private static final long SAMPLE = 10000;
	/** Событие об убийстве приходит с задержкой 2,5 с: первые секунды после смены режима в замер не идут. */
	private static final long SETTLE = 5000;
	private static final long SUPPLY_INTERVAL = 30000;
	/** Мобов нет столько — в полный режим: там охотник обойдёт спот или уйдёт на другой. */
	private static final long EMPTY = 60000;
	/** Напарники смотрят, где охотится лидер: его решение могло быть позже их собственного. */
	private static final long MAX_LEADER_AGE = 5000;
	/** Как у автобоя. */
	private static final int SEARCH = 1400;
	private static final int SEARCH_SPOT = 2500;
	private static final int HEIGHT = 800;
	private static final int CHECKS = 6;
	private static final int PARTY_RANGE = 900;
	private static final int ADENA = 57;
	private static final int SPOIL = 254;

	private static final long TEST_FAR = 10 * 60000L;
	private static final long TEST_WINDOW = 8 * 60000L;
	private static final long TEST_REPORT = 10 * 60000L;
	private static final long TEST_MIN = 60 * 60000L;
	private static final long TEST_MAX = 180 * 60000L;
	private static final int TEST_PAIRS = 60;
	private static final double TOLERANCE = 0.1;

	private enum Mode
	{
		FULL,
		FAR
	}

	/** Что помним об одном охотнике. Меняет тик менеджера; из других потоков — только счётчики и отметки времени. */
	private static final class Life
	{
		final Meter meter = new Meter();
		final AtomicInteger kills = new AtomicInteger();
		final AtomicInteger farKills = new AtomicInteger();
		/** Режим на прошлом тике; {@code null} — не на охоте. */
		volatile Mode mode;
		volatile long settleUntil;
		/** Когда рядом в последний раз кто-то был. */
		volatile long crowdedAt;
		boolean calm;
		boolean dead;
		long farMs;
		long seenAt;
		String where = "";
		String place = "";
		long sampledAt;
		long exp;
		long sp;
		long adena;
		long bag;
		final int[] ids = new int[PhantomFarLifeModel.SUPPLIES];
		final long[] counts = new long[PhantomFarLifeModel.SUPPLIES];
		Totals window = new Totals();
		Totals farWindow;
		String farWhere;
		long suppliesAt;

		Life(long now)
		{
			crowdedAt = now;
		}
	}

	/** Охотник или пати в упрощённом режиме. */
	private static final class Group
	{
		final Player leader;
		final List<Player> members;
		final HuntSpot spot;
		final AtomicBoolean active = new AtomicBoolean(true);
		final AtomicBoolean working = new AtomicBoolean();
		final AtomicInteger owed = new AtomicInteger();
		volatile Player dying;
		volatile boolean out;
		volatile long emptySince;
		/** Тик, на котором менеджер довёл охотника до самой охоты. Не довёл — у охотника другое дело. */
		volatile long stamp;
		long steppedAt;

		Group(Player leader, List<Player> members, HuntSpot spot, long now)
		{
			this.leader = leader;
			this.members = members;
			this.spot = spot;
			stamp = now;
			steppedAt = now;
		}
	}

	private record Place(HuntSpot spot, long at)
	{
	}

	private final Map<Integer, Life> _lives = new ConcurrentHashMap<>();
	private final Map<Integer, Group> _far = new ConcurrentHashMap<>();
	private final Map<Integer, Place> _places = new ConcurrentHashMap<>();
	private final Map<String, Integer> _wakes = new ConcurrentHashMap<>();
	private final Risk _risk = new Risk();
	private final Totals _full = new Totals();
	private final Totals _farTotals = new Totals();
	private final Ticks _ticks = new Ticks();
	static volatile java.util.function.Predicate<Player> camera = p -> false;
	static volatile java.util.function.BooleanSupplier filming = () -> false;
	private volatile List<Player> _live = List.of();
	private boolean _started;
	private volatile int _entered;

	private long _logAt;
	private long _statusAt;
	private Totals _fullBefore = new Totals();
	private Totals _farBefore = new Totals();
	private long _cpuAt;
	private Duration _cpuBefore;
	private String _load = "";

	private volatile long _test;
	private long _testReport;
	private Totals _testFull;
	private Totals _testFar;
	private Comparison _pairs = new Comparison();

	private PhantomFarLife()
	{
	}

	private boolean enabled()
	{
		return PhantomCompat.FAR_LIFE && (PhantomHuntersConfig.HUNTER_FAR_LIFE || (_test > 0));
	}

	/** Замеры идут и при выключенном режиме: с ними сравнивают. */
	private boolean measuring()
	{
		return PhantomCompat.FAR_LIFE && (PhantomHuntersConfig.HUNTER_FAR_LIFE || (PhantomHuntersConfig.HUNTER_FAR_LIFE_LOG_MINUTES > 0) || (_test > 0));
	}

	private void start()
	{
		if (_started)
		{
			return;
		}
		_started = true;
		PhantomCompat.addAttackableKillListener(this, this::onKill);
		ThreadPool.scheduleAtFixedRate(this::watch, 0, WATCH_INTERVAL);
	}

	/**
	 * Далёкая жизнь взяла бы его прямо сейчас, мешает только стойка.
	 * @param caster кастер ждёт в стойке, пока его и правда готовы взять: вне её ему нечем бить. Рыцарю хватает того, что рядом никого: смена оружия обнулила бы замер темпа, и так по кругу
	 */
	boolean awaits(Player player, boolean caster, long now)
	{
		if (!enabled() || PhantomGuests.is(player) || PhantomHunterParty.getInstance().isConsta(player) || live(player, PhantomFarLifeModel.LIVE_ENTER) || stranger(player, List.of(player), PhantomFarLifeModel.NEIGHBOUR_ENTER))
		{
			return false;
		}
		if (!caster)
		{
			return true;
		}
		final Life life = _lives.get(player.getObjectId());
		return _started && _risk.known() && (PhantomCompat.karma(player) <= 0) && (life != null) && (life.mode == Mode.FULL) && life.meter.ready() && (life.farMs < farMax()) && ((now - life.crowdedAt) >= PhantomFarLifeModel.QUIET);
	}


	boolean isFar(Player player)
	{
		return _far.containsKey(player.getObjectId());
	}

	// ---------- Тик менеджера ----------

	/**
	 * Место в решении охотника, где он уже ничем не занят и сейчас начал бы охотиться.
	 * @return {@code true} — охота упрощённая, автобой, отдых и поводок не нужны
	 */
	boolean tick(Player player, HuntSpot spot, long now)
	{
		final Group group = _far.get(player.getObjectId());
		if ((group != null) && (group.leader != player))
		{
			// Вышел и вошёл снова.
			wake(group, "gone", false);
			return false;
		}
		if (group != null)
		{
			final String reason = leave(group, spot, now);
			if (reason != null)
			{
				wake(group, reason, true);
				return false;
			}
			group.stamp = now;
			step(group, now);
			return true;
		}
		return enabled() && enter(player, spot, now);
	}

	/**
	 * После решения каждого охотника: не дошёл до охоты — вернуть в полный режим; раз в {@value #SAMPLE} мс — замер.
	 * @param spot спот, на котором он качается; {@code null} — занят другим
	 */
	void after(Player player, HuntSpot spot, String phase, long now)
	{
		final int id = player.getObjectId();
		final Group group = _far.get(id);
		if ((group != null) && (group.leader == player) && (group.stamp != now))
		{
			wake(group, player.isDead() ? "death" : "HUNT".equals(phase) ? "event" : phase.toLowerCase(Locale.ROOT), false);
		}
		if (!measuring())
		{
			return;
		}
		start();

		HuntSpot place = spot;
		final Party party = player.getParty();
		if (party != null)
		{
			final Player leader = party.getLeader();
			if (leader == player)
			{
				place = onlyHunters(party) ? spot : null;
				if (place == null)
				{
					_places.remove(id);
				}
				else
				{
					_places.put(id, new Place(place, now));
				}
			}
			else
			{
				final Place common = leader == null ? null : _places.get(leader.getObjectId());
				place = "PARTY".equals(phase) && (common != null) && ((now - common.at()) < MAX_LEADER_AGE) ? common.spot() : null;
			}
		}
		note(player, _lives.computeIfAbsent(id, key -> new Life(now)), place, now);
	}

	private static boolean onlyHunters(Party party)
	{
		for (Player member : party.getMembers())
		{
			if (!PhantomRelations.isHunter(member) || PhantomNear.getInstance().isLive(member))
			{
				return false;
			}
		}
		return true;
	}

	/** Напарник по пати охотников: боя и бега за лидером нет, банки докупает как обычно. */
	boolean member(Player player, long now)
	{
		if (!isFar(player))
		{
			return false;
		}
		final Life life = _lives.get(player.getObjectId());
		if (PhantomCompat.hasAutoMana() && (life != null) && (now >= life.suppliesAt))
		{
			life.suppliesAt = now + SUPPLY_INTERVAL;
			PhantomHunterOutfit.partySupplies(player, false);
		}
		return true;
	}

	// ---------- Вход и выход ----------

	private boolean enter(Player player, HuntSpot spot, long now)
	{
		if (!_started || !_risk.known() || PhantomHunterParty.getInstance().isConsta(player))
		{
			return false;
		}
		final Party party = player.getParty();
		final List<Player> members = party == null ? List.of(player) : List.copyOf(party.getMembers());
		if ((party != null) && ((party.getLeader() != player) || !onlyHunters(party)))
		{
			return false;
		}
		for (Player member : members)
		{
			final Life life = _lives.get(member.getObjectId());
			if ((life == null) || (life.mode != Mode.FULL) || !life.meter.ready() || (life.farMs >= farMax()) || ((now - life.crowdedAt) < PhantomFarLifeModel.QUIET))
			{
				return false;
			}
		}
		for (Player member : members)
		{
			// Только в паузе между мобами: недобитый моб не должен вылечиться или остаться без хозяина.
			if (!plain(member, true) || member.isSitting() || member.isAttackingNow() || member.isCastingNow() || ((member.getTarget() instanceof Creature target) && !target.isAlikeDead() && target.isMonster()) || (member.calculateDistance2D(player) > PARTY_RANGE)
				|| PhantomHunterManager.inDanger(member) || PhantomHunterManager.engaged(member) || live(member, PhantomFarLifeModel.LIVE_ENTER) || stranger(member, members, PhantomFarLifeModel.NEIGHBOUR_ENTER))
			{
				return false;
			}
		}

		// Вся пати может уйти. Сначала отзываем помощников, затем проверяем, что место питомца действительно свободно.
		for (Player member : members)
		{
			if (!PhantomPets.recallForFar(member))
			{
				return false;
			}
		}
		final Group group = new Group(player, members, spot, now);
		for (Player member : members)
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(member);
			AutoUseTaskManager.getInstance().stopAutoUseTask(member);
			member.setTarget(null);
			member.abortAttack();
			member.abortCast();
			member.stopMove(null);
			member.getAI().setIntentionIdle();
			// Мобы таких не трогают: их урон, расход и смерти — по замеру.
			member.setInvul(true);
			_far.put(member.getObjectId(), group);
		}
		// Сторож или шёпот разбудили группу, пока она входила: тогда сняты только те, кто уже был записан.
		if (!group.active.get())
		{
			release(group);
			return false;
		}
		_entered++;
		LOGGER.fine(getClass().getSimpleName() + ": " + names(members) + " hunt at " + spot.name + " without a fight: nobody around.");
		return true;
	}

	/** Обычный боец: без слуги и пета (у них свой опыт и корм), без спойла (своя добыча), не верхом. */
	private static boolean plain(Player player, boolean entering)
	{
		// Красный отмывается настоящим боем: карму снимает опыт за мобов, а вокруг него — охота (раздел 4.246).
		return (PhantomCompat.karma(player) <= 0) && PhantomCompat.farPlain(player, entering) && !player.isDead() && !player.isTeleporting() && !player.isInDuel() && !player.isCursedWeaponEquipped() && !(PhantomHuntersConfig.HUNTER_SPOIL && (player.getKnownSkill(SPOIL) != null));
	}

	/** @return почему пора в полный режим, {@code null} — рано */
	private String leave(Group group, HuntSpot spot, long now)
	{
		if (!enabled())
		{
			return "off";
		}
		if (group.spot != spot)
		{
			return "spot";
		}
		final Party party = group.leader.getParty();
		if (party == null ? group.members.size() > 1 : (party.getMemberCount() != group.members.size()) || !party.getMembers().containsAll(group.members))
		{
			return "party";
		}
		if (group.out)
		{
			return "supplies";
		}
		if ((group.emptySince > 0) && ((now - group.emptySince) > EMPTY))
		{
			return "empty";
		}
		for (Player member : group.members)
		{
			if (!plain(member, false))
			{
				return member.isDead() ? "death" : "changed";
			}
			if (live(member, PhantomFarLifeModel.LIVE_EXIT))
			{
				return "live";
			}
			if (stranger(member, group.members, PhantomFarLifeModel.NEIGHBOUR_EXIT))
			{
				return "neighbour";
			}
			if (PhantomHunterManager.engaged(member))
			{
				return "busy";
			}
			final Life life = _lives.get(member.getObjectId());
			if ((life == null) || (life.farMs >= farMax()))
			{
				return "measure";
			}
			// Другое оружие — прежний темп не годится, а нового ещё нет.
			if (!life.meter.ready())
			{
				return "changed";
			}
		}
		return null;
	}

	private long farMax()
	{
		return _test > 0 ? TEST_FAR : PhantomFarLifeModel.FAR_MAX;
	}

	/** Живой шепнул, зовёт в пати — сразу в полный режим. */
	void wake(Player player, String reason)
	{
		final Group group = _far.get(player.getObjectId());
		if (group != null)
		{
			wake(group, reason, true);
		}
	}

	private void wake(Group group, String reason, boolean restart)
	{
		if (!group.active.compareAndSet(true, false))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		for (Player member : group.members)
		{
			_far.remove(member.getObjectId(), group);
			member.setInvul(false);
			final Life life = _lives.get(member.getObjectId());
			if (life != null)
			{
				life.settleUntil = now + SETTLE;
				if (!"measure".equals(reason))
				{
					life.crowdedAt = now;
				}
			}
			if (restart && !member.isDead() && !member.isTeleporting())
			{
				AutoUseTaskManager.getInstance().startAutoUseTask(member);
			}
		}
		final Player leader = group.leader;
		if (restart && !leader.isDead() && !leader.isTeleporting())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(leader);
		}
		_wakes.merge(reason, 1, Integer::sum);
		LOGGER.fine(getClass().getSimpleName() + ": " + names(group.members) + " fight for real again: " + reason + ".");
	}

	/** Группу уже разбудили, а кто-то в ней остался: без этого он навсегда неуязвим и стоит. */
	private void release(Group group)
	{
		for (Player member : group.members)
		{
			if (!_far.remove(member.getObjectId(), group))
			{
				continue;
			}
			member.setInvul(false);
			if (member.isOnline() && !member.isDead() && !member.isTeleporting())
			{
				AutoUseTaskManager.getInstance().startAutoUseTask(member);
			}
		}
	}

	private static String names(List<Player> players)
	{
		return String.join(", ", players.stream().map(Player::getName).toList());
	}

	/** Сторож между тиками: живой мог телепортироваться прямо сюда. */
	private void watch()
	{
		if (!measuring())
		{
			_live = List.of();
			return;
		}
		final List<Player> live = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			// Невидимый ГМ тоже смотрит.
			if (PhantomNear.getInstance().isTestPlayer(player) || PhantomGuests.watched(player) || (!PhantomManager.getInstance().isPhantom(player) && (player.getClient() != null) && !player.getClient().isDetached()))
			{
				live.add(player);
			}
		}
		_live = live;
		if (live.isEmpty() && !filming.getAsBoolean())
		{
			return;
		}
		for (Group group : _far.values())
		{
			for (Player member : group.members)
			{
				if (live(member, PhantomFarLifeModel.LIVE_EXIT))
				{
					wake(group, "live", true);
					break;
				}
			}
		}
	}

	private boolean live(Player player, int range)
	{
		if (camera.test(player))
		{
			return true;
		}
		for (Player live : _live)
		{
			if ((live != player) && (live.calculateDistance2D(player) < range))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean stranger(Player player, List<Player> own, int range)
	{
		for (Player other : World.getVisibleObjectsInRange(player, Player.class, range))
		{
			if ((other != player) && !own.contains(other))
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Охота без боя ----------

	private void step(Group group, long now)
	{
		final long time = Math.min(PhantomFarLifeModel.MAX_STEP, now - group.steppedAt);
		group.steppedAt = now;
		final ThreadLocalRandom random = ThreadLocalRandom.current();
		final Life leader = _lives.get(group.leader.getObjectId());
		final int due = PhantomFarLifeModel.poisson(leader.meter.killsPerMs() * time, random);
		if (due > 0)
		{
			group.owed.updateAndGet(owed -> Math.min(PhantomFarLifeModel.MAX_OWED, owed + due));
		}
		if (group.dying == null)
		{
			for (Player member : group.members)
			{
				if (random.nextDouble() < Risk.chance(_risk.perHour(_lives.get(member.getObjectId()).place), time))
				{
					group.dying = member;
					break;
				}
			}
		}
		// Награды пишут в базу: не в тике.
		if (((group.owed.get() > 0) || (group.dying != null)) && group.working.compareAndSet(false, true))
		{
			ThreadPool.execute(() -> work(group));
		}
	}

	private void work(Group group)
	{
		try
		{
			while (group.active.get() && (group.owed.get() > 0) && (World.getPlayer(group.leader.getObjectId()) == group.leader))
			{
				final Monster monster = target(group);
				if (monster == null)
				{
					if (group.emptySince == 0)
					{
						group.emptySince = System.currentTimeMillis();
					}
					break;
				}
				group.emptySince = 0;
				group.owed.decrementAndGet();
				// Пати рядом с лидером, иначе ей не достанется опыта.
				for (Player member : group.members)
				{
					if (member != group.leader)
					{
						PhantomCompat.farMove(member, group.leader.calculateDistance2D(monster) < PARTY_RANGE ? group.leader : monster);
					}
				}
				PhantomCompat.farMove(group.leader, monster);
				if (group.active.get() && PhantomCompat.farKill(group.leader, monster))
				{
					killed(group);
				}
			}
			final Player dying = group.dying;
			final Monster killer = dying == null ? null : target(group);
			if ((killer != null) && group.active.get())
			{
				wake(group, "death", false);
				dying.doDie(killer);
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + names(group.members) + " could not hunt without a fight.", e);
			wake(group, "error", true);
		}
		finally
		{
			group.working.set(false);
		}
	}

	/** Моб, которого взял бы автобой; дальше — любой на споте, до кого есть дорога от охотника или от центра спота. */
	private static Monster target(Group group)
	{
		final Player player = group.leader;
		final HuntSpot spot = group.spot;
		final List<Monster> near = new ArrayList<>();
		final List<Monster> others = new ArrayList<>();
		for (Monster monster : World.getVisibleObjectsInRange(player, Monster.class, SEARCH_SPOT))
		{
			if (monster.isAlikeDead() || monster.isRaid() || !monster.isTargetable() || monster.isInvul() || !monster.isShowName() || !monster.isAutoAttackable(player) || (Math.abs(monster.getZ() - player.getZ()) >= HEIGHT) || (monster.calculateDistance2D(spot.entry) > (spot.radius * 1.3)) || fightsOther(group, monster))
			{
				continue;
			}
			(player.calculateDistance2D(monster) <= SEARCH ? near : others).add(monster);
		}
		near.sort(Comparator.comparingDouble(player::calculateDistance2D));
		final GeoEngine geo = GeoEngine.getInstance();
		for (Monster monster : near.subList(0, Math.min(CHECKS, near.size())))
		{
			if (geo.canSeeTarget(player, monster) && reaches(geo, player.getX(), player.getY(), player.getZ(), monster, player))
			{
				return monster;
			}
		}
		others.addAll(near);
		Collections.shuffle(others);
		final Location entry = spot.entry;
		for (Monster monster : others.subList(0, Math.min(CHECKS, others.size())))
		{
			if (reaches(geo, player.getX(), player.getY(), player.getZ(), monster, player) || reaches(geo, entry.getX(), entry.getY(), entry.getZ(), monster, player))
			{
				return monster;
			}
		}
		return null;
	}

	/** Моб уже дерётся с чужим. */
	private static boolean fightsOther(Group group, Monster monster)
	{
		final Creature victim = monster.getAI().getIntention() == Intention.ATTACK ? PhantomCompat.attackTarget(monster) : null;
		return (victim != null) && victim.isPlayable() && !group.members.contains(victim.asPlayer());
	}

	private static boolean reaches(GeoEngine geo, int x, int y, int z, WorldObject to, Player player)
	{
		return PhantomCompat.canMoveToTarget(geo, x, y, z, to.getX(), to.getY(), to.getZ(), player.getInstanceId());
	}

	private void killed(Group group)
	{
		final ThreadLocalRandom random = ThreadLocalRandom.current();
		for (Player member : group.members)
		{
			final Life life = _lives.get(member.getObjectId());
			life.farKills.incrementAndGet();
			for (int i = 0; i < PhantomFarLifeModel.SUPPLIES; i++)
			{
				final double each = life.meter.perKill(i);
				final int itemId = each > 0 ? supply(member, i) : 0;
				if (itemId <= 0)
				{
					continue;
				}
				final long have = PhantomHunterOutfit.count(member, itemId);
				final long spend = Math.min(have, PhantomFarLifeModel.round(each, random));
				if (spend > 0)
				{
					PhantomCompat.farSpend(member, itemId, spend);
				}
				// Кончилось — в городе или без зарядов темп другой: решит полный режим. Банки кончаются и у тех, кто дерётся дальше.
				if ((i < 2) && (have <= spend))
				{
					group.out = true;
				}
			}
		}
	}

	/** Сосы, стрелы, банка и мана-банка, которыми он сейчас пользуется. */
	private static int supply(Player player, int i)
	{
		return i == 0 ? PhantomHunterOutfit.shotId(player) : i == 1 ? PhantomHunterOutfit.ammoId(player) : i == 2 ? player.getAutoUseSettings().getAutoPotionItem() : PhantomCompat.autoManaItem(player);
	}

	// ---------- Замеры ----------

	private void onKill(Player killer, Attackable mob)
	{
		if (!measuring())
		{
			return;
		}
		final Party party = killer.getParty();
		for (Player player : party == null ? List.of(killer) : party.getMembers())
		{
			final Life life = _lives.get(player.getObjectId());
			if ((life != null) && (life.mode == Mode.FULL) && !isFar(player) && (System.currentTimeMillis() >= life.settleUntil))
			{
				life.kills.incrementAndGet();
			}
		}
	}

	private void note(Player player, Life life, HuntSpot spot, long now)
	{
		life.seenAt = now;
		final boolean dead = player.isDead();
		if (dead && !life.dead && (life.mode != null))
		{
			(life.mode == Mode.FAR ? _farTotals : _full).died();
			if ((life.mode == Mode.FULL) && life.calm)
			{
				_risk.died(life.place);
			}
		}
		life.dead = dead;
		if (dead || (spot == null))
		{
			if (life.mode != null)
			{
				collect(player, life, now);
				close(life);
				life.mode = null;
			}
			return;
		}

		final Mode mode = isFar(player) ? Mode.FAR : Mode.FULL;
		if ((life.mode == mode) && ((now - life.sampledAt) < SAMPLE))
		{
			return;
		}
		final String where = where(player, spot);
		if (life.mode != null)
		{
			collect(player, life, now);
		}
		if ((life.mode != mode) || !life.where.equals(where))
		{
			close(life);
			life.mode = mode;
			life.where = where;
			life.place = player.isInParty() ? spot.name + "|party" : spot.name;
			life.meter.at(where);
			life.kills.set(0);
			life.farKills.set(0);
			remember(player, life, now);
		}
		life.calm = !live(player, PhantomFarLifeModel.LIVE_ENTER) && !stranger(player, player.isInParty() ? player.getParty().getMembers() : List.of(), PhantomFarLifeModel.NEIGHBOUR_ENTER);
		if (!life.calm)
		{
			life.crowdedAt = now;
		}
	}

	/** Темп зависит от места, оружия и состава пати. */
	private static String where(Player player, HuntSpot spot)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		final StringBuilder sb = new StringBuilder(spot.name).append('|').append(weapon == null ? 0 : weapon.getObjectId());
		if (player.isInParty())
		{
			player.getParty().getMembers().stream().mapToInt(Player::getObjectId).sorted().forEach(id -> sb.append('|').append(id));
		}
		return sb.toString();
	}

	private static void remember(Player player, Life life, long now)
	{
		life.sampledAt = now;
		life.exp = player.getExp();
		life.sp = player.getSp();
		life.adena = player.getAdena();
		for (int i = 0; i < PhantomFarLifeModel.SUPPLIES; i++)
		{
			life.ids[i] = supply(player, i);
			life.counts[i] = PhantomHunterOutfit.count(player, life.ids[i]);
		}
		life.bag = bag(player, life);
	}

	private static long bag(Player player, Life life)
	{
		long value = 0;
		for (Item item : player.getInventory().getItems())
		{
			final int id = item.getId();
			if ((id != ADENA) && (id != life.ids[0]) && (id != life.ids[1]) && (id != life.ids[2]) && (id != life.ids[3]))
			{
				value += PhantomHunterLoot.value(item);
			}
		}
		return value;
	}

	private void collect(Player player, Life life, long now)
	{
		final long time = now - life.sampledAt;
		final boolean far = life.mode == Mode.FAR;
		final long exp = life.exp;
		final long sp = life.sp;
		final long adena = life.adena;
		final long bag = life.bag;
		final int[] ids = life.ids.clone();
		final long[] counts = life.counts.clone();
		remember(player, life, now);
		final int killed = (far ? life.farKills : life.kills).getAndSet(0);
		if ((time <= 0) || (time > (3 * SAMPLE)) || (!far && ((now - time) < life.settleUntil)))
		{
			return;
		}

		final long[] used = new long[PhantomFarLifeModel.SUPPLIES];
		double spent = 0;
		boolean same = true;
		for (int i = 0; i < used.length; i++)
		{
			same &= ids[i] == life.ids[i];
			if ((ids[i] > 0) && (ids[i] == life.ids[i]))
			{
				used[i] = Math.max(0, counts[i] - life.counts[i]);
				final Item item = player.getInventory().getItemByItemId(ids[i]);
				spent += item == null ? 0 : used[i] * (double) item.getTemplate().getReferencePrice();
			}
		}
		final double gainedExp = Math.max(0, life.exp - exp);
		final double gainedSp = Math.max(0, life.sp - sp);
		final double gainedAdena = Math.max(0, life.adena - adena);
		final double gainedLoot = same ? Math.max(0, life.bag - bag) : 0;
		(far ? _farTotals : _full).add(time, killed, gainedExp, gainedSp, gainedAdena, gainedLoot, spent);
		life.window.add(time, killed, gainedExp, gainedSp, gainedAdena, gainedLoot, spent);
		if (far)
		{
			life.farMs += time;
			return;
		}
		life.meter.add(time, killed, used);
		if (life.calm)
		{
			_risk.lived(life.place, time);
		}
	}

	/** Отрезок в одном режиме кончился. Самопроверка сравнивает упрощённый со следующим за ним полным: на его длину и темп вход уже не влиял. */
	private void close(Life life)
	{
		// Последняя проба может довести счётчик до лимита и при смерти или уходе в город.
		if ((life.mode == Mode.FAR) && (life.farMs >= farMax()))
		{
			life.farMs = 0;
			life.meter.again();
		}
		final Totals window = life.window;
		life.window = new Totals();
		if (_test == 0)
		{
			life.farWindow = null;
			return;
		}
		if (life.mode == Mode.FAR)
		{
			life.farWindow = window.ms >= TEST_WINDOW ? window : null;
			life.farWhere = life.where;
			return;
		}
		if ((life.farWindow != null) && (window.ms >= TEST_WINDOW) && life.where.equals(life.farWhere))
		{
			_pairs.add(life.farWindow, window);
		}
		life.farWindow = null;
	}

	// ---------- Отчёт ----------

	void tickTook(long nanos)
	{
		if (measuring())
		{
			_ticks.add(nanos);
		}
	}

	/** Раз в 10 с, вне решений охотников. */
	void control(long now)
	{
		for (Group group : _far.values())
		{
			if (!group.active.get())
			{
				release(group);
				continue;
			}
			// Охотник вышел из мира: его тика больше нет.
			if ((now - group.stamp) > (3 * SAMPLE))
			{
				wake(group, "gone", false);
			}
		}
		if (!measuring())
		{
			_logAt = 0;
			return;
		}
		start();
		if (_test > 0)
		{
			testReport(now);
		}
		final long every = PhantomHuntersConfig.HUNTER_FAR_LIFE_LOG_MINUTES * 60000L;
		if (every <= 0)
		{
			return;
		}
		if (_logAt == 0)
		{
			_logAt = now;
			_ticks.take();
			load(now);
			return;
		}
		if ((now - _logAt) >= every)
		{
			_logAt = now;
			final Totals full = _full.copy();
			final Totals far = _farTotals.copy();
			final long[] ticks = _ticks.take();
			load(now);
			_load += ", tick avg " + ticks[1] + " ms, p95 " + ticks[2] + " ms, max " + ticks[3] + " ms";
			LOGGER.info(getClass().getSimpleName() + ": Far life" + (enabled() ? "" : " off") + ": hunting " + count(Mode.FULL, now) + " fully and " + count(Mode.FAR, now) + " without a fight; full: " + line(full.since(_fullBefore)) + "; far: " + line(far.since(_farBefore)) + "; entered " + _entered + ", back " + new TreeMap<>(_wakes) + "; " + _load + ".");
			_fullBefore = full;
			_farBefore = far;
		}
		if ((now - _statusAt) >= STATUS_INTERVAL)
		{
			_statusAt = now;
			status(now);
		}
	}

	private int count(Mode mode, long now)
	{
		int count = 0;
		for (Life life : _lives.values())
		{
			if ((life.mode == mode) && ((now - life.seenAt) < (3 * SAMPLE)))
			{
				count++;
			}
		}
		return count;
	}

	private static String line(Totals totals)
	{
		final double[] rates = totals.rates();
		return String.format(Locale.ROOT, "%.1f h, per hour kills %.1f, exp %.0f, sp %.0f, adena %.0f, loot %.0f, supplies %.0f, deaths %.3f", totals.ms / 3600000.0, rates[0], rates[1], PhantomFarLifeModel.perHour(totals.sp, totals.ms), rates[2], rates[3], rates[4], PhantomFarLifeModel.perHour(totals.deaths, totals.ms));
	}

	/** Процессорное время всего сервера и память: разница двух прогонов и есть польза режима. */
	private void load(long now)
	{
		final Duration cpu = ProcessHandle.current().info().totalCpuDuration().orElse(null);
		final Runtime runtime = Runtime.getRuntime();
		_load = (cpu != null) && (_cpuBefore != null) && (now > _cpuAt) ? String.format(Locale.ROOT, "server cpu %.2f cores, ", cpu.minus(_cpuBefore).toMillis() / (double) (now - _cpuAt)) : "";
		_load += "heap " + ((runtime.totalMemory() - runtime.freeMemory()) >> 20) + " MB";
		_cpuBefore = cpu;
		_cpuAt = now;
	}

	private void status(long now)
	{
		final StringBuilder sb = new StringBuilder(1024);
		sb.append("{\"time\":").append(now).append(",\"enabled\":").append(enabled());
		sb.append(",\"entered\":").append(_entered).append(",\"wakes\":{");
		boolean first = true;
		for (Map.Entry<String, Integer> wake : new TreeMap<>(_wakes).entrySet())
		{
			sb.append(first ? "\"" : ",\"").append(wake.getKey()).append("\":").append(wake.getValue());
			first = false;
		}
		sb.append("},\"load\":\"").append(_load).append('"');
		json(sb, "full", _full.copy(), count(Mode.FULL, now));
		json(sb, "far", _farTotals.copy(), count(Mode.FAR, now));
		sb.append('}');
		try
		{
			final Path file = Path.of(STATUS_FILE);
			final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, sb, StandardCharsets.UTF_8);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.FINE, getClass().getSimpleName() + ": could not write " + STATUS_FILE + ".", e);
		}
	}

	private static void json(StringBuilder sb, String name, Totals totals, int hunters)
	{
		final double[] rates = totals.rates();
		sb.append(String.format(Locale.ROOT, ",\"%s\":{\"hunters\":%d,\"hours\":%.2f,\"killsPerHour\":%.2f,\"expPerHour\":%.0f,\"spPerHour\":%.0f,\"adenaPerHour\":%.0f,\"lootPerHour\":%.0f,\"suppliesPerHour\":%.0f,\"deaths\":%d,\"deathsPerHour\":%.4f}", name, hunters, totals.ms / 3600000.0, rates[0], rates[1], PhantomFarLifeModel.perHour(totals.sp, totals.ms), rates[2], rates[3], rates[4], totals.deaths, PhantomFarLifeModel.perHour(totals.deaths, totals.ms)));
	}

	// ---------- Самопроверка ----------

	/**
	 * Самопроверка FARLIFE ({@code HuntersSelfTest}, только на копии мира): одни и те же охотники по очереди 10 минут полностью и 10 минут упрощённо, режим включается сам.
	 * Час или дольше, пока не наберётся {@value #TEST_PAIRS} пар; итог — строки SelfTest FARLIFE.
	 */
	void selfTest(long now)
	{
		if (!PhantomCompat.FAR_LIFE)
		{
			LOGGER.info(getClass().getSimpleName() + ": SelfTest FARLIFE: not supported on this chronicle.");
			return;
		}
		_pairs = new Comparison();
		_testFull = _full.copy();
		_testFar = _farTotals.copy();
		_testReport = now;
		_test = now;
		LOGGER.info(getClass().getSimpleName() + ": SelfTest FARLIFE: the same hunters fight for " + (PhantomFarLifeModel.MEASURE / 60000) + " minutes and hunt without a fight for " + (TEST_FAR / 60000) + ", then compared; " + (TEST_MIN / 60000) + "-" + (TEST_MAX / 60000) + " minutes.");
	}

	private void testReport(long now)
	{
		final long time = now - _test;
		final boolean end = (time >= TEST_MAX) || ((time >= TEST_MIN) && (_pairs.pairs() >= TEST_PAIRS));
		if (!end && ((now - _testReport) < TEST_REPORT))
		{
			return;
		}
		_testReport = now;
		final String prefix = getClass().getSimpleName() + ": SelfTest FARLIFE: ";
		LOGGER.info(prefix + (time / 60000) + " min, pairs " + _pairs.pairs() + ", now " + count(Mode.FULL, now) + " full and " + count(Mode.FAR, now) + " far, back " + new TreeMap<>(_wakes) + ".");
		if (!end)
		{
			return;
		}
		for (int i = 0; i < Comparison.NAMES.length; i++)
		{
			final Boolean same = i < Comparison.JUDGED ? _pairs.same(i, TOLERANCE) : null;
			LOGGER.info(prefix + String.format(Locale.ROOT, "%s per hour: full %.1f, far %.1f, ratio %.3f +- %.3f", Comparison.NAMES[i], _pairs.full(i), _pairs.far(i), _pairs.ratio(i), _pairs.error(i)) + (i >= Comparison.JUDGED ? " (for information)" : same == null ? " — NOT ENOUGH DATA" : same ? " — OK" : " — WRONG"));
		}
		LOGGER.info(prefix + "everyone, full: " + line(_full.copy().since(_testFull)) + "; far: " + line(_farTotals.copy().since(_testFar)) + ".");
		LOGGER.info(prefix + "done.");
		_test = 0;
	}

	static PhantomFarLife getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		private static final PhantomFarLife INSTANCE = new PhantomFarLife();
	}
}
