// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.l2jmobius.gameserver.config.custom.AutoPlayConfig;
import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;

/** L2Hub: что в этом мире включено для доски (docs/BOARD.md): кнопка выключенного не показывается. Файл перечитывается, когда его поменяли. */
final class PhantomBoardTown
{
	private static final Path TOWN = Path.of("./config/Custom/L2HubTown.ini");

	private static Properties _town = new Properties();
	private static long _read = -1;

	private PhantomBoardTown()
	{
	}

	/** @param key выключатель L2HubTown.ini; нет файла или ключа — включено, как у прежней доски */
	static synchronized boolean on(String key)
	{
		final long changed = TOWN.toFile().lastModified();
		if (changed != _read)
		{
			final Properties town = new Properties();
			try (InputStream in = Files.newInputStream(TOWN))
			{
				town.load(in);
			}
			catch (Exception e)
			{
				town.clear();
			}
			_town = town;
			_read = changed;
		}
		return !"false".equalsIgnoreCase(_town.getProperty(key, "True").trim());
	}

	/** Бафы с доски: баффер в мире есть, и на доске их не выключили ({@code CommunityEnableBuffs}). */
	static boolean buffs()
	{
		return CommunityBoardConfig.COMMUNITYBOARD_ENABLE_BUFFS && on("TownBuffer");
	}

	/** Страница баффера: на ней и бафы, и хил, пункт меню нужен, пока включено хоть что-то. */
	static boolean buffer()
	{
		return buffs() || (CommunityBoardConfig.COMMUNITYBOARD_ENABLE_HEAL && on("TownBuffer"));
	}

	static boolean recent()
	{
		return CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT;
	}

	static boolean teleports()
	{
		return CommunityBoardConfig.COMMUNITYBOARD_ENABLE_TELEPORTS;
	}

	static boolean autoPlay()
	{
		return AutoPlayConfig.ENABLE_AUTO_PLAY;
	}
}
