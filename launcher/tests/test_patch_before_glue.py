# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патчи Mobius ложатся раньше врезок модуля (phantoms/<хроника>/glue.patch), поэтому опираться на строки врезок им нельзя.

2026-12-26: патч 0751 для Interlude был снят с уже собранного дерева и содержал условие, которое появляется только из glue.patch. Быстрая
проверка компиляции этого не видит, сборка с нуля падает."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def lines(data):
    """(файл, знак, строка) для каждой строки кусков патча."""
    name, rows = None, data.decode("utf-8", "replace").replace("\r\n", "\n").split("\n")
    for i, row in enumerate(rows):
        if row.startswith("+++ "):
            name = row[4:].split("\t")[0].removeprefix("b/")
        elif row.startswith("--- ") and rows[i + 1:i + 2] and rows[i + 1].startswith("+++ "):
            continue
        elif name and row[:1] in (" ", "-", "+"):
            yield name, row[0], row[1:].strip()


def leaning(patches, glue):
    """Строки, которых патч ждёт в файле, а приносит их только glue: [(номер патча, файл, строка)]."""
    rows = list(lines(glue))
    known = {(f, s) for f, sign, s in rows if sign != "+"}
    # Короткая строка («final String text = message.toLowerCase();») может стоять в чистом файле и сама, вне кусков glue.
    only = {(f, s) for f, sign, s in rows if sign == "+" and len(s) > 60} - known
    found = []
    for name, data in patches:
        rows = list(lines(data))
        only -= {(f, s) for f, sign, s in rows if sign == "+"}
        found += [(name, f, s) for f, sign, s in rows if sign != "+" and (f, s) in only]
    return found


class PatchBeforeGlue(unittest.TestCase):
    def test_patches_do_not_lean_on_glue(self):
        seen = 0
        for glue in sorted((ROOT / "phantoms").glob("*/glue.patch")):
            chronicle = glue.parent.name
            patches = [(p.name, p.read_bytes()) for p in sorted((ROOT / "patches" / chronicle).glob("*.patch"))]
            seen += len(patches)
            self.assertEqual(leaning(patches, glue.read_bytes()), [], chronicle)
        self.assertGreater(seen, 500)

    def test_the_check_sees_the_mistake(self):
        glue = b"--- a/A.java\n+++ b/A.java\n@@ -1,3 +1,4 @@\n one\n-if (automaticLootIsOn(player) && herbsAreOn(player) && itemIsWanted)\n+if (automaticLootIsOn(player) && herbsAreOn(player) && itemIsWanted || hunter)\n two\n"
        good = b"--- a/A.java\n+++ b/A.java\n@@ -1,3 +1,3 @@\n one\n-if (automaticLootIsOn(player) && herbsAreOn(player) && itemIsWanted)\n+if (automaticLootIsOn(player) && herbsAreOn(player) && harmless)\n two\n"
        bad = good.replace(b"itemIsWanted)", b"itemIsWanted || hunter)").replace(b"harmless)", b"harmless || hunter)")
        self.assertEqual(leaning([("0751", good)], glue), [])
        self.assertEqual([row[0] for row in leaning([("0751", bad)], glue)], ["0751"])


if __name__ == "__main__":
    unittest.main()
