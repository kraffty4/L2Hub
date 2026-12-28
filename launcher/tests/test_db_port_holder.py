# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Порт базы держит не наша MariaDB: «Проверить всё» и отчёт это называют (1.3.8); запуск, установка и разрушающие действия
с базой отказывают, «Стоп» её не гасит, откат создаёт базу хроники в нашей MariaDB, если её там нет (1.3.9). Окно не выдаёт
чужую базу за свою, права GM и прочие записи в неё не идут, а MariaDB из нашей папки с другой папкой данных — тоже чужая."""
import json
import os
import socket
import tempfile
import threading
import time
import zipfile
from pathlib import Path
from unittest import TestCase
from unittest.mock import MagicMock, call, patch

from l2hub import api, backups, health, modes, paths, report, servers, space, wipe

OURS = paths.MARIA_BIN / "mariadbd.exe"
P = {"id": "example"}
MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe"
FOREIGN = {"pid": 77, "addrs": ["0.0.0.0"], "name": "mysqld.exe", "exe": MYSQL, "ours": False}


class PortMocks(TestCase):
    """Таблица сокетов, процессы и ответ базы — заглушками; тестов здесь нет, только общая подготовка."""

    def setUp(self):
        for key in ("listeners", "process", "_identity", "own_db", "_db_datadir", "_our_data_dir"):
            obj = patch.object(servers, key)
            setattr(self, key, obj.start())
            self.addCleanup(obj.stop)
        self.own_db.return_value = False
        self.process.return_value = None
        self._identity.return_value = (None, None)
        self._db_datadir.return_value = None  # по умолчанию база на запрос не отвечает
        self._our_data_dir.return_value = (True, None)  # MariaDB из нашей runtime работает с нашей папкой данных
        servers._asked.clear()

    def checks(self):
        return health._db_port_checks(P, 3306, "MariaDB")

    def ours_on(self, pid=54):
        self.listeners.return_value = [("127.0.0.1", pid)]
        self.process.side_effect = lambda p, exe=None: object() if p == pid and exe == OURS else None


class DbPortHolderTest(PortMocks):
    def test_our_db_is_silent(self):
        self.ours_on()
        self.assertEqual(servers.db_holders(), [{"pid": 54, "addrs": ["127.0.0.1"], "name": "mariadbd.exe", "exe": str(OURS), "ours": True}])
        self.assertIsNone(servers.foreign_db())
        self.assertEqual(self.checks(), [("ok", "Порт базы 3306", "слушает 127.0.0.1 · MariaDB", "")])
        self._identity.assert_not_called()
        self._db_datadir.assert_not_called()

    def test_foreign_process(self):
        self.listeners.return_value = [("0.0.0.0", 77), ("::", 77)]
        self._identity.return_value = ("mysqld.exe", MYSQL)
        holders = servers.db_holders()
        self.assertEqual(holders, [{"pid": 77, "addrs": ["0.0.0.0", "::"], "name": "mysqld.exe", "exe": MYSQL, "ours": False}])
        port, who = self.checks()
        self.assertEqual(port[:3], ("warn", "Порт базы 3306", "слушает все сети (0.0.0.0), все сети (::) · mysqld.exe"))
        self.assertEqual(who[:2], ("bad", "Чья база на порту 3306"))
        self.assertEqual(who[2], "порт держит не MariaDB из папки L2Hub: mysqld.exe, PID 77, " + MYSQL)
        self.assertIn("и сервер на чужой базе не запустит", who[3])
        self.assertIn("Останови ту базу", who[3])
        self.assertIn("вкладка «Бэкапы» → «Сделать бэкап»", who[3])
        self._db_datadir.assert_not_called()  # путь exe решил сам: базу не спрашиваем

    def test_foreign_mariadb_of_another_folder(self):
        # Тот же mariadbd.exe, но не из нашей папки (другая установка MariaDB, XAMPP): путь решает, а не имя.
        self.listeners.return_value = [("127.0.0.1", 81)]
        self._identity.return_value = ("mariadbd.exe", r"C:\xampp\mysql\bin\mariadbd.exe")
        self.assertIs(servers.db_holders()[0]["ours"], False)
        self.assertEqual(self.checks()[1][0], "bad")

    def test_foreign_on_loopback_is_not_green(self):
        self.listeners.return_value = [("127.0.0.1", 81)]
        self._identity.return_value = ("python.exe", r"C:\tools\python.exe")
        port, who = self.checks()
        self.assertEqual(port, ("warn", "Порт базы 3306", "слушает 127.0.0.1 · python.exe", "Порт занят, но не базой L2Hub"))
        self.assertEqual(who[0], "bad")

    def test_no_access_to_process(self):
        self.listeners.return_value = [("0.0.0.0", 90)]
        self._identity.return_value = ("mysqld.exe", None)  # имя Windows дала, путь — нет
        h = servers.db_holders()[0]
        self.assertIs(h["ours"], False)
        self.assertIn("нет доступа к процессу", servers.db_holder_text(h))
        self._identity.return_value = ("mariadbd.exe", None)  # то же имя, что у нашей: по процессу не узнать, спрашиваем базу
        self.assertIsNone(servers.db_holders()[0]["ours"])
        port, who = self.checks()
        self.assertTrue(port[2].endswith("· mariadbd.exe"))
        self.assertEqual(who[2], "порт держит не MariaDB из папки L2Hub: mariadbd.exe, PID 90; путь к программе не прочитать — "
                                 "нет доступа к процессу; на запрос L2Hub та база не ответила")
        self._identity.return_value = (None, None)  # ничего не дали
        self.assertIn("процесс PID 90, сведений о нём нет", self.checks()[1][2])
        self.listeners.return_value = [("0.0.0.0", None)]  # PID не назван
        self.assertIn("Windows не назвала процесс", self.checks()[1][2])

    def test_unknown_holder_asks_datadir(self):
        self.listeners.return_value = [("127.0.0.1", 91)]
        self._identity.return_value = ("mariadbd.exe", None)
        # Совпала с нашей папкой данных — наша, хоть MariaDB и пишет её по-своему: «/» вместо «\», другой регистр, «/» в конце.
        self._db_datadir.return_value = str(paths.DB_DIR).upper().replace("\\", "/") + "/"
        self.assertIsNone(servers.foreign_db())
        self.assertEqual(len(self.checks()), 1)
        # Другая папка данных — чужая, и в тексте видно, какая.
        self._db_datadir.return_value = "C:\\OldMobius\\mysql\\data\\"
        h = servers.foreign_db()
        self.assertEqual((h["ours"], h["asked"], h["pid"]), (False, True, 91))
        self.assertIn("папка данных той базы — C:\\OldMobius\\mysql\\data\\", servers.db_holder_text(h))
        # Не ответила — тоже чужая: запуск лучше остановить, чем писать мир неизвестно куда.
        self._db_datadir.return_value = None
        self.assertIn("та база не ответила", servers.db_holder_text(servers.foreign_db()))

    def test_own_db_bundle_untouched(self):
        self.own_db.return_value = True
        self.listeners.return_value = [("127.0.0.1", 99)]
        self._identity.return_value = ("mysqld.exe", r"D:\la2offline\mysql\bin\mysqld.exe")
        self.assertEqual(self.checks(), [("ok", "Порт базы 3306", "слушает 127.0.0.1 · MariaDB", "")])

    def test_report_names_holder_without_user(self):
        user = os.environ.get("USERNAME") or "someone"
        self.listeners.return_value = [("0.0.0.0", 77)]
        self._identity.return_value = ("mysqld.exe", rf"C:\Users\{user}\db\bin\mysqld.exe")
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"USERNAME": user}), \
                patch.object(report.paths, "DATA", Path(tmp)), patch.object(report.paths, "DB_DIR", Path(tmp) / "mariadb"), \
                patch.object(report.catalog, "load_profiles", return_value={}), \
                patch.object(report.runtimes, "status", return_value=[]):
            with zipfile.ZipFile(report.build()) as z:
                summary = json.loads(z.read("summary.json"))
        h = summary["dbPort"]["holders"][0]
        self.assertEqual((h["pid"], h["name"], h["ours"], h["addrs"]), (77, "mysqld.exe", False, ["0.0.0.0"]))
        self.assertNotIn(user, h["exe"])
        self.assertIn("<user>", h["exe"])


class OurExeOtherDataTest(PortMocks):
    """Порт держит mariadbd.exe из нашей runtime, но с другой папкой данных: это чужая база, а не наша."""

    def test_other_datadir_is_foreign(self):
        self.ours_on()
        self._our_data_dir.return_value = (False, r"D:\other\data")
        h = servers.foreign_db()
        self.assertEqual((h["ours"], h["datadir"]), (False, r"D:\other\data"))
        self._db_datadir.assert_not_called()  # командная строка решила сама
        self.assertEqual(servers.db_holder_text(h), f"порт держит MariaDB из папки L2Hub, но с другой папкой данных: mariadbd.exe, PID 54, {OURS}; "
                                                    r"папка данных той базы — D:\other\data")
        self.assertFalse(servers.our_db_running())
        self.assertEqual(self.checks()[1][0], "bad")
        with self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят"):
            servers.start_db(P)

    def test_unclear_command_line_asks_database(self):
        self.ours_on()
        self._our_data_dir.return_value = (None, None)
        self._db_datadir.return_value = str(paths.DB_DIR)
        self.assertIsNone(servers.foreign_db())
        self.assertTrue(servers.our_db_running())
        servers._asked.clear()
        self._db_datadir.return_value = None  # другой пароль root: не ответила — чужая, а не «неизвестно, значит, наша»
        self.assertIn("её папку данных не узнать", servers.db_holder_text(servers.foreign_db()))
        self.assertFalse(servers.our_db_running())

    def test_stop_db_leaves_it(self):
        self.ours_on()
        self._our_data_dir.return_value = (False, r"D:\other\data")
        with patch.object(servers, "_no_window") as shutdown:
            servers.stop_db(P)
        shutdown.assert_not_called()

    def test_window_poll_does_not_ask_every_time(self):
        self.listeners.return_value = [("127.0.0.1", 91)]
        self._identity.return_value = ("mariadbd.exe", None)
        for _ in range(3):
            self.assertIsNotNone(servers.foreign_db(cached=True))
        self.assertEqual(self._db_datadir.call_count, 1)
        servers.foreign_db()  # запуск и записи спрашивают заново
        self.assertEqual(self._db_datadir.call_count, 2)
        self.listeners.return_value = [("127.0.0.1", 92)]  # другой процесс — прежний ответ не про него
        servers.foreign_db(cached=True)
        self.assertEqual(self._db_datadir.call_count, 3)


class CommandLineTest(TestCase):
    """_our_data_dir: чья папка данных у MariaDB из нашей runtime — по её командной строке."""

    def ask(self, *args):
        with patch.object(servers.psutil, "Process") as proc:
            proc.return_value.cmdline.return_value = [str(OURS), *args]
            return servers._our_data_dir(5)

    def test_variants(self):
        ini = paths.DB_DIR / "my.ini"
        self.assertEqual(self.ask(f"--defaults-file={ini}"), (True, None))
        self.assertEqual(self.ask(f"--defaults-file={ini.as_posix().upper()}"), (True, None))
        self.assertEqual(self.ask(f"--datadir={paths.DB_DIR}\\"), (True, None))
        self.assertEqual(self.ask("--no-defaults", r"--datadir=D:\other"), (False, r"D:\other"))
        self.assertEqual(self.ask(f"--defaults-file={ini}", r"--datadir=D:\other"), (False, r"D:\other"))
        self.assertEqual(self.ask(r"--defaults-file=D:\other\my.ini"), (None, None))
        self.assertEqual(self.ask(), (None, None))
        with patch.object(servers.psutil, "Process", side_effect=servers.psutil.AccessDenied(5)):
            self.assertEqual(servers._our_data_dir(5), (None, None))


class StartDbRefusalTest(PortMocks):
    """start_db (1.3.9): порт занят нашей MariaDB — работаем с ней, чужой базой — отказ, ничего не запуская."""

    def setUp(self):
        super().setUp()
        for key in ("_hidden_console", "_start_bundle_db", "fix_my_ini"):
            obj = patch.object(servers, key)
            setattr(self, key, obj.start())
            self.addCleanup(obj.stop)

    def start(self, p=P):
        servers.start_db(p)

    def test_our_db_goes_on(self):
        self.ours_on()
        self.start()
        self._hidden_console.assert_not_called()

    def test_foreign_refused_with_name(self):
        self.listeners.return_value = [("0.0.0.0", 77)]
        self._identity.return_value = ("mysqld.exe", MYSQL)
        with self.assertRaises(RuntimeError) as cm:
            self.start()
        msg = str(cm.exception)
        self.assertTrue(msg.startswith("Порт базы 3306 занят: порт держит не MariaDB из папки L2Hub: mysqld.exe, PID 77, " + MYSQL))
        self.assertIn("свою MariaDB не запускает", msg)
        self.assertIn("сначала сделай бэкап (вкладка «Бэкапы» → «Сделать бэкап»)", msg)
        self._hidden_console.assert_not_called()
        self.fix_my_ini.assert_not_called()

    def test_unknown_holder(self):
        self.listeners.return_value = [("127.0.0.1", 91)]
        self._identity.return_value = ("mariadbd.exe", None)
        self._db_datadir.return_value = str(paths.DB_DIR) + "\\"
        self.start()  # datadir совпал — наша
        self._db_datadir.return_value = "D:\\xampp\\mysql\\data"
        with self.assertRaisesRegex(RuntimeError, r"папка данных той базы — D:\\xampp\\mysql\\data\. L2Hub"):
            self.start()
        self._db_datadir.return_value = None
        with self.assertRaisesRegex(RuntimeError, "на запрос L2Hub та база не ответила"):
            self.start()
        self._hidden_console.assert_not_called()

    def test_own_db_bundle_not_checked(self):
        # Сборка со своей базой (La2offline): её база — её дело, наш разбор порта не зовётся.
        self.own_db.return_value = True
        self.listeners.return_value = [("0.0.0.0", 77)]
        self._identity.return_value = ("mysqld.exe", MYSQL)
        with patch.object(servers, "foreign_db") as foreign:
            self.start({"id": "la2offline"})
        foreign.assert_not_called()
        self._start_bundle_db.assert_called_once()

    def test_free_port_starts_ours(self):
        self.listeners.return_value = []
        with patch.object(servers, "_wait_start"), patch.object(servers, "foreign_db") as foreign, \
                patch.object(Path, "exists", return_value=True):
            self.start()
        foreign.assert_not_called()
        self._hidden_console.assert_called_once()

    def test_server_setup_refuses(self):
        self.listeners.return_value = [("0.0.0.0", 77)]
        self._identity.return_value = ("mysqld.exe", MYSQL)
        with tempfile.TemporaryDirectory() as tmp, patch.object(api.builder.paths, "SERVERS", Path(tmp)), \
                patch.object(api.builder, "_db_state") as state:
            (Path(tmp) / "x" / "server").mkdir(parents=True)
            with self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят"):
                api.builder.server_setup({"id": "x"})
        state.assert_not_called()


class StartOrderTest(TestCase):
    """Отказ — первым шагом запуска: до бэкапа «перед запуском», мозгов, логина и гейма; L2Solo не трогается."""

    def steps(self, p):
        a = api.Api.__new__(api.Api)
        captured = {}
        with patch.object(api.catalog, "profile", return_value=p), \
                patch.object(api.Api, "_start_job", side_effect=lambda cid, action, steps, *x, **k: captured.update(steps=steps) or {"ok": True}), \
                patch.object(api.network, "state", return_value={"kind": "local"}), \
                patch.object(api.servers, "brain_port", return_value=None):
            self.assertEqual(a.play(p["id"], with_client=False), {"ok": True})
        return captured["steps"]

    def test_refusal_before_backup(self):
        steps = self.steps({"id": "example", "type": "mobius"})
        self.assertEqual(steps[0][0], "Запускаю базу…")
        job = api.Job("example", "start", steps)
        foreign = {"pid": 77, "addrs": ["0.0.0.0"], "name": "mysqld.exe", "exe": MYSQL, "ours": False}
        with patch.object(api.servers, "db_running", return_value=True), patch.object(api.servers, "foreign_db", return_value=foreign), \
                patch.object(api.servers, "own_db", return_value=False), patch.object(api.backups, "auto") as auto, \
                patch.object(api.servers, "start_part") as part, patch.object(api, "_sync_world_texts") as texts, \
                patch("traceback.print_exc"):
            job.run()
        self.assertTrue(job.done)
        self.assertTrue(job.error.startswith("Порт базы 3306 занят: порт держит не MariaDB из папки L2Hub: mysqld.exe, PID 77"))
        self.assertEqual(job.index, 0)
        auto.assert_not_called()
        part.assert_not_called()
        texts.assert_not_called()

    def test_l2solo_untouched(self):
        with patch.object(api.l2solo, "play_steps", return_value=[("шаг", MagicMock())]) as steps, \
                patch.object(api.servers, "foreign_db") as foreign:
            self.assertEqual(self.steps({"id": "c4", "type": api.l2solo.TYPE}), steps.return_value)
        foreign.assert_not_called()

    def test_install_refuses_before_download(self):
        a = api.Api.__new__(api.Api)
        a._install_pins = {"x": {"build": "B", "commit": "0" * 40, "date": "2026-01-01"}}
        foreign = {"pid": 77, "addrs": ["0.0.0.0"], "name": "mysqld.exe", "exe": MYSQL, "ours": False}
        with patch.object(api.catalog, "load_catalog", return_value=[{"id": "x", "server": "mobius"}]), \
                patch.object(api.catalog, "load_profiles", return_value={}), patch.object(api.paths, "check_home", return_value=None), \
                patch.object(api.Api, "running", return_value=None), patch.object(api.servers, "foreign_db", return_value=foreign), \
                patch.object(api.Api, "_start_job") as job, patch.object(api.runtimes, "status") as runtimes:
            r = a.install("x")
        self.assertFalse(r["ok"])
        self.assertTrue(r["error"].startswith("Порт базы 3306 занят"))
        job.assert_not_called()
        runtimes.assert_not_called()


    def test_restart_refuses_before_stopping_game(self):
        a = api.Api.__new__(api.Api)
        with patch.object(api.catalog, "profile", return_value={"id": "example", "type": "mobius"}), \
                patch.object(api.servers, "foreign_db", return_value=FOREIGN), patch.object(api.Api, "_start_job") as job:
            r = a.restart_game("example")
        self.assertFalse(r["ok"])
        self.assertTrue(r["error"].startswith("Порт базы 3306 занят"))
        job.assert_not_called()

    def test_start_part_refuses(self):
        p = {"id": "example", "type": "mobius", "ports": {"db": 3306, "login": 2106, "game": 7777}, "server": "servers/example/server"}
        with patch.object(servers, "foreign_db", return_value=FOREIGN), patch.object(servers, "part_process", return_value=None), \
                patch.object(servers, "_hidden_console") as run, patch.object(servers.gmshop, "apply") as shop:
            for part in ("login", "game"):
                with self.subTest(part), self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят"):
                    servers._start_part(p, part)
        run.assert_not_called()
        shop.assert_not_called()


class WindowTest(TestCase):
    """Окно на чужой базе: не «работает только база», а занятый порт с именем того, кто его держит."""

    P = {"id": "example", "type": "mobius", "database": "exampledb", "server": "servers/example/server", "client": {},
         "ports": {"db": 3306, "login": 2106, "game": 7777}}

    def setUp(self):
        self.foreign = patch.object(servers, "foreign_db", return_value=FOREIGN)
        for obj in (self.foreign, patch.object(servers, "db_running", return_value=True), patch.object(servers, "listeners", return_value=[]),
                    patch.object(servers, "part_process", return_value=None), patch.object(servers, "brain_port", return_value=None)):
            obj.start()
            self.addCleanup(obj.stop)

    def test_state(self):
        db = health.state(self.P)["db"]
        self.assertEqual((db["state"], db["foreign"]), ("bad", servers.db_holder_text(FOREIGN)))
        with patch.object(servers, "foreign_db", return_value=None):
            db = health.state(self.P)["db"]
        self.assertEqual((db["state"], "foreign" in db), ("on", False))

    def test_own_db_bundle_not_judged(self):
        with patch.object(servers, "own_db", return_value=True), patch.object(servers, "db_engine", return_value="MySQL 5.0"):
            self.assertEqual(health.state(self.P)["db"]["state"], "on")
            self.assertTrue(servers.db_ready(self.P))

    def test_not_offered_to_stop(self):
        a = api.Api.__new__(api.Api)
        with patch.object(api.catalog, "load_profiles", return_value={"example": self.P}):
            self.assertIsNone(a.db_alone())
            self.assertFalse(a.stop_db("example")["ok"])

    def test_reads_treat_it_as_stopped(self):
        self.assertFalse(servers.db_ready(self.P))
        with patch.object(space.wipe, "_sql") as sql:
            self.assertIsNone(space._db_size(self.P))
        sql.assert_not_called()

    def test_dock_and_card_texts(self):
        js = (paths.PACKAGE / "ui" / "app.js").read_text(encoding="utf-8")
        for text in ("Порт базы занят чужой базой", "<span>${esc(db.foreign)}</span>", """[data-act="db"]').hidden = !!last.components?.db?.foreign"""):
            self.assertIn(text, js)


