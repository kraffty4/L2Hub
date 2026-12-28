# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Скачки и манор. Оба занятия целиком, мир заменён кассой, одним замком и одним монстром."""
import unittest
from tests.test_hunter_market_chat import ROOT, source, run_java, method


class HobbiesTest(unittest.TestCase):
    def test_cycles(self):
        java = ""
        for name in ("Hobbies", "Manor"):
            java += "\n".join(line for line in source(name, "ct26_highfive").splitlines()
                              if not line.startswith(("package ", "import org."))).replace("public final class", "final class").replace("import java.", "// import java.")
        threat = method("Fishing", "static Monster threat(", "ct26_highfive")
        run_java(self, STAND.replace("// THREAT", threat) + java)

    def test_native(self):
        patch = (ROOT / "patches/ct26_highfive/0756-hunter-hobbies.patch").read_text(encoding="utf8")
        for call in ("RequestBuySeed::buySeed", "RequestProcureCropList::sellCrop", "request.new CropHolder",
                     "new ItemHolder(id, count)", "PhantomHobbies.ticket", "setBetOnLane(lane, price, true)"):
            self.assertIn(call, patch)
        self.assertEqual(patch.count("+\t\t\trequest.trade(player);"), 2)
        ledger = source("TownLedger", "ct26_highfive")
        self.assertLess(ledger.index("UPDATE items SET enchant_level=?,custom_type1=?,custom_type2=?"), ledger.index("final Item restored = Item.restoreFromDb"))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        for value in ("HunterManor = False", "HunterRaces = False", "HunterHobbiesMax = 3"):
            self.assertIn(value, ini)


