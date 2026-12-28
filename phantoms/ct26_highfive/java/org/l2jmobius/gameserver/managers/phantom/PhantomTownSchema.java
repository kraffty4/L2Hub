// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;

/** Схема закреплённого High Five. До успешной проверки частные лавки работают через обычный TradeList. */
final class PhantomTownSchema
{
	private static final Logger LOG = Logger.getLogger(PhantomTownSchema.class.getName());
	private static final int ATTEMPTS = 3;
	private static final int QUERY_SECONDS = 30;
	private static volatile boolean enabled;

	private PhantomTownSchema()
	{
	}

	static boolean enabled()
	{
		return enabled;
	}

	// Типы сверяются со скриптами db_installer/sql/game. Ширина отображения целого на хранение не влияет.
	static Map<String, String> expected()
	{
		final Map<String, String> fields = new HashMap<>();
		for (String name : new String[] { "owner_id", "item_id", "enchant_level", "loc_data", "time_of_use", "custom_type1", "custom_type2" })
		{
			fields.put("items." + name, "int");
		}
		fields.put("items.object_id", "int pk");
		fields.put("items.count", "bigint unsigned required");
		fields.put("items.loc", "varchar(10)");
		fields.put("items.mana_left", "decimal(5,0) required");
		fields.put("items.time", "decimal(13,0) required");
		fields.put("item_attributes.itemId", "int pk");
		fields.put("item_attributes.augAttributes", "int required");
		fields.put("item_elementals.itemId", "int pk");
		fields.put("item_elementals.elemType", "tinyint pk");
		fields.put("item_elementals.elemValue", "int required");
		fields.put("item_variables.id", "int unsigned pk");
		fields.put("item_variables.var", "varchar(191) pk");
		fields.put("item_variables.val", "text required");
		return fields;
	}

	static void verify(Map<String, String> remaining, String name, String engine, String type, String nullable, String key, String extra) throws SQLException
	{
		if (!"InnoDB".equalsIgnoreCase(engine))
		{
			throw new SQLException(name + " engine=" + engine + ", expected InnoDB");
		}
		final String expected = remaining.remove(name);
		final String actual = type.toLowerCase(Locale.ROOT).replaceFirst("^(tinyint|int|bigint)\\([0-9]+\\)", "$1")
			+ ("PRI".equals(key) ? " pk" : "NO".equals(nullable) ? " required" : "");
		if (!actual.equals(expected) || !extra.isBlank())
		{
			throw new SQLException(name + " " + actual + " " + extra + ", expected " + expected);
		}
	}

	// При старте используем обычное ожидание пула. Двухсекундный лимит игрового шага здесь не нужен.
	private static void check() throws SQLException
	{
		try (var con = DatabaseFactory.getConnection();
			var statement = con.createStatement())
		{
			statement.setQueryTimeout(QUERY_SECONDS);
			final var remaining = expected();
			// Только имена из этого списка. У MariaDB соединение двух таблиц метаданных может обходить всю базу.
			for (String table : new String[] { "items", "item_attributes", "item_elementals", "item_variables" })
			{
				final String engine;
				try (var rs = statement.executeQuery("SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='" + table + "'"))
				{
					if (!rs.next())
					{
						throw new SQLException("missing table " + table);
					}
					engine = rs.getString(1);
				}
				try (var rs = statement.executeQuery("SHOW FULL COLUMNS FROM `" + table + "`"))
				{
					while (rs.next())
					{
						verify(remaining, table + "." + rs.getString("Field"), engine, rs.getString("Type"), rs.getString("Null"), rs.getString("Key"), rs.getString("Extra"));
					}
				}
			}
			if (!remaining.isEmpty())
			{
				throw new SQLException("missing columns " + remaining.keySet());
			}
		}
	}

	private static boolean timedOut(Throwable error)
	{
		// DatabaseFactory оборачивает исключения пула. У MariaDB коды 1205 и 1969 означают таймаут блокировки и запроса.
		for (Throwable cause = error; cause != null; cause = cause.getCause())
		{
			if ((cause instanceof SQLTimeoutException) || (cause instanceof SocketTimeoutException)
				|| ((cause instanceof SQLTransientConnectionException) && String.valueOf(cause.getMessage()).contains("request timed out"))
				|| ((cause instanceof SQLException sql) && ((sql.getErrorCode() == 1205) || (sql.getErrorCode() == 1969))))
			{
				return true;
			}
		}
		return false;
	}

	private static void disable(String reason)
	{
		enabled = false;
		PhantomHuntersConfig.disableTownDeals();
		LOG.warning("PhantomTownLedger disabled, using legacy stores and supplies: " + reason);
	}

	static void start()
	{
		for (int attempt = 1; attempt <= ATTEMPTS; attempt++)
		{
			try
			{
				check();
				enabled = true;
				LOG.info("PhantomTownLedger: High Five inventory schema verified.");
				return;
			}
			catch (SQLException | RuntimeException e)
			{
				if (!timedOut(e))
				{
					disable("schema check failed: " + e);
					return;
				}
				final String reason = "schema check timeout " + attempt + "/" + ATTEMPTS + ": " + e;
				if (attempt == ATTEMPTS)
				{
					disable(reason);
					return;
				}
				LOG.warning("PhantomTownLedger: " + reason + ", retrying.");
				try
				{
					Thread.sleep(500);
				}
				catch (InterruptedException interrupted)
				{
					Thread.currentThread().interrupt();
					disable("interrupted after " + reason);
					return;
				}
			}
		}
	}
}
