# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проходимость двух наборов геодаты классами самого сервера, без запуска мира (docs/GEODATA_H5.md, «Критерий включения в рецепт»).

    python -X utf8 tools/geo_paths.py <основа> <кандидат> [--home <корень>] [--regions 22_16,…] [--explain] [--threads 1]
    python -X utf8 tools/geo_paths.py <набор> --towns [--home <корень>] [--classes <папка>]

<основа> и <кандидат> — папки с XX_YY.l2j. Сервер High Five не запускается и не меняется: берутся его собранные классы (servers/ct26_highfive/server/libs),
Doors.xml и L2HubHuntSpots.xml, а чтение геодаты, прямая и маршрут охотника — его же GeoEngine и PhantomPath. Двери закрыты, как при старте мира; живых
мобов, заборов и боя на стенде нет.

Что сравнивается в регионах, файлы которых различаются (или в --regions):
  маршруты — от входа каждого спота и семи точек вокруг него до восьми ближайших по силам спотов не дальше 12000 (WALK_TRAVEL): столько охотник ходит
    ногами. Один старт ничего не доказывает: сетка поиска отсчитывается от него, и сдвиг на полшага открывает или закрывает узкий проход;
  прямые — от входа спота 16 лучей на 300 и 700: до скольких точек вокруг можно дойти без обхода.
Маршрут «найден», если на кандидате он есть хотя бы от половины стартов сверх основы, «потерян» — наоборот (GAP). Дорога, которая проваливается ниже
обоих концов больше чем на 1500 (под картой у пещер есть пол), маршрутом не считается. Потерянный маршрут — код возврата 1.

--explain разбирает каждый найденный и потерянный маршрут: заливка с клетки на клетку показывает, есть ли дорога вообще (READY), закрыт ли карман (CLOSED),
и какие именно шаги дороги закрыты на другом наборе — координаты, высота, маска. Так отличают ошибку клеток от сетки поиска: дорога по клеткам есть, а
маршрута нет — виноват поиск с шагом 96, а не геодата.

