# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""pawn_trouble.py — разбор проблем пешек из отчётов пользователей (docs/PHANTOMS.md, «Проблемы пешек»).

    python -X utf8 tools/pawn_trouble.py <отчёт.zip | свод.json | папка>… [--chronicle ct26_highfive] [--top 30] [--all] [--json файл]

Сводит `L2HubPawnTrouble.json` из отчётов по местам. Два отчёта одного мира — один мир: берётся свежий, чтобы один и тот же случай не считался дважды.
В работу идёт место, где с одной бедой столкнулись разные пешки хотя бы в двух мирах на одном наборе геодаты: одиночный случай чаще бой, толпа или моб за стеной, а не карта.
`--all` — показать и остальные. Колонка «бой» — доля случаев в бою: где она высока, дело скорее в драке, чем в проходе.
"""
import argparse
import json
import sys
import zipfile
from collections import defaultdict
from pathlib import Path

FILE = "L2HubPawnTrouble.json"
CELL, LAYER, DEATH_CELL = 128, 256, 1024  # как в PhantomTroubleModel
TITLES = {"STUCK": "застревают", "FROZE": "застывают", "NO_WAY": "нет дороги", "DIED": "гибнут"}
WORLDS, PAWNS = 2, 3


def sources(paths: list[Path]):
    """(откуда, хроника, свод) из zip-отчётов, папок и голых JSON."""
    for path in paths:
        if path.is_dir():
            yield from sources(sorted(p for p in path.rglob("*") if p.name == FILE or p.suffix == ".zip"))
        elif path.suffix == ".zip":
            try:
                with zipfile.ZipFile(path) as z:
                    for name in z.namelist():
                        if name.endswith("/" + FILE):
                            yield path.name, name.split("/")[0], json.loads(z.read(name))
            except (zipfile.BadZipFile, ValueError) as e:
                print(f"{path.name}: не читается ({e})", file=sys.stderr)
        else:
            data = json.loads(path.read_text(encoding="utf-8"))
            yield path.name, data.get("chronicle") or "?", data


def key(row: dict) -> tuple:
    cell = DEATH_CELL if row["kind"] == "DIED" else CELL
    return row["kind"], row["x"] // cell, row["y"] // cell, row["z"] // LAYER


def worlds(found) -> dict[tuple, dict]:
    """Мир — хроника, набор геодаты и день, с которого он пишет свод; из отчётов одного мира остаётся последний."""
    out = {}
    for origin, chronicle, data in found:
        # Своды разных версий не складываются: с версии 2 смерти от игроков и отказы из города бедой не считаются.
        world = (chronicle, data.get("geodata"), data.get("version") or 1, data.get("since"))
        fresh = max((r.get("last", 0) for r in data.get("places", [])), default=0)
        if world not in out or fresh >= out[world][0]:
            out[world] = (fresh, origin, data)
    return {w: d for w, (_, _, d) in out.items()}


def merge(by_world: dict[tuple, dict]) -> list[dict]:
    places = defaultdict(list)
    for (chronicle, geodata, version, since), data in by_world.items():
        for row in data.get("places", []):
            places[(chronicle, geodata, version, *key(row))].append((since, row))
    out = []
    for (chronicle, geodata, _, kind, *_), rows in places.items():
        best = max(rows, key=lambda r: r[1]["count"])[1]
        count = sum(r["count"] for _, r in rows)
        # В файле сервера pawns — отпечатки, в отчёте — уже число.
        pawns = sum(len(r["pawns"]) if isinstance(r["pawns"], list) else r["pawns"] for _, r in rows)
        out.append({"chronicle": chronicle, "geodata": geodata, "kind": kind, "worlds": len({s for s, _ in rows}), "pawns": pawns, "count": count,
                    "fight": round(100 * sum(r["fight"] for _, r in rows) / count), "x": best["x"], "y": best["y"], "z": best["z"], "to": best.get("to"), "spot": best.get("spot", ""),
                    **{k: best[k] for k in ("intention", "skillRange", "targetDistance", "visible") if k in best},
                    "mob": best.get("mob", 0), "levels": [min(r["minLevel"] for _, r in rows), max(r["maxLevel"] for _, r in rows)]})
    for row in out:
        row["work"] = row["worlds"] >= WORLDS and row["pawns"] >= PAWNS
    return sorted(out, key=lambda r: (not r["work"], -r["worlds"], -r["count"]))


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="+", type=Path)
    ap.add_argument("--chronicle")
    ap.add_argument("--top", type=int, default=30)
    ap.add_argument("--all", action="store_true")
    ap.add_argument("--json", type=Path)
    a = ap.parse_args()
    by_world = {w: d for w, d in worlds(sources(a.paths)).items() if not a.chronicle or w[0] == a.chronicle}
    rows = merge(by_world)
    print(f"миров {len(by_world)}, мест {len(rows)}, в работу {sum(r['work'] for r in rows)}")
    for r in [r for r in rows if a.all or r["work"]][:a.top]:
        to = f" → {r['to'][0]}, {r['to'][1]}, {r['to'][2]}" if r["to"] else ""
        freeze = ""
        if r.get("intention"):
            sight = "видна" if r.get("visible") is True else "не видна" if r.get("visible") is False else "нет данных"
            distance, reach = (r[k] if type(r.get(k)) is int else -1 for k in ("targetDistance", "skillRange"))
            freeze = f" | {r['intention']}, цель {sight}, расстояние {distance if distance >= 0 else '—'}, дальность навыка {reach if reach >= 0 else '—'}"
        print(f"{r['chronicle']} {TITLES.get(r['kind'], r['kind'])}: миров {r['worlds']}, пешек {r['pawns']}, раз {r['count']}, бой {r['fight']} % | {r['x']}, {r['y']}, {r['z']}{to}"
              f" | {r['spot'] or '—'} | ур. {r['levels'][0]}–{r['levels'][1]}" + (f" | моб {r['mob']}" if r["mob"] else "") + freeze)
    if a.json:
        a.json.write_text(json.dumps(rows, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
