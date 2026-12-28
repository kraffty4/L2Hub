# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Конструктор мира в окне: world_builder.js на заглушке страницы — что сценарий обходит, закрепления после применения, имя варианта."""

import json
import re
import shutil
import subprocess
import unittest
from pathlib import Path

from l2hub import live_presets, paths

SETUP = r"""
const assert = require('node:assert/strict');
globalThis.window = globalThis;
globalThis.esc = String;
globalThis.selected = 'variant';
globalThis.edits = {};
const kept = {};
globalThis.store = (k, v) => { kept[k] = v; };
globalThis.load = k => kept[k];
globalThis.toast = () => {};
globalThis.gameOn = () => false;
globalThis.byId = id => ({ id, name: 'High Five', variant: 'My build' });
globalThis.listName = c => `${c.name} · ${c.variant}`;
globalThis.nameOf = id => listName(byId(id));
let root;
globalThis.document = { createElement: () => (root = { dataset: {}, isConnected: true, querySelector: () => null }) };
const box = { querySelector: () => null, replaceChildren() {} };
"""

CHECK = r"""
const field = (title, group, parts, skip) => ({ title, group, file: 'x.ini', parts, skip });
const world = (over = {}) => ({ switches: [], livePresets: null, worldBuilder: {
  profile: 'variant', revision: 'r', mixed: ['xp'], dynamicExp: false, customPrices: false,
  fields: { xp: field('XP', 'rates', { RateXp: 7.5, RateQuestRewardXP: 1 }, 'mixed'), sp: field('SP', 'rates', { RateSp: 2 }, null),
    loot: field('Loot', 'mods', { AutoLoot: false }, null) },
  current: { sp: 2, loot: false },
  scenarios: [{ id: 'fast', title: 'Fast', note: '', xp: 100, values: { sp: 100, loot: true }, mixed: { xp: 100 } },
    { id: 'slow', title: 'Slow', note: '', xp: 3, values: { sp: 3, loot: false }, mixed: { xp: 3 } }], ...over } });
const press = (wb, key) => root.onclick({ target: { closest: () => ({ dataset: { wb, key } }) } });
const applied = () => world({ mixed: [], revision: 'r2', current: { sp: 100, loot: false, xp: 100 },
  fields: { xp: field('XP', 'rates', { RateXp: 100, RateQuestRewardXP: 100 }, null), sp: field('SP', 'rates', { RateSp: 100 }, null),
    loot: field('Loot', 'mods', { AutoLoot: false }, null) } });
let sent, shown, state = world();
globalThis.api = {
  preview_world_changes: async (...a) => { sent = a; return { ok: true, token: 't', changes: [{ id: 'xp', before: { RateXp: 7.5, RateQuestRewardXP: 1 }, after: 100 }], files: ['a.ini'] }; },
  confirm_world_changes: async () => ({ ok: true, backup: 'copy' }),
};
globalThis.askModal = async m => { shown = m; return true; };
globalThis.loadSchema = async () => { state = applied(); L2WorldBuilder.draw(box, state, 0); };
const settle = () => new Promise(r => setTimeout(r, 5));
(async () => {
  L2WorldBuilder.draw(box, state, 0);
  assert.ok(!root.innerHTML.includes('wb-untouched'));
  press('pin', 'loot');
  press('pick', 'fast');
  // Опыт сценарий обходит: видно какие ключи, почему и чем это включить. В применение он сам не попадает.
  assert.match(root.innerHTML, /Сценарий не изменит эти рейты[^]*XP[^]*RateXp<\/code> ×7\.5[^]*RateQuestRewardXP<\/code> ×1[^]*data-wb="include"/);
  press('apply');
  await Promise.resolve();
  assert.deepEqual(sent[3], { sp: 100, loot: false });
}) ().then(async () => {
  await settle();
  assert.match(shown.body, /High Five · My build/);
  assert.match(shown.body, /Сценарий не изменит эти рейты/);
  assert.ok(!shown.body.includes('data-wb'));
  // Заново, с включённым опытом: другой сценарий меняет и его, а после применения закрепление на месте.
  selected = 'second';
  const again = () => { const s = world(); s.worldBuilder.profile = 'second'; return s; };
  L2WorldBuilder.draw(box, again(), 0);
  press('pin', 'loot');
  press('pick', 'slow');
  press('include');
  assert.match(root.innerHTML, /Включено в применение[^]*→ <b>×3</);
  press('save');
  press('pick', 'fast');
  assert.match(root.innerHTML, /×7\.5 \/ ×1<\/span> → <b>×100</);
  press('exclude');
  assert.match(root.innerHTML, /data-wb="include"/);
  press('load');
  assert.match(root.innerHTML, /Включено в применение[^]*→ <b>×3</);
  press('pick', 'fast');
  loadSchema = async () => { const s = applied(); s.worldBuilder.profile = 'second'; L2WorldBuilder.draw(box, s, 0); };
  press('apply');
  await settle();
  assert.deepEqual(sent[3], { sp: 100, loot: false, xp: 100 });
  assert.match(root.innerHTML, /aria-pressed="false"><span>Закреплено<\/span> · 1</);
  assert.ok(!root.innerHTML.includes('Сравнение начато заново'));
  assert.ok(!root.innerHTML.includes('wb-untouched'));
  // Правка на другой странице: закреплённое без правок остаётся закреплённым.
  const other = applied();
  Object.assign(other.worldBuilder, { profile: 'second', revision: 'r3', current: { sp: 50, loot: false, xp: 100 } });
  L2WorldBuilder.draw(box, other, 0);
  assert.match(root.innerHTML, /Закреплено<\/span> · 1</);
  assert.match(root.innerHTML, /Сравнение начато заново/);
  // Черновик прошлой версии: новых полей в нём нет, исчезнувшее отброшено, закреплённое осталось; чужое и негодное не открывается.
  selected = 'third';
  const later = () => { const s = applied(); s.worldBuilder.profile = 'third';
    s.worldBuilder.fields.tempo = { ...field('Tempo', 'rates', { HunterWorldTempo: 100 }, null), min: 10, max: 300, step: 1, unit: '%' };
    s.worldBuilder.current.tempo = 100; return s; };
  const draft = over => store('worldDraft.v1.third', JSON.stringify({ profile: 'third', values: { sp: 7, loot: true, gone: 3 }, mixed: { xp: 9 }, pins: ['sp', 'gone'], ...over }));
  draft({});
  L2WorldBuilder.draw(box, later(), 0);
  press('load');
  assert.match(root.innerHTML, /Состав настроек с тех пор изменился/);
  assert.match(root.innerHTML, /Закреплено<\/span> · 1</);
  press('apply');
  await settle();
  assert.deepEqual(sent[3], { sp: 7, loot: true, xp: 9, tempo: 100 });
  draft({ values: { sp: 7, tempo: 70 }, mixed: {} });
  L2WorldBuilder.draw(box, later(), 0);
  press('load');
  assert.match(root.innerHTML, /<span>100 %<\/span> → <b>70 %</);
  assert.match(root.innerHTML, /min="10" max="300" step="1"/);
  for (const bad of [{ profile: 'other' }, { values: { tempo: 500 } }, { values: { tempo: 70.5 } }, { values: { loot: 1 } }, { values: { gone: 1 }, mixed: {} }]) {
    draft(bad);
    press('load');
    assert.match(root.innerHTML, /Черновик повреждён или от другого профиля/, JSON.stringify(bad));
  }
  // Дробное количество добычи сервер округляет вниз: об этом сказано до применения.
  const loot = (drop, tempo) => { const s = later(); s.worldBuilder.revision = `l${drop}${tempo}`; s.worldBuilder.current = { ...s.worldBuilder.current, drop, tempo };
    s.worldBuilder.fields.drop = field('Drop', 'rates', { D: drop }, null); L2WorldBuilder.draw(box, s, 0); return root.innerHTML; };
  assert.match(loot(0.8, 100), /убирает всё, что падает по одной штуке/);
  assert.match(loot(1.5, 100), /округляется вниз/);
  assert.match(loot(2, 150), /ускоряет опыт пешек/);
  assert.doesNotMatch(loot(3, 100), /по одной штуке|округляется вниз|ускоряет опыт пешек/);
}).catch(e => { console.error(e); process.exit(1); });
"""

