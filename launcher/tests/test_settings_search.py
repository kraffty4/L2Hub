# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Поиск по настройкам игровыми словами, условия полей и свёртки: данные против дерева страниц и окно (settings.js) на заглушке страницы."""

import json
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, modes, paths, population, servers
from l2hub.api import Api

ROOT = Path(__file__).resolve().parents[2]
TABLE = json.loads((paths.PACKAGE / "server_modes.json").read_text(encoding="utf-8"))
WORDS = json.loads((paths.PACKAGE / "settings_words.json").read_text(encoding="utf-8"))


def addresses(table: dict) -> tuple[set, set]:
    """Адреса полей дерева: id выключателей и «Файл.ini:Ключ»; ключи без файла окно ищет по всем конфигам."""
    fields, loose = {sid for page in table["pages"] for sub in page.get("subs", []) for sid in sub.get("ids", [])}, set()
    for page in table["pages"]:
        for sub in page.get("subs", []):
            file = sub.get("file") or page.get("file")
            for row in sub.get("keys", []):
                fields.add(f"{file}:{row[0]}") if file else loose.add(row[0])
        loose |= {"DropAmountMultiplierByItemId" if key == "@adena" else key for key, _ in page.get("rates", []) + page.get("fine", [])}
    fields.add(f"{table['huntersMax']['file']}:{table['huntersMax']['key']}")
    return fields, loose


def known(ref: str) -> bool:
    fields, loose = addresses(TABLE)
    return ref in fields or (":" in ref and ref.split(":")[1] in loose)


class WordsTest(unittest.TestCase):
    def test_every_word_leads_to_a_field(self):
        pages = {page["id"] for page in TABLE["pages"]}
        for row in WORDS["words"]:
            with self.subTest(row["ru"][0]):
                self.assertTrue(row["ru"] and row["en"] and row["to"])
                for ref in row["to"]:
                    self.assertTrue(ref[5:] in pages if ref.startswith("page:") else known(ref), ref)

    def test_words_are_clean(self):
        for row in WORDS["words"]:
            for lang, letters in (("ru", "[а-яё]+"), ("en", "[a-z]+")):
                for word in row[lang]:
                    self.assertRegex(word, f"^{letters}$")
        en, ru = WORDS["layout"]
        self.assertEqual(len(en), len(ru))
        self.assertEqual(len(set(en)), len(en))

    def test_config_files_of_loose_targets(self):
        """У ключа без файла в дереве имя файла в адресе — настоящее: иначе окно слово с полем не свяжет."""
        dist = [ROOT / "phantoms/core/dist/game/config/Custom"]
        for row in WORDS["words"]:
            for ref in row["to"]:
                if ref.startswith("PhantomHunters.ini:"):
                    text = (dist[0] / "PhantomHunters.ini").read_text("utf-8-sig")
                    self.assertRegex(text, rf"(?m)^{ref.split(':')[1]}\s*=")


class RequirementsTableTest(unittest.TestCase):
    def test_conditions_exist(self):
        for row in TABLE["requires"]:
            for ref in row["fields"]:
                self.assertTrue(known(ref), ref)
            for ref in (*row["needs"], *row.get("or", ())):
                self.assertTrue(known(ref) or ref in TABLE["conditions"], ref)
        # Название в conditions нужно только там, где условия нет в дереве.
        for ref, extra in TABLE["conditions"].items():
            self.assertNotEqual("title" in extra, known(ref), ref)

    def test_no_cycles(self):
        needs = {}
        for row in TABLE["requires"]:
            for field in row["fields"]:
                needs.setdefault(field, set()).update(row["needs"])

        def walk(ref, path=()):
            self.assertNotIn(ref, path)
            for x in needs.get(ref, ()):
                walk(x, (*path, ref))
        for ref in needs:
            walk(ref)


