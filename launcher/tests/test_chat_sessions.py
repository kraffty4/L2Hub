# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отложенный ответ мозга привязан к двум сессиям. Вместо сети — управляемая очередь."""
import unittest

from tests.test_hunter_market_chat import method, run_java, source


def java():
    chat = source("Chat")
    body = WORLD + "\n    static class PhantomChat {\n"
    body += "\n".join(line for line in chat.splitlines() if "Pattern TAG =" in line or "Pattern PRICE =" in line)
    for head in ("static long priceTag(", "private static boolean samePair(", "private static void askPair(",
                 "static void askPair(", "private void dialogue(", "void tradeReply(", "void favor(", "void initiative("):
        body += "\n" + method("Chat", head)
    # Начало talk уже обработало синхронный приказ. Здесь нужен только ответ на запрос.
    for head, start in (
        ("private void talk(Player speaker, Player phantom, PhantomTemplate template, String channel, String text, List<Order> orders, String note, boolean owner, String line)", "request(speaker, phantom,"),
        ("public void event(Player phantom,", "request(owner, phantom,"),
        ("private void event(Player hunter,", "request(other, hunter,"),
    ):
        code = method("Chat", head)
        tail = code[code.rindex("\n", 0, code.index(start)):]
        extra = "" if "speaker, phantom" in start else "PhantomTemplate template = t;"
        if "owner, phantom" in start:
            extra += "boolean isOwner = true;"
        body += "\n" + code[:code.index("{") + 1] + extra + tail
    body += CHAT + "\n    }\n    static class PhantomInitiative {\n" + INI
    ini = source("Initiative")
    body += "\n".join(line for line in ini.splitlines() if "Pattern MET =" in line or "Pattern AGO =" in line)
    for head in ("private static long playerUntil(", "private void consider(", "private void decide("):
        body += "\n" + method("Initiative", head)
    return body + "\n    }\n" + TESTS + "\n}"


class ChatSessionTest(unittest.TestCase):
    def test_two_sessions_and_cleanup(self):
        run_java(self, java())


