# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Слияние кланов пешек переживает падение сервера и выключенный компьютер (docs/PHANTOMS.md, 4.234). Настоящий код PhantomClanFate и его правил, мир — заглушки."""
import re
import unittest

if __package__:
    from .test_clan_trials import ROOT, body, pair
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_clan_trials import ROOT, body, pair
    from test_hunter_market_chat import method, run_java, source


def fate():
    code = pair("ClanFateModel", "ClanFate")
    # ZoneId у Java и у игры — разные: у правил он из Java.
    cut = code.index("class PhantomClanFate extends")
    return re.sub(r"(?<![\w.])ZoneId ", "java.time.ZoneId ", code[:cut]) + code[cut:]


class ClanFateTest(unittest.TestCase):
    def test_merge(self):
        run_java(self, "import java.time.DayOfWeek;import java.time.Instant;import java.time.LocalTime;import java.time.ZonedDateTime;\nimport java.time.temporal.*;\nimport java.util.concurrent.*;\n" + CHECK + fate())

    def test_loans(self):
        """Долг расходящемуся клану — сразу во второй; полон второй — вещь остаётся у должника."""
        give = method("ClanStock", "private static void giveBack(")
        run_java(self, LOANS.replace("//CODE", give + method("ClanStock", "private static boolean hasStock(")))
        self.assertIn("PhantomClanFate.home(origin).getWarehouse().validateCapacity(1)", method("ClanStock", "static boolean needed("))
        for cid in ("ct26_highfive", "epilogue", "interlude"):
            hall = source("ClanHall", cid)
            self.assertRegex(hall, r"STOCK_LEVEL\) (?:&& !|\|\| )PhantomClanFate\.closing\(clan\)", cid)

    def test_doors_closed(self):
        clans = source("HunterClans")
        join = method("HunterClans", "boolean join(")
        self.assertLess(join.index("PhantomClanFate.closing(clan)"), join.index("checkClanJoinCondition"))
        recruit = clans[clans.index("	Player recruit("):]
        self.assertLess(recruit.index("PhantomClanFate.expected(clan)) >= clan.getMaxNrOfMembers(0)"), recruit.index("relations.isFriend"))

    def test_siege(self):
        """Соклан вдали от замка — отпрашивается; у замка рядовой остаётся с ним и ждёт погибшего, а глава нападающих идёт к печати."""
        run_java(self, SIEGE.replace("//CODE", method("Siege", "private void askLeave(")) + body(source("SiegeLeave")))
        self.assertNotIn("mate.getClan() == clan", method("Siege", "void warn("))

    def test_war_flag(self):
        """Пачка вылазки предела патилидеров не занимает, а после вылазки это обычная пати."""
        run_java(self, """public class Check{static class Player{int getObjectId(){return 1;}}static class Group{volatile boolean pack,war;}
static final Map<Integer,Group> _groups=new HashMap<>();
""" + "".join(method("HunterParty", x) for x in ("int packs()", "void war(", "void warOver(")) + """
public static void main(String[] a){var t=new Check();var p=new Player();t.war(p);t.warOver(p);var g=new Group();g.pack=true;_groups.put(1,g);assert t.packs()==1;t.warOver(p);assert g.pack:"чужую пачку не трогает";t.war(p);assert t.packs()==0;t.warOver(p);assert !g.pack&&!g.war;}}""")


