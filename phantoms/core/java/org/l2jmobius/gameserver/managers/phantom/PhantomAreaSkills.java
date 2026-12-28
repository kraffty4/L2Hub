// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Удары по площади (ключ {@code HunterAreaSkills}). В обычной очереди автобоя массовых ударов нет: на одного моба они дороги. Собралось {@value #PACK} и больше
 * своих — удар встаёт в очередь первым, пачка кончилась — уходит. Кастует сам автобой, поэтому работает и на споте, и в пати.
 * На дуэли, стадионе и рейдовом боссе очередь полная, как без ключа: там массовый удар бывает главным ударом класса.
 * Умения — массовые атаки класса из датапака, те, что есть в связке, раньше остальных.
 */
final class PhantomAreaSkills
{
	/** С такой пачки массовый удар выгоднее одиночного. */
	private static final int PACK = 3;
	/** Столько маны оставляет после удара: в пачке без маны он останется с одним оружием. */
	private static final double MP_LEFT = 0.1;
	/** Живой с флагом рядом с кругом удара: за время каста успеет зайти. */
	private static final int PLAYER_MARGIN = 150;
	private static final int SIGHT = 1000;

	/** Массовые удары класса, лучший первым. */
	private static final Map<Integer, List<Skill>> KNOWN = new ConcurrentHashMap<>();
	/** Какой сейчас стоит в очереди автобоя. */
	private static final Map<Integer, Integer> QUEUED = new ConcurrentHashMap<>();

	/** Кто сейчас бьёт полной очередью. */
	private static final Set<Integer> WHOLE = ConcurrentHashMap.newKeySet();
	/** Живой с флагом так близко к боссу — босса бить без массовых. */
	private static final int RAID_CIRCLE = 200;

	/** Моб в круге удара. */
	enum Mob
	{
		/** Дерётся с ним или с его пати. */
		OURS,
		/** Свой, но спит или связан сном: удар разбудит. */
		ASLEEP,
		/** Ни с кем не дерётся, не агрессивный. */
		PASSIVE,
		/** Чужая драка, спящая агрессивная пачка, подделка под игрока. */
		FOREIGN
	}

	private PhantomAreaSkills()
	{
	}

	/**
	 * Из сборки автобоя: массовые удары — отдельно. Одни массовые и есть — остаются в очереди, иначе бить нечем.
	 * @param attacks удары класса по убыванию силы; массовые отсюда уходят
	 */
	static void split(Player player, List<Skill> attacks)
	{
		QUEUED.remove(player.getObjectId());
		if (!PhantomHuntersConfig.HUNTER_AREA_SKILLS)
		{
			KNOWN.remove(player.getObjectId());
			return;
		}
		final List<Skill> area = new ArrayList<>();
		boolean single = false;
		for (Skill skill : attacks)
		{
			final int shape = PhantomCompat.area(skill);
			single |= shape == 0;
			if ((shape >= 1) && (shape <= 3))
			{
				area.add(skill);
			}
		}
		final List<Integer> combo = PhantomClassCombos.combo(player);
		if (combo != null)
		{
			area.sort((a, b) -> Boolean.compare(combo.contains(b.getId()), combo.contains(a.getId())));
		}
		KNOWN.put(player.getObjectId(), List.copyOf(area));
		if (single && !WHOLE.contains(player.getObjectId()))
		{
			attacks.removeIf(skill -> PhantomCompat.area(skill) != 0);
		}
	}

	/** Тик охоты: цель выбирает автобой. */
	static void tick(Player player)
	{
		against(player, player.isInCombat() && (player.getTarget() instanceof Creature target) ? target : null);
	}

	/**
	 * Очередь под эту цель: полная, обычная или с массовым ударом впереди. Бой в пати, рейд, дуэль, стадион и ивент зовут отсюда же, мимо тика охоты.
	 * @param target кого бьёт; {@code null} — никого
	 */
	static void against(Player player, Creature target)
	{
		if (!PhantomHuntersConfig.HUNTER_AREA_SKILLS)
		{
			return;
		}
		final List<Skill> known = KNOWN.getOrDefault(player.getObjectId(), List.of());
		if (known.isEmpty())
		{
			return;
		}
		final boolean whole = (target != null) && (player.isInDuel() || player.isInOlympiadMode() || (target.isRaid() && !witness(player, target, RAID_CIRCLE)));
		whole(player, whole);
		if (!whole)
		{
			adjust(player, target, known);
		}
	}

