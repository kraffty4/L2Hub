# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Состояние хроники и проверка «всё ли работает»: процессы, порты, логи, база, клиент."""

import json
import re
import subprocess
import time
import urllib.request
from collections.abc import Callable
from pathlib import Path

import psutil

from . import backups, catalog, clientsys, gameexit, l2ini, l2solo, machine, modes, msxml, network, paths, servers

_online_cache: dict[str, tuple[float, int | None]] = {}


def _tail(path: Path, size: int = 200_000) -> str:
    if not path.exists():
        return ""
    with path.open("rb") as f:
        f.seek(0, 2)
        n = f.tell()
        f.seek(max(0, n - size))
        return f.read().decode("utf-8", "replace")


def log_path(p: dict, part: str, kind: str = "java") -> Path:
    return servers.log_file(p, part, kind)


def log_tail(p: dict, part: str, lines: int = 80) -> list[str]:
    if l2solo.is_l2solo(p):
        return l2solo.log_tail(p, lines)  # у L2Solo логин и гейм — один процесс и один лог
    out = []
    for line in _tail(log_path(p, part)).splitlines()[-lines:]:
        # Строка лога Mobius и L2J 2.0.6: дата\tуровень\tпоток\tкласс\tсообщение — оставляем время и сообщение.
        cols = line.split("\t")
        if len(cols) >= 5:
            out.append(f"{cols[0][11:19]} {cols[-1]}")
        elif line.strip():
            out.append(line)
    return out


def _proc_info(proc: psutil.Process | None) -> dict:
    if not proc:
        return {}
    try:
        with proc.oneshot():
            return {"pid": proc.pid, "mem_mb": round(proc.memory_info().rss / 2**20), "uptime_s": int(time.time() - proc.create_time())}
    except psutil.Error:
        return {"pid": proc.pid}


def _online(p: dict) -> int | None:
    cached = _online_cache.get(p["id"])
    if cached and time.monotonic() - cached[0] < 5:
        return cached[1]
    try:
        value = int(servers.db_query(p, f"SELECT COUNT(*) FROM characters WHERE online=1 AND {servers.not_phantom_sql(p)}")[0][0])
    except (RuntimeError, IndexError, ValueError, OSError, subprocess.TimeoutExpired):  # таймаут — не OSError и не RuntimeError
        value = None
    _online_cache[p["id"]] = (time.monotonic(), value)
    return value


def _world_online(p: dict) -> dict | None:
    """Онлайн от сервера (game/log/L2HubOnline.json, PhantomOnline, раз в 10 с): общая цифра и из кого она.
    Файл остаётся после остановки сервера, поэтому старше минуты — нет."""
    try:
        data = json.loads((catalog.server_dir(p) / "game" / "log" / "L2HubOnline.json").read_text(encoding="utf-8"))
        if time.time() - data["time"] / 1000 > 60:
            return None
        return {k: int(data[k]) for k in ("total", "live", "hunters", "phantoms")}
    except (OSError, ValueError, KeyError, TypeError):
        return None


START_FACTS = ("geo_regions", "registered", "loaded_s", "heap")
HEAD_SIZE = 8 * 2**20
_start_cache: dict[str, tuple[tuple, float, dict]] = {}


def _head(path: Path, size: int = HEAD_SIZE) -> str:
    try:
        with path.open("rb") as f:
            return f.read(size).decode("utf-8", "replace")
    except OSError:
        return ""


def _rotations(log: Path) -> list[Path]:
    """Текущий файл лога и его перевёрнутые продолжения: java0.log → java1.log… (у старых L2J java0.log.0 → java0.log.1…)."""
    out = [log]
    m = re.fullmatch(r"(.*?)(\d+)(\.log)", log.name) or re.fullmatch(r"(.*\.log\.)(\d+)()", log.name)
    if m:
        for i in range(int(m.group(2)) + 1, 20):
            f = log.with_name(f"{m.group(1)}{i}{m.group(3)}")
            if not f.is_file():
                break
            out.append(f)
    return out


