# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Q00168. Настоящие сценарии и QuestState, NPC и сумка из малого мира tools/hunter_quests."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from l2hub.patching import PatchError, apply_file, parse_patch

try:
    from .test_hunter_quests_data import ROOT, SRC, tool
except ImportError:
    from test_hunter_quests_data import ROOT, SRC, tool


QUEST = "Q00168_DeliverSupplies"
SCRIPT = f"dist/game/data/scripts/quests/{QUEST}/{QUEST}.java"
PATCH = "0802-jenna-deliver-supplies.patch"
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS", ROOT / "servers"))
CHRONICLES = ("ct26_highfive", "epilogue", "interlude")


def patched(data, change):
    # Установленная сборка бывает как до правки, так и после неё.
    try:
        return apply_file(data, change)
    except PatchError:
        clean = apply_file(data, change, reverse=True)
        return apply_file(clean, change)


class DeliverSuppliesTest(unittest.TestCase):
    def test_patches(self):
        for cid in CHRONICLES:
            with self.subTest(cid=cid):
                parts = parse_patch((ROOT / "patches" / cid / PATCH).read_bytes())
                self.assertEqual([p.path for p in parts if p.path.endswith(".java")], [SCRIPT])
                script = next(p for p in parts if p.path == SCRIPT)
                # Окружение из Java-исходников Mobius должно остаться в CRLF.
                self.assertTrue(all(line.endswith(b"\r\n") for _, _, old, new in script.hunks for line in old + new))

    def test_talk(self):
        if not (SRC / "java").is_dir():
            self.skipTest("Нужны исходники High Five, см. L2HUB_H5_DATA")
        try:
            java = tool.tool("java")
            tool.tool("javac")
        except SystemExit:
            self.skipTest("Нужен JDK в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            files = tool.world(tmp, SRC, (), {"Jenna.java": CHECK})
            stub = Path(tmp) / tool.GAME / "mechanics/script/Quest.java"
            text = stub.read_text(encoding="utf-8")
            # В Epilogue и Interlude конструктор Quest принимает и название.
            text = text.replace("public Quest(int id)", "public Quest(int id, String... name)")
            line = "giveItems(player, Inventory.ADENA_ID, count);"
            self.assertEqual(text.count(line), 1)
            stub.write_bytes(text.replace(line, "giveItems(player, Inventory.ADENA_ID, count * (rates ? JennaRate.value : 1));").encode())
            rate = stub.with_name("JennaRate.java")
            rate.write_text("package org.l2jmobius.gameserver.mechanics.script; public class JennaRate { public static int value; }", encoding="utf-8")
            files.append(rate)
            for cid in CHRONICLES:
                with self.subTest(cid=cid):
                    src = SRC if cid == "ct26_highfive" else next((SERVERS / cid).glob("L2J_Mobius_*"), None)
                    if not src or not (src / SCRIPT).is_file():
                        self.skipTest(f"Нужны исходники {cid}, см. L2HUB_TEST_SERVERS")
                    parts = parse_patch((ROOT / "patches" / cid / PATCH).read_bytes())
                    change = next(p for p in parts if p.path == SCRIPT)
                    script = patched((src / SCRIPT).read_bytes(), change)
                    # Разные пакеты, чтобы за одну компиляцию проверить все три сценария.
                    path = Path(tmp) / cid / (QUEST + ".java")
                    path.parent.mkdir()
                    package = f"package quests.{QUEST};".encode()
                    self.assertIn(package, script)
                    path.write_bytes(script.replace(package, f"package quests.{cid};".encode()))
                    files.append(path)
            classes = tool.build(tmp, [f for f in files if f.suffix == ".java"])
            for cid in CHRONICLES:
                if not (Path(tmp) / cid).exists():
                    continue
                with self.subTest(cid=cid):
                    result = subprocess.run([java, "-ea", "-cp", str(classes), "Jenna", f"quests.{cid}.{QUEST}",
                                             "htm" if cid == "interlude" else "html"],
                                            capture_output=True, encoding="utf-8", errors="replace")
                    self.assertEqual(result.returncode, 0, result.stderr)


CHECK = r"""
import org.l2jmobius.gameserver.entity.actor.*;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.*;

public class Jenna {
    public static void main(String[] args) throws Exception {
        Quest q = (Quest) Class.forName(args[0]).getConstructor().newInstance();
        ScriptManager.SCRIPTS.put(q.getName(), q);
        for (int rate : new int[]{1, 3}) {
            JennaRate.value = rate;
            for (int first : new int[]{30355, 30357}) {
                Quest.DB.clear();
                Player p = new Player(3, 31);
                Npc jenna = new Npc(30349);
                assert "30349-02.htm".equals(q.onTalk(jenna, p));
                q.onEvent("30349-03.htm", jenna, p);
                q.onTalk(new Npc(30360), p);
                q.onTalk(jenna, p);
                QuestState state = q.getQuestState(p, false);
                assert state.isCond(3);
                q.onTalk(new Npc(first), p);
                q.onTalk(new Npc(first), p);
                assert p.bag.get(1157) == 1;
                assert ("30349-07." + args[1]).equals(q.onTalk(jenna, p));
                assert state.isCond(3) && p.bag.get(1157) == 1 && !p.bag.containsKey(57);
                q.onTalk(new Npc(first == 30355 ? 30357 : 30355), p);
                assert state.isCond(4) && p.bag.get(1157) == 2;
                String page = q.onTalk(jenna, p);
                assert state.isCompleted() && p.bag.get(57) == 820L * rate : p.bag;
                for (int item = 1153; item <= 1157; item++) assert !p.bag.containsKey(item) : p.bag;
                assert ("30349-06." + args[1]).equals(page) : page;
                q.onTalk(jenna, p);
                assert p.bag.get(57) == 820L * rate;
                // Даже при рассинхронизации шага и сумки одного меча мало.
                Quest.DB.clear();
                Player shortOne = new Player(3, 31);
                QuestState started = q.getQuestState(shortOne, true);
                started.startQuest();
                started.setCond(4, true);
                shortOne.bag.put(1157, 1L);
                String refusal = q.onTalk(jenna, shortOne);
                assert ("30349-07." + args[1]).equals(refusal) : refusal;
                assert started.isCond(4) && shortOne.bag.get(1157) == 1 && !shortOne.bag.containsKey(57);
            }
        }
    }
}
"""
