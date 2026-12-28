# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Осады фортов пешками (docs/PHANTOMS.md, 4.245): патч Mobius 0742, решения PhantomFortModel и обвязка на заглушках."""
import json
import os
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

if __package__:
    from .test_clan_trials import body
    from .test_hunter_market_chat import ROOT, method, run_java, source
else:
    from test_clan_trials import body
    from test_hunter_market_chat import ROOT, method, run_java, source

sys.path.insert(0, str(ROOT / "launcher"))
from l2hub.patching import apply_patch  # noqa: E402

H5 = "ct26_highfive"
KEYS = {"forts": "HunterForts", "fortsplayer": "HunterFortsPlayerOwned"}

SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
SIEGE = "java/org/l2jmobius/gameserver/mechanics/siege/FortSiege.java"
BUILDS = {"ct26_highfive": "L2J_Mobius_CT_2.6_HighFive", "epilogue": "L2J_Mobius_CT_2.4_Epilogue"}


def cut(text, start, tabs=1):
    """Кусок класса от подписи до закрывающей скобки на том же отступе."""
    at = text.index("\t" * tabs + start)
    return text[at:text.index("\n" + "\t" * tabs + "}\n", at) + tabs + 3]


def nested(code, model, *names):
    """Вложенные типы правил без import."""
    return re.sub(r"(?<![\w.])(" + "|".join(names) + r")\b", rf"Phantom{model}.\1", code)


def chain(text):
    """Настоящая цепочка до начала осады: таймеры, запись, отмена, начало."""
    text = re.sub(r"(?m)^.*PhantomHorde\.beforeSiege\(.*\n", "", text)  # врезка орды к цепочке не относится
    begin = cut(text, "public void startSiege()")
    begin = begin[:begin.index("		_isInProgress = true;")] + "		_isInProgress = true;started=Clock.now;\n	}\n"
    field = "volatile int _startChain = 0;" if "_startChain" in text else ""
    return field + cut(text, "public class ScheduleStartSiegeTask") + begin + cut(text, "private void removeSiegeClan(int clanId)") + cut(text, "public void startAutoTask(boolean setTime)")


class FortsTest(unittest.TestCase):
    def test_start_chain(self):
        """Все отменили запись — ни торговец не исчезает, ни новая осада не начинается раньше своего часа."""
        for cid, build in BUILDS.items():
            path = SERVERS / cid / build / SIEGE
            if not path.is_file():
                self.skipTest("Нужны исходники сервера")
            before = path.read_text(encoding="utf-8")
            with tempfile.TemporaryDirectory() as tmp:
                to = Path(tmp) / SIEGE
                to.parent.mkdir(parents=True)
                shutil.copyfile(path, to)
                if "_startChain" not in before:
                    # Ошибка настоящая: без патча остаток цепочки делает и то и другое.
                    run_java(self, CHAIN.replace("//CODE", chain(before)).replace("FIXED", "false"))
                    apply_patch(Path(tmp), ROOT / f"patches/{cid}/0742-fort-start-chain.patch")
                run_java(self, CHAIN.replace("//CODE", chain(to.read_text(encoding="utf-8"))).replace("FIXED", "true"))

    def test_switches(self):
        """Оба ключа выключены и в ядре, и на High Five, пока не проверено вживую; выключатели — на странице кланов пешек."""
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        own = json.loads((ROOT / f"phantoms/{H5}/config.json").read_bytes())
        clans = next(page for page in table["pages"] if page["id"] == "clans")
        for sid, key in KEYS.items():
            switch, = (one for one in table["switches"] if one["id"] == sid)
            self.assertEqual((switch["key"], switch["chronicles"], switch["bulk"]), (key, [H5], False))
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'config.getBoolean("{key}", false)', config)
            self.assertIn(f'"{key}": "False"', json.dumps(own))
            self.assertTrue(any(sid in sub.get("ids", []) for sub in clans["subs"]))

    def test_model(self):
        """Правила похода и боя."""
        run_java(self, MODEL + body(source("FortModel")))

    def test_tactics(self):
        """Тактика штурма: волны, отход, порядок командиров, строй, общая цель, пачки, крыша, хватило бы меньших сил."""
        run_java(self, TACTICS + nested(body(source("FortTactics")), "FortModel", "Commander") + body(source("FortModel")) + body(source("RetreatModel")))

    def test_host(self):
        """Обвязка тактики: волна уходит и возвращается целиком, танк снимает стражу с лекаря, сбитого командира больше не бьют."""
        host = "".join(method("FortHost", sig, H5) for sig in ("private void waves(", "private static void send(", "synchronized void order(", "boolean follows()", "private boolean canReturn()", "int cutOff()", "private boolean watch(", "private String deeds(", "boolean waits(Player player, long now)"))
        fort = "".join(method("Fort", sig, H5) for sig in ("private static boolean taunt(", "private static Skill usable(", "private static void holdFire("))
        run_java(self, HOST.replace("//CODE", nested(host, "FortTactics", "Man", "Arm", "Word", "Aim", "Fetch") + fort) + nested(body(source("FortTactics")), "FortModel", "Commander") + body(source("FortModel")) + body(source("RetreatModel")))
        drive = method("Fort", "Drive drive(", H5)
        self.assertLess(drive.index("(known == null) && !room(player)"), drive.index("join(player, now)"))
        # Отдых посреди боя: стража для саппорта не мобы, и обычный ход сажал бы лекаря под удары.
        self.assertNotIn("rest(", method("Support", "static boolean stormAct("))

    def test_home(self):
        """Дорогу назад считают один раз на место: заново — когда встал лагерь или открылся штаб. Отступающий идёт по ней, а не телепортируется."""
        host = "".join(method("FortHost", sig, H5) for sig in ("synchronized void homeward(", "PhantomFortPath home()"))
        run_java(self, HOME.replace("//CODE", host + method("Fort", "private void muster(", H5)))

    def test_leader(self):
        """Живой глава: его слово в клан-чате доходит до войска, лечит его ближайший лекарь, за ним идут по дороге, а не сквозь стены."""
        code = "".join(method("Fort", sig, H5) for sig in ("boolean onClanChat(", "private void nurse(", "private static boolean greet(", "private boolean follow(", "private static boolean near(", "private static boolean strike("))
        run_java(self, LEADER.replace("//CODE", nested(code, "FortTactics", "Word")) + nested(body(source("FortTactics")), "FortModel", "Commander") + body(source("FortModel")) + body(source("RetreatModel")))
        chat = method("Chat", "public void onClanChat(")
        self.assertLess(chat.index("PhantomFort.getInstance().onClanChat(speaker, clan, text)"), chat.index("HUNTER_CLAN_JOIN"))
        for line in ("собираемся у лагеря, ждём тебя", "пошли на командира", "отходим к лагерю", "идём за тобой", "назад отсюда не вывести, бьёмся дальше", "отходим, но не всем есть дорога, остальные бьются"):
            self.assertIn(f'"{line}"', method("Fort", "boolean onClanChat(", H5))
            self.assertIn(f'EN.put("{line}"', source("Speech"))

    def test_recruits(self):
        """Охотников поднимают только на копии базы, ведёт их свой тик, и после боя они остаются в мире."""
        run_java(self, "public class Check{" + method("FortTest", "static boolean copy(", H5) + """
            public static void main(String[] a){String t="?useUnicode=true&x=/l2jmobiush5_no";for(String n:new String[]{"l2jmobiush5_save4","l2jmobiush5_empty"})assert copy("jdbc:mysql://127.0.0.1/"+n+t)&&copy("jdbc:mysql://localhost:3306/"+n):n;for(String n:new String[]{"l2jmobiush5","l2jmobiush5_","l2jmobiusinterlude_save4","other_l2jmobiush5"})assert !copy("jdbc:mysql://127.0.0.1/"+n+t):n;}}""")
        crew = method("FortTest", "void crew(", H5)
        self.assertRegex(crew, r"if \(copy\(DatabaseConfig\.DATABASE_URL\)\)\s*\{\s*recruit\(\);")
        self.assertEqual(source("FortTest", H5).count("recruit();"), 1)
        live = method("FortLive", "void run()", H5)
        self.assertLess(live.index("!copy(DatabaseConfig.DATABASE_URL)"), live.index("arrival()"))
        for sig, call in (("void drive()", "_forts.drive("), ("void dismiss()", "despawn(")):
            code = method("FortTest", sig, H5)
            self.assertLess(code.index("_recruits.contains(one.getKey())"), code.index(call))

    def test_live_mode(self):
        """Режим для живого запускается только самопроверкой, живого не телепортирует, а флаг и лагерь оставляет ему."""
        live = source("FortLive", H5)
        for banned in ("teleToLocation", "acceptPartyJoin", "doPickupItem", "setOwner(", "destroyAllItems"):
            self.assertNotIn(banned, live)
        self.assertNotIn("destroyAllItems", method("Outfit", "static void guest("))
        self.assertIn("!PhantomManager.isPhantomAccount(player)", method("FortLive", "private Player arrival()", H5))
        self.assertEqual(source("Fort", H5).count("PhantomFortLive"), 1)
        self.assertIn('if ("FORTLIVE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))', method("Fort", "void selfTest(", H5))
        self.assertIn('|| "FORTLIVE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))', source("HunterManager"))

    def test_roads(self):
        """Дорога внутри форта: через ворота, по лестнице, вниз прыжком; сквозь стену и дверь штаба — никогда."""
        run_java(self, ROADS + body(source("FortPath")))

    def test_flag(self):
        """Боевой флаг не остаётся у пешки ни при каком выходе из боя, а своё оружие возвращается."""
        code = "".join(method("Fort", sig, H5) for sig in ("static boolean carries(", "private void arms(", "private void rearm(", "private void drop(", "private void disarm()", "void restored(", "private void quit(Player player)"))
        run_java(self, FLAG.replace("//CODE", code) + body(source("FortModel")))

    def test_who(self):
        """Кого зовут на форт: только пешек записанных кланов и только на время боя; форт держит клан и при выключенном ключе; хозяин дома — это живой."""
        code = "".join(method("Fort", sig, H5) for sig in ("private Battle of(", "PhantomSiege.Field battleOf(", "boolean goes(Player player)", "private boolean poor(", "private boolean room(", "boolean soon(", "private static boolean registered(", "boolean holds(", "private static Player head(", "private static boolean home(Clan owner)", "static boolean enabled()"))
        run_java(self, WHO.replace("//CODE", code) + body(source("FortModel")))

    def test_warn(self):
        """В один час у клана и замок, и форт: о каждом пешка предупреждает один раз."""
        run_java(self, WARN.replace("//CODE", method("Siege", "void warn(")) + body(source("SiegeLeave")))

    def test_trip(self):
        """Глава пропал по дороге — поездка забыта; битва за земли — никто не едет; отказали — клан отдыхает."""
        code = "".join(method("Fort", sig, H5) for sig in ("private void forgetTrip(", "private static boolean lands(", "private void register(Trip trip)", "private static boolean mayAttack(", "private void withdraw("))
        run_java(self, TRIP.replace("//CODE", code) + body(source("FortModel")))
        self.assertIn("PhantomFortModel.open(forts, castles(now), lands(now),", method("Fort", "private void campaign(", H5))
        self.assertIn("forgetTrip(now);", method("Fort", "private void tick()", H5))
        # Хозяина проверяют и по дороге, и у торговца, и в последние две минуты до боя, но не в самом бою.
        self.assertIn("|| !mayAttack(trip.fort))", method("Fort", "private boolean travel(", H5))
        self.assertIn("(stage == Stage.GATHER) && !battle.withdrawn && ((siege.getSiegeDate().getTimeInMillis() - now) <= WITHDRAW) && !mayAttack(fort)", method("Fort", "private void watch(", H5))

    def test_fallen(self):
        """Погибший на настоящей обвязке: лекарь, лагерь, город, форт — штатными точками; лагерь ставит глава; дорога назад стоит времени и денег."""
        code = "".join(method("Fort", sig, H5) for sig in ("private void rise(", "private static boolean raiser(", "private static void walkOut(", "private static boolean camp(", "static boolean canCamp("))
        run_java(self, FALLEN.replace("//CODE", nested(code, "FortModel", "Rise")) + body(source("FortModel")))
        drive = method("Fort", "Drive drive(", H5)
        self.assertLess(drive.index("now < soldier.backAt"), drive.index("payTrip"))
        storm = method("Fort", "private void storm(", H5)
        order = [storm.index(one) for one in ("camp(battle", "muster(battle", "plant(battle", "taunt(player)", "stormAct(", "rival(battle", "host.prey(", "case COMMANDER")]
        self.assertEqual(order, sorted(order))
        # Замки — прежнее решение автора.
        self.assertIn("RESPAWN = 20000", source("Siege"))

    def test_march(self):
        """Ход по дороге: ворота ломают, дверь штаба ждут, сквозь закрытое не прыгают, до цели доходят до середины клетки."""
        code = "".join(method("Fort", sig, H5) for sig in ("private void march(", "private static boolean walkable(", "private static void run(", "private static boolean batters(", "private static int farthest(", "static int gates("))
        run_java(self, MARCH.replace("//CODE", nested(code, "FortPath", "Spot", "Shut")) + body(source("FortPath")))

    def test_wiring(self):
        fort = source("Fort", H5)
        siege = source("Siege")
        # Запись — только через торговца и его скрипт: прямой вызов не проверил бы ни уровня, ни замка, ни повстанцев.
        self.assertIn('getScript("FortressSiegeManager")', fort)
        self.assertIn('notifyEvent("register", merchant, leader)', fort)
        for direct in ("addAttacker(", "startAutoTask(", "setOwner(", "endOfSiege(", "getSiege().startSiege"):
            self.assertNotIn(direct, fort)
        # Самопроверка объявляет бой позже, чем начинает: пачки собираются за полторы минуты до объявленного часа.
        test = source("FortTest", H5)
        self.assertLess(int(re.search(r"EARLY = (\d+)", test)[1]), int(re.search(r"ENLIST = (\d+)", fort)[1]))
        self.assertIn("System.currentTimeMillis() + GATHER + EARLY", test)
        # Живых не ведут и в пачки не берут: телепорт есть только у бойца, а бойцом живой не становится.
        self.assertIn("PhantomFortModel.goes(battle.stage, player.getLevel(), PhantomCompanionManager.living(player), player.isInStoreMode())", method("Fort", "private Battle of(", H5))
        self.assertIn("(of(player) == battle)", method("Fort", "private void company(", H5))
        self.assertIn("!PhantomCompanionManager.living(leader)", method("Fort", "private static Side side(", H5))
        # Пока идёт бой за форт, просьбы отпустить из пати живого не забываются каждые полминуты.
        self.assertIn("if (_battles.isEmpty() && !PhantomFort.getInstance().active())", siege)
        self.assertIn("return PhantomFort.getInstance().soon(clan, now);", method("Siege", "static boolean soon("))
        self.assertIn("PhantomFort.getInstance().holds(clan)", method("ClanFate", "static boolean holds("))
        for name in ("ClanPower", "HunterClans"):
            self.assertIn("PhantomClanFate.holds(clan)", source(name))
        # Заглушка ядра и настоящий класс одинаковы снаружи.
        stub = source("Fort")
        for call in ("void start()", "boolean active()", "PhantomSiege.Field battleOf(Player player)", "boolean goes(Player player)", "boolean soon(Clan clan, long now)", "boolean expects(String name)", "boolean holds(Clan clan)", "boolean onClanChat(Player speaker, Clan clan, String text)", "void restored(Player player)", "void selfTest(List<Player> hunters)"):
            self.assertIn("\t" + call + "\n", stub)
            self.assertIn("\t" + call + "\n", fort)


