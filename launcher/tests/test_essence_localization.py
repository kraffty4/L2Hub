import struct
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from l2hub import clientsys
from l2hub.essence_names import encode_name_pool, npc_names, read_name_pool, translate_item_names, translate_npc_names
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
