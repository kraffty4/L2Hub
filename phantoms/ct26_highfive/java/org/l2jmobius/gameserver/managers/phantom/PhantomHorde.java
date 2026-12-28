// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.*;

import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.*;
import org.l2jmobius.gameserver.entity.actor.*;
import org.l2jmobius.gameserver.entity.actor.instance.Folk;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.zone.*;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.managers.*;
import org.l2jmobius.gameserver.entity.actor.instance.ClanHallDoorman;
import org.l2jmobius.gameserver.entity.actor.instance.ClanHallManager;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncMul;
import org.l2jmobius.gameserver.network.serverpackets.ExShowScreenMessage;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/** Марш, занятие города и освобождение. Мир меняет один отдельный обработчик, не общий тик пешек. */
public final class PhantomHorde
{
	private static final Logger LOG = Logger.getLogger(PhantomHorde.class.getName());
	/** Рядом с другими файлами мира: вайп и смена мира убирают из log всё L2Hub*. */
	private static final Path FILE = Path.of("log","L2HubHorde.properties");
	private static final Set<ZoneType> QUIET = ConcurrentHashMap.newKeySet();
	private static final Map<City,List<PhantomHordeTribes.Tribe>> GROUPS = new EnumMap<>(City.class);
	private static final Map<City,int[][]> ROADS = new EnumMap<>(City.class);
	private static final Map<City,Integer> TURN = new EnumMap<>(City.class);
	private static final String[] BEARING = {"восток","юго-восток","юг","юго-запад","запад","северо-запад","север","северо-восток"};
	private static final String[] COMPASS = {"east","southeast","south","southwest","west","northwest","north","northeast"};
	private static volatile PhantomHorde _run;
	private static PhantomHorde _waiting;
	/** Закончилась, пока сервер стоял: осталось вернуть увезённые лавки. */
	private static PhantomHorde _homeward;
	private static long _homeUntil;
	/** Сколько ждать, пока автономные лавки войдут в мир после старта, мс. */
	private static final long HOMEWARD = 600000;
	private static long _resume;
	private static volatile long _next;
	private static Player _request;
	private static final Map<City,String> PREVIOUS = new EnumMap<>(City.class);
	private static long _lastCheck;
	private static final Set<Player> RELEASE = ConcurrentHashMap.newKeySet();

	private enum City
	{
		GLUDIO(11027, "Gludio", "Глудио", -12672, 122776, -3116, "DION", "Gludio Castle Town", "guldiocastle_town_peace", "Gludio"),
		DION(11028, "Dion", "Дион", 15670, 142983, -2705, "GLUDIO", "Dion Castle Town", "dion_town_peace", "Dion"),
		GIRAN(11020, "Giran", "Гиран", 83400, 147943, -3404, "DION", "Giran Castle Town", "giran_town_peace", "Giran"),
		OREN(11029, "Oren", "Орен", 82956, 53162, -1495, "GIRAN", "Oren Castle Town", "oren_town_peace", "Oren"),
		HEINE(11034, "Heine", "Хейн", 111455, 219400, -3544, "GIRAN", "Heine Town", "heiness_peace", "Innadril"),
		ADEN(11031, "Aden", "Аден", 146783, 25808, -2008, "OREN", "Aden Castle Town", "aden_town_peace", "Aden"),
		GODDARD(11032, "Goddard", "Годдард", 148024, -55281, -2728, "RUNE", "Goddard Town", "godad_peace", "Goddard"),
		RUNE(11033, "Rune", "Руна", 43835, -47749, -792, "GODDARD", "Rune Town", "rune_peace", "Rune"),
		SCHUTTGART(11035, "Schuttgart", "Шутгарт", 87126, -143520, -1288, "GODDARD", "Town of Schuttgart", "schuttgart_peace", "Schuttgart");

		final int zone, x, y, z;
		final String en, ru, refuge, region, peace, castle;

		City(int id, String name, String local, int cx, int cy, int cz, String to, String mapName, String prefix, String castleName)
		{
			zone = id;
			en = name;
			ru = local;
			x = cx;
			y = cy;
			z = cz;
			refuge = to;
			region = mapName;
			peace = prefix;
			castle = castleName;
		}

		City shelter()
		{
			return valueOf(refuge);
		}

		Location safe()
		{
			final City to = shelter();
			return new Location(to.x, to.y, to.z);
		}

		String label()
		{
			return text(ru,en);
		}
	}

	private final City _city;
	private final ZoneType _zone;
	private final PhantomHordeModel _state;
	private final Location[] _road;
	private final List<Raider> _army = new CopyOnWriteArrayList<>();
	private final Map<Folk, Home> _folk = new IdentityHashMap<>();
	/** Чья лавка откуда уехала: номер персонажа и прежнее место. Хранится в файле похода. */
	private final Map<Integer, Location> _stalls = new ConcurrentHashMap<>();
	private final Set<Player> _guards = ConcurrentHashMap.newKeySet();
	private final Set<Player> _buyers = ConcurrentHashMap.newKeySet();
	private final Set<Player> _paid = ConcurrentHashMap.newKeySet();
	private final Set<String> _names = new LinkedHashSet<>();
	private final Map<Integer, Long> _noticed = new HashMap<>();
	private final Set<Integer> _scared = new HashSet<>();
	private volatile boolean _occupied;
	private volatile boolean _ending;
	private volatile int _left;
	private final Map<Integer, Long> _rest = new ConcurrentHashMap<>();
	private int _round;
	private long _warn;
	private long _wave;
	private long _scan;
	private boolean _assembled;
	private String _last = "";
	private volatile boolean _dirty;
	private volatile List<Location> _places;

	private record Home(Location place, boolean fixed, boolean walks) {}

	private PhantomHorde(PhantomHordeModel state)
	{
		_state = state;
		_city = City.valueOf(state.town.toUpperCase(Locale.ROOT));
		if ((state.forms == null) && !GROUPS.getOrDefault(_city, List.of()).isEmpty())
		{
			// Старый снимок хранит только номера выживших.
			state.deploy(GROUPS.get(_city).getFirst());
		}
		_zone = Objects.requireNonNull(ZoneManager.getInstance().getZoneById(_city.zone));
		// У завершённого похода может остаться только список лавок для возврата, даже без дороги.
		final int[][] points = ROADS.getOrDefault(_city, new int[0][]);
		_road = Arrays.stream(points, Math.max(0, points.length - state.points), points.length).map(x -> new Location(x[0], x[1], x[2])).toArray(Location[]::new);
		_left = state.left();
	}

