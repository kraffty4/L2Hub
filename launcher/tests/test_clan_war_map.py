# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Alt+B без сервера. Реальные методы доски, словарь и обработчик урона на тестовых игроках."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
SOURCE = next(CORE.rglob("PhantomClanBoard.java")).parent


def method(source, name):
    start = re.search(r"\t(?:private )?static String " + name + r"\(", source).start()
    return source[start:source.index("\n\t}", start) + 3] + "\n"


def nested(name):
    source = (SOURCE / (name + ".java")).read_text(encoding="utf-8")
    return "static " + source[source.index("final class " + name):]


def program():
    board = (SOURCE / "PhantomClanBoard.java").read_text(encoding="utf-8")
    constants = re.findall(r'private static final (?:String WARS|int PAGE_SIZE) = [^;]+;', board)
    methods = "".join(method(board, name) for name in ("warList", "refusal", "button", "escape"))
    return (WORLD + "\n".join(constants) + methods + nested("PhantomText")
            + nested("CombatEventPolicy") + nested("PhantomWarContacts") + SCENARIOS)


class WarMapTest(unittest.TestCase):
    def test_disabled_by_default(self):
        ini = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^HunterClanWarMap = (.+)$", ini, re.M), ["False"])
        config = next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf-8")
        self.assertIn('config.getBoolean("HunterClanWarMap", false)', config)
        self.assertIn("PhantomWarContacts.start();", (SOURCE / "PhantomManager.java").read_text(encoding="utf-8"))

    def test_war_pages(self):
        name = "java.exe" if os.name == "nt" else "java"
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.append(Path(os.environ["JAVA_HOME"]))
        for jdk in jdks:
            if not (jdk / "bin" / name).is_file() or not (jdk / "release").exists():
                continue
            version = re.search(r'JAVA_VERSION="(\d+)', (jdk / "release").read_text(encoding="utf-8"))
            if version and int(version[1]) >= 17:
                break
        else:
            self.skipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "WarTest.java"
            file.write_bytes(program().encode())
            result = subprocess.run(
                [str(jdk / "bin" / name), "-ea", "-Dfile.encoding=UTF-8", str(file)],
                timeout=60, capture_output=True, encoding="utf-8", errors="replace",
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("OK", result.stdout)


WORLD = """
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
class WarTest {
    static class L2HubWorldConfig { static String LANGUAGE="ru"; }
    static String tr(String s){return PhantomText.tr(s);}
    static class PhantomHuntersConfig {
        static boolean HUNTER_CLAN_WAR_MAP;
        static Runnable reload;
        static void onWarMapChange(Runnable r){reload=r; r.run();}
    }
    static class PhantomCompat {
        static String WIDE_BUTTON_BACK="L2UI_CT1.Button_DF_Down", WIDE_BUTTON_FORE="L2UI_CT1.Button_DF";
        static String BUTTON_BACK=WIDE_BUTTON_BACK, BUTTON_FORE=WIDE_BUTTON_FORE;
        static boolean atWar(Clan a,Clan b){return warDeclaredBy(a,b) && warDeclaredBy(b,a);}
        static boolean warDeclaredBy(Clan a,Clan b){return a.wars.contains(b);}
    }
    static class PhantomClanWars {
        static boolean eligible(Clan c){return true;}
        static String requirements(){return "";}
    }
    static class PhantomHunterClans { static boolean isHunterClan(Clan c){return c.id==1;} }
    static class ClanAccess { static int WAR_DECLARATION; }
    static class ClanTable {
        static ClanTable table=new ClanTable();
        Clan getClan(int id){return clans.stream().filter(c -> c.id==id).findFirst().orElse(null);}
        static ClanTable getInstance(){return table;}
        List<Clan> clans=new ArrayList<>();
        List<Clan> getClans(){return clans;}
    }
    static class Clan {
        int id;
        Set<Clan> wars=new HashSet<>();
        List<Player> team=new ArrayList<>();
        Clan(int id){this.id=id; ClanTable.table.clans.add(this);}
        int getId(){return id;} int getAllyId(){return 0;}
        int getLevel(){return 10;} String getName(){return "C<"+id+">";}
        String getLeaderName(){return "Leader";}
        int getMembersCount(){return team.size();}
        List<Player> getOnlineMembers(int ignored){return team;}
    }
    static class Player {
        Clan clan; int id, x, y, z, instance, region=1;
        boolean event, dead, offline;
        Player(int id,Clan clan){this.id=id; this.clan=clan; if(clan!=null) clan.team.add(this);}
        Clan getClan(){return clan;} int getClanId(){return clan.id;}
        int getObjectId(){return id;} int getInstanceId(){return instance;}
        int getX(){return x;} int getY(){return y;} int getZ(){return z;}
        boolean isOnline(){return !offline;} boolean isAlikeDead(){return dead;}
        boolean isTeleporting(){return false;} boolean isInOlympiadMode(){return false;}
        boolean isInDuel(){return false;} boolean isOnEvent(){return event;}
        boolean hasAccess(int ignored){return true;}
    }
    record Summon(Player getOwner) {}
    static class MapRegionData {
        static MapRegionData getInstance(){return new MapRegionData();}
        int getMapRegionLocId(Player p){return p.region;}
        String getClosestTownName(Player p){return "Aden Castle Town";}
    }
    record OnCreatureDamageReceived(Object getAttacker, Object getTarget,
                                    double getDamage, boolean isDamageOverTime) {}
    enum EventType { ON_CREATURE_DAMAGE_RECEIVED }
    record ConsumerEventListener(Containers c, EventType t, Consumer<OnCreatureDamageReceived> call, Object owner) {}
    static class Containers {
        static ConsumerEventListener listener;
        static Containers Players(){return new Containers();}
        void addListener(ConsumerEventListener l){assert listener==null; listener=l;}
        void removeListener(ConsumerEventListener l){assert listener==l; listener=null;}
    }
"""

SCENARIOS = """
    static String status(Clan clan,long time){return new PhantomWarContacts(time).describe(clan);}
    static void pages(String ru,String en){
        for(String lang:List.of("ru","en")){
            L2HubWorldConfig.LANGUAGE=lang;
            String page=warList(new Player(123,null),"hunters",0,"");
            String label=lang.equals("ru") ? ru : en;
            assert page.contains(label+" · C&lt;2&gt; · Aden Castle Town") : page;
            assert page.contains(lang.equals("ru")?"Клан / глава":"Clan / leader");
            assert page.contains(lang.equals("ru")?"последние 10 сек.":"last 10 sec.");
            assert !page.contains("C<2>") && !page.contains(" confirm ");
        }
        L2HubWorldConfig.LANGUAGE="ru";
    }
    public static void main(String[] args) {
        Clan a=new Clan(1), b=new Clan(2);
        Player p=new Player(1,a), q=new Player(2,b);
        var hit=new OnCreatureDamageReceived(p,q,50,false);
        a.wars.add(b);
        PhantomWarContacts.start();
        assert Containers.listener==null;
        PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP=true;
        PhantomHuntersConfig.reload.run();
        PhantomHuntersConfig.reload.run();
        Containers.listener.call.accept(hit);
        assert status(a,1).isEmpty();
        b.wars.add(a);
        q.x=1200;
        pages("Один район","Same area");
        q.x=1; q.z=1488;
        pages("Один район","Same area");
        q.z=400; q.x=1199;
        pages("Рядом","Nearby");
        q.y=100;
        assert status(a,2).startsWith("Один район");
        q.instance=1;
        assert status(a,3).isEmpty();
        q.instance=0; q.y=0; q.region=2;
        assert status(a,4).startsWith("Рядом");
        q.region=1; q.x=0; q.z=0;
        PhantomWarContacts.onDamage(new OnCreatureDamageReceived(q,p,0,false),5,0);
        PhantomWarContacts.onDamage(new OnCreatureDamageReceived(q,p,5,true),6,0);
        q.event=true;
        PhantomWarContacts.onDamage(hit,7,0);
        q.event=false;
        assert status(a,8).startsWith("Рядом");
        Containers.listener.call.accept(hit);
        pages("Идёт бой","Fighting");
        assert status(b,System.currentTimeMillis()).startsWith("Идёт бой");
        q.dead=true;
        assert status(a,System.currentTimeMillis()).isEmpty();
        q.dead=false; q.offline=true;
        assert status(a,System.currentTimeMillis()).isEmpty();
        q.offline=false;
        p.instance=q.instance=1;
        assert status(a,System.currentTimeMillis()).startsWith("Рядом");
        p.instance=q.instance=0;
        Player other=new Player(3,b);
        q.x=5000;
        assert status(a,System.currentTimeMillis()).startsWith("Рядом");
        q.x=0;
        long t=System.currentTimeMillis();
        PhantomWarContacts.onDamage(new OnCreatureDamageReceived(new Summon(q),p,20,false),t,0);
        assert status(a,t+9999).startsWith("Идёт бой");
        assert status(a,t+10000).startsWith("Рядом");
        PhantomWarContacts.onDamage(hit,t+11000,0);
        b.wars.clear();
        assert status(a,t+11001).isEmpty();
        b.wars.add(a);
        var previous=Containers.listener;
        PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP=false;
        PhantomHuntersConfig.reload.run();
        assert Containers.listener==null;
        assert !warList(p,"all",0,"").contains(" · ");
        PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP=true;
        PhantomHuntersConfig.reload.run();
        previous.call.accept(hit);
        pages("Рядом","Nearby");
        Containers.listener.call.accept(hit);
        pages("Идёт бой","Fighting");
        PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP=true;
        for(int i=3;i<=45;i++){
            Clan c=new Clan(i); c.wars.add(b); b.wars.add(c);
            for(int j=0;j<10;j++) new Player(i*100+j,c);
        }
        for(String lang:List.of("ru","en")){
            L2HubWorldConfig.LANGUAGE=lang;
            String page=warList(p,"all",0,"");
            assert page.contains("_bbshubwars all 1") && page.length()<12000;
            assert page.split("Aden Castle Town",-1).length==11;
            System.out.println(lang+" chars="+page.length());
        }
        System.out.println("OK");
    }
}
"""
