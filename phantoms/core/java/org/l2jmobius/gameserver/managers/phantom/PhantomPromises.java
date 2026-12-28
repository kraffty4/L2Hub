// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomPromiseModel.Promise;
import org.l2jmobius.gameserver.managers.phantom.PhantomPromiseModel.State;

/**
 * L2Hub: охотник помнит уговор «ещё раз вместе в пати» с живым игроком (docs/PHANTOMS.md, раздел 4.157). Ключ {@code HunterPromises}, выключен — ничего не пишется и не меняется.
 * Правила — в {@link PhantomPromiseModel}, тут — сервер: свой тик раз в минуту по охотникам в мире, без правок главного цикла.
 * <ul>
 * <li>Уговор: охотник и живой были в одной пати {@value PhantomPromiseModel#MAKE} с за встречу и разошлись по-хорошему (охотник ему не враг, обиды почти нет,
 * игрок ещё в игре), с шансом {@code HunterPromiseChance} охотник пишет в личку «давай ещё как-нибудь» и запоминает уговор. Не уговаривается, если сам
 * вот-вот пропадёт на несколько дней ({@link PhantomAbsence}).</li>
 * <li>Сдержал: снова в одной пати — благодарность {@link PhantomRelations.Kind#PROMISE_KEPT} один раз и тёплая реплика. Только по событию сервера, не по словам.</li>
 * <li>Напоминание: оба в мире, не вместе, охотник свободен и пошёл бы по инвайту — раз за встречу в мире шёпот «мы ж собирались, го?».</li>
 * <li>Не пришёл: срок вышел, охотник напоминал, и после напоминания шанс был — тогда небольшая обида {@link PhantomRelations.Kind#PROMISE_BROKEN} один раз и короткая реплика.
 * Не пересекались, охотник был занят или пропадал — срок кончается молча.</li>
 * </ul>
 * Хранится в переменной охотника {@value #VARIABLE} ({@link PhantomPromiseModel#serialize}). Простой сервера копится в глобальных {@value #DOWN} и {@value #CLOCK} и в срок не идёт.
 * Мозгам — поле {@code promise} в блоке игрока ({@link #json}, из {@link PhantomRelations#json}).
 */
