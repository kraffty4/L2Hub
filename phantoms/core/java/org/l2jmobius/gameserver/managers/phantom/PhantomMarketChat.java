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

/** Личные ответы на торговый запрос в Гиране. Не бронирует товар, не покупает от лица игрока. */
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
		return actor.isSpawned() && (actor.getInstanceId() == 0) && (Math.abs(actor.getZ() - PhantomMarket.GIRAN_SQUARE.getZ()) < 250)
			&& (actor.calculateDistance2D(PhantomMarket.GIRAN_SQUARE) <= PhantomMarket.MARKET_RANGE);
	}

	private static boolean active(Player player)
	{
		return PhantomHuntersConfig.HUNTER_MARKET_CHAT && square(player) && player.isOnline() && !player.isInOfflineMode()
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
		if ((query == null) || !square(player))
		{
			return false;
		}
		if (active(player) && allow(player.getObjectId(), System.currentTimeMillis()))
		{
			ThreadPool.schedule(() -> search(player, query), 650);
		}
		return true;
	}

	private static void search(Player player, PhantomMarketQuery query)
	{
		if (!active(player))
		{
			return;
		}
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
		offers.sort(query.preference());
		final Set<Integer> chosen = new HashSet<>();
		final AtomicBoolean marked = new AtomicBoolean();
		for (Quote offer : offers)
		{
			if (chosen.add(offer.store()))
			{
				final WorldObject shop = World.findObject(offer.store());
				ThreadPool.schedule(() -> reply(player, shop, query, offer, marked), chosen.size() * 750);
				if (chosen.size() == 2)
				{
					break;
				}
			}
		}
	}

	private static void collect(Player player, WorldObject shop, PhantomMarketQuery query, List<Quote> offers)
	{
		if ((shop == player) || !square(shop) || (Math.abs(shop.getZ() - player.getZ()) > 160)
			|| (player.calculateDistance2D(shop) > PhantomMarket.MARKET_RANGE)
			|| BlockList.isBlocked(player, shop.getObjectId()) || player.isSilenceMode(shop.getObjectId()))
		{
			return;
		}
		final int distance = (int) player.calculateDistance2D(shop);
		if (shop instanceof Npc npc)
		{
			if (npc.isFakePlayer() && !npc.isDead() && !npc.isInCombat())
			{
				PhantomStores.quotes(npc, query, distance, offers);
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
					offers.add(new Quote(shop.getObjectId(), row.getObjectId(), id, name, row.getEnchant(), count, price, distance));
				}
			}
		}
	}

	private static void reply(Player player, WorldObject shop, PhantomMarketQuery query, Quote offer, AtomicBoolean marked)
	{
		if (!active(player) || (shop == null) || (World.findObject(offer.store()) != shop))
		{
			return;
		}
		final List<Quote> now = new ArrayList<>();
		collect(player, shop, query, now);
		for (Quote current : now)
		{
			if ((offer.object() != current.object()) || (offer.item() != current.item()) || (offer.price() != current.price()) || (offer.enchant() != current.enchant()))
			{
				continue;
			}
			final boolean en = PhantomSpeech.en();
			final String verb = query.buying() ? (en ? "selling " : "продам ") : (en ? "buying " : "куплю ");
			final String enchant = current.enchant() > 0 ? "+" + current.enchant() + " " : "";
			final String line = verb + enchant + current.name() + " ×" + current.stock() + (en ? " at " : " по ") + current.price()
				+ (en ? " adena, Giran /target " : " аден, Гиран /target ") + shop.getName();
			if (shop instanceof Player hunter)
			{
				PhantomCompanionManager.whisper(hunter, player, line);
			}
			else if (shop instanceof Npc npc)
			{
				player.sendPacket(new CreatureSay(npc, ChatType.WHISPER, npc.getName(), line));
			}
			if (marked.compareAndSet(false, true))
			{
				player.sendPacket(new RadarControl(0, 1, shop.getX(), shop.getY(), shop.getZ()));
			}
			return;
		}
	}
}
