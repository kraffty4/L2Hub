// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.ActionFailed;
import org.l2jmobius.gameserver.network.serverpackets.LeaveWorld;

/** Пока исход сделки неизвестен, запрещаем и входящие переводы, и сохранение старых экземпляров предметов. */
public final class PhantomStoreSafety
{
	private static final Map<Integer, WeakReference<Item>> ITEMS = new ConcurrentHashMap<>();

	private static final Logger LOG = Logger.getLogger(PhantomStoreSafety.class.getName());
	private static final Set<Integer> BUSY = ConcurrentHashMap.newKeySet();
	private static final Map<Integer, Thread> WRITERS = new ConcurrentHashMap<>();

	// Резерв до мониторов Player. Занятого партнёра пропускаем без ожидания в общем тике.
	public static final class Reservation implements AutoCloseable
	{
		private final List<Integer> owners = new ArrayList<>(2);

		private Reservation()
		{
		}

		private boolean addId(int id)
		{
			if (!BUSY.add(id))
			{
				return false;
			}
			owners.add(id);
			return true;
		}

		private boolean add(Player player)
		{
			// Проверяем заморозку уже с резервом. Прошлая сделка могла уйти
			// на перезагрузку между чтением признака и захватом номера.
			return (player == null) || (addId(player.getObjectId()) && !frozen(player));
		}

		@Override
		public void close()
		{
			owners.forEach(BUSY::remove);
			owners.clear();
		}
	}

	static Reservation reserve(Player first, Player second)
	{
		final var slots = new Reservation();
		if (slots.add(first) && slots.add(second))
		{
			return slots;
		}
		slots.close();
		return null;
	}

	/** Резервируем всю операцию Mobius до комиссии и первой передачи. Не ждём ни одного участника. */
	public static Reservation transfer(Player actor, Player partner)
	{
		final Reservation ticket = reserve(actor, partner);
		if (ticket == null)
		{
			retry(actor);
		}
		return ticket;
	}

	/** Получение и отмена вложений конкурируют за один номер отправителя. Он может быть вне игры. */
	public static Reservation receiveMail(Player receiver, int senderId)
	{
		final Reservation ticket = transfer(receiver, null);
		if ((ticket == null) || (senderId <= 0) || (senderId == receiver.getObjectId()))
		{
			return ticket;
		}
		try
		{
			if (ticket.addId(senderId) && !frozen(World.getPlayer(senderId)))
			{
				return ticket;
			}
		}
		catch (RuntimeException failure)
		{
			ticket.close();
			throw failure;
		}
		ticket.close();
		retry(receiver);
		return null;
	}

	private static void retry(Player actor)
	{
		actor.sendPacket(SystemMessageId.PLEASE_TRY_AGAIN_LATER);
		actor.sendPacket(ActionFailed.STATIC_PACKET);
	}

	// Берём обе сумки без ожидания. Чужой подбор ждёт применения результата, сохранение старых
	// количеств пропускается под _dbLock. Начатые раньше записи дожидаются в updateDatabase() до SQL.
	static final class Guard implements AutoCloseable
	{
		private final List<Lock> locks = new ArrayList<>(2);
		private final List<Integer> objects = new ArrayList<>();

		boolean hold(Player player)
		{
			if (player == null)
			{
				return true;
			}
			final var inventory = player.getInventory();
			final Lock lock = inventory.townDealLock().writeLock();
			if (!lock.tryLock())
			{
				return false;
			}
			locks.add(lock);
			for (Item item : inventory.getItems())
			{
				if (WRITERS.putIfAbsent(item.getObjectId(), Thread.currentThread()) != null)
				{
					return false;
				}
				objects.add(item.getObjectId());
			}
			return true;
		}

		@Override
		public void close()
		{
			objects.forEach(WRITERS::remove);
			for (int i = locks.size() - 1; i >= 0; i--)
			{
				locks.get(i).unlock();
			}
		}
	}

	private PhantomStoreSafety()
	{
	}

	static void freeze(Player player)
	{
		PhantomTownStop.requireReload(player);
		ITEMS.values().removeIf(ref -> ref.get() == null);
		for (Item item : player.getInventory().getItems())
		{
			ITEMS.put(item.getObjectId(), new WeakReference<>(item));
		}
		if (PhantomManager.getInstance().isPhantom(player) && !PhantomGuests.is(player))
		{
			PhantomManager.getInstance().reloadAfterDeal(player);
			return;
		}

		LOG.warning("PhantomTownLedger: disconnect for inventory reload, owner=" + player.getObjectId());
		// Не закрываем соединение внутри мониторов лавки и участников.
		ThreadPool.schedule(() ->
		{
			if ((World.getPlayer(player.getObjectId()) == player) && frozen(player))
			{
				Disconnection.of(player).storeAndDeleteWith(LeaveWorld.STATIC_PACKET);
			}
		}, 500);
		player.sendMessage(PhantomSpeech.en() ? "Could not verify the trade. Reconnect to reload your inventory before trying again." : "Не удалось проверить сделку. Сервер завершает сеанс. Войдите снова и проверьте инвентарь.");
	}

	/** Пометки вещей пешки сверены с базой. Снимаем запреты {@link #freeze}. */
	static void release(Player player)
	{
		for (Item item : player.getInventory().getItems())
		{
			ITEMS.remove(item.getObjectId());
		}
		PhantomTownStop.reloaded(player);
	}

	public static boolean frozen(Player player)
	{
		return (player != null) && PhantomTownStop.needsReload(player);
	}

	public static boolean frozenItem(Item item)
	{
		final Thread writer = WRITERS.get(item.getObjectId());
		if ((writer != null) && (writer != Thread.currentThread()))
		{
			return true;
		}
		if (ITEMS.isEmpty())
		{
			return false;
		}
		final WeakReference<Item> ref = ITEMS.get(item.getObjectId());
		return (ref != null) && (ref.get() == item);
	}
}
