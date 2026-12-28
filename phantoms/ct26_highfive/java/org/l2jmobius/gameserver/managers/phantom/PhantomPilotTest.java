// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;

/**
 * Самопроверка {@code HuntersSelfTest = PILOT} или {@code PILOT:имя+имя} (раздел 4.250), только на копии мира: настоящий герой ставится посреди Глудио и остаётся с ИИ. За {@link #MINUTES} минут он должен
 * сам дойти до спота и набрать опыт, не продав ни одной своей вещи и не залезши в нетронутую долю кошелька; потом его забирают, и всё сверяется с базой.<br>
 * {@code PILOTQUEST:имя} — то же с квестом (раздел 4.252, нужен {@code HunterRealQuests}): герой берёт квест, как хозяин, и остаётся с ИИ. Посреди квеста его на минуту забирают: этап и вещи обязаны
 * остаться теми же. Дальше он доводит квест до награды.
 */
final class PhantomPilotTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPilotTest.class.getName());
	private static final Location GLUDIO = new Location(-14176, 126770, -3160, 0);
	private static final int MINUTES = 15;
	private static final long STEP = 10000;
	private static final AtomicInteger LEFT = new AtomicInteger();
	private static final AtomicInteger WRONG = new AtomicInteger();
	
	private final Session _session;
	private final Player _hero;
	private final long _started = System.currentTimeMillis();
	private final long _exp;
	private final long _adena;
	private final int _classId;
	private final int _clanId;
	/** Вещи не стопкой: у каждой свой номер и заточка. */
	private final Map<Integer, Integer> _own = new HashMap<>();
	private final String _auto;
	private long _least = Long.MAX_VALUE;
	private double _farthest;
	private int _phantomTicks;
	private String _last = "";
	/** Квест, который он «взял сам»; {@code null} — проверка без квеста. */
	private String _quest;
	/** Остальные начатые квесты хозяина. */
	private java.util.Set<String> _journal = java.util.Set.of();
	private String _place = "";
	private String _taken;
	private long _takenAt;
	private boolean _intact = true;
	
	private PhantomPilotTest(Session session)
	{
		_session = session;
		_hero = session.hero;
		_exp = _hero.getExp();
		_adena = _hero.getAdena();
		_classId = _hero.getPlayerClass().getId();
		_clanId = _hero.getClanId();
		for (Item item : _hero.getInventory().getItems())
		{
			if (!item.isStackable())
			{
				_own.put(item.getObjectId(), item.getEnchantLevel());
			}
		}
		_auto = auto(_hero);
	}
	
	static void start(String test)
	{
		final boolean quest = test.toUpperCase().startsWith("PILOTQUEST");
		final int split = test.indexOf(':');
		final String[] names = split < 0 ? new String[]
		{
			null
		} : test.substring(split + 1).trim().split("\\+");
		LEFT.set(names.length);
		WRONG.set(0);
		for (String name : names)
		{
			ThreadPool.execute(() -> start0(name, quest));
		}
	}
	
	private static void start0(String name, boolean quest)
	{
		try
		{
			final Session session = PhantomAlts.selfTest(name, GLUDIO);
			if (session == null)
			{
				LOGGER.warning("SelfTest PILOT: WRONG, no hero " + name + ".");
				over(1);
				return;
			}
			final PhantomPilotTest run = new PhantomPilotTest(session);
			if (quest)
			{
				session.lock.lock();
				try
				{
					// Журнал ещё в базе: взять квест вслепую — затереть «сдан» и потерять остальные из виду.
					run._quest = PhantomQuestStates.broken(session.hero) ? null : PhantomRealQuests.ownerTakes(session.hero);
				}
				finally
				{
					session.lock.unlock();
				}
				if (run._quest == null)
				{
					LOGGER.warning("SelfTest PILOT: WRONG, " + session.hero.getName() + " has no fresh quest to take, or his journal is not loaded.");
					PhantomAlts.close(session, null);
					over(1);
					return;
				}
				run._journal = journal(session.hero, run._quest);
				run._place = PhantomRealQuests.place(session.hero, run._quest);
				LOGGER.info("SelfTest PILOT: " + session.hero.getName() + " took " + run._quest + " as the owner, " + run._place + ".");
			}
			LOGGER.info("SelfTest PILOT: " + run._hero.getName() + " (" + run._hero.getLevel() + ", " + run._hero.getPlayerClass() + ") stands in Gludio, " + run._adena + " adena, own items " + run._own.size() + ", clan " + run._clanId + ".");
			ThreadPool.schedule(run::step, STEP);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "SelfTest PILOT: WRONG, could not start " + name + ".", e);
			over(1);
		}
	}
	
	private static void over(int wrong)
	{
		WRONG.addAndGet(wrong);
		if (LEFT.decrementAndGet() == 0)
		{
			LOGGER.info("SelfTest PILOT: " + (WRONG.get() == 0 ? "OK" : "WRONG " + WRONG.get()) + ". SelfTest PILOT: done");
		}
	}
	
	private static String auto(Player hero)
	{
		return hero.getAutoUseSettings().getAutoSkills() + "|" + hero.getAutoUseSettings().getAutoActions() + "|" + hero.getAutoUseSettings().getAutoBuffs() + "|" + hero.getAutoUseSettings().getAutoPotionItem() + "|" + hero.getAutoPlaySettings().isShortRange() + "|" + hero.getAutoPlaySettings().getNextTargetMode() + "|" + hero.getAutoSoulShot() + "|" + hero.getDietMode() + "|" + hero.isOfflinePlay();
	}
	
	private void step()
	{
		try
		{
			final PhantomTemplate template = PhantomGuests.template(_hero.getName().toLowerCase());
			if (template != null)
			{
				_phantomTicks++;
			}
			_least = Math.min(_least, _hero.getAdena());
			_farthest = Math.max(_farthest, _hero.calculateDistance2D(GLUDIO));
			final String doing = template == null ? "без мозга пешки" : PhantomHunterManager.getInstance().stateForBrain(template);
			if (!doing.equals(_last))
			{
				_last = doing;
				LOGGER.info("SelfTest PILOT: " + _hero.getName() + ", " + ((System.currentTimeMillis() - _started) / 1000) + " s, " + _hero.getLevel() + ", exp +" + (_hero.getExp() - _exp) + ", " + (int) _hero.calculateDistance2D(GLUDIO) + " from Gludio: " + doing);
			}
			quest();
			if (((System.currentTimeMillis() - _started) < (MINUTES * 60000L)) && ((_quest == null) || !finished()))
			{
				ThreadPool.schedule(this::step, STEP);
				return;
			}
			finish();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "SelfTest PILOT: WRONG, step of " + _hero.getName() + " failed.", e);
			over(1);
		}
	}
	
	private static java.util.Set<String> journal(Player hero, String but)
	{
		return hero.getAllActiveQuests().stream().map(quest -> quest.getName()).filter(name -> !name.equals(but)).collect(java.util.stream.Collectors.toSet());
	}

	private boolean finished()
	{
		return (_hero.getQuestState(_quest) != null) && _hero.getQuestState(_quest).isCompleted();
	}

	/** Квест сдвинулся первый раз — хозяин забирает героя на полминуты: потом ИИ возьмёт его снова сам. */
	private void quest()
	{
		if (_quest == null)
		{
			return;
		}
		final String place = PhantomRealQuests.place(_hero, _quest);
		if ((_taken == null) && !place.equals(_place))
		{
			_session.lock.lock();
			try
			{
				_taken = PhantomRealQuests.place(_hero, _quest);
				_takenAt = System.currentTimeMillis();
				PhantomAltsDriver.release(_session);
			}
			finally
			{
				_session.lock.unlock();
			}
			LOGGER.info("SelfTest PILOT: " + _hero.getName() + " is taken back on the way, " + _taken + ".");
		}
		else if ((_taken != null) && ((System.currentTimeMillis() - _takenAt) < 30000))
		{
			_intact &= place.equals(_taken);
		}
	}

	private int _wrong;
	
	private void check(String what, boolean good, Object value)
	{
		_wrong += good ? 0 : 1;
		LOGGER.info("SelfTest PILOT: " + _hero.getName() + ", " + (good ? "OK " : "WRONG ") + what + ": " + value);
	}
	
	private void finish()
	{
		check("the pawn brain leads him", _phantomTicks > 0, _phantomTicks);
		if (_quest != null)
		{
			check("the owner's quest is done", finished(), PhantomRealQuests.place(_hero, _quest));
			check("taken back on the way with the quest intact", (_taken != null) && _intact, _taken);
			// Другой начатый ИИ вправе и довести, а пропасть из журнала не может ни один.
			final java.util.List<String> gone = _journal.stream().filter(name -> !_hero.hasQuestState(name) || _hero.getQuestState(name).isCreated()).toList();
			check("the rest of the journal is untouched", gone.isEmpty(), "gone " + gone + " of " + _journal.size());
			check("no pawn marks on him", !PhantomRealQuests.marked(_hero), "");
			final java.util.List<String> report = PhantomRealQuests.report(_hero, _session.lock);
			check("the owner gets a report", !report.isEmpty(), report);
		}
		else
		{
			check("left the town", _farthest > 3000, (int) _farthest);
		}
		// Без гроша он сперва пешком зарабатывает на билет: мобы там серые, опыта не дают.
		check("gained experience or money", (_hero.getExp() > _exp) || (_hero.getAdena() > _adena), (_hero.getExp() - _exp) + " exp, " + (_hero.getAdena() - _adena) + " adena");
		final long floor = _adena - ((_adena / 100) * org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_PILOT_SPEND);
		check("the purse stays above the floor " + floor, _least >= floor, _least);
		int lost = 0;
		for (Map.Entry<Integer, Integer> own : _own.entrySet())
		{
			final Item item = _hero.getInventory().getItemByObjectId(own.getKey());
			lost += (item == null) || (item.getEnchantLevel() != own.getValue()) ? 1 : 0;
		}
		check("own items are intact", lost == 0, "lost " + lost + " of " + _own.size());
		check("profession and clan are the same", (_hero.getPlayerClass().getId() == _classId) && (_hero.getClanId() == _clanId), _hero.getPlayerClass() + ", clan " + _hero.getClanId());
		check("his clan is not a pawn clan", (_hero.getClan() == null) || !PhantomHunterClans.isHunterClan(_hero.getClan()), "");
		check("not in the common hunter lists", !PhantomHunterManager.getInstance().isHunter(_hero), "");
		check("deaths cost nothing", _hero.getExp() >= _exp, _session.deaths + " deaths");
		_session.lock.lock();
		try
		{
			PhantomAltsDriver.release(_session);
			check("the owner's settings are back", auto(_hero).equals(_auto), auto(_hero));
			check("no longer a pawn", !PhantomManager.getInstance().isPhantom(_hero) && !_hero.isAutoPlaying(), "");
		}
		finally
		{
			_session.lock.unlock();
		}
		check("saved and left the world", PhantomAlts.close(_session, null), "");
		over(_wrong);
	}
}