WORLD = r"""
import java.util.function.Consumer;
class Check {
    static int words, commands, prices, recs, fallbackCount, done, informed, booked;
    static final Logger LOGGER = Logger.getLogger("test");
    static final PhantomTemplate t = new PhantomTemplate();
    static final PhantomChat c = new PhantomChat();
    static final PhantomInitiative i = new PhantomInitiative();
    static final FakePlayerBrain api = new FakePlayerBrain();
    static final Map<Integer,Player> live = new HashMap<>();
    static class Player {
        final int id;
        Player(int id) { this.id = id; live.put(id,this); }
        String getName(){return "pawn" + id;}
        int getObjectId(){return id;}
        // Имитируем промежуток, когда старый объект ещё считает себя в мире.
        boolean isOnline(){return true;}
        boolean isDead(){return false;}
        boolean isInCombat(){return false;}
        boolean isTeleporting(){return false;}
        int calculateDistance2D(Player p){return 2;}
    }
    static class World { static Player getPlayer(int id){return live.get(id);} }
    static class PhantomTemplate {boolean isHunter(){return true;} int getSocial(){return 1;} String getName(){return "pawn";}}
    static class PhantomData {static PhantomData getInstance(){return new PhantomData();} PhantomTemplate getTemplate(String s){return t;}}
    static class FakePlayerBrain {
        static FakePlayerBrain getInstance(){return api;}
        static StringBuilder field(StringBuilder sb,String k,String v){return sb;}
        Consumer<String> ok; Runnable fail; int timeout;
        void send(String s, Consumer<String> success, Runnable error){send(s,success,error,0);}
        void send(String s, Consumer<String> success, Runnable error, int time){ok=success;fail=error;timeout=time;}
    }
    static class ThreadPool {
        static Runnable later;
        static void schedule(Runnable r,long delay){later=r;}
    }
    static class PhantomFocus {static PhantomFocus getInstance(){return new PhantomFocus();} Object of(Player p){return p;}}
    static class PhantomOutcast {static boolean child(Player p){return false;}}
    static class PhantomBanter {static String TOPIC="banter";}
    static class PhantomPartyConfig {static int PHANTOM_OVERHEAR_COOLDOWN=4;}
    static class PhantomQuiet {
        static String INITIATIVE="initiative";
        static PhantomQuiet getInstance(){return new PhantomQuiet();}
        boolean allowed(Player p,String text,long now){return true;}
    }
    static class PhantomRecs {
        static PhantomRecs getInstance(){return new PhantomRecs();}
        String onTag(Object... data){recs++;return null;}
    }
    static class PhantomNear {
        static PhantomNear getInstance(){return new PhantomNear();}
        void price(Player a, Player b, long v){prices++;}
    }
    static class PhantomCompanionManager {
        static boolean owner=true;
        static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
        boolean isOwner(Player player, PhantomTemplate t){return owner;}
    }
    enum Order {FOLLOW,LEAVE}
    enum Event {HELP}
    static class PhantomOrders {
        static Order fromTag(String s){return s.equals("FOLLOW") ? Order.FOLLOW : null;}
        static boolean confirmsLeave(String s){return true;}
    }
    static class PhantomChatFlow {}
    static class PhantomFavors {}
    static class Rnd {static int get(int a,int b){return a;}static int get(double max){return 0;}}
    static class PhantomMood {int initiativeFactor(boolean b){return 1;} String getWord(){return "";}}
    static class PhantomHunterManager { static PhantomHunterManager getInstance(){return new PhantomHunterManager();} PhantomMood mood(Player p){return null;} }
    static class PhantomHuntersConfig {
        static int HUNTER_INITIATIVE_CHANCE_KNOWN=100,HUNTER_INITIATIVE_CHANCE_STRANGER=100,
            HUNTER_INITIATIVE_RECENT_TALK=60,HUNTER_INITIATIVE_RANGE=100,HUNTER_INITIATIVE_PLAYER_GAP=60;
    }
    static class PhantomPersons {static PhantomPersons getInstance(){return new PhantomPersons();} void json(Object... a){}}
    static class PhantomRelations {
        static PhantomRelations getInstance(){return new PhantomRelations();}
        int gratitude(Object... data){return 0;}
        double initiativeFactor(Object... data){return 1;}
    }
    static long pair(Player a,Player b){return 100L*a.id+b.id;}
"""

CHAT = """
        static PhantomChat getInstance(){return c;}
        static final int SAY_RANGE=1200, FOCUS_TIMEOUT=50;
        final Map<Long,Long> _lastReply=new HashMap<>();
        final Map<String,Long> _eventCooldowns=new HashMap<>();
        static boolean eventBudget(long now){return true;}
        static boolean brainEnabled(){return true;}
        static String request(Object... args){return "{}";}
        static void say(Object... args){words++;}
        static void tell(Object... args){words++;}
        static void sayNear(Object... args){words++;}
        static void sayHunter(Object... args){words++;}
        static void hunterShout(Object... args){words++;}
        static void execute(Object... args){commands++;}
        static void fallback(Object... args){fallbackCount++;}
        static void sayEvent(Object... args){fallbackCount++;}
        static void sayHunterEvent(Object... args){fallbackCount++;}
"""

INI = """
        final Map<Integer, Long> _playerNext=new HashMap<>();
        final Map<Long, Long> _pairRoll=new HashMap<>();
        static final long RESERVE=30000;
        static boolean isLive(Player p){return true;}
        String situation(Player p){return "";}
        Runnable book(Player h,Player p,long now){
            booked++;
            _playerNext.put(p.id,now+PhantomHuntersConfig.HUNTER_INITIATIVE_PLAYER_GAP*1000L);
            return ()->informed++;
        }
"""

