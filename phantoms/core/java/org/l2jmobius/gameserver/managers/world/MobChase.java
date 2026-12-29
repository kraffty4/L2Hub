// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.function.Predicate;

import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompat;

/**
 * Возврат после погони. Один экземпляр на моба, а не на территорию: сосед из того же Spawn
 * может появиться в другом углу, пока этот дерётся. Вызовы из AI трёх старых хроник.
 */
public final class MobChase
{
	private static final int ARRIVAL = 40;
	private static final int FLOOR = 64;
	private static final long STUCK_MS = 12000;
	private static final long MAX_MS = 120000;

	private volatile Location _home;
	private volatile Location _destination;
	private long _started;
	private long _moved;
	private int _x;
	private int _y;

	/** Только при настоящем появлении или респауне, телепорт цели дом не меняет. */
	public void born(int x, int y, int z)
	{
		_home = new Location(x, y, z);
		_destination = null;
	}

	public Location home()
	{
		return _home;
	}

	/** Для квестовых и событийных вызовов без исходного файла границы задаёт сам сценарий. */
	public static boolean field(String file)
	{
		if ((file == null) || file.isBlank() || file.equals("None"))
		{
			return false;
		}
		final int start = 1 + Math.max(file.lastIndexOf('/'), file.lastIndexOf('\\'));
		return !file.substring(start).equalsIgnoreCase("KrateisCube.xml");
	}

	static int limit(int common, int local)
	{
		return local > 0 ? Math.min(common, local) : common;
	}

	/** Для открытого мира. Пограничная точка разрешена. Изменение MaxDriftRange не расширяет погоню. */
	public boolean outside(Attackable actor, int local)
	{
		final int range = limit(NpcConfig.AGGRO_DISTANCE_CHECK_RANGE, local);
		return (_home != null) && (range > 0) && (actor.getClass() == Monster.class) && actor.canReturnToSpawnPoint()
			&& !actor.isCoreAIDisabled() && !actor.isFakePlayer() && !actor.isWalker() && !actor.isRaid() && !actor.isMinion()
			&& (actor.getInstanceId() == 0) && (actor.calculateDistance2D(_home) > range);
	}

	public boolean returning()
	{
		return _destination != null;
	}

	private static void clear(Attackable actor)
	{
		actor.clearAggroList();
		actor.getAttackByList().clear();
		actor.setTarget(null);
		if (NpcConfig.AGGRO_DISTANCE_CHECK_RESTORE_LIFE)
		{
			actor.setCurrentHp(actor.getMaxHp());
			actor.setCurrentMp(actor.getMaxMp());
		}
	}

	/** Движок хранит выделение и боевую цель раздельно. Не снимаем уже выбранную другую цель. */
	private static void release(Creature enemy, Attackable actor)
	{
		if ((enemy.getTarget() == actor) || (enemy.hasAI() && (PhantomCompat.attackTarget(enemy) == actor)))
		{
			enemy.abortAttack();
			if (enemy.getTarget() == actor)
			{
				enemy.abortCast();
				enemy.setTarget(null);
			}
			enemy.getAI().setIntentionActive();
		}
	}

	/** Ведущий и его охрана идут к одной точке. Отбой до очистки списка, чтобы не потерять нападавших. */
	public void leave(Attackable actor, Location home, Predicate<Player> driven)
	{
		if ((home == null) || returning() || actor.isAlikeDead())
		{
			return;
		}
		_started = _moved = System.currentTimeMillis();
		_x = actor.getX();
		_y = actor.getY();
		_destination = home;
		actor.abortAttack();
		actor.abortCast();
		for (Creature enemy : actor.getAggroList().keySet())
		{
			final Player player = enemy.asPlayer();
			if ((player != null) && !player.isAlikeDead() && driven.test(player))
			{
				release(player, actor);
				if ((enemy != player) && !enemy.isAlikeDead())
				{
					release(enemy, actor);
				}
			}
		}
		clear(actor);
		actor.setRunning();
		actor.getAI().setIntentionMoveTo(home);
	}

	/**
	 * Работает тем же тиком, что и погоня. У стены AI может перейти из MOVE_TO в ACTIVE,
	 * хотя до дома далеко. Повторяем приказ, при застревании возвращаем к точке рождения.
	 * @return в этот тик обычной агрессии нет
	 */
	public boolean tick(Attackable actor)
	{
		final Location goal = _destination;
		if (goal == null)
		{
			return false;
		}
		if (actor.isAlikeDead())
		{
			_destination = null;
			return true;
		}
		final long now = System.currentTimeMillis();
		if ((Math.abs(actor.getX() - _x) > ARRIVAL) || (Math.abs(actor.getY() - _y) > ARRIVAL))
		{
			_x = actor.getX();
			_y = actor.getY();
			_moved = now;
		}
		final Spawn spawn = actor.getSpawn();
		final int radius = spawn == null ? ARRIVAL : limit(NpcConfig.AGGRO_DISTANCE_CHECK_RANGE, spawn.getChaseRange());
		if ((actor.calculateDistance2D(goal) > Math.min(ARRIVAL, radius)) || (Math.abs(actor.getZ() - goal.getZ()) > FLOOR))
		{
			if (((now - _moved) < STUCK_MS) && ((now - _started) < MAX_MS))
			{
				if (!actor.isMoving())
				{
					actor.getAI().setIntentionMoveTo(goal);
				}
				return true;
			}
			actor.teleToLocation(goal, false);
		}
		clear(actor);
		_destination = null;
		actor.getAI().setIntentionActive();
		return true;
	}
}
