// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFight.Enemy;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** У земли нет второго броска. Персонаж подбирает уже созданную вещь через обычный метод игрока. */
final class PhantomCatacombGround
{
	private PhantomCatacombGround()
	{
	}

	private static Point at(Item item)
	{
		return new Point(item.getX(), item.getY(), item.getZ());
	}

	/** Защита на реальном дропе принадлежит тому, кому его назначил сервер. После её окончания
	 * отличить свой старый предмет от чужого уже нельзя, такие предметы оставляем. */
	static boolean allowed(Player member, Item item, Set<Integer> ids, PhantomCatacombDrops drops, long now)
	{
		if ((item == null) || !item.isSpawned() || (item.getCount() <= 0) || (item.getInstanceId() != 0) ||
			!drops.ground(at(item), Npc.RANDOM_ITEM_DROP_LIMIT, now) || PhantomCompat.ignoredAutoPickItems().contains(item.getId()) ||
			((item.getOwnerId() != 0) && !ids.contains(item.getOwnerId())) ||
			!ids.contains(member.getObjectId()) || !PhantomCatacombRun.controlled(member) || !member.isIn7sDungeon())
		{
			return false;
		}
		final var party = member.getParty();
		if (party == null ? ids.size() != 1 : (party.getMembers().size() != ids.size()) ||
			party.getMembers().stream().anyMatch(p -> !ids.contains(p.getObjectId()) || !PhantomCatacombRun.controlled(p)))
		{
			return false;
		}
		final var protection = item.getDropProtection();
		synchronized (protection)
		{
			final var owner = protection.getOwner();
			final Player credited = owner == null ? null : owner.asPlayer();
			if (!protection.isProtected() || (credited == null) || !ids.contains(credited.getObjectId()) || !protection.tryPickUp(member))
			{
				return false;
			}
		}
		final var inv = member.getInventory();
		return inv.validateCapacityByItemId(item.getId(), item.getCount()) && inv.validateWeightByItemId(item.getId(), item.getCount());
	}

	// PlayerAI.thinkPickUp → CreatureAI.maybeMoveToPawn для предмета.
	private static boolean inReach(Player p, Item item)
	{
		return p.isInsideRadius2D(item, 36 + p.getTemplate().getCollisionRadius());
	}

	static boolean pickup(List<Player> members, Set<Integer> ids, Area room, List<Enemy> enemies,
		PhantomCatacombDrops drops, long now)
	{
		return pickup(members, ids, room, enemies, drops, now, false);
	}

	/** Один сборщик за такт. Включая распределение по кругу, нельзя угадывать получателя заранее. */
	static boolean pickup(List<Player> members, Set<Integer> ids, Area room, List<Enemy> enemies,
		PhantomCatacombDrops drops, long now, boolean defending)
	{
		final var terrain = new PhantomCatacombGeo();
		Item selected = null;
		Player collector = null;
		double distance = Double.MAX_VALUE;
		for (Player p : members)
		{
			if (p.isMoving() || p.isSitting() || p.isAttackingNow() || p.isCastingNow() || p.isAllSkillsDisabled())
			{
				continue;
			}
			for (Item item : World.getVisibleObjectsInRange(p, Item.class, 950))
			{
				final double gap = p.calculateDistance2D(item);
				if ((gap >= distance) || (defending && !inReach(p, item)) || !allowed(p, item, ids, drops, now))
				{
					continue;
				}
				final Point start = PhantomCatacombWalk.position(p);
				final Point end = terrain.floor(at(item));
				if ((end == null) || (Math.abs(item.getZ() - end.z()) > 96) || !terrain.clear(start, end) ||
					!PhantomCatacombFight.collect(room, start, end, enemies, defending, inReach(p, item)))
				{
					continue;
				}
				collector = p;
				selected = item;
				distance = gap;
			}
		}
		if ((selected == null) || !allowed(collector, selected, ids, drops, now))
		{
			return false;
		}
		if (inReach(collector, selected))
		{
			collector.doPickupItem(selected);
		}
		else if (defending)
		{
			return false;
		}
		else
		{
			collector.setRunning();
			collector.getAI().setIntentionMoveTo(selected);
		}
		return true;
	}
}
