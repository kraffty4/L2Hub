// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L2Hub: встреча в назначенный час (docs/PHANTOMS.md, раздел 4.229, ключ {@code HunterMeetings}) — разбор фразы, расчёт часа и ход встречи. Без сервера, мозгов и базы.
 * Час — по часам компьютера: время мира (раздел 4.187) встречу не сдвигает.
 */
final class PhantomMeetingModel
{
	/** Час уже прошёл. */
	static final long PAST = -1;
	/** Дальше {@value #FAR_DAYS} суток не загадывает. */
	static final long FAR = -2;
	private static final int FAR_DAYS = 8;

	/** За столько до часа пешка входит в игру и её больше никуда не зовут, мс. */
	static final long ONLINE = 600000;
	/** Напоминает другу, мс. */
	static final long REMIND = 600000;
	/** Договорились только что — напоминать незачем, мс. */
	private static final long FRESH = 1800000;
	/** Выходит к месту, мс. */
	static final long LEAVE = 180000;
	/** Занята в последнюю минуту — предупреждает, что опоздает. */
	private static final long LATE = 60000;
	/** Сама пришла позже этого — за пустое место не обижается. */
	private static final long EXCUSED = 180000;
	/** Друг пришёл, пати не позвал: столько ещё стоит рядом. */
	static final long STAY = 300000;
	/** Не довелось сказать «ты не пришёл» или «извини» — через столько забыла. */
	private static final long FORGET = 7L * 86400000;
	/** Друг написал, что задержится. */
	static final long EXTRA = 600000;
	/** Дольше стольких минут опоздавшего не ждёт. */
	static final int DELAY_MAX = 60;

	/** Место названо не названием. */
	static final String HERE = "@here";
	static final String YOURS = "@yours";
	static final String GATE = "@gate";
	static final String ANY = "@any";
	static final String TOWN = "@town:";

	enum State
	{
		/** Договорились. */
		OPEN("o"),
		/** Пешка на месте и ждёт. */
		HERE("h"),
		/** Встретились. */
		TOGETHER("t"),
		/** Друг не пришёл; осталось сказать. */
		MISSED("m"),
		/** Не пришла сама; осталось извиниться. */
		SORRY("s");

		final String code;

		State(String code)
		{
			this.code = code;
		}

		static State of(String code)
		{
			for (State state : values())
			{
				if (state.code.equals(code))
				{
					return state;
				}
			}
			return null;
		}
	}

	/** Что сделать по ходу встречи. */
	enum Act
	{
		NONE,
		REMIND,
		LATE,
		/** Друг подошёл. */
		MEET,
		/** Уже в одной пати, без лишних слов. */
		PARTY,
		/** Постояли, пати не вышло. */
		PART,
		TELL_MISSED,
		TELL_SORRY,
		/** Говорить не о чем. */
		FORGET
	}

	static final class Meeting
	{
		final int player;
		final String name;
		final long at;
		final long made;
		final int x;
		final int y;
		final int z;
		/** Место словами на языке мира: «у гейткипера в Гиране». */
		final String place;
		volatile State state = State.OPEN;
		volatile boolean reminded;
		volatile boolean late;
		/** Мир в этот час не работал: не виноват никто. */
		volatile boolean down;
		/** Друг был в игре в назначенное время. */
		volatile boolean seen;
		/** Друг предупредил, что в этот час не выйдет: не пришёл — обижаться не на что. */
		volatile boolean warned;
		/** Друг попросил подождать, мс. */
		volatile long extra;
		/** Когда пешка пришла и когда встретились, мс. */
		volatile long arrived;
		/** Когда её увели с места: вернулась тут же — считается, что не уходила. */
		volatile long left;
		volatile long met;

		Meeting(int player, String name, long at, long made, int x, int y, int z, String place)
		{
			this.player = player;
			this.name = name;
			this.at = at;
			this.made = made;
			this.x = x;
			this.y = y;
			this.z = z;
			this.place = place;
		}

		/** Ещё впереди или идёт. */
		boolean open()
		{
			return (state == State.OPEN) || (state == State.HERE) || (state == State.TOGETHER);
		}

		/** Пришла. Отошла меньше чем на минуту — пришла тогда же, когда и в первый раз. */
		void arrive(long now)
		{
			arrived = (arrived > 0) && ((now - left) < 60000) ? arrived : now;
			state = State.HERE;
		}

		long end(long wait)
		{
			return at + wait + extra;
		}
	}

	/**
	 * Что видно в мире сейчас.
	 * @param hunter пешка в игре
	 * @param busy и не может отойти: пати с другим живым, рейд, бой, смерть
	 * @param player друг в игре
	 * @param near они рядом
	 * @param party они в одной пати
	 */
	record Facts(boolean hunter, boolean busy, boolean player, boolean near, boolean party)
	{
	}

	/**
	 * @param strong «встретимся», «пересечёмся»: речь о встрече, даже без часа
	 * @param meets о встрече сказано хоть как-то: «встреча», «увидимся» тоже
	 * @param weak «давай», «сходим», «го»: о встрече, только если назван день или час
	 * @param asks «во сколько встречаемся?»
	 * @param nope вся фраза — «нет», «забей», «не надо»: на вопрос пешки это отказ
	 * @param drops вся фраза — отказ прийти: «извини, завтра не смогу»
	 * @param quits голое «отмена», «передумал»: о встрече, только если сказано ей шёпотом
	 * @param delays «опаздываю», «щас буду»
	 * @param delay на сколько минут опоздает; 0 — не сказал
	 * @param comes «буду», «приду»: названный час — когда дойдёт
	 * @param mends поправка к только что назначенному: «нет, утром», «лучше в девять»
	 * @param moves явная поправка: место меняют только так, «погнали тут» — не о встрече
	 * @param resets «давай», «лучше», «перенесём»: названный час — новое время встречи, а не когда дойдёт
	 * @param day день; {@code null} — не назван
	 * @param today назван сегодняшний
	 * @param weekday день недели: если сегодняшний час прошёл, это через неделю
	 * @param minute минуты от полуночи, как сказано; −1 — час не назван
	 * @param exact 24-часовое время: «20:00», «08:30»
	 * @param part {@code a} утро, {@code p} день или вечер, {@code n} ночь, пробел — не сказано
	 * @param in через сколько минут; 0 — не сказано
	 * @param place место: одно из {@link #HERE}, {@link #YOURS}, {@link #GATE}, {@link #ANY}, {@link #TOWN} с городом или как назвали; {@code null} — не названо
	 * @param bare место без предлога или из длинной фразы: может оказаться и просто словами
	 */
	record Said(boolean strong, boolean meets, boolean weak, boolean asks, boolean nope, boolean drops, boolean quits, boolean delays, int delay, boolean comes, boolean mends, boolean moves, boolean resets, LocalDate day, boolean today, boolean weekday, int minute, boolean exact, char part, int in, String place, boolean bare)
	{
		boolean timed()
		{
			return (minute >= 0) || (in > 0);
		}

		/** О времени или месте хоть что-то. */
		boolean tells()
		{
			return timed() || (day != null) || (part != ' ') || (place != null);
		}

		/** Кроме места ничего: понятно оно или нет, знает только карта. */
		boolean onlyPlace()
		{
			return bare && !timed() && (day == null) && (part == ' ') && !meets;
		}

		/** О встрече сказано так, что с приказом не спутать: сама встреча, день или точный час. */
		private boolean explicit(LocalDate today)
		{
			return meets || ((day != null) && (timed() || !day.equals(today))) || (timed() && ((part != ' ') || exact));
		}
	}

