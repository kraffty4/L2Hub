# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27, окно и ядро лаунчера: вайп не того мира, предпросмотр в очереди задач, отчёт без адресов и реплик, зависшая база,
удалённый мир на экране, настройки прежнего мира, смена набора имён."""
import os
import re
import shutil
import subprocess
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import api, health, paths, population, report
from tests.test_audit_window import bare_api, wait

APP = (paths.UI / "app.js").read_text(encoding="utf-8")
NODE = shutil.which("node")


def taken(*heads, src=APP):
    """Функции окна целиком: от заголовка до закрывающей скобки в начале строки."""
    out = []
    for head in heads:
        start = src.index(head)
        out.append(src[start:re.compile(r"^\}\)?;?$", re.M).search(src, start).end()])
    return "\n".join(out)


def run(code):
    done = subprocess.run([NODE, "-"], input=code, capture_output=True, timeout=30, encoding="utf-8")
    if done.returncode:
        raise AssertionError(done.stderr[-3000:])


STUB = r"""
const assert = require('node:assert/strict');
globalThis.window = globalThis;
const nodes = {}, log = [];
const $ = (id) => (nodes[id] ||= { id, hidden: false, checked: true, dataset: {}, style: {}, classList: { add() {} }, querySelector: () => ({}) });
const store = () => {}, closeMenu = () => {}, renderList = () => log.push('list'), renderDock = () => log.push('dock'), toast = (t) => log.push(t), esc = String;
let ICON = {}, playMode = '', last = { components: null, job: null }, edits = {}, ctab = 'over', profiles = {}, catalog = [];
const byId = (id) => catalog.find((c) => c.id === id), nameOf = (id) => id, busy = () => false;
const later = () => { let done; const p = new Promise((r) => (done = r)); return [p, done]; };
const askModal = async () => { log.push('modal'); return true; };
const call = (p) => p;
"""


@unittest.skipUnless(NODE, "Для проверки окна нужен Node.js")
class WindowTest(unittest.TestCase):
    def test_wipe_hits_the_world_from_the_dialog(self):
        run(STUB + "let selected = 'a';\n" + taken("async function askWipe()") + r"""
(async () => {
  const pre = { ok: true, before: {}, people: [], schema: [] }, wiped = [];
  let [answer, done] = later();
  globalThis.api = { wipe_preview: (id) => (log.push('pre ' + id), answer), wipe_world: async (...a) => { wiped.push(a); } };
  let going = askWipe();
  selected = 'b';               // пока считалось, щёлкнули другой мир
  done(pre); await going;
  assert.deepEqual(wiped, []);
  assert.ok(!log.includes('modal'), 'чужое окно подтверждения не выходит');
  assert.equal($('wipeWorld').disabled, false);
  selected = 'a'; [answer, done] = later();
  going = askWipe(); done(pre); await going;
  assert.deepEqual(wiped, [['a', 'a']]);
})();
""")

    def test_removed_world_leaves_the_screen(self):
        run(STUB + "let selected = 'mine', shown = [], ui = 0;\nconst ICON2 = 0, renderMain = () => ui++, geoPage = {};\n"
            "async function select(id) { shown.push(id); selected = id; }\n"
            + taken("async function afterRemove(id)", "function renderPlay()", "function renderHealth()", "$('play').onclick = () => {") + r"""
(async () => {
  const base = { id: 'h5', installed: true }, world = { id: 'mine', base: 'h5', installed: true };
  catalog = [base, world];
  edits = { x: '1' };
  globalThis.api = { catalog: async () => [base] };
  await afterRemove('mine');
  assert.deepEqual(shown, ['h5']);
  assert.deepEqual(edits, {}, 'правки удалённого мира спрашивать незачем');
  // Хроника из chronicles.json остаётся строкой «не установлена» — страница та же.
  globalThis.api = { catalog: async () => [{ id: 'h5', installed: false }] };
  await afterRemove('h5');
  assert.deepEqual(shown, ['h5']); assert.equal(ui, 1);
  // Пока каталог перечитывается, опрос и кнопка не падают и без строки.
  selected = 'gone';
  renderPlay(); renderHealth(); $('play').onclick();
  assert.equal(log.at(-1), 'dock');
})();
""")

    def test_settings_of_the_previous_world_are_closed(self):
        run(STUB + r"""