def _start_facts(p: dict) -> dict:
    """Строки старта гейма (геодата, регистрация на логине, время загрузки, память) из начала лога этого запуска.
    Пишутся они один раз, а хвост в 200 КБ при сотнях пешек уезжает за минуту: «Проверить всё» показывало красное
    «в логе нет регистрации» у работающего сервера (отчёт пользователя, 1.0.0). Лог переворачивается на 100 МБ,
    поэтому смотрим и прежние файлы — пока они младше процесса гейма. Не нашли — повтор не чаще раза в 30 с."""
    log = log_path(p, "game")
    proc = servers.part_process(p, "game")
    try:
        born = proc.create_time() if proc else 0.0
    except psutil.Error:
        born = 0.0
    key = (str(log), born)
    cached = _start_cache.get(p["id"])
    now = time.monotonic()
    if cached and cached[0] == key and ("registered" in cached[2] or now - cached[1] < 30):
        return cached[2]
    facts: dict = {}
    for f in _rotations(log) if born else [log]:
        try:
            if f != log and f.stat().st_mtime < born:
                break  # файл прошлого запуска
        except OSError:
            break
        facts = {**_parse_facts(_head(f)), **facts}
        if "registered" in facts:
            break
    _start_cache[p["id"]] = (key, now, facts)
    return facts


def game_facts(p: dict) -> dict:
    facts = _parse_facts(_tail(log_path(p, "game")))
    if any(k not in facts for k in START_FACTS):
        facts = {**_start_facts(p), **facts}
    return facts


def _parse_facts(text: str) -> dict:
    facts = {}
    if m := list(re.finditer(r"(?:GeoEngine|GeoData): Loaded (\d+) regions", text)):
        facts["geo_regions"] = int(m[-1].group(1))
    # Строки у Mobius и L2J 2.0.6 La2offline чуть разные: «Server 1: Bartz» и «Server 1 : Bartz», «loaded» и «Loaded».
    if m := list(re.finditer(r"Registered on login as Server (\d+)\s*:\s*(\S+)", text)):
        facts["registered"] = f"Server {m[-1].group(1)}: {m[-1].group(2)}"
    if m := list(re.finditer(r"Server loaded in (\d+) seconds", text, re.I)):
        facts["loaded_s"] = int(m[-1].group(1))
    if m := list(re.finditer(r"using (\d+) of (\d+) MB total memory", text)):
        facts["heap"] = f"{m[-1].group(1)} / {m[-1].group(2)} МБ"
    elif m := list(re.finditer(r"free memory (\d+) Mb of (\d+) Mb", text)):
        free, total = int(m[-1].group(1)), int(m[-1].group(2))
        facts["heap"] = f"{total - free} / {total} МБ"
    # High Five: проверка схемы таблиц предметов для сделок пешек (PhantomTownSchema) идёт при старте гейма, до регистрации
    # на логине. При отказе сервер сам выключает HunterAugment и HunterTownErrands, а в ini они остаются True.
    if m := list(re.finditer(r"PhantomTownLedger(?:: High Five inventory schema (verified)| disabled, using legacy stores and supplies: ([^\r\n]*))", text)):
        facts["town_ledger"] = "ok" if m[-1].group(1) else (m[-1].group(2).strip() or "причина не записана")
    return facts


def _held_by_other(p: dict, part: str) -> str | None:
    """Какая другая хроника держит тот же порт этой части (логин или гейм), если держит."""
    for q in catalog.load_profiles().values():
        if q["id"] != p["id"] and q["ports"].get(part) == p["ports"][part] and servers.part_process(q, part):
            return q["id"]
    return None


LOOPBACK = {"127.0.0.1", "::1"}
WILDCARD = {"0.0.0.0", "::"}


def _own_addrs(heard: list[tuple[str, int | None]], proc: psutil.Process | None) -> list[str]:
    """Адреса, которые слушает сам процесс части; если PID не совпал (сокет у дочернего процесса) — все слушатели порта."""
    own = sorted({ip for ip, pid in heard if proc and pid == proc.pid})
    return own or sorted({ip for ip, _ in heard})


def _holder(heard: list[tuple[str, int | None]]) -> str:
    """Чей процесс держит порт: «java.exe, PID 1234»."""
    pid = next((pid for _, pid in heard if pid), None)
    try:
        return f"{psutil.Process(pid).name()}, PID {pid}" if pid else "неизвестный процесс"
    except psutil.Error:
        return f"PID {pid}"


