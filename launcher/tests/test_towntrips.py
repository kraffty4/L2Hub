# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Городские визиты охотников. Действующие ветки Java на подставном инвентаре и рынке."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.guest_stub import with_guests

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def method(text, header):
    start = text.index("\t" + header)
    return text[start:text.index("\n\t}", start) + 3]


class TownTripsTest(unittest.TestCase):
    def test_inventory_stores_and_fees(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((d / "bin" / exe for d in jdks if (d / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        manager = (CORE / "PhantomHunterManager.java").read_text("utf8")
        loot = (CORE / "PhantomHunterLoot.java").read_text("utf8")
        methods = "\n".join(method(manager, header) for header in (
            "private static void rememberBag(", "private static boolean newPressure(",
            "private static boolean pressureGrew(", "private boolean reserveStoreTrip(",
            "private int freeStoreTrips(", "private boolean takeStorePlace(",
            "private int stores()", "private int stores(boolean", "private static void closeStore(",
            "private static void payTeleport(", "static boolean teleportFree(",
        ))
        source = WORLD.replace("/* методы */", methods).replace("/* порог */", method(loot, "public static boolean pressured(int"))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "PhantomHunterManager.java"
            path.write_text(with_guests(source), encoding="utf8")
            result = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], timeout=60,
                                    capture_output=True, encoding="utf8", errors="replace")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


WORLD = """
import java.util.*;
import java.util.logging.*;

class PhantomHunterManager {
    static final long STORE_DEAR_GAP = 300000;
    Map<Integer,Hunter> _hunters = new HashMap<>();
    long _storeCheckAt = -1;
    int _freeStores;
    /* методы */
    static boolean dear;
    static int plans;
    Hunter planStore(Hunter h, Player p, long now){plans++; return dear ? null : h;}

    public static void main(String[] args) {
        Player p = new Player();
        Hunter h = new Hunter();
        p.used = 26;
        p.load = 5520;
        assert newPressure(h, p);
        rememberBag(h, p);
        assert !newPressure(h, p);
        p.used++;
        p.load += 10;
        assert !newPressure(h, p);
        p.load = 6020;
        assert newPressure(h, p);

        // Старая тяжёлая экипировка не скрывает новую аварийную нехватку слотов.
        p.used = 140;
        assert newPressure(h, p);
        rememberBag(h, p);
        p.used++;
        assert !newPressure(h, p);
        p.used = 150;
        assert newPressure(h, p);
        p.used = 199;
        rememberBag(h, p);
        p.used = 200;
        assert newPressure(h, p);
        p.load = 4999;
        rememberBag(h, p);
        p.load = 5000;
        assert newPressure(h, p);
        p.load = 9999;
        rememberBag(h, p);
        p.load++;
        assert newPressure(h, p);

        // После распродажи достаточно заново пересечь порог по любому показателю.
        p.used = 170;
        p.load = 6500;
        rememberBag(h, p);
        p.used = 139;
        p.load = 4999;
        h.storeOpen = true;
        closeStore(h, p);
        assert h.bagAfterTown == 139 && h.slotsAfterTown == 139 && h.loadAfterTown == 4999;
        assert !newPressure(h, p);
        p.used++;
        assert newPressure(h, p);
        p.used--;
        p.load++;
        assert newPressure(h, p);
        // Один из прошлых лотов купили целиком, второй остался у продавца.
        h.unsold.put(2, 1);
        h.unsold.put(1, 1);
        p.used = 171;
        h.storeOpen = true;
        closeStore(h, p);
        assert h.unsold.equals(Map.of(1, 1)) : h.unsold;
        assert h.bagAfterTown == 139 && h.slotsAfterTown == 139 && h.loadAfterTown == 4999;
        p.scans = 0;

        var m = new PhantomHunterManager();
        m._hunters.put(1, h);
        h.phase = Phase.STORE;
        assert !m.reserveStoreTrip(h, p, 1);
        assert p.scans == 0;
        h.phase = Phase.TOWN;
        p.goods = false;
        assert !m.reserveStoreTrip(h, p, 2);
        p.goods = true;
        assert m.reserveStoreTrip(h, p, 2);
        assert !m.reserveStoreTrip(h, p, 2);
        h.storeTrip = true;
        h.phaseUntil = 50;
        assert !m.reserveStoreTrip(h, p, 3);
        // Срок дел наступил, охотник ещё выбирает лавку. Второй не выезжает.
        Hunter other = new Hunter();
        assert !m.reserveStoreTrip(other, p, 51);
        h.choresDone = true;
        assert !m.reserveStoreTrip(other, p, 52);
        h.phaseUntil = 80;
        assert !m.reserveStoreTrip(other, p, 53);
        assert !m.takeStorePlace(53);
        assert m.stores(true) == 1 && m.stores() == 0;
        h.phase = Phase.STORE;
        assert !m.reserveStoreTrip(other, p, 54);
        assert m.stores(true) == 1 && m.stores() == 1;
        h.phase = Phase.TOWN;
        h.storeTrip = false;
        assert m.reserveStoreTrip(other, p, 55);
        h.storeTrip = true;
        h.template = null; // вышел из мира, пока собирался открыть лавку
        assert m.reserveStoreTrip(other, p, 56);
        // Дорога съест выручку (раздел 4.240): не едет и места не занимает; пересчёт не каждый тик.
        dear = true;
        plans = 0;
        assert !m.reserveStoreTrip(other, p, 1000) && !m.reserveStoreTrip(other, p, 1000 + STORE_DEAR_GAP - 1) && plans == 1;
        assert m.takeStorePlace(1000 + STORE_DEAR_GAP - 1);
        dear = false;
        assert m.reserveStoreTrip(other, p, 1000 + STORE_DEAR_GAP) && plans == 2;
        other.storeDearUntil = 0;
        // Претендент по решению стратега занимает место раньше обычного обхода.
        assert m.takeStorePlace(57);
        assert !m.reserveStoreTrip(other, p, 57);
        PhantomHuntersConfig.HUNTER_MAX_STORES = 0;
        assert !m.reserveStoreTrip(other, p, 58);

        Logger fees = Logger.getLogger(PhantomHunterManager.class.getName() + ".fees");
        fees.setUseParentHandlers(false);
        List<LogRecord> records = new ArrayList<>();
        fees.addHandler(new Handler() {
            public void publish(LogRecord record){records.add(record);}
            public void flush(){}
            public void close(){}
        });
        fees.setLevel(Level.INFO);
        p.adena = 15000;
        p.level = 41;
        payTeleport(p);
        assert records.isEmpty() && p.adena == 0;
        fees.setLevel(Level.FINE);
        p.adena = 100;
        p.level = 40;
        payTeleport(p);
        p.level = 41;
        p.fail = true;
        payTeleport(p);
        assert records.isEmpty() && p.adena == 100;
        p.fail = false;
        payTeleport(p);
        payTeleport(p);
        assert p.adena == 0 && records.size() == 1;
        assert records.get(0).getLevel() == Level.FINE;
        assert records.get(0).getMessage().contains("paid teleport fee: 100 adena.");
    }
    static class Hunter {
        int slotsAfterTown, bagAfterTown;
        long loadAfterTown, phaseUntil, storeDearUntil;
        boolean storeTrip, choresDone;
        Phase phase;
        Player template = new Player();
        int buyItemId;
        boolean storeOpen;
        Map<Integer,Integer> unsold = new HashMap<>();
    }
    static class PhantomManager {
        static final PhantomManager INSTANCE = new PhantomManager();
        static PhantomManager getInstance(){return INSTANCE;}
        Player getPhantom(Player p){return p;}
    }
    enum Phase {TOWN, STORE}
    enum PrivateStoreType {NONE}
    record Item(int getObjectId){}
    static class ItemData {
        static ItemData getInstance(){throw new AssertionError();}
        Player getTemplate(int id){throw new AssertionError();}
    }
    static class Player {
        int used, level;
        long load, adena;
        boolean fail, goods = true;
        int scans;
        Player getInventory(){return this;}
        Item getItemByObjectId(int id){return id == 1 ? new Item(1) : null;}
        Player getSellList(){return this;}
        Player getBuyList(){throw new AssertionError();}
        int getItemCount(){return 0;}
        void clear(){}
        List<Item> getItems(){return List.of();}
        PrivateStoreType getPrivateStoreType(){return PrivateStoreType.NONE;}
        void setPrivateStoreType(PrivateStoreType type){}
        void broadcastUserInfo(){}
        boolean isSitting(){return false;}
        void standUp(){}
        int getSize(){return used;}
        int getNonQuestSize(){return used;}
        int getInventoryLimit(){return 200;}
        long getCurrentLoad(){return load;}
        int getMaxLoad(){return 10000;}
        long getAdena(){return adena;}
        int getLevel(){return level;}
        String getName(){return "Hunter";}
    }
    static class PhantomHunterOutfit {
        static boolean equipBought(Player p, int id){throw new AssertionError();}
        static List<Item> storeGoods(Player p){
            p.scans++;
            return p.goods ? List.of(new Item(1)) : List.of();
        }
    }
    static class PhantomScarcity {static void closed(Player p){throw new AssertionError();}}
    static class PhantomMarket {static boolean needsStore(Player p, Object template){return true;}}
    static class PhantomHunterLoot {
        /* порог */
    }
    enum ItemProcessType {FEE}
    static class PhantomCompat {
        static boolean reduceAdena(Player p,ItemProcessType type,long fee,Player other,boolean notify){
            if (p.fail) return false;
            p.adena -= fee;
            return true;
        }
    }
    static class PlayerConfig {static int MAX_FREE_TELEPORT_LEVEL = 40;}
    static class PhantomHuntersConfig {
        static long HUNTER_TELEPORT_FEE = 15000;
        static int HUNTER_MAX_STORES = 1;
    }
    static class LOGGER {
        static void info(String msg){throw new AssertionError(msg);}
    }
}
"""
