# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Мои миры» (worlds.py): создание, копия, сохранение, восстановление, перенос и файл для друга. Настоящие папки и ссылки
во временном каталоге, а вместо MariaDB — sqlite в памяти: по базе на каждое имя. Без сети, портов и процессов."""
import hashlib
import json
import os
import re
import shutil
import sqlite3
import tempfile
import unittest
import zipfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from l2hub import backups, brain, builder, catalog, geodata, geosets, gmshop, machine, my_changes, paths, population, servers, space, wipe, worlds

BASE = "ct26_highfive"
SRC = "L2J_Mobius_CT_2.6_HighFive"
SECRET = "RootPasswordOfThisPc"
quiet = lambda *_: None  # noqa: E731

LOGIN_SQL = """CREATE TABLE IF NOT EXISTS `accounts` (`login` TEXT, `password` TEXT, `email` TEXT, `lastIP` TEXT, `accessLevel` INT);
CREATE TABLE IF NOT EXISTS `account_data` (`account_name` TEXT, `var` TEXT, `value` TEXT);
CREATE TABLE IF NOT EXISTS `gameservers` (`server_id` INT, `hexid` TEXT, `host` TEXT);"""
GAME_SQL = """CREATE TABLE IF NOT EXISTS `characters` (`charId` INT, `account_name` TEXT, `char_name` TEXT, `level` INT);
CREATE TABLE IF NOT EXISTS `character_variables` (`charId` INT, `var` TEXT, `val` TEXT);
CREATE TABLE IF NOT EXISTS `global_variables` (`var` TEXT, `value` TEXT);
CREATE TABLE IF NOT EXISTS `messages` (`subject` TEXT, `content` TEXT);
CREATE TABLE IF NOT EXISTS `huntpass` (`account_name` TEXT, `step` INT);
CREATE TABLE IF NOT EXISTS `item_attributes` (`itemId` INT);
CREATE TABLE IF NOT EXISTS `heroes` (`charId` INT, `message` TEXT);
CREATE TABLE IF NOT EXISTS `items` (`object_id` INT, `loc` TEXT);"""
SERVER_INI = "# Сервер\r\nGameserverHostname = 0.0.0.0\r\nDatapackRoot = .\r\nMaximumOnlineUsers = 100\r\nWebToken =\r\n"
# Переменные и служебные имена L2Hub*, в которых о живых людях ничего нет: другу они уходят как есть.
SHARED_NAMES = frozenset("""L2HubManorPaid L2HubBiographyGap L2HubHobbyLast L2HubBoardArt L2HubHeraldRead L2HubHeraldTold L2HubRedBow L2HubTowerRaid L2HubClanDuel_ L2HubClanFading_ L2HubClanHeir_ L2HubClanPromise L2HubClanLost_ L2HubClanMergeAt L2HubClanMerges L2HubWindow_ L2HubAbsenceAway_ L2HubAbsenceBack_ L2HubAbsenceSaid_ L2HubAbsenceSince L2HubAbsenceTwin_ L2HubAcademyClan L2HubAlly L2HubAutoPotItem_ L2HubAutoPot_
    L2HubAutoPotions L2HubKitAutoShots L2HubBoard L2HubBoardYoung L2HubClanCoup_ L2HubClanDramaAt L2HubClanHall_ L2HubClanLoans L2HubClanLonely_ L2HubClanRecruit_
    L2HubClanTruce_ L2HubClanWar_ L2HubConsta_ L2HubDaily L2HubDailyInstancePass L2HubDailyUnlocked L2HubDream_ L2HubFightStyle L2HubFishing L2HubFishingLast L2HubFortArms L2HubFortLast_ L2HubFortNext L2HubFortTest L2HubHeroDream_
    L2HubHunterGoal L2HubHunterQuest L2HubHunterQuestTaken L2HubHunterSeats L2HubHuntersResetId L2HubHuntersSelfTestId L2HubKamalokaDay L2HubPenaltyForgiven L2HubLate L2HubKitBox L2HubKitBox_
    L2HubKitBoxes L2HubKit_ L2HubLanguage L2HubLifeDay L2HubLife_ L2HubMacros L2HubMacrosGiven L2HubMentorsSelfTestId L2HubOther L2HubOwnWeapon L2HubPersonPaidFrom
    L2HubHunterGoal L2HubHunterQuest L2HubHunterQuestTaken L2HubHunterSeats L2HubHuntersResetId L2HubHuntersSelfTestId L2HubKamalokaDay L2HubPenaltyForgiven L2HubKitBox L2HubKitBox_
    L2HubKitBoxes L2HubKit_ L2HubLanguage L2HubLifeDay L2HubLife_ L2HubMacros L2HubMacrosGiven L2HubMentorsSelfTestId L2HubOther L2HubPackFame L2HubOutcast L2HubOutcastFoes L2HubOutcastKind L2HubPersonPaidFrom
    L2HubPerson_ L2HubPhantomsActive L2HubPlayed L2HubPlayingGm L2HubProfQTest L2HubProfQuest L2HubProfQuestEnd L2HubProgressHud L2HubQuestTogetherLast L2HubRealQuest L2HubRealQuestAside L2HubRealQuestItem L2HubRealQuestLater L2HubRealQuestPaid
    L2HubSevenSignsReported L2HubSiegeTest L2HubStatus L2HubStyleGlowLevel L2HubStyleNameColor L2HubStyleNameOrig L2HubStyleTitleColor L2HubStyleTitleOrig
    L2HubStyle_ L2HubTeleportNamesEn L2HubTest L2HubThanatosBack L2HubThanatosBody L2HubThanatosNext L2HubTown L2HubTownFakes L2HubTownNpcs L2HubTownPlan L2HubTownStage
    L2HubTrackedContract L2HubMarketTown L2HubTwinks L2HubVanguardHand L2HubVanguardSecond L2HubVanguardShield L2HubWeeklyUnlocked L2HubWorldAgeDays L2HubWorldAged L2HubWorldAlive L2HubWorldClock L2HubWorldDownMinutes
    L2HubWorldDownPaid L2HubYogiTarget L2HubCatacombReturn""".split())
DB_INI = "URL = jdbc:mysql://localhost/{db}?useUnicode=true\r\nLogin = root\r\nPassword =\r\n"


class Maria:
    """Столько MariaDB, сколько зовут миры: базы, таблицы, дамп и заливка, RENAME между базами."""

    def __init__(self):
        self.dbs: dict[str, sqlite3.Connection] = {}
        self.fail_swap = False

    def new(self, db):
        self.dbs[db] = sqlite3.connect(":memory:", check_same_thread=False)

    def tables(self, db):
        return [r[0] for r in self.dbs[db].execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")]

    def sql(self, text, db=None, timeout=0):  # noqa: ARG002 — подпись wipe._sql
        text = text.strip()
        if m := re.search(r"SCHEMATA WHERE SCHEMA_NAME='(\w+)'", text):
            return [["utf8mb4", "utf8mb4_unicode_ci"]] if m[1] in self.dbs else []
        if "information_schema.ROUTINES" in text:
            return [["0", "0", "0", "0"]]
        if m := re.search(r"TABLE_NAME, COLUMN_NAME.*TABLE_SCHEMA='(\w+)'", text):
            return [[t, c[1], c[2]] for t in self.tables(m[1]) for c in self.dbs[m[1]].execute(f"PRAGMA table_info(`{t}`)")]
        if m := re.search(r"information_schema.TABLES WHERE TABLE_SCHEMA='(\w+)'", text):
            return [[t] for t in self.tables(m[1])]
        if m := re.match(r"CREATE DATABASE `(\w+)`", text):
            return self.new(m[1])
        if m := re.match(r"DROP DATABASE IF EXISTS `(\w+)`", text):
            return self.dbs.pop(m[1], None) and None
        if text.startswith("RENAME TABLE"):
            if self.fail_swap:
                raise RuntimeError("MariaDB: сбой подмены")
            moves = re.findall(r"`(\w+)`\.`(\w+)` TO `(\w+)`\.`(\w+)`", text)
            for src, table, dst, _ in moves:
                self.load(self.text(src, [table]), dst)
                self.dbs[src].execute(f"DROP TABLE `{table}`")
            return []
        if db is None:
            m = re.search(r"`(\w+)`\.`", text)
            db, text = m[1], re.sub(r"`\w+`\.`", "`", text)
        if text.upper().startswith("SELECT"):
            return [["NULL" if v is None else str(v) for v in r] for r in self.dbs[db].execute(text)]
        self.dbs[db].executescript(text)
        return []

    def text(self, db, tables=None):
        out = ["/*M!999999\\- enable the sandbox mode */ ", f"-- Host: 127.0.0.1    Database: {db}", "/*!40103 SET TIME_ZONE='+00:00' */;"]
        for t in tables or self.tables(db):
            cols = ", ".join(f"`{c[1]}` {c[2]}" for c in self.dbs[db].execute(f"PRAGMA table_info(`{t}`)"))
            out += [f"DROP TABLE IF EXISTS `{t}`;", f"CREATE TABLE `{t}` ({cols}) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;"]
            rows = [", ".join("NULL" if v is None else str(v) if isinstance(v, int) else "'" + v.replace("'", "''") + "'" for v in r)
                    for r in self.dbs[db].execute(f"SELECT * FROM `{t}`")]
            if rows:
                out.append(f"INSERT INTO `{t}` VALUES\n(" + "),\n(".join(rows) + ");")
        return "\n".join([*out, "-- Dump completed on 2026-12-22\n"])

    def load(self, text, db):
        text = re.sub(r"\) ENGINE=[^;]*;", ");", text)
        self.dbs[db].executescript("\n".join(x for x in text.splitlines() if not x.startswith("/*")))

    def dump(self, p, target):
        Path(target).write_text(self.text(p["database"]), encoding="utf-8")

    def restore(self, p, src):
        self.load(Path(src).read_text(encoding="utf-8"), p["database"])

    def mysql(self, *args):
        """builder._mysql: установка базы."""
        sql, out = args[-1], ""
        if m := re.search(r"SCHEMA_NAME = '(\w+)'", sql):
            out = m[1] if m[1] in self.dbs else ""
        elif m := re.search(r"TABLE_SCHEMA = '(\w+)'", sql):
            out = "\n".join(self.tables(m[1]))
        elif m := re.match(r"CREATE DATABASE (?:IF NOT EXISTS )?`(\w+)`", sql):
            self.new(m[1])
            if "_l2hub_filling" in sql:
                self.dbs[m[1]].execute("CREATE TABLE _l2hub_filling (started TEXT)")
        elif m := re.match(r"DROP TABLE `(\w+)`\.`(\w+)`", sql):
            self.dbs[m[1]].execute(f"DROP TABLE `{m[2]}`")
        elif sql.startswith("source "):
            self.dbs[args[1]].executescript(Path(sql[7:]).read_text(encoding="utf-8"))
        else:
            raise AssertionError(args)
        return SimpleNamespace(returncode=0, stdout=out.encode(), stderr=b"")


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data if isinstance(data, bytes) else data.encode("utf-8"))
    return path


class WorldsCase(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.db, self.running, self.trash = Maria(), set(), []
        self.home = self.use_home("home")
        for target, name, value in (
                (wipe, "_sql", lambda *a, **k: self.db.sql(*a, **k)), (backups, "_dump", lambda *a: self.db.dump(*a)),
                (backups, "_import", lambda *a: self.db.restore(*a)), (builder, "_mysql", lambda *a: self.db.mysql(*a)),
                (builder, "db_password", lambda: SECRET), (machine, "fresh_default", quiet), (servers, "require_our_db", quiet),
                (servers, "foreign_db", lambda *a, **k: None), (servers, "db_running", lambda *a: True), (servers, "port_open", lambda port: port == 3306),
                (servers, "part_process", lambda p, part: SimpleNamespace(pid=1) if (p["id"], part) in self.running else None),
                (backups, "to_recycle_bin", self.recycle)):
            patcher = patch.object(target, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.install()

    def recycle(self, path, **_):
        path = Path(path)
        for d, dirs, _files in os.walk(path) if path.is_dir() else ():
            self.assertFalse([x for x in dirs if Path(d, x).is_junction()], "в Корзину уехала ссылка на сборку")
        self.trash.append(path.name)
        shutil.move(path, self.root / "trash" / f"{len(self.trash)}_{path.name}") if (self.root / "trash").mkdir(exist_ok=True) is None else None

    def use_home(self, name):
        """Папка данных одного ПК. Второй вызов — другой ПК: свои файлы и своя MariaDB."""
        home = self.root / name
        values = {"HOME": home, "SERVERS": home / "servers", "DATA": home / "data", "BACKUPS": home / "data/backups", "PROFILES": home / "profiles",
                  "PATCHES": self.root / "app/patches", "PHANTOMS": self.root / "app/phantoms"}
        for target, key, value in [*((paths, k, v) for k, v in values.items()), (population, "USER", home / "data/populations"), (brain, "BRAIN_DIR", home / "data/brain")]:
            patcher = patch.object(target, key, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        return home

    def files(self, version):
        ini = SERVER_INI if version == 1 else SERVER_INI + "NewKey = 5\r\n"
        return {"libs/GameServer.jar": f"jar {version}", "readme.txt": "readme", "db_installer/sql/login/accounts.sql": LOGIN_SQL,
                "db_installer/sql/game/characters.sql": GAME_SQL, "game/java.cfg": "-Xmx4g", "game/config/Server.ini": ini,
                "game/config/Database.ini": DB_INI.format(db="l2jmobiush5"), "game/config/Interface.ini": "EnableGUI = True\r\n",
                "game/config/Scripts.xml": f"<scripts v='{version}'/>", "game/config/hexid.txt": "HexID=stock",
                "login/config/Server.ini": "LoginserverHostname = 0.0.0.0\r\n", "login/config/Database.ini": DB_INI.format(db="l2jmobiush5"),
                "login/config/Interface.ini": "EnableGUI = True\r\n", "login/data/servername.xml": "<list/>",
                "game/data/L2HubFakePersonas.json": "{}", "game/data/multisell/001.xml": f"<list v='{version}'/>", "game/data/spawns/Giran.xml": f"<spawn v='{version}'/>",
                "game/data/stats/items.xml": "<items/>", "game/data/scripts/Quest.java": "class Quest {}"}

    def install(self, version=1):
        base = paths.SERVERS / BASE
        write(base / SRC / "build.xml", "<project/>")
        archive = base / "build" / f"{SRC}.zip"
        archive.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(archive, "w") as z:
            for name, text in self.files(version).items():
                z.writestr(name, text)
        write(base / builder.PATCH_MANIFEST, json.dumps({"0001-x.patch": f"AB{version}"}))
        if version > 1:  # пересборка: jar-ы и правки сервера самой хроники
            write(base / "server/libs/GameServer.jar", f"jar {version}")
            return
        with zipfile.ZipFile(archive) as z:
            z.extractall(base / "server")
        for region in ("22_22", "23_18"):
            write(base / "server/game/data/geodata" / f"{region}.l2j", region * 9)
        profile = json.loads((Path(__file__).resolve().parents[2] / "profiles" / f"{BASE}.json").read_text(encoding="utf-8"))
        profile["client"]["path"] = "C:\\PrivateGames\\Client"
        write(paths.PROFILES / f"{BASE}.json", json.dumps(profile))
        self.base = catalog.profile(BASE)
        builder.server_setup(self.base, quiet)
        self.fill(self.base)

    def fill(self, p):
        """Живой мир: люди, пешки, письма, память, летопись, свои цены и настройки."""
        db, srv = self.db.dbs[p["database"]], catalog.server_dir(p)
        db.executescript("""INSERT INTO accounts VALUES ('hostacc', 'hash1', 'me@mail', '26.1.2.3', 100), ('player1', 'hash2', '', '26.1.2.4', 0), ('l2hub_phantom', 'x', '', '', -1);
            INSERT INTO gameservers VALUES (2, 'hexsecret', '26.1.2.3');
            INSERT INTO characters VALUES (1, 'hostacc', 'Hero', 85), (2, 'player1', 'Friend', 80), (3, 'l2hub_phantom', 'Oblachko', 70);
            INSERT INTO character_variables VALUES (3, 'L2HubRelations', '1:5:0'), (3, 'L2HubPromises', '1:x'), (3, 'L2HubPlayed', '77');
            INSERT INTO global_variables VALUES ('L2HubWorldClock', '1000'), ('L2HubPact_Oblachko', '1');
            INSERT INTO messages VALUES ('личное', 'тайная переписка');
            INSERT INTO huntpass VALUES ('hostacc', 4), ('ghost', 1);
            INSERT INTO items VALUES (10, 'INVENTORY'), (11, 'MAIL'); INSERT INTO item_attributes VALUES (10), (11);
            INSERT INTO heroes VALUES (1, 'пишите мне на me@mail');""")
        self.put(p, "game/log/L2HubChronicle.json", '{"entries": ["осада"]}')
        self.put(p, "game/log/L2HubPetitions.tsv", "жалоба")
        self.put(p, "game/log/L2HubOnline.json", '{"Hero": "сейчас в игре"}')
        self.put(p, "game/data/L2HubPersonalCompanions.properties", "buffer.id=5")
        self.put(p, "game/data/spawns/Giran.xml", "<spawn gm='moved'/>")
        self.put(p, "game/data/spawns/notes.txt", "позвонить Пете")
        self.put(p, "game/config/ipconfig.xml", "<gameserver address='26.1.2.3'/>")
        self.put(p, "game/config/Server.ini.bak.txt", "старый пароль qwerty")
        ini = srv / "game/config/Server.ini"
        ini.write_bytes(ini.read_bytes().replace(b"127.0.0.1", b"26.1.2.3").replace(b"Users = 100", b"Users = 300").replace(b"WebToken =", b"WebToken = tok-secret")
                        + "# мой сосед Вася\r\n".encode())
        self.memory(p, "секрет от Hero")
        write(paths.DATA / "brain" / f"{p['id']}.log", "Hero: привет")
        write(paths.DATA / "brain" / "deepseek.key", "sk-key")
        write(paths.DATA / "society" / f"{p['id']}_forum.json", '{"threads": ["Hero"]}')
        write(paths.DATA / "gmshop" / f"{p['id']}.json", '{"prices": {}}')

    def put(self, p, rel, text):
        return write(catalog.server_dir(p) / rel, text)

    def read(self, p, rel):
        return (catalog.server_dir(p) / rel).read_text(encoding="utf-8")

    def memory(self, p, text=None):
        f = paths.DATA / "brain" / f"{p['id']}.sqlite"
        f.parent.mkdir(parents=True, exist_ok=True)
        con = sqlite3.connect(f)
        con.execute("CREATE TABLE IF NOT EXISTS lines (text TEXT)")
        if text:
            con.execute("INSERT INTO lines VALUES (?)", (text,))
        rows = [r[0] for r in con.execute("SELECT text FROM lines")]
        con.commit()
        con.close()
        return rows

    def level(self, p, char=1, value=None):
        con = self.db.dbs[p["database"]]
        if value:
            con.execute("UPDATE characters SET level = ? WHERE charId = ?", (value, char))
        return con.execute("SELECT level FROM characters WHERE charId = ?", (char,)).fetchone()[0]

    def world(self, r):
        return catalog.profile(r["id"])


class CreateTest(WorldsCase):
    def test_new_world_is_empty_and_shares_only_the_build(self):
        before = self.db.text("l2jmobiush5")
        p = self.world(worlds.create(self.base, "Хардкор", out=quiet))
        srv = catalog.server_dir(p)
        self.assertEqual((p["id"], p["chronicle"], p["database"]), (f"{BASE}_w2", BASE, f"l2hub_{BASE}_w2"))
        self.assertEqual(sorted(d.relative_to(srv).as_posix() for d in srv.rglob("*") if d.is_junction()),
                         ["db_installer", "game/data/geodata", "game/data/scripts", "game/data/stats", "libs"])
        self.assertEqual(self.read(p, "game/data/spawns/Giran.xml"), "<spawn v='1'/>")  # не сдвинутый GM в прежнем мире
        self.assertIn(b"Users = 100", (srv / "game/config/Server.ini").read_bytes())
        self.assertFalse((srv / "game/log/L2HubChronicle.json").exists())
        for part in ("game", "login"):
            text = self.read(p, f"{part}/config/Database.ini")
            self.assertIn(p["database"], text)
            self.assertIn(SECRET, text)
        self.assertEqual(self.db.sql("SELECT COUNT(*) FROM accounts", p["database"]), [["0"]])
        self.assertEqual(self.db.text("l2jmobiush5"), before)
        row = next(c for c in catalog.load_catalog() if c["id"] == p["id"])
        self.assertEqual((row["variant"], row["base"], row["world"]["name"]), ("Хардкор", BASE, "Хардкор"))
        self.assertEqual(row["name"], next(c["name"] for c in catalog.load_catalog() if c["id"] == BASE))  # название хроники для мозгов

    def test_keep_settings_copies_settings_but_not_the_world(self):
        p = self.world(worlds.create(self.base, "С настройками", keep_settings=True, out=quiet))
        self.assertIn("Users = 300", self.read(p, "game/config/Server.ini"))
        self.assertIn(p["database"], self.read(p, "game/config/Database.ini"))
        self.assertEqual(self.memory(p), [])

    def test_failure_leaves_no_world(self):
        with patch.object(builder, "server_setup", side_effect=RuntimeError("сбой")), self.assertRaisesRegex(RuntimeError, "сбой"):
            worlds.create(self.base, "Сорвался", out=quiet)
        self.assertEqual(list(catalog.load_profiles()), [BASE])
        self.assertEqual(list(self.db.dbs), ["l2jmobiush5"])
        self.assertFalse((paths.SERVERS / f"{BASE}_w2").exists())
        self.assertTrue((catalog.server_dir(self.base) / "libs/GameServer.jar").is_file())

    def test_database_left_behind_does_not_stop_the_next_world(self):
        """Заливка упала вместе с MariaDB: база осталась, а номер её мира больше не выдаётся."""
        def broken(sql, *a, **k):
            if sql.startswith("DROP DATABASE"):
                raise RuntimeError("MariaDB не отвечает")
            return self.db.sql(sql, *a, **k)
        said = []
        with patch.object(builder, "server_setup", side_effect=RuntimeError("место кончилось")), patch.object(wipe, "_sql", broken), self.assertRaisesRegex(RuntimeError, "место"):
            worlds.create(self.base, "Мир", out=said.append)
        # База создаётся в server_setup, поэтому здесь её оставляет сам тест.
        self.db.new("l2hub_" + BASE + "_w2")
        self.assertTrue([x for x in said if "осталась база" in x])
        self.assertEqual(worlds.create(self.base, "Мир", out=quiet)["id"], BASE + "_w3")

    def test_foreign_database_with_our_name_is_not_touched(self):
        self.db.new(f"l2hub_{BASE}_w2")
        self.db.dbs[f"l2hub_{BASE}_w2"].execute("CREATE TABLE mine (x INT)")
        with self.assertRaisesRegex(RuntimeError, "уже есть"):
            worlds.create(self.base, "Мир", out=quiet)
        self.assertEqual(self.db.tables(f"l2hub_{BASE}_w2"), ["mine"])

    def test_same_name_and_other_servers_are_refused(self):
        worlds.create(self.base, "Мир", out=quiet)
        with self.assertRaisesRegex(RuntimeError, "уже есть"):
            worlds.create(self.base, " мир ", out=quiet)
        with self.assertRaisesRegex(RuntimeError, "только у хроник на Mobius"):
            worlds.create({**self.base, "type": "l2solo"}, "Другой", out=quiet)


class SaveTest(WorldsCase):
    def test_two_copies_of_one_save_diverge(self):
        """Проверка из плана: из одного сохранения два мира, дальше каждый живёт сам."""
        save = Path(worlds.save(self.base, "перед осадой", out=quiet)["file"])
        a = self.world(worlds.restore_as_new(self.base, save, "Первый", out=quiet))
        b = self.world(worlds.restore_as_new(self.base, save, "Второй", out=quiet))
        for p in (a, b):
            self.assertEqual(self.level(p), 85)
            self.assertEqual(self.memory(p), ["секрет от Hero"])
            self.assertEqual(self.read(p, "game/data/spawns/Giran.xml"), "<spawn gm='moved'/>")
            self.assertIn("Users = 300", self.read(p, "game/config/Server.ini"))
        # Меняем всё, что TODO велит разделить: базу, учётки, население, настройки, память, летопись, расписания, цены.
        self.level(a, value=20)
        self.db.dbs[a["database"]].execute("DELETE FROM accounts")
        self.db.dbs[a["database"]].execute("UPDATE global_variables SET value = '5' WHERE var = 'L2HubWorldClock'")
        self.memory(a, "только первый")
        for rel in ("game/log/L2HubChronicle.json", "game/data/L2HubPopulation.xml", "game/data/spawns/Giran.xml", "game/data/multisell/001.xml",
                    "game/config/Server.ini", "game/config/Custom/L2HubEvents.ini", "game/config/SiegeSchedule.xml"):
            self.put(a, rel, "только первый")
        for name in ("society/{}_forum.json", "gmshop/{}.json", "brain/{}.log"):
            write(paths.DATA / name.format(a["id"]), "только первый")
        for p in (b, self.base):
            self.assertEqual(self.level(p), 85)
            self.assertEqual(self.db.sql("SELECT COUNT(*) FROM accounts", p["database"]), [["3"]])
            self.assertEqual(self.db.sql("SELECT value FROM global_variables WHERE var = 'L2HubWorldClock'", p["database"]), [["1000"]])
            self.assertEqual(self.memory(p), ["секрет от Hero"])
            own = [f for f in catalog.server_dir(p).rglob("*") if f.is_file()] + wipe.world_files(p) + [paths.DATA / "gmshop" / f"{p['id']}.json"]
            self.assertFalse([f for f in own if f.read_bytes() == "только первый".encode()])

    def test_clone_is_independent(self):
        r = worlds.clone(self.base, out=quiet)
        self.assertTrue(r["name"].endswith("копия"))
        self.assertIn("GameserverHostname = 127.0.0.1", self.read(self.world(r), "game/config/Server.ini"))
        self.level(self.world(r), value=1)
        self.assertEqual(self.level(self.base), 85)

    def test_running_world_is_not_saved(self):
        self.running.add((BASE, "game"))
        with patch.object(backups, "_dump", side_effect=AssertionError("базу работающего мира не снимаем")), self.assertRaisesRegex(RuntimeError, "останови"):
            worlds.save(self.base, out=quiet)
        self.assertEqual(worlds.saves(self.base), [])

    def test_passwords_keys_and_client_never_get_into_any_file(self):
        for mode in (worlds.SAVE, worlds.MOVE, worlds.FRIEND):
            r = worlds.save(self.base, out=quiet) if mode == worlds.SAVE else worlds.export(self.base, mode, self.root / mode, out=quiet)
            with zipfile.ZipFile(r["file"]) as z:
                everything = b"".join(z.read(n) for n in z.namelist())
                self.assertFalse([n for n in z.namelist() if n.endswith(("Database.ini", ".key", ".jar", ".bak"))])
            for secret in (SECRET, "sk-key", "PrivateGames"):
                self.assertNotIn(secret.encode(), everything, mode)

    def test_password_copied_into_settings_stops_export(self):
        ini = catalog.server_dir(self.base) / "game/config/Scripts.xml"
        ini.write_text(f"<x>{SECRET}</x>")
        with self.assertRaisesRegex(RuntimeError, "пароль базы"):
            worlds.export(self.base, worlds.MOVE, self.root / "x", out=quiet)


class RestoreTest(WorldsCase):
    def test_restore_over_returns_everything_and_keeps_the_present(self):
        save = Path(worlds.save(self.base, out=quiet)["file"])
        self.level(self.base, value=10)
        self.memory(self.base, "после")
        self.put(self.base, "game/data/spawns/New.xml", "после")
        self.put(self.base, "game/data/multisell/001.xml", "после")
        self.put(self.base, "game/log/L2HubMarket.json", "после")
        r = worlds.restore(self.base, save, BASE, out=quiet)
        self.assertEqual(self.level(self.base), 85)
        self.assertEqual(self.memory(self.base), ["секрет от Hero"])
        self.assertEqual(self.read(self.base, "game/data/multisell/001.xml"), "<list v='1'/>")
        for rel in ("game/data/spawns/New.xml", "game/log/L2HubMarket.json"):
            self.assertFalse((catalog.server_dir(self.base) / rel).exists())
        self.assertEqual(sorted(self.db.dbs), ["l2jmobiush5"])
        worlds.restore(self.base, worlds.find(self.base, r["safety"]), BASE, out=quiet)  # и обратно
        self.assertEqual(self.level(self.base), 10)
        self.assertEqual(self.memory(self.base), ["секрет от Hero", "после"])
        self.assertEqual(self.read(self.base, "game/data/spawns/New.xml"), "после")

    def test_needs_confirmation_and_a_stopped_server(self):
        save = Path(worlds.save(self.base, out=quiet)["file"])
        with self.assertRaisesRegex(RuntimeError, "--confirm"):
            worlds.restore(self.base, save, None, out=quiet)
        self.running.add((BASE, "login"))
        with self.assertRaisesRegex(RuntimeError, "останови"):
            worlds.restore(self.base, save, BASE, out=quiet)

    def test_failed_swap_puts_files_back(self):
        save = Path(worlds.save(self.base, out=quiet)["file"])
        self.level(self.base, value=10)
        self.put(self.base, "game/log/L2HubChronicle.json", "после")
        self.db.fail_swap = True
        with self.assertRaisesRegex(RuntimeError, "сбой подмены"):
            worlds.restore(self.base, save, BASE, out=quiet)
        self.assertEqual((self.level(self.base), self.read(self.base, "game/log/L2HubChronicle.json")), (10, "после"))
        self.assertIsNone(worlds.start_blocker(self.base))
        self.assertEqual(sorted(self.db.dbs), ["l2jmobiush5"])

    def test_broken_off_restore_blocks_start_until_finished(self):
        save = Path(worlds.save(self.base, out=quiet)["file"])
        self.level(self.base, value=10)
        with patch.object(wipe, "_swap", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            worlds.restore(self.base, save, BASE, out=quiet)
        with self.assertRaisesRegex(RuntimeError, "прервалось"):
            servers.start_part(self.base, "game")
        with self.assertRaisesRegex(RuntimeError, "прервалось"):  # полумир в сохранения не попадёт
            worlds.save(self.base, out=quiet)
        count = len(worlds.saves(self.base))
        worlds.restore(self.base, save, BASE, out=quiet)
        self.assertEqual(len(worlds.saves(self.base)), count)  # страховка — первая, от целого мира
        self.assertEqual(self.level(self.base), 85)
        self.assertIsNone(worlds.start_blocker(self.base))

    def test_broken_off_after_the_swap_is_finished_too(self):
        save = Path(worlds.save(self.base, out=quiet)["file"])
        self.level(self.base, value=10)
        with patch.object(worlds, "_merge_configs", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            worlds.restore(self.base, save, BASE, out=quiet)
        self.assertEqual(len(self.db.dbs), 2)  # прежние таблицы ждут рядом
        self.assertIsNotNone(worlds.start_blocker(self.base))
        safety = worlds._read_json(worlds._journal(BASE))["safety"]
        worlds.restore(self.base, worlds.find(self.base, safety), BASE, out=quiet)  # можно и передумать
        self.assertEqual((self.level(self.base), sorted(self.db.dbs)), (10, ["l2jmobiush5"]))
        self.assertIsNone(worlds.start_blocker(self.base))

    def test_unreadable_journal_still_blocks_the_start(self):
        """Обрыв питания: у журнала нужная длина, а внутри нули."""
        save = Path(worlds.save(self.base, out=quiet)["file"])
        self.level(self.base, value=10)
        with patch.object(wipe, "_swap", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            worlds.restore(self.base, save, BASE, out=quiet)
        journal = worlds._journal(BASE)
        journal.write_bytes(bytes(journal.stat().st_size))
        safety = next(s["file"] for s in worlds.saves(self.base) if s["title"] == worlds.SAFETY_TITLE)
        self.assertIn(safety, worlds.start_blocker(self.base))
        count = len(worlds.saves(self.base))
        worlds.restore(self.base, worlds.find(self.base, safety), BASE, out=quiet)
        self.assertEqual((len(worlds.saves(self.base)), self.level(self.base)), (count, 10))
        self.assertIsNone(worlds.start_blocker(self.base))
        for f in worlds.saves_dir(self.base).glob("*" + worlds.SUFFIX):
            f.unlink()
        journal.write_bytes(b"")
        self.assertIn("restore last", worlds.start_blocker(self.base))

    def test_restore_by_date(self):
        folder = worlds.saves_dir(self.base)
        for stamp, level in (("2026-12-18_10-00-00", 18), ("2026-12-20_09-00-00", 20), ("2026-12-20_19-00-00", 21)):
            self.level(self.base, value=level)
            Path(worlds.save(self.base, out=quiet)["file"]).rename(folder / f"{stamp}{worlds.SUFFIX}")
        for at, stamp in (("2026-12-19", "2026-12-18_10-00-00"), ("2026-12-20", "2026-12-20_19-00-00"), ("2026-12-20 18:30", "2026-12-20_09-00-00")):
            self.assertEqual(worlds.find(self.base, at=at).stem, stamp)
        with self.assertRaisesRegex(RuntimeError, "нет"):
            worlds.find(self.base, at="2026-12-17")
        p = self.world(worlds.restore_as_new(self.base, worlds.find(self.base, at="2026-12-19"), "Прошлое", out=quiet))
        self.assertEqual((self.level(p), self.level(self.base)), (18, 21))

    def test_database_backup_becomes_a_world_without_later_memory(self):
        name = backups.make(self.base, "start")["name"]
        self.level(self.base, value=10)
        p = self.world(worlds.restore_as_new(self.base, worlds.find(self.base, name), "Из бэкапа", out=quiet))
        self.assertEqual((self.level(p), self.memory(p)), (85, []))
        self.assertIn("Users = 300", self.read(p, "game/config/Server.ini"))
        self.assertFalse((catalog.server_dir(p) / "game/log/L2HubChronicle.json").exists())


class CompareTest(WorldsCase):
    def save(self):
        return Path(worlds.save(self.base, out=quiet)["file"])

    def test_other_build_or_maps_need_force(self):
        save = self.save()
        write(servers.geodata_dir(self.base) / "24_18.l2j", "new")
        with self.assertRaisesRegex(RuntimeError, "Карты другие"):
            worlds.restore_as_new(self.base, save, "Мир", out=quiet)
        (servers.geodata_dir(self.base) / "24_18.l2j").unlink()
        self.install(2)
        with self.assertRaisesRegex(RuntimeError, "Сборка сервера с тех пор другая"):
            worlds.restore_as_new(self.base, save, "Мир", out=quiet)
        p = self.world(worlds.restore_as_new(self.base, save, "Мир", force=True, out=quiet))
        ini = self.read(p, "game/config/Server.ini")
        self.assertIn("Users = 300", ini)  # выбор мира
        self.assertIn("NewKey = 5", ini)   # и ключ новой сборки

    def test_save_of_older_program_opens_with_a_note_and_of_newer_does_not(self):
        with patch.object(worlds, "__version__", "1.0.0"):
            save = self.save()
        self.install(2)
        said = []
        worlds.restore_as_new(self.base, save, "Мир", out=said.append)
        self.assertTrue([x for x in said if "Сборка сервера" in x])
        with patch.object(worlds, "__version__", "99.0.0"):
            newer = self.save()
        with self.assertRaisesRegex(RuntimeError, "99.0.0"):
            worlds.restore_as_new(self.base, newer, "Ещё", out=quiet)

    def test_other_chronicle_and_format_are_refused_even_with_force(self):
        manifest = worlds.read_manifest(self.save())
        for change in ({"chronicle": "interlude"}, {"format": 2}, {"build": {**manifest["build"], "build": "L2J_Other"}}):
            with self.assertRaises(RuntimeError):
                worlds._require({**manifest, **change}, self.base, True, quiet)

    def test_damaged_file_is_refused(self):
        save = self.save()
        with zipfile.ZipFile(save) as z:
            items = {n: z.read(n) for n in z.namelist()}
        for change in ({"db.sql": items["db.sql"].replace(b"85", b"99")}, {"server/libs/Evil.txt": b"x"}):
            bad = self.root / "bad.l2world"
            with zipfile.ZipFile(bad, "w") as z:
                for n, data in {**items, **change}.items():
                    z.writestr(n, data)
            with self.assertRaises(RuntimeError):
                worlds.import_file(bad, "Мир", out=quiet)
        self.assertEqual(list(catalog.load_profiles()), [BASE])


class ExchangeTest(WorldsCase):
    def other_pc(self):
        """Второй ПК: та же версия L2Hub, своя установка хроники и пустая MariaDB."""
        self.db = Maria()
        fill, self.fill = self.fill, quiet
        self.use_home("other")
        self.install()
        self.fill = fill

    def add_alt_team(self):
        stamp = "1234abcd" * 4
        team = f"2@2026-01-01 12:00:00@{stamp}"
        self.db.dbs["l2jmobiush5"].executemany("INSERT INTO character_variables VALUES (?, ?, ?)",
                                               [(1, "L2HubAltTeam", team), (2, "L2HubAltId", stamp)])
        return team, stamp

    def test_move_to_another_pc(self):
        team, stamp = self.add_alt_team()
        file = worlds.export(self.base, worlds.MOVE, self.root / "move", out=quiet)["file"]
        self.other_pc()
        p = self.world(worlds.import_file(file, "Переехал", out=quiet))
        self.assertEqual((self.level(p), self.memory(p)), (85, ["секрет от Hero"]))
        self.assertEqual(self.db.sql("SELECT charId, val FROM character_variables WHERE var IN ('L2HubAltTeam', 'L2HubAltId') ORDER BY charId", p["database"]),
                         [["1", team], ["2", stamp]])
        self.assertEqual(self.db.sql("SELECT password FROM accounts WHERE login = 'hostacc'", p["database"]), [["hash1"]])
        ini = self.read(p, "game/config/Server.ini")
        self.assertIn("Users = 300", ini)
        for alien in ("26.1.2.3", "tok-secret", "Вася"):
            self.assertNotIn(alien, ini)
        self.assertIn("GameserverHostname = 127.0.0.1", ini)  # новый мир открыт только этому ПК, что бы ни было в сборке
        self.assertIn("LoginserverHostname = 127.0.0.1", self.read(p, "login/config/Server.ini"))
        self.assertNotIn("26.1.2.3", self.read(p, "game/config/ipconfig.xml"))
        self.assertFalse((catalog.server_dir(p) / "game/config/Server.ini.bak.txt").exists())

    def test_friend_file_has_nothing_personal(self):
        team, stamp = self.add_alt_team()
        self.db.dbs["l2jmobiush5"].executescript("CREATE TABLE someone_mod (note TEXT); INSERT INTO someone_mod VALUES ('чужой мод: пароль');")
        before = self.db.text("l2jmobiush5")
        r = worlds.export(self.base, worlds.FRIEND, self.root / "friend", out=quiet)
        with zipfile.ZipFile(r["file"]) as z:
            everything = b"\n".join(z.read(n) for n in z.namelist()).decode("utf-8", "replace")
            names = z.namelist()
        for personal in ("hostacc", "hash1", "hash2", "me@mail", "26.1.2", "hexsecret", "тайная переписка", "секрет от Hero", "Hero: привет", "threads", "жалоба",
                         "tok-secret", "Вася", "Пете", "сейчас в игре", "qwerty", "L2HubRelations", "L2HubPromises", "L2HubPact_", "чужой мод",
                         "L2HubAltTeam", "L2HubAltId", team, stamp):
            self.assertNotIn(personal, everything)
        self.assertFalse([n for n in names if n.startswith(("brain/", "society/")) or n.endswith(("hexid.txt", "ipconfig.xml"))])
        for kept in ("Oblachko", "L2HubPlayed", "L2HubWorldClock", "осада", "Users = 300", "gm='moved'"):
            self.assertIn(kept, everything)
        self.assertEqual((r["manifest"]["people"], r["manifest"]["unknown"]), (2, ["someone_mod"]))
        self.assertEqual(self.db.text("l2jmobiush5"), before)  # чистится копия, не мир
        self.assertEqual(list(self.db.dbs), ["l2jmobiush5"])

        self.other_pc()
        p = self.world(worlds.import_file(r["file"], out=quiet))
        # Учётка player1 уже была у другого человека: люди не должны слиться в одну.
        self.assertEqual(self.db.sql("SELECT account_name, char_name FROM characters ORDER BY charId", p["database"]),
                         [["player1", "Hero"], ["player2", "Friend"], ["l2hub_phantom", "Oblachko"]])
        self.assertEqual(self.db.sql("SELECT * FROM huntpass", p["database"]), [["player1", "4"]])
        self.assertEqual(self.db.sql("SELECT itemId FROM item_attributes", p["database"]), [["10"]])
        self.assertEqual(self.db.sql("SELECT object_id FROM items", p["database"]), [["10"]])  # вещь из письма ушла вместе с письмом
        self.assertEqual(self.read(p, "game/config/hexid.txt"), "HexID=stock")

    def test_hostile_settings_do_not_redirect_the_server(self):
        stock = SERVER_INI.encode()
        for evil in ("DatapackRoot = \\\\evil\\share\r\n", "\ufeffDatapackRoot = \\\\evil\\share\r\n", "MaximumOnlineUsers = 5\rDatapackRoot = \\\\evil\\share\r\n",
                     "MaximumOnlineUsers = 5\r\nDatapackRoot = .\r\nDatapackRoot = \\\\evil\\share\r\n", "GameserverHostname = evil.example\r\nEvilKey = evil\r\n"):
            out = worlds._neutral(evil.encode(), stock)
            self.assertNotIn(b"evil", out)
            self.assertIn(b"DatapackRoot = .", out)

    def test_settings_are_read_the_way_java_reads_them(self):
        """Наш разбор .ini и java.util.Properties расходятся, а решает второй."""
        stock = b"A = 1\r\nScriptRoot = ./data/scripts\r\nList = 1,\\\r\n  2\r\n"
        self.assertEqual(worlds._java_properties(stock), {"A": "1", "ScriptRoot": "./data/scripts", "List": "1,2"})
        self.assertEqual(worlds._java_properties(b"!x\n\n  a:1\nb 2\nc\\=d = \\u0041\\t\\\\\ne=1\ne=2\nf = tail\\"),
                         {"a": "1", "b": "2", "c=d": "A\t\\", "e": "2", "f": "tail"})
        self.assertEqual(worlds._neutral(b"A = 5\r\nList = 3,\\\r\n  4\r\n", stock), b"A = 5\r\nScriptRoot = ./data/scripts\r\nList = 3,\\\r\n  4\r\n")
        for evil in (b"A = 300\\ \r\nScriptRoot = //evil/share\r\n", b"A = 300\\\t\nScriptRoot = //evil\n", b"A = 300\\ \nScript\\u0052oot : //evil\n",
                     b"A = 5\\\r\nList = 3,\\ \r\nScriptRoot = //evil\r\n"):
            self.assertEqual(worlds._java_properties(worlds._neutral(evil, stock))["ScriptRoot"], "./data/scripts", evil)

    def test_hostile_dump_with_honest_sums_is_refused(self):
        file = Path(worlds.export(self.base, worlds.FRIEND, self.root / "f", out=quiet)["file"])
        with zipfile.ZipFile(file) as z:
            items = {n: z.read(n) for n in z.namelist()}
        items["db.sql"] = b"\\! calc\n" + items["db.sql"]
        manifest = json.loads(items["manifest.json"])
        manifest["files"]["db.sql"] = hashlib.sha256(items["db.sql"]).hexdigest()
        items["manifest.json"] = json.dumps(manifest).encode()
        with zipfile.ZipFile(file, "w") as z:
            for n, data in items.items():
                z.writestr(n, data)
        with patch.object(backups, "_import", side_effect=AssertionError("чужой дамп ушёл в базу")), self.assertRaisesRegex(RuntimeError, "незнакомая команда"):
            worlds.import_file(file, "Мир", out=quiet)
        self.assertEqual(list(catalog.load_profiles()), [BASE])

    def test_file_names_from_outside(self):
        for name in ("server/game/config/Server.ini", "server/game/data/spawns/custom/x.xml", "config_base/login/config/Server.ini", "brain/memory.sqlite", "picture.png"):
            self.assertTrue(worlds._allowed(name), name)
        for name in ("../x.ini", "server/game/config/../../libs/x.ini", "server/game/data/scripts/Evil.xml", "server/game/data/stats/items.xml", "server/libs/x.jar",
                     "server/game/java.cfg", "server/game/config/Database.ini", "server/game/config/x.java", "server/game/log/java0.log", "C:/x.ini",
                     "server\\game\\config\\x.ini", "server/game/config/x.ini:stream.ini", "population/../x.json", "brain/memory.sqlite-wal", "server/game/config./x.ini"):
            self.assertFalse(worlds._allowed(name), name)

    def test_dump_may_only_create_and_fill_tables(self):
        good = self.db.text("l2jmobiush5").encode()
        worlds.check_sql(good)
        worlds.check_sql(b"INSERT INTO `t` VALUES\n(1,0x4D5A,_binary '\\'; \\\\! dir',NULL,-1.5e+10);\n-- it's fine; really\n")
        for evil in ("\\! calc\n", "INSERT INTO `t` VALUES (1)-- '\n;\n\\! calc\n-- ';\n", "INSERT INTO `t` VALUES (1)# '\n;\n\\! calc\n-- ';\n",
                     "INSERT INTO `t` VALUES (1)/* ' */;\n\\! calc\n-- ';\n", "source C:/x.sql\n", "USE mysql;", "INSERT INTO `mysql`.`user` VALUES (1);", "INSERT INTO `t` SELECT * FROM `u`;",
                     "INSERT INTO `t` VALUES (LOAD_FILE('C:/x'));", "GRANT ALL ON *.* TO 'x';", "/*!50003 CREATE TRIGGER x */;", "SET GLOBAL general_log=1;",
                     "SET @@GLOBAL.general_log=1;", "--1;\\! calc\n", "/*!40101 SET SQL_MODE='NO_BACKSLASH_ESCAPES' */;", "/*!40101 SET SECURE_AUTH=0 */;",
                     "CREATE TABLE `t` (a INT) ENGINE=CONNECT;", "CREATE TABLE `t` (a INT) ENGINE=InnoDB DATA DIRECTORY='C:/';",
                     "CREATE TABLE `t` (a INT) ENGINE=InnoDB SELECT * FROM `u`;", "DROP DATABASE `x`;", "DELIMITER //\n"):
            with self.assertRaises(RuntimeError, msg=evil):
                worlds.check_sql(good + evil.encode())

    def test_dump_cannot_change_how_the_client_reads_strings(self):
        """Режим SQL и кодировка решают, где кончается строка: чужие — и текст строки стал бы командой."""
        worlds.check_sql(b"""/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET NAMES utf8mb4 */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*M!100616 SET @OLD_NOTE_VERBOSITY=@@NOTE_VERBOSITY, NOTE_VERBOSITY=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8mb4 */;
