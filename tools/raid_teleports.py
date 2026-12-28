# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""raid_teleports.py — телепорты к рейд-боссам в админке (//admin → Teleports → Raid Spawn Locations) по данным самого сервера.

    python -X utf8 tools/raid_teleports.py <исходники хроники> [патч]

Страницы Mobius `html/admin/teleports/raid/raid_*.htm` писали руками, и они разошлись с сервером: чужие имена, старые уровни, боссы не на своей странице, новых нет совсем.
Имя и уровень здесь — из `stats/npcs`, точка — из `raidboss_spawnlist.sql` (закомментированные строки сервер не ставит, их нет и тут). Кого в таблице нет, тех ставят скрипты и инстансы:
такие кнопки остаются на своих точках, уровень — того NPC, которого ставит скрипт (`SCRIPTED`). Без пути к патчу — только показать расхождения; код 1 — они есть.
"""
import difflib
import math
import re
import sys
from pathlib import Path

DIR = "dist/game/data/html/admin/teleports/raid"
PAGES = (20, 30, 40, 50, 60, 70, 80)
SPECIAL = "raid_special.htm"
# Имя на кнопке чужое, а точка совпала с таблицей: тот же босс, ошибка в имени.
SAME = 100
# Кого ставят скрипты High Five: имя на кнопке → NPC. Кристальные пещеры: Kechi 82, Tears 83, Baylor 83; усиленные 84–85 сервер не ставит.
SCRIPTED = {"Gigantic Chaos Golem": (25512,), "Sailren": (29065,), "Shadow of Halisha": (25339,), "Darnel": (25531,), "Kechi": (25532,), "Tears": (25534,), "Demon Prince": (25540,),
            "Ranku": (25542,), "Queen Ant": (29001,), "Baylor": (29099,), "Core": (29006,), "Beleth": (29118,), "Orfen": (29014,), "Zaken": (29022, 29181), "Tyrannosaurus": (22215,),
            "Baium": (29020,), "Antharas": (29068,), "Valakas": (29028,), "Frintezza": (29045,), "Freya": (29179,), "Lilith": (25283,), "Anakim": (25286,)}
# Боссы недели печатей: их ставит SevenSigns, кнопок к ним не было.
ADDED = (("Lilith", 184410, -10111, -5488), ("Anakim", 185000, -13000, -5488))
BUTTON = re.compile(r'<button action="bypass -h admin_move_to (-?\d+) (-?\d+) (-?\d+)" value="([^"]*)"')
WIDE = ' width=240 height=21 back="L2UI_CT1.Button_DF_Down" fore="L2UI_CT1.Button_DF"><br1>'
CELL = ' width=120 height=21 back="L2UI_CT1.Button_DF_Down" fore="L2UI_CT1.Button_DF"></td>'


def npcs(root: Path) -> dict[int, tuple[str, int]]:
    out = {}
    for path in sorted((root / "dist/game/data/stats/npcs").rglob("*.xml")):
        for tag in re.findall(r"<npc\b[^>]*>", path.read_text(encoding="utf-8")):
            a = dict(re.findall(r'(\w+)="([^"]*)"', tag))
            if "id" in a:
                out[int(a["id"])] = (a.get("name", "").replace("&apos;", "'").replace("&amp;", "&"), int(a.get("level", 0)))
    return out


def spawns(root: Path, quest: bool = False) -> dict[int, tuple[int, int, int]]:
    """Точки таблицы; quest — закомментированные с координатами: их ставят квесты и скрипты, сама таблица — нет."""
    out = {}
    for line in (root / "dist/db_installer/sql/game/raidboss_spawnlist.sql").read_text(encoding="utf-8").splitlines():
        m = re.match((r"\s*-- " if quest else r"\s*") + r"\((\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,", line)
        if m and int(m[2]):
            out[int(m[1])] = (int(m[2]), int(m[3]), int(m[4]))
    return out


def label(name: str) -> str:
    return re.sub(r"\s*\([\d, ]+\)\s*$", "", name).strip()


def far(a, b) -> float:
    return math.hypot(a[0] - b[0], a[1] - b[1])


def boss(name: str, at, npc: dict, table: dict) -> int | None:
    """Чья это кнопка: босс таблицы с тем же именем, иначе ближайший к точке; None — его ставит не таблица."""
    if label(name) in SCRIPTED:
        return None
    same = [i for i in table if npc[i][0].lower() == label(name).lower()]
    best = min(same or table, key=lambda i: far(table[i], at))
    return best if same or far(table[best], at) < SAME else None


def button(name: str, levels, at, tail: str) -> str:
    return f'<button action="bypass -h admin_move_to {at[0]} {at[1]} {at[2]}" value="{name} ({", ".join(map(str, levels))})"{tail}'


def scripted(name: str, npc: dict) -> list[int]:
    return [npc[i][1] for i in SCRIPTED[label(name)]]


def build(root: Path) -> dict[str, str]:
    npc, table, quest = npcs(root), spawns(root), spawns(root, True)
    known = quest | table
    old = {p.name: p.read_bytes().decode("utf-8") for p in sorted((root / DIR).glob("raid_*.htm"))}
    found = {page: [(m[4], (int(m[1]), int(m[2]), int(m[3]))) for m in BUTTON.finditer(text)] for page, text in old.items()}
    out = {}
    # Особые боссы: та же таблица по две кнопки в строке.
    cells, special = [], set()
    for name, at in found[SPECIAL]:
        who = boss(name, at, npc, table)
        if who is None:
            cells.append(button(label(name), scripted(name, npc), at, CELL))
        else:
            special.add(who)
            cells.append(button(npc[who][0], [npc[who][1]], table[who], CELL))
    cells += [button(name, scripted(name, npc), at, CELL) for name, *at in ADDED if name not in {label(n) for n, _ in found[SPECIAL]}]
    rows = "".join("<tr>\r\n" + "".join(f"<td align=center>{cell}\r\n" for cell in cells[i:i + 2]) + "</tr>\r\n" for i in range(0, len(cells), 2))
    text = old[SPECIAL]
    out[SPECIAL] = text[:text.index("<tr>\r\n<td align=center><button action=")] + rows + text[text.rindex("</table>"):]
    # Остальные: каждый босс таблицы один раз, на странице своего уровня; прежний порядок внутри уровня.
    entries, order = {}, {}
    for page in (f"raid_{n}.htm" for n in PAGES):
        for name, at in found[page]:
            who = boss(name, at, npc, known)
            key = who if who is not None else (label(name), at)
            order.setdefault(key, len(order))
            if who is None:
                entries[key] = (scripted(name, npc)[0], button(label(name), scripted(name, npc), at, WIDE))
            elif who not in special:
                entries[who] = (npc[who][1], button(npc[who][0], [npc[who][1]], known[who], WIDE))
    for who, at in table.items():
        if who not in special:
            entries[who] = (npc[who][1], button(npc[who][0], [npc[who][1]], at, WIDE))
    lines = sorted(entries.items(), key=lambda e: (e[1][0], order.get(e[0], len(order)), str(e[0])))
    for n in PAGES:
        text = old[f"raid_{n}.htm"]
        mine = [line for _, (level, line) in lines if n == min(max(level // 10 * 10, PAGES[0]), PAGES[-1])]
        out[f"raid_{n}.htm"] = text[:text.rindex("<center>")] + "<center>\r\n" + "".join(f"{line}\r\n" for line in mine) + text[text.rindex("</center>"):]
    for page, text in out.items():
        assert len(text) < 17200, f"{page}: {len(text)} знаков, сервер обрежет страницу"
    return {page: text for page, text in out.items() if text != old[page]}


def patch(root: Path, new: dict[str, str]) -> bytes:
    out = []
    for page, text in sorted(new.items()):
        rel = f"{DIR}/{page}"
        was = (root / rel).read_bytes().decode("utf-8")
        a, b = was.splitlines(keepends=True), text.splitlines(keepends=True)
        out.append(f"diff --git a/{rel} b/{rel}\n")
        for i, line in enumerate(difflib.unified_diff(a, b, f"a/{rel}", f"b/{rel}")):
            out.append(line if line.endswith("\n") else line + "\n\\ No newline at end of file\n")
    return "".join(out).encode("utf-8")


def main() -> int:
    root = Path(sys.argv[1])
    new = build(root)
    for page, text in sorted(new.items()):
        was = {(m[4], m[1], m[2], m[3]) for m in BUTTON.finditer((root / DIR / page).read_bytes().decode("utf-8"))}
        now = {(m[4], m[1], m[2], m[3]) for m in BUTTON.finditer(text)}
        print(f"{page}: кнопок {len(now)}, {len(text)} знаков")
        for mark, rows in (("-", was - now), ("+", now - was)):
            for name, *at in sorted(rows):
                print(f"  {mark} {name} @ {' '.join(at)}")
    if len(sys.argv) > 2:
        Path(sys.argv[2]).write_bytes(patch(root, new))
        return 0
    return 1 if new else 0


if __name__ == "__main__":
    sys.exit(main())