	private static String text(String ru, String en)
	{
		return PhantomSpeech.en() ? en : ru;
	}

	/** Только обычные наземные спавны открытого мира. Мы запоминаем тип и вес, сами спавны не перемещаем. */
	private static void census()
	{
		if (!GROUPS.isEmpty())
		{
			return;
		}
		final List<PhantomHordeTribes.Site> sites = new ArrayList<>();
		final int generic = NpcData.getInstance().getGenericClanId();
		for (var entries : SpawnTable.getInstance().getSpawnTable().values())
		{
			for (var spawn : entries)
			{
				if (!(spawn.getLastSpawn() instanceof Monster mob) || (mob.getInstanceId() != 0) || mob.isRaid() || mob.isRaidMinion() || (mob.getLeader() != null) || mob.isFlying())
				{
					continue;
				}
				final var t = spawn.getTemplate();
				if (!"Monster".equals(t.getType()) || t.isQuestMonster() || t.isUndying() || (t.getExp() <= 0) || t.getName().toLowerCase(Locale.ROOT).contains("chest"))
				{
					continue;
				}
				final String clan = t.getClans() == null ? "" : t.getClans().stream().filter(id -> id != generic).sorted().map(String::valueOf).findFirst().orElse("");
				// После старта в Spawn уже лежит случайная точка территории или сдвиг от исходного места.
				final var area = spawn.getSpawnTerritory();
				final Location home = (area != null) ? area.getCenterPoint() : spawn.getSpawnLocation();
				final int x = (home != null) ? home.getX() : spawn.getX();
				final int y = (home != null) ? home.getY() : spawn.getY();
				final boolean fallback = (home == null) && (x == 0) && (y == 0);
				sites.add(new PhantomHordeTribes.Site(spawn.getId(),t.getName(),clan,t.getLevel(),t.getBaseHpMax(),spawn.getAmount(),fallback ? mob.getX() : x,fallback ? mob.getY() : y));
			}
		}
		// Караван по-прежнему читает только свои дороги. Для орды подходят и отдельные подходы к старшим городам.
		final var roads = new ArrayList<>(PhantomCaravan.roads(new File("data/L2HubCaravanRoads.xml")));
		roads.addAll(PhantomCaravan.roads(new File("data/L2HubHordeRoads.xml")));
		for (City city : City.values())
		{
			final var tribes = PhantomHordeTribes.around(sites,city.x,city.y);
			GROUPS.put(city,tribes);
			roads.stream().filter(road -> city.region.equals(road.to()) && city.shelter().region.equals(road.from()) && (road.points().length >= 3))
				.findFirst().ifPresent(road -> ROADS.put(city, road.points()));
			LOG.info("Horde: " + city + " " + tribes.stream().map(t -> t.name() + " " + t.level()).toList());
		}
	}

	private static List<City> candidates(String towns)
	{
		return Arrays.stream(towns.split(",")).map(String::trim).map(s -> s.toLowerCase(Locale.ROOT))
			.filter(PhantomHordeModel::knownTown).map(s -> City.valueOf(s.toUpperCase(Locale.ROOT)))
			.filter(city -> ROADS.containsKey(city) && !GROUPS.getOrDefault(city, List.of()).isEmpty()).toList();
	}

	private static Properties rotation(Properties data)
	{
		PREVIOUS.forEach((city,name) -> data.setProperty("previous." + city, name));
		TURN.forEach((city,index) -> data.setProperty("turn." + city, index.toString()));
		return data;
	}

	public static void start()
	{
		PhantomHordePay.start();
		try
		{
			if (HORDE_ENABLED)
			{
				census();
			}
			if (Files.isRegularFile(FILE))
			{
				final Properties data = new Properties();
				try (var stream = Files.newInputStream(FILE))
				{
					data.load(stream);
				}
				_next = Long.parseLong(data.getProperty("next","0"));
				for (City city : City.values())
				{
					PREVIOUS.put(city, data.getProperty("previous." + city, ""));
					TURN.put(city, Integer.parseInt(data.getProperty("turn." + city,"0")));
				}
				if (data.containsKey("town"))
				{
					final var state = PhantomHordeModel.load(data);
					final PhantomHorde saved = new PhantomHorde(state);
					for (int[] row : numbers(data.getProperty("stalls","")))
					{
						saved._stalls.put(row[0], new Location(row[1],row[2],row[3]));
					}
					if (HORDE_ENABLED && (state.left() > 0) && (state.forms != null) && (saved._road.length != 0))
					{
						saved._last = data.getProperty("last","");
						saved._names.addAll(Arrays.stream(data.getProperty("names","").split(",")).filter(s -> !s.isBlank()).toList());
						if (saved.conflict(false))
						{
							_waiting = saved;
						}
						else
						{
							install(saved);
						}
					}
					else
					{
						sendHome(saved);
					}
				}
			}
		}
		catch (Exception e)
		{
			LOG.log(Level.WARNING,"Horde restore",e);
		}
		ThreadPool.scheduleAtFixedRate(PhantomHorde::tick, 5000, 2000);
	}

	/** Орды больше не будет, а лавки стоят в убежище: вернуть, когда войдут в мир. До этого файл не стираем — в нём их адреса. */
	private static void sendHome(PhantomHorde over) throws java.io.IOException
	{
		if (over._stalls.isEmpty())
		{
			write(new Properties());
			return;
		}
		_homeward = over;
		_homeUntil = System.currentTimeMillis() + HOMEWARD;
	}

	/** Увезённые лавки — на свои места. Кого в мире ещё нет, остаётся в списке. */
	private void stallsHome()
	{
		_stalls.entrySet().removeIf(entry ->
		{
			final Player p = World.getPlayer(entry.getKey());
			if (p == null)
			{
				return false;
			}
			if (p.isSpawned() && p.isInStoreMode() && !p.isDead() && (p.getInstanceId() == 0) && (p.calculateDistance3D(refuge(p.getObjectId())) <= 150))
			{
				p.teleToLocation(entry.getValue(),false);
			}
			return true;
		});
	}