CHECK = r"""
class Clock {static long now=1_800_000_000_000L;}
class Check {
    static final long D=86400000L;static PhantomClanFate fate;static Clan a,b;static Player la,lb,ma;static List<PhantomClanFateModel.Merge> merges;
    static Player man(Clan c,String n){final Player p=new Player(n);p.clan=c;c.list.add(new ClanMember(p));World.all.add(p);return p;}
    static Clan clan(int id,int people){final Clan c=new Clan(id);ClanTable.all.put(id,c);for(int i=0;i<people;i++)man(c,"P"+id+"_"+i);c.leader=c.list.get(0);return c;}
    static void world(){World.all.clear();ClanTable.all.clear();GlobalVariablesManager.map.clear();PhantomGlobals.base.clear();PhantomGlobals.fails=false;VillageMaster.filed=0;PhantomNews.said.clear();PhantomAbsence.left.clear();PhantomClanPower.living.clear();PhantomHuntersConfig.HUNTER_CLAN_MERGE=true;
        PhantomFort.forts.clear();fate=PhantomClanFate.getInstance();try{var f=PhantomClanFate.class.getDeclaredField("_closing");f.setAccessible(true);((Set<?>)f.get(fate)).clear();f=PhantomClanFate.class.getDeclaredField("_expected");f.setAccessible(true);f.set(fate,Map.of());}catch(Exception e){throw new AssertionError(e);}}
    static void pass(){Clock.now+=60000;call("pass",new Class<?>[]{List.class,long.class},new ArrayList<>(World.all),Clock.now);}
    static Object call(String n,Class<?>[] t,Object... x){try{var m=PhantomClanFate.class.getDeclaredMethod(n,t);m.setAccessible(true);return m.invoke(fate,x);}catch(java.lang.reflect.InvocationTargetException e){throw new RuntimeException(e.getCause());}catch(Exception e){throw new AssertionError(e);}}
    static String record(){return GlobalVariablesManager.map.getOrDefault("L2HubClanMerges","");}
    /** Договорились: a уходит в b. */
    static void agreed(){world();a=clan(1,3);b=clan(2,5);b.level=2;b.appetite=20;a.appetite=20;la=a.leader.player;lb=b.leader.player;ma=a.list.get(1).player;
        GlobalVariablesManager.map.put("L2HubClanFading_1",Long.toString(Clock.now-4*D));pass();assert record().startsWith("1,2,"):record();}
    static void empty(){while(a.list.size()>1){pass();}}
    static void dissolved(){agreed();empty();la.town=true;pass();assert a.dissolving>Clock.now+6*D&&VillageMaster.filed==1:a.dissolving;}
    public static void main(String[] x){java.util.logging.Logger.getLogger("PhantomClanFate").setLevel(java.util.logging.Level.OFF);saved();expired();gone();doors();chain();seats();parted();places();forts();}

    static void saved(){
        // Уговор в базе раньше, чем вышел первый человек.
        agreed();assert PhantomGlobals.base.get("L2HubClanMerges").equals(record())&&a.list.size()==3:PhantomGlobals.base;
        pass();assert a.list.size()==1&&ma.expiry>Clock.now&&ma.vars.saved>0;
        // База не отвечает — уговора нет, никто не выходит.
        world();a=clan(1,3);b=clan(2,5);a.appetite=b.appetite=20;GlobalVariablesManager.map.put("L2HubClanFading_1",Long.toString(Clock.now-4*D));PhantomGlobals.fails=true;
        pass();pass();assert record().isEmpty()&&a.list.size()==3&&!PhantomClanFate.closing(a)&&PhantomNews.said.isEmpty();
        PhantomGlobals.fails=false;pass();assert !record().isEmpty()&&PhantomClanFate.closing(a);
        // Отмена и конец тоже ложатся сразу.
        PhantomClanPower.living.add(2);pass();assert record().isEmpty()&&!PhantomGlobals.base.containsKey("L2HubClanMerges");
    }
    static void expired(){
        // Срок вышел при выключенном сервере: до задачи Mobius прошение второй раз не подают.
        dissolved();VillageMaster.filed=0;Clock.now=a.dissolving+D;pass();pass();assert VillageMaster.filed==0&&a.dissolving!=0&&!record().isEmpty();
        // А живой, выключенный ключ или давность отменяют роспуск и тогда.
        PhantomClanPower.living.add(1);pass();assert a.dissolving==0&&a.stored>0&&record().isEmpty();
        dissolved();Clock.now=a.dissolving+30*D;PhantomHuntersConfig.HUNTER_CLAN_MERGE=false;pass();assert a.dissolving==0&&!PhantomClanFate.closing(a);
        // Второй клан сам под роспуском, хоть срок и вышел: туда не идут.
        agreed();b.dissolving=Clock.now-1;pass();assert record().isEmpty()&&a.list.size()==3;
    }
    static void gone(){
        // Клан снесён, глава второго в игре: слияние кончается, и все обещавшие вступают.
        dissolved();a.dissolving=0;ClanTable.all.remove(1);la.clan=null;la.expiry=ma.expiry=0;pass();
        assert record().isEmpty()&&!PhantomClanFate.closing(a)&&la.clan==b&&ma.clan==b:record();
        // Взносы казны переписаны на преемника; база молчит — слияние ждёт и повторяет.
        assert PhantomEscrow.moved.getLast().startsWith("1>2"):PhantomEscrow.moved;final int moved=PhantomEscrow.moved.size();
        dissolved();ClanTable.all.remove(1);la.clan=null;PhantomEscrow.down=true;pass();assert !record().isEmpty()&&PhantomEscrow.moved.size()==moved;PhantomEscrow.down=false;pass();assert record().isEmpty()&&PhantomEscrow.moved.size()==moved+1;
        // И когда главы второго в игре нет.
        dissolved();ClanTable.all.remove(1);la.clan=null;lb.online=false;pass();assert record().isEmpty()&&!PhantomClanFate.closing(a);
    }
    static void doors(){
        // Склад: в роспуск — только пустой; долг и позже идёт во второй клан.
        agreed();a.stock.items.add(new Item());empty();la.town=true;b.stock.slots=0;pass();pass();assert VillageMaster.filed==0&&a.stock.items.size()==1:"второй склад полон";
        b.stock.slots=9;pass();assert a.stock.items.isEmpty()&&b.stock.items.size()==1;
        assert PhantomClanFate.home(a)==b&&PhantomClanFate.home(b)==b;
        ClanTable.all.remove(2);assert PhantomClanFate.home(a)==a;
    }
    @SuppressWarnings("unchecked") static void chain(){
        // К малому клану уже идут люди: сам он не расходится, и вторые люди на те же места не идут.
        world();for(int i=10;i<30;i++)clan(i,9).leader.player.online=false;a=clan(1,3);b=clan(2,4);final Clan c=clan(3,5);a.appetite=b.appetite=c.appetite=20;for(int i=1;i<4;i++)GlobalVariablesManager.map.put("L2HubClanFading_"+i,Long.toString(Clock.now-4*D));
        GlobalVariablesManager.map.put("L2HubClanMerges","1,2,"+Clock.now);try{final var f=PhantomClanFate.class.getDeclaredField("_closing");f.setAccessible(true);((Set<Integer>)f.get(fate)).add(1);}catch(Exception e){throw new AssertionError(e);}call("agree",new Class<?>[]{List.class,long.class},new ArrayList<>(PhantomClanFateModel.decode(record())),Clock.now);
        assert !record().contains(";"):record();
        // Свободная пара — пожалуйста.
        final Clan d=clan(4,6);d.appetite=20;call("agree",new Class<?>[]{List.class,long.class},new ArrayList<>(PhantomClanFateModel.decode(record())),Clock.now);assert record().contains(";3,4,"):record();
    }
    @SuppressWarnings("unchecked") static void seats(){
        // Места второго клана уже обещаны: третьему туда нельзя, хоть сам он и подходит.
        for(boolean taken:new boolean[]{true,false}){world();for(int i=10;i<30;i++)clan(i,9).leader.player.online=false;a=clan(1,3);b=clan(2,5);final Clan c=clan(3,3);a.appetite=b.appetite=c.appetite=20;GlobalVariablesManager.map.put("L2HubClanFading_3",Long.toString(Clock.now-4*D));a.leader.player.online=false;
        if(taken)GlobalVariablesManager.map.put("L2HubClanMerges","1,2,"+Clock.now);call("agree",new Class<?>[]{List.class,long.class},new ArrayList<>(PhantomClanFateModel.decode(record())),Clock.now);assert record().contains("3,2,")!=taken:record();}
    }
    static void parted(){
        // Глава вот-вот уйдёт надолго — не договариваются.
        world();a=clan(1,3);b=clan(2,5);a.appetite=b.appetite=20;GlobalVariablesManager.map.put("L2HubClanFading_1",Long.toString(Clock.now-4*D));PhantomAbsence.left.put(a.getLeaderName(),9L);pass();assert record().isEmpty();
        PhantomAbsence.left.clear();PhantomAbsence.left.put(b.getLeaderName(),9L);pass();assert record().isEmpty();
        // Ушёл посреди слияния — склад всё равно у второго клана.
        agreed();a.stock.items.add(new Item());empty();la.online=false;pass();assert a.stock.items.size()==1:"просто не в игре";
        PhantomAbsence.left.put(a.getLeaderName(),9L);pass();assert a.stock.items.isEmpty()&&b.stock.items.size()==1;
    }
    static void forts(){
        // Клан с фортом сам не расходится, пока форт у него; форт ушёл — всё как обычно. Принять к себе чужих людей форт не мешает.
        world();a=clan(1,3);b=clan(2,5);a.appetite=b.appetite=20;GlobalVariablesManager.map.put("L2HubClanFading_1",Long.toString(Clock.now-4*D));PhantomFort.forts.add(1);pass();pass();assert record().isEmpty()&&a.list.size()==3;
        PhantomFort.forts.clear();PhantomFort.forts.add(2);pass();assert record().startsWith("1,2,"):record();
    }
    static void places(){
        // Места держат за обещавшими.
        agreed();pass();pass();assert PhantomClanFate.expected(b)==2:PhantomClanFate.expected(b);
        // Штраф прошёл — вступают, и ждать больше некого.
        ma.expiry=0;pass();assert ma.clan==b&&PhantomClanFate.expected(b)==1&&!PhantomClanFate.promised(ma);
        // Мест нет — свободен сразу, а не через три недели.
        final Player late=World.all.stream().filter(PhantomClanFate::promised).findFirst().get();b.limit=b.list.size();pass();assert PhantomClanFate.promised(late):"штраф ещё идёт";
        late.expiry=0;pass();assert !PhantomClanFate.promised(late)&&late.clan==null&&PhantomClanFate.expected(b)==0&&PhantomHunterClans.refused==0;
    }
}
class ThreadPool {static void execute(Runnable r){r.run();}}
class PhantomHuntersConfig {static boolean HUNTER_CLANS=true,HUNTER_CLAN_HEIR,HUNTER_CLAN_MERGE=true;static String HUNTERS_SELF_TEST="";}
class Vars {final Map<String,String> map=new HashMap<>();int saved;String getString(String k,String d){return map.getOrDefault(k,d);}void set(String k,String v){map.put(k,v);}void remove(String k){map.remove(k);}void storeMe(){saved++;}}
class GlobalVariablesManager {static final Map<String,String> map=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}String getString(String k,String d){return map.getOrDefault(k,d);}long getLong(String k,long d){return map.containsKey(k)?Long.parseLong(map.get(k)):d;}boolean hasVariable(String k){return map.containsKey(k);}void set(String k,Object v){map.put(k,v.toString());}void remove(String k){map.remove(k);}}
class PhantomGlobals {static final Map<String,String> base=new HashMap<>();static boolean fails;static boolean save(String k){if(fails)return false;final String v=GlobalVariablesManager.map.get(k);if(v==null)base.remove(k);else base.put(k,v);return true;}}
class WorldObject {int getInstanceId(){return 0;}}
enum ZoneId {PEACE}
class Player extends WorldObject {
    static int ids=100;final int id=++ids;final String name;Clan clan;long expiry;boolean online=true,town;final Vars vars=new Vars();Player(String n){name=n;}
    int getObjectId(){return id;}String getName(){return name;}int getLevel(){return 40;}boolean isOnline(){return online;}Clan getClan(){return clan;}Vars getVariables(){return vars;}long getClanJoinExpiryTime(){return expiry;}
    boolean isInsideZone(ZoneId z){return town;}boolean isDead(){return false;}boolean isInCombat(){return false;}boolean isTeleporting(){return false;}boolean isInOlympiadMode(){return false;}boolean isOnEvent(){return false;}boolean isInStoreMode(){return false;}boolean isInParty(){return false;}
    double calculateDistance2D(WorldObject o){return 1;}int getPowerGrade(){return 5;}boolean hasAccess(ClanAccess a){return false;}boolean isClanLeader(){return clan!=null&&clan.leader.player==this;}ClanPrivileges getClanPrivileges(){return new ClanPrivileges(0);}void setClanPrivileges(ClanPrivileges p){}
}
class VillageMaster extends WorldObject {static int filed;void onBypassFeedback(Player p,String c){if(c.equals("dissolve_clan")&&p.clan.dissolving<=Clock.now){filed++;p.clan.dissolving=Clock.now+7*86400000L;}}}
class World {static final List<Player> all=new ArrayList<>();static Collection<WorldObject> getVisibleObjects(){return List.of(new VillageMaster());}}
class ClanMember {final Player player;ClanMember(Player p){player=p;}Player getPlayer(){return player;}int getObjectId(){return player.id;}int getPledgeType(){return 0;}String getName(){return player.name;}void setPowerGrade(int g){}}
enum ClanAccess {INVITE_MEMBER;int getMask(){return 1;}}
class ClanPrivileges {ClanPrivileges(int m){}int getMask(){return 0;}void enableAll(){}}
class Item {int getId(){return 1;}int getObjectId(){return 1;}long getCount(){return 1;}boolean isStackable(){return false;}}
enum ItemProcessType {TRANSFER}
class ItemContainer {final List<Item> items=new ArrayList<>();int slots=99;int getSize(){return items.size();}List<Item> getItems(){return items;}boolean validateCapacity(int n){return items.size()+n<=slots;}Item getItemByItemId(int id){return null;}Item transferItem(ItemProcessType p,int o,long n,ItemContainer to,Player who,Object r){assert who!=null;final Item i=items.remove(0);to.items.add(i);return i;}}
class Clan {
    static final int SUBUNIT_ACADEMY=-1;final int id;int level=1,limit=15,appetite=5,stored;long dissolving;ClanMember leader;final List<ClanMember> list=new ArrayList<>();final ItemContainer stock=new ItemContainer();Clan(int i){id=i;}
    int getId(){return id;}String getName(){return "C"+id;}int getLevel(){return level;}Collection<ClanMember> getMembers(){return new ArrayList<>(list);}int getMembersCount(){return list.size();}ClanMember getLeader(){return leader;}String getLeaderName(){return leader.player.name;}int getLeaderId(){return leader.player.id;}ClanMember getClanMember(int i){return null;}
    int getNewLeaderId(){return 0;}void setNewLeaderId(int i,boolean b){}void setNewLeader(ClanMember m){}int getMaxNrOfMembers(int t){return limit;}int getSubPledgeMembersCount(int t){return list.size();}long getDissolvingExpiryTime(){return dissolving;}void setDissolvingExpiryTime(long t){dissolving=t;}void updateClanInDB(){stored++;}
    ItemContainer getWarehouse(){return stock;}int getAllyId(){return 0;}boolean isAtWar(){return false;}boolean isAtWarWith(int i){return false;}int getCastleId(){return 0;}int getHideoutId(){return 0;}int getAuctionBiddedAt(){return 0;}ClanPrivileges getRankPrivs(int r){return new ClanPrivileges(0);}void setRankPrivs(int r,int m){}
}
class ClanTable {static final Map<Integer,Clan> all=new LinkedHashMap<>();static ClanTable getInstance(){return new ClanTable();}Clan getClan(int i){return all.get(i);}Collection<Clan> getClans(){return all.values();}}
class Castle {int getResidenceId(){return 1;}}
class CastleManager {static CastleManager getInstance(){return new CastleManager();}List<Castle> getCastles(){return List.of();}}
class SiegeManager {static SiegeManager getInstance(){return new SiegeManager();}boolean checkIsRegistered(Clan c,int i){return false;}}
class PhantomHunterClans {static int refused;static PhantomHunterClans getInstance(){return new PhantomHunterClans();}int testClanId(){return 0;}static boolean isHunterClan(Clan c){return true;}static boolean isHunter(Player p){return true;}int appetite(Clan c){return c.appetite;}
    record Traits(double leadership){}Traits traits(Player p){return new Traits(1);}boolean join(Clan c,Player l,Player h,boolean f){if(h.expiry>Clock.now||c.list.size()>=c.limit){refused++;return false;}h.clan=c;c.list.add(new ClanMember(h));return true;}}
class PhantomClanPower {static final int DEPUTY_MEMBERS=5,DEPUTIES=2,OFFICER_RANKS=4,RANKS_OFFICER=1;static final Set<Integer> living=new HashSet<>();static boolean hasLiving(Clan c){return living.contains(c.id);}}
class PhantomClanTrialModel {static Style style(int id){return Style.RAID;}}
enum Style {WAR,TRADE,RAID,FRIENDS}
class PhantomAbsence {static final Map<String,Long> left=new HashMap<>();static boolean enabled(){return true;}static long daysLeft(String n,long t){return left.getOrDefault(n,0L);}}
class PhantomLifecycle {static PhantomLifecycle getInstance(){return new PhantomLifecycle();}boolean retired(String n){return false;}}
class PhantomRelations {static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return false;}boolean isFriend(Player a,Player b){return false;}}
class PhantomClans {static final PhantomClans I=new PhantomClans();static PhantomClans getInstance(){return I;}boolean living(Player p){return false;}}
class PhantomChat {static PhantomChat getInstance(){return new PhantomChat();}void hunterShout(Player p,String s){}void clanEvent(Player a,Player b,Clan c,String k,String w,String f,long g){}}
class PhantomNews {static final List<String> said=new ArrayList<>();static void post(String k,String t,String w,Player a){said.add(t);}}
class PhantomSpeech {static String format(String s,Object... a){return String.format(s,a);}}
class PhantomCompat {static void store(Player p){}static void leaveClan(Player p){p.clan.list.removeIf(m->m.player==p);p.clan=null;p.expiry=Clock.now+86400000L;}}
class PhantomHunterManager {static boolean engaged(Player p){return false;}}
class PhantomSubUnits {static int unitFor(Clan c,Player p){return 0;}}
class PhantomRed{static boolean is(Object p){return false;}}
class PhantomEscrow{static boolean down;static final List<String> moved=new ArrayList<>();static boolean inherit(int a,int b,String n){if(!down)moved.add(a+">"+b+n);return !down;}}
class PhantomSiege {static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return false;}}
class PhantomFort {static final Set<Integer> forts=new HashSet<>();static PhantomFort getInstance(){return new PhantomFort();}boolean holds(Clan c){return forts.contains(c.id);}}
"""

