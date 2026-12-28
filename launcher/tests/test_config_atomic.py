# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запись настроек при сбое, блокировке и одновременном чтении сервером."""

import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import configs


class AtomicConfigTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.ini = self.root / "game/config/Custom/PhantomHunters.ini"
        self.ini.parent.mkdir(parents=True)
        self.backup = self.root / "backups"
        self.raw = "# мир\r\nHuntersMax = 300\r\nHunterClans = False\r\n".encode("utf-8-sig")
        self.ini.write_bytes(self.raw)

    def save(self):
        return configs.save_edits(self.root, self.backup, [
            dict(part="game", file=self.ini.name, key="HunterClans", value="True")])

    def check(self, changed):
        self.assertEqual(self.ini.read_bytes(), self.raw.replace(b"False", b"True") if changed else self.raw)
        self.assertEqual([p.read_bytes() for p in self.backup.rglob(self.ini.name)], [self.raw])
        self.assertEqual(list(self.ini.parent.iterdir()), [self.ini])

    def test_interrupted_write(self):
        def broken(fd):
            self.assertEqual(self.ini.read_bytes(), self.raw)
            os.ftruncate(fd, 5)
            raise OSError("Сбой записи")

        with patch.object(configs.os, "fsync", side_effect=broken):
            with self.assertRaisesRegex(OSError, "Сбой записи"):
                self.save()
        self.check(False)

    def test_replace_denied(self):
        exc = PermissionError("Конфиг занят")
        exc.winerror = 32
        with patch.object(configs.os, "replace", side_effect=exc) as move, patch.object(configs.time, "sleep") as wait:
            with self.assertRaises(PermissionError):
                self.save()
        self.assertEqual(move.call_count, 4)
        self.assertEqual(wait.call_count, 3)
        self.check(False)

    def test_same_directory(self):
        replace = os.replace

        def observe(src, dst):
            self.assertEqual(Path(src).parent, self.ini.resolve().parent)
            self.assertEqual(Path(src).read_bytes(), self.raw.replace(b"False", b"True"))
            self.assertEqual(self.ini.read_bytes(), self.raw)
            replace(src, dst)

        with patch.object(configs.os, "replace", side_effect=observe) as move:
            self.save()
        move.assert_called_once()
        self.check(True)

    @unittest.skipUnless(os.name == "nt", "Блокировка переименования на Windows")
    def test_windows_reader(self):
        with self.ini.open("rb") as reader:
            def release(_delay):
                self.assertEqual(reader.read(), self.raw)
                reader.close()

            with patch.object(configs.time, "sleep", side_effect=release) as wait:
                self.save()
            wait.assert_called_once()
        self.check(True)