SETUP = r"""
const assert = require('node:assert/strict');
const input = JSON.parse(require('node:fs').readFileSync(process.argv[2], 'utf8'));
globalThis.window = globalThis;
globalThis.esc = (s) => String(s ?? '').replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const plain = (s) => s.replace(/&quot;/g, '"').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
// Узел страницы: помнит разметку, находит в ней теги по классу или data-атрибуту. Большего settings.js от DOM не ждёт.
function node(attrs = '') {
  let html = '', found = [];
  const own = Object.fromEntries([...attrs.matchAll(/([\w-]+)="([^"]*)"/g)].map((m) => [m[1], plain(m[2])]));
  const classes = new Set((own.class || '').split(/\s+/).filter(Boolean));
  const self = {
    attrs: own, dataset: {}, style: {}, scrollTop: 0, hidden: false, value: '', children: [],
    classList: { add: (c) => classes.add(c), remove: (c) => classes.delete(c), contains: (c) => classes.has(c),
      toggle: (c, on) => ((on ?? !classes.has(c)) ? (classes.add(c), true) : (classes.delete(c), false)) },
    get innerHTML() { return html; },
    set innerHTML(v) { html = String(v); found = [...html.matchAll(/<\w+((?:\s[^<>]*)?)>/g)].map((m) => node(m[1])); },
    insertAdjacentHTML(_, v) { html += v; },
    querySelectorAll: (sel) => found.filter((x) => sel.split(',').some((one) => one.trim().split(/\s+/).pop().match(/\.[\w-]+|\[[^\]]+\]/g)?.every((part) =>
      (part[0] === '.' ? x.classList.contains(part.slice(1)) : Object.hasOwn(x.attrs, part.slice(1, -1).split('=')[0]))))),
    querySelector(sel) { return this.querySelectorAll(sel)[0] || node(); },
    append(...x) { this.children.push(...x); }, appendChild(x) { this.children.push(x); },
    setAttribute(k, v) { own[k] = String(v); }, getAttribute: (k) => own[k], addEventListener() {}, closest: () => node(),
    getBoundingClientRect: () => ({ top: 0 }), click() { this.onclick?.(); }, remove() {},
  };
  for (const [k, v] of Object.entries(own)) if (k.startsWith('data-')) self.dataset[k.slice(5).replace(/-(\w)/g, (_, c) => c.toUpperCase())] = v;
  return self;
}
const byIdNode = {};
const basic = node('data-tab="basic"'), all = node('data-tab="all"');
let opened = null;
basic.onclick = () => { opened = 'basic'; };
all.onclick = () => { opened = 'all'; };
globalThis.document = { getElementById: (id) => (/^(popChoice|huntersMax|openKeys)$/.test(id) ? null : (byIdNode[id] ||= node())),
  querySelectorAll: () => [], querySelector: (sel) => (sel.includes('basic') ? basic : all), createElement: () => node() };
const kept = {};
Object.assign(globalThis, { selected: 'ct26_highfive', edits: {}, KEYS: input.keys, last: {}, store: (k, v) => { kept[k] = v; }, load: (k) => kept[k],
  valOf: (k) => (k.id in edits ? edits[k.id] : k.value), setVal() {}, control: () => node(), gameOn: () => false, showCtab() {},
  settingsTiming: () => '', huntersTiming: () => '', findKey: (name, part = 'game') => Object.values(KEYS).find((k) => k.key === name && k.part === part) });
const toasts = [];
globalThis.toast = (text, bad) => toasts.push([text, !!bad]);
let changes = input.changes;
const reverted = [];
globalThis.api = { server_modes: async () => input.state, my_changes: async () => changes,
  revert_change: async (...a) => { reverted.push(a); return { ok: true }; } };
globalThis.loadSchema = async () => renderBasic();
globalThis.askModal = async () => true;
byIdNode.gmTab = node(); byIdNode.gmTab.hidden = true;
byIdNode.keySearch = node(); byIdNode.keySearch.oninput = () => {};
"""

