// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomWorldClock.Clock;
import org.l2jmobius.gameserver.managers.phantom.PhantomWorldClock.Start;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.IBaseEvent;
import org.l2jmobius.gameserver.mechanics.events.listeners.FunctionEventListener;
import org.l2jmobius.gameserver.mechanics.events.returns.TerminateReturn;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;

/**
 * L2Hub: время мира (docs/PHANTOMS.md, раздел 4.187): темп ({@code HunterWorldTempo}), пауза ({@code HunterWorldPause}), простой сервера и какой сегодня день мира.<br>
 * По этим часам пешки растут ({@link #scaled}, {@link PhantomOfflineWorld}) и сменяются поколения ({@link PhantomLifecycle}). Всё, о чём договариваются с живым, — встречи
 * ({@link PhantomPromises}), вечера и выходные ({@link PhantomDayCycle}), отлучки ({@link PhantomAbsence}) — идёт по настоящему календарю и сюда не смотрит.
 */
public final class PhantomWorldTime
{
	private static final Logger LOGGER = Logger.getLogger(PhantomWorldTime.class.getName());

	/** Отметка часов: {@link Clock#encode}. */
	private static final String CLOCK = "L2HubWorldClock";
	/** Отметка прежних версий: пишется и дальше, чтобы после отката программы время работы не сошло за простой. */
	private static final String ALIVE = "L2HubWorldAlive";
	/** Сколько минут простоя мир прожил за всю историю, уже с темпом; сколько из них получил охотник — в его {@link PhantomOfflineWorld#PAID}. */
	static final String DOWN_TOTAL = "L2HubWorldDownMinutes";
	private static final long STAMP = 300000;
	private static final String FIRST_PAWN = "SELECT MIN(createDate) FROM characters WHERE account_name=? AND createDate>'2020-01-01'";

	private volatile Clock _clock;
	/** Охотник (objectId) → докуда он уже дорастал. */
	private final Map<Integer, Peak> _peaks = new ConcurrentHashMap<>();
	/** Охотник (objectId) → сколько боевого опыта ему с входа не дали темп, пауза и уговор; минус — дали сверх. */
	private final Map<Integer, Long> _withheld = new ConcurrentHashMap<>();
	/** Опыт уже посчитан по темпу: второй раз его не менять. */
	private final ThreadLocal<Boolean> _asIs = ThreadLocal.withInitial(() -> Boolean.FALSE);

	/** У сабкласса свой опыт, поэтому и вершина своя. */
	private record Peak(int body, long exp)
	{
	}

	private PhantomWorldTime()
	{
	}

	/**
	 * Старт сервера, до первого охотника. Отметка, простой и доход за него ложатся в базу одним запросом: убитый сервер не посчитает их второй раз.
	 * @return сколько мир стоял и за сколько положен доход
	 */
	synchronized Start start()
	{
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		final long now = System.currentTimeMillis();
		Clock last = Clock.decode(variables.getString(CLOCK, null));
		if (last == null)
		{
			// Мир жил до появления часов: день первый — когда родилась самая старая пешка, раньше на возраст мира (раздел 4.90). Простой до этого старта не считаем:
			// отметка прежних версий при выключенном HunterOfflineWorld не двигалась, и месяцы игры сошли бы за простой.
			last = new Clock(now, now, 100, firstPawn(now) - (PhantomWorldAge.given() * PhantomWorldClock.DAY));
		}
		// Отметка прежних версий свежее часов: программу откатывали, и до этой минуты сервер работал.
		final long alive = variables.getLong(ALIVE, 0);
		if ((alive > last.anchor()) && (alive <= now))
		{
			last = PhantomWorldClock.move(last, alive, last.tempo());
		}

		final Start start = PhantomWorldClock.start(last, now, tempo(), PhantomHuntersConfig.HUNTER_OFFLINE_WORLD, PhantomHuntersConfig.HUNTER_OFFLINE_WORLD_MAX_DAYS);
		if (start.paid() > 0)
		{
			variables.set(DOWN_TOTAL, variables.getLong(DOWN_TOTAL, 0) + start.paid());
		}
		save(start.clock());
		LOGGER.info(getClass().getSimpleName() + ": day " + day() + " of the world, " + pace() + (start.down() > 0 ? ", the server was down " + start.down() + " min, " + start.paid() + " of them count" : "") + ".");
		ThreadPool.scheduleAtFixedRate(this::stamp, STAMP, STAMP);
		return start;
	}

