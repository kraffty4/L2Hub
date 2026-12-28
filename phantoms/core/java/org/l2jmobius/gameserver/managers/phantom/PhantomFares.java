// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketFares.Gate;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketFares.Road;

/**
 * L2Hub: билет стоит столько же, сколько у гейткипера, и в долг не возят (docs/PHANTOMS.md, раздел 4.244; ключ {@code HunterRealFares}).
 * <ul>
 * <li>Цена — от гейткипера ближнего города до точки телепорта, ближайшей к цели, самой дешёвой дорогой, с пересадками. Списки и скидка — {@link PhantomMarketFares}.</li>
 * <li>Гейткиперы ближе своего города не подвозят — запасная цена {@code HunterTeleportFee}. Ноль в этом ключе по-прежнему делает все поездки бесплатными.</li>
 * <li>Не хватает — не летит. В пачке платит каждый за себя, другу добавляет ведущий.</li>
 * </ul>
 */
final class PhantomFares
{
	/** Из точек, что дальше ближайшей к цели не больше чем на столько, берут дешёвую: рядом с Аденом их несколько, и разница в пробежке мала. */
	private static final int NEXT = 3000;
	/** Дорогих дорог не миновать — выбирает из самых дешёвых и тех, что дороже их не больше чем на столько процентов. */
	private static final int SPREAD = 25;
	/** Доход за заход по уровню, пока своего ещё не видел: {@code tools/hunter_economy.py}, адена ×3, 50 убийств в час. */
	private static final int[][] INCOME =
	{
		{ 1, 1000 },
		{ 10, 6000 },
		{ 20, 13000 },
		{ 30, 20000 },
		{ 40, 41000 },
		{ 52, 57000 },
		{ 61, 98000 },
		{ 76, 239000 }
	};

	/**
	 * Дорожная карта: сколько стоит добраться от каждого гейткипера до каждой точки.
	 * @param ends точки, куда возит хоть кто-то, и сами гейткиперы
	 * @param prices гейткипер → точка → цена, {@link Long#MAX_VALUE} — не добраться
	 */
	record Net(List<Gate> gates, List<Road> ends, long[][] prices)
	{
	}

	private static volatile Net _net = new Net(List.of(), List.of(), new long[0][]);

	/** Самопроверка: кто сколько заплатил. */
	private static volatile Map<Integer, Long> _watch;