	private static List<int[]> numbers(String rows)
	{
		return Arrays.stream(rows.split(",")).filter(s -> !s.isBlank()).map(s -> Arrays.stream(s.trim().split(" ")).mapToInt(Integer::parseInt).toArray()).toList();
	}

	private static void install(PhantomHorde run)
	{
		_run = run;
		PhantomMarketTowns.refuge = run._city.safe();
		PhantomMarketTowns.closed = run._state.town;
		PhantomCaravan.defending = run._guards::contains;
		PhantomCaravan.defence = PhantomHorde::drive;
		PhantomCaravan.blocked = run::blocks;
		try
		{
			if ((run._state.taken > 0) && (run._state.march <= System.currentTimeMillis()))
			{
				run.occupy();
			}
			if (!run._occupied) { run.warn(System.currentTimeMillis()); }
			run.announce(run.status(), "siege_start", "");
		}
		catch (RuntimeException failure)
		{
			run._ending = true;
			throw failure; // Следующий тик выполнит очистку, в том числе после восстановления.
		}
	}

	private static void write(Properties data) throws java.io.IOException
	{
		final Path temp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
		try (var stream = new java.io.FileOutputStream(temp.toFile()))
		{
			rotation(data).store(stream, "High Five");
			stream.getFD().sync();
		}
		Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	private synchronized void save()
	{
		try
		{
			final Properties data = _state.save();
			data.setProperty("last", _last);
			data.setProperty("names", String.join(",",_names));
			data.setProperty("stalls", _stalls.entrySet().stream().map(e -> e.getKey() + " " + e.getValue().getX() + " " + e.getValue().getY() + " " + e.getValue().getZ()).collect(java.util.stream.Collectors.joining(",")));
			write(data);
			_dirty = false;
		}
		catch (java.io.IOException e)
		{
			_dirty = true;
			LOG.log(Level.WARNING,"Horde save",e);
		}
	}

	private boolean blocks(PhantomCaravanModel.Road road)
	{
		return _city.region.equals(road.from()) || _city.region.equals(road.to())
			|| Arrays.stream(road.points()).anyMatch(p -> contains(p[0],p[1],p[2]));
	}

	private boolean crosses(ZoneType fort)
	{
		if (fort == null)
		{
			return false;
		}
		// Участок дороги может пересекать зону между двумя путевыми точками.
		Location start = _road[0];
		for (Location end : _road)
		{
			final int dx = end.getX() - start.getX();
			final int dy = end.getY() - start.getY();
			final int steps = Math.max(1, (int) Math.ceil(Math.hypot(dx,dy) / 128));
			for (int i = 1; i <= steps; i++)
			{
				if (fort.isInsideZone(start.getX() + dx*i/steps, start.getY() + dy*i/steps, start.getZ() + (end.getZ()-start.getZ())*i/steps))
				{
					return true;
				}
			}
			start = end;
		}
		return false;
	}

	private boolean conflict(boolean starting)
	{
		final var castle = CastleManager.getInstance().getCastle(_city.castle);
		return PhantomCaravan.onRoad(this::blocks) || ((castle != null) && castle.getSiege().isInProgress())
			|| FortManager.getInstance().getForts().stream().anyMatch(f -> f.getSiege().isInProgress() && crosses(f.getZone()))
			|| starting && World.getPlayers().stream().anyMatch(p -> in(p) && (p.isOnEvent() || p.isRegisteredOnEvent() || org.l2jmobius.gameserver.managers.world.X10World.inPveEvent(p)));
	}

	/** Сначала возвращаем город осаде. После неё продолжим с теми же живыми номерами. */
	public static synchronized void beforeSiege(String castle, ZoneType fort)
	{
		final PhantomHorde run = _run;
		if ((run != null) && (run._city.castle.equalsIgnoreCase(castle) || run.crosses(fort)))
		{
			try
			{
				run.pause(System.currentTimeMillis());
			}
			catch (Exception e)
			{
				LOG.log(Level.WARNING,"Horde pause",e);
			}
		}
	}

	private synchronized void pause(long now) throws java.io.IOException
	{
		_resume = now + 60000;
		_waiting = this;
		finish(false, now);
	}

	private static synchronized void tick()
	{
		try
		{
			final long now = System.currentTimeMillis();
			PhantomHordePay.tick(now);
			final PhantomHorde over = _homeward;
			if (over != null)
			{
				over.stallsHome();
				if (over._stalls.isEmpty() || (now > _homeUntil))
				{
					_homeward = null;
					if ((_run == null) && (_waiting == null))
					{
						write(new Properties());
					}
				}
			}
			final PhantomHorde run = _run;
			if (run != null)
			{
				if (run._ending || !HORDE_ENABLED || (run._left == 0) || run._state.expired(now, HORDE_DAYS))
				{
					run.finish(run._left == 0, now);
				}
				else if (run.conflict(false))
				{
					run.pause(now);
				}
				else
				{
					run.pulse(now);
				}
				return;
			}
			if (_waiting != null)
			{
				final PhantomHorde saved = _waiting;
				if (!HORDE_ENABLED)
				{
					_waiting = null;
					sendHome(saved);
				}
				else if ((now >= _resume) && !saved.conflict(false))
				{
					final PhantomHorde next = new PhantomHorde(saved._state);
					next._last = saved._last;
					next._round = saved._round;
					next._state.march = now + HORDE_WARNING * 1000L;
					next._names.addAll(saved._names);
					next._stalls.putAll(saved._stalls);
					next.save();
					_waiting = null;
					install(next);
				}
				return;
			}
			if (!HORDE_ENABLED || ((_request == null) && ((now < _next) || (now < _lastCheck) || PhantomNewYear.night(now))))
			{
				return;
			}
			_lastCheck = now + 60000;
			final Player gm = _request;
			_request = null;
			census();
			final var allowed = candidates(HORDE_TOWNS);
			if (allowed.isEmpty())
			{
				if (gm != null) { gm.sendMessage(text("Для разрешённых городов нет подходящих племён или дорог.", "No suitable tribes or roads for the allowed towns.")); }
				return;
			}
			final City city = allowed.get(ThreadLocalRandom.current().nextInt(allowed.size()));
			final String town = city.name().toLowerCase(Locale.ROOT);
			final var tribes = GROUPS.get(city);
			final var probe = new PhantomHordeModel(town, 3, tribes.getFirst().level(), now, HORDE_POINTS);
			probe.deploy(tribes.getFirst());
			final Location rally = new PhantomHorde(probe)._road[0];
			final var pool = PhantomHunterManager.getInstance().views().stream().map(v -> v.player)
				.filter(p -> ready(p) && reachable(p,rally,false)).mapToInt(Player::getLevel).toArray();
			final int turn = PhantomHordeTribes.pick(tribes,TURN.getOrDefault(city,0),PREVIOUS.get(city),pool,HORDE_GAP,HORDE_SIZE);
			if (turn < 0)
			{
				if (gm != null) { gm.sendMessage(text("Не хватает защитников у ворот.", "Too few guards can reach the gate.")); }
				return;
			}
			final var tribe = tribes.get(turn);
			final int available = (int) Arrays.stream(pool).filter(level -> Math.abs(level - tribe.level()) <= HORDE_GAP).count();
			final int count = PhantomHordeModel.strength(available, HORDE_SIZE, HORDE_PER_WAVE, HORDE_MIN, HORDE_COUNT);
			final var plan = new PhantomHordeModel(town, count, tribe.level(), now + HORDE_WARNING * 1000L, HORDE_POINTS);
			plan.deploy(tribe);
			final PhantomHorde next = new PhantomHorde(plan);
			if (next.conflict(true))
			{
				if (gm != null) { gm.sendMessage(text("Дорога занята, в городе осада или идёт событие.", "Road busy, siege or event in town.")); }
				return;
			}
			PREVIOUS.put(city, tribe.name());
			TURN.put(city, turn + 1);
			write(next._state.save());
			install(next);
		}
		catch (Exception e)
		{
			LOG.log(Level.WARNING,"Horde tick",e);
		}
	}

	private static boolean secret(Player p)
	{
		return PhantomManager.getInstance().isSecret(p) || PhantomBiography.hidden(p.getName());
	}

	private String status()
	{
		return ("forest creatures".equals(_state.tribe) ? text("лесные твари", "forest creatures") : _state.tribe) + " (" + text(BEARING[_state.sector],COMPASS[_state.sector]) + ", " + _state.level + ") — " + _city.label() + text(_occupied ? " в руках орды. Осталось врагов " : " под ударом. Врагов ", _occupied ? " occupied. Enemies left " : " under attack. Enemies ") + _left
			+ (_occupied ? text(". Убежище — ", ". Refuge in ") + _city.shelter().label() : text(". Наём .horde hire за ", ". Hire .horde hire for ") + HORDE_PRICE);
	}

	static String news()
	{
		final PhantomHorde run = _run;
		return run == null ? "" : run.status();
	}

	private void announce(String text, String kind, String who)
	{
		LOG.info("Horde: " + text);
		World.broadcastToAllOnlinePlayers(text);
		PhantomHerald.note(kind,text,who);
	}

	private boolean contains(int x, int y, int z)
	{
		return _zone.isInsideZone(x,y,z) || QUIET.stream().anyMatch(q -> q.isInsideZone(x,y,z));
	}

	private boolean in(WorldObject obj)
	{
		return (obj.getInstanceId() == 0) && contains(obj.getX(),obj.getY(),obj.getZ());
	}

	public static boolean suppressed(ZoneType zone)
	{
		return QUIET.contains(zone);
	}

	public static boolean closed(Player p, int x, int y, int z)
	{
		final PhantomHorde run = _run;
		if ((run != null) && run._occupied && run.contains(x,y,z))
		{
			p.sendMessage(run.status());
			return true;
		}
		return false;
	}

	public static void enter(Player p)
	{
		final PhantomHorde run = _run;
		if ((run != null) && run._occupied && run.in(p))
		{
			p.setLocationInvisible(run._city.safe());
			p.sendMessage(run.status());
		}
	}

	public static Location respawn(Creature actor, Location dest)
	{
		final PhantomHorde run = _run;
		if ((run == null) || !run._occupied || (dest == null) || !actor.isPlayer())
		{
			return dest;
		}
		return run.contains(dest.getX(),dest.getY(),dest.getZ()) ? run._city.safe() : dest;
	}

	/** Место на площади убежища. Крыши и дворы, куда с площади не дойти, не годятся: житель там недоступен. */
	private Location refuge(int id)
	{
		if (_places == null)
		{
			final Location at = _city.safe();
			final GeoEngine geo = GeoEngine.getInstance();
			final int floor = geo.getHeight(at.getX(),at.getY(),at.getZ());
			final List<Location> places = new ArrayList<>();
			for (int i = 0; i < (13 * 15); i++)
			{
				final int x = at.getX() + 48 * ((i % 13) - 6);
				final int y = at.getY() + 48 * ((i / 13) - 7);
				final int z = geo.getHeight(x,y,at.getZ());
				if ((Math.abs(z - floor) <= 100) && geo.canMoveToTarget(at.getX(),at.getY(),floor,x,y,z,0))
				{
					places.add(new Location(x,y,z));
				}
			}
			_places = places.isEmpty() ? List.of(at) : List.copyOf(places);
		}
		return _places.get(Math.floorMod(id,_places.size()));
	}

	private void warn(long now)
	{
		if (now < _warn)
		{
			return;
		}
		_warn = now + 15000;
		final long seconds = Math.max(0, (_state.march - now + 999) / 1000);
		final String warning = seconds > 0 ? text("Уходите! До выхода орды " + seconds + " с.", "Leave town! The horde marches in " + seconds + " s.")
			: text("Орда на подходе! Убежище — " + _city.shelter().ru + ".", "The horde is coming! Flee to " + _city.shelter().en + "!");
		for (Player p : World.getPlayers())
		{
			if ((p.getClient() != null) && in(p))
			{
				p.sendPacket(new ExShowScreenMessage(warning, 8000));
			}
		}
	}

	private void evacuate(boolean all)
	{
		for (WorldObject obj : World.getVisibleObjects())
		{
			if ((!(obj instanceof Folk) && !(obj instanceof Player)) || !obj.isSpawned() || !in(obj))
			{
				continue;
			}
			if ((obj instanceof ClanHallDoorman) || (obj instanceof ClanHallManager))
			{
				continue;
			}
			if ((obj instanceof Folk npc) && (all || (npc instanceof org.l2jmobius.gameserver.entity.actor.instance.Merchant)) && !npc.isDead())
			{
				if (!_folk.containsKey(npc))
				{
					npc.getCastle(); // Закрепить налог исходного города до отъезда.
					_folk.put(npc,new Home(new Location(npc),npc.isImmobilized(),npc.isRandomWalkingEnabled()));
				}
				npc.stopMove(null);
				npc.teleToLocation(refuge(npc.getObjectId()),false);
				// При телепорте Npc.onSpawn восстанавливает ходьбу по шаблону.
				npc.setRandomWalking(false);
				npc.setImmobilized(true);
			}
			else if ((obj instanceof Player player) && player.isInStoreMode() && !player.isDead())
			{
				// После обрыва адрес возврата уже может быть записан, а лавка всё ещё в городе.
				if (_stalls.putIfAbsent(player.getObjectId(), new Location(player)) == null)
				{
					_dirty = true;
				}
				player.teleToLocation(refuge(player.getObjectId()),false);
			}
		}
	}

	private Location gate()
	{
		return _road[Math.max(0, _road.length - 3)];
	}

	private void occupy()
	{
		_occupied = true;
		evacuate(true);
		for (Player guard : _guards)
		{
			if (!guard.isDead() && !guard.isTeleporting())
			{
				guard.teleToLocation(gate(), false);
			}
		}
		for (var zone : ZoneManager.getInstance().getAllZones(PeaceZone.class))
		{
			if ((zone.getName() != null) && zone.getName().startsWith(_city.peace) && zone.isEnabled())
			{
				QUIET.add(zone);
				zone.setEnabled(false);
				for (Creature creature : List.copyOf(zone.getCharactersInside()))
				{
					zone.removeCharacter(creature);
				}
			}
		}
		for (Raider unit : _army)
		{
			if (!unit.isDead())
			{
				unit.post();
			}
		}
		LOG.info("Horde: occupied " + _city + ", peace=" + QUIET.size() + ", sheltered=" + _folk.size());
	}

	private synchronized void finish(boolean victory, long now) throws java.io.IOException
	{
		_ending = true;
		if (_militia != null)
		{
			_militia.deleteMe();
		}
		for (Raider unit : _army)
		{
			if (unit.isSpawned())
			{
				unit.deleteMe();
			}
		}
		_occupied = false;
		for (ZoneType zone : QUIET)
		{
			zone.setEnabled(true);
		}
		for (WorldObject obj : World.getVisibleObjects())
		{
			if ((obj instanceof Creature actor) && actor.isSpawned() && in(actor))
			{
				actor.revalidateZone(true);
			}
		}
		QUIET.clear();
		for (var pair : _folk.entrySet())
		{
			final Folk npc = pair.getKey();
			final Home home = pair.getValue();
			if (npc.isSpawned())
			{
				npc.teleToLocation(home.place,false);
				// Телепорт выбирает высоту по геодате и может перенести NPC на другой этаж.
				// Вернём точную позицию и направление, пересчитаем зоны и сообщим координаты игрокам.
				npc.stopMove(home.place);
				npc.setRandomWalking(home.walks);
				npc.setImmobilized(home.fixed);
			}
		}
		stallsHome();
		_stalls.clear();
		// Город отстояли или срок дозора вышел — плата заработана. Осада, выключенный ключ — вернётся нанимателю.
		final boolean served = victory || _state.expired(now, HORDE_DAYS);
		_paid.forEach(guard -> PhantomHordePay.end(guard.getObjectId(), served));
		_paid.clear();
		RELEASE.addAll(_guards);
		_guards.clear();
		for (Player player : _buyers)
		{
			if (player.isOnline())
			{
				player.sendMessage(text("Дозор окончен.", "Watch ended."));
			}
		}
		if (_waiting == this)
		{
			save();
		}
		else
		{
			final Properties data = new Properties();
			_next = now + (HORDE_INTERVAL * 60000L);
			data.setProperty("next",String.valueOf(_next));
			write(data);
		}
		PhantomCaravan.blocked = null;
		PhantomMarketTowns.closed = "";
		PhantomMarketTowns.refuge = null;
		_run = null;
		_names.removeIf(PhantomBiography::hidden);
		if (PhantomBiography.hidden(_last))
		{
			_last = "";
		}
		final String who = !_last.isBlank() ? _last : text("защитники","the defenders");
		final String line = _city.label() + (victory ? text(" снова в безопасности! Последний удар — "," is free! Last blow by ") + who + ". " + String.join(", ",_names.stream().limit(5).toList()) : text(" снова в безопасности. Орда отступила.", " reopened. The horde withdrew."));
		announce(line, victory ? "siege_taken" : "siege_end", _last);
		if (victory)
		{
			final List<PhantomLegendModel.Folk> fighters = new ArrayList<>();
			for (String name : _names)
			{
				final Player player = World.getPlayer(name);
				fighters.add(new PhantomLegendModel.Folk(player == null ? 0 : player.getObjectId(), name, PhantomLegendModel.Role.WINNER));
			}
			PhantomLegends.getInstance().add("horde:" + _state.march, PhantomLegendModel.Kind.SIEGE, now, _city.label(), text("Орда разбита", "The horde fell"), line, text("Дозор", "City watch"), fighters);
		}
		ThreadPool.schedule(() ->
		{
			if (_run == null)
			{
				RELEASE.clear();
				PhantomCaravan.defending = null;
				PhantomCaravan.defence = null;
			}
		},15000);
	}

	/** На узкой дороге место в строю может оказаться за стеной. Сначала проверяем и его, и выход на следующий отрезок. */
	private Location flank(int offset)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final Location start = _road[0];
		final Location next = _road[1];
		for (int dx : new int[]{offset, -offset})
		{
			final int x = start.getX() + dx;
			final int y = start.getY();
			final int z = geo.getHeight(x, y, start.getZ());
			if ((Math.abs(z - start.getZ()) <= 100) && (Math.hypot(next.getX() - x, next.getY() - y) <= 1500) // PhantomPath.SEGMENT
				&& geo.canMoveToTarget(start.getX(), y, start.getZ(), x, y, z, 0)
				&& geo.canMoveToTarget(x, y, z, next.getX(), next.getY(), next.getZ(), 0))
			{
				return new Location(x, y, z);
			}
		}
		return start;
	}

