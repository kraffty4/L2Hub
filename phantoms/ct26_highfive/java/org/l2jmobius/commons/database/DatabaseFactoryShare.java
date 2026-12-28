// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.commons.database;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Одна транзакция на все запросы текущего потока. Пока объект открыт, {@link DatabaseFactory#getConnection()} в этом потоке отдаёт одно и то же
 * соединение, а его закрытие и промежуточные фиксации ничего не делают. Порядок и состав запросов прежние, на диск они уходят одной фиксацией.
 * <p>
 * Mobius ловит SQLException сам и только пишет в лог. Поэтому любую ошибку запоминаем здесь: {@link #commit()} после неё бросает исключение,
 * а {@link #close()} откатывает всё.
 */
public final class DatabaseFactoryShare implements AutoCloseable
{
	private static final ThreadLocal<DatabaseFactoryShare> CURRENT = new ThreadLocal<>();
	private final Connection real;
	private final Connection view;
	private SQLException failure;
	private boolean committed;
	private boolean handed;

	public DatabaseFactoryShare() throws SQLException
	{
		if (CURRENT.get() != null)
		{
			throw new SQLException("DatabaseFactoryShare: nested transaction");
		}
		real = DatabaseFactory.getConnection();
		try
		{
			real.setAutoCommit(false);
			// Без блокировки промежутков: удаление отсутствующих строк не должно задерживать записи других игроков.
			try (Statement st = real.createStatement())
			{
				st.execute("SET TRANSACTION ISOLATION LEVEL READ COMMITTED");
			}
		}
		catch (SQLException | RuntimeException e)
		{
			try
			{
				real.close();
			}
			catch (SQLException closing)
			{
				e.addSuppressed(closing);
			}
			throw e;
		}
		view = proxy(Connection.class, this::connection);
		CURRENT.set(this);
	}

	/** @return общее соединение потока или {@code null}, когда транзакция не открыта */
	static Connection current()
	{
		final DatabaseFactoryShare share = CURRENT.get();
		return share == null ? null : share.view;
	}

	/** Исключение значит, что записано может быть и всё, и ничего: обрыв связи бывает и после фиксации на сервере. */
	public void commit() throws SQLException
	{
		CURRENT.remove();
		if (failure != null)
		{
			throw failure;
		}
		real.commit();
		committed = true;
	}

	/**
	 * Фиксация в другом потоке: соединение и блокировки строк переходят к нему, этот поток запись на диск не ждёт. Замков Java фиксация не берёт,
	 * поэтому ждать ей некого. Кто тронет те же строки раньше, подождёт её в самой базе.
	 * @param executor не принял задачу — исключение, транзакция остаётся у вызвавшего
	 * @param done что вышло: {@code null} — записано
	 */
	public void commitLater(Executor executor, Consumer<Exception> done) throws SQLException
	{
		if (failure != null)
		{
			CURRENT.remove();
			throw failure;
		}
		executor.execute(() ->
		{
			Exception bad = null;
			try (real)
			{
				try
				{
					real.commit();
				}
				catch (SQLException | RuntimeException e)
				{
					bad = e;
					real.rollback();
				}
			}
			catch (SQLException | RuntimeException e)
			{
				// Записано, но соединение не закрылось: на данные это не влияет.
				if (bad != null)
				{
					bad.addSuppressed(e);
				}
			}
			done.accept(bad);
		});
		CURRENT.remove();
		handed = true;
	}

	@Override
	public void close() throws SQLException
	{
		if (handed)
		{
			return;
		}
		CURRENT.remove();
		try
		{
			if (!committed)
			{
				real.rollback();
			}
		}
		finally
		{
			real.close();
		}
	}

	@FunctionalInterface
	private interface Call
	{
		Object run(Method method, Object[] args) throws Throwable;
	}

	private static <T> T proxy(Class<T> type, Call call)
	{
		return type.cast(Proxy.newProxyInstance(DatabaseFactoryShare.class.getClassLoader(), new Class<?>[]
		{
			type
		}, (self, method, args) -> call.run(method, args)));
	}

	private Object connection(Method method, Object[] args) throws Throwable
	{
		switch (method.getName())
		{
			case "close":
			case "commit":
			case "setAutoCommit":
			{
				return null;
			}
			case "rollback":
			{
				if (failure == null)
				{
					failure = new SQLException("DatabaseFactoryShare: rollback requested");
				}
				return null;
			}
			default:
			{
				final Object result = invoke(real, method, args);
				if (result instanceof PreparedStatement prepared)
				{
					return proxy(PreparedStatement.class, (m, a) -> invoke(prepared, m, a));
				}
				if (result instanceof Statement statement)
				{
					return proxy(Statement.class, (m, a) -> invoke(statement, m, a));
				}
				return result;
			}
		}
	}

	private Object invoke(Object target, Method method, Object[] args) throws Throwable
	{
		try
		{
			return method.invoke(target, args);
		}
		catch (InvocationTargetException e)
		{
			final Throwable cause = e.getCause();
			if ((cause instanceof SQLException sql) && (failure == null))
			{
				failure = sql;
			}
			throw cause;
		}
	}
}
