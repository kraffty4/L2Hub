// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterOutfit.Want;

/** Денежные вопросы решаются по состоянию персонажа. Расчёт ничего не выдаёт и не списывает. */
final class PhantomWallet
{
	private static final Map<Integer, Long> NEXT = new HashMap<>();

	private PhantomWallet()
	{
	}

	record Budget(long cash, long profession, long shots, long travel, long ammo, long clan)
	{
		long market(boolean careful)
		{
			return Math.max(0, cash - profession - shots - travel - (careful ? ammo + clan : 0));
		}

		long optional()
		{
			return Math.max(0, market(false) - clan);
		}
	}

	static Budget budget(Player player)
	{
		return new Budget(PhantomGuests.purse(player), PhantomHunterOutfit.professionReserve(player), PhantomHunterOutfit.shotReserve(player),
			PhantomHunterOutfit.travelReserve(player), PhantomHunterOutfit.ammoReserve(player), PhantomHunterClans.levelSaving(player));
	}

	/** Только покупки экипировки в частных лавках. Старый режим не обходит клан на каждом поиске. */
	static long market(Player hunter)
	{
		return careful() ? budget(hunter).market(true) : PhantomHunterOutfit.freeAdena(hunter);
	}

	static boolean setSlot(int slot)
	{
		return (slot == Inventory.PAPERDOLL_CHEST) || (slot == Inventory.PAPERDOLL_LEGS) || (slot == Inventory.PAPERDOLL_HEAD)
			|| (slot == Inventory.PAPERDOLL_GLOVES) || (slot == Inventory.PAPERDOLL_FEET) || (slot == Inventory.PAPERDOLL_LHAND);
	}

	/** Дальнюю дорогу оплачиваем до подхода к продавцу, при расчёте второй раз её не вычитаем. */
	static boolean fits(Player buyer, Player seller, Item item, long price, long free, boolean beforeTrip)
	{
		if (!careful())
		{
			return true;
		}
		if ((price <= 0) || (buyer.getInstanceId() != seller.getInstanceId()))
		{
			return false;
		}
		// Для комплекта достаточно одной вещи каждого вида. У колец и серёг есть второй слот.
		if (setSlot(BodyPart.getPaperdollIndex(item.getTemplate().getBodyPart())) && (buyer.getInventory().getItemByItemId(item.getId()) != null))
		{
			return false;
		}
		final long fare = beforeTrip ? PhantomMarketTowns.ticket(buyer, seller) : 0;
		final long extra = item.isWeapon() ? Math.max(0, PhantomHunterOutfit.weaponSupplies(buyer, item)
			- PhantomHunterOutfit.shotReserve(buyer) - PhantomHunterOutfit.ammoReserve(buyer)) : 0;
		return price <= (free - fare - extra);
	}

	static boolean careful()
	{
		return PhantomCompat.MARKET_GEAR && PhantomHuntersConfig.HUNTER_MARKET_GEAR;
	}

	/** Прямо перед privateStoreBuy. Сделкам за свитки и проверке продажи стопок это не относится. */
	static boolean canBuy(Player buyer, Player seller, Item item, long price)
	{
		if (!careful() || !item.isEquipable())
		{
			return true;
		}
		return buyer.isInsideRadius3D(seller, PhantomHunterManager.SHOP_REACH) && fits(buyer, seller, item, price, market(buyer), false)
			&& PhantomHunterOutfit.isUpgrade(buyer, item)
			&& GeoEngine.getInstance().canSeeTarget(buyer, seller);
	}

	private static synchronized boolean allow(int id, long now)
	{
		NEXT.values().removeIf(until -> until <= now);
		return NEXT.putIfAbsent(id, now + 3000) == null;
	}

