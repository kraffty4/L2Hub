// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Playable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: драка с белым, у которого нет флага: «кровь за кровь» ({@link PhantomPk}), вылазка ({@link PhantomPkNature}), сдача красного ({@link PhantomRed}). Автобой по такому ни скиллов, ни слугу
 * не пускает, и маг бил бы посохом. Здесь он кастует сам, как живой с Ctrl: те же скиллы, мана, соски и откаты, что в обычном бою, а карму за убитого считает сервер.
 * Удар по площади — только когда рядом с ним никого, кроме врага. Кто бьёт оружием, бьёт, как и раньше.
 */
final class PhantomForceAttack
{
	private static final Logger LOGGER = Logger.getLogger(PhantomForceAttack.class.getName());

	/** За время каста прохожий успеет зайти в круг. */
	private static final int MARGIN = 150;

	/** Что делать вместо каста. */
	static final int COME = -1;
	static final int WAIT = -2;
	static final int WEAPON = -3;

	/**
	 * Скилл сейчас.
	 * @param ready не на откате, условия выполнены
	 * @param mana маны хватает
	 * @param reaches достаёт с места, и цель видно
	 * @param strangers удар по площади, а рядом чужие
	 */
	record Shot(boolean ready, boolean mana, boolean reaches, boolean strangers)
	{
	}

	/** Кто по кому уже кастовал: строка в журнал — одна на драку. */
	private static final Map<Integer, Integer> NOTED = new ConcurrentHashMap<>();

	private PhantomForceAttack()
	{
	}

	/** @return номер скилла по порядку автобоя, {@link #COME} — подойти, {@link #WAIT} — ждать отката, {@link #WEAPON} — бить оружием: нет маны или нечем */
	static int choose(List<Shot> shots)
	{
		boolean mana = false;
		boolean reaches = false;
		for (int i = 0; i < shots.size(); i++)
		{
			final Shot shot = shots.get(i);
			if (shot.strangers || !shot.mana)
			{
				continue;
			}
			if (shot.ready && shot.reaches)
			{
				return i;
			}
			mana = true;
			reaches |= shot.reaches;
		}
		return !mana ? WEAPON : reaches ? WAIT : COME;
	}

	/**
	 * Очередной удар по белому. Слугу посылает любой, у кого он есть, кастует только маг.
	 * @return занят этим; {@code false} — бить оружием
	 */
	static boolean strike(Player player, Player enemy)
	{
		final Summon servitor = PhantomCompat.servitor(player);
		if ((servitor != null) && !servitor.isDead() && !guards(player, servitor) && ((servitor.getTarget() != enemy) || (servitor.getAI().getIntention() != Intention.ATTACK)))
		{
			servitor.setTarget(enemy);
			servitor.getAI().setIntentionAttack(enemy);
		}
		if (!PhantomHunterOutfit.isCaster(player))
		{
			return false;
		}
		final List<Skill> skills = new ArrayList<>();
		final List<Shot> shots = new ArrayList<>();
		final boolean seen = GeoEngine.getInstance().canSeeTarget(player, enemy);
		for (Integer id : PhantomClassCards.full(player))
		{
			final Skill skill = player.getKnownSkill(id);
			if (skill != null)
			{
				skills.add(skill);
				shots.add(new Shot(!player.isSkillDisabled(skill) && PhantomClassCards.may(player, skill, enemy) && skill.checkCondition(player, enemy, false), player.getCurrentMp() >= (player.getStat().getMpInitialConsume(skill) + player.getStat().getMpConsume(skill)), //
					seen && PhantomCompanionManager.inCastRange(player, skill, enemy), strangers(player, enemy, skill)));
			}
		}
		final int choice = choose(shots);
		if (choice == WEAPON)
		{
			return false;
		}
		// Белого автобой сбрасывает из цели, а с ней и очередь кастов.
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		if (player.getTarget() != enemy)
		{
			player.setTarget(enemy);
		}
		if (choice >= 0)
		{
			// Кастует — следующий встанет в очередь: тик вдвое длиннее каста.
			player.setRunning();
			PhantomCompat.useMagic(player, skills.get(choice), true, false);
			if (!Integer.valueOf(enemy.getObjectId()).equals(NOTED.put(player.getObjectId(), enemy.getObjectId())))
			{
				LOGGER.info(PhantomForceAttack.class.getSimpleName() + ": " + player.getName() + " casts " + skills.get(choice).getName() + " on " + enemy.getName() + (servitor != null ? ", with " + servitor.getName() : "") + ".");
			}
		}
		else if ((choice == COME) && !player.isCastingNow())
		{
			player.setRunning();
			player.getAI().setIntentionMoveTo(enemy.getLocation());
		}
		return true;
	}

	/** Драка кончилась: слуга — к хозяину. Иначе он добил бы того, кого хозяин отпустил. */
	static void calm(Player player)
	{
		NOTED.remove(player.getObjectId());
		final Summon servitor = PhantomCompat.servitor(player);
		if ((servitor != null) && !servitor.isDead() && (servitor.getTarget() instanceof Playable))
		{
			servitor.setTarget(null);
			servitor.abortAttack();
			servitor.followOwner();
		}
	}

	/** Моб бьёт хозяина, и слуга занят им ({@link PhantomSummoner}). */
	private static boolean guards(Player player, Summon servitor)
	{
		return (servitor.getTarget() instanceof Monster monster) && !monster.isAlikeDead() && (servitor.getAI().getIntention() == Intention.ATTACK) && (PhantomHunterOutfit.victimOf(monster) == player);
	}

	/** Скилл заденет ещё кого-то из игроков, пешек или их слуг. */
	private static boolean strangers(Player player, Player enemy, Skill skill)
	{
		final int shape = PhantomCompat.area(skill);
		if (shape == 0)
		{
			return false;
		}
		final Creature centre = shape == 2 ? enemy : player;
		final int range = Math.max(skill.getAffectRange(), shape == 2 ? 0 : skill.getEffectRange()) + MARGIN;
		for (Playable other : World.getVisibleObjectsInRange(centre, Playable.class, range))
		{
			if ((other.asPlayer() != player) && (other.asPlayer() != enemy) && !other.isAlikeDead())
			{
				return true;
			}
		}
		return false;
	}
}