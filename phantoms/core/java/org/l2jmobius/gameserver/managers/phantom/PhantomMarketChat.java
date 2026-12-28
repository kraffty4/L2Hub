// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketQuery.Quote;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.RadarControl;

/** Личные ответы на торговый запрос в Гиране. Не покупает от лица игрока. Цена на вопрос, личка, бронь и вести о товаре — {@link PhantomMarketDeals}. */
final class PhantomMarketChat
{
	private static final Map<Integer, Long> NEXT = new HashMap<>();

	private PhantomMarketChat()
	{
	}

	private static synchronized boolean allow(int id, long now)
	{
		NEXT.values().removeIf(until -> until <= now);
		return NEXT.putIfAbsent(id, now + 10000) == null;
	}

	private static boolean square(WorldObject actor)
	{
		return PhantomMarketTowns.square(actor);
	}

	private static boolean active(Player player)
	{
		return PhantomHuntersConfig.HUNTER_MARKET_CHAT && square(player) && listens(player);
	}

	/** Живой игрок, которому можно ответить. */
	static boolean listens(Player player)
	{
		return player.isOnline() && !player.isInOfflineMode()
			&& !player.isDead() && !player.isInvisible() && !player.isChatBanned() && !player.getMessageRefusal()
			&& !PhantomManager.getInstance().isPhantom(player);
	}

	/** Распознанный запрос не дублируем случайным ответом, даже если подходящей лавки нет. */
	static boolean hear(Player player, String text)
	{
		if (!PhantomHuntersConfig.HUNTER_MARKET_CHAT)
		{
			return false;
		}
		final PhantomMarketQuery query = PhantomMarketQuery.parse(text);
		if (!square(player))
		{
			return false;
		}
		if (query == null)
		{
			return PhantomMarketDeals.price(player, text);
		}
		if (active(player))
		{
			if (allow(player.getObjectId(), System.currentTimeMillis()))
			{
				ThreadPool.schedule(() -> search(player, query, 0), 650);
			}
			else
			{
				PhantomMarketDeals.wait(player);
			}
		}
		return true;
	}

	/** @return ответил хоть кто-то */
	static boolean search(Player player, PhantomMarketQuery query, int hop)
	{
		if (!active(player))
		{
			return false;
		}
		final List<Quote> offers = offers(player, query);
		if (offers.isEmpty())
		{
			PhantomMarketDeals.nobody(player, query, hop);
			return false;
		}
		answer(player, query, offers, hop);
		return true;
	}

