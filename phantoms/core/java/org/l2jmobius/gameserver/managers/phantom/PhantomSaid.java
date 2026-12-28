// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Что пешка сама сказала живому готовой строкой или сделала для него (позвала в пати, попросилась к нему). Мозги этих слов не писали: без них на «зачем звал?» пешка отвечала «я тебя не звал».<br>
 * Уходит с каждым запросом к мозгам, пока свежо; дважды в память разговора строка не ляжет — мозги узнают её по времени.
 * @author L2Hub
 */
final class PhantomSaid
{
	private static final long TTL = 1800000;
	private static final int KEEP = 6;
	private static final int PAIRS = 400;

	private record Line(long at, boolean event, String text)
	{
	}

	private static final Map<Long, Deque<Line>> LINES = new ConcurrentHashMap<>();

	private PhantomSaid()
	{
	}

	/** Сказал готовой строкой. */
	static void said(Player pawn, Player live, String text)
	{
		add(pawn, live, false, text, System.currentTimeMillis());
	}

	/** Сделал: пишется от второго лица, «ты …». */
	static void did(Player pawn, Player live, String text)
	{
		add(pawn, live, true, text, System.currentTimeMillis());
	}

	/** Прислал окно «вступить в пати?». */
	static void invited(Player leader, Player live)
	{
		did(leader, live, "ты сам(а) прислал(а) " + live.getName() + " приглашение в свою пати");
	}

	static void add(Player pawn, Player live, boolean event, String text, long now)
	{
		if ((pawn == null) || (live == null) || (text == null) || text.isBlank() || !PhantomCompanionManager.living(live))
		{
			return;
		}
		if (LINES.size() >= PAIRS)
		{
			LINES.values().removeIf(lines -> stale(lines, now));
		}
		final Deque<Line> lines = LINES.computeIfAbsent(pair(pawn, live), key -> new ArrayDeque<>());
		synchronized (lines)
		{
			lines.addLast(new Line(now, event, text));
			while (lines.size() > KEEP)
			{
				lines.removeFirst();
			}
		}
	}

	private static boolean stale(Deque<Line> lines, long now)
	{
		synchronized (lines)
		{
			return lines.isEmpty() || ((now - lines.peekLast().at()) > TTL);
		}
	}

	/** Поле {@code "said":[{"at":мс,"event":true,"text":"…"}],} или ничего. */
	static void json(StringBuilder sb, Player pawn, Player live, long now)
	{
		final Deque<Line> lines = LINES.get(pair(pawn, live));
		if (lines == null)
		{
			return;
		}
		synchronized (lines)
		{
			lines.removeIf(line -> (now - line.at()) > TTL);
			if (lines.isEmpty())
			{
				return;
			}
			sb.append("\"said\":[");
			for (Iterator<Line> it = lines.iterator(); it.hasNext();)
			{
				final Line line = it.next();
				sb.append("{\"at\":").append(line.at()).append(",\"event\":").append(line.event()).append(',');
				FakePlayerBrain.field(sb, "text", line.text()).append(it.hasNext() ? "}," : "}");
			}
			sb.append("],");
		}
	}

	private static long pair(Player pawn, Player live)
	{
		return ((long) pawn.getObjectId() << 32) | (live.getObjectId() & 0xffffffffL);
	}
}
