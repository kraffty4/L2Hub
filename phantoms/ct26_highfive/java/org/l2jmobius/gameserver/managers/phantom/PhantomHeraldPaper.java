// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.managers.phantom.PhantomHerald.File;
import org.l2jmobius.gameserver.managers.phantom.PhantomHerald.Issue;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Good;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Market;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Note;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldStory.Spread;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldStory.Story;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Folk;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Legend;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Rumor;

/**
 * L2Hub: вёрстка «Вестника» на доске Alt+B (docs/BOARD.md, «Газета») без сервера и базы: разворот, рубрики, архив, объявления, подробности. Что в номере, решает {@link PhantomHeraldStory}.
 * <p>
 * Клиент не умеет ссылок внутри абзаца, поэтому ссылка здесь — всегда своя строка или своя ячейка: заголовок заметки сам ведёт в подробности. Высоту страницы он не сообщает: каждый
 * кусок ({@link Block}) знает, сколько места займёт, и на разворот идёт столько, сколько помещается с воздухом.
 */
final class PhantomHeraldPaper
{
	/** Объявление: вид (одинаковые не идут подряд), строка, надпись и команда кнопки. */
	record Ad(String kind, String text, String label, String bypass)
	{
	}

	/** @param html разметка; {@code height} — сколько точек она займёт в клиенте */
	record Block(String html, int height)
	{
		Block and(Block next)
		{
			return new Block(html + next.html, height + next.height);
		}
	}

	private static final Block NOTHING = new Block("", 0);

	static final int HEIGHT = PhantomBoard.HEIGHT;
	private static final int INNER = PhantomBoard.INNER;
	private static final int CARD = PhantomBoard.CARD;
	/** Поля карточки сверху и снизу вместе с просветом под ней ({@link PhantomBoard#box}). */
	private static final int FRAME = 27;
	/** Строка обычного шрифта и ширина буквы: чуть с запасом, кириллица шире латиницы. */
	static final int LINE = 15;
	private static final double LETTER = 6.2;
	private static final int BIG_LINE = 21;
	private static final double BIG_LETTER = 8.8;
	/** Просвет между заметками и от заголовка до текста. */
	private static final int AIR = 13;
	private static final int NEAR = 4;
	private static final int TAB = 24;
	/** Черта под открытой вкладкой. */
	private static final int MARK = 3;
	/** Просвет между двумя рядами кнопок: при шести точках в клиенте они касались друг друга (снимок автора 2026-12-27). */
	private static final int ROWS = 11;
	private static final int BUTTON = 110;
	private static final int BUTTON_HEIGHT = 25;
	/** Рисунок и колонка текста рядом с ним. */
	private static final int ART = 256;
	static final int ART_HEIGHT = 128;
	private static final int HALF = 257;
	/** Столбец времени или даты слева от заметки. */
	private static final int STAMP = 52;
	private static final int CASTLES = 36;
	/** Объявлений на развороте и на своей странице. */
	static final int ADS = 2;
	static final int ADS_PAGE = 8;
	/** Заметок на странице рубрики; длинных — меньше. */
	static final int NEWS = 5;
	/** Записей на странице подробностей: остальные — в рубрике. */
	private static final int RECORDS = 8;
	private static final int GOODS = 5;
	private static final int NAMES = 6;

	private static final String HEAD = PhantomBoard.GOLD;
	private static final String TEXT = PhantomBoard.TEXT;
	private static final String NOTE = PhantomBoard.GRAY;
	/** Заметка о читателе. */
	private static final String OWN = PhantomBoard.HOT;
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
	private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd.MM");
	private static final String[] MONTHS = { "января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря" };
	private static final String[] MONTHS_EN = { "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December" };

	private PhantomHeraldPaper()
	{
	}

	// ---------- Буквы ----------

	private static String clean(String text)
	{
		return PhantomBoard.clean(PhantomHeraldModel.clean(text));
	}

	/** Во сколько строк ляжет текст в ячейке: слова целиком, как переносит клиент. */
	static int lines(String text, int width)
	{
		return lines(text, width, LETTER);
	}

	private static int lines(String text, int width, double letter)
	{
		final int max = Math.max(1, (int) (width / letter));
		int lines = 1;
		int used = 0;
		for (String word : text.strip().split("\\s+"))
		{
			if ((used > 0) && ((used + 1 + word.length()) > max))
			{
				lines++;
				used = 0;
			}
			used += (used > 0 ? 1 : 0) + word.length();
			lines += (used - 1) / max;
			used = used > max ? ((used - 1) % max) + 1 : used;
		}
		return lines;
	}

	/** Не больше стольких строк: лишнее срезается по слову. */
	static String fit(String text, int width, int max)
	{
		return fit(text, width, max, LETTER);
	}

	private static String fit(String text, int width, int max, double letter)
	{
		String out = text.strip();
		while (lines(out, width, letter) > max)
		{
			final int space = out.lastIndexOf(' ', out.length() - 2);
			if (space < 0)
			{
				return out;
			}
			out = out.substring(0, space).replaceFirst("[\\s,.;:!?«(—…]+$", "") + "…";
		}
		return out;
	}

	private static String clock(long at, ZoneId zone)
	{
		return Instant.ofEpochMilli(at).atZone(zone).format(CLOCK);
	}