CHAIN = r"""
class Clock{static long now;}
class ThreadPool{record Task(long at,Runnable run,java.util.concurrent.ScheduledFuture<?> f){}static final List<Task> all=new ArrayList<>();
 static java.util.concurrent.ScheduledFuture<?> schedule(Runnable r,long d){final var f=new Future();all.add(new Task(Clock.now+d,r,f));return f;}
 static void until(long at){while(true){final Task t=all.stream().filter(x->x.at<=at).min(Comparator.comparingLong(Task::at)).orElse(null);if(t==null)break;all.remove(t);Clock.now=Math.max(Clock.now,t.at);if(!t.f.isCancelled())t.run.run();}Clock.now=at;}}
class Future implements java.util.concurrent.ScheduledFuture<Object>{boolean off;public boolean cancel(boolean b){off=true;return true;}public boolean isCancelled(){return off;}public boolean isDone(){return false;}public Object get(){return null;}public Object get(long l,java.util.concurrent.TimeUnit u){return null;}public long getDelay(java.util.concurrent.TimeUnit u){return 0;}public int compareTo(java.util.concurrent.Delayed d){return 0;}}
enum SystemMessageId{S1_MINUTE_S_UNTIL_THE_FORTRESS_BATTLE_STARTS,S1_SECOND_S_UNTIL_THE_FORTRESS_BATTLE_STARTS,A_FORTRESS_IS_UNDER_ATTACK}
class SystemMessage{SystemMessage(SystemMessageId i){}SystemMessage addInt(int i){return this;}}
class Clan{void broadcastToOnlineMembers(SystemMessage m){}}
class PreparedStatement implements AutoCloseable{void setInt(int a,int b){}void execute(){}public void close(){}}class Connection implements AutoCloseable{PreparedStatement prepareStatement(String s){return new PreparedStatement();}public void close(){}}class DatabaseFactory{static Connection getConnection(){return new Connection();}}
class Fort{final Check siege;boolean merchant=true;Fort(Check c){siege=c;}Check getSiege(){return siege;}String getName(){return "F";}int getResidenceId(){return 1;}Clan getOwnerClan(){return null;}void despawnSuspiciousMerchant(){merchant=false;}void spawnSuspiciousMerchant(){merchant=true;}}
class Check{static final Logger LOGGER=Logger.getLogger("t");static final String DELETE_FORT_SIEGECLANS_BY_CLAN_ID="",DELETE_FORT_SIEGECLANS="";
 final Fort _fort=new Fort(this);final List<Integer> _attackerClans=new ArrayList<>(),base=new ArrayList<>();boolean _isInProgress;java.util.concurrent.ScheduledFuture<?> _siegeStartTask;long started=-1;
 void announceToPlayer(SystemMessage m){}void loadSiegeClan(){_attackerClans.clear();_attackerClans.addAll(base);}void saveFortSiege(){}void setSiegeDateTime(boolean b){}void endSiege(){_isInProgress=false;}
//CODE
 void in(int c){base.add(c);loadSiegeClan();if(base.size()==1)startAutoTask(true);}void out(int c){base.remove((Integer)c);removeSiegeClan(c);}
 static final long MIN=60000;
 public static void main(String[] a){final boolean fixed=FIXED;
  // Не отменяли: торговец уходит на пятидесятой минуте, бой ровно через час.
  Check t=fresh();t.in(1);ThreadPool.until(49*MIN);assert t._fort.merchant;ThreadPool.until(51*MIN);assert !t._fort.merchant&&t.started<0;ThreadPool.until(61*MIN);assert t.started==60*MIN:t.started;
  // Записались и передумали: торговец на месте и через два часа, на форт можно записаться.
  t=fresh();t.in(1);ThreadPool.until(20*MIN);t.out(1);ThreadPool.until(120*MIN);assert t._fort.merchant==fixed:"торговец после отмены";assert t.started<0;
  if(fixed){t.in(2);ThreadPool.until(181*MIN);assert t.started==180*MIN:t.started;}
  // Передумал один из двоих: осада идёт своим ходом.
  t=fresh();t.in(1);t.in(2);ThreadPool.until(20*MIN);t.out(1);ThreadPool.until(61*MIN);assert t.started==60*MIN;
  // Отменил один, записался другой: у него тоже час, а не сорок минут.
  t=fresh();t.in(1);ThreadPool.until(20*MIN);t.out(1);t.in(2);ThreadPool.until(200*MIN);assert t.started==(fixed?80:60)*MIN:t.started/MIN;
  // Клан распустили в последние десять минут, когда торговца уже нет: он возвращается.
  t=fresh();t.in(1);ThreadPool.until(55*MIN);assert !t._fort.merchant;t.out(1);ThreadPool.until(70*MIN);assert t._fort.merchant==fixed;assert t.started<0;}
 static Check fresh(){Clock.now=0;ThreadPool.all.clear();return new Check();}}
"""

MODEL = r"""
public class Check{
static final long H=3600000L;
static PhantomFortModel.Side side(boolean closing,int level,boolean castle,boolean fort,boolean siege,boolean willing,long last,boolean leader,int leaderLevel,boolean crew,long spare){return new PhantomFortModel.Side(closing,level,4,castle,fort,siege,willing,last,leader,leaderLevel,crew,spare);}
static final long NOW=1_800_000_000_000L;
static PhantomFortModel.No no(PhantomFortModel.Side s){return PhantomFortModel.refusal(s,NOW);}
static PhantomFortModel.Target t(int id,boolean small,boolean free,boolean ours,boolean living,boolean home,boolean rebels,boolean war,double far){return new PhantomFortModel.Target(id,small,free,ours,living,home,rebels,war,far);}
static int pick(boolean owned,PhantomFortModel.Target... all){var one=PhantomFortModel.choose(List.of(all),owned);return one==null?0:one.id();}
static PhantomFortModel.Act act(boolean attacker,int commanders,boolean leader,boolean flag,boolean head,boolean stolen,boolean odd){return act(attacker,commanders,leader,flag,head,stolen,odd,false,false);}
static PhantomFortModel.Act act(boolean attacker,int commanders,boolean leader,boolean flag,boolean head,boolean stolen,boolean odd,boolean roof,boolean carried){return PhantomFortModel.act(new PhantomFortModel.View(attacker,commanders,leader,flag,head,stolen,odd,roof,carried));}
static int prey(PhantomFortModel.Foe... all){var one=PhantomFortModel.prey(List.of(all));return one==null?0:one.id();}
public static void main(String[] a){
 // Время: без записи дата — это возвращение торговца, и никто никуда не идёт.
 var S=PhantomFortModel.Stage.class;assert PhantomFortModel.stage(false,false,120000)==PhantomFortModel.Stage.NONE;
 assert PhantomFortModel.stage(false,true,59*60000)==PhantomFortModel.Stage.WAIT&&PhantomFortModel.stage(false,true,600000)==PhantomFortModel.Stage.NOTICE&&PhantomFortModel.stage(false,true,300001)==PhantomFortModel.Stage.NOTICE&&PhantomFortModel.stage(false,true,300000)==PhantomFortModel.Stage.GATHER;
 assert PhantomFortModel.stage(true,true,-1)==PhantomFortModel.Stage.FIGHT&&PhantomFortModel.stage(false,true,0)==PhantomFortModel.Stage.NONE;
 // Кто идёт: живого не ведут никогда, малышей и лавочников тоже.
 for(var stage:PhantomFortModel.Stage.values()){boolean call=stage==PhantomFortModel.Stage.GATHER||stage==PhantomFortModel.Stage.FIGHT;assert PhantomFortModel.goes(stage,61,false,false)==call:stage;assert !PhantomFortModel.goes(stage,85,true,false)&&!PhantomFortModel.goes(stage,60,false,false)&&!PhantomFortModel.goes(stage,85,false,true);}
 // Поход: годный клан идёт, и каждое условие по отдельности его останавливает.
 assert no(side(false,4,false,false,false,true,0,true,72,true,250000))==null;assert no(side(false,4,false,false,false,true,NOW-24*H,true,72,true,250000))==null;
 assert no(side(true,4,false,false,false,true,0,true,72,true,250000))==PhantomFortModel.No.CLOSING;assert no(side(false,3,false,false,false,true,0,true,72,true,250000))==PhantomFortModel.No.LEVEL;
 assert no(side(false,4,true,false,false,true,0,true,72,true,250000))==PhantomFortModel.No.CASTLE;assert no(side(false,4,false,true,false,true,0,true,72,true,250000))==PhantomFortModel.No.FORT;
 assert no(side(false,4,false,false,true,true,0,true,72,true,250000))==PhantomFortModel.No.SIEGE;assert no(side(false,4,false,false,false,false,0,true,72,true,250000))==PhantomFortModel.No.TEMPER;
 assert no(side(false,4,false,false,false,true,NOW-23*H,true,72,true,250000))==PhantomFortModel.No.REST;assert no(side(false,4,false,false,false,true,0,false,72,true,250000))==PhantomFortModel.No.LEADER;
 assert no(side(false,4,false,false,false,true,0,true,71,true,250000))==PhantomFortModel.No.WEAK_LEADER;assert no(side(false,4,false,false,false,true,0,true,72,false,250000))==PhantomFortModel.No.CREW;assert no(side(false,4,false,false,false,true,0,true,72,true,249999))==PhantomFortModel.No.MONEY;
 // Мир: никогда два сразу, не под осаду замка, один-два боя в сутки.
 assert PhantomFortModel.open(0,false,false,NOW,NOW)&&!PhantomFortModel.open(1,false,false,0,NOW)&&!PhantomFortModel.open(0,true,false,0,NOW)&&!PhantomFortModel.open(0,false,true,0,NOW)&&!PhantomFortModel.open(0,false,false,NOW+1,NOW);
 assert PhantomFortModel.next(NOW,0)==NOW+12*H&&PhantomFortModel.next(NOW,1)==NOW+24*H;var rnd=new Random(7);long at=NOW;int fights=0;while(at<NOW+100*24*H){at=PhantomFortModel.next(at,rnd.nextDouble());fights++;}assert fights>=100&&fights<=200:fights;
 // Форт: только малый и свободный, не свой, не под повстанцев; враг важнее близкого; форт живого — по ключу и пока хозяин в игре.
 assert pick(false,t(1,true,true,false,false,false,false,false,50),t(2,true,true,false,false,false,false,false,40))==2;assert pick(false,t(1,true,true,false,false,false,false,true,50),t(2,true,true,false,false,false,false,false,40))==1;
 assert pick(true,t(1,false,true,false,false,false,false,false,1))==0&&pick(true,t(1,true,false,false,false,false,false,false,1))==0&&pick(true,t(1,true,true,true,false,false,false,false,1))==0&&pick(true,t(1,true,true,false,false,false,true,false,1))==0;
 assert pick(false,t(1,true,true,false,true,true,false,true,1))==0&&pick(true,t(1,true,true,false,true,false,false,true,1))==0&&pick(true,t(1,true,true,false,true,true,false,true,1))==1;
 // Бой: командиры всей толпой, флаг поднимает и ставит только глава, остальные прикрывают.
 for(int bits=0;bits<16;bits++){boolean leader=(bits&1)!=0,flag=(bits&2)!=0,head=(bits&4)!=0,odd=(bits&8)!=0;
  assert act(true,2,leader,false,head,false,odd)==PhantomFortModel.Act.COMMANDER;assert act(true,2,leader,true,head,false,odd)==PhantomFortModel.Act.PLANT;
  assert act(true,0,leader,flag,head,false,odd)==(flag?PhantomFortModel.Act.PLANT:leader?PhantomFortModel.Act.PICK:head?PhantomFortModel.Act.GUARD:PhantomFortModel.Act.POLE);
  // Крышу чистят все, кроме того, кто уже несёт флаг; за флагом с главой идут все, а несёт он его за их спинами. Пока жив командир, крыша ни при чём.
  assert act(true,0,leader,flag,head,false,odd,true,true)==(flag?PhantomFortModel.Act.PLANT:PhantomFortModel.Act.ROOF);assert act(true,1,leader,false,head,false,odd,true,true)==PhantomFortModel.Act.COMMANDER;
  assert act(true,0,leader,flag,head,false,odd,false,true)==(flag?PhantomFortModel.Act.PLANT:leader?PhantomFortModel.Act.PICK:PhantomFortModel.Act.POLE);
  for(int left=0;left<4;left++){var d=act(false,left,leader,false,head,true,odd);assert d==PhantomFortModel.Act.CHASE;d=act(false,left,leader,false,head,false,odd);assert d==(left>0?PhantomFortModel.Act.BARRACKS:odd?PhantomFortModel.Act.POLE:PhantomFortModel.Act.FLAGS);}}
 // Кого бить: ставит флаг, несёт флаг, бьёт главу, ближний. Флаг видно издалека, остальных — только глазами.
 var near=new PhantomFortModel.Foe(1,false,false,false,50,true);var atHead=new PhantomFortModel.Foe(2,false,false,true,400,true);var bearer=new PhantomFortModel.Foe(3,false,true,false,2400,false);var planter=new PhantomFortModel.Foe(4,true,true,false,2450,false);
 assert prey(near,atHead,bearer,planter)==4&&prey(near,atHead,bearer)==3&&prey(near,atHead)==2&&prey(near)==1&&prey()==0;assert prey(new PhantomFortModel.Foe(5,false,false,true,100,false))==0&&prey(new PhantomFortModel.Foe(6,false,false,false,901,true))==0&&prey(new PhantomFortModel.Foe(7,true,true,false,2501,false))==0;
 // Стороны: чужой нападающий на форте враг, союзник и зритель — нет.
 assert PhantomFortModel.enemy(true,false,true,false)&&PhantomFortModel.enemy(true,true,false,false)&&!PhantomFortModel.enemy(true,true,false,true)&&!PhantomFortModel.enemy(true,false,false,false)&&PhantomFortModel.enemy(false,true,false,false)&&!PhantomFortModel.enemy(false,false,true,false)&&!PhantomFortModel.enemy(false,false,false,false);
 assert PhantomFortModel.drops(true,false,true)&&!PhantomFortModel.drops(true,true,true)&&!PhantomFortModel.drops(false,false,false)&&PhantomFortModel.drops(true,true,false):"флаг у бывшего главы";
 // Погибший: предложили встать — встаёт; кастуют или лекарь рядом — ждёт, но не вечно; потом лагерь, нет его — город; защитник — в форте.
 for(int bits=0;bits<8;bits++){boolean att=(bits&1)!=0,raiser=(bits&2)!=0,camp=(bits&4)!=0;var W=PhantomFortModel.Rise.WAIT;
  assert PhantomFortModel.rise(att,true,true,raiser,camp,0)==PhantomFortModel.Rise.HEALER&&PhantomFortModel.rise(att,false,true,raiser,camp,H)==W&&PhantomFortModel.rise(att,false,false,raiser,camp,4999)==W;
  assert (PhantomFortModel.rise(att,false,false,raiser,camp,39999)==W)==raiser;assert PhantomFortModel.rise(att,false,false,raiser,camp,40000)==(!att?PhantomFortModel.Rise.FORT:camp?PhantomFortModel.Rise.CAMP:PhantomFortModel.Rise.TOWN);}
 // Обратно из города — не мгновенно: 7700 до Шанти бегом со скоростью 170 — около минуты; ни дальняя дорога, ни нулевая скорость не вечны.
 assert PhantomFortModel.wayBack(7700,170)==10000+52088:PhantomFortModel.wayBack(7700,170);assert PhantomFortModel.wayBack(0,170)==10000&&PhantomFortModel.wayBack(900000,170)==300000&&PhantomFortModel.wayBack(7700,0)==300000;
 // Лагерь: один, ставит глава, на годном месте, со своими самоцветами и с пустыми руками.
 assert PhantomFortModel.camps(true,0,1,true,true,300,300,false);assert !PhantomFortModel.camps(false,0,1,true,true,300,300,false)&&!PhantomFortModel.camps(true,1,1,true,true,300,300,false)&&!PhantomFortModel.camps(true,0,1,false,true,300,300,false)&&!PhantomFortModel.camps(true,0,1,true,false,300,300,false)&&!PhantomFortModel.camps(true,0,1,true,true,299,300,false)&&!PhantomFortModel.camps(true,0,1,true,true,300,300,true);}}
"""

