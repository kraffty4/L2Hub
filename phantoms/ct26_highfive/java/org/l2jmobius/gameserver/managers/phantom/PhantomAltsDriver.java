// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.AutoPlaySettingsHolder;
import org.l2jmobius.gameserver.entity.actor.holders.player.AutoUseSettingsHolder;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Right;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.network.serverpackets.ExAutoSoulShot;

/**
 * L2Hub: поведение настоящего героя под ИИ (docs/PHANTOMS.md, раздел 4.198). Своего боя нет: бьёт как напарник ({@link PhantomCompanionManager#fight}), лечит и бафает как саппорт
 * ({@link PhantomSupport#act}). Здесь — кого бить, когда не лезть и как держаться рядом. Раз в секунду, под замком вызова.
 */
final class PhantomAltsDriver
{
	/** Мобов дальше не замечает. */
	private static final int SIGHT = 900;
	/** Цель хозяина дальше этого — не наша. */
	private static final int ASSIST = 1500;
	/** Ближе — стоит спокойно. */
	private static final int SETTLED = 150;
	/** Дальше — догоняет телепортом: хозяин ушёл через портал или свитком. */
	private static final int LOST = 2500;
	/** Столько секунд топчется на месте вдали от хозяина — застрял. */
	private static final int STUCK = 5;
	/** Один дальше этого от своей стоянки не уходит. */
	private static final int ROAM = 1200;
	private static final long DEATH_WAIT = 120000;
	/** Пешкой он не стал (мир пешек выключен) — попробовать снова через столько. */
	private static final long PAWN_RETRY = 60000;
	/** Столько мёртвых герой прощает: дальше место ему не по силам. */
	static final int DEATHS_MAX = 3;

	static final class State
	{
		private long deadSince;
		private int stuck;
		boolean pilot;
		boolean giveBack;
		private int lastX;
		private int lastY;
		private boolean resting;
		/** Настройки хозяина, пока героя ведёт мозг пешки. */
		private Keep keep;
		/** Умирал под ИИ: включённые умения и стойку сняла смерть. */
		private boolean died;
		private long pawnAt;
	}

	/** Автобой, соски, режим груза, включённые умения и боевая стойка, какими их оставил хозяин: пешка ставит свои. */
	private record Keep(List<Integer> skills, List<Integer> actions, List<Integer> buffs, List<Integer> supplies, int potion, int mana, int potionPercent, int manaPercent, int options, int target, boolean pickup, boolean shortRange, boolean respectful, Set<Integer> shots, boolean diet, boolean offlinePlay, Set<Integer> toggles, Skill stance, long stanceUntil)
	{
		static Keep of(Player hero)
		{
			final AutoUseSettingsHolder use = hero.getAutoUseSettings();
			final AutoPlaySettingsHolder play = hero.getAutoPlaySettings();
			final Set<Integer> toggles = new HashSet<>();
			Skill stance = null;
			long left = 0;
			for (BuffInfo info : hero.getEffectList().getEffects())
			{
				if (info.getSkill().isToggle())
				{
					toggles.add(info.getSkill().getId());
				}
				else if (hero.isInStance() && (info.getSkill().getAbnormalType() == AbnormalType.TRANSFORM))
				{
					stance = info.getSkill();
					left = info.getTime() * 1000L;
				}
			}
			return new Keep(List.copyOf(use.getAutoSkills()), List.copyOf(use.getAutoActions()), List.copyOf(use.getAutoBuffs()), List.copyOf(use.getAutoSupplyItems()), use.getAutoPotionItem(), use.getAutoManaItem(), play.getAutoPotionPercent(), play.getAutoManaPercent(), play.getOptions(), play.getNextTargetMode(), play.doPickup(), play.isShortRange(), play.isRespectfulHunting(), Set.copyOf(hero.getAutoSoulShot()), hero.getDietMode(), hero.isOfflinePlay(), toggles, stance, System.currentTimeMillis() + left);
		}
		
