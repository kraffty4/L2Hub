// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.mechanics.olympiad;

/**
 * L2Hub: граница сезона Олимпиады High Five (docs/PHANTOMS.md, раздел 4.196). Без сервера: проверяется отдельно.
 */
final class L2HubOlympiadSeason
{
	/** Сезон кончился при выключенном сервере: итог — через столько после старта, когда мир уже загружен. */
	static final long OVERDUE_DELAY = 60000;
	/** Дольше начатого боя не ждать: сборы, отсчёт, бой и возврат занимают меньше. */
	static final long MAX_WAIT = 900000;

	private L2HubOlympiadSeason()
	{
	}

	/** @return срок сезона уже прошёл */
	static boolean overdue(long end, long now)
	{
		return end <= now;
	}

	/** @return через сколько подводить итог */
	static long endDelay(long end, long now)
	{
		return overdue(end, now) ? OVERDUE_DELAY : end - now;
	}

	/** Ожидание начатых боёв в конце сезона. */
	static final class Closing
	{
		private long _since;

		/**
		 * @param finished идущих боёв нет
		 * @return можно подводить итог; следующий сезон ждёт заново
		 */
		synchronized boolean ready(boolean finished, long now)
		{
			if (_since == 0)
			{
				_since = now;
			}
			if (!finished && ((now - _since) < MAX_WAIT))
			{
				return false;
			}
			_since = 0;
			return true;
		}
	}
}
