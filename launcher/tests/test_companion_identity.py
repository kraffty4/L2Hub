# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Номера напарников после отката бэкапа, вайпа или смены базы (docs/PHANTOMS.md, 4.144).

Настоящие классы личной пачки и PhantomManager.loadOrCreate на модели таблицы characters: файлы data/*.properties остались
от прежней базы, а персонажи в ней другие. Плюс файлы личной пачки в вайпе и строка «Номера напарников» в «Проверить всё»."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import health, wipe

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
IDS, INSTANCES, PARTIES = "L2HubPersonalCompanions", "L2HubPersonalInstances", "L2HubSavedPersonalParties"
NAMES = "L2HubPersonalNameAssignments"
BOT = "l2hub_phantom"


def java_home():
    roots = [Path(os.environ["JAVA_HOME"])] if os.environ.get("JAVA_HOME") else []
    roots += (ROOT / "runtime").glob("jdk-*")
    exe = ".exe" if os.name == "nt" else ""
    return next(((r / "bin" / f"java{exe}", r / "bin" / f"javac{exe}") for r in roots if (r / "bin" / f"javac{exe}").is_file()), None)


def text(name):
    return (CORE / f"{name}.java").read_text(encoding="utf-8")


def body(source):
    """Класс без package и импортов: импорты JDK общие, классы Mobius — заглушки рядом."""
    source = re.sub(r"^package .*$", "", source, flags=re.M)
    source = re.sub(r"\bimport [\w.*]+;", "", source)
    return re.sub(r"^public (final )?class", r"\1class", re.sub(r"\borg\.l2jmobius\.[a-z.]+\.(?=[A-Z])", "", source), flags=re.M)


def saved_party():
    """Из PersonalSavedParty — хранилище и бронь; окно и призыв пачки тут не нужны."""
    source = body(text("PersonalSavedParty"))
    lines = source.splitlines()
    head = [x for x in lines if x.startswith((" static final Logger LOG", " static{", " static String key(", " static String reservation("))]
    assert len(head) == 4
    return "final class PersonalSavedParty {\n" + "\n".join(head) + "\n" + source[source.index(" static final class Store {"):]


def load_or_create():
    source = text("PhantomManager")
    methods = []
    for signature in ("\tprivate Player loadOrCreate(", "\tprivate int findCharId("):
        start = source.index(signature)
        methods.append(source[start:source.index("\n\t}", start) + 3])
    return "\n".join(methods).replace("private Player", "Player")


class CompanionIdentityTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        found = java_home()
        if not found:
            raise unittest.SkipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        cls.java, javac = found
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        source = STUBS.replace("/* loadOrCreate */", load_or_create()) + saved_party() + "".join(
            body(text(name)) for name in ("PhantomFiles", "PersonalCompanionNames", "PersonalCompanionPool", "PersonalNamePool", "PersonalWorldCheck", "PhantomTemplate"))
        file = Path(cls.tmp.name) / "Check.java"
        file.write_bytes(source.encode())
        r = subprocess.run([str(javac), "-encoding", "UTF-8", "-nowarn", "-d", cls.tmp.name, str(file)], capture_output=True, timeout=120,
                           encoding="utf-8", errors="replace")
        assert r.returncode == 0, r.stdout + r.stderr

    def world(self, db, actions, files=None, keep=None):
        """db — {номер: (имя, аккаунт)}; действия — см. Check.main. Возвращает ответы и персонажей; файлы — в self.files."""
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp) / "data"
            data.mkdir()
            for name, content in (files or {}).items():
                (data / f"{name}.properties").write_bytes(content.encode())
            r = subprocess.run([str(self.java), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", self.tmp.name, "Check",
                                ";".join(f"{i}:{n}:{a}" for i, (n, a) in db.items()), *actions],
                               cwd=tmp, capture_output=True, timeout=60, encoding="utf-8", errors="replace")
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.log = r.stderr
            self.files = {f.stem: dict(re.findall(r"^([^#=]+)=(.*)$", f.read_text(encoding="utf-8"), re.M)) for f in data.glob("*.properties")}
            self.raw = {f.stem: f.read_text(encoding="utf-8") for f in data.glob("*.properties")}
        answers = [x[2:] for x in r.stdout.splitlines() if x.startswith("> ")]
        chars = {int(i): n for i, n in (x[2:].split(":") for x in r.stdout.splitlines() if x.startswith("= "))}
        return answers, chars

    def test_missing_number_makes_a_new_companion(self):
        # Случай пользователя: файл от прежней базы, в этой ни номера, ни напарника.
        answers, chars = self.world({50: ("Hero", "me")}, ["call:50:Vesna"], {IDS: "healer.id=777\nhealer.name=Vesna\n"})
        self.assertEqual(answers, ["Vesna 1000"])
        self.assertEqual(chars[1000], "Vesna")
        self.assertEqual(self.files[IDS]["healer.id"], "1000")
        self.assertIn("Companion Vesna (healer): stored character number 777 is not in this database", self.log)

    def test_missing_number_finds_the_companion_by_name(self):
        # Вернулась своя база: там Vesna под другим номером и со старым, до переименования, именем.
        answers, chars = self.world({50: ("Hero", "me"), 60: ("Vesna", BOT)}, ["call:50:Vesna"], {IDS: "healer.id=777\nhealer.name=Vesna\n"})
        self.assertEqual((answers, chars), (["Vesna 60"], {50: "Hero", 60: "Vesna"}))

    def test_number_of_a_player_refuses(self):
        answers, chars = self.world({50: ("Hero", "me"), 777: ("Friend", "other")}, ["call:50:Vesna"], {IDS: "healer.id=777\nhealer.name=Vesna\n"})
        self.assertEqual((answers, chars), (["Vesna отказ"], {50: "Hero", 777: "Friend"}))
        self.assertEqual(self.files[IDS]["healer.id"], "777")
        self.assertIn("belongs to player character Friend on another account", self.log)

    def test_number_of_a_pawn_leaves_the_pawn_alone(self):
        # Пешка из шаблонов, пешка другого населения и другой напарник под старым номером.
        for name in ("Pawn", "Stranger", "Bulat"):
            with self.subTest(name):
                answers, chars = self.world({50: ("Hero", "me"), 777: (name, BOT)}, ["call:50:Vesna"], {IDS: "healer.id=777\nhealer.name=Vesna\n"})
                self.assertEqual((answers, chars), (["Vesna 1000"], {50: "Hero", 777: name, 1000: "Vesna"}))
                self.assertIn(f"777 is another phantom, {name}", self.log)

    def test_pawn_does_not_enter_as_a_companion(self):
        # Имя копии помощника досталось пешке из новой таблицы: персонаж под этим именем — помощника.
        db = {50: ("Hero", "me"), 60: ("Pawn", BOT)}
        answers, chars = self.world(db, ["call:50:Pawn"], {IDS: "gladiator.2.id=60\ngladiator.2.name=Pawn\n"})
        self.assertEqual((answers, chars), (["Pawn отказ"], {50: "Hero", 60: "Pawn"}))
        self.assertEqual(self.world(db, ["call:50:Pawn"])[0], ["Pawn 60"])

    def test_forgotten_name_of_a_pawn_is_not_searched(self):
        # Прежнее имя напарника теперь носит пешка: поиск по имени не должен её забрать.
        answers, chars = self.world({50: ("Hero", "me"), 60: ("Pawn", BOT)}, ["call:50:Vesna"], {IDS: "healer.id=777\nhealer.name=Pawn\n"})
        self.assertEqual((answers, chars), (["Vesna 1000"], {50: "Hero", 60: "Pawn", 1000: "Vesna"}))

    def test_ordinary_calls_are_unchanged(self):
        same = "healer.id=60\nhealer.name=Vesna\n"
        answers, chars = self.world({50: ("Hero", "me"), 60: ("Vesna", BOT)}, ["call:50:Vesna", "call:50:Vesna"], {IDS: same})
        self.assertEqual((answers, chars), (["Vesna 60", "Vesna 60"], {50: "Hero", 60: "Vesna"}))
        self.assertEqual(self.raw[IDS], same)  # файл не переписан
        self.assertEqual(self.log, "")
        # Первый призыв без файла.
        answers, _ = self.world({50: ("Hero", "me")}, ["call:50:Vesna", "call:50:Bulat"])
        self.assertEqual(answers, ["Vesna 1000", "Bulat 1001"])

    def test_rename_and_rollback_past_it(self):
        # Переименование в настройках: персонаж тот же, прежнее имя записано.
        answers, chars = self.world({50: ("Hero", "me"), 60: ("Elder", BOT)}, ["call:50:Vesna"], {IDS: "healer.id=60\nhealer.name=Elder\n"})
        self.assertEqual((answers, chars[60]), (["Vesna 60"], "Vesna"))
        self.assertEqual(self.files[IDS]["healer.old"], "Elder")
        # Откат базы за переименование: номер прежний, имя старое — это он же.
        answers, chars = self.world({50: ("Hero", "me"), 60: ("Elder", BOT)}, ["call:50:Vesna"], {IDS: self.raw[IDS]})
        self.assertEqual((answers, chars), (["Vesna 60"], {50: "Hero", 60: "Vesna"}))

    def test_silent_database_changes_nothing(self):
        files = {IDS: "healer.id=777\nhealer.name=Vesna\n", PARTIES: "900=healer\n"}
        self.world({50: ("Hero", "me")}, ["down", "reserved:50:Bulat"], files)
        self.assertEqual(self.raw, files)

    def test_saved_party_of_an_absent_player_holds_nobody(self):
        files = {PARTIES: "900=healer;gladiator\n901=buffer\n"}
        # Хозяин на месте — бронь держит, как раньше.
        answers, _ = self.world({50: ("Hero", "me"), 900: ("Friend", "other")}, ["reserved:50:Vesna", "reserved:50:Mityai"], files)
        self.assertEqual(answers, ["занят", "свободен"])
        # Хозяина нет или его номер достался пешке — помощник свободен, запись остаётся до возврата базы.
        for db in ({50: ("Hero", "me")}, {50: ("Hero", "me"), 900: ("Pawn", BOT)}):
            answers, _ = self.world(db, ["reserved:50:Vesna", "save:50:healer", "reserved:50:Vesna"], files)
            self.assertEqual(answers, ["свободен", "сохранено", "свободен"])
            self.assertEqual(self.files[PARTIES], {"900": "gladiator", "901": "buffer", "50": "healer"})

    def test_instances_of_an_absent_player_stay_in_the_file(self):
        files = {INSTANCES: "gladiator.2=900\ngladiator.3=50\n", IDS: "gladiator.3.id=777\ngladiator.3.name=Bastet\n"}
        # Своя копия Hero — gladiator.3: номер от прежней базы забыт, помощник создаётся.
        answers, chars = self.world({50: ("Hero", "me")}, ["templates", "acquire:50:gladiator", "acquire:50:gladiator"], files)
        self.assertEqual(answers[0], "gladiator.3")
        self.assertEqual(self.files[INSTANCES], {"gladiator.2": "900", "gladiator.3": "50"})
        self.assertEqual(sorted(chars), [50, 1000, 1001])
        self.assertIn("Personal instance gladiator.2 is not used", self.log)
        # База вернулась — копия снова на месте.
        answers, _ = self.world({50: ("Hero", "me"), 900: ("Friend", "other")}, ["templates"], files)
        self.assertEqual(answers, ["gladiator.2 gladiator.3"])

    def test_name_of_a_player_gives_way(self):
        # Другая база: имя Vesna у персонажа игрока. Напарник приходит под свободным, игрок узнаёт об этом один раз.
        db = {50: ("Hero", "me"), 80: ("Vesna", "other"), 81: ("Vesna2", "other")}
        said = "Имя занято персонажем игрока: Vesna. Напарника теперь зовут Vesna3."
        answers, chars = self.world(db, ["call:50:Vesna", "notice:50:Vesna3", "notice:50:Vesna3", "notice:80:Vesna3", "notice:50:Bulat"],
                                    {IDS: "healer.id=777\nhealer.name=Vesna\n"})
        self.assertEqual(answers, ["Vesna3 1000", said, "-", said, "-"])
        self.assertEqual(chars, {50: "Hero", 80: "Vesna", 81: "Vesna2", 1000: "Vesna3"})
        self.assertEqual({k: v for k, v in self.files[IDS].items() if k.startswith("healer")},
                         {"healer.id": "1000", "healer.name": "Vesna3", "healer.old": "Vesna"})
        self.assertIn("Companion Vesna: the name belongs to a player character", self.log)
        # Следующий старт: Vesna2 освободилось, но имя уже выбрано и записано.
        again = {50: ("Hero", "me"), 80: ("Vesna", "other"), 1000: ("Vesna3", BOT)}
        saved = self.raw[IDS]
        answers, chars = self.world(again, ["call:50:Vesna"], {IDS: saved})
        self.assertEqual((answers, chars[1000], self.raw[IDS]), (["Vesna3 1000"], "Vesna3", saved))
        # Имя освободилось — напарник возвращает его, персонаж тот же.
        answers, chars = self.world({50: ("Hero", "me"), 1000: ("Vesna3", BOT)}, ["call:50:Vesna"], {IDS: saved})
        self.assertEqual((answers, chars), (["Vesna 1000"], {50: "Hero", 1000: "Vesna"}))
        # Вернулась прежняя база со своей Vesna под старым номером.
        answers, chars = self.world({50: ("Hero", "me"), 777: ("Vesna", BOT)}, ["call:50:Vesna"], {IDS: saved})
        self.assertEqual((answers, chars), (["Vesna 777"], {50: "Hero", 777: "Vesna"}))

    def test_known_companion_keeps_its_character(self):
        # Персонаж напарника в базе есть (номер верный), занято только нынешнее имя: это переименование, а не новый персонаж.
        answers, chars = self.world({50: ("Hero", "me"), 60: ("Elder", BOT), 80: ("Vesna", "other")}, ["call:50:Vesna"],
                                    {IDS: "healer.id=60\nhealer.name=Elder\n"})
        self.assertEqual((answers, chars), (["Elder 60"], {50: "Hero", 60: "Elder", 80: "Vesna"}))

    def test_free_name_is_never_someone_else(self):
        # Vesna2 — чужой фантом (копия до переименований, пешка прежнего населения): его персонажа напарник не берёт.
        answers, chars = self.world({50: ("Hero", "me"), 61: ("Vesna2", BOT), 80: ("Vesna", "other")}, ["call:50:Vesna"])
        self.assertEqual((answers, chars[61], chars[1000]), (["Vesna3 1000"], "Vesna2", "Vesna3"))
        # Нынешний Bulat2 и копия gladiator.2, чьё прежнее имя тоже Bulat2: каждому свой персонаж.
        db = {50: ("Hero", "me"), 80: ("Bulat", "other")}
        answers, chars = self.world(db, ["call:50:Bulat", "copy:50:gladiator.2"], {INSTANCES: "gladiator.2=50\n"})
        self.assertEqual(answers[0], "Bulat2 1000")
        self.assertRegex(answers[1], r"^\w+ 1001$")
        self.assertEqual(chars[1000], "Bulat2")

    def test_copy_gives_way_too(self):
        db = {50: ("Hero", "me"), 70: ("Elder", BOT), 80: ("Bastet", "other")}
        files = {INSTANCES: "gladiator.2=50\n", NAMES: "gladiator.2=Bastet\n", IDS: "gladiator.2.id=70\ngladiator.2.name=Elder\n"}
        answers, chars = self.world(db, ["copy:50:gladiator.2"], files)
        name = self.files[NAMES]["gladiator.2"]
        self.assertNotEqual(name, "Bastet")
        self.assertEqual((answers, chars), ([f"{name} 70"], {50: "Hero", 70: name, 80: "Bastet"}))
        self.assertIn(f"Companion Bastet: the name belongs to a player character in this database, the companion is called {name}.", self.log)

    def test_companion_without_a_profile(self):
        # Interlude, Classic, Essence: профилей и файла номеров нет, имя с номером выбирается одинаково на каждом старте.
        db = {50: ("Hero", "me"), 80: ("Zarya", "other")}
        answers, chars = self.world(db, ["call:50:Zarya", "call:50:заря"])
        self.assertEqual((answers, chars[1000]), (["Zarya2 1000", "Zarya2 1000"], "Zarya2"))
        answers, _ = self.world({**db, 1000: ("Zarya2", BOT)}, ["call:50:Zarya"])
        self.assertEqual(answers, ["Zarya2 1000"])

    def test_name_taken_while_the_server_runs(self):
        answers, chars = self.world({50: ("Hero", "me")}, ["held:50:Vesna", "player:80:Vesna", "call:50:Vesna", "held:50:Vesna"])
        self.assertEqual(answers, ["свободно", "Vesna отказ", "у игрока"])
        self.assertEqual(chars, {50: "Hero", 80: "Vesna"})

    def test_reload_keeps_the_chosen_name(self):
        # //phantom reload при напарнике в мире: игрок с именем Vesna уже удалён или база молчит, а имена прежние до перезапуска.
        for change in ("drop:80", "silent"):
            with self.subTest(change):
                answers, _ = self.world({50: ("Hero", "me"), 80: ("Vesna", "other"), 81: ("Zarya", "other")},
                                        ["call:50:Vesna", "call:50:Zarya", change, "reload", "names:50"])
                self.assertEqual(answers, ["Vesna2 1000", "Zarya2 1001", "Bulat Mityai Vesna2 Zarya2"])

    def test_blueprint_is_not_checked(self):
        # Описание профессии в мир не выходит: персонаж игрока с таким именем ему не мешает и журнал не засоряет.
        self.world({50: ("Hero", "me"), 80: ("Paladin", "other")}, ["templates"])
        self.assertEqual(self.log, "")


