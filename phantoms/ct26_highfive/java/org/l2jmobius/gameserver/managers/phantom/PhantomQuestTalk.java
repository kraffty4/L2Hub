// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;

/**
 * Разговор пешки с NPC квеста (docs/PHANTOMS.md, раздел 4.252): те же {@code onTalk} и {@code onEvent}, что у игрока, по ссылкам {@code bypass … Quest <квест> <событие>} из html.
 * Один на всех: профа ({@link PhantomProfessionQuest}), квест вместе с живым ({@link PhantomQuestTogether}) и обычные квесты.
 */
final class PhantomQuestTalk
{
	private static final Logger LOGGER = Logger.getLogger(PhantomQuestTalk.class.getName());
	private static final Pattern LINK = Pattern.compile("bypass (?:-h )?(?:npc_%objectId%_)?(?:Script|Quest) (\\S+) ([^\"]+)\"");
	/** Столько страниц подряд. */
	private static final int PAGES = 8;
	/** Столько раз начнёт разговор заново, упёршись в страницу без дела. */
	private static final int RETRIES = 6;
	/** Подошёл. */
	private static final int NEAR = 120;

	/** Право владельца квеста на событие. */
	interface Guard
	{
		/** @return событие владелец взял на себя или не дал: разговор окончен */
		boolean takes(String event);
	}

	/** Когда дочитает диалог; 0 — ещё идёт к NPC. */
	static final class Visit
	{
		long readAt;
	}

	private PhantomQuestTalk()
	{
	}

	/**
	 * Состояние квеста для «сдвинулось ли»: шаг, память и предметы квеста.
	 */
	static String signature(Player player, Quest quest)
	{
		final QuestState qs = quest.getQuestState(player, false);
		final StringBuilder sb = new StringBuilder();
		sb.append(qs == null ? "-" : (qs.isStarted() ? "s" : (qs.isCompleted() ? "c" : "n")) + qs.getCond() + "/" + qs.getMemoState());
		final int[] items = quest.getRegisteredItemIds();
		if (items != null)
		{
			for (int id : items)
			{
				final Item item = player.getInventory().getItemByItemId(id);
				if (item != null)
				{
					sb.append(' ').append(id).append(':').append(item.getCount());
				}
			}
		}
		return sb.toString();
	}

	/**
	 * Разговор, как у игрока: {@code onTalk}, потом ссылки этого квеста из html по очереди, пока они есть.
	 */
	static void talk(Quest quest, Npc npc, Player player)
	{
		talk(quest, npc, player, event -> false);
	}

	static void talk(Quest quest, Npc npc, Player player, Guard guard)
	{
		try
		{
			String res = quest.onTalk(npc, player);
			final Set<String> seen = new HashSet<>();
			for (int i = 0; (i < PAGES) && (res != null); i++)
			{
				final String html = page(quest, player, res);
				if (html == null)
				{
					return;
				}
				String next = null;
				final Matcher m = LINK.matcher(html);
				while (m.find() && (next == null))
				{
					final String event = m.group(2).strip();
					if (m.group(1).equals(quest.getName()) && seen.add(event))
					{
						next = event;
					}
				}
				if ((next == null) || guard.takes(next))
				{
					return;
				}
				res = quest.onEvent(next, npc, player);
			}
		}
		catch (Exception e)
		{
			failed(quest, npc, player, e);
		}
	}

	/**
	 * Разговор обычного квеста: ссылку выбирают правила, а не порядок в html.
	 * @return квест сдвинулся
	 */
	static boolean converse(Quest quest, Npc npc, Player player, PhantomRealQuestModel.Dialog dialog)
	{
		// Неначатый квест после первого onTalk появляется в памяти: это ещё не сдвиг.
		quest.getQuestState(player, true);
		final String before = signature(player, quest);
		try
		{
			for (int i = 0; i < RETRIES; i++)
			{
				dialog.start();
				String res = quest.onTalk(npc, player);
				for (int j = 0; (j < PAGES) && (res != null); j++)
				{
					final String html = page(quest, player, res);
					final String next = html == null ? null : dialog.next(html == res ? "" : res, links(html, quest.getName()));
					res = next == null ? null : quest.onEvent(next, npc, player);
				}
				if (!dialog.again(!before.equals(signature(player, quest))))
				{
					break;
				}
			}
		}
		catch (Exception e)
		{
			failed(quest, npc, player, e);
		}
		return !before.equals(signature(player, quest));
	}

	private static List<String> links(String html, String quest)
	{
		final List<String> links = new ArrayList<>();
		final Matcher m = LINK.matcher(html);
		while (m.find())
		{
			if (m.group(1).equals(quest))
			{
				links.add(m.group(2).strip());
			}
		}
		return links;
	}

	private static String page(Quest quest, Player player, String res)
	{
		return (res.endsWith(".htm") || res.endsWith(".html")) ? quest.getHtm(player, res) : res;
	}

	private static void failed(Quest quest, Npc npc, Player player, Exception e)
	{
		LOGGER.warning(PhantomQuestTalk.class.getSimpleName() + ": " + player.getName() + " Q" + quest.getId() + " at " + npc.getId() + ": " + e);
	}

	/** @return NPC, который сейчас стоит в мире, или {@code null} */
	static Npc npc(int id)
	{
		final Spawn spawn = SpawnTable.getInstance().getAnySpawn(id);
		final Npc npc = spawn == null ? null : spawn.getLastSpawn();
		return (npc != null) && npc.isSpawned() ? npc : null;
	}

	/**
	 * Подойти вплотную и прочесть диалог: живой тоже стоит у NPC пару секунд. Дальняя дорога — не здесь.
	 * @return дочитал, пора говорить
	 */
	static boolean ready(Player player, Npc npc, Visit visit, long now)
	{
		if (player.calculateDistance2D(npc) > NEAR)
		{
			visit.readAt = 0;
			if (player.isSitting())
			{
				player.standUp();
			}
			else if (!player.isMoving())
			{
				player.setRunning();
				player.getAI().setIntentionMoveTo(new Location(npc.getX() + Rnd.get(-60, 60), npc.getY() + Rnd.get(-60, 60), npc.getZ()));
			}
			return false;
		}
		return read(visit, now);
	}

	/** Стоит у NPC и читает. */
	static boolean read(Visit visit, long now)
	{
		if (visit.readAt == 0)
		{
			visit.readAt = now + Rnd.get(2500, 6000);
			return false;
		}
		if (now < visit.readAt)
		{
			return false;
		}
		visit.readAt = 0;
		return true;
	}
}
