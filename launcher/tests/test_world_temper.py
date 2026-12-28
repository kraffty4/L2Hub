# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Нрав мира»: режим — это значения обычных ключей. Проверка на копии конфигов: разница, исключения, запись, откат, «свой», и окно на заглушке страницы."""

import json
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, configs, modes, paths, population, servers, world_temper
from l2hub.api import Api

try:
    from .test_settings_search import SETUP
except ImportError:
    from test_settings_search import SETUP

ROOT = Path(__file__).resolve().parents[2]
STOCK = {
    "Player.ini": "# Магазин\r\nAltKarmaPlayerCanShop = True\r\nAltKarmaPlayerCanUseGK = False\r\n",
    "PVP.ini": "MinimumPKRequiredToDrop = 6\r\nAwardPKKillPVPPoint = False\r\n",
    "Rates.ini": "RateXp = 1\r\nKarmaRateDrop = 40\r\nKarmaRateDropItem = 50\r\n",
}


class WorldTemperTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.backups = self.home / "backups"
        self.p = {"id": "ct26_highfive", "type": "mobius", "server": "servers/test/server"}
        self.api = Api()
        for mock in (patch.object(paths, "HOME", self.home), patch.object(paths, "BACKUPS", self.backups), patch.object(catalog, "profile", return_value=self.p),
                     patch.object(servers, "part_process", return_value=None), patch.object(population, "state", return_value={"packs": []}), patch.object(self.api, "running", return_value=None)):
            mock.start()
            self.addCleanup(mock.stop)
        self.config = self.home / self.p["server"] / "game/config"
        (self.config / "Custom").mkdir(parents=True)
        text = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text("utf-8-sig")
        self.files = {"Custom/PhantomHunters.ini": text.replace("\n", "\r\n").encode(), **{name: raw.encode() for name, raw in STOCK.items()}}
        for name, raw in self.files.items():
            (self.config / name).write_bytes(raw)

    def state(self):
        return self.api.server_modes(self.p["id"]).get("worldTemper")

    def apply(self, mode, keep=(), cruel=False, before=None):
        return self.api.apply_world_temper(self.p["id"], mode, before or self.state()["current"], list(keep), cruel)

    def undo(self):
        data = self.api.server_modes(self.p["id"])["worldBuilder"]
        plan = self.api.preview_world_changes(self.p["id"], data["revision"], "restore", {})
        return self.api.confirm_world_changes(self.p["id"], plan["token"]) if plan["ok"] else plan

    def same(self):
        for name, raw in self.files.items():
            self.assertEqual((self.config / name).read_bytes(), raw, name)

    def test_nothing_is_written_until_asked(self):
        data = self.state()
        self.assertEqual([c["id"] for c in data["choices"]], ["friendly", "real", "purgatory"])
        self.assertIsNone(data["active"], "умолчания сборки — «свой»: режим никто не выбирал")
        self.assertEqual(data["restart"], ["AltKarmaPlayerCanShop", "MinimumPKRequiredToDrop", "KarmaRateDrop"])
        self.assertTrue(all(key in data["titles"] for c in data["choices"] for key in c["values"]))
        self.same()
        self.assertFalse(self.backups.exists())

    def test_every_mode_comes_and_goes(self):
        """Каждый режим узнаётся после записи, меняет только свои строки и откатывается до байта."""
        with patch.object(servers, "part_process", return_value=object()):
            for mode in ("friendly", "real", "purgatory"):
                result = self.apply(mode)
                self.assertTrue(result["ok"], result)
                self.assertEqual(self.state()["active"], mode)
                self.assertEqual(self.api.server_modes(self.p["id"])["worldBuilder"]["rollback"]["source"], "temper")
                changed = set(result["changed"])
                for name, raw in self.files.items():
                    now = (self.config / name).read_bytes()
                    self.assertEqual(now.count(b"\r\n"), raw.count(b"\r\n"))
                    lines = [a.split(b" =")[0].decode() for a, b in zip(raw.split(b"\r\n"), now.split(b"\r\n")) if a != b]
                    self.assertLessEqual(set(lines), changed, name)
                self.assertTrue(self.undo()["ok"])
                self.same()

    def test_author_decisions(self):
        def value(key):
            return modes._read(self.p, next(file for k, file, *_ in world_temper.ROWS + world_temper.CRUEL if k == key), key)
        self.apply("friendly")
        self.assertEqual([value(k) for k in ("HunterPkShare", "HunterRevenge", "HunterPkPlayers", "HunterSpotDisputes", "HunterClanWarsPlayer", "AltKarmaPlayerCanShop")], ["0", "False", "False", "False", "False", "True"])
        self.apply("real")
        self.assertEqual([value(k) for k in ("HunterPkShare", "HunterPkMax", "HunterRevenge", "HunterPkPlayers", "HunterBounties", "AltKarmaPlayerCanShop", "KarmaRateDrop")], ["3", "3", "True", "False", "True", "False", "40"])
        self.apply("purgatory")
        self.assertEqual([value(k) for k in ("HunterPkShare", "HunterPkMax", "HunterPkPlayers", "HunterClanSorties", "CaravanEnabled", "AltKarmaPlayerCanShop", "MinimumPKRequiredToDrop", "KarmaRateDrop")], ["10", "8", "True", "True", "True", "False", "6", "40"])

    def test_cruel_drop_is_a_separate_tick(self):
        self.assertFalse(self.state()["cruel"]["on"])
        self.assertIn("Чистилище", self.apply("real", cruel=True)["error"])
        self.assertNotIn("KarmaRateDrop", self.apply("purgatory")["changed"])
        self.assertCountEqual(self.apply("purgatory", cruel=True)["changed"], ["MinimumPKRequiredToDrop", "KarmaRateDrop"])
        data = self.state()
        self.assertTrue(data["cruel"]["on"])
        self.assertEqual(data["active"], "purgatory", "галка режима не меняет")
        # Галку сняли — официальное вернулось; чужое своё значение не трогаем.
        self.assertCountEqual(self.apply("purgatory")["changed"], ["MinimumPKRequiredToDrop", "KarmaRateDrop"])
        self.assertIn(b"KarmaRateDrop = 40", (self.config / "Rates.ini").read_bytes())
        (self.config / "Rates.ini").write_bytes(self.files["Rates.ini"].replace(b"KarmaRateDrop = 40", b"KarmaRateDrop = 55"))
        self.assertNotIn("KarmaRateDrop", self.apply("friendly")["changed"])

    def test_keep_and_own(self):
        result = self.apply("real", keep=["HunterPkShare", "AltKarmaPlayerCanShop"])
        self.assertTrue(result["ok"])
        self.assertFalse({"HunterPkShare", "AltKarmaPlayerCanShop"} & set(result["changed"]))
        self.assertFalse(result["restart"])
        self.assertIsNone(self.state()["active"], "оставил своё — «свой»")
        self.assertTrue(self.apply("real")["restart"])
        self.assertEqual(self.state()["active"], "real")
        ini = self.config / "Custom/PhantomHunters.ini"
        ini.write_bytes(ini.read_bytes().replace(b"HunterBrawlChance = 50", b"HunterBrawlChance = 51"))
        self.assertIsNone(self.state()["active"], "поменял ключ руками — «свой»")
        # Что режим не трогает, на отметку не влияет.
        ini.write_bytes(ini.read_bytes().replace(b"HunterBrawlChance = 51", b"HunterBrawlChance = 50").replace(b"HunterClanSorties = False", b"HunterClanSorties = True"))
        self.assertEqual(self.state()["active"], "real")

    def test_refuses_stale_and_junk(self):
        before = self.state()["current"]
        for args in (("bogus", before, [], False), ("real", {}, [], False), ("real", before, ["RateXp"], False), ("real", before, "HunterPkShare", False), ("real", before, [], 1), ("real", dict(before, HunterPkShare="5"), [], False)):
            self.assertFalse(self.api.apply_world_temper(self.p["id"], *args)["ok"], args[0])
        self.same()
        self.assertTrue(self.apply("real")["ok"])
        self.assertIn("изменились", self.apply("friendly", before=before)["error"])
        self.assertEqual(self.apply("real")["changed"], [])
        # Чужая правка после режима — откат её не затирает.
        (self.config / "Player.ini").write_bytes(b"# mine\r\n" + (self.config / "Player.ini").read_bytes())
        self.assertIn("Player.ini", self.undo()["error"])

    def test_other_builds_have_no_modes(self):
        self.p["id"] = "interlude"
        self.assertIsNone(self.state())
        self.assertFalse(self.api.apply_world_temper("interlude", "real", {}, [])["ok"])
        self.p["id"] = "ct26_highfive"
        ini = self.config / "Custom/PhantomHunters.ini"
        ini.write_bytes(ini.read_bytes().replace(b"HunterPkShare", b"OldKey"))
        self.assertIsNone(self.state(), "сборка старше ПК-нрава")

    def test_values_are_what_the_server_reads(self):
        """Ключ каждого режима есть в конфиге сборки, значения — в границах чтения; к чему режим не притронулся, сказано явно."""
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text("utf-8")
        for key, file, title, values in world_temper.ROWS:
            self.assertEqual(len(values), len(world_temper.MODES), key)
            self.assertRegex(title, r"^[А-ЯЁ]")
            if file == world_temper.HUNTERS:
                kind = "Boolean" if values[2] in ("True", "False") else "Int"
                self.assertRegex(config, rf'config\.get{kind}\("{key}"', key)
        self.assertNotRegex((ROOT / "launcher/l2hub/updates.py").read_text("utf-8"), "world_temper")

    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_window(self):
        keys = {f"game/PhantomHunters.ini/{k}": {"key": k, "value": v, "id": f"game/PhantomHunters.ini/{k}", "file": "PhantomHunters.ini", "part": "game"}
                for k, v in configs.ini_values((self.config / "Custom/PhantomHunters.ini").read_bytes()).items()}
        data = self.home / "input.json"
        data.write_text(json.dumps({"state": self.api.server_modes(self.p["id"]), "keys": keys, "changes": {"ok": True, "known": True, "items": []}}), encoding="utf-8")
        script = self.home / "check.js"
        script.write_text(SETUP + (paths.UI / "settings.js").read_text("utf-8") + CHECK, encoding="utf-8")
        run = subprocess.run(["node", str(script), str(data)], capture_output=True, timeout=30, encoding="utf-8")
        self.assertEqual(run.returncode, 0, run.stderr[-3000:])

    def test_window_words_have_english(self):
        src = (paths.UI / "settings.js").read_text("utf-8")
        block = src[src.index("const mood = {"):src.index("function drawPage(box)")]
        english = (paths.UI / "i18n/en.js").read_text("utf-8")
        words = [title for _, _, title, *_ in world_temper.ROWS + world_temper.CRUEL] + [x for m in world_temper.MODES for x in m[1:]]
        words += [w for w in re.findall(r"toast\('([^']+)'", block) + re.findall(r"'([А-ЯЁ][^'<$]+)'", block)]
        self.assertGreater(len(words), 40)
        for word in words:
            self.assertIn(json.dumps(word, ensure_ascii=False) + ":", english)