	/** Что живой имеет в виду. */
	enum Intent
	{
		/** Не о встрече. */
		NONE,
		/** «Когда встречаемся?» */
		STATUS,
		/** Договариваться раздумал. */
		DROP,
		/** Отменяет назначенную. */
		CANCEL,
		/** Опоздает. */
		DELAY,
		/** Назначает, отвечает на вопрос или поправляет. */
		TALK
	}

	/**
	 * @param command фраза — приказ, просьба о бафе, лидерстве или услуге: её слушают те, кому она сказана
	 * @param asked пешка спросила час или место и ждёт ответа
	 * @param agreed договорились только что
	 * @param whisper сказано ей одной
	 * @param mate они в одной пати: приказ есть кому выполнять
	 * @param hired пешка нанята: «отмена» — про заказ
	 * @param mine час уже назначенной встречи с этим игроком, мс; 0 — нет
	 */
	record Scene(boolean command, boolean asked, boolean agreed, boolean whisper, boolean mate, boolean hired, long mine)
	{
	}

	/** Приказы, просьбы и услуги встречей не бывают, что бы пешка ни спросила: в сомнении — не о встрече. */
	static Intent intent(Said said, Scene scene, ZonedDateTime now)
	{
		final long nowMs = now.toInstant().toEpochMilli();
		final boolean soon = (scene.mine() > 0) && (nowMs >= (scene.mine() - ONLINE));
		// «Подожди меня, бегу» тому, кто ждёт на месте, — не приказ стоять.
		if (soon && said.delays() && !(said.timed() && said.resets()) && ((said.day() == null) || said.today()) && (!scene.command() || !scene.mate()))
		{
			return Intent.DELAY;
		}
		if (scene.command() && !said.explicit(now.toLocalDate()))
		{
			return Intent.NONE;
		}
		if ((scene.mine() > 0) && said.asks() && said.meets() && !said.timed())
		{
			return Intent.STATUS;
		}
		if (scene.asked() && !said.timed() && (said.nope() || said.quits() || said.drops()))
		{
			return Intent.DROP;
		}
		if ((scene.mine() > 0) && !said.timed() && !scene.hired())
		{
			final LocalDate day = day(scene.mine(), now);
			// В пати «не успею» чаще про моба: слушать, только если речь о том дне, о самой встрече или она вот-вот.
			final boolean about = scene.whisper() || scene.agreed() || said.meets() || day.equals(said.day()) || (nowMs >= (scene.mine() - 3600000L));
			if ((said.drops() && about && ((said.day() == null) || day.equals(said.day()))) || (said.quits() && scene.whisper()))
			{
				return Intent.CANCEL;
			}
		}
		final boolean otherDay = (said.day() != null) && !said.day().equals(now.toLocalDate());
		if (scene.asked() && said.tells())
		{
			return said.onlyPlace() && said.place().startsWith("@") ? Intent.NONE : Intent.TALK;
		}
		if (scene.agreed() && ((said.mends() && (said.timed() || (said.part() != ' ') || otherDay)) || (said.moves() && (said.place() != null) && said.place().startsWith("@"))))
		{
			return Intent.TALK;
		}
		final boolean starts = (!said.asks() || said.timed()) && ((said.strong() && (said.tells() || (scene.mine() == 0))) || ((said.weak() || said.meets()) && (said.timed() || otherDay)));
		return starts ? Intent.TALK : Intent.NONE;
	}

	/**
	 * Когда опоздавший дойдёт.
	 * @param mine час встречи, мс
	 * @return мс Unix; 0 — не сказал
	 */
	static long arrival(Said said, long mine, ZonedDateTime now)
	{
		final long nowMs = now.toInstant().toEpochMilli();
		if (said.in() > 0)
		{
			return nowMs + (said.in() * 60000L);
		}
		if (said.delay() > 0)
		{
			return Math.max(mine, nowMs) + (said.delay() * 60000L);
		}
		if ((said.minute() < 0) || !said.comes())
		{
			return 0;
		}
		final Draft draft = new Draft();
		draft.add(said, nowMs);
		final long at = resolve(draft, now);
		return at > mine ? at : 0;
	}

	/**
	 * Сколько ждать сверх обычного, мс. Только продлевает: «бегу» после «опоздаю на час» срок не сокращает.
	 * @param arrival {@link #arrival}
	 */
	static long extra(Meeting m, long arrival, long now)
	{
		final long expected = arrival > 0 ? arrival : Math.max(m.at, now) + 300000;
		return Math.max(m.extra, Math.min(Math.max(EXTRA, (expected - m.at) + 300000), (DELAY_MAX + 5) * 60000L));
	}

	/** Столько не прождёт. */
	static boolean tooLate(Meeting m, long arrival)
	{
		return arrival > (m.at + (DELAY_MAX * 60000L));
	}

	/** День, которым встречу называют вслух: полночь — это конец прошлого дня. */
	static LocalDate day(long at, ZonedDateTime now)
	{
		final ZonedDateTime date = java.time.Instant.ofEpochMilli(at).atZone(now.getZone());
		return date.getHour() == 0 ? date.toLocalDate().minusDays(1) : date.toLocalDate();
	}

	/** Недоговорённое: день, час и место называют и по отдельности. */
	static final class Draft
	{
		LocalDate day;
		boolean weekday;
		int minute = -1;
		boolean exact;
		char part = ' ';
		/** «Через час» — сразу готовое время, мс. */
		long at;
		String place;
		/** Когда последний раз говорили и сколько раз переспросила. */
		long touched;
		int asked;
		/** Уже договорились: «нет, лучше утром» ещё поправит. */
		boolean agreed;
		/** Друг опоздает настолько, что ждать его не станут: «нет» на вопрос о другом времени отменяет и встречу. */
		boolean late;
		/** Назван сегодняшний день. */
		boolean today;

		/** Переносят назначенное: день прежний, пока не назван другой. Сегодняшний — нет: «лучше в 9 утра» вечером значит завтра. */
		static Draft of(long mine, ZonedDateTime now)
		{
			final Draft draft = new Draft();
			final LocalDate day = PhantomMeetingModel.day(mine, now);
			draft.day = day.isAfter(now.toLocalDate()) ? day : null;
			return draft;
		}

		void add(Said said, long now)
		{
			if (agreed && (said.day() == null) && !weekday && (said.timed() || (said.part() != ' ')))
			{
				day = today ? null : day;
			}
			if (said.in() > 0)
			{
				at = now + (said.in() * 60000L);
				day = null;
				minute = -1;
			}
			if (said.day() != null)
			{
				day = said.day();
				weekday = said.weekday();
				today = said.today();
				at = 0;
			}
			if (said.minute() >= 0)
			{
				minute = said.minute();
				exact = said.exact();
				at = 0;
			}
			if (said.part() != ' ')
			{
				part = said.part();
			}
			if (said.place() != null)
			{
				place = said.place();
			}
			touched = now;
		}
	}

	private static final String L = "(?<![\\p{L}\\d])";
	private static final String R = "(?![\\p{L}\\d])";

