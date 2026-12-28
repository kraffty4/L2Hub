// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.regex.Pattern;

/**
 * L2Hub: календарь новогодней ночи и узнавание поздравления — без мира, для {@link PhantomNewYear} и тестов.
 */
final class PhantomNewYearModel
{
	enum Stage
	{
		NONE,
		/** Весь день 31 декабря: забегают к живому по двое-трое, поздравляют с наступающим и зовут на вечер. */
		DAY,
		/** Последняя четверть часа года: сходятся толпой. */
		GATHER,
		/** Полночь: залп, поздравления, танцы, салюты. */
		MIDNIGHT,
		/** Стоят ещё немного и расходятся. */
		AFTER
	}
	
	static final int GATHER_MINUTES = 15;
	static final int MIDNIGHT_MINUTES = 2;
	static final int AFTER_MINUTES = 20;
	/** Столько последних секунд года считают вслух. */
	static final int COUNT = 10;
	
	private static final Pattern WISH = Pattern.compile("\\bнов\\w*\\s+год\\w*|\\bс\\s+(?:наступающ|наступивш)\\w*|\\bс\\s+нг\\b|\\bhappy\\s+new\\s+year\\b|\\bhny\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	/** Поздравление, а не вопрос со словами «новый год». */
	private static final Pattern GREET = Pattern.compile("(?<!\\p{L})(?:со?\\s+(?:нов|наступ|нг(?!\\p{L}))|happy|hny)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern ASK = Pattern.compile("(?<!\\p{L})(?:где|куда|когда|во\\s+сколько|в\\s+котором|where|when|what\\s+time)(?!\\p{L})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern WHEN = Pattern.compile("(?<!\\p{L})(?:когда|во\\s+сколько|в\\s+котором|when|what\\s+time)(?!\\p{L})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern ABOUT = Pattern.compile("(?<!\\p{L})(?:собира(?:емся|етесь|ются)|общий\\s+сбор|встреча(?:ем|ете|ть)(?!\\p{L})|отмеча|праздну|полноч|нов\\p{L}*\\s+год|нг(?!\\p{L})|new\\s+year|midnight)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern FIREWORK = Pattern.compile("(?<!\\p{L})(?:салют|залп|fireworks?)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	/** Дела, а не праздник: «когда сбор на рб», «где салют купить». */
	private static final Pattern BUSINESS = Pattern.compile("(?<!\\p{L})(?:куп|прода|взять|рб|рейд|пати|рес|мат(?:ы|ов)?(?!\\p{L})|кач|фарм|спот|осад|buy|sell|raid|party|farm|siege)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	
	private PhantomNewYearModel()
	{
	}

	/** @return что сейчас по календарю */
	static Stage stage(ZonedDateTime at)
	{
		if ((at.getMonthValue() == 12) && (at.getDayOfMonth() == 31))
		{
			return (at.getHour() == 23) && (at.getMinute() >= (60 - GATHER_MINUTES)) ? Stage.GATHER : Stage.DAY;
		}
		if ((at.getMonthValue() != 1) || (at.getDayOfMonth() != 1) || (at.getHour() != 0))
		{
			return Stage.NONE;
		}
		return at.getMinute() < MIDNIGHT_MINUTES ? Stage.MIDNIGHT : at.getMinute() < AFTER_MINUTES ? Stage.AFTER : Stage.NONE;
	}

	/** @return сколько миллисекунд осталось до Нового года; {@code -1} — сегодня не 31 декабря */
	static long untilMidnight(ZonedDateTime at)
	{
		return (at.getMonthValue() == 12) && (at.getDayOfMonth() == 31) ? Duration.between(at, at.toLocalDate().plusDays(1).atStartOfDay(at.getZone())).toMillis() : -1;
	}
	
	/** @return первая неделя января: перенесённому на праздник ещё предлагают вернуться */
	static boolean back(ZonedDateTime at)
	{
		return (at.getMonthValue() == 1) && (at.getDayOfMonth() <= 7);
	}
	
	/** @return спрашивают про сбор: где, когда или во сколько встречаем */
	static boolean asks(String text)
	{
		return !BUSINESS.matcher(text).find() && ((ASK.matcher(text).find() && ABOUT.matcher(text).find()) || (WHEN.matcher(text).find() && FIREWORK.matcher(text).find()));
	}
	
	/** @return дни, когда поздравление уместно: с 25 декабря по 7 января */
	static boolean season(ZonedDateTime at)
	{
		return ((at.getMonthValue() == 12) && (at.getDayOfMonth() >= 25)) || ((at.getMonthValue() == 1) && (at.getDayOfMonth() <= 7));
	}

	/** @return это поздравление с Новым годом, по-русски или по-английски */
	static boolean wish(String text)
	{
		return WISH.matcher(text).find() && (!text.contains("?") || GREET.matcher(text).find());
	}
}
