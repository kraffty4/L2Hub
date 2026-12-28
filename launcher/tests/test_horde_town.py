# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Жизненный цикл орды. Настоящий обработчик, подставные участники мира и запись состояния в память."""
import unittest
from tests.test_hunter_fishing import body, source, run_java


class Town(unittest.TestCase):
    def test_hold_and_release(self):
        src = body(source("Horde", "ct26_highfive"))
        src = src.replace("final class PhantomHorde", "final class PhantomHorde extends Config")
        src = src.replace("org.l2jmobius.gameserver.entity.actor.instance.", "").replace("org.l2jmobius.gameserver.managers.world.", "")
        start = src.index("private static void write(")
        end = src.index("private synchronized void save()", start)
        src = src[:start] + WRITE + src[end:]
        src = src.replace("private ", "")
        self.assertEqual(src.count('Path.of("log","L2HubHorde.properties")'), 1)
        src = src.replace('Path.of("log","L2HubHorde.properties")', 'Path.of(System.getProperty("java.io.tmpdir"),"l2hub-horde-"+ProcessHandle.current().pid()+".properties")')
        drive = source("Caravan")
        start = drive.index("PhantomEvents.Drive drive(Player player, long now)")
        end = drive.index("if (player.isDead())", drive.index("run.seenAt = now;", start))
        run_java(self, STUB.replace("/*drive*/", drive[start:end] + "return PhantomEvents.Drive.NONE;}") + src + body(source("HordeModel", "ct26_highfive")) + body(source("HordeTribes", "ct26_highfive")))


WRITE = """
static volatile Properties disk;
static volatile boolean slow;
static volatile CountDownLatch saving=new CountDownLatch(1);
static void write(Properties data) throws IOException {
 if(slow && data.containsKey("town")){saving.countDown();try{Thread.sleep(80);}catch(Exception ex){throw new IOException(ex);}}
 disk=data;
}
"""