		void giveBack(Player hero, boolean died)
		{
			final AutoUseSettingsHolder use = hero.getAutoUseSettings();
			final AutoPlaySettingsHolder play = hero.getAutoPlaySettings();
			use.getAutoSkills().clear();
			use.getAutoSkills().addAll(skills);
			use.getAutoActions().clear();
			use.getAutoActions().addAll(actions);
			use.getAutoBuffs().clear();
			use.getAutoBuffs().addAll(buffs);
			use.getAutoSupplyItems().clear();
			use.getAutoSupplyItems().addAll(supplies);
			use.resetSkillOrder();
			use.setAutoPotionItem(potion);
			use.setAutoManaItem(mana);
			play.setAutoPotionPercent(potionPercent);
			play.setAutoManaPercent(manaPercent);
			play.setOptions(options);
			play.setNextTargetMode(target);
			play.setPickup(pickup);
			play.setShortRange(shortRange);
			play.setRespectfulHunting(respectful);
			for (Integer shot : List.copyOf(hero.getAutoSoulShot()))
			{
				if (!shots.contains(shot))
				{
					hero.removeAutoSoulShot(shot);
					hero.sendPacket(new ExAutoSoulShot(shot, 0));
				}
			}
			for (Integer shot : shots)
			{
				// Кончились, пока вёл ИИ: включать нечего.
				final int available = PhantomShotStock.restoreId(hero, shot);
				if (available > 0)
				{
					hero.addAutoSoulShot(available);
					hero.sendPacket(new ExAutoSoulShot(available, 1));
				}
			}
			hero.setDietMode(diet);
			hero.setOfflinePlay(offlinePlay);
			if (!hero.isDead())
			{
				skills(hero, died);
			}
		}
		/** Включённое ИИ гаснет, погашенное им зажигается снова, без каста и платы: хозяин за это уже платил. Снятое смертью не возвращается, а уцелевшее хозяйское (Noblesse Blessing, Salvation) остаётся. */
		private void skills(Player hero, boolean died)
		{
			if (hero.isInStance() && ((stance == null) || !hero.isAffectedBySkill(stance.getId())))
			{
				hero.stopTransformation(true);
			}
			final int left = (int) ((stanceUntil - System.currentTimeMillis()) / 1000);
			if (!died && (stance != null) && (left > 0) && (hero.getTransformation() == null))
			{
				stance.applyEffects(hero, hero, false, left);
			}
			for (BuffInfo info : List.copyOf(hero.getEffectList().getEffects()))
			{
				if (info.getSkill().isToggle() && !toggles.contains(info.getSkill().getId()))
				{
					hero.stopSkillEffects(SkillFinishType.REMOVED, info.getSkill().getId());
				}
			}
			for (int id : died ? Set.<Integer> of() : toggles)
			{
				final Skill skill = hero.getKnownSkill(id);
				// Relax и Chameleon Rest посадили бы его на пять секунд, хоть посреди драки.
				if ((skill != null) && !skill.hasEffectType(EffectType.RELAXING) && !hero.isAffectedBySkill(id))
				{
					skill.applyEffects(hero, hero);
				}
			}
		}

	}
	
	private PhantomAltsDriver()
	{
	}

	/** Свои навыки вместо того, что хозяин поставил в автобой: его список вернёт {@link #restore}. */
	static void prepare(Session session)
	{
		final Player hero = session.hero;
		final List<Integer> auto = hero.getAutoUseSettings().getAutoSkills();
		if (session.skills == null)
		{
			session.skills = new ArrayList<>(auto);
		}
		auto.clear();
		auto.addAll(PhantomHunterOutfit.testQueue(hero, PhantomClassCombos.Mastery.VETERAN));
	}

	static void restore(Session session)
	{
		if (session.skills != null)
		{
			final List<Integer> auto = session.hero.getAutoUseSettings().getAutoSkills();
			auto.clear();
			auto.addAll(session.skills);
			session.skills = null;
		}
	}