	/** @return можно ответить готовой фразой: игрок на связи, никто никого не заблокировал, вопросы не сыплются подряд */
	static boolean mayAnswer(Player player, Player hunter)
	{
		return player.isOnline() && !player.isInOfflineMode() && !player.getMessageRefusal() && !hunter.isChatBanned()
			&& !PhantomManager.getInstance().isPhantom(player) && !PhantomManager.getInstance().isSecret(hunter)
			&& !player.isSilenceMode(hunter.getObjectId()) && !BlockList.isBlocked(player, hunter) && !BlockList.isBlocked(hunter, player)
			&& allow(player.getObjectId(), System.currentTimeMillis());
	}

	static boolean onWhisper(Player player, Player hunter, PhantomTemplate template, String text)
	{
		if (!PhantomHuntersConfig.HUNTER_WALLET || (text == null) || !PhantomHunterManager.getInstance().isHunter(hunter))
		{
			return false;
		}
		final String question = text.strip().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceFirst("[?!.]+$", "");
		final int slot = switch (question)
		{
			case "аугментация", "аугмент", "augment", "augmentation" -> PhantomCompat.MARKET_GEAR ? -5 : -3;
			case "сет", "комплект", "set", "armor set" -> PhantomCompat.MARKET_GEAR ? -4 : -3;
			case "кошелек", "сколько денег", "сколько адены", "wallet", "budget" -> -1;
			case "на что копишь", "что купишь", "почему не одеваешься", "saving for", "gear" -> -2;
			case "оружие", "weapon" -> Inventory.PAPERDOLL_RHAND;
			case "броня", "armor" -> Inventory.PAPERDOLL_CHEST;
			case "штаны", "legs" -> Inventory.PAPERDOLL_LEGS;
			case "шлем", "helmet" -> Inventory.PAPERDOLL_HEAD;
			case "перчатки", "перчи", "gloves" -> Inventory.PAPERDOLL_GLOVES;
			case "ботинки", "боты", "boots" -> Inventory.PAPERDOLL_FEET;
			case "щит", "shield" -> Inventory.PAPERDOLL_LHAND;
			default -> -3;
		};
		if (slot == -3)
		{
			return false;
		}
		if (!mayAnswer(player, hunter))
		{
			return true;
		}
		final Budget b = budget(hunter);
		final boolean en = PhantomSpeech.en();
		final String answer = switch (slot)
		{
			case -5 -> PhantomCompat.augmentReport(hunter, en);
			case -4 -> PhantomCompat.setReport(hunter, en);
			case -1 -> summary(b, PhantomDreams.saving(hunter), en);
			case -2 -> goal(hunter, template, b, en, PhantomDreams.confides(hunter, player));
			default -> explain(hunter, template, slot, en);
		};
		PhantomCompanionManager.whisper(hunter, player, answer);
		return true;
	}

	private static String summary(Budget b, long dream, boolean en)
	{
		final boolean careful = careful();
		return String.format(en ? "Cash %d. Class %d, shots %d, travel %d. Clan %d, ammo %d. Gear at stalls %d, enchanting %d."
			: "На руках %d. Профа %d, заряды %d, дорога %d. Клан %d, стрелы %d. На шмот в лавках %d, на заточку %d.",
			b.cash(), b.profession(), b.shots(), b.travel(), b.clan(), b.ammo(), b.market(careful), Math.max(0, b.optional() - dream)) + (dream > 0 ? (en ? " For my dream I keep " : " На мечту держу ") + dream + "." : "");
	}

	/** «На что копишь?» без шёпота — для самопроверки. */
	static String plan(Player hunter, PhantomTemplate template, boolean en)
	{
		return goal(hunter, template, budget(hunter), en, true);
	}

