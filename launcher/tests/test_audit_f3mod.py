# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27, третья волна, модуль пешек: ведущая и красный в её пати, приглашение записанного на ивент, поручения x10
(брошенные ресурсы, события с датой). Настоящие методы на маленьком мире."""
import re
import sqlite3
import unittest

try:
    from .test_free_buffs import CORE, JAVA, ROOT, java, method
except ImportError:
    from test_free_buffs import CORE, JAVA, ROOT, java, method

WORLD = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/world"


def core(name):
    return (CORE / f"Phantom{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n")


def x10(name):
    return (WORLD / f"X10{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n")


def line(source, start):
    return next(x for x in source.splitlines() if x.strip().startswith(start)) + "\n"


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class AuditModuleTest(unittest.TestCase):
    def test_leader_does_not_hunt_the_red_of_her_party(self):
        pk = core("Pk")
        java("Mates", """
import java.util.*;
class Party{}
class Player{final int id;final String name;Party party;boolean dead;Player(int i,String n){id=i;name=n;}boolean isInParty(){return party!=null;}Party getParty(){return party;}boolean isDead(){return dead;}String getName(){return name;}int getObjectId(){return id;}}
enum Phase{HUNT,TOWN}
class Hunter{Phase phase=Phase.HUNT;int enemyId;long enemySeen;boolean brawlAggressor,revenge;Object motive;}
class PhantomHunterManager{static final PhantomHunterManager I=new PhantomHunterManager();static PhantomHunterManager getInstance(){return I;}final Map<String,Hunter> _hunters=new HashMap<>();boolean isHunting(Player p){return true;}
""" + method(core("HunterManager"), "boolean engagePk(") + method(core("HunterManager"), "boolean fights(") + """
}
class PhantomPk{static final int CROWD_MAX_GAP=9;static boolean own(Player a,Player b){return false;}static boolean brave(Player a,Player b){return true;}static boolean fit(Player a,Player b,int g){return true;}
""" + method(pk, "private static boolean mates(") + method(pk, "static boolean dares(") + """
}
public class Mates{public static void main(String[] a){Player lead=new Player(1,"lead"),red=new Player(2,"red");PhantomHunterManager m=PhantomHunterManager.I;Hunter h=new Hunter();m._hunters.put("lead",h);
assert PhantomPk.dares(lead,red):"чужой красный — враг";assert m.engagePk(lead,red)&&h.enemyId==2;
lead.party=red.party=new Party();assert !PhantomPk.dares(lead,red):"вступил посреди драки — уже свой";
h.enemyId=0;assert !m.engagePk(lead,red)&&h.enemyId==0:"своей пати враг не ставится";
red.party=new Party();assert PhantomPk.dares(lead,red)&&m.engagePk(lead,red):"в другой пати — чужой";
h.enemyId=0;lead.party=red.party=null;assert m.engagePk(lead,red):"оба без пати — не своя пати";}}
""")
        self.assertIn("|| mates(hunter, pk) || (own(hunter, pk)", pk)

    def test_signed_up_pawn_leaves_the_queue_for_the_living(self):
        java("SignUp", """
import java.util.*;
class Player{boolean on,signed=true;final List<Object> gone=new ArrayList<>();boolean isOnEvent(){return on;}boolean isRegisteredOnEvent(){return signed;}int getObjectId(){return 7;}void removeListener(Object l){gone.add(l);}}
class PhantomEventBoard{static boolean works=true;static String call(String e,String what,Player p){assert e.equals("TvT")&&what.equals("CancelParticipation");if(works)p.signed=false;return "";}}
class PhantomEvents{static class Score{String event="TvT";Object listener="death";}final Map<Integer,Score> _participants=new HashMap<>(Map.of(7,new Score()));final Map<String,Integer> _runners=new HashMap<>();
""" + method(core("Events"), "boolean cancelForClanInvite(") + """
}
public class SignUp{public static void main(String[] a){Player p=new Player();PhantomEvents e=new PhantomEvents();
p.on=true;assert !e.cancelForClanInvite(p)&&p.signed:"с арены не уходит";p.on=false;
PhantomEventBoard.works=false;assert !e.cancelForClanInvite(p)&&e._participants.size()==1:"скрипт не отпустил";
PhantomEventBoard.works=true;assert e.cancelForClanInvite(p)&&!p.signed&&e._participants.isEmpty()&&p.gone.equals(List.of("death"));
assert e.cancelForClanInvite(p):"не записан — идёт";}}
""")
        invited = method(core("CompanionManager"), "public synchronized void onInvited(")
        gate = invited.index("if (hunter && !PhantomEvents.getInstance().cancelForClanInvite(phantom))")
        self.assertLess(invited.index("phantom.isDead()"), gate)  # запись снимает последней: отказать после этого уже нечему
        self.assertLess(gate, invited.index("acceptPartyJoin"))
        self.assertIn("я на ивенте, позови после", invited[gate:])
        self.assertIn('EN.put("я на ивенте, позови после", ', core("Speech"))

    def test_discarded_stack_is_not_gathering(self):
        contracts, world = x10("Contracts"), x10("World")
        java("Discard", """