	private static String day(long at, ZoneId zone)
	{
		return Instant.ofEpochMilli(at).atZone(zone).format(SHORT);
	}

	static String date(int day, boolean en)
	{
		final LocalDate date = PhantomHeraldModel.date(day);
		return date == null ? "" : date(date, en);
	}

	private static String date(LocalDate date, boolean en)
	{
		return en ? MONTHS_EN[date.getMonthValue() - 1] + " " + date.getDayOfMonth() : date.getDayOfMonth() + " " + MONTHS[date.getMonthValue() - 1];
	}

	static String number(Issue issue, boolean en)
	{
		return issue.closed() ? (en ? "No. " : "№ ") + issue.number() : en ? "Trial issue" : "Пробный номер";
	}

	// ---------- Кирпичи ----------

	private static String table(int width, String rows)
	{
		return "<table width=" + width + " cellpadding=0 cellspacing=0>" + rows + "</table>";
	}

	private static String cell(int width, String content)
	{
		return "<td fixwidth=" + width + " valign=top>" + content + "</td>";
	}

	private static String right(int width, String content)
	{
		return "<td fixwidth=" + width + " align=right valign=top>" + content + "</td>";
	}

	private static Block space(int width, int height)
	{
		return new Block(table(width, "<tr><td>" + PhantomBoardClient.blank(width, height) + "</td></tr>"), height);
	}

	/** Абзац не длиннее {@code most} строк. */
	private static Block paragraph(int width, String color, String text, int most)
	{
		final String shown = fit(text, width, most);
		return shown.isEmpty() ? NOTHING : new Block(table(width, "<tr><td>" + PhantomBoard.color(color, clean(shown)) + "</td></tr>"), lines(shown, width) * LINE);
	}

	/** Цвет — снаружи ссылки: внутри неё клиент кладёт такую строку поверх соседних. */
	private static String link(String color, String label, String args)
	{
		return PhantomBoard.color(color, PhantomBoard.link(clean(label), PhantomHeraldModel.TAB + " " + args));
	}

	/** Ссылка своей строкой, не длиннее двух. */
	private static Block linked(int width, String color, String label, String args)
	{
		final String shown = fit(label, width, 2);
		return new Block(table(width, "<tr><td>" + link(color, shown, args) + "</td></tr>"), lines(shown, width) * LINE);
	}

	/** Название рубрики в карточке. */
	private static Block rubric(int width, String name)
	{
		return new Block(table(width, "<tr><td>" + PhantomBoard.color(NOTE, clean(name)) + "</td></tr>"), LINE).and(space(width, 7));
	}

	private static Block card(int width, Block content)
	{
		return new Block(PhantomBoard.box("", content.html(), width), content.height() + FRAME);
	}

	private static Block head(String title, String about)
	{
		return new Block(PhantomBoard.title(clean(title), clean(about)), 8 + BIG_LINE + (about.isEmpty() ? 0 : LINE) + 6);
	}

	/** Заметка со своим столбцом времени, даты или счёта. */
	private static Block stamped(String stamp, Block block, int width)
	{
		return new Block(table(width, "<tr>" + cell(STAMP, PhantomBoard.color(NOTE, stamp)) + "<td width=" + (width - STAMP) + " valign=top>" + block.html() + "</td></tr>"), Math.max(LINE, block.height()));
	}

	/** Куски один под другим с просветом между ними. */
	private static Block stack(List<Block> blocks, int width, int air)
	{
		Block out = NOTHING;
		for (Block block : blocks)
		{
			out = (out.height() == 0 ? out : out.and(space(width, air))).and(block);
		}
		return out;
	}

	/** Ряд кнопок-переключателей; открытая подчёркнута. */
	private static Block tabs(List<String[]> tabs, String open, int width)
	{
		final String gap = "<td width=6>" + PhantomBoardClient.blank(6, 1) + "</td>";
		final StringBuilder row = new StringBuilder();
		final StringBuilder marks = new StringBuilder();
		for (String[] tab : tabs)
		{
			row.append("<td width=").append(width).append("><button value=\"").append(clean(tab[0])).append("\" action=\"bypass ").append(PhantomHeraldModel.TAB).append(' ').append(tab[1]).append("\" width=").append(width).append(" height=").append(TAB).append(" back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\"></td>").append(gap);
			marks.append(PhantomBoardClient.mark(tab[1].equals(open), width, MARK)).append(gap);
		}
		return new Block("<table width=" + INNER + " cellpadding=0 cellspacing=0><tr><td>" + table(tabs.size() * (width + 6), "<tr>" + row + "</tr><tr>" + marks + "</tr>") + "</td></tr></table>", TAB + MARK);
	}

	/** Карточка короче окна у страниц с прокруткой: добираем до обычной высоты, чтобы низ окна не прыгал. */
	private static String full(Block page)
	{
		return page.html() + (page.height() < HEIGHT ? space(INNER, HEIGHT - page.height()).html() : "");
	}

	/** Страница из одного сообщения. */
	static String message(String title, String text)
	{
		return full(head(title, "").and(space(INNER, 4)).and(card(INNER, paragraph(CARD, TEXT, text, 6))));
	}

	// ---------- Заметка ----------

	/** Куда ведёт заголовок: у сводки — ко всем её записям, у легенды — к рассказам, иначе к записи летописи. */
	private static String details(Story story)
	{
		return story.count() > 1 ? "how " + story.note().day() + " " + story.note().id() + " 1" : story.legend() > 0 ? "legend " + story.legend() : "how " + story.note().day() + " " + story.note().id();
	}

