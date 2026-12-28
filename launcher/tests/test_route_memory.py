# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Память маршрутов (HunterRouteMemory): настоящие PhantomRoutes, PhantomRouteModel, PhantomPath и PhantomLearningModel. Карта, мир, база и часы подставные."""
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes, worlds

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"
PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
CHRONICLES = ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow")


def stand():
    imports, bodies = set(), []
    for name in ("Routes", "RouteModel", "Path", "LearningModel"):
        text = (JAVA / f"Phantom{name}.java").read_text(encoding="utf8")
        for line in re.findall(r"^import .+;$", text, re.M):
            # Классы сервера — заглушки в том же файле; вложенные классы модуля — настоящие.
            if "org.l2jmobius" not in line or line.startswith(f"import {PACKAGE}."):
                imports.add(line)
        body = text[re.search(r"^(public )?final class ", text, re.M).start():].replace("public final class", "final class", 1)
        if name == "Routes":
            for a, b in (("System.currentTimeMillis()", "Check.now"), ("private PhantomRoutes()", "PhantomRoutes()"),
                         ("private static class SingletonHolder", "static class SingletonHolder"), ("private static final PhantomRoutes INSTANCE", "static PhantomRoutes INSTANCE")):
                assert a in body, a
                body = body.replace(a, b)
        bodies.append(body)
    return f"package {PACKAGE};\nimport java.util.*;\n" + "\n".join(sorted(imports)) + WORLD + "\n".join(bodies)


class RouteMemoryTest(unittest.TestCase):
    def test_switch(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in CHRONICLES:
                profile = {"id": cid, "type": "mobius"}
                row, = [r for r in modes.switches(profile) if r["id"] == "routememory"]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])
                self.assertFalse(row["bulk"])
                self.assertEqual((row["file"], row["keys"]), ("PhantomHunters.ini", ["HunterRouteMemory"]))
                self.assertEqual([p["id"] for p in modes.pages(profile) for sub in p["subs"] if "routememory" in sub.get("ids", [])], ["farming"])

    def test_tables_belong_to_the_world(self):
        text = (JAVA / "PhantomRoutes.java").read_text(encoding="utf8")
        for table in re.findall(r"CREATE TABLE IF NOT EXISTS (\w+)", text):
            self.assertIn(table, worlds.OUR_TABLES)
            # Имён и номеров игроков в дорогах нет: чужому миру отдавать можно.
            self.assertNotIn(table, worlds.PRIVATE_TABLES)

    def test_world(self):
        roots = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            roots.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((root / "bin" / exe for root in roots if (root / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp).joinpath(*PACKAGE.split("."), "Check.java")
            file.parent.mkdir(parents=True)
            file.write_bytes(stand().encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file), tmp], timeout=120, encoding="utf8", errors="replace", capture_output=True)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)


