# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27, «Мой мир», цены GM-шопа, прогноз нагрузки, карта, мозги, удаление хроники без базы: согласие относится к названному миру,
множитель ложится один раз, файлы мира ждут новой установки, несказанное в память не идёт."""
import json
import shutil
import tempfile
import threading
import time
import unittest
from datetime import datetime, timedelta
from pathlib import Path
from unittest.mock import patch

from l2hub import api, brain, builder, catalog, machine, paths, servers, space

try:
    from . import test_worlds as worlds_case
    from .test_audit_win import run, taken
    from .test_brain_party_promise import hunter, request
except ImportError:
    import test_worlds as worlds_case
    from test_audit_win import run, taken
    from test_brain_party_promise import hunter, request

NODE = shutil.which("node")
WORLD, GMSHOP, MONITOR = ((paths.UI / name).read_text(encoding="utf-8") for name in ("world.js", "gmshop.js", "monitor.js"))


def inner(src, *heads):
    """Функции внутри IIFE: от заголовка до закрывающей скобки с отступом в два пробела."""
    out = []
    for head in heads:
        start = src.index(head)
        out.append(src[start:src.index("\n  }", start) + 4] + (";" if head.startswith("const") else ""))
    return "\n".join(out)


STUB = r"""
const assert = require('node:assert/strict');
const log = [], calls = [];
const toast = (t) => log.push(t), esc = String, byId = (id) => ({ name: 'Мир ' + id }), render = () => log.push('render'), renderHead = () => {}, tick10 = () => {};
const later = () => { let done, fail; const p = new Promise((a, b) => { done = a; fail = b; }); return [p, done, fail]; };
const last = { running: null }, running = () => false, stratFrom = (x) => x, L2I18N = { lang: 'ru' };
globalThis.setTimeout = () => {};
const W = { chron: 'a', open: true, screen: 'people', h: { items: [1, 2] } };
"""
RESET = inner(WORLD, "function reset(chron)")


@unittest.skipUnless(NODE, "Для проверки окна нужен Node.js")
class MyWorldTest(unittest.TestCase):
    def test_reset_hits_only_the_world_from_the_question(self):
        run(STUB + "let question, answer; const ask = (q) => { question = q; return answer; };\n" + RESET
            + WORLD[WORLD.index("  const worldLine ="):WORLD.index("  // ---------- Загрузка данных")] + inner(WORLD, "async function resetHunters(name)") + r"""
(async () => {
  globalThis.api = { reset_hunters: async (...a) => { calls.push(a); return { ok: true }; } };
  let done;
  [answer, done] = later();
  let going = resetHunters(null);
  assert.match(question.body, /Мир: <b>Мир a<\/b>/);
  reset('b'); done(true); await going;       // сервер догасился, окно перескочило на другой мир
  assert.deepEqual(calls, []); assert.match(log.at(-1), /переключился на другой мир/);
  W.chron = 'a'; W.h = { items: [] }; answer = Promise.resolve(true);
  await resetHunters('Kuzya');
  assert.deepEqual(calls, [['a', ['Kuzya']]]);
})();
""")

    def test_forget_hits_only_the_world_from_the_question(self):
        run(STUB + "let answer; const ask = () => answer, loadMind = async () => {};\n" + WORLD[WORLD.index("  const worldLine ="):WORLD.index("  // ---------- Загрузка данных")]
            + inner(WORLD, "function bindMind(main)") + r"""
(async () => {
  globalThis.api = { mind_forget: async (...a) => { calls.push(a); return { ok: true, lines: 1 }; } };
  const btn = { dataset: { forget: 'talk', fpc: 'Kuzya', pl: 'Hero', n: '3' } };
  bindMind({ querySelectorAll: (s) => (s === '[data-forget]' ? [btn] : []) });
  let done; [answer, done] = later();
  let going = btn.onclick(); W.chron = 'b'; done(true); await going;
  assert.deepEqual(calls, []);
  answer = Promise.resolve(true); await btn.onclick();
  assert.deepEqual(calls, [['b', 'talk', 'Kuzya', 'Hero']]);
})();
""")

    def test_forum_reply_survives_the_change_of_world(self):
        run(STUB + "const nick = { value: 'Hero' }, $ = () => nick, forumLang = () => 'ru';\nglobalThis.document = { querySelector: () => null };\n"
            + RESET + inner(WORLD, "async function sendForum()") + r"""
