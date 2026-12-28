// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;

/**
 * L2Hub: доска Alt+B, закладки игрока и готовые (docs/BOARD.md). Хранит их штатная таблица {@code bbs_favorites}. «Add Fav.» клиента присылает команду без адреса: страницу берём ту, что
 * игрок открыл последней ({@link PhantomBoard#bookmark}).
 * <p>
 * {@code _bbspage favorite [ready]}, {@code add} — «Add Fav.», {@code take <номер>} — готовая, {@code drop <номер>} — убрать.
 */
final class PhantomBoardFavorite implements PhantomBoard.Page
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBoardFavorite.class.getName());

	static final PhantomBoardFavorite INSTANCE = new PhantomBoardFavorite();
	/** Больше строк с воздухом на экран без прокрутки не входит. */
	private static final int LIMIT = 12;

	record Mark(int id, String title, String page)
	{
	}

	private PhantomBoardFavorite()
	{
	}

	@Override
	public String html(Player player, String[] args)
	{
		final boolean en = PhantomSpeech.en();
		final String what = args.length > 0 ? args[0] : "";
		String said = "";
		try
		{
			List<Mark> marks = load(player);
			if (what.equals("add"))
			{
				said = add(player, marks, entry(CommunityBoardHandler.getInstance().removeBypass(player)), en);
			}
			else if (what.equals("take") && (args.length > 1))
			{
				final List<String> ready = ready(player.getLevel(), PhantomBoardTown.teleports(), PhantomBoardHerald.open());
				final int number = args[1].matches("\\d{1,2}") ? Integer.parseInt(args[1]) : ready.size();
				said = number < ready.size() ? add(player, marks, new Mark(0, PhantomBoard.name(ready.get(number)), ready.get(number)), en) : "";
			}
			else if (what.equals("drop") && (args.length > 1) && args[1].matches("\\d{1,9}"))
			{
				drop(player, marks, Integer.parseInt(args[1]));
			}
			marks = what.isEmpty() || what.equals("ready") ? marks : load(player);
			return what.equals("ready") || what.equals("take") ? readyPage(player, marks, said, en) : marksPage(player, unique(marks), what.equals("page") && (args.length > 1) ? PhantomBoardKit.number(args, 1) : 0, said, en);
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + player.getName(), e);
			return PhantomBoard.title(Tab.FAVORITE.title(), "") + PhantomBoard.box("", PhantomBoard.color(PhantomBoard.TEXT, en ? "The database did not answer. Try again." : "База не ответила. Попробуй ещё раз."));
		}
	}

	// ---------- Закладки ----------

	private static List<Mark> load(Player player) throws SQLException
	{
		return PhantomArchive.select("SELECT favId, favTitle, favBypass FROM bbs_favorites WHERE playerId = ? ORDER BY favAddDate DESC, favId DESC", rs -> new Mark(rs.getInt(1), rs.getString(2), rs.getString(3)), player.getObjectId());
	}

	/** Прежняя доска плодила одинаковые: показываем одну. */
	static List<Mark> unique(List<Mark> marks)
	{
		final List<Mark> unique = new ArrayList<>();
		for (Mark mark : marks)
		{
			if (unique.stream().noneMatch(other -> other.page().equals(mark.page())))
			{
				unique.add(mark);
			}
		}
		return unique;
	}

	/**
	 * Что добавит «Add Fav.».
	 * @param raw «имя&команда» последней страницы, как её помнит {@code CommunityBoardHandler}; {@code null} — ещё ничего не открывали
	 * @return закладка или {@code null}: это не страница
	 */
	static Mark entry(String raw)
	{
		final int cut = raw == null ? -1 : raw.indexOf('&');
		if (cut < 0)
		{
			return null;
		}
		final String page = raw.substring(cut + 1).strip();
		// Штатные страницы Mobius запоминают и действия: включить и выключить объявление клана.
		if (page.isEmpty() || (page.length() > 127) || page.contains("notice"))
		{
			return null;
		}
		return new Mark(0, raw.substring(0, cut).strip(), page);
	}

	private static String add(Player player, List<Mark> marks, Mark mark, boolean en) throws SQLException
	{
		if (mark == null)
		{
			return en ? "Open a page first, then press «Add Fav.»." : "Сначала открой страницу, потом жми «Add Fav.».";
		}
		if (marks.stream().anyMatch(other -> other.page().equals(mark.page())))
		{
			return en ? "Already in your bookmarks: " + PhantomBoard.clean(mark.title()) : "Уже в закладках: " + PhantomBoard.clean(mark.title());
		}
		if (unique(marks).size() >= LIMIT)
		{
			return en ? "No room left, remove something first." : "Места больше нет, сначала убери лишнее.";
		}
		PhantomArchive.update("INSERT INTO bbs_favorites (playerId, favTitle, favBypass) VALUES (?, ?, ?)", player.getObjectId(), PhantomArchive.cut(mark.title(), 50), mark.page());
		return en ? "Added: " + PhantomBoard.clean(mark.title()) : "Добавлено: " + PhantomBoard.clean(mark.title());
	}

	/** Вместе с одинаковыми, иначе из-под убранной вылезет её двойник. */
	private static void drop(Player player, List<Mark> marks, int id) throws SQLException
	{
		for (Mark mark : marks)
		{
			if (mark.id() == id)
			{
				PhantomArchive.update("DELETE FROM bbs_favorites WHERE playerId = ? AND favBypass = ?", player.getObjectId(), mark.page());
				return;
			}
		}
	}

	private static String marksPage(Player player, List<Mark> marks, int asked, String said, boolean en)
	{
		final StringBuilder sb = new StringBuilder(PhantomBoard.title(en ? "Your bookmarks" : "Твои закладки", en ? "Open any page and press «Add Fav.» at the top right" : "Открой любую страницу и нажми «Add Fav.» вверху справа"));
		sb.append(PhantomBoard.gap(5)).append(PhantomBoardRows.said(said));
		if (marks.isEmpty())
		{
			return sb.append(offers(player, marks, en ? "No bookmarks yet. Here are some ready ones" : "Закладок пока нет. Вот готовые", en)).toString();
		}
		final StringBuilder rows = new StringBuilder();
		// До 1.8.1 закладок бывало четырнадцать: лишние не пропадают, а стоят на второй странице.
		final int size = marks.size() > LIMIT ? LIMIT - 1 : LIMIT;
		final int page = PhantomBoardPick.page(asked, marks.size(), size);
		for (Mark mark : PhantomBoardPick.sheet(marks, page, size))
		{
			rows.append(row(PhantomBoard.clean(mark.title()), PhantomBoard.clean(mark.page()), en ? "Remove" : "Убрать", "_bbspage favorite drop " + mark.id()));
		}
		return sb.append(PhantomBoard.box("", rows.toString())).append(PhantomBoardKit.pager(page, marks.size(), size, "_bbspage favorite page")).toString();
	}

	// ---------- Готовые ----------

	/** Готовые закладки: то, куда чаще всего ходят, для своего уровня. */
	static List<String> ready(int level, boolean teleports, boolean herald)
	{
		final int band = (level / 10) * 10;
		final List<String> ready = new ArrayList<>();
		if (teleports)
		{
			ready.add("_bbshubspots " + Math.clamp(band, 1, 80));
		}
		ready.add("_bbshubfind");
		ready.add(band < 20 ? "_bbshubraids" : "_bbshubraids " + Math.min(band, 80));
		ready.add("_bbshubhunters near");
		ready.add("_bbstop;dropsearch/main.html");
		if (herald)
		{
			ready.add("_bbspage herald records");
		}
		ready.add("_bbspage day tasks");
		ready.add("_bbshubwars");
		ready.add("_bbspage lands market");
		return ready;
	}

	private static String readyPage(Player player, List<Mark> marks, String said, boolean en)
	{
		return PhantomBoard.title(en ? "Suggested bookmarks" : "Готовые закладки", en ? "One click and it is yours" : "Одно нажатие, и она твоя") + PhantomBoard.gap(5) + PhantomBoardRows.said(said) + offers(player, marks, "", en);
	}

	private static String offers(Player player, List<Mark> marks, String head, boolean en)
	{
		final List<String> ready = ready(player.getLevel(), PhantomBoardTown.teleports(), PhantomBoardHerald.open());
		final StringBuilder rows = new StringBuilder();
		for (int i = 0; i < ready.size(); i++)
		{
			final String page = ready.get(i);
			if (marks.stream().noneMatch(mark -> mark.page().equals(page)))
			{
				rows.append(row(PhantomBoard.name(page), page, en ? "Add" : "Добавить", "_bbspage favorite take " + i));
			}
		}
		return PhantomBoard.box(head, rows.isEmpty() ? PhantomBoard.note(en ? "You have them all." : "Все уже у тебя.") : rows.toString());
	}

	/** Закладка: имя-ссылка и одно дело справа. */
	private static String row(String title, String page, String label, String bypass)
	{
		return PhantomBoardRows.row(PhantomBoard.color(PhantomBoard.TEXT, PhantomBoard.link(title, page)), PhantomBoardRows.small(label, bypass, 90), 100);
	}
}
