// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: отношения охотника к живым игрокам (патч 0032, docs/PHANTOMS.md, раздел 4.13; приём L2Solo — {@code RelationshipLayers}, {@code CombatHelpMemory}).<br>
 * Обида и благодарность копятся из поступков и остывают вдвое за {@link PhantomHuntersConfig#HUNTER_RELATION_HALF_LIFE} часов игры охотника — пока сервер выключен, ничего не остывает.
 * Остывание считается при чтении, без таймеров. Хранится в переменной охотника {@value #VARIABLE}: до {@value #ENTRIES} пар
 * «objectId:обида:благодарность:час:убийств:причины», причины — «вид@время,…» (последние {@value #REASONS}, время — секунды Unix).<br>
 * Враг — обида не меньше {@link PhantomHuntersConfig#HUNTER_RELATION_ENEMY} и больше благодарности: отказ в пати и по «лфм», «о, опять ты…», первым не заговаривает.
 * Друг — благодарность от 3 и больше обиды: заговаривает первым чаще. Помириться можно: добро перевешивает, обида остывает.<br>
 * События ловятся без правок ядра: хил и рес — глобальный {@code ON_CREATURE_SKILL_USE}, «спас» — глобальный {@code ON_ATTACKABLE_KILL} по угрозам из {@link #threat},
 * «напал», «убил» и «качались вместе» передаёт {@link PhantomHunterManager}. Одинаковое событие на пару засчитывается не чаще раза в {@value #COOLDOWN} мс; «убил» — каждый раз.<br>
 * Рес: пока на мёртвого охотника идёт каст, он не уходит в город ({@link #reviveCastUntil}); «реснул» засчитывается, когда рес принят ({@link #revived}), а не на начале каста.
 */
public class PhantomRelations
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRelations.class.getName());

	static final String VARIABLE = "L2HubRelations";
	private static final int ENTRIES = 30;
	private static final int REASONS = 3;
	private static final long COOLDOWN = 1800000;
	/** Угроза: моб бил охотника на < 40 % HP не позже стольких мс назад — убивший его живой игрок «спас». */
	private static final long THREAT = 15000;
	private static final double INJURED = 0.4;
	/** Друг — благодарность от стольких очков (и больше обиды). */
	private static final double FRIEND = 3;
	/** Помирились — от обиды остаётся столько: уже не враг, но помнит. */
	static final double RECONCILED_GRUDGE = 0.5;
	/** Запас к времени каста реса: столько охотник ещё ждёт, пока придёт предложение реса. */
	private static final long REVIVE_MARGIN = 3000;
	/** Рес принят не позже стольких мс после конца каста — «реснул» тому, кто кастовал. */
	private static final long REVIVE_ACCEPT = 30000;
	/** Что расходится по клану охотников (раздел 4.50): убил, напал, послал; реснул, спас, подлечил. */
	private static final Set<Kind> SHARED = EnumSet.of(Kind.KILLED, Kind.ATTACKED, Kind.INSULTED, Kind.REVIVED, Kind.SAVED, Kind.HEALED);

	public enum Kind
	{
		KILLED("killed", 3, 0),
		ATTACKED("attacked", 1, 0),
		HEALED("healed", 0, 1),
		REVIVED("revived", 0, 3),
		SAVED("saved", 0, 2),
		HUNTED("hunted", 0, 1),
		/** Отжал моба: бил моба, которого охотник бил первым (патч 0033, {@link PhantomNeighbors}). */
		CONTESTED("contested", 1, 0),
		/** На предъяву за моба ответил «сорян» и ушёл на другой спот (патч 0037) — гасит «отжал моба». */
		APOLOGIZED("apologized", 0, 1),
		/** На предъяву за моба послал (патч 0037) — ещё минус очко. */
		INSULTED("insulted", 1, 0),
		/** Победил охотника на дуэли (раздел 4.40): уважение и чуть-чуть обиды. */
		DUEL_WIN("duel_win", 0.5, 1),
		/** Проиграл охотнику дуэль: хороший бой. */
		DUEL_LOSS("duel_loss", 0, 1),
		/** Добавил охотника в друзья, и тот согласился (раздел 4.70). */
		FRIENDED("friended", 0, 1),
		/** Подарил охотнику вещи или адену через обмен (раздел 4.70). */
		GIFTED("gifted", 0, 2),
		/** Сам подарил живому новичку денег (раздел 4.77): к тому, кому помог, теплеют. */
		GIFT_GIVEN("gift_given", 0, 0.5),
		/** Ему досталась вещь, которая нужна была охотнику в пати (раздел 4.77). */
		LOOT_FIGHT("loot_fight", 1, 0),
		/** Кинул в обмене на адену (раздел 4.77). */
		SCAMMED("scammed", 3, 0),
		/** Обидел соклановца из клана охотников (раздел 4.50): доля {@code HunterClanShare} от его обиды. */
		CLAN_HARM("clan_harm", 1, 0),
		/** Выручил соклановца: доля его благодарности. */
		CLAN_HELP("clan_help", 0, 1),
		/** Дал охотнику бафф (раздел 4.78, {@code HunterFavors}). */
		BUFFED("buffed", 0, 1),
		/** Продал охотнику то, что тот просил (раздел 4.78). */
		SOLD("sold", 0, 1),
		/** Договорились снова в пати, и пришёл (раздел 4.157, {@link PhantomPromises}): один раз за уговор. */
		PROMISE_KEPT("promise_kept", 0, 2),
		/** Договорились, охотник напомнил, шанс был — не пришёл (раздел 4.157): один раз за уговор. */
		PROMISE_BROKEN("promise_broken", 1, 0),
		/** Пришёл на встречу в назначенный час (раздел 4.229, {@link PhantomMeetings}). */
		MEETING_KEPT("meeting_kept", 0, 2),
		/** Договорились о часе, охотник ждал на месте — не пришёл. */
		MEETING_MISSED("meeting_missed", 1, 0),
		/** Вступился, когда на охотника напал другой персонаж (раздел 4.229, {@link PhantomFriendDefence}). */
		DEFENDED("defended", 0, 2),
		/** Убил его друга (раздел 4.246, {@link PhantomPkOutcry}). */
		FRIEND_KILLED("friend_killed", 1, 0),
		/** Помирились ({@link PhantomQuarrels}): обида сброшена до {@value PhantomRelations#RECONCILED_GRUDGE}. */
		RECONCILED("reconciled", 0, 1),
		/** Долго соперничали честно ({@link PhantomRivals}). */
		RESPECTED("respected", 0, 2);

		final String key;
		final double grudge;
		final double gratitude;

		Kind(String key, double grudge, double gratitude)
		{
			this.key = key;
			this.grudge = grudge;
			this.gratitude = gratitude;
		}

		static Kind of(String key)
		{
			for (Kind kind : values())
			{
				if (kind.key.equals(key))
				{
					return kind;
				}
			}
			return null;
		}
	}

	static class Relation
	{
		double grudge;
		double gratitude;
		/** Часы игры охотника, на которые посчитаны обида и благодарность. */
		double hour;
		int kills;
		/** Последние причины: вид и время (секунды Unix), свежие первыми. */
		final Deque<Object[]> reasons = new ArrayDeque<>();

		double grudgeAt(double now)
		{
			return decay(grudge, now - hour);
		}

		double gratitudeAt(double now)
		{
			return decay(gratitude, now - hour);
		}

		long lastAt()
		{
			return reasons.isEmpty() ? 0 : (long) reasons.peekFirst()[1];
		}
	}

	/** Охотник (objectId) → игрок (objectId) → отношение; читается из переменной при первом обращении. */
	private final Map<Integer, Map<Integer, Relation>> _relations = new ConcurrentHashMap<>();
	/** «охотник:игрок:вид» → когда засчитано последний раз, мс. */
	private final Map<String, Long> _cooldowns = new ConcurrentHashMap<>();
	/** Моб (objectId) → {охотник, когда бил его на < 40 % HP}. */
	private final Map<Integer, long[]> _threats = new ConcurrentHashMap<>();
	/** Мёртвый охотник (objectId) → {кто кастует на него рес, когда каст кончится + запас}. */
	private final Map<Integer, long[]> _revives = new ConcurrentHashMap<>();
	private boolean _started;

	protected PhantomRelations()
	{
	}

	/**
	 * Глобальные слушатели хила, реса и убийства мобов — один раз, из {@link PhantomHunterManager#start()}.
	 */
	public synchronized void start()
	{
		if (_started)
		{
			return;
		}
		_started = true;
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_SKILL_USE, (OnCreatureSkillUse event) -> onSkillUse(event), this));
		PhantomCompat.addAttackableKillListener(this, this::onAttackableKill);
		// Договорённости «ещё раз вместе» (раздел 4.157): свой тик, ключ HunterPromises.
		PhantomPromises.getInstance().start();
		// Ссоры с поводом и соперники: свои тики, ключи HunterQuarrels и HunterRivals.
		PhantomQuarrels.getInstance().start();
		PhantomRivals.getInstance().start();
	}

	// ---------- События ----------

	/**
	 * Засчитать поступок игрока по отношению к охотнику. Запись в базу — в фоне.
	 * @param hunter охотник
	 * @param player живой игрок
	 * @param kind что сделал
	 * @return сколько раз игрок убивал охотника (после события)
	 */
	public int record(Player hunter, Player player, Kind kind)
	{
		// Тот, о ком помнят, — живой игрок или другой охотник (патч 0033); напарники из .buddy — нет.
		if ((hunter == null) || (player == null) || (hunter == player) || (PhantomManager.getInstance().isPhantom(player) && !isHunter(player)))
		{
			return 0;
		}
		PhantomOutcast.getInstance().deed(hunter, player, kind);
		// Просьбы (раздел 4.78): помог — это ответ, даже если поступок на кулдауне.
		if (PhantomHuntersConfig.HUNTER_FAVORS && (kind.gratitude > 0))
		{
			PhantomFavors.getInstance().onHelped(hunter, player, kind);
		}
		// Выключено — как раньше: копятся только убийства.
		if (!PhantomHuntersConfig.HUNTER_RELATIONS && (kind != Kind.KILLED))
		{
			return kills(hunter, player);
		}

		final long now = System.currentTimeMillis();
		final String cooldownKey = hunter.getObjectId() + ":" + player.getObjectId() + ":" + kind.key;
		final boolean counts = (kind == Kind.KILLED) || (kind == Kind.HUNTED) || (now - _cooldowns.getOrDefault(cooldownKey, 0L)) >= COOLDOWN;
		if (!counts)
		{
			return kills(hunter, player);
		}
		_cooldowns.put(cooldownKey, now);

		final boolean biography = PhantomBiography.enabled();
		final boolean wasEnemy = (biography || PhantomStories.enabled()) && isEnemy(hunter, player);
		final boolean wasFriend = biography && isFriend(hunter, player);
		final long since = biography ? since(hunter, player) : 0;
		final Relation relation = store(hunter, player, kind, kind.grudge, kind.gratitude, now);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " " + kind.key + " " + hunter.getName() + " — обида " + format(relation.grudge) + ", благодарность " + format(relation.gratitude) + (relation.kills > 0 ? ", убийств " + relation.kills : "") + ".");
		if (biography)
		{
			PhantomBiography.getInstance().deed(hunter, player, kind, since, wasFriend, wasEnemy);
		}
		// Кланы охотников (раздел 4.41): стал врагом живого соклановца — уходит из клана.
		if (kind.grudge > 0)
		{
			if (PhantomStories.enabled() && !wasEnemy && isEnemy(hunter, player))
			{
				PhantomStories.quarrel(hunter, player, kind);
			}
			PhantomClans.getInstance().onGrudge(hunter, player);
		}
		shareWithClan(hunter, player, kind, now);
		PhantomQuarrels.getInstance().onRecord(hunter, player, kind);
		PhantomRivals.getInstance().onRecord(hunter, player, kind);
		return relation.kills;
	}

	/** Помирились ({@link PhantomQuarrels}): обида падает до {@value #RECONCILED_GRUDGE}, благодарность чуть растёт, счётчик убийств остаётся. */
	void reconcile(Player hunter, Player player)
	{
		if (PhantomHuntersConfig.HUNTER_RELATIONS)
		{
			store(hunter, player, Kind.RECONCILED, Math.min(0, RECONCILED_GRUDGE - grudge(hunter, player)), Kind.RECONCILED.gratitude, System.currentTimeMillis());
			PhantomBiography.getInstance().peace(hunter, player);
		}
	}

	/**
	 * Обида и благодарность расходятся по клану охотников (раздел 4.50, {@code HunterClanShare}): соклановцы охотника в мире помнят долю — «обидел
	 * соклановца», «выручил соклановца». Не тот же клан; счётчик убийств соклановцам не растёт; пауза — своя на пару и поступок, убийство
	 * расходится всегда.
	 */
	private void shareWithClan(Player hunter, Player player, Kind kind, long now)
	{
		final Clan clan = hunter.getClan();
		if ((PhantomHuntersConfig.HUNTER_CLAN_SHARE <= 0) || !SHARED.contains(kind) || (clan == null) || (player.getClan() == clan) || !PhantomHunterClans.isHunterClan(clan))
		{
			return;
		}

		// У каждого клана свой нрав: военный помнит всё, торговый — мало что (HunterClanTemper).
		final double percent = PhantomClanTemper.share(PhantomClanTemper.of(clan), PhantomHuntersConfig.HUNTER_CLAN_SHARE, kind.grudge <= 0 ? PhantomClanTemper.Cause.HELP : kind == Kind.INSULTED ? PhantomClanTemper.Cause.WORD : PhantomClanTemper.Cause.BLOOD);
		final double part = percent / 100;
		final Kind shared = kind.grudge > 0 ? Kind.CLAN_HARM : Kind.CLAN_HELP;
		int count = 0;
		for (ClanMember member : clan.getMembers())
		{
			final Player mate = member.getPlayer();
			if ((mate == null) || (mate == hunter) || (mate == player) || !mate.isOnline() || !isHunter(mate))
			{
				continue;
			}
			final String cooldownKey = mate.getObjectId() + ":" + player.getObjectId() + ":" + shared.key + ":" + kind.key;
			if ((kind != Kind.KILLED) && ((now - _cooldowns.getOrDefault(cooldownKey, 0L)) < COOLDOWN))
			{
				continue;
			}
			_cooldowns.put(cooldownKey, now);
			store(mate, player, shared, kind.grudge * part, kind.gratitude * part, now);
			count++;
		}
		if (count > 0)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " " + kind.key + " " + hunter.getName() + " — clan " + clan.getName() + " (" + count + " in the world) remembers " + Math.round(percent) + "%.");
		}
	}

	/**
	 * Записать поступок в отношение охотника к игроку и сохранить (в фоне).
	 */
	private Relation store(Player hunter, Player player, Kind kind, double grudge, double gratitude, long now)
	{
		final double hour = PhantomHunterManager.getInstance().playedHours(hunter);
		final Map<Integer, Relation> map = relations(hunter);
		final String value;
		final Relation relation;
		synchronized (map)
		{
			relation = map.computeIfAbsent(player.getObjectId(), id -> new Relation());
			apply(relation, kind, grudge, gratitude, hour, now / 1000);
			trim(map, hour);
			value = serialize(map);
		}

		hunter.getVariables().set(VARIABLE, value);
		ThreadPool.execute(() -> hunter.getVariables().storeMe());
		return relation;
	}

	/**
	 * Моб бьёт охотника на < 40 % HP (из слушателя урона охотника): если его убьёт живой игрок в ближайшие {@value #THREAT} мс — «спас».
	 */
	void threat(Creature attacker, Player hunter)
	{
		if (!PhantomHuntersConfig.HUNTER_RELATIONS || !(attacker instanceof Attackable) || hunter.isDead() || (hunter.getCurrentHp() >= (hunter.getMaxHp() * INJURED)))
		{
			return;
		}

		final long now = System.currentTimeMillis();
		if (_threats.size() > 256)
		{
			_threats.values().removeIf(t -> (now - t[1]) > THREAT);
		}
		_threats.put(attacker.getObjectId(), new long[]
		{
			hunter.getObjectId(),
			now
		});
	}

	/**
	 * Каст живого игрока: хил раненого охотника в бою или рес мёртвого. Глобальный слушатель — на каждый каст на сервере, поэтому сначала дешёвый отсев.
	 */
	private void onSkillUse(OnCreatureSkillUse event)
	{
		// Без отношений тоже: каст реса держит охотника на месте ({@link #reviveCastUntil}); хил record() сам пропустит.
		final Creature caster = event.getCaster();
		if ((caster == null) || !caster.isPlayer())
		{
			return;
		}

		final Skill skill = event.getSkill();
		final boolean heal = skill.hasEffectType(EffectType.HEAL);
		final boolean revive = skill.hasEffectType(EffectType.RESURRECTION);
		// Хилит и ресает живой игрок или охотник-хилер ({@link PhantomNeighbors}, патч 0033).
		final boolean buff = PhantomHuntersConfig.HUNTER_FAVORS && !heal && !revive && skill.isContinuous() && !skill.isDebuff();
		if ((!heal && !revive && !buff) || (PhantomManager.getInstance().isPhantom(caster.asPlayer()) && !isHunter(caster.asPlayer())))
		{
			return;
		}

		final Player helper = caster.asPlayer();
		final List<WorldObject> all = PhantomCompat.skillTargets(event);

		for (WorldObject target : all)
		{
			if (!(target instanceof Player) || (target == helper) || !isHunter((Player) target))
			{
				continue;
			}

			final Player hunter = (Player) target;
			if (revive && hunter.isDead())
			{
				// «Реснул» — только когда рес принят ({@link #revived}); пока идёт каст, охотник не уходит в город.
				_revives.put(hunter.getObjectId(), new long[]
				{
					helper.getObjectId(),
					System.currentTimeMillis() + skill.getHitTime() + REVIVE_MARGIN
				});
			}
			else if (heal && !hunter.isDead() && hunter.isInCombat() && (hunter.getCurrentHp() < (hunter.getMaxHp() * INJURED)))
			{
				ThreadPool.execute(() -> record(hunter, helper, Kind.HEALED));
			}
			else if (buff && !hunter.isDead())
			{
				ThreadPool.execute(() -> record(hunter, helper, Kind.BUFFED));
			}
		}
	}

	/**
	 * @param hunter мёртвый охотник
	 * @return до какого времени (мс) на него идёт каст реса с запасом; 0 — никто не ресает
	 */
	public long reviveCastUntil(Player hunter)
	{
		final long[] revive = _revives.get(hunter.getObjectId());
		return revive != null ? revive[1] : 0;
	}

	/**
	 * Охотник принял рес: «реснул» — тому, кто на него кастовал (если каст был только что). Предложение без каста, которого мы видели, — без благодарности.
	 * @param hunter охотник
	 */
	public void revived(Player hunter)
	{
		final long[] revive = _revives.remove(hunter.getObjectId());
		if ((revive == null) || (System.currentTimeMillis() > (revive[1] + REVIVE_ACCEPT)))
		{
			return;
		}

		final Player reviver = World.getPlayer((int) revive[0]);
		if (reviver != null)
		{
			record(hunter, reviver, Kind.REVIVED);
		}
	}

	/**
	 * Охотник ушёл в город без реса: начатый каст не засчитывается.
	 * @param hunter охотник
	 */
	public void clearRevive(Player hunter)
	{
		_revives.remove(hunter.getObjectId());
	}

	/**
	 * Живой игрок убил моба: если тот только что добивал охотника — «спас».
	 */
	private void onAttackableKill(Player killer, Attackable target)
	{
		if (_threats.isEmpty() || (target == null))
		{
			return;
		}

		final long[] threat = _threats.remove(target.getObjectId());
		if ((threat == null) || (killer == null) || ((System.currentTimeMillis() - threat[1]) > THREAT) || (PhantomManager.getInstance().isPhantom(killer) && !isHunter(killer)))
		{
			return;
		}

		final Player hunter = World.getPlayer((int) threat[0]);
		if ((hunter != null) && !hunter.isDead() && (hunter != killer))
		{
			record(hunter, killer, Kind.SAVED);
		}
	}

	// ---------- Чтение ----------

	/**
	 * @return враг: обида не меньше {@link PhantomHuntersConfig#HUNTER_RELATION_ENEMY} и больше благодарности (выключено — убивал хоть раз)
	 */
	public boolean isEnemy(Player hunter, Player player)
	{
		final Relation relation = get(hunter, player);
		if (relation == null)
		{
			return false;
		}
		if (!PhantomHuntersConfig.HUNTER_RELATIONS)
		{
			return relation.kills > 0;
		}

		return enemy(relation, PhantomHunterManager.getInstance().playedHours(hunter));
	}

	/**
	 * @return друг: благодарность от 3 и больше обиды
	 */
	public boolean isFriend(Player hunter, Player player)
	{
		final Relation relation = get(hunter, player);
		return (relation != null) && friend(relation, PhantomHunterManager.getInstance().playedHours(hunter));
	}

	/**
	 * @return обида сейчас (с остыванием); отношения выключены — 0 (патч 0037: порог махача)
	 */
	public double grudge(Player hunter, Player player)
	{
		final Relation relation = get(hunter, player);
		return (relation == null) || !PhantomHuntersConfig.HUNTER_RELATIONS ? 0 : relation.grudgeAt(PhantomHunterManager.getInstance().playedHours(hunter));
	}

	/**
	 * @return благодарность сейчас (с остыванием)
	 */
	public double gratitude(Player hunter, Player player)
	{
		final Relation relation = get(hunter, player);
		return (relation == null) || !PhantomHuntersConfig.HUNTER_RELATIONS ? 0 : relation.gratitudeAt(PhantomHunterManager.getInstance().playedHours(hunter));
	}

	/** Поступок, который ещё помнится. */
	record Past(int who, Kind kind, long at)
	{
	}

	/** Что охотник помнит о ком: для {@link PhantomBiography}. */
	List<Past> past(Player hunter)
	{
		final Map<Integer, Relation> map = relations(hunter);
		final List<Past> out = new ArrayList<>();
		synchronized (map)
		{
			map.forEach((who, relation) -> relation.reasons.forEach(reason -> out.add(new Past(who, Kind.of((String) reason[0]), (long) reason[1] * 1000))));
		}
		return out;
	}

	/**
	 * @return самый ранний поступок самого игрока, который охотник ещё помнит, мс; 0 — ничего. Обиды и помощь, разошедшиеся по клану, — не встреча
	 */
	long since(Player hunter, Player player)
	{
		final Relation relation = get(hunter, player);
		long first = 0;
		if (relation != null)
		{
			synchronized (relations(hunter))
			{
				for (Object[] reason : relation.reasons)
				{
					if (Kind.CLAN_HARM.key.equals(reason[0]) || Kind.CLAN_HELP.key.equals(reason[0]))
					{
						continue;
					}
					first = first == 0 ? (long) reason[1] * 1000 : Math.min(first, (long) reason[1] * 1000);
				}
			}
		}
		return first;
	}

	/**
	 * @return сколько раз игрок убивал охотника
	 */
	public int kills(Player hunter, Player player)
	{
		final Relation relation = get(hunter, player);
		return relation != null ? relation.kills : 0;
	}

	/**
	 * @return множитель шанса заговорить первым: другу — 1 + благодарность / 3, не больше 2
	 */
	public double initiativeFactor(Player hunter, Player player)
	{
		return isFriend(hunter, player) ? Math.min(2, 1 + (gratitude(hunter, player) / FRIEND)) : 1;
	}

	/**
	 * @return есть ли у охотника хоть один враг — быстрый отсев для «обидчик мимо»
	 */
	public boolean hasEnemies(Player hunter)
	{
		final Map<Integer, Relation> map = relations(hunter);
		if (map.isEmpty())
		{
			return false;
		}

		final double hour = PhantomHunterManager.getInstance().playedHours(hunter);
		synchronized (map)
		{
			for (Relation relation : map.values())
			{
				if (enemy(relation, hour))
				{
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Для мозгов — в блок игрока: {@code "relation":{"grudge":…,"gratitude":…,"kills":…,"enemy":…,"friend":…,"reasons":[{"type":…,"ago":с},…]},}; нет отношения — ничего.
	 * Перед ним — договорённость {@code "promise":{…},} ({@link PhantomPromises#json}), если она есть и ключ включён.
	 * @param channel куда уйдёт ответ: от этого зависит, что в нём можно ({@link PhantomBiography#quiet})
	 */
	void json(StringBuilder sb, Player hunter, Player player, String channel)
	{
		// Договорённость «ещё раз вместе» (раздел 4.157): отдельным полем, есть отношение или нет.
		PhantomPromises.getInstance().json(sb, hunter, player);
		// Встреча в назначенный час (раздел 4.229).
		PhantomMeetings.getInstance().json(sb, hunter, player);
		// Уговор качаться вместе (раздел 4.186).
		PhantomPact.getInstance().json(sb, hunter, player);
		// Один человек за двумя героями: можно ли это сказать (раздел 4.188).
		PhantomPersons.getInstance().json(sb, hunter, player);
		PhantomBounty.getInstance().json(sb, player);
		PhantomCraftChain.getInstance().json(sb, hunter);
		// Из-за чего ссора и чем кончилась; соперник.
		PhantomQuarrels.getInstance().json(sb, hunter, player);
		PhantomRivals.getInstance().json(sb, hunter, player);
		// Конста охотника и место игрока в ней (HunterConsta).
		PhantomConsta.getInstance().json(sb, hunter, player);
		PhantomClanTrials.getInstance().json(sb, hunter, player);
		// Мечта о геройстве (раздел 4.196).
		PhantomHeroDream.getInstance().json(sb, hunter, player);
		// Остальные мечты (HunterDreams, раздел 4.201).
		PhantomDreams.getInstance().json(sb, hunter, player);
		// Биография (HunterBiography, раздел 4.243).
		PhantomBiography.getInstance().json(sb, hunter, player, channel);
		// Общий квест (HunterQuestTogether): где чей этап.
		PhantomQuestTogether.json(sb, hunter, player);
		final Relation relation = get(hunter, player);
		if (relation == null)
		{
			return;
		}

		final double hour = PhantomHunterManager.getInstance().playedHours(hunter);
		sb.append("\"relation\":{\"grudge\":").append(format(relation.grudgeAt(hour))).append(",\"gratitude\":").append(format(relation.gratitudeAt(hour)));
		sb.append(",\"kills\":").append(relation.kills).append(",\"enemy\":").append(isEnemy(hunter, player)).append(",\"friend\":").append(isFriend(hunter, player)).append(",\"reasons\":[");
		reasons(sb, relation, true);
		sb.append("]},");
	}

	/**
	 * Для лаунчера ({@code L2HubHunters.json}) и стратега: самые сильные отношения охотника.
	 * @param max сколько
	 */
	void top(StringBuilder sb, Player hunter, int max)
	{
		final Map<Integer, Relation> map = relations(hunter);
		final double hour = PhantomHunterManager.getInstance().playedHours(hunter);
		final List<Map.Entry<Integer, Relation>> list;
		synchronized (map)
		{
			list = new ArrayList<>(map.entrySet());
		}
		list.sort((a, b) -> Double.compare(score(b.getValue(), hour), score(a.getValue(), hour)));

		sb.append('[');
		int count = 0;
		for (Map.Entry<Integer, Relation> entry : list)
		{
			final String name = CharInfoTable.getInstance().getNameById(entry.getKey());
			// Секретный (Танатос) в окно не идёт.
			if ((name == null) || (count >= max) || PhantomManager.isSecret(name))
			{
				continue;
			}

			final Relation relation = entry.getValue();
			final double grudge = relation.grudgeAt(hour);
			final double gratitude = relation.gratitudeAt(hour);
			sb.append(count > 0 ? "," : "").append('{');
			FakePlayerBrain.field(sb, "name", name).append(',');
			FakePlayerBrain.field(sb, "kind", enemy(relation, hour) ? "enemy" : friend(relation, hour) ? "friend" : "neutral").append(',');
			sb.append("\"grudge\":").append(format(grudge)).append(",\"gratitude\":").append(format(gratitude)).append(",\"kills\":").append(relation.kills);
			sb.append(",\"online\":").append(World.getPlayer(entry.getKey()) != null).append(",\"reasons\":[");
			reasons(sb, relation, false);
			sb.append("]}");
			count++;
		}
		sb.append(']');
	}

	// ---------- Хранение ----------

	/**
	 * @return охотник-фантом (не напарник из .buddy)
	 */
	static boolean isHunter(Player player)
	{
		// Герой хозяина (раздел 4.250) — не охотник: чужие драки, подарки, ссоры и камни Семи печатей его не касаются.
		if (!PhantomManager.getInstance().isPhantom(player) || PhantomGuests.is(player))
		{
			return false;
		}

		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && template.isHunter();
	}

	private Relation get(Player hunter, Player player)
	{
		if ((hunter == null) || (player == null))
		{
			return null;
		}

		final Map<Integer, Relation> map = relations(hunter);
		synchronized (map)
		{
			return map.get(player.getObjectId());
		}
	}

	/**
	 * Вошёл второй герой того же человека (раздел 4.188): он помнит то же, что помнил первый.
	 * @param other переменная {@value #VARIABLE} первого, {@code otherHour} — его часы игры, {@code how} — {@link PhantomPersonModel#handover}
	 */
	void share(Player hunter, String other, double otherHour, int how, Set<Integer> heroes)
	{
		final double hour = PhantomHunterManager.getInstance().playedHours(hunter);
		final Map<Integer, Relation> map = relations(hunter);
		final String value;
		synchronized (map)
		{
			final Map<Integer, Relation> shared = PhantomPersonModel.share(map, hour, parse(other), otherHour, how, heroes);
			map.clear();
			map.putAll(shared);
			trim(map, hour);
			value = serialize(map);
		}
		hunter.getVariables().set(VARIABLE, value);
	}

	private Map<Integer, Relation> relations(Player hunter)
	{
		return _relations.computeIfAbsent(hunter.getObjectId(), id -> load(hunter));
	}

	/**
	 * Из переменной; её нет — перенос старых обид {@link PhantomHunterManager#GRUDGE_VARIABLE} «objectId:убийств»: каждое убийство — обида +3.
	 */
	private static Map<Integer, Relation> load(Player hunter)
	{
		final String stored = hunter.getVariables().getString(VARIABLE, "");
		if (!stored.isEmpty())
		{
			return parse(stored);
		}

		final Map<Integer, Relation> map = migrate(hunter.getVariables().getString(PhantomHunterManager.GRUDGE_VARIABLE, ""), PhantomHunterManager.getInstance().playedHours(hunter), System.currentTimeMillis() / 1000);
		if (!map.isEmpty())
		{
			hunter.getVariables().set(VARIABLE, serialize(map));
			LOGGER.info(PhantomRelations.class.getSimpleName() + ": " + hunter.getName() + " — старые обиды перенесены (" + map.size() + ").");
		}
		return map;
	}

	// ---------- Правила (статические — их проверяет тест без сервера) ----------

	/**
	 * Поступок: обида и благодарность остывают до этого часа, к ним прибавляется вес события; причина — первой.
	 */
	static void apply(Relation relation, Kind kind, double hour, long nowSeconds)
	{
		apply(relation, kind, kind.grudge, kind.gratitude, hour, nowSeconds);
	}

	/**
	 * @param grudge сколько обиды прибавить (у доли от соклановца — меньше веса поступка)
	 * @param gratitude сколько благодарности
	 */
	static void apply(Relation relation, Kind kind, double grudge, double gratitude, double hour, long nowSeconds)
	{
		relation.grudge = relation.grudgeAt(hour) + grudge;
		relation.gratitude = relation.gratitudeAt(hour) + gratitude;
		relation.hour = hour;
		if (kind == Kind.KILLED)
		{
			relation.kills++;
		}
		relation.reasons.addFirst(new Object[]
		{
			kind.key,
			nowSeconds
		});
		while (relation.reasons.size() > REASONS)
		{
			relation.reasons.pollLast();
		}
	}

	/**
	 * @return враг на этот час: обида не меньше {@link PhantomHuntersConfig#HUNTER_RELATION_ENEMY} и больше благодарности; отношения выключены — убивал хоть раз
	 */
	static boolean enemy(Relation relation, double hour)
	{
		if (!PhantomHuntersConfig.HUNTER_RELATIONS)
		{
			return relation.kills > 0;
		}

		final double grudge = relation.grudgeAt(hour);
		return (grudge >= PhantomHuntersConfig.HUNTER_RELATION_ENEMY) && (grudge > relation.gratitudeAt(hour));
	}

	/**
	 * @return друг на этот час: благодарность от {@value #FRIEND} и больше обиды
	 */
	static boolean friend(Relation relation, double hour)
	{
		if (!PhantomHuntersConfig.HUNTER_RELATIONS)
		{
			return false;
		}

		final double gratitude = relation.gratitudeAt(hour);
		return (gratitude >= FRIEND) && (gratitude > relation.grudgeAt(hour));
	}

	/**
	 * Переменная {@value #VARIABLE} → пары; кривые записи пропускаются.
	 */
	static Map<Integer, Relation> parse(String stored)
	{
		final Map<Integer, Relation> map = new ConcurrentHashMap<>();
		for (String entry : stored.split(";"))
		{
			final String[] parts = entry.split(":", 6);
			if (parts.length < 5)
			{
				continue;
			}

			try
			{
				final Relation relation = new Relation();
				relation.grudge = Double.parseDouble(parts[1]);
				relation.gratitude = Double.parseDouble(parts[2]);
				relation.hour = Double.parseDouble(parts[3]);
				relation.kills = Integer.parseInt(parts[4]);
				if ((parts.length > 5) && !parts[5].isEmpty())
				{
					for (String reason : parts[5].split(","))
					{
						final String[] r = reason.split("@");
						if ((r.length == 2) && (Kind.of(r[0]) != null))
						{
							relation.reasons.addLast(new Object[]
							{
								r[0],
								Long.parseLong(r[1])
							});
						}
					}
				}
				map.put(Integer.parseInt(parts[0]), relation);
			}
			catch (NumberFormatException e)
			{
				// кривая запись — пропуск
			}
		}
		return map;
	}

	/**
	 * Старые обиды {@link PhantomHunterManager#GRUDGE_VARIABLE} «objectId:убийств;…» → пары: каждое убийство — обида +3.
	 */
	static Map<Integer, Relation> migrate(String grudges, double hour, long nowSeconds)
	{
		final Map<Integer, Relation> map = new ConcurrentHashMap<>();
		for (String entry : grudges.split(";"))
		{
			final String[] parts = entry.split(":");
			if (parts.length != 2)
			{
				continue;
			}

			try
			{
				final Relation relation = new Relation();
				relation.kills = Integer.parseInt(parts[1]);
				relation.grudge = relation.kills * Kind.KILLED.grudge;
				relation.hour = hour;
				relation.reasons.add(new Object[]
				{
					Kind.KILLED.key,
					nowSeconds
				});
				map.put(Integer.parseInt(parts[0]), relation);
			}
			catch (NumberFormatException e)
			{
				// кривая запись — пропуск
			}
		}
		return map;
	}

	/**
	 * Больше {@value #ENTRIES} пар — выбыть самым слабым: убийства и сильные чувства держатся дольше.
	 */
	static void trim(Map<Integer, Relation> map, double hour)
	{
		while (map.size() > ENTRIES)
		{
			Integer weakest = null;
			double min = Double.MAX_VALUE;
			for (Map.Entry<Integer, Relation> entry : map.entrySet())
			{
				final double score = score(entry.getValue(), hour);
				if (score < min)
				{
					min = score;
					weakest = entry.getKey();
				}
			}
			map.remove(weakest);
		}
	}

	private static double score(Relation relation, double hour)
	{
		return Math.max(relation.grudgeAt(hour), relation.gratitudeAt(hour)) + (relation.kills > 0 ? 1 : 0) + (relation.lastAt() / 1e12);
	}

	static String serialize(Map<Integer, Relation> map)
	{
		final StringBuilder sb = new StringBuilder(map.size() * 48);
		for (Map.Entry<Integer, Relation> entry : map.entrySet())
		{
			final Relation relation = entry.getValue();
			sb.append(sb.length() > 0 ? ";" : "").append(entry.getKey()).append(':').append(format(relation.grudge)).append(':').append(format(relation.gratitude));
			sb.append(':').append(String.format(Locale.ROOT, "%.3f", relation.hour)).append(':').append(relation.kills).append(':');
			boolean first = true;
			for (Object[] reason : relation.reasons)
			{
				sb.append(first ? "" : ",").append(reason[0]).append('@').append(reason[1]);
				first = false;
			}
		}
		return sb.toString();
	}

	private static void reasons(StringBuilder sb, Relation relation, boolean withAgo)
	{
		final long now = System.currentTimeMillis() / 1000;
		boolean first = true;
		for (Iterator<Object[]> it = relation.reasons.iterator(); it.hasNext();)
		{
			final Object[] reason = it.next();
			sb.append(first ? "" : ",");
			first = false;
			if (withAgo)
			{
				sb.append("{\"type\":\"").append(reason[0]).append("\",\"ago\":").append(Math.max(0, now - (long) reason[1])).append('}');
			}
			else
			{
				sb.append('"').append(reason[0]).append('"');
			}
		}
	}

	private static double decay(double value, double hours)
	{
		final int halfLife = PhantomHuntersConfig.HUNTER_RELATION_HALF_LIFE;
		return (halfLife <= 0) || (hours <= 0) ? value : value * Math.pow(0.5, hours / halfLife);
	}

	private static String format(double value)
	{
		return String.format(Locale.ROOT, "%.2f", value);
	}

	public static PhantomRelations getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomRelations INSTANCE = new PhantomRelations();
	}
}
