# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Мои миры»: несколько независимых миров одной хроники Mobius, их сохранения, перенос и копия для друга.

Мир — обычный профиль profiles/<хроника>_wN.json с "chronicle" и "world": true. Прежний профиль хроники остаётся как был:
это мир без имени, переезжать ему не нужно. Всё, что лаунчер хранит по id профиля, у мира своё само собой: база с учётками,
бэкапы, память мозгов, форум, правки цен, PID. Имя и картинка — data/worlds/<id>.json (их можно дать и прежнему миру).

Сервер мира — папка около 20 МБ, а не гигабайт. Свои — настройки, журналы (летопись, рынок) и те данные, что меняются
в игре и окном: файлы в корне game/data, мультиселлы, лавки, споны, зоны. Остальное — ссылки (junction) на сервер
хроники: jar-ы, SQL установщика, геодата, скрипты, диалоги, шаблоны. Пересобрали хронику — jar-ы у миров уже новые,
а свои файлы мир догоняет при следующем запуске (prepare) тем же способом, что и сервер хроники: правки не затираются.

Сохранение — один файл .l2world (zip): manifest.json с суммами файлов, числом строк, меткой сборки и карт, дамп базы,
настройки, файлы мира. Три вида: save — для себя, полностью; move — на другой свой ПК, без паролей, ключей и адресов
сети; friend — другу: ещё и без учёток, писем, заметок, памяти мозгов и отношений пешек к живым игрокам. Файлов клиента,
путей к нему и ключей API нет ни в одном.

