# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Дороги каравана (docs/PHANTOMS.md, 4.241): пеший путь между городами по геодате High Five классами самого сервера, без запуска мира.

    python -X utf8 tools/caravan_roads.py [--home <корень с servers/ и runtime/>] [--check] [--horde]

Пишет phantoms/ct26_highfive/dist/game/data/L2HubCaravanRoads.xml. С --horde работает только с L2HubHordeRoads.xml.
Поиск — тот же, что у дороги из города (PhantomTownRoads). В ход идут прямые, которые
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
HORDE_FILE = FILE.with_name("L2HubHordeRoads.xml")
# Названия — как у MapRegionData.getClosestTownName.
TOWNS = {
    "Gludio Castle Town": (-12672, 122776, -3116),
    "Dion Castle Town": (15670, 142983, -2705),
    "Giran Castle Town": (83400, 147943, -3404),
    "Oren Castle Town": (82956, 53162, -1495),
    "Heine Town": (111455, 219400, -3544),
    "Aden Castle Town": (146783, 25808, -2008),
    "Goddard Town": (148024, -55281, -2728),
    "Rune Town": (43835, -47749, -792),
    "Town of Schuttgart": (87126, -143520, -1288),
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
# Второй список доступен только орде. Уровень охраны ей не нужен.
HORDE_ROADS = (
    ("Giran Castle Town", "Heine Town", 0),
    ("Oren Castle Town", "Aden Castle Town", 0),
    ("Rune Town", "Goddard Town", 0),
    ("Goddard Town", "Rune Town", 0),
    ("Goddard Town", "Town of Schuttgart", 0),
)
# Западный мост Хейна и подъём к Шутгарту. В обратную сторону проходимы другие склоны.
VIA = {
    "Heine Town": ((103312, 218096, -3584), (110096, 217184, -3744)),
    "Town of Schuttgart": ((95478, -127008, -3512), (89046, -135840, -2512)),
}
AROUND = 26000  # насколько в стороне от прямой смотреть охотничьи места


def build(bench, spots, horde=False):
    routes = HORDE_ROADS if horde else ROADS
    lines, stops = [], []
    for i, (a, b, _) in enumerate(routes):
        via = VIA.get(b, ()) if horde else ()
        route = (TOWNS[a], *via, TOWNS[b])
        stops.append(route)
        for j, (p, q) in enumerate(zip(route, route[1:])):
            n = f"{i}/{j}"
            (x0, x1), (y0, y1) = sorted((p[0], q[0])), sorted((p[1], q[1]))
            near = [s for s in spots if x0 - AROUND < s["x"] < x1 + AROUND and y0 - AROUND < s["y"] < y1 + AROUND]
            ends = " ".join(map(str, p + q))
            lines += [f"road {n}/safe {ends} 0 0 " + " ".join(f"{s['x']} {s['y']} {s['z']}" for s in near), f"road {n}/free {ends}"]
    got = bench.run(bench.server / "game/data/geodata", lines)
    root = ET.Element("roads")
    who = "орды" if horde else "каравана"
    root.append(ET.Comment(f" L2Hub: дороги {who}, собраны tools/caravan_roads.py по геодате, руками не править. "))
    for i, (a, b, level) in enumerate(routes):
        points = [TOWNS[a]]
        length = drop = 0
        for j, end in enumerate(stops[i][1:]):
            n = f"{i}/{j}"
            # READY бывает и под мостом, точно под целью. Проверяем также высоту стыка.
            for row in (got[f"{n}/safe"], got[f"{n}/free"]):
                if row[0] != "READY":
                    continue
                v = list(map(int, row[3].split()))
                if v and len(v) % 3 == 0 and tuple(v[-3:]) == end:
                    points.extend(zip(v[::3], v[1::3], v[2::3]))
                    length += int(row[1])
                    drop = max(drop, int(row[2]))
                    break
            else:
                raise SystemExit(f"{a} -> {b}: дороги к {end} нет")
        road = ET.SubElement(root, "road", {"from": a, "to": b, "level": str(level), "length": str(length)})
        for point in points:
            ET.SubElement(road, "point", dict(zip("xyz", map(str, point))))
        print(f"{a} -> {b}: {length}, точек {len(road)}, самый крутой шаг вниз {drop}")
    ET.indent(root, "\t")
    file = HORDE_FILE if horde else FILE
    file.write_bytes(('<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n").encode("utf-8"))


def check(bench, horde=False):
    bad, lines, length = 0, [], {}
    expected = {(a, b) for a, b, _ in (HORDE_ROADS if horde else ROADS)}
    for n, road in enumerate(ET.parse(HORDE_FILE if horde else FILE).getroot().iter("road")):
        pair = road.get("from"), road.get("to")
        points = [tuple(int(p.get(k)) for k in "xyz") for p in road.iter("point")]
        if pair not in expected or len(points) < (3 if horde else 2):
            print(f"лишняя, повторная или короткая дорога {pair}")
            bad += 1
            continue
        expected.remove(pair)
        for name, end in ((road.get("from"), points[0]), (road.get("to"), points[-1])):
            if (horde and end != TOWNS[name]) or math.dist(end[:2], TOWNS[name][:2]) > 200:
                print(f"{name}: конец дороги не в городе: {end}")
                bad += 1
        lines += [f"move {n}/{i} " + " ".join(map(str, a + b)) for i, (a, b) in enumerate(zip(points, points[1:]))]
        length[n] = sum(math.dist(a[:2], b[:2]) for a, b in zip(points, points[1:]))
    for pair in sorted(expected):
        print(f"пропущена дорога {pair}")
        bad += 1
    results = bench.run(bench.server / "game/data/geodata", lines) if lines else {}
    for line in lines:
        key = line.split()[1]
        row = results.get(key, ["missing"])
        if row[0] != "true":
            print(f"отрезок {key} не проходится")
            bad += 1
    print(f"дорог {len(length)}, отрезков {len(lines)}, не проходится {bad}")
    return bad


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--home", type=Path, default=ROOT)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--horde", action="store_true", help="только дополнительные дороги орды")
    a = ap.parse_args()
    with tempfile.TemporaryDirectory(prefix="caravan_") as tmp:
        bench = geo_paths.Bench(a.home, Path(tmp), 1)
        if not a.check:
            build(bench, geo_paths.read_spots(bench.server / "game/data/L2HubHuntSpots.xml"), a.horde)
        return 1 if check(bench, a.horde) else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
