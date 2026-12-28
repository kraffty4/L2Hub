# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отчёт пользователя на 1.0.14 (2026-12-07): установка C4 упала на шаге «Скачиваю геодату C4…» — Node в
scripts/ensure-geodata.js L2Solo не дождался соединения с l2solo.com за 30 с, повтора у них нет. Теперь архив качает
лаунчер (l2solo.ensure_geodata: попытки, докачка, архив из downloads/), а их скрипту отдаёт его с 127.0.0.1 через
L2NODE_GEODATA_URL. Без сети и без Node: «сайт» — локальный http-сервер, их скрипт перехватывается."""
import hashlib
import http.server
import tempfile
import threading
import unittest
import urllib.request
from pathlib import Path
from unittest.mock import patch

from l2hub import l2solo

DATA = bytes(range(256)) * 4000
SHA = hashlib.sha256(DATA).hexdigest()


class Site:
    """Локальный «l2solo.com»: первые cut ответов обрывает на середине, Range понимает."""

    def __init__(self, cut=0):
        self.requests = []
        site = self

        class H(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                site.requests.append(self.headers.get("Range"))
                rng = self.headers.get("Range")
                start = int(rng.split("=")[1].split("-")[0]) if rng else 0
                body = DATA[start:]
                self.send_response(206 if rng else 200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                if len(site.requests) <= cut:
                    self.wfile.write(body[: len(body) // 2])
                    self.wfile.flush()
                    self.connection.shutdown(2)
                    return
                self.wfile.write(body)

            def log_message(self, *a):
                pass

        self.srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.srv.server_address[1]}/geodata-test.zip"

    def close(self):
        self.srv.shutdown()
        self.srv.server_close()


class GeodataSource(unittest.TestCase):
    def _p(self, tmp):
        return {"id": "c4", "type": "l2solo", "server": tmp}

    def test_release_json(self):
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "scripts").mkdir()
            (Path(tmp) / "scripts" / "geodata-release.json").write_text(
                '{"schemaVersion": 1, "url": "https://l2solo.com/files/g.zip", "sha256": "%s"}' % SHA.upper(), encoding="utf-8")
            with patch.object(l2solo, "server_dir", return_value=Path(tmp)):
                self.assertEqual(l2solo.geodata_source(self._p(tmp)), ("https://l2solo.com/files/g.zip", SHA))

    def test_pinned_commit_constants(self):
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "scripts").mkdir()
            (Path(tmp) / "scripts" / "geodata-bootstrap.js").write_text(
                "const DEFAULT_URL = 'https://l2solo.com/files/geodata.zip';\nconst DEFAULT_SHA256 = '%s';\n" % SHA, encoding="utf-8")
            with patch.object(l2solo, "server_dir", return_value=Path(tmp)):
                self.assertEqual(l2solo.geodata_source(self._p(tmp)), ("https://l2solo.com/files/geodata.zip", SHA))

    def test_nothing(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(l2solo, "server_dir", return_value=Path(tmp)):
            self.assertIsNone(l2solo.geodata_source(self._p(tmp)))


class Download(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.archive = Path(self.tmp.name) / "downloads" / "geodata-test.zip"
        patcher = patch.object(l2solo.time, "sleep", lambda s: None)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.addCleanup(self.tmp.cleanup)

    def test_resume_after_cut(self):
        site = Site(cut=1)
        try:
            l2solo._download_geodata(site.url, SHA, self.archive, out=lambda s: None)
        finally:
            site.close()
        self.assertEqual(self.archive.read_bytes(), DATA)
        self.assertIsNone(site.requests[0])
        self.assertTrue(site.requests[1].startswith("bytes="), site.requests)  # докачка, а не с нуля

    def test_offline_says_where_to_put_file(self):
        site = Site()
        url = site.url
        site.close()
        with self.assertRaises(RuntimeError) as cm:
            l2solo._download_geodata(url, SHA, self.archive, out=lambda s: None)
        msg = str(cm.exception)
        self.assertIn(url, msg)
        self.assertIn(str(self.archive.parent), msg)
        self.assertIn("geodata-test.zip", msg)

    def test_bad_checksum(self):
        site = Site()
        try:
            with self.assertRaises(RuntimeError):
                l2solo._download_geodata(site.url, "0" * 64, self.archive, out=lambda s: None)
        finally:
            site.close()
        self.assertFalse(self.archive.exists())


class EnsureGeodata(unittest.TestCase):
    def test_serves_archive_to_their_script(self):
        """Архив из downloads/ уходит их скрипту с 127.0.0.1 тем же содержимым, в сеть лаунчер не ходит."""
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            (home / "downloads").mkdir()
            (home / "downloads" / "geodata-test.zip").write_bytes(DATA)
            got = {}

            def fake_exec(cmd, cwd, timeout=120, env=None):
                got["cmd"] = [str(c) for c in cmd]
                got["sha"] = env["L2NODE_GEODATA_SHA256"]
                with urllib.request.urlopen(env["L2NODE_GEODATA_URL"], timeout=10) as r:
                    got["body"] = r.read()
                return ""

            with patch.object(l2solo.paths, "HOME", home), \
                    patch.object(l2solo, "geodata_source", return_value=("https://l2solo.com/files/geodata-test.zip", SHA)), \
                    patch.object(l2solo, "_download_geodata", side_effect=AssertionError("в сеть не ходить")), \
                    patch.object(l2solo, "node_exe", return_value=Path("node.exe")), \
                    patch.object(l2solo, "server_dir", return_value=home), \
                    patch.object(l2solo, "_exec", side_effect=fake_exec):
                l2solo.ensure_geodata({"id": "c4"}, out=lambda s: None)
        self.assertEqual(got["cmd"][1], "scripts/ensure-geodata.js")
        self.assertEqual(got["sha"], SHA)
        self.assertEqual(got["body"], DATA)

    def test_install_step_uses_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            calls = []
            with patch.object(l2solo, "server_dir", return_value=Path(tmp)), \
                    patch.object(l2solo, "geodata_count", side_effect=[0, 999]), \
                    patch.object(l2solo, "geodata_needed", return_value=141), \
                    patch.object(l2solo, "ensure_geodata", side_effect=lambda p, out: calls.append(p["id"])):
                steps = dict(l2solo.install_steps({"id": "c4", "type": "l2solo", "server": tmp}))
                steps["Скачиваю геодату C4…"]()
        self.assertEqual(calls, ["c4"])


if __name__ == "__main__":
    unittest.main()
