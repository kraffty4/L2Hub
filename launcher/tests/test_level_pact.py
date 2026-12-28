# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Уговор «качаемся вместе» (docs/PHANTOMS.md, §4.186). Настоящий код модуля, мир, база и чат — заглушки."""
import json
from pathlib import Path
import unittest

from l2hub import brain

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


class LevelPactTest(unittest.TestCase):
    def test_wiring(self):
        """Без этих связок уговор навредил бы самому другу или не дожил бы до входа."""
        manager = (CORE / "PhantomManager.java").read_text(encoding="utf8")
        self.assertLess(manager.index("PhantomPact.getInstance().onEnter(phantom)"), manager.index("PhantomOfflineWorld.getInstance().onEnter(phantom)"))
        self.assertIn("due(life, name) && !PhantomPact.waits(name)", (CORE / "PhantomLifecycle.java").read_text(encoding="utf8"))
        for cid in MODS:
            compat = ROOT / "phantoms" / cid / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java"
            self.assertEqual(compat.read_text(encoding="utf8").count("static long[] expChange("), 1, cid)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "levelpacts"]
        self.assertEqual((switch["key"], switch["chronicles"]), ("HunterLevelPacts", ["ct26_highfive"]))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterLevelPacts = False\n", ini)

    def test_lines_have_english(self):
        speech = (CORE / "PhantomSpeech.java").read_text(encoding="utf8")
        src = (CORE / "PhantomPact.java").read_text(encoding="utf8")
        lines = [part for row in src.splitlines() if "_LINES = {" in row for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 12)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)

    def test_brain_words(self):
        for mode in ("pause", "slow", "gap"):
            self.assertIn("качаться вместе", brain.pact_fact(mode))
        for junk in (None, "", "other", 5, {}):
            self.assertEqual(brain.pact_fact(junk), "")

    def test_rules(self):
        model = body(source("PactModel")).replace("final class PhantomPactModel", "class PhantomPactModel")
        pact = body(source("Pact")).replace("public final class", "class").replace("\tprivate PhantomPact()", "\tPhantomPact()")
        # В одном файле нет пакетов: вложенные имена модели — полностью.
        pact = pact.replace("Map<String, Pact>", "Map<String, PhantomPactModel.Pact>").replace("final Pact ", "final PhantomPactModel.Pact ")
        pact = pact.replace("new Pact(", "new PhantomPactModel.Pact(").replace(", Pact pact)", ", PhantomPactModel.Pact pact)")
        pact = pact.replace("final Mode mode", "final PhantomPactModel.Mode mode").replace("Mode.of(", "PhantomPactModel.Mode.of(")
        run_java(self, CHECK + model + pact)


