// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.io.File;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanModel.End;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanModel.Man;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanModel.Road;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanModel.Side;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanStore.Lot;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanStore.Trip;
import org.l2jmobius.gameserver.managers.world.X10World;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: караван между городами (docs/PHANTOMS.md, раздел 4.241; ключ {@code CaravanEnabled}, по умолчанию выключен; хроники с {@link PhantomCompat#ESCROW} и дорогами {@code L2HubCaravanRoads.xml}).
 * <ul>
 * <li>Груз — сырьё, которого не хватает в городе прибытия: его покупают у пешек у города отправления на деньги вкладчиков ({@link PhantomCaravanStore}).</li>
 * <li>Возница — пешка, идёт шагом. Охрана — пешки и живые, которые сами записались. По дороге засады: мобы под уровень охраны и, реже, грабители из боевых кланов и записавшиеся живые.</li>
 * <li>Довёл — груз продают пешкам в городе, прибыль делят вкладчики и охрана. Убили возницу грабители — им часть груза, остальное пропало. Мобы или посторонний — пропало всё. Не сложилось — груз вкладчикам.</li>
 * </ul>
 * В тике — только память. База — в одном рабочем потоке под общим замком кассы. После перезапуска недошедший караван возвращает груз вкладчикам, начатый торг продолжается.
 */
public final class PhantomCaravan
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCaravan.class.getName());
	private static final File ROADS = new File("data/L2HubCaravanRoads.xml");

	/** Проход рабочего потока, пока что-то идёт; в покое — реже. */
	private static final long WORK_GAP = 20000;
	private static final long IDLE_GAP = 5 * 60000L;
	private static final long WARM_UP = 15 * 60000L;
	/** Не собрались — следующая попытка не раньше. */
	private static final long RETRY = 30 * 60000L;
	private static final long MARKET_TIME = 10 * 60000L;
	private static final long DAY = 86400000;
	private static final int MAX_LOTS = 8;
	private static final int MAX_INVESTORS = 4;
	private static final int MIN_GUARDS = 2;
	/** Живых на каждой стороне. */
	private static final int MAX_LIVE = 5;
	private static final int LEVELS = 15;
	/** Мельче этого партия не стоит дороги. */
	private static final long MIN_LOT = 5000;
	private static final int FOLLOW = 220;
	private static final int FAR = 3000;
	private static final int SIGHT = 1500;
	private static final int MOB_LEAD = 700;
	private static final int ROBBER_LEAD = 3000;
	private static final int STRIKE = 900;
	private static final int REACHED = 90;
	private static final long STUCK = 30000;
	private static final int MAX_STUCK = 12;
	private static final long STRAGGLERS = 60000;
	private static final long REST = 40000;
	/** Грабители не взяли с наскока — уходят. */
	private static final long RAID_TIME = 180000;
	private static final int TALK_RANGE = 250;
	/** Груз самопроверки: уголь. */
	private static final int SAMPLE = 1870;

	private static final String[] CALL_LINES = { "караван из %s в %s, отправление через %d мин. нужна охрана, подходите ко мне", "веду груз из %s в %s. кто в охрану? выходим через %d мин, плачу из прибыли" };
	private static final String[] LEAVE_LINES = { "всё, трогаемся. держитесь рядом", "пошли. далеко не отставать" };
	private static final String[] AMBUSH_LINES = { "засада! прикройте меня", "к оружию, на нас напали" };
	private static final String[] ROBBER_LINES = { "стой, приехали. груз наш", "кошелёк или жизнь, торгаш" };
	private static final String[] ARRIVED_LINES = { "дошли! спасибо всем, сейчас распродам и рассчитаюсь", "добрались. распродаю груз, доля каждому придёт" };

	private enum Stage
	{
		GATHER,
		ROAD
	}

	private static final class Ambush
	{
		final double at;
		final boolean robbers;
		boolean begun;
		boolean over;
		long since;

		Ambush(double at, boolean robbers)
		{
			this.at = at;
			this.robbers = robbers;
		}
	}

	/** Участник: пешка или живой. */
	private static final class Crew
	{
		/** Перезашёл — новый объект с тем же номером: подменяет {@link PhantomCaravan#watch}. */
		volatile Player player;
		final Side side;
		final boolean live;
		volatile long seconds;
		volatile boolean fallen;

		final long joined = System.currentTimeMillis();

		Crew(Player player, Side side, boolean live)
		{
			this.player = player;
			this.side = side;
			this.live = live;
		}
	}

	private static final class Run
	{
		final long trip;
		final Road road;
		final Player driver;
		final Map<Integer, Crew> crew = new ConcurrentHashMap<>();
		final List<Ambush> ambushes = new ArrayList<>();
		final List<String> cargo;
		volatile Stage stage = Stage.GATHER;
		volatile long since;
		long departs;
		int next = 1;
		/** Длина дороги до точки {@link #next}. */
		double passed;
		final double length;
		List<Creature> mobs = List.of();
		long waits;
		long rests;
		int lastX;
		int lastY;
		long movedAt;
		int stuck;
		long seenAt;
		volatile double travelled;
		volatile End end;
		int calls;
		Ambush lastCry;
		/** Караван встретил грабителей: дальше бьётся вся шайка. */
		volatile boolean met;
		/** Живые, что записались в охрану и ударили своих. */
		final Set<Integer> traitors = ConcurrentHashMap.newKeySet();

		Run(long trip, Road road, Player driver, List<String> cargo, long now, long departs)
		{
			this.trip = trip;
			this.road = road;
			this.driver = driver;
			this.cargo = cargo;
			this.departs = departs;
			since = now;
			seenAt = now;
			movedAt = now;
			passed = road.passed(1);
			length = road.length();
		}

		List<Crew> side(Side side)
		{
			return crew.values().stream().filter(one -> one.side == side).toList();
		}
	}

	/** Исход, который рабочий поток ещё не записал. Повтор безопасен: рейс уже закрыт — ничего не изменится. */
	private record Ending(long trip, End end, List<Man> people)
	{
	}

	private List<Road> _roads;
	/** Дороги заняты только на время похода орды High Five. */
	static volatile java.util.function.Function<Player, PhantomEvents.Drive> defence;
	static volatile java.util.function.Predicate<Player> defending;

	static volatile java.util.function.Predicate<Road> blocked;

	static boolean onRoad(java.util.function.Predicate<Road> match)
	{
		final Run run = getInstance()._run;
		return (run != null) && match.test(run.road);
	}

	private volatile Run _run;
	private volatile Ending _ending;
	/** Кого отпустили: вернуть на кач его же тиком. */
	private final Set<Integer> _released = ConcurrentHashMap.newKeySet();
	private final AtomicBoolean _working = new AtomicBoolean();
	private volatile List<Player> _people = List.of();
	private volatile boolean _wanted;
	private volatile boolean _active;
	private boolean _ready;
	private boolean _absent;
	private boolean _booted;
	private volatile long _next;
	private long _nextWork;
	private long _nextTidy;
	private long _warned;
	private volatile long _start;
	private volatile boolean _test;
	private volatile End _tested;
	private boolean _wasOn;

	private PhantomCaravan()
	{
		PhantomEscrow.voice(PhantomCaravanStore.SALE, paid -> String.format(tr(paid.back() ? "Партия каравана не продана, вернулось %2$s аден." : "Плата за охрану каравана: %2$s аден."), paid.subject(), paid.amount()));
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.CARAVAN_ENABLED && PhantomEscrow.supported();
	}

	// ---------- Тик ----------

	/** Раз в 10 с из {@code PhantomHunterManager.control}; и при выключенном ключе, пока есть что вернуть. */
	void control(List<Player> hunters, long now)
	{
		if (!PhantomEscrow.supported())
		{
			return;
		}
		if (_start == 0)
		{
			_start = now;
		}
		if (enabled())
		{
			_absent = false;
			PhantomCaravanCommand.register();
		}
		// Секретных тут нет ни в одной роли: ник вкладчика и покупателя ложится в лог и в кассу.
		_people = hunters.stream().filter(player -> !PhantomManager.getInstance().isSecret(player)).toList();
		final Run run = _run;
		if (run != null)
		{
			watch(run, now);
		}
		else if (enabled() && !_wanted && (_ending == null) && !_active && (now >= _next) && (now >= (_start + WARM_UP)) && !hunters.isEmpty())
		{
			_wanted = true;
			_nextWork = 0;
		}
		if (!_absent && (now >= _nextWork))
		{
			kick(now);
		}
	}

	/** Время вышло, осада, выключили, возница пропал — развязать здесь: его собственный тик мог замолчать. */
	private void watch(Run run, long now)
	{
		for (Map.Entry<Integer, Crew> one : run.crew.entrySet())
		{
			final Player fresh = World.getPlayer(one.getKey());
			if (fresh != null)
			{
				one.getValue().player = fresh;
			}
		}
		if (run.end != null)
		{
			close(run, now);
			return;
		}
		if (!enabled() || !run.driver.isOnline() || ((now - run.seenAt) > 120000) || siege() || ((run.stage == Stage.ROAD) && ((now - run.since) > PhantomCaravanModel.limit(run.length))) || run.driver.isInsideZone(ZoneId.SIEGE))
		{
			LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + " is called off" + (run.driver.isOnline() ? "." : ", the driver is gone."));
			run.end = End.BACK;
			close(run, now);
			return;
		}
		if (run.stage == Stage.GATHER)
		{
			gather(run, now);
			return;
		}
		for (Crew one : run.crew.values())
		{
			if ((one.side == Side.GUARD) && !one.fallen && near(run, one.player, PhantomCaravanModel.NEAR))
			{
				one.seconds += 10;
			}
		}
	}

	private static boolean siege()
	{
		return CastleManager.getInstance().getCastles().stream().anyMatch(castle -> castle.getSiege().isInProgress());
	}

	private static boolean near(Run run, Player player, int range)
	{
		return player.isOnline() && !player.isDead() && (player.getInstanceId() == run.driver.getInstanceId()) && (player.calculateDistance2D(run.driver) <= range);
	}

	private void gather(Run run, long now)
	{
		for (Player player : World.getVisibleObjectsInRange(run.driver, Player.class, TALK_RANGE))
		{
			// Подошёл и выбрал возницу целью — поговорить.
			if (PhantomNear.isHuman(player) && (player.getTarget() == run.driver) && _greeted.add(player.getObjectId()))
			{
				PhantomCaravanCommand.show(player, "");
			}
		}
		final long left = run.departs - now;
		if (left > 0)
		{
			if ((run.calls == 0) || ((run.calls == 1) && (left < 180000)))
			{
				run.calls++;
				final boolean en = en();
				PhantomChat.getInstance().hunterShout(run.driver, PhantomSpeech.format(CALL_LINES[Rnd.get(CALL_LINES.length)], PhantomCaravanModel.town(run.road.from(), true, en), PhantomCaravanModel.town(run.road.to(), false, en), Math.max(1, Math.round(left / 60000.0))));
			}
			return;
		}
		if (run.side(Side.GUARD).stream().filter(one -> near(run, one.player, PhantomCaravanModel.NEAR)).count() < MIN_GUARDS)
		{
			LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + " has no guards, the cargo goes back.");
			run.end = End.BACK;
			close(run, now);
			return;
		}
		run.stage = Stage.ROAD;
		run.since = now;
		run.movedAt = now;
		_nextWork = 0;
		plan(run);
		say(run.driver, LEAVE_LINES);
		LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + " leaves " + run.road.name() + ", " + run.side(Side.GUARD).size() + " guards, " + run.ambushes.size() + " ambushes ahead.");
		for (Crew one : run.crew.values())
		{
			if (one.live && one.player.isOnline())
			{
				one.player.sendMessage(tr(one.side == Side.GUARD ? "Караван вышел. Держись рядом с возницей: платят тем, кто прошёл с ним не меньше половины пути." : "Караван вышел. Где он сейчас — .caravan. Возьмёшь возницу — часть груза твоя."));
			}
		}
	}

	private static void plan(Run run)
	{
		final List<Double> places = PhantomCaravanModel.ambushes(run.length, PhantomHuntersConfig.CARAVAN_AMBUSHES, ThreadLocalRandom.current());
		final int robbed = !places.isEmpty() && (Rnd.get(100) < PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE) ? Rnd.get(places.size()) : -1;
		for (int i = 0; i < places.size(); i++)
		{
			run.ambushes.add(new Ambush(places.get(i), i == robbed));
		}
	}

	// ---------- Тик участника ----------

	/** @return занят караваном: в рейд, пати и на ивент не звать */
	static boolean busy(Player player)
	{
		final var duty = defending;
		if ((player != null) && (duty != null) && duty.test(player))
		{
			return true;
		}
		final Run run = player == null ? null : getInstance()._run;
		if (run == null)
		{
			return false;
		}
		final Crew one = run.crew.get(player.getObjectId());
		return (run.driver == player) || ((one != null) && !one.live && !one.fallen);
	}

	/** @return они по разные стороны одного каравана: драка по правилам, а не обида на всю жизнь */
	static boolean opposed(Player first, Player second)
	{
		final Run run = (first == null) || (second == null) ? null : getInstance()._run;
		if (run == null)
		{
			return false;
		}
		final Side one = out(run, first) ? null : side(run, first);
		final Side other = out(run, second) ? null : side(run, second);
		return (one != null) && (other != null) && (one != other);
	}

	/** Погибла и вернулась к своим делам: каравана для неё больше нет. */
	private static boolean out(Run run, Player player)
	{
		final Crew one = run.crew.get(player.getObjectId());
		return (one != null) && one.fallen;
	}

	/** Возница и его рейс до этого часа не кончится: встречу раньше не назначать. */
	static boolean leads(Player player, long at)
	{
		final Run run = getInstance()._run;
		return (run != null) && (run.driver == player) && (at <= (Math.max(run.since, run.departs) + PhantomCaravanModel.limit(run.length)));
	}

	/**
	 * Участника каравана ударил игрок. Живой охранник, что прицельно бьёт своих, — больше не охранник: долю теряет, и охрана его бьёт.
	 * @return удар — дело каравана: обычного ответа и обиды нет
	 */
	static boolean struck(Player player, Player enemy)
	{
		if (!busy(player))
		{
			return false;
		}
		final Run run = getInstance()._run;
		final Crew one = (run == null) || (side(run, player) != Side.GUARD) ? null : run.crew.get(enemy.getObjectId());
		if ((one != null) && one.live && (one.side == Side.GUARD) && (enemy.getTarget() == player) && run.crew.remove(enemy.getObjectId(), one))
		{
			run.traitors.add(enemy.getObjectId());
			enemy.sendMessage(tr("Ты ударил своих: из охраны каравана тебя выгнали, доли не будет."));
			LOGGER.info(PhantomCaravan.class.getSimpleName() + ": #" + run.trip + ": the guard " + enemy.getName() + " strikes " + player.getName() + " and is out.");
		}
		return true;
	}

	private static Side side(Run run, Player player)
	{
		final Crew one = run.crew.get(player.getObjectId());
		return player == run.driver ? Side.GUARD : one == null ? null : one.side;
	}

	/** Погиб охотник; {@code killer} — игрок или хозяин убийцы, {@code null} — моб. */
	static void fell(Player player, Player killer)
	{
		final Run run = getInstance()._run;
		if (run == null)
		{
			return;
		}
		if (player == run.driver)
		{
			if (run.end == null)
			{
				run.end = run.stage == Stage.GATHER ? End.BACK : (killer != null) && (side(run, killer) == Side.ROBBER) ? End.ROBBED : End.LOST;
				LOGGER.info(PhantomCaravan.class.getSimpleName() + ": #" + run.trip + ": the driver " + player.getName() + " is killed by " + (killer == null ? "a monster" : killer.getName()) + ", " + run.end + ".");
			}
			return;
		}
		final Crew one = run.crew.get(player.getObjectId());
		if ((one != null) && !one.live)
		{
			one.fallen = true;
			player.setRunning();
		}
	}

	/** Из тика охотника: идёт с караваном, охраняет или грабит. */
	PhantomEvents.Drive drive(Player player, long now)
	{
		final var guard = defence;
		if (guard != null)
		{
			final var duty = guard.apply(player);
			if (duty != PhantomEvents.Drive.NONE)
			{
				return duty;
			}
		}
		final Run run = _run;
		final boolean driver = (run != null) && (run.driver == player);
		final Crew one = run == null ? null : run.crew.get(player.getObjectId());
		if (!driver && ((one == null) || one.fallen))
		{
			if (player.isDead() || !_released.remove(player.getObjectId()))
			{
				return PhantomEvents.Drive.NONE;
			}
			player.setRunning();
			// В пати его ведёт она: на свой спот не уводить.
			return player.isInParty() ? PhantomEvents.Drive.NONE : PhantomEvents.Drive.DONE;
		}
		if (driver)
		{
			run.seenAt = now;
		}
		if (player.isDead())
		{
			return PhantomEvents.Drive.NONE;
		}
		// Звать в пати его нельзя, но успел вступить раньше, чем собрали караван, — остаётся там. И на встречу с живым, назначенную в пути, охранника отпускают.
		if (player.isInParty() || (!driver && PhantomMeetings.goes(player.getName(), now)))
		{
			LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + ": " + player.getName() + " leaves the caravan for " + (player.isInParty() ? "a party." : "a meeting."));
			if (driver)
			{
				if (run.end == null)
				{
					run.end = End.BACK;
				}
			}
			else
			{
				run.crew.remove(player.getObjectId());
			}
			player.setRunning();
			return PhantomEvents.Drive.NONE;
		}
		if (player.isTeleporting() || player.isCastingNow())
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		if (player.isSitting())
		{
			player.standUp();
			return PhantomEvents.Drive.FIGHTS;
		}
		if (run.end != null)
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		if (driver)
		{
			lead(run, player, now);
		}
		else if (one.side == Side.ROBBER)
		{
			raid(run, player);
		}
		else
		{
			guard(run, player);
		}
		return PhantomEvents.Drive.FIGHTS;
	}

	/**
	 * Место сбора: у первой точки дороги, по кругу.
	 * @return {@code false} — не доехать: на билет не хватает
	 */
	private static boolean stand(Run run, Player player)
	{
		final int[] at = run.road.points()[0];
		final double angle = Math.floorMod(player.getObjectId(), 8) * (Math.PI / 4);
		final int ring = player == run.driver ? 0 : 120;
		final Location place = new Location(at[0] + (int) (Math.cos(angle) * ring), at[1] + (int) (Math.sin(angle) * ring), at[2]);
		final double distance = player.calculateDistance2D(place);
		if (distance > FAR)
		{
			return fly(player, at);
		}
		if ((distance > 100) && !player.isMoving())
		{
			player.setRunning();
			PhantomHunterManager.runTo(player, place);
		}
		return true;
	}

	/** Доехать до каравана за свои (раздел 4.244). */
	private static boolean fly(Player player, int[] at)
	{
		final Location to = new Location(at[0], at[1], at[2]);
		if (!PhantomHunterManager.payTrip(player, to))
		{
			return false;
		}
		player.getAI().setIntentionActive();
		player.teleToLocation(to, true);
		return true;
	}

	private static boolean affords(Player player, int[] at)
	{
		return PhantomFares.affords(player, new Location(at[0], at[1], at[2]));
	}

	/** Собрали, а денег на дорогу уже нет: остаётся при своих делах. */
	private static void stays(Run run, Player player)
	{
		run.crew.remove(player.getObjectId());
		player.setRunning();
		LOGGER.info(PhantomCaravan.class.getSimpleName() + ": #" + run.trip + ": " + player.getName() + " cannot pay the gatekeeper and stays.");
	}

	private void lead(Run run, Player driver, long now)
	{
		if (run.stage == Stage.GATHER)
		{
			if (!stand(run, driver))
			{
				LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + ": the driver " + driver.getName() + " cannot pay the gatekeeper, the cargo goes back.");
				run.end = End.BACK;
			}
			return;
		}
		ambush(run, now);
		final List<Creature> foes = foes(run);
		if (!foes.isEmpty())
		{
			run.rests = now;
			run.waits = 0;
			run.movedAt = now;
			if (driver.isMoving())
			{
				driver.getAI().setIntentionActive();
			}
			return;
		}
		final boolean hurt = ((now - run.rests) < REST) && run.side(Side.GUARD).stream().anyMatch(one -> near(run, one.player, PhantomCaravanModel.NEAR) && (one.player.getCurrentHp() < (one.player.getMaxHp() * 0.6)));
		final boolean behind = run.side(Side.GUARD).stream().anyMatch(one -> !one.fallen && near(run, one.player, FAR) && !near(run, one.player, 1000));
		final boolean waits = hurt || behind;
		run.waits = waits ? (run.waits == 0 ? now : run.waits) : 0;
		if (!PhantomCaravanModel.goes(false, waits, waits ? now - run.waits : 0, STRAGGLERS))
		{
			run.movedAt = now;
			if (driver.isMoving())
			{
				driver.getAI().setIntentionActive();
			}
			return;
		}
		final int[] point = run.road.points()[run.next];
		final double left = Math.hypot(point[0] - driver.getX(), point[1] - driver.getY());
		// Что-то унесло его с дороги: прямая дальше 3000 идёт без геодаты, сквозь стены.
		if (left > FAR)
		{
			putBack(run, driver, now);
			return;
		}
		run.travelled = run.passed - left;
		if (left <= REACHED)
		{
			if (run.next == (run.road.points().length - 1))
			{
				run.end = End.ARRIVED;
				LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + " arrives after " + ((now - run.since) / 60000) + " min.");
				return;
			}
			run.next++;
			run.passed = run.road.passed(run.next);
			walk(driver, run.road.points()[run.next]);
			return;
		}
		if (Math.hypot(driver.getX() - run.lastX, driver.getY() - run.lastY) > 30)
		{
			run.lastX = driver.getX();
			run.lastY = driver.getY();
			run.movedAt = now;
		}
		else if ((now - run.movedAt) > STUCK)
		{
			putBack(run, driver, now);
			return;
		}
		if (!driver.isMoving())
		{
			walk(driver, point);
		}
	}

	/** Дорога проверена, а сойти с неё могла драка: на неё же и возвращается. */
	private static void putBack(Run run, Player driver, long now)
	{
		run.movedAt = now;
		LOGGER.info(PhantomCaravan.class.getSimpleName() + ": #" + run.trip + " is stuck at " + driver.getX() + " " + driver.getY() + " " + driver.getZ() + ", point " + run.next + ".");
		if (++run.stuck > MAX_STUCK)
		{
			run.end = End.BACK;
			return;
		}
		final int[] back = run.road.place(run.travelled);
		driver.getAI().setIntentionActive();
		driver.teleToLocation(new Location(back[0], back[1], back[2]), false);
	}

	private static void walk(Player driver, int[] point)
	{
		driver.setWalking();
		driver.getAI().setIntentionMoveTo(new Location(point[0], point[1], point[2]));
	}

	private static void guard(Run run, Player player)
	{
		if (run.stage == Stage.GATHER)
		{
			if (!stand(run, player))
			{
				stays(run, player);
			}
			return;
		}
		final Creature foe = foes(run).stream().min(Comparator.comparingDouble(player::calculateDistance3D)).orElse(null);
		if ((foe != null) && (player.calculateDistance3D(foe) <= (SIGHT * 2)))
		{
			PhantomCompanionManager.fight(player, foe);
			return;
		}
		follow(run, player);
	}

	private static void follow(Run run, Player player)
	{
		final double distance = player.calculateDistance2D(run.driver);
		if (distance > FAR)
		{
			player.getAI().setIntentionActive();
			player.teleToLocation(new Location(run.driver.getX(), run.driver.getY(), run.driver.getZ()), true);
		}
		else if (distance > FOLLOW)
		{
			if (distance > (FOLLOW * 2))
			{
				player.setRunning();
			}
			else
			{
				player.setWalking();
			}
			final double angle = Math.floorMod(player.getObjectId(), 6) * (Math.PI / 3);
			PhantomHunterManager.runTo(player, new Location(run.driver.getX() + (int) (Math.cos(angle) * 110), run.driver.getY() + (int) (Math.sin(angle) * 110), run.driver.getZ()));
		}
	}

	/** Грабитель ждёт в засаде, бьёт того, кто ближе и мешает, а потом возницу. */
	private void raid(Run run, Player player)
	{
		final Ambush ambush = run.ambushes.stream().filter(one -> one.robbers && one.begun).findFirst().orElse(null);
		if ((ambush == null) || ambush.over)
		{
			return;
		}
		final int[] at = run.road.place(ambush.at);
		// Начали — бьётся вся шайка, а не тот, к кому возница подошёл.
		if (!run.met)
		{
			final double angle = Math.floorMod(player.getObjectId(), 6) * (Math.PI / 3);
			final Location place = new Location(at[0] + (int) (Math.cos(angle) * 150), at[1] + (int) (Math.sin(angle) * 150), at[2]);
			if (player.calculateDistance2D(place) > FAR)
			{
				if (!fly(player, at))
				{
					stays(run, player);
				}
			}
			else if ((player.calculateDistance2D(place) > 100) && !player.isMoving())
			{
				player.setRunning();
				PhantomHunterManager.runTo(player, place);
			}
			return;
		}
		final Player guard = run.side(Side.GUARD).stream().filter(one -> !one.fallen && !one.player.isDead() && near(run, one.player, SIGHT)).map(one -> one.player).min(Comparator.comparingDouble(player::calculateDistance2D)).orElse(null);
		final Player victim = (guard != null) && (player.calculateDistance2D(guard) < 300) ? guard : run.driver;
		PhantomCompanionManager.fight(player, victim);
	}

	/** Начать засаду, когда возница подошёл; закончить, когда нападать некому. */
	private void ambush(Run run, long now)
	{
		for (Ambush ambush : run.ambushes)
		{
			if (ambush.over)
			{
				continue;
			}
			if (!ambush.begun)
			{
				if (run.travelled < (ambush.at - (ambush.robbers ? ROBBER_LEAD : MOB_LEAD)))
				{
					return;
				}
				ambush.begun = true;
				ambush.since = now;
				if (ambush.robbers)
				{
					if (!hire(run))
					{
						ambush.over = true;
					}
					return;
				}
				final int guards = (int) run.side(Side.GUARD).stream().filter(one -> near(run, one.player, FAR)).count();
				final int[] at = run.road.place(ambush.at);
				run.mobs = X10World.ambush(at[0], at[1], at[2], level(run), PhantomCaravanModel.gang(guards));
				ambush.over = run.mobs.isEmpty();
				return;
			}
			if (ambush.robbers)
			{
				final boolean here = near(run, run.driver, 0) && run.side(Side.ROBBER).stream().anyMatch(one -> !one.live && !one.fallen && one.player.isOnline() && !one.player.isDead());
				final int[] at = run.road.place(ambush.at);
				// Ближний стоит впереди места засады: охрана кинется на него раньше, чем возница дойдёт.
				final boolean met = (Math.hypot(at[0] - run.driver.getX(), at[1] - run.driver.getY()) < STRIKE) || run.side(Side.ROBBER).stream().anyMatch(one -> !one.live && !one.fallen && near(run, one.player, STRIKE));
				if (met && !run.met)
				{
					run.met = true;
					ambush.since = now;
					run.side(Side.ROBBER).stream().filter(one -> !one.live && !one.fallen).findFirst().ifPresent(one -> say(one.player, ROBBER_LINES));
					say(run.driver, AMBUSH_LINES);
				}
				if (!here || (run.met && ((now - ambush.since) > RAID_TIME)))
				{
					ambush.over = true;
					LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + ": the robbers give up.");
					run.side(Side.ROBBER).stream().filter(one -> !one.live).forEach(one -> release(run, one));
				}
				return;
			}
			final List<Creature> alive = run.mobs.stream().filter(mob -> !mob.isAlikeDead() && mob.isSpawned()).toList();
			if (alive.isEmpty())
			{
				ambush.over = true;
				run.mobs = List.of();
				LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + ": the ambush is beaten off, " + run.side(Side.GUARD).stream().filter(one -> !one.fallen).count() + " guards left.");
				return;
			}
			if (run.lastCry != ambush)
			{
				run.lastCry = ambush;
				say(run.driver, AMBUSH_LINES);
			}
			run.mobs = alive;
			for (Creature mob : alive)
			{
				X10World.sic(mob, prey(run, mob));
			}
			return;
		}
	}

	/** Моб бьёт охрану, что под носом, иначе идёт к вознице. Посторонних не трогает. */
	private static Player prey(Run run, Creature mob)
	{
		return run.side(Side.GUARD).stream().filter(one -> !one.fallen && near(run, one.player, SIGHT) && (one.player.calculateDistance3D(mob) < 200)).map(one -> one.player).findFirst().orElse(run.driver);
	}

	private static int level(Run run)
	{
		return (int) Math.round(run.side(Side.GUARD).stream().filter(one -> near(run, one.player, FAR)).mapToInt(one -> one.player.getLevel()).average().orElse(run.driver.getLevel()));
	}

	/**
	 * Кого бьёт охрана: мобов засады и дорожных, что напали на своих, грабителей и того, кто с флагом или кармой сам бьёт своих. Записался в грабители, но никого не тронул, — не враг.
	 */
	private static List<Creature> foes(Run run)
	{
		final List<Creature> foes = new ArrayList<>(run.mobs.stream().filter(mob -> !mob.isAlikeDead() && (mob.calculateDistance2D(run.driver) <= (SIGHT * 2))).toList());
		for (Monster mob : World.getVisibleObjectsInRange(run.driver, Monster.class, SIGHT))
		{
			if (!mob.isAlikeDead() && mob.isInCombat() && (PhantomHunterOutfit.victimOf(mob) instanceof Player victim) && (side(run, victim) == Side.GUARD) && !foes.contains(mob))
			{
				foes.add(mob);
			}
		}
		for (Player player : World.getVisibleObjectsInRange(run.driver, Player.class, SIGHT))
		{
			final Side side = side(run, player);
			if ((side == Side.GUARD) || player.isDead() || player.isInvisible())
			{
				continue;
			}
			final Crew one = run.crew.get(player.getObjectId());
			final boolean strikes = (player.getTarget() instanceof Player victim) && (side(run, victim) == Side.GUARD) && ((player.getPvpFlag() > 0) || (PhantomCompat.karma(player) > 0)) && player.isInCombat();
			if (strikes || ((one != null) && !one.live && !one.fallen && (player.calculateDistance2D(run.driver) <= STRIKE)))
			{
				foes.add(player);
			}
		}
		return foes;
	}

	/** Набрать грабителей: боевой нрав клана, а без нравов — безрассудные. Не из клана и альянса охраны и не её друзья. */
	private boolean hire(Run run)
	{
		final long now = System.currentTimeMillis();
		final int level = level(run);
		final int[] at = run.ambushes.stream().filter(one -> one.robbers).findFirst().map(one -> run.road.place(one.at)).orElse(run.road.points()[0]);
		final List<Player> fit = new ArrayList<>();
		for (Player player : _people)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if ((template == null) || (Math.abs(player.getLevel() - level) > 5) || (template.getRole() == PhantomTemplate.Role.HEALER) || (template.getRole() == PhantomTemplate.Role.BUFFER) || !bold(player, template) || !PhantomHunterManager.getInstance().sortieFree(player, now) || promised(player, now, now + (RAID_TIME * 3)) || ours(run, player) || !affords(player, at))
			{
				continue;
			}
			fit.add(player);
		}
		Collections.shuffle(fit);
		fit.sort(Comparator.comparingInt(player -> player.getClanId() == 0 ? 1 : 0));
		// Шайка из одного клана, если такой нашёлся.
		final int clan = fit.isEmpty() ? 0 : fit.get(0).getClanId();
		fit.sort(Comparator.comparingInt(player -> player.getClanId() == clan ? 0 : 1));
		for (Player player : fit.subList(0, Math.min(PhantomHuntersConfig.CARAVAN_ROBBERS, fit.size())))
		{
			run.crew.put(player.getObjectId(), new Crew(player, Side.ROBBER, false));
		}
		LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + ": robbers wait ahead: " + run.side(Side.ROBBER).stream().map(one -> one.player.getName()).toList() + ".");
		for (Crew one : run.side(Side.ROBBER))
		{
			if (one.live && one.player.isOnline())
			{
				one.player.sendMessage(tr("Засада впереди каравана. Подходи: возницу берут сейчас."));
			}
		}
		return !fit.isEmpty();
	}

	/** За это время у неё встреча с живым или вечер консты. */
	private static boolean promised(Player player, long from, long to)
	{
		if (PhantomMeetings.during(player.getName(), from, to))
		{
			return true;
		}
		for (long at = from; at <= to; at += 20 * 60000L)
		{
			if (PhantomConsta.due(player.getName(), at))
			{
				return true;
			}
		}
		return PhantomConsta.due(player.getName(), to);
	}

	private static boolean bold(Player player, PhantomTemplate template)
	{
		final var temper = PhantomClanTemper.of(player.getClan());
		return temper == null ? template.isReckless() : temper == PhantomClanTrialModel.Style.WAR;
	}

	private static boolean ours(Run run, Player player)
	{
		if (kin(player, run.driver))
		{
			return true;
		}
		return run.side(Side.GUARD).stream().anyMatch(one -> kin(player, one.player));
	}

	private static boolean kin(Player player, Player other)
	{
		return (player == other) || ((player.getClanId() != 0) && (player.getClanId() == other.getClanId())) || ((player.getAllyId() != 0) && (player.getAllyId() == other.getAllyId())) || PhantomRelations.getInstance().isFriend(player, other);
	}

	private void release(Run run, Crew one)
	{
		run.crew.remove(one.player.getObjectId());
		if (!one.live && !one.fallen)
		{
			_released.add(one.player.getObjectId());
		}
	}

	private static void say(Player player, String[] lines)
	{
		if (PhantomBanter.audience(player))
		{
			PhantomChat.getInstance().hunterSay(player, PhantomSpeech.line(lines[Rnd.get(lines.length)]), "caravan");
		}
	}

	/** Путь кончился: люди свободны, исход — рабочему потоку. */
	private void close(Run run, long now)
	{
		final long trip = Math.max(1, (now - run.since) / 1000);
		final End end = run.end;
		final List<Man> people = new ArrayList<>();
		if (end == End.ARRIVED)
		{
			people.add(new Man(run.driver.getObjectId(), run.driver.getName(), false, trip, 0));
			for (Crew one : run.side(Side.GUARD))
			{
				if (!one.fallen && near(run, one.player, PhantomCaravanModel.NEAR) && PhantomCaravanModel.earned(one.seconds, trip))
				{
					people.add(man(one, one.seconds));
				}
			}
			say(run.driver, ARRIVED_LINES);
		}
		else if (end == End.ROBBED)
		{
			for (Crew one : run.side(Side.ROBBER))
			{
				if (!one.fallen && one.player.isOnline() && !one.player.isDead() && (one.player.calculateDistance2D(run.driver) <= SIGHT))
				{
					// Записался перед самым концом — и доля за это время.
					people.add(man(one, Math.max(1, Math.min(trip, (now - one.joined) / 1000))));
				}
			}
		}
		for (Creature mob : run.mobs)
		{
			X10World.dismiss(mob);
		}
		for (Crew one : run.crew.values())
		{
			if (one.live && one.player.isOnline())
			{
				one.player.sendMessage(tr(switch (end)
				{
					case ARRIVED -> one.side == Side.ROBBER ? "Караван дошёл, добычи нет." : people.stream().anyMatch(man -> man.who() == one.player.getObjectId()) ? "Караван дошёл! Груз распродают, доля придёт с каждой партии." : "Караван дошёл, но ты был не рядом: доли нет.";
					case ROBBED -> one.side == Side.GUARD ? "Караван ограблен, платить не из чего." : people.stream().anyMatch(man -> man.who() == one.player.getObjectId()) ? "Караван взят! Твоя часть груза скоро будет в сумке." : "Караван взят, но тебя рядом не было.";
					case LOST -> "Возница погиб, груз пропал.";
					case BACK -> "Караван не состоялся, груз вернули хозяевам.";
				}));
			}
			release(run, one);
		}
		_released.add(run.driver.getObjectId());
		_ending = new Ending(run.trip, end, people);
		news(run, end);
		_run = null;
		_greeted.clear();
		_nextWork = 0;
		LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + " ends: " + end + ", in the share " + people.stream().map(Man::name).toList() + ".");
	}

	private static Man man(Crew one, long seconds)
	{
		return new Man(one.player.getObjectId(), one.player.getName(), one.live, seconds, one.live ? PhantomCaravanModel.cap(X10World.mobAdena(one.player.getLevel()), seconds, PhantomHuntersConfig.CARAVAN_MOBS_PER_MINUTE) : 0);
	}

	private static void news(Run run, End end)
	{
		if (end == End.BACK)
		{
			return;
		}
		final boolean en = en();
		PhantomNews.post("caravan", PhantomSpeech.format(end == End.ARRIVED ? "Караван %s дошёл из %s в %s" : end == End.ROBBED ? "Караван %s из %s в %s ограблен" : "Караван %s из %s в %s погиб в дороге", run.driver.getName(), PhantomCaravanModel.town(run.road.from(), true, en), PhantomCaravanModel.town(run.road.to(), false, en)), run.driver.getName(), run.driver);
	}

	private static boolean en()
	{
		return "en".equals(L2HubWorldConfig.LANGUAGE);
	}

	// ---------- Живой ----------

	/** Кому уже показали окно у возницы. */
	private final Set<Integer> _greeted = ConcurrentHashMap.newKeySet();

	/** @return ответ живому; {@code null} — такого действия нет */
	String ask(Player player, String action)
	{
		final Run run = _run;
		if (!enabled() || (run == null) || (run.end != null))
		{
			return tr("Каравана сейчас нет.");
		}
		final Crew mine = run.crew.get(player.getObjectId());
		switch (action)
		{
			case "guard", "rob" ->
			{
				final Side side = action.equals("guard") ? Side.GUARD : Side.ROBBER;
				if (run.traitors.contains(player.getObjectId()))
				{
					return tr("Ты бил своих: в этот караван тебя больше не возьмут.");
				}
				if (mine != null)
				{
					return tr("Ты уже записан. Передумал — откажись и запишись заново.");
				}
				if ((run.stage == Stage.ROAD) && (side == Side.GUARD))
				{
					return tr("Караван уже в пути, охрану больше не берут.");
				}
				if (player.isDead() || player.isInOlympiadMode() || player.isOnEvent() || (player.getInstanceId() != 0))
				{
					return tr("Сейчас не получится: закончи своё дело.");
				}
				if (player.getLevel() < (run.road.level() - 10))
				{
					return String.format(tr("Дорога опасная, нужен уровень от %s."), run.road.level() - 10);
				}
				if (run.side(side).stream().filter(one -> one.live).count() >= MAX_LIVE)
				{
					return tr("Людей уже хватает.");
				}
				run.crew.put(player.getObjectId(), new Crew(player, side, true));
				LOGGER.info(getClass().getSimpleName() + ": #" + run.trip + ": " + player.getName() + " signs up as " + side + ".");
				return tr(side == Side.GUARD ? "Ты в охране. К отправлению будь рядом с возницей." : "Ты среди грабителей. Возница и охрана будут отбиваться, а за убийство без флага — карма, как обычно.");
			}
			case "leave" ->
			{
				if (mine == null)
				{
					return tr("Ты не записан.");
				}
				run.crew.remove(player.getObjectId());
				return tr("Ты больше не участвуешь.");
			}
			default ->
			{
				return null;
			}
		}
	}

	/** Что показать в окне. {@code null} — каравана нет. */
	record View(String from, String to, boolean road, long left, int percent, String driver, int guards, List<String> cargo, Boolean guard, int x, int y, int z)
	{
	}

	View view(Player player, long now)
	{
		final Run run = _run;
		if (!enabled() || (run == null))
		{
			return null;
		}
		final boolean en = en();
		final Crew mine = run.crew.get(player.getObjectId());
		final boolean road = run.stage == Stage.ROAD;
		return new View(PhantomCaravanModel.town(run.road.from(), true, en), PhantomCaravanModel.town(run.road.to(), false, en), road, Math.max(0, run.departs - now), (int) Math.max(0, Math.min(99, (run.travelled * 100) / run.length)), run.driver.getName(), run.side(Side.GUARD).size(), run.cargo, mine == null ? null : mine.side == Side.GUARD, run.driver.getX(), run.driver.getY(), run.driver.getZ());
	}

	// ---------- Рабочий поток ----------

	private void kick(long now)
	{
		if (!_working.compareAndSet(false, true))
		{
			return;
		}
		_nextWork = now + ((_run != null) || (_ending != null) || _wanted || _active ? WORK_GAP : IDLE_GAP);
		ThreadPool.execute(() ->
		{
			try
			{
				// Касса одна на всех: заказы, услуги и награды в это время ждут.
				synchronized (PhantomEscrow.DESK)
				{
					work(System.currentTimeMillis());
				}
			}
			finally
			{
				_working.set(false);
			}
		});
	}

	/** Один проход. База не ответила — сделанное записано, остальное доделает следующий. */
	void work(long now)
	{
		try
		{
			if (!_ready)
			{
				if (!enabled() && !PhantomCaravanStore.exists())
				{
					_absent = true;
					return;
				}
				PhantomCaravanStore.create();
				_ready = true;
			}
			PhantomCaravanStore.mend(now);
			if (!_booted)
			{
				_next = Math.max(_next, PhantomCaravanStore.last() + gap());
				_booted = true;
			}
			finish(now);
			orphans(now);
			if (_wanted)
			{
				try
				{
					prepare(now);
				}
				finally
				{
					_wanted = false;
				}
			}
			final Run run = _run;
			if ((run != null) && (run.stage == Stage.ROAD))
			{
				PhantomCaravanStore.depart(run.trip);
			}
			market(now);
			PhantomEscrow.tell(PhantomEscrow.payOut(now));
			if (PhantomCraftChainStore.waiting().stream().anyMatch(due -> due.job() < 0))
			{
				PhantomCraftChain.getInstance().wake();
			}
			if (now >= _nextTidy)
			{
				_nextTidy = now + DAY;
				PhantomCaravanStore.tidy(now);
			}
			if (!enabled() && (_run == null) && (_ending == null) && PhantomCaravanStore.trips().isEmpty())
			{
				_absent = true;
			}
			if (_test && !_wanted && (_run == null) && (_ending == null) && PhantomCaravanStore.trips().isEmpty())
			{
				tested();
			}
		}
		catch (SQLException | RuntimeException e)
		{
			if (now >= _warned)
			{
				_warned = now + 300000;
				PhantomEscrow.warn("caravan", e);
			}
		}
	}

	/** Рейс без каравана — сервер остановился в пути или база сбилась посреди закупки: груз — вкладчикам. */
	private void orphans(long now) throws SQLException
	{
		// Порядок важен: close() сперва кладёт исход, потом убирает караван.
		final Run run = _run;
		final Ending ending = _ending;
		for (Trip trip : PhantomCaravanStore.trips())
		{
			if (!trip.state().equals("MARKET") && ((run == null) || (run.trip != trip.id())) && ((ending == null) || (ending.trip() != trip.id())))
			{
				PhantomCaravanStore.back(trip.id(), now);
				LOGGER.info(getClass().getSimpleName() + ": #" + trip.id() + " has no caravan, the cargo goes back.");
			}
		}
	}

	private static long gap()
	{
		final boolean live = World.getPlayers().stream().anyMatch(PhantomNear::isHuman);
		return (live ? PhantomHuntersConfig.CARAVAN_MINUTES : PhantomHuntersConfig.CARAVAN_IDLE_MINUTES) * 60000L;
	}

	private void finish(long now) throws SQLException
	{
		final Ending ending = _ending;
		if (ending == null)
		{
			return;
		}
		// Вышел и погиб между проходами: в базе он ещё грузится.
		if (ending.end() != End.BACK)
		{
			PhantomCaravanStore.depart(ending.trip());
		}
		switch (ending.end())
		{
			case ARRIVED -> PhantomCaravanStore.arrive(ending.trip(), ending.people(), now + MARKET_TIME);
			case ROBBED -> PhantomCaravanStore.rob(ending.trip(), ending.people(), PhantomHuntersConfig.CARAVAN_LOOT_PERCENT, now);
			case LOST -> PhantomCaravanStore.lose(ending.trip(), now);
			case BACK -> PhantomCaravanStore.back(ending.trip(), now);
		}
		if (_test)
		{
			_tested = ending.end();
		}
		_ending = null;
		_next = Math.max(_next, now + (ending.end() == End.BACK ? RETRY : gap()));
	}

	// ---------- Сборы ----------

	/** Одна попытка: дорога, где есть что везти, возница, охрана и вкладчики. */
	private void prepare(long now) throws SQLException
	{
		_next = now + RETRY;
		if (!enabled() || (_run != null) || !PhantomEscrow.ready() || siege() || !PhantomCaravanStore.trips().isEmpty() || (!_test && (now < (PhantomCaravanStore.last() + gap()))))
		{
			return;
		}
		if (_roads == null)
		{
			_roads = roads(ROADS);
		}
		final Map<Integer, Long> wanted = wanted();
		if (_test)
		{
			wanted.put(SAMPLE, 100L);
		}
		if (_roads.isEmpty() || wanted.isEmpty())
		{
			LOGGER.info(getClass().getSimpleName() + ": nothing to carry: " + _roads.size() + " roads, " + wanted.size() + " goods in demand.");
			return;
		}
		final int sample = _test ? SAMPLE : 0;
		if (sample > 0)
		{
			wanted.keySet().retainAll(Set.of(sample));
			_roads.sort(Comparator.comparingDouble(Road::length));
		}
		final Map<String, List<Player>> towns = new HashMap<>();
		for (Player player : _people)
		{
			if (player.isOnline() && (player.getInstanceId() == 0) && PhantomManager.getInstance().isPhantom(player) && !PhantomManager.getInstance().isSecret(player))
			{
				towns.computeIfAbsent(MapRegionData.getInstance().getClosestTownName(player), town -> new ArrayList<>()).add(player);
			}
		}
		final List<Road> roads = new ArrayList<>(_roads);
		if (sample == 0)
		{
			Collections.shuffle(roads);
		}
		Road best = null;
		List<Offer> goods = List.of();
		for (Road road : roads)
		{
			final var occupied = blocked;
			if ((occupied != null) && occupied.test(road))
			{
				continue;
			}
			final List<Offer> offers = offers(sample > 0 ? _people : towns.getOrDefault(road.from(), List.of()), wanted, sample > 0 ? Set.of() : stocked(road.to()));
			if (worth(offers) > worth(goods))
			{
				best = road;
				goods = offers;
			}
		}
		if (best == null)
		{
			LOGGER.info(getClass().getSimpleName() + ": nobody near the towns sells what is scarce elsewhere.");
			return;
		}
		final Road road = best;
		final List<Player> free = new ArrayList<>(_people.stream().filter(player -> (player.getLevel() >= (sample > 0 ? 1 : road.level())) && PhantomHunterManager.getInstance().sortieFree(player, now) && !PhantomSiege.getInstance().inBattle(player) && !promised(player, now, now + (PhantomHuntersConfig.CARAVAN_GATHER_MINUTES * 60000L) + PhantomCaravanModel.limit(road.length())) && affords(player, road.points()[0])).toList());
		Collections.shuffle(free);
		final Player driver = free.stream().min(Comparator.comparingInt(player -> PhantomCraft.isCrafter(player) ? 0 : trade(player) ? 1 : 2)).orElse(null);
		final List<Player> guards = driver == null ? List.of() : guards(road, driver, free);
		if (guards.size() < (MIN_GUARDS + 1))
		{
			LOGGER.info(getClass().getSimpleName() + ": no driver or guards for " + road.name() + ".");
			return;
		}
		final List<Player> crew = new ArrayList<>(guards);
		crew.add(driver);
		final Set<Integer> buyers = new HashSet<>();
		final long trip = PhantomCaravanStore.start(road.name(), driver.getName(), now);
		final List<String> cargo = new ArrayList<>();
		long spent = 0;
		for (Offer offer : goods)
		{
			if ((cargo.size() >= MAX_LOTS) || (spent >= PhantomHuntersConfig.CARAVAN_CARGO_ADENA))
			{
				break;
			}
			final Player investor = investor(offer, road, driver, crew, buyers);
			if (investor == null)
			{
				continue;
			}
			final long amount = PhantomCaravanModel.count(offer.stack.getCount(), offer.wanted, offer.price, Math.min(purse(investor, road, crew) / 2, PhantomHuntersConfig.CARAVAN_CARGO_ADENA - spent));
			final long cost = amount * offer.price;
			if ((cost < (sample > 0 ? 1 : MIN_LOT)) || !PhantomCaravanStore.buy(trip, investor, offer.seller, offer.stack, amount, cost, cut(PhantomScarcity.name(offer.item)), now))
			{
				continue;
			}
			buyers.add(investor.getObjectId());
			spent += cost;
			cargo.add(PhantomScarcity.name(offer.item) + " x" + amount);
			LOGGER.info(getClass().getSimpleName() + ": #" + trip + ": " + investor.getName() + " buys " + PhantomScarcity.name(offer.item) + " x" + amount + " from " + offer.seller.getName() + " for " + cost + " adena.");
		}
		if (cargo.isEmpty())
		{
			PhantomCaravanStore.back(trip, now);
			LOGGER.info(getClass().getSimpleName() + ": #" + trip + " has no cargo.");
			return;
		}
		final Run run = new Run(trip, road, driver, List.copyOf(cargo), now, now + (_test ? 60000L : PhantomHuntersConfig.CARAVAN_GATHER_MINUTES * 60000L));
		for (Player guard : guards)
		{
			run.crew.put(guard.getObjectId(), new Crew(guard, Side.GUARD, false));
		}
		_greeted.clear();
		_run = run;
		LOGGER.info(getClass().getSimpleName() + ": #" + trip + " gathers at " + road.from() + " for " + road.to() + ": driver " + driver.getName() + ", guards " + guards.stream().map(Player::getName).toList() + ", cargo " + cargo + " for " + spent + " adena.");
	}

	/** Чужое сырьё, которое есть у пешки и которого не хватает там, куда идём. */
	private record Offer(Player seller, Item stack, int item, long wanted, long price)
	{
	}

	private static long worth(List<Offer> offers)
	{
		return offers.stream().mapToLong(offer -> Math.min(offer.wanted, offer.stack.getCount()) * offer.price).sum();
	}

	/** Чего миру не хватает: заказы, заявки живых и дефицит. */
	private static Map<Integer, Long> wanted()
	{
		final Map<Integer, Long> wanted = new HashMap<>(PhantomCraftChain.missing());
		PhantomRequests.missing().forEach((item, count) -> wanted.merge(item, count, Long::sum));
		PhantomScarcity.scarce().forEach(good -> wanted.merge(good.item, good.demand, Math::max));
		wanted.keySet().removeIf(item ->
		{
			final ItemTemplate template = ItemData.getInstance().getTemplate(item);
			return (template == null) || !template.isStackable() || !template.isTradeable() || (template.getReferencePrice() <= 0);
		});
		return wanted;
	}

	/** Что уже лежит в лавках города: туда этого не везут. */
	private static Set<Integer> stocked(String town)
	{
		final Set<Integer> stocked = new HashSet<>();
		for (Player player : World.getPlayers())
		{
			if ((player.getPrivateStoreType() == PrivateStoreType.SELL) && town.equals(MapRegionData.getInstance().getClosestTownName(player)))
			{
				for (TradeItem line : player.getSellList().getItems())
				{
					stocked.add(line.getItem().getId());
				}
			}
		}
		return stocked;
	}

	private static List<Offer> offers(List<Player> sellers, Map<Integer, Long> wanted, Set<Integer> stocked)
	{
		final List<Offer> offers = new ArrayList<>();
		for (Map.Entry<Integer, Long> need : wanted.entrySet())
		{
			final int item = need.getKey();
			final long reference = ItemData.getInstance().getTemplate(item).getReferencePrice();
			final long price = PhantomCaravanModel.buyPrice(reference);
			// Без выгоды не везут: продать должны дороже, чем взяли.
			if (stocked.contains(item) || (sale(item, reference) <= price))
			{
				continue;
			}
			for (Player seller : sellers)
			{
				final Item stack = PhantomEscrow.present(seller) && !seller.isInStoreMode() && !seller.isInCombat() ? PhantomCraftChain.stack(seller, item) : null;
				if (stack != null)
				{
					offers.add(new Offer(seller, stack, item, need.getValue(), price));
				}
			}
		}
		offers.sort(Comparator.comparingLong(offer -> -(Math.min(offer.wanted, offer.stack.getCount()) * offer.price)));
		// По одной партии на вещь и на продавца: иначе весь караван — уголь от одного.
		final Set<Integer> items = new HashSet<>();
		final Set<Integer> people = new HashSet<>();
		final List<Offer> chosen = new ArrayList<>();
		for (Offer offer : offers)
		{
			// Отклонённая строка не занимает место ни за товаром, ни за продавцом.
			if (!items.contains(offer.item) && !people.contains(offer.seller.getObjectId()))
			{
				items.add(offer.item);
				people.add(offer.seller.getObjectId());
				chosen.add(offer);
			}
		}
		return chosen;
	}

	/** Почём штука уйдёт в городе прибытия. */
	private static long sale(int item, long reference)
	{
		return PhantomCaravanModel.sellPrice(PhantomScarcity.price(item, reference), PhantomCraftChain.offer(item, System.currentTimeMillis()));
	}

	/** Вкладчик — богатая пешка, лучше сам возница; больше {@value #MAX_INVESTORS} не собираем, у своих же не покупаем. */
	private Player investor(Offer offer, Road road, Player driver, List<Player> crew, Set<Integer> buyers)
	{
		final List<Player> rich = new ArrayList<>();
		for (Player player : _people)
		{
			if ((player != offer.seller) && PhantomManager.getInstance().isPhantom(player) && PhantomEscrow.present(player) && !player.isInStoreMode() && !player.isInCombat() && ((purse(player, road, crew) / 2) >= Math.max(MIN_LOT, offer.price)) && ((buyers.size() < MAX_INVESTORS) || buyers.contains(player.getObjectId())))
			{
				rich.add(player);
			}
		}
		rich.sort(Comparator.comparingInt((Player player) -> player == driver ? 0 : trade(player) ? 1 : 2).thenComparingLong(player -> -purse(player, road, crew)));
		return rich.isEmpty() ? null : rich.get(0);
	}

	/** Свободные деньги вкладчика. Кто сам едет с караваном, держит ещё билет до сбора и дорогу домой уже оттуда, куда придут: груз на эти деньги сорвал бы рейс. */
	private static long purse(Player player, Road road, List<Player> crew)
	{
		final long spare = PhantomHunterOutfit.spareAdena(player);
		if (!PhantomFares.enabled() || !crew.contains(player) || PhantomHunterManager.teleportFree(player))
		{
			return spare;
		}
		final int[] from = road.points()[0];
		final int[] to = road.points()[road.points().length - 1];
		return (spare + PhantomFares.reserve(player)) - PhantomFares.ticket(player, new Location(from[0], from[1], from[2])) - PhantomFares.back(player, to[0], to[1]);
	}

	private static boolean trade(Player player)
	{
		return PhantomClanTemper.of(player.getClan()) == PhantomClanTrialModel.Style.TRADE;
	}

	private static List<Player> guards(Road road, Player driver, List<Player> free)
	{
		final List<Player> guards = new ArrayList<>();
		for (Player player : free)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if ((player != driver) && (template != null) && (template.getRole() != PhantomTemplate.Role.HEALER) && (template.getRole() != PhantomTemplate.Role.BUFFER) && ((player.getLevel() <= (road.level() + LEVELS)) || getInstance()._test) && !PhantomRelations.getInstance().isEnemy(player, driver))
			{
				guards.add(player);
			}
		}
		guards.sort(Comparator.comparingInt(player -> Math.abs(player.getLevel() - driver.getLevel())));
		return guards.subList(0, Math.min(PhantomHuntersConfig.CARAVAN_GUARDS, guards.size()));
	}

	private static String cut(String name)
	{
		return name.length() > 45 ? name.substring(0, 45) : name;
	}

	// ---------- Торг ----------

	/** По партии за проход: покупатели — пешки у города прибытия, на свои деньги. */
	private void market(long now) throws SQLException
	{
		boolean active = false;
		for (Trip trip : PhantomCaravanStore.trips())
		{
			if (!trip.state().equals("MARKET"))
			{
				continue;
			}
			final List<Lot> lots = PhantomCaravanStore.lots("PAID").stream().filter(lot -> lot.trip() == trip.id()).toList();
			if (lots.isEmpty() || (now >= trip.until()) || !enabled())
			{
				PhantomCaravanStore.back(trip.id(), now);
				LOGGER.info(getClass().getSimpleName() + ": #" + trip.id() + " has sold out, " + lots.size() + " lots go back to their owners.");
				continue;
			}
			active = true;
			for (Lot lot : lots)
			{
				final String name = PhantomScarcity.name(lot.item());
				final long price = lot.amount() * sale(lot.item(), ItemData.getInstance().getTemplate(lot.item()).getReferencePrice());
				final Player buyer = buyer(trip, lot, price);
				if ((buyer != null) && PhantomCaravanStore.sell(lot, buyer, price, PhantomHuntersConfig.CARAVAN_GUARD_SHARE, cut(name), now))
				{
					PhantomScarcity.traded(lot.item(), lot.amount());
					LOGGER.info(getClass().getSimpleName() + ": #" + trip.id() + ": " + buyer.getName() + " takes " + name + " x" + lot.amount() + " for " + price + " adena, it cost " + lot.cost() + ".");
					break;
				}
			}
		}
		_active = active;
	}

	private Player buyer(Trip trip, Lot lot, long price)
	{
		final String town = trip.road().substring(trip.road().indexOf('>') + 1);
		final List<Player> buyers = new ArrayList<>();
		for (Player player : _people)
		{
			if ((player.getObjectId() != lot.owner()) && (player.getObjectId() != lot.seller()) && PhantomManager.getInstance().isPhantom(player) && PhantomEscrow.present(player) && !player.isInStoreMode() && !player.isInCombat() && (PhantomHunterOutfit.spareAdena(player) >= (price * 2)) && town.equals(MapRegionData.getInstance().getClosestTownName(player)))
			{
				buyers.add(player);
			}
		}
		Collections.shuffle(buyers);
		return buyers.stream().min(Comparator.comparingInt(player -> trade(player) || PhantomCraft.isCrafter(player) ? 0 : 1)).orElse(null);
	}

	// ---------- Самопроверка ----------

	/** {@code HuntersSelfTest = CARAVAN}: книга и касса на четырёх пешках, потом настоящий караван по самой короткой дороге. Уголь создаёт сама. */
	void selfTest(List<Player> online)
	{
		if (!PhantomEscrow.supported())
		{
			LOGGER.info("SelfTest CARAVAN: this chronicle has no escrow, no caravans.");
			return;
		}
		final long now = System.currentTimeMillis();
		final List<Player> free = online.stream().filter(player -> PhantomEscrow.present(player) && !player.isInStoreMode() && !player.isInCombat() && PhantomHunterManager.getInstance().sortieFree(player, now) && (player.getAdena() > 100000)).limit(4).toList();
		if (free.size() < 4)
		{
			LOGGER.info("SelfTest CARAVAN: WRONG, needs 4 free hunters with adena, there are " + free.size() + ".");
			return;
		}
		ThreadPool.execute(() ->
		{
			try
			{
				synchronized (PhantomEscrow.DESK)
				{
					deskTest(free.get(0), free.get(1), free.get(2), free.get(3), System.currentTimeMillis());
				}
			}
			catch (SQLException | RuntimeException e)
			{
				LOGGER.log(Level.WARNING, "SelfTest CARAVAN: WRONG, the desk failed.", e);
				return;
			}
			_wasOn = PhantomHuntersConfig.CARAVAN_ENABLED;
			PhantomHuntersConfig.CARAVAN_ENABLED = true;
			_absent = false;
			_tested = null;
			_test = true;
			free.get(1).addItem(ItemProcessType.REWARD, SAMPLE, 100, null, false);
			_wanted = true;
			_nextWork = 0;
			LOGGER.info("SelfTest CARAVAN: the real caravan is being gathered.");
		});
	}

	private void tested()
	{
		_test = false;
		PhantomHuntersConfig.CARAVAN_ENABLED = _wasOn;
		LOGGER.info("SelfTest CARAVAN: " + (_tested == null ? "WRONG, no caravan was gathered" : (_tested == End.BACK ? "WRONG" : "ok") + ", the caravan ended as " + _tested) + ". SelfTest CARAVAN: done.");
	}

	private static void deskTest(Player owner, Player seller, Player buyer, Player guard, long now) throws SQLException
	{
		PhantomCaravanStore.create();
		final List<Player> people = List.of(owner, seller, buyer, guard);
		PhantomEscrow.payOut(now);
		final long adena = people.stream().mapToLong(Player::getAdena).sum();
		for (End end : List.of(End.ARRIVED, End.ROBBED, End.BACK))
		{
			seller.addItem(ItemProcessType.REWARD, SAMPLE, 10, null, false);
			final long trip = PhantomCaravanStore.start("SelfTest", owner.getName(), now);
			final boolean bought = PhantomCaravanStore.buy(trip, owner, seller, seller.getInventory().getItemByItemId(SAMPLE), 10, 1000, "SelfTest", now);
			PhantomEscrow.payOut(now);
			boolean sold = true;
			if (end != End.BACK)
			{
				PhantomCaravanStore.depart(trip);
			}
			if (end == End.ARRIVED)
			{
				PhantomCaravanStore.arrive(trip, List.of(new Man(guard.getObjectId(), guard.getName(), false, 60, 0)), now + MARKET_TIME);
				final Lot lot = PhantomCaravanStore.lots("PAID").stream().filter(one -> one.trip() == trip).findFirst().orElse(null);
				sold = (lot != null) && PhantomCaravanStore.sell(lot, buyer, 2000, 40, "SelfTest", now);
				PhantomEscrow.payOut(now);
			}
			else if (end == End.ROBBED)
			{
				PhantomCaravanStore.rob(trip, List.of(new Man(guard.getObjectId(), guard.getName(), false, 60, 0)), 50, now);
			}
			PhantomCaravanStore.back(trip, now);
			final boolean closed = PhantomCaravanStore.trips().stream().noneMatch(one -> one.id() == trip);
			final long after = people.stream().mapToLong(Player::getAdena).sum();
			LOGGER.info("SelfTest CARAVAN: " + (bought && sold && closed && (after == adena) ? "ok" : "WRONG") + ", " + end + ": bought " + bought + ", sold " + sold + ", closed " + closed + ", adena " + adena + " -> " + after + ".");
		}
		PhantomCraftChain.getInstance().wake();
	}

	// ---------- Дороги ----------

	static List<Road> roads(File file)
	{
		final List<Road> roads = new ArrayList<>();
		if (!file.isFile())
		{
			return roads;
		}
		try
		{
			final NodeList nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("road");
			for (int i = 0; i < nodes.getLength(); i++)
			{
				final Element road = (Element) nodes.item(i);
				final NodeList at = road.getElementsByTagName("point");
				final int[][] points = new int[at.getLength()][];
				for (int n = 0; n < points.length; n++)
				{
					final Element point = (Element) at.item(n);
					points[n] = new int[]
					{
						Integer.parseInt(point.getAttribute("x")),
						Integer.parseInt(point.getAttribute("y")),
						Integer.parseInt(point.getAttribute("z"))
					};
				}
				if (points.length > 1)
				{
					roads.add(new Road(road.getAttribute("from"), road.getAttribute("to"), Integer.parseInt(road.getAttribute("level")), points));
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "PhantomCaravan: " + file + " is damaged, no caravans.", e);
			roads.clear();
		}
		return roads;
	}

	static PhantomCaravan getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomCaravan INSTANCE = new PhantomCaravan();
	}
}