	/** Полная очередь автобоя, с массовыми ударами на своих местах, или обычная. */
	static void whole(Player player, boolean on)
	{
		if (KNOWN.getOrDefault(player.getObjectId(), List.of()).isEmpty() || !(on ? WHOLE.add(player.getObjectId()) : WHOLE.remove(player.getObjectId())))
		{
			return;
		}
		// У саппорта-напарника автобой пуст намеренно.
		if (!player.getAutoUseSettings().getAutoActions().isEmpty() || !player.getAutoUseSettings().getAutoSkills().isEmpty())
		{
			PhantomHunterOutfit.setupCompanionCombat(player);
		}
	}

	/** Массовый удар, который сейчас стоит в очереди сверх обычных; {@code null} — нет такого. */
	static Integer queued(Player player)
	{
		return QUEUED.get(player.getObjectId());
	}

	/** Поставить массовый удар в очередь или убрать его. */
	private static void adjust(Player player, Creature enemy, List<Skill> known)
	{
		final Integer queued = QUEUED.get(player.getObjectId());
		final Skill wanted = choose(player, enemy, known);
		if ((wanted == null) ? (queued == null) : (Integer.valueOf(wanted.getId()).equals(queued) && player.getAutoUseSettings().getAutoSkills().contains(queued)))
		{
			return;
		}
		final List<Integer> skills = player.getAutoUseSettings().getAutoSkills();
		if (queued != null)
		{
			skills.remove(queued);
			QUEUED.remove(player.getObjectId());
		}
		if ((wanted != null) && !skills.contains(wanted.getId()))
		{
			skills.add(0, wanted.getId());
			QUEUED.put(player.getObjectId(), wanted.getId());
		}
		player.getAutoUseSettings().resetSkillOrder();
	}

	private static Skill choose(Player player, Creature enemy, List<Skill> known)
	{
		if (!(enemy instanceof Monster target) || target.isAlikeDead() || player.isInsideZone(ZoneId.PEACE) || target.isInsideZone(ZoneId.PEACE))
		{
			return null;
		}
		List<Monster> around = null;
		for (Skill skill : known)
		{
			if (player.isSkillDisabled(skill) || PhantomClassCards.rules(player, skill.getId()) || !affordable(player.getCurrentMp(), player.getMaxMp(), player.getStat().getMpConsume(skill) + player.getStat().getMpInitialConsume(skill)))
			{
				continue;
			}
			// Обход видимых — один на тик, сколько бы ударов ни было.
			if (around == null)
			{
				around = World.getVisibleObjectsInRange(player, Monster.class, SIGHT);
				if (around.size() < PACK)
				{
					return null;
				}
			}
			if ((reached(player, target, skill, around, 0) >= PACK) && skill.checkCondition(player, target, false))
			{
				return skill;
			}
		}
		return null;
	}

	/**
	 * Массовый удар, который выбирает карточка класса ({@link PhantomClassCards}): порог у неё свой, а форма удара, посторонние, спящие и мирные — те же, что здесь.
	 * @return скольких своих заденет; 0 — и до цели не достанет или заденет лишнего
	 */
	static int pack(Player player, Monster target, Skill skill)
	{
		return pack(player, target, skill, 0);
	}

	/** @param spare столько мирных рядом можно зацепить: пачку он набирает и сам, и лишними они не будут */
	static int pack(Player player, Monster target, Skill skill, int spare)
	{
		if ((skill == null) || target.isAlikeDead() || player.isInsideZone(ZoneId.PEACE) || target.isInsideZone(ZoneId.PEACE))
		{
			return 0;
		}
		return reached(player, target, skill, World.getVisibleObjectsInRange(player, Monster.class, SIGHT), spare);
	}


