// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomTemplate.Role;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.FortSiege;

/**
 * Самопроверка {@code HuntersSelfTest = FORT} (раздел 4.245): клан пешек берёт малый форт без хозяина. Бойцы — свободные напарники, их поднимают до {@value #LEVEL}-го только на этот бой,
 * а на копии базы войско добирают до {@value #TEAM} охотниками — эти меняются насовсем. Запись настоящая, у торговца, час ожидания ускорен, стража полная. Считает урон по командирам, время на каждого, погибших и цену одного тика; потом форт снова ничей,
 * клан распущен, напарники ушли.
 */
class PhantomFortTest
{
	static final Logger LOGGER = Logger.getLogger(PhantomFortTest.class.getName());
	static final int LEVEL = 78;
	/** Пять полных пачек; напарников меньше — идут, сколько есть. */
	private static final int TEAM = PhantomFortTactics.MOST;
	/** Хватило бы стольких: так было в первом штурме. */
	private static final int SMALLER = 27;
	static final int FEWEST = 9;
	/** Тик охотника. */
	static final long STEP = 2000;
	private static final long GATHER = 150000;
	/** Бой начинаем раньше объявленного часа на столько: пачки к этому времени уже собраны. */
	private static final long EARLY = 30000;
	/** Бой идёт час, флаг ставят и в последние минуты. */
	private static final long WINDOW = 3700000;
	static final long REPORT = 60000;
	private static final long RECRUIT = 180000;
	static final long MONEY = 2000000;
	/** Самоцветы C на один лагерь: умение 247. */
	static final int GEMSTONE_C = 2131;
	static final int CAMP_PRICE = 300;

	final String _tag;
	final PhantomFort _forts = PhantomFort.getInstance();
	final Map<Player, PhantomTemplate> _team = new HashMap<>();
	/** Охотники среди них: их ведёт свой тик, и они остаются в мире. */
	final Set<Player> _recruits = new HashSet<>();
	/** Сколько адены было до проверки. */
	final Map<Player, Long> _purse = new HashMap<>();
	final List<String> _wrong = new ArrayList<>();
	final AtomicLong _nanos = new AtomicLong();
	final AtomicLong _ticks = new AtomicLong();
	int _ok;

	PhantomFortTest(String tag)
	{
		_tag = "SelfTest " + tag + ": ";
	}

	static void start()
	{
		ThreadPool.execute(() -> new PhantomFortTest("FORT").run());
	}

	void note(boolean ok, String what)
	{
		_ok += ok ? 1 : 0;
		if (!ok)
		{
			_wrong.add(what);
		}
		LOGGER.info(_tag + (ok ? "ok: " : "WRONG: ") + what + ".");
	}

	/** Все, кого проверка считает своими: флаг может быть у любого из них. */
	List<Player> people()
	{
		return List.copyOf(_team.keySet());
	}

	/** Дольше бой не ждут. */
	long window()
	{
		return WINDOW;
	}

	/** Раз в секунду, пока идёт бой. */
	void second(PhantomFort.Battle battle, long now)
	{
	}

	static Npc freeMerchant()
	{
		return FortManager.getInstance().getForts().stream().filter(one -> (one.getFortType() == 0) && (one.getOwnerClan() == null) && !one.getSiege().isInProgress() && one.getSiege().getAttackerClans().isEmpty()).map(PhantomFort::merchant).filter(java.util.Objects::nonNull).findFirst().orElse(null);
	}