	private final class Raider extends Monster
	{
		final int index;
		int point;
		long progress;
		double previous = Double.MAX_VALUE;

		Raider(int id, int form)
		{
			super(NpcData.getInstance().getTemplate(form));
			index = id;
		}

		void appear(long now, Location start)
		{
			enableMinions(false);
			setMustRewardExpSp(false);
			if (index == _state.size-1)
			{
				addStatFunc(new FuncMul(Stat.MAX_HP, 0x70, this, HORDE_BOSS_HP, null));
				addStatFunc(new FuncMul(Stat.POWER_ATTACK, 0x70, this, HORDE_BOSS_ATTACK, null));
				addStatFunc(new FuncMul(Stat.MAGIC_ATTACK, 0x70, this, HORDE_BOSS_ATTACK, null));
			}
			else if (index >= _state.size/2)
			{
				addStatFunc(new FuncMul(Stat.MAX_HP, 0x70, this, HORDE_SIEGE_HP, null));
			}
			setCurrentHpMp(getMaxHp(),getMaxMp());
			setRandomWalking(false);
			setCanReturnToSpawnPoint(false);
			setTitle(index == _state.size-1 ? text("Полководец","Warlord") : index < _state.size/2 ? text("Авангард","Vanguard") : text("Осадный отряд","Siege corps"));
			spawnMe(start.getX(), start.getY(), start.getZ());
			setRunning();
			progress = now;
			if (_occupied)
			{
				post();
			}
		}

