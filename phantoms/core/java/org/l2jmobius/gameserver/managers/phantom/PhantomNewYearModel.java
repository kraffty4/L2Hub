package org.l2jmobius.gameserver.managers.phantom;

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
		/** Последние минуты 31 декабря: сходятся и болтают. */
		EVE,
		/** Полночь: поздравления, танцы, салют. */
		MIDNIGHT,
		/** Стоят ещё немного и расходятся. */
		AFTER
	}

	static final int EVE_MINUTES = 10;
	static final int MIDNIGHT_MINUTES = 2;
	static final int AFTER_MINUTES = 20;
	private static final Pattern WISH = Pattern.compile("\\bнов\\w*\\s+год\\w*|\\bс\\s+(?:наступающ|наступивш)\\w*|\\bс\\s+нг\\b|\\bhappy\\s+new\\s+year\\b|\\bhny\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

	private PhantomNewYearModel()
	{
	}

	/** @return что сейчас по календарю */
	static Stage stage(ZonedDateTime at)
	{
		if ((at.getMonthValue() == 12) && (at.getDayOfMonth() == 31))
		{
			return (at.getHour() == 23) && (at.getMinute() >= (60 - EVE_MINUTES)) ? Stage.EVE : Stage.NONE;
		}
		if ((at.getMonthValue() != 1) || (at.getDayOfMonth() != 1) || (at.getHour() != 0))
		{
			return Stage.NONE;
		}
		return at.getMinute() < MIDNIGHT_MINUTES ? Stage.MIDNIGHT : at.getMinute() < AFTER_MINUTES ? Stage.AFTER : Stage.NONE;
	}

	/** @return дни, когда поздравление уместно: с 25 декабря по 7 января */
	static boolean season(ZonedDateTime at)
	{
		return ((at.getMonthValue() == 12) && (at.getDayOfMonth() >= 25)) || ((at.getMonthValue() == 1) && (at.getDayOfMonth() <= 7));
	}

	/** @return это поздравление с Новым годом, по-русски или по-английски */
	static boolean wish(String text)
	{
		return WISH.matcher(text).find();
	}
}