def addr_text(addrs: list[str]) -> str:
    """Адреса сокетов по-человечески: 127.0.0.1, «все сети (::)»."""
    return ", ".join(f"все сети ({a})" if a in WILDCARD else a for a in addrs) or "—"


def state(p: dict) -> dict:
    if l2solo.is_l2solo(p):
        return l2solo.state(p)
    ports = p["ports"]
    db_on = servers.db_running(ports["db"])
    # Порт держит чужая база: для окна это занятый порт, а не «база работает» (foreign — кто держит).
    foreign = servers.foreign_db(ports["db"], cached=True) if db_on and not servers.own_db(p) else None
    comps = {"db": {"state": "bad" if foreign else "on" if db_on else "off", "port": ports["db"], "engine": servers.db_engine(p),
                    **({"foreign": servers.db_holder_text(foreign)} if foreign else {})}}
    for part in ("login", "game"):
        proc = servers.part_process(p, part)
        heard = servers.listeners(ports[part])
        other = None
        if proc and heard:
            st = "on"
        elif proc:
            st = "starting"
        elif heard and (other := _held_by_other(p, part)):
            st = "other"  # порты у хроник общие: этот держит другая запущенная хроника
        elif heard:
            st = "bad"  # порт занят чужим процессом
        else:
            st = "off"
        comps[part] = {"state": st, "port": ports[part], **_proc_info(proc), **({"other": other} if other else {})}
        if st == "on":
            comps[part]["listen"] = _own_addrs(heard, proc)
        elif st == "bad":
            comps[part]["holder"] = _holder(heard)
        if part == "game":
            if st == "on":  # В том числе когда окно запустили уже после старта гейма.
                gameexit.started(p["id"], proc.pid, log_path(p, part), proc=proc)
            elif not proc and (alarm := gameexit.check(p["id"], log_path(p, part))):
                comps[part]["crash"] = alarm
    client = servers.part_process(p, "client")
    comps["client"] = {"state": "on" if client else "off", "protocol": p["client"].get("protocol"), **_proc_info(client)}
    if comps["game"]["state"] == "on":
        comps["game"].update(game_facts(p))
        if db_on and not foreign:
            comps["game"]["online"] = _online(p)
        if world := _world_online(p):
            comps["game"]["world"] = world
        if heap := machine.heap_state(p):
            comps["game"]["heapState"] = heap
    if servers.brain_port(p):
        comps["brain"] = brain_state(p)
    return comps


def brain_state(p: dict) -> dict:
    port = servers.brain_port(p)
    proc = servers.part_process(p, "brain")
    info = {}
    if proc:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=0.5) as r:
                info = json.loads(r.read().decode("utf-8"))
        except (OSError, ValueError):
            info = {}
        # На общем порту ответили мозги другой хроники (аудит 2026-11-09): это не наши.
        if info.get("id") not in (None, p["id"]):
            info = {}
    st = "on" if info else ("starting" if proc else "off")
    return {"state": st, "port": port, **_proc_info(proc), **{k: v for k, v in info.items() if k != "ok"}}


def _game_config(p: dict, name: str) -> str:
    f = catalog.server_dir(p) / "game" / "config" / name
    return f.read_text(encoding="utf-8", errors="replace") if f.is_file() else ""


def _config_value(text: str, key: str) -> str | None:
    m = re.search(rf"^\s*{re.escape(key)}\s*=[ \t]*(.*?)\s*$", text, re.MULTILINE)
    return m.group(1) if m else None


def _accepted_protocols(p: dict) -> tuple[str, Callable[[int], bool]] | None:
    """Какие протоколы клиента принимает гейм: список у Mobius (Server.ini), диапазон у старых L2J 2.0 (server.properties)."""
    if servers.config_family(p) == "l2j2":
        text = _game_config(p, servers.config_file(p, "game"))
        lo, hi = _config_value(text, "MinProtocolRevision"), _config_value(text, "MaxProtocolRevision")
        if not (lo and hi and lo.isdigit() and hi.isdigit()):
            return None
        a, b = int(lo), int(hi)
        return f"{a}–{b}", lambda x: a <= x <= b
    m = re.search(r"^\s*AllowedProtocolRevisions\s*=\s*([\d;\s]+)", _game_config(p, "Server.ini"), re.MULTILINE)
    allowed = [int(x) for x in m.group(1).replace(" ", "").split(";") if x] if m else []
    return (";".join(map(str, allowed)), allowed.__contains__) if allowed else None


