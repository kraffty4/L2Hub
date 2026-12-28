# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Наборы населения: другие имена, прозвища и характеры пешек поверх таблицы модуля фантомов (docs/POPULATION.md).

Таблица пешек — data/L2HubPhantoms.xml сервера (пишет tools/fake_players.py), имя в ней — постоянный ключ пешки. Набор — JSON
«ключ → имя, прозвища, характер»: встроенные лежат в phantoms/core/populations, свои — в data/populations. Какой набор у мира —
ключ L2HubPopulation в L2HubWorld.ini: auto (по языку мира: английский — western, русский — исходные имена), default или имя набора.
Набор по языку выбирается один раз, при первом запуске мира, и закрепляется за ним: auto:western, auto:default (решение автора 2026-12-23).

Перед стартом гейма sync():
  1. в базе переименовывает уже существующих персонажей пешек на месте — уровни, вещи, кланы и отношения остаются при пешке;
     кто есть кто, помнит таблица l2hub_population (ключ → charId), поэтому набор можно менять сколько угодно раз;
  2. переносит на новые имена то, что сервер и мозги хранят по имени: переменные мира и память мозгов;
  3. кладёт серверу data/L2HubPopulation.xml (имена и прозвища, читает PhantomPopulation.java) и
     data/L2HubPopulationPersonas.json (характеры, читает brain.py).
