# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патилидеры пешек (docs/PHANTOMS.md, 4.233)."""
import json
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
    from .test_party_plan import core as plan
else:
    from test_hunter_market_chat import method, run_java, source
    from test_party_plan import core as plan

ROOT = Path(__file__).resolve().parents[2]


def pure():
    text = source("PackLeader")
    body = text[text.index("	static List<Integer> compose("):text.index("	// ---------- Сбор")]
    code = "record Candidate(int id, Kind kind, int warmth, double distance){}\nprivate static final int SMALLEST=3;" + body
    for old, new in (("Kind.", "PhantomPartyPlan.Kind."), ("Kind ", "PhantomPartyPlan.Kind "), ("Kind,", "PhantomPartyPlan.Kind,"), ("Kind...", "PhantomPartyPlan.Kind...")):
        code = code.replace(old, new)
    return code.replace("PhantomPartyPlan.PhantomPartyPlan.", "PhantomPartyPlan.").replace("PhantomPartyPlan.Kind.PhantomPartyPlan.Kind", "PhantomPartyPlan.Kind").replace("PhantomPartyPlan.Kind...", "PhantomPartyPlan.Kind...")


class PackLeader(unittest.TestCase):
    def test_crew(self):
        """Лекарь, танк, баффер, потом разные бойцы; своих раньше чужих; без лекаря — профет; одних саппортов не собирают."""
        run_java(self, "import java.util.*;\npublic class Check{" + plan() + pure() + """
static int ids;static Candidate c(String kind,int warmth,int far){return new Candidate(++ids,PhantomPartyPlan.Kind.valueOf(kind),warmth,far);}
static String crew(String leader,int size,boolean free,Candidate... all){var by=new HashMap<Integer,Candidate>();for(var x:all)by.put(x.id(),x);return compose(PhantomPartyPlan.Kind.valueOf(leader),List.of(all),size,free).stream().map(id->by.get(id).kind()+"/"+by.get(id).warmth()).toList().toString();}
static void is(String got,String want,String what){if(!got.equals(want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){
var many=new Candidate[]{c("MAGE",2,10),c("MAGE",2,20),c("WARRIOR",2,30),c("HEALER",2,900),c("HEALER",0,9000),c("TANK",2,50),c("BUFFER",2,60),c("SHAMAN",2,70),c("BARD",2,80),c("ARCHER",1,99)};
is(crew("WARRIOR",6,false,many),"[HEALER/0, TANK/2, SHAMAN/2, BARD/2, ARCHER/1]","полная");
is(crew("WARRIOR",6,true,many),"[HEALER/0, TANK/2, BARD/2, ARCHER/1, MAGE/2]","баффер в городе");
is(crew("TANK",4,true,many),"[HEALER/0, ARCHER/1, MAGE/2]","маленькая, ведёт танк");
is(crew("MAGE",4,false,c("BUFFER",2,5),c("WARRIOR",2,6)),"[BUFFER/2, WARRIOR/2]","лекаря нет — профет");
is(crew("WARRIOR",5,true,c("MAGE",2,5),c("MAGE",2,6),c("MAGE",2,7)),"[MAGE/2, MAGE/2]","не больше двух одинаковых");
is(crew("WARRIOR",5,true,c("HEALER",0,1)),"[]","вдвоём — не пачка");
is(crew("WARRIOR",5,true),"[]","никого");
// Перебор: не больше места, без повторов, ведущий считается.
var rnd=new Random(7);var kinds=PhantomPartyPlan.Kind.values();for(int i=0;i<20000;i++){var list=new ArrayList<Candidate>();for(int n=rnd.nextInt(12);n>0;n--)list.add(new Candidate(++ids,kinds[rnd.nextInt(kinds.length)],rnd.nextInt(3),rnd.nextInt(9999)));int size=4+rnd.nextInt(3);var r=compose(PhantomPartyPlan.Kind.WARRIOR,list,size,rnd.nextBoolean());if((r.size()+1>size)||(new HashSet<>(r).size()!=r.size())||(!r.isEmpty()&&r.size()<2))throw new AssertionError(list+" → "+r);}}}""")

    def test_leader_does_not_leave_for_junk(self):
        """Живьём 2026-12-24 пачки жили полторы минуты: ведущий уходил в город продавать хлам, и все расходились."""
        body = method("HunterManager", "private String townReason(") + method("HunterManager", "private static double lowSupplies(").replace("PhantomTemplate", "T")
        run_java(self, """class T{boolean isCautious(){return false;}boolean isReckless(){return false;}}
enum Phase{HUNT,PARTY}
class Hunter{Phase phase=Phase.HUNT;long lastTown=0,lastStoreSession=0;T template=new T();}
class Player{boolean party;boolean isInParty(){return party;}}
class PhantomEvents{static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;}}
class PhantomHeroClaim{static boolean wantsTown(Player p,T t,long now){return false;}}
class PhantomSorties{static PhantomSorties getInstance(){return new PhantomSorties();}boolean leads(Player p){return false;}}
class PhantomHunterParty{static boolean leads;static PhantomHunterParty getInstance(){return new PhantomHunterParty();}boolean isLeader(Player p){return leads;}}
class PhantomSummoner{static boolean needsCrystals(Player p){return false;}}
class PhantomHuntersConfig{static int HUNTER_TOWN_INTERVAL=60;}
class PhantomHunterOutfit{static boolean ammo,kit;static double left=1;static boolean outOfAmmo(Player p){return ammo;}static boolean kitWaiting(Player p,T t){return kit;}static double suppliesLeft(Player p){return left;}static boolean canRestock(Player p){return true;}}
public class Check{static final long TOWN_COOLDOWN=60000,TOWN_SOFT_COOLDOWN=600000,STORE_COOLDOWN=1;static final double CAUTIOUS_SUPPLIES=0.4,RECKLESS_SUPPLIES=0.1;
static boolean bag,goods;static boolean bagNeedsTown(Hunter h,Player p){return bag;}boolean reserveStoreTrip(Hunter h,Player p,long now){return goods;}
""" + body + """
static void is(String want,String got,String what){if(!java.util.Objects.equals(want,got))throw new AssertionError(what+": "+got);}
public static void main(String[] a){final Check c=new Check();final Hunter h=new Hunter();final Player p=new Player();final long now=7200000;
 bag=true;is("bag growth",c.townReason(h,p,now),"один с хламом идёт");bag=false;is("town interval",c.townReason(h,p,now),"плановый заход");goods=true;is("goods to sell",c.townReason(h,p,1200000),"лавка");
 p.party=true;is("goods to sell",c.townReason(h,p,1200000),"сам по себе решает сам");h.phase=Phase.PARTY;is(null,c.townReason(h,p,now),"рядовой пачки ради хлама не зовёт");h.phase=Phase.HUNT;PhantomHunterParty.leads=true;
 bag=true;PhantomHunterOutfit.kit=true;is(null,c.townReason(h,p,now),"ведущий доводит поход до конца");
 PhantomHunterOutfit.left=0;is("low supplies",c.townReason(h,p,now),"банки кончились — уходит и он");PhantomHunterOutfit.ammo=true;is("out of ammo",c.townReason(h,p,now),"стрел нет");}}
""")

    def test_wiring(self):
        tick = method("HunterParty", "public boolean tick(")
        self.assertLess(tick.index("PhantomPackLeader.gather(hunter, now)"), tick.index("_groups.get(id)"))
        self.assertIn("!group.pack", method("HunterParty", "public boolean hasRoom("))
        hunter = source("HunterManager")
        self.assertLess(hunter.index("PhantomPackLeader.marches(player, now)"), hunter.index("packSpot(hunter, player, now)"))
        place = method("HunterManager", "private HuntSpot packSpot(")
        self.assertIn("!PhantomPacks.deadly(player, spot)", place)
        self.assertIn("\nHunterPackLeaders = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterPackLeaders": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        self.assertEqual([s["key"] for s in table["switches"] if s["id"] == "packleaders"], ["HunterPackLeaders"])


if __name__ == "__main__":
    unittest.main()
