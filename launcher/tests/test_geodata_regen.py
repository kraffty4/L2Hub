# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""tools/geodata_regen.py: сравнение спотов, точек и патча на маленьких синтетических данных, перевод строк при записи."""

import importlib.util
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("geodata_regen", ROOT / "tools" / "geodata_regen.py")
gr = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(gr)


def spots_xml(rows) -> bytes:
    body = "".join(f'\t<spot level="{lv}" min="{lv}" max="{lv + 2}" region="R" name="{n}" x="{x}" y="{y}" z="{z}" radius="1500" mobs="{m}" />\n'
                   for n, x, y, z, lv, m in rows)
    return f'<?xml version="1.0" encoding="UTF-8"?>\n<list>\n{body}</list>\n'.encode()


class SpotsCompare(unittest.TestCase):
    def test_same_input_is_empty_comparison(self):
        rows = [("A", 0, 0, -100, 10, 5), ("A", 5000, 0, -100, 10, 5), ("B", 100, 100, 0, 20, 8)]
        c = gr.compare_spots(gr.parse_spots(spots_xml(rows)), gr.parse_spots(spots_xml(rows)))
        self.assertEqual((c["same_xy"], c["moved_xy"], c["gone"], c["appeared"], c["z_changed"], c["keys_gone"]), (3, 0, 0, 0, 0, 0))
        self.assertEqual((c["names_gone"], c["names_new"]), ([], []))

    def test_z_shift_move_rename_and_new_entry(self):
        old = [("A", 0, 0, -100, 10, 5),        # Z на 40 ниже
               ("A", 5000, 0, -100, 10, 5),     # сдвиг на 300 по XY и 300 по Z
               ("B", 100, 100, 0, 20, 8),       # имя пропало
               ("C", 9000, 9000, 0, 30, 4)]     # тот же вход, но мобов больше
        new = [("A", 0, 0, -140, 10, 5),
               ("A", 5300, 0, 200, 10, 5),
               ("C", 9000, 9000, 0, 30, 6),
               ("D", 7000, 7000, 0, 40, 9),     # новое имя
               ("A", 20000, 0, 0, 10, 5)]       # тот же «A», но далеко — новый вход, а не сдвиг
        c = gr.compare_spots(gr.parse_spots(spots_xml(old)), gr.parse_spots(spots_xml(new)))
        self.assertEqual((c["old"], c["new"]), (4, 5))
        self.assertEqual((c["same_xy"], c["moved_xy"], c["moved_xy_max"]), (2, 1, 300))
        self.assertEqual((c["gone"], c["appeared"]), (1, 2))
        self.assertEqual((c["z_changed"], c["z_max"]), (2, 300))
        self.assertEqual(c["z_buckets"], {"1–16": 0, "17–64": 1, "65–256": 0, ">256": 1})
        self.assertEqual(c["attrs_changed"], 1)
        self.assertEqual((c["names_gone"], c["names_new"]), (["B"], ["D"]))
        # Ключи name@x,y: пропали A@5000,0 и B@100,100; новые A@5300,0, D@7000,7000, A@20000,0.
        self.assertEqual((c["keys_gone"], c["keys_new"]), (2, 3))


class PointsCompare(unittest.TestCase):
    def test_spawn_points_and_duplicates(self):
        old = (b'\t\t<npc id="50008" x="1" y="2" z="3" heading="0" respawnDelay="60" /> <!-- Scheme Buffer: Town -->\n'
               b'\t\t<npc id="50010" x="5" y="6" z="7" heading="0" respawnDelay="60" /> <!-- GM Shop: Town -->\n')
        new = (b'\t\t<npc id="50008" x="1" y="2" z="-5" heading="0" respawnDelay="60" /> <!-- Scheme Buffer: Town -->\n'
               b'\t\t<npc id="50010" x="5" y="6" z="7" heading="0" respawnDelay="60" /> <!-- GM Shop: Town -->\n'
               b'\t\t<npc id="50010" x="8" y="8" z="8" heading="0" respawnDelay="60" /> <!-- GM Shop: Town -->\n')
        c = gr.compare_points(gr.parse_spawn_points(old), gr.parse_spawn_points(new))
        self.assertEqual(c["moved"], [("50008 Scheme Buffer: Town", (1, 2, 3), (1, 2, -5))])
        self.assertEqual(c["appeared"], ["50010 GM Shop: Town #2"])
        self.assertEqual(c["gone"], [])

    def test_phantom_homes(self):
        old = b'<list><phantom name="Ann" x="1" y="1" z="1"><gear/></phantom><phantom name="Bob" x="2" y="2" z="2"/></list>'
        new = b'<list><phantom name="Ann" x="1" y="1" z="9"/><phantom name="Bob" x="2" y="2" z="2"/></list>'
        c = gr.compare_points(gr.parse_phantom_homes(old), gr.parse_phantom_homes(new))
        self.assertEqual([k for k, _, _ in c["moved"]], ["Ann"])


class Writing(unittest.TestCase):
    def test_eol_follows_existing_file(self):
        self.assertEqual(gr.eol_like(b"a\nb\n", b"x\r\ny\r\n"), b"a\r\nb\r\n")
        self.assertEqual(gr.eol_like(b"a\r\nb\r\n", b"x\ny\n"), b"a\nb\n")
        self.assertEqual(gr.eol_like(b"a\r\nb\n", b"x\r\ny\n"), b"a\r\nb\n")  # смешанный — как есть
        self.assertEqual(gr.eol_like(b"a\nb\n", None), b"a\nb\n")

    def patch(self, eol: bytes) -> bytes:
        rel = gr.TOWN_REL.encode()
        lines = [b"diff --git a/x.txt b/x.txt", b"--- a/x.txt", b"+++ b/x.txt", b"@@ -1 +1 @@", b"-a", b"+b",
                 b"diff --git b/" + rel + b" b/" + rel, b"new file mode 100644", b"index 0000000..d35ab99", b"--- /dev/null",
                 b"+++ b/" + rel, b"@@ -0,0 +1,2 @@", b"+<a>", b"+</a>",
                 b"diff --git a/y.txt b/y.txt", b"--- a/y.txt", b"+++ b/y.txt", b"@@ -1 +1 @@", b"-c", b"+d"]
        return eol.join(lines) + eol

    def test_patch_new_file_is_read_and_replaced(self):
        for eol in (b"\n", b"\r\n"):
            p = self.patch(eol)
            self.assertEqual(gr.patch_new_file(p, gr.TOWN_REL)[2], b"<a>" + eol + b"</a>" + eol)
            new = b"<a>\n<b/>\n</a>\n"
            q = gr.patch_replace_new_file(p, gr.TOWN_REL, new)
            content = new.replace(b"\n", eol)
            self.assertEqual(gr.patch_new_file(q, gr.TOWN_REL)[2], content)
            self.assertIn(b"@@ -0,0 +1,3 @@" + eol, q)
            self.assertIn(b"index 0000000.." + gr.blob_sha(content)[:7].encode() + eol, q)
            self.assertTrue(q.startswith(p[:p.index(b"diff --git b/")]))  # соседние файлы патча не тронуты
            self.assertTrue(q.endswith(p[p.index(b"diff --git a/y.txt"):]))
            self.assertEqual(q.count(b"\r\n"), q.count(b"\n") if eol == b"\r\n" else 0)

    def test_blob_sha_matches_git(self):
        self.assertEqual(gr.blob_sha(b""), "e69de29bb2d1d6434b8b29ae775ad8c2e48c5391")


if __name__ == "__main__":
    unittest.main()