	/** Заголовок-ссылка и текст под ним; сухая запись — один текст. О читателе — золотом. */
	private static Block note(Story story, int width, int most, String me)
	{
		final boolean own = story.about(me);
		final Block text = paragraph(width, own ? OWN : TEXT, story.text(), most);
		return story.head().isEmpty() ? text : linked(width, own ? OWN : HEAD, story.head(), details(story)).and(space(width, NEAR)).and(text);
	}

	// ---------- Разворот ----------

	/**
	 * @param last сегодняшний день, если номер уже закрыт: карточка «Последний час»; иначе {@code null}
	 * @param ads объявления по важности; у номера из архива их нет
	 * @param me имя читателя
	 * @param art готовый рисунок передовицы или пустая строка
	 */
	static Block front(Issue issue, Issue last, List<Ad> ads, String me, String art, ZoneId zone, boolean en)
	{
		final Block top = masthead(issue, en).and(lead(issue, me, art, en));
		final Spread spread = PhantomHeraldStory.spread(PhantomHeraldStory.view(issue.front(), issue.stories(), me), issue.lead(), me);
		final int room = HEIGHT - top.height();
		// Заметок в колонке, объявлений, строк внизу. Тесно — уходит лишнее, а просветы остаются; живые объявления важнее вчерашних мелочей.
		for (int[] plan : new int[][] { { 2, ADS, 2 }, { 2, ADS, 1 }, { 1, ADS, 2 }, { 1, ADS, 1 }, { 2, ADS, 0 }, { 1, ADS, 0 }, { 1, 1, 0 }, { 1, 0, 0 } })
		{
			final Block page = columns(issue, spread, plan[0], me, en).and(notices(pick(ads, plan[1]), en)).and(brief(issue, last, spread, plan[2], zone, en));
			if (page.height() <= room)
			{
				return top.and(page);
			}
		}
		return top;
	}

	private static Block masthead(Issue issue, boolean en)
	{
		final String world = issue.world() > 0 ? (en ? " · world day " : " · день мира ") + issue.world() : "";
		final String about = number(issue, en) + " · " + date(issue.day(), en) + world + " · " + PhantomHeraldStory.castles(issue.castles(), CASTLES, en);
		return space(INNER, 8).and(new Block(table(INNER, "<tr><td align=center><font name=\"hs15\" color=\"" + HEAD + "\">" + (en ? "ADEN HERALD" : "ВЕСТНИК АДЕНА") + "</font></td></tr>"), 26)).and(space(INNER, 3)) //
			.and(new Block(table(INNER, "<tr><td align=center>" + PhantomBoard.color(NOTE, clean(about)) + "</td></tr>"), LINE)).and(space(INNER, 9)) //
			.and(new Block(table(INNER, "<tr><td>" + PhantomBoard.line(INNER) + "</td></tr>"), 1)).and(space(INNER, 11));
	}

	/** Заголовок и текст, когда заметок в номере нет: что было на рынке или что мир только начинается. */
	private static String[] quiet(Issue issue, boolean en)
	{
		final Market trade = issue.trade();
		if (trade.deals() > 0)
		{
			return new String[] { en ? "A day of trade" : "Торговый день", market(trade, en) + (en ? " Otherwise the day was quiet." : " В остальном день прошёл тихо.") };
		}
		return issue.closed() ? new String[] { en ? "A quiet day" : "Тихий день", en ? "Nothing worth ink happened. The editors slept in." : "Ничего достойного чернил не случилось. Редакция выспалась." } : new String[] { en ? "The world opens its eyes" : "Мир открывает глаза", en ? "No news yet. The editors sharpen their quills and wait for the first quarrel, the first boss and the first clan." : "Новостей пока нет: редакция точит перья и ждёт первой ссоры, первого босса и первого клана." };
	}

	/** Рисунок для передовицы. */
	static String art(Issue issue)
	{
		return issue.lead() != null ? issue.lead().art() : issue.trade().deals() > 0 ? "market" : "first";
	}

	private static String market(Market trade, boolean en)
	{
		final String deals = (en ? "Deals: " : "Сделок: ") + PhantomHeraldModel.number(trade.deals()) + (en ? ", turnover " : ", оборот ") + PhantomHeraldModel.number(trade.adena()) + (en ? " adena." : " адены.");
		return deals + (trade.goods().isEmpty() || (trade.goods().get(0).item() == 0) ? "" : (en ? " The best seller: " : " Главный товар: ") + trade.goods().get(0).name() + ".");
	}

	private static Block lead(Issue issue, String me, String art, boolean en)
	{
		final Story story = issue.lead();
		final String[] quiet = story == null ? quiet(issue, en) : null;
		final int width = art.isEmpty() ? INNER : INNER - ART - AIR;
		final boolean own = (story != null) && story.about(me);
		final String title = fit(story == null ? quiet[0] : story.title(), width, 2, BIG_LETTER);
		final int high = lines(title, width, BIG_LETTER) * BIG_LINE;
		final String shown = story == null ? clean(title) : PhantomBoard.link(clean(title), PhantomHeraldModel.TAB + " " + details(story));
		final String text = story == null ? quiet[1] : story.text().equals(story.title() + ".") ? "" : story.text();
		final Block words = new Block(table(width, "<tr><td><font name=\"hs12\" color=\"" + (own ? OWN : HEAD) + "\">" + shown + "</font></td></tr>"), high).and(space(width, 7)).and(paragraph(width, own ? OWN : TEXT, text, art.isEmpty() ? 4 : (ART_HEIGHT - high - 7) / LINE));
		if (art.isEmpty())
		{
			return words.and(space(INNER, AIR));
		}
		return new Block(table(INNER, "<tr><td width=" + (ART + AIR) + " valign=top>" + art + "</td><td width=" + width + " valign=top>" + words.html() + "</td></tr>"), Math.max(ART_HEIGHT, words.height())).and(space(INNER, AIR));
	}

