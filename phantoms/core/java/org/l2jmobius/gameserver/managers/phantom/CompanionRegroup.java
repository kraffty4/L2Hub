// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;

/**
 * Сбор группы по слову игрока, с прекращением ответной атаки до встречи. Только персонажи аккаунта и напарники по профессии:
 * обычные по «за мной» идут и отбиваются, а бросить бой им велит «отходим» ({@link PhantomPartyRetreat}).
 */
final class CompanionRegroup
{
	private static final int GATHER_RANGE = 260;
	private static final long MIN_GATHER_TIME = 2000;
	private static final long WAIT_FOR_OTHERS = 30000;
	private static final Map<Player, Group> GROUPS = Collections.synchronizedMap(new WeakHashMap<>());

	private record Arrival(Location leader, Location slot)
	{
	}

	private record Group(List<Player> members, Map<Player, Arrival> arrivals, long until, long waitUntil)
	{
	}

	private CompanionRegroup()
	{
	}

	/** @return приказ адресован только персонажам аккаунта и уже обработан */
	static boolean onPartyChat(Player speaker, String text)
	{
		final List<Order> orders = PhantomOrders.parse(text);
		final boolean follow = orders.contains(Order.FOLLOW);
		if (!follow && !orders.contains(Order.ASSIST) && !orders.contains(Order.HUNT))
		{
			if (orders.stream().anyMatch(PhantomOrders::tactical))
			{
				cancel(speaker);
			}
			return false;
		}
		final var party = speaker.getParty();
		if (party == null)
		{
			return false;
		}
		final String clean = " " + PhantomOrders.normalize(text) + " ";
		final List<Player> eligible = new ArrayList<>();
		final List<Player> named = new ArrayList<>();
		boolean addressed = false;
		for (Player member : party.getMembers())
		{
			if (member == speaker)
			{
				continue;
			}
			final PhantomTemplate template = PhantomManager.getInstance().isPhantom(member) ? PhantomData.getInstance().getTemplate(member.getName()) : null;
			final boolean byName = clean.contains(" " + PhantomOrders.normalize(member.getName()) + " ") ||
				((template != null) && !PhantomOrders.addressed(text, List.of(template)).isEmpty());
			addressed |= byName;
			if ((PhantomCompat.isAccountCompanion(member) && speaker.getAccountName().equalsIgnoreCase(member.getAccountName())) ||
				((template != null) && (template.getProfession() != null) && PhantomCompanionManager.getInstance().mayOrder(speaker, template, follow ? Order.FOLLOW : Order.ASSIST)))
			{
				eligible.add(member);
				if (byName)
				{
					named.add(member);
				}
			}
		}
		final List<Player> members = addressed ? named : eligible;
		if (members.isEmpty())
		{
			return false;
		}
		synchronized (GROUPS)
		{
			if (follow)
			{
				final long now = System.currentTimeMillis();
				GROUPS.put(speaker, new Group(List.copyOf(members), new HashMap<>(), now + MIN_GATHER_TIME, now + WAIT_FOR_OTHERS));
				Logger.getLogger(CompanionRegroup.class.getName()).info(speaker.getName() + ": regroup " + members.size() + " companions.");
			}
			else
			{
				GROUPS.remove(speaker);
			}
		}
		// Приказ без имён слышат и обычные напарники: их режим меняет PhantomChat, поэтому дальше он идёт всегда, когда в пати есть хоть одна пешка.
		boolean professional = !addressed && party.getMembers().stream().anyMatch(PhantomManager.getInstance()::isPhantom);
		Player accountReplier = null;
		for (Player member : members)
		{
			professional |= PhantomManager.getInstance().isPhantom(member);
			if ((accountReplier == null) && PhantomCompat.isAccountCompanion(member))
			{
				accountReplier = member;
			}
		}
		if (!professional && (accountReplier != null))
		{
			PhantomCompanionManager.partySay(accountReplier, follow ? "иду" : "понял");
			return true;
		}
		return false;
	}

	/** «Стой», «веди», «сядь» словами или кнопкой: собираться больше незачем. */
	static void cancel(Player speaker)
	{
		GROUPS.remove(speaker);
	}

	static boolean active(Player member)
	{
		return leader(member) != null;
	}

	/** Место в строю может находиться дальше обычного радиуса на узком проходе. */
	static void settled(Player member, Player leader, Location slot)
	{
		synchronized (GROUPS)
		{
			final Group group = GROUPS.get(leader);
			if ((group != null) && group.members().contains(member) && (member.getParty() == leader.getParty()))
			{
				group.arrivals().put(member, new Arrival(new Location(leader.getX(), leader.getY(), leader.getZ(), leader.getHeading()), slot));
			}
		}
	}

	private static boolean gathered(Player member, Player leader, Group group)
	{
		if (member.getInstanceId() != leader.getInstanceId())
		{
			return false;
		}
		if (member.calculateDistance3D(leader) <= GATHER_RANGE)
		{
			return true;
		}
		final Arrival arrival = group.arrivals().get(member);
		return (arrival != null) && (leader.calculateDistance3D(arrival.leader()) <= 80) && (member.calculateDistance3D(arrival.slot()) <= 80);
	}

	/** Кто собирает этого напарника; приказ может исходить от его нанимателя в чужой пати. */
	static Player leader(Player member)
	{
		synchronized (GROUPS)
		{
			for (Iterator<Map.Entry<Player, Group>> it = GROUPS.entrySet().iterator(); it.hasNext();)
			{
				final var entry = it.next();
				final Player leader = entry.getKey();
				final Group group = entry.getValue();
				if ((leader == null) || !leader.isOnline() || leader.isAlikeDead() || (leader.getParty() == null))
				{
					it.remove();
					continue;
				}
				boolean gathered = true;
				for (Player pawn : group.members())
				{
					if (pawn.isOnline() && !pawn.isAlikeDead() && (pawn.getParty() == leader.getParty()) && !gathered(pawn, leader, group))
					{
						gathered = false;
						break;
					}
				}
				if (gathered && (System.currentTimeMillis() >= group.until()))
				{
					it.remove();
					continue;
				}
				// Отставший продолжает догонять. Уже собравшиеся могут отбиваться от погони,
				// если один участник долго не может добраться из-за геодаты.
				if ((member.getParty() == leader.getParty()) && group.members().contains(member) &&
					((System.currentTimeMillis() < group.waitUntil()) || !gathered(member, leader, group)))
				{
					return leader;
				}
			}
			return null;
		}
	}
}
