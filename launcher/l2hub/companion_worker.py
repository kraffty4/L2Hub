"""Запуск локального процесса напарников вместе с геймом пилота Essence 542."""

import json
import os
import queue
import secrets
import subprocess
import sys
import threading
import time
from contextlib import closing, contextmanager, suppress
from dataclasses import dataclass, field
from http.client import HTTPConnection, HTTPException

import psutil

from . import paths

PORT, RUN_ID, TOKEN = ("L2HUB_COMPANIONS_PORT", "L2HUB_COMPANIONS_RUN_ID", "L2HUB_COMPANIONS_TOKEN")
ACCOUNT_PILOT = "L2HUB_ACCOUNT_COMPANION_PILOT"
PROFILE = "ess_crow"


@contextmanager
def launch_lock():
    """CLI и окно делят короткий участок запуска и запись PID одного профиля."""
    import msvcrt

    paths.RUN_DIR.mkdir(parents=True, exist_ok=True)
    with (paths.RUN_DIR / f"{PROFILE}.companions.lock").open("a+b") as lock:
        deadline = time.monotonic() + 30
        while True:
            try:
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
                break
            except OSError as exc:
                if time.monotonic() >= deadline:
                    raise RuntimeError("Уже выполняется запуск или остановка пилота напарников.") from exc
                time.sleep(0.1)
        try:
            yield
        finally:
            msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)


@dataclass
class Worker:
    proc: subprocess.Popen
    session: dict = field(repr=False)
    identity: dict

    def attach(self, game_pid: int) -> None:
        # PID передаётся по унаследованному каналу один раз. После этого worker переживает выход CLI.
        expected = {"version": 1, "profile": PROFILE, "runId": self.session[RUN_ID]}
        try:
            with self.proc.stdin as pipe:
                pipe.write(f"{game_pid}\n".encode("ascii"))
            with closing(HTTPConnection("127.0.0.1", int(self.session[PORT]), timeout=3)) as connection:
                connection.request("GET", "/health", headers={"Authorization": "Bearer " + self.session[TOKEN]})
                response = connection.getresponse()
                if response.status == 200 and json.loads(response.read(513)) == expected:
                    return
        except (OSError, ValueError, HTTPException) as exc:
            raise RuntimeError("Гейм не получил подтверждение запуска пилота напарников.") from exc
        raise RuntimeError("Пилот напарников ответил с неверной версией или сессией.")


def game_environment(worker: Worker | None, *, account_pilot: bool = False) -> dict | None:
    keys = (PORT, RUN_ID, TOKEN, ACCOUNT_PILOT)
    if not worker and not account_pilot and not any(key in os.environ for key in keys):
        return None
    env = {key: value for key, value in os.environ.items() if key not in keys}
    if worker:
        env.update(worker.session)
    if account_pilot:
        env[ACCOUNT_PILOT] = "true"
    return env


def start() -> Worker:
    run_id = secrets.token_hex(16)
    token = secrets.token_urlsafe(32)
    args = ["--run-id", run_id, "--managed"]
    if paths.FROZEN:
        cmd = [str(paths.CLI_EXE), "companion-worker", *args]
    else:
        cmd = [sys.executable, "-m", "companions.worker", *args]
    log = paths.RUN_DIR / f"{PROFILE}.companions.log"
    env = {**os.environ, TOKEN: token, "PYTHONUTF8": "1"}
    with log.open("wb") as error_log:
        proc = subprocess.Popen(cmd, cwd=paths.APP, env=env, creationflags=subprocess.CREATE_NO_WINDOW,
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=error_log)

    ready = queue.Queue(maxsize=1)

    def read_ready():
        with proc.stdout as pipe:
            ready.put(pipe.readline(513))

    threading.Thread(target=read_ready, daemon=True).start()
    try:
        info = json.loads(ready.get(timeout=10))
        pid, port, mask = info["pid"], info["port"], info["mask"]
        if type(pid) is not int or type(port) is not int or type(mask) is not int or not 1 <= port <= 65535 or mask <= 0:
            raise ValueError("Неверные данные готовности.")
        instance = psutil.Process(pid)
        # Launcher из venv может запустить CPython через процесс-переадресатор.
        if pid != proc.pid and instance.ppid() != proc.pid:
            raise ValueError("Указан чужой PID.")
        return Worker(proc, {PORT: str(port), RUN_ID: run_id, TOKEN: token},
                      {"pid": pid, "started": instance.create_time(), "mask": mask})
    except (OSError, KeyError, ValueError, TypeError, psutil.Error, queue.Empty) as exc:
        discard(proc)
        raise RuntimeError(f"Пилот напарников не запустился. Смотри {log}") from exc


def discard(proc: subprocess.Popen) -> None:
    with suppress(OSError):
        proc.stdin.close()
    try:
        proc.wait(timeout=2)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait(timeout=5)


def stop(identity: dict | None) -> None:
    if not identity:
        return
    try:
        proc = psutil.Process(identity["pid"])
        if proc.create_time() != identity["started"]:
            return
        try:
            proc.wait(timeout=2)
        except psutil.TimeoutExpired:
            proc.terminate()
            proc.wait(timeout=5)
    except (psutil.NoSuchProcess, KeyError, TypeError, ValueError):
        pass
