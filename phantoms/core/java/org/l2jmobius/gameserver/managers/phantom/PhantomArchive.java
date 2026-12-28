// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;

/**
 * L2Hub: общая полка легенд, «Вестника» и традиций (docs/PHANTOMS.md, «История мира»): таблицы в базе самого мира и один поток, который с ними работает.
 * Свой мир — своя база, поэтому миры не смешиваются, а очистка мира и резервная копия забирают всё это сами. Тик охотников базу не ждёт.
 */
final class PhantomArchive
{
	private static final Logger LOGGER = Logger.getLogger(PhantomArchive.class.getName());
	private static final int QUERY_SECONDS = 10;
	private static final long RETRY = 30;

	private static final String TAIL = " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
	private static final String[] TABLES =
	{
		// Легенда пишется один раз: ни одного UPDATE к этой таблице быть не должно.
		"CREATE TABLE IF NOT EXISTS l2hub_legends (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, mark VARCHAR(96) NOT NULL UNIQUE, kind VARCHAR(16) NOT NULL, at BIGINT NOT NULL, place VARCHAR(64) NOT NULL, title VARCHAR(160) NOT NULL, outcome VARCHAR(300) NOT NULL, source VARCHAR(80) NOT NULL, folk TEXT NOT NULL)" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_rumors (legend INT NOT NULL, holder INT NOT NULL, name VARCHAR(35) NOT NULL, teller VARCHAR(35) NOT NULL, hops INT NOT NULL, at BIGINT NOT NULL, PRIMARY KEY (legend, holder), KEY at (at))" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_records (kind VARCHAR(32) NOT NULL PRIMARY KEY, amount BIGINT NOT NULL, who INT NOT NULL, name VARCHAR(35) NOT NULL, at BIGINT NOT NULL, body VARCHAR(300) NOT NULL)" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_herald (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, day INT NOT NULL, section INT NOT NULL, grade INT NOT NULL, at BIGINT NOT NULL, body VARCHAR(300) NOT NULL, rumor INT NOT NULL, who INT NOT NULL, name VARCHAR(35) NOT NULL, clan INT NOT NULL, clan_name VARCHAR(45) NOT NULL, rival INT NOT NULL, legend INT NOT NULL, kind VARCHAR(24) NOT NULL DEFAULT '', place VARCHAR(64) NOT NULL DEFAULT '', world INT NOT NULL DEFAULT 0, KEY day (day), KEY who (who), KEY clan (clan), KEY rival (rival))" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_herald_days (day INT NOT NULL PRIMARY KEY, closed BIGINT NOT NULL, castles VARCHAR(1000) NOT NULL, issue INT NOT NULL DEFAULT 0, lead_note INT NOT NULL DEFAULT 0)" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_herald_trade (day INT NOT NULL, item INT NOT NULL, name VARCHAR(100) NOT NULL, deals BIGINT NOT NULL, units BIGINT NOT NULL, adena BIGINT NOT NULL, PRIMARY KEY (day, item))" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_traditions (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, kind VARCHAR(16) NOT NULL, organizer INT NOT NULL, name VARCHAR(35) NOT NULL, place VARCHAR(64) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL, weekday INT NOT NULL, minute INT NOT NULL, fee BIGINT NOT NULL, prize BIGINT NOT NULL, stage VARCHAR(8) NOT NULL, next_at BIGINT NOT NULL, held INT NOT NULL, missed INT NOT NULL, absent INT NOT NULL)" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_tradition_folk (tradition INT NOT NULL, who INT NOT NULL, name VARCHAR(35) NOT NULL, visits INT NOT NULL, occurrence BIGINT NOT NULL, start_score BIGINT NOT NULL, score BIGINT NOT NULL, PRIMARY KEY (tradition, who))" + TAIL,
		"CREATE TABLE IF NOT EXISTS l2hub_pot (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, purpose VARCHAR(80) NOT NULL, payer INT NOT NULL, amount BIGINT NOT NULL, state VARCHAR(4) NOT NULL, heir INT NOT NULL, at BIGINT NOT NULL, UNIQUE KEY stake (purpose, payer), KEY state (state))" + TAIL,
		// Газета с номерами и заголовками (2026-12-24): в мире, где она уже выходила, таблицы старые. Прежние записи остаются как есть.
		"ALTER TABLE l2hub_herald ADD COLUMN IF NOT EXISTS kind VARCHAR(24) NOT NULL DEFAULT '', ADD COLUMN IF NOT EXISTS place VARCHAR(64) NOT NULL DEFAULT '', ADD COLUMN IF NOT EXISTS world INT NOT NULL DEFAULT 0",
		"ALTER TABLE l2hub_herald_days ADD COLUMN IF NOT EXISTS issue INT NOT NULL DEFAULT 0, ADD COLUMN IF NOT EXISTS lead_note INT NOT NULL DEFAULT 0",
	};