LIVE = r"""
const assert = require('node:assert/strict');
const c = (id, met = false) => ({ id, met });
const state = { requires: { stores: [c('enchant', true)], stock: [c('stores')], resale: [c('stock'), c('stores')], leather: [c('File.ini:Craft'), c('orders')], deep: [c('leather')] } };
const names = ['stores', 'stock', 'resale', 'orders', 'leather', 'deep', 'free'];
const none = () => Object.fromEntries(names.map(k => [k, false]));
const on = v => names.filter(k => v[k]);
let v = none();
chooseLive(v, 'resale', true);
assert.deepEqual(on(v), ['stores', 'stock', 'resale']);  // включение тянет условия
chooseLive(v, 'free', true);
chooseLive(v, 'stores', false);
assert.deepEqual(on(v), ['free']);  // выключение снимает зависимые
assert.deepEqual(liveBlocked('leather', v).map(x => x.id), ['File.ini:Craft']);  // внешнее условие отсюда не включить
assert.deepEqual(liveBlocked('deep', v).map(x => x.id), ['File.ini:Craft']);  // в том числе через соседа
assert.deepEqual(liveBlocked('stores', v), []);
"""


class WorldBuilderUiTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_untouched_rates_and_pins(self):
        js = (paths.UI / "world_builder.js").read_text("utf-8")
        run = subprocess.run(["node", "-"], input=SETUP + js + CHECK, capture_output=True, timeout=20, encoding="utf-8")
        self.assertEqual(run.returncode, 0, run.stderr)

    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_custom_live_choice(self):
        js = (paths.UI / "settings.js").read_text("utf-8")
        start, end = js.index("  const liveNeeds ="), js.index("  function livePage(")
        head, _, checks = LIVE.partition("let v = none();")
        run = subprocess.run(["node", "-"], input=head + js[start:end] + "let v = none();" + checks, capture_output=True, timeout=20, encoding="utf-8")
        self.assertEqual(run.returncode, 0, run.stderr)

    def test_finished_job_is_reported_once(self):
        js = (paths.UI / "app.js").read_text("utf-8")
        self.assertIn("lastJobKey = sessionStorage.getItem('l2hub.job')", js)
        self.assertIn("sessionStorage.setItem('l2hub.job', key)", js)


UI = Path(paths.__file__).parent / "ui"


class Needs(unittest.TestCase):
    def test_builder_warns_about_every_condition_between_its_functions(self):
        """Условия функций друг от друга в конструкторе — те же, что requires в server_modes.json."""
        js = (UI / "world_builder.js").read_text(encoding="utf-8")
        text = js[js.index("const needs = {") + len("const needs = "):js.index("const missing = new Set();")]
        have = {key: set(re.findall(r"'(\w+)'", body)) for key, body in re.findall(r"(\w+): \[([^\]]*)\]", text)}
        rules = json.loads((UI.parent / "server_modes.json").read_text(encoding="utf-8"))["requires"]
        lost = [(key, need) for row in rules for key in row["fields"] if key in live_presets.ALL
                for need in row["needs"] if need in live_presets.ALL and need not in have.get(key, ())]
        self.assertTrue(have)
        self.assertEqual(lost, [])


if __name__ == "__main__":
    unittest.main()
