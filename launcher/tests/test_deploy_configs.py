# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Выкладка конфигов сборки в развёрнутый сервер (builder.deploy_configs, configs.merge_ini): правка пользователя переживает
пересборку, в том числе когда она вернула значение архива или раннего патча стопки (до 2026-12-22 «PvP-ивенты» после каждой
пересборки включались обратно). Маленькие конфиги во временной папке, без Ant, базы и портов."""
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import builder, configs, paths

EVENTS = "game/config/Custom/L2HubEvents.ini"
HUNTERS = "game/config/Custom/PhantomHunters.ini"
PARTY = "game/config/Custom/PhantomParty.ini"
BUFFER = "game/config/Custom/SchemeBuffer.ini"
XML = "game/config/ClassMaster.xml"
TXT = "game/config/chatfilter.txt"
DATABASE = "game/config/Database.ini"

# Конфиг после первого патча стопки держал 4, второй поднял до 10.
BUFFER_PATCH = b"""--- a/dist/game/config/Custom/SchemeBuffer.ini
+++ b/dist/game/config/Custom/SchemeBuffer.ini
@@ -1,2 +1,2 @@
 # Schemes per character.
-BufferMaxSchemesPerChar = 4
+BufferMaxSchemesPerChar = 10
"""


def ini(**keys) -> bytes:
    return "".join(f"# {k}\r\n{k} = {v}\r\n\r\n" for k, v in keys.items()).encode("utf-8")


class DeployConfigs(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        for name, value in {"SERVERS": self.tmp / "servers", "BACKUPS": self.tmp / "backups", "PHANTOMS": self.tmp / "phantoms"}.items():
            p = patch.object(paths, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.cid = "h5"
        self.home = paths.SERVERS / self.cid
        self.srv = self.home / "server"
        self.archive = self.tmp / "build.zip"
        self.patches = [self.tmp / "0001-buffer.patch"]
        self.patches[0].write_bytes(BUFFER_PATCH)
        self.raw = {EVENTS: ini(PvpEvents="False", PvpMinLevel="1"),
                    HUNTERS: ini(HunterSaveTogether="False", HunterMaxStores="4"),
                    PARTY: ini(PhantomCompanionsPerPlayer="2"),
                    BUFFER: b"# Schemes per character.\nBufferMaxSchemesPerChar = 10\n",
                    XML: b'<classMaster classChangeEnabled="false" />\r\n', TXT: b"badword\r\n",
                    DATABASE: ini(URL="jdbc:mysql://localhost/l2", Password="")}
        self.overlay({EVENTS: {"PvpEvents": "True"}, PARTY: {"PhantomCompanionsPerPlayer": "0"}})
        self.build(self.raw)
        self.log: list[str] = []

    def test_new_key_takes_the_value_of_the_active_mode(self):
        """Мир в режиме x10, а сборка принесла ключ, который в x10 выключен: умолчание сборки его не включает."""
        self.install()
        self.user(EVENTS, "PvpMinLevel", "40")
        self.build({**self.raw, EVENTS: ini(PvpEvents="False", PvpMinLevel="1", FairPrice="True", Other="True"), HUNTERS: ini(HunterSaveTogether="False", HunterMaxStores="4", FairPrice="True")})
        with patch.object(builder, "_mode_values", return_value={("L2HubEvents.ini", "FairPrice"): "False", ("L2HubEvents.ini", "PvpMinLevel"): "7"}):
            self.deploy()
        self.assertEqual([self.value(EVENTS, k) for k in ("FairPrice", "Other", "PvpMinLevel", "PvpEvents")], ["False", "True", "40", "True"])
        self.assertEqual(self.value(HUNTERS, "FairPrice"), "True")
        self.assertTrue(any("режима" in line and "FairPrice" in line for line in self.log), self.log)
        self.user(EVENTS, "FairPrice", "True")
        with patch.object(builder, "_mode_values", return_value={("L2HubEvents.ini", "FairPrice"): "False"}):
            self.deploy()
        self.assertEqual(self.value(EVENTS, "FairPrice"), "True", "включил сам — остаётся")

    # ---------- Сборка, сервер, пользователь ----------

    def overlay(self, keys: dict) -> None:
        f = paths.PHANTOMS / self.cid / "config.json"
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(json.dumps({"configs": keys}), encoding="utf-8")

    def build(self, files: dict[str, bytes]) -> None:
        with zipfile.ZipFile(self.archive, "w") as z:
            for rel, data in files.items():
                z.writestr(rel, data)

    def unpack(self) -> None:
        with zipfile.ZipFile(self.archive) as z:
            z.extractall(self.srv)

    def deploy(self, prev: dict | None = None) -> None:
        self.log.clear()
        builder.deploy_configs(self.cid, self.archive, self.srv, self.patches, prev, self.log.append)

    def install(self) -> None:
        """Как установка: распаковка, выкладка, затем server_setup пишет доступ к базе."""
        self.unpack()
        self.deploy()
        self.user(DATABASE, "Password", "secret")

    def user(self, rel: str, key: str, value: str) -> None:
        if rel == DATABASE:  # доступ к базе пишет лаунчер, а не окно настроек
            return builder.set_key(self.srv / rel, key, value)
        configs.save_edits(self.srv, paths.BACKUPS / "user", [{"part": "game", "file": Path(rel).name, "key": key, "value": value}])

    def value(self, rel: str, key: str) -> str | None:
        found = configs._ini_keys((self.srv / rel).read_text(encoding="utf-8").splitlines()).get(key)
        return found[2] if found else None

    def files(self) -> dict:
        return {f.relative_to(self.srv).as_posix(): f.read_bytes() for f in self.srv.rglob("*") if f.is_file()}

    # ---------- Свежая установка ----------

    def test_fresh_install_gets_chronicle_values(self):
        self.install()
        self.assertEqual(self.value(EVENTS, "PvpEvents"), "True")
        self.assertEqual(self.value(PARTY, "PhantomCompanionsPerPlayer"), "0")
        self.assertEqual(self.value(BUFFER, "BufferMaxSchemesPerChar"), "10")

    def test_reinstall_over_stale_record(self):
        # Папку server убрали, а запись прежней выкладки осталась: новый сервер всё равно получает значения хроники.
        self.install()
        self.user(EVENTS, "PvpEvents", "False")
        self.deploy()
        self.srv.rename(self.tmp / "old_server")
        for prev in (None, self.raw):  # из Python прошлых конфигов нет, server_build.ps1 передаёт прошлый архив
            with self.subTest(prev=prev is not None):
                self.unpack()
                self.deploy(prev)
                self.assertEqual(self.value(EVENTS, "PvpEvents"), "True")
                self.assertEqual(self.value(PARTY, "PhantomCompanionsPerPlayer"), "0")
                self.assertEqual((self.home / ".config_base" / EVENTS).read_bytes(), (self.srv / EVENTS).read_bytes())

    def test_interrupted_fresh_deploy_is_finished_by_retry(self):
        self.install()
        self.srv.rename(self.tmp / "old_server")
        self.unpack()
        real, seen = Path.write_bytes, []

        def broken(path, data):
            if path.is_relative_to(self.srv):
                seen.append(path)
                if len(seen) == 2:
                    raise OSError("диск отвалился")
            return real(path, data)

        with patch.object(Path, "write_bytes", broken), self.assertRaises(OSError):
            self.deploy()
        self.deploy(self.raw)
        self.assertEqual(self.value(EVENTS, "PvpEvents"), "True")
        self.assertEqual(self.value(PARTY, "PhantomCompanionsPerPlayer"), "0")

    # ---------- Пересборка ----------

    def test_user_value_equal_to_archive_survives(self):
        self.install()
        self.user(EVENTS, "PvpEvents", "False")  # High Five: выключатель «PvP-ивенты по расписанию»
        self.user(PARTY, "PhantomCompanionsPerPlayer", "2")  # Essence: в архиве 2, у хроники 0
        self.assertEqual((self.srv / EVENTS).read_bytes(), self.raw[EVENTS])
        before = self.files()
        for prev in (None, self.raw):
            self.deploy(prev)
            self.assertEqual(self.files(), before)
        self.assertEqual(self.log, [])

    def test_user_value_equal_to_early_patch_state_survives(self):
        self.install()
        self.user(BUFFER, "BufferMaxSchemesPerChar", "4")
        self.deploy()
        self.deploy()
        self.assertEqual(self.value(BUFFER, "BufferMaxSchemesPerChar"), "4")

    def test_user_value_survives_when_build_changes_other_keys(self):
        self.install()
        self.user(EVENTS, "PvpEvents", "False")
        self.build({**self.raw, EVENTS: ini(PvpEvents="False", PvpMinLevel="20", PvpRewardAdena="5")})
        self.deploy(self.raw)
        self.assertEqual([self.value(EVENTS, k) for k in ("PvpEvents", "PvpMinLevel", "PvpRewardAdena")], ["False", "20", "5"])

    def test_untouched_value_takes_new_chronicle_default(self):
        self.install()
        self.user(HUNTERS, "HunterMaxStores", "9")
        self.overlay({EVENTS: {"PvpEvents": "True"}, HUNTERS: {"HunterSaveTogether": "True", "HunterMaxStores": "8"}})
        self.deploy(self.raw)
        self.assertEqual(self.value(HUNTERS, "HunterSaveTogether"), "True")
        self.assertEqual(self.value(HUNTERS, "HunterMaxStores"), "9")
        self.user(HUNTERS, "HunterSaveTogether", "False")  # выключил уже после обновления
        self.deploy(self.raw)
        self.assertEqual(self.value(HUNTERS, "HunterSaveTogether"), "False")

    def test_untouched_file_is_replaced_whole_and_backed_up(self):
        self.install()
        old = (self.srv / HUNTERS).read_bytes()
        self.build({**self.raw, HUNTERS: ini(HunterSaveTogether="False", HunterMaxStores="4", HunterNew="1")})
        self.deploy(self.raw)
        self.assertEqual((self.srv / HUNTERS).read_bytes(), builder.zip_configs(self.archive)[HUNTERS])
        self.assertIn(old, [f.read_bytes() for f in (paths.BACKUPS / "config" / self.cid).rglob("PhantomHunters.ini")])

    def test_same_version_again_changes_nothing(self):
        self.install()
        self.user(HUNTERS, "HunterMaxStores", "9")
        self.deploy()
        before = self.files()
        backups = sorted(paths.BACKUPS.rglob("*"))
        self.deploy()
        self.assertEqual(self.files(), before)
        self.assertEqual(sorted(paths.BACKUPS.rglob("*")), backups)
        self.assertEqual(self.log, [])

    def test_missing_archive_keeps_the_record(self):
        self.install()
        self.user(EVENTS, "PvpEvents", "False")
        self.archive.rename(self.tmp / "gone.zip")
        self.deploy()  # архива нет — выкладывать нечего, запись о прошлой выкладке цела
        self.assertTrue((self.home / ".config_base" / EVENTS).is_file())
        (self.tmp / "gone.zip").rename(self.archive)
        self.deploy()
        self.assertEqual(self.value(EVENTS, "PvpEvents"), "False")

    # ---------- Сервер без записи о прошлой выкладке (собран до 0.4.237) ----------

    def test_without_record_untouched_states_are_replaced(self):
        self.unpack()
        self.user(DATABASE, "Password", "secret")
        (self.srv / BUFFER).write_bytes(self.raw[BUFFER].replace(b"= 10", b"= 4"))  # собран до второго патча стопки
        self.deploy(self.raw)
        self.assertEqual(self.value(EVENTS, "PvpEvents"), "True")
        self.assertEqual(self.value(BUFFER, "BufferMaxSchemesPerChar"), "10")
        self.assertEqual(self.value(DATABASE, "Password"), "secret")

    def test_without_record_edited_values_stay(self):
        self.unpack()
        self.user(DATABASE, "Password", "secret")
        self.user(HUNTERS, "HunterMaxStores", "9")
        self.build({**self.raw, HUNTERS: ini(HunterSaveTogether="True", HunterMaxStores="6", HunterNew="1")})
        self.deploy(self.raw)
        self.assertEqual([self.value(HUNTERS, k) for k in ("HunterSaveTogether", "HunterMaxStores", "HunterNew")], ["True", "9", "1"])

    # ---------- Не .ini ----------

    def test_edited_xml_and_txt_stay_and_new_version_is_put_aside(self):
        self.install()
        mine = {XML: b'<classMaster classChangeEnabled="true" />\r\n', TXT: b"mine\r\n"}
        for rel, data in mine.items():
            (self.srv / rel).write_bytes(data)
        self.deploy()
        self.assertFalse((self.home / ".config_new").exists())  # сборка их не меняла — подсказки нет
        new = {XML: b'<classMaster classChangeEnabled="false" spawn="1" />\r\n', TXT: b"badword\r\nworse\r\n"}
        self.build({**self.raw, **new})
        self.deploy(self.raw)
        for rel in mine:
            self.assertEqual((self.srv / rel).read_bytes(), mine[rel])
            self.assertEqual((self.home / ".config_new" / rel).read_bytes(), new[rel])

    def test_untouched_xml_is_updated(self):
        self.install()
        self.build({**self.raw, XML: b"<classMaster />"})
        self.deploy(self.raw)
        self.assertEqual((self.srv / XML).read_bytes(), b"<classMaster />")

    # ---------- Вызовы ----------

    def test_server_build_fresh_and_again(self):
        """Кнопки «Установить» и «Пересобрать», cli build: оба пути — через server_build."""
        final = self.home / "build" / "Mobius.zip"

        def ant(_src, _log):
            final.parent.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(final, "w") as z:
                for rel, data in {**self.raw, "libs/GameServer.jar": b"jar"}.items():
                    z.writestr(rel, data)

        (self.home / "Mobius").mkdir(parents=True)
        with patch.object(builder, "source_dir", return_value=self.home / "Mobius"), patch.object(builder, "copy_module", return_value=[]), \
                patch.object(builder, "chronicle_patches", return_value=[]), patch.object(builder, "stale_patches", return_value=[]), \
                patch.object(builder, "gone_module_files", return_value=[]), patch.object(builder, "ant", ant):
            build = lambda: builder.server_build({"id": self.cid}, self.log.append)  # noqa: E731
            build()
            self.assertEqual(self.value(EVENTS, "PvpEvents"), "True")
            self.user(DATABASE, "Password", "secret")
            self.user(EVENTS, "PvpEvents", "False")
            build()
            build()
            self.assertEqual(self.value(EVENTS, "PvpEvents"), "False")
            self.srv.rename(self.tmp / "old_server")
            build()
            self.assertEqual(self.value(EVENTS, "PvpEvents"), "True")


class MergeIni(unittest.TestCase):
    BASE = ini(A="1", B="1")

    def test_edited_stays_untouched_updates(self):
        cur = ini(A="5", B="1")
        data, rep = configs.merge_ini(cur, ini(A="2", B="2"), self.BASE)
        self.assertEqual(data, ini(A="5", B="2"))
        self.assertEqual(rep, {"added": [], "updated": ["B"], "kept": ["A"]})

    def test_edited_value_stays_silently_when_build_did_not_change_it(self):
        cur = ini(A="5", B="1")
        self.assertEqual(configs.merge_ini(cur, self.BASE, self.BASE), (cur, {"added": [], "updated": [], "kept": []}))

    def test_new_key_comes_with_comment_after_its_neighbour(self):
        data, rep = configs.merge_ini(ini(A="5", B="1"), ini(A="1", New="7", B="1"), self.BASE)
        self.assertEqual(rep["added"], ["New"])
        self.assertEqual([x for x in data.decode().split("\r\n") if x], ["# A", "A = 5", "# New", "New = 7", "# B", "B = 1"])

    def test_without_base_server_values_stay(self):
        data, rep = configs.merge_ini(ini(A="5", B="1"), ini(A="2", B="1"), None)
        self.assertEqual(data, ini(A="5", B="1"))
        self.assertEqual(rep["kept"], ["A"])

    def test_own_keys_bom_line_ends_and_old_encoding_stay(self):
        cur = configs.BOM + "# старый комментарий\n".encode("cp1251") + b"Mine = 42\nA = 1\nLong = a,\\\n  b"
        data, _ = configs.merge_ini(cur, b"A = 2\r\nLong = a,b\r\nNew = 1\r\n", b"A = 1\r\nLong = a,b\r\n")
        self.assertEqual(data, cur.replace(b"A = 1", b"A = 2") + b"\n\nNew = 1\n")


if __name__ == "__main__":
    unittest.main()
