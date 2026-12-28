// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Soul Breaker с рапирой: души и метка смерти. Души дают убийства (Soul Mastery), а удары рапирой тратят до пяти за раз и бьют на 5 % сильнее за каждую.
 * Не хватает — между боями добирает их Life to Soul за HP. По толстой цели сперва вешает Death Mark: он режет защиту и открывает Checkmate, самый сильный его удар.
 * Остальное делает автобой ({@code PhantomHunterOutfit}). Бутылки душ не нужны и не покупаются.
 */
final class PhantomSouls
{
	private static final int LIFE_TO_SOUL = 502;
	private static final int CHECKMATE = 506;
	/** На два удара по пять душ. */
	private static final int ENOUGH = 10;
	/** До этого уровня умения (66-й персонажа) Life to Soul отдаёт почти двести HP за душу-другую: дороже самой прибавки. */
	private static final int CHEAP_SOULS = 4;
	/** Life to Soul стоит HP: добирает, только пока здоров. */
	private static final double HP_FOR_SOULS = 0.8;
	/** Метка держится 30 секунд: на почти убитую цель не тратит. */
	private static final double HP_FOR_MARK = 0.4;
	/** Метка могла и не встать: следующая попытка не раньше. */
	private static final long MARK_GAP = 12000;

	private static final Map<Integer, Long> NEXT_MARK = new ConcurrentHashMap<>();

	private PhantomSouls()
	{
	}

	/**
	 * Тик боя: метка на цель, а без боя — души.
	 * @return начал каст
	 */
	static boolean tick(Player player, long now)
	{
		if (!PhantomHunterOutfit.usesSouls(player) || player.isCastingNow())
		{
			return false;
		}
		final Creature target = player.getTarget() instanceof Creature creature ? creature : null;
		if ((target != null) && (target != player) && !target.isAlikeDead() && player.isInCombat())
		{
			// Метку, названную в карточке, вешает очередь автобоя: порог у неё свой. На рейде карточка очередь отпускает, и метки в ней нет.
			return (target instanceof Monster mob) && (mob.isRaid() || !PhantomClassCards.names(player, PhantomHunterOutfit.markFor(CHECKMATE))) && mark(player, target, now);
		}
		final Skill gather = PhantomTactics.usable(player, LIFE_TO_SOUL);
		return (gather != null) && (gather.getLevel() >= CHEAP_SOULS) && gathers(PhantomCompat.souls(player), player.getCurrentHp() / Math.max(1, player.getMaxHp()), player.isInCombat() || (PhantomHunterOutfit.meleeAttacker(player) != null))
			&& gather.checkCondition(player, player, false) && PhantomCompat.useMagic(player, gather, false, false);
	}

	/** @param souls сколько душ сейчас; отрицательное — на этой хронике их нет */
	static boolean gathers(int souls, double hp, boolean fighting)
	{
		return (souls >= 0) && (souls < ENOUGH) && (hp >= HP_FOR_SOULS) && !fighting;
	}

	/**
	 * Death Mark на цель, которая проживёт хотя бы несколько ударов. Тик охоты, дуэль и стадион.
	 * @return начал каст
	 */
	static boolean mark(Player player, Creature target, long now)
	{
		final int markId = PhantomHunterOutfit.markFor(CHECKMATE);
		if (!PhantomHunterOutfit.isRapier(player) || (player.getKnownSkill(CHECKMATE) == null) || player.isCastingNow() || (now < NEXT_MARK.getOrDefault(player.getObjectId(), 0L))
			|| target.isAffectedBySkill(markId) || !worth(target.isPlayable() || target.isRaid() || ((target instanceof Monster mob) && PhantomClassCards.tough(mob)), target.getCurrentHp(), target.getMaxHp()))
		{
			return false;
		}
		final Skill mark = PhantomTactics.usable(player, markId);
		if ((mark == null) || !PhantomCompanionManager.inReach(player, target, mark.getCastRange()) || !mark.checkCondition(player, target, false))
		{
			return false;
		}
		if (player.getTarget() != target)
		{
			player.setTarget(target);
		}
		if (!PhantomCompat.useMagic(player, mark, target.isPlayable(), false))
		{
			return false;
		}
		NEXT_MARK.put(player.getObjectId(), now + MARK_GAP);
		return true;
	}

	/**
	 * @param strong игрок, рейд или толстый моб: обычный ляжет раньше, чем метка окупится
	 * @return метку вешать: цель ещё не при смерти
	 */
	static boolean worth(boolean strong, double hp, double maxHp)
	{
		return strong && (hp >= (maxHp * HP_FOR_MARK));
	}

}
