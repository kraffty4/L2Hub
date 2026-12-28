// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * L2Hub: в какую очередь Олимпиады встаёт охотник ({@link PhantomOlympiad}, docs/PHANTOMS.md, раздел 4.196). Без сервера: проверяется отдельно.
 */
final class PhantomOlympiadQueueModel
{
	/** Коды очередей {@link PhantomCompat#olympiadQueue}. */
	static final int NONE = 0;
	static final int OPEN = 1;
	static final int CLASSED = 2;
	static final int TEAM = 3;
	/** Бойцов в команде. */
	static final int TEAM_SIZE = 3;
	/** Никого не ждут — столько процентов дворян пробуют класс сами: остальных подтянет уже первая запись. */
	private static final int CLASSED_CHANCE = 33;
	/** Никто не ждёт — две команды охотников собираются с таким шансом в минуту, %. */
	private static final int TEAM_CHANCE = 10;

	private PhantomOlympiadQueueModel()
	{
	}

	/**
	 * @param enabled бои по классу включены
	 * @param waiting сколько уже ждут в очереди этого класса; меньше нуля — не видно
	 * @param free сколько дворян этого класса могут записаться сейчас, вместе с ним
	 * @param threshold с какого числа Mobius начинает бои по классу
	 * @param rivalQueue очередь, где ждёт обидчик
	 * @param sameClass обидчик того же класса
	 * @param roll 0–99
	 * @return записаться в очередь своего класса, а не в общую
	 */
	static boolean classed(boolean enabled, int waiting, int free, int threshold, int rivalQueue, boolean sameClass, int roll)
	{
		if (!enabled || (rivalQueue == OPEN))
		{
			return false;
		}
		if ((waiting > 0) || ((rivalQueue == CLASSED) && sameClass))
		{
			return true;
		}
		// Двух записавшихся мало, если порог выше: в одиночку в очереди своего класса можно простоять весь вечер.
		return (free >= Math.max(2, threshold)) && (roll < CLASSED_CHANCE);
	}

	/**
	 * @param waiting сколько команд ждёт
	 * @param threshold с какого числа команд Mobius начинает бои 3×3
	 * @param free сколько дворян могут записаться сейчас
	 * @param roll 0–99
	 * @return сколько команд собрать: столько, чтобы бой начался, или ни одной
	 */
	static int teams(int waiting, int threshold, int free, int roll)
	{
		final int need = Math.max(2, threshold) - waiting;
		if ((need <= 0) || ((waiting == 0) && (roll >= TEAM_CHANCE)) || (free < (need * TEAM_SIZE)))
		{
			return 0;
		}
		return need;
	}
}
