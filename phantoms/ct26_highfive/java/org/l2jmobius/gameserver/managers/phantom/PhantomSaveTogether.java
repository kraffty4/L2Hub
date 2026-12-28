// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.database.DatabaseFactoryShare;
import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.mechanics.variables.AbstractVariables;
import org.l2jmobius.gameserver.mechanics.variables.AccountVariables;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;

/**
 * Сохранение пешки одной фиксацией ({@code HunterSaveTogether}, §4.185). Штатный {@code storeMe} открывает соединение на каждую вещь и каждый раздел,
 * и каждая фиксация ждёт запись журнала InnoDB на диск. Здесь выполняются те же запросы в том же порядке, но в общей транзакции
 * {@link DatabaseFactoryShare}. Живых игроков это не касается.
 * <p>
 * Mobius помечает вещь записанной сразу после её запроса. При откате пометки неверны, поэтому сверяем их с базой и сохраняем пешку прежним способом.
 */
final class PhantomSaveTogether
{
	private static final Logger LOG = Logger.getLogger(PhantomSaveTogether.class.getName());
	private static final Access ACCESS = Access.open();

	/** Фиксации вне тика ({@code HunterSaveCommitLater}). Каждая держит соединение, поэтому их не больше этого числа, следующая идёт в тике. */
	private static final int LATER = 12;
	private static final Semaphore SLOTS = new Semaphore(LATER);
	/** Столько раз пробуем дописать пешку, когда база уже отвечает. Потом перезагружаем. */
	private static final int ATTEMPTS = 5;
	private static final ExecutorService COMMITS = Executors.newFixedThreadPool(LATER, task ->
	{
		final Thread thread = new Thread(task, "PhantomSaveCommit");
		thread.setDaemon(true);
		return thread;
	});

	/** Закрытые признаки Mobius. Нужны только для возврата пометок «не сохранено». */
	private record Access(Field exists, Field stored, Field itemLock, Field modified, Field deleted, Field saveLock)
	{
		static Access open()
		{
			try
			{
				return new Access(field(Item.class, "_existsInDb"), field(Item.class, "_storedInDb"), field(Item.class, "_dbLock"), field(AbstractVariables.class, "_modified"), field(AbstractVariables.class, "_deleted"), field(AbstractVariables.class, "_saveLock"));
			}
			catch (ReflectiveOperationException | RuntimeException e)
			{
				LOG.log(Level.WARNING, "PhantomSaveTogether: disabled, phantoms are stored as before.", e);
				return null;
			}
		}

		private static Field field(Class<?> type, String name) throws ReflectiveOperationException
		{
			final Field field = type.getDeclaredField(name);
			field.setAccessible(true);
			return field;
		}
	}

	/** Вещь до записи. */
	private record Mark(Item item, int owner, long count, ItemLocation place, int slot, int enchant, int mana)
	{
		Mark(Item item)
		{
			this(item, item.getOwnerId(), item.getCount(), item.getItemLocation(), item.getLocationSlot(), item.getEnchantLevel(), item.getMana());
		}

		boolean changed()
		{
			return !equals(new Mark(item));
		}
	}

	/** Удалённые, но ещё не записанные переменные: их имён в самом наборе уже нет. */
	private record Removed(AbstractVariables vars, Set<String> names)
	{
	}

	private PhantomSaveTogether()
	{
	}

	/** Полное сохранение, как {@code Player.storeMe}. */
	static void store(Player player)
	{
		store(player, false);
	}

	/** Плановое сохранение. После него никто не ждёт строк в базе, поэтому с {@code HunterSaveCommitLater} фиксация уходит из тика. */
	static void storePlanned(Player player)
	{
		store(player, PhantomHuntersConfig.HUNTER_SAVE_COMMIT_LATER);
	}

	private static void store(Player player, boolean later)
	{
		// Прошлое сохранение сорвалось и ждёт базу. Сейчас легла бы половина: сумка заморожена. Допишет recover.
		if (PhantomTownStop.recoverable(player))
		{
			return;
		}
		if (!applies(player))
		{
			player.storeMe();
			return;
		}
		run(player, player::storeMe, later, player.getInventory(), player.getWarehouse(), player.getFreight());
	}

	/** Только изменённые вещи сумки, как {@code getInventory().updateDatabase()}. */
	static void items(Player player)
	{
		// Ради одной вещи транзакция не нужна: фиксация и так одна.
		if (!applies(player) || (pending(player.getInventory()) < 2))
		{
			player.getInventory().updateDatabase();
			return;
		}
		run(player, player.getInventory()::updateDatabase, false, player.getInventory());
	}

	private static boolean applies(Player player)
	{
		return PhantomHuntersConfig.HUNTER_SAVE_TOGETHER && (ACCESS != null) && PhantomManager.getInstance().isPhantom(player);
	}

