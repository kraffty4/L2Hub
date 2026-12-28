# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сезон Олимпиады High Five, очереди пешек и мечта о геройстве (docs/PHANTOMS.md, §4.196). Настоящий код модуля, сервер — заглушки."""
import json
from pathlib import Path
import re
import unittest

from l2hub import brain

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")
SEASON = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/mechanics/olympiad/L2HubOlympiadSeason.java"
PATCH = ROOT / "patches/ct26_highfive/0686-olympiad-season.patch"


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import "))).replace("public final class", "final class")


def dream_source():
    """В одном файле нет пакетов: вложенные имена модели — полностью."""
    src = body(source("HeroDream"))
    for name in ("Dream", "Fight", "Outcome", "Step"):
        src = re.sub(rf"(?<![\w.\"]){name}(?=[ .>;)])", f"PhantomHeroDreamModel.{name}", src)
    return src


class SeasonTest(unittest.TestCase):
    def test_border(self):
        run_java(self, """
class Check { public static void main(String[] a){
    // Сервер был выключен в конце сезона: срок не переносится, итог — вскоре после старта.
    assert L2HubOlympiadSeason.overdue(1000,1000) && L2HubOlympiadSeason.endDelay(1000,900000000)==60000;
    assert !L2HubOlympiadSeason.overdue(1001,1000) && L2HubOlympiadSeason.endDelay(5000,1000)==4000;
    var c=new L2HubOlympiadSeason.Closing();
    assert !c.ready(false,1000) && !c.ready(false,600000) && c.ready(true,700000);
    // Зависший бой сезон не держит, а следующий сезон ждёт свои бои заново.
    assert !c.ready(false,800000) && !c.ready(false,1699999) && c.ready(false,1700000);
    assert !c.ready(false,1700001);
}}
""" + body(SEASON.read_text(encoding="utf8")))

    def test_monthly_snapshot_stays_in_transaction(self):
        """TRUNCATE в MariaDB фиксирует героя даже при откате последующей смены периода."""
        change = PATCH.with_name("0776-olympiad-month-transaction.patch").read_text(encoding="utf8")
        statements = re.findall(r'^\+\s*private static final String OLYMPIAD_MONTH_CLEAR = "([^"]+)";$', change, re.M)
        self.assertEqual(statements, ["DELETE FROM olympiad_nobles_eom"])
        closing = PATCH.read_text(encoding="utf8")
        start = closing.index("try (DatabaseFactoryShare share = new DatabaseFactoryShare())")
        end = closing.index("share.commit();", start)
        block = closing[start:end]
        self.assertLess(block.index("computeNewHeroes("), block.index("updateMonthlyData();"))
        self.assertLess(block.index("updateMonthlyData();"), block.index("saveOlympiadStatus();"))

    def test_patch_order(self):
        """Порядок записи в патче: за ним — потерянные герои, очки и сезон после сбоя."""
        added = [line[1:].strip() for line in PATCH.read_text(encoding="utf8").splitlines() if line.startswith("+") and not line.startswith("+++")]
        for line in ("if (_olympiadEnd == 0)", "if (_period != 0)", "nobleInfo.set(CHANGED, true);",
                     "OlympiadManager.getInstance().clearRegistered();", "ThreadPool.execute(Olympiad.getInstance()::saveChangedNobles);",
                     "public synchronized boolean registerNoble(Player player, CompetitionType type)", "OlympiadTeamsParticipants = 2"):
            self.assertIn(line, added)
        # Срок проверки — раньше записи состояния, пометка «записано» — после записи.
        after = "\n".join(line[1:].strip() for line in PATCH.read_text(encoding="utf8").splitlines() if line[:1] in " +")
        self.assertRegex(after, r"_validationEnd = _newValidationEnd;\nsaveOlympiadStatus\(\);\nshare\.commit\(\);")
        # Итог подводится один раз: база молчит — позже; сорвалась запись — сперва спросить у базы, прошла ли она.
        self.assertLess(after.index("final int saved = _unsure ? savedPeriod() : 0;"), after.index("if (unsavedNobles() || !sortHerosToBe())"))
        self.assertLess(after.index("if (unsavedNobles() || !sortHerosToBe())"), after.index("new DatabaseFactoryShare()"))
        self.assertLess(after.index("share.commit();"), after.index("ROUND_S1_OF_THE_GRAND_OLYMPIAD_GAMES_HAS_NOW_ENDED"))
        self.assertRegex(after, r"statement\.close\(\);\n//[^\n]+\nnobleInfo\.set\(\"to_save\", false\);")
        self.assertRegex(after, r"setNewOlympiadEnd\(\);\n//[^\n]+\nsaveOlympiadStatus\(\);\ninit\(\);")