	/** @return подходящие строки всех лавок площади, лучшие первыми; здесь нет ни одной — лавок на других рынках, охотников и городских фейков (раздел 4.240) */
	static List<Quote> offers(Player player, PhantomMarketQuery query)
	{
		final List<Quote> offers = new ArrayList<>();
		for (Player shop : World.getVisibleObjectsInRange(player, Player.class, PhantomMarket.MARKET_RANGE))
		{
			if (shop.isInStoreMode())
			{
				collect(player, shop, query, offers);
			}
		}
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, PhantomMarket.MARKET_RANGE))
		{
			if (npc.isFakePlayer())
			{
				collect(player, npc, query, offers);
			}
		}
		if (offers.isEmpty() && PhantomMarketTowns.several())
		{
			final PhantomMarketTownModel.Town here = PhantomMarketTowns.of(player);
			for (Player shop : World.getPlayers())
			{
				if (shop.isInStoreMode() && (PhantomMarketTowns.of(shop) != here))
				{
					rows(player, shop, query, offers);
				}
			}
			for (Npc shop : PhantomStores.keepers())
			{
				if (PhantomMarketTowns.of(shop) != here)
				{
					rows(player, shop, query, offers);
				}
			}
		}
		offers.sort(query.preference());
		return offers;
	}

	static void answer(Player player, PhantomMarketQuery query, List<Quote> offers, int hop)
	{
		final Set<Integer> chosen = new HashSet<>();
		final AtomicBoolean marked = new AtomicBoolean();
		for (Quote offer : offers)
		{
			if (chosen.add(offer.store()))
			{
				final WorldObject shop = World.findObject(offer.store());
				ThreadPool.schedule(() -> reply(player, shop, query, offer, marked, hop), chosen.size() * 750);
				if (chosen.size() == 2)
				{
					break;
				}
			}
		}
		if (PhantomMarketDeals.enabled())
		{
			// Пока лавки набирали ответ, у всех названных строка успела смениться: игрок не должен остаться без ответа.
			ThreadPool.schedule(() -> PhantomMarketDeals.missed(player, query, marked.get(), hop), (chosen.size() + 1) * 750);
		}
	}

	private static void collect(Player player, WorldObject shop, PhantomMarketQuery query, List<Quote> offers)
	{
		if ((Math.abs(shop.getZ() - player.getZ()) <= 160) && (player.calculateDistance2D(shop) <= PhantomMarket.MARKET_RANGE))
		{
			rows(player, shop, query, offers);
		}
	}

	/** Строки одной лавки площади. Далеко ли игрок, не важно: на письмо и о своём товаре лавка отвечает и издали. */
	static void rows(Player player, WorldObject shop, PhantomMarketQuery query, List<Quote> offers)
	{
		if ((shop == player) || !square(shop) || BlockList.isBlocked(player, shop.getObjectId()) || player.isSilenceMode(shop.getObjectId()))
		{
			return;
		}
		final int distance = (int) player.calculateDistance2D(shop);
		if (shop instanceof Npc npc)
		{
			if (npc.isFakePlayer() && !npc.isDead() && !npc.isInCombat())
			{
				final List<Quote> rows = new ArrayList<>();
				PhantomStores.quotes(npc, query, distance, rows);
				rows.forEach(row -> PhantomMarketDeals.add(offers, player, row));
			}
			return;
		}
		if (!(shop instanceof Player hunter) || !PhantomHunterManager.getInstance().isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter)
			|| hunter.isInvisible() || hunter.isDead() || !hunter.isOnline() || hunter.isChatBanned() || BlockList.isBlocked(hunter, player))
		{
			return;
		}
		final PrivateStoreType type = query.buying() ? PrivateStoreType.SELL : PrivateStoreType.BUY;
		if (hunter.getPrivateStoreType() != type)
		{
			return;
		}
		final TradeList list = query.buying() ? hunter.getSellList() : hunter.getBuyList();
		synchronized (list)
		{
			if (list.isPackaged() || list.isLocked() || (hunter.getPrivateStoreType() != type))
			{
				return;
			}
			for (TradeItem row : list.getItems())
			{
				final int id = row.getItem().getId();
				final String name = row.getItem().getName();
				final long price = row.getPrice();
				if (!query.matches(id, name, price))
				{
					continue;
				}
				long count = row.getCount();
				if (query.buying())
				{
					final Item item = hunter.getInventory().getItemByObjectId(row.getObjectId());
					if ((item == null) || (item.getId() != id) || !item.isTradeable() || item.isEquipped() || (item.getEnchantLevel() != row.getEnchant()))
					{
						continue;
					}
					count = Math.min(count, item.getCount());
				}
				else
				{
					count = Math.min(count, hunter.getAdena() / price);
				}
				if (count > 0)
				{
					PhantomMarketDeals.add(offers, player, new Quote(shop.getObjectId(), row.getObjectId(), id, name, row.getEnchant(), count, price, distance));
				}
			}
		}
	}

	private static void reply(Player player, WorldObject shop, PhantomMarketQuery query, Quote offer, AtomicBoolean marked, int hop)
	{
		// На письмо лавка отвечает и тому, кто ещё не на площади.
		if (!(PhantomMarketDeals.enabled() ? listens(player) : active(player)) || (shop == null) || (World.findObject(offer.store()) != shop))
		{
			return;
		}
		final List<Quote> now = new ArrayList<>();
		rows(player, shop, query, now);
		for (Quote current : now)
		{
			if ((offer.object() != current.object()) || (offer.item() != current.item()) || (offer.price() != current.price()) || (offer.enchant() != current.enchant()))
			{
				continue;
			}
			say(player, shop, line(query, current, shop) + PhantomMarketDeals.promise(player, shop, query, current, hop));
			if (marked.compareAndSet(false, true))
			{
				player.sendPacket(new RadarControl(0, 1, shop.getX(), shop.getY(), shop.getZ()));
			}
			return;
		}
	}

	/** «продам +3 Меч ×1 по 500 аден, Гиран /target Имя». */
	static String line(PhantomMarketQuery query, Quote row, WorldObject shop)
	{
		final boolean en = PhantomSpeech.en();
		return (query.buying() ? (en ? "selling " : "продам ") : (en ? "buying " : "куплю ")) + goods(row) + (en ? " adena, " + PhantomMarketTowns.name(shop).en() : " аден, " + PhantomMarketTowns.name(shop).ru()) + " /target " + shop.getName();
	}

	/** «+3 Меч ×1 по 500». */
	static String goods(Quote row)
	{
		return (row.enchant() > 0 ? "+" + row.enchant() + " " : "") + row.name() + " ×" + row.stock() + (PhantomSpeech.en() ? " at " : " по ") + row.price();
	}

	/** В личку от хозяина лавки. */
	static void say(Player player, WorldObject shop, String line)
	{
		if (shop instanceof Player hunter)
		{
			PhantomCompanionManager.whisper(hunter, player, line);
		}
		else if (shop instanceof Npc npc)
		{
			player.sendPacket(new CreatureSay(npc, ChatType.WHISPER, npc.getName(), line));
		}
	}
}