		void post()
		{
			final int size = _road.length;
			point = size - 1;
			final int offset = index == _state.size-1 ? 0 : index % 3;
			final Location loc = _road[Math.max(0,point-offset)];
			teleToLocation(GeoEngine.getInstance().getValidLocation(loc.getX(),loc.getY(),loc.getZ(),loc.getX()+((index % 5)-2)*40,loc.getY()+((index / 5)%5)*40,loc.getZ(),0), false);
		}

		@Override
		public boolean isAggressive()
		{
			return true;
		}

		@Override
		public void addDamageHate(Creature attacker, long damage, long aggroValue)
		{
			// При поиске цели AttackableAI передаёт два нуля. Удар закроет лавку до ближайшего обхода.
			if ((damage == 0) && (aggroValue == 0) && (attacker instanceof Player player) && player.isInStoreMode() && in(player))
			{
				return;
			}
			super.addDamageHate(attacker, damage, aggroValue);
		}

		@Override
		protected void calculateRewards(Creature killer)
		{
			// Именная запись вместо выдачи опыта и предметов за расчистку города.
		}

		@Override
		public boolean doDie(Creature killer)
		{
			if (!super.doDie(killer))
			{
				return false;
			}
			alone();
			lost(this,killer == null ? null : killer.asPlayer());
			return true;
		}