	private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(task ->
	{
		final Thread thread = new Thread(task, "PhantomArchive");
		thread.setDaemon(true);
		return thread;
	});
	private static boolean _ready;

	@FunctionalInterface
	interface Job
	{
		void run() throws SQLException;
	}

	@FunctionalInterface
	interface Row<T>
	{
		T read(ResultSet rs) throws SQLException;
	}

	private PhantomArchive()
	{
	}

	/** Работа с базой по очереди, вне тика; таблицы к этому времени есть. База не ответила — ещё раз через {@value #RETRY} с, всего {@code tries} раз. */
	static void run(String what, int tries, Job job)
	{
		plain(what, tries, () ->
		{
			tables();
			job.run();
		});
	}

	/** То же, но таблицы заводит сама работа ({@link #tables}): она узнает и о том, что их завести не вышло. */
	static void plain(String what, int tries, Job job)
	{
		WORKER.execute(() -> attempt(what, tries, job));
	}

	/** Последняя работа перед остановкой сервера: ждём её и всё, что стояло в очереди раньше, но не дольше {@code seconds}. */
	static void finish(String what, int seconds, Job job)
	{
		run(what, 1, job);
		try
		{
			WORKER.submit(() ->
			{
			}).get(seconds, TimeUnit.SECONDS);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
		catch (ExecutionException | TimeoutException e)
		{
			LOGGER.warning("PhantomArchive: " + what + ": not finished in " + seconds + " s before the shutdown.");
		}
	}

	private static void attempt(String what, int tries, Job job)
	{
		try
		{
			job.run();
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "PhantomArchive: " + what + (tries > 1 ? " will be repeated: " : " failed: ") + e.getMessage(), e);
			if (tries > 1)
			{
				WORKER.schedule(() -> attempt(what, tries - 1, job), RETRY, TimeUnit.SECONDS);
			}
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "PhantomArchive: " + what + ": " + e, e);
		}
	}

	static synchronized void tables() throws SQLException
	{
		if (!_ready)
		{
			for (String sql : TABLES)
			{
				update(sql);
			}
			_ready = true;
		}
	}

	/** @return заведены ли таблицы прошлыми запусками; ключи ни разу не включали — базу не трогаем */
	static boolean exists() throws SQLException
	{
		return !select("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'l2hub_pot'", rs -> rs.getString(1)).isEmpty();
	}

	/** Mobius заворачивает «нет соединения» в RuntimeException: разворачиваем, чтобы сработал повтор. Прочие ошибки кода не прячем. */
	private static Connection connect() throws SQLException
	{
		try
		{
			return DatabaseFactory.getConnection();
		}
		catch (RuntimeException e)
		{
			if (e.getCause() instanceof SQLException cause)
			{
				throw cause;
			}
			throw e;
		}
	}

	static int update(String sql, Object... args) throws SQLException
	{
		try (Connection con = connect())
		{
			return update(con, sql, args);
		}
	}

	static int update(Connection con, String sql, Object... args) throws SQLException
	{
		try (PreparedStatement ps = con.prepareStatement(sql))
		{
			fill(ps, args);
			return ps.executeUpdate();
		}
	}

	static <T> List<T> select(String sql, Row<T> row, Object... args) throws SQLException
	{
		try (Connection con = connect();
			PreparedStatement ps = con.prepareStatement(sql))
		{
			fill(ps, args);
			final List<T> out = new ArrayList<>();
			try (ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					out.add(row.read(rs));
				}
			}
			return out;
		}
	}

	private static void fill(PreparedStatement ps, Object... args) throws SQLException
	{
		ps.setQueryTimeout(QUERY_SECONDS);
		for (int i = 0; i < args.length; i++)
		{
			switch (args[i])
			{
				case Integer number -> ps.setInt(i + 1, number);
				case Long number -> ps.setLong(i + 1, number);
				default -> ps.setString(i + 1, String.valueOf(args[i]));
			}
		}
	}

	/** Строка под ширину столбца: лишнее обрезается, а не роняет запись. */
	static String cut(String text, int max)
	{
		if (text == null)
		{
			return "";
		}
		if (text.length() <= max)
		{
			return text;
		}
		final int end = Character.isHighSurrogate(text.charAt(max - 2)) ? max - 2 : max - 1;
		return text.substring(0, end) + "…";
	}
}
