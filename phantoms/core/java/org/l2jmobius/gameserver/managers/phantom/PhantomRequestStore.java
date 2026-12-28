// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;

/**
 * L2Hub: книга заявок «куплю» ({@link PhantomRequests}). Адену держит касса {@link PhantomEscrow}, принесённое — эти таблицы.
 * <p>
 * Шаги, каждый одной транзакцией InnoDB:
 * <ol>
 * <li>{@link #create} — запись NEW; {@link PhantomEscrow#hold} — вся сумма; {@link #mend} — OPEN, если деньги дошли, иначе VOID;</li>
 * <li>{@link #bring} — вещь из сумки продавца вместе со строкой «принесено, не оплачено»;</li>
 * <li>{@link #pay} — «оплачено» и строка «ждёт» кассы; {@link #close} — то же и конец заявки, остаток денег — хозяину;</li>
 * <li>{@link #give} — оплаченная вещь в сумку хозяина.</li>
 * </ol>
 * Вещь в любой миг числится ровно в одном месте: сумка или строка {@code l2hub_request_part}. Отдают только оплаченное, поэтому сделка без кассы возвращает вещь продавцу, а не теряет её.
 * Повтор любого шага ничего не меняет: состояние проверяется под блокировкой. Все методы ходят в базу: только из рабочего потока.
 */
final class PhantomRequestStore
{
	static final String KIND = "request";

	static final String[] TABLES =
	{
		"CREATE TABLE IF NOT EXISTS l2hub_request (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, item INT NOT NULL, amount BIGINT NOT NULL, price BIGINT NOT NULL, owner INT NOT NULL, owner_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, state VARCHAR(8) NOT NULL, created BIGINT NOT NULL, expires BIGINT NOT NULL, closed BIGINT NOT NULL DEFAULT 0, KEY by_state (state)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_request_part (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, job BIGINT NOT NULL, item INT NOT NULL, amount BIGINT NOT NULL, rest BIGINT NOT NULL, price BIGINT NOT NULL, paid INT NOT NULL, seller INT NOT NULL, seller_name VARCHAR(45) NOT NULL, seller_born VARCHAR(10) NOT NULL, owner INT NOT NULL, born VARCHAR(10) NOT NULL, gone BIGINT NOT NULL DEFAULT 0, created BIGINT NOT NULL, given BIGINT NOT NULL DEFAULT 0, KEY by_job (job), KEY by_rest (rest)) ENGINE=InnoDB"
	};
	/** Сделка кассы живёт дольше заявки: её закрывает сама заявка, а этот запас — на случай, если механику выключат вместе со всем модулем. */
	static final long DEAL_RESERVE = 30L * 86400000;
	private static final long KEEP = 60L * 86400000;
	private static final long GONE_AFTER = 86400000;

	/** Незакрытая заявка и сколько по ней уже принесли. */
	record Request(long id, int item, long amount, long price, int owner, String name, boolean open, long created, long expires, long got, int unpaid)
	{
		long missing()
		{
			return amount - got;
		}
	}

	/** Оплаченная вещь ждёт человека. {@code back} — вернулась продавцу. */
	record Due(long id, long job, int owner, String born, boolean back, int item, long rest)
	{
	}

	private PhantomRequestStore()
	{
	}

