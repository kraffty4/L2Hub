// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomTownLedger.check;
import static org.l2jmobius.gameserver.managers.phantom.PhantomTownLedger.require;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.itemcontainer.PlayerInventory;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/** Частная продажа и скупка. Под монитором TradeList фиксируем всю корзину до штатной передачи Mobius. */
public final class PhantomPrivateStore
{
	private static final ThreadLocal<PhantomPrivateStore> CURRENT = new ThreadLocal<>();
	private final Player buyer;
	private final Player seller;
	private final List<Part> parts = new ArrayList<>();
	private final Map<Integer, Item> created = new HashMap<>();
	private long price;
	private SystemMessageId refusal;

	private record Part(Item source, long stock, long count, Item stack, long held)
	{
	}

	private PhantomPrivateStore(Player buyer, Player seller)
	{
		this.buyer = buyer;
		this.seller = seller;
	}

	public static boolean active(Player owner, Player visitor)
	{
		final var manager = PhantomManager.getInstance();
		return PhantomStoreSafety.frozen(owner) || PhantomStoreSafety.frozen(visitor)
			|| (PhantomTownSchema.enabled() && (manager.isPhantom(owner) || manager.isPhantom(visitor)));
	}

	/** При разделении стопки и первой выплате адены Mobius должен взять уже записанный объект. */
	public static Item claim(PlayerInventory bag, ItemProcessType process, int id, long count)
	{
		if (process != (id == 57 ? ItemProcessType.SELL : ItemProcessType.TRANSFER))
		{
			return null;
		}
		final PhantomPrivateStore deal = CURRENT.get();
		if ((deal == null) || (bag != (id == 57 ? deal.seller : deal.buyer).getInventory()))
		{
			return null;
		}
		final Item item = deal.created.remove(id);
		if (item == null)
		{
			require(bag.getItemByItemId(id) != null);
			return null;
		}
		require((item.getCount() == count) && (bag.getItemByItemId(id) == null));
		World.addObject(item);
		return item;
	}

	public static boolean settle(TradeList list, Player visitor, Collection<RequestTrade> requests, boolean order, long payment, BooleanSupplier transfer)
	{
		final Player owner = list.getOwner();
		if ((owner.getObjectId() == visitor.getObjectId()) || !Thread.holdsLock(list) || (CURRENT.get() != null))
		{
			return false;
		}
		try (var ticket = PhantomStoreSafety.reserve(owner, visitor))
		{
			final var deal = order ? new PhantomPrivateStore(owner, visitor) : new PhantomPrivateStore(visitor, owner);
			if ((ticket != null) && deal.trade(list, requests, order, payment, transfer))
			{
				return true;
			}
			if (!PhantomManager.getInstance().isPhantom(visitor) && !PhantomStoreSafety.frozen(visitor))
			{
				if ((visitor == deal.buyer) && (deal.refusal != null))
				{
					visitor.sendPacket(deal.refusal);
					return false;
				}
				if (visitor == deal.seller)
				{
					// Скупка: адена, вес и место проверяются у владельца лавки, а не у продающего игрока.
					visitor.sendMessage(deal.refusal != null
						? (PhantomSpeech.en() ? "Trade cancelled: the buyer cannot pay for these items or has no room for them." : "Сделка отменена: скупщику не хватает адены или места для этих вещей.")
						: (PhantomSpeech.en() ? "Trade cancelled. Reopen the store and check the price and quantity." : "Сделка отменена. Откройте лавку заново и проверьте цену и количество."));
					return false;
				}
				visitor.sendMessage(PhantomSpeech.en() ? "Trade cancelled. Reopen the store and check the price, quantity and inventory space." : "Сделка отменена. Откройте лавку заново и проверьте цену, количество и место в инвентаре.");
			}
			return false;
		}
	}

