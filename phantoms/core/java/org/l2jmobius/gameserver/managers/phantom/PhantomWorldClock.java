// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * L2Hub: часы мира без сервера и базы (docs/PHANTOMS.md, раздел 4.187): сколько прошло по миру при темпе, паузе и простое. Мир хранит одну отметку
 * {@link Clock}; всё остальное считается от неё, поэтому второй перезапуск того же дня ещё раз не прибавит.
 */
final class PhantomWorldClock
{
	static final long DAY = 86400000L;
	/** Простой короче этого — просто перезапуск: дохода нет, а часы мира идут, как шли. */
	static final long MIN_DOWN = 3600000L;

	/**
	 * @param anchor реальное время отметки, мс
	 * @param world время мира в этот момент, мс
	 * @param tempo с каким темпом мир идёт от отметки, %; 0 — пауза
	 * @param born когда мир открылся, по времени мира
	 */
	record Clock(long anchor, long world, int tempo, long born)
	{
		String encode()
		{
			return anchor + ":" + world + ":" + tempo + ":" + born;
		}

		/**
		 * @return отметка или {@code null}, если записи нет или она кривая
		 */
		static Clock decode(String text)
		{
			final String[] row = text == null ? new String[0] : text.split(":", -1);
			if (row.length != 4)
			{
				return null;
			}
			try
			{
				final Clock clock = new Clock(Long.parseLong(row[0]), Long.parseLong(row[1]), Integer.parseInt(row[2]), Long.parseLong(row[3]));
				return (clock.anchor > 0) && (clock.world > 0) && (clock.tempo >= 0) ? clock : null;
			}
			catch (NumberFormatException e)
			{
				return null;
			}
		}
	}

	/**
	 * @param clock отметка этого старта
	 * @param down сколько минут сервер стоял; 0 — просто перезапуск
	 * @param paid за сколько минут пешкам положен доход, уже с темпом
	 */
	record Start(Clock clock, long down, long paid)
	{
	}

	private PhantomWorldClock()
	{
	}

	/**
	 * @return время мира сейчас. Часы компьютера перевели назад — мир стоит, а не молодеет
	 */
	static long at(Clock clock, long now)
	{
		return clock.world + ((Math.max(0, now - clock.anchor) * clock.tempo) / 100);
	}

	/**
	 * Новая отметка: до неё мир шёл с прежним темпом, дальше пойдёт с новым.
	 */
	static Clock move(Clock clock, long now, int tempo)
	{
		return new Clock(now, at(clock, now), tempo, clock.born);
	}

	/**
	 * Старт сервера. Простой идёт с тем темпом, с которым мир выключили; пауза с любой стороны простоя значит, что мир ждал.
	 * @param clock последняя отметка
	 * @param now сейчас, мс
	 * @param tempo темп из конфига
	 * @param live мир живёт и при выключенном сервере
	 * @param maxDays больше скольких дней за один простой не считать
	 */
	static Start start(Clock clock, long now, int tempo, boolean live, int maxDays)
	{
		final long down = Math.max(0, now - clock.anchor);
		final boolean stop = down >= MIN_DOWN;
		final long counted = !stop ? down : live ? Math.min(down, Math.max(0, maxDays) * DAY) : 0;
		final long passed = (counted * (tempo == 0 ? 0 : clock.tempo)) / 100;
		return new Start(new Clock(now, clock.world + passed, tempo, clock.born), stop ? down / 60000 : 0, stop ? passed / 60000 : 0);
	}

	/**
	 * Отметка работающего сервера: он ставит её раз в несколько минут. Разрыв от {@link #MIN_DOWN} — компьютер спал или на нём перевели часы: мир проживает его,
	 * как простой ({@link #start}), но дохода за него нет.
	 */
	static Clock step(Clock clock, long now, int tempo, boolean live, int maxDays)
	{
		return (now - clock.anchor) < MIN_DOWN ? move(clock, now, tempo) : start(clock, now, tempo, live, maxDays).clock();
	}

	/**
	 * @return опыт за бой при этом темпе. Темп не ноль — хоть единица, но прибавится
	 */
	static long scale(long amount, int tempo)
	{
		return (tempo == 100) || (amount <= 0) ? amount : tempo == 0 ? 0 : Math.max(1, (long) ((amount * (double) tempo) / 100));
	}
}