	private static final Map<String, Integer> NUMBERS = new LinkedHashMap<>();
	private static final Map<Pattern, DayOfWeek> WEEK = new LinkedHashMap<>();
	private static final String[] ORDINALS = { "первого", "второго", "третьего", "четвертого", "пятого", "шестого", "седьмого", "восьмого", "девятого", "десятого", "одиннадцатого", "двенадцатого" };
	static
	{
		// Длинные раньше коротких: «двадцать один» — не «двадцать».
		number(23, "двадцать три");
		number(22, "двадцать два");
		number(21, "двадцать один");
		number(20, "двадцать");
		number(19, "девятнадцать");
		number(18, "восемнадцать");
		number(12, "двенадцать", "двенадцати", "twelve");
		number(11, "одиннадцать", "одиннадцати", "eleven");
		number(10, "десять", "десяти", "ten");
		number(9, "девять", "девяти", "nine");
		number(8, "восемь", "восьми", "eight");
		number(7, "семь", "семи", "seven");
		number(6, "шесть", "шести", "six");
		number(5, "пять", "пяти", "five");
		number(4, "четыре", "четырем", "четырех", "four");
		number(3, "три", "трем", "трех", "three");
		number(2, "два", "две", "двум", "двух", "two");
		number(1, "один", "одну", "час", "часу", "one");

		week(DayOfWeek.MONDAY, "понедельник|monday");
		week(DayOfWeek.TUESDAY, "вторник|tuesday");
		week(DayOfWeek.WEDNESDAY, "сред[уы]|среда|wednesday");
		week(DayOfWeek.THURSDAY, "четверг|thursday");
		week(DayOfWeek.FRIDAY, "пятниц[уыа]|friday");
		week(DayOfWeek.SATURDAY, "суббот[уыа]|saturday");
		week(DayOfWeek.SUNDAY, "воскресенье|воскресение|sunday");
	}

	private static final String WORD = String.join("|", NUMBERS.keySet());
	/** Перед часом: «в восемь», «к 8», «часиков в девять». */
	private static final String AT = "(?:(?:где\\s*то|примерно|около|часов|часиков|at|by|around|about)\\s+)?(?:в|во|к|на|at|by|around|about)\\s+";
	private static final String PART = "утра|дня|вечера|ночи|am|pm|a\\s?m|p\\s?m";
	/** «В 8 лвл», «в два лица», «в 2 окна» — не час. */
	private static final String NOT_HOUR = "(?!\\s*(?:лвл|ур(?:овн[а-я]*)?|lvl|lv|levels?|%|кк|k|аден[а-я]*|adena|шт[а-я]*|чел[а-я]*|лица|лиц|рыла|окна|окно|раза?|пати|мин[а-я]*|мобов|моба|people|times?|дней|days?|недел[а-я]*|weeks?|цел[а-я]*|таргет[а-я]*|рук[а-я]*|заход[а-я]*|пачк[а-я]*|пачек|этаж[а-я]*|комнат[а-я]*|сторон[а-я]*|голос[а-я]*|шаг[а-я]*|прием[а-я]*|слов[а-я]*|момент|миг|день|прекрасный|раунд[а-я]*|круг[а-я]*|удар[а-я]*|каст[а-я]*|калитк[а-я]*|и\\s+тот|targets?|hands?|floors?|rooms?)" + R + ")";
	private static final String GO = "давай(?:те)?|го|погнали|пойдем|пошли|сходим|сходить|покачаемся|покачаться|качнемся|побегаем|соберемся|собираемся|поиграем|приходи|приходить|подходи|подтягивайся|подгребай|let'?s|come";
	private static final String MEET = "встретимся|встречаемся|встретиться|встретится|увидимся|пересечемся|пересечься|состыкуемся|свидимся|meet(?:\\s*up)?";
	/** После «в восемь» без утра, минут и дня бывает только это: «в одну цель» и «на 3 этаж» — не час, какое бы слово ни стояло. */
	private static final Pattern NEXT = pattern("^\\s*(?:$|(?:у|в|во|на|возле|около|к|ко|рядом|перед|или|а|но|если|тут|здесь|там|где|со\\s+мной|тебе|тебя|нас|норм[а-я]*|сойдет|подойдет|пойдет|ок|окей|можно|удобно|лучше|как|хорошо|ладно|буду|будем|смогу|подойду|подходит|приду|приеду|зайду|успею|устро[а-я]*|устраивает|вместе|вдвоем|с\\s+тобой|не\\s+опаздывай|плиз|плз|пж|пожалуйста|тогда|наверн[а-я]*|думаю|точно|ровно|примерно|договор[а-я]*|я|и|ага|да|please|pls|then|sharp|maybe|probably|i|if|ok|okay|sounds|at|in|near|by|here|there|or|works|" + GO + "|" + MEET + ")" + R + ")");
	/** «На час», «на 2 часа» — сколько, а не когда. «На 9 часов» — когда, только если речь о переносе и встрече или это весь ответ. */
	private static final Pattern SPAN = pattern("^(?:.*\\s)?на\\s+$");
	private static final String MOVE = "перенес(?:ем|ти)|передвин(?:ем|уть)|сдвин(?:ем|уть)|move\\s+(?:it\\s+to|(?:our|the)\\s+meeting)|reschedule";
	private static final Pattern MOVES = pattern(L + "(?:" + MOVE + "|" + MEET + ")" + R);
	private static final Pattern REPLY_ON = pattern("^(?:(?:давай|лучше|ну|тогда|ок|может|нет|не|а|да|или)\\s+)*на\\s");
	private static final Pattern COMES = pattern(L + "(?:буду|приду|подойду|прибегу|добегу|дойду|освобожусь|be\\s+there|see\\s+you|i'?ll\\s+come)" + R);
	/** Вместе с часом — новое время, а не «насколько опоздаю». */
	private static final Pattern RESET = pattern(L + "(?:давай(?:те)?|лучше|" + MOVE + "|" + MEET + "|let'?s|better|instead)" + R);
	private static final Pattern CLOCK = pattern(L + "(" + AT + ")?(\\d{1,2})(?!\\d)(?:[:](\\d{2}))?(\\s*(?:часов|часа|час|ч|o'?clock))?(?:\\s*(" + PART + "))?" + R + NOT_HOUR);
	private static final Pattern SPOKEN = pattern(L + "(" + AT + ")?(" + WORD + ")(?:\\s+(тридцать|пятнадцать|сорок\\s+пять|сорок|двадцать|десять|thirty|fifteen))?(\\s+(?:часов|часа|час|o'?clock))?(?:\\s+(" + PART + "))?" + R + NOT_HOUR);
	private static final Pattern HALF = pattern(L + "(?:(?:в|к)\\s+)?(?:пол|половин[ауе])\\s*(" + String.join("|", ORDINALS) + ")(?:\\s+(" + PART + "))?" + R);
	private static final Pattern NOON = pattern(L + "(?:в\\s+|at\\s+)?(?:полдень|noon)" + R);
	private static final Pattern MIDNIGHT = pattern(L + "(?:в\\s+|at\\s+)?(?:полночь|midnight)" + R);
	private static final String SOME = "(\\d{1,3}|" + WORD + "|пару|a\\s+couple\\s+of)";
	private static final Pattern IN_HALF = pattern(L + "(?:через\\s+(?:полчаса|пол\\s+часа|полчасика)|in\\s+half\\s+an\\s+hour)" + R);
	private static final Pattern IN_SESQUI = pattern(L + "(?:через\\s+полтора\\s+часа|in\\s+an?\\s+hour\\s+and\\s+a\\s+half)" + R);
	private static final Pattern IN_MINUTES = pattern(L + "(?:через|in)\\s+(?:" + SOME + "\\s*(?:минут[а-я]*|мин|minutes?|mins?)|минут\\s+(\\d{1,3})|минут[а-я]*|a\\s+minute)" + R);
	private static final Pattern IN_HOURS = pattern(L + "(?:через|in)\\s+" + SOME + "\\s*(?:час[а-я]*|ч|hours?|h)" + R);
	private static final Pattern IN_HOUR = pattern(L + "(?:через\\s+(?:час|часик|часок)|in\\s+an\\s+hour)" + R);
	private static final Pattern IN_DAYS = pattern(L + "(?:через|in)\\s+" + SOME + "\\s*(?:день|дня|дней|days?)" + R);
	private static final Pattern IN_WEEK = pattern(L + "(?:через\\s+недел[юь][а-я]*|in\\s+a\\s+week|next\\s+week)" + R);
	private static final Pattern AFTER_TOMORROW = pattern(L + "(?:послезавтра|(?:the\\s+)?day\\s+after\\s+tomorrow)" + R);
	private static final Pattern TOMORROW = pattern(L + "(?:завтра|tomorrow|tmrw?)" + R);
	private static final Pattern FOR_TODAY = pattern(L + "(?:на\\s+сегодня|for\\s+today)" + R);
	private static final Pattern TODAY = pattern(L + "(?:сегодня|сеня|today)" + R);
	private static final Pattern TONIGHT = pattern(L + "(?:tonight)" + R);
	private static final Pattern MORNING = pattern(L + "(?:утром|с\\s+утра|утра|in\\s+the\\s+morning|morning)" + R);
	private static final Pattern EVENING = pattern(L + "(?:вечером|вечерком|вечера|днем|in\\s+the\\s+(?:evening|afternoon)|evening|afternoon)" + R);
	private static final Pattern NIGHT = pattern(L + "(?:ночью|at\\s+night)" + R);

