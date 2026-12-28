// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Folk;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Legend;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Rumor;

/**
 * L2Hub: «Вестник Адена» без сервера и базы (docs/PHANTOMS.md, «История мира»): куда заметка, что влезает в номер и как он выглядит.
 * В команды кнопок попадают только числа, текст заметок — никогда.
 */
final class PhantomHeraldModel
{
	static final String COMMAND = "_bbshubpaper";
	/** Газета на своей вкладке доски (docs/BOARD.md): её страницы верстает {@code PhantomHeraldPaper}, а вёрстка здесь — для прежней доски. */
	static final String TAB = "_bbspage herald";
	static final int FRONT = 0;
	static final int HUNT = 1;
	static final int CLANS = 2;
	static final int EVENTS = 3;
	static final int PEOPLE = 4;
	static final int RUMORS = 5;
	static final int TALKS = 6;
	private static final String[] LABELS = { "Главное", "Охота", "Кланы", "События", "Жители", "Слухи", "Интервью" };
	private static final String[] LABELS_EN = { "Front page", "Hunts", "Clans", "Events", "People", "Rumors", "Interviews" };

	/** Заметок в номере, рядовых из них — не больше {@value #SMALL_MAX}. Слухам, интервью и главному ({@value #BIG}) — свои места: день из заточек не вытеснит вечернюю осаду. */
	static final int NOTES_MAX = 200;
	static final int SMALL_MAX = 120;
	static final int BIG_MAX = 50;
	static final int BIG = 3;
	static final int RUMORS_MAX = 15;
	static final int TALKS_MAX = 30;
	static final int PAGE = 5;
	static final int DAYS = 7;
	static final int NAMES = 24;
	static final int GOODS = 6;
	static final int BODY = 300;

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
	private static final Pattern CLAN = Pattern.compile("«([^»]{1,45})»|(?:Клан|клан|клана|клану|кланом|Clan|clan) ([A-Za-z0-9]{2,45})");

	/**
	 * @param kind вид события, как у летописи; у легенды — {@code legend_siege} и т. п.; пусто — запись старше этого столбца
	 * @param place ближайший город или замок, как его зовёт сервер
	 * @param world день мира; 0 — неизвестен
	 */
	record Note(int id, int day, int section, int grade, long at, String body, boolean rumor, int who, String name, int clan, String clanName, int legend, String kind, String place, int world)
	{
	}

	record Good(int item, String name, long deals, long units, long adena)
	{
	}

	/** Итоги рынка за отрезок дней, оба конца входят. */
	record Market(LocalDate from, LocalDate to, long deals, long adena, List<Good> goods)
	{
	}

	private PhantomHeraldModel()
	{
	}

	static int day(LocalDate date)
	{
		return (date.getYear() * 10000) + (date.getMonthValue() * 100) + date.getDayOfMonth();
	}

	/** @return дата номера или {@code null}: чужое число в ссылке */
	static LocalDate date(int day)
	{
		try
		{
			return LocalDate.of(day / 10000, (day / 100) % 100, day % 100);
		}
		catch (java.time.DateTimeException e)
		{
			return null;
		}
	}

	/** @return рубрика вида летописи; 0 — в газету не идёт: незнакомое, служебное и тайное */
	static int section(String kind)
	{
		return switch (kind)
		{
			case "epic_killed", "epic_spawned", "epic_raid", "raid_killed", "super_killed" -> HUNT;
			case "clan", "clan_war", "siege_taken", "siege_end", "siege_start", "siege_register", "sevensigns" -> CLANS;
			case "pvp_result", "pk", "elpies", "seasonal_start", "seasonal_end", "tradition" -> EVENTS;
			case "level", "profession", "enchant", "gone", "left", "back", "world_offline", "quarrel", "peace", "drop_fight", "scam", "dream" -> PEOPLE;
			default -> 0;
		};
	}

	static int grade(String kind)
	{
		return switch (kind)
		{
			case "siege_taken", "epic_killed" -> 3;
			case "siege_end", "clan_war", "raid_killed", "tradition", "enchant", "dream" -> 2;
			default -> 1;
		};
	}

