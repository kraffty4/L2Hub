// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * L2Hub: правила мечты «стать героем» ({@link PhantomHeroDream}, docs/PHANTOMS.md, раздел 4.196). Без сервера: проверяется отдельно.
 */
final class PhantomHeroDreamModel
{
	/** Обидчика, которого столько сезонов не встречал, сменит новый. */
	private static final int FORGET_SEASONS = 2;

	/** Чего не хватает прямо сейчас, по порядку. */
	enum Step
	{
		/** Победил в сезоне: дойти до монумента. */
		CLAIM("claim"),
		NOBLE("noble"),
		PROFESSION("profession"),
		GEAR("gear"),
		ENCHANT("enchant"),
		/** Соревнования идут: в очередь. */
		FIGHT("fight"),
		/** Готов, ждёт соревнований. */
		WAIT("wait");

		final String code;

		Step(String code)
		{
			this.code = code;
		}
	}

	/** Чем кончился бой. */
	enum Outcome
	{
		/** Победил того, кому проиграл раньше. */
		REVENGE,
		WON,
		/** Проиграл впервые или прежний обидчик важнее. */
		LOST,
		/** Опять проиграл тому же. */
		LOST_AGAIN
	}

	/**
	 * @param season номер сезона, к которому относятся {@code fights} и {@code wins}
	 * @param tries сколько сезонов дрался, но героем не стал
	 * @param fights боёв за сезон
	 * @param wins побед за сезон
	 * @param heroes сколько раз стал героем
	 * @param rival обидчик (objectId), 0 — нет
	 * @param rivalName его имя
	 * @param losses сколько раз ему проиграл
	 * @param met в каком сезоне встречались последний раз
	 * @param revenges сколько обидчиков победил за всё время
	 */
	record Dream(int season, int tries, int fights, int wins, int heroes, int rival, String rivalName, int losses, int met, int revenges)
	{
		static Dream start(int season)
		{
			return new Dream(season, 0, 0, 0, 0, 0, "", 0, 0, 0);
		}

		/** Сезон сменился: счёт заново, обидчик и история остаются. */
		Dream at(int current)
		{
			return current == season ? this : new Dream(current, tries + (fights > 0 ? 1 : 0), 0, 0, heroes, rival, rivalName, losses, met, revenges);
		}

		/**
		 * Геройство забрано: сезон, что его принёс, неудачей не считается.
		 * @param over сезон этого счёта кончился, следующий ещё не начался
		 */
		Dream hero(boolean over)
		{
			return new Dream(season, 0, over ? 0 : fights, over ? 0 : wins, heroes + 1, rival, rivalName, losses, met, revenges);
		}
	}

	record Fight(Dream dream, Outcome outcome)
	{
	}

	private PhantomHeroDreamModel()
	{
	}

	/** Устойчивый выбор: одно и то же имя мечтает и завтра, и после перезапуска. */
	static boolean chosen(String name, int share)
	{
		return Math.floorMod((name + "hero").toLowerCase().hashCode(), 100) < share;
	}

	/**
	 * @param dream что было, уже в текущем сезоне ({@link Dream#at})
	 * @param won победил
	 * @param opponent соперник (objectId), 0 — не узнали
	 * @param name его имя
	 */
	static Fight after(Dream dream, boolean won, int opponent, String name)
	{
		final int fights = dream.fights() + 1;
		final int wins = dream.wins() + (won ? 1 : 0);
		final boolean same = (opponent > 0) && (opponent == dream.rival());
		if (won)
		{
			return same
				? new Fight(new Dream(dream.season(), dream.tries(), fights, wins, dream.heroes(), 0, "", 0, 0, dream.revenges() + 1), Outcome.REVENGE)
				: new Fight(new Dream(dream.season(), dream.tries(), fights, wins, dream.heroes(), dream.rival(), dream.rivalName(), dream.losses(), dream.met(), dream.revenges()), Outcome.WON);
		}
		// Прежнего обидчика на каждого нового не меняет: иначе реванша не дождался бы никто.
		final boolean replace = (opponent > 0) && !same && ((dream.rival() == 0) || ((dream.season() - dream.met()) >= FORGET_SEASONS));
		final int losses = same ? dream.losses() + 1 : replace ? 1 : dream.losses();
		return new Fight(new Dream(dream.season(), dream.tries(), fights, wins, dream.heroes(), replace ? opponent : dream.rival(), replace ? name : dream.rivalName(), losses, same || replace ? dream.season() : dream.met(), dream.revenges()), same ? Outcome.LOST_AGAIN : Outcome.LOST);
	}

	static Step step(boolean unclaimed, boolean noble, boolean profession, boolean gear, boolean enchant, boolean open)
	{
		return unclaimed ? Step.CLAIM : !noble ? Step.NOBLE : !profession ? Step.PROFESSION : !gear ? Step.GEAR : !enchant ? Step.ENCHANT : open ? Step.FIGHT : Step.WAIT;
	}

	/**
	 * Посреди сезона выше безопасной заточки не рискует: сломанное оружие стоило бы всего сезона.
	 * @param goal докуда точит обычно
	 * @param safe безопасная заточка
	 * @param fights боёв в идущем сезоне
	 */
	static int enchantGoal(int goal, int safe, int fights)
	{
		return fights > 0 ? Math.min(goal, safe) : goal;
	}

	static String encode(Dream d)
	{
		return d.season() + ":" + d.tries() + ":" + d.fights() + ":" + d.wins() + ":" + d.heroes() + ":" + d.rival() + ":" + d.rivalName() + ":" + d.losses() + ":" + d.met() + ":" + d.revenges();
	}

	/** @return мечта или {@code null}, если запись кривая */
	static Dream decode(String text)
	{
		final String[] row = text == null ? new String[0] : text.split(":", -1);
		if (row.length != 10)
		{
			return null;
		}
		try
		{
			final int[] n = new int[row.length];
			for (int i = 0; i < row.length; i++)
			{
				n[i] = i == 6 ? 0 : Integer.parseInt(row[i]);
				if (n[i] < 0)
				{
					return null;
				}
			}
			return (n[2] < n[3]) || ((n[5] > 0) == row[6].isBlank()) ? null : new Dream(n[0], n[1], n[2], n[3], n[4], n[5], row[6], n[7], n[8], n[9]);
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
