# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""l2mapconv не понимает путей длиннее 259 знаков. При длинной папке данных он получает короткую ссылку на ту же папку заданий."""
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from l2hub import geodata

LONGEST = ".l2mapconv-export-9999999999999999-240\\11_10.l2j"  # счётчик наносекунд с запуска Windows, номер региона


@unittest.skipUnless(os.name == "nt", "предел длины пути — только в Windows")
class LongJobPath(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(self.enterContext(tempfile.TemporaryDirectory(prefix="l2hub_geo_"))).resolve()
        self.links = self.tmp / "t"
        self.links.mkdir()
        self.client, self.dest = self.tmp / "client", self.tmp / "dest"
        self.jobs = []
        self.enterContext(patch.object(geodata.tempfile, "gettempdir", return_value=str(self.links)))
        self.enterContext(patch.object(geodata.time, "sleep"))
        self.popen = self.enterContext(patch.object(geodata.subprocess, "Popen", side_effect=self.converter))
        self.built = True

    def converter(self, argv, cwd, **_kw):
        """Как l2mapconv: путь задания берёт из командной строки, длиннее 259 знаков не открывает."""
        job = Path(argv[2])
        self.assertEqual(job, cwd)
        self.assertLessEqual(len(f"{job}\\{LONGEST}"), 259)
        self.jobs.append((job, job.resolve()))
        for name in json.loads((job / "request.json").read_text(encoding="utf-8"))["maps"] if self.built else ():
            (job / f"{name}.l2j").write_bytes(b"geo")
        return Mock(**{"poll.return_value": 0 if self.built is not None else None, "wait.return_value": 0, "pid": 0})

    def work(self, length: int) -> Path:
        return self.tmp / ("w" * (length - len(str(self.tmp)) - 1))

    def build(self, work, **kw):
        return geodata.build_dir(self.client, self.dest, work, maps=["11_10", "12_10"], n_jobs=2, **kw)

    def test_limit_leaves_room_for_converter_files(self):
        self.assertEqual(geodata.JOB_PATH_MAX + 1 + len(LONGEST), 259)

    def test_long_path_goes_through_short_link(self):
        work = self.work(200)  # сама папка создаётся и без длинных путей в Windows, а временные файлы конвертера уже нет
        self.assertEqual(self.build(work), 2)
        self.assertEqual(len(self.jobs), 2)
        for job, real in self.jobs:
            self.assertEqual(job.parent.parent, self.links)
            self.assertEqual(real.parent, work)
            self.assertTrue((real / "run.log").is_file())  # журналы остались в папке данных
        self.assertEqual(sorted(f.name for f in self.dest.iterdir()), ["11_10.l2j", "12_10.l2j"])
        self.assertEqual(list(self.links.iterdir()), [])

    def test_short_path_needs_no_link(self):
        work = self.work(geodata.JOB_PATH_MAX - len("\\2026-12-22_00-00-00-2"))
        with patch("_winapi.CreateJunction", side_effect=AssertionError):
            self.assertEqual(self.build(work), 2)
        self.assertEqual([job.parent for job, _ in self.jobs], [work, work])

    def test_link_is_removed_after_failure_and_cancel(self):
        self.built = False
        with self.assertRaisesRegex(geodata.IncompleteBuild, "Не построено регионов: 2 из 2"):
            self.build(self.work(200))
        self.assertEqual(list(self.links.iterdir()), [])
        self.built = None  # ещё работает
        with patch.object(geodata, "_kill"), self.assertRaises(geodata.Cancelled):
            self.build(self.work(201), cancelled=lambda: True)
        self.assertEqual(list(self.links.iterdir()), [])
        self.assertTrue(self.work(200).is_dir() and self.work(201).is_dir())  # снята только ссылка

    def test_no_way_around_is_explained(self):
        for broken in (patch("_winapi.CreateJunction", side_effect=OSError("нельзя")),
                       patch.object(geodata.tempfile, "gettempdir", return_value="C:/" + "t" * 200)):
            with broken, self.assertRaisesRegex(RuntimeError, "Путь к папке данных слишком длинный.*ближе к корню диска"):
                self.build(self.work(200))
        self.popen.assert_not_called()


if __name__ == "__main__":
    unittest.main()