	private static Block column(String name, List<Story> stories, int count, int width, String me)
	{
		final int inside = width - 20;
		return rubric(inside, name).and(stack(stories.stream().limit(count).map(story -> note(story, inside, count > 1 ? 3 : width == INNER ? 3 : 4, me)).toList(), inside, AIR));
	}

	private static Block columns(Issue issue, Spread spread, int count, String me, boolean en)
	{
		if (issue.lead() == null)
		{
			return NOTHING;
		}
		final boolean single = spread.leftSection() == spread.rightSection();
		List<Story> left = spread.left();
		List<Story> right = spread.right();
		String second = right.isEmpty() ? "" : label(spread.rightSection(), en);
		final boolean trade = single && (issue.trade().deals() > 0);
		if (trade)
		{
			final List<Story> all = new ArrayList<>(left);
			all.addAll(right);
			left = all;
			right = List.of();
		}
		else if (single)
		{
			second = en ? "And also" : "И ещё";
		}
		final Block market = trade ? rubric(HALF - 20, en ? "Market" : "Рынок").and(paragraph(HALF - 20, TEXT, market(issue.trade(), en), 5)) : NOTHING;
		if (left.isEmpty())
		{
			return trade ? card(INNER, rubric(CARD, en ? "Market" : "Рынок").and(paragraph(CARD, TEXT, market(issue.trade(), en), 3))) : card(INNER, paragraph(CARD, NOTE, issue.closed() ? (en ? "No other news that day." : "Больше вестей за день не было.") : en ? "No other news yet." : "Других вестей пока нет.", 1));
		}
		if (right.isEmpty() && !trade)
		{
			return card(INNER, column(label(spread.leftSection(), en), left, count, INNER, me));
		}
		Block one = column(label(spread.leftSection(), en), left, count, HALF, me);
		Block two = trade ? market : column(second, right, count, HALF, me);
		// Карточки рядом — одной высоты.
		one = one.height() < two.height() ? one.and(space(HALF - 20, two.height() - one.height())) : one;
		two = two.height() < one.height() ? two.and(space(HALF - 20, one.height() - two.height())) : two;
		return new Block(table(INNER, "<tr><td width=" + (INNER - HALF) + " valign=top>" + card(HALF, one).html() + "</td><td width=" + HALF + " valign=top>" + card(HALF, two).html() + "</td></tr>"), one.height() + FRAME);
	}

	private static String label(int section, boolean en)
	{
		return PhantomHeraldModel.label(section, en);
	}

	/** Что случилось уже после номера, а нет такого — мелочи самого номера. */
	private static Block brief(Issue issue, Issue last, Spread spread, int count, ZoneId zone, boolean en)
	{
		final List<Block> rows = new ArrayList<>();
		String name = en ? "Latest" : "Последний час";
		if (last != null)
		{
			last.front().stream().limit(count).forEach(story -> rows.add(stamped(clock(story.note().at(), zone), paragraph(CARD - STAMP, TEXT, story.small() ? story.brief() : story.title(), 1), CARD)));
		}
		if (rows.isEmpty())
		{
			name = en ? "In brief" : "Коротко";
			final List<Story> small = issue.stories().stream().filter(story -> story.small() && !spread.left().contains(story) && !spread.right().contains(story) && ((issue.lead() == null) || !issue.lead().from().contains(story.note()))).toList();
			PhantomHeraldStory.briefs(small, en).stream().limit(count).forEach(line -> rows.add(paragraph(CARD, TEXT, line, 1)));
		}
		return rows.isEmpty() ? NOTHING : card(INNER, rubric(CARD, name).and(stack(rows, CARD, 6)));
	}

	// ---------- Объявления ----------

	/** Сначала по одному от каждого вида, потом остальные: десять кланов с набором не вытеснят ни награду, ни ивент. */
	static List<Ad> pick(List<Ad> ads, int max)
	{
		final List<Ad> out = new ArrayList<>();
		final List<Ad> rest = new ArrayList<>();
		for (Ad ad : ads)
		{
			(out.stream().noneMatch(other -> other.kind().equals(ad.kind())) ? out : rest).add(ad);
		}
		out.addAll(rest);
		return List.copyOf(out.subList(0, Math.min(max, out.size())));
	}

	/** Текст слева, кнопка справа, посередине строки. */
	private static Block notice(Ad ad, int most)
	{
		final int width = CARD - BUTTON - 15;
		final String text = fit(ad.text(), width, most);
		return new Block(table(CARD, "<tr><td fixwidth=" + (CARD - BUTTON) + ">" + PhantomBoard.color(TEXT, clean(text)) + "</td><td width=" + BUTTON + ">" + PhantomBoard.button(ad.label(), ad.bypass(), BUTTON) + "</td></tr>"), Math.max(BUTTON_HEIGHT, lines(text, width) * LINE));
	}

