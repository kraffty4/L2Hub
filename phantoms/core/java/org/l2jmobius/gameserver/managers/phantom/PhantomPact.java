// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomPactModel.Mode;
import org.l2jmobius.gameserver.managers.phantom.PhantomPactModel.Pact;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.IBaseEvent;
import org.l2jmobius.gameserver.mechanics.events.listeners.FunctionEventListener;
import org.l2jmobius.gameserver.mechanics.events.returns.TerminateReturn;

/**
 * L2Hub: уговор «качаемся вместе» — охотник ждёт живого друга (docs/PHANTOMS.md, раздел 4.186; ключ {@code HunterLevelPacts}, по умолчанию выключен).
 * Вместе, то есть в одной пати, опыт обычный. Врозь — пауза, доля или предел отрыва ({@link PhantomPactModel}). У охотника один уговор: второму другу он честно отказывает.
 * Опыт придерживает слушатель {@code ON_PLAYABLE_EXP_CHANGED}, поэтому под уговор попадает любой источник: бой, квест, простой сервера ({@link PhantomOfflineWorld}). Непринятое не копится.
 * Хранится в глобальных переменных по имени охотника, как жизнь пешки ({@link PhantomLifecycle}): уговор виден и снимается, даже когда охотника нет в мире.
 */
public final class PhantomPact
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPact.class.getName());

	private static final String VARIABLE = "L2HubPact_";
	private static final String FRIEND = "SELECT char_name, level FROM characters WHERE charId=?";
	/** Больше стольких охотников одного игрока ждать не могут: пати. */
	private static final int LIMIT = 8;
	/** Обида сильнее этой — не договорится. */
	private static final double FRESH_GRUDGE = 1;
	/** Не виделись дольше — охотник радуется встрече, мс. */
	private static final long LONG_APART = 3600000;
	private static final long SAY_COOLDOWN = 60000;

	private static final String[] MADE_LINES = { "договорились, без тебя вперёд не убегу)", "ок, жду тебя. вместе веселее", "замётано, качаемся вместе" };
	private static final String[] MET_LINES = { "о, дождался) погнали", "наконец-то, а то я тут на месте топчусь)", "ну что, поехали дальше вместе" };
	private static final String[] TAKEN_LINES = { "не могу, я уже с другим человеком договорился вместе качаться", "сорян, я уже жду другого друга" };
	private static final String[] REFUSED_LINES = { "не, давай без этого", "после того что было? не" };
	private static final String[] ENDED_LINES = { "ок, тогда качаюсь как обычно", "понял, дальше сам по себе. зови если что" };

	/** Чем кончилась просьба. */
	public enum Answer
	{
		MADE,
		/** Уже ждёт другого. */
		TAKEN,
		/** Враг или свежая обида. */
		REFUSED,
		/** Этого игрока ждут уже {@value PhantomPact#LIMIT}. */
		MANY,
		OFF
	}

	/** Имя охотника → уговор; кривая запись сюда не попадает. */
	private final Map<String, Pact> _pacts = new ConcurrentHashMap<>();
	/** Охотник (objectId) → на каком его объекте уже висит слушатель. */
	private final Map<Integer, Player> _listened = new ConcurrentHashMap<>();
	/** Имя охотника → когда последний раз были вместе, мс. */
	private final Map<String, Long> _met = new ConcurrentHashMap<>();
	/** Разрешённая часть опыта начисляется из самого слушателя: второй раз её не резать. */
	private final ThreadLocal<Boolean> _paying = ThreadLocal.withInitial(() -> Boolean.FALSE);

	private PhantomPact()
	{
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Pact pact = PhantomPactModel.decode(String.valueOf(entry.getValue()));
				if (pact != null)
				{
					_pacts.put(entry.getKey().substring(VARIABLE.length()), pact);
				}
			}
		}
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_LEVEL_PACTS;
	}

	// ---------- Уговор ----------

	/**
	 * Игрок просит охотника подождать его. С тем же игроком — смена условия.
	 * @param hunter охотник в мире
	 * @param player живой игрок
	 * @param code {@code pause}, {@code slow} или {@code gap}
	 */
	public synchronized Answer make(Player hunter, Player player, String code)
	{
		final Mode mode = Mode.of(code);
		if (!enabled() || (mode == null) || !PhantomHunterManager.getInstance().isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter) || PhantomManager.getInstance().isPhantom(player))
		{
			return Answer.OFF;
		}
		final Pact now = _pacts.get(hunter.getName());
		if ((now != null) && (now.player() != player.getObjectId()))
		{
			say(hunter, player, "PACT_NO", player.getName() + " просит тебя качаться только вместе с ним, но ты уже договорился с другим человеком. Откажи одной короткой репликой, имени другого не называй", TAKEN_LINES);
			return Answer.TAKEN;
		}
		if (PhantomRelations.getInstance().isEnemy(hunter, player) || (PhantomRelations.getInstance().grudge(hunter, player) >= FRESH_GRUDGE))
		{
			say(hunter, player, "PACT_NO", player.getName() + " просит тебя качаться только вместе с ним, а у тебя на него обида. Откажи одной короткой репликой", REFUSED_LINES);
			return Answer.REFUSED;
		}
		if ((now == null) && (_pacts.values().stream().filter(pact -> pact.player() == player.getObjectId()).count() >= LIMIT))
		{
			return Answer.MANY;
		}
		final long mark = now == null ? hunter.getExp() : Math.max(now.mark(), hunter.getExp());
		put(hunter.getName(), new Pact(player.getObjectId(), player.getName(), mode, mark, player.getLevel(), System.currentTimeMillis() / 1000));
		_met.put(hunter.getName(), System.currentTimeMillis());
		listen(hunter);
		store(hunter.getName());
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " (level " + hunter.getLevel() + ") waits for " + player.getName() + " (level " + player.getLevel() + "): " + mode.code + ".");
		say(hunter, player, "PACT_MADE", "вы с игроком " + player.getName() + " только что договорились качаться вместе: пока его нет, ты вперёд не убегаешь. Подтверди одной короткой репликой", MADE_LINES);
		return Answer.MADE;
	}

	/**
	 * Снять уговор может только тот, с кем договорились; охотник при этом может быть не в мире.
	 * @return был ли уговор с этим игроком
	 */
	public synchronized boolean cancel(String hunterName, Player player)
	{
		final Pact pact = _pacts.get(hunterName);
		if ((pact == null) || (pact.player() != player.getObjectId()))
		{
			return false;
		}
		end(hunterName, "cancelled by " + player.getName());
		final Player hunter = World.getPlayer(hunterName);
		if ((hunter != null) && PhantomManager.getInstance().isPhantom(hunter))
		{
			say(hunter, player, "PACT_ENDED", player.getName() + " больше не просит тебя ждать, дальше качаешься в своём темпе. Ответь одной короткой репликой, без обиды", ENDED_LINES);
		}
		return true;
	}

	/** Охотников сбросили: уговаривались с прежним персонажем. */
	synchronized void onReset(Collection<String> names)
	{
		for (String name : List.copyOf(_pacts.keySet()))
		{
			if ((names == null) || names.stream().anyMatch(name::equalsIgnoreCase))
			{
				end(name, "the character was reset");
			}
		}
	}

	/**
	 * @return что охотник делает врозь с этим игроком ({@code pause}, {@code slow}, {@code gap}) или пустая строка
	 */
	public String mode(String hunterName, Player player)
	{
		final Pact pact = enabled() ? _pacts.get(hunterName) : null;
		return (pact != null) && (pact.player() == player.getObjectId()) ? pact.mode().code : "";
	}

	/** @return кто ждёт этого игрока: имя пешки → {@code pause}, {@code slow} или {@code gap}, по имени */
	Map<String, String> mine(Player player)
	{
		final Map<String, String> mine = new TreeMap<>();
		if (enabled())
		{
			_pacts.forEach((name, pact) ->
			{
				if (pact.player() == player.getObjectId())
				{
					mine.put(name, pact.mode().code);
				}
			});
		}
		return mine;
	}

	/** Охотник кого-то ждёт: старение ({@link PhantomLifecycle}) его из мира не уводит. */
	static boolean waits(String hunterName)
	{
		return enabled() && getInstance()._pacts.containsKey(hunterName);
	}

	/**
	 * @param except этого игрока не считать
	 * @return тот, кого охотник ждёт, сейчас в игре
	 */
	static boolean waitsOnline(String hunterName, int except)
	{
		final Pact pact = enabled() ? getInstance()._pacts.get(hunterName) : null;
		final Player friend = (pact == null) || (pact.player() == except) ? null : World.getPlayer(pact.player());
		return (friend != null) && friend.isOnline() && !friend.isInOfflineMode();
	}

	/**
	 * @return имя друга, если опыт охотника сейчас придержан уговором, иначе {@code null}. По такому приросту о споте и решении судить нельзя.
	 */
	static String held(Player hunter)
	{
		final Pact pact = enabled() ? getInstance()._pacts.get(hunter.getName()) : null;
		return (pact == null) || together(hunter, World.getPlayer(pact.player())) ? null : pact.name();
	}

	// ---------- Опыт ----------

	/** Охотник входит в мир — до начисления простоя. */
	void onEnter(Player hunter)
	{
		final Pact pact = _pacts.get(hunter.getName());
		if (pact == null)
		{
			return;
		}
		if (World.getPlayer(pact.player()) == null)
		{
			// Друг мог вырасти, пока охотника не было, или персонажа больше нет.
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement(FRIEND))
			{
				ps.setInt(1, pact.player());
				try (ResultSet rs = ps.executeQuery())
				{
					if (!rs.next() || !pact.name().equalsIgnoreCase(rs.getString("char_name")))
					{
						end(hunter.getName(), "no character " + pact.name());
						return;
					}
					put(hunter.getName(), pact.withLevel(rs.getInt("level")));
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": level of " + pact.name() + " is unknown, keeping " + pact.level() + ". " + e.getMessage(), e);
			}
		}
		listen(hunter);
	}

	private void listen(Player hunter)
	{
		if (_listened.put(hunter.getObjectId(), hunter) != hunter)
		{
			hunter.addListener(new FunctionEventListener(hunter, EventType.ON_PLAYABLE_EXP_CHANGED, (IBaseEvent event) -> onExp(hunter, PhantomCompat.expChange(event)), this));
		}
	}

	/**
	 * @param change сколько опыта было и сколько станет
	 */
	private TerminateReturn onExp(Player hunter, long[] change)
	{
		final long amount = change[1] - change[0];
		if (!enabled() || (amount <= 0) || _paying.get())
		{
			return null;
		}
		final Pact pact = _pacts.get(hunter.getName());
		if (pact == null)
		{
			return null;
		}

		// И рядом с другом: время мира помнит, докуда охотник дорос.
		final long scaled = PhantomWorldTime.getInstance().scaled(hunter, change[0], amount);
		final Player friend = World.getPlayer(pact.player());
		if (together(hunter, friend))
		{
			put(hunter.getName(), pact.withLevel(friend.getLevel()).withMark(change[1]));
			met(hunter, friend);
			return null;
		}
		// Друг стал врагом: ждать некого, за этот бой — обычное по времени мира. Уговор снимается секундой позже: слушателей двое, порядок их не обещан, и пока уговор есть, PhantomWorldTime
		// тот же бой второй раз не посчитает.
		final boolean enemy = (friend != null) && PhantomRelations.getInstance().isEnemy(hunter, friend);
		if (enemy)
		{
			ThreadPool.schedule(() ->
			{
				final Pact now = _pacts.get(hunter.getName());
				if ((now != null) && (now.player() == pact.player()))
				{
					end(hunter.getName(), friend.getName() + " is an enemy now");
				}
			}, 1000);
		}

		final int level = friend != null ? friend.getLevel() : pact.level();
		final ExperienceData table = ExperienceData.getInstance();
		final long limit = table.getExpForLevel(Math.min(level + PhantomHuntersConfig.HUNTER_LEVEL_PACT_GAP + 1, table.getMaxLevel())) - 1;
		final long allowed = enemy ? scaled : PhantomPactModel.allow(pact.mode(), change[0], scaled, pact.mark(), limit, PhantomHuntersConfig.HUNTER_LEVEL_PACT_SHARE);
		if (!enemy)
		{
			put(hunter.getName(), pact.withLevel(level).withMark(change[0] + allowed));
		}
		if (allowed == amount)
		{
			return null;
		}
		PhantomWorldTime.getInstance().withhold(hunter, amount - allowed);
		if (allowed > 0)
		{
			_paying.set(Boolean.TRUE);
			try
			{
				hunter.getStat().addExp(allowed);
			}
			finally
			{
				_paying.set(Boolean.FALSE);
			}
		}
		return new TerminateReturn(true, true, true);
	}

	private static boolean together(Player hunter, Player friend)
	{
		return (friend != null) && friend.isOnline() && !friend.isInOfflineMode() && hunter.isInParty() && (hunter.getParty() == friend.getParty());
	}

	private void met(Player hunter, Player friend)
	{
		final long now = System.currentTimeMillis();
		final Long last = _met.put(hunter.getName(), now);
		if ((last == null) || ((now - last) > LONG_APART))
		{
			say(hunter, friend, "PACT_MET", "вы с игроком " + friend.getName() + " договаривались качаться вместе, ты его ждал, и вот вы снова в одной пати. Скажи ему одну короткую радостную реплику", MET_LINES);
		}
	}

	// ---------- Остальное ----------

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}): {@code "pact":"pause",}; уговора нет — ничего. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		final String mode = (hunter == null) || (player == null) ? "" : mode(hunter.getName(), player);
		if (!mode.isEmpty())
		{
			sb.append("\"pact\":\"").append(mode).append("\",");
		}
	}

	private static void say(Player hunter, Player player, String kind, String what, String[] lines)
	{
		PhantomChat.getInstance().hunterEvent(hunter, player, kind, what, lines[Rnd.get(lines.length)], SAY_COOLDOWN, true);
	}

	private void end(String hunterName, String why)
	{
		_pacts.remove(hunterName);
		_met.remove(hunterName);
		GlobalVariablesManager.getInstance().remove(VARIABLE + hunterName);
		store(hunterName);
		LOGGER.info(getClass().getSimpleName() + ": " + hunterName + " no longer waits: " + why + ".");
	}

	private void put(String hunterName, Pact pact)
	{
		if (pact != _pacts.put(hunterName, pact))
		{
			GlobalVariablesManager.getInstance().set(VARIABLE + hunterName, PhantomPactModel.encode(pact));
		}
	}

	/** Уговор и отказ от него — сразу в базу; отметка опыта ждёт общего сохранения мира. */
	private static void store(String hunterName)
	{
		ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + hunterName));
	}

	public static PhantomPact getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomPact INSTANCE = new PhantomPact();
	}
}
