# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Данные модуля, посчитанные по геодате, — заново по другому набору геодаты, со сравнением (docs/RELEASE.md, «Наборы геодаты»).

После смены набора геодаты (python -m l2hub.cli geodata <id> use …) устаревают файлы, которые генераторы считали по
прежней геодате: споты охотников, дома фантомов и всё, что пишет tools/fake_players.py (phantoms/<id>/dist/game/data),
точки баффера и GM-шопа у гейткиперов — tools/town_npcs.py (новый файл L2HubTownNpcs.xml в patches/<id>/0003-…patch),
у High Five ещё фарм-споты x10 — tools/x10_farm_spots.py.

    python -X utf8 tools/geodata_regen.py <id> --geodata <папка XX_YY.l2j> [--data <датапак>] [--out <папка>] [--write]

Без --write в репозиторий ничего не пишется: генераторы пишут во временную папку (или в --out), а здесь печатается
сравнение с тем, что в репозитории сейчас:
  споты охотников — сколько входов появилось, пропало, сдвинулось (и на сколько по Z), какие имена спотов пропали или
    появились (опыт пешек хранится по имени спота, PhantomLearning, Choice.track) и сколько ключей name@x,y сменилось
    (привычки завсегдатаев, PhantomRegulars.key);
  дома фантомов и спавны фейков — сколько точек сдвинулось;
  точки у гейткиперов — какие сдвинулись;
  остальные файлы — совпали или нет.
С --write изменившиеся файлы встают на место (перевод строк — как у файла в репозитории), у town_npcs — новое
содержимое файла в патче 0003 (там он целиком новый файл) и index-строка патча.