	static void halt(Player hero)
	{
		hero.abortAttack();
		hero.abortCast();
		hero.stopMove(null);
		hero.setTarget(null);
		if (!hero.isDead())
		{
			hero.getAI().setIntentionIdle();
		}
	}

	/**
	 * Вести героя, за которым нет хозяина: {@code .pilot} и «оставить с ИИ» (раздел 4.250). Один он живёт как пешка: споты, город, закупка, пати. В пати, куда его привёл хозяин, и пока хозяин
	 * возвращается, помогает по-прежнему ({@link #think}): уйти от своих на другой конец мира он не должен. Под замком сеанса.
	 */
	static void live(Session session, long now)
	{
		final Player hero = session.hero;
		final State state = session.drive;
		if (PhantomGuests.is(hero))
		{
			// Думает общий такт пешек; здесь — только счёт смертей для отчёта.
			if (!hero.isDead())
			{
				state.deadSince = 0;
			}
			else if (state.deadSince == 0)
			{
				state.deadSince = now;
				session.deaths++;
				state.died = true;
			}
			return;
		}
		
		if ((session.incoming == null) && (now >= state.pawnAt) && !hero.isInParty() && !hero.isDead() && !hero.isTeleporting())
		{
			state.pawnAt = now + PAWN_RETRY;
			remember(state, hero);
			// Без клиента автобой Mobius ведёт только тех, кто остался играть офлайн.
			hero.setOfflinePlay(state.keep.offlinePlay() || (hero.getClient() == null));
			if (PhantomHunterManager.getInstance().adoptGuest(hero, session.lock))
			{
				return;
			}
			state.keep.giveBack(hero, state.died);
		}
		think(session, now);
	}
	
	/** С первого же такта, кто бы героя ни вёл: и в пати его бой меняет автобой хозяина. */
	private static void remember(State state, Player hero)
	{
		if (state.keep == null)
		{
			state.keep = Keep.of(hero);
		}
	}

	/** Мозг пешки отпускает героя, настройки — какими их оставил хозяин. Под замком сеанса. */
	static void release(Session session)
	{
		final Player hero = session.hero;
		if (hero == null)
		{
			return;
		}
		final boolean guest = PhantomGuests.is(hero);
		PhantomHunterManager.getInstance().releaseGuest(hero);
		final Keep keep = session.drive.keep;
		if (keep != null)
		{
			session.drive.keep = null;
			if (!guest)
			{
				halt(hero);
			}
			// В пати его вёл прежний мозг, и темп кастов идёт сам по себе, раз в 200 мс.
			PhantomCompanionManager.forgetPace(hero);
			// Раньше настроек: иначе порог пешки лёг бы поверх хозяйского.
			PhantomMageRetreat.forget(hero);
			keep.giveBack(hero, session.drive.died);
			session.drive.died = false;
			if (guest)
			{
				session.anchor = new Location(hero.getX(), hero.getY(), hero.getZ(), hero.getHeading());
			}
		}
	}
	
