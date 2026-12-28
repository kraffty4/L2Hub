// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.regex.Pattern;

/**
 * Осада не выдёргивает пешку из пати живого (ключ {@code HunterSiegeAskLeave}, раздел 4.234): предупреждает, отпрашивается и уходит после боя. Правила без мира, обвязка — {@link PhantomSiege}.
 */
final class PhantomSiegeLeave
{
	/** За столько до осады пешка предупреждает. */
	static final long NOTICE = 600000;
	/** Сказала — уходит не сразу: живому надо прочитать и ответить. */
	static final long GRACE = 20000;
	/** Мобы идут один за другим, и передышки может не быть: дольше не ждёт. Босса добивает, сколько бы ни вышло. */
	static final long PATIENCE = 300000;

	private static final Pattern STAY = Pattern.compile("(останься|остань(?:ся)? с|не уходи|не бросай|нужен тут|нужна тут|\\bstay\\b|don'?t go|don'?t leave)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	enum Step
	{
		/** Живых в пати нет: на осаду как обычно. */
		FREE,
		/** Остаётся в пати. */
		STAY,
		/** Сказать, что пора. */
		ASK,
		/** Сказал и ждёт. */
		WAIT,
		/** Уходит. */
		GO
	}

	/**
	 * @param living в пати живой
	 * @param sameSide живой на той же осаде за ту же сторону: они и так вместе
	 * @param allowed живой попросил остаться, и пешка согласилась
	 * @param asked сколько прошло с её слов, мс; меньше нуля — ещё не говорила
	 * @param fight пати дерётся или в ней лежачий
	 * @param boss пати бьёт босса
	 */
	record View(boolean living, boolean sameSide, boolean allowed, long asked, boolean fight, boolean boss)
	{
	}

	private PhantomSiegeLeave()
	{
	}

	static Step step(View view)
	{
		if (!view.living())
		{
			return Step.FREE;
		}
		if (view.sameSide() || view.allowed())
		{
			return Step.STAY;
		}
		if (view.asked() < 0)
		{
			return Step.ASK;
		}
		return view.boss() || (view.asked() < GRACE) || (view.fight() && (view.asked() < PATIENCE)) ? Step.WAIT : Step.GO;
	}

	/** Осада скоро, и о ней пора сказать. */
	static boolean soon(long left)
	{
		return (left > 0) && (left <= NOTICE);
	}

	/** Живой просит остаться. */
	static boolean asksToStay(String text)
	{
		return (text != null) && STAY.matcher(text).find();
	}
}
