// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ArmorType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/** Оружие по карточке. Основной набор покупается как прежде. Для Vanguard нужна ещё одна настоящая вещь из сумки. */
final class PhantomCardGear
{
	// Номера именно предметов, а не моделей. Рыцарь может уйти в рестарт прямо в стойке.
	private static final String HAND = "L2HubVanguardHand";
	private static final String SHIELD = "L2HubVanguardShield";
	private static final String SECOND = "L2HubVanguardSecond";

	private PhantomCardGear()
	{
	}

	/** Варку вместо двуручного меча — двуручная дубина. Не меняет предмет в сумке и не забирает старую вещь. */
	static PhantomTemplate.Gear gear(Player player, PhantomTemplate.Gear gear)
	{
		final PhantomClassCardModel.Card card = PhantomClassCards.card(player);
		final int id = card == null ? gear.rhand : card.weapon(gear.rhand);
		if ((id == gear.rhand) || PhantomGuests.is(player))
		{
			return gear;
		}
		final ItemTemplate old = ItemData.getInstance().getTemplate(gear.rhand);
		final ItemTemplate club = ItemData.getInstance().getTemplate(id);
		return (old != null) && suitable(club, old) && (old.getBodyPart() == BodyPart.LR_HAND) && (club.getItemType() == WeaponType.BLUNT) ? gear.withWeapon(id) : gear;
	}

	private static boolean suitable(ItemTemplate item, ItemTemplate hand)
	{
		return (item != null) && item.isWeapon() && !item.isMagicWeapon() && !item.isHeroItem() && !item.isPvpItem() && (item.getTime() <= 0)
			&& (item.getBodyPart() == BodyPart.LR_HAND) && (item.getCrystalType() == hand.getCrystalType()) && !PhantomHunterOutfit.npcOnly(item);
	}

	/** Нужный этому рыцарю вид оружия для стойки: двуручник или пара мечей. */
	private static boolean second(PhantomClassCardModel.Card card, ItemTemplate item, ItemTemplate hand)
	{
		if (!suitable(item, hand))
		{
			return false;
		}
		final boolean dual = card.value("dual", 0) != 0;
		return dual ? item.getItemType() == WeaponType.DUAL : (item.getItemType() == WeaponType.SWORD) || (item.getItemType() == WeaponType.BLUNT);
	}

	private static Item hand(Player player)
	{
		return player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
	}

