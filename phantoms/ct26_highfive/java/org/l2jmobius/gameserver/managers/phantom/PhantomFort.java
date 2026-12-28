// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.actor.instance.Defender;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.actor.instance.FortCommander;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.geodata.Cell;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.FortSiegeManager;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.managers.TerritoryWarManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomEvents.Drive;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Foe;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.No;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Rise;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Side;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Stage;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Target;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.View;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortPath.Ground;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortPath.Shut;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortPath.Spot;
import org.l2jmobius.gameserver.managers.phantom.PhantomFortTactics.Word;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.CombatFlag;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.FortSiege;
import org.l2jmobius.gameserver.mechanics.siege.FortObjectives;
import org.l2jmobius.gameserver.mechanics.siege.FortObjectives.Duty;
import org.l2jmobius.gameserver.mechanics.siege.FortSpawnHolder;
import org.l2jmobius.gameserver.mechanics.siege.Siege;
import org.l2jmobius.gameserver.mechanics.siege.SiegeClan;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * L2Hub: осады фортов (ключи {@code HunterForts} и {@code HunterFortsPlayerOwned}, docs/PHANTOMS.md, раздел 4.245; замысел — docs/FORTS.md). Осада настоящая: запись, таймеры, стражу, командиров, флаги и
 * смену владельца ведёт Mobius. Решения — {@link PhantomFortModel}, дороги внутри форта — {@link PhantomFortPath}, предупреждение и уход из пати живого — общие с замками, {@link PhantomSiege}.
 * <ul>
 * <li>Записался живой клан или форт у клана с пешками: соклановцы-пешки собираются снаружи (защитники — у себя), ломают ворота по дороге, всей толпой валят командиров, прикрывают главу с флагом.
 * Защитники стоят у казарм и у флагштока и первым делом бьют чужого главу с флагом. Живого никто не ведёт.</li>
 * <li>Клан пешек собирается сам: глава едет к торговцу и записывает клан тем же событием, что и живой, со всеми проверками скрипта. Взнос — из его кошелька.</li>
 * <li>Боевой флаг живёт только в бою: {@link #disarm} раз в {@value #TICK} мс и каждый тик пешки снимают его при любом выходе.</li>
 * </ul>
 */
public final class PhantomFort
{
	private static final Logger LOGGER = Logger.getLogger(PhantomFort.class.getName());

	private static final int TICK = 10000;
	/** После старта мир ещё собирается: сами на форты не идут. */
	private static final long WARM_UP = 900000;
	/** Никто не пошёл — снова думают не раньше. */
	private static final long LOOK = 600000;
	/** Глава не добрался до торговца за столько — поход не состоялся. */
	private static final long TRIP = 600000;
	/** До осады замка меньше — на форт не идут: бой кончается через два часа после записи. */
	private static final long CASTLE_GAP = 9000000;
	/** Столько до боя: хозяин форта, живой, вышел из игры — кланы пешек снимают запись. Раньше рано: он ещё вернётся. */
	private static final long WITHDRAW = 120000;
	private static final int FLAG = 9819;
	private static final int FLAG_DISPLAY = 3318;
	/** Подозрительные торговцы (FortressSiegeManager). */
	private static final Set<Integer> MERCHANTS = Set.of(35659, 35690, 35728, 35759, 35797, 35828, 35859, 35897, 35928, 35966, 36004, 36035, 36073, 36111, 36142, 36173, 36211, 36249, 36287, 36318, 36356);

	private static final String NEXT_VARIABLE = "L2HubFortNext";
	private static final String LAST_VARIABLE = "L2HubFortLast_";
	/** Что было в руках до флага: переживает падение сервера. */
	private static final String ARMS_VARIABLE = "L2HubFortArms";

	/** Дальше этого от форта ногами не идут. */
	private static final int FAR = 4500;
	private static final int RADIUS = 9000;
	/** Точка сбора — не ближе стольких от границы боя: кто внутри неё, того начало осады отправит в город. */
	private static final int OUTSIDE = 250;
	/** Выломать створку — как пройти столько. */
	private static final int GATE_TOLL = 600;
	private static final int GATE_RANGE = 250;
	/** Дорогу смотрят на столько вперёд. */
	private static final int LEG = 800;
	/** Вся дорога целиком. */
	private static final int WHOLE = 20000;
	/** К командиру подходят на это расстояние, дальше ведёт атака ИИ. */
	private static final int STRIKE = 450;
	/** Ближе к флагштоку глава с флагом уже никого не ждёт. */
	private static final int BACK = 400;
	/** Маг и лучник бьют отсюда, лекарь отсюда лечит. */
	private static final int SHOOT = 800;
	private static final int AGGRESSION = 28;
	private static final int AURA_OF_HATE = 18;
	private static final int AURA_RANGE = 200;
	private static final int TAUNT_RANGE = 700;
	private static final long SUPPLY = 20000;
	/** Живого главу лечат ниже стольких процентов. */
	private static final int NURSE = 75;
	/** Пачки собирают, когда до боя осталось столько: к этому часу пришли все, и лекари делятся поровну. */
	private static final long ENLIST = 90000;
	private static final int POST = 250;
	private static final int PICK_UP = 60;
	/** Дальность умения — 85. */
	private static final int PLANT = 75;
	private static final int CAMP = 247;
	/** Умения подняться ждут от того, кто не дальше. */
	private static final int RAISER = 1500;
	/** Гейткиперы ещё не прочитаны: обычная дорога от телепорта до форта. */
	private static final int APPROACH = 12000;
	private static final long STUCK = 15000;
	private static final int HEALER_MIN_MP = 30;
	private static final long REPORT = 60000;
	private static final long SAY_GAP = 60000;

	private static final Ground GROUND = new Ground()
	{
		private final int _x = GeoEngine.getGeoX(0);
		private final int _y = GeoEngine.getGeoY(0);

		@Override
		public int floor(int x, int y, int z)
		{
			return GeoEngine.getInstance().getNearestZ(x + _x, y + _y, z);
		}

		@Override
		public boolean step(int x, int y, int z, int toX, int toY)
		{
			final int way = (toX > x ? Cell.NSWE_EAST : toX < x ? Cell.NSWE_WEST : 0) | (toY > y ? Cell.NSWE_SOUTH : toY < y ? Cell.NSWE_NORTH : 0);
			return GeoEngine.getInstance().checkNearestNswe(x + _x, y + _y, z, way) && GeoEngine.getInstance().checkNearestNsweAntiCornerCut(x + _x, y + _y, z, way);
		}
	};

	/** Дороги форта: к флагштоку, к залу с флагами и к каждому командиру. */
	record Roads(Spot rally, PhantomFortPath pole, PhantomFortPath flags, Map<Integer, PhantomFortPath> commanders, Map<Door, Shut> doors)
	{
	}

	static final class Battle extends PhantomSiege.Field
	{
		final Fort fort;
		final FortSiege place;
		final int firstOwner;
		volatile Roads roads;
		final Map<Integer, Integer> sentries = new ConcurrentHashMap<>();
		final Set<Player> raiders = new HashSet<>();
		Party wing;
		volatile boolean scouting;
		List<Shut> blocked;
		volatile PhantomFortPath toCaptain;
		volatile PhantomFortPath toFort;
		volatile Stage stage = Stage.NOTICE;
		boolean told;
		/** Кланы пешек сняли запись: хозяина нет в игре. */
		volatile boolean withdrawn;
		volatile long started;
		long reportAt;
		int commanders;
		volatile int focus;
		/** Пати, которые собраны на этот бой. */
		final Set<Party> parties = ConcurrentHashMap.newKeySet();
		/** Нападающие: клан → его войско. */
		final Map<Integer, PhantomFortHost> hosts = new ConcurrentHashMap<>();
		final Map<Integer, Integer> deaths = new ConcurrentHashMap<>();
		/** Кто сколько раз где встал. */
		final Map<Rise, Integer> rises = new ConcurrentHashMap<>();
		/** От ближнего телепорта до точки сбора. */
		volatile double approach = APPROACH;
		/** Через сколько после начала пал каждый командир, мс. */
		final List<Long> fallen = Collections.synchronizedList(new ArrayList<>());

		Battle(Fort fort)
		{
			super(fort.getName(), fort.getSiege(), null);
			this.fort = fort;
			place = fort.getSiege();
			firstOwner = ownerId(fort);
		}
	}

	private static final class Trip
	{
		final Clan clan;
		final Player leader;
		final Fort fort;
		final Npc merchant;
		final long until;
		volatile boolean asked;

		Trip(Clan clan, Player leader, Fort fort, Npc merchant, long until)
		{
			this.clan = clan;
			this.leader = leader;
			this.fort = fort;
			this.merchant = merchant;
			this.until = until;
		}
	}

	/** Боец и что он сейчас делает. */
	static final class Soldier
	{
		final PhantomSiege.Fighter fighter = new PhantomSiege.Fighter();
		Spot post;
		int x;
		int y;
		Spot leg;
		/** Ворота, к которым идёт, и место у створки. */
		Door gate;
		Spot side;
		/** Чем занят: для лога, когда войско встало. */
		volatile String why = "";
		boolean poor;
		/** Вышел с волной; иначе собирается у лагеря. */
		volatile boolean out;
		boolean away;
		boolean retreating;
		/** Вокруг какой точки его место. */
		Location around;
		long suppliedAt;
		/** Дорогу сюда уже оплатил. */
		boolean paid;
		/** Встал в городе: раньше этого у форта ему не быть. */
		long backAt;
		/** Пати, в которую его поставил этот бой. */
		Party party;
		long marchedAt;
		/** Когда писал в лог о неудаче: пробует он каждый тик. */
		long failedAt;
	}

	private final Map<Integer, Battle> _battles = new ConcurrentHashMap<>();
	private final Map<Integer, Soldier> _soldiers = new ConcurrentHashMap<>();
	/** Кто держал флаг и ещё не взял своё оружие назад. */
	private final Set<Integer> _flagged = ConcurrentHashMap.newKeySet();
	/** Кого клан ждёт на бой: в этот час они играют, даже если по суткам уже спали бы. */
	private volatile Set<String> _called = Set.of();
	private volatile Trip _trip;
	private long _nextLook = System.currentTimeMillis() + WARM_UP;
	/** Самопроверка: сами кланы никуда не ходят. */
	volatile boolean _test;

	private PhantomFort()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_FORTS;
	}

	void start()
	{
		ThreadPool.scheduleAtFixedRate(this::tick, TICK, TICK);
	}

	/** Идёт бой или сбор на него. */
	boolean active()
	{
		return !_battles.isEmpty();
	}

	private static int ownerId(Fort fort)
	{
		return fort.getOwnerClan() == null ? 0 : fort.getOwnerClan().getId();
	}

	// ---------- Ход ----------

	private void tick()
	{
		try
		{
			final long now = System.currentTimeMillis();
			if (enabled())
			{
				final Set<String> called = new HashSet<>();
				for (Fort fort : FortManager.getInstance().getForts())
				{
					watch(fort, now);
					if (!fort.getSiege().getAttackerClans().isEmpty())
					{
						sides(fort.getSiege()).forEach(clan -> clan.getMembers().stream().filter(member -> member.getLevel() >= PhantomFortModel.WARRIOR).forEach(member -> called.add(member.getName())));
					}
				}
				_called = called;
				forgetTrip(now);
				if (!_test)
				{
					campaign(now);
				}
			}
			else
			{
				_trip = null;
				_called = Set.of();
				for (Battle battle : List.copyOf(_battles.values()))
				{
					finish(battle, now);
				}
			}
			disarm();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + e, e);
		}
	}

	/** Поездку ведёт тик самого главы. Он вышел из игры, а вернётся уже другим {@link Player} — поездку закрывает ход мира, иначе походов больше не будет. */
	private void forgetTrip(long now)
	{
		final Trip trip = _trip;
		if ((trip != null) && !trip.asked && ((now > (trip.until + TICK)) || (World.getPlayer(trip.leader.getObjectId()) != trip.leader)))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + trip.leader.getName() + " never reached the merchant of " + trip.fort.getName() + ".");
			_trip = null;
		}
	}

	private void watch(Fort fort, long now)
	{
		final FortSiege siege = fort.getSiege();
		final Stage stage = PhantomFortModel.stage(siege.isInProgress(), !siege.getAttackerClans().isEmpty(), siege.getSiegeDate().getTimeInMillis() - now);
		Battle battle = _battles.get(fort.getResidenceId());
		if ((stage == Stage.NONE) || (stage == Stage.WAIT))
		{
			if (battle != null)
			{
				finish(battle, now);
			}
			return;
		}
		if (battle == null)
		{
			if (sides(siege).stream().noneMatch(clan -> voice(clan) != null))
			{
				// Пешек среди записанных нет: чужой бой.
				return;
			}
			battle = new Battle(fort);
			_battles.put(fort.getResidenceId(), battle);
			survey(battle);
		}
		battle.stage = stage;
		if ((stage == Stage.GATHER) && !battle.withdrawn && ((siege.getSiegeDate().getTimeInMillis() - now) <= WITHDRAW) && !mayAttack(fort))
		{
			battle.withdrawn = true;
			ThreadPool.execute(() -> withdraw(siege));
		}
		if (!battle.told && (stage != Stage.FIGHT))
		{
			battle.told = true;
			tell(battle, siege.getSiegeDate().getTimeInMillis() - now);
		}
		if (stage != Stage.FIGHT)
		{
			PhantomSiege.getInstance().warn(siege, PhantomFortModel.WARRIOR, now);
		}
		if ((stage == Stage.FIGHT) && (battle.started == 0))
		{
			battle.started = now;
			battle.reportAt = now + REPORT;
			battle.commanders = commanders(battle).size();
			final List<String> attackers = names(siege);
			LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": the battle is on: attackers " + attackers + ", owner " + owner(fort, "none", "none") + ", commanders " + battle.commanders + ".");
			PhantomNews.post("siege_start", PhantomSiege.en() ? "The battle for " + battle.name + " Fortress has begun: " + String.join(", ", attackers) + " against " + owner(fort, "the guards", "") + "." : "Начался бой за форт " + battle.name + ": " + String.join(", ", attackers) + " против: " + owner(fort, "", "стража") + ".", null, null);
		}
		company(battle);
		if ((stage == Stage.FIGHT) && (now >= battle.reportAt))
		{
			battle.reportAt = now + REPORT;
			LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": " + state(battle) + ".");
		}
	}

	private static String owner(Fort fort, String en, String ru)
	{
		return fort.getOwnerClan() != null ? fort.getOwnerClan().getName() : PhantomSiege.en() || ru.isEmpty() ? en : ru;
	}

	private static List<String> names(FortSiege siege)
	{
		return siege.getAttackerClans().stream().map(one -> ClanTable.getInstance().getClan(one.getClanId())).filter(java.util.Objects::nonNull).map(Clan::getName).toList();
	}

	/** Все, кто в этом бою: записанные и хозяева. */
	private static List<Clan> sides(FortSiege siege)
	{
		final List<Clan> sides = new ArrayList<>();
		for (SiegeClan one : siege.getAttackerClans())
		{
			final Clan clan = ClanTable.getInstance().getClan(one.getClanId());
			if (clan != null)
			{
				sides.add(clan);
			}
		}
		if (siege.getFort().getOwnerClan() != null)
		{
			sides.add(siege.getFort().getOwnerClan());
		}
		return sides;
	}

	/** Ход боя строкой: для лога и самопроверки. */
	String state(Battle battle)
	{
		int near = 0;
		int dead = 0;
		for (int id : _soldiers.keySet())
		{
			final Player player = World.getPlayer(id);
			if ((player != null) && (battleOf(player) == battle))
			{
				near++;
				dead += player.isDead() ? 1 : 0;
			}
		}
		final StringBuilder commanders = new StringBuilder();
		commanders(battle).forEach(one -> commanders.append(commanders.isEmpty() ? "" : " ").append((int) one.getCurrentHpPercent()).append('%'));
		final long gates = battle.fort.getDoors().stream().filter(door -> door.isShowHp() && (door.isDead() || door.isOpen())).count();
		final Player bearer = sides(battle.place).stream().map(PhantomFort::head).filter(player -> (player != null) && carries(player)).findFirst().orElse(null);
		return battle.hosts.values().stream().map(host -> host.state() + "; ").collect(java.util.stream.Collectors.joining()) + "fighters " + near + ", dead " + dead + ", deaths " + battle.deaths.values().stream().mapToInt(Integer::intValue).sum() + ", rose " + rises(battle) + ", camps " + camps(battle) + ", gates open " + gates + ", commanders [" + commanders + "], flag " + (bearer == null ? "nobody" : bearer.getName() + (bearer.isCastingNow() ? " (planting)" : "")) + ", owner " + ownerId(battle.fort);
	}

	/** Кто где вставал: «{HEALER=3, CAMP=12}». */
	static Map<Rise, Integer> rises(Battle battle)
	{
		return new TreeMap<>(battle.rises);
	}

	private static int camps(Battle battle)
	{
		return battle.place.getAttackerClans().stream().mapToInt(SiegeClan::getNumFlags).sum();
	}

	private void finish(Battle battle, long now)
	{
		_battles.remove(battle.fort.getResidenceId());
		for (int id : List.copyOf(_soldiers.keySet()))
		{
			final Player player = World.getPlayer(id);
			if (player == null)
			{
				_soldiers.remove(id);
			}
			else if (of(player) == null)
			{
				quit(player);
			}
		}
		if (battle.started == 0)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": no battle after all.");
			return;
		}
		final int owner = ownerId(battle.fort);
		final Clan clan = battle.fort.getOwnerClan();
		LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": the battle is over after " + ((now - battle.started) / 60000) + " min, the fortress belongs to " + owner(battle.fort, "nobody", "") + ", commanders fell at " + battle.fallen.stream().map(at -> (at / 1000) + " s").toList() + ", deaths " + battle.deaths.values().stream().mapToInt(Integer::intValue).sum() + ", rose " + rises(battle) + ".");
		if ((owner != battle.firstOwner) && (clan != null))
		{
			PhantomNews.post("siege_taken", PhantomSiege.en() ? "Clan " + clan.getName() + " took " + battle.name + " Fortress!" : "Клан " + clan.getName() + " взял форт " + battle.name + "!", clan.getName(), null);
			// Форт отняли — прежний хозяин это помнит.
			final Player lost = head(ClanTable.getInstance().getClan(battle.firstOwner));
			final Player taker = head(clan);
			if ((lost != null) && (taker != null) && PhantomRelations.isHunter(lost))
			{
				PhantomRelations.getInstance().record(lost, taker, PhantomRelations.Kind.ATTACKED);
			}
		}
		else
		{
			PhantomNews.post("siege_end", PhantomSiege.en() ? "The battle for " + battle.name + " Fortress is over: it stays with " + owner(battle.fort, "the rebels", "") + "." : "Бой за форт " + battle.name + " кончился: он остался у " + (clan == null ? "повстанцев" : "клана " + clan.getName()) + ".", clan == null ? null : clan.getName(), null);
		}
	}

	/** Из боя ушёл один: флаг — долой, пати этого боя — тоже. Из чужой, а тем более с живым, не выходит. */
	private void quit(Player player)
	{
		final Soldier soldier = _soldiers.remove(player.getObjectId());
		if (carries(player))
		{
			drop(player);
		}
		if ((soldier != null) && (player.getParty() == soldier.party))
		{
			player.leaveParty();
		}
	}

	// ---------- Кто идёт ----------

	/** Бой или сбор, на который записан его клан. */
	private Battle of(Player player)
	{
		final Clan clan = player.getClan();
		if ((clan == null) || _battles.isEmpty() || !enabled())
		{
			return null;
		}
		for (Battle battle : _battles.values())
		{
			// Бой только что кончился, а ход мира об этом ещё не знает: победители не бегут домой защищаться.
			if (((battle.started == 0) || battle.place.isInProgress()) && (battle.siege.checkIsAttacker(clan) || battle.siege.checkIsDefender(clan)))
			{
				return PhantomFortModel.goes(battle.stage, player.getLevel(), PhantomCompanionManager.living(player), player.isInStoreMode()) ? battle : null;
			}
		}
		return null;
	}

	/** Идущий бой за форт его клана, если этой пешке там есть что делать. */
	PhantomSiege.Field battleOf(Player player)
	{
		final Battle battle = of(player);
		return (battle != null) && battle.place.isInProgress() && room(player) ? battle : null;
	}

	/** Собирается, дерётся или везёт запись торговцу: другие дела его не забирают. */
	boolean goes(Player player)
	{
		final Trip trip = _trip;
		if ((trip != null) && (trip.leader == player))
		{
			return true;
		}
		final Battle battle = of(player);
		return (battle != null) && (battle.roads != null) && room(player);
	}

	private boolean poor(Player player)
	{
		final Soldier soldier = _soldiers.get(player.getObjectId());
		return (soldier != null) && soldier.poor;
	}

	/** Место в пяти пачках. Главу ждут всегда: без него флаг не поставить. Кому не на что доехать, тот места не занимает. */
	private boolean room(Player player)
	{
		if (_soldiers.containsKey(player.getObjectId()) || player.isClanLeader())
		{
			return !poor(player);
		}
		final Player head = head(player.getClan());
		final int seats = (head != null) && !PhantomCompanionManager.living(head) && !poor(head) ? PhantomFortTactics.MOST - 1 : PhantomFortTactics.MOST;
		return _soldiers.keySet().stream().map(World::getPlayer).filter(other -> (other != null) && (other.getClan() == player.getClan()) && !other.isClanLeader() && !poor(other)).count() < seats;
	}

	/** Клан записан на форт или его форт под ударом: от записи до конца боя не больше двух часов. */
	boolean soon(Clan clan, long now)
	{
		if (!enabled())
		{
			return false;
		}
		final Trip trip = _trip;
		return ((trip != null) && (trip.clan == clan)) || registered(clan);
	}

	private static boolean registered(Clan clan)
	{
		for (Fort fort : FortManager.getInstance().getForts())
		{
			final FortSiege siege = fort.getSiege();
			if (!siege.getAttackerClans().isEmpty() && (siege.checkIsAttacker(clan) || siege.checkIsDefender(clan)))
			{
				return true;
			}
		}
		return false;
	}

	/** Сегодня у его клана бой за форт: без главы флаг не поставить, а без людей не дойти до командиров. */
	boolean expects(String name)
	{
		return _called.contains(name);
	}

	/** Форт его или он на него записан: такой клан мастер не распустит. Ключ ни при чём: форт мог остаться со вчера. */
	boolean holds(Clan clan)
	{
		final Trip trip = _trip;
		return (clan.getFortId() != 0) || ((trip != null) && (trip.clan == clan)) || registered(clan);
	}

	/** Глава клана в игре. */
	private static Player head(Clan clan)
	{
		final Player head = (clan == null) || (clan.getLeader() == null) ? null : clan.getLeader().getPlayer();
		return (head != null) && head.isOnline() ? head : null;
	}

	/** Пешка, которой есть дело до форта: она и говорит за клан. */
	private static Player voice(Clan clan)
	{
		Player voice = null;
		for (Player member : clan.getOnlineMembers(0))
		{
			if (!PhantomCompanionManager.living(member) && (member.getLevel() >= PhantomFortModel.WARRIOR) && ((voice == null) || member.isClanLeader()))
			{
				voice = member;
			}
		}
		return voice;
	}

	/** За десять минут: своим живым — в клан-чат. */
	private static void tell(Battle battle, long left)
	{
		final long minutes = Math.max(1, Math.round(left / 60000.0));
		for (Clan clan : sides(battle.place))
		{
			final boolean attacker = battle.siege.checkIsAttacker(clan);
			say(clan, attacker ? "ваш клан записан на бой за форт " + battle.name + ", начало через " + minutes + " мин. Скажи клану, что вы собираетесь снаружи, у ворот" : "на ваш форт " + battle.name + " записались, бой через " + minutes + " мин. Скажи клану, что идёшь защищать", PhantomSpeech.format(attacker ? "форт %s через %s мин. идём, сбор снаружи у ворот" : "на наш форт %s лезут, бой через %s мин. я иду защищать", battle.name, minutes));
		}
	}

	private static void say(Clan clan, String what, String fallback)
	{
		final Player voice = voice(clan);
		if (voice == null)
		{
			return;
		}
		for (Player member : clan.getOnlineMembers(0))
		{
			if (PhantomCompanionManager.living(member))
			{
				PhantomChat.getInstance().clanEvent(voice, member, clan, "CLAN_FORT", what, fallback, SAY_GAP);
				return;
			}
		}
	}

	// ---------- Дороги ----------

	/** Дороги форта считаются секунды, поэтому не в общем тике: до сбора времени хватает. */
	private void survey(Battle battle)
	{
		ThreadPool.execute(() ->
		{
			try
			{
				final long since = System.nanoTime();
				final Roads roads = roads(battle.fort);
				if (roads == null)
				{
					LOGGER.warning(getClass().getSimpleName() + ": " + battle.name + ": no way in, the hunters stay home.");
					return;
				}
				battle.rally = new Location(roads.rally().x(), roads.rally().y(), roads.rally().z());
				battle.approach = PhantomMarketFares.gates(System.currentTimeMillis()).stream().flatMap(gate -> gate.roads().stream()).mapToDouble(road -> Math.hypot(road.x() - roads.rally().x(), road.y() - roads.rally().y())).min().orElse(APPROACH);
				battle.roads = roads;
				LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": rally " + battle.rally + ", the flagpole is " + roads.pole().left(roads.rally().x(), roads.rally().y(), roads.rally().z(), GROUND) + " away, surveyed in " + ((System.nanoTime() - since) / 1000000) + " ms.");
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + battle.name + ": " + e, e);
			}
		});
	}

	private static Roads roads(Fort fort)
	{
		final Map<Door, Shut> doors = new HashMap<>();
		final List<Shut> all = new ArrayList<>();
		final List<Shut> gates = new ArrayList<>();
		for (Door door : fort.getDoors())
		{
			final int[] x = new int[4];
			final int[] y = new int[4];
			for (int i = 0; i < 4; i++)
			{
				x[i] = door.getX(i);
				y[i] = door.getY(i);
			}
			// Двери штаба не ломаются: Mobius откроет их сам, когда падёт последний командир.
			final Shut shut = new Shut(x, y, door.getZMin(), door.getZMax(), door.isShowHp() ? GATE_TOLL : -1);
			doors.put(door, shut);
			all.add(shut);
			if (door.isShowHp())
			{
				gates.add(shut);
			}
		}
		final int x = fort.getFlagPole().getX();
		final int y = fort.getFlagPole().getY();
		final PhantomFortPath pole = new PhantomFortPath(GROUND, gates, PhantomFortPath.around(GROUND, x, y, fort.getFlagPole().getZ() - 60, PLANT - 5, 120), x, y, RADIUS, (atX, atY, atZ) -> outside(fort, atX, atY, atZ));
		final Spot rally = pole.entry();
		if (rally == null)
		{
			return null;
		}
		final PhantomFortPath.Last last = (atX, atY, atZ) -> (Math.hypot(atX - rally.x(), atY - rally.y()) < 40) && (Math.abs(atZ - rally.z()) < 60);
		final Location hall = hall(fort);
		final List<FortSpawnHolder> commanders = FortSiegeManager.getInstance().getCommanderSpawnList(fort.getResidenceId());
		if ((hall == null) || commanders.isEmpty())
		{
			return null;
		}
		final Map<Integer, PhantomFortPath> ways = new ConcurrentHashMap<>();
		for (FortSpawnHolder one : commanders)
		{
			final var at = one.getLocation();
			final PhantomFortPath way = new PhantomFortPath(GROUND, all, PhantomFortPath.around(GROUND, at.getX(), at.getY(), at.getZ(), 40, 60), x, y, RADIUS, last);
			if (way.entry() == null)
			{
				return null;
			}
			ways.put(one.getId(), way);
		}
		final PhantomFortPath way = new PhantomFortPath(GROUND, gates, PhantomFortPath.around(GROUND, hall.getX(), hall.getY(), hall.getZ(), 40, 60), x, y, RADIUS, last);
		if (way.entry() == null)
		{
			return null;
		}
		return new Roads(rally, pole, way, ways, doors);
	}

	/** Где встанут флаги. До боя их нет, а {@link CombatFlag} места не говорит, поэтому — оттуда же, откуда его берёт {@link FortSiegeManager}. */
	private static Location hall(Fort fort)
	{
		final Properties settings = new Properties();
		try (InputStream in = new FileInputStream("./config/FortSiege.ini"))
		{
			settings.load(in);
			final String[] at = settings.getProperty(fort.getName().replace(" ", "") + "Flag1", "").trim().split(",");
			return at.length < 3 ? null : new Location(Integer.parseInt(at[0].trim()), Integer.parseInt(at[1].trim()), Integer.parseInt(at[2].trim()));
		}
		catch (IOException | NumberFormatException e)
		{
			LOGGER.warning(PhantomFort.class.getSimpleName() + ": " + fort.getName() + ": " + e);
			return null;
		}
	}

	/** Снаружи поля боя, с запасом во все стороны. */
	private static boolean outside(Fort fort, int x, int y, int z)
	{
		for (int side = 0; side < 8; side++)
		{
			if (fort.checkIfInZone(x + (int) (Math.cos((side * Math.PI) / 4) * OUTSIDE), y + (int) (Math.sin((side * Math.PI) / 4) * OUTSIDE), z))
			{
				return false;
			}
		}
		return !fort.checkIfInZone(x, y, z);
	}

	// ---------- Пати на бой ----------

	/** Лекарь лечит только свою пати, поэтому собравшиеся вместе встают в пачки по ролям. Живых в них не зовут. */
	private void company(Battle battle)
	{
		battle.parties.removeIf(party -> party.getMemberCount() < 2);
		if ((battle.stage != Stage.FIGHT) && ((battle.siege.getSiegeDate().getTimeInMillis() - System.currentTimeMillis()) > ENLIST))
		{
			return;
		}
		for (Clan clan : sides(battle.place))
		{
			final List<Player> free = new ArrayList<>();
			for (int id : _soldiers.keySet())
			{
				final Player player = World.getPlayer(id);
				if ((player != null) && (player.getClan() == clan) && (of(player) == battle) && !player.isInParty() && !player.isDead() && !player.isTeleporting() && !poor(player))
				{
					free.add(player);
				}
			}
			for (Party party : battle.parties)
			{
				while (!free.isEmpty() && (party.getLeader() != null) && (party.getLeader().getClan() == clan) && (party.getMemberCount() < PhantomCompat.partyMax()))
				{
					if (!enroll(party.getLeader(), free.remove(free.size() - 1)))
					{
						break;
					}
				}
			}
			final List<PhantomFortTactics.Man> men = free.stream().map(player -> new PhantomFortTactics.Man(player.getObjectId(), PhantomFortHost.arm(player), true, false, true, 0, 100, 100, true)).toList();
			if (men.size() < 3)
			{
				continue;
			}
			for (List<Integer> pack : PhantomFortTactics.packs(men, clan.getLeaderId()))
			{
				final List<Player> players = new ArrayList<>(pack.stream().map(World::getPlayer).filter(player -> player != null).toList());
				if (players.size() < 2)
				{
					continue;
				}
				// Ведёт тот, кто дерётся: за ведущим смотрят остальные.
				final Player leader = players.stream().filter(player -> PhantomClanPack.leads(PhantomPartyRoster.kindOf(player))).findFirst().orElse(players.get(0));
				players.stream().filter(player -> player != leader).forEach(player -> enroll(leader, player));
				if (leader.getParty() != null)
				{
					battle.parties.add(leader.getParty());
				}
			}
		}
	}

	private boolean enroll(Player leader, Player player)
	{
		if (!PhantomCompat.acceptPartyJoin(leader, player, PartyDistributionType.FINDERS_KEEPERS))
		{
			return false;
		}
		for (Player member : List.of(leader, player))
		{
			final Soldier soldier = _soldiers.get(member.getObjectId());
			if (soldier != null)
			{
				soldier.party = leader.getParty();
			}
		}
		return true;
	}

	private static List<PhantomPackLeader.Candidate> candidates(Collection<Player> players)
	{
		return players.stream().map(player -> new PhantomPackLeader.Candidate(player.getObjectId(), PhantomPartyRoster.kindOf(player), 1, -player.getLevel())).toList();
	}

	// ---------- Боец ----------

	/**
	 * Тик пешки (из {@link PhantomSiege#drive}).
	 * @return {@link Drive#DONE} — бой для неё кончился только что
	 */
	Drive drive(Player player, PhantomTemplate template, long now)
	{
		final Trip trip = _trip;
		if ((trip != null) && (trip.leader == player))
		{
			return travel(trip, now) ? Drive.FIGHTS : Drive.NONE;
		}
		final Battle battle = of(player);
		final Roads roads = battle == null ? null : battle.roads;
		final boolean free = !PhantomSiege.withLiving(player) && !player.isOnEvent() && !player.isInOlympiadMode() && !player.isInDuel() && (PhantomRaid.getInstance().raidOf(player) == null);
		final Soldier known = _soldiers.get(player.getObjectId());
		if ((roads == null) || !free || ((known != null) && known.poor))
		{
			if (known == null)
			{
				if (player.isCombatFlagEquipped() && carries(player))
				{
					drop(player);
				}
				return Drive.NONE;
			}
			if ((roads == null) || !free)
			{
				quit(player);
			}
			return Drive.DONE;
		}
		if ((known == null) && player.isDead())
		{
			// Погиб до сбора: сперва встанет в городе, как обычно.
			return Drive.NONE;
		}
		if ((known == null) && !room(player))
		{
			// Пять полных пачек уже здесь.
			return Drive.NONE;
		}
		final Soldier soldier = known != null ? known : join(player, now);
		final boolean attacker = battle.siege.checkIsAttacker(player.getClan());
		final boolean fights = battle.place.isInProgress();
		final PhantomSiege.Fighter fighter = soldier.fighter;
		if (player.isDead())
		{
			if (fighter.deadSince == 0)
			{
				soldier.away = false;
				fighter.deadSince = now;
				battle.deaths.merge(player.getObjectId(), 1, Integer::sum);
				if (_test)
				{
					fell(battle, player, soldier);
				}
			}
			rise(battle, player, soldier, attacker, now);
			return Drive.FIGHTS;
		}
		fighter.deadSince = 0;
		if (player.isTeleporting() || player.isImmobilized() || player.isCastingNow())
		{
			fighter.castHangSince = 0;
			return Drive.FIGHTS;
		}
		PhantomSiege.releaseHungCast(player, fighter, now);
		if ((now < soldier.backAt) && !arrived(battle, player, attacker, soldier))
		{
			walkOut(player);
			return Drive.FIGHTS;
		}
		if (player.isSitting() && ((fights && soldier.out) || ((player.getCurrentMpPercent() > 90) && (player.getCurrentHpPercent() > 90)) || player.isInCombat()))
		{
			player.standUp();
			return Drive.FIGHTS;
		}
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		if (_flagged.contains(player.getObjectId()) && !carries(player))
		{
			rearm(player);
		}
		if (!arrived(battle, player, attacker, soldier))
		{
			final Location home = home(battle, attacker);
			if (!soldier.paid && !PhantomHunterManager.payTrip(player, home))
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " cannot pay the way to " + battle.name + " and stays.");
				quit(player);
				soldier.poor = true;
				_soldiers.put(player.getObjectId(), soldier);
				return Drive.DONE;
			}
			player.getAI().setIntentionActive();
			player.teleToLocation(home, true);
			soldier.paid = true;
			soldier.leg = null;
			fighter.movedAt = now;
			return Drive.FIGHTS;
		}
		if (!fights)
		{
			gather(battle, player, template, soldier, attacker, now);
			return Drive.FIGHTS;
		}
		enlist(battle, player, attacker);
		fight(battle, roads, player, template, soldier, attacker, now);
		return Drive.FIGHTS;
	}

	/** Первый тик на форте: пати пешек, которая качалась, остаётся без него — здесь он нужнее. */
	private Soldier join(Player player, long now)
	{
		final Party party = player.getParty();
		if ((party != null) && party.getMembers().stream().noneMatch(PhantomCompanionManager::living))
		{
			PhantomHunterParty.getInstance().pull(player, now);
			if (player.isInParty())
			{
				player.leaveParty();
			}
		}
		final Soldier soldier = new Soldier();
		_soldiers.put(player.getObjectId(), soldier);
		return soldier;
	}

	/** Самопроверка: где и под кем погиб. */
	private static void fell(Battle battle, Player player, Soldier soldier)
	{
		final Defender by = World.getVisibleObjectsInRange(player, Defender.class, SHOOT).stream().filter(guard -> !guard.isDead() && guard.isInCombat()).min(Comparator.comparingDouble(player::calculateDistance3D)).orElse(null);
		LOGGER.info(PhantomFort.class.getSimpleName() + ": " + battle.name + ": " + player.getName() + " fell at " + player.getX() + " " + player.getY() + " " + player.getZ() + ", " + (int) player.calculateDistance3D(battle.fort.getFlagPole()) + " from the flagpole, near " + (by == null ? "nobody" : by.getName()) + ", was busy: " + soldier.why + ".");
	}

	/** Погибший: лекарь, лагерь, город или свой форт. Здоровье после смерти — сколько даёт сервер, как всякому. */
	private void rise(Battle battle, Player player, Soldier soldier, boolean attacker, long now)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		final SiegeClan side = battle.place.getAttackerClan(player.getClan());
		// Штатная точка лагеря есть только у того, кто погиб на поле боя: так и в окне смерти у живого.
		final boolean camp = (side != null) && (side.getNumFlags() > 0) && battle.place.checkIfInZone(player);
		final Rise rise = PhantomFortModel.rise(attacker, player.isReviveRequested(), now < relations.reviveCastUntil(player), raiser(player), camp, now - soldier.fighter.deadSince);
		if (rise == Rise.WAIT)
		{
			return;
		}
		soldier.fighter.deadSince = 0;
		soldier.leg = null;
		battle.rises.merge(rise, 1, Integer::sum);
		if (rise == Rise.HEALER)
		{
			player.reviveAnswer(1);
			relations.revived(player);
			return;
		}
		// Встал у лагеря — ждёт своих, а не бежит к страже один.
		soldier.out = false;
		relations.clearRevive(player);
		if (rise == Rise.TOWN)
		{
			soldier.paid = false;
			soldier.backAt = now + PhantomFortModel.wayBack(battle.approach, player.getRunSpeed());
		}
		final Location at = MapRegionData.getInstance().getTeleToLocation(player, rise == Rise.CAMP ? TeleportWhereType.SIEGEFLAG : rise == Rise.FORT ? TeleportWhereType.FORTRESS : TeleportWhereType.TOWN);
		player.setIsPendingRevive(true);
		player.teleToLocation(at, true);
	}

	/** В пати есть кому его поднять. */
	private static boolean raiser(Player player)
	{
		final Party party = player.getParty();
		return (party != null) && party.getMembers().stream().anyMatch(member -> !member.isDead() && (player.calculateDistance2D(member) <= RAISER) && PhantomSupport.raises(member));
	}

	/** Дорога из города обратно: бежит к гейткиперу и отдыхает там, пока не выйдет время пути. */
	private static void walkOut(Player player)
	{
		final Npc gate = PhantomGates.nearest(player);
		final Location at = gate == null ? null : PhantomGates.stand(player, gate);
		if ((at != null) && (player.calculateDistance2D(at) > 150))
		{
			if (player.isSitting())
			{
				player.standUp();
			}
			else if (!player.isMoving())
			{
				player.setRunning();
				PhantomHunterManager.runTo(player, at);
			}
		}
		else if (!player.isSitting() && !player.isMoving() && !player.isInCombat())
		{
			player.sitDown();
		}
	}

	private static Location home(Battle battle, boolean attacker)
	{
		return attacker ? battle.rally : battle.fort.getResidenceZone().getSpawnLoc();
	}

	/** Часовой и вылазка могут выйти из зон по своей дороге, пока не вернутся или не погибнут. */
	private static boolean arrived(Battle battle, Player player, boolean attacker, Soldier soldier)
	{
		if (soldier.away && battle.place.isInProgress())
		{
			final PhantomFortPath path = battle.toCaptain;
			final PhantomFortPath back = battle.toFort;
			if (((path != null) && (left(path, player) >= 0)) || ((back != null) && (left(back, player) >= 0)))
			{
				return true;
			}
		}
		return attacker ? (player.calculateDistance2D(battle.rally) <= (FAR / 3)) || battle.fort.checkIfInZone(player.getX(), player.getY(), player.getZ()) : battle.fort.getResidenceZone().isInsideZone(player);
	}

	private static void enlist(Battle battle, Player player, boolean attacker)
	{
		if (player.getSiegeState() == 0)
		{
			player.setSiegeState((byte) (attacker ? 1 : 2));
			player.setSiegeSide(battle.fort.getResidenceId());
			player.setInSiege(battle.place.checkIfInZone(player));
			player.broadcastUserInfo();
		}
	}

	private void gather(Battle battle, Player player, PhantomTemplate template, Soldier soldier, boolean attacker, long now)
	{
		if (!attacker)
		{
			if (supports(template))
			{
				PhantomSupport.act(player, player, template.getRole(), now);
			}
			return;
		}
		host(battle, player.getClan()).homeward(false);
		muster(battle, battle.rally, player, template, soldier, now);
	}

	/** У точки сбора: дойти, отбиться, обкастоваться и отдохнуть. */
	private void muster(Battle battle, Location center, Player player, PhantomTemplate template, Soldier soldier, long now)
	{
		if ((soldier.post == null) || (soldier.around == null) || (Math.hypot(soldier.around.getX() - center.getX(), soldier.around.getY() - center.getY()) > 50))
		{
			soldier.around = center;
			soldier.post = post(battle, center);
		}
		final double away = Math.hypot(player.getX() - soldier.post.x(), player.getY() - soldier.post.y());
		if (away > 700)
		{
			// Издалека и из-за стен — по дороге форта: прямой путь Mobius в них упирается.
			final PhantomFortPath home = host(battle, player.getClan()).home();
			if ((home != null) && (left(home, player) > POST))
			{
				march(battle, player, soldier, home, POST, now);
				return;
			}
		}
		if (away > 100)
		{
			if (player.isSitting())
			{
				player.standUp();
			}
			else if (!player.isMoving())
			{
				run(player, new Location(soldier.post.x(), soldier.post.y(), soldier.post.z()));
			}
			return;
		}
		final Defender guard = battle.place.isInProgress() ? World.getVisibleObjectsInRange(player, Defender.class, STRIKE).stream().filter(one -> !one.isDead() && one.isInCombat() && one.isAutoAttackable(player) && GeoEngine.getInstance().canSeeTarget(player, one)).findFirst().orElse(null) : null;
		if (guard != null)
		{
			PhantomCompanionManager.fight(player, guard);
			return;
		}
		if (supports(template) && (greet(player, head(player.getClan()), now) || PhantomSupport.act(player, player, template.getRole(), now)))
		{
			return;
		}
		if (!player.isSitting() && !player.isMoving() && !player.isInCombat() && ((player.getCurrentMpPercent() < 85) || (player.getCurrentHpPercent() < 85)))
		{
			player.sitDown();
		}
	}

	/** Своё место у точки сбора. Точка снаружи поля боя — и место снаружи. */
	private static Spot post(Battle battle, Location center)
	{
		final boolean outside = !battle.fort.checkIfInZone(center.getX(), center.getY(), center.getZ());
		for (int i = 0; i < 12; i++)
		{
			final double angle = Rnd.nextDouble() * 2 * Math.PI;
			final int distance = Rnd.get(40, 200);
			final int x = center.getX() + (int) (Math.cos(angle) * distance);
			final int y = center.getY() + (int) (Math.sin(angle) * distance);
			final int z = GeoEngine.getInstance().getHeight(x, y, center.getZ());
			if (!(outside && battle.fort.checkIfInZone(x, y, z)) && GeoEngine.getInstance().canMoveToTarget(center.getX(), center.getY(), center.getZ(), x, y, z, 0))
			{
				return new Spot(x, y, z);
			}
		}
		return new Spot(center.getX(), center.getY(), center.getZ());
	}

	static int left(PhantomFortPath road, Player player)
	{
		return road.left(player.getX(), player.getY(), player.getZ(), GROUND);
	}

	private static PhantomFortHost host(Battle battle, Clan clan)
	{
		return battle.hosts.computeIfAbsent(clan.getId(), id -> new PhantomFortHost(battle, clan));
	}

	private static boolean supports(PhantomTemplate template)
	{
		return (template != null) && PhantomSupport.isSupport(template);
	}

	static List<Npc> commanders(Battle battle)
	{
		final List<Npc> alive = new ArrayList<>();
		for (Spawn spawn : battle.place.getCommanders())
		{
			final Npc npc = spawn.getLastSpawn();
			if ((npc != null) && npc.isSpawned() && !npc.isDead())
			{
				alive.add(npc);
			}
		}
		return alive;
	}

	private void fight(Battle battle, Roads roads, Player player, PhantomTemplate template, Soldier soldier, boolean attacker, long now)
	{
		final List<Npc> commanders = commanders(battle);
		if (commanders.size() < battle.commanders)
		{
			synchronized (battle.fallen)
			{
				for (int i = commanders.size(); i < battle.commanders; i++)
				{
					battle.fallen.add(now - battle.started);
				}
				battle.commanders = commanders.size();
			}
		}
		else
		{
			// Не уложились в десять минут: командиры встали снова.
			battle.commanders = commanders.size();
		}
		if (objective(battle, roads, player, template, soldier, attacker, now))
		{
			return;
		}
		if (attacker)
		{
			storm(battle, roads, player, template, soldier, commanders, now);
		}
		else
		{
			defend(battle, roads, player, template, soldier, commanders, now);
		}
	}

	/** Закрытые ворота защитники не ломают. Дороги строит один фоновый расчёт на изменение створок. */
	private static void scout(Battle battle, Npc captain)
	{
		synchronized (battle.sentries)
		{
			if (battle.scouting)
			{
				return;
			}
			final List<Shut> shut = shut(battle);
			if ((battle.toCaptain != null) && shut.equals(battle.blocked))
			{
				return;
			}
			// До готовности новой дороги часовой остаётся у капитана по прежней.
			battle.scouting = true;
			final Location at = captain.getLocation();
			final Location base = home(battle, false);
			ThreadPool.execute(() ->
			{
				try
				{
					final List<Shut> walls = shut.stream().map(s -> new Shut(s.x(), s.y(), s.low(), s.high(), -1)).toList();
					final int radius = Math.max(FAR, (int) Math.hypot(at.getX()-base.getX(), at.getY()-base.getY()) + 1000);
					battle.toFort = new PhantomFortPath(GROUND, walls, PhantomFortPath.around(GROUND, base.getX(), base.getY(), base.getZ(), 60, 60), base.getX(), base.getY(), radius, (x,y,z) -> false);
					battle.blocked = shut;
					battle.toCaptain = new PhantomFortPath(GROUND, walls, PhantomFortPath.around(GROUND, at.getX(), at.getY(), at.getZ(), 60, 60), base.getX(), base.getY(), radius, (x,y,z) -> false);
				}
				finally
				{
					battle.scouting = false;
				}
			});
		}
	}

	/** У форта остаётся как минимум половина пачки, включая главу и поддержку. */
	private static boolean sortie(Battle battle, Player player, Soldier soldier)
	{
		final Party party = player.getParty();
		if ((party == null) || (party != soldier.party) || !battle.parties.contains(party))
		{
			return false;
		}
		synchronized (battle.sentries)
		{
			if ((battle.wing != null) && !battle.parties.contains(battle.wing))
			{
				battle.raiders.clear();
				battle.wing = null;
			}
			if ((battle.wing != null) && (battle.wing != party))
			{
				return false;
			}
			battle.raiders.removeIf(p -> p.isDead() || (p.getParty() != party));
			if (battle.raiders.contains(player))
			{
				return true;
			}
			if (battle.raiders.size() >= Math.min(3, party.getMemberCount() / 2))
			{
				return false;
			}
			battle.wing = party;
			return battle.raiders.add(player);
		}
	}

	private boolean objective(Battle battle, Roads roads, Player player, PhantomTemplate template, Soldier soldier, boolean attacker, long now)
	{
		final Npc captain = FortObjectives.captain(battle.place);
		final boolean fighter = !player.isClanLeader() && !supports(template);
		boolean post = false;
		if ((captain != null) && attacker && fighter)
		{
			final int id = battle.sentries.compute(player.getClanId(), (clan, old) ->
			{
				final Player sentry = old == null ? null : World.getPlayer(old);
				return ((sentry == null) || sentry.isDead() || !_soldiers.containsKey(old)) ? player.getObjectId() : old;
			});
			post = id == player.getObjectId();
		}
		final Duty duty = FortObjectives.duty(battle.place, attacker, post);
		if (duty == Duty.LEAVE)
		{
			if (!soldier.retreating)
			{
				player.abortAttack();
				player.abortCast();
				player.setTarget(null);
				player.getAI().setIntentionActive();
				final Summon pet = PhantomCompat.servitor(player);
				if (pet != null)
				{
					pet.abortAttack();
					pet.setTarget(null);
					pet.followOwner();
				}
			}
			soldier.out = false;
			soldier.retreating = true;
			if (player.isInCombat() && strike(player, soldier, rival(battle, player, head(player.getClan()), true, soldier.away), now))
			{
				return true;
			}
			muster(battle, battle.rally, player, template, soldier, now);
			soldier.why = "withdraws";
			return true;
		}
		soldier.retreating = false;
		if ((captain != null) && ((duty == Duty.POST) || ((duty == Duty.STRIKE) && fighter)))
		{
			scout(battle, captain);
			final PhantomFortPath path = battle.toCaptain;
			if ((path != null) && (left(path, player) >= 0) && (post || sortie(battle, player, soldier)))
			{
				soldier.away = true;
				if (strike(player, soldier, rival(battle, player, head(player.getClan()), attacker, true), now))
				{
					return true;
				}
				if (!post && captain.isAutoAttackable(player) && near(player, captain, STRIKE) && strike(player, soldier, captain, now))
				{
					return true;
				}
				soldier.why = post ? "guards captain" : "attacks captain";
				march(battle, player, soldier, path, post ? POST : 0, now);
				return true;
			}
		}
		if (!attacker && soldier.away && !battle.fort.getResidenceZone().isInsideZone(player))
		{
			// В комнату воскрешения иной раз можно только спрыгнуть сверху. Тогда идём к флагштоку.
			final PhantomFortPath homeward = battle.toFort;
			final PhantomFortPath back = ((homeward != null) && (left(homeward, player) >= 0)) ? homeward : roads.pole();
			if ((back != null) && (left(back, player) >= 0))
			{
				march(battle, player, soldier, back, 0, now);
				return true;
			}
		}
		soldier.away = false;
		return false;
	}

	/** Защитник: сперва чужой глава с флагом, потом ближний, потом свой пост. */
	private void defend(Battle battle, Roads roads, Player player, PhantomTemplate template, Soldier soldier, List<Npc> commanders, long now)
	{
		final Clan clan = player.getClan();
		final boolean stolen = sides(battle.place).stream().filter(side -> side != clan).map(PhantomFort::head).anyMatch(thief -> (thief != null) && carries(thief));
		final Act act = PhantomFortModel.act(new View(false, commanders.size(), player.isClanLeader(), false, false, stolen, (player.getObjectId() % 2) != 0, false, false));
		if (supports(template) && (player.getCurrentMp() >= ((player.getMaxMp() * HEALER_MIN_MP) / 100)) && PhantomSupport.stormAct(player, template.getRole(), now))
		{
			return;
		}
		if (strike(player, soldier, rival(battle, player, head(clan), false, false), now))
		{
			return;
		}
		switch (act)
		{
			case BARRACKS ->
			{
				// Бьют одного из командиров — все к нему; тихо — по казармам поровну.
				final Npc hurt = commanders.stream().filter(one -> one.getCurrentHpPercent() < 95).min(Comparator.comparingDouble(Npc::getCurrentHp)).orElse(commanders.get(player.getObjectId() % commanders.size()));
				march(battle, player, soldier, roads.commanders().get(hurt.getId()), POST, now);
			}
			case FLAGS -> march(battle, player, soldier, roads.flags(), POST, now);
			default -> march(battle, player, soldier, roads.pole(), act == Act.POLE ? POST : 0, now);
		}
	}

	/** Нападающий: что делать войску, решает {@link PhantomFortHost}, здесь — что делать ему самому. */
	private void storm(Battle battle, Roads roads, Player player, PhantomTemplate template, Soldier soldier, List<Npc> commanders, long now)
	{
		final Player head = head(player.getClan());
		final PhantomFortHost host = host(battle, player.getClan());
		host.look(_soldiers, commanders, head, now);
		final boolean flag = carries(player);
		if (camp(battle, player, soldier, flag, now))
		{
			return;
		}
		supply(player, soldier, now);
		nurse(player, head);
		holdFire(player, host.aim());
		if (!soldier.out && !flag)
		{
			if (player.isClanLeader() && host.pending(player, now))
			{
				// Лагерь ставят на поле боя: первые шаги глава делает один, за ним смотрят от точки сбора.
				march(battle, player, soldier, roads.pole(), 0, now);
				return;
			}
			muster(battle, host.muster(), player, template, soldier, now);
			soldier.why = "gathers";
			return;
		}
		final boolean headHere = (head != null) && (head != player) && !head.isDead() && battle.fort.checkIfInZone(head.getX(), head.getY(), head.getZ());
		final boolean carried = headHere && carries(head) && !PhantomCompanionManager.living(head);
		final Act act = PhantomFortModel.act(new View(true, commanders.size(), player.isClanLeader(), flag, headHere, false, false, host.roof(), carried));
		if (act == Act.PLANT)
		{
			final Creature pole = battle.fort.getFlagPole();
			if ((player.calculateDistance2D(pole) <= PLANT) && (Math.abs(player.getZ() - pole.getZ()) <= 150))
			{
				plant(battle, player, soldier, pole, now);
			}
			else if ((left(roads.pole(), player) > BACK) && (host.roof() ? left(roads.pole(), player) <= STRIKE + BACK : host.waits(player, now)))
			{
				// Впереди своих с флагом не идут, а на крышу — только когда она чиста.
				soldier.why = "waits with the flag";
				soldier.fighter.movedAt = now;
				player.stopMove(null);
			}
			else
			{
				march(battle, player, soldier, roads.pole(), 0, now);
			}
			return;
		}
		if ((template != null) && (template.getRole() == PhantomTemplate.Role.TANK) && taunt(player))
		{
			return;
		}
		if (supports(template) && PhantomSupport.stormAct(player, template.getRole(), now))
		{
			soldier.why = "supports";
			return;
		}
		if ((act == Act.PICK) && (FortObjectives.duty(battle.place, true, false) != Duty.WAIT))
		{
			pick(battle, roads, player, soldier, now);
			return;
		}
		if (strike(player, soldier, rival(battle, player, head, true, false), now))
		{
			return;
		}
		final boolean healer = (template != null) && (template.getRole() == PhantomTemplate.Role.HEALER);
		final Defender prey = healer ? null : host.prey(player, now);
		if ((prey != null) && (now >= soldier.fighter.ignoreUntil))
		{
			soldier.why = "guard " + prey.getName();
			if (GeoEngine.getInstance().canSeeTarget(player, prey))
			{
				PhantomCompanionManager.fight(player, prey);
				soldier.fighter.movedAt = now;
				return;
			}
			if (walkable(player, prey.getX(), prey.getY(), prey.getZ()))
			{
				run(player, new Location(prey.getX(), prey.getY(), prey.getZ()));
				return;
			}
		}
		if (host.follows() && (head != null) && follow(battle, player, soldier, host, head, healer, now))
		{
			return;
		}
		final int reach = PhantomFortHost.arm(player) == PhantomFortTactics.Arm.RANGED ? SHOOT : STRIKE;
		switch (act)
		{
			case PICK ->
			{
				// Питание штаба ещё включено. Держим площадку, не бежим к закрытому флагу.
				march(battle, player, soldier, roads.pole(), POST, now);
			}
			case COMMANDER ->
			{
				final Npc commander = commanders.stream().filter(one -> one.getObjectId() == host.aim()).findFirst().orElse(commanders.get(0));
				approach(battle, player, soldier, roads.commanders().get(commander.getId()), commander, healer, reach, host, now);
			}
			case ROOF ->
			{
				// Мелкую стражу разбирает общая цель пачки, остаётся командир повстанцев.
				final Defender guard = host.roofGuards().stream().min(Comparator.comparingDouble(player::calculateDistance3D)).orElse(null);
				if (guard != null)
				{
					// Глава в эту драку не лезет: без него флаг не поставить, а командир повстанцев убивает с двух ударов.
					approach(battle, player, soldier, roads.pole(), guard, healer || player.isClanLeader(), reach, host, now);
				}
			}
			case GUARD ->
			{
				if (!near(player, head, POST))
				{
					if (near(player, head, LEG) && walkable(player, head.getX(), head.getY(), head.getZ()))
					{
						run(player, new Location(head.getX(), head.getY(), head.getZ()));
					}
					else
					{
						march(battle, player, soldier, carries(head) ? roads.pole() : roads.flags(), POST, now);
					}
				}
			}
			default -> march(battle, player, soldier, roads.pole(), POST, now);
		}
	}

	/** К большой цели — строем, у цели — бить; лекарь держится за спинами и сам не бьёт. */
	private void approach(Battle battle, Player player, Soldier soldier, PhantomFortPath road, Creature target, boolean healer, int reach, PhantomFortHost host, long now)
	{
		if (near(player, target, healer ? SHOOT : reach) && (healer || ((now >= soldier.fighter.ignoreUntil) && !PhantomSiege.stalled(soldier.fighter, target, now))))
		{
			soldier.why = "at " + target.getName();
			soldier.fighter.movedAt = now;
			if (!healer)
			{
				PhantomCompanionManager.fight(player, target);
			}
			return;
		}
		if (host.waits(player, now))
		{
			soldier.why = "waits for the others";
			soldier.fighter.movedAt = now;
			if (player.isMoving())
			{
				player.stopMove(null);
			}
			return;
		}
		march(battle, player, soldier, road, 0, now);
	}

	/** Бить этого, если он есть и его достать. */
	private static boolean strike(Player player, Soldier soldier, Creature enemy, long now)
	{
		if ((enemy == null) || (now < soldier.fighter.ignoreUntil) || PhantomSiege.stalled(soldier.fighter, enemy, now))
		{
			return false;
		}
		soldier.why = "fights " + enemy.getName();
		PhantomCompanionManager.fight(player, enemy);
		soldier.fighter.movedAt = now;
		return true;
	}

	/** Командира сбили, и очередь другого: добивать этого рано, а начатый бой сам не кончится. Слугу тоже отзывают. */
	private static void holdFire(Player player, int aim)
	{
		if ((player.getTarget() instanceof FortCommander one) && (one.getObjectId() != aim))
		{
			player.abortAttack();
			player.setTarget(null);
			player.getAI().setIntentionActive();
		}
		final Summon servitor = PhantomCompat.servitor(player);
		if ((servitor != null) && (servitor.getTarget() instanceof FortCommander one) && (one.getObjectId() != aim))
		{
			servitor.abortAttack();
			servitor.setTarget(null);
			servitor.followOwner();
		}
	}

	/** Банки, как у живого в долгом бою: охотник покупает свои, напарнику дают. */
	private static void supply(Player player, Soldier soldier, long now)
	{
		if (((now - soldier.suppliedAt) < SUPPLY) || !PhantomCompat.hasAutoMana())
		{
			return;
		}
		soldier.suppliedAt = now;
		PhantomHunterOutfit.partySupplies(player, !PhantomRelations.isHunter(player));
		PhantomHunterOutfit.syncShots(player);
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
	}

	/** Танк снимает стражу и командира со своих, сперва с лекарей и магов. {@link PhantomTactics} видит только мобов, а стража — не они. */
	private static boolean taunt(Player tank)
	{
		Defender worst = null;
		boolean soft = false;
		int close = 0;
		for (Defender guard : World.getVisibleObjectsInRange(tank, Defender.class, TAUNT_RANGE))
		{
			final Creature victim = guard.isDead() ? null : PhantomCompat.attackTarget(guard);
			final Player beaten = victim == null ? null : victim.asPlayer();
			if ((beaten == null) || (beaten == tank) || (beaten.getClan() != tank.getClan()))
			{
				continue;
			}
			close += tank.calculateDistance3D(guard) <= AURA_RANGE ? 1 : 0;
			if ((worst == null) || (!soft && PhantomFortHost.soft(beaten)))
			{
				worst = guard;
				soft = PhantomFortHost.soft(beaten);
			}
		}
		if (worst == null)
		{
			return false;
		}
		final Skill aura = close > 1 ? usable(tank, AURA_OF_HATE) : null;
		final Skill skill = aura != null ? aura : usable(tank, AGGRESSION);
		if ((skill == null) || ((aura == null) && !GeoEngine.getInstance().canSeeTarget(tank, worst)))
		{
			return false;
		}
		tank.setTarget(aura != null ? tank : worst);
		return PhantomCompat.useMagic(tank, skill, false, false);
	}

	private static Skill usable(Player player, int id)
	{
		final Skill skill = player.getKnownSkill(id);
		return (skill == null) || player.isSkillDisabled(skill) || (player.getCurrentMp() < (skill.getMpConsume() + skill.getMpInitialConsume())) ? null : skill;
	}

	private static boolean near(Player player, Creature other, int range)
	{
		return (player.calculateDistance3D(other) <= range) && GeoEngine.getInstance().canSeeTarget(player, other);
	}

	/** Игрок другой стороны на поле боя. Зрителя не трогают: он ни за кого не записан. */
	private static Creature rival(Battle battle, Player player, Player head, boolean attacker, boolean away)
	{
		if (away || battle.place.checkIfInZone(player))
		{
			final Clan own = player.getClan();
			final Map<Integer, Player> players = new HashMap<>();
			final List<Foe> foes = new ArrayList<>();
			for (Player other : World.getVisibleObjectsInRange(player, Player.class, PhantomFortModel.CHASE))
			{
				final Clan clan = other.getClan();
				if ((clan == null) || other.isDead() || other.isInvisible() || (!away && !battle.place.checkIfInZone(other)) || !PhantomFortModel.enemy(attacker, battle.siege.checkIsAttacker(clan), battle.siege.checkIsDefender(clan), (clan == own) || PhantomClanPower.allied(clan, own)))
				{
					continue;
				}
				final double distance = player.calculateDistance3D(other);
				final boolean flag = carries(other);
				players.put(other.getObjectId(), other);
				foes.add(new Foe(other.getObjectId(), flag && other.isCastingNow(), flag, (head != null) && (other.getTarget() == head) && other.isInCombat(), distance, (distance <= PhantomFortModel.ENGAGE) && GeoEngine.getInstance().canSeeTarget(player, other)));
			}
			final Foe prey = PhantomFortModel.prey(foes);
			if (prey != null)
			{
				// Флаг далеко или за стеной: туда ведёт дорога, а не атака.
				return prey.seen() ? players.get(prey.id()) : null;
			}
		}
		return null;
	}

	/** Умение и самоцветы у него есть, а лагеря у клана ещё нет. */
	static boolean canCamp(Battle battle, Player head)
	{
		final SiegeClan side = battle.place.getAttackerClan(head.getClan());
		final Skill skill = head.getKnownSkill(CAMP);
		final Item gems = skill == null ? null : head.getInventory().getItemByItemId(skill.getItemConsumeId());
		return (side != null) && (gems != null) && PhantomFortModel.camps(true, side.getNumFlags(), FortSiegeManager.getInstance().getFlagMaxCount(), true, !head.isSkillDisabled(skill), gems.getCount(), skill.getItemConsumeCount(), false);
	}

	/**
	 * Глава ставит лагерь на подходе к форту, как только ступил на поле боя: погибшие встанут там, а не в городе. Клану ниже 5-го уровня умения не дают, самоцветы он тратит свои.
	 * @return занят лагерем
	 */
	private static boolean camp(Battle battle, Player player, Soldier soldier, boolean flag, long now)
	{
		if (!player.isClanLeader())
		{
			return false;
		}
		final SiegeClan side = battle.place.getAttackerClan(player.getClan());
		final Skill skill = player.getKnownSkill(CAMP);
		final Item gems = skill == null ? null : player.getInventory().getItemByItemId(skill.getItemConsumeId());
		final boolean ground = player.isInsideZone(ZoneId.HQ) && battle.place.checkIfInZone(player) && !battle.fort.getResidenceZone().isInsideZone(player);
		if ((side == null) || !PhantomFortModel.camps(true, side.getNumFlags(), FortSiegeManager.getInstance().getFlagMaxCount(), ground, (skill != null) && !player.isSkillDisabled(skill), gems == null ? 0 : gems.getCount(), skill == null ? 0 : skill.getItemConsumeCount(), flag))
		{
			return false;
		}
		player.stopMove(null);
		player.setTarget(player);
		if (PhantomCompat.useMagic(player, skill, false, true))
		{
			LOGGER.info(PhantomFort.class.getSimpleName() + ": " + battle.name + ": " + player.getName() + " sets up the camp at " + player.getX() + " " + player.getY() + " " + player.getZ() + ".");
			return true;
		}
		failed(battle, player, soldier, "set up the camp", "", now);
		return false;
	}

	// ---------- Живой глава ----------

	/** Живой глава нападающих говорит в клан-чат посреди боя. */
	boolean onClanChat(Player speaker, Clan clan, String text)
	{
		if (!enabled() || (clan.getLeaderId() != speaker.getObjectId()) || !PhantomCompanionManager.living(speaker))
		{
			return false;
		}
		for (Battle battle : _battles.values())
		{
			final PhantomFortHost host = battle.place.isInProgress() ? battle.hosts.get(clan.getId()) : null;
			final Word word = host == null ? Word.NONE : PhantomFortTactics.word(text);
			if (word != Word.NONE)
			{
				if (FortObjectives.duty(battle.place, true, false) == Duty.LEAVE)
				{
					shout(clan, "капитан пал, отходим к лагерю");
					return true;
				}
				host.order(word, System.currentTimeMillis());
				final int cut = (word == Word.GATHER) || (word == Word.BACK) ? host.cutOff() : 0;
				shout(clan, cut < 0 ? "назад отсюда не вывести, бьёмся дальше" : cut > 0 ? "отходим, но не всем есть дорога, остальные бьются" : word == Word.GATHER ? "собираемся у лагеря, ждём тебя" : word == Word.STRIKE ? "пошли на командира" : word == Word.BACK ? "отходим к лагерю" : "идём за тобой");
				return true;
			}
		}
		return false;
	}

	/** Коротко и сразу, без мозгов: посреди боя ждать ответа некогда. Клану без живых говорить не с кем. */
	static void shout(Clan clan, String line)
	{
		final Player voice = voice(clan);
		if ((voice != null) && clan.getOnlineMembers(0).stream().anyMatch(PhantomCompanionManager::living))
		{
			clan.broadcastCSToOnlineMembers(new CreatureSay(voice, ChatType.CLAN, voice.getName(), PhantomSpeech.line(line)), voice);
		}
	}

	/** Дорога к месту, где стоит глава: через открытые ворота даром, через целые — с платой. */
	static PhantomFortPath trail(Battle battle, Location to, Location from)
	{
		return new PhantomFortPath(GROUND, shut(battle), PhantomFortPath.around(GROUND, to.getX(), to.getY(), to.getZ(), 40, 60), battle.fort.getFlagPole().getX(), battle.fort.getFlagPole().getY(), RADIUS, (x, y, z) -> Math.hypot(x - from.getX(), y - from.getY()) < 200);
	}

	/** Дорога к своим из любого места форта. */
	static PhantomFortPath home(Battle battle, Location to)
	{
		final Creature pole = battle.fort.getFlagPole();
		return new PhantomFortPath(GROUND, shut(battle), PhantomFortPath.around(GROUND, to.getX(), to.getY(), to.getZ(), 60, 60), pole.getX(), pole.getY(), Math.max(FAR, (int) Math.hypot(to.getX() - pole.getX(), to.getY() - pole.getY()) + 300), (x, y, z) -> false);
	}

	/** Двери, которые сейчас закрыты. */
	private static List<Shut> shut(Battle battle)
	{
		return battle.roads.doors().entrySet().stream().filter(one -> !one.getKey().isDead() && !one.getKey().isOpen()).map(Map.Entry::getValue).toList();
	}

	/** Живой глава в пати пешек не состоит, поэтому лечит и поднимает его ближайший лекарь войска — как по приказу. */
	private void nurse(Player player, Player head)
	{
		if ((head == null) || !PhantomCompanionManager.living(head) || (!head.isDead() && (head.getCurrentHpPercent() >= NURSE)))
		{
			return;
		}
		final Player nurse = _soldiers.keySet().stream().map(World::getPlayer).filter(one -> (one != null) && !one.isDead() && (one.getClan() == head.getClan()) && (PhantomFortHost.arm(one) == PhantomFortTactics.Arm.HEALER)).min(Comparator.comparingDouble(head::calculateDistance2D)).orElse(null);
		if ((nurse == player) && (player.calculateDistance2D(head) <= SHOOT))
		{
			PhantomSupport.orderHeal(player, head);
		}
	}

	/** Живой глава рядом с войском до выхода: саппорты бафают и его. */
	private static boolean greet(Player player, Player head, long now)
	{
		return (head != null) && PhantomCompanionManager.living(head) && !head.isDead() && !player.isInCombat() && (player.calculateDistance2D(head) <= SHOOT) && PhantomSupport.visit(player, List.of(head), now);
	}

	/**
	 * За живым главой: бить того, кого бьёт он, и держаться рядом.
	 * @return {@code false} — дороги к нему нет: дальше как без слова
	 */
	private boolean follow(Battle battle, Player player, Soldier soldier, PhantomFortHost host, Player head, boolean healer, long now)
	{
		if (!healer && head.isInCombat() && (head.getTarget() instanceof Defender guard) && !guard.isDead() && guard.isAutoAttackable(player) && near(player, guard, SHOOT) && strike(player, soldier, guard, now))
		{
			return true;
		}
		if (near(player, head, POST))
		{
			soldier.fighter.movedAt = now;
			return true;
		}
		if (near(player, head, LEG) && walkable(player, head.getX(), head.getY(), head.getZ()))
		{
			run(player, new Location(head.getX(), head.getY(), head.getZ()));
			return true;
		}
		final PhantomFortPath trail = host.trail(head, now);
		if ((trail == null) || (left(trail, player) < 0))
		{
			return false;
		}
		march(battle, player, soldier, trail, POST, now);
		return true;
	}

	// ---------- Дорога ----------

	private static boolean walkable(Player player, int x, int y, int z)
	{
		return GeoEngine.getInstance().canMoveToTarget(player.getX(), player.getY(), player.getZ(), x, y, z, 0);
	}

	private static void run(Player player, Location to)
	{
		player.setRunning();
		player.getAI().setIntentionMoveTo(to);
	}

	/**
	 * По дороге форта, ломая ворота на ней. Сквозь стены не телепортирует: застрявший переставляется только на саму дорогу и только до ближайшей закрытой двери.
	 * @param stop ближе этого к цели стоит
	 */
	private void march(Battle battle, Player player, Soldier soldier, PhantomFortPath road, int stop, long now)
	{
		final PhantomSiege.Fighter fighter = soldier.fighter;
		if ((now - soldier.marchedAt) > (STUCK / 3))
		{
			// Дрался или стоял, а не застрял: счёт сначала.
			fighter.movedAt = now;
		}
		soldier.marchedAt = now;
		final int left = road == null ? -1 : road.left(player.getX(), player.getY(), player.getZ(), GROUND);
		if (left < 0)
		{
			soldier.why = "no road";
			// Унесло туда, откуда дороги нет: назад к своим.
			if ((now - fighter.movedAt) > STUCK)
			{
				fighter.movedAt = now;
				player.getAI().setIntentionActive();
				player.teleToLocation(home(battle, battle.siege.checkIsAttacker(player.getClan())), true);
			}
			return;
		}
		final List<Spot> way = road.walk(player.getX(), player.getY(), player.getZ(), GROUND, LEG);
		if (left <= stop)
		{
			fighter.movedAt = now;
			// Нужна сама цель, а его оттеснили на край клетки: до флагштока оттуда может не хватить.
			if ((stop == 0) && !player.isMoving() && (Math.hypot(player.getX() - way.get(0).x(), player.getY() - way.get(0).y()) > 4))
			{
				run(player, new Location(way.get(0).x(), way.get(0).y(), way.get(0).z()));
			}
			return;
		}
		int clear = way.size();
		Door gate = null;
		Spot side = null;
		for (Map.Entry<Door, Shut> entry : battle.roads.doors().entrySet())
		{
			final Door door = entry.getKey();
			if (door.isDead() || door.isOpen())
			{
				continue;
			}
			int x = player.getX();
			int y = player.getY();
			for (int i = 0; i < clear; i++)
			{
				final Spot step = way.get(i);
				if (entry.getValue().between(x, y, step.x(), step.y(), step.z()))
				{
					gate = door;
					clear = i;
					break;
				}
				x = step.x();
				y = step.y();
			}
		}
		if ((gate != null) && ((clear * PhantomFortPath.CELL) <= GATE_RANGE))
		{
			if (!gate.isShowHp() || !gate.isAutoAttackable(player))
			{
				if (soldier.away && !battle.siege.checkIsAttacker(player.getClan()))
				{
					// После сброса закрылась своя створка. Обычный arrived вернёт отряд в гарнизон.
					soldier.away = false;
				}
				fighter.movedAt = now;
				soldier.why = "door " + gate.getId();
				return;
			}
			if ((soldier.gate != gate) || (soldier.side == null))
			{
				final Spot last = clear == 0 ? new Spot(player.getX(), player.getY(), player.getZ()) : way.get(clear - 1);
				soldier.gate = gate;
				soldier.side = PhantomFortPath.beside(GROUND, shut(battle), last.x(), last.y(), last.z(), gate.getX(), gate.getY());
			}
			side = soldier.side;
			// Намерение «атака» ведёт игрока по прямой, а прямая к середине створки упирается в неё же или в столб ворот. Поэтому до створки — ногами.
			if (batters(player, gate) || (Math.hypot(player.getX() - side.x(), player.getY() - side.y()) <= (PhantomFortPath.CELL / 2)))
			{
				fighter.movedAt = now;
				soldier.why = "gate " + gate.getId();
				PhantomCompanionManager.fight(player, gate);
				return;
			}
			soldier.why = "to gate " + gate.getId();
		}
		else
		{
			soldier.gate = null;
			soldier.side = null;
			soldier.why = "runs";
		}
		if (Math.hypot(player.getX() - soldier.x, player.getY() - soldier.y) > 40)
		{
			soldier.x = player.getX();
			soldier.y = player.getY();
			fighter.movedAt = now;
		}
		else if ((now - fighter.movedAt) > STUCK)
		{
			// Не дальше закрытой двери.
			final Spot step = clear > 8 ? way.get(8) : side != null ? side : way.get(Math.max(0, clear - 1));
			fighter.movedAt = now;
			soldier.leg = null;
			player.getAI().setIntentionActive();
			player.teleToLocation(new Location(step.x(), step.y(), step.z()), false);
			return;
		}
		if (player.isMoving() && (soldier.leg != null) && (Math.hypot(player.getX() - soldier.leg.x(), player.getY() - soldier.leg.y()) > 200))
		{
			return;
		}
		if ((side != null) && ((clear < 2) || walkable(player, side.x(), side.y(), side.z())))
		{
			soldier.leg = side;
			run(player, new Location(side.x(), side.y(), side.z()));
			return;
		}
		soldier.leg = way.get(farthest(player, way, clear));
		run(player, new Location(soldier.leg.x(), soldier.leg.y(), soldier.leg.z()));
	}

	/** Самая дальняя клетка дороги, до которой можно бежать по прямой. На повороте далеко не видно, и там смотрят каждую клетку: по две за тик дорога на крышу занимала около двух минут. Нулевая клетка — та, где он стоит. */
	private static int farthest(Player player, List<Spot> way, int clear)
	{
		for (int part = 8; part > 1; part--)
		{
			final int i = ((clear - 1) * part) / 8;
			if ((i > 1) && walkable(player, way.get(i).x(), way.get(i).y(), way.get(i).z()))
			{
				return i;
			}
		}
		for (int i = Math.max(1, (clear - 1) / 8); (i > 0) && (i < clear); i--)
		{
			if (walkable(player, way.get(i).x(), way.get(i).y(), way.get(i).z()))
			{
				return i;
			}
		}
		return Math.min(1, clear - 1);
	}

	/** Бьёт створку с места: маг — умением, остальные — когда достаёт оружие. */
	private static boolean batters(Player player, Door gate)
	{
		return PhantomCompanionManager.inReach(player, gate, player.getPhysicalAttackRange()) || (PhantomHunterOutfit.isCaster(player) && !PhantomHunterOutfit.outOfMana(player));
	}

	/** Сколько целых ворот на его дороге. */
	static int gates(Battle battle, PhantomFortPath road, Player player)
	{
		final List<Shut> shut = shut(battle);
		int gates = 0;
		int x = player.getX();
		int y = player.getY();
		for (Spot step : road == null ? List.<Spot> of() : road.walk(x, y, player.getZ(), GROUND, WHOLE))
		{
			final int fromX = x;
			final int fromY = y;
			gates += shut.stream().filter(door -> door.between(fromX, fromY, step.x(), step.y(), step.z())).count();
			x = step.x();
			y = step.y();
		}
		return gates;
	}

	/** Дорога к командиру заново: какие ворота уже открыты, а какие встали снова. */
	static void anew(Battle battle, Npc commander, Location from)
	{
		final Creature pole = battle.fort.getFlagPole();
		final PhantomFortPath road = new PhantomFortPath(GROUND, shut(battle), PhantomFortPath.around(GROUND, commander.getX(), commander.getY(), commander.getZ(), 40, 60), pole.getX(), pole.getY(), RADIUS, (x, y, z) -> Math.hypot(x - from.getX(), y - from.getY()) < 200);
		if (road.entry() != null)
		{
			battle.roads.commanders().put(commander.getId(), road);
		}
	}

	// ---------- Флаг ----------

	static boolean carries(Player player)
	{
		return player.isCombatFlagEquipped() && (player.getInventory().getItemByItemId(FLAG) != null);
	}

	private void pick(Battle battle, Roads roads, Player player, Soldier soldier, long now)
	{
		Item flag = null;
		for (CombatFlag one : FortSiegeManager.getInstance().getFlagList(battle.fort.getResidenceId()))
		{
			final Item item = one.getCombatFlagInstance();
			if ((item != null) && item.isSpawned() && ((flag == null) || (player.calculateDistance2D(item) < player.calculateDistance2D(flag))))
			{
				flag = item;
			}
		}
		if ((flag == null) || (player.calculateDistance3D(flag) > 400) || !walkable(player, flag.getX(), flag.getY(), flag.getZ()))
		{
			march(battle, player, soldier, roads.flags(), flag == null ? POST : 0, now);
			return;
		}
		if (player.calculateDistance2D(flag) > PICK_UP)
		{
			run(player, new Location(flag.getX(), flag.getY(), flag.getZ()));
			return;
		}
		if (player.isMounted())
		{
			player.dismount();
		}
		arms(player);
		player.doPickupItem(flag);
		if (carries(player))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": " + player.getName() + " takes the flag.");
		}
		else
		{
			failed(battle, player, soldier, "take the flag", ", bag " + player.getInventory().getSize() + "/" + player.getInventoryLimit(), now);
		}
	}

	private static void failed(Battle battle, Player player, Soldier soldier, String what, String why, long now)
	{
		if ((now - soldier.failedAt) >= REPORT)
		{
			soldier.failedAt = now;
			LOGGER.info(PhantomFort.class.getSimpleName() + ": " + battle.name + ": " + player.getName() + " could not " + what + why + ".");
		}
	}

	private void plant(Battle battle, Player player, Soldier soldier, Creature pole, long now)
	{
		final Skill skill = player.getKnownSkill(FLAG_DISPLAY);
		player.setTarget(pole);
		final boolean ok = (skill != null) && !player.isSkillDisabled(skill) && PhantomCompat.useMagic(player, skill, false, true);
		if (ok)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + battle.name + ": " + player.getName() + " plants the flag.");
		}
		else if ((skill == null) || !player.isSkillDisabled(skill))
		{
			failed(battle, player, soldier, "plant the flag", ": distance " + (int) player.calculateDistance2D(pole) + ", z " + player.getZ() + "/" + pole.getZ() + ", skill " + (skill != null), now);
		}
	}

	/** Флаг встаёт в руки вместо оружия и пропадает вместе с боем: своё запомнить раньше, чем взять чужое. */
	private void arms(Player player)
	{
		if (!_flagged.add(player.getObjectId()))
		{
			return;
		}
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		final Item shield = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		player.getVariables().set(ARMS_VARIABLE, (weapon == null ? 0 : weapon.getObjectId()) + ";" + ((shield == null) || !shield.isArmor() ? 0 : shield.getObjectId()));
		ThreadPool.execute(() -> player.getVariables().storeMe());
	}

	private void rearm(Player player)
	{
		_flagged.remove(player.getObjectId());
		final String[] saved = player.getVariables().getString(ARMS_VARIABLE, "").split(";");
		player.getVariables().remove(ARMS_VARIABLE);
		final Inventory bag = player.getInventory();
		if ((saved.length != 2) || (bag.getPaperdollItem(Inventory.PAPERDOLL_RHAND) != null))
		{
			return;
		}
		for (String id : saved)
		{
			final Item item = bag.getItemByObjectId(Integer.parseInt(id));
			if ((item != null) && !item.isEquipped())
			{
				bag.equipItem(item);
			}
		}
		PhantomCompat.refreshExpertisePenalty(player);
		PhantomHunterOutfit.syncShots(player);
		player.broadcastUserInfo();
	}

	/** Отдать флаг: в бою он вернётся на своё место, без боя пропадёт. */
	private void drop(Player player)
	{
		if (player.isCastingNow())
		{
			player.abortCast();
		}
		for (Fort fort : FortManager.getInstance().getForts())
		{
			FortSiegeManager.getInstance().dropCombatFlag(player, fort.getResidenceId());
		}
		// Флаг из прошлой жизни сервера: ни один форт его уже не знает.
		final Item flag = player.getInventory().getItemByItemId(FLAG);
		if (flag != null)
		{
			player.getInventory().unEquipItemInSlot(Inventory.PAPERDOLL_RHAND);
			player.destroyItem(ItemProcessType.DESTROY, flag, null, true);
			player.setCombatFlagEquipped(false);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " gives the flag up.");
	}

	/** Кто брал флаг: вышел из боя любым способом — флага у него нет, а своё оружие снова в руках. */
	private void disarm()
	{
		for (int id : _flagged)
		{
			final Player player = World.getPlayer(id);
			if (player == null)
			{
				// Вышел: флаг снял сам Mobius, оружие вернёт restored().
				_flagged.remove(id);
				continue;
			}
			if (PhantomFortModel.drops(carries(player), battleOf(player) != null, player.isClanLeader()))
			{
				drop(player);
			}
			if (!carries(player) && !player.isDead())
			{
				rearm(player);
			}
		}
	}

	/** Охотник вошёл в мир: сервер мог упасть посреди боя, а флаг остаться в сумке. */
	void restored(Player player)
	{
		if (player.getInventory().getItemByItemId(FLAG) != null)
		{
			drop(player);
		}
		if (player.getVariables().hasVariable(ARMS_VARIABLE))
		{
			rearm(player);
		}
	}

	// ---------- Клан пешек идёт сам ----------

	private void campaign(long now)
	{
		if ((_trip != null) || (now < _nextLook) || !PhantomHuntersConfig.HUNTER_CLANS)
		{
			return;
		}
		_nextLook = now + LOOK;
		final int forts = (int) FortManager.getInstance().getForts().stream().filter(fort -> fort.getSiege().isInProgress() || !fort.getSiege().getAttackerClans().isEmpty()).count();
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		if (!PhantomFortModel.open(forts, castles(now), lands(now), variables.getLong(NEXT_VARIABLE, 0), now))
		{
			return;
		}
		final List<Clan> clans = new ArrayList<>(ClanTable.getInstance().getClans());
		clans.removeIf(clan -> !PhantomHunterClans.isHunterClan(clan));
		Collections.shuffle(clans);
		clans.sort(Comparator.comparingInt(clan -> PhantomClanTemper.siegeRank(PhantomClanTemper.of(clan))));
		final Map<No, Integer> refusals = new EnumMap<>(No.class);
		for (Clan clan : clans)
		{
			final No no = PhantomFortModel.refusal(side(clan, now), now);
			if (no != null)
			{
				refusals.merge(no, 1, Integer::sum);
				continue;
			}
			final Player leader = head(clan);
			final Map<Integer, Npc> merchants = merchants();
			final Target target = PhantomFortModel.choose(targets(clan, leader, merchants), PhantomHuntersConfig.HUNTER_FORTS_PLAYER_OWNED);
			if (target == null)
			{
				LOGGER.info(getClass().getSimpleName() + ": clan " + clan.getName() + " finds no fortress to attack.");
				return;
			}
			final Npc merchant = merchants.get(target.id());
			if ((spare(leader) - PhantomFares.ticket(leader, merchant.getLocation())) < PhantomFortModel.FEE)
			{
				refusals.merge(No.MONEY, 1, Integer::sum);
				continue;
			}
			final Fort fort = FortManager.getInstance().getFortById(target.id());
			_trip = new Trip(clan, leader, fort, merchant, now + TRIP);
			LOGGER.info(getClass().getSimpleName() + ": " + leader.getName() + " goes to register clan " + clan.getName() + " (" + clan.getLevel() + ") for " + fort.getName() + ".");
			return;
		}
		LOGGER.info(getClass().getSimpleName() + ": no clan goes for a fortress: " + refusals + ".");
	}

	private static boolean castles(long now)
	{
		for (Castle castle : CastleManager.getInstance().getCastles())
		{
			final Siege siege = castle.getSiege();
			final long left = siege == null ? 0 : siege.getSiegeDate().getTimeInMillis() - now;
			if ((siege != null) && (siege.isInProgress() || ((left > 0) && (left < CASTLE_GAP))))
			{
				return true;
			}
		}
		return false;
	}

	/** Торговец не записывает с двух часов до битвы за земли и до её конца (FortSiege.addAttacker): главе незачем туда и ехать. */
	private static boolean lands(long now)
	{
		final TerritoryWarManager war = TerritoryWarManager.getInstance();
		return now < war.getTWStartTimeInMillis() ? war.isRegistrationOver() : war.isTWChannelOpen();
	}

	private static Side side(Clan clan, long now)
	{
		final Player leader = head(clan);
		final boolean ready = (leader != null) && !PhantomCompanionManager.living(leader) && free(leader, now);
		final List<Player> core = new ArrayList<>();
		if (ready)
		{
			for (Player member : clan.getOnlineMembers(0))
			{
				if ((member != leader) && (member.getLevel() >= PhantomFortModel.CORE) && !PhantomCompanionManager.living(member) && free(member, now))
				{
					core.add(member);
				}
			}
		}
		final boolean crew = (core.size() >= (PhantomFortModel.CREW - 1)) && ((PhantomClanPack.crew(PhantomPartyRoster.kindOf(leader), candidates(core), PhantomFortModel.CREW, PhantomSupport.townBuffer()).size() + 1) >= PhantomFortModel.CREW);
		final boolean dream = PhantomDreams.wants(leader, PhantomDreamModel.Kind.CASTLE);
		return new Side(PhantomClanFate.closing(clan), clan.getLevel(), FortSiegeManager.getInstance().getSiegeClanMinLevel(), clan.getCastleId() != 0, clan.getFortId() != 0, PhantomSiege.soon(clan, now), PhantomClanTemper.besieges(PhantomClanTemper.of(clan), dream), GlobalVariablesManager.getInstance().getLong(LAST_VARIABLE + clan.getId(), 0), ready, leader == null ? 0 : leader.getLevel(), crew, leader == null ? 0 : spare(leader));
	}

	private static boolean free(Player player, long now)
	{
		return PhantomHunterManager.getInstance().sortieFree(player, now) || PhantomHunterManager.getInstance().festive(player, now);
	}

	/** Свободные деньги: сосы и дорога на свой спот — отдельно. */
	private static long spare(Player player)
	{
		return PhantomHunterOutfit.buyBudget(player);
	}

	/** Торговцы, что стоят сейчас: форт → торговец. */
	private static Map<Integer, Npc> merchants()
	{
		final Map<Integer, Npc> merchants = new HashMap<>();
		for (WorldObject object : World.getVisibleObjects())
		{
			if ((object instanceof Npc npc) && MERCHANTS.contains(npc.getId()) && npc.isSpawned() && !npc.isDecayed() && (npc.getInstanceId() == 0) && (npc.getFort() != null))
			{
				merchants.put(npc.getFort().getResidenceId(), npc);
			}
		}
		return merchants;
	}

	private static List<Target> targets(Clan clan, Player leader, Map<Integer, Npc> merchants)
	{
		final List<Target> targets = new ArrayList<>();
		for (Fort fort : FortManager.getInstance().getForts())
		{
			final Clan owner = fort.getOwnerClan();
			final boolean living = (owner != null) && PhantomClanPower.hasLiving(owner);
			final boolean free = !fort.getSiege().isInProgress() && fort.getSiege().getAttackerClans().isEmpty() && merchants.containsKey(fort.getResidenceId());
			final int rebels = fort.getTimeTillRebelArmy();
			targets.add(new Target(fort.getResidenceId(), fort.getFortType() == 0, free, (owner != null) && ((owner == clan) || PhantomClanPower.allied(owner, clan)), living, living && home(owner), (rebels > 0) && (rebels <= 7200), (owner != null) && (clan.isAtWarWith(owner.getId()) || owner.isAtWarWith(clan.getId())), leader.calculateDistance2D(fort.getFlagPole())));
		}
		return targets;
	}

	/** Хозяин в игре: глава, если он живой, а у клана с главой-пешкой — любой живой. */
	private static boolean home(Clan owner)
	{
		final Player head = head(owner);
		if ((owner.getLeader() != null) && (PhantomData.getInstance().getTemplate(owner.getLeader().getName()) == null))
		{
			return head != null;
		}
		return owner.getOnlineMembers(0).stream().anyMatch(PhantomCompanionManager::living);
	}

	/** Форт живого клана трогают, только пока хозяин в игре; ничей и форт пешек — всегда. */
	private static boolean mayAttack(Fort fort)
	{
		final Clan owner = fort.getOwnerClan();
		return (owner == null) || !PhantomClanPower.hasLiving(owner) || (PhantomHuntersConfig.HUNTER_FORTS_PLAYER_OWNED && home(owner));
	}

	/** Хозяин ушёл до боя: кланы пешек снимают запись, взнос остаётся у торговца. Клан, где есть живой, решает сам. Там база, поэтому не в общем тике. */
	private void withdraw(FortSiege siege)
	{
		for (SiegeClan one : List.copyOf(siege.getAttackerClans()))
		{
			final Clan clan = ClanTable.getInstance().getClan(one.getClanId());
			if ((clan != null) && !PhantomClanPower.hasLiving(clan))
			{
				siege.removeAttacker(clan);
				LOGGER.info(getClass().getSimpleName() + ": clan " + clan.getName() + " does not go for " + siege.getFort().getName() + ": the owner is not in the game.");
			}
		}
	}

	/** Глава едет к торговцу. @return занят дорогой */
	private boolean travel(Trip trip, long now)
	{
		final Player leader = trip.leader;
		if (trip.asked)
		{
			return true;
		}
		if ((now > trip.until) || !enabled() || leader.isDead() || !leader.isOnline() || !leader.isClanLeader() || (leader.getClan() != trip.clan) || leader.isInParty() || PhantomClanFate.closing(trip.clan) || !trip.merchant.isSpawned() || !trip.fort.getSiege().getAttackerClans().isEmpty() || !mayAttack(trip.fort))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + leader.getName() + " did not register for " + trip.fort.getName() + ".");
			_trip = null;
			return false;
		}
		if (leader.isInCombat() || leader.isTeleporting() || leader.isCastingNow())
		{
			return leader.isTeleporting();
		}
		if (leader.isSitting())
		{
			leader.standUp();
			return true;
		}
		if (leader.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(leader);
		}
		final Location at = trip.merchant.getLocation();
		final double distance = leader.calculateDistance2D(at);
		if (distance > FAR)
		{
			if (!PhantomHunterManager.payTrip(leader, at))
			{
				LOGGER.info(getClass().getSimpleName() + ": " + leader.getName() + " cannot pay the way to " + trip.fort.getName() + ".");
				_trip = null;
				return false;
			}
			leader.getAI().setIntentionActive();
			leader.teleToLocation(aside(at), false);
			return true;
		}
		if ((distance > (Npc.INTERACTION_DISTANCE - 100)) && ((trip.until - now) > (TRIP / 4)))
		{
			if (!leader.isMoving())
			{
				leader.setRunning();
				PhantomHunterManager.runTo(leader, at);
			}
			return true;
		}
		if (distance > (Npc.INTERACTION_DISTANCE - 100))
		{
			// Ногами не дошёл: рядом с торговцем, туда же, куда привёл бы телепорт.
			leader.getAI().setIntentionActive();
			leader.teleToLocation(aside(at), false);
			return true;
		}
		trip.asked = true;
		ThreadPool.execute(() -> register(trip));
		return true;
	}

	private static Location aside(Location at)
	{
		for (int side = 0; side < 8; side++)
		{
			final int x = at.getX() + (int) (Math.cos((side * Math.PI) / 4) * 100);
			final int y = at.getY() + (int) (Math.sin((side * Math.PI) / 4) * 100);
			final int z = GeoEngine.getInstance().getHeight(x, y, at.getZ());
			if (GeoEngine.getInstance().canMoveToTarget(at.getX(), at.getY(), at.getZ(), x, y, z, 0))
			{
				return new Location(x, y, z);
			}
		}
		return at;
	}

	/** Запись у самого торговца, событием его скрипта: уровень клана, замок, права, повстанцы, битвы за земли и взнос — его проверки. Там база, поэтому не в общем тике. */
	private void register(Trip trip)
	{
		try
		{
			final long before = trip.leader.getAdena();
			// Дорога заняла до десяти минут: хозяин мог выйти, а торговец об этом правиле не знает и взнос не вернёт.
			final boolean ok = mayAttack(trip.fort) && ask(trip.merchant, trip.leader, trip.fort);
			final long now = System.currentTimeMillis();
			LOGGER.info(getClass().getSimpleName() + ": clan " + trip.clan.getName() + (ok ? " is registered for " : " is refused at ") + trip.fort.getName() + ", " + trip.leader.getName() + " paid " + (before - trip.leader.getAdena()) + ".");
			// Отказали — этот клан тоже отдыхает: иначе глава ездил бы сюда каждые десять минут.
			final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
			variables.set(LAST_VARIABLE + trip.clan.getId(), now);
			if (!ok)
			{
				return;
			}
			variables.set(NEXT_VARIABLE, PhantomFortModel.next(now, Rnd.nextDouble()));
			PhantomGlobals.save(NEXT_VARIABLE);
			final String when = new java.text.SimpleDateFormat("HH:mm").format(trip.fort.getSiege().getSiegeDate().getTime());
			PhantomNews.post("siege_register", PhantomSiege.en() ? "Clan " + trip.clan.getName() + " goes for " + trip.fort.getName() + " Fortress, the battle is at " + when + "." : "Клан " + trip.clan.getName() + " идёт на форт " + trip.fort.getName() + ": бой в " + when + ".", trip.leader.getName(), trip.leader);
			say(trip.clan, "ты записал клан на бой за форт " + trip.fort.getName() + ", начало в " + when + ". Скажи клану", PhantomSpeech.format("записал нас на форт %s, бой в %s. кто со мной?", trip.fort.getName(), when));
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + e, e);
		}
		finally
		{
			_trip = null;
		}
	}

	/** @return записан */
	static boolean ask(Npc merchant, Player leader, Fort fort)
	{
		final Quest script = ScriptManager.getInstance().getScript("FortressSiegeManager");
		if (script == null)
		{
			return false;
		}
		script.notifyEvent("register", merchant, leader);
		return fort.getSiege().checkIsAttacker(leader.getClan());
	}

	// ---------- Самопроверка ----------

	/** Бой самопроверки по форту. */
	Battle battle(Fort fort)
	{
		return _battles.get(fort.getResidenceId());
	}

	static Npc merchant(Fort fort)
	{
		return merchants().get(fort.getResidenceId());
	}

	void selfTest(List<Player> hunters)
	{
		if ("FORTLIVE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomFortLive.start();
			return;
		}
		PhantomFortTest.start();
	}

	public static PhantomFort getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomFort INSTANCE = new PhantomFort();
	}
}