	/** @param trusted спрашивает знакомый: про мечту — только ему */
	private static String goal(Player hunter, PhantomTemplate template, Budget b, boolean en, boolean trusted)
	{
		if (b.profession() > b.cash())
		{
			return (en ? "Saving for my class change. Still need " : "Коплю на профу. Не хватает ") + (b.profession() - b.cash());
		}
		final List<Want> first = new ArrayList<>(1);
		final Want missing = PhantomHunterOutfit.gearWant(hunter, template, b.profession(), first);
		if (!first.isEmpty())
		{
			final Want plan = first.get(0);
			return (en ? "I can afford " : "Хватает на ") + ItemData.getInstance().getTemplate(plan.itemId()).getName() + (en ? " for " : " за ") + plan.price();
		}
		if (missing != null)
		{
			return (en ? "Saving for " : "Коплю на ") + ItemData.getInstance().getTemplate(missing.itemId()).getName()
				+ (en ? ". Price " : ". Цена ") + missing.price() + (en ? ", still need " : ", не хватает ") + missing.missing();
		}
		final String rest = rest(hunter, template, b, en, trusted);
		return rest.isEmpty() ? (en ? "No paid grade upgrade planned. Ask about a slot, e.g. gloves." : "Покупки на грейд выше пока не намечаются. Спроси про слот, например «перчатки».")
			: (en ? "Nothing better to buy for now. " : "Шмота лучше пока не купить. ") + rest;
	}

	/** На что ушли бы деньги, раз шмот уже по уровню; пусто — ни на что. */
	private static String rest(Player hunter, PhantomTemplate template, Budget b, boolean en, boolean trusted)
	{
		if (b.clan() > 0)
		{
			return (en ? "Holding for the clan level: " : "Держу на уровень клана: ") + b.clan() + ".";
		}
		final String dream = trusted ? PhantomDreams.brief(hunter, template, en) : "";
		if (!dream.isEmpty())
		{
			return dream;
		}
		final Item target = PhantomHuntersConfig.HUNTER_ENCHANT ? PhantomEnchant.next(hunter, PhantomEnchant.temper(hunter.getName())) : null;
		return target != null ? (en ? "Enchanting next: " : "Дальше точу ") + target.getName() + " +" + (target.getEnchantLevel() + 1) + "." : PhantomCompat.skillPlan(hunter, template, en);
	}

	private static String explain(Player player, PhantomTemplate template, int slot, boolean en)
	{
		final Item worn = player.getInventory().getPaperdollItem(slot);
		final String prefix = (worn == null ? (en ? "Empty slot" : "Слот пуст") : worn.getName()) + ". ";
		if (PhantomHunterOutfit.blockedSlot(player, slot))
		{
			return prefix + (en ? "My current equipment blocks this slot." : "Сюда мешает надеть двуручное оружие или цельный доспех.");
		}
		for (PhantomTemplate.Gear gear : PhantomHunterOutfit.allowedGrades(player, template))
		{
			final int id = PhantomHunterOutfit.itemFor(gear, slot);
			final ItemTemplate item = id > 0 ? ItemData.getInstance().getTemplate(id) : null;
			if (item == null)
			{
				continue;
			}
			if ((worn != null) && (worn.getId() == id))
			{
				return prefix + (en ? "Already wearing the planned piece." : "На мне уже нужная вещь.");
			}
			if (HunterShopPrices.buyPrice(item) <= 0)
			{
				return prefix + item.getName() + (en ? " is not sold for adena in the shop." : " в магазине за адену не продают.");
			}
			if (!PhantomHunterOutfit.outranks(player, worn, item))
			{
				return prefix + (en ? "The shop loadout has no higher grade for this slot." : "В моём наборе для магазина нет грейда выше для этого слота.");
			}
			if (PhantomCompat.keepsGear(player, worn, item))
			{
				return prefix + (en ? "Keeping mine: " : "Берегу своё: ") + item.getName() + (en ? " without enchants is no better." : " без заточки не лучше моего.");
			}
			return prefix + (en ? "Next in my loadout: " : "Дальше по плану — ") + item.getName()
				+ (en ? ". List price " : ". Цена по каталогу ") + HunterShopPrices.buyPrice(item);
		}
		return prefix + (en ? "No suitable piece at my level and expertise." : "В наборе нет вещи под мой уровень и экспертизу.");
	}
}
