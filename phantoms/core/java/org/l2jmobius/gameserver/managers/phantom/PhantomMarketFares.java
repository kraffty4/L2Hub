// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.TeleporterData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.teleporter.TeleportHolder;
import org.l2jmobius.gameserver.entity.teleporter.TeleportLocation;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Town;

/**
 * L2Hub: почём гейткипер возит на рынок (docs/PHANTOMS.md, раздел 4.240). Цены — из {@code data/teleporters}, те же, что платит живой: есть прямой телепорт — его цена,
 * нет — самая дешёвая дорога с пересадками. По понедельникам и вторникам с 20:00 — вполцены, как в {@code TeleportHolder}.
 */
final class PhantomMarketFares
{
	/** Точка не дальше этого от гейткипера — его город: до площади дойдут ногами. */
	private static final int TOWN = PhantomGates.RANGE;
	private static final long REFRESH = 300000;
	private static final int ADENA = 57;
	/** Обычный список гейткипера; ноблесс и жетоны сюда не входят. */
	private static final String LIST = "NORMAL";

	/** Куда возит и почём. */
	record Road(int x, int y, long price)
	{
	}

	/** Городской гейткипер. */
	record Gate(int x, int y, List<Road> roads)
	{
	}

	private static volatile List<Gate> _gates = List.of();
	private static volatile long _readAt;

	private PhantomMarketFares()
	{
	}

	/** Билет от ближайшего гейткипера до рынка. Дороги в датапаке нет — прежняя цена {@code HunterTeleportFee}. */
	static long price(Player player, Town town)
	{
		final long price = way(gates(System.currentTimeMillis()), player.getX(), player.getY(), town.x(), town.y());
		return price < 0 ? PhantomHuntersConfig.HUNTER_TELEPORT_FEE : cheap(Calendar.getInstance()) ? price / 2 : price;
	}

	/** Вечерняя скидка сервера. */
	static boolean cheap(Calendar now)
	{
		final int day = now.get(Calendar.DAY_OF_WEEK);
		return (now.get(Calendar.HOUR_OF_DAY) >= 20) && ((day == Calendar.MONDAY) || (day == Calendar.TUESDAY));
	}

	/**
	 * @param gates гейткиперы городов
	 * @return цена дороги; 0 — это тот же город; −1 — гейткиперы туда не возят
	 */
	static long way(List<Gate> gates, int x, int y, int toX, int toY)
	{
		Gate from = null;
		for (Gate gate : gates)
		{
			if ((from == null) || (Math.hypot(gate.x() - x, gate.y() - y) < Math.hypot(from.x() - x, from.y() - y)))
			{
				from = gate;
			}
		}
		if (from == null)
		{
			return -1;
		}
		if (near(from.x(), from.y(), toX, toY))
		{
			return 0;
		}

		// Сколько уже уплачено к каждому гейткиперу. В своём городе — любой, до него дойдут.
		final long[] paid = new long[gates.size()];
		final boolean[] done = new boolean[paid.length];
		Arrays.fill(paid, Long.MAX_VALUE);
		long direct = -1;
		for (int i = 0; i < paid.length; i++)
		{
			if (near(gates.get(i).x(), gates.get(i).y(), from.x(), from.y()))
			{
				paid[i] = 0;
				for (Road road : gates.get(i).roads())
				{
					if (near(road.x(), road.y(), toX, toY) && ((direct < 0) || (road.price() < direct)))
					{
						direct = road.price();
					}
				}
			}
		}
		if (direct >= 0)
		{
			return direct;
		}
		long best = -1;
		while (true)
		{
			int next = -1;
			for (int i = 0; i < paid.length; i++)
			{
				if (!done[i] && (paid[i] != Long.MAX_VALUE) && ((next < 0) || (paid[i] < paid[next])))
				{
					next = i;
				}
			}
			if (next < 0)
			{
				return best;
			}
			done[next] = true;
			for (Road road : gates.get(next).roads())
			{
				final long price = paid[next] + road.price();
				if (near(road.x(), road.y(), toX, toY) && ((best < 0) || (price < best)))
				{
					best = price;
				}
				for (int i = 0; i < paid.length; i++)
				{
					if ((price < paid[i]) && near(road.x(), road.y(), gates.get(i).x(), gates.get(i).y()))
					{
						paid[i] = price;
					}
				}
			}
		}
	}

	private static boolean near(int x, int y, int toX, int toY)
	{
		return Math.hypot(x - toX, y - toY) <= TOWN;
	}

	/** Один и тот же список, пока его не перечитали: по нему {@link PhantomFares} держит свою карту. */
	static List<Gate> gates(long now)
	{
		if ((now - _readAt) >= (_gates.isEmpty() ? 10000 : REFRESH))
		{
			final List<Gate> gates = new ArrayList<>();
			for (Npc npc : PhantomGates.towns())
			{
				final TeleportHolder holder = TeleporterData.getInstance().getHolder(npc.getId(), LIST);
				if (holder == null)
				{
					continue;
				}
				final List<Road> roads = new ArrayList<>();
				for (TeleportLocation to : holder.getLocations())
				{
					if ((to.getFeeCount() <= 0) || (to.getFeeId() == 0) || (to.getFeeId() == ADENA))
					{
						roads.add(new Road(to.getX(), to.getY(), to.getFeeId() == 0 ? 0 : Math.max(0, to.getFeeCount())));
					}
				}
				gates.add(new Gate(npc.getX(), npc.getY(), List.copyOf(roads)));
			}
			if (!gates.equals(_gates))
			{
				_gates = List.copyOf(gates);
			}
			_readAt = now;
		}
		return _gates;
	}
}