CHECK = r"""
const box = byIdNode.basic ||= node();
const type = (q) => { const s = document.getElementById('setSearch'); s.value = q; s.oninput({ target: s }); return box.innerHTML; };
const title = () => /<h2>([^<]*)<\/h2>/.exec(box.innerHTML)[1];
// Заголовки групп результата по порядку.
const groups = () => box.querySelectorAll('.psub-go').map((b) => b.dataset.p);
const marked = () => box.querySelectorAll('[data-id], [data-ref]').filter((x) => x.classList.contains('found')).map((x) => x.dataset.id || x.dataset.ref);
(async () => {
  await renderBasic();
  // «Соски» приводят к расходникам: по-русски, по-английски, в обеих чужих раскладках, началом слова и другой формой.
  for (const q of ['соски', 'cjcrb', 'СОСКИ', 'сосок', 'сос', 'soulshots', 'shots', 'ыщгдырщеы']) {
    type(q);
    assert.equal(groups()[0], 'supplies', q);
    assert.match(box.innerHTML, /data-ref="PhantomHunters\.ini:HunterShotCount"/, q);
  }
  type('cjcrb');
  assert.match(box.innerHTML, /Показано по запросу<\/span> <b>соски</);
  type('соски');
  assert.ok(!box.innerHTML.includes('Показано по запросу'));
  box.querySelectorAll('.psub-go')[0].onclick();
  assert.equal(title(), 'Расходники');
  assert.ok(marked().includes('PhantomHunters.ini:HunterShotCount'));
  assert.ok(!marked().includes('PhantomHunters.ini:HunterPotionCount'));

  // Слова из задания: первым — поле, а не случайное совпадение внутри чужого слова.
  const first = { 'дроп': 'mode', 'спойл': 'mode', 'опыт': 'mode', 'бафф': 'town', 'боты': 'people', 'лаги': 'people', 'drop': 'mode', 'buff': 'town', 'lag': 'people', 'kfub': 'people' };
  for (const [q, page] of Object.entries(first)) { type(q); assert.ok(groups().includes(page), `${q}: ${groups()}`); }
  type('лаги');
  assert.ok(box.innerHTML.includes('data-id="tickbudget"'));
  assert.ok(box.innerHTML.includes('data-goto="PhantomHunters.ini:HuntersMax"'));
  // Прежний поиск по имени ключа и по куску слова жив.
  type('HunterShotCount');
  assert.deepEqual(groups(), ['supplies']);
  type('рыно');
  assert.ok(box.innerHTML.includes('data-id="fakemarket"'));
  type('щщщщъъ');
  assert.match(box.innerHTML, /Ничего не нашлось/);

  // Поле в свёртке: результат раскрывает её на странице. Без поиска редкие группы закрыты.
  openSettingsPage('custom');
  await renderBasic();
  const folds = () => box.querySelectorAll('[data-fold]').filter((x) => x.classList.contains('open')).map((x) => x.dataset.fold);
  assert.ok(box.querySelectorAll('[data-fold]').length);
  assert.deepEqual(folds(), []);
  type('BotFighterDyes');
  assert.ok(groups().includes('custom'));
  box.querySelectorAll('.psub-go').find((b) => b.dataset.p === 'custom').onclick();
  assert.equal(title(), 'Кастом сервера');
  assert.equal(folds().length, 1);
  assert.deepEqual(marked(), ['BotClassKits.ini:BotFighterDyes']);

  // Условие: невыполненное названо и ведёт к своему полю; на странице, где оно стоит рядом, выполненное не повторяется.
  type('LifetimeSeconds');
  type('Перепродажа свитков');
  const row = /data-id="enchantresale".*?<\/div>(?=<div class="prow|<\/div>)/s.exec(box.innerHTML)[0];
  assert.match(row, /Требуется:.*Свитки заточки впрок/s);
  assert.match(row, /class="unmet"/);
  box.querySelectorAll('[data-goto]').find((b) => b.dataset.goto === 'enchantstock').onclick();
  assert.equal(title(), 'Поведение пешек');
  assert.deepEqual(marked(), ['enchantstock']);
  // Условия без строки в дереве открываются во «Всех ключах».
  type('Доверие к советам');
  box.querySelectorAll('[data-goto]').find((b) => b.dataset.goto === 'PhantomHunters.ini:HunterLearning').onclick();
  assert.equal(opened, 'all');
  assert.equal(byIdNode.keySearch.value, 'HunterLearning');

  // «Мои изменения»: было и стало, переход и возврат одного поля.
  type('');
  openSettingsPage('my-changes');
  await renderBasic();
  assert.equal(title(), 'Мои изменения');
  assert.match(byIdNode.pnavTree.innerHTML, /data-p="my-changes"[^]*?<span class="c">2<\/span>/);
  assert.match(box.innerHTML, /Запас сосок у пешки[^]*>2000<[^]*>500</);
  assert.match(box.innerHTML, /Прежний ключ[^]*нет в сборке/);
  assert.equal(box.querySelectorAll('[data-chg-back]').length, 1);  // без значения сборки возвращать нечего
  const keep = 'game/Custom/PhantomHunters.ini/HunterPotionCount', gone = 'game/PhantomHunters.ini/HunterShotCount';
  Object.assign(edits, { [keep]: '1', [gone]: '700' });
  changes = { ok: true, known: true, items: changes.items.slice(1) };
  await box.querySelectorAll('[data-chg-back]')[0].onclick();
  await new Promise((r) => setTimeout(r, 5));
  assert.deepEqual(reverted, [['ct26_highfive', 'game/PhantomHunters.ini/HunterShotCount', input.changes.items[0].keys]]);
  assert.deepEqual(Object.keys(edits), [keep]);
  assert.ok(!box.innerHTML.includes('Запас сосок у пешки'));
  assert.match(box.innerHTML, /Несохранённые правки сюда не входят: 1/);
  box.querySelectorAll('[data-chg-go]')[0].onclick();
  assert.equal(title(), 'Расходники');
  // Сравнить не с чем — так и сказано, страница на месте.
  changes = { ok: true, known: false, items: [] };
  openSettingsPage('my-changes');
  await renderBasic();
  assert.match(box.innerHTML, /Сравнить не с чем/);
  assert.deepEqual(toasts.filter(([, bad]) => bad), []);
})().catch((e) => { console.error(e); process.exit(1); });
"""


