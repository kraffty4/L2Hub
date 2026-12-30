# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Скрипты датапака зовут классы доски из модуля, а собирает их сервер при старте, все разом: пропал метод — не загрузится ни один скрипт.
Поэтому всё, что зовут патчи High Five, должно быть в классах доски и открыто наружу."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CLASSES = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom"
CALL = re.compile(r"\b(PhantomBoard\w*|PhantomSignsPage)\.(\w+)\(")


class BoardScriptApi(unittest.TestCase):
    def test_scripts_call_what_exists(self):
        calls = {}
        for file in sorted((ROOT / "patches/ct26_highfive").glob("0*.patch")):
            text = file.read_text(encoding="utf-8", errors="replace")
            for part in re.split(r"(?m)^(?=diff --git )", text):
                if "+++ b/dist/game/data/scripts/" not in part:
                    continue
                for row in part.splitlines():
                    if row.startswith("+"):
                        for name, method in CALL.findall(row):
                            calls.setdefault((name, method), file.name)
        self.assertGreater(len(calls), 10)
        missing = []
        for (name, method), file in sorted(calls.items()):
            source = CLASSES / f"{name}.java"
            code = source.read_text(encoding="utf-8") if source.is_file() else ""
            if not re.search(rf"(?m)^\t+public (?:static |synchronized |final )*[\w<>\[\], .]+ {method}\(", code):
                missing.append(f"{name}.{method} ({file})")
        self.assertEqual(missing, [])


if __name__ == "__main__":
    unittest.main()