TACTICS = r"""
public class Check{
static final PhantomFortTactics.Arm T=PhantomFortTactics.Arm.TANK,M=PhantomFortTactics.Arm.MELEE,R=PhantomFortTactics.Arm.RANGED,H=PhantomFortTactics.Arm.HEALER,S=PhantomFortTactics.Arm.SUPPORT;
static PhantomFortTactics.Man man(int id,PhantomFortTactics.Arm arm,boolean alive,boolean out,boolean camp,int left,int rest){return new PhantomFortTactics.Man(id,arm,alive,out,camp,left,rest,rest,true);}
static PhantomFortTactics.Arm arm(int i){return i<4?H:i<5?T:i<10?S:i<18?M:R;}
/** Войско из 27, как в первом штурме: from..to стоят у лагеря, out..end впереди, остальные лежат. */
static List<PhantomFortTactics.Man> army(int from,int to,int out,int end,int rest){var men=new ArrayList<PhantomFortTactics.Man>();for(int i=0;i<27;i++){boolean c=i>=from&&i<to,o=i>=out&&i<end;men.add(man(i,arm(i),c||o,o,c,o?500:-1,rest));}return men;}
static PhantomFortModel.Commander c(int id,double hp,double far){return new PhantomFortModel.Commander(id,hp,far,false);}
static PhantomFortTactics.Aim aim(List<PhantomFortModel.Commander> l,int total,int cur,boolean fin,boolean reg,List<PhantomFortTactics.Man> men){return PhantomFortTactics.aim(l,total,cur,fin,reg,men,Long.MAX_VALUE);}
static PhantomFortTactics.Threat t(int id,boolean healer,boolean soft,boolean fights,double hp,double far){return new PhantomFortTactics.Threat(id,healer,soft,fights,false,hp,far);}
static int prey(int current,int reach,boolean fin,PhantomFortTactics.Threat... all){return PhantomFortTactics.prey(List.of(all),current,reach,fin);}
public static void main(String[] a){
 // Первая волна: почти все, с лекарем и танком, отдохнувшие; ждут не вечно, но горсткой не выходят никогда.
 assert PhantomFortTactics.ready(army(0,27,0,0,100),false,0)&&PhantomFortTactics.ready(army(0,22,0,0,70),false,0);assert !PhantomFortTactics.ready(army(0,21,0,0,100),false,0)&&!PhantomFortTactics.ready(army(0,27,0,0,69),false,0)&&!PhantomFortTactics.ready(army(4,27,0,0,100),false,179999);
 assert !PhantomFortTactics.ready(army(5,27,0,0,100),false,0);var untanked=new ArrayList<>(army(0,27,0,0,100));untanked.set(4,man(4,T,false,false,false,-1,0));assert !PhantomFortTactics.ready(untanked,false,89999)&&PhantomFortTactics.ready(untanked,false,90000);
 assert !PhantomFortTactics.ready(army(0,13,0,0,10),false,90000)&&PhantomFortTactics.ready(army(0,14,0,0,10),false,90000)&&PhantomFortTactics.ready(army(0,11,0,0,10),false,180000)&&!PhantomFortTactics.ready(army(0,10,0,0,10),false,9000000);assert PhantomFortTactics.ready(army(4,27,0,0,100),false,180000):"лекари не встанут, а ждать их вечно нельзя";
 // Без лекаря выходят, только если их хватит, чтобы тут же не отойти назад.
 assert PhantomFortTactics.ready(army(4,21,0,0,100),false,180000)&&!PhantomFortTactics.ready(army(4,20,0,0,100),false,9000000);for(int from:new int[]{0,4})for(int n=from+1;n<=27;n++)for(long w:new long[]{0,90000,180000,9000000})if(PhantomFortTactics.ready(army(from,n,0,0,100),false,w))assert !PhantomFortTactics.falls(army(0,0,from,n,100),false,false):from+" "+n+" "+w;
 // Впереди держатся — спустя три минуты к ним идёт любая кучка, и лекаря не ждёт.
 assert PhantomFortTactics.ready(army(25,27,0,20,10),true,180000)&&PhantomFortTactics.ready(army(26,27,0,20,10),true,180000)&&!PhantomFortTactics.ready(army(25,27,0,20,10),true,179999);assert PhantomFortTactics.ready(army(25,27,10,22,10),true,180000):"лекари лежат, а впереди с флагом не отходят";
 // Глава встал в лагере, а командиры пали. С малой свитой не выходит: ждёт попутчиков, а когда крыша чиста — войско возвращается за ним. Пятеро с лекарем — уже свита.
 var F=PhantomFortTactics.Fetch.class;var trio=army(24,27,0,20,10);assert PhantomFortTactics.fetch(trio,26,true,0,false,true,29999)==PhantomFortTactics.Fetch.HOLD&&PhantomFortTactics.fetch(trio,26,true,0,false,true,30000)==PhantomFortTactics.Fetch.MEET&&PhantomFortTactics.fetch(trio,26,true,0,false,false,30000)==PhantomFortTactics.Fetch.GO&&PhantomFortTactics.fetch(trio,26,true,0,true,true,9000000)==PhantomFortTactics.Fetch.HOLD;
 var suite=army(0,5,5,20,10);assert PhantomFortTactics.fetch(suite,4,true,0,true,true,0)==PhantomFortTactics.Fetch.GO&&PhantomFortTactics.fetch(army(0,4,4,20,10),3,true,0,true,true,0)==PhantomFortTactics.Fetch.HOLD&&PhantomFortTactics.fetch(army(20,27,0,20,10),26,true,0,true,true,0)==PhantomFortTactics.Fetch.HOLD:"семеро без лекаря";
 for(var how:List.of(PhantomFortTactics.fetch(suite,4,true,1,false,true,99999),PhantomFortTactics.fetch(suite,4,false,0,false,true,99999),PhantomFortTactics.fetch(suite,10,true,0,false,true,99999),PhantomFortTactics.fetch(suite,25,true,0,false,true,99999)))assert how==PhantomFortTactics.Fetch.NONE;
 // Застрял — на ногах, не вышел, не у лагеря и дороги нет: каждое по отдельности ещё не беда.
 for(int b=0;b<16;b++){boolean al=(b&1)!=0,o=(b&2)!=0,cm=(b&4)!=0,wy=(b&8)!=0;assert PhantomFortTactics.stuck(new PhantomFortTactics.Man(1,M,al,o,cm,1,1,1,wy))==(al&&!o&&!cm&&!wy);}
 assert !PhantomFortTactics.ready(army(0,0,0,27,100),true,9000000);
 // Подмога своим, кто ещё держится: пачка, а танк может быть и впереди.
 assert PhantomFortTactics.ready(army(0,9,9,27,100),true,0)&&!PhantomFortTactics.ready(army(0,8,9,27,100),true,0)&&PhantomFortTactics.ready(army(0,6,9,27,100),true,90000)&&!PhantomFortTactics.ready(army(0,4,4,27,100),true,90000);
 var ahead=new ArrayList<>(army(0,10,10,27,100));ahead.set(4,man(4,T,true,true,false,500,100));assert PhantomFortTactics.ready(ahead,true,0);ahead.set(4,man(4,T,false,true,false,500,100));assert !PhantomFortTactics.ready(ahead,true,0);
 ahead.set(4,man(4,T,true,true,false,500,100));for(int i=10;i<27;i++)ahead.set(i,man(i,M,false,false,false,-1,0));assert !PhantomFortTactics.ready(ahead,false,0)&&!PhantomFortTactics.ready(ahead.subList(0,10),false,0):"одинокий танк впереди — не передовая";var lone=new ArrayList<>(army(0,27,0,0,100));lone.set(4,man(4,T,true,true,false,500,100));assert !PhantomFortTactics.ready(lone,false,0)&&PhantomFortTactics.ready(lone,true,0);
 // Войско без единого танка или лекаря их не ждёт.
 var wild=new ArrayList<PhantomFortTactics.Man>();for(int i=0;i<9;i++)wild.add(man(i,M,true,false,true,-1,100));assert PhantomFortTactics.ready(wild,false,0);
 // Отход: осталась треть — к своим; лекарей выбили — раньше; с флагом не отходят; почти добитого добивают.
 assert PhantomFortTactics.stands(army(0,0,0,10,100))&&!PhantomFortTactics.stands(army(0,0,0,9,100));assert PhantomFortTactics.falls(army(0,0,0,9,100),false,false)&&!PhantomFortTactics.falls(army(0,0,0,10,100),false,false);
 assert PhantomFortTactics.falls(army(0,0,4,20,100),false,false)&&!PhantomFortTactics.falls(army(0,0,4,21,100),false,false)&&!PhantomFortTactics.falls(wild.stream().map(m->man(m.id(),M,m.id()<4,true,false,1,100)).toList(),false,false);
 var bled=new ArrayList<>(army(0,0,4,20,100));for(int i=0;i<4;i++)bled.set(i,man(i,H,false,true,false,-1,0));assert PhantomFortTactics.falls(bled,false,false):"лежачий лекарь не лечит";bled.set(0,man(0,H,true,false,false,-1,100));assert PhantomFortTactics.falls(bled,false,false):"лекарь ещё в дороге";bled.set(0,man(0,H,true,false,true,-1,100));assert PhantomFortTactics.falls(bled,false,false):"лекарь у лагеря тем, кто впереди, не помощник";
 assert !PhantomFortTactics.falls(army(0,0,0,2,100),true,false)&&!PhantomFortTactics.falls(army(0,0,0,5,100),false,true)&&PhantomFortTactics.falls(army(0,0,0,4,100),false,true)&&!PhantomFortTactics.falls(army(0,27,0,0,100),false,false);
 // Кто вышел по самому долгому ожиданию, тут же назад не бежит.
 for(int n=11;n<=27;n++)assert !PhantomFortTactics.falls(army(0,0,0,n,100),false,false):n;
 // Командиры: сперва сбить каждого, ближний раньше; потом собраться и добить подряд; пал первый — порядок уже не меняют.
 var all=army(0,0,0,27,100);var few=army(0,0,0,15,100);var aim=aim(List.of(c(1,1,900),c(2,1,100),c(3,1,500)),3,0,false,false,all);assert aim.id()==2&&!aim.finishing()&&!aim.regroup();
 assert aim(List.of(c(1,1,900),c(2,0.13,100),c(3,1,50)),3,2,false,false,all).id()==2;assert aim(List.of(c(1,1,900),c(2,0.12,100),c(3,1,500)),3,2,false,false,all).id()==3;
 aim=aim(List.of(c(1,0.12,900),c(2,0.2,100),c(3,0.15,500)),3,1,false,false,all);assert aim.finishing()&&aim.id()==1&&!aim.regroup();aim=aim(List.of(c(1,0.13,900),c(2,0.2,100),c(3,0.15,500)),3,1,false,false,all);assert !aim.finishing()&&aim.id()==1;
 aim=aim(List.of(c(1,0.12,900),c(2,0.23,100),c(3,0.15,500)),3,1,false,false,all);assert !aim.finishing()&&aim.id()==2:"подлечился — сбить снова";
 aim=aim(List.of(c(1,0.1,1),c(2,0.1,1),c(3,0.1,1)),3,1,false,false,few);assert aim.regroup()&&!aim.finishing();aim=aim(List.of(c(1,0.1,1),c(2,0.1,1),c(3,0.1,1)),3,1,false,true,few);assert aim.finishing()&&!aim.regroup();
 aim=aim(List.of(c(1,0.1,1),c(2,0.1,1),c(3,0.1,1)),3,1,true,false,few);assert aim.finishing()&&!aim.regroup():"начали добивать — уже не расходятся";
 aim=aim(List.of(c(1,0.9,1),c(3,0.2,900)),3,2,false,false,few);assert aim.finishing()&&aim.id()==1;assert aim(List.of(),3,1,true,false,all).id()==0;
 assert aim(List.of(c(1,0.9,900),c(2,0.1,800),c(3,0.9,100)),4,9,true,false,all).id()==3&&aim(List.of(c(1,0.9,900),c(3,0.2,100)),3,1,true,false,all).id()==1:"время идёт: начатый, потом ближний, а не самый битый";
 // Второй штурм: первые двое отлечились до 21 и 24 %, третий сбит. Урона хватает — добивать сейчас, а не идти через весь форт к отлечившемуся.
 var hive=List.of(c(1,0.21,1640),c(2,0.24,3000),c(3,0.05,0));assert aim(hive,3,3,false,false,all).id()==2:"без расчёта ушли бы";long rest=PhantomFortTactics.rest(0.45*681761,1700,PhantomFortTactics.tour(17984,187536,List.of(new double[]{15152,188128},new double[]{16016,189520})));assert rest>300&&rest<400:rest;assert PhantomFortTactics.aim(hive,3,3,false,false,few,rest).equals(new PhantomFortTactics.Aim(3,true,false));
 // Третий ещё цел — не успеть; порог с запасом, а начатое не бросают до самых десяти минут.
 assert PhantomFortTactics.rest(1.13*681761,1700,4500)>450;var two=List.of(c(1,0.9,1),c(2,0.9,2));for(long r:new long[]{450,451,600,601}){assert PhantomFortTactics.aim(two,2,1,false,false,all,r).finishing()==(r<=450):r;assert PhantomFortTactics.aim(two,2,1,true,false,all,r).finishing()==(r<=600):r;}assert !PhantomFortTactics.aim(two,2,7,false,false,all,0).finishing();
 // Тот, кто за своими воротами, — первый, хоть и дальше; сбитого и за воротами не трогают.
 var gated=new PhantomFortModel.Commander(3,1,5000,true);assert aim(List.of(c(1,1,900),c(2,1,100),gated),3,0,false,false,all).id()==3&&aim(List.of(c(1,1,900),c(2,1,100),new PhantomFortModel.Commander(3,0.1,5000,true)),3,3,false,false,all).id()==2;
 assert PhantomFortTactics.rest(1000,0,0)==Long.MAX_VALUE&&PhantomFortTactics.rest(0,0,0)==Long.MAX_VALUE&&PhantomFortTactics.rest(1000,10,1000)==140;assert PhantomFortTactics.tour(0,250,List.of(new double[]{0,100},new double[]{0,300}))==250;assert PhantomFortTactics.place(0)&&PhantomFortTactics.place(1000)&&!PhantomFortTactics.place(1001)&&!PhantomFortTactics.place(-1);assert PhantomFortTactics.tour(0,0,List.of(new double[]{0,300},new double[]{0,100}))==300&&PhantomFortTactics.tour(5,5,List.of())==0;
 // Урон меряют, только пока бьют: дорога среднего не портит, а по паре ударов не судят.
 var pace=new PhantomFortTactics.Pace();for(int i=0;i<30;i++)pace.add(0,1000*i);assert pace.rate()==0;for(int i=30;i<49;i++)pace.add(2000,1000*i);assert pace.rate()==0;pace.add(2000,49000);assert Math.abs(pace.rate()-2000)<1;for(int i=55;i<400;i++)pace.add(0,1000*i);assert Math.abs(pace.rate()-2000)<1:pace.rate();for(int i=400;i<500;i++)pace.add(1000,1000*i);assert pace.rate()<1050&&pace.rate()>999:pace.rate();pace.add(0,501000);assert pace.rate()<1000:"промах посреди боя — в счёт";
 // Сторож.
 assert PhantomFortTactics.idles(1,false,120000)&&!PhantomFortTactics.idles(1,false,119999)&&!PhantomFortTactics.idles(0,false,999999)&&!PhantomFortTactics.idles(1,true,999999);
 // Строй: вырвавшийся ждёт, отставшего дальше хвоста не ждут, маг держится за вторым из передовых.
 var line=List.of(man(1,T,true,true,false,600,1),man(2,M,true,true,false,1000,1),man(3,M,true,true,false,1000,1),man(4,R,true,true,false,1099,1),man(5,H,true,true,false,1100,1),man(6,M,true,true,false,5000,1));
 assert PhantomFortTactics.waits(line.get(0),line)&&!PhantomFortTactics.waits(line.get(1),line)&&PhantomFortTactics.waits(line.get(3),line)&&!PhantomFortTactics.waits(line.get(4),line)&&!PhantomFortTactics.waits(line.get(5),line);
 assert !PhantomFortTactics.waits(man(1,T,true,true,false,650,1),line)&&PhantomFortTactics.waits(man(2,M,true,true,false,749,1),line)&&!PhantomFortTactics.waits(man(2,M,true,true,false,750,1),line)&&!PhantomFortTactics.waits(man(1,T,true,true,false,-1,1),line);
 assert !PhantomFortTactics.waits(man(1,R,true,true,false,1,1),line.subList(1,3)):"вдвоём строя нет";
 // Никто никого не ждёт вечно: войско, вышедшее вразброс, доходит всё, а лекарь не приходит раньше танка и воинов.
 var rnd=new Random(5);for(int war=0;war<300;war++){int n=3+rnd.nextInt(43);int[] left=new int[n];boolean fighters=false;var arms=new PhantomFortTactics.Arm[n];for(int i=0;i<n;i++){left[i]=6000+rnd.nextInt(war%2==0?1500:3000);arms[i]=PhantomFortTactics.Arm.values()[rnd.nextInt(5)];fighters|=arms[i]==T||arms[i]==M;}
  int steps=0;boolean led=false;while(Arrays.stream(left).anyMatch(l->l>0)){assert ++steps<400:"строй встал";var men=new ArrayList<PhantomFortTactics.Man>();for(int i=0;i<n;i++)men.add(man(i,arms[i],true,true,false,left[i],1));for(int i=0;i<n;i++)if(left[i]>0&&(left[i]<=450||!PhantomFortTactics.waits(men.get(i),men))){left[i]=Math.max(0,left[i]-(250+(i%5)*40));if(!led&&left[i]<=450){led=true;int front=99999;for(int k=0;k<n;k++)if(arms[k]==T||arms[k]==M)front=Math.min(front,left[k]);assert war%2==1||!fighters||front<=950:"у командира "+arms[i]+", а воин в "+front;}}}}
 // Стража: начатого добивают, потом того, кто бьёт лекаря, потом их лекарь, потом кто дерётся, раненый, ближний. Спящих трогают только на пути.
 assert prey(9,450,false,t(9,false,false,true,0.9,800),t(1,true,true,true,0.1,10))==9&&prey(0,450,false,t(1,true,false,true,0.1,10),t(2,false,true,true,1,800))==2&&prey(0,450,false,t(1,true,false,false,1,400),t(2,false,false,true,0.1,10))==1;
 assert prey(0,450,false,t(1,false,false,false,0.1,10),t(2,false,false,true,1,800))==2&&prey(0,450,false,t(1,false,false,true,1,10),t(2,false,false,true,0.5,800))==2&&prey(0,450,false,t(1,false,false,true,1,300),t(2,false,false,true,1,200))==2;
 assert prey(0,450,false,t(1,false,false,false,1,450))==1&&prey(0,450,false,t(1,false,false,false,1,451))==0&&prey(0,900,false,t(1,false,false,false,1,900))==1&&prey(0,450,false,t(1,false,false,true,1,900))==1&&prey(0,450,false,t(1,false,false,true,1,901))==0;
 assert prey(0,900,true,t(1,false,false,true,1,10),t(2,false,false,true,1,10))==0&&prey(0,900,true,t(1,false,false,true,1,10),t(2,false,false,true,1,10),t(3,false,false,false,1,10))==0&&prey(0,900,true,t(1,false,false,true,1,10),t(2,false,false,true,1,20),t(3,false,false,true,1,30))==1;
 assert PhantomFortTactics.prey(List.of(new PhantomFortTactics.Threat(1,false,true,true,true,1,10)),0,900,false)==0:"командир повстанцев — не мелочь";
 // Слова живого главы: по-русски и по-английски, с обращением и без; вопрос и обычный разговор — не приказ.
 var W=PhantomFortTactics.Word.GATHER;for(String s:new String[]{"собрались","Собираемся у лагеря!","все, сбор","ждём","gather up","Regroup!"})assert PhantomFortTactics.word(s)==W:s;W=PhantomFortTactics.Word.STRIKE;for(String s:new String[]{"на командира","все на командира!","бейте командира","валим командира","вперёд","пошли","attack","kill the captain"})assert PhantomFortTactics.word(s)==W:s;
 W=PhantomFortTactics.Word.BACK;for(String s:new String[]{"отходим","отходим!!","назад","retreat"})assert PhantomFortTactics.word(s)==W:s;W=PhantomFortTactics.Word.FOLLOW;for(String s:new String[]{"за мной","все за мной!","Ко мне","follow me","идите за мной"})assert PhantomFortTactics.word(s)==W:s;
 W=PhantomFortTactics.Word.NONE;for(String s:new String[]{"","собрались уже все?","за мной не ходи","не на командира","где командир","привет","да",null})assert PhantomFortTactics.word(s)==W:s;
 // Собрались — ждут его, но не вечно; вперёд — три минуты сами не отходят; за мной — пока не скажет другого.
 for(var w:PhantomFortTactics.Word.values()){assert PhantomFortTactics.holds(w,299999)==(w==PhantomFortTactics.Word.GATHER||w==PhantomFortTactics.Word.BACK)&&!PhantomFortTactics.holds(w,300000);assert PhantomFortTactics.obeys(w,179999)==(w==PhantomFortTactics.Word.STRIKE||w==PhantomFortTactics.Word.FOLLOW)&&PhantomFortTactics.obeys(w,180000)==(w==PhantomFortTactics.Word.FOLLOW);}
 var three=List.of(c(1,1,900),c(2,1,100),c(3,1,500));assert PhantomFortTactics.led(three,3,1,false).equals(new PhantomFortTactics.Aim(1,false,false))&&PhantomFortTactics.led(three,3,1,true).finishing()&&PhantomFortTactics.led(three,4,1,false).finishing()&&PhantomFortTactics.led(three,3,9,false)==null;
 // Кого добрать: 45 — пять пачек, три танка, шесть лекарей, пять бафферов, остальные поровну. Лишние саппорты уже есть — бойцов меньше, но никого сверх предела.
 var none=PhantomFortTactics.lacks(Map.of(),45);assert none.equals(Map.of(T,3,H,6,S,5,M,16,R,15)):none;var run2=PhantomFortTactics.lacks(Map.of(T,1,M,5,R,5,H,5,S,5),45);assert run2.equals(Map.of(T,2,H,1,M,11,R,10)):run2;var many=PhantomFortTactics.lacks(Map.of(S,9,H,8),45);assert many.equals(Map.of(T,3,M,13,R,12)):many;assert PhantomFortTactics.lacks(Map.of(M,45),45).isEmpty()&&PhantomFortTactics.lacks(Map.of(M,8),9).equals(Map.of(T,1));
 // Крыша: пара стражников терпима, командир повстанцев — нет, и бьют его, пока остаётся время на сам флаг.
 assert PhantomFortTactics.roof(3,false,0,480001)&&!PhantomFortTactics.roof(2,false,0,3600000)&&PhantomFortTactics.roof(3,false,599999,3600000)&&!PhantomFortTactics.roof(9,false,600000,3600000)&&PhantomFortTactics.roof(1,true,9000000,480001)&&!PhantomFortTactics.roof(9,true,0,480000);
 // Пачки: 45 — пять полных, лекари и танки поровну, глава в первой; никто не потерян и не взят дважды.
 for(int n=3;n<=45;n++){var men=new ArrayList<PhantomFortTactics.Man>();for(int i=0;i<n;i++)men.add(man(100+i,i%8==0?H:i%8==1?T:i%8==2?S:i%2==0?M:R,true,false,true,0,100));int head=100+n-1;var packs=PhantomFortTactics.packs(men,head);assert packs.size()==(n+8)/9&&packs.get(0).contains(head);var seen=new HashSet<Integer>();int low=99,high=0;
  for(var pack:packs){assert pack.size()<=9;seen.addAll(pack);int healers=(int)pack.stream().filter(id->(id-100)%8==0&&id!=head).count();low=Math.min(low,healers);high=Math.max(high,healers);}assert seen.size()==n&&high-low<=1:n+" "+low+" "+high;}
 // Хватило бы меньшими силами: по часу на всё и по десяти минутам на добивание.
 var need=PhantomFortTactics.need(27,100,2045284,1200);assert need.all()==757+1200&&need.last()==166+600&&!need.enough();assert PhantomFortTactics.need(27,100,2045284,600).enough()&&!PhantomFortTactics.need(27,20,2045284,60).enough()&&!PhantomFortTactics.need(0,100,1,10).enough()&&!PhantomFortTactics.need(27,0,1,10).enough();}}
"""