	private static int pending(ItemContainer bag)
	{
		int count = 0;
		try
		{
			for (Item item : bag.getItems())
			{
				if (!ACCESS.stored().getBoolean(item))
				{
					count++;
				}
			}
		}
		catch (IllegalAccessException e)
		{
			return 0;
		}
		return count;
	}

	private static void run(Player player, Runnable save, boolean later, ItemContainer... bags)
	{
		// Тот же монитор, что у Player.store: второе сохранение этой пешки не начнётся до нашей фиксации.
		synchronized (player)
		{
			final List<Mark> marks = new ArrayList<>();
			for (ItemContainer bag : bags)
			{
				bag.getItems().forEach(item -> marks.add(new Mark(item)));
			}
			final List<Removed> removed = removed(player);
			boolean started = false;
			boolean saved = false;
			try (var share = new DatabaseFactoryShare())
			{
				started = true;
				save.run();
				if (!later || !hand(share, player, save, marks, removed, bags))
				{
					share.commit();
				}
				saved = true;
			}
			catch (SQLException | RuntimeException e)
			{
				LOG.log(Level.WARNING, "PhantomSaveTogether: " + player.getName() + (saved ? " stored, connection was not closed properly." : started ? " will be stored row by row." : " waits for a connection."), e);
			}
			if (saved)
			{
				recheck(marks);
				return;
			}
			// Соединения не дали вовсе (диск занят, 2026-12-24 живьём): построчно легла бы половина, ведь каждая строка просит своё. Сумка в памяти верна — ждём базу.
			// Дали, но запрос сорвался — пометки вещей уже врут, сверяем их.
			if (!started || !restore(player, marks, removed, bags))
			{
				waitForDatabase(player, marks, removed, bags);
				return;
			}
			save.run();
		}
	}

	/** @return {@code false} — все места заняты, фиксируем сами */
	private static boolean hand(DatabaseFactoryShare share, Player player, Runnable save, List<Mark> marks, List<Removed> removed, ItemContainer... bags) throws SQLException
	{
		if (!SLOTS.tryAcquire())
		{
			return false;
		}
		boolean handed = false;
		try
		{
			share.commitLater(COMMITS, failure ->
			{
				SLOTS.release();
				if (failure != null)
				{
					repeat(player, save, marks, removed, failure, bags);
				}
			});
			handed = true;
		}
		catch (RejectedExecutionException e)
		{
			LOG.log(Level.WARNING, "PhantomSaveTogether: commit stays in the tick.", e);
		}
		finally
		{
			if (!handed)
			{
				SLOTS.release();
			}
		}
		return handed;
	}

