// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Need;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;

/**
 * L2Hub: книга заказов производства ({@link PhantomCraftChain}). Адену держит касса {@link PhantomEscrow}, сырьё и готовые вещи — эти таблицы.
 * <p>
 * Шаги, каждый одной транзакцией InnoDB:
 * <ol>
 * <li>{@link #create} — запись NEW; {@link PhantomEscrow#hold} — аванс; {@link #mend} — OPEN, если аванс дошёл, иначе VOID;</li>
 * <li>{@link #supply}, {@link #buy} — сырьё (или адена за него) уходит из сумки в резерв вместе со строкой «сдано, не оплачено»;</li>
 * <li>{@link #pay} — «оплачено» и строка «ждёт» кассы;</li>
 * <li>{@link #make} — заказ MADE, оплата последнего сырья, плата мастеру, готовая вещь в «ждёт» заказчика, остаток аванса — назад; или {@link #back} — заказ BACK, сырьё в «ждёт»;</li>
 * <li>{@link #give} — вещь из «ждёт» в сумку.</li>
 * </ol>
 * Вещь в любой миг числится ровно в одном месте: сумка, резерв заказа, «ждёт». Обрыв между шагами доделывает следующий проход, повтор шага ничего не меняет: состояние проверяется под блокировкой.
 * Все методы ходят в базу: только из рабочего потока.
 */
final class PhantomCraftChainStore
{
	static final String KIND = "craft";

	static final String[] TABLES =
	{
		"CREATE TABLE IF NOT EXISTS l2hub_craft_order (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, recipe INT NOT NULL, product INT NOT NULL, amount BIGINT NOT NULL, customer INT NOT NULL, customer_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, needs VARCHAR(1000) NOT NULL, fee BIGINT NOT NULL, state VARCHAR(8) NOT NULL, maker INT NOT NULL, maker_name VARCHAR(45) NOT NULL, taken BIGINT NOT NULL, created BIGINT NOT NULL, expires BIGINT NOT NULL, closed BIGINT NOT NULL DEFAULT 0, KEY by_state (state)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_craft_part (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, job BIGINT NOT NULL, item INT NOT NULL, amount BIGINT NOT NULL, price BIGINT NOT NULL, owner INT NOT NULL, owner_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, paid INT NOT NULL, created BIGINT NOT NULL, KEY by_job (job)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_craft_due (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, job BIGINT NOT NULL, owner INT NOT NULL, owner_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, reason VARCHAR(8) NOT NULL, item INT NOT NULL, amount BIGINT NOT NULL, rest BIGINT NOT NULL, gone BIGINT NOT NULL DEFAULT 0, created BIGINT NOT NULL, given BIGINT NOT NULL DEFAULT 0, KEY by_job (job), KEY by_rest (rest)) ENGINE=InnoDB"
	};
	/** Сделка кассы живёт дольше заказа: её закрывает сам заказ, а этот запас — на случай, если механику выключат вместе со всем модулем. */
	static final long DEAL_RESERVE = 30L * 86400000;
	private static final long KEEP = 60L * 86400000;
	private static final long GONE_AFTER = 86400000;

	/** Открытый заказ и что по нему уже сдано. */
	record Order(long id, int recipe, int product, long amount, int customer, String name, Map<Integer, Need> needs, long fee, boolean open, int maker, String makerName, long taken, long created, long expires, Map<Integer, Long> have, int unpaid, long last, String born)
	{
		long missing(int item)
		{
			final Need need = needs.get(item);
			return need == null ? 0 : need.count() - have.getOrDefault(item, 0L);
		}

		/** Сырьё принёс сам заказчик, а делает живой мастер ({@link PhantomPlayerCrafter}): чужого сюда не сдают. */
		boolean carried()
		{
			return needs.values().stream().allMatch(need -> need.top() == 0);
		}

		boolean full()
		{
			return needs.keySet().stream().allMatch(item -> missing(item) <= 0);
		}
	}

	/** Вещь ждёт человека. */
	record Due(long id, long job, int owner, String born, boolean back, int item, long rest)
	{
	}