WORLD = r"""
class Check
{
	static long now = 1_800_000_000_000L;
	static final Player LIVE = new Player(1, true);
	static final Npc SMITH = new Npc(900, "Smith", 4000, 0);
	static int pawns = 100;

	static void seconds(int count)
	{
		for (int i = 0; i < count; i++) { now += 1000; ThreadPool.tick.run(); }
	}

	/** Бежит по точкам, 120 за секунду. */
	static void run(Player who, int... way)
	{
		for (int i = 0; i < way.length; i += 2)
		{
			while ((who.x != way[i]) || (who.y != way[i + 1]))
			{
				final double left = Math.hypot(way[i] - who.x, way[i + 1] - who.y);
				final double step = Math.min(1, 120 / left);
				who.x += (int) Math.round((way[i] - who.x) * step);
				who.y += (int) Math.round((way[i + 1] - who.y) * step);
				who.z = GeoEngine.getInstance().getHeight(who.x, who.y, who.z);
				seconds(1);
			}
		}
	}

	static void put(Player who, int x, int y)
	{
		who.x = x; who.y = y; who.z = GeoEngine.getInstance().getHeight(x, y, 0);
		who.folk = null;
	}

	/** Сервер заново: память — только из базы. */
	static void restart() throws Exception
	{
		PhantomRoutes.SingletonHolder.INSTANCE = new PhantomRoutes();
		ThreadPool.tick = null;
		PhantomRoutes.control(); // база
		PhantomRoutes.control(); // тик
		assert ThreadPool.tick != null;
	}

	static void forget() throws Exception
	{
		PhantomArchive.routes.clear();
		World.players.clear();
		World.players.add(LIVE);
		GeoEngine.walls.clear();
		DoorData.doors.clear();
		GeoEngine.cliff = Integer.MAX_VALUE;
		restart();
	}

	static List<Location> ask()
	{
		return PhantomPath.find(0, 0, 0, 4000, 0, 0, 0, 0);
	}

	/** Стена, которую поиск с окном 3000 не обходит: проход далеко на севере. */
	static void maze()
	{
		GeoEngine.walls.add(new int[] { 2000, -9000, 2032, 5400 });
	}

	static void teach()
	{
		teach(LIVE);
	}

	static void teach(Player teacher)
	{
		put(teacher, 0, 0);
		teacher.folk = null;
		run(teacher, 0, 100, 1900, 5600, 2100, 5600, 3950, 0);
		teacher.folk = SMITH;
		seconds(2);
		teacher.folk = null;
	}

	/** Откуда начинается записанная дорога. */
	static int start()
	{
		seconds(61);
		return PhantomRouteModel.decode((String) PhantomArchive.routes.values().iterator().next()[3]).get(0).x();
	}

	static void walk(List<Location> way)
	{
		Location last = new Location(0, 0, 0);
		for (Location at : way)
		{
			assert GeoEngine.clear(last.getX(), last.getY(), last.getZ(), at.getX(), at.getY()) : last + " -> " + at;
			last = at;
		}
	}

	static Player pawn(boolean stuck)
	{
		final Player pawn = new Player(pawns++, false);
		World.players.add(pawn);
		final List<Location> way = ask();
		assert way != null;
		PhantomRoutes.follow(pawn, way);
		seconds(1);
		if (stuck)
		{
			PhantomRoutes.stuck(pawn);
		}
		else
		{
			for (Location at : way) { run(pawn, at.getX(), at.getY()); }
		}
		World.players.remove(pawn);
		return pawn;
	}

	static void maps(String region, String content) throws Exception
	{
		Files.writeString(GeoEngineConfig.GEODATA_PATH.resolve(region + ".l2j"), content);
	}

	public static void main(String[] args) throws Exception
	{
		Logger.getLogger("").setLevel(Level.WARNING);
		GeoEngineConfig.GEODATA_PATH = Path.of(args[0]);
		maps("20_18", "maps");
		off();
		selfTestActor();
		gives();
		notRoads();
		wallNow();
		failures();
		newMaps();
		spots();
		limits();
	}

	static void off() throws Exception
	{
		World.players.add(LIVE);
		maze();
		PhantomRoutes.control();
		assert ThreadPool.tick == null && PhantomArchive.writes == 0;
		assert ask() == null;
		PhantomHuntersConfig.HUNTER_ROUTE_MEMORY = true;
	}

	/** Самопроверка переодела пешку в живого. Проходить она может, пополнять книгу дорог за игрока — нет. */
	static void selfTestActor() throws Exception
	{
		forget();
		maze();
		final Player actor = new Player(pawns++, false);
		World.players.add(actor);
		PhantomNear.actor = actor;
		teach(actor);
		PhantomNear.actor = null;
		LIVE.hidden = true;
		teach();
		LIVE.hidden = false;
		seconds(61);
		assert ask() == null && PhantomArchive.routes.isEmpty();
		teach();
		assert ask() != null;
	}

	static void gives() throws Exception
	{
		forget();
		maze();
		assert ask() == null;
		final int before = PhantomArchive.writes;
		teach();
		assert PhantomArchive.routes.isEmpty() || PhantomArchive.routes.size() == 1;
		final List<Location> way = ask();
		assert way != null && way.size() < 20;
		walk(way);
		assert way.get(way.size() - 1).equals(new Location(4000, 0, 0));
		// Другой этаж, инстанс и цель, к которой никто не ходил.
		assert PhantomRoutes.instead(0, 0, 0, 4000, 0, 900, 0, 0) == null;
		assert PhantomRoutes.instead(0, 0, 0, 4000, 0, 0, 0, 7) == null;
		assert PhantomRoutes.instead(0, 0, 0, 4000, 700, 0, 0, 0) == null;
		// Далеко от дороги и за стеной: войти на неё нельзя.
		assert PhantomRoutes.instead(-6000, -6000, 0, 4000, 0, 0, 0, 0) == null;
		// С середины дороги — только остаток.
		assert PhantomRoutes.instead(3000, 2900, 0, 4000, 0, 0, 0, 0).size() <= 4;
		// Путь есть и так — свой поиск, чужая дорога не нужна.
		assert PhantomPath.find(3000, 0, 0, 4000, 0, 0, 0, 0).size() == 1;
		// База: одна запись на дорогу, а не на шаг, и без игрока.
		seconds(120);
		assert PhantomArchive.routes.size() == 1 && PhantomArchive.writes <= before + 2 : PhantomArchive.writes - before;
		final Object[] row = PhantomArchive.routes.values().iterator().next();
		assert !Arrays.toString(row).contains("Live") && row[1].equals("Smith");
		final int idle = PhantomArchive.writes;
		seconds(600);
		assert PhantomArchive.writes == idle;
		// Перезапуск ничего не теряет, выключение — ничего не отдаёт.
		restart();
		walk(ask());
		PhantomHuntersConfig.HUNTER_ROUTE_MEMORY = false;
		assert ask() == null;
		seconds(3);
		PhantomHuntersConfig.HUNTER_ROUTE_MEMORY = true;
		assert ask() != null;
	}

	/** Телепорт, полёт, лодка, инстанс, обрыв, дверь: дорогой не становится ничего до них. */
	static void notRoads() throws Exception
	{
		final List<Runnable> breaks = List.of(
			() -> put(LIVE, 3000, 3000),
			() -> { LIVE.flying = true; seconds(3); LIVE.flying = false; },
			() -> { LIVE.vehicle = true; seconds(3); LIVE.vehicle = false; },
			() -> { LIVE.teleporting = true; seconds(1); LIVE.teleporting = false; },
			() -> { LIVE.instance = 5; seconds(3); LIVE.instance = 0; },
			() -> { LIVE.dead = true; seconds(3); LIVE.dead = false; });
		for (int i = 0; i < breaks.size(); i++)
		{
			forget();
			maze();
			put(LIVE, 0, 0);
			run(LIVE, 0, 100, 1900, 5600, 2500, 5000);
			breaks.get(i).run();
			run(LIVE, 3950, 0);
			LIVE.folk = SMITH;
			seconds(2);
			assert ask() == null : i;
			assert PhantomRoutes.instead(3000, 2900, 0, 4000, 0, 0, 0, 0) != null : i;
		}
		// Рывок сквозь стену рядом с ней: шаг похож на бег, но геодата не пускает.
		forget();
		maze();
		put(LIVE, 0, 0);
		run(LIVE, 1950, 0);
		LIVE.x = 2090;
		seconds(1);
		run(LIVE, 3950, 0);
		LIVE.folk = SMITH;
		seconds(2);
		assert ask() == null;
		// Спрыгнул с обрыва: вниз geo пускает, но это не дорога.
		forget();
		GeoEngine.cliff = 1000;
		put(LIVE, 0, 0);
		assert LIVE.z == 400;
		run(LIVE, 3950, 0);
		LIVE.folk = SMITH;
		seconds(2);
		assert start() >= 1000;
		assert PhantomRoutes.instead(1500, 0, 0, 4000, 0, 0, 0, 0) != null;
		// Открытая дверь: сейчас прошёл, завтра закроют.
		forget();
		maze();
		GeoEngine.walls.clear();
		GeoEngine.walls.add(new int[] { 2000, -9000, 2032, -100 });
		GeoEngine.walls.add(new int[] { 2000, 100, 2032, 9000 });
		final Door door = new Door(2000, -100, 2032, 100);
		DoorData.doors.add(door);
		put(LIVE, 0, 0);
		run(LIVE, 3950, 0);
		LIVE.folk = SMITH;
		seconds(2);
		assert start() >= 2032;
		assert PhantomRoutes.instead(2500, 0, 0, 4000, 0, 0, 0, 0) != null;
		// Между замерами обогнул угол стены: прямая его срезает, дорога — нет.
		forget();
		maze();
		put(LIVE, 0, 0);
		run(LIVE, 1960, 5370);
		put(LIVE, 2060, 5370);
		seconds(1);
		run(LIVE, 3950, 0);
		LIVE.folk = SMITH;
		seconds(2);
		assert start() < 200;
		walk(ask());
		// Заглянул в тупик и вернулся: крюка в дороге нет.
		forget();
		put(LIVE, 0, 0);
		run(LIVE, 1000, 0, 1000, 2500, 1000, 0, 3950, 0);
		LIVE.folk = SMITH;
		seconds(2);
		final List<Location> way = PhantomRoutes.instead(0, 0, 0, 4000, 0, 0, 0, 0);
		assert way != null && way.stream().allMatch(at -> at.getY() < 200) : way;
	}

	/** На дороге выросла стена, а карты те же (закрытая дверь): сквозь неё не ведём. */
	static void wallNow() throws Exception
	{
		forget();
		maze();
		teach();
		assert ask() != null;
		GeoEngine.walls.add(new int[] { 2000, 5400, 2032, 9000 });
		assert ask() == null;
		assert PhantomRoutes.instead(2300, 4700, 0, 4000, 0, 0, 0, 0) != null; // за стеной дорога цела
		GeoEngine.walls.remove(1);
		assert ask() != null;
	}

	static void failures() throws Exception
	{
		forget();
		maze();
		teach();
		// Один неудачник, сколько бы раз ни пробовал.
		final Player loser = new Player(50, false);
		World.players.add(loser);
		for (int i = 0; i < 9; i++)
		{
			PhantomRoutes.follow(loser, ask());
			seconds(1);
			PhantomRoutes.stuck(loser);
		}
		assert ask() != null;
		// Застрял в бою, обездвижен, утащили телепортом — дорога ни при чём.
		for (int i = 0; i < 9; i++)
		{
			final Player pawn = new Player(60 + i, false);
			World.players.add(pawn);
			PhantomRoutes.follow(pawn, ask());
			seconds(1);
			pawn.combat = (i % 3) == 0;
			pawn.rooted = (i % 3) == 1;
			if ((i % 3) == 2) { pawn.x += 9000; seconds(1); }
			PhantomRoutes.stuck(pawn);
			World.players.remove(pawn);
		}
		assert ask() != null;
		// Удача между неудачами обнуляет счёт.
		pawn(true);
		pawn(false);
		pawn(true);
		pawn(true);
		seconds(61);
		restart(); // счёт переживает перезапуск
		assert ask() != null;
		pawn(true);
		assert ask() == null;
		// Выбыла: тот же проход игрока её сразу не возвращает, через неделю — возвращает.
		now += 86400000L;
		teach();
		assert ask() == null;
		now += 7 * 86400000L;
		teach();
		assert ask() != null;
	}

	static void newMaps() throws Exception
	{
		forget();
		maze();
		teach();
		pawn(true);
		pawn(true);
		seconds(61);
		// Новые карты, дорога цела: годна, прежние неудачи не в счёт.
		maps("20_18", "other maps");
		restart();
		assert ask() != null;
		pawn(true);
		pawn(true);
		assert ask() != null;
		// Новые карты со стеной поперёк: закрыта, пока не вернут прежние.
		seconds(61);
		GeoEngine.walls.add(new int[] { 2000, 5400, 2032, 9000 });
		maps("20_18", "maps with a wall");
		restart();
		assert ask() == null;
		// Убрали стену, но карты те же «со стеной»: приговор прежний, пока дорогу не пройдут снова.
		GeoEngine.walls.remove(1);
		assert ask() == null;
		seconds(61);
		maps("20_18", "maps");
		restart();
		assert ask() != null;
	}

	static PhantomLearningModel.Lesson lesson(String spot, int count, long at)
	{
		PhantomLearningModel.Lesson lesson = null;
		for (int i = 0; i < count; i++)
		{
			lesson = PhantomLearningModel.learnSpot(lesson, new PhantomLearningModel.Observation("HUNT", spot, true, 600000, 0, 20, 1000000, 1000, 0), 1000000, 1000, at);
		}
		return lesson;
	}

	static void spots() throws Exception
	{
		// До спота дошёл и остался: дорога. Пробежал мимо — нет.
		final HuntSpotData.HuntSpot spot = new HuntSpotData.HuntSpot("Forest", new Location(4000, 0, 0), 600);
		HuntSpotData.spots.add(spot);
		forget();
		maze();
		put(LIVE, 0, 0);
		run(LIVE, 0, 100, 1900, 5600, 2100, 5600, 3900, 100, 5500, 0);
		assert ask() == null;
		put(LIVE, 0, 0);
		run(LIVE, 0, 100, 1900, 5600, 2100, 5600, 3700, 100);
		seconds(20);
		final List<Location> way = PhantomPath.find(0, 0, 0, 4000, 0, 0, 600, 0);
		assert way != null;
		walk(way);
		seconds(61);

		// Опыт спота: на прежних картах цел, на новых — одно наблюдение и половина оценки, и только один раз.
		final Map<String, PhantomLearningModel.Lesson> known = new HashMap<>(Map.of("Forest", lesson("Forest", 9, now), "Elsewhere", lesson("Elsewhere", 9, now)));
		restart();
		PhantomRoutes.recheck(known);
		assert known.get("Forest").attempts == 9;
		final double score = known.get("Forest").score;
		assert score > 0.2;
		now += 1000;
		maps("20_18", "maps again");
		restart();
		PhantomRoutes.recheck(known);
		PhantomRoutes.recheck(known);
		assert known.get("Forest").attempts == 1 && Math.abs(known.get("Forest").score - (score / 2)) < 1e-9;
		assert known.get("Elsewhere").attempts == 9;
		now += 1000;
		known.put("Forest", lesson("Forest", 3, now));
		PhantomRoutes.recheck(known);
		assert known.get("Forest").attempts == 3;
		restart();
		PhantomRoutes.recheck(known);
		assert known.get("Forest").attempts == 3;
	}

	static void limits()
	{
		final var book = new PhantomRouteModel.Book();
		for (int i = 0; i < 1500; i++)
		{
			final int x = (i % 40) * 1000;
			final int y = (i / 40) * 1000;
			book.learn("goal", new PhantomRouteModel.Point(x, y, 0), List.of(new PhantomRouteModel.Point(x + 600, y + 600, 0), new PhantomRouteModel.Point(x, y, 0)), "", i);
		}
		assert book.size() == PhantomRouteModel.MAX_ROUTES;
		final var goal = new PhantomRouteModel.Point(500000, 0, 0);
		PhantomRouteModel.Route used = null;
		for (int i = 0; i < 12; i++)
		{
			final double angle = i * 0.5;
			final var route = book.learn("goal", goal, List.of(new PhantomRouteModel.Point((int) (500000 + (3000 * Math.cos(angle))), (int) (3000 * Math.sin(angle)), 0), goal), "", 2000 + i);
			if (i == 0)
			{
				used = route;
				book.arrived(route.id, 2000);
				book.arrived(route.id, 2000);
			}
		}
		assert book.to(goal).size() == PhantomRouteModel.MAX_PER_GOAL;
		assert book.to(goal).contains(used); // полезная осталась, вытеснены случайные
		// Петля в следе: от места, где уже был, — сразу дальше.
		final List<PhantomRouteModel.Point> loop = new ArrayList<>();
		for (int i = 0; i < 60; i++)
		{
			loop.add(new PhantomRouteModel.Point(i < 20 ? i * 100 : i < 40 ? 2000 : (i - 20) * 100, (i >= 20) && (i < 40) ? 1000 - (Math.abs(30 - i) * 100) : 0, 0));
		}
		assert PhantomRouteModel.length(PhantomRouteModel.straighten(loop)) < 4000;
		assert PhantomRouteModel.decode("1,2,3;4,5") == null && PhantomRouteModel.decode("") == null && PhantomRouteModel.decode("a,b,c;1,2,3") == null;
		final var points = List.of(new PhantomRouteModel.Point(-5, 6, -7), goal);
		assert PhantomRouteModel.decode(PhantomRouteModel.encode(points)).equals(points);
		assert PhantomRouteModel.region(-1, -1).equals("19_17") && PhantomRouteModel.region(73456, -51822).equals("22_16");
	}
}

class PhantomHuntersConfig { static boolean HUNTER_ROUTE_MEMORY; }
class GeoEngineConfig { static Path GEODATA_PATH; }
class ThreadPool
{
	static Runnable tick;
	static void scheduleAtFixedRate(Runnable job, long delay, long period) { assert tick == null; tick = job; }
	static void execute(Runnable job) { job.run(); }
}
record Location(int getX, int getY, int getZ) {}
class Npc
{
	final int id, x, y; final String name;
	Npc(int id, String name, int x, int y) { this.id = id; this.name = name; this.x = x; this.y = y; }
	int getObjectId() { return id; } String getName() { return name; } int getInstanceId() { return 0; } int getZ() { return 0; }
	Location getLocation() { return new Location(x, y, 0); }
}
class Player
{
	final int id; final boolean live; int x, y, z, instance; Npc folk;
	boolean dead, flying, vehicle, teleporting, combat, rooted, hidden;
	Player(int id, boolean live) { this.id = id; this.live = live; }
	int getObjectId() { return id; } String getName() { return live ? "Live" : "Pawn" + id; }
	int getX() { return x; } int getY() { return y; } int getZ() { return z; }
	Location getLocation() { return new Location(x, y, z); }
	int getInstanceId() { return instance; } double getMoveSpeed() { return 120; } Npc getLastFolkNPC() { return folk; }
	boolean isDead() { return dead; } boolean isFlying() { return flying; } boolean isInVehicle() { return vehicle; } boolean isTeleporting() { return teleporting; }
	boolean isInCombat() { return combat; } boolean isMovementDisabled() { return rooted; }
	double calculateDistance2D(Npc npc) { return Math.hypot(x - npc.x, y - npc.y); }
	double calculateDistance2D(Location at) { return Math.hypot(x - at.getX(), y - at.getY()); }
}
class World
{
	static final List<Player> players = new ArrayList<>();
	static Collection<Player> getPlayers() { return List.copyOf(players); }
	static Player getPlayer(int id) { return players.stream().filter(player -> player.id == id).findFirst().orElse(null); }
}
class PhantomNear
{
	static Player actor;
	static PhantomNear getInstance() { return new PhantomNear(); }
	boolean isLive(Player player) { return (player == actor) || isVisibleHuman(player); }
	static boolean isVisibleHuman(Player player) { return player.live && !player.hidden; }
}
class HuntSpotData
{
	static final List<HuntSpot> spots = new ArrayList<>();
	static HuntSpotData getInstance() { return new HuntSpotData(); }
	List<HuntSpot> getSpots() { return spots; }
	static class HuntSpot { final String name; final Location entry; final int radius; HuntSpot(String name, Location entry, int radius) { this.name = name; this.entry = entry; this.radius = radius; } }
}
class Door
{
	final int[] xs, ys;
	Door(int x1, int y1, int x2, int y2) { xs = new int[] { x1, x2, x2, x1 }; ys = new int[] { y1, y1, y2, y2 }; }
	int getX(int i) { return xs[i]; } int getY(int i) { return ys[i]; } int getZMin() { return -100; } int getZMax() { return 200; }
}
class DoorData
{
	static final List<Door> doors = new ArrayList<>();
	static DoorData getInstance() { return new DoorData(); }
	Collection<Door> getDoors() { return doors; }
}
class GeoEngine
{
	static final List<int[]> walls = new ArrayList<>();
	/** Западнее — уступ в 400. */
	static int cliff = Integer.MAX_VALUE;
	static GeoEngine getInstance() { return new GeoEngine(); }
	boolean hasGeo(int x, int y) { return true; }
	int getHeight(int x, int y, int z) { return (cliff != Integer.MAX_VALUE) && (x < cliff) ? 400 : 0; }
	static boolean clear(int x, int y, int z, int tx, int ty)
	{
		final int steps = Math.max(1, (int) (Math.hypot(tx - x, ty - y) / 16));
		int last = z;
		for (int i = 0; i <= steps; i++)
		{
			final int px = x + (((tx - x) * i) / steps), py = y + (((ty - y) * i) / steps);
			for (int[] wall : walls) { if ((px >= wall[0]) && (px <= wall[2]) && (py >= wall[1]) && (py <= wall[3])) return false; }
			final int height = getInstance().getHeight(px, py, last);
			if ((height - last) > 40) return false; // вниз — пускает, как у Mobius
			last = height;
		}
		return true;
	}
}
class PhantomCompat
{
	static boolean canMoveToTarget(GeoEngine geo, int x, int y, int z, int tx, int ty, int tz, int instance) { return GeoEngine.clear(x, y, z, tx, ty); }
}
class PhantomArchive
{
	static final Map<Integer, Object[]> routes = new TreeMap<>();
	static final Map<String, String[]> maps = new HashMap<>();
	static int writes;
	interface Job { void run() throws SQLException; }
	interface Row<T> { T read(Rows rs) throws SQLException; }
	static class Rows
	{
		final Map<String, String> row = new HashMap<>();
		String getString(String key) { return row.get(key); } int getInt(String key) { return Integer.parseInt(row.get(key)); } long getLong(String key) { return Long.parseLong(row.get(key)); }
	}
	static void plain(String what, int tries, Job job) { try { job.run(); } catch (SQLException e) { throw new RuntimeException(e); } }
	static String cut(String text, int max) { return text; }
	static final String[] COLUMNS = { "id", "name", "goal", "points", "maps", "passes", "uses", "used_at", "blocked", "retired_at", "failers" };
	static int update(String sql, Object... args) throws SQLException
	{
		if (sql.startsWith("CREATE")) return 0;
		if (sql.contains("l2hub_route_maps")) { maps.put((String) args[0], new String[] { (String) args[1], args[2].toString() }); return 1; }
		writes++;
		if (sql.startsWith("DELETE")) routes.remove(args[0]); else { assert args.length == COLUMNS.length; routes.put((Integer) args[0], args); }
		return 1;
	}
	static <T> List<T> select(String sql, Row<T> read, Object... args) throws SQLException
	{
		final List<T> out = new ArrayList<>();
		if (sql.contains("l2hub_route_maps"))
		{
			for (var entry : maps.entrySet()) { final Rows rs = new Rows(); rs.row.put("region", entry.getKey()); rs.row.put("crc", entry.getValue()[0]); rs.row.put("since", entry.getValue()[1]); out.add(read.read(rs)); }
			return out;
		}
		for (Object[] row : routes.values()) { final Rows rs = new Rows(); for (int i = 0; i < COLUMNS.length; i++) rs.row.put(COLUMNS[i], row[i].toString()); out.add(read.read(rs)); }
		return out;
	}
}
"""


if __name__ == "__main__":
    unittest.main()