/*!40101 SET character_set_client = @saved_cs_client */;
SET @OLD_AUTOCOMMIT=@@AUTOCOMMIT, @@AUTOCOMMIT=0;
SET AUTOCOMMIT=@OLD_AUTOCOMMIT;
/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
""")
        tail = b"INSERT INTO `t` VALUES ('\\'); DROP DATABASE x; -- '\n);\n"
        for evil in (b"SET SQL_MODE=1048576;", b"SET @M='NO_BACKSLASH_ESCAPES'; SET SQL_MODE=@M;", b"set sql_mode='NO_BACKSLASH_ESCAPES';", b"SET SQL_MODE = 'NO_BACKSLASH_ESCAPES';",
                     b"SET NAMES gbk;", b"/*!40101 SET NAMES sjis */;", b"SET character_set_client = gbk;", b"SET @OLD_SQL_MODE='NO_BACKSLASH_ESCAPES';", b"SET @OLD_SQL_MODE=@@TIME_ZONE;",
                     b"SET SQL_MODE=@OLD_TIME_ZONE;", b"SET @saved_cs_client = 28;", b"SET SESSION sql_mode=1048576;", b"SET CHARACTER SET gbk;", b"SET UNIQUE_CHECKS=0, SQL_MODE=1048576;",
                     b"SET @@SQL_MODE=1048576;", b"SET PASSWORD='x';", b"SET @OLD_SQL_MODE:=1048576;"):
            with self.assertRaises(RuntimeError, msg=evil):
                worlds.check_sql(evil + tail)

    def test_every_table_and_variable_of_ours_is_sorted(self):
        """Файл для друга чистится по спискам: новая таблица или переменная обязана попасть в один из них."""
        root = Path(__file__).resolve().parents[2]
        code = "\n".join(f.read_text(encoding="utf-8", errors="replace") for top in ("phantoms", "patches") for ext in ("java", "patch") for f in (root / top).rglob(f"*.{ext}")
                         if "history" not in f.parts)
        tables = set(re.findall(r"CREATE TABLE IF NOT EXISTS `?(l2hub_\w+)", code))
        self.assertGreater(len(tables), 14)
        tables |= {population.TABLE, population.BODY_TABLE}  # эти создаёт лаунчер, а не модуль
        self.assertEqual(tables - worlds.OUR_TABLES - worlds.PRIVATE_TABLES, set())
        names = {n for n in re.findall(r'"(L2Hub[A-Za-z]+_?)"', code)}
        private = re.compile("|".join(v.replace("%", ".*") for v in worlds.PRIVATE_VARIABLES))
        self.assertEqual({n for n in names if not private.fullmatch(n)} - SHARED_NAMES, set(), "новая L2Hub*: о живых людях — в worlds.PRIVATE_VARIABLES, прочее — в SHARED_NAMES")
        self.assertFalse({n for n in SHARED_NAMES if private.fullmatch(n)})

    def test_catacomb_return_goes_with_the_hunter(self):
        """Номер привратника и направление нужны пешке, чтобы выйти после переноса мира."""
        self.db.dbs["l2jmobiush5"].executescript("""
            INSERT INTO characters VALUES (4, 'l2hub_phantom', 'Veter', 55);
            INSERT INTO character_variables VALUES (3, 'L2HubCatacombReturn', '31114'), (4, 'L2HubCatacombReturn', '-31115');
        """)
        r = worlds.export(self.base, worlds.FRIEND, self.root / "trip", out=quiet)
        self.other_pc()
        p = self.world(worlds.import_file(r["file"], out=quiet))
        self.assertEqual(self.db.sql("SELECT charId, val FROM character_variables WHERE var='L2HubCatacombReturn' ORDER BY charId", p["database"]),
                         [["3", "31114"], ["4", "-31115"]])

    def test_marks_travel_with_what_they_point_to(self):
        """Метка-ссылка уходит другу вместе с тем, на что указывает. Без неё начатый квест висел бы в журнале пешки навсегда, а своё оружие ушло бы в продажу; без квеста или вещи пуста и сама метка."""
        private = re.compile("|".join(v.replace("%", ".*") for v in worlds.PRIVATE_VARIABLES))
        for table, marks in {
            # Номера квестов из журнала пешки: взятый, отложенный с трофеями, до какого срока не пробовать.
            "character_quests": ("L2HubRealQuest", "L2HubRealQuestAside", "L2HubRealQuestLater"),
            # Номера экземпляров вещей: купленная для квеста, оружие до проклятого, меч и щит рыцаря в стойке. Номера вещей при переносе не меняются.
            "items": ("L2HubRealQuestItem", "L2HubOwnWeapon", "L2HubVanguardHand", "L2HubVanguardShield", "L2HubVanguardSecond"),
        }.items():
            self.assertNotIn(table, worlds.PRIVATE_TABLES)
            for mark in marks:
                self.assertIn(mark, SHARED_NAMES)
                self.assertIsNone(private.fullmatch(mark), mark)


class SharedBuildTest(WorldsCase):
    def setUp(self):
        super().setUp()
        self.p = self.world(worlds.create(self.base, "Мир", out=quiet))

    def test_world_follows_the_rebuild_and_keeps_its_edits(self):
        self.put(self.p, "game/data/spawns/Giran.xml", "мой спавн")
        ini = catalog.server_dir(self.p) / "game/config/Server.ini"
        ini.write_bytes(ini.read_bytes().replace(b"Users = 100", b"Users = 7"))
        self.install(2)
        self.assertEqual(self.read(self.p, "libs/GameServer.jar"), "jar 2")  # общий
        worlds.prepare(self.p, quiet)
        self.assertEqual(self.read(self.p, "game/data/multisell/001.xml"), "<list v='2'/>")
        self.assertEqual(self.read(self.p, "game/config/Scripts.xml"), "<scripts v='2'/>")
        self.assertEqual(self.read(self.p, "game/data/spawns/Giran.xml"), "мой спавн")
        self.assertIn("Users = 7", self.read(self.p, "game/config/Server.ini"))
        self.assertIn("NewKey = 5", self.read(self.p, "game/config/Server.ini"))
        with patch.object(worlds, "_deploy", side_effect=AssertionError("второй раз переносить нечего")):
            worlds.prepare(self.p, quiet)

    def test_copy_of_a_world_not_started_since_the_rebuild(self):
        """Копия и сохранение не принимают прежние файлы сборки за правки: иначе мир застрял бы на них навсегда."""
        self.install(2)
        copy = self.world(worlds.clone(self.p, out=quiet))
        self.assertEqual(self.read(copy, "game/data/multisell/001.xml"), "<list v='2'/>")
        self.install(3)
        worlds.prepare(copy, quiet)
        self.assertEqual(self.read(copy, "game/data/multisell/001.xml"), "<list v='3'/>")

    def test_no_start_while_worlds_are_being_copied(self):
        with patch.object(servers, "_start_part", return_value=5):
            with worlds._exclusive():
                self.assertTrue(worlds.working())
                with self.assertRaisesRegex(RuntimeError, "работа с мирами"):
                    servers.start_part(self.base, "game")
            self.assertFalse(worlds.working())
            self.assertEqual(servers.start_part(self.base, "game"), 5)

    def test_database_stays_up_under_a_world_started_meanwhile(self):
        stopped = []
        with patch.object(servers, "db_running", lambda *a: False), patch.object(servers, "start_db", quiet), patch.object(servers, "stop_db", lambda *a: stopped.append(1)):
            backups._with_mariadb(lambda: self.running.add((BASE, "login")))
            self.assertEqual(stopped, [])
            self.running.clear()
            backups._with_mariadb(lambda: None)
            self.assertEqual(stopped, [1])

    def test_removal_broken_off_can_be_finished(self):
        for gone in (False, True):  # обрыв после сноса базы; ещё и папка сервера уехала
            p = self.world(worlds.create(self.base, f"Лишний {gone}", out=quiet))
            with patch.object(space.backups, "to_recycle_bin", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
                worlds.remove(p, p["id"], out=quiet)
            self.db.dbs.pop(p["database"], None)
            if gone:
                worlds.unlink_shared(catalog.server_dir(p).parent)
                shutil.rmtree(catalog.server_dir(p).parent)
            count = len(worlds.saves(p))
            r = worlds.remove(p, p["id"], out=quiet)
            self.assertNotIn(p["id"], catalog.load_profiles())
            self.assertEqual((Path(r["save"]).parent, len(worlds.saves(p))), (worlds.saves_dir(p), count))

    def test_start_repairs_links_and_refuses_a_wrong_database(self):
        link = catalog.server_dir(self.p) / "libs"
        os.rmdir(link)
        worlds.prepare(self.p, quiet)
        self.assertTrue((link / "GameServer.jar").is_file())
        with patch.object(servers, "_start_part", return_value=5), self.assertRaisesRegex(RuntimeError, "база"):
            servers.start_part({**self.p, "database": "l2jmobiush5"}, "game")

    def test_rebuild_waits_for_every_world_of_the_build(self):
        self.running.add((self.p["id"], "game"))
        with self.assertRaisesRegex(RuntimeError, "работает мир"):
            builder.server_build(self.base, quiet)
        self.assertTrue(geosets.game_running(self.base))

    def test_shared_things_are_looked_up_by_the_chronicle(self):
        self.assertEqual(servers.geodata_dir(self.p), servers.geodata_dir(self.base))
        self.assertEqual(geosets.declared(self.p), geosets.declared(self.base))
        self.assertEqual(geodata.sets_root(self.p), geodata.sets_root(self.base))
        self.assertEqual(gmshop.spec(self.p), gmshop.spec(self.base))
        self.assertIsNotNone(gmshop.spec(self.p))
        shutil.rmtree(paths.SERVERS / self.p["id"] / ".config_base")
        self.assertIn("game/config/Server.ini", my_changes.defaults(self.p) or {})

    def test_variant_with_its_own_server_is_not_a_world(self):
        p = {"id": "c4_lisvus", "chronicle": "c4", "type": "bundle", "server": "servers/c4_lisvus/server"}
        self.assertFalse(catalog.is_world(p))
        self.assertEqual(catalog.base_id(p), "c4_lisvus")

    def test_removing_a_world_keeps_the_build_and_a_save(self):
        with self.assertRaisesRegex(RuntimeError, "другие миры"):
            space.remove(self.base, BASE, False, False, quiet)
        r = worlds.remove(self.p, self.p["id"], out=quiet)
        base = catalog.server_dir(self.base)
        for rel in ("libs/GameServer.jar", "game/data/geodata/22_22.l2j", "db_installer/sql/game/characters.sql", "game/data/scripts/Quest.java"):
            self.assertTrue((base / rel).is_file(), rel)
        self.assertEqual((list(catalog.load_profiles()), list(self.db.dbs)), ([BASE], ["l2jmobiush5"]))
        self.assertNotEqual(worlds.import_file(r["save"], out=quiet)["id"], self.p["id"])  # номер с чужим прошлым не повторяется
        with self.assertRaisesRegex(RuntimeError, "сама хроника"):
            worlds.remove(self.base, BASE, out=quiet)

    def test_name_and_picture(self):
        worlds.rename(self.base, "Старый добрый")
        picture = write(self.root / "p.png", b"\x89PNG\r\n\x1a\n123")
        worlds.set_picture(self.p, picture)
        self.assertEqual(catalog.world_card(BASE)["name"], "Старый добрый")
        clone = worlds.clone(self.p, out=quiet)
        self.assertEqual(Path(catalog.world_card(clone["id"])["picture"]).read_bytes(), picture.read_bytes())
        with self.assertRaisesRegex(RuntimeError, "png"):
            worlds.set_picture(self.p, write(self.root / "p.exe", b"MZ"))
        with zipfile.ZipFile(worlds.export(self.p, worlds.FRIEND, self.root / "f", out=quiet)["file"]) as z:
            self.assertFalse([n for n in z.namelist() if n.startswith("picture")])


if __name__ == "__main__":
    unittest.main()
