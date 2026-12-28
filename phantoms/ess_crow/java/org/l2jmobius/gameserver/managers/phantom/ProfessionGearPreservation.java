// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/** Сохраняет экземпляры стандартных предметов напарника из каталога 542. */
final class ProfessionGearPreservation
{
	private final Map<Integer, ArrayDeque<Item>> _reusable = new HashMap<>();

	private ProfessionGearPreservation()
	{
	}

	static ProfessionGearPreservation reset(Player player, PhantomTemplate template, PhantomTemplate.Gear next)
	{
		final Inventory inventory = player.getInventory();
		final Map<Integer, Integer> catalogEnchant = new HashMap<>();
		for (PhantomTemplate.Gear stage : template.getAllGear())
		{
			for (int id : stage.items())
			{
				catalogEnchant.merge(id, stage.enchant(id), Math::min);
			}
		}

		final Map<Integer, Integer> remaining = new HashMap<>();
		for (int id : next == null ? new int[0] : next.items())
		{
			if (id > 0)
			{
				remaining.merge(id, 1, Integer::sum);
			}
		}

		final var result = new ProfessionGearPreservation();
		final var previous = new ArrayList<>(inventory.getItems());
		previous.sort(Comparator.comparing((Item item) -> improved(item, catalogEnchant.getOrDefault(item.getId(), 0))).reversed()
			.thenComparing(Comparator.comparingInt(Item::getEnchantLevel).reversed())
			.thenComparing(Comparator.comparing(Item::isEquipped).reversed()).thenComparingInt(Item::getObjectId));
		for (Item item : previous)
		{
			synchronized (item)
			{
				final int id = item.getId();
				final int slots = remaining.getOrDefault(id, 0);
				if (item.isEquipable() && ((slots > 0) || improved(item, catalogEnchant.getOrDefault(id, 0))))
				{
					if (item.isEquipped())
					{
						inventory.unEquipItemInSlot(item.getLocationSlot());
					}
					if (slots > 0)
					{
						remaining.put(id, slots - 1);
						result._reusable.computeIfAbsent(id, _ -> new ArrayDeque<>()).add(item);
					}
				}
				else
				{
					inventory.destroyItem(ItemProcessType.DESTROY, item, player, null);
				}
			}
		}
		return result;
	}

	static boolean matches(Player player, PhantomTemplate.Gear gear)
	{
		final Map<Integer, Integer> equipped = new HashMap<>();
		for (Item item : player.getInventory().getItems())
		{
			if (item.isEquipped() && (item.getEnchantLevel() >= gear.enchant(item.getId())))
			{
				equipped.merge(item.getId(), 1, Integer::sum);
			}
		}
		for (int id : gear.items())
		{
			if ((id > 0) && (equipped.merge(id, -1, Integer::sum) < 0))
			{
				return false;
			}
		}
		return true;
	}

	static void dyes(Player player, PhantomTemplate template)
	{
		if (player.getLevel() < 76)
		{
			return;
		}
		final int[] plan = switch (template.getProfession().group())
		{
			case "HEALER", "BUFFER" -> new int[] {777, 752, 727, 777};
			case "MAGE", "SUMMONER" -> new int[] {727, 777, 752, 727};
			case "TANK" -> new int[] {677, 652, 702, 677};
			default -> new int[] {652, 702, 677, 652};
		};
		for (int i = 0; i < Math.min(plan.length, player.getAvailableHennaSlots()); i++)
		{
			final int slot = i + 1;
			final var current = player.getHenna(slot);
			final var henna = org.l2jmobius.gameserver.data.xml.HennaData.getInstance().getHenna(plan[i]);
			if ((henna != null) && henna.isAllowedClass(player) && ((current == null) || (current.getDyeId() != henna.getDyeId())))
			{
				if (current != null)
				{
					player.removeHenna(slot, false);
				}
				player.addHenna(slot, henna);
			}
		}
	}

	Item take(int itemId)
	{
		final ArrayDeque<Item> matching = _reusable.get(itemId);
		return matching == null ? null : matching.pollFirst();
	}

	private static boolean improved(Item item, int standardEnchant)
	{
		return item.getEnchantLevel() > standardEnchant || item.isAugmented() || item.hasAttributes() || item.isBlessed() ||
			!item.getSpecialAbilities().isEmpty() || !item.getAdditionalSpecialAbilities().isEmpty();
	}
}