(async () => {
  let first, second, down;
  const [p1, d1] = later(), [p2, d2] = later(), [p3, , f3] = later();
  const queue = [p1, p2, p3];
  globalThis.api = { world_forum_reply: () => queue.shift() };
  W.screen = 'society'; W.forumDraft = 'раз'; first = sendForum();
  assert.ok(W.forumSending);
  reset('b'); assert.ok(!W.forumSending, 'в новом мире кнопка живая');
  W.forumDraft = 'два'; second = sendForum(); const mine = W.forumSending; assert.ok(mine);
  d1({ ok: true, threads: ['a'] }); await first;
  assert.equal(W.forumSending, mine, 'опоздавший ответ чужую отправку не снимает'); assert.equal(W.forum, null);
  d2({ ok: true, threads: ['b'] }); await second;
  assert.ok(!W.forumSending); assert.deepEqual(W.forum.threads, ['b']); assert.equal(W.forumDraft, '');
  W.forumDraft = 'три'; down = sendForum(); f3(new Error('обрыв')); await down;
  assert.ok(!W.forumSending); assert.ok(log.includes('обрыв'));
})();
""")

    def test_hunters_are_loaded_for_the_new_world(self):
        run(STUB + RESET + inner(WORLD, "function loadHunters()") + r"""
(async () => {
  const done = {};
  globalThis.api = { hunters: (id) => { calls.push(id); const [p, d] = later(); done[id] = d; return p; } };
  W.h = null;
  const old = loadHunters();
  reset('b');
  const next = loadHunters(), again = loadHunters();
  assert.deepEqual(calls, ['a', 'b'], 'один запрос на мир');
  done.a({ ok: true, items: [{ name: 'чужой' }] }); await old;
  assert.equal(W.h, null); assert.ok(W.hBusy, 'запрос нового мира ещё идёт');
  let ready = false; const waiting = again.then(() => (ready = true));
  await Promise.resolve(); assert.equal(ready, false, 'второй зовущий ждёт ответ, а не уходит рисовать заглушку');
  done.b({ ok: true, items: [{ name: 'свой' }, { name: 'тайный', secret: true }] }); await next; await waiting;
  assert.deepEqual(W.h.items, [{ name: 'свой' }]); assert.equal(W.hBusy, null);
})();
""")

    def test_rates_take_fractions(self):
        meta = WORLD[WORLD.index("  const META = {"):]
        meta = meta[:meta.index("\n  };") + 5]
        run("const assert = require('node:assert/strict');\n" + meta + inner(WORLD, "function invalid(k, v)") + r"""
for (const k of ['RateXp', 'RateSp']) { for (const v of ['1.5', '0.5', '3']) assert.equal(invalid(k, v), ''); assert.ok(invalid(k, 'x')); assert.ok(invalid(k, '-1')); }
""")


@unittest.skipUnless(NODE, "Для проверки окна нужен Node.js")
class ToolsTest(unittest.TestCase):
    def test_multiplier_is_applied_once(self):
        run(STUB + "const nodes = {}, $ = (id) => (nodes[id] ||= {}), gmMoney = String, selected = 'h5';\nlet GM = {};\nconst gmReload = async () => log.push('reload');\n"
            + taken("function gmRenderPreview()", src=GMSHOP) + r"""
