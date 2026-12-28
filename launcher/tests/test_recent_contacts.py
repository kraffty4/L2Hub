# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Личный список High Five. Выполняем код модуля и страницы с моделью игроков без клиента и БД."""
import json
from pathlib import Path
import unittest

from l2hub import patching

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
PATCH = ROOT / "patches/ct26_highfive/0426-recent-contacts.patch"
PACT = ROOT / "patches/ct26_highfive/0663-recent-pact.patch"


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


class RecentTest(unittest.TestCase):
    def test_gate(self):
        settings = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in settings["switches"] if s["id"] == "boardrecent"]
        self.assertEqual(switch["chronicles"], ["ct26_highfive"])
        self.assertEqual(switch["key"], "CommunityEnableRecent")
        self.assertFalse(switch["bulk"])
        patch = PATCH.read_text(encoding="utf8")
        self.assertIn("+CommunityEnableRecent = False", patch)
        self.assertIn('getBoolean("CommunityEnableRecent", false)', patch)
        self.assertIn("if (!CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT)", patch)
        self.assertIn("if (CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT)", patch)
        hooks = (ROOT / "phantoms/ct26_highfive/glue.patch").read_text(encoding="utf8")
        self.assertIn("PhantomRecent.reward(rewardedMembersValue, target)", hooks)
        self.assertEqual(hooks.count("PhantomRecent.trade("), 3)

    def test_history_and_actions(self):
        fp, = [fp for fp in patching.parse_patch(PATCH.read_bytes()) if fp.path.endswith("/L2HubRecent.java")]
        over, = patching.parse_patch(PACT.read_bytes())
        board = body(patching.apply_file(patching.apply_file(None, fp), over).decode("utf8"))
        model = body(source("RecentHistory", "ct26_highfive"))
        recent = body(source("Recent", "ct26_highfive"))
        hooks = (ROOT / "phantoms/ct26_highfive/glue.patch").read_text(encoding="utf8")
        added = "\n".join(line[1:] for line in hooks.splitlines() if line.startswith("+"))
        buy = added[added.index("public int privateStoreBuy("):added.index("private synchronized int buyLocked(")]
        sell = added[added.index("public boolean privateStoreSell("):added.index("private synchronized boolean sellLocked(")]
        store = STORE.replace("// BUY", buy).replace("// SELL", sell)
        run_java(self, CHECK + store + model.replace("public final class", "final class")
                 + recent.replace("public final class", "final class")
                 + re_entry(board))


def re_entry(board):
    return board.replace("List<Entry>", "List<PhantomRecentHistory.Entry>").replace("Entry row", "PhantomRecentHistory.Entry row")


STORE = r"""
class Shop {
    Player _owner=Check.bishop;
    int result;
    synchronized int buyLocked(Player player,Set<RequestTrade> items){return result;}
    synchronized boolean sellLocked(Player player,RequestTrade[] items){return result==0;}
    // BUY
    // SELL
}
"""