	/** @param issue что уже в номере: рубрика и вес каждой заметки */
	static boolean accept(int section, int grade, List<int[]> issue)
	{
		if ((section == RUMORS) || (section == TALKS))
		{
			return issue.stream().filter(note -> note[0] == section).count() < (section == RUMORS ? RUMORS_MAX : TALKS_MAX);
		}
		if (grade >= BIG)
		{
			return issue.stream().filter(note -> note[1] >= BIG).count() < BIG_MAX;
		}
		return issue.stream().filter(note -> (note[0] != RUMORS) && (note[0] != TALKS) && (note[1] < BIG)).count() < (grade > 1 ? NOTES_MAX : SMALL_MAX);
	}

	/** Кланы, о которых заметка, по порядку в тексте. */
	static List<String> clans(String text)
	{
		final List<String> out = new ArrayList<>();
		final Matcher matcher = CLAN.matcher(text);
		while (matcher.find() && (out.size() < 4))
		{
			final String name = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
			if (!out.contains(name))
			{
				out.add(name);
			}
		}
		return out;
	}

	/** Текст для HTML клиента. */
	static String clean(String text)
	{
		final StringBuilder sb = new StringBuilder(text.length());
		for (char c : text.toCharArray())
		{
			sb.append(switch (c)
			{
				case '<' -> '(';
				case '>' -> ')';
				case '&' -> '+';
				case '"' -> '\'';
				default -> Character.isISOControl(c) ? ' ' : c;
			});
		}
		return sb.toString().strip();
	}

	private static String capital(String text)
	{
		return text.isEmpty() ? text : text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
	}

	/** Интервью: по одному голосу от каждой стороны, а нет другой стороны — очевидец. */
	static List<Folk> speakers(Legend legend)
	{
		final List<Folk> out = new ArrayList<>();
		for (Role role : new Role[] { Role.WINNER, Role.LOSER, Role.WITNESS })
		{
			final List<Folk> side = legend.folk().stream().filter(one -> one.role() == role).toList();
			if (!side.isEmpty() && (out.size() < 2))
			{
				out.add(side.get(Math.floorMod(legend.mark().hashCode(), side.size())));
			}
		}
		return out;
	}

	static String interview(Legend legend, Folk speaker, boolean en)
	{
		// В ссоре победителей нет.
		final boolean side = (legend.kind() == PhantomLegendModel.Kind.QUARREL) && (speaker.role() != Role.WITNESS);
		return speaker.name() + " (" + (side ? (en ? "took part" : "участник") : PhantomLegendModel.label(speaker.role(), null, en).toLowerCase(Locale.ROOT)) + "): «" + PhantomLegendModel.tell(legend, speaker.role(), speaker.name(), null, en) + "»";
	}

	// ---------- Вёрстка ----------

	static String button(String title, String args, int width, String back, String fore)
	{
		return "<button value=\"" + title + "\" action=\"bypass " + COMMAND + (args.isEmpty() ? "" : " " + args) + "\" width=" + width + " height=25 back=\"" + back + "\" fore=\"" + fore + "\">";
	}

	static String link(String title, String args)
	{
		return "<a action=\"bypass " + COMMAND + " " + args + "\">" + clean(title) + "</a>";
	}

	static String label(int section, boolean en)
	{
		return (en ? LABELS_EN : LABELS)[section];
	}