TESTS = r"""
    static void talk(Player p,Player h){
        c.talk(p,h,t,"whisper","go",List.of(),null,true,"fallback");
    }
    static void banter(Player h,Player p){
        c.dialogue(h,p,t,"banter","hi","say",()->done++);
    }
    public static void main(String[] args){
        final Player p=new Player(1), h=new Player(2);
        // Перезашёл собеседник или сама пешка. Отказ тоже не вызывает заготовку.
        for (Player lost : List.of(p,h)){
            for(String msg : List.of("[[FOLLOW]] hi","[[REC]] hi","[[PRICE 200]] hi","")){
                talk(p,h);
                assert api.timeout==50;
                new Player(lost.id);
                if(msg.isEmpty()) api.fail.run(); else api.ok.accept(msg);
                live.put(lost.id,lost);
                assert words+commands+prices+recs+fallbackCount==0 && c._lastReply.isEmpty() : "late talk "+msg;
            }
        }
        // Группа поменяла командира без перезахода, команда больше недоступна.
        talk(p,h); PhantomCompanionManager.owner=false; api.ok.accept("[[FOLLOW]] hi");
        assert commands==0;
        PhantomCompanionManager.owner=true;
        talk(p,h); api.ok.accept("[[FOLLOW]] hello");
        assert commands==1 && !c._lastReply.isEmpty();
        talk(p,h); api.ok.accept("[[PRICE 200]] hi");
        talk(p,h); api.ok.accept("[[REC]] hi");
        assert prices==1 && recs==1;
        talk(p,h); api.fail.run(); assert fallbackCount==1;
        words=0;c._lastReply.clear();

        // Обе ветки событий и предложение обмена.
        c.event(h,p,Event.HELP,"what","backup"); live.remove(2); api.fail.run(); live.put(2,h);
        c.event(h,p,"a","what","backup",1,false,s->words++); live.remove(1); api.ok.accept("hi"); live.put(1,p);
        c.tradeReply(p,h,"trade","what",s->informed++);new Player(2);api.ok.accept("buy");live.put(2,h);
        c.favor(h,p,t,"far","what",true,()->informed++);new Player(1);api.ok.accept("hi");live.put(1,p);
        assert fallbackCount==1 && words==0 && informed==0;

        c.event(h,p,Event.HELP,"what","backup"); api.ok.accept("hi");
        c.event(h,p,"a","what","backup",1,false,s->words++); api.fail.run();
        c.tradeReply(p,h,"trade","what",s->informed++); api.ok.accept("hello");
        c.favor(h,p,t,"far","what",true,()->informed++); api.ok.accept("hi");
        assert words==3 && informed==2 && fallbackCount==2;
        words=0;informed=0;
        // На любом выходе из обмена репликами надо завершить действие ровно один раз.
        banter(h,p); live.remove(1); api.ok.accept("one"); live.put(1,p); assert done==1 && words==0;
        banter(h,p); api.ok.accept("one"); new Player(2); ThreadPool.later.run(); live.put(2,h);
        assert done==2 && words==1;
        banter(h,p); api.ok.accept("one"); ThreadPool.later.run(); new Player(1); api.ok.accept("two"); live.put(1,p);
        assert done==3 && words==2;
        banter(h,p); api.ok.accept("one"); ThreadPool.later.run(); api.ok.accept("two");
        assert done==4 && words==4;

        banter(h,p); live.remove(2); api.fail.run(); live.put(2,h);
        assert done==5 && words==4;
        // Просроченный ответ о знакомстве и освобождение только своей брони.
        i.consider(h,t,p,1000); new Player(2); api.ok.accept("{\"met\":true}");live.put(2,h);
        assert booked==0 && !i._playerNext.containsKey(p.id);
        i.consider(h,t,p,2000); Runnable oldFail=api.fail;Consumer<String> oldOk=api.ok;
        i.consider(h,t,p,40000); oldFail.run();assert i._playerNext.get(p.id)==70000L;
        oldOk.accept("{\"met\":true}");assert booked==0 && i._playerNext.get(p.id)==70000L;
        api.ok.accept("{\"met\":true}"); assert booked==1;
        live.remove(1);api.ok.accept("hello");live.put(1,p);
        assert informed==0 && !i._playerNext.containsKey(p.id) && c._lastReply.isEmpty();
        i.consider(h,t,p,80000);api.ok.accept("{\"met\":true}");api.ok.accept("hello");
        assert informed==1 && words==5 && booked==2;
    }
"""
