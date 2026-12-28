// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;

/** Адена казны клана и чужая запись одной фиксацией ({@link PhantomEscrow}): как кошелёк {@link PhantomTownLedger}, только стопка лежит на складе клана. */
final class PhantomClanLedger
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClanLedger.class.getName());

	/** Ответ на COMMIT потерян, и база молчит. До выяснения на складе меньшая из двух сумм: снятое снято, возвращённое не выдано. */
	private record Doubt(ItemContainer stock, long delta, PhantomEscrow.Proof proof)
	{
	}

	private static final Queue<Doubt> DOUBTS = new ConcurrentLinkedQueue<>();

	private PhantomClanLedger()
	{
	}

	/**
	 * @param delta меньше нуля — снять, больше — вернуть. Последнюю адену не берём, в пустую казну не кладём
	 * @param proof есть ли в базе запись этой сделки: спросим, если ответ на COMMIT потеряется
	 * @return записано и в базе, и на складе; иначе не изменилось ничего, или исход выяснит {@link #settle}
	 */
	static boolean move(ItemContainer stock, long delta, PhantomEscrow.Work record, PhantomEscrow.Proof proof)
	{
		final Item cash = PhantomTownSchema.enabled() ? stock.getItemByItemId(Inventory.ADENA_ID) : null;
		if ((cash == null) || (delta == 0))
		{
			return false;
		}
		// Все списания держат монитор вещи: пока он наш, стопка не уменьшится. Взнос со стороны может её увеличить — тогда откажет сверка в базе.
		synchronized (cash)
		{
			final long before = cash.getCount();
			if ((stock.getItemByItemId(Inventory.ADENA_ID) != cash) || ((before + delta) <= 0) || (delta > (Inventory.MAX_ADENA - before)))
			{
				return false;
			}
			cash.updateDatabase(true);
			final Boolean written = write(cash, stock.getOwnerId(), before, before + delta, record, proof);
			if (written == null)
			{
				DOUBTS.add(new Doubt(stock, delta, proof));
			}
			if (((written == null) && (delta < 0)) || Boolean.TRUE.equals(written))
			{
				cash.changeCount(ItemProcessType.TRANSFER, delta, null, null);
				cash.updateDatabase(true);
			}
			return Boolean.TRUE.equals(written);
		}
	}

	/** Выяснить исходы, на которые база не ответила. Проход кассы зовёт это перед каждой выдачей. */
	static void settle()
	{
		for (Doubt doubt : DOUBTS)
		{
			final Boolean written = written(doubt.proof, doubt.stock.getOwnerId());
			if (written == null)
			{
				return;
			}
			DOUBTS.remove(doubt);
			if (written != (doubt.delta < 0))
			{
				final long amount = Math.abs(doubt.delta);
				stockUp(doubt.stock, amount);
				LOGGER.info(PhantomClanLedger.class.getSimpleName() + ": clan " + doubt.stock.getOwnerId() + ": the lost answer is found, " + amount + " adena are back in the treasury.");
			}
		}
	}

	private static void stockUp(ItemContainer stock, long amount)
	{
		final Item cash = stock.addItem(ItemProcessType.TRANSFER, Inventory.ADENA_ID, amount, null, null);
		if (cash != null)
		{
			cash.updateDatabase(true);
		}
	}

	/** @return {@code null} — неизвестно: ответ на COMMIT потерян */
	private static Boolean write(Item cash, int owner, long before, long after, PhantomEscrow.Work record, PhantomEscrow.Proof proof)
	{
		boolean committing = false;
		try (var timeout = new DatabaseFactoryWait();
			Connection con = DatabaseFactory.getConnection())
		{
			con.setNetworkTimeout(Runnable::run, 3500);
			con.setAutoCommit(false);
			try
			{
				PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE items SET count=? WHERE object_id=? AND owner_id=? AND count=?", after, cash.getObjectId(), owner, before) == 1, "the treasury has changed");
				record.write(con);
				committing = true;
				con.commit();
				return true;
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
		catch (SQLException | RuntimeException e)
		{
			LOGGER.log(Level.WARNING, PhantomClanLedger.class.getSimpleName() + ": clan " + owner + ": " + e.getMessage(), e);
			return committing ? written(proof, owner) : Boolean.FALSE;
		}
	}

	private static Boolean written(PhantomEscrow.Proof proof, int owner)
	{
		try (var timeout = new DatabaseFactoryWait(true);
			Connection con = DatabaseFactory.getConnection())
		{
			con.setNetworkTimeout(Runnable::run, 3500);
			return proof.written(con);
		}
		catch (SQLException | RuntimeException e)
		{
			LOGGER.log(Level.WARNING, PhantomClanLedger.class.getSimpleName() + ": the outcome for clan " + owner + " is unknown yet: " + e.getMessage(), e);
			return null;
		}
	}
}