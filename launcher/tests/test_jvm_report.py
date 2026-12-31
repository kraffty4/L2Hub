# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Искусственные журналы HotSpot. Не используем логи настоящих серверов."""
import json
import os
import tempfile
import time
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, health, jvmerror, machine, paths, report

FATAL = "# A fatal error has been detected by the Java Runtime Environment:\n"
FAULT = "EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x0000000012345678, pid=42, tid=9090"


class JavaReportTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.multiple(paths, HOME=self.root, DATA=self.root / "data", DB_DIR=self.root / "db"))
        self.enterContext(patch.dict(os.environ, USERNAME="PrivateUser", COMPUTERNAME="PrivatePC"))
        self.profile = {"id": "sample", "server": "world", "type": "mobius"}
        self.server = catalog.server_dir(self.profile)
        self.enterContext(patch.object(catalog, "load_profiles", return_value={"sample": self.profile}))
        self.enterContext(patch.object(report.runtimes, "status", return_value=[]))
        self.enterContext(patch.object(report, "_db_port", return_value={}))
        self.enterContext(patch.object(health, "diagnostics", return_value=[]))
        self.now = time.time()

    def log(self, part, pid, body, age=0):
        path = self.server / part / f"hs_err_pid{pid}.log"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(body.encode("utf-8"))
        os.utime(path, (self.now - age, self.now - age))
        return path

    def test_two_recent_reports_only_across_login_and_game(self):
        self.log("game", 42, FATAL + "#  " + FAULT + "\n", 10)
        self.log("login", 43, "# Internal Error (memory.cpp:18), pid=43, tid=3\n", 20)
        self.log("game", 40, "# STATUS_HEAP_CORRUPTION\n", 30)
        self.log("login", 99, FATAL, 9 * 86400)
        self.log("game", "100_extra", FATAL)
        self.log("game/log", 33, FATAL)
        with zipfile.ZipFile(report.build()) as z:
            entries = sorted(name for name in z.namelist() if "hs_err" in name)
            self.assertEqual(entries, ["sample/game/hs_err_pid42.log", "sample/login/hs_err_pid43.log"])
            self.assertIn(FAULT, z.read(entries[0]).decode())
            self.assertIn("Internal Error", z.read(entries[1]).decode())
            summary = json.loads(z.read("summary.json"))
            self.assertIn("ramAvailableGB", summary)
            self.assertIn("commitLimitGB", summary)
            self.assertIn("commitAvailableGB", summary)
        with patch.object(jvmerror, "recent", side_effect=AssertionError), zipfile.ZipFile(report.build(logs=False)) as z:
            self.assertEqual(z.namelist(), ["summary.json"])
            self.assertNotIn("ramAvailableGB", json.loads(z.read("summary.json")))

    def test_secrets_and_environment_do_not_leave_the_file(self):
        text = FATAL + "#  " + FAULT + r"""
# Java VM: OpenJDK 64-Bit Server VM
# Problematic frame:
# V  [jvm.dll+0x12345]
# JRE version: PrivateUser on PrivatePC
# JRE version: 192.168.56.47
# JRE version: sk-nominalSecret1234
# C  [D:\outside\SensitiveFolder\PrivateUser\custom.dll+0x66]
# C  [\\Remote\PrivateShare\module.dll+0x12]
# C  [/home/private_name/libjvm.so]
# JRE version: //remote/hidden/share
# V  [../private/file]
# JRE version: D:/arbitrary/PrivatePC/PrivateUser
# V  [confidential = Private]
# JRE version: SK-VeryPrivateExample
Command Line: -Ddb.password=notforarchive -cp privatePart
---------------  T H R E A D  ---------------
Current thread: JavaThread "private_thread"
Native frames: (J=compiled Java code, j=interpreted)
V  [jvm.dll+0xfedc]
JAVA_TOOL_OPTIONS=notpublic
  Environment Variables:
PATH=D:\private_env
# Java VM: MUST_NOT_LEAK
"""
        self.log("game", 42, text)
        with zipfile.ZipFile(report.build()) as z:
            log = z.read("sample/game/hs_err_pid42.log").decode()
        self.assertIn(FAULT, log)
        self.assertIn("jvm.dll+0x12345", log)
        self.assertIn("jvm.dll+0xfedc", log)
        self.assertNotRegex(log.lower(), r"private|sensitive|remote|192\.168|nominal|home/|command line|notforarchive|notpublic|"
                                          r"environment variables|must_not_leak|[a-z]:\\")
        self.assertIn("<ip>", log)

    def test_technical_cause_survives_private_details_but_not_another_pid(self):
        f = self.log("game", 67, FATAL + "# Internal Error (C:\\Private\\cpu.cpp:8), pid=67, tid=5\n"
                     "# Java VM: OpenJDK\n# VM Arguments:\n# JRE version: MUST_NOT_LEAK\n")
        text, why = jvmerror.header(f)
        self.assertEqual(why, "Internal Error")
        self.assertIn("OpenJDK", text)
        self.assertNotRegex(text, r"Private|cpu.cpp|MUST_NOT_LEAK")
        f = self.log("game", 68, FATAL + "# Internal Error (C:\\Private\\cpu.cpp:8), pid=67, tid=5\n")
        self.assertEqual(jvmerror.header(f), ("", ""))

    def test_native_memory_message_precedes_later_details(self):
        msg = "There is insufficient memory for the Java Runtime Environment to continue."
        f = self.log("game", 72, f"# {msg}\n# Native memory allocation (mmap) failed to map 1048576 bytes.\n"
                     "# Out of Memory Error (os_windows.cpp:482), pid=72, tid=5\n")
        text, why = jvmerror.header(f)
        self.assertEqual(why, msg)
        self.assertIn("1048576 bytes", text)

    def test_prefix_only_and_old_files(self):
        self.log("game", 90, FATAL, age=8 * 86400)
        self.assertEqual(jvmerror.recent(self.server), [])
        f = self.log("login", 52, "# Out of Memory Error (allocation.cpp:34)\n" + "# V  [jvm.dll+0x444]\n" * 16000 + "# SIGSEGV\n")
        text, why = jvmerror.header(f)
        self.assertIn("Out of Memory Error", why)
        self.assertNotIn("SIGSEGV", text)
        self.assertLessEqual(len(text.encode()), 200 * 1024)
        with patch.object(Path, "open", side_effect=PermissionError):
            self.assertEqual(jvmerror.header(f), ("", ""))

    def test_commit_is_not_total_pagefile_or_free_ram(self):
        info = machine._PerformanceInfo(PageSize=4096, CommitTotal=3 * 2**18, CommitLimit=10 * 2**18)
        with (patch.object(machine, "_performance_info", return_value=info),
              patch.object(machine.psutil, "virtual_memory") as ram):
            ram.return_value.total, ram.return_value.available = 8 * 2**30, 2**30
            self.assertEqual(machine.memory_status(), {"ramGB": 8.0, "ramAvailableGB": 1.0,
                                                       "commitLimitGB": 10.0, "commitAvailableGB": 7.0})
            info.CommitTotal = 12 * 2**18
            self.assertEqual(machine.memory_status()["commitAvailableGB"], 0)
        with patch.object(machine, "_performance_info", return_value=None):
            self.assertIsNone(machine.memory_status()["commitAvailableGB"])
            self.assertGreater(machine.memory_status()["ramGB"], 0)
