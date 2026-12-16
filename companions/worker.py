"""Локальный процесс правил напарников. Первый сценарий пилота — запрос хила."""

import argparse
import hmac
import json
import os
import re
import socket
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

from companions.affinity import WindowsAffinity


VERSION = 1
PROFILE = "ess_crow"
MAX_BODY = 4096
IDENTIFIER = re.compile(r"[a-zA-Z0-9_-]{1,64}\Z")


def identifier(value) -> bool:
    return isinstance(value, str) and IDENTIFIER.fullmatch(value) is not None


def decide(snapshot: dict, run_id: str) -> dict:
    """Вернуть ID предложенного сервером действия для этого снимка."""
    if not isinstance(snapshot, dict):
        raise ValueError("invalid_snapshot")
    if (type(snapshot.get("version")) is not int or snapshot["version"] != VERSION
            or snapshot.get("profile") != PROFILE or snapshot.get("runId") != run_id):
        raise ValueError("wrong_session")
    summon_id = snapshot.get("summonId")
    revision = snapshot.get("revision")
    hp = snapshot.get("hpPercent")
    action = snapshot.get("healAction")
    if (not identifier(summon_id) or type(revision) is not int or revision < 0
            or type(hp) is not int or not 0 <= hp <= 100
            or (action is not None and not identifier(action))):
        raise ValueError("invalid_snapshot")
    return {
        "version": VERSION,
        "profile": PROFILE,
        "runId": run_id,
        "summonId": summon_id,
        "revision": revision,
        "action": action if 0 < hp <= 50 else None,
        "source": "script",
    }


class WorkerServer(HTTPServer):
    allow_reuse_address = False
    request_queue_size = 8
    timeout = 0.5

    def server_bind(self):
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()

    def get_request(self):
        stream, address = super().get_request()
        stream.settimeout(0.5)
        return stream, address


def handler(run_id: str, token: str):
    expected_auth = ("Bearer " + token).encode("ascii")

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def reply(self, status: int, payload: dict):
            body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def authorize(self) -> bool:
            supplied = self.headers.get("Authorization", "").encode("latin-1")
            if hmac.compare_digest(supplied, expected_auth):
                return True
            self.reply(401, {"error": "unauthorized"})
            return False

        def do_GET(self):
            if not self.authorize():
                return
            if self.path != "/health":
                self.reply(404, {"error": "not_found"})
                return
            self.reply(200, {"version": VERSION, "profile": PROFILE, "runId": run_id})

        def do_POST(self):
            if not self.authorize():
                return
            if self.path != "/decision":
                self.reply(404, {"error": "not_found"})
                return
            length = self.headers.get("Content-Length", "")
            if not re.fullmatch(r"[0-9]{1,5}", length) or not 0 < int(length) <= MAX_BODY:
                self.reply(400, {"error": "invalid_length"})
                return
            try:
                snapshot = json.loads(self.rfile.read(int(length)))
            except (UnicodeError, ValueError):
                self.reply(400, {"error": "invalid_json"})
                return
            try:
                decision = decide(snapshot, run_id)
            except ValueError as exc:
                self.reply(400, {"error": str(exc)})
                return
            self.reply(200, decision)

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-id", required=True, help="идентификатор запуска профиля")
    parser.add_argument("--mask", type=int, help="маска логических потоков выбранного ядра")
    parser.add_argument("--managed", action="store_true", help="получить PID гейма от лаунчера и следить за его завершением")
    args = parser.parse_args()
    token = os.environ.get("L2HUB_COMPANIONS_TOKEN", "")
    if not identifier(args.run_id) or not identifier(token) or len(token) < 32:
        parser.error("Нужны идентификатор запуска и одноразовый токен L2HUB_COMPANIONS_TOKEN.")
    if not args.managed and args.mask is None:
        parser.error("Для ручного запуска нужна маска физического ядра.")
    affinity = WindowsAffinity()
    mask = args.mask if args.mask is not None else affinity.placement().companion_mask
    if mask not in affinity.core_masks() or (mask & affinity.mask()) != mask:
        parser.error("Маска должна совпадать с доступным физическим ядром.")
    affinity.set_mask(mask)
    if affinity.mask() != mask:
        raise RuntimeError("Windows не применила запрошенную маску процесса напарников.")
    with WorkerServer(("127.0.0.1", 0), handler(args.run_id, token)) as server:
        print(json.dumps({"port": server.server_port, "pid": os.getpid(), "mask": mask}), flush=True)
        if not args.managed:
            server.serve_forever()
            return

        # Канал stdin нужен до получения PID. После его закрытия worker живёт вместе с JVM, даже если CLI уже вышел.
        import psutil

        game_pid = sys.stdin.readline(24).strip()
        if not game_pid.isascii() or not game_pid.isdecimal() or int(game_pid) <= 0:
            return
        try:
            game = psutil.Process(int(game_pid))
            while game.is_running():
                server.handle_request()
        except psutil.NoSuchProcess:
            pass


if __name__ == "__main__":
    main()