def _network_check(p: dict, net: dict, st: dict) -> tuple[str, str, str]:
    """«Сеть»: режим из конфигов против адресов, которые логин и гейм слушают на самом деле (сокеты их процессов).
    2026-10-20 гейм Interlude без патча 0001 слушал «::», а проверка по конфигам горела зелёным.
    Пока сервер выключен, сокетов нет — судим по конфигам и так и пишем."""
    if net["mode"] == "friends" and not net["addressOk"]:
        now = ", ".join(f"{c['address']} ({network.label(c['kind'])})" for c in net["candidates"]) or "ни одной сети для друзей"
        return ("bad", f"режим друзей ({net['label']}) на {net['address']}, а у этого ПК сейчас: {now}",
                f"Запусти {net['label']} и подключись к своей сети; адрес сменился — выбери способ заново в разделе «Друзья»")
    live = {part: st[part]["listen"] for part in ("login", "game") if st[part].get("listen")}
    said = {"login": "логин", "game": "гейм"}

    def heard(parts: dict) -> str:
        return "; ".join(f"{said[x]} слушает {addr_text(a)}" for x, a in parts.items())

    if net["mode"] == "other":
        lg, gm = net["listen"]["login"], net["listen"]["game"]  # оба варианта — целыми строками (английский переводчик окна)
        return ("warn", f"настроено вручную: логин — {lg}, гейм — {gm}; по сокетам: {heard(live)}" if live
                else f"настроено вручную: логин — {lg}, гейм — {gm}",
                "Выбери способ в разделе «Друзья»: «Только этот ПК» или как друзья подключаются")
    text = "только этот ПК" if net["mode"] == "local" else f"друзья, {net['label']}: {net['address']}"
    if not live:
        return "ok", f"{text} — по конфигам; сокеты проверятся, когда сервер запущен", ""
    if net["mode"] == "local":
        wrong = {x: a for x, a in live.items() if set(a) - LOOPBACK}
    else:
        wrong = {x: a for x, a in live.items() if not set(a) & (WILDCARD | {net["address"]})}
    if not wrong:
        return "ok", f"{text} · {heard(live)}", ""
    if servers.config_family(p) == "l2j2":
        fix = "Сверь адреса в loginserver.properties и server.properties сборки."
    elif "game" in wrong and not (paths.PATCHES / catalog.base_id(p) / "0001-gameserver-bind-hostname.patch").exists():
        fix = f"В patches/{catalog.base_id(p)} нет 0001-gameserver-bind-hostname: без него Mobius слушает гейм на всех сетях, что бы ни стояло в GameserverHostname."
    else:
        fix = "Режим меняли при работающем сервере? Перезапусти логин и гейм."
    if net["mode"] == "local":
        return "warn", f"режим «только этот ПК», а {heard(wrong)}", "Сервер открыт локальной сети и VPN-сетям. " + fix
    return "bad", f"друзья не подключатся: {heard(wrong)}", fix


SELFTEST = "L2HubSelfTest.json"
# Проверка-календарь событий Mobius (Interlude, 0.4.25): detail — что идёт и до когда. Имя — на языке мира: в английском
# мире сервер пишет его через tr() (патч 0099-l2hub-language) — «Seasonal events».
SEASONAL = ("Сезонные события", "Seasonal events")