Напарники (раздел companions набора, ключ — profile из таблицы) имя набора получают только до первого призыва и пока игрок не назвал их сам
в PersonalCompanionNames.ini: созданный остаётся под тем именем, с которым создан.
Тело — раса, класс, пол, стартовый уровень и вещи — набор даёт только пешке, которой в мире ещё нет: какое она получила, помнит таблица
l2hub_population_body, и дальше оно с ней, какой бы набор ни выбрали. Уже созданные пешки набор не переделывает.
Гейм в это время выключен; запущен — ничего не делается. Сбой не срывает запуск: мир стартует с прежним набором.
"""
import json
import re
import sqlite3
import xml.etree.ElementTree as ET
from pathlib import Path
from xml.sax.saxutils import quoteattr

from . import catalog, paths

BUILTIN = paths.PHANTOMS / "core" / "populations"
USER = paths.DATA / "populations"
CONFIG_FILE, CONFIG_KEY = "L2HubWorld.ini", "L2HubPopulation"
AUTO, DEFAULT = "auto", "default"
PIN = AUTO + ":"  # auto:<набор> — выбран по языку и закреплён за этим миром
# Набор по языку мира для auto. Русский мир — исходные имена.
AUTO_PACKS = {"en": "western"}
OVERLAY, PERSONAS = "L2HubPopulation.xml", "L2HubPopulationPersonas.json"
TOWN_NAMES = "L2HubTownNames.xml"  # английские имена городских фейков (модуль фантомов)
TABLE = "l2hub_population"
BODY_TABLE = "l2hub_population_body"  # ключ → тело, с которым пешка создана (JSON)
NAME_RE = re.compile(r"[A-Za-z][A-Za-z0-9]{2,15}")
ID_RE = re.compile(r"[a-z][a-z0-9_-]{1,31}")
YO, YE = chr(0x451), chr(0x435)  # «ё» и «е»: прозвища сверяются без «ё», как в PhantomTemplate
ALIAS_RE = re.compile(f"[a-z{chr(0x430)}-{chr(0x44F)}{YO}0-9]{{2,16}}")  # латиница, кириллица, цифры
# Переменные мира с именем пешки в ключе (PhantomAbsence, PhantomLifecycle, PhantomSecondWindow, PhantomMeetings, PhantomPact, PhantomDreams,
# PhantomHeroDream) и списки имён в значении.
PERSON_VAR = "L2HubPerson_"  # PhantomPersonModel.encode: «номер:второй герой:…»
HERO_VAR = "L2HubHeroDream_"  # PhantomHeroDreamModel.encode: десять полей, седьмое — имя обидчика с Олимпиады
NAME_VARS = ("L2HubAbsenceAway_", "L2HubAbsenceSaid_", "L2HubAbsenceTwin_", "L2HubAbsenceBack_", "L2HubLife_", "L2HubWindow_", "L2HubMeet_",
             "L2HubPact_", "L2HubDream_", HERO_VAR, PERSON_VAR)
ACTIVE_VAR, TWINKS_VAR = "L2HubPhantomsActive", "L2HubTwinks"
TWINK_SUFFIXES = ("Shop", "Sell", "Trade", "Tw", "Alt", "Mule")  # PhantomTwinks.NAME_SUFFIXES
BRAIN_TABLES = ("lines", "summaries", "journal", "lessons", "forgotten")
PERSONA_FIELDS = ("traits", "style", "bio")
BODY_FIELDS = {"like": str, "female": bool, "startLevel": int, "race": str, "classId": int, "gear": dict}
# Первый класс в ветке из L2HubPhantoms.xml. Фактические ветки и вещи — только из этой таблицы.
RACES = {"0": "human", "10": "human", "18": "elf", "25": "elf", "31": "darkelf", "38": "darkelf",
         "44": "orc", "49": "orc", "53": "dwarf", "123": "kamael", "124": "kamael"}
SLOTS = frozenset("rhand lhand head chest legs gloves feet neck ear ring shirt".split())
# Стартовые классы, у которых пол выбирают. У камаэля и рас Essence пол задан классом, менять его нельзя.
FREE_SEX = {"0", "10", "18", "25", "31", "38", "44", "49", "53"}
COMPANION_NAMES = "PersonalCompanionNames.ini"  # свои имена напарников: ключ профиля = имя
COMPANION_IDS = "L2HubPersonalCompanions.properties"  # созданные напарники: <ключ профиля>.id и .name (PersonalCompanionNames)
COMPANION_COPIES = "L2HubPersonalNameAssignments.properties"  # имена копий напарников: <ключ профиля>.<номер> = имя (PersonalNamePool)
MAX_START = 80  # выше таблица пешек старожилов не заводит


class PackError(ValueError):
    """Файл набора не годится: что именно — в тексте."""


# ---------- наборы ----------

def load_pack(path: Path) -> dict:
    """Набор из файла: {"id", "title", "language", "pawns": {ключ: {"name", "aliases", "traits", "style", "bio"}}}. Проверяется только
    форма: годится ли имя этой таблице пешек, решает plan_names()."""
    try:
        raw = json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError) as e:
        raise PackError(f"не читается: {e}") from e
    if not isinstance(raw, dict) or not isinstance(raw.get("pawns"), dict):
        raise PackError('нет раздела "pawns"')
    pack_id = str(raw.get("id") or path.stem).strip().lower()
    if not ID_RE.fullmatch(pack_id) or pack_id in (AUTO, DEFAULT):
        raise PackError(f"имя набора {pack_id!r}: латиница, цифры, - и _, с буквы, не auto и не default")
    pawns = _rows(raw["pawns"], BODY_FIELDS)
    title = raw.get("title")
    return {"id": pack_id, "title": title if isinstance(title, dict) else {"ru": str(title or pack_id), "en": str(title or pack_id)},
            "language": str(raw.get("language") or ""), "pawns": pawns,
            "companions": _rows(raw["companions"], {}) if isinstance(raw.get("companions"), dict) else {}, "path": path}


def _rows(section: dict, bodies: dict) -> dict:
    """Строки набора: ключ → имя, прозвища, характер и (bodies) тело."""
    pawns = {}
    for key, row in section.items():
        if isinstance(row, str):
            row = {"name": row}
        if not isinstance(row, dict) or not isinstance(row.get("name", key), str):
            raise PackError(f"{key}: ждём строку с именем или объект с полем name")
        entry = {"name": row.get("name", key).strip(), "aliases": _aliases(row.get("aliases", ""))}
        for field in PERSONA_FIELDS:
            if isinstance(row.get(field), str) and row[field].strip():
                entry[field] = row[field].strip()
        body = {field: row[field] for field in bodies if row.get(field) is not None}
        if body:
            entry["body"] = body
        pawns[str(key)] = entry
    return pawns


def _aliases(value) -> str:
    """Прозвища: слова через «;» строчными, без повторов; кривые выбрасываются."""
    parts = value if isinstance(value, list) else str(value or "").split(";")
    seen = []
    for part in parts:
        alias = str(part).strip().lower().replace(YO, YE)
        if ALIAS_RE.fullmatch(alias) and alias not in seen:
            seen.append(alias)
    return ";".join(seen)


def packs() -> list[dict]:
    """Все наборы: встроенные, затем свои (имя встроенного свой не перекрывает). У негодного файла — поле error."""
    found, seen = [], set()
    for folder, builtin in ((BUILTIN, True), (USER, False)):
        for path in sorted(folder.glob("*.json")) if folder.is_dir() else []:
            try:
                pack = load_pack(path)
                if pack["id"] in seen:
                    raise PackError(f"имя набора {pack['id']!r} уже занято")
                seen.add(pack["id"])
                found.append(dict(pack, builtin=builtin))
            except PackError as e:
                found.append({"id": path.stem.lower(), "title": {"ru": path.name, "en": path.name}, "pawns": {}, "path": path,
                              "builtin": builtin, "error": str(e)})
    return found


def pack(pack_id: str) -> dict | None:
    return next((x for x in packs() if x["id"] == pack_id and not x.get("error")), None)


# ---------- выбор набора у мира ----------

def _ini(p: dict) -> Path:
    return catalog.server_dir(p) / "game" / "config" / "Custom" / CONFIG_FILE


def choice(p: dict) -> str:
    """Что выбрано у мира: auto, default или имя набора. Нет ключа или файла — auto."""
    value = _stored(p)
    return AUTO if value.startswith(PIN) else value


def pinned(p: dict) -> str | None:
    """Набор, который auto уже выбрал этому миру; None — ещё не выбирал или игрок выбрал набор сам."""
    value = _stored(p)
    return value[len(PIN):] or None if value.startswith(PIN) else None


def _stored(p: dict) -> str:
    try:
        text = _ini(p).read_bytes().decode("utf-8-sig", errors="surrogateescape")  # комментарии бывают не в UTF-8
    except OSError:
        return AUTO
    m = re.search(rf"^\s*{CONFIG_KEY}\s*=[ \t]*(\S*)\s*$", text, re.MULTILINE)
    return (m.group(1).strip().lower() if m and m.group(1).strip() else AUTO)


def set_choice(p: dict, value: str) -> None:
    value = value.strip().lower()
    if value not in (AUTO, DEFAULT) and not pack(value):
        raise ValueError(f"Нет такого набора населения: {value}")
    _store(p, value)


def _store(p: dict, value: str) -> None:
    from . import configs  # noqa: PLC0415 — мозги берут отсюда только apply_personas, ядро лаунчера им не нужно
    configs.ensure_value(catalog.server_dir(p), paths.BACKUPS / "config" / p["id"], "game", CONFIG_FILE, CONFIG_KEY, value,
                         "Набор населения (docs/POPULATION.md): auto — по языку мира при первом запуске (дальше auto:набор), default — исходные имена, или имя набора. "
                         "Применяется с запуска: лаунчер переименовывает пешек на месте.")


def _settled(p: dict, lang: str) -> str:
    """Набор для auto. Мир, где пешки уже живут, держит закреплённый: смена языка не переименует знакомых. Пустой — новый или после
    вайпа — выбирает по языку заново."""
    from . import servers  # noqa: PLC0415
    pin = pinned(p)
    if pin and servers.db_script(p, f"SELECT 1 FROM characters WHERE account_name='{servers.phantom_account(p)}' LIMIT 1;"):
        return resolve(pin, lang)
    return resolve(AUTO, lang)


def resolve(value: str, lang: str) -> str:
    """Имя действующего набора: auto раскрывается по языку мира; default и неизвестное — исходные имена."""
    if value == AUTO:
        value = AUTO_PACKS.get(lang, DEFAULT)
    return value if value != DEFAULT and pack(value) else DEFAULT


# ---------- таблица пешек и имена набора ----------

def roster(game: Path) -> list[dict]:
    """Узлы таблицы пешек: name (ключ), kind, aliases, profile."""
    data = game / "data" / "L2HubPhantoms.xml"
    if not data.is_file():
        return []
    return [{"name": el.get("name"), "kind": el.get("kind", "companion"), "aliases": el.get("aliases", ""), "profile": el.get("profile", ""),
             "classes": el.get("classes", ""), "role": el.get("role", ""),
             # У орк-магов две строки без грейда, вторая — кастет с 15-го. Берём первую, как PhantomPopulation.java.
             "gear": {g.get("grade"): g.attrib for g in reversed(el.findall("gear"))}}
            for el in ET.parse(data).getroot().iter("phantom")]


def plan_names(nodes: list[dict], pawns: dict) -> tuple[dict, list[str]]:
    """Какие имена и прозвища набор даёт этой таблице: {ключ: (имя, прозвища)} и список отказов. Правила — как в
    PhantomPopulation.java: только охотники без профиля личной пачки; имя — латиница и цифры, 3–16, с буквы; не чужой ключ таблицы
    и не имя, уже выданное набором. Прозвище, совпавшее с чужим именем или прозвищем, выбрасывается: приказ ушёл бы не тому."""
    keys = {n["name"].lower() for n in nodes}
    names, problems, given = {}, [], set()
    for n in nodes:
        key, row = n["name"], pawns.get(n["name"])
        if row is None or n["kind"] != "hunter" or n["profile"]:
            continue
        name = row["name"]
        if name != key:
            if not NAME_RE.fullmatch(name):
                problems.append(f"{key}: имя {name!r} — нужны латиница и цифры, 3–16 знаков, с буквы")
                continue
            if name.lower() != key.lower() and (name.lower() in keys or name.lower() in given):
                problems.append(f"{key}: имя {name} уже занято в таблице")
                continue
        given.add(name.lower())
        names[key] = (name, row["aliases"])
    # Прозвища — вторым проходом: все имена уже известны. Заняты ключи таблицы, имена набора и прозвища тех, кого набор не трогает.
    taken = keys | given
    for n in nodes:
        if n["name"] not in names:
            taken.update(a for a in _aliases(n["aliases"]).split(";") if a)
    for key, (name, aliases) in names.items():
        kept = []
        for alias in aliases.split(";") if aliases else []:
            if alias == name.lower() or alias in taken:
                continue
            taken.add(alias)
            kept.append(alias)
        names[key] = (name, ";".join(kept))
    return names, problems


def _properties(path: Path) -> dict:
    """Плоский файл «ключ = значение» (ini имён напарников, properties сервера)."""
    try:
        text = path.read_text(encoding="utf-8-sig", errors="replace")
    except OSError:
        return {}
    pairs = (line.split("=", 1) for line in text.splitlines() if "=" in line and not line.lstrip().startswith(("#", "!", ";")))
    return {key.strip().lower(): value.strip() for key, value in pairs}


def plan_companions(nodes: list[dict], wanted: dict, known: list, named: dict, stored: dict, made: set, taken: set,
                    pawns: set = frozenset()) -> dict:
    """Имена набора напарникам: {profile: {"key": имя таблицы, "name", "aliases", характер}}. wanted — раздел companions действующего набора;
    known — разделы companions всех наборов; named — свои имена игрока (PersonalCompanionNames.ini); stored — файл созданных напарников;
    made — имена персонажей аккаунта фантомов (строчными); taken — занятые имена таблицы и пешек (строчными); pawns — имена пешек во всех
    наборах (строчными): персонаж с таким именем может быть пешкой, которой в мире сейчас нет, и напарнику его имя не даём.

    Игрок назвал сам — не трогаем. Напарник уже создан — остаётся при своём: имя из набора держим строкой, пока оно за ним, иначе исходное."""
    result, taken = {}, set(taken)
    for n in nodes:
        profile = n["profile"].strip().lower()
        if n["kind"] != "companion" or not profile or named.get(profile):
            continue
        if stored.get(f"{profile}.id"):
            name = stored.get(f"{profile}.name", "")
            row = next((x[profile] for x in [wanted, *known] if profile in x and x[profile]["name"].lower() == name.lower()), None)
        elif n["name"].lower() in made:
            row = None  # создан до файла номеров
        else:
            row = wanted.get(profile)
            if row and row["name"].lower() in made & pawns:
                row = None
        if not row or not NAME_RE.fullmatch(row["name"]) or row["name"].lower() in taken:
            continue
        taken.add(row["name"].lower())
        aliases = ";".join(a for a in row["aliases"].split(";") if a and a not in taken)
        result[profile] = dict(row, key=n["name"], aliases=aliases)
    return result


def _lineage(hunters: dict, key: str, body: dict, problems: list[str]) -> bool:
    """Разрешить расу и профессию в ключ неизменённого донора. Противоречие не заменяет тело на случайное."""
    race = body.pop("race", None)
    job = body.pop("classId", None)
    if race is None and job is None:
        return True
    if race is not None:
        race = race.casefold().replace("_", "").replace("-", "")
    origin = body.get("like", key)
    seed = hunters[origin]
    candidates = []
    for name, row in hunters.items():
        chain = row.get("classes", "").split(",")
        if race is not None and RACES.get(chain[0]) != race:
            continue
        if job is not None and str(job) not in chain:
            continue
        candidates.append(name)
    if not candidates or ("like" in body and origin not in candidates):
        problems.append(f"{key}: race={race}, classId={job} — такой ветки нет или она противоречит like")
        return False
    # Если задана одна раса или общая ступень, по возможности сохраняем исходную ветку и роль.
    donor = min(candidates, key=lambda n: (n != origin, hunters[n].get("role") != seed.get("role"), n))
    if donor != key:
        body["like"] = donor
    return True


def _goals(hunters: dict, key: str, body: dict, wanted: dict, problems: list[str]) -> None:
    """Сохраняем ключ образца на грейд, а не инвентарь. Комплект согласован и включает заряды для оружия."""
    owner = body.get("like", key)
    base = hunters[owner]
    choices = {k: row["gear"] for k, row in hunters.items()
               if row.get("classes") == base.get("classes") and row.get("gear")}
    goals = []
    for grade, spec in wanted.items():
        target = base.get("gear", {}).get(grade)
        if not target:
            problems.append(f"{key}: gear — нет грейда {grade!r} у этой ветки")
            continue
        valid = isinstance(spec, dict) and bool(spec) and all(
            slot in SLOTS and type(item) is int and item > 0 for slot, item in spec.items())
        donor = None
        for name, outfits in choices.items():
            item = outfits.get(grade)
            if not item or item.get("minLevel") != target.get("minLevel"):
                continue
            if name == spec or (valid and all(item.get(k) == str(v) for k, v in spec.items())):
                donor = name
                break
        if donor is None or not NAME_RE.fullmatch(donor):
            problems.append(f"{key}: gear {grade} — нужен комплект той же ветки и грейда из таблицы")
            continue
        # Собственный ключ тоже нужен, если основное тело взято от другого охотника.
        if donor != owner:
            goals.append(f"{grade}:{donor}")
    if goals:
        body["gear"] = ";".join(goals)
        if len(json.dumps(body, sort_keys=True)) > 255:
            del body["gear"]
            problems.append(f"{key}: gear — запись длиннее 255 знаков, сократи число грейдов")


def plan_bodies(nodes: list[dict], pawns: dict) -> tuple[dict, list[str]]:
    """Какие тела набор даёт новым пешкам: {ключ: {"like", "female", "startLevel", "gear"}} и список отказов. like — ключ охотника таблицы, чьи
    класс, раса, роль, вещи по грейдам и дом берёт пешка: так набор меняет расклад, не выдумывая ни комплектов, ни координат."""
    hunters = {n["name"]: n for n in nodes if n["kind"] == "hunter" and not n["profile"]}
    bodies, problems = {}, []
    for key, row in pawns.items():
        body = dict(row.get("body") or {})
        if not body or key not in hunters:
            continue
        malformed = any(field in body and type(body[field]) is not BODY_FIELDS[field] for field in ("race", "classId", "like"))
        for field in [f for f, v in body.items() if type(v) is not BODY_FIELDS.get(f)]:
            problems.append(f"{key}: {field} — значение {body.pop(field)!r} не того вида")
        like = body.get("like")
        if like is not None and (like not in hunters or like == key):
            problems.append(f"{key}: like {like!r} — нужен ключ другого охотника таблицы")
            del body["like"]
            malformed = True
        gear = body.pop("gear", {})
        if malformed or not _lineage(hunters, key, body, problems):
            for selector in ("race", "classId", "like"):
                body.pop(selector, None)
            gear = {}
        if "startLevel" in body and not 1 <= body["startLevel"] <= MAX_START:
            problems.append(f"{key}: startLevel {body.pop('startLevel')} — от 1 до {MAX_START}")
        if "female" in body and hunters[body.get("like", key)].get("classes", "").split(",")[0] not in FREE_SEX:
            problems.append(f"{key}: female — у этого класса пол не выбирают")
            del body["female"]
        if gear:
            _goals(hunters, key, body, gear, problems)
        if body:
            bodies[key] = body
    return bodies, problems


def settle_bodies(wanted: dict, stored: dict, found) -> dict:
    """Тело каждой пешки: у созданной — то, с которым она создана (нет записи — исходное), у новой — из набора."""
    return {**{key: body for key, body in stored.items() if key in found}, **{key: body for key, body in wanted.items() if key not in found}}


# ---------- персонажи в базе ----------

def companion_characters(nodes: list[dict], chars: dict, ids: dict, current: dict, named: dict, stored: dict, copies: dict) -> set:
    """charId персонажей напарников: пешкой их не опознавать и не переименовывать — у набора, напарника и копии имена бывают общими.
    named, stored, copies — PersonalCompanionNames.ini, созданные напарники и имена копий; остальное — как в plan_renames.

    Созданный — по номеру, если имя в базе то, что записано за ним (после отката базы под номером бывает и пешка). Без номера — по имени: исходному,
    своему из настроек или имени копии; кроме тех, что уже записаны за пешкой или под которыми пешка шла в мир в прошлый запуск."""
    found = set()
    for key, value in stored.items():
        if key.endswith(".id") and value.isdigit() and int(value) in chars:
            profile = key[:-3]
            own = [stored.get(f"{profile}.name", ""), *stored.get(f"{profile}.old", "").split(";")]
            if chars[int(value)].lower() in {x.lower() for x in own if x}:
                found.add(int(value))
    pawns = {n["name"].lower() for n in nodes if n["kind"] == "hunter"} | {name.lower() for name in current.values()}
    names_ = {n["name"].lower() for n in nodes if n["kind"] == "companion"} | {x.lower() for x in (*named.values(), *copies.values()) if x}
    found |= {cid for cid, name in chars.items() if name.lower() in names_ - pawns}
    return found - set(ids.values())

def plan_renames(hunters: list[str], wanted: dict, chars: dict, foreign: set, ids: dict, legacy: list,
                 current: dict | None = None, aside: set = frozenset()) -> tuple[dict, dict, dict]:
    """Кого переименовать. hunters — ключи охотников по таблице; wanted — ключ → желаемое имя (нет — сам ключ); chars — персонажи
    аккаунта фантомов {charId: имя}; foreign — имена чужих персонажей (строчными); ids — таблица l2hub_population {ключ: charId};
    legacy — известные наборы, у каждого свой словарь ключ → имя; current — ключ → имя, под которым пешка шла в мир в прошлый
    запуск (data/L2HubPopulation.xml); aside — персонажи напарников (companion_characters): имя у них занято, но пешкой они не бывают. Возвращает (renames {charId: новое имя}, final {ключ: имя, под которым пешка будет в
    мире}, found {ключ: charId}).

    Персонаж пешки — по сохранённому id, иначе по имени, и каждое правило проходит по всем пешкам раньше следующего: имя прошлого
    запуска, сам ключ, затем наборы целиком — первым тот, под именами которого в мире больше всего ещё не опознанных пешек.
    Так одно и то же имя у разных пешек в разных наборах не отдаёт персонажа чужой пешке. Желаемое имя занято тем, кто никуда
    не переезжает (игрок, напарник, твинк, пешка, оставшаяся при своём), — пешка остаётся под нынешним именем."""
    by_name = {name.lower(): cid for cid, name in chars.items()}
    found, claimed = {}, set(aside)
    for key in hunters:
        cid = ids.get(key)
        if cid in chars and cid not in claimed:
            found[key] = cid
            claimed.add(cid)

    def claim(mapping: dict) -> None:
        for key in hunters:
            name = mapping.get(key)
            cid = by_name.get(name.lower()) if key not in found and isinstance(name, str) else None
            if cid is not None and cid not in claimed:
                found[key] = cid
                claimed.add(cid)

    def hits(mapping: dict) -> int:
        cids = (by_name.get(mapping[key].lower()) for key in hunters if key not in found and isinstance(mapping.get(key), str))
        return sum(1 for cid in cids if cid is not None and cid not in claimed)

    claim(current or {})
    claim({key: key for key in hunters})
    rest = [dict(wanted), *(dict(x) for x in legacy)]
    while rest:
        best = max(rest, key=hits)  # при равенстве — первый: желаемый набор
        if not hits(best):
            break
        claim(best)
        rest.remove(best)
    target = {key: wanted.get(key, key) for key in hunters}
    movers = {key for key, cid in found.items() if chars[cid] != target[key]}
    while True:
        moving = {found[key] for key in movers}
        static = {name.lower() for cid, name in chars.items() if cid not in moving} | foreign
        blocked = {key for key in movers if target[key].lower() in static and target[key].lower() != chars[found[key]].lower()}
        if not blocked:
            break
        movers -= blocked
    moving = {found[key] for key in movers}
    static = {name.lower() for cid, name in chars.items() if cid not in moving} | foreign
    final = {}
    for key in hunters:
        if key in movers:
            final[key] = target[key]
        elif key in found:
            final[key] = chars[found[key]]
        else:
            # Персонажа ещё нет: сервер создаст его под этим именем. Желаемое занято — под ключом.
            final[key] = target[key] if target[key].lower() not in static else key
    return {found[key]: target[key] for key in movers}, final, found


def _unescape(value: str) -> str:
    """Пакетный вывод клиента MariaDB экранирует \\, табуляцию, перевод строки и NUL — обратно в настоящие знаки."""
    return re.sub(r"\\([\\tn0])", lambda m: {"\\": "\\", "t": "\t", "n": "\n", "0": "\0"}[m.group(1)], value)


def _sql_text(value: str) -> str:
    return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"


def _twin_name(owner: str, suffix: str) -> str:
    return owner[:16 - len(suffix)] + suffix


def plan_variables(variables: dict, moved: dict, taken: set) -> tuple[dict, dict]:
    """Переменные мира после переименования: moved — {старое имя: новое}; variables — {ключ: значение} (префиксы NAME_VARS и два
    списка); taken — занятые имена персонажей строчными (после переименования пешек). Возвращает (новые переменные,
    {старое имя твинка: новое})."""
    result, twins = {}, {}
    for var, value in variables.items():
        prefix = next((x for x in NAME_VARS if var.startswith(x)), None)
        if prefix:
            if prefix == PERSON_VAR and value.count(":") > 1:
                index, twin, rest = value.split(":", 2)
                value = f"{index}:{moved.get(twin, twin)}:{rest}"
            elif prefix == HERO_VAR and value.count(":") == 9:
                fields = value.split(":")
                fields[6] = moved.get(fields[6], fields[6])
                value = ":".join(fields)
            result[prefix + moved.get(var[len(prefix):], var[len(prefix):])] = value
        elif var == ACTIVE_VAR:
            result[var] = ";".join(moved.get(name, name) for name in value.split(";") if name)
        elif var == TWINKS_VAR:
            pairs = []
            for pair in value.split(";"):
                owner, _, twin = pair.partition(":")
                if not owner or not twin:
                    continue
                if owner in moved:
                    suffix = next((s for s in sorted(TWINK_SUFFIXES, key=len, reverse=True) if twin.endswith(s)), None)
                    renamed = _twin_name(moved[owner], suffix) if suffix and twin == _twin_name(owner, suffix) else None
                    if renamed and NAME_RE.fullmatch(renamed) and renamed.lower() not in taken and renamed.lower() != twin.lower():
                        taken.add(renamed.lower())
                        twins[twin] = renamed
                        twin = renamed
                    owner = moved[owner]
                pairs.append(f"{owner}:{twin}")
            while pairs and len(";".join(pairs)) > 255:  # столбец value — VARCHAR(255)
                pairs.pop()
            result[var] = ";".join(pairs)
        else:
            result[var] = value
    return result, twins


def _stored_bodies(p: dict) -> dict:
    from . import servers  # noqa: PLC0415
    if not servers.db_query(p, f"SHOW TABLES LIKE '{BODY_TABLE}'"):
        return {}
    out = {}
    for key, raw in servers.db_script(p, f"SELECT pop_key, body FROM `{BODY_TABLE}`;"):
        try:
            body = json.loads(_unescape(raw))
        except ValueError:
            continue
        if isinstance(body, dict):
            out[key] = body
    return out


def _save_bodies(p: dict, bodies: dict, stored: dict) -> None:
    from . import servers  # noqa: PLC0415
    if bodies == stored:
        return
    sql = [f"CREATE TABLE IF NOT EXISTS `{BODY_TABLE}` (`pop_key` VARCHAR(35) NOT NULL, `body` VARCHAR(255) NOT NULL, PRIMARY KEY (`pop_key`)) "
           "DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;", "START TRANSACTION;", f"DELETE FROM `{BODY_TABLE}`;"]
    if bodies:
        sql.append(f"INSERT INTO `{BODY_TABLE}` (pop_key, body) VALUES "
                   + ",".join(f"({_sql_text(k)},{_sql_text(json.dumps(b, sort_keys=True))})" for k, b in sorted(bodies.items())) + ";")
    servers.db_script(p, "\n".join([*sql, "COMMIT;"]))


def _migrate_db(p: dict, nodes: list[dict], hunters: list[str], wanted: dict, legacy: list, current: dict, new_bodies: dict) -> tuple[dict, dict, dict]:
    """Переименования в базе мира одним пакетом. Возвращает (final {ключ: имя}, moved {старое имя: новое}, bodies {ключ: тело})."""
    from . import servers  # noqa: PLC0415
    account = servers.phantom_account(p)
    if not wanted and not new_bodies and not (catalog.server_dir(p) / "game" / "data" / OVERLAY).is_file() and not servers.db_query(p, f"SHOW TABLES LIKE '{TABLE}'"):
        return {key: key for key in hunters}, {}, {}
    servers.db_query(p, f"CREATE TABLE IF NOT EXISTS `{TABLE}` (`pop_key` VARCHAR(35) NOT NULL, `char_id` INT NOT NULL, PRIMARY KEY (`pop_key`)) "
                        "DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci")
    chars = {int(cid): name for cid, name in servers.db_script(p, f"SELECT charId, char_name FROM characters WHERE account_name='{account}';")}
    ids = {key: int(cid) for key, cid in servers.db_script(p, f"SELECT pop_key, char_id FROM `{TABLE}`;")}
    names = sorted({wanted.get(key, key).lower() for key in hunters})
    foreign = set()
    if names:
        listed = ",".join(_sql_text(n) for n in names)
        foreign = {row[0].lower() for row in servers.db_script(
            p, f"SELECT char_name FROM characters WHERE account_name<>'{account}' AND LOWER(char_name) IN ({listed});")}
    game = catalog.server_dir(p) / "game"
    aside = companion_characters(nodes, chars, ids, current, _properties(game / "config" / "Custom" / COMPANION_NAMES),
                                 _properties(game / "data" / COMPANION_IDS), _properties(game / "data" / COMPANION_COPIES))
    renames, final, found = plan_renames(hunters, wanted, chars, foreign, ids, legacy, current, aside)
    # Имена из базы идут в SQL: только те, что сервер и создал бы, — латиница и цифры.
    renames = {cid: new for cid, new in renames.items() if NAME_RE.fullmatch(new) and re.fullmatch(r"[A-Za-z0-9]{1,16}", chars[cid])}
    moved = {chars[cid]: new for cid, new in renames.items()}
    sql = ["START TRANSACTION;"]
    remember = {key: cid for key, cid in found.items() if ids.get(key) != cid}
    if remember:
        sql.append(f"REPLACE INTO `{TABLE}` (pop_key, char_id) VALUES " + ",".join(f"({_sql_text(k)},{c})" for k, c in sorted(remember.items())) + ";")
    if moved:
        like = " OR ".join([f"var LIKE '{x.replace('_', chr(92) + '_')}%'" for x in NAME_VARS] + [f"var IN ('{ACTIVE_VAR}','{TWINKS_VAR}')"])
        variables = {row[0]: _unescape(row[1]) if len(row) > 1 else ""
                     for row in servers.db_script(p, f"SELECT var, IFNULL(value,'') FROM global_variables WHERE {like};", ragged=True)}
        taken = {name.lower() for cid, name in chars.items() if cid not in renames} | {n.lower() for n in renames.values()} | foreign
        after, twins = plan_variables(variables, moved, taken)
        by_name = {name: cid for cid, name in chars.items()}
        for old, new in twins.items():
            if old in by_name and re.fullmatch(r"[A-Za-z0-9]{1,16}", old):
                renames[by_name[old]] = new
        # Два шага: сперва все во временные имена, потом в настоящие — цепочки и обмены имён не упираются друг в друга.
        for cid in sorted(renames):
            sql.append(f"UPDATE characters SET char_name='~pop{cid}' WHERE charId={cid} AND account_name='{account}';")
        for cid, new in sorted(renames.items()):
            sql.append(f"UPDATE characters SET char_name='{new}' WHERE charId={cid} AND account_name='{account}';")
        if after != variables:
            sql.append("DELETE FROM global_variables WHERE var IN (" + ",".join(_sql_text(v) for v in sorted(variables)) + ");")
            rows = [f"({_sql_text(var)},{_sql_text(value)})" for var, value in sorted(after.items()) if value != "" or var not in (ACTIVE_VAR, TWINKS_VAR)]
            if rows:
                sql.append("INSERT INTO global_variables (var, value) VALUES " + ",".join(rows) + ";")
    sql.append("COMMIT;")
    if len(sql) > 2:
        servers.db_script(p, "\n".join(sql))
    stored = _stored_bodies(p)
    bodies = settle_bodies(new_bodies, stored, found)
    _save_bodies(p, bodies, stored)
    return final, moved, bodies


def _migrate_brain(p: dict, moved: dict) -> None:
    """Память мозгов (data/brain/<id>.sqlite) — на новые имена: реплики, заметки, журнал решений и выводы хранятся по имени бота."""
    db_path = paths.DATA / "brain" / f"{p['id']}.sqlite"
    if not moved or not db_path.is_file():
        return
    db = sqlite3.connect(db_path, timeout=10)
    try:
        with db:
            have = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            for table in BRAIN_TABLES:
                if table not in have:
                    continue
                for i, old in enumerate(moved):
                    db.execute(f"UPDATE OR REPLACE {table} SET fpc=? WHERE fpc=?", (f"~pop{i}", old))
                for i, new in enumerate(moved.values()):
                    db.execute(f"UPDATE OR REPLACE {table} SET fpc=? WHERE fpc=?", (new, f"~pop{i}"))
    finally:
        db.close()


# ---------- файлы серверу ----------

def _write(path: Path, data: bytes) -> None:
    if path.is_file() and path.read_bytes() == data:
        return
    temp = path.with_name(path.name + ".tmp")
    temp.write_bytes(data)
    paths.swap_in(temp, path)


def _write_overlay(game: Path, pack_id: str, final: dict, aliases: dict, personas: dict, bodies: dict | None = None, companions: dict | None = None) -> None:
    """data/L2HubPopulation.xml и data/L2HubPopulationPersonas.json; пешка под своим ключом, без прозвищ и тела набора — без строки."""
    bodies, companions = bodies or {}, companions or {}
    data = game / "data"
    rows = [(key, name, aliases.get(key, "")) for key, name in final.items() if name != key or aliases.get(key) or personas.get(key) or bodies.get(key)]
    if not rows and not companions:
        for name in (OVERLAY, PERSONAS):
            (data / name).unlink(missing_ok=True)
        return
    lines = ['<?xml version="1.0" encoding="UTF-8"?>',
             "<!-- L2Hub: набор населения. Файл пишет лаунчер перед стартом гейма (launcher/l2hub/population.py), руками не править. -->",
             f"<population pack={quoteattr(pack_id)}>"]
    lines += [f"\t<pawn key={quoteattr(key)} name={quoteattr(name)} aliases={quoteattr(alias)}"
              + "".join(f" {f}={quoteattr(str(v).lower() if isinstance(v, bool) else str(v))}" for f, v in bodies.get(key, {}).items())
              + " />" for key, name, alias in rows]
    lines += [f"\t<companion profile={quoteattr(profile)} key={quoteattr(row['key'])} name={quoteattr(row['name'])} aliases={quoteattr(row['aliases'])} />"
              for profile, row in companions.items()]
    lines.append("</population>")
    _write(data / OVERLAY, ("\n".join(lines) + "\n").encode("utf-8"))
    body = {"version": 1, "pack": pack_id,
            "pawns": {key: dict({"name": name}, **personas.get(key, {}), **({"body": bodies[key]} if bodies.get(key) else {}))
                      for key, name, _alias in rows},
            **({"companions": {row["key"]: {f: row[f] for f in ("name", *PERSONA_FIELDS) if f in row} for row in companions.values()}} if companions else {})}
    _write(data / PERSONAS, (json.dumps(body, ensure_ascii=False, indent=1) + "\n").encode("utf-8"))


def names(game: Path) -> dict:
    """Ключ пешки или напарника → имя в мире по data/L2HubPopulation.xml (для окон лаунчера: они читают таблицу пешек, а в базе — имена набора)."""
    path = game / "data" / OVERLAY
    if not path.is_file():
        return {}
    try:
        return {el.get("key"): el.get("name") for el in ET.parse(path).getroot().iter() if el.get("key") and el.get("name")}
    except ET.ParseError:
        return {}


def companion_names(game: Path) -> dict:
    """Ключ профиля → имя напарника в мире: созданного — из файла сервера, ещё не созданного — из настроек игрока или набора."""
    path, found = game / "data" / OVERLAY, {}
    if path.is_file():
        try:
            found = {el.get("profile"): el.get("name") for el in ET.parse(path).getroot().iter("companion")}
        except ET.ParseError:
            pass
    found.update({key: name for key, name in _properties(game / "config" / "Custom" / COMPANION_NAMES).items() if name})
    stored = _properties(game / "data" / COMPANION_IDS)
    return {**found, **{key[:-5]: name for key, name in stored.items() if key.endswith(".name") and stored.get(f"{key[:-5]}.id") and name}}


def town_personas(personas: dict, game: Path) -> dict:
    """Характеры городских фейков — ещё и под английскими именами (L2HubTownNames.xml): какое имя в мире, решает сервер по своему
    языку (PhantomTownNames). Прозвище — само имя, русское к нему не подходит."""
    path = game / "data" / TOWN_NAMES
    if not path.is_file():
        return personas
    try:
        names = {el.get("name"): (el.get("en"), el.get("source")) for el in ET.parse(path).getroot().iter("fake")}
    except (OSError, ET.ParseError):
        return personas
    # Постоянные лавки Гирана входят в исходный набор NPC, у них нет признака townFake.
    added = {en: {**personas[name], "aliases": en.lower()} for name, (en, source) in names.items()
             if en and en not in personas and name in personas and (personas[name].get("townFake") or source == "l2hub_fpc")}
    return {**personas, **added}


def apply_personas(personas: dict, game: Path) -> dict:
    """Характеры мозгов под набор: запись ключа переезжает под имя в мире, поля характера набора (traits, style, bio) заменяют
    исходные. Нет файла набора — словарь как есть."""
    personas = town_personas(personas, game)
    path = game / "data" / PERSONAS
    if not path.is_file():
        return personas
    try:
        body = json.loads(path.read_text(encoding="utf-8"))
        pawns, companions = body["pawns"], body.get("companions") or {}
    except (OSError, ValueError, KeyError):
        return personas
    result = {key: value for key, value in personas.items() if key not in pawns}
    for key, row in pawns.items():
        if key not in personas or not isinstance(row, dict) or not row.get("name"):
            continue
        persona = dict(personas[key])
        body = row.get("body") or {}
        donor = personas.get(body.get("like"))
        if donor:
            persona.update({field: donor[field] for field in ("race", "sex", "class") if field in donor})
        if "female" in body:
            persona["sex"] = "F" if body["female"] else "M"
        persona.update({field: row[field] for field in PERSONA_FIELDS if row.get(field)})
        persona.pop("aliases", None)
        result[row["name"]] = persona
    # Напарник — под именем набора; исходная запись остаётся: сервер мог назвать его иначе (имя занято игроком).
    for key, row in companions.items():
        if key in personas and isinstance(row, dict) and row.get("name"):
            persona = dict(personas[key], **{field: row[field] for field in PERSONA_FIELDS if row.get(field)})
            persona.pop("aliases", None)
            result[row["name"]] = persona
    return result


# ---------- перед стартом гейма ----------

def _companions(p: dict, game: Path, nodes: list[dict], wanted: dict, known: list, final: set, pawns: set) -> dict:
    """Имена набора напарникам этого мира (plan_companions). Ни в одном наборе раздела нет — базу не спрашивает."""
    if not wanted and not any(known):
        return {}
    from . import servers  # noqa: PLC0415
    if not any(n["kind"] == "companion" and n["profile"] for n in nodes):
        return {}
    made = {row[0].lower() for row in servers.db_script(p, f"SELECT char_name FROM characters WHERE account_name='{servers.phantom_account(p)}';")}
    taken = {n["name"].lower() for n in nodes} | {name.lower() for name in final}
    return plan_companions(nodes, wanted, known, _properties(game / "config" / "Custom" / COMPANION_NAMES), _properties(game / "data" / COMPANION_IDS), made, taken, pawns)


def state(p: dict, lang: str) -> dict:
    """Для окна: что выбрано, что действует и какие наборы есть."""
    game = catalog.server_dir(p) / "game"
    nodes = roster(game)
    value, pin = choice(p), pinned(p)
    listed = []
    for x in packs():
        covered = len(plan_names(nodes, x["pawns"])[0]) if nodes and not x.get("error") else 0
        listed.append({"id": x["id"], "title": x["title"], "builtin": x["builtin"], "pawns": len(x["pawns"]), "covered": covered,
                       "error": x.get("error", "")})
    return {"available": bool(nodes), "choice": value, "active": resolve(pin or value, lang), "auto": resolve(pin or AUTO, lang), "pinned": bool(pin),
            "hunters": sum(1 for n in nodes if n["kind"] == "hunter"), "packs": listed, "folder": str(USER)}


def sync(p: dict, lang: str) -> dict:
    """Привести мир к выбранному набору: база, память мозгов, файлы серверу. Только у Mobius с модулем фантомов и только при
    выключенном гейме. Возвращает {"pack", "renamed", "problems"} или {"skipped": причина}."""
    from . import servers  # noqa: PLC0415
    if p.get("type") != "mobius":
        return {"skipped": "не Mobius"}
    game = catalog.server_dir(p) / "game"
    nodes = roster(game)
    if not nodes:
        return {"skipped": "нет таблицы пешек"}
    if servers.part_process(p, "game"):
        return {"skipped": "гейм запущен"}
    value = choice(p)
    active = _settled(p, lang) if value == AUTO else resolve(value, lang)
    chosen = pack(active) if active != DEFAULT else None
    planned, problems = plan_names(nodes, chosen["pawns"]) if chosen else ({}, [])
    hunters = [n["name"] for n in nodes if n["kind"] == "hunter" and not n["profile"]]
    new_bodies, refused = plan_bodies(nodes, chosen["pawns"]) if chosen else ({}, [])
    problems += refused
    wanted = {key: name for key, (name, _aliases_) in planned.items()}
    known = packs()
    legacy = [{key: row["name"] for key, row in x["pawns"].items() if NAME_RE.fullmatch(row["name"])} for x in known]
    final, moved, bodies = _migrate_db(p, nodes, hunters, wanted, legacy, names(game), new_bodies)
    try:
        _migrate_brain(p, moved)
    except sqlite3.Error as e:
        problems.append(f"память мозгов не перенесена: {e}")
    aliases = {key: alias for key, (name, alias) in planned.items() if final.get(key) == name}
    personas = {key: {f: chosen["pawns"][key][f] for f in PERSONA_FIELDS if f in chosen["pawns"][key]}
                for key in aliases} if chosen else {}
    companions = _companions(p, game, nodes, (chosen or {}).get("companions") or {}, [x.get("companions") or {} for x in known],
                             set(final.values()), {name.lower() for x in legacy for name in x.values()})
    _write_overlay(game, active, final, aliases, personas, bodies, companions)
    if value == AUTO and pinned(p) != active:
        _store(p, PIN + active)
    return {"pack": active, "renamed": len(moved), "named": sum(1 for key, name in final.items() if name != key), "problems": problems}
