# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Рынок услуг. Настоящие разбор фраз, движок, касса и кошелёк High Five; база — маленький SQL в памяти из test_escrow.

Обрыв перед каждым обращением к базе и после него, всех видов: у заказчика ушло ровно столько, сколько пришло исполнителю.
"""
import json
from pathlib import Path
import re
import unittest

try:
    from .test_escrow import ENGINE, IMPORTS, WORLD as MONEY_WORLD, body, money, nested
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_escrow import ENGINE, IMPORTS, WORLD as MONEY_WORLD, body, money, nested
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
H5 = "ct26_highfive"


def swap(text, *pairs):
    for old, new in pairs:
        assert text.count(old) == 1, (text.count(old), old)
        text = text.replace(old, new)
    return text


def model():
    return body(source("ServiceModel")) + body(source("ErrandModel")) + body(source("PartyRoles"))


def world():
    """Стенд кассы, где ещё ходят и дерутся."""
    return swap(
        MONEY_WORLD,
        ("static final long MAX_ADENA=100000;", "static final long MAX_ADENA=1000000;"),
        ("class Creature{Player asPlayer(){return null;}}", "class Creature{Player asPlayer(){return null;}int x;int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}double calculateDistance2D(Creature c){return Math.abs(x-c.x);}double calculateDistance2D(Location c){return Math.abs(x-c.getX());}/* как в Mobius: живая ссылка, а не копия */final Creature me=this;final Location at=new Location(0){int getX(){return me.x;}};Location getLocation(){return at;}int getObjectId(){return 0;}}\n" + MOB),
        ("    double calculateDistance2D(Player p){return Math.abs(x-p.x);}int x;boolean isInvisible()", WALKER + "    boolean isInvisible()"),
        ("class Location{final int x;Location(int x){this.x=x;}}", "class Location{final int x;Location(int x){this.x=x;}Location(int x,int y,int z){this.x=x;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}}"),
        ("boolean isSecret(Player p){return false;}}", "boolean isSecret(Player p){return false;}Player getPhantom(PhantomTemplate t){return World.players.values().stream().filter(p->p.name.equals(t.name)).findFirst().orElse(null);}}"),
        ("boolean isInCombat(){return false;}", "boolean isInCombat(){return fight;}"),
        ("List<Player> getMembers(){return members;}}", "List<Player> getMembers(){return members;}boolean containsPlayer(Player p){return members.contains(p);}}"),
    )


def services():
    src = body(source("Services", H5))
    src = swap(src[:src.index("\t// ---------- Самопроверка ----------")] + "}\n", ("final long started", "long started"))
    src = nested(src, "PhantomEscrow", "Deal", "Share")
    src = nested(src, "PhantomErrandModel", "Reply", "Word")
    src = nested(src, "PhantomServiceModel", "Ask", "End", "Kind")
    src = nested(src, "PhantomReputeModel", "Outcome").replace("PhantomReputeModel.PhantomServiceModel.Kind", "PhantomReputeModel.Kind")
    src = nested(src, "PhantomCompanionManager", "Mode")
    src = nested(src, "HuntSpotData", "HuntSpot")
    # Перезапуск сервера в тесте — чистые статические поля.
    return re.sub(r"\bprivate (static|enum|record)", r"\1", src).replace("public final class", "class")


class ServicesTest(unittest.TestCase):
    def test_words(self):
        run_java(self, "import java.util.function.*;\n" + WORDS + model())

    def test_every_break(self):
        run_java(self, IMPORTS + "import java.io.File;\nimport java.nio.charset.StandardCharsets;\nimport java.nio.file.Files;\nimport java.util.concurrent.atomic.*;\n"
                 + SERVICES + ENGINE + world() + PEOPLE + money() + services() + model())

    def test_wiring(self):
        companion, chat, manager = source("CompanionManager"), source("Chat"), source("HunterManager")
        # Счёт сделанного — раньше догонялки: иначе заказчика, улетевшего самого, проводник сначала догонит.
        self.assertLess(companion.index("PhantomServices.tick(phantom, owner, now)"), companion.index("// В «паровозике» впереди идёт охотник"))
        # Ведёт, только когда драться не с кем.
        self.assertLess(companion.index("chooseEnemy(companion, phantom, profession ? owner : anchor)"), companion.index("PhantomServices.lead(phantom, owner, now)"))
        self.assertLess(chat.index("PhantomServices.onWhisper("), chat.index("final List<Order> asked = PhantomOrders.parse(text);"))
        self.assertLess(manager.index("PhantomServices.control(now)"), manager.index("\n\t\tif (_wanted)\n"))
        self.assertIn("PhantomServices.onShout(", source("TownChat"))
        self.assertIn("PhantomServices.onShout(", source("ChatFlow"))
        # Деньги — только через кассу.
        self.assertNotRegex(source("Services", H5), r"addAdena|reduceAdena|addItem|destroyItem|Connection")

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "services"]
        self.assertEqual((switch["key"], switch["file"], switch["bulk"], switch["chronicles"]), ("HunterServices", "PhantomHunters.ini", False, [H5]))
        self.assertTrue(any("services" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        self.assertIn("\nHunterServices = False\n", ini)
        self.assertIn('config.getBoolean("HunterServices", false)', config)

    def test_lines_have_english(self):
        src, speech, text = source("Services", H5), source("Speech"), source("Text")
        src = src[:src.index("// ---------- Самопроверка ----------")]
        lines = {line for row in src.splitlines() if re.search(r"\bsay\(|\breturn \"|\? null : \"|\? \"", row) and "LOGGER" not in row for line in re.findall(r'"([^"]*[а-яё][^"]*)"', row)}
        lines = {line for line in lines if not re.search(r"^ (?:мин|аден, ты )|^ мин: |^он нанял|^ведёшь|^бафаешь|^качаешь|^ходишь|^охраняешь|^помогаешь|^ты нанял|^ аден, он ", line)}
        self.assertGreater(len(lines), 45)
        for line in sorted(lines):
            pair = re.search(r'EN\.put\("' + re.escape(line) + r'", "((?:[^"\\]|\\.)*)"\)', speech)
            self.assertIsNotNone(pair, line)
            self.assertEqual(sorted(re.findall(r"%(?:\d\$)?s|%%", pair[1])), sorted(re.findall(r"%(?:\d\$)?s|%%", line)), line)
        for line in re.findall(r'PhantomText\.tr\("([^"]+)"\)', src):
            self.assertIn(f'EN.put("{line}"', text)


MOB = r"""
class NpcTemplate{final int id,level;final String name,type;NpcTemplate(int id,String name,int level,String type){this.id=id;this.name=name;this.level=level;this.type=type;}int getId(){return id;}String getName(){return name;}int getLevel(){return level;}boolean isType(String t){return type.equals(t);}}
class Monster extends Creature{final int id;final NpcTemplate template;Monster(int id,NpcTemplate t,int x){this.id=id;template=t;this.x=x;}int getObjectId(){return id;}String getName(){return template.name;}NpcTemplate getTemplate(){return template;}}
class NpcData{static final Map<String,NpcTemplate> all=new HashMap<>();static NpcData getInstance(){return new NpcData();}NpcTemplate getTemplateByName(String n){return all.get(n.toLowerCase());}}
"""

# Шаг дороги — сразу до точки, но не дальше шага: проводник доходит за несколько тиков.
WALKER = r"""
    int instance;boolean fight,olympiad,casting,stuck;Creature target;final EffectList effects=new EffectList();EffectList getEffectList(){return effects;}
    void stopMove(Location l){}void setRunning(){}boolean isCastingNow(){return casting;}
    Player getAI(){return this;}void setIntentionMoveTo(Location l){if(!stuck)x+=Math.clamp(l.x-x,-300,300);}
    boolean isInOlympiadMode(){return olympiad;}boolean isOnEvent(){return false;}boolean isInSiege(){return false;}boolean isInDuel(){return false;}
    Creature getTarget(){return target;}boolean isInParty(){return party!=null;}
