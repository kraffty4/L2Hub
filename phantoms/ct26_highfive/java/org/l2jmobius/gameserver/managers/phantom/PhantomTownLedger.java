// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.IdManager;
import org.l2jmobius.gameserver.mechanics.options.Augmentation;
import org.l2jmobius.gameserver.network.serverpackets.InventoryUpdate;

/** Одна операция у NPC или в частной лавке. В памяти меняем сумку лишь после фиксации обеих сторон в InnoDB. */
final class PhantomTownLedger
{
	private static final Logger LOG = Logger.getLogger(PhantomTownLedger.class.getName());
	private final Player player;
	private final int owner;
	private final Item debit;
	private final long before;
	private final long left;
	private final List<Integer> inserted = new ArrayList<>();
	private Player partner;
	private Item created;
	private int _race;
	private int _lane;
	/** Остальные вещи той же продажи, целиком. Первая — {@link #debit}. */
	private List<Item> rest = List.of();
	private long[] counts = {};

	PhantomTownLedger(Player player, Item debit, long amount)
	{
		this(player, debit, debit.getCount(), amount);
	}

	/**
	 * @param before остаток, по которому проверена сделка. Второе чтение здесь увидело бы чужое пополнение: из базы ушло бы
	 *            проверенное количество, а из сумки — вся стопка. Изменился остаток — откажет сверка в {@link #change}.
	 */
	private PhantomTownLedger(Player player, Item debit, long before, long amount)
	{
		this.player = player;
		owner = player.getObjectId();
		this.debit = debit;
		this.before = before;
		left = before - amount;
	}

	@FunctionalInterface
	interface Credit
	{
		void write(Connection con) throws SQLException;
	}

	static Item buy(Player player, Npc npc, int id, long count, long cost)
	{
		return buy(player, npc, id, count, cost, 0, 0);
	}

