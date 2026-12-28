# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пешка помнит, что сама позвала: готовые строки и приглашения доходят до мозгов. «Зачем звала?» — «я тебя не звала» (отчёт 2026-12-26)."""
import re
import tempfile
import time
import unittest
from pathlib import Path

try:
    from .test_party_roles import body, plain, run_java
except ImportError:
    from test_party_roles import body, plain, run_java

from l2hub import brain

WORLD = r"""
class SaidTest {
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    static String json(Player a, Player b, long now) { final StringBuilder sb = new StringBuilder(); PhantomSaid.json(sb, a, b, now); return sb.toString(); }
    public static void main(String[] args) {
        final Player pawn = new Player(1, false), live = new Player(2, true), other = new Player(3, true);
        ok(json(pawn, live, 5).isEmpty(), "ничего не говорил");
        PhantomSaid.add(pawn, live, true, "ты просишься к нему", 1000); PhantomSaid.add(pawn, live, false, "возьмёшь в пати?", 1001);
        ok(json(pawn, live, 2000).equals("\"said\":[{\"at\":1000,\"event\":true,\"text\":\"ты просишься к нему\"},{\"at\":1001,\"event\":false,\"text\":\"возьмёшь в пати?\"}],"), json(pawn, live, 2000));
        ok(json(pawn, other, 2000).isEmpty() && json(live, pawn, 2000).isEmpty(), "другому и наоборот — нет");
        ok(json(pawn, live, 1000 + 1800001).contains("возьмёшь") && json(pawn, live, 1001 + 1800001).isEmpty(), "через полчаса забыто");
        PhantomSaid.invited(pawn, other); ok(json(pawn, other, System.currentTimeMillis()).contains("приглашение в свою пати") && json(pawn, other, System.currentTimeMillis()).contains("P3"), "окно «вступить в пати?»");
        for (int i = 0; i < 9; i++) PhantomSaid.add(pawn, live, false, "строка " + i, 5000000 + i);
        ok(!json(pawn, live, 5000010).contains("строка 2") && json(pawn, live, 5000010).contains("строка 3"), "помнит шесть последних");
        PhantomSaid.add(live, pawn, false, "пешке", 1); PhantomSaid.add(pawn, live, false, " ", 1); ok(json(live, pawn, 2).isEmpty(), "только живому");
    }
}
class Player { final int id; final boolean live; Player(int id, boolean live) { this.id = id; this.live = live; } int getObjectId() { return id; } String getName() { return "P" + id; } }
class PhantomCompanionManager { static boolean living(Player p) { return p.live; } }
class FakePlayerBrain { static StringBuilder field(StringBuilder sb, String k, String v) { return sb.append('"').append(k).append("\":\"").append(v).append('"'); } }
"""


class SaidTest(unittest.TestCase):
    def test_memory(self):
        run_java(self, "SaidTest", "import java.util.*;\nimport java.util.concurrent.*;\n" + WORLD + plain(body("PhantomSaid")))

    def test_wired(self):
        """Шёпот готовой строкой, ответ без мозгов и каждое окно «вступить в пати?» запоминаются; запрос к мозгам их несёт."""
        self.assertIn("PhantomSaid.said(phantom, owner, line)", body("PhantomCompanionManager"))
        chat = body("PhantomChat")
        self.assertIn("PhantomSaid.json(sb, phantom, player, now)", chat)
        fallback = chat[chat.index("private static void fallback("):chat.index("private static void tell(")]
        self.assertIsNone(re.search(r"(?<!\w)say\(", fallback))
        for name in ("PhantomHunterManager", "PhantomClanDuels", "PhantomConsta", "PhantomMentors", "PhantomPackCall"):
            text = body(name)
            self.assertEqual(text.count("PhantomCompat.askJoinParty("), text.count("PhantomSaid.invited("), name)


class CatchUpTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.dir.cleanup)

    def service(self):
        b = brain.Brain.__new__(brain.Brain)
        b.db_path = Path(self.dir.name) / "brain.sqlite"
        b._init_db()
        return b

    def test_brain_knows(self):
        """Порядок — по времени, повтор того же не пишется дважды, без имени и времени строка не берётся."""
        b, now = self.service(), time.time()
        b._remember("Sarma", "Hero", "player", "whisper", "го")
        said = [{"at": (now - 60) * 1000, "event": True, "text": "ты просишься к нему в пати"},
                {"at": (now - 60) * 1000 + 1, "event": False, "text": "возьмёшь в пати?"}, {"at": 0, "text": "без времени"}, {"at": now * 1000, "text": " "}]
        for _ in range(2):
            b._catch_up({"fpc": "Sarma", "player": {"name": "Hero"}, "said": said})
        self.assertEqual([m["content"] for m in b._history_messages("Sarma", "Hero")], ["(в игре: ты просишься к нему в пати)", "возьмёшь в пати?", "го"])
        self.assertEqual([m["role"] for m in b._history_messages("Sarma", "Hero")], ["user", "assistant", "user"])

    def test_deed_in_the_prompt(self):
        """Кто кого позвал, сказано и в самом промпте: из одной истории модель путала стороны."""
        text = Path(brain.__file__).read_text(encoding="utf-8")
        prompt = text[text.index("def phantom_prompt("):text.index("def strategy_prompt(")]
        self.assertIn('for row in req.get("said") or [] if row.get("event")', prompt)
        self.assertIn("не путай, кто кого позвал", prompt)
        self.assertIn('if req.get("waitsInvite")', prompt)

    def test_forgotten_stays_forgotten(self):
        """«Забыть разговор» в окне: слова, которые сервер ещё помнит, в память не возвращаются."""
        b, now = self.service(), time.time()
        with b._db() as db:
            db.execute("INSERT INTO forgotten (ts, kind, fpc, player, data) VALUES (?, 'talk', 'Sarma', 'Hero', '{}')", (now - 30,))
        b._catch_up({"fpc": "Sarma", "player": {"name": "Hero"}, "said": [{"at": (now - 60) * 1000, "text": "до"}, {"at": (now - 10) * 1000, "text": "после"}]})
        self.assertEqual([m["content"] for m in b._history_messages("Sarma", "Hero")], ["после"])


if __name__ == "__main__":
    unittest.main()
