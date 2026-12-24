"""Гости новогодней ночи: настоящий PhantomNewYear на заглушках мира. Кого зовут, кого отпускают, что важнее праздника. Сценарии — по независимому ревью 2026-12-23."""
import subprocess
import tempfile
import unittest
from pathlib import Path

if __package__:
    from .test_clan_recruit_result import JAVA, java_command
else:
    from test_clan_recruit_result import JAVA, java_command

GAME = "org.l2jmobius.gameserver"
PHANTOM = GAME + ".managers.phantom"
ENTITY = f"import java.util.*;import {GAME}.entity.*;import {GAME}.entity.actor.Player;import {GAME}.entity.zone.ZoneId;import {GAME}.geoengine.GeoEngine;"

STUBS = {
    "org.l2jmobius.commons.threads.ThreadPool": "public class ThreadPool{public static void schedule(Runnable r,long d){if(d<10000)r.run();}}",
    "org.l2jmobius.commons.util.Rnd": "public class Rnd{static java.util.Random r=new java.util.Random(1);public static int get(int n){return r.nextInt(n);}public static int get(int a,int b){return a+r.nextInt(b-a+1);}public static boolean nextBoolean(){return r.nextBoolean();}}",
    GAME + ".config.custom.PhantomHuntersConfig": "public class PhantomHuntersConfig{public static boolean HUNTER_NEW_YEAR=true;}",
    GAME + ".entity.WorldObject": "public class WorldObject{}",
    GAME + ".entity.Location": "public class Location extends WorldObject{public int x,y,z;public Location(int a,int b,int c){x=a;y=b;z=c;}public int getX(){return x;}public int getY(){return y;}public int getZ(){return z;}}",
    GAME + ".entity.zone.ZoneId": "public enum ZoneId{PEACE,SIEGE}",
    GAME + ".entity.World": ENTITY + "public class World{public static Map<Integer,Player> all=new LinkedHashMap<>();public static Collection<Player> getPlayers(){return all.values();}public static Player getPlayer(int id){return all.get(id);}}",
    GAME + ".entity.actor.Player": ENTITY + """public class Player extends Location{
 public int id,level,pvp,tele;public boolean human,dead,peace,combat,auto,party,lair,watching,called;public WorldObject target;
 public Player(int i,int l,int x,int y){super(x,y,0);id=i;level=l;}
 public int getObjectId(){return id;}public String getName(){return "P"+id;}public int getLevel(){return level;}public boolean isOnline(){return true;}public boolean isDead(){return dead;}
 public boolean isInStoreMode(){return false;}public int getInstanceId(){return 0;}public boolean isInOlympiadMode(){return false;}public boolean inObserverMode(){return watching;}public boolean isInDuel(){return false;}
 public boolean isInsideZone(ZoneId z){return z==ZoneId.PEACE&&peace;}public boolean isInParty(){return party;}public boolean isTeleporting(){return false;}public boolean isInCombat(){return combat;}
 public int getPvpFlag(){return pvp;}public WorldObject getTarget(){return target;}
 public double calculateDistance2D(Location o){return Math.hypot(x-o.x,y-o.y);}public double calculateDistance3D(Location o){return Math.sqrt(Math.pow(x-o.x,2)+Math.pow(y-o.y,2)+Math.pow(z-o.z,2));}
 public boolean isMoving(){return false;}public boolean isCastingNow(){return false;}public boolean isSitting(){return false;}public void standUp(){}public void setRunning(){}
 public void broadcastPacket(Object o){}public boolean isAutoPlaying(){return auto;}public AI getAI(){return new AI();}public static class AI{public void setIntentionActive(){}}
 public void teleToLocation(Location l,boolean r){x=l.x;y=l.y;z=l.z;tele++;}
}""",
    GAME + ".geoengine.GeoEngine": "public class GeoEngine{static GeoEngine i=new GeoEngine();public static GeoEngine getInstance(){return i;}public int getHeight(int x,int y,int z){return z;}}",
    GAME + ".network.serverpackets.MagicSkillUse": "public class MagicSkillUse{public MagicSkillUse(Object a,Object b,int c,int d,int e,int f){}}",
    GAME + ".network.serverpackets.SocialAction": "public class SocialAction{public SocialAction(int a,int b){}}",
    GAME + ".taskmanagers.AutoPlayTaskManager": ENTITY + "public class AutoPlayTaskManager{static AutoPlayTaskManager i=new AutoPlayTaskManager();public static AutoPlayTaskManager getInstance(){return i;}public void startAutoPlay(Player p){p.auto=true;}public void stopAutoPlay(Player p){p.auto=false;}}",
    GAME + ".managers.ZoneManager": ENTITY + "public class ZoneManager{static ZoneManager i=new ZoneManager();static class BossZone{}static class TownZone{}public static ZoneManager getInstance(){return i;}public List<Object> getZones(Player p){return p.lair?List.of(new TownZone(),new BossZone()):List.of(new TownZone());}}",
}
SINGLES = {
    "PhantomNews": "static void post(String a,String b,Object c,Object d){}",
    "PhantomText": "static String tr(String s){return s;}",
    "PhantomNear": "boolean isLive(Player p){return p.human;}",
    "PhantomEvents": "enum Drive{NONE,FIGHTS,DONE} boolean isBusy(Player p){return false;}",
    "PhantomOlympiad": "boolean isBusy(Player p){return false;}",
    "PhantomRaid": "String raidOf(Player p){return null;}",
    "PhantomRelations": "boolean isFriend(Player a,Player b){return a.id==40;}",
    "PhantomSpeech": "static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}",
    "PhantomChat": "static final List<Player> cried=new ArrayList<>();void hunterSay(Player p,String a,String b){}void hunterAlarm(Player p,String a){cried.add(p);}",
    "PhantomManager": "static int secret;boolean isSecret(Player p){return p.id==secret;}",
    "PhantomDuel": "static Object attacker(Player p){return null;}",
    # Пешка идёт к цели только там, где дорога есть: на этаже z=0.
    "PhantomHunterManager": "static void runTo(Player p,Location l){if(p.z==l.z&&!stuck){p.x=l.x;p.y=l.y;}}static boolean stuck;boolean festive(Player p,long now){return !p.called;}",
    "PhantomCompat": "static boolean canMoveToTarget(GeoEngine g,int a,int b,int c,int d,int e,int f,int h){return true;}",
}
CHECK = "import java.lang.reflect.*;" + ENTITY + """
public class Check{
 static long now=1_000_000_000L;
 static List<Player> pawns(){List<Player> l=new ArrayList<>();for(Player p:World.all.values())if(!p.human)l.add(p);return l;}
 static List<Player> near(Player live){List<Player> l=new ArrayList<>();for(Player p:pawns())if(p.calculateDistance3D(live)<2000)l.add(p);return l;}
 static PhantomNewYear fresh(Player live)throws Exception{
  Constructor<PhantomNewYear> c=PhantomNewYear.class.getDeclaredConstructor();c.setAccessible(true);PhantomNewYear n=c.newInstance();
  Field f=PhantomNewYear.class.getDeclaredField("_testLive");f.setAccessible(true);f.set(n,live.id);return n;}
 // Ночь самопроверки идёт от _testFrom: 5 с после начала — канун, дальше стадия не меняется.
 static List<Player> tick(PhantomNewYear n)throws Exception{
  now+=2000;Field f=PhantomNewYear.class.getDeclaredField("_testFrom");f.setAccessible(true);f.set(n,now-5000);
  n.control(pawns(),now);List<Player> home=new ArrayList<>();
  for(Player p:pawns())if(n.drive(p,now,p.called)==PhantomEvents.Drive.DONE){home.add(p);p.x=-500000-p.id;p.y=0;p.z=0;}
  return home;}
 static Player live(){World.all.clear();PhantomHunterManager.stuck=false;Player l=new Player(1,80,0,0);l.human=true;World.all.put(1,l);return l;}
 static void crowd(int from,int to,int level){for(int i=from;i<to;i++)World.all.put(i,new Player(i,level,20000+i*10,0));}
 static void is(Object want,Object got,String what){if(!want.equals(got))throw new AssertionError(what+": "+got+" вместо "+want);}
 public static void main(String[] a)throws Exception{
  Player live=live();live.peace=true;crowd(2,30,20);crowd(30,50,80);
  PhantomNewYear n=fresh(live);for(int i=0;i<5;i++)tick(n);
  is(12,near(live).size(),"в городе");is(true,near(live).stream().anyMatch(p->p.id==40),"друг зван первым");
  // Ушёл из города: слабые домой, рядом не больше шести сверстников.
  live.peace=false;live.x=100000;for(int i=0;i<40;i++)tick(n);
  is(6,near(live).size(),"в поле");is(true,near(live).stream().allMatch(p->p.level==80),"в поле только сверстники");
  is(6,pawns().stream().filter(n::isGuest).toList().size(),"лишние отпущены");
  // Логово эпика и наблюдение на арене: все домой, никто не прыгает следом.
  for(int k=0;k<2;k++){live.lair=k==0;live.watching=k==1;for(Player p:pawns())p.tele=0;live.x=200000+k*50000;for(int i=0;i<30;i++)tick(n);
   is(0,near(live).size(),"логово");is(0,pawns().stream().mapToInt(p->p.tele).sum(),"прыжков в логово");live.lair=live.watching=false;for(int i=0;i<10;i++)tick(n);is(6,near(live).size(),"вышел — снова зовут");}
  // Вышли из игры: места освобождаются.
  live.peace=true;for(int i=0;i<10;i++)tick(n);for(Player p:near(live))World.all.remove(p.id);for(int i=0;i<10;i++)tick(n);is(12,near(live).size(),"вместо вышедших");
  // Позвали в пати или бьёт персонаж: занят, пока не освободится; занятых не зовут.
  live=live();live.peace=true;crowd(2,4,80);n=fresh(live);World.all.get(3).called=true;for(int i=0;i<5;i++)tick(n);Player g=World.all.get(2);
  is(false,n.isGuest(World.all.get(3)),"занятого не зовут");is(PhantomEvents.Drive.FIGHTS,n.drive(g,now,false),"гость стоит");
  is(PhantomEvents.Drive.NONE,n.drive(g,now,true),"дела важнее");is(true,n.isGuest(g),"и вернётся");
  // Другой этаж: появляется с другой стороны, а не вышло — домой, место свободно.
  live=live();live.peace=true;crowd(2,3,80);n=fresh(live);g=World.all.get(2);tick(n);g.x=1500;g.y=0;g.z=-900;g.tele=0;for(int i=0;i<20;i++)tick(n);
  is(1,g.tele,"с другого этажа");is(true,g.calculateDistance3D(live)<350,"дошёл");
  PhantomHunterManager.stuck=true;g.x=1500;g.z=0;g.tele=0;List<Player> home=new ArrayList<>();for(int i=0;i<90&&home.isEmpty();i++)home=tick(n);
  is(3,g.tele,"попыток");is(List.of(g),home,"не дошёл — домой");
  // Конец праздника: все по домам.
  live=live();live.peace=true;crowd(2,20,80);n=fresh(live);for(int i=0;i<5;i++)tick(n);
  Field f=PhantomNewYear.class.getDeclaredField("_testFrom");f.setAccessible(true);f.set(n,now-200000);n.control(pawns(),now);int done=0;for(Player p:pawns())if(n.drive(p,now,false)==PhantomEvents.Drive.DONE)done++;
  is(12,done,"расходятся");is(0,pawns().stream().filter(n::isGuest).toList().size(),"гостей нет");
  // Полночь: кричат все, кроме секретного, хоть он к живому и ближе.
  live=live();live.peace=true;crowd(2,30,80);PhantomManager.secret=2;World.all.get(2).x=500;World.all.get(2).called=true;n=fresh(live);PhantomChat.cried.clear();f.set(n,now-100000);for(int i=0;i<5;i++)n.control(pawns(),now);
  is(12,PhantomChat.cried.size(),"криков");is(false,PhantomChat.cried.stream().anyMatch(p->p.id==2),"секретный молчит");PhantomManager.secret=0;
 }}"""