HOST = r"""
class Clan{String getName(){return "C";}}
class WorldObject{}
class Creature extends WorldObject{Player asPlayer(){return this instanceof Player p?p:null;}boolean dead;boolean isDead(){return dead;}}
class Skill{final int id,range;Skill(int i,int r){id=i;range=r;}int getMpConsume(){return 10;}int getMpInitialConsume(){return 5;}}
class Ai{int calm;void setIntentionActive(){calm++;}}
class PhantomCompanionManager{static boolean living(Player p){return p.living;}}
class Player extends Creature{int getX(){return 0;}int getY(){return 0;}boolean living;int getObjectId(){return id;}String getName(){return "P";}final Clan clan;final int id;boolean soft;Object target;final Ai ai=new Ai();int aborted;double mp=100;final Map<Integer,Skill> skills=new HashMap<>();final Set<Skill> cooling=new HashSet<>();Player(int i,Clan c){id=i;clan=c;}Clan getClan(){return clan;}Object getTarget(){return target;}void setTarget(Object o){target=o;}void abortAttack(){aborted++;}Ai getAI(){return ai;}Skill getKnownSkill(int i){return skills.get(i);}boolean isSkillDisabled(Skill s){return cooling.contains(s);}double getCurrentMp(){return mp;}double calculateDistance3D(Creature c){return ((Defender)c).far;}}
class Defender extends Creature{final int id;double far=100;Creature victim;boolean seen=true;Defender(int i,double f,Creature v){id=i;far=f;victim=v;}int getObjectId(){return id;}}
class Npc extends Defender{double hp=100;Npc(int i){super(i,0,null);}double getCurrentHpPercent(){return hp;}}
class FortCommander extends Npc{FortCommander(int i){super(i);}}
class Summon extends Player{int came;Summon(){super(0,null);}void followOwner(){came++;}}
class PhantomCompat{static Summon servitor;static Object cast;static Skill used;static Summon servitor(Player p){return servitor;}static Creature attackTarget(Creature c){return ((Defender)c).victim;}static boolean useMagic(Player p,Skill s,boolean a,boolean b){cast=p.target;used=s;return true;}}
class World{static Player getPlayer(int id){return new Player(id,null);}static List<Defender> guards=new ArrayList<>();static <X> List<Defender> getVisibleObjectsInRange(Object o,Class<X> c,int r){return guards.stream().filter(g->g.far<=r).toList();}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Object a,Object b){return ((Defender)b).seen;}}
class PhantomFort{static boolean flag;static List<String> said=new ArrayList<>();static void shout(Clan c,String s){said.add(s);}static boolean carries(Player p){return flag;}}class PhantomFortHost{static boolean soft(Player p){return p.soft;}}
public class Check{static final Logger LOGGER=Logger.getLogger("t");static final int AGGRESSION=28,AURA_OF_HATE=18,AURA_RANGE=200,TAUNT_RANGE=700;
static class Fighter{long ignoreUntil=99;}static class Soldier{final Fighter fighter=new Fighter();Object leg="",gate="";String why="stands";boolean out;}static class Battle{String name="F";}static final long IDLE_SAY=30000;long _quietSince,_idleSaid,_looseUntil;double _health;boolean _hurt;final Map<Object,Object> _prey=new HashMap<>(),_skip=new HashMap<>();PhantomFortTactics.Man man(Player p){return _men.get(p.id);}
final Battle _battle=new Battle();final Clan _clan=new Clan();List<PhantomFortTactics.Man> _men=List.of();PhantomFortTactics.Aim _aim=new PhantomFortTactics.Aim(1,false,false);boolean _regrouped,wait,_fresh,_camped,_roof;long _headSince;long _since,_wordAt;PhantomFortTactics.Word _word=PhantomFortTactics.Word.NONE;int waves,retreats;boolean pending(Player p,long now){return wait;}String state(){return "";}
//CODE
static PhantomFortTactics.Man m(int id,boolean alive,boolean out,boolean camp){return new PhantomFortTactics.Man(id,id==0?PhantomFortTactics.Arm.HEALER:id==1?PhantomFortTactics.Arm.TANK:PhantomFortTactics.Arm.MELEE,alive,out,camp,out?100:-1,100,100,!cut.contains(id));}static final Set<Integer> cut=new HashSet<>();
static List<PhantomFortTactics.Man> men(int alive,boolean out,boolean camp){var l=new ArrayList<PhantomFortTactics.Man>();for(int i=0;i<10;i++)l.add(m(i,i<alive,out,camp));return l;}
static long out(Map<Integer,Soldier> s){return s.values().stream().filter(one->one.out).count();}
public static void main(String[] a){LOGGER.setLevel(java.util.logging.Level.OFF);var c=new Check();var s=new HashMap<Integer,Soldier>();for(int i=0;i<10;i++)s.put(i,new Soldier());var boss=new FortCommander(1);List<Npc> bosses=List.of(boss);
 // Глава ещё ставит лагерь — ждут; поставил — волна уходит целиком.
 c._men=men(10,false,true);c.wait=true;c.waves(s,bosses,null,1000);assert out(s)==0&&c._since==1000;c.wait=false;c.waves(s,bosses,null,2000);assert out(s)==10&&c.waves==1&&c._since==0;
 // Кто не у лагеря, с волной не выходит; ждать начинают с первого пришедшего.
 s.values().forEach(one->one.out=false);var mixed=new ArrayList<>(men(10,false,true));mixed.set(9,m(9,true,false,false));c._men=mixed;c.waves(s,bosses,null,3000);assert out(s)==9&&!s.get(9).out;s.values().forEach(one->one.out=false);c._men=men(10,false,false);c._since=5;c.waves(s,bosses,null,4000);assert c._since==0&&out(s)==0;
 c._men=men(5,false,true);c.waves(s,bosses,null,10000);c.waves(s,bosses,null,99999);assert c._since==10000&&out(s)==0;c.waves(s,bosses,null,100000);assert out(s)==5;
 // Впереди трое из десяти — все к лагерю; с флагом и у почти добитого — держатся.
 s.values().forEach(one->one.out=true);c._men=men(3,true,false);PhantomFort.flag=true;c.waves(s,bosses,new Player(1,null),200000);assert out(s)==10&&c.retreats==0;PhantomFort.flag=false;c._aim=new PhantomFortTactics.Aim(1,true,false);boss.hp=12;c.waves(s,bosses,null,200000);assert out(s)==10;c._aim=new PhantomFortTactics.Aim(1,false,false);c.waves(s,bosses,null,200000);assert out(s)==0&&c.retreats==1:"добивать ещё не начали";c.retreats=0;s.values().forEach(one->one.out=true);c._aim=new PhantomFortTactics.Aim(2,true,false);c.waves(s,bosses,null,200000);assert out(s)==0&&c.retreats==1:"добивают другого";
 s.values().forEach(one->one.out=true);boss.hp=13;c._aim=new PhantomFortTactics.Aim(1,true,false);c.waves(s,bosses,null,200000);assert out(s)==0&&!c._regrouped;
 // Собраться перед добиванием — один раз, и это тоже отход.
 s.values().forEach(one->one.out=true);c._men=men(10,true,false);c._aim=new PhantomFortTactics.Aim(1,false,true);c.waves(s,bosses,null,300000);assert out(s)==0&&c._regrouped&&c.retreats==3;
 // Назад дороги нет — не отходят, а бьются.
 for(int i=0;i<10;i++)cut.add(i);c._aim=new PhantomFortTactics.Aim(1,false,false);s.values().forEach(one->one.out=true);c._men=men(2,true,false);assert c.cutOff()==-1;int before=c.retreats;c.waves(s,bosses,null,350000);assert out(s)==10&&c.retreats==before;for(int i=2;i<10;i++)cut.remove(i);c._men=men(2,true,false);c.waves(s,bosses,null,350000);assert c.retreats==before:"дорога есть только у лежачих";for(int i=2;i<10;i++)cut.add(i);s.values().forEach(one->one.out=false);c._men=men(10,false,true);c.order(PhantomFortTactics.Word.STRIKE,350000);c.waves(s,bosses,null,350000);assert out(s)==10:"вперёд — всем, есть дорога назад или нет";
 // И по слову главы тоже; у кого дорога есть, тот отходит.
 c._men=men(10,true,false);c.order(PhantomFortTactics.Word.BACK,350000);c.waves(s,bosses,null,350000);assert out(s)==10;cut.remove(3);cut.remove(4);c._men=men(10,true,false);assert c.cutOff()==8;c.order(PhantomFortTactics.Word.GATHER,350000);c.waves(s,bosses,null,350000);assert out(s)==8&&!s.get(3).out&&!s.get(4).out;c._men=men(10,false,true);assert c.cutOff()==0;
 c._word=PhantomFortTactics.Word.NONE;s.values().forEach(one->one.out=true);c._men=men(3,true,false);cut.clear();cut.add(0);c._men=men(3,true,false);assert c.cutOff()==1;c.waves(s,bosses,null,351000);assert out(s)==1&&s.get(0).out:"отходит тот, кому есть куда";
 // Отставший без дороги к лагерю снова в бою, даже пока велено стоять; глава, который идёт ставить лагерь, — не отставший.
 for(int i=0;i<10;i++)cut.add(i);s.values().forEach(one->one.out=false);c.order(PhantomFortTactics.Word.BACK,352000);c._men=men(10,false,false);c.waves(s,bosses,null,352000);assert out(s)==0;c.waves(s,bosses,new Player(2,null),353000);assert out(s)==9&&!s.get(2).out;c._camped=true;c.waves(s,bosses,new Player(2,null),354000);assert out(s)==10;c._camped=false;cut.clear();c._word=PhantomFortTactics.Word.NONE;
 // Командиры пали, крышу держат, а глава встал в лагере с двумя: ждёт, потом войско приходит за ним само; с лекарем и пятью — выходит сразу. Живого главу никто не ждёт и не ведёт.
 var chief=new Player(9,null);var up=new ArrayList<>(men(6,true,false));for(int i=7;i<10;i++)up.set(i,m(i,true,false,true));c._men=up;Runnable back=()->{for(int i=0;i<10;i++)s.get(i).out=i<6;c._since=c._headSince=0;};back.run();
 c.waves(s,List.of(),chief,360000);c.waves(s,List.of(),chief,389999);assert out(s)==6&&c._headSince==360000;c.waves(s,List.of(),chief,390000);assert out(s)==0&&c._headSince==0:"все за главой";back.run();c._roof=true;c.waves(s,List.of(),chief,400000);c.waves(s,List.of(),chief,900000);assert out(s)==6&&!s.get(9).out:"крышу ещё чистят";c._roof=false;
 back.run();c.waves(s,bosses,chief,1000000);assert c._headSince==0;chief.living=true;back.run();c.waves(s,List.of(),chief,1100000);c.waves(s,List.of(),chief,1130000);assert out(s)==6&&c._headSince==0;chief.living=false;
 up=new ArrayList<>(men(5,true,false));for(int i=5;i<10;i++)up.set(i,new PhantomFortTactics.Man(i,i==8?PhantomFortTactics.Arm.HEALER:PhantomFortTactics.Arm.MELEE,true,false,true,-1,30,30,true));c._men=up;for(int i=0;i<10;i++)s.get(i).out=i<5;c._since=0;c.waves(s,List.of(),chief,1200000);assert out(s)==10&&s.get(9).out&&s.get(0).out;
 // Слово главы — сразу и всем на ногах: «отходим» держит у лагеря, «на командира» поднимает и тех, кто ещё не дошёл, и не даёт отойти.
 c._aim=new PhantomFortTactics.Aim(1,false,false);s.values().forEach(one->one.out=true);c._men=men(9,true,false);c.order(PhantomFortTactics.Word.BACK,400000);c.waves(s,bosses,null,400000);assert out(s)==1&&s.get(9).out;s.get(9).out=false;c._men=men(10,false,true);c.waves(s,bosses,null,401000);c.waves(s,bosses,null,699999);assert out(s)==0;c.waves(s,bosses,null,700000);assert out(s)==10:"молчит пять минут — идут сами";
 s.values().forEach(one->one.out=false);c._men=men(10,false,false);c.order(PhantomFortTactics.Word.STRIKE,800000);c.waves(s,bosses,null,800000);assert out(s)==10;c._men=men(2,true,false);c.waves(s,bosses,null,979999);assert out(s)==10;c.waves(s,bosses,null,980000);assert out(s)==0&&PhantomFort.said.contains("нас мало, отходим к лагерю");
 s.values().forEach(one->one.out=false);c.order(PhantomFortTactics.Word.FOLLOW,990000);assert c.follows();c._men=men(10,false,true);c.waves(s,bosses,null,990000);assert out(s)==10;c._men=men(1,true,false);c.waves(s,bosses,null,9900000);assert out(s)==10;
 // Сторож: урон есть, стоят по слову или впереди никого — молчит; две минуты тишины — всё заново и минуту без строя.
 var w=new Check();w._men=men(5,true,false);assert !w.watch(s,100,false,1000)&&!w.watch(s,99,false,120000)&&w._quietSince==120000;w._hurt=true;assert !w.watch(s,99,false,200000)&&w._quietSince==200000&&!w._hurt;assert !w.watch(s,99,true,300000)&&w._quietSince==300000;w._men=men(0,true,false);assert !w.watch(s,99,false,400000)&&w._quietSince==400000;w._men=men(5,true,false);
 assert !w.watch(s,101,false,519999)&&w._quietSince==400000&&w._idleSaid==519999:"лечатся — это не урон";assert w.deeds(s).startsWith("P stands, 100 left at 0 0; ")&&w.deeds(s).contains("P dead");w._aim=new PhantomFortTactics.Aim(3,true,false);w._prey.put(1,1);w._skip.put(1,1);assert w.watch(s,101,false,520000)&&w._aim.equals(new PhantomFortTactics.Aim(0,true,false))&&w._prey.isEmpty()&&w._skip.isEmpty()&&s.get(0).fighter.ignoreUntil==0&&s.get(0).gate==null&&s.get(0).leg==null&&w._quietSince==520000&&!w.watch(s,101,false,521000);
 w._men=List.of(new PhantomFortTactics.Man(0,PhantomFortTactics.Arm.TANK,true,true,false,100,1,1,true),new PhantomFortTactics.Man(1,PhantomFortTactics.Arm.MELEE,true,true,false,1000,1,1,true),new PhantomFortTactics.Man(2,PhantomFortTactics.Arm.MELEE,true,true,false,1000,1,1,true));assert !w.waits(new Player(0,null),579999)&&w.waits(new Player(0,null),580000);
 // Танк: сперва снимает с лекаря; двое вплотную — Aura of Hate; своих стражников и чужие драки не трогает.
 var ours=new Clan();var tank=new Player(1,ours);var warrior=new Player(2,ours);var healer=new Player(3,ours);healer.soft=true;var alien=new Player(4,new Clan());var one=new Skill(28,0);var aura=new Skill(18,0);tank.skills.put(28,one);tank.skills.put(18,aura);
 var g1=new Defender(1,600,warrior);var g2=new Defender(2,650,healer);World.guards=List.of(new Defender(5,10,tank),new Defender(6,10,alien),new Defender(7,10,null),g1,g2);assert taunt(tank)&&PhantomCompat.cast==g2&&PhantomCompat.used==one;
 g2.seen=false;assert !taunt(tank);g2.seen=true;g2.dead=true;assert taunt(tank)&&PhantomCompat.cast==g1;tank.cooling.add(one);assert !taunt(tank);tank.cooling.clear();tank.mp=14;assert !taunt(tank);tank.mp=100;
 g1.far=100;g2.far=100;g2.dead=false;assert taunt(tank)&&PhantomCompat.used==aura&&PhantomCompat.cast==tank;tank.cooling.add(aura);assert taunt(tank)&&PhantomCompat.used==one;World.guards=List.of(new Defender(5,10,tank));assert !taunt(tank);
 // Сбитого командира оставляют и сам боец, и его слуга; нужного бьют дальше.
 var pet=new Summon();pet.target=boss;PhantomCompat.servitor=pet;tank.target=boss;holdFire(tank,1);assert tank.target==boss&&tank.aborted==0&&pet.target==boss;holdFire(tank,2);assert tank.target==null&&tank.aborted==1&&tank.ai.calm==1&&pet.target==null&&pet.came==1;tank.target=g1;pet.target=g1;holdFire(tank,2);assert tank.target==g1&&pet.target==g1&&pet.came==1;}}
"""

