// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;

/**
 * Заказ кожи (HunterCraftOrders, раздел 4.162). Один резерв на заказчика. На тике охотника
 * исполняем только HELD. Если запись прервана, первый тик освобождает заказчика.
 * Повторять списание или выдачу по одному остатку в сумке нельзя.
 */
final class PhantomCraftOrders
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCraftOrders.class.getName());
	static final int SKIN = 1867;
	static final int SKINS = 6;
	static final int LEATHER = 1882;
	static final long FEE = 100;
	private static final int RANGE = 150;
	private static final long TERM = 3600000;

	enum Stage
	{
		DEBIT, HELD, CRAFT, DELIVERY, PAYMENT, REFUND, DONE, CANCELLED, EXPIRED, UNRESOLVED;

		boolean closed()
		{
			return (this == DONE) || (this == CANCELLED) || (this == EXPIRED) || (this == UNRESOLVED);
		}
	}

	/**
	 * Бронь сумок на время расчёта ({@link PhantomCompat#dealTicket}). Сумку игрока меняют и сетевые потоки, а с охотником живой игрок
	 * может в это же время торговать. Бронь берётся без ожидания: сервер не встаёт, занятый заказ ждёт следующего прохода.
	 */
	interface DealTicket extends AutoCloseable
	{
		@Override
		void close();
	}

	/** Снимок идентификаторов при смене стадии. Ноль означает, что стопки ещё не было. */
	private record Stacks(int wallet, int skins, int leather, int payment)
	{
		private static int id(Player player, int itemId)
		{
			final var item = player.getInventory().getItemByItemId(itemId);
			return item == null ? 0 : item.getObjectId();
		}

		/** Если списали последнюю единицу, для сверки нужен прежний object_id. */
		Stacks withPrevious(Stacks before)
		{
			return before == null ? this : new Stacks(wallet == 0 ? before.wallet : wallet, skins == 0 ? before.skins : skins,
				leather == 0 ? before.leather : leather, payment == 0 ? before.payment : payment);
		}

		static Stacks capture(Player customer, Player maker)
		{
			return new Stacks(id(customer, 57), id(customer, SKIN), id(customer, LEATHER), maker == null ? 0 : id(maker, 57));
		}
	}

	private record Order(Stage stage, int owner, int maker, long until, boolean workshop, UUID token, Stacks stacks)
	{
		String encode()
		{
			final String prefix = stage + ":" + owner + ":" + maker + ":" + until + ":" + (workshop ? 1 : 0) + ":" + token;
			return stacks == null ? prefix : prefix + ":2:" + FEE + ":" + SKINS + ":1:" + stacks.wallet + ":" + stacks.skins + ":" + stacks.leather + ":" + stacks.payment;
		}

		boolean closed()
		{
			return stage.closed();
		}

		Order move(Player customer, Stage next) throws SQLException
		{
			// При разборе обрыва сохраняем исторические номера, не подменяем их нынешними.
			final Stacks snapshot = ((next == Stage.UNRESOLVED) && (stacks != null)) ? stacks
				: Stacks.capture(customer, World.getPlayer(maker)).withPrevious(stacks);
			final Order changed = new Order(next, owner, maker, until, workshop, token, snapshot);
			PhantomCraftLedger.save(customer, encode(), changed.encode());
			LOGGER.info("PhantomCraftOrders: " + next + " " + token);
			return changed;
		}
	}

	private PhantomCraftOrders()
	{
	}

	/** Заказы игроков (.leather) включаются отдельным ключом поверх заказов охотников. */
	static boolean enabled(boolean workshop)
	{
		return PhantomHuntersConfig.HUNTER_CRAFT_ORDERS && (!workshop || PhantomHuntersConfig.HUNTER_LEATHER_COMMAND);
	}

	/** Повреждённая запись не даёт ни создать новый заказ, ни получить возврат. */
	private static Order read(Player customer, String value)
	{
		final String[] parts = value.split(":");
		if ((parts.length == 6) || (parts.length == 14))
		{
			try
			{
				final Stacks stacks = parts.length == 6 ? null : new Stacks(Integer.parseInt(parts[10]), Integer.parseInt(parts[11]), Integer.parseInt(parts[12]), Integer.parseInt(parts[13]));
				if ((stacks != null) && ((stacks.wallet < 0) || (stacks.skins < 0) || (stacks.leather < 0) || (stacks.payment < 0)))
				{
					return null;
				}
				final Order order = new Order(Stage.valueOf(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]),
					Long.parseLong(parts[3]), "1".equals(parts[4]), UUID.fromString(parts[5]), stacks);
				if ((order.owner == customer.getObjectId()) && (order.maker > 0) && (order.owner != order.maker) && (order.until > 0) && value.equals(order.encode()))
				{
					return order;
				}
			}
			catch (IllegalArgumentException ignored)
			{
				// Не угадывать поля заказа.
			}
		}
		return null;
	}

	private static Order held(Player customer)
	{
		final String value = PhantomCraftLedger.read(customer);
		return value.startsWith("HELD:") ? read(customer, value) : null;
	}

	private static long count(Player customer, int itemId)
	{
		return customer.getInventory().getInventoryItemCount(itemId, -1);
	}

	static boolean keepsSkins(Player customer)
	{
		return PhantomHuntersConfig.HUNTER_CRAFT_ORDERS && (held(customer) != null);
	}

	/** Только чтение: спрашивают также чат, поручения и предварительный выбор лавки. Лавка скупает одну штуку. */
	static PhantomMarket.Order buyOrder(Player customer, long spent)
	{
		if (!PhantomHuntersConfig.HUNTER_CRAFT_ORDERS)
		{
			return null;
		}
		final Order order = held(customer);
		if ((order == null) || order.workshop || (System.currentTimeMillis() >= order.until) || (count(customer, SKIN) != (SKINS - 1)))
		{
			return null;
		}
		final ItemTemplate skin = ItemData.getInstance().getTemplate(SKIN);
		if ((skin == null) || !skin.isTradeable() || (skin.getReferencePrice() <= 0))
		{
			return null;
		}
		final long price = (skin.getReferencePrice() / 2) + 1;
		return (PhantomHunterOutfit.spareAdena(customer) - spent) >= price ? new PhantomMarket.Order(SKIN, price, skin.getReferencePrice(), skin.getName()) : null;
	}

	private static boolean present(Player player)
	{
		return (player != null) && (World.getPlayer(player.getObjectId()) == player) && player.isOnline() && !PhantomTownStop.needsReload(player)
			&& (PhantomManager.getInstance().isPhantom(player) || !player.isInOfflineMode());
	}

	private static boolean ready(Player player)
	{
		return present(player) && !player.isDead() && !player.isInCombat() && !player.isCastingNow() && !player.isTeleporting()
			&& !player.isInOlympiadMode() && (player.getActiveTradeList() == null) && player.isInsideZone(ZoneId.PEACE);
	}

	private static RecipeList recipe(Player customer, Player maker, boolean workshop)
	{
		if ((maker == customer) || !ready(customer) || !ready(maker) || (customer.getPrivateStoreType() != PrivateStoreType.NONE)
			|| !PhantomHunterManager.getInstance().isHunter(maker) || (maker.getInstanceId() != customer.getInstanceId())
			|| (maker.calculateDistance3D(customer) > RANGE) || !World.getVisibleObjectsInRange(customer, Player.class, RANGE).contains(maker))
		{
			return null;
		}
		final PrivateStoreType type = maker.getPrivateStoreType();
		if ((type != PrivateStoreType.MANUFACTURE) && (workshop || (type != PrivateStoreType.NONE)))
		{
			return null;
		}
		return PhantomCraft.leatherRecipe(maker);
	}

	/** Перед сдачей хлама и передачей твинку. Чаще раза в час автоматически не заказываем. */
	static void visit(Player customer, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_CRAFT_ORDERS || !PhantomHunterManager.getInstance().isHunter(customer)
			|| (count(customer, SKIN) < (SKINS - 1)) || (count(customer, LEATHER) > 0) || !ready(customer))
		{
			return;
		}
		final List<Player> makers = new ArrayList<>();
		for (Player maker : World.getVisibleObjectsInRange(customer, Player.class, RANGE))
		{
			if ((maker != customer) && PhantomHunterManager.getInstance().isHunter(maker) && (PhantomCraft.leatherRecipe(maker) != null))
			{
				makers.add(maker);
			}
		}
		for (Player maker : PhantomRepute.choose(customer, makers, PhantomReputeModel.Kind.CRAFT))
		{
			try (DealTicket ticket = PhantomCompat.dealTicket(customer, maker))
			{
				if ((ticket != null) && !reserve(customer, maker, now, false).isEmpty())
				{
					return;
				}
			}
		}
	}

	/** Для явного заказа из окна: заказчик только из сессии, мастер проверяется в мире. Самостоятельно с игрока денег не берём. */
	static String requestWorkshop(Player customer, int makerId)
	{
		if (!enabled(true) || PhantomManager.getInstance().isPhantom(customer))
		{
			return "";
		}
		final Player maker = World.getPlayer(makerId);
		try (DealTicket ticket = PhantomCompat.dealTicket(customer, maker))
		{
			return ticket == null ? "" : reserve(customer, maker, System.currentTimeMillis(), true);
		}
	}

	private static synchronized String reserve(Player customer, Player maker, long now, boolean workshop)
	{
		if (!enabled(workshop) || (recipe(customer, maker, workshop) == null)
			|| (count(customer, SKIN) < (SKINS - 1)) || (customer.getAdena() < FEE) || (!workshop && (PhantomHunterOutfit.spareAdena(customer) < FEE)))
		{
			return "";
		}
		final String previous = PhantomCraftLedger.read(customer);
		if (!previous.isEmpty())
		{
			final Order old = read(customer, previous);
			if ((old == null) || !old.closed() || (now < old.until))
			{
				return "";
			}
		}
		final Order order = new Order(Stage.DEBIT, customer.getObjectId(), maker.getObjectId(), now + TERM, workshop, UUID.randomUUID(), Stacks.capture(customer, maker));
		try
		{
			PhantomCraftLedger.save(customer, previous, order.encode());
			final long before = customer.getAdena();
			if ((before < FEE) || !PhantomCompat.reduceAdena(customer, ItemProcessType.TRANSFER, FEE, maker, false))
			{
				PhantomCraftLedger.verify(customer, 57, before);
				order.move(customer, Stage.CANCELLED);
				return "";
			}
			PhantomCraftLedger.verify(customer, 57, before - FEE);
			order.move(customer, Stage.HELD);
			return order.token.toString();
		}
		catch (SQLException | RuntimeException e)
		{
			failed(order, e);
			return "";
		}
	}

	static String orderToken(Player customer)
	{
		final Order order = held(customer);
		return order == null ? "" : order.token.toString();
	}

	/** Для окна видна только стадия собственного заказа. Повреждённая запись тоже требует сверки. */
	static Stage status(Player customer)
	{
		final String value = PhantomCraftLedger.read(customer);
		if (value.isEmpty())
		{
			return null;
		}
		final Order order = read(customer, value);
		return order == null ? Stage.DEBIT : order.stage;
	}

	/** Есть незакрытый заказ игрока, в том числе оборванный посреди расчёта. Чтение из памяти, без базы. */
	static boolean pending(Player customer)
	{
		final String value = PhantomCraftLedger.read(customer);
		final Order order = value.isEmpty() ? null : read(customer, value);
		return (order != null) && order.workshop && !order.closed();
	}

	static boolean coolingDown(Player customer, long now)
	{
		final Order order = read(customer, PhantomCraftLedger.read(customer));
		return (order != null) && order.closed() && (now < order.until);
	}

	static int makerId(Player customer)
	{
		final Order order = held(customer);
		return order == null ? 0 : order.maker;
	}

	static boolean offers(Player customer, Player maker)
	{
		return enabled(true) && (recipe(customer, maker, true) != null);
	}

	/** Старая кнопка отмены не может вернуть деньги за следующий заказ. */
	static boolean cancel(Player customer, String token)
	{
		try (DealTicket ticket = PhantomCompat.dealTicket(customer, null))
		{
			return (ticket != null) && cancelHeld(customer, token);
		}
	}

	private static synchronized boolean cancelHeld(Player customer, String token)
	{
		final Order order = held(customer);
		return (order != null) && order.token.toString().equals(token) && refund(customer, order, Stage.CANCELLED);
	}

	private static boolean refund(Player customer, Order order, Stage reason)
	{
		if (!present(customer) || (customer.getAdena() > (Inventory.MAX_ADENA - FEE)))
		{
			return false;
		}
		try
		{
			final Order returning = order.move(customer, Stage.REFUND);
			pay(customer);
			returning.move(customer, reason);
			return true;
		}
		catch (SQLException | RuntimeException e)
		{
			failed(order, e);
			return false;
		}
	}

	private static void pay(Player player) throws SQLException
	{
		if (PhantomTownStop.needsReload(player))
		{
			throw new SQLException("PhantomCraftOrders: inventory needs reload");
		}
		final long before = player.getAdena();
		PhantomCompat.addAdena(player, ItemProcessType.TRANSFER, FEE, player, false);
		PhantomCraftLedger.verify(player, 57, before + FEE);
	}

	/** Тик охотника, для игрока — раз в проход control. При выключении после оформления возвращаем старый резерв, новых не принимаем. */
	static void tick(Player customer, long now)
	{
		final String value = PhantomCraftLedger.read(customer);
		if (value.startsWith("HELD:") || value.startsWith("DEBIT:") || value.startsWith("CRAFT:") || value.startsWith("REFUND:")
			|| value.startsWith("DELIVERY:") || value.startsWith("PAYMENT:"))
		{
			advance(customer, now);
		}
	}

	private static synchronized void advance(Player customer, long now)
	{
		final Order order = read(customer, PhantomCraftLedger.read(customer));
		if ((order == null) || order.closed() || !present(customer) || (order.workshop == PhantomManager.getInstance().isPhantom(customer)))
		{
			return;
		}
		try (DealTicket ticket = PhantomCompat.dealTicket(customer, World.getPlayer(order.maker)))
		{
			// Кто-то из двоих занят другой сделкой: охотник вернётся к заказу на следующем тике, игрок — через 10 секунд.
			if (ticket != null)
			{
				settle(customer, order, now);
			}
		}
	}

	private static void settle(Player customer, Order order, long now)
	{
		if (order.stage != Stage.HELD)
		{
			// Метка сохранена перед действием. После аварии результат неоднозначен даже при совпадении остатков.
			LOGGER.warning("PhantomCraftOrders: unresolved " + order.token + " stage=" + order.stage + " owner=" + order.owner
				+ " maker=" + order.maker + " adena=" + FEE + " skins=" + SKINS + " leather=1 stacks=" + order.stacks);
			try
			{
				order.move(customer, Stage.UNRESOLVED);
			}
			catch (SQLException | RuntimeException e)
			{
				failed(order, e);
			}
			return;
		}
		if ((now >= order.until) || !enabled(order.workshop))
		{
			if (refund(customer, order, now >= order.until ? Stage.EXPIRED : Stage.CANCELLED) && (now >= order.until))
			{
				PhantomRepute.expired(order.token, order.maker, customer);
			}
			return;
		}
		final Player smith = World.getPlayer(order.maker);
		PhantomRepute.watch(order.token, (count(customer, SKIN) >= SKINS) && customer.isInsideZone(ZoneId.PEACE), (smith != null) && smith.isInsideZone(ZoneId.PEACE));
		if ((count(customer, SKIN) < SKINS) || !customer.isInsideZone(ZoneId.PEACE))
		{
			return;
		}
		final Player maker = World.getPlayer(order.maker);
		final RecipeList recipe = recipe(customer, maker, order.workshop);
		if ((recipe == null) || (maker.getCurrentMp() < recipe.getStatUse()[0].getValue()) || (maker.getAdena() > (Inventory.MAX_ADENA - FEE))
			|| !customer.getInventory().validateCapacityByItemId(LEATHER, 1) || !customer.getInventory().validateWeightByItemId(LEATHER, 1))
		{
			return;
		}
		try
		{
			final Order crafting = order.move(customer, Stage.CRAFT);
			final int amount = recipe.getRecipes()[0].getQuantity();
			final long skins = count(customer, SKIN);
			// Сумка сама клиенту о списании не сообщает: у игрока шкуры остались бы на экране.
			if ((skins < amount) || !(order.workshop ? customer.destroyItemByItemId(ItemProcessType.CRAFT, SKIN, amount, maker, false)
				: (customer.getInventory().destroyItemByItemId(ItemProcessType.CRAFT, SKIN, amount, customer, maker) != null)))
			{
				throw new SQLException("materials changed");
			}
			PhantomCraftLedger.verify(customer, SKIN, skins - amount);
			maker.reduceCurrentMp(recipe.getStatUse()[0].getValue());
			final Order delivery = crafting.move(customer, Stage.DELIVERY);
			final long leather = count(customer, LEATHER);
			if (PhantomCompat.addItem(customer, ItemProcessType.CRAFT, recipe.getItemId(), recipe.getCount(), maker) == null)
			{
				throw new SQLException("product not added");
			}
			PhantomCraftLedger.verify(customer, LEATHER, leather + 1);
			final Order payment = delivery.move(customer, Stage.PAYMENT);
			pay(maker);
			payment.move(customer, Stage.DONE);
			PhantomRepute.crafted(order.token, maker, customer, FEE, FEE);
		}
		catch (SQLException | RuntimeException e)
		{
			failed(order, e);
		}
	}

	private static void failed(Order order, Exception e)
	{
		LOGGER.warning("PhantomCraftOrders: check order " + order.token + " before retry: " + e.getClass().getSimpleName());
	}
}
