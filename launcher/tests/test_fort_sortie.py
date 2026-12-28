# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Вылазка и возврат. Контур форта 101, координаты капитана 35686, тестовая поверхность с воротами."""
import unittest
from tests.test_hunter_market_chat import method, source, run_java
from tests.test_hunter_fishing import body


class Sortie(unittest.TestCase):
    def test_rival(self):
        """Вне зоны дозорный видит зарегистрированного врага, прохожего не трогает."""
        code = method("Fort", "private static Creature rival(", "ct26_highfive").replace("Foe", "PhantomFortModel.Foe")
        run_java(self, RIVAL.replace("//CODE", code) + body(source("FortModel")))

    def test_guard(self):
        signatures = ("private static void scout(", "private static boolean sortie(", "private boolean objective(",
                      "private static boolean arrived(", "static int left(", "private void fight(")
        code = "".join(method("Fort", sig, "ct26_highfive") for sig in signatures)
        code = code.replace("List<Shut>", "List<PhantomFortPath.Shut>").replace("new Shut(", "new PhantomFortPath.Shut(")
        run_java(self, JAVA.replace("//CODE", code) + body(source("FortPath")))


RIVAL = """
class Check{
 static class Clan{boolean attack;}
 static class Creature{}
 static class Player extends Creature{
  Clan clan=new Clan();boolean hidden;
  Clan getClan(){return clan;}boolean isDead(){return false;}boolean isInvisible(){return hidden;}
  int getObjectId(){return 12;}boolean isCastingNow(){return false;}boolean isInCombat(){return false;}
  Object getTarget(){return null;}double calculateDistance3D(Player other){return 150;}
 }
 static class Battle{Battle place=this,siege=this;boolean checkIfInZone(Player p){return false;}
  boolean checkIsAttacker(Clan c){return c.attack;}boolean checkIsDefender(Clan c){return false;}}
 static class PhantomClanPower{static boolean allied(Clan a,Clan b){return false;}}
 static class World{static Player foe=new Player();static List<Player> getVisibleObjectsInRange(Player p,Class<?> type,int range){return List.of(foe);}}
 static class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Player p,Player q){return true;}}
 static boolean carries(Player p){return false;}
 //CODE
 public static void main(String[] a){
  var p=new Player();var b=new Battle();
  assert rival(b,p,null,false,true)==null;
  World.foe.clan.attack=true;
  assert rival(b,p,null,false,false)==null;
  assert rival(b,p,null,false,true)==World.foe;
  World.foe.hidden=true;assert rival(b,p,null,false,true)==null;
 }
}
"""

