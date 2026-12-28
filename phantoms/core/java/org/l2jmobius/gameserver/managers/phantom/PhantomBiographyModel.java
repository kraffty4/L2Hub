// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * L2Hub: биография охотника (docs/PHANTOMS.md, раздел 4.243, ключ {@code HunterBiography}) — что стоит помнить, что вытесняется и что кому рассказать. Без сервера и базы.
 */
final class PhantomBiographyModel
{
	private enum Once
	{
		/** Одна запись на жизнь: первая. */
		LIFE,
		/** Одна на человека: первая с ним. */
		PERSON,
		/** Сколько случилось, столько и записей. */
		NO
	}

	enum Kind
	{
		/** Из даты создания персонажа, не хранится. */
		BIRTH(5, false, Once.LIFE),
		PROFESSION(5, false, Once.NO),
		/** Первая смерть от чужой руки. */
		KILLED(4, true, Once.LIFE),
		CLAN_FOUND(4, false, Once.NO),
		CLAN_JOIN(2, false, Once.NO),
		CLAN_LEFT(2, false, Once.NO),
		/** {@code arg} — {@link #WON}, {@link #HELD}, {@link #BACK}. С HunterLegends берётся из летописи. */
		SIEGE(5, false, Once.NO),
		EPIC(5, false, Once.NO),
		EPIC_FAIL(2, false, Once.NO),
		/** Титулы и рекорды — только из летописи. */
		HERO(5, false, Once.NO),
		RECORD(3, false, Once.NO),
		/** Первый рейд-босс. */
		RAID(3, false, Once.LIFE),
		DROP(3, false, Once.LIFE),
		DREAM(5, false, Once.NO),
		DREAM_LOST(4, true, Once.NO),
		DREAM_FAIL(1, true, Once.LIFE),
		FRIEND(2, true, Once.PERSON),
		QUARREL(2, true, Once.PERSON),
		PEACE(1, true, Once.PERSON),
		/** Знакомство с живым; {@code arg} — {@link #EARLIER} … {@link #FIGHT}. */
		MET(5, true, Once.PERSON),
		HELP(3, true, Once.PERSON),
		MEETING(3, true, Once.PERSON),
		RAID_WITH(3, true, Once.PERSON);

		final int weight;
		/** Чужому не рассказывает. */
		final boolean personal;
		private final Once once;

		Kind(int weight, boolean personal, Once once)
		{
			this.weight = weight;
			this.personal = personal;
			this.once = once;
		}
	}

	/** Больше записей на охотника не храним. */
	static final int ROWS = 30;
	private static final long SAME = 600000;
	static final int WON = 1;
	static final int HELD = 2;
	static final int BACK = 4;
	/** Знакомы с тех пор, когда историю ещё не вели: известно только, что не позже этого дня. */
	static final int EARLIER = 0;
	static final int PARTY = 1;
	static final int TALK = 2;
	static final int AID = 3;
	static final int FIGHT = 4;

	/**
	 * @param at когда, мс; 0 — день неизвестен
	 * @param day день мира, 0 — неизвестен
	 * @param who номер персонажа, 0 — никого
	 * @param live с живым игроком: такое держится дольше
	 * @param text клан, профессия, вещь, босс, замок, мечта
	 */
	record Row(Kind kind, long at, int day, int who, String name, boolean live, long arg, String text)
	{
		int weight()
		{
			return kind.weight + (live && (kind != Kind.MET) ? 1 : 0);
		}
	}

	/**
	 * @param since с какого времени ведётся
	 * @param full с рождения и без потерь
	 * @param missed случалось, но не записано или забыто: следующее такое — уже не первое
	 * @param clan клан при последнем осмотре
	 */
	record Life(long since, boolean full, Set<Kind> missed, int clan, String clanName, int classId, List<Row> rows)
	{
		/** Можно ли о записи этого вида сказать «первый». */
		boolean first(Kind kind)
		{
			return full && !missed.contains(kind);
		}

