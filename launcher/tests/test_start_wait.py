"""Запуск с медленным диском: часы, процессы и таблица сокетов подставные, журналы настоящие. Что слушает порты на самом
компьютере (живой мир автора, чужая база), на итог не влияет."""

import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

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
        self.now = 0
        self.ready = {}
        self.writes = {}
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
                log.write(b"loading\n")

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