STUB = """
import java.util.concurrent.*;
import java.util.function.*;
import java.io.*;
import java.nio.file.*;
class Check extends Config {
 static PhantomHorde make(boolean taken){
  var m=new PhantomHordeModel("dion",3,1,1,5);
  if(taken)m.taken=1;
  PhantomHorde.census();
  m.deploy(PhantomHorde.GROUPS.get(PhantomHorde.City.DION).getFirst());
  assert m.level==30 && m.tribe.equals("Orc");
  var game=new PhantomHorde(PhantomHordeModel.load(m.save()));
  PhantomHorde.install(game);game._wave=Long.MAX_VALUE;game.pulse(10000);return game;
 }
 static boolean hire(PhantomHorde g,Player b){int n=PhantomHordePay.taken;g.hire(b);return PhantomHordePay.taken>n;}
 static void sameCensus(){
  var initial=SpawnTable.sites;
  var city=PhantomHorde.City.DION;
  int x=city.x,y=city.y;
  var area=new Territory(new Location(x,y+14400,0));
  var fixed=new Location(x+14001,y,0);
  var first=new HashMap<>(PhantomHorde.GROUPS);
  // Первый раз оба вида внутри 14 тысяч, второй раз снаружи. Вторая перепись идёт в обратном порядке.
  for(int d:new int[]{13950,14050}){
   var rows=List.of(new Spawn(1,x+2000,y,null,null),new Spawn(1,x-2000,y,null,null),
     new Spawn(1,x,y+3000,null,null),new Spawn(2,x,y+d,area,null),new Spawn(3,x+d,y,null,fixed));
   SpawnTable.sites=d<14000?rows:rows.reversed();
   PhantomHorde.GROUPS.clear();
   PhantomHorde.census();
   if(d<14000)first.putAll(PhantomHorde.GROUPS);
   else assert first.equals(PhantomHorde.GROUPS) : "перепись зависит от случайных точек или порядка обхода";
  }
  var tribe=first.get(city).getFirst();
  assert tribe.kinds().size()==3 && tribe.kinds().getFirst().count()==3;
  assert tribe.sector()==4 && tribe.kinds().getFirst().x()==x-2000 : "ближайший лагерь при равных расстояниях";
  assert tribe.kinds().get(1).y()==y+14400 : "центр территории";
  assert tribe.kinds().get(2).x()==x+14001 : "исходная точка без случайного сдвига";
  SpawnTable.sites=initial;
  PhantomHorde.GROUPS.clear();
  PhantomHorde.ROADS.clear();
 }
 static void olderTowns() throws Exception {
    PhantomHorde.census();
    var dion=PhantomHorde.City.DION;
    var heine=PhantomHorde.City.HEINE;
    assert PhantomHorde.candidates("dion, heine, dummy").equals(List.of(dion)) : "нет местного племени";
    var orcs=PhantomHorde.GROUPS.get(dion);
    // Руна. Ось проходит по склону, обе линии справа упираются в стену.
    for(int x:new int[]{0,1000,2000}){
        var plan=new PhantomHordeModel("dion",3,30,1,5);
        plan.deploy(orcs.getFirst());
        var game=new PhantomHorde(plan);
        game._road[0]=new Location(x,0,0);
        game._road[1]=new Location(x,384,0);
        game._wave=Long.MAX_VALUE;
        game.pulse(10000);
        assert game._army.get(0).born==x;
        // Справа путь закрыт, слева от первого сбора обрыв и решётка. Второй свободен, третий обходим слева.
        int sign=x==0?0:x==1000?1:-1;
        assert game._army.get(1).born==x+sign*18 : "непроходимый первый шаг, сдвиг 18";
        assert game._army.get(2).born==x+sign*36 : "непроходимый первый шаг, сдвиг 36";
        game.finish(false,1);
    }
    String[][] rows={
        {"heine","GIRAN","heiness_peace","Innadril","11034"},
        {"aden","OREN","aden_town_peace","Aden","11031"},
        {"goddard","RUNE","godad_peace","Goddard","11032"},
        {"rune","GODDARD","rune_peace","Rune","11033"},
        {"schuttgart","GODDARD","schuttgart_peace","Schuttgart","11035"}
    };
    for (String[] entry:rows){
        var city=PhantomHorde.City.valueOf(entry[0].toUpperCase(Locale.ROOT));
        PhantomHorde.GROUPS.put(city,orcs);
        var road=PhantomHorde.ROADS.remove(city);
        assert road!=null && PhantomHorde.candidates(entry[0]+", dion").equals(List.of(dion)) : "нет дороги";
        PhantomHorde.ROADS.put(city,road);
        assert PhantomHorde.candidates("  "+city.name()+" ,?").equals(List.of(city));
        var plan=new PhantomHordeModel(entry[0],3,30,1,3);
        plan.deploy(orcs.getFirst());plan.taken=1;
        var game=new PhantomHorde(PhantomHordeModel.load(plan.save()));
        assert game._road.length==3 && game._road[0].getX()==9600;
        assert city.zone==Integer.parseInt(entry[4]) && city.shelter().name().equals(entry[1]);
        assert city.safe().getX()==city.shelter().x && city.safe().getY()==city.shelter().y;
        CastleManager.siege=entry[3];
        assert game.conflict(false) : "идёт осада замка " + entry[3];
        CastleManager.siege="";
        assert !game.conflict(false);
        ZoneManager.peace.name=entry[2]+"_1";
        PhantomHorde.install(game);
        assert game._occupied && !ZoneManager.peace.enabled && ZoneManager.other.enabled;
        assert PhantomHorde.news().contains(city.ru+" в руках орды. Осталось врагов ");
        assert PhantomHorde.news().endsWith("Убежище — "+city.shelter().ru);
        if (city==heine){
            PhantomHorde.beforeSiege("Heine",null);
            assert PhantomHorde._run==game;
            PhantomHorde.beforeSiege("Innadril",null);
            assert PhantomHorde._run==null && PhantomHorde._waiting==game;
            PhantomHorde._waiting=null;PhantomHorde._resume=0;
        } else {
            game.finish(false,1);
            assert World.last.equals(city.ru+" снова в безопасности. Орда отступила.");
        }
        assert ZoneManager.peace.enabled;
        PhantomHorde.GROUPS.put(city,List.of());
    }
    // Обычный тик. Младшие племена уже слабы, из старших только Аден располагает и войском, и дорогой.
    HORDE_TOWNS="heine, rune, ADEN";
    var aden=PhantomHorde.City.ADEN;
    var rune=PhantomHorde.City.RUNE;
    var high=new PhantomHordeTribes.Tribe("Guard",70,0,
        List.of(new PhantomHordeTribes.Site(1,"Guard","",70,100,24,0,0)));
    PhantomHorde.GROUPS.put(aden,List.of(high));
    PhantomHorde.GROUPS.put(rune,List.of(high));
    var removed=PhantomHorde.ROADS.remove(rune);
    for(int i=0;i<5;i++){var p=new Player(700+i);p.level=75;p.x=0;World.players.add(p);}
    World.players.getFirst().level=76;
    PhantomHorde._next=0;PhantomHorde._lastCheck=0;PhantomHorde.tick();
    assert PhantomHorde._run==null : "у ворот только четыре подходящих защитника";
    World.players.getFirst().level=75;
    PhantomNewYear.party=true;PhantomHorde._lastCheck=0;PhantomHorde.tick();
    assert PhantomHorde._run==null : "в новогоднюю ночь орда ждёт";PhantomNewYear.party=false;
    PhantomHorde._lastCheck=0;PhantomHorde.tick();
    var senior=PhantomHorde._run;
    assert senior!=null && senior._city==aden && senior._state.level==70;
    senior.finish(false,1);
    World.players.clear();HORDE_TOWNS="dion";
    PhantomHorde.GROUPS.put(aden,List.of());PhantomHorde.GROUPS.put(rune,List.of());
    PhantomHorde.ROADS.put(rune,removed);
    PhantomHorde._lastCheck=0;
    ZoneManager.peace.name="dion_town_peace";
    PhantomHorde._next=0;
}
 public static void main(String[] args) throws Exception {
  Player buyer=new Player(100);
  assert !PhantomHorde.command(buyer,".horde");
  HORDE_ENABLED=true;
  sameCensus();
  olderTowns();
  assert PhantomHordeModel.strength(2,5,6,24,60)==24;
  assert PhantomHordeModel.strength(26,5,6,24,60)==36;
  assert PhantomHordeModel.strength(1200,5,6,24,60)==60;
  var door=new ClanHallDoorman(); var hall=new ClanHallManager();var shop=new Merchant();
  var stall=new Player(101);stall.store=true;
  World.objects.addAll(List.of(door,hall,shop,stall));
  var hidden=new Player(200);hidden.level=1;World.passers.add(hidden);
  var march=make(false);
  assert hidden.said==0 && stall.x!=10000 && shop.castleAt==10000;
  assert door.x==10000 && hall.x==10000 && !march._occupied;
  assert PhantomHorde.command(buyer,".horde start") && PhantomHorde._request==null;
  HORDE_ENABLED=false;PhantomHorde.tick();
  assert PhantomHorde._run==null && stall.x==10000 && shop.x==10000;
  HORDE_ENABLED=true;var game=make(true);
  assert PhantomHorde.news().contains("Orc") && game._state.tribe.equals("Orc");
  assert !ZoneManager.peace.enabled && door.x==10000 && hall.x==10000;
  var late=new Folk();var lateStall=new Player(102);lateStall.store=true;
  late.z=-480;
  late.setRandomWalking(false);
  World.objects.addAll(List.of(late,lateStall));
  // Лавка появилась после обхода. Один удар успел бы закрыть её до эвакуации.
  var raider=game._army.get(0);
  int hits=raider.threats;
  raider.addDamageHate(lateStall,0,0);
  assert raider.threats==hits : "лавка попала под агрессию до вывоза";
  raider.addDamageHate(buyer,0,0);
  raider.addDamageHate(lateStall,1,1);
  assert raider.threats==hits+2;
  game.pulse(26000);
  assert late.x!=10000 && lateStall.x!=10000 && door.x==10000 && hall.x==10000;
  raider.addDamageHate(lateStall,0,0);
  assert raider.threats==hits+3;
  assert !shop.isRandomWalkingEnabled() && !late.isRandomWalkingEnabled() && late.isImmobilized();
  // Житель и лавка снова оказались в занятом городе. Первый адрес нужен до освобождения.
  late.x=10100;lateStall.x=10200;
  game.pulse(42000);
  assert late.x<0 && lateStall.x<0 : "повторная эвакуация";
  assert game._folk.get(late).place().getX()==10000 && game._stalls.get(102).getX()==10000;
  assert game._army.stream().allMatch(u->u.point==4 && u.x>9000);
  assert game._army.get(2).hp==800 && game._army.get(1).hp==300;
  assert PhantomHorde.closed(buyer,10000,0,0) && !PhantomHorde.closed(buyer,1,0,0);
  var out=new Location(20,30,40);buyer.dead=true;
  assert PhantomHorde.respawn(buyer,out)==out;
  assert PhantomHorde.respawn(buyer,new Location(10000,0,0)).getX()==-12672;
  buyer.dead=false;
  buyer.registered=true;World.players.add(buyer);
  assert game.conflict(true) && !game.conflict(false);
  PhantomHorde.tick();assert PhantomHorde._run==game;
  var cart=new PhantomCaravan();cart._run.driver=buyer;cart.drive(buyer,500000);
  assert cart._run.seenAt==500000;
  World.players.clear();buyer.registered=false;
  for(int i=1;i<=6;i++)World.players.add(new Player(i));
  for(int i=0;i<5;i++)assert hire(game,buyer);
  assert !hire(game,buyer);game.fight();assert World.fights>0;
  for(Player p:game._paid)p.dead=true;
  assert hire(game,buyer) && PhantomHordePay.earned==5 && game._paid.size()==1 && game._guards.size()==1;
  game._army.get(0).x=-30000;game.pulse(20000);assert game._army.get(0).x>9000;
  game._army.get(0).doDie(hidden);assert game._names.isEmpty();
  HORDE_ENABLED=false;PhantomHorde.tick();
  assert ZoneManager.peace.enabled && stall.x==10000 && shop.x==10000;
  assert late.x==10000 && lateStall.x==10000;
  assert late.getZ()==-480 : "после возврата NPC оказался на другом этаже";
  assert shop.isRandomWalkingEnabled() && !late.isRandomWalkingEnabled() && !late.isImmobilized();
  assert door.x==10000 && hall.x==10000 && door.checked>0;
  assert PhantomHorde._run==null && PhantomMarketTowns.closed.isEmpty();
  assert buyer.message.contains("Дозор") && PhantomHordePay.back==1 && PhantomHordePay.earned==5; // выключили посреди похода — плата живого защитника вернулась
  HORDE_ENABLED=true;
  var interrupted=make(true);interrupted._round=7;
  interrupted._army.getFirst().doDie(buyer);
  interrupted._names.add("Guard");assert hire(interrupted,buyer);HORDE_PRICE=77;
  PhantomHorde.command(buyer,".horde start");assert buyer.message.contains("Orc");
  stall.x=-95000;
  PhantomHorde.beforeSiege(null,new ZoneType(){boolean isInsideZone(int x,int y,int z){return x>13000;}});
  assert PhantomHorde._run==interrupted;
  PhantomHorde.beforeSiege(null,new ZoneType(){boolean isInsideZone(int x,int y,int z){return x>2000 && x<3000;}});
  assert PhantomHorde._run==null && ZoneManager.peace.enabled && stall.x==-95000;
  var watcher=new Player(777);World.players.add(watcher);
  PhantomHorde._resume=0;PhantomHorde.tick();
  var back=PhantomHorde._run;
  assert PhantomHorde.disk.getProperty("names").contains("Guard");
  assert PhantomHordePay.back==2 && PhantomHordePay.taken==7;
  back._round=65;var low=new Player(655);low.level=14;assert !back.free(low);
  low.level=15;assert back.free(low);back._round=7;
  assert back._round==7 && back._left==2 && watcher.screen>0 && !back._occupied;
  back.pulse(back._state.march-1);assert ZoneManager.peace.enabled;
  back.pulse(back._state.march);assert back._occupied && back._army.size()==2;
  var kid=new Player(901);kid.level=19;assert back.free(kid);
  back.finish(false,1);
  World.players.clear();
  HORDE_TOWNS="invalid";PhantomHorde.command(buyer,".horde start");PhantomHorde.tick();
  assert buyer.message.contains("племён");HORDE_TOWNS="dion";
  for(int i=1;i<=5;i++)World.players.add(new Player(i));
  PhantomHorde.command(buyer,".horde start");PhantomHorde.tick();
  assert PhantomHorde._run==null && buyer.message.contains("защитников");
  PhantomFares.on=true;PhantomCaravan.busy=true;PhantomHorde.command(buyer,".horde start");PhantomHorde.tick();
  assert PhantomHorde._run==null && buyer.message.contains("Дорога");
  PhantomCaravan.busy=false;PhantomHorde.command(buyer,".horde start");PhantomHorde.tick();
  var next=PhantomHorde._run;assert next!=null && next.enlist();
  assert PhantomFares.tickets==1 && next._guards.iterator().next().x==0;
  next.finish(false,1);PhantomFares.on=false;
  var last=make(true);
  last._army.get(0).doDie(buyer);last._army.get(1).doDie(buyer);
  PhantomHorde.slow=true;var t=new Thread(()->last._army.get(2).doDie(buyer));t.start();
  assert PhantomHorde.saving.await(2,TimeUnit.SECONDS);PhantomHorde.tick();t.join();
  assert PhantomHorde.disk.containsKey("next") && !PhantomHorde.disk.containsKey("town");
  assert PhantomHorde._run==null && ZoneManager.peace.enabled;
  // Рестарт посреди оккупации: лавка помнит свой город. Плату после рестарта возвращает касса (test_horde_pay).
  PhantomHorde.slow=false;stall.x=10000;var before=make(true);
  // Касса плату не приняла: защитник не остаётся в дозоре даром.
  PhantomHordePay.refuse=true;int had=before._guards.size();before.hire(buyer);assert before._guards.size()==had && before._paid.isEmpty() && buyer.message.contains("деньги у тебя");PhantomHordePay.refuse=false;
  assert stall.x!=10000 && hire(before,buyer);before.pulse(60000);
  assert PhantomHorde.disk.getProperty("stalls").contains("101 10000 0 0");
  PhantomHorde.FILE.toFile().deleteOnExit();
  for(int i=0;i<2;i++){
   try(var file=new FileOutputStream(PhantomHorde.FILE.toFile())){PhantomHorde.disk.store(file,"");}
   // В properties переезд записан, а в characters до обрыва ещё лежат координаты города.
   if(i==0)stall.x=10000;
   PhantomHorde._run=null;PhantomHorde._waiting=null;PhantomHorde.start();
   assert stall.x<0 : "лавка осталась в захваченном городе после обрыва";
   assert PhantomHorde._run._stalls.get(101).getX()==10000;
   assert PhantomHorde.disk.getProperty("stalls").contains("101 10000 0 0");
  }
  HORDE_ENABLED=false;PhantomHorde.tick();assert stall.x==10000;
  // Дорога пропала при обновлении. Колонна не встанет на пустой путь, лавка всё равно вернётся.
  HORDE_ENABLED=true;
  var old=make(true);old.save();
  var rescued=PhantomHorde.disk;
  int refugee=stall.x;
  assert refugee<0 && rescued.getProperty("stalls").contains("101 10000 0 0");
  old.finish(false,1);
  rescued.setProperty("next",Long.toString(Long.MAX_VALUE));
  var dion=PhantomHorde.City.DION;
  var path=PhantomHorde.ROADS.remove(dion);
  for(int i=0;i<2;i++){
    var savedGroups=PhantomHorde.GROUPS.get(dion);
    if(i>0){
      // Старая запись без состава и племя исчезло. Путь снова есть.
      rescued.remove("forms");PhantomHorde.ROADS.put(dion,path);PhantomHorde.GROUPS.put(dion,List.of());
    }
    try(var store=new FileOutputStream(PhantomHorde.FILE.toFile())){rescued.store(store,"");}
    stall.x=refugee;
    PhantomHorde.start();
    assert PhantomHorde._run==null && PhantomHorde._homeward!=null;
    PhantomHorde.tick();
    assert stall.x==10000 && PhantomHorde._homeward==null && !PhantomHorde.disk.containsKey("town");
    PhantomHorde.GROUPS.put(dion,savedGroups);
  }
  // Места убежища: крыша и двор без прохода не годятся.
  HORDE_ENABLED=true;var square=make(false);
  assert square._places.size()==13*15-2 && square._places.stream().noneMatch(l->l.getZ()>100);
  // Вожак позвал подмогу: она уходит на следующем тике.
  HORDE_ENABLED=false;PhantomHorde.tick();HORDE_ENABLED=true;var led=make(true);led._army.get(0).helpers=2;led.pulse(70000);
  assert led._army.get(0).helpers==0;led._army.get(1).helpers=1;led._army.get(1).doDie(buyer);assert led._army.get(1).helpers==0;
 }
}
class Config {
 static boolean HORDE_ENABLED,HORDE_MILITIA;static String HORDE_TOWNS="dion";
 static int HORDE_SIZE=5,HORDE_DAYS=0,HORDE_GAP=5,HORDE_PER_WAVE=6,HORDE_MIN=24,HORDE_COUNT=60,HORDE_WARNING=60,HORDE_POINTS=5,
 HORDE_PRICE=1,HORDE_INTERVAL=120,HORDE_BOSS_HP=8,HORDE_BOSS_ATTACK=2,HORDE_SIEGE_HP=3,HORDE_REST=180,HORDE_GROWTH=2,HORDE_GUARD_LIMIT=24,HORDE_WAVE=90,HORDE_LEASH=2400;
}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void stopAutoPlay(Player p){p.auto=false;}}class AutoUseTaskManager{static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}void startAutoUseTask(Player p){}}
class ThreadPool{static void execute(Runnable r){r.run();}static void schedule(Runnable r,int t){}static void scheduleAtFixedRate(Runnable r,int a,int b){}}
record Location(int getX,int getY,int getZ){Location(WorldObject p){this(p.x,0,p.getZ());}}
class WorldObject{
 int id,x=10000;boolean spawned=true;
 int getInstanceId(){return 0;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}int getObjectId(){return id;}
 boolean isSpawned(){return spawned;}double calculateDistance2D(Location l){return Math.abs(x-l.getX());}
 double calculateDistance3D(WorldObject o){return Math.abs(x-o.x);}double calculateDistance3D(Location l){return calculateDistance2D(l);}
}
class Creature extends WorldObject{
 boolean dead;int checked,level=30;
 void teleToLocation(Location l,boolean b){x=l.getX();}void teleToLocation(int a,int b,int c,boolean f){x=a;}
 boolean isDead(){return dead;}boolean isTeleporting(){return false;}boolean isPlayer(){return this instanceof Player;}
 Player asPlayer(){return isPlayer()?(Player)this:null;}int getLevel(){return level;}void revalidateZone(boolean b){checked++;}
 void stopMove(Object o){}boolean isInCombat(){return false;}boolean isMoving(){return false;}
 boolean isInsideZone(ZoneId z){return false;} Creature getAI(){return this;}void setIntentionMoveTo(Location l){x=l.getX();}
}
class Player extends Creature{boolean auto;boolean isAutoPlaying(){return auto;}
 boolean store,registered;int said,screen;String message="";
 boolean isRegisteredOnEvent(){return registered;}void setRunning(){}
 Player(int i){id=i;}String getName(){return "p"+id;}boolean isInStoreMode(){return store;}boolean isOnline(){return true;}
 boolean isGM(){return true;}void setLocationInvisible(Location l){}void sendMessage(String m){message=m;}void sendPacket(Object o){screen++;}
 void broadcastPacket(Object o){said++;}int getClanId(){return 0;}int getKarma(){return 0;}Object getClient(){return this;}
 long getAdena(){return 1000;}
""" + "".join("boolean is"+s+"(){return false;}\n" for s in
    "InParty OnEvent InSiege InOlympiadMode ProcessingTransaction CastingNow Invisible".split()) + """
}
class Npc extends Creature{
 int hp=100,castleAt;
 Npc(int form){}void setTitle(String s){}void setRandomWalking(boolean b){}void setInvul(boolean b){}
 int born;void spawnMe(int a,int b,int c){born=x=a;}void deleteMe(){spawned=false;}void setTarget(Object o){}
}
class Folk extends Npc{
 boolean fixed,walks=true;
 Folk(){super(1);}boolean isImmobilized(){return fixed;}boolean isRandomWalkingEnabled(){return walks;}
 void setImmobilized(boolean b){fixed=b;}void getCastle(){castleAt=x;}
 void setRandomWalking(boolean b){walks=b;}
 // Npc.onSpawn при телепорте снова читает флаг из шаблона.
 int z;
 int getZ(){return z;}
 // В Адене обычный телепорт может выбрать соседний этаж геодаты.
 void teleToLocation(Location l,boolean b){super.teleToLocation(l,b);walks=true;z=l.getZ()+472;}
 void stopMove(Location l){if(l!=null){x=l.getX();z=l.getZ();}}
}
class Merchant extends Folk{}class ClanHallManager extends Merchant{} class ClanHallDoorman extends Folk{}
class GeoEngine{
 static GeoEngine getInstance(){return new GeoEngine();}
 int getHeight(int x,int y,int z){return x==-36 || (x==-12672 && y==122776-336) ? 300 : 0;}
 boolean canMoveToTarget(int a,int b,int c,int x,int y,int z,int i){if(x==-18)return false;
   if(y==384 && (a==18 || a==36 || a==2018 || a==2036))return false;
   return !(x==-12672 && y==122776+336);}
 Location getValidLocation(int a,int b,int c,int x,int y,int z,int i){return new Location(x,y,z);}
}
class Monster extends Npc{
 int helpers;boolean hasMinions(){return helpers>0;}Monster getMinionList(){return this;}List<Integer> getSpawnedMinions(){return Collections.nCopies(helpers,1);}void onMasterDie(boolean b){helpers=0;}
 Monster(NpcData data){super(1);}boolean isFlying(){return false;}boolean isRaid(){return false;}boolean isRaidMinion(){return false;}Monster getLeader(){return null;}void enableMinions(boolean b){}void setMustRewardExpSp(boolean b){}
 void addStatFunc(FuncMul f){if(f.stat()==Stat.MAX_HP)hp*=f.factor();}
 int getMaxHp(){return hp;}int getMaxMp(){return 20;}void setCurrentHpMp(int h,int m){}void setCanReturnToSpawnPoint(boolean b){}
 boolean isAggressive(){return false;}protected void calculateRewards(Creature c){}boolean doDie(Creature c){dead=true;return true;}
 int threats;
 void reduceCurrentHp(double n,Npc m,Object o){}void clearAggroList(){}void setRunning(){}void addDamageHate(Creature p,long a,long b){threats++;}
}
enum Stat{MAX_HP,POWER_ATTACK,MAGIC_ATTACK} record FuncMul(Stat stat,int priority,Object source,int factor,Object cond){}
enum ChatType{GENERAL,SHOUT}enum ItemProcessType{FEE,REFUND}
class PhantomEscrow{static boolean ready(){return true;}static void warn(String s,Exception e){throw new AssertionError(e);}}
class PhantomHordePay{static boolean refuse;static int taken,earned,back;static void start(){}static void tick(long now){}
 static boolean take(Player b,Player g,long fee) throws java.sql.SQLException{if(refuse)return false;taken++;return true;}static void end(int id,boolean ok){if(ok)earned++;else back++;}}
enum ZoneId{PEACE}
class CreatureSay{CreatureSay(Object... args){}}class ExShowScreenMessage{ExShowScreenMessage(String s,int t){}}
class SpawnTable{
 static SpawnTable getInstance(){return new SpawnTable();}
 static List<Spawn> sites=List.of(new Spawn(1),new Spawn(2),new Spawn(3),new Spawn(4),new Spawn(5));
 Map<Integer,List<Spawn>> getSpawnTable(){return Map.of(1,sites);}
}
record Territory(Location getCenterPoint){}
record Spawn(int getId,int getX,int getY,Territory getSpawnTerritory,Location getSpawnLocation){
 Spawn(int id){this(id,15500,142000,null,null);}
 Npc getLastSpawn(){return new Monster(new NpcData(getId));}NpcData getTemplate(){return new NpcData(getId);}
 int getAmount(){return 1;}
}
class NpcData{
 int id;NpcData(){}NpcData(int i){id=i;} int getGenericClanId(){return 0;} String getType(){return "Monster";}
 boolean isQuestMonster(){return id==4;}boolean isUndying(){return false;}String getName(){return id==5?"Treasure Chest":"Orc "+id;}
 Set<Integer> getClans(){return null;} double getExp(){return 1;}double getBaseHpMax(){return 100;}
 static NpcData getInstance(){return new NpcData();}NpcData getTemplate(int i){return this;}int getLevel(){return 30;}}
class ZoneType{
 boolean enabled=true;String name="dion_town_peace";String getName(){return name;}boolean isEnabled(){return enabled;}void setEnabled(boolean b){enabled=b;}
 boolean isInsideZone(int x,int y,int z){return x>9000;}List<Creature> getCharactersInside(){return List.of();}void removeCharacter(Creature c){}
}
class PeaceZone extends ZoneType{}
class ZoneManager{static PeaceZone peace=new PeaceZone(),other=new PeaceZone();static {other.name="unrelated";}static ZoneManager getInstance(){return new ZoneManager();}
 ZoneType getZoneById(int id){return new ZoneType();}List<PeaceZone> getAllZones(Class<?> c){return List.of(peace,other);}}
class CastleManager{static CastleManager getInstance(){return new CastleManager();}static String siege="";CastleManager getCastle(String s){return siege.equals(s)?this:null;}
 CastleManager getSiege(){return this;}boolean isInProgress(){return true;}}
class FortManager extends CastleManager{static FortManager getInstance(){return new FortManager();}List<FortManager> getForts(){return List.of();}
 ZoneType getZone(){return null;}}
class World{
 static int fights;static List<WorldObject> objects=new ArrayList<>();static List<Player> players=new ArrayList<>(),passers=new ArrayList<>();
 static List<Player> getPlayers(){return players;}static List<WorldObject> getVisibleObjects(){return objects;}
 static List<Player> getVisibleObjectsInRange(Monster m,Class<?> c,int r){return passers;}
 static Player getPlayer(String n){return players.stream().filter(p->p.getName().equals(n)).findFirst().orElse(null);}
 static Player getPlayer(int id){for(var o:objects)if((o instanceof Player p)&&(p.id==id))return p;return getPlayer("p"+id);}static String last;static void broadcastToAllOnlinePlayers(String s){last=s;}
}
class PhantomNewYear{static boolean party;static boolean night(long now){return party;}}
class PhantomCaravanModel{record Road(String from,String to,int[][] points){}}
class PhantomCaravan{
 static class Crew{boolean fallen;}
 static class Run{Player driver;long seenAt;Map<Integer,Crew> crew=new HashMap<>();}
 Run _run=new Run();Set<Integer> _released=new HashSet<>();
 /*drive*/
 static Predicate<Player> defending;static Predicate<PhantomCaravanModel.Road> blocked;static Function<Player,PhantomEvents.Drive> defence;
 static boolean busy;static boolean onRoad(Predicate<PhantomCaravanModel.Road> p){return busy;}
static PhantomCaravanModel.Road path(String from,String to){
    return new PhantomCaravanModel.Road(from,to,new int[][]{{0,0,0},{5000,0,0},{9600,0,0},{9800,0,0},{10000,0,0}});
}
static List<PhantomCaravanModel.Road> roads(File f){
    if(f.getName().equals("L2HubCaravanRoads.xml"))return List.of(path("Gludio Castle Town","Dion Castle Town"));
    assert f.getName().equals("L2HubHordeRoads.xml");
    return List.of(
    path("Giran Castle Town", "Heine Town"),
    path("Oren Castle Town", "Aden Castle Town"),
    path("Rune Town", "Goddard Town"),
    path("Goddard Town", "Rune Town"),
    path("Goddard Town", "Town of Schuttgart"));
}
}
class PhantomHunterManager{
 static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
 static class View{Player player;View(Player p){player=p;}}
 List<View> views(){return World.players.stream().map(View::new).toList();}
 boolean isHunter(Player p){return true;}boolean isHunting(Player p){return true;}PhantomMood mood(Player p){return null;}
}
class PhantomEvents{enum Drive{NONE,FIGHTS,DONE}static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;}}
class PhantomMarketTowns{static String closed;static Location refuge;}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return false;}}
class PhantomSpeech{static boolean en(){return false;}}class X10World{static boolean inPveEvent(Player p){return false;}}
class PhantomBiography{static boolean hidden(String s){return s.equals("p200");}record Row(String text){}static List<Row> story(Player p){return List.of();}}
class PhantomHerald{static void note(Object...o){}}
class PhantomLegendModel{enum Role{WINNER}enum Kind{SIEGE}record Folk(int id,String n,Role r){}}
class PhantomLegends{static PhantomLegends getInstance(){return new PhantomLegends();}void add(Object... o){}}
class PhantomRaid{static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;}}
class PhantomFarLife{static PhantomFarLife getInstance(){return new PhantomFarLife();}boolean isFar(Player p){return false;}}
class PhantomRelations{static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player p,Player q){return false;}}
class PhantomFares{static boolean on;static int tickets;static boolean enabled(){return on;}static boolean affords(Player p,Location l){return on;}static boolean pay(Player p,Location l){tickets++;return on;}}
enum PhantomMood{TIRED,RESTLESS}
class PhantomCompanionManager{static void fight(Player p,Monster m){World.fights++;}}
"""
