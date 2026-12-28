// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * Из рук в руки одним действием. Пара «списать у одного, начислить другому» теряла вещь, когда получатель ждал ответа базы: замороженная сумка пополнения молча не берёт.
 */
final class PhantomHandover
{
	private PhantomHandover()
	{
	}

	/** @return ни у того, ни у другого сейчас не принять и не отдать: сумка ждёт базу или идёт обмен */
	static boolean busy(Player from, Player to)
	{
		return PhantomTownStop.needsReload(from) || PhantomTownStop.needsReload(to) || from.isProcessingTransaction() || to.isProcessingTransaction();
	}

	/** @return перешло; иначе всё осталось у хозяина */
	static boolean pass(Player from, Player to, int itemId, long count)
	{
		final Item item = (count <= 0) || busy(from, to) ? null : from.getInventory().getItemByItemId(itemId);
		return (item != null) && (item.getCount() >= count) && (PhantomCompat.transferItem(from, item.getObjectId(), count, to) != null);
	}
}