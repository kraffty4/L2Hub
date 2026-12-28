// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;

/**
 * Поход пешек в Камалоку или Rift ({@link PhantomKamaloka}, {@link PhantomRift}, раздел 4.226): ведущий лёг или вылетел — ведёт следующий, живых среди мобов не бросают.
 * Сами решения — в {@link PhantomTripModel}.
 */
final class PhantomTrip
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTrip.class.getName());

	/** С какого времени ведущего нет на ногах; 0 — на ногах. */
	static final class Down
	{
		long since;
	}

	private PhantomTrip()
	{
	}

	/** Живой с клиентом: офлайн-торговца звать некуда. */
	static boolean living(Player player)
	{
		return !PhantomManager.getInstance().isPhantom(player) && (player.getClient() != null) && !player.getClient().isDetached() && !player.isInOfflineMode();
	}

	/** Лекарь — пешка по шаблону, живой по классу. */
	static boolean healer(Player player)
	{
		return "HEALER".equals(PhantomRoles.role(player));
	}

	/** @return в пати ведущего есть лекарь на ногах, пешка или живой: только тогда кричат «хил есть» */
	static boolean healed(Player leader)
	{
		return (leader.isInParty() ? leader.getParty().getMembers() : List.of(leader)).stream().anyMatch(member -> !member.isDead() && healer(member));
	}

	/**
	 * Кто ведёт на этом тике. Кто сам ушёл из пати, пешка или живой, и чья пешка на ногах оказалась снаружи, тот больше не в походе.
	 * @param members пешки похода без ведущего
	 * @param players живые, которые вступили
	 * @param here он там же, где поход
	 * @return id ведущего; 0 — поход кончен. Нового ведущего звавший сам записывает к себе и вычёркивает из участников: в таком порядке пешка не остаётся без дела ни на миг
	 */
	static int lead(int leaderId, Set<Integer> members, Set<Integer> players, Down down, Predicate<Player> here, long now)
	{
		final Player leader = World.getPlayer(leaderId);
		final boolean leaderHere = (leader != null) && here.test(leader);
		final Party party = party(leader, members);
		prune(members, party, here);
		if (party != null)
		{
			players.removeIf(id ->
			{
				final Player player = World.getPlayer(id);
				return (player == null) || (player.getParty() != party);
			});
		}
		if (leaderHere && !leader.isDead())
		{
			down.since = 0;
			return leaderId;
		}
		if (down.since == 0)
		{
			down.since = now;
		}
		final List<Player> pawns = mates(members, party, here);
		final Player next = PhantomTripModel.next(standing(pawns), PhantomTrip::healer, Player::getLevel);
		final Player living = PhantomTripModel.next(standing(mates(players, party, here)), player -> false, Player::getLevel);
		switch (PhantomTripModel.step(leaderHere, (next != null) && !healer(next), next != null, living != null, leaderHere || !pawns.isEmpty(), now - down.since))
		{
			case HAND_OVER:
			{
				down.since = 0;
				handOver(leaderId, leader, next, party, members);
				return next.getObjectId();
			}
			case LIVING:
			{
				// Лидер уже живой — второй раз не говорим.
				if (PhantomManager.getInstance().isPhantom(party.getLeader()))
				{
					party.changePartyLeader(living.getName());
					PhantomCompanionManager.partySay(leaderHere ? leader : pawns.get(0), "наши все лежат, лид тебе. поднимешь кого — продолжим");
					LOGGER.info(PhantomTrip.class.getSimpleName() + ": all pawns are down, " + living.getName() + " leads the party.");
				}
				return leaderId;
			}
			case WAIT:
			{
				return leaderId;
			}
			default:
			{
				return 0;
			}
		}
	}

	private static void handOver(int oldId, Player old, Player next, Party party, Set<Integer> members)
	{
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		if ((old != null) && (old.getParty() == party))
		{
			// Прежний ведущий — теперь участник: лежит и ждёт реса, как все.
			members.add(oldId);
			companions.handOver(old, next);
		}
		else
		{
			companions.handOver(oldId, next);
		}
		PhantomHunterManager.getInstance().takeRaidLead(next);
		// Живой уже ведёт пати — лидерство у него не забираем.
		if ((party.getLeader() != next) && PhantomManager.getInstance().isPhantom(party.getLeader()))
		{
			party.changePartyLeader(next.getName());
		}
		PhantomCompanionManager.partySay(next, old == null ? "лидер пропал, веду я. не расходимся" : PhantomSpeech.format("%s лёг, веду я! не расходимся", old.getName()));
		LOGGER.info(PhantomTrip.class.getSimpleName() + ": " + (old == null ? "the leader is gone" : old.getName() + " is down") + ", " + next.getName() + " leads the trip.");
	}

	/** Перед входом: и скрипт Камалоки, и Rift слушают только лидера пати. Лидерство могло уйти живому, пока ведущий лежал или вылетел. */
	static void takeLead(Player leader)
	{
		if (leader.isInParty() && (leader.getParty().getLeader() != leader))
		{
			leader.getParty().changePartyLeader(leader.getName());
		}
	}

	/** Пати похода: ведущего, а пропал он — тех, кто остался. */
	private static Party party(Player leader, Set<Integer> members)
	{
		if ((leader != null) && leader.isInParty())
		{
			return leader.getParty();
		}
		return members.stream().map(World::getPlayer).filter(member -> (member != null) && member.isInParty()).map(Player::getParty).findFirst().orElse(null);
	}

	private static void prune(Set<Integer> members, Party party, Predicate<Player> here)
	{
		for (int id : List.copyOf(members))
		{
			final Player member = World.getPlayer(id);
			if ((member == null) || (party == null) || (member.getParty() != party))
			{
				members.remove(id);
			}
			else if (!member.isDead() && !here.test(member))
			{
				members.remove(id);
				letGo(member);
			}
		}
	}

	private static List<Player> mates(Collection<Integer> ids, Party party, Predicate<Player> here)
	{
		final List<Player> mates = new ArrayList<>();
		for (int id : ids)
		{
			final Player player = World.getPlayer(id);
			if ((player != null) && (party != null) && (player.getParty() == party) && here.test(player))
			{
				mates.add(player);
			}
		}
		return mates;
	}

	private static List<Player> standing(List<Player> players)
	{
		return players.stream().filter(player -> !player.isDead()).toList();
	}

	private static void letGo(Player member)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
		if (template != null)
		{
			PhantomCompanionManager.getInstance().release(template, true);
		}
	}

	/**
	 * Поход кончен: пешки выходят из пати по одной, ведущий последним. Живые остаются в ней вместе, лидерство — первому из них.
	 * @param left сюда — id всех пешек похода
	 */
	static void release(int leaderId, Set<Integer> members, Set<Integer> left)
	{
		for (int id : members)
		{
			final Player member = World.getPlayer(id);
			if (member != null)
			{
				letGo(member);
			}
			left.add(id);
		}
		final Player leader = World.getPlayer(leaderId);
		if ((leader != null) && leader.isInParty())
		{
			leader.leaveParty();
		}
		left.add(leaderId);
	}
}
