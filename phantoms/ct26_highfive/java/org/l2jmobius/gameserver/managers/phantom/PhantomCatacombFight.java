// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Решение перед следующим ударом. Все величины здоровья и маны в единицах самого участника. */
final class PhantomCatacombFight
{
	private PhantomCatacombFight()
	{
	}

	/** High Five, stats/npcs/21100 и 21200. Две линии одной силы атаки в каждом диапазоне уровней.
	 * Номера из таблиц спавна, не из отображаемого имени. Остальные цели проверяем по соседям и потерям. */
	static boolean groupOnly(int npcId)
	{
		return ((npcId >= 21166) && (npcId <= 21186)) ||  // Lith и Lilim
			((npcId >= 21187) && (npcId <= 21207)); // Gigant и Nephilim
	}

	enum Act
	{
		ATTACK, REST, WAIT, WITHDRAW, LEAVE
	}

	record Choice(Act act, int id, int count)
	{
		private Choice(Act act)
		{
			this(act, 0, 0);
		}
	}

	record Enemy(int id, Point at, Point spawn, int aggro, int chase, double hp, boolean ours, boolean busy,
		boolean reachable, boolean strong)
	{
		boolean returns(Point shelter)
		{
			return (chase <= 0) || (shelter == null) || (spawn.distance(shelter) >= chase);
		}
	}

	/** Урон, замеченный в прошедшей схватке. Не переносить между залами и составами. */
	static final class Pace
	{
		private double _hit;
		private double _cost;
		private double _dealt;
		private long _elapsed;

		void sample(long elapsed, int count, double lostHp, double spentMp, double dealt)
		{
			if ((elapsed <= 0) || (count <= 0) || !Double.isFinite(lostHp) || !Double.isFinite(spentMp)
				|| !Double.isFinite(dealt) || (lostHp < 0) || (spentMp < 0) || (dealt < 0))
			{
				return;
			}
			final double scale = 1000.0 / elapsed;
			// Худшую потерю оставляем до выхода из зала. Два противника не считаются одним.
			_hit = Math.max(_hit, (lostHp / count) * scale);
			_cost = Math.max(_cost, (spentMp / count) * scale);
			// Добивание снимает только остаток HP. Считаем весь урон за время с выбранной
			// целью, включая такты без попаданий. Дорога, сбор вещей и отдых сюда не входят.
			_dealt += dealt;
			_elapsed += elapsed;
		}

		double damage()
		{
			return _elapsed > 0 ? (_dealt * 1000.0) / _elapsed : 0;
		}
	}

	/** Путь до проверенной точки по уже пройденным сегментам. Время отклика берём с запасом на два решения. */
	record Member(double hp, double maxHp, double mp, double maxMp, boolean caster, boolean healer,
		double speed, double backtrack, Pace pace)
	{
		boolean fits(int count, double duration, double delay)
		{
			if (!Double.isFinite(speed) || (speed <= 0) || !Double.isFinite(backtrack) || (backtrack < 0)
				|| !(maxHp > 0) || !(hp > 0) || !(mp >= 0) || !(maxMp >= 0))
			{
				return false;
			}
			final double escape = (backtrack / speed) + (2 * delay);
			final double hpReserve = (maxHp * .30) + (pace._hit * count * escape);
			final double mpReserve = (healer ? .25 : caster ? .15 : 0) * maxMp;
			return (hp > (hpReserve + (pace._hit * count * duration))) &&
				((!healer && !caster) || (mp > (mpReserve + (pace._cost * count * (duration + escape)))));
		}
	}

	/** Влияние всех видимых противников, в том числе за соседним контуром на том же этаже. */
	private static boolean touched(Area area, Enemy mob, List<Point> trail)
	{
		if (!area.onFloor(mob.at().z()) || (mob.aggro() <= 0) || !mob.reachable())
		{
			return false;
		}
		Point previous = trail.getFirst();
		for (Point point : trail)
		{
			final double dx = point.x() - previous.x();
			final double dy = point.y() - previous.y();
			final double length2 = (dx * dx) + (dy * dy);
			final double t = length2 == 0 ? 0 : Math.clamp((((mob.at().x() - previous.x()) * dx) +
				((mob.at().y() - previous.y()) * dy)) / length2, 0.0, 1.0);
			if (Math.hypot(mob.at().x() - previous.x() - (t * dx), mob.at().y() - previous.y() - (t * dy)) <= mob.aggro())
			{
				return true;
			}
			previous = point;
		}
		return false;
	}

