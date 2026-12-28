// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.GEMSTONE_B;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.GEMSTONE_C;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.GEMSTONE_D;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.GRADE_ACC;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.LifeStone;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.getGemStoneCount;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.getGemStoneId;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.getLifeStone;
import static org.l2jmobius.gameserver.network.clientpackets.PhantomRefineRules.isValid;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.AugmentationData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/** Доступ к штатным правилам High Five без создания пакета, клиента или своего списка камней. */
final class PhantomAugment
{
	private static final Logger LOG = Logger.getLogger(PhantomAugment.class.getName());
	// trainer/<id>-5.htm со ссылкой на common/augmentation_01.htm в датапаке High Five.
	static final Set<Integer> SMITHS = Set.of(30298, 30300, 30317, 30458, 30471, 30678, 30688, 30846, 30898, 31271, 31316, 31583, 31960, 31990);
	private static final int[] SLOTS = { Inventory.PAPERDOLL_RHAND, Inventory.PAPERDOLL_NECK, Inventory.PAPERDOLL_LEAR, Inventory.PAPERDOLL_REAR, Inventory.PAPERDOLL_LFINGER, Inventory.PAPERDOLL_RFINGER };

	record Plan(Item target, Item stone, int gem, int count)
	{
		int missing(Player player)
		{
			final Item stock = player.getInventory().getItemByItemId(gem);
			return stock == null ? count : (int) Math.max(0, count - stock.getCount());
		}

		boolean valid(Player player)
		{
			final var inv = player.getInventory();
			return PhantomHuntersConfig.HUNTER_AUGMENT && PhantomHunterManager.getInstance().isHunter(player)
				&& target.isEquipped() && (inv.getPaperdollItem(target.getLocationSlot()) == target)
				&& (inv.getItemByObjectId(stone.getObjectId()) == stone) && (stone.getCount() > 0)
				&& !PhantomClanStock.isLoan(player, target) && isValid(player, target, stone)
				&& (target.getTemplate().getCrystalType().getLevel() <= PhantomCompat.expertiseLevel(player))
				&& (getGemStoneId(target.getTemplate().getCrystalType()) == gem)
				&& (getGemStoneCount(target.getTemplate().getCrystalType(), getLifeStone(stone.getId()).getGrade()) == count);
		}
	}

	static boolean smith(Npc npc)
	{
		return SMITHS.contains(npc.getId()) && npc.isSpawned() && !npc.isDead() && (npc.getInstanceId() == 0);
	}

	static boolean keep(Item item)
	{
		return gem(item.getId()) || (getLifeStone(item.getId()) != null);
	}

	static boolean gem(int id)
	{
		return (id == GEMSTONE_D) || (id == GEMSTONE_C) || (id == GEMSTONE_B);
	}

	/** Личное сообщение читает только сумку и текущие слоты. Не запускает покупку или подбор мастера. */
	static String report(Player player, boolean en)
	{
		final var inv = player.getInventory();
		final Item weapon = inv.getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		int jewels = 0;
		for (int slot : SLOTS)
		{
			final Item item = inv.getPaperdollItem(slot);
			if ((slot != Inventory.PAPERDOLL_RHAND) && (item != null) && item.isAugmented())
			{
				jewels++;
			}
		}
		long stones = 0;
		long accessories = 0;
		for (Item item : inv.getItems())
		{
			final LifeStone ls = getLifeStone(item.getId());
			if ((ls == null) || (ls.getPlayerLevel() > player.getLevel()))
			{
				continue;
			}
			if (ls.getGrade() == GRADE_ACC)
			{
				accessories += item.getCount();
			}
			else
			{
				stones += item.getCount();
			}
		}
		final String name = weapon == null ? (en ? "No weapon" : "Без оружия") : weapon.getName() + (weapon.isAugmented()
			? (en ? " (augmented)" : " (с аугментацией)") : (en ? " (not augmented)" : " (без аугментации)"));
		return name + (en ? ". Augmented jewels " : ". Улучшено украшений ") + jewels
			+ (en ? ". Usable Life Stones by level, weapon " : ". Камни жизни по уровню для оружия ") + stones
			+ (en ? ", jewelry " : ", для бижутерии ") + accessories + ".";
	}

	/** Берём только настоящий камень из сумки. Наличие денег не заменяет добычу. */
	static List<Plan> plans(Player player)
	{
		if (!PhantomHuntersConfig.HUNTER_AUGMENT || !isValid(player) || !PhantomHunterManager.getInstance().isHunter(player))
		{
			return List.of();
		}
		final List<Plan> plans = new ArrayList<>();
		final var inv = player.getInventory();
		for (int slot : SLOTS)
		{
			final Item target = inv.getPaperdollItem(slot);
			if ((target == null) || !isValid(player, target) || PhantomClanStock.isLoan(player, target)
				|| (target.getTemplate().getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)))
			{
				continue;
			}
			Item best = null;
			int quality = -1;
			for (Item item : inv.getItems())
			{
				final LifeStone ls = getLifeStone(item.getId());
				if ((ls == null) || (item.getCount() < 1) || !isValid(player, target, item))
				{
					continue;
				}
				final int score = (ls.getGrade() * 100) + ls.getLevel();
				if (score > quality)
				{
					best = item;
					quality = score;
				}
			}
			if (best == null)
			{
				continue;
			}
			final var grade = target.getTemplate().getCrystalType();
			final int gem = getGemStoneId(grade);
			final int count = getGemStoneCount(grade, getLifeStone(best.getId()).getGrade());
			if ((gem <= 0) || (count <= 0))
			{
				continue;
			}
			plans.add(new Plan(target, best, gem, count));
		}
		return plans;
	}

	/** При приходе заново проверяем мастера, цель, расходники и бюджет. Одна попытка за заход. */
	static boolean visit(Player player, Npc npc, Plan plan)
	{
		if (!smith(npc) || !PhantomTownStop.safe(player) || !player.isInsideRadius3D(npc, Npc.INTERACTION_DISTANCE)
			|| !GeoEngine.getInstance().canSeeTarget(player, npc))
		{
			return false;
		}
		if (!plan.valid(player) || (plan.missing(player) != 0))
		{
			return false;
		}
		final Item target = plan.target();
		final Item stone = plan.stone();
		final var inv = player.getInventory();
		final int slot = target.getLocationSlot();
		// У кузнеца нет продажи. При нехватке даже одного самоцвета останавливаемся.
		final Item gems = inv.getItemByItemId(plan.gem());
		if ((gems == null) || (inv.getPaperdollItem(slot) != target) || !isValid(player, target, stone, gems))
		{
			return false;
		}
		final LifeStone ls = getLifeStone(stone.getId());
		final var bonus = AugmentationData.getInstance().generateRandomAugmentation(ls.getLevel(), ls.getGrade(), target.getTemplate().getBodyPart(), stone.getId(), target);
		if (bonus == null)
		{
			return false;
		}
		if (!PhantomTownLedger.augment(player, npc, target, stone, gems, plan.count(), bonus))
		{
			return false;
		}
		LOG.info("PhantomAugment: " + player.getName() + " item=" + target.getId() + " smith=" + npc.getId() + " stone=" + stone.getId() + " gems=" + plan.count());
		return true;
	}
}
