// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;

/** Одна недавняя лавка на охотника. Время тишины общее у всех покупателей одного игрока. */
final class PhantomRegularBuyer
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRegularBuyer.class.getName());
	private static final long MEMORY = 3600000;
	private static final long GAP = 180000;
	private static final Map<Integer, Long> QUIET = new HashMap<>();

	private int _seller;
	private long _time;

	/** Только после подтверждённой сделки. Сбой отправки уже не должен влиять на расчёт или следующий ход. */
	void bought(Player buyer, Player seller, int itemId, long price, long now)
	{
		try
		{
			if ((seller == buyer) || !seller.isOnline() || seller.isInOfflineMode() || (seller.getClient() == null)
				|| PhantomManager.getInstance().isPhantom(seller) || PhantomManager.getInstance().isSecret(buyer)
				|| (buyer.getInstanceId() != seller.getInstanceId()) || buyer.isChatBanned() || seller.getMessageRefusal()
				|| seller.isSilenceMode(buyer.getObjectId()) || BlockList.isBlocked(seller, buyer))
			{
				return;
			}
			final int id = seller.getObjectId();
			final boolean again = (_seller == id) && (now >= _time) && ((now - _time) < MEMORY);
			_seller = id;
			_time = now;
			if (reserve(id, now))
			{
				final PhantomScrollStock.Intent intent = PhantomScrollStock.intent(buyer, itemId, price, now);
				PhantomCompanionManager.whisper(buyer, seller, thanks(intent, again));
			}
		}
		catch (RuntimeException e)
		{
			LOGGER.fine("PhantomRegularBuyer: " + e.getClass().getSimpleName());
		}
	}

	private static synchronized boolean reserve(int id, long now)
	{
		QUIET.values().removeIf(until -> until <= now);
		return QUIET.putIfAbsent(id, now + GAP) == null;
	}

	private static String thanks(PhantomScrollStock.Intent intent, boolean again)
	{
		return switch (intent)
		{
			case RESELL -> again
				? (PhantomSpeech.en() ? "back for more! might sell the spares at my shop" : "снова к тебе за свитками! лишнее попробую продать у себя")
				: (PhantomSpeech.en() ? "thanks! got enough to put a few up for sale" : "спасибо! хватит и на заточку, и на продажу");
			case KEEP -> again
				? (PhantomSpeech.en() ? "back to stock up at your shop again, thanks!" : "опять пополняю запас у тебя, спасибо!")
				: (PhantomSpeech.en() ? "thanks, now I have spares for the next enchant" : "спасибо, теперь есть запас на следующую заточку");
			default -> again
				? (PhantomSpeech.en() ? "back at your shop for another scroll, thanks!" : "снова к тебе за свитком, спасибо!")
				: (PhantomSpeech.en() ? "thanks for the scroll, just what I needed" : "спасибо за свиток, как раз на заточку");
		};
	}
}