class QueueTest(unittest.TestCase):
    def test_model(self):
        run_java(self, QUEUE + body(source("OlympiadQueueModel")))

    def test_control(self):
        """Настоящий PhantomOlympiad: записи, команды и выход из пустой очереди."""
        src = source("Olympiad")
        cut = src[src.index("\tsynchronized void control("):src.index("\t/**", src.index("private void leaveStaleQueues("))]
        leave = src.index("\tboolean leaveQueue(")
        cut += src[leave:src.index("\n\t}", leave) + 3] + "\n"
        self.assertIn("PhantomHeroDream.dreams(hunter)", cut)
        run_java(self, CONTROL + "class PhantomOlympiad {\n" + CONTROL_HEAD + cut + "}\n" + body(source("OlympiadQueueModel")))

    def test_compat(self):
        for cid in MODS:
            src = (ROOT / "phantoms" / cid / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java").read_text(encoding="utf8")
            for sign in ("boolean olympiadRegister(Player player, boolean classed)", "int olympiadQueue(Player player)",
                         "int olympiadClassQueue(int classId)", "int[] olympiadTeams()", "boolean olympiadRegisterTeam(List<Player> team)", "boolean olympiadTeamReady(Player player)"):
                self.assertEqual(src.count(sign), 1, (cid, sign))
        # Подобранная, но ещё не перенесённая на арену пешка из игры не уходит: это неявка живому сопернику.
        self.assertIn("player.isInOlympiadMode() || (player.getOlympiadGameId() >= 0))", source("HunterManager"))


class DreamTest(unittest.TestCase):
    def test_model(self):
        run_java(self, MODEL + body(source("HeroDreamModel")))

    def test_bridge(self):
        run_java(self, BRIDGE + dream_source() + body(source("HeroDreamModel")) + body(source("OlympiadQueueModel")))

    def test_lines_have_english(self):
        speech, src = (source(n) for n in ("Speech", "HeroDream"))
        lines = [part for row in src.splitlines() if "_LINES = {" in row for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 12)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)

    def test_wiring(self):
        """Мечта трогает деньги и заточку только через эти места."""
        self.assertIn("PhantomHeroDream.getInstance().fulfilled(player);", source("HeroClaim"))
        self.assertIn("PhantomHeroDream.saving(player) > 0", source("Seasonal"))
        self.assertIn("spareAdena(player) - PhantomHeroDream.saving(player)", source("ClanHall", "ct26_highfive"))
        self.assertIn("PhantomHeroDream.saving(player)", source("HunterOutfit"))
        olympiad = source("Olympiad")
        self.assertEqual((olympiad.count("offStadium(player)"), olympiad.count("onStadium(player, opponent(player))")), (1, 1))
        for name in ("Relations", "Chat"):
            self.assertIn("PhantomHeroDream", source(name))

    def test_switches(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for sid, key in (("olyclassed", "HunterOlympiadClassed"), ("olyteams", "HunterOlympiadTeams"), ("herodream", "HunterHeroDream")):
            switch, = [s for s in table["switches"] if s["id"] == sid]
            self.assertEqual((switch["key"], switch["chronicles"]), (key, ["ct26_highfive"]))
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'config.getBoolean("{key}", false)', config)
        self.assertIn("\nHunterHeroDreamShare = 15\n", ini)

    def test_brain(self):
        full = {"step": "fight", "fights": 9, "wins": 5, "tries": 1, "losses": 2, "you": False, "rival": "Snow"}
        self.assertIn("побед 5 из 9", brain.dream_fact(full))
        self.assertIn("реванша с Snow", brain.dream_fact(full))
        self.assertIn("обыграл тебя", brain.dream_fact({**full, "you": True}))
        for junk in (None, "x", {}, {"step": "other"}):
            self.assertEqual(brain.dream_fact(junk), "")
        self.assertNotIn("За сезон", brain.dream_fact({"step": "wait", "fights": 2, "wins": 5}))