Файл мира мог прийти от другого человека, а дамп заливается в базу от root и настройки читает сервер. Поэтому имена
внутри проверяются по белому списку, дамп — по виду операторов (check_sql), пути и адреса в настройках чужого файла
возвращаются к значениям сборки.
"""

import functools
import hashlib
import json
import os
import re
import shutil
import sqlite3
import stat
import uuid
import zipfile
import zlib
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path, PurePosixPath

from . import __version__, backups, builder, catalog, configs, geodata, paths, population, servers, wipe

FORMAT = 1
SUFFIX = ".l2world"
SAVE, MOVE, FRIEND = "save", "move", "friend"
WORLD_RE = re.compile(r"[a-z0-9_]+_w\d+")
DB_PREFIX = "l2hub_"
NAME_MAX = 40
PICTURES = {b"\x89PNG\r\n\x1a\n": ".png", b"\xff\xd8\xff": ".jpg", b"RIFF": ".webp"}
PICTURE_MAX = 10 * 2**20

# Папки game/data, которые меняются у живого мира: GM ставит споны и зоны, окно — цены. Прочие папки — ссылки на сборку.
OWN_DATA = ("multisell", "buylists", "spawns", "zones")
NOT_LINKED = {"backup", geodata.SETS_DIR}
LOG_KEEP = re.compile(r"L2Hub[\w.-]+|olympiad\.csv")
# Журналы, которые можно отдать другу: лента событий и память цен. Остальные L2Hub* — служебные снимки или обращения игроков.
LOG_FRIEND = {"L2HubChronicle.json", "L2HubMarket.json"}
SUFFIXES = (".ini", ".properties", ".xml", ".txt", ".cfg", ".json", ".jsonl", ".csv", ".html", ".log")
SECRET_FILES = {"Database.ini"}
LOCAL_FILES = {"server/game/config/ipconfig.xml"}  # адреса сети этого ПК
# Пути и адреса в настройках: в файле с чужого ПК они либо не подойдут, либо уведут сервер в чужую папку или сеть.
PLACE_KEY = re.compile(r"(path|root|dir|directory|folder|url|host|hostname)$", re.I)

# ---------- что не уходит другу ----------

PRIVATE_TABLES = frozenset("""accounts account_data accounts_ipauth account_gsdata account_premium gameservers messages custom_mail bbs_mail
    petition_feedback punishments bbs_favorites character_contacts character_friends character_surveillances character_macroses
    character_premium_items character_revenge_history bot_reported_char_data prime_shop_transactions item_transaction_history posts topic
    clan_notices pledge_applicant pledge_recruit pledge_waiting_list party_matching_history l2hub_bounty_kill l2hub_alts""".split())
# Что наш модуль создаёт на ходу и чего нет в установщике. Новая таблица l2hub_* — сюда или в PRIVATE_TABLES (следит тест).
OUR_TABLES = frozenset("""l2hub_population l2hub_population_body l2hub_x10_wallet l2hub_x10_ledger l2hub_legends l2hub_rumors l2hub_records l2hub_herald l2hub_herald_days
    l2hub_herald_trade l2hub_traditions l2hub_tradition_folk l2hub_pot l2hub_escrow l2hub_escrow_part l2hub_escrow_due l2hub_errand
    l2hub_routes l2hub_route_maps l2hub_craft_order l2hub_craft_part l2hub_craft_due l2hub_caravan l2hub_caravan_lot l2hub_caravan_man l2hub_request l2hub_request_part l2hub_profession_relic_progress""".split())
ACCOUNT_COLUMN = re.compile(r"account_?name", re.I)
# Личные данные игроков и связи охотников с ними. Состав группы своих героев и метки
# персонажей тоже остаются у владельца. Новая L2Hub* идёт сюда или в общий список test_worlds.py.
PRIVATE_VARIABLES = ("L2HubRelations", "L2HubGrudges", "L2HubSocial", "L2HubPromise%", "L2HubPact_%", "L2HubMeet_%", "L2HubLearnAdvice%", "L2HubLearnVotes%",
                     "L2HubRecsGiven", "L2HubStoryQuarrels", "L2HubStoryBreaks", "L2HubMentorNo", "L2HubQuarrels", "L2HubRival%", "L2HubPersonHi%",
                     "L2HubClanPlayerTruce%", "L2HubQuestTogether", "L2HubConstaBonds", "L2HubConstaNote%", "L2HubClanTrial%",
                     "L2HubOutcastBond", "L2HubBiography", "L2HubPk%", "L2HubBoardNote", "L2HubAltTeam", "L2HubAltId")
SAFETY_TITLE = "перед восстановлением"


class WorldError(RuntimeError):
    """Отказ, понятный пользователю: мир не тронут."""


# ---------- Папки и карточка ----------

def _folder() -> Path:
    return paths.DATA / "worlds"


def _card_file(world_id: str) -> Path:
    return _folder() / f"{world_id}.json"


def _journal(world_id: str) -> Path:
    return _folder() / f"{world_id}.restoring.json"


def saves_dir(p: dict) -> Path:
    return paths.BACKUPS / "worlds" / p["id"]


def _read_json(path: Path) -> dict:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def _write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    with tmp.open("w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, indent=1) + "\n")
        f.flush()
        os.fsync(f.fileno())  # иначе после обрыва питания у нового имени может оказаться пустое содержимое
    os.replace(tmp, path)


def _update_card(world_id: str, **fields) -> None:
    _write_json(_card_file(world_id), {**_read_json(_card_file(world_id)), **fields})


def _stamp() -> str:
    return datetime.now().strftime("%Y-%m-%d_%H-%M-%S")


@contextmanager
def _exclusive():
    """Две команды сразу (окно и консоль) не должны делить номер мира и служебные базы. Замок снимает и обрыв процесса."""
    import msvcrt  # noqa: PLC0415 — только Windows, как и весь лаунчер
    _folder().mkdir(parents=True, exist_ok=True)
    with (_folder() / ".lock").open("a+b") as f:
        f.seek(0)
        try:
            msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError:
            raise WorldError("С мирами уже идёт другая работа. Дождись её конца.") from None
        try:
            yield
        finally:
            f.seek(0)
            msvcrt.locking(f.fileno(), msvcrt.LK_UNLCK, 1)


def working() -> bool:
    """Идёт работа с мирами, своя или из другого процесса. Пока она идёт, логин и гейм не стартуют: MariaDB, которую
    подняла она, она же и погасит."""
    if not (_folder() / ".lock").exists():
        return False
    try:
        with _exclusive():
            return False
    except WorldError:
        return True


def _locked(fn):
    @functools.wraps(fn)
    def wrapper(*args, **kwargs):
        with _exclusive():
            return fn(*args, **kwargs)
    return wrapper


@contextmanager
def _workdir():
    """Временная папка рядом с сохранениями: тот же диск, что и у них. Внутри только наши копии, убирается сама."""
    root = paths.BACKUPS / "worlds"
    root.mkdir(parents=True, exist_ok=True)
    work = root / f".tmp_{uuid.uuid4().hex[:12]}"
    work.mkdir()
    try:
        yield work
    finally:
        shutil.rmtree(work, ignore_errors=True)


def _check_name(name: str, own_id: str = "") -> str:
    name = " ".join((name or "").split())
    if not name or len(name) > NAME_MAX or not name.isprintable():
        raise WorldError(f"Имя мира — от 1 до {NAME_MAX} знаков.")
    for pid in catalog.load_profiles():
        if pid != own_id and catalog.world_card(pid)["name"].casefold() == name.casefold():
            raise WorldError(f"Мир с именем «{name}» уже есть.")
    return name


def check(p: dict) -> None:
    if p.get("type") != "mobius" or servers.own_db(p):
        raise WorldError(f"Свои миры есть только у хроник на Mobius, а {p['id']} — {p.get('type')}.")
    if catalog.is_world(p) and catalog.base_id(p) not in catalog.load_profiles():
        raise WorldError(f"Мир стоит на сборке {catalog.base_id(p)}, а она не установлена.")


def busy(p: dict) -> str | None:
    """Работающий мир не сохраняем: пешки и летопись в памяти сервера, в базе их ещё нет."""
    running = [part for part in ("game", "login", "brain") if servers.part_process(p, part)]
    return f"Сначала останови мир: работает {', '.join(running)}." if running else None


def _broken(p: dict) -> dict:
    """Журнал прерванного восстановления; пусто — его нет. Не читается (обрыв питания) — мир всё равно наполовину чужой:
    прежний ищем в сохранениях."""
    if not _journal(p["id"]).exists():
        return {}
    j = _read_json(_journal(p["id"]))
    if j.get("safety"):
        return j
    safety = next((s["file"] for s in saves(p) if s.get("title") == SAFETY_TITLE), "last")
    return {"safety": safety, "source": safety}


def start_blocker(p: dict) -> str | None:
    if not (j := _broken(p)):
        return None
    source = j.get("source") or ""
    if j["safety"] == "last":
        return ("Восстановление мира прервалось на середине, и журнал его не читается. "
                f"Верни мир из сохранения: python -m l2hub.cli worlds {p['id']} restore last --confirm {p['id']}")
    return (f"Восстановление мира прервалось на середине. Прежний мир сохранён в {j.get('safety')}. "
            f"Доведи до конца: python -m l2hub.cli worlds {p['id']} restore {source if source.endswith(SUFFIX) else j.get('safety')} --confirm {p['id']}")


# ---------- Сборка и карты ----------

def _archive(base: str) -> Path:
    f = paths.SERVERS / base / "build" / f"{builder.source_dir(base).name}.zip"
    if not f.is_file():
        raise WorldError(f"Нет архива сборки {f}. Сначала пересобери сервер хроники.")
    return f


def _sha(path: Path) -> str:
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def build_info(base: dict) -> dict:
    """Из чего собран сервер: сборка, коммит Mobius и сумма списков патчей и файлов модуля. Суммы jar не годятся: Ant
    каждый раз пишет другие, и та же версия на другом ПК выглядела бы чужой."""
    home = paths.SERVERS / base["id"]
    stack = [sorted((k, str(v).upper()) for k, v in _read_bom(home / name).items()) for name in (builder.PATCH_MANIFEST, ".module_manifest.json")]
    pin = builder.pins()["chronicles"].get(base["id"]) or base.get("source") or {}
    return {"build": base.get("build") or builder.source_dir(base["id"]).name, "commit": pin.get("commit", ""),
            "stack": hashlib.sha256(json.dumps(stack).encode()).hexdigest()}


def _read_bom(path: Path) -> dict:
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return {}


def maps_info(p: dict) -> dict:
    """Какие карты читает сервер: набор геодаты, число регионов и сумма по именам и размерам. 900 МБ ради этого не читаем."""
    folder = servers.geodata_dir(p)
    files = sorted((f.name, f.stat().st_size) for f in folder.glob("*.l2j")) if folder.is_dir() else []
    mark = geodata.read_marker(folder) or {}
    own = [mark.get("sha256"), mark.get("recipe_sha256")]
    return {"set": geodata.active_set(p) or "", "regions": len(files), "sha": hashlib.sha256(json.dumps([files, own]).encode()).hexdigest()}


def _version(text) -> tuple:
    return tuple(int(x) for x in re.findall(r"\d+", str(text))[:3])


def compare(manifest: dict, base: dict) -> dict:
    """Подходит ли сохранение к тому, что стоит: stop — нельзя совсем, risk — только с --force, note — к сведению."""
    out = {"stop": [], "risk": [], "note": []}
    if manifest.get("format") != FORMAT:
        out["stop"].append(f"Формат сохранения {manifest.get('format')}, эта программа знает {FORMAT}. Обнови L2Hub.")
        return out
    if manifest["chronicle"] != base["id"]:
        out["stop"].append(f"Это мир хроники {manifest['chronicle']}, а здесь {base['id']}.")
        return out
    theirs, ours = manifest["build"], build_info(base)
    if theirs["build"] != ours["build"]:
        out["stop"].append(f"Мир со сборки {theirs['build']}, а стоит {ours['build']}.")
    older = _version(manifest["l2hub"]) < _version(__version__)
    if _version(manifest["l2hub"]) > _version(__version__):
        out["risk"].append(f"Мир сохранён в L2Hub {manifest['l2hub']}, а здесь {__version__}. Сначала обнови программу и пересобери сервер.")
    elif theirs != ours:
        text = "Сборка сервера с тех пор другая: патчи, модуль или коммит Mobius не те."
        # Вперёд — обычный путь: тот же мир после обновления открывает новая сборка. Назад или вбок такого обещания нет.
        out["note" if older else "risk"].append(text)
    there, here = manifest["maps"], maps_info(base)
    if there != here:
        out["risk"].append(f"Карты другие: в сохранении {there['set'] or 'нет'} ({there['regions']} регионов), стоит {here['set'] or 'нет'} ({here['regions']}). "
                           "Персонажи могут оказаться под землёй или в стене.")
    return out


def _require(manifest: dict, base: dict, force: bool, out) -> None:
    r = compare(manifest, base)
    if r["stop"]:
        raise WorldError(" ".join(r["stop"]))
    if r["risk"] and not force:
        raise WorldError(" ".join(r["risk"]) + " Загрузить всё равно — с --force.")
    for line in r["risk"] + r["note"]:
        out(f"Внимание. {line}")


# ---------- Файлы мира: своё и общее ----------

def own_rel(rel: str) -> bool:
    """Файл сервера, который у мира свой. Всё прочее у мира — ссылка, писать туда нельзя: это сборка всех миров."""
    parts = PurePosixPath(rel).parts
    if len(parts) == 1 or parts[0] == "login":
        return True
    if parts[0] != "game":
        return False
    if len(parts) == 2 or parts[1] in ("config", "log"):
        return True
    return parts[1] == "data" and (len(parts) == 3 or parts[2] in OWN_DATA)


def _shared(server: Path) -> list[str]:
    """Папки сервера хроники, на которые мир ссылается. Новая папка сборки — тоже общая, пока её нет в OWN_DATA."""
    found = []
    for top, own in (("", {"game", "login"}), ("game", {"config", "log", "data"}), ("game/data", set(OWN_DATA))):
        folder = server / top
        found += [f"{top}/{d.name}".lstrip("/") for d in sorted(folder.iterdir()) if folder.is_dir() and d.is_dir() and d.name not in own | NOT_LINKED]
    return found


def _is_link(path: Path) -> bool:
    return path.is_symlink() or path.is_junction()


def _link(base_server: Path, server: Path) -> int:
    """Ссылки мира на сборку. Верные не трогаем, сбитые (данные переехали) ставим заново. Сколько поставлено."""
    import _winapi  # noqa: PLC0415 — junction без прав администратора, в отличие от символьной ссылки
    made = 0
    for rel in _shared(base_server):
        src, dst = base_server / rel, server / rel
        if _is_link(dst):
            if dst.exists() and os.path.samefile(src, dst):
                continue
            os.rmdir(dst)  # снимается сама ссылка, не папка за ней
        elif dst.exists():
            raise WorldError(f"{dst} — папка, а должна быть ссылка на сборку. Разбери вручную, запуск отменён.")
        dst.parent.mkdir(parents=True, exist_ok=True)
        _winapi.CreateJunction(str(src.resolve()), str(dst))
        made += 1
    return made


def unlink_shared(server: Path) -> int:
    """Снять все ссылки внутри папки мира перед её уборкой. За ссылки не ходим: там сборка хроники."""
    gone, stack = 0, [Path(server)]
    while stack:
        with os.scandir(stack.pop()) as it:
            for e in list(it):
                if e.is_junction() or e.is_symlink():
                    os.rmdir(e.path) if e.is_junction() or os.path.isdir(e.path) else os.unlink(e.path)
                    gone += 1
                elif e.is_dir(follow_symlinks=False):
                    stack.append(Path(e.path))
    return gone


def _stage(archive: Path, folder: Path) -> set[str]:
    """Свои файлы мира из архива сборки — в folder/dist. Архив, а не сервер хроники: там правки её мира."""
    with zipfile.ZipFile(archive) as z:
        names = {n for n in z.namelist() if not n.endswith("/") and own_rel(n)}
        for n in names:
            to = folder / "dist" / n
            to.parent.mkdir(parents=True, exist_ok=True)
            to.write_bytes(z.read(n))
    return names


def _build_mark(base: str) -> str:
    f = _archive(base)
    st = f.stat()
    return f"{f.name}:{st.st_size}:{st.st_mtime_ns}"


def _quiet(_line: str) -> None:
    pass


def _deploy(p: dict, out, fresh: bool) -> None:
    """Свои файлы из нынешней сборки: в новый мир — как есть, в живой — со слиянием, правки мира остаются."""
    wid, base = p["id"], catalog.base_id(p)
    archive, server = _archive(base), catalog.server_dir(p)
    mark = _build_mark(base)
    with _workdir() as work:
        names = _stage(archive, work)
        data = {n for n in names if re.match(r"(game|login)/data/", n)}
        if fresh:
            for n in names - data:
                (server / n).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(work / "dist" / n, server / n)
        builder.deploy_data_files(wid, work, server, data, _quiet if fresh else out)
        builder.restore_dropped_data(wid, archive, server, data, out)
        builder.deploy_configs(base, archive, server, builder.chronicle_patches(base), None, _quiet if fresh else out, world=wid)
    for rel in ("game/log", "login/log"):
        (server / rel).mkdir(parents=True, exist_ok=True)
    _link(catalog.server_dir(catalog.base_profile(p)), server)
    _update_card(wid, deployed=mark)


def prepare(p: dict, out=print) -> None:
    """Перед запуском логина или гейма: ссылки целы, а свои файлы мира — от той же сборки, что и общие."""
    if not catalog.is_world(p):
        return
    check(p)
    wipe.check(p)  # база в профиле и в конфиге логина — одна: иначе мир сел бы на чужую
    base = catalog.base_profile(p)
    if not catalog.server_dir(base).is_dir():
        raise WorldError(f"Нет сервера {catalog.server_dir(base)}, на котором стоит этот мир.")
    if _read_json(_card_file(p["id"])).get("deployed") != _build_mark(base["id"]):
        out("Сборка хроники обновилась, переношу её в мир…")
        _deploy(p, out, fresh=False)
    else:
        _link(catalog.server_dir(base), catalog.server_dir(p))


# ---------- Что входит в сохранение ----------

FIXED = {"brain/memory.sqlite": "brain/{id}.sqlite", "brain/memory.sqlite-wal": "brain/{id}.sqlite-wal", "brain/memory.sqlite-shm": "brain/{id}.sqlite-shm",
         "brain/memory.sqlite-journal": "brain/{id}.sqlite-journal", "brain/brain.log": "brain/{id}.log",
         "society/society.json": "society/{id}.json", "society/forum.json": "society/{id}_forum.json", "gmshop.json": "gmshop/{id}.json"}
SQLITE_TAILS = ("-wal", "-shm", "-journal")
FRIEND_FIXED = {"gmshop.json"}
EXTRA_RE = re.compile(r"population/[a-z][a-z0-9_-]{1,31}\.json|picture\.(png|jpg|webp)")


def _target(p: dict, name: str) -> Path:
    if name in FIXED:
        return paths.DATA / FIXED[name].format(id=p["id"])
    top, _, rel = name.partition("/")
    return {"server": catalog.server_dir(p), "config_base": catalog.server_dir(p).parent / ".config_base"}[top] / rel


def _allowed(name: str) -> bool:
    """Имя внутри файла мира. Белый список: файл мог прийти от другого человека."""
    if name in ("db.sql", *FIXED) or EXTRA_RE.fullmatch(name):
        return not name.endswith(SQLITE_TAILS)
    path = PurePosixPath(name)
    if "\\" in name or ":" in name or str(path) != name or any(x in ("..", ".") or x != x.rstrip(" .") for x in path.parts):
        return False
    if path.name in SECRET_FILES or path.suffix.lower() not in SUFFIXES:
        return False
    top, _, rel = name.partition("/")
    if re.match(r"(game|login)/config/.", rel):
        return top in ("server", "config_base")
    if top != "server":
        return False
    if m := re.fullmatch(r"game/log/([^/]+)", rel):
        return bool(LOG_KEEP.fullmatch(m[1]))
    return bool(re.match(r"(game|login)/data/.", rel)) and own_rel(rel)


def _state_files(p: dict) -> dict[str, Path]:
    """Файлы мира вне базы: имя в сохранении → где лежит сейчас. Данные — только отличия от архива сборки."""
    server, found = catalog.server_dir(p), {}
    record = server.parent / ".config_base"
    for top, root in (("server", server), ("config_base", record)):
        for part in ("game", "login"):
            folder = root / part / "config"
            for f in sorted(folder.rglob("*")) if folder.is_dir() else []:
                found[f"{top}/{f.relative_to(root).as_posix()}"] = f
    log = server / "game" / "log"
    for f in sorted(log.iterdir()) if log.is_dir() else []:
        found[f"server/game/log/{f.name}"] = f
    with zipfile.ZipFile(_archive(catalog.base_id(p))) as z:
        stock = {n: z.getinfo(n) for n in z.namelist()}
        for part, dirs in (("game", OWN_DATA), ("login", None)):
            data = server / part / "data"
            if not data.is_dir():
                continue
            entries = [d for d in data.iterdir() if not _is_link(d)]
            files = [f for f in entries if f.is_file()]
            files += [f for d in entries if d.is_dir() and (dirs is None or d.name in dirs) for f in d.rglob("*")]
            for f in sorted(files):
                rel = f.relative_to(server).as_posix()
                same = rel in stock and f.is_file() and stock[rel].file_size == f.stat().st_size and z.read(rel) == f.read_bytes()
                if not same:
                    found[f"server/{rel}"] = f
    for name in FIXED:
        found[name] = _target(p, name)
    return {n: f for n, f in found.items() if f.is_file() and (_allowed(n) or n.endswith(SQLITE_TAILS))}


def _copy_sqlite(src: Path, dst: Path) -> None:
    """Копия памяти мозгов вместе с тем, что ещё в журнале -wal."""
    a, b = sqlite3.connect(f"file:{src.as_posix()}?mode=rw", uri=True), sqlite3.connect(dst)
    try:
        a.backup(b)
    finally:
        a.close()
        b.close()


def _java_properties(raw: bytes) -> dict[str, str]:
    """Файл глазами сервера: java.util.Properties. От нашего разбора .ini отличается двоеточием и пробелом после ключа,
    \\uXXXX, концом строки и последним из повторов."""
    def plain(s: str) -> str:
        return re.sub(r"\\(u[0-9A-Fa-f]{4}|.)", lambda m: chr(int(m[1][1:], 16)) if len(m[1]) == 5 else {"t": "\t", "n": "\n", "r": "\r", "f": "\f"}.get(m[1], m[1]), s, flags=re.S)

    out, line = {}, ""
    rows = re.split(r"\r\n|\r|\n", raw.decode("utf-8", "replace"))
    for n, part in enumerate(rows, 1):
        part = part.lstrip(" \t\f")
        if not line and (not part or part[0] in "#!"):
            continue
        line += part
        if (len(line) - len(line.rstrip("\\"))) % 2:
            line = line[:-1]
            if n < len(rows):
                continue
        m = re.match(r"((?:\\.|[^\\=: \t\f])*)[ \t\f]*[=:]?[ \t\f]*(.*)", line, re.S)
        out[plain(m[1])], line = plain(m[2]), ""
    return out


def _neutral(raw: bytes, stock: bytes) -> bytes:
    """Настройки для чужого ПК: файл сборки, в который перенесены значения мира. Пароли, ключи, пути и адреса остаются как
    в сборке, а комментарии и ключи, которых она не знает, не переносятся: там бывают заметки."""
    if re.search(rb"\r(?!\n)", raw):  # Java считает одиночный CR концом строки: за ним можно спрятать второй ключ
        return stock
    theirs, ours = configs.ini_values(raw), configs.ini_values(stock)
    keys = [k for k, v in ours.items() if k in theirs and theirs[k] != v and not configs.is_secret(k) and not PLACE_KEY.search(k)]
    try:
        out = configs.with_base_keys(stock, raw, keys, "", "")
    except (KeyError, ValueError):
        return stock
    was, now = _java_properties(stock), _java_properties(out)
    same = was.keys() == now.keys() and all(now[k] == v for k, v in was.items() if configs.is_secret(k) or PLACE_KEY.search(k))
    return out if same else stock  # сервер увидел бы не то, что мы: чужое не берём


def _outside(name: str, mode: str, stock: dict[str, bytes]) -> bool:
    """Файл не уходит с этого ПК: move — сеть, friend — ещё и регистрация, журналы, память и незнакомые настройки."""
    if name in LOCAL_FILES or name.endswith(SQLITE_TAILS):
        return True
    top, _, rel = name.partition("/")
    if "/config/" in name and rel not in stock:
        return mode == FRIEND or PurePosixPath(name).name != "hexid.txt"  # копии и заметки рядом с конфигами: что в них, не знаем
    if mode != FRIEND:
        return False
    if name in FIXED:
        return name not in FRIEND_FIXED
    if rel.startswith("game/log/"):
        return PurePosixPath(rel).name not in LOG_FRIEND
    return PurePosixPath(name).name == "hexid.txt"


def _stock_configs(base: str) -> dict[str, bytes]:
    return builder.chronicle_configs(base, builder.zip_configs(_archive(base)))


def _gather(p: dict, work: Path, mode: str, db_only: bool = False) -> dict[str, Path]:
    """Файлы сохранения вне базы: где лежат (или их вычищенная копия в work). db_only — сохранение из бэкапа базы:
    летопись, память и форум — уже другого времени, их не берём."""
    base = catalog.base_id(p)
    files, stock = {}, _stock_configs(base) if mode != SAVE else {}
    with zipfile.ZipFile(_archive(base)) as z:
        build = set(z.namelist())
    for name, path in _state_files(p).items():
        if name.endswith(SQLITE_TAILS) or (mode != SAVE and _outside(name, mode, stock)):
            continue
        if mode == FRIEND and re.match(r"server/(game|login)/data/", name) and name.partition("/")[2] not in build \
                and not path.name.startswith("L2Hub") and path.suffix.lower() != ".xml":
            continue  # не из сборки, не наше и не споны: чьи-то заметки
        if db_only and (name in FIXED and name != "gmshop.json" or "/log/" in name):
            continue
        if name == "brain/memory.sqlite":
            _copy_sqlite(path, path := work / "memory.sqlite")
        elif mode != SAVE and "/config/" in name and path.suffix.lower() in builder.INI_SUFFIXES:
            raw = _neutral(path.read_bytes(), stock[name.partition("/")[2]])
            path = work / "clean" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(raw)
        files[name] = path
    pack = population.pack(population.choice(p))
    if pack and not pack.get("builtin"):
        files[f"population/{pack['id']}.json"] = pack["path"]
    card = catalog.world_card(p["id"])
    if card["picture"] and mode != FRIEND:  # в фото бывают место и время съёмки
        files[f"picture{Path(card['picture']).suffix}"] = Path(card["picture"])
    if mode != SAVE:
        _no_password(files)
    return files


def _no_password(files: dict[str, Path]) -> None:
    """Последняя проверка: пароль базы мог попасть в настройки мимо Database.ini. Нашёлся — файл не отдаём."""
    try:
        password = builder.db_password().encode()
    except (OSError, RuntimeError):
        return
    if bad := [n for n, f in files.items() if password and password in f.read_bytes()]:
        raise WorldError(f"В файлах {', '.join(bad[:3])} есть пароль базы. Файл мира не собран.")


# ---------- База для друга ----------

def _account_columns(db: str) -> dict[str, list[str]]:
    out: dict[str, list[str]] = {}
    for table, column in wipe._columns(db):
        if ACCOUNT_COLUMN.fullmatch(column):
            out.setdefault(table, []).append(column)
    return out


def _known_tables(p: dict) -> set[str]:
    root = catalog.server_dir(p) / "db_installer" / "sql"
    return {m[1].lower() for f in root.rglob("*.sql") for m in wipe.CREATE_RE.finditer(f.read_text(encoding="utf-8", errors="replace"))} | OUR_TABLES


def _clean_db(p: dict, db: str) -> dict:
    """Убрать из копии базы личное. Незнакомая таблица — пустая: что в ней, мы не знаем. Возвращает отчёт."""
    tables, known = set(wipe._tables(db)), _known_tables(p)
    unknown = sorted(t for t in tables if t.lower() not in known)
    empty = sorted(t for t in tables if t in PRIVATE_TABLES or t in unknown)
    phantom = servers.phantom_account(p)
    quote = population._sql_text
    rows = wipe._sql(f"SELECT account_name, MIN(charId) FROM characters WHERE account_name IS NOT NULL AND account_name <> {quote(phantom)} GROUP BY account_name ORDER BY MIN(charId)", db)
    alias = {population._unescape(r[0]): f"player{i}" for i, r in enumerate(rows, 1)}
    sql = [f"DELETE FROM `{t}`" for t in empty]
    columns = {t: c for t, c in _account_columns(db).items() if t not in empty}
    for table, names in columns.items():
        for column in names:
            keep = ", ".join([quote(phantom), *(quote(a) for a in alias)])
            if table != "characters":
                sql.append(f"DELETE FROM `{table}` WHERE `{column}` NOT IN ({keep})")
            # Через промежуточное имя: чужая учётка может уже называться player1.
            sql += [f"UPDATE `{table}` SET `{column}` = {quote('=' + new)} WHERE `{column}` = {quote(old)}" for old, new in alias.items()]
            sql += [f"UPDATE `{table}` SET `{column}` = {quote(new)} WHERE `{column}` = {quote('=' + new)}" for new in alias.values()]
    if "items" in tables:
        mail = "SELECT object_id FROM items WHERE loc = 'MAIL'"
        sql += [f"DELETE FROM `{t}` WHERE itemId IN ({mail})" for t in ("item_attributes", "item_elementals", "item_variations") if t in tables]
        sql.append("DELETE FROM items WHERE loc = 'MAIL'")
    if "heroes" in tables and ("heroes", "message") in wipe._columns(db):
        sql.append("UPDATE heroes SET message = ''")
    where = " OR ".join(f"var LIKE '{v}'" for v in PRIVATE_VARIABLES)
    sql += [f"DELETE FROM `{t}` WHERE {where}" for t in ("character_variables", "global_variables") if t in tables]
    wipe._sql(";\n".join(sql) + ";", db)
    counts = wipe._counts(db)
    left = [t for t in empty if counts.get(t)]
    allowed = {phantom, *alias.values()}
    for table, names in columns.items():
        for column in names:
            left += [f"{table}.{column}" for r in wipe._sql(f"SELECT DISTINCT `{column}` FROM `{table}` WHERE `{column}` IS NOT NULL", db) if population._unescape(r[0]) not in allowed]
    if left:
        raise WorldError(f"Личное осталось в {', '.join(sorted(set(left))[:5])}. Файл для друга не собран.")
    return {"rows": counts, "people": len(alias), "emptied": empty, "unknown": unknown}


def _friend_dump(p: dict, dump: Path, target: Path) -> dict:
    work = wipe._create_side(p, wipe.WORLD_OUT)
    try:
        backups._import({"database": work}, dump)
        report = _clean_db(p, work)
        backups._dump({"database": work}, target)
    finally:
        wipe._drop_side(work)
    return report


# ---------- Упаковка ----------

def _pack(p: dict, target: Path, mode: str, title: str = "", backup: Path | None = None, out=print) -> dict:
    """Мир одним файлом. backup — вместо живой базы её прежний бэкап .sql."""
    check(p)
    if reason := busy(p):
        raise WorldError(reason)
    if reason := start_blocker(p):
        raise WorldError(reason)
    if not catalog.server_dir(p).is_dir():
        raise WorldError(f"Нет сервера {catalog.server_dir(p)}. Сохранять нечего.")
    wipe.check(p)
    prepare(p, _quiet)  # не запускали после пересборки: иначе прежние файлы сборки сошли бы за правки мира
    base = catalog.base_profile(p)
    manifest = {"format": FORMAT, "mode": mode, "chronicle": base["id"], "name": _title(p), "title": title,
                "created": datetime.now().isoformat(timespec="seconds"), "l2hub": __version__, "build": build_info(base), "maps": maps_info(p)}
    with _workdir() as work:
        dump = work / "db.sql"
        if backup:
            shutil.copyfile(backup, dump)
            manifest["rows"] = None  # сколько строк было тогда, бэкап не помнит
        else:
            def run() -> None:
                wipe._guard_objects(p["database"])
                backups._dump(p, dump)
                manifest["rows"] = wipe._counts(p["database"])
                if mode == FRIEND:
                    clean = work / "friend.sql"
                    manifest.update(_friend_dump(p, dump, clean))
                    os.replace(clean, dump)
            out("Снимаю базу…")
            backups._with_mariadb(run)
        _whole(dump)
        files = {"db.sql": dump, **_gather(p, work, mode, db_only=backup is not None)}
        if bad := [n for n in files if not _allowed(n)]:
            raise WorldError(f"Файл с неожиданным именем: {bad[0]}")
        manifest["files"] = {n: _sha(f) for n, f in sorted(files.items())}
        target.parent.mkdir(parents=True, exist_ok=True)
        tmp = target.with_name(target.name + ".tmp")
        try:
            with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
                z.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False, indent=1))
                for n in sorted(files):
                    z.write(files[n], n)
            with tmp.open("rb+") as f:
                os.fsync(f.fileno())
            if reason := busy(p):  # мир запустили, пока мы его читали
                raise WorldError(reason)
            _verify(tmp)
            os.replace(tmp, target)
        finally:
            tmp.unlink(missing_ok=True)
    out(f"Готово: {target}, {target.stat().st_size / 2**20:.1f} МБ")
    return {"file": str(target), "name": target.name, "size": target.stat().st_size, "manifest": manifest}


def _whole(dump: Path) -> None:
    with dump.open("rb") as f:
        f.seek(max(0, dump.stat().st_size - 200))
        if wipe.DUMP_END not in f.read():
            raise WorldError("Дамп базы оборван: в конце нет отметки mariadb-dump.")


def read_manifest(path: Path) -> dict:
    try:
        with zipfile.ZipFile(path) as z:
            data = json.loads(z.read("manifest.json"))
        if isinstance(data, dict) and data.get("format") != FORMAT and isinstance(data.get("format"), int):
            return data
        if isinstance(data["files"], dict) and data["mode"] in (SAVE, MOVE, FRIEND) and {"build", "maps", "chronicle", "created", "l2hub", "rows"} <= data.keys():
            return data
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile):
        pass
    raise WorldError(f"{Path(path).name} — не файл мира L2Hub или он повреждён.")


def _verify(path: Path, folder: Path | None = None) -> dict:
    """Состав, имена и суммы. folder — туда же распаковать: дальше работаем только с проверенными копиями."""
    manifest = read_manifest(path)
    if manifest["format"] != FORMAT:
        return manifest  # откажет compare: пишет, что нужна новая программа
    with zipfile.ZipFile(path) as z:
        names = [i.filename for i in z.infolist()]
        if len(names) != len(set(names)) or set(names) != {"manifest.json", *manifest["files"]} or "db.sql" not in names:
            raise WorldError(f"{path.name}: состав файла не сходится с описью.")
        if bad := [n for n in manifest["files"] if not _allowed(n)]:
            raise WorldError(f"{path.name}: внутри лишний файл {bad[0]!r}.")
        if folder and sum(i.file_size for i in z.infolist()) > shutil.disk_usage(folder).free:
            raise WorldError("На диске не хватает места, чтобы распаковать мир.")
        for name, want in manifest["files"].items():
            digest = hashlib.sha256()
            to = folder / name if folder else None
            if to:
                to.parent.mkdir(parents=True, exist_ok=True)
            try:
                with z.open(name) as src, (to.open("wb") if to else open(os.devnull, "wb")) as dst:
                    while chunk := src.read(1 << 20):
                        digest.update(chunk)
                        dst.write(chunk)
            except (zipfile.BadZipFile, EOFError, zlib.error) as e:
                raise WorldError(f"{path.name}: {name} повреждён.") from e
            if digest.hexdigest() != want:
                raise WorldError(f"{path.name}: {name} не сошёлся с суммой в описи.")
    return manifest


# ---------- Проверка дампа ----------

_TOKEN = re.compile(rb"(?P<text>'(?:[^'\\]++|\\.|'')*+')|(?P<name>`[^`]*+`)|(?P<note>^--(?:[ \r\t][^\n]*+)?$)", re.S | re.M)
# Режим SQL и кодировка решают, где у клиента кончается строка. Поэтому SET — только то, что пишет mariadb-dump: сохранить
# прежнее значение, вернуть его или поставить известное.
_SET = re.compile(rb"(?:/\*M?!\d{5,6} )?SET ([^;/]*?) ?(?:\*/)?", re.I)
_SET_VARS = rb"(?:TIME_ZONE|CHARACTER_SET_CLIENT|CHARACTER_SET_RESULTS|COLLATION_CONNECTION|UNIQUE_CHECKS|FOREIGN_KEY_CHECKS|SQL_MODE|SQL_NOTES|NOTE_VERBOSITY|AUTOCOMMIT)"
_SET_ONE = re.compile(rb"\s*(?:NAMES utf8mb4|@OLD_(?P<a>" + _SET_VARS + rb")\s*=\s*@@(?P=a)|(?:@@)?(?P<b>" + _SET_VARS + rb")\s*=\s*@OLD_(?P=b)"
                      rb"|@saved_cs_client\s*=\s*@@character_set_client|character_set_client\s*=\s*(?:utf8mb[34]|@saved_cs_client)"
                      rb"|SQL_MODE='NO_AUTO_VALUE_ON_ZERO'|TIME_ZONE='[+-]\d\d:\d\d'"
                      rb"|(?:@@)?(?:UNIQUE_CHECKS|FOREIGN_KEY_CHECKS|SQL_NOTES|NOTE_VERBOSITY|AUTOCOMMIT)\s*=\s*\d)\s*", re.I)
_SET_TEXT = re.compile(rb"'(?:NO_AUTO_VALUE_ON_ZERO|[+-]\d\d:\d\d)'")
_STATEMENTS = re.compile(
    rb"|".join((rb"", rb"DROP TABLE IF EXISTS `", rb"LOCK TABLES ` WRITE", rb"UNLOCK TABLES", rb"COMMIT",
                rb"START TRANSACTION", rb"/\*!\d{5} ALTER TABLE ` (?:DIS|EN)ABLE KEYS \*/",
                rb"INSERT INTO `(?: \([`, ]*\))? VALUES(?:0x[0-9A-Fa-f]++|[\s(),.\d+'-]|NULL|_binary|[eE](?=[+\d-]))*+",
                rb"CREATE TABLE ` \(.*\)[^()]*")), re.S)
_CREATE_BAD = re.compile(rb"\b(?:SELECT|UNION|LIKE|DIRECTORY|CONNECTION|LOAD_FILE|SYSTEM|TABLE_TYPE)\b|/\*|--|[#\"\\]", re.I)
_ENGINE = re.compile(rb"\bENGINE ?= ?(\w+)", re.I)


def check_sql(raw: bytes) -> None:
    """В дампе только то, что пишет mariadb-dump: таблицы и их строки в одной базе. Чужой файл мог бы нести команды
    клиента (\\!, source) и запросы в другие базы, а заливаем мы от root. Незнакомый оператор — отказ."""
    if b"\0" in raw:
        raise WorldError("В дампе мира двоичный мусор. Мир не загружен.")
    names_ok = True

    def token(m: re.Match) -> bytes:
        nonlocal names_ok
        if m["name"] is not None:
            names_ok &= bool(re.fullmatch(rb"`\w+`", m["name"]))
            return b"`"
        if m["text"] is None:
            return b""
        return m["text"] if m.string[m.start() - 1:m.start()] == b"=" and _SET_TEXT.fullmatch(m["text"]) else b"'"

    bare = _TOKEN.sub(token, raw.removeprefix(b"/*M!999999\\- enable the sandbox mode */")).replace(b"\r", b"")
    if not names_ok:
        raise WorldError("В дампе мира странное имя таблицы. Мир не загружен.")
    if b"--" in bare:  # клиент видит комментарий и посреди строки: за ним кавычка для нас открывает текст, а для него нет
        raise WorldError("В дампе мира комментарий внутри команды. Мир не загружен.")
    for part in bare.split(b";"):
        s = part.strip()
        if setting := _SET.fullmatch(s):
            if not all(_SET_ONE.fullmatch(x) for x in setting[1].split(b",")):
                raise WorldError("В дампе мира незнакомый режим SQL. Мир не загружен.")
            continue
        ok = _STATEMENTS.fullmatch(s)
        if ok and s.startswith(b"CREATE"):
            engine = _ENGINE.search(s)
            ok = not _CREATE_BAD.search(s) and engine and engine[1].lower() in (b"innodb", b"aria", b"myisam", b"memory")
        if not ok:
            raise WorldError(f"В дампе мира незнакомая команда: {s[:60].decode('utf-8', 'replace')!r}. Мир не загружен.")


# ---------- Список и карточка ----------

def saves(p: dict) -> list[dict]:
    """Сохранения мира, новые первыми. Нечитаемый файл — с полем error."""
    out = []
    folder = saves_dir(p)
    for f in sorted(folder.glob(f"*{SUFFIX}"), reverse=True) if folder.is_dir() else []:
        row = {"file": f.name, "time": f.name[:19], "size": f.stat().st_size}
        try:
            m = read_manifest(f)
            row.update(title=m.get("title", ""), l2hub=m["l2hub"], base_only=m["rows"] is None)
        except (WorldError, KeyError) as e:
            row["error"] = str(e)
        out.append(row)
    return out


def listing() -> list[dict]:
    """Все миры: прежние профили Mobius и созданные здесь."""
    out = []
    for p in catalog.load_profiles().values():
        if p.get("type") != "mobius":
            continue
        out.append({"id": p["id"], "chronicle": catalog.base_id(p), "own": not catalog.is_world(p), "database": p["database"],
                    **catalog.world_card(p["id"]), "name": _title(p), "saves": len(saves(p)), "blocked": bool(start_blocker(p))})
    return out


@_locked
def rename(p: dict, name: str) -> str:
    check(p)
    name = _check_name(name, p["id"])
    _update_card(p["id"], name=name)
    return name


def _picture_kind(raw: bytes) -> str | None:
    if len(raw) > PICTURE_MAX:
        return None
    return next((ext for head, ext in PICTURES.items() if raw.startswith(head) and (ext != ".webp" or raw[8:12] == b"WEBP")), None)


@_locked
def set_picture(p: dict, source: str | Path | None) -> str:
    """Картинка карточки: копия png, jpg или webp. None — убрать."""
    check(p)
    if source is None:
        _update_card(p["id"], picture="")
        return ""
    raw = Path(source).read_bytes()
    kind = _picture_kind(raw)
    if not kind:
        raise WorldError("Картинка мира — png, jpg или webp до 10 МБ.")
    _folder().mkdir(parents=True, exist_ok=True)
    name = f"{p['id']}{kind}"
    (_folder() / name).write_bytes(raw)
    _update_card(p["id"], picture=name)
    return str(_folder() / name)


# ---------- Новый мир ----------

def _new_id(base: str) -> str:
    """Свободный номер. Занят и тот, от которого остались хоть бэкапы: чужое прошлое новому миру ни к чему."""
    n = 2
    while True:
        wid = f"{base}_w{n}"
        left = (paths.PROFILES / f"{wid}.json", paths.SERVERS / wid, paths.BACKUPS / "db" / wid, paths.BACKUPS / "worlds" / wid, paths.BACKUPS / "wipe" / wid,
                paths.DATA / "brain" / f"{wid}.sqlite", _card_file(wid))
        if not any(x.exists() for x in left):
            return wid
        n += 1


def _put(files: dict[str, Path], p: dict) -> None:
    for name, src in files.items():
        to = _target(p, name)
        to.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, to)


def _import_dump(db: str, dump: Path, rows: dict | None) -> None:
    backups._import({"database": db}, dump)
    got = wipe._counts(db)
    if not got or (rows is not None and got != rows):
        wrong = sorted(t for t in {*got, *(rows or {})} if got.get(t) != (rows or {}).get(t))
        raise WorldError(f"База залилась не так, как в описи: {', '.join(wrong[:5]) or 'нет таблиц'}.")


def _merge_configs(p: dict, out) -> None:
    """Настройки из сохранения старше сборки: недостающие ключи и новые умолчания — как при обычной пересборке."""
    base = catalog.base_id(p)
    builder.deploy_configs(base, _archive(base), catalog.server_dir(p), builder.chronicle_patches(base), None, out, world=p["id"])


def _new_world(source: dict, name: str, out, folder: Path | None = None, manifest: dict | None = None, origin: str = "",
               settings: dict[str, Path] | None = None) -> dict:
    """Мир с нуля или из распакованного сохранения; settings — настройки, которые он возьмёт у соседа. Новый мир всегда
    открыт только этому ПК: server_setup идёт после чужих настроек. Профиль пишется последним: сорвалось — мира нет."""
    base = catalog.base_profile(source)
    name = _check_name(name)
    if not catalog.server_dir(base).is_dir():
        raise WorldError(f"Нет сервера {catalog.server_dir(base)}. Сначала установи хронику.")
    wid = _new_id(base["id"])
    p = {**json.loads(json.dumps(source)), "id": wid, "chronicle": base["id"], "world": True, "server": f"servers/{wid}/server", "database": DB_PREFIX + wid}
    p.pop("accountCompanionPilot", None)
    files = {n: folder / n for n in manifest["files"] if n != "db.sql" and not EXTRA_RE.fullmatch(n)} if manifest else settings or {}
    made_db = False

    def database() -> None:
        nonlocal made_db
        db = p["database"]
        if builder.database_exists(db):
            raise WorldError(f"База {db} уже есть, хотя мира с ней нет. Мир не создан.")
        made_db = True
        if manifest:
            out("Заливаю базу…")
            builder.create_database(db)
            _import_dump(db, folder / "db.sql", manifest["rows"])
        builder.server_setup(p, out)  # новая база, если своей не залили; доступ к базе и локальный режим

    server = catalog.server_dir(p)
    try:
        server.mkdir(parents=True)
        out("Готовлю файлы мира…")
        _deploy({**p}, out, fresh=True)
        builder.rename_database(wid, p["database"], _quiet)
        if files:
            _put(files, p)
            _merge_configs(p, out if manifest else _quiet)
        if manifest:
            _add_population(folder, manifest, out)
        backups._with_mariadb(database)
        wipe.check(p)
        card = {"name": name, "created": datetime.now().isoformat(timespec="seconds"), "from": origin}
        if manifest and (picture := next((n for n in manifest["files"] if n.startswith("picture.")), None)):
            if kind := _picture_kind((folder / picture).read_bytes()):
                shutil.copyfile(folder / picture, _folder() / f"{wid}{kind}")
                card["picture"] = f"{wid}{kind}"
        _update_card(wid, **card)
        profile = paths.PROFILES / f"{wid}.json"
        tmp = profile.with_suffix(".tmp")
        tmp.write_text(json.dumps(p, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
        os.replace(tmp, profile)
    except BaseException:
        _discard(p, made_db, out)
        raise
    out(f"Мир «{name}» готов: {wid}")
    return {"id": wid, "name": name, "database": p["database"]}


def _add_population(folder: Path, manifest: dict, out) -> None:
    """Свой набор населения общий для всех миров: чужой с тем же именем не перекрываем."""
    for name in manifest["files"]:
        if not name.startswith("population/"):
            continue
        to = population.USER / PurePosixPath(name).name
        try:
            population.load_pack(folder / name)
        except population.PackError as e:
            out(f"Набор населения {to.stem} не подошёл: {e}")
            continue
        if to.exists() and to.read_bytes() != (folder / name).read_bytes():
            out(f"Набор населения {to.stem} здесь уже есть и другой: остаётся здешний.")
        elif not to.exists():
            to.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(folder / name, to)


def _discard(p: dict, made_db: bool, out) -> None:
    """Убрать недоделанный мир: он создан этой же командой, ничего чужого в нём нет."""
    wid, folder, left = p["id"], paths.SERVERS / p["id"], ""
    if made_db and p["database"] == DB_PREFIX + wid and WORLD_RE.fullmatch(wid):
        try:
            backups._with_mariadb(lambda: wipe._sql(f"DROP DATABASE IF EXISTS `{p['database']}`"))
        except (RuntimeError, OSError):
            left = p["database"]  # первая ошибка важнее
    trash = [_target(p, n) for n in FIXED] + [f for f in _folder().glob(f"{wid}.*")]
    if folder.is_dir():
        unlink_shared(folder)
        trash.append(folder)
    for f in trash:
        if f.exists():
            try:
                backups.to_recycle_bin(f)
            except OSError:
                pass
    if left:
        _write_json(_card_file(wid), {"discarded": left})  # номер занят: иначе каждый следующий мир упёрся бы в эту базу
        out(f"От несозданного мира осталась база {left}: MariaDB не ответила. Следующему миру она не помешает.")


@_locked
def create(p: dict, name: str, keep_settings: bool = False, out=print) -> dict:
    """Новый пустой мир той же хроники. keep_settings — с настройками и ценами мира p, иначе — как в сборке."""
    check(p)
    settings = {n: f for n, f in _state_files(p).items() if ("/config/" in n and PurePosixPath(n).name != "hexid.txt") or n == "gmshop.json"} if keep_settings else None
    return _new_world(p, name, out, settings=settings)


def _trusted(path: Path) -> bool:
    """Сохранение сделано здесь: лежит в папке сохранений этого лаунчера."""
    return (paths.BACKUPS / "worlds").resolve() in path.resolve().parents


def _open(path: Path, folder: Path, source: dict, force: bool, out) -> dict:
    """Проверить и распаковать файл мира; чужому — обезвредить пути, адреса и секреты в настройках."""
    manifest = _verify(path, folder)
    base = catalog.base_profile(source)
    _require(manifest, base, force, out)
    _whole(folder / "db.sql")
    check_sql((folder / "db.sql").read_bytes())
    if manifest["mode"] != SAVE or not _trusted(path):
        stock = _stock_configs(base["id"])
        for name in list(manifest["files"]):
            top, _, rel = name.partition("/")
            if "/config/" not in name:
                continue
            if _outside(name, MOVE, stock):
                del manifest["files"][name]
            elif rel in stock and PurePosixPath(name).suffix.lower() in builder.INI_SUFFIXES:
                (folder / name).write_bytes(_neutral((folder / name).read_bytes(), stock[rel]))
    return manifest


@_locked
def import_file(path: str | Path, name: str = "", force: bool = False, out=print) -> dict:
    """Файл мира (перенос, от друга или своё сохранение) — в новый мир. Хроника должна быть установлена."""
    path = Path(path)
    chronicle = read_manifest(path).get("chronicle")
    if chronicle not in catalog.load_profiles():
        raise WorldError(f"Это мир хроники {chronicle}, а она не установлена. Сначала установи её.")
    source = catalog.profile(chronicle)
    check(source)
    with _workdir() as work:
        manifest = _open(path, work, source, force, out)
        return _new_world(source, name or _free_name(manifest.get("name") or path.stem), out, work, manifest, origin=path.name)


def _title(p: dict) -> str:
    """Имя мира, а у прежнего без имени — название хроники."""
    name = catalog.world_card(p["id"])["name"]
    return name if name != p["id"] else next((c["name"] for c in catalog.load_catalog() if c["id"] == p["id"]), name)


def _free_name(name: str) -> str:
    taken = {catalog.world_card(pid)["name"].casefold() for pid in catalog.load_profiles()}
    name = " ".join(str(name).split())[:NAME_MAX - 6] or "Мир"
    return next(x for x in (name, *(f"{name} ({n})" for n in range(2, 1000))) if x.casefold() not in taken)


@_locked
def clone(p: dict, name: str = "", out=print) -> dict:
    """Независимая копия мира, какой он сейчас. Источник должен быть выключен."""
    name = _check_name(name or _free_name(f"{_title(p)}, копия"))
    with _workdir() as work:
        file, folder = work / f"clone{SUFFIX}", work / "world"
        folder.mkdir()
        _pack(p, file, SAVE, out=_quiet)
        return _new_world(p, name, out, folder, _open(file, folder, p, True, out), origin=p["id"])


# ---------- Сохранение, восстановление, обмен ----------

def _new_save(p: dict) -> Path:
    stamp, n = _stamp(), 2
    target = saves_dir(p) / f"{stamp}{SUFFIX}"
    while target.exists():
        target = saves_dir(p) / f"{stamp}~{n}{SUFFIX}"
        n += 1
    return target


@_locked
def save(p: dict, title: str = "", out=print) -> dict:
    return _pack(p, _new_save(p), SAVE, " ".join(title.split())[:80], out=out)


@_locked
def export(p: dict, mode: str, target: str | Path | None = None, out=print) -> dict:
    """Файл для своего другого ПК (move) или для друга (friend)."""
    if mode not in (MOVE, FRIEND):
        raise WorldError("Экспорт бывает move — себе на другой ПК или friend — другу.")
    path = Path(target) if target else paths.DATA / "friends" / p["id"] / f"{p['id']}_{mode}_{_stamp()}{SUFFIX}"
    if path.suffix != SUFFIX:
        path = path.with_name(path.name + SUFFIX)
    if path.exists():
        raise WorldError(f"{path} уже есть. Укажи другое имя.")
    return _pack(p, path, mode, out=out)


def _when(text: str) -> str:
    """Дата из команды — в вид отметки файла. Только день — до его конца."""
    for fmt, end in (("%Y-%m-%d %H:%M:%S", ""), ("%Y-%m-%d_%H-%M-%S", ""), ("%Y-%m-%d %H:%M", "59"), ("%Y-%m-%d", "23-59-59")):
        try:
            t = datetime.strptime(text.strip(), fmt)
        except ValueError:
            continue
        s = t.strftime("%Y-%m-%d_%H-%M-%S")
        return s[:len(s) - len(end)] + end
    raise WorldError("Дата — в виде 2026-12-20 или «2026-12-20 18:30».")


def find(p: dict, name: str | None = None, at: str | None = None) -> Path:
    """Сохранение по имени файла, last или последнее не позже даты. Бэкап базы .sql — только по имени: файлов мира в нём нет."""
    items = [s for s in saves(p) if not s.get("error")]
    if at:
        limit = _when(at)
        found = next((s for s in items if s["time"] <= limit), None)
        if not found:
            sql = next((b["name"] for b in backups.list_backups(p) if b["time"] <= limit), None)
            raise WorldError(f"Сохранений мира на {at} нет." + (f" Есть бэкап одной базы, без летописи и памяти: {sql}. Можно взять его по имени." if sql else ""))
        return saves_dir(p) / found["file"]
    if name in (None, "last"):
        if not items:
            raise WorldError("Сохранений у этого мира ещё нет.")
        return saves_dir(p) / items[0]["file"]
    if any(s["file"] == name for s in items):
        return saves_dir(p) / name
    if any(b["name"] == name for b in backups.list_backups(p)):
        return backups.backup_dir(p) / name
    raise WorldError(f"Нет такого сохранения: {name}")


def _as_world_file(p: dict, path: Path, work: Path) -> Path:
    """Бэкап базы .sql — в файл мира с нынешними настройками: дальше путь один."""
    if path.suffix != ".sql":
        return path
    target = work / f"backup{SUFFIX}"
    _pack(p, target, SAVE, path.name, backup=path, out=_quiet)
    return target


@_locked
def restore_as_new(p: dict, path: Path, name: str, force: bool = False, out=print) -> dict:
    name = _check_name(name)
    with _workdir() as work:
        folder = work / "world"
        folder.mkdir()
        manifest = _open(_as_world_file(p, path, work), folder, p, force, out)
        return _new_world(p, name, out, folder, manifest, origin=f"{p['id']}, {path.name}")


@_locked
def restore(p: dict, path: Path, confirm: str | None, force: bool = False, out=print) -> dict:
    """Вернуть мир к сохранению поверх нынешнего. Нынешний сначала сохраняется целиком. База подменяется одним RENAME,
    как в вайпе. Обрыв на середине помнит журнал: такой мир не запустится, пока восстановление не повторят."""
    check(p)
    wipe.check(p)
    if confirm != p["id"]:
        raise WorldError(f"Восстановление поверх мира не подтверждено: нужно --confirm {p['id']}")
    if reason := wipe.blocker(p):
        raise WorldError(reason)
    broken = _broken(p)
    if broken and path.suffix == ".sql":
        raise WorldError(f"Прошлое восстановление прервалось. Сначала вернись к {broken['safety']} или {broken['source']}.")
    result: dict = {}
    with _workdir() as work:
        folder = work / "world"
        folder.mkdir()
        manifest = _open(_as_world_file(p, path, work), folder, p, force, out)
        if broken:
            safety = broken["safety"]
        else:
            out("Сохраняю нынешний мир…")
            safety = _pack(p, _new_save(p), SAVE, SAFETY_TITLE, out=_quiet)["name"]
        backups._with_mariadb(lambda: result.update(_replace(p, folder, manifest, {"safety": safety, "source": path.name}, bool(broken), out)))
    _add_population_safe(p, out)
    backups._log(p, f"мир восстановлен из {path.name}; прежний мир — {safety}")
    return {**result, "safety": safety}


def _add_population_safe(p: dict, out) -> None:
    choice = population.choice(p)
    if choice not in (population.AUTO, population.DEFAULT) and not population.pack(choice):
        out(f"Набора населения {choice} в data/populations нет: пешки останутся с именами из базы.")


def _replace(p: dict, folder: Path, manifest: dict, journal: dict, broken: bool, out) -> dict:
    db = p["database"]
    old = wipe._side(p, wipe.WORLD_OLD)
    wipe._guard_objects(db)
    if wipe._exists(old):
        if not broken and wipe._tables(old):
            raise WorldError(f"Осталась база {old}, а журнала восстановления нет. Разбери вручную, мир не тронут.")
        wipe._drop_side(old)  # прежний мир из прерванного восстановления: он весь в сохранении safety
    out("Заливаю базу рядом…")
    new = wipe._create_side(p, wipe.WORLD_NEW)
    stash = saves_dir(p) / f"replaced_{_stamp()}_{uuid.uuid4().hex[:4]}"
    done: list[tuple[Path, Path | None]] = []
    try:
        _import_dump(new, folder / "db.sql", manifest["rows"])
        want = wipe._counts(new)
        if reason := wipe.blocker(p):
            raise WorldError(reason)
        _write_json(_journal(p["id"]), {**journal, "started": _stamp()})
        try:
            out("Меняю мир…")
            with configs.write_lock:
                _swap_files(p, folder, manifest, stash, done)
            wipe._create_side(p, wipe.WORLD_OLD)
            wipe._swap(db, new, old, set())
        except Exception:
            _undo_files(done)
            wipe._drop_empty(old)
            if not broken:
                _journal(p["id"]).unlink(missing_ok=True)
            raise
    finally:
        wipe._drop_side(new)
    if (after := wipe._counts(db)) != want:
        raise WorldError(f"После подмены в базе не те строки. Прежний мир — в {journal['safety']}.")
    _merge_configs(p, out)
    wipe.settle_commands(p, db)
    wipe._drop_side(old)
    wipe.release_guards(p)
    _journal(p["id"]).unlink(missing_ok=True)
    return {"rows": sum(after.values()), "files": len(manifest["files"]) - 1, "replaced": str(stash) if stash.is_dir() else ""}


def _swap_files(p: dict, folder: Path, manifest: dict, stash: Path, done: list) -> None:
    """Файлы мира — как в сохранении. Прежние уезжают в stash; что поменяли, записано в done для возврата."""
    current = _state_files(p)
    wanted = {n: folder / n for n in manifest["files"] if n != "db.sql" and not EXTRA_RE.fullmatch(n)}

    def park(name: str, path: Path) -> None:
        kept = None
        if path.is_file():
            kept = stash / name
            kept.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(path), str(kept))
        done.append((path, kept))

    with zipfile.ZipFile(_archive(catalog.base_id(p))) as z:
        stock = set(z.namelist())
        for name, path in current.items():
            if name in wanted:
                continue
            park(name, path)
            rel = name.partition("/")[2]
            if name.startswith("server/") and "/data/" in name and rel in stock:
                path.write_bytes(z.read(rel))  # с тех пор правили, а в сохранении файл был как в сборке
    for name, src in wanted.items():
        to = _target(p, name)
        if to.is_file() and to.stat().st_size == src.stat().st_size and to.read_bytes() == src.read_bytes():
            continue
        park(name, to)
        to.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, to)


def _undo_files(done: list[tuple[Path, Path | None]]) -> None:
    for path, kept in reversed(done):
        if path.is_file():
            os.chmod(path, stat.S_IWRITE)
            path.unlink()  # копия из сохранения или архива сборки
        if kept:
            shutil.move(str(kept), str(path))


@_locked
def remove(p: dict, confirm: str | None, out=print) -> dict:
    """Убрать созданный мир: сохранение целиком, база сносится, файлы — в Корзину. Сборка хроники остаётся."""
    from . import space  # noqa: PLC0415 — space сам зовёт unlink_shared
    if not catalog.is_world(p):
        raise WorldError(f"{p['id']} — сама хроника, на её сборке стоят остальные миры. Её убирает «Место на диске».")
    if confirm != p["id"]:
        raise WorldError(f"Удаление мира не подтверждено: нужно --confirm {p['id']}")
    if reason := wipe.blocker(p):
        raise WorldError(reason)
    alive: list[bool] = []
    backups._with_mariadb(lambda: alive.append(wipe._exists(p["database"])))
    if alive[0]:
        last = _pack(p, _new_save(p), SAVE, "перед удалением мира", out=_quiet)["file"]
    else:  # прошлое удаление оборвалось: базы уже нет, мир — в сохранении, осталось убрать файлы
        last = next((str(saves_dir(p) / s["file"]) for s in saves(p) if not s.get("error")), "")
    if alive[0] or catalog.server_dir(p).is_dir():
        space.remove(p, p["id"], with_db=alive[0], with_backups=False, out=out)
    else:
        backups.to_recycle_bin(paths.PROFILES / f"{p['id']}.json")
    for f in [_target(p, "gmshop.json"), *_folder().glob(f"{p['id']}.*")]:
        if f.exists():
            backups.to_recycle_bin(f)
    out(f"Мир убран. Вернуть: python -m l2hub.cli worlds import {last}" if last else "Мир убран.")
    return {"save": last}


# ---------- Команда ----------

HELP = """Миры (launcher/l2hub/worlds.py):
  worlds                                      — все миры
  worlds <id>                                 — карточка мира и его сохранения
  worlds <id> create "Имя" [--keep-settings]  — новый пустой мир той же хроники
  worlds <id> clone ["Имя"]                   — независимая копия
  worlds <id> save ["подпись"]                — сохранить, например перед событием
  worlds <id> restore [<файл>|last] [--at 2026-12-20] --as-new "Имя"
  worlds <id> restore [<файл>|last] [--at "2026-12-20 18:30"] --confirm <id>
  worlds <id> export move|friend [<файл>]     — себе на другой ПК или другу
  worlds import <файл> ["Имя"]                — файл мира в новый мир
  worlds check <файл>                         — подойдёт ли файл к этой сборке и картам
  worlds <id> rename "Имя" | picture <файл|->
  worlds <id> remove --confirm <id>
