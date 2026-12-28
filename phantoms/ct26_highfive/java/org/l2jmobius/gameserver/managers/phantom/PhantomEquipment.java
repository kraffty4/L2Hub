// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncAdd;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncEnchant;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncSet;

/** High Five. Сравниваем постоянную прибавку от самой вещи, без бафов и временных эффектов. */
final class PhantomEquipment
{
	/** Вещь того же грейда берём, когда она сильнее надетой хотя бы на столько: ради процента меч не меняют. */
	private static final double BETTER = 1.08;

	private PhantomEquipment()
	{
	}

	private static double stat(Player player, Item item, Stat stat)
	{
		double base = 0;
		double enchant = 0;
		for (var f : item.getStatFuncs(player))
		{
			if ((f.getStat() != stat) || (f.getApplyCond() != null))
			{
				continue;
			}
			if ((f instanceof FuncSet) || (f instanceof FuncAdd))
			{
				base += f.getValue();
			}
			else if (f instanceof FuncEnchant)
			{
				enchant += f.calc(player, player, null, 0);
			}
		}
		return base > 0 ? base + enchant : 0;
	}

	/** Главная прибавка вещи: атака у оружия, маг. защита у бижутерии, физ. защита у брони. */
	private static Stat main(ItemTemplate item)
	{
		return PhantomHunterOutfit.JEWELS.contains(item.getBodyPart()) ? Stat.MAGIC_DEFENCE : !item.isWeapon() ? Stat.POWER_DEFENCE : item.isMagicWeapon() ? Stat.MAGIC_ATTACK : Stat.POWER_ATTACK;
	}

	/** То же для вещи с прилавка: её самой ещё нет, поэтому без заточки. */
	private static double base(Player player, ItemTemplate item)
	{
		final Stat stat = main(item);
		double base = 0;
		for (var f : item.getStatFuncs(null, player))
		{
			if ((f.getStat() == stat) && (f.getApplyCond() == null) && ((f instanceof FuncSet) || (f instanceof FuncAdd)))
			{
				base += f.getValue();
			}
		}
		return base;
	}

	private static boolean valuable(Item item)
	{
		return item.isAugmented() || (item.getElementals() != null) || (item.getEnchantLevel() > 0) || item.getTemplate().hasSkills();
	}

	/** Вещь с прилавка: снимать ли ради неё надетое. */
	static boolean keeps(Player player, Item old, ItemTemplate next)
	{
		return (old != null) && keeps(player, old, next, base(player, next));
	}

	/**
	 * Геройское, клановое и эпики не снимаем никогда. Точёное, с атрибутом, аугментацией или особым свойством — только при {@code HunterGearUpgrades} и только ради старшего грейда,
	 * который сильнее и без этих прибавок (раздел 4.201).
	 * @param after главная прибавка новой вещи
	 */
	static boolean keeps(Player player, Item old, ItemTemplate next, double after)
	{
		if (old == null)
		{
			return false;
		}
		final ItemTemplate worn = old.getTemplate();
		if (worn.isHeroItem() || PhantomClanStock.isLoan(player, old))
		{
			return true;
		}
		if (!valuable(old))
		{
			return false;
		}
		if (!PhantomHuntersConfig.HUNTER_GEAR_UPGRADES || (PhantomHunterOutfit.JEWELS.contains(worn.getBodyPart()) && worn.hasSkills())
			|| (next.getCrystalType().getLevel() <= PhantomHunterOutfit.wornGrade(old)))
		{
			return true;
		}
		double before = stat(player, old, main(next));
		// Цельный доспех закрывает два слота, верх — один.
		if ((next.getBodyPart() == BodyPart.CHEST) && (worn.getBodyPart() == BodyPart.FULL_ARMOR))
		{
			before *= 0.62;
		}
		return after <= (before * (1 + (old.isAugmented() ? 0.1 : 0) + (old.getElementals() != null ? 0.15 : 0) + (worn.hasSkills() ? 0.1 : 0)));
	}

	/** Того же грейда, но заметно сильнее; точёное ради этого не снимаем. */
	static boolean better(Player player, Item old, ItemTemplate next)
	{
		return PhantomHuntersConfig.HUNTER_GEAR_UPGRADES && (old != null) && !valuable(old) && !old.getTemplate().isHeroItem() && (old.getId() != next.getId())
			&& (next.getCrystalType().getLevel() == PhantomHunterOutfit.wornGrade(old)) && (main(next) == main(old.getTemplate()))
			&& (old.isWeapon() ? sameWeapon(old.getTemplate(), next) : PhantomHunterOutfit.JEWELS.contains(next.getBodyPart()))
			&& (base(player, next) >= (stat(player, old, main(next)) * BETTER));
	}