QUEUE = """
class Check { public static void main(String[] a){
    // Выключено, обидчик в общей очереди — общая.
    assert !PhantomOlympiadQueueModel.classed(false,3,9,2,0,true,0);
    assert !PhantomOlympiadQueueModel.classed(true,3,9,2,1,true,0);
    // В классе ждут или там обидчик — туда. Обидчик другого класса своей очередью не поможет.
    assert PhantomOlympiadQueueModel.classed(true,1,1,2,0,false,99);
    assert PhantomOlympiadQueueModel.classed(true,0,1,2,2,true,99);
    assert !PhantomOlympiadQueueModel.classed(true,0,1,2,2,false,0);
    // Самим — только если дворян класса хватит на порог.
    assert PhantomOlympiadQueueModel.classed(true,0,2,2,0,false,0) && !PhantomOlympiadQueueModel.classed(true,0,2,2,0,false,33);
    assert !PhantomOlympiadQueueModel.classed(true,-1,4,5,0,false,0) && !PhantomOlympiadQueueModel.classed(true,0,1,1,0,false,0);
    // 3×3: одна команда ждёт — нужна вторая; набирается целиком или никак.
    assert PhantomOlympiadQueueModel.teams(1,2,3,99)==1 && PhantomOlympiadQueueModel.teams(1,2,2,0)==0;
    assert PhantomOlympiadQueueModel.teams(0,2,6,9)==2 && PhantomOlympiadQueueModel.teams(0,2,6,10)==0 && PhantomOlympiadQueueModel.teams(0,2,5,0)==0;
    assert PhantomOlympiadQueueModel.teams(2,2,9,0)==0 && PhantomOlympiadQueueModel.teams(0,0,9,0)==2;
}}
"""

CONTROL_HEAD = """
    static final java.util.logging.Logger LOGGER=java.util.logging.Logger.getLogger("t");
    static final long QUEUE_PATIENCE = 900000;
    final Map<Integer, Long> _queued = new java.util.concurrent.ConcurrentHashMap<>();
    static final long CONTROL_GAP = 60000;
    long _lastControl;
"""

