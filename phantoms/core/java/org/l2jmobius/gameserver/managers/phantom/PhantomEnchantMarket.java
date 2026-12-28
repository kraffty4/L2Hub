// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * L2Hub: свиток заточки из настоящей лавки (docs/PHANTOMS.md, раздел 4.158; ключ {@code HunterEnchantBuyFromStores}, по умолчанию выключен).
 * <p>
 * Раньше охотник, которому не хватало свитка, получал его из воздуха по цене рынка ({@link PhantomEnchant#chore}), и живой игрок с лавкой свитков в Гиране
 * покупателя-охотника не видел никогда. Теперь в городе, перед выдачей, охотник смотрит лавки продажи на площади Гирана (живые, охотники, гномы-твинки — те же,
 * что у рынка шмота, {@link PhantomMarket}): есть свиток не дороже сегодняшней цены, магазина города и бюджета заточки — заточка ждёт ({@link #defer}),
 * а охотник после дел идёт на рынок тем же путём, что за шмотом ({@code PhantomHunterManager.goShopping} → {@link PhantomMarket#findOffer} → {@link #offer}),
 * и покупает один свиток или запас при скидке (раздел 4.168) настоящей покупкой в лавке со сверкой ({@link #buy}). Купил — точит сразу этим свитком. Не вышло (лавка закрылась, свиток купили раньше,
 * цену подняли, не хватило денег, не дошёл, ушёл к NPC события) — при уходе из города выдача, как раньше ({@link #leftTown}).
 * <p>
 * Врезки в {@code PhantomHunterManager} — две строки: обёртка дел в городе ({@link #townChores}) и {@link #leftTown} в начале {@code backToHunt}.
 * Правила чисел без сервера — {@link PhantomEnchantMarketModel}, их проверка — {@link PhantomEnchantMarketModelTest}.
 */
final class PhantomEnchantMarket
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEnchantMarket.class.getName());

	/** Решение идти за свитком живёт столько: поход на рынок ({@code SHOP_TIMEOUT} — 2 минуты) с запасом. Дольше — забыто, без выдачи. */
	private static final long NEED_TTL = 600000;
	/** Самопроверка ждёт троих фантомов в мире: проверяет каждые столько и не больше стольких раз. */
	private static final long TEST_RETRY = 15000;
	private static final int TEST_TRIES = 40;
	/** Свитки для самопроверки: оружие и доспех грейда D, id у хроник общие. */
	private static final int TEST_SCROLL = 955;
	private static final int TEST_FILLER = 956;

	/** Дела в городе идут из {@code PhantomHunterManager.town}: только там за ними следует поход на рынок. */
	private static final ThreadLocal<Boolean> TURN = new ThreadLocal<>();
	/** Кто решил купить свиток в лавке: objectId охотника. */
	private static final Map<Integer, Need> NEEDS = new ConcurrentHashMap<>();

	/**
	 * Решение купить свиток в лавке.
	 * @param scrollId свиток
	 * @param marketPrice почём выдал бы сервер
	 * @param usual цена за штуку с учётом магазина исходного города, без ограничения бюджетом
	 * @param limit дороже не берёт ({@link PhantomEnchantMarketModel#limit})
	 * @param budget что оставалось от бюджета заточки
	 * @param until до какого времени решение живо
	 */
	record Need(int scrollId, long marketPrice, long usual, long limit, long budget, long until, boolean walked)
	{
	}

	private PhantomEnchantMarket()
	{
	}

	/**
	 * Дела в городе у охотника ({@code PhantomHunterManager.town}): на время дел заточка может отложить свиток до рынка. Прежнее решение (прошлого захода) забывается.
	 * Ключ выключен — просто дела.
	 * @param player охотник
	 * @param market после дел он может пойти на рынок (не стоит в афк)
	 * @param chores дела ({@link PhantomHunterOutfit#townChores})
	 * @return что сделал
	 */
	static List<String> townChores(Player player, boolean market, Supplier<List<String>> chores)
	{
		if (!PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES)
		{
			return chores.get();
		}
		NEEDS.remove(player.getObjectId());
		if (!market)
		{
			return chores.get();
		}
		TURN.set(Boolean.TRUE);
		try
		{
			return chores.get();
		}
		finally
		{
			TURN.remove();
		}
	}

	/**
	 * @return заточка сейчас идёт в делах {@link #townChores} и может ждать рынка
	 */
	static boolean turn()
	{
		return TURN.get() == Boolean.TRUE;
	}

	/**
	 * Охотнику не хватает свитка: есть ли он в лавках. Есть — запомнить, заточка ждёт рынка. Шмот лучше надетого в лавках важнее
	 * ({@link PhantomMarket#findGear}): поход будет за ним, а свиток — выдачей, как раньше.
	 * @param player охотник
	 * @param scrollId свиток
	 * @param marketPrice почём выдал бы сервер
	 * @param budget что осталось от бюджета заточки
	 * @param walked поход к торговцам исключает заочную покупку даже при смене настроек в пути
	 * @return запись для журнала дел или {@code null}, если предложения нет
	 */
	static String defer(Player player, int scrollId, long marketPrice, long budget, boolean walked)
	{
		if (!PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES || (PhantomMarket.findGear(player) != null))
		{
			return null;
		}
		final long usual = PhantomEnchantMarketModel.limit(marketPrice, PhantomHunterOutfit.townGoods(player).getOrDefault(scrollId, 0L), Long.MAX_VALUE);
		final long limit = Math.min(usual, Math.max(0, budget));
		final PhantomMarket.Offer offer = find(player, scrollId, limit, marketPrice);
		final Player seller = offer == null ? null : PhantomMarket.seller(offer);
		if (seller == null)
		{
			return null;
		}
		NEEDS.put(player.getObjectId(), new Need(scrollId, marketPrice, usual, limit, budget, System.currentTimeMillis() + NEED_TTL, walked));
		LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + player.getName() + " needs " + offer.name() + ": " + seller.getName() + " sells it for " + offer.price() + " (market " + marketPrice + ", up to " + limit + "), enchanting waits for the market.");
		return "свиток — в лавке у " + seller.getName() + " за " + offer.price();
	}

	/**
	 * Для {@link PhantomMarket#findOffer}: охотник в этот заход решил купить свиток в лавке — где он сейчас лучший.
	 * @param buyer охотник
	 * @return предложение или {@code null}
	 */
	static PhantomMarket.Offer offer(Player buyer)
	{
		if (!PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES)
		{
			return null;
		}
		final Need need = NEEDS.get(buyer.getObjectId());
		if ((need == null) || (System.currentTimeMillis() > need.until()) || (buyer.getInventory().getItemByItemId(need.scrollId()) != null))
		{
			return null;
		}
		return find(buyer, need.scrollId(), need.limit(), need.marketPrice());
	}

	/**
	 * Лучший свиток в лавках продажи на площади Гирана: годится по {@link PhantomEnchantMarketModel#acceptable} (потолок рынка — {@link PhantomMarket#priceCeiling}),
	 * из таких — дешевле, при равной цене — у живого. Пакетные лавки («всё разом») не в счёт: штуку из них не купить.
	 * @param buyer охотник
	 * @param scrollId свиток
	 * @param limit дороже не берёт
	 * @param marketPrice почём выдал бы сервер
	 * @return предложение или {@code null}
	 */
	static PhantomMarket.Offer find(Player buyer, int scrollId, long limit, long marketPrice)
	{
		final ItemTemplate scroll = ItemData.getInstance().getTemplate(scrollId);
		if ((scroll == null) || (limit <= 0))
		{
			return null;
		}

		final double rates = PhantomMarket.rateFactor();
		PhantomMarket.Offer best = null;
		boolean bestLiving = false;
		long bestAsking = 0;
		for (Player seller : World.getPlayers())
		{
			if ((seller == buyer) || (seller.getPrivateStoreType() != PrivateStoreType.SELL) || (PhantomMarketTowns.of(seller) == null) || seller.getSellList().isPackaged() || PhantomRepute.shuns(buyer, seller, PhantomReputeModel.Kind.TRADE))
			{
				continue;
			}

			final boolean living = !PhantomManager.getInstance().isPhantom(seller);
			final double ceiling = PhantomMarket.priceCeiling(scroll.getReferencePrice(), !living, rates);
			final long travel = PhantomMarketTowns.ticket(buyer, seller);
			for (TradeItem trade : seller.getSellList().getItems())
			{
				if (trade.getItem().getId() != scrollId)
				{
					continue;
				}
				final Item item = seller.getInventory().getItemByObjectId(trade.getObjectId());
				if ((item == null) || (item.getId() != scrollId) || !PhantomEnchantMarketModel.acceptable(trade.getPrice(), Math.min(PhantomMarketDeals.spare(seller.getObjectId(), trade.getObjectId(), scrollId, trade.getCount()), item.getCount()), limit, ceiling, travel, marketPrice, purse(buyer, seller, travel)))
				{
					continue;
				}
				final long asking = PhantomRepute.asking(buyer, seller, trade.getPrice()) + PhantomMarketTowns.fare(buyer, seller);
				if (PhantomEnchantMarketModel.better(asking, living, bestAsking, bestLiving))
				{
					bestAsking = asking;
					best = new PhantomMarket.Offer(seller.getObjectId(), trade.getObjectId(), scrollId, 1, trade.getPrice(), item.getName(), false, true);
					bestLiving = living;
				}
			}
		}
		return best;
	}

	/** Сколько он может отдать за свиток вместе с билетом. На рынке свободные деньги считают заново, с дорогой домой уже оттуда: не хватит — билет оплачен зря. */
	private static long purse(Player buyer, Player seller, long travel)
	{
		return (travel <= 0) || !PhantomFares.enabled() ? buyer.getAdena() : PhantomHunterOutfit.spareAdena(buyer) - PhantomMarketTowns.grows(buyer, PhantomMarketTowns.name(seller), travel);
	}

	/**
	 * Купить свиток в лавке (из {@link PhantomMarket#buy}): тот же {@link TradeList#privateStoreBuy}, что у живого, но со сверкой до и после. Перед покупкой — строка лавки ещё та же
	 * (свиток, цена, хоть одна штука, лавка не пакетная) и денег хватает; после — у покупателя прибавилось заказанное количество и списана его стоимость. Для партии также сверяем остаток и оплату у продавца. Не сошлось — ничего не записано,
	 * а если сервер взял деньги и не отдал свиток — деньги возвращаются. Сошлось — сделка в памяти рынка с пометкой продавца, примерки нет; если свиток куплен
	 * по решению заточки ({@link #defer}), охотник точит сразу. Для партии — одна попытка ({@link PhantomEnchant.Mode#FIRST}).
	 * @param buyer охотник
	 * @param seller хозяин открытой лавки продажи
	 * @param offer предложение
	 * @return купил
	 */
	static boolean buy(Player buyer, Player seller, PhantomMarket.Offer offer)
	{
		final TradeList list = seller.getSellList();
		final int itemId = offer.itemId();
		final long price = offer.price();
		final Need need = NEEDS.get(buyer.getObjectId());
		// Справочник городских цен может обновляться с диска. Не держим при этом замок чужой лавки.
		final boolean stockUp = (need != null) && PhantomScrollStock.enabled();
		final long localPrice = stockUp ? PhantomScrollStock.usual(buyer, itemId) : 0;
		final PhantomScrollStock.Order order;
		synchronized (list)
		{
			final TradeItem trade = trade(list, offer.objectId());
			final long spare = trade == null ? 0 : PhantomMarketDeals.spare(seller.getObjectId(), offer.objectId(), itemId, trade.getCount());
			final String why = trade == null ? "the store has no such line" : trade.getItem().getId() != itemId ? "another item in the line" : trade.getPrice() != price ? "the price is " + trade.getPrice() + " now" : trade.getCount() < 1 ? "none left" : spare < 1 ? "held for a player" : list.isPackaged() ? "a package store" : buyer.getAdena() < price ? "not enough adena (" + buyer.getAdena() + ")" : null;
			if (why != null)
			{
				LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + buyer.getName() + " did not buy " + offer.name() + " from " + seller.getName() + " for " + price + ": " + why + ".");
				return false;
			}

			final Item source = seller.getInventory().getItemByObjectId(offer.objectId());
			if ((buyer == seller) || (stockUp && (NEEDS.get(buyer.getObjectId()) != need)) || (seller.getPrivateStoreType() != PrivateStoreType.SELL) || (source == null) || (source.getId() != itemId) || (source.getCount() < 1))
			{
				return false;
			}
			order = stockUp ? PhantomScrollStock.order(buyer, seller, need, source, price, spare, localPrice) : PhantomScrollStock.Order.SINGLE;
			if (order.count() == 0)
			{
				return false;
			}
			final boolean bulk = order.count() > 1;
			final long total = price * order.count(); // количество уже ограничено бюджетом, делённым на цену
			final long stock = bulk ? count(seller, itemId) : 0;
			final long sellerBefore = seller.getAdena();
			final long have = count(buyer, itemId);
			final long adena = buyer.getAdena();
			final Set<RequestTrade> request = new HashSet<>();
			if (order.pieces().isEmpty())
			{
				request.add(PhantomCompat.requestTrade(offer.objectId(), itemId, order.count(), price));
			}
			else
			{
				for (int id : order.pieces())
				{
					if (PhantomMarketDeals.taken(seller, list, id, itemId, 1))
					{
						return false;
					}
					request.add(PhantomCompat.requestTrade(id, itemId, 1, price));
				}
				if (request.size() != order.count())
				{
					return false;
				}
			}
			final int result = list.privateStoreBuy(buyer, request);
			final long haveAfter = count(buyer, itemId);
			final long adenaAfter = buyer.getAdena();
			final long remaining = bulk ? count(seller, itemId) : 0;
			final boolean credited = seller.getAdena() == (sellerBefore + total);
			if ((result != 0) || !PhantomEnchantMarketModel.settled(have, haveAfter, adena, adenaAfter, total, order.count())
				|| (bulk && (!credited || (remaining != (stock - order.count())) || !order.received(buyer, itemId))))
			{
				// Не возвращать деньги за счёт продавца по одному лишь изменению кошелька покупателя.
				final long refund = bulk ? (credited && (remaining == stock) && (haveAfter == have) && (adenaAfter == (adena - total)) ? total : 0)
					: credited ? Math.min(total, PhantomEnchantMarketModel.refund(have, haveAfter, adena, adenaAfter)) : 0; // кошелёк мог уменьшить другой расход в тот же миг
				if (refund > 0)
				{
					if (PhantomCompat.reduceAdena(seller, ItemProcessType.TRANSFER, refund, buyer, false))
					{
						PhantomCompat.addAdena(buyer, ItemProcessType.TRANSFER, refund, seller, false);
					}
					else
					{
						LOGGER.warning(PhantomEnchantMarket.class.getSimpleName() + ": " + buyer.getName() + " paid " + refund + " to " + seller.getName() + " without the scroll, refund failed.");
					}
				}
				if (bulk && ((haveAfter != have) || (buyer.getAdena() != adena) || (remaining != stock) || (seller.getAdena() != sellerBefore)))
				{
					// Неясный результат после движения товара или денег. Никакой повторной покупки при выходе из города.
					NEEDS.remove(buyer.getObjectId(), need);
					LOGGER.warning("PhantomEnchantMarket: check bulk purchase of " + itemId + " x" + order.count() + ", stock " + stock + " -> " + remaining + ", seller adena " + sellerBefore + " -> " + seller.getAdena());
				}
				LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + buyer.getName() + " did not buy " + offer.name() + " from " + seller.getName() + " for " + total + ": store result " + result + ", scrolls " + have + " -> " + haveAfter + ", adena " + adena + " -> " + adenaAfter + (refund > 0 ? ", refunded " + refund : "") + ".");
				return false;
			}
		}

		PhantomMarket.sold(seller, list);
		final boolean phantom = PhantomManager.getInstance().isPhantom(seller);
		PhantomMarketMemory.deal(itemId, order.count(), price, true, phantom ? PhantomMarket.rateFactor() : 1, phantom ? PhantomMarketMemory.Origin.PHANTOM : PhantomMarketMemory.Origin.PLAYER);
		PhantomRepute.dealt(seller, buyer, itemId, order.count(), price, false);
		LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + buyer.getName() + " bought " + offer.name() + (order.count() > 1 ? " x" + order.count() : "") + " from " + (phantom ? "" : "player ") + seller.getName() + " for " + price + (order.count() > 1 ? " each" : "") + "; " + buyer.getAdena() + " adena.");

		if (order.count() > 1)
		{
			PhantomScrollStock.remember(buyer, itemId, order, price);
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(buyer.getName());
		if ((need != null) && (need.scrollId() == itemId) && NEEDS.remove(buyer.getObjectId(), need) && (template != null))
		{
			final List<String> done = PhantomEnchant.chore(buyer, template, order.count() > 1 ? PhantomEnchant.Mode.FIRST : PhantomEnchant.Mode.OWNED, -1);
			LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + buyer.getName() + " at the store: " + (done.isEmpty() ? "did not enchant" : String.join(", ", done)) + ".");
		}
		return true;
	}

	/**
	 * Уходит из города ({@code PhantomHunterManager.backToHunt}): решение купить свиток в лавке осталось несбывшимся — заточка, как раньше, с выдачей.
	 * Шмот, банки и сосы к этому времени куплены: бюджет — не больше прежнего и не больше свободного ({@link PhantomEnchantMarketModel#fallbackBudget}).
	 * После похода по магазинам, при просрочке, смерти или выходе из мирной зоны выдачи нет.
	 * @param player охотник
	 */
	static void leftTown(Player player)
	{
		final Need need = NEEDS.remove(player.getObjectId());
		if (need == null)
		{
			return;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		if (need.walked() || (template == null) || (System.currentTimeMillis() > need.until()) || player.isDead() || !player.isInsideZone(ZoneId.PEACE))
		{
			LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + player.getName() + " left without the scroll from the stores; no enchanting this time.");
			return;
		}
		final long budget = PhantomEnchantMarketModel.fallbackBudget(need.budget(), PhantomHunterOutfit.spareAdena(player));
		final List<String> done = PhantomEnchant.chore(player, template, PhantomEnchant.Mode.NORMAL, budget);
		LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": " + player.getName() + " got no scroll from the stores, enchants as before (budget " + budget + "): " + (done.isEmpty() ? "nothing" : String.join(", ", done)) + ".");
	}

	private static TradeItem trade(TradeList list, int objectId)
	{
		for (TradeItem trade : list.getItems())
		{
			if (trade.getObjectId() == objectId)
			{
				return trade;
			}
		}
		return null;
	}

	private static long count(Player player, int itemId)
	{
		long total = 0;
		for (Item item : player.getInventory().getAllItemsByItemId(itemId))
		{
			total += item.getCount();
		}
		return total;
	}

	// ---------- Самопроверка ----------

	/**
	 * Самопроверка на копии базы (из {@code TownFakesStoreTest}, вслед за {@link PhantomEnchant#selfTest}): ждёт троих фантомов в мире без лавок и проверяет настоящую покупку.
	 * Итог — в лог строкой {@code PhantomEnchantMarket: self-test …}. Двигает персонажей и меняет их вещи и адену, после — возвращает.
	 */
	static void selfTestLater()
	{
		ThreadPool.schedule(() -> selfTestTry(1), TEST_RETRY);
	}

	private static void selfTestTry(int attempt)
	{
		final List<Player> free = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if (PhantomManager.getInstance().isPhantom(player) && player.isOnline() && !player.isDead() && (player.getPrivateStoreType() == PrivateStoreType.NONE) && !player.isInOlympiadMode() && !player.isTeleporting())
			{
				free.add(player);
			}
		}
		if (free.size() < 3)
		{
			if (attempt < TEST_TRIES)
			{
				ThreadPool.schedule(() -> selfTestTry(attempt + 1), TEST_RETRY);
			}
			else
			{
				LOGGER.warning(PhantomEnchantMarket.class.getSimpleName() + ": self-test skipped: needs three phantoms without stores in the world, has " + free.size() + ".");
			}
			return;
		}
		try
		{
			final List<String> failed = selfTest(free.get(0), free.get(1), free.get(2));
			LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": self-test " + (failed.isEmpty() ? "passed." : "FAILED: " + String.join("; ", failed)));
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomEnchantMarket.class.getSimpleName() + ": self-test failed.", e);
		}
	}

	/**
	 * Продавец с лавкой продажи на площади Гирана: один свиток оружия D и свиток доспеха (чтобы лавка не закрылась). Покупатель с аденой: находит свиток, не находит
	 * его ниже цены лавки, покупает — одна штука ушла, одна плата, одно списание, одна запись в памяти рынка. Второй покупатель на тот же последний свиток — ничего
	 * не сдвинулось. Цену подняли — ничего. Денег не хватает — ничего. Плюс модель без сервера ({@link PhantomEnchantMarketModelTest}).
	 */
	static List<String> selfTest(Player seller, Player buyer, Player second)
	{
		final List<String> failed = new ArrayList<>(PhantomEnchantMarketModelTest.check());
		final boolean key = PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES;
		PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES = true;
		final int x = seller.getX();
		final int y = seller.getY();
		final int z = seller.getZ();
		final long sellerAdena = seller.getAdena();
		final long buyerAdena = buyer.getAdena();
		final long secondAdena = second.getAdena();
		final long buyerScrolls = count(buyer, TEST_SCROLL);
		final long secondScrolls = count(second, TEST_SCROLL);
		final long sellerScrolls = count(seller, TEST_SCROLL);
		final long sellerFillers = count(seller, TEST_FILLER);
		final TradeList list = seller.getSellList();
		try
		{
			final ItemTemplate template = ItemData.getInstance().getTemplate(TEST_SCROLL);
			final long market = PhantomEnchant.marketPrice(TEST_SCROLL);
			final long base = Math.min(market > 0 ? market : template.getReferencePrice(), template.getReferencePrice());
			final long price = Math.max(2, base / 2);
			final long top = Math.max(price, market > 0 ? market : template.getReferencePrice());

			// Лавка продавца на площади Гирана.
			seller.setXYZ(PhantomMarket.GIRAN_SQUARE.getX() + 60, PhantomMarket.GIRAN_SQUARE.getY() + 60, PhantomMarket.GIRAN_SQUARE.getZ());
			final Item scroll = PhantomCompat.addItem(seller, ItemProcessType.REWARD, TEST_SCROLL, 1, seller);
			final Item filler = PhantomCompat.addItem(seller, ItemProcessType.REWARD, TEST_FILLER, 1, seller);
			list.clear();
			list.setPackaged(false);
			PhantomCompat.addTradeItem(list, scroll.getObjectId(), 1, price);
			PhantomCompat.addTradeItem(list, filler.getObjectId(), 1, Math.max(1, ItemData.getInstance().getTemplate(TEST_FILLER).getReferencePrice() * 10));
			seller.setPrivateStoreType(PrivateStoreType.SELL);
			// Покупатель может быть далеко от Гирана и платить за телепорт: сегодняшняя цена в поиске — с запасом на дорогу.
			final long fee = Math.max(Math.max(0, PhantomHuntersConfig.HUNTER_TELEPORT_FEE), PhantomMarketTowns.ticket(buyer, seller));
			final long kept = PhantomFares.enabled() ? Math.max(0, -PhantomHunterOutfit.spareAdena(buyer)) + Math.max(0, PhantomMarketTowns.grows(buyer, PhantomMarketTowns.name(seller), PhantomMarketTowns.ticket(buyer, seller))) : 0;
			PhantomCompat.addAdena(buyer, ItemProcessType.REWARD, (price * 3) + fee + kept, buyer, false);
			PhantomCompat.addAdena(second, ItemProcessType.REWARD, price * 3, second, false);

			// Поиск: свиток в лавке находится; с потолком ниже её цены — нет.
			final PhantomMarket.Offer found = find(buyer, TEST_SCROLL, top, top + fee);
			if ((found == null) || (found.price() > price) || !found.enchant())
			{
				failed.add("поиск: " + found + ", ждали цену не выше " + price);
			}
			final PhantomMarket.Offer pricey = find(buyer, TEST_SCROLL, price - 1, top + fee);
			if ((pricey != null) && (pricey.storeId() == seller.getObjectId()))
			{
				failed.add("нашёл лавку дороже потолка: " + pricey);
			}

			// Покупка: штука ушла, одна плата, одно списание, одна запись в памяти.
			final PhantomMarket.Offer offer = new PhantomMarket.Offer(seller.getObjectId(), scroll.getObjectId(), TEST_SCROLL, 1, price, scroll.getName(), false, true);
			final long memory = PhantomMarketMemory.deals(TEST_SCROLL, PhantomMarketMemory.Origin.PHANTOM);
			final long buyerBefore = buyer.getAdena();
			final long sellerBefore = seller.getAdena();
			final boolean bought = PhantomMarket.buy(buyer, offer);
			if (!bought || (count(buyer, TEST_SCROLL) != (buyerScrolls + 1)) || (buyer.getAdena() != (buyerBefore - price)) || (seller.getAdena() != (sellerBefore + price)) || (count(seller, TEST_SCROLL) != sellerScrolls) || (trade(list, scroll.getObjectId()) != null))
			{
				failed.add("покупка: купил " + bought + ", свитков у покупателя " + buyerScrolls + " -> " + count(buyer, TEST_SCROLL) + ", его адена " + buyerBefore + " -> " + buyer.getAdena() + ", адена продавца " + sellerBefore + " -> " + seller.getAdena() + ", свиток в лавке " + (trade(list, scroll.getObjectId()) != null));
			}
			if (PhantomMarketMemory.isOn() && (PhantomMarketMemory.deals(TEST_SCROLL, PhantomMarketMemory.Origin.PHANTOM) != (memory + 1)))
			{
				failed.add("память рынка: сделок продавца-фантома " + memory + " -> " + PhantomMarketMemory.deals(TEST_SCROLL, PhantomMarketMemory.Origin.PHANTOM));
			}
			if (seller.getPrivateStoreType() != PrivateStoreType.SELL)
			{
				failed.add("лавка с другим товаром закрылась");
			}

			// Последний свиток, второй покупатель: ничего не сдвинулось.
			final long secondBefore = second.getAdena();
			final long sellerAfter = seller.getAdena();
			if (PhantomMarket.buy(second, offer) || (second.getAdena() != secondBefore) || (count(second, TEST_SCROLL) != secondScrolls) || (seller.getAdena() != sellerAfter) || (count(buyer, TEST_SCROLL) != (buyerScrolls + 1)))
			{
				failed.add("второй на последний свиток: адена " + secondBefore + " -> " + second.getAdena() + ", свитков " + secondScrolls + " -> " + count(second, TEST_SCROLL) + ", адена продавца " + sellerAfter + " -> " + seller.getAdena());
			}

			// Цену подняли: покупка по старой цене не проходит.
			final Item again = PhantomCompat.addItem(seller, ItemProcessType.REWARD, TEST_SCROLL, 1, seller);
			PhantomCompat.addTradeItem(list, again.getObjectId(), 1, price + 1);
			final PhantomMarket.Offer stale = new PhantomMarket.Offer(seller.getObjectId(), again.getObjectId(), TEST_SCROLL, 1, price, again.getName(), false, true);
			if (PhantomMarket.buy(second, stale) || (second.getAdena() != secondBefore) || (count(second, TEST_SCROLL) != secondScrolls) || (seller.getAdena() != sellerAfter) || (count(seller, TEST_SCROLL) != (sellerScrolls + 1)))
			{
				failed.add("цену подняли: адена " + secondBefore + " -> " + second.getAdena() + ", свитков " + secondScrolls + " -> " + count(second, TEST_SCROLL));
			}

			// Денег не хватает: ничего.
			final long excess = second.getAdena() - price;
			if (excess > 0)
			{
				PhantomCompat.reduceAdena(second, ItemProcessType.NONE, excess, second, false);
			}
			final long poor = second.getAdena();
			final PhantomMarket.Offer fresh = new PhantomMarket.Offer(seller.getObjectId(), again.getObjectId(), TEST_SCROLL, 1, price + 1, again.getName(), false, true);
			if (PhantomMarket.buy(second, fresh) || (second.getAdena() != poor) || (count(second, TEST_SCROLL) != secondScrolls) || (seller.getAdena() != sellerAfter))
			{
				failed.add("без денег: адена " + poor + " -> " + second.getAdena() + ", свитков " + secondScrolls + " -> " + count(second, TEST_SCROLL));
			}
			if (excess > 0)
			{
				PhantomCompat.addAdena(second, ItemProcessType.NONE, excess, second, false);
			}

			// Ключ выключен: свиток для заточки не ищется.
			PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES = false;
			NEEDS.put(buyer.getObjectId(), new Need(TEST_SCROLL, top, top, top, top, System.currentTimeMillis() + NEED_TTL, false));
			if (offer(buyer) != null)
			{
				failed.add("ключ выключен, а свиток ищется");
			}
			NEEDS.remove(buyer.getObjectId());
			LOGGER.info(PhantomEnchantMarket.class.getSimpleName() + ": self-test " + seller.getName() + " sells " + template.getName() + " for " + price + " (market " + market + "), " + buyer.getName() + " bought it, " + second.getName() + " did not.");
		}
		finally
		{
			PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES = key;
			NEEDS.remove(buyer.getObjectId());
			list.clear();
			if (seller.getPrivateStoreType() != PrivateStoreType.NONE)
			{
				seller.setPrivateStoreType(PrivateStoreType.NONE);
				seller.broadcastUserInfo();
			}
			seller.setXYZ(x, y, z);
			takeBack(seller, TEST_SCROLL, count(seller, TEST_SCROLL) - sellerScrolls);
			takeBack(seller, TEST_FILLER, count(seller, TEST_FILLER) - sellerFillers);
			takeBack(buyer, TEST_SCROLL, count(buyer, TEST_SCROLL) - buyerScrolls);
			takeBack(second, TEST_SCROLL, count(second, TEST_SCROLL) - secondScrolls);
			setAdena(seller, sellerAdena);
			setAdena(buyer, buyerAdena);
			setAdena(second, secondAdena);
		}
		return failed;
	}

	private static void takeBack(Player player, int itemId, long count)
	{
		if (count > 0)
		{
			player.getInventory().destroyItemByItemId(ItemProcessType.NONE, itemId, (int) count, player, null);
		}
	}

	private static void setAdena(Player player, long adena)
	{
		final long delta = player.getAdena() - adena;
		if (delta > 0)
		{
			PhantomCompat.reduceAdena(player, ItemProcessType.NONE, delta, player, false);
		}
		else if (delta < 0)
		{
			PhantomCompat.addAdena(player, ItemProcessType.NONE, -delta, player, false);
		}
	}
}