	/** Что в этом городе лучше надетого при том же грейде: оружие и бижутерия. Броню по одной вещи не меняем: рассыплется комплект. */
	static List<PhantomHunterOutfit.Offer> offers(Player player, Map<Integer, Long> goods, long limit)
	{
		final List<PhantomHunterOutfit.Offer> offers = new ArrayList<>();
		if (!PhantomHuntersConfig.HUNTER_GEAR_UPGRADES)
		{
			return offers;
		}
		PhantomHunterOutfit.Offer weapon = null;
		double strongest = 0;
		for (Map.Entry<Integer, Long> entry : goods.entrySet())
		{
			final ItemTemplate next = ItemData.getInstance().getTemplate(entry.getKey());
			if ((next == null) || !(next.isWeapon() || PhantomHunterOutfit.JEWELS.contains(next.getBodyPart())) || next.isHeroItem() || next.isPvpItem() || PhantomHunterOutfit.npcOnly(next)
				|| (entry.getValue() > limit) || (player.getInventory().getItemByItemId(next.getId()) != null))
			{
				continue;
			}
			final var offer = new PhantomHunterOutfit.Offer(next.getId(), next.getName(), entry.getValue(), 1, next.isWeapon() ? "weapon" : "jewel", next.getCrystalType().name(), true);
			if (next.isWeapon())
			{
				final double power = base(player, next);
				if ((power > strongest) && better(player, player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND), next))
				{
					weapon = offer;
					strongest = power;
				}
				continue;
			}
			for (int slot : PhantomHunterOutfit.jewelSlots(next.getBodyPart()))
			{
				if (better(player, player.getInventory().getPaperdollItem(slot), next))
				{
					offers.add(offer);
					break;
				}
			}
		}
		if (weapon != null)
		{
			offers.add(0, weapon);
		}
		return offers;
	}

	private static boolean allowed(Player player, Item next)
	{
		return !next.isShadowItem() && !next.isTimeLimitedItem() && !next.getTemplate().isHeroItem()
			&& next.getTemplate().checkCondition(player, player, false);
	}

	/** Эпик, особое свойство, аугментацию и клановый заём нельзя оценить одним числом. */
	private static boolean replaceable(Player player, Item worn, Item next)
	{
		if (!PhantomGuests.mayReplace(player, worn, next))
		{
			return false;
		}
		if (PhantomHuntersConfig.HUNTER_GEAR_UPGRADES)
		{
			return !keeps(player, worn, next.getTemplate(), stat(player, next, main(next.getTemplate())));
		}
		return !worn.isAugmented() && (worn.getElementals() == null) && !worn.getTemplate().hasSkills()
			&& !worn.getTemplate().isHeroItem() && !PhantomClanStock.isLoan(player, worn)
			&& (next.getEnchantLevel() >= worn.getEnchantLevel())
			&& (next.getTemplate().getCrystalType().getLevel() >= PhantomHunterOutfit.wornGrade(worn));
	}

	/** Обычные улучшения от 1 до 2 (не включая 2). Выше начинаются приоритеты сборки брони. */
	private static double rank(double before, double after)
	{
		return (after > before) && (after > 0) ? 1 + ((after - before) / (after + 1)) : 0;
	}

	private static boolean sameWeapon(ItemTemplate a, ItemTemplate b)
	{
		return (a != null) && (a.getItemType() == b.getItemType()) && (a.getBodyPart() == b.getBodyPart()) && (a.isMagicWeapon() == b.isMagicWeapon());
	}

	static double weapon(Player player, Item next)
	{
		final ItemTemplate drop = next.getTemplate();
		if (!allowed(player, next) || ((drop.getBodyPart() != BodyPart.R_HAND) && (drop.getBodyPart() != BodyPart.LR_HAND)))
		{
			return 0;
		}
		final Item worn = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		final Stat attack = drop.isMagicWeapon() ? Stat.MAGIC_ATTACK : Stat.POWER_ATTACK;
		if (worn == null)
		{
			if ((drop.getBodyPart() == BodyPart.LR_HAND) && (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND) != null))
			{
				return 0;
			}
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if (template != null)
			{
				for (PhantomTemplate.Gear gear : PhantomHunterOutfit.allowedGrades(player, template))
				{
					if ((gear.rhand > 0) && sameWeapon(ItemData.getInstance().getTemplate(gear.rhand), drop))
					{
						return rank(0, stat(player, next, attack));
					}
				}
			}
			return 0;
		}
		if (!worn.isWeapon() || !sameWeapon(worn.getTemplate(), drop) || !replaceable(player, worn, next))
		{
			return 0;
		}
		final double before = stat(player, worn, attack);
		return before > 0 ? rank(before, stat(player, next, attack)) : 0;
	}

	/** Из пары выбираем слабейшую заменяемую вещь. Для покупки и надевания расчёт один. */
	static double jewel(Player player, Item next, boolean equip)
	{
		if (!allowed(player, next))
		{
			return 0;
		}
		final double after = stat(player, next, Stat.MAGIC_DEFENCE);
		double best = 0;
		int target = -1;
		for (int slot : PhantomHunterOutfit.jewelSlots(next.getTemplate().getBodyPart()))
		{
			final Item worn = player.getInventory().getPaperdollItem(slot);
			if (worn == null)
			{
				best = rank(0, after);
				target = -1;
				break;
			}
			if (replaceable(player, worn, next))
			{
				final double before = stat(player, worn, Stat.MAGIC_DEFENCE);
				final double gain = before > 0 ? rank(before, after) : 0;
				if (gain > best)
				{
					best = gain;
					target = slot;
				}
			}
		}
		if (equip && (best > 0))
		{
			final var inv = player.getInventory();
			final Item old = target < 0 ? null : inv.getPaperdollItem(target);
			if (old != null)
			{
				inv.unEquipItemInSlot(target);
			}
			try
			{
				inv.equipItem(next);
			}
			finally
			{
				if (!next.isEquipped() && (old != null) && (inv.getPaperdollItem(target) == null))
				{
					inv.equipItem(old);
				}
			}
			return next.isEquipped() ? best : 0;
		}
		return best;
	}
}