CHECK = r"""
import java.sql.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Check {
    static Player pine, friend, other;
    static long exp(Player p, long amount){final long was=p.exp;p.getStat().addExp(amount);return p.exp-was;}
    static void party(Player a,Player b){final Party party=new Party(List.of(a,b));a.party=party;b.party=party;}
    static void apart(){pine.party=null;friend.party=null;}
    static PhantomPact restart(){
        // Новый процесс: в памяти пусто, глобальные переменные из базы — строки.
        final PhantomPact pact=new PhantomPact();
        pine=new Player(1,"Pine",true,pine.exp);World.put(pine);
        pact.onEnter(pine);
        return pact;
    }
    static void model(){
        final var P=PhantomPactModel.Mode.PAUSE;final var S=PhantomPactModel.Mode.SLOW;final var G=PhantomPactModel.Mode.GAP;
        assert PhantomPactModel.allow(P,500,100,500,0,25)==0;
        // Умер, потерял 60: отыгрывает ровно их.
        assert PhantomPactModel.allow(P,440,100,500,0,25)==60;
        assert PhantomPactModel.allow(S,440,100,500,0,25)==70;
        assert PhantomPactModel.allow(G,500,100,500,530,25)==30;
        assert PhantomPactModel.allow(G,900,100,900,530,25)==0;
        assert PhantomPactModel.allow(G,100,100,100,530,25)==100;
        assert PhantomPactModel.allow(P,500,-40,500,0,25)==-40;
        assert PhantomPactModel.allow(S,0,Long.MAX_VALUE/2,0,0,99)>0;
        final var one=new PhantomPactModel.Pact(7,"Rain",G,12345678901L,40,1700000000L);
        assert one.equals(PhantomPactModel.decode(PhantomPactModel.encode(one)));
        for(String bad:new String[]{null,"","7:Rain:gap:1:40","7:Rain:nope:1:40:5","0:Rain:gap:1:40:5","7::gap:1:40:5","7:Rain:gap:-1:40:5","x:Rain:gap:1:40:5","7:Rain:gap:1:40:5:6"})
            assert PhantomPactModel.decode(bad)==null:bad;
    }
    public static void main(String[] args){
        model();
        pine=new Player(1,"Pine",true,10_500);friend=new Player(7,"Rain",false,10_000);other=new Player(8,"Snow",false,10_000);
        World.put(pine);World.put(friend);World.put(other);
        PhantomPact pact=new PhantomPact();

        // Ключ выключен — темп обычный, договориться нельзя.
        assert pact.make(pine,friend,"pause")==PhantomPact.Answer.OFF && exp(pine,100)==100;
        PhantomHuntersConfig.HUNTER_LEVEL_PACTS=true;
        assert exp(pine,100)==100 && PhantomPact.held(pine)==null;

        // Пауза врозь, полный опыт вместе, снова пауза.
        assert pact.make(pine,friend,"pause")==PhantomPact.Answer.MADE;
        assert exp(pine,300)==0;
        party(pine,friend);
        final int said=PhantomChat.said.size();
        assert exp(pine,300)==300;
        assert PhantomChat.said.size()==said:"только что договорились — радоваться встрече рано";
        apart();
        assert exp(pine,300)==0;
        // Чужая пати — не вместе. Друг-лавочник без клиента — тоже.
        party(pine,other);assert exp(pine,300)==0;
        party(pine,friend);friend.shop=true;assert exp(pine,300)==0;friend.shop=false;apart();
        // Смерть врозь: потерянное отыгрывается, сверх — нет.
        pine.exp-=200;
        assert exp(pine,150)==150 && exp(pine,150)==50 && exp(pine,150)==0;

        // Второй друг получает честный отказ, снять чужой уговор не может.
        assert pact.make(pine,other,"gap")==PhantomPact.Answer.TAKEN;
        assert !pact.cancel("Pine",other) && pact.mode("Pine",other).isEmpty() && pact.mode("Pine",friend).equals("pause");

        // Неделя простоя после перезапуска: непринятое не копится и при встрече разом не приходит.
        final long before=pine.exp;
        World.drop(friend);Db.level=10;
        pact=restart();
        for(int day=0;day<7;day++)exp(pine,5_000);
        assert pine.exp==before;
        World.put(friend);party(pine,friend);
        assert exp(pine,10)==10 && pine.exp==before+10;
        apart();

        // Замедление и предел отрыва. Друг вырос, пока охотника не было.
        assert pact.make(pine,friend,"slow")==PhantomPact.Answer.MADE && exp(pine,400)==100;
        assert pact.make(pine,friend,"gap")==PhantomPact.Answer.MADE;
        assert exp(pine,1_000_000)>0 && pine.getLevel()==12:pine.getLevel();
        assert exp(pine,1_000)==0;
        World.drop(friend);Db.level=11;
        pact=restart();
        assert exp(pine,1_000_000)>0 && pine.getLevel()==13:pine.getLevel();
        World.put(friend);

        // Не судить место и не отпускать насовсем, пока ждёт.
        PhantomPact.getInstance().make(pine,friend,"pause");
        assert "Rain".equals(PhantomPact.held(pine)) && PhantomPact.waits("Pine") && !PhantomPact.waits("Other");
        // Друг в игре — человек за этим охотником не уйдёт на второго героя (§4.188); просьба самого друга не в счёт.
        assert PhantomPact.waitsOnline("Pine",0)&&!PhantomPact.waitsOnline("Pine",friend.id)&&!PhantomPact.waitsOnline("Other",0);
        friend.shop=true;assert !PhantomPact.waitsOnline("Pine",0);friend.shop=false;
        party(pine,friend);assert PhantomPact.held(pine)==null;apart();
        final var sb=new StringBuilder();
        PhantomPact.getInstance().json(sb,pine,friend);PhantomPact.getInstance().json(sb,pine,other);
        assert sb.toString().equals("\"pact\":\"pause\","):sb;

        PhantomPact.getInstance().cancel("Pine",friend);

        // Снял — темп обычный, в базе пусто.
        assert pact.cancel("Pine",friend) && exp(pine,300)==300 && GlobalVariablesManager.vars.isEmpty();

        // Обида: не договорится, а начатое кончается само.
        PhantomRelations.grudge=2;assert pact.make(pine,friend,"pause")==PhantomPact.Answer.REFUSED;PhantomRelations.grudge=0;
        assert pact.make(pine,friend,"pause")==PhantomPact.Answer.MADE;
        PhantomRelations.enemy=true;ThreadPool.later=new ArrayList<>();assert exp(pine,300)==300 && exp(pine,300)==300;
        ThreadPool.flush();assert pact.mode("Pine",friend).isEmpty();PhantomRelations.enemy=false;

        // Персонажа друга больше нет или номер достался другому.
        assert pact.make(pine,friend,"pause")==PhantomPact.Answer.MADE;
        World.drop(friend);Db.name="Another";
        pact=restart();
        assert exp(pine,300)==300 && GlobalVariablesManager.vars.isEmpty();
        // База не ответила: уговор и последний известный уровень остаются.
        World.put(friend);assert pact.make(pine,friend,"pause")==PhantomPact.Answer.MADE;
        World.drop(friend);Db.broken=true;Logger.getLogger("PhantomPact").setLevel(Level.OFF);
        pact=restart();assert exp(pine,300)==0;Db.broken=false;World.put(friend);
        pact.cancel("Pine",friend);

        // Не больше пати друзей на одного игрока; пешка пешку ждать не просит.
        for(int i=0;i<8;i++)assert pact.make(new Player(100+i,"Bot"+i,true,10_000),friend,"gap")==PhantomPact.Answer.MADE;
        assert pact.make(pine,friend,"gap")==PhantomPact.Answer.MANY;
        assert pact.make(pine,new Player(200,"BotX",true,10_000),"gap")==PhantomPact.Answer.OFF && pact.make(pine,friend,"junk")==PhantomPact.Answer.OFF;
        // Радость встречи после долгой разлуки — один раз.
        pact=new PhantomPact();
        final Player bot=new Player(100,"Bot0",true,10_000);World.put(bot);pact.onEnter(bot);
        PhantomChat.said.clear();party(bot,friend);exp(bot,10);exp(bot,10);
        assert PhantomChat.said.equals(List.of("PACT_MET")):PhantomChat.said;
    }
}
class Player {
    final int id;final String name;final boolean bot;boolean shop,zone;long exp,adena;Party party;long before;int body,karma;final Map<String,Object> vars=new HashMap<>(),kept=new HashMap<>();
    final List<FunctionEventListener> listeners=new ArrayList<>();
    Player(int i,String n,boolean b,long e){id=i;name=n;bot=b;exp=e;}
    int getObjectId(){return id;}String getName(){return name;}long getExp(){return exp;}long getExpBeforeDeath(){return before;}int getClassIndex(){return body;}
    int getLevel(){return (int)(exp/1000);}boolean isOnline(){return true;}boolean isInOfflineMode(){return bot||shop;}
    boolean isInParty(){return party!=null;}Party getParty(){return party;}Player getVariables(){return this;}
    long getLong(String k,long other){final Object v=vars.get(k);return v==null?other:(Long)v;}void set(String k,Object v){vars.put(k,v);}
    // Плановая запись Mobius переменные откладывает на минуту, эта — нет.
    boolean saveNow(){if(Db.lost)throw new RuntimeException("Unable to obtain a database connection.");if(Db.broken)return false;kept.clear();kept.putAll(vars);return true;}
    boolean isCursedWeaponEquipped(){return false;}boolean isInsideZone(ZoneId z){return zone;}
    void addExpAndSp(double e,double sp){addExp((long)e);}
    void addListener(FunctionEventListener l){listeners.add(l);}
    Player getStat(){return this;}
    // Как PlayableStat.addExp: сначала слушатели, terminate — не начислять.
    boolean addExp(long amount){
        for(var l:listeners){final var end=l.call().apply(new IBaseEvent(exp,exp+amount));if(end!=null&&end.terminate())return false;}
        // Последний уровень: сервер молча не даёт ничего.
        if(exp<ExperienceData.getInstance().getExpForLevel(ExperienceData.getInstance().getMaxLevel())-1)exp+=amount;
        karma=Math.max(0,karma-Formulas.calculateKarmaLost(this,amount));return true;
    }
}
record Party(List<Player> getMembers){}
record IBaseEvent(long from,long to){}
record TerminateReturn(boolean terminate,boolean override,boolean abort){}
enum EventType {ON_PLAYABLE_EXP_CHANGED}
record FunctionEventListener(Player who,EventType type,java.util.function.Function<IBaseEvent,TerminateReturn> call,Object owner){}
enum ZoneId {PVP}
class Formulas {static int calculateKarmaLost(Player p,double exp){return (int)(exp/10);}}
class PhantomLifecycle {static Set<String> capped=new HashSet<>();static PhantomLifecycle getInstance(){return new PhantomLifecycle();}boolean blocked(Player p){return capped.contains(p.name);}}
class PhantomCompat {
    static int karma(Player p){return p.karma;}static void setKarma(Player p,int value){p.karma=value;}
    static long[] expChange(IBaseEvent e){return new long[]{e.from(),e.to()};}
    static void addItem(Player p,Object why,int id,long count,Object from){p.adena+=count;}
}
class PhantomHuntersConfig {static boolean HUNTER_LEVEL_PACTS;static int HUNTER_LEVEL_PACT_SHARE=25,HUNTER_LEVEL_PACT_GAP=2;}
class World {
    static Map<Integer,Player> ids=new HashMap<>();
    static void put(Player p){ids.put(p.id,p);}static void drop(Player p){ids.remove(p.id);}
    static Player getPlayer(int id){return ids.get(id);}
    static Player getPlayer(String name){return ids.values().stream().filter(p->p.name.equals(name)).findFirst().orElse(null);}
}
class ExperienceData {
    static ExperienceData getInstance(){return new ExperienceData();}
    long getExpForLevel(int level){return level*1000L;}int getMaxLevel(){return 86;}
}
class GlobalVariablesManager {
    static Map<String,Object> vars=new ConcurrentHashMap<>();
    static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
    Map<String,Object> getSet(){return vars;}void set(String k,Object v){vars.put(k,v);}void remove(String k){vars.remove(k);}
    String getString(String k,String other){final Object v=vars.get(k);return v==null?other:String.valueOf(v);}
    long getLong(String k,long other){final Object v=vars.get(k);return v==null?other:Long.parseLong(String.valueOf(v));}
}
class PhantomGlobals {static void save(String... names){}}
class PhantomWorldTime {static PhantomWorldTime getInstance(){return new PhantomWorldTime();}long scaled(Player h,long before,long amount){return amount;}void withhold(Player h,long amount){}}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return p.bot;}static boolean isPhantomAccount(Player p){return p.bot;}static final Set<Player> quiet=new HashSet<>();boolean isSecret(Player p){return quiet.contains(p);}
}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean isHunter(Player p){return p.bot;}}
class PhantomRelations {
    static double grudge;static boolean enemy;
    static PhantomRelations getInstance(){return new PhantomRelations();}
    boolean isEnemy(Player h,Player p){return enemy;}double grudge(Player h,Player p){return grudge;}
}
class PhantomChat {
    static List<String> said=new ArrayList<>();
    static PhantomChat getInstance(){return new PhantomChat();}
    void hunterEvent(Player h,Player p,String kind,String what,String line,long gap,boolean whisper){assert whisper&&!line.isBlank();said.add(kind);}
}
class ThreadPool {
    static List<Runnable> jobs=new ArrayList<>(),later;
    // later — сюда складываются отложенные задачи, пока тест их ждёт.
    static void execute(Runnable r){r.run();}static void schedule(Runnable r,long after){if(later!=null)later.add(r);}
    static void flush(){final var all=later;later=null;all.forEach(Runnable::run);}
    static void scheduleAtFixedRate(Runnable r,long after,long every){jobs.add(r);}static void tick(){for(var r:jobs)r.run();}
}
class Rnd {static int get(int n){return n-1;}}
class DatabaseFactory {static Connection getConnection() throws SQLException {if(Db.broken)throw new SQLException("off");return Db.open();}}
class Db {
    static String name="Rain";static int level=10;static boolean broken,lost;static java.sql.Date born;
    static Connection open(){return fake(Connection.class,(m,a)->fake(PreparedStatement.class,(m2,a2)->m2.equals("executeQuery")?rows():null));}
    static ResultSet rows(){return fake(ResultSet.class,(m,a)->switch(m){case "next"->true;case "getString"->name;case "getInt"->level;case "getDate"->born;default->null;});}
    interface Call {Object on(String method,Object[] args);}
    static <T> T fake(Class<T> type,Call call){
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->call.on(m.getName(),a)));
    }
}
"""


if __name__ == "__main__":
    unittest.main()
