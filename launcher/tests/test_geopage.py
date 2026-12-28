# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Страница геодаты на маленьком мире. Ядро и API без окна, сети и настоящего сервера."""
import os
import subprocess
import sys
import threading
import time
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import api, backups, catalog, geodata, geosets, geowork, paths, servers

if __package__:
    from . import test_geofix as recipe
else:
    import test_geofix as recipe


class TestGeoPage(unittest.TestCase):
    def setUp(self):
        self.s = recipe.TestRecipe()
        self.addCleanup(self.s.doCleanups)
        self.s.setUp()
        self.p = self.s.p
        self.folder = self.s.converter.parent / "Мои карты"
        self.folder.mkdir()
        for f in self.s.active.glob("*.l2j"):
            (self.folder / f.name).write_bytes(self.s.client)
        self.api = api.Api()
        self.enterContext(patch.object(catalog, "profile", return_value=self.p))
        self.enterContext(patch.object(self.api, "running", return_value=None))

    def wait(self, result, error=""):
        self.assertTrue(result["ok"], result)
        job = self.api._job
        limit = time.monotonic() + 10
        while not job.done and time.monotonic() < limit:
            time.sleep(0.005)
        data = job.as_dict()
        self.assertTrue(data["done"])
        if error:
            self.assertIn(error, data["error"] or "")
        else:
            self.assertIsNone(data["error"])
        return data

    def check(self, ok=True):
        data = self.wait(self.api.geodata_check("test", str(self.folder)))
        self.assertEqual(data["geo"]["report"]["ok"], ok)
        return data

    def assert_original(self):
        self.assertEqual(geodata.active_set(self.p), "base")
        self.assertEqual((self.s.active / "17_10.l2j").read_bytes(), self.s.base)
        self.assertFalse(any(geodata.sets_root(self.p).glob("custom_*")))
        self.assertFalse(any(self.s.cache.glob("*")))

    def test_copy_switch_back_and_recheck(self):
        check = self.check()
        self.assertFalse(self.api.geodata_add("another", check["id"])["ok"])
        self.assertFalse(self.api.geodata_add("test", check["id"] + 1)["ok"])
        job = self.wait(self.api.geodata_add("test", check["id"]))
        name = job["geo"]["name"]
        self.assertEqual(geodata.active_set(self.p), "base")
        copy = geodata.set_dir(self.p, name) / "17_10.l2j"
        self.assertFalse(copy.samefile(self.folder / copy.name))
        (self.folder / copy.name).write_bytes(self.s.base)
        self.assertEqual(copy.read_bytes(), self.s.client)
        self.wait(self.api.geodata_switch("test", name, "wrong"), "изменился")
        self.wait(self.api.geodata_switch("test", name, "base"))
        rows = self.api.geodata_sets("test")["sets"]
        self.assertEqual([r["name"] for r in rows if r["active"]], [name])
        self.wait(self.api.geodata_switch("test", "base", name))
        copy.write_bytes(self.s.base)
        self.wait(self.api.geodata_switch("test", name, "base"), "изменились")
        self.assertEqual(geodata.active_set(self.p), "base")

    def test_recipe_and_rollback(self):
        self.wait(self.api.geodata_get("test", "fixed"))
        fixed = self.api.geodata_sets("test")["sets"][1]
        self.assertEqual(fixed["skipped"], ["17_10"])
        self.assertEqual(fixed["replacements"], ["17_10"])
        self.wait(self.api.geodata_switch("test", "fixed", "base"))
        self.assertFalse(self.api.geodata_get("test", "fixed")["ok"])
        self.s.recipe["result_sha256"] = "changed"
        self.assertTrue(self.api.geodata_sets("test")["sets"][1]["outdated"])
        self.wait(self.api.geodata_switch("test", "base", "fixed"))
        self.wait(self.api.geodata_switch("test", "fixed", "base"), "рецепта")

    def test_other_chronicle(self):
        with patch.object(geodata, "table", return_value={"chronicles": {"test": "client"}, "sources": {}}):
            sets = self.api.geodata_sets("test")["sets"]
            self.assertEqual([r["kind"] for r in sets], ["client"])
            self.assertFalse(self.api.geodata_get("test", "fixed")["ok"])
        with patch.object(geodata, "table", return_value={"chronicles": {}, "sources": {}}):
            self.assertFalse(self.api.geodata_sets("test")["ok"])

    def test_running_login_or_game(self):
        check = self.check()
        for component in ("login", "game"):
            with patch.object(servers, "part_process", side_effect=lambda p, part: part == component):
                self.assertTrue(self.api.geodata_sets("test")["running"])
                for r in [self.api.geodata_get("test", "fixed"), self.api.geodata_get("test"),
                          self.api.geodata_switch("test", "fixed", "base"), self.api.geodata_add("test", check["id"])]:
                    self.assertFalse(r["ok"])
                    self.assertIn("останови", r["error"])
        self.assert_original()

    def test_bad_folder(self):
        (self.folder / "19_21.l2j").rename(self.folder / "99_99.l2j")
        data = self.check(False)
        report = data["geo"]["report"]
        self.assertEqual(report["missing"], ["19_21"])
        self.assertIn("за пределами", report["errors"][0])
        self.assertFalse(self.api.geodata_add("test", data["id"])["ok"])
        self.assert_original()

    def test_incomplete(self):
        (self.folder / "19_21.l2j").rename(self.folder / "skip.txt")
        self.assertEqual(self.check(False)["geo"]["report"]["missing"], ["19_21"])

    def test_junction(self):
        link = self.folder.parent / "alias"
        if os.name == "nt":
            import _winapi
            _winapi.CreateJunction(str(self.folder), str(link))
        else:
            link.symlink_to(self.folder, target_is_directory=True)
        self.wait(self.api.geodata_check("test", str(link)), "Недопустимая")
        self.assert_original()

    def test_modified_after_check(self):
        check = self.check()
        (self.folder / "17_10.l2j").write_bytes(self.s.base)
        self.wait(self.api.geodata_add("test", check["id"]), "изменились")
        self.assert_original()

    def test_disk_full(self):
        check = self.check()
        with patch.object(geosets.shutil, "disk_usage") as usage:
            usage.return_value.free = 1
            self.wait(self.api.geodata_add("test", check["id"]), "места")
        self.assert_original()

    def test_stop_after_first_copy(self):
        check = self.check()
        entered = threading.Event()
        resume = threading.Event()
        copy = geosets.shutil.copyfile

        def pause(src, target):
            copy(src, target)
            entered.set()
            self.assertTrue(resume.wait(5))

        with patch.object(geosets.shutil, "copyfile", pause):
            result = self.api.geodata_add("test", check["id"])
            try:
                self.assertTrue(entered.wait(5))
                self.assertFalse(self.api.cancel_job(check["id"])["ok"])
                self.assertFalse(self.api.geodata_get("test", "fixed")["ok"])
                self.assertTrue(self.api.cancel_job(self.api._job.id)["ok"])
            finally:
                resume.set()
            self.assertTrue(self.wait(result, "остановлено")["cancelled"])
        self.assert_original()

    def test_server_starts_during_copy(self):
        checked = self.check()
        with patch.object(geosets, "game_running", side_effect=[False, False, True]):
            self.wait(self.api.geodata_add("test", checked["id"]), "останови")
        self.assert_original()

    def test_busy_windows_folder(self):
        geosets.fetch(self.p, "fixed")
        rename = Path.rename
        attempts = []

        def transient(src, dest):
            if src == self.s.active:
                attempts.append(dest)
                if len(attempts) == 1:
                    exc = PermissionError("папка занята")
                    exc.winerror = 5
                    raise exc
            return rename(src, dest)

        with patch.object(Path, "rename", transient):
            geosets.page_switch(self.p, "fixed", "base")
        self.assertEqual(len(attempts), 2)
        self.assertEqual(geodata.active_set(self.p), "fixed")

    def test_parked_set_restored_after_failed_switch(self):
        geosets.fetch(self.p, "fixed")
        rename = Path.rename

        def locked(src, dest):
            if src == self.s.target:
                exc = PermissionError("папка занята")
                exc.winerror = 32
                raise exc
            return rename(src, dest)

        with patch.object(Path, "rename", locked), self.assertRaises(PermissionError):
            geosets.page_switch(self.p, "fixed", "base")
        self.assertTrue(self.s.target.is_dir())
        self.assert_original()

    def test_double_failure_can_recover(self):
        geosets.fetch(self.p, "fixed")
        move = geosets._move_folder

        def fail(src, target):
            if target == self.s.active:
                raise PermissionError("занято")
            move(src, target)

        with patch.object(geosets, "_move_folder", fail):
            self.wait(self.api.geodata_switch("test", "fixed", "base"), "прервалась")
        self.assertFalse(self.s.active.exists())
        self.assertEqual(self.api.geodata_sets("test")["restore"], "base")
        self.assertEqual(self.api.geodata_status("test")["restore"], "base")
        self.assertIn("прервалась", self.api.play("test")["error"])
        self.wait(self.api.geodata_get("test", "base"), "прервалась")
        self.wait(self.api.geodata_switch("test", "base", None))
        self.assertIsNone(self.api.geodata_status("test")["restore"])
        self.assert_original()

    def test_start_does_not_clean_broken_cache(self):
        previous = self.s.cache / ("b" * 32) / "previous"
        previous.mkdir(parents=True)
        marker = previous / geodata.MARKER
        marker.write_text("{}", encoding="utf-8")
        with patch.object(geowork, "_recover", side_effect=AssertionError), patch.object(servers, "_start_part", return_value=42):
            for part in ("login", "game"):
                self.assertEqual(servers.start_part(self.p, part), 42)
        status = self.api.geodata_status("test")
        self.assertIn("Не удалось убрать", status["warning"])
        self.assertEqual(self.api.geodata_sets("test")["sets"][0]["warning"], status["warning"])
        self.assertEqual(marker.read_text("utf-8"), "{}")
        self.assertEqual(status["files"], 2)

    def test_start_creates_no_data_or_lock(self):
        missing = {**self.p, "server": "servers/missing/server"}
        data = self.s.active.parent
        before = set(data.iterdir())
        with patch.object(servers, "_start_part", return_value=42):
            for p in (missing, self.p):
                for part in ("login", "game"):
                    self.assertEqual(servers.start_part(p, part), 42)
        self.assertFalse((paths.HOME / "servers/missing").exists())
        self.assertEqual(set(data.iterdir()), before)

    def test_first_start_locks_another_process_without_a_file(self):
        folder = self.s.active.parent
        probe = """from pathlib import Path
import sys
from l2hub import geowork
try:
    with geowork.exclusive(Path(sys.argv[1]), starting=True):
        pass
except geowork.Busy:
    sys.exit(11)
"""
        def run():
            return subprocess.run([sys.executable, "-B", "-c", probe, str(folder)],
                                  cwd=Path(geowork.__file__).parents[1], timeout=15).returncode

        with geosets.start_guard(self.p):
            self.assertEqual(run(), 11)
        self.assertEqual(run(), 0)
        self.assertFalse((folder / ".l2hub-geodata.lock").exists())

    def assert_start_warning(self, message):
        log = paths.DATA / "logs" / "server-start.log"
        with patch.object(servers, "_start_part", return_value=42) as start, self.assertLogs(geosets.__name__, "WARNING") as warnings:
            self.assertEqual(servers.start_part(self.p, "game"), 42)
        start.assert_called_once_with(self.p, "game", None, None)
        self.assertEqual(len(warnings.output), 1)
        lines = log.read_text("utf-8").splitlines()
        self.assertEqual(len(lines), 1)
        self.assertIn(message, lines[0])

    def test_start_data_junction(self):
        folder = self.s.active.parent
        real = folder.rename(folder.with_name("moved"))
        if os.name == "nt":
            import _winapi
            _winapi.CreateJunction(str(real), str(folder))
        else:
            folder.symlink_to(real, target_is_directory=True)
        self.assert_start_warning("Недопустимая")
        # При изменении карт проверка по-прежнему строгая.
        with self.assertRaisesRegex(RuntimeError, "Недопустимая"), geowork.guard(self.p):
            self.fail("Запись через ссылку")

    def test_start_mutex_denied(self):
        with patch.object(geowork, "_directory_lock", side_effect=PermissionError("CreateMutexW\nОтказ доступа")):
            self.assert_start_warning("CreateMutexW Отказ доступа")

    def test_start_recovery_link(self):
        self.s.active.rename(self.s.active.with_name("moved"))
        root = geodata.sets_root(self.p)
        if os.name == "nt":
            import _winapi
            _winapi.CreateJunction(str(self.folder), str(root))
        else:
            root.symlink_to(self.folder, target_is_directory=True)
        self.assert_start_warning("Недопустимая")
        with geowork.guard(self.p):
            pass

    def test_start_still_requires_recovery_without_lock(self):
        geosets.write_marker(self.s.active, "base", wasActive=True, parkedAt=1)
        root = geodata.sets_root(self.p)
        root.mkdir()
        self.s.active.rename(root / "base")
        with patch.object(geowork, "_directory_lock", side_effect=PermissionError), patch.object(servers, "_start_part") as start:
            with self.assertRaisesRegex(geosets.RecoveryRequired, "прервалась"):
                servers.start_part(self.p, "login")
            start.assert_not_called()

    def test_start_does_not_hide_server_failure(self):
        with patch.object(servers, "_start_part", side_effect=RuntimeError("порт занят")) as start:
            with self.assertRaisesRegex(RuntimeError, "порт занят"):
                servers.start_part(self.p, "game")
            start.assert_called_once()

    def test_start_requires_guard(self):
        with geowork.guard(self.p), patch.object(servers, "_start_part") as start:
            self.assertIn("идёт сборка", self.api.play("test")["error"])
            for part in ("login", "game"):
                with self.assertRaisesRegex(RuntimeError, "идёт сборка"):
                    servers.start_part(self.p, part)
            start.assert_not_called()

        def check(*args):
            with self.assertRaises(geowork.Busy), geowork.guard(self.p):
                self.fail("две одновременные операции")
            return 100
        with patch.object(servers, "_start_part", check):
            self.assertEqual(servers.start_part(self.p, "game"), 100)

    def test_junction_parent_and_nested_link(self):
        link = self.folder.parent / "alias"
        real = self.folder.parent / "real"
        real.mkdir()
        self.folder = self.folder.rename(real / self.folder.name)

        def junction(src, dst):
            if os.name == "nt":
                import _winapi
                _winapi.CreateJunction(str(src), str(dst))
            else:
                dst.symlink_to(src, target_is_directory=True)

        junction(real, link)
        self.folder = link / self.folder.name
        name = self.wait(self.api.geodata_add("test", self.check()["id"]))["geo"]["name"]
        mark = geodata.read_marker(geodata.set_dir(self.p, name))
        self.assertEqual(mark["origin"], str(self.folder))
        self.wait(self.api.geodata_add("test", self.check()["id"]), "уже добавлен")
        junction(self.s.active, self.folder / "nested")
        self.wait(self.api.geodata_check("test", str(self.folder)), "есть ссылка")

    def test_remove_custom_only(self):
        name = self.wait(self.api.geodata_add("test", self.check()["id"]))["geo"]["name"]
        folder = geodata.set_dir(self.p, name)
        title, size = self.folder.name, 2 * len(self.s.client)
        def remove(key=name):
            return self.api.geodata_remove("test", key, title, size)
        with patch.object(backups, "to_recycle_bin") as trash:
            for key in ("base", "fixed", "client", "../" + name, "custom_" + "0" * 16):
                self.wait(remove(key), "изменился" if key.endswith("0000") else "неактивную")
            with patch.object(geosets, "game_running", return_value=True):
                self.assertFalse(remove()["ok"])
            self.wait(self.api.geodata_switch("test", name, "base"))
            self.wait(remove(), "неактивную")
            self.wait(self.api.geodata_switch("test", "base", name))
            self.wait(self.api.geodata_remove("test", name, title, size + 1), "изменился")
            with self.assertRaises(geodata.Cancelled):
                geosets.remove_custom(self.p, name, title, size, lambda: True, lambda: 0)
            self.wait(remove(), "видимое окно")
            trash.assert_not_called()
            self.assertTrue(folder.is_dir())
            trash.side_effect = lambda path, owner: path.rename(self.s.converter.parent / "trash")
            with patch.object(self.api, "_recycle_owner", return_value=1234):
                self.wait(remove())
            trash.assert_called_once_with(folder, owner=1234)
        self.assertEqual((self.folder / "17_10.l2j").read_bytes(), self.s.client)
        self.assert_original()

    def test_page_sources(self):
        table = geodata.table()
        table["chronicles"]["test"]["alternatives"] += ["archive", "mirror", "client"]
        table["sources"]["archive"] = dict(title="Архив", regions=1, url="https://example.invalid/test.zip")
        table["sources"]["mirror"] = dict(title="Копия", kind="copy", chronicle="test", set="base")
        archive = paths.HOME / "downloads/geodata/archive-test.zip"
        archive.parent.mkdir(parents=True)
        with zipfile.ZipFile(archive, "w") as z:
            z.writestr("geodata/17_10.l2j", self.s.client)
        self.s.converter.touch()
        def build(client, folder, work, note, cancelled, maps):
            return self.s.build(client, folder, work, note, cancelled, maps or geodata.regions(client), 1)
        with patch.object(geodata.urllib.request, "urlopen", side_effect=AssertionError), \
                patch.object(geodata, "build_dir", build), patch.object(catalog, "load_profiles", return_value={"test": self.p}):
            for key in ("archive", "client", "mirror"):
                self.wait(self.api.geodata_get("test", key))
                dest = geodata.set_dir(self.p, key)
                self.assertEqual((dest / "17_10.l2j").read_bytes(), self.s.base if key == "mirror" else self.s.client)
                self.assertEqual(geodata.read_marker(dest)["set"], key)
        self.assert_original()