--towns: выход из городов (docs/PHANTOMS.md, 4.237). От каждой точки, куда ставит возврат в город: дойдёт ли охотник до гейткипера, и до каких спотов не дальше 12000 есть
дорога — обычным поиском (окно 3000) и поиском PhantomTownRoads. Потерянных нет — код возврата 0, недоступный гейткипер на код не влияет: в Хейне это острова.
--classes — свежие классы модуля (javac) поверх GameServer.jar, если сервер собран раньше правки.
"""

import argparse
import filecmp
import math
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "tools" / "geo_paths"
MAIN = "org.l2jmobius.gameserver.managers.phantom.GeoPaths"
WALK_TRAVEL = 12000     # PhantomHunterManager.WALK_TRAVEL
NEAREST = 8
LEVEL_GAP = 3
STARTS = [(0, 0)] + [(int(r * math.cos(a)), int(r * math.sin(a))) for r, a in ((150, 0.4), (150, 2.5), (150, 4.6), (280, 1.4), (280, 2.9), (280, 4.3), (280, 5.8))]
GAP = 0.5
FALL = 1500
RAYS = [(r, a * math.pi / 8) for r in (300, 700) for a in range(16)]
FLOOD_WINDOW, FLOOD_CELLS = 9000, 1_500_000
GATE_RANGE, GATE_AWAY = 7000, 10000     # PhantomGates.RANGE и AWAY
TOWN_ROAD = 18000       # PhantomTownRoads.LONGEST
SEP = ";" if sys.platform == "win32" else ":"


def region(x: int, y: int) -> str:
    return f"{x // 32768 + 20}_{y // 32768 + 18}"


def read_spots(path: Path) -> list[dict]:
    return [{"name": s.get("name"), **{k: int(s.get(k)) for k in ("x", "y", "z", "radius", "min", "max")}} for s in ET.parse(path).iter("spot")]


def read_doors(path: Path) -> list[str]:
    """Закрытые при старте двери в виде строк для DoorData стенда."""
    rows = []
    for d in ET.parse(path).iter("door"):
        if d.get("default_status") == "open" or d.get("check_collision") == "false":
            continue
        nodes = [d.get(f"node{i}").split(",") for i in range(1, 5)]
        low = int(d.get("nodeZ"))
        rows.append(" ".join([n[0] for n in nodes] + [n[1] for n in nodes] + [str(low), str(low + int(d.get("height")))]))
    return rows


def changed_regions(base: Path, other: Path) -> set[str]:
    names = {f.stem for d in (base, other) for f in d.glob("*.l2j")}
    return {n for n in names if not (base / f"{n}.l2j").is_file() or not (other / f"{n}.l2j").is_file()
            or not filecmp.cmp(base / f"{n}.l2j", other / f"{n}.l2j", shallow=False)}


def pairs(spots: list[dict], regions: set[str]) -> list[tuple[int, int]]:
    out = []
    for i, a in enumerate(spots):
        near = sorted((math.dist((a["x"], a["y"]), (b["x"], b["y"])), j) for j, b in enumerate(spots)
                      if j != i and b["min"] <= a["max"] + LEVEL_GAP and b["max"] >= a["min"] - LEVEL_GAP)
        out += [(i, j) for d, j in near[:NEAREST] if d <= WALK_TRAVEL and {region(a["x"], a["y"]), region(spots[j]["x"], spots[j]["y"])} & regions]
    return out


def passable(row: list[str], ends: int) -> bool:
    """Ответ path — настоящая дорога: маршрут есть и не проваливается под карту. ends — высота нижнего из концов."""
    return row[0] == "READY" and int(row[2]) >= ends - FALL


def verdict(base: dict[str, float], other: dict[str, float]) -> tuple[list[str], list[str], int]:
    """Доли стартов с дорогой -> найденные и потерянные маршруты и число тех, которых нет ни от одного старта на обоих наборах."""
    won = [k for k in base if other[k] - base[k] >= GAP]
    lost = [k for k in base if base[k] - other[k] >= GAP]
    return won, lost, sum(not base[k] and not other[k] for k in base)


class Bench:
    def __init__(self, home: Path, work: Path, threads: int, classes: Path | None = None):
        self.server = home / "servers/ct26_highfive/server"
        self.java = home / "runtime/jdk-27/bin"
        self.work, self.threads = work, threads
        self.libs = (f"{classes}{SEP}" if classes else "") + str(self.server / "libs/*")
        (work / "doors.txt").write_text("\n".join(read_doors(self.server / "game/data/Doors.xml")), encoding="ascii")
        subprocess.run([self.java / "javac", "-encoding", "UTF-8", "-cp", self.libs, "-d", work / "classes", *sorted(SRC.glob("*.java"))], check=True)

    def run(self, folder: Path, lines: list[str]) -> dict[str, list[str]]:
        if not lines:
            return {}
        r = subprocess.run([self.java / "java", f"-XX:ActiveProcessorCount={self.threads}", "-Xmx3g", "-Dstdout.encoding=UTF-8",
                            "-cp", f"{self.work / 'classes'}{SEP}{self.libs}", MAIN, str(folder), str(self.work / "doors.txt")],
                           input="\n".join(lines).encode(), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if r.returncode:
            raise RuntimeError(r.stderr.decode("utf-8", "replace")[-3000:])
        return {p[0]: p[1:] for p in (s.split(";") for s in r.stdout.decode("utf-8").splitlines())}


def explain(bench: Bench, sets: dict[str, Path], spots: list[dict], keys: list[str], good: str, bad: str) -> None:
    def flood(k):
        i, j = map(int, k.split("-"))
        a, b = spots[i], spots[j]
        return f"flood {k} {a['x']} {a['y']} {a['z']} {b['x']} {b['y']} {b['radius']} {FLOOD_WINDOW} {FLOOD_CELLS} 1"
    here, there = (bench.run(sets[s], [flood(k) for k in keys]) for s in (good, bad))
    steps = bench.run(sets[bad], [f"steps {k} {here[k][2]}" for k in keys if here[k][0] == "READY"])
    for k in keys:
        print(f"  {k}: по клеткам {good} — {here[k][0]} ({here[k][1]}), {bad} — {there[k][0]} ({there[k][1]})")
        if k in steps:
            closed, total = steps[k][0], steps[k][1].split(" | ")
            print(f"    дорога набора «{good}» на наборе «{bad}»: закрыто шагов {closed} из {total[0]}")
            for s in total[1:13]:
                print("      " + s)


def town_points(data: Path) -> dict[str, list[tuple[int, ...]]]:
    """Точки возврата по городам, без красных. Регионы без своего города (Камалока, олимпиада) повторяют чужие точки — берётся первый."""
    out: dict[str, list[tuple[int, ...]]] = {}
    for f in sorted((data / "mapregion").glob("*.xml")):
        for r in ET.parse(f).iter("region"):
            points = [tuple(int(p.get(k)) for k in "XYZ") for p in r.iter("respawnPoint") if p.get("isChaotic") != "true"]
            if points and r.get("town") not in out and points not in out.values():
                out[r.get("town")] = points
    return out


def gatekeepers(data: Path) -> list[tuple[int, ...]]:
    """Как PhantomGates: класс Teleporter и обычный список, который ведёт дальше GATE_AWAY."""
    kinds = {n.get("id") for f in (data / "stats/npcs").rglob("*.xml") for n in ET.parse(f).iter("npc") if n.get("type") == "Teleporter"}
    lists: dict[str, list[tuple[int, int]]] = {}
    for f in (data / "teleporters").rglob("*.xml"):
        for n in ET.parse(f).iter("npc"):
            lists.setdefault(n.get("id"), []).extend((int(at.get("x")), int(at.get("y"))) for t in n.iter("teleport") if t.get("type") in ("NORMAL", "OTHER") for at in t.iter("location"))
    out = set()
    for f in (data / "spawns").rglob("*.xml"):
        for n in ET.parse(f).iter("npc"):
            if n.get("x") and n.get("id") in kinds:
                x, y, z = (int(n.get(k)) for k in "xyz")
                if any(math.dist((x, y), to) > GATE_AWAY for to in lists.get(n.get("id"), [])):
                    out.add((x, y, z))
    return sorted(out)


def towns(bench: Bench, geodata: Path, spots: list[dict]) -> int:
    data = bench.server / "game/data"
    gates, lines, plan = gatekeepers(data), [], {}
    for town, points in town_points(data).items():
        for n, p in enumerate(points):
            near = [g for g in gates if math.dist(p[:2], g[:2]) < GATE_RANGE]
            if not near:
                break
            key = f"{len(plan)}/{n}"
            gate = min(near, key=lambda g: math.dist(p[:2], g[:2]))
            lines.append("gate {}/gate {} {} {} {} {} {}".format(key, *p, *gate))
            for i, s in enumerate(spots):
                if math.dist(p[:2], (s["x"], s["y"])) <= WALK_TRAVEL:
                    ends = f"{p[0]} {p[1]} {p[2]} {s['x']} {s['y']} {s['z']} {s['radius']}"
                    lines += [f"path {key}/{i}/usual {ends}", f"far {key}/{i}/road {ends} {TOWN_ROAD}"]
        else:
            plan[town] = len(points)
    got = bench.run(geodata, lines)
    lost = 0
    for t, (town, count) in enumerate(plan.items()):
        rows = {k: v for k, v in got.items() if k.startswith(f"{t}/")}
        gate = [int(v[1]) for k, v in rows.items() if k.endswith("/gate") and v[0] == "READY"]
        pairs = [(v, rows[k[:-5] + "road"], spots[int(k.split("/")[2])]) for k, v in rows.items() if k.endswith("/usual")]
        usual, road = sum(a[0] == "READY" for a, _, _ in pairs), sum(b[0] == "READY" for _, b, _ in pairs)
        fits = [a[0] == "READY" and int(a[1]) <= TOWN_ROAD and int(a[4]) <= 80 and b[0] != "READY" for a, b, _ in pairs]
        lost += sum(fits)
        lengths = sorted(int(b[1]) for _, b, _ in pairs if b[0] == "READY")
        print(f"{town}: до гейткипера {len(gate)} из {count}" + (f", дорога {min(gate)}–{max(gate)}" if gate else "")
              + (f"; спотов рядом {len({s['name'] + str(s['x']) for _, _, s in pairs})}, пар {len(pairs)}: обычный поиск {usual}, из города {road}"
                 + (f" (длина {lengths[0]}–{lengths[-1]}, обрыв до {max(int(b[4]) for _, b, _ in pairs if b[0] == 'READY')}, до {max(int(b[3]) for _, b, _ in pairs)} мс)" if lengths else "")
                 + f", потеряно {sum(fits)}" if pairs else ""))
    return 1 if lost else 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("base", type=Path)
    ap.add_argument("candidate", type=Path, nargs="?")
    ap.add_argument("--towns", action="store_true", help="выход из городов на одном наборе")
    ap.add_argument("--classes", type=Path, help="свежие классы модуля поверх GameServer.jar")
    ap.add_argument("--home", type=Path, default=ROOT, help="корень с servers/ и runtime/ (по умолчанию — этот репозиторий)")
    ap.add_argument("--regions", help="через запятую; по умолчанию — все, файлы которых различаются")
    ap.add_argument("--explain", action="store_true")
    ap.add_argument("--threads", type=int, default=1)
    a = ap.parse_args()
    if a.towns:
        with tempfile.TemporaryDirectory(prefix="geo_paths_") as tmp:
            bench = Bench(a.home, Path(tmp), a.threads, a.classes)
            return towns(bench, a.base, read_spots(bench.server / "game/data/L2HubHuntSpots.xml"))
    if a.candidate is None:
        ap.error("нужен второй набор или --towns")
    sets = {"основа": a.base, "кандидат": a.candidate}
    regions = set(a.regions.split(",")) if a.regions else changed_regions(a.base, a.candidate)
    print(f"регионы: {', '.join(sorted(regions)) or 'различий нет'}")
    with tempfile.TemporaryDirectory(prefix="geo_paths_") as tmp:
        bench = Bench(a.home, Path(tmp), a.threads, a.classes)
        spots = read_spots(bench.server / "game/data/L2HubHuntSpots.xml")
        todo = pairs(spots, regions)
        # Старт годится, если до него от входа есть прямая на обоих наборах: иначе сравнивались бы разные места.
        probe = [f"move {i}/{n} {spots[i]['x']} {spots[i]['y']} {spots[i]['z']} {spots[i]['x'] + dx} {spots[i]['y'] + dy} {spots[i]['z']}"
                 for i in sorted({i for i, _ in todo}) for n, (dx, dy) in enumerate(STARTS)]
        free = [bench.run(d, probe) for d in sets.values()]
        lines = []
        for i, j in todo:
            p, q = spots[i], spots[j]
            lines += [f"path {i}-{j}/{n} {p['x'] + dx} {p['y'] + dy} {p['z']} {q['x']} {q['y']} {q['z']} {q['radius']}" for n, (dx, dy) in enumerate(STARTS)
                      if not n or all(f[f"{i}/{n}"][0] == "true" for f in free)]
        local = [i for i, s in enumerate(spots) if region(s["x"], s["y"]) in regions]
        for i in local:
            s = spots[i]
            lines += [f"move m{i}/{n} {s['x']} {s['y']} {s['z']} {s['x'] + int(r * math.cos(t))} {s['y'] + int(r * math.sin(t))} {s['z']}" for n, (r, t) in enumerate(RAYS)]
        got = {k: bench.run(d, lines) for k, d in sets.items()}
        share = {}
        for k, rows in got.items():
            found = {}
            for n, v in rows.items():
                if not n.startswith("m"):
                    pair = n.split("/")[0]
                    found.setdefault(pair, []).append(passable(v, min(spots[int(e)]["z"] for e in pair.split("-"))))
            share[k] = {pair: sum(v) / len(v) for pair, v in found.items()}
        won, lost, none = verdict(share["основа"], share["кандидат"])
        print(f"маршрутов {len(todo)}: найдено {len(won)}, потеряно {len(lost)}, нет на обоих {none}; средняя доля стартов с дорогой: "
              + ", ".join(f"{k} {sum(v.values()) / max(1, len(v)):.4f}" for k, v in share.items()))
        for label, keys in (("найден", won), ("потерян", lost)):
            for k in keys:
                p, q = (spots[int(n)] for n in k.split("-"))
                print(f"  {label} {k} ({share['основа'][k]:.0%} -> {share['кандидат'][k]:.0%}): {p['name']} ({p['x']}, {p['y']}, {p['z']}) -> {q['name']} ({q['x']}, {q['y']}, {q['z']})")
        rays = {k: {i: sum(rows[f"m{i}/{n}"][0] == "true" for n in range(len(RAYS))) for i in local} for k, rows in got.items()}
        diff = {i: rays["кандидат"][i] - rays["основа"][i] for i in local}
        print(f"прямые вокруг {len(local)} входов: основа {sum(rays['основа'].values())}, кандидат {sum(rays['кандидат'].values())} из {len(local) * len(RAYS)}; "
              f"стало лучше у {sum(v > 0 for v in diff.values())} входов, хуже у {sum(v < 0 for v in diff.values())}")
        for i in sorted((i for i in local if abs(diff[i]) >= 4), key=diff.get):
            print(f"  {diff[i]:+d} из {len(RAYS)}: {spots[i]['name']} ({spots[i]['x']}, {spots[i]['y']}, {spots[i]['z']})")
        if a.explain:
            for keys, good, bad in ((won, "кандидат", "основа"), (lost, "основа", "кандидат")):
                if keys:
                    explain(bench, sets, spots, keys, good, bad)
    return 1 if lost else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
