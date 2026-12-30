// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/** Подписи в списках баффера. Имя самого умения остаётся прежним, в том числе для поиска и логики боя. */
public final class PhantomBuffNames
{
	private static final Properties NAMES = load();

	private PhantomBuffNames()
	{
	}

	private static Properties load()
	{
		final Properties names = new Properties();
		// Имена из High Five подходят тем же трём хроникам, что и названия профессий.
		if (PhantomCompat.HIGH_FIVE_CLASS_NAMES)
		{
			final Path path = Path.of("data/L2HubBuffNames.properties");
			try (var reader = Files.newBufferedReader(path))
			{
				names.load(reader);
			}
			catch (IOException | IllegalArgumentException e)
			{
				names.clear();
				Logger.getLogger(PhantomBuffNames.class.getName()).warning(path + ": " + e.getMessage());
			}
		}
		return names;
	}

	/** В другом датапаке тот же номер может принадлежать иному умению. */
	public static String display(Skill skill)
	{
		final String name = skill.getName();
		if (!PhantomCompat.HIGH_FIVE_CLASS_NAMES || "en".equals(L2HubWorldConfig.LANGUAGE) || (name == null))
		{
			return name;
		}
		return NAMES.getProperty(skill.getId() + "." + name, name);
	}
}
