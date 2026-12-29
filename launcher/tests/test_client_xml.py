# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка клиента и откат на модели обеих веток Windows. Тесты никогда не открывают реестр компьютера."""

from contextlib import nullcontext
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import appsettings, msxml, msxml_user
from l2hub.api import Api


class Registry:
    """Только операции, которые нужны для трёх классов. Чтение HKCR видит пользователя и машину."""

    HKEY_CURRENT_USER, HKEY_CLASSES_ROOT = "user", "classes"
    KEY_WOW64_32KEY, KEY_READ, KEY_SET_VALUE = 512, 1, 2
    REG_SZ, REG_EXPAND_SZ = 1, 2

    def __init__(self):
        self.keys = {}
        self.machine = {}
        self.fail_at = None
        self.writes = 0

    def _name(self, hive, key, access):
        assert access & self.KEY_WOW64_32KEY
        if hive == self.HKEY_CLASSES_ROOT:
            assert access == self.KEY_READ | self.KEY_WOW64_32KEY
            key = msxml_user.USER + key
        assert hive in (self.HKEY_CURRENT_USER, self.HKEY_CLASSES_ROOT)
        assert key.startswith(msxml_user.USER)
        return key

    def OpenKey(self, hive, key, _, access):
        key = self._name(hive, key, access)
        if key not in self.keys and (hive != self.HKEY_CLASSES_ROOT or key not in self.machine):
            raise FileNotFoundError
        return nullcontext((hive, key))

    def CreateKeyEx(self, hive, key, _, access):
        key = self._name(hive, key, access)
        assert hive == self.HKEY_CURRENT_USER
        self.keys.setdefault(key.rsplit("\\", 1)[0], {})
        self.keys.setdefault(key, {})
        return nullcontext((hive, key))

    def QueryValueEx(self, h, name):
        hive, key = h
        if name in self.keys.get(key, {}):
            return self.keys[key][name]
        if hive == self.HKEY_CLASSES_ROOT and name in self.machine.get(key, {}):
            return self.machine[key][name]
        raise FileNotFoundError

    def SetValueEx(self, h, name, _, kind, value):
        assert h[0] == self.HKEY_CURRENT_USER
        self.writes += 1
        if self.writes == self.fail_at:
            raise PermissionError
        self.keys[h[1]][name] = (value, kind)

    def QueryInfoKey(self, h):
        key = h[1]
        return sum(k.startswith(key + "\\") for k in self.keys), len(self.keys[key]), 0

    def DeleteValue(self, h, name):
        assert h[0] == self.HKEY_CURRENT_USER
        del self.keys[h[1]][name]

    def DeleteKeyEx(self, hive, key, access):
        key = self._name(hive, key, access)
        assert hive == self.HKEY_CURRENT_USER and not self.keys[key]
        del self.keys[key]


PROBE_REAL = msxml._probe


