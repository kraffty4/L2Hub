package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * Насколько тяжелы мобы спота (раздел 4.223): во сколько раз у них больше здоровья, чем у обычных, и сколько родни прибегает на помощь.
 * Считается по живому миру вместе с {@link PhantomPacks}: правки датапака и чужие сборки учитываются сами, в таблице спотов ничего хранить не надо.
 */
final class PhantomSpotWeights
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSpotWeights.class.getName());
	private static final int CELL = 2000;
	private static final int HEIGHT = 400;
	/** Больше стольких родичей на одном мобе не считаем: дальше всё равно не место для малой пачки. */
	private static final int MANY = 5;
	/** По стольким видам мобов уже видно, сколько здоровья на уровне обычно. */
	private static final int KINDS = 5;

	/**
	 * @param health во сколько раз здоровья больше обычного для уровня
	 * @param range докуда слышен зов о помощи
	 * @param callsAll клан ALL: на зов бегут все, у кого есть хоть какой-то клан
	 */
	record Mob(int x, int y, int z, int level, double health, int range, Set<Integer> clans, boolean callsAll, boolean undead)
	{
	}

	/** @param undead доля нежити: по ней лекарь бьёт сам */
	record Weight(double health, double kin, double undead)
	{
		double total()
		{
			// Хилый моб бьёт как обычный: места он не облегчает.
			return Math.max(1, health) * (1 + kin);
		}
	}

	private static volatile Map<HuntSpot, Weight> _weights = Map.of();
	/** Множитель здоровья по виду моба (npcId): во сколько раз больше обычного для уровня. */
	private static volatile Map<Integer, Double> _health = Map.of();

	private PhantomSpotWeights()
	{
	}

	/** Пока не посчитано — по совету гайда: место для пати втрое тяжелее обычного. */
	static Weight of(HuntSpot spot)
	{
		final Weight weight = _weights.get(spot);
		return weight != null ? weight : new Weight(spot.suits("party") ? 3 : 1, 0, 0);
	}

	/** @return во сколько раз этот моб здоровее обычного своего уровня; пока не посчитано — обычный */
	static double health(Monster monster)
	{
		return _health.getOrDefault(monster.getId(), 1.0);
	}

	/** Из фонового пересчёта {@link PhantomPacks}. */
	static void refresh(List<Monster> monsters, List<HuntSpot> spots)
	{
		// Толстым моба делает или умение (множитель к шаблону), или сам шаблон: у драконов Долины здоровье в десять раз больше ровесников. Поэтому мерка — обычный моб уровня:
		// середина по шаблонам, умноженная на самый частый множитель (в нём бонус телосложения).
		final Map<Integer, Double> ratios = new HashMap<>();
		final Map<Integer, List<Double>> bases = new HashMap<>();
		for (Monster monster : monsters)
		{
			if (!ratios.containsKey(monster.getId()))
			{
				final double base = Math.max(1, monster.getTemplate().getBaseHpMax());
				ratios.put(monster.getId(), monster.getMaxHp() / base);
				bases.computeIfAbsent(monster.getLevel(), level -> new ArrayList<>()).add(base);
			}
		}
		final double usual = usual(monsters.stream().map(monster -> ratios.get(monster.getId())).toList());
		final Map<Integer, Double> norms = new HashMap<>();
		final int everybody = NpcData.getInstance().getGenericClanId();
		final List<Mob> mobs = new ArrayList<>(monsters.size());
		final Map<Integer, Double> healths = new HashMap<>();
		for (Monster monster : monsters)
		{
			final Set<Integer> clans = monster.getTemplate().getClans();
			final double health = monster.getMaxHp() / (usual * norms.computeIfAbsent(monster.getLevel(), level -> norm(bases, level)));
			healths.putIfAbsent(monster.getId(), health);
			mobs.add(new Mob(monster.getX(), monster.getY(), monster.getZ(), monster.getLevel(), health, monster.getTemplate().getClanHelpRange(), clans == null ? Set.of() : clans, (clans != null) && clans.contains(everybody), monster.isUndead()));
		}
		final Map<Long, List<Mob>> grid = grid(mobs);
		final Map<Mob, Integer> kin = new HashMap<>();
		final Map<HuntSpot, Weight> weights = new HashMap<>();
		for (HuntSpot spot : spots)
		{
			final Weight weight = weigh(grid, kin, spot.entry.getX(), spot.entry.getY(), spot.entry.getZ(), spot.radius, spot.min, spot.max);
			// Убитые ждут респауна: число сглаживается с прошлым, как у стай. Всех перебили — помним прошлое.
			final Weight before = _weights.get(spot);
			final Weight known = weight == null ? before : before == null ? weight : new Weight((weight.health() + before.health()) / 2, (weight.kin() + before.kin()) / 2, (weight.undead() + before.undead()) / 2);
			if (known != null)
			{
				weights.put(spot, known);
			}
		}
		_weights = Map.copyOf(weights);
		_health = Map.copyOf(healths);
		LOGGER.info(PhantomSpotWeights.class.getSimpleName() + ": " + weights.size() + " of " + spots.size() + " spots weighed, up to 1.5: " + count(weights, 0, 1.5) + ", up to 3: " + count(weights, 1.5, 3) + ", up to 8: " + count(weights, 3, 8) + ", heavier: " + count(weights, 8, 1000) + ".");
	}

	private static long count(Map<HuntSpot, Weight> weights, double over, double upTo)
	{
		return weights.values().stream().filter(weight -> (weight.total() > over) && (weight.total() <= upTo)).count();
	}

	/** Самое частое отношение: столько здоровья у обычного моба. */
	static double usual(List<Double> ratios)
	{
		final Map<Long, Integer> counts = new HashMap<>();
		for (double ratio : ratios)
		{
			counts.merge(Math.round(ratio * 20), 1, Integer::sum);
		}
		return Math.max(1, counts.entrySet().stream().max(Map.Entry.<Long, Integer> comparingByValue().thenComparing(entry -> -entry.getKey())).map(Map.Entry::getKey).orElse(20L)) / 20.0;
	}

	/** Здоровье обычного моба этого уровня: середина по шаблонам. Видов мало — берутся и соседние уровни. */
	static double norm(Map<Integer, List<Double>> bases, int level)
	{
		final List<Double> near = new ArrayList<>();
		for (int far = 0; (far <= 5) && (near.size() < KINDS); far++)
		{
			near.addAll(bases.getOrDefault(level - far, List.of()));
			if (far > 0)
			{
				near.addAll(bases.getOrDefault(level + far, List.of()));
			}
		}
		Collections.sort(near);
		return near.isEmpty() ? 1 : near.get((near.size() - 1) / 2);
	}

	/** @return средний моб спота или {@code null}: никого нет */
	static Weight weigh(Map<Long, List<Mob>> grid, Map<Mob, Integer> kin, int x, int y, int z, int radius, int min, int max)
	{
		int count = 0;
		double health = 0;
		double relatives = 0;
		int undead = 0;
		for (List<Mob> cell : around(grid, x, y))
		{
			for (Mob mob : cell)
			{
				if ((mob.level() >= min) && (mob.level() <= max) && (Math.abs(mob.z() - z) <= HEIGHT) && (Math.hypot(mob.x() - x, mob.y() - y) <= radius))
				{
					count++;
					health += mob.health();
					undead += mob.undead() ? 1 : 0;
					relatives += kin.computeIfAbsent(mob, key -> kin(grid, key));
				}
			}
		}
		return count == 0 ? null : new Weight(health / count, relatives / count, (double) undead / count);
	}

	/** Сколько родни услышит моба. */
	static int kin(Map<Long, List<Mob>> grid, Mob mob)
	{
		if (mob.clans().isEmpty() || (mob.range() <= 0))
		{
			return 0;
		}
		int kin = 0;
		for (List<Mob> cell : around(grid, mob.x(), mob.y()))
		{
			for (Mob other : cell)
			{
				if ((other != mob) && (Math.abs(other.z() - mob.z()) <= HEIGHT) && (Math.hypot(other.x() - mob.x(), other.y() - mob.y()) <= mob.range()) && (mob.callsAll() ? !other.clans().isEmpty() : other.clans().stream().anyMatch(mob.clans()::contains)) && (++kin >= MANY))
				{
					return kin;
				}
			}
		}
		return kin;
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

	/** Своя клетка и соседние: и радиус спота, и дальность зова меньше клетки. */
	private static List<List<Mob>> around(Map<Long, List<Mob>> grid, int x, int y)
	{
		final List<List<Mob>> around = new ArrayList<>();
		final int cx = Math.floorDiv(x, CELL);
		final int cy = Math.floorDiv(y, CELL);
		for (int i = cx - 1; i <= (cx + 1); i++)
		{
			for (int j = cy - 1; j <= (cy + 1); j++)
			{
				around.add(grid.getOrDefault(cell(i, j), List.of()));
			}
		}
		return around;
	}

	private static long cell(int x, int y)
	{
		return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
	}
}
