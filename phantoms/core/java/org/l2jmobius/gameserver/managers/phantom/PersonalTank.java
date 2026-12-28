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
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: напарник-танк держит мобов на себе (docs/PHANTOMS.md, «Напарники всех ролей»). Умения те же, что у охотника-танка ({@link PhantomTactics}):
 * Aggression по одному мобу и Aura of Hate по всем вокруг. Отличия: сперва снимает моба с лекаря, затем с мага и барда, потом с остальных, и сам
 * бьёт того, кого снимает, пока агро в откате; Aura of Hate — только когда вокруг одни мобы, что уже дерутся с пати: чужих и спящих не цепляет.
 */
final class PersonalTank
{
	private static final Logger LOGGER = Logger.getLogger(PersonalTank.class.getName());

	private static final int AGGRESSION = 28;
	private static final int AURA_OF_HATE = 18;
	static final int AURA_RANGE = 200;
	/** Мобы дальше этого от танка — не его забота. */
	private static final int GUARD_RANGE = 900;
	/** Мобов другого танка не трогает, пока у того HP не ниже стольких процентов. */
	static final int TANK_IN_TROUBLE = 40;
	private static final long NOTE_GAP = 60000;
	private static final Map<Integer, Long> LAST_NOTE = new ConcurrentHashMap<>();

	/** Кого бьёт моб: меньше — важнее снять. */
	enum Victim
	{
		HEALER,
		CASTER,
		OTHER
	}

	enum Move
	{
		NONE,
		AURA,
		SINGLE
	}

	/** Моб, который бьёт кого-то из пати, кроме танка. */
	record Threat(Victim victim, double distance)
	{
	}

	private PersonalTank()
	{
	}

	static boolean guards(Player phantom, PhantomTemplate template)
	{
		return (template.getRole() == PhantomTemplate.Role.TANK) && PersonalCompanions.personal(template) && (template.getProfession() == null) && phantom.isInParty() && !phantom.isInsideZone(ZoneId.PEACE);
	}

	/**
	 * Перетянуть моба на себя.
	 * @return начал каст
	 */
	static boolean tick(Player tank, PhantomTemplate template, long now)
	{
		if (!guards(tank, template) || tank.isSitting() || tank.isCastingNow())
		{
			return false;
		}
		final List<Monster> monsters = new ArrayList<>();
		final List<Threat> threats = threats(tank, monsters, false);
		if (threats.isEmpty())
		{
			return false;
		}

		final Skill single = usable(tank, AGGRESSION);
		final Skill aura = usable(tank, AURA_OF_HATE);
		final int range = single == null ? 0 : Math.max(0, tank.getMagicalAttackRange(single));
		final int first = first(threats, single == null ? AURA_RANGE : range);
		final Move move = move(threats, aura != null, single != null, first, (aura != null) && strangersNear(tank));
		if (move == Move.NONE)
		{
			return false;
		}
		final Skill skill = move == Move.AURA ? aura : single;
		final Monster monster = monsters.get(Math.max(0, first));
		final WorldObject previous = tank.getTarget();
		tank.setTarget(move == Move.AURA ? tank : monster);
		if (!PhantomCompat.useMagic(tank, skill, false, false))
		{
			tank.setTarget(previous);
			return false;
		}
		note(tank, monster, skill, now);
		return true;
	}

