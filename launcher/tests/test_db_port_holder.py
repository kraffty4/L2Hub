"""Порт базы держит не наша MariaDB: «Проверить всё» и отчёт это называют (1.3.8); запуск, установка и разрушающие действия
с базой отказывают, «Стоп» её не гасит, откат создаёт базу хроники в нашей MariaDB, если её там нет (1.3.9)."""
import json
import os
import tempfile
import zipfile
from pathlib import Path
from unittest import TestCase
from unittest.mock import MagicMock, call, patch

from l2hub import api, backups, health, paths, report, servers, space, wipe

OURS = paths.MARIA_BIN / "mariadbd.exe"
P = {"id": "example"}
MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe"
FOREIGN = {"pid": 77, "addrs": ["0.0.0.0"], "name": "mysqld.exe", "exe": MYSQL, "ours": False}


class PortMocks(TestCase):
    """Таблица сокетов, процессы и ответ базы — заглушками; тестов здесь нет, только общая подготовка."""

    def setUp(self):
        for key in ("listeners", "process", "_identity", "own_db", "_db_datadir"):
            obj = patch.object(servers, key)
            setattr(self, key, obj.start())
            self.addCleanup(obj.stop)
        self.own_db.return_value = False
        self.process.return_value = None
        self._identity.return_value = (None, None)
        self._db_datadir.return_value = None  # по умолчанию база на запрос не отвечает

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
        self.assertIn("«Сервис» → «Бэкапы базы»", who[3])
        self._db_datadir.assert_not_called()  # путь exe решил сам: базу не спрашиваем

    def test_foreign_mariadb_of_another_folder(self):
        # Тот же mariadbd.exe, но не из нашей папки (другая установка MariaDB, XAMPP): путь решает, а не имя.
        self.listeners.return_value = [("127.0.0.1", 81)]
        self._identity.return_value = ("mariadbd.exe", r"C:\xampp\mysql\bin\mariadbd.exe")
        self.assertIs(servers.db_holders()[0]["ours"], False)
        self.assertEqual(self.checks()[1][0], "bad")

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
        self.assertIn("сначала сделай бэкап («Сервис» → «Бэкапы базы»)", msg)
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
                 "_import": patch.object(backups, "_import"), "_log": patch.object(backups, "_log"),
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
        self.assertLess(names.index("create"), names.index("_import"))
        self.order.create.assert_called_once_with("exampledb")
        self.assertIn("не было", " ".join(str(c) for c in self.order._log.call_args_list))

    def test_existing_database_gets_safety_backup(self):
        self.order.exists.return_value = True
        r = backups.restore(self.p, self.name)
        self.assertEqual(r["safety"], "exampledb_safety.sql")
        self.order.make.assert_called_once_with(self.p, "before-restore")
        self.order.create.assert_not_called()
        names = [c[0] for c in self.order.mock_calls]
        self.assertLess(names.index("make"), names.index("_import"))

    def test_foreign_running_refuses(self):
        with patch.object(servers, "foreign_db", return_value=FOREIGN):
            with self.assertRaisesRegex(RuntimeError, "Сначала останови ту базу: откат зальёт мир в MariaDB L2Hub"):
                backups.restore(self.p, self.name)
        self.order.make.assert_not_called()
        self.order._import.assert_not_called()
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


class CreateDatabaseTest(TestCase):
    def test_charset_as_new_chronicle(self):
        with patch.object(api.builder, "_mysql", return_value=MagicMock(returncode=0)) as mysql:
            api.builder.create_database("exampledb")
            api.builder._create_filling("otherdb")
        create, filling = (c.args[1] for c in mysql.call_args_list)
        self.assertEqual(create, "CREATE DATABASE IF NOT EXISTS `exampledb` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
        self.assertIn("CREATE DATABASE `otherdb` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;", filling)
        self.assertEqual(call("-e", create), mysql.call_args_list[0])