HOME = r"""
class Location{final int x;Location(int a,int b,int c){x=a;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}}
class ThreadPool{static Runnable job;static void execute(Runnable r){job=r;}static void run(){var r=job;job=null;r.run();}}
class Clan{}class PhantomTemplate{enum Role{A}Role getRole(){return Role.A;}}class PhantomSupport{static boolean healed;static boolean act(Player a,Player b,PhantomTemplate.Role r,long n){return healed=true;}}
class Player{int x;boolean sits,moves,combat;double mp=100;Location goal;int getX(){return x;}int getY(){return 0;}boolean isSitting(){return sits;}void standUp(){sits=false;}void sitDown(){sits=true;}boolean isMoving(){return moves;}boolean isInCombat(){return combat;}double getCurrentMpPercent(){return mp;}double getCurrentHpPercent(){return 100;}Clan getClan(){return null;}}
class Defender{boolean dead,combat=true;boolean isDead(){return dead;}boolean isInCombat(){return combat;}boolean isAutoAttackable(Player p){return true;}}
class World{static List<Defender> guards=List.of();static List<Defender> getVisibleObjectsInRange(Object o,Class<?> c,int r){return guards;}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Object a,Object b){return true;}}
class PhantomCompanionManager{static Object hit;static void fight(Player p,Object o){hit=o;}}
class PhantomFortPath{record Spot(int x,int y,int z){}final Location to;PhantomFortPath(Location l){to=l;}}
class PhantomFort{static int count;static PhantomFortPath home(Object b,Location to){count++;if(to.x==666)throw new IllegalStateException();return new PhantomFortPath(to);}}
public class Check{static final int TRAIL_MOVED=200,POST=250,STRIKE=450;static class Place{boolean isInProgress(){return true;}}static class Battle{final Place place=new Place();}static class Soldier{boolean retreating;Location around;PhantomFortPath.Spot post;}
final Battle _battle=new Battle();Location _muster=new Location(0,0,0);volatile PhantomFortPath _home;Location _homeTo;boolean _homeOpen;volatile boolean _homeBusy;static int way=5000;PhantomFortPath marched;
static PhantomFortPath.Spot post(Battle b,Location l){return new PhantomFortPath.Spot(l.x+50,0,0);}Check host(Battle b,Clan c){return this;}static int left(PhantomFortPath r,Player p){return way;}void march(Battle b,Player p,Soldier s,PhantomFortPath r,int stop,long now){marched=r;}static void run(Player p,Location l){p.goal=l;}static boolean supports(PhantomTemplate t){return t!=null;}static boolean greet(Player p,Object h,long n){return false;}static Object head(Clan c){return null;}
//CODE
public static void main(String[] a){var c=new Check();c.homeward(false);assert c.home()==null&&ThreadPool.job!=null;var first=ThreadPool.job;ThreadPool.job=null;c.homeward(true);assert ThreadPool.job==null:"один счёт за раз";first.run();assert PhantomFort.count==1&&c.home()!=null;
 c._muster=new Location(199,0,0);c.homeward(false);assert ThreadPool.job==null;c._muster=new Location(900,0,0);c.homeward(false);ThreadPool.run();assert c.home().to.x==900;c.homeward(true);ThreadPool.run();assert PhantomFort.count==3;c.homeward(true);assert ThreadPool.job==null;
 c._muster=new Location(666,0,0);c.homeward(true);try{ThreadPool.run();assert false;}catch(IllegalStateException e){}assert !c._homeBusy&&c.home().to.x==900:"сорвалось — прежняя дорога цела";
 var s=new Soldier();var p=new Player();var at=new Location(0,0,0);p.x=5000;c.muster(c._battle,at,p,null,s,0);assert c.marched==c._home&&p.goal==null;c.marched=null;way=250;c.muster(c._battle,at,p,null,s,0);assert c.marched==null&&p.goal!=null&&p.goal.x==50;p.goal=null;way=-1;c.muster(c._battle,at,p,null,s,0);assert c.marched==null&&p.goal!=null:"дороги нет — просто бежит, без телепорта";
 way=5000;p.goal=null;p.x=700;c.muster(c._battle,at,p,null,s,0);assert c.marched==null&&p.goal!=null;p.goal=null;p.moves=true;c.muster(c._battle,at,p,null,s,0);assert p.goal==null;p.moves=false;p.sits=true;c.muster(c._battle,at,p,null,s,0);assert !p.sits;
 // На месте: отбиться, потом отдыхать, а полный сил стоит.
 s.retreating=true;p.x=100;p.mp=84;World.guards=List.of(new Defender());c.muster(c._battle,at,p,null,s,0);assert PhantomCompanionManager.hit!=null&&!p.sits;World.guards.get(0).combat=false;PhantomCompanionManager.hit=null;c.muster(c._battle,at,p,null,s,0);assert PhantomCompanionManager.hit==null&&p.sits;p.sits=false;p.mp=85;c.muster(c._battle,at,p,null,s,0);assert !p.sits;
 c.muster(c._battle,at,p,new PhantomTemplate(),s,1);assert PhantomSupport.healed;
 // Лагерь переехал — и место у него новое.
 c.muster(c._battle,new Location(1000,0,0),p,null,s,0);assert s.post.x()==1050;}}
"""

LEADER = r"""
class WorldObject{}
class Creature extends WorldObject{int x;boolean dead;int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}boolean isDead(){return dead;}String getName(){return "N";}double calculateDistance3D(Creature c){return Math.abs(x-c.x);}double calculateDistance2D(Creature c){return Math.abs(x-c.x);}}
class Clan{int leader=1;int getLeaderId(){return leader;}int getId(){return 5;}}
class Defender extends Creature{boolean isAutoAttackable(Player p){return true;}}
class Location{final int x;Location(int a,int b,int c){x=a;}}
class Player extends Creature{final int id;final Clan clan;final PhantomTemplate.Role role;boolean living,combat;double hp=100;Object target;Location goal;Player(int i,Clan c,int x,PhantomTemplate.Role r){id=i;clan=c;this.x=x;role=r;}int getObjectId(){return id;}Clan getClan(){return clan;}double getCurrentHpPercent(){return hp;}boolean isInCombat(){return combat;}Object getTarget(){return target;}}
class PhantomTemplate{enum Role{HEALER,DAMAGE}Role r;PhantomTemplate(Role x){r=x;}Role getRole(){return r;}}
class PhantomCompanionManager{static Object hit;static boolean living(Player p){return p.living;}static void fight(Player p,Object o){hit=o;}}
class PhantomSupport{static Player healed;static int by;static List<Player> buffed;static String orderHeal(Player p,Player t){healed=t;by=p.id;return "";}static boolean visit(Player p,List<Player> l,long now){buffed=l;return true;}}
class PhantomSiege{static class Fighter{long movedAt,ignoreUntil;}static boolean stalled(Fighter f,Object o,long now){return false;}}
class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class GeoEngine{static boolean seen=true;static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Object a,Object b){return seen;}}
class PhantomFortPath{}
class PhantomFortHost{int cut;int cutOff(){return cut;}PhantomFortTactics.Word told;PhantomFortPath road;void order(PhantomFortTactics.Word w,long now){told=w;}PhantomFortPath trail(Player h,long now){return road;}static PhantomFortTactics.Arm arm(Player p){return p.role==PhantomTemplate.Role.HEALER?PhantomFortTactics.Arm.HEALER:PhantomFortTactics.Arm.MELEE;}}
enum Duty{WAIT,LEAVE}
class FortObjectives{static Duty state=Duty.WAIT;static Duty duty(Object place,boolean attacker,boolean post){return state;}}
public class Check{static final int SHOOT=800,POST=250,LEG=800,NURSE=75;static boolean on=true,open=true;static int way=100;static boolean enabled(){return on;}static final List<String> said=new ArrayList<>();static void shout(Clan c,String s){said.add(s);}static class Soldier{String why;final PhantomSiege.Fighter fighter=new PhantomSiege.Fighter();}static class Place{boolean on=true;boolean isInProgress(){return on;}}static class Battle{final Place place=new Place();final Map<Integer,PhantomFortHost> hosts=new HashMap<>();}
final Map<Integer,Battle> _battles=new HashMap<>();final Map<Integer,Soldier> _soldiers=new HashMap<>();PhantomFortPath marched;static boolean walkable(Player p,int x,int y,int z){return open;}static void run(Player p,Location l){p.goal=l;}static int left(PhantomFortPath r,Player p){return way;}void march(Battle b,Player p,Soldier s,PhantomFortPath r,int stop,long now){assert stop==POST;marched=r;}
//CODE
public static void main(String[] a){var c=new Check();var clan=new Clan();var H=PhantomTemplate.Role.HEALER;var D=PhantomTemplate.Role.DAMAGE;var head=new Player(1,clan,0,D);head.living=true;var b=new Battle();var host=new PhantomFortHost();b.hosts.put(5,host);c._battles.put(101,b);
 // Слушают только главу, только живого, только в бою и только приказ.
 FortObjectives.state=Duty.LEAVE;assert c.onClanChat(head,clan,"за мной")&&said.remove(0).contains("капитан пал")&&host.told==null;
 FortObjectives.state=Duty.WAIT;assert c.onClanChat(head,clan,"за мной")&&host.told==PhantomFortTactics.Word.FOLLOW&&said.equals(List.of("идём за тобой"));assert c.onClanChat(head,clan,"собрались")&&c.onClanChat(head,clan,"на командира")&&c.onClanChat(head,clan,"отходим")&&said.equals(List.of("идём за тобой","собираемся у лагеря, ждём тебя","пошли на командира","отходим к лагерю"));
 said.clear();host.cut=-1;assert c.onClanChat(head,clan,"отходим")&&c.onClanChat(head,clan,"собрались")&&c.onClanChat(head,clan,"за мной")&&said.equals(List.of("назад отсюда не вывести, бьёмся дальше","назад отсюда не вывести, бьёмся дальше","идём за тобой"));host.cut=3;assert c.onClanChat(head,clan,"отходим")&&said.get(3).equals("отходим, но не всем есть дорога, остальные бьются");host.cut=0;
 host.told=null;assert !c.onClanChat(head,clan,"привет");var other=new Player(2,clan,0,D);other.living=true;assert !c.onClanChat(other,clan,"за мной");head.living=false;assert !c.onClanChat(head,clan,"за мной");head.living=true;b.place.on=false;assert !c.onClanChat(head,clan,"за мной");b.place.on=true;on=false;assert !c.onClanChat(head,clan,"за мной");on=true;b.hosts.clear();assert !c.onClanChat(head,clan,"за мной")&&host.told==null;
 // Лечит его один ближайший лекарь; здорового и пешку-главу так не лечат; мёртвого поднимает тот же приказ.
 var near=new Player(10,clan,300,H);var far=new Player(11,clan,500,H);var fallen=new Player(12,clan,100,H);fallen.dead=true;var stranger=new Player(13,new Clan(),50,H);var man=new Player(14,clan,10,D);for(var p:List.of(near,far,fallen,stranger,man)){World.all.put(p.id,p);c._soldiers.put(p.id,new Soldier());}
 head.hp=74;c.nurse(far,head);assert PhantomSupport.healed==null;c.nurse(man,head);assert PhantomSupport.healed==null;c.nurse(near,head);assert PhantomSupport.healed==head&&PhantomSupport.by==10;PhantomSupport.healed=null;head.hp=75;c.nurse(near,head);assert PhantomSupport.healed==null;head.dead=true;c.nurse(near,head);assert PhantomSupport.healed==head;PhantomSupport.healed=null;head.dead=false;head.hp=10;head.living=false;c.nurse(near,head);c.nurse(near,null);assert PhantomSupport.healed==null;head.living=true;near.x=801;far.x=900;c.nurse(near,head);assert PhantomSupport.healed==null;near.x=300;
 // Бафают живого рядом и до боя.
 assert greet(near,head,0)&&PhantomSupport.buffed.equals(List.of(head));near.combat=true;assert !greet(near,head,0);near.combat=false;near.x=801;assert !greet(near,head,0);near.x=300;head.dead=true;assert !greet(near,head,0);head.dead=false;head.living=false;assert !greet(near,head,0)&&!greet(near,null,0);head.living=true;
 // За ним: бьют его цель, рядом стоят, близко бегут прямо, а через стену — дорогой; дороги нет — воюют сами.
 var s=new Soldier();var foe=new Defender();foe.x=600;head.target=foe;head.combat=true;man.x=100;assert c.follow(b,man,s,host,head,false,5)&&PhantomCompanionManager.hit==foe;PhantomCompanionManager.hit=null;assert c.follow(b,man,s,host,head,true,5)&&PhantomCompanionManager.hit==null&&s.fighter.movedAt==5&&man.goal==null;
 foe.x=901;assert c.follow(b,man,s,host,head,false,5)&&PhantomCompanionManager.hit==null:"далёкую цель главы бьёт он сам";foe.x=600;foe.dead=true;assert c.follow(b,man,s,host,head,false,5)&&PhantomCompanionManager.hit==null;foe.dead=false;head.combat=false;assert c.follow(b,man,s,host,head,false,5)&&PhantomCompanionManager.hit==null;man.x=251;assert c.follow(b,man,s,host,head,false,6)&&man.goal!=null&&man.goal.x==0;man.goal=null;
 open=false;assert !c.follow(b,man,s,host,head,false,7);host.road=new PhantomFortPath();assert c.follow(b,man,s,host,head,false,7)&&c.marched==host.road&&man.goal==null;c.marched=null;way=-1;assert !c.follow(b,man,s,host,head,false,7)&&c.marched==null;way=5;open=true;GeoEngine.seen=false;man.x=10;assert c.follow(b,man,s,host,head,false,8)&&c.marched==host.road;}}
"""

