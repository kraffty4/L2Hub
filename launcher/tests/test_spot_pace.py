# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мобы снова и снова достаются соседям. Проверяем настоящий выбор места и учёт опыта без сервера."""
import unittest

from tests.test_hunter_market_chat import PACKAGE, ROOT, method, run_java, source
from tests.test_pack_power import nested


def stand():
    manager = "\n".join(method("HunterManager", part) for part in (
        "private static boolean onSpot(", "private HuntSpot leastLoaded(",
        "private static boolean freshPlace(", "private boolean leavePoorSpot(", "private static double share(",
    ))
    dispute = method("SpotDispute", "boolean busy(")
    data = (ROOT / "phantoms/core" / PACKAGE / "HuntSpotData.java").read_text(encoding="utf-8")
    fields = "\n".join(line for line in data.splitlines() if " STARTER_LIMIT =" in line or " HOME_REGIONS =" in line)
    start = data.index("\t\tpublic boolean isStarter(")
    starter = data[start:data.index("\n\t\t}", start) + 4]
    return (STUBS.replace("/* спор */", dispute).replace("/* земли */", fields).replace("/* уровень */", starter) + nested("SpotPace") + nested("SpotLoad")
            + nested("SpotWeights") + manager)


class SpotPace(unittest.TestCase):
    def test_hunt(self):
        mgr = method("HunterManager", "private void think(")
        self.assertLess(mgr.index("PhantomSpotDispute.getInstance().tick("), mgr.index("leavePoorSpot("))
        self.assertLess(mgr.index("PhantomFarLife.getInstance().tick("), mgr.index("leavePoorSpot("))
        self.assertIn("PhantomWorldTime.natural(player)", method("HunterManager", "private boolean leavePoorSpot("))
        self.assertIn("moveToSpot(hunter, player, next);", method("HunterManager", "private boolean leavePoorSpot("))
        run_java(self, stand() + TRIAL)


