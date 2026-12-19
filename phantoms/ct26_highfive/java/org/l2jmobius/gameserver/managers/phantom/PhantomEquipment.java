package org.l2jmobius.gameserver.managers.phantom;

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

	private static boolean allowed(Player player, Item next)
	{
		return !next.isShadowItem() && !next.isTimeLimitedItem() && !next.getTemplate().isHeroItem()
			&& next.getTemplate().checkCondition(player, player, false);
	}

	/** Эпик, особое свойство, аугментацию и клановый заём нельзя оценить одним числом. */
	private static boolean replaceable(Player player, Item worn, Item next)
	{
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