	private static final Pattern STRONG = pattern(L + "(?:" + MEET + "|встречу|встреча|meeting|see\\s+you)" + R);
	/** Приказ или наём, а с названным днём — уговор: «жди меня завтра в 8». */
	private static final Pattern WEAK_DAY = pattern(L + "(?:жди(?:те)?\\s+меня|сходи(?:те)?\\s+со\\s+мной)" + R);
	private static final Pattern WEAK = pattern(L + "(?:" + GO + "|" + MOVE + "|жду|ждать|буду\\s+ждать|договор[а-я]*|wanna|want\\s+to|join\\s+me|party\\s*up|i'?ll\\s+wait|be\\s+there)" + R);
	/** «Увидимся», «see you», «nice to meet you», «brb, meeting» — чаще не о ней: без часа и дня не считается. */
	private static final Pattern GOODBYE = pattern(L + "(?:увидимся|see\\s+you|встреча|встречу|meeting|(?<!let's |lets |wanna |want to )meet(?!\\s*up|\\s+me))" + R);
	private static final Pattern NEVER = pattern(L + "(?:не|не\\s+будем|не\\s+надо|don'?t|won'?t|not)\\s+(?:встретимся|встречаемся|увидимся|пересечемся|meet)" + R);
	private static final Pattern ASKS = pattern(L + "(?:во\\s+сколько|когда|где(?!\\s+(?:то|угодно|хочешь|удобно|скажешь))|помнишь|не\\s+забыл[а]?|what\\s+time|when|where|remember)" + R);
	private static final String POLITE = "(?:(?:ой|блин|слушай|извини|сорри|сорян|прости|все|я|но|sorry|sry|i)\\s+)*";
	private static final Pattern NOPE = pattern("^" + POLITE + "(?:нет|неа|не|забей|не\\s+(?:надо|хочу|сейчас|буду)|потом(?:\\s+как\\s*нибудь)?|никак|no|nope|nah|not\\s+now|later)(?:\\s+(?:потом|спасибо|пока|не\\s+надо|забей|сорян|извини|thanks))*$");
	/** Отказ прийти, когда встреча уже назначена: «не смогу хилить» и «не надо меня бафать» — о другом. */
	private static final Pattern DROPS = pattern("^" + POLITE + "(?:(?:завтра|сегодня|вечером|в\\s+[а-я]+)\\s+)?(?:не\\s+(?:приду|смогу|получится|успею|выйдет)(?:\\s+(?:завтра|сегодня|вечером|прийти|быть|подойти|встретиться|встретится|к\\s+тебе|туда|уже|извини|сорри|сорян|прости|давай\\s+потом|в\\s+[а-я]+))*|отмен(?:им|яем|яй|и|ить|а)\\s+(?:нашу\\s+)?(?:встреч[а-я]*|на\\s+завтра|завтра|сегодня)|(?:встреча\\s+)?отменяется|cancel\\s+(?:our|the)\\s+meeting|(?:can'?t|won'?t)\\s+(?:make|come)(?:\\s+(?:it|tomorrow|today|tonight))*)$");
	private static final Pattern QUITS = pattern("^" + POLITE + "(?:отмен(?:а|и|им|яй|яем|ить)(?:\\s+все)?|передумал[а]?|не\\s+жди(?:\\s+меня)?|cancel(?:\\s+it)?|never\\s*mind|forget\\s+it)$");
	private static final Pattern MENDS = pattern("^(?:нет|не|ой|а|лучше|no|or|better|actually)" + R + "|" + L + "(?:лучше|instead|better)" + R);
	private static final Pattern DELAY_HALF = pattern(L + "(?:на\\s+(?:полчаса|пол\\s+часа|полчасика)|half\\s+an\\s+hour)" + R);
	private static final Pattern DELAY_SESQUI = pattern(L + "на\\s+полтора\\s+часа" + R);
	private static final Pattern DELAY_MINUTES = pattern(L + "(\\d{1,3}|" + WORD + ")\\s*(?:минут[а-я]*|мин|minutes?|mins?)" + R);
	private static final Pattern DELAY_HOURS = pattern(L + "(?:(?:на|через)\\s+(?:еще\\s+)?(\\d{1,2}|" + WORD + ")\\s*(?:час[а-я]*|ч)|(\\d{1,2}|" + WORD + ")\\s*hours?)" + R);
	private static final Pattern DELAY_HOUR = pattern(L + "(?:на\\s+(?:час|часик|часок)|an\\s+hour)" + R);
	private static final Pattern DELAYS = pattern(L + "(?:опаздыва[а-я]*|опозда[а-я]*|задерж[а-я]*|задержива[а-я]*|(?:ща|щас|сейчас|скоро)\\s+(?:буду|приду|подойду|прибегу)|бегу|лечу|уже\\s+иду|подожди(?:\\s+меня)?|жди(?:\\s+меня)?|running\\s+late|be\\s+late|on\\s+my\\s+way|omw|wait\\s+for\\s+me|almost\\s+there)" + R);

