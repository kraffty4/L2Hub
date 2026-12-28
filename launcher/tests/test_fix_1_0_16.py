# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отчёт пользователя на 1.0.15 (2026-12-09): Windows с CP1252, установка Interlude из окна падала на «Скачиваю Java…» с
UnicodeEncodeError — то же, что чинили в 1.0.13, но в оконном exe. Там sys.stdout и sys.stderr — None, и pywebview при
импорте (webview/http.py) ставит на их место open(os.devnull, "w") в кодировке системы со строгими ошибками.
l2hub._utf8_stdio теперь сам ставит пустой поток в UTF-8 раньше него. В настоящем оконном exe проверено отдельно
(PyInstaller, запуск без унаследованных каналов) — здесь то же условие без сборки."""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

LAUNCHER = Path(__file__).resolve().parents[1]

CODE = r"""
import json, os, sys
sys.stdout = sys.stderr = None            # оконный exe PyInstaller
import l2hub
res = {"none_after_import": sys.stdout is None or sys.stderr is None}
# то, что делает webview/http.py при импорте
if sys.stderr is None:
    sys.stderr = open(os.devnull, "w")
if sys.stdout is None:
    sys.stdout = open(os.devnull, "w")
res["streams"] = [[s.encoding.lower(), s.errors] for s in (sys.stdout, sys.stderr)]
try:
    print("Скачиваю Java 27… ő 日本語")
    print("ошибка ő 日本語", file=sys.stderr)
    sys.stdout.flush(); sys.stderr.flush()
    res["print"] = "ok"
except Exception as e:
    res["print"] = repr(e)
json.dump(res, open(sys.argv[1], "w", encoding="utf-8"))
"""


class WindowedExeOutput(unittest.TestCase):
    def test_none_streams_become_utf8(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "res.json"
            env = {**os.environ, "PYTHONIOENCODING": "cp1252"}  # не должно помочь и не должно мешать: потоков нет
            env.pop("PYTHONUTF8", None)
            r = subprocess.run([sys.executable, "-c", CODE, str(out)], cwd=LAUNCHER, env=env, capture_output=True, timeout=60)
            self.assertEqual(r.returncode, 0, r.stderr.decode("utf-8", "replace"))
            res = json.loads(out.read_text(encoding="utf-8"))
        self.assertFalse(res["none_after_import"])
        self.assertEqual(res["streams"], [["utf-8", "replace"], ["utf-8", "replace"]])
        self.assertEqual(res["print"], "ok")


if __name__ == "__main__":
    unittest.main()