	private static Block notices(List<Ad> ads, boolean en)
	{
		return ads.isEmpty() ? NOTHING : card(INNER, rubric(CARD, en ? "Notices" : "Объявления").and(stack(ads.stream().map(ad -> notice(ad, 1)).toList(), CARD, 6)));
	}

	/** Страница объявлений. {@code said} — ответ на нажатую кнопку. */
	static String ads(List<Ad> ads, String said, boolean en)
	{
		final Block top = head(en ? "Notices" : "Объявления", en ? "Only what is going on right now." : "Только то, что есть прямо сейчас.").and(space(INNER, 4));
		final Block answer = said.isEmpty() ? NOTHING : card(INNER, paragraph(CARD, OWN, said, 2));
		final Block list = ads.isEmpty() ? paragraph(CARD, TEXT, en ? "Nobody has posted anything yet. A bounty, a meeting or a caravan will appear here by itself." : "Пока никто ничего не повесил. Награда за голову, встреча жителей или караван появятся здесь сами.", 3) : stack(pick(ads, ADS_PAGE).stream().map(ad -> notice(ad, 2)).toList(), CARD, 11);
		return full(top.and(answer).and(card(INNER, list)));
	}

	// ---------- Рубрики ----------

	/** Сегодняшний день и свежий номер: переключатель сверху рубрики. */
	private static List<String[]> days(String base, String tail, Issue shown, Issue now, Issue fresh, boolean en)
	{
		final List<String[]> days = new ArrayList<>();
		if (now != null)
		{
			days.add(new String[] { en ? "Today" : "Сегодня", base + " " + now.day() + tail });
		}
		for (Issue issue : new Issue[] { fresh, shown })
		{
			if ((issue != null) && days.stream().noneMatch(day -> day[1].equals(base + " " + issue.day() + tail)))
			{
				days.add(new String[] { number(issue, en) + ", " + date(issue.day(), en), base + " " + issue.day() + tail });
			}
		}
		return days;
	}

	/** Листание; одна страница — ничего. */
	private static Block turn(String base, int page, int pages, boolean en)
	{
		if (pages < 2)
		{
			return NOTHING;
		}
		final String button = "<button value=\"%s\" action=\"bypass " + PhantomHeraldModel.TAB + " " + base + " %d\" width=90 height=" + TAB + " back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">";
		return new Block(table(INNER, "<tr><td width=175>" + (page > 0 ? String.format(button, en ? "Newer" : "Свежее", page - 1) : PhantomBoardClient.blank(90, 1)) + "</td><td fixwidth=175 align=center>" + PhantomBoard.color(NOTE, (page + 1) + " / " + pages) + "</td><td width=175 align=right>" + (page < (pages - 1) ? String.format(button, en ? "Older" : "Раньше", page + 1) : PhantomBoardClient.blank(90, 1)) + "</td></tr>"), TAB);
	}

	/** Страницы списка: сколько поместится в {@code room}, но не больше {@link #NEWS}. */
	private static List<List<Block>> pages(List<Block> rows, int room)
	{
		final List<List<Block>> pages = new ArrayList<>();
		int left = 0;
		for (Block row : rows)
		{
			if (pages.isEmpty() || (left < (row.height() + AIR)) || (pages.get(pages.size() - 1).size() >= NEWS))
			{
				pages.add(new ArrayList<>());
				left = room + AIR;
			}
			pages.get(pages.size() - 1).add(row);
			left -= row.height() + AIR;
		}
		return pages;
	}

	/** Рубрика целиком: заголовок, переключатели, список, листание. */
	private static String section(Block top, List<Block> rows, String empty, String base, int asked, boolean en)
	{
		if (rows.isEmpty())
		{
			return top.and(card(INNER, paragraph(CARD, TEXT, empty, 3))).html();
		}
		final List<List<Block>> pages = pages(rows, HEIGHT - top.height() - FRAME - TAB - 6);
		final int page = Math.max(0, Math.min(asked, pages.size() - 1));
		return top.and(card(INNER, stack(pages.get(page), CARD, AIR))).and(turn(base, page, pages.size(), en)).html();
	}

	/** Новости дня. {@code section} 0 — сводка по всем рубрикам, важное сверху; в самой рубрике каждое событие отдельно. */
	static String news(Issue shown, Issue now, Issue fresh, int section, int asked, String me, ZoneId zone, boolean en)
	{
		final List<Story> all = section == PhantomHeraldModel.FRONT ? shown.front().stream().sorted(Comparator.comparingInt(Story::weight).reversed()).toList() : shown.stories().stream().filter(story -> story.section() == section).toList();
		final List<String[]> sections = new ArrayList<>();
		for (int i = PhantomHeraldModel.FRONT; i <= PhantomHeraldModel.PEOPLE; i++)
		{
			sections.add(new String[] { i == PhantomHeraldModel.FRONT ? (en ? "All" : "Все") : label(i, en), "news " + shown.day() + " " + i });
		}
		final String open = "news " + shown.day() + " " + section;
		final Block top = head(en ? "News" : "Новости", "").and(tabs(days("news", " " + section, shown, now, fresh, en), open, 150)).and(space(INNER, ROWS)).and(tabs(sections, open, 98)).and(space(INNER, 10));
		final List<Block> rows = all.stream().map(story -> stamped(story.count() > 1 ? "×" + story.count() : clock(story.note().at(), zone), note(story, CARD - STAMP, 4, me), CARD)).toList();
		final String empty = section != PhantomHeraldModel.FRONT ? (en ? "Nothing in this column. Try another one or another day." : "В этой рубрике пусто. Загляни в соседнюю или в другой день.") : shown.closed() ? (en ? "Nothing happened that day but trade." : "В тот день только торговали.") : en ? "Nothing has happened today yet." : "Сегодня ещё ничего не случилось.";
		return section(top, rows, empty, open, asked, en);
	}

