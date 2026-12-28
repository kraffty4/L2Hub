// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Dialog;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Gift;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Later;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Place;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Stall;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * L2Hub, High Five: настоящие квесты охотников (ключ {@code HunterRealQuests}, docs/PHANTOMS.md, раздел 4.252).<br>
 * Квест — попутное дело города, а не отдельная жизнь: пришёл в деревню, дошёл ногами до NPC, прочёл диалог, поговорил теми же ссылками, что игрок, пошёл к следующему. Остальное — охота,
 * отдых, пати, стратег — как было. Что за квесты и какой в них порядок — {@code data/L2HubHunterQuests.xml}, правила — {@link PhantomRealQuestModel}, разговор — {@link PhantomQuestTalk}.<br>
 * С мобами — та же охота, только на месте, где они стоят: выбирает его {@code PhantomHunterManager.questSpot} из {@link #places}, а бьёт он кого обычно. Полную пачку повторяемого несёт сразу, если за новой всё равно туда же или NPC ближе города; остальное сдаёт, когда и так пришёл в город.
 */
public final class PhantomRealQuests
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRealQuests.class.getName());
	private static final String TAG = "PhantomRealQuests: ";
	private static final String FILE = "data/L2HubHunterQuests.xml";
	/** Квест, который он взял сам: бросать можно только свой. */
	private static final String VAR_QUEST = "L2HubRealQuest";
	private static final String VAR_LATER = "L2HubRealQuestLater";
	private static final String VAR_PAID = "L2HubRealQuestPaid";
	/** Вещь, купленная для квеста: не товар и не хлам, пока он её не отдал. */
	private static final String VAR_ITEM = "L2HubRealQuestItem";
	/** Отложенные с трофеями или пройденным путём, номерами через запятую: в журнале они остаются, а он берётся за другое. */
	private static final String VAR_ASIDE = "L2HubRealQuestAside";
	/** Старше — берётся только за квест ради пета, а потом ни за какой. Начатое доводит в любом возрасте. */
	private static final int TOP_LEVEL = 20;
	private static final int OLD = 33;
	/** Перерос начатый разговор на столько — забыть. С охотой — когда перерос её места. */
	private static final int FORGET = 8;
	/** Дальше ногами по деревне не пойдёт. Тот же предел у генератора. */
	private static final int LEG = 11000;
	/** То же до NPC уже взятого квеста. Свиток ставит на случайную точку деревни: у камаэлей до Perwan от них от 10089 до 11972, и половина бросков была «в другом краю». */
	private static final int REACH = LEG + 1500;
	/** Встал на своё место у NPC. */
	private static final int AT = 50;
	/** Ближе этого runRoute ведёт уже прямо к месту. */
	private static final int LAST = 150;
	/** В столько заходов подряд NPC квеста не в этом краю — пешка сюда переехала: квест бросает. */
	private static final int FAR = 3;
	/** Столько раз искал место под охоту — его нет. */
	private static final int HOMELESS = 3;
	/** Столько стратег держит его там, куда послал, а не где квест. */
	private static final long ORDER = 3600000;
	/** Столько раз застревал по дороге к одному NPC — на сегодня хватит. */
	private static final int TRIES = 3;
	/** Стольким у одного NPC не тесно; остальные подождут рядом. */
	private static final int AT_NPC = 3;
	private static final long QUEUE_WAIT = 60000;
	/** Стольким сразу на один квест из разговоров, а с охотой — по стольку на каждое её место. */
	private static final int ON_QUEST = 8;
	private static final int ON_PLACE = 2;
	/** Разговоров за один такт охотников: каждый сдвиг квеста — запись в базу. */
	private static final int TALKS = 8;
	private static final long TICK = 2000;
	/** Дел сейчас нет или мешает временное: когда смотреть снова. */
	private static final long LOOK = 60000;
	private static final long PAUSE = 600000;
	/** Дольше не показывался — занят другим: места на квесте и у NPC не держит. */
	private static final long AWAY = 30000;
	/** Кто бьёт его ближе этого — от того отбивается. */
	private static final int FOE = 600;
	/** Про квест вслух: один — не чаще раза в час, и не хором. */
	private static final long SAY = 3600000;
	private static final long CHORUS = 60000;
	private static final String[] TAKES =
	{
		"взял %s, погнали",
		"опять бегать по деревне... %s",
		"кто делал %s? там долго?"
	};
	private static final String[] HUNTS =
	{
		"на %s осталось собрать %s",
		"%s, осталось %s. туго падает",
		"добью %s, ещё %s, и в город"
	};
	private static final String[] ENDS =
	{
		"всё, %s сдал",
		"%s сдал, награда так себе",
		"наконец-то закрыл %s"
	};

	/** Чем занят пешка с квестом. */
	private static final class Walk
	{
		int quest;
		int npc;
		/** Дорогу ищет свой поток: в плохом случае это полсекунды. */
		CompletableFuture<List<Location>> search;
		/** Место у NPC, откуда он будет говорить; {@code null} — дороги ещё нет. */
		Location stand;
		/** Которое по счёту место у этого NPC его. */
		int place = -1;
		int tries;
		/** К этому NPC уже возвращался в деревню свитком. */
		boolean scroll;
		/** Его очередь у NPC: подходит или уже говорит. */
		boolean turn;
		boolean fights;
		long queueSince;
		long lookAt;
		/** Когда с охоты снова смотреть, не ждёт ли деревня. Отдельно от {@link #lookAt}: отказ на охоте не должен закрывать квесты в городе. */
		long tripAt;
		long seenAt;
		/** Когда снова искать место под квест. */
		long moveAt;
		/** За полной пачкой этого повторяемого в город уже ходил: второй раз ради неё не идёт. */
		int brought;
		/** До этого срока он там, куда послал стратег. */
		long orderUntil;
		int homeless;
		int far;
		/** Последняя команда к своему месту отдана. */
		boolean last;
		long saidAt;
		/** С кем уже говорил впустую на этом месте квеста. */
		final Set<Integer> asked = new HashSet<>();
		final PhantomQuestTalk.Visit visit = new PhantomQuestTalk.Visit();
		final Stall stall = new Stall();
	}

	private static final Map<Integer, Walk> WALKS = new ConcurrentHashMap<>();

	/**
	 * Что пешкам по силам в этом мире.
	 * @param spots по каким спотам считано: перечитали их — считать заново
	 * @param hunts места охоты по шагам квеста; у разговоров записи нет
	 * @param tickets билеты, за которые дают {@code pets}
	 */
	private record Index(List<HuntSpot> spots, Map<Integer, PhantomRealQuestModel.Quest> quests, Map<Integer, List<Set<HuntSpot>>> hunts, Set<Integer> tickets, Set<Integer> pets)
	{
	}

	private static volatile Index _index;
	/** Для каких данных дороги уже проверены или проверяются. */
	private static volatile Index _paved;
	/** У скольких не нашлось дороги к NPC квеста и из деревни. Трое — значит, её нет: остальным такой не предлагать, пока сервер работает. */
	private static final Map<Integer, Integer> NO_ROAD = new ConcurrentHashMap<>();
	/** Квесты, у которых дороги до всех NPC уже пройдены: остальные не предлагать. Проверка идёт сама по себе после загрузки, полминуты. */
	private static final Set<Integer> PAVED = ConcurrentHashMap.newKeySet();
	private static final int NO_ROAD_LIMIT = 3;
	private static long _window;
	private static long _said;
	private static int _talks;
	/** Дороги ищутся в две очереди, в порядке просьб: иначе хвост обхода ждал бы своей минутами. */
	private static final CompletableFuture<?>[] LANES =
	{
		CompletableFuture.completedFuture(null),
		CompletableFuture.completedFuture(null)
	};
	private static int _lane;

	private PhantomRealQuests()
	{
	}

	private static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_REAL_QUESTS;
	}

	// ---------- Данные ----------

	private static Map<Integer, PhantomRealQuestModel.Quest> quests()
	{
		return index().quests();
	}

	private static Index index()
	{
		final List<HuntSpot> spots = HuntSpotData.getInstance().getSpots();
		Index index = _index;
		if ((index == null) || (index.spots() != spots))
		{
			synchronized (PhantomRealQuests.class)
			{
				index = _index;
				if ((index == null) || (index.spots() != spots))
				{
					index = load(spots);
					_index = index;
				}
			}
		}
		// Данные нужны и при выключенном ключе (по ним берегут билеты и петов), а дороги — нет. Ключ включают и на ходу.
		if (enabled() && (_paved != index))
		{
			synchronized (PhantomRealQuests.class)
			{
				if (_paved != index)
				{
					_paved = index;
					final List<PhantomRealQuestModel.Quest> open = List.copyOf(index.quests().values());
					ThreadPool.execute(() -> pave(open));
				}
			}
		}
		return index;
	}

	/** Только то, что пешке по силам в этом мире: сценарий загружен, NPC стоят, на каждую охоту есть место. */
	private static Index load(List<HuntSpot> known)
	{
		final Map<Integer, PhantomRealQuestModel.Quest> ready = new TreeMap<>();
		final Map<Integer, List<Set<HuntSpot>>> hunts = new TreeMap<>();
		try
		{
			final Map<Place, HuntSpot> spots = new LinkedHashMap<>();
			known.forEach(spot -> spots.put(new Place(spot.name, spot.min, spot.max, spot.entry.getX(), spot.entry.getY(), spot.entry.getZ(), spot.radius, PhantomReturnTown.locId(spot.entry.getX(), spot.entry.getY(), spot.entry.getZ())), spot));
			final List<Place> places = List.copyOf(spots.keySet());
			final Map<Integer, List<Point>> spawns = new HashMap<>();
			final Set<Integer> lost = new TreeSet<>();
			final Set<Integer> homeless = new TreeSet<>();
			int talks = 0;
			for (PhantomRealQuestModel.Quest quest : PhantomRealQuestModel.read(new File(ServerConfig.DATAPACK_ROOT, FILE)).values())
			{
				if ((script(quest) == null) || quest.steps().stream().anyMatch(step -> (step.npc() > 0) && (PhantomQuestTalk.npc(step.npc()) == null)) || ((quest.gift() != null) && (PhantomQuestTalk.npc(quest.gift().shop()) == null)))
				{
					lost.add(quest.id());
				}
				else if (quest.talks())
				{
					talks++;
					ready.put(quest.id(), quest);
				}
				else
				{
					final List<Set<Place>> found = PhantomRealQuestModel.places(quest, places, mob -> spawns.computeIfAbsent(mob, PhantomRealQuests::points), PhantomRealQuests::town);
					if (found.isEmpty())
					{
						homeless.add(quest.id());
						continue;
					}
					ready.put(quest.id(), quest);
					hunts.put(quest.id(), found.stream().map(step -> step.stream().map(spots::get).collect(Collectors.toUnmodifiableSet())).toList());
				}
			}
			LOGGER.info(TAG + ready.size() + " quests, " + talks + " of them only talks; no hunting spot for " + homeless + ", no script or npc for " + lost + ".");
		}
		catch (Exception e)
		{
			LOGGER.warning(TAG + "could not read " + FILE + ": " + e);
		}
		return new Index(known, Collections.unmodifiableMap(ready), Map.copyOf(hunts), gifts(ready, Gift::ticket), gifts(ready, Gift::pet));
	}

	/**
	 * К каждому NPC квеста должна вести дорога: от прежнего NPC или хоть с одной точки, куда свиток ставит в его деревне. Нет её — квест не предлагать вовсе, а не ждать, пока об стену стукнутся трое.
	 */
	private static void pave(List<PhantomRealQuestModel.Quest> quests)
	{
		final long since = System.nanoTime();
		final Set<Integer> walled = new TreeSet<>();
		for (PhantomRealQuestModel.Quest quest : quests)
		{
			Npc before = null;
			boolean open = true;
			for (PhantomRealQuestModel.Step step : quest.steps())
			{
				final Npc npc = step.npc() == 0 ? null : PhantomQuestTalk.npc(step.npc());
				open &= (npc == null) || reached(before, npc);
				before = npc; // после охоты — снова из деревни
			}
			if (open)
			{
				PAVED.add(quest.id());
			}
			else
			{
				PAVED.remove(quest.id());
				walled.add(quest.id());
			}
		}
		LOGGER.info(TAG + "roads checked in " + ((System.nanoTime() - since) / 1000000) + " ms" + (walled.isEmpty() ? "." : ", no way to the npc of " + walled + "."));
	}

	private static boolean reached(Npc before, Npc npc)
	{
		final List<Location> from = new ArrayList<>();
		if ((before != null) && (before != npc))
		{
			from.add(spot(before));
		}
		PhantomReturnTown.square(npc).stream().filter(town -> away(npc, town) <= REACH).forEach(from::add);
		// До деревни далеко: оттуда к нему и не ходят, судить не по чему.
		return from.isEmpty() || (before == npc) || from.stream().anyMatch(at -> PhantomQuestRoad.find(GeoEngine.getInstance(), at, spot(npc), 0, 0, List.of()) != null);
	}

	private static Set<Integer> gifts(Map<Integer, PhantomRealQuestModel.Quest> quests, Function<Gift, Integer> what)
	{
		return quests.values().stream().map(PhantomRealQuestModel.Quest::gift).filter(Objects::nonNull).map(what).collect(Collectors.toUnmodifiableSet());
	}

	/** В каком городе живёт NPC. */
	private static int town(int id)
	{
		final Npc npc = PhantomQuestTalk.npc(id);
		return PhantomReturnTown.locId(npc.getX(), npc.getY(), npc.getZ());
	}

	private static List<Point> points(int mob)
	{
		final List<Point> points = new ArrayList<>();
		for (Spawn spawn : List.copyOf(SpawnTable.getInstance().getSpawns(mob)))
		{
			if (spawn.getX() != 0)
			{
				points.add(new Point(spawn.getX(), spawn.getY(), spawn.getZ()));
			}
		}
		return points;
	}

	private static Quest script(PhantomRealQuestModel.Quest quest)
	{
		return ScriptManager.getInstance().getScript(quest.script());
	}

	// ---------- Герой хозяина под ИИ (разделы 4.250 и 4.252) ----------

	/** Столько квестов в журнале хозяина — новых от себя не добавлять. */
	private static final int JOURNAL = 20;
	/** Не вышло — за этот квест героя снова через столько. */
	private static final long GUEST_LATER = 3600000;

	/** Что ИИ делает с журналом хозяина. Живёт один сеанс и только в памяти: в переменные героя не пишется ни строки, из журнала ничего не бросается. */
	private static final class Guide
	{
		final ReentrantLock session;
		int quest;
		long chooseAt;
		/** Где выбирал: набранная пачка в поле ждёт, а в городе — первое дело. */
		boolean inTown;
		final Map<Integer, Long> until = new HashMap<>();
		final Map<Integer, Deed> deeds = new LinkedHashMap<>();

		Guide(ReentrantLock session)
		{
			this.session = session;
		}
	}

	/** Строка отчёта: что стало с квестом, пока хозяина не было. */
	private static final class Deed
	{
		final PhantomRealQuestModel.Quest quest;
		final String before;
		int talks;
		boolean taken;
		/** Сколько раз сдал насовсем; повторяемый после этого берут снова. */
		int turned;
		boolean again;
		long adena;
		long exp;
		final Map<Integer, Long> items = new TreeMap<>();
		/** Чего без хозяина не решить; пусто — ничего. */
		String waits = "";

		Deed(PhantomRealQuestModel.Quest quest, String before)
		{
			this.quest = quest;
			this.before = before;
		}
	}

	private static final Map<Integer, Guide> GUIDES = new ConcurrentHashMap<>();

	private static String text(String ru, String en)
	{
		return PhantomSpeech.en() ? en : ru;
	}

	private static Guide guide(Player player)
	{
		final ReentrantLock session = PhantomGuests.lock(player);
		return GUIDES.compute(player.getObjectId(), (id, old) -> (old != null) && (old.session == session) ? old : new Guide(session));
	}

	private static Deed deed(Player player, Guide guide, PhantomRealQuestModel.Quest quest)
	{
		return guide.deeds.computeIfAbsent(quest.id(), id -> new Deed(quest, progress(player, quest)));
	}

	/**
	 * Каким квестом героя заняться сейчас: из начатых хозяином — тем, что понятен с того места, где он остановился, и по силам здесь. Решать за хозяина нечего: дошло до выбора, чужих денег или его вещи —
	 * квест ждёт хозяина.
	 */
	private static void lead(Player player, long now)
	{
		if (!PhantomGuests.is(player))
		{
			return;
		}
		final Guide guide = guide(player);
		final Walk walk = WALKS.get(player.getObjectId());
		final boolean runs = taken(player) != null;
		final boolean inTown = PhantomCompat.isInTown(player);
		if ((now < guide.chooseAt) && (inTown == guide.inTown) && (runs || (guide.quest == 0)))
		{
			return;
		}
		guide.inTown = inTown;
		guide.chooseAt = now + LOOK;
		if (runs && (walk != null) && (walk.npc != 0) && (walk.npc == next(player, taken(player))))
		{
			return; // уже идёт к нужному NPC
		}
		guide.quest = 0;
		final Location town = MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
		double least = Double.MAX_VALUE;
		for (PhantomRealQuestModel.Quest quest : quests().values())
		{
			if (!started(player, quest) || (now < guide.until.getOrDefault(quest.id(), 0L)))
			{
				continue;
			}
			final int index = step(player, quest);
			final int talk = talkStep(player, quest, index);
			final Npc npc = talk < 0 ? null : PhantomQuestTalk.npc(quest.steps().get(talk).npc());
			String stop = "";
			double far = Double.MAX_VALUE;
			if (index < 0)
			{
				waits(player, deed(player, guide, quest), text("не понял, на чём ты остановился", "could not tell where you left off"), false);
				continue;
			}
			if (talk >= 0)
			{
				// К NPC герой ходит из города: сколько до него отсюда, важно, только когда он уже там.
				far = npc == null ? Double.MAX_VALUE : inTown ? Math.min(away(npc, spot(player)), away(npc, town)) : away(npc, town);
				stop = npc == null ? "" : stop(player, quest, talk, npc);
			}
			else
			{
				final Npc end = PhantomQuestTalk.npc(PhantomRealQuestModel.turnIn(quest, index));
				far = hunts(quest).get(index).stream().filter(spot -> PhantomHunterManager.questSuits(player, spot)).mapToDouble(spot -> player.calculateDistance2D(spot.entry)).min().orElse(Double.MAX_VALUE);
				stop = remote(player, end) ? end.getName() + text(" стоит далеко от города, сдать сможешь только сам", " is far from any town, only you can turn it in") : "";
			}
			final boolean tell = !stop.isEmpty();
			if (!tell && (talk < 0) && (far == Double.MAX_VALUE))
			{
				stop = text("мобы не по уровню", "the monsters are not for this level");
			}
			else if (!tell && (npc != null) && (far > REACH))
			{
				stop = npc.getName() + text(" далеко отсюда", " is far from here");
			}
			final Deed deed = guide.deeds.get(quest.id());
			if (!stop.isEmpty() || ((deed != null) && !deed.waits.isEmpty()))
			{
				waits(player, deed(player, guide, quest), stop, tell);
			}
			if (!stop.isEmpty() || (far == Double.MAX_VALUE))
			{
				continue;
			}
			// Как у пешки: разговор, одноразовый с охотой, повторяемый. Набранная пачка повторяемого ждёт города и охоте по другим не мешает.
			final int rank = talk >= 0 ? quest.once() || inTown ? 0 : 3 : quest.once() ? 1 : 2;
			final double worth = (rank * 1.0e6) + far;
			if (worth < least)
			{
				least = worth;
				guide.quest = quest.id();
			}
		}
		if (guide.quest != 0)
		{
			deed(player, guide, quests().get(guide.quest));
		}
	}

	/** @return каким разговором его шаг кончается сейчас; −1 — сперва охота. Переросшее место отпускает и с неполной пачкой. */
	private static int talkStep(Player player, PhantomRealQuestModel.Quest quest, int step)
	{
		return step < 0 ? -1 : quest.steps().get(step).npc() > 0 ? step : leftovers(player, quest, step) ? PhantomRealQuestModel.turnStep(quest, step) : -1;
	}

	/** Стоит в глуши: из своего города до него пешком не ходят. */
	private static boolean remote(Player player, Npc npc)
	{
		return (npc != null) && (away(npc, PhantomReturnTown.landing(player, npc)) > REACH);
	}

	private static double away(Npc npc, Location from)
	{
		return Math.hypot(npc.getX() - from.getX(), npc.getY() - from.getY());
	}

	/** @return почему этот разговор — только за хозяином; пусто — можно и без него */
	private static String stop(Player player, PhantomRealQuestModel.Quest quest, int index, Npc npc)
	{
		final PhantomRealQuestModel.Step step = quest.steps().get(index);
		if (step.gives() > 0)
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(step.gives());
			return npc.getName() + text(" заберёт твою вещь: ", " takes an item of yours: ") + (item == null ? step.gives() : item.getName());
		}
		if (step.pays() > PhantomGuests.purse(player))
		{
			return npc.getName() + text(" просит аден: ", " asks for adena: ") + step.pays();
		}
		// Не «здесь есть выбор», а «не доказано, что его нет»: награда, ветка, другой NPC, лишний предмет в сумке.
		return PhantomRealQuestModel.proven(quest, index, at(player, quest)) ? "" : text("к ", "") + npc.getName() + text(" сходи сам: там можно решить по-разному", " is yours to see: there is more than one way to go");
	}

	/** Запомнить для отчёта, а если дело за хозяином — сказать ему сразу, один раз. */
	private static void waits(Player player, Deed deed, String why, boolean tell)
	{
		if (!deed.waits.equals(why))
		{
			deed.waits = why;
			if (tell && !why.isEmpty() && PhantomGuests.watched(player))
			{
				player.sendMessage(text("Квест ", "Quest ") + deed.quest.name() + ": " + why + ".");
			}
		}
	}

	/** Новый квест герою: из данных, без выбора, без чужих денег и вещей, до 20-го, не тесня журнал. Повторяемый — один. */
	private static boolean plain(Player player, PhantomRealQuestModel.Quest quest)
	{
		return (quest.gift() == null) && quest.steps().stream().noneMatch(step -> (step.npc() > 0) && (!step.clear() || (step.pays() > 0) || (step.gives() > 0) || remote(player, PhantomQuestTalk.npc(step.npc())))) && (quest.once() || quests().values().stream().noneMatch(other -> !other.once() && started(player, other)));
	}

	private static boolean started(Player player, PhantomRealQuestModel.Quest quest)
	{
		final QuestState state = player.getQuestState(quest.script());
		return (state != null) && state.isStarted();
	}

	/** Сдвиг квеста героя — в отчёт. */
	private static void noted(Player player, PhantomRealQuestModel.Quest quest, boolean started, long adena, long exp, Map<Integer, Long> bag)
	{
		final Guide guide = guide(player);
		final Deed deed = deed(player, guide, quest);
		deed.talks++;
		final boolean runs = started(player, quest);
		if (!started && runs)
		{
			deed.again = deed.turned > 0;
			deed.taken |= !deed.again;
		}
		else if (started && !runs)
		{
			deed.turned++;
			deed.again = false;
		}
		deed.adena += player.getAdena() - adena;
		deed.exp += player.getExp() - exp;
		final Set<Integer> own = Arrays.stream(own(quest)).boxed().collect(Collectors.toSet());
		bag(player).forEach((id, count) ->
		{
			final long gained = count - bag.getOrDefault(id, 0L);
			if ((id != Inventory.ADENA_ID) && (gained > 0) && !own.contains(id))
			{
				deed.items.merge(id, gained, Long::sum);
			}
		});
		guide.quest = runs ? quest.id() : 0;
		guide.chooseAt = 0;
	}

	private static Map<Integer, Long> bag(Player player)
	{
		final Map<Integer, Long> bag = new HashMap<>();
		player.getInventory().getItems().forEach(item -> bag.merge(item.getId(), item.getCount(), Long::sum));
		return bag;
	}

	/**
	 * @param spot где он качается; {@code null} — в деревне
	 * @return дело героя словами для хозяина; пусто — квестом он сейчас не занят
	 */
	static String doing(Player player, HuntSpot spot)
	{
		final PhantomRealQuestModel.Quest quest = unfit(player) ? null : taken(player);
		final int index = quest == null ? -1 : step(player, quest);
		final boolean full = (index >= 0) && (spot != null) && (quest.steps().get(index).npc() > 0);
		if ((index < 0) || ((spot != null) && !hunts(quest).stream().anyMatch(places -> places.contains(spot))))
		{
			return "";
		}
		final Walk walk = WALKS.get(player.getObjectId());
		final Npc npc = (spot != null) || (walk == null) || (walk.npc == 0) ? null : PhantomQuestTalk.npc(walk.npc);
		final String progress = progress(player, quest);
		return text("Делаю квест ", "On the quest ") + quest.name() + (full ? text(": набрал, сдам, когда буду в городе", ": collected, will turn it in when in town") : npc != null ? text(", иду к ", ", going to ") + npc.getName() : progress.isEmpty() ? "" : ": " + progress.replace("/", text(" из ", " of "))) + ".";
	}

	/** Хозяин вернулся: дорога, очередь и поиск забыты. Квест и вещи — как после последнего разговора, он идёт целиком под замком сеанса. */
	static void released(Player player)
	{
		WALKS.remove(player.getObjectId());
		final Guide guide = GUIDES.get(player.getObjectId());
		if (guide != null)
		{
			guide.quest = 0;
		}
	}

	/** @return за этот сеанс сдвинулся хоть один квест: хозяину есть что рассказать и через минуту */
	static boolean moved(Player player, ReentrantLock session)
	{
		final Guide guide = GUIDES.get(player.getObjectId());
		return (guide != null) && (guide.session == session) && guide.deeds.values().stream().anyMatch(deed -> deed.talks > 0);
	}

	/** Отчёт хозяину, строкой на квест. Второй раз не повторяется, а оставшийся от оборванного сеанса к новому не относится. */
	static List<String> report(Player player, ReentrantLock session)
	{
		final Guide guide = GUIDES.remove(player.getObjectId());
		final List<String> lines = new ArrayList<>();
		for (Deed deed : (guide == null) || (guide.session != session) ? List.<Deed> of() : guide.deeds.values())
		{
			final StringBuilder line = new StringBuilder();
			final boolean open = started(player, deed.quest);
			final String now = open ? progress(player, deed.quest) : "";
			line.append(deed.turned > 0 ? (deed.taken ? text("взял и сдал", "taken and turned in") : text("сдал", "turned in")) + (deed.turned > 1 ? text(", раз: ", ", times: ") + deed.turned : "") : deed.taken ? text("взял новый", "taken") : "");
			line.append(open && deed.again ? text(", взял снова", ", taken again") : "");
			if (!now.equals(deed.before) && !now.isEmpty())
			{
				line.append(line.isEmpty() ? "" : ", ").append(deed.before.isEmpty() || deed.again ? now : deed.before + " → " + now);
			}
			else if (open && line.isEmpty() && (deed.talks > 0))
			{
				line.append(text("продвинулся, разговоров: ", "moved on, talks: ")).append(deed.talks);
			}
			line.append(deed.adena > 0 ? ", +" + deed.adena + text(" аден", " adena") : deed.adena < 0 ? ", " + deed.adena + text(" аден", " adena") : "").append(deed.exp > 0 ? ", +" + deed.exp + text(" опыта", " exp") : "");
			deed.items.forEach((id, count) ->
			{
				final ItemTemplate item = ItemData.getInstance().getTemplate(id);
				line.append(", ").append(item == null ? String.valueOf(id) : item.getName()).append(count > 1 ? " x" + count : "");
			});
			if (open && !deed.waits.isEmpty())
			{
				line.append(line.isEmpty() ? "" : "; ").append(deed.waits);
			}
			if (!line.isEmpty())
			{
				lines.add(deed.quest.name() + ": " + line);
			}
		}
		return lines;
	}

	// ---------- Что у пешки ----------

	/** Вошёл в мир: что уже взято и сдано, известно только базе. Нужно всем, кто водит его по квестам. */
	static void entered(Player player)
	{
		WALKS.remove(player.getObjectId());
		if (PhantomHuntersConfig.HUNTER_REAL_QUESTS || PhantomHuntersConfig.HUNTER_PROFESSION_QUESTS || PhantomHuntersConfig.HUNTER_QUEST_TOGETHER)
		{
			PhantomQuestStates.entered(player);
		}
	}

	/** @return ступень квестов-симуляции, за которую ему уже заплатил настоящий или вот-вот заплатит начатый; 0 — ни за какую */
	static int paid(Player player)
	{
		if (!enabled())
		{
			return 0;
		}
		final int paid = player.getVariables().getInt(VAR_PAID, 0);
		return taken(player) == null ? paid : Math.max(paid, PhantomRealQuestModel.paidStep(player.getLevel(), PhantomHuntersConfig.HUNTER_QUEST_LEVELS));
	}

	private static int baseClass(Player player)
	{
		PlayerClass job = player.getPlayerClass();
		while (job.getParent() != null)
		{
			job = job.getParent();
		}
		return job.getId();
	}

	/** @return квест, который он взял сам и ещё не сдал; {@code null} — нет такого */
	private static PhantomRealQuestModel.Quest taken(Player player)
	{
		final Guide guide = PhantomGuests.is(player) ? GUIDES.get(player.getObjectId()) : null;
		final int id = guide != null ? guide.quest : PhantomGuests.is(player) ? 0 : player.getVariables().getInt(VAR_QUEST, 0);
		final PhantomRealQuestModel.Quest quest = id == 0 ? null : quests().get(id);
		final QuestState state = quest == null ? null : player.getQuestState(quest.script());
		return (state != null) && state.isStarted() ? quest : null;
	}

	/** @return чем он занят, для окон и лаунчера: «Orc Hunting 7/10», «Letters of Love»; пусто — настоящего квеста нет */
	static String note(Player player)
	{
		final PhantomRealQuestModel.Quest quest = enabled() ? taken(player) : null;
		if (quest == null)
		{
			return "";
		}
		final String progress = progress(player, quest);
		return progress.isEmpty() ? quest.name() : quest.name() + " " + progress;
	}

	/** @return «7/10»; пусто — на этом шаге считать нечего */
	private static String progress(Player player, PhantomRealQuestModel.Quest quest)
	{
		final int step = step(player, quest);
		// Набрал и несёт — счёт показывает прошлая охота.
		final int hunt = (step > 0) && (quest.steps().get(step).count() == 0) ? step - 1 : step;
		final int need = hunt < 0 ? 0 : quest.steps().get(hunt).count();
		// Сценарий кладёт трофеи и сверх пачки: их примут, а счёт «37 из 10» только сбивает.
		return need == 0 ? "" : Math.min(need, held(player, quest.steps().get(hunt))) + "/" + need;
	}

	private static long held(Player player, PhantomRealQuestModel.Step hunt)
	{
		return hunt.items().stream().mapToLong(id -> player.getInventory().getInventoryItemCount(id, -1)).sum();
	}

	/** Взял квест, которого в данных сейчас нет. */
	private static boolean lost(Player player)
	{
		final int id = player.getVariables().getInt(VAR_QUEST, 0);
		return (id != 0) && !quests().containsKey(id);
	}

	/** Отложен: у пешки — до завтра и в базе, у героя — на час и только на этот сеанс. */
	private static boolean waits(Player player, PhantomRealQuestModel.Quest quest, long now)
	{
		return PhantomGuests.is(player) ? now < guide(player).until.getOrDefault(quest.id(), 0L) : later(player).waits(quest.id(), now);
	}

	private static Later later(Player player)
	{
		return new Later(player.getVariables().getString(VAR_LATER, ""));
	}

	/** @return ему сейчас не до квестов или нельзя */
	private static boolean unfit(Player player)
	{
		return !enabled() || (PhantomGuests.is(player) ? !PhantomHuntersConfig.HUNTER_PILOT_QUESTS : (player.getLevel() > OLD) && (player.getVariables().getInt(VAR_QUEST, 0) == 0) && index().tickets().stream().noneMatch(id -> has(player, id))) || player.isInParty() || player.isDead() || player.isSubClassActive() || PhantomQuestStates.broken(player);
	}

	private static Location spot(Npc npc)
	{
		return new Location(npc.getX(), npc.getY(), npc.getZ());
	}

	/**
	 * Что взять: сперва разговоры, потом одноразовые с охотой, потом повторяемые; из равных — где ближе NPC.
	 * @param trip ради этого он пойдёт в город: повторяемый того не стоит
	 * @return {@code null} — нечего
	 */
	private static PhantomRealQuestModel.Quest offer(Player player, Location from, boolean trip, long now)
	{
		// Отметка есть, а квеста в данных сейчас нет: он вернётся вместе с ними, и новый её не затрёт.
		final boolean guest = PhantomGuests.is(player);
		// Новое герою — только раз уж он в городе, и пока в журнале хозяина просторно.
		if (guest ? trip || !PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS || (player.getAllActiveQuests().size() >= JOURNAL) : !PhantomRealQuestModel.likes(player.getName()) || lost(player))
		{
			return null;
		}
		final int job = baseClass(player);
		PhantomRealQuestModel.Quest best = null;
		double least = Double.MAX_VALUE;
		for (PhantomRealQuestModel.Quest quest : quests().values())
		{
			final int rank = quest.talks() ? 0 : quest.once() ? 1 : 2;
			if ((trip && (rank == 2)) || !PAVED.contains(quest.id()) || (NO_ROAD.getOrDefault(quest.id(), 0) >= NO_ROAD_LIMIT) || !quest.suits(player.getLevel(), job) || (quest.gift() == null ? player.getLevel() > TOP_LEVEL : guest || !wantsPet(player, quest.gift())) || (guest && !plain(player, quest)))
			{
				continue;
			}
			final QuestState state = player.getQuestState(quest.script());
			final Npc npc = (state != null) && !state.isCreated() ? null : PhantomQuestTalk.npc(quest.start());
			final double distance = npc == null ? LEG : Math.hypot(npc.getX() - from.getX(), npc.getY() - from.getY());
			final double worth = (rank * LEG) + distance;
			if ((distance >= LEG) || (worth >= least) || !within(player, quest) || crowded(quest, player, now))
			{
				continue;
			}
			// Свободно ли там, где стоят его мобы, — последним: это обход всех охотников.
			if (!waits(player, quest, now) && (quest.talks() || PhantomHunterManager.getInstance().questOpen(player, first(quest), now)))
			{
				best = quest;
				least = worth;
			}
		}
		return best;
	}

	/** Первая охота квеста ему по силам. */
	private static boolean within(Player player, PhantomRealQuestModel.Quest quest)
	{
		return quest.talks() || first(quest).stream().anyMatch(spot -> suits(player, spot));
	}

	/** По силам и не перерос. После смертей {@code questSuits} меряет уровнем пониже, а «перерос» — настоящим: без обоих сразу квест брался бы и тут же бросался по кругу. */
	private static boolean suits(Player player, HuntSpot spot)
	{
		return (player.getLevel() <= (spot.max + 3)) && PhantomHunterManager.questSuits(player, spot);
	}

	/** Места первой охоты. */
	private static Set<HuntSpot> first(PhantomRealQuestModel.Quest quest)
	{
		return hunts(quest).stream().filter(places -> !places.isEmpty()).findFirst().orElse(Set.of());
	}

	// ---------- Квест ради пета (ключ HunterPetQuests) ----------

	private static boolean has(Player player, int itemId)
	{
		return player.getInventory().getItemByItemId(itemId) != null;
	}

	/** Эту вещь квест заберёт не глядя: сценарий берёт первую с таким номером. Своё оружие, заточенное и чужое со склада клана — не отдаёт. */
	private static boolean owns(Player player, int itemId)
	{
		return player.getInventory().getAllItemsByItemId(itemId).stream().anyMatch(item -> item.isEquipped() || (item.getEnchantLevel() > 0) || item.isAugmented() || PhantomClanStock.isLoan(player, item));
	}

	/** Этот пет — ему: магу, лекарю и шаману — птичка, остальным — бычок, как решит и вызов ({@link PhantomPets}). Дудочки ещё нет, а место пета не займёт слуга следующей профессии. */
	private static boolean serves(Player player, Gift gift)
	{
		return PhantomHuntersConfig.HUNTER_PET_QUESTS && PhantomPets.babies() && (gift.mage() == player.isMageClass()) && !PhantomPets.owned(player) && !PhantomPets.servitorAhead(PhantomData.getInstance().getTemplate(player.getName()));
	}

	/** Пора за петом: оружие своё — по грейду, а на вещь для квеста хватает сверх всего, на что он копит. */
	private static boolean wantsPet(Player player, Gift gift)
	{
		return serves(player, gift) && !owns(player, gift.needs()) && armed(player) && (has(player, gift.needs()) || (PhantomHunterOutfit.spareAdena(player) >= HunterShopPrices.buyPrice(gift.needs())));
	}

	/** Идёт за птичкой или бычком: квест взят, билет на руках, или уровень подошёл и он на это копит. Волка и хетчлинга ({@code HunterPets}) ему не покупать: место пета одно. */
	static boolean awaitsPet(Player player)
	{
		if (!enabled() || PhantomGuests.is(player))
		{
			return false;
		}
		final PhantomRealQuestModel.Quest own = taken(player);
		for (PhantomRealQuestModel.Quest quest : quests().values())
		{
			if ((quest.gift() != null) && ((quest == own) || has(player, quest.gift().ticket())
				|| (PhantomRealQuestModel.likes(player.getName()) && quest.suits(player.getLevel(), baseClass(player)) && serves(player, quest.gift()) && !waits(player, quest, System.currentTimeMillis()))))
			{
				return true;
			}
		}
		return false;
	}

	/** Оружие в руках — по его грейду: на своё копят раньше, чем на пета. */
	private static boolean armed(Player player)
	{
		return PhantomHunterOutfit.wornGrade(player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND)) >= PhantomCompat.expertiseLevel(player);
	}

	/** @return квест, билет за который у него на руках; {@code null} — такого нет */
	private static PhantomRealQuestModel.Quest ticket(Player player, long now)
	{
		for (PhantomRealQuestModel.Quest quest : (player.getLevel() <= TOP_LEVEL) || PhantomGuests.is(player) ? List.<PhantomRealQuestModel.Quest> of() : quests().values())
		{
			if ((quest.gift() != null) && has(player, quest.gift().ticket()) && !waits(player, quest, now))
			{
				return quest;
			}
		}
		return null;
	}

	/** @return билет, пет или купленное для квеста: не хлам и не товар, и при выключенных ключах тоже — второй раз такого не получить */
	static boolean keeps(Player player, Item item)
	{
		return index().pets().contains(item.getId()) || index().tickets().contains(item.getId()) || (item.getObjectId() == player.getVariables().getInt(VAR_ITEM, 0));
	}

	/** @return к кому сейчас не за разговором: обменять билет или купить, что квест попросит; 0 — такого дела нет */
	private static int errand(Player player, PhantomRealQuestModel.Quest quest)
	{
		final Gift gift = quest.gift();
		// Хозяину не покупать и не менять: билет он обменяет сам.
		if ((gift == null) || PhantomGuests.is(player))
		{
			return 0;
		}
		if (has(player, gift.ticket()))
		{
			return quest.start();
		}
		return gives(player, quest) && !has(player, gift.needs()) ? gift.shop() : 0;
	}

	/** Вещь квесту ещё не отдана: охота впереди. */
	private static boolean gives(Player player, PhantomRealQuestModel.Quest quest)
	{
		final int step = step(player, quest);
		return (step >= 0) && quest.steps().subList(0, step + 1).stream().allMatch(talk -> talk.npc() > 0);
	}

	private static void run(Player player, Walk walk, PhantomRealQuestModel.Quest quest, Npc npc, long now)
	{
		final Gift gift = quest.gift();
		approach(walk, 0);
		if (!has(player, gift.ticket()))
		{
			final long price = HunterShopPrices.buyPrice(gift.needs());
			final Item item = PhantomHunterOutfit.spareAdena(player) < price ? null : PhantomTownLedger.buy(player, npc, gift.needs(), 1, price);
			if (item == null)
			{
				postpone(player, walk, quest, "could not buy item " + gift.needs() + " for " + price, false, now);
				return;
			}
			player.getVariables().set(VAR_ITEM, item.getObjectId());
			LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ") buys item " + gift.needs() + " from " + npc.getName() + " for " + price + " adena: Q" + quest.id() + " asks for it.");
			return;
		}
		npc.onBypassFeedback(player, gift.change());
		if (!has(player, gift.pet()))
		{
			postpone(player, walk, quest, npc.getName() + " did not change the ticket", false, now);
			return;
		}
		PhantomPets.improved(player); // корм и вызов — уже на следующем такте
		PhantomCompat.store(player);
		LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ", " + player.getPlayerClass().name() + ") gets pet item " + gift.pet() + " from " + npc.getName() + " for the ticket of Q" + quest.id() + ".");
		rest(walk, now);
	}

	private static List<Set<HuntSpot>> hunts(PhantomRealQuestModel.Quest quest)
	{
		return index().hunts().getOrDefault(quest.id(), List.of());
	}

	private static boolean crowded(PhantomRealQuestModel.Quest quest, Player me, long now)
	{
		final int most = quest.talks() ? ON_QUEST : ON_PLACE * hunts(quest).stream().mapToInt(Set::size).filter(size -> size > 0).min().orElse(0);
		return count(me, now, walk -> walk.quest == quest.id()) >= most;
	}

	private static long count(Player me, long now, Predicate<Walk> who)
	{
		return WALKS.entrySet().stream().filter(entry -> (entry.getKey() != me.getObjectId()) && ((now - entry.getValue().seenAt) <= AWAY) && who.test(entry.getValue())).count();
	}

	/** @return к кому ему сейчас; 0 — ещё охотиться, а то и состояние на дороге квеста незнакомо */
	private static int next(Player player, PhantomRealQuestModel.Quest quest)
	{
		final int step = step(player, quest);
		if (step < 0)
		{
			return 0;
		}
		final int npc = quest.steps().get(step).npc();
		return (npc == 0) && leftovers(player, quest, step) ? PhantomRealQuestModel.turnIn(quest, step) : npc;
	}

	/** Перерос место охоты, а трофеи есть: неполную пачку тоже примут, только без надбавки. */
	private static boolean leftovers(Player player, PhantomRealQuestModel.Quest quest, int step)
	{
		return !quest.once() && outgrown(player, quest, step) && (held(player, quest.steps().get(step)) > 0);
	}

	private static boolean outgrown(Player player, PhantomRealQuestModel.Quest quest, int step)
	{
		return hunts(quest).get(step).stream().allMatch(spot -> player.getLevel() > (spot.max + 3));
	}

	/** Предметы квеста. */
	private static int[] own(PhantomRealQuestModel.Quest quest)
	{
		final int[] own = script(quest).getRegisteredItemIds();
		return own == null ? new int[0] : own;
	}

	/** @return какой шаг у него сейчас; −1 — состояние на дороге квеста незнакомо */
	private static int step(Player player, PhantomRealQuestModel.Quest quest)
	{
		return !started(player, quest) ? 0 : PhantomRealQuestModel.step(quest, at(player, quest), id -> player.getInventory().getInventoryItemCount(id, -1));
	}

	/** Состояние квеста словом, как в данных. */
	private static String at(Player player, PhantomRealQuestModel.Quest quest)
	{
		final QuestState state = player.getQuestState(quest.script());
		final List<Integer> items = new ArrayList<>();
		for (int id : own(quest))
		{
			if (has(player, id))
			{
				items.add(id);
			}
		}
		return state == null ? PhantomRealQuestModel.at(0, 0, items) : PhantomRealQuestModel.at(state.getCond(), state.getMemoState(), items);
	}

	// ---------- Охота под квест ----------

	/** @return места, где стоят мобы его квеста; пусто — квеста с охотой у него нет, уже набрал или отложил */
	static List<HuntSpot> places(Player player, long now)
	{
		if (unfit(player))
		{
			return List.of();
		}
		lead(player, now);
		final PhantomRealQuestModel.Quest quest = taken(player);
		final Walk walk = WALKS.get(player.getObjectId());
		if ((quest == null) || quest.talks() || waits(player, quest, now) || ((walk != null) && (now < walk.orderUntil)))
		{
			return List.of();
		}
		final int step = step(player, quest);
		return step < 0 ? List.of() : List.copyOf(hunts(quest).get(step));
	}

	/**
	 * Такт охоты: место на квесте — за ним, и счёт, давно ли нет добычи.
	 * @param spot где он сейчас
	 * @return квесту нужно другое место: пора его искать
	 */
	static boolean hunts(Player player, HuntSpot spot, long now)
	{
		final List<HuntSpot> places = places(player, now);
		if (places.isEmpty())
		{
			// Набрал, но стоит там же: место всё ещё занято им.
			final PhantomRealQuestModel.Quest full = unfit(player) ? null : taken(player);
			final Walk walk = full == null ? null : WALKS.get(player.getObjectId());
			if ((walk != null) && hunts(full).stream().anyMatch(step -> step.contains(spot)))
			{
				walk.quest = full.id();
				walk.seenAt = now;
			}
			return false;
		}
		final PhantomRealQuestModel.Quest quest = taken(player);
		final Walk walk = WALKS.computeIfAbsent(player.getObjectId(), id -> new Walk());
		walk.quest = quest.id();
		walk.seenAt = now;
		walk.brought = 0; // снова набирает
		if (places.contains(spot))
		{
			walk.homeless = 0;
			walk.moveAt = now + PAUSE; // уйдёт не ради квеста — там сперва и побудет
			final PhantomRealQuestModel.Step step = quest.steps().get(step(player, quest));
			if ((step.count() > 0) && (held(player, step) > 0))
			{
				aloud(player, walk, HUNTS, now, quest.name(), step.count() - held(player, step));
			}
			if (walk.stall.over("hunt " + quest.id() + " " + PhantomQuestTalk.signature(player, script(quest)), Stall.HUNT, now))
			{
				postpone(player, walk, quest, (Stall.HUNT / 60000) + " min at " + spot.name + " for nothing", false, now);
			}
			return false;
		}
		if ((now < walk.moveAt) || player.isInCombat())
		{
			return false;
		}
		walk.moveAt = now + PAUSE;
		if (++walk.homeless > HOMELESS)
		{
			// Нужных мобов бьют другие: с пустой сумкой квест незачем и держать, другой возьмёт.
			walk.homeless = 0;
			final boolean empty = Arrays.stream(own(quest)).noneMatch(id -> has(player, id));
			postpone(player, walk, quest, "no free spot", false, now);
			if (empty && (quest.gift() == null))
			{
				drop(player, quest, "no free spot");
				PhantomCompat.store(player);
			}
			return false;
		}
		return true;
	}

	/** Стратег послал его на другое место: час он там, квест подождёт. */
	static void ordered(Player player, HuntSpot target, long now)
	{
		if (!places(player, now).isEmpty() && !places(player, now).contains(target))
		{
			WALKS.computeIfAbsent(player.getObjectId(), id -> new Walk()).orderUntil = now + ORDER;
		}
	}

	/**
	 * Перерос спот и уезжает: есть что сдать, а NPC — в городе, куда вернёт свиток.
	 * @return сперва туда
	 */
	static boolean parting(Player player, long now)
	{
		if (unfit(player) || player.isInCombat() || PhantomEvents.getInstance().isBusy(player) || (refusal(player) != null))
		{
			return false;
		}
		lead(player, now);
		final PhantomRealQuestModel.Quest quest = taken(player);
		final Walk walk = WALKS.get(player.getObjectId());
		// За этой пачкой в город уже ходил, и её не взяли: второй раз ради неё не идёт.
		final Npc npc = (quest == null) || waits(player, quest, now) || ((walk != null) && (walk.brought == quest.id())) ? null : PhantomQuestTalk.npc(next(player, quest));
		final Location town = npc == null ? null : MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
		return (town != null) && (Math.hypot(npc.getX() - town.getX(), npc.getY() - town.getY()) <= REACH);
	}

	/** Все места его охоты он перерос: за этим квестом сюда уже не вернётся. За пета отдано слишком много, его доводит. */
	private static boolean left(Player player, PhantomRealQuestModel.Quest quest)
	{
		return !quest.talks() && (quest.gift() == null) && gone(player, quest);
	}

	private static boolean gone(Player player, PhantomRealQuestModel.Quest quest)
	{
		return hunts(quest).stream().flatMap(Set::stream).allMatch(spot -> player.getLevel() > (spot.max + 3));
	}

	/** За пета ещё не заплачено, а уже незачем: мобов перерос, пета звать нечем или место займёт слуга. Купленную вещь ради выключенного ключа не бросает. */
	private static boolean late(Player player, PhantomRealQuestModel.Quest quest)
	{
		return (quest.gift() != null) && !PhantomGuests.is(player) && gives(player, quest) && !has(player, quest.gift().ticket()) && (gone(player, quest) || (!has(player, quest.gift().needs()) && !serves(player, quest.gift())));
	}

	// ---------- С охоты — в деревню ----------

	/**
	 * Охотится, а в деревне, куда его вернёт свиток, ждёт квест: взять новый или продолжить свой. Часто ли ходить, решает охотник.
	 */
	static boolean wantsTown(Player player, long now)
	{
		if (unfit(player) || player.isInCombat() || PhantomEvents.getInstance().isBusy(player))
		{
			return false;
		}
		final Walk walk = WALKS.computeIfAbsent(player.getObjectId(), id -> new Walk());
		if ((now < walk.lookAt) || (now < walk.tripAt))
		{
			return false;
		}
		walk.tripAt = now + LOOK;
		lead(player, now);
		final Location town = MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
		final PhantomRealQuestModel.Quest own = taken(player);
		final PhantomRealQuestModel.Quest quest = own != null ? own : offer(player, town, true, now);
		if ((quest == null) || ((own != null) && (waits(player, own, now) || !(own.once() || brings(player, walk, own, town)))) || (refusal(player) != null))
		{
			return false;
		}
		final int step = step(player, quest);
		final int id = step < 0 ? quest.start() : quest.steps().get(step).npc();
		final Npc npc = id == 0 ? null : PhantomQuestTalk.npc(id); // ещё охотится
		if ((npc == null) || (Math.hypot(npc.getX() - town.getX(), npc.getY() - town.getY()) > (own != null ? REACH : LEG)))
		{
			return false;
		}
		// В городе — сразу к делу; место на квесте держит уже отсюда, чтобы разом не пришли все.
		walk.brought = quest.id();
		walk.quest = quest.id();
		walk.lookAt = now;
		walk.seenAt = now;
		return true;
	}

	/**
	 * Набрал пачку повторяемого: живой несёт её сразу, если кончается квест у того же, кто даст его снова, или NPC ближе города. Ради одной пачки — один раз: не сдал тогда, сдаст, когда и так будет в городе.
	 */
	private static boolean brings(Player player, Walk walk, PhantomRealQuestModel.Quest quest, Location town)
	{
		final int step = step(player, quest);
		final int id = step < 0 ? 0 : quest.steps().get(step).npc();
		final Npc npc = (id == 0) || (walk.brought == quest.id()) ? null : PhantomQuestTalk.npc(id);
		final boolean again = (quest.steps().get(quest.steps().size() - 1).npc() == quest.start()) && quest.suits(player.getLevel(), baseClass(player));
		return (npc != null) && (again || (player.calculateDistance2D(npc) < player.calculateDistance2D(town)));
	}

	// ---------- В деревне ----------

	/**
	 * Такт в городе.
	 * @return занят квестом, остальные дела города подождут
	 */
	static boolean town(Player player, long now)
	{
		if (unfit(player) || PhantomEvents.getInstance().isBusy(player))
		{
			leave(player);
			return false;
		}
		final Walk walk = WALKS.computeIfAbsent(player.getObjectId(), id -> new Walk());
		if (now < walk.lookAt)
		{
			return false;
		}
		lead(player, now);
		PhantomRealQuestModel.Quest quest = taken(player);
		if (quest != null)
		{
			if (quest.talks() && !PhantomGuests.is(player) && (player.getLevel() > (quest.level() + PhantomRealQuestModel.LEVELS + FORGET)) && !gained(player, quest))
			{
				drop(player, quest, "outgrown");
				quest = null;
			}
			else if (waits(player, quest, now))
			{
				if (left(player, quest))
				{
					drop(player, quest, "outgrown");
					PhantomCompat.store(player);
				}
				quest = null;
			}
			else if (late(player, quest))
			{
				drop(player, quest, "too late for the pet");
				PhantomCompat.store(player);
				quest = null;
			}
			else if ((quest.gift() != null) && (errand(player, quest) == 0) && gives(player, quest) && owns(player, quest.gift().needs()))
			{
				// Купленным он успел вооружиться: своё оружие квесту не отдаёт.
				drop(player, quest, "item " + quest.gift().needs() + " is his own weapon");
				PhantomCompat.store(player);
				quest = null;
			}
			else if (!quest.talks())
			{
				final int step = step(player, quest);
				if ((step >= 0) && (next(player, quest) == 0))
				{
					if (!outgrown(player, quest, step))
					{
						// Ещё не набрал: в городе с этим делать нечего.
						rest(walk, now + LOOK);
						walk.quest = quest.id();
						walk.seenAt = now;
						return false;
					}
					drop(player, quest, "outgrown");
					PhantomCompat.store(player);
					quest = null;
				}
			}
		}
		if ((quest == null) && (taken(player) == null))
		{
			quest = aside(player, now);
		}
		if ((quest == null) && (taken(player) == null))
		{
			quest = ticket(player, now);
			if ((player.getVariables().getInt(VAR_ITEM, 0) != 0) && quests().values().stream().noneMatch(other -> (other.gift() != null) && other.suits(player.getLevel(), baseClass(player))))
			{
				player.getVariables().remove(VAR_ITEM); // так и не понадобилась: теперь это просто вещь
			}
		}
		if ((quest == null) && (taken(player) == null))
		{
			quest = offer(player, spot(player), false, now);
		}
		final String why = quest == null ? null : refusal(player);
		if ((quest == null) || (why != null))
		{
			if (why != null)
			{
				LOGGER.fine(TAG + player.getName() + " Q" + quest.id() + " waits: " + why + ".");
			}
			rest(walk, now + (why == null ? LOOK : PAUSE));
			return false;
		}
		walk.quest = quest.id();
		walk.seenAt = now;
		return drive(player, walk, quest, now);
	}

	private static Location spot(Player player)
	{
		return new Location(player.getX(), player.getY(), player.getZ());
	}

	/** Дел с квестами пока нет: место в очереди и у NPC — другим. */
	private static void rest(Walk walk, long until)
	{
		walk.quest = 0;
		walk.asked.clear();
		walk.lookAt = until;
		approach(walk, 0);
	}

	/** К другому NPC: дорога и очередь — заново. */
	private static void approach(Walk walk, int npc)
	{
		walk.npc = npc;
		walk.search = null;
		walk.stand = null;
		walk.last = false;
		walk.place = -1;
		walk.tries = 0;
		walk.scroll = false;
		walk.turn = false;
		walk.queueSince = 0;
		walk.visit.readAt = 0;
	}

	private static void leave(Player player)
	{
		final Walk walk = WALKS.get(player.getObjectId());
		if ((walk != null) && (walk.quest != 0))
		{
			rest(walk, 0);
		}
	}

	/** Те же отказы, что у игрока: сумка, вес, журнал заданий. */
	private static String refusal(Player player)
	{
		return player.getWeightPenalty() >= 3 ? "too heavy" : !player.isInventoryUnder90(true) ? "bag is full" : player.getAllActiveQuests().size() > 40 ? "too many quests" : null;
	}

	/** Счётчики на такт: охотников тысяча, а база одна. */
	private static void window(long now)
	{
		// Такт гуляет на миллисекунды: точное сравнение пропускало бы его целиком.
		if (((now - _window) >= (TICK - 200)) || (now < _window))
		{
			_window = now;
			_talks = 0;
		}
	}

	/**
	 * К нужному NPC: дорога, очередь, разговор.
	 * @return занят
	 */
	private static boolean drive(Player player, Walk walk, PhantomRealQuestModel.Quest quest, long now)
	{
		window(now);
		if (defends(player, walk))
		{
			return true;
		}
		final Quest script = script(quest);
		// Ждёт, пока ищут дорогу, — это не застой.
		if ((walk.search == null) && walk.stall.over("talk " + quest.id() + " " + PhantomQuestTalk.signature(player, script), Stall.TALK, now))
		{
			postpone(player, walk, quest, "stalled at npc " + walk.npc, false, now);
			return false;
		}
		final int errand = errand(player, quest);
		final int id = errand > 0 ? errand : seek(player, walk, quest);
		final Npc npc = id == 0 ? null : PhantomQuestTalk.npc(id);
		if (npc == null)
		{
			if (id == 0)
			{
				postpone(player, walk, quest, "nobody to talk to, " + PhantomQuestTalk.signature(player, script), false, now);
			}
			else
			{
				rest(walk, now + PAUSE); // NPC вернётся
			}
			return false;
		}
		if (id != walk.npc)
		{
			approach(walk, id);
		}
		final double distance = player.calculateDistance2D(npc);
		if (distance > REACH)
		{
			return away(player, walk, quest, npc, now);
		}
		walk.far = 0;
		if (player.isSitting())
		{
			player.standUp();
			return true;
		}
		if (!there(player, walk, npc))
		{
			walk.visit.readAt = 0;
			return player.isMoving() || comes(player, walk, quest, npc, now);
		}
		if (!walk.turn && (count(player, now, other -> other.turn && (other.npc == id)) >= AT_NPC))
		{
			walk.queueSince = walk.queueSince == 0 ? now : walk.queueSince;
			if ((now - walk.queueSince) < QUEUE_WAIT)
			{
				return true; // у NPC толпа: ждёт на своём месте
			}
		}
		walk.turn = true;
		if (!PhantomQuestTalk.read(walk.visit, now))
		{
			if (player.getTarget() != npc)
			{
				player.setTarget(npc); // стоит и читает диалог
			}
			return true;
		}
		if (++_talks > TALKS)
		{
			walk.visit.readAt = now;
			return true;
		}
		if (errand > 0)
		{
			run(player, walk, quest, npc, now);
			return true;
		}
		talk(player, walk, quest, script, npc, now);
		return true;
	}

	/** NPC квеста в другом краю. За петом летит, остальное, раз переехал, бросает. */
	private static boolean away(Player player, Walk walk, PhantomRealQuestModel.Quest quest, Npc npc, long now)
	{
		if (quest.gift() != null)
		{
			final Location town = PhantomReturnTown.landing(player, npc);
			if ((town != null) && PhantomHunterManager.payTrip(player, town))
			{
				LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ") takes the gatekeeper to " + npc.getName() + ": Q" + quest.id() + ".");
				player.teleToLocation(town, true);
				return true;
			}
		}
		else if (!PhantomGuests.is(player) && (taken(player) == quest) && (left(player, quest) || (++walk.far >= FAR)))
		{
			walk.far = 0;
			drop(player, quest, "left the region");
			PhantomCompat.store(player);
			rest(walk, now);
			return false;
		}
		rest(walk, now + PAUSE);
		return false;
	}

	/** Стоит там, откуда до NPC дотянуться. */
	private static boolean there(Player player, Walk walk, Npc npc)
	{
		// Общая точка дороги у самого NPC — ещё не его место: оттуда говорит, только когда до своего не дошёл.
		return ((walk.stand != null) && (player.calculateDistance2D(walk.stand) <= AT)) || (!player.isMoving() && ((walk.stand == null) || walk.last) && PhantomQuestRoad.talks(GeoEngine.getInstance(), spot(player), spot(npc), player.getInstanceId()));
	}

	/**
	 * Дорога до своего места у NPC. Пешком не дойти — свитком в деревню, как игрок, и оттуда ещё раз.
	 * @return идёт
	 */
	private static boolean comes(Player player, Walk walk, PhantomRealQuestModel.Quest quest, Npc npc, long now)
	{
		if (walk.stand == null)
		{
			if (walk.search == null)
			{
				final Location from = spot(player);
				final Location to = spot(npc);
				final int place = place(player, npc, now);
				final int instance = player.getInstanceId();
				final List<Location> square = square(player, npc);
				final int lane = _lane++ & 1;
				walk.search = LANES[lane].handleAsync((done, error) -> PhantomQuestRoad.find(GeoEngine.getInstance(), from, to, place, instance, square), ThreadPool::execute);
				LANES[lane] = walk.search;
				return true;
			}
			if (!walk.search.isDone())
			{
				return true;
			}
			final List<Location> road = walk.search.isCompletedExceptionally() ? null : walk.search.getNow(null);
			walk.search = null;
			if (road == null)
			{
				final Location town = walk.scroll ? null : MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
				if ((town == null) || !PhantomHunterManager.payScroll(player))
				{
					if (!PhantomGuests.is(player))
					{
						// Герою могло не хватить на свиток, и стоит он где угодно: остальным это не приговор.
						NO_ROAD.merge(quest.id(), 1, Integer::sum);
					}
					postpone(player, walk, quest, "no way to " + npc.getName(), true, now);
					return false;
				}
				LOGGER.info(TAG + player.getName() + " finds no way on foot to " + npc.getName() + ", returns to the village by scroll.");
				walk.scroll = true;
				player.teleToLocation(town, true);
				return true;
			}
			walk.stand = road.get(road.size() - 1);
			walk.last = false;
			PhantomHunterManager.giveRoute(player, road);
		}
		player.setRunning();
		walk.last = player.calculateDistance2D(walk.stand) <= LAST;
		if (!PhantomHunterManager.runRoute(player, walk.stand))
		{
			walk.stand = null; // застрял: дорогу — заново отсюда
			if (++walk.tries >= TRIES)
			{
				postpone(player, walk, quest, "gets stuck on the way to " + npc.getName(), false, now);
				return false;
			}
		}
		return true;
	}

	/** Точки, куда свиток ставит здесь и рядом с NPC: в пещере острова Душ это не одно и то же. Сервер отдаёт их по одной и вразброс, поэтому спрашивается много раз. */
	private static List<Location> square(Player player, Npc npc)
	{
		final Map<Long, Location> square = new TreeMap<>();
		for (int i = 0; i < 80; i++)
		{
			final Location town = (i & 1) == 0 ? PhantomReturnTown.landing(player, npc) : MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
			if (town != null)
			{
				square.put(((long) town.getX() << 32) | (town.getY() & 0xFFFFFFFFL), town);
			}
		}
		return List.copyOf(square.values());
	}

	/** Первое свободное место у этого NPC: другие идут к нему или уже стоят. */
	private static int place(Player player, Npc npc, long now)
	{
		int place = 0;
		while ((place < PhantomQuestRoad.PLACES) && taken(player, npc, place, now))
		{
			place++;
		}
		WALKS.get(player.getObjectId()).place = place;
		return place;
	}

	private static boolean taken(Player player, Npc npc, int place, long now)
	{
		return count(player, now, other -> (other.npc == npc.getId()) && (other.place == place)) > 0;
	}

	/** Деревни разбросаны, между NPC бывает и поле: напал моб — сперва он. */
	private static boolean defends(Player player, Walk walk)
	{
		for (Monster monster : World.getVisibleObjectsInRange(player, Monster.class, FOE))
		{
			if (!monster.isAlikeDead() && (PhantomHunterOutfit.victimOf(monster) == player))
			{
				walk.fights = true;
				walk.visit.readAt = 0;
				if (player.isSitting())
				{
					player.standUp();
				}
				else
				{
					player.setTarget(monster);
					PhantomProfessionQuest.attack(player, monster);
				}
				return true;
			}
		}
		if (walk.fights)
		{
			walk.fights = false;
			AutoUseTaskManager.getInstance().stopAutoUseTask(player);
			player.setTarget(null);
		}
		return false;
	}

	/** К кому идти: по шагу квеста, а тот уже спрошен впустую — к другим его людям по очереди. */
	private static int seek(Player player, Walk walk, PhantomRealQuestModel.Quest quest)
	{
		final int next = next(player, quest);
		if ((next > 0) && !walk.asked.contains(next))
		{
			return next;
		}
		if (!started(player, quest) || PhantomGuests.is(player))
		{
			return 0; // не дали: остальных спрашивать не о чем. А за героя наугад не говорят вовсе
		}
		return quest.steps().stream().mapToInt(PhantomRealQuestModel.Step::npc).filter(npc -> (npc > 0) && !walk.asked.contains(npc)).findFirst().orElse(0);
	}

	private static void talk(Player player, Walk walk, PhantomRealQuestModel.Quest quest, Quest script, Npc npc, long now)
	{
		final QuestState before = player.getQuestState(quest.script());
		final boolean started = (before != null) && before.isStarted();
		final int level = player.getLevel();
		final long adena = player.getAdena();
		final long exp = player.getExp();
		final boolean guest = PhantomGuests.is(player);
		final int at = guest ? talkStep(player, quest, step(player, quest)) : 0;
		if (guest && ((at < 0) || (quest.steps().get(at).npc() != npc.getId()) || !stop(player, quest, at, npc).isEmpty()))
		{
			// Последняя сверка перед разговором за хозяина: выбор, плата и чужая вещь — не ему решать.
			final Guide guide = guide(player);
			guide.quest = 0;
			guide.chooseAt = 0;
			rest(walk, now);
			return;
		}
		final Map<Integer, Long> bag = guest ? bag(player) : Map.of();
		if (!started && !guest)
		{
			// Этап квеста сценарий пишет в базу сразу. Отметка «взял сам» должна лечь раньше: обрыв между ними оставил бы квест ничьим.
			player.getVariables().set(VAR_QUEST, quest.id());
			player.getVariables().saveNow();
		}
		final boolean moved = PhantomQuestTalk.converse(script, npc, player, new Dialog(quest, false, guest));
		player.setTarget(null);
		final QuestState after = player.getQuestState(quest.script());
		final boolean runs = (after != null) && after.isStarted();
		if (!started && !runs && !guest)
		{
			player.getVariables().remove(VAR_QUEST);
		}
		if (!moved)
		{
			walk.asked.add(npc.getId());
			return;
		}
		walk.asked.clear();
		if (guest)
		{
			noted(player, quest, started, adena, exp, bag);
		}
		if ((quest.gift() != null) && !guest && !has(player, quest.gift().needs()))
		{
			player.getVariables().remove(VAR_ITEM);
		}
		if (!started && runs)
		{
			LOGGER.info(TAG + player.getName() + " (" + level + ", " + player.getPlayerClass().name() + ") takes Q" + quest.id() + " " + quest.name() + " from " + npc.getName() + ".");
			aloud(player, walk, TAKES, now, quest.name());
		}
		else if (started && (!runs || (player.getAdena() > adena) || (player.getExp() > exp)))
		{
			final int paid = PhantomRealQuestModel.paidStep(level, PhantomHuntersConfig.HUNTER_QUEST_LEVELS);
			if (!guest && (paid > player.getVariables().getInt(VAR_PAID, 0)))
			{
				player.getVariables().set(VAR_PAID, paid);
			}
			LOGGER.info(TAG + player.getName() + " (" + level + ") " + (runs ? "hands in" : "finishes") + " Q" + quest.id() + " " + quest.name() + " at " + npc.getName() + ": +" + (player.getAdena() - adena) + " adena, +" + (player.getExp() - exp) + " exp.");
			aloud(player, walk, ENDS, now, quest.name());
			if (!runs)
			{
				if (!guest)
				{
					player.getVariables().remove(VAR_QUEST);
				}
				rest(walk, now); // тут же может взять следующий
			}
		}
		// Этап квеста уже в базе, а вещи — ещё нет: записать вместе, иначе после обрыва они разойдутся.
		PhantomCompat.store(player);
	}

	/** Вслух, и только если рядом есть кому услышать. */
	private static void aloud(Player player, Walk walk, String[] lines, long now, Object... args)
	{
		if (!PhantomGuests.is(player) && ((now - walk.saidAt) >= SAY) && ((now - _said) >= CHORUS) && PhantomBanter.audience(player))
		{
			walk.saidAt = now;
			_said = now;
			PhantomChat.getInstance().hunterSay(player, PhantomSpeech.format(lines[Rnd.get(lines.length)], args), "quest");
		}
	}

	/**
	 * Не вышло: взятый остаётся в журнале, через сутки попробует ещё раз.
	 * @param hopeless дороги к NPC нет: второй раз — бросит и больше не возьмёт
	 */
	private static void postpone(Player player, Walk walk, PhantomRealQuestModel.Quest quest, String why, boolean hopeless, long now)
	{
		walk.stall.reset();
		if (PhantomGuests.is(player))
		{
			final Guide guide = guide(player);
			guide.until.put(quest.id(), now + GUEST_LATER);
			guide.quest = 0;
			guide.chooseAt = 0;
			if (started(player, quest))
			{
				waits(player, deed(player, guide, quest), hopeless ? text("пешком туда не дойти", "no way there on foot") : text("не сложилось, попробую через час", "did not work out, will try in an hour"), false);
			}
			LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ", guest) leaves Q" + quest.id() + " for an hour: " + why + ".");
			rest(walk, now + LOOK);
			return;
		}
		final Later later = later(player);
		final boolean last = later.put(quest.id(), hopeless, now);
		player.getVariables().set(VAR_LATER, later.toString());
		LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ") puts off Q" + quest.id() + (last ? " for good: " : " till tomorrow: ") + why + ".");
		if (last)
		{
			drop(player, quest, why);
		}
		rest(walk, now + LOOK);
	}

	/** Есть что терять: трофеи или пройденный путь. Взял и ещё ничего не сделал — нечего; за пета — тоже, пока вещь не отдана. */
	private static boolean gained(Player player, PhantomRealQuestModel.Quest quest)
	{
		if ((quest.gift() != null) && gives(player, quest))
		{
			return false;
		}
		final int step = step(player, quest);
		return (step != 1) || (held(player, quest.steps().get(step)) > 0);
	}

	/** @return отложенный когда-то квест, который отсюда снова можно сдать или добить: такой важнее нового; {@code null} — нет */
	private static PhantomRealQuestModel.Quest aside(Player player, long now)
	{
		final String kept = PhantomGuests.is(player) ? "" : player.getVariables().getString(VAR_ASIDE, "");
		for (String id : kept.isEmpty() ? new String[0] : kept.split(","))
		{
			final PhantomRealQuestModel.Quest quest = quests().get(Integer.parseInt(id));
			if (quest == null)
			{
				continue; // данных сейчас нет, вернётся вместе с ними
			}
			final boolean runs = started(player, quest);
			final int step = runs && !waits(player, quest, now) ? step(player, quest) : -1;
			final int next = step < 0 ? 0 : next(player, quest);
			final Npc npc = step < 0 ? null : PhantomQuestTalk.npc(next > 0 ? next : PhantomRealQuestModel.turnIn(quest, step));
			final boolean back = (npc != null) && (player.calculateDistance2D(npc) <= LEG) && ((next > 0) || hunts(quest).get(step).stream().anyMatch(spot -> suits(player, spot)));
			if (runs && !back)
			{
				continue;
			}
			final String rest = Arrays.stream(kept.split(",")).filter(other -> !other.equals(id)).collect(Collectors.joining(","));
			if (rest.isEmpty())
			{
				player.getVariables().remove(VAR_ASIDE);
			}
			else
			{
				player.getVariables().set(VAR_ASIDE, rest);
			}
			if (runs)
			{
				player.getVariables().set(VAR_QUEST, quest.id());
				LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ") returns to Q" + quest.id() + ".");
				return quest;
			}
			return aside(player, now); // закрыл его как-то иначе
		}
		return null;
	}

	/** Бросить. Только свой: журнал пешки ведут и другие, а у героя — хозяин. Набранное и пройденное не пропадает: такой квест откладывается до случая ({@link #aside}). */
	private static void drop(Player player, PhantomRealQuestModel.Quest quest, String why)
	{
		if (PhantomGuests.is(player))
		{
			// Журнал хозяина: ничего не бросать. Займётся другим, к этому вернётся через час.
			final Guide guide = guide(player);
			guide.until.put(quest.id(), System.currentTimeMillis() + GUEST_LATER);
			guide.quest = 0;
			return;
		}
		final QuestState state = player.getQuestState(quest.script());
		if ((player.getVariables().getInt(VAR_QUEST, 0) == quest.id()) && (state != null) && state.isStarted())
		{
			final boolean gained = gained(player, quest);
			if (gained)
			{
				final String kept = player.getVariables().getString(VAR_ASIDE, "");
				player.getVariables().set(VAR_ASIDE, kept.isEmpty() ? String.valueOf(quest.id()) : kept + "," + quest.id());
			}
			else
			{
				state.exitQuest(true);
			}
			LOGGER.info(TAG + player.getName() + " (" + player.getLevel() + ") " + (gained ? "sets aside" : "gives up") + " Q" + quest.id() + ": " + why + ".");
		}
		player.getVariables().remove(VAR_QUEST);
		player.getVariables().remove(VAR_ITEM);
	}

	// ---------- Самопроверка (HuntersSelfTest = REALQUESTS), только на копии мира ----------

	private static final long TEST_TIME = 15 * 60000L;
	/** Дальше добыча с моба ему не достанется. */
	private static final int TEST_REACH = 1400;
	/** Столько без сдвига квеста и без добычи — уже не дорога к NPC, а поломка. */
	private static final long STALE = 4 * 60000L;
	/** Замен на всю проверку: по две на каждое место. */
	private static final int REPLACE_MAX = 24;
	/** Первые боевые квесты рас: люди, эльфы, тёмные, орки, камаэли, гномы. */
	private static final Map<String, Integer> TEST_HUNTS = Map.of("HUMAN", 257, "ELF", 260, "DARK_ELF", 265, "ORC", 273, "KAMAEL", 281, "DWARF", 293);

	/** Проверяемый: один квест от взятия до награды, посреди него и после — «перезаход». */
	private static final class Test
	{
		final PhantomRealQuestModel.Quest quest;
		final boolean hunt;
		final long began;
		final long until;
		final long exp;
		final long adena;
		final int size;
		int shifts;
		int kills;
		long held;
		int place;
		boolean took;
		boolean back;
		String seen = "";
		/** Когда квест последний раз сдвинулся или упал моб. */
		long movedAt;
		/** Охотится: к NPC вернётся свитком. */
		boolean afield;

		Test(PhantomRealQuestModel.Quest quest, Player player, boolean hunt, long now)
		{
			this.quest = quest;
			this.hunt = hunt;
			began = now;
			movedAt = now;
			until = now + TEST_TIME;
			exp = player.getExp();
			adena = player.getAdena();
			size = player.getInventory().getSize();
		}
	}

	private static final Map<Integer, Test> TESTS = new ConcurrentHashMap<>();
	private static final Set<String> WRONG = new TreeSet<>();
	/** Кого уже посылали: второй раз ту же пешку не берём. */
	private static final Set<Integer> TRIED = ConcurrentHashMap.newKeySet();
	private static int _tested;
	private static int _replaced;

	/** По две пешки каждой расы: одной — квест из одних разговоров, другой — «убей и собери». Уровень не важен: сценарий старших тоже пускает. */
	static void selfTest(List<Player> world)
	{
		final long now = System.currentTimeMillis();
		TESTS.clear();
		WRONG.clear();
		if (!enabled())
		{
			LOGGER.warning(TAG + "SelfTest REALQUESTS: WRONG, the key HunterRealQuests is off. SelfTest REALQUESTS: done, wrong 1.");
			return;
		}
		TRIED.clear();
		_replaced = 0;
		final Set<String> races = new TreeSet<>();
		final Set<String> hunters = new TreeSet<>();
		for (String race : new TreeSet<>(TEST_HUNTS.keySet()))
		{
			if (start(world, race, false, now))
			{
				races.add(race);
			}
			if (start(world, race, true, now))
			{
				hunters.add(race);
			}
		}
		_tested = TESTS.size();
		if (races.size() < 6)
		{
			WRONG.add("only " + new TreeSet<>(races) + " have a quest");
		}
		if (hunters.size() < 6)
		{
			WRONG.add("only " + new TreeSet<>(hunters) + " have a hunting quest");
		}
		if (TESTS.isEmpty())
		{
			result();
		}
	}

	/**
	 * Послать проверять одну пешку этой расы.
	 * @return {@code false} — подходящей нет
	 */
	private static boolean start(List<Player> world, String race, boolean hunt, long now)
	{
		for (Player player : world)
		{
			if (!player.getRace().name().equals(race) || TRIED.contains(player.getObjectId()) || (player.getLevel() < (hunt ? 6 : 3)) || unfit(player) || PhantomGuests.is(player) || player.isInStoreMode() || player.isInOlympiadMode() || PhantomEvents.getInstance().isBusy(player) || (player.getInstanceId() != 0) || (player.getAllActiveQuests().size() > 30))
			{
				continue;
			}
			final int job = baseClass(player);
			// Свой у расы — тот, что другим не дают; у людей такого нет, им Q1.
			final PhantomRealQuestModel.Quest quest = hunt ? quests().get(TEST_HUNTS.get(race)) : race.equals("HUMAN") ? quests().get(1) : quests().values().stream().filter(other -> other.talks() && other.who().contains(job)).min(Comparator.comparingInt((PhantomRealQuestModel.Quest other) -> other.who().size()).thenComparingInt(PhantomRealQuestModel.Quest::id)).orElse(null);
			if ((quest == null) || !quest.who().contains(job) || player.hasQuestState(quest.script()))
			{
				continue;
			}
			TRIED.add(player.getObjectId());
			TESTS.put(player.getObjectId(), new Test(quest, player, hunt, now));
			WALKS.remove(player.getObjectId());
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
			player.setTarget(null);
			land(player, PhantomQuestTalk.npc(quest.start()));
			LOGGER.info(TAG + "SelfTest REALQUESTS: " + player.getName() + " (" + player.getLevel() + ", " + race + ") goes for Q" + quest.id() + " " + quest.name() + ".");
			return true;
		}
		return false;
	}

	/** Туда, куда свиток приносит обычную пешку: вплотную к NPC бывает стена, и дорога оттуда — забота проверки, а не квеста. */
	private static void land(Player player, Npc npc)
	{
		final Location town = PhantomReturnTown.landing(player, npc);
		player.teleToLocation((town != null) && (away(npc, town) <= REACH) ? town : new Location(npc.getX() + 150, npc.getY() + 150, npc.getZ()), false);
	}

	/** Соседи позвали в пати: квест тут ни при чём, на его место — другая пешка той же расы. Но если до того он давно стоял без толку, пати лишь прикрыла бы поломку. */
	private static void replace(Player player, Test test, long now)
	{
		final String at = "at " + PhantomQuestTalk.signature(player, script(test.quest)) + " " + ((now - test.began) / 1000) + " s after the start";
		if ((now - test.movedAt) >= STALE)
		{
			finish(player, test, "taken into a party, but nothing had moved for " + ((now - test.movedAt) / 60000) + " min before that, " + at);
		}
		else if ((_replaced >= REPLACE_MAX) || !start(PhantomHunterManager.getInstance().inWorld(), player.getRace().name(), test.hunt, now))
		{
			finish(player, test, "taken into a party " + at + ", nobody to replace him");
		}
		else
		{
			_replaced++;
			TESTS.remove(player.getObjectId());
			WALKS.remove(player.getObjectId());
			LOGGER.info(TAG + "SelfTest REALQUESTS: " + player.getName() + " Q" + test.quest.id() + " is taken into a party " + at + ", another one takes his place.");
		}
	}

	/** @return такт забрала самопроверка */
	static boolean testing(Player player, long now)
	{
		final Test test = TESTS.get(player.getObjectId());
		if (test == null)
		{
			return false;
		}
		final Quest script = script(test.quest);
		final Walk walk = WALKS.computeIfAbsent(player.getObjectId(), id -> new Walk());
		final QuestState state = player.getQuestState(test.quest.script());
		final boolean runs = (state != null) && state.isStarted();
		test.took |= runs;
		if (now > test.until)
		{
			finish(player, test, "no reward in " + (TEST_TIME / 60000) + " min, npc " + walk.npc + ", kills " + test.kills + ", " + PhantomQuestTalk.signature(player, script));
		}
		else if (!test.quest.once() && test.took && !runs)
		{
			// Повторяемый закрыт: пачка сдана одним разговором.
			final int count = test.quest.steps().stream().mapToInt(PhantomRealQuestModel.Step::count).max().orElse(0);
			finish(player, test, player.getAdena() <= test.adena ? "finished without a reward" : test.held < count ? "handed in " + test.held + " of " + count : test.back ? null : "there was no relogin on the way");
		}
		else if ((state != null) && state.isCompleted())
		{
			finish(player, test, again(player, test, script));
		}
		else if (player.isDead())
		{
			finish(player, test, "died");
		}
		else if (player.isInParty())
		{
			replace(player, test, now);
		}
		else
		{
			final String at = PhantomQuestTalk.signature(player, script);
			if (!at.equals(test.seen) && !test.seen.isEmpty() && (++test.shifts == 2))
			{
				// Посреди квеста «вышел и вошёл»: в памяти пусто, всё — из базы.
				relogin(player);
				final String restored = PhantomQuestTalk.signature(player, script);
				test.back = at.equals(restored);
				if (!test.back)
				{
					finish(player, test, "after a relogin " + restored + " instead of " + at);
					return true;
				}
			}
			test.movedAt = at.equals(test.seen) ? test.movedAt : now;
			test.seen = at;
			walk.seenAt = now;
			walk.quest = test.quest.id();
			if (runs && !test.quest.talks() && !hunted(player, walk, test, now))
			{
				return true;
			}
			drive(player, walk, test.quest, now);
			if (later(player).waits(test.quest.id(), now))
			{
				finish(player, test, "put off at " + at);
			}
		}
		return true;
	}

	/**
	 * Охота проверяемого: на место квеста — прыжком, моб умирает от его руки, набрал — прыжком к NPC. Как он сам выбирает место и дерётся, видно по обычным пешкам.
	 * @return набрал: теперь разговор
	 */
	private static boolean hunted(Player player, Walk walk, Test test, long now)
	{
		final int step = step(player, test.quest);
		// По шагу, а не по next(): переросший сдал бы и один трофей.
		final int npcId = step < 0 ? 0 : test.quest.steps().get(step).npc();
		for (PhantomRealQuestModel.Step hunt : test.quest.steps())
		{
			test.held = Math.max(test.held, held(player, hunt));
		}
		if ((step < 0) || (npcId > 0))
		{
			final Npc npc = PhantomQuestTalk.npc(npcId > 0 ? npcId : test.quest.start());
			if (test.afield || (player.calculateDistance2D(npc) > REACH))
			{
				test.afield = false;
				land(player, npc);
				return false;
			}
			return true;
		}
		if (player.isTeleporting() || defends(player, walk))
		{
			return false;
		}
		final List<Integer> mobs = test.quest.steps().get(step).mobs();
		for (Monster monster : World.getVisibleObjectsInRange(player, Monster.class, TEST_REACH))
		{
			if (!monster.isAlikeDead() && mobs.contains(monster.getId()))
			{
				test.kills++;
				test.movedAt = now;
				PhantomCompat.farKill(player, monster);
				return false;
			}
		}
		final List<HuntSpot> places = List.copyOf(hunts(test.quest).get(step));
		test.afield = true;
		player.teleToLocation(places.get(test.place++ % places.size()).entry, true);
		return false;
	}

	/**
	 * Для самопроверки PILOTQUEST: герой берёт квест из одних разговоров сам, как хозяин, и останавливается.
	 * @return сценарий квеста; {@code null} — все такие он уже брал
	 */
	static String ownerTakes(Player hero)
	{
		final int job = baseClass(hero);
		for (PhantomRealQuestModel.Quest quest : quests().values())
		{
			final Npc npc = PhantomQuestTalk.npc(quest.start());
			if (quest.talks() && quest.who().contains(job) && !hero.hasQuestState(quest.script()) && (npc != null) && quest.steps().stream().allMatch(step -> step.clear() && (step.pays() == 0) && (step.gives() == 0)) && PhantomQuestTalk.converse(script(quest), npc, hero, new Dialog(quest, false, true)))
			{
				hero.teleToLocation(new Location(npc.getX() + 150, npc.getY() + 150, npc.getZ()), false);
				return quest.script();
			}
		}
		return null;
	}

	/** Где он в этом квесте и что в сумке от квеста — одной строкой. */
	static String place(Player hero, String script)
	{
		return PhantomQuestTalk.signature(hero, ScriptManager.getInstance().getScript(script));
	}

	/** Переменные пешки, которых у героя быть не должно. */
	static boolean marked(Player hero)
	{
		return Stream.of(VAR_QUEST, VAR_LATER, VAR_PAID, VAR_ITEM, VAR_ASIDE).anyMatch(name -> !hero.getVariables().getString(name, "").isEmpty());
	}

	private static void relogin(Player player)
	{
		List.copyOf(ScriptManager.getInstance().getQuests().keySet()).forEach(player::delQuestState);
		List.copyOf(ScriptManager.getInstance().getScripts().keySet()).forEach(player::delQuestState);
		PhantomQuestStates.entered(player);
	}

	/** Награда есть, а после ещё одного входа второй не дают. */
	private static String again(Player player, Test test, Quest script)
	{
		if ((player.getExp() <= test.exp) && (player.getAdena() <= test.adena) && (player.getInventory().getSize() <= test.size))
		{
			return "finished without a reward";
		}
		relogin(player);
		final long exp = player.getExp();
		final long adena = player.getAdena();
		final Npc npc = PhantomQuestTalk.npc(test.quest.start());
		if (PhantomQuestStates.broken(player) || PhantomQuestTalk.converse(script, npc, player, new Dialog(test.quest, false)) || (player.getExp() != exp) || (player.getAdena() != adena))
		{
			return "the second reward after a relogin, " + PhantomQuestTalk.signature(player, script);
		}
		return test.back || (test.quest.steps().size() < 4) ? null : "there was no relogin on the way";
	}

	private static void finish(Player player, Test test, String wrong)
	{
		TESTS.remove(player.getObjectId());
		WALKS.remove(player.getObjectId());
		LOGGER.info(TAG + "SelfTest REALQUESTS: " + player.getName() + " Q" + test.quest.id() + " " + (wrong == null ? "OK: +" + (player.getExp() - test.exp) + " exp, +" + (player.getAdena() - test.adena) + " adena, " + (test.quest.talks() ? "no second reward" : "kills " + test.kills) : "WRONG: " + wrong) + ".");
		if (wrong != null)
		{
			WRONG.add(player.getName() + ": " + wrong);
		}
		if (TESTS.isEmpty())
		{
			result();
		}
	}

	private static void result()
	{
		LOGGER.info(TAG + "SelfTest REALQUESTS: done, " + (WRONG.isEmpty() ? "OK" : "WRONG " + WRONG) + ": pawns " + _tested + ", wrong " + WRONG.size() + (_replaced == 0 ? "" : ", replaced " + _replaced + " taken into parties") + ".");
	}
}