	// Заточка может держать монитор вещи и обращаться к игроку и сумке. Сначала
	// берём мониторы предметов корзины, затем игроков, затем Guard.tryLock в журнале.
	private boolean trade(TradeList list, Collection<RequestTrade> requests, boolean order, long payment, BooleanSupplier transfer)
	{
		if (enchanting())
		{
			return false;
		}
		final Map<Integer, Item> items = new TreeMap<>();
		include(items, buyer.getInventory().getAdenaInstance());
		include(items, seller.getInventory().getAdenaInstance());
		for (RequestTrade request : requests)
		{
			final Item item = seller.getInventory().getItemByObjectId(request.getObjectId());
			if (item == null)
			{
				return false;
			}
			include(items, item);
			if (item.isStackable())
			{
				include(items, buyer.getInventory().getItemByItemId(item.getId()));
			}
		}
		// Глубину ограничиваем даже при завышенном лимите пакета в конфиге сервера.
		return (items.size() <= 256) && withItems(new ArrayList<>(items.values()), 0, () ->
		{
			final boolean first = buyer.getObjectId() < seller.getObjectId();
			synchronized (first ? buyer : seller)
			{
				synchronized (first ? seller : buyer)
				{
					return !enchanting() && prepare(list, requests, order, payment) && commit(transfer);
				}
			}
		});
	}

	private boolean enchanting()
	{
		return (buyer.getActiveEnchantItemId() != Player.ID_NONE) || (seller.getActiveEnchantItemId() != Player.ID_NONE);
	}

	private static void include(Map<Integer, Item> items, Item item)
	{
		if (item != null)
		{
			items.put(item.getObjectId(), item);
		}
	}

	private static boolean withItems(List<Item> items, int index, BooleanSupplier action)
	{
		if (index == items.size())
		{
			return action.getAsBoolean();
		}
		synchronized (items.get(index))
		{
			return withItems(items, index + 1, action);
		}
	}

	private boolean prepare(TradeList list, Collection<RequestTrade> requests, boolean order, long payment)
	{
		if (list.isLocked() || !buyer.isOnline() || !seller.isOnline() || requests.isEmpty()
			|| (list.isPackaged() && (list.getItemCount() != requests.size())))
		{
			return false;
		}
		final Set<Integer> sources = new HashSet<>();
		final Set<Integer> stacks = new HashSet<>();
		final Map<TradeItem, Long> remaining = new HashMap<>();
		int slots = 0;
		long weight = 0;
		for (RequestTrade request : requests)
		{
			final long count = request.getCount();
			final long unit = request.getPrice();
			// Продажа: строку, которой уже нет в лавке по номеру и цене (выкупили или переоценили), штатный buyLocked
			// обнуляет, а finishPurchase пропускает. Пропускаем и мы, остальное продаём. Цену payment buyLocked считает
			// без таких строк. Скупку не трогаем: там Mobius урезает и пропускает строки уже внутри finishSale.
			if (!order && (count == 0))
			{
				continue;
			}
			if ((count <= 0) || (unit < 0) || (unit > ((Inventory.MAX_ADENA - price) / count)) || !sources.add(request.getObjectId()))
			{
				return false;
			}
			final Item item = seller.checkItemManipulation(request.getObjectId(), count, "sell");
			if ((item == null) || (item.getId() == 57) || item.isEquipped() || !item.isTradeable() || (count > item.getCount())
				|| (item.getTemplate().getTime() != -1) || (item.getTemplate().getDuration() != -1)
				|| (order && (item.getId() != request.getItemId())) || (!item.isStackable() && (count != 1)))
			{
				return false;
			}
			final TradeItem row = match(list, item, order);
			if ((row == null) || (row.getPrice() != unit) || (list.isPackaged() && (row.getCount() != count)))
			{
				return false;
			}
			final long available = remaining.getOrDefault(row, row.getCount());
			if (available < count)
			{
				return false;
			}
			remaining.put(row, available - count);
			final Item stack = item.isStackable() ? buyer.getInventory().getItemByItemId(item.getId()) : null;
			final long held = stack == null ? 0 : stack.getCount();
			final int mass = item.getTemplate().getWeight();
			if ((item.isStackable() && !stacks.add(item.getId())) || (held > Long.MAX_VALUE - count)
				|| (mass < 0) || (mass > (Integer.MAX_VALUE - weight) / count))
			{
				return false;
			}
			weight += mass * count;
			if (stack == null)
			{
				slots++;
			}
			parts.add(new Part(item, item.getCount(), count, stack, held));
			price += unit * count;
		}
		if ((price <= 0) || (!order && (price != payment)) || (seller.getAdena() > (Inventory.MAX_ADENA - price)))
		{
			return false;
		}
		if (buyer.getAdena() < price)
		{
			refusal = SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA;
		}
		else if (!buyer.getInventory().validateWeight((int) weight))
		{
			refusal = SystemMessageId.YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT;
		}
		else if (!buyer.getInventory().validateCapacity(slots))
		{
			refusal = SystemMessageId.YOUR_INVENTORY_IS_FULL;
		}
		return refusal == null;
	}

