// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.script.State;

/**
 * Квесты пешки из базы при входе (docs/PHANTOMS.md, раздел 4.252). Охотник входит мимо EnterWorld, и без этого после каждого входа в памяти у него квестов нет: одноразовый он сдал бы
 * снова, а отметка Completed в базе затёрлась бы.<br>
 * Поднимаются все строки разом, и чужие тоже: соски новичка помнит квест 57, задания гида — NewbieGuide. Событие «enter» скрипты не получают, в базу ничего не пишется.
 */
final class PhantomQuestStates
{
	private static final Logger LOGGER = Logger.getLogger(PhantomQuestStates.class.getName());
	private static final String STATE = "<state>";
	/** Стольких в секунду, если ключ включили в идущем мире: охотников тысяча, а база одна. */
	private static final int LATE = 50;

	/** Не прочиталось — ещё раз через столько: пешка живёт в мире сутками, и одна заминка базы не должна запереть ей ни квесты, ни профессию. */
	private static final long RETRY = 300000;

	/** Чьи строки читали. {@code ok} = {@code false} — не прочитались: до новой попытки квестами он не занимается. */
	private record Read(WeakReference<Player> player, boolean ok, long at)
	{
	}

	private static final Map<Integer, Read> READ = new ConcurrentHashMap<>();
	private static long _second;
	private static int _late;

	private PhantomQuestStates()
	{
	}

	/** Вошёл в мир. */
	static void entered(Player player)
	{
		boolean ok = false;
		try
		{
			load(player);
			ok = true;
		}
		catch (Exception e)
		{
			LOGGER.warning(PhantomQuestStates.class.getSimpleName() + ": " + player.getName() + ": quests are not loaded, the next try in " + (RETRY / 60000) + " min: " + e.getMessage());
		}
		READ.put(player.getObjectId(), new Read(new WeakReference<>(player), ok, System.currentTimeMillis()));
	}

	/**
	 * Вошёл, пока ключи были выключены, — читает сейчас: иначе сданный раньше квест он сдал бы ещё раз.
	 * @return что он сдал, неизвестно: ни брать, ни сдавать нельзя
	 */
	static boolean broken(Player player)
	{
		Read read = READ.get(player.getObjectId());
		if ((read == null) || (read.player().get() != player) || (!read.ok() && ((System.currentTimeMillis() - read.at()) >= RETRY)))
		{
			if (!late())
			{
				return true;
			}
			entered(player);
			read = READ.get(player.getObjectId());
		}
		return !read.ok();
	}

	private static synchronized boolean late()
	{
		final long second = System.currentTimeMillis() / 1000;
		if (second != _second)
		{
			_second = second;
			_late = 0;
		}
		return ++_late <= LATE;
	}

	/**
	 * Сначала прочитать всё, потом ставить: оборвалось на середине — в памяти не остаётся половины.
	 * @return сколько квестов поднято
	 */
	static int load(Player player) throws SQLException
	{
		final Map<String, Map<String, String>> quests = new LinkedHashMap<>();
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement stmt = con.prepareStatement("SELECT name, var, value FROM character_quests WHERE charId = ?"))
		{
			stmt.setInt(1, player.getObjectId());
			try (ResultSet rs = stmt.executeQuery())
			{
				while (rs.next())
				{
					quests.computeIfAbsent(rs.getString(1), name -> new LinkedHashMap<>()).put(rs.getString(2), rs.getString(3));
				}
			}
		}
		for (Map.Entry<String, Map<String, String>> entry : quests.entrySet())
		{
			final String state = entry.getValue().get(STATE);
			if ((state != null) && !state.equals(State.getStateName(State.getStateId(state))))
			{
				// Незнакомое состояние Mobius прочёл бы как «не брал».
				throw new SQLException(entry.getKey() + ": unknown quest state " + state);
			}
		}
		int count = 0;
		for (Map.Entry<String, Map<String, String>> entry : quests.entrySet())
		{
			// Скрипта нет — строки в базе не трогать: они вернутся вместе с ним.
			final Quest quest = ScriptManager.getInstance().getScript(entry.getKey());
			if ((quest == null) || (quest.getQuestState(player, false) != null))
			{
				continue;
			}
			// Строк без состояния у Mobius много: переменные пишутся и у неначатого квеста (задания гида).
			final String state = entry.getValue().remove(STATE);
			final QuestState result = new QuestState(quest, player, state == null ? State.CREATED : State.getStateId(state));
			entry.getValue().forEach(result::setInternal);
			count++;
		}
		return count;
	}
}
