// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.Location;

/**
 * Дальний обход по дороге на спот, только если обычное поле кончилось без пути.
 * Поиск получает одни координаты. Состояние пешки проверяет и меняет её собственный тик.
 */
final class PhantomSpotPaths
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSpotPaths.class.getName());
	private static final int KEEP = 512;
	private static final ThreadPoolExecutor SEARCH = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(32), task ->
	{
		final Thread thread = new Thread(task, "PhantomSpotPaths");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		return thread;
	});
	private static final Map<Way, Entry> CACHE = new LinkedHashMap<>(64, 0.75f, true);
	static
	{
		SEARCH.allowCoreThreadTimeOut(true);
	}

	private PhantomSpotPaths()
	{
	}

	/** Даже на соседней клетке может оказаться стена. Одну дорогу разделяют только одинаковые старты и входы. */
	record Way(int x, int y, int z, int tx, int ty, int tz, int reach)
	{
	}

	private static final class Entry
	{
		final CompletableFuture<PhantomPath.Result> result = new CompletableFuture<>();
		long finished;
	}

	record Ticket(Way way, boolean nearby, CompletableFuture<PhantomPath.Result> result)
	{
		/** Два охотника не должны разделять изменяемые координаты. */
		List<Location> points()
		{
			final PhantomPath.Result path = result.getNow(null);
			return (path == null) || (path.points() == null) ? null : path.points().stream().map(p -> new Location(p.getX(), p.getY(), p.getZ())).toList();
		}
	}

	static synchronized Ticket ask(Way way, PhantomPath.State state, int instanceId, boolean nearby)
	{
		if ((state != PhantomPath.State.NO_PATH) || (instanceId != 0))
		{
			return null;
		}
		final Entry known = CACHE.get(way);
		if (known != null)
		{
			final PhantomPath.Result result = known.result.getNow(null);
			if ((result == null) || !result.state().expired(known.finished, System.currentTimeMillis()))
			{
				return new Ticket(way, nearby, known.result);
			}
		}
		final Entry entry = new Entry();
		try
		{
			SEARCH.execute(() -> search(way, entry));
		}
		catch (RejectedExecutionException full)
		{
			// Очередь занята. В общем тике поиска не будет даже при перегрузке.
			return null;
		}
		CACHE.put(way, entry);
		if (CACHE.size() > KEEP)
		{
			CACHE.remove(CACHE.keySet().iterator().next());
		}
		return new Ticket(way, nearby, entry.result);
	}

	private static void search(Way way, Entry entry)
	{
		PhantomPath.Result answer;
		try
		{
			answer = PhantomPath.wide(way.x(), way.y(), way.z(), way.tx(), way.ty(), way.tz(), way.reach());
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "PhantomSpotPaths: " + way, e);
			answer = new PhantomPath.Result(PhantomPath.State.TEMPORARY, null);
		}
		entry.finished = System.currentTimeMillis();
		entry.result.complete(answer);
	}
}