JAVA = """
class Check {
 static final int STRIKE=450,POST=250,FAR=4500;
 static final PhantomFortPath.Ground GROUND=new PhantomFortPath.Ground(){
  public int floor(int x,int y,int z){return -2112;}
  public boolean step(int x,int y,int z,int u,int v){
   int x1=x*16+8,x2=u*16+8;
   return (x1<-50680)==(x2<-50680)||Math.abs(y*16+8-156000)<90;
  }
 };
 record Location(int getX,int getY,int getZ) {}
 static final Location base=new Location(-52713,156914,-2112),target=new Location(-49533,155484,-2112);
 static final java.awt.Polygon zone=new java.awt.Polygon(
  new int[]{-51659,-50832,-50536,-50806,-51574,-52759,-53851,-54716,-54996,-54727,-53949,-52755},
  new int[]{154611,155421,156414,157482,158294,158667,158413,157600,156665,155525,154717,154357},12);
 static class ThreadPool{static Runnable job;static boolean hold;static void execute(Runnable r){if(hold)job=r;else r.run();}}
 static class Npc{Location getLocation(){return target;}boolean isAutoAttackable(Player p){return true;}}
 static class Party{int getMemberCount(){return 4;}}
 static class Player{
  static int ids;int id=++ids;Location at=base;boolean leader,stopped;Party party;
  int getX(){return at.getX();}int getY(){return at.getY();}int getZ(){return at.getZ();}
  boolean isClanLeader(){return leader;}int getClanId(){return 1;}int getObjectId(){return id;}
  boolean isDead(){return false;} Party getParty(){return party;}int getClan(){return 1;}boolean isInCombat(){return true;}
  double calculateDistance2D(Location to){return Math.hypot(getX()-to.getX(),getY()-to.getY());}
  void abortAttack(){stopped=true;}void abortCast(){}void setTarget(Object x){}
  Player getAI(){return this;}void setIntentionActive(){}
 }
 static class World{static Player sentry;static Player getPlayer(int id){return sentry;}}
 static class Summon{void abortAttack(){}void setTarget(Object o){}void followOwner(){}}
 static class PhantomCompat{static Summon servitor(Player p){return null;}}
 static class PhantomTemplate{}
 static class Soldier{Party party;boolean away,out,retreating;String why="";}
 static class Roads{PhantomFortPath pole(){return null;}}
 static class Battle{
  Battle fort=this,place=this; Location rally=base;Set<Party> parties=new HashSet<>();Party wing;
  Map<Integer,Integer> sentries=new HashMap<>();Set<Player> raiders=new HashSet<>();
  List<PhantomFortPath.Shut> blocked;boolean scouting;PhantomFortPath toFort,toCaptain;
  boolean isInProgress(){return true;}Battle getResidenceZone(){return this;}
  boolean isInsideZone(Player p){return zone.contains(p.getX(),p.getY());}
  boolean checkIfInZone(int x,int y,int z){return false;}
  int commanders;long started;List<Long> fallen=new ArrayList<>();
 }
 static List<Npc> commanders(Battle b){return List.of();}
 static final Npc captain=new Npc(),enemy=new Npc();static Npc threat;
 enum Duty{NORMAL,LEAVE,WAIT,POST,STRIKE}
 static class FortObjectives{
  static Duty state=Duty.STRIKE;
  static Npc captain(Battle b){return state==Duty.NORMAL?null:captain;}
  static Duty duty(Battle b,boolean attack,boolean post){return post&&state==Duty.STRIKE?Duty.POST:state;}
 }
 static boolean closed=true;
 static List<PhantomFortPath.Shut> shut(Battle b){return closed?List.of(new PhantomFortPath.Shut(
  new int[]{-50700,-50660,-50660,-50700},new int[]{155880,155880,156120,156120},-3000,-1000,500)):List.of();}
 static Location home(Battle b,boolean attack){return base;}
 static boolean supports(PhantomTemplate t){return t!=null;}
 static Object head(int clan){return null;}static Npc rival(Battle b,Player p,Object h,boolean a,boolean away){return threat;}
 static boolean near(Player p,Npc n,int d){return p.calculateDistance2D(target)<=d;}
 static Object hit;static boolean strike(Player p,Soldier s,Npc n,long now){hit=n;return n!=null;}
 static void muster(Battle b,Location l,Player p,PhantomTemplate t,Soldier s,long now){p.at=l;}
 int defence,orders;
 void defend(Battle b,Roads r,Player p,PhantomTemplate t,Soldier s,List<Npc> l,long n){defence++;}
 void storm(Battle b,Roads r,Player p,PhantomTemplate t,Soldier s,List<Npc> l,long n){orders++;}
 static void march(Battle b,Player p,Soldier s,PhantomFortPath path,int stop,long now){
  var walk=path.walk(p.getX(),p.getY(),p.getZ(),GROUND,600);
  assert !walk.isEmpty();var step=walk.getLast();p.at=new Location(step.x(),step.y(),step.z());
 }
 Map<Integer,Soldier> _soldiers=new HashMap<>();
 //CODE
 public static void main(String[] args){
  Check c=new Check();Battle b=new Battle();Roads r=new Roads();Soldier s=new Soldier();
  Player p=new Player();p.party=s.party=new Party();b.parties.add(p.party);
  c.fight(b,r,p,null,s,false,1);assert c.defence==1&&!s.away;
  closed=false;p.leader=true;c.fight(b,r,p,null,s,false,2);p.leader=false;
  c.fight(b,r,p,new PhantomTemplate(),s,false,3);assert c.defence==3;
  threat=enemy;c.fight(b,r,p,null,s,false,4);assert hit==enemy && p.at==base;threat=null;
  for(int i=0;i<12;i++){assert arrived(b,p,false,s);c.fight(b,r,p,null,s,false,5+i);}
  assert hit==captain && !b.isInsideZone(p);
  Player other=new Player();Soldier reserve=new Soldier();other.party=reserve.party=new Party();b.parties.add(other.party);
  c.fight(b,r,other,null,reserve,false,17);assert c.defence==4&&!reserve.away;
  var sentry=World.sentry=new Player();var watch=new Soldier();c._soldiers.put(sentry.id,watch);
  for(int i=0;i<12;i++){assert arrived(b,sentry,true,watch);c.fight(b,r,sentry,null,watch,true,18+i);}
  assert sentry.calculateDistance2D(target)<300&&arrived(b,sentry,true,watch);
  ThreadPool.hold=true;closed=true;var old=b.toCaptain;c.fight(b,r,sentry,null,watch,true,29);
  assert ThreadPool.job!=null && b.toCaptain==old && watch.away && arrived(b,sentry,true,watch);
  ThreadPool.hold=false;closed=false;
  FortObjectives.state=Duty.NORMAL;
  for(int i=0;i<12;i++){assert arrived(b,p,false,s);c.fight(b,r,p,null,s,false,30+i);}
  assert b.isInsideZone(p)&&!s.away;
  FortObjectives.state=Duty.WAIT;c.fight(b,r,other,null,reserve,true,43);assert c.orders==1;
  FortObjectives.state=Duty.LEAVE;reserve.out=true;c.fight(b,r,other,null,reserve,true,44);
  assert other.stopped&&!reserve.out&&c.orders==1;
 }
}
"""
