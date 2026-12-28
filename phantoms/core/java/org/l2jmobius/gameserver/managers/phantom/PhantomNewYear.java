// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomNewYearModel.Stage;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerDlgAnswer;
import org.l2jmobius.gameserver.mechanics.events.listeners.FunctionEventListener;
import org.l2jmobius.gameserver.mechanics.events.returns.TerminateReturn;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.serverpackets.ConfirmDlg;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: Новый год (docs/PHANTOMS.md, «Новый год»; ключи {@code HunterNewYear}, {@code HunterNewYearCrowd}). По настоящему календарю и часам компьютера.
 * Весь день 31 декабря охотники по двое-трое забегают к живому: поздравляют с наступающим, танцуют, пускают салют и зовут на вечер. В 23:45 живого спрашивают окошком, прыгнет ли он
 * на поле у замка Аден: согласился — толпа там, отказался или промолчал — толпа приходит к нему сама. Последние {@value PhantomNewYearModel#COUNT} секунд года считают вслух, ровно в полночь — залп.
 * Живых в мире нет — охотники никуда не идут, только запись в летописи. Пати, рейд, ивент и бой важнее праздника.
 */
final class PhantomNewYear
{
	private static final Logger LOGGER = Logger.getLogger(PhantomNewYear.class.getName());

	/** Живых, к которым идут. */
	private static final int LIVE_MAX = 4;
	/** Забегают днём: в мирной зоне от двух, в поле от одного. */
	private static final int VISITORS = 4;
	private static final int VISITORS_FIELD = 2;
	private static final long VISIT_FIRST = 120000;
	private static final long VISIT_EVERY = 600000;
	/** Не добежал за столько — домой. */
	private static final long VISIT_LOST = 180000;
	/** Все толпы вместе: у каждого живого своя, а сервер один. */
	private static final int CROWD_TOTAL = 1200;
	/** Приходят пачками: следующая — когда прежняя добежала. Сотня появлений разом дёргает клиент (репетиция автора 2026-12-27). */
	private static final int BATCH = 50;
	private static final long BATCH_TIME = 18000;
	private static final int BATCH_SPREAD = 8000;
	/** В поле — только сверстники, а в толпу и те, кто сильнее: слабого там съедят мобы. */
	private static final int FIELD_LEVELS = 10;
	/** Поле перед замком Аден: мобов и лавок нет, до ближайшей стены 3600 (замер по геодате High Five 2026-12-27). */
	private static final Location FIELD = new Location(147480, 15336, -1376);
	private static final int ASK_TIME = 60000;
	/** Места в толпе: первый ряд, шаг между соседями и рядами, последний ряд. */
	private static final int SLOT_FROM = 130;
	private static final int SLOT_STEP = 75;
	private static final int SLOT_TO = 1700;
	/** Живой отошёл на столько и встал — толпа переходит за ним. */
	private static final int FOLLOW = 600;
	/** Двое живых не дальше — толпа у них одна. */
	private static final int TOGETHER = 1500;
	/** Кому из живых видно салют. */
	private static final int SEEN = 2500;
	/** Столько охотников поздравляют живого по имени: от сотни имён чат не прочесть. */
	private static final int NAMED = 12;
	/** Появляется не ближе этого и подбегает; дальше {@value #FAR} — переносится. */
	private static final int RUN_FROM = 1700;
	private static final int FAR = 3000;
	private static final int STAND = 110;
	private static final int NEAR = 350;
	private static final int IN_PLACE = 150;
	/** Не приближается столько — появляется там, откуда путь есть; не помогло столько раз — идёт домой. */
	private static final long LOST = 25000;
	private static final int TRIES = 3;
	private static final int JUMPS = 6;
	/** Живой пропал из мира: клиент упал или перезаходит — толпа столько ждёт его на месте. */
	private static final long LOST_LIVE = 180000;
	/** Сверстников меньше — в поле зовут и тех, кто ближе по уровню: игрок мог обогнать весь мир. */
	private static final int LEAST = 12;
	/** Рядом дерётся рейдовый босс: гостям там не место. */
	private static final int BOSS = 2000;
	/** Откуда живого перенесли на поле: переживает выход из игры и перезапуск. */
	private static final String HOME = "NEW_YEAR_HOME";
	/** Дальше от поля — ушёл сам, возвращать некуда. */
	private static final int AROUND = 15000;
	/** Бой с мобом доводит, но не дольше. */
	private static final long FIGHT_GRACE = 60000;
	private static final int SHOUTS = 12;
	private static final int GATHER_CALLS = 3;
	/** Firework есть на всех хрониках. */
	private static final int SALUTE = 2024;
	/** Каждый пускает, что нашлось в сумке: любой из этих, случайный на каждый выстрел. Берутся номера, под которыми в этой хронике и правда салют. */
	private static final int[] SALUTES = { 2023, 2024, 2025, 2604, 2605, 2611, 2612, 2613, 2614, 3266, 3405, 5758, 5946, 5947, 5948, 5949, 5965, 5966, 6138, 6234, 15259, 21006, 21152, 22117, 22131, 22132, 22133, 22134, 22135, 22136, 39042, 39169, 48965, 48966, 48967, 48968, 48969, 51112, 59820, 59821, 59822, 59823, 59860, 59871, 59875, 59888 };
	/** Салютов в небе за секунду и в первые две после полуночи: 300 разом клиент выдержал. */
	private static final int PER_SECOND = 60;
	private static final int OPENING = 300;
	private static final int VICTORY = 3;
	private static final int DANCE = 12;
	/** Танец чаще прочего: приветствие, победа, поклон, смех, аплодисменты, танец. */
	private static final int[] GESTURES = { 2, 3, 3, 7, 10, 10, 11, 11, 12, 12, 12, 12 };

	static final String[] DAY_LINES =
	{
		"%s, с наступающим!!!",
		"о, %s! с наступающим тебя, лови салют",
		"с наступающим, %s! пусть в новом году всё точится",
		"%s, с наступающим! специально к тебе бежал",
		"бежал мимо, дай, думаю, поздравлю. с наступающим, %s!"
	};
	static final String[] DAY_FRIEND_LINES =
	{
		"%s, дружище, с наступающим! как же без тебя",
		"с наступающим, %s! хороший у нас год вышел"
	};
	static final String[] INVITE_LINES =
	{
		"в 23:45 собираемся все вместе у замка Аден. тебя позовём, не пропадай",
		"вечером будь в игре: без пятнадцати двенадцать сходимся у замка Аден, в полночь залп",
		"в 23:45 у замка Аден вся толпа. считаем вслух десять секунд и пускаем салюты",
		"сегодня в 23:45 общий сбор у замка Аден. не сможешь — сами к тебе прибежим"
	};
	static final String[] BYE_LINES =
	{
		"ладно, побежал, ещё полсервера поздравлять",
		"всё, дальше бегу. до вечера!",
		"увидимся в 23:45!"
	};
	static final String[] MEET_LINES =
	{
		"в 23:45 у замка Аден. тебе придёт приглашение, соглашайся",
		"без пятнадцати двенадцать, поле у замка Аден. не сможешь — сами к тебе придём"
	};
	static final String[] MEET_NOW_LINES =
	{
		"уже собираемся! в полночь залп",
		"да вот прямо сейчас. последние десять секунд считаем вместе"
	};
	static final String[] MEET_SOON_LINES =
	{
		"31 декабря в 23:45, у замка Аден. будь в игре, позовём"
	};
	static final String[] GATHER_LINES =
	{
		"народ, бросайте кач, пятнадцать минут до нового года!",
		"хватит фармить! все встречать новый год",
		"пятнадцать минут до нового года, кто ещё не с нами?"
	};
	static final String[] MIDNIGHT_LINES =
	{
		"с новым годом, %s!!!",
		"%s, с новым годом! пусть точится с первого раза",
		"с новым годом!!! %s, удачи тебе и дропа побольше",
		"ура!!! с новым годом, %s!",
		"%s, с праздником! здоровья в реале и мп в игре"
	};
	static final String[] FRIEND_LINES =
	{
		"%s, с новым годом! рад, что мы в этом году вместе бегали",
		"с новым годом, %s! в новом тоже качаемся вместе, да?"
	};
	static final String[] SHOUT_LINES =
	{
		"С НОВЫМ ГОДОМ, народ!!!",
		"всех с новым годом!!! ура",
		"с новым годом! всем дропа и заточек",
		"УРАААА, новый год!!!",
		"с новым годом, сервер! спасибо, что вы есть"
	};
	static final String[] REPLY_LINES =
	{
		"и тебя с новым годом!",
		"спасибо! и тебе всего",
		"взаимно! удачи в новом",
		"ура, с новым!"
	};
	static final String CALL = "%s зовёт встречать Новый год у замка Аден. Перенестись туда? В 00:20 предложим вернуться";
	static final String STAYS = "Сейчас перенести не получится. Ничего, придём к тебе сами";
	static final String BACK = "Праздник кончился. Вернуться туда, откуда тебя позвали?";

	/** Толпа вокруг одного места: поле у замка или живой, который остался у себя. */
	private static final class Crowd
	{
		/** За кем ходит; 0 — стоит на поле у замка. */
		final int live;
		volatile Location anchor;
		volatile List<Location> slots;
		volatile boolean closed;
		/** Когда рядом с живым снова заговорят. */
		long talk;
		/** Какая пачка идёт и когда её позвали. */
		int batch;
		long batchAt;
		/** С какого мига её живого нет в мире. */
		long lost;

		Crowd(int live, Location anchor)
		{
			this.live = live;
			move(anchor);
		}

		void move(Location to)
		{
			slots = places(to);
			anchor = to;
		}
	}

	/** Что ответил живой и с какой толпой встречает. */
	private static final class Choice
	{
		final long asked;
		volatile Boolean field;
		volatile Crowd crowd;
		boolean greeted;
		/** Сколько тиков подряд он не на поле, хотя согласился. */
		int away;

		Choice(long asked)
		{
			this.asked = asked;
		}
	}

	private static final class Guest
	{
		/** К кому забежал; в толпе — 0. */
		final int live;
		final Crowd crowd;
		final int slot;
		/** Он и зовёт на вечер. */
		final boolean teller;
		final long called;
		/** Пачка в толпе и когда он сорвётся с места: полсотни в один миг клиенту тяжело. */
		int batch;
		long startAt;
		/** Толпа переезжает: до этого мига стоит на старом месте. */
		volatile long moveAt;
		/** Пошёл пройтись и вернётся. */
		volatile Location stroll;
		volatile long strollUntil;
		/** Откуда его взяли: перенёс праздник — туда же и вернёт, даром. */
		final Location from;
		volatile boolean ported;
		volatile boolean came;
		volatile long fight;
		boolean greeted;
		/** Лишний или не по уровню: домой. */
		volatile boolean leaving;
		/** Когда собирался уйти; 0 — до конца праздника. */
		volatile long until;
		/** Куда шёл и как близко подошёл, и когда это было в последний раз. */
		Location goal;
		double best = Double.MAX_VALUE;
		long bestAt;
		int tries;
		/** Переносов подряд без остановки у места. */
		int jumps;

		Guest(int live, Crowd crowd, int slot, boolean teller, long called, Location from)
		{
			this.live = live;
			this.crowd = crowd;
			this.slot = slot;
			this.teller = teller;
			this.called = called;
			this.from = from;
		}
	}

	private final Map<Integer, Guest> _guests = new ConcurrentHashMap<>();
	private final Map<Integer, Choice> _choices = new ConcurrentHashMap<>();
	private final List<Crowd> _crowds = new CopyOnWriteArrayList<>();
	/** Живой → когда к нему забегут снова и кто уже был. */
	private final Map<Integer, Long> _nextVisit = new ConcurrentHashMap<>();
	private final Map<Integer, Set<Integer>> _visited = new ConcurrentHashMap<>();
	private volatile Stage _stage = Stage.NONE;
	/** К кому идут и кому виден салют. */
	private volatile List<Player> _lives = List.of();
	private volatile List<Player> _watchers = List.of();
	/** Не смогли дойти: до конца стадии их не зовут снова. */
	private final Set<Integer> _failed = ConcurrentHashMap.newKeySet();
	/** Кого и когда спрашивали о возвращении. */
	private final Map<Integer, Long> _asked = new ConcurrentHashMap<>();
	private long _nextRemind;
	private boolean _counted;
	private final AtomicBoolean _beating = new AtomicBoolean();
	/** Что недавно говорили: одно и то же подряд не повторяют. */
	private final Deque<String> _said = new ArrayDeque<>();
	/** Небо: сколько салютов в эту секунду и когда был залп. */
	private long _second;
	private int _sky;
	private volatile long _volleyAt;
	private volatile int[] _salutesHere;
	private int _shouts;

	/** Самопроверка: с какого мига идёт ускоренный праздник и кто за живого; счёт для итога. */
	private static final long TEST_DAY = 100000;
	/** До полуночи — сколько надо, чтобы сошлась вся толпа, потом минута залпов и минута болтовни. */
	private volatile long _testMidnight = 250000;
	/** Замер толпы: сколько пешек стоит на каждой ступени и сколько она длится. */
	private static final int[] LOAD = { 100, 200, 400, 600, 800, 1000 };
	private static final long LOAD_STEP = 100000;
	private static final long LOAD_FROM = 70000;
	private static final long WAIT_LIVE = 600000;
	private volatile long _testFrom;
	private volatile int _testLive;
	private Location _testHome;
	/** Часы: стенд подставляет свои. */
	static LongSupplier clock = System::currentTimeMillis;
	private volatile boolean _load;
	private volatile boolean _show;
	private volatile long _waitUntil;
	private long _liveSeen;
	private int _loadStep;
	private final AtomicInteger _arrived = new AtomicInteger();
	private final AtomicInteger _visits = new AtomicInteger();
	private final AtomicInteger _greetings = new AtomicInteger();
	private final AtomicInteger _salutes = new AtomicInteger();
	private final AtomicInteger _counts = new AtomicInteger();
	private final AtomicInteger _volley = new AtomicInteger();
	private final AtomicInteger _returned = new AtomicInteger();

	private PhantomNewYear()
	{
	}

	private Stage stageNow(long now)
	{
		if (_testFrom > 0)
		{
			final long passed = now - _testFrom;
			if (_load)
			{
				final long end = LOAD_FROM + (LOAD.length * LOAD_STEP) + 10000;
				return passed < end ? Stage.GATHER : passed < (end + 60000) ? Stage.AFTER : Stage.NONE;
			}
			return passed < TEST_DAY ? Stage.DAY : passed < _testMidnight ? Stage.GATHER : passed < (_testMidnight + 75000) ? Stage.MIDNIGHT : passed < (_testMidnight + 150000) ? Stage.AFTER : Stage.NONE;
		}
		return PhantomHuntersConfig.HUNTER_NEW_YEAR ? PhantomNewYearModel.stage(local(now)) : Stage.NONE;
	}

	/** @return сколько миллисекунд до полуночи; {@code -1} — сегодня её не ждут */
	private long untilMidnight(long now)
	{
		return _testFrom > 0 ? _load ? -1 : (_testFrom + _testMidnight) - now : PhantomNewYearModel.untilMidnight(local(now));
	}

	private static ZonedDateTime local(long now)
	{
		return Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault());
	}

	/** Вечер и ночь праздника: другим большим событиям мира лучше подождать. */
	static boolean night(long now)
	{
		if (!PhantomHuntersConfig.HUNTER_NEW_YEAR)
		{
			return false;
		}
		final long left = PhantomNewYearModel.untilMidnight(local(now));
		final Stage stage = PhantomNewYearModel.stage(local(now));
		return ((left >= 0) && (left < 5400000)) || (stage == Stage.MIDNIGHT) || (stage == Stage.AFTER);
	}

	/** Из {@code PhantomHunterManager.control}, раз в 10 с: вне праздника — одно сравнение дат. Сбой праздника остальной мир не останавливает. */
	void control(List<Player> world, long now)
	{
		try
		{
			step(world, now);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "PhantomNewYear: step failed.", e);
		}
	}

	private void step(List<Player> world, long now)
	{
		if (_waitUntil > 0)
		{
			awaitLive(world, now);
		}
		final Stage stage = stageNow(now);
		if (stage != _stage)
		{
			change(stage, now);
		}
		if (stage == Stage.NONE)
		{
			// Первую неделю года: кого перенесли на поле, а вернуться он не успел.
			if ((_testFrom == 0) && (now >= _nextRemind) && PhantomNewYearModel.back(local(now)))
			{
				_nextRemind = now + 30000;
				remind(now);
			}
			return;
		}
		look();
		_guests.keySet().removeIf(id -> World.getPlayer(id) == null);
		if ((stage == Stage.DAY) || (stage == Stage.AFTER))
		{
			for (Player live : _lives)
			{
				visit(live, world, stage, now);
			}
		}
		if (stage == Stage.DAY)
		{
			return;
		}
		if (stage != Stage.AFTER)
		{
			for (Player live : _lives)
			{
				seat(live, world, now);
			}
			for (Crowd crowd : _crowds)
			{
				follow(crowd, now);
				if (!crowd.closed)
				{
					fill(crowd, world, now);
				}
			}
			if (_load)
			{
				loadStep(now);
			}
			else if (stage == Stage.GATHER)
			{
				countdown();
			}
		}
		if (stage != Stage.GATHER)
		{
			for (Crowd crowd : _crowds)
			{
				greet(crowd, here(crowd));
			}
		}
		if (!_crowds.isEmpty() && _beating.compareAndSet(false, true))
		{
			ThreadPool.schedule(this::beat, 1000);
		}
		// Зовут только в начале сбора: «пятнадцать минут» за минуту до полуночи — неправда и поверх счёта.
		if (!_load && !_lives.isEmpty() && ((stage == Stage.MIDNIGHT) || ((stage == Stage.GATHER) && (untilMidnight(now) > (_testFrom > 0 ? 100000 : 720000)))))
		{
			shout(world, stage == Stage.GATHER ? GATHER_LINES : SHOUT_LINES, stage == Stage.GATHER ? GATHER_CALLS : SHOUTS);
		}
	}

	private void change(Stage stage, long now)
	{
		final Stage was = _stage;
		LOGGER.info("PhantomNewYear: " + was + " -> " + stage + ", guests " + _guests.size() + ".");
		_stage = stage;
		_failed.clear();
		switch (stage)
		{
			case GATHER:
			{
				_shouts = 0;
				_counted = false;
				_volleyAt = 0;
				_choices.clear();
				_crowds.clear();
				_guests.values().forEach(guest -> guest.leaving = true);
				break;
			}
			case MIDNIGHT:
			{
				_shouts = 0;
				PhantomNews.post("tradition", PhantomText.tr("Мир встретил Новый год"), null, null);
				break;
			}
			case AFTER:
			{
				// Расходятся не разом: последние — к концу праздника.
				final int first = _testFrom > 0 ? 5000 : 480000;
				final int last = _testFrom > 0 ? 60000 : 1050000;
				_guests.values().forEach(guest -> guest.until = now + Rnd.get(first, last));
				break;
			}
			case NONE:
			{
				_nextVisit.clear();
				_visited.clear();
				_choices.clear();
				_crowds.clear();
				_asked.clear();
				_guests.keySet().removeIf(id -> World.getPlayer(id) == null);
				remind(now);
				if ((_testFrom > 0) && (was != Stage.NONE))
				{
					ThreadPool.schedule(this::testDone, 30000);
				}
				break;
			}
			default:
			{
				break;
			}
		}
	}

	/** Живые сейчас: к кому идут (не больше {@value #LIVE_MAX}) и кому виден салют. */
	private void look()
	{
		final List<Player> watchers = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if (player.isOnline() && (_testFrom > 0 ? player.getObjectId() == _testLive : PhantomNear.getInstance().isLive(player)))
			{
				watchers.add(player);
			}
		}
		_watchers = watchers;
		_lives = List.copyOf(watchers.subList(0, Math.min(LIVE_MAX, watchers.size())));
	}

	/** В общем мире: не в инстансе, не в тюрьме, не на корабле, не на арене, не в осаде, не наблюдатель и не там, откуда выталкивает всех, кого не впустили. */
	private static boolean common(Player player)
	{
		return player.isOnline() && (player.getInstanceId() == 0) && !player.isJailed() && !player.isInVehicle() && !player.isFlying() && !player.isInOlympiadMode() && !player.inObserverMode() && !inLair(player) && !player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.SIEGE) && !PhantomEvents.getInstance().isBusy(player);
	}

	/** К кому можно забежать: жив, не в лавке и не в дуэли. */
	private static boolean fits(Player player)
	{
		return common(player) && !player.isDead() && !player.isInStoreMode() && !player.isInDuel();
	}

	/** Логово эпика ({@code BossZone}: Interlude, High Five, Epilogue) и охота по времени ({@code TimedHuntingZone}: Classic, Essence). */
	private static boolean inLair(Player player)
	{
		for (Object zone : ZoneManager.getInstance().getZones(player))
		{
			final String type = zone.getClass().getSimpleName();
			if ("BossZone".equals(type) || "TimedHuntingZone".equals(type))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean busy(Player player)
	{
		return player.isDead() || player.isInParty() || player.isInStoreMode() || player.isTeleporting() || player.isInDuel() || PhantomEvents.getInstance().isBusy(player) || PhantomOlympiad.getInstance().isBusy(player) || (PhantomRaid.getInstance().raidOf(player) != null)
			|| (player.isInCombat() && ((player.getPvpFlag() > 0) || ((player.getTarget() instanceof Player foe) && (foe != player))));
	}

	/**
	 * Свободные охотники этих уровней: сначала друзья живых, потом те, кто ближе. Расстояния сняты заранее: охотники бегут, пока их сортируют.
	 * @param least сверстников меньше — следом идут остальные, ближние по уровню первыми
	 */
	private List<Player> free(List<Player> world, Location at, int from, int to, List<Player> lives, int least, long now)
	{
		record Candidate(Player player, int order, double distance)
		{
		}
		final List<Candidate> free = new ArrayList<>();
		int equals = 0;
		for (Player player : world)
		{
			if (!lives.contains(player) && !_guests.containsKey(player.getObjectId()) && !_failed.contains(player.getObjectId()) && !busy(player) && !player.isInCombat() && (player.getInstanceId() == 0) && !PhantomManager.getInstance().isSecret(player) && PhantomHunterManager.getInstance().festive(player, now))
			{
				final int level = player.getLevel();
				final boolean equal = (level >= from) && (level <= to);
				equals += equal ? 1 : 0;
				free.add(new Candidate(player, !equal ? 2 : friend(player, lives) ? 0 : 1, equal ? player.calculateDistance2D(at) : Math.min(Math.abs(level - from), Math.abs(level - to))));
			}
		}
		if (equals >= least)
		{
			free.removeIf(candidate -> candidate.order() == 2);
		}
		free.sort(Comparator.comparingInt(Candidate::order).thenComparingDouble(Candidate::distance));
		return free.stream().map(Candidate::player).toList();
	}

	private static boolean friend(Player player, List<Player> lives)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		return lives.stream().anyMatch(live -> relations.isFriend(player, live));
	}

	private static boolean peaceful(Player player)
	{
		return player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE);
	}

	/** Рядом с ним дерётся рейдовый босс. */
	private static boolean raiding(Player live)
	{
		final AtomicBoolean raid = new AtomicBoolean();
		World.forEachVisibleObjectInRange(live, Attackable.class, BOSS, mob ->
		{
			if (mob.isRaid() && !mob.isDead() && mob.isInCombat())
			{
				raid.set(true);
			}
		});
		return raid.get();
	}

	// ---------- День ----------

	/** Забежали двое-трое: поздравили с наступающим, станцевали, пустили салют, один позвал на вечер. После полуночи так поздравляют того, кто встретил год без толпы. */
	private void visit(Player live, List<Player> world, Stage stage, long now)
	{
		final int id = live.getObjectId();
		int coming = 0;
		for (Map.Entry<Integer, Guest> entry : _guests.entrySet())
		{
			final Guest guest = entry.getValue();
			if ((guest.live != id) || (guest.crowd != null) || guest.leaving)
			{
				continue;
			}
			coming++;
			final Player player = World.getPlayer(entry.getKey());
			if (guest.greeted)
			{
				continue;
			}
			if ((player != null) && guest.came && !busy(player) && (player.calculateDistance3D(live) <= NEAR))
			{
				congratulate(player, live, guest, stage, now);
			}
			else if ((now - guest.called) > VISIT_LOST)
			{
				guest.leaving = true;
				_failed.add(entry.getKey());
			}
		}
		final Choice choice = _choices.get(id);
		if ((coming > 0) || !fits(live) || raiding(live) || ((stage == Stage.AFTER) && (choice != null) && choice.greeted))
		{
			return;
		}
		final boolean soon = (_testFrom > 0) || (stage == Stage.AFTER);
		final Long next = _nextVisit.putIfAbsent(id, now + (soon ? 10000 : VISIT_FIRST + Rnd.get((int) VISIT_FIRST)));
		if ((next == null) || (now < next))
		{
			return;
		}
		_nextVisit.put(id, stage == Stage.AFTER ? Long.MAX_VALUE : now + (soon ? 15000 : VISIT_EVERY + Rnd.get((int) VISIT_EVERY)));
		final boolean peace = peaceful(live);
		final List<Player> free = free(world, at(live), peace ? 0 : live.getLevel() - FIELD_LEVELS, peace ? Integer.MAX_VALUE : live.getLevel() + FIELD_LEVELS, List.of(live), 1, now);
		final Set<Integer> visited = _visited.computeIfAbsent(id, key -> ConcurrentHashMap.newKeySet());
		final List<Player> fresh = new ArrayList<>(free);
		fresh.removeIf(player -> visited.contains(player.getObjectId()));
		if (fresh.isEmpty())
		{
			// Все, кто рядом и свободен, уже были: по второму кругу.
			visited.clear();
			fresh.addAll(free);
		}
		int need = Math.min(fresh.size(), peace ? Rnd.get(2, VISITORS) : Rnd.get(1, VISITORS_FIELD));
		boolean teller = true;
		for (Player player : fresh)
		{
			if (need-- <= 0)
			{
				break;
			}
			visited.add(player.getObjectId());
			_guests.put(player.getObjectId(), new Guest(id, null, 0, teller, now, at(player)));
			teller = false;
		}
	}

	private void congratulate(Player player, Player live, Guest guest, Stage stage, long now)
	{
		guest.greeted = true;
		guest.until = now + Rnd.get(35000, 60000);
		_visits.incrementAndGet();
		final boolean friend = PhantomRelations.getInstance().isFriend(player, live);
		final String[] lines = stage == Stage.DAY ? friend ? DAY_FRIEND_LINES : DAY_LINES : friend ? FRIEND_LINES : MIDNIGHT_LINES;
		final String line = PhantomSpeech.format(pick(lines), live.getName());
		final int delay = Rnd.get(300, 5000);
		ThreadPool.schedule(() -> act(player, line, Rnd.nextBoolean() ? DANCE : VICTORY), delay);
		ThreadPool.schedule(() -> salute(player, pick(salutes())), delay + 4000);
		if (Rnd.nextBoolean())
		{
			ThreadPool.schedule(() -> salute(player, pick(salutes())), delay + Rnd.get(9000, 14000));
		}
		if ((stage == Stage.DAY) && guest.teller)
		{
			ThreadPool.schedule(() -> act(player, PhantomSpeech.line(pick(INVITE_LINES)), 0), delay + 8000);
			ThreadPool.schedule(() -> act(player, PhantomSpeech.line(pick(BYE_LINES)), 0), delay + 24000);
		}
	}

	// ---------- Сбор ----------

	/** Живого спрашивают один раз; пока он в инстансе или на арене — ждут его на поле и спросят, когда выйдет. */
	private void seat(Player live, List<Player> world, long now)
	{
		Choice choice = _choices.get(live.getObjectId());
		if (choice == null)
		{
			if (!common(live) || live.isDead())
			{
				field();
				return;
			}
			choice = new Choice(now);
			if (live.calculateDistance2D(FIELD) < FAR)
			{
				// Уже на поле: пришёл сам или сервер перезапустили.
				choice.field = true;
			}
			else if (!call(live, choice, world))
			{
				return;
			}
			_choices.put(live.getObjectId(), choice);
			return;
		}
		if ((choice.crowd != null) && !choice.crowd.closed)
		{
			// Согласился, а потом ушёл с поля: полночь он встретит не один, толпа придёт к нему. После залпа праздник за ним уже не бегает.
			if ((_stage != Stage.GATHER) || (choice.crowd.live != 0) || !common(live) || live.isDead() || (live.calculateDistance2D(FIELD) < FAR))
			{
				choice.away = 0;
				return;
			}
			if (++choice.away < 3)
			{
				return;
			}
			choice.field = false;
			choice.crowd = null;
		}
		if ((choice.field == null) && ((now - choice.asked) < ASK_TIME))
		{
			return;
		}
		if (Boolean.TRUE.equals(choice.field))
		{
			choice.crowd = field();
		}
		else if (common(live) && ((untilMidnight(now) < 180000) || !raiding(live)))
		{
			for (Crowd crowd : _crowds)
			{
				if (live.calculateDistance3D(crowd.anchor) < TOGETHER)
				{
					choice.crowd = crowd;
					return;
				}
			}
			choice.crowd = new Crowd(live.getObjectId(), at(live));
			_crowds.add(choice.crowd);
		}
	}

	private Crowd field()
	{
		for (Crowd crowd : _crowds)
		{
			if (crowd.live == 0)
			{
				return crowd;
			}
		}
		final Crowd crowd = new Crowd(0, FIELD);
		_crowds.add(crowd);
		return crowd;
	}

	/** @return спросили; {@code false} — звать пока некому: мир ещё пуст */
	private boolean call(Player live, Choice choice, List<Player> world)
	{
		if ((_testFrom > 0) && PhantomManager.getInstance().isPhantom(live))
		{
			// Самопроверка без живого: окошка не увидит никто.
			_testHome = at(live);
			choice.field = true;
			live.teleToLocation(FIELD, false);
			return true;
		}
		Player caller = null;
		double near = Double.MAX_VALUE;
		for (Player player : world)
		{
			if (PhantomManager.getInstance().isSecret(player))
			{
				continue;
			}
			final double distance = PhantomRelations.getInstance().isFriend(player, live) ? -1 : player.calculateDistance2D(live);
			if (distance < near)
			{
				near = distance;
				caller = player;
			}
		}
		if (caller == null)
		{
			return false;
		}
		ask(live, PhantomSpeech.format(CALL, caller.getName()), yes ->
		{
			final boolean goes = yes && ((_stage == Stage.GATHER) || (_stage == Stage.MIDNIGHT)) && (choice.crowd == null) && portable(live);
			choice.field = goes;
			if (goes)
			{
				live.getVariables().set(HOME, live.getX() + " " + live.getY() + " " + live.getZ());
				PhantomCompat.leave7sDungeon(live);
				live.teleToLocation(FIELD, false);
			}
			else if (yes)
			{
				live.sendMessage(PhantomSpeech.line(STAYS));
			}
			LOGGER.info("PhantomNewYear: a player " + (goes ? "goes to the castle." : "stays, the crowd comes."));
		});
		return true;
	}

	/** Живого можно перенести: те же запреты, что у призыва друга. */
	private static boolean portable(Player live)
	{
		return fits(live) && !live.isTeleporting() && !PhantomCompat.holdsFlag(live);
	}

	/** Праздник кончился: кого перенесли на поле, тому предложат вернуться. Вышел из игры раньше — предложат, когда зайдёт. */
	private void remind(long now)
	{
		look();
		for (Player live : _watchers)
		{
			final String home = live.getVariables().getString(HOME, "");
			if (home.isEmpty())
			{
				continue;
			}
			if (live.calculateDistance2D(FIELD) > AROUND)
			{
				live.getVariables().remove(HOME);
				continue;
			}
			final Long asked = _asked.get(live.getObjectId());
			if (((asked != null) && ((now - asked) < 600000)) || !portable(live) || live.isInCombat())
			{
				continue;
			}
			_asked.put(live.getObjectId(), now);
			ask(live, PhantomSpeech.line(BACK), yes ->
			{
				if (yes && !portable(live))
				{
					return;
				}
				live.getVariables().remove(HOME);
				if (yes)
				{
					final String[] place = home.split(" ");
					live.teleToLocation(new Location(Integer.parseInt(place[0]), Integer.parseInt(place[1]), Integer.parseInt(place[2])), false);
				}
			});
		}
		_lives = List.of();
		_watchers = List.of();
	}

	/** Окошко «да / нет» самого клиента; промолчал — ответа нет. */
	private static void ask(Player live, String text, Consumer<Boolean> answer)
	{
		final int key = Rnd.get(1000000, 2000000);
		final AtomicBoolean done = new AtomicBoolean();
		final FunctionEventListener listener = new FunctionEventListener(live, EventType.ON_PLAYER_DLG_ANSWER, (OnPlayerDlgAnswer event) ->
		{
			if ((event.getRequesterId() != key) || !done.compareAndSet(false, true))
			{
				return null;
			}
			answer.accept(event.getAnswer() == 1);
			return new TerminateReturn(true, true, true);
		}, live);
		live.addListener(listener);
		ThreadPool.schedule(() ->
		{
			done.set(true);
			live.removeListener(listener);
		}, ASK_TIME + 2000);
		live.sendPacket(new ConfirmDlg(text).addTime(ASK_TIME).addRequesterId(key));
	}

	/** Живой ушёл в сторону и встал — толпа переходит; вышел из игры — расходится. */
	private void follow(Crowd crowd, long now)
	{
		if (crowd.live == 0)
		{
			return;
		}
		final Player live = World.getPlayer(crowd.live);
		if (live == null)
		{
			crowd.lost = crowd.lost == 0 ? now : crowd.lost;
			if ((now - crowd.lost) > LOST_LIVE)
			{
				crowd.closed = true;
				_crowds.remove(crowd);
			}
			return;
		}
		crowd.lost = 0;
		final double moved = live.calculateDistance3D(crowd.anchor);
		if (common(live) && ((moved > FAR) || ((moved > FOLLOW) && !live.isMoving())))
		{
			// Срываются пачками, как и при сборе: тысяча появлений за один тик — фриз и у клиента, и у сервера.
			final int step = moved > FAR ? 4000 : 1000;
			for (Guest guest : _guests.values())
			{
				if (guest.crowd == crowd)
				{
					guest.moveAt = now + ((guest.slot / BATCH) * step) + Rnd.get(step);
				}
			}
			crowd.move(at(live));
		}
	}

	private void fill(Crowd crowd, List<Player> world, long now)
	{
		final List<Location> slots = crowd.slots;
		final int limit = Math.min(_load ? LOAD[Math.min(_loadStep, LOAD.length - 1)] : share(crowd, world.size()), slots.size());
		final BitSet taken = new BitSet();
		int last = 0;
		int ready = 0;
		for (Map.Entry<Integer, Guest> entry : _guests.entrySet())
		{
			final Guest guest = entry.getValue();
			if ((guest.crowd == crowd) && !guest.leaving)
			{
				taken.set(guest.slot);
				if (guest.batch == crowd.batch)
				{
					last++;
					ready += stands(World.getPlayer(entry.getKey()), guest, slots) ? 1 : 0;
				}
			}
		}
		if ((taken.cardinality() > limit) && (_stage == Stage.GATHER))
		{
			// Появилась вторая толпа: лишние, с дальних мест, — ей.
			for (Guest guest : _guests.values())
			{
				guest.leaving |= (guest.crowd == crowd) && (guest.slot >= limit);
			}
			return;
		}
		final int need = Math.min(limit - taken.cardinality(), BATCH);
		if ((need <= 0) || ((ready < ((last * 3) / 5)) && ((now - crowd.batchAt) < BATCH_TIME)))
		{
			return;
		}
		final Player live = crowd.live == 0 ? null : World.getPlayer(crowd.live);
		if ((live == null) && (crowd.live != 0))
		{
			return;
		}
		final int from = (live == null) || peaceful(live) ? 0 : live.getLevel() - FIELD_LEVELS;
		final List<Player> free = free(world, crowd.anchor, from, Integer.MAX_VALUE, live == null ? _lives : List.of(live), LEAST - taken.cardinality(), now);
		if (free.isEmpty())
		{
			return;
		}
		crowd.batch++;
		crowd.batchAt = now;
		for (Player player : free.subList(0, Math.min(need, free.size())))
		{
			final int slot = taken.nextClearBit(0);
			if (slot >= slots.size())
			{
				break;
			}
			taken.set(slot);
			final Guest guest = new Guest(0, crowd, slot, false, now, at(player));
			guest.batch = crowd.batch;
			guest.startAt = now + Rnd.get(BATCH_SPREAD);
			_guests.put(player.getObjectId(), guest);
		}
	}

	/** Сколько пешек положено толпе: одна берёт сколько велено, две и больше делят мир поровну. Поле, куда никто из живых ещё не согласился, держит одну пачку. */
	private int share(Crowd crowd, int world)
	{
		final Set<Crowd> taken = ConcurrentHashMap.newKeySet();
		for (Choice choice : _choices.values())
		{
			if (choice.crowd != null)
			{
				taken.add(choice.crowd);
			}
		}
		final int most = PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD;
		if (!taken.contains(crowd))
		{
			return Math.min(most, BATCH);
		}
		return taken.size() < 2 ? most : Math.min(most, Math.min(CROWD_TOTAL, (world * 2) / 3) / taken.size());
	}

	/** На своём месте или отошёл пройтись. С высотой: над местом или под ним, на другом этаже, — ещё не пришёл. */
	private static boolean stands(Player player, Guest guest, List<Location> slots)
	{
		return (player != null) && guest.came && !guest.leaving && (guest.slot < slots.size()) && ((guest.stroll != null) || (player.calculateDistance3D(slots.get(guest.slot)) <= NEAR));
	}

	/** Места кругами вокруг точки: только куда от неё можно дойти по прямой. Тесно — мест мало, и толпа меньше. */
	private static List<Location> places(Location at)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final List<Location> places = new ArrayList<>();
		for (int radius = SLOT_FROM; (radius <= SLOT_TO) && (places.size() < CROWD_TOTAL); radius += SLOT_STEP)
		{
			final int count = (int) ((2 * Math.PI * radius) / SLOT_STEP);
			for (int i = 0; i < count; i++)
			{
				final double angle = ((i + ((radius % 2) * 0.5)) * 2 * Math.PI) / count;
				final int x = at.getX() + (int) (Math.cos(angle) * radius);
				final int y = at.getY() + (int) (Math.sin(angle) * radius);
				final int z = geo.getHeight(x, y, at.getZ());
				if ((Math.abs(z - at.getZ()) < 300) && PhantomCompat.canMoveToTarget(geo, at.getX(), at.getY(), at.getZ(), x, y, z, 0))
				{
					places.add(new Location(x, y, z));
				}
			}
		}
		return places;
	}

	// ---------- Полночь ----------

	/** Счёт и залп — по своим часам, а не по тику охотников: тик ходит раз в 10 с. */
	private void countdown()
	{
		// Остаток — от нынешнего мига, а не от начала тика: до праздника в нём успевают поработать другие.
		final long left = untilMidnight(clock.getAsLong());
		if (_counted || (left < 0) || (left > 40000))
		{
			return;
		}
		_counted = true;
		for (int i = PhantomNewYearModel.COUNT; i > 0; i--)
		{
			final int number = i;
			final long delay = left - (i * 1000L);
			if (delay >= 0)
			{
				ThreadPool.schedule(() -> count(number), delay);
			}
		}
		ThreadPool.schedule(this::volley, left);
	}

	/** Считают вразнобой человек шесть: от сотни одинаковых строк чат не прочесть. */
	private void count(int number)
	{
		for (Crowd crowd : _crowds)
		{
			final List<Player> here = here(crowd);
			Collections.shuffle(here);
			for (Player player : here.subList(0, Math.min(6, here.size())))
			{
				_counts.incrementAndGet();
				ThreadPool.schedule(() -> act(player, number + pick(new String[] { "!", "!!", "!!!", "..." }), 0), Rnd.get(0, 250));
			}
		}
	}

	/** Ровно полночь: треть пускает сразу, остальные — кто когда поджёг. У каждого свой запас, от одного салюта до десяти, и свой темп. */
	private void volley()
	{
		_volleyAt = clock.getAsLong();
		final List<Player> all = new ArrayList<>();
		for (Crowd crowd : _crowds)
		{
			final List<Player> here = here(crowd);
			all.addAll(here);
			Collections.shuffle(here);
			for (Player player : here.subList(0, Math.min(8, here.size())))
			{
				ThreadPool.schedule(() -> act(player, PhantomSpeech.line(pick(SHOUT_LINES)), 0), Rnd.get(600, 4000));
			}
		}
		for (Player live : _lives)
		{
			all.addAll(mates(live));
		}
		for (Player player : all)
		{
			final double late = Rnd.get(1000) / 1000.0;
			fire(player, stock(), Rnd.get(900, 3500), Rnd.get(3) == 0 ? Rnd.get(1200) : 1000 + (int) (24000 * late * late));
		}
		_volley.addAndGet(all.size());
		LOGGER.info("PhantomNewYear: midnight volley of " + all.size() + ", crowds " + _crowds.size() + ".");
	}

	/** Сколько салютов он припас: чаще один-три, у каждого пятого — семь и больше. */
	private static int stock()
	{
		final int luck = Rnd.get(100);
		return luck < 45 ? Rnd.get(1, 3) : luck < 80 ? Rnd.get(4, 6) : Rnd.get(7, 10);
	}

	private void fire(Player player, int left, int gap, long delay)
	{
		ThreadPool.schedule(() ->
		{
			if ((_stage == Stage.NONE) || !player.isOnline() || player.isDead())
			{
				return;
			}
			if (!sky(clock.getAsLong()))
			{
				// В небе тесно: подождёт и пустит.
				fire(player, left, gap, Rnd.get(400, 1200));
				return;
			}
			salute(player, pick(salutes()));
			if (left > 1)
			{
				fire(player, left - 1, gap, gap + Rnd.get(gap / 2));
			}
		}, delay);
	}

	/** @return в эту секунду салют ещё влезет */
	private synchronized boolean sky(long now)
	{
		final long second = now / 1000;
		if (second != _second)
		{
			_second = second;
			_sky = 0;
		}
		return _sky++ < ((now - _volleyAt) < 2000 ? OPENING : PER_SECOND);
	}

	/** Салюты этой хроники: номер из списка, под которым и правда салют. */
	private int[] salutes()
	{
		if (_salutesHere == null)
		{
			_salutesHere = known(SALUTES);
		}
		return _salutesHere;
	}

	private static int[] known(int[] candidates)
	{
		final int[] known = Arrays.stream(candidates).filter(id ->
		{
			// Спросить уровень, а не умение: о незнакомом номере getSkill пишет в журнал предупреждение со стеком.
			final Skill skill = SkillData.getInstance().getMaxLevel(id) > 0 ? SkillData.getInstance().getSkill(id, 1) : null;
			return (skill != null) && (skill.getName().contains("Firework") || skill.getName().contains("Firecracker"));
		}).toArray();
		return known.length > 0 ? known : new int[] { SALUTE };
	}

	private static List<Player> mates(Player live)
	{
		final List<Player> mates = new ArrayList<>();
		if (live.getParty() != null)
		{
			for (Player member : live.getParty().getMembers())
			{
				if ((member != live) && PhantomManager.getInstance().isPhantom(member))
				{
					mates.add(member);
				}
			}
		}
		return mates;
	}

	/** Кто из толпы уже на месте и свободен. */
	private List<Player> here(Crowd crowd)
	{
		final List<Player> here = new ArrayList<>();
		final List<Location> slots = crowd.slots;
		for (Map.Entry<Integer, Guest> entry : _guests.entrySet())
		{
			final Guest guest = entry.getValue();
			final Player player = guest.crowd == crowd ? World.getPlayer(entry.getKey()) : null;
			if (stands(player, guest, slots) && !busy(player))
			{
				here.add(player);
			}
		}
		return here;
	}

	// ---------- Толпа живёт ----------

	/** Раз в секунду, пока есть толпа: кто-то пляшет, кто-то бегает, кто-то болтает. Тик охотников ходит раз в десять секунд — для толпы это немое кино. */
	private void beat()
	{
		boolean alive = false;
		try
		{
			alive = (_stage != Stage.NONE) && (_stage != Stage.DAY) && !_crowds.isEmpty();
			if (alive)
			{
				final long now = clock.getAsLong();
				final long left = _stage == Stage.GATHER ? untilMidnight(now) : -1;
				for (Crowd crowd : _crowds)
				{
					// Перед самой полуночью замирают и считают.
					bustle(crowd, here(crowd), now, (left >= 0) && (left < 15000));
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "PhantomNewYear: beat failed.", e);
		}
		if (alive)
		{
			ThreadPool.schedule(this::beat, 1000);
		}
		else
		{
			_beating.set(false);
		}
	}

	private void bustle(Crowd crowd, List<Player> here, long now, boolean hush)
	{
		if (here.isEmpty())
		{
			return;
		}
		for (int i = share(here.size(), 20, 14); i > 0; i--)
		{
			final Player player = pick(here);
			ThreadPool.schedule(() -> gesture(player, pick(GESTURES)), Rnd.get(900));
		}
		if (hush)
		{
			return;
		}
		for (int i = share(here.size(), 40, 8); i > 0; i--)
		{
			stroll(crowd, pick(here), now);
		}
		if (now >= crowd.talk)
		{
			crowd.talk = now + (here.size() < 20 ? 4000 : 1200) + Rnd.get(1800);
			talk(crowd, here);
		}
		// Кто-то не утерпел, а после полуночи кто-то нашёл в сумке ещё один.
		if (Rnd.get(_stage == Stage.AFTER ? 3 : 7) == 0)
		{
			salute(pick(here), pick(salutes()));
		}
	}

	/** @return примерно каждый {@code per}-й из {@code size}, но не больше {@code most}; остаток — по жребию */
	private static int share(int size, int per, int most)
	{
		return Math.min(most, (size / per) + (Rnd.get(per) < (size % per) ? 1 : 0));
	}

	/** Пройтись к кому-нибудь в толпе и вернуться. */
	private void stroll(Crowd crowd, Player player, long now)
	{
		final Guest guest = _guests.get(player.getObjectId());
		final List<Location> slots = crowd.slots;
		if ((guest == null) || (guest.stroll != null) || slots.isEmpty())
		{
			return;
		}
		final Location to = slots.get(Rnd.get(Math.min(slots.size(), Math.max(20, crowd.batch * BATCH))));
		guest.strollUntil = now + 12000;
		guest.stroll = new Location(to.getX() + Rnd.get(-35, 35), to.getY() + Rnd.get(-35, 35), to.getZ());
	}

	/** Говорят те, кто рядом с живым: дальше общий чат не слышно. Живого рядом нет — молчат. */
	private void talk(Crowd crowd, List<Player> here)
	{
		final List<Player> listeners = _watchers.stream().filter(live -> live.calculateDistance2D(crowd.anchor) < (SLOT_TO + 600)).toList();
		if (listeners.isEmpty())
		{
			return;
		}
		final Player live = pick(listeners);
		final List<Player> near = here.stream().filter(player -> player.calculateDistance2D(live) < 800).toList();
		if (near.isEmpty())
		{
			return;
		}
		final Player first = pick(near);
		// Залп идёт по своим часам, а стадию меняет тик раз в десять секунд: полночь — это залп.
		final boolean fresh = !_load && (_volleyAt > 0) && ((clock.getAsLong() - _volleyAt) < 60000);
		final boolean after = (_stage != Stage.GATHER) || fresh;
		if (((_stage == Stage.MIDNIGHT) || fresh) && (Rnd.get(2) == 0))
		{
			act(first, PhantomSpeech.line(pick(SHOUT_LINES)), 0);
			return;
		}
		final Player second = near.stream().filter(player -> (player != first) && (player.calculateDistance2D(first) < 250)).findAny().orElse(null);
		if ((second != null) && (Rnd.get(5) < 2))
		{
			final String[][] talks = after ? PhantomNewYearTalk.AFTER_TALKS : PhantomNewYearTalk.EVE_TALKS;
			String[] talk = talks[Rnd.get(talks.length)];
			for (int i = 0; (i < 8) && !fresh(talk[0] + talk[1]); i++)
			{
				talk = talks[Rnd.get(talks.length)];
			}
			final String answer = PhantomSpeech.line(talk[1]);
			act(first, PhantomSpeech.line(talk[0]), 0);
			ThreadPool.schedule(() -> act(second, answer, 0), Rnd.get(1600, 3000));
			return;
		}
		final String[] lines = after ? PhantomNewYearTalk.AFTER : PhantomNewYearTalk.EVE;
		String line = pick(lines);
		for (int i = 0; (i < 8) && !fresh(line); i++)
		{
			line = pick(lines);
		}
		act(first, PhantomSpeech.line(line), 0);
	}

	/** @return этого давно не говорили; запоминает */
	private boolean fresh(String line)
	{
		if (_said.contains(line))
		{
			return false;
		}
		_said.addLast(line);
		if (_said.size() > 12)
		{
			_said.removeFirst();
		}
		return true;
	}

	private void greet(Crowd crowd, List<Player> here)
	{
		for (Player live : _lives)
		{
			final Choice choice = _choices.get(live.getObjectId());
			if ((choice == null) || choice.greeted || (choice.crowd != crowd) || (live.calculateDistance2D(crowd.anchor) > TOGETHER))
			{
				continue;
			}
			if (here.isEmpty())
			{
				// Поздравить некому: после полуночи к нему забегут.
				continue;
			}
			choice.greeted = true;
			record Near(Player player, double distance)
			{
			}
			final List<Player> near = here.stream().map(player -> new Near(player, PhantomRelations.getInstance().isFriend(player, live) ? -1 : player.calculateDistance2D(live))).sorted(Comparator.comparingDouble(Near::distance)).map(Near::player).toList();
			for (Player player : near.subList(0, Math.min(NAMED, near.size())))
			{
				_greetings.incrementAndGet();
				final String line = PhantomSpeech.format(pick(PhantomRelations.getInstance().isFriend(player, live) ? FRIEND_LINES : MIDNIGHT_LINES), live.getName());
				ThreadPool.schedule(() -> act(player, line, Rnd.nextBoolean() ? DANCE : VICTORY), Rnd.get(300, 9000));
			}
		}
	}

	private static String pick(String[] lines)
	{
		return lines[Rnd.get(lines.length)];
	}

	private static int pick(int[] ids)
	{
		return ids[Rnd.get(ids.length)];
	}

	private static Player pick(List<Player> players)
	{
		return players.get(Rnd.get(players.size()));
	}

	private void act(Player player, String line, int gesture)
	{
		if (busy(player) || !player.isOnline())
		{
			return;
		}
		PhantomChat.getInstance().hunterSay(player, line, "new_year");
		if (gesture > 0)
		{
			gesture(player, gesture);
		}
	}

	private void gesture(Player player, int gesture)
	{
		if (player.isOnline() && !busy(player) && !player.isMoving() && !player.isCastingNow() && !player.isSitting())
		{
			show(player, new SocialAction(player.getObjectId(), gesture));
		}
	}

	/** Салют — только картинка: ни предмета, ни умения. */
	private void salute(Player player, int type)
	{
		if (player.isOnline() && !player.isDead())
		{
			_salutes.incrementAndGet();
			show(player, new MagicSkillUse(player, player, type, 1, 1, 0));
		}
	}

	/** Картинка нужна только живым: рассылать залп сотни пешек сотне пешек незачем. */
	private void show(Player player, ServerPacket packet)
	{
		for (Player live : _watchers)
		{
			if (live.isOnline() && (live.getInstanceId() == player.getInstanceId()) && (live.calculateDistance2D(player) <= SEEN))
			{
				live.sendPacket(packet);
			}
		}
	}

	/** Крики на весь край карты, где есть живой: не больше {@code most} за стадию. */
	private void shout(List<Player> world, String[] lines, int most)
	{
		for (int i = 0; (i < 3) && (_shouts < most) && !world.isEmpty(); i++)
		{
			final Player live = pick(_lives);
			// Крик слышен только в своём краю карты.
			final int region = MapRegionData.getInstance().getMapRegionLocId(live);
			final List<Player> around = world.stream().filter(player -> MapRegionData.getInstance().getMapRegionLocId(player) == region).toList();
			Player best = null;
			for (int tries = 0; (tries < 40) && !around.isEmpty(); tries++)
			{
				final Player player = pick(around);
				if ((player != live) && !player.isDead() && (player.getInstanceId() == 0) && !PhantomManager.getInstance().isSecret(player) && !_guests.containsKey(player.getObjectId()) && ((best == null) || (player.calculateDistance2D(live) < best.calculateDistance2D(live))))
				{
					best = player;
				}
			}
			if (best != null)
			{
				_shouts++;
				final Player from = best;
				final String line = PhantomSpeech.line(pick(lines));
				ThreadPool.schedule(() -> PhantomChat.getInstance().hunterAlarm(from, line), Rnd.get(200, 9500));
			}
		}
	}

	/**
	 * Живой поздравил или спросил, где встречаем, а мозги выключены: ответ заготовкой.
	 * @param text что он сказал
	 * @return ответ; {@code null} — речь не о празднике, не те дни или ключ выключен
	 */
	static String answer(String text)
	{
		if (!PhantomHuntersConfig.HUNTER_NEW_YEAR)
		{
			return null;
		}
		final ZonedDateTime at = ZonedDateTime.now();
		if (PhantomNewYearModel.season(at) && (at.getMonthValue() == 12) && PhantomNewYearModel.asks(text))
		{
			final Stage stage = PhantomNewYearModel.stage(at);
			return PhantomSpeech.line(pick(stage == Stage.GATHER ? MEET_NOW_LINES : stage == Stage.DAY ? MEET_LINES : MEET_SOON_LINES));
		}
		return PhantomNewYearModel.season(at) && PhantomNewYearModel.wish(text) ? PhantomSpeech.line(pick(REPLY_LINES)) : null;
	}

	// ---------- Тик охотника ----------

	/** @return идёт на праздник или стоит там; в самопроверке — и охотник, который играет живого: иначе его уведут в рейд */
	boolean isGuest(Player player)
	{
		return _guests.containsKey(player.getObjectId()) || ((_testFrom > 0) && (player.getObjectId() == _testLive) && PhantomManager.getInstance().isPhantom(player));
	}

	/**
	 * Гость идёт к живому или на своё место в толпе и стоит там, пока не пора уходить.
	 * @param called позвали в пати, гонится за проклятым оружием или дерётся с персонажем: это важнее
	 */
	PhantomEvents.Drive drive(Player player, long now, boolean called)
	{
		final int id = player.getObjectId();
		if ((_testFrom > 0) && (id == _testLive) && (_stage != Stage.NONE))
		{
			stopHunting(player);
			return PhantomEvents.Drive.FIGHTS;
		}
		final Guest guest = _guests.get(id);
		if (guest == null)
		{
			return PhantomEvents.Drive.NONE;
		}
		if ((guest.startAt > now) && !guest.leaving)
		{
			// Пачка срывается с мест не в один миг: его черёд ещё не пришёл.
			return PhantomEvents.Drive.NONE;
		}
		final boolean busy = called || busy(player);
		final Player live = guest.crowd == null ? World.getPlayer(guest.live) : null;
		final List<Location> slots = guest.crowd == null ? null : guest.crowd.slots;
		final boolean over = guest.crowd == null ? (live == null) || !fits(live) : guest.crowd.closed || (guest.slot >= slots.size());
		if (over || (_stage == Stage.NONE) || guest.leaving || player.isDead() || ((guest.until > 0) && (now > guest.until)))
		{
			_guests.remove(id, guest);
			if (guest.came && !busy)
			{
				_returned.incrementAndGet();
				if (guest.ported)
				{
					// Привезли даром — даром и вернут, на то самое место: билет от Адена разорил бы половину гостей.
					stopHunting(player);
					player.getAI().setIntentionActive();
					player.teleToLocation(guest.from, false);
					return PhantomEvents.Drive.FIGHTS;
				}
				return PhantomEvents.Drive.DONE;
			}
			return PhantomEvents.Drive.NONE;
		}
		if (busy)
		{
			guest.came = false;
			return PhantomEvents.Drive.NONE;
		}
		if (!guest.came && player.isInCombat())
		{
			if (guest.fight == 0)
			{
				guest.fight = now;
			}
			if ((now - guest.fight) < FIGHT_GRACE)
			{
				return PhantomEvents.Drive.NONE;
			}
		}
		if (!guest.came)
		{
			guest.came = true;
			_arrived.incrementAndGet();
		}
		// В поле мобы гостей не щадят: кого бьют, тот отбивается на месте.
		if (player.isInCombat() && !peaceful(player) && (PhantomDuel.attacker(player) != null))
		{
			if (!player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().startAutoPlay(player);
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		stopHunting(player);
		if (guest.moveAt > now)
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		final Location centre = guest.crowd == null ? at(live) : guest.crowd.anchor;
		final Location place = guest.crowd == null ? beside(live, id) : slots.get(guest.slot);
		if ((guest.crowd != null) && (guest.goal != centre))
		{
			// Толпа перешла: дорога новая, прежние неудачи не в счёт.
			guest.goal = centre;
			guest.best = Double.MAX_VALUE;
			guest.bestAt = now;
			guest.tries = 0;
		}
		if (player.calculateDistance2D(guest.crowd == null ? centre : place) > FAR)
		{
			if (guest.jumps++ > JUMPS)
			{
				// Откуда-то его каждый раз выталкивает.
				guest.leaving = true;
				_failed.add(id);
				return PhantomEvents.Drive.FIGHTS;
			}
			guest.ported = true;
			player.getAI().setIntentionActive();
			player.teleToLocation(guest.crowd == null ? arrival(centre.getX(), centre.getY(), centre.getZ(), id) : landing(centre, place, id), true);
			return PhantomEvents.Drive.FIGHTS;
		}
		final Location stroll = guest.stroll;
		if (stroll != null)
		{
			if ((now < guest.strollUntil) && (player.calculateDistance2D(stroll) > 60))
			{
				if (!player.isMoving())
				{
					player.setRunning();
					PhantomHunterManager.runTo(player, stroll);
				}
				return PhantomEvents.Drive.FIGHTS;
			}
			guest.stroll = null;
			guest.best = Double.MAX_VALUE;
			guest.bestAt = now;
		}
		// Другой этаж, стена, остров: не приближается — появиться там, откуда путь есть.
		final double gap = player.calculateDistance3D(guest.crowd == null ? centre : place);
		final int close = guest.crowd == null ? NEAR : IN_PLACE;
		if (gap <= close)
		{
			guest.jumps = 0;
		}
		if ((gap <= close) || (gap < (guest.best - 100)))
		{
			guest.best = gap;
			guest.bestAt = now;
			guest.tries = gap <= close ? 0 : guest.tries;
		}
		else if ((now - guest.bestAt) > LOST)
		{
			guest.best = Double.MAX_VALUE;
			guest.bestAt = now;
			if (guest.tries++ >= TRIES)
			{
				guest.leaving = true;
				_failed.add(id);
			}
			else
			{
				player.getAI().setIntentionActive();
				// В толпе место уже проверено по геодате: со второго раза — прямо на него.
				player.teleToLocation((guest.crowd != null) && (guest.tries > 1) ? place : guest.crowd != null ? landing(centre, place, id + guest.tries) : arrival(centre.getX(), centre.getY(), centre.getZ(), id + guest.tries), true);
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		if (player.calculateDistance2D(place) > (guest.crowd == null ? STAND : SLOT_STEP / 2))
		{
			if (player.isSitting())
			{
				player.standUp();
			}
			else if (!player.isMoving())
			{
				player.setRunning();
				PhantomHunterManager.runTo(player, place);
			}
		}
		return PhantomEvents.Drive.FIGHTS;
	}

	private static Location at(Player player)
	{
		return new Location(player.getX(), player.getY(), player.getZ());
	}

	private static Location beside(Player live, int id)
	{
		final double angle = (Math.floorMod(id, 12) * Math.PI) / 6;
		final int ring = STAND + (Math.floorMod(id, 3) * 45);
		return new Location(live.getX() + (int) (Math.cos(angle) * ring), live.getY() + (int) (Math.sin(angle) * ring), live.getZ());
	}

	private static void stopHunting(Player player)
	{
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
	}

	/** Откуда прибежит в толпу: снаружи, со стороны своего места, а не людям на головы. */
	private static Location landing(Location centre, Location place, int id)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final double angle = Math.atan2(place.getY() - centre.getY(), place.getX() - centre.getX()) + ((Math.floorMod(id, 9) - 4) * 0.1);
		final double from = Math.hypot(place.getX() - centre.getX(), place.getY() - centre.getY());
		for (int beyond : new int[]
		{
			1400,
			900,
			450
		})
		{
			final int x = centre.getX() + (int) (Math.cos(angle) * (from + beyond));
			final int y = centre.getY() + (int) (Math.sin(angle) * (from + beyond));
			final int z = geo.getHeight(x, y, centre.getZ());
			if ((Math.abs(z - centre.getZ()) < 600) && PhantomCompat.canMoveToTarget(geo, x, y, z, place.getX(), place.getY(), place.getZ(), 0))
			{
				return new Location(x, y, z);
			}
		}
		return arrival(centre.getX(), centre.getY(), centre.getZ(), id);
	}

	/** Откуда подбежит: в стороне от живого или места встречи ({@link PhantomMeetings}), где есть прямая дорога туда; нет — ближе, в крайнем случае вплотную. */
	static Location arrival(int toX, int toY, int toZ, int id)
	{
		for (int range : new int[]
		{
			RUN_FROM,
			900,
			400
		})
		{
			for (int i = 0; i < 8; i++)
			{
				final double angle = ((Math.floorMod(id, 8) + i) * Math.PI) / 4;
				final int x = toX + (int) (Math.cos(angle) * range);
				final int y = toY + (int) (Math.sin(angle) * range);
				final int z = GeoEngine.getInstance().getHeight(x, y, toZ);
				if ((Math.abs(z - toZ) < 300) && PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), x, y, z, toX, toY, toZ, 0))
				{
					return new Location(x, y, z);
				}
			}
		}
		return new Location(toX + Rnd.get(-60, 60), toY + Rnd.get(-60, 60), toZ);
	}

	// ---------- Самопроверка и замер ----------

	/**
	 * {@code HuntersSelfTest}, для разработки. NEWYEAR — праздник за шесть минут вокруг охотника, который играет живого. NEWYEARLIVE — то же для живого: через минуту после входа.
	 * NEWYEARSHOW — все салюты хроники по одному, с номерами в чат.
	 * NEWYEARLOAD — сколько пешек с салютами тянут сервер и клиент: от сотни до тысячи, на каждой ступени залп. Живого ждут десять минут, потом его играет охотник; NEWYEARLOADNOW — сразу охотник, замер без клиента.
	 */
	void selfTest(List<Player> world, String mode)
	{
		_load = mode.toUpperCase().startsWith("NEWYEARLOAD");
		_show = "NEWYEARSHOW".equalsIgnoreCase(mode);
		if (_show || "NEWYEARLOAD".equalsIgnoreCase(mode) || "NEWYEARLIVE".equalsIgnoreCase(mode))
		{
			_liveSeen = 0;
			_waitUntil = System.currentTimeMillis() + WAIT_LIVE;
			LOGGER.info("PhantomNewYear: SelfTest " + mode + ": waiting for a live player.");
			return;
		}
		begin(hunter(world), System.currentTimeMillis());
	}

	private void awaitLive(List<Player> world, long now)
	{
		for (Player player : World.getPlayers())
		{
			if (PhantomNear.getInstance().isLive(player) && fits(player))
			{
				_liveSeen = _liveSeen == 0 ? now : _liveSeen;
				if ((now - _liveSeen) >= (_show ? 20000 : 60000))
				{
					if (_show)
					{
						_waitUntil = 0;
						display(player);
						return;
					}
					begin(player, now);
				}
				return;
			}
		}
		if (_show)
		{
			return;
		}
		if (now > _waitUntil)
		{
			begin(hunter(world), now);
		}
	}

	/** Все салюты хроники по одному: номер — в чат, картинка — над самим живым. */
	private void display(Player live)
	{
		final int[] known = salutes();
		for (int i = 0; i < known.length; i++)
		{
			final int id = known[i];
			final String line = (i + 1) + "/" + known.length + ": " + id + ", " + SkillData.getInstance().getSkill(id, 1).getName();
			ThreadPool.schedule(() ->
			{
				live.sendMessage(line);
				live.sendPacket(new MagicSkillUse(live, live, id, 1, 1, 0));
			}, 3000 + (i * 4000L));
		}
		ThreadPool.schedule(() -> LOGGER.info("PhantomNewYear: SelfTest NEWYEAR: done, OK: shown " + known.length + "."), 5000 + (known.length * 4000L));
	}

	private static Player hunter(List<Player> world)
	{
		Player live = null;
		for (Player player : world)
		{
			if (!busy(player) && !player.isInCombat() && (player.getInstanceId() == 0) && ((live == null) || (player.getLevel() > live.getLevel())))
			{
				live = player;
			}
		}
		return live;
	}

	private void begin(Player live, long now)
	{
		_waitUntil = 0;
		if (live == null)
		{
			LOGGER.warning("PhantomNewYear: SelfTest NEWYEAR: no free hunter, WRONG.");
			return;
		}
		_guests.clear();
		_choices.clear();
		_crowds.clear();
		_nextVisit.clear();
		_visited.clear();
		for (AtomicInteger counter : List.of(_arrived, _visits, _greetings, _salutes, _counts, _volley, _returned))
		{
			counter.set(0);
		}
		_shouts = 0;
		_loadStep = 0;
		_testMidnight = TEST_DAY + Math.max(150000, 40000 + ((PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD / BATCH) * 21000L));
		_testLive = live.getObjectId();
		_testFrom = now;
		LOGGER.info("PhantomNewYear: SelfTest NEWYEAR: " + live.getName() + " plays the live one at " + live.getX() + ", " + live.getY() + ", " + live.getZ() + ".");
	}

	/** Ступень кончилась: залп всех, кто пришёл, и строка живому, чтобы он знал, на каком числе клиент захлебнулся. */
	private void loadStep(long now)
	{
		final int step = (int) Math.max(0, (now - _testFrom - LOAD_FROM) / LOAD_STEP);
		if ((step <= _loadStep) || (_loadStep >= LOAD.length))
		{
			return;
		}
		int here = 0;
		for (Crowd crowd : _crowds)
		{
			here += here(crowd).size();
		}
		LOGGER.info("PhantomNewYear: load " + LOAD[_loadStep] + ": " + here + " in place, volley.");
		for (Player live : _lives)
		{
			live.sendMessage(PhantomSpeech.en() ? "Rehearsal: " + here + " pawns around, volley." : "Репетиция: вокруг " + here + " пешек, залп.");
		}
		volley();
		_loadStep = step;
	}

	private void testDone()
	{
		final boolean ok = _load ? _volley.get() > 0 : (_visits.get() >= 2) && (_arrived.get() >= 3) && (_counts.get() >= PhantomNewYearModel.COUNT) && (_volley.get() >= 3) && (_greetings.get() >= 3) && (_returned.get() >= 3) && _guests.isEmpty();
		LOGGER.info("PhantomNewYear: SelfTest NEWYEAR: done, " + (ok ? "OK" : "WRONG") + ": visits " + _visits + ", came " + _arrived + ", counted " + _counts + ", volley " + _volley + ", greeted " + _greetings + ", salutes " + _salutes + ", shouts " + _shouts + ", went back " + _returned + ", still guests " + _guests.size() + ".");
		final Player hunter = _testHome == null ? null : World.getPlayer(_testLive);
		if (hunter != null)
		{
			hunter.teleToLocation(_testHome, false);
		}
		_testHome = null;
		_testFrom = 0;
		_testLive = 0;
		_load = false;
	}

	static PhantomNewYear getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomNewYear INSTANCE = new PhantomNewYear();
	}
}
