# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Временные лавки охотников не пишут остатки в офлайн-торговлю High Five."""
import unittest

from tests.test_party_roles import ROOT, run_java


class OfflineMerchantTest(unittest.TestCase):
    def test_skip_phantom_before_connection(self):
        patch = ROOT / "patches/ct26_highfive/0775-offline-trader-phantoms.patch"
        rows = patch.read_text(encoding="utf8").splitlines()
        source = "\n".join(line[1:] for line in rows if line.startswith((" ", "+")) and not line.startswith("+++"))
        prologue = source[source.index("public synchronized void onTransaction("):source.index("try (Connection")]
        prologue = prologue.replace("org.l2jmobius.gameserver.managers.phantom.", "")
        run_java(self, "Check", CHECK.replace("// METHOD", prologue + "connections++;\n}"))


CHECK = r"""
class Check {
    record Player(boolean phantom){}
    static class PhantomManager { static boolean isPhantomAccount(Player p){return p.phantom();} }
    int connections;
    // METHOD
    public static void main(String[] args) {
        var c=new Check();
        for(boolean finished : new boolean[]{false,true})
            for(boolean first : new boolean[]{false,true})c.onTransaction(new Player(true),finished,first);
        assert c.connections==0;
        var p=new Player(false);
        c.onTransaction(p,false,true);
        c.onTransaction(p,false,false);
        c.onTransaction(p,true,false);
        assert c.connections==3;
    }
}
"""
