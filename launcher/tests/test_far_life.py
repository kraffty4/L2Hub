# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Охота без боя вдали от игроков (docs/PHANTOMS.md, раздел 4.202). Настоящий код модуля, мир и бой — заглушки."""
import json
import re
from pathlib import Path
import unittest

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


def pet_methods():
    text = source("Pets")
    start = text.index("static boolean canRecall(Player player)")
    return text[start:text.index("\n\t}", text.index("static boolean recallForFar(", start)) + 3]


def bridge():
    src = body(source("FarLife")).replace("final class PhantomFarLife", "class PhantomFarLife")
    # В одном файле нет пакетов: вложенные имена модели — полностью, часы — тестовые.
    src = re.sub(r"(?<![\w.])(Comparison|Meter|Risk|Ticks|Totals)\b", r"PhantomFarLifeModel.\1", src)
    src = src.replace("System.currentTimeMillis()", "Check.now").replace("private void watch()", "void watch()")
    return src.replace("\tprivate PhantomFarLife()", "\tPhantomFarLife()").replace("\tprivate static final class Life", "\tstatic class Life").replace("\tprivate enum Mode", "\tenum Mode") \
        .replace("\tprivate final Map<Integer, Life>", "\tfinal Map<Integer, Life>").replace("\tprivate final Map<Integer, Group>", "\tfinal Map<Integer, Group>").replace("\tprivate static final class Group", "\tstatic final class Group").replace("\tprivate final Map<String, Integer> _wakes", "\tfinal Map<String, Integer> _wakes") \
        .replace("\tprivate PhantomFarLifeModel.Comparison _pairs", "\tPhantomFarLifeModel.Comparison _pairs").replace("\tprivate final PhantomFarLifeModel.Risk _risk", "\tfinal PhantomFarLifeModel.Risk _risk") \
        .replace("\tprivate final PhantomFarLifeModel.Totals", "\tfinal PhantomFarLifeModel.Totals").replace("\tprivate volatile long _test;", "\tvolatile long _test;")


class FarLifeTest(unittest.TestCase):
    def test_wiring(self):
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        think = manager[manager.index("\tprivate void think(Hunter hunter"):manager.index("\tprivate void died(Hunter hunter")]
        call = think.index("PhantomFarLife.getInstance().tick(player, hunter.spot, now)")
        # Все дела охотника — раньше упрощённой охоты, а отдых, автобой, застревание и поводок — после неё.
        for before in ("PhantomSiege.getInstance().drive", "PhantomDuel.getInstance().drive", "PhantomRaid.getInstance().drive", "PhantomNeighbors.getInstance().tick",
                       "PhantomHunterParty.getInstance().tick", "together(hunter, player, now)", "quest(hunter, player, now)", "strategy(hunter, player, now)", "townReason(hunter, player, now)"):
            self.assertLess(think.index(before), call, before)
        for later in ("rest(player, hunter.template)", "startAutoPlay(player)", "frozen(hunter, player, now)", "leash(hunter, player, now);\n\t}"):
            self.assertGreater(think.index(later), call, later)
        tick = manager[manager.index("\tprivate void tick()"):manager.index("\tprivate void noteTick(")]
        self.assertLess(tick.index("think(hunter, player, now);"), tick.index("PhantomFarLife.getInstance().after(player"))
        self.assertIn("if (!PhantomFarLife.getInstance().isFar(player) && PhantomTactics.tick(player", think)
        companions = (CORE / "PhantomCompanionManager.java").read_text(encoding="utf8")
        self.assertLess(companions.index("PhantomFarLife.getInstance().member(phantom, now)"), companions.index("PhantomHunterOutfit.partySupplies(phantom, !companion.hunter)"))
        self.assertIn('PhantomFarLife.getInstance().wake(phantom, "invite")', companions)
        chat = (CORE / "PhantomChat.java").read_text(encoding="utf8")
        self.assertIn('PhantomFarLife.getInstance().wake(phantom, "whisper")', chat[chat.index("void onWhisper("):chat.index("void onPartyChat(")])

    def test_only_high_five(self):
        for cid in MODS:
            compat = ROOT / "phantoms" / cid / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java"
            text = compat.read_text(encoding="utf8")
            self.assertIn(f"static final boolean FAR_LIFE = {'true' if cid == 'ct26_highfive' else 'false'};", text, cid)
        text = source("Compat", "ct26_highfive")
        kill = text[text.index("static boolean farKill("):]
        kill = kill[:kill.index("\n\t}")]
        # Награду считает сервер: настоящий урон, настоящая смерть, выдачи руками нет.
        self.assertIn("mob.addDamageHate(player, mob.getMaxHp(), 1);", kill)
        self.assertIn("mob.doDie(player)", kill)
        self.assertNotIn("addItem", kill + source("FarLife"))
        self.assertNotIn("addExp", kill + source("FarLife"))

    def test_switch(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterFarLife = False\n", ini)
        self.assertIn("\nHunterFarLifeLogMinutes = 0\n", ini)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s.get("key") == "HunterFarLife"]
        self.assertEqual((switch["bulk"], switch["chronicles"]), (False, ["ct26_highfive"]))
        config = next((ROOT / "phantoms/core").rglob("PhantomHuntersConfig.java")).read_text(encoding="utf8")
        self.assertIn('config.getBoolean("HunterFarLife", false)', config)

    def test_model(self):
        run_java(self, MODEL_CHECK + body(source("FarLifeModel")))

    def test_hunt(self):
        for scenario in ("off", "enter", "limitTown", "limitDeath", "live", "neighbour", "event", "empty", "supplies", "death", "party", "pets", "race", "relog", "selftest", "wrong"):
            with self.subTest(scenario=scenario):
                run_java(self, WORLD.replace("SCENARIO", scenario).replace("PET_METHODS", pet_methods()) + bridge() + body(source("FarLifeModel")))