def selftest(p: dict) -> dict | None:
    """Самопроверка модов L2Hub (game/log/L2HubSelfTest.json, скрипт custom/L2HubSelfTest): None — у сборки её нет;
    checks None — сервер работает, но свежего отчёта ещё нет (пишется через минуту после старта гейма). Отчёт старше
    запущенного гейма не берём: он от прошлого запуска."""
    path = catalog.server_dir(p) / "game" / "log" / SELFTEST
    if not path.is_file():
        return None
    game = servers.part_process(p, "game")
    try:
        fresh = not game or path.stat().st_mtime >= game.create_time()
        report = json.loads(path.read_text(encoding="utf-8")) if fresh else None
    except (OSError, ValueError, psutil.Error):
        report = None
    out = {"path": str(path), "running": bool(game), "time": None, "checks": None, "bad": [], "okCount": 0, "seasonal": None}
    if report:
        checks = report.get("checks") or []
        out.update(time=report.get("time"), checks=checks, bad=[c for c in checks if not c.get("ok")],
                   okCount=sum(1 for c in checks if c.get("ok")),
                   seasonal=next((c.get("detail") for c in checks if c.get("name") in SEASONAL), None))
    elif not game:
        return None
    return out


def mods_check(st_report: dict) -> tuple:
    """Строка «Моды L2Hub» в проверках по отчёту selftest(): (status, title, detail, hint, parts). parts — тот же detail
    кусками для окна, каждый своим узлом: имя и пояснение проверки переводятся по отдельности, а склейку «имя —
    пояснение; …» (в пояснениях свои тире) английский переводчик окна не разберёт."""
    bad = st_report["bad"]
    ok_n, all_n = st_report["okCount"], len(st_report["checks"])
    head = f"{ok_n} из {all_n} в порядке" if st_report["running"] else f"{ok_n} из {all_n} в порядке (в прошлом запуске, {st_report['time']})"
    parts = [head + ":", *[x for i, c in enumerate(bad[:2]) for x in (("; " if i else " "), c["name"], " — ", c["detail"])]] if bad else None
    return ("warn" if bad else "ok", "Моды L2Hub", "".join(parts) if parts else head,
            f"Подробности — {st_report['path']}" if bad else "", parts)


def _db_port_checks(p: dict, port: int, engine: str) -> list[tuple[str, str, str, str]]:
    """Строки «Проверить всё» о работающей базе: (status, title, detail, hint)."""
    # Адреса — из таблицы сокетов, а не из конфигов. База и MariaDB, и MySQL La2offline запускается с bind-address=127.0.0.1.
    addrs = sorted({ip for ip, _ in servers.listeners(port)})
    exposed = [a for a in addrs if a not in LOOPBACK]
    # Сборки со своей базой (La2offline) держат её сами; остальным нужна наша MariaDB. Чужая база на её порту — запуск
    # откажет (servers.start_db → require_our_db), и проверка говорит то же по тому же разбору (servers.foreign_db).
    h = None if servers.own_db(p) else servers.foreign_db(port)
    if h and h["name"]:
        engine = h["name"]
    out = [("warn" if exposed or h else "ok", f"Порт базы {port}", f"слушает {addr_text(addrs)} · {engine}",
            "База открыта не только этому ПК: проверь bind-address у базы" if exposed else "Порт занят, но не базой L2Hub" if h else "")]
    if h:
        out.append(("bad", f"Чья база на порту {port}", servers.db_holder_text(h),
                    f"L2Hub не запускает свою MariaDB, пока порт {port} занят, и сервер на чужой базе не запустит. Останови ту базу "
                    "или службу (MySQL, XAMPP, OpenServer и т. п.) или освободи порт, затем запусти сервер из L2Hub. Если мир уже "
                    "работал на той базе, сначала сделай бэкап (вкладка «Бэкапы» → «Сделать бэкап»), потом останови ту базу и откати этот бэкап"))
    return out


def town_ledger_check(p: dict, facts: dict) -> tuple[str, str, str, str] | None:
    """«Сделки пешек в городе» (High Five): вердикт проверки схемы из лога гейма. При отказе сервер выключает аугментацию
    и походы к торговцам только у себя в памяти, а окно по ini показывает их включёнными (ревью 2026-12-19).
    Строка пишется один раз в начале лога, хвост её теряет — тогда берём начало этого запуска. Нет строки — проверки нет."""
    ledger = facts.get("town_ledger") or _start_facts(p).get("town_ledger")
    if not ledger:
        return None
    if ledger == "ok":
        return "ok", "Сделки пешек в городе", "схема таблиц предметов проверена при старте", ""
    return ("warn", "Сделки пешек в городе", f"выключены при старте: {ledger}",
            "В этом запуске не работают «Аугментация у кузнеца» и «Походы к торговцам и в кузницу», даже если они включены "
            "в настройках, а лавки пешек идут по-старому. Подробности — в java0.log гейма")


