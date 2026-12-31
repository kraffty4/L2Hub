# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Процессы хроники: база (наша MariaDB или своя база сборки-комбайна), логин, гейм и клиент.

Логин и гейм запускаются со своей скрытой консолью: так им можно адресно послать Ctrl+C,
и гейм через shutdown-хук сохранит игроков и мир. PID пишутся в data/run/<id>.json —
тот же формат, что у scripts/server_start.ps1.
"""

import ctypes
import json
import logging
import os
import re
import shutil
import socket
import subprocess
import sys
import time
from contextlib import nullcontext
from datetime import datetime
from pathlib import Path

import psutil

from . import catalog, clientsys, gameexit, gmshop, h5client, l2ini, l2solo, paths

JARS = {"login": "LoginServer.jar", "game": "GameServer.jar"}
STOP_TIMEOUT = {"game": 120, "login": 30}
# Сколько секунд без изменений лога ждать порт и когда показать счётчик долгого запуска.
START_IDLE = {"game": 180, "login": 180, "db": 60}
START_SLOW = {"game": 90, "login": 15, "db": 15}
# Mobius пишет эту строку прямо перед открытием порта. Порт не открылся за GAME_PORT_GRACE с — значит, уже не откроется:
# ошибка привязки уходит в stderr, а мир живёт дальше и пишет в лог, так что тишины в логе не дождаться.
GAME_LOADED = b"Server loaded in"
GAME_PORT_GRACE = 20
PORT_FREE_TIMEOUT = 60

# Сборки-комбайны (своя база и своя Java внутри, например La2offline) — профиль с "type": "bundle" и видом
# "bundle": "<вид>" из bundles.json. Работаем с копией сервера в servers/<id>/server и поднимаем части напрямую,
# без лаунчера сборки; как именно — описание вида: exe базы и частей, батники с аргументами Java, папка данных базы.
# Прежний профиль Gracia Final автора — "type": "la2offline" — читается как вид la2offline. Разбор — docs/LA2OFFLINE.md.
LEGACY_BUNDLE_TYPES = {"la2offline"}


def bundle_kinds() -> dict:
    return json.loads((paths.PACKAGE / "bundles.json").read_text(encoding="utf-8"))["kinds"]


def bundle(p: dict) -> dict | None:
    """Описание сборки-комбайна профиля из bundles.json; None — наш сервер (Mobius, L2Solo)."""
    kind = p.get("bundle") if p.get("type") == "bundle" else p.get("type") if p.get("type") in LEGACY_BUNDLE_TYPES else None
    if not kind:
        return None
    kinds = bundle_kinds()
    if kind not in kinds:
        raise RuntimeError(f"Вид сборки {kind!r} из профиля {p.get('id')} не описан в bundles.json")
    return kinds[kind]


def own_db(p: dict) -> bool:
    """Своя база внутри сборки (комбайн, runtime own); у видов на нашей Java (runtime ours) база — наша MariaDB."""
    b = bundle(p)
    return bool(b) and b.get("runtime", "own") == "own"


L2J2_FILES = {"login": "loginserver.properties", "game": "server.properties", "general": "General.properties"}


def config_file(p: dict, which: str) -> str:
    """Имя конфига у семейства l2j2: из описания вида (files: login, game, general), иначе — как у La2offline."""
    b = bundle(p) or {}
    return (b.get("files") or {}).get(which) or L2J2_FILES[which]


def config_family(p: dict) -> str:
    """Семейство конфигов сервера: mobius — *.ini Mobius, l2j2 — *.properties старых L2J 2.0."""
    b = bundle(p)
    return b["config"] if b else "mobius"


def geodata_dir(p: dict) -> Path:
    """Папка геодаты гейма: у вида со своим ключом (bundles.json, geodata: файл, ключ, умолчание) — из конфига сборки
    (относительный путь — от папки game), иначе game/data/geodata, как у Mobius. У L2Solo — data/Geodata."""
    if l2solo.is_l2solo(p):
        return catalog.server_dir(p) / "data" / "Geodata"
    b = bundle(p) or {}
    if spec := b.get("geodata"):
        f = catalog.server_dir(p) / spec[0]
        m = re.search(rf"^\s*{re.escape(spec[1])}\s*=[ \t]*(.*?)\s*$", f.read_text(encoding="utf-8", errors="replace"), re.MULTILINE) if f.is_file() else None
        value = Path((m[1] if m and m[1] else spec[2]))
        return value if value.is_absolute() else catalog.server_dir(p) / "game" / value
    # Геодата у миров одной хроники общая (worlds.py): наборы, замок и смена — всегда в папке сборки.
    return catalog.server_dir(catalog.base_profile(p)) / "game" / "data" / "geodata"


def part_exe(p: dict, part: str) -> Path:
    """Чем запущен логин или гейм: наша JDK (Mobius и виды на нашей Java), своя Java сборки-комбайна."""
    if own_db(p):
        return catalog.server_dir(p) / bundle(p)["parts"][part]["exe"]
    return paths.JAVA


def log_file(p: dict, part: str, kind: str = "java") -> Path:
    """Текущий лог части: java — основной, error — ошибки. У старых L2J логи с ротацией (у La2offline текущий — *.log.0)."""
    b = bundle(p)
    name = f"{kind}0.log" + (b.get("logSuffix", "") if b else "")
    return catalog.server_dir(p) / part / "log" / name


# ---------- Общее ----------

def listeners(port: int) -> list[tuple[str, int | None]]:
    """Кто слушает TCP-порт: [(адрес, PID)] из таблицы соединений Windows (0,8 мс, PID видны без админа).
    Не стучимся connect-ом: L2Solo пишет каждую пробу в лог как ECONNRESET, а сервер, привязанный
    к адресу Radmin, на 127.0.0.1 не ответил бы вовсе. "::" — сокет IPv6 на все сети (Java на Windows
    слушает так и IPv4)."""
    return [(c.laddr.ip, c.pid) for c in psutil.net_connections("tcp")
            if c.status == psutil.CONN_LISTEN and c.laddr.port == port]


def port_open(port: int) -> bool:
    return bool(listeners(port))


def wait_port(port: int, timeout: float, closed: bool = False, alive=None) -> bool:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if port_open(port) != closed:
            return True
        if alive is not None and not alive():
            return False
        time.sleep(0.5)
    return False


class PortLost(RuntimeError):
    """Гейм загрузил мир, а порт не открыл: войти на такой сервер нельзя, сам он порт уже не займёт."""


def port_borrower(port: int) -> str | None:
    """Чьё исходящее соединение заняло наш порт: «имя.exe (PID)». Windows сама раздаёт таким соединениям порты из
    динамического диапазона, а он бывает сдвинут (1024–15000 вместо 49152–65535) и накрывает порты сервера.
    TIME_WAIT и записи без процесса не мешают: они остаются от прежних игроков после перезапуска."""
    for c in psutil.net_connections("tcp"):
        if c.laddr and c.laddr.port == port and c.pid and c.status not in (psutil.CONN_LISTEN, psutil.CONN_TIME_WAIT):
            try:
                return f"{psutil.Process(c.pid).name()} ({c.pid})"
            except psutil.Error:
                continue
    return None


def _stop_if_cancelled(cancelled) -> None:
    if cancelled and cancelled():
        raise RuntimeError("Запуск остановлен.")


def _wait_port_free(port: int, note=None, cancelled=None) -> None:
    deadline = time.monotonic() + PORT_FREE_TIMEOUT
    while who := port_borrower(port):
        _stop_if_cancelled(cancelled)
        if time.monotonic() >= deadline:
            raise RuntimeError(f"Порт {port} занят: его держит {who}. Закрой эту программу и запусти сервер снова.")
        if note:
            note(f"· порт {port} занят программой {who}, жду")
        time.sleep(0.5)


def _game_loaded(log: Path) -> bool:
    try:
        return GAME_LOADED in log.read_bytes()
    except OSError:
        return False  # лог ещё не создан или временно недоступен


def _start_log_stamp(log: Path) -> dict:
    """У Java известен текущий файл, у базы имя *.err зависит от имени ПК. Ротация тоже считается."""
    stamp = {}
    try:
        files = log.parent.glob(log.name) if log.name == "*.err" else (log,)
        for f in files:
            s = f.stat()
            stamp[f] = (s.st_size, s.st_mtime_ns, s.st_ino)
    except OSError:
        return {}  # лог ещё не создан или временно недоступен
    return stamp


def _wait_start(part: str, port: int, log: Path, alive, note=None) -> None:
    """На медленном диске запуск может идти несколько минут. Ограничиваем только паузу в логе."""
    started = last_change = time.monotonic()
    stamp = _start_log_stamp(log)
    loaded = None
    while True:
        if not alive():
            raise RuntimeError(f"{part}: процесс завершился до открытия порта {port}. Смотри {log}")
        if port_open(port):
            return
        current = _start_log_stamp(log)
        now = time.monotonic()
        if current and current != stamp:
            stamp, last_change = current, now
            # Только после перемены в логе: до неё там строка прошлого запуска.
            if part == "game" and loaded is None and _game_loaded(log):
                loaded = now
        if loaded is not None and now - loaded >= GAME_PORT_GRACE:
            raise PortLost(f"{part}: мир загрузился, но порт {port} не открылся: его успело занять другое соединение. Запусти сервер ещё раз.")
        idle = int(now - last_change)
        if idle >= START_IDLE[part]:
            raise RuntimeError(f"{part}: порт {port} не открыт, в логе нет изменений {idle} с. Смотри {log}")
        elapsed = int(now - started)
        if note and elapsed >= START_SLOW[part]:
            note(f"· дольше обычного, {elapsed} с")
        time.sleep(0.5)


def _hidden_console(args: list, cwd: Path, *, env: dict | None = None) -> subprocess.Popen:
    # Флаг «игнорировать Ctrl+C» наследуется детьми даже с новой консолью. Если его выставил тот,
    # кто запустил лаунчер (так бывает в консолях агентов), JVM молча глотает Ctrl+C от ctrlc.py
    # и не сохраняет мир при остановке. Сбрасываем флаг у себя — дети получат обычную обработку.
    ctypes.windll.kernel32.SetConsoleCtrlHandler(None, False)
    si = subprocess.STARTUPINFO()
    si.dwFlags |= subprocess.STARTF_USESHOWWINDOW
    si.wShowWindow = 0  # SW_HIDE
    return subprocess.Popen(
        [str(a) for a in args], cwd=str(cwd), startupinfo=si, env=env,
        creationflags=subprocess.CREATE_NEW_CONSOLE,
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )


def _no_window(args: list, timeout: float = 30) -> subprocess.CompletedProcess:
    return subprocess.run(
        [str(a) for a in args], capture_output=True, text=True, encoding="utf-8", errors="replace",
        timeout=timeout, creationflags=subprocess.CREATE_NO_WINDOW,
    )


# ---------- PID ----------

def _run_file(chronicle_id: str) -> Path:
    return paths.RUN_DIR / f"{chronicle_id}.json"


def read_pids(chronicle_id: str) -> dict:
    f = _run_file(chronicle_id)
    if not f.exists():
        return {}
    try:
        return json.loads(f.read_text(encoding="utf-8-sig"))
    except (json.JSONDecodeError, OSError):
        return {}


def _write_pids(chronicle_id: str, pids: dict) -> None:
    paths.RUN_DIR.mkdir(parents=True, exist_ok=True)
    pids = {k: v for k, v in pids.items() if v}
    f = _run_file(chronicle_id)
    text = json.dumps(pids, indent=2) if pids else ""
    # Файл в этот же миг может читать другой процесс лаунчера (окно, cli, мозги): Windows тогда не даёт ни удалить его, ни
    # переписать (WinError 32). Ждём недолго; пустой список процессов, который так и не удалось убрать, пишем как «{}» — читается
    # так же, как отсутствие файла. Остановка сервера из-за этого файла падать не должна.
    for attempt in range(8):
        try:
            if text:
                f.write_text(text, encoding="utf-8")
            else:
                f.unlink(missing_ok=True)
            return
        except PermissionError:
            time.sleep(0.05 * (attempt + 1))
    try:
        f.write_text(text or "{}", encoding="utf-8")
    except OSError as e:
        print(f"Файл запуска {f.name} занят другим процессом, не обновлён: {e}")


def process(pid, expected_exe: Path | None = None) -> psutil.Process | None:
    """Живой процесс с этим PID, если он действительно наш (exe совпадает с ожидаемым)."""
    if not pid:
        return None
    try:
        p = psutil.Process(int(pid))
        if not p.is_running() or p.status() == psutil.STATUS_ZOMBIE:
            return None
        if expected_exe is not None and Path(p.exe()).resolve() != expected_exe.resolve():
            return None
        return p
    except (psutil.Error, ValueError, OSError):
        return None


def part_process(p: dict, part: str) -> psutil.Process | None:
    if l2solo.is_l2solo(p) and part in JARS:
        return l2solo.server_process(p)  # логин и гейм L2Solo — один процесс Node.js
    if part == "brain":
        proc = process(read_pids(p["id"]).get(part))
        try:
            cmd = proc.cmdline() if proc else []
        except psutil.Error:
            return None
        # Из исходников — python -m l2hub.brain, в собранном виде — l2hub-cli.exe brain (start_brain).
        return proc if brain_cmd_id(cmd) is not None else None
    expected = part_exe(p, part) if part in JARS else catalog.client_exe(p)
    pid = read_pids(p["id"]).get(part)
    proc = process(pid, expected)
    if proc is None and part == "client" and h5client.is_h5(p):
        proc = process(pid, h5client.copy_exe(expected))
        if proc is None and expected.parent.name.lower() == "system_ru":
            proc = process(pid, expected.parent.parent / "system" / expected.name)
    return proc


# ---------- База ----------

def db_running(port: int = 3306) -> bool:
    return port_open(port)


def our_db_running() -> bool:
    """Порт 3306 слушает наша MariaDB с нашей папкой данных, а не чужая база (foreign_db). Зовёт опрос окна и трея."""
    return db_running() and foreign_db(cached=True) is None


def db_silent(port: int = 3306, timeout: float = 3) -> bool:
    """Порт принимает соединение, но это не база: MySQL и MariaDB первыми шлют пакет приветствия (или отказ), а программа,
    которая молчит, держала бы mariadb-dump до его таймаута в 10 минут. Не соединиться вовсе — False: ошибку назовёт клиент."""
    try:
        s = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    except OSError:
        return False
    deadline = time.monotonic() + timeout
    data = b""
    with s:
        try:
            while len(data) < 5:  # 3 байта длины, номер пакета, вид: 10 — приветствие, 255 — отказ
                s.settimeout(max(0.05, deadline - time.monotonic()))
                part = s.recv(5 - len(data))
                if not part:
                    return False
                data += part
        except TimeoutError:
            return True
        except OSError:
            return False
    return data[4] not in (0x0A, 0xFF)


def db_ready(p: dict) -> bool:
    """База профиля работает и её можно спрашивать: своя у сборки или наша MariaDB. На чужой базе — False: для чтения
    в окне это то же, что выключенная (запись и запуск отказывают с объяснением — require_our_db)."""
    port = p["ports"]["db"]
    return db_running(port) and (own_db(p) or foreign_db(port, cached=True) is None)


def _identity(pid: int) -> tuple[str | None, str | None]:
    """Имя и путь exe процесса; None — Windows не дала (служба другого пользователя, нет прав) или процесса уже нет."""
    try:
        proc = psutil.Process(int(pid))
    except (psutil.Error, ValueError):
        return None, None
    out = []
    for get in (proc.name, proc.exe):
        try:
            out.append(get() or None)
        except (psutil.Error, OSError):
            out.append(None)
    return out[0], out[1]


def _our_data_dir(pid: int) -> tuple[bool | None, str | None]:
    """MariaDB запущена из нашей runtime\\mariadb — а папка данных наша? По командной строке: свою базу запускаем с
    --defaults-file=<data\\mariadb\\my.ini> (start_db, scripts\\db_start.ps1), явный --datadir важнее. (True, None) — наша;
    (False, папка) — другая; (None, None) — по командной строке не понять."""
    try:
        args = psutil.Process(int(pid)).cmdline()[1:]
    except (psutil.Error, ValueError, OSError):
        return None, None
    opts = {key.replace("_", "-"): value for key, sep, value in (a.partition("=") for a in args) if sep}
    if folder := opts.get("--datadir"):
        return (True, None) if _norm_dir(folder) == _norm_dir(str(paths.DB_DIR)) else (False, folder)
    if (ini := opts.get("--defaults-file")) and _norm_dir(ini) == _norm_dir(str(paths.DB_DIR / "my.ini")):
        return True, None
    return None, None


def db_holders(port: int = 3306) -> list[dict]:
    """Кто слушает порт базы — для отчёта и, через foreign_db, для запуска и «Проверить всё». По процессу: pid, адреса,
    имя и путь exe (None — не узнать), ours — наша MariaDB из runtime\\mariadb с нашей папкой данных (True), чужой процесс
    или другая папка данных (False, datadir — какая) или не проверить (None: Windows не назвала PID, не дала путь,
    по командной строке папку данных не понять). Пустой список — порт свободен."""
    exe = paths.MARIA_BIN / "mariadbd.exe"
    addrs: dict[int | None, set[str]] = {}
    for ip, pid in listeners(port):
        addrs.setdefault(pid, set()).add(ip)
    out = []
    for pid in sorted(addrs, key=lambda x: (x is None, x or 0)):
        item = {"pid": pid, "addrs": sorted(addrs[pid]), "name": None, "exe": None, "ours": None}
        same_exe = False
        if pid and process(pid, exe):
            item.update(name=exe.name, exe=str(exe))
            same_exe = True
        elif pid:
            name, path = _identity(pid)
            item.update(name=name, exe=path)
            if path:
                same_exe = _norm_dir(path) == _norm_dir(str(exe))
                item["ours"] = None if same_exe else False
            elif name and name.lower() != exe.name:
                item["ours"] = False  # путь не дали, но это вовсе не mariadbd.exe
        if same_exe:
            # Той же программой можно поднять и другую базу: чья она, решает папка данных, а не путь к exe.
            item["ours"], datadir = _our_data_dir(pid)
            if datadir:
                item["datadir"] = datadir
        out.append(item)
    return out


def _norm_dir(path: str) -> str:
    """Путь для сравнения: регистр, «/» и «\\», хвостовой разделитель, ссылки-junction."""
    return os.path.normcase(os.path.realpath(os.path.normpath(path.strip())))


def _db_datadir(timeout: float = 6) -> str | None:
    """Папка данных базы, которая отвечает на 127.0.0.1:3306, — спрашиваем нашим клиентом под нашим root (data\\client.cnf).
    None — не ответила: другой пароль, не MariaDB или MySQL, молчит. Таймаут короткий, чтобы запуск не висел."""
    client = paths.MARIA_BIN / "mariadb.exe"
    if not client.is_file() or not paths.CLIENT_CNF.is_file():
        return None
    try:
        # -r: без него клиент в режиме -B удваивает «\» в ответе (<рабочая папка>\\…).
        r = subprocess.run([str(client), f"--defaults-extra-file={paths.CLIENT_CNF}", "--connect-timeout=3", "-N", "-B", "-r",
                            "-e", "SELECT @@datadir"], capture_output=True, timeout=timeout, creationflags=subprocess.CREATE_NO_WINDOW)
    except (OSError, subprocess.SubprocessError):
        return None
    out = r.stdout.decode("utf-8", "replace").strip()
    return out if r.returncode == 0 and out else None


ASK_TTL = 30  # с: столько опрос окна верит прежнему ответу базы, которую держит тот же процесс
_asked: dict = {}  # (порт, PID) → (когда спросили, папка данных или None)


def _ask_datadir(port: int, pid: int | None, cached: bool) -> str | None:
    """_db_datadir с памятью для опроса окна (cached): молчащая база отвечает таймаутом в секунды, а опрос идёт раз в секунду."""
    was = _asked.get((port, pid))
    if cached and was and time.monotonic() - was[0] < ASK_TTL:
        return was[1]
    datadir = _db_datadir()
    _asked[port, pid] = (time.monotonic(), datadir)
    return datadir


def foreign_db(port: int = 3306, cached: bool = False) -> dict | None:
    """Чужая база на порту нашей MariaDB: запись db_holders с ours=False; None — порт свободен или его держит наша MariaDB.
    Кого не узнать по процессу (ours=None: служба другого пользователя Windows, PID не назван), спрашиваем саму базу
    (_db_datadir): её папка данных — наша data\\mariadb, значит, наша; другая папка или база не ответила нашему клиенту —
    чужая (asked=True, datadir — что ответила). cached — для опроса окна (_ask_datadir)."""
    holders = db_holders(port)
    if known := next((h for h in holders if h["ours"] is False), None):
        return known
    unknown = next((h for h in holders if h["ours"] is None), None)
    if unknown is None:
        return None
    datadir = _ask_datadir(port, unknown["pid"], cached)
    if datadir and _norm_dir(datadir) == _norm_dir(str(paths.DB_DIR)):
        return None
    return {**unknown, "ours": False, "asked": True, "datadir": datadir}


def db_holder_text(h: dict) -> str:
    """Кто держит порт базы вместо нашей MariaDB (запись db_holders или foreign_db) — для «Проверить всё» и отказа запуска.
    Каждый вариант — целой фразой: так их разбирает переводчик окна."""
    pid, name, exe = h["pid"], h["name"], h["exe"]
    if not pid:
        who = "Windows не назвала процесс"
    elif exe:
        who = f"{name or '—'}, PID {pid}, {exe}"
    elif name:
        who = f"{name}, PID {pid}; путь к программе не прочитать — нет доступа к процессу"
    else:
        who = f"процесс PID {pid}, сведений о нём нет — нет доступа к процессу"
    if exe and _norm_dir(exe) == _norm_dir(str(paths.MARIA_BIN / "mariadbd.exe")):
        # Программа наша, а база — нет: «не MariaDB из папки L2Hub» тут было бы неправдой.
        if h.get("datadir"):
            return f"порт держит MariaDB из папки L2Hub, но с другой папкой данных: {who}; папка данных той базы — {h['datadir']}"
        return f"порт держит MariaDB из папки L2Hub, но её папку данных не узнать: {who}; на запрос L2Hub та база не ответила"
    if h.get("asked") and h.get("datadir"):
        return f"порт держит не MariaDB из папки L2Hub: {who}; папка данных той базы — {h['datadir']}"
    if h.get("asked"):
        return f"порт держит не MariaDB из папки L2Hub: {who}; на запрос L2Hub та база не ответила"
    return f"порт держит не MariaDB из папки L2Hub: {who}"


def foreign_db_error(h: dict, port: int = 3306) -> str:
    """Отказ запуска и установки, когда порт нашей MariaDB держит чужая база (foreign_db)."""
    return (f"Порт базы {port} занят: {db_holder_text(h)}. L2Hub при занятом порте свою MariaDB не запускает, а на чужой базе "
            "сервер работать не будет. Останови ту базу или службу (MySQL, XAMPP, OpenServer и т. п.) и запусти снова. "
            "Если мир уже работал на той базе, сначала сделай бэкап (вкладка «Бэкапы» → «Сделать бэкап»), потом останови ту базу и откати этот бэкап.")


def require_our_db(port: int = 3306) -> None:
    """Порт нашей MariaDB держит чужая база — RuntimeError с объяснением (foreign_db_error); свободен или наша — ничего."""
    if h := foreign_db(port):
        raise RuntimeError(foreign_db_error(h, port))


def db_engine(p: dict) -> str:
    return bundle(p)["db"]["engine"] if own_db(p) else "MariaDB"


def bundle_db_data(p: dict) -> Path:
    """Папка данных своей базы сборки-комбайна (у La2offline — виртуальный C:\\MySQL\\Data в песочнице ThinApp, там же *.err)."""
    return catalog.server_dir(p) / bundle(p)["db"]["data"]


def _bundle_cmd(p: dict, args: list[str]) -> list:
    """Команда из описания вида: первый элемент — exe относительно папки server, {port} — порт базы профиля."""
    port = str(p["ports"]["db"])
    return [catalog.server_dir(p) / args[0], *(a.replace("{port}", port) for a in args[1:])]


MY_INI_PATHS = re.compile(r"^(datadir|plugin-dir)[ \t]*=[ \t]*(.*?)[ \t]*(\r?)$", re.M)


def fix_my_ini() -> list[str]:
    """Пути в data\\mariadb\\my.ini — к нынешней папке данных. mariadb-install-db пишет туда абсолютные datadir и plugin-dir,
    и после переноса папки данных на другой диск MariaDB молча читала бы базу по старому пути — а она там, пока старую
    папку не удалили (вопрос пользователя на 1.0.9: как перенести L2Hub с D: на E: с прогрессом). Что поправлено."""
    ini = paths.DB_DIR / "my.ini"
    raw = ini.read_bytes()
    text = raw.decode("utf-8", errors="surrogateescape")
    want = {"datadir": paths.DB_DIR.as_posix(), "plugin-dir": f"{paths.RUNTIME / 'mariadb'}/lib/plugin"}
    fixed = []

    def repl(m: re.Match) -> str:
        key, old = m.group(1), m.group(2)
        if os.path.normcase(os.path.normpath(old)) == os.path.normcase(os.path.normpath(want[key])):
            return m.group(0)
        fixed.append(f"{key}: {old} → {want[key]}")
        return f"{key}={want[key]}{m.group(3)}"

    new = MY_INI_PATHS.sub(repl, text)
    if fixed:
        shutil.copy2(ini, ini.with_name("my.ini.before_move"))  # прежний файл — на случай, если что-то пошло не так
        ini.write_bytes(new.encode("utf-8", errors="surrogateescape"))
    return fixed


def start_db(p: dict | None = None, note=None) -> None:
    if p and own_db(p):
        _start_bundle_db(p, note)
        return
    if db_running():
        # Порт уже занят: наша MariaDB — работаем с ней; чужая база (MySQL, XAMPP, служба прежней установки Mobius) — отказ.
        # Раньше старт молча шёл дальше: по отчёту пользователя на 1.3.6 наша MariaDB у него около трёх недель не запускалась,
        # а сервер всё это время работал — значит, на базе, которая держала порт. Отказ — первым шагом запуска, до бэкапа.
        require_our_db()
        return
    if not (paths.DB_DIR / "my.ini").exists():
        raise RuntimeError("База не инициализирована: запусти scripts\\db_init.ps1")
    fix_my_ini()
    proc = _hidden_console([paths.MARIA_BIN / "mariadbd.exe", f"--defaults-file={paths.DB_DIR / 'my.ini'}"], paths.DB_DIR)
    _wait_start("db", 3306, paths.DB_DIR / "*.err", lambda: proc.poll() is None, note)


def db_users() -> list[str]:
    """Миры на нашей MariaDB, у которых сейчас работает логин или гейм."""
    return [p["id"] for p in catalog.load_profiles().values() if not own_db(p) and any(part_process(p, part) for part in ("login", "game"))]


def stop_db(p: dict | None = None) -> None:
    if p and own_db(p):
        _stop_bundle_db(p)
        return
    if not db_running():
        return
    if foreign_db():
        return  # порт держит чужая база: не наша — не гасим (shutdown с нашим root ушёл бы ей, а «Стоп» ждал бы закрытия порта)
    # InnoDB ещё держит файлы после закрытия порта. Запоминаем именно наш процесс до shutdown.
    exe = paths.MARIA_BIN / "mariadbd.exe"
    db = next((proc for _, pid in listeners(3306) if (proc := process(pid, exe))), None)
    _no_window([paths.MARIA_BIN / "mariadb-admin.exe", f"--defaults-extra-file={paths.CLIENT_CNF}", "shutdown"], timeout=60)
    deadline = time.monotonic() + 30
    if not wait_port(3306, 30, closed=True):
        raise RuntimeError("MariaDB не остановилась за 30 секунд")
    if db is not None:
        try:
            db.wait(timeout=max(0, deadline - time.monotonic()))
        except psutil.NoSuchProcess:
            pass
        except psutil.TimeoutExpired as exc:
            raise RuntimeError("MariaDB не остановилась за 30 секунд") from exc


def _start_bundle_db(p: dict, note=None) -> None:
    port = p["ports"]["db"]
    if db_running(port):
        return
    # Как в описании вида: у La2offline — без --console, с которым её запускал он сам, чтобы ошибки шли в *.err в
    # папке данных, а не в скрытую консоль; root без пароля, поэтому база слушает только этот ПК.
    proc = _hidden_console(_bundle_cmd(p, bundle(p)["db"]["start"]), catalog.server_dir(p))
    _wait_start("db", port, bundle_db_data(p) / "*.err", lambda: proc.poll() is None, note)


def _stop_bundle_db(p: dict) -> None:
    port = p["ports"]["db"]
    if not db_running(port):
        return
    _no_window(_bundle_cmd(p, bundle(p)["db"]["stop"]), timeout=60)
    if not wait_port(port, 60, closed=True):
        raise RuntimeError("База сборки не остановилась за 60 секунд")


def _db_client(p: dict) -> list:
    """Клиент к базе профиля — для db_query и db_script. Через них идут и записи (права GM, язык персонажей, набор населения),
    поэтому на чужой базе — отказ здесь, а не у каждого вызывающего."""
    if own_db(p):
        b = bundle(p)
        # Клиент MariaDB к своей базе сборки — с ключами из описания вида (у MySQL 5.0: без TLS и с utf8, а не utf8mb4).
        return [paths.MARIA_BIN / "mariadb.exe", *(a.replace("{port}", str(p["ports"]["db"])) for a in b["db"]["client"])]
    require_our_db()
    return [paths.MARIA_BIN / "mariadb.exe", f"--defaults-extra-file={paths.CLIENT_CNF}"]


def db_query(p: dict | str, sql: str) -> list[list[str]]:
    """Запрос к базе профиля p; вместо профиля можно имя базы в MariaDB (так зовут старые вызовы)."""
    if isinstance(p, str):
        p = {"database": p}
    # Байтами и только по \n (аудит 2026-11-09): splitlines() и текстовый режим рвут строку и на \x1c, \x85, одиночном \r и прочих —
    # имя аккаунта с таким символом (логин создаёт аккаунты как есть, порты открыты наружу) роняло «Кто играет», персонажей и карту.
    r = subprocess.run([str(a) for a in [*_db_client(p), p["database"], "-N", "-B", "-e", sql]], capture_output=True, timeout=10,
                       creationflags=subprocess.CREATE_NO_WINDOW)
    if r.returncode != 0:
        raise RuntimeError(r.stderr.decode("utf-8", "replace").strip() or "ошибка запроса к базе")
    lines = [line[:-1] if line.endswith("\r") else line for line in r.stdout.decode("utf-8", "replace").split("\n")]
    rows = [line.split("\t") for line in lines if line]
    width = max((len(row) for row in rows), default=0)
    return [row for row in rows if len(row) == width]  # строка не той ширины — битая, мимо: распаковка у вызывающих не падает


def db_script(p: dict, sql: str, ragged: bool = False) -> list[list[str]]:
    """Как db_query, но запрос идёт клиенту через stdin: длинный пакет (сотни UPDATE в одной транзакции) не помещается в командную
    строку Windows. Клиент останавливается на первой ошибке; незакрытая транзакция при этом откатывается. ragged — строки разной
    ширины не отбрасывать (пустое последнее поле клиент отдаёт как есть)."""
    r = subprocess.run([str(a) for a in [*_db_client(p), p["database"], "-N", "-B"]], input=sql.encode("utf-8"), capture_output=True,
                       timeout=120, creationflags=subprocess.CREATE_NO_WINDOW)
    if r.returncode != 0:
        raise RuntimeError(r.stderr.decode("utf-8", "replace").strip() or "ошибка запроса к базе")
    lines = [line[:-1] if line.endswith("\r") else line for line in r.stdout.decode("utf-8", "replace").split("\n")]
    rows = [line.split("\t") for line in lines if line]
    width = max((len(row) for row in rows), default=0)
    return rows if ragged else [row for row in rows if len(row) == width]


# Аккаунт фантомов — персонажей без клиента (патч 0007, ключ PhantomAccount в Phantoms.ini). Это не люди:
# в онлайне и в списке персонажей их не показываем. Другое имя — в профиле: "phantoms": {"account": "..."}.
PHANTOM_ACCOUNT = "l2hub_phantom"


def phantom_account(p: dict) -> str:
    """Аккаунт фантомов (напарники и охотники); в профиле можно переопределить: "phantoms": {"account": ...}."""
    account = p.get("phantoms", {}).get("account", PHANTOM_ACCOUNT)
    if not re.fullmatch(r"[A-Za-z0-9_]{1,45}", account):
        raise ValueError(f"неверное имя аккаунта фантомов в профиле: {account!r}")
    return account


def not_phantom_sql(p: dict) -> str:
    """Условие SQL для таблицы characters: персонаж не фантом."""
    return f"account_name <> '{phantom_account(p)}'"


# ---------- Логин и гейм ----------

# Память гейм-сервера Mobius — по объёму ОЗУ (решение автора 2026-10-25). 4 ГБ из java.cfg сборки миру с фантомами и
# сезонками мало: 2026-10-25 нашествие эльпи довело кучу H5 до OutOfMemoryError, а задолго до него сборщик мусора ZGC
# работал без пауз и клиент откликался с задержкой, как от пинга. Живых данных у H5 тогда было ~4,2 ГБ: геодата, регионы
# мира, буферы поиска пути (у Mobius свои на каждый поток).
HEAP_SHARE, HEAP_MIN_GB, HEAP_MAX_GB = 3 / 8, 4, 8


def game_heap_gb() -> int:
    """Сколько гигабайт дать гейм-серверу Mobius: 3/8 ОЗУ в пределах 4–8 ГБ (32 ГБ — 8, 16 ГБ — 5, 8 ГБ — 4)."""
    return max(HEAP_MIN_GB, min(HEAP_MAX_GB, int(psutil.virtual_memory().total / 2 ** 30 * HEAP_SHARE)))


def with_game_heap(java_args: list[str]) -> list[str]:
    """Ключи Java из java.cfg с -Xmx не меньше game_heap_gb(); больший (правка руками) остаётся как есть."""
    want = game_heap_gb()
    for i, arg in enumerate(java_args):
        m = re.fullmatch(r"-Xmx(\d+)([kmg]?)", arg, re.I)
        if m:
            have = int(m.group(1)) / {"": 2 ** 30, "k": 2 ** 20, "m": 2 ** 10, "g": 1}[m.group(2).lower()]
            return java_args if have >= want else [*java_args[:i], f"-Xmx{want}g", *java_args[i + 1:]]
    return [*java_args, f"-Xmx{want}g"]


def _part_command(p: dict, part: str, d: Path) -> list:
    b = bundle(p)
    if b and b.get("runtime") == "ours":
        # Вид на нашей Java (bundles.json): ключи JVM, classpath и main-класс части — из описания вида; cwd — папка части.
        spec = b["parts"][part]
        return [paths.JAVA, *spec.get("jvm", []), "-cp", spec["cp"], spec["main"]]
    if b:
        # Аргументы Java — из строки запуска батника сборки (у La2offline «start /b ..\jre\bin\<exe> ...»):
        # правки автора в батнике учитываются.
        bat = catalog.server_dir(p) / b["parts"][part]["bat"]
        m = re.search(b["batLine"], bat.read_text(encoding="cp1251", errors="replace"), re.M | re.I)
        if not m:
            raise RuntimeError(f"В {bat} нет строки запуска (шаблон batLine в bundles.json)")
        return [part_exe(p, part), *m.group(1).split()]
    java_args = (d / "java.cfg").read_text(encoding="utf-8").splitlines()[0].split()
    if part == "game":
        java_args = with_game_heap(java_args)
    return [paths.JAVA, *java_args, "-jar", f"../libs/{JARS[part]}"]


ACCOUNT_COMPANION_PILOT = "L2HUB_ACCOUNT_COMPANION_PILOT"


def account_companion_pilot(p: dict) -> bool:
    return p["id"] == "ess_crow" and p.get("accountCompanionPilot") is True and not bundle(p)


def start_part(p: dict, part: str, note=None, cancelled=None) -> int:
    """cancelled — просили ли аварийно остановить: между ожиданиями порта и повторным стартом гейм сам не поднимаем."""
    from . import geosets, wipe, world_changes, worlds
    if part in ("login", "game") and (reason := world_changes.start_blocker(p) or worlds.start_blocker(p) or wipe.start_blocker(p)):
        raise RuntimeError(reason)
    if part in ("login", "game") and not part_process(p, part):
        if not own_db(p) and worlds.working():
            raise RuntimeError("Идёт работа с мирами: копия, сохранение или восстановление. Дождись её конца.")
        worlds.prepare(p)
    if part in ("login", "game") and geosets.declared(p):
        with geosets.start_guard(p):
            return _start_part(p, part, note, cancelled)
    return _start_part(p, part, note, cancelled)


def _start_part(p: dict, part: str, note=None, cancelled=None) -> int:
    port, log = p["ports"][part], log_file(p, part)
    if existing := part_process(p, part):
        # Повторный запуск после ошибки или перезапуска окна: живой PID ещё не означает готовность.
        try:
            _wait_start(part, port, log, existing.is_running, note)
            return existing.pid
        except PortLost:
            _stop_portless(p, port, note)
    if part in ("login", "game") and not own_db(p) and not l2solo.is_l2solo(p):
        require_our_db()  # перезапуск гейма идёт мимо start_db: на чужой базе сервер не поднимаем и так
    d = catalog.server_dir(p) / part
    if part == "game":
        try:
            gmshop.apply(p)  # правки цен GM-шопа поверх сборки: мультиселлы читаются при старте гейма
        except (OSError, ValueError, RuntimeError) as e:
            print(f"GM-шоп: правки цен не применились: {e}")
        # В HTML имя NPC подставит сам клиент. Для обычного текста летописи High Five берём ту же местную выписку, что для объявлений Essence.
        chronicle = p.get("chronicle", p["id"])
        if chronicle == "ess_crow" or (chronicle == "ct26_highfive" and p.get("type") == "mobius"
                                       and (d / "data/scripts/custom/L2HubWorldInfo").is_dir()):
            client = p.get("client", {}).get("path")
            try:
                clientsys.sync_essence_npc_names(Path(client) if client else None, d)
            except (OSError, ValueError) as e:
                print(f"Не получилось обновить имена NPC: {e}")
    _wait_port_free(port, note, cancelled)
    _stop_if_cancelled(cancelled)
    try:
        return _spawn_part(p, part, d, note)
    except PortLost:
        # Порт перехватили, пока грузился мир. Второй раз подряд это почти невозможно, поэтому поднимаем сами.
        _stop_if_cancelled(cancelled)
        _stop_portless(p, port, note)
        _wait_port_free(port, note, cancelled)
    _stop_if_cancelled(cancelled)
    try:
        return _spawn_part(p, part, d, note)
    except PortLost:
        _stop_portless(p, port, note)
        raise


def _stop_portless(p: dict, port: int, note=None) -> None:
    if note:
        note(f"· порт {port} успело занять другое соединение, перезапускаю гейм")
    stop_part(p, "game")


def _board_environment(p: dict, env: dict[str, str]) -> None:
    """«О сервере» High Five. В окружении дочернего процесса только версия и коды режимов, без имени мира и профиля."""
    env.pop("L2HUB_VERSION", None)
    env.pop("L2HUB_MODES", None)
    if p.get("chronicle", p["id"]) != "ct26_highfive" or bundle(p):
        return
    from . import __version__, modes

    env["L2HUB_VERSION"] = __version__
    try:
        # Та же отметка, что в настройках лаунчера. Несколько режимов могут совпасть одновременно.
        active, _ = modes.mode_list(p, {s["id"]: s for s in modes.switches(p)})
        env["L2HUB_MODES"] = ",".join(m["id"] for m in active if m["active"]) or "custom"
    except (OSError, ValueError, KeyError, RuntimeError) as exc:
        logging.getLogger(__name__).warning("Не определился режим для доски High Five (%s)", type(exc).__name__)


def _spawn_part(p: dict, part: str, d: Path, note=None) -> int:
    if part == "game":
        env = dict(os.environ)
        _board_environment(p, env)
        env.pop(ACCOUNT_COMPANION_PILOT, None)
        if account_companion_pilot(p):
            env[ACCOUNT_COMPANION_PILOT] = "true"
        log = log_file(p, part)
        before = gameexit.before_launch(log)
        proc = _hidden_console(_part_command(p, part, d), d, env=env)
        gameexit.started(p["id"], proc.pid, log, before=before)
    else:
        proc = _hidden_console(_part_command(p, part, d), d)
    pids = read_pids(p["id"])
    pids[part] = proc.pid
    _write_pids(p["id"], pids)
    _wait_start(part, p["ports"][part], log_file(p, part), lambda: proc.poll() is None, note)
    return proc.pid


def graceful_stop(proc: psutil.Process, timeout: float) -> str:
    """Ctrl+C в консоль процесса и ожидание выхода; если не вышел — жёсткое завершение."""
    helper = subprocess.run(paths.ctrlc_command(proc.pid), creationflags=subprocess.CREATE_NO_WINDOW, timeout=20)
    if helper.returncode == 0:
        try:
            proc.wait(timeout)
            return "graceful"
        except psutil.TimeoutExpired:
            pass
    try:
        proc.kill()
        proc.wait(10)
    except psutil.Error:
        pass
    return "killed"


def stop_part(p: dict, part: str) -> str:
    proc = part_process(p, part)
    mark = gameexit.stopping(p["id"], proc, log_file(p, part), wait=True) if proc and part == "game" else nullcontext()
    with mark:
        result = graceful_stop(proc, STOP_TIMEOUT[part]) if proc else "gone"
    pids = read_pids(p["id"])
    pids.pop(part, None)
    _write_pids(p["id"], pids)
    return result


def kill_all(p: dict) -> list[str]:
    """Аварийно: жёстко завершает только процессы этой хроники по их PID."""
    if l2solo.is_l2solo(p):
        return l2solo.kill(p)
    done = []
    for part in ("client", "game", "login", "brain"):
        proc = part_process(p, part)
        if proc:
            with gameexit.stopping(p["id"], proc, log_file(p, part)) if part == "game" else nullcontext():
                proc.kill()
            done.append(part)
    _write_pids(p["id"], {})
    return done


# ---------- Клиент ----------

LOOPBACK_HOSTS = ("127.0.0.1", "localhost", "::1")
CLIENT_BACKUPS = paths.DATA / "backups" / "client"


def ensure_local_addr(p: dict) -> str | None:
    """Свой клиент ходит на сервер этого ПК: если в L2.ini клиента (не 4game) ServerAddr не локальный, ставит 127.0.0.1.
    У клиентов 4game адрес в открытом L2Hub.ini пишет clientsys.ensure_ini. Исходный файл перед правкой — в
    data/backups/client/<id>/<время>/ (откат — положить его обратно). Возвращает прежний адрес, если правил, иначе None.
    L2.ini на ключе NCSoft перешифровать нечем — тогда RuntimeError с объяснением: клиент повис бы на «logging in»."""
    if clientsys.is_4game(p) or not (p.get("client") or {}).get("path"):
        return None
    ini = catalog.client_ini(p)
    if not ini.is_file():
        return None
    raw = ini.read_bytes()
    try:
        addr = l2ini.server_addr_of(raw)
        if addr is None or addr.lower() in LOOPBACK_HOSTS or addr.startswith("127."):
            return None
        fixed = l2ini.with_server_addr(raw, "127.0.0.1")
    except ValueError as e:
        raise RuntimeError(f"В {ini} адрес сервера не этот ПК, а исправить его лаунчер не может ({e}). "
                           "Нужна система клиента под локальный сервер с адресом 127.0.0.1.") from e
    backup = CLIENT_BACKUPS / p["id"] / datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
    backup.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ini, backup / ini.name)
    ini.write_bytes(fixed)
    return addr


def _essence_zone_log(message: str) -> None:
    message = f"Не получилось обновить русские названия особых зон Essence 542: {message}"
    try:
        log = paths.DATA / "logs" / "client-essence-zones.log"
        log.parent.mkdir(parents=True, exist_ok=True)
        # Испорченный или чужой лог не должен мешать запуску клиента: читаем с заменой битых байтов.
        with log.open("a+", encoding="utf-8", errors="replace") as stream:
            stream.seek(0)
            if any(line.partition(" ")[2].rstrip("\r\n") == message for line in stream):
                return
            stream.write(f"{datetime.now().isoformat(timespec='seconds')} {message}\n")
    except (OSError, ValueError):
        pass
    logging.getLogger(__name__).warning(message)


def start_client(p: dict) -> int:
    if part_process(p, "client"):
        return read_pids(p["id"])["client"]
    p, h5_client = h5client.prepare(p)
    exe = catalog.client_exe(p)
    if not exe.exists():
        raise RuntimeError(f"Нет клиента: {exe}")
    if p.get("chronicle", p["id"]) == "ess_crow" and clientsys.is_4game(p):
        system = exe.parent
        if system.name.lower() == "system_ru":
            backup = CLIENT_BACKUPS / p["id"] / datetime.now().strftime("ru-%Y-%m-%d_%H-%M-%S-%f") / system.name
            warnings = []
            try:
                clientsys.ensure_essence_zone_texts(system.parent, backup, out=warnings.append)
            except (OSError, ValueError) as e:
                # Существующий клиент должен запускаться и с неподдерживаемыми DAT.
                warnings.append(str(e))
            if warnings:
                _essence_zone_log(" | ".join(warnings))
        try:
            clientsys.ensure_ini(system)
        except (OSError, ValueError) as e:
            raise RuntimeError(f"Не получилось подготовить клиент Essence 542: {e}") from e
    # С Language=8 на такой локали L2.exe падает с Runtime Error на заставке (docs/RU_CHAT.md, «Капкан»): лучше сказать сразу.
    if clientsys.system_lcid() not in clientsys.RU_LOCALES and clientsys.needs_ru_locale(exe.parent):
        raise RuntimeError("Клиент с русским вводом работает только на Windows с русским языком системы, здесь он упадёт. "
                           "Выбери штатную систему: «Клиент и сеть» → «Указать другую папку клиента», папка system (чат — только латиницей). "
                           "Или смени язык системы на русский: Win+R, intl.cpl, «Дополнительно», «Изменить язык системы», перезагрузка.")
    # При неудаче создания рабочей копии запускаем оригинал без записи в его L2.ini.
    if not h5_client or h5client.is_working(exe):
        ensure_local_addr(p)
    # L2.exe требует администратора в манифесте (requireAdministrator, наследство GameGuard):
    # из обычного процесса CreateProcess падает с WinError 740. RunAsInvoker запускает клиент
    # с правами лаунчера — без UAC, и лаунчер может проверить и закрыть его по PID.
    env = {**os.environ, "__COMPAT_LAYER": "RunAsInvoker"}
    # Клиентам 4game главный ini передаётся аргументом (-INI=.\L2Hub.ini, tools/l2ini_plain.py).
    args = [str(exe), *p["client"].get("args", [])]
    try:
        proc = subprocess.Popen(args, cwd=str(exe.parent), env=env)
    except OSError as e:
        raise RuntimeError(f"Клиент не запустился: {e}") from e
    pids = read_pids(p["id"])
    pids["client"] = proc.pid
    _write_pids(p["id"], pids)
    if clientsys.chat_paste_on(p):
        clientsys.start_chat_paste(exe.parent.parent)
    return proc.pid


def stop_client(p: dict) -> None:
    proc = part_process(p, "client")
    if proc:
        proc.terminate()
        try:
            proc.wait(10)
        except psutil.TimeoutExpired:
            proc.kill()
    pids = read_pids(p["id"])
    pids.pop("client", None)
    _write_pids(p["id"], pids)


# ---------- Мозги фейков ----------

BRAIN_MODULE = "l2hub.brain"


def brain_port(p: dict) -> int | None:
    """Порт сервиса мозгов фейков; None — у профиля мозгов нет (нет раздела brain)."""
    return (p.get("brain") or {}).get("port")


def brain_stderr(p: dict) -> Path:
    return paths.DATA / "brain" / f"{p['id']}.stderr.log"


def brain_cmd_id(cmd: list[str]) -> str | None:
    """Хроника процесса мозгов по его командной строке (python -m l2hub.brain <id> или l2hub-cli.exe brain <id>); None — не мозги."""
    if BRAIN_MODULE in cmd:
        i = cmd.index(BRAIN_MODULE)
        return cmd[i + 1] if i + 1 < len(cmd) else ""
    if len(cmd) > 1 and Path(cmd[0]).name.lower() == paths.CLI_EXE.name and cmd[1] == "brain":
        return cmd[2] if len(cmd) > 2 else ""
    return None


def _stop_stray_brain(port: int) -> None:
    """Порт мозгов общий у всех хроник: мозги, которых нет в pid-файле этой хроники (другая хроника, упавший старт), гасятся,
    иначе гейм говорил бы с ними (аудит 2026-11-09). Чужие программы на порту не трогаются."""
    for _, pid in listeners(port):
        proc = process(pid)
        try:
            stray = proc is not None and brain_cmd_id(proc.cmdline()) is not None
        except psutil.Error:
            stray = False
        if stray:
            proc.terminate()
            try:
                proc.wait(5)
            except psutil.TimeoutExpired:
                proc.kill()


def start_brain(p: dict) -> int | None:
    """Поднимает l2hub.brain. Не мешает игре: если мозги не встали, фейки отвечают заготовками."""
    port = brain_port(p)
    if not port:
        return None
    if part_process(p, "brain"):
        return read_pids(p["id"])["brain"]
    _stop_stray_brain(port)
    if paths.FROZEN:
        cmd, cwd = [str(paths.CLI_EXE), "brain", p["id"]], paths.APP
    else:
        # Базовый интерпретатор, а не python.exe из .venv: в uv тот — трамплин, который запускает настоящий
        # интерпретатор дочерним процессом, и лаунчер держал бы не тот PID. Мозгам хватает стандартной библиотеки.
        python = Path(getattr(sys, "_base_executable", sys.executable)).with_name("python.exe")
        cmd, cwd = [str(python), "-m", BRAIN_MODULE, p["id"]], paths.PACKAGE.parent
    log = brain_stderr(p)
    log.parent.mkdir(parents=True, exist_ok=True)
    env = {**os.environ, "PYTHONPATH": str(paths.PACKAGE.parent), "PYTHONUTF8": "1"}
    with log.open("ab") as err:
        proc = subprocess.Popen(cmd, cwd=str(cwd), env=env,
                                creationflags=subprocess.CREATE_NO_WINDOW, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=err)
    pids = read_pids(p["id"])
    pids["brain"] = proc.pid
    _write_pids(p["id"], pids)
    wait_port(port, 15, alive=lambda: proc.poll() is None)
    return proc.pid


def stop_brain(p: dict) -> None:
    proc = part_process(p, "brain")
    if proc:
        proc.terminate()
        try:
            proc.wait(5)
        except psutil.TimeoutExpired:
            proc.kill()
    pids = read_pids(p["id"])
    pids.pop("brain", None)
    _write_pids(p["id"], pids)
