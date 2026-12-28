// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterManager.HunterView;

/** L2Hub: кто из пешек нужен доске Alt+B (docs/BOARD.md): баферы и лавки. Снимок мира раз в минуту: щелчок не обходит всех пешек. */
final class PhantomBoardFolk
{
	private static final long KEEP = 60000;
	/** Стольких ближних баферов спрашиваем, возьмутся ли: проверка бафов у каждого своя и не бесплатная. */
	private static final int ASKED = 40;

	private record Folk(long at, List<Player> buffers, int stores)
	{
	}

	private static volatile Folk _folk = new Folk(0, List.of(), 0);

	private PhantomBoardFolk()
	{
	}

	private static Folk folk()
	{
		final long now = System.currentTimeMillis();
		if (Math.abs(now - _folk.at()) >= KEEP)
		{
			synchronized (PhantomBoardFolk.class)
			{
				if (Math.abs(now - _folk.at()) >= KEEP)
				{
					_folk = look(now);
				}
			}
		}
		return _folk;
	}

	private static Folk look(long now)
	{
		final List<Player> buffers = new ArrayList<>();
		int stores = 0;
		for (HunterView view : PhantomHunterManager.getInstance().views())
		{
			if (!PhantomBoardPeople.shown(view.player))
			{
				continue;
			}
			stores += view.storeOpen ? 1 : 0;
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(view.player.getName());
			if ((template != null) && PhantomSupport.isSupport(template) && PhantomSupport.canBuff(view.player))
			{
				buffers.add(view.player);
			}
		}
		return new Folk(now, List.copyOf(buffers), stores);
	}

	/** @return сколько пешек торгует */
	static int stores()
	{
		return folk().stores();
	}

	/** Баферы, которым есть что добавить этому игроку и которые придут прямо сейчас; ближние первыми. */
	static List<Player> buffers(Player player, int limit)
	{
		final List<Player> near = new ArrayList<>(folk().buffers());
		near.removeIf(buffer -> !buffer.isOnline() || (buffer.getInstanceId() != 0) || !PhantomBoardPeople.shown(buffer));
		near.sort(Comparator.comparingDouble(buffer -> buffer.calculateDistance2D(player)));
		final List<Player> ready = new ArrayList<>();
		for (Player buffer : near.subList(0, Math.min(ASKED, near.size())))
		{
			if ((ready.size() < limit) && comes(player, buffer))
			{
				ready.add(buffer);
			}
		}
		return ready;
	}

	/** С наймом ({@code HunterServices}) бафер прилетает за плату, без него — приходит в пати, как на «лфм». */
	private static boolean comes(Player player, Player buffer)
	{
		return PhantomServices.enabled() ? PhantomServices.willBuff(player, buffer) : PhantomHunterManager.getInstance().canAnswer(buffer, player) && !PhantomSupport.nothingToAdd(buffer, player);
	}

	/** @return что ответить игроку */
	static String call(Player player, String name)
	{
		final boolean en = PhantomSpeech.en();
		final Player buffer = folk().buffers().stream().filter(one -> one.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
		if ((buffer == null) || !buffer.isOnline() || !comes(player, buffer))
		{
			return en ? "Already busy. Pick another one." : "Уже занят. Выбери другого.";
		}
		if (PhantomServices.enabled())
		{
			return PhantomServices.callBuffer(player, buffer) ? (en ? "Asked. The price comes in a whisper: answer «yes» and they fly to you." : "Спросили. Цену он назовёт шёпотом: ответь «да», и прилетит.") : (en ? "You already have a deal with someone. Finish it first." : "У тебя уже есть договор с другим. Сначала закончи его.");
		}
		return PhantomHunterManager.getInstance().answerCall(buffer, player, System.currentTimeMillis()) ? (en ? "On the way, will join your party." : "Идёт к тебе, вступит в пати.") : (en ? "Already busy. Pick another one." : "Уже занят. Выбери другого.");
	}
}
