// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Mate;

/**
 * Стая у входа (ключ {@code HunterPackSpots}, раздел 4.217). Гейткипер высаживает охотника в центр спота. Пока до этой точки достают не больше одного агрессивного моба, одиночка гибнет в 14–19 % прилётов,
 * от двух — в 48–75 %, и больше половины из них в первую же минуту: за первыми двумя бежит их клан (прогон 2026-12-23, 4434 одиночных прилёта на споты 40+). Одиночка такие споты не берёт, пати — только те, что ей по силам ({@link PhantomPackPower}, раздел 4.223).
 * Число мобов считается по живому миру в фоне, а не в генераторе: так в счёт идут настоящая дальность агрессии (её режет {@code MaxAggroRange}), пачки событий и правки датапака.
 */
final class PhantomPacks
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPacks.class.getName());
	/** Столько агрессивных мобов у входа — не для одиночки. */
	static final int SOLO = 2;
	/** Моб этажом выше или ниже точку входа не видит. */
	private static final int HEIGHT = 350;
	private static final int CELL = 2000;
	private static final long REFRESH = 600000;

	/** Место моба: точка спавна, а у бродячих по территории — где он стоит сейчас. */
	record Mob(int x, int y, int z, int range)
	{
	}

	private static volatile Map<HuntSpot, Double> _packs = Map.of();
	private static volatile Set<HuntSpot> _raidRooms = Set.of();
	private static volatile long _nextAt;
	/** Самопроверка PACKHALF: правило действует на половину охотников, чтобы сравнить их в одном мире. */
	private static volatile boolean _half;
	private static volatile boolean _listed;
	/** Самопроверка PACKALL: каким пачкам открыты закрытые одиночке места. */
	private static final Map<String, List<Kind>> SAMPLES = Map.of("два мага", List.of(Kind.MAGE, Kind.MAGE), "воин и лекарь", List.of(Kind.WARRIOR, Kind.HEALER), "танк, лекарь, воин", List.of(Kind.TANK, Kind.HEALER, Kind.WARRIOR),
		"пятеро", List.of(Kind.TANK, Kind.HEALER, Kind.WARRIOR, Kind.MAGE, Kind.BUFFER), "девять", List.of(Kind.TANK, Kind.HEALER, Kind.ELDER, Kind.BUFFER, Kind.BARD, Kind.WARRIOR, Kind.WARRIOR, Kind.MAGE, Kind.MAGE));

	private static final double PACK_WEIGHT = 2;

	private PhantomPacks()
	{
	}

	/** Из общего тика: раз в десять минут пересчитать в фоне. */
	static void control(long now)
	{
		// Строка самопроверки остаётся в настройках, поэтому половина переживает и перезапуск мира.
		_half = "PACKHALF".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		// Доля нежити и толщина мобов нужны и карточкам классов.
		if (!(PhantomHuntersConfig.HUNTER_PACK_SPOTS || PhantomHuntersConfig.HUNTER_SPOT_LOAD || PhantomClassCards.enabled()) || (now < _nextAt))
		{
			return;
		}
		_nextAt = now + REFRESH;
		ThreadPool.execute(PhantomPacks::refresh);
	}

	/** Ему или его пати здесь делать нечего. Раскладка (HunterSpotLoad) без этой защиты разводит пешек и по опасным местам: смертей вдвое больше (прогон 2026-12-24), поэтому включает её сама. */
	static boolean avoid(Player player, HuntSpot spot)
	{
		if (!(PhantomHuntersConfig.HUNTER_PACK_SPOTS || PhantomHuntersConfig.HUNTER_SPOT_LOAD) || (_half && !inHalf(player.getName())))
		{
			return false;
		}
		return deadly(player, spot);
	}

	/** То же без оглядки на ключ: раскладка по спотам (4.218) в стаю не ведёт никогда. Пачка идёт, если потянет: до 1.7.5 запрет снимала любая пати, и двое магов летели в Tower of Insolence. */
	static boolean deadly(Player player, HuntSpot spot)
	{
		return _raidRooms.contains(spot) || beyond(player, spot) || (deadly(spot) && !(player.isInParty() && !PhantomLandings.deadly(spot, true, System.currentTimeMillis()) && judge(player, spot).fits()));
	}

	/** Мобы спокойные, у входа никого, но толстые: стаи нет, а пачке не по силам. Живьём 2026-12-24 пятеро с силой 5 шли на Divinity весом 79 и теряли ведущего в первую минуту. */
	private static boolean beyond(Player player, HuntSpot spot)
	{
		return player.isInParty() && (PhantomSpotWeights.of(spot).total() >= PACK_WEIGHT) && !judge(player, spot).fits();
	}

	/** {@link #avoid} для другого потока ({@link PhantomTownRoads}): кто в пати, снято здесь, в тике. */
	static Predicate<HuntSpot> closed(Player player)
	{
		if (!(PhantomHuntersConfig.HUNTER_PACK_SPOTS || PhantomHuntersConfig.HUNTER_SPOT_LOAD) || (_half && !inHalf(player.getName())))
		{
			return spot -> false;
		}
		final List<Mate> mates = player.isInParty() ? List.copyOf(PhantomPartyRoster.near(player, System.currentTimeMillis())) : null;
		return spot -> _raidRooms.contains(spot) || (deadly(spot) && ((mates == null) || PhantomLandings.deadly(spot, true, System.currentTimeMillis()) || !judge(mates, spot).fits()));
	}

	private static PhantomPackPower.Verdict judge(Player player, HuntSpot spot)
	{
		return judge(PhantomPartyRoster.near(player, System.currentTimeMillis()), spot);
	}

	private static PhantomPackPower.Verdict judge(List<Mate> mates, HuntSpot spot)
	{
		final long now = System.currentTimeMillis();
		final PhantomSpotWeights.Weight weight = PhantomSpotWeights.of(spot);
		return PhantomPackPower.judge(mates, new PhantomPackPower.Place(weight.total(), weight.health(), pack(spot), PhantomLandings.deadly(spot, false, now), spot.level, weight.undead()), PhantomSupport.freeBuffs(), PhantomPartyConfig.PHANTOM_PARTY_MIND);
	}

	/** Для журнала: почему пачке сюда можно или нельзя. */
	static String why(Player player, HuntSpot spot)
	{
		final PhantomPackPower.Verdict verdict = judge(player, spot);
		return String.format(Locale.ROOT, "power %.1f for weight %.1f, hands %d for load %d", verdict.power(), PhantomSpotWeights.of(spot).total(), verdict.hands(), verdict.load());
	}

	/** В тесном зале место высадки бывает пустым, а за первым мобом подтягиваются соседи. */
	private static boolean heavyRoom(HuntSpot spot)
	{
		return spot.interior && (PhantomSpotWeights.of(spot).total() >= PhantomPackPower.HEAVY);
	}

	/** Одиночке здесь делать нечего: стая у входа, тяжёлый зал или частые смерти после прибытия. */
	static boolean deadly(HuntSpot spot)
	{
		return (pack(spot) >= SOLO) || _raidRooms.contains(spot) || heavyRoom(spot) || PhantomLandings.deadly(spot, false, System.currentTimeMillis());
	}

	/** Место для пачки: одиночке закрыто или мобы там вдвое тяжелее обычных. */
	static boolean needsPack(HuntSpot spot)
	{
		return deadly(spot) || (PhantomSpotWeights.of(spot).total() >= PACK_WEIGHT);
	}

	/** Для выбора из одних опасных: место по силам лучше любого другого, а место, где гибнут, хуже любой стаи. */
	static double risk(Player player, HuntSpot spot)
	{
		if (!deadly(player, spot))
		{
			return 0;
		}
		final double risk = risk(spot);
		return (heavyRoom(spot) || beyond(player, spot)) ? Math.max(risk, PhantomSpotWeights.of(spot).total()) : risk;
	}

	private static double risk(HuntSpot spot)
	{
		return _raidRooms.contains(spot) ? Double.POSITIVE_INFINITY : pack(spot) + (PhantomLandings.deadly(spot, false, System.currentTimeMillis()) ? 100 : 0);
	}

	/** Сколько агрессивных мобов достают до входа; пока не посчитано — 0. */
	static double pack(HuntSpot spot)
	{
		return _packs.getOrDefault(spot, 0.0);
	}

	/** Чьи прилёты идут в счёт {@link PhantomLandings}: в PACKHALF — только тех, на кого правило действует, иначе места закрывали бы смерти другой половины. */
	static boolean counted(Player player)
	{
		return !_half || inHalf(player.getName());
	}

	static boolean inHalf(String name)
	{
		return (name.hashCode() & 1) == 0;
	}

	static void selfTest(String name)
	{
		LOGGER.info("SelfTest " + name + ": " + (PhantomHuntersConfig.HUNTER_PACK_SPOTS ? "" : "WRONG, HunterPackSpots is off; ") + "done, the rule is on for " + (_half ? "a half" : "everybody") + ", dangerous spots " + _packs.values().stream().filter(pack -> pack >= SOLO).count() + " of " + _packs.size() + ".");
	}

	private static void list(List<HuntSpot> spots)
	{
		for (HuntSpot spot : spots)
		{
			if (!deadly(spot))
			{
				continue;
			}
			final PhantomSpotWeights.Weight weight = PhantomSpotWeights.of(spot);
			final PhantomPackPower.Place place = new PhantomPackPower.Place(weight.total(), weight.health(), pack(spot), false, spot.level, weight.undead());
			final List<String> open = new ArrayList<>();
			for (Map.Entry<String, List<Kind>> sample : new TreeMap<>(SAMPLES).entrySet())
			{
				final List<Mate> mates = sample.getValue().stream().map(kind -> new Mate(0, kind, Math.min(85, spot.level + 1), false, true, kind == Kind.TANK, false, false, false, false, false)).toList();
				if (!_raidRooms.contains(spot) && PhantomPackPower.judge(mates, place, false, PhantomPartyConfig.PHANTOM_PARTY_MIND).fits())
				{
					open.add(sample.getKey());
				}
			}
			LOGGER.info(String.format(Locale.ROOT, "SelfTest PACKALL: spot %d | %s | %s | entrance %.1f | health %.1f | kin %.1f | undead %.0f%% | weight %.1f | %s", spot.level, spot.region, spot.name, pack(spot), weight.health(), weight.kin(), weight.undead() * 100, weight.total(), open.isEmpty() ? "-" : String.join("; ", open)));
		}
	}

	/** Место обычной охоты не должно вести к боссу на том же ярусе. Рейд и его охрана считаются вместе. */
	private static boolean raidRoom(HuntSpot spot, List<Monster> raids)
	{
		return spot.interior && raids.stream().anyMatch(raid -> (Math.abs(raid.getZ() - spot.entry.getZ()) < HEIGHT) && (raid.calculateDistance2D(spot.entry) <= spot.radius));
	}

	private static void refresh()
	{
		try
		{
			final List<Mob> mobs = new ArrayList<>();
			final List<Monster> monsters = new ArrayList<>();
			final List<Monster> raids = new ArrayList<>();
			for (WorldObject object : World.getVisibleObjects())
			{
				if (!(object instanceof Monster monster) || (monster.getInstanceId() != 0))
				{
					continue;
				}
				if (monster.isRaid())
				{
					if (!monster.isDead())
					{
						raids.add(monster);
					}
					continue;
				}
				monsters.add(monster);
				if (monster.isAggressive() && (monster.getAggroRange() > 0))
				{
					final boolean home = (monster.getSpawn() != null) && (monster.getSpawn().getX() != 0);
					mobs.add(new Mob(home ? monster.getSpawn().getX() : monster.getX(), home ? monster.getSpawn().getY() : monster.getY(), home ? monster.getSpawn().getZ() : monster.getZ(), monster.getAggroRange()));
				}
			}
			final List<HuntSpot> spots = HuntSpotData.getInstance().getSpots();
			final Map<Long, List<Mob>> grid = grid(mobs);
			final Map<HuntSpot, Double> old = _packs;
			final Map<HuntSpot, Double> packs = new HashMap<>();
			final Set<HuntSpot> raidRooms = new HashSet<>();
			for (HuntSpot spot : spots)
			{
				if (raidRoom(spot, raids))
				{
					raidRooms.add(spot);
				}
				final int count = count(grid, spot.entry.getX(), spot.entry.getY(), spot.entry.getZ());
				// Убитые ждут респауна и в этот раз не посчитаны: число сглаживается с прошлым.
				final Double before = old.get(spot);
				packs.put(spot, before == null ? count : (before + count) / 2);
			}
			_raidRooms = Set.copyOf(raidRooms);
			_packs = Map.copyOf(packs);
			PhantomSpotWeights.refresh(monsters, spots);
			if ("PACKALL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) && !_listed)
			{
				_listed = true;
				list(spots);
			}
			PhantomPartyRoster.clean(System.currentTimeMillis());
			LOGGER.info(PhantomPacks.class.getSimpleName() + ": " + mobs.size() + " aggressive monsters, " + packs.values().stream().filter(pack -> pack >= SOLO).count() + " of " + packs.size() + " spots are deadly for a single hunter, " + PhantomLandings.closed(System.currentTimeMillis()) + " closed after deaths on landing.");
		}
		catch (Exception e)
		{
			LOGGER.warning(PhantomPacks.class.getSimpleName() + ": could not count: " + e);
		}
	}

	static Map<Long, List<Mob>> grid(List<Mob> mobs)
	{
		final Map<Long, List<Mob>> grid = new HashMap<>();
		for (Mob mob : mobs)
		{
			grid.computeIfAbsent(cell(Math.floorDiv(mob.x(), CELL), Math.floorDiv(mob.y(), CELL)), key -> new ArrayList<>()).add(mob);
		}
		return grid;
	}

	/** Дальше соседней клетки (2000) никто не бросается. */
	static int count(Map<Long, List<Mob>> grid, int x, int y, int z)
	{
		int count = 0;
		final int cx = Math.floorDiv(x, CELL);
		final int cy = Math.floorDiv(y, CELL);
		for (int i = cx - 1; i <= (cx + 1); i++)
		{
			for (int j = cy - 1; j <= (cy + 1); j++)
			{
				for (Mob mob : grid.getOrDefault(cell(i, j), List.of()))
				{
					if ((Math.abs(mob.z() - z) <= HEIGHT) && (Math.hypot(mob.x() - x, mob.y() - y) < mob.range()))
					{
						count++;
					}
				}
			}
		}
		return count;
	}

	private static long cell(int x, int y)
	{
		return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
	}
}
