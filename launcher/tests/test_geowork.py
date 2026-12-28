# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сбой при восстановлении не должен скрывать список, журнал или исходную ошибку."""
import io
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from l2hub import cli, geodata, geosets, geowork

if __package__:
    from . import test_geofix as recipe
else:
    import test_geofix as recipe


class TestGeowork(unittest.TestCase):
    def setUp(self):
        sample = recipe.TestRecipe()
        self.addCleanup(sample.doCleanups)
        sample.setUp()
        self.sample = sample
        self.p = sample.p
        self.work = sample.cache / ("b" * 32)
        sample.cache.mkdir()

    def blocked(self, path, reason):
        status = geodata.status(self.p)
        self.assertEqual(status["files"], 2)
        rows = geosets.sets(self.p)
        self.assertEqual([r["name"] for r in rows], ["base", "fixed"])
        self.assertEqual(rows[0]["warning"], status["warning"])
        stream = io.StringIO()
        with redirect_stdout(stream):
            self.assertEqual(cli.geodata_command(self.p, None, [], False, None), 0)
        self.assertEqual(stream.getvalue().count(status["warning"]), 1)
        self.assertIn(str(path), status["warning"])
        self.assertIn(reason, status["warning"])
        for action in (geosets.switch, geosets.fetch):
            with self.assertRaisesRegex(RuntimeError, reason):
                action(self.p, "fixed")
        self.assertEqual(geodata.active_set(self.p), "base")

    def test_cleanup_retry(self):
        self.work.mkdir()
        with patch.object(geowork.shutil, "rmtree", side_effect=PermissionError("занято")):
            self.blocked(self.work, "занято")
        self.assertNotIn("warning", geodata.status(self.p))
        self.assertFalse(self.work.exists())

    def test_non_directory(self):
        self.work.touch()
        self.blocked(self.work, "Недопустимая")
        self.assertTrue(self.work.is_file())

    def test_bad_previous(self):
        folder = self.work / "previous"
        folder.mkdir(parents=True)
        marker = folder / geodata.MARKER
        marker.write_text("{}", encoding="utf-8")
        self.blocked(self.work, "Недопустимое имя")
        self.assertTrue(marker.exists())

    def test_bad_destination(self):
        geosets.fetch(self.p, "fixed")
        self.work.mkdir()
        self.sample.target.rename(self.work / "previous")
        self.sample.target.mkdir()
        marker = self.sample.target / geodata.MARKER
        marker.write_text("[1]", encoding="utf-8")
        self.blocked(marker, "Повреждена метка")
        self.assertTrue((self.work / "previous" / "17_10.l2j").exists())

    def test_does_not_lock_for_unrelated_content(self):
        self.work.mkdir()
        (self.work / "other.txt").touch()
        (self.sample.cache / "manual").mkdir()
        with patch.object(geowork, "guard", side_effect=AssertionError):
            self.assertNotIn("warning", geodata.status(self.p))
            self.assertEqual(len(geosets.sets(self.p)), 2)
        geosets.fetch(self.p, "fixed")
        self.assertTrue((self.work / "other.txt").exists())

    def test_preserves_primary_failure(self):
        self.sample.recipe["cells"]["19_21"]["sha256"] = "wrong"
        notes = []
        with patch.object(geowork.shutil, "rmtree", side_effect=PermissionError("занято")):
            with self.assertRaisesRegex(RuntimeError, "Контрольная сумма региона 19_21") as error:
                geosets.fetch(self.p, "fixed", note=notes.append)
        self.assertIn("занято", notes[-1])
        self.assertEqual(error.exception.__notes__, [notes[-1]])
        self.assertFalse(self.sample.target.exists())

    def failed_job(self):
        self.sample.converter.touch()
        with patch.object(geodata.subprocess, "Popen") as proc:
            proc.return_value.poll.return_value = 1
            with self.assertRaisesRegex(RuntimeError, "Не построено регионов: 1 из 1") as error:
                geosets.fetch(self.p, "fixed")
        folder = Path(str(error.exception).split(" — ")[-1])
        geodata.status(self.p)
        self.assertEqual(len(list(folder.glob("*/run.log"))), 1)
        self.assertEqual(len(list(folder.glob("*/request.json"))), 1)
        self.assertFalse(self.sample.target.exists())
        return folder

    def test_converter_logs(self):
        folder = self.failed_job()
        self.assertEqual(folder.parent, self.sample.active.parents[1] / "log")
        self.assertEqual(list(self.sample.cache.iterdir()), [])

    def test_converter_logs_locked(self):
        with patch.object(Path, "rename", side_effect=PermissionError("занято")):
            folder = self.failed_job()
        self.assertTrue((folder.parent / "keep-logs.txt").exists())
        self.assertNotIn("warning", geodata.status(self.p))