STAND = """
import java.lang.management.ManagementFactory;
import java.util.concurrent.*;
import java.util.function.*;
enum Drive {NONE,LEADS,DONE}
class Check {
 static long now=200000000;
 static Drive tick(Player p){return PhantomHobbies.drive(p,true,now+=3000);}
 public static void main(String[] args) {
  Player p=new Player(), other=new Player();
  assert !PhantomHobbies.start(p,now);
  assert !PhantomHobbies.keeps(new Item(4443)) && !PhantomHobbies.keeps(new Item(5125));
  PhantomHuntersConfig.HUNTER_RACES=true;
  assert PhantomHobbies.keeps(new Item(4443));
  // Дорога дороже пятидесятой части кошелька — сегодня не поедет, завтра посчитает снова.
  PhantomFares.price=1001;assert !PhantomHobbies.start(p,now);PhantomFares.price=1000;assert !PhantomHobbies.start(p,now);now+=90000000;
  assert PhantomHobbies.start(p,now) && !PhantomHobbies.start(other,now);PhantomFares.price=0;
  assert tick(p)==Drive.LEADS && p.cash==99900 && p.bag.containsKey(4443);
  assert tick(p)==Drive.LEADS && p.cash==99900;
  p.party=true;assert tick(p)==Drive.NONE && !PhantomHobbies.busy(p);
  p.party=false;assert PhantomHobbies.start(p,now);
  MonsterRaceManager.number++;assert tick(p)==Drive.DONE && p.cash==100100 && !p.bag.containsKey(4443);
  assert !PhantomHobbies.start(p,now);
  p.bag.put(4443,new Item(4443));
  MonsterRaceManager.missing=true;assert !PhantomHobbies.start(p,now);
  MonsterRaceManager.missing=false;MonsterRaceManager.odds=0;
  assert PhantomHobbies.start(p,now);assert tick(p)==Drive.DONE && !p.bag.containsKey(4443) && p.cash==100101;
  assert !PhantomHobbies.start(p,now);
  PhantomHuntersConfig.HUNTER_RACES=false;
  PhantomHuntersConfig.HUNTER_MANOR=true;
  PhantomHobbies.manor((buyer,c,id,n)->{assert id==50 && n==1;buyer.cash-=10;buyer.bag.put(50,new Item(50));},
   (buyer,c,item,n)->{assert item.id==60 && n==1;buyer.bag.remove(60);buyer.bag.put(70,new Item(70));},(x,y)->1);
  var manor=CastleManorManager.m;
  PhantomManor.plan();assert manor.next==0 && PhantomHobbies.keeps(new Item(5125));
  CastleManager.owner=new Clan();PhantomClanPower.live=true;PhantomManor.plan();assert manor.next==0;
  PhantomClanPower.live=false;CastleManager.change=true;PhantomManor.plan();assert manor.next==0;
  CastleManager.change=false;PhantomManor.plan();assert manor.next==2;
  PhantomManor.plan();assert manor.next==2;
  // Сервер проспал 4:30: план оплачивается один раз, а не дарит казне «остаток». Замок с живым хозяином не трогаем.
  long day=86400000L,at=PhantomManor.approval(System.currentTimeMillis(),4,30);
  assert PhantomManor.approval(at,4,30)==at && at-PhantomManor.approval(at-1,4,30)>day-7200000 && at-PhantomManor.approval(at-1,4,30)<day+7200000;
  assert PhantomManor.owes(at-day,at,at+1) && !PhantomManor.owes(0,at,at+1) && !PhantomManor.owes(at,at,at+1) && !PhantomManor.owes(at-day,at,at-1);
  manor.approved=true;GeneralConfig.approve(System.currentTimeMillis()-3600000);
  PhantomManor.plan();assert CastleManager.paid==0 && GlobalVariablesManager.value>0;
  GlobalVariablesManager.value-=day;PhantomClanPower.live=true;PhantomManor.plan();assert CastleManager.paid==0;PhantomClanPower.live=false;
  GlobalVariablesManager.value-=day;PhantomManor.plan();PhantomManor.plan();assert CastleManager.paid==1900;
  manor.approved=false;
  assert PhantomHobbies.start(other,now);
  assert tick(other)==Drive.LEADS && other.cash==99900 && other.bag.containsKey(50);
  assert other.last==null;
  for(int i=0;i<2;i++){
   World.enemy=new Monster();World.enemy.victim=other;
   assert tick(other)==Drive.LEADS && World.enemy.dead && AutoUseTaskManager.active.contains(other);
   now+=130000;assert tick(other)==Drive.LEADS;
  }
  assert ItemHandler.sow==1 && !World.monster.seeded;
  for(int i=0;i<14 && PhantomHobbies.busy(other);i++)tick(other);
  assert ItemHandler.sow==2 && ItemHandler.reap==3;
  assert !PhantomHobbies.busy(other) && other.bag.keySet().equals(Set.of(5125,70)) : other.bag;
  assert AutoUseTaskManager.active.isEmpty();
  assert World.monster.dead && World.monster.seeded && other.cash==99900;
  now+=90000000;
  other.bag.put(60,new Item(60));assert PhantomHobbies.start(other,now);
  PhantomHuntersConfig.HUNTER_MANOR=false;assert tick(other)==Drive.DONE && other.bag.containsKey(60);
  PhantomHuntersConfig.HUNTER_MANOR=true;PhantomHuntersConfig.HUNTER_HOBBIES_MAX=20;
  HuntSpotData.big=true;HuntSpotData.scans=0;
  for(int i=0;i<20;i++)assert PhantomHobbies.start(new Player(),now);
  assert HuntSpotData.scans==20 && !PhantomHobbies.start(new Player(),now);
 }
}
class PhantomHuntersConfig {static boolean HUNTER_RACES,HUNTER_MANOR; static int HUNTER_HOBBIES_MAX=1;}
class GeneralConfig {static boolean ALLOW_RACE=true,ALLOW_MANOR=true;static int ALT_MANOR_APPROVE_TIME=4,ALT_MANOR_APPROVE_MIN=30;
 static void approve(long at){var c=Calendar.getInstance();c.setTimeInMillis(at);ALT_MANOR_APPROVE_TIME=c.get(Calendar.HOUR_OF_DAY);ALT_MANOR_APPROVE_MIN=c.get(Calendar.MINUTE);}}
class GlobalVariablesManager {static long value;static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}long getLong(String s,long v){return value;}void set(String s,long v){value=v;}}
class Rnd {static boolean nextBoolean(){return true;}static int get(int i){return 0;}static int get(int a,int b){return a;}}
class Item {
 int id;Item(int i){id=i;}int getId(){return id;}long getCount(){return 1;}int getObjectId(){return 17;}
 int getEnchantLevel(){return 1;}Item getEtcItem(){return this;}int getReferencePrice(){return 1;}
}
class Player {
 Map<Integer,Item> bag=new HashMap<>();boolean party;long cash=100000,lastTime;Npc last;Monster target;
 Player getInventory(){return this;}Player getVariables(){return this;}int getObjectId(){return hashCode();}
 boolean isInParty(){return party;}boolean isDead(){return false;}boolean isOnline(){return true;}boolean isMounted(){return false;}
 boolean isCursedWeaponEquipped(){return false;}boolean isInCombat(){return World.enemy!=null&&!World.enemy.dead&&World.enemy.victim==this;}boolean isCastingNow(){return false;}
 boolean isTeleporting(){return false;}boolean isInStoreMode(){return false;}boolean isMoving(){return false;}int getInstanceId(){return 0;}
 long getAdena(){return cash;}String getName(){return "test";}int getLevel(){return 30;}
 boolean validateCapacity(int n){return true;}boolean validateWeightByItemId(int id,long n){return true;}
 Item getItemByItemId(int id){return bag.get(id);}Player getAI(){return this;}void setIntentionActive(){}
 long getLong(String s,long v){return lastTime;}void set(String s,long n){lastTime=n;}void setRaceTicket(int n,int v){}
 void teleToLocation(Location l,boolean b){}double calculateDistance2D(Object o){return 1;}double calculateDistance3D(Object o){return 1;}
 Npc getLastFolkNPC(){return last;}void setLastFolkNPC(Npc n){last=n;}void setTarget(Monster m){target=m;}
}
record Location(int getX,int getY,int getZ){}
class Npc {
 int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}int getId(){return 35103;}boolean isSpawned(){return true;}
 boolean isDead(){return false;}Location getLocation(){return new Location(0,0,0);}int getInstanceId(){return 0;}
 boolean canInteract(Player p){return true;}String getName(){return "npc";}void onBypassFeedback(Player p,String s){}
}
class Merchant extends Npc {
 CastleManager getCastle(){return new CastleManager();}Merchant getTemplate(){return this;}Merchant getParameters(){return this;}int getInt(String key,int n){return 1;}
}
class RaceManager extends Npc {
 void onBypassFeedback(Player p,String s){
  if(s.equals("BuyTicket 21"))assert PhantomHobbies.ticket(p,this,1,100);
  else {assert s.equals("CalculateWin 17") && p.bag.remove(4443)!=null;p.cash+=MonsterRaceManager.odds==0?1:200;}
 }
}
class PhantomTownLedger {static Item buy(Player p,Npc n,int id,long count,long price,int race,int lane){
 assert id==4443 && count==1 && price==100 && race==1 && lane==1;p.cash-=price;Item item=new Item(id);p.bag.put(id,item);return item;}}
enum RaceState {ACCEPTING_BETS}
class MonsterRaceManager {
 static boolean missing;static double odds=2;static int number=1;static MonsterRaceManager getInstance(){return new MonsterRaceManager();}
 RaceState getCurrentRaceState(){return RaceState.ACCEPTING_BETS;}int getRaceNumber(){return number;}
 record HistoryInfo(int getRaceId,double getOddRate){}List<HistoryInfo> getHistory(){return missing?List.of():List.of(new HistoryInfo(1,odds));}
}
class SpawnTable {
 record Spawn(Npc getLastSpawn){}static SpawnTable getInstance(){return new SpawnTable();}
 List<Spawn> getSpawns(int id){return id==30995?List.of(new Spawn(new RaceManager())):id==35103?List.of(new Spawn(new Merchant())):List.of();}
}
class PhantomTownRetail {record Stall(Merchant m,List<Integer> lists){
 long unit(int i){return 90;} Item deal(Player p,int id,long pr,long n,long budget){p.cash-=pr;Item item=new Item(id);p.bag.put(id,item);return item;}
}}
class GeoEngine {static GeoEngine getInstance(){return new GeoEngine();}Location getValidLocation(Npc n,Location l){return l;}boolean canSeeTarget(Player p,Npc n){return true;}}
class PhantomHunterManager {static boolean payTrip(Player p,Location l){return true;}static void runTo(Player p,Location l){}}
class PhantomHunterOutfit {static Player victimOf(Monster m){return m.victim;}static long freeAdena(Player p){return p.cash;}}
class PhantomFares {static long price;static long ticket(Player p,Location l){return price;}}
class PhantomBanter {static boolean audience(Player p){return false;}}
class PhantomChat {static PhantomChat getInstance(){return new PhantomChat();}void hunterSay(Player p,String line,String kind){}}
class PhantomEvents {static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;}}
class PhantomOlympiad extends PhantomEvents {}
class PhantomConsta {static boolean due(String s,long n){return false;}}
class PhantomCompat {static int karma(Player p){return 0;}}
class AutoPlayTaskManager {static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void stopAutoPlay(Player p){}}
class AutoUseTaskManager {static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}static Set<Player> active=new HashSet<>();void startAutoUseTask(Player p){active.add(p);}void stopAutoUseTask(Player p){active.remove(p);}}
class FakePlayerBrain {static StringBuilder field(StringBuilder sb,String name,String text){return sb;}}
class ThreadPool {static void execute(Runnable r){r.run();}}
class Clan {Clan getWarehouse(){return this;}boolean validateCapacity(int n){return true;}}
class PhantomHunterClans {static boolean isHunterClan(Clan c){return true;}}
class PhantomClanPower {static boolean live;static boolean hasLiving(Clan c){return live;}}
class CastleManager {
 static boolean change;static Clan owner;static CastleManager getInstance(){return new CastleManager();}List<CastleManager> getCastles(){return List.of(this);}
 int getResidenceId(){return 1;}Clan getOwner(){return change?new Clan():owner;}long getTreasury(){return 1000000;}static long paid;void addToTreasuryNoTax(long n){paid-=n;}
}
class Seed {
 int getLevel(){return 30;}int getSeedId(){return 50;}int getCropId(){return 60;}int getSeedReferencePrice(){return 10;}
 int getCropReferencePrice(){return 20;}int getCropMaxPrice(){return 200;}int getSeedLimit(){return 10;}int getCropLimit(){return 30;}
 boolean isAlternative(){return false;}int getReward(int type){return 70;}int getCastleId(){return 1;}
}
record SeedProduction(int getId,long getAmount,long getPrice,long start){}
record CropProcure(int getId,long getAmount,int getReward,long start,long getPrice){}
class CastleManorManager {
 static CastleManorManager m=new CastleManorManager();static CastleManorManager getInstance(){return m;}int next;
 SeedProduction line=new SeedProduction(50,1,10,1); CropProcure crop=new CropProcure(60,1,1,1,20);
 Set<Integer> getSeedIds(){return Set.of(50);}Set<Integer> getCropIds(){return Set.of(60);}
 boolean approved;boolean isManorApproved(){return approved;}boolean isModifiablePeriod(){return !approved;}boolean isUnderMaintenance(){return false;}
 List<SeedProduction> getSeedProduction(int id,boolean future){return future && next==0?List.of():List.of(line);}
 List<CropProcure> getCropProcure(int id,boolean future){return future && next==0?List.of():List.of(crop);}
 SeedProduction getSeedProduct(int id,int item,boolean future){return line;}CropProcure getCropProcure(int id,int item,boolean future){return crop;}
 Seed getSeedByCrop(int... args){return new Seed();}Seed getSeed(int id){return new Seed();}Set<Seed> getSeedsForCastle(int id){return Set.of(new Seed());}
 void setNextSeedProduction(List<SeedProduction> l,int id){next++;}void setNextCropProcure(List<CropProcure> l,int id){next++;}long getManorCost(int id,boolean next){return 1900;}
}
class ItemData {static ItemData getInstance(){return new ItemData();}Item getTemplate(int id){return new Item(id);}}
class HuntSpot {int min=28,max=32,level=30;Location entry=new Location(0,0,0);}
class HuntSpotData {static int scans;static boolean big;static HuntSpotData getInstance(){return new HuntSpotData();}List<HuntSpot> getSpots(){scans++;return Collections.nCopies(big?1000:1,new HuntSpot());}}
class MapRegionData {static MapRegionData getInstance(){return new MapRegionData();}int getAreaCastle(Object o){return 1;}}
class Monster extends Npc {
 boolean dead,seeded;int owner;boolean isDead(){return dead;}boolean isRaid(){return false;}boolean isSeeded(){return seeded;}
 int getLevel(){return 30;}Player victim;boolean isInCombat(){return victim!=null&&!dead;}Monster getTemplate(){return this;}boolean canBeSown(){return true;}int getSeederId(){return owner;}
}
class ItemHandler {static int sow,reap;static ItemHandler getInstance(){return new ItemHandler();}ItemHandler getHandler(Item i){return this;}
 boolean onItemUse(Player p,Item item,boolean b){if(item.id==50){if(++sow==1)return false;assert !p.target.dead;p.target.seeded=true;p.target.owner=p.getObjectId();p.bag.remove(50);}
 else{if(++reap<3)return false;assert item.id==5125 && p.target.dead && p.target.seeded;p.bag.put(60,new Item(60));}return true;}}
class PhantomFishing {static final int THREAT_RANGE=900;static boolean caught(Monster m){return false;}
 // THREAT
}
class World {static Monster monster=new Monster(),enemy;static Player getPlayer(int id){return null;}
 static List<Monster> getVisibleObjectsInRange(Player p,Class<Monster> c,int r){return enemy==null?List.of(monster):List.of(monster,enemy);}}
class PhantomCompanionManager {static void fight(Player p,Monster m){assert m.seeded||m.victim==p;m.dead=true;}}
"""
