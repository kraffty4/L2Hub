# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Дорога из города ногами (HunterTownRoads): настоящие PhantomTownRoads и PhantomPath. Карта — стена с обходом далеко сбоку, как гора у Руны."""
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import modes

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"


def stand():
    imports, bodies = set(), []
    for name in ("TownRoads", "Path"):
        text = (JAVA / f"Phantom{name}.java").read_text(encoding="utf8")
        imports.update(line for line in re.findall(r"^import .+;$", text, re.M) if "org.l2jmobius" not in line)
        bodies.append(text[re.search(r"^(public )?final class ", text, re.M).start():].replace("public final class", "final class", 1))
    bodies[0] = bodies[0].replace("System.currentTimeMillis()", "Check.now")
    return "import java.util.*;\n" + "\n".join(sorted(imports)) + WORLD + "\n".join(bodies)


class TownRoadsTest(unittest.TestCase):
    def test_key(self):
        self.assertIn("\nHunterTownRoads = False\n", (CORE / "dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        config = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        self.assertEqual(config["configs"]["game/config/Custom/PhantomHunters.ini"]["HunterTownRoads"], "True")
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            row, = [r for r in modes.switches({"id": "ct26_highfive", "type": "mobius"}) if r["id"] == "townroads"]
        self.assertEqual((row["available"], row["value"], row["keys"]), (True, False, ["HunterTownRoads"]))

    def test_roads(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Check.java"
            file.write_bytes(stand().encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(file)], timeout=120, capture_output=True)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


WORLD = r"""
class Check
{
	static volatile long now = 1_800_000_000_000L;

	static List<Location> answer(CompletableFuture<List<Location>> road) throws Exception { return road.get(20, TimeUnit.SECONDS); }

	static void passes(int x, int y, List<Location> way)
	{
		for (Location at : way)
		{
			assert PhantomCompat.canMoveToTarget(null, x, y, 0, at.getX(), at.getY(), at.getZ(), 0) : x + "," + y + " -> " + at;
			x = at.getX(); y = at.getY();
		}
	}

	static boolean near(int x, int y, List<Location> way, int px, int py, int range)
	{
		for (Location at : way)
		{
			for (int i = 0; i <= 100; i++)
			{
				if (Math.hypot(x + (((at.getX() - x) * i) / 100.0) - px, y + (((at.getY() - y) * i) / 100.0) - py) < range) { return true; }
			}
			x = at.getX(); y = at.getY();
		}
		return false;
	}

	/** Стаи и места, где погибли в дороге. Равнина, прямой путь по y = 0. */
	static void dangers(Player pawn) throws Exception
	{
		GeoEngine.edge = 0;
		final HuntSpot goal = new HuntSpot(9000, 0);
		final HuntSpot pack = new HuntSpot(4000, 0);
		HuntSpotData.spots = List.of(goal, pack);
		assert near(0, 0, answer(PhantomTownRoads.ask(pawn, goal)), 4000, 0, 100) : "стаи нет — прямо";
		PhantomPacks.closed = Set.of(pack, goal);
		final List<Location> round = answer(PhantomTownRoads.ask(pawn, goal));
		assert (round != null) && !near(0, 0, round, 4000, 0, PhantomTownRoads.NEAR - 60) : "мимо стаи, а свой спот не помеха";
		// Стая этажом ниже не достанет.
		pack.entry = new Location(4000, 0, -2000);
		assert near(0, 0, answer(PhantomTownRoads.ask(pawn, goal)), 4000, 0, 100);
		pack.entry = new Location(4000, 0, 0);
		// Обойти негде — ногами не идёт; через полчаса спросит снова.
		GeoEngine.edge = 100000;
		GeoEngine.gap = 500;
		final HuntSpot past = new HuntSpot(3000, 0);
		HuntSpotData.spots = List.of(goal, past);
		PhantomPacks.closed = Set.of();
		now += 1800000;
		assert answer(PhantomTownRoads.ask(pawn, goal)) != null : "проход есть";
		PhantomPacks.closed = Set.of(past);
		assert answer(PhantomTownRoads.ask(pawn, goal)) == null;
		// И дорогой живых через стаю — тоже.
		PhantomRoutes.known = List.of(new Location(3000, 0, 0), new Location(9000, 0, 0));
		now += 1800000;
		assert answer(PhantomTownRoads.ask(pawn, goal)) == null;
		PhantomPacks.closed = Set.of();
		PhantomRoutes.known = null;
		now += 1800000;
		// Мобы старше на семь: хватает и одного агрессивного у входа.
		PhantomPacks.pack = 1;
		past.level = pawn.level + 6;
		assert answer(PhantomTownRoads.ask(pawn, goal)) != null;
		past.level = pawn.level + 7;
		assert answer(PhantomTownRoads.ask(pawn, goal)) == null;
		PhantomPacks.pack = 0;
		now += 1800000;

		// Погиб в проходе: той же дорогой не выйдет ни он, ни кто слабее. Сильнее на шесть, пачка и полчаса спустя — идут.
		assert answer(PhantomTownRoads.ask(pawn, goal)) != null;
		PhantomTownRoads.died(2500, 100, 0, pawn.level, false);
		assert answer(PhantomTownRoads.ask(pawn, goal)) == null : "круг: та же дорога";
		final Player strong = new Player();
		strong.level = pawn.level + 6;
		assert answer(PhantomTownRoads.ask(strong, goal)) != null;
		pawn.party = true;
		assert answer(PhantomTownRoads.ask(pawn, goal)) != null : "одиночка пачке не указ";
		PhantomTownRoads.died(2500, 100, 0, pawn.level, true);
		assert answer(PhantomTownRoads.ask(pawn, goal)) == null;
		pawn.party = false;
		now += 1800000;
		assert answer(PhantomTownRoads.ask(pawn, goal)) != null;
		GeoEngine.gap = 0;
		HuntSpotData.spots = List.of();
	}

	public static void main(String[] args) throws Exception
	{
		final Player pawn = new Player();
		final HuntSpot spot = new HuntSpot(6000, 0);
		// Гора от -5000 до 5000: обычному поиску обход не по окну, дороге из города — по.
		GeoEngine.edge = 5000;
		assert PhantomPath.find(0, 0, 0, 6000, 0, 0, 500, 0) == null;
		final List<Location> way = answer(PhantomTownRoads.ask(pawn, spot));
		assert way != null : "обход есть";
		passes(0, 0, way);
		final int length = PhantomTownRoads.length(0, 0, way);
		assert (length > 11000) && (length <= PhantomTownRoads.LONGEST) : length;
		// Считает не вызвавший поток.
		assert !Thread.currentThread().getName().equals(GeoEngine.thread) && GeoEngine.thread.equals("PhantomTownRoads") : GeoEngine.thread;

		// Встал на полпути, у края горы: обычный поиск отсюда мог бы и не выйти, а на дорогу — рядом.
		final int half = way.size() / 2;
		final Location at = way.get(half - 1);
		final List<Location> rest = PhantomTownRoads.resume(at.getX() + 40, at.getY() + 40, 0, way, half);
		assert (rest != null) && rest.get(rest.size() - 1).equals(way.get(way.size() - 1));
		passes(at.getX() + 40, at.getY() + 40, rest);
		// К последней точке — тоже, а издалека дороги не видно.
		assert PhantomTownRoads.resume(5000, 100, 0, way, way.size() - 1) != null;
		assert PhantomTownRoads.resume(2000, 60000, 0, way, half) == null;

		// Обход длиннее предела: ногами не идёт, полчаса не переспрашивает, потом — снова.
		GeoEngine.edge = 8800;
		assert answer(PhantomTownRoads.ask(pawn, spot)) == null;
		assert PhantomTownRoads.ask(pawn, spot) == null : "уже знает";
		pawn.x = 60;
		assert PhantomTownRoads.ask(pawn, spot) == null : "два шага в сторону — то же место";
		pawn.x = 0;
		assert answer(PhantomTownRoads.ask(pawn, new HuntSpot(-3000, 0))) != null : "другой спот — другая дорога";
		now += 1800000;
		GeoEngine.edge = 5000;
		assert answer(PhantomTownRoads.ask(pawn, spot)) != null;

		// Прямо — с обрыва. Обычный поиск прыгает, дорога из города обходит.
		GeoEngine.edge = 0;
		GeoEngine.cliff = 1500;
		final List<Location> jump = PhantomPath.find(0, 0, 0, 6000, 0, -900, 500, 0);
		assert (jump != null) && (PhantomTownRoads.length(0, 0, jump) < 6100);
		final HuntSpot below = new HuntSpot(6000, 0);
		below.entry = new Location(6000, 0, -900);
		final List<Location> around = answer(PhantomTownRoads.ask(pawn, below));
		assert (around != null) && (PhantomTownRoads.length(0, 0, around) > 6400) : "в обход обрыва";
		// Ни один отрезок не срезает через край, и сглаженный тоже.
		int px = 0, py = 0, pz = 0;
		for (Location next : around)
		{
			final int cells = Math.max(1, (int) (Math.hypot(next.getX() - px, next.getY() - py) / 16));
			for (int i = 1, z = pz; i <= cells; i++)
			{
				final int floor = GeoEngine.getInstance().getHeight(px + (((next.getX() - px) * i) / cells), py + (((next.getY() - py) * i) / cells), z);
				assert (z - floor) <= 250 : "прыжок " + (z - floor) + " на пути к " + next;
				z = floor;
			}
			px = next.getX(); py = next.getY(); pz = next.getZ();
		}
		GeoEngine.cliff = 0;
		dangers(pawn);

		// Свой поиск не нашёл — дорога живых, если она не длиннее.
		GeoEngine.edge = 8800;
		final HuntSpot known = new HuntSpot(6100, 0);
		PhantomRoutes.known = List.of(new Location(3000, 9000, 0), new Location(6100, 0, 0));
		assert answer(PhantomTownRoads.ask(pawn, known)) == null : "19000";
		PhantomRoutes.known = List.of(new Location(3000, 3000, 0), new Location(6100, 0, 0));
		assert answer(PhantomTownRoads.ask(pawn, new HuntSpot(6200, 0))) == PhantomRoutes.known;
		PhantomRoutes.known = null;

		// Инстанс — не город.
		pawn.instance = 5;
		assert PhantomTownRoads.ask(pawn, spot) == null;
		pawn.instance = 0;

		// Очередь полна — остальные сразу к гейткиперу. Кто не дождался, того поток пропускает.
		GeoEngine.edge = 5000;
		GeoEngine.gate = new java.util.concurrent.CountDownLatch(1);
		final List<CompletableFuture<List<Location>>> asked = new ArrayList<>();
		for (int i = 0; i < 100; i++)
		{
			final CompletableFuture<List<Location>> road = PhantomTownRoads.ask(pawn, spot);
			if (road != null) { asked.add(road); }
		}
		assert (asked.size() >= 64) && (asked.size() <= 66) : asked.size();
		for (CompletableFuture<List<Location>> road : asked.subList(2, asked.size() - 1)) { road.cancel(false); }
		GeoEngine.searches = 0;
		GeoEngine.gate.countDown();
		assert answer(asked.get(asked.size() - 1)) != null;
		assert GeoEngine.searches <= 3 : GeoEngine.searches;
	}
}
class Player { int x, y, z, instance, level = 60; boolean party; int getLevel(){return level;} boolean isInParty(){return party;} int getX(){return x;} int getY(){return y;} int getZ(){return z;} int getInstanceId(){return instance;} }
class HuntSpotData { static List<HuntSpot> spots = List.of(); static HuntSpotData getInstance(){return new HuntSpotData();} List<HuntSpot> getSpots(){return spots;} }
class PhantomPacks { static Set<HuntSpot> closed = Set.of(); static double pack; static double pack(HuntSpot s){return pack;} static java.util.function.Predicate<HuntSpot> closed(Player p){return closed::contains;} }
class HuntSpot { Location entry; int radius=500, level=60; String name="Field"; HuntSpot(int x,int y){entry=new Location(x,y,0);} }
record Location(int getX,int getY,int getZ){}
class PhantomRoutes { static List<Location> known; static List<Location> instead(int... way){return known;} }
class GeoEngine
{
	/** Стена на x 3000: от -edge до edge. */
	static volatile int edge;
	/** Проход в стене: столько в обе стороны от y = 0. */
	static volatile int gap;
	/** Обрыв на x 3000 на 900 вниз: уже этого с каждой стороны, дальше — пологий спуск. */
	static volatile int cliff;
	static volatile String thread = "";
	static volatile int searches;
	static volatile java.util.concurrent.CountDownLatch gate;
	static GeoEngine getInstance()
	{
		thread = Thread.currentThread().getName();
		searches++;
		try { if ((gate != null) && thread.equals("PhantomTownRoads")) { gate.await(); } } catch (InterruptedException e) { throw new AssertionError(e); }
		return new GeoEngine();
	}
	boolean hasGeo(int x,int y){return true;}
	int getHeight(int x,int y,int z){return cliff == 0 ? 0 : Math.abs(y) < cliff ? (x < 3000 ? 0 : -900) : -Math.max(0, Math.min(900, x - 1500));}
}
class PhantomCompat
{
	static boolean canMoveToTarget(GeoEngine geo,int x,int y,int z,int tx,int ty,int tz,int instance)
	{
		if ((x < 3000) == (tx < 3000)) { return true; }
		final double across = y + (((double) (ty - y) * (3000 - x)) / (tx - x));
		return (Math.abs(across) >= GeoEngine.edge) || (Math.abs(across) < GeoEngine.gap);
	}
}
"""


if __name__ == "__main__":
    unittest.main()