		/** Такое было, а записать нельзя. Первое уже записано — оно первым и остаётся. */
		Life miss(Kind kind)
		{
			if (missed.contains(kind) || (find(kind, 0) != null))
			{
				return this;
			}
			final Set<Kind> more = EnumSet.of(kind);
			more.addAll(missed);
			return new Life(since, full, more, clan, clanName, classId, rows);
		}

		Row find(Kind kind, int who)
		{
			for (Row row : rows)
			{
				if ((row.kind() == kind) && ((who == 0) || (row.who() == who)))
				{
					return row;
				}
			}
			return null;
		}
	}

	/** Русская заготовка: перевод и подстановку делает {@link PhantomSpeech#format}. */
	record Line(String text, Object... args)
	{
	}

	private PhantomBiographyModel()
	{
	}

	// ---------- Запись ----------

	/** Записать. Первое остаётся первым; места нет — уходит самое неважное, а из равных — то, чего больше, но не самое раннее. */
	static Life add(Life life, Row row)
	{
		if ((row.kind().once == Once.LIFE) && (life.find(row.kind(), 0) != null))
		{
			return life;
		}
		if ((row.kind().once == Once.PERSON) && ((row.who() == 0) || (life.find(row.kind(), row.who()) != null)))
		{
			return life;
		}
		// Об одном и том же могут сообщить двое: рейд и само убийство босса.
		if ((row.kind().once == Once.NO) && life.rows().stream().anyMatch(old -> (old.kind() == row.kind()) && old.text().equals(row.text()) && (Math.abs(old.at() - row.at()) < SAME)))
		{
			return life;
		}
		final List<Row> rows = new ArrayList<>(life.rows());
		rows.add(row);
		rows.sort(Comparator.comparingLong(Row::at));
		final Set<Kind> missed = EnumSet.noneOf(Kind.class);
		missed.addAll(life.missed());
		while (rows.size() > ROWS)
		{
			final Row gone = extra(rows);
			rows.remove(gone);
			// Забытое «впервые» случится ещё раз, и первым его называть уже нельзя.
			if (gone.kind().once != Once.NO)
			{
				missed.add(gone.kind());
			}
		}
		return new Life(life.since(), life.full(), missed, life.clan(), life.clanName(), life.classId(), List.copyOf(rows));
	}

	private static Row extra(List<Row> rows)
	{
		final int least = rows.stream().mapToInt(Row::weight).min().orElse(0);
		final Map<Kind, Integer> count = new HashMap<>();
		rows.stream().filter(row -> row.weight() == least).forEach(row -> count.merge(row.kind(), 1, Integer::sum));
		final int most = count.values().stream().mapToInt(Integer::intValue).max().orElse(0);
		final Kind kind = rows.stream().filter(row -> (row.weight() == least) && (count.get(row.kind()) == most)).findFirst().orElseThrow().kind();
		return rows.stream().filter(row -> (row.weight() == least) && (row.kind() == kind)).skip(most > 1 ? 1 : 0).findFirst().orElseThrow();
	}

	/** Осмотр: профессия и клан сверяются с прошлым разом, поэтому неважно, каким путём они сменились. */
	static Life observe(Life life, long now, int day, int classId, String className, int clan, String clanName, boolean leader)
	{
		if ((life.classId() == classId) && (life.clan() == clan))
		{
			return life;
		}
		Life next = life;
		if ((classId != life.classId()) && (life.classId() >= 0))
		{
			next = add(next, new Row(Kind.PROFESSION, now, day, 0, "", false, classId, className));
		}
		if (clan != life.clan())
		{
			if (life.clan() != 0)
			{
				next = add(next, new Row(Kind.CLAN_LEFT, now, day, 0, "", false, life.clan(), life.clanName()));
			}
			if (clan != 0)
			{
				next = add(next, new Row(leader ? Kind.CLAN_FOUND : Kind.CLAN_JOIN, now, day, 0, "", false, clan, clanName));
			}
		}
		return new Life(next.since(), next.full(), next.missed(), clan, clanName, classId, next.rows());
	}