(async () => {
  let [answer, done] = later();
  globalThis.api = { gm_shop_multiply: (...a) => { calls.push(a); return answer; } };
  GM = { id: 'h5', preview: { factor: '1,5', lists: [1], changes: [], total: 3, newWarnings: [], newWarningsTotal: 0 } };
  gmRenderPreview();
  const going = $('gmApply').onclick();
  assert.equal($('gmApply').disabled, true);
  await $('gmApply').onclick();
  gmRenderPreview(); assert.match(nodes.gmPreview.innerHTML, /id="gmApply" disabled/); await $('gmApply').onclick();   // перерисовка кнопку не оживляет
  done({ ok: false, error: 'занято' }); await going;
  assert.equal(calls.length, 1); assert.ok(log.includes('занято'));
  assert.doesNotMatch(nodes.gmPreview.innerHTML, /id="gmApply" disabled/);
  answer = Promise.resolve({ ok: true, total: 3 }); await $('gmApply').onclick();
  assert.equal(calls.length, 2); assert.equal(GM.preview, null); assert.equal(log.at(-1), 'reload');
})();
""")

    def test_slider_shows_cpu_and_heap(self):
        t = machine.table()
        h = t["hunter"]
        curves = {"heapLiveGb": h["liveCurve"], "heapLiveSlope": h.get("liveSlope"), "cpu": h["cpuCurve"], "cpuSlope": h.get("cpuSlope")}
        far = h["liveCurve"][-1][0] + 500
        want = {n: [machine.curve(h["cpuCurve"], n, h.get("cpuSlope")) - machine.curve(h["cpuCurve"], 100, h.get("cpuSlope")), machine.live_gb(n, t) - machine.live_gb(100, t)]
                for n in (0, 350, 900, far)}
        self.assertGreater(want[900][0], 0)
        self.assertGreater(want[900][1], 0)
        run("const assert = require('node:assert/strict');\nconst selected = 'h5', last = null, lastRun = null, ours = () => null, resOf = () => ({ heap: { have: 8, used: 3 } });\nlet preview = null;\n"
            + f"const budget = {{ mark: 'measured', switches: {{}}, hunters: {{ count: 100, logMbPerHour: 1, curves: {json.dumps(curves)} }} }}, want = {json.dumps(want)};\n"
            + inner(MONITOR, "function curve(points, x, slope)", "function huntersDelta(key, slopeKey)", "function delta(r)", "function heapNow()") + r"""