class NewYearGuests(unittest.TestCase):
    def test_guests(self):
        java = java_command()
        if not java:
            self.skipTest("Нужен JDK 17+")
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))

        def put(full: str, body: str):
            package, name = full.rsplit(".", 1)
            path = root / "src" / package.replace(".", "/")
            path.mkdir(parents=True, exist_ok=True)
            (path / f"{name}.java").write_text(body if body.startswith("package ") else f"package {package};\n{body}\n", encoding="utf8")
        for full, body in STUBS.items():
            put(full, body)
        for name, body in SINGLES.items():
            put(f"{PHANTOM}.{name}", f"{ENTITY}public class {name}{{static {name} i=new {name}();static {name} getInstance(){{return i;}}{body}}}")
        for name in ("PhantomNewYear", "PhantomNewYearModel"):
            put(f"{PHANTOM}.{name}", (JAVA / f"{name}.java").read_text(encoding="utf8"))
        put(f"{PHANTOM}.Check", CHECK)
        javac = java.with_name("javac" + java.suffix)
        r = subprocess.run([javac, "-encoding", "UTF-8", "-d", root / "out", *map(str, (root / "src").rglob("*.java"))], capture_output=True, timeout=90)
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace")[-3000:])
        r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", root / "out", f"{PHANTOM}.Check"], capture_output=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace")[-3000:])


if __name__ == "__main__":
    unittest.main()
