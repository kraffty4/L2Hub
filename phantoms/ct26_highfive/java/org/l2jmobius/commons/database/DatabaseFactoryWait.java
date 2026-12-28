// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.commons.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;

/** Общий срок ожидания пула для одного шага. Вне шага у Mobius обычные настройки. */
public final class DatabaseFactoryWait implements AutoCloseable
{
	private static final ThreadLocal<Long> DEADLINE = new ThreadLocal<>();
	private final Long previous;

	public DatabaseFactoryWait()
	{
		this(false);
	}

	/** Проверка неопределённого COMMIT получает отдельный срок независимо от времени на дорогу и покупку. */
	public DatabaseFactoryWait(boolean fresh)
	{
		previous = DEADLINE.get();
		if (fresh || (previous == null))
		{
			DEADLINE.set(System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
		}
	}

	static Connection borrow(HikariDataSource source) throws SQLException
	{
		final Connection shared = DatabaseFactoryShare.current();
		if (shared != null)
		{
			return shared;
		}
		final Long end = DEADLINE.get();
		if (end == null)
		{
			return source.getConnection();
		}
		final long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
		if ((left <= 0) || !(source.getHikariPoolMXBean() instanceof HikariPool pool))
		{
			throw new SQLTimeoutException("DatabaseFactoryWait");
		}
		return pool.getConnection(left);
	}

	@Override
	public void close()
	{
		if (previous == null)
		{
			DEADLINE.remove();
		}
		else
		{
			DEADLINE.set(previous);
		}
	}
}