import java.util.*;import java.util.concurrent.*;import java.util.logging.*;
enum ItemProcessType{LOOT,SWEEP,CRAFT,PICKUP,BUY}
class Item{final int oid,id;final long count;boolean spawned=true;Item(int o,int i,long c){oid=o;id=i;count=c;}int getObjectId(){return oid;}int getId(){return id;}long getCount(){return count;}boolean isSpawned(){return spawned;}}
class Player{}class X10Economy{static final int COIN_ITEM=9;static int change(int a,long b,int c,String d,boolean e){return 1;}static void owe(Player p,long a,int b,String c){}}
class X10PlayerTools{static void earnedAdena(Player p,long c){}static void earned(Player p,long c,int s){}}
class PhantomManager{static PhantomManager getInstance(){return null;}boolean isPhantom(Player p){return false;}}
class X10Contracts{static long got;static void obtained(Player p,ItemProcessType t,int i,long c){got+=c;}
""" + line(contracts, "private static final Set<Integer> RESOURCES") + line(contracts, "private static final Map<Integer, Discarded> DISCARDED") + "private record Discarded(Item item, int itemId, long count){}"
             + method(contracts, "static void discarded(") + method(contracts, "static boolean wasDiscarded(") + """
}
class X10World{static final Logger LOGGER=Logger.getLogger("t");static boolean enabled=true;static boolean contractsEnabled(){return true;}static List<Player> nearby(Player p){return List.of(p);}
""" + method(world, "public static void itemObtained(").replace("player.getObjectId()", "0").replace("org.l2jmobius.gameserver.managers.phantom.PhantomGuests.received(player, process, itemId, count);", "") + """
}
public class Discard{static long take(ItemProcessType how,int id,long n){X10Contracts.got=0;X10World.itemObtained(new Player(),how,id,n);return X10Contracts.got;}
public static void main(String[] a){Item coal=new Item(1,1870,400);X10Contracts.discarded(coal);
assert take(ItemProcessType.LOOT,1870,400)==400:"брошенное ещё лежит — это добыча с моба";
coal.spawned=false;assert take(ItemProcessType.LOOT,1870,400)==0:"поднял своё в пати";
assert take(ItemProcessType.LOOT,1870,400)==400:"одна стопка гасит один подбор";
for(int i=0;i<3;i++){Item again=new Item(1,1870,400);X10Contracts.discarded(again);again.spawned=false;assert take(ItemProcessType.PICKUP,1870,400)==0:"и одиночке, и сколько угодно раз";}
assert take(ItemProcessType.PICKUP,1870,3)==3:"честный дроп с земли — добыча";assert take(ItemProcessType.SWEEP,1870,5)==5;assert take(ItemProcessType.BUY,1870,5)==0;
Item burnt=new Item(2,1870,7);X10Contracts.discarded(burnt);burnt.spawned=false;X10Contracts.discarded(new Item(3,1872,1));assert take(ItemProcessType.LOOT,1870,7)==7:"стёртая с земли стопка не ест чужую добычу";}}
""")
        self.assertIn("(process != ItemProcessType.PICKUP)", method(contracts, "static void obtained("))
        self.assertIn("EventType.ON_PLAYER_ITEM_DROP, (OnPlayerItemDrop event) -> X10Contracts.discarded(event.getItem())", method(world, "static synchronized void start("))

    def test_every_event_carries_its_day(self):
        java("Source", """
class X10Contracts{static String day="2026-12-23";static String today(){return day;}}
class X10FarmEvent{static long sequence;static String eventDay;
""" + method(x10("FarmEvent"), "static void beginSequence(") + method(x10("FarmEvent"), "static String source(") + """}
public class Source{public static void main(String[] a){
    X10FarmEvent.beginSequence(41);
    String first=X10FarmEvent.source("defence");
    assert first.equals("event:2026-12-23:defence:41"):first;
    X10Contracts.day="2026-12-24";
    assert X10FarmEvent.source("defence").equals(first);
    assert X10FarmEvent.source("").equals("event:2026-12-23:41");
    assert X10FarmEvent.source("survival").equals("event:2026-12-23:survival:41");
    X10FarmEvent.beginSequence(42);
    assert X10FarmEvent.source("hunger").equals("event:2026-12-24:hunger:42");
}}
""")


class AuditEventCountTest(unittest.TestCase):
    def test_week_counts_all_five_events_once(self):
        sql = re.search(r'"(SELECT COUNT\(\*\) FROM l2hub_x10_ledger[^"]+)"', x10("Economy"))[1]
        base = sqlite3.connect(":memory:")
        base.execute("CREATE TABLE l2hub_x10_ledger(char_id, source)")
        rows = ["event:2026-12-21:40", "event:2026-12-22:defence:41", "event:2026-12-23:survival:42", "event:2026-12-23:survival:42:exp",
                "event:2026-12-27:hunger:43", "event:2026-12-27:hunger:43:exp", "event:2026-12-28:defence:44", "event:gold:40:1:1"]
        base.executemany("INSERT INTO l2hub_x10_ledger VALUES(1,?)", [(x,) for x in rows])
        self.assertEqual(base.execute(sql, (1, "event:2026-12-21", "event:2026-12-28")).fetchone()[0], 4)

    def test_wiring(self):
        for name, event in (("FarmEvent", "defence"), ("Survival", "survival"), ("Hunger", "hunger")):
            text = x10(name)
            self.assertIn(f'source("{event}")', text)
            self.assertNotIn(f'"event:{event}:"', text)
        retry = method(x10("EventPay"), "static void retry(")
        self.assertLess(retry.index("storeMe()"), retry.index("X10Contracts.refreshDailyCount(player)"))  # зачёт сразу, а не через минуту


if __name__ == "__main__":
    unittest.main()