	private synchronized void stamp()
	{
		save(step(_clock, System.currentTimeMillis()));
	}

	private static Clock step(Clock clock, long real)
	{
		return PhantomWorldClock.step(clock, real, tempo(), PhantomHuntersConfig.HUNTER_OFFLINE_WORLD, PhantomHuntersConfig.HUNTER_OFFLINE_WORLD_MAX_DAYS);
	}

	private void save(Clock clock)
	{
		_clock = clock;
		GlobalVariablesManager.getInstance().set(CLOCK, clock.encode());
		GlobalVariablesManager.getInstance().set(ALIVE, clock.anchor());
		PhantomGlobals.save(CLOCK, ALIVE, DOWN_TOTAL);
	}

	/** Раз в 10 с ({@link PhantomHunterManager}): темп в конфиге сменили на ходу. */
	synchronized void control()
	{
		if ((_clock != null) && (_clock.tempo() != tempo()))
		{
			stamp();
			LOGGER.info(getClass().getSimpleName() + ": day " + day() + " of the world, " + pace() + " from now on.");
		}
	}

	/** Мир «открылся столько дней назад» ({@link PhantomWorldAge}): старше — можно, моложе — нет. */
	synchronized void aged(int days)
	{
		if (_clock != null)
		{
			born(Math.min(_clock.born(), now() - (days * PhantomWorldClock.DAY)));
		}
	}

	/** Сброс всех охотников: мир начинается заново. */
	synchronized void reborn()
	{
		if (_clock != null)
		{
			born(now());
		}
	}

	private void born(long born)
	{
		final Clock clock = step(_clock, System.currentTimeMillis());
		save(new Clock(clock.anchor(), clock.world(), clock.tempo(), born));
	}

