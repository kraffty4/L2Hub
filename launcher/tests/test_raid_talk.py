# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Кто идёт на РБ?»: пешка знает, кто сейчас собирает рейд. Виды записей летописи: у каждого, что пишет сервер, в окне есть раздел и значок."""
import json
import re
import tempfile
import unittest
from pathlib import Path

from l2hub.worldtalk import WorldTalk

ROOT = Path(__file__).resolve().parents[2]


def hunter(name, **activity):
    return {"name": name, "level": 60, "activity": {"kind": "raid", "place": "Dion", "leader": True, "thanatos": False, **activity}}


class RaidTalk(unittest.TestCase):
    def asked(self, text, *hunters):
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "L2HubHunters.json").write_text(json.dumps({"hunters": list(hunters)}), encoding="utf-8")
            return WorldTalk(Path(tmp), {}).asked(text, 60)

    def test_who_leads(self):
        rows = [hunter("Fighter", title="Korim", bossLevel=61, stage="FIGHT"), hunter("Caller", title="Barda", bossLevel=55, stage="GATHER"), hunter("Member", title="Barda", bossLevel=55, stage="GATHER", leader=False)]
        out = self.asked("кто идёт на РБ?", *rows)
        self.assertIn("Barda (55, Dion) — ведёт Caller, ещё собирает людей; Korim (61, Dion) — ведёт Fighter, уже бьют.", out)
        self.assertNotIn("Member", out)
        self.assertEqual(self.asked("привет, как дела?", *rows), "")

    def test_secrets(self):
        # Где он — секрет, скрытых тоже нет.
        self.assertEqual(self.asked("кто идёт на рейд?", hunter("A", title="X", bossLevel=80, stage="GATHER", thanatos=True), {**hunter("B", title="Y", bossLevel=60, stage="GATHER"), "secret": True}), "")
        self.assertEqual(self.asked("кто идёт на рейд?", {"name": "C", "level": 5}), "")


class ChronicleKinds(unittest.TestCase):
    def test_every_kind_has_place(self):
        js = (ROOT / "launcher/l2hub/ui/world.js").read_text(encoding="utf-8")
        groups = js[js.index("const CHRON_KINDS"):js.index("const CHRON_MARK")]
        marks = js[js.index("const CHRON_MARK"):js.index("function chronicleView")]
        posted = set()
        for path in (ROOT / "phantoms/core/java").rglob("*.java"):
            posted |= set(re.findall(r'PhantomNews\.post\("(\w+)"', path.read_text(encoding="utf-8")))
        self.assertGreater(len(posted), 15)
        for kind in posted:
            self.assertIn(f"'{kind}'", groups, kind)
            self.assertRegex(marks, rf"\b{kind}: '", kind)


if __name__ == "__main__":
    unittest.main()
