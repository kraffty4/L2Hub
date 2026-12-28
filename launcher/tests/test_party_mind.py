# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Общая голова пати (docs/PHANTOMS.md, 4.220): когда не брать новых мобов и кого ждать."""
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


def core():
    text = source("PartyMind")
    record = re.search(r"\trecord Member\([^)]*\)\n\t\{\n\t\}", text).group()
    numbers = "\n".join(re.findall(r"\tstatic final (?:int|long) \w+ = \d+;", text))
    start = text.index("\tenum State")
    state = text[start:text.index("\n\t}", start) + 3]
    minds = [text[start:text.index("\n\t}", start) + 3] for start in (text.index("\tstatic final class Mind"), text.index("\tstatic final class Gather"))]
    return "\n".join([state, record, numbers, *minds] + [method("PartyMind", head) for head in ("static State decide(", "private static State enter(", "static boolean gathers(")])


class PartyMind(unittest.TestCase):
    def test_decides_for_everybody(self):
        run_java(self, "import java.util.*;import java.util.concurrent.*;\npublic class Check{" + core() + """
static int _id;
static Member down(int id){return new Member(id,true,false,false,false,true,0,0,0);}
static Member up(int id){return new Member(id,false,false,false,false,true,0,90,100);}
/** Живой игрок: его раны и мана пачку не сажают. */
static Member man(boolean dead,int hp){return new Member(++_id,dead,false,false,false,false,0,hp,100);}
static Member tank(boolean dead,int hp){return new Member(++_id,dead,false,false,false,true,0,hp,100);}
static Member mage(int mp){return new Member(++_id,false,false,false,true,true,0,100,mp);}
static Member healer(boolean dead,int hp,int mp){return new Member(++_id,dead,true,true,false,true,HEALER_EMPTY,hp,mp);}
/** Чужой напарник рядом: бойца не считаем вовсе, а лекарь лечит и нас. */
static Member theirs(int hp){return new Member(++_id,false,false,false,false,false,0,hp,100);}
static Member theirHealer(int mp){return new Member(++_id,false,true,true,false,false,HEALER_EMPTY,20,mp);}
/** Профет за лекаря. */
static Member standIn(int mp){return new Member(++_id,false,true,true,false,true,STAND_IN_EMPTY,100,mp);}
static void is(Mind m,State s,long now,Member... pack){State got=decide(m,List.of(pack),now);if(got!=s)throw new AssertionError(now+": "+got+" вместо "+s);}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Mind m=new Mind();
is(m,State.READY,0,man(false,90),tank(false,60),healer(false,100,30));
is(m,State.PAUSE,1000,man(false,90),tank(false,60),healer(false,100,24));
is(m,State.PAUSE,20000,man(false,90),tank(false,90),healer(false,100,59));
is(m,State.READY,30000,man(false,90),tank(false,90),healer(false,100,60));
is(m,State.READY,40000,man(false,90),tank(false,30),healer(false,100,10)); // минуту после паузы новую не начинает
is(m,State.PAUSE,90001,man(false,90),tank(false,30),healer(false,100,50));
is(m,State.PAUSE,100000,man(false,90),tank(false,79),healer(false,100,90));
is(m,State.READY,150001,man(false,90),tank(false,70),healer(false,100,90)); // не дольше минуты
// Без лекаря отдыхают позже, но дольше: сил прибавляется только сидя. Раны живого игрока пачку не сажают, живой лекарь за свою ману решает сам.
m=new Mind();is(m,State.READY,0,man(false,20),tank(false,40));is(m,State.PAUSE,1000,man(false,20),tank(false,39));is(m,State.PAUSE,100000,man(false,20),tank(false,59));is(m,State.READY,110000,man(false,20),tank(false,60));
m=new Mind();is(m,State.PAUSE,0,tank(false,30));is(m,State.PAUSE,179999,tank(false,35));is(m,State.READY,180000,tank(false,35));
m=new Mind();is(m,State.READY,0,new Member(++_id,false,true,true,false,false,0,100,5),tank(false,90));is(m,State.PAUSE,1000,new Member(++_id,false,true,true,false,false,0,100,5),tank(false,49));
// Маги садятся вместе, когда пусто у половины, и встают, когда набрала больше чем половина.
m=new Mind();is(m,State.READY,0,mage(20),mage(80),mage(80));is(m,State.PAUSE,1000,mage(20),mage(24),mage(80));is(m,State.PAUSE,170000,mage(59),mage(59),mage(90));is(m,State.READY,171000,mage(59),mage(60),mage(90));
// Лежачий: есть кому поднять — ждут, но не дольше двух минут, и ради него же снова не встают.
m=new Mind();is(m,State.READY,0,man(false,90),down(1));is(m,State.FALLEN,1000,man(false,90),down(1),healer(false,100,5));
is(m,State.FALLEN,120999,man(false,90),down(1),healer(false,100,90));is(m,State.READY,121000,man(false,90),down(1),healer(false,100,90));is(m,State.READY,130000,man(false,90),down(1),healer(false,100,90));
// Лекарь отошёл и вернулся: тело то пропадает из списка, то снова в нём, а ждать заново не начинают. Лёг другой — ждут его; первый встал — и снова как все.
is(m,State.READY,131000,man(false,90),healer(false,100,90));is(m,State.READY,132000,man(false,90),down(1),healer(false,100,90));is(m,State.FALLEN,133000,man(false,90),down(1),down(2),healer(false,100,90));
is(m,State.FALLEN,134000,man(false,90),up(1),down(2),healer(false,100,90));is(m,State.READY,135000,man(false,90),up(1),up(2),healer(false,100,90));is(m,State.FALLEN,136000,man(false,90),down(1),up(2),healer(false,100,90));
// Лежит друг и отошёл от компьютера: его ждут как всех, две минуты. Без срока ждут только своего хозяина, и это решает holds.
m=new Mind();is(m,State.FALLEN,0,down(7),man(false,90),healer(false,100,90));is(m,State.READY,120000,down(7),man(false,90),healer(false,100,90));is(m,State.READY,900000,down(7),man(false,90),healer(false,100,90));
m=new Mind();is(m,State.READY,0,man(true,0),tank(false,90)); // поднять некому
// Чужой раненый боец нас не держит, чужой лекарь без маны — держит: он лечит и нас.
m=new Mind();is(m,State.READY,0,man(false,90),tank(false,90),theirs(10));is(m,State.PAUSE,1000,man(false,90),tank(false,90),theirHealer(10));
// Подмена бережёт ману раньше лекаря.
m=new Mind();is(m,State.READY,0,tank(false,60),standIn(35));is(m,State.PAUSE,1000,tank(false,60),standIn(34));is(m,State.READY,61000,tank(false,60),standIn(59));
// Слово игрока.
m=new Mind();is(m,State.PAUSE,0,man(false,90),healer(false,100,5));m.ordered=true;is(m,State.READY,1000,man(false,90),healer(false,100,5));is(m,State.READY,60999,man(false,90),healer(false,100,5));is(m,State.PAUSE,61000,man(false,90),healer(false,100,5));
m=new Mind();is(m,State.FALLEN,0,man(false,90),down(3),healer(false,100,90));m.ordered=true;is(m,State.READY,1000,man(false,90),down(3),healer(false,100,90));is(m,State.READY,90000,man(false,90),down(3),healer(false,100,90));
m=new Mind();is(m,State.FALLEN,0,down(4),healer(false,100,90));m.ordered=true;is(m,State.READY,1000,down(4),healer(false,100,90)); // тело друга приказ снимает
// Сбор: ждёт с 1200 до 600, не дольше тридцати секунд, потом столько же идёт без него.
m=new Mind();Gather g=new Gather(),other=new Gather();check(!gathers(g,1200,0)&&gathers(g,1201,0)&&gathers(g,700,5000)&&!gathers(g,600,6000)&&!gathers(g,1100,7000),"ждёт и дождался");
check(gathers(g,1500,10000)&&gathers(g,1500,39999)&&!gathers(g,1500,40000)&&!gathers(g,1500,69999)&&gathers(g,1500,70000),"не дольше срока");check(gathers(other,1500,41000),"у другого ведущего своё ожидание");}}""")

    def test_new_monsters_are_asked_about(self):
        """Запрет стоит только там, где берут свободного моба: после своих обидчиков и с целью игрока на руках."""
        choose = method("CompanionManager", "private static Creature chooseEnemy(")
        hold = choose.index("PhantomPartyMind.holds(owner")
        self.assertLess(choose.index("if ((nearest != null) || !hunt)"), hold)
        self.assertLess(hold, choose.index("final int radius = owner.isMoving() ?"))
        self.assertIn("return ownerTarget;", choose[hold:hold + 160])
        lead = method("CompanionManager", "private static Creature leadEnemy(")
        self.assertLess(lead.index("attackerOf("), lead.index("PhantomPartyMind.holds("))
        self.assertLess(lead.index("PhantomPartyMind.holds("), lead.index("LEAD_RADIUS))"))
        walk = method("CompanionManager", "private static void lead(")
        self.assertLess(walk.index("PhantomPartyMind.waitsForPack("), walk.index("leadEnemy(companion, phantom, owner);"))
        self.assertLess(walk.index("PhantomPartyMind.holds("), walk.index("nearestLeadSpot("))
        self.assertIn("owner.isDead() || !living(owner) || PhantomPartyMind.holds(owner, now)", method("CompanionManager", "private static boolean huntEmpty("))
        # Паузу снимает слово игрока, а не всякая смена режима: «за мной» лекарю и уход с пустого места её не трогают.
        self.assertNotIn("PhantomPartyMind.go(", method("CompanionManager", "public String setMode("))
        self.assertEqual(method("CompanionManager", "public String order(").count("PhantomPartyMind.go(owner);"), 3)
        think = method("HunterManager", "private void think(")
        hold = think.index("player.isInParty() && PhantomPartyMind.holds(player, now) && !partyAttacked(player)")
        self.assertLess(hold, think.index("AutoPlayTaskManager.getInstance().startAutoPlay(player);", hold))

    def test_everybody_has_his_own_pack(self):
        """Друзья в одной пати: спрашивают хозяина, а не лидера, чужие раны и чужие отставшие не держат (вопрос автора 2026-12-24)."""
        companions = source("CompanionManager")
        self.assertEqual(companions.count("PhantomPartyMind.holds(owner, "), 4)
        self.assertNotIn("PhantomPartyMind.holds(phantom", companions)
        self.assertIn("owner.isDead() || (state(owner, now) != State.READY)", method("PartyMind", "static boolean holds("))
        self.assertIn(".computeIfAbsent(owner.getObjectId(), key -> new Mind())", method("PartyMind", "static State state("))
        self.assertNotIn("getLeader()", source("PartyMind"))
        self.assertIn(".follows(member, owner)", method("PartyMind", "static boolean waitsForPack("))
        # «Бей» помнит и тех, до кого сейчас никто не достаёт.
        self.assertIn("filter(Player::isDead).forEach(member -> mind.givenUp.add(member.getObjectId()))", method("PartyMind", "static void go("))
        # Саппорта сажает только его собственный отдых: два хозяина посадки поднимали и сажали его по кругу.
        think = method("CompanionManager", "private void think(")
        self.assertIn("!PhantomSupport.isSupport(template) && PhantomPartyMind.sits(phantom, profession ? owner : anchor, REST_NEAR, now)", think)
        self.assertNotIn("PhantomPartyMind.sits(", source("Support"))
        # Ведущий в паузе сидит, а потом встаёт: сидя он с места не сдвинется.
        lead = method("CompanionManager", "private static void lead(")
        self.assertLess(lead.index("phantom.isSitting() && !rests"), lead.index("leadEnemy(companion, phantom, owner)"))
        self.assertLess(lead.index("phantom.sitDown();"), lead.index("nearestLeadSpot(phantom, owner)"))
        follows = method("CompanionManager", "boolean follows(")
        for part in ("commanderOf(phantom) == owner", "Mode.STAY", "Mode.LEAD", "PhantomErrands.activity("):
            self.assertIn(part, follows)

    def test_friend_brings_his_own_and_leads(self):
        """Своего напарника приводит и не лидер, пешек мира — только лидер; лидерство от ведомой пешки возвращается живому."""
        invited = method("CompanionManager", "public synchronized void onInvited(")
        self.assertIn("PersonalCompanions.personal(template) && (template.getProfession() == null) ? inviter(requestor)", invited)
        self.assertIn("PhantomCompat.acceptPartyJoin(inviter, member, distribution) || !isPartiedWith(requestor, member)", invited)
        self.assertIn("PartyDistributionType.BY_TURN", invited)
        think = method("CompanionManager", "private void think(")
        self.assertLess(think.index("giveLeadBack(phantom, owner);"), think.index("ownerAwaySince = now;"))
        self.assertLess(think.index("cleanupOfflineCompanion("), think.index("carryOn(template, phantom, now);"))

    def test_the_leader_commands(self):
        """Слово автора 2026-12-24: живых двое — тактику говорит патилидер, лечить и бафать просит любой; живой один, лидер лежит или друзья врозь — хозяин."""
        order = "enum Order{FOLLOW,STAY,ASSIST,BUFF,HEAL,RES,SIT,STAND,LEAVE,HUNT,LEAD,MANA,NOMANA,CUBICS}"
        run_java(self, "import java.util.*;\n" + order + """
class Party{final List<Player> all=new ArrayList<>();Player getLeader(){return all.isEmpty()?null:all.get(0);}boolean containsPlayer(Player p){return all.contains(p);}}
class Player{static int ids;final int id=++ids;final boolean alive;boolean dead,off;int x,z,inst;int getZ(){return z;}Party party;String name="p"+id;Player(boolean a){alive=a;}Player in(Party p){party=p;p.all.add(this);return this;}Party getParty(){return party;}boolean isOnline(){return !off;}boolean isDead(){return dead;}int getInstanceId(){return inst;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}int getObjectId(){return id;}String getName(){return name;}}
class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class PhantomTemplate{final String n;Object prof;boolean cares;PhantomTemplate(String x){n=x;}String getName(){return n;}Object getProfession(){return prof;}}
class PhantomData{static final Map<String,PhantomTemplate> all=new HashMap<>();static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return all.get(n);}}class PhantomServices{static Player busy;static boolean hired(Player p){return p==busy;}}
class PhantomSupport{static final int SUPPORT_RANGE=900;static boolean isSupport(PhantomTemplate t){return t.cares;}static boolean raises(Player p){return true;}}
class PhantomManager{static final Map<String,Player> all=new HashMap<>();static PhantomManager getInstance(){return new PhantomManager();}Player getPhantom(PhantomTemplate t){return all.get(t.n);}}
public class Check{static class Companion{final String name;int ownerId;boolean led;Companion(String n){name=n;}}static final Check inst=new Check();static Check getInstance(){return inst;}final Map<String,Companion> _companions=new HashMap<>();static String key(String s){return s;}static boolean living(Player p){return p.alive;}static boolean isPartiedWith(Player a,Player b){return a.party!=null&&a.party==b.party;}
""" + "".join(re.search(rf"\tprivate static final int {n} = [\w.]+;", source("CompanionManager")).group() for n in ("TOGETHER", "APART", "CARE_TOGETHER", "CARE_APART", "FLOOR")) + method("CompanionManager", "static boolean together(") + method("CompanionManager", "static Player commander(") + method("CompanionManager", "Player commanderOf(") + method("CompanionManager", "boolean mayOrder(") + method("CompanionManager", "int ownerId(Player phantom)") + """
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){Check m=inst;Party party=new Party();Player lead=new Player(true).in(party),friend=new Player(true).in(party),pawn=new Player(false).in(party);for(Player p:party.all)World.all.put(p.id,p);
var t=new PhantomTemplate(pawn.name);PhantomManager.all.put(pawn.name,pawn);PhantomData.all.put(pawn.name,t);var c=new Companion(pawn.name);c.ownerId=friend.id;m._companions.put(pawn.name,c);
is(m.commanderOf(pawn),lead,"чужим напарником командует патилидер");
for(Order o:List.of(Order.ASSIST,Order.HUNT,Order.LEAD,Order.FOLLOW,Order.STAY,Order.SIT)){is(m.mayOrder(lead,t,o),true,"лидер: "+o);is(m.mayOrder(friend,t,o),false,"хозяин: "+o);}
for(Order o:List.of(Order.HEAL,Order.RES,Order.BUFF,Order.MANA,Order.NOMANA,Order.CUBICS)){is(m.mayOrder(lead,t,o),true,"лидер: "+o);is(m.mayOrder(friend,t,o),true,"друг: "+o);}
is(m.mayOrder(friend,t,Order.LEAVE),true,"отпускает хозяин");is(m.mayOrder(lead,t,Order.LEAVE),false,"а не лидер");is(m.mayOrder(new Player(true),t,Order.HEAL),false,"чужой не из пати");
friend.x=3001;is(m.commanderOf(pawn),friend,"разошлись");friend.x=2900;is(m.commanderOf(pawn),friend,"у границы не прыгает");friend.x=1500;is(m.commanderOf(pawn),lead,"снова вместе");friend.x=2900;is(m.commanderOf(pawn),lead,"и обратно не прыгает");
friend.x=0;friend.z=900;is(m.commanderOf(pawn),friend,"друг этажом выше");friend.z=0;is(m.commanderOf(pawn),lead,"спустился");friend.inst=5;is(m.commanderOf(pawn),friend,"в разных инстансах");friend.inst=0;
lead.dead=true;is(m.commanderOf(pawn),friend,"лидер лежит");friend.dead=true;is(m.commanderOf(pawn),lead,"лежат оба");lead.dead=friend.dead=false;lead.off=true;is(m.commanderOf(pawn),friend,"лидер вышел");lead.off=false;
// Лекарь держится ближе к своему хозяину, а от тела лидера не уходит, пока может поднять.
t.cares=true;is(m.commanderOf(pawn),lead,"лекарь с лидером");friend.x=950;is(m.commanderOf(pawn),friend,"хозяин отошёл дальше хила — свой лекарь с ним");friend.x=700;is(m.commanderOf(pawn),friend,"и не мечется");friend.x=600;is(m.commanderOf(pawn),lead,"сошлись");
lead.dead=true;is(m.commanderOf(pawn),lead,"поднимает лидера");pawn.x=950;is(m.commanderOf(pawn),friend,"тело далеко");pawn.x=0;lead.dead=false;t.cares=false;friend.x=0;
PhantomServices.busy=pawn;is(m.commanderOf(pawn),friend,"нанятый слушает заказчика");PhantomServices.busy=null;is(m.commanderOf(pawn),lead,"а бесплатный — патилидера");
t.prof="BARD";is(m.mayOrder(lead,t,Order.ASSIST),false,"Essence — прежнее правило");t.prof=null;
// Пати ведёт пешка: своими командует она, живой просит только лечить и бафать.
Party raid=new Party();Player boss=new Player(false).in(raid),guest=new Player(true).in(raid),mate=new Player(false).in(raid);for(Player p:raid.all)World.all.put(p.id,p);var mt=new PhantomTemplate(mate.name);PhantomManager.all.put(mate.name,mate);PhantomData.all.put(mate.name,mt);var mc=new Companion(mate.name);mc.ownerId=boss.id;m._companions.put(mate.name,mc);
is(m.commanderOf(mate),boss,"рейд ведёт пешка");is(m.mayOrder(guest,mt,Order.ASSIST),false,"живой в рейде не командует");is(m.mayOrder(guest,mt,Order.HEAL),true,"но хил попросит");is(m.mayOrder(boss,mt,Order.MANA),true,"пешка-лидер просит своих");is(m.mayOrder(mate,mt,Order.HEAL),false,"а пешка пешку — нет");}}""")

    def test_words_and_loot(self):
        """«Кубы», «шамань», делёж поровну."""
        orders = source("Orders")
        self.assertRegex(orders, r'ANYWHERE\.put\(Order\.CUBICS, phrases\("куб", "кубы", "кубик\*", "кубан\*"')
        self.assertIn("пошаманю", method("BuffTalk", "private static String answer("))
        chat = method("Chat", "private boolean route(")
        self.assertIn(".mayOrder(speaker, template, order)", chat)
        self.assertIn(".obeysAnother(speaker, template, order)", chat)
        rules = source("PartyRules")
        run_java(self, """import java.util.*;
enum PartyDistributionType{FINDERS_KEEPERS,RANDOM}class PlayerConfig{static int ALT_PARTY_RANGE=1500;}
class Creature{}class Attackable extends Creature{}class Bag{boolean full;boolean validateCapacityByItemId(int id){return !full||id==57;}}
class Player extends Creature{static int ids;final int id=++ids;final boolean pawn,takes;boolean dead,mentor;int far;final Bag bag=new Bag();Player(boolean p,boolean t){pawn=p;takes=t;}boolean isDead(){return dead;}Bag getInventory(){return bag;}int getObjectId(){return id;}}
class Party{final List<Player> all;PartyDistributionType type=PartyDistributionType.FINDERS_KEEPERS;Party(Player... p){all=List.of(p);}List<Player> getMembers(){return all;}Player getLeader(){return all.get(0);}PartyDistributionType getDistributionType(){return type;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.pawn;}}class PhantomMentors{static PhantomMentors getInstance(){return new PhantomMentors();}boolean isMentor(Player p){return p.mentor;}}class LocationUtil{static boolean checkIfInRange(int r,Creature a,Player b,boolean z){return b.far<=r;}}
public class Check{static boolean takesLoot(Player p){return p.takes;}private static final long JUST_NOW=2000;
""" + rules[rules.index("\tprivate static final class Turn"):rules.index("\t/** Предмет ложится в сумку")] + method("PartyRules", "public static Player looter(") + method("PartyRules", "private static Player next(") + method("PartyRules", "static boolean dealt(") + """
static Map<Player,Integer> share(Party p,Player who,boolean spoil,Creature t,int n){Map<Player,Integer> r=new HashMap<>();for(int i=0;i<n;i++)r.merge(looter(p,who,1000,spoil,t),1,Integer::sum);return r;}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Player lead=new Player(false,true),friend=new Player(false,true),pawn=new Player(true,true),mine=new Player(true,false);Creature mob=new Attackable();
Party four=new Party(lead,friend,pawn,mine);check(!dealt(four),"ещё ничего не делили");
for(Player killer:four.all){var s=share(four,killer,false,mob,300);check(s.get(lead)==100&&s.get(friend)==100&&s.get(pawn)==100&&s.size()==3,"кто бы ни добил, поровну живым и пешке мира, личному — ничего: "+s);}check(dealt(four),"досталось по очереди — обижаться не на что");
check(share(new Party(lead,mine),mine,false,mob,9).get(lead)==9,"один со своим напарником — всё ему");var two=share(new Party(lead,friend,mine),lead,false,mob,10);check(two.get(lead)==5&&two.get(friend)==5,"двое живых и личные напарники — поровну: "+two);
check(share(new Party(lead,friend),lead,false,mob,9).get(lead)==9,"одни живые делят, как выбрали");
Party three=new Party(lead,friend,pawn);pawn.bag.full=true;friend.far=2000;var s=share(three,lead,false,mob,9);check(s.get(lead)==9,"далёкий и полный — мимо: "+s);boolean coins=false;for(int i=0;i<4;i++)coins|=looter(three,lead,57,false,mob)==pawn;check(coins,"стопочное в полную сумку влезет");pawn.bag.full=false;friend.far=0;
pawn.mentor=true;check(share(three,lead,false,mob,10).get(pawn)==null,"наставник с новичком не делится");pawn.mentor=false;
check(share(three,lead,true,mob,9).get(lead)==9,"свип — споилеру");Party other=new Party(lead,friend,pawn);other.type=PartyDistributionType.RANDOM;check(share(other,pawn,false,mob,9).get(pawn)==9,"другой делёж решает ядро");
check(share(three,lead,false,lead,9).get(lead)==9,"живой поднял с земли — его");check(share(three,pawn,false,pawn,9).get(friend)==3,"пешка подобрала добычу босса — по очереди");
check(looter(other,mine,1000,false,mob)==lead,"выпало личному — живому");}}""")
        for chronicle in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            glue = (ROOT / "phantoms" / chronicle / "glue.patch").read_text(encoding="utf-8")
            self.assertEqual(glue.count("PhantomPartyRules.looter(this, looter != null ? looter : player, itemId, spoil, target)"), 1, chronicle)
        # На всякий приказ есть заготовка: без мозгов в чат уходил бы пустой пакет. Не вышло — не поддакивает.
        names = re.findall(r"^\t\t([A-Z]+),?$", orders[orders.index("public enum Order"):orders.index("/** Длиннее этого")], re.M)
        self.assertGreaterEqual(len(names), 14)
        self.assertEqual({n for n in names if f"ORDER_FALLBACK.put(Order.{n}," not in source("Chat")}, set())
        self.assertIn('note.startsWith("нельзя")', method("Chat", "private static void fallback("))
        self.assertIn(".obeysAnother(owner, template, order)", method("Chat", "public void command("))
        self.assertIn("commanderOf(member) != owner", method("CompanionManager", "private static boolean ownerTargetIsMine("))
        self.assertIn("!PhantomPartyRules.dealt(player.getParty())", source("Moments"))

    def test_friend_who_heals_is_not_an_enemy(self):
        enemy = method("CompanionManager", "private static Creature pvpEnemy(")
        self.assertIn("!PhantomCompat.castsHarm(other)", enemy)
        self.assertNotIn("isCastingNow()", enemy)
        self.assertIn("owner.getFriendList().contains(enemy.getObjectId())", method("CompanionManager", "private static boolean isPvpEnemy("))
        for chronicle in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            text = (ROOT / "phantoms" / chronicle / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java").read_text(encoding="utf-8")
            self.assertIn("skill.hasNegativeEffect() || skill.isDebuff()", text[text.index("static boolean castsHarm("):], chronicle)
            self.assertEqual("answerLootChangeRequest(phantom, true)" in text, chronicle not in ("interlude", "epilogue"), chronicle)

    def test_key(self):
        self.assertIn("\nPhantomPartyMind = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomParty.ini").read_text(encoding="utf-8"))
        self.assertIn('"PhantomPartyMind": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        self.assertEqual(source("PartyMind").count("PhantomPartyConfig.PHANTOM_PARTY_MIND"), 3)


if __name__ == "__main__":
    unittest.main()