public final class PhantomPromises
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPromises.class.getName());

	static final String VARIABLE = "L2HubPromises";
	/** Глобальная переменная: последний тик, секунды Unix. */
	private static final String CLOCK = "L2HubPromiseClock";
	/** Глобальная переменная: сколько всего секунд сервер был выключен с включения ключа. */
	private static final String DOWN = "L2HubPromiseDown";
	private static final long TICK = 60000;
	/** Шаг больше этого (тик опоздал) — в счёт не больше, с. */
	private static final long MAX_STEP = 300;
	/** Вместе в пати — не дальше этого друг от друга, как «качались вместе». */
	private static final int RANGE = 1500;
	/** Пошёл бы по инвайту: уровень не дальше этого, как у штатного решения охотника ({@code PhantomHunterManager.acceptsInvite}). */
	private static final int LEVEL_GAP = 5;
	/** Разошлись по-хорошему: обида сейчас меньше этого. */
	private static final double FRESH_GRUDGE = 1;
	/** Счётчики в базу — не чаще, мс; смена состояния — сразу. */
	private static final long SAVE_GAP = 300000;
	private static final long SAY_COOLDOWN = 60000;

	private static final String[] PROMISE_LINES = { "хорошо посидели) давай как-нибудь ещё сходим", "спс за пати) в следующий раз опять вместе?", "норм покачались, зови ещё, я в деле" };
	private static final String[] AGREED_LINES = { "давай, я за. зови как соберёшься", "ок, сходим ещё)", "договорились, кинешь пати" };
	private static final String[] REMIND_LINES = { "привет) мы ж собирались ещё вместе покачаться — го?", "о, ты тут. помнишь, договаривались ещё сходить? я свободен", "кидай пати, если не передумал, я свободен" };
	private static final String[] KEPT_LINES = { "о, как и договаривались)", "вот это я понимаю, слово держишь)", "рад, что снова вместе)" };
	private static final String[] BROKEN_LINES = { "мы ж договаривались. ну ок", "так и не позвал. ну и ладно", "эх, а ведь договаривались..." };

	/** Охотник (objectId) → игрок (objectId) → договорённость; из переменной при первом обращении. */
	private final Map<Integer, Map<Integer, Promise>> _promises = new ConcurrentHashMap<>();
	/** Пара «охотник:игрок» в одной пати → {секунд вместе за эту встречу}. */
	private final Map<Long, long[]> _meetings = new ConcurrentHashMap<>();
	/** Пара с открытой договорённостью, оба в мире → напомнил ли за эту встречу в мире. */
	private final Map<Long, Boolean> _sessions = new ConcurrentHashMap<>();
	/** Охотник → когда его переменная последний раз ушла в базу, мс. */
	private final Map<Integer, Long> _stored = new ConcurrentHashMap<>();
	private final PhantomPromiseModel.Clock _clock = new PhantomPromiseModel.Clock();
	private boolean _started;

	private PhantomPromises()
	{
	}

	/**
	 * Один таймер из {@link PhantomRelations#start()}, в том числе для включения без перезапуска.
	 */
	public synchronized void start()
	{
		if (_started)
		{
			return;
		}
		_started = true;
		if (PhantomHuntersConfig.HUNTER_PROMISES)
		{
			resume(System.currentTimeMillis() / 1000);
		}
		ThreadPool.scheduleAtFixedRate(this::tick, TICK, TICK);
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PROMISES;
	}

	private boolean running()
	{
		return _clock.running(PhantomHuntersConfig.HUNTER_PROMISES, PhantomHuntersConfig.HUNTER_PROMISE_PAUSES);
	}

	private void resume(long now)
	{
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		final long clock = variables.getLong(CLOCK, 0);
		_clock.resume(PhantomHuntersConfig.HUNTER_PROMISE_PAUSES, now, clock, variables.getLong(DOWN, 0));
		variables.set(DOWN, _clock.down);
		variables.set(CLOCK, now);
		LOGGER.info(getClass().getSimpleName() + ": promises on, chance " + PhantomHuntersConfig.HUNTER_PROMISE_CHANCE + "%, server was off " + ((clock > 0) && (now > clock) ? now - clock : 0) + " s.");
	}

	// ---------- Тик ----------

	private void tick()
	{
		try
		{
			final long nowMs = System.currentTimeMillis();
			final long now = nowMs / 1000;
			if (!running())
			{
				_clock.pause();
				_meetings.clear();
				_sessions.clear();
				if (!PhantomHuntersConfig.HUNTER_PROMISES)
				{
					return;
				}
				resume(now);
			}
			else
			{
				GlobalVariablesManager.getInstance().set(CLOCK, now);
			}
			final long step = Math.min(MAX_STEP, _clock.step(now));

			final Set<Long> partied = new HashSet<>();
			final Set<Long> near = new HashSet<>();
			final Set<Long> online = new HashSet<>();
			for (Player hunter : World.getPlayers())
			{
				if (!running())
				{
					return;
				}
				if (!PhantomManager.getInstance().isPhantom(hunter) || !PhantomHunterManager.getInstance().isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter))
				{
					continue;
				}

				// Встречи: живые в той же пати; рядом — копится время.
				if (hunter.isInParty())
				{
					for (Player member : hunter.getParty().getMembers())
					{
						if ((member == hunter) || PhantomManager.getInstance().isPhantom(member) || !member.isOnline())
						{
							continue;
						}
						final long key = key(hunter.getObjectId(), member.getObjectId());
						partied.add(key);
						if (hunter.calculateDistance2D(member) <= RANGE)
						{
							near.add(key);
							_meetings.computeIfAbsent(key, k -> new long[1])[0] += step;
						}
					}
				}

				final Map<Integer, Promise> map = promises(hunter);
				if (!map.isEmpty())
				{
					follow(hunter, map, now, nowMs, step, near, online);
				}
			}

			// Встреча кончилась — разошлись: может быть, договорятся.
			for (Map.Entry<Long, long[]> entry : new ArrayList<>(_meetings.entrySet()))
			{
				if (!running())
				{
					return;
				}
				if (partied.contains(entry.getKey()))
				{
					continue;
				}
				_meetings.remove(entry.getKey());
				if (entry.getValue()[0] >= PhantomPromiseModel.MAKE)
				{
					parted((int) (entry.getKey() >> 32), (int) (long) entry.getKey(), entry.getValue()[0], now, nowMs);
				}
			}
			_sessions.keySet().retainAll(online);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + e, e);
		}
	}

	/**
	 * Договорённости охотника в мире: срок, «сдержал», напоминание, шанс прийти, «не пришёл».
	 */
	private void follow(Player hunter, Map<Integer, Promise> map, long now, long nowMs, long step, Set<Long> near, Set<Long> online)
	{
		boolean changed = false;
		boolean counted = false;
		final List<Promise> list;
		synchronized (map)
		{
			list = new ArrayList<>(map.values());
		}
		for (Promise p : list)
		{
			if (p.state != State.OPEN)
			{
				continue;
			}

			final Player player = World.getPlayer(p.player);
			// Лавка вышедшего из игры — не он сам: ни напомнить, ни ждать от неё нечего.
			final boolean present = (player != null) && player.isOnline() && !player.isInOfflineMode();
			final long key = key(hunter.getObjectId(), p.player);
			if (PhantomPromiseModel.stale(p, now, _clock.down))
			{
				PhantomPromiseModel.resolve(p, State.EXPIRED, now);
				changed = true;
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " forgets the promise with " + p.player + ": never met again.");
				continue;
			}
			if (PhantomPromiseModel.overdue(p, now, _clock.down))
			{
				final State verdict = PhantomPromiseModel.verdict(p);
				if (verdict == State.EXPIRED)
				{
					PhantomPromiseModel.resolve(p, State.EXPIRED, now);
					changed = true;
					LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " — promise with " + (present ? player.getName() : String.valueOf(p.player)) + " expires quietly (reminded " + (p.reminded > 0) + ", chance " + p.joint + " s).");
				}
				else if (present && !hunter.isDead())
				{
					// Не пришёл: обида и реплика — когда оба в мире, чтобы было кому сказать.
					PhantomPromiseModel.resolve(p, State.BROKEN, now);
					changed = true;
					stage(hunter, map, now);
					broken(hunter, player, p);
				}
				continue;
			}
			if (!present)
			{
				continue;
			}

			online.add(key);
			if (near.contains(key))
			{
				// Уже вместе: в эту встречу в мире не напоминать, даже если пати распадётся раньше срока «сдержал».
				_sessions.put(key, Boolean.TRUE);
				counted = true;
				if (PhantomPromiseModel.partied(p, now, _clock.down, step))
				{
					changed = true;
					stage(hunter, map, now);
					kept(hunter, player, p);
				}
				continue;
			}
			// Встреча в мире: первый тик — подождать (вход, приветствия), потом напомнить один раз.
			final Boolean said = _sessions.putIfAbsent(key, Boolean.FALSE);
			if (!invitable(hunter, player))
			{
				continue;
			}
			if ((said != null) && !said && PhantomPromiseModel.mayRemind(p, now, _clock.down) && !PhantomInitiative.ignored(hunter, p.player))
			{
				PhantomPromiseModel.reminded(p, now);
				_sessions.put(key, Boolean.TRUE);
				changed = true;
				remind(hunter, player);
			}
			if (p.reminded > 0)
			{
				PhantomPromiseModel.joint(p, now, _clock.down, step);
				counted = true;
			}
		}
		if (changed || counted)
		{
			save(hunter, map, now, nowMs, changed);
		}
	}

	/**
	 * Охотник пошёл бы в пати по инвайту прямо сейчас: на каче и свободен, не в пати, уровень близкий, не враг, спор о добыче забыт, не в рейде и не на ивенте; игрок его слышит.
	 * Иначе шанс прийти не считается: «не пришёл» не на игроке.
	 */
	private static boolean invitable(Player hunter, Player player)
	{
		return !hunter.isDead() && !hunter.isInParty() && PhantomHunterManager.getInstance().isHunting(hunter) && (Math.abs(hunter.getLevel() - player.getLevel()) <= PhantomRoles.inviteGap(hunter, player, LEVEL_GAP))
			&& !PhantomRelations.getInstance().isEnemy(hunter, player) && !PhantomQuarrels.getInstance().bars(hunter, player) && !PhantomQuarrels.getInstance().byTurn(hunter, player) && !PhantomChat.ignores(player, hunter) && (PhantomRaid.getInstance().raidOf(hunter) == null) && !PhantomEvents.getInstance().isBusy(hunter) && !hunter.isInOlympiadMode();
	}

	// ---------- События ----------

	/**
	 * Встреча в пати кончилась ({@code seconds} вместе): по-хорошему и с шансом — уговор и шёпот.
	 */
	private void parted(int hunterId, int playerId, long seconds, long now, long nowMs)
	{
		final Player hunter = World.getPlayer(hunterId);
		final Player player = World.getPlayer(playerId);
		// Игрок вышел из игры — сказать некому: без уговора.
		if ((hunter == null) || (player == null) || !player.isOnline() || player.isInOfflineMode() || hunter.isDead() || PhantomManager.getInstance().isSecret(hunter))
		{
			return;
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(hunter, player) || (relations.grudge(hunter, player) >= FRESH_GRUDGE))
		{
			return;
		}
		// Сам вот-вот пропадёт на несколько дней — не обещает.
		if (PhantomAbsence.enabled())
		{
			for (long day = 0; day <= (PhantomPromiseModel.TERM / 86400); day++)
			{
				if (PhantomAbsence.away(hunter.getName(), nowMs + (day * 86400000L)))
				{
					return;
				}
			}
		}

		final Map<Integer, Promise> map = promises(hunter);
		synchronized (map)
		{
			if (!PhantomPromiseModel.mayMake(map, playerId, now) || (Rnd.get(100) >= PhantomHuntersConfig.HUNTER_PROMISE_CHANCE))
			{
				return;
			}
			PhantomPromiseModel.make(map, playerId, now, _clock.down);
		}
		save(hunter, map, now, nowMs, true);
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " promises " + player.getName() + " to party again (" + (seconds / 60) + " min together).");
		PhantomChat.getInstance().hunterEvent(hunter, player, "PROMISE", "вы с игроком " + player.getName() + " " + (seconds / 60) + " мин были в одной пати и только что разошлись по-хорошему. Напиши ему в личку одну короткую реплику: было хорошо, давай как-нибудь ещё сходим вместе. Ты говоришь это всерьёз", PROMISE_LINES[Rnd.get(PROMISE_LINES.length)], SAY_COOLDOWN, true);
	}

	/**
	 * Игрок сам предложил сходить ещё (Alt+B, «Недавно играли вместе»): без шанса и без получаса вместе, остальные правила те же.
	 * @return договорились; {@code false} — уже договаривались недавно, у охотника таких два, он в обиде или ключ выключен
	 */
	public boolean propose(Player hunter, Player player)
	{
		if (!running() || !PhantomHunterManager.getInstance().isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter) || PhantomManager.getInstance().isPhantom(player))
		{
			return false;
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(hunter, player) || (relations.grudge(hunter, player) >= FRESH_GRUDGE))
		{
			return false;
		}
		final long nowMs = System.currentTimeMillis();
		final long now = nowMs / 1000;
		final Map<Integer, Promise> map = promises(hunter);
		synchronized (map)
		{
			if (!PhantomPromiseModel.mayMake(map, player.getObjectId(), now))
			{
				return false;
			}
			// Сейчас они не вместе: первая же пати — уже «ещё раз», а не та же встреча.
			PhantomPromiseModel.make(map, player.getObjectId(), now, _clock.down).fresh = !hunter.isInParty() || (hunter.getParty() != player.getParty());
		}
		save(hunter, map, now, nowMs, true);
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " agrees with " + player.getName() + " to party again (asked on the board).");
		PhantomChat.getInstance().hunterEvent(hunter, player, "PROMISE", player.getName() + " предложил тебе ещё раз сходить вместе в пати, и ты согласился. Ответь ему в личку одной короткой репликой, точного времени не называй", AGREED_LINES[Rnd.get(AGREED_LINES.length)], SAY_COOLDOWN, true);
		return true;
	}

	private void remind(Player hunter, Player player)
	{
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " reminds " + player.getName() + " of the promise to party again.");
		PhantomChat.getInstance().hunterEvent(hunter, player, "PROMISE_REMIND", "вы с игроком " + player.getName() + " договаривались снова сходить вместе в пати. Он сейчас в игре, а ты свободен. Напомни ему в личку одной короткой репликой и позови: пусть кинет пати", REMIND_LINES[Rnd.get(REMIND_LINES.length)], PhantomPromiseModel.REMIND_GAP * 1000, true);
	}

	private void kept(Player hunter, Player player, Promise p)
	{
		PhantomRelations.getInstance().record(hunter, player, PhantomRelations.Kind.PROMISE_KEPT);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " kept the promise to " + hunter.getName() + " (" + (p.party / 60) + " min in a party again).");
		PhantomChat.getInstance().hunterEvent(hunter, player, "PROMISE_KEPT", "вы с игроком " + player.getName() + " договаривались снова сходить вместе в пати — и вот вы снова в одной пати. Скажи ему в личку одну короткую тёплую реплику, что рад", KEPT_LINES[Rnd.get(KEPT_LINES.length)], SAY_COOLDOWN, true);
	}

	private void broken(Player hunter, Player player, Promise p)
	{
		PhantomRelations.getInstance().record(hunter, player, PhantomRelations.Kind.PROMISE_BROKEN);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " broke the promise to " + hunter.getName() + " (reminded, " + (p.joint / 60) + " min both in the world, no party).");
		PhantomChat.getInstance().hunterEvent(hunter, player, "PROMISE_BROKEN", "вы с игроком " + player.getName() + " договаривались снова сходить вместе в пати. Ты ему напоминал, вы оба были в игре, ты был свободен, а он так и не позвал, и срок прошёл. Скажи ему в личку одну короткую реплику, что ты разочарован, без грубости", BROKEN_LINES[Rnd.get(BROKEN_LINES.length)], SAY_COOLDOWN, true);
	}

	// ---------- Чтение ----------

	/**
	 * @return у охотника открыта договорённость с игроком и срок ещё идёт (ключ выключен — нет)
	 */
	public boolean isOpen(Player hunter, Player player)
	{
		if (!running() || (hunter == null) || (player == null))
		{
			return false;
		}
		final Map<Integer, Promise> map = promises(hunter);
		synchronized (map)
		{
			final Promise p = map.get(player.getObjectId());
			return (p != null) && (p.state == State.OPEN) && !PhantomPromiseModel.overdue(p, System.currentTimeMillis() / 1000, _clock.down);
		}
	}

	/**
	 * @param stored переменная {@value #VARIABLE} охотника, он может быть не в мире
	 * @param except этого игрока не считать
	 * @return кто-то, с кем открыт уговор, сейчас в игре
	 */
	boolean waitsOnline(String stored, int except)
	{
		if (!running() || stored.isEmpty())
		{
			return false;
		}
		final long now = System.currentTimeMillis() / 1000;
		for (Map.Entry<Integer, Promise> entry : PhantomPromiseModel.parse(stored).entrySet())
		{
			final Promise p = entry.getValue();
			final Player player = (p.state != State.OPEN) || (entry.getKey() == except) || PhantomPromiseModel.overdue(p, now, _clock.down) ? null : World.getPlayer(entry.getKey());
			if ((player != null) && player.isOnline() && !player.isInOfflineMode())
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Для мозгов — в блок игрока ({@link PhantomRelations#json}): {@code "promise":{…},} по {@link PhantomPromiseModel#json}; ключ выключен или нечего сказать — ничего.
	 */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		if (!running() || (hunter == null) || (player == null))
		{
			return;
		}
		final Map<Integer, Promise> map = promises(hunter);
		synchronized (map)
		{
			sb.append(PhantomPromiseModel.json(map.get(player.getObjectId()), System.currentTimeMillis() / 1000, _clock.down));
		}
	}

	// ---------- Хранение ----------

	private Map<Integer, Promise> promises(Player hunter)
	{
		return _promises.computeIfAbsent(hunter.getObjectId(), id -> PhantomPromiseModel.parse(hunter.getVariables().getString(VARIABLE, "")));
	}

	/** До record() кладём итог в переменные. Запись отношений тоже сохраняет все переменные охотника. */
	private static void stage(Player hunter, Map<Integer, Promise> map, long now)
	{
		final String value;
		synchronized (map)
		{
			PhantomPromiseModel.trim(map, now);
			value = PhantomPromiseModel.serialize(map.values());
		}
		hunter.getVariables().set(VARIABLE, value);
	}

	/** В базу — сразу при смене состояния, счётчики — не чаще {@value #SAVE_GAP} мс. */
	private void save(Player hunter, Map<Integer, Promise> map, long now, long nowMs, boolean force)
	{
		stage(hunter, map, now);
		if (force || ((nowMs - _stored.getOrDefault(hunter.getObjectId(), 0L)) >= SAVE_GAP))
		{
			_stored.put(hunter.getObjectId(), nowMs);
			ThreadPool.execute(() -> hunter.getVariables().storeMe());
		}
	}

	private static long key(int hunter, int player)
	{
		return (((long) hunter) << 32) | (player & 0xFFFFFFFFL);
	}

	public static PhantomPromises getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomPromises INSTANCE = new PhantomPromises();
	}
}
