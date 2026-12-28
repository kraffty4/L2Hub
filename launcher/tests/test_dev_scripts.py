# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Скрипты разработчика (scripts/*.ps1) и чужая база на порту 3306. Скрипты настоящие, но в копии репозитория без базы и сервера,
ответ ядра (l2hub.cli db-owner) подставной. Что слушает порт на этом компьютере, на тест не влияет."""
import io
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from l2hub import cli, servers

ROOT = Path(__file__).resolve().parents[2]
FOREIGN = {"pid": 77, "addrs": ["0.0.0.0"], "name": "mysqld.exe", "exe": r"C:\MySQL\bin\mysqld.exe", "ours": False}


class DbOwnerCommand(unittest.TestCase):
    def ask(self, foreign, running):
        out = io.StringIO()
        with patch.object(servers, "foreign_db", return_value=foreign), patch.object(servers, "db_running", return_value=running), \
                patch.object(cli, "Api", side_effect=AssertionError), patch("sys.argv", ["cli", "db-owner"]), redirect_stdout(out):
            return cli.main(), out.getvalue()

    def test_codes(self):
        self.assertEqual(self.ask(None, True)[0], 0)
        self.assertEqual(self.ask(None, False)[0], 3)
        code, text = self.ask(FOREIGN, True)
        self.assertEqual(code, 1)
        self.assertIn("mysqld.exe, PID 77", text)


@unittest.skipUnless(os.name == "nt" and shutil.which("powershell"), "нужен PowerShell")
class ScriptsAskCore(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        shutil.copytree(ROOT / "scripts", self.root / "scripts")
        self.bin = self.root / "bin"
        for d in (self.bin, self.root / "launcher", self.root / "data" / "run"):
            d.mkdir(parents=True)
        for part in ("login", "game"):
            cfg = self.root / "servers" / "x" / "server" / part / "config"
            cfg.mkdir(parents=True)
            (cfg / "Database.ini").write_text("URL = jdbc:mysql://localhost/?x\nPassword = old\n", encoding="utf-8")
        (self.root / "data" / "run" / "x.json").write_text("{}", encoding="utf-8")

    def files(self):
        return {f.relative_to(self.root).as_posix(): f.read_bytes() for f in self.root.rglob("*")
                if f.is_file() and f.parent != self.bin}

    def run_script(self, name, code, uv=True):
        """uv подменён: пишет, с чем его позвали, и отвечает нужным кодом. (код скрипта, весь вывод без пробелов и переносов)"""
        stub = self.bin / "uv.cmd"
        if uv:
            stub.write_bytes(f"@echo %*>\"%~dp0calls.txt\"\r\n@echo %L2HUB_HOME%>>\"%~dp0calls.txt\"\r\n@exit /b {code}\r\n".encode("ascii"))
        else:
            stub.unlink(missing_ok=True)
        system = Path(os.environ["SystemRoot"]) / "System32"
        env = {**os.environ, "PATH": f"{self.bin};{system};{system / 'WindowsPowerShell' / 'v1.0'}", "L2HUB_HOME": "C:/other"}
        args = ["-Id", "x"] if name.startswith("server_") else []
        before = self.files()
        r = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(self.root / "scripts" / f"{name}.ps1"), *args],
                           capture_output=True, timeout=60, env=env, cwd=self.root, creationflags=subprocess.CREATE_NO_WINDOW)
        self.assertEqual(self.files(), before, "скрипт что-то записал")
        if uv:
            command, home = (self.bin / "calls.txt").read_text(encoding="oem").split("\n")[:2]
            self.assertEqual(command.strip(), "run python -X utf8 -m l2hub.cli db-owner")
            self.assertEqual(home.strip(), str(self.root))
        return r.returncode, re.sub(r"\s+", "", (r.stdout + r.stderr).decode("oem", "replace"))

    def test_foreign_database_is_left_alone(self):
        # 1 — чужая база, 2 — сбой самой проверки
        for name, code in (("server_setup", 1), ("server_start", 1), ("db_stop", 1), ("db_start", 1), ("db_stop", 2)):
            with self.subTest(script=name, code=code):
                result, text = self.run_script(name, code)
                self.assertNotEqual(result, 0)
                self.assertIn("Скриптничегонесделал", text)

    def test_no_uv_is_refusal(self):
        result, text = self.run_script("db_stop", 0, uv=False)
        self.assertNotEqual(result, 0)
        self.assertIn("Скриптничегонесделал", text)

    def test_free_port(self):
        for name in ("server_setup", "server_start"):
            result, text = self.run_script(name, 3)
            self.assertNotEqual(result, 0)
            self.assertIn("сначалаdb_start.ps1", text)
        self.assertEqual(self.run_script("db_stop", 3), (0, ""))
        self.assertIn("mariadbd.exe", self.run_script("db_start", 3)[1])  # проверка пройдена, дальше нужна сама MariaDB

    def test_our_database_goes_on(self):
        # Проверка пройдена — каждый скрипт доходит до следующего своего шага, которому в этой копии не хватает файлов.
        self.assertIn("Ненашёлимябазы", self.run_script("server_setup", 0)[1])
        self.assertIn("Похоже,xужезапущен", self.run_script("server_start", 0)[1])
        self.assertIn("mariadb-admin.exe", self.run_script("db_stop", 0)[1])
        self.assertEqual(self.run_script("db_start", 0), (0, "MariaDBужезапущена"))


if __name__ == "__main__":
    unittest.main()