	private static final Pattern PLACE_HERE = pattern(L + "(?:тут|здесь|на\\s+(?:этом|том)(?:\\s+же)?\\s+месте|там\\s+же|here|same\\s+place|this\\s+place)" + R);
	private static final Pattern PLACE_YOURS = pattern(L + "(?:у\\s+тебя(?:\\s+на\\s+споте)?|на\\s+твоем\\s+споте|к\\s+тебе|at\\s+your\\s+(?:spot|place)|your\\s+spot)" + R);
	private static final Pattern PLACE_ANY = pattern(L + "(?:где\\s+(?:угодно|хочешь|удобно|скажешь)|без\\s+разницы|все\\s+равно|пофиг|выбирай|выбери|(?:сам|сама)\\s+(?:реши|выбирай|скажи)|любое|не\\s+знаю|any(?:where)?|you\\s+(?:pick|choose|decide)|whatever|wherever)" + R);
	private static final Pattern PLACE_GATE = pattern(L + "(?:у|возле|около|на|к|рядом\\s+с|at|by|near)\\s+(?:the\\s+)?(?:гк|гейт[а-я]*|гейткипер[а-я]*|телепорт[а-я]*|тпшк[а-я]*|gk|gatekeeper|gate)" + R);
	private static final Map<String, String> VILLAGES = new LinkedHashMap<>();
	static
	{
		VILLAGES.put("(?:деревн[а-я]*\\s+)?(?:темны[а-я]*\\s+эльф[а-я]*)|дарк\\s*эльф[а-я]*|dark\\s*el(?:f|ves|ven)(?:\\s+village)?", "dark elven");
		VILLAGES.put("(?:деревн[а-я]*\\s+)?(?:светлы[а-я]*\\s+)?эльф[а-я]*|el(?:f|ves|ven)(?:\\s+village)?", "elven");
		VILLAGES.put("(?:деревн[а-я]*\\s+)?орк[а-я]*|orc(?:s)?(?:\\s+village)?", "orc");
		VILLAGES.put("(?:деревн[а-я]*\\s+)?камаэл[а-я]*|kamael(?:s)?(?:\\s+village)?", "kamael");
		VILLAGES.put("талк[а-я]*(?:\\s+айленд[а-я]*)?|говорящ[а-я]*\\s+остров[а-я]*|talking\\s+island(?:\\s+village)?|\\bti\\b", "talking island");
	}
	/** Место по названию: только после предлога, иначе «давай завтра в восемь покачаемся» дало бы место «покачаемся». */
	private static final Pattern NAMED = pattern(L + "(?:у|возле|около|в|во|на|рядом\\s+с|перед|недалеко\\s+от|at|in|near|by|outside)\\s+(.+)$");
	private static final Pattern FILLER = pattern(L + "(?:нет|неа|не|no|nope|yes|давай(?:те)?|го|погнали|пойдем|пошли|сходим|сходить|покачаемся|покачаться|побегаем|поиграем|встретимся|встречаемся|встретиться|увидимся|пересечемся|соберемся|приходи|подходи|жду|тогда|там|тебя|меня|нас|мне|со\\s+мной|вместе|рб|рейд[а-я]*|босс[а-я]*|кач|фарм|квест[а-я]*|пати|пару|часов|час|часик|плиз|плз|пж|пожалуйста|ок|да|ладно|хорошо|ну|а|и|же|ка|лучше|let'?s|meet|please|pls|then|together|ok|with\\s+me|the)" + R);

	private static final Pattern COUNT = pattern("(?:\\d|(?:" + WORD + ")" + R + ")");
	/** Слова, с которыми о месте и отвечают. */
	private static final Pattern ANSWER = pattern(L + "(?:можно|можем|норм[а-я]*|я|мы|стою|стоим|буду|будем|сейчас|прямо|где|встретимся|у|на|в|самом|этом|месте|удобно|i|i'?m|we|can|at|is|fine|good|right)" + R);

	private PhantomMeetingModel()
	{
	}

	private static void number(int value, String... words)
	{
		for (String word : words)
		{
			NUMBERS.put(word, value);
		}
	}

	private static void week(DayOfWeek day, String words)
	{
		WEEK.put(pattern(L + "(?:(?:в|во|on|this)\\s+)?(?:" + words + ")" + R), day);
	}

	private static Pattern pattern(String regex)
	{
		return Pattern.compile(regex, Pattern.UNICODE_CHARACTER_CLASS);
	}

	// ---------- Фраза ----------

	private static String clean(String text, Collection<String> names)
	{
		String line = text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("(?<!\\d)(\\d{1,2})[.\\-](\\d{2})(?!\\d)", "$1:$2").replaceAll("(?<!\\d):|:(?!\\d)|[^\\p{L}\\d\\s:']", " ").replaceAll("\\s+", " ").strip();
		for (String name : names)
		{
			line = line.replaceAll(L + Pattern.quote(name.toLowerCase(Locale.ROOT).replace('ё', 'е')) + R, " ");
		}
		return line.replaceAll("\\s+", " ").strip();
	}

	private static int value(String word)
	{
		if (Character.isDigit(word.charAt(0)))
		{
			return Integer.parseInt(word);
		}
		return NUMBERS.getOrDefault(word, 2); // «пару»
	}

	private static char part(String word)
	{
		return word == null ? ' ' : switch (word.charAt(0))
		{
			case 'у', 'a' -> 'a';
			case 'н' -> 'n';
			default -> 'p';
		};
	}

	/** Разбор по кусочкам: найденное вырезается, остаток — место. */
	private static final class Line
	{
		String text;
		Matcher last;

		Line(String text)
		{
			this.text = text;
		}

		boolean take(Pattern pattern)
		{
			final Matcher matcher = pattern.matcher(text);
			if (!matcher.find())
			{
				return false;
			}
			cut(matcher);
			return true;
		}

		void cut(Matcher matcher)
		{
			last = matcher;
			text = (text.substring(0, matcher.start()) + " " + text.substring(matcher.end())).replaceAll("\\s+", " ").strip();
		}
	}

	/**
	 * @param names как зовут пешку: обращение к месту не относится
	 * @param today какой сейчас день
	 * @param answer ждём ответа на вопрос о часе или месте: «восемь» и «гиран» понятны и без предлога
	 */
	static Said parse(String text, Collection<String> names, LocalDate today, boolean answer)
	{
		final String whole = (text == null) || (text.length() > 200) ? "" : clean(text, names);
		final Line line = new Line(whole);

		LocalDate day = null;
		boolean weekday = false;
		int in = 0;
		int minute = -1;
		boolean exact = false;
		char part = ' ';
		// «Через два дня» раньше «двух дня»; «через час» раньше часа.
		if (line.take(IN_DAYS))
		{
			day = today.plusDays(value(line.last.group(1)));
		}
		else if (line.take(IN_WEEK))
		{
			day = today.plusDays(7);
		}
		else if (line.take(IN_HALF))
		{
			in = 30;
		}
		else if (line.take(IN_SESQUI))
		{
			in = 90;
		}
		else if (line.take(IN_MINUTES))
		{
			in = line.last.group(1) != null ? value(line.last.group(1)) : line.last.group(2) != null ? value(line.last.group(2)) : 1;
		}
		else if (line.take(IN_HOURS))
		{
			in = value(line.last.group(1)) * 60;
		}
		else if (line.take(IN_HOUR))
		{
			in = 60;
		}

		// «Хватит на сегодня» — не о дне встречи; «давай на сегодня в 20:00» и без него сегодня.
		line.take(FOR_TODAY);
		if (line.take(AFTER_TOMORROW))
		{
			day = today.plusDays(2);
		}
		else if (line.take(TOMORROW))
		{
			day = today.plusDays(1);
		}
		else if (line.take(TODAY))
		{
			day = today;
		}
		else if (line.take(TONIGHT))
		{
			day = today;
			part = 'p';
		}
		else
		{
			for (Map.Entry<Pattern, DayOfWeek> entry : WEEK.entrySet())
			{
				if (line.take(entry.getKey()))
				{
					day = today.with(TemporalAdjusters.nextOrSame(entry.getValue()));
					weekday = true;
					break;
				}
			}
		}

		if (in == 0)
		{
			if (line.take(HALF))
			{
				minute = ((java.util.Arrays.asList(ORDINALS).indexOf(line.last.group(1))) * 60) + 30;
				// «Пол первого» — половина первого часа: 12:30.
				minute = minute < 60 ? 750 : minute;
				part = line.last.group(2) != null ? part(line.last.group(2)) : part;
			}
			else if (line.take(NOON))
			{
				minute = 720;
				exact = true;
			}
			else if (line.take(MIDNIGHT))
			{
				minute = 0;
				part = 'n';
			}
			else
			{
				final boolean moved = MOVES.matcher(whole).find();
				Matcher found = clock(CLOCK, line.text, answer, day != null, moved);
				if (found == null)
				{
					found = clock(SPOKEN, line.text, answer, day != null, moved);
				}
				if (found != null)
				{
					final String said = found.group(2);
					final int hour = value(said) % 24;
					final String minutes = found.group(3);
					minute = (hour * 60) + (minutes == null ? 0 : Character.isDigit(minutes.charAt(0)) ? Integer.parseInt(minutes) : switch (minutes)
					{
						case "тридцать", "thirty" -> 30;
						case "пятнадцать", "fifteen" -> 15;
						case "сорок" -> 40;
						case "двадцать" -> 20;
						case "десять" -> 10;
						default -> 45;
					});
					part = found.group(5) != null ? part(found.group(5)) : part;
					exact = (hour > 12) || (hour == 0) || said.startsWith("0");
					// «В 24:00» и «в 00:30» — ночь после названного дня.
					part = hour == 0 ? 'n' : part;
					line.cut(found);
				}
			}
		}
		if (line.take(MORNING))
		{
			part = 'a';
		}
		else if (line.take(EVENING))
		{
			part = 'p';
		}
		else if (line.take(NIGHT))
		{
			part = 'n';
		}

		final boolean meets = STRONG.matcher(whole).find() && !NEVER.matcher(whole).find();
		// «Увидимся», «встреча» сами по себе ещё не приглашение.
		final boolean strong = meets && STRONG.matcher(GOODBYE.matcher(whole).replaceAll(" ")).find();
		final String place = place(line.text, answer);
		final boolean bare = (place != null) && (place.startsWith("@") ? !place.startsWith(TOWN) && !clear(line.text) : !NAMED.matcher(line.text).find() || (whole.split(" ").length > 3));
		final boolean moves = meets || MENDS.matcher(whole).find();
		final boolean mends = moves || WEAK.matcher(whole).find() || (whole.split(" ").length <= 3);
		return new Said(strong, meets, WEAK.matcher(whole).find() || ((day != null) && !today.equals(day) && WEAK_DAY.matcher(whole).find()), ASKS.matcher(whole).find(), NOPE.matcher(whole).matches(), DROPS.matcher(whole).matches(), QUITS.matcher(whole).matches(), DELAYS.matcher(whole).find(), delay(whole), COMES.matcher(whole).find(), mends, moves, RESET.matcher(whole).find(), day, today.equals(day), weekday, minute, exact, part, in, place, bare);
	}

