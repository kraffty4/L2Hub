# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Штатная остановка и авария игры на подставных процессах, без Java и портов."""
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import psutil

from l2hub import gameexit, paths, servers

CID = "sample"
CRASH = "EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x123, pid=42, tid=100"


class GameExitTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.multiple(paths, HOME=self.root, RUN_DIR=self.root / "run"))
        self.p = {"id": CID, "server": "world", "type": "mobius"}
        self.log = servers.log_file(self.p, "game")
        self.log.parent.mkdir(parents=True)
        self.live = {}
        self.enterContext(patch.object(gameexit.psutil, "Process", side_effect=self.process))
        self.proc = self.start(42)

    def process(self, pid):
        if pid not in self.live:
            raise psutil.NoSuchProcess(pid)
        return self.live[pid]

    def start(self, pid):
        proc = self.live[pid] = Mock(pid=pid)
        proc.create_time.return_value = time.time() - 1
        proc.is_running.return_value = True
        proc.kill.side_effect = lambda: self.live.pop(pid)
        gameexit.started(CID, pid, self.log)
        return proc

    def file(self, pid=42, part="game", age=0, line=CRASH):
        path = self.root / "world" / part / f"hs_err_pid{pid}.log"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"# A fatal error has been detected by the Java Runtime Environment:\n#\n#  {line}\n", encoding="utf-8")
        os.utime(path, (time.time() - age, time.time() - age))
        return path

    def test_crash_and_following_success_have_separate_state(self):
        self.file()
        self.file(99, line="SIGBUS")
        self.assertIsNone(gameexit.check(CID, self.log))  # номер порта здесь вообще не участвует
        self.live.clear()
        first = gameexit.check(CID, self.log)
        self.assertEqual(first["reason"], CRASH)
        self.assertEqual(first["pid"], 42)
        self.assertEqual(first, gameexit.check(CID, self.log))
        self.start(47)
        self.assertIsNone(gameexit.check(CID, self.log))
        self.assertEqual(gameexit.check(CID, self.log, history=True), first)

    def test_stop_restart_and_kill_only_match_their_process(self):
        with (patch.object(servers, "part_process", side_effect=lambda p, part: self.live.get(42) if part == "game" else None),
              patch.object(servers, "graceful_stop", side_effect=self.stop)):
            self.assertEqual(servers.stop_part(self.p, "game"), "graceful")
        self.assertIsNone(gameexit.check(CID, self.log, history=True))
        self.start(43)
        self.live.clear()  # авария следующего запуска сразу после перезапуска
        last = gameexit.check(CID, self.log)
        self.assertEqual(last["pid"], 43)
        self.assertEqual(last["reason"], "")
        self.start(44)
        with patch.object(servers, "part_process", side_effect=lambda p, part: self.live.get(44) if part == "game" else None):
            self.assertEqual(servers.kill_all(self.p), ["game"])
        self.assertIsNone(gameexit.check(CID, self.log))
        self.assertEqual(gameexit.check(CID, self.log, history=True), last)

    def stop(self, proc, timeout):
        self.live.pop(proc.pid)
        self.assertIsNone(gameexit.check(CID, self.log))  # опрос трея посередине остановки
        return "graceful"

    def test_normal_shutdown_and_old_shutdown_line(self):
        marker = "The server has been successfully shut down in 2seconds.\n"
        self.log.write_text(marker, encoding="utf-8")
        self.live.clear()
        self.assertIsNone(gameexit.check(CID, self.log, history=True))
        self.start(68)
        with self.log.open("a", encoding="utf-8") as f:
            f.write("GameServer: Server loaded in 31 seconds.\nThread Pool Manager: Manager has been shut down(11ms).\n")
        self.live.clear()
        self.assertEqual(gameexit.check(CID, self.log)["pid"], 68)

    def test_wrong_pid_stale_file_and_login_are_ignored(self):
        self.file(age=600)
        self.file(43)
        self.file(part="login")
        self.live.clear()
        self.assertEqual(gameexit.check(CID, self.log)["reason"], "")
        self.start(44)
        self.file(44, line=CRASH)
        self.live.clear()
        self.assertEqual(gameexit.check(CID, self.log)["reason"], "")

    def test_reused_pid_and_temporarily_inaccessible_process(self):
        with patch.object(gameexit.psutil, "Process", side_effect=psutil.AccessDenied(42)):
            self.assertIsNone(gameexit.check(CID, self.log))
        self.live[42].create_time.return_value += 1
        self.assertEqual(gameexit.check(CID, self.log)["pid"], 42)

    def test_failed_stop_does_not_hide_later_crash(self):
        with self.assertRaises(PermissionError), gameexit.stopping(CID, self.proc, self.log):
            raise PermissionError()
        self.live.clear()
        self.assertEqual(gameexit.check(CID, self.log)["pid"], 42)

    def test_two_starts_between_checks_keep_the_last_crash(self):
        self.file()
        self.live.clear()
        self.start(66)
        self.assertIsNone(gameexit.check(CID, self.log))
        self.assertEqual(gameexit.check(CID, self.log, history=True)["reason"], CRASH)

    def test_shutdown_countdown_and_log_rotation(self):
        self.log.write_bytes(b"initial log\n" * 100)
        self.start(52)
        self.log.rename(self.log.with_name("java1.log"))
        self.log.write_bytes(b"2026.12.30 14:00:00,100\tWARNING\t51\torg.l2jmobius.gameserver.Shutdown\t"
                             b"GM shutdown countdown is over. restarting NOW!\r\n")
        self.live.clear()
        self.assertIsNone(gameexit.check(CID, self.log, history=True))
        self.start(53)
        self.log.write_bytes(b"GM shutdown countdown is over. shutting down NOW!\r\n")
        self.live.clear()
        self.assertIsNone(gameexit.check(CID, self.log, history=True))

    def test_words_in_chat_or_database_log_are_not_a_successful_shutdown(self):
        self.log.write_bytes(b"Chat: The server has been successfully shut down in 1seconds.\n"
                             b"Database Factory: Database connection has been shut down(10ms).\n")
        self.live.clear()
        self.assertEqual(gameexit.check(CID, self.log)["pid"], 42)

    def test_stop_before_the_window_first_observes_an_existing_server(self):
        # Чужой сеанс лаунчера закрыл окно задолго до нашей первой проверки.
        self.proc.pid = 91
        self.live = {91: self.proc}

        def stop(proc, timeout):
            gameexit.started(CID, proc.pid, self.log)  # опрос окна в процессе штатного выхода
            self.live.clear()
            return "graceful"

        with (patch.object(servers, "part_process", return_value=self.proc),
              patch.object(servers, "graceful_stop", side_effect=stop)):
            servers.stop_part(self.p, "game")
        self.assertIsNone(gameexit.check(CID, self.log))

    def test_instant_exit_before_process_query(self):
        self.live.clear()
        self.p["ports"] = {"game": 12345}

        def new(*args, **kwargs):
            self.file(71, line="STATUS_HEAP_CORRUPTION, pid=71, tid=12")
            return Mock(pid=71)

        with (patch.object(servers, "_hidden_console", side_effect=new),
              patch.object(servers, "_part_command", return_value=[]),
              patch.object(servers, "_wait_start", side_effect=RuntimeError)):
            with self.assertRaises(RuntimeError):
                servers._spawn_part(self.p, "game", self.log.parent.parent)
        event = gameexit.check(CID, self.log)
        self.assertEqual(event["pid"], 71)
        self.assertIn("STATUS_HEAP_CORRUPTION", event["reason"])

    def test_blocking_stop_that_left_game_alive_does_not_mask_a_future_crash(self):
        with (patch.object(servers, "part_process", return_value=self.proc),
              patch.object(servers, "graceful_stop", return_value="killed")):
            servers.stop_part(self.p, "game")
        self.assertIsNone(gameexit.check(CID, self.log))
        self.live.clear()
        self.assertEqual(gameexit.check(CID, self.log)["pid"], 42)
