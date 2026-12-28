// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.script.State;

/** Вход охотника минует EnterWorld. Загружаем только один квест (Q216, Q618), без событий входа остальных скриптов и без записи в БД. */
final class PhantomGuildResume
{
	private PhantomGuildResume()
	{
	}

	static QuestState load(Player player, Quest quest) throws SQLException
	{
		final QuestState existing = quest.getQuestState(player, false);
		if (existing != null)
		{
			return existing;
		}

		final Map<String, String> rows = new HashMap<>();
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement stmt = con.prepareStatement("SELECT var, value FROM character_quests WHERE charId = ? AND name = ?"))
		{
			stmt.setInt(1, player.getObjectId());
			stmt.setString(2, quest.getName());
			try (ResultSet rs = stmt.executeQuery())
			{
				while (rs.next())
				{
					rows.put(rs.getString(1), rs.getString(2));
				}
			}
		}
		// Сначала прочитать всё, при ошибке не давать охотнику второй раз платить за старт.
		if (rows.isEmpty())
		{
			return quest.getQuestState(player, true);
		}
		final String name = rows.remove("<state>");
		if ((name == null) || !name.equals(State.getStateName(State.getStateId(name))))
		{
			throw new SQLException(quest.getName() + ": invalid quest state");
		}
		final QuestState result = new QuestState(quest, player, State.getStateId(name));
		rows.forEach(result::setInternal);
		return result;
	}
}
