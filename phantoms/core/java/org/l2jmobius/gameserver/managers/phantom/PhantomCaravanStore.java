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
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravanModel.Man;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;

/**
 * L2Hub: книга каравана ({@link PhantomCaravan}). Адену держит касса {@link PhantomEscrow}, груз — эти таблицы, а вещи, которые ждут человека, — общая с заказами
 * {@code l2hub_craft_due} ({@link PhantomCraftChainStore}): номер работы там — минус номер партии, выдаёт их {@link PhantomCraftChain}.
 * <p>
 * Партия: NEW → взнос вкладчика → LOADED (вещь ушла от продавца) → PAID (продавцу назначено) → SOLD, BACK или GONE. Не вышло — VOID, деньги назад.
 * Рейс: LOAD → ROAD → MARKET → DONE, либо ROBBED, LOST, BACK. Каждый переход — одна транзакция под блокировкой строки, повтор ничего не меняет.
 * Обрыв посреди закупки или продажи доделывает {@link #mend}, обрыв посреди пути — {@link #back}. Все методы ходят в базу: только из рабочего потока и под {@link PhantomEscrow#DESK}.
 */
final class PhantomCaravanStore
{
	/** Закупка партии: платит вкладчик, получает продавец. */
	static final String CARGO = "cargo";
	/** Продажа партии в городе прибытия: платит покупатель, получают вкладчик и охрана. */
	static final String SALE = "carsale";

	static final String[] TABLES =
	{
		"CREATE TABLE IF NOT EXISTS l2hub_caravan (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, road VARCHAR(80) NOT NULL, driver VARCHAR(45) NOT NULL, state VARCHAR(8) NOT NULL, created BIGINT NOT NULL, ends BIGINT NOT NULL, closed BIGINT NOT NULL DEFAULT 0, KEY by_state (state)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_caravan_lot (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, trip BIGINT NOT NULL, item INT NOT NULL, amount BIGINT NOT NULL, cost BIGINT NOT NULL, owner INT NOT NULL, owner_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, seller INT NOT NULL, seller_name VARCHAR(45) NOT NULL, seller_born VARCHAR(10) NOT NULL, state VARCHAR(8) NOT NULL, KEY by_trip (trip), KEY by_state (state)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_caravan_man (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, trip BIGINT NOT NULL, who INT NOT NULL, name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, live INT NOT NULL, seconds BIGINT NOT NULL, most BIGINT NOT NULL, got BIGINT NOT NULL, KEY by_trip (trip)) ENGINE=InnoDB"
	};
	/** Сделку закрывает сама партия; запас — на случай, если механику выключат вместе со всем модулем. */
	private static final long DEAL_RESERVE = 30L * 86400000;
	private static final long KEEP = 30L * 86400000;
	private static final String[] OPEN =
	{
		"LOAD",
		"ROAD",
		"MARKET"
	};

	record Trip(long id, String road, String driver, String state, long created, long until)
	{
	}

	record Lot(long id, long trip, int item, long amount, long cost, int owner, String name, String born, int seller, String sellerName, String sellerBorn, String state)
	{
	}

	private PhantomCaravanStore()
	{
	}