	/** «Давай тут» — ответ о месте, а «проведи тут» — нет: кроме места не сказано ничего. */
	private static boolean clear(String line)
	{
		String rest = line;
		for (Pattern pattern : new Pattern[] { PLACE_GATE, PLACE_YOURS, PLACE_HERE, PLACE_ANY, FILLER, ANSWER })
		{
			rest = pattern.matcher(rest).replaceAll(" ");
		}
		return rest.isBlank();
	}

	/** «Опоздаю на полчаса»: на сколько минут; 0 — не сказал. */
	private static int delay(String line)
	{
		if (DELAY_HALF.matcher(line).find())
		{
			return 30;
		}
		if (DELAY_SESQUI.matcher(line).find())
		{
			return 90;
		}
		Matcher matcher = DELAY_MINUTES.matcher(line);
		if (matcher.find())
		{
			return value(matcher.group(1));
		}
		if (DELAY_HOUR.matcher(line).find())
		{
			return 60;
		}
		matcher = DELAY_HOURS.matcher(line);
		// «В 9 часов» — время, «на 2 часа» — насколько.
		return matcher.find() ? value(matcher.group(1) != null ? matcher.group(1) : matcher.group(2)) * 60 : 0;
	}

	/**
	 * Час: с предлогом, словом «часов», минутами или частью суток; одно голое число — только в ответ на вопрос. Последний из названных: «не в восемь, а в девять».
	 * @param dayed назван день: тогда после часа может стоять что угодно
	 * @param moved сказано о встрече или переносе: тоже что угодно, и «на 9 часов» — время
	 */
	private static Matcher clock(Pattern pattern, String text, boolean answer, boolean dayed, boolean moved)
	{
		Matcher found = null;
		final Matcher matcher = pattern.matcher(text);
		int from = 0;
		while (matcher.find(from))
		{
			from = matcher.end();
			final boolean digits = Character.isDigit(matcher.group(2).charAt(0));
			// «Час» сам по себе — число, только если дальше «дня» или «ночи».
			final boolean marked = (matcher.group(1) != null) || (matcher.group(5) != null) || ((matcher.group(4) != null) && !matcher.group(2).startsWith("час")) || (digits && (matcher.group(3) != null));
			final boolean sane = !digits || ((Integer.parseInt(matcher.group(2)) <= 24) && ((matcher.group(3) == null) || (Integer.parseInt(matcher.group(3)) < 60)));
			final boolean plain = (matcher.group(3) == null) && (matcher.group(4) == null) && (matcher.group(5) == null);
			// «На 2 часа» бывает и переносом на два часа, и в два: такое решают мозги.
			final boolean late = (moved || (answer && REPLY_ON.matcher(text).lookingAt())) && (matcher.group(4) != null) && matcher.group(4).strip().equals("часов");
			final boolean span = (matcher.group(5) == null) && ((matcher.group(4) != null) || matcher.group(2).startsWith("час")) && (matcher.group(1) != null) && SPAN.matcher(matcher.group(1)).matches() && !late;
			if (span || (plain && !dayed && !moved && !NEXT.matcher(text.substring(matcher.end())).find()))
			{
				continue;
			}
			if (sane && (marked || (answer && matcher.group(2).length() < 12)))
			{
				found = pattern.matcher(text);
				found.find(matcher.start());
			}
		}
		return found;
	}

	/** @return место или {@code null} — не названо */
	private static String place(String line, boolean answer)
	{
		final String town = town(line, answer);
		if (town != null)
		{
			return TOWN + town;
		}
		if (PLACE_GATE.matcher(line).find())
		{
			return GATE;
		}
		if (PLACE_YOURS.matcher(line).find())
		{
			return YOURS;
		}
		if (PLACE_HERE.matcher(line).find())
		{
			return HERE;
		}
		if (answer && PLACE_ANY.matcher(line).find())
		{
			return ANY;
		}
		final String rest = line.replaceAll("\\s+", " ").strip();
		final Matcher named = NAMED.matcher(rest);
		if (named.find())
		{
			return name(named.group(1));
		}
		return answer ? name(rest) : null;
	}

	private static String name(String text)
	{
		final String name = FILLER.matcher(text).replaceAll(" ").replaceAll("[:']", " ").replaceAll("\\s+", " ").strip();
		// «В 3 руки», «в одну цель» — сколько, а не где.
		return (name.length() < 2) || (name.length() > 40) || COUNT.matcher(name).lookingAt() ? null : name;
	}

	private static String town(String line, boolean answer)
	{
		final String known = PhantomErrandModel.town(line);
		if (known != null)
		{
			return known;
		}
		for (Map.Entry<String, String> entry : VILLAGES.entrySet())
		{
			if (pattern(L + "(?:" + (answer ? "" : "(?:у|возле|около|в|во|на|к|at|in|near)\\s+") + "(?:" + entry.getKey() + "))" + R).matcher(line).find())
			{
				return entry.getValue();
			}
		}
		return null;
	}

	// ---------- Уговор качаться вместе ----------