CONTROL = """
class Check {
    static List<Player> all(int n){final var list=new ArrayList<Player>();World.map.clear();for(int i=1;i<=n;i++){final var p=new Player(i,i%2==0?88:94);list.add(p);World.map.put(i,p);}return list;}
    static long count(int q){return World.map.values().stream().filter(p->p.queue==q).count();}
    public static void main(String[] a){
        java.util.logging.Logger.getLogger("t").setLevel(java.util.logging.Level.OFF);
        PhantomHuntersConfig.HUNTER_OLYMPIAD_CHANCE=100;
        var hunters=all(8); var oly=new PhantomOlympiad(); long now=1000000;
        // Новые ключи выключены — всё как раньше: общая очередь, не больше предела.
        oly.control(hunters,now);
        assert count(1)==5 && count(2)==0 && count(3)==0 : count(1);
        // Один записался сразу, лучник ждёт покупки стрел в городе.
        hunters=all(2); hunters.get(0).empty=true; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert hunters.get(0).queue==0 && hunters.get(1).queue==1;
        hunters.get(0).empty=false;
        oly.control(hunters,now+=120000);
        assert count(1)==2;
        // Живая команда ждёт соперников: одна тройка, без второго хилера.
        PhantomHuntersConfig.HUNTER_OLYMPIAD_TEAMS=true; PhantomHuntersConfig.HUNTER_OLYMPIAD_CHANCE=0;
        hunters=all(8); hunters.forEach(p->p.healer=p.id<=4); PhantomCompat.teams=1; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert count(3)==3 : count(3);
        assert World.map.values().stream().filter(p->p.queue==3&&p.healer).count()<=1;
        // Без болтов тройку не собрать, после покупки идёт вся команда.
        hunters=all(3); hunters.get(0).empty=true; PhantomCompat.teams=1; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert count(3)==0;
        hunters.get(0).empty=false;
        oly.control(hunters,now+=120000);
        assert count(3)==3;
        // Мечтатели без очков стоят в списке первыми, но тройку не срывают: её набирают из годных.
        hunters=all(8); for(int i=0;i<4;i++){hunters.get(i).dream=true;PhantomCompat.spent.add(hunters.get(i).id);} PhantomCompat.teams=1; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert count(3)==3 && World.map.values().stream().noneMatch(p->p.queue==3&&PhantomCompat.spent.contains(p.id)) : count(3);
        PhantomCompat.spent.clear();
        // Три свободных места есть, а двух команд нет — никто не записан зря.
        hunters=all(3); PhantomCompat.teams=0; oly=new PhantomOlympiad();
        for(int i=0;i<200;i++)oly.control(hunters,now+=120000);
        assert count(3)==0;
        PhantomHuntersConfig.HUNTER_OLYMPIAD_TEAMS=false;
        // Мечтатель идёт без броска и первым.
        hunters=all(8); hunters.get(6).dream=true; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert hunters.get(6).queue==1 && count(1)==1;
        // Обидчик ждёт в своём классе — мечтатель туда же; четверть часа без боя — выходит.
        PhantomHuntersConfig.HUNTER_OLYMPIAD_CLASSED=true;
        hunters=all(8); hunters.get(0).dream=true; hunters.get(0).rival=hunters.get(2); hunters.get(2).queue=2; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert hunters.get(0).queue==2;
        hunters.get(0).dream=false;
        oly.control(hunters,now+=600000);
        assert hunters.get(0).queue==2;
        oly.control(hunters,now+=400000);
        assert hunters.get(0).queue==0;
        // Бои по классу на неделю кончились — общая очередь.
        hunters=all(4); hunters.get(0).dream=true; hunters.get(2).queue=2; PhantomCompat.refuseClassed=true; oly=new PhantomOlympiad();
        oly.control(hunters,now+=120000);
        assert hunters.get(0).queue==1;
    }
}
class Player {
    final int id,base;int queue;boolean dream,healer,empty;Player rival;
    Player(int i,int b){id=i;base=b;}
    int getObjectId(){return id;}String getName(){return "P"+id;}int getLevel(){return 80;}int getBaseClass(){return base;}boolean isNoble(){return true;}void setNoble(boolean b){}int getOlympiadGameId(){return -1;}Player getClan(){return null;}
    boolean isInOlympiadMode(){return false;}Player getPlayerClass(){return this;}int level(){return 3;}Object getActiveWeaponInstance(){return this;}
}
class World { static final Map<Integer,Player> map=new HashMap<>();static Player getPlayer(int id){return map.get(id);}static Collection<Player> getPlayers(){return map.values();} }
class PhantomHuntersConfig { static boolean HUNTER_OLYMPIAD=true,HUNTER_OLYMPIAD_CLASSED,HUNTER_OLYMPIAD_TEAMS,HUNTER_COMBAT_FIXES=true;static int HUNTER_OLYMPIAD_MAX=5,HUNTER_OLYMPIAD_CHANCE,HUNTER_OLYMPIAD_LEVEL=76; }
class OlympiadConfig { static boolean OLYMPIAD_ENABLED=true;static int OLYMPIAD_CLASSED=2; }
class Olympiad { static Olympiad getInstance(){return new Olympiad();}boolean inCompPeriod(){return true;}boolean isOlympiadEnd(){return false;} }
class PhantomCompat {
    static int teams;static boolean refuseClassed;static final Set<Integer> spent=new HashSet<>();static boolean olympiadTeamReady(Player p){return !spent.contains(p.id);}
    static boolean olympiadRegister(Player p,boolean classed){if(classed&&refuseClassed)return false;p.queue=classed?2:1;return true;}
    static boolean olympiadRegistered(Player p){return p.queue>0;}static int olympiadQueue(Player p){return p.queue;}
    static boolean olympiadUnregister(Player p){p.queue=0;return true;}
    static int olympiadClassQueue(int c){return (int)World.map.values().stream().filter(p->p.queue==2&&p.base==c).count();}
    static int[] olympiadTeams(){return new int[]{teams,2};}
    static boolean olympiadRegisterTeam(List<Player> team){team.forEach(p->p.queue=3);teams++;return true;}
}
class PhantomHeroDream {
    static boolean dreams(Player p){return p.dream;}static PhantomHeroDream getInstance(){return new PhantomHeroDream();}
    Player rival(Player p){return p.dream?p.rival:null;}int rivalQueue(Player p){final Player r=rival(p);return r==null?0:r.queue;}
}
class PhantomHunterOutfit { static boolean outOfAmmo(Player p){return p.empty;} }
class PhantomHeroClaim { static boolean wantsTown(Player p,PhantomTemplate t,long now){return false;} }
class PhantomEvents { static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;} }
class PhantomRaid { static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;} }
class PhantomSiege { static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return false;}static boolean soon(Object clan,long now){return false;} }
class PhantomTemplate { enum Role{HEALER,OTHER} final Role role;PhantomTemplate(Role r){role=r;}Role getRole(){return role;}double getTemper(){return 1;}boolean isHunter(){return true;} }
class PhantomData { static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate(World.getPlayer(Integer.parseInt(n.substring(1))).healer?PhantomTemplate.Role.HEALER:PhantomTemplate.Role.OTHER);} }
class PhantomManager { static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return true;} }
class PhantomRelations { static boolean isHunter(Player p){return true;} }
class Rnd { static final Random R=new Random(1);static int get(int n){return R.nextInt(n);}static double get(double n){return R.nextDouble()*n;}static boolean nextBoolean(){return true;} }
class PhantomChat { static PhantomChat getInstance(){return new PhantomChat();}String hunterShout(Player p,String t){return t;} }
"""