	/** Последняя из наших таблиц: заявки могли остаться от прошлого раза, даже если всё выключено. */
	static boolean exists() throws SQLException
	{
		final boolean[] found = new boolean[1];
		PhantomEscrow.run(con ->
		{
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?", "l2hub_request_part");
				ResultSet rs = ps.executeQuery())
			{
				found[0] = rs.next();
			}
		});
		return found[0];
	}

	// ---------- Заявка ----------

	/** Запись до денег: по ней после обрыва видно, чьи они. */
	static long create(Player owner, int item, long amount, long price, long expires, long now) throws SQLException
	{
		final long[] id = new long[1];
		PhantomEscrow.run(con ->
		{
			final String born = PhantomEscrow.born(con, owner.getObjectId());
			PhantomEscrow.check(born != null, "no such customer");
			id[0] = PhantomEscrow.insert(con, "INSERT INTO l2hub_request (item,amount,price,owner,owner_name,born,state,created,expires) VALUES (?,?,?,?,?,?,?,?,?)", item, amount, price, owner.getObjectId(), owner.getName(), born, "NEW", now, expires);
		});
		return id[0];
	}

	/**
	 * Свести заявки с кассой после любого обрыва: деньги есть — заявка открыта, денег нет — её не было; сделка без открытой заявки — деньги назад.
	 * @return открытые сделки по номеру заявки
	 */
	static Map<Integer, Deal> mend(long now) throws SQLException
	{
		final Map<Integer, Deal> deals = new HashMap<>();
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			deals.put(deal.subject(), deal);
		}
		final List<Integer> alive = new ArrayList<>();
		for (Request request : open())
		{
			final int id = (int) request.id;
			if (!request.open)
			{
				final boolean held = deals.containsKey(id);
				PhantomEscrow.run(con -> PhantomEscrow.update(con, "UPDATE l2hub_request SET state=?,closed=? WHERE id=? AND state='NEW'", held ? "OPEN" : "VOID", held ? 0L : now, request.id));
				if (!held)
				{
					continue;
				}
			}
			alive.add(id);
		}
		for (Deal deal : List.copyOf(deals.values()))
		{
			if (!alive.contains(deal.subject()))
			{
				PhantomEscrow.settle(deal.id(), null, true, now);
				deals.remove(deal.subject());
			}
		}
		return deals;
	}

	/** Незакрытые заявки, старые первыми. */
	static List<Request> open() throws SQLException
	{
		final List<Request> requests = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			requests.clear();
			for (String state : new String[] { "OPEN", "NEW" })
			{
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,item,amount,price,owner,owner_name,created,expires FROM l2hub_request WHERE state=? ORDER BY id", state);
					ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						final long[] sum = got(con, rs.getLong(1));
						requests.add(new Request(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getLong(4), rs.getInt(5), rs.getString(6), "OPEN".equals(state), rs.getLong(7), rs.getLong(8), sum[0], (int) sum[1]));
					}
				}
			}
		});
		return requests;
	}

	/** @return сколько принесли и сколько строк ещё не оплачено */
	private static long[] got(Connection con, long job) throws SQLException
	{
		final long[] sum = new long[2];
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT amount,paid FROM l2hub_request_part WHERE job=? ORDER BY id", job);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				sum[0] += rs.getLong(1);
				sum[1] += rs.getInt(2) == 0 ? 1 : 0;
			}
		}
		return sum;
	}

	// ---------- Принесли ----------

	/** Вещь из сумки продавца — в заявку, по её цене. */
	static boolean bring(Player seller, Request request, Item stack, long count, long now)
	{
		return PhantomCompat.goods(seller, stack, count, 0, 0, con ->
		{
			final long price;
			final int owner;
			final String born;
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT state,item,amount,price,owner,born,expires FROM l2hub_request WHERE id=? FOR UPDATE", request.id);
				ResultSet rs = ps.executeQuery())
			{
				PhantomEscrow.check(rs.next() && "OPEN".equals(rs.getString(1)) && (rs.getLong(7) > now), "the request is closed");
				PhantomEscrow.check((rs.getInt(2) == stack.getId()) && (count > 0) && ((got(con, request.id)[0] + count) <= rs.getLong(3)), "the request does not need this much");
				price = Math.multiplyExact(count, rs.getLong(4));
				owner = rs.getInt(5);
				born = rs.getString(6);
			}
			PhantomEscrow.check(owner != seller.getObjectId(), "own request");
			final String sellerBorn = PhantomEscrow.born(con, seller.getObjectId());
			PhantomEscrow.check(sellerBorn != null, "no such seller");
			PhantomEscrow.insert(con, "INSERT INTO l2hub_request_part (job,item,amount,rest,price,paid,seller,seller_name,seller_born,owner,born,created) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)", request.id, stack.getId(), count, count, price, 0, seller.getObjectId(), seller.getName(), sellerBorn, owner, born, now);
		});
	}

	/** Заплатить всем, кто принёс и ещё не получил. */
	static void pay(long deal, long job, long now) throws SQLException
	{
		PhantomEscrow.settle(deal, (con, total) ->
		{
			lock(con, job);
			return unpaid(con, job);
		}, false, now);
	}

	/**
	 * Конец заявки: за принесённое — продавцам, остаток денег — хозяину. Кассу уже закрыли без нас — неоплаченные вещи возвращаются продавцам.
	 * @param deal 0 — сделки нет
	 */
	static void close(long deal, long job, long now) throws SQLException
	{
		final long paid = deal == 0 ? -1 : PhantomEscrow.settle(deal, (con, total) ->
		{
			lock(con, job);
			final List<Share> shares = unpaid(con, job);
			shut(con, job, now);
			return shares;
		}, true, now);
		if (paid < 0)
		{
			PhantomEscrow.run(con ->
			{
				lock(con, job);
				for (Part part : parts(con, job))
				{
					PhantomEscrow.update(con, "UPDATE l2hub_request_part SET owner=?,born=?,paid=1 WHERE id=? AND paid=0", part.seller, part.born, part.id);
				}
				shut(con, job, now);
			});
		}
		else if (paid == 0)
		{
			// Платить было некому: касса сделку не закрыла, остаток возвращаем отдельно. Обрыв здесь доделает mend.
			PhantomEscrow.settle(deal, null, true, now);
		}
	}

	private static void lock(Connection con, long job) throws SQLException
	{
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT state FROM l2hub_request WHERE id=? FOR UPDATE", job);
			ResultSet rs = ps.executeQuery())
		{
			PhantomEscrow.check(rs.next() && "OPEN".equals(rs.getString(1)), "the request is closed");
		}
	}

	private static void shut(Connection con, long job, long now) throws SQLException
	{
		PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_request SET state='DONE',closed=? WHERE id=? AND state='OPEN'", now, job) == 1, "the request has changed");
	}

	private record Part(long id, long price, int seller, String name, String born)
	{
	}

	/** Неоплаченные строки. */
	private static List<Part> parts(Connection con, long job) throws SQLException
	{
		final List<Part> parts = new ArrayList<>();
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,price,seller,seller_name,seller_born FROM l2hub_request_part WHERE job=? AND paid=0 ORDER BY id FOR UPDATE", job);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				parts.add(new Part(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getString(5)));
			}
		}
		return parts;
	}

	/** Отметить оплаченным и вернуть доли. Продавца удалили — платить некому, его доля вернётся хозяину заявки. */
	private static List<Share> unpaid(Connection con, long job) throws SQLException
	{
		final List<Share> shares = new ArrayList<>();
		for (Part part : parts(con, job))
		{
			PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_request_part SET paid=1 WHERE id=? AND paid=0", part.id) == 1, "already paid");
			if (part.born.equals(PhantomEscrow.born(con, part.seller)))
			{
				shares.add(new Share(part.seller, part.name, part.price));
			}
		}
		return shares;
	}

	// ---------- Выдача ----------

	static List<Due> waiting() throws SQLException
	{
		final List<Due> list = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			list.clear();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,job,owner,born,seller,item,rest FROM l2hub_request_part WHERE rest>0 AND paid=1 ORDER BY id");
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					list.add(new Due(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getInt(3) == rs.getInt(5), rs.getInt(6), rs.getLong(7)));
				}
			}
		});
		return list;
	}

	static boolean give(Player player, Due due, long count, long now)
	{
		return PhantomCompat.goods(player, null, 0, due.item, count, con ->
		{
			PhantomEscrow.check(due.born.equals(PhantomEscrow.born(con, player.getObjectId())), "not that character");
			PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_request_part SET rest=?,given=? WHERE id=? AND owner=? AND rest=?", due.rest - count, now, due.id, player.getObjectId(), due.rest) == 1, "already given");
		});
	}

	/** Раз в сутки: вещи удалённых персонажей закрыть, старые закрытые заявки без долгов убрать. */
	static void tidy(long now) throws SQLException
	{
		for (Due due : waiting())
		{
			PhantomEscrow.run(con ->
			{
				if (!due.born.equals(PhantomEscrow.born(con, due.owner)))
				{
					PhantomEscrow.update(con, "UPDATE l2hub_request_part SET gone=?,rest=0 WHERE id=? AND rest=? AND created<?", due.rest, due.id, due.rest, now - GONE_AFTER);
				}
			});
		}
		PhantomEscrow.run(con ->
		{
			final List<Long> closed = new ArrayList<>();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_request WHERE closed>0 AND closed<? ORDER BY id", now - KEEP);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					closed.add(rs.getLong(1));
				}
			}
			for (long job : closed)
			{
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_request_part WHERE job=? AND rest>0", job);
					ResultSet rs = ps.executeQuery())
				{
					if (rs.next())
					{
						continue;
					}
				}
				PhantomEscrow.update(con, "DELETE FROM l2hub_request_part WHERE job=?", job);
				PhantomEscrow.update(con, "DELETE FROM l2hub_request WHERE id=?", job);
			}
		});
	}
}