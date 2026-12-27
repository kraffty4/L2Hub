package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * Мага, лучника или лекаря бьют вплотную (ключ {@code HunterMageRetreat}): сперва придержать моба умением, если такое есть, иначе отойти и бить с расстояния.
 * Усыпляет, замедляет и держит лишних, а не того, кого бьёт сам. Отходит, только если мобы медленнее или связаны, и только в пустое место: не в воду, не к другим
 * агрессивным, не сквозь стену. В пати с танком отходит к танку. За один бой — не больше {@value #LIMIT} отходов, дальше отбивается. Без ключа работает прежний
 * отход {@code PhantomTactics.kite}. Лекарь вяжет мобов, только когда лечить некого. Осторожные споты ({@link PhantomHardSpots}) решают раньше и своих отходов не теряют.
 */
final class PhantomMageRetreat
{
	/** Отходов за бой; бой кончился — мобов на нём нет {@value #QUIET} мс. */
	private static final int LIMIT = 3;
	private static final long QUIET = 12000;
	/** Между отходами бьёт, иначе моб не умрёт никогда. */
	private static final long RUN_GAP = 5000;
	private static final long CONTROL_GAP = 5000;
	/** Попыток связать одного моба: устоял или замедлен чем-то посильнее — дальше ману на него не тратит. */
	private static final int TRIES = 2;
	/** Дольше этого не бежит: застрял. */
	private static final long HOLD = 3000;
	/** Моб бьёт столько, а каст всё не кончается, — каст бросает. Двое сразу или мало HP — бросает не раздумывая. */
	private static final long PATIENCE = 3000;
	private static final double LOW_HP = 0.6;
	/** Дольше вплотную не докастовать: собьют. Sleep (10 секунд) сюда проходит лишь у очень быстрых, поэтому лишнего чаще замедляет. */
	private static final int CONTROL_CAST = 3000;
	/** Кто-то в пати ниже — лекарь лечит, а не вяжет и каста не бросает; товарищ при смерти — и не бежит. */
	private static final double HURT = 0.75;
	private static final double DYING = 0.5;
	private static final int HEAL_RANGE = 1000;

	private static final int MELEE = 150;
	private static final int SIGHT = 1100;
	private static final int STEP = 450;
	private static final int SPEED_EDGE = 15;
	/** Запас к радиусу агра чужого моба в точке отхода. */
	private static final int AGGRO_MARGIN = 100;
	private static final int TANK_NEAR = 250;
	private static final int TANK_FAR = 1200;
	private static final double[] TURNS =
	{
		0,
		Math.PI / 4,
		-Math.PI / 4,
		Math.PI / 2,
		-Math.PI / 2
	};
	/** По имени: перечисления у хроник разные. Сон снимает первый же удар, поэтому он только для лишних. */
	private static final String SLEEP = "SLEEP";
	private static final Set<String> HOLDS = Set.of("ROOT_MAGICALLY", "ROOT_PHYSICALLY", "SPEED_DOWN", "STUN", "PARALYZE");

	private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

	private static final class State
	{
		private final WeakReference<Player> owner;
		private int steps;
		private long lastRun;
		private long lastControl;
		private long holdUntil;
		private long hitSince;
		private long quietSince;
		private WeakReference<WorldObject> target;
		/** Умение, которым вяжет: пока кастует именно его, каст не бросает. */
		private int controlling;
		/** Порог хилки до боя; 0 — не повышен. */
		private int potion;
		private final Map<Integer, Integer> tries = new HashMap<>();

		State(Player player)
		{
			owner = new WeakReference<>(player);
		}
	}

	/** Моб, который бьёт вплотную. */
	record Hitter(double speed, boolean held, boolean current)
	{
	}

	enum Act
	{
		NONE,
		CONTROL,
		RUN
	}

	private PhantomMageRetreat()
	{
	}

	/** @return этой пешкой правит новый отход: ключ включён, а она бьёт издалека или лечит */
	static boolean applies(Player player)
	{
		return PhantomHuntersConfig.HUNTER_MAGE_RETREAT && (PhantomTactics.isBow(player) || PhantomHunterOutfit.caster(player));
	}

	/**
	 * Тик пешки в бою, в том числе посреди каста.
	 * @return занята: отходит или связывает моба
	 */
	static boolean act(Player player, long now)
	{
		final List<Monster> near = attackers(player);
		if (near.isEmpty() && !STATES.containsKey(player.getObjectId()))
		{
			return false;
		}
		// При следующем входе id тот же, а персонаж и бой уже другие.
		final State state = STATES.compute(player.getObjectId(), (id, old) ->
		{
			if ((old != null) && (old.owner.get() == player))
			{
				return old;
			}
			return near.isEmpty() ? null : new State(player);
		});
		if (state == null)
		{
			return false;
		}
		if (state.holdUntil > 0)
		{
			if (player.isMoving() && (now < state.holdUntil))
			{
				return true;
			}
			// Дошёл: бить того же, кого бил.
			state.holdUntil = 0;
			final WeakReference<WorldObject> previous = state.target;
			final WorldObject target = previous == null ? null : previous.get();
			state.target = null;
			if ((target instanceof Monster) && !((Monster) target).isAlikeDead())
			{
				player.setTarget(target);
			}
			return false;
		}
		if (near.isEmpty())
		{
			state.hitSince = 0;
			calm(player, state);
			if (state.quietSince == 0)
			{
				state.quietSince = now;
			}
			else if ((now - state.quietSince) >= QUIET)
			{
				STATES.remove(player.getObjectId(), state);
			}
			return false;
		}
		state.quietSince = 0;
		// Спящий и оглушённый рядом, но не бьёт.
		final int hitting = (int) near.stream().filter(mob -> !PhantomCompat.helpless(mob)).count();
		if (hitting == 0)
		{
			state.hitSince = 0;
			calm(player, state);
		}
		else
		{
			if (state.hitSince == 0)
			{
				state.hitSince = now;
			}
			if (state.potion == 0)
			{
				state.potion = PhantomHunterOutfit.potionInDanger(player);
			}
		}

		final double hp = share(player);
		final boolean healer = healer(player);
		final double friend = healer ? weakest(player) : 1;
		final boolean heals = healer && (Math.min(hp, friend) < HURT);
		if (player.isCastingNow())
		{
			if ((state.controlling != 0) && (PhantomCompat.castingSkillId(player) == state.controlling))
			{
				return true;
			}
			if ((hitting == 0) || heals || !dropsCast(hitting, hp, now - state.hitSince))
			{
				return false;
			}
		}
		state.controlling = 0;
		final List<Hitter> hitters = new ArrayList<>(near.size());
		for (Monster mob : near)
		{
			hitters.add(new Hitter(mob.getRunSpeed(), mob.isMovementDisabled(), mob == player.getTarget()));
		}
		Skill control = null;
		Monster victim = null;
		if (!heals && !player.isCastingNow() && ((now - state.lastControl) >= CONTROL_GAP))
		{
			for (int i = 0; (i < near.size()) && (control == null); i++)
			{
				if (!hitters.get(i).held() && (state.tries.getOrDefault(near.get(i).getObjectId(), 0) < TRIES))
				{
					victim = near.get(i);
					control = control(player, victim, (near.size() > 1) && (victim != player.getTarget()));
				}
			}
		}
		final boolean allowed = (friend >= DYING) && PhantomStyle.retreats(player, true) && ((now - state.lastRun) >= RUN_GAP);
		switch (decide(hitters, player.getRunSpeed(), control != null, allowed ? state.steps : LIMIT))
		{
			case CONTROL:
			{
				state.lastControl = now;
				state.tries.merge(victim.getObjectId(), 1, Integer::sum);
				final WorldObject previous = player.getTarget();
				player.setTarget(victim);
				final boolean cast = PhantomCompat.useMagic(player, control, false, false);
				if (!cast)
				{
					player.setTarget(previous);
				}
				else if ((previous instanceof Monster) && (previous != victim))
				{
					// Цели каста сервер уже собрал: дальше бить своего, а не будить усыплённого.
					player.setTarget(previous);
				}
				state.controlling = cast ? control.getId() : 0;
				return cast;
			}
			case RUN:
			{
				final Location away = place(player, near);
				if (away == null)
				{
					return false;
				}
				state.steps++;
				state.lastRun = now;
				state.holdUntil = now + HOLD;
				state.hitSince = 0;
				state.target = new WeakReference<>(player.getTarget());
				if (player.isCastingNow())
				{
					player.abortCast();
				}
				// Автобой кастом по цели разворачивал отход; охота включит его снова, когда пешка дойдёт.
				if (player.isAutoPlaying())
				{
					AutoPlayTaskManager.getInstance().stopAutoPlay(player);
				}
				PhantomTactics.backOff(player, away, now);
				PhantomTactics.note(player, "steps back from " + near.size() + " attacker(s), " + state.steps + " of " + LIMIT, now);
				return true;
			}
			default:
			{
				return false;
			}
		}
	}

	/** Что делать. Связать моба дешевле, чем бегать; бежать есть смысл, только если никто из бьющих не догонит. */
	static Act decide(List<Hitter> hitters, double speed, boolean control, int steps)
	{
		if (hitters.isEmpty())
		{
			return Act.NONE;
		}
		if (control)
		{
			return Act.CONTROL;
		}
		return (steps < LIMIT) && hitters.stream().allMatch(mob -> mob.held() || ((mob.speed() + SPEED_EDGE) <= speed)) ? Act.RUN : Act.NONE;
	}

	/** Начатый каст бросает, когда ждать конца хуже: бьют двое, мало HP или бьют давно. */
	static boolean dropsCast(int attackers, double hp, long hitFor)
	{
		return (attackers > 1) || (hp < LOW_HP) || (hitFor >= PATIENCE);
	}

	/** Порог хилки — прежний. */
	private static void calm(Player player, State state)
	{
		if (state.potion > 0)
		{
			player.getAutoPlaySettings().setAutoPotionPercent(state.potion);
			state.potion = 0;
		}
	}

	private static double share(Player player)
	{
		return player.getCurrentHp() / Math.max(1, player.getMaxHp());
	}

	private static boolean healer(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && (template.getRole() == PhantomTemplate.Role.HEALER);
	}

	/** @return доля HP самого побитого живого товарища рядом */
	private static double weakest(Player healer)
	{
		double weakest = 1;
		if (healer.isInParty())
		{
			for (Player member : healer.getParty().getMembers())
			{
				if ((member != healer) && !member.isDead() && (healer.calculateDistance2D(member) <= HEAL_RANGE))
				{
					weakest = Math.min(weakest, share(member));
				}
			}
		}
		return weakest;
	}

	/** Успеет ли связать, пока каст не сбили: по скорости каста, без скидки за заряд. */
	static boolean quick(Player player, Skill skill)
	{
		return ((skill.getHitTime() * 333.0) / Math.max(1, skill.isMagic() ? player.getMAtkSpd() : player.getPAtkSpd())) <= CONTROL_CAST;
	}

	private static List<Monster> attackers(Player player)
	{
		final List<Monster> near = new ArrayList<>();
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, MELEE))
		{
			if (!mob.isAlikeDead() && fights(mob) && (PhantomHunterOutfit.victimOf(mob) == player))
			{
				near.add(mob);
			}
		}
		return near;
	}

	private static boolean fights(Monster mob)
	{
		return mob.isInCombat() || (mob.getAI().getIntention() == Intention.ATTACK);
	}

	/** @param spare лишний моб, не тот, кого бьёт сам: его можно и усыпить */
	private static Skill control(Player player, Monster mob, boolean spare)
	{
		if (mob.isRaid())
		{
			return null;
		}
		Skill hold = null;
		for (Skill skill : player.getAllSkills())
		{
			if (!skill.isActive() || skill.isToggle() || (skill.getCastRange() <= 0) || (skill.getAffectRange() > 0) || (skill.getItemConsumeCount() > 0) || !PhantomCompat.isAttackSkillTarget(skill))
			{
				continue;
			}
			final String type = skill.getAbnormalType().name();
			final boolean sleep = SLEEP.equals(type);
			if ((!sleep && !HOLDS.contains(type)) || (sleep && !spare) || mob.isAffectedBySkill(skill.getId()) || !quick(player, skill) || (PhantomTactics.usable(player, skill.getId()) == null) || !skill.checkCondition(player, mob, false))
			{
				continue;
			}
			if (sleep)
			{
				return skill;
			}
			hold = hold == null ? skill : hold;
		}
		return hold;
	}

	/** @return куда отойти; {@code null} — некуда */
	private static Location place(Player player, List<Monster> near)
	{
		final int px = player.getX();
		final int py = player.getY();
		final int pz = player.getZ();
		double dx = 0;
		double dy = 0;
		for (Monster mob : near)
		{
			final double distance = Math.max(1, player.calculateDistance2D(mob));
			dx += (px - mob.getX()) / distance;
			dy += (py - mob.getY()) / distance;
		}
		double step = STEP;
		final Player tank = tank(player);
		if (tank != null)
		{
			// Танк рядом: он и так стянет моба на себя, бегать незачем.
			final double distance = player.calculateDistance2D(tank);
			if (distance <= TANK_NEAR)
			{
				return null;
			}
			dx = tank.getX() - px;
			dy = tank.getY() - py;
			step = Math.min(STEP, distance - (TANK_NEAR / 2.0));
		}
		final List<Monster> around = World.getVisibleObjectsInRange(player, Monster.class, SIGHT);
		final double direction = Math.atan2(dy, dx);
		final GeoEngine geo = GeoEngine.getInstance();
		for (int i = 0; i < (tank != null ? 1 : TURNS.length); i++)
		{
			final int x = px + (int) (Math.cos(direction + TURNS[i]) * step);
			final int y = py + (int) (Math.sin(direction + TURNS[i]) * step);
			final int z = geo.getHeight(x, y, pz);
			if ((Math.abs(z - pz) <= 150) && PhantomTactics.onLeash(player, x, y, z) && !wakes(player, around, x, y) && !wakes(player, around, (px + x) / 2, (py + y) / 2) && (ZoneManager.getInstance().getZone(x, y, z + 16, WaterZone.class) == null)
				&& PhantomCompat.canMoveToTarget(geo, px, py, pz, x, y, z, player.getInstanceId()))
			{
				return new Location(x, y, z);
			}
		}
		return null;
	}

	/** Живой танк в пати, до которого есть смысл бежать. */
	private static Player tank(Player player)
	{
		if (!player.isInParty())
		{
			return null;
		}
		for (Player member : player.getParty().getMembers())
		{
			if ((member != player) && !member.isDead() && "TANK".equals(PhantomBufferSets.classRole(member)) && (player.calculateDistance2D(member) <= TANK_FAR))
			{
				return member;
			}
		}
		return null;
	}

	/** Моб уже занят товарищем по пати (или его слугой): новую цель он по пути не ищет. */
	private static boolean busy(Player player, Monster mob)
	{
		final WorldObject victim = player.isInParty() && fights(mob) ? PhantomHunterOutfit.victimOf(mob) : null;
		final Player whose = victim == null ? null : victim.asPlayer();
		return (whose != null) && player.getParty().getMembers().contains(whose);
	}

	/** В этой точке пешку заметит чужой агрессивный моб. */
	private static boolean wakes(Player player, List<Monster> around, int x, int y)
	{
		for (Monster mob : around)
		{
			if (!mob.isAlikeDead() && mob.isAggressive() && (PhantomHunterOutfit.victimOf(mob) != player) && !busy(player, mob) && (Math.hypot(mob.getX() - x, mob.getY() - y) < (mob.getAggroRange() + AGGRO_MARGIN)))
			{
				return true;
			}
		}
		return false;
	}
}
