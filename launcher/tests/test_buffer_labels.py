# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Конечный список баффера. Умение с чужим именем или номером сохраняет своё название."""
import re
import unittest
from collections import defaultdict

from l2hub.patching import parse_patch
from tests.test_hunter_market_chat import ROOT, run_java, source

MODULE = ROOT / "phantoms"
TABLE = MODULE / "core/dist/game/data/L2HubBuffNames.properties"
CHRONICLES = ("ct26_highfive", "interlude", "epilogue")


class BufferLabels(unittest.TestCase):
    def test_table(self):
        names = {}
        by_id = defaultdict(set)
        for row in TABLE.read_text(encoding="utf-8").splitlines():
            if not row or row.startswith("#"):
                continue
            self.assertRegex(row, r"^\d+\.(?:[a-zA-Z0-9'-]|\\ )+=[А-ЯЁа-яё][^<>&=\\\t]*$")
            key, ru = row.split("=")
            number, en = key.replace("\\ ", " ").split(".", 1)
            pair = int(number), en
            self.assertNotIn(pair, names)
            names[pair] = ru
            by_id[int(number)].add(ru)
        self.assertEqual(len(by_id), 105)
        self.assertEqual(len(names), 110)
        self.assertTrue(all(len(labels) == 1 for labels in by_id.values()))
        self.assertEqual(names[1363, "Chant of Victory"], "Напев Победы")
        self.assertEqual(names[365, "Dance of Siren"], names[365, "Siren's Dance"])

    def test_menus(self):
        self.assertEqual(source("BufferSets").count("escape(PhantomBuffNames.display("), 2)
        board = MODULE / "epilogue/dist/game/data/scripts/handlers/bypass/communityboard/L2HubBufferSchemes.java"
        self.assertEqual(board.read_text(encoding="utf-8").count("escape(PhantomBuffNames.display("), 2)
        for cid in CHRONICLES:
            with self.subTest(cid=cid):
                patch = ROOT / "patches" / cid / "0813-buffer-skill-labels.patch"
                paths = {part.path for part in parse_patch(patch.read_bytes())}
                self.assertTrue(any(p.endswith("/SchemeBuffer.java") for p in paths))
                self.assertTrue(any("/lang/ru/data/html/merchant/" in p for p in paths))
                self.assertEqual(any(p.endswith("/L2HubBoard.java") for p in paths), cid == "epilogue")
                added = "\n".join(s for s in patch.read_text(encoding="utf-8").splitlines() if s.startswith("+"))
                self.assertEqual(added.count("PhantomBuffNames.display(skill)"), 2)
                self.assertIn('value="Божественное Вдохновение"', added)
                if cid == "epilogue":
                    self.assertIn("«Напев Победы»", added)
        for cid in (*CHRONICLES, "classic_tales", "ess_crow"):
            flag = "true" if cid in CHRONICLES else "false"
            self.assertIn(f"HIGH_FIVE_CLASS_NAMES = {flag};", source("Compat", cid))


class BufferLanguage(unittest.TestCase):
    def test_name_and_number(self):
        helper = re.sub(r"(?m)^(?:package |import org\.).*\n", "", source("BuffNames"))
        helper = helper.replace('Path.of("data/L2HubBuffNames.properties")', f'Path.of("{TABLE.as_posix()}")')
        imports, code = helper.split("public final class PhantomBuffNames")
        run_java(self, imports + """
class Check {
    public static void main(String[] args) {
        Skill body = new Skill(1045, "Bless the Body");
        Skill old = new Skill(1045, "Blessed Body");
        assert PhantomBuffNames.display(body).equals("Благословение Тела");
        assert PhantomBuffNames.display(old).equals("Благословение Тела");
        assert PhantomBuffNames.display(new Skill(1045, "Custom")).equals("Custom");
        assert PhantomBuffNames.display(new Skill(1048, body.getName())).equals(body.getName());
        assert PhantomBuffNames.display(new Skill(1045, null)) == null;
        L2HubWorldConfig.LANGUAGE = "en";
        assert PhantomBuffNames.display(body).equals("Bless the Body");
        assert PhantomBuffNames.display(old).equals("Blessed Body");
        L2HubWorldConfig.LANGUAGE = "ru";
        PhantomCompat.HIGH_FIVE_CLASS_NAMES = false;
        assert PhantomBuffNames.display(body).equals("Bless the Body");
    }
}
record Skill(int getId, String getName) {}
class PhantomCompat { static boolean HIGH_FIVE_CLASS_NAMES = true; }
class L2HubWorldConfig { static String LANGUAGE = "ru"; }
final class PhantomBuffNames""" + code)