STUBS = r"""
import java.util.function.*;

public class Check {
    static final Logger LOGGER = Logger.getLogger("test");
    static final int HOME_LEVEL = 15, LOAD_TOLERANCE = 3;
    static final long REAL_QUEST_TRIP = 300000;
    static int towns;
    static void goToTown(Hunter h,Player p,long now,String why){towns++;h.lastTown=now;h.phase=Phase.TOWN;}
    /* земли */
    enum Phase { HUNT, PARTY, TOWN }
    static class Hunter {
        boolean guest;
        int red, enemyId, order;
        Object gatekeeperSpot;
        long lastTown, walkBackUntil, badUntil, questShunUntil, spotSince;
        HuntSpot spot, badSpot, questShun, earnSpot;
        Phase phase = Phase.HUNT;
        final PhantomSpotPace pace = new PhantomSpotPace();
    }
    record Point(int getX, int getY, int getZ) {}
    static class HuntSpot {
        /* уровень */
        String name, region = "World";
        int level = 14, min = 13, max = 16, radius = 1200, mobs = 10, others;
        boolean deadly, unsafe, costly;
        Point entry;
        HuntSpot(String name, int x) { this.name=name; entry=new Point(x,0,0); }
        boolean against(String role){return false;}
        boolean suits(String role){return false;}
    }
    record Party(Player leader, Player other) {
        boolean isLeader(Player player){return leader==player;}
        List<Player> getMembers(){return other==null?List.of(leader):List.of(leader,other);}
    }
    static class Player {
        Player mate;
        boolean dead;
        boolean isDead(){return dead;}
        Party getParty(){return party?new Party(this,mate):null;}
        int level=15, instance, x;
        long xp, withheld;
        boolean party, human, follower, waiting, leadAway, trip, event, talk, quest;
        boolean danger, fighting, swing, casting, sitting, capped, child, pack;
        int getLevel(){return level;}
        int getInstanceId(){return instance;}
        long getExp(){return xp;}
        int getObjectId(){return 1;}
        String getName(){return "Проверка";}
        boolean isInParty(){return party;}
        boolean isSitting(){return sitting;}
        boolean isInCombat(){return fighting;}
        boolean isAttackingNow(){return swing;}
        boolean isCastingNow(){return casting;}
        double calculateDistance2D(Point point){return Math.abs(x-point.getX());}
    }
    record Monster(int getId, int getLevel, double xp, int getX, int hp) {
        Monster(int id, int level, double xp){this(id,level,xp,0,100);}
        Monster getTemplate(){return this;}
        int getBaseHpMax(){return hp;}
        int getMaxHp(){return hp;}
        double getExpReward(int level){return xp;}
        int getY(){return 0;} int getZ(){return 0;}
        int getClanHelpRange(){return 0;}
        Set<Integer> getClans(){return null;}
        boolean isUndead(){return false;}
    }
    static class NpcData { static NpcData getInstance(){return new NpcData();} int getGenericClanId(){return 1;} }
    static class PhantomSpotDispute {
        static final PhantomSpotDispute ONE=new PhantomSpotDispute();
        static PhantomSpotDispute getInstance(){return ONE;}
        final Map<Integer,Long> _disputes=new HashMap<>(),_stealing=new HashMap<>();
        /* спор */
    }
    static class PhantomHuntersConfig { static boolean HUNTER_SPOT_LOAD=true,HUNTER_SPOT_FLOORS; }
    static class PhantomSpotFloors {}
    static class HuntSpotData {
        static final HuntSpotData ALL=new HuntSpotData();
        static HuntSpotData getInstance(){return ALL;}
        static String role(Player p){return "fighter";}
        List<HuntSpot> spots=List.of();
        List<HuntSpot> getSpots(){return spots;}
        int mobsAround(HuntSpot s){return s.mobs;}
        PhantomSpotFloors floors(){return null;}
        static boolean near(PhantomSpotFloors floors,HuntSpot a,HuntSpot b){return Math.abs(a.entry.getX()-b.entry.getX())<2500;}
    }
    static class PhantomData {
        static PhantomData getInstance(){return new PhantomData();}
        PhantomTemplate getTemplate(String n){return null;}
    }
    static class PhantomTemplate { boolean isCautious(){return false;} boolean isReckless(){return false;} }
    static class PhantomHunterParty {
        static PhantomHunterParty getInstance(){return new PhantomHunterParty();}
        boolean isLeader(Player p){return !p.follower;}
    }
    static class PhantomHunterLoot { static boolean hasHumanParty(Player p){return p.human;} }
    static class PhantomWorldTime { static long natural(Player p){return p.getExp()+p.withheld;} }
    static class ExperienceData {
        static ExperienceData getInstance(){return new ExperienceData();}
        int getMaxLevel(){return 86;} long getExpForLevel(int level){return 10000000;}
    }
    static class PhantomLifecycle {
        static PhantomLifecycle getInstance(){return new PhantomLifecycle();}
        boolean blocked(Player p){return p.capped;}
    }
    static class PhantomPact { static boolean waits(String n){return false;} }
    static class PhantomOutcast { static boolean child(Player p){return p.child;} }
    static class PhantomPartyLead { static boolean waits(Player p){return p.waiting;} }
    static class PhantomPackTown { static boolean travels(Player p){return p.trip;} }
    static class PhantomSorties {
        static PhantomSorties getInstance(){return new PhantomSorties();}
        boolean leads(Player p){return p.leadAway;}
    }
    static class PhantomRealQuests { static List<Integer> places(Player p,long t){return p.quest ? List.of(1) : List.of();} static boolean parting(Player p,long t){return p.pack;} }
    static class PhantomPacks { static boolean deadly(Player p,HuntSpot s){return s.deadly;} }
    static class PhantomHardSpots { static boolean avoid(Player p,HuntSpot s,long t){return s.unsafe;} }
    static class Rnd { static int get(int count){return 0;} }
    static boolean partyAttacked(Player p){return p.danger;}
    static boolean engaged(Player p){return p.talk;}
    static boolean leavesSoon(Player p,long now){return p.event;}
    static int shy(Player p){return 0;}
    static boolean outgrown(HuntSpot s,int lv,int shy,PhantomTemplate t){return lv>s.max+3||lv<s.min-4;}
    static int scans, moves;
    static ToIntFunction<HuntSpot> crowds(Player p){scans++;return s->s.others;}
    static List<HuntSpot> affordable(Player p,List<HuntSpot> choices){return choices.stream().filter(s->!s.costly).toList();}
    static void moveToSpot(Hunter h,Player p,HuntSpot s){moves++;h.spot=s;p.x=s.entry.getX();}
"""

