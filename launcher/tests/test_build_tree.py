# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Раскладка исходников перед сборкой (builder.lay_tree): итог всегда тот же, что у чистой сборки, пишется только
отличающееся, правка человека не теряется, обрыв и старый сервер без записи не проходят за готовое дерево.
Дерево выдуманное, без сети, Ant и настоящих серверов."""
import difflib
import http.client
import json
import unittest
import urllib.error
import zipfile
from pathlib import Path
from unittest.mock import MagicMock, patch

from l2hub import builder, patching, paths
from tests.test_audit_build import TempHome

CID, BUILD, COMMIT = "h5", "Mobius_X", "abc1234567"
P = {"id": CID}
TWICE = "java/Shortcut.java"
INI = "dist/game/config/Own.ini"
PAGE = "dist/game/data/html/page.htm"
CORE, OWN = "java/phantom/Core.java", "java/phantom/Compat.java"
BLOCK = b"{\r\n  load();\r\n}\r\n"
CLEAN = {
    "build.xml": b"<project />\n",
    TWICE: b"class A\r\n" + BLOCK + b"pad\r\n" * 10 + BLOCK + b"last line without end",
    INI: b"A = 1\nB = 1\r\nC = 1\n",  # переводы строк вперемешку, как у Mobius
    PAGE: b"<html>one</html>\r\n",
    "java/Foreign.java": b"class Foreign\r\n",
}


def diff(rel: str, old: bytes | None, new: bytes | None) -> bytes:
    """Патч одного файла байт в байт."""
    a, b = ((x or b"").decode("latin-1").splitlines(keepends=True) for x in (old, new))
    a, b = ([ln if ln.endswith("\n") else ln + "\n\\ No newline at end of file\n" for ln in x] for x in (a, b))
    head = [f"--- a/{rel}\n" if old is not None else "--- /dev/null\n", f"+++ b/{rel}\n" if new is not None else "+++ /dev/null\n"]
    return "".join(head + list(difflib.unified_diff(a, b))[2:]).encode("latin-1")


class LayTreeCheck(TempHome):
    def setUp(self):
        super().setUp()
        for name, value in (("HOME", self.tmp), ("PATCHES", self.tmp / "patches")):
            self.use(paths, name, value)
        self.use(builder, "pins", lambda: {"repo": "http://127.0.0.1:9", "chronicles": {CID: {"build": BUILD, "commit": COMMIT, "date": "2026-01-01"}}})
        self.archive = self.source_zip(COMMIT, CLEAN)
        self.base = paths.SERVERS / CID
        self.src = self.base / BUILD
        self.log: list[str] = []
        self.written: list[str] = []
        self.resets = 0
        put, reset = builder._put, builder.reset_sources

        def counted_put(path, data):
            if path.is_relative_to(self.src):
                self.written.append(path.relative_to(self.src).as_posix())
            put(path, data)

        def counted_reset(*a, **kw):
            self.resets += 1
            reset(*a, **kw)
        self.real_put = put
        self.use(builder, "_put", counted_put)
        self.use(builder, "reset_sources", counted_reset)
        self.module({CORE: b"core 1\n", OWN: b"common\n"}, {OWN: b"h5 only\n"})
        self.v1 = {"0001-ini.patch": diff(INI, CLEAN[INI], b"A = 2\nB = 1\r\nC = 1\n"),
                   "0002-page.patch": diff(PAGE, CLEAN[PAGE], b"<html>two</html>\r\n"),
                   "0003-new.patch": diff("java/New.java", None, b"class New\n")}
        self.stack(self.v1)

    def use(self, target, name, value):
        p = patch.object(target, name, value)
        p.start()
        self.addCleanup(p.stop)

    def source_zip(self, commit: str, files: dict[str, bytes]) -> Path:
        archive = self.tmp / "downloads" / f"{BUILD}_{commit[:8]}.zip"
        archive.parent.mkdir(exist_ok=True)
        with zipfile.ZipFile(archive, "w") as z:
            for rel, data in files.items():
                z.writestr(f"L2J-{commit}/{BUILD}/{rel}", data)
            z.comment = commit.encode()
        return archive

    def files(self, root: Path, files: dict[str, bytes]) -> None:
        """Содержимое папки — ровно эти файлы."""
        if root.is_dir():
            builder.shutil.rmtree(root)
        for rel, data in files.items():
            (root / rel).parent.mkdir(parents=True, exist_ok=True)
            (root / rel).write_bytes(data)

    def module(self, core: dict[str, bytes], own: dict[str, bytes], glue: bytes | None = None) -> None:
        self.files(paths.PHANTOMS / "core", core)
        self.files(paths.PHANTOMS / CID, {**own, **({"glue.patch": glue} if glue else {})})

    def stack(self, patches: dict[str, bytes]) -> None:
        self.files(paths.PATCHES / CID, patches)

    def lay(self, done: bool = True) -> None:
        """Раскладка, как её зовёт server_build; done — Ant прошёл, сборка записана."""
        self.log.clear()
        self.written.clear()
        self.resets = 0
        patches = builder.chronicle_patches(CID)
        builder.lay_tree(P, self.src, self.base, patches, self.log.append)
        if done:
            builder.record_patches(self.base, patches)

    def fetch(self) -> None:
        builder.fetch_sources(CID, self.log.append)

    def tree(self, root: Path | None = None) -> dict[str, bytes]:
        root = root or self.src
        return {f.relative_to(root).as_posix(): f.read_bytes() for f in root.rglob("*") if f.is_file()}

    def reference(self) -> dict[str, bytes]:
        """Чистая сборка независимо от lay_tree: архив, модуль поверх, патчи по одному на диск."""
        root = self.tmp / "reference"
        self.files(root, CLEAN)
        for top in (paths.PHANTOMS / "core", paths.PHANTOMS / CID):
            for f in top.rglob("*"):
                if f.is_file() and f.name != "glue.patch":
                    (root / f.relative_to(top)).parent.mkdir(parents=True, exist_ok=True)
                    (root / f.relative_to(top)).write_bytes(f.read_bytes())
        for f in builder.chronicle_patches(CID):
            patching.apply_patch(root, f)
        return self.tree(root)

    def same(self, note: str = "") -> None:
        self.assertEqual(self.tree(), self.reference(), note)

    def kept(self) -> dict[str, bytes]:
        """Копии правок человека: путь в дереве → содержимое."""
        root = self.base / ".module_overwritten"
        return {f.relative_to(root).as_posix().split("/", 1)[1]: f.read_bytes() for f in root.rglob("*") if f.is_file()} if root.is_dir() else {}

    def record(self) -> dict:
        return json.loads((self.base / builder.TREE_RECORD).read_text(encoding="utf-8"))

    # ---------- Чистая, повторная и обновлённая ----------

    def test_fresh_then_nothing_to_do(self):
        self.fetch()
        self.lay()
        self.same()
        self.assertEqual((self.tree()[OWN], self.resets), (b"h5 only\n", 0))
        manifest = json.loads((self.base / ".module_manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest, {CORE: builder._digest(b"core 1\n"), OWN: builder._digest(b"h5 only\n")})
        self.lay()
        self.same()
        self.assertEqual((self.written, self.resets, self.kept()), ([], 0, {}))
        self.archive.unlink()  # повтор без изменений проходит и без архива, но сверить остальное дерево не с чем
        with patch("urllib.request.urlopen", side_effect=urllib.error.URLError("нет сети")):
            self.lay()
        self.same()
        self.assertEqual(self.written, [])
        self.assertTrue([x for x in self.log if "не сверены с архивом" in x])

    def test_added_changed_and_removed_patches(self):
        self.fetch()
        self.lay()
        added = {**self.v1, "0004-ini.patch": diff(INI, b"A = 2\nB = 1\r\nC = 1\n", b"A = 2\nB = 5\r\nC = 1\n")}
        changed = {**self.v1, "0001-ini.patch": diff(INI, CLEAN[INI], b"A = 3\nB = 1\r\nC = 1\n")}
        removed = {"0001-ini.patch": self.v1["0001-ini.patch"]}  # 0002 правил файл Mobius, 0003 создал свой
        deletes = {**removed, "0002-gone.patch": diff(PAGE, CLEAN[PAGE], None)}
        for name, patches, touched in (("добавлен", added, {INI}), ("изменён", changed, {INI}),
                                       ("сняты", removed, {INI, PAGE, "java/New.java"}), ("удаляет файл", deletes, {PAGE}),
                                       ("всё снято", {}, {INI, PAGE}), ("вернулись", self.v1, {INI, PAGE, "java/New.java"})):
            self.stack(patches)
            self.lay()
            self.same(name)
            self.assertEqual((set(self.written), len(self.written), self.resets), (touched, len(touched), 0), name)
        self.assertEqual(self.kept(), {})

    def test_module_changes_and_patches_over_module(self):
        """Патч, правящий файл модуля (0512 Эпилога), — не правка человека; убранный из модуля файл уходит и из дерева."""
        glue = diff(CORE, b"core 1\n", b"core 1 patched\n")
        self.module({CORE: b"core 1\n", OWN: b"common\n", "java/phantom/Gone.java": b"gone\n"}, {OWN: b"h5 only\n"}, glue)
        self.fetch()
        self.lay()
        self.same()
        self.lay()
        self.assertEqual((self.written, self.kept()), ([], {}))
        self.module({CORE: b"core 1\n", OWN: b"common 2\n"}, {}, glue)
        self.lay()
        self.same()
        self.assertEqual((sorted(self.written), self.resets, self.kept()), ([OWN, "java/phantom/Gone.java"], 0, {}))
        self.assertFalse([x for x in self.log if "ВНИМАНИЕ" in x])

    def test_patch_with_two_similar_places(self):
        """Как 0402 High Five: после наложения кусок подходит к двум местам, а номер строки в нём указывает на чужое."""
        more = b"{\r\n  load();\r\n  extra();\r\n}\r\n"
        first = CLEAN[TWICE].replace(b"class A\r\n" + BLOCK, b"class A\r\n" + more)
        second = b"--- a/" + TWICE.encode() + b"\n+++ b/" + TWICE.encode() + b"\n@@ -2,3 +2,4 @@\n {\r\n   load();\r\n+  extra();\r\n }\r\n"
        patches = {"0001-first.patch": diff(TWICE, CLEAN[TWICE], first), "0002-second.patch": second}
        self.stack(patches)
        self.fetch()
        self.lay()
        self.same()
        self.assertEqual(self.tree()[TWICE].count(b"extra()"), 2)
        with self.assertRaises(patching.PatchError):  # назад эта стопка не снимается — потому и считаем вперёд
            for name in reversed(patches):
                patching.apply_patch(self.src, paths.PATCHES / CID / name, reverse=True)
        self.fetch_again()
        self.lay()
        self.stack({**patches, "0003-ini.patch": self.v1["0001-ini.patch"]})
        self.lay()
        self.same()
        self.assertEqual((self.written, self.resets), ([INI], 0))

    def fetch_again(self) -> None:
        self.src.rename(self.tmp / "old_tree")
        self.fetch()

    # ---------- Правка человека ----------

    def test_hand_edits_are_kept_as_copies(self):
        self.fetch()
        self.lay()
        edits = {INI: b"A = 77\n", CORE: b"core by hand\n", PAGE: b"<html>mine</html>"}
        for rel, data in edits.items():
            (self.src / rel).write_bytes(data)
        self.stack({k: v for k, v in self.v1.items() if k != "0002-page.patch"})  # патч на PAGE ещё и снят
        self.lay()
        self.assertEqual(self.kept(), edits)
        self.same()
        self.assertEqual(sorted("phantoms" in x for x in self.log if x.startswith("ВНИМАНИЕ")), [False, False, True])
        self.lay()
        self.assertEqual((self.written, self.kept()), ([], edits))

    def test_file_in_the_way_of_a_new_patch_is_kept(self):
        self.stack({})
        self.fetch()
        self.lay()
        (self.src / "java/New.java").write_bytes(b"class ByHand\n")
        self.stack(self.v1)
        self.lay()
        self.same()
        self.assertEqual(self.kept(), {"java/New.java": b"class ByHand\n"})

    # ---------- Обрыв ----------

    def test_break_between_file_writes(self):
        v2 = {"0001-ini.patch": diff(INI, CLEAN[INI], b"A = 3\nB = 1\r\nC = 1\n"), "0005-new.patch": diff("java/Other.java", None, b"class Other\n")}
        steps = 4  # INI, PAGE, New.java, Other.java
        for torn in (False, True):
            for stop in range(steps):
                for then in (v2, self.v1):
                    with self.subTest(torn=torn, stop=stop, back=then is self.v1):
                        if self.base.exists():
                            builder.shutil.rmtree(self.base)
                        self.stack(self.v1)
                        self.fetch()
                        self.lay()
                        self.stack(v2)
                        n = {"i": 0}

                        def broken(path, data):
                            rel = path.relative_to(self.src).as_posix()
                            on_disk = self.record()  # запись легла раньше первого файла и знает про этот
                            self.assertEqual((on_disk["stack"], rel in on_disk["files"]), ("", True))
                            if n["i"] == stop:
                                if torn and data:
                                    self.real_put(path, data[: len(data) // 2])
                                raise KeyboardInterrupt
                            n["i"] += 1
                            self.real_put(path, data)
                        with patch.object(builder, "_put", broken), self.assertRaises(KeyboardInterrupt):
                            self.lay()
                        self.stack(then)
                        self.lay()
                        self.same()
                        self.assertEqual(self.resets, 0)
                        self.assertFalse([x for x in self.log if "правили" in x], "наш обрывок — не правка человека")
                        if not torn:
                            self.assertEqual(self.kept(), {})

    def test_break_before_ant_finished(self):
        """Дерево разложено, Ant упал: списка патчей этой сборки нет, но что в дереве наше — известно."""
        self.fetch()
        self.lay(done=False)
        self.lay(done=False)
        self.assertEqual((self.written, self.resets), ([], 0))
        self.stack({})
        self.lay()
        self.same()
        self.assertEqual(self.resets, 0)

    def test_lost_bytes_after_finished_build(self):
        """Свет выключили сразу после сборки: файл на месте, а содержимое не доехало — в том числе у возвращённого к чистому."""
        self.fetch()
        self.lay()
        self.stack({k: v for k, v in self.v1.items() if k != "0002-page.patch"})
        self.lay()
        for rel in (INI, PAGE):
            (self.src / rel).write_bytes(b"\0" * 10)
        self.lay()
        self.same()
        self.assertEqual([x.split(":")[0] for x in self.log if INI in x or PAGE in x], ["Прошлая сборка оборвалась"] * 2)

    def test_break_inside_reset(self):
        """Сброс зовут и напрямую, при годной записи: после обрыва она уже не годится."""
        self.fetch()
        self.lay()

        def broken(_path, _data):
            raise KeyboardInterrupt
        with patch.object(builder, "_put", broken), self.assertRaises(KeyboardInterrupt):
            builder.reset_sources(P, self.src, self.base, self.log.append)
        self.assertFalse((self.base / builder.TREE_RECORD).exists())
        self.lay()
        self.same()
        self.assertEqual(self.resets, 1)

    # ---------- Файлы, которых сборка не касается ----------

    def test_foreign_file_lost_or_of_other_size(self):
        """Антивирус унёс файл, диск обрезал другой: чинятся только они."""
        self.fetch()
        self.lay()
        self.assertTrue(self.record()["checked"])
        (self.src / "java/Foreign.java").write_bytes(b"class Mine\r\n")
        (self.src / "build.xml").unlink()
        self.lay()
        self.same()
        self.assertEqual((sorted(self.written), self.resets, self.kept()), (["build.xml", "java/Foreign.java"], 0, {"java/Foreign.java": b"class Mine\r\n"}))
        self.assertEqual([x.split(":")[0] for x in self.log if "исходников" in x and "архив" in x],
                         ["Пропавшие файлы исходников взяты из архива", "Файлы исходников не как в архиве (испорчены или правлены)"])
        self.lay()
        self.assertEqual(self.written, [])

    def test_whole_tree_is_read_after_fetch_and_after_failed_build(self):
        """Нули той же длины размером не выдать. Запись после распаковки и после упавшего Ant дереву не верит."""
        zeros = b"\0" * len(CLEAN["java/Foreign.java"])
        self.fetch()
        self.assertFalse(self.record()["checked"])
        (self.src / "java/Foreign.java").write_bytes(zeros)
        self.lay(done=False)
        self.same("после распаковки")
        self.lay()
        # Дальше через server_build: Ant падает на испорченном файле.
        (self.src / PAGE).with_name("other.htm").write_bytes(b"stray")
        (self.src / "java/Foreign.java").unlink()
        self.lay()  # пропавший вернулся и теперь под присмотром записи — портим тот, за которым она не следит
        (self.src / "build.xml").write_bytes(b"\0" * len(CLEAN["build.xml"]))
        with patch.object(builder, "ant", side_effect=RuntimeError("Сборка упала")), self.assertRaisesRegex(RuntimeError, "упала"):
            builder.server_build(P, self.log.append)
        self.assertNotEqual(self.tree()["build.xml"], CLEAN["build.xml"])
        self.lay()
        self.same("после упавшего Ant")
        self.assertEqual((sorted(self.written), self.resets), (["build.xml", "dist/game/data/html/other.htm"], 0))

    # ---------- Регистр букв ----------

    def test_case_only_rename_in_module(self):
        self.fetch()
        self.lay()
        for name in ("java/phantom/CORE.java", "java/Phantom/core.java"):
            own = name.rsplit("/", 1)[0] + "/Compat.java"  # папка у файлов общая: переименована — значит, у всех
            self.module({name: b"core 1\n", own: b"common\n"}, {own: b"h5 only\n"})
            for _ in range(3):
                self.lay()
                self.assertEqual({k: v for k, v in self.tree().items() if k.lower() == name.lower()}, {name: b"core 1\n"})
                self.assertEqual((self.written, self.kept()), ([], {}))
        self.assertEqual([k for k in self.record()["files"] if k.lower() == name.lower()], [name])

    def test_module_override_in_other_case(self):
        self.module({CORE: b"core 1\n"}, {CORE.upper().replace("JAVA/PHANTOM", "java/phantom"): b"own\n"})
        self.fetch()
        for _ in range(3):
            self.lay()
            self.assertEqual([v for k, v in self.tree().items() if k.lower() == CORE.lower()], [b"own\n"])
            self.assertEqual(len(json.loads((self.base / builder.MODULE_MANIFEST).read_text(encoding="utf-8"))), 1)

    # ---------- Архив исходников ----------

    def answer(self, body: bytes, length: int | None = None, tail: BaseException | None = None):
        """Ответ сервера: тело, затем конец или обрыв."""
        parts = [body]

        def read(_n):
            if parts:
                return parts.pop()
            if tail:
                raise tail
            return b""
        r = MagicMock(read=read, headers={} if length is None else {"Content-Length": str(length)})
        r.__enter__.return_value = r
        return r

    def test_bad_archive_is_set_aside_and_downloaded_once(self):
        good = self.archive.read_bytes()
        middle = bytearray(good)
        middle[good.index(b"class Foreign")] ^= 1  # оглавление цело, а файл внутри не читается
        self.fetch()
        self.lay()
        for name, bad, resettle in (("нули", b"\0" * len(good), False), ("недокачан", good[:-40], False),
                                    ("чужой коммит", good.replace(COMMIT.encode(), b"f" * len(COMMIT)), False), ("битый внутри", bytes(middle), True)):
            with self.subTest(name):
                self.archive.write_bytes(bad)
                if resettle:  # чтобы файл из архива понадобился
                    (self.src / "java/Foreign.java").unlink()
                with patch("urllib.request.urlopen", return_value=self.answer(good)) as net:
                    self.lay()
                self.same()
                self.assertEqual((net.call_count, self.archive.read_bytes()), (1, good))
                self.assertEqual(self.archive.with_suffix(".bad").read_bytes(), bad)
                self.assertTrue([x for x in self.log if "отложен как" in x])

    def test_broken_download_never_becomes_the_archive(self):
        good = self.archive.read_bytes()
        self.archive.unlink()
        for name, reply in (("обрыв", self.answer(good[:50], tail=http.client.IncompleteRead(b"x"))), ("обрубок", self.answer(good[:50], len(good))),
                            ("не архив", self.answer(b"<html>GitLab is down</html>")), ("сеть пропала", self.answer(good[:50], tail=ConnectionResetError("сброс")))):
            with self.subTest(name), patch("urllib.request.urlopen", return_value=reply):
                with self.assertRaisesRegex(RuntimeError, "не скачались.*" + self.archive.name):
                    self.fetch()
                self.assertFalse(self.archive.exists())
                self.assertFalse(self.src.exists())
        with patch("urllib.request.urlopen", return_value=self.answer(good)):
            self.fetch()
        self.assertEqual(self.tree(), CLEAN)

    # ---------- Другой закреплённый коммит ----------

    def fake_ant(self, src: Path, _log: Path) -> None:
        final = self.base / "build" / f"{BUILD}.zip"
        final.parent.mkdir(exist_ok=True)
        with zipfile.ZipFile(final, "w") as z:
            for f in sorted((src / "dist").rglob("*")):
                if f.is_file():
                    z.write(f, f.relative_to(src / "dist").as_posix())
            z.writestr("libs/GameServer.jar", b"jar")

    def test_server_data_follow_a_new_commit(self):
        data = "game/data/scripts/"
        old = {**CLEAN, **{f"dist/{data}{n}.java": b"old api" for n in ("Up", "Edited", "Gone", "GoneEdited", "Case")},
               "dist/game/data/same.xml": b"same", "dist/db_installer/sql/game/a.sql": b"old sql"}
        new = {**old, **{f"dist/{data}{n}.java": b"new api" for n in ("Up", "Edited", "Fresh")}, "dist/db_installer/sql/game/a.sql": b"new sql",
               f"dist/{data}CASE.java": b"old api", "java/CASE.java": b"class CASE"}
        for n in ("Gone", "GoneEdited", "Case"):
            del new[f"dist/{data}{n}.java"]
        old["java/Case.java"] = b"class Case"
        second = "def4567890"
        srv = self.base / "server"
        self.source_zip(COMMIT, old)
        self.source_zip(second, new)
        with patch.object(builder, "ant", self.fake_ant), patch.object(builder, "deploy_configs"):
            build = lambda: (self.log.clear(), builder.server_build(P, self.log.append))  # noqa: E731
            self.fetch()
            build()
            build()
            for n in ("Edited", "GoneEdited"):
                (srv / f"{data}{n}.java").write_bytes(b"by hand")
            (srv / "game/data/same.xml").write_bytes(b"mine")
            self.use(builder, "pins", lambda: {"repo": "http://127.0.0.1:9", "chronicles": {CID: {"build": BUILD, "commit": second, "date": "2026-02-02"}}})
            with patch.object(builder, "deploy_data_files", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
                build()  # свет погас между Ant и выкладкой: архив уже новый, сервер ещё старый
            want = {f"{data}Up.java": b"new api", f"{data}Edited.java": b"by hand", f"{data}GoneEdited.java": b"by hand", f"{data}Fresh.java": b"new api",
                    f"{data}CASE.java": b"old api", "game/data/same.xml": b"mine", "db_installer/sql/game/a.sql": b"new sql"}
            for n in range(3):
                build()
                got = self.tree(srv)
                self.assertEqual({k: v for k, v in got.items() if k.startswith(data) or k in want}, want, n)
                self.assertEqual({k: v for k, v in self.tree().items() if k.lower() == "java/case.java"}, {"java/CASE.java": b"class CASE"}, n)
                self.assertEqual([x for x in self.log if "ВНИМАНИЕ" in x], [])
                if n:
                    self.assertEqual([x for x in self.log if data in x or ".sql" in x], [], "повтору сказать нечего")
        self.assertEqual((self.base / ".data_new" / f"{data}Edited.java").read_bytes(), b"new api")
        kept = {f.name: f.read_bytes() for f in (paths.BACKUPS / "data").rglob("*") if f.is_file()}
        self.assertEqual(kept, {"Up.java": b"old api", "Gone.java": b"old api", "a.sql": b"old sql"})
        self.assertFalse((self.base / builder.DEPLOYED).exists())

    def test_first_patch_of_an_old_file_survives_a_crash(self):
        """Обновление впервые правит старый файл датапака, свет погас между Ant и выкладкой (проверка 2026-12-26): повтор обязан его обновить,
        а правленый руками — оставить и сказать об этом. Раньше файл молча оставался старым навсегда."""
        data = "game/data/scripts/"
        self.source_zip(COMMIT, {**CLEAN, **{f"dist/{data}{n}.java": b"mobius" for n in ("Board", "Quest")}})
        srv = self.base / "server"
        with patch.object(builder, "ant", self.fake_ant), patch.object(builder, "deploy_configs"):
            self.fetch()
            builder.server_build(P, self.log.append)
            builder.server_build(P, self.log.append)
            (srv / f"{data}Quest.java").write_bytes(b"by hand")
            self.module({f"dist/{data}{n}.java": b"patched" for n in ("Board", "Quest")}, {OWN: b"h5 only\n"})
            with patch.object(builder, "deploy_data_files", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
                builder.server_build(P, self.log.append)
            for n in range(2):
                self.log.clear()
                builder.server_build(P, self.log.append)
                self.assertEqual([(srv / f"{data}{f}.java").read_bytes() for f in ("Board", "Quest")], [b"patched", b"by hand"], n)
        self.assertEqual((self.base / ".data_new" / f"{data}Quest.java").read_bytes(), b"patched")

    def test_case_only_rename_of_module_data_in_server(self):
        page = "dist/game/data/own/Shop.xml"
        with patch.object(builder, "ant", self.fake_ant), patch.object(builder, "deploy_configs"):
            self.module({page: b"<shop/>"}, {OWN: b"h5 only\n"})
            self.fetch()
            builder.server_build(P, self.log.append)
            builder.server_build(P, self.log.append)
            self.module({page.replace("Shop", "SHOP"): b"<shop/>"}, {OWN: b"h5 only\n"})
            for _ in range(3):
                builder.server_build(P, self.log.append)
                self.assertEqual([k for k in self.tree(self.base / "server") if "own/" in k], ["game/data/own/SHOP.xml"])

    # ---------- Записи нет или ей нельзя верить ----------

    def test_old_server_without_record(self):
        self.fetch()
        self.lay()
        (self.base / builder.TREE_RECORD).unlink()
        for name in ("java/Foreign.java", "java/Stray.java"):
            (self.src / name).write_bytes(b"by hand\n")
        self.stack({"0001-ini.patch": self.v1["0001-ini.patch"]})
        self.lay()
        self.same()
        self.assertEqual(self.resets, 1)
        self.assertEqual({k: v for k, v in self.kept().items() if v == b"by hand\n"}, {"java/Foreign.java": b"by hand\n", "java/Stray.java": b"by hand\n"})
        self.lay()
        self.assertEqual((self.written, self.resets), ([], 0))
        (self.src / "java/Foreign.java").write_bytes(b"\0" * 5)  # сброс вернул файл к чистому, а байты не доехали
        self.lay()
        self.same()
        self.assertEqual((self.written, self.resets), (["java/Foreign.java"], 0))

    def test_record_is_not_trusted_after_somebody_else(self):
        """Дерево собрал server_build.ps1 или прежняя версия программы: их списки другие, нашу запись они не ведут."""
        def ps1():
            f = self.base / builder.PATCH_MANIFEST
            f.write_text(json.dumps({"0009-theirs.patch": "00"}, indent=2), encoding="utf-8-sig")
            (self.src / "java/Theirs.java").write_bytes(b"left by their patch\n")

        def old_commit():
            f = self.base / builder.TREE_RECORD
            f.write_text(json.dumps({**self.record(), "commit": "0" * 40}), encoding="utf-8")

        def broken():
            (self.base / builder.TREE_RECORD).write_text('{"commit": "abc', encoding="utf-8")

        def not_ours():
            (self.base / builder.TREE_RECORD).write_text("[]", encoding="utf-8")
        for spoil in (ps1, old_commit, broken, not_ours):
            with self.subTest(spoil.__name__):
                if self.base.exists():
                    builder.shutil.rmtree(self.base)
                self.fetch()
                self.lay()
                spoil()
                self.lay()
                self.same()
                self.assertEqual(self.resets, 1)

    def test_no_archive_and_no_network(self):
        self.fetch()
        self.lay()
        before = self.tree()
        self.archive.unlink()
        self.stack({})
        with patch("urllib.request.urlopen", side_effect=urllib.error.URLError("нет сети")), \
                self.assertRaisesRegex(RuntimeError, "не скачались.*нет сети.*" + self.archive.name):
            self.lay()
        self.assertEqual(self.tree(), before)

    def test_patch_that_does_not_apply_touches_nothing(self):
        self.fetch()
        self.lay()
        before = self.tree()
        self.stack({**self.v1, "0004-bad.patch": diff(INI, b"Z = 1\n", b"Z = 2\n")})
        with self.assertRaisesRegex(RuntimeError, "0004-bad.patch.*Own.ini"):
            self.lay()
        self.assertEqual(self.tree(), before)
        self.stack(self.v1)
        self.lay()
        self.assertEqual((self.written, self.resets), ([], 0))

    def test_chronicle_without_module_and_patches(self):
        """Хроника вне плана — Mobius как есть: раскладывать нечего, коммит и архив не нужны."""
        self.src.mkdir(parents=True)
        self.assertEqual(builder.lay_tree({"id": "other"}, self.src, paths.SERVERS / "other", [], self.log.append), [])


if __name__ == "__main__":
    unittest.main()
