// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/**
 * L2Hub: резерв оплаты — общая касса сделок между людьми и пешками (награда за голову, поручение напарнику, услуги).
 * Адена уходит из сумки плательщика и числится за сделкой в базе мира, пока у неё не появится ровно один исход: выплата или возврат.
 * <p>
 * Путь денег — три шага, каждый одной транзакцией InnoDB:
 * <ol>
 * <li>взнос ({@link #hold}): строка адены плательщика и строка взноса {@code l2hub_escrow_part};</li>
 * <li>расчёт ({@link #settle}): остаток взносов переходит в строки «кому сколько ждёт» {@code l2hub_escrow_due} — получателям и, при закрытии, назад каждому плательщику.
 * Адены в сумках этот шаг не касается, поэтому люди могут быть вне игры;</li>
 * <li>выдача ({@link #payOut}): строка «ждёт» и строка адены получателя. Получатель вне игры, занят или упёрся в предел адены — остаток ждёт дальше.</li>
 * </ol>
 * В любой момент деньги числятся ровно в одном месте: сумка, взнос или «ждёт». Обрыв между шагами их не теряет: следующий проход {@link #sweep} читает базу и продолжает.
 * Повторный расчёт закрытой сделки невозможен: её состояние меняется под блокировкой в той же транзакции.
 * <p>
 * Все методы, кроме {@link #supported}, ходят в базу: звать только из рабочего потока, не из тика. Одновременно работает один поток: проход каждого вида сделок держит {@link #DESK}.
 * Срок — настоящие часы: простой сервера считается.
 */
final class PhantomEscrow
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEscrow.class.getName());

	/** Окошко кассы: виды сделок ходят к ней по одному. Замок берётся до замков игроков, не наоборот. */
	static final Object DESK = new Object();
	/** Получатель — торговец: эта часть ушла из мира за товар. */
	static final int SHOP = 0;
	/** Вид сделки → что сказать получателю. */
	private static final Map<String, Function<Paid, String>> VOICES = new ConcurrentHashMap<>();

	/** Номер персонажа Mobius после удаления выдаёт снова, поэтому рядом с номером хранится день создания ({@code born}). */
	private static final String[] TABLES =
	{
		"CREATE TABLE IF NOT EXISTS l2hub_escrow (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, kind VARCHAR(16) NOT NULL, subject INT NOT NULL, subject_name VARCHAR(45) NOT NULL, open_key VARCHAR(40) NULL UNIQUE, state VARCHAR(8) NOT NULL, created BIGINT NOT NULL, expires BIGINT NOT NULL, closed BIGINT NOT NULL DEFAULT 0, KEY by_state (state, expires)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_escrow_part (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, deal BIGINT NOT NULL, payer INT NOT NULL, payer_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, amount BIGINT NOT NULL, rest BIGINT NOT NULL, created BIGINT NOT NULL, KEY by_deal (deal)) ENGINE=InnoDB",
		"CREATE TABLE IF NOT EXISTS l2hub_escrow_due (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, deal BIGINT NOT NULL, owner INT NOT NULL, owner_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, reason VARCHAR(4) NOT NULL, amount BIGINT NOT NULL, rest BIGINT NOT NULL, gone BIGINT NOT NULL DEFAULT 0, created BIGINT NOT NULL, paid BIGINT NOT NULL DEFAULT 0, KEY by_deal (deal), KEY by_rest (rest)) ENGINE=InnoDB"
	};
	/** Закрытые и полностью выданные сделки хранятся столько: по ним видно, кто кому уже платил. */
	private static final long KEEP = 60L * 86400000;
	/** Плательщик — казна клана: стоит вместо дня создания персонажа. */
	private static final String CLAN = "CLAN";
	/** Персонажа удалили — его «ждёт» закрывается не раньше, чем через столько. */
	private static final long GONE_AFTER = 86400000;

	/** Запись в той же транзакции. */
	@FunctionalInterface
	interface Work
	{
		void write(Connection con) throws SQLException;
	}

	/** Кому сколько из остатка сделки; пустой список — платить некому, сделка остаётся открытой. */
	@FunctionalInterface
	interface Split
	{
		List<Share> of(Connection con, long total) throws SQLException;
	}

	/** Есть ли в базе то, что писала {@link Work}: ответ на COMMIT мог потеряться. */
	@FunctionalInterface
	interface Proof
	{
		boolean written(Connection con) throws SQLException;
	}

	@FunctionalInterface
	private interface Body<T>
	{
		T run(Connection con) throws SQLException;
	}

	record Share(int owner, String name, long amount)
	{
	}

	/** Открытая сделка: за кого (или за что), сколько собрано и от скольких, до какого времени. */
	record Deal(long id, int subject, String name, long total, Set<Integer> payers, long created, long expires)
	{
	}

	/** Выданные деньги, для сообщения получателю. {@code kind} — вид сделки, {@code left} — сколько ещё ждёт. */
	record Paid(Player player, String kind, boolean back, String subject, long amount, long left)
	{
	}

	private record Part(long id, int payer, String name, String born, long rest)
	{
	}

	private record Due(long id, long deal, int owner, String born, boolean back, long rest, long created)
	{
	}

	/** Уже предупредили, что кошелёк не готов. */
	private static volatile boolean _warned;

	private PhantomEscrow()
	{
	}

	/** @return у хроники есть кошелёк с одной транзакцией на адену и запись сделки */
	static boolean supported()
	{
		return PhantomCompat.ESCROW;
	}

	/** @return адену сейчас можно и снять, и выдать. Расчёт ({@link #settle}) от этого не зависит: долг ложится в базу и ждёт. */
	static boolean ready()
	{
		return supported() && PhantomCompat.walletReady();
	}

	/** Таблицы уже есть: сделки могли остаться от прошлого раза, даже если всё выключено. */
	static boolean exists() throws SQLException
	{
		return tx(con ->
		{
			try (PreparedStatement ps = prepare(con, "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?", "l2hub_escrow_due");
				ResultSet rs = ps.executeQuery())
			{
				return rs.next();
			}
		});
	}

	static void create(String... more) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			Statement statement = con.createStatement())
		{
			for (String sql : TABLES)
			{
				statement.executeUpdate(sql);
			}
			for (String sql : more)
			{
				statement.executeUpdate(sql);
			}
		}
	}

	// ---------- Взнос ----------

	/**
	 * Снять адену с плательщика и записать за сделкой. Сделки с таким предметом ещё нет — открывается; есть — взнос добавляется, срок прежний.
	 * @param payer в мире, не занят другой сделкой
	 * @param subject за что платят: номер персонажа или заказа
	 * @param expires до какого времени, если сделка новая
	 * @return деньги ушли и записаны; иначе не изменилось ничего (или исход неизвестен, и плательщик уже перезагружает сумку: в базе то и другое сойдётся)
	 */
	static boolean hold(Player payer, long amount, String kind, int subject, String subjectName, long expires, long now)
	{
		if (!supported() || (amount <= 0) || !present(payer) || PhantomGuests.is(payer))
		{
			return false;
		}
		final int id = payer.getObjectId();
		return PhantomCompat.wallet(payer, -amount, con -> stake(con, id, payer.getName(), born(con, id), amount, kind, subject, subjectName, expires, now));
	}

	/**
	 * То же из казны клана: деньги снимаются со склада клана, и возврат идёт туда же.
	 * @param clan номер клана; с номерами персонажей он не совпадает
	 */
	static boolean holdClan(int clan, String name, long amount, String kind, int subject, String subjectName, long expires, long now)
	{
		return supported() && (amount > 0) && PhantomCompat.treasury(clan, -amount, con -> stake(con, clan, name, CLAN, amount, kind, subject, subjectName, expires, now), //
			con -> found(con, "SELECT id FROM l2hub_escrow_part WHERE payer=? AND born=? AND amount=? AND created=? FOR UPDATE", clan, CLAN, amount, now));
	}

	/**
	 * Клана больше нет, его люди в другом: открытые взносы и невыданные возвраты казны — тому, второму.
	 * @return переписано или переписывать нечего; {@code false} — база не ответила, повторить
	 */
	static boolean inherit(int clan, int heir, String name)
	{
		if (!supported())
		{
			return true;
		}
		synchronized (DESK)
		{
			try
			{
				if (exists())
				{
					run(con ->
					{
						update(con, "UPDATE l2hub_escrow_part SET payer=?,payer_name=? WHERE payer=? AND born=? AND rest>0", heir, name, clan, CLAN);
						update(con, "UPDATE l2hub_escrow_due SET owner=?,owner_name=? WHERE owner=? AND born=? AND rest>0", heir, name, clan, CLAN);
					});
				}
				return true;
			}
			catch (SQLException | RuntimeException e)
			{
				warn("treasury stakes of clan " + clan, e);
				return false;
			}
		}
	}

	/** Запись взноса той же транзакцией, что и движение адены. */
	private static void stake(Connection con, int payer, String name, String born, long amount, String kind, int subject, String subjectName, long expires, long now) throws SQLException
	{
		final String key = kind + ":" + subject;
		long deal = 0;
		try (PreparedStatement ps = prepare(con, "SELECT id,expires FROM l2hub_escrow WHERE open_key=? FOR UPDATE", key);
			ResultSet rs = ps.executeQuery())
		{
			if (rs.next())
			{
				deal = rs.getLong(1);
				check(rs.getLong(2) > now, "the deal has expired");
			}
		}
		if (deal == 0)
		{
			check(expires > now, "the term is in the past");
			deal = insert(con, "INSERT INTO l2hub_escrow (kind,subject,subject_name,open_key,state,created,expires) VALUES (?,?,?,?,?,?,?)", kind, subject, subjectName, key, "OPEN", now, expires);
		}
		long total = amount;
		for (Part part : parts(con, deal))
		{
			total = Math.addExact(total, part.rest);
		}
		check(total <= Inventory.MAX_ADENA, "the deal is full");
		check(born != null, "no such payer");
		insert(con, "INSERT INTO l2hub_escrow_part (deal,payer,payer_name,born,amount,rest,created) VALUES (?,?,?,?,?,?,?)", deal, payer, name, born, amount, amount, now);
	}

	// ---------- Расчёт ----------

	/**
	 * Определить исход сделки. Сумма из {@code split} уходит получателям, при закрытии остальное — назад плательщикам; без закрытия остаток ждёт дальше (частичная выплата).
	 * Частичная выплата берётся со всех взносов поровну к их величине.
	 * @param split кому платить; {@code null} — никому, только возврат
	 * @param close закрыть сделку
	 * @return сколько назначено к выплате; {@code -1} — сделка уже закрыта (повтор после обрыва)
	 */
	static long settle(long id, Split split, boolean close, long now) throws SQLException
	{
		return settle(id, split, close, now, null);
	}

	/**
	 * @param also что ещё записать той же транзакцией, если есть кому платить; его отказ отменяет расчёт
	 */
	static long settle(long id, Split split, boolean close, long now, Work also) throws SQLException
	{
		return tx(con ->
		{
			try (PreparedStatement ps = prepare(con, "SELECT state FROM l2hub_escrow WHERE id=? FOR UPDATE", id);
				ResultSet rs = ps.executeQuery())
			{
				if (!rs.next() || !"OPEN".equals(rs.getString(1)))
				{
					return -1L;
				}
			}
			final List<Part> parts = parts(con, id);
			final long[] rests = parts.stream().mapToLong(Part::rest).toArray();
			long total = 0;
			for (long rest : rests)
			{
				total = Math.addExact(total, rest);
			}
			final List<Share> shares = split == null ? List.of() : split.of(con, total);
			if ((split != null) && shares.isEmpty())
			{
				return 0L;
			}
			long pay = 0;
			for (Share share : shares)
			{
				check(share.amount > 0, "an empty share");
				pay = Math.addExact(pay, share.amount);
				if (share.owner == SHOP)
				{
					insert(con, "INSERT INTO l2hub_escrow_due (deal,owner,owner_name,born,reason,amount,rest,created,paid) VALUES (?,?,?,?,?,?,?,?,?)", id, SHOP, share.name, "", "SHOP", share.amount, 0L, now, now);
					continue;
				}
				final String born = born(con, share.owner);
				check(born != null, "no such receiver");
				due(con, id, share.owner, share.name, born, "PAY", share.amount, now);
			}
			check(pay <= total, "more than the deal holds");
			final long[] taken = PhantomEscrowModel.take(rests, pay);
			for (int i = 0; i < rests.length; i++)
			{
				final Part part = parts.get(i);
				long rest = rests[i] - taken[i];
				if (close && (rest > 0))
				{
					due(con, id, part.payer, part.name, part.born, "BACK", rest, now);
					rest = 0;
				}
				if (rest != rests[i])
				{
					check(update(con, "UPDATE l2hub_escrow_part SET rest=? WHERE id=? AND rest=?", rest, part.id, rests[i]) == 1, "the part has changed");
				}
			}
			if (close)
			{
				check(update(con, "UPDATE l2hub_escrow SET state=?,open_key=NULL,closed=? WHERE id=? AND state='OPEN'", pay > 0 ? "PAID" : "BACK", now, id) == 1, "the deal has changed");
			}
			if ((also != null) && (pay > 0))
			{
				also.write(con);
			}
			return pay;
		});
	}

	// ---------- Выдача ----------

	/**
	 * Выдать «ждёт» тем, кто в игре. Не вышло у одного — остальные получают, он — на следующем проходе.
	 * @return кому что выдано
	 */
	static List<Paid> payOut(long now) throws SQLException
	{
		PhantomCompat.treasurySettle();
		final List<Due> waiting = tx(con ->
		{
			final List<Due> list = new ArrayList<>();
			try (PreparedStatement ps = prepare(con, "SELECT id,deal,owner,born,reason,rest,created FROM l2hub_escrow_due WHERE rest>0 ORDER BY id");
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					list.add(new Due(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), "BACK".equals(rs.getString(5)), rs.getLong(6), rs.getLong(7)));
				}
			}
			return list;
		});
		if (waiting.isEmpty())
		{
			return List.of();
		}
		if (!ready())
		{
			if (!_warned)
			{
				_warned = true;
				LOGGER.warning(PhantomEscrow.class.getSimpleName() + ": the wallet is not ready (see PhantomTownLedger above), " + waiting.size() + " payments wait in the database. If its check has failed, they go out after a restart.");
			}
			return List.of();
		}
		final List<Paid> done = new ArrayList<>();
		final Set<Integer> busy = new HashSet<>();
		for (Due due : waiting)
		{
			if (CLAN.equals(due.born))
			{
				// Казне сказать нечего; не вышло (склад пуст, клан распался) — ждёт следующего прохода.
				if (!busy.contains(due.owner) && PhantomCompat.treasury(due.owner, due.rest, con -> check(update(con, "UPDATE l2hub_escrow_due SET rest=?,paid=? WHERE id=? AND owner=? AND rest=?", 0L, now, due.id, due.owner, due.rest) == 1, "already paid"), //
					con -> found(con, "SELECT id FROM l2hub_escrow_due WHERE id=? AND rest=? FOR UPDATE", due.id, 0L)))
				{
					LOGGER.info(PhantomEscrow.class.getSimpleName() + ": deal " + due.deal + ": returned " + due.rest + " adena to the treasury of clan " + due.owner + ".");
				}
				else
				{
					busy.add(due.owner);
				}
				continue;
			}
			final Player player = World.getPlayer(due.owner);
			if (!present(player) || busy.contains(due.owner))
			{
				continue;
			}
			final long amount = Math.min(due.rest, Inventory.MAX_ADENA - player.getAdena());
			final String[] subject = amount <= 0 ? null : tx(con -> due.born.equals(born(con, due.owner)) ? subject(con, due.deal) : null);
			if (subject == null)
			{
				continue;
			}
			if (PhantomCompat.wallet(player, amount, con -> check(update(con, "UPDATE l2hub_escrow_due SET rest=?,paid=? WHERE id=? AND owner=? AND rest=?", due.rest - amount, now, due.id, due.owner, due.rest) == 1, "already paid")))
			{
				PhantomHunterManager.getInstance().paid(player, amount);
				LOGGER.info(PhantomEscrow.class.getSimpleName() + ": deal " + due.deal + (due.back ? ": returned " : ": paid ") + amount + " adena to " + player.getName() + (amount < due.rest ? ", " + (due.rest - amount) + " still waits" : "") + ".");
				done.add(new Paid(player, subject[0], due.back, subject[1], amount, due.rest - amount));
			}
			else
			{
				busy.add(due.owner);
			}
		}
		return done;
	}

	// ---------- Срок и порядок ----------

	/**
	 * Проход: истёкшие сделки — на возврат, потом выдача.
	 */
	static List<Paid> sweep(long now) throws SQLException
	{
		for (long id : ids("SELECT id FROM l2hub_escrow WHERE state='OPEN' AND expires<=? ORDER BY id", now))
		{
			if (settle(id, null, true, now) >= 0)
			{
				LOGGER.info(PhantomEscrow.class.getSimpleName() + ": deal " + id + " has expired, the money goes back.");
			}
		}
		return payOut(now);
	}

	/** Открытые сделки вида, старые первыми. */
	static List<Deal> open(String kind) throws SQLException
	{
		return tx(con ->
		{
			final List<Deal> deals = new ArrayList<>();
			try (PreparedStatement ps = prepare(con, "SELECT id,subject,subject_name,created,expires FROM l2hub_escrow WHERE kind=? AND state='OPEN' ORDER BY id", kind);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					deals.add(new Deal(rs.getLong(1), rs.getInt(2), rs.getString(3), 0, Set.of(), rs.getLong(4), rs.getLong(5)));
				}
			}
			final List<Deal> full = new ArrayList<>();
			for (Deal deal : deals)
			{
				long total = 0;
				final Set<Integer> payers = new HashSet<>();
				for (Part part : parts(con, deal.id))
				{
					total += part.rest;
					payers.add(part.payer);
				}
				full.add(new Deal(deal.id, deal.subject, deal.name, total, payers, deal.created, deal.expires));
			}
			return full;
		});
	}

	/** @return этому получателю уже платили за этот предмет после {@code since} */
	static boolean paidBefore(Connection con, String kind, int subject, int owner, long since) throws SQLException
	{
		final List<Long> deals = new ArrayList<>();
		try (PreparedStatement ps = prepare(con, "SELECT deal FROM l2hub_escrow_due WHERE owner=? AND reason='PAY' AND created>?", owner, since);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				deals.add(rs.getLong(1));
			}
		}
		for (long deal : deals)
		{
			try (PreparedStatement ps = prepare(con, "SELECT id FROM l2hub_escrow WHERE id=? AND kind=? AND subject=?", deal, kind, subject);
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * При старте и раз в сутки: сверить сделки (внесено = осталось + назначено), закрыть «ждёт» удалённых персонажей (деньги ушли вместе с ними), убрать старое.
	 * @return сколько сделок не сошлось
	 */
	static int audit(long now) throws SQLException
	{
		int wrong = 0;
		for (long id : ids("SELECT id FROM l2hub_escrow ORDER BY id"))
		{
			final String problem = tx(con ->
			{
				final String state;
				final long closed;
				try (PreparedStatement ps = prepare(con, "SELECT state,closed FROM l2hub_escrow WHERE id=? FOR UPDATE", id);
					ResultSet rs = ps.executeQuery())
				{
					rs.next();
					state = rs.getString(1);
					closed = rs.getLong(2);
				}
				final long[] part = sums(con, "SELECT amount,rest FROM l2hub_escrow_part WHERE deal=?", id);
				final long[] due = sums(con, "SELECT amount,rest FROM l2hub_escrow_due WHERE deal=?", id);
				if ((part[0] != (part[1] + due[0])) || (!"OPEN".equals(state) && (part[1] != 0)))
				{
					return "held " + part[0] + ", not settled " + part[1] + ", settled " + due[0] + ", " + state;
				}
				if (!"OPEN".equals(state) && (due[1] == 0) && (closed < (now - KEEP)))
				{
					update(con, "DELETE FROM l2hub_escrow_due WHERE deal=?", id);
					update(con, "DELETE FROM l2hub_escrow_part WHERE deal=?", id);
					update(con, "DELETE FROM l2hub_escrow WHERE id=?", id);
				}
				return null;
			});
			if (problem != null)
			{
				wrong++;
				LOGGER.severe(PhantomEscrow.class.getSimpleName() + ": deal " + id + " does not add up: " + problem + ".");
			}
		}
		for (long id : ids("SELECT id FROM l2hub_escrow_due WHERE rest>0 AND created<? ORDER BY id", now - GONE_AFTER))
		{
			tx(con ->
			{
				try (PreparedStatement ps = prepare(con, "SELECT owner,owner_name,born,rest FROM l2hub_escrow_due WHERE id=? FOR UPDATE", id);
					ResultSet rs = ps.executeQuery())
				{
					if (rs.next() && !(CLAN.equals(rs.getString(3)) ? clan(con, rs.getInt(1)) : rs.getString(3).equals(born(con, rs.getInt(1)))))
					{
						final long rest = rs.getLong(4);
						update(con, "UPDATE l2hub_escrow_due SET gone=?,rest=0 WHERE id=? AND rest=?", rest, id, rest);
						LOGGER.info(PhantomEscrow.class.getSimpleName() + ": " + rs.getString(2) + " no longer exists, " + rest + " adena are gone with the character.");
					}
				}
				return null;
			});
		}
		return wrong;
	}

	// ---------- База ----------

	/** @return день создания персонажа или {@code null} — такого нет */
	static String born(Connection con, int id) throws SQLException
	{
		try (PreparedStatement ps = prepare(con, "SELECT createDate FROM characters WHERE charId=?", id);
			ResultSet rs = ps.executeQuery())
		{
			return rs.next() ? rs.getString(1) : null;
		}
	}

	/** @return такой клан ещё есть; распался — его деньги ушли вместе с его складом */
	private static boolean clan(Connection con, int id) throws SQLException
	{
		return found(con, "SELECT clan_id FROM clan_data WHERE clan_id=?", id);
	}

	private static boolean found(Connection con, String sql, Object... values) throws SQLException
	{
		try (PreparedStatement ps = prepare(con, sql, values);
			ResultSet rs = ps.executeQuery())
		{
			return rs.next();
		}
	}

	/** Одна транзакция без движения адены. Потерянный ответ на COMMIT — исключение: вызывающий повторит, а повтор увидит, что уже сделано. */
	private static <T> T tx(Body<T> body) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection())
		{
			con.setNetworkTimeout(Runnable::run, 10000);
			con.setAutoCommit(false);
			try
			{
				final T result = body.run(con);
				con.commit();
				return result;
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

	/** Запрос вне денег сделки, той же транзакцией ({@link PhantomBounty}). */
	static void run(Work work) throws SQLException
	{
		tx(con ->
		{
			work.write(con);
			return null;
		});
	}

	static PreparedStatement prepare(Connection con, String sql, Object... values) throws SQLException
	{
		return bind(con.prepareStatement(sql), values);
	}

	private static PreparedStatement bind(PreparedStatement ps, Object... values) throws SQLException
	{
		try
		{
			ps.setQueryTimeout(5);
			for (int i = 0; i < values.length; i++)
			{
				ps.setObject(i + 1, values[i]);
			}
			return ps;
		}
		catch (SQLException | RuntimeException e)
		{
			ps.close();
			throw e;
		}
	}

	static int update(Connection con, String sql, Object... values) throws SQLException
	{
		try (PreparedStatement ps = prepare(con, sql, values))
		{
			return ps.executeUpdate();
		}
	}

	static long insert(Connection con, String sql, Object... values) throws SQLException
	{
		try (PreparedStatement ps = bind(con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS), values))
		{
			check(ps.executeUpdate() == 1, "not inserted");
			try (ResultSet rs = ps.getGeneratedKeys())
			{
				check(rs.next(), "no key");
				return rs.getLong(1);
			}
		}
	}

	private static void due(Connection con, long deal, int owner, String name, String born, String reason, long amount, long now) throws SQLException
	{
		insert(con, "INSERT INTO l2hub_escrow_due (deal,owner,owner_name,born,reason,amount,rest,created) VALUES (?,?,?,?,?,?,?,?)", deal, owner, name, born, reason, amount, amount, now);
	}

	private static List<Part> parts(Connection con, long deal) throws SQLException
	{
		final List<Part> parts = new ArrayList<>();
		try (PreparedStatement ps = prepare(con, "SELECT id,payer,payer_name,born,rest FROM l2hub_escrow_part WHERE deal=? AND rest>0 ORDER BY id FOR UPDATE", deal);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				parts.add(new Part(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getLong(5)));
			}
		}
		return parts;
	}

	/** @return вид сделки и за что она */
	private static String[] subject(Connection con, long deal) throws SQLException
	{
		try (PreparedStatement ps = prepare(con, "SELECT kind,subject_name FROM l2hub_escrow WHERE id=?", deal);
			ResultSet rs = ps.executeQuery())
		{
			return rs.next() ? new String[]
			{
				rs.getString(1),
				rs.getString(2)
			} : new String[]
			{
				"",
				""
			};
		}
	}

	private static long[] sums(Connection con, String sql, long deal) throws SQLException
	{
		final long[] sums = new long[2];
		try (PreparedStatement ps = prepare(con, sql, deal);
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				sums[0] += rs.getLong(1);
				sums[1] += rs.getLong(2);
			}
		}
		return sums;
	}

	private static List<Long> ids(String sql, Object... values) throws SQLException
	{
		return tx(con ->
		{
			final List<Long> ids = new ArrayList<>();
			try (PreparedStatement ps = prepare(con, sql, values);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					ids.add(rs.getLong(1));
				}
			}
			return ids;
		});
	}

	static void check(boolean ok, String problem) throws SQLException
	{
		if (!ok)
		{
			throw new SQLException("PhantomEscrow: " + problem);
		}
	}

	/** Тот самый экземпляр в мире, с живой сумкой. Живой игрок в офлайн-лавке получит своё, когда вернётся. */
	static boolean present(Player player)
	{
		return (player != null) && (World.getPlayer(player.getObjectId()) == player) && player.isOnline() && !PhantomTownStop.needsReload(player)
			&& (PhantomManager.getInstance().isPhantom(player) || !player.isInOfflineMode());
	}

	/** Что говорить получателю денег этого вида; {@code null} — ничего. */
	static void voice(String kind, Function<Paid, String> line)
	{
		VOICES.put(kind, line);
	}

	/** Сказать людям о пришедших деньгах. Проход одного вида сделок выдаёт и чужие, поэтому слова — по виду. */
	static void tell(List<Paid> list)
	{
		for (Paid paid : list)
		{
			final Function<Paid, String> voice = PhantomManager.getInstance().isPhantom(paid.player) ? null : VOICES.get(paid.kind);
			final String line = voice == null ? null : voice.apply(paid);
			if (line != null)
			{
				paid.player.sendMessage(line);
				if (paid.left > 0)
				{
					paid.player.sendMessage(String.format(PhantomText.tr("Ещё %s аден не влезли в сумку и ждут тебя."), paid.left));
				}
			}
		}
	}

	static void warn(String what, Exception e)
	{
		LOGGER.log(Level.WARNING, PhantomEscrow.class.getSimpleName() + ": " + what + ", will try again. " + e.getMessage(), e);
	}
}