CHECK = r"""
const box = byIdNode.basic ||= node();
const press = async (name, value) => { const b = box.querySelectorAll(`[data-mood${name}]`).find((x) => value === undefined || Object.values(x.dataset)[0] === value); assert.ok(b, name + value); await b.onclick(); };
(async () => {
  kept.setPage = 'hunters';
  globalThis.nameOf = (id) => id;
  await renderBasic();
  // Строка на странице пешек: три режима и «сейчас — свой», ничего не выбрано и не записано.
  assert.match(box.innerHTML, /Нрав мира/);
  assert.match(box.innerHTML, /Сейчас<\/span> · <b>Свой/);
  assert.equal(box.querySelectorAll('[data-mood]').length, 3);
  assert.equal(box.querySelectorAll('[data-mood-apply]').length, 0);
  const sent = [];
  api.apply_world_temper = async (...a) => { sent.push(a); return { ok: true, changed: ['HunterPkShare'], gameRunning: true, restart: true }; };
  let asked = null, answer = false;
  globalThis.askModal = async (m) => { asked = m; return answer; };

  // «Реальный»: видно было и стало, магазин красным, предупреждение о перезапуске. Злого дропа тут нет.
  await press('', 'real');
  assert.match(box.innerHTML, /Пешек с ПК-нравом, %<\/span>\s*<span class="live-result changed">0 → <b>3<\/b>/);
  assert.match(box.innerHTML, /при следующем запуске/);
  assert.equal(box.querySelectorAll('[data-mood-cruel]').length, 0);
  // Передумал в окне подтверждения — ничего не ушло.
  await press('-apply');
  assert.match(asked.body, /Магазин открыт красному игроку/);
  assert.match(asked.body, /пока эти файлы не меняли/);
  assert.equal(sent.length, 0);
  // Одно оставил — в запросе исключение, в подтверждении этой строки нет.
  await press('-keep', 'AltKarmaPlayerCanShop');
  assert.ok(!/при следующем запуске/.test(box.innerHTML));
  answer = true;
  await press('-apply');
  assert.ok(!/Магазин открыт красному/.test(asked.body));
  assert.deepEqual(sent.pop(), ['ct26_highfive', 'real', input.state.worldTemper.current, ['AltKarmaPlayerCanShop'], false]);
  assert.match(toasts.at(-1)[0], /после перезапуска/);

  // «Чистилище»: галка злого дропа снята, с пометкой; включил — две строки и true в запросе.
  await press('', 'purgatory');
  assert.match(box.innerHTML, /Не как на официальном сервере/);
  assert.equal(box.querySelectorAll('[data-mood-cruel]')[0].attrs['aria-checked'], 'false');
  assert.ok(!/Шанс красного потерять вещи/.test(box.innerHTML));
  await press('-cruel');
  assert.match(box.innerHTML, /Шанс красного потерять вещи/);
  await press('-apply');
  assert.match(asked.body, /не как на официальном сервере/);
  assert.equal(sent.pop()[4], true);
  // Другой режим — галка и исключения сброшены.
  await press('', 'purgatory');
  assert.equal(box.querySelectorAll('[data-mood-cruel]')[0].attrs['aria-checked'], 'false');

  // Галка показывает, что стоит: злой дроп уже есть — «Чистилище» его не снимает, снять можно только ею.
  const data = input.state.worldTemper;
  const purgatory = data.choices.find((c) => c.id === 'purgatory');
  Object.assign(data.current, purgatory.values, data.cruel.values);
  Object.assign(purgatory.values, { MinimumPKRequiredToDrop: '6', KarmaRateDrop: '40' });
  data.cruel.on = true;
  await press('', 'purgatory');
  assert.equal(box.querySelectorAll('[data-mood-cruel]')[0].attrs['aria-checked'], 'true');
  assert.match(box.innerHTML, /Настройки уже совпадают/);
  await press('-cruel');
  assert.match(box.innerHTML, /70 → <b>40/);
  await press('', 'real');
  assert.equal(box.querySelectorAll('[data-mood-cruel]').length, 0);
  // Что включило «Чистилище», а «Реальный» не трогает, названо прямо; злой дроп сюда не попадает.
  assert.match(box.innerHTML, /Останется включённым<\/span>: <span>Вылазки кланов<\/span>, <span>Караван с грабителями<\/span><\/p>/);
  assert.ok(!/Караван с грабителями<\/b>/.test(box.innerHTML));

  // Режим включает караван, а спроса для него нет: сказано, что нужно. Оставил караван как есть — не нужно.
  data.current.CaravanEnabled = 'False';
  await press('', 'purgatory');
  assert.match(box.innerHTML, /Караван с грабителями<\/b> · <span>Требуется<\/span> <button class="w-link" data-goto="scarcity">/);
  await press('-keep', 'CaravanEnabled');
  assert.ok(!/data-goto="scarcity">[^<]*<\/button><\/p>/.test(box.innerHTML));

  // Файлы поменяли после режима: кнопки отката нет, но причина на месте.
  const world = input.state.worldBuilder;
  window.L2WorldBuilder = { lastText: () => 'последнее' };
  world.rollback = { source: 'temper', pending: false };
  await press('', 'purgatory');
  assert.equal(box.querySelectorAll('[data-mood-undo]').length, 1);
  assert.ok(!/Откат недоступен/.test(box.innerHTML));
  world.rollbackError = 'Файл PhantomHunters.ini изменился';
  await press('', 'purgatory');
  assert.equal(box.querySelectorAll('[data-mood-undo]').length, 0);
  assert.match(box.innerHTML, /Откат недоступен<\/b> · <span>Файл PhantomHunters.ini изменился/);
  world.rollback = { source: 'live', pending: false };
  await press('', 'purgatory');
  assert.ok(!/Откат недоступен/.test(box.innerHTML), 'чужой откат — не наше дело');

  // Есть несохранённые правки — сначала они.
  edits.x = '1';
  await press('-apply');
  assert.equal(sent.length, 0);
  assert.match(toasts.at(-1)[0], /Сначала сохрани/);
  delete edits.x;
  await press('-clear');
  assert.equal(box.querySelectorAll('[data-mood-apply]').length, 0);
})().catch((err) => { console.error(err); process.exit(1); });
"""

if __name__ == "__main__":
    unittest.main()