LOANS = r"""
public class Check{
static final Logger LOGGER=Logger.getLogger("t");static final int MIN_CLAN_LEVEL=1;static final Map<Integer,Integer> loans=new HashMap<>();static Map<Integer,Integer> loans(Player p){return loans;}static void save(Player p){}
//CODE
public static void main(String[] a){LOGGER.setLevel(Level.OFF);
final Clan from=new Clan(1),into=new Clan(2);ClanTable.all.put(1,from);final Player p=new Player();p.clan=into;var done=new ArrayList<String>();
loans.put(7,1);p.bag.items.add(new Item());PhantomClanFate.home=into;PhantomClanFate.closing=from;giveBack(p,null,done);assert from.stock.items.isEmpty()&&into.stock.items.size()==1&&loans.isEmpty()&&done.size()==1;
loans.put(7,1);p.bag.items.add(new Item());into.stock.full=true;giveBack(p,null,done);assert p.bag.items.size()==1&&loans.size()==1&&from.stock.items.isEmpty():"полон — у должника";
ClanTable.all.clear();giveBack(p,null,done);assert p.bag.items.size()==1&&loans.isEmpty():"клана нет — его";
assert hasStock(p);p.clan=from;assert !hasStock(p):"в расходящийся не сдают";}}
class Item{int getId(){return 1;}int getObjectId(){return 7;}String getName(){return "x";}boolean isEquipped(){return false;}int getLocationSlot(){return 0;}}
enum ItemProcessType{TRANSFER}
class Inventory extends ItemContainer{static final int PAPERDOLL_RHAND=1;Item getPaperdollItem(int i){return new Item();}void unEquipItemInSlot(int i){}}
class ItemContainer{final List<Item> items=new ArrayList<>();boolean full;boolean validateCapacity(int n){return !full;}Item getItemByObjectId(int i){return items.isEmpty()?null:items.get(0);}Item transferItem(ItemProcessType t,int o,long n,ItemContainer to,Object w,Object r){final Item i=items.remove(0);to.items.add(i);return i;}}
class Clan{final int id;final ItemContainer stock=new ItemContainer();Clan(int i){id=i;}int getId(){return id;}int getLevel(){return 5;}String getName(){return "C"+id;}ItemContainer getWarehouse(){return stock;}}
class ClanTable{static final Map<Integer,Clan> all=new HashMap<>();static ClanTable getInstance(){return new ClanTable();}Clan getClan(int i){return all.get(i);}}
class Player{Clan clan;final Inventory bag=new Inventory();Inventory getInventory(){return bag;}int getClanId(){return clan.id;}Clan getClan(){return clan;}String getName(){return "P";}int getLevel(){return 1;}void broadcastUserInfo(){}}
class PhantomTemplate{}class PhantomHunterOutfit{static void update(Player p,PhantomTemplate t){}}class PhantomCompat{static void refreshExpertisePenalty(Player p){}}class PhantomClanStock{}
class PhantomClanFate{static Clan home,closing;static Clan home(Clan c){return c==closing?home:c;}static boolean closing(Clan c){return c==closing;}}
class PhantomHunterClans{static boolean isHunterClan(Clan c){return true;}static boolean isHunter(Player p){return true;}}
"""

