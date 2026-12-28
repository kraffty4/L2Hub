# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Олимпиада. Покупка стрел до записи и обход колонн на Heros's Vestiges Arena."""
import unittest

try:
    from .test_hunter_market_chat import method, run_java, source
    from .test_olympiad_season import body
except ImportError:
    from test_hunter_market_chat import method, run_java, source
    from test_olympiad_season import body


class OlympiadWalkTest(unittest.TestCase):
    def test_turn_before_attacking_through_an_obstacle(self):
        decision = method("Olympiad", "private PhantomEvents.Drive driveLocked(")
        tail = decision[decision.index("final int distance ="):]
        run_java(self, "import java.util.concurrent.ConcurrentHashMap;\n" + TEST
                 + tail + "\n}\n" + body(source("OlympiadWalk")))

    def test_ammo_before_registering(self):
        outfit = source("HunterOutfit")
        start = outfit.index("private static final int[] ARROWS =")
        tables = outfit[start:outfit.index("\n\t};", outfit.index("private static final int[] BOLTS =")) + 4]
        run_java(self, AMMO + method("Olympiad", "private static boolean ready(")
                 + "\n}\nclass PhantomHunterOutfit {\n" + tables
                 + method("HunterOutfit", "private static int weaponGrade(")
                 + method("HunterOutfit", "static int ammoId(")
                 + method("HunterOutfit", "static long count(")
                 + method("HunterOutfit", "static boolean outOfAmmo(") + "\n}\n")


AMMO = """
class PhantomHuntersConfig { static boolean HUNTER_COMBAT_FIXES = true; }
class PhantomCompat {
    static boolean olympiadRegistered(Player p){return p.enrolled;}
    static boolean isCrossbow(WeaponType type){return type==WeaponType.CROSSBOW;}
}
class PhantomEvents {
    static PhantomEvents getInstance(){return new PhantomEvents();}
    boolean isBusy(Player p){return false;}
}
class PhantomRaid {
    static PhantomRaid getInstance(){return new PhantomRaid();}
    Object raidOf(Player p){return null;}
}
class PhantomSiege {static boolean soon(Object clan,long now){return false;}}
class PhantomHeroClaim {static boolean wantsTown(Player p,Object t,long now){return false;}}
class PhantomData {
    static PhantomData getInstance(){return new PhantomData();}
    Object getTemplate(String name){return null;}
}
enum WeaponType { BOW, CROSSBOW, SWORD }
record Item(WeaponType type,long count) {
    boolean isWeapon(){return type!=null;}
    long getCount(){return count;}
    Item getTemplate(){return this;}
    WeaponType getItemType(){return type;}
    Item getCrystalType(){return this;}
    int getLevel(){return 5;}
}
class Inventory {
    static final int PAPERDOLL_RHAND=7;
    Item hand;
    final Map<Integer, Item> bag=new HashMap<>();
    Item getPaperdollItem(int slot){return slot==PAPERDOLL_RHAND?hand:null;}
    Item getItemByItemId(int id){return bag.get(id);}
}
class Player {
    boolean enrolled;
    final Inventory inv=new Inventory();
    Inventory getInventory(){return inv;}
    Item getActiveWeaponInstance(){return inv.hand;}
    boolean isNoble(){return true;}
    boolean isInOlympiadMode(){return false;}
    Object getClan(){return null;}
    Player getPlayerClass(){return this;}
    int level(){return 3;}
    String getName(){return "hunter";}
}
class Check {
    public static void main(String[] args){
        Player p=new Player();
        p.inv.hand=new Item(WeaponType.BOW,1);
        if(ready(p,1)) throw new AssertionError("на стадион без стрел");
        if(!p.inv.bag.isEmpty()) throw new AssertionError("проверка выдала стрелы");
        p.inv.bag.put(1344,new Item(null,100));
        if(ready(p,2)) throw new AssertionError("стрелы не того грейда");
        p.inv.bag.put(1345,new Item(null,1));
        if(!ready(p,3)) throw new AssertionError("не пустили после покупки");
        if(p.inv.bag.get(1345).getCount()!=1) throw new AssertionError("проверка потратила стрелу");
        p.inv.hand=new Item(WeaponType.CROSSBOW,1);
        if(ready(p,4)) throw new AssertionError("арбалет без болтов");
        p.inv.bag.put(9637,new Item(null,10));
        if(!ready(p,5)) throw new AssertionError("болты есть");
        p.enrolled=true;
        if(ready(p,6)) throw new AssertionError("повторная запись");
        p.enrolled=false;
        p.inv.bag.clear();
        p.inv.hand=new Item(WeaponType.SWORD,1);
        if(!ready(p,7)) throw new AssertionError("мечу нужны стрелы");
        p.inv.hand=null;
        if(ready(p,8)) throw new AssertionError("без оружия");
        p.inv.hand=new Item(WeaponType.BOW,1);
        if(ready(p,9)) throw new AssertionError("стрелы кончились");
        PhantomHuntersConfig.HUNTER_COMBAT_FIXES=false;
        if(!ready(p,10)) throw new AssertionError("изменилось поведение при выключенном ключе");
    }
"""


