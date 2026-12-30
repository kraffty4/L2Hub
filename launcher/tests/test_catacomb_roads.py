# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Маршруты High Five. Настоящие классы модуля, подмена только для геодаты и путей."""
import subprocess
import tempfile
import unittest
from pathlib import Path

from tests.test_new_companions import ROOT, jdk

H5 = ROOT / "phantoms/ct26_highfive"
JAVA = H5 / "java/org/l2jmobius/gameserver/managers/phantom"
TABLE = H5 / "dist/game/data/L2HubCatacombs.xml"


class CatacombRoadsTest(unittest.TestCase):
    def test_round_trip(self):
        found = jdk()
        if not found:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        java, javac = found
        with tempfile.TemporaryDirectory() as temp:
            check = Path(temp) / "Check.java"
            check.write_text(SOURCE, encoding="utf-8")
            commands = (
                [javac, "-encoding", "UTF-8", "-proc:none", "-d", temp, JAVA / "PhantomCatacombs.java",
                 JAVA / "PhantomCatacombRoads.java", check],
                [java, "-ea", "-cp", temp, "org.l2jmobius.gameserver.managers.phantom.Check", TABLE],
            )
            for command in commands:
                result = subprocess.run(command, cwd=temp, capture_output=True, encoding="utf-8", errors="replace", timeout=90)
                self.assertEqual(result.returncode, 0, result.stderr + result.stdout)


SOURCE = r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.file.Path;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.*;

public class Check implements Terrain
{
    static Point p(int x) { return new Point(x, 8, -80); }
    static Area zone(String name, int left, int right) {
        return new Area(name, -90, -70, List.of(p(left, 0), p(left, 128), p(right, 128), p(right, 0)),
            List.of(new Mob(1, 25, 2, 120, 2500)));
    }
    static Point p(int x, int y) { return new Point(x, y, -80); }
    static final Area BEFORE = zone("before", 110, 220);
    static final Area TARGET = zone("goal", 900, 1200);
    static final Site SITE = new Site("site", "Dion", "necro", new Gate(3, p(3000), p(0)),
        new Gate(5, p(-150), p(3100)), List.of(BEFORE, TARGET));

    boolean door, outside, wrongFloor, noReturn, noGeo, reverseOnly;
    Point leaveFrom;
    public Point floor(Point h) {
        if (noGeo && h.x() == -150) return null;
        if (wrongFloor && h.x() == 1000) return new Point(1000, 8, 8);
        return h;
    }
    public boolean clear(Point a, Point b) {
        if (door && a.x() <= 500 && b.x() > 500) return false;
        if (outside && a.x() == 3100) return false;
        return !reverseOnly || a.x() < 500 || b.x() > 500 || a.y() > 100;
    }
    public List<Point> path(Point a, Point b, int reach, boolean wide) {
        if (b.x() == 1000) return wide ? List.of(p(980)) : null;
        if (b.x() == -150) {
            leaveFrom = a;
            if (noReturn) return null;
            if (reverseOnly) return List.of(p(700, 160), p(-150, 160), b);
        }
        return List.of(b);
    }
    Result run(int reserve) {
        return PhantomCatacombRoads.check(this, SITE, TARGET, p(1000), 450, reserve);
    }
    public static void main(String[] args) throws Exception {
        var all = PhantomCatacombs.read(Path.of(args[0]));
        assert all.size() == 14;
        int count = 0, population = 0;
        for (Site site : all) for (Area area : site.areas()) {
            count++;
            population += area.population();
            assert area.probes().size() == 5;
            for (Point probe : area.probes()) assert area.contains(probe) : area.id();
        }
        assert count == 429 && population == 2620;
        assert TARGET.contains(p(980));
        assert !TARGET.contains(p(900)) && !TARGET.contains(new Point(980, 8, 80));
        assert TARGET.distance(p(880)) == 20;
        Check check = new Check();
        check.reverseOnly = true;
        var result = check.run(0);
        Trip trip = result.trip();
        assert trip != null : result.reason();
        assert trip.approach().wide() && !trip.leave().wide();
        assert check.leaveFrom.equals(p(980)) && !check.leaveFrom.equals(p(1000));
        assert trip.through().equals(List.of("before", "goal"));
        assert trip.returning().equals(List.of("goal"));
        assert trip.shelter() != null && TARGET.distance(trip.shelter()) > 120;
        assert check.run(600).trip().shelter() == null;
        check.noReturn = true;
        assert check.run(0).trip() == null;
        assert PhantomCatacombRoads.toExit(check, SITE, p(950)) == null;
        check.noReturn = false;
        assert PhantomCatacombRoads.toExit(check, SITE, p(950)).end().equals(p(-150));
        check.door = true;
        assert check.run(0).trip() == null;
        check.door = false; check.wrongFloor = true;
        assert check.run(0).trip() == null;
        check.wrongFloor = false; check.noGeo = true;
        assert check.run(0).trip() == null;
        check.noGeo = false; check.outside = true;
        assert check.run(0).trip() == null;
        check.outside = false;
        assert check.run(0).trip() != null;
    }
}
"""