	/** Проверка пути для сбора и отхода. Уже преследующие учитываются в потерях, новых не зовём. */
	static boolean quiet(Area area, List<Point> path, List<Enemy> seen)
	{
		if (path.isEmpty())
		{
			return false;
		}
		for (Enemy mob : seen)
		{
			if ((mob.hp() > 0) && !mob.ours() && !mob.busy() && touched(area, mob, path))
			{
				return false;
			}
		}
		return true;
	}

	/** Свободному участнику во время боя разрешён только подбор без шага. */
	static boolean collect(Area area, Point here, Point item, List<Enemy> seen, boolean defending, boolean inReach)
	{
		return area.onFloor(here.z()) && area.onFloor(item.z()) &&
			(defending ? inReach : quiet(area, List.of(here, item), seen));
	}

	/** Уже пройденный отрезок не мешает отходу. Проверяем от текущего положения до следующей точки и дальше. */
	static boolean quiet(Area area, Point here, List<Point> path, int next, List<Enemy> seen)
	{
		if ((next < 0) || (next > path.size()) || path.isEmpty() || !area.onFloor(here.z()))
		{
			return false;
		}
		final List<Point> remaining = new ArrayList<>();
		remaining.add(here);
		remaining.addAll(path.subList(next, path.size()));
		return quiet(area, remaining, seen);
	}

	/** В trail только достигнутые точки, начиная с безопасной. В бой не идём по обещанию одной лишь геодаты. */
	static Choice choose(Area area, List<Point> trail, List<Enemy> seen, List<Member> group, double delay)
	{
		if (trail.isEmpty() || group.isEmpty() || !Double.isFinite(delay) || (delay <= 0))
		{
			return new Choice(Act.LEAVE);
		}
		final Point here = trail.getLast();
		final List<Enemy> engaged = new ArrayList<>();
		final List<Enemy> free = new ArrayList<>();
		for (Enemy mob : seen)
		{
			if (!(mob.hp() > 0))
			{
				continue;
			}
			if (mob.ours())
			{
				if (!mob.reachable() || !area.onFloor(mob.at().z()) || ((group.size() == 1) && mob.strong()))
				{
					return new Choice(Act.WITHDRAW);
				}
				engaged.add(mob);
			}
			else if (area.contains(mob.at()) && mob.reachable() && !mob.busy())
			{
				free.add(mob);
			}
		}
		final boolean defending = !engaged.isEmpty();
		final List<Enemy> targets = defending ? engaged : free;
		targets.sort((a, b) -> Double.compare(defending ? a.hp() : here.distance(a.at()), defending ? b.hp() : here.distance(b.at())));
		final double damage = group.stream().mapToDouble(m -> m.pace().damage()).sum();
		for (Enemy target : targets)
		{
			if (!defending && target.strong() && (group.size() == 1))
			{
				continue;
			}
			final List<Point> path = new ArrayList<>(trail);
			if (!defending)
			{
				path.add(target.at());
			}
			int count = 0;
			double life = 0;
			boolean risk = false;
			for (Enemy mob : seen)
			{
				if ((mob.hp() <= 0) || ((target != mob) && !mob.ours() && (mob.busy() || !touched(area, mob, path))))
				{
					continue;
				}
				if (!defending && (mob.returns(trail.getFirst()) || !area.contains(mob.at()) || ((group.size() == 1) && mob.strong())))
				{
					risk = true;
					break;
				}
				count++;
				life += mob.hp();
			}
			if (risk || (!defending && (count > 1) && !(damage > 0)))
			{
				continue;
			}
			// Защищаясь, проверяем, хватит ли времени добить ближайшую к гибели цель и выйти.
			// Входящий урон считают от всех. До добровольного боя оцениваем всю пачку.
			final double duration = damage > 0 ? ((defending ? target.hp() : life) / damage) : delay;
			boolean enough = true;
			for (Member m : group)
			{
				if (!m.fits(count, duration, delay))
				{
					enough = false;
					break;
				}
			}
			if (enough)
			{
				return new Choice(Act.ATTACK, target.id(), count);
			}
			if (defending)
			{
				return new Choice(Act.WITHDRAW);
			}
		}
		if (defending)
		{
			return new Choice(Act.WITHDRAW);
		}
		for (Member m : group)
		{
			if (!m.fits(1, delay, delay))
			{
				return new Choice(Act.REST);
			}
		}
		return new Choice(Act.WAIT);
	}
}
