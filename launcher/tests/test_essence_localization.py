# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
import struct
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from l2hub import clientsys
from l2hub.essence_names import (encode_name_pool, npc_names, read_name_pool, translate_action_names, translate_item_names,
                                 translate_npc_names, translate_zone_texts)
from l2hub.essence_skill_names import equivalent_skill_names, translate_skill_names
from l2hub.l2ini import HEADER, dat_key, decode, encode


FOOTER = b"\x0cSafePackage\0"
INI = b"[LanguageSet]\nLanguage=1\n[Europe]\nEurope_Code=eu\n[Russia]\nRussia_Code=ru\n"


def fstring(value: str) -> bytes:
    wide = (value + "\0").encode("utf-16-le")
    return bytes([0x80 | (len(wide) // 2)]) + wide


def skills(strings, rows):
    pool = b"".join(fstring(value) + struct.pack("<I", i) for i, value in enumerate(strings))
    records = b"".join(struct.pack("<II7i", skill, level, title, description, -1, -1, -1, -1, -1)
                       for skill, level, title, description in rows)
    return bytes([len(strings)]) + pool + struct.pack("<I", len(rows)) + records + FOOTER


def zones(rows, description="Description", schedule="Every day"):
    records = bytearray(struct.pack("<I", len(rows)))
    for zone_id, name, resource in rows:
        records.extend(b"\0" + struct.pack("<I", zone_id) + fstring(name) + fstring(description))
        records.extend(b"\x01" + b"Data" + struct.pack("<I", resource) + b"UI!" + fstring(schedule) + b"AB\0")
    return bytes(records) + b"\x01" + fstring("timezone") + FOOTER


def action(action_id, name, description, icon):
    return (struct.pack("<IiB", action_id, -1, 4) + b"\x01" + struct.pack("<I", 7)
            + fstring(name) + struct.pack("<II", icon, 0) + fstring(description)
            + b"\x00\x01\x01" + struct.pack("<II", 260, icon + 1))


def actions(*rows):
    return struct.pack("<I", len(rows)) + b"".join(action(*row) for row in rows) + FOOTER


class EssenceLocalizationTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.base = self.root / "system" / "eu"
        self.base.mkdir(parents=True)
        (self.base.parent / "localization.ini").write_bytes(clientsys.ver111_encode(INI, b""))
        self.donor = self.root / "donor"
        self.donor.mkdir()
        self.backup = self.root / "backup"

    def test_skill_names_merge_and_signed_compatibility(self):
        base = skills(["Name", "$s1 points"], [(19, 56, 0, 1)])
        donor = skills(["Очки $s1", "Навык"], [(19, 56, 1, 0)])
        merged = translate_skill_names(base, donor)
        self.assertNotEqual(merged, base)
        self.assertTrue(equivalent_skill_names(merged, donor))
        extra = skills(["Очки $s1", "Навык"], [(19, 56, 1, 0), (19, 57, 1, 0)])
        self.assertFalse(equivalent_skill_names(merged, extra))
        bad_placeholder = skills(["Очки $s2", "Навык"], [(19, 56, 1, 0)])
        self.assertFalse(equivalent_skill_names(translate_skill_names(base, bad_placeholder), bad_placeholder))
        with self.assertRaises(ValueError):
            translate_skill_names(base, donor[:-4])

    def test_signed_skill_names_use_unmodified_compatible_donor(self):
        base = self.base / "SkillName-eu.dat"
        donor = self.donor / "SkillName-ru.dat"
        base.write_bytes(b"baseline")
        donor.write_bytes(b"donor")
        baseline = skills(["Name", "$s1 points"], [(19, 56, 0, 1)])
        signed = skills(["Очки $s1", "Навык"], [(19, 56, 1, 0)])
        with patch.object(clientsys, "dat_key", return_value="ncsoft"), patch.object(
            clientsys, "decode", side_effect=[("ncsoft", signed), ("ncsoft", baseline)]
        ):
            self.assertEqual(clientsys._essence_dat(donor, base), donor)

    def test_dat_key_and_short_block(self):
        file = self.base / "ActionName-eu.dat"
        file.write_bytes(encode(b"test data"))
        self.assertEqual(dat_key(file), "community")
        self.assertEqual(decode(file.read_bytes()), ("community", b"test data"))
        file.write_bytes(HEADER + bytes(8))
        with self.assertRaises(ValueError):
            dat_key(file)

    def test_localization_rolls_back_both_replaced_and_new_file(self):
        dst = self.root / "system_ru"
        dst.mkdir()
        new = dst / "new.dat"
        existing = dst / "existing.dat"
        existing.write_bytes(b"old")
        loc = dst / "localization.ini"
        loc.write_bytes(b"old ini")
        replace = Path.replace

        def fail_on_ini(path, target):
            if target == loc:
                raise PermissionError("test failure")
            return replace(path, target)

        with patch.object(Path, "replace", fail_on_ini), self.assertRaises(PermissionError):
            clientsys._update_localization(dst, {new: b"new", existing: b"new data"}, loc, b"new ini", self.backup)
        self.assertFalse(new.exists())
        self.assertEqual(existing.read_bytes(), b"old")
        self.assertEqual(loc.read_bytes(), b"old ini")
        self.assertEqual((self.backup / existing.name).read_bytes(), b"old")

    def test_bad_ru_folder_leaves_existing_system_alone(self):
        (self.base / "ActionName-eu.dat").write_bytes(encode(b"stock"))
        dst = self.root / "system_ru"
        dst.mkdir()
        sentinel = dst / "ActionName-ru.dat"
        sentinel.write_bytes(b"old")

        for data in (None, b"bad DAT"):
            if data:
                (self.donor / "ActionName-ru.dat").write_bytes(data)
            with self.assertRaisesRegex(ValueError, "В папке нет"):
                clientsys.make_system_ru(self.root, ru_files=self.donor, base="Europe", out=lambda _: None,
                                         backup=self.backup)
            self.assertEqual(sentinel.read_bytes(), b"old")
            self.assertFalse(self.backup.exists())

    def test_import_reports_skipped_tables_and_keeps_stock_data(self):
        (self.base / "ActionName-eu.dat").write_bytes(encode(b"stock action"))
        (self.base / "PurchaseLimitCraft-eu.dat").write_bytes(encode(b"stock purchase"))
        (self.donor / "ActionName-ru.dat").write_bytes(encode(b"translated action"))
        (self.donor / "PurchaseLimitCraft-ru.dat").write_bytes(encode(b"incompatible purchase"))
        results = []
        dst = clientsys.make_system_ru(self.root, ru_files=self.donor, base="Europe", out=lambda _: None,
                                       backup=self.backup, report=results.append)
        self.assertEqual(results[0]["imported"], 1)
        self.assertEqual(results[0]["skipped"][0][0], "PurchaseLimitCraft-ru.dat")
        self.assertEqual(decode((dst / "ru" / "PurchaseLimitCraft-ru.dat").read_bytes())[1], b"stock purchase")

    def test_import_essence_zone_names_keeps_stock_rows_and_foreign_mode(self):
        base = zones([(30, "Aztacan's Temple", 123), (110, "Transcendent Instance Zone", 10), (4, "Other mode", 6)])
        donor = zones([(110, "Невероятная временная зона", 555), (4, "Забытый Сад", 7), (123, "Гнездо", 5)])
        expected = zones([(30, "Храм Азтакана", 123), (110, "Невероятная временная зона", 10), (4, "Other mode", 6)])
        self.assertEqual(translate_zone_texts(base, donor), expected)
        with self.assertRaises(ValueError):
            translate_zone_texts(base[:-4], donor)

        english = self.base / "TimeZoneData_ClassicAden-eu.dat"
        english.write_bytes(encode(base))
        (self.donor / "TimeZoneData_ClassicAden-ru.dat").write_bytes(encode(donor))
        (self.base / "TimeZoneData_Classic-eu.dat").write_bytes(encode(b"classic"))
        (self.donor / "TimeZoneData_Classic-ru.dat").write_bytes(encode(b"replacement"))
        dst = clientsys.make_system_ru(self.root, ru_files=self.donor, base="Europe", out=lambda _: None,
                                       backup=self.backup)
        self.assertEqual(decode((dst / "ru" / "TimeZoneData_ClassicAden-ru.dat").read_bytes())[1], expected)
        self.assertEqual(decode((dst / "ru" / "TimeZoneData_Classic-ru.dat").read_bytes())[1], b"classic")
        self.assertEqual(decode(english.read_bytes())[1], base)

    def test_essence_zone_names_repair_is_idempotent_and_preserves_backup(self):
        before = zones([(11, "Alligator Island", 19)])
        after = zones([(11, "Остров Аллигаторов", 19)])
        dst = self.root / "system_ru"
        target = dst / "ru" / "TimeZoneData_ClassicAden-ru.dat"
        target.parent.mkdir(parents=True)
        (dst / "localization.ini").write_bytes(clientsys.ver111_encode(INI.replace(b"Language=1", b"Language=8"), b""))
        target.write_bytes(encode(before))
        self.assertTrue(clientsys.ensure_essence_zone_texts(self.root, self.backup))
        self.assertEqual(decode(target.read_bytes())[1], after)
        self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup))
        self.assertEqual(decode((self.backup / "ru" / target.name).read_bytes())[1], before)

    def test_essence_zone_details_translate_known_source_text_without_new_rules(self):
        row = [(110, "Transcendent Instance Zone", 10)]
        expected_row = [(110, "Невероятная временная зона", 10)]
        before = zones(row, "More XP can be gained in 10 minutes.", "Entry time: 21:00-22:00.")
        after = zones(expected_row, "В течение 10 минут можно получить больше опыта.", "Время входа: 21:00–22:00.")
        self.assertEqual(translate_zone_texts(before), after)
        changed_rule = "More XP can be gained in 13 minutes."
        self.assertEqual(translate_zone_texts(zones(row, changed_rule)), zones(expected_row, changed_rule))

    def test_essence_map_and_instance_titles_preserve_rules_and_other_modes(self):
        def table(rows, header=b"", tail=b""):
            return (struct.pack("<I", len(rows))
                    + b"".join(struct.pack("<I", row_id) + header + fstring(title) + tail for row_id, title in rows)
                    + FOOTER)

        dst = self.root / "system_ru"
        ru = dst / "ru"
        ru.mkdir(parents=True)
        (dst / "localization.ini").write_bytes(clientsys.ver111_encode(INI.replace(b"Language=1", b"Language=8"), b""))
        (ru / "TimeZoneData_ClassicAden-ru.dat").write_bytes(encode(zones([(35, "Крепость Железного Сердца", 19)])))
        foreign = ru / "ZoneName_Classic-ru.dat"
        foreign.write_bytes(b"other mode")
        header, tail = bytes(range(10)), bytes(range(41))
        map_before = table([(1639087, "Ironheart Fortress"), (100, "Ironheart Fortress"),
                            (1441835, "Giran"), (1572941, "Aden"),
                            (1572930, "Schuttgart Territory"), (1310768, "Changed city")], header, tail)
        map_after = table([(1639087, "Крепость Железного Сердца"), (100, "Ironheart Fortress"),
                           (1441835, "Гиран"), (1572941, "Аден"),
                           (1572930, "Земли Шутгарта"), (1310768, "Changed city")], header, tail)
        instance_before = table([(1032, "Ironheart Fortress"), (2021, "Пользовательское название")])
        instance_after = table([(1032, "Крепость Железного Сердца"), (2021, "Пользовательское название")])
        stock = self.base / "ZoneName_ClassicAden-eu.dat"
        stock.write_bytes(encode(map_before))
        instance = ru / "InstantZoneData_ClassicAden-ru.dat"
        instance.write_bytes(encode(instance_before))

        self.assertTrue(clientsys.ensure_essence_zone_texts(self.root, self.backup))
        self.assertEqual(decode((ru / "ZoneName_ClassicAden-ru.dat").read_bytes())[1], map_after)
        self.assertEqual(decode(instance.read_bytes())[1], instance_after)
        self.assertEqual(decode((self.backup / "ru" / instance.name).read_bytes())[1], instance_before)
        self.assertEqual(decode(stock.read_bytes())[1], map_before)
        self.assertEqual(foreign.read_bytes(), b"other mode")
        self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup))

    def test_essence_zone_names_preserve_russian_input_with_eu_texts(self):
        before = zones([(26, "Tower of Insolence", 19)])
        english = self.base / "TimeZoneData_ClassicAden-eu.dat"
        english.write_bytes(encode(before))
        (self.base / "ActionName-eu.dat").write_bytes(b"english actions")
        (self.base / "SysString-eu.dat").write_bytes(b"english strings")
        (self.base / "shared.dat").write_bytes(b"shared")
        dst = self.root / "system_ru"
        ru = dst / "ru"
        ru.mkdir(parents=True)
        (ru / "SysString-ru.dat").write_bytes(b"russian strings")
        legacy = clientsys.ver111_encode(INI.replace(b"Language=1", b"Language=8").replace(b"Russia_Code=ru", b"Russia_Code=eu"), b"")
        (dst / "localization.ini").write_bytes(legacy)

        self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup))
        self.assertFalse(self.backup.exists())
        self.assertEqual((dst / "localization.ini").read_bytes(), legacy)
        self.assertFalse((ru / "ActionName-ru.dat").exists())
        self.assertEqual((ru / "SysString-ru.dat").read_bytes(), b"russian strings")
        self.assertFalse((ru / "shared.dat").exists())
        self.assertFalse((ru / "TimeZoneData_ClassicAden-ru.dat").exists())
        self.assertEqual(decode(english.read_bytes())[1], before)

    def test_signed_zone_donor_keeps_signature_and_rejects_changed_rules(self):
        base = self.base / "TimeZoneData_ClassicAden-eu.dat"
        donor = self.donor / "TimeZoneData_ClassicAden-ru.dat"
        base.write_bytes(b"baseline")
        donor.write_bytes(b"donor")
        baseline = zones([(11, "Alligator Island", 19)])
        for duration in (19, 20):
            signed = zones([(11, "Остров Аллигаторов", duration)])
            with patch.object(clientsys, "dat_key", return_value="ncsoft"), patch.object(
                clientsys, "decode", side_effect=[("ncsoft", signed), ("ncsoft", baseline)]
            ), patch.object(clientsys, "encode") as encode_dat:
                if duration == 19:
                    self.assertEqual(clientsys._essence_dat(donor, base), donor)
                else:
                    with self.assertRaises(ValueError):
                        clientsys._essence_dat(donor, base)
                encode_dat.assert_not_called()

    def test_signed_zone_table_kept_on_launch(self):
        dst = self.root / "system_ru"
        target = dst / "ru" / "TimeZoneData_ClassicAden-ru.dat"
        target.parent.mkdir(parents=True)
        (dst / "localization.ini").write_bytes(clientsys.ver111_encode(INI.replace(b"Language=1", b"Language=8"), b""))
        target.write_bytes(b"signed DAT")
        messages = []
        with patch.object(clientsys, "decode", return_value=("ncsoft", zones([(11, "Alligator Island", 19)]))), patch.object(
            clientsys, "encode"
        ) as encode_dat:
            self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup, out=messages.append))
            encode_dat.assert_not_called()
        self.assertEqual(target.read_bytes(), b"signed DAT")
        self.assertFalse(self.backup.exists())
        self.assertIn("NCSoft", messages[0])

    def test_npc_names_only_translate_known_ids_and_keep_color(self):
        def row(npc_id, name, color):
            return struct.pack("<I", npc_id) + fstring(name) + b"\0" + color

        one = struct.pack("<I", 1)
        base = one + row(1, "Guard", b"base") + FOOTER
        donor = struct.pack("<I", 2) + row(1, "Страж", b"diff") + row(2, "Охранник", b"diff") + FOOTER
        merged = translate_npc_names(base, donor)
        self.assertEqual(merged, one + row(1, "Страж", b"base") + FOOTER)
        source = self.root / "system_ru" / "ru"
        source.mkdir(parents=True)
        (source / "NpcName_ClassicAden-ru.dat").write_bytes(encode(merged))
        clientsys.sync_essence_npc_names(self.root, self.root / "game")
        notices = self.root / "game" / "data" / "lang" / "ru" / "ClientNpcNames.properties"
        self.assertEqual(notices.read_text(encoding="utf-8"), "npc.1=Страж\n")
        self.assertEqual(npc_names(merged), {1: "Страж"})
        # Диск с клиентом отключён или клиент не указан: прежняя выписка остаётся.
        clientsys.sync_essence_npc_names(self.root / "missing", self.root / "game")
        clientsys.sync_essence_npc_names(None, self.root / "game")
        self.assertEqual(notices.read_text(encoding="utf-8"), "npc.1=Страж\n")

    def test_action_names_keep_native_icon_indices(self):
        base = actions((12, "Greeting", "Say hello", 100))
        donor = actions((12, "Приветствие", "Поздороваться", 400), (55, "Чужое", "Описание", 500))
        merged = translate_action_names(base, donor)
        self.assertEqual(merged, actions((12, "Приветствие", "Поздороваться", 100)))
        self.assertEqual(translate_action_names(base, merged), merged)

    def signed_dat(self):
        """Файл «NC» + таблица читается как DAT на ключе NCSoft: записать такой, не имея ключа, нельзя."""
        def fake_decode(raw):
            return ("ncsoft", raw[2:]) if raw.startswith(b"NC") else decode(raw)

        self.enterContext(patch.object(clientsys, "decode", fake_decode))
        self.enterContext(patch.object(clientsys, "dat_key", lambda path: fake_decode(path.read_bytes())[0]))

    def test_signed_client_keeps_russian_action_names(self):
        self.signed_dat()
        english = b"NC" + actions((12, "Greeting", "Say hello", 100))
        russian = b"NC" + actions((12, "Приветствие", "Поздороваться", 400))
        (self.base / "ActionName_ClassicAden-eu.dat").write_bytes(english)
        (self.donor / "ActionName_ClassicAden-ru.dat").write_bytes(russian)
        results, messages = [], []
        dst = clientsys.make_system_ru(self.root, ru_files=self.donor, base="Europe", out=messages.append,
                                       backup=self.backup, report=results.append)
        target = dst / "ru" / "ActionName_ClassicAden-ru.dat"
        self.assertEqual(target.read_bytes(), russian)
        self.assertEqual(results, [{"imported": 1, "skipped": []}])
        self.assertTrue(any("иконки действий" in m for m in messages))
        # Запуск клиента русский файл не трогает и не ругается в журнал.
        messages.clear()
        self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup, out=messages.append))
        self.assertEqual(messages, [])
        self.assertEqual(target.read_bytes(), russian)

    def test_signed_client_rejects_action_names_on_community_key(self):
        self.signed_dat()
        (self.base / "ActionName_ClassicAden-eu.dat").write_bytes(b"NC" + actions((12, "Greeting", "Say hello", 100)))
        (self.donor / "ActionName_ClassicAden-ru.dat").write_bytes(encode(actions((12, "Приветствие", "Поздороваться", 400))))
        with self.assertRaisesRegex(ValueError, "нет читаемых русских DAT"):
            clientsys.make_system_ru(self.root, ru_files=self.donor, base="Europe", out=lambda _: None, backup=self.backup)

    def test_launch_repairs_action_icons_once(self):
        english = encode(actions((12, "Greeting", "Say hello", 100)))
        (self.base / "ActionName_ClassicAden-eu.dat").write_bytes(english)
        dst = self.root / "system_ru"
        target = dst / "ru" / "ActionName_ClassicAden-ru.dat"
        target.parent.mkdir(parents=True)
        (dst / "localization.ini").write_bytes(clientsys.ver111_encode(INI.replace(b"Language=1", b"Language=8"), b""))
        # Вместо русской таблицы лежит английская: менять нечего.
        target.write_bytes(english)
        self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup))
        self.assertFalse(self.backup.exists())
        target.write_bytes(encode(actions((12, "Приветствие", "Поздороваться", 400))))
        self.assertTrue(clientsys.ensure_essence_zone_texts(self.root, self.backup))
        self.assertEqual(decode(target.read_bytes())[1], actions((12, "Приветствие", "Поздороваться", 100)))
        self.assertFalse(clientsys.ensure_essence_zone_texts(self.root, self.backup))

    def test_import_and_launch_write_only_to_system_ru(self):
        for folder in ("L2text", "L2text_classic"):
            page = self.root / folder / "eu" / "g_attendance_help001.htm"
            page.parent.mkdir(parents=True)
            page.write_bytes(clientsys.ver111_encode("<html><body>Attendance</body></html>".encode("utf-16"), b""))
        (self.base / "ActionName_ClassicAden-eu.dat").write_bytes(encode(actions((12, "Greeting", "Say hello", 100))))
        (self.donor / "ActionName_ClassicAden-ru.dat").write_bytes(encode(actions((12, "Приветствие", "Поздороваться", 400))))

        def installed():
            return {path.relative_to(self.root).as_posix(): path.read_bytes() for path in self.root.rglob("*")
                    if path.is_file() and path.relative_to(self.root).parts[0] not in ("system_ru", "backup")}

        before = installed()
        clientsys.make_system_ru(self.root, ru_files=self.donor, base="Europe", out=lambda _: None, backup=self.backup)
        clientsys.ensure_essence_zone_texts(self.root, self.backup, out=lambda _: None)
        self.assertEqual(installed(), before)

    def test_item_names_keep_description_stats_and_pool_indices(self):
        def table(index, label, description, fields):
            return (struct.pack("<III", 1, 57, index) + fstring(label) + fstring(description) + fields * 46
                    + b"\0" + struct.pack("<I", 1) + bytes(11) + FOOTER)

        base = table(0, "Coins", "Native description", b"a")
        donor = table(0, "Монеты", "Чужое описание", b"b")
        pool = ["Adena".encode("utf-16-le")]
        russian = ["Адена".encode("utf-16-le")]
        merged = translate_item_names(base, donor, pool, russian)
        self.assertEqual(merged, table(1, "Монеты", "Native description", b"a"))
        self.assertEqual(read_name_pool(encode_name_pool(pool)), ["Adena".encode("utf-16-le"), russian[0]])
