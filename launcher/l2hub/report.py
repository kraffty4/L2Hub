# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Собрать отчёт» (docs/RELEASE.md): zip для разбора проблемы — версия, система, рантаймы, «Проверить всё» и хвосты
логов каждой установленной хроники и упавших установок, технические выписки из журналов аварий HotSpot.
Без секретов: файлы с ними не берём (data/client.cnf, data/brain/*.key, конфиги
Database.ini), журналы разговоров ботов — тоже (это переписка игрока), а в собранном вычищаем строки с паролями,
ключи вида sk-…, адреса IPv4, реплики пешек и имя пользователя Windows в путях. Кладётся в data/reports, никуда не отправляется."""

import json
import os
import platform
import re
import shutil
import time
import zipfile
from pathlib import Path

from . import __version__, catalog, health, jvmerror, l2solo, machine, paths, pawntrouble, runtimes, servers

TAIL = 256 * 1024  # с конца каждого лога: свежее — самое нужное, а отчёт должен влезать в issue
SCRUB = [
    (re.compile(r"(?im)^(\s*[\w.-]*pass(?:word)?[\w.-]*\s*[=:]\s*)\S.*$"), r"\1***"),
    (re.compile(r"(?i)(password=)[^&\s\"']+"), r"\1***"),
    # Ключ JSON в кавычках («"dbPassword": "…"»): построчный шаблон выше его не ловит (аудит 2026-11-09).
    (re.compile(r"(?i)(\"[\w.-]*pass(?:word)?[\w.-]*\"\s*:\s*\")(?:[^\"\\]|\\.)*(\")"), r"\1***\2"),
    (re.compile(r"sk-[A-Za-z0-9_-]{12,}"), "sk-***"),
    (re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._-]{12,}"), r"\1***"),
    # Логин пишет в лог все адреса гейма, а при способе «Интернет» среди них внешний адрес роутера. Петля и «все сети» — не личное.
    (re.compile(r"(?<![\d.])(?!127\.|0\.0\.0\.0(?![\d.]))(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?!\d|\.\d)"), "<ip>"),
    # Что пешка сказала игроку или другой пешке: лог гейма пишет реплику целиком, окно обещает отчёт без переписки.
    (re.compile(r"(?m)(\bPhantom(?:Chat|ChatFlow|Banter|Favors|PackCall|Th\w+|BondsTest): [^«\n]*«)[^\n]*"), r"\1…»"),
]


def scrub(text: str) -> str:
    for rx, repl in SCRUB:
        text = rx.sub(repl, text)
    user = os.environ.get("USERNAME")
    if user:
        # Слэши любые и любым числом: в JSON путь записан как C:\\Users\\имя, Java пишет C:/Users/имя (аудит 2026-11-09).
        text = re.sub(rf"(?i)([\\/]+Users[\\/]+){re.escape(user)}\b", r"\1<user>", text)
    pc = os.environ.get("COMPUTERNAME")
    if pc:
        text = re.sub(rf"(?i)\b{re.escape(pc)}\b", "<pc>", text)
    return text


def _tail(path: Path) -> str | None:
    try:
        with path.open("rb") as f:
            size = f.seek(0, 2)
            f.seek(max(size - TAIL, 0))
            data = f.read()
    except OSError:
        return None
    if size > TAIL:
        data = data.partition(b"\n")[2] or data  # обрубок первой строки: по нему не узнать ни пароля, ни реплики
    text = data.decode("utf-8", errors="replace")
    return (f"[… первые {size - TAIL} байт пропущены …]\n" if size > TAIL else "") + text


def _logs(p: dict) -> dict[str, Path]:
    """Логи хроники: имя в отчёте → файл."""
    cid = p["id"]
    if l2solo.is_l2solo(p):
        out = {"server.log": l2solo.log_path(p), "server.previous.log": l2solo.log_path(p, previous=True)}
    else:
        out = {f"{part}/{kind}.log": servers.log_file(p, part, kind) for part in ("game", "login") for kind in ("java", "error")}
        server = catalog.server_dir(p)
        out["game/L2HubSelfTest.json"] = server / "game" / "log" / "L2HubSelfTest.json"
        for path in jvmerror.recent(server):
            out[f"{path.parent.name}/{path.name}"] = path
    out["brain.stderr.log"] = paths.DATA / "brain" / f"{cid}.stderr.log"
    out["server_build.log"] = paths.DATA / "logs" / f"server_build_{cid}.log"
    out["l2solo.update.log"] = paths.DATA / "l2solo" / f"{cid}.update.log"
    return out


def _db_port() -> dict:
    """Кто слушает порт нашей MariaDB: адреса, процесс, наша ли это база (servers.db_holders). Путь процесса вычищается
    вместе со всем summary.json (scrub). По отчёту пользователя на 1.3.6: порт 3306 слушала не наша база, а в отчёте этого не было видно."""
    try:
        return {"port": 3306, "holders": servers.db_holders(3306)}
    except Exception as e:  # noqa: BLE001 — отчёт собирается и тогда, когда таблица сокетов недоступна
        return {"port": 3306, "error": f"{type(e).__name__}: {e}"}


def build(running: str | None = None, pawns: bool = False, logs: bool = True) -> Path:
    """pawns — положить проблемы пешек (pawntrouble.py): только с согласия пользователя в окне. logs=False — отчёт из них одних, без логов и диагностики."""
    stamp = time.strftime("%Y-%m-%d_%H-%M-%S")
    out = paths.DATA / "reports" / f"L2Hub-report-{stamp}.zip"
    out.parent.mkdir(parents=True, exist_ok=True)
    profiles = catalog.load_profiles()
    summary = {"l2hub": __version__, "time": stamp, "pawnsOnly": True} if not logs else {
        "l2hub": __version__, "frozen": paths.FROZEN, "time": stamp, "windows": platform.platform(),
        **machine.memory_status(),
        "home": str(paths.HOME), "app": str(paths.APP), "freeGB": round(shutil.disk_usage(paths.HOME.anchor).free / 2**30, 1),
        "runtimes": runtimes.status() + runtimes.status("l2solo"), "running": running, "installed": sorted(profiles),
        "dbPort": _db_port(),
    }
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("summary.json", scrub(json.dumps(summary, ensure_ascii=False, indent=2)))
        for cid, data in (pawntrouble.all_worlds() if pawns else {}).items():
            z.writestr(f"{cid}/{pawntrouble.FILE}", scrub(json.dumps(data, ensure_ascii=False, indent=1)))
        if not logs:
            return out
        for cid, p in profiles.items():
            z.writestr(f"{cid}/profile.json", scrub(json.dumps(p, ensure_ascii=False, indent=2)))
            try:
                lines = [f"{c['status']:<4} {c['title']}: {c.get('report') or c['detail']}" + (f"  → {c['hint']}" if c.get("hint") else "")
                         for c in health.diagnostics(p)]
            except FileNotFoundError as e:
                lines = [f"сервер не установлен или неполон: нет файла {e.filename}"]
            except Exception as e:  # noqa: BLE001 — отчёт собирается и тогда, когда диагностика сама падает
                lines = [f"диагностика упала: {type(e).__name__}: {e}"]
            z.writestr(f"{cid}/check.txt", scrub("\n".join(lines) + "\n"))
            for name, path in _logs(p).items():
                if path.name.lower().startswith("hs_err_pid"):
                    # У HotSpot причина в начале. Сырой хвост с окружением в архив не должен попасть.
                    text = jvmerror.header(path)[0] or None
                else:
                    text = _tail(path)
                if text is not None:
                    z.writestr(f"{cid}/{name}", scrub(text))
        # Упавшие установки (Api._install_cleanup): у неустановленной хроники профиля нет, и без этого в отчёте пусто
        # (отчёт пользователя на 1.0.8: «не устанавливается C4» — а в zip ни строчки о причине).
        for rec in sorted((paths.DATA / "logs").glob("install_*.json")):
            cid = rec.stem.removeprefix("install_")
            if (text := _tail(rec)) is not None:
                z.writestr(f"install_failed/{cid}.json", scrub(text))
            logs = [rec.with_suffix(".log")]
            try:
                ref = Path(json.loads(rec.read_text(encoding="utf-8")).get("log") or "")
            except (OSError, ValueError):
                ref = None
            if ref and ref not in logs:
                logs.append(ref)  # лог, на который сослалась ошибка (сборка Ant — servers\<id>\build.log)
            for log in logs:
                if (text := _tail(log)) is not None:
                    z.writestr(f"install_failed/{cid}.{log.name}", scrub(text))
        # Лог MariaDB назван по имени компьютера — в отчёте без него.
        for i, err in enumerate(sorted(paths.DB_DIR.glob("*.err")) if paths.DB_DIR.is_dir() else ()):
            if (text := _tail(err)) is not None:
                z.writestr(f"mariadb/mariadb{i or ''}.err", scrub(text))
    return out
