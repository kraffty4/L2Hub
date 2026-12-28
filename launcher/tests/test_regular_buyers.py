# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Слова покупателя после покупки, без запуска игры и внешнего сервиса."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import modes


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
PACKAGE = CORE / "java/org/l2jmobius/gameserver/managers/phantom"


def method(source, head):
    start = source.index("\t" + head)
    return source[start:source.index("\n\t}", start) + 3]


class RegularBuyersTest(unittest.TestCase):
    def test_opt_in(self):
        for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
            profile = {"id": cid, "type": "mobius"}
            with self.subTest(cid=cid), patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
                row, = [r for r in modes.switches(profile) if r.get("key") == "HunterRegularBuyers"]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"] or row["bulk"])
                self.assertEqual([(p["id"], s.get("title")) for p in modes.pages(profile)
                                  for s in p["subs"] if row["id"] in s.get("ids", [])], [("hunters", "Торговля")])
                for mode in modes.table()["modes"]:
                    self.assertNotIn(row["id"], modes._mode_switches(profile, mode))
                with patch.object(modes, "_save") as save:
                    modes.set_switch(profile, row["id"], True)
                    save.assert_called_once_with(profile, [
                        {"part": "game", "file": "PhantomHunters.ini", "key": "HunterRegularBuyers", "value": "True"}
                    ])

    def test_only_after_sale(self):
        roots = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            roots.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((d / "bin" / exe for d in roots if (d / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        talk = (PACKAGE / "PhantomRegularBuyer.java").read_text(encoding="utf8")
        stock = (PACKAGE / "PhantomScrollStock.java").read_text(encoding="utf8")
        manager = (PACKAGE / "PhantomHunterManager.java").read_text(encoding="utf8")
        source = WORLD.replace("/* shop */", method(manager, "private void shop("))
        source = source.replace("/* read */", "\n".join(method(stock, head) for head in (
            "enum Intent", "private static Stock read(", "static Intent intent(")))
        source += "\n" + talk[talk.index("final class PhantomRegularBuyer"):]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "ShopTest.java"
            path.write_bytes(source.encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


# Результат покупки, клиент, инвентарь и отправка сообщения подменены. Основные ветки shop и класс покупателя настоящие.
WORLD = """
import java.util.*;
import java.util.logging.Logger;

class ShopTest {
    final Logger LOGGER=Logger.getAnonymousLogger();
    int SHOP_REACH=120;
    void backToHunt(Hunter h,Player p){}
    boolean runRoute(Player p,Location a){return false;}
    void runTo(Player p,Location a){}
    boolean canResell(Hunter h,Player p,long now){return false;}
    boolean takeStorePlace(long t){return false;}
    boolean goToStore(Hunter h,Player p,PhantomStoreTrip trip){return false;}
    PhantomStoreTrip planStore(Hunter h,Player p,long now){return null;}
    record PhantomStoreTrip(){}
    boolean inNearTest(Hunter h){return false;}
    /* shop */
    static class Hunter {
        PhantomRegularBuyer regularBuyer;
        PhantomMarket.Offer shop;
        boolean choresDone, storeTrip, wantStore;
        long phaseUntil, shopUntil=Long.MAX_VALUE;
    }

    final Player buyer = new Player(1);
    final Hunter h = new Hunter();
    void visit(Player seller,long t,boolean scroll,boolean success){
        PhantomMarket.current=seller;
        PhantomMarket.bought=success;
        h.shop=new PhantomMarket.Offer(false,"item",scroll,100,15);
        h.choresDone=false;
        shop(h,buyer,t);
        assert h.shop==null && h.choresDone;
    }
    public static void main(String[] args){
        ShopTest c=new ShopTest();
        long t=System.currentTimeMillis();
        Player s=new Player(2);
        c.visit(s,t,true,true);
        assert s.messages.isEmpty() && c.h.regularBuyer==null;
        PhantomHuntersConfig.HUNTER_REGULAR_BUYERS=true;
        c.visit(s,t,false,true);
        c.visit(s,t,true,false);
        assert s.messages.isEmpty() && c.h.regularBuyer==null;
        s.blocked=true; c.visit(s,t,true,true); s.blocked=false;
        s.silent=true; c.visit(s,t,true,true); s.silent=false;
        s.phantom=true; c.visit(s,t,true,true); s.phantom=false;
        s.offline=true; c.visit(s,t,true,true); s.offline=false;
        s.refuses=true; c.visit(s,t,true,true); s.refuses=false;
        c.buyer.muted=true; c.visit(s,t,true,true); c.buyer.muted=false;
        s.instance=1; c.visit(s,t,true,true); s.instance=0;
        assert s.messages.isEmpty();
        c.buyer.raw="50:15:2:"+(t+21600000);
        c.visit(s,t,true,true);
        assert s.messages.size()==1 && s.messages.get(0).contains("на продажу");
        ShopTest other = new ShopTest();
        other.visit(s,t+1,true,true);
        c.visit(s,t+179999,true,true);
        assert s.messages.size()==1;
        // Та же вещь, но прежняя отметка о запасе уже не относится к новой сделке.
        c.visit(s,t+180000,true,true);
        assert s.messages.size()==2 && s.messages.get(1).contains("снова к тебе за свитком");
        c.visit(s,t+3780000,true,true);
        assert !s.messages.get(2).contains("снова");
        PhantomSpeech.english=true;
        Player next=new Player(3);
        c.buyer.raw="50:15:0:"+(t+26000000);
        c.visit(next,t+4400000,true,true);
        assert next.messages.get(0).contains("spares") && !next.messages.get(0).contains("again");
        c.buyer.raw="50:25:2:"+(t+27000000);
        c.visit(next,t+4600000,true,true);
        assert next.messages.get(1).contains("back at your shop");
        c.buyer.raw="bad:record:bad:record";
        c.visit(next,t+4800000,true,true);
        assert next.messages.size()==3;
        int before=PhantomMarket.calls;
        next.broken=true;
        c.visit(next,t+5000000,true,true);
        assert PhantomMarket.calls==before+1 && c.h.choresDone && c.h.shop==null;
    }
}
record Location(int x,int y,int z){}
class Rnd {static int get(int a,int b){return a;}}
class PhantomHuntersConfig {static boolean HUNTER_REGULAR_BUYERS;}
class PhantomMarket {
    record Offer(boolean sale,String name,boolean enchant,int itemId,long price){}
    static boolean bought;
    static int calls;
    static Player current;
    static Player seller(Offer o){return current;}
    static boolean buy(Player b,Offer o){calls++;return bought;}
    static void sell(Player b,Offer o){}
}
class Item {
    int getId(){return 100;} int getObjectId(){return 50;}
    boolean isStackable(){return true;}
}
class Player {
    final int id;
    Player(int id){this.id=id;}
    int instance;
    boolean muted, offline, phantom, silent, blocked, refuses, broken;
    String raw="";
    List<String> messages=new ArrayList<>();
    int getObjectId(){return id;} String getName(){return "P";}
    int getInstanceId(){return instance;}
    boolean isOnline(){return true;} boolean isInOfflineMode(){return offline;}
    boolean isChatBanned(){return muted;} boolean isSilenceMode(int who){return silent;}
    boolean getMessageRefusal(){return refuses;} Object getClient(){return this;}
    Player getInventory(){return this;} Item getItemByItemId(int id){return new Item();}
    Player getVariables(){return this;} String getString(String k,String def){return raw;}
    int calculateDistance2D(Player s){return 0;} boolean isMoving(){return false;}
    void setRunning(){} int getX(){return 0;} int getY(){return 0;} int getZ(){return 0;}
}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return p.phantom;}
    boolean isSecret(Player p){return false;}
}
class BlockList {static boolean isBlocked(Player to,Player from){return to.blocked;}}
class PhantomSpeech {static boolean english; static boolean en(){return english;}}
class PhantomCompanionManager {
    static void whisper(Player from,Player to,String msg){
        if(to.broken)throw new IllegalStateException();
        to.messages.add(msg);
    }
}
class PhantomEnchant {static boolean isScroll(int id){return true;}}
class PhantomScrollStock {
    static final String KEY="K";
    static final int MAX_COUNT=6;
    static final long KEEP_MS=21600000;
    static boolean enabled(){return true;}
    private record Stock(List<Integer> objects,long paid,int excess,long until){}
    /* read */
}
"""
