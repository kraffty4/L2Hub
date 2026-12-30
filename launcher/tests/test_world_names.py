# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мир High Five. В HTML имя подставляет клиент, в летописи оно должно остаться обычным текстом."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import servers
from l2hub.patching import apply_file, parse_patch
from tests.test_party_roles import PACKAGE, ROOT, body, method, plain, run_java

H5 = "ct26_highfive"
PATCHES = ROOT / "patches" / H5
JAVA = ROOT / "phantoms" / H5 / PACKAGE.relative_to(ROOT / "phantoms/core")
NAMES = JAVA / "PhantomWorldNames.java"


def script(name):
    """Целиком, со всеми последующими правками скрипта в серии."""
    suffix = ("/" + name + ".java").encode()
    data = None
    for path in sorted(PATCHES.glob("*.patch")):
        raw = path.read_bytes()
        if suffix in raw:
            for part in parse_patch(raw):
                if part.path.endswith(suffix.decode()):
                    data = apply_file(data, part)
    return data.decode().replace("\r\n", "\n")


class WorldNames(unittest.TestCase):
    def test_world_and_chronicle(self):
        world = script("L2HubWorldInfo")
        self.assertEqual(method(world, "private static void raidBosses(").count("PhantomWorldNames.html("), 2)
        self.assertIn("PhantomWorldNames.html(npc.getTemplate(), L2HUB_ENGLISH)", method(world, "private static void superChampions("))
        status = method(world, "private static void writeStatus(")
        self.assertNotIn("PhantomWorldNames.html(", status)
        self.assertEqual(status.count("PhantomWorldNames.text("), 2)
        self.assertEqual(world.count("PhantomWorldNames.region("), 3)
        chronicle = script("L2HubChronicle")
        self.assertEqual(method(chronicle, "private static void onKill(").count("PhantomWorldNames.text("), 4)
        self.assertIn("PhantomWorldNames.text(", method(chronicle, "private static void pollEpics("))
        self.assertIn("PhantomWorldNames.region(", method(chronicle, "private static String town("))
        self.assertNotIn("PhantomWorldNames.html(", chronicle)
        self.assertIn("PhantomWorldNames.raid(raid.boss, raid.bossName)", body("PhantomRaid"))

    def test_label_does_not_change_map_target(self):
        parts = parse_patch((PATCHES / "0818-world-labels.patch").read_bytes())
        for short, key, command in (("DropSearchBoard", "cbDropHolder.npcId", '"_bbs_npc_trace "'),
                                    ("L2HubRaids", "boss.npcId", '" map "')):
            with self.subTest(script=short):
                part, = (p for p in parts if p.path.endswith("/" + short + ".java"))
                added = b"".join(line for _, _, _, lines in part.hunks for line in lines).decode()
                self.assertIn(f"PhantomWorldNames.board({key})", added)
                self.assertIn(command + " + " + key, added)

    def test_plain_and_client_names(self):
        with tempfile.TemporaryDirectory() as directory:
            f = Path(directory) / "ClientNpcNames.properties"
            f.write_text("npc.27= Тестовый голем \nnpc.28=<tag>\nnpc.29=&@30;\n", encoding="utf-8")
            names = plain(NAMES.read_text(encoding="utf-8"))
            names = names.replace('"data/lang/ru/ClientNpcNames.properties"', json.dumps(f.as_posix()))
            run_java(self, "Labels", LABELS + names)

    def test_other_chronicles(self):
        run_java(self, "Old", """
class Old { public static void main(String[] args) {
    assert PhantomWorldNames.raid(new Creature(), "Test").equals("Test");
} }
class Creature {}
""" + plain(body("PhantomWorldNames")))

    def test_only_servers_with_our_script(self):
        with (
            tempfile.TemporaryDirectory() as directory,
            patch.object(servers.catalog, "server_dir", return_value=Path(directory)),
            patch.object(servers, "own_db", return_value=True),
            patch.object(servers, "log_file"), patch.object(servers, "part_process", return_value=None),
            patch.object(servers.gmshop, "apply"), patch.object(servers, "_wait_port_free"),
            patch.object(servers, "_spawn_part", return_value=123),
            patch.object(servers.clientsys, "sync_essence_npc_names") as sync,
        ):
            client = Path(directory) / "client"
            game = Path(directory) / "game"
            p = {"id": "test", "type": "mobius", "chronicle": H5, "ports": {"game": 1, "login": 2},
                 "client": {"path": str(client)}}
            servers._start_part(p, "game")
            (game / "data/scripts/custom/L2HubWorldInfo").mkdir(parents=True)
            servers._start_part(p, "login")
            servers._start_part(dict(p, type="bundle"), "game")
            servers._start_part(dict(p, chronicle="epilogue"), "game")
            sync.assert_not_called()
            for chronicle in (H5, "ess_crow"):
                sync.reset_mock()
                self.assertEqual(servers._start_part(dict(p, chronicle=chronicle), "game"), 123)
                sync.assert_called_once_with(client, game)
            sync.side_effect = OSError()
            with patch("builtins.print") as notice:
                self.assertEqual(servers._start_part(p, "game"), 123)
                notice.assert_called_once()


