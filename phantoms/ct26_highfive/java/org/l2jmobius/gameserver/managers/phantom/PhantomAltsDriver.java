package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Right;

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

	static void think(Session session, long now)
	{
		final Player hero = session.hero;
		if (dead(session, hero, now) || hero.isTeleporting())
		{
			return;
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
			hero.teleToLocation(beside(hero, owner), false);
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

		final PhantomTemplate.Role role = switch (PhantomConsta.role(hero))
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
		}
		if (hero.isReviveRequested() && !hero.isRevivingPet())
		{
			hero.reviveAnswer(1);
		}
		else if (((now - state.deadSince) > DEATH_WAIT) || (session.deaths >= DEATHS_MAX))
		{
			session.dying = true;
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
		return !monster.isAlikeDead() && !monster.isFakePlayer() && monster.isAutoAttackable(hero) && !monster.isInsideZone(ZoneId.PEACE) && GeoEngine.getInstance().canSeeTarget(hero, monster);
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
			hero.teleToLocation(beside(hero, owner), false);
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