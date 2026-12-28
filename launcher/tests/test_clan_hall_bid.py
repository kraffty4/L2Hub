# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Остаток казны после принятой ставки и перезапуска охотников."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
HALL = "java/org/l2jmobius/gameserver/managers/phantom/PhantomClanHall.java"


class ClanHallBidTest(unittest.TestCase):
    def test_treasury_after_bid(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")

        for chronicle in ("ct26_highfive", "interlude", "epilogue"):
            with self.subTest(chronicle=chronicle), tempfile.TemporaryDirectory() as tmp:
                src = (ROOT / "phantoms" / chronicle / HALL).read_text(encoding="utf8")
                start = src.index("\tprivate static void bid(")
                end = src.index("\n\t}", start) + 3
                stub = STUB.replace("AMOUNT", "int" if chronicle == "interlude" else "long")
                path = Path(tmp) / "HallCase.java"
                path.write_bytes((stub + src[start:end] + TEST).encode())
                run = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=60)
                self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


STUB = """
import java.util.logging.Logger;
class HallCase {
    static final Logger LOGGER = Logger.getAnonymousLogger();
    static class PhantomClanHall {}
    static class PhantomClanPower { static boolean hasLiving(Clan clan) { return false; } }
    static class Inventory { static final int ADENA_ID = 57; }
    static class PhantomNews {
        static void post(String kind, String text, String author, Player leader) { news++; }
    }
    static class PhantomSpeech { static String format(String text, Object... args) { return text; } }
    static int news, writes;
    static long persisted;
    static class Item {
        long count;
        Item(long n) { count = n; }
        void updateDatabase(boolean force) { assert force; persisted = count; writes++; }
    }
    static class Stock {
        Item adena = new Item(persisted);
        long getAdena() { return adena == null ? 0 : adena.count; }
        Item getItemByItemId(int id) { assert id == 57; return adena; }
    }
    static class Clan {
        Stock stock = new Stock();
        int auction;
        int getAuctionBiddedAt() { return auction; }
        Stock getWarehouse() { return stock; }
        String getName() { return "test"; }
        String getLeaderName() { return "leader"; }
    }
    record Player(Clan clan) {}
    static class ClanHallAuction {
        int getId() { return 29; }
        int getItemId() { return 29; }
        String getItemName() { return "hall"; }
        long getStartingBid() { return 20_000_000; }
        long getEndDate() { return System.currentTimeMillis() + 86_400_000; }
        void setBid(Player leader, AMOUNT amount) {
            Clan clan = leader.clan();
            Stock stock = clan.stock;
            if (clan.auction != 0 || stock.getAdena() < amount) return;
            // Mobius при частичном расходе меняет количество только в памяти.
            stock.adena.count -= amount;
            if (stock.adena.count == 0) {
                stock.adena = null;
                persisted = 0;
            }
            clan.auction = getId();
        }
    }
    static boolean shareTaken() { return false; }
    static ClanHallAuction choose(Clan clan) { return clan.auction == 0 ? new ClanHallAuction() : null; }
"""

TEST = """
    static void play(long initial, long balance, int accepted, int saves) {
        persisted = initial;
        news = writes = 0;
        Clan c = new Clan();
        Player p = new Player(c);
        bid(c, p);
        assert c.stock.getAdena() == balance;
        c.stock = new Stock();
        assert c.stock.getAdena() == balance : "stored=" + persisted + " expected=" + balance;
        bid(c, p);
        assert c.stock.getAdena() == balance && news == accepted && writes == saves;
    }
    public static void main(String[] args) {
        play(22_000_000, 2_000_000, 1, 1);
        play(20_000_000, 0, 1, 0);
        play(17_000_000, 17_000_000, 0, 0);
    }
}
"""