	/** Удар с кругом по одному мобу: кроме него, никого чужого, спящего или мирного рядом нет. Сам он при этом может ещё и не драться. */
	static boolean clean(Player player, Monster target, Skill skill)
	{
		return World.getVisibleObjectsInRange(target, Monster.class, skill.getAffectRange()).stream().allMatch(mob -> (mob == target) || mob.isAlikeDead() || (kind(player, mob) == Mob.OURS)) && !witness(player, target, skill.getAffectRange());
	}

	private static int reached(Player player, Monster target, Skill skill, List<Monster> around, int spare)
	{
		final int shape = PhantomCompat.area(skill);
		final Creature centre = (shape == 2) || ((shape == 3) && (skill.getCastRange() > 0)) ? target : player;
		if ((centre == player) && !player.isInsideRadius2D(target, skill.getAffectRange()))
		{
			return 0;
		}
		final List<Mob> hit = new ArrayList<>();
		for (Monster mob : around)
		{
			if (!mob.isAlikeDead() && mob.isInsideRadius2D(centre, skill.getAffectRange()) && ((shape != 3) || ahead(player, target, mob)))
			{
				final Mob kind = kind(player, mob);
				if ((kind == Mob.PASSIVE) && (spare > 0) && PhantomClassCards.light(player, mob))
				{
					spare--;
					hit.add(Mob.OURS);
					continue;
				}
				hit.add(kind);
			}
		}
		final int ours = ours(hit, player.isInParty());
		return (ours > 0) && witness(player, centre, skill.getAffectRange()) ? 0 : ours;
	}

	static boolean affordable(double mp, double maxMp, double cost)
	{
		return mp >= (cost + (maxMp * MP_LEFT));
	}

	/** Бить ли по площади. */
	static boolean worth(List<Mob> hit, boolean party)
	{
		return ours(hit, party) >= PACK;
	}

	/**
	 * @param hit кого заденет
	 * @param party в пати мирные мобы в круге не страшны, одиночке это лишние враги
	 * @return сколько среди них своих; 0 — есть и лишние
	 */
	private static int ours(List<Mob> hit, boolean party)
	{
		int ours = 0;
		for (Mob mob : hit)
		{
			switch (mob)
			{
				case OURS:
				{
					ours++;
					break;
				}
				case PASSIVE:
				{
					if (!party)
					{
						return 0;
					}
					break;
				}
				default:
				{
					return 0;
				}
			}
		}
		return ours;
	}

	/** @return моб уже дерётся с этим игроком или с его пати и не спит */
	static boolean ours(Player player, Monster mob)
	{
		return kind(player, mob) == Mob.OURS;
	}

	private static Mob kind(Player player, Monster mob)
	{
		if (mob.isFakePlayer())
		{
			return Mob.FOREIGN;
		}
		if (mob.isInCombat() || (mob.getAI().getIntention() == Intention.ATTACK))
		{
			final var victim = PhantomHunterOutfit.victimOf(mob);
			final Player whose = victim == null ? null : victim.asPlayer();
			if ((whose == null) || ((whose != player) && (!player.isInParty() || !player.getParty().getMembers().contains(whose))))
			{
				return Mob.FOREIGN;
			}
			return PhantomCompat.asleep(mob) ? Mob.ASLEEP : Mob.OURS;
		}
		return mob.isAggressive() ? Mob.FOREIGN : Mob.PASSIVE;
	}

	/** Моб спереди: в той же половине, что и цель. */
	private static boolean ahead(Player player, Monster target, Monster mob)
	{
		final double tx = target.getX() - player.getX();
		final double ty = target.getY() - player.getY();
		return (((mob.getX() - player.getX()) * tx) + ((mob.getY() - player.getY()) * ty)) >= 0;
	}

	/** Рядом игрок, которого удар заденет: с флагом, с кармой или враг. Из-за чужого флага пешка получила бы свой. */
	private static boolean witness(Player player, Creature centre, int radius)
	{
		for (Player other : World.getVisibleObjectsInRange(centre, Player.class, radius + PLAYER_MARGIN))
		{
			if ((other != player) && (!player.isInParty() || !player.getParty().getMembers().contains(other)) && ((other.getPvpFlag() != 0) || (PhantomCompat.karma(other) > 0) || other.isAutoAttackable(player)))
			{
				return true;
			}
		}
		return false;
	}
}