class SettingsWindowTest(unittest.TestCase):
    """Ответы Api — настоящие, от конфигов модуля фантомов во временной папке."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.p = {"id": "ct26_highfive", "type": "mobius", "server": "servers/test/server"}
        self.api = Api()
        for mock in (patch.object(paths, "HOME", self.home), patch.object(paths, "BACKUPS", self.home / "backups"),
                     patch.object(catalog, "profile", return_value=self.p), patch.object(servers, "part_process", return_value=None),
                     patch.object(population, "state", return_value={"packs": []}), patch.object(self.api, "running", return_value=None)):
            mock.start()
            self.addCleanup(mock.stop)
        config = self.home / self.p["server"] / "game/config"
        for src in (ROOT / "phantoms/core/dist/game/config").rglob("*.ini"):
            dst = config / src.relative_to(ROOT / "phantoms/core/dist/game/config")
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_bytes(src.read_bytes())
        extra = {"Custom/FakePlayers.ini": "EnableFakePlayers = True\nFakePlayerUseShots = True\n", "Player.ini": "EnableModifySkillDuration = True\nAutoLoot = False\n",
                 "Rates.ini": "RateXp = 1\nRateSp = 1\nDeathDropAmountMultiplier = 1\nSpoilDropAmountMultiplier = 1\nDropAmountMultiplierByItemId = 57,1\n",
                 "Custom/BotClassKits.ini": "BotClassDyesEnabled = True\nBotFighterDyes = 1\nBotTankDyes = 1\n",
                 "Custom/SchemeBuffer.ini": "BufferEnabled = True\n",
                 "Custom/L2HubTownFakes.ini": "TownFakesStores = True\nTownFakesMarketMemory = True\nTownFakesDensity = 100\n"}
        for name, text in extra.items():
            (config / name).write_text(text, encoding="utf-8", newline="\n")
        table = config.parent / "data/L2HubPhantoms.xml"  # таблица пешек: без неё нет строки «Пешек в мире»
        table.parent.mkdir()
        table.write_bytes((ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubPhantoms.xml").read_bytes())
        self.table = {s["id"]: s for s in TABLE["switches"]}

    def test_requirements_of_server(self):
        state = self.api.server_modes(self.p["id"])
        req = state["requires"]
        self.assertEqual([(c["id"], c["met"]) for c in req["enchantresale"]], [("hunterenchant", True), ("enchantstores", False), ("enchantstock", False)])
        self.assertEqual([c["met"] for c in req["guildtrial"]], [False, False])
        self.assertEqual(req["raidwatch"][0]["title"], self.table["raids"]["title"])
        self.assertTrue(req["fakemarket"][0]["met"])
        # Пресеты берут то же: только невыполненное и только то, чего нет в самом наборе.
        self.assertEqual(set(state["livePresets"]["requirements"]), {"guildtrial", "herald", "learningtrust", "levelpacts", "leathercommand"})
        self.assertEqual(state["livePresets"]["requirements"]["guildtrial"], ["HunterProfessionQuests", "HunterProfessionQuestTiers (2)"])

    def test_requirement_follows_config(self):
        ini = next(self.home.rglob("PhantomHunters.ini"))
        text = ini.read_text("utf-8-sig")
        text = re.sub(r"(?m)^HunterProfessionQuestTiers\s*=.*$", "HunterProfessionQuestTiers = 1, 2", text)
        text = re.sub(r"(?m)^HunterClans\s*=.*\n", "", text)  # нет ключа — действует умолчание сервера
        ini.write_text(text, encoding="utf-8", newline="\n")
        req = self.api.server_modes(self.p["id"])["requires"]
        self.assertEqual([c["met"] for c in req["guildtrial"]], [False, True])
        self.assertTrue(req["clanwarmap"][0]["met"])

    def test_either_condition_is_enough(self):
        """Каравану нужен спрос: его даёт и дефицит, и производство на заказ. Включено одно — второго не просим."""
        ini = next(self.home.rglob("PhantomHunters.ini"))
        text = ini.read_text("utf-8-sig")

        def asked(**on):
            changed = text
            for key, value in on.items():
                changed, n = re.subn(rf"(?m)^{key}\s*=.*$", f"{key} = {value}", changed)
                self.assertEqual(n, 1, key)
            ini.write_text(changed, encoding="utf-8", newline="\n")
            return [(c["id"], c["met"]) for c in self.api.server_modes(self.p["id"])["requires"].get("caravan", [])]
        self.assertEqual(asked(HunterScarcity=False, HunterCraftChain=False), [("scarcity", False)])
        self.assertEqual(asked(HunterScarcity=True, HunterCraftChain=False), [("scarcity", True)])
        self.assertEqual(asked(HunterScarcity=False, HunterCraftChain=True), [])

    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_window(self):
        schema = self.api.settings_schema(self.p["id"])
        keys = {}
        for f in schema["game"]:
            for section in f["sections"]:
                for k in section["keys"]:
                    kid = f"game/{f['file']}/{k['key']}"
                    keys[kid] = {**k, "id": kid, "file": f["file"], "part": "game"}
        changes = {"ok": True, "known": True, "items": [
            {"id": "game/PhantomHunters.ini/HunterShotCount", "title": "Запас сосок у пешки", "page": "supplies", "part": "game", "file": "PhantomHunters.ini",
             "keys": [{"key": "HunterShotCount", "before": "2000", "now": "500"}]},
            {"id": "game/PhantomHunters.ini/HunterPotionCount", "title": "Прежний ключ", "page": "supplies", "part": "game", "file": "PhantomHunters.ini",
             "keys": [{"key": "HunterPotionCount", "before": None, "now": "5"}]}]}
        data = self.home / "input.json"
        data.write_text(json.dumps({"state": self.api.server_modes(self.p["id"]), "keys": keys, "changes": changes}), encoding="utf-8")
        script = self.home / "check.js"
        script.write_text(SETUP + (paths.UI / "settings.js").read_text("utf-8") + CHECK, encoding="utf-8")
        run = subprocess.run(["node", str(script), str(data)], capture_output=True, timeout=30, encoding="utf-8")
        self.assertEqual(run.returncode, 0, run.stderr[-3000:])


class RareGroupsTest(unittest.TestCase):
    def test_folds_leave_something_on_top(self):
        """Свёртки прячут редкое, а не всю страницу."""
        folded = 0
        for page in TABLE["pages"]:
            rare = [sub for sub in page.get("subs", []) if sub.get("rare")]
            folded += len(rare)
            self.assertTrue(all(sub.get("title") for sub in rare), page["id"])
            if rare:
                self.assertLess(len(rare), len(page["subs"]), page["id"])
        self.assertGreater(folded, 10)

    def test_supplies_page(self):
        pages = {page["id"]: page for page in modes.table()["pages"]}
        keys = {row[0] for sub in pages["supplies"]["subs"] for row in sub["keys"]}
        self.assertTrue({"HunterShotCount", "HunterShotBudget", "PhantomShotCount", "PersonalCompanionPotionStock"} <= keys)


if __name__ == "__main__":
    unittest.main()