LABELS = r"""
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

class Labels {
    public static void main(String[] args) throws Exception {
        var clone = new NpcTemplate(900027, 27, "Golem", false);
        var named = new NpcTemplate(900028, 27, "Своя цель", true);
        var npc = new Npc(clone);
        assert PhantomWorldNames.html(clone, false).equals("&@27;");
        assert PhantomWorldNames.html(clone, true).equals("Golem");
        assert PhantomWorldNames.raid(npc, "Golem").equals("&@27;");
        assert PhantomWorldNames.raid(npc, "Своё имя").equals("Своё имя");
        assert PhantomWorldNames.raid(new Creature(), "Некто").equals("Некто");
        assert PhantomWorldNames.html(named, false).equals("Своя цель");
        assert PhantomWorldNames.html(new NpcTemplate(1, 0, "Нет", false), false).equals("Нет");
        assert PhantomWorldNames.text(named, false).equals("Своя цель");
        assert PhantomWorldNames.text(clone, true).equals("Golem");
        assert PhantomWorldNames.text(clone, false).equals("Тестовый голем");
        for (int id : new int[]{28, 29, 30}) {
            assert PhantomWorldNames.text(new NpcTemplate(id, id, "Other", false), false).equals("Other");
        }
        NpcNameLocalisationData.name = new String[]{"Цель по заданию", "Титул"};
        assert PhantomWorldNames.text(clone, false).equals("Цель по заданию");
        assert PhantomWorldNames.text(clone, true).equals("Golem");
        assert PhantomWorldNames.board(900027).equals("&@27;");
        assert PhantomWorldNames.board(1).equals("&@1;");
        L2HubWorldConfig.LANGUAGE = "en";
        assert PhantomWorldNames.raid(npc, "Golem").equals("Golem");
        assert PhantomWorldNames.board(900027).equals("&@900027;");
        assert PhantomWorldNames.region("Aden Castle Town", false).equals("Город Аден");
        assert PhantomWorldNames.region("Goddard Town", false).equals("Годдард");
        assert PhantomWorldNames.region("Giran Habor", false).equals("Гавань Гирана");
        assert PhantomWorldNames.region("Town of Schuttgart", false).equals("Шутгарт");
        assert PhantomWorldNames.event("FreyaCelebration", false).equals("Праздник Фреи");
        assert PhantomWorldNames.event("FreyaCelebration", true).equals("FreyaCelebration");
        assert PhantomWorldNames.event("FutureEvent", false).equals("FutureEvent");
        assert PhantomWorldNames.region(null, false) == null;
        assert PhantomWorldNames.region("New Town", false).equals("New Town");
        assert PhantomWorldNames.region("Aden Castle Town", true).equals("Aden Castle Town");
    }
}
class L2HubWorldConfig { static String LANGUAGE = "ru"; }
record NpcTemplate(int getId, int getDisplayId, String getName, boolean isUsingServerSideName) {}
class Creature {}
class Npc extends Creature {
    final NpcTemplate t;
    Npc(NpcTemplate t){this.t=t;}
    NpcTemplate getTemplate(){return t;}
}
class NpcNameLocalisationData {
    static String[] name;
    static NpcNameLocalisationData getInstance(){return new NpcNameLocalisationData();}
    String[] getLocalisation(String lang,int id){assert lang.equals("ru"); return name;}
}
class NpcData {
    static NpcData getInstance(){return new NpcData();}
    NpcTemplate getTemplate(int id){return id==900027 ? new NpcTemplate(id,27,"Golem",false) : null;}
}
"""