	/** Слухи и интервью: чужие слова, редакция их не переписывает. Кто говорит — заголовком, он ведёт к самой истории. */
	static String rumours(Issue shown, Issue now, Issue fresh, int section, int asked, ZoneId zone, boolean en)
	{
		final String open = "rumours " + shown.day() + " " + section;
		final List<String[]> kinds = List.of(new String[] { label(PhantomHeraldModel.RUMORS, en), "rumours " + shown.day() + " " + PhantomHeraldModel.RUMORS }, new String[] { label(PhantomHeraldModel.TALKS, en), "rumours " + shown.day() + " " + PhantomHeraldModel.TALKS });
		final Block top = head(en ? "Rumours and interviews" : "Слухи и интервью", en ? "Tavern talk. The paper has not checked it." : "Разговоры из таверны. Редакция их не проверяла.").and(space(INNER, 2)).and(tabs(days("rumours", " " + section, shown, now, fresh, en), open, 150)).and(space(INNER, ROWS)).and(tabs(kinds, open, 150)).and(space(INNER, 10));
		final List<Block> rows = shown.notes().stream().filter(note -> note.section() == section).sorted(Comparator.comparingLong(Note::at).thenComparingInt(Note::id).reversed()).map(note -> stamped(clock(note.at(), zone), quote(note, CARD - STAMP), CARD)).toList();
		return section(top, rows, section == PhantomHeraldModel.RUMORS ? (en ? "Quiet. Rumours start after sieges, epics and loud quarrels." : "Тихо. Слухи пойдут после осад, эпиков и громких ссор.") : en ? "No interviews. The paper talks to those who took part in something big." : "Интервью нет. Газета говорит с теми, кто был в большом деле.", open, asked, en);
	}

	/** «Samum, со слов Krikun: «слух ходит…»» — до двоеточия говорящий, дальше слова. */
	private static Block quote(Note note, int width)
	{
		final int cut = note.body().indexOf(": «");
		final Block words = paragraph(width, TEXT, cut < 0 ? note.body() : note.body().substring(cut + 2), 3);
		if (cut < 0)
		{
			return words;
		}
		final String who = note.body().substring(0, cut);
		return (note.legend() > 0 ? linked(width, HEAD, who, "legend " + note.legend()) : paragraph(width, HEAD, who, 1)).and(space(width, NEAR)).and(words);
	}

	// ---------- Архив, рекорды, рынок ----------

	static String archive(List<Issue> issues, int page, int total, String me, boolean en)
	{
		final Block top = head(en ? "Archive" : "Архив", (en ? "Issues kept: " : "Номеров в подшивке: ") + total).and(space(INNER, 4));
		final List<Block> rows = new ArrayList<>();
		for (Issue issue : issues)
		{
			final LocalDate date = PhantomHeraldModel.date(issue.day());
			final int about = PhantomHeraldStory.about(issue.stories(), me);
			final String title = fit(issue.lead() != null ? issue.lead().title() : quiet(issue, en)[0], 285, 1);
			rows.add(new Block(table(CARD, "<tr>" + cell(60, PhantomBoard.color(NOTE, number(issue, en))) + cell(60, PhantomBoard.color(NOTE, date == null ? "" : date.format(SHORT))) + cell(295, link(HEAD, title, "archive " + issue.day())) + right(90, about > 0 ? PhantomBoard.color(OWN, (en ? "about you: " : "о тебе: ") + about) : "&nbsp;") + "</tr>"), LINE));
		}
		return top.and(card(INNER, rows.isEmpty() ? paragraph(CARD, TEXT, en ? "The first issue comes out at midnight. Until then the trial one is being written." : "Первый номер выйдет в полночь. Пока пишется пробный.", 2) : stack(rows, CARD, 12))).and(turn("archive", page, ((total - 1) / PhantomHeraldModel.DAYS) + 1, en)).html();
	}

	static String records(List<PhantomLegends.Record> records, ZoneId zone, boolean en)
	{
		final Block top = head(en ? "Records of the world" : "Рекорды мира", en ? "What nobody has beaten yet." : "То, что пока никто не побил.").and(space(INNER, 4));
		final List<Block> rows = new ArrayList<>();
		int left = HEIGHT - top.height() - FRAME;
		for (PhantomLegends.Record record : records)
		{
			final Block row = stamped(day(record.at(), zone), paragraph(CARD - STAMP, TEXT, record.body(), 2), CARD);
			if ((left -= row.height() + AIR) >= 0)
			{
				rows.add(row);
			}
		}
		return top.and(card(INNER, rows.isEmpty() ? paragraph(CARD, TEXT, en ? "No records yet. The first ones are set by the first enchant, deal and siege." : "Рекордов пока нет. Их ставят первые заточки, сделки и осады.", 2) : stack(rows, CARD, AIR))).html();
	}

