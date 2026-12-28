# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Файл запуска data/run/<id>.json: остановка сервера не падает, когда файл в этот миг держит другой процесс."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import paths, servers


class RunFileCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.run = Path(temporary.name) / "run"
        patcher = patch.object(paths, "RUN_DIR", self.run)
        patcher.start()
        self.addCleanup(patcher.stop)
        sleeper = patch.object(servers.time, "sleep")
        sleeper.start()
        self.addCleanup(sleeper.stop)

    def test_pids_are_written_and_empty_set_removes_the_file(self):
        servers._write_pids("world", {"game": 10, "login": 0})
        self.assertEqual(servers.read_pids("world"), {"game": 10})
        servers._write_pids("world", {})
        self.assertFalse((self.run / "world.json").exists())
        servers._write_pids("world", {})  # файла уже нет — не ошибка

    def test_busy_file_is_retried(self):
        servers._write_pids("world", {"game": 10})
        real, calls = Path.unlink, []

        def flaky(path, *args, **kwargs):
            calls.append(path)
            if len(calls) < 3:
                raise PermissionError(13, "The process cannot access the file because it is being used by another process")
            return real(path, *args, **kwargs)

        with patch.object(Path, "unlink", flaky):
            servers._write_pids("world", {})
        self.assertEqual(len(calls), 3)
        self.assertFalse((self.run / "world.json").exists())

    def test_file_that_stays_busy_is_emptied_instead_of_failing(self):
        servers._write_pids("world", {"game": 10})

        def busy(path, *args, **kwargs):
            raise PermissionError(13, "The process cannot access the file because it is being used by another process")

        with patch.object(Path, "unlink", busy):
            servers._write_pids("world", {})  # не бросает
        self.assertEqual(servers.read_pids("world"), {})


if __name__ == "__main__":
    unittest.main()
