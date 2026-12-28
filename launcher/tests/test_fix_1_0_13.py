# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отзыв пользователя на 1.0.12 (2026-12-01): Windows с кодировкой CP1250 — установка High Five падала с
UnicodeEncodeError на русской строке прогресса (out=print в runtimes.install и builder.fetch_sources). Пакет при
импорте переводит stdout и stderr на UTF-8 с заменой непечатаемого (l2hub._utf8_stdio)."""
import os
import subprocess
import sys
import unittest
from pathlib import Path

LAUNCHER = Path(__file__).resolve().parents[1]


class Cp1250Output(unittest.TestCase):
    def run_with(self, encoding: str) -> subprocess.CompletedProcess:
        env = {**os.environ, "PYTHONIOENCODING": encoding}
        env.pop("PYTHONUTF8", None)
        code = "import sys, l2hub; print('Скачиваю исходники'); print('ошибка', file=sys.stderr)"
        return subprocess.run([sys.executable, "-c", code], cwd=LAUNCHER, env=env, capture_output=True, timeout=60)

    def test_russian_progress_on_cp1250(self):
        r = self.run_with("cp1250")
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf-8", "replace"))
        self.assertEqual(r.stdout.decode("utf-8").strip(), "Скачиваю исходники")
        self.assertIn("ошибка", r.stderr.decode("utf-8"))

    def test_plain_ascii_codepage(self):
        r = self.run_with("ascii")
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf-8", "replace"))
        self.assertEqual(r.stdout.decode("utf-8").strip(), "Скачиваю исходники")


if __name__ == "__main__":
    unittest.main()