	private static final String GROW = "(?:кача[а-я]*|прокачива[а-я]*|раст[иу]|расти|экспи[а-я]*|вперед|уровн[а-я]*|лвл[а-я]*|level(?:ing|ling)?|xp|exp|ahead|outlevel)";
	private static final Pattern PACT_FREE = pattern(L + "(?:(?:можешь|больше|уже)\\s+(?:меня\\s+)?не\\s+(?:жди|ждать|жда[а-я]*|тормоз[а-я]*)|не\\s+жди\\s+(?:меня\\s+)?больше|качайся\\s+(?:как\\s+хочешь|(?:дальше\\s+)?сам[а]?|спокойно|без\\s+меня|как\\s+обычно)|(?:you\\s+)?don'?t\\s+(?:have\\s+to\\s+)?wait\\s+for\\s+me(?:\\s+(?:anymore|any\\s+more))?|level\\s+without\\s+me)" + R);
	private static final Pattern PACT_PAUSE = pattern(L + "(?:не\\s+" + GROW + "\\s+(?:пока\\s+)?без\\s+меня|без\\s+меня\\s+не\\s+" + GROW + "|(?:подожди|жди|дождись)\\s+меня\\s+(?:по\\s+(?:уровн[а-я]*|лвл[а-я]*)|с\\s+(?:качем|прокачкой))|don'?t\\s+(?:level|xp|exp)(?:\\s+up)?\\s+without\\s+me|wait\\s+for\\s+me\\s+(?:to\\s+level|with\\s+leveling))" + R);
	private static final Pattern PACT_SLOW = pattern(L + "(?:(?:кача[а-я]*|расти|прокачива[а-я]*)\\s+(?:без\\s+меня\\s+)?(?:по)?медленн[а-я]*|не\\s+(?:спеши|торопись)\\s+(?:с\\s+(?:качем|прокачкой|уровнями)|качаться|расти)|не\\s+так\\s+быстро\\s+кача[а-я]*|level\\s+slower|slow\\s+down\\s+(?:your\\s+)?leveling)" + R);
	private static final Pattern PACT_GAP = pattern(L + "(?:не\\s+(?:отрывайся|убегай|обгоняй|уходи)\\s+(?:от\\s+меня\\s+|меня\\s+)?(?:сильно\\s+|далеко\\s+)?(?:по\\s+(?:уровн[а-я]*|лвл[а-я]*)|вперед)|не\\s+обгоняй\\s+меня|don'?t\\s+(?:outlevel\\s+me|get\\s+(?:too\\s+)?(?:far\\s+)?ahead(?:\\s+of\\s+me)?))" + R);
	private static final Pattern PACT_ASK = pattern(L + "(?:(?:давай|будем|хочу)\\s+(?:с\\s+тобой\\s+)?(?:всегда\\s+|теперь\\s+|дальше\\s+|и\\s+дальше\\s+)(?:кача[а-я]*|расти|качаться)\\s+(?:только\\s+)?вместе|(?:давай|будем)\\s+(?:кача[а-я]*|расти)\\s+(?:наравне|в\\s+одном\\s+темпе|только\\s+вместе|уровень\\s+в\\s+уровень)|держаться\\s+одного\\s+уровня|let'?s\\s+(?:always\\s+level\\s+together|keep\\s+the\\s+same\\s+level|level\\s+at\\s+the\\s+same\\s+pace))" + R);
	private static final Pattern AGAIN = pattern(L + "(?:(?:давай|надо|хочу)\\s+(?:как\\s*нибудь\\s+)?(?:еще|снова|опять|повтор[а-я]*)(?:\\s+(?:как\\s*нибудь|раз|разок|потом))*(?:\\s+(?:сходим|покачаемся|сходить|покачаться|соберемся|вместе))+|(?:сходим|покачаемся|соберемся)\\s+(?:как\\s*нибудь\\s+)?(?:еще|снова)(?:\\s+(?:как\\s*нибудь|раз|разок|потом))*|let'?s\\s+(?:party|team\\s+up|play|do\\s+(?:this|it))\\s+again)" + R);
	private static final Pattern ANSWER_PAUSE = pattern(L + "(?:совсем|жди|не\\s+кача[а-я]*|wait|not\\s+at\\s+all|stop)" + R);
	private static final Pattern ANSWER_SLOW = pattern(L + "(?:(?:по)?медленн[а-я]*|slow(?:er|ly)?)" + R);
	private static final Pattern ANSWER_GAP = pattern(L + "(?:не\\s+убега[а-я]*|не\\s+отрыва[а-я]*|далеко|просто|последнее|третье|far|close)" + R);

	/**
	 * Уговор без часа: ждать друга ({@link PhantomPact}) или сходить ещё ({@link PhantomPromises}).
	 * @param answer пешка спросила, как именно ждать
	 * @return {@code pause}, {@code slow}, {@code gap}, {@code free} — больше не ждать, {@code ask} — уточнить, {@code again} — сходить ещё; {@code null} — не о том
	 */
	static String pact(String text, Collection<String> names, boolean answer)
	{
		if ((text == null) || (text.length() > 200))
		{
			return null;
		}
		final String line = clean(text, names);
		// Сперва «не качайся без меня»: внутри него есть и «качайся без меня».
		if (PACT_PAUSE.matcher(line).find())
		{
			return "pause";
		}
		if (PACT_FREE.matcher(line).find())
		{
			return "free";
		}
		if (PACT_SLOW.matcher(line).find())
		{
			return "slow";
		}
		if (PACT_GAP.matcher(line).find())
		{
			return "gap";
		}
		if (PACT_ASK.matcher(line).find())
		{
			return "ask";
		}
		if (answer && (line.length() <= 60))
		{
			return ANSWER_SLOW.matcher(line).find() ? "slow" : ANSWER_GAP.matcher(line).find() ? "gap" : ANSWER_PAUSE.matcher(line).find() ? "pause" : null;
		}
		return AGAIN.matcher(line).find() ? "again" : null;
	}

	// ---------- Час ----------

	/**
	 * @return когда встреча, мс Unix; 0 — час ещё не назван, {@link #PAST} — прошёл, {@link #FAR} — слишком далеко
	 */
	static long resolve(Draft draft, ZonedDateTime now)
	{
		final long nowMs = now.toInstant().toEpochMilli();
		if (draft.at > 0)
		{
			return (draft.at - nowMs) > (FAR_DAYS * 86400000L) ? FAR : draft.at;
		}
		if (draft.minute < 0)
		{
			return 0;
		}

		final int minute = draft.minute;
		// «В восемь» без утра и вечера — оба варианта, вечер привычнее.
		final int[] options = draft.exact ? new int[] { minute } : switch (draft.part)
		{
			case 'a' -> new int[] { minute >= 720 ? minute - 720 : minute };
			case 'p' -> new int[] { minute < 720 ? minute + 720 : minute };
			// «11 ночи» — вечер того же дня, «2 ночи» — уже под утро.
			case 'n' -> new int[] { minute >= 720 ? minute - 720 : minute >= 480 ? minute + 720 : minute };
			default -> new int[] { minute, minute + 720 };
		};
		final LocalDate today = now.toLocalDate();
		// «В пятницу в полночь» — ночь после пятницы, как и «сегодня в полночь».
		final boolean midnight = (draft.part == 'n') && (options[0] < 60);
		final LocalDate day = draft.day == null ? today : midnight && !draft.day.equals(today) ? draft.day.plusDays(1) : draft.day;
		if (day.equals(today))
		{
			for (int option : options)
			{
				final long at = at(today, option, now);
				if (at > (nowMs + 30000))
				{
					return at;
				}
			}
			if ((draft.day != null) && !draft.weekday && (draft.part != 'n'))
			{
				return PAST;
			}
		}
		// «В 11» — утро, остальное — вечер; «в 12» — полдень.
		final int usual = options[(options.length > 1) && (minute < 660) ? 1 : 0];
		final LocalDate next = !day.equals(today) ? day : today.plusDays(draft.weekday && (draft.part != 'n') ? 7 : 1);
		final long at = at(next, usual, now);
		return at <= nowMs ? PAST : (at - nowMs) > (FAR_DAYS * 86400000L) ? FAR : at;
	}