def companion_ids_check(p: dict) -> tuple[str, str, str, str] | None:
    """Номера напарников из файла личной пачки против базы (docs/PHANTOMS.md, 4.144). Пропавшие и доставшиеся другому
    фантому сервер забывает сам при старте; номер у персонажа игрока он не трогает, и напарник не призывается.
    Пропавшие номера копий (ключ с числом: healer.2) не в счёт: их хозяина в этой базе может не быть."""
    try:
        text = (catalog.server_dir(p) / "game" / "data" / "L2HubPersonalCompanions.properties").read_text(encoding="utf-8")
    except (OSError, ValueError):
        return None
    ids = dict(re.findall(r"^([\w.-]+)\.id=(\d+)\s*$", text, re.M))
    if not ids:
        return None
    rows = {i: (name, account) for i, name, account in servers.db_query(
        p, f"SELECT charId, char_name, account_name FROM characters WHERE charId IN ({','.join(ids.values())})")}
    taken = [f"{key} — {rows[i][0]}" for key, i in ids.items() if i in rows and rows[i][1].lower() != servers.phantom_account(p).lower()]
    if taken:
        return ("warn", "Номера напарников", f"заняты персонажами игроков: {', '.join(taken)}",
                "Эти напарники не призываются. Останови сервер и убери их строки .id из game\\data\\L2HubPersonalCompanions.properties")
    names = dict(re.findall(r"^([\w.-]+)\.name=(\w+)\s*$", text, re.M))
    lost = [key for key, i in ids.items() if i not in rows or rows[i][0].lower() != names.get(key, "").lower()]
    if own := [key for key in lost if not re.search(r"\.\d+$", key)]:
        return "na", "Номера напарников", f"от другой базы: {', '.join(own)}", "Сервер разберётся сам при следующем старте"
    return "ok", "Номера напарников", f"персонажи на месте: {len(ids) - len(lost)}", ""


