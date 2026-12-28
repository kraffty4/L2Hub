# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Крик патилидера и ответ «+» (docs/PHANTOMS.md, 4.236)."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


def model():
    text = source("PackCallModel")
    return text[text.index("final class PhantomPackCallModel") + len("final class PhantomPackCallModel\n{"):text.rindex("}")].replace("\tprivate PhantomPackCallModel()\n\t{\n\t}\n", "")


def roles():
    text = source("PartyRoles")
    return "static " + text[text.index("final class PhantomPartyRoles"):]


class PackCalls(unittest.TestCase):
    def test_who_is_taken(self):
        """Уровень, место, второй такой же бард; лекаря и бойца берут всегда. «+» понимают, торговлю и болтовню — нет. Кричат не часто."""
        run_java(self, """import java.util.*;import java.util.regex.*;
import java.util.function.*;
public class Check{""" + model() + roles() + """
static boolean role(String word){return !PhantomPartyRoles.wants("нужен "+word).isEmpty();}static boolean plus(String s){return plus(s,Check::role);}static boolean asks(String s){return asks(s,Check::role);}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
static void is(Guest g,Pack p,Answer want){Answer got=answer(g,p);if(got!=want)throw new AssertionError(g+" "+p+": "+got+" вместо "+want);}
public static void main(String[] a){Pack pack=new Pack(60,Set.of("","SWORDSINGER"),4);
is(new Guest(60,"",false,false),pack,Answer.TAKE);is(new Guest(55,"",false,false),pack,Answer.TAKE);is(new Guest(65,"",false,false),pack,Answer.TAKE);is(new Guest(54,"",false,false),pack,Answer.LEVEL);is(new Guest(66,"",false,false),pack,Answer.LEVEL);
is(new Guest(60,"SWORDSINGER",false,false),pack,Answer.ROLE);is(new Guest(60,"BLADEDANCER",false,false),pack,Answer.TAKE);is(new Guest(60,"",false,false),new Pack(60,Set.of(),0),Answer.FULL);is(new Guest(60,"",true,false),pack,Answer.PARTY);is(new Guest(60,"",true,true),pack,Answer.ENEMY);
for(String s:List.of("+","++","+1","+!","плюс","Плюсую","+ хил","+ хил 45","+ я бд 60 лвл","plus","+me","+ healer 45","+))"))check(plus(s),"ответ: "+s);
for(String s:List.of("+16 продам","+ куплю сосок","продам +4 меч","5+5","привет","+4","+7 лук недорого","","лфм +","+100500","кто на рб +","плюс он ещё и хамит","+ я тоже так думаю","плюс один","+ согласен","+ спасибо"))check(!plus(s),"не ответ: "+s);
for(String s:List.of("+","возьми меня","возьмёшь?","можно к вам?","го","го пати","кинь пати","дай мне инвайт","я с вами","inv me","can i join?","invite plz","можно с вами, я хил 45","хочу к вам"))check(asks(s),"просьба: "+s);
for(String s:List.of("привет","го на квест","я поведу","дай бафы","как дела","куплю соски","где вы","возьмёшь деньги за бафы?","можно вопрос"))check(!asks(s),"не просьба: "+s);
check(!mayShout(0,false,Long.MAX_VALUE,MIN_LEFT)&&mayShout(1,true,GAP,MIN_LEFT)&&!mayShout(1,true,GAP-1,MIN_LEFT)&&!mayShout(3,false,GAP,MIN_LEFT)&&mayShout(3,false,GAP_FOR_OTHERS,Long.MAX_VALUE)&&!mayShout(1,true,Long.MAX_VALUE,MIN_LEFT-1),"как часто");}}""")

    def test_wiring(self):
        for name, head, before in (("TownChat", "public static void onShout(", "isLfm(text)"), ("ChatFlow", "public void onTrade(", "PhantomRequests.onChat("), ("Chat", "public void onWhisper(", "PhantomPlayerCrafter.onWhisper("), ("Chat", "public void onGeneralChat(", "route(speaker, text, mates")):
            text = method(name, head)
            self.assertLess(text.index("PhantomPackCall.on"), text.index(before), name)
        hunter = source("HunterManager")
        march = hunter.index("PhantomPackLeader.marches(player, now)")
        self.assertLess(march, hunter.index("PhantomPackCall.open(player, place != null ? place.name : hunter.spot.name, now)"))
        self.assertLess(hunter.index("PhantomPackCall.open("), hunter.index("moveToSpot(hunter, player, place);", march))
        self.assertIn("PhantomPackCall.close(leader);", method("PackLeader", "static void forget("))
        lost = method("HunterParty", "void lostGuest(")
        self.assertIn("goesOn(leader)", lost)
        self.assertLess(lost.index("member.leaveParty();"), lost.index("disband("))
        # Приглашает окном игры: без согласия живого в пати не втаскивают.
        self.assertIn("PhantomCompat.askJoinParty(leader, guest)", method("PackCall", "private static boolean reply("))
        self.assertNotIn("joinParty(", source("PackCall").replace("askJoinParty(", ""))
        for head in ("static void open(", "static boolean onShout(", "static boolean onWhisper(", "static void tick("):
            self.assertIn("enabled()", method("PackCall", head), head)

    def test_review(self):
        """Находки рецензии: сперва «привет», потом «ты где?»; запреты игры; закрытый крик отзывает окно; под конец похода не зовут; белый чат своим и собеседнику не мешает."""
        hunter = source("HunterManager")
        self.assertEqual(hunter.count("PhantomPackCall.tick(player, now);"), 1)
        self.assertLess(hunter.index("PhantomPackCall.tick(player, now);"), hunter.index("PhantomPartyLead.tick(player,"))
        allowed = method("PackCall", "private static boolean allowed(")
        for ban in ("isDead()", "getInstanceId() != 0", "isInOlympiadMode()", "isJailed()", "isRegisteredOnEvent()", "isCursedWeaponEquipped()", "isPartyBanned()", "List.of(leader, guest)", "BlockList.isBlocked(guest, leader)"):
            self.assertIn(ban, allowed)
        self.assertIn("!allowed(leader, guest) || !PhantomCompat.askJoinParty(", method("PackCall", "private static boolean reply("))
        self.assertIn("PhantomCompat.cancelJoinParty(leader, guest);", method("PackCall", "static void close("))
        self.assertIn("close(leader);", method("PackCall", "static void tick("))
        self.assertIn(".left(leader, now)", method("PackCall", "static void open("))
        near = method("Chat", "public void onGeneralChat(")
        self.assertIn("mates.isEmpty() && ((listener == null) || PhantomPackCall.calls(strangers.get(listener))) && PhantomPackCall.onShout(", near)
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            self.assertIn("(", method("Compat", "static void cancelJoinParty(", cid))

    def test_visitor_takes_no_seat(self):
        """Твинк, который забежал бафнуть, места баффера не занимает, и в крике его не считают."""
        run_java(self, """import java.util.function.*;
class Party{List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}int getMemberCount(){return all.size();}}class Player{String name,role;boolean twin;Party party;Player(String n,String r,Party p){name=n;role=r;party=p;if(p!=null)p.all.add(this);}String getName(){return name;}int getLevel(){return 60;}boolean isInParty(){return party!=null;}Party getParty(){return party;}}
class PhantomSecondWindow{static boolean visiting(Player p){return p.twin;}}class PhantomRoles{static String role(Player p){return p.role;}static String buffSeat(Player p){return p.role.equals("BUFFER")?"PROPHET":"";}static boolean buffsNeeded(){return true;}}class PhantomRelations{static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return false;}}class PhantomQuarrels{static PhantomQuarrels getInstance(){return new PhantomQuarrels();}boolean bars(Player a,Player b){return false;}}class PhantomCompat{static int availablePartySlots(Player p){return 5;}}
class PhantomSaid { static void invited(Player a, Player b) {} }
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}class Rnd{static int get(int n){return 0;}}class PhantomChat{static String said;static PhantomChat getInstance(){return new PhantomChat();}String hunterShout(Player p,String s){said=s;return "";}}
""" + roles().replace("static final class", "final class", 1) + """
class PhantomPackCallModel{""" + model() + """}
public class Check{static final Logger LOGGER=Logger.getLogger("x");static{LOGGER.setLevel(Level.OFF);}static final class PhantomPackCall{}static final String[] LINES={"%s, %s-%s лвл, нас %s%s"};""" + (method("PackCall", "private static void shout(") + method("PackCall", "private static Answer judge(") + method("PackCall", "private static List<Player> pack(")).replace("Answer ", "PhantomPackCallModel.Answer ").replace("new Guest(", "new PhantomPackCallModel.Guest(").replace("new Pack(", "new PhantomPackCallModel.Pack(") + """
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){Party party=new Party();Player leader=new Player("a","TANK",party),healer=new Player("b","HEALER",party),prophet=new Player("c","BUFFER",party),me=new Player("me","BUFFER",null);
is(judge(leader,me),PhantomPackCallModel.Answer.ROLE,"свой профет есть");shout(leader,"Поле");is(PhantomChat.said,"Поле, 55-65 лвл, нас 3","всех хватает");prophet.twin=true;is(judge(leader,me),PhantomPackCallModel.Answer.TAKE,"а твинк сейчас уйдёт");shout(leader,"Поле");is(PhantomChat.said,"Поле, 55-65 лвл, нас 2, нужен баффер","и нужен настоящий");}}""")

    def test_invites_into_the_same_party(self):
        """Classic: зовущий уже в пати — приглашение в неё же, иначе сервер молча выбросил бы «да». Отозванное окно больше ничего не решает."""
        run_java(self, """import java.util.*;
class PartyDistributionType{static final PartyDistributionType FINDERS_KEEPERS=new PartyDistributionType();}class AskJoinParty{AskJoinParty(String n,Object t){}}
class Party{static int made;boolean pending;Party(Player p,Object t){made++;}boolean getPendingInvitation(){return pending;}boolean isInvitationRequestExpired(){return false;}void setPendingInvitation(boolean p){pending=p;}Object getDistributionType(){return null;}}
class PartyRequest{Player from,to;Party party;PartyRequest(Player a,Player b,Party p){from=a;to=b;party=p;}Player getPlayer(){return from;}Party getParty(){return party;}void scheduleTimeout(long t){}void onTimeout(){from.request=null;to.request=null;}}
class Player{Party party;PartyRequest request;Party getParty(){return party;}String getName(){return "x";}boolean hasRequest(Class<?> c){return request!=null;}PartyRequest getRequest(Class<?> c){return request;}void addRequest(PartyRequest r){request=r;}void sendPacket(Object o){}}
public class Check{static boolean partyRequestsRestricted(Player a,Player b){return false;}""" + method("Compat", "public static boolean askJoinParty(", "classic_tales") + method("Compat", "static void cancelJoinParty(", "classic_tales") + """
/** Как RequestAnswerJoinParty Classic: пати запроса должна быть пати зовущего. */
static boolean yes(Player who){PartyRequest r=who.request;if(r==null)return false;Party own=r.from.party;if(own!=null&&own!=r.party)return false;who.party=r.party;return true;}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Player leader=new Player(),guest=new Player();leader.party=new Party(leader,null);check(askJoinParty(leader,guest)&&yes(guest)&&guest.party==leader.party,"вступил");
leader.request=null;leader.party.pending=true;check(!askJoinParty(leader,new Player()),"другой ещё не ответил");leader.party.pending=false;Player second=new Player();check(askJoinParty(leader,second),"позвал");cancelJoinParty(leader,second);check(!yes(second)&&second.party==null&&!leader.party.pending,"отозвал");
Player alone=new Player(),third=new Player();check(askJoinParty(alone,third)&&third.request.party!=null,"без пати — новая");}}""")

    def test_key_and_words(self):
        self.assertIn("\nHunterPackCalls = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterPackCalls": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        self.assertEqual([s["key"] for s in table["switches"] if s["id"] == "packcalls"], ["HunterPackCalls"])
        self.assertTrue(any("packcalls" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        speech, call = source("Speech"), source("PackCall")
        lines = re.findall(r'say\(leader, guest, "([^"]+)"', call) + re.findall(r'PhantomSpeech\.format\("([^"]+)"', call) + re.findall(r'^\t\t"([^"]+)",?$', call, re.M)
        self.assertGreaterEqual(len(lines), 10)
        for line in lines:
            self.assertIn('EN.put("' + line + '"', speech)


if __name__ == "__main__":
    unittest.main()
