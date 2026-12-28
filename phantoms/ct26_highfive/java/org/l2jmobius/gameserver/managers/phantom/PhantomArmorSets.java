// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.holders.ArmorSet;
import org.l2jmobius.gameserver.data.xml.ArmorSetData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ArmorType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/** High Five. Цель определяет надетый доспех. Состояние между походами хранится в самих вещах. */
final class PhantomArmorSets
{
	private static final int[] PARTS = { Inventory.PAPERDOLL_LEGS, Inventory.PAPERDOLL_HEAD, Inventory.PAPERDOLL_GLOVES, Inventory.PAPERDOLL_FEET };

	private PhantomArmorSets()
	{
	}

	private static ArmorSet set(Item chest)
	{
		final ArmorSet set = chest == null ? null : ArmorSetData.getInstance().getSet(chest.getId());
		return ((set == null) || set.getSkills().isEmpty()) ? null : set;
	}

	/** Собран весь комплект с бонусом, и эта вещь — его часть. */
	static boolean whole(Player player, Item worn)
	{
		final ArmorSet set = set(player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_CHEST));
		final BodyPart part = worn.getTemplate().getBodyPart();
		return (set != null) && worn.isArmor() && !PhantomHunterOutfit.JEWELS.contains(part) && set.containAll(player) && ((part != BodyPart.L_HAND) || set.containShield(player));
	}

	private static boolean protectedItem(Player player, Item item, Item next)
	{
		return PhantomHuntersConfig.HUNTER_GEAR_UPGRADES ? PhantomEquipment.keeps(player, item, next.getTemplate())
			: (item != null) && (item.isAugmented() || (item.getElementals() != null) || (item.getEnchantLevel() > 0) || PhantomClanStock.isLoan(player, item));
	}

	private static int id(Player player, int slot)
	{
		final Item item = player.getInventory().getPaperdollItem(slot);
		return item == null ? 0 : item.getId();
	}

	private static int after(Player player, int slot, int changed, Item next)
	{
		if ((slot == Inventory.PAPERDOLL_LEGS) && (changed == Inventory.PAPERDOLL_CHEST) && (next.getTemplate().getBodyPart() == BodyPart.FULL_ARMOR))
		{
			return 0;
		}
		return slot == changed ? next.getId() : id(player, slot);
	}

	private static boolean completes(ArmorSet target, Player player, int slot, Item next)
	{
		return target.containAll(after(player, Inventory.PAPERDOLL_CHEST, slot, next), after(player, Inventory.PAPERDOLL_LEGS, slot, next),
			after(player, Inventory.PAPERDOLL_HEAD, slot, next), after(player, Inventory.PAPERDOLL_GLOVES, slot, next), after(player, Inventory.PAPERDOLL_FEET, slot, next));
	}

	/** В пустой слот корпуса берём только доспех подходящего классу типа. */
	private static boolean fitsClass(Player player, Item chest, ItemTemplate next)
	{
		if (chest != null)
		{
			return chest.getTemplate().getItemType() == next.getItemType();
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		if (template != null)
		{
			for (PhantomTemplate.Gear gear : PhantomHunterOutfit.allowedGrades(player, template))
			{
				final ItemTemplate planned = gear.chest > 0 ? ItemData.getInstance().getTemplate(gear.chest) : null;
				if ((planned != null) && (planned.getCrystalType() == next.getCrystalType()) && (planned.getItemType() == next.getItemType()))
				{
					return true;
				}
			}
		}
		return false;
	}

	/** -1 оставляет обычное сравнение. 0 запрещает замену. 2 — часть, 3 — щит с бонусом, 4 — завершение. */
	static int rank(Player player, Item next, int slot, Item current)
	{
		final ItemTemplate drop = next.getTemplate();
		final int grade = drop.getCrystalType().getLevel();
		if (next.isShadowItem() || next.isTimeLimitedItem() || PhantomHunterOutfit.blockedSlot(player, slot) || protectedItem(player, current, next)
			|| (grade < PhantomHunterOutfit.wornGrade(current)) || ((current != null) && (current.getId() == next.getId()))
			|| !drop.checkCondition(player, player, false))
		{
			return 0;
		}
		if ((player.getRace() == Race.KAMAEL) && ((drop.getItemType() == ArmorType.HEAVY) || (drop.getItemType() == ArmorType.MAGIC) || (slot == Inventory.PAPERDOLL_LHAND)))
		{
			return 0;
		}
		final Item chest = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_CHEST);
		final ArmorSet active = set(chest);
		if (slot == Inventory.PAPERDOLL_LHAND)
		{
			if ((active == null) || active.getShieldSkillId().isEmpty())
			{
				return -1;
			}
			if (active.containShield(player))
			{
				return 0;
			}
			if (!active.containShield(next.getId()))
			{
				return -1;
			}
			return active.containAll(player)
				&& ((current == null) || (!current.isEtcItem() && (current.getTemplate().getItemType() == drop.getItemType()))) ? 3 : 0;
		}
		if (slot == Inventory.PAPERDOLL_CHEST)
		{
			final ArmorSet target = set(next);
			if ((active != null) && active.containAll(player))
			{
				return 0;
			}
			if (target == null)
			{
				return active == null ? -1 : 0;
			}
			if (!fitsClass(player, chest, drop))
			{
				return 0;
			}
			final Item legs = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LEGS);
			if ((drop.getBodyPart() == BodyPart.FULL_ARMOR) && (protectedItem(player, legs, next) || (PhantomHunterOutfit.wornGrade(legs) > grade)))
			{
				return 0;
			}
			if (completes(target, player, slot, next))
			{
				return 4;
			}
			// Менять начатый комплект на другой того же грейда ради одной вещи бессмысленно.
			return ((active == null) || (grade > PhantomHunterOutfit.wornGrade(chest))) ? 2 : 0;
		}
		if (active == null)
		{
			return -1;
		}
		if (active.containItem(slot, id(player, slot)))
		{
			return 0;
		}
		if (!active.containItem(slot, next.getId()))
		{
			// В неполных по составу наборах свободные слоты по-прежнему можно улучшить.
			return active.containAll(player) ? -1 : 0;
		}
		return completes(active, player, slot, next) ? 4 : 2;
	}

	static String report(Player player, boolean en)
	{
		final Item chest = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_CHEST);
		final ArmorSet active = set(chest);
		if (active == null)
		{
			return en ? "No set bonus on my current chest piece." : "На мне пока нет доспеха с комплектом.";
		}
		final StringBuilder line = new StringBuilder(chest.getName());
		if (active.containAll(player))
		{
			line.append(en ? ". Set complete." : ". Комплект собран.");
			if (!active.getShieldSkillId().isEmpty())
			{
				line.append(active.containShield(player) ? (en ? " Shield bonus active." : " Есть бонус щита.") : (en ? " No shield bonus yet." : " Пока без бонуса щита."));
			}
		}
		else
		{
			int pieces = 1;
			for (int slot : PARTS)
			{
				if (active.containItem(slot, id(player, slot)))
				{
					pieces++;
				}
			}
			line.append(en ? ". Set incomplete. Matching pieces worn " : ". Комплект не собран. Подходящих вещей надето ").append(pieces).append('.');
		}
		return line.toString();
	}
}
