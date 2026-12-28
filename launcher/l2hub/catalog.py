# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Каталог хроник (chronicles.json) и профили установленных (profiles/*.json)."""

import json
from pathlib import Path

from . import paths


def load_profiles() -> dict[str, dict]:
    profiles = {}
    for f in sorted(paths.PROFILES.glob("*.json")):
        p = json.loads(f.read_text(encoding="utf-8"))
        profiles[p["id"]] = p
    return profiles


def load_catalog() -> list[dict]:
    """Хроники из chronicles.json и варианты серверов: профиль с "chronicle": "<id хроники>" (у C4 — L2Solo и
    L2JLisvus рядом) — отдельная строка сразу после своей хроники, с её обложкой и эпохой."""
    data = json.loads((paths.PACKAGE / "chronicles.json").read_text(encoding="utf-8"))
    profiles = load_profiles()
    variants: dict[str, list[dict]] = {}
    for p in profiles.values():
        if p.get("chronicle") and p["chronicle"] != p["id"]:
            variants.setdefault(p["chronicle"], []).append(p)
    out = []
    for era in data["eras"]:
        for item in era["items"]:
            out.append(dict(item, era=era["name"], installed=item["id"] in profiles))
            for v in variants.get(item["id"], []):
                # Сервер варианта — по его профилю, а не по хронике: у Lisvus при C4 на L2Solo пульт L2Solo не нужен.
                kind = {"l2solo": "l2solo", "mobius": "mobius"}.get(v.get("type"), "own")
                row = dict(item, id=v["id"], era=era["name"], installed=True, server=kind, variant=v.get("build") or v["id"], base=item["id"])
                if is_world(v):  # «Мои миры» (worlds.py): name остаётся названием хроники, своё имя и картинка — в world
                    card = world_card(v["id"])
                    row.update(variant=card["name"], world=card)
                out.append(row)
    return out


def profile(chronicle_id: str) -> dict:
    profiles = load_profiles()
    if chronicle_id not in profiles:
        raise KeyError(f"Хроника {chronicle_id} не установлена")
    return profiles[chronicle_id]


def is_world(p: dict) -> bool:
    """Ещё один мир той же хроники (worlds.py): своя база, настройки и память, а сборка — общая с профилем хроники."""
    return bool(p.get("world") and p.get("chronicle"))


def base_id(p: dict) -> str:
    """Чья сборка у профиля: у мира — хроники, у остальных, в том числе вариантов вроде c4_lisvus, — своя."""
    return p["chronicle"] if is_world(p) else p["id"]


def base_profile(p: dict) -> dict:
    return profile(base_id(p)) if is_world(p) else p


def same_build(p: dict) -> list[dict]:
    """Профили на той же сборке, сам p — первым."""
    return [p] + [q for q in load_profiles().values() if q["id"] != p["id"] and base_id(q) == base_id(p)]


def world_card(world_id: str) -> dict:
    """Карточка мира — data/worlds/<id>.json: имя, картинка, когда и из чего создан. Нет файла — имя по id."""
    folder = paths.DATA / "worlds"
    try:
        card = json.loads((folder / f"{world_id}.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        card = {}
    picture = folder / card["picture"] if card.get("picture") else None
    return {"name": card.get("name") or world_id, "picture": str(picture) if picture and picture.is_file() else "",
            "created": card.get("created", ""), "from": card.get("from", "")}


def server_dir(p: dict) -> Path:
    return paths.HOME / p["server"]


def client_exe(p: dict) -> Path:
    return Path(p["client"]["path"]) / p["client"]["exe"]


def client_ini(p: dict) -> Path:
    """Главный ini клиента: client.ini профиля (у клиентов 4game — открытый ini для -INI=), иначе L2.ini рядом с exe."""
    if p["client"].get("ini"):
        return Path(p["client"]["path"]) / p["client"]["ini"]
    return client_exe(p).parent / "L2.ini"  # system или system_ru — откуда запускается клиент
