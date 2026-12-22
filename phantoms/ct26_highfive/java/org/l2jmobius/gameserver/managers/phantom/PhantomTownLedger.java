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
	/** Остальные вещи той же продажи, целиком. Первая — {@link #debit}. */
	private List<Item> rest = List.of();
	private long[] counts = {};

	PhantomTownLedger(Player player, Item debit, long amount)
	{
		this.player = player;
		owner = player.getObjectId();
		this.debit = debit;
		before = debit.getCount();
		left = before - amount;
	}

	@FunctionalInterface
	interface Credit
	{
		void write(Connection con) throws SQLException;
	}

	static Item buy(Player player, Npc npc, int id, long count, long cost)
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
				if ((cash == null) || (cost <= 0) || (cost > cash.getCount()) || (id == 57))
				{
					return null;
				}
				return new PhantomTownLedger(player, cash, cost).exchange(id, count, npc, ItemProcessType.BUY);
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
				if ((price <= 0) || (item.getId() == 57) || item.isEquipped() || (item.getCount() <= 0))
				{
					return 0;
				}
				final var tx = new PhantomTownLedger(player, item, item.getCount());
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
				final var tx = new PhantomTownLedger(player, items.get(0), counts[0]);
				tx.rest = List.copyOf(items.subList(1, items.size()));
				tx.counts = java.util.Arrays.copyOfRange(counts, 1, counts.length);
				return tx.exchange(57, price, null, ItemProcessType.SELL) != null;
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
					change(con, debit, before, left);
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
			try (var timeout = new DatabaseFactoryWait())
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
				ps.setInt(1, debit.getObjectId());
				ps.setQueryTimeout(2);
				try (var rs = ps.executeQuery())
				{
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