	/**
	 * @return когда родилась самая старая пешка; их ещё нет или база не ответила — {@code other}
	 */
	private static long firstPawn(long other)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(FIRST_PAWN))
		{
			ps.setString(1, PhantomsConfig.PHANTOM_ACCOUNT);
			try (ResultSet rs = ps.executeQuery())
			{
				final Date date = rs.next() ? rs.getDate(1) : null;
				return date == null ? other : Math.min(other, date.getTime());
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomWorldTime.class.getSimpleName() + ": the first day of the world is unknown, counting from today.", e);
			return other;
		}
	}

	/**
	 * @return темп мира, %; 0 — пауза
	 */
	static int tempo()
	{
		return PhantomHuntersConfig.HUNTER_WORLD_PAUSE ? 0 : PhantomHuntersConfig.HUNTER_WORLD_TEMPO;
	}

	/**
	 * @return время мира, мс. До старта часов — настоящее
	 */
	static long now()
	{
		return at(System.currentTimeMillis());
	}

	/**
	 * @return какое время в мире, когда на компьютере {@code real}
	 */
	static long at(long real)
	{
		final Clock clock = getInstance()._clock;
		return clock == null ? real : step(clock, real).world();
	}

	/**
	 * @return какой день живёт мир, с первого
	 */
	private long day()
	{
		return (PhantomDayCycle.day(now()) - PhantomDayCycle.day(_clock.born())) + 1;
	}

	/** @return день мира, с первого; 0 — часов ещё нет */
	static int today()
	{
		return getInstance()._clock == null ? 0 : (int) getInstance().day();
	}

	private static String pace()
	{
		return tempo() == 0 ? "paused" : "tempo " + tempo() + " %";
	}

	/** Для лаунчера и мозгов ({@code L2HubHunters.json}): {@code "world":{"day":43,"tempo":100},}; часов ещё нет — ничего. */
	void json(StringBuilder sb)
	{
		if (_clock != null)
		{
			sb.append("\"world\":{\"day\":").append(day()).append(",\"tempo\":").append(tempo()).append("},");
		}
	}

	// ---------- Опыт ----------

	/** Охотник входит в мир — до уговора и простоя. */
	void onEnter(Player hunter)
	{
		// Вершину прошлых входов не теряем: опыт до смерти персонаж помнит только за последнюю.
		peak(hunter, Math.max(hunter.getExp(), hunter.getExpBeforeDeath()));
		hunter.addListener(new FunctionEventListener(hunter, EventType.ON_PLAYABLE_EXP_CHANGED, (IBaseEvent event) -> onExp(hunter, PhantomCompat.expChange(event)), this));
	}

	/** Персонажа удалили: его номер может достаться другому. */
	void forget(int charId)
	{
		_peaks.remove(charId);
		_withheld.remove(charId);
	}

	private TerminateReturn onExp(Player hunter, long[] change)
	{
		final long amount = change[1] - change[0];
		// У кого уговор (раздел 4.186), тому темп считает он сам: сначала темп, потом условие.
		if ((amount <= 0) || PhantomPact.waits(hunter.getName()))
		{
			return null;
		}
		final long allowed = scaled(hunter, change[0], amount);
		if (allowed == amount)
		{
			return null;
		}
		withhold(hunter, amount - allowed);
		if (allowed > 0)
		{
			asIs(() -> hunter.getStat().addExp(allowed));
		}
		return new TerminateReturn(true, true, true);
	}

	/**
	 * @param before сколько опыта было
	 * @param amount сколько принёс бой
	 * @return сколько получит охотник при нынешнем темпе. В одной пати с живым темп обычный: рядом с игроком друг растёт, как он. Потерянное на смерти возвращается
	 *         целиком, боем или воскрешением: саму потерю темп не меняет, и иначе медленный мир откатывался бы назад, а быстрый рос бы на смертях
	 */
	long scaled(Player hunter, long before, long amount)
	{
		final int tempo = tempo();
		// И при обычном темпе: смерти могли случиться до паузы.
		final long top = peak(hunter, Math.max(before, hunter.getExpBeforeDeath()));
		if ((tempo == 100) || _asIs.get())
		{
			return amount;
		}
		if (withPlayer(hunter))
		{
			peak(hunter, before + amount);
			return amount;
		}
		final long back = Math.min(amount, top - before);
		return back + PhantomWorldClock.scale(amount - back, tempo);
	}

	private long peak(Player hunter, long exp)
	{
		return _peaks.merge(hunter.getObjectId(), new Peak(hunter.getClassIndex(), exp), (was, now) -> (was.body() == now.body()) && (was.exp() > now.exp()) ? was : now).exp();
	}

	/** Опыт за бой, который охотник не получил: темп, пауза, уговор ({@link PhantomPact}). */
	void withhold(Player hunter, long amount)
	{
		if (_asIs.get())
		{
			return;
		}
		// Карму бой снимает за весь опыт, как в PlayerStat.addExp: темп и пауза меняют рост, а не жизнь.
		if ((amount > 0) && (PhantomCompat.karma(hunter) > 0) && !hunter.isCursedWeaponEquipped() && !hunter.isInsideZone(ZoneId.PVP))
		{
			PhantomCompat.setKarma(hunter, Math.max(0, PhantomCompat.karma(hunter) - Formulas.calculateKarmaLost(hunter, amount)));
		}
		// На своём потолке и на последнем уровне опыт не идёт и без темпа: придерживать нечего.
		final ExperienceData table = ExperienceData.getInstance();
		if (!PhantomLifecycle.getInstance().blocked(hunter) && (hunter.getExp() < (table.getExpForLevel(table.getMaxLevel()) - 1)))
		{
			_withheld.merge(hunter.getObjectId(), amount, Long::sum);
		}
	}

	/** Начислить опыт, который уже посчитан по времени мира. */
	void asIs(Runnable paying)
	{
		final boolean was = _asIs.get();
		_asIs.set(Boolean.TRUE);
		try
		{
			paying.run();
		}
		finally
		{
			_asIs.set(was);
		}
	}

	private static boolean withPlayer(Player hunter)
	{
		if (hunter.isInParty())
		{
			for (Player member : hunter.getParty().getMembers())
			{
				if (!PhantomManager.isPhantomAccount(member))
				{
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * @return мир на паузе, и этот охотник сейчас не растёт
	 */
	static boolean stands(Player hunter)
	{
		return (tempo() == 0) && !withPlayer(hunter);
	}

	/**
	 * @return сколько опыта было бы у охотника, если бы с входа ему ничего не придерживали. О споте и решении судят по приросту этого числа: сменился темп, вступил в пати
	 *         с живым или погиб посреди наблюдения — ничего не исказится
	 */
	static long natural(Player hunter)
	{
		return hunter.getExp() + getInstance()._withheld.getOrDefault(hunter.getObjectId(), 0L);
	}

	public static PhantomWorldTime getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomWorldTime INSTANCE = new PhantomWorldTime();
	}
}