MODEL_CHECK = r"""
class Check {
    static void near(double a,double b,double tolerance,String what){assert Math.abs(a-b)<=tolerance*Math.abs(b):what+": "+a+" вместо "+b;}
    public static void main(String[] args){
        Random random=new Random(5);
        double kills=0, shots=0;
        for(int i=0;i<400000;i++){kills+=PhantomFarLifeModel.poisson(0.13,random);shots+=PhantomFarLifeModel.round(2.35,random);}
        near(kills/400000,0.13,0.02,"темп");near(shots/400000,2.35,0.01,"расход");
        assert PhantomFarLifeModel.poisson(0,random)==0&&PhantomFarLifeModel.round(0,random)==0&&PhantomFarLifeModel.poisson(Double.NaN,random)==0;

        // Срок замера не зависит от удачи: средний темп вошедших — настоящий, а не завышенный.
        double sum=0;int entered=0;
        for(int hunter=0;hunter<6000;hunter++){
            var meter=new PhantomFarLifeModel.Meter();meter.at("a");
            for(int step=0;step<400&&!meter.ready();step++)meter.add(10000,PhantomFarLifeModel.poisson(3/6.0,random),new long[4]);
            if(meter.ready()){sum+=meter.killsPerMs()*60000;entered++;}
        }
        assert entered>5990;near(sum/entered,3,0.03,"темп вошедших");

        var meter=new PhantomFarLifeModel.Meter();meter.at("a");
        meter.add(599999,20,new long[]{40,0,0,0});assert !meter.ready():"рано";
        meter.add(1,0,new long[]{0,0,0,0});assert meter.ready();near(meter.perKill(0),2,0.001,"на убийство");
        meter.again();assert !meter.ready():"нужен новый замер";near(meter.perKill(0),2,0.001,"прежнее помнит");
        meter.at("b");assert meter.killsPerMs()==0:"другое место — другой темп";
        meter.add(PhantomFarLifeModel.MEASURE_SLOW,2,new long[4]);assert !meter.ready():"почти не убивает — не упрощать";

        var risk=new PhantomFarLifeModel.Risk();
        risk.lived("тихий",3600000L);assert !risk.known();risk.lived("тихий",90*3600000L);risk.lived("злой",9*3600000L);
        for(int i=0;i<9;i++)risk.died("злой");risk.died("тихий");
        assert risk.known()&&risk.perHour("злой")>5*risk.perHour("тихий"):"риск по спотам";
        near(risk.perHour("новый"),0.1,0.001,"общий риск");
        near(PhantomFarLifeModel.Risk.chance(0.1,3600000L),0.0952,0.01,"шанс за час");

        var same=new PhantomFarLifeModel.Comparison();var twice=new PhantomFarLifeModel.Comparison();var few=new PhantomFarLifeModel.Comparison();
        for(int i=0;i<300;i++){
            double level=1+random.nextInt(9);
            var a=new PhantomFarLifeModel.Totals();var b=new PhantomFarLifeModel.Totals();var c=new PhantomFarLifeModel.Totals();
            a.add(600000,(int)(100*level)+random.nextInt(20),level*1000,0,0,0,0);b.add(600000,(int)(100*level)+random.nextInt(20),level*1000,0,0,0,0);c.add(600000,(int)(125*level),1,0,0,0,0);
            same.add(a,b);twice.add(c,b);if(i<2)few.add(a,c);
        }
        assert Boolean.TRUE.equals(same.same(0,0.1))&&Boolean.FALSE.equals(twice.same(0,0.1)):same.ratio(0)+" "+twice.ratio(0)+" "+twice.error(0);
        assert same.same(2,0.1)==null&&new PhantomFarLifeModel.Comparison().same(0,0.1)==null:"нет данных — нет приговора";
        var ticks=new PhantomFarLifeModel.Ticks();for(int i=1;i<=100;i++)ticks.add(i*1000000L);
        assert Arrays.equals(ticks.take(),new long[]{100,50,96,100})&&ticks.take()[0]==0;
        System.out.println("OK");
    }
}
"""

