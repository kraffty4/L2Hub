// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ActionType;
import org.l2jmobius.gameserver.managers.world.StarterKitItems;
import org.l2jmobius.gameserver.network.serverpackets.ExAutoSoulShot;

/**
 * Две стопки одного заряда. В сумке, у сервера и в сохранении — настоящие номера,
 * в RequestAutoSoulShot и ExAutoSoulShot — номера, которые видит клиент.
 */
public final class PhantomShotStock
{
	private static final String SAVED = "L2HubKitAutoShots";

	private PhantomShotStock()
	{
	}

	private static long free(Player player, Item item)
	{
		return item == null ? 0 : PhantomGuests.free(player, item.getId(), item.getCount());
	}

	/** В закупке фигурирует обычный номер. Не добавлять учебные вторично к ним самим. */
	static long extra(Player player, int id)
	{
		final int other = StarterKitItems.otherShot(id);
		return ((other != 0) && (StarterKitItems.original(id) == id)) ? free(player, player.getInventory().getItemByItemId(other)) : 0;
	}

	private static int need(Weapon weapon, Item shot)
	{
		return weapon == null ? 1 : Math.max(1, shot.getTemplate().getDefaultAction() == ActionType.SPIRITSHOT ? weapon.getSpiritShotCount() : weapon.getSoulShotCount());
	}

	/** Пешка, пилот или напарник выбирают учебные, пока ими можно целиком зарядить оружие. */
	static int prefer(Player player, int id)
	{
		final int other = StarterKitItems.otherShot(id);
		if ((other != 0) && (StarterKitItems.original(id) == id))
		{
			final Item training = player.getInventory().getItemByItemId(other);
			if ((training != null) && (free(player, training) >= need(player.getActiveWeaponItem(), training)))
			{
				return other;
			}
		}
		return id;
	}

	/** При одинаковом видимом номере настоящая Mysterious остаётся отдельным предметом. */
	public static int request(Player player, int shown, boolean enable)
	{
		final int training = StarterKitItems.shownShot(shown);
		if ((training != 0) && (player.getInventory().getItemByItemId(training) != null))
		{
			if (!enable && player.getAutoSoulShot().contains(shown) && !player.getAutoSoulShot().contains(training))
			{
				return shown;
			}
			return training;
		}
		return shown;
	}

	/** Возвращаем настройку хозяина после ИИ, арены или загрузки. У израсходованной стопки остаётся её пара. */
	public static int restoreId(Player player, int id)
	{
		if (player.getInventory().getItemByItemId(id) != null)
		{
			return id;
		}
		final int other = StarterKitItems.otherShot(id);
		return (other != 0) && (player.getInventory().getItemByItemId(other) != null) ? other : 0;
	}

	/** Запоминаем выбор хозяина для шести пар в его обычных переменных. Снимок автобоя ИИ сюда не попадает. */
	public static void remember(Player player, int changed)
	{
		if ((StarterKitItems.otherShot(changed) == 0) || PhantomManager.getInstance().isPhantom(player) || PhantomPilot.active(player) || PhantomAlts.isDriven(player))
		{
			return;
		}
		int mask = 0;
		for (int id : player.getAutoSoulShot())
		{
			mask |= StarterKitItems.shotBit(id);
		}
		player.getVariables().set(SAVED, mask);
	}

	public static void restore(Player player)
	{
		final int mask = player.getVariables().getInt(SAVED, 0);
		if ((mask == 0) || player.isOfflinePlay() || PhantomAlts.isDriven(player))
		{
			return;
		}
		for (int id : StarterKitItems.savedShots(mask))
		{
			final int available = restoreId(player, id);
			if ((available > 0) && player.getInventory().canManipulateWithItemId(available))
			{
				player.addAutoSoulShot(available);
			}
		}
	}

	private static void switchTo(Player player, int old, Item next)
	{
		if (player.removeAutoSoulShot(old))
		{
			player.sendPacket(new ExAutoSoulShot(old, 0));
			if (next != null)
			{
				player.addAutoSoulShot(next.getId());
				player.sendPacket(new ExAutoSoulShot(next.getId(), 1));
			}
			remember(player, old);
		}
	}

	/** До удаления предмета из сумки. Работает и без ярлыка. Для ярлыка годится даже неполная вторая стопка. */
	public static Item removed(Player player, Item gone)
	{
		final int other = gone == null ? 0 : StarterKitItems.otherShot(gone.getId());
		if (other == 0)
		{
			return null;
		}
		final Item next = player.getInventory().getItemByItemId(other);
		switchTo(player, gone.getId(), (free(player, next) > 0) && player.getInventory().canManipulateWithItemId(other) ? next : null);
		return next;
	}

	/** Правый клик включает именно выбранную стопку. Если включены обе, порядок обхода Set не влияет на цену удара. */
	public static Item active(Player player, int id)
	{
		final Item self = player.getInventory().getItemByItemId(id);
		final int other = StarterKitItems.otherShot(id);
		if (other == 0)
		{
			return self;
		}
		if (!player.getAutoSoulShot().contains(id))
		{
			return null;
		}
		final Weapon weapon = player.getActiveWeaponItem();
		if ((self != null) && ((weapon == null) || (self.getTemplate().getCrystalType() != weapon.getCrystalTypePlus())))
		{
			// Заряды другого грейда ждут своего оружия, его расход может быть совершенно другим.
			return self;
		}
		final boolean enough = (self != null) && (free(player, self) >= need(weapon, self));
		if (enough && ((StarterKitItems.original(id) != id) || !player.getAutoSoulShot().contains(other)))
		{
			return self;
		}
		final Item next = player.getInventory().getItemByItemId(other);
		if ((next != null) && (free(player, next) >= need(weapon, next)) && player.getInventory().canManipulateWithItemId(other))
		{
			if (!enough)
			{
				switchTo(player, id, next);
			}
			return next;
		}
		if (!enough)
		{
			switchTo(player, id, null);
			return null;
		}
		return self;
	}
}