	private static Item shield(Player player)
	{
		return player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND);
	}

	private static boolean equipped(Item hand, Item shield)
	{
		return (hand != null) && hand.isWeapon() && (hand.getTemplate().getBodyPart() == BodyPart.R_HAND)
			&& (shield != null) && shield.getTemplate().isArmor() && (shield.getTemplate().getBodyPart() == BodyPart.L_HAND);
	}

	private static Item found(Player player, PhantomClassCardModel.Card card, Item hand)
	{
		for (Item item : player.getInventory().getItems())
		{
			if (!item.isEquipped() && item.isWeapon() && item.isEquipable() && second(card, item.getTemplate(), hand.getTemplate()) && !PhantomClanStock.isLoan(player, item))
			{
				return item;
			}
		}
		return null;
	}

	/** Городская покупка после обычных трат. Не в долг, не из бесплатного набора и не поверх подходящего дропа. */
	static void buy(Player player, List<String> done)
	{
		final PhantomClassCardModel.Card card = PhantomClassCards.card(player);
		if ((card == null) || (card.value("stance", 0) == 0) || (card.value("buySecond", 0) <= 0) || card.list("second").isEmpty()
			|| (player.getKnownSkill(card.value("stance", 0)) == null) || player.isInParty() || PhantomGuests.is(player) || (player.getPrivateStoreType() != PrivateStoreType.NONE))
		{
			return;
		}
		final Item hand = hand(player);
		if (!equipped(hand, shield(player)) || (found(player, card, hand) != null) || !player.getInventory().validateCapacity(1))
		{
			return;
		}
		final long free = PhantomHunterOutfit.spareAdena(player);
		for (PhantomClassCardModel.Pick pick : card.list("second"))
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(pick.id());
			if (!second(card, item, hand.getTemplate()) || (item.getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)) || !player.getInventory().validateWeight(item.getWeight()))
			{
				continue;
			}
			// Только за жетоны или обменом — цена 0, такую не берёт.
			final long price = HunterShopPrices.buyPrice(item);
			if (!card.spare(free, price) || !PhantomCompat.reduceAdena(player, ItemProcessType.BUY, price, player, false))
			{
				return;
			}
			final Item added = player.getInventory().addItem(ItemProcessType.BUY, item.getId(), 1, player, null);
			if (added == null)
			{
				PhantomCompat.addAdena(player, ItemProcessType.BUY, price, player, false);
			}
			else
			{
				done.add(item.getName() + " для Vanguard за " + price);
			}
			return;
		}
	}

	/** Личное оружие и щит для возврата из старого сохранения без номеров предметов. */
	private record Pair(Item sword, Item shield)
	{
	}

	static boolean knight(Player player)
	{
		final PhantomClassCardModel.Card card = PhantomClassCards.card(player);
		return (card != null) && !card.list("second").isEmpty() && canChange(player);
	}

	private static boolean canChange(Player player)
	{
		return !PhantomGuests.is(player) && !player.isCursedWeaponEquipped()
			&& !player.isOnEvent() && !player.isInDuel() && !player.isInOlympiadMode() && (player.getPrivateStoreType() == PrivateStoreType.NONE);
	}

	private static Item best(Player player, BodyPart part, int min)
	{
		final int expertise = PhantomCompat.expertiseLevel(player);
		Item best = null;
		for (Item item : player.getInventory().getItems())
		{
			final ItemTemplate t = item.getTemplate();
			if ((t.getBodyPart() != part) || item.isEquipped() || !item.isEquipable())
			{
				continue;
			}
			final int grade = t.getCrystalType().getLevel();
			if ((grade < min) || (grade > expertise) || t.isMagicWeapon() || t.isHeroItem() || t.isPvpItem() || (t.getTime() > 0)
				|| PhantomHunterOutfit.npcOnly(t) || PhantomClanStock.isLoan(player, item))
			{
				continue;
			}
			if (part == BodyPart.L_HAND ? t.getItemType() != ArmorType.SHIELD : (t.getItemType() != WeaponType.SWORD) && (t.getItemType() != WeaponType.BLUNT))
			{
				continue;
			}
			best = item;
			min = grade + 1;
		}
		return best;
	}

	static void rearmShield(Player player, Item weapon)
	{
		if ((weapon.getTemplate().getBodyPart() == BodyPart.R_HAND) && (hand(player) == weapon) && (shield(player) == null) && knight(player))
		{
			final Item guard = best(player, BodyPart.L_HAND, 0);
			if (guard != null)
			{
				player.getInventory().equipItem(guard);
			}
		}
	}

	private static Pair recovery(Player player)
	{
		final Item hand = hand(player);
		if ((hand == null) || (hand.getTemplate().getBodyPart() != BodyPart.LR_HAND) || (player.getVariables().getInt(SECOND, 0) != 0) || !knight(player))
		{
			return null;
		}
		final ItemTemplate t = hand.getTemplate();
		if (!second(PhantomClassCards.card(player), t, t) || PhantomClanStock.isLoan(player, hand))
		{
			return null;
		}
		final Item sword = best(player, BodyPart.R_HAND, t.getCrystalType().getLevel());
		final Item guard = sword != null ? best(player, BodyPart.L_HAND, 0) : null;
		return guard == null ? null : new Pair(sword, guard);
	}

	/** Только между кастами и вне формы. Возвращаем оружие и щит из сумки, не выдавая новых вещей. */
	static void unstick(Player player)
	{
		final Pair pair = recovery(player);
		if (pair != null)
		{
			player.getInventory().equipItem(pair.sword());
			if (hand(player) == pair.sword())
			{
				player.getInventory().equipItem(pair.shield());
				changed(player);
			}
		}
	}

	/** Снятый щит с оружием и один запасной комплект на этот грейд не продаёт. */
	static boolean keeps(Player player, Item item)
	{
		final int id = item.getObjectId();
		if ((id == player.getVariables().getInt(HAND, 0)) || (id == player.getVariables().getInt(SHIELD, 0)) || (id == player.getVariables().getInt(SECOND, 0)))
		{
			return true;
		}
		final BodyPart part = item.getTemplate().getBodyPart();
		if ((part == BodyPart.R_HAND) || (part == BodyPart.L_HAND))
		{
			// Городская продажа может попасть раньше первого боевого такта.
			final Pair pair = recovery(player);
			return (pair != null) && ((item == pair.sword()) || (item == pair.shield()));
		}
		if (!item.isWeapon() || (part != BodyPart.LR_HAND))
		{
			return false;
		}
		final PhantomClassCardModel.Card card = PhantomClassCards.card(player);
		final Item hand = hand(player);
		return (card != null) && (card.value("stance", 0) > 0) && !card.list("second").isEmpty() && !PhantomGuests.is(player) && equipped(hand, shield(player)) && (found(player, card, hand) == item);
	}

	/** Проверил место и выученную стойку. Снять щит можно, только если потом есть что вернуть. */
	static boolean prepare(Player player, PhantomClassCardModel.Card card)
	{
		if (card.list("second").isEmpty())
		{
			return true;
		}
		final Item hand = hand(player);
		final Item shield = shield(player);
		if (!equipped(hand, shield) || !canChange(player) || (hand.getTemplate().getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)))
		{
			return false;
		}
		final Item spare = found(player, card, hand);
		if ((spare == null) || (player.getVariables().getInt(SECOND, 0) != 0))
		{
			return false;
		}
		player.getVariables().set(HAND, hand.getObjectId());
		player.getVariables().set(SHIELD, shield.getObjectId());
		player.getVariables().set(SECOND, spare.getObjectId());
		// Инвентарь сохраняется сразу. Дождаться записи номеров до снятия меча и щита.
		if (!player.getVariables().saveNow() && player.getVariables().hasChanges())
		{
			clear(player);
			return false;
		}
		player.getInventory().equipItem(spare);
		if (hand(player) != spare)
		{
			restore(player);
			return false;
		}
		changed(player);
		return true;
	}

	/** Меч и щит в сумке, в руках взятое для стойки. */
	static boolean spare(Player player)
	{
		return player.getVariables().getInt(SECOND, 0) != 0;
	}

	/** Второе оружие ещё в руках: в городе его убирают раньше, чем кончится стойка, а бить в ней без него нечем. */
	static boolean armed(Player player, PhantomClassCardModel.Card card)
	{
		// По рукам, а не по запомненному номеру: герой мог войти в стойку сам, до ИИ, и со своим двуручником.
		return card.list("second").isEmpty() || !equipped(hand(player), shield(player));
	}

	private static void changed(Player player)
	{
		PhantomHunterOutfit.syncShots(player);
		PhantomCompat.refreshExpertisePenalty(player);
		player.broadcastUserInfo();
	}

	/** После выхода (или неудавшегося каста) возвращает именно свои предметы, без покупки и перевыдачи. */
	static void restore(Player player)
	{
		// На арене его вещи под замком, а после неё и оружие, и стойку вернёт сам ивент (X10Keep): номера ещё нужны.
		if ((player.getVariables().getInt(SECOND, 0) == 0) || !canChange(player))
		{
			return;
		}
		final Item hand = player.getInventory().getItemByObjectId(player.getVariables().getInt(HAND, 0));
		final Item shield = player.getInventory().getItemByObjectId(player.getVariables().getInt(SHIELD, 0));
		if ((hand != null) && hand.isEquipable())
		{
			player.getInventory().equipItem(hand);
			if ((shield != null) && shield.isEquipable())
			{
				player.getInventory().equipItem(shield);
			}
			changed(player);
		}
		clear(player);
	}

	private static void clear(Player player)
	{
		player.getVariables().remove(HAND);
		player.getVariables().remove(SHIELD);
		player.getVariables().remove(SECOND);
	}
}
