# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Серверные скрипты могут действовать за игрока без сетевого клиента."""
from pathlib import Path
import re
import unittest

from l2hub import patching

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

PATCH = Path(__file__).resolve().parents[2] / "patches/ct26_highfive/0427-client-checks.patch"


def additions():
    return {
        Path(fp.path).stem: b"".join(line for _, _, _, lines in fp.hunks for line in lines).decode("utf8")
        for fp in patching.parse_patch(PATCH.read_bytes())
    }


class ClientChecksTest(unittest.TestCase):
    def test_handlers(self):
        changes = additions()
        expected = {"SummonItems": "canUsePetSummonItem", "RollingDice": "canRollDice",
                    "ItemAuctionLink": "canUseItemAuction", "VillageMaster": "canChangeSubclass",
                    "ChatHeroVoice": "canUseHeroVoice", "ChatShout": "canUseGlobalChat", "ChatTrade": "canUseGlobalChat"}
        self.assertEqual(set(changes), set(expected) | {"Player", "AntiFeedManager"})
        for handler, method in expected.items():
            expr = f".clientAllows(client -> client.getFloodProtectors().{method}())"
            self.assertEqual(changes[handler].count(expr), 3 if handler == "VillageMaster" else 1)
        for chat in ("ChatShout", "ChatTrade"):
            self.assertIn("!activeChar.isGM() && !activeChar.clientAllows", changes[chat])
        self.assertIn("!targetPlayer.clientAllows(client -> !client.isDetached())", changes["AntiFeedManager"])

    def test_client_snapshot(self):
        changes = additions()
        summon = re.search(r"player\.clientAllows\(.*?canUsePetSummonItem\(\)\)", changes["SummonItems"])[0]
        player = changes["Player"]
        start = player.index("public boolean clientAllows(")
        method = player[start:player.index("}", start) + 1]
        run_java(self, CHECK.replace("/* METHOD */", method).replace("/* SUMMON */", summon))


CHECK = r"""
class Check {
    static boolean allowed(Player player){return /* SUMMON */;}
    public static void main(String[] args){
        Player p=new Player();
        assert !allowed(p) && p.requests==1;
        GameClient client=new GameClient();
        p.current=client;
        assert !allowed(p) && p.requests==2 && client.calls==1;
        client.allow=true;
        p.current=client;
        assert allowed(p) && p.requests==3 && client.calls==2;
        assert !allowed(p) && p.requests==4 && client.calls==2;
    }
}
class Player {
    GameClient current;int requests;
    GameClient getClient(){
        requests++;
        GameClient result=current;
        current=null;
        return result;
    }
    /* METHOD */
}
class GameClient {
    int calls; boolean allow;
    GameClient getFloodProtectors(){return this;}
    boolean canUsePetSummonItem(){calls++;return allow;}
}
"""