class ClientXml(unittest.TestCase):
    def setUp(self):
        self.reg = Registry()
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name).resolve()
        self.enterContext(patch.object(appsettings, "FILE", self.base / "launcher.json"))
        self.root = self.base / "Local" / "msxml4"
        self.system = self.base / "Игры и копии" / "system_ru"
        self.system.mkdir(parents=True)
        self.profile = {"id": "world", "chronicle": "ct26_highfive",
                        "client": {"path": str(self.system.parent), "exe": "system_ru/L2.exe"}}
        (self.system / "L2.exe").write_bytes(b"stub")
        hashes = {}
        for name in msxml.FILES:
            (self.system / name).write_bytes(name.encode())
            hashes[name] = {hashlib.sha256(name.encode()).hexdigest()}
        self.enterContext(patch.object(msxml_user, "winreg", self.reg))
        self.enterContext(patch.object(msxml, "_root", return_value=self.root))
        self.enterContext(patch.object(msxml, "_elevated", return_value=False))
        self.enterContext(patch.object(msxml, "KNOWN", hashes))
        self.enterContext(patch.object(msxml, "_local", side_effect=lambda f: f.resolve() == f))
        self.enterContext(patch.object(msxml, "_system", return_value=self.base / "SysWOW64"))
        self.enterContext(patch.object(msxml, "_powershell", side_effect=AssertionError))
        self.enterContext(patch.object(msxml, "applies", side_effect=lambda p: p.get("chronicle", p["id"]) in msxml.CLIENTS))
        self.probe = self.enterContext(patch.object(msxml, "_probe", return_value=(False, "missing")))

    def repair(self):
        self.probe.side_effect = [(False, "missing"), (False, "ok")]
        result = msxml.change(self.profile, "repair")
        self.assertTrue(result["ok"], result)
        dll = self.probe.call_args.args[0]
        self.probe.side_effect = None
        self.assertTrue(dll.is_relative_to(self.root))
        self.assertEqual({f.name for f in dll.parent.iterdir()}, set(msxml.FILES))
        return dll

    def test_launch_scope_and_diagnostics(self):
        api = Api()
        with patch("l2hub.api.catalog.profile", return_value=self.profile):
            self.assertTrue(api.client_xml("world", True)["repair"])
            self.profile["chronicle"] = "interlude"
            self.assertIsNone(api.client_xml("world", True))
            self.assertEqual(api.client_xml("world")["status"], "warn")
            for cid in ("epilogue", "ess_crow", "classic_tales", "gracia_final"):
                self.profile["chronicle"] = cid
                self.assertIsNone(api.client_xml("world"))
                self.assertFalse(api.change_client_xml("world", "repair")["ok"])
        self.assertFalse(self.reg.keys)

    def test_diagnostic_does_not_cache_success_or_write(self):
        self.probe.side_effect = [(False, "ok"), (False, "path"), (False, "failed")]
        self.assertEqual(msxml.diagnostic(self.profile)["status"], "ok")
        row = msxml.diagnostic(self.profile)
        self.assertTrue(row["repair"])
        self.assertIn("msxml4.dll", row["detail"])
        self.assertEqual(set(row), {"title", "detail", "hint", "status", "repair", "undo", "xml", "unknown"})
        self.assertNotIn(str(self.system), " ".join(map(str, row.values())))
        self.assertTrue(msxml.check(self.profile)["repair"])
        self.assertFalse(self.reg.keys)
        self.assertFalse(self.root.exists())

    def test_inconclusive_diagnostic_is_not_a_launch_warning(self):
        api = Api()
        with patch("l2hub.api.catalog.profile", return_value=self.profile):
            for exc in (FileNotFoundError(), PermissionError(), subprocess.CalledProcessError(3, "policy"),
                        subprocess.TimeoutExpired("probe", 10), ValueError("JSON")):
                with self.subTest(error=type(exc).__name__):
                    self.probe.side_effect = exc
                    self.assertIsNone(api.client_xml("world", True))
                    row = api.client_xml("world")
                    self.assertTrue(row["unknown"])
                    self.assertFalse(row["repair"])
                    diagnostic = msxml.diagnostic(self.profile)
                    self.assertTrue(diagnostic["unknown"])
                    self.assertEqual(diagnostic["status"], "warn")
                    self.assertIn("PowerShell", diagnostic["hint"])
            self.probe.side_effect = None
            self.probe.return_value = False, "failed"
            self.assertFalse(api.client_xml("world", True)["unknown"])
        self.assertFalse(appsettings.FILE.exists())
        self.assertFalse(self.reg.keys)

    def test_remember_warning_per_client_and_reason_only_before_launch(self):
        api = Api()
        with patch("l2hub.api.catalog.profile", return_value=self.profile):
            first = api.client_xml("world", True)
            notice = first["notice"]
            self.assertTrue(first["repair"])
            self.assertRegex(notice, "^[0-9a-f]{64}$")
            saved = api.save_app_settings({"xmlDismissed": {"world": notice}})
            self.assertTrue(saved["ok"])
            self.assertNotIn(self.system.parent.name, appsettings.FILE.read_text(encoding="utf-8"))
            self.assertIsNone(Api().client_xml("world", True))
            self.assertTrue(api.client_xml("world")["repair"])
            self.assertTrue(msxml.diagnostic(self.profile)["repair"])
            self.assertNotIn("notice", msxml.diagnostic(self.profile))
            self.assertEqual(api.client_xml("second", True)["notice"], notice)
            self.probe.return_value = False, "path"
            self.assertNotEqual(api.client_xml("world", True)["notice"], notice)
            self.probe.return_value = False, "missing"
            self.profile["client"]["path"] = str(self.system.parent) + "/."
            self.assertIsNone(api.client_xml("world", True))
            self.profile["client"]["path"] = str(self.base / "second")
            self.assertNotEqual(api.client_xml("world", True)["notice"], notice)
            for invalid in (True, "all", {"world": "missing"}, {"world": None}):
                self.assertFalse(api.save_app_settings({"xmlDismissed": invalid})["ok"])
            self.assertEqual(api.app_settings()["xmlDismissed"], {"world": notice})
        self.assertFalse(self.reg.keys)

    def test_undo_restores_types_and_existing_empty_parent(self):
        first = list(msxml_user._keys(self.root))[0][0]
        name = msxml_user.USER + first
        original = {"": (r"%SystemDrive%\Old\msxml4.dll", 2), "other": ("stay", 1)}
        self.reg.keys[name] = original.copy()
        parent = name.rsplit("\\", 1)[0]
        self.reg.keys[parent] = {}
        dll = self.repair()
        self.assertEqual(self.reg.keys[name][""], (str(dll), 1))
        self.assertEqual(self.reg.keys[name]["ThreadingModel"], ("Both", 1))
        self.assertEqual(self.reg.writes, 9)
        self.probe.return_value = False, "ok"
        self.assertTrue(msxml.check(self.profile)["undo"])
        self.assertTrue(msxml.change(self.profile, "undo")["ok"])
        self.assertEqual(self.reg.keys, {name: original, parent: {}})
        self.assertFalse((self.root / msxml_user.JOURNAL).exists())

    def test_machine_progid_preserved_and_automatic_rollback(self):
        for key, name, val in msxml_user._keys(self.root):
            if key.startswith("Msxml2."):
                self.reg.machine[msxml_user.USER + key] = {name: (val.upper(), 1)}
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertEqual(self.reg.writes, 6)
        self.assertFalse(self.reg.keys)
        self.assertEqual(len(self.reg.machine), 3)

    def test_partial_failure_restored(self):
        self.reg.fail_at = 5
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertEqual(self.reg.writes, 5)
        self.assertFalse(self.reg.keys)
        self.assertFalse((self.root / msxml_user.JOURNAL).exists())

    def test_another_app_changed_registration(self):
        self.repair()
        target = next(k for k in self.reg.keys if k.endswith("InprocServer32"))
        self.reg.keys[target][""] = ("other.dll", 1)
        old = repr(self.reg.keys)
        self.assertFalse(msxml.change(self.profile, "undo")["ok"])
        self.assertEqual(old, repr(self.reg.keys))
        self.assertTrue((self.root / msxml_user.JOURNAL).exists())

    def test_missing_or_unknown_resources(self):
        file = self.system / "msxml4r.dll"
        file.rename(file.with_suffix(".bak"))
        for issue in (None, b"unknown"):
            if issue:
                file.write_bytes(issue)
            r = msxml.check(self.profile)
            self.assertEqual(r["file"], str(file))
            self.assertFalse(r["repair"])
            self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertFalse(self.reg.keys)

    def test_elevation_and_script_failure(self):
        self.probe.return_value = True, "path"
        r = msxml.check(self.profile)
        self.assertIn("SysWOW64", r["command"])
        self.assertFalse(r["repair"])
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.probe.side_effect = subprocess.TimeoutExpired("probe", 5)
        self.assertFalse(msxml.check(self.profile)["repair"])
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertFalse(self.reg.keys)

    def test_malformed_backup_refused_without_touching_other_keys(self):
        self.repair()
        file = self.root / msxml_user.JOURNAL
        previous = json.loads(file.read_text(encoding="utf8"))
        previous["created"].append("Other")
        file.write_text(json.dumps(previous), encoding="utf8")
        before = repr(self.reg.keys)
        self.assertFalse(msxml.change(self.profile, "undo")["ok"])
        self.assertEqual(before, repr(self.reg.keys))

    def test_signature_required_for_new_build_and_only_x86(self):
        file = self.system / "msxml4.dll"
        for cpu in (b"\x64\x86", b"\x4c\x01"):
            file.write_bytes(b"MZ" + bytes(58) + bytes([64, 0, 0, 0]) + b"PE\0\0" + cpu)
            with patch.object(msxml, "_powershell", return_value="trusted") as ps:
                self.assertEqual(bool(msxml._trusted(file)), cpu == b"\x4c\x01")
                self.assertEqual(ps.called, cpu == b"\x4c\x01")
        with patch.object(msxml, "_powershell", return_value=""):
            self.assertFalse(msxml._trusted(file))

    def test_never_revert_preexisting_journal_when_probe_times_out(self):
        self.repair()
        current = repr(self.reg.keys)
        self.probe.side_effect = subprocess.TimeoutExpired("probe", 5)
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertEqual(current, repr(self.reg.keys))
        self.assertTrue((self.root / msxml_user.JOURNAL).is_file())

    def test_changed_copy_is_not_registered(self):
        folder = msxml._source(self.profile)
        hashes, _, issue = msxml._pair(folder)
        self.assertFalse(issue)
        dll = msxml._copy(folder, hashes)
        dll.write_bytes(b"changed")
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertFalse(self.reg.keys)
        self.assertEqual(0, self.reg.writes)

    def test_foreign_dll_and_elevation_after_preview(self):
        key = msxml_user.USER + list(msxml_user._keys(self.root))[0][0]
        wrong = {key: {"": ("other.dll", 1)}}
        self.reg.keys = wrong.copy()
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertEqual(self.reg.writes, 0)
        self.assertEqual(self.reg.keys, wrong)
        self.reg.keys = {}
        self.probe.side_effect = [(False, "missing"), (True, "ok")]
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertFalse(self.reg.keys)

    def test_ok_never_repaired_and_no_arbitrary_paths(self):
        self.probe.return_value = False, "ok"
        self.assertFalse(msxml.change(self.profile, "repair")["ok"])
        self.assertFalse(msxml.change(self.profile, "D:/other.dll")["ok"])
        self.assertFalse(self.reg.keys)
        self.assertEqual(0, self.reg.writes)
        self.assertFalse(self.root.exists())

    def test_working_copy_and_original_client_before_first_launch(self):
        source = self.system.with_name("system")
        self.profile["client"]["exe"] = "system/L2.exe"
        source.mkdir()
        self.assertEqual(msxml._source(self.profile), source)
        working = self.system.with_name("system_l2hub")
        working.mkdir()
        (working / "L2.exe").write_bytes(b"stub")
        self.assertEqual(msxml._source(self.profile), working)

    def test_three_results_required_and_expected_module_checked(self):
        with patch.object(msxml, "_powershell", return_value='{"admin":false,"results":["ok","ok","ok"]}') as call:
            self.assertEqual(PROBE_REAL(self.root), (False, "ok"))
            self.assertEqual(call.call_args.kwargs["L2HUB_XML_TARGET"], str(self.root))
            call.return_value = '{"admin":false,"results":["failed","ok","path"]}'
            self.assertEqual(PROBE_REAL(), (False, "path"))
            call.return_value = '{"admin":false,"results":["ok"]}'
            with self.assertRaises(ValueError):
                PROBE_REAL()