CHECK = r"""
import java.util.logging.Logger;
import java.time.*;
import java.time.format.DateTimeFormatter;
class Check {
    static Player me=new Player(1,"Me",false), bishop=new Player(2,"Bishop",true), trader=new Player(3,"Merchant",false);
    static String page(boolean en,String tail){
        return L2HubRecent.content(me,("_bbshubrecent "+tail).strip().split(" +"),en);
    }
    static String act(String saved,String tail){
        me=new Player(1,"Me",false);me.vars.restore(saved);
        return page(false,tail);
    }
    static void actions(String saved){
        // Старые записи без времени читаются, новые помнят, сколько были вместе. Перерыв не в счёт.
        var h=PhantomRecentHistory.read("2|Bishop|healer|hunt|1000000|5|Cruma\n3|Merchant|fighter|trade|1000000|1|Giran\n");
        assert h.together(2)==0 && h.select("all").size()==2;
        h.add(2,"Bishop","healer","hunt",1300000,"Cruma");h.add(2,"Bishop","healer","raid",1300000,"Core");h.add(2,"Bishop","healer","raid",1420000,"Core");
        h.add(2,"Bishop","healer","hunt",9300000,"Cruma");h.add(3,"Merchant","fighter","trade",1300000,"Giran");
        h.add(4,"Archer","archer","hunt",9300000,"Cruma");h.add(4,"Archer","archer","hunt",9360000,"Cruma");
        assert h.together(2)==420 && h.together(3)==0 && h.together(4)==60;
        h=PhantomRecentHistory.read(h.snapshot().toString());
        assert h.together(2)==420;
        assert h.select("long").stream().map(PhantomRecentHistory.Entry::id).toList().equals(List.of(2,4)):h.select("long");
        assert PhantomRecentHistory.read("2|Bishop|healer|hunt|1000000|5|Cruma|-4\n").select("all").isEmpty();
        assert act(h.snapshot().toString(),"11").contains("вместе 7 мин") && act("2|Bishop|healer|hunt|9|5|Cruma|7500\n","").contains("вместе 2 ч 5 мин");

        // Написать: обычная личка. Пустое поле, голосовая команда и запрет чата ничего не шлют.
        assert act(saved,"0 0 2 say привет, го ещё").contains("Отправлено") && ChatHandler.last.equals("Me>Bishop:привет, го ещё"):ChatHandler.last;
        ChatHandler.last="";
        for(String text:new String[]{"","$msg",".expoff"})assert act(saved,"0 0 2 say "+text).contains("не отправлено");
        act(saved,"0 0 2 say "+"ы".repeat(300));assert ChatHandler.last.length()=="Me>Bishop:".length()+105;
        ChatHandler.last="";Player.banned=true;assert act(saved,"0 0 2 say привет").contains("не отправлено");Player.banned=false;
        assert ChatHandler.last.isEmpty();

        // Сходить ещё раз: пока уговор открыт, кнопки нет; живому её не предлагаем.
        assert !act(saved,"0 0 2").contains(" again]");
        PhantomPromises.open=false;
        assert act(saved,"0 0 2").contains(" again]") && !act(saved,"0 0 3").contains(" again]") && !act(saved,"0 0 3").contains("Качаться вместе");
        PhantomPromises.on=false;assert !act(saved,"0 0 2").contains(" again]");PhantomPromises.on=true;
        assert act(saved,"0 0 2 again").contains("Договорились сходить");
        PhantomPromises.agree=false;assert act(saved,"0 0 2 again").contains("не вышло");PhantomPromises.agree=true;

        // Уговор о прокачке: ключ, выбор, чужой друг, снять можно и когда друга нет в мире.
        assert !act(saved,"0 0 2").contains("Качаться вместе");
        PhantomPact.on=true;
        assert act(saved,"0 0 2").contains(" pause]") && !act(saved,"0 0 2").contains(" free]");
        assert act(saved,"0 0 2 gap").contains("Далеко вперёд") && PhantomPact.mode.equals("gap");
        assert act(saved,"").contains("Ждёт вас") && !act(saved,"0 0 2").contains(" gap]");
        PhantomPact.answer=PhantomPact.Answer.TAKEN;assert act(saved,"0 0 2 slow").contains("другого друга");PhantomPact.answer=PhantomPact.Answer.MADE;
        World.people.remove(2);
        assert act(saved,"0 0 2").contains(" free]") && !act(saved,"0 0 2").contains(" slow]");
        assert act(saved,"0 0 2 pause").contains("недоступен") && PhantomPact.mode.equals("gap");
        assert act(saved,"0 0 2 free").contains("как обычно") && PhantomPact.mode.isEmpty() && !act(saved,"0 0 2").contains("Качаться вместе");
        World.people.put(2,bishop);PhantomPact.on=false;PhantomPromises.open=true;
    }
    public static void main(String[] args){
        World.people.put(2,bishop);World.people.put(3,trader);
        var members=List.of(me,bishop);
        bishop.role="healer";
        PhantomRecent.reward(members,new Attackable(false));
        PhantomRecent.trade(me,bishop,null);
        assert me.vars.getSet().isEmpty();
        CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT=true;
        var shop=new Shop();
        var order=new RequestTrade[]{new RequestTrade(3)};
        var basket=Set.of(new RequestTrade(2),new RequestTrade(5));
        shop.result=2;
        assert shop.privateStoreBuy(me,basket)==2 && !shop.privateStoreSell(me,order);
        shop.result=1;
        assert shop.privateStoreBuy(me,basket)==1;
        shop.result=0;
        assert shop.privateStoreBuy(me,Set.of(new RequestTrade(0)))==0;
        assert me.vars.getSet().isEmpty();
        bishop.secret=true;PhantomRecent.reward(members,new Attackable(false));bishop.secret=false;
        bishop.blocked=true;PhantomRecent.trade(me,bishop,null);bishop.blocked=false;
        bishop.party=2;PhantomRecent.reward(members,new Attackable(false));bishop.party=1;
        assert me.vars.getSet().isEmpty();
        PhantomRecent.reward(members,new Attackable(false));
        PhantomRecent.reward(members,new Attackable(false));
        assert bishop.vars.getSet().isEmpty();
        bishop.dead=true;PhantomRecent.reward(members,new Attackable(true));bishop.dead=false;
        me.dead=true;PhantomRecent.reward(members,new Attackable(true));me.dead=false;
        assert PhantomRecent.history(me).select("raid").isEmpty();
        assert page(false,"4").contains("Охота (2)") && page(false,"4").contains("Катакомбы");
        assert shop.privateStoreBuy(me,basket)==0;
        assert shop.privateStoreSell(me,order);
        assert page(false,"").contains("Торговля (2)") && page(false,"4").contains("Охота (2)");
        PhantomRecent.trade(me,trader,null);
        assert PhantomRecent.history(trader).select("trade").getFirst().name().equals("Me");
        var cached=me.vars.value();
        assert !(cached instanceof String);
        var saved=cached.toString();
        assert saved.equals(PhantomRecentHistory.read(saved).snapshot().toString());
        assert saved.equals(PhantomRecentHistory.read(cached).snapshot().toString());
        var detached=PhantomRecent.history(me);
        detached.add(2,"Bishop","healer","trade",333,"Gludio");
        assert saved.equals(cached.toString()) && saved.equals(me.vars.value().toString());
        me=new Player(1,"Me",false);
        assert page(true,"").contains("No matches");
        me.vars.restore("garbage\n"+saved);
        assert PhantomRecent.history(me).select("all").size()==2;
        assert page(true,"1").contains("Healer") && page(true,"3").contains("Trade (2)");
        assert page(true,"0 0 2").contains("agreed to hunt");
        page(true,"0 0 999 party");page(true,"1 0 3 friend");
        assert RequestJoinParty.calls==0 && RequestFriendInvite.calls==0;
        bishop.invisible=true;
        assert page(true,"0 0 2 party").contains("Unavailable");
        bishop.invisible=false;bishop.name="Replacement";
        page(false,"0 0 2 party");assert RequestJoinParty.calls==0;
        bishop.name="Bishop";
        page(true,"0 0 2 party");page(true,"0 0 2 party");
        assert RequestJoinParty.calls==1;
        me=new Player(1,"Me",false);me.vars.restore(saved);
        page(false,"0 0 3 friend");assert RequestFriendInvite.calls==1;
        actions(saved);
        me=new Player(1,"Me",false);me.vars.restore(saved);
        PhantomRecent.reward(List.of(me,bishop),new Attackable(true));
        assert page(true,"2").contains("Raids (1)") && !page(true,"2").contains("<button");
        var h=PhantomRecent.history(me);
        for(int i=4;i<35;i++)h.add(i,"Player"+i,"mage","hunt",i,"<button|bad>\n");
        me.vars.set("L2HubRecentV1",h.snapshot());
        assert PhantomRecentHistory.read(me.vars.value().toString()).select("all").size()==24;
        assert PhantomRecent.history(me).select("all").size()==24;
        assert !page(true,"").contains("<button") && page(true,"0 999").contains("6 / 6");
        assert page(false,"99 -1").contains("Все");
        assert PhantomRecent.history(me).select("trade").isEmpty();
        CommunityBoardConfig.COMMUNITYBOARD_ENABLE_RECENT=false;
        assert PhantomRecent.history(me).select("all").isEmpty();
    }
}
class PlayerVariables {
    final Map<String,Object> data=new HashMap<>();
    Map<String,Object> getSet(){return data;}
    void set(String k,Object v){data.put(k,v);}
    void restore(String v){set("L2HubRecentV1",v);}
    Object value(){return data.get("L2HubRecentV1");}
}
class Player {
    final int id;String name,role="fighter";boolean bot,blocked,secret,invisible,dead;Integer party=1;
    PlayerVariables vars=new PlayerVariables();
    Player(int i,String n,boolean b){id=i;name=n;bot=b;}
    PlayerVariables getVariables(){return vars;}PlayerVariables getScript(Class<?> c){return vars;}
    Object getClient(){return bot?null:this;}int getObjectId(){return id;}String getName(){return name;}
    boolean isDead(){return dead;}boolean isInvisible(){return invisible;}boolean isOnline(){return true;}
    boolean isInOfflineMode(){return bot;}Integer getParty(){return party;}int getZ(){return 0;}
    double calculateDistance2D(Object o){return 100;}boolean isProcessingRequest(){return false;}
    boolean isInOlympiadMode(){return false;}boolean isInStoreMode(){return false;}
    static boolean banned;boolean isChatBanned(){return banned;}
    boolean isAlikeDead(){return false;}List<Integer> getFriendList(){return List.of();}
}
class World {static Map<Integer,Player> people=new HashMap<>(); static Player getPlayer(int id){return people.get(id);}}
class CommunityBoardConfig {static boolean COMMUNITYBOARD_ENABLE_RECENT;}
record RequestTrade(long getCount){}
record Attackable(boolean isRaid){String getName(){return "Mob<button>";}}
class HuntSpotData {static String role(Player p){return p.role;}}
class PhantomText {static String spotName(String name){return name;}}
class BlockList {static boolean isBlocked(Player p,Player t){return p.blocked;}}
class MapRegionData {
    static MapRegionData getInstance(){return new MapRegionData();}
    String getClosestTownName(Player p){return "Giran";}
}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return p.bot;}boolean isSecret(Player p){return p.secret;}
}
class PhantomHunterManager {
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    boolean isHunter(Player p){return p.bot;}
    static class Spot {int radius=200;Player entry=Check.me;String name="Катакомбы";}
    Spot huntSpot(Player p){return new Spot();}
}
class PhantomPromises {
    static PhantomPromises getInstance(){return new PhantomPromises();}
    static boolean on=true,open=true,agree=true;static boolean enabled(){return on;}
    boolean isOpen(Player p,Player v){return p.bot&&open;}boolean propose(Player p,Player v){return agree;}
}
enum PartyDistributionType {FINDERS_KEEPERS}
class PhantomPact {
    enum Answer {MADE,TAKEN,REFUSED,MANY,OFF}
    static boolean on;static String mode="";static Answer answer=Answer.MADE;
    static boolean enabled(){return on;}static PhantomPact getInstance(){return new PhantomPact();}
    String mode(String name,Player p){return on&&name.equals("Bishop")?mode:"";}
    Answer make(Player h,Player p,String code){if(answer==Answer.MADE)mode=code;return answer;}
    boolean cancel(String name,Player p){final boolean was=!mode.isEmpty();mode="";return was;}
}
enum ChatType {WHISPER}
class ChatHandler {
    static String last="";
    static ChatHandler getInstance(){return new ChatHandler();}ChatHandler getHandler(ChatType t){return this;}
    void onChat(ChatType t,Player from,String to,String text){last=from.getName()+">"+to+":"+text;}
}
class RequestJoinParty {static int calls;static void invite(Player a,Player b,PartyDistributionType d){calls++;}}
class RequestFriendInvite {static int calls;static void invite(Player a,Player b){calls++;}}
class L2HubBoard {
    static final String WORLD="_bbshubworld";
    static String button(String title,String cmd,int w){return "["+title+"|"+cmd+"]";}
}
"""
