# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Ожидание дел в городе. Настоящий выбор места и фрагменты тика без запущенного сервера."""
import os
import re
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import modes

from tests.guest_stub import with_guests


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"


class TownStopsTest(unittest.TestCase):
    def test_switch(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
                profile = {"id": cid, "type": "mobius"}
                row, = [r for r in modes.switches(profile) if r["id"] == "townstops"]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])
                self.assertFalse(row["bulk"])
                self.assertEqual(row["keys"], ["HunterTownStops"])
                places = [(p["id"], s["title"]) for p in modes.pages(profile)
                          for s in p["subs"] if row["id"] in s.get("ids", [])]
                self.assertEqual(places, [("hunters", "В городе")])
                with patch.object(modes, "_save") as save:
                    modes.set_switch(profile, row["id"], True)
                    save.assert_called_once_with(profile, [{"part": "game", "file": "PhantomHunters.ini",
                                                           "key": "HunterTownStops", "value": "True"}])

    def test_town(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        manager = (JAVA / "PhantomHunterManager.java").read_text("utf8")
        stops = (JAVA / "PhantomTownStop.java").read_text("utf8")
        begin = manager.index("\t\t\t\tif (hunter.townStop != null)", manager.index("private void tick("))
        wake = manager[begin:manager.index("\t\t\t\tif (hunter.entryProtected)", begin)]
        begin = manager.index("\t\tif (!hunter.choresDone)", manager.index("private void town("))
        wait = manager[begin:manager.index("\t\t\thunter.choresDone = true;", begin)]
        begin = manager.index("\t\t\tfinal boolean stocked =")
        settle = manager[begin:manager.index("\t\t\ttownTask(hunter, player, now);", begin)]
        walked, stock = re.search(r"hunter\.unsold, (walked), (.+?)\)\);", manager[begin:]).groups()
        program = (WORLD.replace("/* подъём */", wake).replace("/* ожидание */", wait)
                   .replace("/* итог похода */", settle + f"return new boolean[] {{ {walked}, {stock} }};")
                   + stops[stops.index("final class PhantomTownStop"):])
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_bytes(with_guests(program).encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


WORLD = """
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

class Check {
    static final long TOWN_TASK_TTL=60000;
    static class PhantomPackTown {enum Stage {NONE, TOWN, BACK}}
    static class PhantomPets {static boolean babies(){return false;}}
    static class PhantomPetVisit {static boolean tick(Player p,long town,long now){throw new AssertionError("питомцы выключены");}}
    static PhantomPackTown.Stage pack = PhantomPackTown.Stage.NONE;
    static class Finish {boolean ready=true;boolean allow(int id){return ready;}}
    static final Finish TOWN_FINISH = new Finish();
    static void tick(Hunter hunter, Player player, long now) {
        /* подъём */
        if (hunter.phase != Phase.TOWN) return;
        /* ожидание */
            hunter.choresDone = true;
        }
    }
    static void acceptAnswer(Hunter h, Player p, long now){}
    static void wander(Player p, int min, int max){p.wanders++;}
    static boolean inDanger(Player p){p.scans++; return p.danger;}

    static void service(Npc npc) {
        Player p = new Player();
        Hunter h = new Hunter();
        World.npcs = List.of(npc);
        tick(h, p, 0);
        assert p.to.x == 630 && p.to.y == 0;
        tick(h, p, 2000);
        assert p.moves == 1 && !p.sitting;
        p.arrive();
        tick(h, p, 6000);
        assert p.sitting;
        tick(h, p, 16000);
        assert !p.sitting && !h.choresDone && h.phaseUntil == 20000;
        TOWN_FINISH.ready=false;
        tick(h, p, 20000);
        assert !h.choresDone;
        TOWN_FINISH.ready=true;
        tick(h, p, 22000);
        assert h.choresDone && h.townStop == null && p.moves == 1;
    }

    public static void main(String[] args) {
        Player oldBag = new Player();
        PhantomTownStop.requireReload(oldBag);
        assert PhantomTownStop.needsReload(oldBag);
        assert !PhantomTownStop.needsReload(new Player());
        assert PhantomTownStop.needsReload(oldBag);
        Player p = new Player();
        Hunter h = new Hunter();
        tick(h, p, 0);
        assert p.wanders == 1 && p.moves == 0 && h.townStop == null;
        PhantomHuntersConfig.HUNTER_TOWN_STOPS = true;
        service(new Warehouse());
        service(new Merchant());
        service(new Npc("Head Blacksmith"));

        // В одном тике два игрока выбирают разные точки, хотя оба ещё у входа.
        World.npcs = List.of(new Warehouse());
        Player b = new Player();
        Hunter other = new Hunter();
        tick(h, p, 0);
        tick(other, b, 0);
        assert Math.hypot(p.to.x-b.to.x, p.to.y-b.to.y) > 300;
        p.arrive();
        b.arrive();
        tick(h, p, 6000);
        tick(other, b, 6000);
        assert p.sitting && b.sitting;
        p.combat = true;
        other.phase = Phase.HUNT;
        tick(h, p, 10000);
        tick(other, b, 10000);
        assert !p.sitting && !b.sitting;
        tick(h, p, 20000);
        assert h.choresDone;

        // Стена, выход из мирной зоны, другой этаж. Отказ только один за заход, таймер прежний.
        for (int mode=1; mode<=3; mode++) {
            PhantomCompat.mode = mode;
            p = new Player();
            h = new Hunter();
            for (int t=0; t<=20000; t+=2000) tick(h,p,t);
            assert p.scans == 1 && p.moves == 0 && !p.sitting && h.choresDone;
        }
        PhantomCompat.mode = 0;

        p = new Player();
        h = new Hunter();
        World.npcs = List.of(new Teleporter());
        tick(h,p,0);
        assert p.to != null && Math.hypot(p.to.x-800,p.to.y) >= 300;
        p.arrive();
        tick(h,p,12000);
        assert !p.sitting;
        tick(h,p,20000);

        p = new Player();
        h = new Hunter();
        tick(h,p,0);
        p.arrive();
        World.neighbor = new Player();
        World.neighbor.x = p.x;
        World.neighbor.y = p.y;
        tick(h,p,6000);
        assert !p.sitting;
        World.neighbor = null;
        tick(h,p,20000);

        // Бой, каст, опасность, перемещение и чужая посадка не прерываются.
        for (int mode=0; mode<6; mode++) {
            p = new Player();
            h = new Hunter();
            p.combat = mode==0;
            p.casting = mode==1;
            p.danger = mode==2;
            p.moving = mode==3;
            p.sitting = mode==4;
            p.teleporting = mode==5;
            tick(h,p,0);
            tick(h,p,6000);
            tick(h,p,20000);
            assert p.moves == 0 && p.sitting == (mode==4) && h.choresDone;
        }
        p = new Player();
        h = new Hunter();
        tick(h,p,0);
        p.arrive();
        tick(h,p,6000);
        assert p.sitting;
        PhantomHuntersConfig.HUNTER_TOWN_STOPS = false;
        tick(h,p,10000);
        assert !p.sitting;

        // Аугментация у кузнеца не включает остальные прогулки. Приход не требует времени на отдых.
        PhantomHuntersConfig.HUNTER_AUGMENT=true;
        World.npcs=List.of(new Npc("Blacksmith"));
        p=new Player(); h=new Hunter(); tick(h,p,0);
        assert p.moves==1 && PhantomCompat.visits==0;
        p.arrive(); tick(h,p,17000); tick(h,p,19000);
        assert PhantomCompat.payments==1 && PhantomCompat.visits==0 && !p.sitting;
        tick(h,p,20000);
        assert !h.choresDone && p.moves==2;
        p.arrive(); tick(h,p,26000);
        assert h.choresDone && PhantomCompat.visits==1;
        p=new Player(); h=new Hunter(); tick(h,p,0); tick(h,p,121000);
        assert h.choresDone && PhantomCompat.payments==1;
        p=new Player(); h=new Hunter(); tick(h,p,0);
        p.arrive(); tick(h,p,10000); p.combat=true; tick(h,p,11000);
        p.combat=false; p.arrive(); tick(h,p,15000);tick(h,p,22000);
        assert h.choresDone && PhantomCompat.payments==2 && PhantomCompat.visits==1;
        p=new Player(); h=new Hunter(); tick(h,p,0);
        PhantomHuntersConfig.HUNTER_AUGMENT=false;
        p.arrive(); tick(h,p,5000);
        assert PhantomCompat.visits==1;
        PhantomHuntersConfig.HUNTER_TOWN_ERRANDS=true;
        p=new Player(); h=new Hunter(); tick(h,p,0);
        p.arrive(); tick(h,p,121000);
        assert !h.choresDone && PhantomCompat.payments==3;
        p.arrive(); tick(h,p,130000);
        assert h.choresDone && PhantomCompat.visits==2;
        p=new Player(); h=new Hunter(); tick(h,p,0); tick(h,p,180000);
        assert h.choresDone && PhantomCompat.payments==3;
        p=new Player(); h=new Hunter(); tick(h,p,0);
        h.enemyId=1; tick(h,p,1000); h.enemyId=0; tick(h,p,4000);
        assert h.shopping!=null && PhantomCompat.trips==3;
        var job=new PhantomTownStop.Shopping(null,Map.of(),"A; sword",null,List.of("bought Sword"));
        assert job.fulfilled();
        assert !new PhantomTownStop.Shopping(null,Map.of(),"A",null,job.receipts()).fulfilled();
        together();
        results();
    }

    // HunterTownStops вместе с походом к торговцам: сначала дела, потом остановка, к концу срока охотник стоит на ногах.
    static void together() {
        PhantomHuntersConfig.HUNTER_TOWN_STOPS=true;
        World.npcs=List.of(new Warehouse());
        int visits=PhantomCompat.visits, payments=PhantomCompat.payments, trips=PhantomCompat.trips;
        Player p=new Player(); Hunter h=new Hunter(); h.phaseUntil=40000;
        tick(h,p,0); assert p.to.x==500;
        p.arrive(); tick(h,p,4000); assert p.to.x==900 && p.wanders==0;
        p.arrive(); tick(h,p,8000);
        assert PhantomCompat.visits==visits+1 && p.moves==3 && p.wanders==0 : "после дел — остановка";
        p.arrive(); tick(h,p,14000); assert p.sitting;
        tick(h,p,35000); assert !p.sitting && !h.choresDone;
        tick(h,p,40000); assert h.choresDone && PhantomCompat.payments==payments+1 && PhantomCompat.trips==trips+1;
        // Поход занял всё отведённое время: отдыха нет, срок не продлевается.
        p=new Player(); h=new Hunter();
        tick(h,p,0); p.arrive(); tick(h,p,10000); p.arrive(); tick(h,p,21000); tick(h,p,22000);
        assert h.choresDone && p.moves==2 && !p.sitting;
        // Места для остановки нет: обычная прогулка вместо столба. То же без ключа остановок.
        for (int key=0; key<2; key++) {
            PhantomHuntersConfig.HUNTER_TOWN_STOPS=key==0;
            p=new Player(); h=new Hunter(); h.phaseUntil=40000;
            tick(h,p,0); p.arrive(); tick(h,p,4000); p.arrive(); PhantomCompat.mode=1; tick(h,p,8000); tick(h,p,10000);
            assert p.wanders>0 && p.moves==2 && !h.choresDone;
            PhantomCompat.mode=0;
        }
        PhantomHuntersConfig.HUNTER_TOWN_STOPS=true;
        // В пати остановок нет, а прогулка остаётся.
        p=new Player(); p.party=true; h=new Hunter(); tick(h,p,0);
        assert h.townStop==null && p.wanders==1;
        // Бой сорвал поход: дела не оформлены, отдых — когда всё стихло.
        visits=PhantomCompat.visits;
        p=new Player(); h=new Hunter(); h.phaseUntil=40000; tick(h,p,0);
        p.combat=true; tick(h,p,2000); assert !h.townStop.walking(2000);
        p.combat=false; p.moving=false; tick(h,p,4000);
        assert p.moves==2 && PhantomCompat.visits==visits && !h.choresDone;
        // Застрял по дороге: пересчёт с другой целью, а не конец похода. Пересчитывать нечего — конец.
        PhantomHuntersConfig.HUNTER_TOWN_STOPS=false;
        for (int spare=0; spare<2; spare++) {
            PhantomCompat.spare=spare;
            p=new Player(); h=new Hunter(); tick(h,p,0); p.moving=false;
            tick(h,p,4000); assert p.moves==1 && h.townStop.walking(4000);
            tick(h,p,6000); assert p.moves==1+spare && h.townStop.walking(6000)==(spare==1);
        }
        PhantomCompat.spare=0;
    }

    // Что остаётся после похода: сам ли сделал покупки и дела со складом. Второй раз их не делаем.
    static boolean[] after(boolean stall, boolean keeper, boolean key, String... receipts) {
        PhantomHuntersConfig.HUNTER_TOWN_WAREHOUSE=key;
        Hunter hunter=new Hunter(); Player player=new Player();
        hunter.shopping=new PhantomTownStop.Shopping(null,Map.of(),null,null,new ArrayList<>(List.of(receipts)));
        if (stall) hunter.shopping.arrived();
        if (keeper) hunter.shopping.keeper();
        return new Object() {boolean[] run() {
            /* итог похода */
        }}.run();
    }
    static void results() {
        assert Arrays.equals(after(true,false,false,"sale 5"), new boolean[]{true,true});
        assert Arrays.equals(after(true,false,true,"sale 5"), new boolean[]{true,false}) : "не дошёл до склада — до следующего визита";
        assert Arrays.equals(after(true,true,true,"sale 5"), new boolean[]{true,false});
        assert Arrays.equals(after(false,false,false,"Sword"), new boolean[]{false,true}) : "получил набор, а до лавок не дошёл: без расходников не уходит";
        assert Arrays.equals(after(false,true,true,"склад"), new boolean[]{false,false}) : "взнос второй раз не вносит";
        assert Arrays.equals(after(false,false,true), new boolean[]{false,true});
    }
    static java.util.logging.Logger LOGGER=java.util.logging.Logger.getAnonymousLogger();
}
class Rnd {static int get(int n){return 0;}}
class PhantomHuntersConfig {static boolean HUNTER_TOWN_STOPS, HUNTER_AUGMENT, HUNTER_TOWN_ERRANDS, HUNTER_TOWN_WAREHOUSE;}
enum Phase {TOWN, HUNT}
class PhantomTemplate {}
class PhantomCraftChain {static PhantomCraftChain getInstance(){return new PhantomCraftChain();}boolean visit(Player p,PhantomTemplate t,long now){return false;}}
class PhantomPlayerCrafter{static boolean visit(Player p,PhantomTemplate t,long now){return false;}}
class PhantomRequests{static PhantomRequests getInstance(){return new PhantomRequests();}boolean visit(Player p,long now){return false;}}
enum Decision {BUY, SELL}
class Choice {long at; Decision decision; String arg;}
class Hunter {
    PhantomTownStop.Shopping shopping;
    Choice townTask;
    PhantomTemplate template;
    Map<Integer,Integer> unsold = new HashMap<>();
    long lastTown, phaseUntil = 20000;
    boolean choresDone;
    int enemyId;
    Phase phase = Phase.TOWN;
    PhantomTownStop townStop;
}
class Location {
    int x,y,z;
    Location(int x,int y,int z){this.x=x; this.y=y; this.z=z;}
    int getX(){return x;}
    int getY(){return y;}
    int getZ(){return z;}
    double calculateDistance2D(Location q){return Math.hypot(x-q.x,y-q.y);}
}
class Npc extends Location {
    String title;
    Npc(String title){super(800,0,0); this.title=title;}
    boolean isSpawned(){return true;}
    Npc getTemplate(){return this;}
    String getTitle(){return title;}
}
class Warehouse extends Npc {Warehouse(){super(null);}}
class Merchant extends Npc {Merchant(){super(null);}}
class Teleporter extends Merchant {}
class Player extends Location {
    Location to;
    boolean party, moving, sitting, combat, danger, casting, teleporting;
    int wanders, moves, scans;
    Player(){super(0,0,0);}
    Player getAI(){return this;}
    void setRunning(){}
    void setIntentionMoveTo(Location loc){to=loc; moving=true; moves++;}
    void arrive(){moving=false; x=to.x; y=to.y;}
    void sitDown(){sitting=true;}
    void standUp(){sitting=false;}
    int getObjectId(){return 0;}
    int getInstanceId(){return 0;}
    boolean isInsideZone(ZoneId z){return true;}
    boolean isDead(){return false;}
    boolean isMoving(){return moving;}
    boolean isSitting(){return sitting;}
    boolean isTeleporting(){return teleporting;}
    boolean isInCombat(){return combat;}
    boolean isCastingNow(){return casting;}
    boolean isAttackingNow(){return false;}
    boolean isInStoreMode(){return false;}
    boolean isMovementDisabled(){return false;}
    boolean isInDuel(){return false;}
    boolean isInOlympiadMode(){return false;}
    boolean isInParty(){return party;}
    String getName(){return "Hunter";}
    boolean isMounted(){return false;}
}
class World {
    static List<Npc> npcs;
    static Player neighbor;
    static <T> List<T> getVisibleObjectsInRange(Location p, Class<T> type, int d){
        if (type==Npc.class) return npcs.stream().map(type::cast).toList();
        return neighbor!=null && p.calculateDistance2D(neighbor)<=d ? List.of(type.cast(neighbor)) : List.of();
    }
}
class PhantomCompat {
    static final boolean MARKET_GEAR=true;
    static int visits;
    static int payments;
    static int trips;
    static int spare;
    static PhantomTownStop.Errand townErrands(Player p, PhantomTownStop.Shopping job){
        trips++;
        return gemTrip(p);
    }
    static PhantomTownStop.Errand gemTrip(Player p){
        return new PhantomTownStop.Errand(){
            int step;
            public boolean reroute(Player who){if(spare==0)return false;step=0;return true;}
            public Location next(Player who){
                if(step++==0) return new Location(500,0,0);
                if(step==2){payments++;return new Location(900,0,0);}
                visits++;return null;
            }
        };
    }
    static int mode;
    static boolean isInTown(Player p){return true;}
    static boolean canMoveToTarget(GeoEngine geo,int... coords){return mode!=1;}
}
class GeoEngine {
    static GeoEngine getInstance(){return new GeoEngine();}
    int getHeight(int x,int y,int z){return PhantomCompat.mode==3 ? 1200 : 0;}
}
enum ZoneId {PEACE}
class PeaceZone {}
class ZoneManager {
    static ZoneManager getInstance(){return new ZoneManager();}
    PeaceZone getZone(int x,int y,int z,Class<PeaceZone> type){return PhantomCompat.mode==2 ? null : new PeaceZone();}
}
"""
