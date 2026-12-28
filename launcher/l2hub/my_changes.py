# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Мои изменения»: чем конфиги сервера отличаются от умолчаний его сборки, и возврат одной настройки.

Умолчания — запись прошлой выкладки (servers/<id>/.config_base, builder.deploy_configs). Записи нет — конфиги архива
сборки со значениями хроники. Нет и архива (своя сборка) — сравнить не с чем, и окно так и говорит. То, что лаунчер
пишет сам (сеть, доступ к базе, язык, служебные номера), изменением пользователя не считается."""

import hashlib
import json
import re
from pathlib import Path

from . import builder, catalog, configs, event_schedule, modes, paths, population

SKIP_FILES = configs.SKIP_FILES | {"ipconfig.xml", "L2HubSelfTest.ini"}
SERVICE_KEYS = {"EnableGUI", "LoginserverHostname", "GameserverHostname", "ExternalHostname", "InternalHostname",
                "L2HubLanguage", "HunterMindExtended", "HunterFocusMax",
                "HuntersReset", "HuntersResetId", "HuntersSelfTest", "HuntersSelfTestId"}
NUMBER = re.compile(r"-?\d+(\.\d*)?")


def defaults(p: dict) -> dict[str, bytes] | None:
    """Конфиги, какими их выложила сборка: путь в сервере (game/config/…) → содержимое; None — взять неоткуда."""
    record = catalog.server_dir(p).parent / ".config_base"
    if (record / "game" / "config").is_dir():
        return {f.relative_to(record).as_posix(): f.read_bytes() for f in record.rglob("*") if f.is_file()}
    try:
        cid = catalog.base_id(p)
        archive = paths.SERVERS / cid / "build" / f"{builder.source_dir(cid).name}.zip"
        return builder.chronicle_configs(cid, builder.zip_configs(archive)) or None
    except (OSError, RuntimeError, ValueError, KeyError):
        return None


def _same(a: str, b: str) -> bool:
    """True и true, 1 и 1.0 — одно значение."""
    if NUMBER.fullmatch(a) and NUMBER.fullmatch(b):
        return float(a) == float(b)
    return a == b or a.lower() == b.lower() in ("true", "false")


def _places(p: dict) -> dict[str, tuple[str | None, str]]:
    """Где настройка стоит в окне: «Файл.ini:Ключ» или просто ключ → (подпись, страница)."""
    out: dict[str, tuple[str | None, str]] = {}
    for page in modes.pages(p):
        for key, title in page.get("rates", []) + page.get("fine", []):
            out.setdefault("DropAmountMultiplierByItemId" if key == "@adena" else key, (title, page["id"]))
        for sub in page["subs"]:
            file = sub.get("file") or page.get("file")
            for key, title, *_ in sub.get("keys", []):
                out.setdefault(f"{file}:{key}" if file else key, (title, page["id"]))
        if page["id"] == "olympiad":
            out |= {f"{event_schedule.OLYMPIAD_FILE}:{key}": (None, page["id"]) for key in ("OlympiadStartTime", "OlympiadMin")}
            out |= {f"{'PhantomHunters.ini' if row[0] == 'hunters' else event_schedule.OLYMPIAD_FILE}:{key}": (row[1], page["id"])
                    for key, row in event_schedule.H5_FIELDS.items()}
    if hunters := modes.table().get("huntersMax"):
        out[f"{hunters['file']}:{hunters['key']}"] = (hunters["title"], "people")
    out[f"{population.CONFIG_FILE}:{population.CONFIG_KEY}"] = ("Имена пешек", "people")
    return out


def _event_page(p: dict, key: str) -> str | None:
    """Ключи L2HubEvents.ini живут в календаре: у PvP, эльпи и сезонных событий свои страницы."""
    kind = next((name.lower() for name in ("Elpies", "Rabbits", "Race") if key.startswith(name)), None) or ("pvp" if key in modes.PVP_KEYS or key in modes.tvt.KEYS else "seasonal")
    return next((page["id"] for page in modes.pages(p) if page.get("calendar") == kind), None)


def _file_mark(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()[:12]


def items(p: dict) -> list[dict] | None:
    """Список изменений; None — сравнить не с чем. Выключатель на несколько ключей — одна строка, .xml и .txt — файлом."""
    base = defaults(p)
    if base is None:
        return None
    srv = catalog.server_dir(p)
    changed: dict[tuple[str, str, str], dict] = {}
    old_values: dict[tuple[str, str], dict[str, str]] = {}
    files = []
    for rel, old in sorted(base.items()):
        name, path = Path(rel).name, srv / rel
        part = rel.split("/")[0]
        if name in SKIP_FILES or not path.is_file():
            continue
        try:  # пишем только туда, куда пишет и окно
            if configs._locate(srv, part, name) != path:
                continue
        except (ValueError, FileNotFoundError):
            continue
        now = path.read_bytes()
        if now == old:
            continue
        if not name.endswith(builder.INI_SUFFIXES):
            if now.replace(b"\r\n", b"\n") != old.replace(b"\r\n", b"\n"):
                files.append((part, name, _file_mark(old), _file_mark(now)))
            continue
        before = old_values[part, name] = configs.ini_values(old)
        for key, value in configs.ini_values(now).items():
            if key in SERVICE_KEYS or configs.is_secret(key) or (key in before and _same(before[key], value)):
                continue
            if key == population.CONFIG_KEY and value.startswith(population.PIN):  # закрепил лаунчер, а не игрок
                continue
            changed[part, name, key] = {"key": key, "before": before.get(key), "now": value}

    places = _places(p)
    out = []
    table = {} if modes.supported(p) else {s["id"]: s for s in modes.switches(p) if s["available"]}
    home = {sid: page["id"] for page in modes.pages(p) for sub in page["subs"] for sid in sub.get("ids", [])}
    for sid, s in table.items():
        rows = [changed.pop(k) for key in s["keys"] if (k := (s["part"], s["file"], key)) in changed]
        if not rows:
            continue
        was = old_values[s["part"], s["file"]]
        on = all(modes._is_on(s, was.get(key, "")) for key in s["keys"] if key in was)
        out.append({"id": sid, "switch": sid, "title": s["title"], "page": home.get(sid), "part": s["part"], "file": s["file"], "keys": rows,
                    # Значение числового выключателя могло смениться, а он как был включён, так и остался.
                    "on": [on, s["value"]] if on != s["value"] and all(r["before"] is not None for r in rows) else None})
    for (part, file, key), row in changed.items():
        title, page = places.get(f"{file}:{key}") or places.get(key) or (None, None)
        if file == modes.CAL_FILE:
            page = _event_page(p, key)
        out.append({"id": f"{part}/{file}/{key}", "title": title, "page": page, "part": part, "file": file, "keys": [row]})
    for part, file, old, now in files:
        s = next((s for s in table.values() if s["file"] == file), None)
        title, page = (s["title"], home.get(s["id"])) if s else ("Опыт по уровням", "mode") if file == modes.DYNAMIC_EXP_FILE else (None, None)
        out.append({"id": f"{part}/{file}", "whole": True, "title": title, "page": page, "part": part, "file": file,
                    "keys": [{"key": "", "before": old, "now": now}]})
    ids = [page["id"] for page in modes.pages(p)]
    order = {page["id"]: ids.index(page.get("parent", page["id"])) + 0.5 * ("parent" in page) for page in modes.pages(p)}  # как в дереве
    return sorted(out, key=lambda x: order.get(x["page"], len(ids)))


def revert(p: dict, change_id: str, seen: list) -> dict:
    """Вернуть одну настройку к значению сборки: строки ключа — как в ней, байт в байт. Копия файла — как у любой правки.
    seen — ключи изменения, какими их показало окно: значение с тех пор сменилось — не трогаем."""
    with configs.write_lock:
        item = next((x for x in items(p) or [] if x["id"] == change_id), None)
        if item is None:
            raise ValueError("Эта настройка уже как в сборке. Обнови страницу.")
        if json.dumps(item["keys"], sort_keys=True) != json.dumps(seen, sort_keys=True):
            raise ValueError("Значение с тех пор изменилось. Обнови страницу и проверь его ещё раз.")
        if any(row["before"] is None for row in item["keys"]):
            raise ValueError("В сборке такого ключа нет, возвращать нечего.")
        srv = catalog.server_dir(p)
        path = configs._locate(srv, item["part"], item["file"])
        old, raw = defaults(p)[path.relative_to(srv).as_posix()], path.read_bytes()
        data = old if item.get("whole") else configs.with_base_keys(raw, old, [row["key"] for row in item["keys"]], item["part"], item["file"])
        return {"id": change_id, "file": item["file"], **configs.write_planned(srv, paths.BACKUPS / "config" / p["id"], {path: (raw, data)})}
