# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Безопасная смена наборов геодаты. Только временные папки, сервер и клиент не нужны."""

import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import geodata, geosets, servers


class GeosetValidation(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.gd = self.home / "geodata"
        self.p = {"id": "h5", "client": {"path": str(self.home / "game")}}
        self.enterContext(patch.object(servers, "geodata_dir", return_value=self.gd))
        self.enterContext(patch.object(geosets, "game_running", return_value=False))
        self.enterContext(patch.object(geodata, "table", return_value={
            "chronicles": {"h5": {"default": "arch", "alternatives": ["client"]}},
            "sources": {"arch": {"regions": 3}},
        }))
        self.root = geodata.sets_root(self.p)
        self.target = self.root / "client"
        self.gd.mkdir()
        (self.gd / "20_20.l2j").write_bytes(b"old")
        self.target.mkdir(parents=True)
        (self.target / "20_20.l2j").write_bytes(b"new")

    def rejected(self, name="client", force=True, reason="."):
        # Даже при --force ни одной записи и ни одного переименования до завершения проверок.
        with (patch.object(Path, "rename") as rename, patch.object(geosets, "write_marker") as marker,
              patch.object(geosets, "_log") as log):
            with self.assertRaisesRegex(RuntimeError, reason):
                geosets.switch(self.p, name, force=force)
            rename.assert_not_called()
            marker.assert_not_called()
            log.assert_not_called()

    def test_cli_and_active_names(self):
        marker = self.gd / geodata.MARKER
        for name in ("", ".", "..", "a/b", r"a\b", "../other", r"..\other", str(self.home),
                     "C:relative", r"\\host\share", "AUX", "con .txt", "Lpt9", "com¹.ext", "NUL",
                     "prn", "conout$", "a.", "a ", "a\x00b", "a\nb", "a:b", "a*b", "a?", "<a>",
                     'a"', "a|b", "SWITCH.LOG", "a" * 256):
            with self.subTest(name=name):
                marker.write_text('{"set": "arch"}', encoding="utf-8")
                self.rejected(name, reason="имя")
                marker.write_text(json.dumps({"set": name}), encoding="utf-8")
                self.rejected(reason="имя")

    def test_malformed_marker_is_not_legacy(self):
        for folder in (self.gd, self.target):
            marker = folder / geodata.MARKER
            for raw in ("{", "null", "[]", '"arch"', "{}", '{"set": 0}', '{"set": ["x"]}',
                        '{"set":"../outside"}', '{"set":"client","wasActive":"false"}'):
                with self.subTest(folder=folder, raw=raw):
                    marker.write_text(raw, encoding="utf-8")
                    self.rejected()
                    self.assertEqual(marker.read_text(encoding="utf-8"), raw)
            marker.write_text('{"set":"arch"}', encoding="utf-8")
        self.rejected(reason="не совпадает")

    def test_local_unmarked_set_round_trip(self):
        name = "Мой набор 1.2"
        self.target.rename(self.root / name)
        self.assertEqual(geosets.switch(self.p, name)["from"], "arch")
        self.assertEqual(geosets.switch(self.p, "arch")["from"], name)
        self.assertEqual((self.gd / "20_20.l2j").read_bytes(), b"old")
        self.assertTrue(geodata.read_marker(self.root / name)["wasActive"])

    def test_client_requires_actual_regions_unless_forced_or_returning(self):
        maps = self.home / "game" / "Maps"
        maps.mkdir(parents=True)
        for region in ("20_20", "22_22", "99_99", "other"):
            (maps / f"{region}.unr").touch()
        (self.target / "21_21.l2j").touch()
        self.rejected(force=False, reason="22_22")
        if os.name == "nt":
            self.rejected("CLIENT", force=False, reason="22_22")
        self.assertTrue(geosets.switch(self.p, "client", force=True)["changed"])
        self.assertTrue(geosets.switch(self.p, "arch")["changed"])
        self.assertTrue(geosets.switch(self.p, "client")["changed"])

    def test_complete_client_accepts_extra_maps_and_region_hardlinks(self):
        maps = self.home / "game" / "Maps"
        maps.mkdir(parents=True)
        (maps / "21_21.unr").touch()
        (self.target / "21_21.l2j").hardlink_to(self.gd / "20_20.l2j")
        self.assertTrue(geosets.switch(self.p, "client")["changed"])

    def test_no_client(self):
        self.assertTrue(geosets.switch(self.p, "client")["changed"])

    def test_metadata_hardlink(self):
        outside = self.home / "external"
        outside.write_text('{"set":"client"}', encoding="utf-8")
        (self.target / geodata.MARKER).hardlink_to(outside)
        self.rejected(reason="файл")

    def test_log_hardlink(self):
        outside = self.home / "external"
        outside.touch()
        (self.root / geosets.LOG).hardlink_to(outside)
        self.rejected(reason="файл")

    def check_directory_link(self, folder):
        outside = self.home / "external"
        folder.rename(outside)
        if os.name == "nt":
            # Соединение папок NTFS не требует прав администратора.
            import _winapi
            _winapi.CreateJunction(str(outside), str(folder))
        else:
            folder.symlink_to(outside, target_is_directory=True)
        self.rejected(reason="папка")

    def test_target_link(self):
        self.check_directory_link(self.target)

    def test_root_link(self):
        self.check_directory_link(self.root)

    def test_active_link(self):
        self.check_directory_link(self.gd)
