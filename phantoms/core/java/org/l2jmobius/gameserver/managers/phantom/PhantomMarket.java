// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.custom.OfflineTradeConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.OfflineTraderTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * L2Hub: лавка от нужды и рынок между охотниками (патч 0035, docs/PHANTOMS.md, раздел 4.18).
 * <ul>
 * <li>Лавка от нужды: охотник садится торговать, только когда ему не хватает адены на цель — профу или вещь, на которую копит ({@link PhantomHunterOutfit#shortfall}),
 * или когда сумка почти полна. Иначе ценный дроп носит с собой. Чем больше не хватает, тем дешевле ставит ({@link #desperation}).</li>
 * <li>Рынок: охотник в городе, у которого есть свободная адена, смотрит лавки на площади Гирана — охотников и живых игроков — и, если там есть вещь лучше надетой
 * не дороже магазина, идёт и покупает её настоящей покупкой в лавке ({@link TradeList#privateStoreBuy}), как живой игрок.
 * С {@code HunterEnchantBuyFromStores} (раздел 4.158) так же покупает свиток заточки, которого ему не хватает, — вместо выдачи из воздуха ({@link PhantomEnchantMarket}).</li>
 * <li>Скупка (docs/PHANTOMS.md, раздел 4.29; {@code HunterBuyStores}): охотник, который копит на вещь и накопил больше половины цены, садится
 * в лавку скупки «Куплю …» ({@link #buyOrder}); охотники, у которых такая вещь лежит в сумке, — и в скупку живого игрока тоже — приходят и продают ({@link #findSale}).</li>
 * </ul>
 */
final class PhantomMarket
{
	private static final Logger LOGGER = Logger.getLogger(PhantomMarket.class.getName());

	/** Площадь Гирана у гейткипера: тут стоят лавки (как в {@code PhantomHunterManager}). */
	static final Location GIRAN_SQUARE = new Location(82698, 148638, -3470);
	/** Лавки дальше этого от площади — не рынок. */
	static final int MARKET_RANGE = 2500;
	/** На рынке — не дороже цены магазина × это. */
	private static final double MAX_PRICE_FACTOR = 1.0;
	/** Скидка от нужды: не хватает всего — цена × (1 − это). */
	private static final double DESPERATION = 0.3;
	/** Вещь уже не продалась раз — ещё × это. */
	private static final double UNSOLD_DISCOUNT = 0.85;

	/** Лавка скупки: не меньше столькой доли цены магазина — дешевле никто не продаст. */
	private static final double MIN_BUY_FACTOR = 0.5;

	/**
	 * Сделка с чужой лавкой: купить в лавке продажи или продать в лавку скупки (патч рынка 4.29).
	 * @param storeId хозяин лавки (objectId)
	 * @param objectId вещь: в лавке продажи — его, в скупку — своя
	 * @param itemId её шаблон
	 * @param count сколько
	 * @param price цена за штуку в лавке
	 * @param name название — для лога
	 * @param sale {@code true} — продать в его скупку, {@code false} — купить у него
	 * @param enchant свиток для заточки (раздел 4.158, {@link PhantomEnchantMarket}): покупка со сверкой, без примерки
	 */
	record Offer(int storeId, int objectId, int itemId, long count, long price, String name, boolean sale, boolean enchant)
	{
		Offer(int storeId, int objectId, int itemId, long count, long price, String name, boolean sale)
		{
			this(storeId, objectId, itemId, count, price, name, sale, false);
		}
	}

	/**
	 * Заказ своей лавки скупки: вещь, на которую копит, по цене со скидкой.
	 * @param itemId вещь
	 * @param price сколько даёт
	 * @param shopPrice цена в магазине — для лога
	 * @param name название
	 * @param count сколько штук
	 */
	record Order(int itemId, long price, long shopPrice, String name, long count)
	{
		Order(int itemId, long price, long shopPrice, String name)
		{
			this(itemId, price, shopPrice, name, 1);
		}
	}

	private PhantomMarket()
	{
	}

	// ---------- Цены вслед за рейтами ----------

	/**
	 * Во сколько раз фантом продаёт дороже из-за рейтов (docs/PHANTOMS.md, раздел 4.92, {@code HunterStorePricesFollowRates}). Считается при каждом обращении: так подхватывается {@code //reload config}.
	 * Только там, где фантом продаёт: покупай он у живого по той же наценке, купленное в магазине можно было бы сдавать ему без конца.
	 * @return множитель цены, не меньше 1
	 */
	static double rateFactor()
	{
		if (!PhantomHuntersConfig.HUNTER_STORE_PRICES_FOLLOW_RATES)
		{
			return 1;
		}
		// Записи для адены нет — она падает по общему множителю дропа, как в NpcTemplate.calculateDrop.
		final Float adena = RatesConfig.RATE_DROP_AMOUNT_BY_ID.get(Inventory.ADENA_ID);
		return rateFactor(adena != null ? adena : RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER, RatesConfig.RATE_XP);
	}

	/**
	 * @param adena рейт адены
	 * @param xp рейт опыта
	 * @return адена / опыт, не меньше 1
	 */
	static double rateFactor(double adena, double xp)
	{
		return xp > 0 ? Math.max(1, adena / xp) : 1;
	}

	/**
	 * Дороже этого охотник на рынке не купит. Фантом поднял цены вслед за рейтами, и потолок поднимается с ними, иначе охотники перестанут покупать друг у друга.
	 * У живого продавца потолок прежний: он и так может поставить любую цену, а охотник не должен переплачивать ему за купленное в магазине.
	 * @param reference цена магазина
	 * @param phantomSeller продаёт фантом
	 * @param rates множитель {@link #rateFactor()}
	 * @return потолок цены за штуку
	 */
	static double priceCeiling(long reference, boolean phantomSeller, double rates)
	{
		return reference * MAX_PRICE_FACTOR * (phantomSeller ? rates : 1);
	}

	// ---------- Лавка от нужды ----------

	/**
	 * @param player охотник
	 * @param template его шаблон
	 * @return есть зачем садиться в лавку: не хватает адены на цель или сумка почти полна ({@link PhantomHunterOutfit#bagFull}) — продать, даже если ни на что не копит
	 */
	static boolean needsStore(Player player, PhantomTemplate template)
	{
		return (PhantomHunterOutfit.shortfall(player, template) > 0) || PhantomHunterOutfit.bagFull(player);
	}

	/**
	 * Цена от нужды: × (1 − {@value #DESPERATION} × доля нехватки до цели); вещь уже не продалась — ещё × {@value #UNSOLD_DISCOUNT}.
	 * @param player охотник
	 * @param template его шаблон
	 * @param unsoldBefore в лавке есть то, что уже не продалось
	 * @return множитель к цене лавки
	 */
	static double desperation(Player player, PhantomTemplate template, boolean unsoldBefore)
	{
		return desperation(player, template, unsoldBefore, 0);
	}

	/** @param spent сколько он ещё отдаст за дорогу до лавки: нужда вырастет на столько же */
	static double desperation(Player player, PhantomTemplate template, boolean unsoldBefore, long spent)
	{
		final long missing = PhantomHunterOutfit.shortfall(player, template);
		final long shortfall = missing > 0 ? missing + spent : 0; // ни на что не копит — и после билета не начнёт
		final double goal = shortfall + Math.max(0, player.getAdena() - spent);
		final double need = goal > 0 ? Math.min(1, shortfall / goal) : 0;
		return (1 - (DESPERATION * need)) * (unsoldBefore ? UNSOLD_DISCOUNT : 1);
	}

	// ---------- Рынок ----------

	/**
	 * Лучшее предложение для охотника в лавках Гирана: вещь лучше надетой ({@link PhantomHunterOutfit#isUpgrade}), не дороже потолка ({@link #priceCeiling}), по карману со свободной адены;
	 * из таких — самая сильная (дороже по цене магазина). Шмота нет, а охотник в этот заход решил купить свиток заточки в лавке, — свиток ({@link PhantomEnchantMarket#offer}, раздел 4.158).
	 * @param buyer охотник
	 * @return предложение или {@code null}
	 */
	static Offer findOffer(Player buyer)
	{
		final Offer gear = findGear(buyer);
		return gear != null ? gear : PhantomEnchantMarket.offer(buyer);
	}

	/**
	 * Шмот лучше надетого в лавках Гирана (см. {@link #findOffer}), без свитков заточки.
	 * @param buyer охотник
	 * @return предложение или {@code null}
	 */
	static Offer findGear(Player buyer)
	{
		final long free = PhantomWallet.market(buyer);
		if (free <= 0)
		{
			return null;
		}

		final double rates = rateFactor();
		final int promised = PhantomCraftChain.promised(buyer); // эту вещь ему делают на заказ
		Offer best = null;
		long bestValue = 0;
		double bestRank = 1;
		long bestAsking = 0; // цена с поправкой на доброе имя продавца
		for (Player seller : World.getPlayers())
		{
			if ((seller == buyer) || (seller.getPrivateStoreType() != PrivateStoreType.SELL) || (PhantomMarketTowns.of(seller) == null))
			{
				continue;
			}

			if ((PhantomWallet.careful() && (seller.getSellList().isPackaged() || seller.getSellList().isLocked())) || PhantomRepute.shuns(buyer, seller, PhantomReputeModel.Kind.TRADE))
			{
				continue;
			}
			final boolean phantom = PhantomManager.getInstance().isPhantom(seller);
			final long fare = PhantomMarketTowns.fare(buyer, seller); // лететь за вещью дороже, чем взять её в магазине, незачем
			final long there = free - PhantomMarketTowns.grows(buyer, PhantomMarketTowns.name(seller), fare); // купить и остаться там без денег на дорогу домой — тоже
			for (TradeItem trade : seller.getSellList().getItems())
			{
				final Item item = seller.getInventory().getItemByObjectId(trade.getObjectId());
				if ((item == null) || (trade.getPrice() <= 0) || PhantomMarketDeals.taken(seller, seller.getSellList(), trade.getObjectId(), item.getId(), 1) || ((trade.getPrice() + fare) > there) || ((trade.getPrice() + fare) > priceCeiling(item.getTemplate().getReferencePrice(), phantom, rates)))
				{
					continue;
				}
				final double rank = (promised >= 0) && (BodyPart.getPaperdollIndex(item.getTemplate().getBodyPart()) == promised) ? 0 : PhantomHunterOutfit.upgradeRank(buyer, item);
				if ((rank < bestRank) || !PhantomWallet.fits(buyer, seller, item, trade.getPrice(), there, true))
				{
					continue;
				}

				final long value = item.getTemplate().getReferencePrice();
				if ((rank > bestRank) || (value > bestValue) || ((PhantomWallet.careful() || PhantomRepute.enabled() || PhantomMarketTowns.enabled()) && (value == bestValue) && (best != null) && ((PhantomRepute.asking(buyer, seller, trade.getPrice()) + fare) < bestAsking)))
				{
					bestAsking = PhantomRepute.asking(buyer, seller, trade.getPrice()) + fare;
					best = new Offer(seller.getObjectId(), trade.getObjectId(), item.getId(), 1, trade.getPrice(), item.getName(), false);
					bestValue = value;
					bestRank = rank;
				}
			}
		}
		return best;
	}

	/**
	 * Лучшая продажа в лавки скупки на площади Гирана (охотников и живых игроков; {@code HunterBuyStores}): у охотника в сумке лежит то, что там скупают,
	 * — то, что он и так отдал бы ({@link PhantomHunterOutfit#junk}), — и дают больше, чем NPC (полцены магазина). Из таких — где выручка больше.
	 * Дальняя скупка, которая не окупит дорогу туда и обратно, в выбор не попадает: иначе она заслонила бы ближнюю.
	 * @param seller охотник
	 * @return продажа или {@code null}
	 */
	static Offer findSale(Player seller)
	{
		if (!PhantomHuntersConfig.HUNTER_BUY_STORES)
		{
			return null;
		}

		Offer best = null;
		long bestValue = 0;
		for (Player buyer : World.getPlayers())
		{
			if ((buyer == seller) || (buyer.getPrivateStoreType() != PrivateStoreType.BUY) || (PhantomMarketTowns.of(buyer) == null))
			{
				continue;
			}
			final boolean towns = PhantomMarketTowns.enabled();
			final long ticket = PhantomMarketTowns.ticket(seller, buyer);
			final long road = PhantomMarketTowns.road(seller, PhantomMarketTowns.name(buyer), ticket);
			if (towns && (ticket > seller.getAdena()))
			{
				continue; // не на что лететь
			}

			for (TradeItem wanted : buyer.getBuyList().getItems())
			{
				final long price = wanted.getPrice();
				if ((price <= 0) || (price < (wanted.getItem().getReferencePrice() / 2)))
				{
					continue;
				}
				for (Item item : seller.getInventory().getAllItemsByItemId(wanted.getItem().getId()))
				{
					if (!PhantomHunterOutfit.junk(seller, item) || !item.isTradeable())
					{
						continue;
					}
					final long count = Math.min(Math.min(item.getCount(), wanted.getCount()), buyer.getAdena() / price);
					final long left = (count * price) - road;
					// За вычетом дороги должно остаться больше, чем дал бы торговец здесь; рынок один — хотя бы сама дорога.
					final boolean worth = (road == 0) || (towns ? left > (count * (wanted.getItem().getReferencePrice() / 2)) : left >= 0);
					if ((count > 0) && worth && ((best == null) || (left > bestValue)) && !PhantomMarketDeals.taken(buyer, buyer.getBuyList(), 0, item.getId(), count))
					{
						best = new Offer(buyer.getObjectId(), item.getObjectId(), item.getId(), count, price, item.getName(), true);
						bestValue = left;
					}
				}
			}
		}
		return best;
	}

	/**
	 * @param offer предложение
	 * @return хозяин лавки, если она ещё открыта (продажи — для покупки, скупки — для продажи), или {@code null}
	 */
	static Player seller(Offer offer)
	{
		final Player store = World.getPlayer(offer.storeId());
		return (store != null) && (store.getPrivateStoreType() == (offer.sale() ? PrivateStoreType.BUY : PrivateStoreType.SELL)) ? store : null;
	}

	/**
	 * Продать в лавку скупки, как живой игрок (то же, что {@code RequestPrivateStoreSell}): {@link TradeList#privateStoreSell}, заполненная скупка закрывается.
	 * @param seller охотник
	 * @param offer продажа из {@link #findSale}
	 * @return продал
	 */
	static boolean sell(Player seller, Offer offer)
	{
		final Player buyer = seller(offer);
		if (buyer == null)
		{
			return false;
		}

		final TradeList list = buyer.getBuyList();
		if (PhantomMarketDeals.taken(buyer, list, 0, offer.itemId(), offer.count()))
		{
			return false;
		}
		final long before = seller.getAdena();
		if (!list.privateStoreSell(seller, new RequestTrade[] { PhantomCompat.requestTrade(offer.objectId(), offer.itemId(), offer.count(), offer.price()) }))
		{
			return false;
		}

		if (OfflineTradeConfig.OFFLINE_TRADE_ENABLE && OfflineTradeConfig.STORE_OFFLINE_TRADE_IN_REALTIME && ((buyer.getClient() == null) || buyer.getClient().isDetached()))
		{
			OfflineTraderTable.getInstance().onTransaction(buyer, list.getItemCount() == 0, false);
		}
		if (list.getItemCount() == 0)
		{
			buyer.setPrivateStoreType(PrivateStoreType.NONE);
			buyer.broadcastUserInfo();
		}
		PhantomMarketMemory.deal(offer.itemId(), offer.count(), offer.price(), false);
		PhantomClanTrials.getInstance().onDeal(buyer, offer.itemId(), offer.count() * offer.price());
		PhantomRepute.dealt(buyer, seller, offer.itemId(), offer.count(), offer.price(), true);
		LOGGER.info(PhantomMarket.class.getSimpleName() + ": " + seller.getName() + " sold " + offer.name() + (offer.count() > 1 ? " x" + offer.count() : "") + " to " + buyer.getName() + " for " + (seller.getAdena() - before) + "; " + seller.getAdena() + " adena.");
		return true;
	}

	/**
	 * Заказ лавки скупки ({@code HunterBuyStores}): вещь, на которую копит ({@link PhantomHunterOutfit#want}), — цена магазина × характер
	 * ({@link #buyFactor}), но не больше того, что можно на неё потратить; дешевле {@value #MIN_BUY_FACTOR} цены магазина — не заказ (никто не продаст).
	 * @param player охотник
	 * @param template его шаблон
	 * @return заказ или {@code null}: не копит на вещь или накопил слишком мало
	 */
	static Order buyOrder(Player player, PhantomTemplate template)
	{
		return buyOrder(player, template, 0);
	}

	/** @param spent сколько он сперва отдаст за дорогу: заказ — на то, что останется */
	static Order buyOrder(Player player, PhantomTemplate template, long spent)
	{
		if (!PhantomHuntersConfig.HUNTER_BUY_STORES)
		{
			return null;
		}
		// Пробный запрос до открытия лавки не оформляет заказ и не списывает денег.
		final Order skin = PhantomCraftOrders.buyOrder(player, spent);
		if (skin != null)
		{
			return skin;
		}
		final Order scarce = PhantomScarcity.buyOrder(player, spent);
		if (scarce != null)
		{
			return scarce;
		}
		final PhantomHunterOutfit.Want want = PhantomHunterOutfit.want(player, template);
		final ItemTemplate item = want == null ? null : ItemData.getInstance().getTemplate(want.itemId());
		if ((item == null) || !item.isTradeable())
		{
			return null;
		}
		final long price = Math.min(Math.round(want.price() * buyFactor(template)), Math.min(want.price() - want.missing(), player.getAdena()) - spent);
		return price < (want.price() * MIN_BUY_FACTOR) ? null : new Order(want.itemId(), price, want.price(), item.getName());
	}

	/**
	 * Характер в скупке: 0,55–0,85 цены магазина, у каждого своя (по имени).
	 */
	static double buyFactor(PhantomTemplate template)
	{
		return 0.55 + ((Math.abs((template.getName() + "buy").toLowerCase().hashCode()) % 31) / 100.0);
	}

	/**
	 * Купить в лавке, как живой игрок (то же, что {@code RequestPrivateStoreBuy}): {@link TradeList#privateStoreBuy}, опустевшая лавка закрывается; купленное — надеть.
	 * Свиток для заточки (раздел 4.158) — своей покупкой со сверкой ({@link PhantomEnchantMarket#buy}).
	 * @param buyer охотник
	 * @param offer предложение
	 * @return купил
	 */
	static boolean buy(Player buyer, Offer offer)
	{
		final Player seller = seller(offer);
		if (seller == null)
		{
			return false;
		}
		if (offer.enchant())
		{
			return PhantomEnchantMarket.buy(buyer, seller, offer);
		}

		final TradeList list = seller.getSellList();
		// По дороге строку могли снять или переоценить. Проверяем под тем же монитором, что privateStoreBuy.
		synchronized (list)
		{
			final int objectId = offer.objectId();
			final int itemId = offer.itemId();
			final long price = offer.price();
			final long buyerBefore = buyer.getAdena();
			if ((seller == buyer) || (seller.getPrivateStoreType() != PrivateStoreType.SELL) || list.isPackaged() || (price <= 0) || (buyerBefore < price))
			{
				return false;
			}
			final Item item = seller.getInventory().getItemByObjectId(objectId);
			if ((item == null) || (item.getId() != itemId) || (item.getCount() < 1))
			{
				return false;
			}
			if (list.getItems().stream().noneMatch(line -> (line.getObjectId() == objectId) && (line.getItem().getId() == itemId) && (line.getPrice() == price) && (line.getCount() > 0)))
			{
				return false;
			}

			if (PhantomMarketDeals.taken(seller, list, objectId, itemId, 1) || !PhantomWallet.canBuy(buyer, seller, item, price))
			{
				return false;
			}
			final long sellerBefore = seller.getAdena();
			final boolean stack = item.isStackable();
			final long have = stack ? buyer.getInventory().getInventoryItemCount(itemId, -1) : 0;
			final long stock = item.getCount();
			final Set<RequestTrade> request = new HashSet<>();
			request.add(PhantomCompat.requestTrade(objectId, itemId, 1, price));
			if ((list.privateStoreBuy(buyer, request) != 0) || (buyer.getAdena() != (buyerBefore - price)) || (seller.getAdena() != (sellerBefore + price)))
			{
				return false;
			}

			// У экипировки переходит тот же объект. В самопроверке твинков бывает и товар из стопки.
			final Item left = seller.getInventory().getItemByObjectId(objectId);
			if (stack)
			{
				if (((left == null ? 0 : left.getCount()) != (stock - 1)) || (buyer.getInventory().getInventoryItemCount(itemId, -1) != (have + 1)))
				{
					return false;
				}
			}
			else if ((left != null) || (buyer.getInventory().getItemByObjectId(objectId) != item))
			{
				return false;
			}
		}

		sold(seller, list);
		PhantomHunterOutfit.equipBetterDrops(buyer);
		final boolean phantom = PhantomManager.getInstance().isPhantom(seller);
		PhantomMarketMemory.deal(offer.itemId(), 1, offer.price(), true, phantom ? rateFactor() : 1, phantom ? PhantomMarketMemory.Origin.PHANTOM : PhantomMarketMemory.Origin.PLAYER);
		PhantomClanTrials.getInstance().onDeal(seller, offer.itemId(), offer.price());
		PhantomRepute.dealt(seller, buyer, offer.itemId(), 1, offer.price(), false);
		LOGGER.info(PhantomMarket.class.getSimpleName() + ": " + buyer.getName() + " bought " + offer.name() + " from " + seller.getName() + " for " + offer.price() + "; " + buyer.getAdena() + " adena.");
		return true;
	}

	/**
	 * После продажи из лавки, как {@code RequestPrivateStoreBuy}: офлайн-торговцу — запись в таблицу, опустевшая лавка закрывается.
	 * @param seller хозяин лавки
	 * @param list его лавка продажи
	 */
	static void sold(Player seller, TradeList list)
	{
		if (OfflineTradeConfig.OFFLINE_TRADE_ENABLE && OfflineTradeConfig.STORE_OFFLINE_TRADE_IN_REALTIME && ((seller.getClient() == null) || seller.getClient().isDetached()))
		{
			OfflineTraderTable.getInstance().onTransaction(seller, list.getItemCount() == 0, false);
		}
		if (list.getItemCount() == 0)
		{
			seller.setPrivateStoreType(PrivateStoreType.NONE);
			seller.broadcastUserInfo();
		}
	}
}
