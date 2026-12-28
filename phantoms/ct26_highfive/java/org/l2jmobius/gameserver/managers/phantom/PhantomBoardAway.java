// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Away;

/** L2Hub: «Пока тебя не было» на главной доски (docs/BOARD.md): свой герой под ИИ, записи летописи о тебе, клане и друзьях, потом самое громкое в мире. Только то, что было на деле. */
final class PhantomBoardAway
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBoardAway.class.getName());
	private static final long KEEP = 60000;
	private static final long DAY = 86400000;
	/** Сервер пишет время выхода чуть позже, чем ИИ отпускает героя. */
	private static final long LAG = 60000;
	private static final int KEPT = 200;

	/** У одного игрока две выборки, отлучка и сутки: на одном месте они вытесняли бы друг друга на каждом щелчке. */
	private record Key(int player, boolean away)
	{
	}

	private record Kept(long at, long since, List<String> lines)
	{
	}

	private static final Map<Key, Kept> KEEPING = new ConcurrentHashMap<>();

	private PhantomBoardAway()
	{
	}

	/** @param away случилось без игрока; иначе это новости последних суток */
	record News(boolean away, List<String> lines)
	{
	}

	/** @return что было, пока игрока не было; первый вход или тихая отлучка — чем мир жил последние сутки */
	static News news(Player player, int limit)
	{
		final List<String> lines = lines(player, limit);
		return lines.isEmpty() ? new News(false, kept(player, false, System.currentTimeMillis() - DAY, Long.MAX_VALUE, limit)) : new News(true, lines);
	}

	private static List<String> lines(Player player, int limit)
	{
		final Away away = PhantomAlts.lastAway(player.getObjectId());
		final boolean led = led(away, player.getLastAccess());
		final long since = led ? away.since() : player.getLastAccess();
		if (since <= 0)
		{
			return List.of();
		}
		final List<String> lines = new ArrayList<>();
		if (led)
		{
			lines.add(hero(player.getName(), away.from(), away.to(), away.company(), PhantomSpeech.en()));
		}
		// Под ИИ герой в мире давно, его «вход» — возвращение хозяина; а отпустил ИИ героя раньше — граница, как у всех, вход.
		final long entered = entered(System.currentTimeMillis(), player.getOnlineTimeMillis());
		lines.addAll(kept(player, true, since, led ? Math.max(away.until(), entered) : entered, limit));
		return lines.subList(0, Math.min(limit, lines.size()));
	}

	/**
	 * Когда игрок вошёл: всё позже случилось уже при нём.
	 * @param online сколько он в игре, мс; у Mobius это int, и после 24 суток без выхода число уходит в минус
	 */
	static long entered(long now, int online)
	{
		return now - Integer.toUnsignedLong(online);
	}

	/** Летопись лежит в файле: перечитываем раз в минуту, а не на щелчок. Начало сдвинулось меньше чем на минуту — то же самое. */
	private static List<String> kept(Player player, boolean away, long since, long until, int limit)
	{
		final long now = System.currentTimeMillis();
		final Key key = new Key(player.getObjectId(), away);
		Kept kept = KEEPING.get(key);
		if ((kept == null) || (Math.abs(kept.since() - since) >= KEEP) || (Math.abs(now - kept.at()) >= KEEP))
		{
			if (KEEPING.size() > KEPT)
			{
				KEEPING.clear();
			}
			kept = new Kept(now, since, chronicle(player, since, until, limit));
			KEEPING.put(key, kept);
		}
		return kept.lines();
	}

	/** Героя вёл ИИ именно в эту отлучку: после обычного выхода и входа отчёт уже старый. */
	static boolean led(Away away, long lastAccess)
	{
		return (away != null) && ((away.until() + LAG) >= lastAccess);
	}

	/** Герой оставался в мире: уровень называем, только когда он вырос. */
	static String hero(String name, int from, int to, List<String> company, boolean en)
	{
		final String grown = to > from ? (en ? ", now level " + to : ": теперь " + to + "-й уровень") : "";
		final List<String> known = company.stream().filter(one -> !PhantomBiography.hidden(one)).limit(3).toList();
		final String with = known.isEmpty() ? "" : (en ? ". Together with " : ". Вместе с ") + String.join(", ", known);
		return name + (en ? " stayed in the world, led by the AI" : ": в мире без тебя, вёл ИИ") + grown + with + ".";
	}

	private static List<String> chronicle(Player player, long since, long until, int limit)
	{
		final List<String> friends = new ArrayList<>();
		for (int id : player.getFriendList())
		{
			final String name = CharInfoTable.getInstance().getNameById(id);
			if (name != null)
			{
				friends.add(name);
			}
		}
		try
		{
			// С запасом: часть записей ниже отсеется.
			return PhantomWelcome.lines(player, since, until, friends, limit * 3).stream().filter(text -> !PhantomBiography.hiddenText(text)).limit(limit).map(text -> PhantomBoard.clean(PhantomBoardHome.cut(text, 76))).toList();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomBoardAway.class.getSimpleName() + ": " + player.getName(), e);
			return List.of();
		}
	}
}
