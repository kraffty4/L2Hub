// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * L2Hub: правила уговора «качаемся вместе» ({@link PhantomPact}, docs/PHANTOMS.md, раздел 4.186). Без сервера: проверяется отдельно.
 * Вместе с другом опыт идёт целиком. Врозь — по уговору, но отыграть потерянное на смертях можно всегда: до отметки {@code mark}, выше которой охотник ещё не поднимался.
 */
final class PhantomPactModel
{
	enum Mode
	{
		/** Врозь опыт стоит. */
		PAUSE("pause"),
		/** Врозь идёт доля опыта. */
		SLOW("slow"),
		/** Врозь идёт целиком, но не дальше стольких уровней впереди друга. */
		GAP("gap");

		final String code;

		Mode(String code)
		{
			this.code = code;
		}

		static Mode of(String code)
		{
			for (Mode mode : values())
			{
				if (mode.code.equals(code))
				{
					return mode;
				}
			}
			return null;
		}
	}

	/**
	 * @param player друг (objectId)
	 * @param name его имя
	 * @param mode что делать врозь
	 * @param mark самый большой опыт, до которого охотник уже доходил
	 * @param level последний известный уровень друга: он может быть не в сети
	 * @param since когда договорились, секунды Unix
	 */
	record Pact(int player, String name, Mode mode, long mark, int level, long since)
	{
		Pact withMark(long value)
		{
			return value > mark ? new Pact(player, name, mode, value, level, since) : this;
		}

		Pact withLevel(int value)
		{
			return (value > 0) && (value != level) ? new Pact(player, name, mode, mark, value, since) : this;
		}
	}

	private PhantomPactModel()
	{
	}

	/**
	 * Сколько из начисленного опыта охотник получит врозь с другом.
	 * @param mode что делать врозь
	 * @param exp сколько опыта сейчас
	 * @param amount сколько начисляют
	 * @param mark самый большой опыт, до которого он уже доходил
	 * @param limit выше этого опыта уходить нельзя ({@link Mode#GAP})
	 * @param share доля опыта, % ({@link Mode#SLOW})
	 * @return от 0 до {@code amount}; потеря опыта проходит как есть
	 */
	static long allow(Mode mode, long exp, long amount, long mark, long limit, int share)
	{
		if (amount <= 0)
		{
			return amount;
		}
		final long back = Math.max(0, Math.min(amount, mark - exp));
		final long rest = amount - back;
		return back + switch (mode)
		{
			case PAUSE -> 0;
			case SLOW -> (long) ((rest * (double) share) / 100);
			case GAP -> Math.max(0, Math.min(rest, limit - (exp + back)));
		};
	}

	static String encode(Pact pact)
	{
		return pact.player() + ":" + pact.name() + ":" + pact.mode().code + ":" + pact.mark() + ":" + pact.level() + ":" + pact.since();
	}

	/**
	 * @return уговор или {@code null}, если запись кривая
	 */
	static Pact decode(String text)
	{
		final String[] row = text == null ? new String[0] : text.split(":", -1);
		if (row.length != 6)
		{
			return null;
		}
		try
		{
			final Pact pact = new Pact(Integer.parseInt(row[0]), row[1], Mode.of(row[2]), Long.parseLong(row[3]), Integer.parseInt(row[4]), Long.parseLong(row[5]));
			return (pact.player() > 0) && !pact.name().isBlank() && (pact.mode() != null) && (pact.mark() >= 0) && (pact.level() > 0) && (pact.since() > 0) ? pact : null;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