	private static String line(String color, String name, String units, String adena, String average)
	{
		return "<tr>" + cell(235, PhantomBoard.color(color, name)) + right(70, PhantomBoard.color(color, units)) + right(115, PhantomBoard.color(color, adena)) + right(85, PhantomBoard.color(color, average)) + "</tr>";
	}

	/** @param today последний день ещё не кончился */
	static String market(List<Market> markets, LocalDate today, boolean en)
	{
		Block out = head(en ? "Market" : "Рынок", en ? "Stores and buyers: deals of residents and players." : "Лавки и скупка: сделки жителей и игроков.").and(space(INNER, 4));
		for (Market market : markets)
		{
			final boolean partial = market.to().equals(today);
			final String days = market.from().equals(market.to()) ? (partial ? (en ? "Today, " : "Сегодня, ") : "") + date(market.to(), en) : (en ? "A week, " : "За неделю, ") + date(market.from(), en) + " — " + date(market.to(), en);
			Block card = rubric(CARD, days).and(paragraph(CARD, TEXT, market.deals() == 0 ? partial ? (en ? "No deals yet." : "Сделок пока не было.") : en ? "No deals." : "Сделок не было." : (en ? "Deals: " : "Сделок: ") + PhantomHeraldModel.number(market.deals()) + (en ? ", turnover " : ", оборот ") + PhantomHeraldModel.number(market.adena()) + (en ? " adena" : " адены"), 1));
			if (!market.goods().isEmpty())
			{
				final List<Block> rows = new ArrayList<>();
				rows.add(new Block(table(CARD, line(NOTE, en ? "Item" : "Вещь", en ? "Pieces" : "Штук", en ? "For, adena" : "На сумму", en ? "Average" : "В среднем")), LINE));
				for (Good good : market.goods().subList(0, Math.min(GOODS, market.goods().size())))
				{
					rows.add(new Block(table(CARD, line(TEXT, clean(fit(good.name(), 228, 1)), PhantomHeraldModel.number(good.units()), PhantomHeraldModel.number(good.adena()), PhantomHeraldModel.number(good.units() > 0 ? good.adena() / good.units() : 0))), LINE));
				}
				card = card.and(space(CARD, 10)).and(stack(rows, CARD, 6));
			}
			out = out.and(card(INNER, card));
		}
		return full(out);
	}

	// ---------- Подробности ----------

	/** Запись летописи без «пешек»: в газете они жители. */
	private static Block entry(Note note, String stamp, int most)
	{
		return stamped(stamp, paragraph(CARD - STAMP, TEXT, PhantomHeraldStory.plain(note.body()), most), CARD);
	}

	/** О ком ещё почитать: люди и кланы этих записей, каждый своей кнопкой. */
	private static Block people(List<Note> notes, boolean en)
	{
		final Map<String, String> found = new LinkedHashMap<>();
		for (Note note : notes)
		{
			if ((note.who() > 0) && !note.name().isEmpty())
			{
				found.putIfAbsent("who " + note.who(), note.name());
			}
			if ((note.clan() > 0) && !note.clanName().isEmpty())
			{
				found.putIfAbsent("clan " + note.clan(), note.clanName());
			}
		}
		final List<String[]> tabs = found.entrySet().stream().limit(4).map(one -> new String[] { one.getValue().length() > 16 ? one.getValue().substring(0, 15) + "…" : one.getValue(), one.getKey() }).toList();
		return tabs.isEmpty() ? NOTHING : paragraph(INNER, NOTE, en ? "What else the paper wrote about them" : "Что ещё о них писала газета", 1).and(space(INNER, 7)).and(tabs(tabs, "", 125)).and(space(INNER, 10));
	}

	/** Заметка как она записана: что, когда и где. {@code whole} — сводка разворота со всеми её событиями. */
	static String how(Issue issue, int id, boolean whole, ZoneId zone, boolean en)
	{
		final Story story = (whole ? issue.front() : issue.stories()).stream().filter(one -> one.from().stream().anyMatch(note -> note.id() == id)).findFirst().orElse(null);
		if (story == null)
		{
			return message(en ? "How it was" : "Как это было", en ? "This note is not in the archive any more." : "Этой заметки в архиве уже нет.");
		}
		final String place = story.count() > 1 ? "" : PhantomHeraldStory.place(story.note().place(), 2, en);
		Block out = head(story.title(), number(issue, en) + ", " + date(issue.day(), en) + (place.isEmpty() ? "" : " · " + place)).and(space(INNER, 4)).and(card(INNER, paragraph(CARD, TEXT, story.text(), 6)));
		final List<Note> notes = story.from().stream().filter(note -> note.legend() == 0).toList();
		if (!notes.isEmpty())
		{
			out = out.and(card(INNER, rubric(CARD, en ? "The record of the world" : "Запись летописи").and(stack(notes.stream().limit(RECORDS).map(note -> entry(note, clock(note.at(), zone), 2)).toList(), CARD, 9))));
		}
		if (notes.size() > RECORDS)
		{
			out = out.and(tabs(List.<String[]> of(new String[] { (en ? "All " : "Все ") + notes.size() + ": " + label(story.section(), en), "news " + issue.day() + " " + story.section() }), "", 150)).and(space(INNER, 10));
		}
		return full(out.and(people(story.from(), en)));
	}