	static void think(Session session, long now)
	{
		final Player hero = session.hero;
		if (dead(session, hero, now) || hero.isTeleporting())
		{
			return;
		}
		remember(session.drive, hero);
		if ((session.owner != null) && !PhantomHuntersConfig.HUNTER_ALTS_SHOTS && !hero.getAutoSoulShot().isEmpty())
		{
			hero.disableAutoShotsAll();
		}
		final Player owner = session.owner != null ? session.owner : guide(hero);
		if (owner == null)
		{
			alone(session, hero);
			return;
		}
		if (owner.isTeleporting())
		{
			return;
		}
		if ((session.owner == null) && PhantomAlts.unfit(owner))
		{
			// Пати ушла в инстанс или на осаду: без хозяина туда не ходить.
			alone(session, hero);
			return;
		}
		if (session.owner == null)
		{
			// Распадётся пати — охотиться там, где она была, а не бежать через полмира.
			session.anchor = new Location(hero.getX(), hero.getY(), hero.getZ());
		}
		if (hero.calculateDistance3D(owner) > LOST)
		{
			if (session.drive.pilot)
			{
				session.drive.giveBack = true;
				return;
			}
			halt(hero);
			if ((session.owner == null) || PhantomAltsTravel.canCatchUp(session, hero, owner))
			{
				hero.teleToLocation(beside(hero, owner), false);
			}
			return;
		}
		if (risky(session, owner))
		{
			// Лечить и бить рядом с флагнутым значит флагнуться самому.
			if (hero.isCastingNow() || (hero.getAI().getIntention() == Intention.ATTACK) || (hero.getAI().getIntention() == Intention.CAST))
			{
				halt(hero);
			}
			follow(session, hero, owner);
			return;
		}

		final PhantomConstaModel.Role assigned = PhantomConsta.role(hero);
		if ((session.owner != null) && (assigned == PhantomConstaModel.Role.TANK) && session.may(Right.HUNT) && hero.isInParty() &&
			!((owner.getTarget() instanceof Monster boss) && boss.isRaid() && !boss.isInCombat()) && PhantomTactics.professionTaunt(hero, now))
		{
			return;
		}
		final PhantomTemplate.Role role = switch (assigned)
		{
			case HEALER -> PhantomTemplate.Role.HEALER;
			case BUFFER -> PhantomTemplate.Role.BUFFER;
			default -> null;
		};
		if ((role != null) && PhantomSupport.act(hero, owner, role, now))
		{
			return;
		}
		if (hero.isCastingNow())
		{
			return;
		}
		if (session.may(Right.HUNT))
		{
			final Monster enemy = enemy(session, hero, owner);
			if ((enemy != null) && ((role == null) || (hero.getCurrentMpPercent() > 60)))
			{
				if ((session.owner != null) && PhantomHuntersConfig.HUNTER_ALTS_SHOTS)
				{
					ownShots(hero);
				}
				PhantomCompanionManager.fight(hero, enemy);
				return;
			}
		}
		if (hero.getAI().getIntention() == Intention.ATTACK)
		{
			PhantomCompanionManager.calmDown(hero);
		}
		if (session.may(Right.HUNT) && !owner.isInCombat() && PhantomCompanionManager.pickUpNear(hero))
		{
			return;
		}
		follow(session, hero, owner);
	}

	/** Только в помощь хозяину. Общее снабжение пешек меняет также очередь автоумений и банки, сюда оно не подходит. */
	private static void ownShots(Player hero)
	{
		final var weapon = hero.getActiveWeaponItem();
		if (weapon == null)
		{
			return;
		}
		final int shot = PhantomHunterOutfit.shotId(hero);
		final int need = PhantomHunterOutfit.isCaster(hero) ? weapon.getSpiritShotCount() : weapon.getSoulShotCount();
		if ((shot > 0) && (need > 0) && !hero.getAutoSoulShot().contains(shot) && (PhantomHunterOutfit.count(hero, shot) >= need))
		{
			hero.addAutoSoulShot(shot);
			PhantomCompat.rechargeShots(hero);
		}
	}

	/**
	 * @return за кем в пати идти, когда хозяин оставил героя в мире: живой лидер, иначе другой живой игрок, иначе лидер-пешка; {@code null} — сам по себе
	 */
	private static Player guide(Player hero)
	{
		if (!hero.isInParty())
		{
			return null;
		}
		final Player leader = hero.getParty().getLeader();
		if ((leader != hero) && PhantomNear.getInstance().isLive(leader))
		{
			return leader;
		}
		for (Player member : hero.getParty().getMembers())
		{
			if ((member != hero) && PhantomNear.getInstance().isLive(member))
			{
				return member;
			}
		}
		return leader == hero ? null : leader;
	}