const near = (a, b) => assert.ok(Math.abs(a - b) < 1e-9, `${a} ${b}`);
near(delta('cpu'), 0);
for (const [n, [cpu, heap]] of Object.entries(want)) { preview = { hunters: +n }; near(delta('cpu'), cpu); near(heapNow().g, heap); near(delta('ram'), 0); }
budget.mark = null; near(delta('cpu'), 0);
""")


class MapTest(unittest.TestCase):
    def test_pawns_under_pack_names_are_pawns(self):
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            data = home / "srv/game/data"
            data.mkdir(parents=True)
            (data / "L2HubPhantoms.xml").write_text('<list><phantom name="Kuzya" kind="hunter"/><phantom name="Sova" kind="companion" profile="healer"/>'
                                                    '<phantom name="Reaper" kind="reaper"/></list>', encoding="utf-8")
            (data / api.population.OVERLAY).write_text('<population><pawn key="Kuzya" name="Copper"/><companion profile="healer" name="Kuzya"/></population>', encoding="utf-8")

            def query(_p, sql):
                if "L2HubTwinks" in sql:
                    return [["Copper:Gnomik"]]
                if "L2HubWindow" in sql:
                    return []
                self.assertNotIn("WHERE", sql)
                return [[n, "40", "0", "10", "20", acc, "0"] for n, acc in
                        (("Copper", "ph"), ("Kuzya", "ph"), ("Gnomik", "ph"), ("Reaper", "ph"), ("PersonalCopy", "ph"), ("Hero", "me"))]
            with patch.object(paths, "HOME", home), patch.object(api.catalog, "profile", return_value={"id": "x", "type": "mobius", "server": "srv"}), \
                    patch.object(api.worldtiles, "sync"), patch.object(api.worldtiles, "UI_MAPS", home), patch.object(servers, "db_ready", return_value=True), \
                    patch.object(servers, "phantom_account", return_value="ph"), patch.object(servers, "db_query", side_effect=query), \
                    patch.object(api.Api, "running", return_value=None):
                points = api.Api.__new__(api.Api).world_map("x", offline=True)["points"]
        self.assertEqual({p["name"]: p["kind"] for p in points}, {"Copper": "hunter", "Kuzya": "companion", "PersonalCopy": "companion", "Hero": "player"})


class BrainTest(unittest.TestCase):
    def test_week_is_seven_days(self):
        with tempfile.TemporaryDirectory() as tmp:
            day = lambda back: (datetime.now() - timedelta(days=back)).strftime("%Y-%m-%d")  # noqa: E731
            f = Path(tmp) / "usage.json"
            f.write_text(json.dumps({"days": {day(n): {"local:m": {"requests": 1, "in": 10, "out": 1}} for n in (0, 1, 6, 7, 14, 21)}}), encoding="utf-8")
            with patch.object(brain, "USAGE_FILE", f):
                usage = brain.usage_summary({})
        self.assertEqual([usage[k]["requests"] for k in ("today", "week", "all")], [1, 3, 6])

    def service(self, wait):
        b = hunter()
        b._server_wait = lambda req: wait
        return b

    def lines(self, b):
        return [c.args[2:] for c in b._remember.call_args_list]

    def test_late_reply_is_not_remembered(self):
        b = self.service(0.05)
        b._request_llm.side_effect = lambda *a, **k: time.sleep(0.1) or "иду!"
        b.chat(request())
        self.assertEqual(self.lines(b), [("player", "whisper", "привет")])
        b = self.service(20)
        b._request_llm.return_value = "иду!"
        self.assertEqual(b.chat(request()), "иду!")
        self.assertEqual(self.lines(b), [("player", "whisper", "привет"), ("fpc", "whisper", "иду!")])

    def test_expired_in_the_queue_does_not_call_the_model(self):
        b = self.service(0.05)
        lock = b.locks[("Pine", "Rain")] = threading.Lock()
        lock.acquire()
        t = threading.Thread(target=b.chat, args=(request(),))
        t.start()
        time.sleep(0.15)
        lock.release()
        t.join(5)
        b._request_llm.assert_not_called()
        self.assertEqual(self.lines(b), [("player", "whisper", "привет")])

    def test_wait_follows_the_server(self):
        with tempfile.TemporaryDirectory() as tmp:
            b = brain.Brain.__new__(brain.Brain)
            b.echo, b.config_dir = False, Path(tmp)
            self.assertEqual(b._server_wait({}), 20)
            (Path(tmp) / "FakePlayers.ini").write_text("# ждать\nFakePlayerBrainTimeout = 30\n", encoding="utf-8")
            self.assertEqual(b._server_wait({"channel": "party"}), 30)
            self.assertEqual(b._server_wait({"channel": "party", "focus": "talk"}), 50)
            self.assertEqual(b._server_wait({"channel": "event", "focus": "talk"}), 30)
            self.assertEqual(b._server_wait({"channel": "say", "chat": "trade", "focus": "talk"}), 30)
            self.assertEqual(b._server_wait({"test": "cli"}), float("inf"))
        java = (paths.APP / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PhantomChat.java").read_text(encoding="utf-8")
        self.assertIn(f"int FOCUS_TIMEOUT = {brain.FOCUS_WAIT};", java)
        glue = (paths.APP / "phantoms/ct26_highfive/glue.patch").read_text(encoding="utf-8")
        self.assertIn(f"+FakePlayerBrainTimeout = {brain.SERVER_WAIT}\n", glue)


class RemoveKeepsWorldTest(worlds_case.WorldsCase):
    """Удалить хронику без базы и поставить заново: мир тот же, вместе с файлами из папки сервера."""

    WORLD = {"game/log/L2HubLegends.json": "легенды", "game/data/L2HubPersonalInstances.properties": "1=hero"}

    def remove(self, with_db):
        for rel, text in self.WORLD.items():
            self.put(self.base, rel, text)
        with patch.object(servers, "db_ready", return_value=True):
            space.remove(self.base, self.base["id"], with_db, False, worlds_case.quiet)
        self.assertFalse(catalog.server_dir(self.base).exists())

    def reinstall(self):
        """Как установка из окна: свежая сборка, база прежняя (install сам зовёт server_setup)."""
        with patch.object(self, "fill"):
            self.install()

    def test_files_come_back_once(self):
        self.remove(False)
        kept = builder.kept_world_files(self.base["id"])
        self.assertTrue((kept / "game/log/L2HubChronicle.json").is_file())
        self.reinstall()
        srv = catalog.server_dir(self.base)
        for rel, text in self.WORLD.items():
            self.assertEqual((srv / rel).read_text(encoding="utf-8"), text)
        self.assertIn("осада", (srv / "game/log/L2HubChronicle.json").read_text(encoding="utf-8"))
        self.assertFalse(kept.exists())
        # Мир потом вайпнули и настроили сервер ещё раз: старая летопись не возвращается.
        (srv / "game/log/L2HubLegends.json").unlink()
        builder.server_setup(self.base, worlds_case.quiet)
        self.assertFalse((srv / "game/log/L2HubLegends.json").exists())

    def test_new_database_is_a_new_world(self):
        self.remove(False)
        self.db.dbs.clear()
        self.reinstall()
        self.assertFalse((catalog.server_dir(self.base) / "game/log/L2HubLegends.json").exists())
        self.assertFalse(builder.kept_world_files(self.base["id"]).exists())

    def test_removed_with_the_database_nothing_is_kept(self):
        self.remove(True)
        self.assertFalse(builder.kept_world_files(self.base["id"]).exists())


if __name__ == "__main__":
    unittest.main()