Датапак по умолчанию — servers/<id>/<build из profiles/<id>.json>/dist/game/data рядом с этим репозиторием. Путь к
датапаку должен содержать id хроники: fake_players.py по нему включает волны охотников и личную пачку High Five.
Генератор детерминирован: на текущей геодате сравнение должно быть пустым (самопроверка).
"""

import argparse
import collections
import hashlib
import json
import math
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
TOWN_REL = "dist/game/data/spawns/Custom/L2HubTownNpcs.xml"
SPOTS = "L2HubHuntSpots.xml"
PHANTOMS = "L2HubPhantoms.xml"
FAKE_SPAWNS = "spawns/Custom/L2HubFakePlayers.xml"
MOVE_XY = 3000      # дальше этого вход спота с тем же именем считается не сдвинутым, а другим (пропал + появился)
SPOT_ATTRS = ("level", "min", "max", "region", "radius", "mobs", "guide")


# ---------- разбор ----------

def parse_spots(data: bytes) -> list[dict]:
    out = []
    for e in ET.fromstring(data).iter("spot"):
        s = {k: e.get(k) for k in SPOT_ATTRS}
        s.update(name=e.get("name"), x=int(e.get("x")), y=int(e.get("y")), z=int(e.get("z")))
        out.append(s)
    return out


def key(s: dict) -> str:
    """Ключ спота у завсегдатаев (PhantomRegulars.key): имя и точка входа."""
    return f"{s['name']}@{s['x']},{s['y']}"


def compare_spots(old: list[dict], new: list[dict]) -> dict:
    """Входы спотов старые против новых. Пара — то же имя и та же точка XY (сдвиг только по Z), затем — то же имя и
    ближайшая точка не дальше MOVE_XY (сдвиг). Остальное — пропало или появилось."""
    rest_old = list(range(len(old)))
    rest_new = list(range(len(new)))
    pairs = []
    by_xy = collections.defaultdict(list)
    for j in rest_new:
        by_xy[(new[j]["name"], new[j]["x"], new[j]["y"])].append(j)
    left = []
    for i in rest_old:
        bucket = by_xy.get((old[i]["name"], old[i]["x"], old[i]["y"]))
        if bucket:
            pairs.append((i, bucket.pop(0)))
        else:
            left.append(i)
    used_new = {j for _, j in pairs}
    free = [j for j in rest_new if j not in used_new]
    cand = sorted((math.dist((old[i]["x"], old[i]["y"]), (new[j]["x"], new[j]["y"])), i, j)
                  for i in left for j in free if old[i]["name"] == new[j]["name"])
    taken_o, taken_n, moved = set(), set(), []
    for d, i, j in cand:
        if d <= MOVE_XY and i not in taken_o and j not in taken_n:
            taken_o.add(i)
            taken_n.add(j)
            moved.append((i, j))
    gone = [old[i] for i in left if i not in taken_o]
    appeared = [new[j] for j in free if j not in taken_n]
    dz = [abs(new[j]["z"] - old[i]["z"]) for i, j in pairs + moved]
    old_names, new_names = {s["name"] for s in old}, {s["name"] for s in new}
    old_keys, new_keys = {key(s) for s in old}, {key(s) for s in new}
    return {
        "old": len(old), "new": len(new), "same_xy": len(pairs), "moved_xy": len(moved),
        "moved_xy_max": max((round(math.dist((old[i]["x"], old[i]["y"]), (new[j]["x"], new[j]["y"]))) for i, j in moved), default=0),
        "z_changed": sum(1 for v in dz if v), "z_max": max(dz, default=0),
        "z_buckets": {b: sum(1 for v in dz if lo < v <= hi) for b, lo, hi in (("1–16", 0, 16), ("17–64", 16, 64), ("65–256", 64, 256), (">256", 256, 10**9))},
        "attrs_changed": sum(1 for i, j in pairs + moved if any(old[i][a] != new[j][a] for a in SPOT_ATTRS)),
        "gone": len(gone), "appeared": len(appeared),
        "names_gone": sorted(old_names - new_names), "names_new": sorted(new_names - old_names),
        "keys_gone": len(old_keys - new_keys), "keys_new": len(new_keys - old_keys),
    }


def parse_phantom_homes(data: bytes) -> dict[str, tuple[int, int, int]]:
    return {e.get("name"): (int(e.get("x")), int(e.get("y")), int(e.get("z"))) for e in ET.fromstring(data).iter("phantom")}


NPC_LINE = re.compile(r'<npc id="(\d+)" x="(-?\d+)" y="(-?\d+)" z="(-?\d+)"[^>]*/>\s*<!--\s*(.*?)\s*-->')


def parse_spawn_points(data: bytes) -> dict[str, tuple[int, int, int]]:
    """Точки спавна с подписью: «id подпись» -> (x, y, z). Подпись — комментарий генератора (кто и где)."""
    out = {}
    for m in NPC_LINE.finditer(data.decode("utf-8")):
        k = f"{m[1]} {m[5]}"
        n, base = 2, k
        while k in out:
            k, n = f"{base} #{n}", n + 1
        out[k] = (int(m[2]), int(m[3]), int(m[4]))
    return out


def compare_points(old: dict, new: dict) -> dict:
    moved = [(k, old[k], new[k]) for k in old if k in new and old[k] != new[k]]
    return {"old": len(old), "new": len(new), "moved": moved, "gone": sorted(set(old) - set(new)), "appeared": sorted(set(new) - set(old))}


def changed_lines(old: bytes, new: bytes) -> int:
    a, b = collections.Counter(old.splitlines()), collections.Counter(new.splitlines())
    return sum((a - b).values()) + sum((b - a).values())


# ---------- перевод строк и патч ----------

def eol_like(new: bytes, old: bytes | None) -> bytes:
    """new в переводе строк old: весь CRLF — в CRLF, весь LF — в LF; смешанный или файла нет — как есть."""
    if old is None:
        return new
    lf = new.replace(b"\r\n", b"\n")
    crlf, total = old.count(b"\r\n"), old.count(b"\n")
    if total and crlf == total:
        return lf.replace(b"\n", b"\r\n")
    if crlf == 0:
        return lf
    return new


def _sections(patch: bytes) -> list[tuple[int, int]]:
    starts = [m.start() for m in re.finditer(rb"^diff --git ", patch, re.MULTILINE)]
    return list(zip(starts, starts[1:] + [len(patch)]))


def patch_new_file(patch: bytes, rel: str) -> tuple[int, int, bytes] | None:
    """Новый файл rel в патче (--- /dev/null, один кусок): (начало, конец секции, содержимое) или None."""
    for a, b in _sections(patch):
        sec = patch[a:b]
        if re.search(rb"^\+\+\+ b/" + re.escape(rel.encode()) + rb"\r?$", sec, re.MULTILINE) and re.search(rb"^--- /dev/null\r?$", sec, re.MULTILINE):
            lines = sec.splitlines(keepends=True)
            hunks = [i for i, ln in enumerate(lines) if ln.startswith(b"@@")]
            if len(hunks) != 1:
                return None
            body = lines[hunks[0] + 1:]
            content = b"".join(ln[1:] for ln in body if ln.startswith(b"+"))
            if any(ln.startswith(b"\\") for ln in body):  # «\ No newline at end of file»
                content = content.rstrip(b"\r\n")
            return a, b, content
    return None


def blob_sha(content: bytes) -> str:
    return hashlib.sha1(b"blob %d\0" % len(content) + content).hexdigest()  # noqa: S324 — id объекта git, не защита


def patch_replace_new_file(patch: bytes, rel: str, content: bytes) -> bytes:
    """Патч, где новый файл rel заменён на content (перевод строк — как у прежнего содержимого в патче)."""
    found = patch_new_file(patch, rel)
    if not found:
        raise ValueError(f"в патче нет нового файла {rel} одним куском")
    a, b, old = found
    content = eol_like(content, old)
    sec = patch[a:b].splitlines(keepends=True)
    h = next(i for i, ln in enumerate(sec) if ln.startswith(b"@@"))
    eol = b"\r\n" if sec[h].endswith(b"\r\n") else b"\n"
    lines = content.splitlines(keepends=True)
    head = [re.sub(rb"^(index 0+\.\.)[0-9a-f]+", lambda m: m[1] + blob_sha(content)[:7].encode(), ln) for ln in sec[:h]]
    body = [b"+" + ln for ln in lines]
    if lines and not lines[-1].endswith(b"\n"):
        body[-1] += eol
        body.append(b"\\ No newline at end of file" + eol)
    return patch[:a] + b"".join(head) + f"@@ -0,0 +1,{len(lines)} @@".encode() + eol + b"".join(body) + patch[b:]


# ---------- генераторы ----------

def run(args: list, cwd: Path, check: bool = True) -> subprocess.CompletedProcess:
    r = subprocess.run([sys.executable, "-X", "utf8", *map(str, args)], cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if check and r.returncode:
        sys.exit(f"{args[0] if args[0] != '-I' else args[1]}: код {r.returncode}\n{r.stdout[-2000:]}\n{r.stderr[-3000:]}")
    return r


def default_data(cid: str) -> Path | None:
    prof = ROOT / "profiles" / f"{cid}.json"
    build = json.loads(prof.read_text(encoding="utf-8")).get("build") if prof.is_file() else None
    d = ROOT / "servers" / cid / build / "dist" / "game" / "data" if build else None
    return d if d and d.is_dir() else None


def town_patch(cid: str) -> Path | None:
    for f in sorted((ROOT / "patches" / cid).glob("*.patch")):
        if patch_new_file(f.read_bytes(), TOWN_REL):
            return f
    return None


def generate(cid: str, data: Path, geodata: Path, out: Path) -> dict[str, Path]:
    """Генераторы в out: phantoms/ (fake_players.py), town/ (town_npcs.py), x10/ (x10_farm_spots.py, если он у хроники есть).
    {путь в репозитории относительно ROOT: файл в out}."""
    repo_data = ROOT / "phantoms" / cid / "dist" / "game" / "data"
    made: dict[str, Path] = {}
    ph = out / "phantoms"
    print(f"fake_players.py → {ph} (пара минут)…", flush=True)
    run(["-I", TOOLS / "fake_players.py", data, geodata, ph], ROOT)
    for f in sorted(p for p in ph.rglob("*") if p.is_file()):
        made[(repo_data / f.relative_to(ph)).relative_to(ROOT).as_posix()] = f
    tp = town_patch(cid)
    if tp:
        found = patch_new_file(tp.read_bytes(), TOWN_REL)
        switches = b"<group " in found[2]
        target = out / "town" / "L2HubTownNpcs.xml"
        print(f"town_npcs.py → {target}…", flush=True)
        r = run(["-I", TOOLS / "town_npcs.py", data, geodata, target, *(["--switches"] if switches else [])], ROOT, check=False)
        if not target.is_file():
            sys.exit(f"town_npcs.py: код {r.returncode}\n{r.stdout[-2000:]}\n{r.stderr[-3000:]}")
        if "НЕ РАССТАВЛЕНО" in r.stdout:
            print("  town_npcs.py: " + r.stdout[r.stdout.index("НЕ РАССТАВЛЕНО"):].strip().replace("\n", "\n  "))
        made[tp.relative_to(ROOT).as_posix() + "::" + TOWN_REL] = target
    if (repo_data / "L2HubX10FarmSpots.xml").is_file():
        x10 = out / "x10"
        print(f"x10_farm_spots.py → {x10}…", flush=True)
        run([TOOLS / "x10_farm_spots.py", data, geodata, ph / SPOTS, x10], ROOT)  # без -I: ему нужен town_npcs рядом
        for f in sorted(p for p in x10.rglob("*") if p.is_file()):
            made[(repo_data / f.relative_to(x10)).relative_to(ROOT).as_posix()] = f
    return made


def current(rel: str) -> bytes | None:
    if "::" in rel:
        patch, inner = rel.split("::")
        found = patch_new_file((ROOT / patch).read_bytes(), inner)
        return found[2] if found else None
    f = ROOT / rel
    return f.read_bytes() if f.is_file() else None


# ---------- отчёт ----------

def report(made: dict[str, Path]) -> list[str]:
    """Печать сравнения; что изменилось (ключи made)."""
    changed = []
    for rel, f in made.items():
        new, old = f.read_bytes(), current(rel)
        same = old is not None and eol_like(new, old) == old
        name = rel.split("::")[-1]
        print(f"\n{'совпал' if same else 'новый' if old is None else 'ИЗМЕНИЛСЯ'}: {rel}")
        if same:
            continue
        changed.append(rel)
        if old is None:
            continue
        if name.endswith(SPOTS):
            c = compare_spots(parse_spots(old), parse_spots(new))
            print(f"  входов: было {c['old']}, стало {c['new']}; на месте по XY {c['same_xy']}, сдвинулось по XY {c['moved_xy']}"
                  f" (до {c['moved_xy_max']}), пропало {c['gone']}, появилось {c['appeared']}")
            print(f"  Z сменился у {c['z_changed']} (до {c['z_max']}): " + ", ".join(f"{k}: {v}" for k, v in c["z_buckets"].items()))
            print(f"  уровень, мобы, радиус и прочее сменились у {c['attrs_changed']}")
            print(f"  имена спотов (опыт пешек — по имени): пропало {len(c['names_gone'])}, появилось {len(c['names_new'])}")
            for label, names in (("    пропали", c["names_gone"]), ("    появились", c["names_new"])):
                if names:
                    print(f"{label}: " + "; ".join(names[:40]) + (f" … ещё {len(names) - 40}" if len(names) > 40 else ""))
            print(f"  ключей name@x,y (привычки завсегдатаев): сменилось {c['keys_gone']} из {c['old']}, новых {c['keys_new']}")
        elif name.endswith(PHANTOMS):
            c = compare_points(parse_phantom_homes(old), parse_phantom_homes(new))
            dz = [abs(n[2] - o[2]) for _, o, n in c["moved"]]
            print(f"  домов фантомов: {c['old']}, сдвинулось {len(c['moved'])} (Z до {max(dz, default=0)}), пропало {len(c['gone'])}, появилось {len(c['appeared'])}")
        elif name.endswith((FAKE_SPAWNS, "L2HubTownNpcs.xml")):
            c = compare_points(parse_spawn_points(old), parse_spawn_points(new))
            print(f"  точек: {c['old']}, сдвинулось {len(c['moved'])}, пропало {len(c['gone'])}, появилось {len(c['appeared'])}")
            for k, o, n in c["moved"]:
                print(f"    {k}: {o[0]} {o[1]} {o[2]} -> {n[0]} {n[1]} {n[2]}")
            for k in c["gone"]:
                print(f"    пропала: {k}")
            for k in c["appeared"]:
                print(f"    появилась: {k}")
        else:
            print(f"  строк отличается: {changed_lines(old, new)}")
    return changed


def write(made: dict[str, Path], changed: list[str]) -> None:
    for rel in changed:
        new = made[rel].read_bytes()
        if "::" in rel:
            patch, inner = rel.split("::")
            p = ROOT / patch
            p.write_bytes(patch_replace_new_file(p.read_bytes(), inner, new))
            print(f"записан: {patch} (файл {inner})")
        else:
            p = ROOT / rel
            old = p.read_bytes() if p.is_file() else None
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(eol_like(new, old))
            print(f"записан: {rel}")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("chronicle")
    ap.add_argument("--geodata", type=Path, required=True, help="папка с XX_YY.l2j нового набора")
    ap.add_argument("--data", type=Path, help="датапак сборки (по умолчанию servers/<id>/<build>/dist/game/data)")
    ap.add_argument("--out", type=Path, help="куда генераторам писать (по умолчанию — временная папка)")
    ap.add_argument("--write", action="store_true", help="изменившиеся файлы — в репозиторий")
    a = ap.parse_args()
    cid = a.chronicle
    data = a.data or default_data(cid)
    if not data or not (data / "xsd" / "spawns.xsd").is_file():
        sys.exit(f"Нет датапака {data or f'servers/{cid}/…/dist/game/data'} — укажи --data")
    if cid not in data.resolve().parts:
        print(f"ВНИМАНИЕ: в пути датапака нет «{cid}» — fake_players.py не узнает хронику (волны охотников и пачка High Five)")
    if not (ROOT / "phantoms" / cid / "dist" / "game" / "data" / SPOTS).is_file():
        sys.exit(f"У {cid} нет данных модуля фантомов в phantoms/{cid}/dist")
    if not list(a.geodata.glob("*.l2j")):
        sys.exit(f"В {a.geodata} нет файлов XX_YY.l2j")
    out = a.out or Path(tempfile.mkdtemp(prefix=f"geodata_regen_{cid}_"))
    made = generate(cid, data, a.geodata, out)
    changed = report(made)
    print(f"\nизменилось файлов: {len(changed)} из {len(made)}; вывод генераторов — {out}")
    if a.write and changed:
        print()
        write(made, changed)
        print("\nДальше: пересобрать сервер (python -m l2hub.cli build <id> или scripts/server_build.ps1), горожан-фейков — "
              "tools/l2hub_town_fakes.py <id> --write (он берёт геодату развёрнутого сервера: после смены набора).")
        if cid == "ct26_highfive":
            print("Epilogue живёт на геодате High Five: geodata epilogue get h5_client, use h5_client и этот же скрипт для epilogue.")
    elif not a.write:
        print("Репозиторий не тронут (без --write).")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