	private PhantomFares()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_REAL_FARES;
	}

	// ---------- Цена ----------

	/**
	 * @return билет этому игроку до места: возят даром или место рядом — 0. Ключ выключен — одна цена на всех, {@code HunterTeleportFee}
	 */
	static long ticket(Player player, Location to)
	{
		if (PhantomHunterManager.teleportFree(player))
		{
			return 0;
		}
		if (!enabled())
		{
			return PhantomHuntersConfig.HUNTER_TELEPORT_FEE;
		}
		return player.calculateDistance2D(to) <= PhantomHunterManager.MARKET_WALK ? 0 : price(player.getX(), player.getY(), to);
	}

	/** Цена дороги от города, ближнего к этой точке. */
	static long price(int x, int y, Location to)
	{
		final long price = price(net(), x, y, to.getX(), to.getY());
		return price < 0 ? PhantomHuntersConfig.HUNTER_TELEPORT_FEE : PhantomMarketFares.cheap(Calendar.getInstance()) ? price / 2 : price;
	}

	/** Сколько охотнику держать на дорогу до своего спота. Спота ещё нет — {@code HunterTeleportFee}. */
	static long reserve(Player player)
	{
		if (player.getLevel() <= PlayerConfig.MAX_FREE_TELEPORT_LEVEL)
		{
			return 0;
		}
		return back(player, player.getX(), player.getY());
	}

	/** Дорога на свой спот из города у этой точки. В общем походе по городу (раздел 4.242) свой — тот, куда ведёт пачку ведущий: рядовой помнит место, с которого его позвали. */
	static long back(Player player, int x, int y)
	{
		final Party party = PhantomPackTown.travels(player) ? player.getParty() : null;
		final Player owner = party == null ? player : party.getLeader();
		final HuntSpot spot = enabled() && !PhantomHunterManager.teleportFree(player) ? PhantomHunterManager.getInstance().huntSpot(owner) : null;
		return spot == null ? PhantomHuntersConfig.HUNTER_TELEPORT_FEE : price(x, y, spot.entry);
	}

	/** @return 0 — это тот же город; −1 — гейткиперы ближе не подвозят */
	static long price(Net net, int x, int y, int toX, int toY)
	{
		int from = -1;
		for (int i = 0; i < net.gates().size(); i++)
		{
			final Gate gate = net.gates().get(i);
			if ((from < 0) || (Math.hypot(gate.x() - x, gate.y() - y) < Math.hypot(net.gates().get(from).x() - x, net.gates().get(from).y() - y)))
			{
				from = i;
			}
		}
		if (from < 0)
		{
			return -1;
		}
		final Gate home = net.gates().get(from);
		if (near(home.x(), home.y(), toX, toY))
		{
			return 0;
		}
		double nearest = Double.MAX_VALUE;
		for (Road end : net.ends())
		{
			nearest = Math.min(nearest, Math.hypot(end.x() - toX, end.y() - toY));
		}
		long best = Long.MAX_VALUE;
		for (int i = 0; i < net.ends().size(); i++)
		{
			final Road end = net.ends().get(i);
			// Свой город — не дорога: туда никто не везёт, он уже там.
			if ((Math.hypot(end.x() - toX, end.y() - toY) <= (nearest + NEXT)) && !near(end.x(), end.y(), home.x(), home.y()))
			{
				best = Math.min(best, net.prices()[from][i]);
			}
		}
		return best == Long.MAX_VALUE ? -1 : best;
	}

	static Net net(List<Gate> gates)
	{
		final List<Road> ends = new ArrayList<>();
		for (Gate gate : gates)
		{
			gate.roads().stream().map(road -> new Road(road.x(), road.y(), 0)).filter(end -> !ends.contains(end)).forEach(ends::add);
		}
		gates.stream().map(gate -> new Road(gate.x(), gate.y(), 0)).forEach(ends::add);
		final long[][] prices = new long[gates.size()][];
		for (int i = 0; i < prices.length; i++)
		{
			prices[i] = prices(gates, ends, i);
		}
		return new Net(gates, ends, prices);
	}

	private static long[] prices(List<Gate> gates, List<Road> ends, int from)
	{
		// Сколько уже уплачено к каждому гейткиперу. До любого в своём городе дойдут ногами.
		final long[] paid = new long[gates.size()];
		final boolean[] done = new boolean[paid.length];
		for (int i = 0; i < paid.length; i++)
		{
			paid[i] = near(gates.get(i).x(), gates.get(i).y(), gates.get(from).x(), gates.get(from).y()) ? 0 : Long.MAX_VALUE;
		}
		final long[] prices = new long[ends.size()];
		Arrays.fill(prices, Long.MAX_VALUE);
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
				return prices;
			}
			done[next] = true;
			final int own = ends.size() - gates.size() + next;
			prices[own] = Math.min(prices[own], paid[next]);
			for (Road road : gates.get(next).roads())
			{
				final long price = paid[next] + road.price();
				final int end = ends.indexOf(new Road(road.x(), road.y(), 0));
				prices[end] = Math.min(prices[end], price);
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
		return Math.hypot(x - toX, y - toY) <= PhantomGates.RANGE;
	}

	private static Net net()
	{
		final List<Gate> gates = PhantomMarketFares.gates(System.currentTimeMillis());
		Net net = _net;
		if (net.gates() != gates)
		{
			net = net(gates);
			_net = net;
		}
		return net;
	}

	// ---------- Выбор ----------

	/** Дорога дороже трети захода — заметная. Свой доход ещё не измерен (меньше нуля) — обычный для уровня. */
	static long limit(long haul, int level)
	{
		return (haul < 0 ? income(level) : haul) / 3;
	}

	/** Доход за заход сгладить: один неудачный выход, где его сразу убили, ещё не бедность. */
	static long haul(long before, long got, int level)
	{
		return ((before < 0 ? income(level) : before) + Math.max(0, got)) / 2;
	}

	static long income(int level)
	{
		long income = 0;
		for (int[] row : INCOME)
		{
			if (level >= row[0])
			{
				income = row[1];
			}
		}
		return income;
	}

	/**
	 * @param cost цена дороги до места: 0 — ногами или даром, −1 — не добраться
	 * @param limit дороже — только если дешевле нет ничего
	 * @return места, из которых выбирать; пусто — ни до одного не добраться
	 */
	static <T> List<T> choose(List<T> places, ToLongFunction<T> cost, long limit)
	{
		final List<T> reached = new ArrayList<>();
		final List<Long> costs = new ArrayList<>();
		long least = Long.MAX_VALUE;
		for (T place : places)
		{
			final long price = cost.applyAsLong(place);
			if (price >= 0)
			{
				reached.add(place);
				costs.add(price);
				least = Math.min(least, price);
			}
		}
		final long bound = Math.max(limit, reached.isEmpty() ? 0 : least + ((least * SPREAD) / 100));
		final List<T> choice = new ArrayList<>();
		for (int i = 0; i < reached.size(); i++)
		{
			if (costs.get(i) <= bound)
			{
				choice.add(reached.get(i));
			}
		}
		return choice;
	}

	// ---------- Плата ----------

	static void watch(Map<Integer, Long> paid)
	{
		_watch = paid;
	}

	/** Пешки, которых ведёт: летят вместе с ним, и каждая платит сама. */
	private static List<Player> riders(Player leader)
	{
		if (!leader.isInParty() || !leader.getParty().isLeader(leader))
		{
			return List.of();
		}
		return leader.getParty().getMembers().stream().filter(member -> (member != leader) && !member.isDead() && PhantomHunterManager.getInstance().isHunter(member)).toList();
	}

	/** Ни ему, ни его пачке дорога не стоит ничего. */
	static boolean free(Player player)
	{
		return PhantomHunterManager.teleportFree(player) && riders(player).stream().allMatch(PhantomHunterManager::teleportFree);
	}

	/** Хватает на свой билет, без пачки. */
	static boolean affords(Player player, Location to)
	{
		return !enabled() || (PhantomGuests.purse(player) >= ticket(player, to));
	}

	/** Хватает и туда, и оттуда на свой спот: на праздник, с которого не вернёшься, не едут. Место рядом или возят даром — 0. */
	static boolean bothWays(Player player, Location to)
	{
		final long ticket = enabled() ? ticket(player, to) : 0;
		return (ticket <= 0) || (PhantomGuests.purse(player) >= (ticket + back(player, to.getX(), to.getY())));
	}

	/**
	 * Кто из его пачки останется: не хватает на билет, и ведущий не добавит. Добавляет он другу, а с живым в пати — любому: из-за чужого кошелька живого не бросают.
	 */
	static List<Player> late(Player leader, Location to)
	{
		final List<Player> late = new ArrayList<>();
		long left = Math.max(0, PhantomGuests.purse(leader) - ticket(leader, to));
		for (Player rider : riders(leader))
		{
			final long lack = ticket(rider, to) - PhantomGuests.purse(rider);
			if (lack <= 0)
			{
				continue;
			}
			if ((lack <= left) && (PhantomHunterLoot.hasHumanParty(leader) || PhantomRelations.getInstance().isFriend(leader, rider)))
			{
				left -= lack;
			}
			else
			{
				late.add(rider);
			}
		}
		return late;
	}

	/** @return можно лететь: ему хватает, и пачка пешек летит вся; с живым в пати ждать бедных не станут */
	static boolean covers(Player player, Location to)
	{
		return !enabled() || ((PhantomGuests.purse(player) >= ticket(player, to)) && (PhantomHunterLoot.hasHumanParty(player) || late(player, to).isEmpty()));
	}

	/**
	 * Билеты ему и его пачке. Те, кто ещё в общем походе по городу (раздел 4.242), платят сами, когда полетят следом; добавляет им ведущий сейчас.
	 * @return заплачено, можно лететь; {@code false} — не списано ничего
	 */
	static boolean pay(Player player, Location to)
	{
		if (!covers(player, to))
		{
			return false;
		}
		final List<Player> late = late(player, to);
		final List<Player> riders = new ArrayList<>(riders(player));
		riders.removeAll(late);
		for (Player rider : List.copyOf(riders))
		{
			final long lack = ticket(rider, to) - PhantomGuests.purse(rider);
			if ((lack > 0) && !lend(player, rider, lack))
			{
				riders.remove(rider);
				late.add(rider);
			}
		}
		if (!charge(player, ticket(player, to)))
		{
			return false;
		}
		for (Player rider : riders)
		{
			if (!PhantomPackTown.travels(rider) && !charge(rider, ticket(rider, to)))
			{
				late.add(rider);
			}
		}
		if (!late.isEmpty())
		{
			PhantomHunterManager.getInstance().leaveBehind(player, late, false);
		}
		return true;
	}

	/**
	 * Ведущему самому не хватает, а в пати живой: добавит любая его пешка, у которой останется на свой билет.
	 * @return хватает
	 */
	static boolean borrow(Player leader, Location to)
	{
		final long lack = ticket(leader, to) - PhantomGuests.purse(leader);
		if ((lack <= 0) || !PhantomHunterLoot.hasHumanParty(leader))
		{
			return lack <= 0;
		}
		for (Player rider : riders(leader))
		{
			if (((PhantomGuests.purse(rider) - ticket(rider, to)) >= lack) && lend(rider, leader, lack))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean charge(Player player, long price)
	{
		if (price <= 0)
		{
			return true;
		}
		if ((PhantomGuests.purse(player) < price) || !PhantomCompat.reduceAdena(player, ItemProcessType.FEE, price, player, false))
		{
			return false;
		}
		final Map<Integer, Long> watch = _watch;
		if (watch != null)
		{
			watch.merge(player.getObjectId(), price, Long::sum);
		}
		// Для замеров расходов можно включить только этот журнал, без остальных сообщений FINE.
		java.util.logging.Logger.getLogger(PhantomHunterManager.class.getName() + ".fees").fine(() ->
			PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " paid teleport fee: " + price + " adena.");
		return true;
	}

	/** Добавить на билет: стопка уходит и приходит одним действием. */
	private static boolean lend(Player from, Player to, long amount)
	{
		final Item adena = from.getInventory().getAdenaInstance();
		if ((adena == null) || (adena.getCount() < amount) || PhantomTownStop.needsReload(from) || PhantomTownStop.needsReload(to) || from.isProcessingTransaction() || to.isProcessingTransaction())
		{
			return false;
		}
		final boolean done = PhantomCompat.transferItem(from, adena.getObjectId(), amount, to) != null;
		if (done)
		{
			PhantomGuests.lent(to, amount);
			PhantomHunterManager.getInstance().lent(to);
			java.util.logging.Logger.getLogger(PhantomFares.class.getName()).info("PhantomFares: " + from.getName() + " gives " + to.getName() + " " + amount + " adena for the gatekeeper.");
		}
		return done;
	}
}