def diagnostics(p: dict) -> list[dict]:
    """Список проверок: ok — порядок, warn — стоит глянуть, bad — сломано, na — неприменимо сейчас."""
    if l2solo.is_l2solo(p):
        return l2solo.diagnostics(p, {"items": backups.list_backups(p), "last": backups.last_log(p)})
    st = state(p)
    checks = []

    def add(status, title, detail="", hint="", parts=None, report=None):  # report — что писать вместо detail в отчёт (report.py): без ников
        checks.append({"status": status, "title": title, "detail": detail, "hint": hint, **({"parts": parts} if parts else {}),
                       **({"report": report} if report else {})})

    memory = machine.memory_status()
    add("ok", "Доступная оперативная память", f"{memory['ramAvailableGB']} ГБ из {memory['ramGB']} ГБ")
    if memory["commitAvailableGB"] is not None:
        add("ok", "Запас памяти Windows с учётом файла подкачки",
            f"{memory['commitAvailableGB']} ГБ из {memory['commitLimitGB']} ГБ")
    else:
        add("na", "Запас памяти Windows с учётом файла подкачки", "Windows не сообщила лимит выделения памяти")
    if crash := gameexit.check(p["id"], log_path(p, "game"), history=True):
        reason = crash["reason"] or "Причина сбоя неизвестна"
        add("warn" if st["game"].get("crash") else "na", "Последняя неожиданная остановка гейм-сервера",
            f"Обнаружено {crash['at']} · PID {crash['pid']} · {reason}")

    names = {"db": "базы", "login": "логина", "game": "гейма"}
    net = network.state(p)
    for part in ("db", "login", "game"):
        c = st[part]
        port = c["port"]
        if part == "db" and c["state"] in ("on", "bad"):  # bad — порт у чужой базы, её называет та же проверка
            for check in _db_port_checks(p, port, c["engine"]):
                add(*check)
        elif c["state"] == "on":
            add("ok", f"Порт {names[part]} {port}", f"слушает {addr_text(c['listen'])} · PID {c.get('pid', '—')}")
        elif c["state"] == "other":
            other = next((x["name"] for x in catalog.load_catalog() if x["id"] == c["other"]), c["other"])
            add("na", f"Порт {names[part]} {port}", f"сейчас его держит {other}", "Порты у хроник общие: останови ту, чтобы запустить эту")
        elif c["state"] == "bad":
            add("bad", f"Порт {names[part]} {port}", f"занят чужим процессом: {c.get('holder', '—')}", "Закрой программу, которая заняла порт, или останови её в диспетчере задач")
        elif c["state"] == "starting":
            add("warn", f"Порт {names[part]} {port}", "процесс запущен, порт ещё не открыт")
        else:
            add("na", f"Порт {names[part]} {port}", "сервер выключен")

    facts = game_facts(p)
    if st["game"]["state"] == "on":
        server_cfg = f"game/config/{servers.config_file(p, 'game')}" if servers.config_family(p) == "l2j2" else "game/config/Server.ini"
        add("ok" if facts.get("registered") else "bad", "Гейм зарегистрирован на логине", facts.get("registered", "в логе нет регистрации"),
            "" if facts.get("registered") else f"Проверь LoginHost и LoginPort в {server_cfg}")

    geo = facts.get("geo_regions")
    geo_files = len(list(servers.geodata_dir(p).glob("*.l2j")))
    if servers.config_family(p) == "l2j2" and _config_value(_game_config(p, servers.config_file(p, "general")), "GeoData") == "0":
        add("na", "Геодата", "выключена (GeoData = 0 в General.properties), как в оригинале сборки: мобы ходят сквозь стены")
    elif geo:
        add("ok", "Геодата", f"загружено регионов: {geo}" if st["game"]["state"] == "on" else f"в прошлом запуске загружено регионов: {geo}")
    else:
        add("warn" if geo_files == 0 else "na", "Геодата", f"файлов .l2j: {geo_files}",
            "Без геодаты мобы ходят сквозь стены — скачать или построить: «Обзор» → «Геодата»" if geo_files == 0 else "")

    proto = p["client"].get("protocol")
    accepted = _accepted_protocols(p)
    if proto and accepted:
        ok = accepted[1](proto)
        add("ok" if ok else "bad", "Протокол клиента", f"{p['client'].get('system', '')} · протокол {proto}; сервер принимает {accepted[0]}",
            "" if ok else "Нужна система клиента с протоколом из списка сервера")

    if xml := msxml.diagnostic(p):
        checks.append(xml)

    l2ini_path = catalog.client_ini(p)
    title = f"Адрес сервера в {l2ini_path.name} клиента"  # у клиентов 4game — открытый L2Hub.ini (clientsys)
    if l2ini_path.exists():
        try:
            addr = l2ini.server_addr(l2ini_path)
            local = addr is not None and (addr.lower() in servers.LOOPBACK_HOSTS or addr.startswith("127."))
            add("ok" if local else "warn", title, f"ServerAddr={addr}",
                "" if local else "Клиент стучится не на этот ПК: при «Играть» лаунчер сам поставит 127.0.0.1, "
                f"исходный файл сохранит в data\\backups\\client\\{p['id']}" if not clientsys.is_4game(p)
                else "Клиент будет стучаться не на этот ПК")
        except ValueError as e:
            add("warn", title, f"не прочитать: {e}")
    else:
        four = clientsys.is_4game(p)
        add("bad", "Клиент", f"нет {l2ini_path}" if p["client"].get("path") else "папка клиента не указана",
            "Укажи папку клиента заново — L2Hub.ini лаунчер сделает сам («Клиент и сеть» → «Указать другую папку клиента»)" if four and p["client"].get("path")
            else "Укажи папку клиента: на главной — «указать папку» рядом с «клиент не указан»")

    status, detail, hint = _network_check(p, net, st)
    add(status, "Сеть", detail, hint)

    if st["game"]["state"] == "on" and (check := town_ledger_check(p, facts)):
        add(*check)

    err = log_path(p, "game", "error")
    if err.exists() and err.stat().st_size > 0:
        add("warn", "Ошибки в логе гейма", f"{err.name}: {err.stat().st_size} байт", "Папка логов — на вкладке «Журнал»")
    else:
        add("ok", "Ошибки в логе гейма", f"{err.name} пустой")

    if hm := modes.hunters_max(p):
        m = hm["machine"]
        add("warn" if m["warnings"] else "ok", "Хватит ли машины", f"пешек {hm['count']} из {hm['top']}, рекомендуем до {m['recommended']} · ОЗУ {m['ramGb']} ГБ, {m['threads']} потоков, куча {m['heapGb']} ГБ, на диске свободно {m['freeGb']} ГБ",
            " ".join(m["warnings"]))
    if st["game"]["state"] == "on" and (heap := machine.heap_state(p)):
        add("warn" if heap["level"] != "ok" else "ok", "Память сервера", f"после сборки {heap['afterGcMb']} из {heap['maxMb']} МБ, работает {heap['uptimeH']} ч", heap["text"])

    # Самопроверка модов L2Hub (скрипт custom/L2HubSelfTest, Interlude): сервер пишет её через минуту после старта.
    st_report = selftest(p)
    if st_report and st_report["checks"] is not None:
        add(*mods_check(st_report))
    elif st_report:
        add("na", "Моды L2Hub", "самопроверка через минуту после старта сервера")

    if "brain" in st:
        b = st["brain"]
        if modes.brains_enabled(p) is False and b["state"] != "on":
            add("na", "Мозги фейков", "выключены в настройках — пешки, напарники и фейки отвечают заготовками")
        elif b["state"] == "on" and not b.get("key"):
            add("warn", "Мозги фейков", "сервис работает, но нет ключа API — фейки отвечают заготовками",
                "Положи ключ DeepSeek одной строкой в data\\brain\\deepseek.key — подхватится сразу, без перезапуска")
        elif b["state"] == "on":
            # Предупреждение — только когда модель отвалилась (llmOk = False до следующего удачного запроса); кривой ответ
            # стратега (bad) и свой лимит — не сбой модели. Сервис мозгов до 0.4.265 llmOk не знает: по lastError, как раньше.
            down = b.get("llmOk") is False or ("llmOk" not in b and bool(b.get("lastError")))
            detail = f"{b.get('model')} · характеров {b.get('personas', 0)} · ответов {b.get('replies', 0)}"
            if b.get("lastError"):  # каждый вариант — целой строкой: «{0}: {1}» английский переводчик окна не возьмёт
                detail += f" · последняя ошибка: {b['lastError']}" if down else f" · был сбой модели: {b['lastError']}"
            if b.get("bad"):
                detail += f" · неудачных ответов {b['bad']}"
            add("warn" if down else "ok", "Мозги фейков", detail, "Журнал — data\\brain\\" + p["id"] + ".log" if down or b.get("bad") else "")
        elif st["game"]["state"] == "on":
            add("warn", "Мозги фейков", "сервис не запущен — фейки отвечают заготовками", f"Смотри {servers.brain_stderr(p)}")
        else:
            add("na", "Мозги фейков", "сервер выключен")

    # На чужой базе (state bad, строка «Чья база на порту» выше) права GM не наши: не спрашиваем.
    if st["db"]["state"] == "on":
        try:
            gms = servers.db_query(p, "SELECT char_name, accesslevel FROM characters WHERE accesslevel > 0 ORDER BY accesslevel DESC")
            add("ok", "Права GM", ", ".join(f"{n} ({lvl})" for n, lvl in gms) or "GM нет",
                report=f"персонажей с правами: {len(gms)}" if gms else None)
            if companions := companion_ids_check(p):
                add(*companions)
        except RuntimeError as e:
            add("bad", "База персонажей", str(e))
        except subprocess.TimeoutExpired:
            add("bad", "База персонажей", "база не ответила за 10 секунд")

    saved = backups.list_backups(p)
    last = backups.last_log(p)
    where = f"data\\backups\\db\\{p['id']}\\{backups.LOG}"
    if "ОШИБКА" in last:
        add("warn", "Бэкапы базы", last, f"Журнал — {where}")
    elif saved:
        b = saved[0]
        add("ok", "Бэкапы базы", f"всего {len(saved)}, последний — {b['when']} ({b['labelText']})")
    else:
        add("warn", "Бэкапы базы", "ни одного", "Сделай бэкап на вкладке «Бэкапы» или просто запусти сервер — бэкап снимется сам")
    return checks
