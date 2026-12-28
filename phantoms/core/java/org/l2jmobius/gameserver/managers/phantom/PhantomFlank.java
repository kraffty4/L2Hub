// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * Кинжал в пати (карточки классов, раздел 4.251): пока моба держит другой, заходит ему за спину и бьёт оттуда. Обходит коротко и не чаще раза в {@value #AGAIN} мс: моб, который вертится,
 * дороже удара в спину.
 */
final class PhantomFlank
{
	private static final long WALK = 2500;
	private static final long AGAIN = 8000;
	/** Дальше этого сперва подойти: заходить ещё рано. */
	private static final int NEAR = 300;
	private static final int GAP = 25;
	private static final Map<Integer, Walk> WALKS = new ConcurrentHashMap<>();

	/** Мирного моба обходит не дольше: повернулся, ушёл, не пройти — бьёт как есть. Считается с того, как подошёл. */
	private static final long SNEAK = 7000;
	/** Точка за спиной сместилась дальше этого — моб пошёл или повернулся: идти к новой. */
	private static final int MOVED = 40;

	/**
	 * @param life когда этот моб появился: номер у возрождённого прежний
	 * @param at когда пошёл; 0 — в прошлый раз было не пройти: проверить заново и на ходу
	 */
	private record Walk(int target, long life, long at, int x, int y)
	{
		boolean after(Monster mob)
		{
			return (target == mob.getObjectId()) && (life == mob.getSpawnTime());
		}
	}

	enum Sneak
	{
		/** Ещё обходит. */
		WALKS,
		/** Стоит за спиной и достаёт. */
		BEHIND,
		/** За спину не попасть. */
		GIVES_UP
	}

	private PhantomFlank()
	{
	}

	/** @return идёт за спину: бить на этом тике рано */
	static boolean goes(Player pawn, Creature target, long now)
	{
		if (!PhantomClassCards.enabled() || !pawn.isInParty() || !(target instanceof Monster mob) || !mob.isInCombat() || (PhantomHunterOutfit.victimOf(mob) == null) || (PhantomHunterOutfit.victimOf(mob) == pawn) || !dagger(pawn))
		{
			return false;
		}
		final Walk walk = WALKS.get(pawn.getObjectId());
		if ((walk != null) && walk.after(mob) && ((now - walk.at()) < AGAIN))
		{
			return pawn.isMoving() && ((now - walk.at()) < WALK);
		}
		if (pawn.isCastingNow() || pawn.isMovementDisabled() || (pawn.calculateDistance2D(mob) > NEAR) || behind(mob.getHeading(), mob.getX(), mob.getY(), pawn.getX(), pawn.getY()))
		{
			return false;
		}
		final Location back = back(pawn, mob);
		WALKS.put(pawn.getObjectId(), new Walk(mob.getObjectId(), mob.getSpawnTime(), now, back.getX(), back.getY()));
		if (!reachable(pawn, back))
		{
			return false;
		}
		walk(pawn, back);
		return true;
	}

	/** Обходит моба, который его ещё не заметил, чтобы открыть бой ударом в спину. */
	static Sneak sneak(Player pawn, Monster mob, long now)
	{
		final double distance = pawn.calculateDistance2D(mob);
		if ((distance <= (reach(pawn, mob) + GAP)) && behind(pawn, mob))
		{
			return Sneak.BEHIND;
		}
		final Walk old = WALKS.get(pawn.getObjectId());
		final Walk walk = (old != null) && old.after(mob) ? old : null;
		if ((walk != null) && (distance <= NEAR) && ((now - walk.at()) > SNEAK))
		{
			return Sneak.GIVES_UP;
		}
		if (pawn.isCastingNow() || pawn.isMovementDisabled())
		{
			return Sneak.WALKS;
		}
		final Location back = back(pawn, mob);
		if ((walk == null) || (walk.at() == 0) || !pawn.isMoving() || (Math.hypot(back.getX() - walk.x(), back.getY() - walk.y()) > MOVED))
		{
			if (!reachable(pawn, back))
			{
				WALKS.put(pawn.getObjectId(), new Walk(mob.getObjectId(), mob.getSpawnTime(), 0, back.getX(), back.getY()));
				return Sneak.GIVES_UP;
			}
			walk(pawn, back);
		}
		// Пока далеко, время не идёт: до моба ещё бежать.
		WALKS.put(pawn.getObjectId(), new Walk(mob.getObjectId(), mob.getSpawnTime(), (walk == null) || (distance > NEAR) ? now : walk.at(), back.getX(), back.getY()));
		return Sneak.WALKS;
	}

	private static double reach(Player pawn, Monster mob)
	{
		return pawn.getTemplate().getCollisionRadius() + mob.getTemplate().getCollisionRadius() + GAP;
	}

	private static Location back(Player pawn, Monster mob)
	{
		final double back = Math.PI + radians(mob.getHeading());
		final double step = reach(pawn, mob);
		final int x = mob.getX() + (int) (Math.cos(back) * step);
		final int y = mob.getY() + (int) (Math.sin(back) * step);
		return new Location(x, y, GeoEngine.getInstance().getHeight(x, y, mob.getZ()));
	}

	private static boolean reachable(Player pawn, Location to)
	{
		return PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), pawn.getX(), pawn.getY(), pawn.getZ(), to.getX(), to.getY(), to.getZ(), pawn.getInstanceId());
	}

	private static void walk(Player pawn, Location to)
	{
		pawn.abortAttack();
		pawn.setRunning();
		pawn.getAI().setIntentionMoveTo(to);
	}

	static boolean behind(Player pawn, Creature target)
	{
		return behind(target.getHeading(), target.getX(), target.getY(), pawn.getX(), pawn.getY());
	}

	/** Стоит перед мордой, в передней четверти: удар в спину оттуда не проходит никогда. */
	static boolean front(Player pawn, Creature target)
	{
		return behind(target.getHeading() + 32768, target.getX(), target.getY(), pawn.getX(), pawn.getY());
	}

	/** Стоит в задней четверти: спина — 90 градусов, по 45 в каждую сторону. */
	static boolean behind(int heading, int mobX, int mobY, int x, int y)
	{
		final double angle = Math.atan2(y - mobY, x - mobX) - radians(heading) - Math.PI;
		return Math.cos(angle) >= Math.cos(Math.PI / 4);
	}

	private static double radians(int heading)
	{
		return (heading * 2 * Math.PI) / 65536;
	}

	private static boolean dagger(Player pawn)
	{
		final Item weapon = pawn.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return (weapon != null) && weapon.isWeapon() && ((WeaponType) weapon.getTemplate().getItemType()).name().contains("DAGGER");
	}
}
