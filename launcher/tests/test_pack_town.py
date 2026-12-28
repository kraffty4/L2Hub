# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пачка ходит в город вся и вместе возвращается (docs/PHANTOMS.md, 4.242)."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


def body(name):
    text = source(name)
    return text[text.index("final class Phantom" + name):]


IS = """static void is(Object want,Object got,String what){if(!Objects.equals(want,got))throw new AssertionError(what+": "+got+" вместо "+want);}"""
MODEL = body("PackTownModel")

# Поход целиком: настоящие PhantomPackTown и модель, мир подставной.
WORLD = """import java.util.concurrent.*;
class PhantomHuntersConfig{static boolean HUNTER_PACK_TOWN=true;}
class Player{static int ids;final int id=++ids;String name="p"+id;Party party;boolean dead,online=true,living,town;double x;int getObjectId(){return id;}String getName(){return name;}boolean isInParty(){return party!=null;}Party getParty(){return party;}
 boolean isDead(){return dead;}boolean isOnline(){return online;}int instance;int getInstanceId(){return instance;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}}
class Party{final List<Player> members=new ArrayList<>();Party(Player... all){for(Player p:all){members.add(p);p.party=this;}}List<Player> getMembers(){return members;}Player getLeader(){return members.get(0);}boolean isLeader(Player p){return getLeader()==p;}int getMemberCount(){return members.size();}
 void leave(Player p){members.remove(p);p.party=null;}}
class PhantomCompat{static boolean isInTown(Player p){return p.town;}}
class PhantomHunterParty{static boolean war;static long paused;static PhantomHunterParty getInstance(){return new PhantomHunterParty();}boolean staysTogether(Player p){return !war;}void pause(Player p,long ms){paused+=ms;}static String parted;void part(Player p,String why,long now){parted=why;Party all=p.party;for(Player m:List.copyOf(all.members))all.leave(m);}}
class PhantomPartyRetreat{static Player asked;static boolean asks(Player p){return asked==p;}}
class PhantomPackLeader{static long paused;static void pause(Player p,long ms){paused+=ms;}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomCompanionManager{static final List<String> said=new ArrayList<>();static boolean living(Player p){return p.living;}static void partySay(Player p,String s){said.add(s);}static void partySayAsIs(Player p,String s){said.add(s);}}
""" + MODEL + re.sub(r"(?<![\w.])(Step|Word|Talk)\b", r"PhantomPackTownModel.\1", body("PackTown"))