		/** Скрипты вожаков зовут подмогу мимо enableMinions. Она вне похода, с обычной добычей и осталась бы в городе. */
		void alone()
		{
			if (hasMinions() && !getMinionList().getSpawnedMinions().isEmpty())
			{
				getMinionList().onMasterDie(true);
			}
		}

		boolean advance(long now)
		{
			if (isDead() || !isSpawned() || isTeleporting() || (now < (_launch + (index * 1200L))))
			{
				return false;
			}
			if (isInCombat())
			{
				progress = now;
				return false;
			}
			if ((point >= (_road.length - 1)) || in(this) || isInsideZone(ZoneId.PEACE))
			{
				return true;
			}
			final Location goal = _road[point + 1];
			final double distance = calculateDistance3D(goal);
			if (distance < 105)
			{
				point++;
				progress = now;
				previous = Double.MAX_VALUE;
			}
			else if (distance < (previous - 20))
			{
				previous = distance;
				progress = now;
			}
			else if ((now - progress) > 45000)
			{
				// Сломанный переход не переносит колонну мимо защитников.
				LOG.info("Horde: blocked road " + _city + " point=" + point + " unit=" + index);
				progress = now;
				setRunning();
			}
			if (!isMoving() && (point+1 < _road.length))
			{
				getAI().setIntentionMoveTo(_road[point+1]);
			}
			return false;
		}
	}

	private synchronized void lost(Raider unit, Player victor)
	{
		if (_ending || !_state.killed(unit.index))
		{
			return;
		}
		_last = ((victor == null) || secret(victor)) ? "" : victor.getName();
		if (!_last.isEmpty())
		{
			_names.add(_last);
		}
		_left = _state.left();
		save();
		LOG.info("Horde: remaining=" + _left);
	}

	private static PhantomEvents.Drive drive(Player player)
	{
		final PhantomHorde run = _run;
		if (RELEASE.remove(player))
		{
			return PhantomEvents.Drive.DONE;
		}
		if ((run == null) || !run._guards.contains(player))
		{
			return PhantomEvents.Drive.NONE;
		}
		if (player.isDead() || player.isInParty() || player.isOnEvent() || player.isInSiege() || (player.getInstanceId() != 0))
		{
			run.dismiss(player);
			return PhantomEvents.Drive.NONE;
		}
		return PhantomEvents.Drive.FIGHTS;
	}

	private void dismiss(Player player)
	{
		if (player.isDead())
		{
			_rest.put(player.getObjectId(), System.currentTimeMillis() + HORDE_REST * 1000L);
		}
		_guards.remove(player);
		if (_paid.remove(player))
		{
			PhantomHordePay.end(player.getObjectId(), player.isDead());
		}
	}

	private boolean free(Player p)
	{
		final int gap = p.getLevel() - _state.level;
		return (gap >= -Math.min(15,HORDE_GAP + _round)) && (gap <= HORDE_GAP + _round) && !_guards.contains(p)
			&& (_rest.getOrDefault(p.getObjectId(), 0L) <= System.currentTimeMillis()) && ready(p);
	}