Другая сборка или другие карты — отказ; загрузить всё равно — --force."""


def _show(p: dict) -> None:
    card = catalog.world_card(p["id"])
    print(f"{_title(p)} — {p['id']}, база {p['database']}" + (f", создан {card['created']}" if card["created"] else ""))
    print(start_blocker(p) or busy(p) or "Мир выключен.")
    for s in saves(p):
        print(f"  {s['file']:<32} {s['size'] / 2**20:7.1f} МБ  " + (s.get("error") or s["title"] + (" (одна база)" if s["base_only"] else "")))


def command(args) -> int:
    """python -m l2hub.cli worlds …"""
    first, sub, rest = args.chronicle, args.name, args.rest
    try:
        if not first:
            for w in listing():
                kind = "прежний мир хроники" if w["own"] else "созданный мир"
                print(f" {w['id']:<20} {w['name']:<28} {kind:<20} {w['saves']:>3} сохр." + (" — ВОССТАНОВЛЕНИЕ ПРЕРВАНО" if w["blocked"] else ""))
        elif first == "import" and sub:
            import_file(sub, rest[0] if rest else "", args.force)
        elif first == "check" and sub:
            m = read_manifest(Path(sub))
            if m["chronicle"] not in catalog.load_profiles():
                raise WorldError(f"Хроника {m['chronicle']} не установлена.")
            _verify(Path(sub))
            r = compare(m, catalog.profile(m["chronicle"]))
            print(f"{m.get('name') or 'Мир без имени'}: {m['chronicle']}, L2Hub {m['l2hub']}, {m['created']}")
            print("\n".join(r["stop"] + r["risk"] + r["note"]) or "Подходит: сборка и карты те же.")
            return 1 if r["stop"] or r["risk"] else 0
        elif first not in catalog.load_profiles():
            print(f"Нет мира {first}\n{HELP}")
            return 1
        else:
            return _world_command(catalog.profile(first), sub, rest, args)
    except (RuntimeError, OSError, ValueError) as e:
        print(f"ОШИБКА: {e}")
        return 1
    except (KeyError, TypeError, AttributeError) as e:
        print(f"ОШИБКА: опись мира повреждена ({type(e).__name__}: {e})")
        return 1
    return 0


def _world_command(p: dict, sub: str | None, rest: list[str], args) -> int:
    word = rest[0] if rest else None
    if not sub:
        _show(p)
    elif sub == "create" and word:
        create(p, word, args.keep_settings)
    elif sub == "clone":
        clone(p, word or "")
    elif sub == "save":
        save(p, word or "")
    elif sub == "restore":
        path = find(p, word, args.at)
        if args.as_new:
            restore_as_new(p, path, args.as_new, args.force)
        elif args.confirm:
            r = restore(p, path, args.confirm, args.force)
            print(f"Мир как в {path.name}. Прежний сохранён: {r['safety']}")
        else:
            print(f"Нашлось {path.name}. В новый мир: --as-new \"Имя\". Поверх нынешнего (он сохранится): --confirm {p['id']}")
    elif sub == "export" and word:
        r = export(p, word, rest[1] if len(rest) > 1 else None)
        if word == FRIEND:
            m = r["manifest"]
            print(f"Людей: {m['people']}, учётки заменены на player1…; пароль к ним — любой при первом входе. Очищено таблиц: {len(m['emptied'])}.")
            if m["unknown"]:
                print(f"Незнакомые таблицы ушли пустыми: {', '.join(m['unknown'])}")
    elif sub == "rename" and word:
        rename(p, word)
    elif sub == "picture" and word:
        set_picture(p, None if word == "-" else word)
    elif sub == "remove":
        remove(p, args.confirm)
    else:
        print(HELP)
        return 1
    return 0
