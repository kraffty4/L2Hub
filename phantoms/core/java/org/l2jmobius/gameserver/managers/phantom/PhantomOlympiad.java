// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.OlympiadConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.mechanics.olympiad.Olympiad;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * L2Hub: охотники на олимпиаде (docs/PHANTOMS.md, раздел 4.39; {@code HunterOlympiad} в PhantomHunters.ini) — «стать героем» в одиночку, когда соперники — охотники.
 * <ul>
 * <li>дворянство — охотник с {@code HunterOlympiadLevel} (76: к нему у охотника уже третья профа) становится дворянином, как после квеста;</li>
 * <li>бои по классу и 3×3 — {@code HunterOlympiadClassed}, {@code HunterOlympiadTeams} (раздел 4.196, {@link PhantomOlympiadQueueModel}); кто метит в герои — {@link PhantomHeroDream};</li>
 * <li>запись — в часы соревнований ({@code Olympiad.inCompPeriod}) раз в минуту дворяне с кача записываются на матч без класса, тем же путём, что игрок у менеджера
 * ({@link PhantomCompat#olympiadRegister}), шанс — {@code HunterOlympiadChance} × вспыльчивость, не больше {@code HunterOlympiadMax};</li>
 * <li>бой — на стадионе (матч ведёт Mobius: телепорт, отсчёт, итог, очки, герои периода): соперник по матчу дальше {@value #ENGAGE_RANGE} — бежать к нему,
 * ближе — бой напарника, хилер — сначала себя;</li>
 * <li>с {@code HunterCombatFixes} (раздел 4.131) — подготовка на стадионе: бафы арены, автососки, сильные скиллы первыми, без фармового AutoPlay; на дистанции держится, как на дуэли; в запись идёт только с третьей профой и оружием; пара подобрана — бросает кач и ждёт телепорта в городе; после матча — обратно на кач.</li>
 * </ul>
 * Записанный ходит в город, как обычно (матча можно ждать долго), но в рейды и PvP-ивенты его не берут. Настройки малого мира (матч от двоих, герои раз в неделю) —
 * патч {@code 0025-olympiad-small-world} c4-interlude.
 */
public final class PhantomOlympiad
{
	private static final Logger LOGGER = Logger.getLogger(PhantomOlympiad.class.getName());

	/** Запись и дворянство — не чаще раза в столько. */
	private static final long CONTROL_GAP = 60000;
	/** Соперник дальше — бежать к нему: атака AI цели вне видимости сбрасывается (как на PvP-ивентах, раздел 4.33). */
	private static final int ENGAGE_RANGE = 1200;
	/** Строка лога о бое — не чаще раза в столько на охотника. */
	private static final long NOTE_GAP = 30000;
	/** Mobius снимает эффекты и соски сразу после телепорта ({@code AbstractOlympiadGame.removals}): готовиться — чуть позже. */
	private static final long PREPARE_DELAY = 4000;
	/** Метка в {@link #_stadium}: уже подготовился. */
	private static final long PREPARED = 0;
	/** Ждущий матча проверяет, в городе ли он, не чаще раза в столько. */
	private static final long AWAIT_RETRY = 10000;
	/** Не дождался боя по классу или 3×3 за столько — выходит из очереди и пробует снова, хоть бы и общую. */
	private static final long QUEUE_PATIENCE = 900000;
	/** Баффер арены ({@code OlympiadManagerLink.ALLOWED_BUFFS}), скилл и уровень: Acumen, Empower, Concentration, Wind Walk, Berserker Spirit. */
	private static final int[][] MAGE_BUFFS =
	{
		{
			4355,
			3
		},
		{
			4356,
			3
		},
		{
			4351,
			6
		},
		{
			4342,
			2
		},
		{
			4352,
			2
		}
	};
	/** То же для воина и лучника: Haste, Might, Focus, Death Whisper, Berserker Spirit. */
	private static final int[][] FIGHTER_BUFFS =
	{
		{
			4357,
			2
		},
		{
			4345,
			3
		},
		{
			4359,
			3
		},
		{
			4360,
			3
		},
		{
			4352,
			2
		}
	};

	private long _lastControl;
	private final PhantomOlympiadWalk _walk = new PhantomOlympiadWalk();
	private final Map<Integer, Long> _lastNote = new ConcurrentHashMap<>();
	/** Кто на стадионе: с какого времени, {@link #PREPARED} — подготовился. */
	private final Map<Integer, Long> _stadium = new ConcurrentHashMap<>();
	/** Пара подобрана, ждёт телепорта: когда последний раз проверял, в городе ли. */
	private final Map<Integer, Long> _awaiting = new ConcurrentHashMap<>();
	/** Кто и когда встал в очередь класса или 3×3: там можно не дождаться никого. */
	private final Map<Integer, Long> _queued = new ConcurrentHashMap<>();

	private PhantomOlympiad()
	{
	}

	/**
	 * Из {@code PhantomHunterManager.control}: дворянство и запись.
	 * @param hunting охотники на каче, не в пати, живы
	 * @param now текущее время
	 */
	synchronized void control(List<Player> hunting, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_OLYMPIAD || ((now - _lastControl) < CONTROL_GAP))
		{
			return;
		}
		_lastControl = now;

		for (Player hunter : hunting)
		{
			if (!hunter.isNoble() && (hunter.getLevel() >= PhantomHuntersConfig.HUNTER_OLYMPIAD_LEVEL))
			{
				hunter.setNoble(true);
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " (" + hunter.getLevel() + ") became a noble.");
				if (Rnd.get(100) < 50)
				{
					PhantomChat.getInstance().hunterShout(hunter, Rnd.nextBoolean() ? "ну всё, я теперь дворянин, на оли пойду)" : "дворянство взял! кто на олимпиаду?");
				}
			}
		}
		if (!Olympiad.getInstance().inCompPeriod())
		{
			return;
		}

		leaveStaleQueues(now);
		int registered = 0;
		for (Player player : World.getPlayers())
		{
			// Пара подобрана: Mobius уже убрал её из очереди, а режим стадиона ещё не начался — номер матча держит место до телепорта.
			if (PhantomManager.getInstance().isPhantom(player) && (PhantomCompat.olympiadRegistered(player) || player.isInOlympiadMode() || (player.getOlympiadGameId() >= 0)))
			{
				// Начался бой его клана, а пары ещё нет: матч выдернул бы его прямо со стены.
				if (PhantomSiege.getInstance().inBattle(player) && leaveQueue(player))
				{
					LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " leaves the Olympiad queue for the siege of clan " + player.getClan().getName() + ".");
					continue;
				}
				registered++;
			}
		}
		final List<Player> candidates = new ArrayList<>();
		final Map<Integer, Integer> classes = new HashMap<>();
		for (Player hunter : hunting)
		{
			if (ready(hunter, now))
			{
				candidates.add(hunter);
				classes.merge(hunter.getBaseClass(), 1, Integer::sum);
			}
		}
		Collections.shuffle(candidates);
		// Метящие в герои (PhantomHeroDream) — первыми: мест на Олимпиаде мало.
		candidates.sort(Comparator.comparing(hunter -> !PhantomHeroDream.dreams(hunter)));
		registered += registerTeams(candidates, PhantomHuntersConfig.HUNTER_OLYMPIAD_MAX - registered, now);
		for (Player hunter : candidates)
		{
			if (registered >= PhantomHuntersConfig.HUNTER_OLYMPIAD_MAX)
			{
				break;
			}
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
			if (!PhantomHeroDream.dreams(hunter) && (Rnd.get(100.0) >= (PhantomHuntersConfig.HUNTER_OLYMPIAD_CHANCE * (template != null ? template.getTemper() : 1))))
			{
				continue;
			}
			final Player rival = PhantomHeroDream.getInstance().rival(hunter);
			final int rivalQueue = PhantomHeroDream.getInstance().rivalQueue(hunter);
			final boolean sameClass = (rival != null) && (rival.getBaseClass() == hunter.getBaseClass());
			final boolean classed = PhantomOlympiadQueueModel.classed(PhantomHuntersConfig.HUNTER_OLYMPIAD_CLASSED, PhantomCompat.olympiadClassQueue(hunter.getBaseClass()), classes.getOrDefault(hunter.getBaseClass(), 1), OlympiadConfig.OLYMPIAD_CLASSED, rivalQueue, sameClass, Rnd.get(100));
			// Бои по классу на этой неделе кончились — остаются общие.
			final boolean own = classed && PhantomCompat.olympiadRegister(hunter, true);
			if (own || PhantomCompat.olympiadRegister(hunter, false))
			{
				if (own)
				{
					_queued.put(hunter.getObjectId(), now);
				}
				else
				{
					_queued.remove(hunter.getObjectId());
				}
				registered++;
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " (" + hunter.getLevel() + ") registers for the Olympiad" + (own ? ", class match" : "") + ((own ? sameClass && (rivalQueue == PhantomOlympiadQueueModel.CLASSED) : rivalQueue == PhantomOlympiadQueueModel.OPEN) ? ", seeks a rematch with " + rival.getName() : "") + " (" + registered + " hunters).");
			}
		}
	}

	/** Может записаться сейчас. */
	private static boolean ready(Player hunter, long now)
	{
		if (!hunter.isNoble() || hunter.isInOlympiadMode() || PhantomCompat.olympiadRegistered(hunter) || PhantomEvents.getInstance().isBusy(hunter) || (PhantomRaid.getInstance().raidOf(hunter) != null) || ((hunter.getClan() != null) && PhantomSiege.soon(hunter.getClan(), now)))
		{
			return false;
		}
		// Профессию и оружие охотник покупает сам. Если кончились стрелы или болты, сначала сходит за ними в город.
		if (PhantomHuntersConfig.HUNTER_COMBAT_FIXES && ((hunter.getPlayerClass().level() < 3) || (hunter.getActiveWeaponInstance() == null) || PhantomHunterOutfit.outOfAmmo(hunter)))
		{
			return false;
		}
		// Победитель периода сначала забирает геройство у монумента (PhantomHeroClaim), а потом снова записывается.
		return !PhantomHeroClaim.wantsTown(hunter, PhantomData.getInstance().getTemplate(hunter.getName()), now);
	}

	/**
	 * Бои 3×3: соперники ждущей команде, изредка — две команды охотников. Неполный набор не записывает: команды простояли бы зря.
	 * @param candidates кто может записаться; записанных отсюда убирает
	 * @param places сколько ещё охотников можно записать
	 * @return сколько записал
	 */
	private int registerTeams(List<Player> candidates, int places, long now)
	{
		final int[] queue = PhantomHuntersConfig.HUNTER_OLYMPIAD_TEAMS ? PhantomCompat.olympiadTeams() : null;
		if (queue == null)
		{
			return 0;
		}
		int registered = 0;
		// Без очков или без боёв 3×3 на этой неделе один человек отказывает всей тройке, а метящие в герои стоят в списке первыми.
		final List<Player> free = new ArrayList<>(candidates);
		free.removeIf(hunter -> !PhantomCompat.olympiadTeamReady(hunter));
		for (int left = PhantomOlympiadQueueModel.teams(queue[0], queue[1], Math.min(places, free.size()), Rnd.get(100)); left > 0; left--)
		{
			final List<Player> team = new ArrayList<>();
			// Двух хилеров в тройку не берём, если есть кого.
			for (int healers = 1; (healers <= PhantomOlympiadQueueModel.TEAM_SIZE) && (team.size() < PhantomOlympiadQueueModel.TEAM_SIZE); healers += 2)
			{
				for (Player hunter : free)
				{
					if ((team.size() < PhantomOlympiadQueueModel.TEAM_SIZE) && !team.contains(hunter) && (!healer(hunter) || (team.stream().filter(PhantomOlympiad::healer).count() < healers)))
					{
						team.add(hunter);
					}
				}
			}
			free.removeAll(team);
			if ((team.size() < PhantomOlympiadQueueModel.TEAM_SIZE) || !PhantomCompat.olympiadRegisterTeam(team))
			{
				break;
			}
			candidates.removeAll(team);
			registered += team.size();
			team.forEach(hunter -> _queued.put(hunter.getObjectId(), now));
			LOGGER.info(getClass().getSimpleName() + ": " + team.get(0).getName() + ", " + team.get(1).getName() + " and " + team.get(2).getName() + " register for the Olympiad, 3x3 match.");
		}
		return registered;
	}

	private static boolean healer(Player hunter)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		return (template != null) && (template.getRole() == PhantomTemplate.Role.HEALER);
	}

	/** Очереди класса и 3×3 могут не набраться весь вечер: заждавшийся выходит. */
	private void leaveStaleQueues(long now)
	{
		_queued.entrySet().removeIf(entry ->
		{
			final Player hunter = World.getPlayer(entry.getKey());
			if ((hunter == null) || (PhantomCompat.olympiadQueue(hunter) == PhantomOlympiadQueueModel.NONE))
			{
				return true;
			}
			if ((now - entry.getValue()) < QUEUE_PATIENCE)
			{
				return false;
			}
			if (PhantomCompat.olympiadUnregister(hunter))
			{
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " leaves the Olympiad queue: no opponents for " + (QUEUE_PATIENCE / 60000) + " minutes.");
			}
			return true;
		});
	}

	/**
	 * Снять с очереди того, кому пары ещё не подобрали.
	 * @return в очереди его больше нет; {@code false} — матч уже его
	 */
	boolean leaveQueue(Player player)
	{
		if (player.isInOlympiadMode() || (player.getOlympiadGameId() >= 0) || !PhantomCompat.olympiadUnregister(player))
		{
			return false;
		}
		_queued.remove(player.getObjectId());
		return true;
	}

	/**
	 * @return записан на матч или на стадионе — в рейд и на PvP-ивент не брать
	 */
	public boolean isBusy(Player player)
	{
		return player.isInOlympiadMode() || PhantomCompat.olympiadRegistered(player);
	}

	/**
	 * Тик охотника (из {@code PhantomHunterManager.think}, до смерти и фаз): на стадионе — бой матча.
	 * @return {@link PhantomEvents.Drive#FIGHTS} — на стадионе, правила кача не трогать; иначе {@link PhantomEvents.Drive#NONE}
	 */
	PhantomEvents.Drive drive(Player player, PhantomTemplate template, long now)
	{
		synchronized (OlympiadStartKick.lockFor(player.getObjectId()))
		{
			if (!OlympiadActionPace.allowDecision(player, now)) return PhantomEvents.Drive.FIGHTS;
			if (player.isInOlympiadMode())
			{
				PhantomHeroDream.getInstance().onStadium(player, opponent(player));
			}
			else
			{
				PhantomHeroDream.getInstance().offStadium(player);
			}
			return driveLocked(player, template, now);
		}
	}

	private PhantomEvents.Drive driveLocked(Player player, PhantomTemplate template, long now)
	{
		if (!player.isInOlympiadMode())
		{
			// Пара подобрана, идёт отсчёт до телепорта (раздел 4.131): ждать в городе, а не на споте.
			if (PhantomHuntersConfig.HUNTER_COMBAT_FIXES && (player.getOlympiadGameId() >= 0) && !player.isDead() && PhantomCompat.olympiadRegistered(player))
			{
				awaitMatch(player, now);
				return PhantomEvents.Drive.FIGHTS;
			}
			_walk.clear(player);
			_awaiting.remove(player.getObjectId());
			if (_stadium.remove(player.getObjectId()) == null)
			{
				return PhantomEvents.Drive.NONE;
			}
			PhantomHunterOutfit.afterOlympiad(player);
			return PhantomEvents.Drive.DONE;
		}
		// Отсчёт до боя, телепорт, каст, лежит — ждёт; матч и итог ведёт Mobius.
		final boolean fixes = PhantomHuntersConfig.HUNTER_COMBAT_FIXES;
		if (fixes)
		{
			prepare(player, now);
		}
		if (!player.isOlympiadStart() || player.isDead() || player.isTeleporting() || (!fixes && player.isCastingNow()))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		if (fixes)
		{
			// Сидящему и лежащему атака не дойдёт: сперва встать (раздел 4.119). Слуга бьёт соперника, даже пока хозяин кастует.
			if (player.isFakeDeath())
			{
				player.stopFakeDeath(true);
				return PhantomEvents.Drive.FIGHTS;
			}
			if (player.isSitting())
			{
				player.standUp();
				return PhantomEvents.Drive.FIGHTS;
			}
			final Player rival = opponent(player);
			if (rival != null)
			{
				PhantomSummoner.olympiadAssist(player, rival);
			}
			if (player.isCastingNow())
			{
				return PhantomEvents.Drive.FIGHTS;
			}
		}
		if ((template != null) && (template.getRole() == PhantomTemplate.Role.HEALER) && (fixes ? PhantomSupport.olympiadAct(player, now) : PhantomSupport.act(player, player, template.getRole(), now)))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		final Player opponent = opponent(player);
		if (opponent == null)
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		// Свои навыки хроники на стадионе (точка расширения PhantomCompat).
		if (PhantomCompat.olympiadSkills(player, opponent, now))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		final int distance = (int) player.calculateDistance2D(opponent);
		if (distance > ENGAGE_RANGE)
		{
			_walk.clear(player);
			if (!player.isMoving())
			{
				player.setRunning();
				player.getAI().setIntentionMoveTo(new Location(opponent.getX(), opponent.getY(), opponent.getZ()));
			}
			note(player, "runs to " + opponent.getName() + " on the Olympiad stadium (" + distance + ")", now);
			return PhantomEvents.Drive.FIGHTS;
		}
		if (fixes && _walk.around(player, opponent, now))
		{
			note(player, "goes around an obstacle on the Olympiad stadium (" + distance + ")", now);
			return PhantomEvents.Drive.FIGHTS;
		}
		if (fixes && PhantomTactics.kiteFrom(player, opponent, now))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		note(player, "fights " + opponent.getName() + " on the Olympiad stadium (HP " + (int) ((player.getCurrentHp() * 100) / Math.max(1, player.getMaxHp())) + "% vs " + (int) ((opponent.getCurrentHp() * 100) / Math.max(1, opponent.getMaxHp())) + "%)", now);
		PhantomCompanionManager.fight(player, opponent);
		return PhantomEvents.Drive.FIGHTS;
	}

	/**
	 * Пара подобрана, до телепорта на стадион идёт отсчёт (раздел 4.131): охотник бросает кач, уходит в город, как свитком возврата, и ждёт там.
	 * Раньше он качался до самого телепорта, умирал на споте, и Mobius отменял матч и снимал очки.
	 */
	private void awaitMatch(Player player, long now)
	{
		final Long since = _awaiting.get(player.getObjectId());
		if (((since != null) && ((now - since) < AWAIT_RETRY)) || player.isTeleporting())
		{
			return;
		}
		_awaiting.put(player.getObjectId(), now);
		if (player.isInsideZone(ZoneId.PEACE))
		{
			return;
		}
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		player.abortAttack();
		player.abortCast();
		player.setTarget(null);
		player.getAI().setIntentionActive();
		if (player.isSitting())
		{
			player.standUp();
		}
		player.teleToLocation(MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN), true);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " leaves the hunt for town: the Olympiad match is about to start.");
	}

	/**
	 * Подготовка на стадионе, один раз за матч (раздел 4.131): до этого охотник входил в бой без бафов и соск, а фармовый AutoPlay сбрасывал цель-игрока.
	 */
	private void prepare(Player player, long now)
	{
		final Long since = _stadium.putIfAbsent(player.getObjectId(), now);
		if ((since == null) || (since == PREPARED) || ((now - since) < PREPARE_DELAY) || player.isTeleporting())
		{
			return;
		}
		_stadium.put(player.getObjectId(), PREPARED);
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		// Банки пьёт AutoUse: телепорт мог его остановить.
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
		PhantomHunterOutfit.olympiadSetup(player);
		// Пять бафов, как даёт баффер арены. Счётчик живого игрока не тратим: к NPC фантом не ходит, а на Classic и Essence счётчика нет.
		int buffs = 0;
		final Player rival = opponent(player);
		for (int[] usual : PhantomHunterOutfit.caster(player) ? MAGE_BUFFS : FIGHTER_BUFFS)
		{
			final int[] buff = PhantomHeroDream.getInstance().arenaBuff(player, rival, usual);
			final Skill skill = SkillData.getInstance().getSkill(buff[0], buff[1]);
			if (skill == null)
			{
				continue;
			}
			skill.applyEffects(player, player);
			final Summon summon = PhantomCompat.servitor(player);
			if (summon != null)
			{
				skill.applyEffects(summon, summon);
			}
			buffs++;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " prepares on the Olympiad stadium: " + buffs + " buffs, " + player.getAutoSoulShot().size() + " auto shots.");
	}

	/**
	 * Соперник по матчу: тот же матч ({@code getOlympiadGameId}), другая сторона. В бою 3×3 — кого уже бьёт, иначе ближайший.
	 */
	private static Player opponent(Player player)
	{
		Player nearest = null;
		double best = Double.MAX_VALUE;
		for (Player other : World.getPlayers())
		{
			if ((other != player) && other.isInOlympiadMode() && (other.getOlympiadGameId() == player.getOlympiadGameId()) && (other.getOlympiadSide() != player.getOlympiadSide()) && !other.isDead())
			{
				if (other == player.getTarget())
				{
					return other;
				}
				final double distance = player.calculateDistance2D(other);
				if (distance < best)
				{
					best = distance;
					nearest = other;
				}
			}
		}
		return nearest;
	}

	private void note(Player player, String what, long now)
	{
		final Long last = _lastNote.get(player.getObjectId());
		if ((last == null) || ((now - last) >= NOTE_GAP))
		{
			_lastNote.put(player.getObjectId(), now);
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " " + what + ".");
		}
	}

	public static PhantomOlympiad getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomOlympiad INSTANCE = new PhantomOlympiad();
	}
}
