"""Дороги каравана (docs/PHANTOMS.md, 4.241): пеший путь между городами по геодате High Five классами самого сервера, без запуска мира.

    python -X utf8 tools/caravan_roads.py [--home <корень с servers/ и runtime/>] [--check]

Пишет phantoms/ct26_highfive/dist/game/data/L2HubCaravanRoads.xml. Поиск — тот же, что у дороги из города (PhantomTownRoads): прямые, которые
разрешает геодата, без обрывов, мимо охотничьих мест. От города до города — от точки у гейткипера. --check — только проверить готовый файл: каждый отрезок
проходим, концы у своих городов; код 1 — нет.
Сменилась геодата (L2J или исправленный набор) — проверить; не проходит — пересобрать.
"""
import argparse
import math
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

import geo_paths

ROOT = Path(__file__).resolve().parent.parent
FILE = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubCaravanRoads.xml"
# Названия — как у MapRegionData.getClosestTownName.
TOWNS = {
    "Gludio Castle Town": (-12672, 122776, -3116),
    "Dion Castle Town": (15670, 142983, -2705),
    "Giran Castle Town": (83400, 147943, -3404),
    "Oren Castle Town": (82956, 53162, -1495),
}
# Откуда, куда, с какого уровня берут в охрану: по мобам вдоль дороги.
ROADS = (
    ("Oren Castle Town", "Giran Castle Town", 45),
    ("Giran Castle Town", "Oren Castle Town", 45),
    ("Dion Castle Town", "Giran Castle Town", 30),
    ("Giran Castle Town", "Dion Castle Town", 30),
    ("Gludio Castle Town", "Dion Castle Town", 25),
    ("Dion Castle Town", "Gludio Castle Town", 25),
)
AROUND = 26000  # насколько в стороне от прямой смотреть охотничьи места


def build(bench, spots):
    lines = []
    for n, (a, b, _) in enumerate(ROADS):
        p, q = TOWNS[a], TOWNS[b]
        (x0, x1), (y0, y1) = sorted((p[0], q[0])), sorted((p[1], q[1]))
        near = [s for s in spots if x0 - AROUND < s["x"] < x1 + AROUND and y0 - AROUND < s["y"] < y1 + AROUND]
        ends = " ".join(map(str, p + q))
        lines += [f"road {n}/safe {ends} 0 0 " + " ".join(f"{s['x']} {s['y']} {s['z']}" for s in near), f"road {n}/free {ends}"]
    got = bench.run(bench.server / "game/data/geodata", lines)
    root = ET.Element("roads")
    root.append(ET.Comment(" L2Hub: дороги каравана, собраны tools/caravan_roads.py по геодате, руками не править. "))
    for n, (a, b, level) in enumerate(ROADS):
        row = next((r for r in (got[f"{n}/safe"], got[f"{n}/free"]) if r[0] == "READY"), None)
        if row is None:
            raise SystemExit(f"{a} -> {b}: дороги нет")
        road = ET.SubElement(root, "road", {"from": a, "to": b, "level": str(level), "length": row[1]})
        v = row[3].split()
        for point in [TOWNS[a], *zip(v[::3], v[1::3], v[2::3])]:
            ET.SubElement(road, "point", dict(zip("xyz", map(str, point))))
        print(f"{a} -> {b}: {row[1]}, точек {len(road)}, самый крутой шаг вниз {row[2]}")
    ET.indent(root, "\t")
    FILE.write_bytes(('<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n").encode("utf-8"))


def check(bench):
    bad, lines, length = 0, [], {}
    for n, road in enumerate(ET.parse(FILE).getroot().iter("road")):
        points = [tuple(int(p.get(k)) for k in "xyz") for p in road.iter("point")]
        for name, end in ((road.get("from"), points[0]), (road.get("to"), points[-1])):
            if math.dist(end[:2], TOWNS[name][:2]) > 200:
                print(f"{name}: конец дороги не в городе: {end}")
                bad += 1
        lines += [f"move {n}/{i} " + " ".join(map(str, a + b)) for i, (a, b) in enumerate(zip(points, points[1:]))]
        length[n] = sum(math.dist(a[:2], b[:2]) for a, b in zip(points, points[1:]))
    for key, row in bench.run(bench.server / "game/data/geodata", lines).items():
        if row[0] != "true":
            print(f"отрезок {key} не проходится")
            bad += 1
    print(f"дорог {len(length)}, отрезков {len(lines)}, не проходится {bad}")
    return bad


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--home", type=Path, default=ROOT)
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()
    with tempfile.TemporaryDirectory(prefix="caravan_") as tmp:
        bench = geo_paths.Bench(a.home, Path(tmp), 1)
        if not a.check:
            build(bench, geo_paths.read_spots(bench.server / "game/data/L2HubHuntSpots.xml"))
        return 1 if check(bench) else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