	/** Отложенная фиксация сорвалась: пометки сверяем с базой и сохраняем заново уже без отсрочки. */
	private static void repeat(Player player, Runnable save, List<Mark> marks, List<Removed> removed, Exception failure, ItemContainer... bags)
	{
		LOG.log(Level.WARNING, "PhantomSaveTogether: " + player.getName() + " delayed commit failed, will be stored again.", failure);
		try
		{
			synchronized (player)
			{
				// Пешку успели выгрузить: в мире мог появиться новый экземпляр, прежний поверх него писать нельзя.
				if (World.getPlayer(player.getObjectId()) != player)
				{
					LOG.warning("PhantomSaveTogether: " + player.getName() + " has left the world before the save was repeated.");
					return;
				}
				if (restore(player, marks, removed, bags))
				{
					run(player, save, false, bags);
				}
				else
				{
					waitForDatabase(player, marks, removed, bags);
				}
			}
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.SEVERE, "PhantomSaveTogether: " + player.getName() + " was not stored again.", e);
		}
	}

	/**
	 * Базы нет, и неизвестно, что успело лечь. Сумка в памяти при этом верна, поэтому пешку не выгружаем: морозим,
	 * а когда база ответит ({@link PhantomManager#reloadAfterDeal}), сверяем пометки и сохраняем всё одной фиксацией.
	 */
	private static void waitForDatabase(Player player, List<Mark> marks, List<Removed> removed, ItemContainer... bags)
	{
		// Уже ждёт перезагрузки после сделки: её исход важнее.
		if (PhantomTownStop.needsReload(player))
		{
			return;
		}
		PhantomStoreSafety.freeze(player);
		final AtomicInteger attempts = new AtomicInteger(ATTEMPTS);
		PhantomTownStop.recoverWith(player, () -> recover(player, marks, removed, attempts, bags));
	}

	private static boolean recover(Player player, List<Mark> marks, List<Removed> removed, AtomicInteger attempts, ItemContainer... bags)
	{
		synchronized (player)
		{
			if (!PhantomTownStop.recoverable(player))
			{
				return false;
			}
			if (!restore(player, marks, removed, bags))
			{
				if (attempts.decrementAndGet() <= 0)
				{
					LOG.severe("PhantomSaveTogether: " + player.getName() + " will be reloaded, storage does not answer.");
					PhantomTownStop.giveUpRecovery(player);
				}
				return false;
			}
			PhantomStoreSafety.release(player);
			run(player, player::storeMe, false, player.getInventory(), player.getWarehouse(), player.getFreight());
			// Сорвалось снова — run уже поставил новое ожидание.
			if (!PhantomTownStop.needsReload(player))
			{
				LOG.info("PhantomSaveTogether: " + player.getName() + " is stored after the database came back.");
			}
			return true;
		}
	}

	private static List<Removed> removed(Player player)
	{
		final List<Removed> result = new ArrayList<>(2);
		final AbstractVariables own = player.getScript(PlayerVariables.class);
		final AbstractVariables account = player.getScript(AccountVariables.class);
		for (AbstractVariables vars : new AbstractVariables[] {own, account})
		{
			if (vars == null)
			{
				continue;
			}
			locked(vars, ACCESS.saveLock(), () -> result.add(new Removed(vars, new HashSet<>(names(ACCESS.deleted(), vars)))));
		}
		return result;
	}

	/**
	 * Страховка: добыча, поднятая другим потоком во время записи, снимает пометку «сохранено» сама (врезка в {@code Item.updateInDb}).
	 * Всё, что изменилось с начала записи, помечаем заново: лишний запрос безвреден.
	 */
	private static void recheck(List<Mark> marks)
	{
		for (Mark mark : marks)
		{
			if (mark.changed())
			{
				set(ACCESS.stored(), mark.item(), false);
			}
		}
	}

	/** @return {@code false} — состояние базы неизвестно */
	private static boolean restore(Player player, List<Mark> marks, List<Removed> removed, ItemContainer... bags)
	{
		// До чтения базы: если она не ответит, пешка перезагрузится, а переменные при выходе должны записаться.
		for (Removed entry : removed)
		{
			final AbstractVariables vars = entry.vars();
			locked(vars, ACCESS.saveLock(), () ->
			{
				// Какие из них успели записаться, уже неизвестно. Запись переменной повторять можно.
				names(ACCESS.modified(), vars).addAll(vars.getSet().keySet());
				entry.names().stream().filter(name -> !vars.hasVariable(name)).forEach(names(ACCESS.deleted(), vars)::add);
				vars.compareAndSetChanges(false, true);
			});
		}
		try (var timeout = new DatabaseFactoryWait(true))
		{
			// Вместе с тем, что подняли уже во время записи.
			final Set<Item> items = Collections.newSetFromMap(new IdentityHashMap<>());
			marks.forEach(mark -> items.add(mark.item()));
			for (ItemContainer bag : bags)
			{
				items.addAll(bag.getItems());
			}
			final Set<Integer> present = present(items);
			for (Item item : items)
			{
				locked(item, ACCESS.itemLock(), () ->
				{
					set(ACCESS.exists(), item, present.contains(item.getObjectId()));
					set(ACCESS.stored(), item, false);
				});
			}
			return true;
		}
		catch (SQLException | RuntimeException unknown)
		{
			LOG.log(Level.SEVERE, "PhantomSaveTogether: storage state of " + player.getName() + " is unknown.", unknown);
			return false;
		}
	}

	/** Какие вещи есть в базе. Чтение с блокировкой ждёт конца прерванной фиксации. */
	private static Set<Integer> present(Set<Item> items) throws SQLException
	{
		final Set<Integer> result = new HashSet<>();
		if (items.isEmpty())
		{
			return result;
		}
		try (Connection con = DatabaseFactory.getConnection())
		{
			con.setNetworkTimeout(Runnable::run, 3500);
			con.setAutoCommit(false);
			try (var ps = con.prepareStatement("SELECT object_id FROM items WHERE object_id IN (" + "?,".repeat(items.size() - 1) + "?) FOR UPDATE WAIT 2"))
			{
				int index = 1;
				for (Item item : items)
				{
					ps.setInt(index++, item.getObjectId());
				}
				ps.setQueryTimeout(2);
				try (var rs = ps.executeQuery())
				{
					while (rs.next())
					{
						result.add(rs.getInt(1));
					}
				}
			}
			finally
			{
				con.rollback();
			}
		}
		return result;
	}

	private static void locked(Object owner, Field field, Runnable action)
	{
		final Lock lock;
		try
		{
			lock = (Lock) field.get(owner);
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(e);
		}
		lock.lock();
		try
		{
			action.run();
		}
		finally
		{
			lock.unlock();
		}
	}

	private static void set(Field field, Object owner, boolean value)
	{
		try
		{
			field.setBoolean(owner, value);
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(e);
		}
	}

	@SuppressWarnings("unchecked")
	private static Set<String> names(Field field, AbstractVariables vars)
	{
		try
		{
			return (Set<String>) field.get(vars);
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(e);
		}
	}
}
