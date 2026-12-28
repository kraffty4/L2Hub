// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * HunterGuildTrial, High Five (§4.164). Начало Q216 до поручения Алтрана.
 * Сохранённый шаг запрещает повтор расхода. Продвижение подтверждают только состояние квеста и предметы Mobius.
 */
final class PhantomGuildTrial
{
	static final int FEE = 2000;
	static final long RETRY = 120000;
	static final String VARIABLE = "L2HubGuildTrialV1";

	enum Step
	{
		START, PAYING, HUNT, DELIVERY, EXCHANGING, DONE
	}

	enum Pause
	{
		NONE, MONEY, BUSY, SCRIPT, PATH, CHECK
	}

	record Goal(Step step, Pause pause, long retry)
	{
		String encode()
		{
			return step + ";" + pause + ";" + retry;
		}

		Goal waitFor(Pause reason, long now)
		{
			return new Goal(step, reason, ((reason == Pause.SCRIPT) || (reason == Pause.PATH)) ? now + RETRY : 0);
		}
	}

	private PhantomGuildTrial()
	{
	}

	static Goal read(String saved)
	{
		if (saved.isEmpty())
		{
			return new Goal(Step.START, Pause.NONE, 0);
		}
		final String[] fields = saved.split(";", -1);
		if (fields.length == 3)
		{
			try
			{
				return new Goal(Step.valueOf(fields[0]), Pause.valueOf(fields[1]), Long.parseLong(fields[2]));
			}
			catch (IllegalArgumentException e)
			{
				// Неизвестный шаг нельзя принимать за разрешение снова оплатить квест.
			}
		}
		return new Goal(Step.PAYING, Pause.CHECK, 0);
	}

	/** Повторно сверяем условия даже после сохранённого решения. Потерянную ягоду можно добыть вновь. */
	static Goal next(Goal old, long now, boolean busy, boolean script, boolean started, boolean completed, boolean letter, boolean berry, boolean instructions, long adena)
	{
		if (busy)
		{
			return old.waitFor(Pause.BUSY, now);
		}
		if ((old.retry > now) && ((old.retry - now) <= RETRY))
		{
			return old;
		}
		if (!script)
		{
			return old.waitFor(Pause.SCRIPT, now);
		}
		if (completed || (started && instructions))
		{
			return new Goal(Step.DONE, Pause.NONE, 0);
		}
		if ((old.step == Step.EXCHANGING) || (old.step == Step.DONE) || instructions)
		{
			return old.waitFor(Pause.CHECK, now);
		}
		if (started && letter)
		{
			return new Goal(berry ? Step.DELIVERY : Step.HUNT, Pause.NONE, 0);
		}
		if (started || letter || berry || (old.step != Step.START))
		{
			return old.waitFor(Pause.CHECK, now);
		}
		return new Goal(Step.START, adena < FEE ? Pause.MONEY : Pause.NONE, 0);
	}
}