let selected = 'a', FILES = [], KEYS = {}, curFile = '';
const renderMain = () => {}, poll = async () => {}, showCtab = () => {};
const renderFiles = () => {}, renderKeys = () => {}, renderNet = () => {}, updatePending = () => {};
const answers = {}, drawn = [];
globalThis.api = { settings_schema: (id) => { const [p, done] = later(); answers[id] = () => done({ game: [{ file: id + '.ini', sections: [] }], login: [] }); return p; } };
let paint;
const renderBasic = () => { const id = selected; paint = () => { if (id === selected) { drawn.push(id); window.settingsDrawn(id); } }; };
""" + taken("async function select(id)", "async function loadSchema()") + "\n" + APP[APP.index("let schemaFor = null"):APP.index("function setVal(k, v)")] + r"""
(async () => {
  const view = $('viewSettings');
  let going = loadSchema(); answers.a(); await going; paint();
  assert.equal(!!view.inert, false);
  await select('b');
  assert.equal(view.inert, true, 'страница ещё от A, выбран уже B');
  going = loadSchema();
  window.settingsDrawn('b');
  assert.equal(view.inert, true, 'ключи ещё от A');
  answers.b(); await going;
  assert.equal(view.inert, true, 'страница ещё не перерисована');
  paint();
  assert.equal(view.inert, false);
  // Опоздавший ответ прежнего мира ключи нового не подменяет.
  going = loadSchema(); await select('c'); const next = loadSchema(); answers.c(); await next; answers.b(); await going;
  assert.equal(FILES[0].file, 'c.ini');
  paint(); assert.equal(view.inert, false);
  await select('c'); assert.equal(view.inert, false, 'тот же мир — закрывать нечего');
})();
""")

    def test_settings_page_reports_that_it_is_drawn(self):
        src = (paths.UI / "settings.js").read_text(encoding="utf-8")
        body = src[src.index("window.renderBasic = async"):]
        self.assertLess(body.index("id !== selected"), body.index("settingsDrawn"))
        self.assertLess(body.index("    draw();"), body.rindex("settingsDrawn"))


class WipePreviewTest(unittest.TestCase):
    def test_start_waits_for_the_preview(self):
        a, going, gate = bare_api(), threading.Event(), threading.Event()

        def preview(p):
            going.set()
            gate.wait(5)
            return {"blocker": "", "people": []}

        got = []
        with patch.object(api.catalog, "profile", return_value={"id": "ct26_highfive"}), patch.object(api.Api, "running", return_value=None), \
                patch.object(api.wipe, "preview", side_effect=preview):
            t = threading.Thread(target=lambda: got.append(a.wipe_preview("ct26_highfive")))
            t.start()
            self.assertTrue(going.wait(5))
            self.assertFalse(a._start_job("ct26_highfive", "stopdb", [("шаг", lambda: None)])["ok"])
            gate.set()
            t.join(5)
        self.assertEqual(got, [{"ok": True, "blocker": "", "people": []}])
        self.assertIsNone(wait(a).error)

    def test_error_comes_back_once(self):
        a = bare_api()
        with patch.object(api.catalog, "profile", return_value={"id": "x"}), patch.object(api.Api, "running", return_value=None), \
                patch.object(api.wipe, "preview", side_effect=RuntimeError("SQL не лёг")):
            self.assertEqual(a.wipe_preview("x"), {"ok": False, "error": "SQL не лёг"})
        self.assertIsNone(wait(a).error)  # иначе окно покажет ту же ошибку ещё и итогом задачи


class OnlineTimeoutTest(unittest.TestCase):
    def test_stuck_database_is_not_a_crash(self):
        p = {"id": "audit_win_stuck"}
        with patch.object(health.servers, "not_phantom_sql", return_value="1"), \
                patch.object(health.servers, "db_query", side_effect=subprocess.TimeoutExpired("mariadb", 10)) as query:
            self.assertIsNone(health._online(p))
            self.assertIsNone(health._online(p))
        query.assert_called_once()  # ответ «неизвестно» в кэше: следующий опрос не ждёт ещё 10 секунд


class ReportTest(unittest.TestCase):
    def test_addresses_go_loopback_stays(self):
        text = report.scrub("Updated Gameserver [2] Sieghardt IP's:\n203.0.113.7/0\n192.168.1.20/24\n127.0.0.1/32\nlisten 0.0.0.0:7777, 10.0.0.5:2106.\n"
                            "Windows 10.0.26300, MariaDB 11.4.5, 1.2.3.4.5")
        for gone in ("203.0.113.7", "192.168.1.20", "10.0.0.5"):
            self.assertNotIn(gone, text)
        self.assertIn("<ip>/0\n<ip>/24\n127.0.0.1/32\nlisten 0.0.0.0:7777, <ip>:2106.\n", text)
        self.assertIn("Windows 10.0.26300, MariaDB 11.4.5, 1.2.3.4.5", text)

    def test_pawn_lines_go_the_rest_of_the_log_stays(self):
        head = "2026.12.27 01:00:00,000\tINFO\t59\tgame.phantom.X\t"
        text = report.scrub("\n".join((
            head + "PhantomChat: friend Kuzya whispers to Hero: «го на «спот», у меня баф»",
            head + "PhantomFavors: Kuzya -> Hero: «займи адены»",
            head + "PhantomThanatos: [meet] Hero — «я тебя помню».",
            head + "PhantomPackCall: Kuzya (clan): «все сюда»",
            head + "PhantomNeighbors: Kuzya предъявляет Vesna за моба; шанс «пнх» 40% — сорян.")))
        for gone in ("спот", "баф", "займи", "помню", "все сюда"):
            self.assertNotIn(gone, text)
        self.assertIn("whispers to Hero: «…»\n", text)
        self.assertIn("шанс «пнх» 40% — сорян.", text)

    def test_speech_classes_are_the_ones_that_log_speech(self):
        """Новый класс, который пишет реплику в лог как «кому: «текст»», должен попасть и в чистку отчёта."""
        folder = paths.APP / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
        found = set()
        for f in folder.glob("*.java"):
            found |= set(re.findall(r'LOGGER\.info\((Phantom\w+)\.class\.getSimpleName\(\) \+.*«" \+ (?:line|text) \+', f.read_text(encoding="utf-8")))
        self.assertIn("PhantomChat", found)
        for name in found:
            self.assertNotIn("тайна", report.scrub(f"{name}: Kuzya -> Hero: «тайна»"), name)

    def test_cut_line_and_gm_names(self):
        with tempfile.TemporaryDirectory() as home:
            log = Path(home) / "java0.log"
            log.write_text("PhantomChat: Kuzya whispers to Hero: «" + "секрет " * 40 + "»\nдальше\n", encoding="utf-8")
            with patch.object(report, "TAIL", 60):
                self.assertNotIn("секрет", report._tail(log))
                self.assertIn("дальше", report._tail(log))
            checks = [{"status": "ok", "title": "Права GM", "detail": "Hero (100)", "hint": "", "report": "персонажей с правами: 1"},
                      {"status": "ok", "title": "Сеть", "detail": "друзья, Интернет: 203.0.113.7", "hint": ""}]
            with patch.dict(os.environ, {"USERNAME": "ivan", "COMPUTERNAME": "BOX"}), patch.object(report.paths, "DATA", Path(home)), \
                    patch.object(report.paths, "DB_DIR", Path(home) / "db"), patch.object(report.catalog, "load_profiles", return_value={"x": {"id": "x"}}), \
                    patch.object(report, "_db_port", return_value={}), patch.object(report.runtimes, "status", return_value=[]), \
                    patch.object(report, "_logs", return_value={}), patch.object(report.health, "diagnostics", return_value=checks):
                with zipfile.ZipFile(report.build()) as z:
                    text = z.read("x/check.txt").decode("utf-8")
        self.assertIn("Права GM: персонажей с правами: 1", text)
        self.assertNotIn("Hero", text)
        self.assertNotIn("203.0.113.7", text)

    def test_window_still_sees_gm_names(self):
        src = (paths.PACKAGE / "health.py").read_text(encoding="utf-8")
        at = src.index('"Права GM"')
        self.assertIn("{n} ({lvl})", src[at:at + 200])
        self.assertIn("report=", src[at:at + 200])


class PopulationTest(unittest.TestCase):
    MOVED = {"Kuzya": "Copper", "Vovan": "Kuzya"}

    def test_pact_and_dreams_follow_the_pawn(self):
        after, _twins = population.plan_variables({
            "L2HubPact_Kuzya": "77:Hero:gap:1:40:5", "L2HubDream_Kuzya": "1;2;3;4;5;0;0;", "L2HubDream_Vovan": "1;0;1;1;1;0;0;",
            "L2HubHeroDream_Freya": "3:1:9:4:0:55:Kuzya:2:3:0", "L2HubHeroDream_Kuzya": "3:1:9:4:0:0::0:0:0"}, self.MOVED, set())
        # Имя Kuzya досталось другой пешке: уговора у неё нет, мечта — её прежняя.
        self.assertEqual(after, {"L2HubPact_Copper": "77:Hero:gap:1:40:5", "L2HubDream_Copper": "1;2;3;4;5;0;0;", "L2HubDream_Kuzya": "1;0;1;1;1;0;0;",
                                 "L2HubHeroDream_Freya": "3:1:9:4:0:55:Copper:2:3:0", "L2HubHeroDream_Copper": "3:1:9:4:0:0::0:0:0"})

    def test_every_name_keyed_variable_of_the_module_is_known(self):
        folder = paths.APP / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
        for cls in ("PhantomPact", "PhantomDreams", "PhantomHeroDream", "PhantomLifecycle", "PhantomMeetings"):
            var = re.search(r'String VARIABLE = "(\w+_)"', (folder / f"{cls}.java").read_text(encoding="utf-8")).group(1)
            self.assertIn(var, population.NAME_VARS, cls)
        model = (folder / "PhantomHeroDreamModel.java").read_text(encoding="utf-8")
        encode = model[model.index("static String encode("):model.index("static Dream decode(")]
        self.assertEqual(re.findall(r"d\.(\w+)\(\)", encode).index("rivalName"), 6)


if __name__ == "__main__":
    unittest.main()
