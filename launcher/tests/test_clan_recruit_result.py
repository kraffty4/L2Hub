# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Приём в клан и окончание войны без сервера. Рабочие методы Java, заглушки мира Mobius."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = next(CORE.rglob("PhantomHunterClans.java")).parent


def methods(name, *targets):
    """Выбираем члены Java-класса по сигнатуре и закрывающей скобке на уровне класса."""
    source = (JAVA / f"Phantom{name}.java").read_text(encoding="utf-8")
    result = []
    for target in targets:
        start = source.index(target)
        result.append(source[source.rindex("\n", 0, start):source.index("\n\t}", start) + 3])
    return "\n".join(result)


def java_command():
    name = "java.exe" if os.name == "nt" else "java"
    jdks = list((ROOT / "runtime").glob("jdk-*"))
    if os.environ.get("JAVA_HOME"):
        jdks.append(Path(os.environ["JAVA_HOME"]))
    if javac := shutil.which("javac"):
        jdks.append(Path(javac).resolve().parents[1])
    for jdk in jdks:
        release = jdk / "release"
        java = jdk / "bin" / name
        if java.is_file() and release.is_file():
            version = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8"))
            if version and int(version[1]) >= 17:
                return java
    return None


class ClanResultTest(unittest.TestCase):
    def test_default_off(self):
        ini = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        config = next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf-8")
        for key in ("HunterClanRecruitReply", "HunterClanWarSurrender"):
            self.assertEqual(re.findall(rf"^{key} = (.+)$", ini, re.M), ["False"])
            self.assertIn(f'config.getBoolean("{key}", false)', config)

    def test_results(self):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime, JAVA_HOME или PATH")
        war = methods(
            "ClanWars", "static final class War", "void restore(", "static War load(", "void save(",
            "void onKill(", "void endings(", "boolean canSurrender(", "boolean detach(", "void end(", "void finishEnd(",
            "void drop(", "long truceUntil(", "long playerTruceUntil(", "long key(", "String variable(",
        )
        recruit = methods("HunterClans", "Player finishRecruit(", "boolean join(", "boolean joinMember(", "void afterJoin(")
        join = methods("Clans", "boolean joined(", "boolean joinByApplication(")
        speech = (JAVA / "PhantomSpeech.java").read_text(encoding="utf-8").split("public final class PhantomSpeech", 1)[1]
        source = WORLD.replace("/*speech*/", speech).replace("/*join*/", join).replace("/*methods*/", recruit + war)
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "ClanResult.java"
            file.write_bytes(source.encode())
            result = subprocess.run(
                [str(java), "-Xmx128m", "-Dfile.encoding=UTF-8", str(file)],
                timeout=60, capture_output=True, encoding="utf-8", errors="replace",
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("OK:", result.stdout)


# Заглушки хранят состав и счёт только в памяти. Подставляем рабочие методы и таблицу речи при запуске.
WORLD = """
import java.util.*;
import java.util.regex.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.logging.*;
class ClanResult {
 static Logger LOGGER=Logger.getAnonymousLogger();
 static int SAY_GAP=1;
 static String WAR_VARIABLE="W",TRUCE_VARIABLE="T",PLAYER_TRUCE_VARIABLE="P",LOST_VARIABLE="L";
 Map<Long,War> _wars=new ConcurrentHashMap<>();
 static final long SAME_DEATH=0; static void store(String... names) {} static class PhantomRelations { static boolean isHunter(Player p) { return true; } }
 static class PhantomSorties { static PhantomSorties getInstance() { return new PhantomSorties(); } void onKill(Player victim, Player killer, long war) {} }
 static class PhantomHuntersConfig {
  static int HUNTER_CLAN_WAR_HOURS=6,HUNTER_CLAN_WAR_KILLS=10,HUNTER_CLAN_WAR_TRUCE_HOURS=24;
  static boolean HUNTER_CLAN_WAR_SURRENDER=true,HUNTER_CLAN_RECRUIT_REPLY=true;
 }
 static class L2HubWorldConfig {static String LANGUAGE="ru";}
 static class PhantomSpeech /*speech*/
 static class PhantomWarContacts {static void forgetWar(int a,int b){}}
 static class PhantomNews {static List<String> log=new ArrayList<>();static void post(String a,String b,Object c,Object d){log.add(b);}}
 static class PhantomHunterClans {static boolean isHunterClan(Clan c){return c.hunter;}}
 static class ClanTable {
  static ClanTable getInstance(){return new ClanTable();}
  Clan getClan(int id){return id==1?a:b;}
  List<Clan> getClans(){return List.of(a,b);}
 }
 static class GlobalVariablesManager {
  static GlobalVariablesManager vars=new GlobalVariablesManager();
  static GlobalVariablesManager getInstance(){return vars;}
  Map<String,Object> map=new ConcurrentHashMap<>();
  void set(String s,Object o){map.put(s,o);}
  void remove(String s){map.remove(s);}
  long getLong(String s,long x){return ((Number)map.getOrDefault(s,x)).longValue();}
  String getString(String s,String x){return (String)map.getOrDefault(s,x);}
 }
 static class PhantomCompat {
  static void store(Player p){p.storeMe();}
  static boolean active=true;
  static int ends,joins;
  static War watchWar;
  static boolean watchRecruit,leaveAfterJoin;
  static boolean atWar(Clan a,Clan b){return active;}
  static void endWar(Clan a,Clan b){
   if(watchWar!=null)check(!Thread.holdsLock(watchWar));
   active=false;ends++;
  }
  static void joinClan(Player leader,Player player,int unit){
   joins++;player.clan=leader.clan;player.unit=unit;
   if(!missing)leader.clan.members.put(player.id,new ClanMember(wrong?42:unit));
  }
 }
 record ClanMember(int getPledgeType){}
 static class Clan {
  static final int SUBUNIT_ACADEMY=-1;
  boolean hunter=true,ok=true,online=true;
  int id;Player leader;Map<Integer,ClanMember> members=new HashMap<>();
  Clan(int n){id=n;leader=new Player(this,n);}
  int getId(){return id;}String getName(){return "Clan"+id;}
  int getMembersCount(){return members.size();}
  ClanMember getClanMember(int id){return members.get(id);}
  boolean checkClanJoinCondition(Player l,Player p,int u){return ok;}
 }
 static class Player {
  Clan clan;int unit,id,instance,stored;
  Player(Clan c,int n){clan=c;id=n;}
  Clan getClan(){return clan;}int getClanId(){return clan.id;}
  boolean isClanLeader(){return clan.leader==this;}
  String getName(){return "P"+id;}int getLevel(){return 30;}int getObjectId(){return id;}
  boolean isOnline(){return true;}int getInstanceId(){return instance;}
  int getPledgeType(){return unit;}int calculateDistance3D(Player p){return 100;}
  GlobalVariablesManager getVariables(){return GlobalVariablesManager.vars;}
  void storeMe(){
   if(PhantomCompat.watchRecruit)check(!Thread.holdsLock(PhantomClans.self));
   stored++;
   if(PhantomCompat.leaveAfterJoin){clan.members.remove(id);clan=null;}
  }
 }
 static Player hunterLeader(Clan c){return c.online&&c.hunter?c.leader:null;}
 static Player voice(Clan c){return null;}static void say(Object...o){}
 static List<Clan> hunterClans(){return b.hunter?List.of(a,b):List.of(a);}
 static class ThreadPool {static void execute(Runnable r){r.run();}}
 static class Rnd {static boolean nextBoolean(){return true;}}
 static class PhantomHunterManager {
  static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
  static String describe(Player p){return p.getName();}int getRealPlayers(){return 1;}
 }
 static class PhantomChat {
  static List<String> log=new ArrayList<>();
  static PhantomChat getInstance(){return new PhantomChat();}
  void hunterSay(Player p,String s){
   if(PhantomCompat.watchRecruit)check(!Thread.holdsLock(PhantomClans.self));
   log.add(s);
  }
  void clanEvent(Object...o){}
 }
 static class PhantomSubUnits {
  static String ACADEMY_VARIABLE="A";
  static int unitFor(Clan c,Player p){return academy?-1:0;}
 }
 static int appetite(Clan c){return 3;}
 static boolean free(Player p,long now){return p.clan==null;}
 static class PhantomClanFate {static boolean closing(Clan c){return false;}static boolean mayRecruit(Player p){return p.isClanLeader();}}
 static class PhantomClans {
  static PhantomClans self=new PhantomClans();static PhantomClans getInstance(){return self;}
  boolean livingOnline(Clan c){return false;}
/*join*/
 }
 static Clan a,b;static boolean academy,missing,wrong;
/*methods*/
 static int n;
 static void check(boolean test){if(!test)throw new AssertionError("case "+n);n++;}
 Player reset(){
  a=new Clan(1);b=new Clan(2);academy=missing=wrong=false;
  PhantomChat.log.clear();PhantomNews.log.clear();
  GlobalVariablesManager.vars.map.clear();_wars.clear();
  PhantomCompat.active=true;PhantomCompat.ends=PhantomCompat.joins=0;
  PhantomHuntersConfig.HUNTER_CLAN_WAR_KILLS=10;
  PhantomHuntersConfig.HUNTER_CLAN_WAR_SURRENDER=true;
  return new Player(null,3);
 }
 War start(int low,int high){
  War w=new War(b,a,100,2);w.killsLow.set(low);w.killsHigh.set(high);
  save(w);_wars.put(key(1,2),w);return w;
 }
 // Подводим вторую операцию к занятому монитору, чтобы проверить именно запоздалое продолжение.
 static void awaitBlocked(Thread t) throws Exception {
  long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
  while(t.getState()!=Thread.State.BLOCKED) {
   if(!t.isAlive()||System.nanoTime()>until)throw new AssertionError("Не дождались блокировки "+t);
   Thread.sleep(1);
  }
 }
 void test() throws Exception {
  var lines=PhantomChat.log;var news=PhantomNews.log;
  PhantomCompat.watchRecruit=true;
  Player p=reset();
  check(finishRecruit(a,a.leader,p,true,false)==null&&p.clan==null&&lines.get(0).contains("передумаешь"));
  p=reset();a.ok=false;
  check(finishRecruit(a,a.leader,p,true,true)==null&&p.clan==null&&lines.isEmpty());
  p=reset();missing=academy=true;
  check(finishRecruit(a,a.leader,p,true,true)==null&&p.stored==0&&lines.isEmpty()&&p.getVariables().map.isEmpty());
  p=reset();wrong=true;
  check(finishRecruit(a,a.leader,p,true,true)==null&&lines.isEmpty());
  p=reset();academy=true;
  check(finishRecruit(a,a.leader,p,true,true)==p&&lines.get(0).contains("академию")&&p.getVariables().getLong("A",0)==1);
  p=reset();p.instance=1;
  check(finishRecruit(a,a.leader,p,true,true)==p&&lines.isEmpty());
  p=reset();check(finishRecruit(a,a.leader,p,true,true)==p&&lines.get(0).contains("клан Clan1"));
  // К публикации кандидат уже мог выйти. Не приветствуем его в этом клане.
  p=reset();PhantomCompat.leaveAfterJoin=true;
  check(finishRecruit(a,a.leader,p,true,true)==null&&p.stored==1&&lines.isEmpty());
  PhantomCompat.leaveAfterJoin=false;
  PhantomCompat.watchRecruit=false;
  // Приём с доски и приглашение главы. Даём каждой стороне первой войти под замок.
  for(int i=0;i<2;i++){
   Player target=reset();
   Runnable board=()->PhantomClans.self.joinByApplication(b.leader,target,b);
   Runnable recruit=()->finishRecruit(a,a.leader,target,true,true);
   Thread t=new Thread(i==0?board:recruit);
   synchronized(PhantomClans.self){
    t.start();
    awaitBlocked(t);
    if(i==0)recruit.run();else board.run();
   }
   t.join();
   check(target.clan==(i==0?a:b));
   check(PhantomCompat.joins==1&&target.stored==1&&a.members.size()+b.members.size()==1&&lines.size()==(target.clan==a?1:0));
  }
  // Приоритет лимитов, смена главы и принадлежность клана игроку.
  reset();start(4,0);endings(200);check(news.isEmpty());
  reset();start(5,5);endings(200);check(news.size()==1&&!news.get(0).contains("сдался"));
  reset();start(0,5);endings(100+6*3600000L);check(news.size()==1&&!news.get(0).contains("сдался"));
  reset();start(0,5);PhantomHuntersConfig.HUNTER_CLAN_WAR_SURRENDER=false;endings(200);check(news.isEmpty());
  reset();start(0,5);a.hunter=false;endings(200);check(news.isEmpty());
  reset();start(5,0);b.online=false;endings(200);check(news.isEmpty());
  reset();b.hunter=false;start(5,0);b.hunter=true;endings(200);check(news.isEmpty());
  reset();b.hunter=false;start(5,0);_wars.clear();restore(200);endings(200);check(news.isEmpty());
  // Два восстановления из переменных, запоздалое убийство и единый срок перемирия.
  reset();b.hunter=false;start(1,5);_wars.clear();restore(200);onKill(a.leader,b.leader);_wars.clear();restore(201);
  War loaded=_wars.get(key(1,2));
  check(loaded.start==100&&loaded.kills(2)==6&&loaded.kills(1)==1&&loaded.declarer==2&&loaded.playerClan==2);
  endings(202);end(loaded,203,null,"duplicate");onKill(a.leader,b.leader);
  check(news.size()==1&&news.get(0).contains("6:1")&&news.get(0).contains("Clan1» сдался")&&PhantomCompat.ends==1);
  check(truceUntil(b,a)==202+86400000&&playerTruceUntil(b)==truceUntil(a,b)&&!GlobalVariablesManager.vars.map.containsKey("W1_2"));
  reset();b.hunter=false;start(0,5);PhantomCompat.active=false;endings(200);
  check(news.size()==1&&news.get(0).contains("вышел")&&!news.get(0).contains("сдался"));
  for(int limit:new int[]{0,1,2,3,4,6,10,20}){
   reset();PhantomHuntersConfig.HUNTER_CLAN_WAR_KILLS=limit;
   int gap=switch(limit){case 1,2,3,4->2;case 6->3;default->5;};
   start(gap,0);_wars.clear();restore(200);endings(200);
   check(news.size()==1&&news.get(0).contains("Clan2» сдался")== (limit!=1&&limit!=2));
  }
  // Поток убийства уже получил ссылку на войну. Закрываем её до записи очка.
  {
   reset();War w=start(5,0);
   Thread t=new Thread(()->onKill(b.leader,a.leader));
   synchronized(w){t.start();awaitBlocked(t);endings(200);}t.join();
   check(w.total()==5&&news.size()==1&&!GlobalVariablesManager.vars.map.containsKey("W1_2"));
  }
  // Те же ответы через настоящую таблицу переводов.
  L2HubWorldConfig.LANGUAGE="en";
  p=reset();check(finishRecruit(a,a.leader,p,true,false)==null&&lines.get(0).contains("joining Clan1"));
  p=reset();academy=true;check(finishRecruit(a,a.leader,p,true,true)==p&&lines.get(0).contains("Clan1 Academy"));
  p=reset();check(finishRecruit(a,a.leader,p,true,true)==p&&lines.get(0).contains("welcome to clan Clan1"));
  reset();PhantomCompat.watchWar=start(5,0);endings(200);check(news.get(0).contains("Clan2 surrendered")&&news.get(0).contains("5:0"));
  reset();start(2,2);endings(200);check(news.isEmpty());
  reset();b.hunter=false;_wars.clear();restore(200);check(_wars.isEmpty());
  reset();GlobalVariablesManager.vars.map.put("W1_2","10;2;3;bad");restore(200);
  check(_wars.get(key(1,2)).start==200&&_wars.get(key(1,2)).total()==0);
  reset();War old=start(5,0);War current=start(0,0);end(old,200,null,"stale");
  check(news.isEmpty()&&_wars.get(key(1,2))==current&&GlobalVariablesManager.vars.map.containsKey("W1_2"));
  System.out.println("OK: "+n);
 }
 public static void main(String[] args)throws Exception{LOGGER.setLevel(Level.OFF);new ClanResult().test();}
}
"""
