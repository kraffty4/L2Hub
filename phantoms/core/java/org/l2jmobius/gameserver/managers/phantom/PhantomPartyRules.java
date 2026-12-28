// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.util.LocationUtil;

/**
 * L2Hub: доля фантомов в пати. По умолчанию опыт, SP, лут и адена достаются только живым игрокам (PhantomParty.ini). Охотники — как живые: качаются и копят на шмот сами.
 * Кроме наставника в пати новичка ({@link PhantomMentors}, раздел 4.142): он не берёт долю опыта и не поднимает уровень пати.
 */
public final class PhantomPartyRules
{
	private PhantomPartyRules()
	{
	}

	/**
	 * @param member участник пати
	 * @return может ли он получить предмет или долю адены
	 */
	public static boolean takesLoot(Player member)
	{
		return PhantomPartyConfig.PHANTOM_PARTY_LOOT_SHARE || (!PhantomCompat.isAccountCompanion(member) && !isCompanion(member));
	}

	/**
	 * @param members кому положен опыт за моба
	 * @return те же участники без фантомов (если фантомам доля не положена)
	 */
	public static List<Player> expMembers(List<Player> members)
	{
		final boolean mentors = PhantomMentors.getInstance().active();
		if (PhantomPartyConfig.PHANTOM_PARTY_EXP_SHARE && !mentors)
		{
			return members;
		}

		final List<Player> result = new ArrayList<>(members.size());
		for (Player member : members)
		{
			if ((PhantomPartyConfig.PHANTOM_PARTY_EXP_SHARE || !isCompanion(member)) && (!mentors || !PhantomMentors.getInstance().isMentor(member)))
			{
				result.add(member);
			}
		}
		return result;
	}

	/**
	 * Уровень пати для опыта за моба (врезка в {@code Attackable}, High Five): наставник 40+ рядом с новичком иначе обнулил бы ему опыт —
	 * штраф за уровень моба и отсечка {@code PartyXpCutoffLevel} считаются от самого старшего в пати.
	 * @param rewarded кто рядом с мобом
	 * @param level уровень пати по правилам Mobius
	 * @return тот же уровень или, если среди них наставник, старший уровень остальных
	 */
	public static int partyLevel(List<Player> rewarded, int level)
	{
		if (!PhantomMentors.getInstance().active())
		{
			return level;
		}
		boolean mentor = false;
		int top = 0;
		for (Player member : rewarded)
		{
			if (PhantomMentors.getInstance().isMentor(member))
			{
				mentor = true;
			}
			else
			{
				top = Math.max(top, member.getLevel());
			}
		}
		return mentor && (top > 0) ? top : level;
	}

	/**
	 * @return напарник-фантом (не охотник): ему доля не положена
	 */
	private static boolean isCompanion(Player member)
	{
		if (!PhantomManager.getInstance().isPhantom(member))
		{
			return false;
		}

		final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
		return (template == null) || !template.isHunter();
	}

	/** Чья очередь и когда раздали последнее; слабый ключ: пати распалась — счёт забыт. */
	private static final class Turn
	{
		private int next;
		private long at;
	}

	private static final Map<Party, Turn> TURNS = Collections.synchronizedMap(new WeakHashMap<>());
	/** Предмет ложится в сумку сразу после раздачи. */
	private static final long JUST_NOW = 2000;

	/** @return кому очередной предмет, если в пати есть пешка: живые и пешки мира поровну; {@code null} — одни живые, делёж их дело */
	private static Player next(Party party, int itemId, Creature target)
	{
		final List<Player> takers = new ArrayList<>();
		boolean pawns = false;
		for (Player member : party.getMembers())
		{
			pawns |= PhantomManager.getInstance().isPhantom(member);
			// Наставник водит новичка, а не делит с ним добычу.
			if (takesLoot(member) && !member.isDead() && !PhantomMentors.getInstance().isMentor(member) && member.getInventory().validateCapacityByItemId(itemId) && LocationUtil.checkIfInRange(PlayerConfig.ALT_PARTY_RANGE, target, member, true))
			{
				takers.add(member);
			}
		}
		if (!pawns || takers.isEmpty())
		{
			return null;
		}
		final Turn turn = TURNS.computeIfAbsent(party, key -> new Turn());
		synchronized (turn)
		{
			turn.at = System.currentTimeMillis();
			return takers.get(Math.floorMod(turn.next++, takers.size()));
		}
	}

	/** @return вещь только что досталась по очереди, а не потому, что кто-то её забрал */
	static boolean dealt(Party party)
	{
		final Turn turn = TURNS.get(party);
		if (turn == null)
		{
			return false;
		}
		synchronized (turn)
		{
			return (System.currentTimeMillis() - turn.at) < JUST_NOW;
		}
	}

	/**
	 * Кому отдать предмет (врезка в {@code Party.getActualLooter}). «Нашедшему» с пешками — это лотерея: ядро отдаёт дроп лидеру, а моба, которого пешка добила одна, — ей. Поэтому дроп с моба, кто бы его ни добил,
	 * идёт по очереди (слово автора 2026-12-24: «всем поровну»), и поднятый пешкой с земли — тоже: так падает добыча рейд-босса. Что живой поднял сам, то его. Споил — споилеру. Чего не может взять личный напарник, уходит живому рядом.
	 * @param party пати
	 * @param looter кому выпало по правилам Mobius
	 * @param itemId предмет
	 * @param spoil свип, а не дроп
	 * @param target откуда лут (для проверки дистанции); подбор с земли — тот, кто поднял
	 * @return кому отдать
	 */
	public static Player looter(Party party, Player looter, int itemId, boolean spoil, Creature target)
	{
		if (!spoil && (target != null) && (party.getDistributionType() == PartyDistributionType.FINDERS_KEEPERS) && ((target instanceof Attackable) || PhantomManager.getInstance().isPhantom(looter)))
		{
			final Player next = next(party, itemId, target);
			if (next != null)
			{
				return next;
			}
		}
		if (takesLoot(looter))
		{
			return looter;
		}

		for (Player member : party.getMembers())
		{
			if (takesLoot(member) && LocationUtil.checkIfInRange(PlayerConfig.ALT_PARTY_RANGE, target, member, true))
			{
				return member;
			}
		}
		return looter;
	}
}