class ForeignWritesTest(TestCase):
    """Записи мимо _with_mariadb: права GM, db_query и db_script, заливка своей сборки по правилам."""

    def setUp(self):
        for obj in (patch.object(servers, "db_running", return_value=True), patch.object(servers, "port_open", return_value=True),
                    patch.object(servers, "foreign_db", return_value=FOREIGN)):
            obj.start()
            self.addCleanup(obj.stop)
        self.p = {"id": "example", "type": "mobius", "database": "exampledb", "ports": {"db": 3306}}

    def test_gm_rights_refused(self):
        a = api.Api.__new__(api.Api)
        with patch.object(api.catalog, "profile", return_value=self.p), patch.object(api, "_access_levels", return_value={0: "", 100: "GM"}), \
                patch.object(servers, "db_query") as query:
            for r in (a.set_access("example", "Player", 100), a.characters("example")):
                self.assertFalse(r["ok"])
                self.assertTrue(r["error"].startswith("Порт базы 3306 занят: порт держит не MariaDB из папки L2Hub: mysqld.exe"))
            query.assert_not_called()

    def test_gm_rights_with_stopped_db(self):
        a = api.Api.__new__(api.Api)
        with patch.object(api.catalog, "profile", return_value=self.p), patch.object(api, "_access_levels", return_value={100: "GM"}), \
                patch.object(servers, "db_running", return_value=False), patch.object(servers, "db_query") as query:
            self.assertIn("База выключена", a.set_access("example", "Player", 100)["error"])
        query.assert_not_called()

    def test_client_never_reaches_foreign(self):
        with patch.object(servers.subprocess, "run") as run:
            for fn in (servers.db_query, servers.db_script):
                with self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят"):
                    fn(self.p, "UPDATE characters SET accesslevel=100")
        run.assert_not_called()

    def test_setup_rules_refuses(self):
        kind = {"database": {"sql": "sql", "keys": {}, "url": "", "files": []}}
        with patch.object(servers, "bundle", return_value=kind), patch.object(api.builder.catalog, "server_dir", return_value=Path("x")), \
                patch.object(api.builder, "_mysql") as mysql:
            with self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят"):
                api.builder.setup_rules(self.p)
        mysql.assert_not_called()

    def test_failed_backup_names_foreign_db(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(backups, "backup_dir", return_value=Path(tmp)), \
                patch.object(backups, "_dump", side_effect=RuntimeError("mariadb-dump: Access denied")):
            with self.assertRaisesRegex(RuntimeError, "^Бэкап не снят.*mysqld.exe.*Ответ базы: mariadb-dump: Access denied"):
                backups.make(self.p, "manual")
            self.assertEqual(list(Path(tmp).iterdir()), [])


class SilentPortTest(TestCase):
    """Программа держит порт базы, принимает соединение и молчит: бэкап отказывает за секунды, а не ждёт mariadb-dump 10 минут."""

    def listen(self, say=None):
        server = socket.create_server(("127.0.0.1", 0))

        def serve():
            held = []
            while True:
                try:
                    held.append(server.accept()[0])
                except OSError:
                    for s in held:
                        s.close()
                    return
                if say:
                    held[-1].sendall(say)
        thread = threading.Thread(target=serve, daemon=True)
        thread.start()
        self.addCleanup(thread.join, 5)
        self.addCleanup(server.close)
        return server.getsockname()[1]

    def test_greeting_or_silence(self):
        self.assertTrue(servers.db_silent(self.listen(), 0.3))
        self.assertTrue(servers.db_silent(self.listen(b"SSH-2.0-x\r\n"), 0.3))
        self.assertFalse(servers.db_silent(self.listen(b"\x4a\x00\x00\x00\x0a8.0.40\x00"), 0.3))
        self.assertFalse(servers.db_silent(self.listen(b"\x45\x00\x00\x00\xff\x6a\x04"), 0.3))  # отказ базы: текст назовёт клиент
        free = socket.create_server(("127.0.0.1", 0))
        port = free.getsockname()[1]
        free.close()
        self.assertFalse(servers.db_silent(port, 0.3))

    def test_backup_refuses_fast(self):
        port, real = self.listen(), servers.db_silent
        with tempfile.TemporaryDirectory() as tmp, patch.object(backups, "backup_dir", return_value=Path(tmp)), \
                patch.object(servers, "db_running", return_value=True), patch.object(servers, "foreign_db", return_value=FOREIGN), \
                patch.object(servers, "db_silent", side_effect=lambda: real(port)), patch.object(backups, "_dump") as dump:
            start = time.monotonic()
            with self.assertRaisesRegex(RuntimeError, "^Бэкап не снят, на порту 3306 не база данных.*mysqld.exe, PID 77.*Останови эту программу"):
                backups.make({"id": "example", "type": "mobius", "database": "exampledb", "ports": {"db": 3306}}, "manual")
            self.assertLess(time.monotonic() - start, 6)
            self.assertEqual(list(Path(tmp).iterdir()), [])
        dump.assert_not_called()


class IdentityTest(TestCase):
    def test_access_denied_is_none(self):
        import psutil

        class Denied:
            def name(self):
                return "mysqld.exe"

            def exe(self):
                raise psutil.AccessDenied(5)

        with patch.object(servers.psutil, "Process", return_value=Denied()):
            self.assertEqual(servers._identity(5), ("mysqld.exe", None))
        with patch.object(servers.psutil, "Process", side_effect=psutil.AccessDenied(5)):
            self.assertEqual(servers._identity(5), (None, None))


class DatadirTest(TestCase):
    """_db_datadir: ответ клиента MariaDB → папка; ошибка, таймаут, нет клиента или client.cnf → None."""

    def run_with(self, **kw):
        with tempfile.TemporaryDirectory() as tmp:
            cnf = Path(tmp) / "client.cnf"
            cnf.write_text("[client]\n", encoding="utf-8")
            with patch.object(servers.paths, "CLIENT_CNF", cnf), patch.object(Path, "is_file", return_value=True), \
                    patch.object(servers.subprocess, "run", **kw) as run:
                out = servers._db_datadir()
        return out, run

    def test_answer(self):
        out, run = self.run_with(return_value=MagicMock(returncode=0, stdout=b"C:\\L2Hub\\data\\mariadb\\\r\n"))
        self.assertEqual(out, "C:\\L2Hub\\data\\mariadb\\")
        cmd = run.call_args[0][0]
        self.assertTrue(cmd[1].startswith("--defaults-extra-file="))  # файл опций — первым ключом, иначе клиент его не примет
        self.assertIn("SELECT @@datadir", cmd)
        self.assertLessEqual(run.call_args[1]["timeout"], 10)

    def test_failures(self):
        self.assertIsNone(self.run_with(return_value=MagicMock(returncode=1, stdout=b""))[0])
        self.assertIsNone(self.run_with(side_effect=servers.subprocess.TimeoutExpired("mariadb", 6))[0])
        self.assertIsNone(self.run_with(side_effect=OSError("нет файла"))[0])


class ForeignDbGuardTest(TestCase):
    """Чужая база на порту (1.3.9): «Стоп» её не гасит, разрушающие действия отказывают до первого шага, бэкап снимается."""

    def setUp(self):
        for obj in (patch.object(servers, "db_running", return_value=True), patch.object(servers, "foreign_db", return_value=FOREIGN)):
            obj.start()
            self.addCleanup(obj.stop)

    def test_stop_db_leaves_foreign(self):
        with patch.object(servers, "own_db", return_value=False), patch.object(servers, "_no_window") as shutdown, \
                patch.object(servers, "wait_port") as wait:
            servers.stop_db(P)
        shutdown.assert_not_called()
        wait.assert_not_called()

    def test_with_mariadb_refuses(self):
        fn = MagicMock()
        with patch.object(servers, "start_db") as start, patch.object(servers, "stop_db") as stop:
            with self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят: порт держит не MariaDB из папки L2Hub: mysqld.exe"):
                backups._with_mariadb(fn)
            fn.assert_not_called()
            backups._with_mariadb(fn, foreign_ok=True)  # бэкап с той базы — первый шаг переезда
            fn.assert_called_once()
        start.assert_not_called()
        stop.assert_not_called()

    def test_manual_backup_still_works(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(backups, "backup_dir", return_value=Path(tmp)), \
                patch.object(backups.servers, "own_db", return_value=False), patch.object(backups, "_log"), \
                patch.object(backups, "_dump", side_effect=lambda p, target: target.write_bytes(b"--")) as dump:
            r = backups.make({"id": "example", "database": "exampledb"}, "manual")
        dump.assert_called_once()
        self.assertTrue(r["name"].startswith("exampledb_"))

    def destructive(self):
        """Вайп, его предпросмотр и откат, переустановка базы, удаление хроники с базой: ни SQL, ни бэкапа, ни файлов мира."""
        p = {"id": "example", "type": "mobius", "database": "exampledb"}
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        sql = Path(tmp.name) / "db_installer" / "sql" / "game"
        sql.mkdir(parents=True)
        (sql / "x.sql").write_text("--", encoding="utf-8")
        guards = [patch.object(space, "check"), patch.object(space, "blocker", return_value=None), patch.object(wipe, "check"),
                  patch.object(wipe, "blocker", return_value=None), patch.object(wipe, "_find", return_value={"stamp": "s"}),
                  patch.object(wipe, "_check_stash"), patch.object(space.catalog, "server_dir", return_value=Path(tmp.name))]
        spies = {name: patch.object(mod, name) for mod, name in ((wipe, "_sql"), (backups, "make"), (space, "_trash_world_files"),
                                                                 (space.builder, "fill_database"), (space, "trash"))}
        for g in guards:
            g.start()
            self.addCleanup(g.stop)
        started = {name: s.start() for name, s in spies.items()}
        for s in spies.values():
            self.addCleanup(s.stop)
        calls = {"вайп": lambda: wipe.wipe(p, "example", out=lambda _: None),
                 "предпросмотр вайпа": lambda: wipe.preview(p),
                 "откат вайпа": lambda: wipe.undo(p, None, "example", out=lambda _: None),
                 "переустановка базы": lambda: space.reinstall_db(p, "example", out=lambda _: None),
                 "удаление с базой": lambda: space.remove(p, "example", True, True, out=lambda _: None)}
        return calls, started

    def test_destructive_refuse_before_any_step(self):
        calls, started = self.destructive()
        for what, fn in calls.items():
            with self.subTest(what), patch.object(servers, "start_db"), patch.object(space.backups, "to_recycle_bin") as trash:
                with self.assertRaisesRegex(RuntimeError, "^Порт базы 3306 занят"):
                    fn()
                trash.assert_not_called()
        for name, spy in started.items():
            self.assertEqual(spy.call_count, 0, name)


class RestoreTest(TestCase):
    """Откат дампа MariaDB (1.3.9): чужая база работает — отказ; базы мира в нашей MariaDB нет — создать и залить без
    страховочного дампа; база есть — как раньше, сначала бэкап «перед откатом»."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.name = "exampledb_2026-12-20_10-00-00_manual.sql"
        (Path(self.tmp.name) / self.name).write_bytes(b"-- dump")
        self.p = {"id": "example", "type": "mobius", "database": "exampledb"}
        self.order = MagicMock()
        mocks = {"make": patch.object(backups, "make", return_value={"name": "exampledb_safety.sql"}),
                 "_replace": patch.object(backups, "_replace"), "_log": patch.object(backups, "_log"),
                 "exists": patch.object(backups.builder, "database_exists"), "create": patch.object(backups.builder, "create_database")}
        for name, m in mocks.items():
            self.order.attach_mock(m.start(), name)
            self.addCleanup(m.stop)
        for obj in (patch.object(backups, "backup_dir", return_value=Path(self.tmp.name)), patch.object(servers, "part_process", return_value=None),
                    patch.object(servers, "own_db", return_value=False), patch.object(servers, "db_running", return_value=True),
                    patch.object(servers, "foreign_db", return_value=None)):
            obj.start()
            self.addCleanup(obj.stop)

    def test_missing_database_is_created_before_import(self):
        self.order.exists.return_value = False
        r = backups.restore(self.p, self.name)
        self.assertEqual(r, {"restored": self.name, "safety": None})
        self.order.make.assert_not_called()  # сохранять нечего
        names = [c[0] for c in self.order.mock_calls]
        self.assertLess(names.index("create"), names.index("_replace"))
        self.order.create.assert_called_once_with("exampledb")
        self.assertIn("не было", " ".join(str(c) for c in self.order._log.call_args_list))

    def test_existing_database_gets_safety_backup(self):
        self.order.exists.return_value = True
        r = backups.restore(self.p, self.name)
        self.assertEqual(r["safety"], "exampledb_safety.sql")
        self.order.make.assert_called_once_with(self.p, "before-restore")
        self.order.create.assert_not_called()
        names = [c[0] for c in self.order.mock_calls]
        self.assertLess(names.index("make"), names.index("_replace"))

    def test_foreign_running_refuses(self):
        with patch.object(servers, "foreign_db", return_value=FOREIGN):
            with self.assertRaisesRegex(RuntimeError, "Сначала останови ту базу: откат зальёт мир в MariaDB L2Hub"):
                backups.restore(self.p, self.name)
        self.order.make.assert_not_called()
        self.order._replace.assert_not_called()
        self.order.create.assert_not_called()

    def test_window_warns_when_no_safety(self):
        a = api.Api.__new__(api.Api)
        steps = {}
        with patch.object(api.catalog, "profile", return_value=self.p), patch.object(api.Api, "running", return_value=None), \
                patch.object(api.backups, "list_backups", return_value=[{"name": self.name}]), \
                patch.object(api.Api, "_start_job", side_effect=lambda cid, action, s, *x, **k: steps.update(s=s) or {"ok": True}):
            a.restore_backup("example", self.name)
        job = api.Job("example", "restore", steps["s"])
        self.order.exists.return_value = False
        job.run()
        self.assertIsNone(job.error)
        self.assertIn("бэкап «перед откатом» не снимался", job.warning)


class ReplaceWorldTest(TestCase):
    """Откат к бэкапу (1.8.6): дамп — рядом, подмена одним RENAME. Таблиц, которых в дампе нет, после отката не остаётся; сбой заливки мир не трогает."""

    def setUp(self):
        self.bases = {"exampledb": {"characters", "items", "l2hub_escrow", "_l2hub_filling"}}
        self.log = []
        self.fail = False

        def fill(p, src):
            self.log.append("import " + p["database"])
            self.bases[p["database"]] = {"characters"} if self.fail else {"characters", "items", "global_variables"}
            if self.fail:
                raise RuntimeError("обрыв")

        def create(p, suffix):
            self.bases[p["database"] + suffix] = set()
            return p["database"] + suffix

        def swap(db, new, old, keep):
            self.log.append("swap")
            self.bases[old], self.bases[db], self.bases[new] = self.bases[db], self.bases[new], set()

        self.p = {"id": "example", "type": "mobius", "database": "exampledb", "server": "x"}
        for obj, name, value in ((backups, "_import", fill), (backups, "_log", lambda *a: None), (wipe, "_guard_objects", lambda db: None),
                                 (wipe, "_exists", lambda db: db in self.bases), (wipe, "_tables", lambda db: sorted(self.bases.get(db, ()))),
                                 (wipe, "_create_side", create), (wipe, "_drop_side", lambda db: self.bases.pop(db, None)), (wipe, "_swap", swap),
                                 (wipe, "_sql", lambda sql, db=None, timeout=0: self.log.append((db, sql)) or []),
                                 (modes, "_read", lambda p, f, k, part="game": {"HuntersResetId": "4", "HuntersSelfTestId": ""}.get(k))):
            m = patch.object(obj, name, value)
            m.start()
            self.addCleanup(m.stop)

    def test_only_the_dump_is_left(self):
        backups._replace(self.p, Path("dump.sql"))
        self.assertEqual(self.bases, {"exampledb": {"characters", "items", "global_variables"}})
        self.assertEqual(self.log[0], "import exampledb__wipe_new")
        # Сброс пешек, записанный в ini после этого бэкапа, не повторится: отметка встаёт до подмены.
        mark, last = self.log[1], self.log[2]
        self.assertEqual((mark[0], last), ("exampledb__wipe_new", "swap"))
        self.assertIn("('L2HubHuntersResetId', '4')", mark[1])
        self.assertEqual(len(self.log), 3)

    def test_broken_import_leaves_the_world(self):
        self.fail = True
        before = set(self.bases["exampledb"])
        with self.assertRaisesRegex(RuntimeError, "обрыв"):
            backups._replace(self.p, Path("dump.sql"))
        self.assertEqual(self.bases, {"exampledb": before})
        self.assertNotIn("swap", self.log)

    def test_foreign_objects_go_the_old_way(self):
        with patch.object(wipe, "_guard_objects", side_effect=RuntimeError("есть процедуры")):
            backups._replace(self.p, Path("dump.sql"))
        self.assertEqual(self.log, ["import exampledb"])


class BrokenWipeTest(TestCase):
    def test_start_is_blocked_only_by_this_version(self):
        p = {"id": "example", "type": "mobius"}
        for wipes, blocked in (([], False), ([{"state": "done", "stamp": "a", "guard": True}], False), ([{"state": "wiping", "stamp": "a"}], False),
                               ([{"state": "wiping", "stamp": "a", "guard": True}], True), ([{"state": "done", "stamp": "b"}, {"state": "undoing", "stamp": "a", "guard": True}], True)):
            with patch.object(wipe, "list_wipes", return_value=wipes):
                self.assertEqual(bool(wipe.start_blocker(p)), blocked, wipes)
        self.assertIsNone(wipe.start_blocker({"id": "c4", "type": "l2solo"}))


class CloseWindowTest(TestCase):
    def test_unfinished_work_is_named(self):
        a = api.Api.__new__(api.Api)
        a._job = None
        self.assertIsNone(a.unfinished())
        for action, asks in (("build", True), ("restore", True), ("wipe", True), ("install", True), ("start", False), ("stop", False), ("update", False)):
            a._job = api.Job("example", action, [])
            a._job.step = "Собираю…"
            self.assertEqual(a.unfinished(), "Собираю…" if asks else None, action)
            a._job.done = True
            self.assertIsNone(a.unfinished())

    def test_exit_waits_for_the_last_step(self):
        """«Стоп», следом «выйти»: окно прячется, а программа уходит, когда остановлены и логин, и база."""
        a = api.Api.__new__(api.Api)
        a._job = None
        a._window, gone = MagicMock(), []
        self.assertFalse(a.finishing())
        with patch.object(api.Api, "_leave", lambda self: gone.append(1)):
            for action in ("start", "restart", "stop", "stopdb"):
                a._job = job = api.Job("example", action, [])
                self.assertTrue(a.finishing(), action)
                with patch.object(api.threading, "Thread") as thread:
                    a.close()
                self.assertEqual(gone, [], action)
                a._window.hide.assert_called_once_with()
                a._window.hide.reset_mock()
                job.done = True
                thread.call_args.kwargs["target"](*thread.call_args.kwargs["args"])
                self.assertEqual(gone, [1], action)
                gone.clear()
            # Пока останавливалось, программу открыли снова: не закрывать её у человека перед носом.
            a._job = job = api.Job("example", "stop", [])
            with patch.object(api.threading, "Thread"):
                a.close()
            a._leaving, job.done = None, True
            a._leave_after(job)
            self.assertEqual(gone, [])
            a.close()
            self.assertEqual(gone, [1], "шагов нет — выход сразу")

    def test_every_way_out_asks(self):
        js = (Path(api.__file__).parent / "ui/app.js").read_text(encoding="utf-8")
        self.assertEqual(js.count("if (await unfinishedStays()) return;"), 2)
        self.assertIn("else if (r) return toast(r.error, true);", js)
        main = (Path(api.__file__).parent / "__main__.py").read_text(encoding="utf-8")
        self.assertIn("if not api._closing and api.unfinished():", main)


class CreateDatabaseTest(TestCase):
    def test_charset_as_new_chronicle(self):
        with patch.object(api.builder, "_mysql", return_value=MagicMock(returncode=0)) as mysql:
            api.builder.create_database("exampledb")
            api.builder._create_filling("otherdb")
        create, filling = (c.args[1] for c in mysql.call_args_list)
        self.assertEqual(create, "CREATE DATABASE IF NOT EXISTS `exampledb` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
        self.assertIn("CREATE DATABASE `otherdb` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;", filling)
        self.assertEqual(call("-e", create), mysql.call_args_list[0])
