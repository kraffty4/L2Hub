# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Английское окно (аудит 2026-12-14, раздел «А»): выгрузка ключей для confirm() по строкам, узкие правила для wipe.py и
brain.py, проверка --lint, «Моды L2Hub» кусками, имя сезонной проверки в английском мире, язык окна для GM-шопа."""

import importlib.util
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, friendpack, gmshop, health, i18n

ROOT = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("i18n_extract", ROOT / "tools" / "i18n_extract.py")
ie = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(ie)


def js_keys(src: str) -> list[str]:
    return ie.js_keys(src)


class DialogKeys(unittest.TestCase):
    def test_confirm_text_gives_a_key_per_line_like_the_translator(self):
        src = "if (!confirm(`Бэкап от ${b.when} — в Корзину?\\n\\nОткатить базу будет нельзя.`)) return;"
        self.assertEqual(js_keys(src), ["Бэкап от {0} — в Корзину?", "Откатить базу будет нельзя."])

    def test_other_strings_with_line_breaks_stay_one_key(self):
        src = "box.textContent = `Первая строка ${x}\\nвторая строка`;"
        self.assertEqual(js_keys(src), ["Первая строка {0} вторая строка"])

    def test_real_window_dialogs_have_per_line_keys(self):
        keys = set(ie.collect())
        self.assertIn("Бэкап от {0} ({1}, {2}) — в Корзину?", keys)
        self.assertIn("Текущая база сначала сохранится бэкапом «перед откатом».", keys)
        self.assertNotIn("Откатить базу {0} к бэкапу от {1} ({2})? Текущая база сначала сохранится бэкапом «перед откатом».", keys)


class NarrowPython(unittest.TestCase):
    SRC = '''
def blocker(p):
    """Документ."""
    if p:
        return f"Сначала останови сервер: работает {p}."
    return None

def helper():
    x = "Промпт модели — не интерфейс"
    raise RuntimeError(f"Ошибка {x}")

def other():
    return "Ещё промпт"
'''

    def test_only_raise_and_named_returns(self):
        self.assertEqual(ie.py_strings(self.SRC, {"raise": {"helper"}, "return": {"blocker"}}),
                         ["Сначала останови сервер: работает {0}.", "Ошибка {0}"])
        self.assertEqual(ie.py_strings(self.SRC, {"raise": "*"}), ["Ошибка {0}"])

    def test_wipe_and_brain_messages_reach_the_dictionary_without_prompts(self):
        keys = set(ie.collect())
        for k in ("Сначала останови сервер: работает {0}.", "Заняты порты {0}: работает какой-то сервер. Сначала останови его."):
            self.assertIn(k, keys)
        brain_src = (ie.PKG / "brain.py").read_text(encoding="utf-8")
        narrow = [s for s in ie.py_strings(brain_src, ie.PY_NARROW["brain.py"]) if ie.CYR.search(s)]
        self.assertTrue(narrow)
        self.assertTrue(all(k in keys for s in narrow for k in ie.pieces(s)))
        self.assertLess(len(narrow), 15, narrow)  # сообщения _request_llm и mind_forget, без сотен строк промптов
        self.assertFalse(any(len(s) > 200 for s in narrow))

    def test_profiles_client_systems_are_keys(self):
        self.assertIn("чистый C4 от L2Solo (репак La2base.ru) и L2Solo client mod", set(ie.collect()))


class Lint(unittest.TestCase):
    def run_lint(self, src: str) -> list[str]:
        with tempfile.TemporaryDirectory() as tmp:
            ui = Path(tmp)
            (ui / "index.html").write_text("<html></html>", encoding="utf-8")
            for name in ie.JS:
                (ui / name).write_text(src if name == "app.js" else "", encoding="utf-8")
            with patch.object(ie, "UI", ui), patch.object(ie, "PKG", ui):
                return ie.lint({})

    def test_reports_adjacent_short_fragment_and_multiline_dialog(self):
        src = "\n".join([
            "const money = (n) => `${n}к`;",
            "const a = `Режим «${t}»: правок ${n}${skipped ? `, в сборке нет: ${s}` : ''}.`;",
            "const b = `~${money(x)}/ч`;",
            "const c = `сбор: ${place}, ${lead ? ', ведёт он' : ''} готово`;",
            "confirm(`Первая ${x}?\\n\\nВторая.`);",
            "const d = `${title}: ${on ? 'вкл' : 'выкл'}${tail}.`;",
        ])
        rep = self.run_lint(src)
        kinds = sorted(r.split()[0] for r in rep)
        self.assertEqual(kinds, ["вплотную", "вплотную", "диалог", "коротко", "кусок"], rep)

    def test_i18n_safe_helper_is_not_short_template_problem(self):
        src = "// i18n-safe: в английском окне без кириллицы\nconst money = (n) => `${n}к`;\nconst b = `~${money(x)}/ч`;"
        self.assertEqual(self.run_lint(src), [])

    def test_window_code_is_clean(self):
        self.assertEqual(ie.lint(ie.load()), [])


class PawnRefusals(unittest.TestCase):
    """Причины «не вышло» пишет ядро фантомов по-русски (итог решения стратега), английское окно переводит их по словарю."""
    JAVA = ROOT / "phantoms" / "core" / "java" / "org" / "l2jmobius" / "gameserver" / "managers" / "phantom"

    def test_every_plain_reason_from_the_core_is_translated(self):
        reasons = set()
        for name in ("PhantomNear", "PhantomHunterManager", "PhantomHunterParty", "PhantomHunterOutfit"):
            text = (self.JAVA / f"{name}.java").read_text(encoding="utf-8")
            text = re.sub(r"String stateForBrain\(.*?\n\t}\n", "", text, flags=re.S)  # занятие пешки — строка для мозгов, в окно не идёт
            reasons |= set(re.findall(r'\breturn "([^"\\]*[А-Яа-яЁё][^"\\]*)";', text))
            reasons |= set(re.findall(r'\bwhy\.append\("([^"\\]*[А-Яа-яЁё][^"\\]*)"\);', text))
            reasons |= set(re.findall(r'\bresult\(false, "([^"\\]*[А-Яа-яЁё][^"\\]*)"\)', text))
        self.assertGreater(len(reasons), 35)
        self.assertEqual([r for r in sorted(reasons) if i18n._find(r) is None], [])

    def test_reasons_with_numbers_and_names(self):
        for ru, en in (("рано: мобы 30-35 ур., а ты 21-го", "too early: mobs are lv. 30-35, the pawn is lv. 21"),
                       ("не хватает адены на Mithril Gloves: нужно 12к, свободно 300", "not enough adena for Mithril Gloves: needs 12k, 300 free"),
                       ("Mithril Gloves: уже надето: Elven Gloves", "Mithril Gloves: already worn: Elven Gloves"),
                       ("Dark Elf Starting · восток", "Dark Elf Starting · east")):
            self.assertEqual(i18n._find(ru), en)


class FriendReadme(unittest.TestCase):
    P = {"id": "ct26_highfive", "client": {"exe": "x"}}

    def readme(self, lang: str, kind: str) -> str:
        with patch.object(i18n, "lang", return_value=lang), patch.object(friendpack.catalog, "client_exe", return_value=Path("C:/Games/H5/system/L2.exe")), \
                patch.object(friendpack.clientsys, "is_4game", return_value=False), \
                patch.object(friendpack.catalog, "load_catalog", return_value=[{"id": "ct26_highfive", "name": "High Five"}]):
            return friendpack._readme(self.P, "10.0.0.5", "system", kind, True, True)

    def test_readme_follows_the_window_language(self):
        for kind in (*friendpack.JOIN, "internet"):
            self.assertNotRegex(self.readme("en", kind), "[А-Яа-яЁё]", kind)
        self.assertIn("\r\n   ask the host for the network name", self.readme("en", "radmin"))
        self.assertIn("\r\n   имя и пароль сети спроси у хоста.\r\n2. Распаковать архив", self.readme("ru", "radmin"))


class ModsCheck(unittest.TestCase):
    REPORT = {"running": True, "time": "2026-12-13 21:05:00", "path": "x.json", "okCount": 12,
              "checks": [{}] * 14, "bad": [{"name": "Бафы на 3 часа", "detail": "EnableModifySkillDuration выключен в Player.ini — бафы стандартной длины"},
                                           {"name": "Чемпионы", "detail": "нет NPC"}]}

    def test_parts_join_into_the_same_detail_as_before(self):
        status, title, detail, hint, parts = health.mods_check(self.REPORT)
        self.assertEqual((status, title), ("warn", "Моды L2Hub"))
        self.assertEqual(detail, "12 из 14 в порядке: Бафы на 3 часа — EnableModifySkillDuration выключен в Player.ini — бафы стандартной длины; Чемпионы — нет NPC")
        self.assertEqual(parts[:4], ["12 из 14 в порядке:", " ", "Бафы на 3 часа", " — "])
        self.assertEqual("".join(parts), detail)

    def test_all_ok_and_previous_run(self):
        r = {**self.REPORT, "bad": [], "okCount": 14, "running": False}
        self.assertEqual(health.mods_check(r), ("ok", "Моды L2Hub", "14 из 14 в порядке (в прошлом запуске, 2026-12-13 21:05:00)", "", None))


class SeasonalName(unittest.TestCase):
    def test_english_world_check_name_is_found(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "game" / "log"
            log.mkdir(parents=True)
            checks = [{"name": "Seasonal events", "ok": True, "detail": "loaded 12, none running now"}, {"name": "Champions", "ok": True}]
            (log / health.SELFTEST).write_text(json.dumps({"time": "t", "checks": checks}), encoding="utf-8")
            with patch.object(health.catalog, "server_dir", return_value=Path(tmp)), patch.object(health.servers, "part_process", return_value=None):
                self.assertEqual(health.selftest({"id": "x"})["seasonal"], "loaded 12, none running now")
            checks[0]["name"] = "Сезонные события"
            (log / health.SELFTEST).write_text(json.dumps({"time": "t", "checks": checks}), encoding="utf-8")
            with patch.object(health.catalog, "server_dir", return_value=Path(tmp)), patch.object(health.servers, "part_process", return_value=None):
                self.assertEqual(health.selftest({"id": "x"})["seasonal"], "loaded 12, none running now")


class KeyHints(unittest.TestCase):
    """«Все ключи» по-английски: у каждого русского комментария наших ini есть свежий перевод, и окно его показывает."""

    def test_module_configs_are_translated(self):
        wanted, have = ie.key_hints(ROOT / "phantoms/core/dist/game/config"), ie.load_hints()
        self.assertGreater(len(wanted), 200)
        self.assertEqual(sorted(ie.stale_hints(wanted, have)), [], "python -X utf8 tools/i18n_extract.py --keys <папки config> --todo …")
        own = {ref for folder in (ROOT / "phantoms").glob("*/dist/game/config") for ref in ie.key_hints(folder)}
        self.assertEqual(sorted(own - set(have)), [])  # у хроники текст может быть своим, перевод — один
        self.assertEqual([ref for ref, (_, en) in have.items() if ie.CYR.search(en) or not en.strip()], [])

    def test_high_five_config_hints(self):
        """Смотрим и в патчи установленного High Five. Старый перевод после правки комментария устаревает."""
        have = ie.load_hints()
        for ref in ("ChampionMonsters.ini:SuperChampionEffects", "L2HubEvents.ini:Rabbits", "L2HubEvents.ini:Race",
                    "L2HubEvents.ini:PvpLateJoin", "L2HubEvents.ini:CtFMinParticipants", "L2HubEvents.ini:DeathmatchWinnerAdena",
                    "FortSiege.ini:FortObjectives", "Olympiad.ini:OlympiadTeamsParticipants"):
            self.assertIn(ref, have)
        # Полная проверка по свежей сборке при переданном стенде. Установленный мир может быть другой версии.
        if not os.environ.get("L2HUB_TEST_SERVERS"):
            return
        servers = Path(os.environ["L2HUB_TEST_SERVERS"])
        config = servers / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/config"
        if (config / "Custom/L2HubEvents.ini").is_file():
            wanted = ie.key_hints(config)
            self.assertEqual(sorted(ie.stale_hints(wanted, have)), [])

    def test_changed_comment_asks_for_a_new_translation(self):
        have = {"A.ini:Key": [ie.hint_hash("Старый текст."), "Old text."]}
        self.assertEqual(ie.stale_hints({"A.ini:Key": "Старый  текст."}, have), {})
        self.assertEqual(ie.stale_hints({"A.ini:Key": "Новый текст.", "A.ini:Other": "Ещё."}, have), {"A.ini:Key": "Новый текст.", "A.ini:Other": "Ещё."})

    def test_merge_and_todo_round_trip(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "A.ini").write_text(f"# {'-' * 75}\n# Раздел\n# {'-' * 75}\n\n# Что это.\nKey = 1\n\n# Plain.\nOther = 2\n", encoding="utf-8")
            (root / "in.json").write_text(json.dumps({"A.ini:Key": "What it is.", "A.ini:Missing": "x", "A.ini#Раздел": "Раздел"}), encoding="utf-8")
            with patch.object(ie, "KEYS", root / "keys.js"):
                ie.update_hints([str(root)], str(root / "todo.json"), str(root / "in.json"))
                self.assertEqual(ie.load_hints(), {"A.ini:Key": [ie.hint_hash("Что это."), "What it is."]})
            self.assertEqual(json.loads((root / "todo.json").read_text("utf-8")), {"A.ini#Раздел": "Раздел"})

    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_window_shows_the_translation(self):
        js = (ie.UI / "app.js").read_text("utf-8")
        code = js[js.index("function englishHints("):js.index("async function loadSchema(")]
        check = """
