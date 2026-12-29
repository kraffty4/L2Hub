// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;

/** Русские названия классов. Лаунчер читает тот же файл из модуля. */
final class PhantomClassNames
{
	private static final Properties NAMES = load();

	private PhantomClassNames()
	{
	}

	private static Properties load()
	{
		final Properties names = new Properties();
		if (PhantomCompat.HIGH_FIVE_CLASS_NAMES)
		{
			final Path path = Path.of("data/L2HubClassNames.properties");
			try (var reader = Files.newBufferedReader(path))
			{
				names.load(reader);
			}
			catch (IOException | IllegalArgumentException e)
			{
				names.clear();
				Logger.getLogger(PhantomClassNames.class.getName()).warning(path + ": " + e.getMessage());
			}
		}
		return names;
	}

	/** В истории номер хранится в общем числовом поле события. Пустое имя было скрыто при записи. */
	static String display(long id, String fallback)
	{
		if (!PhantomCompat.HIGH_FIVE_CLASS_NAMES || "en".equals(L2HubWorldConfig.LANGUAGE) || fallback.isEmpty())
		{
			return fallback;
		}
		final String name = NAMES.getProperty(Long.toString(id));
		return ((name == null) || name.isBlank()) ? fallback : name.strip();
	}
}