class WipeFilesTest(unittest.TestCase):
    """Вайп и откат на файлах, без MariaDB: база подменена, счёт строк одинаковый."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.game = self.home / "servers/example/server/game"
        self.p = {"id": "example", "type": "mobius", "database": "exampledb"}
        dump = self.home / "data/backups/db/example/before.sql"
        self.write(dump, "-- Dump completed")
        for target, name, value in (
                (wipe.paths, "HOME", self.home), (wipe.paths, "DATA", self.home / "data"), (wipe.paths, "BACKUPS", self.home / "data/backups"),
                (wipe.catalog, "server_dir", lambda p: self.game.parent), (wipe, "_exists", lambda db: False), (wipe, "_guard_objects", lambda db: None),
                (wipe, "_installer", lambda p: ([], set())), (wipe, "_build_new", lambda p, game: "new"), (wipe, "_create_side", lambda p, s: s),
                (wipe, "_drop_side", lambda db: None), (wipe, "_swap", lambda *a: None), (wipe, "_counts", lambda db: {"characters": 1}),
                (wipe, "_verify_dump", lambda *a: None), (wipe, "blocker", lambda p: None), (wipe.backups, "_import", lambda *a: None),
                (wipe.backups, "make", lambda p, label: {"name": "before.sql"}), (wipe.backups, "_log", lambda *a: None),
                (wipe, "settle_commands", lambda *a: None)):
            patcher = patch.object(target, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.old = {name: self.game / f"data/{name}.properties" for name in (IDS, INSTANCES, "L2HubPersonalNameAssignments", PARTIES)}
        for name, path in self.old.items():
            self.write(path, "old " + name)
        self.write(self.game / "data/L2HubPhantoms.xml", "<list/>")
        self.write(self.game / "log/L2HubMarket.json", "{}")

    @staticmethod
    def write(path, content):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def test_wipe_takes_companion_files_and_undo_returns_them(self):
        r = wipe._wipe(self.p, lambda _: None)
        self.assertEqual(r["files"], 5)
        self.assertFalse(any(f.exists() for f in self.old.values()))
        self.assertTrue((self.game / "data/L2HubPhantoms.xml").is_file())  # данные сборки — не мир
        self.write(self.old[IDS], "new world")
        undone = wipe._undo(self.p, wipe._find(self.p, None), lambda _: None)
        for name, path in self.old.items():
            self.assertEqual(path.read_text(encoding="utf-8"), "old " + name)
        kept = Path(undone["folder"]) / "files" / self.old[IDS].relative_to(self.home)
        self.assertEqual(kept.read_text(encoding="utf-8"), "new world")

    def test_broken_undo_blocks_the_start(self):
        wipe._wipe(self.p, lambda _: None)
        self.assertIsNone(wipe.start_blocker(self.p))
        with patch.object(wipe.shutil, "copy2", side_effect=OSError("погас свет")), self.assertRaises(OSError):
            wipe._undo(self.p, wipe._find(self.p, None), lambda _: None)
        self.assertIn("Откат вайпа прервался", wipe.start_blocker(self.p))
        wipe._undo(self.p, wipe._find(self.p, None), lambda _: None)  # повтор доводит до конца
        self.assertIsNone(wipe.start_blocker(self.p))
        self.assertEqual(self.old[IDS].read_text(encoding="utf-8"), "old " + IDS)

    def test_undo_of_an_older_wipe_keeps_companion_files(self):
        wipe._wipe(self.p, lambda _: None)
        manifest = wipe._find(self.p, None)
        del manifest["companions"]
        manifest["files"] = [f for f in manifest["files"] if not f["path"].endswith(".properties")]
        self.write(self.old[PARTIES], "both worlds")
        wipe._undo(self.p, manifest, lambda _: None)
        self.assertEqual(self.old[PARTIES].read_text(encoding="utf-8"), "both worlds")


class CompanionIdsCheckTest(unittest.TestCase):
    def check(self, content, rows):
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp) / "game/data"
            data.mkdir(parents=True)
            if content is not None:
                (data / f"{IDS}.properties").write_text(content, encoding="utf-8")
            with patch.object(health.catalog, "server_dir", return_value=Path(tmp)), patch.object(health.servers, "db_query", return_value=rows):
                return health.companion_ids_check({"id": "example"})

    def test_verdicts(self):
        content = "#x\nhealer.id=60\nhealer.name=Vesna\ngladiator.2.id=70\ngladiator.2.name=Bastet\n"
        self.assertIsNone(self.check(None, []))
        self.assertIsNone(self.check("#x\n", []))
        self.assertEqual(self.check(content, [["60", "Vesna", BOT]])[::2], ("ok", "персонажи на месте: 1"))
        for rows in ([], [["60", "Pawn", BOT]]):
            self.assertEqual(self.check(content, rows)[::2], ("na", "от другой базы: healer"))
        self.assertEqual(self.check(content, [["60", "Vesna", BOT], ["70", "Friend", "other"]])[::2], ("warn", "заняты персонажами игроков: gladiator.2 — Friend"))


STUBS = r"""
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