TRIAL = r"""
    static final HuntSpot A=new HuntSpot("Руины",0), B=new HuntSpot("Поле",5000), C=new HuntSpot("Холм",10000);
    static final long T=PhantomSpotPace.WATCH;
    static final Check world=new Check();
    static final PhantomSpotDispute d=PhantomSpotDispute.getInstance();
    static void ok(boolean v,String msg){if(!v)throw new AssertionError(msg);}
    static Hunter fresh(){Hunter h=new Hunter();h.spot=A;return h;}
    static boolean tick(Hunter h,Player p,long t){return world.leavePoorSpot(h,p,t);}
    static void stay(Hunter h,Player p,long start,long end,String msg){
        for(long t=start;t<end;t+=2000)ok(!tick(h,p,t),msg+" @"+t);
    }
    static void locked(Consumer<Player> set){
        var p=new Player();set.accept(p);
        int old=moves;
        stay(fresh(),p,0,T+120000,"защита");
        ok(old==moves,"маршрут не меняется");
    }
    public static void main(String[] args){
        LOGGER.setLevel(Level.OFF);
        var lots=new ArrayList<Monster>();
        // Чужая элита того же уровня: видов больше, чем обычных, и стоит она не здесь (Логово Антараса на 85-м). Мерка — мобы самого места.
        for(int i=0;i<40;i++)lots.add(new Monster(100+i,15,100000,90000,100));
        for(int at:new int[]{0,5000,10000})for(double xp:new double[]{0,1200,2000})lots.add(new Monster(21+(int)xp,15,xp,at,100));
        // И под боком, за краем места, и на нём самом, но чужого уровня: тоже не его добыча.
        for(int i=0;i<9;i++){lots.add(new Monster(300+i,15,100000,1900,100));lots.add(new Monster(400+i,40,100000,0,100));}
        // Почти даровые виды соседей порог не роняют (75-й).
        for(int i=0;i<40;i++)lots.add(new Monster(200+i,16,1,90000,100));
        // Толстый моб места: здоровья и опыта вчетверо больше — за то же время то же самое.
        var fat=new HuntSpot("Великаны",60000);lots.add(new Monster(51,15,6400,60000,400));
        var empty=new HuntSpot("Пусто",70000);
        PhantomSpotWeights.refresh(lots,List.of(A,B,C,fat,empty));
        ok(PhantomSpotWeights.usual(A,15)==1600 && PhantomSpotWeights.usual(fat,15)==1600,"обычный моб места: "+PhantomSpotWeights.usual(A,15)+" "+PhantomSpotWeights.usual(fat,15));
        ok(PhantomSpotWeights.usual(empty,15)==0,"не знаем — не судим");
        ok(PhantomSpotWeights.usual(A,12)==1600 && Math.round(PhantomSpotWeights.usual(A,20))==976 && PhantomSpotWeights.usual(A,24)==0,"слабые мобы дают меньше, совсем слабые — ничего");
        PhantomSpotWeights.refresh(List.of(new Monster(999,40,5,99999,100)),List.of(A,B,C));
        ok(PhantomSpotWeights.usual(A,15)==1600,"всех перебили — помнит прошлое");
        var near=new HuntSpot("Ещё один вход",1900);
        var trap=new HuntSpot("Стая",20000);trap.deadly=true;
        var costly=new HuntSpot("Дорого",30000);costly.costly=true;
        var closed=new HuntSpot("Закрыто",40000);closed.unsafe=true;
        var far=new HuntSpot("Старшие",50000);far.level=24;
        var data=HuntSpotData.getInstance();
        data.spots=List.of(A,near,trap,costly,closed,far,B);

        // Группа пешек бьёт на каждом респауне. Разовая доля опыта не спасает плохое место.
        Hunter h=fresh();Player p=new Player();p.party=true;
        for(long t=0;t<T;t+=2000){
            p.swing=t%110000==0;
            if(t==110000)p.xp=p.withheld=609;
            ok(!tick(h,p,t),"слишком рано");
        }
        ok(scans==0,"нет полного поиска мест в каждом тике");
        p.swing=false;p.danger=true;
        ok(!tick(h,p,T),"сопартийца бьют");
        p.danger=false;
        ok(tick(h,p,T+2000) && h.spot==B && p.party,"лидер перевёл целую группу из руин");
        stay(h,p,T+4000,3*T+2000,"пауза на новом месте");
        ok(scans==1,"ранняя повторная попытка");
        ok(!tick(h,p,3*T+2000) && scans==2,"назад и в соседний вход нельзя");
        data.spots=List.of(A,near,B,C);
        stay(h,p,3*T+4000,3*T+62000,"без поиска каждую секунду");
        ok(scans==2 && tick(h,p,3*T+62000) && h.spot==C,"нашлось третье место");
        ok(h.pace.previous(3*T+63000)==B && h.pace.previous(3*T+62000+1200000)==null,"забывает пустое место");

        // Даже при замедлении мира получена полная награда за обычного моба.
        h=fresh();p=new Player();stay(h,p,0,T,"до границы");p.xp=800;p.withheld=800;
        stay(h,p,T,2*T,"порог включительно");ok(tick(h,p,2*T),"затем перестал зарабатывать");
        h=fresh();p=new Player();stay(h,p,0,T,"на месте");
        d._disputes.put(1,1L);stay(h,p,T,T+120000,"разговор между шагами спора");
        d._disputes.clear();d._stealing.put(1,1L);stay(h,p,T+120000,T+132000,"отжимает моба");
        d._stealing.clear();stay(h,p,T+132000,2*T+132000,"счёт после спора с нуля");
        ok(tick(h,p,2*T+132000),"спор закончен");
        h=fresh();p=new Player();
        for(long t=0;t<T;t+=2000)if(t%110000<96000)ok(!tick(h,p,t),"занятые тактикой секунды в простой не входят");
        boolean escaped=false;
        for(long t=T;t<2*T;t+=2000)if(t%110000<96000 && tick(h,p,t)){escaped=true;break;}
        ok(escaped,"каждая волна спойла не должна начинать отсчёт заново");
        h=fresh();p=new Player();h.order=29;
        stay(h,p,0,T+58000,"разброс");ok(tick(h,p,T+58000),"последний в минуте");

        h=fresh();p=new Player();stay(h,p,0,T,"до дороги");
        h.walkBackUntil=T+60000;stay(h,p,T,T+60000,"в пути");h.walkBackUntil=0;
        stay(h,p,T+60000,2*T+60000,"после пути");
        h.spotSince=2*T+60000;stay(h,p,h.spotSince,3*T+60000,"тот же спот после города");
        stay(h,p,4*T,5*T,"перерыв между наблюдениями");
        p.party=true;stay(h,p,5*T,6*T,"собрал группу");
        h.phase=Phase.PARTY;stay(h,p,6*T,8*T,"ведомый");
        h.phase=Phase.HUNT;h.guest=true;stay(h,p,8*T,10*T,"гость");
        h.guest=false;h.earnSpot=A;stay(h,p,10*T,12*T,"зарабатывает на дорогу");

        locked(v->{v.party=true;v.mate=new Player();v.mate.casting=true;});
        locked(v->{v.party=true;v.mate=new Player();v.mate.dead=true;});
        locked(v->{v.party=true;v.human=true;});locked(v->{v.party=true;v.follower=true;});
        locked(v->v.waiting=true);locked(v->v.leadAway=true);locked(v->v.trip=true);
        locked(v->v.event=true);locked(v->v.talk=true);locked(v->v.quest=true);
        locked(v->v.capped=true);locked(v->v.xp=9999999);locked(v->v.instance=123);
        locked(v->v.child=true);locked(v->v.fighting=true);locked(v->v.swing=true);
        locked(v->v.casting=true);locked(v->v.sitting=true);locked(v->v.x=3000);
        locked(v->v.level=24); // смерти увели на слабых мобов: опыта за них и не положено, гонять по таким же за деньги незачем

        // Везде теснее или так же — остаётся; где-то просторнее, пусть и там не хватает, — уезжает.
        data.spots=List.of(A,B);A.others=9;B.others=20;locked(v->{});B.others=9;locked(v->{});
        B.others=6;h=fresh();p=new Player();stay(h,p,0,T,"тесно");ok(tick(h,p,T) && h.spot==B,"там свободнее");
        A.others=0;B.others=2;h=fresh();p=new Player();stay(h,p,0,T,"просторно");ok(tick(h,p,T) && h.spot==B,"мобов хватает и там, а здесь опыта нет");
        B.others=0;

        data.spots=List.of(A,near,B,C);
        // Набрал по квесту — сперва сдать: с нового места NPC может оказаться в другом краю. Сдал или не взяли — уезжает.
        h=fresh();p=new Player();p.pack=true;int before=moves;stay(h,p,0,T,"с трофеями");ok(tick(h,p,T) && towns==1 && moves==before && h.spot==A,"в город, а не на другое место");
        p.pack=false;h.phase=Phase.HUNT;h.spotSince=T+2000;stay(h,p,T+2000,2*T+2000,"вернулся");ok(tick(h,p,2*T+2000) && towns==1 && moves==before+1,"теперь уехал");
        // Малое место: за мобом выскакивает за край каждые полторы минуты. Счёт стоит, а не начинается заново.
        h=fresh();p=new Player();boolean gone=false;
        for(long t=0;t<2*T && !gone;t+=2000){p.x=t%90000<10000?3000:0;gone=tick(h,p,t);ok(!gone || t>=T,"рано "+t);}
        ok(gone,"край места не обнуляет счёт");
        // Ушёл надолго — с начала.
        h=fresh();p=new Player();stay(h,p,0,T-4000,"почти");p.x=3000;stay(h,p,T-4000,T+70000,"ушёл");p.x=0;stay(h,p,T+70000,2*T+70000,"заново");
        PhantomHuntersConfig.HUNTER_SPOT_LOAD=false;locked(v->{});
        PhantomHuntersConfig.HUNTER_SPOT_LOAD=true;

        A.region="TalkingIsland";A.level=A.min=A.max=5;
        B.level=B.min=B.max=5;
        C.region="TalkingIsland";C.level=C.min=C.max=5;
        h=fresh();p=new Player();p.level=5;
        stay(h,p,0,T,"новичок");ok(tick(h,p,T)&&h.spot==C,"на своей стороне");
        data.spots=List.of(A);locked(v->v.level=5);

        // Старший спот в той же земле остаётся доступным. Граница зависит от медианы, а не от игрока или максимума.
        C.region="DwarvenTerritory";C.level=19;C.max=22;
        ok(C.isStarter(),"место новичка");
        C.level=20;ok(!C.isStarter(),"после порога");
        C.level=C.min=C.max=82;A.level=A.min=A.max=82;data.spots=List.of(A,C);
        h=fresh();p=new Player();p.level=82;
        ok(world.leastLoaded(p,A,s->0,h,T)==C,"мифриловый рудник");
    }
}
"""
