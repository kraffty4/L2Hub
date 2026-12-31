// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Breath;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Passage;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Way;

/** Сколько флаконов нужно для конкретного пути. Покупка, применение и повторная проверка разделены. */
final class PhantomCatacombProvision
{
	static final int BLESS_OF_EVA = 4679;

	private PhantomCatacombProvision()
	{
	}

	record Order(int buy, boolean use, int keep)
	{
		Order
		{
			if ((keep < 0) || (keep > 1) || (buy < 0) || (buy > ((use ? 1 : 0) + keep)))
			{
				throw new IllegalArgumentException("Неверный запас для погружения");
			}
		}

		boolean affordable(long adena, long protectedAdena, long unitPrice)
		{
			if ((protectedAdena < 0) || (adena < protectedAdena))
			{
				return false;
			}
			return (buy == 0) || ((unitPrice > 0) && (buy <= ((adena - protectedAdena) / unitPrice)));
		}

		boolean ready()
		{
			return (buy == 0) && !use;
		}
	}

	/** Запас на выход не зависит от бонуса, оставшегося с дороги. Оценка усиления перед покупкой не даёт права нырнуть. */
	static Order outward(Breath breath, Passage path, long tick, long bottles, long boosted, long duration)
	{
		final Way first = path.into();
		final Way last = path.back();
		final boolean use = !breath.enough(first, tick);
		if ((bottles < 0) || (use && !possible(breath, first, tick, boosted, duration)) || !possible(breath, last, tick, boosted, duration))
		{
			return null;
		}
		final int keep = (breath.normal() > last.budget(breath.speed(), tick)) ? 0 : 1;
		final int need = (use ? 1 : 0) + keep;
		return new Order((int) Math.max(0, need - bottles), use, keep);
	}

	private static boolean possible(Breath breath, Way way, long tick, long boosted, long duration)
	{
		final long need = way.budget(breath.speed(), tick);
		return (breath.normal() > 0) && (need < Long.MAX_VALUE) &&
			((breath.normal() > need) || ((boosted > need) && (duration > need)));
	}

	/** Применить 4679 можно только при наличии запаса на выход. Разрешение на следующий шаг даёт новый снимок. */
	static boolean canUse(Order order, long bottles)
	{
		return (order != null) && (order.buy() == 0) && order.use() && (bottles > order.keep());
	}

	enum Dive
	{
		READY, USE, STOP
	}

	/** При выходе из подземелья уже имеющийся эффект снова может помочь. За покупкой через воду не отправляем. */
	static Dive home(Breath breath, Way path, long tick, long bottles, long boosted, long duration)
	{
		if (breath.enough(path, tick))
		{
			return Dive.READY;
		}
		return (bottles > 0) && possible(breath, path, tick, boosted, duration) ? Dive.USE : Dive.STOP;
	}

	record Swimmer(int id, boolean present, boolean dry, Breath breath, long bottles)
	{
	}

	/** Всех собираем на суше. Убыль, подмена и повтор в списке отсекаются до движения первого участника. */
	static boolean ready(List<Integer> invited, List<Swimmer> party, Passage path, long tick, boolean returning)
	{
		if (invited.isEmpty() || (invited.size() != party.size()) || (invited.stream().distinct().count() != invited.size()))
		{
			return false;
		}
		for (int id : invited)
		{
			final Swimmer member = party.stream().filter(p -> p.id() == id).findFirst().orElse(null);
			if ((id <= 0) || (member == null) || !member.present() || !member.dry() || (member.bottles() < 0))
			{
				return false;
			}
			final Breath now = member.breath();
			final Way way = returning ? path.back() : path.into();
			if ((now.normal() <= 0) || !now.enough(way, tick) || (!returning && (now.normal() <= path.back().budget(now.speed(), tick)) && (member.bottles() < 1)))
			{
				return false;
			}
		}
		return true;
	}
}
