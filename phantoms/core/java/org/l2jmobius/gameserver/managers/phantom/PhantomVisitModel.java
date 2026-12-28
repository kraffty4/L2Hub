// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * «Бафнуть и выйти»: сколько твинк-баффер остаётся с пачкой и с какой маной приходит снова (раздел 4.232). О мире не знает, обвязка — {@link PhantomSecondWindow}.
 */
final class PhantomVisitModel
{
	enum Step
	{
		/** Кастует, идёт к своим или копит ману. */
		STAY,
		/** Обкастовал: прощается. */
		DONE,
		/** Не вышло: уходит, что успел — то успел. */
		GIVE_UP
	}

	/** Звать начинают за столько до конца бафа: окно запускается минуту-две. Пришёл раньше — всё, чему осталось не больше, перекидывает, а не ждёт. */
	static final int FADES = 150;
	/** Дольше не задерживается, даже если на всех не хватило маны. */
	static final long LIMIT = 300000;
	/** Кастовать нечего и давно: у всех всё висит. */
	static final long QUIET = 3000;
	/** Не хватает, а каст не идёт: откат, руды нет, не дойти. Пока мало маны — сидит и копит. */
	static final long STUCK = 25000;
	static final int DRY = 40;
	/** Приходил и бафнул — снова не раньше. */
	static final long GAP = 180000;

	private PhantomVisitModel()
	{
	}

	/**
	 * @param here сколько он уже с пачкой
	 * @param quiet сколько прошло с последнего каста
	 * @param owes кому-то ещё не хватает его бафа
	 * @param mp его мана в процентах
	 */
	static Step step(long here, long quiet, boolean owes, int mp)
	{
		if (!owes && (quiet >= QUIET))
		{
			return Step.DONE;
		}
		return (here >= LIMIT) || (owes && (quiet >= STUCK) && (mp >= DRY)) ? Step.GIVE_UP : Step.STAY;
	}

	/**
	 * Нужен ли пачке баффер.
	 * @param people живых рядом с хозяином окна
	 * @param bare у скольких главного бафа нет или он кончается
	 */
	static boolean needed(int people, int bare)
	{
		return (people > 1) && ((bare * 2) >= people);
	}

	/**
	 * Когда звать снова: скоро или через полчаса.
	 * @param cut визит оборвали: пачка улетела или побежала, и твинк не виноват
	 * @param bare главного бафа у хозяина нет вовсе: твинк его не знает или на него не хватило маны, и бегать каждые три минуты незачем
	 */
	static boolean soon(boolean cut, boolean bare)
	{
		return cut || !bare;
	}

	/** Мана из воздуха не берётся: пока окно было закрыто, она прибывала, как у того, кто стоит в стороне. @param tick сколько прибывает за три секунды */
	static double mana(double left, double max, double tick, long away)
	{
		return Math.min(max, left + (Math.max(0, tick) * (Math.max(0, away) / 3000.0)));
	}
}
