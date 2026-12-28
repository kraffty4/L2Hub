# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проблемы пешек по местам (docs/PHANTOMS.md, «Проблемы пешек»): сервер копит их в game/log/L2HubPawnTrouble.json (PhantomTrouble),
здесь — сводка для вопроса в окне и копия для отзыва. Без согласия в окне файл с компьютера не уходит. В копию берутся только поля
из белого списка: что бы ни оказалось в файле, имён, разговоров и живых игроков в отзыве не будет."""

import json
import re
import time

from . import __version__, catalog, geodata, l2solo

FILE = "L2HubPawnTrouble.json"
KINDS = {"STUCK": "застряли в дороге", "FROZE": "застыли на месте", "NO_WAY": "не нашли дорогу ногами", "DIED": "погибли на споте"}
MAX_FILE = 4 * 2**20
SHOWN = 12  # мест в «Что внутри»


def _int(v, low: int = -2**31, high: int = 2**53) -> int:
    return v if isinstance(v, int) and not isinstance(v, bool) and low <= v <= high else 0


def _place(row: dict) -> dict | None:
    """Место только из известных полей; чужой вид беды или не те типы — не берём."""
    if not isinstance(row, dict) or row.get("kind") not in KINDS or not _int(row.get("count"), 1):
        return None
    out = {"kind": row["kind"], **{k: _int(row.get(k)) for k in ("x", "y", "z", "count", "fight", "mob", "minLevel", "maxLevel", "first", "last")}}
    pawns = row.get("pawns")
    # Номера пешек серверу нужны, чтобы отличать их друг от друга; автору хватает числа.
    out["pawns"] = len(pawns) if isinstance(pawns, list) else 0
    to = row.get("to")
    out["to"] = [_int(v) for v in to] if isinstance(to, list) and len(to) == 3 else None
    out["spot"] = str(row.get("spot") or "")[:80]
    # Только названия намерений сервера. В старых отчётах снимка не было.
    if row["kind"] == "FROZE" and row.get("intention") in ("IDLE", "ACTIVE", "REST", "ATTACK", "CAST", "MOVE_TO", "FOLLOW", "PICK_UP", "INTERACT"):
        out["intention"] = row["intention"]
        for field in ("skillRange", "targetDistance"):
            value = row.get(field)
            out[field] = value if type(value) is int and -1 <= value <= 1_000_000 else -1
        out["visible"] = row.get("visible") if isinstance(row.get("visible"), bool) else None
    return out


def read(p: dict) -> dict | None:
    """Свод хроники, очищенный; None — его нет, он пуст, не читается или сбор выключен (HunterTroubleLog)."""
    if l2solo.is_l2solo(p):
        return None
    try:
        game = catalog.server_dir(p) / "game"
        path = game / "log" / FILE
        ini = game / "config" / "Custom" / "PhantomHunters.ini"
        if ini.is_file() and re.search(r"(?mi)^\s*HunterTroubleLog\s*=\s*false\s*$", ini.read_text(encoding="utf-8")):
            return None
        if path.stat().st_size > MAX_FILE:
            return None
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError, KeyError):
        return None
    rows = data.get("places") if isinstance(data, dict) else None
    places = [x for x in map(_place, rows if isinstance(rows, list) else []) if x]
    if not places:
        return None
    try:
        name = geodata.active_set(p)
    except Exception:  # noqa: BLE001 — название набора справочное, свод полезен и без него
        name = None
    places.sort(key=lambda x: -x["count"])
    return {"version": _int(data.get("version")), "l2hub": __version__, "chronicle": p["id"], "geodata": str(data.get("geodata") or "")[:40], "geodataSet": name,
            "since": _int(data.get("since")), "dropped": _int(data.get("dropped")), "places": places}


def all_worlds() -> dict[str, dict]:
    return {cid: d for cid, p in catalog.load_profiles().items() if (d := read(p))}


def summary() -> dict:
    """Для вопроса в окне: сколько мест и случаев по видам, с какого дня и первые места списком. Пусто — спрашивать не о чем."""
    worlds = all_worlds()
    kinds = {k: 0 for k in KINDS}
    rows = []
    for cid, d in worlds.items():
        for x in d["places"]:
            kinds[x["kind"]] += x["count"]
            rows.append({"title": KINDS[x["kind"]], "count": x["count"], "at": f"{x['x']}, {x['y']}, {x['z']}", "spot": x["spot"], "chronicle": cid})
    rows.sort(key=lambda r: -r["count"])
    since = min((d["since"] for d in worlds.values() if d["since"]), default=0)
    return {"places": len(rows), "worlds": sorted(worlds), "kinds": [{"title": KINDS[k], "count": n} for k, n in kinds.items() if n],
            "since": time.strftime("%Y-%m-%d", time.localtime(since / 1000)) if since else None, "sample": rows[:SHOWN]}
