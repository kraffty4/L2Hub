// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.EtcItemType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneType;
import org.l2jmobius.gameserver.entity.zone.type.FishingZone;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomFishingModel.Stage;
import org.l2jmobius.gameserver.managers.phantom.PhantomFishingModel.Trip;
import org.l2jmobius.gameserver.managers.phantom.PhantomFishingShore.Shore;
import org.l2jmobius.gameserver.mechanics.fishing.Fishing;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.network.serverpackets.StopMove;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * L2Hub: вечер рыбака на High Five (ключ {@code HunterFishing}, по умолчанию выключен).<br>
 * Охотник с рыбацкой жилкой после дел в городе едет к рыбаку-торговцу, на свои деньги берёт удочку, наживку, заряды и уроки, идёт к воде и удит навыком Fishing.
 * Клёв, силу рыбы, улов и монстра на крючке решает сам Mobius: здесь только нажимаются те же Pumping и Reeling, что у живого. Потом улов уходит рыбаку, охотник — на кач.<br>
 * Этап вечера лежит в переменной охотника, поэтому перезапуск сервера не оставит его с удочкой вместо меча.
 */
public final class PhantomFishing
{
	private static final Logger LOGGER = Logger.getLogger(PhantomFishing.class.getName());

	private static final String TRIP = "L2HubFishing";
	private static final String LAST = "L2HubFishingLast";

	/** Рыбаки-торговцы High Five. У кого рядом нет ни зоны рыбалки, ни воды, отсеется при поиске берегов. */
	private static final int[] FISHERMEN =
	{
		31562,
		31563,
		31564,
		31565,
		31566,
		31567,
		31568,
		31569,
		31570,
		31571,
		31572,
		31573,
		31574,
		31575,
		31576,
		31577,
		31578,
		31579,
		31696,
		31697,
		31989,
		32007,
		32348
	};
	private static final int FISHING = 1312;
	private static final int EXPERTISE = 1315;
	/** Удочки и заряды к ним — подряд по сортам от NG до S. */
	private static final int FIRST_ROD = 6529;
	private static final int FIRST_SHOT = 6535;
	private static final int GRADES = 6;
	private static final int[] DAY_LURES =
	{
		6520,
		6523,
		6526
	};
	private static final int[] NIGHT_LURES =
	{
		8506,
		8509,
		8512
	};
	/** Что бывает на крючке ({@code fishes.xml}): рыба и сундуки, от и до. По материалу не узнать: из «рыбы» у Mobius сделаны и коробки ивентов. */
	private static final int[][] CATCH =
	{
		{
			6411,
			6518
		},
		{
			7726,
			7806
		},
		{
			8403,
			8483
		},
		{
			8547,
			8547
		}
	};
	/** Кого вытаскивают вместо рыбы ({@code fishingMonsters.xml}). */
	private static final int FIRST_CATCH = 18319;
	private static final int LAST_CATCH = 18326;

	/** На хобби — не больше четверти свободной адены. */
	private static final int PURSE_PART = 4;
	/** С пустыми руками и без навыка за меньшее не соберёшься: удочка, уроки, наживка. */
	private static final long FIRST_EVENING = 45000;
	private static final long NEXT_EVENING = 4000;
	/** Ближе этого идёт ногами, дальше — телепорт за плату. */
	private static final int WALK = 3500;
	/** С берега к рыбаку — всегда ногами. */
	private static final int BACK = 6000;
	private static final int NEAR = 150;
	/** Радиус, в котором уже можно идти к следующему повороту. */
	private static final int POINT = 24;
	private static final int THREAT_RANGE = 900;
	private static final int COMPANY_RANGE = 300;
	private static final int FREE_SLOTS = 6;
	/** Сколько ячеек займёт вечер: удочка, наживка, заряды и разная рыба. */
	private static final int EVENING_SLOTS = 10;
	private static final long PREPARE_TIME = 60000;
	private static final long STUCK_TIME = 25000;
	/** Дорога, покупки и продажа вместе не дольше. */
	private static final long STAGE_TIME = 6 * 60000L;
	private static final long FIGHT_TIME = 90000;
	/** Pumping и Reeling откатываются две секунды. */
	private static final long PULL_TIME = 2050;
	private static final int FAILED_CASTS = 4;
	/** Больше ступеней навыка за вечер не выучить. */
	private static final int LESSONS = 8;

	private static final String[] COMPANY_LINES =
	{
		"о, компания) садись, тут тихо",
		"падай рядом, клюёт вроде",
		"тсс, рыбу не пугай)",
		"тоже надоело мобов бить? посиди, поболтаем"
	};
	private static final String[] CATCH_LINES =
	{
		"есть! ещё одна)",
		"во, пошло дело",
		"неплохая попалась",
		"мелочь, но в хозяйстве пригодится"
	};
	private static final String[] MONSTER_LINES =
	{
		"это что за хрень я вытащил?!",
		"ой, это не рыба...",
		"так, отложим удочку"
	};

	enum Drive
	{
		/** Не на рыбалке. */
		NONE,
		/** Ведёт рыбалка. */
		LEADS,
		/** Вечер кончился — назад на кач. */
		DONE
	}

	/** Вечер охотника, пока он в мире. */
	private static final class Evening
	{
		volatile Trip trip;
		volatile Npc npc;
		volatile Shore shore;
		/** Дорога к торговцу или к берегу посчитана вне тика. */
		volatile boolean ready;
		volatile List<Location> planned;
		final ArrayDeque<Location> route = new ArrayDeque<>();
		long stageSince;
		long stepSince;
		double stepDistance;
		boolean routed;
		boolean rode;
		volatile ScheduledFuture<?> pole;
		/** Почему сматывает удочки. */
		volatile String over;
		boolean nightLure;
		boolean biting;
		boolean casting;
		long before;
		long nextPull;
		long pause;
		int fails;
		long companyAt;

		Evening(Trip trip, Npc npc, long now)
		{
			this.trip = trip;
			this.npc = npc;
			stageSince = now;
			resetStep(now);
		}

		void resetStep(long now)
		{
			stepSince = now;
			stepDistance = Double.POSITIVE_INFINITY;
		}
	}

	private static final Map<Integer, Evening> EVENINGS = new ConcurrentHashMap<>();
	private static final Map<Integer, List<Shore>> SHORES = new ConcurrentHashMap<>();
	private static volatile boolean _scanStarted;
	private static volatile boolean _scanned;

