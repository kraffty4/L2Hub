// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.managers.phantom.PhantomPackLeader.Candidate;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Полная пачка клана на войну (ключ {@code HunterClanWarPacks}, раздел 4.234). Роли подбирает патилидер ({@link PhantomPackLeader#compose}); войне нужно ещё двое: второй лекарь в большой
 * пачке — первого убивают первым — и бойцы на все оставшиеся места, хоть бы и одинаковые. О мире класс ничего не знает.
 */
final class PhantomClanPack
{
	/** С такой пачки берут второго лекаря. */
	private static final int SECOND_HEALER = 7;

	private PhantomClanPack()
	{
	}

	/** Ведёт тот, кто дерётся: за ведущим бьёт вся пачка. */
	static boolean leads(Kind kind)
	{
		return switch (kind)
		{
			case HEALER, ELDER, BUFFER, SHAMAN, BARD -> false;
			default -> true;
		};
	}

	/**
	 * @param size сколько людей вместе с ведущим
	 * @param freeBuffs бафы в мире бесплатные
	 * @return кого звать, по порядку; пусто — на пачку не набрать
	 */
	static List<Integer> crew(Kind leader, List<Candidate> free, int size, boolean freeBuffs)
	{
		final List<Integer> crew = new ArrayList<>(PhantomPackLeader.compose(leader, free, size, freeBuffs));
		if (crew.isEmpty())
		{
			return crew;
		}
		final Set<Integer> taken = new HashSet<>(crew);
		final List<Candidate> rest = new ArrayList<>(free);
		rest.sort(Comparator.comparingInt(Candidate::warmth).thenComparingDouble(Candidate::distance).thenComparingInt(Candidate::id));
		if (size >= SECOND_HEALER)
		{
			for (Candidate candidate : rest)
			{
				if (((candidate.kind() == Kind.HEALER) || (candidate.kind() == Kind.ELDER)) && !taken.contains(candidate.id()))
				{
					// Мест нет — уступает последний боец: роли стоят в начале списка.
					if ((crew.size() + 1) >= size)
					{
						taken.remove(crew.remove(crew.size() - 1));
					}
					crew.add(candidate.id());
					taken.add(candidate.id());
					break;
				}
			}
		}
		for (Candidate candidate : rest)
		{
			if (((crew.size() + 1) < size) && leads(candidate.kind()) && taken.add(candidate.id()))
			{
				crew.add(candidate.id());
			}
		}
		return crew;
	}

	/**
	 * Сколько пешек может идти на живого. Одиночку толпой не бьют; пришёл с пачкой — против него выйдет такая же.
	 * @param cap {@code HunterClanWarPlayerAttackers}
	 * @param party сколько в его пати живых бойцов рядом с ним, он сам в том числе
	 */
	static int against(int cap, int party)
	{
		return Math.max(cap, party);
	}
}
