// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Pet;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/** Улучшение питомца в обычный заход в город. Один подход за визит, без телепорта и без обмена из поля. */
final class PhantomPetVisit
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPetVisit.class.getName());
	private static final int EVOLVE_LEVEL = 55;
	private static final long TIMEOUT = 60000;
	private static final Map<Player, Visit> VISITS = Collections.synchronizedMap(new WeakHashMap<>());

	private static final class Visit
	{
		final long town;
		final long until;
		final Npc manager;
		long moveAt;
		boolean done;

		Visit(Player player, long town, long now)
		{
			this.town = town;
			until = now + TIMEOUT;
			manager = World.getNearestVisibleObjectInRange(player, Npc.class, 5000, npc -> available(player, npc));
		}
	}

	private PhantomPetVisit()
	{
	}

	private static boolean available(Player player, Npc npc)
	{
		// 36478 занимается восстановлением, при вызванном пете сразу просит его убрать.
		return (npc != null) && (npc.getId() != 36478) && npc.getTemplate().isType("PetManager") && npc.isSpawned() && !npc.isDead()
			&& (npc.getInstanceId() == player.getInstanceId()) && (Math.abs((long) npc.getZ() - player.getZ()) <= 200);
	}

	private static boolean ready(Player player, Pet pet, int collar)
	{
		if (pet.isAlikeDead() || (pet.getLevel() < EVOLVE_LEVEL) || (pet.getOwner() != player) || (PhantomCompat.pet(player) != pet))
		{
			return false;
		}
		final Item item = pet.getControlItem();
		return (item != null) && (item.getId() == collar) && (player.getInventory().getItemByObjectId(item.getObjectId()) == item)
			&& (((collar == PhantomPets.BIRD) && (pet.getId() == 12781)) || ((collar == PhantomPets.BUFFALO) && (pet.getId() == 12780)));
	}

	private static boolean unload(Player player, Pet pet)
	{
		// Mobius заменяет дудочку вместе с инвентарём. Если вещи некуда вернуть, старый питомец остаётся.
		if (!player.getInventory().validateCapacity(pet.getInventory().getSize()) || !player.getInventory().validateWeight(pet.getInventory().getTotalWeight()))
		{
			return false;
		}
		for (Item item : pet.getInventory().getItems())
		{
			if (item.isEquipped())
			{
				pet.getInventory().unEquipItemInSlot(item.getLocationSlot());
			}
		}
		pet.getInventory().transferItemsToOwner();
		return pet.getInventory().getSize() == 0;
	}

	/** @return уже идёт к менеджеру в этот заход: квест подождёт, иначе он дёргал бы пешку в другую сторону, пока не выйдет время */
	static boolean busy(Player player, long town, long now)
	{
		final Visit visit = VISITS.get(player);
		return (visit != null) && (visit.town == town) && !visit.done && (now < visit.until);
	}

	static boolean tick(Player player, long town, long now)
	{
		if (!PhantomPets.babies() || !(PhantomCompat.pet(player) instanceof Pet pet) || (pet.getLevel() < EVOLVE_LEVEL) || !PhantomTownStop.safe(player, PhantomPackTown.stage(player) == PhantomPackTown.Stage.TOWN)
			|| player.isSitting() || player.isMovementDisabled() || player.isProcessingTransaction() || player.isOnEvent() || player.isInSiege())
		{
			return false;
		}
		final int collar = PhantomPets.babyCollar(player);
		if (!ready(player, pet, collar) || !PhantomPetNeed.worth(player, collar, now) || !PhantomPets.canFeedAdult(player))
		{
			return false;
		}

		Visit visit = VISITS.get(player);
		if ((visit == null) || (visit.town != town))
		{
			visit = new Visit(player, town, now);
			VISITS.put(player, visit);
		}
		final Npc npc = visit.manager;
		if (visit.done || (now >= visit.until) || !available(player, npc))
		{
			visit.done = true;
			return false;
		}
		if (npc.canInteract(player) && GeoEngine.getInstance().canSeeTarget(player, npc))
		{
			visit.done = true;
			player.stopMove(null);
			if (!unload(player, pet) || !ready(player, pet, collar) || !available(player, npc) || !npc.canInteract(player) || !GeoEngine.getInstance().canSeeTarget(player, npc))
			{
				return false;
			}
			// Команды из html/petmanager/evolve.htm. Только сам PetManager меняет дудочку, переносит опыт и зовёт питомца.
			npc.onBypassFeedback(player, collar == PhantomPets.BIRD ? "evolve 4" : "evolve 3");
			final int expected = collar == PhantomPets.BIRD ? PhantomPets.ADULT_BIRD : PhantomPets.ADULT_BUFFALO;
			if (player.getInventory().getItemByItemId(expected) != null)
			{
				PhantomPets.improved(player);
				LOGGER.info(PhantomPetVisit.class.getSimpleName() + ": " + player.getName() + " improved pet " + collar + " at " + npc.getId() + ".");
			}
			return true;
		}

		if (now >= visit.moveAt)
		{
			final double angle = Math.atan2(player.getY() - npc.getY(), player.getX() - npc.getX());
			final Location target = new Location(npc.getX() + (int) (Math.cos(angle) * 90), npc.getY() + (int) (Math.sin(angle) * 90), npc.getZ());
			if (!player.isMoving() || (Math.abs((long) player.getXdestination() - target.getX()) > 40) || (Math.abs((long) player.getYdestination() - target.getY()) > 40))
			{
				player.setRunning();
				player.getAI().setIntentionMoveTo(target);
			}
			visit.moveAt = now + 3000;
		}
		return true;
	}
}