TEST = """
class Check {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Arena arena = new Arena();
        Player one = new Player(7, -88663, -239271);
        Player two = new Player(8, -87941, -239425);
        one.moving = true; // Флаг остался, но боец всё время в той же клетке.
        for (int i=0; i<4; i++) arena.drive(one,two,false,1000+i*2000);
        check(ThreadPool.jobs.isEmpty() && one.steps==0, "ключ выключен");
        arena.drive(one,two,true,10000);
        arena.drive(one,two,true,12000);
        check(ThreadPool.jobs.isEmpty(), "не мешать первому сближению");
        arena.drive(one,two,true,14000);
        check(ThreadPool.jobs.size()==1 && one.steps==0, "нет поиска обхода вне тика");
        ThreadPool.run();
        check(one.steps==0, "фоновый поиск сам двигает игрока");
        arena.drive(one,two,true,15000);
        check(one.steps==1 && one.goal==PhantomPath.turn && one.ran, "снова упёрся в стену");
        int attacks = PhantomCompanionManager.attacks;
        arena.drive(one,two,true,15500);
        check(PhantomCompanionManager.attacks==attacks && one.steps==1, "атака сбила обход");
        GeoEngine.visible=true;
        arena.drive(one,two,true,16000);
        check(PhantomCompanionManager.attacks==attacks+1, "не вернулся к бою при видимости");
        GeoEngine.visible=false;
        // Пока ищут, меняется матч с тем же соперником.
        arena.drive(one,two,true,20000);
        arena.drive(one,two,true,24000);
        one.game++;two.game++;
        ThreadPool.run();
        arena.drive(one,two,true,24500);
        check(one.steps==1, "прошлый матч");
        arena.drive(one,two,true,28000);
        ThreadPool.run();
        GeoEngine.open=false;
        arena.drive(one,two,true,28500);
        check(one.steps==1, "закрытый проход");
        one.disabled=true;GeoEngine.open=true;
        arena.drive(one,two,true,30000);
        one.disabled=false;
        arena.drive(one,two,true,35000);
        check(one.steps==1 && ThreadPool.jobs.isEmpty(), "обездвиживание");
        for (int i=1;i<=6;i++) {
            one.y+=64;arena.drive(one,two,true,35000+i*1300);
        }
        check(ThreadPool.jobs.isEmpty(), "боец движется");
        // Соперник ушёл прежде, чем завершился расчёт.
        arena.drive(one,two,true,47000);
        ThreadPool.run();
        two.x-=300;
        arena.drive(one,two,true,48000);
        check(one.steps==1, "старая цель");
        // Отказ поиска не повторяется на каждом тике.
        PhantomPath.found=false;
        arena.drive(one,two,true,52000);
        ThreadPool.run();
        for (int i=1;i<=5;i++) arena.drive(one,two,true,52000+i*900);
        check(one.steps==1 && ThreadPool.jobs.isEmpty(), "нет пути");

        // Во втором запуске из этой точки противника видно, но пройти к нему может только один из двоих.
        PhantomPath.found=true;GeoEngine.visible=true;GeoEngine.blockedX=-87949;
        Player spear=new Player(17,-88504,-239272),other=new Player(18,-87949,-239416);
        PhantomPath.turn=new Location(-88504,-239176,-8448);
        arena.drive(other,spear,true,60000);
        arena.drive(other,spear,true,64000);
        check(ThreadPool.jobs.isEmpty(), "свободная дорога назад");
        spear.ranged=true;
        arena.drive(spear,other,true,65000);
        arena.drive(spear,other,true,69000);
        check(ThreadPool.jobs.isEmpty(), "не мешать стрелку");
        spear.ranged=false;spear.reach=600;
        arena.drive(spear,other,true,70000);
        arena.drive(spear,other,true,74000);
        check(ThreadPool.jobs.isEmpty(), "цель в пределах удара");
        spear.reach=80;
        arena.drive(spear,other,true,75000);
        arena.drive(spear,other,true,79000);
        check(ThreadPool.jobs.size()==1, "видит цель, но нет прохода для ближнего боя");
        ThreadPool.run();
        arena.drive(spear,other,true,80000);
        check(spear.steps==1 && spear.goal==PhantomPath.turn, "не свернул от края колонны");
        GeoEngine.blockedX=0;
        attacks=PhantomCompanionManager.attacks;
        arena.drive(spear,other,true,80500);
        check(PhantomCompanionManager.attacks==attacks+1, "проход открылся");
    }
}
record Location(int x, int y, int z) {
    int getX(){return x;} int getY(){return y;} int getZ(){return z;}
}
class Player {
    int id, x, y, steps, game=17;
    boolean moving, ran, disabled, ranged;
    int reach=80;
    int getPhysicalAttackRange(){return reach;}
    Location goal;
    Player(int i,int x,int y){id=i;this.x=x;this.y=y;}
    int getX(){return x;} int getY(){return y;} int getZ(){return -8448;}
    int getObjectId(){return id;} int getInstanceId(){return 300047;}
    int getOlympiadGameId(){return game;}
    boolean isMovementDisabled(){return disabled;}
    boolean isAlikeDead(){return false;} boolean isAttackingNow(){return false;}
    boolean isMoving(){return moving;}
    void setRunning(){ran=true;} Player getAI(){return this;}
    void setIntentionMoveTo(Location next){steps++;goal=next;moving=true;}
    double calculateDistance2D(Location p){return Math.hypot(x-p.x(),y-p.y());}
    double calculateDistance3D(Location p){return calculateDistance2D(p);}
    double calculateDistance2D(Player p){return Math.hypot(x-p.x,y-p.y);}
    String getName(){return "test";} int getCurrentHp(){return 10;} int getMaxHp(){return 10;}
}
class ThreadPool {
    static ArrayDeque<Runnable> jobs=new ArrayDeque<>();
    static void execute(Runnable r){jobs.add(r);}
    static void run(){jobs.remove().run();}
}
class PhantomPath {
    static boolean found=true;
    static Location turn = new Location(-88663,-239175,-8448);
    static List<Location> find(int x,int y,int z,int tx,int ty,int tz,int reach,int instance,int max) {
        Check.check(instance==300047 && max>0 && max<30000, "ключ арены и предел");
        return found ? List.of(turn,new Location(tx,ty,tz)) : null;
    }
}
class GeoEngine {
    static boolean visible,open=true;
    static int blockedX;
    static final GeoEngine INSTANCE=new GeoEngine();
    static GeoEngine getInstance(){return INSTANCE;}
    boolean canSeeTarget(Player p,Player target){return visible;}
}
class PhantomCompat {
    static boolean canMoveToTarget(GeoEngine g,int x,int y,int z,int tx,int ty,int tz,int instance){
        return instance==300047 && GeoEngine.open && tx!=GeoEngine.blockedX;
    }
}
class PhantomEvents { enum Drive { FIGHTS } }
class PhantomTactics {
    static boolean ranged(Player p){return p.ranged;}
    static boolean kiteFrom(Player p,Player target,long t){return false;} }
class PhantomCompanionManager {
    static int attacks;
    static boolean inReach(Player p,Player other,int range){return p.calculateDistance2D(other)<=range;}
    static void fight(Player p,Player target){attacks++;}
}
class Arena {
    static final int ENGAGE_RANGE=1200;
    final PhantomOlympiadWalk _walk=new PhantomOlympiadWalk();
    void note(Player player,String s,long t){}
    PhantomEvents.Drive drive(Player player,Player opponent,boolean fixes,long now) {
"""