class Check {
    static String name(String key) { return PersonalCompanionNames.name(key); }
    /**
     * call:<игрок>:<имя> — бронь, доступ и loadOrCreate; acquire:<игрок>:<класс> — помощник класса и его персонаж; reserved:<игрок>:<имя>;
     * save:<игрок>:<состав>; templates — живые копии; down — база не отвечает; copy:<игрок>:<ключ копии>; notice:<игрок>:<имя> — что скажут при призыве;
     * drop:<номер> — персонажа удалили; silent — база замолчала; reload — //phantom reload; names — имена напарников;
     * player:<номер>:<имя> — игрок создал персонажа; held:<игрок>:<имя> — чьё имя.
     */
    public static void main(String[] args) throws Exception {
        for (String row : args[0].split(";")) { String[] p = row.split(":"); Db.rows.put(Integer.parseInt(p[0]), new String[] {p[1], p[2]}); }
        if (args[1].equals("down")) Db.down = true;
        PhantomData data = PhantomData.getInstance();
        for (int i = 1; i < args.length; i++) {
            String[] a = args[i].split(":");
            if (a[0].equals("player")) { Db.rows.put(Integer.parseInt(a[1]), new String[] {a[2], "other"}); continue; }
            if (a[0].equals("drop")) { Db.rows.remove(Integer.parseInt(a[1])); continue; }
            Player player = a.length > 1 ? Player.of(Integer.parseInt(a[1])) : null;
            switch (a[0]) {
                case "down" -> {}
                case "templates" -> say(String.join(" ", data.getCompanions().stream().filter(PersonalCompanionPool::dynamic).map(PersonalSavedParty::key).sorted().toList()));
                case "reserved" -> say(PersonalSavedParty.reservation(player, data.getTemplate(a[2])) == null ? "свободен" : "занят");
                case "save" -> { PersonalSavedParty.STORE.set(player.getObjectId(), List.of(a[2].split(";"))); say("сохранено"); }
                case "call" -> call(player, find(data, a[2]));
                case "silent" -> Db.down = true;
                case "reload" -> data.load();
                case "names" -> say(String.join(" ", data.getCompanions().stream().map(PhantomTemplate::getName).filter(n -> !n.equals("Paladin")).sorted().toList()));
                case "copy" -> call(player, data.getTemplate(name(a[2])));
                case "notice" -> say(Objects.requireNonNullElse(PersonalCompanionNames.notice(player, a[2]), "-"));
                case "held" -> say(PersonalWorldCheck.heldByPlayer(a[2]) ? "у игрока" : "свободно");
                case "acquire" -> { PhantomTemplate t = PersonalCompanionPool.acquire(player, a[2]); call(player, t); Eligible.busy.add(t); }
                default -> throw new IllegalArgumentException(args[i]);
            }
        }
        Db.rows.forEach((id, row) -> System.out.println("= " + id + ":" + row[0]));
    }
    /** Как PhantomUi: по имени, а иначе по прежним именам и прозвищам. */
    static PhantomTemplate find(PhantomData data, String name) {
        PhantomTemplate found = data.getTemplate(PersonalCompanionNames.canonical(name));
        return found != null ? found : data.templates.values().stream().filter(t -> t.getAliases().contains(name.toLowerCase(Locale.ROOT))).findFirst().orElseThrow();
    }
    static void call(Player player, PhantomTemplate template) {
        String refused = PersonalCompanionPool.permission(player, template, null);
        Player phantom = refused == null ? PhantomManager.getInstance().loadOrCreate(template) : null;
        say(template.getName() + " " + (phantom == null ? "отказ" : phantom.getObjectId()));
    }
    static void say(String text) { System.out.println("> " + text); }
}
class Eligible { static final Set<PhantomTemplate> busy = new HashSet<>(); }