ROADS = r"""
public class Check{
 // Форт 40 на 40 клеток в чистом поле: стена по краю, в южной стене двое ворот — одни ломаются, другие нет. Внутри башня на 200 выше, на неё ведёт лестница с востока; с запада — обрыв.
 static int wall(int x,int y){return (x==10||x==49)&&y>=10&&y<=49||(y==10||y==49)&&x>=10&&x<=49?1:0;}
 static boolean gate(int x,int y){return y==10&&(x==15||x==16||x==40||x==41);}
 static int height(int x,int y){if(x>=25&&x<=30&&y>=25&&y<=30)return 200;if(y>=27&&y<=28&&x>30&&x<=40)return 200-20*(x-30);return 0;}
 static final PhantomFortPath.Ground G=new PhantomFortPath.Ground(){
  public int floor(int x,int y,int z){return height(x,y);}
  public boolean step(int x,int y,int z,int tx,int ty){return (wall(tx,ty)==0||gate(tx,ty))&&(wall(x,y)==0||gate(x,y))&&(x==tx||y==ty||wall(x,ty)==0&&wall(tx,y)==0);}};
 static int w(int cell){return cell*16+8;}
 static PhantomFortPath.Shut door(int x,int toll){return new PhantomFortPath.Shut(new int[]{x*16-8,x*16+40,x*16+40,x*16-8},new int[]{10*16+4,10*16+4,10*16+12,10*16+12},-50,150,toll);}
 static PhantomFortPath to(int x,int y,List<PhantomFortPath.Shut> doors){return new PhantomFortPath(G,doors,List.of(new PhantomFortPath.Spot(w(x),w(y),height(x,y))),w(30),w(30),2000,(ax,ay,az)->ay<-200);}
 static boolean through(PhantomFortPath f,int x,int y,int gateX){return f.walk(w(x),w(y),height(x,y),G,99999).stream().anyMatch(s->(s.y()>>4)==10&&Math.abs((s.x()>>4)-gateX)<=1);}
 public static void main(String[] a){
  // Дверь штаба не ломается: дорога — через другие ворота, хоть они и дальше.
  var f=to(20,20,List.of(door(15,-1),door(40,600)));assert f.entry()!=null&&f.entry().y()<-200:"вход снаружи";
  int left=f.left(f.entry().x(),f.entry().y(),0,G);assert left>600:left;assert through(f,f.entry().x()>>4,f.entry().y()>>4,40)&&!through(f,f.entry().x()>>4,f.entry().y()>>4,15);
  // Обе ломаются — ближние. Обойдётся их выломать дорого — всё равно ближние, а не бесконечность.
  f=to(20,20,List.of(door(15,600),door(40,600)));assert through(f,18,-5,15);assert f.left(w(18),w(-5),0,G)>=600;
  // Все закрыты намертво — дороги нет, и точка сбора не придумывается.
  f=to(20,20,List.of(door(15,-1),door(40,-1)));assert f.entry()==null&&f.left(w(18),w(-5),0,G)==-1&&f.walk(w(18),w(-5),0,G,800).isEmpty();
  // Наверх — только по лестнице, вниз — прыжком: с запада ближе обрыв, но на него не взобраться.
  f=to(27,27,List.of());var way=f.walk(w(20),w(27),0,G,99999);assert way.stream().anyMatch(s->s.x()>=w(38)):"по лестнице";var end=way.get(way.size()-1);assert end.z()==200&&(end.x()>>4)==27:end;
  for(int i=1;i<way.size();i++)assert way.get(i).z()-way.get(i-1).z()<=40:"не по стене";
  f=to(20,27,List.of());way=f.walk(w(26),w(27),200,G,99999);assert way.get(0).z()==200&&way.stream().noneMatch(s->s.x()>w(31)):"вниз прыжком";assert f.left(w(26),w(27),200,G)>400:"и это не даром";
  // Точка вплотную к стене всё равно на дороге; даль прогулки ограничена; дошёл — стоит.
  assert f.left(10*16+8,w(20),0,G)>0;assert f.walk(w(40),w(40),0,G,160).size()==10;assert f.left(w(20),w(27),0,G)==0&&f.walk(w(20),w(27),0,G,800).size()==1;
  // Комната над двором, лестницы нет: из неё спрыгивают, как после возрождения в штабе, а в неё дороги нет.
  final PhantomFortPath.Ground two=new PhantomFortPath.Ground(){public int floor(int x,int y,int z){return x>=5&&x<=8&&y>=0&&y<=3&&z>150?300:0;}public boolean step(int x,int y,int z,int tx,int ty){return true;}};
  f=new PhantomFortPath(two,List.of(),List.of(new PhantomFortPath.Spot(w(-10),w(1),0)),0,0,800,(x,y,z)->false);assert f.left(w(6),w(1),300,two)>250:f.left(w(6),w(1),300,two);assert f.left(w(6),w(1),0,two)==256:"под ней — просто двор";
  f=new PhantomFortPath(two,List.of(),List.of(new PhantomFortPath.Spot(w(6),w(1),300)),0,0,800,(x,y,z)->false);assert f.left(w(-10),w(1),0,two)==-1&&f.left(w(8),w(3),300,two)>0;
  // Цели — по середине клетки. Числа Нарселла: крайняя клетка казалась в 69 от флагштока, а стоять в ней пришлось бы в 77.
  final PhantomFortPath.Ground flat=new PhantomFortPath.Ground(){public int floor(int x,int y,int z){return x>9682?-3000:-2328;}public boolean step(int x,int y,int z,int tx,int ty){return true;}};
  final var goals=PhantomFortPath.around(flat,154898,55303,-2332,70,120);assert goals.size()>40&&goals.stream().allMatch(g->Math.hypot(g.x()-154898,g.y()-55303)<=70&&(g.x()&15)==8&&(g.y()&15)==8&&g.z()==-2328):goals;assert goals.stream().noneMatch(g->g.x()==154856&&g.y()==55368);
  // Дверь в проёме видно, и только на её высоте.
  var d=door(15,600);assert d.between(w(15),w(9),w(15),w(11),0)&&!d.between(w(15),w(9),w(15),w(11),150)&&!d.between(w(20),w(9),w(20),w(11),0)&&!d.between(w(15),w(6),w(15),w(8),0);}}
"""

FLAG = r"""
class ThreadPool{static void execute(Runnable r){r.run();}}
enum ItemProcessType{DESTROY}
class Item{static int ids=100;final int id,oid=++ids;final boolean weapon;boolean worn;Item(int i,boolean w){id=i;weapon=w;}int getId(){return id;}int getObjectId(){return oid;}boolean isArmor(){return !weapon;}boolean isEquipped(){return worn;}}
class Inventory{static final int PAPERDOLL_RHAND=1,PAPERDOLL_LHAND=2;final List<Item> items=new ArrayList<>();Item getItemByItemId(int id){return items.stream().filter(i->i.id==id).findFirst().orElse(null);}Item getItemByObjectId(int id){return items.stream().filter(i->i.oid==id).findFirst().orElse(null);}
 Item getPaperdollItem(int s){return items.stream().filter(i->i.worn&&i.weapon==(s==PAPERDOLL_RHAND)).findFirst().orElse(null);}void equipItem(Item it){if(it.weapon)items.stream().filter(i->i.weapon).forEach(i->i.worn=false);if(it.id==9819)items.forEach(i->i.worn=false);it.worn=true;}void unEquipItemInSlot(int s){Item i=getPaperdollItem(s);if(i!=null)i.worn=false;}}
class Vars{final Map<String,String> map=new HashMap<>();int stored;String getString(String k,String d){return map.getOrDefault(k,d);}void set(String k,String v){map.put(k,v);}void remove(String k){map.remove(k);}boolean hasVariable(String k){return map.containsKey(k);}void storeMe(){stored++;}}
class Party{int size=3;}
class Player{final int id;final Inventory bag=new Inventory();final Vars vars=new Vars();boolean flag,dead,casting,online=true,fights=true;Party party;Player(int i){id=i;}int getObjectId(){return id;}String getName(){return "P"+id;}Inventory getInventory(){return bag;}Vars getVariables(){return vars;}boolean head=true;boolean isClanLeader(){return head;}boolean isCombatFlagEquipped(){return flag;}void setCombatFlagEquipped(boolean b){flag=b;}boolean isDead(){return dead;}boolean isCastingNow(){return casting;}void abortCast(){casting=false;}void destroyItem(ItemProcessType t,Item i,Object r,boolean m){bag.items.remove(i);}void broadcastUserInfo(){}Party getParty(){return party;}void leaveParty(){party=null;}}
class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){Player p=all.get(id);return p!=null&&p.online?p:null;}}
class Fort{int getResidenceId(){return 101;}}class FortManager{static FortManager getInstance(){return new FortManager();}List<Fort> getForts(){return List.of(new Fort());}}
/** Как у Mobius: флаг знает, у кого он; чужой он не заберёт. */
class FortSiegeManager{static int holder;static boolean back;static FortSiegeManager getInstance(){return new FortSiegeManager();}void dropCombatFlag(Player p,int fort){if(holder==p.id){holder=0;back=true;Item f=p.bag.getItemByItemId(9819);p.bag.items.remove(f);p.flag=false;}}}
class PhantomCompat{static void refreshExpertisePenalty(Player p){}}class PhantomHunterOutfit{static void syncShots(Player p){}}class PhantomSiege{static class Field{}}
public class Check{static final Logger LOGGER=Logger.getLogger("t");static final int FLAG=9819;static final String ARMS_VARIABLE="arms";static class Soldier{Party party;}
 final Set<Integer> _flagged=java.util.concurrent.ConcurrentHashMap.newKeySet();final Map<Integer,Soldier> _soldiers=new HashMap<>();PhantomSiege.Field battleOf(Player p){return p.fights?new PhantomSiege.Field():null;}
//CODE
 Player p;Item sword,shield;
 /** Глава с мечом и щитом взял флаг. */
 Check(){LOGGER.setLevel(Level.OFF);p=new Player(7);World.all.put(7,p);sword=new Item(1,true);shield=new Item(2,false);p.bag.items.add(sword);p.bag.items.add(shield);sword.worn=shield.worn=true;arms(p);Item f=new Item(FLAG,true);p.bag.items.add(f);p.bag.equipItem(f);p.flag=true;FortSiegeManager.holder=7;_soldiers.put(7,new Soldier());assert carries(p)&&!sword.worn&&p.vars.stored==1;}
 void clean(String how){assert !carries(p)&&p.bag.getItemByItemId(FLAG)==null&&!p.flag:how+": флаг остался";assert sword.worn&&shield.worn:how+": без оружия";assert p.vars.map.isEmpty()&&_flagged.isEmpty():how;}
 public static void main(String[] a){
  // В бою флаг его.
  Check t=new Check();t.disarm();assert t.carries(t.p);
  // Бой кончился, выключили ключ, ушёл в пати живого — всё это «не в бою».
  t.p.casting=true;t.p.fights=false;t.disarm();t.clean("вышел из боя");assert FortSiegeManager.back&&!t.p.casting;
  // Переворот в клане: флаг у бывшего главы, а бой идёт.
  t=new Check();FortSiegeManager.back=false;t.p.head=false;t.disarm();t.clean("уже не глава");assert FortSiegeManager.back;
  // Mobius сам снял флаг (смерть, телепорт, конец осады): остаётся вернуть оружие, но не мёртвому.
  t=new Check();FortSiegeManager.getInstance().dropCombatFlag(t.p,101);t.p.dead=true;t.disarm();assert !t.sword.worn&&!t._flagged.isEmpty();t.p.dead=false;t.disarm();t.clean("погиб");
  // Уход бойца: флаг, пати этого боя. Чужую пати не трогает.
  t=new Check();t.p.party=t._soldiers.get(7).party=new Party();t.quit(t.p);assert t.p.party==null&&!t.carries(t.p)&&t._soldiers.isEmpty();t.disarm();t.clean("ушёл");t.p.party=new Party();t.quit(t.p);assert t.p.party!=null;t._soldiers.put(7,new Soldier());t._soldiers.get(7).party=new Party();t.quit(t.p);assert t.p.party!=null;
  // Сервер упал: флаг в сумке, ни один форт о нём не помнит, память модуля пуста.
  t=new Check();FortSiegeManager.holder=0;t._flagged.clear();t.restored(t.p);t.clean("после падения");
  // Вышел из игры с флагом и вошёл снова: флаг снял Mobius, оружие вернул вход.
  t=new Check();t.p.online=false;t.disarm();assert t._flagged.isEmpty();FortSiegeManager.getInstance().dropCombatFlag(t.p,101);t.p.online=true;t.restored(t.p);t.clean("вернулся");
  // Без флага и без памяти о нём вход никого не раздевает.
  Player q=new Player(8);Item s=new Item(1,true);q.bag.items.add(s);s.worn=true;t.restored(q);assert s.worn;}}
"""

