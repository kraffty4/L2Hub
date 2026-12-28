# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запуск с медленным диском: часы, процессы и таблица сокетов подставные, журналы настоящие. Что слушает порты на самом
компьютере (живой мир автора, чужая база), на итог не влияет."""

import os
import socket
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import psutil

from l2hub import paths, servers


class StartWaitTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.p = {"id": "example", "server": "server", "ports": {"game": 7777, "login": 2106, "db": 3305}}
        self.enterContext(patch.multiple(paths, HOME=self.root, RUN_DIR=self.root / "run", DB_DIR=self.root / "db"))
        self.existing = self.enterContext(patch.object(servers, "part_process", return_value=None))
        self.spawn = self.enterContext(patch.object(servers, "_hidden_console"))
        self.proc = self.spawn.return_value
        self.proc.pid = 42
        self.proc.poll.return_value = None
        self.enterContext(patch.object(servers, "_part_command", return_value=[]))
        self.enterContext(patch.object(servers.gmshop, "apply"))
        self.enterContext(patch.object(servers, "time", self))
        # Вся таблица сокетов, а не только port_open: по ней же запуск решает, чья база на 3306 (require_our_db).
        self.enterContext(patch.object(servers, "listeners", self.listeners))
        self.borrower = self.enterContext(patch.object(servers, "port_borrower", return_value=None))
        self.stop = self.enterContext(patch.object(servers, "stop_part", side_effect=self.stopped))
        self.now = 0
        self.ready = {}
        self.writes = {}
        self.lines = {}
        self.notes = []

    def listeners(self, port):
        return [("127.0.0.1", self.proc.pid)] if self.now >= self.ready.get(port, 1000) else []

    def monotonic(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds
        self.assertLess(self.now, 600, "не дождались ошибки")
        if f := self.writes.get(self.now):
            f.parent.mkdir(parents=True, exist_ok=True)
            with f.open("ab") as log:
                log.write(self.lines.get(self.now, b"loading\n"))

    def stopped(self, p, part):
        self.existing.return_value = None

    def loads(self, *moments):
        """Мир загрузился в эти секунды, а порт сам по себе не открывается; дальше мир живёт и пишет в лог."""
        f = servers.log_file(self.p, "game")
        # Настоящий сервер при старте начинает новый java0.log: строка прошлого запуска уходит в java1.log.
        self.spawn.side_effect = lambda *a, **k: (f.unlink(missing_ok=True), self.proc)[1]
        for t in moments:
            self.lines[t] = b"GameServer: Server loaded in 56 seconds.\n"
        for t in range(5, 590, 5):
            self.writes[t] = f

    def test_slow_game_opens_port_after_275_seconds(self):
        self.ready[7777] = 275
        self.writes[130] = servers.log_file(self.p, "game")
        pid = servers.start_part(self.p, "game", note=self.notes.append)
        self.assertEqual((pid, self.now), (42, 275))
        self.assertEqual(servers.read_pids("example"), {"game": 42})
        self.assertEqual(self.notes[-1], "· дольше обычного, 274 с")

    def test_live_but_stuck_counts_from_last_write(self):
        self.writes[35] = self.writes[140] = servers.log_file(self.p, "game")
        with self.assertRaisesRegex(RuntimeError, r"7777.*нет изменений 180 с.*java0.log"):
            servers.start_part(self.p, "game")
        self.assertEqual(self.now, 320)
        self.proc.kill.assert_not_called()

    def test_old_log_is_not_progress(self):
        f = servers.log_file(self.p, "login")
        f.parent.mkdir(parents=True)
        f.write_bytes(b"old")
        with self.assertRaisesRegex(RuntimeError, "нет изменений"):
            servers.start_part(self.p, "login")
        self.assertEqual(self.now, 180)

    def test_exit_does_not_wait_for_idle_timeout(self):
        self.proc.poll.side_effect = [None, None, 1]
        with self.assertRaisesRegex(RuntimeError, "процесс завершился.*2106"):
            servers.start_part(self.p, "login", note=self.notes.append)
        self.assertEqual(self.now, 1)
        self.assertFalse(self.notes)

    def test_loaded_world_without_port_is_restarted_once(self):
        """2026-12-26: порт 7777 взяло чужое исходящее соединение, мир жил и писал в лог, а запуск ждал порт вечно."""
        self.loads(60)
        self.ready[7777] = 140
        self.assertEqual(servers.start_part(self.p, "game", note=self.notes.append), 42)
        self.stop.assert_called_once_with(self.p, "game")
        self.assertEqual((self.spawn.call_count, self.now), (2, 140))
        self.assertIn("· порт 7777 успело занять другое соединение, перезапускаю гейм", self.notes)

    def test_port_lost_twice_is_an_error_and_leaves_no_world(self):
        self.loads(60, 140)
        with self.assertRaisesRegex(servers.PortLost, "мир загрузился, но порт 7777 не открылся"):
            servers.start_part(self.p, "game")
        self.assertEqual((self.spawn.call_count, self.stop.call_count), (2, 2))
        self.assertLess(self.now, 200)

    def test_running_world_without_port_is_restarted(self):
        self.existing.return_value = Mock(pid=54)
        f = servers.log_file(self.p, "game")
        f.parent.mkdir(parents=True)
        f.write_bytes(b"GameServer: Server loaded in 56 seconds.\n")
        self.loads()
        self.ready[7777] = 60
        self.assertEqual(servers.start_part(self.p, "game", note=self.notes.append), 42)
        self.stop.assert_called_once_with(self.p, "game")
        self.assertEqual(self.spawn.call_count, 1)

    def test_loaded_line_of_the_previous_run_is_ignored(self):
        """Старый лог лежит до ротации: по его строке новый, ещё не начавший грузиться сервер не перезапускаем."""
        f = servers.log_file(self.p, "game")
        f.parent.mkdir(parents=True)
        f.write_bytes(b"GameServer: Server loaded in 56 seconds.\n")
        self.ready[7777] = 90
        servers.start_part(self.p, "game")
        self.assertEqual((self.spawn.call_count, self.now), (1, 90))
        self.stop.assert_not_called()

    def test_port_opened_within_grace_is_fine(self):
        self.loads(60)
        self.ready[7777] = 60 + servers.GAME_PORT_GRACE - 1
        servers.start_part(self.p, "game")
        self.stop.assert_not_called()

    def test_busy_port_is_waited_for_before_start(self):
        self.borrower.side_effect = lambda port: "chrome.exe (77)" if self.now < 5 else None
        self.ready[7777] = 30
        servers.start_part(self.p, "game", note=self.notes.append)
        self.assertEqual((self.now, self.spawn.call_count), (30, 1))
        self.assertIn("· порт 7777 занят программой chrome.exe (77), жду", self.notes)

    def test_emergency_stop_is_not_undone_by_the_restart(self):
        """«Аварийная остановка» во время перезапуска или ожидания порта: гейм сам больше не поднимается."""
        self.loads(60)
        off = []
        self.stop.side_effect = lambda p, part: off.append(self.now)
        with self.assertRaisesRegex(RuntimeError, "Запуск остановлен"):
            servers.start_part(self.p, "game", cancelled=lambda: bool(off))
        self.assertEqual((self.spawn.call_count, self.stop.call_count), (1, 1))
        self.borrower.return_value = "chrome.exe (77)"
        self.now = 0
        with self.assertRaisesRegex(RuntimeError, "Запуск остановлен"):
            servers.start_part(self.p, "game", cancelled=lambda: self.now >= 3)
        self.assertEqual((self.spawn.call_count, self.now), (1, 3))

    def test_emergency_stop_marks_only_a_start(self):
        from l2hub import api
        window = api.Api()
        for action, done, want in (("start", False, True), ("restart", False, True), ("start", True, False), ("geodata", False, False)):
            window._job = api.Job("example", action, [])
            window._job.done = done
            with patch.object(api.servers, "kill_all", return_value=[]) as kill, patch.object(api.catalog, "profile", return_value=self.p):
                window.kill("example")
            self.assertEqual((window._job.cancelled, kill.call_count), (want, 1), action)

    def test_busy_port_names_the_program(self):
        self.borrower.return_value = "chrome.exe (77)"
        with self.assertRaisesRegex(RuntimeError, r"Порт 2106 занят: его держит chrome.exe \(77\)"):
            servers.start_part(self.p, "login")
        self.spawn.assert_not_called()

    def test_reuse_live_process_still_waits_for_port(self):
        self.existing.return_value = Mock(pid=54)
        self.ready[7777] = 10
        self.assertEqual(servers.start_part(self.p, "game", note=self.notes.append), 54)
        self.assertEqual(self.now, 10)
        self.assertFalse(self.notes)
        self.spawn.assert_not_called()

    def test_account_companion_pilot_is_opt_in_for_essence_542(self):
        self.ready[7777] = 0
        env_key = servers.ACCOUNT_COMPANION_PILOT
        cases = (("ess_crow", True, "true"), ("ess_crow", None, None), ("classic_tales", True, None))
        with (patch.dict(os.environ, {env_key: "inherited"}),
              patch.object(servers.clientsys, "sync_essence_npc_names")):
            for profile_id, enabled, expected in cases:
                with self.subTest(profile=profile_id, opt_in=enabled):
                    profile = dict(self.p, id=profile_id, accountCompanionPilot=enabled)
                    servers.start_part(profile, "game")
                    self.assertEqual(self.spawn.call_args.kwargs["env"].get(env_key), expected)

    def test_login_uses_bundle_log_suffix(self):
        self.p["type"] = "la2offline"
        self.ready[2106] = 220
        self.writes[100] = self.root / "server/login/log/java0.log.0"
        servers.start_part(self.p, "login", note=self.notes.append)
        self.assertEqual(self.now, 220)
        self.assertIn("219 с", self.notes[-1])

    def test_mariadb_follows_new_error_log(self):
        paths.DB_DIR.mkdir()
        (paths.DB_DIR / "my.ini").touch()
        self.ready[3306] = 105
        self.writes[50] = paths.DB_DIR / "pc.err"
        servers.start_db(self.p, note=self.notes.append)
        self.assertEqual(self.now, 105)
        self.assertIn("104 с", self.notes[-1])

    def test_bundle_database_no_progress(self):
        self.p["type"] = "la2offline"
        self.writes[40] = servers.bundle_db_data(self.p) / "pc.err"
        with self.assertRaisesRegex(RuntimeError, r"3305.*нет изменений 60 с.*\*.err"):
            servers.start_db(self.p)
        self.assertEqual(self.now, 100)

    def test_bundle_database_exits_with_no_log(self):
        self.p["type"] = "la2offline"
        self.proc.poll.return_value = 1
        with self.assertRaisesRegex(RuntimeError, "процесс завершился.*3305"):
            servers.start_db(self.p)
        self.assertEqual(self.now, 0)


class PortBorrowerTest(unittest.TestCase):
    """Настоящие сокеты на своих портах: порты сервера не трогаем."""

    def test_outgoing_connection_is_found_and_listener_is_not(self):
        with socket.create_server(("127.0.0.1", 0)) as far:
            self.assertIsNone(servers.port_borrower(far.getsockname()[1]))
            with socket.create_connection(far.getsockname()) as near:
                self.assertRegex(servers.port_borrower(near.getsockname()[1]), rf"\({os.getpid()}\)$")

    def test_leftovers_do_not_hold_the_port(self):
        at = Mock(port=7777)
        left = [Mock(laddr=at, pid=0, status=psutil.CONN_TIME_WAIT), Mock(laddr=at, pid=None, status=psutil.CONN_ESTABLISHED),
                Mock(laddr=at, pid=os.getpid(), status=psutil.CONN_TIME_WAIT)]
        with patch.object(servers.psutil, "net_connections", return_value=left):
            self.assertIsNone(servers.port_borrower(7777))