MODEL = """
class Check { public static void main(String[] a){
    var d=PhantomHeroDreamModel.Dream.start(3);
    // Первый обидчик запоминается, следующий его не вытесняет.
    var f=PhantomHeroDreamModel.after(d,false,7,"Snow"); assert f.outcome()==PhantomHeroDreamModel.Outcome.LOST && f.dream().rival()==7 && f.dream().losses()==1;
    f=PhantomHeroDreamModel.after(f.dream(),false,8,"Rain"); assert f.dream().rival()==7 && f.dream().losses()==1 && f.outcome()==PhantomHeroDreamModel.Outcome.LOST;
    f=PhantomHeroDreamModel.after(f.dream(),false,7,"Snow"); assert f.outcome()==PhantomHeroDreamModel.Outcome.LOST_AGAIN && f.dream().losses()==2;
    f=PhantomHeroDreamModel.after(f.dream(),true,8,"Rain"); assert f.outcome()==PhantomHeroDreamModel.Outcome.WON && f.dream().rival()==7;
    assert f.dream().fights()==4 && f.dream().wins()==1;
    // Запись переживает перезапуск; кривая — не мечта.
    assert f.dream().equals(PhantomHeroDreamModel.decode(PhantomHeroDreamModel.encode(f.dream())));
    for(String bad:new String[]{null,"","1:2:3","1:0:1:2:0:0::0:0:0","1:0:1:1:0:7::0:0:0","1:0:1:1:0:0:Snow:0:0:0","x:0:1:1:0:0::0:0:0","1:0:-1:-1:0:0::0:0:0"}) assert PhantomHeroDreamModel.decode(bad)==null:bad;
    // Новый сезон: счёт с нуля, обидчик помнится. Пропавшего два сезона сменяет новый.
    var next=f.dream().at(4); assert next.fights()==0 && next.tries()==1 && next.rival()==7;
    assert PhantomHeroDreamModel.after(next,false,8,"Rain").dream().rival()==7;
    assert PhantomHeroDreamModel.after(next.at(5),false,8,"Rain").dream().rivalName().equals("Rain");
    assert next.at(5).tries()==1 : "сезон без боёв — не попытка";
    var even=PhantomHeroDreamModel.after(next,true,7,"Snow"); assert even.outcome()==PhantomHeroDreamModel.Outcome.REVENGE && even.dream().rival()==0 && even.dream().revenges()==1;
    assert PhantomHeroDreamModel.decode(PhantomHeroDreamModel.encode(even.dream())).equals(even.dream());
    // Соперника не узнали: счёт идёт, обидчика нет.
    assert PhantomHeroDreamModel.after(d,false,0,"").dream().rival()==0;
    // Геройство: удачный сезон не попадает в неудачные, забрал ли он его до нового сезона или после.
    assert f.dream().hero(true).at(4).tries()==0 && next.hero(false).tries()==0 && next.hero(false).heroes()==1;
    assert PhantomHeroDreamModel.enchantGoal(9,3,0)==9 && PhantomHeroDreamModel.enchantGoal(9,3,1)==3 && PhantomHeroDreamModel.enchantGoal(2,3,1)==2;
    int n=0; for(int i=0;i<2000;i++) if(PhantomHeroDreamModel.chosen("Hunter"+i,15)) n++; assert n>200&&n<400:n;
    assert !PhantomHeroDreamModel.chosen("Any",0) && PhantomHeroDreamModel.chosen("Any",100);
    var S=PhantomHeroDreamModel.Step.class; 
    assert PhantomHeroDreamModel.step(true,true,true,true,true,true).code.equals("claim") && PhantomHeroDreamModel.step(false,false,false,false,false,true).code.equals("noble");
    assert PhantomHeroDreamModel.step(false,true,true,true,false,true).code.equals("enchant") && PhantomHeroDreamModel.step(false,true,true,true,true,true).code.equals("fight") && PhantomHeroDreamModel.step(false,true,true,true,true,false).code.equals("wait");
}}
"""

