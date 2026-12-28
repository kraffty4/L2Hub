# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Наборы геодаты (geodata.py, geosets.py): запись geodata.json прежнего и нового вида, установка до наборов — набор по
умолчанию, смена набора и возврат на временной папке, отказ при запущенном сервере, копия набора другой хроники."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import geodata, geosets, paths, servers

TABLE = {
    "sources": {
        "arch": {"title": "архив", "url": "https://example.invalid/a.zip", "regions": 3},
        "copy_h5": {"kind": "copy", "title": "копия", "chronicle": "h5", "set": "client"},
    },
    "chronicles": {
        "old": "arch",
        "h5": {"default": "arch", "alternatives": ["client"]},
        "ep": {"default": "arch", "alternatives": ["copy_h5"]},
        "cl": "client",
    },
}


def profile(cid: str) -> dict:
    return {"id": cid, "server": f"servers/{cid}/server", "client": {"path": "", "exe": "l2.exe"}}


class GeodataSets(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        for p in (patch.object(paths, "HOME", self.home), patch.object(paths, "DATA", self.home / "data"),
                  patch.object(geodata, "table", lambda: TABLE),
                  patch.object(servers, "part_process", lambda p, part: None)):
            p.start()
            self.addCleanup(p.stop)
        self.profiles = {}
        loader = patch.object(geosets.catalog, "load_profiles", lambda: self.profiles)
        loader.start()
        self.addCleanup(loader.stop)

    def region_files(self, folder: Path, names, data=b"geo") -> None:
        folder.mkdir(parents=True, exist_ok=True)
        for n in names:
            (folder / f"{n}.l2j").write_bytes(data + n.encode())

    # ---------- geodata.json ----------

    def test_old_and_new_shape_of_chronicle_entry(self):
        self.assertEqual(geodata.chronicle_sets("old"), ("arch", []))
        self.assertEqual(geodata.chronicle_sets("h5"), ("arch", ["client"]))
        self.assertEqual(geodata.chronicle_sets("cl"), ("client", []))
        self.assertEqual(geodata.chronicle_sets("nobody"), (None, []))
        self.assertEqual(geodata.set_source("arch")["kind"], "download")
        self.assertEqual(geodata.set_source("client")["kind"], "client")
        self.assertEqual(geodata.set_source("copy_h5")["kind"], "copy")
        self.assertIsNone(geodata.set_source("nope"))

    def test_real_geodata_json_keeps_todays_defaults(self):
        with patch.object(geodata, "table", lambda: json.loads((paths.PACKAGE / "geodata.json").read_text(encoding="utf-8"))):
            defaults = {cid: geodata.chronicle_sets(cid)[0] for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow")}
            self.assertEqual(defaults, {"ct26_highfive": "l2jgeo_h5", "epilogue": "l2jgeo_h5", "interlude": "l2jgeo_interlude",
                                        "classic_tales": "client", "ess_crow": "client"})
            for cid in defaults:
                for name in (geodata.chronicle_sets(cid)[0], *geodata.chronicle_sets(cid)[1]):
                    self.assertIsNotNone(geodata.set_source(name), f"{cid}: набор {name} не описан в sources")

    # ---------- установка до наборов ----------

    def test_legacy_folder_is_the_default_set_and_active(self):
        p = profile("h5")
        gd = servers.geodata_dir(p)
        self.region_files(gd, ["20_20", "21_21"])
        (gd / "Readme.txt").write_text("mobius", encoding="utf-8")
        self.assertEqual(geodata.active_set(p), "arch")
        self.assertEqual(geodata.source(p)["kind"], "download")
        self.assertEqual(geodata.status(p)["files"], 2)
        rows = {s["name"]: s for s in geosets.sets(p)}
        self.assertTrue(rows["arch"]["active"] and rows["arch"]["default"])
        self.assertEqual(rows["arch"]["regions"], 2)
        self.assertEqual(rows["arch"]["origin"], "до наборов")
        self.assertFalse(rows["client"]["exists"])
        self.assertFalse((gd / geodata.MARKER).exists(), "список наборов ничего не пишет в папку установки")

    # ---------- смена и возврат ----------

    def test_switch_and_switch_back_lose_nothing(self):
        p = profile("h5")
        gd = servers.geodata_dir(p)
        self.region_files(gd, ["20_20", "21_21", "22_22"], b"old")
        (gd / "Readme.txt").write_text("mobius", encoding="utf-8")
        side = geodata.sets_root(p) / "client"
        self.region_files(side, ["20_20", "21_21", "22_22", "23_23"], b"new")
        before = {f.name: f.read_bytes() for f in gd.iterdir()}

        r = geosets.switch(p, "client")
        self.assertEqual((r["changed"], r["from"], r["to"]), (True, "arch", "client"))
        self.assertEqual(geodata.active_set(p), "client")
        self.assertEqual(geodata.source(p)["kind"], "client")
        self.assertEqual((gd / "22_22.l2j").read_bytes(), b"new22_22")
        self.assertEqual(len(list(gd.glob("*.l2j"))), 4)
        parked = geodata.sets_root(p) / "arch"
        self.assertEqual(geodata.read_marker(parked)["set"], "arch")
        self.assertEqual((parked / "Readme.txt").read_text(encoding="utf-8"), "mobius")

        self.assertFalse(geosets.switch(p, "client")["changed"])
        r = geosets.switch(p, "arch")
        self.assertEqual((r["from"], r["to"]), ("client", "arch"))
        self.assertEqual(geodata.active_set(p), "arch")
        after = {f.name: f.read_bytes() for f in gd.iterdir() if f.name != geodata.MARKER}
        self.assertEqual(after, before)
        self.assertEqual(len(list((geodata.sets_root(p) / "client").glob("*.l2j"))), 4)
        log = (geodata.sets_root(p) / geosets.LOG).read_text(encoding="utf-8")
        self.assertIn("arch -> client", log)
        self.assertIn("client -> arch", log)

    def test_switch_refused_while_game_runs(self):
        p = profile("h5")
        gd = servers.geodata_dir(p)
        self.region_files(gd, ["20_20"])
        self.region_files(geodata.sets_root(p) / "client", ["20_20"])
        with patch.object(servers, "part_process", lambda p, part: object() if part == "game" else None):
            with self.assertRaises(RuntimeError):
                geosets.switch(p, "client")
        self.assertEqual(geodata.active_set(p), "arch")
        self.assertFalse((gd / geodata.MARKER).exists())

    def test_switch_refuses_missing_or_incomplete_set(self):
        p = profile("old")
        self.region_files(servers.geodata_dir(p), ["20_20", "21_21", "22_22"])
        with self.assertRaises(RuntimeError):
            geosets.switch(p, "client")  # нет на диске
        p = profile("h5")
        self.region_files(servers.geodata_dir(p), ["20_20"])
        self.region_files(geodata.sets_root(p) / "arch2", ["20_20"])
        geosets.switch(p, "arch2")  # не описан в geodata.json — ждать нечего, переключается
        self.assertEqual(geodata.active_set(p), "arch2")
        self.assertIsNone(geodata.source(p))
        geosets.switch(p, "arch")
        # Неполный набор из архива (ждём 3 региона) — только с force.
        p = profile("ep")
        self.region_files(servers.geodata_dir(p), ["20_20", "21_21", "22_22"])
        (geodata.sets_root(p) / "copy_h5").mkdir(parents=True)
        self.region_files(geodata.sets_root(p) / "copy_h5", ["20_20"])
        self.profiles["h5"] = profile("h5")
        self.region_files(geodata.sets_root(profile("h5")) / "client", ["20_20", "21_21"])
        with self.assertRaises(RuntimeError):
            geosets.switch(p, "copy_h5")
        self.assertEqual(geosets.switch(p, "copy_h5", force=True)["to"], "copy_h5")
        # Карточка «Геодата» видит копию как скачивание: «Докачать» 1 из 2 — берёт недостающее у High Five.
        st = geodata.status(p)
        self.assertEqual((st["set"], st["source"]["kind"], st["files"], st["expected"]), ("copy_h5", "download", 1, 2))

    def test_failed_second_rename_puts_active_set_back(self):
        p = profile("h5")
        gd = servers.geodata_dir(p)
        self.region_files(gd, ["20_20", "21_21", "22_22"])
        self.region_files(geodata.sets_root(p) / "client", ["20_20"])
        real, calls = Path.rename, []

        def flaky(path, target):
            calls.append(path)
            if len(calls) == 2:
                raise PermissionError(32, "busy")
            return real(path, target)

        with patch.object(Path, "rename", flaky), patch.object(geosets, "expected", lambda p, n: None):
            with self.assertRaises(PermissionError):
                geosets.switch(p, "client")
        self.assertEqual(len(list(gd.glob("*.l2j"))), 3)
        self.assertEqual(geodata.active_set(p), "arch")
        self.assertTrue((geodata.sets_root(p) / "client" / "20_20.l2j").is_file())
        self.assertFalse((geodata.read_marker(geodata.sets_root(p) / "client") or {}).get("wasActive"), "активным он так и не стал")

    def test_interrupted_switch_is_recoverable(self):
        p = profile("h5")
        parked = geodata.sets_root(p) / "arch"
        self.region_files(parked, ["20_20"])  # папки геодаты нет: смена оборвалась между двумя переименованиями
        geosets.write_marker(parked, "arch", wasActive=True)
        self.assertIsNone(geodata.active_set(p))
        geosets.switch(p, "arch")
        self.assertEqual(geodata.active_set(p), "arch")

    # ---------- копия набора другой хроники ----------

    def test_copy_set_takes_files_of_other_chronicle(self):
        h5, ep = profile("h5"), profile("ep")
        self.profiles.update(h5=h5, ep=ep)
        self.region_files(servers.geodata_dir(h5), ["20_20"])
        self.region_files(geodata.sets_root(h5) / "client", ["20_20", "21_21"], b"cli")
        self.region_files(servers.geodata_dir(ep), ["20_20"], b"old")
        n = geosets.fetch(ep, "copy_h5")
        self.assertEqual(n, 2)
        side = geodata.sets_root(ep) / "copy_h5"
        self.assertEqual((side / "21_21.l2j").read_bytes(), b"cli21_21")
        self.assertEqual(geodata.read_marker(side)["set"], "copy_h5")
        self.assertEqual((servers.geodata_dir(ep) / "20_20.l2j").read_bytes(), b"old20_20", "активный набор не тронут")
        with self.assertRaises(RuntimeError):
            geosets.fetch(ep, "client")  # у Эпилога такого набора нет

    def test_import_into_side_set(self):
        p = profile("h5")
        self.region_files(servers.geodata_dir(p), ["20_20"])
        src = self.home / "built"
        self.region_files(src, ["20_20", "21_21"], b"cli")
        self.assertEqual(geosets.import_dir(p, "client", src), 2)
        self.assertEqual(geodata.read_marker(geodata.sets_root(p) / "client")["set"], "client")
        self.assertEqual(geodata.active_set(p), "arch")


if __name__ == "__main__":
    unittest.main()