	private static boolean ready(Player p)
	{
		return p.isSpawned() && !p.isDead() && !secret(p) && (p.getInstanceId() == 0) && !p.isTeleporting() && !p.isInParty() && !p.isInCombat() && !p.isInStoreMode() && !p.isRegisteredOnEvent() && !p.isInSiege() && !p.isInOlympiadMode() && (p.getKarma() == 0) && !PhantomEvents.getInstance().isBusy(p) && !PhantomFarLife.getInstance().isFar(p) && (PhantomRaid.getInstance().raidOf(p) == null) && PhantomHunterManager.getInstance().isHunting(p);
	}

	private int motive(Player p)
	{
		final var mood = PhantomHunterManager.getInstance().mood(p);
		final int clan = p.getClanId() == 0 ? 0 : 10 + Math.floorMod(p.getClanId(),7);
		final int home = (p.calculateDistance2D(_road[_road.length-1]) < 18000) ? 15 : 0;
		final int temper = mood == PhantomMood.TIRED ? -20 : mood == PhantomMood.RESTLESS ? 12 : 2;
		return clan + home + temper - 25 * Math.abs(p.getLevel() - Math.min(85,_state.level + _round));
	}

	private static boolean reachable(Player p, Location rally, boolean hired)
	{
		return (p.calculateDistance2D(rally) <= 4000) || (!hired && PhantomFares.enabled() && PhantomFares.affords(p,rally));
	}

	/** @return кого поставить в дозор; {@code null} — некого */
	private Player pick(Player buyer, Location rally)
	{
		prune();
		if (_ending || (_left <= 0) || !HORDE_ENABLED || (_run != this) || ((_army.isEmpty() || (_paid.size() >= HORDE_SIZE)) && (buyer != null)))
		{
			return null;
		}
		final List<Player> list = PhantomHunterManager.getInstance().views().stream().map(v -> v.player).filter(this::free)
			.filter(p -> reachable(p,rally,buyer != null))
			.sorted(Comparator.comparingInt(this::motive).reversed()).limit(30).toList();
		Player best = null;
		int score = Integer.MIN_VALUE;
		for (Player p : list)
		{
			int rank = motive(p);
			for (var row : PhantomBiography.story(p))
			{
				if (row.text().contains(_city.ru) || row.text().contains(_city.en))
				{
					rank += 12;
					break;
				}
			}
			if ((buyer != null) && PhantomRelations.getInstance().isEnemy(p,buyer))
			{
				continue;
			}
			for (Player mate : _guards)
			{
				rank += (mate.getClanId() != 0) && (mate.getClanId() == p.getClanId()) ? 5 : PhantomRelations.getInstance().isEnemy(p,mate) ? -10 : 0;
			}
			if (rank > score)
			{
				score = rank;
				best = p;
			}
		}
		return (best != null) && free(best) ? best : null;
	}

	private Location rally()
	{
		return _occupied ? gate() : _road[0];
	}

	/** Доброволец: за дорогу платит сам. */
	private synchronized boolean enlist()
	{
		final Location rally = rally();
		final Player best = pick(null, rally);
		if (best == null)
		{
			return false;
		}
		RELEASE.remove(best);
		_guards.add(best);
		if (best.calculateDistance2D(rally) > 4000)
		{
			if (!PhantomFares.enabled() || !PhantomFares.pay(best,rally))
			{
				dismiss(best);
				return false;
			}
			best.teleToLocation(rally,false);
		}
		shout(best);
		return true;
	}

	/** Наём. Защитник занимает место сразу, а в строй встаёт, когда касса приняла плату. */
	private void hire(Player buyer)
	{
		final Player best;
		synchronized (this)
		{
			best = !PhantomEscrow.ready() || buyer.isDead() || buyer.isInStoreMode() || buyer.isProcessingTransaction() || (buyer.getInstanceId() != 0) || (buyer.getAdena() < HORDE_PRICE) ? null : pick(buyer, rally());
			if (best == null)
			{
				buyer.sendMessage(text("Сейчас нанять защитника не вышло.", "No guard hired."));
				return;
			}
			RELEASE.remove(best);
			_guards.add(best);
			_paid.add(best);
		}
		final int fee = HORDE_PRICE;
		ThreadPool.execute(() ->
		{
			boolean held = false;
			try
			{
				held = PhantomHordePay.take(buyer, best, fee);
			}
			catch (java.sql.SQLException | RuntimeException e)
			{
				PhantomEscrow.warn("horde", e);
			}
			synchronized (this)
			{
				if (!held)
				{
					_paid.remove(best);
					if (_guards.remove(best))
					{
						RELEASE.add(best);
					}
					buyer.sendMessage(text("Не вышло взять плату, деньги у тебя. Закрой обмен или лавку и повтори.", "The fee was not taken, your adena is safe. Close the trade or store and try again."));
					return;
				}
				if (_ending || !_paid.contains(best))
				{
					PhantomHordePay.end(best.getObjectId(), best.isDead());
					return;
				}
				_buyers.add(buyer);
				buyer.sendMessage(best.getName() + " — " + shout(best, text("Деньги взял. Ворота держу.", "Paid up. I'll hold the gate.")));
			}
		});
	}

	private void shout(Player guard)
	{
		shout(guard, _occupied ? text("Наши ещё там. За мной!", "Ours are still in there. Follow me!") : text("К воротам! По дороге идут ещё.", "To the gate! More coming down the road."));
	}

	private static String shout(Player guard, String line)
	{
		guard.broadcastPacket(new CreatureSay(guard,ChatType.SHOUT,guard.getName(),line));
		return line;
	}

	private Npc _militia;
	private long _launch;

	private void prune()
	{
		for (Player p : _guards)
		{
			if (p.isDead() || !p.isOnline() || (World.getPlayer(p.getObjectId()) != p))
			{
				dismiss(p);
			}
		}
	}