	/** Один: охотится рядом с местом, где его оставили, на мобов по силам и отдыхает между боями. */
	private static void alone(Session session, Player hero)
	{
		final State state = session.drive;
		if (hero.isCastingNow())
		{
			return;
		}
		if ((hero.getPvpFlag() != 0) || (hero.getKarma() > 0) || !session.may(Right.HUNT))
		{
			if (hero.getAI().getIntention() == Intention.ATTACK)
			{
				halt(hero);
			}
			return;
		}
		Monster enemy = enemy(session, hero, hero);
		if (enemy == null)
		{
			if (hero.getAI().getIntention() == Intention.ATTACK)
			{
				PhantomCompanionManager.calmDown(hero);
			}
			state.resting = PhantomAltsModel.rests(state.resting, hero.getCurrentHpPercent(), hero.getCurrentMpPercent(), PhantomHunterOutfit.isCaster(hero));
			if (state.resting)
			{
				if (!hero.isSitting() && !hero.isMoving())
				{
					hero.sitDown();
				}
				return;
			}
			if (hero.isSitting())
			{
				hero.standUp();
				return;
			}
			if (PhantomCompanionManager.pickUpNear(hero))
			{
				return;
			}
			if (hero.calculateDistance2D(session.anchor) > ROAM)
			{
				hero.getAI().setIntentionMoveTo(session.anchor);
				return;
			}
			enemy = prey(session, hero);
		}
		if (enemy != null)
		{
			if (hero.isSitting())
			{
				hero.standUp();
				return;
			}
			PhantomCompanionManager.fight(hero, enemy);
		}
	}