class Db {
    static final Map<Integer, String[]> rows = new TreeMap<>();
    static boolean down;
    static int next = 1000;
    static int id(String name, String account) {
        for (var e : rows.entrySet()) if (e.getValue()[0].equalsIgnoreCase(name) && ((account == null) || e.getValue()[1].equalsIgnoreCase(account))) return e.getKey();
        return 0;
    }
}
class DatabaseFactory {
    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler h) { return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class[] {type}, h); }
    static Connection getConnection() throws SQLException {
        if (Db.down) throw new SQLException("нет связи");
        return proxy(Connection.class, (c, m, a) -> m.getName().equals("prepareStatement") ? statement((String) a[0]) : null);
    }
    static PreparedStatement statement(String sql) {
        Object[] in = new Object[3];
        return proxy(PreparedStatement.class, (s, m, a) -> {
            if (m.getName().startsWith("set")) in[(Integer) a[0]] = a[1];
            if (!m.getName().equals("executeQuery")) return null;
            String[] row; int id;
            if (sql.contains("WHERE charId=?")) { id = (Integer) in[1]; row = Db.rows.get(id); }
            else { id = Db.id((String) in[1], (String) in[2]); row = Db.rows.get(id); }
            boolean[] read = new boolean[1];
            return proxy(ResultSet.class, (r, n, b) -> switch (n.getName()) {
                case "next" -> { boolean has = (row != null) && !read[0]; read[0] = true; yield has; }
                case "getInt" -> id;
                case "getString" -> row[b[0].equals("char_name") ? 0 : 1];
                default -> null;
            });
        });
    }
}
class CharInfoTable {
    static CharInfoTable getInstance() { return new CharInfoTable(); }
    String getNameById(int id) { String[] row = Db.rows.get(id); return row == null ? null : row[0]; }
    boolean doesCharNameExist(String name) { return Db.id(name, null) > 0; }
    void addName(Player player) {}
}
class PhantomManager {
    static final Logger LOGGER = Logger.getLogger("PhantomManager");
    static final String FIND_CHARACTER = "SELECT charId FROM characters WHERE char_name=? AND account_name=?";
    static PhantomManager getInstance() { return new PhantomManager(); }
    Player getPhantom(PhantomTemplate template) { return null; }
    boolean isPhantom(Player player) { return false; }
    /* loadOrCreate */
}
class Player {
    int id; String name, account;
    static Player of(int id) { Player p = new Player(); p.id = id; p.name = Db.rows.get(id)[0]; p.account = Db.rows.get(id)[1]; return p; }
    static Player create(Object template, String account, String name, PlayerAppearance look) {
        Player p = new Player(); p.id = Db.next++; p.name = name; p.account = account; p.storeMe(); return p;
    }
    int getObjectId() { return id; }
    int getClanId() { return 0; }
    String getName() { return name; }
    void setName(String name) { this.name = name; }
    void storeMe() { Db.rows.put(id, new String[] {name, account}); }
    boolean isInParty() { return false; }
    Party getParty() { return null; }
    double getMaxHp() { return 1; } double getMaxMp() { return 1; } double getMaxCp() { return 1; }
    void setCurrentHp(double v) {} void setCurrentMp(double v) {} void setCurrentCp(double v) {}
    void setVitalityPoints(int points, boolean quiet) {}
    void setXYZInvisible(int x, int y, int z) {}
    void setTitle(String title) {}
    void setOnlineStatus(boolean on, boolean update) {}
}
class Party { List<Player> getMembers() { return List.of(); } boolean containsPlayer(Player player) { return false; } }
class Clan { int getId() { return 0; } }
record PlayerAppearance(byte face, byte color, byte style, boolean female) {}
class PlayerTemplate {}
class PlayerTemplateData { static PlayerTemplateData getInstance() { return new PlayerTemplateData(); } PlayerTemplate getTemplate(int id) { return new PlayerTemplate(); } }
class PlayerConfig { static boolean ENABLE_VITALITY; static int STARTING_VITALITY_POINTS; }
class PlayerStat { static final int MAX_VITALITY_POINTS = 1; }
class PhantomsConfig { static final String PHANTOM_ACCOUNT = "l2hub_phantom"; }
class Disconnection { static Disconnection of(Player player) { return new Disconnection(); } void storeAndDelete() {} }
class Location { int getX() { return 1; } int getY() { return 1; } int getZ() { return 1; } }
class PhantomCompat { static Player loadPhantom(int id, PhantomTemplate template) { return Player.of(id); } static void store(Player player) { player.storeMe(); } }
class PhantomText { static String tr(String text) { return text; } }
class PhantomPopulation { static void prepare(Document document) {} }
class PersonalCompanions { static boolean personal(PhantomTemplate t) { return (t != null) && !t.isHunter() && !t.isReaper(); } }
class PersonalCompanionClans { static String access(Player owner, PhantomTemplate t) { return PersonalCompanionPool.permission(owner, t, null); } }
class PhantomCompanionManager {
    static PhantomCompanionManager getInstance() { return new PhantomCompanionManager(); }
    boolean isPartiedWith(Player owner, PhantomTemplate t) { return Eligible.busy.contains(t); }
    boolean hasHumanOwnerOtherThan(Player owner, PhantomTemplate t) { return false; }
}
class ConfigReader { ConfigReader(String path) {} String getString(String key, String value) { return value; } }
class PhantomData {
    static final PhantomData INSTANCE = new PhantomData();
    final Map<String, PhantomTemplate> templates = new LinkedHashMap<>();
    static PhantomData getInstance() { return INSTANCE; }
    PhantomData() { load(); }
    void load() {
        templates.clear();
        try {
            String xml = "<list><phantom name='Vesna' profile='healer' kind='companion'/><phantom name='Mityai' profile='buffer' kind='companion'/>"
                + "<phantom name='Bulat' profile='gladiator' kind='companion'/><phantom name='Pawn' kind='hunter'/>"
                + "<phantom name='Zarya' kind='companion' aliases='заря'/><phantom name='Paladin' profile='tank.human' professionRace='human' kind='companion'/></list>";
            Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            PersonalCompanionNames.prepare(document);
            NodeList nodes = document.getElementsByTagName("phantom");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element e = (Element) nodes.item(i);
                registerPersonal(new PhantomTemplate(e.getAttribute("name"), PhantomTemplate.Role.HEALER, false, (byte) 0, (byte) 0, (byte) 0, new int[] {1}, new Location(), List.of(), e.getAttribute("aliases"), e.getAttribute("kind"), 1));
            }
        } catch (Exception e) { throw new IllegalStateException(e); }
        PersonalCompanionPool.restore(this);
    }
    void registerPersonal(PhantomTemplate t) { templates.put(t.getName().toLowerCase(Locale.ROOT), t); }
    PhantomTemplate getTemplate(String name) { return templates.get(name.toLowerCase(Locale.ROOT)); }
    List<PhantomTemplate> getCompanions() { return templates.values().stream().filter(PersonalCompanions::personal).toList(); }
}
"""


if __name__ == "__main__":
    unittest.main()
