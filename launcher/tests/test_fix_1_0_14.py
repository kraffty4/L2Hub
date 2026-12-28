# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отчёт пользователя на 1.0.13 (2026-12-05): C4 (L2Solo) не ставился — npm install падал с ERESOLVE. package-lock.json
у L2Solo в .gitignore, а зависимости в package.json — диапазонами «^»: вышедший позже коммита
@opentelemetry/exporter-trace-otlp-http 0.302.0 ломал дерево. npm install теперь идёт с --before на дату коммита
(l2solo._npm_install): при установке — дата закреплённого коммита, при обновлении — время коммита HEAD.
Без сети: команды перехватываются."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import l2solo


class NpmBefore(unittest.TestCase):
    def test_command_has_before_and_no_notifier(self):
        with patch.object(l2solo, "_npm", return_value=Path("npm.cmd")):
            cmd = l2solo._npm_install({}, "2026-10-18T23:59:59Z")
        self.assertEqual(cmd[1], "install")
        self.assertIn("--before=2026-10-18T23:59:59Z", cmd)
        self.assertIn("--ignore-scripts", cmd)
        self.assertIn("--update-notifier=false", cmd)

    def test_install_uses_pin_date(self):
        with tempfile.TemporaryDirectory() as tmp:
            calls = []
            template = {"id": "c4", "type": "l2solo", "server": tmp}
            with patch.object(l2solo, "server_dir", return_value=Path(tmp)), \
                    patch.object(l2solo, "_npm", return_value=Path("npm.cmd")), \
                    patch.object(l2solo, "_exec", side_effect=lambda cmd, *a, **k: calls.append(cmd) or ""):
                steps = dict((label, fn) for label, fn in l2solo.install_steps(template))
                steps["Ставлю зависимости npm…"]()
        self.assertEqual(len(calls), 1)
        self.assertIn(f"--before={l2solo.pin()['date']}T23:59:59Z", calls[0])

    def test_update_uses_head_commit_time(self):
        with tempfile.TemporaryDirectory() as tmp:
            ran = []

            def fake_run(p, *cmd, timeout=120):
                ran.append(cmd)
                if cmd[:2] == ("git", "log"):
                    return "2026-11-20T12:34:56+03:00\n"
                return ""

            p = {"id": "c4", "type": "l2solo", "server": tmp}
            with patch.object(l2solo, "server_dir", return_value=Path(tmp)), \
                    patch.object(l2solo, "_npm", return_value=Path("npm.cmd")), \
                    patch.object(l2solo, "_run", side_effect=fake_run), \
                    patch.object(l2solo, "npm_pending_path", return_value=Path(tmp) / "pending"), \
                    patch.object(l2solo, "update_log_path", return_value=Path(tmp) / "update.log"):
                steps = l2solo.update_steps(p, save=lambda _p: {"name": "x"})
                npm_step = next(fn for label, fn in steps if "npm" in label.lower())
                try:
                    npm_step()
                except KeyError:
                    pass  # без шага проверки state пуст; нам важна только команда npm
        installs = [c for c in ran if len(c) > 1 and c[1] == "install"]
        self.assertTrue(installs, ran)
        self.assertIn("--before=2026-11-20T12:34:56+03:00", installs[0])


if __name__ == "__main__":
    unittest.main()