	private PhantomCraftChainStore()
	{
	}

	/** Последняя из наших таблиц: заказы могли остаться от прошлого раза, даже если всё выключено. */
	static boolean exists() throws SQLException
	{
		final boolean[] found = new boolean[1];
		PhantomEscrow.run(con ->
		{
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?", "l2hub_craft_due");
				ResultSet rs = ps.executeQuery())
			{
				found[0] = rs.next();
			}
		});
		return found[0];
	}

	// ---------- Заказ ----------

	/** Запись до аванса: по ней после обрыва видно, чьи деньги лежат в кассе. */
	static long create(Player customer, int recipe, int product, long amount, Map<Integer, Need> needs, long fee, long expires, long now) throws SQLException
	{
		final long[] id = new long[1];
		PhantomEscrow.run(con ->
		{
			final String born = PhantomEscrow.born(con, customer.getObjectId());
			PhantomEscrow.check(born != null, "no such customer");
			id[0] = insert(con, "INSERT INTO l2hub_craft_order (recipe,product,amount,customer,customer_name,born,needs,fee,state,maker,maker_name,taken,created,expires) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", recipe, product, amount, customer.getObjectId(), customer.getName(), born, PhantomCraftChainModel.pack(needs), fee, "NEW", 0, "", 0L, now, expires);
		});
		return id[0];
	}

	/**
	 * Свести заказы с кассой после любого обрыва: аванс есть — заказ открыт, аванса нет — его не было; сделка без открытого заказа — деньги назад.
	 * @return открытые сделки по номеру заказа
	 */
	static Map<Integer, Deal> mend(long now) throws SQLException
	{
		final Map<Integer, Deal> deals = new HashMap<>();
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			deals.put(deal.subject(), deal);
		}
		final List<Integer> alive = new ArrayList<>();
		for (Order order : open())
		{
			final int id = (int) order.id;
			if (!order.open)
			{
				final boolean held = deals.containsKey(id);
				PhantomEscrow.run(con -> PhantomEscrow.update(con, "UPDATE l2hub_craft_order SET state=?,closed=? WHERE id=? AND state='NEW'", held ? "OPEN" : "VOID", held ? 0L : now, order.id));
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

	/** Незакрытые заказы, старые первыми. */
	static List<Order> open() throws SQLException
	{
		final List<Order> orders = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			orders.clear();
			for (String state : new String[] { "OPEN", "NEW" })
			{
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,recipe,product,amount,customer,customer_name,needs,fee,maker,maker_name,taken,created,expires,born FROM l2hub_craft_order WHERE state=? ORDER BY id", state);
					ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						final Map<Integer, Long> have = new HashMap<>();
						final long[] rest = new long[2];
						parts(con, rs.getLong(1), have, rest);
						orders.add(new Order(rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getLong(4), rs.getInt(5), rs.getString(6), PhantomCraftChainModel.unpack(rs.getString(7)), rs.getLong(8), "OPEN".equals(state), rs.getInt(9), rs.getString(10), rs.getLong(11), rs.getLong(12), rs.getLong(13), have, (int) rest[0], rest[1], rs.getString(14)));
					}
				}
			}
		});
		return orders;
	}

	/** @param rest сюда — сколько строк не оплачено и когда сдали последнее */
	private static void parts(Connection con, long job, Map<Integer, Long> have, long[] rest) throws SQLException
	{
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT item,amount,paid,created FROM l2hub_craft_part WHERE job=? ORDER BY id", job);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				have.merge(rs.getInt(1), rs.getLong(2), Long::sum);
				rest[0] += rs.getInt(3) == 0 ? 1 : 0;
				rest[1] = Math.max(rest[1], rs.getLong(4));
			}
		}
	}

	/** Для доброго имени в момент расчёта. Участники могли уйти, а номер удалённого героя мог достаться другому. */
	static Map<Integer, String> accounts(Order order) throws SQLException
	{
		final Map<Integer, String> result = new HashMap<>();
		PhantomEscrow.run(con ->
		{
			for (int id : new int[] { order.maker(), order.customer() })
			{
				final boolean buyer = id == order.customer();
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT char_name,account_name,createDate FROM characters WHERE charId=?", id);
					ResultSet rs = ps.executeQuery())
				{
					if (rs.next() && (buyer ? order.name() : order.makerName()).equalsIgnoreCase(rs.getString(1)) && (!buyer || order.born().equals(rs.getString(3))))
					{
						result.put(id, rs.getString(2));
					}
				}
			}
		});
		return result;
	}

	/** Мастер взялся (или отдал заказ: {@code maker} — {@code null}). */
	static void assign(long id, Player maker, long now) throws SQLException
	{
		PhantomEscrow.run(con -> PhantomEscrow.update(con, "UPDATE l2hub_craft_order SET maker=?,maker_name=?,taken=? WHERE id=? AND state='OPEN'", maker == null ? 0 : maker.getObjectId(), maker == null ? "" : maker.getName(), now, id));
	}

	// ---------- Сырьё ----------

	/**
	 * Сырьё из сумки — в резерв заказа.
	 * @param price сколько за всё; 0 — заказчик сдаёт своё
	 */
	static boolean supply(Player player, Order order, Item stack, long count, long price, long now)
	{
		return PhantomCompat.goods(player, stack, count, 0, 0, con -> part(con, order.id, player, stack.getId(), count, price, now));
	}

	/** Недостающее у торговца: адена из сумки, сырьё сразу в резерв. */
	static boolean buy(Player player, Order order, int item, long count, long cost, long price, long now)
	{
		return PhantomCompat.wallet(player, -cost, con -> part(con, order.id, player, item, count, price, now));
	}

	private static void part(Connection con, long job, Player player, int item, long count, long price, long now) throws SQLException
	{
		final Need need = lock(con, job).get(item);
		final Map<Integer, Long> have = new HashMap<>();
		parts(con, job, have, new long[2]);
		PhantomEscrow.check((need != null) && (count > 0) && ((have.getOrDefault(item, 0L) + count) <= need.count()), "the order does not need this much");
		PhantomEscrow.check((price >= 0) && (price <= Math.multiplyExact(count, need.top())), "too expensive for the order");
		final String born = PhantomEscrow.born(con, player.getObjectId());
		PhantomEscrow.check(born != null, "no such supplier");
		insert(con, "INSERT INTO l2hub_craft_part (job,item,amount,price,owner,owner_name,born,paid,created) VALUES (?,?,?,?,?,?,?,?,?)", job, item, count, price, player.getObjectId(), player.getName(), born, price == 0 ? 1 : 0, now);
	}

	/** Заплатить всем, кто сдал и ещё не получил: деньги переходят в «ждёт» кассы. */
	static void pay(long deal, long job, long now) throws SQLException
	{
		PhantomEscrow.settle(deal, (con, total) ->
		{
			lock(con, job);
			return unpaid(con, job);
		}, false, now);
	}

	/** Состав открытого заказа под блокировкой; закрыт — отказ всей транзакции. */
	private static Map<Integer, Need> lock(Connection con, long job) throws SQLException
	{
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT state,needs FROM l2hub_craft_order WHERE id=? FOR UPDATE", job);
			ResultSet rs = ps.executeQuery())
		{
			PhantomEscrow.check(rs.next() && "OPEN".equals(rs.getString(1)), "the order is closed");
			return PhantomCraftChainModel.unpack(rs.getString(2));
		}
	}

	/** Неоплаченные поставки: отметить и вернуть доли. Поставщика удалили — платить некому, его доля вернётся заказчику. */
	private static List<Share> unpaid(Connection con, long job) throws SQLException
	{
		final List<Share> shares = new ArrayList<>();
		for (Part part : list(con, job))
		{
			if (!part.paid)
			{
				PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_craft_part SET paid=1 WHERE id=? AND paid=0", part.id) == 1, "already paid");
				if (part.born.equals(PhantomEscrow.born(con, part.owner)))
				{
					shares.add(new Share(part.owner, part.name, part.price));
				}
			}
		}
		return shares;
	}

	private record Part(long id, int item, long amount, long price, int owner, String name, String born, boolean paid)
	{
	}

	private static List<Part> list(Connection con, long job) throws SQLException
	{
		final List<Part> parts = new ArrayList<>();
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,item,amount,price,owner,owner_name,born,paid FROM l2hub_craft_part WHERE job=? ORDER BY id FOR UPDATE", job);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				parts.add(new Part(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getLong(4), rs.getInt(5), rs.getString(6), rs.getString(7), rs.getInt(8) != 0));
			}
		}
		return parts;
	}

	// ---------- Исход ----------

	/**
	 * Изготовить: резерв потрачен, готовая вещь ждёт заказчика, мастеру — плата.
	 * @return сделано; {@code false} — сделка кассы уже закрыта, ничего не изменилось
	 */
	static boolean make(long deal, long job, Player maker, long now) throws SQLException
	{
		return make(deal, job, maker, true, now);
	}

	/** @param made {@code false} — шанс не выпал: сырьё сгорело, работа оплачена, вещи нет */
	static boolean make(long deal, long job, Player maker, boolean made, long now) throws SQLException
	{
		return PhantomEscrow.settle(deal, (con, total) ->
		{
			final Map<Integer, Need> needs = lock(con, job);
			final Map<Integer, Long> have = new HashMap<>();
			parts(con, job, have, new long[2]);
			for (Map.Entry<Integer, Need> need : needs.entrySet())
			{
				PhantomEscrow.check(have.getOrDefault(need.getKey(), 0L) == need.getValue().count(), "not all materials are here");
			}
			final List<Share> shares = unpaid(con, job);
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT customer,customer_name,born,product,amount,fee FROM l2hub_craft_order WHERE id=?", job);
				ResultSet rs = ps.executeQuery())
			{
				rs.next();
				if (made)
				{
					due(con, job, rs.getInt(1), rs.getString(2), rs.getString(3), "MADE", rs.getInt(4), rs.getLong(5), now);
				}
				if (rs.getLong(6) > 0)
				{
					shares.add(new Share(maker.getObjectId(), maker.getName(), rs.getLong(6)));
				}
			}
			PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_craft_order SET state=?,maker=?,maker_name=?,closed=? WHERE id=? AND state='OPEN'", made ? "MADE" : "BURNT", maker.getObjectId(), maker.getName(), now, job) == 1, "the order has changed");
			return shares;
		}, true, now) >= 0;
	}

	/**
	 * Отмена или срок: сдатчикам — за сданное, заказчику — сырьё и остаток аванса. Кассу уже закрыли без нас — неоплаченное сырьё возвращается сдатчикам.
	 * @param deal 0 — сделки нет
	 */
	static void back(long deal, long job, long now) throws SQLException
	{
		final long paid = deal == 0 ? -1 : PhantomEscrow.settle(deal, (con, total) ->
		{
			lock(con, job);
			final List<Share> shares = unpaid(con, job);
			close(con, job, now);
			return shares;
		}, true, now);
		if (paid < 0)
		{
			PhantomEscrow.run(con ->
			{
				lock(con, job);
				close(con, job, now);
			});
		}
		else if (paid == 0)
		{
			// Платить было некому: касса сделку не закрыла, остаток возвращаем отдельно. Обрыв здесь доделает mend.
			PhantomEscrow.settle(deal, null, true, now);
		}
	}

	private static void close(Connection con, long job, long now) throws SQLException
	{
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT customer,customer_name,born FROM l2hub_craft_order WHERE id=?", job);
			ResultSet rs = ps.executeQuery())
		{
			rs.next();
			for (Part part : list(con, job))
			{
				due(con, job, part.paid ? rs.getInt(1) : part.owner, part.paid ? rs.getString(2) : part.name, part.paid ? rs.getString(3) : part.born, "BACK", part.item, part.amount, now);
			}
		}
		PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_craft_order SET state='BACK',closed=? WHERE id=? AND state='OPEN'", now, job) == 1, "the order has changed");
	}

	// ---------- Выдача ----------

	static void due(Connection con, long job, int owner, String name, String born, String reason, int item, long amount, long now) throws SQLException
	{
		insert(con, "INSERT INTO l2hub_craft_due (job,owner,owner_name,born,reason,item,amount,rest,created) VALUES (?,?,?,?,?,?,?,?,?)", job, owner, name, born, reason, item, amount, amount, now);
	}

	static List<Due> waiting() throws SQLException
	{
		final List<Due> list = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			list.clear();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,job,owner,born,reason,item,rest FROM l2hub_craft_due WHERE rest>0 ORDER BY id");
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					list.add(new Due(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), "BACK".equals(rs.getString(5)), rs.getInt(6), rs.getLong(7)));
				}
			}
		});
		return list;
	}

	/**
	 * Вещь из «ждёт» в сумку. Распечатка — той же транзакцией: адена кузнецу уходит, вещь приходит уже распечатанной.
	 * @param count сколько из ожидающего
	 * @param item что выдать: сама вещь или распечатанная
	 * @param adena стопка адены, если платим за распечатку
	 * @param unseal её цена; 0 — без распечатки
	 */
	static boolean give(Player player, Due due, long count, int item, Item adena, long unseal, long now)
	{
		if ((unseal > 0) && (adena == null))
		{
			return false;
		}
		return PhantomCompat.goods(player, unseal > 0 ? adena : null, unseal, item, count, con ->
		{
			PhantomEscrow.check(due.born.equals(PhantomEscrow.born(con, player.getObjectId())), "not that character");
			PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_craft_due SET rest=?,given=? WHERE id=? AND owner=? AND rest=?", due.rest - count, now, due.id, player.getObjectId(), due.rest) == 1, "already given");
		});
	}

	/** Раз в сутки: вещи удалённых персонажей закрыть, старые закрытые заказы без долгов убрать. */
	static void tidy(long now) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			final List<Due> old = new ArrayList<>();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,job,owner,born,reason,item,rest FROM l2hub_craft_due WHERE rest>0 AND created<? ORDER BY id", now - GONE_AFTER);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					old.add(new Due(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), false, rs.getInt(6), rs.getLong(7)));
				}
			}
			for (Due due : old)
			{
				if (!due.born.equals(PhantomEscrow.born(con, due.owner)))
				{
					PhantomEscrow.update(con, "UPDATE l2hub_craft_due SET gone=?,rest=0 WHERE id=? AND rest=?", due.rest, due.id, due.rest);
				}
			}
		});
		PhantomEscrow.run(con ->
		{
			final List<Long> closed = new ArrayList<>();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_craft_order WHERE closed>0 AND closed<? ORDER BY id", now - KEEP);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					closed.add(rs.getLong(1));
				}
			}
			for (long job : closed)
			{
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_craft_due WHERE job=? AND rest>0", job);
					ResultSet rs = ps.executeQuery())
				{
					if (rs.next())
					{
						continue;
					}
				}
				PhantomEscrow.update(con, "DELETE FROM l2hub_craft_due WHERE job=?", job);
				PhantomEscrow.update(con, "DELETE FROM l2hub_craft_part WHERE job=?", job);
				PhantomEscrow.update(con, "DELETE FROM l2hub_craft_order WHERE id=?", job);
			}
		});
	}

	private static long insert(Connection con, String sql, Object... values) throws SQLException
	{
		try (PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS))
		{
			ps.setQueryTimeout(5);
			for (int i = 0; i < values.length; i++)
			{
				ps.setObject(i + 1, values[i]);
			}
			PhantomEscrow.check(ps.executeUpdate() == 1, "not inserted");
			try (ResultSet rs = ps.getGeneratedKeys())
			{
				PhantomEscrow.check(rs.next(), "no key");
				return rs.getLong(1);
			}
		}
	}
}
