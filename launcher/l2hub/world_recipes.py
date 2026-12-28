# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Предпросмотр мира High Five. Снимок хранит все ключи группы, включая награды за задания."""

import json
import math
import re

from . import catalog, configs, gmshop, live_presets, modes, paths


def item_rates(p: dict, file: str) -> str | None:
    """В списке предметов бывает несколько строк с продолжением, все ID важны."""
    try:
        path = configs._locate(catalog.server_dir(p), "game", file)
    except FileNotFoundError:
        return None
    lines = path.read_text(encoding="utf-8-sig", errors="replace").split("\n")
    item = configs._ini_keys(lines).get("DropAmountMultiplierByItemId")
    return item[2] if item else None


def _multiplier(raw: str | None, adena: bool = False) -> float | None:
    if raw is None:
        return None
    if adena:
        # Отсутствие 57 означает ×1. Не подставляем единицу вместо испорченного множителя.
        rows = [v for k, _, v in (item.partition(",") for item in raw.split(";")) if k.strip() == str(modes.ADENA)]
        if not rows:
            return 1
        if len(rows) != 1:
            return None
        raw = rows[0]
    if not re.fullmatch(r"(?:\d+(?:\.\d*)?|\.\d+)", raw.strip()):
        return None
    value = float(raw)
    return value if math.isfinite(value) else None


def describe(p: dict, state: dict) -> dict | None:
    """Только чтение. Обычные режимы и пресеты по-прежнему применяются отдельно."""
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or not state.get("ok"):
        return None
    book = json.loads((paths.PACKAGE / "world_recipes.json").read_text(encoding="utf-8"))
    rates = modes.table()["rates"]
    switches = {s["id"]: s for s in state["switches"]}
    live = state.get("livePresets")
    fields = {}

    def add(key, title, group, file, parts, **limits):
        values = list(parts.values())
        reason = None
        if None in values:
            reason = "missing"
        elif len(set(values)) > 1:
            reason = "mixed"
        elif group == "rates" and key in ("xp", "sp") and state["rates"]["dynamicExp"]:
            reason = "dynamic"
        fields[key] = {"title": title, "group": group, "file": file, "parts": parts, "skip": reason, **limits}

    for key, title in book["rates"].items():
        parts = {}
        for name in rates[key]:
            adena = name == "@adena"
            source = "DropAmountMultiplierByItemId" if adena else name
            raw = item_rates(p, rates["file"]) if adena else modes._read(p, rates["file"], source)
            parts[source + (" (57)" if adena else "")] = _multiplier(raw, adena)
        add(key, title, "rates", rates["file"], parts)
    # Рейты вне server_modes.json: режимы их не показывают, а сценарий обязан задать и их (после «x10» шанс остаётся ×2).
    for key, extra in book["extras"].items():
        parts = {name: _multiplier(modes._read(p, extra["file"], name)) for name in extra["keys"]}
        add(key, extra["title"], "rates", extra["file"], parts, **{k: extra[k] for k in ("min", "max", "step", "unit") if k in extra})
    for key, title in book["player"].items():
        raw = modes._read(p, "Player.ini", key)
        value = {"true": True, "false": False}.get((raw or "").strip().lower())
        add(key, title, "mods", "Player.ini", {key: value})
    for key in [*book["switches"], *live_presets.ALL]:
        s = switches[key]
        # Обычное значение выключателя — логическое И. Для сравнения важны и частично включённые.
        if len(s["keys"]) > 1:
            raw = modes._present(p, s)
            parts = {k: modes._is_on(s, raw[k]) if k in raw else None for k in s["keys"]}
        else:
            parts = {s["keys"][0]: s["value"] if s["available"] else None}
        add(key, s["title"], "live" if key in live_presets.ALL else "mods", s["file"], parts)

    if all(f["skip"] == "missing" for f in fields.values()):
        return None
    current = {k: next(iter(f["parts"].values())) for k, f in fields.items() if not f["skip"]}
    # Рейт, где ключи группы разошлись (RateXp 7.5, RateQuestRewardXP 1): сценарий его не трогает, пока игрок не включит сам.
    # При шкале опыта по уровням общий рейт опыта и SP не действует, выравнивать нечего.
    mixed = [k for k in [*book["rates"], *book["extras"]] if fields[k]["skip"] == "mixed" and not (k in ("xp", "sp") and state["rates"]["dynamicExp"])]
    choices = live["choices"] if live else []
    sets = {c["id"]: c["values"] for c in choices}
    scenarios = []
    for item in book["scenarios"]:
        values = {k: k in item["enabled"] for k in [*book["player"], *book["switches"]]}
        values.update({k: extra["usual"] for k, extra in book["extras"].items()})
        values.update(item["rates"])
        values.update(sets.get(item["live"], {}))
        scenarios.append({"id": item["id"], "title": item["title"], "note": item["note"], "xp": item["rates"]["xp"],
                          "values": {k: values[k] for k in current}, "mixed": {k: values[k] for k in mixed}})
    shop = gmshop.read_layer(p["id"])
    return {"profile": p["id"], "fields": fields, "current": current, "mixed": mixed, "scenarios": scenarios,
            "dynamicExp": state["rates"]["dynamicExp"], "customPrices": bool(shop["prices"] or shop["modeGrades"])}