	private static String capital(String text)
	{
		return text.isEmpty() ? "" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	/** Легенда: официальное отдельно от того, что рассказывают. */
	static String legend(Legend legend, List<Rumor> rumors, ZoneId zone, boolean en)
	{
		if (legend == null)
		{
			return message(en ? "How it was" : "Как это было", en ? "Nobody remembers this story any more." : "Эту историю уже никто не помнит.");
		}
		Block out = head(capital(legend.title()), date(Instant.ofEpochMilli(legend.at()).atZone(zone).toLocalDate(), en) + (legend.place().isEmpty() ? "" : " · " + PhantomHeraldStory.place(legend.place(), 2, en))).and(space(INNER, 4)) //
			.and(card(INNER, paragraph(CARD, TEXT, legend.outcome(), 4).and(space(CARD, 6)).and(paragraph(CARD, NOTE, (en ? "Source: " : "Источник: ") + legend.source(), 1))));
		final List<Block> sides = new ArrayList<>();
		for (Role role : new Role[] { Role.WINNER, Role.LOSER, Role.WITNESS })
		{
			final List<Folk> side = legend.folk().stream().filter(one -> one.role() == role).toList();
			if (!side.isEmpty())
			{
				sides.add(side(switch (role)
				{
					case WINNER -> en ? "Took part" : "Участники";
					case LOSER -> legend.kind() == PhantomLegendModel.Kind.QUARREL ? (en ? "Against" : "Против") : en ? "Lost" : "Проиграли";
					default -> en ? "Saw it" : "Видели";
				}, side, en));
			}
		}
		if (!sides.isEmpty())
		{
			out = out.and(card(INNER, stack(sides, CARD, 10)));
		}
		final List<Block> told = new ArrayList<>();
		for (Folk speaker : PhantomHeraldModel.speakers(legend))
		{
			told.add(quote(PhantomHeraldModel.interview(legend, speaker, en)));
		}
		for (Rumor rumor : rumors.subList(0, Math.min(2, rumors.size())))
		{
			told.add(quote(rumor.name() + (en ? ", a rumour from " : ", слух со слов ") + rumor.teller() + ": «" + PhantomLegendModel.tell(legend, Role.HEARSAY, rumor.name(), rumor, en) + "»"));
		}
		return full(told.isEmpty() ? out : out.and(card(INNER, rubric(CARD, en ? "How they tell it" : "Как рассказывают").and(stack(told, CARD, 11)))));
	}

	private static Block quote(String said)
	{
		final int cut = said.indexOf(": «");
		return paragraph(CARD, HEAD, said.substring(0, cut), 1).and(space(CARD, 2)).and(paragraph(CARD, TEXT, said.substring(cut + 2), 3));
	}

	/** Сторона легенды: подпись и имена, каждое в своей ячейке. */
	private static Block side(String name, List<Folk> folk, boolean en)
	{
		final int width = 130;
		final List<Block> rows = new ArrayList<>();
		final int shown = Math.min(NAMES, folk.size());
		for (int i = 0; i < shown; i += 3)
		{
			final StringBuilder row = new StringBuilder(cell(CARD - (3 * width), PhantomBoard.color(NOTE, i == 0 ? name : "&nbsp;")));
			for (int k = i; k < (i + 3); k++)
			{
				row.append(cell(width, k < shown ? link(HEAD, folk.get(k).name(), "who " + folk.get(k).id()) : "&nbsp;"));
			}
			rows.add(new Block(table(CARD, "<tr>" + row + "</tr>"), LINE));
		}
		if (folk.size() > shown)
		{
			rows.add(new Block(table(CARD, "<tr>" + cell(CARD - (3 * width), "&nbsp;") + cell(3 * width, PhantomBoard.color(NOTE, (en ? "and " : "и ещё ") + (folk.size() - shown) + (en ? " more" : ""))) + "</tr>"), LINE));
		}
		return stack(rows, CARD, 6);
	}

	/** Что газета писала о человеке или клане. */
	static String file(File file, boolean clan, ZoneId zone, boolean en)
	{
		if (file.notes().isEmpty() && file.legends().isEmpty())
		{
			return message(file.name().isEmpty() ? (en ? "What the paper wrote" : "Что писала газета") : file.name(), en ? "The paper has not written about them." : "Газета о них ещё не писала.");
		}
		Block out = head((clan ? (en ? "Clan " : "Клан ") : "") + file.name(), !file.alive() ? (en ? "The clan no longer exists. What the paper wrote:" : "Клана больше нет. Что о нём писала газета") : en ? "What the paper wrote" : "Что писала газета").and(space(INNER, 4));
		if (!file.notes().isEmpty())
		{
			out = out.and(card(INNER, stack(file.notes().stream().limit(RECORDS).map(note -> entry(note, day(note.at(), zone), 2)).toList(), CARD, 11)));
		}
		if (!file.legends().isEmpty())
		{
			out = out.and(card(INNER, rubric(CARD, en ? "Was there" : "Где был").and(stack(file.legends().stream().map(legend -> stamped(day(legend.at(), zone), linked(CARD - STAMP, HEAD, capital(legend.title()), "legend " + legend.id()), CARD)).toList(), CARD, 9))));
		}
		return full(out);
	}
}