	/** Номер забега и дорожка должны попасть в базу вместе со списанием адены. */
	static Item buy(Player player, Npc npc, int id, long count, long cost, int race, int lane)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return null;
			}
			synchronized (player)
			{
				final Item cash = player.getInventory().getItemByItemId(57);
				final long purse = cash == null ? 0 : cash.getCount();
				if ((cost <= 0) || (cost > purse) || (id == 57))
				{
					return null;
				}
				final PhantomTownLedger ledger = new PhantomTownLedger(player, cash, purse, cost);
				ledger._race = race;
				ledger._lane = lane;
				return ledger.exchange(id, count, npc, ItemProcessType.BUY);
			}
		}
	}

	static long sell(Player player, Item item, long price)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return 0;
			}
			synchronized (player)
			{
				final long count = item.getCount();
				if ((price <= 0) || (item.getId() == 57) || item.isEquipped() || (count <= 0))
				{
					return 0;
				}
				final var tx = new PhantomTownLedger(player, item, count, count);
				return tx.exchange(57, price, null, ItemProcessType.SELL) != null ? price : 0;
			}
		}
	}

	/**
	 * Несколько вещей одному NPC одной транзакцией: списание каждой строки со сверкой количества и общая выручка.
	 * @param counts сколько штук каждой вещи оценено; продаётся стопка целиком
	 * @return {@code true} — проданы все, {@code false} — не продана ни одна (или исход неизвестен, тогда пешка уже ждёт перезагрузки)
	 */
	static boolean sellAll(Player player, List<Item> items, long[] counts, long price)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return false;
			}
			synchronized (player)
			{
				if ((price <= 0) || items.isEmpty() || (items.size() != counts.length))
				{
					return false;
				}
				for (int i = 0; i < counts.length; i++)
				{
					final Item item = items.get(i);
					if ((item.getId() == 57) || item.isEquipped() || (counts[i] <= 0) || (item.getCount() != counts[i]))
					{
						return false;
					}
				}
				final var tx = new PhantomTownLedger(player, items.get(0), counts[0], counts[0]);
				tx.rest = List.copyOf(items.subList(1, items.size()));
				tx.counts = java.util.Arrays.copyOfRange(counts, 1, counts.length);
				return tx.exchange(57, price, null, ItemProcessType.SELL) != null;
			}
		}
	}

	/**
	 * Только адена, туда или обратно, вместе с чужой записью в базе ({@link PhantomPot}).
	 * @param delta сколько прибавить к кошельку; меньше нуля — взять
	 * @param credit запись, которая ложится той же транзакцией
	 */
	static boolean purse(Player player, long delta, Credit credit)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return false;
			}
			synchronized (player)
			{
				final var inv = player.getInventory();
				final Item cash = inv.getItemByItemId(57);
				final long purse = cash == null ? 0 : cash.getCount();
				// По строке адены сверяется исход, поэтому она должна пережить сделку: последнее не берём, пустому кошельку не платим.
				if ((delta == 0) || (purse <= 0) || ((purse + delta) <= 0) || (delta > (Inventory.MAX_ADENA - purse)))
				{
					return false;
				}
				return new PhantomTownLedger(player, cash, purse, -delta).execute(null, null, con ->
				{
					check(inv.getAdenaInstance() == cash);
					credit.write(con);
				}, () ->
				{
					if (delta < 0)
					{
						require(PhantomCompat.reduceAdena(player, ItemProcessType.FEE, -delta, player, false));
					}
					else
					{
						require(PhantomCompat.addItem(player, ItemProcessType.REWARD, 57, delta, player) == cash);
					}
				});
			}
		}
	}

	/**
	 * Уже оплаченная вещь из чужой записи ложится в сумку одной фиксацией с нею ({@code PhantomErrand}). Нестопочные — по одной.
	 * @param record снять вещь с той записи; его отказ отменяет и выдачу
	 * @return {@code true} — вещь в сумке и в базе; {@code false} — не изменилось ничего или исход неизвестен (тогда владелец ждёт перезагрузки сумки)
	 */
	static boolean goods(Player player, int id, long count, Credit record)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return false;
			}
			synchronized (player)
			{
				final var inv = player.getInventory();
				final var template = ItemData.getInstance().getTemplate(id);
				if ((template == null) || (id == 57) || (count <= 0) || (!template.isStackable() && (count != 1)))
				{
					return false;
				}
				final Item stack = template.isStackable() ? inv.getItemByItemId(id) : null;
				final long old = stack == null ? 0 : stack.getCount();
				if (count > (Long.MAX_VALUE - old))
				{
					return false;
				}
				final var tx = new PhantomTownLedger(player, stack, old, -count);
				return tx.execute(null, null, con ->
				{
					check(!template.isStackable() || (inv.getItemByItemId(id) == stack));
					if (stack == null)
					{
						tx.created = tx.insert(con, tx.owner, id, count);
					}
					record.write(con);
				}, () ->
				{
					if (stack == null)
					{
						World.addObject(tx.created);
						require(inv.addItem(ItemProcessType.REWARD, tx.created, player, player) == tx.created);
						final var update = new InventoryUpdate();
						update.addNewItem(tx.created);
						player.sendInventoryUpdate(update);
					}
					else
					{
						require(PhantomCompat.addItem(player, ItemProcessType.REWARD, id, count, player) == stack);
					}
				});
			}
		}
	}

	private Item exchange(int id, long count, Npc npc, ItemProcessType process)
	{
		final var inv = player.getInventory();
		final var template = ItemData.getInstance().getTemplate(id);
		if ((template == null) || (template.getTime() != -1) || (template.getDuration() != -1) || (count <= 0) || (!template.isStackable() && (count != 1)))
		{
			return null;
		}
		final Item stack = template.isStackable() ? inv.getItemByItemId(id) : null;
		final long old = stack == null ? 0 : stack.getCount();
		if (count > ((id == 57 ? Inventory.MAX_ADENA : Long.MAX_VALUE) - old))
		{
			return null;
		}
		final var ref = npc == null ? player : npc;
		final boolean ok = execute(stack, null, con ->
		{
			// Стопку искали до закрытия сумок. Появилась такая же — купленное влилось бы в неё, а его новая строка ушла бы из базы.
			check(!template.isStackable() || (inv.getItemByItemId(id) == stack));
			// Кошелёк должен смотреть на ту же стопку, что записана в базу: по нему reduceAdena решает, хватает ли адены.
			check((process != ItemProcessType.BUY) || (inv.getAdenaInstance() == debit));
			if (stack != null)
			{
				change(con, stack, old, old + count);
			}
			else
			{
				created = insert(con, owner, id, count);
			}
			for (int i = 0; i < counts.length; i++)
			{
				change(con, rest.get(i), counts[i], 0);
			}
		}, () ->
		{
			require(process == ItemProcessType.BUY
				? PhantomCompat.reduceAdena(player, process, before - left, ref, false)
				: player.destroyItem(process, debit, player, false));
			for (Item item : rest)
			{
				require(player.destroyItem(process, item, player, false));
			}
			if (created != null)
			{
				World.addObject(created);
				require(inv.addItem(process, created, player, ref) == created);
			}
			else
			{
				require(PhantomCompat.addItem(player, process, id, count, ref) == stack);
			}
		});
		return ok ? (stack == null ? created : stack) : null;
	}

	/**
	 * Кошелёк и чужая запись одной фиксацией: резерв оплаты ({@link PhantomEscrow}).
	 * @param delta меньше нуля — снять, больше — зачислить
	 * @param record что записать в той же транзакции; его отказ отменяет и движение адены
	 * @return {@code true} — записано и в базе, и в сумке; {@code false} — не записано ничего или исход неизвестен (тогда владелец ждёт перезагрузки сумки)
	 */
	static boolean wallet(Player player, long delta, Credit record)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return false;
			}
			synchronized (player)
			{
				final var inv = player.getInventory();
				final Item cash = inv.getItemByItemId(57);
				final long purse = cash == null ? 0 : cash.getCount();
				if ((delta == 0) || (delta < -purse) || (delta > (Inventory.MAX_ADENA - purse)))
				{
					return false;
				}
				final var tx = new PhantomTownLedger(player, cash, purse, -delta);
				return tx.execute(null, null, con ->
				{
					check((inv.getItemByItemId(57) == cash) && ((cash == null) || (inv.getAdenaInstance() == cash)));
					if (cash == null)
					{
						tx.created = tx.insert(con, tx.owner, 57, delta);
					}
					record.write(con);
				}, () ->
				{
					if (delta < 0)
					{
						require(PhantomCompat.reduceAdena(player, ItemProcessType.FEE, -delta, player, false));
					}
					else if (cash == null)
					{
						World.addObject(tx.created);
						require(inv.addItem(ItemProcessType.REWARD, tx.created, player, player) == tx.created);
						// Эта перегрузка клиенту новую стопку не показывает.
						final var update = new InventoryUpdate();
						update.addNewItem(tx.created);
						player.sendInventoryUpdate(update);
					}
					else
					{
						require(PhantomCompat.addItem(player, ItemProcessType.REWARD, 57, delta, player) == cash);
					}
				});
			}
		}
	}

	/**
	 * Вещи и чужая запись одной фиксацией: производство на заказ ({@link PhantomCraftChain}).
	 * @param debit своя стопка, из которой берут (бывает и адена); {@code null} — ничего не берут
	 * @param take сколько взять
	 * @param id что выдать; 0 — ничего
	 * @param record что записать в той же транзакции; его отказ отменяет и движение вещей
	 * @return {@code true} — записано и в базе, и в сумке; {@code false} — не записано ничего или исход неизвестен (тогда владелец ждёт перезагрузки сумки)
	 */
	static boolean goods(Player player, Item debit, long take, int id, long count, Credit record)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return false;
			}
			synchronized (player)
			{
				final var inv = player.getInventory();
				final long before = debit == null ? 0 : debit.getCount();
				if (((debit == null) && (id == 0)) || ((debit != null) && (debit.isEquipped() || (debit.getId() == id) || (take <= 0) || (take > before))))
				{
					return false;
				}
				final var template = id == 0 ? null : ItemData.getInstance().getTemplate(id);
				if ((id != 0) && ((template == null) || (id == 57) || (template.getTime() != -1) || (template.getDuration() != -1) || (count <= 0) || (!template.isStackable() && (count != 1))
					|| !inv.validateCapacityByItemId(id, count) || !inv.validateWeightByItemId(id, count)))
				{
					return false;
				}
				final Item stack = (template != null) && template.isStackable() ? inv.getItemByItemId(id) : null;
				final long old = stack == null ? 0 : stack.getCount();
				if (count > (Long.MAX_VALUE - old))
				{
					return false;
				}
				// Исход при потерянном ответе показывает одна строка: что списали, иначе — куда зачислили.
				final var tx = debit != null ? new PhantomTownLedger(player, debit, before, take) : stack != null ? new PhantomTownLedger(player, stack, old, -count) : new PhantomTownLedger(player, null, 0, 0);
				return tx.execute(null, null, con ->
				{
					check((debit == null) || (debit.getId() != 57) || (inv.getAdenaInstance() == debit));
					if (template != null)
					{
						if (template.isStackable())
						{
							check(inv.getItemByItemId(id) == stack);
						}
						if (stack == null)
						{
							tx.created = tx.insert(con, tx.owner, id, count);
						}
						else if (debit != null)
						{
							tx.change(con, stack, old, old + count);
						}
					}
					record.write(con);
				}, () ->
				{
					if (debit != null)
					{
						require(debit.getId() == 57 ? PhantomCompat.reduceAdena(player, ItemProcessType.FEE, take, player, false) : player.destroyItem(ItemProcessType.TRANSFER, debit, take, player, false));
					}
					if (stack != null)
					{
						require(PhantomCompat.addItem(player, ItemProcessType.TRANSFER, id, count, player) == stack);
					}
					else if (template != null)
					{
						World.addObject(tx.created);
						require(inv.addItem(ItemProcessType.TRANSFER, tx.created, player, player) == tx.created);
					}
					if (template != null)
					{
						// Эти перегрузки клиенту вещь не показывают.
						final var update = new InventoryUpdate();
						if (stack == null)
						{
							update.addNewItem(tx.created);
						}
						else
						{
							update.addModifiedItem(stack);
						}
						player.sendInventoryUpdate(update);
					}
				});
			}
		}
	}

	static boolean augment(Player player, Npc npc, Item target, Item stone, Item gems, int count, Augmentation bonus)
	{
		try (var ticket = PhantomStoreSafety.reserve(player, null))
		{
			if (ticket == null)
			{
				return false;
			}
			synchronized (player)
			{
				final long stock = gems.getCount();
				if ((count <= 0) || (stock < count) || (stone.getCount() < 1) || !target.isEquipped() || target.isAugmented())
				{
					return false;
				}
				final var tx = new PhantomTownLedger(player, stone, 1);
				return tx.execute(gems, target, con ->
				{
					tx.change(con, gems, stock, stock - count);
					try (var ps = con.prepareStatement("SELECT object_id FROM items WHERE object_id=? AND owner_id=? AND item_id=? AND loc='PAPERDOLL' AND loc_data=? FOR UPDATE WAIT 2"))
					{
						ps.setInt(1, target.getObjectId());
						ps.setInt(2, tx.owner);
						ps.setInt(3, target.getId());
						ps.setInt(4, target.getLocationSlot());
						ps.setQueryTimeout(2);
						try (var rs = ps.executeQuery())
						{
							check(rs.next());
						}
					}
					try (var ps = con.prepareStatement("INSERT INTO item_attributes (itemId,augAttributes) VALUES (?,?)"))
					{
						ps.setInt(1, target.getObjectId());
						ps.setInt(2, bonus.getAugmentationId());
						ps.setQueryTimeout(2);
						check(ps.executeUpdate() == 1);
					}
				}, () ->
				{
					require(player.destroyItem(ItemProcessType.FEE, stone, 1, npc, false));
					require(player.destroyItem(ItemProcessType.FEE, gems, count, npc, false));
					// Оружие остаётся в слоте, в том числе при падении сразу после COMMIT.
					require(target.setAugmentation(bonus));
					bonus.applyBonus(player);
					player.broadcastUserInfo();
				});
			}
		}
	}

	private void owned(Item item) throws SQLException
	{
		if (item != null)
		{
			check(player.getInventory().getItemByObjectId(item.getObjectId()) == item);
			final var template = ItemData.getInstance().getTemplate(item.getId());
			check((template != null) && (template.getTime() == -1) && (template.getDuration() == -1));
		}
	}

	boolean settle(Player seller, Credit credit, Runnable mirror)
	{
		partner = seller;
		return execute(null, null, credit, mirror);
	}

	private boolean execute(Item second, Item target, Credit credit, Runnable mirror)
	{
		if (!PhantomTownSchema.enabled() || PhantomTownStop.needsReload(player) || ((partner != null) && PhantomTownStop.needsReload(partner)))
		{
			return false;
		}
		try (var guard = new PhantomStoreSafety.Guard())
		{
			return guard.hold(player) && guard.hold(partner) && apply(second, target, credit, mirror);
		}
	}

	private boolean apply(Item second, Item target, Credit credit, Runnable mirror)
	{
		boolean committing = false;
		boolean committed = false;
		try (var timeout = new DatabaseFactoryWait())
		{
			owned(debit);
			for (Item item : rest)
			{
				owned(item);
			}
			owned(second);
			owned(target);
			// В сумке бывает ещё не записанная добыча для следующей остановки.
			// Mobius обходит всю сумку, запросы выполняет только для изменённых вещей.
			PhantomSaveTogether.items(player);
			check(!PhantomTownStop.needsReload(player));
			if (partner != null)
			{
				partner.getInventory().updateDatabase();
			}
			try (Connection con = DatabaseFactory.getConnection())
			{
				con.setNetworkTimeout(Runnable::run, 3500);
				con.setAutoCommit(false);
				try
				{
					if (debit != null)
					{
						change(con, debit, before, left);
					}
					credit.write(con);
					committing = true;
					con.commit();
					committed = true;
				}
				catch (SQLException | RuntimeException e)
				{
					try
					{
						con.rollback();
					}
					catch (SQLException rollback)
					{
						e.addSuppressed(rollback);
					}
					throw e;
				}
			}
		}
		catch (SQLException | RuntimeException failure)
		{
			LOG.log(Level.WARNING, "PhantomTownLedger: owner=" + owner, failure);
			if (committing && !committed)
			{
				// Разрыв при COMMIT: на новом соединении ждём снятия блокировки с исходной строки.
				try (var timeout = new DatabaseFactoryWait(true))
				{
					committed = confirmed();
				}
				catch (SQLException | RuntimeException unknown)
				{
					return block(unknown);
				}
			}
			if (!committed)
			{
				for (int id : inserted)
				{
					IdManager.getInstance().releaseId(id);
				}
				return false;
			}
		}
		try
		{
			// Сделка уже в базе, здесь её повторяют вещи в сумке. Срок свой: прежний мог уйти на поиск дороги к лавке.
			try (var timeout = new DatabaseFactoryWait(true))
			{
				mirror.run();
			}
			return true;
		}
		catch (RuntimeException failure)
		{
			// Нельзя выдавать возврат или повторять уже проведённую сделку.
			return block(failure);
		}
	}

	private boolean block(Exception failure)
	{
		try
		{
			PhantomStoreSafety.freeze(player);
		}
		finally
		{
			if (partner != null)
			{
				PhantomStoreSafety.freeze(partner);
			}
		}
		LOG.log(Level.SEVERE, "PhantomTownLedger: reload inventory before trading, owner=" + owner, failure);
		return false;
	}

	private boolean confirmed() throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection())
		{
			con.setNetworkTimeout(Runnable::run, 3500);
			con.setAutoCommit(false);
			try (var ps = con.prepareStatement("SELECT owner_id,item_id,count FROM items WHERE object_id=? FOR UPDATE WAIT 2"))
			{
				// Кошелька не было (зачисление с нуля): исход показывает новая строка.
				ps.setInt(1, (debit != null ? debit : created).getObjectId());
				ps.setQueryTimeout(2);
				try (var rs = ps.executeQuery())
				{
					if (debit == null)
					{
						return rs.next();
					}
					if (!rs.next())
					{
						check(left == 0);
						return true;
					}
					check((rs.getInt(1) == owner) && (rs.getInt(2) == debit.getId()));
					final long actual = rs.getLong(3);
					check((actual == before) || (actual == left));
					return actual == left;
				}
			}
			finally
			{
				con.rollback();
			}
		}
	}

	private void change(Connection con, Item item, long old, long value) throws SQLException
	{
		change(con, owner, item, old, value);
	}

	static void change(Connection con, int owner, Item item, long old, long value) throws SQLException
	{
		// Стрелы и болты бывают в слоте левой руки. Только пополнение той же стопки.
		final boolean worn = item.isEquipped();
		check((old > 0) && (value >= 0) && (old != value) && (item.getCount() == old) && (!worn || ((value > old) && item.isStackable())));
		final String where = " WHERE owner_id=? AND object_id=? AND item_id=? AND count=? AND "
			+ (worn ? "loc='PAPERDOLL' AND loc_data=?" : "loc='INVENTORY'");
		try (var ps = con.prepareStatement((value == 0 ? "DELETE FROM items" : "UPDATE items SET count=?") + where))
		{
			int index = 1;
			if (value != 0)
			{
				ps.setLong(index++, value);
			}
			ps.setInt(index++, owner);
			ps.setInt(index++, item.getObjectId());
			ps.setInt(index++, item.getId());
			ps.setLong(index++, old);
			if (worn)
			{
				ps.setInt(index, item.getLocationSlot());
			}
			ps.setQueryTimeout(2);
			check(ps.executeUpdate() == 1);
		}
		if (value == 0)
		{
			for (String sql : new String[] {"DELETE FROM item_attributes WHERE itemId=?", "DELETE FROM item_elementals WHERE itemId=?", "DELETE FROM item_variables WHERE id=?"})
			{
				try (var ps = con.prepareStatement(sql))
				{
					ps.setInt(1, item.getObjectId());
					ps.setQueryTimeout(2);
					ps.executeUpdate();
				}
			}
		}
	}

	Item insert(Connection con, int owner, int id, long count) throws SQLException
	{
		final var template = ItemData.getInstance().getTemplate(id);
		check((template.getTime() == -1) && (template.getDuration() == -1));
		final int objectId = IdManager.getInstance().getNextId();
		check(objectId > 0);
		try (var ps = con.prepareStatement("INSERT INTO items (owner_id,object_id,item_id,count,enchant_level,loc,loc_data,mana_left,time) VALUES (?,?,?,?,?,'INVENTORY',0,?,?)"))
		{
			ps.setInt(1, owner);
			ps.setInt(2, objectId);
			ps.setInt(3, id);
			ps.setLong(4, count);
			ps.setInt(5, template.getDefaultEnchantLevel());
			ps.setInt(6, template.getDuration());
			ps.setLong(7, -1);
			ps.setQueryTimeout(2);
			check(ps.executeUpdate() == 1);
			// При конфликте ключа чужой номер освобождать нельзя.
			inserted.add(objectId);
		}
		if (_race > 0)
		{
			check((id == 4443) && (count == 1) && (_lane >= 1) && (_lane <= 8));
			try (var ps = con.prepareStatement("UPDATE items SET enchant_level=?,custom_type1=?,custom_type2=? WHERE object_id=? AND owner_id=?"))
			{
				ps.setInt(1, _race);
				ps.setInt(2, _lane);
				ps.setInt(3, Math.toIntExact((before - left) / 100));
				ps.setInt(4, objectId);
				ps.setInt(5, owner);
				ps.setQueryTimeout(2);
				check(ps.executeUpdate() == 1);
			}
		}
		// Та же строка и тот же object_id, что при следующей загрузке. Вторую вещь не создаём.
		try (var ps = con.prepareStatement("SELECT object_id,item_id,count,loc,loc_data,enchant_level,custom_type1,custom_type2,mana_left,time FROM items WHERE object_id=?"))
		{
			ps.setInt(1, objectId);
			ps.setQueryTimeout(2);
			try (var rs = ps.executeQuery())
			{
				check(rs.next());
				final Item restored = Item.restoreFromDb(owner, rs);
				check(restored != null);
				return restored;
			}
		}
	}

	static void check(boolean ok) throws SQLException
	{
		if (!ok)
		{
			throw new SQLException("PhantomTownLedger: inventory or storage mismatch");
		}
	}

	static void require(boolean ok)
	{
		if (!ok)
		{
			throw new IllegalStateException("PhantomTownLedger: inventory changed");
		}
	}
}
