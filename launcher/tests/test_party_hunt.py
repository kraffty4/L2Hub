# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пачка делит мобов в живом мире (docs/PHANTOMS.md, 4.230)."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
    from .test_party_plan import core as plan
    from .test_party_targets import core
else:
    from test_hunter_market_chat import method, run_java, source
    from test_party_plan import core as plan
    from test_party_targets import core

ROOT = Path(__file__).resolve().parents[2]


class PartyHunt(unittest.TestCase):
    def test_shares_the_world(self):
        """Каждому своего, на чемпиона вместе, живой у своего моба в счёте, в паузе новых нет, не потянул один — зовут второго."""
        text = source("PartyHunt")
        code = text[text.index("final class PhantomPartyHunt"):].replace("final class PhantomPartyHunt", "static final class PhantomPartyHunt", 1)
        code = re.sub(r"(?<![\w.])(Duty|Field|Mate|Monsters)(?=[ .(>])", r"PhantomPartyPlan.\1", code)
        run_java(self, """import java.util.*;import java.util.concurrent.*;
class WorldObject{static int ids;final int id=++ids;int x;Player asPlayer(){return null;}int getObjectId(){return id;}int getX(){return x;}int getY(){return 0;}double calculateDistance2D(WorldObject o){return Math.abs(x-o.x);}}
class Player extends WorldObject{boolean dead,combat,moving,hunt,leads;PhantomPartyPlanKind kind;double hp=100,mp=100;WorldObject target;Party party;Player asPlayer(){return this;}Party getParty(){return party;}boolean isDead(){return dead;}int getInstanceId(){return 0;}WorldObject getTarget(){return target;}boolean isInCombat(){return combat;}boolean isMoving(){return moving;}int getLevel(){return 60;}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}double getCurrentMp(){return mp;}double getMaxMp(){return 100;}}
class NpcTemplate{int help;int getClanHelpRange(){return help;}}
class Monster extends WorldObject{final int npc;double hp=100;boolean champion,sleeps,calm;WorldObject victim;final NpcTemplate t=new NpcTemplate();Monster(int n,int at){npc=n;x=at;}int getId(){return npc;}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}int getLevel(){return 60;}boolean isChampion(){return champion;}boolean isRaid(){return false;}boolean isAlikeDead(){return hp<=0;}NpcTemplate getTemplate(){return t;}boolean isInMyClan(Monster m){return true;}}
class Party{final List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}boolean containsPlayer(Player p){return all.contains(p);}}
class World{static final List<Monster> mobs=new ArrayList<>();static WorldObject findObject(int id){return mobs.stream().filter(m->m.id==id).findFirst().orElse(null);}static <T> List<T> getVisibleObjectsInRange(Player p,Class<T> c,int r){return (List<T>)mobs.stream().filter(m->!m.isAlikeDead()&&m.calculateDistance2D(p)<=r).toList();}}
class PhantomPartyConfig{static boolean PHANTOM_PARTY_TARGETS=true;}class PhantomHunterOutfit{static WorldObject victimOf(Monster m){return m.victim;}static boolean isCaster(Player p){return false;}}
class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean hunts(Player p,Player boss){return p.hunt;}boolean leads(Player p){return p.leads;}static final int HUNT_LEASH=1450,HUNT_RUN_LEASH=700;static boolean freeFor(Player p,Monster m,int level){return true;}static boolean fighting(Monster m){return !m.calm;}}
class PhantomHunterManager{/** Прямо к мобу: за 5000 — обрыв. */ static boolean open(Player p,Monster m){return m.x<5000;}}class PhantomPartyMind{static boolean pause;static boolean holds(Player p,long now){return pause;}}class PhantomSpotWeights{static double health(Monster m){return m.npc==4?4:1;}}class PhantomCompat{static boolean asleep(Monster m){return m.sleeps;}}
enum PhantomPartyPlanKind{TANK,WARRIOR,MAGE}
public class Check{""" + core() + plan() + code + """
static class PhantomPartyRoster{static List<PhantomPartyPlan.Mate> near(Player p,long now){return p.party.all.stream().map(m->new PhantomPartyPlan.Mate(m.id,PhantomPartyPlan.Kind.valueOf(m.kind==null?"WARRIOR":m.kind.name()),60,!m.hunt,true,m.kind==PhantomPartyPlanKind.TANK,false,false,false,false,false)).toList();}}
static long now=1000;static Player man(Party p,int x,boolean hunts){Player m=new Player();m.x=x;m.hunt=hunts;m.party=p;p.all.add(m);return m;}static Monster mob(int npc,int x){Monster m=new Monster(npc,x);World.mobs.add(m);return m;}
static Monster of(Player f,Player boss){return PhantomPartyHunt.target(f,boss,now);}static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Party p=new Party();Player boss=man(p,0,false),one=man(p,50,true),two=man(p,100,true),three=man(p,150,true);Monster m1=mob(1,60),m2=mob(1,120),m3=mob(1,180);
Set<Monster> all=new HashSet<>(List.of(of(one,boss),of(two,boss),of(three,boss)));check(all.size()==3,"разные мобы");check(of(boss,boss)==null,"живой выбирает сам");
// Моба бьёт живой: к нему не бегут, пока хватает своих; решение держится до следующей секунды.
now+=1000;boss.target=m1;boss.combat=true;m1.victim=boss;Monster was=of(two,boss);now+=1000;check(of(two,boss)==was,"начатое не бросает");
// Чемпион вцепился в первого: остальные добивают начатых и идут помогать, а не за новыми.
World.mobs.clear();Monster champ=mob(5,60);champ.champion=true;champ.victim=one;Monster fresh=mob(1,140);boss.target=null;boss.combat=false;now+=1000;check(of(one,boss)==champ&&of(two,boss)==champ&&of(three,boss)==champ,"все на чемпиона");
// Пауза: новых не берут; спящего не будят.
World.mobs.clear();fresh=mob(1,140);PhantomPartyMind.pause=true;now+=1000;check(of(one,boss)==null,"пауза");PhantomPartyMind.pause=false;fresh.sleeps=true;now+=1000;check(of(one,boss)==null,"спит");fresh.sleeps=false;now+=1000;Monster calm=fresh;check(List.of(one,two,three).stream().filter(f->of(f,boss)==calm).count()==1,"обычного — один");
// Моб отошёл и только помнит, кого бил: в паузе его не трогают.
World.mobs.clear();Monster gone=mob(1,140);gone.victim=one;gone.calm=true;PhantomPartyMind.pause=true;now+=1000;check(of(one,boss)==null&&of(two,boss)==null,"спокойного не будят");PhantomPartyMind.pause=false;
// Идут, а не доходят: через двадцать секунд о нём забывают и берут другого, через минуту вспоминают.
World.mobs.clear();Monster cliff=mob(1,140);now+=60000;check(of(two,boss)==cliff||of(one,boss)==cliff||of(three,boss)==cliff,"сперва идут");for(int i=0;i<22;i++){now+=1000;of(one,boss);}check(of(one,boss)==null&&of(two,boss)==null&&of(three,boss)==null,"не дойти");Monster other=mob(1,200);now+=1000;check(List.of(one,two,three).stream().filter(f->of(f,boss)==other).count()==1,"берут другого");
// Бежим: только то, что под ногами.
World.mobs.clear();Monster far=mob(1,700);boss.moving=true;now+=1000;check(of(one,boss)==null,"на бегу далёких не берут");boss.moving=false;now+=1000;check(of(three,boss)==far,"встал — берёт");
// Возится один и долго: на такого же в другой раз зовут второго.
World.mobs.clear();Monster hard=mob(9,150);hard.victim=three;now+=1000;of(three,boss);for(int i=0;i<27;i++){now+=1000;of(three,boss);}World.mobs.clear();Monster same=mob(9,150);now+=1000;check(List.of(one,two,three).stream().filter(f->of(f,boss)==same).count()==2,"на толстого вдвоём");
// Тяжёлое место: у каждого моба здоровья вчетверо. Танк идёт первым, остальные ждут, потом все на одного.
World.mobs.clear();boss.moving=false;two.kind=PhantomPartyPlanKind.TANK;one.kind=PhantomPartyPlanKind.MAGE;Monster t1=mob(4,300),t2=mob(4,900);now+=60000;check(of(two,boss)==t1&&of(one,boss)==null&&of(three,boss)==null,"открывает танк");check(PhantomPartyHunt.waits(one,boss,now)&&!PhantomPartyHunt.waits(two,boss,now),"остальные ждут");
two.target=t1;t1.victim=two;now+=1000;check(of(one,boss)==t1&&of(two,boss)==t1&&of(three,boss)==t1&&!PhantomPartyHunt.waits(one,boss,now),"вместе");
// Тяжёлые кончились, пришли обычные: ещё немного держатся вместе, потом снова каждый своего.
World.mobs.clear();two.target=null;mob(1,60);mob(1,120);mob(1,180);now+=5000;check(of(one,boss)==null,"стиль не скачет");now+=20000;check(new HashSet<>(List.of(of(one,boss),of(two,boss),of(three,boss))).size()==3,"снова врассыпную");
// «Веди»: мобов видят от ведущей пешки, далеко от хозяина не уходят.
World.mobs.clear();three.leads=true;three.x=1500;Monster ahead=mob(1,2700),behind=mob(1,3600);now+=60000;check(of(three,boss)==ahead,"вокруг ведущего");three.leads=false;three.x=150;now+=60000;check(of(three,boss)==null,"от хозяина его не видно");
// Помощь лекарю и начатый бой. К обрыву не может подойти только ведущий.
World.mobs.clear();now+=60000;Party q=new Party();Player lead=man(q,4800,true),dd=man(q,4950,true),heal=man(q,4900,false);
Monster danger=mob(1,5100);danger.victim=heal;PhantomPartyHunt.skip(lead,danger,now);Monster easy=mob(1,4700);
check(of(dd,lead)==danger&&of(lead,lead)==easy,"лекаря прикрывает свободный, ведущий берёт доступного");
now+=1000;check(of(dd,lead)==danger&&of(lead,lead)==easy,"лекаря не оставляют на следующем такте");
World.mobs.clear();now+=60000;Player extra=man(q,4990,true);Monster strong=mob(5,5100);strong.champion=true;strong.victim=dd;
check(of(lead,lead)==strong&&of(dd,lead)==strong&&of(extra,lead)==strong,"втроём взялись за чемпиона");
PhantomPartyHunt.skip(lead,strong,now);check(of(lead,lead)==null&&of(dd,lead)==strong&&of(extra,lead)==strong,"двое продолжают, ведущий не застрянет");
World.mobs.clear();now+=60000;dd.hunt=extra.hunt=false;Monster archer=mob(1,5100);archer.victim=lead;PhantomPartyHunt.skip(lead,archer,now);easy=mob(1,4700);
check(of(lead,lead)==easy,"единственный боец не идёт к лучнику за стеной");
World.mobs.clear();now+=60000;dd.hunt=true;Monster obstacle=mob(1,5100);PhantomPartyHunt.skip(lead,obstacle,now);
check(of(lead,lead)==null&&of(dd,lead)==obstacle,"даже спокойный закрыт только ведущему");
dd.hunt=false;obstacle.x=4800;now+=1000;check(of(lead,lead)==obstacle,"проход открылся раньше минуты");
check(PhantomPartyHunt.target(new Player(),new Player(),now)==null&&!PhantomPartyHunt.waits(one,new Player(),now),"без пати");PhantomPartyConfig.PHANTOM_PARTY_TARGETS=false;check(of(one,boss)==null&&!PhantomPartyHunt.waits(one,boss,now),"выключено");}}""")

    def test_wiring_and_key(self):
        choose = method("CompanionManager", "private static Creature chooseEnemy(")
        shared = choose.index("PhantomPartyHunt.target(phantom, owner")
        self.assertLess(choose.index("selfAttacker(phantom)"), shared)
        self.assertLess(shared, choose.index("Monster ownerTarget = null;"))
        self.assertIn("PhantomPartyHunt.enabled() || PhantomPartyMind.holds(owner", choose)
        # «Веди» и ведущая пешка спрашивают ту же голову.
        lead = method("CompanionManager", "private static Creature leadEnemy(")
        self.assertLess(lead.index("selfAttacker(phantom)"), lead.index("PhantomPartyHunt.target(phantom, owner"))
        hunter = source("HunterManager")
        waits = hunter.index("PhantomPartyHunt.waits(player, player, now)")
        self.assertLess(waits, hunter.index("PhantomPartyHunt.target(player, player, now)"))
        self.assertIn("\nPhantomPartyTargets = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomParty.ini").read_text(encoding="utf-8"))
        self.assertIn('"PhantomPartyTargets": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "partytargets"]
        self.assertEqual((switch["file"], switch["key"]), ("PhantomParty.ini", "PhantomPartyTargets"))
        self.assertTrue(any("partytargets" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))


if __name__ == "__main__":
    unittest.main()