"""

PEOPLE = r"""
class PhantomHuntersConfig{static boolean HUNTER_SERVICES=true,HUNTER_HIRE_PLAYERS=false;}
class PhantomHunterOutfit{static long spareAdena(Player p){return p.getAdena();}}
class ThreadPool {
    static final Deque<Runnable> tasks=new ArrayDeque<>();
    static void execute(Runnable r){tasks.add(r);}static void schedule(Runnable r,long delay){tasks.add(r);}static void drain(){while(!tasks.isEmpty())tasks.poll().run();}
}
class Rnd{static int get(int a,int b){return a;}}
class Containers{static final Containers G=new Containers();static Consumer<Object> on;static Containers Global(){return G;}void addListener(ConsumerEventListener l){on=l.c;}}
enum EventType{ON_CREATURE_DEATH}
record OnCreatureDeath(Creature getAttacker,Creature getTarget){}
class ConsumerEventListener{final Consumer<Object> c;@SuppressWarnings("unchecked") ConsumerEventListener(Object at,EventType t,Consumer<OnCreatureDeath> c,Object owner){this.c=(Consumer<Object>)(Consumer<?>)c;}}
class PhantomTemplate{final String name;boolean support,hunter=true;String role="DAMAGE",cls="GLADIATOR";PhantomTemplate(String n){name=n;}String getName(){return name;}List<String> getAliases(){return List.of(name.toLowerCase());}boolean isHunter(){return hunter;}}
class PhantomData{static final Map<String,PhantomTemplate> all=new LinkedHashMap<>();static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return all.get(n);}List<PhantomTemplate> getHunters(){return new ArrayList<>(all.values());}}
class PhantomCompanionManager {
    enum Mode{ASSIST,HUNT,STAY,LEAD}
    static final List<String> lines=new ArrayList<>();static final Map<String,Integer> owners=new HashMap<>();static Mode mode;
    static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
    boolean isOwner(Player p,PhantomTemplate t){return Objects.equals(owners.get(t.name),p.getObjectId());}String setMode(Player p,PhantomTemplate t,Mode m){mode=m;return null;}
    void release(PhantomTemplate t,boolean quiet){owners.remove(t.name);}static void whisper(Player from,Player to,String text){lines.add(from.name+": "+text);}
}
class PhantomHunterManager {
    static int free=8;static final Map<Integer,Integer> calls=new HashMap<>();static final Set<Integer> busy=new HashSet<>();static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    boolean isHunter(Player p){return p.pawn;}int slots(Player p){return free;}boolean canAnswer(Player p,Player c){return !busy.contains(p.id)&&!calls.containsKey(p.id)&&!p.isDead();}
    boolean answerCall(Player p,Player c,long now){if(!canAnswer(p,c))return false;calls.put(p.id,c.id);return true;}boolean coming(Player p,Player c){return Objects.equals(calls.get(p.id),c.id);}
    void dismissCall(PhantomTemplate t,Player c){calls.values().remove(c.id);}static boolean raidCall(String s){return s.contains("рб");}
}
class PhantomQuarrels{static boolean foes;static PhantomQuarrels getInstance(){return new PhantomQuarrels();}boolean bars(Player a,Player b){return foes;}}
class SkillRef{final int id;SkillRef(int id){this.id=id;}int getId(){return id;}}
class BuffInfo{final Player from;final int id;BuffInfo(){this(null,0);}BuffInfo(Player from,int id){this.from=from;this.id=id;}Player getEffector(){return from;}SkillRef getSkill(){return new SkillRef(id);}}
class EffectList{final List<BuffInfo> buffs=new ArrayList<>(),dances=new ArrayList<>();List<BuffInfo> getBuffs(){return buffs;}List<BuffInfo> getDances(){return dances;}}
class PhantomRoles{static int rank(PhantomPartyRoles.Part want,PhantomTemplate t){return PhantomPartyRoles.rank(want,t.role,t.cls);}static String seat(PhantomTemplate t){return PhantomPartyRoles.seat(t.role,t.cls);}}
class PhantomSupport{static final List<BuffInfo> buffs=new ArrayList<>();static int ordered;static boolean isSupport(PhantomTemplate t){return t.support;}static boolean can=true;static boolean canBuff(Player p){return can;}static Object knownHeal(Player p){return can?"Heal":null;}static boolean full;static boolean nothingToAdd(Player a,Player b){return full;}static String orderBuff(Player p){ordered++;return "";}static List<BuffInfo> buffsFrom(Player a,Player b){return new ArrayList<>(buffs);}}
class PhantomMarket{static double rateFactor(){return 1;}}
class PhantomReputeModel{enum Kind{CRAFT,TRADE,SERVICE}enum Outcome{DONE,LATE,RETURNED,FAILED,CUSTOMER}}
class PhantomRepute{static final List<String> told=new ArrayList<>();static boolean shuns;static boolean shuns(Player c,Player w,PhantomReputeModel.Kind k){return shuns;}static void failed(PhantomReputeModel.Kind k,int id,String name,Player c,PhantomReputeModel.Outcome o){told.add(name+" "+o+" away");}static List<Player> choose(Player c,Collection<Player> w,PhantomReputeModel.Kind k){final List<Player> l=new ArrayList<>(w);l.sort(Comparator.comparing(p->p.name));return l;}
    static void report(PhantomReputeModel.Kind k,Player w,Player c,PhantomReputeModel.Outcome o,long paid,long usual){told.add(w.name+" "+o+" "+paid);}}