	private void wave(long now)
	{
		prune();
		final int count = Math.min(HORDE_GUARD_LIMIT, HORDE_SIZE + _round * HORDE_GROWTH);
		for (int i = _guards.size(); i < count; i++)
		{
			if (!enlist())
			{
				break;
			}
		}
		if (_occupied)
		{
			_round = Math.min(65, _round + 1);
		}
		if (HORDE_MILITIA && _occupied && _state.expired(now, 1) && World.getPlayers().stream().noneMatch(p -> (p.getClient() != null) && (p.calculateDistance2D(gate()) < 6000)))
		{
			final Raider target = _army.stream().filter(u -> u.isSpawned() && !u.isDead()).findFirst().orElse(null);
			if (target != null)
			{
				if ((_militia == null) || _militia.isDead())
				{
					_militia = new Npc(30040);
					_militia.setTitle(text("Ополчение","Militia"));
					_militia.setInvul(false);
					_militia.setRandomWalking(false);
					_militia.spawnMe(target.getX()+35,target.getY(),target.getZ());
				}
				_militia.teleToLocation(target.getX()+35,target.getY(),target.getZ(),false);
				_militia.setTarget(target);
				target.reduceCurrentHp(Math.max(1, target.getMaxHp() / 10),_militia,null);
			}
		}
		_wave = now + HORDE_WAVE * 1000L;
		LOG.info("Horde: wave=" + _guards.size() + " left=" + _left);
	}

	private void fight()
	{
		for (Player p : _guards)
		{
			if (p.isSpawned() && !p.isDead() && !p.isTeleporting())
			{
				// Автобой увёл бы на полевых мобов, а банки пьёт только автоюз, и после телепорта к воротам Mobius его снимает.
				if (p.isAutoPlaying())
				{
					AutoPlayTaskManager.getInstance().stopAutoPlay(p);
				}
				AutoUseTaskManager.getInstance().startAutoUseTask(p);
			}
			if (!p.isSpawned() || p.isDead() || p.isTeleporting() || p.isCastingNow() || p.isInParty() || (p.getInstanceId() != 0))
			{
				continue;
			}
			final Raider foe = _army.stream().filter(u -> u.isSpawned() && !u.isDead()).min(Comparator.comparingDouble(u -> p.calculateDistance3D(u))).orElse(null);
			if (foe == null)
			{
				continue;
			}
			if ((p.calculateDistance3D(foe) > 4500) && !p.isInCombat() && !_occupied)
			{
				p.getAI().setIntentionMoveTo(_road[Math.min(_road.length-1, foe.point)]);
			}
			else if (p.calculateDistance3D(foe) > 1200)
			{
				p.getAI().setIntentionMoveTo(new Location(foe));
			}
			else
			{
				PhantomCompanionManager.fight(p,foe);
			}
		}
	}

	private void pulse(long now)
	{
		if (_dirty)
		{
			save();
		}
		if (!_occupied)
		{
			warn(now);
		}
		if (!_assembled)
		{
			evacuate(_occupied);
			_assembled = true;
		}
		if ((now < _state.march) && !_occupied)
		{
			return;
		}
		if (!_occupied && (_state.taken > 0))
		{
			occupy();
		}
		if (_army.isEmpty())
		{
			final Location[] starts = {_road[0], flank(18), flank(36)};
			for (int id = 0; id < _state.size; id++)
			{
				if (_state.has(id))
				{
					final Raider unit = new Raider(id, _state.forms[id]);
					_army.add(unit);
					unit.appear(now, starts[id % starts.length]);
				}
			}
			_launch = now;
			LOG.info("Horde: march " + _city + " units=" + _army.size());
		}
		_army.forEach(Raider::alone);
		if (!_occupied)
		{
			int arrived = 0;
			for (Raider unit : _army)
			{
				if (unit.advance(now))
				{
					arrived++;
				}
				else if (!unit.isDead() && unit.isSpawned())
				{
					for (Player passer : World.getVisibleObjectsInRange(unit,Player.class,550))
					{
						if (secret(passer) || passer.isDead() || passer.isInvisible() || passer.isInsideZone(ZoneId.PEACE) || passer.isInStoreMode() || _guards.contains(passer))
						{
							continue;
						}
						if (PhantomHunterManager.getInstance().isHunter(passer) && (passer.getLevel()+5 < unit.getLevel()) && _scared.add(passer.getObjectId()))
						{
							passer.getAI().setIntentionMoveTo(_city.safe());
							passer.broadcastPacket(new CreatureSay(passer, ChatType.GENERAL, passer.getName(),text("Их тут целая рота! Уходим!","A whole company of them! Run!")));
						}
						unit.addDamageHate(passer,0,10);
					}
				}
			}
			if ((arrived > 0) && (arrived * 2 >= _left))
			{
				synchronized (this)
				{
					_state.taken = now;
					save();
				}
				occupy();
				announce(status(),"siege_taken","");
				_wave = now + HORDE_WAVE * 1000L;
			}
		}
		if (_occupied)
		{
			for (Raider unit : _army)
			{
				if (!unit.isDead() && unit.isSpawned() && !unit.isTeleporting() && (unit.calculateDistance2D(_road[_road.length - 1]) > HORDE_LEASH))
				{
					unit.clearAggroList();
					unit.stopMove(null);
					unit.post();
				}
			}
		}
		if (now >= _wave)
		{
			wave(now);
		}
		fight();
		if (now >= _scan)
		{
			_scan = now + 15000;
			// При рестарте городские фейки и лавки могут появиться после первой эвакуации.
			if (_occupied)
			{
				evacuate(true);
			}
			final Location gate = _road[Math.max(0,_road.length-3)];
			for (Player viewer : World.getPlayers())
			{
				if ((viewer.getClient() != null) && (viewer.calculateDistance2D(gate) < 2000) && (_noticed.getOrDefault(viewer.getObjectId(),0L) <= now))
				{
					viewer.sendMessage(status());
					_noticed.put(viewer.getObjectId(),now+60000);
				}
			}
		}
	}

	public static boolean command(Player player, String line)
	{
		if (!HORDE_ENABLED || (line == null) || (!line.equals(".horde") && !line.startsWith(".horde ")))
		{
			return false;
		}
		if (HORDE_ENABLED && player.isGM() && line.equals(".horde start"))
		{
			synchronized (PhantomHorde.class)
			{
				if ((_run == null) && (_waiting == null))
				{
					_request = player;
				}
				else
				{
					player.sendMessage(_run == null ? text("Поход приостановлен осадой.", "March paused for a siege.") : _run.status());
				}
			}
			return true;
		}
		final PhantomHorde run = _run;
		if (run == null)
		{
			player.sendMessage(text("У дорог тихо.", "The roads are quiet."));
		}
		else if (line.equals(".horde hire"))
		{
			run.hire(player);
		}
		else
		{
			player.sendMessage(run.status());
		}
		return true;
	}
}
