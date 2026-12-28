// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.Retreat;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.Stage;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.Trail;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.View;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.Word;

/**
 * Отход пачкой (ключ {@code PhantomPartyRetreat}, раздел 4.236): бой проигран — все, кем командует один человек, вместе бегут туда, откуда пришли, танк последним. Когда бежать, решает {@link PhantomRetreatModel}.
 * Пачку живого без его слова не уводит: спрашивает «отходим?». Ходы дают тик напарника и тик ведущей пешки, сам класс таймеров не держит.
 */
final class PhantomPartyRetreat
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPartyRetreat.class.getName());

	enum Step
	{
		/** Живёт обычной жизнью. */
		NONE,
		/** Бежит, ход уже сделан. */
		RUN,
		/** Бросить бой и идти за тем, кто командует. */
		FOLLOW,
		/** На месте: отбиваться, а не гоняют — отдыхать. */
		REST
	}

	private static final long STEP = 1000;
	private static final int NEAR = 3000;
	/** Мобы, которые бьют пачку, ищутся вокруг того, кто командует. */
	private static final int FOE_RANGE = 2000;
	/** Злой моб ближе этого к точке — отходить туда хуже. */
	private static final int DANGER = 600;
	/** Все ближе этого к точке — добежали. */
	private static final int GATHERED = 350;
	private static final int APART = 1200;
	private static final int SETTLED = 120;
	private static final int SPREAD = 90;
	private static final int BLED = 25;
	/** Ведущий у лежачих: лекарь отсюда достаёт. */
	private static final int REACHED = 350;
	/** Мобы, которые ещё гонятся за пачкой. */
	private static final int CHASE = 900;

	private static final class State
	{
		final WeakReference<Party> party;
		final Retreat retreat = new Retreat();
		final Trail trail = new Trail();
		long nextAt;
		Point to;
		/** Где стоял тот, кто командует, когда начался отход. */
		int fromX;
		int fromY;
		/** Где дрались: повторный отход уводит дальше отсюда. */
		int fieldX;
		int fieldY;
		/** К кому возвращаются: где лежит и кто это. */
		Point body;
		int bodyId;
		int tank;
		/** Кто уже бросил бой. */
		final Set<Integer> started = new HashSet<>();

		State(Party party)
		{
			this.party = new WeakReference<>(party);
		}
	}

	/** Кто командует → отход его пачки. */
	private static final Map<Player, State> STATES = Collections.synchronizedMap(new WeakHashMap<>());

	/** У того же командира в другой пати нет старого маршрута и приказа об отходе. */
	private static State current(Player boss)
	{
		final State state = STATES.get(boss);
		final Party party = state == null ? null : boss.getParty();
		return ((party != null) && (state.party.get() == party)) ? state : null;
	}

	private static State forParty(Player boss, Party party)
	{
		synchronized (STATES)
		{
			if (boss.getParty() != party)
			{
				return null;
			}
			return STATES.compute(boss, (key, old) -> ((old != null) && (old.party.get() == party)) ? old : new State(party));
		}
	}

	private PhantomPartyRetreat()
	{
	}

	static boolean enabled()
	{
		return PhantomPartyConfig.PHANTOM_PARTY_RETREAT;
	}

	/**
	 * Из тика пешки, раньше её боя.
	 * @param boss кто командует; ведущая пешка спрашивает о себе
	 */
	static Step step(Player pawn, Player boss, long now)
	{
		if (CompanionRegroup.active(pawn))
		{
			if (pawn.isAttackingNow() || (pawn.getAI().getIntention() == Intention.ATTACK) ||
				((pawn.getTarget() instanceof Monster) && (pawn.isCastingNow() || (pawn.getAI().getIntention() == Intention.CAST))))
			{
				breakOff(pawn);
			}
			return Step.FOLLOW;
		}
		final Party party = pawn.getParty();
		if (!enabled() || (party == null))
		{
			return Step.NONE;
		}
		final State state = forParty(boss, party);
		if (state == null)
		{
			return Step.NONE;
		}
		synchronized (state)
		{
			if (now >= state.nextAt)
			{
				state.nextAt = now + STEP;
				update(state, boss, now);
			}
			if ((boss.getParty() != party) || (pawn.getParty() != party))
			{
				return Step.NONE;
			}
			final Stage stage = state.retreat.stage;
			if ((stage == Stage.NONE) || (stage == Stage.ASK) || !runs(pawn, boss))
			{
				return Step.NONE;
			}
			if (stage == Stage.REST)
			{
				return Step.REST;
			}
			// Назад ведёт ведущая пешка, остальные идут за ней как обычно и новых мобов не берут ({@link PhantomPartyMind#holds}). Напали по дороге — отбивается.
			if (stage == Stage.RETURN)
			{
				if ((pawn != boss) || (chaser(pawn) != null))
				{
					return Step.NONE;
				}
				run(pawn, state.body, false);
				return Step.RUN;
			}
			if (stage == Stage.FOLLOW)
			{
				if (state.started.add(pawn.getObjectId()))
				{
					breakOff(pawn);
				}
				return Step.FOLLOW;
			}
			if ((pawn.getObjectId() == state.tank) && PhantomRetreatModel.covers(percent(pawn.getCurrentHp(), pawn.getMaxHp()), nearestOther(pawn, boss, party), now - state.retreat.since))
			{
				return Step.NONE;
			}
			run(pawn, state.to, state.started.add(pawn.getObjectId()));
			return Step.RUN;
		}
	}

	/** Пачка этого человека сейчас отходит или отдыхает после отхода. */
	static boolean active(Player boss)
	{
		final State state = enabled() ? current(boss) : null;
		return (state != null) && (state.retreat.stage != Stage.NONE) && (state.retreat.stage != Stage.ASK);
	}

	/** Пачка, с которой он ходит, сейчас отходит, отдыхает после отхода или идёт за своими. */
	static boolean busy(Player pawn)
	{
		final Player boss = PhantomCompanionManager.getInstance().commanderOf(pawn);
		return active(boss == null ? pawn : boss);
	}

	/** Его спросили «отходим?», и он ещё не ответил. */
	static boolean asks(Player boss)
	{
		final State state = enabled() ? current(boss) : null;
		return (state != null) && (state.retreat.stage == Stage.ASK);
	}

	/** Пачка идёт назад к своим лежачим: чужих мобов не трогает. */
	static boolean returns(Player boss)
	{
		final State state = enabled() ? current(boss) : null;
		return (state != null) && (state.retreat.stage == Stage.RETURN);
	}

	/** Эта пешка сейчас бежит: тактика по классу её не разворачивает. */
	static boolean running(Player pawn)
	{
		if (!enabled())
		{
			return false;
		}
		final Player boss = PhantomCompanionManager.getInstance().commanderOf(pawn);
		final State state = boss == null ? null : current(boss);
		if (state == null)
		{
			return false;
		}
		synchronized (state)
		{
			return ((state.retreat.stage == Stage.RUN) || (state.retreat.stage == Stage.FOLLOW)) && state.started.contains(pawn.getObjectId());
		}
	}

	/** Живой велел драться, стоять или идти за ним: отхода нет и две минуты сами не бегут. */
	static void refuse(Player boss)
	{
		final State state = enabled() ? current(boss) : null;
		if (state != null)
		{
			synchronized (state)
			{
				PhantomRetreatModel.refuse(state.retreat, System.currentTimeMillis());
			}
		}
	}

	/**
	 * Слова живого об отходе в чате пати или вслух рядом.
	 * @return {@code true}, если разговор окончен
	 */
	static boolean onChat(Player speaker, String text)
	{
		final Party party = speaker.getParty();
		if (!enabled() || (party == null))
		{
			return false;
		}
		final Word word = PhantomRetreatModel.word(text);
		if (word == Word.NONE)
		{
			return false;
		}
		final List<Player> pawns = pawns(speaker, party);
		if (pawns.isEmpty())
		{
			// Командует не он: что ответить на чужую тактику, решено в 4.225 и 4.231.
			return (word == Word.RUN) && party.getMembers().stream().anyMatch(Player::isInCombat) && PhantomPartyLead.hint(speaker);
		}
		final State state = forParty(speaker, party);
		if (state == null)
		{
			return false;
		}
		final boolean asked;
		final boolean troubled;
		synchronized (state)
		{
			asked = state.retreat.stage == Stage.ASK;
			troubled = PhantomRetreatModel.troubled(state.retreat);
			if ((word == Word.STAND ? troubled : asked && (word == Word.NO)))
			{
				PhantomRetreatModel.refuse(state.retreat, System.currentTimeMillis());
			}
			else if (((word == Word.RUN) && (troubled || speaker.isInCombat() || pawns.stream().anyMatch(Player::isInCombat))) || (asked && (word == Word.YES)))
			{
				state.retreat.ordered = true;
				state.nextAt = 0;
			}
			else
			{
				// «Уходим» и «да» в мирной беседе — просто слова.
				return false;
			}
		}
		final boolean stands = (word == Word.STAND) || (word == Word.NO);
		if (!stands)
		{
			pawns.forEach(PhantomCompanionManager.getInstance()::leavePost);
		}
		PhantomCompanionManager.partySay(pawns.get(0), stands ? "ок, держимся" : "отходим, все назад");
		return true;
	}

	/** Пешки на ногах, которыми он командует. Кому велено стоять, того просят отойти только словом. */
	private static List<Player> pawns(Player boss, Party party)
	{
		final List<Player> pawns = new ArrayList<>();
		for (Player member : party.getMembers())
		{
			if (!member.isDead() && commands(boss, member))
			{
				pawns.add(member);
			}
		}
		return pawns;
	}

	private static boolean commands(Player boss, Player member)
	{
		if (PhantomCompanionManager.living(member) || PhantomSecondWindow.visiting(member))
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
		return (template != null) && (template.getProfession() == null) && ((member == boss) || (PhantomCompanionManager.getInstance().commanderOf(member) == boss)) && (PhantomErrands.activity(member) == null);
	}

	private static boolean runs(Player pawn, Player boss)
	{
		return !pawn.isDead() && commands(boss, pawn) && !PhantomCompanionManager.getInstance().stays(pawn);
	}

	// ---------- Раз в секунду на пачку ----------

	private static void update(State state, Player boss, long now)
	{
		final Party party = boss.getParty();
		if ((party == null) || (state.party.get() != party))
		{
			return;
		}
		final Retreat retreat = state.retreat;
		final List<Player> near = new ArrayList<>();
		for (Player member : party.getMembers())
		{
			if ((member == boss) || ((member.getInstanceId() == boss.getInstanceId()) && (member.calculateDistance2D(boss) <= NEAR)))
			{
				near.add(member);
			}
		}
		final int dead = (int) near.stream().filter(Player::isDead).count();
		state.trail.at(boss.getX(), boss.getY(), boss.getInstanceId());
		if ((retreat.stage == Stage.NONE) && !retreat.ordered && (dead == 0))
		{
			retreat.losingSince = 0;
			if (state.trail.wants(boss.getX(), boss.getY()) && !boss.isTeleporting() && !PhantomSupport.attacked(boss))
			{
				state.trail.add(boss.getX(), boss.getY(), boss.getZ());
			}
			return;
		}

		final boolean living = PhantomCompanionManager.living(boss);
		final Stage before = retreat.stage;
		boolean healerDown = false;
		boolean healerUp = false;
		double ours = 0;
		for (Player member : near)
		{
			final Kind kind = PhantomPartyRoster.kindOf(member);
			final boolean heals = (kind == Kind.HEALER) || (kind == Kind.ELDER);
			healerDown |= heals && member.isDead();
			healerUp |= heals && !member.isDead();
			ours += member.isDead() ? 0 : (strength(kind, member.getLevel()) * member.getCurrentHp()) / Math.max(1, member.getMaxHp());
		}
		// Лекарь на ногах и с маной — раны ещё не потеря.
		if (healerUp && near.stream().anyMatch(member -> !member.isDead() && (percent(member.getCurrentMp(), member.getMaxMp()) >= BLED) && ((PhantomPartyRoster.kindOf(member) == Kind.HEALER) || (PhantomPartyRoster.kindOf(member) == Kind.ELDER))))
		{
			ours *= 1.5;
		}

		int foes = 0;
		double theirs = 0;
		boolean raid = false;
		final int level = near.stream().mapToInt(Player::getLevel).max().orElse(boss.getLevel());
		for (Monster monster : World.getVisibleObjectsInRange(boss, Monster.class, FOE_RANGE))
		{
			final WorldObject victim = monster.isAlikeDead() || !PhantomCompanionManager.fighting(monster) ? null : PhantomHunterOutfit.victimOf(monster);
			final Player beaten = victim == null ? null : victim.asPlayer();
			if ((beaten == null) || !party.containsPlayer(beaten))
			{
				continue;
			}
			foes++;
			raid |= monster.isRaid() || monster.isRaidMinion();
			theirs += monster.isRaid() ? 0 : cost(monster, level);
		}

		final boolean underway = (before == Stage.RUN) || (before == Stage.REST) || (before == Stage.RETURN);
		final boolean troubled = retreat.ordered || (((dead * 2) >= near.size()) || (healerDown && !healerUp)) && (foes >= PhantomRetreatModel.FOES);
		final Point here = state.to;
		if (retreat.ordered && (before == Stage.REST) && (here != null))
		{
			// «Отходим» ещё раз: погоня пришла следом, и нужно место дальше этого.
			state.to = choose(PhantomRetreatModel.beyond(state.trail.points(), here, state.fieldX, state.fieldY), boss, here.x(), here.y());
		}
		// Пока ждут ответа живого, точка одна и та же: по ней видно, к ней он побежал или от неё.
		else if (!underway && (troubled || (before == Stage.FOLLOW)) && ((before != Stage.ASK) || (here == null) || retreat.ordered))
		{
			state.to = choose(state.trail.points(), boss, boss.getX(), boss.getY());
		}
		final List<Player> runners = near.stream().filter(member -> runs(member, boss)).toList();
		if (runners.isEmpty())
		{
			PhantomRetreatModel.refuse(retreat, now);
			return;
		}
		final Player body = !living && !boss.isDead() && ((before == Stage.REST) || (before == Stage.RETURN)) && near.stream().anyMatch(member -> !member.isDead() && PhantomSupport.raises(member)) ? body(near, boss, ours, level, before == Stage.RETURN ? state.bodyId : 0) : null;
		state.bodyId = body == null ? 0 : body.getObjectId();
		state.body = body == null ? null : new Point(body.getX(), body.getY(), body.getZ());
		final Point to = state.to;
		final View view = new View(near.size(), dead, healerDown && !healerUp, foes, theirs, ours, raid || special(boss), living, boss.isDead(), boss.isMoving(), Math.hypot(boss.getX() - state.fromX, boss.getY() - state.fromY), PhantomRetreatModel.toward(to, state.fromX, state.fromY, boss.getX(), boss.getY()), (to != null) && (underway || troubled || (before == Stage.FOLLOW)),
			(to != null) && runners.stream().allMatch(member -> to.distance(member.getX(), member.getY()) <= GATHERED), runners.stream().allMatch(PhantomPartyRetreat::rested), living && !boss.isDead() && (to != null) && (to.distance(boss.getX(), boss.getY()) > APART), body != null, (body != null) && (boss.calculateDistance2D(body) <= REACHED));
		final boolean ordered = retreat.ordered;
		final Stage after = PhantomRetreatModel.decide(retreat, view, now);
		if ((after == Stage.REST) && (state.to == null))
		{
			state.to = here;
		}
		if (before != after)
		{
			changed(state, boss, near, runners, before, after, view, ordered);
		}
	}

	private static void changed(State state, Player boss, List<Player> near, List<Player> runners, Stage before, Stage after, View view, boolean ordered)
	{
		if ((after == Stage.ASK) || (((before == Stage.NONE) || (before == Stage.REST)) && ((after == Stage.RUN) || (after == Stage.FOLLOW))))
		{
			state.fromX = boss.getX();
			state.fromY = boss.getY();
			if (before == Stage.NONE)
			{
				state.fieldX = state.fromX;
				state.fieldY = state.fromY;
			}
		}
		if ((after == Stage.RUN) || (after == Stage.FOLLOW))
		{
			state.started.clear();
			state.tank = runners.stream().filter(member -> PhantomPartyRoster.kindOf(member) == Kind.TANK).findFirst().map(Player::getObjectId).orElse(0);
		}
		if (after == Stage.NONE)
		{
			state.to = null;
		}
		if ((after == Stage.RUN) || (after == Stage.FOLLOW) || (before == Stage.RUN) || (before == Stage.FOLLOW) || (after == Stage.RETURN) || (before == Stage.RETURN))
		{
			LOGGER.info(PhantomPartyRetreat.class.getSimpleName() + ": the pack of " + boss.getName() + " (" + near.size() + ", " + view.dead() + " down) " + before + " -> " + after + (ordered ? " by order" : "") + ": " + view.foes() + " monsters, " + tenths(view.theirs()) + " against " + tenths(view.ours())
				+ (state.to == null ? "" : ", " + (int) state.to.distance(boss.getX(), boss.getY()) + " from the leader") + ".");
		}
		if (runners.isEmpty() || near.stream().noneMatch(PhantomCompanionManager::living))
		{
			return;
		}
		final Player speaker = runners.contains(boss) ? boss : runners.get(0);
		final Player tank = runners.stream().filter(member -> member.getObjectId() == state.tank).findFirst().orElse(null);
		if (after == Stage.ASK)
		{
			PhantomCompanionManager.partySay(speaker, "не вывозим, отходим?");
		}
		else if ((after == Stage.RUN) && !ordered)
		{
			PhantomCompanionManager.partySay(speaker, "отходим, все назад");
		}
		else if (after == Stage.REST)
		{
			PhantomCompanionManager.partySay(speaker, "вроде оторвались, передых");
		}
		else if (after == Stage.RETURN)
		{
			PhantomCompanionManager.partySay(speaker, "отдохнули, идём за нашими");
		}
		if ((after == Stage.RUN) && (tank != null) && (tank != speaker) && (runners.size() > 1))
		{
			PhantomCompanionManager.partySay(tank, "валите, я прикрою");
		}
	}

	/** Рейд, поход, осада и событие ведут свои модули, а из инстанса и бежать некуда. */
	private static boolean special(Player boss)
	{
		return (boss.getInstanceId() != 0) || boss.isOnEvent() || boss.isInOlympiadMode() || boss.isInDuel() || (PhantomRaid.getInstance().raidOf(boss) != null) || PhantomEvents.getInstance().isBusy(boss) || boss.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.SIEGE);
	}

	private static double strength(Kind kind, int level)
	{
		return level < 20 ? 1 : switch (kind)
		{
			case HEALER, ELDER, BUFFER -> 0;
			case SHAMAN, BARD -> 0.7;
			default -> 1;
		};
	}

	private static boolean rested(Player member)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
		return (percent(member.getCurrentHp(), member.getMaxHp()) >= PhantomPartyMind.WELL) && ((template == null) || !PhantomSupport.isSupport(template) || (percent(member.getCurrentMp(), member.getMaxMp()) >= PhantomPartyMind.HEALER_READY));
	}

	/**
	 * К кому идти: сначала живой, потом тот, к кому уже идут, потом ближний. Пешку, вокруг которой стоит толпа не по силам, не достать, живого не бросают всё равно.
	 * @param going к кому уже идут: с полдороги из-за подошедшего моба не разворачиваются
	 */
	private static Player body(List<Player> near, Player boss, double ours, int level, int going)
	{
		Player best = null;
		for (Player member : near)
		{
			if (!member.isDead() || member.isReviveRequested())
			{
				continue;
			}
			if ((member.getObjectId() != going) && !PhantomCompanionManager.living(member) && (angry(member, level) > (2 * ours)))
			{
				continue;
			}
			final int first = best == null ? -1 : Integer.compare(rank(member, going), rank(best, going));
			if ((first < 0) || ((first == 0) && (member.calculateDistance2D(boss) < best.calculateDistance2D(boss))))
			{
				best = member;
			}
		}
		return best;
	}

	private static int rank(Player member, int going)
	{
		return PhantomCompanionManager.living(member) ? 0 : member.getObjectId() == going ? 1 : 2;
	}

	/** Сколько бойцов надо на злых мобов у тела: той же мерой, что и силы пачки. */
	private static double angry(Player member, int level)
	{
		return World.getVisibleObjectsInRange(member, Monster.class, DANGER).stream().filter(monster -> !monster.isAlikeDead() && monster.isAggressive()).mapToDouble(monster -> monster.isRaid() ? Double.MAX_VALUE : cost(monster, level)).sum();
	}

	/** Сколько бойцов ещё надо на этого моба. */
	private static double cost(Monster monster, int level)
	{
		return (PhantomPartyTargets.need(PhantomSpotWeights.health(monster), monster.getLevel() - level, monster.isChampion(), false, 0) * monster.getCurrentHp()) / Math.max(1, monster.getMaxHp());
	}

	/** @return ближайший моб, который бьёт кого-то из пачки рядом; {@code null} — погони нет */
	static Monster chaser(Player pawn)
	{
		final Party party = pawn.getParty();
		Monster nearest = null;
		for (Monster monster : World.getVisibleObjectsInRange(pawn, Monster.class, CHASE))
		{
			final WorldObject victim = monster.isAlikeDead() || !PhantomCompanionManager.fighting(monster) ? null : PhantomHunterOutfit.victimOf(monster);
			final Player beaten = victim == null ? null : victim.asPlayer();
			if ((beaten != null) && (party != null) && party.containsPlayer(beaten) && ((nearest == null) || (pawn.calculateDistance2D(monster) < pawn.calculateDistance2D(nearest))))
			{
				nearest = monster;
			}
		}
		return nearest;
	}

	private static Point choose(List<Point> points, Player boss, int x, int y)
	{
		if (points.isEmpty())
		{
			return null;
		}
		final List<Monster> angry = World.getVisibleObjectsInRange(boss, Monster.class, NEAR).stream().filter(monster -> !monster.isAlikeDead() && monster.isAggressive() && ((monster.getLevel() + 8) > boss.getLevel())).toList();
		final List<Integer> dangers = points.stream().map(point -> (int) angry.stream().filter(monster -> point.distance(monster.getX(), monster.getY()) <= DANGER).count()).toList();
		// Дальше напарник телепортировался бы к хозяину, едва отдохнув.
		return PhantomRetreatModel.choose(points, dangers, x, y, PhantomPartyConfig.PHANTOM_CATCH_UP_RANGE - 100);
	}

	// ---------- Ходы ----------

	private static double nearestOther(Player tank, Player boss, Party party)
	{
		return pawns(boss, party).stream().filter(other -> (other != tank) && runs(other, boss)).mapToDouble(tank::calculateDistance2D).min().orElse(Double.MAX_VALUE);
	}

	/** Бросить бой: недобитая цель и начатый каст разворачивали бы его обратно. */
	private static void breakOff(Player pawn)
	{
		if (pawn.isCastingNow())
		{
			pawn.abortCast();
		}
		pawn.stopMove(null);
		PhantomCompanionManager.calmDown(pawn);
	}

	private static void run(Player pawn, Point to, boolean first)
	{
		if (first)
		{
			breakOff(pawn);
		}
		// Лечит на бегу по слову живого: каст не сбивать.
		else if (pawn.isCastingNow() || (pawn.getAI().getIntention() == Intention.CAST))
		{
			return;
		}
		if (pawn.isSitting())
		{
			pawn.standUp();
			return;
		}
		if ((to == null) || (to.distance(pawn.getX(), pawn.getY()) <= SETTLED))
		{
			return;
		}
		if (!pawn.isMoving() || (pawn.getAI().getIntention() != Intention.MOVE_TO))
		{
			final Location place = place(pawn, to);
			pawn.setRunning();
			if (!PhantomHunterManager.runRoute(pawn, place))
			{
				PhantomHunterManager.runTo(pawn, place);
			}
		}
	}

	/** У каждого своё место вокруг точки, если оно не за стеной. */
	private static Location place(Player pawn, Point to)
	{
		final double angle = (pawn.getObjectId() % 12) * (Math.PI / 6);
		final int x = to.x() + (int) (Math.cos(angle) * SPREAD);
		final int y = to.y() + (int) (Math.sin(angle) * SPREAD);
		final int z = GeoEngine.getInstance().getHeight(x, y, to.z());
		return PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), to.x(), to.y(), to.z(), x, y, z, pawn.getInstanceId()) ? new Location(x, y, z) : new Location(to.x(), to.y(), to.z());
	}

	/** Отдышаться, пока никто не бьёт. Погнался за обидчиком далеко — сперва назад, к своим. */
	static void settle(Player pawn, Player boss)
	{
		final State state = current(boss);
		if ((state == null) || (pawn.getParty() != state.party.get()))
		{
			return;
		}
		final Point to = state.to;
		if ((to != null) && (to.distance(pawn.getX(), pawn.getY()) > GATHERED))
		{
			run(pawn, to, false);
			return;
		}
		if (pawn.isMoving())
		{
			pawn.stopMove(null);
		}
		if (!pawn.isSitting() && !pawn.isCastingNow() && !pawn.isAttackingNow() && !rested(pawn))
		{
			PhantomCompanionManager.calmDown(pawn);
			pawn.sitDown();
		}
	}

	private static int percent(double current, double max)
	{
		return (int) ((current * 100) / Math.max(1, max));
	}

	private static String tenths(double value)
	{
		return Double.toString(Math.round(value * 10) / 10.0);
	}

	/** Самопроверка PACKCALLS: что сейчас с отходом. */
	static Stage stageOf(Player boss)
	{
		final State state = current(boss);
		return state == null ? Stage.NONE : state.retreat.stage;
	}
}
