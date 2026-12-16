"""Essence 542 следует языку приложения при запуске сервера и клиента."""

from copy import deepcopy
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from l2hub import api, clientsys, servers


class EssenceLaunchLanguage(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.profile = {
            "id": "ess_crow", "type": "mobius", "server": "servers/ess_crow/server",
            "client": {"path": str(self.root), "exe": "system_ru\\L2.exe", "args": ["-INI=.\\L2Hub.ini"]},
        }
        for system in ("system", "system_ru"):
            folder = self.root / system
            folder.mkdir()
            (folder / "L2.exe").touch()

    def test_selects_both_locales_without_mutating_the_profile(self):
        saved = deepcopy(self.profile)
        with (patch.object(servers, "part_process", return_value=None),
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(clientsys, "system_lcid", return_value=0x409),
              patch.object(clientsys, "ensure_ini") as ensure_ini,
              patch.object(clientsys, "ensure_essence_zone_texts") as localize,
              patch.object(servers.subprocess, "Popen", return_value=Mock(pid=42)) as spawn):
            for language, system in (("en", "system"), ("ru", "system_ru"), ("en", "system")):
                self.assertEqual(servers.start_client(self.profile, app_language=language), 42)
                expected = self.root / system
                self.assertEqual(spawn.call_args.args[0], [str(expected / "L2.exe"), "-INI=.\\L2Hub.ini"])
                self.assertEqual(spawn.call_args.kwargs["cwd"], str(expected))
                ensure_ini.assert_called_with(expected)
            localize.assert_called_once()
            client_root, backup = localize.call_args.args
            self.assertEqual(client_root, self.root)
            self.assertEqual(backup.name, "system_ru")
        self.assertEqual(self.profile, saved)

    def test_recognizes_already_running_alternate_system(self):
        english = self.root / "system" / "L2.exe"
        current = Mock(pid=42, exe=Mock(return_value=str(english)))
        with (patch.object(servers, "read_pids", return_value={"client": current.pid}),
              patch.object(servers, "process", side_effect=lambda pid, exe: current if exe == english else None),
              patch.object(clientsys, "ensure_essence_zone_texts") as localize):
            self.assertIs(servers.part_process(self.profile, "client"), current)
            self.assertEqual(servers.start_client(self.profile, app_language="en"), current.pid)
            with self.assertRaises(RuntimeError):
                servers.start_client(self.profile, app_language="ru")
            localize.assert_not_called()
            current.terminate.assert_not_called()

    def test_other_profiles_keep_their_selected_system(self):
        classic = dict(self.profile, id="classic_tales")
        self.assertIs(servers.essence_client_profile(classic, "en"), classic)
        self.assertIs(servers.essence_client_profile(classic, "ru"), classic)
        self.assertIs(servers.essence_client_profile(self.profile, None), self.profile)

    def test_both_api_start_routes_use_the_application_language(self):
        launcher = api.Api()
        with (patch.object(api.catalog, "profile", return_value=self.profile),
              patch.object(api.i18n, "lang", return_value="ru") as language,
              patch.object(api.network, "state", return_value={}),
              patch.object(api.servers, "brain_port", return_value=None),
              patch.object(api.servers, "part_process", return_value=True),
              patch.object(launcher, "_start_job") as job,
              patch.object(api, "_sync_world_texts") as sync,
              patch.object(api.servers, "start_client", return_value=42) as start):
            launcher.play("ess_crow")
            steps = dict(job.call_args.args[2])
            language.return_value = "en"
            steps["Язык модов в игре…"]()
            steps["Запускаю клиент…"]()
            sync.assert_called_once_with(self.profile, "ru")
            start.assert_called_once_with(self.profile, app_language="ru")
            self.assertEqual(launcher.launch_client("ess_crow"), {"ok": True, "pid": 42})
            start.assert_called_with(self.profile, app_language="en")