WHO = r"""
class PhantomHuntersConfig{static boolean HUNTER_FORTS=true;}
class Member{final Player p;Member(Player x){p=x;}Player getPlayer(){return p;}String getName(){return p.name;}}
class Clan{final List<Player> list=new ArrayList<>();Member leader;int fort;int getFortId(){return fort;}Member getLeader(){return leader;}List<Player> getOnlineMembers(int i){return list.stream().filter(Player::isOnline).toList();}}
class Player{final String name;final boolean human;Clan clan;int level=75;boolean online=true,store;boolean isClanLeader(){return clan.leader!=null&&clan.leader.p==this;}Player(String n,Clan c,boolean h){name=n;clan=c;human=h;c.list.add(this);}int getObjectId(){return name.hashCode();}Clan getClan(){return clan;}int getLevel(){return level;}boolean isOnline(){return online;}boolean isInStoreMode(){return store;}}
class PhantomCompanionManager{static boolean living(Player p){return p.human;}}
class PhantomData{static final Set<String> pawns=new HashSet<>();static PhantomData getInstance(){return new PhantomData();}Object getTemplate(String n){return pawns.contains(n)?"":null;}}
class FortSiege{final Set<Clan> attackers=new HashSet<>();Clan owner;boolean on;Set<Clan> getAttackerClans(){return attackers;}boolean isInProgress(){return on;}boolean checkIsAttacker(Clan c){return attackers.contains(c);}boolean checkIsDefender(Clan c){return c==owner;}}
class Fort{final FortSiege siege=new FortSiege();FortSiege getSiege(){return siege;}}class FortManager{static final Fort F=new Fort();static FortManager getInstance(){return new FortManager();}List<Fort> getForts(){return List.of(F);}}
class PhantomSiege{static class Field{FortSiege siege;}}
class PhantomFortTactics{static final int MOST=45;}
class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
public class Check{static class Trip{Player leader;Clan clan;}static class Soldier{boolean poor;}static class Battle extends PhantomSiege.Field{FortSiege place;volatile PhantomFortModel.Stage stage;long started;Object roads="";}
 final Map<Integer,Battle> _battles=new HashMap<>();final Map<Integer,Soldier> _soldiers=new HashMap<>();volatile Trip _trip;
//CODE
 public static void main(String[] a){final Check t=new Check();final FortSiege siege=FortManager.F.siege;final Clan ours=new Clan(),theirs=new Clan(),strangers=new Clan();siege.owner=theirs;theirs.fort=101;
  final Player pawn=new Player("Pawn",ours,false),man=new Player("Man",ours,true),guard=new Player("Guard",theirs,false),viewer=new Player("Viewer",strangers,false);PhantomData.pawns.addAll(List.of("Pawn","Guard","Viewer"));
  assert !t.goes(pawn)&&!t.soon(ours,0)&&!t.holds(ours)&&t.holds(theirs)&&!t.soon(theirs,0):"тихо";
  siege.attackers.add(ours);assert t.soon(ours,0)&&t.soon(theirs,0)&&!t.soon(strangers,0)&&t.holds(ours)&&!t.holds(strangers);
  final Battle b=new Battle();b.siege=b.place=siege;t._battles.put(101,b);
  for(var stage:PhantomFortModel.Stage.values()){b.stage=stage;final boolean call=stage==PhantomFortModel.Stage.GATHER||stage==PhantomFortModel.Stage.FIGHT;assert t.goes(pawn)==call&&t.goes(guard)==call:stage;assert !t.goes(man)&&!t.goes(viewer);assert t.battleOf(pawn)==null:"боя ещё нет";}
  siege.on=true;b.started=1;assert t.battleOf(pawn)==b&&t.battleOf(guard)==b&&t.battleOf(man)==null&&t.battleOf(viewer)==null;
  // Дороги ещё не готовы, денег на дорогу нет, сидит в лавке, мал — не идёт.
  b.roads=null;assert !t.goes(pawn);b.roads="";final Soldier s=new Soldier();s.poor=true;t._soldiers.put(pawn.getObjectId(),s);assert !t.goes(pawn);s.poor=false;assert t.goes(pawn);pawn.store=true;assert !t.goes(pawn);pawn.store=false;pawn.level=60;assert !t.goes(pawn)&&t.battleOf(pawn)==null;pawn.level=75;
  // Места: сорок пять, одно из них — главы-пешки; лишний не числится на осаде, бедный и вышедший места не занимают, чужой клан не в счёт.
  t._soldiers.clear();final List<Player> host=new ArrayList<>();for(int i=0;i<44;i++){final Player one=new Player("S"+i,ours,false);host.add(one);World.all.put(one.getObjectId(),one);t._soldiers.put(one.getObjectId(),new Soldier());}
  assert t.goes(pawn);ours.leader=new Member(new Player("Chief",ours,false));final Player chief=ours.leader.p;assert !t.goes(pawn)&&t.battleOf(pawn)==null&&t.goes(chief)&&t.battleOf(chief)==b&&t.goes(host.get(0));
  final Soldier broke=t._soldiers.get(host.get(0).getObjectId());broke.poor=true;assert t.goes(pawn)&&!t.goes(host.get(0));broke.poor=false;World.all.remove(host.get(1).getObjectId());assert t.goes(pawn);World.all.put(host.get(1).getObjectId(),host.get(1));final Clan was=host.get(2).clan;host.get(2).clan=theirs;assert t.goes(pawn);host.get(2).clan=was;
  World.all.put(chief.getObjectId(),chief);t._soldiers.put(chief.getObjectId(),new Soldier());assert !t.goes(pawn);final Soldier seat=t._soldiers.remove(host.get(5).getObjectId());assert t.goes(pawn):"глава сидит на своём месте, а не на чужом";t._soldiers.put(host.get(5).getObjectId(),seat);t._soldiers.get(chief.getObjectId()).poor=true;assert t.goes(pawn)&&!t.goes(chief):"главе не на что доехать — его место свободно";t._soldiers.remove(chief.getObjectId());
  ours.leader=new Member(man);assert t.goes(pawn);final Player last=new Player("S44",ours,false);World.all.put(last.getObjectId(),last);t._soldiers.put(last.getObjectId(),new Soldier());assert !t.goes(pawn);t._soldiers.clear();ours.leader=null;
  // Бой кончился раньше, чем это заметил ход мира: никто никуда не бежит, и новый хозяин тоже.
  siege.on=false;assert !t.goes(pawn)&&!t.goes(guard);siege.on=true;
  // Ключ выключили посреди боя.
  PhantomHuntersConfig.HUNTER_FORTS=false;assert !t.goes(pawn)&&t.battleOf(pawn)==null&&!t.soon(ours,0)&&t.holds(theirs)&&t.holds(ours);PhantomHuntersConfig.HUNTER_FORTS=true;
  // Глава везёт запись: он занят, а клан не распустят и на дуэль не позовут.
  t._battles.clear();siege.attackers.clear();final Trip trip=new Trip();trip.leader=viewer;trip.clan=strangers;t._trip=trip;assert t.goes(viewer)&&!t.goes(pawn)&&t.soon(strangers,0)&&t.holds(strangers);
  // Хозяин форта дома: глава-живой сам, а у клана пешек — любой живой.
  final Clan human=new Clan();final Player lord=new Player("Lord",human,true),friend=new Player("Friend",human,true);human.leader=new Member(lord);assert home(human);lord.online=false;assert !home(human):"друг не хозяин";
  final Clan mixed=new Clan();final Player head=new Player("Guard",mixed,false),guest=new Player("Guest",mixed,true);mixed.leader=new Member(head);assert home(mixed);guest.online=false;assert !home(mixed);}}
"""

WARN = r"""
class PhantomHuntersConfig{static boolean HUNTER_SIEGE_ASK_LEAVE=true;}
class Siegable{final Calendar date=Calendar.getInstance();final Clan clan;Siegable(Clan c,long at){clan=c;date.setTimeInMillis(at);}Calendar getSiegeDate(){return date;}boolean checkIsAttacker(Clan c){return c==clan;}boolean checkIsDefender(Clan c){return false;}}
class Player{final int level;Player(int l){level=l;}int getObjectId(){return 7;}int getLevel(){return level;}}
class Clan{final List<Player> list=new ArrayList<>();List<Player> getOnlineMembers(int i){return list;}}
class ClanTable{static final List<Clan> all=new ArrayList<>();static ClanTable getInstance(){return new ClanTable();}List<Clan> getClans(){return all;}}
class PhantomRelations{static boolean isHunter(Player p){return true;}}class PhantomCompanionManager{static int said;static boolean living(Player p){return false;}static void partySayAsIs(Player p,String s){said++;}}class PhantomSpeech{static String format(String s,Object... a){return s;}}
public class Check{final Set<String> _warned=java.util.concurrent.ConcurrentHashMap.newKeySet();static Player livingMate(Player p){return p;}
//CODE
 public static void main(String[] a){final Clan c=new Clan();c.list.add(new Player(70));ClanTable.all.add(c);final Check t=new Check();final long now=1_000_000_000_000L;final Siegable castle=new Siegable(c,now+500000),fort=new Siegable(c,now+520000),same=new Siegable(c,now+500000);
  for(int i=0;i<20;i++){t.warn(castle,20,now+i*10000);t.warn(fort,61,now+i*10000);}assert PhantomCompanionManager.said==2:PhantomCompanionManager.said;
  t.warn(same,20,now);assert PhantomCompanionManager.said==3:"тот же час, другая осада";castle.date.setTimeInMillis(now+14L*86400000);t.warn(castle,20,now+14L*86400000-300000);assert PhantomCompanionManager.said==4:"новая осада того же замка";t.warn(new Siegable(c,now+400000),71,now);assert PhantomCompanionManager.said==4:"мал";}}
"""

TRIP = r"""
class Player{final int id=5;long adena=900000;int getObjectId(){return id;}String getName(){return "Head";}long getAdena(){return adena;}}
class World{static Player online;static Player getPlayer(int id){return online;}}
class Clan{final int id;boolean living,home;Clan(int i){id=i;ClanTable.all.put(i,this);}int getId(){return id;}String getName(){return "C"+id;}}
class ClanTable{static final Map<Integer,Clan> all=new HashMap<>();static ClanTable getInstance(){return new ClanTable();}Clan getClan(int id){return all.get(id);}}
class PhantomClanPower{static boolean hasLiving(Clan c){return c.living;}}class PhantomHuntersConfig{static boolean HUNTER_FORTS_PLAYER_OWNED=true;}
class SiegeClan{final int id;SiegeClan(int i){id=i;}int getClanId(){return id;}}
class FortSiege{final Fort fort;final List<SiegeClan> attackers=new ArrayList<>();FortSiege(Fort f){fort=f;}Calendar getSiegeDate(){return Calendar.getInstance();}Fort getFort(){return fort;}List<SiegeClan> getAttackerClans(){return attackers;}void removeAttacker(Clan c){attackers.removeIf(a->a.id==c.id);}}
class Fort{Clan owner;final FortSiege siege=new FortSiege(this);String getName(){return "Shanty";}Clan getOwnerClan(){return owner;}FortSiege getSiege(){return siege;}}
class TerritoryWarManager{static long start;static boolean over,channel;static TerritoryWarManager getInstance(){return new TerritoryWarManager();}long getTWStartTimeInMillis(){return start;}boolean isRegistrationOver(){return over;}boolean isTWChannelOpen(){return channel;}}
class GlobalVariablesManager{static final Map<String,Object> map=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}void set(String k,Object v){map.put(k,v);}}
class PhantomGlobals{static void save(String k){}}class PhantomSiege{static boolean en(){return false;}}class PhantomNews{static int said;static void post(String a,String b,String c,Player d){said++;}}class PhantomSpeech{static String format(String s,Object... a){return s;}}class Rnd{static double nextDouble(){return 0;}}
public class Check{static final Logger LOGGER=Logger.getLogger("t");static final int TICK=10000;static final String LAST_VARIABLE="last_",NEXT_VARIABLE="next";static class Trip{final Player leader=new Player();final Clan clan=new Clan(3);final Fort fort=new Fort();final Object merchant=null;long until=600000;boolean asked;}
 Trip _trip;static boolean answer;static int asked;static boolean ask(Object m,Player p,Fort f){asked++;return answer;}static boolean home(Clan c){return c.home;}static void say(Clan c,String a,String b){}
//CODE
 public static void main(String[] a){LOGGER.setLevel(Level.OFF);final Check t=new Check();
  t._trip=new Trip();World.online=t._trip.leader;t.forgetTrip(500000);assert t._trip!=null;t.forgetTrip(610000);assert t._trip!=null:"ещё тик у самого главы";t.forgetTrip(610001);assert t._trip==null:"срок вышел";
  t._trip=new Trip();World.online=null;t.forgetTrip(1);assert t._trip==null:"вышел из игры";t._trip=new Trip();World.online=new Player();t.forgetTrip(1);assert t._trip==null:"вернулся другим объектом";
  t._trip=new Trip();t._trip.asked=true;t.forgetTrip(9999999);assert t._trip!=null:"у торговца: ответ вот-вот";
  // До битвы важна запись, в битву — канал.
  TerritoryWarManager.start=1000;for(int bits=0;bits<4;bits++){TerritoryWarManager.over=(bits&1)!=0;TerritoryWarManager.channel=(bits&2)!=0;assert lands(999)==TerritoryWarManager.over&&lands(1000)==TerritoryWarManager.channel:bits;}
  answer=false;t.register(t._trip);assert t._trip==null&&GlobalVariablesManager.map.containsKey("last_3")&&!GlobalVariablesManager.map.containsKey("next")&&PhantomNews.said==0;
  answer=true;GlobalVariablesManager.map.clear();t.register(new Trip());assert GlobalVariablesManager.map.keySet().equals(Set.of("last_3","next"))&&PhantomNews.said==1;
  // Форт живого клана: хозяин вышел, пока глава ехал, — торговца не спрашивают, взнос цел, новости нет (проверка перед выпуском 2026-12-26).
  final Clan lords=new Clan(9);lords.living=true;final Trip late=new Trip();late.fort.owner=lords;asked=0;GlobalVariablesManager.map.clear();t.register(late);assert asked==0&&PhantomNews.said==1&&GlobalVariablesManager.map.keySet().equals(Set.of("last_3")):"хозяина нет";
  lords.home=true;t.register(late);assert asked==1&&PhantomNews.said==2;PhantomHuntersConfig.HUNTER_FORTS_PLAYER_OWNED=false;t.register(late);assert asked==1:"ключ выключили в дороге";PhantomHuntersConfig.HUNTER_FORTS_PLAYER_OWNED=true;
  final Clan pawns=new Clan(8);late.fort.owner=pawns;assert mayAttack(late.fort);late.fort.owner=null;assert mayAttack(late.fort);
  // Ушёл к началу боя: снимаются кланы пешек, клан с живым остаётся.
  final Clan rival=new Clan(7);rival.living=true;for(int id:new int[]{3,7,8,55})late.fort.siege.attackers.add(new SiegeClan(id));t.withdraw(late.fort.siege);assert late.fort.siege.attackers.stream().map(SiegeClan::getClanId).toList().equals(List.of(7,55)):late.fort.siege.attackers;}}
"""

