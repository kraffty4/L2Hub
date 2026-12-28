// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;

/**
 * L2Hub: самопроверка доски по вкладкам ({@code HuntersSelfTest = BOARDTABS}, docs/BOARD.md). Трое охотников по очереди играют игрока и обходят все страницы по ссылкам: ошибка, незакрытый
 * тег, длина, время первого и второго открытия. Кнопки-действия не нажимает. Готовые страницы складывает в {@code log/L2HubBoardPages}. Закладку добавляет одну — только на копии базы.
 */
final class PhantomBoardTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBoardTest.class.getName());
	private static final String TAG = "SelfTest BOARDTABS: ";
	private static final Path PAGES = Path.of("./log/L2HubBoardPages");
	private static final Pattern LINK = Pattern.compile("bypass (?:-h )?(_bbspage [^\"$]+)\"");
	private static final String[] TAGS = { "table", "tr", "td", "font", "center", "a" };
	private static final int MOST = 90;
	private static final int LIMIT = 16250;
	private static final int SLOW = 100;

	private int _ok;
	private final List<String> _wrong = new ArrayList<>();

	private PhantomBoardTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomBoardTest().run(online));
	}

	private void run(List<Player> online)
	{
		try
		{
			Files.createDirectories(PAGES);
			final List<Player> free = online.stream().filter(player -> !player.isDead() && !PhantomManager.getInstance().isSecret(player)).sorted(Comparator.comparingInt(Player::getLevel)).toList();
			final Set<Player> who = new LinkedHashSet<>();
			free.stream().filter(player -> player.getClan() == null).findFirst().ifPresent(who::add);
			free.stream().filter(player -> (player.getClan() != null) && !player.isClanLeader()).findFirst().ifPresent(who::add);
			free.reversed().stream().filter(Player::isClanLeader).findFirst().ifPresent(who::add);
			note(who.size() == 3, "a loner, a clan member and a clan leader are found");
			int number = 0;
			for (Player player : who)
			{
				walk(player, ++number);
			}
			who.stream().findFirst().ifPresent(this::favorite);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, TAG + e, e);
			_wrong.add("" + e);
		}
		LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
	}

	private void walk(Player player, int number)
	{
		final Deque<String> ahead = new ArrayDeque<>();
		for (PhantomBoard.Tab tab : PhantomBoard.Tab.values())
		{
			PhantomBoard.items(tab).stream().map(PhantomBoard.Item::bypass).filter(bypass -> bypass.startsWith(PhantomBoard.COMMAND + " ")).forEach(ahead::add);
		}
		final Set<String> seen = new LinkedHashSet<>(ahead);
		int pages = 0;
		long slowest = 0;
		String slow = "";
		while (!ahead.isEmpty() && (pages < MOST))
		{
			final String command = ahead.poll();
			final long begun = System.nanoTime();
			final String html = PhantomBoard.render(player, command);
			final long first = (System.nanoTime() - begun) / 1000000;
			final long again = System.nanoTime();
			PhantomBoard.render(player, command);
			final long second = (System.nanoTime() - again) / 1000000;
			pages++;
			if (html == null)
			{
				note(false, command + " gives no page");
				continue;
			}
			if (first > slowest)
			{
				slowest = first;
				slow = command;
			}
			final String broken = broken(html);
			if (!broken.isEmpty() || (second > SLOW))
			{
				note(false, command + " for " + player.getName() + ": " + broken + (second > SLOW ? " slow again, " + second + " ms" : ""));
			}
			LOGGER.info(TAG + number + " " + command + ": " + html.length() + " chars, " + first + " ms, then " + second + " ms.");
			try
			{
				Files.write(PAGES.resolve(number + "_" + command.substring(PhantomBoard.COMMAND.length() + 1).replaceAll("[^a-z0-9]+", "_") + ".html"), html.getBytes(StandardCharsets.UTF_8));
			}
			catch (Exception e)
			{
				LOGGER.warning(TAG + e);
			}
			for (Matcher link = LINK.matcher(html); link.find();)
			{
				final String next = link.group(1).strip();
				// Закладка из действия — страница, на которой его нажали: совпало с командой — значит, это сама страница.
				if (next.equals(PhantomBoard.bookmark(next)) && seen.add(next))
				{
					ahead.add(next);
				}
			}
		}
		note(pages > 15, number + ": " + player.getName() + " (" + player.getLevel() + (player.getClan() == null ? "" : ", " + player.getClan().getName()) + ") opened " + pages + " pages, the slowest is " + slow + ", " + slowest + " ms");
	}

	/** Что в странице сломано; пусто — ничего. */
	private static String broken(String html)
	{
		final StringBuilder sb = new StringBuilder();
		for (String tag : TAGS)
		{
			final int open = count(html, "<" + tag + "[ >]");
			final int shut = count(html, "</" + tag + ">");
			if (open != shut)
			{
				sb.append(' ').append(tag).append(' ').append(open).append('/').append(shut);
			}
		}
		if (html.length() >= LIMIT)
		{
			sb.append(" too long, ").append(html.length());
		}
		if (html.contains(">null<") || html.contains(" null ") || html.contains("Страница не открылась") || html.contains("could not be opened"))
		{
			sb.append(" null or an error page");
		}
		final PhantomTemplate quiet = PhantomData.getInstance().getReaper();
		if ((quiet != null) && html.toLowerCase().contains(quiet.getName().toLowerCase()))
		{
			sb.append(" a name that must not be there");
		}
		return sb.toString();
	}

	private static int count(String html, String pattern)
	{
		return (int) Pattern.compile(pattern).matcher(html).results().count();
	}

	/** «Add Fav.» дважды на одной странице: в базе одна закладка. */
	private void favorite(Player player)
	{
		PhantomBoard.open(player, PhantomBoard.COMMAND + " lands");
		CommunityBoardHandler.getInstance().handleParseCommand("bbs_add_fav", player);
		PhantomBoard.open(player, PhantomBoard.COMMAND + " lands");
		CommunityBoardHandler.getInstance().handleParseCommand("bbs_add_fav", player);
		final String html = PhantomBoard.render(player, PhantomBoard.COMMAND + " favorite");
		final int links = html == null ? 0 : count(html, "bypass (-h )?_bbspage lands\"");
		note(links == 1, "one bookmark after two presses, links " + links);
	}

	private void note(boolean ok, String what)
	{
		if (ok)
		{
			_ok++;
		}
		else
		{
			_wrong.add(what);
		}
		LOGGER.info(TAG + (ok ? "ok: " : "WRONG: ") + what + ".");
	}
}