class PackTown(unittest.TestCase):
    def test_reason(self):
        """Ведущему хватит своего повода, остальных нужно двое."""
        run_java(self, MODEL + "public class Check{" + IS + """
public static void main(String[] a){is("own",PhantomPackTownModel.reason("own",List.of()),"свой");is(null,PhantomPackTownModel.reason(null,List.of("x")),"один рядовой терпит");
is("x",PhantomPackTownModel.reason(null,List.of("x","y")),"двое");is(null,PhantomPackTownModel.reason(null,List.of()),"никому");}}""")

    def test_words(self):
        run_java(self, MODEL + "public class Check{" + IS + """
public static void main(String[] a){for(String s:new String[]{"да","Ок!","го","погнали","+","sure","идём"})is(PhantomPackTownModel.Word.YES,PhantomPackTownModel.word(s),s);
for(String s:new String[]{"го в город","ладно, го в город","да, пошли в город","ну пошли в город","давай в город","lets go to town"})is(PhantomPackTownModel.Word.TOWN,PhantomPackTownModel.word(s),s);
for(String s:new String[]{"нет","не, потом","не сейчас","рано ещё","потерпи","later"})is(PhantomPackTownModel.Word.NO,PhantomPackTownModel.word(s),s);
for(String s:new String[]{"","кто был в городе?","да ну, странный моб","не бей его","+16 продам","я в город не пойду",null})is(PhantomPackTownModel.Word.NONE,PhantomPackTownModel.word(s),""+s);}}""")

    def test_pawns_only(self):
        """Живых нет: спрашивать некого. Лежачего не бросают; идут, когда никто не бьёт; новых мобов уже не берут."""
        run_java(self, WORLD + "public class Check{" + IS + """
public static void main(String[] a){Player l=new Player(),b=new Player(),c=new Player();new Party(l,b,c);long now=1000000;
is(false,PhantomPackTown.leaves(l,null,false,true,now),"повода нет");is(false,PhantomPackTown.leaving(l,now),"и держать огонь незачем");
b.dead=true;is(false,PhantomPackTown.leaves(l,"low supplies",true,true,now),"свой лежит");is(false,PhantomPackTown.leaving(l,now),"поднимают как обычно");b.dead=false;
is(false,PhantomPackTown.leaves(l,"low supplies",true,false,now),"отбиваются");is(true,PhantomPackTown.leaving(l,now+1000),"новых не берут");
is(false,PhantomPackTown.leaving(l,now+PhantomPackTownModel.HOLD+1),"не отбились за минуту — дерутся дальше, а не стоят");
is(true,PhantomPackTown.leaves(l,"low supplies",true,true,now+5000),"пошли");is(true,PhantomCompanionManager.said.isEmpty(),"вопросов нет");
PhantomHuntersConfig.HUNTER_PACK_TOWN=false;is(false,PhantomPackTown.handles(l),"ключ");PhantomHuntersConfig.HUNTER_PACK_TOWN=true;PhantomHunterParty.war=true;is(false,PhantomPackTown.handles(l),"вылазка");PhantomHunterParty.war=false;is(false,PhantomPackTown.handles(b),"рядовой");}}""")

    def test_player_is_asked(self):
        """Живого спрашивают; отказ — терпят и спрашивают снова; молчание — не согласие; без отставшего не уходят."""
        run_java(self, WORLD + "public class Check{" + IS + """
static boolean go(Player l,long now){return PhantomPackTown.leaves(l,"low supplies",true,true,now);}
public static void main(String[] a){Player l=new Player(),b=new Player(),g=new Player(),h=new Player();g.living=h.living=true;Party p=new Party(l,b,g);var said=PhantomCompanionManager.said;long now=System.currentTimeMillis();
is(false,PhantomPackTown.onChat(g,"да"),"ни о чём не спрашивали");
g.x=5000;is(false,go(l,now),"живой отстал");is(0,said.size(),"и спросят, когда вернётся");g.x=0;
is(false,go(l,now),"спросил");is("у меня сосы кончаются, заскочим в город?",said.get(0),"вопрос");is(false,go(l,now+4000),"ждёт ответа");is(1,said.size(),"не долбит");
is(false,PhantomPackTown.onChat(b,"да"),"за живого пешка не ответит");is(false,PhantomPackTown.onChat(g,"кто тут?"),"болтовня");
is(true,PhantomPackTown.onChat(g,"нет"),"отказ");is(false,go(l,now+8000),"терпит");is(false,go(l,now+PhantomPackTownModel.AGAIN-1),"терпит");
is(false,go(l,now+PhantomPackTownModel.AGAIN),"спросил снова");is("у меня сосы кончаются, совсем уже край. давай в город?",said.get(said.size()-1),"второй раз — иначе");
is(false,go(l,now+PhantomPackTownModel.AGAIN+PhantomPackTownModel.ANSWER+1),"промолчал — не согласие");
// Двое живых: ждут обоих, один против — второй за него не решает, передумать может сам.
PhantomPackTown.forget(l);p.members.add(h);h.party=p;go(l,now);is(true,PhantomPackTown.onChat(h,"го"),"первый за");is(false,go(l,now+4000),"второй ещё молчит");is("понял. но решаем все вместе",said.get(said.size()-1),"первому сказали");
is(true,PhantomPackTown.onChat(g,"не, потом"),"второй против");is(false,go(l,now+8000),"стоят");is(true,PhantomPackTown.onChat(h,"да"),"повторил");is(false,go(l,now+12000),"второй за него не решает");
is(true,PhantomPackTown.onChat(g,"ладно, го в город"),"передумал");is(true,go(l,now+16000),"пошли");
// Второй промолчал — дождались и пошли: останется, к нему вернутся. Согласившийся ушёл из пати, пришёл новый — спрашивают нового.
PhantomPackTown.forget(l);go(l,now);PhantomPackTown.onChat(h,"да");is(false,go(l,now+PhantomPackTownModel.ANSWER-1),"ждут");is(true,go(l,now+PhantomPackTownModel.ANSWER),"дождались");
PhantomPackTown.forget(l);go(l,now);PhantomPackTown.onChat(h,"да");p.leave(h);Player n=new Player();n.living=true;p.members.add(n);n.party=p;int was=said.size();is(false,go(l,now+PhantomPackTownModel.ANSWER),"нового не спрашивали");is(was+1,said.size(),"спросили");p.leave(n);p.members.add(h);h.party=p;
// Согласились, но не отбились за пять минут — спрашивают снова; передумать можно, пока не ушли.
PhantomPackTown.forget(l);go(l,now-60000);PhantomPackTown.onChat(h,"го в город");PhantomPackTown.onChat(g,"го в город");is(true,go(l,now),"оба за");is(true,PhantomPackTown.onChat(g,"не"),"и передумал, хоть и поздно");is(false,go(l,now+1000),"стоят");
PhantomPackTown.onChat(g,"го в город");is(false,go(l,now+PhantomPackTownModel.AGAIN+5000),"старое согласие не в счёт");
// Его спросили и «отходим?»: «да» — про отход.
PhantomPackTown.forget(l);p.leave(h);go(l,now);PhantomPartyRetreat.asked=g;is(false,PhantomPackTown.onChat(g,"да"),"это про отход");is(false,go(l,now+100),"в город не звал");is(true,PhantomPackTown.onChat(g,"го в город"),"а это про город");PhantomPartyRetreat.asked=null;p.members.add(h);h.party=p;
// Живой уже в городе сам — спрашивать незачем.
PhantomPackTown.forget(l);p.leave(h);g.town=true;g.x=90000;is(true,go(l,now),"он уже там");}}""")

    def test_trip(self):
        """Срок стоит; ждут друг друга, но не вечно; погиб или вышел — не ждут; живого в городе ждут у гейткипера, оставшегося на споте — нет."""
        run_java(self, WORLD + "public class Check{" + IS + """
static Player l,b,c,g;static Party p;static long t;
static void start(boolean guest){l=new Player();b=new Player();c=new Player();g=new Player();g.living=true;p=guest?new Party(l,b,c,g):new Party(l,b,c);t=1000000;PhantomHunterParty.paused=0;PhantomPackLeader.paused=0;PhantomPackTown.begin(l,List.of(l,b,c),"low supplies",true,t);l.town=b.town=c.town=true;}
static void run(long ms){for(long end=t+ms;t<end;){t+=2000;PhantomPackTown.tick(l,l.town,t);}}
static PhantomPackTown.Stage at(Player x){return PhantomPackTown.stage(x);}
public static void main(String[] a){
start(false);is(PhantomPackTown.Stage.TOWN,at(b),"в городе");run(20000);is(20000L,PhantomHunterParty.paused,"срок стоит");is(20000L,PhantomPackLeader.paused,"и срок места");
PhantomPackTown.ready(b,t);PhantomPackTown.ready(b,t);is(1L,PhantomCompanionManager.said.stream().filter(s->s.contains("у гейта, жду")).count(),"сказал раз");run(60000);is(PhantomPackTown.Stage.TOWN,at(b),"ждёт остальных");
PhantomPackTown.ready(l,t);PhantomPackTown.ready(c,t);run(2000);is(PhantomPackTown.Stage.BACK,at(l),"все в сборе");long was=PhantomHunterParty.paused;
l.town=false;PhantomPackTown.returned(l);run(10000);is(was,PhantomHunterParty.paused,"ведущий на споте — время снова идёт");is(true,PhantomPackTown.travels(b),"остальные ещё нет");is(false,PhantomPackTown.travels(l),"а он уже качается");
PhantomPackTown.returned(b);PhantomPackTown.returned(c);run(2000);is(false,PhantomPackTown.travels(c),"поход кончился");
is(false,PhantomPackTown.leaves(l,"low supplies",true,true,t+60000),"сразу снова в город не идут");is(true,PhantomPackTown.leaves(l,"low supplies",true,true,t+PhantomPackTownModel.REST),"потом — можно");
// Один застрял: через пять минут уходят без него, вернётся сам.
start(false);PhantomPackTown.ready(l,t);PhantomPackTown.ready(b,t);run(PhantomPackTownModel.WAIT-2000);is(PhantomPackTown.Stage.TOWN,at(l),"ещё ждут");run(4000);is(PhantomPackTown.Stage.BACK,at(l),"дольше пяти минут не ждут");is(PhantomPackTown.Stage.BACK,at(c),"и он заканчивает");
// Никто не готов — тоже не вечно.
start(false);run(PhantomPackTownModel.LIMIT+2000);is(PhantomPackTown.Stage.BACK,at(l),"общий предел");
// Погиб и вышел из пати — не ждут.
start(false);PhantomPackTown.ready(l,t);b.dead=true;p.leave(c);run(2000);is(PhantomPackTown.Stage.BACK,at(l),"погибшего и ушедшего не ждут");is(PhantomPackTown.Stage.NONE,at(c),"ушедший — сам по себе");PhantomPackTown.returned(l);p.leave(b);run(2000);is(false,PhantomPackTown.travels(b),"из игры вышел — поход закрыт");
// Живой в городе: пока не у гейткипера — ждут; остался на споте — минуту.
start(true);g.town=true;g.x=8000;for(Player x:List.of(l,b,c))PhantomPackTown.ready(x,t);run(120000);is(PhantomPackTown.Stage.TOWN,at(l),"живой закупается");is(false,PhantomPackTown.guestStays(l),"он тут");g.x=500;run(2000);is(PhantomPackTown.Stage.BACK,at(l),"подошёл — летят");
start(true);for(Player x:List.of(l,b,c))PhantomPackTown.ready(x,t);run(50000);is(PhantomPackTown.Stage.TOWN,at(l),"вдруг ещё жмёт свиток");run(14000);is(PhantomPackTown.Stage.BACK,at(l),"остался на споте — к нему");is(true,PhantomPackTown.guestStays(l),"он там");g.dead=true;is(true,PhantomPackTown.guestStays(l),"и лёг там же");
start(true);g.town=true;g.x=8000;for(Player x:List.of(l,b,c))PhantomPackTown.ready(x,t);run(PhantomPackTownModel.WAIT+2000);is(PhantomPackTown.Stage.BACK,at(l),"и живого не вечно");
// Лидера взял живой: похода больше нет.
start(true);p.members.remove(g);p.members.add(0,g);PhantomPackTown.tick(l,true,t+2000);is(PhantomPackTown.Stage.NONE,at(b),"ведёт другой");
// Ведущего забрала осада: своего тика у него нет. Три минуты ждут, потом расходятся; сам он пати не держит.
start(false);PhantomPackTown.ready(b,t);PhantomPackTown.checkLeader(b,t+PhantomPackTown.LEADER_BUSY-1);is(PhantomPackTown.Stage.TOWN,at(b),"дуэль короче");is(null,PhantomHunterParty.parted,"пати цела");
run(4000);PhantomPackTown.checkLeader(b,t+100000);is(null,PhantomHunterParty.parted,"тик был недавно");PhantomPackTown.checkLeader(b,t+PhantomPackTown.LEADER_BUSY);is("ведущий занят другим",PhantomHunterParty.parted,"разошлись");is(false,PhantomPackTown.travels(b),"никто не стоит");
// После матча его вернули прямо на спот: остальные — за ним. Рядового с арены — тоже не ждут в городе.
start(false);PhantomPackTown.tick(l,false,t+2000);is(false,PhantomPackTown.travels(l),"ведущий уже не в городе");is(PhantomPackTown.Stage.BACK,at(b),"и остальным пора");
start(false);PhantomPackTown.tick(b,false,t+2000);is(false,PhantomPackTown.travels(b),"его дело в городе кончено");is(PhantomPackTown.Stage.TOWN,at(c),"остальные закупаются");}}""")

    def test_way_back(self):
        """Тот же спот, если по силам и свободен; к оставшемуся живому — всегда. Перелёт каждый платит сам, ушедшего ногами догоняют."""
        run_java(self, """
class HuntSpot{String name;boolean pack,bad;Location entry=new Location(90000,0,0);HuntSpot(String n){name=n;}}
class Hunter{HuntSpot packSpot,guestSpot;List<Location> walkRoute=List.of();boolean needBuff,leapPays,gatekeeperRisky;int recruiterId,roams,walkFails;long walkBackUntil,leapSince,strandedSince,lastTown;Phase phase=Phase.TOWN;HuntSpot spot,gatekeeperSpot;Object template="t";Location gatekeeperAt;boolean choresDone=true;long phaseUntil=Long.MAX_VALUE,lastActive;HuntSpot remembered;Player player;}
enum Phase{HUNT,TOWN,PARTY,STORE}
class Location{int x;Location(int x,int y,int z){this.x=x;}}
class Party{List<Player> m=new ArrayList<>();boolean isLeader(Player p){return m.get(0)==p;}Player getLeader(){return m.get(0);}}
class Player{boolean poor,goods;long getAdena(){return 0;}String name;Party party;int x,fees,flights;boolean dead,tele,sits;Player(String n,Party p){name=n;party=p;p.m.add(this);}String getName(){return name;}Party getParty(){return party;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}
 boolean isTeleporting(){return tele;}boolean isDead(){return dead;}boolean isSitting(){return sits;}void standUp(){sits=false;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}void teleToLocation(Location l,boolean r){x=l.x;flights++;}double calculateDistance2D(Location l){return Math.abs(x-l.x);}int getLevel(){return 50;}boolean isInParty(){return true;}}
class PhantomPackTown{enum Stage{NONE,TOWN,BACK}static boolean guest;static Set<Player> back=new HashSet<>();static List<Player> ready=new ArrayList<>();static boolean travels(Player p){return !back.contains(p);}static void returned(Player p){back.add(p);}static boolean guestStays(Player p){return guest;}static boolean guestAlone(Player p){return guest&&p.x<80000;}static void ready(Player p,long now){ready.add(p);}}
class PhantomPacks{static boolean avoid(Player p,HuntSpot s){return s.bad;}static boolean needsPack(HuntSpot s){return s.pack;}static String why(Player p,HuntSpot s){return "";}}
class PhantomHardSpots{static boolean avoid(Player p,HuntSpot s,long now){return s.bad;}}class PhantomScarcity{static boolean leaves(Player p,HuntSpot s){return s.bad;}}class PhantomCompat{static boolean isInTown(Player p){return true;}}class PhantomHunterOutfit{static void clearMana(Player p){}}
class PhantomPartyMind{enum State{READY,FALLEN}static State state(Player p,long now){return State.READY;}}
class PhantomHuntersConfig{static boolean HUNTER_SPOT_FLOORS,HUNTER_TOWN_ROADS;static int HUNTERS_PER_SPOT=2;}class PhantomSpotFloors{}
class HuntSpotData{static HuntSpotData getInstance(){return new HuntSpotData();}PhantomSpotFloors floors(){return null;}static boolean near(PhantomSpotFloors f,HuntSpot a,HuntSpot b){return a==b;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}Player getPhantom(Object t){return Check.players.get(t);}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomCompanionManager{static String said;static List<Object> done=new ArrayList<>();static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}void townDone(Object t,long now){done.add(t);}static void partySayAsIs(Player p,String s){said=s;}static void partySay(Player p,String s){said=s;}}
class PhantomFares{static boolean lends;static boolean borrow(Player p,Location to){if(lends)p.poor=false;return lends;}}
class PhantomHunterParty{static List<String> gone=new ArrayList<>();static PhantomHunterParty getInstance(){return new PhantomHunterParty();}void pull(Player p,long now){gone.add(p.name);p.party.m.remove(p);}void part(Player p,String why,long now){gone.add("part "+p.name);}}
class PhantomPartyLead{static int back;static void backFromTown(Player p,long now){back++;}}
class PhantomEnchantMarket{static void leftTown(Player p){}}
class AutoUseTaskManager{static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}void startAutoUseTask(Player p){}}
class PhantomHunterManager{}
public class Check{static final Logger LOGGER=Logger.getAnonymousLogger();static{LOGGER.setLevel(Level.OFF);}static final int PACK_FOLLOWS=3000;static Map<Object,Player> players=new HashMap<>();final Map<String,Hunter> _hunters=new HashMap<>();static boolean gate=true;
static HuntSpot other=new HuntSpot("другое");HuntSpot packSpot(Hunter h,Player p,long now){return other;}static void rememberPack(Hunter h,Player p,HuntSpot s){h.remembered=s;}
static boolean payTrip(Player p,Location to){if(p.poor)return false;p.fees++;return true;}static boolean sellTrip(Hunter h,Player p,Location to){if(p.goods)p.poor=p.goods=false;return !p.poor;}static long roadCost(Hunter h,Player p,HuntSpot s,long now){return p.poor?-1:0;}static boolean returns(Hunter h,Player p,HuntSpot s,long now){return !p.poor;}static final String NO_FARE="нет денег";static void clearGatekeeper(Hunter h){h.gatekeeperSpot=null;}static boolean atPackGate(Hunter h,Player p,long now){return gate;}
static final int WALK_TRAVEL=12000,WALK_RANGE=6000;static final long WALK_BACK_TIMEOUT=1,STRANDED=45000;static int shy(Hunter h,long now){return 0;}static boolean outgrown(HuntSpot s,int level,int shy,Object t){return s.bad;}static void closeStore(Hunter h,Player p){}static void stop(Player p){}static boolean startWalk(Hunter h,Player p,HuntSpot s,boolean nearby){return false;}static boolean partyAttacked(Player p){return false;}
static void travel(Hunter h,Player p,HuntSpot s){h.gatekeeperSpot=s;}
static HuntSpot questSpot(Hunter h,Player p,HuntSpot s){return null;}
""" + "".join(method("HunterManager", head) for head in ("private boolean townWithPack(", "private boolean departs(", "private static void rejoin(", "private void leadBack(", "private boolean taken(", "private void backToHunt(", "private static boolean toGuest(", "private static void forsake(", "private static boolean closedMeanwhile(", "private static boolean stranded(")) + IS + """
Hunter h,m;Player l,b;HuntSpot spot;
Hunter add(Player p,HuntSpot s){Hunter x=new Hunter();x.template=p;x.spot=s;x.player=p;_hunters.put(p.name,x);players.put(p,p);return x;}
void fresh(){PhantomPackTown.back.clear();PhantomPackTown.guest=false;PhantomPackTown.ready.clear();_hunters.clear();players.clear();Party p=new Party();l=new Player("l",p);b=new Player("b",p);spot=new HuntSpot("дом");h=add(l,spot);m=add(b,spot);}
public static void main(String[] a){Check c=new Check();var BACK=PhantomPackTown.Stage.BACK;var TOWN=PhantomPackTown.Stage.TOWN;
// Дела не сделаны: в городе — своим чередом, пора назад — без прогулок.
c.fresh();c.m.choresDone=false;is(false,c.townWithPack(c.m,c.b,TOWN,5),"делает дела");is(Long.MAX_VALUE,c.m.phaseUntil,"не торопят");is(false,c.townWithPack(c.m,c.b,BACK,5),"делает дела");is(5L,c.m.phaseUntil,"торопят");
// К гейткиперу и ждать.
c.m.choresDone=true;gate=false;is(true,c.townWithPack(c.m,c.b,TOWN,5),"идёт");is(0,PhantomPackTown.ready.size(),"ещё не дошёл");gate=true;c.townWithPack(c.m,c.b,TOWN,5);is(List.of(c.b),PhantomPackTown.ready,"у гейткипера");
// Ведущий ещё в городе — рядовой ждёт; улетел — летит за ним и платит сам, один раз.
c.townWithPack(c.m,c.b,BACK,5);is(Phase.TOWN,c.m.phase,"без ведущего не уходит");c.townWithPack(c.h,c.l,BACK,5);is(c.spot,c.h.spot,"тот же спот");is(Phase.HUNT,c.h.phase,"повёл");is(1,PhantomPartyLead.back,"живого ждут заново");
c.townWithPack(c.m,c.b,BACK,5);is(Phase.TOWN,c.m.phase,"ведущий ещё у гейткипера");c.h.gatekeeperSpot=null;c.h.spot=null;c.townWithPack(c.m,c.b,BACK,5);is(Phase.TOWN,c.m.phase,"ведущий выбирает место");c.h.spot=c.spot;c.l.x=90000;c.l.tele=true;c.townWithPack(c.m,c.b,BACK,5);is(0,c.b.fees,"летит");c.l.tele=false;
c.townWithPack(c.m,c.b,BACK,5);is(1,c.b.fees,"заплатил");is(90000,c.b.x,"рядом с ведущим");is(Phase.PARTY,c.m.phase,"в строю");is(List.of(c.b),PhantomCompanionManager.done,"дела сделаны: в городе с пати их не повторят");is(true,c.m.lastTown>0,"и сумку второй раз не разгружает");is(false,PhantomPackTown.travels(c.b),"поход для него кончился");
// Ведущий ушёл ногами — следом и даром.
c.fresh();c.townWithPack(c.h,c.l,BACK,5);c.h.gatekeeperSpot=null;c.l.x=800;c.townWithPack(c.m,c.b,BACK,5);is(0,c.b.fees+c.b.flights,"ногами");is(Phase.PARTY,c.m.phase,"в строю");
// Место заняли: пачечное меняют на пачечное, обычное ищут как всегда. Свои и рядовые чужой пачки в счёт не идут.
for(boolean pack:new boolean[]{true,false}){c.fresh();c.spot.pack=pack;Player x=new Player("x",new Party()),y=new Player("y",new Party());c.add(x,c.spot).phase=Phase.HUNT;c.add(y,c.spot).phase=Phase.PARTY;is(false,c.taken(c.spot,c.l),"один чужой");c._hunters.get("y").phase=Phase.HUNT;is(true,c.taken(c.spot,c.l),"двое чужих");
 PhantomPackTown.guest=true;c.townWithPack(c.h,c.l,BACK,5);is(c.spot,c.h.spot,"живой остался там — к нему");PhantomPackTown.guest=false;c.h.phase=Phase.TOWN;c.townWithPack(c.h,c.l,BACK,5);is(pack?other:null,c.h.spot,"занято");is(pack?other:null,c.h.remembered,"и помнит новое");}
// Живой остался на месте, которое без него не по силам: к нему, и по дороге не передумают. Дошли — судят как обычно.
c.fresh();c.spot.pack=c.spot.bad=true;PhantomPackTown.guest=true;c.townWithPack(c.h,c.l,BACK,5);is(c.spot,c.h.spot,"живого не бросают");is(true,PhantomCompanionManager.said.contains("обратно на дом"),"и сказал правду");
is(false,closedMeanwhile(c.h,c.l),"у гейткипера не передумал");is(c.spot,c.h.gatekeeperSpot,"летит туда");c.h.gatekeeperSpot=null;c.h.packSpot=c.spot;is(false,stranded(c.h,c.l,1000),"в дороге");is(false,stranded(c.h,c.l,1000+STRANDED),"и пешком не бросает");
c.l.x=90000;is(false,stranded(c.h,c.l,200000),"дошёл");is(null,c.h.guestSpot,"дальше — обычные правила");is(true,stranded(c.h,c.l,200000+STRANDED),"слабой пачке тут не место");
c.fresh();c.spot.bad=true;PhantomPackTown.guest=true;c.townWithPack(c.h,c.l,BACK,5);PhantomPackTown.guest=false;is(true,closedMeanwhile(c.h,c.l),"живой ушёл — и незачем туда");
// Рядовому не на что лететь следом (4.244): сдаёт, что есть; нечего — говорит, выходит и остаётся зарабатывать у города.
c.fresh();c.b.poor=c.b.goods=true;PhantomPackTown.back.add(c.l);c.l.x=90000;c.townWithPack(c.m,c.b,BACK,5);is(90000,c.b.x,"сдал и долетел");is(1,c.b.fees,"заплатил");
c.fresh();c.b.poor=true;PhantomPackTown.back.add(c.l);c.l.x=90000;c.townWithPack(c.m,c.b,BACK,5);is(0,c.b.flights,"в долг не летит");is(List.of("b"),PhantomHunterParty.gone,"вышел");is(Phase.HUNT,c.m.phase,"дальше сам");is(null,c.m.spot,"ищет место рядом");is(true,PhantomCompanionManager.said.contains("не наскрёб"),"и сказал");is(false,PhantomPackTown.travels(c.b),"его не ждут");
// Ведущему не хватает на дорогу к живому: займёт у своих, а не у кого — говорит причину и прощается, а не улетает молча.
c.fresh();PhantomHunterParty.gone.clear();PhantomPackTown.guest=c.l.poor=PhantomFares.lends=true;c.townWithPack(c.h,c.l,BACK,5);is(c.spot,c.h.gatekeeperSpot,"занял и летит к живому");is(List.of(),PhantomHunterParty.gone,"пати цела");
c.fresh();PhantomPackTown.guest=c.l.poor=true;PhantomFares.lends=false;c.townWithPack(c.h,c.l,BACK,5);is(List.of("part l"),PhantomHunterParty.gone,"расходятся");is(true,PhantomCompanionManager.said.contains("не хватает"),"причину сказал");is(null,c.h.spot,"и туда не летит");is(null,c.h.guestSpot,"забыл");
c.fresh();c.spot.pack=true;c.spot.bad=true;c.townWithPack(c.h,c.l,BACK,5);is(other,c.h.spot,"не по силам");is(true,PhantomCompanionManager.said.contains("другое"),"сказал куда");}}""")

    def test_what_is_worth_a_trip(self):
        """Запас и перегруз — да; тот, кому закупка не поможет, пачку за собой не водит."""
        run_java(self, """class Hunter{long lastTown;Object template;}class Player{long adena;int arrows,shots,spirits;long getAdena(){return adena;}}class PhantomHuntersConfig{static int HUNTER_AMMO_COUNT=3000,HUNTER_SHOT_COUNT=2000;}
class PhantomHunterOutfit{static boolean bow=true;static int RESTOCK_MIN=100;static int secondShot(Player p){return bow?0:3;}static int spiritToo(Player p,boolean b){return 3;}static boolean spiritToo(Player p){return !bow;}static int ammoId(Player p){return bow?1:0;}static int shotId(Player p){return 2;}static int shotToBuy(Player p){return shotId(p);}static long shotsHeld(Player p){return p.shots;}static long count(Player p,int id){return id==1?p.arrows:id==2?p.shots:id==3?p.spirits:0;}static boolean sold=true;static long price(int id){return !sold?0:id==1?1:50;}static long shotBudget(Player p){return p.adena*30/100;}
""" + method("HunterOutfit", "static double suppliesLeft(") + method("HunterOutfit", "static boolean canRestock(") + method("HunterOutfit", "static long shotShare(") + method("HunterOutfit", "static boolean restockHelps(") + method("HunterOutfit", "private static boolean affords(") + """}
public class Check{static final long TOWN_COOLDOWN=60000,PACK_LOAN=1800000;static String town;static boolean heavy;static double lowSupplies(Object t){return 0.2;}String townReason(Hunter h,Player p,long now){return town;}static boolean newPressure(Hunter h,Player p){return heavy;}
""" + method("HunterManager", "private String packReason(") + IS + """
public static void main(String[] a){Check c=new Check();Hunter h=new Hunter();Player p=new Player();is(null,c.packReason(h,p,700000),"незачем");heavy=true;is("inventory pressure",c.packReason(h,p,700000),"перегруз");is(null,c.packReason(h,p,50000),"только что из города");heavy=false;
town="summon crystals";is(town,c.packReason(h,p,700000),"кристаллы");
town="low supplies";p.arrows=3000;p.adena=10000;is(null,c.packReason(h,p,700000),"стрелы полны, а на сосы не хватит");heavy=true;is("inventory pressure",c.packReason(h,p,700000),"но от перегруза пойдёт");heavy=false;p.shots=250;p.adena=100000;is(null,c.packReason(h,p,700000),"на половину запаса не хватит — через десять минут снова");
p.adena=200000;is(town,c.packReason(h,p,700000),"хватит");PhantomHunterOutfit.sold=false;is(null,c.packReason(h,p,700000),"в магазине их нет");PhantomHunterOutfit.sold=true;p.adena=2000;p.arrows=200;is(town,c.packReason(h,p,700000),"сосы не по карману, а стрелы — да");
town="out of ammo";p.arrows=0;is(town,c.packReason(h,p,70000),"стрелы");p.adena=0;is(null,c.packReason(h,p,700000),"не на что");is(town,c.packReason(h,p,1800000),"изредка — в долг");
PhantomHunterOutfit.bow=false;p.shots=2000;p.adena=1000000;town="low supplies";
is(town,c.packReason(h,p,700000),"полно соулшотов, нет спиритшотов");
assert PhantomHunterOutfit.suppliesLeft(p)==0 && PhantomHunterOutfit.canRestock(p);
p.adena=20000;is(null,c.packReason(h,p,700000),"на вторую половину бюджета мало");
assert PhantomHunterOutfit.suppliesLeft(p)==1 && PhantomHunterOutfit.canRestock(p) : "а на соулшоты — весь";p.shots=0;p.adena=15000;assert !PhantomHunterOutfit.canRestock(p);p.shots=2000;
p.adena=1000000;p.spirits=1800;is(null,c.packReason(h,p,700000),"есть оба вида");}}""")

    def test_chores_once(self):
        """Ушли из города ногами: напарник ещё в мирной зоне, а дела уже сделал."""
        run_java(self, """class PhantomTemplate{String getName(){return "b";}}enum ZoneId{PEACE}class Player{boolean town=true;String getName(){return "x";}int getLevel(){return 50;}boolean isInsideZone(ZoneId z){return town;}boolean isInCombat(){return false;}boolean isCastingNow(){return false;}boolean isAttackingNow(){return false;}}
class PhantomHunterOutfit{static int times;static List<String> townChores(Player p,PhantomTemplate t,Map<Integer,Integer> u){times++;return List.of();}}
class PhantomCompanionManager{static final Logger LOGGER=Logger.getAnonymousLogger();static{LOGGER.setLevel(Level.OFF);}static final long CHORES_GAP=60000,CHORES_INTERVAL=600000;static class Companion{String name="b";boolean inTown,choresDue;long lastChores;Map<Integer,Integer> unsold=new HashMap<>();}final Map<String,Companion> _companions=new HashMap<>();static String key(String s){return s;}
""" + method("CompanionManager", "private static void townChores(").replace("private static", "static") + method("CompanionManager", "void townDone(") + """}
public class Check{""" + IS + """
public static void main(String[] a){var m=new PhantomCompanionManager();var c=new PhantomCompanionManager.Companion();m._companions.put("b",c);var t=new PhantomTemplate();Player p=new Player(),l=new Player();long now=10000000;
m.townDone(t,now);for(int i=0;i<30;i++)PhantomCompanionManager.townChores(c,t,p,l,now+i*4000);is(0,PhantomHunterOutfit.times,"второй раз не закупается");
p.town=false;PhantomCompanionManager.townChores(c,t,p,l,now+200000);p.town=true;PhantomCompanionManager.townChores(c,t,p,l,now+300000);is(1,PhantomHunterOutfit.times,"пришли снова — как обычно");}}""")

    def test_hero(self):
        """Геройство само пачку в город не ведёт, но раз уж пришли — победитель его заберёт."""
        flags = ("Dead", "FakeDeath", "Teleporting", "InOlympiadMode", "InDuel", "InSiege", "OnEvent", "InStoreMode", "ProcessingTransaction")
        run_java(self, """class PhantomTemplate{boolean isHunter(){return true;}boolean isReaper(){return false;}}
class Player{boolean party;Object getClient(){return null;}boolean isOnline(){return true;}boolean inObserverMode(){return false;}boolean isInParty(){return party;}int getInstanceId(){return 0;}""" + "".join(f"boolean is{flag}(){{return false;}}" for flag in flags) + """}
class PhantomPackTown{static boolean trip;static boolean travels(Player p){return trip;}}class Visit{long retryAt;}interface Services{boolean enabled();boolean unclaimed(Player p);boolean queued(Player p);}
public class Check{static final Map<Player,Visit> VISITS=new HashMap<>();
""" + method("HeroClaim", "private static boolean eligible(") + method("HeroClaim", "static boolean wantsTown(Player player, PhantomTemplate template, long now, Services") + IS + """
public static void main(String[] a){Services s=new Services(){public boolean enabled(){return true;}public boolean unclaimed(Player p){return true;}public boolean queued(Player p){return false;}};Player p=new Player();PhantomTemplate t=new PhantomTemplate();
is(true,wantsTown(p,t,5,s),"один — идёт");p.party=true;is(false,wantsTown(p,t,5,s),"пачку ради этого не ведёт");PhantomPackTown.trip=true;is(true,wantsTown(p,t,5,s),"пришли вместе — заберёт");}}""")
        town = method("HunterManager", "private void town(")
        self.assertLess(town.index("townWithPack("), town.index("PhantomHeroClaim.tick("))
        doc = ROOT / "docs/PHANTOMS.md"  # внутренний: в публичной копии его нет
        self.assertNotIn("геройство. Хлам", doc.read_text(encoding="utf-8") if doc.is_file() else "")

    def test_clock(self):
        """Срок пати и место патилидера в городе стоят; вечер консты — по часам."""
        run_java(self, """class Player{int getObjectId(){return 1;}}
class March{boolean placed;long moveAt=100;}class PhantomPackLeader{static Map<Integer,March> MARCHES=new HashMap<>();""" + method("PackLeader", "static void pause(") + """}
class Group{long until=100;boolean consta,war;}public class Check{final Map<Integer,Group> _groups=new HashMap<>();""" + method("HunterParty", "void pause(") + method("HunterParty", "boolean staysTogether(") + IS + """
public static void main(String[] a){Check c=new Check();Player p=new Player();c.pause(p,5);is(false,c.staysTogether(p),"пати нет");Group g=new Group();c._groups.put(1,g);c.pause(p,5);is(105L,g.until,"стоит");g.consta=true;c.pause(p,5);is(105L,g.until,"конста");is(true,c.staysTogether(p),"и конста ходит вместе");g.war=true;is(false,c.staysTogether(p),"вылазка");
PhantomPackLeader.pause(p,5);March m=new March();PhantomPackLeader.MARCHES.put(1,m);PhantomPackLeader.pause(p,5);is(100L,m.moveAt,"ещё не пришли");m.placed=true;PhantomPackLeader.pause(p,5);is(105L,m.moveAt,"место");}}""")

    def test_wiring(self):
        hunter = source("HunterManager")
        self.assertLess(hunter.index("PhantomPackTown.tick(player, hunter.phase == Phase.TOWN, now);"), hunter.index("PhantomHunterParty.getInstance().check(player, (hunter.phase == Phase.HUNT) || PhantomPackTown.travels(player), now);"))
        self.assertIn("!PhantomPackTown.handles(player)", hunter[hunter.index("newPressure(hunter, player) && !PhantomHunterLoot.hasHumanParty(player)"):][:120])
        self.assertIn("PhantomPackTown.handles(player) ? null : townReason(hunter, player, now)", hunter)
        choice = method("HunterManager", "private boolean apply(")
        self.assertLess(choice.index("PhantomPackTown.handles(player)"), choice.index("switch (choice.decision)"))
        town = method("HunterManager", "private void town(")
        self.assertLess(town.index("townWithPack("), town.index("PhantomFavors.getInstance()"))
        # Лавка, событие, рыбалка и чужая прогулка — не для похода с пачкой.
        for later in ("goToEvent(", "goShopping(", "goToStore(", "PhantomFishing.start("):
            self.assertLess(town.index("if (pack != PhantomPackTown.Stage.NONE)"), town.index(later), later)
        companions = method("CompanionManager", "private void think(")
        self.assertLess(companions.index("PhantomPackTown.travels(phantom)"), companions.index("retreats(companion"))
        chat = source("Chat")
        self.assertLess(chat.index("PhantomPackTown.onChat(speaker, text)"), chat.index("PhantomPartyLead.onChat(speaker, text)"))
        self.assertIn("PhantomPackTown.leaving(owner, now)", method("PartyMind", "static boolean holds("))
        self.assertIn("PhantomPackTown.forget(leader);", method("PackLeader", "static void forget("))
        speech = source("Speech")
        for line in re.findall(r'"([^"\n]*[а-я][^"\n]*)"', body("PackTown").replace("ведущий занят другим", "")):
            self.assertTrue(f'EN.put("{line}"' in speech, line)

    def test_key(self):
        self.assertIn("\nHunterPackTown = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterPackTown": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        self.assertEqual([s["key"] for s in table["switches"] if s["id"] == "packtown"], ["HunterPackTown"])
        self.assertTrue(any("packtown" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))


if __name__ == "__main__":
    unittest.main()