	void run()
	{
		final boolean was = PhantomHuntersConfig.HUNTER_FORTS;
		Fort fort = null;
		Clan clan = null;
		ScheduledFuture<?> driver = null;
		boolean taken = false;
		try
		{
			_forts._test = true;
			PhantomHuntersConfig.HUNTER_FORTS = true;
			final Npc merchant = freeMerchant();
			fort = merchant == null ? null : merchant.getFort();
			if (fort == null)
			{
				_wrong.add("no free small fortress with a merchant");
				return;
			}
			crew(merchant.getLocation());
			final Player leader = _team.entrySet().stream().filter(one -> !_recruits.contains(one.getKey()) && ((one.getValue().getRole() == Role.TANK) || (one.getValue().getRole() == Role.DAMAGE))).map(Map.Entry::getKey).findFirst().orElse(null);
			if ((leader == null) || (_team.size() < FEWEST))
			{
				_wrong.add("needs " + FEWEST + " free fighters, found " + _team.size());
				return;
			}
			clan = ClanTable.getInstance().createClan(leader, name());
			if (clan == null)
			{
				_wrong.add(leader.getName() + " could not create a clan");
				return;
			}
			clan.changeLevel(5);
			for (Player player : _team.keySet())
			{
				if (player != leader)
				{
					PhantomCompat.joinClan(leader, player, 0);
				}
			}
			LOGGER.info(_tag + "clan " + clan.getName() + " of " + clan.getMembersCount() + ", level " + LEVEL + ", leader " + leader.getName() + ", fortress " + fort.getName() + ", key was " + was + ".");

			money();
			PhantomCompat.addItem(leader, ItemProcessType.REWARD, GEMSTONE_C, CAMP_PRICE, null);
			final long purse = leader.getAdena();
			final FortSiege siege = fort.getSiege();
			note(PhantomFort.ask(merchant, leader, fort), "registered at the merchant");
			note((purse - leader.getAdena()) == PhantomFortModel.FEE, "the leader paid " + (purse - leader.getAdena()));
			if (!siege.checkIsAttacker(clan))
			{
				return;
			}
			// Час ожидания: для сбора важна только дата, а сам бой начинается ниже.
			siege.getSiegeDate().setTimeInMillis(System.currentTimeMillis() + GATHER + EARLY);
			driver = ThreadPool.scheduleAtFixedRate(this::drive, STEP, STEP);
			Thread.sleep(GATHER);
			final PhantomFort.Battle battle = _forts.battle(fort);
			note((battle != null) && (battle.rally != null), "the way in is known");
			if ((battle == null) || (battle.rally == null))
			{
				return;
			}
			gathered(battle);

			siege.startSiege();
			note(siege.isInProgress(), "the battle is on, guards " + siege.getSiegeGuardManager().getSiegeGuardSpawn().values().stream().mapToInt(List::size).sum());
			taken = fight(fort, clan, battle);
			LOGGER.info(_tag + "tick of one fighter: " + ((_nanos.get() / Math.max(1, _ticks.get())) / 1000) + " us on average, " + _ticks.get() + " ticks.");
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, _tag + "failed.", e);
		}
		finally
		{
			clean(fort, clan, driver, was);
			LOGGER.info(_tag + "done, " + _ok + " ok, " + _wrong.size() + " wrong, the fortress was " + (taken ? "taken" : "NOT taken") + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	/** На дорогу из города после смерти, а главе и на взнос. */
	void money()
	{
		for (Player player : _team.keySet())
		{
			_purse.put(player, player.getAdena());
			PhantomCompat.addAdena(player, ItemProcessType.REWARD, MONEY, player, false);
		}
	}

	/** Кто не дошёл до точки сбора — поимённо. */
	void gathered(PhantomFort.Battle battle)
	{
		final Location rally = battle.rally;
		final List<String> late = _team.entrySet().stream().filter(one -> one.getKey().calculateDistance2D(rally) > 400).map(one -> one.getKey().getName() + " (" + one.getValue().getRole() + ", " + (int) one.getKey().calculateDistance2D(rally) + " away, " + (one.getKey().isSitting() ? "sits" : one.getKey().isMoving() ? "runs" : one.getKey().isCastingNow() ? "casts" : "stands") + ")").toList();
		note(late.isEmpty(), "everybody is at the rally point " + rally + (late.isEmpty() ? "" : ", but for " + late));
		note(_team.keySet().stream().filter(Player::isInParty).count() >= (_team.size() - 2), "packs: " + battle.parties.stream().map(party -> party.getMemberCount()).toList());
	}

	boolean fight(Fort fort, Clan clan, PhantomFort.Battle battle) throws InterruptedException
	{
		final long started = System.currentTimeMillis();
		final Map<Integer, Double> health = new HashMap<>();
		double dealt = 0;
		double before = 0;
		double strikers = 0;
		long striking = 0;
		long road = 0;
		double whole = 0;
		long reported = started;
		boolean flagged = false;
		boolean camped = false;
		while (fort.getSiege().isInProgress() && ((System.currentTimeMillis() - started) < window()))
		{
			Thread.sleep(1000);
			double hit = 0;
			double all = 0;
			for (Spawn spawn : fort.getSiege().getCommanders())
			{
				final Npc npc = spawn.getLastSpawn();
				if (npc != null)
				{
					final double now = npc.isDead() ? 0 : npc.getCurrentHp();
					hit += Math.max(0, health.getOrDefault(npc.getObjectId(), (double) npc.getMaxHp()) - now);
					all += npc.getMaxHp();
					health.put(npc.getObjectId(), now);
				}
			}
			dealt += hit;
			whole = Math.max(whole, all);
			final long out = battle.hosts.values().stream().flatMap(host -> host.men().stream()).filter(man -> man.alive() && man.out()).count();
			if (hit > 0)
			{
				striking++;
				strikers += out;
			}
			else if ((out > 0) && !PhantomFort.commanders(battle).isEmpty())
			{
				road++;
			}
			final long now = System.currentTimeMillis();
			second(battle, now);
			camped |= (fort.getSiege().getAttackerClan(clan) != null) && (fort.getSiege().getAttackerClan(clan).getNumFlags() > 0);
			for (Player player : people())
			{
				flagged |= player.isCombatFlagEquipped();
				if (player.isCombatFlagEquipped() && !player.isClanLeader())
				{
					note(false, player.getName() + " holds the flag and is not the leader");
				}
			}
			if ((now - reported) >= REPORT)
			{
				final int guards = (int) fort.getSiege().getSiegeGuardManager().getSiegeGuardSpawn().values().stream().flatMap(List::stream).filter(spawn -> (spawn.getLastSpawn() != null) && !spawn.getLastSpawn().isDead()).count();
				LOGGER.info(_tag + "after " + ((now - started) / 1000) + " s: " + _forts.state(battle) + ", guards alive " + guards + ", damage to the commanders " + (long) dealt + " (" + (long) ((dealt - before) / ((now - reported) / 1000.0)) + " per second).");
				reported = now;
				before = dealt;
			}
		}
		// Захват Mobius доводит в своём потоке.
		Thread.sleep(5000);
		final boolean taken = fort.getOwnerClan() == clan;
		note(camped, "the leader set up the camp");
		LOGGER.info(_tag + (taken ? "TAKEN" : "NOT taken") + " after " + ((System.currentTimeMillis() - started) / 1000) + " s, commanders fell at " + battle.fallen.stream().map(at -> at / 1000).toList() + " s, deaths " + battle.deaths.values().stream().mapToInt(Integer::intValue).sum() + " in " + battle.deaths.size() + " fighters, rose " + PhantomFort.rises(battle) + ", damage to the commanders " + (long) dealt + ", the flag was " + (flagged ? "" : "never ") + "in hands.");
		final double each = strikers == 0 ? 0 : dealt / strikers;
		final PhantomFortTactics.Need need = PhantomFortTactics.need(SMALLER, each, whole, road);
		LOGGER.info(_tag + "one fighter deals " + (long) each + " per second, the commanders were hit for " + striking + " s, roads and guards took " + road + " s; " + SMALLER + " fighters would need " + need.all() + " s for all the commanders and " + need.last() + " s to finish them off: " + (need.enough() ? "enough" : "NOT enough") + ".");
		return taken;
	}

	/** Тик пешки ведёт менеджер охотников, а напарники ему не подчиняются. */
	void drive()
	{
		for (Map.Entry<Player, PhantomTemplate> one : _team.entrySet())
		{
			if (_recruits.contains(one.getKey()))
			{
				continue;
			}
			try
			{
				final long since = System.nanoTime();
				_forts.drive(one.getKey(), one.getValue(), System.currentTimeMillis());
				_nanos.addAndGet(System.nanoTime() - since);
				_ticks.incrementAndGet();
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, _tag + one.getKey().getName() + " tick failed.", e);
			}
		}
	}

	void crew(Location at)
	{
		final Map<Role, Integer> wanted = Map.of(Role.HEALER, 6, Role.BUFFER, 5, Role.TANK, 3, Role.DAMAGE, TEAM);
		companions(at, wanted);
		if (copy(DatabaseConfig.DATABASE_URL))
		{
			recruit();
		}
		else
		{
			LOGGER.info(_tag + "not a copy of the base: hunters are left alone.");
		}
		// Добрать больше некого — идут и лишние саппорты.
		companions(at, Map.of(Role.HEALER, TEAM, Role.BUFFER, TEAM, Role.TANK, TEAM, Role.DAMAGE, TEAM));
		LOGGER.info(_tag + "team " + _team.size() + " of " + TEAM + " " + arms() + ", hunters among them " + _recruits.size() + ".");
	}

	private void companions(Location at, Map<Role, Integer> wanted)
	{
		for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
		{
			final long same = _team.values().stream().filter(one -> one.getRole() == template.getRole()).count();
			if ((_team.size() >= TEAM) || (same >= wanted.get(template.getRole())) || (template.getProfession() != null) || template.isReaper() || PhantomSecondWindow.isWindow(template.getName()) || (World.getPlayer(template.getName()) != null))
			{
				continue;
			}
			final Player player = PhantomManager.getInstance().spawn(template, at, LEVEL);
			if (player == null)
			{
				continue;
			}
			if (player.getClan() != null)
			{
				// Напарник чьего-то клана: его не трогать.
				PhantomManager.getInstance().despawn(template);
				continue;
			}
			_team.put(player, template);
		}
	}

	/** Копия базы: у неё к имени основной что-то приписано ({@code l2jmobiush5_save4}). На основной охотников не поднимают и не переодевают: это насовсем. */
	static boolean copy(String url)
	{
		return url.replaceFirst("\\?.*", "").matches(".*/l2jmobiush5_\\w+");
	}

	private Map<PhantomFortTactics.Arm, Integer> arms()
	{
		final Map<PhantomFortTactics.Arm, Integer> arms = new TreeMap<>();
		_team.keySet().forEach(player -> arms.merge(PhantomFortHost.arm(player), 1, Integer::sum));
		return arms;
	}

	/** Добирает войско охотниками, которые сейчас в мире и ничем не заняты: до {@value #LEVEL}-го и в вещи этого уровня. Ведёт их потом их собственный тик. */
	private void recruit()
	{
		final long until = System.currentTimeMillis() + RECRUIT;
		while ((_team.size() < TEAM) && (System.currentTimeMillis() < until))
		{
			final Map<PhantomFortTactics.Arm, Integer> lacks = PhantomFortTactics.lacks(arms(), TEAM);
			for (Player player : PhantomHunterManager.getInstance().inWorld())
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
				if ((template == null) || (player.getClan() != null) || player.isDead() || PhantomOutcast.child(template) || PhantomManager.getInstance().isSecret(player) || (PhantomPartyRoster.kindOf(player) == PhantomPartyPlan.Kind.DWARF) || !PhantomHunterManager.getInstance().sortieFree(player, System.currentTimeMillis()))
				{
					continue;
				}
				final PhantomFortTactics.Arm arm = PhantomFortHost.arm(player);
				if (lacks.getOrDefault(arm, 0) <= 0)
				{
					continue;
				}
				lacks.merge(arm, -1, Integer::sum);
				PhantomOutfit.build(player, template, LEVEL);
				PhantomSummoner.giveCrystals(player);
				PhantomHunterOutfit.setupCompanionCombat(player);
				player.setClanJoinExpiryTime(0);
				_team.put(player, template);
				_recruits.add(player);
			}
			if (_team.size() < TEAM)
			{
				// Мир ещё собирается: охотники входят по одному.
				try
				{
					Thread.sleep(5000);
				}
				catch (InterruptedException e)
				{
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
	}

	static String name()
	{
		String name = "L2HubFortTest";
		for (int i = 2; ClanTable.getInstance().getClanByName(name) != null; i++)
		{
			name = "L2HubFortTest" + i;
		}
		return name;
	}

	/** Вернуть всё как было, на чём бы проверка ни остановилась. */
	private void clean(Fort fort, Clan clan, ScheduledFuture<?> driver, boolean was)
	{
		if (fort != null)
		{
			release(fort, clan);
		}
		if (driver != null)
		{
			driver.cancel(false);
		}
		PhantomHuntersConfig.HUNTER_FORTS = was;
		_forts._test = false;
		if (clan != null)
		{
			ClanTable.getInstance().destroyClan(clan.getId());
		}
		dismiss();
	}

	/** Бой закрыт, форт снова ничей, торговец на месте. */
	void release(Fort fort, Clan clan)
	{
		try
		{
			final FortSiege siege = fort.getSiege();
			if (siege.isInProgress())
			{
				siege.endSiege();
			}
			else if ((clan != null) && siege.checkIsAttacker(clan))
			{
				siege.clearSiegeClan();
			}
			if ((clan != null) && (fort.getOwnerClan() == clan))
			{
				fort.removeOwner(true);
			}
			// Бой кончился: пусть снимет с бойцов флаг и вернёт оружие сам модуль, это тоже проверяется.
			Thread.sleep(25000);
			if (!_team.isEmpty())
			{
				note(people().stream().noneMatch(player -> player.isCombatFlagEquipped() || (player.getInventory().getItemByItemId(9819) != null)), "nobody keeps the flag");
				note(_team.keySet().stream().allMatch(player -> player.isDead() || (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) != null)), "everybody has the weapon back");
			}
			note(_forts.battle(fort) == null, "the battle is closed");
			fort.getSiegeDate().setTimeInMillis(0);
			fort.spawnSuspiciousMerchant();
			note(fort.getOwnerClan() == null, "the fortress is nobody's again");
		}
		catch (Exception e)
		{
			_wrong.add("cleaning: " + e);
			LOGGER.log(Level.WARNING, _tag + "cleaning failed.", e);
		}
	}

	/** Напарники уходят такими, какими пришли. */
	void dismiss()
	{
		for (Map.Entry<Player, PhantomTemplate> one : _team.entrySet())
		{
			final long extra = one.getKey().getAdena() - _purse.getOrDefault(one.getKey(), Long.MAX_VALUE);
			if (extra > 0)
			{
				PhantomCompat.reduceAdena(one.getKey(), ItemProcessType.DESTROY, extra, one.getKey(), false);
			}
			one.getKey().setClanJoinExpiryTime(0);
			one.getKey().setClanCreateExpiryTime(0);
			if (!_recruits.contains(one.getKey()))
			{
				PhantomManager.getInstance().despawn(one.getValue());
			}
		}
	}
}
