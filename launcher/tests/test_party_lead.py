# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пешка-патилидер с живыми в пати (docs/PHANTOMS.md, 4.231)."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


def pure():
    """Слова и просьбы — без мира."""
    text = source("PartyLead")
    head = text[text.index("	private static final long PAUSE"):text.index("	private static final Map<Player, Talk> TALKS")]
    asks = method("PartyLead", "static boolean wantsLead(")
    speech = text[text.index("	static Line next(Talk talk"):text.index("	/** Живой согласился идти в пати")]
    return head + asks + speech


class PartyLead(unittest.TestCase):
    def test_who_wants_to_lead(self):
        """«Я поведу» и «дай лидера» — просьба; «веди», «лидер где?» и «дай бафы» — нет."""
        run_java(self, """import java.util.*;import java.util.regex.*;
class PhantomPartyMind{enum State{READY,FALLEN,PAUSE}}
public class Check{""" + pure() + """
public static void main(String[] a){for(String s:List.of("я поведу","давай я поведу","Дай лидера!","дай мне лд","кинь лидерку","лидера мне","передай лидера плз","можно я поведу?","let me lead","pass lead","give me the lead","я сам поведу"))if(!wantsLead(s))throw new AssertionError("просьба: "+s);
for(String s:List.of("веди","ты веди","лидер где?","дай бафы","дай ману","поведу кота к врачу","кто лидер","а кто поведет","leader is afk","дай лидокаин"))if(wantsLead(s))throw new AssertionError("не просьба: "+s);}}""")

    def test_everyone_has_his_own_time(self):
        """Двое живых в дороге: выгоняют того, у кого вышли восемь минут, второго ждут. Рядом хоть один — отставшего не торопят. Не пачка — как раньше, расходятся, когда вышло у всех."""
        lead = "".join(method("PartyLead", head) for head in ("static boolean tick(", "private static long patience(", "static boolean overdue(", "static boolean waits(", "static void welcome(", "private static List<Player> guests(", "private static double apart("))
        text = source("PartyLead")
        const = "".join(re.search(r"\t(?:private )?static final \w+ " + n + r" = \d+;", text).group() for n in ("LOST", "BACK", "PATIENCE", "ROAD", "TICK_GAP"))
        run_java(self, """
class Monster{String getName(){return "";}boolean isAlikeDead(){return false;}}class Party{final List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}boolean isLeader(Player p){return all.get(0)==p;}}
class Player{static int ids;final int id=++ids;final String name;final boolean living;int x;Party party;Player(String n,boolean l,Party p){name=n;living=l;party=p;p.all.add(this);}int getObjectId(){return id;}String getName(){return name;}Party getParty(){return party;}boolean isInParty(){return party!=null;}boolean isOnline(){return true;}boolean isDead(){return false;}int getInstanceId(){return 0;}Object getTarget(){return null;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}void leaveParty(){party.all.remove(this);party=null;}}
class PhantomCompanionManager{static boolean living(Player p){return p.living;}static void partySayAsIs(Player p,String s){}static void whisper(Player a,Player b,String s){}}class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return s;}}class PhantomPartyRetreat{static boolean active(Player p){return false;}}class PhantomPartyMind{enum State{READY,FALLEN,PAUSE}static State state(Player p,long now){return State.READY;}}class PhantomPartyHunt{static boolean tough(Monster m,Player p){return false;}}class PhantomHunterManager{static boolean road;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean onTheWay(Player p){return road;}}class PhantomPackCall{static boolean on=true;static boolean enabled(){return on;}}
class PhantomHunterParty{static final PhantomHunterParty one=new PhantomHunterParty();static PhantomHunterParty getInstance(){return one;}static class Group{boolean pack=true,guest;}final Map<Integer,Group> _groups=new HashMap<>();boolean gone;void guest(Player p,long now){_groups.get(p.id).guest=true;}void guestGone(Player p){}void disband(Player p,Group g,String why,long now){gone=true;}""" + method("HunterParty", "void lostGuest(") + method("HunterParty", "boolean goesOn(") + """}
class PhantomPartyLead{static final Logger LOGGER=Logger.getLogger("x");static{LOGGER.setLevel(Level.OFF);}static boolean enabled(){return true;}static final Map<Player,Talk> TALKS=new HashMap<>();record Look(String a,PhantomPartyMind.State b,String c,String d,String lost){}record Line(String text,String arg){}static String asked;static Line next(Talk t,Look l,long now){asked=l.lost();return null;}
""" + const + text[text.index("\tstatic final class Talk"):text.index("\tprivate static final Map<Player, Talk> TALKS")] + lead + """}
public class Check{static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}static long now=1000000;static Player leader;static void run(long seconds){for(long i=0;i<seconds;i+=2){now+=2000;if(PhantomPartyLead.tick(leader,"Поле",now))PhantomHunterParty.one.lostGuest(leader,now);}}
static Party start(){Party p=new Party();leader=new Player("лидер",false,p);new Player("пешка",false,p);PhantomHunterParty.one._groups.put(leader.id,new PhantomHunterParty.Group());return p;}
public static void main(String[] a){Party party=start();Player one=new Player("А",true,party);one.x=9000;PhantomPartyLead.welcome(leader,one,"Поле",now);run(230);Player two=new Player("Б",true,party);two.x=9000;PhantomPartyLead.welcome(leader,two,"Поле",now);run(240);check(one.party!=null&&PhantomPartyLead.waits(leader),"ждут обоих");run(20);check(one.party==null,"у А вышли восемь минут");check(two.party==party&&PhantomHunterParty.one._groups.get(leader.id).guest,"Б ещё в дороге");run(200);check(two.party==party,"и ему дают его восемь");run(40);check(two.party==null&&!PhantomHunterParty.one._groups.get(leader.id).guest&&!PhantomHunterParty.one.gone,"пачка идёт дальше");
party=start();one=new Player("А",true,party);two=new Player("Б",true,party);two.x=9000;run(2000);check(two.party==party&&!PhantomPartyLead.waits(leader),"рядом А — Б не торопят");one.x=9000;run(470);check(one.party==party&&two.party==party,"срок пошёл, когда ушёл последний");run(20);check(one.party==null&&two.party==null,"вышел у обоих");
// Отстал на 2000 — ещё рядом, но кто потерялся, тот вернулся только с 1500.
party=start();one=new Player("А",true,party);one.x=2000;run(10);check(!PhantomPartyLead.waits(leader),"рядом");one.x=2600;run(4);one.x=2000;run(4);check(PhantomPartyLead.waits(leader)&&PhantomPartyLead.asked.equals("А"),"ещё не вернулся");one.x=1400;run(4);check(!PhantomPartyLead.waits(leader),"вернулся");
// Гость едет на место, а ведущий десять минут пробивается по дороге: его срок ещё не пошёл, и «ты где?» не спрашивают. Дошёл — восемь минут, и прощаются с ним одним.
party=start();one=new Player("А",true,party);one.x=9000;PhantomPartyLead.welcome(leader,one,"Поле",now);PhantomHunterManager.road=true;run(600);check(one.party==party&&PhantomPartyLead.asked==null,"ведущий сам в дороге");PhantomHunterManager.road=false;run(470);check(one.party==party&&"А".equals(PhantomPartyLead.asked),"на месте ждут восемь минут");run(20);check(one.party==null&&party.all.size()==2&&!PhantomHunterParty.one.gone,"прощаются с ним одним");
// Шёл рядом и отстал в дороге: его ждут стоя, и его время идёт, иначе пачка стояла бы вечно.
party=start();one=new Player("А",true,party);two=new Player("Б",true,party);two.x=9000;run(4);one.x=9000;PhantomHunterManager.road=true;run(470);check(one.party==party,"ждут");run(20);check(one.party==null&&two.party==party,"отставшего отпустили, а едущего ждут");PhantomHunterManager.road=false;run(470);check(two.party==party,"его восемь минут");run(20);check(two.party==null,"вышли и они");
// Обычная пати пешки: пока у одного есть время, ждут.
PhantomPackCall.on=false;party=start();one=new Player("А",true,party);one.x=9000;run(230);two=new Player("Б",true,party);two.x=9000;run(270);check(!PhantomHunterParty.one.gone,"Б ещё ждут");run(230);check(PhantomHunterParty.one.gone,"вышло у всех — расходятся");}}""")

    def test_what_he_says(self):
        """Говорит о важном и не тараторит: отдых, лежачий, дорога, толстый моб, отставший."""
        run_java(self, """import java.util.*;import java.util.regex.*;
class PhantomPartyMind{enum State{READY,FALLEN,PAUSE}}
public class Check{""" + pure() + """
static long now=1000;static Talk talk=new Talk();static String say(String spot,PhantomPartyMind.State state,String fallen,String tough,String lost){Line line=next(talk,new Look(spot,state,fallen,tough,lost),now);return line==null?"":String.format(line.text(),line.arg());}
static void is(String got,String want){if(!got.contains(want)||(want.isEmpty()&&!got.isEmpty()))throw new AssertionError(now+": «"+got+"» вместо «"+want+"»");}
public static void main(String[] a){var READY=PhantomPartyMind.State.READY;var PAUSE=PhantomPartyMind.State.PAUSE;var FALLEN=PhantomPartyMind.State.FALLEN;
is(say("Поле",READY,null,null,null),"");
now+=2000;is(say("Поле",READY,null,"Чемпион",null),"Чемпион толстый");now+=2000;is(say("Поле",READY,null,"Чемпион",null),"");now+=20000;is(say("Поле",READY,null,"Чемпион",null),"");
now+=2000;is(say("Поле",PAUSE,null,null,null),"передых");now+=20000;is(say("Поле",PAUSE,null,null,null),"");now+=20000;is(say("Поле",READY,null,null,null),"погнали");
// Лежачий важнее молчания; повторно о нём же — нет.
now+=1000;is(say("Поле",FALLEN,"Вася",null,null),"поднимаем Вася");now+=2000;is(say("Поле",FALLEN,"Вася",null,null),"");
// Место сменилось, пока молчал: скажет, как только можно.
now+=1000;is(say("Лес",READY,null,null,null),"");now+=20000;is(say("Лес",READY,null,null,null),"двигаем на Лес");
now+=20000;is(say("Лес",READY,null,null,"Петя"),"Петя, ты где");now+=20000;is(say("Лес",READY,null,null,"Петя"),"");now+=90000;is(say("Лес",READY,null,null,"Петя"),"Петя, ты где");}}""")

    def test_waits_on_the_road(self):
        """В дороге ждут того, кто шёл рядом и отстал. Живой, который едет на место с другого конца мира, пачку не держит."""
        text = source("PartyLead")
        run_java(self, """import java.util.*;import java.util.logging.Logger;import java.util.regex.*;
""" + text[text.index("final class PhantomPartyLead"):] + """
class PhantomHuntersConfig{static boolean HUNTER_LEADS_PLAYERS=true;}
class Monster{boolean isAlikeDead(){return false;}String getName(){return "";}}
class Player{static int next;final int id=++next;double x;boolean live;Party party;Player(double at,boolean l){x=at;live=l;}int getObjectId(){return id;}String getName(){return "p"+id;}Party getParty(){return party;}boolean isInParty(){return party!=null;}boolean isOnline(){return true;}boolean isDead(){return false;}int getInstanceId(){return 0;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}Object getTarget(){return null;}}
class Party{final List<Player> members=new ArrayList<>();List<Player> getMembers(){return members;}boolean isLeader(Player p){return members.get(0)==p;}void changePartyLeader(String n){}Player getLeader(){return members.get(0);}void add(Player... all){for(Player p:all){members.add(p);p.party=this;}}}
class PhantomPartyMind{enum State{READY,FALLEN,PAUSE}static State state(Player p,long now){return State.READY;}}
class PhantomPartyHunt{static boolean tough(Monster m,Player p){return false;}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return s;}}
class PhantomHunterParty{static PhantomHunterParty getInstance(){return new PhantomHunterParty();}void guest(Player p,long now){}void guestGone(Player p){}boolean isLeader(Player p){return true;}boolean isConsta(Player p){return false;}boolean goesOn(Player p){return true;}}
class PhantomPartyRetreat{static boolean active(Player p){return false;}}
class PhantomHunterManager{static final String NO_FARE="нет денег";static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean onTheWay(Player p){return true;}}
class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}static boolean living(Player p){return p.live;}static List<String> said=new ArrayList<>();static void partySay(Player p,String s){said.add(s);}static void partySayAsIs(Player p,String s){}boolean yieldLead(Player a,Player b){return false;}}
public class Check{
static void is(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){
 // Шёл рядом и отстал.
 Player leader=new Player(0,false),beside=new Player(300,true);Party party=new Party();party.add(leader,beside);
 PhantomPartyLead.tick(leader,"Поле",1000);is(!PhantomPartyLead.waitsOnRoad(leader),"рядом — ждать нечего");
 leader.x=5000;PhantomPartyLead.tick(leader,"Поле",2000);is(PhantomPartyLead.waits(leader)&&PhantomPartyLead.waitsOnRoad(leader),"отстал — ждёт");
 beside.x=4000;PhantomPartyLead.tick(leader,"Поле",3000);is(!PhantomPartyLead.waitsOnRoad(leader),"догнал");
 // Пришёл на крик за 10000.
 leader=new Player(0,false);Player far=new Player(10000,true);party=new Party();party.add(leader,far);
 PhantomPartyLead.tick(leader,"Поле",1000);is(PhantomPartyLead.waits(leader)&&!PhantomPartyLead.waitsOnRoad(leader),"едет на место — в дороге не ждёт");
 // Первый отстал, второй ещё едет: ждёт первого. Первый ушёл из пати — не ждёт никого.
 beside=new Player(0,true);party.add(beside);PhantomPartyLead.tick(leader,"Поле",2000);leader.x=4000;PhantomPartyLead.tick(leader,"Поле",3000);is(PhantomPartyLead.waitsOnRoad(leader),"своего ждёт");
 party.members.remove(beside);PhantomPartyLead.tick(leader,"Поле",4000);is(PhantomPartyLead.waits(leader)&&!PhantomPartyLead.waitsOnRoad(leader),"остался тот, кто едет");
 // Встретились — дальше он как все.
 leader.x=9500;PhantomPartyLead.tick(leader,"Поле",5000);leader.x=3000;PhantomPartyLead.tick(leader,"Поле",6000);is(PhantomPartyLead.waitsOnRoad(leader),"после встречи ждёт и его");
 // Про деньги на дорогу он уже сказал сам (4.244): второй раз не прощается.
 PhantomCompanionManager.said.clear();PhantomPartyLead.farewell(leader,PhantomHunterManager.NO_FARE);is(PhantomCompanionManager.said.isEmpty(),"сказал сам");PhantomPartyLead.farewell(leader,"лидер ушёл с кача");is(PhantomCompanionManager.said.size()==1,"прощается");
 leader.party=null;is(!PhantomPartyLead.waitsOnRoad(leader),"пати нет");}}""")

    def test_wiring(self):
        ask = method("HunterManager", "private void partyAsk(")
        self.assertLess(ask.index("PhantomPartyLead.begin("), ask.index(".adopt(other, player)"))
        route = method("Chat", "private boolean route(")
        self.assertLess(route.index("PhantomPartyLead.onChat(speaker, text)"), route.index("PhantomOrders.parse(text)"))
        self.assertIn("PhantomPartyLead.hint(speaker)", route)
        over = method("CompanionManager", "synchronized boolean yieldLead(")
        self.assertLess(over.index("companion.ownerId = human.getObjectId()"), over.index("handedOver(leader)"))
        self.assertLess(over.index("handedOver(leader)"), over.index("adopt(human, leader)"))
        self.assertIn("group.guest", method("HunterParty", "public void check("))
        self.assertIn("\nHunterLeadsPlayers = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterLeadsPlayers": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "hunterleads"]
        self.assertEqual((switch["file"], switch["key"]), ("PhantomHunters.ini", "HunterLeadsPlayers"))
        # У каждой заготовки есть английская.
        speech = source("Speech")
        for line in re.findall(r'new Line\("([^"]+)"|partySay\(leader, (?:"[^"]*"\.equals\(reason\) \? )?"([^"]+)"', source("PartyLead")):
            self.assertIn('EN.put("' + (line[0] or line[1]) + '"', speech)


if __name__ == "__main__":
    unittest.main()
