// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;

/**
 * Общая голова пати (ключ {@code PhantomPartyMind}, раздел 4.220): одно состояние, раз в секунду, на хозяина и всех, кто рядом с ним, — у игрока с напарниками и у пати одних пешек.
 * Живых в пати может быть несколько, и ходят они врозь: у каждого своя голова, чужие раны и чужое тело за три поля пачку не держат.
 * Запрещает только одно: самим брать новых мобов. Бить цель игрока, защищать его и добивать начатых не мешает никогда, а «бей», «кач тут» и «веди» снимают запрет.
 */
final class PhantomPartyMind
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPartyMind.class.getName());

	enum State
	{
		/** Можно брать новых. */
		READY,
		/** Кто-то лежит, и его есть кому поднять, или лежит сам игрок. */
		FALLEN,
		/** Хилер без маны или кто-то сильно ранен: добить начатых и отдохнуть. */
		PAUSE
	}

	/**
	 * Что о человеке рядом надо знать, чтобы решить за всех.
	 * @param id кто это: по нему помнят, кого больше не ждут
	 * @param dead лежит, и его есть кому поднять: до кого никто не достаёт, в список не попадает
	 * @param healer лечит: лекарь или тот, кто сейчас за него ({@link PhantomStandIn})
	 * @param mage маг из своих
	 * @param wounds его раны — повод отдохнуть: свой напарник, не живой игрок
	 * @param emptyAt при скольких процентах маны он уже не лекарь; 0 — его ману не считаем
	 */
	record Member(int id, boolean dead, boolean healer, boolean raises, boolean mage, boolean wounds, int emptyAt, int hp, int mp)
	{
	}

	static final int HEALER_EMPTY = 25;
	static final int HEALER_READY = 60;
	/** Подмена лечит дороже и слабее: запас маны нужен больше. */
	static final int STAND_IN_EMPTY = 35;
	static final int HURT = 50;
	static final int WELL = 80;
	static final long PAUSE_LIMIT = 60000;
	/** Без лекаря силы возвращаются только сидя: начинают отдых раньше срока и сидят дольше, но не до полного. */
	static final int ALONE_HURT = 40;
	static final int ALONE_WELL = 60;
	static final long ALONE_LIMIT = 180000;
	/** После паузы и после слова игрока новую не начинать, чтобы не сидеть по кругу. */
	static final long PAUSE_GAP = 60000;
	/** Не подняли за это время — дальше без него. Своего хозяина ждут, пока он лежит ({@link #holds}). */
	static final long FALLEN_LIMIT = 120000;
	private static final long STEP = 1000;
	private static final int NEAR = 3000;
	/** Лекарь дальше этого не лечит и не поднимает. */
	private static final int CARE = PhantomSupport.SUPPORT_RANGE;
	/** Ведущий ждёт того, кто отстал дальше, пока тот не подойдёт ближе, но не дольше срока; потом столько же не ждёт. */
	static final int STRAGGLER = 1200;
	static final int GATHERED = 600;
	static final long GATHER_LIMIT = 30000;

	static final class Mind
	{
		State state = State.READY;
		long since;
		long nextAt;
		long noPauseUntil;
		/** Этих лежачих больше не ждут: вышел срок или игрок велел драться. Встал — снова как все. */
		final Set<Integer> givenUp = ConcurrentHashMap.newKeySet();
		/** Игрок велел драться: лежачих и паузу больше не ждать. */
		boolean ordered;
	}

	/** Ожидание отставших: у каждого ведущего своё. */
	static final class Gather
	{
		boolean waiting;
		long since;
		long notUntil;
	}

	/** Сводка в журнал раз в столько: сколько времени пати ждут и отдыхают. По ней видно, не сидят ли слишком часто. */
	private static final long REPORT = 600000;
	private static final AtomicIntegerArray SECONDS = new AtomicIntegerArray(State.values().length);
	private static final AtomicIntegerArray ENTERED = new AtomicIntegerArray(State.values().length);
	private static volatile long _reportAt;

	/** Пати, а в ней — чья это пачка. */
	private static final Map<Party, Map<Integer, Mind>> MINDS = Collections.synchronizedMap(new WeakHashMap<>());
	private static final Map<Player, Gather> GATHERS = Collections.synchronizedMap(new WeakHashMap<>());

	private PhantomPartyMind()
	{
	}

	/** Само решение: без мира, чтобы проверялось тестом. */
	static State decide(Mind mind, List<Member> pack, long now)
	{
		// Поимённо, а не числом: лекарь отходит и возвращается, один встал, другой лёг.
		pack.stream().filter(member -> !member.dead()).forEach(member -> mind.givenUp.remove(member.id()));
		final List<Integer> fallen = pack.stream().filter(Member::dead).map(Member::id).toList();
		if (mind.ordered)
		{
			mind.givenUp.addAll(fallen);
		}
		if (mind.ordered)
		{
			mind.ordered = false;
			mind.noPauseUntil = now + PAUSE_GAP;
		}
		if (!mind.givenUp.containsAll(fallen) && pack.stream().anyMatch(member -> !member.dead() && member.raises()))
		{
			if ((mind.state == State.FALLEN) && ((now - mind.since) >= FALLEN_LIMIT))
			{
				mind.givenUp.addAll(fallen);
			}
			else
			{
				return enter(mind, State.FALLEN, now);
			}
		}

		if (now < mind.noPauseUntil)
		{
			return enter(mind, State.READY, now);
		}
		final boolean pausing = mind.state == State.PAUSE;
		final boolean healer = pack.stream().anyMatch(member -> !member.dead() && member.healer());
		final int hurt = healer ? (pausing ? WELL : HURT) : (pausing ? ALONE_WELL : ALONE_HURT);
		final long mages = pack.stream().filter(member -> !member.dead() && member.mage()).count();
		final long dry = pack.stream().filter(member -> !member.dead() && member.mage() && (member.mp() < (pausing ? HEALER_READY : HEALER_EMPTY))).count();
		// Маги без маны отдыхают вместе, когда пусто у половины: иначе садились бы по одному, и пачка дралась бы вполсилы.
		final boolean tired = pack.stream().anyMatch(member -> !member.dead() && (member.emptyAt() > 0) && (member.mp() < (pausing ? HEALER_READY : member.emptyAt())))
			|| pack.stream().anyMatch(member -> !member.dead() && member.wounds() && (member.hp() < hurt)) || ((mages > 0) && ((dry * 2) >= mages));
		final long limit = healer && ((mages == 0) || ((dry * 2) < mages)) ? PAUSE_LIMIT : ALONE_LIMIT;
		if (!tired)
		{
			if (pausing)
			{
				mind.noPauseUntil = now + PAUSE_GAP;
			}
			return enter(mind, State.READY, now);
		}
		if (pausing && ((now - mind.since) >= limit))
		{
			mind.noPauseUntil = now + PAUSE_GAP;
			return enter(mind, State.READY, now);
		}
		return enter(mind, State.PAUSE, now);
	}

	private static State enter(Mind mind, State state, long now)
	{
		if (mind.state != state)
		{
			mind.state = state;
			mind.since = now;
		}
		return state;
	}

	/** Ведущий стоит и ждёт: кто-то из своих отстал. */
	static boolean gathers(Gather gather, double farthest, long now)
	{
		if (now < gather.notUntil)
		{
			return false;
		}
		if (farthest <= (gather.waiting ? GATHERED : STRAGGLER))
		{
			gather.waiting = false;
			return false;
		}
		if (!gather.waiting)
		{
			gather.waiting = true;
			gather.since = now;
		}
		else if ((now - gather.since) >= GATHER_LIMIT)
		{
			gather.waiting = false;
			gather.notUntil = now + GATHER_LIMIT;
			return false;
		}
		return true;
	}

	/**
	 * @param owner чья пачка спрашивает: хозяин напарников или пешка, которая ведёт пати
	 * @return новых мобов сейчас не брать. Лежит он сам — сколько бы ни лежал; друг лежит или ранен свой — по общим срокам
	 */
	static boolean holds(Player owner, long now)
	{
		return PhantomPackTown.leaving(owner, now) || (PhantomPartyConfig.PHANTOM_PARTY_MIND && owner.isInParty() && (owner.isDead() || (state(owner, now) != State.READY) || PhantomPartyRetreat.returns(owner)));
	}

	static State state(Player owner, long now)
	{
		final Party party = owner.getParty();
		if (!PhantomPartyConfig.PHANTOM_PARTY_MIND || (party == null))
		{
			return State.READY;
		}
		final Mind mind = MINDS.computeIfAbsent(party, key -> new ConcurrentHashMap<>()).computeIfAbsent(owner.getObjectId(), key -> new Mind());
		synchronized (mind)
		{
			if (now >= mind.nextAt)
			{
				mind.nextAt = now + STEP;
				final State before = mind.state;
				final State after = decide(mind, pack(party, owner, now), now);
				SECONDS.incrementAndGet(after.ordinal());
				if (before != after)
				{
					ENTERED.incrementAndGet(after.ordinal());
					LOGGER.fine(PhantomPartyMind.class.getSimpleName() + ": the pack of " + owner.getName() + " is " + after + " after " + before + ".");
				}
				report(now);
			}
			return mind.state;
		}
	}

	private static void report(long now)
	{
		if (now < _reportAt)
		{
			return;
		}
		final boolean first = _reportAt == 0;
		_reportAt = now + REPORT;
		final int ready = SECONDS.getAndSet(State.READY.ordinal(), 0);
		final int fallen = SECONDS.getAndSet(State.FALLEN.ordinal(), 0);
		final int pause = SECONDS.getAndSet(State.PAUSE.ordinal(), 0);
		final int fell = ENTERED.getAndSet(State.FALLEN.ordinal(), 0);
		final int paused = ENTERED.getAndSet(State.PAUSE.ordinal(), 0);
		final int all = ready + fallen + pause;
		if (!first && (all > 0))
		{
			LOGGER.info(PhantomPartyMind.class.getSimpleName() + ": " + all + " party checks, resting " + ((pause * 100) / all) + "% (" + paused + " pauses), waiting for the fallen " + ((fallen * 100) / all) + "% (" + fell + " times).");
		}
	}

	/** Кто рядом с хозяином. Раны и мана бойцов — только свои; лекарь и лежачие — чьи угодно, лишь бы доставали друг до друга. */
	private static List<Member> pack(Party party, Player owner, long now)
	{
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		final List<Player> near = new ArrayList<>();
		for (Player member : party.getMembers())
		{
			// У кого хозяина выкинуло из игры, тот минуту стоит и ни на что не влияет.
			if ((member == owner) || ((member.getInstanceId() == owner.getInstanceId()) && (member.calculateDistance2D(owner) <= NEAR) && !companions.abandoned(member) && !PhantomSecondWindow.visiting(member)))
			{
				near.add(member);
			}
		}
		final int chief = PhantomStandIn.awaited(PhantomPartyRoster.stand(near));
		final List<Member> result = new ArrayList<>();
		for (Player member : near)
		{
			if (member.isDead() && near.stream().noneMatch(other -> !other.isDead() && raises(other) && (other.calculateDistance2D(member) <= CARE)))
			{
				continue;
			}
			final PhantomTemplate.Role role = PersonalRoles.of(member);
			final boolean support = (role == PhantomTemplate.Role.HEALER) || (role == PhantomTemplate.Role.BUFFER);
			final boolean human = PhantomCompanionManager.living(member);
			final boolean mine = (member == owner) || (companions.commanderOf(member) == owner);
			final boolean cares = mine || (member.calculateDistance2D(owner) <= CARE);
			final boolean healer = (role == PhantomTemplate.Role.HEALER) && cares;
			final boolean standsIn = cares && (member.getObjectId() == chief) && PhantomStandIn.replaces(PhantomPartyRoster.stand(member));
			// Живой лекарь решает за свою ману сам.
			final int emptyAt = human ? 0 : healer ? HEALER_EMPTY : standsIn ? STAND_IN_EMPTY : 0;
			result.add(new Member(member.getObjectId(), member.isDead(), healer || standsIn, support && raises(member), !support && !human && mine && PhantomHunterOutfit.isCaster(member), !human && mine, emptyAt, percent(member.getCurrentHp(), member.getMaxHp()), percent(member.getCurrentMp(), member.getMaxMp())));
		}
		return result;
	}

	private static boolean raises(Player member)
	{
		return PhantomSupport.raises(member);
	}

	private static int percent(double current, double max)
	{
		return (int) ((current * 100) / Math.max(1, max));
	}

	/** Ведущему: ждать ли отставших. Ждут только своих и только тех, кто идёт следом: не ведущего, не того, кому велено стоять, и не уехавшего за покупкой. */
	static boolean waitsForPack(Player leading, Player owner, long now)
	{
		final Party party = leading.getParty();
		if (!PhantomPartyConfig.PHANTOM_PARTY_MIND || (party == null))
		{
			return false;
		}
		double farthest = 0;
		for (Player member : party.getMembers())
		{
			if ((member != leading) && !member.isDead() && (member.getInstanceId() == leading.getInstanceId()) && PhantomCompanionManager.getInstance().follows(member, owner) && !PhantomSecondWindow.visiting(member))
			{
				farthest = Math.max(farthest, leading.calculateDistance2D(member));
			}
		}
		final Gather gather = GATHERS.computeIfAbsent(leading, key -> new Gather());
		synchronized (gather)
		{
			return gathers(gather, farthest, now);
		}
	}

	/** Боец в паузе садится, если самому надо и его не трогают. Саппорта сажает его собственный отдых ({@link PhantomSupport#rest}): он знает, кого ещё лечить. */
	static boolean sits(Player phantom, Player owner, int reach, long now)
	{
		return (state(owner, now) == State.PAUSE) && !owner.isMoving() && !owner.isInCombat() && (phantom.calculateDistance2D(owner) <= reach) && !phantom.isInCombat() && !phantom.isMoving() && !PhantomSupport.attacked(phantom)
			&& ((percent(phantom.getCurrentHp(), phantom.getMaxHp()) < WELL) || (percent(phantom.getCurrentMp(), phantom.getMaxMp()) < HEALER_READY));
	}

	/** Игрок велел драться: пауза кончилась, лежачих больше не ждём. Пачки друга это не касается. Пока лежит он сам, новых не берут всё равно. */
	static void go(Player owner)
	{
		PhantomPartyRetreat.refuse(owner);
		final Party party = owner.getParty();
		final Map<Integer, Mind> minds = party == null ? null : MINDS.get(party);
		final Mind mind = minds == null ? null : minds.get(owner.getObjectId());
		if (mind == null)
		{
			return;
		}
		synchronized (mind)
		{
			// И тех, до кого сейчас никто не достаёт: лекарь вернётся — ждать заново не начнут.
			party.getMembers().stream().filter(Player::isDead).forEach(member -> mind.givenUp.add(member.getObjectId()));
			mind.ordered = true;
			mind.nextAt = 0;
		}
	}
}
