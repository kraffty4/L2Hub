// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Pick;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: спойл и свип у гномов-охотников (ключ {@code HunterSpoil}). Спойлит цель до смерти, свипает свой заспойленный труп.
 */
final class PhantomSpoil
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSpoil.class.getName());

	private static final int SPOIL = 254;
	private static final int SWEEPER = 42;
	/** Карточка об этом молчит — Spoil и Sweeper. */
	private static final List<Pick> USUAL_SPOIL = List.of(new Pick(SPOIL, 0));
	private static final List<Pick> USUAL_SWEEP = List.of(new Pick(SWEEPER, 0));
	/** Спойлить, пока у моба больше этой доли HP: потом поздно, умрёт раньше, чем дойдёт каст. */
	private static final double SPOIL_HP_RATIO = 0.5;
	/** Попыток спойла на одного моба: спойл может не пройти. */
	private static final int SPOIL_TRIES = 2;
	/** Трупы для свипа — в этом радиусе. */
	private static final int SWEEP_RANGE = 400;
	/** А в пати моба мог добить товарищ, когда спойлер уже ушёл: к такому трупу он идёт и отсюда, если рядом никто никого не бьёт. */
	private static final int SWEEP_FAR = 1000;
	/** Моб выше магического уровня Spoil больше чем на столько — не спойлить: шанс 100 − 1,3^разница, на 10 ещё 86 %, дальше быстро к нулю (Spoil 1 у ремесленника на мобе 60-го не проходит никогда). */
	private static final int SPOIL_LEVEL_GAP = 10;
	/** Строка лога — не чаще раза в столько на охотника (как в PhantomTactics). */
	private static final long NOTE_GAP = 60000;

	/** Попытки охотника на его нынешнем мобе. Моб возрождается под тем же objectId, поэтому жизнь отличает время появления: иначе после двух спойлов это место не трогал бы уже никто. */
	private static final Map<Integer, Tried> TRIES = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> LAST_NOTE = new ConcurrentHashMap<>();
	/** Подход к мобу не продвигается столько — до него не дойти: Spoil по нему больше не пробует. */
	private static final long APPROACH_TIME = 6000;
	/** Стал ближе хотя бы на столько — подход идёт. */
	private static final int APPROACH_STEP = 50;
	private static final Map<Integer, Approach> APPROACHES = new ConcurrentHashMap<>();

	/**
	 * @param life когда этот моб появился
	 */
	private record Tried(int target, long life, int count)
	{
	}
	/**
	 * @param since когда подход последний раз продвинулся
	 * @param left сколько тогда оставалось до моба
	 * @param at последняя сверка: давно не подходил — счёт заново
	 */
	private record Approach(int target, long life, long since, double left, long at)
	{
	}

	private PhantomSpoil()
	{
	}

	/**
	 * Тик охотника в бою: свип своего трупа (важнее — труп исчезнет) или спойл цели.
	 * @return {@code true} — в этот тик кастует (спойл или свип)
	 */
	static boolean tick(Player player, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_SPOIL)
		{
			return false;
		}
		if (player.getKnownSkill(SPOIL) == null)
		{
			return false;
		}

		// Свип важнее спойла: заспойленный труп скоро исчезнет.
		final List<Monster> near = corpses(player, SWEEP_RANGE);
		final List<Monster> corpses = !near.isEmpty() || !player.isInParty() || fighting(player) ? near : corpses(player, SWEEP_FAR).stream().filter(corpse -> GeoEngine.getInstance().canSeeTarget(player, corpse)).toList();
		if (!corpses.isEmpty())
		{
			final Skill sweep = first(player, PhantomClassCards.picks(player, "sweep", USUAL_SWEEP), (pick, skill) -> corpses.stream().filter(corpse -> (skill.getAffectRange() <= 0) || player.isInsideRadius2D(corpse, skill.getAffectRange())).count() >= Math.max(1, pick.least()));
			// Прикован, а до трупа не дотянуться: ждать его — значит стоять под ударами живого.
			if ((sweep != null) && (!player.isMovementDisabled() || (sweep.getCastRange() <= 0) || PhantomCompanionManager.inReach(player, corpses.get(0), sweep.getCastRange())))
			{
				final WorldObject previous = player.getTarget();
				player.setTarget(corpses.get(0));
				if (PhantomCompat.useMagic(player, sweep, false, false))
				{
					if ((!player.isCastingNow() || player.isAttackingNow()) && player.isAutoPlaying())
					{
						// До трупа ещё идти, а автобой через миг увёл бы к новому мобу. Посреди замаха — тоже: сервер уже отвечает, что пешка кастует, а свип ждёт конца удара. Охота включит автобой снова.
						AutoPlayTaskManager.getInstance().stopAutoPlay(player);
					}
					note(player, "sweeps " + corpses.get(0).getName(), now);
					return true;
				}
				player.setTarget(previous); // свип не пошёл (полный мешок, труп за углом) — вернуть живую цель, и ей ещё нужен Spoil: удары его ждут
			}
		}

		// Спойл цели, а набежала пачка — сразу всех.
		if (player.getTarget() instanceof Monster monster)
		{
			final Skill spoil = choose(player, monster);
			if ((spoil != null) && PhantomCompat.useMagic(player, spoil, false, false))
			{
				if (player.isCastingNow())
				{
					APPROACHES.remove(player.getObjectId());
					tried(player, monster, tries(player, monster) + 1);
				}
				else if (stuck(player, monster, now))
				{
					// Не дойти: дальше его бой, отдых и сброс застывшей цели.
					tried(player, monster, SPOIL_TRIES);
					return false;
				}
				note(player, "spoils " + monster.getName(), now);
				return true;
			}
		}
		return false;
	}

	/** @return чем спойлить этого моба сейчас; {@code null} — уже незачем, поздно или нечем */
	private static Skill choose(Player player, Monster monster)
	{
		if (monster.isDead() || monster.isRaid() || (monster.getCurrentHp() <= (monster.getMaxHp() * SPOIL_HP_RATIO)) || (tries(player, monster) >= SPOIL_TRIES))
		{
			return null;
		}
		final Skill mass = first(player, PhantomClassCards.picks(player, "massSpoil", List.of()), (pick, skill) -> fits(player, monster, skill) && (PhantomAreaSkills.pack(player, monster, skill) > 0) && (unspoiled(player, monster, skill) >= pick.least()));
		return mass != null ? mass : isSpoiled(monster) ? null : first(player, PhantomClassCards.picks(player, "spoil", USUAL_SPOIL), (pick, skill) -> fits(player, monster, skill) && ((skill.getAffectRange() <= 0) || PhantomAreaSkills.clean(player, monster, skill)));
	}

	private static long unspoiled(Player player, Monster monster, Skill skill)
	{
		return World.getVisibleObjectsInRange(monster, Monster.class, skill.getAffectRange()).stream().filter(mob -> !mob.isDead() && !isSpoiled(mob) && PhantomAreaSkills.ours(player, mob)).count() + (isSpoiled(monster) ? 0 : 1);
	}

	/** @return первое из списка, что знает, что готово и под то, что в руках, и годится сейчас */
	private static Skill first(Player player, List<Pick> picks, BiPredicate<Pick, Skill> good)
	{
		for (Pick pick : picks)
		{
			final Skill skill = usable(player, pick.id());
			if ((skill != null) && PhantomCompat.weaponFits(player, skill) && good.test(pick, skill))
			{
				return skill;
			}
		}
		return null;
	}

	private static int tries(Player player, Monster monster)
	{
		final Tried old = TRIES.get(player.getObjectId());
		return (old != null) && (old.target() == monster.getObjectId()) && (old.life() == monster.getSpawnTime()) ? old.count() : 0;
	}

	private static void tried(Player player, Monster monster, int count)
	{
		TRIES.put(player.getObjectId(), new Tried(monster.getObjectId(), monster.getSpawnTime(), count));
	}

	/** Ещё только бежит к мобу — не попытка: иначе издалека обе ушли бы на подход. Но и бежать на месте без конца незачем. */
	private static boolean stuck(Player player, Monster monster, long now)
	{
		final double left = player.calculateDistance2D(monster);
		final Approach old = APPROACHES.get(player.getObjectId());
		if ((old == null) || (old.target() != monster.getObjectId()) || (old.life() != monster.getSpawnTime()) || ((now - old.at()) > APPROACH_TIME) || (left <= (old.left() - APPROACH_STEP)))
		{
			APPROACHES.put(player.getObjectId(), new Approach(monster.getObjectId(), monster.getSpawnTime(), now, left, now));
			return false;
		}
		if ((now - old.since()) < APPROACH_TIME)
		{
			APPROACHES.put(player.getObjectId(), new Approach(old.target(), old.life(), old.since(), old.left(), now));
			return false;
		}
		APPROACHES.remove(player.getObjectId());
		return true;
	}

	private static boolean isSpoiled(Monster monster)
	{
		return monster.isSpoiled();
	}

	private static List<Monster> corpses(Player player, int range)
	{
		return World.getVisibleObjectsInRange(player, Monster.class, range).stream().filter(monster -> monster.isDead() && canSweep(monster, player)).toList();
	}

	/** Рядом живой моб бьёт его или товарища: к дальнему трупу сейчас нельзя. */
	private static boolean fighting(Player player)
	{
		return World.getVisibleObjectsInRange(player, Monster.class, SWEEP_RANGE).stream().anyMatch(monster -> !monster.isDead() && PhantomCompanionManager.fighting(monster) && ours(player, PhantomHunterOutfit.victimOf(monster)));
	}

	/** Он сам, товарищ или чей-то из них слуга. */
	private static boolean ours(Player player, WorldObject target)
	{
		final Player victim = target == null ? null : target.asPlayer();
		return (victim != null) && ((victim == player) || (player.isInParty() && (victim.getParty() == player.getParty())));
	}

	private static boolean canSweep(Monster monster, Player player)
	{
		return monster.isSpoiled() && (monster.getSpoilerObjectId() == player.getObjectId()) && monster.isSweepActive() &&
			PhantomCatacombHunt.sweepable(player, monster);
	}

	/**
	 * @return сколько маны стоит один спойл; 0 — он не спойлер. Мастер знает Spoil первого уровня с десятого, но дальше его не учит: мобов своего уровня им не взять, и беречь на него нечего
	 */
	static double cost(Player player)
	{
		if (!PhantomHuntersConfig.HUNTER_SPOIL)
		{
			return 0;
		}
		for (Pick pick : PhantomClassCards.picks(player, "spoil", USUAL_SPOIL))
		{
			final Skill skill = player.getKnownSkill(pick.id());
			if ((skill != null) && ((skill.getLevel() > 1) || (skill.getMagicLevel() <= 0) || ((player.getLevel() - skill.getMagicLevel()) <= SPOIL_LEVEL_GAP)))
			{
				return player.getStat().getMpConsume(skill) + player.getStat().getMpInitialConsume(skill);
			}
		}
		return 0;
	}

	/** Моба ещё спойлить, и сейчас есть чем: удары подождут, чтобы Spoil был первым. */
	static boolean opens(Player player, Monster monster)
	{
		return (cost(player) > 0) && (choose(player, monster) != null);
	}

	/** Моб не старше умения настолько, что оно почти не проходит. */
	private static boolean fits(Player player, Monster monster, Skill skill)
	{
		return (monster.getLevel() - (skill.getMagicLevel() > 0 ? skill.getMagicLevel() : player.getLevel())) <= SPOIL_LEVEL_GAP;
	}


	private static Skill usable(Player player, int skillId)
	{
		final Skill skill = player.getKnownSkill(skillId);
		return (skill == null) || player.isSkillDisabled(skill) || (player.getCurrentMp() < (player.getStat().getMpConsume(skill) + player.getStat().getMpInitialConsume(skill))) ? null : skill;
	}

	private static void note(Player player, String what, long now)
	{
		final Long last = LAST_NOTE.get(player.getObjectId());
		if ((last == null) || ((now - last) >= NOTE_GAP))
		{
			LAST_NOTE.put(player.getObjectId(), now);
			LOGGER.info(PhantomSpoil.class.getSimpleName() + ": " + player.getName() + " " + what + ".");
		}
	}
}
