package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomNewYearModel.Stage;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: Новый год (docs/PHANTOMS.md, «Новый год»; ключ {@code HunterNewYear}). По настоящему календарю и часам компьютера: за {@value PhantomNewYearModel#EVE_MINUTES} минут до полуночи 31 декабря
 * свободные охотники сбегаются к живому игроку, в полночь поздравляют его и друг друга, танцуют и пускают салют, через {@value PhantomNewYearModel#AFTER_MINUTES} минут расходятся на свои споты.
 * Живых в мире нет — охотники никуда не идут, только запись в летописи. Пати, рейд, ивент и бой важнее праздника.
 */
final class PhantomNewYear
{
	private static final Logger LOGGER = Logger.getLogger(PhantomNewYear.class.getName());

	/** Гостей к одному живому в мирной зоне и в поле; живых, к которым идут. */
	private static final int GUESTS = 12;
	private static final int GUESTS_FIELD = 6;
	private static final int LIVE_MAX = 4;
	/** В поле — только сверстники: слабого там съедят мобы. */
	private static final int FIELD_LEVELS = 10;
	/** Появляется не ближе этого и подбегает; дальше {@value #FAR} — переносится. */
	private static final int RUN_FROM = 1700;
	private static final int FAR = 3000;
	private static final int STAND = 110;
	private static final int NEAR = 350;
	/** Не приближается столько — появляется там, откуда путь есть; не помогло столько раз — идёт домой. */
	private static final long LOST = 25000;
	private static final int TRIES = 3;
	/** Бой с мобом доводит, но не дольше. */
	private static final long FIGHT_GRACE = 60000;
	private static final long TALK_GAP = 25000;
	private static final int SHOUTS = 12;
	/** Firework: есть на всех хрониках (2025 на Essence — уже другое умение). */
	private static final int SALUTE = 2024;
	private static final int VICTORY = 3;
	private static final int APPLAUD = 11;
	private static final int DANCE = 12;
	static final String[] EVE_LINES =
	{
		"скоро полночь, никуда не уходим",
		"народ, десять минут до нового года! хватит фармить",
		"бросил моба недобитым, лишь бы успеть",
		"кто-нибудь взял салюты? я три штуки припас",
		"год пролетел как один кач, честное слово",
		"так, стоим тут и ждём двенадцати"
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
	static final String[] AFTER_LINES =
	{
		"ну что, первый моб года за мной",
		"загадал +16 на пушку, никому не говорите",
		"хороший был год. и люди тут хорошие",
		"ещё пять минут постою и на спот",
		"кто первый в этом году умрёт, тот лох"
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

	private static final class Guest
	{
		final int live;
		volatile boolean came;
		volatile long fight;
		boolean greeted;
		/** Лишний или не по уровню: домой. */
		volatile boolean leaving;
		/** Как близко подошёл и когда это было в последний раз. */
		double best = Double.MAX_VALUE;
		long bestAt;
		int tries;

		Guest(int live)
		{
			this.live = live;
		}
	}

	private final Map<Integer, Guest> _guests = new ConcurrentHashMap<>();
	private volatile Stage _stage = Stage.NONE;
	private long _nextTalk;
	private int _shouts;
	/** Самопроверка NEWYEAR: с какого мига идёт ускоренный праздник и кто за живого; счёт для итога. */
	private volatile long _testFrom;
	private volatile int _testLive;
	private int _arrived;
	private int _greetings;
	private int _salutes;
	private int _returned;

	private PhantomNewYear()
	{
	}

	private Stage stageNow(long now)
	{
		if (_testFrom > 0)
		{
			final long passed = (now - _testFrom) / 1000;
			return passed < 70 ? Stage.EVE : passed < 130 ? Stage.MIDNIGHT : passed < 160 ? Stage.AFTER : Stage.NONE;
		}
		return PhantomHuntersConfig.HUNTER_NEW_YEAR ? PhantomNewYearModel.stage(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())) : Stage.NONE;
	}

	/** Из {@code PhantomHunterManager.control}, раз в 10 с: вне праздника — одно сравнение дат. */
	void control(List<Player> world, long now)
	{
		final Stage stage = stageNow(now);
		if (stage != _stage)
		{
			LOGGER.info("PhantomNewYear: " + _stage + " -> " + stage + ", guests " + _guests.size() + ".");
			final Stage was = _stage;
			_stage = stage;
			if (stage == Stage.MIDNIGHT)
			{
				_shouts = 0;
				PhantomNews.post("tradition", PhantomText.tr("Мир встретил Новый год"), null, null);
			}
			else if ((stage == Stage.NONE) && (was != Stage.NONE) && (_testFrom > 0))
			{
				ThreadPool.schedule(this::testDone, 30000);
			}
		}
		if (stage == Stage.NONE)
		{
			return;
		}
		final List<Player> lives = lives();
		for (Player live : lives)
		{
			invite(live, world, now);
		}
		for (Player live : lives)
		{
			celebrate(live, stage, now);
		}
		if ((stage == Stage.MIDNIGHT) && !lives.isEmpty())
		{
			shout(world, lives);
		}
	}

	private List<Player> lives()
	{
		final List<Player> lives = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if (fits(player) && (lives.size() < LIVE_MAX))
			{
				lives.add(player);
			}
		}
		return lives;
	}

	/** К кому идут: живой, видимый, в общем мире; не на арене, не в осаде, не наблюдатель и не в логове эпика: оттуда выталкивает всех, кого не впустили. */
	private boolean fits(Player player)
	{
		final boolean live = _testFrom > 0 ? player.getObjectId() == _testLive : PhantomNear.getInstance().isLive(player);
		return live && player.isOnline() && !player.isDead() && !player.isInStoreMode() && (player.getInstanceId() == 0) && !player.isInOlympiadMode() && !player.inObserverMode() && !inLair(player) && !player.isInDuel() && !player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.SIEGE) && !PhantomEvents.getInstance().isBusy(player);
	}

	/** Логово эпика: зона {@code BossZone} (Interlude, High Five, Epilogue; на Classic и Essence такой нет). */
	private static boolean inLair(Player player)
	{
		for (Object zone : ZoneManager.getInstance().getZones(player))
		{
			if ("BossZone".equals(zone.getClass().getSimpleName()))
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

	/** Добрать гостей: сначала друзья, потом те, кто ближе. */
	private void invite(Player live, List<Player> world, long now)
	{
		final boolean peace = live.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE);
		int need = peace ? GUESTS : GUESTS_FIELD;
		for (Map.Entry<Integer, Guest> entry : _guests.entrySet())
		{
			final Guest guest = entry.getValue();
			if ((guest.live != live.getObjectId()) || guest.leaving)
			{
				continue;
			}
			final Player player = World.getPlayer(entry.getKey());
			if (player == null)
			{
				// Вышел из игры: место свободно.
				_guests.remove(entry.getKey(), guest);
				continue;
			}
			// Из города ушли в поле: остаются только сверстники и не больше, чем в поле.
			if ((need <= 0) || (!peace && (Math.abs(player.getLevel() - live.getLevel()) > FIELD_LEVELS)))
			{
				guest.leaving = true;
				continue;
			}
			need--;
		}
		if (need <= 0)
		{
			return;
		}
		final List<Player> free = new ArrayList<>();
		for (Player player : world)
		{
			if ((player != live) && !_guests.containsKey(player.getObjectId()) && !busy(player) && !player.isInCombat() && (player.getInstanceId() == 0) && PhantomHunterManager.getInstance().festive(player, now) && (peace || (Math.abs(player.getLevel() - live.getLevel()) <= FIELD_LEVELS)))
			{
				free.add(player);
			}
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		free.sort(Comparator.<Player> comparingInt(player -> relations.isFriend(player, live) ? 0 : 1).thenComparingDouble(player -> player.calculateDistance2D(live)));
		for (Player player : free.subList(0, Math.min(need, free.size())))
		{
			_guests.put(player.getObjectId(), new Guest(live.getObjectId()));
		}
	}

	/** Кто уже рядом: болтают до полуночи, в полночь поздравляют каждый по разу, жесты и салют. */
	private void celebrate(Player live, Stage stage, long now)
	{
		final List<Player> here = new ArrayList<>();
		for (Map.Entry<Integer, Guest> entry : _guests.entrySet())
		{
			final Player player = entry.getValue().live == live.getObjectId() ? World.getPlayer(entry.getKey()) : null;
			if ((player != null) && entry.getValue().came && !busy(player) && (player.calculateDistance3D(live) <= NEAR))
			{
				here.add(player);
			}
		}
		if (here.isEmpty())
		{
			return;
		}
		if (stage != Stage.EVE)
		{
			for (Player player : here)
			{
				final Guest guest = _guests.get(player.getObjectId());
				if ((guest != null) && !guest.greeted)
				{
					guest.greeted = true;
					_greetings++;
					final String[] lines = PhantomRelations.getInstance().isFriend(player, live) ? FRIEND_LINES : MIDNIGHT_LINES;
					final String line = PhantomSpeech.format(lines[Rnd.get(lines.length)], live.getName());
					ThreadPool.schedule(() -> act(player, line, Rnd.nextBoolean() ? DANCE : VICTORY), Rnd.get(300, 9000));
				}
			}
			for (int i = 0; (stage == Stage.MIDNIGHT) && (i < Math.min(3, here.size())); i++)
			{
				final Player player = here.get(Rnd.get(here.size()));
				_salutes++;
				ThreadPool.schedule(() -> salute(player), Rnd.get(200, 9000));
			}
			if (stage == Stage.MIDNIGHT)
			{
				return;
			}
		}
		if (now < _nextTalk)
		{
			return;
		}
		_nextTalk = now + (_testFrom > 0 ? 10000 : TALK_GAP) + Rnd.get(15000);
		final String[] lines = stage == Stage.EVE ? EVE_LINES : AFTER_LINES;
		act(here.get(Rnd.get(here.size())), PhantomSpeech.line(lines[Rnd.get(lines.length)]), Rnd.get(3) == 0 ? APPLAUD : 0);
	}

	private void act(Player player, String line, int gesture)
	{
		if (busy(player) || !player.isOnline())
		{
			return;
		}
		PhantomChat.getInstance().hunterSay(player, line, "new_year");
		if ((gesture > 0) && !player.isMoving() && !player.isCastingNow() && !player.isSitting())
		{
			player.broadcastPacket(new SocialAction(player.getObjectId(), gesture));
		}
	}

	/** Салют — только картинка: ни предмета, ни умения. */
	private static void salute(Player player)
	{
		if (player.isOnline() && !player.isDead())
		{
			player.broadcastPacket(new MagicSkillUse(player, player, SALUTE, 1, 1, 0));
		}
	}

	/** Крики на весь край карты, где есть живой: не больше {@value #SHOUTS} за праздник. */
	private void shout(List<Player> world, List<Player> lives)
	{
		for (int i = 0; (i < 3) && (_shouts < SHOUTS) && !world.isEmpty(); i++)
		{
			final Player live = lives.get(Rnd.get(lives.size()));
			Player best = null;
			for (int tries = 0; tries < 40; tries++)
			{
				final Player player = world.get(Rnd.get(world.size()));
				if ((player != live) && !player.isDead() && (player.getInstanceId() == 0) && !PhantomManager.getInstance().isSecret(player) && !_guests.containsKey(player.getObjectId()) && ((best == null) || (player.calculateDistance2D(live) < best.calculateDistance2D(live))))
				{
					best = player;
				}
			}
			if (best != null)
			{
				_shouts++;
				final Player from = best;
				final String line = PhantomSpeech.line(SHOUT_LINES[Rnd.get(SHOUT_LINES.length)]);
				ThreadPool.schedule(() -> PhantomChat.getInstance().hunterAlarm(from, line), Rnd.get(200, 9500));
			}
		}
	}

	/**
	 * Живой поздравил, а мозги выключены: ответ заготовкой. С 25 декабря по 7 января.
	 * @param text что он сказал
	 * @return ответ; {@code null} — не поздравление, не те дни или ключ выключен
	 */
	static String answer(String text)
	{
		return PhantomHuntersConfig.HUNTER_NEW_YEAR && PhantomNewYearModel.season(ZonedDateTime.now()) && PhantomNewYearModel.wish(text) ? PhantomSpeech.line(REPLY_LINES[Rnd.get(REPLY_LINES.length)]) : null;
	}

	// ---------- Тик охотника ----------

	/** @return идёт на праздник или стоит там */
	boolean isGuest(Player player)
	{
		return _guests.containsKey(player.getObjectId());
	}

	/**
	 * Гость идёт к живому и стоит рядом до конца праздника.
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
		final Player live = World.getPlayer(guest.live);
		final boolean busy = called || busy(player);
		if ((_stage == Stage.NONE) || (live == null) || guest.leaving || !fits(live))
		{
			_guests.remove(id, guest);
			if (guest.came && !busy)
			{
				_returned++;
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
			_arrived++;
		}
		// В поле мобы гостей не щадят: кого бьют, тот отбивается на месте.
		if (!player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE) && (PhantomDuel.attacker(player) != null))
		{
			if (!player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().startAutoPlay(player);
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		stopHunting(player);
		final double distance = player.calculateDistance2D(live);
		if (distance > FAR)
		{
			player.getAI().setIntentionActive();
			player.teleToLocation(arrival(live.getX(), live.getY(), live.getZ(), id), true);
			return PhantomEvents.Drive.FIGHTS;
		}
		// Другой этаж, стена, остров: не приближается — появиться там, откуда путь есть.
		final double gap = player.calculateDistance3D(live);
		if ((gap <= NEAR) || (gap < (guest.best - 100)))
		{
			guest.best = gap;
			guest.bestAt = now;
			guest.tries = gap <= NEAR ? 0 : guest.tries;
		}
		else if ((now - guest.bestAt) > LOST)
		{
			guest.best = Double.MAX_VALUE;
			guest.bestAt = now;
			if (guest.tries++ >= TRIES)
			{
				guest.leaving = true;
			}
			else
			{
				player.getAI().setIntentionActive();
				player.teleToLocation(arrival(live.getX(), live.getY(), live.getZ(), id + guest.tries), true);
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		final double angle = (Math.floorMod(id, 12) * Math.PI) / 6;
		final int ring = STAND + (Math.floorMod(id, 3) * 45);
		final Location place = new Location(live.getX() + (int) (Math.cos(angle) * ring), live.getY() + (int) (Math.sin(angle) * ring), live.getZ());
		if (player.calculateDistance2D(place) > STAND)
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

	private static void stopHunting(Player player)
	{
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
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

	// ---------- Самопроверка ----------

	/** NEWYEAR ({@code HuntersSelfTest}, для разработки): праздник за две с половиной минуты вокруг охотника, который играет живого. */
	void selfTest(List<Player> world)
	{
		Player live = null;
		for (Player player : world)
		{
			if (!busy(player) && !player.isInCombat() && (player.getInstanceId() == 0) && ((live == null) || (player.getLevel() > live.getLevel())))
			{
				live = player;
			}
		}
		if (live == null)
		{
			LOGGER.warning("PhantomNewYear: SelfTest NEWYEAR: no free hunter, WRONG.");
			return;
		}
		_guests.clear();
		_arrived = _greetings = _salutes = _returned = _shouts = 0;
		_testLive = live.getObjectId();
		_testFrom = System.currentTimeMillis();
		LOGGER.info("PhantomNewYear: SelfTest NEWYEAR: " + live.getName() + " plays the live one at " + live.getX() + ", " + live.getY() + ", " + live.getZ() + ".");
	}

	private void testDone()
	{
		final boolean ok = (_arrived >= 3) && (_greetings >= 3) && (_salutes > 0) && (_returned >= 3) && _guests.isEmpty();
		LOGGER.info("PhantomNewYear: SelfTest NEWYEAR: done, " + (ok ? "OK" : "WRONG") + ": came " + _arrived + ", greeted " + _greetings + ", salutes " + _salutes + ", shouts " + _shouts + ", went back " + _returned + ", still guests " + _guests.size() + ".");
		_testFrom = 0;
		_testLive = 0;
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
