// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.RelicCollectionData;
import org.l2jmobius.gameserver.data.xml.RelicData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.RelicGrade;
import org.l2jmobius.gameserver.entity.actor.holders.player.PlayerRelicCollectionData;
import org.l2jmobius.gameserver.entity.actor.holders.player.PlayerRelicData;

/** Общий достигнутый уровень и реликвии профессиональных напарников 542. */
final class ProfessionRelics
{
	private static final Logger LOGGER = Logger.getLogger(ProfessionRelics.class.getName());
	private static final Map<Player, RelicGrade> APPLIED = Collections.synchronizedMap(new WeakHashMap<>());
	private static final String CREATE = "CREATE TABLE IF NOT EXISTS l2hub_profession_relic_progress (id TINYINT PRIMARY KEY, max_level SMALLINT UNSIGNED NOT NULL) ENGINE=InnoDB";
	private static final String SAVE = "INSERT INTO l2hub_profession_relic_progress (id, max_level) VALUES (1, ?) ON DUPLICATE KEY UPDATE max_level=GREATEST(max_level, VALUES(max_level))";
	private static int persistedLevel = -1;
	private static int observedLevel;
	private static long retryAt;

	private ProfessionRelics()
	{
	}

	/** При первом запуске учитываем также уже созданных и отозванных напарников. */
	private static int existingLevel(Connection connection) throws SQLException
	{
		int level = 0;
		try (var statement = connection.prepareStatement("SELECT char_name, level FROM characters WHERE account_name=?"))
		{
			statement.setString(1, PhantomsConfig.PHANTOM_ACCOUNT);
			try (var rows = statement.executeQuery())
			{
				while (rows.next())
				{
					final PhantomTemplate template = PhantomData.getInstance().getTemplate(PersonalCompanionNames.canonical(rows.getString("char_name")));
					if ((template != null) && (template.getProfession() != null))
					{
						level = Math.max(level, rows.getInt("level"));
					}
				}
			}
		}
		return level;
	}

	private static synchronized int observe(int level)
	{
		observedLevel = Math.max(observedLevel, level);
		if ((persistedLevel >= observedLevel) || (System.currentTimeMillis() < retryAt))
		{
			return persistedLevel;
		}
		try (Connection connection = DatabaseFactory.getConnection(); var statement = connection.createStatement())
		{
			if (persistedLevel < 0)
			{
				statement.executeUpdate(CREATE);
				observedLevel = Math.max(observedLevel, existingLevel(connection));
			}
			try (var save = connection.prepareStatement(SAVE))
			{
				save.setInt(1, observedLevel);
				save.executeUpdate();
			}
			try (var rows = statement.executeQuery("SELECT max_level FROM l2hub_profession_relic_progress WHERE id=1"))
			{
				if (rows.next())
				{
					persistedLevel = rows.getInt(1);
					observedLevel = Math.max(observedLevel, persistedLevel);
				}
			}
		}
		catch (SQLException e)
		{
			retryAt = System.currentTimeMillis() + 30000;
			LOGGER.log(Level.WARNING, "Не удалось сохранить общий уровень реликвий напарников.", e);
		}
		return persistedLevel;
	}

	private static RelicGrade grade(int level)
	{
		if (level >= 82)
		{
			return RelicGrade.RARE;
		}
		if (level >= 80)
		{
			return RelicGrade.SUPERIOR;
		}
		if (level >= 76)
		{
			return RelicGrade.ENHANCED;
		}
		return level >= 61 ? RelicGrade.COMMON : RelicGrade.NONE;
	}

	static void refresh(Player player, boolean rebuild)
	{
		// Общее сохранение не берёт блокировки других игроков. Каждый вызванный
		// напарник получает новый ранг на своём следующем такте.
		synchronized (player)
		{
			final RelicGrade unlocked = grade(observe(player.getLevel()));
			final RelicGrade applied = APPLIED.get(player);
			if ((applied == unlocked) && !rebuild)
			{
				return;
			}
			if ((unlocked == RelicGrade.NONE) && player.getRelics().isEmpty())
			{
				APPLIED.put(player, unlocked);
				return;
			}
			final List<PlayerRelicData> relics = new ArrayList<>();
			final Set<Integer> ids = new HashSet<>();
			for (RelicGrade rank : List.of(RelicGrade.COMMON, RelicGrade.ENHANCED, RelicGrade.SUPERIOR, RelicGrade.RARE))
			{
				if (rank.ordinal() > unlocked.ordinal())
				{
					break;
				}
				for (var relic : RelicData.getInstance().getRelicsByGrade(rank))
				{
					ids.add(relic.getRelicId());
					relics.add(new PlayerRelicData(relic.getRelicId(), 0, 0, 0, 0));
				}
			}
			final List<PlayerRelicCollectionData> collections = new ArrayList<>();
			for (var collection : RelicCollectionData.getInstance().getRelicCollections())
			{
				if ((collection.getRelics().size() != collection.getCompleteCount()) || collection.getRelics().stream().anyMatch(relic -> (relic.getEnchantLevel() != 0) || !ids.contains(relic.getRelicId())))
				{
					continue;
				}
				int index = 0;
				for (var relic : collection.getRelics())
				{
					collections.add(new PlayerRelicCollectionData(collection.getCollectionId(), relic.getRelicId(), 0, index++));
				}
			}
			player.replaceProfessionRelics(relics, collections);
			APPLIED.put(player, unlocked);
		}
	}
}
