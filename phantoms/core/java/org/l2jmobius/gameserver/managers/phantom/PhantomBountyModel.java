// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/** Награда за голову ({@link PhantomBounty}): решения без сервера — скидываться ли, на что клюёт охотник за головами, кому платить нельзя. */
final class PhantomBountyModel
{
	/** Меньше не собирают: ради мелочи расчёт с базой не гоняют. */
	static final long MIN_STAKE = 1000;

	/** Чем человек связан с целью. Любая связь — и награды ему не видать. */
	record Tie(boolean self, boolean account, boolean address, boolean party, boolean clan, boolean friends)
	{
	}

	private PhantomBountyModel()
	{
	}

	/**
	 * Скинется ли убитая пешка и сколько. Чаще скидываются вспыльчивые и обиженные; осторожный жмётся, рисковый кладёт больше.
	 * @param spare свободная адена: за вычетом отложенного на профу, сосы и телепорт
	 * @param level уровень пешки: потолок взноса
	 * @param temper вспыльчивость, 0,5–1,5
	 * @param kills сколько раз этот ПК её убивал
	 * @param grudge обида сейчас
	 * @param percent наибольшая доля свободной адены, %
	 * @param chance бросок 0–1: решиться
	 * @param size бросок 0–1: размер
	 * @return взнос или 0
	 */
	static long stake(long spare, int level, double temper, int kills, double grudge, boolean cautious, boolean reckless, int percent, double chance, double size)
	{
		if (spare < MIN_STAKE)
		{
			return 0;
		}
		final double will = ((0.25 * temper) + (0.1 * Math.min(3, kills)) + (0.05 * Math.min(6, Math.max(0, grudge)))) - (cautious ? 0.15 : 0);
		if (chance >= will)
		{
			return 0;
		}
		final double part = (percent / 100.0) * (0.5 + (0.5 * size)) * (reckless ? 1 : 0.7);
		final long cap = 200L * level * level;
		final long amount = Math.min(cap, (long) (spare * part));
		// Круглые числа: люди скидываются не по 13 487.
		final long round = amount >= 100000 ? 10000 : 1000;
		return amount < MIN_STAKE ? 0 : (amount / round) * round;
	}

	/** Казна даёт не больше стольких процентов: решение автора, десятая часть. */
	static final int TREASURY_PART = 10;

	/**
	 * Скинется ли клан убитой пешки: обидчивый чаще, и всегда из того, что есть.
	 * @param treasury адена в казне
	 * @param level уровень убитого: потолок взноса
	 * @param care сколько процентов чужой обиды этот клан принимает близко
	 * @param chance бросок 0–1
	 * @return взнос или 0
	 */
	static long clanStake(long treasury, int level, double care, double chance)
	{
		if ((chance * 100) >= care)
		{
			return 0;
		}
		final long amount = Math.min((treasury / 100) * TREASURY_PART, 500L * level * level);
		final long round = amount >= 100000 ? 10000 : 1000;
		return amount < MIN_STAKE ? 0 : (amount / round) * round;
	}

	/**
	 * Возьмётся ли охотник за голову ради денег: чем выше уровень, тем дороже он себя ценит; вспыльчивому хватит меньшего.
	 */
	static boolean tempts(long total, int level, double temper, boolean cautious)
	{
		return total >= ((50.0 * level * level * (cautious ? 2 : 1)) / Math.max(0.5, temper));
	}

	/**
	 * @return почему платить нельзя (образец для {@link PhantomText#tr}) или {@code null}
	 */
	static String refusal(Tie tie)
	{
		if (tie.self || tie.account || tie.address)
		{
			return "Награда за %s не выплачена: это твой же персонаж или игрок с твоего адреса.";
		}
		if (tie.party || tie.clan || tie.friends)
		{
			return "Награда за %s не выплачена: он тебе свой — пати, клан или друзья.";
		}
		return null;
	}
}
