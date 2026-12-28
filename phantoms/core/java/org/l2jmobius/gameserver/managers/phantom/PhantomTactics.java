// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.world.X10World;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: тактика охотника по классу в бою (мозги под каждый класс, docs/PHANTOMS.md, раздел 4.38). Поверх AutoPlay, на каче и в пати:
 * <ul>
 * <li>танк в пати держит агро — моба, который бьёт товарища, перетягивает Aggression (28) или Aura of Hate (18);</li>
 * <li>лучник и маг держат дистанцию — моб бьёт вплотную, а сам быстрее моба: отбежать на {@value #KITE_DISTANCE} и бить с расстояния (с медленным не бегать — догонит);</li>
 * <li>маг держит ману — садится отдыхать раньше воинов (порог — в {@code PhantomHunterManager.rest});</li>
 * <li>Soul Breaker копит души и ставит метку ({@link PhantomSouls}); за ключами — отход мага от пачки ({@link PhantomMageRetreat}) и удары по площади
 * ({@link PhantomAreaSkills}).</li>
 * </ul>
 */
final class PhantomTactics
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTactics.class.getName());

	/** Перетянуть агро: Aggression — один моб, Aura of Hate — все вокруг танка. */
	private static final int AGGRESSION = 28;
	private static final int AURA_OF_HATE = 18;
	private static final int AURA_RANGE = 200;
	/** Товарищ дальше этого от танка — не его забота. */
	private static final int GUARD_RANGE = 900;
	/** Мобы, бьющие товарища, — в этом радиусе от него. */
	private static final int THREAT_RANGE = 400;
	/** Отбежать на столько; сам быстрее моба хотя бы на столько — иначе догонит. */
	private static final int KITE_DISTANCE = 400;
	/** Нанятый напарник сохраняет дистанцию поддержки и доступный проход к лидеру. */
	private static final int PARTY_KITE_RANGE = 600;
	private static final int KITE_SPEED_EDGE = 15;
	/** Бьёт вплотную — ближе этого (соперник на дуэли, {@link #kiteFrom}). */
	private static final int MELEE_RANGE = 150;
	/** Отбегает не чаще раза в столько: между отходами — бьёт. */
	private static final long KITE_GAP = 4000;
	/** Отход длится до столько ({@link #kiting}): {@value #KITE_DISTANCE} при беге около 200 — две секунды. */
	private static final long KITE_STEP = 2500;
	/** Строка лога о тактике — не чаще раза в столько на охотника. */
	private static final long NOTE_GAP = 60000;

	private static final Map<Integer, Long> LAST_KITE = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> LAST_NOTE = new ConcurrentHashMap<>();

	private PhantomTactics()
	{
	}

	/**
	 * Тик охотника в бою.
	 * @param brawl дерётся с игроком
	 * @return {@code true} — взял управление на этот тик (кастует агро, отбегает)
	 */
	static boolean tick(Player player, PhantomTemplate template, long now, boolean brawl)
	{
		if ((template == null) || player.isDead() || player.isSitting())
		{
			return false;
		}
		// Очередь автобоя меняется и посреди каста; отход с ключом каст может бросить.
		PhantomAreaSkills.tick(player);
		PhantomClassCards.tick(player, now);
		if (PhantomClassCards.stance(player, now, brawl))
		{
			return true;
		}
		if (PhantomClassCards.escapes(player, now))
		{
			return true;
		}
		if (player.isCastingNow())
		{
			return PhantomClassCards.buffing(player) || (template.getRole() != PhantomTemplate.Role.TANK) && PhantomMageRetreat.applies(player) && PhantomMageRetreat.act(player, now);
		}
		// Спойлер (HunterSpoil): спойл цели и свип своего трупа — раньше прочей тактики.
		if (PhantomSpoil.tick(player, now))
		{
			return true;
		}
		if (template.getRole() == PhantomTemplate.Role.TANK)
		{
			return PhantomClassCards.lastStand(player) || taunt(player, now) || PhantomClassCards.act(player, now, brawl);
		}
		return kite(player, now) || PhantomSouls.tick(player, now) || PhantomClassCards.act(player, now, brawl);
	}

	static boolean tick(Player player, PhantomTemplate template, long now)
	{
		return tick(player, template, now, false);
	}

	/**
	 * Танк: моб бьёт товарища по пати — перетянуть на себя.
	 */
	private static boolean taunt(Player tank, long now)
	{
		if (!tank.isInParty())
		{
			return false;
		}
		for (Player member : tank.getParty().getMembers())
		{
			if ((member == tank) || member.isDead() || (tank.calculateDistance2D(member) > GUARD_RANGE))
			{
				continue;
			}
			for (Monster monster : World.getVisibleObjectsInRange(member, Monster.class, THREAT_RANGE))
			{
				if (monster.isAlikeDead() || (PhantomHunterOutfit.victimOf(monster) != member))
				{
					continue;
				}
				final Skill aura = usable(tank, AURA_OF_HATE);
				final Skill skill = (aura != null) && (tank.calculateDistance2D(monster) <= AURA_RANGE) ? aura : usable(tank, AGGRESSION);
				if (skill == null)
				{
					return false;
				}
				tank.setTarget(skill == aura ? tank : monster);
				if (!PhantomCompat.useMagic(tank, skill, false, false))
				{
					return false;
				}
				note(tank, "pulls " + monster.getName() + " off " + member.getName() + " (" + skill.getName() + ")", now);
				return true;
			}
		}
		return false;
	}

	/** Танк и Виртуоз из каталога защищают пати своими короткими умениями. */
	static boolean tauntForProfession(Player tank, PhantomTemplate template, long now)
	{
		return (template.getProfession() != null) && ((template.getRole() == PhantomTemplate.Role.TANK) ||
			(tank.getPlayerClass().getId() == 100)) && professionTaunt(tank, now);
	}

	static boolean professionTaunt(Player tank, long now)
	{
		if (tank.isSitting() || tank.isCastingNow() || tank.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		final var party = tank.getParty();
		if (party == null)
		{
			return false;
		}
		// Виртуоз заменяет танка, если в пати нет живого танка в том же мире.
		if (tank.getPlayerClass().getId() == 100)
		{
			for (Player ally : party.getMembers())
			{
				if ((ally != tank) && !ally.isAlikeDead() && (ally.getInstanceId() == tank.getInstanceId()) &&
					(ProfessionCompanionCatalog.accountRole(ally) == PhantomTemplate.Role.TANK))
				{
					return false;
				}
			}
		}
		// Сначала короткая защита группы и самого танка по фактическим угрозам.
		if (PhantomSupport.situationalCombatBuff(tank, null, now))
		{
			return true;
		}
		if (tank.getCurrentHpPercent() < 75)
		{
			for (Monster threat : World.getVisibleObjectsInRange(tank, Monster.class, GUARD_RANGE))
			{
				if (!threat.isAlikeDead() && (threat.getInstanceId() == tank.getInstanceId()) &&
					(PhantomHunterOutfit.victimOf(threat) == tank) && PhantomCompanionManager.fighting(threat) &&
					PhantomSupport.situationalCombatBuff(tank, threat, now))
				{
					return true;
				}
			}
		}
		final Skill aggression = usable(tank, AGGRESSION);
		// В Essence Божественный Храмовник провоцирует врагов Приманкой (87824 → 87825).
		final Skill skill = aggression != null ? aggression : usable(tank, 87824);
		if (skill == null)
		{
			return false;
		}
		final boolean decoy = skill.getId() == 87824;
		final int castRange = decoy ? 300 : skill.getCastRange();
		if (castRange <= 0)
		{
			return false;
		}
		final Player leader = party.getLeader();
		// Приоритет — сам РБ, затем его охрана и обычные мобы.
		final var enemies = new ArrayList<>(World.getVisibleObjectsInRange(tank, Monster.class, castRange));
		enemies.sort(Comparator.comparing(Monster::isRaid).reversed().thenComparing(Monster::isRaidMinion));
		final Monster danger = PersonalTank.professionEnemy(tank);
		if ((danger != null) && enemies.remove(danger))
		{
			int index = 0;
			while ((index < enemies.size()) && enemies.get(index).isRaid() && !enemies.get(index).isRaidMinion())
			{
				index++;
			}
			enemies.add(index, danger);
		}
		for (Monster monster : enemies)
		{
			if (monster.isAlikeDead() || monster.isFakePlayer() || (monster.getInstanceId() != tank.getInstanceId()) ||
				!monster.isAutoAttackable(tank) || monster.isInsideZone(ZoneId.PEACE) || !tank.isInsideRadius3D(monster, castRange) ||
				!GeoEngine.getInstance().canSeeTarget(tank, monster) ||
				(X10World.inPveEvent(tank) && !X10World.pveEnemy(tank, monster)))
			{
				continue;
			}
			final Player victim = PhantomHunterOutfit.victimOf(monster) instanceof Player ally ? ally : null;
			// Приказ атаковать босса позволяет танку начать бой провокацией.
			final boolean opening = monster.isRaid() && !monster.isRaidMinion() && !monster.isInCombat() && (leader != null) && (leader.getTarget() == monster) &&
				(((leader.getAI().getIntention() == Intention.ATTACK) && (PhantomCompat.attackTarget(leader) == monster)) ||
				((leader.getAI().getIntention() == Intention.CAST) && (leader.getAI().getCastTarget() == monster)));
			final boolean threatened = PhantomCompanionManager.fighting(monster) && (victim != null) &&
				(victim != tank) && !victim.isAlikeDead() && party.containsPlayer(victim) &&
				((PersonalRoles.of(victim) != PhantomTemplate.Role.TANK) || PersonalTank.rescues(victim.getCurrentHpPercent(), tank.getCurrentHpPercent()));
			if (!opening && !threatened)
			{
				continue;
			}
			final var previousTarget = tank.getTarget();
			tank.setTarget(decoy ? tank : monster);
			if (PhantomCompat.useMagic(tank, skill, false, false))
			{
				note(tank, (opening ? "opens " + monster.getName() : "pulls " + monster.getName() + " off " + victim.getName()) + " (" + skill.getName() + ")", now);
				return true;
			}
			tank.setTarget(previousTarget);
		}
		return false;
	}

	/**
	 * Лучник или маг: моб бьёт вплотную, а сам быстрее — отбежать от него и бить с расстояния.
	 */
	private static boolean kite(Player player, long now)
	{
		if (PhantomMageRetreat.applies(player))
		{
			return PhantomMageRetreat.act(player, now);
		}
		// Когда отходить, пешка могла перенять у живого ({@link PhantomStyle}).
		if (!PhantomStyle.retreats(player, ranged(player)))
		{
			return false;
		}
		final Monster attacker = PhantomHunterOutfit.meleeAttacker(player);
		return (attacker != null) && away(player, attacker, now);
	}

	/**
	 * Лучник или маг на дуэли ({@link PhantomDuel}) и на стадионе: соперник-воин бьёт вплотную, а сам быстрее — отбежать. Soul Breaker здесь же ставит метку.
	 * @return {@code true} — занят
	 */
	static boolean kiteFrom(Player player, Creature attacker, long now)
	{
		if (PhantomSouls.mark(player, attacker, now))
		{
			return true;
		}
		if ((!isBow(player) && !PhantomHunterOutfit.isCaster(player)) || (player.calculateDistance2D(attacker) > MELEE_RANGE))
		{
			return false;
		}
		if ((attacker instanceof Player) && (isBow((Player) attacker) || PhantomHunterOutfit.isCaster((Player) attacker)))
		{
			return false;
		}
		return away(player, attacker, now);
	}

	/**
	 * Отход в пати (2026-11-04; автор: маг должен убегать от мобов, когда его бьют). Тот же {@link #kite}, но с тика напарника и между кастами
	 * ({@code PhantomCompanionManager}): {@link #tick} при касте тактику пропускает, а в пати маг кастует почти без пауз, и отход почти не срабатывал.
	 * Лучник, маг и саппорт с атакующими скиллами ({@link PhantomHunterOutfit#isCaster}); от медленного моба, как и на споте, не бегает.
	 * @return отбегает
	 */
	static boolean peel(Player player, long now)
	{
		return !player.isDead() && !player.isCastingNow() && !player.isSitting() && kite(player, now);
	}

	/**
	 * Охотник сейчас отбегает ({@link #away}). Тик напарника в пати (раз в секунду) кастом по цели сбивал отход, и маг стоял под ударами (2026-11-04):
	 * пока идёт отход, напарник его не трогает.
	 * @return отбегает
	 */
	static boolean kiting(Player player, long now)
	{
		return player.isMoving() && ((now - LAST_KITE.getOrDefault(player.getObjectId(), 0L)) < KITE_STEP);
	}

	/**
	 * Отбежать от {@code attacker} на {@value #KITE_DISTANCE}, если сам быстрее и есть куда (геодата).
	 */
	private static boolean away(Player player, Creature attacker, long now)
	{
		if ((now - LAST_KITE.getOrDefault(player.getObjectId(), 0L)) < KITE_GAP)
		{
			return false;
		}
		if (player.getRunSpeed() < (attacker.getRunSpeed() + KITE_SPEED_EDGE))
		{
			return false;
		}

		final double dx = player.getX() - attacker.getX();
		final double dy = player.getY() - attacker.getY();
		final double length = Math.max(1, Math.hypot(dx, dy));
		final int x = player.getX() + (int) ((dx / length) * KITE_DISTANCE);
		final int y = player.getY() + (int) ((dy / length) * KITE_DISTANCE);
		final int z = GeoEngine.getInstance().getHeight(x, y, player.getZ());
		if ((Math.abs(z - player.getZ()) > 150) || !PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), x, y, z, player.getInstanceId()))
		{
			return false;
		}
		if (!onLeash(player, x, y, z))
		{
			return false;
		}
		backOff(player, new Location(x, y, z), now);
		note(player, "keeps distance from " + attacker.getName() + " (" + (int) player.getRunSpeed() + " vs " + (int) attacker.getRunSpeed() + ")", now);
		return true;
	}

	/**
	 * Напарник по профессии отходит не дальше {@value #PARTY_KITE_RANGE} от того, за кем ходит, и только туда, откуда к нему есть проход. Остальных это не держит.
	 * @return в эту точку отходить можно
	 */
	static boolean onLeash(Player player, int x, int y, int z)
	{
		final Player leader = PhantomCompanionManager.getInstance().professionAnchor(player);
		return (leader == null) || ((Math.hypot(x - leader.getX(), y - leader.getY()) <= PARTY_KITE_RANGE) && (Math.abs(z - leader.getZ()) <= 150)
			&& PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), leader.getX(), leader.getY(), leader.getZ(), x, y, z, player.getInstanceId()));
	}

	/** Отойти в точку; {@link #kiting} знает, что пешка в пути. */
	static void backOff(Player player, Location to, long now)
	{
		LAST_KITE.put(player.getObjectId(), now);
		player.abortAttack();
		player.setRunning();
		player.getAI().setIntentionMoveTo(to);
	}

	/** Бьёт издалека: лучник или маг. */
	static boolean ranged(Player player)
	{
		return isBow(player) || PhantomHunterOutfit.isCaster(player);
	}

	static boolean isBow(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return (weapon != null) && weapon.isWeapon() && ((weapon.getTemplate().getItemType() == WeaponType.BOW) || PhantomCompat.isCrossbow(weapon.getTemplate().getItemType()));
	}

	/** @return скилл, если выучен, не на откате и хватает маны */
	static Skill usable(Player player, int skillId)
	{
		final Skill skill = player.getKnownSkill(PhantomCompat.professionSkillId(player, skillId));
		return (skill == null) || player.isSkillDisabled(skill) || (player.getCurrentMp() < (player.getStat().getMpConsume(skill) + player.getStat().getMpInitialConsume(skill))) ? null : skill;
	}

	static void note(Player player, String what, long now)
	{
		final Long last = LAST_NOTE.get(player.getObjectId());
		if ((last == null) || ((now - last) >= NOTE_GAP))
		{
			LAST_NOTE.put(player.getObjectId(), now);
			LOGGER.info(PhantomTactics.class.getSimpleName() + ": " + player.getName() + " " + what + ".");
		}
	}
}
