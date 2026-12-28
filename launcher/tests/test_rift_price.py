# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка расчёта за фрагменты Rift на методе из модуля, без запуска Mobius."""

import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class RiftPriceTest(unittest.TestCase):
    def test_pay_fragments(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.append(Path(os.environ["JAVA_HOME"]))
        commands = [jdk / "bin" / ("java.exe" if os.name == "nt" else "java") for jdk in jdks]
        java = next((command for command in commands if command.is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")

        source = next((ROOT / "phantoms/core/java").rglob("PhantomRift.java")).read_text(encoding="utf-8")
        start = source.index("private static boolean payFragments(")
        method = source[start:source.index("\n\t}", start) + 3]
        constants = re.findall(r"private static final int (?:FRAGMENT_ID|DEFAULT_FRAGMENT_PRICE) = \d+;", source)
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "RiftPrice.java"
            file.write_bytes(WORLD.replace("/*rift*/", "\n".join(constants + [method])).encode())
            result = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(file)],
                                    capture_output=True, encoding="utf-8", errors="replace", timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("OK", result.stdout)


WORLD = """
class RiftPrice {
    /*rift*/
    enum ItemProcessType { BUY }
    record Item(long getCount) {}
    static class Player {
        long have;
        Player(long count) { have = count; }
        Player getInventory() { return this; }
        Item getItemByItemId(int id) { return have == 0 ? null : new Item(have); }
    }
    static long quote, charged, units, unitPrice;
    static int deals, attempts;
    static boolean allow;
    static long marketPrice(int id) { return quote; }
    static class PhantomHunterOutfit {
        static long freeAdena(Player p) { return 10000; }
    }
    static class PhantomCompat {
        static int riftFragments(Player p, int type) { return 5; }
        static boolean reduceAdena(Player p, ItemProcessType t, long total, Player ref, boolean notify) {
            attempts++;
            if (allow) charged += total;
            return allow;
        }
        static void addItem(Player p, ItemProcessType t, int id, long count, Player ref) {
            assert id == FRAGMENT_ID;
            p.have += count;
        }
    }
    static class PhantomMarketMemory {
        enum Origin { PHANTOM, SYSTEM }
        static void deal(int id, long count, long price, boolean demand, double rates, Origin origin) {
            assert id == FRAGMENT_ID && demand && rates == 1 && origin == Origin.SYSTEM;
            deals++;
            units = count;
            unitPrice = price;
        }
    }
    static void purchase(long have, long market, long expectedPrice, boolean accepted) {
        Player p = new Player(have);
        allow = accepted;
        quote = market;
        attempts = deals = 0;
        charged = units = unitPrice = 0;
        boolean result = payFragments(p, 1);
        assert result == accepted && attempts == 1;
        assert charged == (accepted ? (5 - have) * expectedPrice : 0);
        assert p.have == (accepted ? 5 : have);
        assert deals == (accepted ? 1 : 0);
        assert units == (accepted ? 5 - have : 0);
        assert unitPrice == (accepted ? expectedPrice : 0) : "unit price " + unitPrice;
    }
    public static void main(String[] args) {
        purchase(2, 157, 157, true);
        purchase(4, 157, 157, true);
        purchase(0, 0, DEFAULT_FRAGMENT_PRICE, true);
        purchase(1, 157, 157, false);
        System.out.println("OK");
    }
}
"""