	/** Последняя из наших таблиц: груз мог остаться от прошлого раза, даже если всё выключено. */
	static boolean exists() throws SQLException
	{
		final boolean[] found = new boolean[1];
		PhantomEscrow.run(con ->
		{
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?", "l2hub_caravan_man");
				ResultSet rs = ps.executeQuery())
			{
				found[0] = rs.next();
			}
		});
		return found[0];
	}

	static void create() throws SQLException
	{
		PhantomEscrow.create(PhantomCraftChainStore.TABLES);
		PhantomEscrow.create(TABLES);
	}

	// ---------- Закупка ----------

	static long start(String road, String driver, long now) throws SQLException
	{
		final long[] id = new long[1];
		PhantomEscrow.run(con -> id[0] = PhantomEscrow.insert(con, "INSERT INTO l2hub_caravan (road,driver,state,created,ends) VALUES (?,?,?,?,?)", road, driver, "LOAD", now, 0L));
		return id[0];
	}

	/**
	 * Купить партию у пешки на деньги вкладчика.
	 * @param stack стопка продавца, из неё уходит {@code amount}
	 * @return партия в караване; иначе у всех всё осталось как было
	 */
	static boolean buy(long trip, Player owner, Player seller, Item stack, long amount, long cost, String name, long now) throws SQLException
	{
		final long[] id = new long[1];
		final int item = stack.getId();
		PhantomEscrow.run(con ->
		{
			final String born = PhantomEscrow.born(con, owner.getObjectId());
			final String sellerBorn = PhantomEscrow.born(con, seller.getObjectId());
			PhantomEscrow.check((born != null) && (sellerBorn != null) && (amount > 0) && (cost > 0), "a bad lot");
			PhantomEscrow.check("LOAD".equals(state(con, trip)), "the caravan is closed");
			id[0] = PhantomEscrow.insert(con, "INSERT INTO l2hub_caravan_lot (trip,item,amount,cost,owner,owner_name,born,seller,seller_name,seller_born,state) VALUES (?,?,?,?,?,?,?,?,?,?,?)", trip, item, amount, cost, owner.getObjectId(), owner.getName(), born, seller.getObjectId(), seller.getName(), sellerBorn, "NEW");
		});
		final long lot = id[0];
		PhantomEscrow.hold(owner, cost, CARGO, (int) lot, name, now + DEAL_RESERVE, now);
		if (deals(CARGO).containsKey((int) lot))
		{
			PhantomCompat.goods(seller, stack, amount, 0, 0, con -> move(con, lot, "NEW", "LOADED"));
		}
		// Ответы кассы могли потеряться: что вышло на самом деле, знает база.
		mend(now);
		return lots("PAID").stream().anyMatch(one -> one.id() == lot);
	}

	/** Привести партии и сделки в порядок после любого обрыва. Рейсы не трогает. */
	static void mend(long now) throws SQLException
	{
		for (Lot lot : lots("NEW"))
		{
			PhantomEscrow.run(con -> move(con, lot.id(), "NEW", "VOID"));
		}
		final Map<Integer, Deal> cargo = deals(CARGO);
		for (Lot lot : lots("LOADED"))
		{
			final Deal deal = cargo.remove((int) lot.id());
			if (deal != null)
			{
				pay(deal.id(), lot, now);
				continue;
			}
			// Денег за вещь нет, а сама она уже у нас: возвращаем продавцу.
			PhantomEscrow.run(con ->
			{
				move(con, lot.id(), "LOADED", "BACK");
				due(con, lot, lot.seller(), lot.sellerName(), lot.sellerBorn(), lot.amount(), now);
			});
		}
		for (Deal deal : cargo.values())
		{
			PhantomEscrow.settle(deal.id(), null, true, now);
		}
		// Продажа, которая не дошла до конца: вещь ещё у каравана, деньги — покупателю.
		for (Deal deal : deals(SALE).values())
		{
			PhantomEscrow.settle(deal.id(), null, true, now);
		}
	}

	private static void pay(long deal, Lot lot, long now) throws SQLException
	{
		final long paid = PhantomEscrow.settle(deal, (con, total) -> lot.sellerBorn().equals(PhantomEscrow.born(con, lot.seller())) ? List.of(new Share(lot.seller(), lot.sellerName(), total)) : List.of(), true, now, con -> move(con, lot.id(), "LOADED", "PAID"));
		if (paid == 0)
		{
			// Продавца удалили: вещь вкладчику досталась даром, взнос назад.
			PhantomEscrow.run(con -> move(con, lot.id(), "LOADED", "PAID"));
			PhantomEscrow.settle(deal, null, true, now);
		}
	}

	// ---------- Исход пути ----------

	/** Вышел. Зовут каждый проход, пока караван в пути: уже вышел или закрыт — ничего не меняет. */
	static void depart(long trip) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			if ("LOAD".equals(state(con, trip)))
			{
				turn(con, trip, "LOAD", "ROAD", 0);
			}
		});
	}

	/** Довезли: груз на продажу до {@code until}, охрана записана в долю. */
	static void arrive(long trip, List<Man> guards, long until) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			if (!"ROAD".equals(state(con, trip)))
			{
				return;
			}
			for (Man man : guards)
			{
				final String born = PhantomEscrow.born(con, man.who());
				if (born != null)
				{
					PhantomEscrow.insert(con, "INSERT INTO l2hub_caravan_man (trip,who,name,born,live,seconds,most,got) VALUES (?,?,?,?,?,?,?,?)", trip, man.who(), man.name(), born, man.live() ? 1 : 0, man.seconds(), man.cap(), 0L);
				}
			}
			PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_caravan SET state='MARKET',ends=? WHERE id=? AND state='ROAD'", until, trip) == 1, "the caravan has changed");
		});
	}

	/** Ограбили: доля груза — грабителям, остальное пропало, деньги вкладчиков потеряны. */
	static void rob(long trip, List<Man> robbers, int percent, long now) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			if (!"ROAD".equals(state(con, trip)))
			{
				return;
			}
			final Map<Integer, Man> people = new HashMap<>();
			final Map<Integer, String> born = new HashMap<>();
			for (Man man : robbers)
			{
				final String day = PhantomEscrow.born(con, man.who());
				if (day != null)
				{
					people.put(man.who(), man);
					born.put(man.who(), day);
				}
			}
			final List<Man> alive = robbers.stream().filter(man -> people.containsKey(man.who())).toList();
			final Map<Integer, Long> taken = new HashMap<>();
			for (Lot lot : lots(con, trip, "PAID"))
			{
				if (!alive.isEmpty())
				{
					for (Map.Entry<Integer, Long> loot : PhantomCaravanModel.loot(lot.amount(), percent, lot.cost() / lot.amount(), alive, taken).entrySet())
					{
						due(con, lot, loot.getKey(), people.get(loot.getKey()).name(), born.get(loot.getKey()), loot.getValue(), now);
					}
				}
				move(con, lot.id(), "PAID", "GONE");
			}
			turn(con, trip, "ROAD", "ROBBED", now);
		});
	}

	/** Возница погиб не от грабителей: груз пропал. */
	static void lose(long trip, long now) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			if ("ROAD".equals(state(con, trip)))
			{
				for (Lot lot : lots(con, trip, "PAID"))
				{
					move(con, lot.id(), "PAID", "GONE");
				}
				turn(con, trip, "ROAD", "LOST", now);
			}
		});
	}

	/** Рейса не вышло или торг закончен: что не продано, — вкладчикам. */
	static void back(long trip, long now) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			final String state = state(con, trip);
			if (!List.of(OPEN).contains(state))
			{
				return;
			}
			for (Lot lot : lots(con, trip, "PAID"))
			{
				due(con, lot, lot.owner(), lot.name(), lot.born(), lot.amount(), now);
				move(con, lot.id(), "PAID", "BACK");
			}
			turn(con, trip, state, "MARKET".equals(state) ? "DONE" : "BACK", now);
		});
	}

	// ---------- Продажа ----------

	/**
	 * Партия целиком одному покупателю. Вещь, выручка вкладчику и доли охраны — одной транзакцией кассы.
	 * @param percent доля охраны в прибыли
	 * @return продано
	 */
	static boolean sell(Lot lot, Player buyer, long price, int percent, String name, long now) throws SQLException
	{
		if (lots("PAID").stream().noneMatch(one -> one.id() == lot.id()))
		{
			return false;
		}
		PhantomEscrow.hold(buyer, price, SALE, (int) lot.id(), name, now + DEAL_RESERVE, now);
		final Deal deal = deals(SALE).get((int) lot.id());
		if (deal == null)
		{
			return false;
		}
		PhantomEscrow.settle(deal.id(), (con, total) ->
		{
			PhantomEscrow.check(lots(con, lot.trip(), "PAID").stream().anyMatch(one -> one.id() == lot.id()), "the lot is gone");
			final List<Share> shares = new ArrayList<>();
			long left = total;
			for (Map.Entry<Integer, Long> pay : reward(con, lot, total, percent).entrySet())
			{
				shares.add(new Share(pay.getKey(), people(con, lot.trip()).stream().filter(man -> man.who() == pay.getKey()).findFirst().orElseThrow().name(), pay.getValue()));
				left -= pay.getValue();
			}
			// Вкладчика удалили: его выручка вернётся покупателю.
			if (lot.born().equals(PhantomEscrow.born(con, lot.owner())))
			{
				shares.add(new Share(lot.owner(), lot.name(), left));
			}
			return shares;
		}, true, now, con ->
		{
			for (Map.Entry<Integer, Long> pay : reward(con, lot, deal.total(), percent).entrySet())
			{
				final long got = got(con, lot.trip()).getOrDefault(pay.getKey(), 0L);
				PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_caravan_man SET got=? WHERE trip=? AND who=? AND got=?", got + pay.getValue(), lot.trip(), pay.getKey(), got) == 1, "the guard has changed");
			}
			move(con, lot.id(), "PAID", "SOLD");
			due(con, lot, buyer.getObjectId(), buyer.getName(), PhantomEscrow.born(con, buyer.getObjectId()), lot.amount(), now);
		});
		mend(now);
		return lots("PAID").stream().noneMatch(one -> one.id() == lot.id());
	}

	private static Map<Integer, Long> reward(Connection con, Lot lot, long total, int percent) throws SQLException
	{
		final List<Man> guards = new ArrayList<>();
		for (Man man : people(con, lot.trip()))
		{
			if (man.seconds() > 0)
			{
				guards.add(man);
			}
		}
		return PhantomCaravanModel.pay(total - lot.cost(), percent, guards, got(con, lot.trip()));
	}

	/** Охрана рейса; удалённых персонажей нет. */
	private static List<Man> people(Connection con, long trip) throws SQLException
	{
		final List<Man> people = new ArrayList<>();
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT who,name,born,live,seconds,most FROM l2hub_caravan_man WHERE trip=? ORDER BY id", trip);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				if (rs.getString(3).equals(PhantomEscrow.born(con, rs.getInt(1))))
				{
					people.add(new Man(rs.getInt(1), rs.getString(2), rs.getInt(4) != 0, rs.getLong(5), rs.getLong(6)));
				}
			}
		}
		return people;
	}

	private static Map<Integer, Long> got(Connection con, long trip) throws SQLException
	{
		final Map<Integer, Long> got = new HashMap<>();
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT who,got FROM l2hub_caravan_man WHERE trip=? ORDER BY id FOR UPDATE", trip);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				got.put(rs.getInt(1), rs.getLong(2));
			}
		}
		return got;
	}

	// ---------- Чтение ----------

	/** Незакрытые рейсы, старые первыми. */
	static List<Trip> trips() throws SQLException
	{
		final List<Trip> trips = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			trips.clear();
			for (String state : OPEN)
			{
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id,road,driver,created,ends FROM l2hub_caravan WHERE state=? ORDER BY id", state);
					ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						trips.add(new Trip(rs.getLong(1), rs.getString(2), rs.getString(3), state, rs.getLong(4), rs.getLong(5)));
					}
				}
			}
		});
		return trips;
	}

	/** Когда вышел последний караван; 0 — ни разу. */
	static long last() throws SQLException
	{
		final long[] last = new long[1];
		PhantomEscrow.run(con ->
		{
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT created FROM l2hub_caravan ORDER BY id");
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					last[0] = Math.max(last[0], rs.getLong(1));
				}
			}
		});
		return last[0];
	}

	static List<Lot> lots(String state) throws SQLException
	{
		final List<Lot> lots = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			lots.clear();
			read(con, lots, "SELECT id,trip,item,amount,cost,owner,owner_name,born,seller,seller_name,seller_born,state FROM l2hub_caravan_lot WHERE state=? ORDER BY id", state);
		});
		return lots;
	}

	private static List<Lot> lots(Connection con, long trip, String state) throws SQLException
	{
		final List<Lot> lots = new ArrayList<>();
		read(con, lots, "SELECT id,trip,item,amount,cost,owner,owner_name,born,seller,seller_name,seller_born,state FROM l2hub_caravan_lot WHERE trip=? AND state=? ORDER BY id FOR UPDATE", trip, state);
		return lots;
	}

	private static void read(Connection con, List<Lot> lots, String sql, Object... values) throws SQLException
	{
		try (PreparedStatement ps = PhantomEscrow.prepare(con, sql, values);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				lots.add(new Lot(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getLong(4), rs.getLong(5), rs.getInt(6), rs.getString(7), rs.getString(8), rs.getInt(9), rs.getString(10), rs.getString(11), rs.getString(12)));
			}
		}
	}

	private static Map<Integer, Deal> deals(String kind) throws SQLException
	{
		final Map<Integer, Deal> deals = new HashMap<>();
		for (Deal deal : PhantomEscrow.open(kind))
		{
			deals.put(deal.subject(), deal);
		}
		return deals;
	}

	// ---------- Шаги ----------

	private static String state(Connection con, long trip) throws SQLException
	{
		try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT state FROM l2hub_caravan WHERE id=? FOR UPDATE", trip);
			ResultSet rs = ps.executeQuery())
		{
			return rs.next() ? rs.getString(1) : "";
		}
	}

	private static void turn(Connection con, long trip, String from, String to, long closed) throws SQLException
	{
		PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_caravan SET state=?,closed=? WHERE id=? AND state=?", to, closed, trip, from) == 1, "the caravan has changed");
	}

	private static void move(Connection con, long lot, String from, String to) throws SQLException
	{
		PhantomEscrow.check(PhantomEscrow.update(con, "UPDATE l2hub_caravan_lot SET state=? WHERE id=? AND state=?", to, lot, from) == 1, "the lot has changed");
	}

	private static void due(Connection con, Lot lot, int owner, String name, String born, long amount, long now) throws SQLException
	{
		PhantomCraftChainStore.due(con, -lot.id(), owner, name, born, "BACK", lot.item(), amount, now);
	}

	/** Раз в сутки: старые закрытые рейсы, по которым всё выдано, убрать. */
	static void tidy(long now) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			final List<Long> closed = new ArrayList<>();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_caravan WHERE closed>0 AND closed<? ORDER BY id", now - KEEP);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					closed.add(rs.getLong(1));
				}
			}
			for (long trip : closed)
			{
				final List<Long> lots = new ArrayList<>();
				try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_caravan_lot WHERE trip=? ORDER BY id", trip);
					ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						lots.add(rs.getLong(1));
					}
				}
				boolean waits = false;
				for (long lot : lots)
				{
					try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT id FROM l2hub_craft_due WHERE job=? AND rest>0", -lot);
						ResultSet rs = ps.executeQuery())
					{
						waits |= rs.next();
					}
				}
				if (waits)
				{
					continue;
				}
				for (long lot : lots)
				{
					PhantomEscrow.update(con, "DELETE FROM l2hub_craft_due WHERE job=?", -lot);
				}
				PhantomEscrow.update(con, "DELETE FROM l2hub_caravan_man WHERE trip=?", trip);
				PhantomEscrow.update(con, "DELETE FROM l2hub_caravan_lot WHERE trip=?", trip);
				PhantomEscrow.update(con, "DELETE FROM l2hub_caravan WHERE id=?", trip);
			}
		});
	}
}
