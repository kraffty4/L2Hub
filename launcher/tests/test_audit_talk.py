# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27: обмен без денег, крик «ищу пати», упрёк за отданную вещь, уговоры, игнор живого и зрители перепалок. Настоящие методы на маленьком мире."""
import unittest

from tests.test_audit_clans import taken, text
from tests.test_free_buffs import JAVA, java, method


def consts(name, *names):
    return "\n".join(line for line in text(name).splitlines() if line.startswith("\tprivate static final") and any(f" {n} =" in line for n in names))


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class AuditTalkTest(unittest.TestCase):
    def test_poor_pawn_does_not_take_goods_for_free(self):
        java("PoorTrade", """
import java.util.*;import java.util.concurrent.*;import java.util.logging.*;
class Inventory{static final int ADENA_ID=57;}
class Item{final int id;final String name;final long price,count;Item(int i,String n,long p,long c){id=i;name=n;price=p;count=c;}int getId(){return id;}int getObjectId(){return id;}String getName(){return name;}long getReferencePrice(){return price;}long getCount(){return count;}}
class TradeItem extends Item{TradeItem(int i,String n,long p){super(i,n,p,1);}Item getItem(){return this;}}
class TradeList{Player partner;boolean ok;final List<TradeItem> items=new ArrayList<>();Player getPartner(){return partner;}Collection<TradeItem> getItems(){return items;}boolean isConfirmed(){return ok;}boolean confirm(){ok=true;return true;}}
class Player{final String name;long adena;boolean cancelled;final TradeList list=new TradeList();Player(String n){name=n;}
TradeList getActiveTradeList(){return list;}void cancelActiveTrade(){cancelled=true;}String getName(){return name;}int getObjectId(){return 1;}boolean isDead(){return false;}boolean isOnline(){return true;}boolean isInCombat(){return false;}double calculateDistance3D(Player p){return 10;}
Player getInventory(){return this;}Item getAdenaInstance(){return adena==0?null:new Item(57,"Adena",1,adena);}long getAdena(){return adena;}Item getItemByObjectId(int id){return list.partner.list.ok?null:new Item(id,"",0,1);}}
class PhantomTemplate{}
class PhantomTownStop{static boolean needsReload(Player p){return false;}}
class PhantomMarket{static double buyFactor(PhantomTemplate t){return 1;}}
class PhantomCompat{static boolean stuck;static TradeItem addTradeItem(TradeList l,int id,long n,int x){return stuck?null:new TradeItem(id,"Adena",1);}static void tradeOtherAdd(Player p,TradeItem i){}}
class PhantomCompanionManager{static void whisper(Player h,Player p,String s){}}
class PhantomChat{static final List<String> lines=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}void hunterEvent(Player h,Player p,String k,String a,String b,long g,boolean w){lines.add(String.valueOf(b));}}
class PhantomFavors{static PhantomFavors getInstance(){return new PhantomFavors();}void onSold(Player h,Player p){}}
class PhantomRelations{enum Kind{GIFTED}static int gifts;static PhantomRelations getInstance(){return new PhantomRelations();}void record(Player h,Player p,Kind k){gifts++;}}
class PhantomClanTrials{static PhantomClanTrials getInstance(){return new PhantomClanTrials();}void onDeal(Player p,int i,long n){}}
class PhantomOutcast{static boolean child;static PhantomOutcast getInstance(){return new PhantomOutcast();}static boolean child(Player p){return child;}void gift(Player h,Player p,long n){}}
class PhantomQuarrels{record Result(String note,String line){}static PhantomQuarrels getInstance(){return new PhantomQuarrels();}boolean compensation(Player h,Player p){return false;}String counts(Player h,Player p,long v){return null;}boolean generous(Player h,Player p,long v){return false;}Result paid(Player h,Player p,long v){return null;}}
class Trade{static final Logger LOGGER=Logger.getLogger("t");final Map<Integer,Deal> _deals=new ConcurrentHashMap<>();
""" + consts("Trade", "OFFER_DELAY", "IDLE", "PURSE", "MIN_PAY", "RANGE", "SAY_GAP") + "\n" + taken("Trade", 
            "private static class Deal", "private void step(", "private void price(", "private void confirm(", "private static long countOf(", "private static long worth(",
            "private static long adena(", "private static String names(", "private static void say(", "private void close(") + """
Player live,pawn;Deal deal;void open(long purse,long price){live=new Player("Nick");pawn=new Player("Dorn");pawn.adena=purse;live.list.partner=pawn;pawn.list.partner=live;live.list.items.add(new TradeItem(9,"Sword",price));deal=new Deal(live,pawn,null);_deals.put(1,deal);PhantomChat.lines.clear();PhantomRelations.gifts=0;}
boolean refused(){return pawn.cancelled&&_deals.isEmpty()&&!pawn.list.ok&&PhantomRelations.gifts==0&&PhantomChat.lines.size()==1&&!PhantomChat.lines.get(0).equals("null");}}
public class PoorTrade{public static void main(String[] a){Trade.LOGGER.setLevel(Level.OFF);Trade t=new Trade();
t.open(100,1_000_000);t.live.list.ok=true;t.step(t.deal);assert t.refused():"ОК до цены: "+PhantomChat.lines;
t.open(0,1_000_000);t.step(t.deal);t.deal.lastChange-=5000;t.step(t.deal);assert t.refused():"ждал цену";
PhantomCompat.stuck=true;t.open(5000,1000);t.live.list.ok=true;t.step(t.deal);assert t.refused():"адена не легла";PhantomCompat.stuck=false;
t.open(5000,1000);t.live.list.ok=true;t.step(t.deal);assert t.pawn.list.ok&&!t.pawn.cancelled&&t.deal.paid==1000&&PhantomRelations.gifts==0:"есть чем платить — покупает";
t.open(0,0);t.live.list.ok=true;t.step(t.deal);assert t.pawn.list.ok&&PhantomRelations.gifts==1:"вещь без цены — подарок";
PhantomOutcast.child=true;t.open(0,1000);t.live.list.ok=true;t.step(t.deal);assert t.pawn.list.ok&&PhantomRelations.gifts==1:"ребёнку — подарок";}}
""")
        speech = text("Speech")
        for line in ("не потяну, у меня столько адены нет. оставь себе", "адена в окно не легла. кинь обмен ещё раз"):
            self.assertIn(line, text("Trade"))
            self.assertIn(f'EN.put("{line}", "', speech)

    def test_only_a_free_pawn_shouts_for_a_party(self):
        java("Lfp", """
import java.util.*;
class Player{final String name;boolean party,store,hunts=true,leaves,siege;Player(String n){name=n;}boolean isInParty(){return party;}boolean isInStoreMode(){return store;}int getLevel(){return 45;}}
class PhantomHunterManager{static int asked;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean isHunting(Player p){return p.hunts;}static boolean leavesSoon(Player p,long now){return p.leaves;}String lfpShout(Player p,long now){asked++;return "хил";}}
class PhantomSiege{static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return p.siege;}}
class PhantomChatBank{static PhantomChatBank getInstance(){return new PhantomChatBank();}String lfp(Player p,String r){return "лфп "+r;}}
class Rnd{static int get(int n){return 0;}}
class Flow{enum Kind{LFP}record Line(Kind kind,Player speaker,String text){}static final String[] LFP_RU={"%s %d"},LFP_EN=LFP_RU;static final Map<String,String> ROLE_EN=Map.of();static boolean en(){return false;}
""" + taken("ChatFlow", "private Line lfp(") + """
}
public class Lfp{public static void main(String[] a){Flow f=new Flow();Player town=new Player("town"),red=new Player("red"),siege=new Player("siege"),free=new Player("free");town.hunts=false;red.leaves=true;siege.siege=true;
assert f.lfp(List.of(town,red,siege),1)==null&&PhantomHunterManager.asked==0:"занятые молчат, и кулдаун крика не тратится";
assert f.lfp(List.of(town,red,siege,free),1).speaker()==free;}}
""")
        # Саппорт из города кричит сам и инвайт примет: общий кулдаун о фазе не спрашивает.
        self.assertIn("PhantomHunterManager.getInstance().lfpShout(hunter, now)", text("SupportCalls"))
        self.assertNotIn("Phase.HUNT", method(text("HunterManager"), "String lfpShout("))

    def test_gift_by_trade_is_not_a_loot_dispute(self):
        java("LootEvent", """
import java.util.*;import java.util.logging.*;
class ZoneId{static final int PEACE=1;}class Inventory{static final int ADENA_ID=57;}
class ItemTemplate{long getReferencePrice(){return 9_000_000;}}
class Item{int id=77,owner;Item(int o){owner=o;}int getId(){return id;}int getOwnerId(){return owner;}boolean isQuestItem(){return false;}String getName(){return "Sword";}ItemTemplate getTemplate(){return new ItemTemplate();}}
class RecipeList{int getItemId(){return 88;}}
enum PartyDistributionType{FINDERS_KEEPERS}
class Party{final List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}PartyDistributionType getDistributionType(){return PartyDistributionType.FINDERS_KEEPERS;}}
class Player{final int id;final boolean live;Party party;Player(int i,boolean l){id=i;live=l;}int getObjectId(){return id;}int getLevel(){return 40;}boolean isInParty(){return true;}Party getParty(){return party;}boolean isInsideZone(int z){return false;}boolean isDead(){return false;}double calculateDistance2D(Player p){return 1;}String getName(){return "P"+id;}Collection<RecipeList> getDwarvenRecipeBook(){return List.of(new RecipeList());}Collection<RecipeList> getCommonRecipeBook(){return List.of();}}
class PhantomHuntersConfig{static boolean HUNTER_LOOT_FIGHTS=true;}
class PhantomNear{static PhantomNear getInstance(){return new PhantomNear();}boolean isLive(Player p){return p.live;}}
class PhantomRelations{enum Kind{LOOT_FIGHT}static int records;static PhantomRelations getInstance(){return new PhantomRelations();}static boolean isHunter(Player p){return !p.live;}boolean isFriend(Player a,Player b){return false;}void record(Player a,Player b,Kind k){records++;}}
class PhantomQuarrels{static PhantomQuarrels getInstance(){return new PhantomQuarrels();}static boolean enabled(){return true;}static boolean turns(Party p){return false;}void about(Player a,Player b,PhantomRelations.Kind k,String w,long n){}}
class PhantomPartyRules{static boolean dealt(Party p){return false;}}
class PhantomChat{static int said;static PhantomChat getInstance(){return new PhantomChat();}void hunterEvent(Player h,Player p,String k,String w,String f,long g){said++;}}
class PhantomHunterManager{static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean isHunting(Player p){return true;}}
class PhantomTemplate{boolean isReckless(){return false;}boolean isCautious(){return false;}}
class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return null;}}
class Rnd{static int get(int n){return 0;}}
class Moments{static final Logger LOGGER=Logger.getLogger("t");static final int FIGHT_RANGE=1500,FIGHT_CHANCE=30,JOKE_CHANCE=15,LEAVE_CHANCE=35;static final long SAY_GAP=1;static final String[] TOOK_SAY={"хоть бы спросил"};long _testWorth=1,_fightNext;int _fights;
long worth(int l){return 1;}static long gap(){return 0;}static String pick(String... s){return s[0];}void fight(Player a,Player b,String w,long n,boolean l){}
""" + method(text("Moments"), "private void onItemAdd(").replace("Kind.LOOT", "PhantomRelations.Kind.LOOT") + method(text("Moments"), "private static boolean crafts(") + """
}
public class LootEvent{static void add(Moments m,Player p,Item i)throws Exception{var x=Moments.class.getDeclaredMethod("onItemAdd",Player.class,Item.class);x.setAccessible(true);m._fightNext=0;x.invoke(m,p,i);}
public static void main(String[] a)throws Exception{Moments.LOGGER.setLevel(Level.OFF);Moments m=new Moments();Party party=new Party();Player live=new Player(1,true),pawn=new Player(2,false);live.party=pawn.party=party;party.all.addAll(List.of(live,pawn));
add(m,live,new Item(2));assert PhantomRelations.records==0&&PhantomChat.said==0:"отдал через обмен — вещь у пешки, упрекать не за что";
Item own=new Item(1);own.id=88;add(m,live,own);assert PhantomRelations.records==0&&PhantomChat.said==0:"скрафтил сам";
add(m,live,new Item(1));assert PhantomRelations.records==1&&PhantomChat.said==1:"подобрал сам — как раньше";}}
""")

    def test_promises(self):
        model = text("PromiseModel")
        java("Promises", model[model.index("import java"):].replace("final class PhantomPromiseModel", "class PhantomPromiseModel") + """
class Promises{public static void main(String[] a){final long t=1_700_000_000L,day=86400;
var map=new LinkedHashMap<Integer,PhantomPromiseModel.Promise>();
// Откликнулся, поиграли 15 минут: до «сдержал» мало, но «так и не позвал» — неправда.
var p=PhantomPromiseModel.make(map,1,t,0);PhantomPromiseModel.reminded(p,t+day);assert !PhantomPromiseModel.partied(p,t+day+900,0,900);
for(int i=1;i<=70;i++)PhantomPromiseModel.joint(p,t+day+900+i*60,0,60);
assert p.joint>=PhantomPromiseModel.CHANCE&&PhantomPromiseModel.verdict(p)==PhantomPromiseModel.State.EXPIRED:p;
// Та же встреча по-прежнему не в счёт, а уговор не в пати засчитывает первую же.
var same=PhantomPromiseModel.make(map,2,t,0);assert !PhantomPromiseModel.partied(same,t+1300,0,1300)&&same.party==0;
var asked=PhantomPromiseModel.make(map,3,t,0);asked.fresh=true;
var back=PhantomPromiseModel.parse(PhantomPromiseModel.serialize(map.values()));assert back.equals(map)&&back.get(3).fresh&&!back.get(2).fresh:back;
assert PhantomPromiseModel.partied(back.get(3),t+1300,0,1300)&&back.get(3).state==PhantomPromiseModel.State.KEPT;
assert PhantomPromiseModel.parse("5:o:100:0:0:0:0:0").size()==1:"прежние записи читаются";}}
""")
        src = text("Promises")
        self.assertIn("player.isOnline() && !player.isInOfflineMode()", method(src, "private void follow("))
        self.assertIn("|| player.isInOfflineMode()", method(src, "private void parted("))
        self.assertIn(".fresh = !hunter.isInParty() || (hunter.getParty() != player.getParty())", method(src, "public boolean propose("))
        self.assertNotIn("fresh", method(src, "private void parted("))
        free = method(src, "private static boolean invitable(")
        for rule in ("!PhantomQuarrels.getInstance().bars(hunter, player)", "!PhantomQuarrels.getInstance().byTurn(hunter, player)", "!PhantomChat.ignores(player, hunter)"):
            self.assertIn(rule, free)

    def test_ignored_pawn_is_silent(self):
        java("Ignored", """
import java.util.*;import java.util.function.*;import java.util.logging.*;
enum ChatType{GENERAL,WHISPER,CLAN,PARTY}
record CreatureSay(Player who,ChatType type,String name,String text){}
class Group{void broadcastCSToOnlineMembers(CreatureSay s,Player p){}void broadcastCreatureSay(CreatureSay s,Player p){}}
class Player{final int id;final Set<Integer> block=new HashSet<>();boolean refuses,silent;int got;Player(int i){id=i;}int getObjectId(){return id;}String getName(){return "P"+id;}boolean isOnline(){return true;}boolean isSilenceMode(int who){return silent;}void sendPacket(CreatureSay s){got++;}Group getClan(){return null;}Group getParty(){return null;}boolean isInParty(){return false;}}
class BlockList{static boolean isBlocked(Player o,Player t){return o.refuses||o.block.contains(t.id);}}
class World{static List<Player> near;static <T> void forEachVisibleObjectInRange(Player p,Class<T> c,int r,Consumer<Player> f){near.forEach(f);}}
class CombatEventPolicy{static boolean sanctioned(Player a,Player b){return false;}}
class PhantomChatBank{static PhantomChatBank getInstance(){return new PhantomChatBank();}void spoke(Player p,String t){}}
class PhantomQuiet{static PhantomQuiet getInstance(){return new PhantomQuiet();}void said(Player p,String t,long n){}}
class PhantomGestures{static PhantomGestures getInstance(){return new PhantomGestures();}void onSaid(Player p,String t){}}
class PhantomSpeech{static String line(String s){return s;}}
class PhantomSaid{static int kept;static void said(Player a,Player b,String s){kept++;}}
class PhantomChat{static final Logger LOGGER=Logger.getLogger("t");static final Set<String> UNSOLICITED_EVENTS=Set.of();int asked;void event(Player h,Player o,String k,String w,String f,long c,boolean u,Consumer<String> out){asked++;out.accept(f);}
""" + taken("Chat", "static boolean ignores(", "private static void sayHunter(", "private static void sayNear(", "private static void say(") + "\n" + method(text("Chat"), "public void hunterEvent(Player hunter, Player other, String kind, String what, String fallback, long cooldown, boolean whisper)") + """
}
class Companion{""" + method(text("CompanionManager"), "static void whisper(") + """}
public class Ignored{static PhantomChat chat=new PhantomChat();static int heard(Player live,Player pawn){live.got=0;PhantomChat.sayNear(pawn,"привет","say");PhantomChat.say(pawn,live,"whisper","шёпот");PhantomChat.sayHunter(pawn,live,"GRUDGE","шёпот",true);Companion.whisper(pawn,live,"шёпот");chat.hunterEvent(pawn,live,"PROMISE","что","шёпот",1,true);return live.got;}
public static void main(String[] a){PhantomChat.LOGGER.setLevel(Level.OFF);Player live=new Player(1),pawn=new Player(2),other=new Player(3);World.near=List.of(live,other);
assert heard(live,pawn)==5&&PhantomSaid.kept==1&&chat.asked==1:live.got;
live.block.add(2);assert heard(live,pawn)==0:"в чёрном списке: "+live.got;assert PhantomSaid.kept==1&&chat.asked==1:"не сказала — не помнит и модель не звала";assert other.got==2:"остальные слышат";
assert heard(live,other)==5:"не та пешка";live.block.clear();live.refuses=true;assert heard(live,pawn)==0:"отказ от всех сообщений";
live.refuses=false;live.silent=true;assert heard(live,pawn)==1:"режим тишины глушит шёпот, как у игроков";}}
""")
        self.assertIn("|| PhantomChat.ignores(player, hunter))", method(text("Initiative"), "private boolean allowed("))

    def test_offline_shop_is_no_audience(self):
        java("Audience", """
import java.util.function.*;
class Player{final boolean live;double far;Player(boolean l){live=l;}double calculateDistance2D(Player p){return p.far;}}
class PhantomNear{static PhantomNear getInstance(){return new PhantomNear();}boolean isLive(Player p){return p.live;}}
class World{static Player only;static Player getFirstVisibleObject(Player p,Class<Player> c,Predicate<Player> f){return f.test(only)?only:null;}}
class Banter{""" + consts("Banter", "AUDIENCE") + method(text("Banter"), "static boolean audience(") + """}
public class Audience{public static void main(String[] a){Player pawn=new Player(false);World.only=new Player(false);assert !Banter.audience(pawn):"лавка вышедшего из игры";World.only=new Player(true);assert Banter.audience(pawn);World.only.far=1300;assert !Banter.audience(pawn);}}
""")
        # Публика — по цепочке isLive → isVisibleHuman → isHuman: последняя и отсеивает лавку вышедшего из игры.
        for name, needs in (("boolean isLive(", "isVisibleHuman(player)"), ("static boolean isVisibleHuman(", "isHuman(player)"),
                            ("static boolean isHuman(", "!player.getClient().isDetached()")):
            self.assertIn(needs, method(text("Near"), name))
        tick = method(text("Banter"), "public void tick(")
        self.assertIn("if (!audience(hunter))", tick)
        self.assertNotIn("getFirstVisibleObject", tick)


if __name__ == "__main__":
    unittest.main()