class PhantomSpeech{static boolean en(){return false;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomText{static String tr(String s){return s;}}
class PhantomPath{static boolean road=true;static int asked;static List<Location> find(int x,int y,int z,int tx,int ty,int tz,int reach,int inst,int max){asked++;if(!road)return null;final List<Location> l=new ArrayList<>();for(int i=1;i<=4;i++)l.add(new Location(x+(tx-x)*i/4));return l;}}
class HuntSpotData{static class HuntSpot{final String name;final int level;final Location entry;HuntSpot(String n,int l,int x){name=n;level=l;entry=new Location(x);}}static final List<HuntSpot> spots=new ArrayList<>();static HuntSpotData getInstance(){return new HuntSpotData();}List<HuntSpot> getSpots(){return spots;}}
class TeleportLocation{final String name;final int x;TeleportLocation(String n,int x){name=n;this.x=x;}String getName(){return name;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}}
class TeleportHolder{final List<TeleportLocation> l;TeleportHolder(TeleportLocation... a){l=List.of(a);}List<TeleportLocation> getLocations(){return l;}}
class TeleporterData{static final Map<Integer,Map<String,TeleportHolder>> all=new HashMap<>();static TeleporterData getInstance(){return new TeleporterData();}Map<Integer,Map<String,TeleportHolder>> getAllHolders(){return all;}}
"""

SERVICES = r"""
class Check {
    static final long START=900000;static final int HOUR=3600000;
    static Player boss,hunter,other;static PhantomTemplate mate;static long now;
    static final NpcTemplate CYCLOPS=new NpcTemplate(700,"Cyclops",42,"Monster"),CORE=new NpcTemplate(701,"Core",50,"GrandBoss"),DRAKE=new NpcTemplate(702,"Drake",80,"Monster");

    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomTownSchema.ok=true;PhantomHuntersConfig.HUNTER_SERVICES=true;PhantomPath.road=true;PhantomSupport.buffs.clear();PhantomSupport.can=true;PhantomQuarrels.foes=false;PhantomHunterManager.free=8;
        PhantomHunterManager.busy.clear();PhantomRepute.told.clear();PhantomData.all.clear();
        boss=new Player(1,"Boss",START);hunter=new Player(2,"Grom",10);hunter.pawn=true;hunter.level=42;mate=new PhantomTemplate("Grom");PhantomData.all.put("Grom",mate);
        forget();
    }
    static void forget(){PhantomServices.JOBS.clear();PhantomServices.WORKERS.clear();PhantomServices.SHOUTS.clear();PhantomServices._ready=false;PhantomServices._absent=false;PhantomServices._nextWork=0;PhantomServices.WORKING.set(false);PhantomServices._warned=0;
        PhantomHunterManager.calls.clear();PhantomCompanionManager.owners.clear();PhantomCompanionManager.lines.clear();now=System.currentTimeMillis();}
    static void reboot(){ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();World.clear();forget();boss=boss.reload();hunter=hunter.reload();}
    static void save(){boss=PhantomTownStop.blocked.contains(boss)?boss.reload():keep(boss);hunter=PhantomTownStop.blocked.contains(hunter)?hunter.reload():keep(hunter);}
    static Player keep(Player p){p.updateDatabase();return p;}
    static boolean say(String text){final boolean b=PhantomServices.onWhisper(boss,hunter,text);ThreadPool.drain();return b;}
    static PhantomServices.Job job(){return PhantomServices.JOBS.get(1);}
    static String stage(){return job()==null?"":job().stage.toString();}
    static String last(){return PhantomCompanionManager.lines.isEmpty()?"":PhantomCompanionManager.lines.getLast();}
    /** Пришёл и вступил в пати. */
    static void come(){if(job()!=null&&stage().equals("COME")){PhantomHunterManager.calls.remove(2);PhantomCompanionManager.owners.put("Grom",1);tick(1000);}}
    static void tick(long ms){now+=ms;final var j=job();if(j!=null)j.retryAt=0;if(PhantomCompanionManager.owners.containsKey("Grom")){PhantomServices.tick(hunter,boss,now);PhantomServices.lead(hunter,boss,now);}ThreadPool.drain();}
    static void pass(){PhantomServices._nextWork=0;PhantomServices.control(now);ThreadPool.drain();}
    static long escrow(){return Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static void fair(String where){assert boss.purse()+hunter.purse()+escrow()==START+10:where+" boss "+boss.purse()+" hunter "+hunter.purse()+" escrow "+escrow();}
    static void done(String where,long earned)throws SQLException{
        fair(where);assert job()==null&&PhantomServices.WORKERS.isEmpty()&&hunter.purse()==10+earned&&escrow()==0&&PhantomEscrow.audit(1)==0:where+" hunter "+hunter.purse()+" escrow "+escrow()+" stage "+stage()+" "+PhantomCompanionManager.lines;
        assert !PhantomCompanionManager.owners.containsKey("Grom")&&!PhantomHunterManager.calls.containsKey(2):where+" still together";
    }
    static void work(String text){assert say(text):text;if(stage().equals("ASK"))assert say("идёт"):last();assert stage().equals("COME"):text+" "+stage()+" "+PhantomCompanionManager.lines;come();assert stage().equals("WORK"):stage();}
    static void kill(Creature by,int id){Containers.on.accept(new OnCreatureDeath(by,new Monster(id,CYCLOPS,boss.x)));ThreadPool.drain();}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        NpcData.all.put("cyclops",CYCLOPS);NpcData.all.put("core",CORE);NpcData.all.put("drake",DRAKE);
        TeleporterData.all.put(1,Map.of("a",new TeleportHolder(new TeleportLocation("Dragon Valley",10000),new TeleportLocation("Coliseum",200000),new TeleportLocation("Giran Harbor",60000))));
        HuntSpotData.spots.add(new HuntSpotData.HuntSpot("Forge of the Gods · север",80,20000));HuntSpotData.spots.add(new HuntSpotData.HuntSpot("Forest of Mirrors · юг",40,220000));

        // Проводник: цена, согласие, дорога, плата у места.
        world();assert say("Гром, проведи до dragon valley")&&stage().equals("ASK")&&last().contains("Dragon Valley")&&boss.purse()==START:last();
        final long price=job().price;assert price>0&&say("идёт")&&stage().equals("COME")&&boss.purse()==START-price&&escrow()==price:last();
        assert say("долго ещё?")&&last().contains("лечу");come();assert last().contains("впереди")&&PhantomCompanionManager.mode==PhantomCompanionManager.Mode.ASSIST;
        for(int i=0;i<200&&job()!=null;i++){if(boss.calculateDistance2D(hunter)>200)boss.x+=Math.min(300,hunter.x-boss.x);tick(1000);}
        assert last().contains("Пришли")&&boss.x>9400:last()+boss.x;assert PhantomRepute.told.equals(List.of("Grom DONE "+price)):PhantomRepute.told;done("guide",price);

        // Заказчик отстал — ждёт, а не бежит; догнал — ведёт дальше.
        world();work("проведи до dragon valley");for(int i=0;i<20;i++)tick(1000);final int stood=hunter.x;assert stood>900&&stood<1600:stood;tick(1000);assert hunter.x==stood;
        boss.x=stood-100;tick(1000);tick(1000);tick(1000);assert hunter.x>stood;
        // Далеко отстал — возвращается к нему.
        boss.x=0;hunter.x=3000;PhantomServices.tick(hunter,boss,now+=1000);PhantomServices.lead(hunter,boss,now);assert hunter.x<3000;
        // Передумал на трети пути: за пройденное, но не больше половины.
        world();work("проведи до dragon valley");final long half=job().price;boss.x=3000;hunter.x=3100;now+=20000;tick(1000);assert say("отмена")&&last().contains("За сделанное"):last();final long third=hunter.purse()-10;assert third>half/4&&third<half/2:third+" of "+half;done("guide off",third);
        world();work("проведи до dragon valley");boss.x=9000;hunter.x=9000;now+=60000;tick(1000);say("отмена");done("guide off late",job()==null?half/2:0);
        // Улетел сам — передумал; погиб и ушёл в город — не довёл.
        world();work("проведи до dragon valley");boss.x=3000;hunter.x=3000;now+=20000;tick(1000);boss.x=90000;tick(1000);assert PhantomRepute.told.get(0).startsWith("Grom CUSTOMER"):PhantomRepute.told;done("flew",hunter.purse()-10);assert hunter.purse()>10;
        world();work("проведи до dragon valley");boss.x=3000;hunter.x=3000;now+=20000;tick(1000);boss.dead=true;tick(1000);boss.dead=false;boss.x=90000;tick(1000);assert last().contains("Не вышло"):last();done("died",0);
        // Проводник погиб и ушёл из пати; дорога пропала.
        world();work("проведи до dragon valley");boss.x=3000;hunter.dead=true;pass();PhantomCompanionManager.owners.clear();pass();assert PhantomRepute.told.get(0).equals("Grom FAILED 0"):PhantomRepute.told;done("guide died",0);
        world();work("проведи до dragon valley");PhantomPath.road=false;job().route=null;for(int i=0;i<30&&job()!=null;i++)tick(1000);done("lost",0);
        // Упёрся: ищет обход, не нашёл — деньги назад.
        world();work("проведи до dragon valley");hunter.stuck=true;for(int i=0;i<200&&job()!=null;i++)tick(1000);done("stuck",0);
        world();work("проведи до dragon valley");for(int i=0;i<355;i++){hunter.x=0;boss.x=0;PhantomServices.tick(hunter,boss,now+=1000);}assert job()!=null;for(int i=0;i<12&&job()!=null;i++)PhantomServices.tick(hunter,boss,now+=1000);ThreadPool.drain();done("held by monsters",0);
        world();work("проведи до dragon valley");boss.x=3000;hunter.x=3100;now+=20000;tick(1000);boss.x=3000;hunter.x=4500;for(int i=0;i<380&&job()!=null;i++)tick(1000);assert PhantomRepute.told.get(0).startsWith("Grom CUSTOMER"):PhantomRepute.told;assert hunter.purse()>10;done("customer stays",hunter.purse()-10);
        // Проводник на месте, заказчик встал рядом — довёл. Ждёт, пока заказчик отбивается, — срок отодвигается, но не навсегда.
        world();work("проведи до dragon valley");final long whole=job().price;boss.x=9300;hunter.x=10000;now+=60000;tick(1000);for(int i=0;i<370&&job()!=null;i++){boss.x=9300;hunter.x=10000;tick(1000);}assert PhantomRepute.told.get(0).startsWith("Grom DONE"):PhantomRepute.told;done("two steps away",whole);
        world();work("проведи до dragon valley");boss.x=3000;hunter.x=3100;now+=20000;tick(1000);boss.fight=true;for(int i=0;i<700;i++){boss.x=3000;hunter.x=4500;tick(1000);}assert job()!=null;for(int i=0;i<30&&job()!=null;i++){boss.x=3000;hunter.x=4500;tick(1000);}assert PhantomRepute.told.get(0).startsWith("Grom CUSTOMER"):PhantomRepute.told;done("customer fights",hunter.purse()-10);
        // Места нет, далеко, уже там, не дойти, опасно.
        world();assert say("проведи до мордора")&&last().contains("Не знаю такого места")&&job()==null;
        assert say("проведи до coliseum")&&last().contains("гейткипер")&&last().contains("Coliseum")&&job()==null:last();
        assert say("проведи до forest of mirrors")&&last().contains("Лети гейтом: Coliseum"):last();
        assert say("проведи до forge of the gods")&&last().contains("80 уровня")&&job()==null:last();
        boss.x=9500;assert say("проведи до dragon valley")&&last().contains("уже там");

        // Торг: мало — отказ, своя цена — сразу по рукам, число в ответ, нет — разошлись.
        world();say("покачай меня 30 минут за 1");assert stage().equals("ASK")&&last().contains("За 1 не пойду"):last();final long usual=job().usual;
        assert say("5")&&last().contains("За 5 не пойду")&&say(String.valueOf(usual*9/10))&&job().price==usual*9/10&&stage().equals("COME");assert escrow()==usual*9/10;
        assert say("отмена");done("off on the way",0);
        // Оговорка на лишние нули: просит своё и ждёт слова, деньги целы.
        world();assert say("покачай меня 30 минут за "+(usual*3+1))&&stage().equals("ASK")&&last().contains("за "+usual+" аден")&&boss.purse()==START:last();
        assert say("да, у меня "+usual*20+" аден")&&stage().equals("ASK")&&last().contains("Жду твоего слова: "+usual)&&boss.purse()==START:last();assert say("да")&&escrow()==usual;say("отмена");done("slip",0);
        world();assert say("покачай меня 30 минут за "+usual*2)&&stage().equals("COME")&&escrow()==usual*2;say("отмена");done("own price",0);
        world();say("покачай меня");assert job().minutes==30&&say("нет")&&job()==null&&last().contains("как знаешь");done("no",0);
        world();say("покачай меня");final long high=job().price;assert say("нет, "+high+" дорого")&&job()==null&&last().contains("как знаешь");done("no with the price",0);
        world();say("покачай меня");assert say("нет, давай "+high*9/10)&&stage().equals("COME")&&job().price==high*9/10;say("отмена");done("bargain",0);
        world();say("покачай меня");assert !say("а ты какого уровня?")&&stage().equals("ASK");job().since-=200000;pass();done("silence",0);
        world();boss.set(5);say("покачай меня");assert say("да")&&last().contains("столько нет")&&job()==null;

        // По времени: платит частями, раньше времени — остаток назад.
        world();work("покачай меня 30 минут");assert PhantomCompanionManager.mode==PhantomCompanionManager.Mode.HUNT;final long wage=job().price;
        for(int i=0;i<301;i++)tick(1000);final long first=hunter.purse()-10;assert first>=wage/6&&first<wage/5&&stage().equals("WORK"):first+" of "+wage;fair("slice");
        for(int i=0;i<299;i++)tick(1000);assert say("хватит");final long third2=hunter.purse()-10;assert Math.abs(third2-wage/3)<=wage/100:third2+" of "+wage;done("enough",third2);
        world();work("сопроводи меня 5 минут");final long walk=job().price;for(int i=0;i<310&&job()!=null;i++)tick(1000);assert last().contains("Время вышло"):last();done("escort",walk);
        // Далеко друг от друга — время не идёт; мёртвый заказчик — тоже.
        world();work("сопроводи меня 5 минут");hunter.x=5000;for(int i=0;i<30;i++)tick(1000);assert job().served==0;hunter.x=0;boss.dead=true;for(int i=0;i<30;i++)tick(1000);assert job().served==0;boss.dead=false;tick(1000);assert job().served>0;say("хватит");
        // Охрана не уберегла: последние минуты не в счёт, но взятое раньше — его.
        world();work("прикрой меня от пк на 20 минут");for(int i=0;i<400;i++)tick(1000);final long got=hunter.purse();boss.dead=true;final Player pk=new Player(7,"Pk",0);Containers.on.accept(new OnCreatureDeath(pk,boss));Containers.on.accept(new OnCreatureDeath(pk,boss));ThreadPool.drain();
        assert last().contains("Не уберёг")&&job().served==job().paidFor;boss.dead=false;assert say("хватит");assert hunter.purse()==got;done("guard",got-10);

        // Монстры: свой удар, удар исполнителя, сопартийца; чужой и дважды об одном — не в счёт.
        world();pass();work("помоги убить 4 cyclops");final long bounty=job().price;kill(boss,51);kill(boss,51);kill(hunter,52);kill(new Player(8,"Stranger",0),53);assert job().done==2;tick(1000);
        assert say("долго ещё?")&&last().contains("Убили 2 из 4"):last();final Player friend=new Player(9,"Friend",0);new Party(boss,hunter,friend);kill(friend,54);hunter.x=9000;kill(boss,55);hunter.x=0;assert job().done==3;assert say("отмена");done("hunt",bounty*3/4);
        world();pass();work("помоги убить cyclops");final long one=job().price;kill(boss,51);tick(1000);done("hunt all",one);
        world();assert say("помоги убить core")&&last().contains("рейд")&&say("помоги убить drake")&&last().contains("не по зубам")&&say("помоги с мобом")&&last().contains("Кого бьём")&&job()==null:last();
        boss.target=new Monster(5,CYCLOPS,0);assert say("помоги убить его")&&job().object.equals("Cyclops");

        // Баф: новых нет двенадцать секунд — готово; ни одного — деньги назад.
        world();assert say("забафай, заплачу")&&last().contains("не баффер");mate.support=true;PhantomSupport.full=true;assert say("забафай, заплачу")&&last().contains("уже всё висит")&&job()==null;PhantomSupport.full=false;PhantomSupport.ordered=0;work("забафай, заплачу");final long buff=job().price;assert PhantomSupport.ordered==1;
        for(int i=1;i<=6;i++){PhantomSupport.buffs.add(new BuffInfo());tick(1000);}assert job()!=null;for(int i=0;i<13&&job()!=null;i++)tick(1000);assert last().contains("бафы висят");done("buff",buff);
        // Обновить свои же бафы: прежние — не работа, каждый перекинутый — работа.
        for(boolean lazy:new boolean[]{false,true}){
            world();mate.support=true;for(int i=0;i<6;i++)PhantomSupport.buffs.add(new BuffInfo());work("забафай, заплачу");final long again=job().price;
            for(int i=0;i<24;i++){if(!lazy&&i%4==0)PhantomSupport.buffs.set(i/4,new BuffInfo());tick(1000);assert job()!=null&&job().done==(lazy?0:i/4+1):"прежние бафы посчитаны работой";}
            for(int i=0;i<100&&job()!=null;i++)tick(1000);done("buff again "+lazy,lazy?0:again);
        }
        world();mate.support=true;work("забафай, заплачу");for(int i=0;i<100&&job()!=null;i++)tick(1000);done("no buffs",0);
        mate.role="HEALER";assert say("покачай меня")&&last().contains("лекарь");

        // Отказы: занят, ссора, пати полная, уровень, инстанс, выключено. Приказ своему напарнику — не заказ.
        world();PhantomHunterManager.busy.add(2);assert say("покачай меня")&&last().contains("занят")&&job()==null;
        world();PhantomQuarrels.foes=true;assert say("покачай меня")&&last().contains("С тобой");
        world();PhantomHunterManager.free=0;assert say("покачай меня")&&last().contains("пати полная");
        world();hunter.level=30;assert say("покачай меня")&&last().contains("Маловат");hunter.level=60;assert say("покачай меня")&&last().contains("сильно старше");
        world();boss.olympiad=true;assert say("покачай меня")&&last().contains("не попасть");
        world();PhantomHuntersConfig.HUNTER_SERVICES=false;assert !say("покачай меня");
        world();PhantomCompanionManager.owners.put("Grom",1);assert !say("покачай меня");
        // Второй заказ — тому же и другому.
        world();work("покачай меня");final Player second=new Player(3,"Vega",0);second.pawn=true;PhantomData.all.put("Vega",new PhantomTemplate("Vega"));assert PhantomServices.onWhisper(boss,second,"проведи до dragon valley")&&last().startsWith("Vega: У тебя уже договор: Grom"):last();
        assert say("проведи до dragon valley")&&last().contains("Сначала закончим");
        // Чат пати: слышит своё дело, на чужое молчит.
        final PhantomTemplate vega=PhantomData.all.get("Vega");
        // Не расторгают договор: просьба вернуться, слова соседу по пати, вопрос.
        for(String talk:List.of("го мочить","вернись, я застрял","come back","не надо агрить","забей на него","хватит бафать","хватит маны?","свободен?"))assert !PhantomServices.onChat(boss,Map.of(mate,hunter),List.of(),talk)&&stage().equals("WORK"):talk;
        assert !PhantomServices.onChat(boss,Map.of(mate,hunter,vega,second),List.of(vega),"Вега, хватит")&&stage().equals("WORK");
        assert PhantomServices.onChat(boss,Map.of(mate,hunter),List.of(mate),"хватит");ThreadPool.drain();done("party chat",0);
        world();work("покачай меня");assert say("отмена, спасибо");done("cancel in work",0);

        // Крик: откликается один, второй раз подряд не перекрикивает; без «ищу» и цены — молчат.
        world();PhantomData.all.put("Vega",new PhantomTemplate("Vega"));final Player v=new Player(3,"Vega",0);v.pawn=true;v.level=44;
        assert PhantomServices.onShout(boss,"ищу проводника до dragon valley")&&PhantomServices.onShout(boss,"ищу проводника до dragon valley");ThreadPool.drain();assert job()!=null&&job().template.name.equals("Grom")&&PhantomCompanionManager.lines.size()==1:PhantomCompanionManager.lines;
        // Цена названа — всё равно сначала вопрос; свою услугу предлагает — это не заказ.
        world();assert PhantomServices.onShout(boss,"ищу паровоз на 30 минут, "+usual);ThreadPool.drain();assert stage().equals("ASK")&&job().price==usual&&boss.purse()==START&&last().contains("Идёт?"):last();assert say("да")&&stage().equals("COME")&&escrow()==usual;say("отмена");
        for(String own:List.of("бафаю за 100к","бафну всех за 50к","прикрою от пк за 50к","сопровожу за 100к","кто хочет, бафаю за 5к"))assert !PhantomServices.onShout(boss,own)&&job()==null:own;
        world();assert !PhantomServices.onShout(boss,"покачай меня")&&!PhantomServices.onShout(boss,"всем привет");PhantomHunterManager.busy.add(2);assert !PhantomServices.onShout(boss,"ищу проводника до dragon valley");
        assert !PhantomServices.onShout(hunter,"ищу проводника до dragon valley");

        // Саппорт на час: берётся только тот, кто умеет, и только названный; цена по роли, платят по минутам.
        world();assert say("нужен свс на 30 минут")&&last().contains("не ко мне")&&job()==null:last();
        mate.support=true;mate.role="BUFFER";mate.cls="HIEROPHANT";assert say("нужен свс на 30 минут")&&last().contains("не ко мне")&&job()==null:last();
        assert say("нужен пп на 30 минут")&&stage().equals("ASK")&&last().contains("саппортом 30 мин"):last();final long prophet=job().price;say("отмена");
        mate.cls="SWORD_MUSE";assert say("нужен свс на 30 минут")&&job().price>prophet:last();final long song=job().price;assert say("да");PhantomSupport.ordered=0;
        come();for(int i=0;i<900;i++)tick(1000);
        assert stage().equals("WORK")&&PhantomSupport.ordered==1&&PhantomCompanionManager.mode==PhantomCompanionManager.Mode.ASSIST&&job().served>880000:stage()+" "+PhantomSupport.ordered+" "+PhantomCompanionManager.mode+" "+(job()==null?"-":job().served);say("хватит");ThreadPool.drain();
        final long gone=hunter.purse()-10;assert gone>song*45/100&&gone<song*55/100:gone+" of "+song;done("support half way",gone);
        world();mate.support=true;mate.role="BUFFER";mate.cls="SWORD_MUSE";assert say("покачай меня")&&last().contains("Я саппорт"):last();
        // Ничего ещё не умеет (будущий свс до сорокового, хилер без хила) — за саппорт не берётся: платить не за что.
        for(String[] w:new String[][]{{"BUFFER","SWORD_MUSE","свс"},{"HEALER","CARDINAL","хил"}}){world();mate.support=true;mate.role=w[0];mate.cls=w[1];PhantomSupport.can=false;assert say("нужен "+w[2]+" на час")&&last().contains("Рано мне")&&job()==null&&escrow()==0:last();}
        // Обещает то, что умеет: певец не лечит.
        world();mate.support=true;mate.role="BUFFER";mate.cls="SWORD_MUSE";work("нужен свс на час");assert last().contains("бафы на мне"):last();world();mate.support=true;mate.role="HEALER";mate.cls="CARDINAL";work("нужен хил на час");assert last().contains("хил на мне"):last();
        // Помочь убить «её» или Timak Orc Shaman — охота, кто бы ни откликнулся: саппорт отказывает, боец берётся, без «да» денег никто не взял.
        NpcData.all.put("timak orc shaman",new NpcTemplate(703,"Timak Orc Shaman",40,"Monster"));
        for(String text:List.of("помоги убить ее, плачу 100к","помоги убить 10 Timak Orc Shaman, плачу 100к")){
            for(String[] w:new String[][]{{"HEALER","EVA_SAINT"},{"BUFFER","DOOMCRYER"}}){world();boss.target=new Monster(9,CYCLOPS,boss.x);mate.support=true;mate.role=w[0];mate.cls=w[1];assert say(text)&&last().contains("в драке")&&job()==null&&escrow()==0:text+" "+last();}
            world();boss.target=new Monster(9,CYCLOPS,boss.x);assert say(text)&&job().kind==PhantomServiceModel.Kind.HUNT:text+" "+last();
        }
        // Крик: наём слышат услуги, сбор пати и РБ — нет.
        for(String yes:List.of("нужен свс на час","ищу пп на полчаса, 100к","ищу проводника до dragon valley","нужен бд, плачу 200к","нужна охрана на час"))assert PhantomServices.hires(yes):yes;
        for(String no:List.of("нужен свс","лфм свс на час","лфм нужен свс на час","нужен танк и хил","нужны пп и дд на час","собираю на рб, нужен хил","помогите убить рб за 100к","бафаю за 100к","привет",
            "need healer for 80+ party","нужен хил на рб через 30 минут","собираем пати на рб, нужен хил, сбор через 15 мин","лфм нужен хил, плачу 100к","нужен хил на рб на час, 100к","куплю посох бишопа за 1кк","куплю хилки 100к","нужен хил, через 5 мин выходим","нужна охрана на рб, 100к"))assert !PhantomServices.hires(no):no;
        PhantomHuntersConfig.HUNTER_SERVICES=false;assert !PhantomServices.hires("нужен свс на час");

        // Не пришёл, передумал лететь, вышел из игры, выгнан, ключ выключили.
        world();say("покачай меня");say("да");job().since-=210000;pass();done("did not come",0);
        world();say("покачай меня");say("да");PhantomHunterManager.calls.clear();now+=20000;pass();done("changed his mind",0);
        world();say("покачай меня");PhantomHunterManager.busy.add(2);assert say("да");done("busy at once",0);
        for(int how=0;how<4;how++){
            world();work("покачай меня 30 минут");for(int i=0;i<60;i++)tick(1000);final long part=job().price;
            switch(how){
                case 0->PhantomCompanionManager.owners.clear();
                case 1->PhantomHuntersConfig.HUNTER_SERVICES=false;
                case 2->{World.players.remove(1);pass();now+=95000;}
                default->World.players.remove(2);
            }
            pass();pass();
            if(how==2){boss=boss.reload();pass();}
            if(how==3){hunter=hunter.reload();pass();}
            fair("gone "+how);assert job()==null&&escrow()==0&&hunter.purse()-10>part/40&&hunter.purse()-10<part/20:how+" "+hunter.purse()+" "+part+" "+escrow();
        }
        // Отмена, пока шла очередная выплата: расчёт один.
        world();work("покачай меня 30 минут");final long twice=job().price;for(int i=0;i<299;i++){now+=1000;PhantomServices.tick(hunter,boss,now);}now+=1000;PhantomServices.tick(hunter,boss,now);now+=1000;PhantomServices.tick(hunter,boss,now);assert job().busy&&ThreadPool.tasks.size()==1:ThreadPool.tasks.size();
        // Выплата прошла, расчёт ещё в очереди, а обход уже заметил закрытое дело.
        assert PhantomServices.onWhisper(boss,hunter,"хватит");ThreadPool.tasks.poll().run();PhantomServices.control(now);assert ThreadPool.tasks.size()>=2:ThreadPool.tasks.size();ThreadPool.drain();assert PhantomRepute.told.size()==1:PhantomRepute.told;done("cancel in a slice",hunter.purse()-10);assert Math.abs(hunter.purse()-10-twice/6)<=twice/50;
        // Отмена, пока деньги ещё идут в кассу.
        world();say("покачай меня");PhantomServices.onWhisper(boss,hunter,"да");assert stage().equals("PAY")&&PhantomServices.onWhisper(boss,hunter,"отмена");ThreadPool.drain();done("cancel in pay",0);
        // О прошлой сделке забыли, а заказчик уже нанимает снова или только договаривается: её деньги — назад.
        world();work("покачай меня 30 минут");final long fresh=job().price;forget();say("покачай меня 30 минут");assert say("да")&&boss.purse()==START-fresh&&escrow()==fresh:boss.purse()+" "+escrow();say("отмена");done("old deal",0);
        world();work("покачай меня 30 минут");forget();say("покачай меня");pass();assert stage().equals("ASK")&&boss.purse()==START;say("нет");done("old deal while asking",0);
        // Сервер упал посреди дела: остаток — заказчику.
        world();work("покачай меня 30 минут");for(int i=0;i<301;i++)tick(1000);save();final long kept=hunter.purse()-10;assert kept>0;reboot();pass();pass();done("crash",kept);
        // Ключ выключен, услуг никогда не было — таблиц не заводим.
        world();PhantomHuntersConfig.HUNTER_SERVICES=false;pass();assert !Db.data.containsKey("l2hub_escrow"):Db.data.keySet();

        // Обрыв в каждой точке: взнос, очередная выплата, расчёт, возврат.
        int runs=0;
        for(int story=0;story<3;story++)for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();
                final String where=story+" "+fault+" at "+at;
                Db.arm(fault,at);
                boolean killed=false;long full=0;
                try{
                    say(story==0?"проведи до dragon valley":"покачай меня 10 минут");say("да");
                    if(job()!=null)full=job().price;
                    if(story==0&&job()!=null){come();boss.x=9900;hunter.x=9900;now+=60000;}
                    else come();
                    for(int i=0;i<(story==2?330:620)&&job()!=null&&!(story==0&&i>40);i++){
                        if(PhantomTownStop.blocked.contains(boss))boss=boss.reload();
                        if(PhantomTownStop.blocked.contains(hunter))hunter=hunter.reload();
                        if(i==300)Db.down=false;
                        tick(1000);
                    }
                    if(story==2)say("хватит");
                }catch(Killed e){killed=true;}
                final boolean fired=Db.fired;
                Db.arm(Db.Fault.NONE,0);
                if(killed)reboot();else save();
                fair(where);
                if(at%2==0)reboot();
                for(int i=0;i<4;i++){now+=20000;for(var j:PhantomServices.JOBS.values())j.retryAt=0;pass();save();}
                if(job()!=null){say("отмена");for(int i=0;i<3;i++){now+=20000;for(var j:PhantomServices.JOBS.values())j.retryAt=0;pass();save();}}
                fair(where);
                final long earned=hunter.purse()-10;
                assert job()==null&&escrow()==0:where+" "+stage()+" "+escrow();
                assert story==0?(earned==0||earned==full||(earned>0&&earned<=full/2)):earned>=0&&earned<=full:where+" "+earned+" of "+full;
                assert Db.rows("l2hub_escrow").stream().allMatch(r->!"OPEN".equals(r.get("state")))&&PhantomEscrow.audit(1)==0:where;
                if(!fired)break;
                runs++;
            }
        }
        assert runs>400:runs;
    }
}
"""


WORDS = r"""
class Check {
    static final List<String> NAMES=List.of("гром","grom");
    static final List<String> bad=new ArrayList<>();
    static void ask(String text,String want){
        final var a=PhantomServiceModel.parse(text,NAMES);
        final String got=a==null?"-":a.kind()+"("+a.object()+") x"+a.count()+" m"+a.minutes()+" p"+a.price()+(a.hiring()?" all":"");
        if(!got.equals(want))bad.add(text+" -> "+got);
    }
    static void place(String said,String name,double low,double high){
        final double m=PhantomServiceModel.match(PhantomServiceModel.place(said),name);if(m<low||m>high)bad.add(said+" / "+name+" "+m);
    }
    public static void main(String[] args){
        ask("Гром, проведи до Dragon Valley за 50к","GUIDE(dragon valley) x1 m0 p50000");
        ask("проведи меня до долины драконов","GUIDE(долины драконов) x1 m0 p0");
        ask("ищу проводника до Cruma Tower, дам 100к","GUIDE(cruma tower) x1 m0 p100000 all");
        ask("Нужен проводник в Лес Зеркал","GUIDE(лес зеркал) x1 m0 p0 all");
        ask("кто доведёт до логова антараса за 1кк?","GUIDE(логова антараса) x1 m0 p1000000 all");
        ask("guide me to the Forest of Mirrors for 30k","GUIDE(the forest of mirrors) x1 m0 p30000");
        ask("take me to giran","GUIDE(giran) x1 m0 p0");
        ask("проводи до тои","GUIDE(тои) x1 m0 p0");
        ask("покачай меня полчаса","BOOST() x1 m30 p0");
        ask("покачай час за 200к","BOOST() x1 m60 p200000");
        ask("куплю прокачку на 2 часа, 500к","BOOST() x1 m120 p500000 all");
        ask("power level me for 45 min","BOOST() x1 m45 p0");
        ask("прокачай за 30 минут","BOOST() x1 m30 p0");
        ask("сопроводи меня 20 минут за 40к","ESCORT() x1 m20 p40000");
        ask("походи со мной полтора часа","ESCORT() x1 m90 p0");
        ask("прикрой меня от пк на час","GUARD() x1 m60 p0");
        ask("нужна охрана, плачу 100к","GUARD() x1 m0 p100000 all");
        ask("нужен телохранитель на 40 минут","GUARD() x1 m40 p0 all");
        ask("protect me for an hour","GUARD() x1 m60 p0");
        ask("забафай за 10к","BUFF() x1 m0 p10000");
        ask("нужен баф, заплачу","BUFF() x1 m0 p0 all");
        ask("куплю баф","BUFF() x1 m0 p0 all");
        ask("buff me, i pay 5k","BUFF() x1 m0 p5000");
        ask("помоги убить 10 Cyclops за 30к","HUNT(cyclops) x10 m0 p30000");
        ask("помоги убить Cave Servant 5 шт","HUNT(cave servant) x5 m0 p0");
        ask("помоги с мобом","HUNT() x1 m0 p0");
        ask("помоги убить его","HUNT() x1 m0 p0");
        ask("помоги с квестом убить","HUNT(убить) x1 m0 p0");
        ask("help me kill Elder Tarlk Basilisk","HUNT(elder tarlk basilisk) x1 m0 p0");
        ask("завали Cyclops, 5к","HUNT(cyclops) x1 m0 p5000");
        ask("нужен свс на час","SUPPORT(SINGER) x1 m60 p0 all");ask("ищу пп на 30 минут за 100к","SUPPORT(PROPHET) x1 m30 p100000 all");ask("нужен бд, плачу 200к","SUPPORT(DANCER) x1 m0 p200000 all");
        ask("need sws for an hour","SUPPORT(SINGER) x1 m60 p0 all");ask("нужен хилер на полчаса","SUPPORT(HEALER) x1 m30 p0 all");ask("нужен бафер на час","SUPPORT(BUFFER) x1 m60 p0 all");
        ask("нужен бафер, плачу 50к","BUFF(BUFFER) x1 m0 p50000 all");ask("нужен пп забафать, плачу 50к","BUFF(PROPHET) x1 m0 p50000 all");
        for(String talk:List.of("нужен свс","лфм свс на час","лфм нужен свс на час","нужен танк на час","нужны пп и дд на час","нужен пп","хил 50 ищу пати на час","свс не нужен, час уже качаемся"))ask(talk,"-");
        ask("нужен хил на 2 часа","SUPPORT(HEALER) x1 m120 p0 all");ask("найму хорошего пп за 200к","SUPPORT(PROPHET) x1 m0 p200000 all");ask("нужен бафер на час, 100к","SUPPORT(BUFFER) x1 m60 p100000 all");ask("need buffer for 5 min","SUPPORT(BUFFER) x1 m5 p0 all");
        // Охота на тех, кого зовут, как роль, — прежняя охота.
        ask("помоги убить ее, плачу 100к","HUNT() x1 m0 p100000");ask("плачу 100к, помоги убить её","HUNT() x1 m0 p100000");ask("кто поможет убить ее, 100к","HUNT() x1 m0 p100000 all");
        ask("помоги убить 10 Timak Orc Shaman, плачу 50к","HUNT(timak orc shaman) x10 m0 p50000");ask("need help to kill Timak Orc Overlord, 100k","HUNT(timak orc overlord) x1 m0 p100000 all");ask("ищу помощь убить 20 Timak Orc Overlord за 200к","HUNT(timak orc overlord) x20 m0 p200000 all");
        ask("нужен хил на час, помоги убить Cyclops","HUNT(cyclops) x1 m60 p0 all");ask("need help to kill Vampire Bishop 100k","HUNT(vampire bishop) x1 m0 p100000 all");ask("помоги убить шаманов кетры, плачу 100к","HUNT(шаманов кетры) x1 m0 p100000");
        // Сбор пати с числом, временем и опытом, торговля и «её» — не наём. До новых ролей разбор молчал на всём этом.
        for(String talk:List.of("need healer for 80+ party","lfm need healer for 75+ party","need healer for 2 hours party","need bishop for 7 signs","need healer for 4 sepulchers","need pp for 40 lvl spot","нужен хил на рб через 30 минут","нужен хил, через 5 мин выходим",
            "нужен хил, старт через 10 минут","собираем пати на рб, нужен хил, сбор через 15 мин","нужен хил в пати, качаемся час","нужен хил на 80к опыта","нужен хил, опыт 100к за моба","ищу хила, стою уже полчаса","сколько ждать хила? нужен хил","ищем хила сколько можно",
            "нужен свс, пп есть, кач 2 часа","ищу бафера, 5 минут","кто хил? через 10 минут рб","need healer, start in 10 min","нужен хил 2 ч","нужен хил за 70","нужно ее убить, дам 100к","нужно убить шаманов 30 штук, кто поможет, 100к","лфм нужен свс, плачу 100к",
            "куплю хилки 100к","куплю хил поты по 500","wtb healing potions 500 each","wtb Greater Healing Potion 500 each","куплю Greater Healing Potion 100 шт","куплю банки хила","куплю шаманский посох 100к","куплю Shaman's Staff за 100к","куплю бижу бишопа 100к","куплю сет профета 200к",
            "куплю посох бишопа за 1кк","куплю бп на дуалы 100к","ищу бп 200к","куплю рецепт бп","wtb healer set 1kk","нужен сет на хила 500к","нужна пушка для певца 1кк","нужны хилки за 100к","куплю хил","куплю бижу, нужен хил на час","ищу ее уже час","кто видел ее? ищу час","need support 5 min"))ask(talk,"-");
        // О другом: приказы, трёп, торговля, бесплатный баф, поиск пати.
        for(String talk:List.of("привет","бафни","забафай плиз","го баф","го кач","ищу пл в кп","ищу пати покачаться","продам баф свитки","wts buff scrolls","куплю защитный сет","куплю щит","не надо меня качать",
            "не води меня в крумы","убей себя","where are you","ты где","как дела","куплю soulshot d 5000 по 7","почём уголь","лфм рб 50","нужен танк и хил","за мной","стой тут","помоги","спасибо за баф","веди","проведи","",
            "бафаю за 100к","бафну всех за 50к","прикрою от пк за 50к","сопровожу за 100к","охраняю за 20к","i can buff for 10k")) ask(talk,"-");
        ask("ищу паровоз 20-40 100к","BOOST() x1 m0 p100000 all");ask("покачай за 1 000 000","BOOST() x1 m0 p1000000");

        assert PhantomServiceModel.enough("хватит",NAMES) && PhantomServiceModel.enough("Гром, дальше сам",NAMES) && PhantomServiceModel.enough("that's enough",NAMES) && !PhantomServiceModel.enough("мне не хватит банок",NAMES);
        for(String yes:List.of("хватит, спасибо","хватит, дальше я сам","всё, хватит","свободен","enough, thanks"))assert PhantomServiceModel.enough(yes,NAMES):yes;
        for(String no:List.of("хватит бафать","хватит маны?","свободен?","хватит с него","вернись"))assert !PhantomServiceModel.enough(no,NAMES):no;
        for(String yes:List.of("отмена","Гром, отмена","отмена, спасибо","передумал","never mind","never mind, thanks","cancel the deal","cancel it please","отменяй всё"))assert PhantomServiceModel.cancels(yes,NAMES):yes;
        for(String no:List.of("вернись, я застрял","не надо агрить","забей на него","come back","возвращайся","never mind the mobs, keep going","forget it, he is too strong","cancel him","abort the pull"))assert !PhantomServiceModel.cancels(no,NAMES):no;
        assert PhantomServiceModel.progress("долго ещё?",NAMES) && PhantomServiceModel.progress("далеко?",NAMES) && PhantomServiceModel.progress("are we there yet",NAMES) && !PhantomServiceModel.progress("бей его",NAMES);
        for(String yes:List.of("идёт","Идет","договорились","го","+","согласен","deal"))assert PhantomServiceModel.agrees(yes,NAMES):yes;
        for(String no:List.of("голова болит","подумаю","идиот","нет","дорого"))assert !PhantomServiceModel.agrees(no,NAMES):no;

        place("долины драконов","Долина Драконов",1,1);place("дв","Dragon Valley",1,1);place("крумы","Башня Крумы",.4,.6);place("крумы","Болота Крумы",.4,.6);
        place("башни крумы","Башня Крумы",1,1);place("логова антараса","Логово Антараса",1,1);place("лоа","Antharas's Lair",1,1);place("giran","The Town of Giran",1,1);place("гиран","The Town of Giran",0,0);
        place("гирана","Город Гиран",1,1);place("леса зеркал","Лес Зеркал",1,1);place("леса зеркал","Лес Мертвых",0,0);place("тои","Tower of Insolence",1,1);place("тои","Tower of Insolence, 3rd Floor",.4,.6);
        place("dragon valley","Dragon Valley",1,1);place("dragon","Dragon Valley",.5,.5);place("орков","Dragon Valley",0,0);place("the","Dragon Valley",0,0);place("","Dragon Valley",0,0);place("муравейника","Муравейник",1,1);
        place("аден","Адена",0,1);place("рун","Руины Павла",0,0);

        assert bad.isEmpty():String.join("\n",bad);

        // Доли: довёл — всё, не довёл — ничего, передумал — за пройденное, но не больше половины.
        final var G=PhantomServiceModel.Kind.GUIDE;final var B=PhantomServiceModel.Kind.BUFF;final var T=PhantomServiceModel.Kind.BOOST;final var H=PhantomServiceModel.Kind.HUNT;
        final var DONE=PhantomServiceModel.End.DONE;final var OUT=PhantomServiceModel.End.CUSTOMER;final var FAIL=PhantomServiceModel.End.FAILED;
        assert PhantomServiceModel.earned(G,1000,.1,DONE)==1000 && PhantomServiceModel.earned(G,1000,.95,FAIL)==0 && PhantomServiceModel.earned(G,1000,.3,OUT)==300 && PhantomServiceModel.earned(G,1000,.95,OUT)==500 && PhantomServiceModel.earned(G,1000,-2,OUT)==0;
        assert PhantomServiceModel.earned(B,1000,0,OUT)==0 && PhantomServiceModel.earned(B,1000,1,OUT)==1000 && PhantomServiceModel.earned(T,1000,.25,OUT)==250 && PhantomServiceModel.earned(T,1000,.25,FAIL)==250 && PhantomServiceModel.earned(H,900,2./3,OUT)==600 && PhantomServiceModel.earned(T,1000,7,OUT)==1000;
        // Цена растёт с уровнем и работой, круглая, скидка до пятой части.
        long was=0;
        for(int level=20;level<=85;level+=5){final long now=PhantomServiceModel.usual(T,level,1,30);assert now>was:level;was=now;}
        assert PhantomServiceModel.usual(T,85,1,60)>PhantomServiceModel.usual(T,85,1,30) && PhantomServiceModel.usual(T,1,1,5)>0;
        assert PhantomServiceModel.round(123456)==120000 && PhantomServiceModel.round(7)==7 && PhantomServiceModel.round(0)==1 && PhantomServiceModel.lowest(1000)==800;
    }
}
"""


if __name__ == "__main__":
    unittest.main()