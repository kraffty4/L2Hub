# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сборка в отдельной папке и откат на синтетических регионах."""
import hashlib
import io
import json
import os
from contextlib import redirect_stdout
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, catalog, cli, geodata, geosets, geofix, geowork, paths, servers
from l2hub.geocells import Region


def sha(data):
    return hashlib.sha256(data).hexdigest()


class TestRecipe(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        self.base = b"\0\0\0" * 65536
        self.client = b"\0\10\0" * 65536
        self.edit = b"\1\21\0" + b"\17\0" * 63 + self.base[3:]
        self.p = {"id": "test", "server": "servers/test/server", "client": {"path": str(home / "game")}}
        self.name = "fixed"
        self.converter = home / "tool"
        (home / "game/Maps").mkdir(parents=True)
        (home / "game/Maps/17_10.unr").touch()
        self.recipe = {
            "base": "base",
            "base_sha256": geofix._manifest({"17_10": sha(self.base), "19_21": sha(self.base)}),
            "result_sha256": geofix._manifest({"17_10": sha(self.client), "19_21": sha(self.edit)}),
            "client": {"17_10": {"reason": "арены", "evidence": "test", "sha256": sha(self.client)}},
            "cells": {"19_21": {"sha256": sha(self.edit), "edits": [
                dict(block=0, cell=0, layer=0, before=[0, 15], after=[8, 1], reason="тест", evidence="test")
            ]}},
        }
        table = {"chronicles": {"test": {"default": "base", "alternatives": ["fixed"]}},
                 "sources": {"base": {"title": "База", "regions": 2}, "fixed": {"title": "Тест", "kind": "recipe", "recipe": self.recipe, "regions": 2}}}
        for ctx in (patch.object(paths, "HOME", home), patch.object(paths, "DATA", home / "data"),
                    patch.object(geodata, "EXE", self.converter), patch.object(geodata, "table", lambda: table),
                    patch.object(servers, "part_process", lambda *_: None)):
            ctx.start()
            self.addCleanup(ctx.stop)
        self.active = servers.geodata_dir(self.p)
        self.active.mkdir(parents=True)
        for region in ["17_10", "19_21"]:
            (self.active / (region + ".l2j")).write_bytes(self.base)
        self.target = geodata.set_dir(self.p, self.name)

    def build(self, client, folder, work, note, cancelled, maps, n_jobs):
        self.assertEqual(maps, ["17_10"])
        self.assertEqual(n_jobs, 1)
        folder.mkdir()
        (folder / "17_10.l2j").write_bytes(self.client)
        return 1

    def test_missing_converter_keeps_cell_edits(self):
        notes = []
        with patch.object(geodata, "build_dir", side_effect=AssertionError):
            geosets.fetch(self.p, self.name, notes.append)
        self.assertIn("17_10", notes[0])
        self.assertEqual((self.target / "17_10.l2j").read_bytes(), self.base)
        self.assertEqual(Region.read(self.target / "19_21.l2j").cell(0, 0, 0), (8, 1))
        self.assertEqual((self.active / "19_21.l2j").read_bytes(), self.base)
        self.assertEqual(geodata.read_marker(self.target)["skipped"], ["17_10"])
        self.assertIsNone(geodata.read_marker(self.active))

    def test_upgrade_switch_and_rollback(self):
        geosets.fetch(self.p, self.name)
        self.converter.touch()
        with patch.object(geodata, "build_dir", self.build):
            self.assertEqual(geosets.fetch(self.p, self.name), 2)
        self.assertEqual(geodata.read_marker(self.target)["skipped"], [])
        self.assertEqual(geosets.switch(self.p, self.name)["from"], "base")
        self.assertEqual((self.active / "17_10.l2j").read_bytes(), self.client)
        with self.assertRaises(RuntimeError):
            geosets.fetch(self.p, self.name)
        self.assertEqual(geosets.switch(self.p, "base")["from"], self.name)
        self.assertEqual((self.active / "17_10.l2j").read_bytes(), self.base)
        self.assertEqual((self.active / "19_21.l2j").read_bytes(), self.base)
        with patch.object(geodata, "EXE", self.converter.with_suffix(".missing")), self.assertRaises(RuntimeError):
            geosets.fetch(self.p, self.name)
        self.assertEqual((self.target / "17_10.l2j").read_bytes(), self.client)

    def test_client_mismatch_keeps_original_and_edits(self):
        self.converter.touch()
        self.recipe["client"]["17_10"]["sha256"] = sha(self.base)
        with patch.object(geodata, "build_dir", self.build):
            geosets.fetch(self.p, self.name)
        row = next(s for s in geosets.sets(self.p) if s["name"] == self.name)
        self.assertEqual(row["skipped"], ["17_10"])
        self.assertIn("карта клиента отличается", row["reasons"]["17_10"])
        self.assertFalse(row["outdated"])
        self.assertEqual(geodata.read_marker(self.target)["replaced"], [])
        self.assertEqual((self.target / "17_10.l2j").read_bytes(), self.base)
        self.assertEqual((self.target / "19_21.l2j").read_bytes(), self.edit)
        geosets.switch(self.p, self.name)
        self.assertEqual(geodata.status(self.p)["skipped"], ["17_10"])

    def test_wrong_base(self):
        (self.active / "17_10.l2j").write_bytes(self.client)
        with self.assertRaises(RuntimeError):
            geosets.fetch(self.p, self.name)
        self.assertFalse(self.target.exists())

    def test_scan_directory(self):
        (self.target.parent / "elsewhere").mkdir(parents=True)
        folder = self.target.parent / "elsewhere"
        (folder / "19_21.l2j").write_bytes(self.base)
        (folder / "20_21.l2j").write_bytes(self.base[:-1])
        (folder / "x.l2j").touch()
        (folder / "other.ini").write_text("ignored")
        result = geofix.inspect_set(folder, ["17_10", "19_21"])
        self.assertFalse(result["ok"])
        self.assertEqual(result["valid"], 1)
        self.assertEqual(result["missing"], ["17_10"])
        self.assertEqual(result["extra"], ["20_21"])
        self.assertEqual(len(result["errors"]), 2)
        self.assertIsNone(result["sha256"])
        with self.assertRaises(geodata.Cancelled):
            geofix.inspect_set(folder, cancelled=lambda: True)

    def test_tampering_after_rollback_blocks_activation(self):
        geosets.fetch(self.p, self.name)
        geosets.switch(self.p, self.name)
        geosets.switch(self.p, "base")
        (self.target / "19_21.l2j").write_bytes(self.client)
        with self.assertRaises(RuntimeError):
            geosets.switch(self.p, self.name, force=True)
        self.assertEqual((self.active / "19_21.l2j").read_bytes(), self.base)

    @property
    def cache(self):
        return self.active.parent / "geodata_build"

    def test_cleanup_on_copy_rebuild_failure_and_cancel(self):
        with patch("os.link", side_effect=OSError("нет ссылок")):
            for _ in range(2):
                geosets.fetch(self.p, self.name)
                self.assertFalse((self.target / "17_10.l2j").samefile(self.active / "17_10.l2j"))
                self.assertEqual(list(self.cache.iterdir()), [])
        marker = geodata.read_marker(self.target)
        self.recipe["cells"]["19_21"]["sha256"] = "broken"
        with self.assertRaisesRegex(RuntimeError, "19_21"):
            geosets.fetch(self.p, self.name)
        self.assertEqual(list(self.cache.iterdir()), [])
        with self.assertRaises(geodata.Cancelled):
            geosets.fetch(self.p, self.name, cancelled=lambda: any(self.cache.glob("*/*/*.l2j")))
        self.assertEqual(list(self.cache.iterdir()), [])
        self.assertEqual(geodata.read_marker(self.target), marker)

    def test_exception_in_publish_rolls_back(self):
        geosets.fetch(self.p, self.name)
        old = geodata.read_marker(self.target)
        original = Path.rename

        def interrupt(path, dest):
            if path.parent.parent == self.cache and path.name == self.name:
                raise OSError("сбой публикации")
            return original(path, dest)

        with patch.object(Path, "rename", interrupt), self.assertRaisesRegex(OSError, "сбой публикации"):
            geosets.fetch(self.p, self.name)
        self.assertEqual(geodata.read_marker(self.target), old)
        self.assertEqual(list(self.cache.iterdir()), [])

    def test_recover_previous_and_remove_abandoned_work(self):
        geosets.fetch(self.p, self.name)
        work = self.cache / ("1" * 32)
        (work / self.name).mkdir(parents=True)
        (work / self.name / "17_10.l2j").write_bytes(b"broken")
        self.target.rename(work / "previous")
        orphan = self.cache / ("a" * 32) / "client"
        orphan.mkdir(parents=True)
        (orphan / "17_10.l2j").write_bytes(b"interrupted")
        unrelated = self.cache / ("b" * 32)
        unrelated.mkdir()
        (unrelated / "keep.txt").touch()
        rows = geosets.sets(self.p)
        self.assertTrue(next(r["exists"] for r in rows if r["name"] == self.name))
        self.assertEqual(list(self.cache.iterdir()), [unrelated])
        self.assertTrue((unrelated / "keep.txt").exists())
        geosets.switch(self.p, self.name)
        self.assertEqual((self.active / "19_21.l2j").read_bytes(), self.edit)

    def test_restart_recovers_prior_to_status(self):
        geosets.fetch(self.p, self.name)
        work = self.cache / ("2" * 32)
        work.mkdir()
        self.target.rename(work / "previous")
        self.assertEqual(geodata.status(self.p)["set"], "base")
        self.assertTrue(self.target.is_dir())
        self.assertFalse(work.exists())

    def test_old_partial_requires_rebuild_after_recipe_change(self):
        geosets.fetch(self.p, self.name)
        self.recipe["result_sha256"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "текущего рецепта"):
            geosets.switch(self.p, self.name)
        geosets.fetch(self.p, self.name)
        self.assertTrue(geosets.switch(self.p, self.name)["changed"])

    def test_parallel_build_is_not_collected(self):
        with geowork.guard(self.p), geowork.staging(self.p) as work:
            with self.assertRaisesRegex(RuntimeError, "уже выполняется"):
                geosets.fetch(self.p, self.name)
            geosets.sets(self.p)
            self.assertTrue(work.is_dir())
        self.assertFalse(work.exists())

    def test_status_api_and_changed_recipe(self):
        self.converter.touch()
        with patch.object(geodata, "build_dir", self.build):
            geosets.fetch(self.p, self.name)
        geosets.switch(self.p, self.name)
        expected = self.recipe["result_sha256"]
        self.recipe["result_sha256"] = "0" * 64
        with patch.object(catalog, "profile", return_value=self.p), patch.object(geodata, "jobs", side_effect=AssertionError):
            status = api.Api.geodata_status(None, "test")
            self.assertEqual(status["expected"], 2)
            self.assertEqual(status["source"]["kind"], "recipe")
            self.assertTrue(status["outdated"])
            self.assertFalse(set(status) & {"jobs", "client", "minutes", "tool"})
            with patch.object(geodata, "build", side_effect=AssertionError):
                self.assertFalse(api.Api.geodata_get(None, "test")["ok"])
            with self.assertRaisesRegex(RuntimeError, "по рецепту"):
                geodata.build(self.p)
        geosets.switch(self.p, "base")
        with self.assertRaisesRegex(RuntimeError, "текущего рецепта"):
            geosets.switch(self.p, self.name, force=True)
        with patch.object(geodata, "EXE", self.converter.with_suffix(".missing")):
            geosets.fetch(self.p, self.name)
        geosets.switch(self.p, self.name)
        self.assertFalse(geodata.status(self.p)["outdated"])
        self.assertEqual(geodata.status(self.p)["skipped"], ["17_10"])
        self.recipe["result_sha256"] = expected
        self.assertTrue(geodata.status(self.p)["outdated"])

    def test_folder_and_large_file(self):
        folder = self.active.parent / "external"
        self.assertFalse(geofix.inspect_set(folder)["ok"])
        folder.mkdir()
        (folder / "99_99.l2j").write_bytes(self.base)
        report = geofix.inspect_set(folder)
        self.assertFalse(report["ok"])
        self.assertEqual(report["valid"], 0)
        self.assertIn("за пределами", report["errors"][0])
        with (folder / "17_10.l2j").open("wb") as f:
            f.truncate(65 * 1024 * 1024)
        with patch.object(Path, "open", side_effect=AssertionError):
            report = geofix.inspect_set(folder)
        self.assertFalse(report["ok"])
        self.assertIn("64 МиБ", report["errors"][0])

    def test_junction(self):
        link = self.active.parent / "junction"
        if os.name == "nt":
            import _winapi
            _winapi.CreateJunction(str(self.active), str(link))
        else:
            link.symlink_to(self.active, target_is_directory=True)
        report = geofix.inspect_set(link)
        self.assertFalse(report["ok"])
        self.assertIn("точек соединения", report["errors"][0])
        self.assertEqual(report["valid"], 0)

    def test_cli_check_and_list(self):
        geosets.fetch(self.p, self.name)
        with redirect_stdout(io.StringIO()) as output:
            self.assertEqual(cli.geodata_command(self.p, "check", [str(self.target)], False, None), 0)
        result = json.loads(output.getvalue())
        self.assertEqual((result["expected"], result["valid"]), (2, 2))
        with redirect_stdout(io.StringIO()) as output:
            self.assertEqual(cli.geodata_command(self.p, None, [], False, None), 0)
        self.assertIn("частично", output.getvalue())
        self.assertIn("17_10", output.getvalue())
        with redirect_stdout(io.StringIO()) as output:
            self.assertEqual(cli.geodata_command(self.p, "check", [str(self.active / "absent")], False, None), 1)
        self.assertFalse(json.loads(output.getvalue())["ok"])

    def test_cancel_or_import_cannot_publish(self):
        with self.assertRaises(geodata.Cancelled):
            geosets.fetch(self.p, self.name, cancelled=lambda: True)
        with self.assertRaises(RuntimeError):
            geosets.import_dir(self.p, self.name, self.active)
        self.assertFalse(self.target.exists())