	static int number(String[] args, int index)
	{
		try
		{
			return index < args.length ? Math.max(0, Integer.parseInt(args[index])) : 0;
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	static String dated(long at, ZoneId zone)
	{
		return Instant.ofEpochMilli(at).atZone(zone).toLocalDate().format(DAY);
	}

	static String dated(LocalDate date)
	{
		return date.format(DAY);
	}

	/** Заметка строкой таблицы. Слух виден сразу: другой цвет и слово «слух» впереди. */
	static void row(StringBuilder out, Note note, boolean lead, boolean dated, ZoneId zone, boolean en)
	{
		out.append("<tr><td width=70 valign=top><font color=\"B09878\">").append(dated ? dated(note.at(), zone) : Instant.ofEpochMilli(note.at()).atZone(zone).format(CLOCK));
		out.append("</font></td><td width=430><font color=\"").append(note.rumor() ? "8F86A8" : lead ? "FFD47A" : "D2C7B0").append("\">");
		if (note.rumor())
		{
			out.append(en ? "Rumor · " : "Слух · ");
		}
		else if (lead)
		{
			out.append(label(note.section(), en)).append(" · ");
		}
		out.append(clean(note.body())).append("</font>");
		if (note.legend() > 0)
		{
			out.append(" ").append(link(en ? "[story]" : "[история]", "legend " + note.legend()));
		}
		if ((note.who() > 0) && !note.name().isEmpty())
		{
			out.append(" ").append(link("[" + note.name() + "]", "who " + note.who()));
		}
		if ((note.clan() > 0) && !note.clanName().isEmpty())
		{
			out.append(" ").append(link("[" + note.clanName() + "]", "clan " + note.clan()));
		}
		out.append("</td></tr><tr><td height=6></td></tr>");
	}

	/** Номер целиком. Берёт только сохранённое: закрытый номер завтра выглядит так же. */
	static String issue(LocalDate date, List<Note> notes, String castles, boolean closed, int section, int page, ZoneId zone, boolean en)
	{
		final List<Note> shown = new ArrayList<>();
		for (Note note : notes)
		{
			if (section == FRONT ? !note.rumor() && (note.section() != TALKS) : note.section() == section)
			{
				shown.add(note);
			}
		}
		shown.sort(Comparator.comparingLong(Note::at).thenComparingInt(Note::id).reversed());
		if ((section == FRONT) && !shown.isEmpty())
		{
			final Note lead = Collections.max(shown, Comparator.comparingInt(Note::grade).thenComparingLong(Note::at));
			shown.remove(lead);
			shown.add(0, lead);
		}
		final int last = Math.max(0, (shown.size() - 1) / PAGE);
		final int at = Math.min(page, last);
		final StringBuilder out = new StringBuilder(4000);
		out.append("<font color=\"CDB67F\">").append(date.format(DAY)).append(" · ").append(label(section, en)).append(" · ").append(at + 1).append(" / ").append(last + 1);
		out.append(closed ? (en ? " · closed issue" : " · номер закрыт") : (en ? " · still being written" : " · номер пишется")).append("</font><br>");
		if ((section == FRONT) && !castles.isEmpty())
		{
			out.append("<font color=\"B09878\">").append(en ? "Castles: " : "Замки: ").append(clean(castles)).append("</font><br>");
		}
		if (section == RUMORS)
		{
			out.append(en ? "Tavern talk. The paper has not checked it.<br>" : "Разговоры из таверны. Редакция их не проверяла.<br>");
		}
		if (shown.isEmpty())
		{
			out.append(en ? "Nothing here yet." : "Здесь пока пусто.");
		}
		out.append("<table width=500>");
		for (int i = at * PAGE; i < Math.min(shown.size(), (at + 1) * PAGE); i++)
		{
			row(out, shown.get(i), (i == 0) && (section == FRONT), false, zone, en);
		}
		return out.append("</table>").toString();
	}

	/** Легенда: официальное сверху и отдельно от того, что рассказывают. */
	static String legend(Legend legend, List<Rumor> rumors, ZoneId zone, boolean en)
	{
		final StringBuilder out = new StringBuilder(4000);
		out.append("<font color=\"FFD47A\">").append(clean(capital(legend.title()))).append("</font> <font color=\"B09878\">").append(dated(legend.at(), zone));
		if (!legend.place().isEmpty())
		{
			out.append(" · ").append(clean(legend.place()));
		}
		out.append("</font><br><table width=500><tr><td><font color=\"D2C7B0\">").append(en ? "Official outcome: " : "Официальный итог: ").append(clean(legend.outcome())).append("</font></td></tr><tr><td><font color=\"B09878\">")
			.append(en ? "Source: " : "Источник: ").append(clean(legend.source())).append("</font></td></tr>");
		for (Role role : new Role[] { Role.WINNER, Role.LOSER, Role.WITNESS })
		{
			final List<Folk> side = legend.folk().stream().filter(one -> one.role() == role).toList();
			if (side.isEmpty())
			{
				continue;
			}
			out.append("<tr><td><font color=\"D2C7B0\">").append(switch (role)
			{
				case WINNER -> en ? "Took part: " : "Участники: ";
				case LOSER -> legend.kind() == PhantomLegendModel.Kind.QUARREL ? (en ? "Against: " : "Против: ") : en ? "Lost: " : "Проиграли: ";
				default -> en ? "Saw it: " : "Видели: ";
			});
			for (int i = 0; i < Math.min(NAMES / 2, side.size()); i++)
			{
				out.append(i > 0 ? ", " : "").append(link(side.get(i).name(), "who " + side.get(i).id()));
			}
			out.append(side.size() > (NAMES / 2) ? (en ? " and " : " и ещё ") + (side.size() - (NAMES / 2)) + (en ? " more" : "") : "").append("</font></td></tr>");
		}
		out.append("<tr><td height=8></td></tr><tr><td><font color=\"CDB67F\">").append(en ? "How they tell it" : "Как рассказывают").append("</font></td></tr>");
		for (Folk speaker : speakers(legend))
		{
			out.append("<tr><td><font color=\"D2C7B0\">").append(clean(interview(legend, speaker, en))).append("</font></td></tr>");
		}
		for (Rumor rumor : rumors.subList(0, Math.min(3, rumors.size())))
		{
			out.append("<tr><td><font color=\"8F86A8\">").append(clean(PhantomLegendModel.label(Role.HEARSAY, rumor, en))).append(" · ").append(clean(rumor.name())).append(": «")
				.append(clean(PhantomLegendModel.tell(legend, Role.HEARSAY, rumor.name(), rumor, en))).append("»</font></td></tr>");
		}
		return out.append("</table>").toString();
	}

	/** Строка в чат о вышедшем номере. */
	static String announcement(int number, String head, int about, boolean en)
	{
		return en ? "Aden Herald No. " + number + " is out: " + head + "." + (about > 0 ? " Stories about you: " + about + "." : "") + " Alt+B, Homepage tab." : "Вышел «Вестник Адена», № " + number + ": " + head + "." + (about > 0 ? " Заметок о тебе: " + about + "." : "") + " Alt+B, вкладка Homepage.";
	}

	static String number(long amount)
	{
		return String.format(Locale.ROOT, "%,d", amount).replace(',', ' ');
	}

	static void market(StringBuilder out, Market market, boolean partial, boolean en)
	{
		out.append("<font color=\"CDB67F\">").append(en ? "Deals " : "Сделки ").append(market.from().equals(market.to()) ? (en ? "on " : "за ") + market.from().format(DAY) : market.from().format(DAY) + " – " + market.to().format(DAY));
		out.append(partial ? (en ? ", the day is not over" : ", день ещё идёт") : "").append("</font><br><table width=500><tr><td><font color=\"D2C7B0\">").append(market.deals() == 0 ? (en ? "No deals" : "Сделок ") + (partial ? (en ? " yet." : "пока не было.") : en ? "." : "не было.") : (en ? "Deals: " : "Сделок: ") + number(market.deals()) + (en ? ", turnover: " : ", оборот: ") + number(market.adena()) + (en ? " adena" : " адены")).append("</font></td></tr>");
		for (Good good : market.goods().subList(0, Math.min(GOODS, market.goods().size())))
		{
			out.append("<tr><td><font color=\"D2C7B0\">").append(clean(good.name())).append(" · ").append(number(good.units())).append(en ? " pcs · " : " шт. · ").append(number(good.adena())).append(en ? " · average " : " · в среднем ").append(number(good.units() > 0 ? good.adena() / good.units() : 0)).append("</font></td></tr>");
		}
		out.append("</table><br>");
	}
}
