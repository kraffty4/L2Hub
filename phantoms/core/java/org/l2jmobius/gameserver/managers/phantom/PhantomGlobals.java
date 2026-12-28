// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;

/**
 * L2Hub: сохранить сразу только названные глобальные переменные. В High Five один монитор с полным
 * сохранением мира. Здесь строки, которые должны лечь вместе, пишет один запрос.
 */
final class PhantomGlobals
{
	private static final Logger LOGGER = Logger.getLogger(PhantomGlobals.class.getName());

	private static final String SAVE = "REPLACE INTO global_variables (var, value) VALUES (?, ?)";
	private static final String DROP = "DELETE FROM global_variables WHERE var=?";

	private PhantomGlobals()
	{
	}

	/**
	 * Значения берутся из памяти под общим замком: два сохранения подряд не положат старое поверх нового.
	 * @param names переменные; той, которой в памяти уже нет, не станет и в базе
	 * @return база записала
	 */
	static boolean save(String... names)
	{
		final GlobalVariablesManager variables;
		try
		{
			variables = GlobalVariablesManager.getInstance();
		}
		catch (IllegalStateException e)
		{
			LOGGER.log(Level.WARNING, "PhantomGlobals: таблица мира ещё не загружена, запись отменена.", e);
			return false;
		}
		synchronized (variables)
		{
			return saveRows(variables, names);
		}
	}

	private static boolean saveRows(GlobalVariablesManager variables, String[] names)
	{
		final List<String> rows = new ArrayList<>();
		final List<String> gone = new ArrayList<>();
		for (String name : names)
		{
			final String value = variables.getString(name, null);
			if (value == null)
			{
				gone.add(name);
			}
			else
			{
				rows.add(name);
				rows.add(value);
			}
		}

		try (Connection con = DatabaseFactory.getConnection())
		{
			if (!rows.isEmpty())
			{
				try (PreparedStatement ps = con.prepareStatement(SAVE + ", (?, ?)".repeat((rows.size() / 2) - 1)))
				{
					for (int i = 0; i < rows.size(); i++)
					{
						ps.setString(i + 1, rows.get(i));
					}
					ps.execute();
				}
			}
			for (String name : gone)
			{
				try (PreparedStatement ps = con.prepareStatement(DROP))
				{
					ps.setString(1, name);
					ps.execute();
				}
			}
			return true;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomGlobals.class.getSimpleName() + ": could not save " + String.join(", ", names) + ", the next save of the world will.", e);
			return false;
		}
	}
}