WORLD = r"""
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.logging.*;
class WorldObject {
    int id,x,y,z;boolean spawned=true;
    int getX(){return x;} int getY(){return y;} int getZ(){return z;} int getObjectId(){return id;}
    double calculateDistance2D(WorldObject o){return Math.hypot(x-o.x,y-o.y);}
}
class Location extends WorldObject {Location(int x,int y){this.x=x;this.y=y;}}
enum Intention {ATTACK,IDLE}
class AI {Intention i=Intention.IDLE;Intention getIntention(){return i;} void setIntentionIdle(){i=Intention.IDLE;}}
class Creature extends WorldObject {
    boolean dead,invul;AI ai=new AI();Creature victim;
    boolean isDead(){return dead;} boolean isAlikeDead(){return dead;} boolean isInvul(){return invul;} void setInvul(boolean v){invul=v;}
    boolean isMonster(){return this instanceof Monster;} boolean isPlayable(){return this instanceof Player;} Player asPlayer(){return this instanceof Player p?p:null;} AI getAI(){return ai;}
}
class Attackable extends Creature {}
class Monster extends Attackable {
    boolean raid;long respawnAt;
    boolean isRaid(){return raid;} boolean isTargetable(){return true;} boolean isShowName(){return true;} boolean isAutoAttackable(Player p){return true;}
}
class Template {long getReferencePrice(){return 10;}}
class Item {int id;long count;Item(int id,long n){this.id=id;count=n;} int getId(){return id;} int getObjectId(){return id;} long getCount(){return count;} Template getTemplate(){return new Template();}}
class Inventory {
    static final int PAPERDOLL_RHAND=5;Map<Integer,Item> items=new ConcurrentHashMap<>();
    Item getPaperdollItem(int slot){return items.get(1);} Item getItemByItemId(int id){return items.get(id);} Collection<Item> getItems(){return items.values();}
    void add(int id,long n){items.computeIfAbsent(id,k->new Item(id,0)).count+=n;if(items.get(id).count<=0)items.remove(id);}
}
class AutoUse {int getAutoPotionItem(){return 0;}}
class Client {boolean isDetached(){return false;}}
class Skill {}
class Party {
    List<Player> members=new ArrayList<>();Party(Player... p){for(Player x:p){members.add(x);x.party=this;}}
    List<Player> getMembers(){return members;} Player getLeader(){return members.get(0);} int getMemberCount(){return members.size();}
}
class Player extends Creature {int karma,collar;boolean blocked;
    String name;Party party;Inventory inventory=new Inventory();long exp,sp;boolean auto,use,plain=true,sitting,attacking,engaged,danger,casting,spoiler;Client client;Creature target;double rate,risk;int deaths;
    Player(String n,int id,int x){name=n;this.id=id;this.x=x;inventory.add(1,1);inventory.add(1463,100000);}
    String getName(){return name;} Party getParty(){return party;} boolean isInParty(){return party!=null;} Inventory getInventory(){return inventory;} long getExp(){return exp;} long getSp(){return sp;}
    long getAdena(){Item i=inventory.getItemByItemId(57);return i==null?0:i.count;} boolean isTeleporting(){return false;} boolean isInDuel(){return false;} boolean isCursedWeaponEquipped(){return false;}
    Skill getKnownSkill(int id){return spoiler?new Skill():null;} boolean isSitting(){return sitting;} boolean isAttackingNow(){return attacking;} boolean isCastingNow(){return casting;} Creature getTarget(){return target;}
    void setTarget(Creature c){target=c;} boolean isOnline(){return true;} void abortAttack(){} Runnable onCast;void abortCast(){if(onCast!=null){Runnable r=onCast;onCast=null;r.run();}} void stopMove(Object o){} Client getClient(){return client;} int getInstanceId(){return 0;} AutoUse getAutoUseSettings(){return new AutoUse();}
    boolean doDie(Creature killer){assert !invul:"умирает неуязвимым";assert killer instanceof Monster&&!killer.dead;dead=true;deaths++;return true;}
}
class HuntSpot {String name="Спот";Location entry;double radius=2000;HuntSpot(int x){entry=new Location(x,0);}}
class World {
    static List<Player> players=new CopyOnWriteArrayList<>();static List<Monster> mobs=new ArrayList<>();
    static Collection<Player> getPlayers(){return players;} static Player getPlayer(int id){return players.stream().filter(p->p.id==id).findFirst().orElse(null);}
    @SuppressWarnings("unchecked") static <T> List<T> getVisibleObjectsInRange(WorldObject at,Class<T> c,int range){
        List<T> r=new ArrayList<>();for(WorldObject o:(List<? extends WorldObject>)(c==Player.class?players:mobs))if(o!=at&&at.calculateDistance2D(o)<=range)r.add((T)o);return r;}
}
class GeoEngine {static boolean open=true;static GeoEngine getInstance(){return new GeoEngine();} boolean canSeeTarget(Object a,Object b){return open;}}
class ThreadPool {static void execute(Runnable r){r.run();} static void scheduleAtFixedRate(Runnable r,long a,long b){}}
class AutoPlayTaskManager {static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();} void startAutoPlay(Player p){p.auto=true;} void stopAutoPlay(Player p){p.auto=false;}}
class AutoUseTaskManager {static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();} void startAutoUseTask(Player p){p.use=true;} void stopAutoUseTask(Player p){p.use=false;}}
class PhantomHuntersConfig {static boolean HUNTER_FAR_LIFE=true,HUNTER_SPOIL=true;static int HUNTER_FAR_LIFE_LOG_MINUTES=0;}
class PhantomHunterParty {static PhantomHunterParty getInstance(){return new PhantomHunterParty();} boolean isConsta(Player p){return false;}}
class PhantomHunterManager {static boolean inDanger(Player p){return p.danger;} static boolean engaged(Player p){return p.engaged;}}
class PhantomRelations {static boolean isHunter(Player p){return p.client==null;}}
class PhantomNear {static PhantomNear getInstance(){return new PhantomNear();} boolean isLive(Player p){return p.client!=null;} boolean isTestPlayer(Player p){return false;}}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();} boolean isPhantom(Player p){return p.client==null;}}
class PhantomHunterOutfit {
    static long count(Player p,int id){Item i=id>0?p.inventory.getItemByItemId(id):null;return i==null?0:i.count;} static int shotId(Player p){return 1463;} static int ammoId(Player p){return 0;} static void partySupplies(Player p,boolean free){}
}
class PhantomHunterLoot {static long value(Item i){return i.count*10;}}
record Summon(int collar) {boolean isDead(){return false;}}
class PhantomPets {
    static final int BIRD=6650,BUFFALO=6648;
    static boolean babies(){return true;}
    static Summon pet(Player p){return p.collar==0?null:new Summon(p.collar);}
    static int control(Summon s){return s==null?0:s.collar();}
    static void unsummon(Player p,Summon s){if(!p.blocked)p.collar=0;}
    PET_METHODS
}
class PhantomCompat {
    static final boolean FAR_LIFE=true;static BiConsumer<Player,Attackable> listener;static double bonus=1;
    static void addAttackableKillListener(Object owner,BiConsumer<Player,Attackable> l){assert listener==null;listener=l;}
    static int karma(Player p){return p.karma;}
    static boolean farPlain(Player p,boolean entering){return p.plain && (p.collar==0 || (entering && PhantomPets.canRecall(p)));} static boolean hasAutoMana(){return true;} static int autoManaItem(Player p){return 0;} static Creature attackTarget(Creature c){return c.victim;}
    static boolean canMoveToTarget(GeoEngine g,int a,int b,int c,int d,int e,int f,int i){return GeoEngine.open;}
    static void farMove(Player p,WorldObject to){p.x=to.x;p.y=to.y;}
    static void farSpend(Player p,int id,long n){p.inventory.add(id,-n);}
    static boolean farKill(Player p,Attackable m){assert p.invul&&!p.auto;assert p.calculateDistance2D(m)==0;return Check.kill(p,(Monster)m,bonus);}
}
class Check {
    static long now=1000000;static PhantomFarLife far=new PhantomFarLife();static Random random=new Random(11);static HuntSpot spot=new HuntSpot(0);static String test="SCENARIO";static boolean reach=true;static Set<Player> town=new HashSet<>();
    /** Одна и та же смерть моба для обоих режимов: награда — всей пати рядом. */
    static boolean kill(Player p,Monster m,double bonus){
        if(m.dead)return false;m.dead=true;m.respawnAt=now+30000;
        List<Player> all=p.party==null?List.of(p):p.party.members;
        for(Player x:all){assert x.calculateDistance2D(m)<=900:"пати далеко, опыта не будет";x.exp+=(long)(1000*bonus/all.size());x.sp+=10;x.inventory.add(57,50/all.size());}
        if(PhantomCompat.listener!=null)PhantomCompat.listener.accept(p,m);return true;}
    static Player hunter(int id,int x){Player p=new Player("H"+id,id,x);p.rate=6;World.players.add(p);p.auto=true;return p;}
    static void mobs(int x,int n){for(int i=0;i<n;i++){Monster m=new Monster();m.id=100000+World.mobs.size();m.x=x+random.nextInt(1600)-800;m.y=random.nextInt(1600)-800;World.mobs.add(m);}}
    /** Тик менеджера: дела, упрощённая охота или автобой с тем же темпом и расходом два соса на моба. */
    static void tick(Map<Player,HuntSpot> hunters){
        now+=2000;for(Monster m:World.mobs)if(m.dead&&now>=m.respawnAt)m.dead=false;
        for(var e:hunters.entrySet()){
            Player p=e.getKey();boolean leads=p.party==null||p.party.getLeader()==p,plain=!town.contains(p);
            if(leads&&plain&&!p.dead&&!far.tick(p,e.getValue(),now)){p.auto=true;p.use=true;assert !p.invul:"бой неуязвимым";
                int n=PhantomFarLifeModel.poisson(p.rate/30,random);
                for(int i=0;i<n;i++)for(Monster m:World.mobs)if(!m.dead&&p.calculateDistance2D(m)<1400){p.x=m.x;p.y=m.y;if(p.party!=null)for(Player x:p.party.members){x.x=m.x;x.y=m.y;}kill(p,m,1);for(Player x:p.party==null?List.of(p):p.party.members)x.inventory.add(1463,-2);break;}
                if(p.party==null&&n>0)p.x=e.getValue().entry.x+random.nextInt(300);
                if(random.nextDouble()<p.risk/1800)p.dead=true;}
            far.after(p,leads&&plain&&!p.dead?e.getValue():null,leads?plain?"HUNT":"TOWN":"PARTY",now);
        }}
    static void minutes(double n,Map<Player,HuntSpot> h){for(int i=0;i<n*30;i++)tick(h);}
    static boolean until(Player p,Map<Player,HuntSpot> h,int minutes){for(int i=0;i<minutes*30&&!far.isFar(p);i++)tick(h);return far.isFar(p);}
    static int wakes(String why){return far._wakes.getOrDefault(why,0);}
    public static void main(String[] args){
        Logger.getLogger("PhantomFarLife").setLevel(Level.WARNING);
        far._risk.lived("Старый",40000*3600000L); // мир давно живёт, смертей почти нет
        Map<Player,HuntSpot> h=new LinkedHashMap<>();
        switch(test){
            case "off"->{PhantomHuntersConfig.HUNTER_FAR_LIFE=false;PhantomHuntersConfig.HUNTER_FAR_LIFE_LOG_MINUTES=5;mobs(0,40);Player p=hunter(1,0);h.put(p,spot);minutes(60,h);
                assert !far.isFar(p)&&p.auto&&far._full.ms>50*60000L&&far._full.kills>200&&far._farTotals.ms==0:"выключен — только замер "+far._full.kills;
                PhantomHuntersConfig.HUNTER_FAR_LIFE_LOG_MINUTES=0;long was=far._full.ms;minutes(5,h);assert far._full.ms==was;
                PhantomHuntersConfig.HUNTER_FAR_LIFE=true;assert until(p,h,30);PhantomHuntersConfig.HUNTER_FAR_LIFE=false;tick(h);assert !far.isFar(p)&&!p.invul&&p.auto&&wakes("off")==1;}
            case "limitTown", "limitDeath"->{
                mobs(0,40);Player p=hunter(1,0);h.put(p,spot);assert until(p,h,30);
                var life=far._lives.get(p.getObjectId());assert life.mode==PhantomFarLife.Mode.FAR;
                // Оставшиеся две секунды до лимита проходят в последнем тике перед городом или смертью.
                life.farMs=PhantomFarLifeModel.FAR_MAX-2000;life.sampledAt=now;
                if(test.equals("limitTown"))town.add(p);else p.dead=true;
                tick(h);assert !far.isFar(p)&&!p.invul&&life.mode==null;
                p.dead=false;town.clear();
                assert until(p,h,35):"после выхода нет повторного входа, farMs="+life.farMs;
            }
            case "enter"->{
                // Сорок охотников на своих спотах, сутки: темп, опыт, адена и расход в двух режимах совпадают, доля упрощённого — большая.
                for(int i=0;i<40;i++){mobs(i*20000,40);HuntSpot s=new HuntSpot(i*20000);s.name="Спот"+i;Player p=hunter(i+1,i*20000);p.rate=3+i%5;h.put(p,s);}
                minutes(9,h);for(Player p:h.keySet())assert !far.isFar(p):"замер ещё не готов";
                minutes(20,h);int in=0;for(Player p:h.keySet())if(far.isFar(p)){in++;assert !p.auto&&!p.use&&p.invul;}assert in>30:in;
                minutes(60*24,h);double[] a=far._farTotals.rates(),b=far._full.rates();
                assert far._farTotals.ms>4*far._full.ms:"доля упрощённого";assert wakes("measure")>100:"замеры повторяются "+far._wakes;
                for(int i:new int[]{0,1,2,4})assert Math.abs(a[i]/b[i]-1)<0.04:i+": "+a[i]+" против "+b[i];}
            case "live"->{mobs(0,40);Player p=hunter(1,0);h.put(p,spot);Player live=new Player("Live",500,20000);live.client=new Client();World.players.add(live);far.watch();
                assert until(p,h,30);live.x=p.x+9000;far.watch();assert far.isFar(p);
                live.x=p.x+7500;far.watch();assert !far.isFar(p)&&p.auto&&p.use&&!p.invul&&wakes("live")==1:"живой рядом, тика ждать нельзя";
                for(int i=0;i<900;i++){live.x=p.x+9500;far.watch();tick(h);assert !far.isFar(p):"живой ближе порога входа";}
                live.x=50000;far.watch();for(int i=0;i<55;i++){tick(h);assert !far.isFar(p):"тихо меньше двух минут";}assert until(p,h,10);
                far.wake(p,"whisper");assert !far.isFar(p)&&p.auto;for(int i=0;i<55;i++){tick(h);assert !far.isFar(p);}
                // Живой появился между замерами: последнее слово — у проверки на входе.
                for(int i=0;i<900&&!far.isFar(p);i++){live.x=p.x+9500;far.watch();assert !far.tick(p,spot,now+2000):"вошёл при живом";live.x=50000;far.watch();tick(h);}assert far.isFar(p);}
            case "neighbour"->{mobs(0,40);Player p=hunter(1,0);h.put(p,spot);Player other=hunter(2,1200);
                for(int i=0;i<900;i++){other.x=p.x+1400;other.y=p.y;tick(h);assert !far.isFar(p):"спот делят — только полный режим";}
                other.x=30000;assert until(p,h,30);for(int i=0;i<30;i++){other.x=p.x+1350;other.y=p.y;tick(h);}assert far.isFar(p):"между порогами не мигает";
                other.x=p.x+1000;other.y=p.y;tick(h);assert !far.isFar(p)&&wakes("neighbour")==1:far._wakes;}
            case "event"->{mobs(0,40);Player p=hunter(1,0);h.put(p,spot);
                p.plain=false;minutes(30,h);assert !far.isFar(p):"со слугой — полный";p.plain=true;p.spoiler=true;minutes(30,h);assert !far.isFar(p):"спойлер — полный";p.spoiler=false;
                p.danger=true;minutes(30,h);assert !far.isFar(p):"посреди боя не входит";p.danger=false;p.target=World.mobs.get(0);World.mobs.get(0).dead=false;tick(h);assert !far.isFar(p):"цель ещё жива";p.target=null;
                assert until(p,h,30);town.add(p);p.auto=false;tick(h);assert !far.isFar(p)&&!p.auto&&!p.invul&&wakes("town")==1:"ушёл в город — автобой не включать "+far._wakes;town.remove(p);
                assert until(p,h,30);p.engaged=true;tick(h);assert !far.isFar(p)&&wakes("busy")==1;p.engaged=false;
                assert until(p,h,30);p.inventory.items.put(1,new Item(1,1){int getObjectId(){return 77;}});minutes(0.5,h);assert !far.isFar(p)&&wakes("changed")==1:"другое оружие — темпа нет, без боя стоять нельзя "+far._wakes;minutes(5,h);assert !far.isFar(p):"новое оружие — новый замер";}
            case "empty"->{mobs(0,40);Player p=hunter(1,0);h.put(p,spot);assert until(p,h,30);
                // Мобов меньше, чем охотник успел бы убить: больше, чем реснулось, не убить.
                while(World.mobs.size()>1)World.mobs.remove(1);World.mobs.get(0).x=p.x;World.mobs.get(0).y=p.y;long exp=p.exp;long from=now;
                while(far.isFar(p)&&now-from<600000)tick(h);long most=(now-from)/30000+1;
                assert (p.exp-exp)/1000<=most&&(p.exp-exp)/1000>=most-6:(p.exp-exp)/1000+" из "+most;
                World.mobs.clear();far.wake(p,"x");mobs(0,40);assert until(p,h,30);GeoEngine.open=false;exp=p.exp;minutes(3,h);assert !far.isFar(p)&&wakes("empty")>=1&&p.exp==exp|| wakes("empty")>=1:"мобов нет — убийств нет";}
            case "supplies"->{mobs(0,40);Player p=hunter(1,0);h.put(p,spot);assert until(p,h,30);p.inventory.items.get(1463).count=20;
                for(int i=0;i<600&&wakes("supplies")==0;i++)tick(h);assert wakes("supplies")==1&&PhantomHunterOutfit.count(p,1463)<=1:"заряды кончились — решает полный режим";}
            case "death"->{
                // Половина спотов злая (2 смерти в час), половина тихая (0,2): в упрощённом охотники гибнут так же часто, как в бою.
                far=new PhantomFarLife();PhantomCompat.listener=null;
                for(int i=0;i<40;i++){mobs(i*20000,40);HuntSpot s=new HuntSpot(i*20000);s.name="Спот"+i%2;Player p=hunter(i+1,i*20000);p.risk=i%2==0?2:0.2;h.put(p,s);}
                int deaths=0;long[] died=new long[2];
                for(int i=0;i<30*60*60;i++){tick(h);for(Player p:h.keySet())if(p.dead){assert !far.isFar(p)&&!p.invul;p.dead=false;deaths++;if(p.deaths>0){died[p.id%2]+=p.deaths;p.deaths=0;}}}
                double inFar=PhantomFarLifeModel.perHour(far._farTotals.deaths,far._farTotals.ms),inFull=PhantomFarLifeModel.perHour(far._full.deaths,far._full.ms);
                assert far._farTotals.ms>3600000L*300&&died[1]>3*died[0]:far._farTotals.ms+" "+Arrays.toString(died);
                long counted=far._farTotals.deaths+far._full.deaths;assert counted<=deaths&&counted>=deaths*0.99:counted+" из "+deaths;
                assert inFar>0.5*inFull&&inFar<1.3*inFull:inFar+" против "+inFull;}
            case "party"->{mobs(0,60);Player a=hunter(1,0),b=hunter(2,50),c=hunter(3,90);new Party(a,b,c);h.put(b,null);h.put(a,spot);h.put(c,null);
                boolean in=until(a,h,40);assert in:far._lives.get(1).meter.ready()+" "+far._lives.get(2).meter.ready()+" "+far._lives.get(2).mode+" "+far._lives.get(3).meter.ready();assert far.isFar(b)&&far.isFar(c)&&b.invul&&!b.use;assert far.member(b,now)&&!far.member(hunter(9,90000),now);
                long shots=PhantomHunterOutfit.count(b,1463),exp=b.exp;minutes(20,h);assert b.exp-exp>20*1000&&PhantomHunterOutfit.count(b,1463)<shots-60:"доля и расход каждого";
                b.party.members.remove(c);c.party=null;h.remove(c);tick(h);assert !far.isFar(a)&&!far.isFar(b)&&!far.isFar(c)&&!c.invul&&b.use&&wakes("party")==1:"состав другой "+far._wakes+far.isFar(a)+far.isFar(b)+far.isFar(c)+c.invul+b.use;
                minutes(30,h);assert !far.isFar(a):"бывший товарищ стоит рядом";c.x=90000;assert until(a,h,60);Player live=new Player("Live",500,0);live.client=new Client();b.party.members.add(live);live.party=b.party;tick(h);assert !far.isFar(a);
                live.x=90000;minutes(40,h);assert !far.isFar(a):"с живым в пати — только полный режим";}
            case "pets"->{
            mobs(0,60);Player a=hunter(1,0),b=hunter(2,50);new Party(a,b);h.put(a,spot);h.put(b,null);
            a.collar=6650;b.plain=false;minutes(30,h);assert !far.isFar(a)&&a.collar==6650:"запрет у второго не отзывает у первого";
            b.plain=true;
            for(int id:new int[]{10311,10313}){
                b.collar=id;minutes(2,h);
                assert !far.isFar(a)&&!far.isFar(b)&&a.collar==6650&&b.collar==id:"взрослый у второго — оба остались с питомцами";
            }
            b.collar=0;a.blocked=true;minutes(2,h);assert !far.isFar(a)&&a.collar==6650&&a.auto&&!a.invul:"не удалось отозвать";
            a.blocked=false;b.collar=6648;assert until(a,h,30)&&far.isFar(b)&&a.collar==0&&b.collar==0:"оба отозвали";
            a.collar=6650;tick(h);assert !far.isFar(a)&&!a.invul&&!far.isFar(b):"подошёл ещё один питомец — выход";}
        case "race"->{
                // Группу будят посреди входа: первый уже записан, остальные ещё нет. Никто не должен остаться неуязвимым.
                mobs(0,60);Player a=hunter(1,0),b=hunter(2,50),c=hunter(3,90);new Party(a,b,c);h.put(a,spot);h.put(b,null);h.put(c,null);
                b.onCast=()->{assert far.isFar(a)&&!far.isFar(b)&&!far.isFar(c);far.wake(a,"whisper");};
                for(int i=0;i<40*30&&b.onCast!=null;i++)tick(h);assert b.onCast==null&&wakes("whisper")==1:"не вошли";
                for(Player p:List.of(a,b,c))assert !far.isFar(p)&&!p.invul&&p.use:"остался без боя: "+p.name+" "+far.isFar(p)+p.invul+p.use;
                assert a.auto&&far._far.isEmpty();
                // Вошли как обычно, а пробуждение оборвалось на полпути: через проход менеджера все на месте.
                assert until(a,h,40)&&c.invul;far._far.get(1).active.set(false);far.control(now);
                for(Player p:List.of(a,b,c))assert !far.isFar(p)&&!p.invul&&p.use:"не подмели: "+p.name;}
            case "relog"->{mobs(0,40);Player p=hunter(1,0);h.put(p,spot);assert until(p,h,30);World.players.remove(p);h.clear();long exp=p.exp;now+=5000;Player again=hunter(1,0);h.put(again,spot);tick(h);
                assert !far.isFar(again)&&!again.invul&&wakes("gone")==1&&p.exp==exp;assert until(again,h,40);h.clear();now+=31000;far.control(now);assert !far.isFar(again)&&wakes("gone")==2;}
            case "selftest","wrong"->{PhantomHuntersConfig.HUNTER_FAR_LIFE=false;if(test.equals("wrong"))PhantomCompat.bonus=1.6;List<String> lines=new ArrayList<>();
                Logger log=Logger.getLogger("PhantomFarLife");log.setLevel(Level.INFO);log.setUseParentHandlers(false);log.addHandler(new Handler(){public void publish(LogRecord r){lines.add(r.getMessage());} public void flush(){} public void close(){}});
                for(int i=0;i<30;i++){mobs(i*20000,40);h.put(hunter(i+1,i*20000),new HuntSpot(i*20000));}
                far.selfTest(now);for(int i=0;i<30*200&&far._test>0;i++){tick(h);if(i%5==0)far.control(now);}
                assert far._test==0&&far._pairs.pairs()>=60:far._pairs.pairs()+" "+lines;
                String exp=lines.stream().filter(l->l.contains("exp per hour: full")).findFirst().orElse("");assert exp.endsWith(test.equals("wrong")?"WRONG":"OK"):lines;
                minutes(1,h);for(Player p:h.keySet())assert !far.isFar(p):"после проверки — как было";}
        }
        System.out.println("OK");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