BRIDGE = """
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.*;
class Check {
    static PhantomHeroDream d;
    static void fight(Player who,Player rival,boolean won,boolean lost){d.onStadium(who,rival);d.onStadium(who,null);if(won)Olympiad.won.merge(who.id,1,Integer::sum);if(lost)Olympiad.lost.merge(who.id,1,Integer::sum);d.offStadium(who);d.offStadium(who);}
    static String saved(){return String.valueOf(GlobalVariablesManager.vars.get("L2HubHeroDream_Pine"));}
    static PhantomHeroDream make()throws Exception{final var c=PhantomHeroDream.class.getDeclaredConstructor();c.setAccessible(true);return c.newInstance();}
    public static void main(String[] a)throws Exception{
        Logger.getLogger("PhantomHeroDream").setLevel(Level.OFF);
        final Player pine=new Player(1,"Pine",true),snow=new Player(7,"Snow",false),bot=new Player(8,"Rain",true);
        World.map.put(1,pine);World.map.put(7,snow);World.map.put(8,bot);
        d=make();
        // Ключ выключен: ничего не помнит и ни на что не влияет.
        fight(pine,snow,false,true);
        assert GlobalVariablesManager.vars.isEmpty() && PhantomHeroDream.saving(pine)==0 && PhantomHeroDream.enchantGoal(pine,9,3)==9;
        PhantomHuntersConfig.HUNTER_HERO_DREAM=true;
        assert PhantomHeroDream.dreams(pine) && !PhantomHeroDream.dreams(snow);
        // Проиграл живому: запомнил, сказал, ищет его очередь.
        fight(pine,snow,false,true);
        assert saved().equals("3:0:1:0:0:7:Snow:1:3:0"):saved();
        assert PhantomChat.said.equals(List.of("OLY_LOST")) && d.rival(pine)==snow;
        snow.queue=2;assert d.rivalQueue(pine)==2;
        // Ничья, неявка: счёт побед и поражений стоит — боя не было.
        fight(pine,snow,false,false);assert saved().startsWith("3:0:1:0");
        // Перезапуск: всё из базы, реванш засчитан и попал в летопись.
        d=make();
        fight(pine,snow,true,false);
        assert saved().equals("3:0:2:1:0:0::0:0:1") && PhantomNews.posted==1 && PhantomChat.said.getLast().equals("OLY_REVENGE"):saved();
        // Проиграл пешке — молчит, но помнит.
        final int said=PhantomChat.said.size();fight(pine,bot,false,true);assert PhantomChat.said.size()==said && d.rival(pine)==bot;
        // Копит на свитки, посреди сезона выше безопасной не точит, между сезонами — как обычно.
        assert PhantomHeroDream.saving(pine)==500;
        Olympiad.done=3;assert PhantomHeroDream.enchantGoal(pine,9,3)==3;Olympiad.ended=true;assert PhantomHeroDream.enchantGoal(pine,9,3)==9;
        PhantomHuntersConfig.HUNTER_ENCHANT=false;assert PhantomHeroDream.saving(pine)==0;PhantomHuntersConfig.HUNTER_ENCHANT=true;
        // Забрал геройство в проверку: сезон не неудача.
        d.fulfilled(pine);Olympiad.cycle=4;Olympiad.ended=false;assert saved().startsWith("3:0:0:0:1:8:Rain"):saved();
        fight(pine,snow,true,false);assert saved().startsWith("4:0:1:1:1:8:Rain"):saved();
        // Мозгам — только шаг, счёт и обидчик; ключ выключили — записи целы, влияния нет.
        final var sb=new StringBuilder();d.json(sb,pine,snow);assert sb.toString().equals("\\"herodream\\":{\\"step\\":\\"wait\\",\\"fights\\":1,\\"wins\\":1,\\"tries\\":0,\\"losses\\":1,\\"you\\":false,\\"rival\\":\\"Rain\\"},"):sb;
        // Долю мечтателей снизили: начавший путь его не бросает.
        final PhantomHeroDream one=PhantomHeroDream.getInstance();one.onStadium(pine,snow);Olympiad.lost.merge(1,1,Integer::sum);one.offStadium(pine);
        PhantomHuntersConfig.HUNTER_HERO_DREAM_SHARE=0;assert !PhantomHeroDream.dreams(new Player(9,"New",true)) && PhantomHeroDream.dreams(pine);
        PhantomHuntersConfig.HUNTER_HERO_DREAM=false;assert !PhantomHeroDream.dreams(pine) && d.rival(pine)==null;
        final int size=sb.length();d.json(sb,pine,snow);assert sb.length()==size && !saved().equals("null");
        PhantomHuntersConfig.HUNTER_HERO_DREAM=true;
        // Баф арены: Berserker против мага меняется на бег, у мага и против меча — как было.
        final int[] zerk={4352,2},haste={4357,2};
        assert d.arenaBuff(pine,snow,zerk)==zerk && d.arenaBuff(pine,snow,haste)==haste;snow.mage=true;assert d.arenaBuff(pine,snow,zerk)[0]==4342;pine.mage=true;assert d.arenaBuff(pine,snow,zerk)==zerk;
        // Шёпот: спросили — ответил; чужой вопрос не его.
        assert PhantomHeroDream.onWhisper(snow,pine,"О чём мечтаешь?") && !PhantomHeroDream.onWhisper(snow,pine,"продай меч") && PhantomCompanionManager.last.startsWith("Хочу стать героем."):PhantomCompanionManager.last;
    }
}
class Player {
    final int id;final String name;final boolean bot;boolean mage;int queue;Player(int i,String n,boolean b){id=i;name=n;bot=b;}
    int getObjectId(){return id;}String getName(){return name;}boolean isMageClass(){return mage;}boolean isNoble(){return true;}Player getPlayerClass(){return this;}int level(){return 3;}
    Item getActiveWeaponItem(){return new Item();}
}
class Item { Object getItemType(){return "SWORD";} }
class World { static final Map<Integer,Player> map=new HashMap<>();static Player getPlayer(int id){return map.get(id);} }
class Hero { static Hero getInstance(){return new Hero();}boolean isHero(int i){return false;}boolean isUnclaimedHero(int i){return false;} }
class Olympiad {
    static final Map<Integer,Integer> won=new HashMap<>(),lost=new HashMap<>();static int cycle=3,done;static boolean ended;
    static Olympiad getInstance(){return new Olympiad();}int getCurrentCycle(){return cycle;}boolean isOlympiadEnd(){return ended;}boolean inCompPeriod(){return false;}
    int getCompetitionWon(int i){return won.getOrDefault(i,0);}int getCompetitionLost(int i){return lost.getOrDefault(i,0);}int getCompetitionDone(int i){return done;}
}
class PhantomHuntersConfig { static boolean HUNTER_HERO_DREAM,HUNTER_OLYMPIAD=true,HUNTER_ENCHANT=true;static int HUNTER_HERO_DREAM_SHARE=100; }
class GlobalVariablesManager { static final Map<String,Object> vars=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}Map<String,Object> getSet(){return vars;}void set(String k,Object v){vars.put(k,v);}void remove(String k){vars.remove(k);} }
class PhantomGlobals { static void save(String... v){} }
class PhantomDreams { static boolean known=true;static boolean confides(Player h,Player p){return known;}static String joke(){return "шутка";} }
class ThreadPool { static void execute(Runnable r){r.run();} }
class Rnd { static int get(int n){return 0;} }
class PhantomTemplate {}
class PhantomData { static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate();} }
class PhantomHunterOutfit { static Object want(Player p,PhantomTemplate t){return null;} static boolean caster(Player p){return p.isMageClass();} }
class PhantomEnchant { static Object next(Player p,int t){return null;}static int temper(String n){return 0;}static long left(Player p){return 500;} }
class PhantomManager { static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.bot;}boolean isSecret(Player p){return false;} }
class PhantomRelations { static boolean isHunter(Player p){return p.bot;} }
class PhantomCompat { static int olympiadQueue(Player p){return p.queue;} }
class PhantomNews { static int posted;static void post(String k,String t,String w,Player p){posted++;} }
class PhantomSpeech { static boolean en(){return false;} }
class PhantomWallet { static boolean mayAnswer(Player p,Player h){return true;} }
class PhantomCompanionManager { static String last;static void whisper(Player f,Player t,String s){last=s;} }
class PhantomChat { static final List<String> said=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}void hunterEvent(Player h,Player o,String k,String w,String f,long c,boolean s){said.add(k);}String hunterShout(Player h,String s){return s;} }
class FakePlayerBrain { static StringBuilder field(StringBuilder sb,String k,String v){return sb.append('"').append(k).append("\\":\\"").append(v).append('"');} }
"""


if __name__ == "__main__":
    unittest.main()