	private static TradeItem match(TradeList list, Item item, boolean order)
	{
		for (TradeItem row : list.getItems())
		{
			if (order ? row.getItem().getId() == item.getId() : row.getObjectId() == item.getObjectId())
			{
				return row;
			}
		}
		return null;
	}

	private boolean commit(BooleanSupplier transfer)
	{
		final Item cash = buyer.getInventory().getAdenaInstance();
		final Item income = seller.getInventory().getAdenaInstance();
		final long paid = buyer.getAdena();
		final long earned = seller.getAdena();
		if ((cash == null) || (cash.getCount() != paid) || (paid < price) || (earned > (Inventory.MAX_ADENA - price)))
		{
			return false;
		}
		// Не допускаем замены объекта во время ожидания мониторов.
		if (!Thread.holdsLock(cash) || ((income != null) && !Thread.holdsLock(income)))
		{
			return false;
		}
		for (Part part : parts)
		{
			if (!Thread.holdsLock(part.source()) || ((part.stack() != null) && !Thread.holdsLock(part.stack())))
			{
				return false;
			}
		}
		final var tx = new PhantomTownLedger(buyer, cash, price);
		return tx.settle(seller, con ->
		{
			check((buyer.getInventory().getAdenaInstance() == cash) && (seller.getInventory().getAdenaInstance() == income));
			if (income == null)
			{
				check(earned == 0);
				created.put(57, tx.insert(con, seller.getObjectId(), 57, price));
			}
			else
			{
				PhantomTownLedger.change(con, seller.getObjectId(), income, earned, earned + price);
			}
			for (Part part : parts)
			{
				move(con, tx, part);
			}
			check((buyer.getAdena() == paid) && (seller.getAdena() == earned));
		}, () ->
		{
			CURRENT.set(this);
			try
			{
				require(transfer.getAsBoolean() && created.isEmpty());
				// Остаток смотрим у самой стопки: потрачена целиком — кошелёк может показать вторую, если их две.
				require((cash.getCount() == paid - price) && (seller.getAdena() == earned + price));
				for (Part part : parts)
				{
					final Item original = part.source();
					if (original.isStackable())
					{
						final Item received = buyer.getInventory().getItemByItemId(original.getId());
						final Item rest = seller.getInventory().getItemByObjectId(original.getObjectId());
						require((received != null) && (received.getCount() == part.held() + part.count()));
						require((rest == null ? 0 : rest.getCount()) == part.stock() - part.count());
					}
					else
					{
						require(buyer.getInventory().getItemByObjectId(original.getObjectId()) == original);
					}
				}
			}
			finally
			{
				CURRENT.remove();
			}
		});
	}

	private void move(Connection con, PhantomTownLedger tx, Part part) throws SQLException
	{
		final Item item = part.source();
		check((seller.getInventory().getItemByObjectId(item.getObjectId()) == item) && (item.getCount() == part.stock()) && !item.isEquipped());
		if (!item.isStackable())
		{
			// Целая вещь меняет только владельца. Заточка, свойства и переменные привязаны к object_id.
			try (var ps = con.prepareStatement("UPDATE items SET owner_id=? WHERE owner_id=? AND object_id=? AND item_id=? AND count=1 AND loc='INVENTORY'"))
			{
				ps.setInt(1, buyer.getObjectId());
				ps.setInt(2, seller.getObjectId());
				ps.setInt(3, item.getObjectId());
				ps.setInt(4, item.getId());
				ps.setQueryTimeout(2);
				check(ps.executeUpdate() == 1);
			}
			return;
		}
		PhantomTownLedger.change(con, seller.getObjectId(), item, part.stock(), part.stock() - part.count());
		check(buyer.getInventory().getItemByItemId(item.getId()) == part.stack());
		if (part.stack() == null)
		{
			created.put(item.getId(), tx.insert(con, buyer.getObjectId(), item.getId(), part.count()));
		}
		else
		{
			PhantomTownLedger.change(con, buyer.getObjectId(), part.stack(), part.held(), part.held() + part.count());
		}
	}
}