	/**
	 * Кого танку бить: моба, который бьёт лекаря, мага или барда. Остальных выбирает обычный напарник.
	 * @return моб или {@code null}
	 */
	static Monster enemy(Player tank)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(tank.getName());
		if ((template == null) || !guards(tank, template))
		{
			return null;
		}
		final List<Monster> monsters = new ArrayList<>();
		final List<Threat> threats = threats(tank, monsters, false);
		final int first = first(threats, GUARD_RANGE);
		return (first < 0) || (threats.get(first).victim() == Victim.OTHER) ? null : monsters.get(first);
	}

	/**
	 * Кого ДД или танку по профессии бить первым: моба, который бьёт лекаря, бафера или мага.
	 * @return моб или {@code null}
	 */
	static Monster professionEnemy(Player phantom)
	{
		final PhantomTemplate.Role role = PersonalRoles.of(phantom);
		if (!phantom.isInParty() || phantom.isInsideZone(ZoneId.PEACE) || ((role != PhantomTemplate.Role.TANK) && (role != PhantomTemplate.Role.DAMAGE) && (phantom.getPlayerClass().getId() != 100)))
		{
			return null;
		}
		final List<Monster> monsters = new ArrayList<>();
		final List<Threat> threats = threats(phantom, monsters, true);
		final int first = first(threats, GUARD_RANGE);
		return (first < 0) || (threats.get(first).victim() == Victim.OTHER) ? null : monsters.get(first);
	}

	/**
	 * Кого обычному ДД снять с лекаря или бафера, когда танка рядом нет. С рейдового босса ради этого не уходят.
	 * @param owner кто командует: бьёт он босса — помощи нет
	 * @return ближайший такой моб или {@code null}
	 */
	static Monster rescue(Player fighter, Player owner)
	{
		if (!fighter.isInParty() || fighter.isInsideZone(ZoneId.PEACE) || (PersonalRoles.of(fighter) != PhantomTemplate.Role.DAMAGE) || ((owner.getTarget() instanceof Monster target) && target.isRaid()))
		{
			return null;
		}
		for (Player member : fighter.getParty().getMembers())
		{
			if ((member != fighter) && !member.isAlikeDead() && (PersonalRoles.of(member) == PhantomTemplate.Role.TANK) && (member.getInstanceId() == fighter.getInstanceId()) && (member.calculateDistance3D(fighter) <= GUARD_RANGE))
			{
				return null;
			}
		}
		final List<Monster> monsters = new ArrayList<>();
		final List<Threat> threats = threats(fighter, monsters, false);
		Monster nearest = null;
		double best = Double.MAX_VALUE;
		for (int i = 0; i < monsters.size(); i++)
		{
			if ((threats.get(i).distance() < best) && (PhantomCompat.attackTarget(monsters.get(i)) instanceof Player victim) && support(PersonalRoles.of(victim)))
			{
				nearest = monsters.get(i);
				best = threats.get(i).distance();
			}
		}
		return nearest;
	}

	static boolean support(PhantomTemplate.Role role)
	{
		return (role == PhantomTemplate.Role.HEALER) || (role == PhantomTemplate.Role.BUFFER);
	}

	/**
	 * Самый важный моб из тех, до кого достаёт: по жертве, затем ближайший.
	 * @return номер или -1
	 */
	static int first(List<Threat> threats, double range)
	{
		int best = -1;
		for (int i = 0; i < threats.size(); i++)
		{
			final Threat threat = threats.get(i);
			if (threat.distance() > range)
			{
				continue;
			}
			final Threat old = best < 0 ? null : threats.get(best);
			if ((old == null) || (threat.victim().ordinal() < old.victim().ordinal()) || ((threat.victim() == old.victim()) && (threat.distance() < old.distance())))
			{
				best = i;
			}
		}
		return best;
	}

	/**
	 * Чем снимать: двое и больше рядом и чужих вокруг нет — Aura of Hate, иначе по одному; Aggression в откате — Aura of Hate и ради одного.
	 * @param first кого снимать первым ({@link #first}); -1 — до него не достать
	 * @param strangers рядом спящие или чужие мобы
	 */
	static Move move(List<Threat> threats, boolean aura, boolean single, int first, boolean strangers)
	{
		final long near = threats.stream().filter(threat -> threat.distance() <= AURA_RANGE).count();
		if (aura && !strangers && ((near >= 2) || ((near == 1) && !single)))
		{
			return Move.AURA;
		}
		return single && (first >= 0) ? Move.SINGLE : Move.NONE;
	}

	/**
	 * @param profession напарник по профессии: держится лидера пати и отвечает и на того, кто бьёт умениями; обычному моб нужен именно в атаке — уходящих не трогаем
	 */
	private static List<Threat> threats(Player tank, List<Monster> monsters, boolean profession)
	{
		final List<Threat> threats = new ArrayList<>();
		final Party party = tank.getParty();
		if (party == null)
		{
			return threats;
		}
		final Player leader = party.getLeader();
		if (profession && ((leader == null) || (leader.getInstanceId() != tank.getInstanceId()) || (tank.calculateDistance3D(leader) > GUARD_RANGE)))
		{
			return threats;
		}
		for (Monster monster : World.getVisibleObjectsInRange(tank, Monster.class, GUARD_RANGE))
		{
			if (monster.isAlikeDead() || monster.isFakePlayer() || (monster.getInstanceId() != tank.getInstanceId()) ||
				(profession ? !PhantomCompanionManager.fighting(monster) || (leader.calculateDistance3D(monster) > GUARD_RANGE) : monster.getAI().getIntention() != Intention.ATTACK))
			{
				continue;
			}
			final WorldObject target = profession ? PhantomHunterOutfit.victimOf(monster) : PhantomCompat.attackTarget(monster);
			if (!(target instanceof Player victim) || (victim == tank) || victim.isAlikeDead() || !party.containsPlayer(victim) || !monster.isAutoAttackable(tank) || monster.isInsideZone(ZoneId.PEACE) || !GeoEngine.getInstance().canSeeTarget(tank, monster))
			{
				continue;
			}
			if ((PersonalRoles.of(victim) == PhantomTemplate.Role.TANK) && !rescues(percent(victim), percent(tank)))
			{
				continue;
			}
			monsters.add(monster);
			threats.add(new Threat(victimOf(victim), tank.calculateDistance2D(monster)));
		}
		return threats;
	}

	/**
	 * Моб бьёт другого танка: держать его — работа того, иначе двое снимали бы моба друг у друга без конца. Выручает, только когда тому плохо, а самому лучше.
	 * @param other HP другого танка, %
	 * @param own своё HP, %
	 */
	static boolean rescues(double other, double own)
	{
		return (other < TANK_IN_TROUBLE) && (own >= TANK_IN_TROUBLE);
	}

	private static double percent(Player player)
	{
		return (player.getCurrentHp() * 100) / Math.max(1, player.getMaxHp());
	}

	private static Victim victimOf(Player victim)
	{
		final PhantomTemplate.Role role = PersonalRoles.of(victim);
		return role == PhantomTemplate.Role.HEALER ? Victim.HEALER : (role == PhantomTemplate.Role.BUFFER) || PhantomHunterOutfit.caster(victim) ? Victim.CASTER : Victim.OTHER;
	}

	/** Рядом моб, который с пати не дерётся: спит или бьёт чужого. */
	private static boolean strangersNear(Player tank)
	{
		final Party party = tank.getParty();
		for (Monster monster : World.getVisibleObjectsInRange(tank, Monster.class, AURA_RANGE))
		{
			if (monster.isAlikeDead())
			{
				continue;
			}
			final Creature target = monster.getAI().getIntention() == Intention.ATTACK ? PhantomCompat.attackTarget(monster) : null;
			final Player victim = target == null ? null : target.asPlayer();
			if ((victim == null) || !party.containsPlayer(victim))
			{
				return true;
			}
		}
		return false;
	}

	private static Skill usable(Player player, int skillId)
	{
		return PhantomTactics.usable(player, skillId);
	}

	private static void note(Player tank, Monster monster, Skill skill, long now)
	{
		final Long last = LAST_NOTE.get(tank.getObjectId());
		if ((last == null) || ((now - last) >= NOTE_GAP))
		{
			LAST_NOTE.put(tank.getObjectId(), now);
			LOGGER.info(PersonalTank.class.getSimpleName() + ": " + tank.getName() + " pulls " + monster.getName() + " with " + skill.getName() + ".");
		}
	}
}
