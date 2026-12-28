// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.npc.AggroInfo;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Means;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Reason;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.State;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Style;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Task;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Trial;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/**
 * L2Hub: испытания клана охотников (ключ {@code HunterClanTrials}, по умолчанию выключен). Незнакомого — и пешку, и живого — клан берёт не по броску, а за дело;
 * задание — по стилю клана и по силам кандидату ({@link PhantomClanTrialModel#choose}). Друга клана берут как раньше.<br>
 * Дела считаются по событиям сервера: урон самого кандидата по мобу, лечение, которое состоялось, сделка, которая прошла. Запись — в глобальных переменных мира по objectId
 * кандидата и привязана к клану, поэтому смена главы и рестарт её не трогают: смена состояния — сразу в базу, ход — раз в минуту. Выключенный ключ ставит всё на паузу.
 */
final class PhantomClanTrials
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClanTrials.class.getName());

	private static final String VARIABLE = "L2HubClanTrial_";
	private static final long HOUR = 3600000L;
	private static final long SAVE_GAP = 60000;
	/** Больше за один тик не списывается: сервер подвис — срок кандидата не виноват. */
	private static final long TICK_MAX = 60000;
	/** Соклановец или босс не дальше — «вместе». */
	private static final int RANGE = 3000;
	/** Лечил или поднимал не раньше — участвовал, мс. */
	private static final long SUPPORT_FRESH = 60000;
	private static final long HEAL_GAP = 3000;
	private static final double INJURED = 0.7;
	/** Поднял мёртвого — за столько лечений. */
	private static final int REVIVE_WORTH = 5;
	/** Соклановец не дальше стольких уровней — пойдёт с кандидатом в пати. */
	private static final int MATE_LEVELS = 5;
	private static final int BOSS_BELOW = 8;
	private static final int BOSS_ABOVE = 3;
	/** Пешек на испытании у одного клана разом. */
	private static final int PER_CLAN = 3;
	private static final long PARTY_GAP = 600000;
	private static final long OFFER_GAP = 120000;
	/** Окон «вступить в клан?» само собой; дальше — когда кандидат напишет. */
	private static final int OFFERS = 3;
	/** Кандидата нет в мире столько — запись убирается. */
	private static final long FORGET = 30 * 24 * HOUR;
	private static final long SAY_GAP = 5000;

	private static final Pattern TRIAL = Pattern.compile("(испытани|\\btrial\\b)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern CANCEL = Pattern.compile("(отмен|отказ|передумал|не хочу|не буду|брос|cancel|quit|give up|drop)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	/** «Как отменить?», «не отменяй», «не хочу бросать» — не отказ. */
	private static final Pattern NOT_CANCEL = Pattern.compile("(\\bкак\\b|\\bhow\\b|\\bне\\s+((буду|хочу|стану|надо)\\s+)?(отмен|отказ|брос|передум)|(not|don't|won't)\\s+(cancel|quit|give up|drop))", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

	/** objectId кандидата → испытание. */
	private final Map<Integer, Trial> _trials = new ConcurrentHashMap<>();
	private final Set<Integer> _dirty = ConcurrentHashMap.newKeySet();
	/** objectId → когда последний раз лечил или поднимал кого-то в бою, мс. */
	private final Map<Integer, Long> _support = new ConcurrentHashMap<>();
	/** objectId → {сколько окон показано, когда можно следующее}. */
	private final Map<Integer, long[]> _offers = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextParty = new ConcurrentHashMap<>();
	private boolean _listening;
	private long _last;
	private long _nextSave;

	private PhantomClanTrials()
	{
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Trial trial = PhantomClanTrialModel.decode(String.valueOf(entry.getValue()));
				if (trial != null)
				{
					try
					{
						_trials.put(Integer.parseInt(entry.getKey().substring(VARIABLE.length())), trial);
					}
					catch (NumberFormatException e)
					{
						LOGGER.warning(getClass().getSimpleName() + ": skipping " + entry.getKey() + ".");
					}
				}
			}
		}
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_TRIALS;
	}

	// ---------- Начало и конец ----------

	/**
	 * Клан зовёт незнакомую пешку, и та согласна.
	 * @return {@code true} — клан берёт через испытание: принимать сейчас не надо
	 */
	boolean begin(Clan clan, Player leader, Player candidate)
	{
		if (!enabled())
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final Trial trial = of(candidate);
		if ((trial != null) && (trial.open() || ((trial.clan() == clan.getId()) && (PhantomClanTrialModel.retryAt(trial) > now))))
		{
			return true;
		}
		// Ушедшие из мира места не держат: их испытание стоит, пока они не вернутся.
		if (_trials.entrySet().stream().filter(entry -> (entry.getValue().clan() == clan.getId()) && entry.getValue().open() && phantom(entry.getValue()) && (World.getPlayer(entry.getKey()) != null)).count() < PER_CLAN)
		{
			start(clan, leader, candidate, now);
		}
		return true;
	}

	/**
	 * Живой просится в клан и ни с кем в нём не дружит.
	 * @return ответ главы: началось, идёт или рано повторять
	 */
	PhantomHunterClans.Answer decide(Player leader, Player player, Clan clan)
	{
		final long now = System.currentTimeMillis();
		final String who = PhantomHunterManager.describe(player) + " просится в твой клан «" + clan.getName() + "»";
		final Trial trial = of(player);
		if ((trial != null) && trial.open())
		{
			tell(player, trial);
			if (trial.clan() != clan.getId())
			{
				return new PhantomHunterClans.Answer(false, "on trial in " + trial.clanName(), who + ", но он уже проходит испытание клана «" + trial.clanName() + "» — пусть сначала закончит его или отменит", PhantomSpeech.format("ты ж у «%s» испытание проходишь. закончи или отмени, потом приходи", trial.clanName()));
			}
			return new PhantomHunterClans.Answer(false, "on trial", who + ". Испытание он ещё не прошёл: " + fact(trial) + ". Скажи, чтобы сначала закончил", PhantomSpeech.format("сначала испытание. у тебя пока %s из %s", trial.done(), trial.goal()));
		}
		if ((trial != null) && (trial.clan() == clan.getId()) && (PhantomClanTrialModel.retryAt(trial) > now))
		{
			tell(player, trial);
			return new PhantomHunterClans.Answer(false, "trial retry later", who + ". Он уже пробовал и не прошёл, новое испытание — позже; скажи, что пока рано", "рано ещё. передохни, потом дам новое испытание");
		}
		final Trial next = start(clan, leader, player, now);
		return new PhantomHunterClans.Answer(false, "trial given: " + next.kind() + " " + next.goal(), who + ". Ты его почти не знаешь и дал испытание: " + fact(next) + ". Справится — возьмёшь. Скажи ему это", offer(next));
	}

	private Trial start(Clan clan, Player leader, Player candidate, long now)
	{
		final Style style = PhantomClanTrialModel.style(clan.getId());
		final boolean phantom = PhantomManager.getInstance().isPhantom(candidate);
		final Task task = PhantomClanTrialModel.choose(style, role(candidate), candidate.getLevel(), new Means(phantom, mate(clan, candidate) != null, boss(candidate.getLevel()), PhantomStores.any()), PhantomMarket.rateFactor());
		final Trial old = of(candidate);
		final int attempt = (old != null) && (old.clan() == clan.getId()) && (old.state() != State.ACCEPTED) ? old.attempt() + 1 : 1;
		final Trial trial = new Trial(clan.getId(), clan.getName(), candidate.getName(), style, task.kind(), candidate.getLevel(), task.goal(), 0, PhantomHuntersConfig.HUNTER_CLAN_TRIAL_HOURS * HOUR, attempt, State.RUN, Reason.NONE, now, "");
		_offers.remove(candidate.getObjectId());
		_nextParty.remove(candidate.getObjectId());
		_trials.put(candidate.getObjectId(), trial);
		write(candidate.getObjectId(), trial);
		store(candidate.getObjectId());
		LOGGER.info(getClass().getSimpleName() + ": " + leader.getName() + " gives " + candidate.getName() + " (" + candidate.getLevel() + ") the trial of clan " + clan.getName() + ": " + style + ", " + task.kind() + " " + task.goal() + ", attempt " + attempt + ".");
		tell(candidate, trial);
		return trial;
	}

	/**
	 * Кандидат отказывается сам.
	 * @return было что отменять
	 */
	boolean cancel(Player player)
	{
		final Trial trial = of(player);
		if ((trial == null) || !trial.open())
		{
			return false;
		}
		change(player.getObjectId(), was -> was.open() ? was.to(State.CANCELLED, Reason.NONE, System.currentTimeMillis()) : was);
		return true;
	}

	/** Испытание этого клана выполнено, место за кандидатом. */
	boolean passed(Player player, Clan clan)
	{
		final Trial trial = enabled() ? of(player) : null;
		return (trial != null) && (trial.state() == State.PASSED) && (trial.clan() == clan.getId());
	}

	/** У кандидата с этим кланом незаконченное дело: сам клан его мимо испытания не зовёт. */
	boolean pending(Clan clan, Player player)
	{
		final Trial trial = enabled() ? of(player) : null;
		return (trial != null) && (trial.clan() == clan.getId()) && (trial.state() != State.ACCEPTED);
	}

	/**
	 * Шёпот соклановцу: «как там испытание», «отмени испытание».
	 * @return ответили
	 */
	boolean onWhisper(Player speaker, Player phantom, Clan clan, String text)
	{
		if (!enabled() || (text == null) || !TRIAL.matcher(text).find())
		{
			return false;
		}
		final Trial trial = of(speaker);
		if ((trial == null) || (trial.clan() != clan.getId()))
		{
			return false;
		}
		if (trial.open() && CANCEL.matcher(text).find() && !NOT_CANCEL.matcher(text).find())
		{
			// Ответит глава, а его нет — система: так при любой отмене.
			cancel(speaker);
			return true;
		}
		tell(speaker, trial);
		PhantomChat.getInstance().hunterEvent(phantom, speaker, "CLAN_TRIAL_ASK", PhantomHunterManager.describe(speaker) + " спрашивает про испытание твоего клана: " + fact(trial) + ". Ответь коротко", trial.state() == State.RUN ? PhantomSpeech.format("по испытанию у тебя %s из %s", trial.done(), trial.goal()) : trial.state() == State.PASSED ? "испытание ты прошёл, вступай" : "испытание закрыто. хочешь ещё раз — просись у главы", SAY_GAP, true);
		return true;
	}

	/** Команда {@code .clans trial [cancel]}. */
	String command(Player player, boolean cancel)
	{
		if (!enabled())
		{
			return tr("Испытания кланов выключены в настройках сервера.");
		}
		if (cancel)
		{
			return cancel(player) ? null : tr("Отменять нечего: испытания у тебя сейчас нет.");
		}
		final Trial trial = of(player);
		return trial == null ? tr("Испытания у тебя нет. Попросись в клан пешек: шепни его главе.") : explain(trial, System.currentTimeMillis());
	}

	/** @return рассказ об испытании этого игрока; {@code null} — испытания нет */
	String mine(Player player)
	{
		final Trial trial = enabled() ? of(player) : null;
		return trial == null ? null : explain(trial, System.currentTimeMillis());
	}

	// ---------- Ход ----------

	/** Раз в 10 с из {@link PhantomHunterClans#control}. */
	void control(long now)
	{
		if (!enabled())
		{
			_last = 0;
			flush();
			return;
		}
		if (!_listening)
		{
			_listening = true;
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_DEATH, (OnCreatureDeath event) -> onDeath(event), this));
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_SKILL_USE, (OnCreatureSkillUse event) -> onSkillUse(event), this));
		}
		final long spent = _last == 0 ? 0 : Math.max(0, Math.min(TICK_MAX, now - _last));
		_last = now;
		for (Map.Entry<Integer, Trial> entry : _trials.entrySet())
		{
			final int id = entry.getKey();
			final Player candidate = World.getPlayer(id);
			if (candidate == null)
			{
				if ((now - entry.getValue().at()) > FORGET)
				{
					forget(id);
				}
			}
			else if (entry.getValue().open() && !PhantomManager.ownerAway(candidate))
			{
				step(candidate, entry.getValue(), spent, now);
			}
		}
		if (now >= _nextSave)
		{
			_nextSave = now + SAVE_GAP;
			flush();
		}
	}

	private void step(Player candidate, Trial trial, long spent, long now)
	{
		final int id = candidate.getObjectId();
		final Clan clan = ClanTable.getInstance().getClan(trial.clan());
		// Имя — тоже: id распущенного клана Mobius после рестарта отдаёт новому.
		if (!trial.name().equals(candidate.getName()) || (clan == null) || !clan.getName().equals(trial.clanName()) || !PhantomHunterClans.isHunterClan(clan) || PhantomClanFate.closing(clan))
		{
			settle(id, State.REFUSED, Reason.CLAN_GONE, now);
			return;
		}
		if (candidate.getClan() != null)
		{
			settle(id, candidate.getClan() == clan ? State.ACCEPTED : State.REFUSED, candidate.getClan() == clan ? Reason.NONE : Reason.OTHER_CLAN, now);
			return;
		}
		for (Player mate : online(clan))
		{
			if (PhantomRelations.getInstance().isEnemy(mate, candidate) || (phantom(trial) && PhantomRelations.getInstance().isEnemy(candidate, mate)))
			{
				settle(id, State.REFUSED, Reason.ENEMY, now);
				return;
			}
		}
		final Trial next = change(id, was -> PhantomClanTrialModel.tick(was, spent, now));
		if (next == null)
		{
			return;
		}
		if (next.state() == State.PASSED)
		{
			admit(candidate, clan, now);
		}
		else if ((next.state() == State.RUN) && phantom(next) && ((next.kind() == Kind.TOGETHER) || (next.kind() == Kind.SUPPORT)) && !candidate.isInParty() && !candidate.isDead() && !busy(candidate) && (now >= _nextParty.getOrDefault(id, 0L)))
		{
			// Живой зовёт соклановцев сам, пешке пати находит клан.
			_nextParty.put(id, now + PARTY_GAP);
			final Player mate = mate(clan, candidate);
			final String refusal = mate == null ? "nobody of its level" : PhantomHunterParty.getInstance().ask(mate, candidate, true, now);
			LOGGER.info(getClass().getSimpleName() + ": " + candidate.getName() + " needs a party for the trial of " + clan.getName() + ": " + (refusal == null ? "with " + mate.getName() : refusal) + ".");
		}
	}

	/** Выполнил: пешку глава принимает сам, живому — окно. */
	private void admit(Player candidate, Clan clan, long now)
	{
		final int id = candidate.getObjectId();
		final Player leader = clan.getLeader() == null ? null : clan.getLeader().getPlayer();
		if (candidate.getClanJoinExpiryTime() > now)
		{
			change(id, was -> was.waits(Reason.PENALTY));
			return;
		}
		if ((leader == null) || !leader.isOnline())
		{
			change(id, was -> was.waits(Reason.LEADER_AWAY));
			return;
		}
		final boolean phantom = PhantomManager.getInstance().isPhantom(candidate);
		final long[] offer = _offers.computeIfAbsent(id, key -> new long[2]);
		if (!phantom && ((offer[0] >= OFFERS) || (now < offer[1]) || candidate.isDead() || candidate.isInCombat() || candidate.isInOlympiadMode() || candidate.isOnEvent() || candidate.isInStoreMode() || candidate.isProcessingRequest()))
		{
			return;
		}
		if (!clan.checkClanJoinCondition(leader, candidate, 0))
		{
			offer[1] = now + OFFER_GAP;
			change(id, was -> was.waits(Reason.FULL));
			return;
		}
		change(id, was -> was.waits(Reason.NONE));
		if (phantom)
		{
			if (PhantomHunterClans.getInstance().join(clan, leader, candidate, false))
			{
				settle(id, State.ACCEPTED, Reason.NONE, now);
			}
			return;
		}
		if (PhantomCompat.askJoinClan(leader, candidate))
		{
			offer[0]++;
			offer[1] = now + OFFER_GAP;
		}
	}

	private void settle(int id, State state, Reason reason, long now)
	{
		change(id, was -> was.open() ? was.to(state, reason, now) : was);
	}

	/** Единственное место, где испытание меняется: новое состояние — сразу в базу и кандидату. */
	private Trial change(int id, UnaryOperator<Trial> how)
	{
		final Trial[] was = new Trial[1];
		final Trial next = _trials.computeIfPresent(id, (key, trial) ->
		{
			was[0] = trial;
			final Trial changed = how.apply(trial);
			if (changed != trial)
			{
				write(key, changed);
				_dirty.add(key);
			}
			return changed;
		});
		if ((next == null) || (next == was[0]))
		{
			return next;
		}
		if ((next.state() != was[0].state()) || (next.reason() != was[0].reason()))
		{
			store(id);
			ThreadPool.execute(() -> announce(id, next));
		}
		else if (((next.done() * 4) / next.goal()) > ((was[0].done() * 4) / was[0].goal()))
		{
			tell(World.getPlayer(id), next);
		}
		return next;
	}

	// ---------- События сервера ----------

	private boolean running(Player player, Kind... kinds)
	{
		final Trial trial = player == null ? null : _trials.get(player.getObjectId());
		if ((trial == null) || (trial.state() != State.RUN))
		{
			return false;
		}
		for (Kind kind : kinds)
		{
			if (trial.kind() == kind)
			{
				return true;
			}
		}
		return false;
	}

	/** До раздачи опыта: список урона моба ещё цел, слуги считаются хозяину. */
	private void onDeath(OnCreatureDeath event)
	{
		if (!enabled() || _trials.isEmpty() || !(event.getTarget() instanceof Attackable) || !event.getTarget().isMonster())
		{
			return;
		}
		final Attackable mob = (Attackable) event.getTarget();
		final Map<Player, Long> damage = new HashMap<>();
		long total = 0;
		for (AggroInfo info : mob.getAggroList().values())
		{
			total += info.getDamage();
			final Player player = info.getAttacker() == null ? null : info.getAttacker().asPlayer();
			if (player != null)
			{
				damage.merge(player, info.getDamage(), Long::sum);
			}
		}
		final Set<Player> around = new HashSet<>(damage.keySet());
		final Player killer = event.getAttacker() == null ? null : event.getAttacker().asPlayer();
		if ((killer != null) && killer.isInParty())
		{
			around.addAll(killer.getParty().getMembers());
		}
		final long now = System.currentTimeMillis();
		for (Player player : around)
		{
			if (running(player, Kind.HUNT, Kind.TOGETHER, Kind.RAID) && counts(player, _trials.get(player.getObjectId()), mob, damage.getOrDefault(player, 0L), total, now))
			{
				change(player.getObjectId(), was -> PhantomClanTrialModel.add(was, 1, now));
			}
		}
	}

	private boolean counts(Player player, Trial trial, Attackable mob, long damage, long total, long now)
	{
		if (trial == null)
		{
			return false;
		}
		final int below = player.getLevel() - mob.getLevel();
		final boolean supported = (now - _support.getOrDefault(player.getObjectId(), 0L)) <= SUPPORT_FRESH;
		switch (trial.kind())
		{
			case HUNT:
			{
				return (below <= PhantomClanTrialModel.HUNT_GAP) && PhantomClanTrialModel.own(damage, total);
			}
			case RAID:
			{
				return mob.isRaid() && !mob.isRaidMinion() && (below <= PhantomClanTrialModel.RAID_GAP) && (player.calculateDistance2D(mob) <= RANGE) && (PhantomClanTrialModel.raider(damage, total) || supported);
			}
			case TOGETHER:
			{
				return (below <= PhantomClanTrialModel.TOGETHER_GAP) && ((damage > 0) || supported) && withClan(player, trial.clan());
			}
			default:
			{
				return false;
			}
		}
	}

	private static boolean withClan(Player player, int clanId)
	{
		if (!player.isInParty())
		{
			return false;
		}
		for (Player member : player.getParty().getMembers())
		{
			if ((member != player) && (member.getClanId() == clanId) && !member.isDead() && (member.calculateDistance2D(player) <= RANGE))
			{
				return true;
			}
		}
		return false;
	}

	/** Событие приходит в начале каста, поэтому дело засчитывается после него: цель и правда поправилась или встала. */
	private void onSkillUse(OnCreatureSkillUse event)
	{
		if (!enabled() || _trials.isEmpty() || !(event.getCaster() instanceof Player) || !running((Player) event.getCaster(), Kind.SUPPORT, Kind.TOGETHER, Kind.RAID))
		{
			return;
		}
		final Player healer = (Player) event.getCaster();
		final Skill skill = event.getSkill();
		final boolean revive = skill.hasEffectType(EffectType.RESURRECTION);
		if (!revive && !skill.hasEffectType(EffectType.HEAL))
		{
			return;
		}
		for (WorldObject object : PhantomCompat.skillTargets(event))
		{
			if (!(object instanceof Player) || (object == healer))
			{
				continue;
			}
			final Player target = (Player) object;
			final double hp = target.getCurrentHp();
			if (revive ? !target.isDead() : target.isDead() || !target.isInCombat() || (hp >= (target.getMaxHp() * INJURED)))
			{
				continue;
			}
			// Рес ещё надо принять.
			ThreadPool.schedule(() -> helped(healer, target, revive, hp), skill.getHitTime() + (revive ? 10000 : 500));
			return;
		}
	}

	private void helped(Player healer, Player target, boolean revive, double before)
	{
		if (!enabled() || !healer.isOnline() || target.isDead() || (!revive && (target.getCurrentHp() <= before)))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final Long last = _support.get(healer.getObjectId());
		if ((last != null) && ((now - last) < HEAL_GAP))
		{
			return;
		}
		_support.put(healer.getObjectId(), now);
		if (running(healer, Kind.SUPPORT))
		{
			change(healer.getObjectId(), was -> PhantomClanTrialModel.add(was, revive ? REVIVE_WORTH : 1, now));
		}
	}

	/**
	 * Сделка с пешкой прошла: товар и адена уже у новых хозяев.
	 * @param player живой покупатель или продавец
	 * @param adena сумма сделки
	 */
	void onDeal(Player player, int itemId, long adena)
	{
		if (enabled() && running(player, Kind.DEAL))
		{
			change(player.getObjectId(), was -> PhantomClanTrialModel.deal(was, itemId, adena, System.currentTimeMillis()));
		}
	}

	// ---------- Слова ----------

	/** Конец, приём или новая причина ждать: живому — глава шёпотом и точная строка системы, пешке — запись в лог. */
	private void announce(int id, Trial trial)
	{
		final Player candidate = World.getPlayer(id);
		LOGGER.info(getClass().getSimpleName() + ": trial of clan " + trial.clanName() + " for " + trial.name() + " — " + trial.state() + (trial.reason() == Reason.NONE ? "" : " (" + trial.reason() + ")") + ", " + trial.kind() + " " + trial.done() + "/" + trial.goal() + ".");
		if ((candidate == null) || PhantomManager.getInstance().isPhantom(candidate))
		{
			return;
		}
		tell(candidate, trial);
		final String line = line(trial);
		final Clan clan = ClanTable.getInstance().getClan(trial.clan());
		final Player leader = (clan == null) || (clan.getLeader() == null) ? null : clan.getLeader().getPlayer();
		if ((line != null) && (leader != null) && leader.isOnline() && PhantomManager.getInstance().isPhantom(leader))
		{
			PhantomChat.getInstance().hunterEvent(leader, candidate, "CLAN_TRIAL_" + trial.state(), "ты глава клана «" + trial.clanName() + "», " + PhantomHunterManager.describe(candidate) + " проходил у вас испытание: " + fact(trial) + ". Напиши ему решение и причину одной короткой репликой", line, SAY_GAP, true);
		}
	}

	private static String offer(Trial trial)
	{
		switch (trial.kind())
		{
			case SUPPORT:
			{
				return PhantomSpeech.format("возьму, но сперва испытание: вытащи наших в бою хилом, раз %s", trial.goal());
			}
			case RAID:
			{
				return "возьму, но сперва испытание: завали рб своего уровня, и чтоб не стоял в сторонке";
			}
			case TOGETHER:
			{
				return PhantomSpeech.format("возьму, но сперва испытание: походи с нашими в пати, мобов %s набейте", trial.goal());
			}
			case DEAL:
			{
				return PhantomSpeech.format("возьму, но сперва испытание: наторгуй на %s аден, товары бери разные", trial.goal());
			}
			default:
			{
				return PhantomSpeech.format("возьму, но сперва испытание: набей сам %s мобов своего уровня", trial.goal());
			}
		}
	}

	private static String line(Trial trial)
	{
		switch (trial.state())
		{
			case PASSED:
			{
				return trial.reason() == Reason.NONE ? "красава, испытание прошёл. кидаю инвайт" : trial.reason() == Reason.FULL ? "испытание ты прошёл, но мест сейчас нет. место появится — позову" : null;
			}
			case ACCEPTED:
			{
				return "добро пожаловать, заслужил)";
			}
			case CANCELLED:
			{
				return "ок, испытание отменили. надумаешь — пиши";
			}
			default:
			{
				return trial.reason() == Reason.TIME ? "время вышло, не успел ты. потом дам ещё попытку" : trial.reason() == Reason.ENEMY ? "всё, испытание снято. с моими ты теперь враг" : trial.reason() == Reason.OTHER_CLAN ? "вижу, ты уже в другом клане. тогда без нас" : "место отдали, ты так и не вступил";
			}
		}
	}

	private static void tell(Player player, Trial trial)
	{
		if ((player != null) && !PhantomManager.getInstance().isPhantom(player))
		{
			player.sendMessage(explain(trial, System.currentTimeMillis()));
		}
	}

	/** Точное состояние словами: задание, счёт, срок, решение и причина. */
	private static String explain(Trial trial, long now)
	{
		final String head = String.format(tr("Испытание клана «%s»: "), trial.clanName());
		switch (trial.state())
		{
			case RUN:
			{
				return head + String.format(task(trial.kind()), trial.goal()) + String.format(tr(" Сделано %s из %s, осталось %s твоей игры. Отказаться: .clans trial cancel"), trial.done(), trial.goal(), span(trial.left()));
			}
			case PASSED:
			{
				return head + tr("выполнено. ") + waiting(trial.reason());
			}
			case ACCEPTED:
			{
				return head + tr("тебя приняли в клан.");
			}
			case CANCELLED:
			{
				return head + tr("отменено по твоей просьбе. ") + again(trial, now);
			}
			default:
			{
				return head + refusal(trial) + again(trial, now);
			}
		}
	}

	private static String task(Kind kind)
	{
		switch (kind)
		{
			case SUPPORT:
			{
				return tr("вылечи раненых игроков или пешек в бою %s раз, поднятый мёртвый — за пять.");
			}
			case RAID:
			{
				return tr("победи рейд-босса (%s) не ниже себя больше чем на 12 уровней: не меньше 3%% урона или лечение в бою.");
			}
			case TOGETHER:
			{
				return tr("убей %s мобов в одной пати с соклановцем, он должен быть рядом.");
			}
			case DEAL:
			{
				return tr("проведи с пешками сделок на %s аден. Один товар считается один раз и не больше чем на треть.");
			}
			default:
			{
				return tr("убей %s мобов не ниже себя больше чем на 4 уровня, половина урона — твоя.");
			}
		}
	}

	private static String waiting(Reason reason)
	{
		switch (reason)
		{
			case PENALTY:
			{
				return tr("У тебя штраф на вступление в клан: примут, когда он пройдёт.");
			}
			case LEADER_AWAY:
			{
				return tr("Главы сейчас нет в игре, место за тобой.");
			}
			case FULL:
			{
				return tr("Сейчас игра не даёт принять: в клане нет места. Место за тобой.");
			}
			default:
			{
				return tr("Прими приглашение; не успел — шепни главе «возьмёшь в клан?».");
			}
		}
	}

	private static String refusal(Trial trial)
	{
		switch (trial.reason())
		{
			case TIME:
			{
				return String.format(tr("отказ: срок вышел, сделано %s из %s. "), trial.done(), trial.goal());
			}
			case ENEMY:
			{
				return tr("отказ: ты враг кого-то из соклановцев. Помирись с ним, потом просись. ");
			}
			case OTHER_CLAN:
			{
				return tr("отказ: ты вступил в другой клан. ");
			}
			case CLAN_GONE:
			{
				return tr("отказ: этого клана больше нет. ");
			}
			case FULL:
			{
				return tr("отказ: место в клане так и не появилось. ");
			}
			case PENALTY:
			{
				return tr("отказ: штраф на вступление не прошёл вовремя. ");
			}
			case LEADER_AWAY:
			{
				return tr("отказ: глава так и не появился в игре. ");
			}
			default:
			{
				return tr("отказ: ты прошёл, но приглашение не принял. ");
			}
		}
	}

	private static String again(Trial trial, long now)
	{
		final long wait = PhantomClanTrialModel.retryAt(trial) - now;
		return trial.reason() == Reason.CLAN_GONE ? "" : wait > 0 ? String.format(tr("Новая попытка — через %s."), span(wait)) : tr("Можно проситься снова.");
	}

	private static String span(long ms)
	{
		final long minutes = Math.max(1, ms / 60000);
		return minutes < 60 ? minutes + tr(" мин") : (minutes / 60) + tr(" ч") + ((minutes % 60) == 0 ? "" : " " + (minutes % 60) + tr(" мин"));
	}

	/** То же мозгам: коротко, от третьего лица. */
	private static String fact(Trial trial)
	{
		final String kind = trial.kind() == Kind.HUNT ? "самому убить мобов своего уровня" : trial.kind() == Kind.SUPPORT ? "лечить раненых в бою" : trial.kind() == Kind.RAID ? "победить рейд-босса" : trial.kind() == Kind.TOGETHER ? "охотиться в пати с соклановцем" : "торговать с пешками, аден";
		final String end = trial.state() == State.PASSED ? "прошёл" : trial.state() == State.ACCEPTED ? "прошёл, уже в клане" : trial.state() == State.CANCELLED ? "отказался сам" : trial.state() == State.RUN ? "идёт" : trial.reason() == Reason.TIME ? "отказ: не успел в срок" : trial.reason() == Reason.ENEMY ? "отказ: стал врагом соклановца" : trial.reason() == Reason.OTHER_CLAN ? "отказ: вступил в другой клан" : "отказ: так и не вступил";
		return kind + ", " + trial.done() + " из " + trial.goal() + ", " + end;
	}

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}): испытание в клане говорящего; нет — ничего. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		final Trial trial = !enabled() || (hunter == null) || (player == null) ? null : of(player);
		if ((trial != null) && (trial.clan() == hunter.getClanId()))
		{
			sb.append("\"clantrial\":{\"kind\":\"").append(trial.kind().name().toLowerCase(Locale.ROOT)).append("\",\"state\":\"").append(trial.state().name().toLowerCase(Locale.ROOT)).append("\",\"done\":").append(trial.done()).append(",\"goal\":").append(trial.goal()).append(",\"reason\":\"").append(trial.reason().name().toLowerCase(Locale.ROOT)).append("\"},");
		}
	}

	/** Для {@code L2HubHunters.json}: открытое испытание пешки. */
	void status(StringBuilder sb, Player hunter)
	{
		final Trial trial = enabled() ? of(hunter) : null;
		if ((trial != null) && trial.open())
		{
			sb.append(',');
			FakePlayerBrain.field(sb, "clanTrial", trial.clanName() + ": " + trial.kind() + " " + trial.done() + "/" + trial.goal() + " " + trial.state());
		}
	}

	// ---------- Остальное ----------

	/** Испытание этого персонажа; запись с чужим именем (objectId достался другому) не его. */
	private Trial of(Player player)
	{
		final Trial trial = _trials.get(player.getObjectId());
		return (trial != null) && trial.name().equals(player.getName()) ? trial : null;
	}

	private static boolean phantom(Trial trial)
	{
		return PhantomData.getInstance().getTemplate(trial.name()) != null;
	}

	private static Role role(Player player)
	{
		final String role = PhantomHunterStrategy.role(player);
		return "хил".equals(role) ? Role.HEALER : "бафер".equals(role) ? Role.BUFFER : "танк".equals(role) ? Role.TANK : Role.DAMAGE;
	}

	private static Collection<Player> online(Clan clan)
	{
		final List<Player> online = new ArrayList<>();
		for (ClanMember member : clan.getMembers())
		{
			final Player player = member.getPlayer();
			if ((player != null) && player.isOnline())
			{
				online.add(player);
			}
		}
		return online;
	}

	/**
	 * @return свободный охотник клана ближайшего уровня — с ним кандидату в пати; {@code null} — такого нет
	 */
	private static Player mate(Clan clan, Player candidate)
	{
		Player best = null;
		for (Player mate : PhantomHuntersConfig.HUNTER_PARTIES ? online(clan) : List.<Player> of())
		{
			final int gap = Math.abs(mate.getLevel() - candidate.getLevel());
			if ((mate != candidate) && !mate.isDead() && !busy(mate) && (gap <= MATE_LEVELS) && PhantomHunterManager.getInstance().isHunting(mate) && (!mate.isInParty() || PhantomHunterParty.getInstance().hasRoom(mate)) && ((best == null) || (gap < Math.abs(best.getLevel() - candidate.getLevel()))))
			{
				best = mate;
			}
		}
		return best;
	}

	/** Осада, ивент, рыбалка, Олимпиада, рейд, вечер консты или сделка: в пати ради испытания от них не отрывают. */
	private static boolean busy(Player player)
	{
		return PhantomEvents.getInstance().isBusy(player) || PhantomOlympiad.getInstance().isBusy(player) || (PhantomRaid.getInstance().raidOf(player) != null) || PhantomTrade.getInstance().holds(player) || PhantomConsta.due(player.getName(), System.currentTimeMillis());
	}

	private static boolean boss(int level)
	{
		for (Spawn spawn : PhantomCompat.raidSpawns().values())
		{
			final Npc npc = spawn.getLastSpawn();
			if ((npc != null) && !npc.isDead() && (npc.getLevel() >= (level - BOSS_BELOW)) && (npc.getLevel() <= (level + BOSS_ABOVE)))
			{
				return true;
			}
		}
		return false;
	}

	private void forget(int id)
	{
		_trials.remove(id);
		_dirty.remove(id);
		GlobalVariablesManager.getInstance().remove(VARIABLE + id);
		ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + id));
	}

	private static void write(int id, Trial trial)
	{
		GlobalVariablesManager.getInstance().set(VARIABLE + id, PhantomClanTrialModel.encode(trial));
	}

	private void store(int id)
	{
		_dirty.add(id);
		ThreadPool.execute(this::save);
	}

	private void flush()
	{
		if (!_dirty.isEmpty())
		{
			ThreadPool.execute(this::save);
		}
	}

	/** Всё, что изменилось, одним запросом; база не приняла — попробует через минуту. */
	private void save()
	{
		final List<Integer> ids = new ArrayList<>(_dirty);
		if (ids.isEmpty())
		{
			return;
		}
		ids.forEach(_dirty::remove);
		if (!PhantomGlobals.save(ids.stream().map(id -> VARIABLE + id).toArray(String[]::new)))
		{
			_dirty.addAll(ids);
		}
	}

	static PhantomClanTrials getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomClanTrials INSTANCE = new PhantomClanTrials();
	}
}