	private static long at(LocalDate day, int minute, ZonedDateTime now)
	{
		return LocalDateTime.of(day, java.time.LocalTime.MIDNIGHT).plusMinutes(minute).atZone(now.getZone()).toInstant().toEpochMilli();
	}

	/** «Завтра в 20:00», «в пятницу в 21:30»: час вслух всегда в 24-часовом виде, чтобы ошибку было слышно. */
	static String when(long at, ZonedDateTime now, boolean en)
	{
		final ZonedDateTime date = java.time.Instant.ofEpochMilli(at).atZone(now.getZone());
		final long days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), date.toLocalDate());
		final String hour = String.format(Locale.ROOT, "%02d:%02d", date.getHour(), date.getMinute());
		final String day;
		if ((days >= -1) && (days <= 2))
		{
			day = (en ? new String[] { "yesterday", "today", "tomorrow", "the day after tomorrow" } : new String[] { "вчера", "сегодня", "завтра", "послезавтра" })[(int) days + 1];
		}
		else if ((days > 0) && (days < 7))
		{
			day = (en ? new String[] { "on Monday", "on Tuesday", "on Wednesday", "on Thursday", "on Friday", "on Saturday", "on Sunday" } : new String[] { "в понедельник", "во вторник", "в среду", "в четверг", "в пятницу", "в субботу", "в воскресенье" })[date.getDayOfWeek().getValue() - 1];
		}
		else
		{
			day = String.format(Locale.ROOT, "%02d.%02d", date.getDayOfMonth(), date.getMonthValue());
		}
		return day + (en ? " at " : " в ") + hour;
	}

	// ---------- Ход встречи ----------

	/** Пора быть в игре: расписание, перерывы и чужие зовы ждут. */
	static boolean due(Meeting meeting, long now, long wait)
	{
		return meeting.open() && (now >= (meeting.at - ONLINE)) && (now <= (meeting.end(wait) + STAY));
	}

	/** Встреча придётся на этот промежуток: на долгое дело ({@link PhantomCaravan}) пешку не берут. */
	static boolean during(Meeting meeting, long from, long to, long wait)
	{
		return meeting.open() && ((meeting.at - LEAVE) <= to) && (from <= (meeting.end(wait) + STAY));
	}

	/** Пора идти к месту или стоять там. */
	static boolean goes(Meeting meeting, long now, long wait)
	{
		return meeting.open() && (now >= (meeting.at - LEAVE)) && ((meeting.state == State.TOGETHER) || (now <= meeting.end(wait)));
	}

	/**
	 * Что изменилось. Состояние меняет сама; запись, речь и память — на {@link PhantomMeetings}. Действие говорят один раз.
	 * @param wait сколько пешка ждёт опоздавшего, мс
	 */
	static Act step(Meeting m, long now, Facts facts, long wait)
	{
		if (facts.player() && (now >= (m.at - 300000)) && (now <= m.end(wait)))
		{
			m.seen = true;
		}
		switch (m.state)
		{
			case OPEN:
			{
				if ((now > m.end(wait)) && m.warned)
				{
					return Act.FORGET;
				}
				if (now > m.end(wait))
				{
					// Мир спал — ничья вина. Пришёл бы друг, а пешки нет — извиниться; не было его в игре — не пришёл он.
					if (m.down || m.seen)
					{
						m.state = State.SORRY;
						return Act.NONE;
					}
					if (facts.busy() || m.late)
					{
						return Act.FORGET;
					}
					m.state = State.MISSED;
					return Act.NONE;
				}
				// До часа — ещё нет: «встретимся через пять минут» говорят и тому, с кем сейчас в пати.
				if (facts.party() && (now >= m.at))
				{
					return Act.PARTY;
				}
				if (!m.reminded && (now >= (m.at - REMIND)) && (now < m.at) && facts.hunter() && facts.player())
				{
					m.reminded = true;
					if ((m.at - m.made) > FRESH)
					{
						return Act.REMIND;
					}
				}
				if (!m.late && facts.busy() && !facts.party() && (now >= (m.at - LATE)) && facts.hunter() && facts.player())
				{
					m.late = true;
					return Act.LATE;
				}
				return Act.NONE;
			}
			case HERE:
			{
				if (facts.party())
				{
					return Act.PARTY;
				}
				if (facts.near())
				{
					m.state = State.TOGETHER;
					m.met = now;
					return Act.MEET;
				}
				if (facts.busy())
				{
					// Увели с места или убили: предупредит и вернётся, а не вернётся — виновата сама.
					m.state = State.OPEN;
					m.left = now;
					return Act.NONE;
				}
				if ((now > m.end(wait)) && m.warned)
				{
					return Act.FORGET;
				}
				if (now > m.end(wait))
				{
					m.state = m.seen && (m.arrived > (m.at + EXCUSED)) ? State.SORRY : State.MISSED;
				}
				return Act.NONE;
			}
			case TOGETHER:
			{
				return facts.party() ? Act.FORGET : (now > (m.met + STAY)) || !facts.player() ? Act.PART : Act.NONE;
			}
			default:
			{
				if (now > (m.at + FORGET))
				{
					return Act.FORGET;
				}
				return !facts.hunter() || !facts.player() || facts.busy() ? Act.NONE : m.state == State.MISSED ? Act.TELL_MISSED : Act.TELL_SORRY;
			}
		}
	}

	/** После простоя сервера или ключа: что было посреди дела, начинается заново, а прошедшее ни на ком не висит. @return {@code false} — помнить нечего */
	static boolean resume(Meeting m, long now, long wait)
	{
		if (m.state == State.TOGETHER)
		{
			return false;
		}
		if (m.open())
		{
			m.down = now > m.end(wait);
			m.state = m.down ? State.SORRY : State.OPEN;
			m.arrived = 0;
		}
		return true;
	}

	// ---------- Хранение ----------

	/** «игрок:имя:час:уговор:x:y:z:состояние:флаги:место»; место последним, в нём бывает двоеточие. */
	static String encode(Meeting m)
	{
		return m.player + ":" + m.name + ":" + m.at + ":" + m.made + ":" + m.x + ":" + m.y + ":" + m.z + ":" + m.state.code + ":" + ((m.reminded ? 1 : 0) + (m.late ? 2 : 0) + (m.down ? 4 : 0) + (m.seen ? 8 : 0) + (m.warned ? 16 : 0) + ((int) (m.extra / 60000) << 5)) + ":" + m.place;
	}

	/** @return {@code null} — запись кривая */
	static Meeting decode(String text)
	{
		final String[] parts = text == null ? new String[0] : text.split(":", 10);
		if (parts.length != 10)
		{
			return null;
		}
		try
		{
			final Meeting m = new Meeting(Integer.parseInt(parts[0]), parts[1], Long.parseLong(parts[2]), Long.parseLong(parts[3]), Integer.parseInt(parts[4]), Integer.parseInt(parts[5]), Integer.parseInt(parts[6]), parts[9]);
			final State state = State.of(parts[7]);
			final int flags = Integer.parseInt(parts[8]);
			if ((state == null) || (m.player <= 0) || (m.at <= 0) || m.name.isEmpty())
			{
				return null;
			}
			m.state = state;
			m.reminded = (flags & 1) != 0;
			m.late = (flags & 2) != 0;
			m.down = (flags & 4) != 0;
			m.seen = (flags & 8) != 0;
			m.warned = (flags & 16) != 0;
			m.extra = (flags >> 5) * 60000L;
			return m;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
