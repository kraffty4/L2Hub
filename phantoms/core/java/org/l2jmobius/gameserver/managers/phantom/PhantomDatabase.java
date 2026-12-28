// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.management.ManagementFactory;
import java.util.logging.Logger;

import javax.management.JMException;
import javax.management.ObjectName;

/**
 * База не отвечает — охотники ждут (docs/PHANTOMS.md, раздел 4.185). Пул Mobius держит каждый запрос до минуты, и тысяча охотников подряд остановила бы общий тик на часы, а запись, которая
 * всё-таки сорвалась, стоила бы нажитого. Пока у пула нет ни одного соединения, тик не начинается: никто ничего не решает и не теряет, бой и движение ведёт сам сервер.
 */
final class PhantomDatabase
{
	private static final Logger LOGGER = Logger.getLogger(PhantomDatabase.class.getName());
	private static final String POOL = "com.zaxxer.hikari:type=Pool (L2JMobiusPool)";
	/** Кто думал дольше, мог ждать базу: проверить её раньше, чем спрашивать следующего. */
	static final long SLOW = 1_000_000_000L;

	private long _since;

	/**
	 * @return соединений нет ни одного. Пул восстанавливает их сам, как только база поднимется
	 */
	boolean down(long now)
	{
		final boolean down = connections() == 0;
		if (down && (_since == 0))
		{
			_since = now;
			LOGGER.warning(getClass().getSimpleName() + ": the database does not answer, hunters wait.");
		}
		else if (!down && (_since > 0))
		{
			LOGGER.info(getClass().getSimpleName() + ": the database is back after " + ((now - _since) / 1000) + " s, hunters go on.");
			_since = 0;
		}
		return down;
	}

	/**
	 * @return сколько соединений у пула; -1 — пул не видно, тогда всё как раньше
	 */
	private static int connections()
	{
		try
		{
			return (Integer) ManagementFactory.getPlatformMBeanServer().getAttribute(new ObjectName(POOL), "TotalConnections");
		}
		catch (JMException | RuntimeException e)
		{
			return -1;
		}
	}
}