	// ---------- Хранение ----------

	private static String clean(String text)
	{
		return text == null ? "" : text.replace('|', ' ').replace(';', ' ').strip();
	}

	static String encode(Life life)
	{
		final StringBuilder sb = new StringBuilder(2048);
		sb.append("1|").append(life.since()).append('|').append(life.full() ? 1 : 0).append('|').append(life.clan()).append('|').append(clean(life.clanName())).append('|').append(life.classId()).append('|').append(String.join(",", life.missed().stream().map(Kind::name).toList()));
		for (Row row : life.rows())
		{
			sb.append(';').append(row.kind()).append('|').append(row.at()).append('|').append(row.day()).append('|').append(row.who()).append('|').append(clean(row.name())).append('|').append(row.live() ? 1 : 0).append('|').append(row.arg()).append('|').append(clean(row.text()));
		}
		return sb.toString();
	}

	/** @return {@code null} — истории ещё нет; кривая запись пропадает одна, а не вся жизнь */
	static Life decode(String stored)
	{
		if ((stored == null) || stored.isEmpty())
		{
			return null;
		}
		final String[] parts = stored.split(";");
		final String[] head = parts[0].split("\\|", -1);
		final List<Row> rows = new ArrayList<>();
		boolean lost = false;
		for (int i = 1; i < parts.length; i++)
		{
			final String[] p = parts[i].split("\\|", -1);
			try
			{
				rows.add(new Row(Kind.valueOf(p[0]), Long.parseLong(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), p[4], p[5].equals("1"), Long.parseLong(p[6]), p[7]));
			}
			catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e)
			{
				lost = true;
			}
		}
		final Set<Kind> missed = EnumSet.noneOf(Kind.class);
		for (String name : (head.length > 6) && !head[6].isEmpty() ? head[6].split(",") : new String[0])
		{
			try
			{
				missed.add(Kind.valueOf(name));
			}
			catch (IllegalArgumentException e)
			{
				lost = true;
			}
		}
		try
		{
			return new Life(Long.parseLong(head[1]), head[2].equals("1") && !lost, missed, Integer.parseInt(head[3]), head[4], Integer.parseInt(head[5]), List.copyOf(rows));
		}
		catch (NumberFormatException | ArrayIndexOutOfBoundsException e)
		{
			return null;
		}
	}

	// ---------- Из летописи ----------

	/** Легенда глазами участника; {@code null} — он там только стоял рядом или это уже есть в отношениях. */
	static Row legend(PhantomLegendModel.Legend legend, int me)
	{
		final PhantomLegendModel.Role role = legend.role(me);
		if ((role != PhantomLegendModel.Role.WINNER) && (role != PhantomLegendModel.Role.LOSER))
		{
			return null;
		}
		final boolean won = role == PhantomLegendModel.Role.WINNER;
		final String[] mark = legend.mark().split(":");
		return switch (legend.kind())
		{
			case SIEGE -> new Row(Kind.SIEGE, legend.at(), 0, 0, "", false, (won ? WON : 0) + (legend.outcome().startsWith("Замок остался") || legend.outcome().startsWith("The castle stayed") ? HELD : 0), legend.place());
			case EPIC -> new Row(won ? Kind.EPIC : Kind.EPIC_FAIL, legend.at(), 0, 0, "", false, 0, mark.length > 1 ? mark[1] : legend.title());
			case HERO -> !won ? null : new Row(Kind.HERO, legend.at(), 0, 0, "", false, 0, "");
			case RECORD -> !won ? null : new Row(Kind.RECORD, legend.at(), 0, 0, "", false, 0, legend.outcome());
			case QUARREL -> null;
		};
	}

	/** Всё по порядку. Замок держали, потеряли и взяли снова — значит, вернули. */
	static List<Row> ordered(List<Row> rows)
	{
		final List<Row> out = new ArrayList<>(rows);
		out.sort(Comparator.comparing((Row row) -> row.kind() != Kind.BIRTH).thenComparingLong(Row::at));
		final Map<String, Boolean> owned = new HashMap<>();
		for (int i = 0; i < out.size(); i++)
		{
			final Row row = out.get(i);
			if (row.kind() != Kind.SIEGE)
			{
				continue;
			}
			final Boolean before = owned.get(row.text());
			final boolean won = (row.arg() & WON) != 0;
			final boolean held = (row.arg() & HELD) != 0;
			if (won)
			{
				if (!held && Boolean.FALSE.equals(before))
				{
					out.set(i, new Row(row.kind(), row.at(), row.day(), row.who(), row.name(), row.live(), WON | BACK, row.text()));
				}
				owned.put(row.text(), true);
			}
			else if (!held && Boolean.TRUE.equals(before))
			{
				owned.put(row.text(), false);
			}
		}
		return List.copyOf(out);
	}

	// ---------- Рассказ ----------

	/** Чужому — общее, другу — и личное, а своё общее с собеседником — всегда. */
	static boolean open(Row row, boolean close, int listener)
	{
		return close || !row.kind().personal || ((listener != 0) && (row.who() == listener));
	}

	/** Самое важное: общее с собеседником впереди, одного вида — одна запись. По порядку времени. */
	static List<Row> pick(List<Row> rows, boolean close, int listener, int max)
	{
		final List<Row> sorted = new ArrayList<>(rows.stream().filter(row -> open(row, close, listener)).toList());
		sorted.sort(Comparator.comparingInt((Row row) -> -(row.weight() + ((listener != 0) && (row.who() == listener) ? 5 : 0))).thenComparing(Comparator.comparingLong(Row::at).reversed()));
		final Set<Kind> seen = EnumSet.noneOf(Kind.class);
		final Set<Row> taken = new HashSet<>();
		for (Row row : sorted)
		{
			if ((taken.size() < max) && seen.add(row.kind()))
			{
				taken.add(row);
			}
		}
		return rows.stream().filter(taken::contains).toList();
	}

	/**
	 * Запись словами, без рода: её говорит и он, и она, и страница.
	 * @param first {@link Life#first}
	 */
	static Line line(Row row, boolean first, int listener)
	{
		final boolean you = (listener != 0) && (row.who() == listener);
		return switch (row.kind())
		{
			case BIRTH -> new Line("появление в этом мире");
			case PROFESSION -> new Line("новая профессия — %s", row.text());
			case KILLED -> you ? new Line(first ? "первая смерть в пвп, и от твоей руки" : "смерть от твоей руки") : new Line(first ? "первая смерть в пвп, убийца — %s" : "смерть в пвп, убийца — %s", row.name());
			case CLAN_FOUND -> new Line("свой клан «%s»", row.text());
			case CLAN_JOIN -> new Line("вступление в клан «%s»", row.text());
			case CLAN_LEFT -> new Line("прощание с кланом «%s»", row.text());
			case SIEGE -> new Line((row.arg() & BACK) != 0 ? "осада, %s: замок вернули" : (row.arg() & (WON | HELD)) == (WON | HELD) ? "осада, %s: замок удержали" : (row.arg() & WON) != 0 ? "осада, %s: замок взяли" : (row.arg() & HELD) != 0 ? "осада, %s: взять не вышло" : "осада, %s: замок ушёл другим", row.text());
			case EPIC -> new Line("победа над эпиком: %s", row.text());
			case EPIC_FAIL -> new Line("рейд на эпика лёг: %s", row.text());
			case HERO -> new Line("звание героя Олимпиады");
			case RECORD -> new Line("рекорд мира: %s", row.text());
			case RAID -> new Line(first ? "первый рейд-босс: %s" : "рейд-босс: %s", row.text());
			case DROP -> new Line(first ? "первый большой дроп: %s" : "большой дроп: %s", row.text());
			case DREAM -> new Line("мечта сбылась: %s", row.text());
			case DREAM_LOST -> new Line("мечту пришлось бросить: %s", row.text());
			case DREAM_FAIL -> new Line("срыв на пути к мечте: %s", row.text());
			case FRIEND -> you ? new Line("дружба с тобой") : new Line("дружба с %s", row.name());
			case QUARREL -> you ? new Line("ссора с тобой") : new Line("ссора с %s", row.name());
			case PEACE -> you ? new Line("мир с тобой") : new Line("мир с %s", row.name());
			case MET -> you ? new Line("знакомство с тобой") : new Line("знакомство с %s", row.name());
			case HELP -> you ? new Line("твоя помощь в бою") : new Line("помощь в бою от %s", row.name());
			case MEETING -> you ? new Line("наша встреча в назначенный час") : new Line("встреча в назначенный час с %s", row.name());
			case RAID_WITH -> you ? new Line("наш общий рейд: %s", row.text()) : new Line("рейд вместе с %s: %s", row.name(), row.text());
		};
	}

	/** «Как мы познакомились?» Не с рождения ведём — и не говорим, что это был первый раз. */
	static Line met(Row row, boolean first, String date)
	{
		if (row == null)
		{
			return new Line(first ? "да мы вроде только познакомились)" : "честно, не помню");
		}
		if (!first || (row.arg() == EARLIER))
		{
			return new Line("точно не скажу, но %s мы уже были знакомы", date);
		}
		return new Line(row.arg() == PARTY ? "познакомились %s, в одной пати" : row.arg() == AID ? "познакомились %s, с твоей помощи всё и началось" : row.arg() == FIGHT ? "познакомились %s, и началось всё с драки" : "познакомились %s, просто разговорились", date);
	}

	// ---------- Вопросы ----------

	enum Ask
	{
		NONE,
		ABOUT,
		WHO,
		MET
	}

	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
	private static final String L = "(?<![\\p{L}\\d])";
	private static final String R = "(?![\\p{L}\\d])";
	private static final Pattern ABOUT = Pattern.compile(L + "(?:(?:расска(?:жи|жешь)|поведай)\\s+(?:(?:мне|нам|немного|чуть|что\\s*нибудь)\\s+)*(?:о|про)\\s+(?:себе|себя|свою\\s+(?:жизнь|историю)|своей\\s+жизни)|расскажи\\s+(?:мне\\s+)?свою\\s+историю|какая\\s+у\\s+тебя\\s+история|tell\\s+(?:me|us)\\s+(?:(?:a\\s+(?:bit|little)|something|more)\\s+)?(?:about\\s+yourself|your\\s+story)|what(?:'?s|\\s+is)\\s+your\\s+story)" + R, FLAGS);
	private static final Pattern WHO = Pattern.compile("^(?:(?:а|ну|слушай|слыш|эй|привет|hey|so|and)\\s+)*(?:кто\\s+ты|ты\\s+кто|who\\s+are\\s+you|who\\s+r\\s+u)(?:\\s+(?:такой|такая|вообще|по\\s+жизни|anyway))*$", FLAGS);
	private static final Pattern MEET = Pattern.compile(L + "(?:(?:как|где|когда)\\s+мы\\s+(?:с\\s+тобой\\s+)?(?:вообще\\s+)?познакомились|(?:how|where|when)\\s+did\\s+we\\s+(?:first\\s+)?meet)" + R, FLAGS);

	/** @param text без имени пешки */
	static Ask ask(String text)
	{
		final String clean = text == null ? "" : text.toLowerCase(java.util.Locale.ROOT).replace('ё', 'е').replaceAll("[^\\p{L}\\d']+", " ").strip();
		return clean.length() > 120 ? Ask.NONE : MEET.matcher(clean).find() ? Ask.MET : ABOUT.matcher(clean).find() ? Ask.ABOUT : WHO.matcher(clean).matches() ? Ask.WHO : Ask.NONE;
	}
}