	/** Ближайший свободный моб по силам в кругу от места стоянки. */
	private static Monster prey(Session session, Player hero)
	{
		if (hero.isInsideZone(ZoneId.PEACE))
		{
			return null;
		}
		Monster nearest = null;
		double best = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(hero, Monster.class, ROAM))
		{
			final double distance = hero.calculateDistance2D(monster);
			if ((distance < best) && (monster.calculateDistance2D(session.anchor) <= ROAM) && !monster.isRaid() && !monster.isRaidMinion() && !monster.isChampion() && !monster.isInCombat() && (monster.getCurrentHp() >= monster.getMaxHp()) && PhantomAltsModel.fair(hero.getLevel(), monster.getLevel()) && attackable(hero, monster) && GeoEngine.getInstance().canMoveToTarget(hero, monster))
			{
				nearest = monster;
				best = distance;
			}
		}
		return nearest;
	}

	/**
	 * @return мёртв и ждёт: думать не о чем
	 */
	private static boolean dead(Session session, Player hero, long now)
	{
		final State state = session.drive;
		if (!hero.isDead())
		{
			state.deadSince = 0;
			return false;
		}
		if (state.pilot)
		{
			state.giveBack = true;
			return true;
		}
		if (state.deadSince == 0)
		{
			state.deadSince = now;
			session.deaths++;
			state.died = true;
		}
		// На третьей смерти и после двух минут завершаем вызов, даже если уже предложили подъём.
		if ((session.deaths >= DEATHS_MAX) || ((now - state.deadSince) > DEATH_WAIT))
		{
			session.dying = true;
		}
		else if (hero.isReviveRequested() && !hero.isRevivingPet())
		{
			hero.reviveAnswer(1);
			if (!hero.isDead())
			{
				// Герой может погибнуть повторно до следующего шага ИИ.
				state.deadSince = 0;
			}
		}
		return true;
	}

	/** Флаг или карма у героя, хозяина или кого-то в пати. */
	private static boolean risky(Session session, Player owner)
	{
		if (marked(session.hero) || marked(owner))
		{
			return true;
		}
		if (session.hero.isInParty())
		{
			for (Player member : session.hero.getParty().getMembers())
			{
				if (marked(member))
				{
					return true;
				}
			}
		}
		return false;
	}

	private static boolean marked(Player player)
	{
		return (player.getPvpFlag() != 0) || (player.getKarma() > 0);
	}

	/**
	 * Цель хозяина, если он её бьёт, иначе ближайший моб из напавших на своих. Сам драк не начинает.
	 */
	private static Monster enemy(Session session, Player hero, Player owner)
	{
		if (hero.isInsideZone(ZoneId.PEACE))
		{
			return null;
		}
		final WorldObject target = owner.getTarget();
		if ((target instanceof Monster monster) && fights(owner, monster) && (hero.calculateDistance2D(monster) <= ASSIST) && attackable(hero, monster) && !foreign(monster, hero, owner))
		{
			return monster;
		}
		Monster nearest = null;
		double best = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(hero, Monster.class, SIGHT))
		{
			final double distance = hero.calculateDistance2D(monster);
			if ((distance < best) && (monster.isInCombat() || (monster.getAI().getIntention() == Intention.ATTACK)) && ours(PhantomHunterOutfit.victimOf(monster), hero, owner) && attackable(hero, monster))
			{
				nearest = monster;
				best = distance;
			}
		}
		return nearest;
	}

	/** Хозяин именно бьёт выбранного моба, а не просто щёлкнул по нему. */
	private static boolean fights(Player owner, Monster monster)
	{
		final Intention intention = owner.getAI().getIntention();
		return (intention == Intention.ATTACK) || (intention == Intention.CAST) || owner.isCastingNow() || (owner.isInCombat() && (monster.getCurrentHp() < monster.getMaxHp()));
	}

	private static boolean attackable(Player hero, Monster monster)
	{
		return (!monster.isRaid() || monster.isInCombat()) && !monster.isAlikeDead() && !monster.isFakePlayer() && monster.isAutoAttackable(hero) && !monster.isInsideZone(ZoneId.PEACE) && GeoEngine.getInstance().canSeeTarget(hero, monster);
	}

	private static boolean ours(WorldObject victim, Player hero, Player owner)
	{
		return (victim instanceof Player player) && ((player == hero) || (player == owner) || (hero.isInParty() && hero.getParty().containsPlayer(player)));
	}

	private static boolean foreign(Monster monster, Player hero, Player owner)
	{
		final WorldObject victim = PhantomHunterOutfit.victimOf(monster);
		return (victim instanceof Player) && !ours(victim, hero, owner);
	}

	private static void follow(Session session, Player hero, Player owner)
	{
		final State state = session.drive;
		if (hero.calculateDistance2D(owner) <= SETTLED)
		{
			state.stuck = 0;
			return;
		}
		if (hero.isSitting())
		{
			hero.standUp();
			return;
		}
		state.stuck = (Math.abs(hero.getX() - state.lastX) + Math.abs(hero.getY() - state.lastY)) < 20 ? state.stuck + 1 : 0;
		state.lastX = hero.getX();
		state.lastY = hero.getY();
		if (state.stuck >= STUCK)
		{
			state.stuck = 0;
			if (state.pilot)
			{
				state.giveBack = true;
				return;
			}
			if ((session.owner == null) || PhantomAltsTravel.canCatchUp(session, hero, owner))
			{
				hero.teleToLocation(beside(hero, owner), false);
			}
			return;
		}
		hero.setRunning();
		hero.getAI().setIntentionMoveTo(beside(hero, owner));
	}

	/** Рядом с хозяином с той стороны, откуда идёт сам: внутрь хозяина не встаёт. */
	private static Location beside(Player hero, Player owner)
	{
		final double angle = Math.atan2(hero.getY() - owner.getY(), hero.getX() - owner.getX());
		return GeoEngine.getInstance().getValidLocation(owner, new Location(owner.getX() + (int) (Math.cos(angle) * 80), owner.getY() + (int) (Math.sin(angle) * 80), owner.getZ()));
	}
}