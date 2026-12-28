# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Порт закрывается раньше, чем InnoDB отпускает файлы базы."""
from unittest import TestCase
from unittest.mock import patch

import psutil

from l2hub import paths, servers


class DbStopWaitTest(TestCase):
    def setUp(self):
        for key in ("db_running", "listeners", "process", "_no_window", "wait_port"):
            obj = patch.object(servers, key)
            setattr(self, key, obj.start())
            self.addCleanup(obj.stop)
        self.db_running.return_value = True
        # Порт держит наша база: чужую stop_db не гасит вовсе (1.3.9, test_db_port_holder.ForeignDbGuardTest).
        obj = patch.object(servers, "foreign_db", return_value=None)
        obj.start()
        self.addCleanup(obj.stop)
        self.listeners.return_value = [("127.0.0.1", 54)]
        self.wait_port.return_value = True

    def test_waits_for_original_process_after_tcp_close(self):
        db = self.process.return_value
        events = []
        self.process.side_effect = lambda *args: events.append("pid") or db
        self._no_window.side_effect = lambda *a, **kw: events.append("shutdown")
        self.wait_port.side_effect = lambda *a, **kw: events.append("closed") or True
        db.wait.side_effect = lambda **kw: events.append("exit")
        with patch.object(servers.time, "monotonic", side_effect=[10, 13]):
            servers.stop_db()
        self.process.assert_called_once_with(54, paths.MARIA_BIN / "mariadbd.exe")
        self.wait_port.assert_called_once_with(3306, 30, closed=True)
        db.wait.assert_called_once_with(timeout=27)
        self.assertEqual(events, ["pid", "shutdown", "closed", "exit"])

    def test_already_exited(self):
        self.process.return_value.wait.side_effect = psutil.NoSuchProcess(54)
        servers.stop_db()

    def test_timeout_does_not_kill(self):
        db = self.process.return_value
        db.wait.side_effect = psutil.TimeoutExpired(30, pid=54)
        with self.assertRaisesRegex(RuntimeError, "MariaDB"):
            servers.stop_db()
        db.kill.assert_not_called()
        db.terminate.assert_not_called()

    def test_unknown_pid_preserves_port_check(self):
        self.process.return_value = None
        servers.stop_db()
        self.wait_port.assert_called_once_with(3306, 30, closed=True)

    def test_bundle_keeps_its_own_stop(self):
        p = {"id": "example"}
        with patch.object(servers, "own_db", return_value=True), patch.object(servers, "_stop_bundle_db") as stop:
            servers.stop_db(p)
        stop.assert_called_once_with(p)
        self.process.assert_not_called()
