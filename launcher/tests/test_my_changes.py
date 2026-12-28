# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Мои изменения» (my_changes.py): что считается правкой пользователя и возврат одной настройки байт в байт. Временная папка, без базы и портов."""

import hashlib
import json
import re
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import builder, catalog, configs, my_changes, paths, population, servers
from l2hub.api import Api

HUNTERS = "game/config/Custom/PhantomHunters.ini"
FILES = {
    HUNTERS: b"\xef\xbb\xbf# Shots\r\nHunterShotCount   =  2000\r\n\r\n# Budget\r\nHunterShotBudget = 30\r\n# Old \xcf\xf0\r\nHunterEnchant = True\r\n"
             b"HunterMindExtended = False\r\nHuntersResetId = 0\r\n",
    "game/config/Custom/FreeMounts.ini": b"EnableFreeStrider = False\nEnableFreeWyvern = False\n",
    "game/config/Custom/L2HubEvents.ini": b"PvpEvents = False\nPvpMinLevel = 1\nElpiesMinutes = 10\nTvT =\n",
    "game/config/Custom/L2HubX10.ini": b"DailyMinLevel = 20\nWeeklyMinLevel = 40\n",
    "game/config/Rates.ini": b"RateXp = 1\nDropAmountMultiplierByItemId = \\\n57,1;\\\n6656,1\nRateSp = 1.0",
    "game/config/Database.ini": b"URL = jdbc:mysql://localhost/l2\nLogin = root\nPassword =\n",
    "game/config/Server.ini": b"GameserverHostname = 127.0.0.1\nMaximumOnlineUsers = 2000\n",
    "game/config/ClassMaster.xml": b'<list>\r\n<classMaster classChangeEnabled="false" />\r\n</list>\r\n',
    "login/config/Server.ini": b"ShowLicence = True\nExternalHostname = 127.0.0.1\n",
}


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class MyChangesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        self.p = {"id": "ct26_highfive", "type": "mobius", "server": "servers/ct26_highfive/server"}
        self.srv = home / self.p["server"]
        self.record = self.srv.parent / ".config_base"
        self.backups = home / "backups"
        self.api = Api()
        for mock in (patch.object(paths, "HOME", home), patch.object(paths, "BACKUPS", self.backups), patch.object(paths, "SERVERS", home / "servers"),
                     patch.object(paths, "PHANTOMS", home / "phantoms"),
                     patch.object(catalog, "profile", return_value=self.p), patch.object(servers, "part_process", return_value=None),
                     patch.object(population, "state", return_value=None), patch.object(self.api, "running", return_value=None)):
            mock.start()
            self.addCleanup(mock.stop)
        for rel, data in FILES.items():
            for root in (self.srv, self.record):
                (root / rel).parent.mkdir(parents=True, exist_ok=True)
                (root / rel).write_bytes(data)

    def put(self, rel: str, old: bytes, new: bytes) -> None:
        f = self.srv / rel
        raw = f.read_bytes()
        self.assertEqual(raw.count(old), 1)
        f.write_bytes(raw.replace(old, new))

    def items(self) -> dict:
        r = self.api.my_changes(self.p["id"])
        self.assertTrue(r["ok"] and r["known"], r)
        return {x["id"]: x for x in r["items"]}

    def save(self, file: str, key: str, value: str, part: str = "game") -> None:
        r = self.api.save_settings(self.p["id"], [{"part": part, "file": file, "key": key, "value": value}])
        self.assertTrue(r["ok"], r)

    # ---------- Что считается изменением ----------

    def test_fresh_server_has_none(self):
        self.assertEqual(self.items(), {})
        self.assertEqual(self.api.overview_settings(self.p["id"])["changes"], 0)

    def test_same_value_written_differently(self):
        self.put(HUNTERS, b"HunterEnchant = True", b"HunterEnchant = true")
        self.put("game/config/Rates.ini", b"RateXp = 1", b"RateXp = 1.0")
        self.assertEqual(self.items(), {})

    def test_field_place_and_values(self):
        self.save("PhantomHunters.ini", "HunterShotCount", "500")
        item, = self.items().values()
        self.assertEqual((item["title"], item["page"]), ("Запас сосок у пешки", "supplies"))
        self.assertEqual(item["keys"], [{"key": "HunterShotCount", "before": "2000", "now": "500"}])

    def test_switch_with_two_keys_is_one_row(self):
        self.assertTrue(self.api.set_mod_switch(self.p["id"], "freemounts", True)["ok"])
        item, = self.items().values()
        self.assertEqual((item["switch"], item["page"], item["on"], len(item["keys"])), ("freemounts", "helpers", [False, True], 2))
        self.assertEqual(self.api.overview_settings(self.p["id"])["changes"], 1)

    def test_calendar_and_login(self):
        self.put("game/config/Custom/L2HubEvents.ini", b"PvpMinLevel = 1", b"PvpMinLevel = 20")
        self.put("game/config/Custom/L2HubEvents.ini", b"ElpiesMinutes = 10", b"ElpiesMinutes = 15")
        self.put("login/config/Server.ini", b"ShowLicence = True", b"ShowLicence = False")
        got = {x["keys"][0]["key"]: x["page"] for x in self.items().values()}
        self.assertEqual(got, {"PvpMinLevel": "event-pvp", "ElpiesMinutes": "event-elpies", "ShowLicence": "entry"})

    def test_launcher_writes_are_not_user_edits(self):
        self.put("game/config/Database.ini", b"Password =", b"Password = secret-word")
        self.put("game/config/Server.ini", b"127.0.0.1", b"26.0.0.1")
        self.put("login/config/Server.ini", b"127.0.0.1", b"26.0.0.1")
        self.put(HUNTERS, b"HunterMindExtended = False", b"HunterMindExtended = True")
        self.put(HUNTERS, b"HuntersResetId = 0", b"HuntersResetId = 7")
        with (self.srv / HUNTERS).open("ab") as f:
            f.write(b"L2HubLanguage = ru\r\n")
        self.assertEqual(self.items(), {})

    def test_secret_never_leaves(self):
        self.put("game/config/Server.ini", b"MaximumOnlineUsers = 2000\n", b"MaximumOnlineUsers = 2000\nRconPassword = secret-word\n")
        self.put("game/config/Database.ini", b"Password =", b"Password = secret-word")
        self.assertNotIn("secret-word", json.dumps(self.api.my_changes(self.p["id"])))

    def test_nothing_to_compare_with(self):
        self.record.rename(self.record.with_name("gone"))
        self.assertEqual(self.api.my_changes(self.p["id"]), {"ok": True, "known": False, "items": []})
        self.assertIsNone(self.api.overview_settings(self.p["id"])["changes"])
        self.assertFalse(self.api.revert_change(self.p["id"], "game/PhantomHunters.ini/HunterShotCount", [])["ok"])

    def test_defaults_from_build_archive(self):
        """Записи прошлой выкладки нет, архив сборки есть: сравниваем с ним."""
        self.record.rename(self.record.with_name("gone"))
        source = patch.object(builder, "source_dir", return_value=paths.SERVERS / self.p["id"] / "Mobius_H5")
        source.start()
        self.addCleanup(source.stop)
        archive = paths.SERVERS / self.p["id"] / "build" / "Mobius_H5.zip"
        archive.parent.mkdir(parents=True)
        with zipfile.ZipFile(archive, "w") as z:
            for rel, data in FILES.items():
                z.writestr(rel, data)
        self.save("PhantomHunters.ini", "HunterShotCount", "500")
        self.assertEqual([x["keys"][0]["before"] for x in self.items().values()], ["2000"])

    # ---------- Возврат ----------

    def revert(self, item: dict) -> dict:
        return self.api.revert_change(self.p["id"], item["id"], item["keys"])

    def test_revert_restores_file_byte_for_byte(self):
        before = sha((self.srv / HUNTERS).read_bytes())
        self.save("PhantomHunters.ini", "HunterShotCount", "500")
        edited = (self.srv / HUNTERS).read_bytes()
        self.assertNotEqual(sha(edited), before)
        for f in sorted(self.backups.rglob("*"), reverse=True):
            f.unlink() if f.is_file() else f.rmdir()
        r = self.revert(next(iter(self.items().values())))
        self.assertTrue(r["ok"], r)
        self.assertEqual(sha((self.srv / HUNTERS).read_bytes()), before)
        self.assertEqual([x.read_bytes() for x in self.backups.rglob("PhantomHunters.ini")], [edited])
        self.assertEqual(self.items(), {})

    def test_revert_touches_one_field(self):
        self.save("PhantomHunters.ini", "HunterShotCount", "500")
        self.save("PhantomHunters.ini", "HunterShotBudget", "70")
        self.assertTrue(self.revert(self.items()["game/PhantomHunters.ini/HunterShotCount"])["ok"])
        self.assertEqual(list(self.items()), ["game/PhantomHunters.ini/HunterShotBudget"])
        self.assertEqual(sha((self.srv / HUNTERS).read_bytes().replace(b"HunterShotBudget = 70", b"HunterShotBudget = 30")), sha(FILES[HUNTERS]))

    def test_revert_switch_multiline_and_last_line(self):
        self.api.set_mod_switch(self.p["id"], "freemounts", True)
        rates = "game/config/Rates.ini"
        self.save("Rates.ini", "DropAmountMultiplierByItemId", "57,5;6656,1")
        self.save("Rates.ini", "RateSp", "10")
        for item in self.items().values():
            self.assertTrue(self.revert(item)["ok"], item)
        self.assertEqual((self.srv / rates).read_bytes(), FILES[rates])
        self.assertEqual((self.srv / "game/config/Custom/FreeMounts.ini").read_bytes(), FILES["game/config/Custom/FreeMounts.ini"])

    def test_revert_whole_file(self):
        self.put("game/config/ClassMaster.xml", b"false", b"true")
        item, = self.items().values()
        self.assertTrue(item["whole"])
        self.assertEqual(item["page"], "town")
        self.assertTrue(self.revert(item)["ok"])
        self.assertEqual((self.srv / "game/config/ClassMaster.xml").read_bytes(), FILES["game/config/ClassMaster.xml"])

    def test_stale_window_changes_nothing(self):
        self.save("PhantomHunters.ini", "HunterShotCount", "500")
        item, = self.items().values()
        self.save("PhantomHunters.ini", "HunterShotCount", "900")
        raw = (self.srv / HUNTERS).read_bytes()
        self.assertIn("изменилось", self.revert(item)["error"])
        self.assertEqual((self.srv / HUNTERS).read_bytes(), raw)
        self.assertFalse(self.api.revert_change(self.p["id"], "game/PhantomHunters.ini/HunterShotBudget", [])["ok"])

    def test_key_absent_in_build(self):
        with (self.srv / HUNTERS).open("ab") as f:
            f.write(b"DailyRhythm = True\r\n")
        item, = self.items().values()
        self.assertIsNone(item["keys"][0]["before"])
        raw = (self.srv / HUNTERS).read_bytes()
        self.assertFalse(self.revert(item)["ok"])
        self.assertEqual((self.srv / HUNTERS).read_bytes(), raw)

    def test_linked_levels_hold_on_revert(self):
        """Ежедневные 10, недельные 15: вернуть одни ежедневные к 20 — недельные окажутся раньше. Правило то же, что у сохранения."""
        self.save("L2HubX10.ini", "DailyMinLevel", "10")
        self.save("L2HubX10.ini", "WeeklyMinLevel", "15")
        daily = next(x for x in self.items().values() if x["keys"][0]["key"] == "DailyMinLevel")
        self.assertIn("недельных", self.revert(daily)["error"])
        weekly = next(x for x in self.items().values() if x["keys"][0]["key"] == "WeeklyMinLevel")
        self.assertTrue(self.revert(weekly)["ok"])
        self.assertTrue(self.revert(daily)["ok"])
        self.assertEqual(self.items(), {})


class HelpersTest(unittest.TestCase):
    def test_ini_values_reads_first_of_repeated_keys(self):
        self.assertEqual(configs.ini_values(b"A = 1\r\nA = 2\r\n# B = 3\r\n"), {"A": "1"})

    def test_same(self):
        for a, b, same in (("True", "true", True), ("1", "1.0", True), ("1", "2", False), ("On", "on", False), ("", "0", False)):
            self.assertEqual(my_changes._same(a, b), same, (a, b))

    def test_service_keys_are_not_shown_twice(self):
        """Служебные ключи — те, что пишет лаунчер: каждый и правда есть в его коде или в конфигах модуля."""
        code = "".join(f.read_text("utf-8") for f in paths.PACKAGE.glob("*.py") if f.name != "my_changes.py")
        dist = "".join(f.read_text("utf-8-sig") for f in (Path(__file__).resolve().parents[2] / "phantoms/core/dist/game/config").rglob("*.ini"))
        for key in my_changes.SERVICE_KEYS:
            self.assertTrue(re.search(rf"\b{key}\b", code + dist), key)


if __name__ == "__main__":
    unittest.main()