const files = [{ file: 'A.ini', sections: [{ title: 'Раздел', keys: [{ key: 'Key', description: 'Что это.' }, { key: 'Own', description: 'Своё.' }] }] }];
englishHints(files, { 'A.ini:Key': ['x', 'What it is.'], 'A.ini#Раздел': ['x', 'Section'], 'B.ini:Own': ['x', 'Wrong file'] });
console.log(JSON.stringify(files[0].sections[0]));"""
        run = subprocess.run(["node", "-"], input=code + check, capture_output=True, timeout=20, encoding="utf-8")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(json.loads(run.stdout), {"title": "Section", "keys": [{"key": "Key", "description": "What it is."}, {"key": "Own", "description": "Своё."}]})
        self.assertIn("if (window.L2I18N?.lang === 'en') englishHints(FILES, window.L2_KEYS_EN || {});", js)
        # Пульт мира берёт описания своим запросом.
        self.assertIn("englishHints([...r.game, ...r.login], window.L2_KEYS_EN || {});", (ie.UI / "world.js").read_text("utf-8"))


class GmShopLanguage(unittest.TestCase):
    def test_window_language_goes_to_the_shop(self):
        a = api.Api.__new__(api.Api)
        seen = []
        with patch.object(api.catalog, "profile", return_value={"id": "ct26_highfive"}), patch.object(api.gmshop, "spec", return_value={"npc": 1}), \
                patch.object(api.Api, "running", return_value=None), \
                patch.object(api.gmshop, "state", side_effect=lambda p, lang=None: seen.append(("state", lang)) or {}), \
                patch.object(api.gmshop, "rows", side_effect=lambda p, ids, q, only, lang=None: seen.append(("rows", lang)) or {}), \
                patch.object(api.gmshop, "multiply", side_effect=lambda p, ids, f, pre, lang=None: seen.append(("multiply", lang)) or {}):
            a.gm_shop("ct26_highfive", "en")
            a.gm_shop("ct26_highfive")
            a.gm_shop_rows("ct26_highfive", [1], "", "", "en")
            a.gm_shop_multiply("ct26_highfive", [1], 2, True, "ru")
            a.gm_shop_rows("ct26_highfive", [1], "", "", "<script>")
        self.assertEqual(seen, [("state", "en"), ("state", None), ("rows", "en"), ("multiply", "ru"), ("rows", None)])

    def test_rows_and_multiply_open_the_shop_in_that_language(self):
        langs = []

        class FakeShop:
            def __init__(self, p, lang=None):
                langs.append(lang)
                raise RuntimeError("stop")

        with patch.object(gmshop, "Shop", FakeShop):
            for call in (lambda: gmshop.rows({"id": "x"}, lang="en"), lambda: gmshop.multiply({"id": "x"}, [1], 2, True, "en")):
                with self.assertRaises(RuntimeError):
                    call()
        self.assertEqual(langs, ["en", "en"])


if __name__ == "__main__":
    unittest.main()