FALLEN = r"""
class Location{final int x;Location(int x,int y,int z){this.x=x;}}
enum TeleportWhereType{TOWN,FORTRESS,SIEGEFLAG}
class MapRegionData{static TeleportWhereType asked;static MapRegionData getInstance(){return new MapRegionData();}Location getTeleToLocation(Player p,TeleportWhereType w){asked=w;return new Location(w.ordinal(),0,0);}}
enum ZoneId{HQ}
class Skill{int getItemConsumeId(){return 2131;}int getItemConsumeCount(){return 300;}}
class Item{long count;Item(long c){count=c;}long getCount(){return count;}}
class Inventory{Item gems;Item getItemByItemId(int id){assert id==2131;return gems;}}
class Party{final List<Player> members=new ArrayList<>();List<Player> getMembers(){return members;}}
class Clan{}class Npc{}
class Player{Clan clan;boolean dead=true,offered,raiser,pending,hq,leader,sits,moves,combat,disabled;double far;Party party;Skill skill;final Inventory bag=new Inventory();Location at;int answered;
 Clan getClan(){return clan;}String getName(){return "P";}boolean isReviveRequested(){return offered;}void reviveAnswer(int a){answered=a;dead=false;}boolean isDead(){return dead;}Party getParty(){return party;}double calculateDistance2D(Object o){return o instanceof Player?((Player)o).far:far;}double getRunSpeed(){return 200;}void setIsPendingRevive(boolean b){pending=b;}void teleToLocation(Location l,boolean r){at=l;}
 boolean isInsideZone(ZoneId z){return hq;}boolean isClanLeader(){return leader;}Skill getKnownSkill(int id){assert id==247;return skill;}boolean isSkillDisabled(Skill s){return disabled;}Inventory getInventory(){return bag;}void stopMove(Object o){}void setTarget(Object o){}int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}
 boolean isSitting(){return sits;}void standUp(){sits=false;}void sitDown(){sits=true;}boolean isMoving(){return moves;}void setRunning(){}boolean isInCombat(){return combat;}}
class PhantomRelations{static long cast;static int cleared,thanked;static PhantomRelations getInstance(){return new PhantomRelations();}long reviveCastUntil(Player p){return cast;}void revived(Player p){thanked++;}void clearRevive(Player p){cleared++;}}
class PhantomSupport{static boolean raises(Player p){return p.raiser;}}
class PhantomCompat{static int casts;static boolean ok=true;static boolean useMagic(Player p,Skill s,boolean a,boolean b){casts++;return ok;}}
class PhantomGates{static Npc npc=new Npc();static Npc nearest(Player p){return npc;}static Location stand(Player p,Npc n){return new Location(1,0,0);}}class PhantomHunterManager{static void runTo(Player p,Location l){p.moves=true;}}
class SiegeClan{int flags;int getNumFlags(){return flags;}}
class FortSiege{final SiegeClan side=new SiegeClan();boolean zone=true;SiegeClan getAttackerClan(Clan c){return c==null?null:side;}boolean checkIfInZone(Player p){return zone;}}
class Residence{boolean in;boolean isInsideZone(Player p){return in;}}class Fort{final Residence home=new Residence();Residence getResidenceZone(){return home;}}
class FortSiegeManager{static FortSiegeManager getInstance(){return new FortSiegeManager();}int getFlagMaxCount(){return 1;}}
class PhantomFort{}
public class Check{static final Logger LOGGER=Logger.getLogger("t");static final int CAMP=247,RAISER=1500;static class Fighter{long deadSince=1000;}static class Soldier{final Fighter fighter=new Fighter();Object leg="";boolean paid=true,out=true;long backAt;}static class Battle{final FortSiege place=new FortSiege();final Fort fort=new Fort();final Map<PhantomFortModel.Rise,Integer> rises=new HashMap<>();double approach=20000;String name="F";}
 static int fails;static void failed(Battle b,Player p,Soldier s,String w,String y,long n){fails++;}
//CODE
 static final Clan ours=new Clan();Battle b=new Battle();Player p=new Player();Soldier s=new Soldier();Check(){LOGGER.setLevel(Level.OFF);p.clan=ours;MapRegionData.asked=null;PhantomRelations.cast=0;}
 public static void main(String[] a){
  // Свой лекарь первым: рядом с ним лежат до сорока секунд, а предложил — встал тут же и на месте.
  Check t=new Check();final Player healer=new Player();healer.dead=false;healer.raiser=true;t.p.party=new Party();t.p.party.members.addAll(List.of(t.p,healer));t.p.raiser=true;t.rise(t.b,t.p,t.s,true,40999);assert t.p.at==null&&t.b.rises.isEmpty();
  t.p.offered=true;t.rise(t.b,t.p,t.s,true,41000);assert t.p.answered==1&&t.p.at==null&&t.b.rises.equals(Map.of(PhantomFortModel.Rise.HEALER,1))&&PhantomRelations.thanked==1&&t.s.fighter.deadSince==0&&t.s.paid&&t.s.out;
  // Лекарь мёртв или далеко — не ждут его. Сам себя тоже никто не поднимет.
  for(int how=0;how<2;how++){t=new Check();t.p.party=new Party();t.p.party.members.addAll(List.of(t.p,healer));t.p.raiser=true;healer.dead=how==0;healer.far=how==0?0:1501;t.rise(t.b,t.p,t.s,true,6000);assert MapRegionData.asked==TeleportWhereType.TOWN:how;}healer.dead=false;healer.far=0;
  // Уже кастуют — ждут, хоть час.
  t=new Check();PhantomRelations.cast=9999999;t.rise(t.b,t.p,t.s,true,999999);assert t.p.at==null;
  // Лагерь — штатной точкой, дорога не нужна. Погиб за полем боя — город и при лагере.
  t=new Check();t.b.place.side.flags=1;t.rise(t.b,t.p,t.s,true,6000);assert MapRegionData.asked==TeleportWhereType.SIEGEFLAG&&t.p.pending&&t.p.at!=null&&t.s.paid&&!t.s.out&&t.s.backAt==0&&t.b.rises.containsKey(PhantomFortModel.Rise.CAMP);
  t=new Check();t.b.place.side.flags=1;t.b.place.zone=false;t.rise(t.b,t.p,t.s,true,6000);assert MapRegionData.asked==TeleportWhereType.TOWN;
  // Город: билет снова за свои и дорога не мгновенная.
  t=new Check();t.rise(t.b,t.p,t.s,true,6000);assert MapRegionData.asked==TeleportWhereType.TOWN&&!t.s.paid&&t.s.backAt==6000+PhantomFortModel.wayBack(20000,200)&&t.s.backAt>100000&&t.p.pending;
  // Защитник — точкой форта, без билета.
  t=new Check();t.rise(t.b,t.p,t.s,false,6000);assert MapRegionData.asked==TeleportWhereType.FORTRESS&&t.s.paid&&t.s.backAt==0;
  // Пока дорога не вышла: бежит к гейткиперу, потом сидит там.
  final Player w=new Player();w.far=500;w.sits=true;walkOut(w);assert !w.sits&&!w.moves;walkOut(w);assert w.moves;w.moves=false;w.far=100;walkOut(w);assert w.sits;PhantomGates.npc=null;w.sits=false;w.far=500;walkOut(w);assert w.sits:"гейткипера нет — отдыхает на месте";
  // Лагерь ставит глава, на поле боя, но не в самом форте; один и за свои самоцветы.
  t=new Check();t.p.leader=t.p.hq=true;t.p.skill=new Skill();t.p.bag.gems=new Item(300);assert camp(t.b,t.p,t.s,false,0)&&PhantomCompat.casts==1;
  // Войско ждёт лагеря, только если глава его ещё может поставить: где он сейчас стоит — неважно.
  t.p.hq=false;assert canCamp(t.b,t.p);t.b.place.side.flags=1;assert !canCamp(t.b,t.p);t.b.place.side.flags=0;t.p.disabled=true;assert !canCamp(t.b,t.p);t.p.disabled=false;t.p.bag.gems=new Item(299);assert !canCamp(t.b,t.p);t.p.bag.gems=null;assert !canCamp(t.b,t.p);t.p.skill=null;assert !canCamp(t.b,t.p);t.p.skill=new Skill();t.p.bag.gems=new Item(300);t.p.hq=true;
  t.b.fort.home.in=true;assert !camp(t.b,t.p,t.s,false,0);t.b.fort.home.in=false;t.p.hq=false;assert !camp(t.b,t.p,t.s,false,0);t.p.hq=true;t.b.place.zone=false;assert !camp(t.b,t.p,t.s,false,0);t.b.place.zone=true;t.b.place.side.flags=1;assert !camp(t.b,t.p,t.s,false,0);t.b.place.side.flags=0;
  t.p.leader=false;assert !camp(t.b,t.p,t.s,false,0);t.p.leader=true;t.p.disabled=true;assert !camp(t.b,t.p,t.s,false,0);t.p.disabled=false;t.p.bag.gems=null;assert !camp(t.b,t.p,t.s,false,0);t.p.bag.gems=new Item(300);assert !camp(t.b,t.p,t.s,true,0);t.p.skill=null;assert !camp(t.b,t.p,t.s,false,0):"клан 4-го уровня";
  assert PhantomCompat.casts==1&&fails==0;t.p.skill=new Skill();PhantomCompat.ok=false;assert !camp(t.b,t.p,t.s,false,0)&&fails==1:"не вышло — дерётся дальше";}}
"""

MARCH = r"""
class Location{final int x,y,z;Location(int x,int y,int z){this.x=x;this.y=y;this.z=z;}}
class PhantomSiege{static class Fighter{long movedAt;}}
class Ai{Player p;void setIntentionActive(){p.goal=null;}void setIntentionMoveTo(Location l){p.goal=l;}}
class Clan{}
class Player{int x,y;Location goal;int jumps;final Ai ai=new Ai();Player(){ai.p=this;}int getX(){return x;}int getY(){return y;}int getZ(){return 0;}boolean isMoving(){return goal!=null;}void setRunning(){}int getPhysicalAttackRange(){return 40;}Ai getAI(){return ai;}Clan getClan(){return null;}void teleToLocation(Location l,boolean r){x=l.x;y=l.y;jumps++;goal=null;}
 /** Секунда бега: 160. */
 void go(){if(goal==null)return;double d=Math.hypot(goal.x-x,goal.y-y);if(d<=160){x=goal.x;y=goal.y;goal=null;}else{x+=(int)((goal.x-x)*160/d);y+=(int)((goal.y-y)*160/d);}}}
class Door{int y=24;boolean dead,show;int getId(){return 7;}int getX(){return 1600;}int getY(){return y;}boolean isDead(){return dead;}boolean isOpen(){return false;}boolean isShowHp(){return show;}boolean isAutoAttackable(Player p){return true;}}
class PhantomHunterOutfit{static boolean mage,dry;static boolean isCaster(Player p){return mage;}static boolean outOfMana(Player p){return dry;}}
class PhantomCompanionManager{static Door hit;static int from;static void fight(Player p,Door d){hit=d;from=p.x;}static boolean inReach(Player p,Door d,int range){return Math.hypot(p.x-d.getX(),p.y-d.getY())<=range+28;}}
/** Прямая не проходит сквозь закрытую дверь, как у Mobius. */
class GeoEngine{static PhantomFortPath.Shut shut;static Door door;static boolean stone;static int sight=9999;static GeoEngine getInstance(){return new GeoEngine();}boolean canMoveToTarget(int x,int y,int z,int tx,int ty,int tz,int i){return !stone&&Math.hypot(tx-x,ty-y)<=sight&&(door.dead||!shut.between(x,y,tx,ty,z));}}
public class Check{static final long STUCK=15000;static final int WHOLE=20000,LEG=800,GATE_RANGE=250;static final PhantomFortPath.Ground GROUND=new PhantomFortPath.Ground(){public int floor(int x,int y,int z){return 0;}public boolean step(int x,int y,int z,int tx,int ty){return ty>=0&&ty<=2;}};
 static class Soldier{final PhantomSiege.Fighter fighter=new PhantomSiege.Fighter();boolean away;int x,y;PhantomFortPath.Spot leg,side;Door gate;String why;long marchedAt;}static List<PhantomFortPath.Shut> shut(Battle b){return door.dead?List.of():List.of(shut);}record Roads(Map<Door,PhantomFortPath.Shut> doors){}static class Siege{boolean attacks=true;boolean checkIsAttacker(Clan c){return attacks;}}static class Battle{Roads roads;final Siege siege=new Siege();}static Location home(Battle b,boolean a){return new Location(8,24,0);}
//CODE
 static Door door;static PhantomFortPath.Shut shut;static PhantomFortPath road;Player p=new Player();Soldier s=new Soldier();Battle b=new Battle();long now=1000000;
 /** Коридор в три клетки шириной, поперёк на 1600 — дверь, цель на 2400. */
 Check(boolean show){PhantomCompanionManager.hit=null;PhantomHunterOutfit.mage=PhantomHunterOutfit.dry=false;GeoEngine.stone=false;door=GeoEngine.door=new Door();door.show=show;shut=GeoEngine.shut=new PhantomFortPath.Shut(new int[]{1596,1604,1604,1596},new int[]{-20,-20,68,68},-50,50,600);b.roads=new Roads(Map.of(door,shut));road=new PhantomFortPath(GROUND,List.of(shut),List.of(new PhantomFortPath.Spot(2408,24,0)),1200,24,4000,(x,y,z)->x<0);p.x=8;p.y=24;}
 void tick(){march(b,p,s,road,0,now);for(int i=0;i<2;i++)p.go();now+=2000;}
 public static void main(String[] a){
  Check sortie=new Check(false);sortie.s.away=true;sortie.b.siege.attacks=false;
  for(int i=0;i<30&&sortie.s.away;i++)sortie.tick();
  assert !sortie.s.away && sortie.p.x<1600 && PhantomCompanionManager.hit==null;
  // Ворота: дошёл, ломает, выломал — идёт дальше и доходит до самой цели, без единого прыжка.
  Check t=new Check(true);for(int i=0;i<30&&PhantomCompanionManager.hit==null;i++)t.tick();assert PhantomCompanionManager.hit==door&&t.p.x>=1350&&t.p.x<1600:t.p.x;for(int i=0;i<30;i++)t.tick();assert t.p.x<1600&&t.p.jumps==0:"бьёт ворота, а не застрял";door.dead=true;for(int i=0;i<20;i++)t.tick();assert t.p.x==2408&&t.p.y==24&&t.p.jumps==0:t.p.x+","+t.p.y;
  // Второй штурм, Hive: «атака» не ведёт воина к створке, поэтому бьёт он, только подойдя вплотную, а маг — издалека. Кончилась мана — идёт к створке и он.
  t=new Check(true);for(int i=0;i<30&&PhantomCompanionManager.hit==null;i++)t.tick();assert 1600-PhantomCompanionManager.from<=68:PhantomCompanionManager.from;t=new Check(true);t.p.x=1400;t.march(t.b,t.p,t.s,road,0,t.now);assert PhantomCompanionManager.hit==null&&t.p.goal!=null:"воин идёт к створке";t=new Check(true);PhantomHunterOutfit.mage=true;t.p.x=1400;t.march(t.b,t.p,t.s,road,0,t.now);assert PhantomCompanionManager.hit==door&&t.p.goal==null:"маг бьёт с места";t=new Check(true);PhantomHunterOutfit.mage=PhantomHunterOutfit.dry=true;t.p.x=1400;t.march(t.b,t.p,t.s,road,0,t.now);assert PhantomCompanionManager.hit==null&&t.p.goal!=null:"без маны и маг идёт к створке";t=new Check(true);PhantomHunterOutfit.mage=PhantomHunterOutfit.dry=true;for(int i=0;i<30&&PhantomCompanionManager.hit==null;i++)t.tick();assert 1600-PhantomCompanionManager.from<=68;
  // Середина створки в столбе ворот: встаёт у ближнего края проёма и бьёт оттуда, а не идёт в стену.
  t=new Check(true);door.y=130;for(int i=0;i<30&&PhantomCompanionManager.hit==null;i++)t.tick();assert PhantomCompanionManager.hit==door&&t.p.x>=1560&&t.p.x<1600&&t.p.y==40&&t.p.jumps==0:t.p.x+" "+t.p.y;
  // Место у двери: по эту сторону, не сквозь неё и не сквозь стену, и недалеко.
  assert PhantomFortPath.beside(GROUND,List.of(shut),1560,24,0,1600,130).equals(new PhantomFortPath.Spot(1592,40,0));assert PhantomFortPath.beside(GROUND,List.of(shut),1640,24,0,1500,24).x()>1604;assert PhantomFortPath.beside(GROUND,List.of(shut),1000,24,0,1600,24).x()==1128;
  // Ворота на дороге: до двери одни, за дверью и у выломанной — ни одних.
  t=new Check(true);assert gates(t.b,road,t.p)==1&&gates(t.b,null,t.p)==0;t.p.x=1700;assert gates(t.b,road,t.p)==0;t.p.x=8;door.dead=true;assert gates(t.b,road,t.p)==0;
  // Поворот: по прямой видно лишь на пять клеток — на них и бежит, а не на две; видно на одну — на одну.
  for(int cells:new int[]{40,20,5,3,1}){t=new Check(true);GeoEngine.sight=16*cells;t.march(t.b,t.p,t.s,road,0,t.now);final int got=(t.p.goal.x-8)/16;assert got<=cells&&got>=Math.min(cells,cells>6?cells-6:cells):cells+" "+got;}GeoEngine.sight=9999;
  // Застрял у самых ворот — переставляется к створке, но не за неё.
  t=new Check(true);t.p.x=1400;GeoEngine.stone=true;for(int i=0;i<30&&PhantomCompanionManager.hit==null;i++){t.march(t.b,t.p,t.s,road,0,t.now);t.p.goal=null;t.now+=2000;}assert PhantomCompanionManager.hit==door&&t.p.jumps>0&&t.p.x<1600;
  // Ломал ворота минуту с одного места: они упали — это не повод прыгать.
  t=new Check(true);t.p.x=t.s.x=1500;t.s.y=24;for(int i=0;i<30;i++)t.tick();door.dead=true;t.tick();assert t.p.jumps==0&&t.p.x>1500;
  // Дверь штаба не ломают и сквозь неё не попадают: ждут под ней.
  t=new Check(false);for(int i=0;i<60;i++)t.tick();assert PhantomCompanionManager.hit==null&&t.p.x<1600&&t.p.jumps==0:t.p.x+" "+t.p.jumps;
  // Не сдвинуться с места — переставляется на дорогу, но не за дверь.
  t=new Check(true);t.p.x=1100;GeoEngine.stone=true;t.p.go();for(int i=0;i<40;i++){t.march(t.b,t.p,t.s,road,0,t.now);t.p.goal=null;t.now+=2000;}assert t.p.jumps>0&&t.p.x>1100&&t.p.x<1600:t.p.x;
  // На краю своей клетки — ещё не у цели; а кому хватает подойти, тот стоит.
  t=new Check(true);t.p.x=2400;t.p.y=31;t.tick();t.tick();assert t.p.x==2408&&t.p.y==24;t=new Check(true);t.p.x=2290;t.march(t.b,t.p,t.s,road,250,t.now);assert t.p.goal==null;
  // Дрался минуту на месте — это не «застрял».
  t=new Check(true);t.tick();t.now+=60000;final int at=t.p.x;t.march(t.b,t.p,t.s,road,0,t.now);assert t.p.jumps==0&&t.p.x==at;
  // Унесло туда, откуда дороги нет: не сразу, но к своим.
  t=new Check(true);t.p.y=4000;for(int i=0;i<12;i++)t.tick();assert t.p.jumps==1&&t.p.y==24;}}
"""


if __name__ == "__main__":
    unittest.main()
