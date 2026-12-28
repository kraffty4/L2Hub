# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Выбор языка клиента Essence 542 хранится в профиле, независимо от языка окна."""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

from l2hub import api, appsettings, catalog, clientsys, paths, servers
from l2hub.l2ini import decode, encode

if __package__:
    from .test_essence_localization import INI, zones
else:
    from test_essence_localization import INI, zones


class EssenceLaunchLanguage(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        profiles = self.root / "profiles"
        profiles.mkdir()
        self.profile_file = profiles / "ess_crow.json"
        self.profile = {
            "id": "ess_crow", "type": "mobius", "server": str(self.root / "server"),
            "client": {"path": str(self.root), "exe": "system_ru\\L2.exe", "ini": "system_ru\\L2Hub.ini",
                       "args": ["-INI=.\\L2Hub.ini"]},
        }
        self.profile_file.write_text(json.dumps(self.profile), encoding="utf-8")
        for system in ("system", "system_ru"):
            folder = self.root / system
            folder.mkdir()
            (folder / "L2.exe").touch()
            (folder / clientsys.INI).write_bytes(system.encode())
        eu = self.root / "system" / "eu"
        eu.mkdir()
        self.english = eu / "TimeZoneData_ClassicAden-eu.dat"
        self.english.write_bytes(encode(zones([(11, "Alligator Island", 19)])))
        self.legacy_localization = clientsys.ver111_encode(
            INI.replace(b"Language=1", b"Language=8").replace(b"Russia_Code=ru", b"Russia_Code=eu"), b"")
        (self.root / "system_ru" / "localization.ini").write_bytes(self.legacy_localization)
        self.enterContext(patch.object(paths, "PROFILES", profiles))
        self.enterContext(patch.object(appsettings, "FILE", self.root / "launcher.json"))
        self.backups = self.root / "backups"
        self.enterContext(patch.object(servers, "CLIENT_BACKUPS", self.backups))

    def test_variant_profile_repairs_zones_on_launch(self):
        variant = dict(self.profile, id="ess_variant", chronicle="ess_crow")
        with (patch.object(servers, "part_process", return_value=False),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(clientsys, "ensure_essence_zone_texts") as repair,
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42))):
            self.assertEqual(servers.start_client(variant), 42)
            repair.assert_called_once()
            self.assertEqual(repair.call_args.args[0], self.root)
            self.assertEqual(repair.call_args.args[1].relative_to(self.backups).parts[0], "ess_variant")

    def test_selects_both_locales_and_preserves_saved_profiles_and_ini(self):
        launcher = api.Api()
        english = self.english.read_bytes()
        with (patch.object(servers, "part_process", side_effect=lambda p, part: part == "game"),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42)) as spawn,
              patch.object(api.network, "state", return_value={}),
              patch.object(launcher, "_start_job", return_value={"ok": True}) as job):
            # В окне выбираем язык, противоположный выбранному языку клиента.
            for language, window_language, system in (("ru", "en", "system_ru"), ("en", "ru", "system"),
                                                       ("ru", "en", "system_ru")):
                appsettings.save({"language": window_language})
                self.assertEqual(launcher.set_client_language("ess_crow", language), {"ok": True})
                for _, step in job.call_args.args[2]:
                    step()
                self.assertEqual(launcher.client_language("ess_crow")["current"], language)
                saved = self.profile_file.read_bytes()
                expected = self.root / system
                self.assertEqual(catalog.client_exe(catalog.profile("ess_crow")), expected / "L2.exe")
                self.assertEqual(launcher.launch_client("ess_crow"), {"ok": True, "pid": 42})
                # Тот же выбор при запуске сервера вместе с клиентом.
                launcher.play("ess_crow")
                dict(job.call_args.args[2])["Запускаю клиент…"]()
                self.assertEqual(spawn.call_args.args[0], [str(expected / "L2.exe"), "-INI=.\\L2Hub.ini"])
                self.assertEqual(spawn.call_args.kwargs["cwd"], str(expected))
                self.assertEqual((expected / clientsys.INI).read_bytes(), system.encode())
                self.assertEqual(self.profile_file.read_bytes(), saved)

        russian = self.root / "system_ru" / "ru" / "TimeZoneData_ClassicAden-ru.dat"
        self.assertFalse(russian.exists())
        self.assertEqual(self.english.read_bytes(), english)
        self.assertEqual((self.root / "system_ru" / "localization.ini").read_bytes(), self.legacy_localization)
        self.assertFalse(self.backups.exists())

    def test_other_chronicle_keeps_its_russian_system(self):
        classic = dict(self.profile, id="classic_tales")
        with (patch.object(servers, "part_process", return_value=None),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(clientsys, "ensure_essence_zone_texts") as localize,
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42)) as spawn):
            self.assertEqual(servers.start_client(classic), 42)
            localize.assert_not_called()
            self.assertEqual(spawn.call_args.args[0][0], str(self.root / "system_ru" / "L2.exe"))
        self.assertEqual((self.root / "system_ru" / "localization.ini").read_bytes(), self.legacy_localization)
        self.assertFalse(self.backups.exists())

    def test_unsupported_dat_does_not_block_previously_working_client(self):
        self.english.write_bytes(b"unsupported DAT")
        for name in ("ZoneName_ClassicAden-eu.dat", "InstantZoneData_ClassicAden-eu.dat"):
            (self.english.parent / name).write_bytes(b"unsupported DAT")
        localization = clientsys.ver111_encode(INI.replace(b"Language=1", b"Language=8"), b"")
        (self.root / "system_ru" / "localization.ini").write_bytes(localization)
        with (patch.object(servers, "part_process", return_value=None),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(paths, "DATA", self.root / "data"),
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42))):
            self.assertEqual(servers.start_client(self.profile), 42)
            self.assertEqual(servers.start_client(self.profile), 42)
        log = (self.root / "data" / "logs" / "client-essence-zones.log").read_text(encoding="utf-8")
        self.assertIn("TimeZoneData_ClassicAden-ru.dat", log)
        self.assertIn("ZoneName_ClassicAden-ru.dat", log)
        self.assertIn("InstantZoneData_ClassicAden-ru.dat", log)
        self.assertEqual(len(log.splitlines()), 1)
        self.assertEqual((self.root / "system_ru" / "localization.ini").read_bytes(), localization)
        self.assertFalse((self.root / "system_ru" / "ru").exists())
        self.assertFalse(self.backups.exists())

    def test_localization_io_error_is_logged_and_client_starts(self):
        with (patch.object(servers, "part_process", return_value=None),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(paths, "DATA", self.root / "data"),
              patch.object(clientsys, "ensure_essence_zone_texts", side_effect=OSError("DAT read failed")),
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42))):
            self.assertEqual(servers.start_client(self.profile), 42)
        log = (self.root / "data" / "logs" / "client-essence-zones.log").read_text(encoding="utf-8")
        self.assertIn("DAT read failed", log)

    def test_corrupt_zone_log_does_not_block_client(self):
        # Лог с байтами не в UTF-8 (испорчен или записан в другой кодировке) не мешает запуску.
        log = self.root / "data" / "logs" / "client-essence-zones.log"
        log.parent.mkdir(parents=True)
        broken = b"2026-12-20T10:00:00 \xff\xfe\xc0\xc1 broken\n"
        log.write_bytes(broken)
        with (patch.object(servers, "part_process", return_value=None),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(paths, "DATA", self.root / "data"),
              patch.object(clientsys, "ensure_essence_zone_texts", side_effect=OSError("DAT read failed")),
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42))):
            self.assertEqual(servers.start_client(self.profile), 42)
        data = log.read_bytes()
        self.assertTrue(data.startswith(broken))
        self.assertIn("DAT read failed", data[len(broken):].decode("utf-8"))