	/** Повадка рыбы. Живой клиент получает её в пакете {@code ExFishingHpRegen}, здесь пакет читать некому. */
	private static final Field MODE = field("_mode");
	private static final Field DECEPTIVE = field("_deceptiveMode");

	private static final PhantomFishingShore.Water WATER = new PhantomFishingShore.Water()
	{
		@Override
		public int surface(int x, int y)
		{
			boolean fish = false;
			WaterZone water = null;
			for (ZoneType zone : ZoneManager.getInstance().getZones(x, y))
			{
				if (zone instanceof FishingZone)
				{
					fish = true;
				}
				else if (zone instanceof WaterZone found)
				{
					water = found;
				}
				if (fish && (water != null))
				{
					return water.getWaterZ();
				}
			}
			return PhantomFishingShore.NO_WATER;
		}

		@Override
		public boolean wet(int x, int y, int z)
		{
			return ZoneManager.getInstance().getZone(x, y, z, WaterZone.class) != null;
		}
	};

	private PhantomFishing()
	{
	}

	private static Field field(String name)
	{
		try
		{
			final Field field = Fishing.class.getDeclaredField(name);
			field.setAccessible(true);
			return field;
		}
		catch (ReflectiveOperationException | RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "PhantomFishing: no field " + name + ", fishermen will guess.", e);
			return null;
		}
	}

	// ---------- Берега ----------

	/** Раз в 10 с. Берега ищутся один раз и вне тика. */
	static void control(long now)
	{
		PhantomHobbies.control(now);
		if (PhantomHuntersConfig.HUNTER_FISHING && !_scanStarted)
		{
			_scanStarted = true;
			ThreadPool.execute(PhantomFishing::scan);
		}
		EVENINGS.entrySet().removeIf(entry ->
		{
			if (World.getPlayer(entry.getKey()) != null)
			{
				return false;
			}
			stopPole(entry.getValue());
			return true;
		});
	}

	private static void scan()
	{
		final long started = System.currentTimeMillis();
		int places = 0;
		int shores = 0;
		for (int id : FISHERMEN)
		{
			try
			{
				final int found = shores(id).size();
				places += found > 0 ? 1 : 0;
				shores += found;
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "PhantomFishing: shores of " + id + ": " + e.getMessage(), e);
			}
		}
		_scanned = true;
		LOGGER.info("PhantomFishing: " + shores + " places to fish near " + places + " fishermen, found in " + (System.currentTimeMillis() - started) + " ms.");
	}

	/** @return ждать больше нечего: места найдены или рыбалка выключена */
	static boolean ready()
	{
		return _scanned || !PhantomHuntersConfig.HUNTER_FISHING;
	}

	private static Npc fisherman(int id)
	{
		for (var spawn : SpawnTable.getInstance().getSpawns(id))
		{
			final Npc npc = spawn.getLastSpawn();
			if ((npc instanceof Merchant) && npc.isSpawned() && (npc.getInstanceId() == 0))
			{
				return npc;
			}
		}
		return null;
	}

	/** Только вне тика: первый поиск у одного торговца занимает до секунды. */
	private static List<Shore> shores(int id)
	{
		synchronized (SHORES)
		{
			final List<Shore> known = SHORES.get(id);
			if (known != null)
			{
				return known;
			}
			final Npc npc = fisherman(id);
			if (npc == null)
			{
				return List.of();
			}
			final List<Shore> found = PhantomFishingShore.scan(WATER, npc.getX(), npc.getY(), npc.getZ());
			SHORES.put(id, found);
			return found;
		}
	}

	/** Свободный берег: без агрессивных мобов рядом, у знакомого рыбака — поближе к нему. */
	private static synchronized Shore pick(Player player, Evening evening)
	{
		final int id = evening.trip.npc();
		final List<Shore> free = new ArrayList<>();
		for (Shore shore : shores(id))
		{
			final Location at = shore.at();
			final boolean taken = EVENINGS.values().stream().anyMatch(other -> other.shore == shore);
			if (!taken && World.getVisibleObjectsInRange(player, Monster.class, 5000).stream().noneMatch(mob -> mob.isAggressive() && !mob.isDead() && (Math.hypot(mob.getX() - at.getX(), mob.getY() - at.getY()) < 450)))
			{
				free.add(shore);
			}
		}
		if (free.isEmpty())
		{
			return null;
		}
		evening.shore = free.get(Rnd.get(Math.min(4, free.size())));
		for (Map.Entry<Integer, Evening> entry : EVENINGS.entrySet())
		{
			final Shore other = entry.getValue().shore;
			final Player mate = World.getPlayer(entry.getKey());
			if ((other != null) && (mate != null) && (mate != player) && (entry.getValue().trip.npc() == id) && PhantomRegulars.knows(player, mate))
			{
				free.sort(Comparator.comparingDouble(shore -> Math.hypot(shore.at().getX() - other.at().getX(), shore.at().getY() - other.at().getY())));
				LOGGER.info("PhantomFishing: " + player.getName() + " sits down next to " + mate.getName() + ".");
				evening.shore = free.get(0);
				break;
			}
		}
		return evening.shore;
	}

	// ---------- Начало и конец вечера ----------

	/**
	 * Дела в городе сделаны: не пойти ли порыбачить.
	 * @return пошёл
	 */
	static boolean start(Player player, PhantomTemplate template, long now)
	{
		// Тот же свободный вечер и те же причины отозвать пешку с занятия.
		if (PhantomHobbies.start(player, now))
		{
			return true;
		}
		if (!PhantomHuntersConfig.HUNTER_FISHING || !_scanned || (EVENINGS.size() >= PhantomHuntersConfig.HUNTER_FISHING_MAX) || !PhantomFishingModel.fisher(PhantomPersons.person(template.getName()), template.isReckless()) || !PhantomFishingModel.due(player.getVariables().getLong(LAST, 0), now))
		{
			return false;
		}
		final PhantomMood mood = PhantomHunterManager.getInstance().mood(player);
		if ((mood == PhantomMood.TIRED) || (mood == PhantomMood.GUARDED))
		{
			return false;
		}
		return refusal(player) == null ? begin(player, now) : false;
	}

	/** @return почему сейчас никак или {@code null} */
	private static String refusal(Player player)
	{
		if (player.isInParty() || player.isDead() || player.isInCombat() || player.isInStoreMode() || player.isMounted() || (player.getInstanceId() != 0) || player.isCursedWeaponEquipped()
			|| PhantomEvents.getInstance().isBusy(player) || PhantomOlympiad.getInstance().isBusy(player) || (player.getOlympiadGameId() >= 0) || PhantomConsta.due(player.getName(), System.currentTimeMillis()))
		{
			return "busy";
		}
		if (PhantomFishingModel.periodLeft(GameTimeTaskManager.getInstance().getGameTime()) < PhantomFishingModel.MIN_PERIOD)
		{
			return "day and night are about to change";
		}
		// С почти полной сумкой он купил бы удочку и наживку и свернулся после первой рыбы.
		if (!player.getInventory().validateCapacity(FREE_SLOTS) || PhantomHunterOutfit.bagFull(player, EVENING_SLOTS))
		{
			return "the bag is full";
		}
		final boolean ready = (bestRod(player) != null) && (player.getSkillLevel(FISHING) > 0);
		return budget(player) < (ready ? NEXT_EVENING : FIRST_EVENING) ? "no spare money" : null;
	}

	private static long budget(Player player)
	{
		return Math.max(0, PhantomHunterOutfit.freeAdena(player) / PURSE_PART);
	}

	private static boolean begin(Player player, long now)
	{
		final List<Npc> places = new ArrayList<>();
		Npc friendly = null;
		for (Map.Entry<Integer, List<Shore>> entry : SHORES.entrySet())
		{
			final Npc npc = entry.getValue().isEmpty() ? null : fisherman(entry.getKey());
			if (npc != null)
			{
				places.add(npc);
			}
		}
		if (places.isEmpty())
		{
			return false;
		}
		for (Map.Entry<Integer, Evening> entry : EVENINGS.entrySet())
		{
			final Player mate = World.getPlayer(entry.getKey());
			if ((mate != null) && (mate != player) && PhantomRegulars.knows(player, mate))
			{
				friendly = entry.getValue().npc;
			}
		}
		places.sort(Comparator.comparingDouble(npc -> player.calculateDistance2D(npc)));
		final Npc npc = friendly != null ? friendly : places.get(Rnd.get(Math.min(2, places.size())));
		final Evening evening = new Evening(new Trip(Stage.SHOP, npc.getId(), 0, 0, now, 0, 0, 0, 0), npc, now);
		if (EVENINGS.putIfAbsent(player.getObjectId(), evening) != null)
		{
			return false;
		}
		player.getVariables().set(LAST, now);
		save(player, evening);
		if (player.isSitting())
		{
			player.standUp();
		}
		prepare(player, evening);
		LOGGER.info("PhantomFishing: " + player.getName() + " (" + player.getLevel() + ") goes fishing to " + npc.getName() + " (" + npc.getId() + ", " + (int) player.calculateDistance2D(npc) + "), ready to spend " + budget(player) + " adena.");
		return true;
	}

	/** Дорога к торговцу или к берегу — вне тика. */
	private static void prepare(Player player, Evening evening)
	{
		evening.ready = false;
		evening.routed = false;
		evening.planned = null;
		ThreadPool.execute(() ->
		{
			try
			{
				final Stage stage = evening.trip.stage();
				if (stage == Stage.SHORE)
				{
					final Shore shore = evening.shore != null ? evening.shore : pick(player, evening);
					if (shore != null)
					{
						evening.planned = PhantomFishingShore.outward(player.getX(), player.getY(), player.getZ(), shore, player.isInsideRadius2D(evening.npc, NEAR * 2));
					}
				}
				else if (player.calculateDistance2D(evening.npc) <= (stage == Stage.SELL ? BACK : WALK))
				{
					// У возвращающегося после перезапуска нет прежней дороги. Для продажи достаточно дойти до прилавка.
					final Location keeper = new Location(evening.npc.getX(), evening.npc.getY(), evening.npc.getZ());
					final List<Location> way = stage == Stage.SELL
						? PhantomFishingShore.home(player.getX(), player.getY(), player.getZ(), keeper, NEAR - POINT)
						: PhantomFishingShore.way(player.getX(), player.getY(), player.getZ(), keeper);
					// Обратной дороги поиск не нашёл — той же, какой пришёл.
					evening.planned = (way == null) && (stage == Stage.SELL) && (evening.shore != null) ? PhantomFishingShore.back(evening.shore.way(), keeper) : way;
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "PhantomFishing: route of " + player.getName() + ": " + e.getMessage(), e);
			}
			evening.ready = true;
		});
	}

	/** Точка у прилавка со стороны охотника. */
	private static Location counter(Player player, Npc npc)
	{
		final double angle = Math.atan2(player.getY() - npc.getY(), player.getX() - npc.getX());
		final int x = npc.getX() + (int) (Math.cos(angle) * 70);
		final int y = npc.getY() + (int) (Math.sin(angle) * 70);
		return GeoEngine.getInstance().getValidLocation(npc, new Location(x, y, npc.getZ()));
	}

	private static void save(Player player, Evening evening)
	{
		player.getVariables().set(TRIP, evening.trip.encode());
	}

	private static void stage(Player player, Evening evening, Stage next, long now)
	{
		evening.trip = evening.trip.to(next);
		evening.stageSince = now;
		evening.resetStep(now);
		evening.route.clear();
		evening.routed = false;
		save(player, evening);
	}

	/** Удочку убрать, оружие в руки, вечер забыть. Можно позвать на любом этапе. */
	private static void finish(Player player, Evening evening, String why)
	{
		if (EVENINGS.remove(player.getObjectId()) == null)
		{
			return;
		}
		stopPole(evening);
		reelIn(player);
		arm(player, evening);
		player.getVariables().remove(TRIP);
		final Trip trip = evening.trip;
		LOGGER.info("PhantomFishing: " + player.getName() + " is done fishing (" + why + "): " + trip.caught() + " caught, spent " + trip.spent() + ", earned " + trip.earned() + ", " + ((System.currentTimeMillis() - trip.started()) / 60000) + " min.");
	}

	private static void reelIn(Player player)
	{
		if (!player.isFishing())
		{
			return;
		}
		final Fishing combat = player.getFishCombat();
		if (combat != null)
		{
			combat.doDie(false);
		}
		if (player.isFishing())
		{
			player.endFishing(false);
		}
	}

	/** Охотник вошёл в мир: недоудил — продолжить, иначе хотя бы вернуть оружие. */
	static void restored(Player player, long now)
	{
		final String saved = player.getVariables().getString(TRIP, "");
		final boolean rod = isRod(player.getActiveWeaponInstance());
		if (saved.isEmpty() && !rod)
		{
			return;
		}
		final Trip trip = PhantomFishingModel.decode(saved);
		final Stage stage = (trip == null) || !PhantomHuntersConfig.HUNTER_FISHING ? null : PhantomFishingModel.resume(trip, now, !catches(player).isEmpty());
		final Npc npc = stage == null ? null : fisherman(trip.npc());
		final Evening evening = new Evening(trip != null ? trip : new Trip(Stage.SELL, 0, 0, 0, now, 0, 0, 0, 0), npc, now);
		if (npc == null)
		{
			arm(player, evening);
			player.getVariables().remove(TRIP);
			LOGGER.info("PhantomFishing: " + player.getName() + " was fishing before the restart, the evening is over.");
			return;
		}
		arm(player, evening);
		stage(player, evening, stage, now);
		EVENINGS.put(player.getObjectId(), evening);
		prepare(player, evening);
		LOGGER.info("PhantomFishing: " + player.getName() + " goes on with the evening after the restart: " + stage + ".");
	}

	// ---------- Тик ----------

	/**
	 * @param free на каче и без врага-игрока; иначе его позвали в пати, напали или он умер — вечер кончается, правила охотника работают как обычно
	 */
	static Drive drive(Player player, boolean free, long now)
	{
		if (PhantomHobbies.busy(player))
		{
			return PhantomHobbies.drive(player, free, now);
		}
		final Evening evening = EVENINGS.get(player.getObjectId());
		if (evening == null)
		{
			return Drive.NONE;
		}
		// Удочку держит свой таймер (hold): вещи в руках меняет кто-то один.
		synchronized (evening)
		{
			return drive(player, evening, free, now);
		}
	}

	private static Drive drive(Player player, Evening evening, boolean free, long now)
	{
		if (!free || player.isInParty() || player.isDead())
		{
			finish(player, evening, "called away");
			return Drive.NONE;
		}
		if (!PhantomHuntersConfig.HUNTER_FISHING)
		{
			finish(player, evening, "HunterFishing is off");
			return Drive.DONE;
		}
		final Stage stage = evening.trip.stage();
		final Monster enemy = threat(player);
		if (enemy != null)
		{
			if (stage == Stage.FISH)
			{
				stopPole(evening);
				reelIn(player);
				arm(player, evening);
				stage(player, evening, Stage.MONSTER, now);
				LOGGER.info("PhantomFishing: " + player.getName() + (caught(enemy) ? " pulls out " : " is attacked by ") + enemy.getName() + " (" + enemy.getLevel() + ") and fights.");
				talk(player, "FISHING_MONSTER", "ты рыбачил и вытащил на берег монстра " + enemy.getName() + ", сейчас отбиваешься. Скажи одну короткую реплику", MONSTER_LINES, 600000, now);
			}
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
			// Поворот мог быть пройден как раз к началу боя. Остаток дороги понадобится после драки.
			advance(player, evening, now);
			PhantomCompanionManager.fight(player, enemy);
			evening.resetStep(now);
			if ((now - evening.stageSince) > (stage == Stage.MONSTER ? FIGHT_TIME : STAGE_TIME))
			{
				finish(player, evening, "cannot shake off " + enemy.getName());
				return Drive.DONE;
			}
			return Drive.LEADS;
		}
		return switch (stage)
		{
			case SHOP -> shop(player, evening, now);
			case SHORE -> shore(player, evening, now);
			case FISH -> fish(player, evening, now);
			case MONSTER -> monster(player, evening, now);
			case SELL -> sell(player, evening, now);
		};
	}

	private static boolean caught(Npc npc)
	{
		return (npc.getId() >= FIRST_CATCH) && (npc.getId() <= LAST_CATCH);
	}

	/** Кто на него напал. Вытащенный монстр бросается сам через две секунды, ждать удара незачем. */
	static Monster threat(Player player)
	{
		Monster nearest = null;
		double distance = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, THREAT_RANGE))
		{
			if (mob.isDead() || (PhantomHunterOutfit.victimOf(mob) != player) || (!caught(mob) && !mob.isInCombat()))
			{
				continue;
			}
			final double here = player.calculateDistance2D(mob);
			if (here < distance)
			{
				nearest = mob;
				distance = here;
			}
		}
		return nearest;
	}

	/** На длинном заплыве один отрезок может занять больше {@value #STUCK_TIME} мс. Засекаем, сколько не приближался к повороту. */
	private static void advance(Player player, Evening evening, long now)
	{
		while (!evening.route.isEmpty())
		{
			final double distance = player.calculateDistance2D(evening.route.peekFirst());
			if (distance > POINT)
			{
				// Шаги туда-сюда у препятствия не должны продлевать ожидание.
				if ((distance + POINT) <= evening.stepDistance)
				{
					evening.stepDistance = distance;
					evening.stepSince = now;
				}
				return;
			}
			evening.route.removeFirst();
			evening.resetStep(now);
		}
	}

	/**
	 * Идти по посчитанной дороге.
	 * @return 1 — пришёл, 0 — идёт, -1 — застрял или дороги нет
	 */
	private static int walk(Player player, Evening evening, long now)
	{
		if (!evening.ready)
		{
			return (now - evening.stageSince) > PREPARE_TIME ? -1 : 0;
		}
		if (!evening.routed)
		{
			if (evening.planned == null)
			{
				return -1;
			}
			evening.route.clear();
			// На петле ближайшая точка бывает за стеной или на другом берегу.
			evening.route.addAll(evening.planned);
			evening.routed = true;
			evening.resetStep(now);
		}
		advance(player, evening, now);
		final Location next = evening.route.peekFirst();
		if (next == null)
		{
			return 1;
		}
		if (!player.isMoving())
		{
			player.setRunning();
			player.getAI().setIntentionMoveTo(next);
		}
		return (now - evening.stepSince) > STUCK_TIME ? -1 : 0;
	}

	private static Drive shop(Player player, Evening evening, long now)
	{
		if ((now - evening.stageSince) > STAGE_TIME)
		{
			finish(player, evening, "the way to the fisherman took too long");
			return Drive.DONE;
		}
		if (!player.isInsideRadius2D(evening.npc, NEAR))
		{
			if (walk(player, evening, now) >= 0)
			{
				return Drive.LEADS;
			}
			if (evening.rode)
			{
				finish(player, evening, "cannot reach the fisherman");
				return Drive.DONE;
			}
			// Далеко или не пройти: в другой город — как все, за плату телепортом.
			evening.rode = true;
			if (!PhantomHunterManager.payTrip(player, evening.npc.getLocation()))
			{
				finish(player, evening, "no money for the gatekeeper");
				return Drive.DONE;
			}
			player.teleToLocation(counter(player, evening.npc), false);
			return Drive.LEADS;
		}
		player.stopMove(null);
		final String refused = buy(player, evening);
		if (refused != null)
		{
			finish(player, evening, refused);
			return Drive.DONE;
		}
		stage(player, evening, Stage.SHORE, now);
		prepare(player, evening);
		return Drive.LEADS;
	}

	/** Вечер кончен: улов — рыбаку, без улова сразу по домам. */
	private static Drive pack(Player player, Evening evening, String why, long now)
	{
		if (catches(player).isEmpty())
		{
			finish(player, evening, why);
			return Drive.DONE;
		}
		stage(player, evening, Stage.SELL, now);
		prepare(player, evening);
		return Drive.LEADS;
	}

	/** Срок вечера был назначен и вышел: пока отбивался от монстра, новый не назначаем. */
	private static boolean timeUp(Evening evening, long now)
	{
		return (evening.trip.until() > 0) && (now >= evening.trip.until());
	}

	private static Drive shore(Player player, Evening evening, long now)
	{
		if (timeUp(evening, now))
		{
			return pack(player, evening, "time is up", now);
		}
		final int way = walk(player, evening, now);
		if ((way < 0) || ((now - evening.stageSince) > STAGE_TIME))
		{
			finish(player, evening, evening.shore == null ? "no free place at the water" : "cannot reach the water");
			return Drive.DONE;
		}
		if (way == 0)
		{
			return Drive.LEADS;
		}
		player.stopMove(null);
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		AutoUseTaskManager.getInstance().stopAutoUseTask(player);
		final int left = PhantomFishingModel.periodLeft(GameTimeTaskManager.getInstance().getGameTime());
		final long until = evening.trip.until() > now ? evening.trip.until() : now + (Math.min(PhantomHuntersConfig.HUNTER_FISHING_MINUTES, left) * 60000L);
		evening.trip = evening.trip.fishing(until);
		stage(player, evening, Stage.FISH, now);
		LOGGER.info("PhantomFishing: " + player.getName() + " fishes at " + player.getX() + ", " + player.getY() + ", " + player.getZ() + " for " + ((until - now) / 60000) + " min.");
		startPole(player, evening);
		return Drive.LEADS;
	}

	private static Drive fish(Player player, Evening evening, long now)
	{
		if (evening.over != null)
		{
			final String why = evening.over;
			stopPole(evening);
			reelIn(player);
			arm(player, evening);
			LOGGER.info("PhantomFishing: " + player.getName() + " packs up: " + why + ", " + evening.trip.caught() + " caught.");
			return pack(player, evening, why, now);
		}
		if (evening.pole == null)
		{
			startPole(player, evening);
		}
		if (now >= evening.companyAt)
		{
			evening.companyAt = now + 10000;
			for (Player live : World.getVisibleObjectsInRange(player, Player.class, COMPANY_RANGE))
			{
				if (live.isSitting() && PhantomNear.getInstance().isLive(live) && !PhantomRelations.getInstance().isEnemy(player, live))
				{
					PhantomChat.getInstance().hunterEvent(player, live, "FISHING_COMPANY", "ты сидишь с удочкой у воды, а " + live.getName() + " сел(а) рядом с тобой за компанию. Скажи одну короткую спокойную реплику", line(COMPANY_LINES), 1200000);
					break;
				}
			}
		}
		return Drive.LEADS;
	}

	private static Drive monster(Player player, Evening evening, long now)
	{
		if (player.isInCombat() && ((now - evening.stageSince) < FIGHT_TIME))
		{
			return Drive.LEADS;
		}
		AutoUseTaskManager.getInstance().stopAutoUseTask(player);
		player.setTarget(null);
		// В бою мог отбежать от своего места.
		stage(player, evening, Stage.SHORE, now);
		prepare(player, evening);
		return Drive.LEADS;
	}

	private static Drive sell(Player player, Evening evening, long now)
	{
		if (!player.isInsideRadius2D(evening.npc, NEAR) && (walk(player, evening, now) == 0) && ((now - evening.stageSince) < STAGE_TIME))
		{
			return Drive.LEADS;
		}
		// Не дошёл — улов останется в сумке и уйдёт с остальным хламом при следующем заходе в город.
		String why = "did not reach the fisherman";
		if (player.isInsideRadius2D(evening.npc, NEAR))
		{
			player.stopMove(null);
			final long paid = sellCatch(player);
			evening.trip = evening.trip.sold(paid);
			PhantomCompat.store(player);
			why = paid > 0 ? "sold the catch" : "the fisherman buys nothing";
		}
		finish(player, evening, why);
		return Drive.DONE;
	}

	// ---------- Деньги ----------

	private static boolean isCatch(int id)
	{
		for (int[] range : CATCH)
		{
			if ((id >= range[0]) && (id <= range[1]))
			{
				return true;
			}
		}
		return false;
	}

	private static List<Item> catches(Player player)
	{
		final List<Item> fish = new ArrayList<>();
		for (Item item : player.getInventory().getItems())
		{
			if (isCatch(item.getId()) && item.isSellable() && (item.getTemplate().getReferencePrice() > 1))
			{
				fish.add(item);
			}
		}
		return fish;
	}

	private static long count(Player player)
	{
		return catches(player).stream().mapToLong(Item::getCount).sum();
	}

	/** Рыбак берёт улов, как любой торговец, за полцены. Каждая пачка — одна сделка с базой. */
	private static long sellCatch(Player player)
	{
		long total = 0;
		final List<Item> fish = catches(player);
		for (int from = 0; from < fish.size(); from += 20)
		{
			final List<Item> batch = fish.subList(from, Math.min(from + 20, fish.size()));
			final long[] counts = batch.stream().mapToLong(Item::getCount).toArray();
			long price = 0;
			for (int i = 0; i < counts.length; i++)
			{
				price += (batch.get(i).getTemplate().getReferencePrice() / 2L) * counts[i];
			}
			total += PhantomTownLedger.sellAll(player, batch, counts, price) ? price : 0;
		}
		return total;
	}

	/** Свои удочки: лучшая по силам. */
	private static Item bestRod(Player player)
	{
		Item best = null;
		for (Item item : player.getInventory().getItems())
		{
			if (isRod(item) && (rodGrade(item) >= 0) && (rodGrade(item) <= PhantomCompat.expertiseLevel(player)) && ((best == null) || (rodGrade(item) > rodGrade(best))))
			{
				best = item;
			}
		}
		return best;
	}

	private static int rodGrade(Item rod)
	{
		final int grade = rod.getId() - FIRST_ROD;
		return (grade >= 0) && (grade < GRADES) ? grade : -1;
	}

	/**
	 * Закупка у рыбака: удочка, первые уроки, наживка, заряды, на остаток — уроки дальше.
	 * Заряды рыбаки продают только за Sweet Fluid, поэтому их цена — как у обычных зарядов охотника, из GM-шопа.
	 * @return почему вечер сорвался или {@code null}
	 */
	private static String buy(Player player, Evening evening)
	{
		final PhantomTownRetail.Stall stall = new PhantomTownRetail.Stall((Merchant) evening.npc, List.of(evening.npc.getId() * 100));
		final long purse = budget(player);
		final long[] prices = new long[GRADES];
		for (int i = 0; i < GRADES; i++)
		{
			prices[i] = stall.unit(FIRST_ROD + i);
		}
		final Item own = bestRod(player);
		final int grade = PhantomFishingModel.rod(own == null ? -1 : rodGrade(own), PhantomCompat.expertiseLevel(player), prices, purse);
		if (grade < 0)
		{
			return "cannot afford a rod";
		}
		final boolean night = GameTimeTaskManager.getInstance().isNight();
		final int[] lures = night ? NIGHT_LURES : DAY_LURES;
		final int lure = lures[Rnd.get(lures.length)];
		final long lurePrice = stall.unit(lure);
		final int shot = FIRST_SHOT + grade;
		final long shotPrice = HunterShopPrices.buyPrice(shot);
		final long rodPrice = own != null ? 0 : prices[grade];
		if ((lurePrice <= 0) || ((rodPrice + lessons(player, 1).stream().mapToLong(PhantomCompat::skillAdena).sum() + (lurePrice * PhantomFishingModel.MIN_LURES)) > purse))
		{
			return "not enough money for the evening";
		}
		long left = purse;
		if ((own == null) && (stall.deal(player, FIRST_ROD + grade, rodPrice, 1, left) == null))
		{
			return "the rod was not sold";
		}
		left -= rodPrice;
		left -= learn(player, evening.npc, 1, left);
		if ((player.getSkillLevel(FISHING) <= 0) || (player.getSkillLevel(PhantomFishingModel.PUMPING) <= 0) || (player.getSkillLevel(PhantomFishingModel.REELING) <= 0))
		{
			evening.trip = evening.trip.paid(purse - left);
			return "has not learned to fish";
		}
		final int wanted = PhantomFishingModel.lures(PhantomHuntersConfig.HUNTER_FISHING_MINUTES);
		final long lureCount = Math.min(wanted - luresLeft(player, night), left / lurePrice);
		if ((lureCount > 0) && (stall.deal(player, lure, lurePrice, lureCount, left) != null))
		{
			left -= lureCount * lurePrice;
		}
		if (luresLeft(player, night) <= 0)
		{
			evening.trip = evening.trip.paid(purse - left);
			return "no lures";
		}
		final long shotCount = shotPrice <= 0 ? 0 : Math.min(PhantomFishingModel.shots(wanted) - player.getInventory().getInventoryItemCount(shot, -1), (left / 2) / shotPrice);
		if ((shotCount > 0) && player.getInventory().validateWeightByItemId(shot, shotCount) && (PhantomTownLedger.buy(player, evening.npc, shot, shotCount, shotCount * shotPrice) != null))
		{
			left -= shotCount * shotPrice;
		}
		left -= learn(player, evening.npc, PhantomFishingModel.skillCap(grade), left);
		evening.trip = evening.trip.paid(purse - left);
		save(player, evening);
		PhantomCompat.store(player);
		LOGGER.info("PhantomFishing: " + player.getName() + " is ready: " + (own == null ? "new " : "own ") + ItemData.getInstance().getTemplate(FIRST_ROD + grade).getName() + ", " + luresLeft(player, night) + (night ? " night" : "") + " lures, " + player.getInventory().getInventoryItemCount(shot, -1) + " shots, fishing skill " + player.getSkillLevel(EXPERTISE) + ", spent " + (purse - left) + " adena.");
		return null;
	}

	/** @return следующие уроки рыбака не выше этой ступени: сам навык, потом ступени по очереди; за другую плату, кроме адены, не учится */
	private static List<SkillLearn> lessons(Player player, int cap)
	{
		final List<SkillLearn> lessons = new ArrayList<>();
		for (SkillLearn learn : SkillTreeData.getInstance().getAvailableFishingSkills(player))
		{
			final int id = learn.getSkillId();
			if (((id == FISHING) || (((id == EXPERTISE) || (id == PhantomFishingModel.PUMPING) || (id == PhantomFishingModel.REELING)) && (learn.getSkillLevel() <= cap))) && (learn.getLevelUpSp() <= 0) && learn.getRequiredItems().stream().allMatch(item -> item.getId() == Inventory.ADENA_ID))
			{
				lessons.add(learn);
			}
		}
		lessons.sort(Comparator.comparingInt((SkillLearn learn) -> learn.getSkillId() == FISHING ? 0 : 1).thenComparingInt(SkillLearn::getSkillLevel));
		return lessons;
	}

	/**
	 * Уроки по ступени за раз: сначала адена уходит и пишется в базу, навыки — после, при аварии даром они не достанутся.
	 * @return сколько отдал
	 */
	private static long learn(Player player, Npc npc, int cap, long budget)
	{
		long spent = 0;
		for (int step = 0; step < LESSONS; step++)
		{
			long price = 0;
			final List<Skill> skills = new ArrayList<>();
			for (SkillLearn learn : lessons(player, cap))
			{
				final Skill skill = SkillData.getInstance().getSkill(learn.getSkillId(), learn.getSkillLevel());
				final long cost = PhantomCompat.skillAdena(learn);
				if ((skill != null) && (cost <= (budget - spent - price)))
				{
					skills.add(skill);
					price += cost;
				}
			}
			if (skills.isEmpty() || ((price > 0) && !PhantomCompat.reduceAdena(player, ItemProcessType.FEE, price, npc, false)))
			{
				break;
			}
			final Item adena = player.getInventory().getAdenaInstance();
			if ((price > 0) && (adena != null))
			{
				adena.updateDatabase(true);
			}
			skills.forEach(skill -> player.addSkill(skill, true));
			spent += price;
		}
		return spent;
	}

	// ---------- Удочка и оружие ----------

	static boolean isRod(Item item)
	{
		return (item != null) && item.isWeapon() && (item.getTemplate().getItemType() == WeaponType.FISHINGROD);
	}

	private static boolean isLure(Item item)
	{
		return (item != null) && (item.getItemType() == EtcItemType.LURE);
	}

	/** Рыбацкое снаряжение — не хлам: удочка и остатки наживки ждут следующего вечера. */
	static boolean keeps(Player player, Item item)
	{
		return PhantomHobbies.keeps(item) || PhantomHuntersConfig.HUNTER_FISHING && (player.getSkillLevel(FISHING) > 0) && (isRod(item) || isLure(item) || ((item.getId() >= FIRST_SHOT) && (item.getId() < (FIRST_SHOT + GRADES))));
	}

	private static Item lure(Player player, boolean night)
	{
		for (Item item : player.getInventory().getItems())
		{
			if (isLure(item) && (item.isNightLure() == night))
			{
				return item;
			}
		}
		return null;
	}

	private static long luresLeft(Player player, boolean night)
	{
		long count = 0;
		for (Item item : player.getInventory().getItems())
		{
			count += isLure(item) && (item.isNightLure() == night) ? item.getCount() : 0;
		}
		return count;
	}

	/**
	 * Удочку и наживку в руки. Своё оружие записано в вечер раньше, чем снято.
	 * @return готов бросать
	 */
	private static boolean rig(Player player, Evening evening)
	{
		final Inventory bag = player.getInventory();
		final Item held = bag.getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		if (!isRod(held))
		{
			final Item rod = bestRod(player);
			if (rod == null)
			{
				return false;
			}
			final Item off = bag.getPaperdollItem(Inventory.PAPERDOLL_LHAND);
			evening.trip = evening.trip.armed(held == null ? 0 : held.getObjectId(), (off != null) && off.isArmor() ? off.getObjectId() : 0);
			save(player, evening);
			bag.equipItem(rod);
			evening.casting = false;
		}
		final Item hook = bag.getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		if (!isLure(hook) || (hook.isNightLure() != evening.nightLure))
		{
			final Item lure = lure(player, evening.nightLure);
			if (lure == null)
			{
				return false;
			}
			bag.equipItem(lure);
		}
		PhantomCompat.refreshExpertisePenalty(player);
		player.broadcastUserInfo();
		return true;
	}

	/** Вернуть своё оружие. Его нет — лучшее из сумки, только не удочку. */
	private static void arm(Player player, Evening evening)
	{
		final Inventory bag = player.getInventory();
		final Item held = bag.getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		if ((held != null) && !isRod(held))
		{
			evening.trip = evening.trip.armed(0, 0);
			return;
		}
		if ((held == null) && (evening.trip.weapon() == 0))
		{
			return;
		}
		Item weapon = evening.trip.weapon() == 0 ? null : bag.getItemByObjectId(evening.trip.weapon());
		if ((weapon == null) || !weapon.isWeapon() || isRod(weapon))
		{
			weapon = null;
			for (Item item : bag.getItems())
			{
				if (item.isWeapon() && !isRod(item) && (item.getTemplate().getCrystalType().getLevel() <= PhantomCompat.expertiseLevel(player)) && ((weapon == null) || (item.getTemplate().getReferencePrice() > weapon.getTemplate().getReferencePrice())))
				{
					weapon = item;
				}
			}
		}
		if (weapon != null)
		{
			bag.equipItem(weapon);
		}
		else if (held != null)
		{
			bag.unEquipItemInSlot(Inventory.PAPERDOLL_RHAND);
		}
		final Item shield = evening.trip.shield() == 0 ? null : bag.getItemByObjectId(evening.trip.shield());
		if ((shield != null) && !shield.isEquipped())
		{
			bag.equipItem(shield);
		}
		evening.trip = evening.trip.armed(0, 0);
		PhantomCompat.refreshExpertisePenalty(player);
		PhantomHunterOutfit.syncShots(player);
		PhantomHunterOutfit.setupCompanionCombat(player);
		player.broadcastUserInfo();
	}

	// ---------- Ужение ----------

	private static void startPole(Player player, Evening evening)
	{
		stopPole(evening);
		evening.over = null;
		evening.biting = false;
		evening.casting = false;
		evening.fails = 0;
		evening.nightLure = GameTimeTaskManager.getInstance().isNight();
		evening.pause = System.currentTimeMillis() + Rnd.get(1000, 4000);
		evening.pole = ThreadPool.scheduleAtFixedRate(() ->
		{
			try
			{
				synchronized (evening)
				{
					hold(player, evening, System.currentTimeMillis());
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "PhantomFishing: " + player.getName() + ": " + e.getMessage(), e);
				evening.over = "error";
				stopPole(evening);
			}
		}, 1000, 1000);
	}

	private static void stopPole(Evening evening)
	{
		final ScheduledFuture<?> pole = evening.pole;
		evening.pole = null;
		if (pole != null)
		{
			pole.cancel(false);
		}
	}

	/** Раз в секунду, пока удочка в руках: тянет, ждёт или забрасывает. Рыбаков единицы, поэтому у каждого свой таймер, а не общий тик. */
	private static void hold(Player player, Evening evening, long now)
	{
		if ((evening.trip.stage() != Stage.FISH) || (evening.pole == null) || (evening.over != null) || player.isDead() || (World.getPlayer(player.getObjectId()) != player) || (EVENINGS.get(player.getObjectId()) != evening))
		{
			return;
		}
		final Fishing combat = player.getFishCombat();
		if (combat != null)
		{
			evening.casting = false;
			if (!evening.biting)
			{
				evening.biting = true;
				evening.before = count(player);
				evening.nextPull = now + Rnd.get(300, 1200);
			}
			if ((now >= evening.nextPull) && !player.isCastingNow())
			{
				evening.nextPull = now + PULL_TIME;
				charge(player);
				final int id = PhantomFishingModel.pull(read(MODE, combat), read(DECEPTIVE, combat) == 1, Rnd.get(100));
				final Skill skill = SkillData.getInstance().getSkill(id, player.getSkillLevel(id));
				if (skill != null)
				{
					PhantomCompat.useMagic(player, skill, false, false);
				}
			}
			return;
		}
		if (player.isFishing())
		{
			evening.casting = false;
			evening.fails = 0;
			return;
		}
		if (evening.biting)
		{
			evening.biting = false;
			evening.pause = now + Rnd.get(2000, 6000);
			if (count(player) > evening.before)
			{
				evening.trip = evening.trip.fish();
				save(player, evening);
				LOGGER.fine("PhantomFishing: " + player.getName() + " catches a fish, " + evening.trip.caught() + " so far.");
				if (Rnd.get(4) == 0)
				{
					talk(player, "FISHING_CATCH", "ты рыбачишь и только что вытащил рыбу. Скажи одну короткую реплику", CATCH_LINES, 300000, now);
				}
			}
		}
		if (now < evening.pause)
		{
			return;
		}
		final String over = PhantomFishingModel.over(now, evening.trip.until(), GameTimeTaskManager.getInstance().isNight(), evening.nightLure, luresLeft(player, evening.nightLure), PhantomHunterOutfit.bagFull(player));
		if (over != null)
		{
			evening.over = over;
			return;
		}
		if (evening.casting && (++evening.fails >= FAILED_CASTS))
		{
			evening.over = "the bait does not reach the water";
			return;
		}
		cast(player, evening, now);
	}

	private static void cast(Player player, Evening evening, long now)
	{
		if (!rig(player, evening))
		{
			evening.over = "nothing to fish with";
			return;
		}
		final int turn = PhantomFishingShore.turn(WATER, player.getX(), player.getY(), player.getZ());
		if (turn < 0)
		{
			evening.over = "no water around";
			return;
		}
		player.setHeading(PhantomFishingShore.headingOf(turn));
		player.broadcastPacket(new StopMove(player));
		evening.casting = true;
		evening.pause = now + 3500;
		final Skill skill = SkillData.getInstance().getSkill(FISHING, 1);
		PhantomCompat.useMagic(player, skill, false, false);
	}

	/** Заряд удочки, как двойной клик живого: удваивает следующий рывок. */
	private static void charge(Player player)
	{
		final Item rod = player.getActiveWeaponInstance();
		final int grade = isRod(rod) ? rodGrade(rod) : -1;
		final Item shot = grade < 0 ? null : player.getInventory().getItemByItemId(FIRST_SHOT + grade);
		final IItemHandler handler = shot == null ? null : ItemHandler.getInstance().getHandler(shot.getEtcItem());
		if (handler != null)
		{
			handler.onItemUse(player, shot, false);
		}
	}

	private static int read(Field field, Fishing combat)
	{
		try
		{
			return field == null ? -1 : field.getInt(combat);
		}
		catch (IllegalAccessException e)
		{
			return -1;
		}
	}

	// ---------- Разговоры и сведения ----------

	private static String line(String[] lines)
	{
		return lines[Rnd.get(lines.length)];
	}

	/** Реплика вслух — только если рядом живой и вокруг тихо. */
	private static void talk(Player player, String kind, String what, String[] lines, long cooldown, long now)
	{
		for (Player live : World.getVisibleObjectsInRange(player, Player.class, COMPANY_RANGE * 2))
		{
			if (PhantomNear.getInstance().isLive(live))
			{
				if (PhantomQuiet.getInstance().allowed(player, kind, now))
				{
					PhantomChat.getInstance().hunterEvent(player, live, kind, what, line(lines), cooldown);
				}
				return;
			}
		}
	}

	/** Уже договорился с рыбаком: рейды, пати охотников и чужие затеи подождут. */
	static boolean busy(Player player)
	{
		return PhantomHobbies.busy(player) || EVENINGS.containsKey(player.getObjectId());
	}

	/** @return чем он занят, от его лица; не рыбачит — {@code null} */
	static String stateForBrain(Player player)
	{
		if (PhantomHobbies.busy(player))
		{
			return PhantomHobbies.state(player);
		}
		final Evening evening = EVENINGS.get(player.getObjectId());
		if (evening == null)
		{
			return null;
		}
		final String catched = evening.trip.caught() == 0 ? "пока ничего не поймал" : "поймал уже " + evening.trip.caught();
		return switch (evening.trip.stage())
		{
			case SHOP -> "решил вечером порыбачить, идёшь к рыбаку за удочкой и наживкой";
			case SHORE -> "идёшь с удочкой к воде порыбачить";
			case FISH -> "рыбачишь на берегу, " + catched + "; никуда не спешишь и не против поболтать";
			case MONSTER -> "рыбачил, а вытащил монстра, отбиваешься";
			case SELL -> "кончил рыбачить, " + catched + ", несёшь улов рыбаку";
		};
	}

	static boolean activity(StringBuilder sb, Player player)
	{
		if (PhantomHobbies.busy(player))
		{
			return PhantomHobbies.activity(sb, player);
		}
		final Evening evening = EVENINGS.get(player.getObjectId());
		if (evening == null)
		{
			return false;
		}
		final Trip trip = evening.trip;
		sb.append(",\"activity\":{\"kind\":\"fishing\",");
		FakePlayerBrain.field(sb, "title", "рыбалка").append(',');
		FakePlayerBrain.field(sb, "stage", trip.stage().name()).append(',');
		FakePlayerBrain.field(sb, "npc", evening.npc.getName()).append(",\"since\":").append(trip.started());
		sb.append(",\"caught\":").append(trip.caught()).append(",\"spent\":").append(trip.spent()).append(",\"earned\":").append(trip.earned()).append('}');
		return true;
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = FISHING}: отправить охотника на рыбалку сейчас, мимо жребия, настроения и суточной паузы. Дальше вечер идёт по-настоящему, смотреть строки PhantomFishing в логе.
	 * @return почему не пошёл или {@code null}
	 */
	static String selfTest(Player player)
	{
		if (!PhantomHuntersConfig.HUNTER_FISHING)
		{
			return "HunterFishing is off";
		}
		if (!_scanned)
		{
			return "shores are not found yet";
		}
		final String refused = refusal(player);
		return refused != null ? refused : begin(player, System.currentTimeMillis()) ? null : "no place to fish";
	}
}
