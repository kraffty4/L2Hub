# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""У друга должна запускаться та же программа, что в профиле хоста."""
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import api, catalog, clientsys, friendpack, i18n, l2ini, network, servers

ROOT = Path(__file__).resolve().parents[2]


class FriendExecutable(unittest.TestCase):
    def setUp(self):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.client = tmp / "Test Client"
        self.system = self.client / "system_ru"
        self.system.mkdir(parents=True)
        (self.client / "system").mkdir()
        (self.client / "system" / "L2.exe").write_bytes(b"other system")
        (self.system / "L2.ini").write_bytes(b"original")
        self.enterContext(patch.object(network, "FRIENDS", tmp / "friends"))
        self.enterContext(patch.object(network, "state", return_value={"mode": "friends", "kind": "radmin", "address": "192.0.2.1"}))
        self.enterContext(patch.object(l2ini, "packages_dir", return_value="System"))
        self.enterContext(patch.object(clientsys, "plain_ini", return_value=b"open ini"))
        self.enterContext(patch.object(l2ini, "with_server_addr", return_value=b"ordinary ini"))
        self.enterContext(patch.object(catalog, "load_catalog", return_value=[]))
        self.enterContext(patch.object(i18n, "lang", return_value="ru"))

    def profile(self, cid, exe):
        p = json.loads((ROOT / "profiles" / f"{cid}.json").read_text(encoding="utf-8"))
        p["client"].update(path=str(self.client), exe=str(Path("system_ru") / exe))
        (self.system / exe).write_bytes(b"selected")
        return p

    def package(self, p, name, ini):
        before = {f.name: f.read_bytes() for f in self.system.iterdir()}
        out = friendpack.build(p)
        self.assertEqual(out["system"], "system")
        with zipfile.ZipFile(out["path"]) as z:
            self.assertIsNone(z.testzip())
            base = self.client.name + "/"
            self.assertNotIn(base + "system_ru/" + name, z.namelist())
            self.assertEqual(z.read(base + "system/" + name), b"selected")
            self.assertEqual(z.read(base + "system/L2.ini"), ini)
            if clientsys.is_4game(p):
                self.assertEqual(z.read(base + "system/L2Hub.ini"), b"open ini")
            bat = z.read(base + "Play.bat").decode("ascii")
            note = z.read(base + "README.txt").decode("utf-8-sig")
        self.assertEqual({f.name: f.read_bytes() for f in self.system.iterdir()}, before)
        self.assertIn('cd /d "%~dp0system" || exit /b 1\r\n', bat)
        self.assertNotIn("\n", bat.replace("\r\n", ""))
        self.assertIn("system\\" + name, note)
        return bat, note

    def test_classic_bin_in_pack_and_ini(self):
        p = self.profile("classic_tales", "L2.bin")
        bat, note = self.package(p, "L2.bin", b"original")
        ini = network.friend_l2ini(p)
        self.assertEqual(ini.name, "L2Hub.ini")
        self.assertEqual(ini.read_bytes(), b"open ini")
        info = (ini.parent / "README.txt").read_text(encoding="utf-8-sig")
        for text in (bat, note, info):
            self.assertIn("L2.bin", text)
            self.assertIn(r"-INI=.\L2Hub.ini", text)
            self.assertNotIn("L2.exe", text)
        self.assertNotIn("ChatPaste", bat)
        self.assertIn("UseShellExecute = $false", bat)
        self.assertNotIn('start "" L2.bin', bat)

    def test_essence_english_notes_follow_profile_when_both_exist(self):
        (self.system / "L2.exe").write_bytes(b"not selected")
        p = self.profile("ess_crow", "L2.bin")
        with patch.object(i18n, "lang", return_value="en"):
            ini = network.friend_l2ini(p)
            info = (ini.parent / "README.txt").read_text(encoding="utf-8-sig")
            bat, note = self.package(p, "L2.bin", b"original")
        for text in (bat, note, info):
            self.assertNotRegex(text, r"[А-Яа-яЁё]|L2\.exe")
            self.assertIn("L2.bin", text)
        self.assertIn(r"system\L2.bin -INI=.\L2Hub.ini", info)

    def test_classic_exe_unchanged(self):
        (self.system / "L2.bin").write_bytes(b"not selected")
        p = self.profile("classic_tales", "L2.exe")
        bat, note = self.package(p, "L2.exe", b"original")
        info = network.friend_l2ini(p).with_name("README.txt").read_text(encoding="utf-8-sig")
        self.assertIn('start "" L2.exe -INI=.\\L2Hub.ini\r\n', bat)
        self.assertIn(r"system\L2.exe -INI=.\L2Hub.ini", info)
        self.assertNotIn("L2.bin", bat + note + info)

    def test_high_five_bin_without_extra_ini(self):
        p = self.profile("ct26_highfive", "L2.bin")
        (self.system / "localization.ini").write_bytes(b"russian")
        with patch.object(clientsys, "needs_ru_locale", return_value=True), patch.object(clientsys, "latin_localization", return_value=b"latin"), \
                patch.object(i18n, "lang", return_value="en"):
            bat, note = self.package(p, "L2.bin", b"ordinary ini")
        self.assertIn("L2.bin", bat)
        self.assertNotRegex(bat + note, r"[А-Яа-яЁё]|L2\.exe|-INI=")
        self.assertIn("localization_ru.ini", bat)
        self.assertEqual(network.friend_l2ini(p).read_bytes(), b"ordinary ini")

    def test_high_five_exe_uses_plain_launch(self):
        p = self.profile("ct26_highfive", "L2.exe")
        bat, note = self.package(p, "L2.exe", b"ordinary ini")
        self.assertTrue(bat.endswith('start "" L2.exe\r\n'))
        self.assertIn("ChatPaste.ps1", bat)
        self.assertNotRegex(bat + note, r"L2\.bin|-INI=")

    def test_friend_tab_uses_selected_name(self):
        p = self.profile("classic_tales", "L2.bin")
        network.friend_l2ini(p)
        item = {"id": p["id"], "name": "Classic", "installed": True}
        with patch.object(catalog, "profile", return_value=p), patch.object(catalog, "load_catalog", return_value=[item]), \
                patch.object(servers, "part_process", return_value=None), patch.object(api.Api, "running", return_value=None), \
                patch.object(l2ini, "server_addr", return_value="192.0.2.1"), patch.object(network, "candidates", return_value=[]), \
                patch.object(network, "lan_sources", return_value=[]), patch.object(network, "internet_cached", return_value=None):
            entry, = api.Api().network_overview()["items"]
        self.assertEqual(entry["clientDir"], "system")
        self.assertEqual(entry["clientExe"], "L2.bin")

    def test_name_is_limited_to_known_files(self):
        for name, expected in (("l2.BIN", "L2.bin"), ("L2.EXE", "L2.exe"), ("other.cmd", "L2.exe"), ("bad & echo", "L2.exe")):
            p = {"client": {"path": str(self.client), "exe": str(Path("system") / name)}}
            self.assertEqual(network.client_program(p), expected)