SIEGE = r"""
public class Check{
static final int FAR=6000,MIN_FIGHTER_LEVEL=20;static final long COME_BACK=300000;final Map<Integer,Long> _present=new HashMap<>();static final Logger LOGGER=Logger.getLogger("t");final Map<Integer,Long> _asked=new HashMap<>();final Set<Integer> _staying=new HashSet<>();
static class Clan{}static class Siege{boolean checkIsAttacker(Clan c){return c==ours;}boolean checkIsDefender(Clan c){return false;}}static class Loc{}
static class Field{final Siege siege=new Siege();final String name="Aden";Loc rally=new Loc();}
static class Player{final String name;Clan clan=ours;boolean head;double far;Player(String n){name=n;}int getObjectId(){return name.hashCode();}String getName(){return name;}int getLevel(){return 60;}Clan getClan(){return clan;}boolean isClanLeader(){return head;}double calculateDistance2D(Loc l){return far;}}
static class PhantomTemplate{}static class PhantomHuntersConfig{static boolean HUNTER_SIEGES=true,HUNTER_SIEGE_ASK_LEAVE=true;}
static class PhantomCompanionManager{static final List<String> said=new ArrayList<>();static int released;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}static void partySay(Player p,String s){said.add(s);}void release(PhantomTemplate t,boolean q){released++;}}
static class PhantomHunterParty{static PhantomHunterParty getInstance(){return new PhantomHunterParty();}boolean isLeader(Player p){return false;}void part(Player p,String s,long n){}}
static final Clan ours=new Clan();static final Player mate=new Player("Man");final Field battle=new Field();Field fieldOf(Player p){return battle;}static Player livingMate(Player p){return mate;}static boolean partyFights(Player p){return false;}static boolean boss(Player p){return false;}
//CODE
static int left(boolean head,double far){final Check t=new Check();final Player p=new Player("Pawn");p.head=head;mate.far=far;PhantomCompanionManager.said.clear();PhantomCompanionManager.released=0;for(long now=0;now<=60000;now+=1000)t.askLeave(p,new PhantomTemplate(),now);return PhantomCompanionManager.released>0?PhantomCompanionManager.said.size():0;}
public static void main(String[] a){LOGGER.setLevel(Level.OFF);assert left(false,50000)>0:"соклан вдали";assert left(false,1000)==0:"вместе у замка";assert left(true,1000)>0:"печать берёт глава";assert left(true,50000)>0;
// Погиб у замка и встал в городе: ждут, пока вернётся, но не вечно. Главе к печати и тогда.
assert waits(false)>=300000&&waits(false)<=330000:waits(false);assert waits(true)<=30000:waits(true);
mate.clan=null;assert left(false,1000)>0;}
static long waits(boolean head){final Check t=new Check();final Player p=new Player("Pawn");p.head=head;PhantomCompanionManager.released=0;for(long now=1000;now<=900000;now+=1000){mate.far=now<=10000?1000:50000;t.askLeave(p,new PhantomTemplate(),now);if(PhantomCompanionManager.released>0)return now-10000;}return -1;}}
"""


if __name__ == "__main__":
    unittest.main()
