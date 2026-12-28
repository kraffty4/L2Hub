# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Стая у входа и штраф смерти (docs/PHANTOMS.md, 4.216 и 4.217)."""
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

from l2hub import paths

from tests.guest_stub import with_guests

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms" / "core" / "java" / "org" / "l2jmobius" / "gameserver" / "managers" / "phantom"
CHRONICLES = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def java():
    home = os.environ.get("JAVA_HOME")
    found = [Path(home) / "bin" / "java.exe"] if home else sorted(paths.RUNTIME.glob("jdk-*/bin/java.exe"))
    return str(found[-1]) if found else "java"


def run(source):
    with tempfile.TemporaryDirectory() as folder:
        file = Path(folder) / "Check.java"
        file.write_text(with_guests(source), encoding="utf-8")
        return subprocess.run([java(), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)], capture_output=True, text=True, encoding="utf-8")


def method(text, head):
    """Метод целиком: от заголовка до закрывающей скобки на его отступе."""
    start = text.index(head)
    line = text.rindex("\n", 0, start) + 1
    indent = re.match(r"\s*", text[line:]).group()
    return text[line:text.index("\n" + indent + "}", start) + len(indent) + 2]


def constants(text, *names):
    """Пороги берутся из самого класса: сменятся там — проверка это увидит."""
    return "".join(re.search(rf"static final int {name} = \d+;", text).group() for name in names)


class PackSpots(unittest.TestCase):
    def test_counts_only_those_who_reach(self):
        text = (CORE / "PhantomPacks.java").read_text(encoding="utf-8")
        body = constants(text, "HEIGHT", "CELL") + "\n".join(method(text, head) for head in ("static Map<Long, List<Mob>> grid(", "static int count(", "private static long cell("))
        result = run("""import java.util.*;
class Check{record Mob(int x,int y,int z,int range){}
""" + body + """
static void check(boolean ok,String what){if(!ok){System.out.println(what);System.exit(1);}}
public static void main(String[] a){
 var mobs=new ArrayList<Mob>();
 for(int i=0;i<6;i++)mobs.add(new Mob(-100-i*50,1990,0,1000));   // рядом, но в соседней клетке
 mobs.add(new Mob(0,0,0,300));      // не достаёт
 mobs.add(new Mob(0,1500,900,1000)); // этажом выше
 var grid=grid(mobs);
 check(count(grid,50,2100,0)==6,"достают шестеро: "+count(grid,50,2100,0));
 check(count(grid,50,2100,900)==1,"на верхнем этаже один");
 check(count(grid,50000,50000,0)==0,"вдали никого");}}
""")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_who_avoids_a_pack(self):
        """Правило целиком: ключ, пати, порог, половина охотников."""
        text = (CORE / "PhantomPacks.java").read_text(encoding="utf-8")
        body = constants(text, "SOLO", "HEIGHT") + re.search(r"static final double PACK_WEIGHT = [\d.]+;", text).group() + "\n".join(method(text, head) for head in ("static boolean avoid(", "static boolean deadly(Player", "private static boolean beyond(", "private static boolean heavyRoom(", "private static boolean raidRoom(", "static boolean deadly(HuntSpot", "static double risk(Player", "private static double risk(HuntSpot", "static double pack(", "static boolean inHalf(", "static Predicate<HuntSpot> closed("))
        result = run("""import java.util.*;import java.util.function.*;
class Point{int getZ(){return -1000;}}
class HuntSpot{boolean interior;Point entry=new Point();int radius=450;}class Mate{}
record Monster(int d,int z){int getZ(){return z;}double calculateDistance2D(Point p){return d;}}
class PhantomPackPower{static final double HEAVY=3;}
class PhantomSpotWeights{static HuntSpot heavy;record Weight(double total){}static Weight of(HuntSpot s){return new Weight(s==heavy?79:1);}}
class PhantomPartyRoster{static int asked;static List<Mate> near(Player p,long now){asked++;return List.of(new Mate());}}
class PhantomHuntersConfig{static boolean HUNTER_PACK_SPOTS=true,HUNTER_SPOT_LOAD;}
class PhantomLandings{static HuntSpot bad;static HuntSpot packs;static boolean deadly(HuntSpot s,boolean pack,long now){return s==(pack?packs:bad);}}
class Player{final String name;boolean party;Player(String n){name=n;}String getName(){return name;}boolean isInParty(){return party;}}
class Verdict{final boolean fits;Verdict(boolean f){fits=f;}boolean fits(){return fits;}}
class Check{static Map<HuntSpot,Double> _packs=new HashMap<>();static Set<HuntSpot> _raidRooms=new HashSet<>();static boolean _half,_strong;static Verdict judge(Player p,HuntSpot s){return new Verdict(_strong);}static Verdict judge(List<Mate> m,HuntSpot s){return new Verdict(_strong);}
/** Дорога из города решает так же, а о пати спрашивает один раз и сразу: поиск идёт в другом потоке. */
static boolean same(Player p,HuntSpot... spots){int was=PhantomPartyRoster.asked;var far=closed(p);boolean party=p.party;p.party=false;boolean ok=PhantomPartyRoster.asked-was<=1;for(var s:spots){boolean a=far.test(s);p.party=party;ok&=a==avoid(p,s);p.party=false;}p.party=party;return ok;}
""" + body + """
static void check(boolean ok,String what){if(!ok){System.out.println(what);System.exit(1);}}
public static void main(String[] a){
 HuntSpot one=new HuntSpot(),pair=new HuntSpot(),unknown=new HuntSpot();_packs.put(one,1.5);_packs.put(pair,2.0);
 Player hunter=new Player("aa"),other=new Player("ab");
 check(avoid(hunter,pair)&&!avoid(hunter,one)&&!avoid(hunter,unknown)&&same(hunter,one,pair,unknown),"от двух мобов");
 PhantomLandings.bad=one;check(avoid(hunter,one)&&risk(hunter,one)>risk(hunter,pair)&&risk(hunter,unknown)==0,"мобов мало, но прилетевшие гибнут");PhantomLandings.bad=null;
 hunter.party=true;check(avoid(hunter,pair),"слабая пати тоже обходит");_strong=true;check(!avoid(hunter,pair)&&risk(hunter,pair)==0&&same(hunter,one,pair),"сильная ходит");PhantomLandings.packs=pair;check(avoid(hunter,pair)&&same(hunter,one,pair),"но не туда, где пачки ложатся");PhantomLandings.packs=null;check(deadly(pair),"сама опасность от пати не зависит");hunter.party=false;check(avoid(hunter,pair),"сила — только в пати");_strong=false;
 PhantomSpotWeights.heavy=one;hunter.party=true;check(avoid(hunter,one)&&risk(hunter,one)>=79&&risk(hunter,one)>risk(hunter,pair),"злых у входа нет, но мобы пачке не по силам");_strong=true;check(!avoid(hunter,one)&&risk(hunter,one)==0,"по силам — ходит");hunter.party=false;_strong=false;check(!avoid(hunter,one),"на поверхности по-прежнему можно");
 one.interior=true;check(avoid(hunter,one)&&same(hunter,one)&&risk(hunter,one)>=79,"тяжёлый зал, даже без стаи");
 hunter.party=true;check(avoid(hunter,one)&&same(hunter,one),"тесный зал не для слабой группы");
 _strong=true;check(!avoid(hunter,one)&&same(hunter,one)&&risk(hunter,one)==0,"сильной группе по силам");
 check(!raidRoom(pair,List.of(new Monster(0,-1000)))&&!raidRoom(one,List.of(new Monster(10,-300),new Monster(451,-1000))),"поле, другой ярус, за границей");
 check(raidRoom(one,List.of(new Monster(450,-1008))),"босс в зале");_raidRooms.add(one);
 check(avoid(hunter,one)&&same(hunter,one)&&Double.isInfinite(risk(hunter,one)),"обычная пачка не летит к рейду");_raidRooms.clear();
 check(!avoid(hunter,one),"босса уже нет");
 hunter.party=false;_strong=false;PhantomSpotWeights.heavy=null;check(!avoid(hunter,one)&&same(hunter,one),"лёгкий зал не закрыт");
 _half=true;check(inHalf("aa")!=inHalf("ab"),"имена в разных половинах");check(avoid(hunter,pair)!=avoid(other,pair),"правило только у половины");
 _half=false;PhantomHuntersConfig.HUNTER_PACK_SPOTS=false;check(!avoid(hunter,pair)&&deadly(pair)&&same(hunter,one,pair),"ключ выключен");PhantomHuntersConfig.HUNTER_SPOT_LOAD=true;check(avoid(hunter,pair),"раскладка без защиты не ходит");}}
""")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_place_where_they_die_on_landing(self):
        """Счёт исходов: закрывается по смертям в первую минуту, выцветает и открывается."""
        text = (CORE / "PhantomLandings.java").read_text(encoding="utf-8")
        body = text[text.index("final class PhantomLandings"):]
        result = run("""import java.util.*;import java.util.concurrent.*;import java.util.logging.*;
class HuntSpot{String name="место";int min=75,max=76;}
class PhantomHuntersConfig{static boolean HUNTER_PACK_SPOTS,HUNTER_SPOT_LOAD;}
""" + body + """
class Check{static void check(boolean ok,String what){if(!ok){System.out.println(what);System.exit(1);}}
public static void main(String[] a){
 Logger.getLogger("PhantomLandings").setLevel(Level.OFF);
 long now=1000000,minute=60000;HuntSpot bad=new HuntSpot(),busy=new HuntSpot();
 for(int i=0;i<2;i++){PhantomLandings.landed(bad,false,now);PhantomLandings.died(bad,false,now+30000);}
 check(!PhantomLandings.deadly(bad,false,now),"двух смертей мало");
 PhantomLandings.landed(bad,false,now);PhantomLandings.died(bad,false,now+30000);
 check(PhantomLandings.deadly(bad,false,now+30000)&&PhantomLandings.closed(now+30000)==1,"три из трёх — закрыто");
 check(PhantomLandings.deadly(bad,false,now+25*minute)&&!PhantomLandings.deadly(bad,false,now+40*minute),"через полчаса открыто снова");
 PhantomLandings.landed(bad,false,now+40*minute);PhantomLandings.died(bad,false,now+41*minute);
 check(PhantomLandings.deadly(bad,false,now+41*minute),"и закрыто после первой же смерти");
 for(int i=0;i<20;i++)PhantomLandings.landed(busy,false,now);for(int i=0;i<5;i++)PhantomLandings.died(busy,false,now);
 check(!PhantomLandings.deadly(busy,false,now),"пятеро из двадцати — обычная охота");
 check(!PhantomLandings.deadly(new HuntSpot(),false,now),"о новом месте ничего не известно");check(!PhantomLandings.deadly(bad,true,now),"одиночки за пачку не отвечают");
 for(int i=0;i<2;i++){PhantomLandings.landed(busy,true,now);PhantomLandings.died(busy,true,now);}check(PhantomLandings.deadly(busy,true,now)&&!PhantomLandings.deadly(busy,false,now),"две легшие пачки закрывают место пачкам");}}
""")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        # Прилетают двумя дорогами: гейткипером и телепортом с непроходимого места.
        self.assertEqual(manager.count("player.teleToLocation(spot.entry, true);"), 1)
        for head in ("private static void fly(", "private static void leap("):
            self.assertIn("land(hunter, player, spot, ", method(manager, head), head)
        died = method(manager, "private void died(")
        self.assertLess(died.index("if (!slain"), died.index("PhantomLandings.died("))
        # Смерть — тому месту, куда прилетел один, и одна на прилёт. Пати погибшего лидера к этой строке уже распущена, спрашивать о ней поздно.
        counted = died[died.index("if ((hunter.landedSpot == hunter.spot)"):died.index("LOGGER.info(")]
        self.assertLess(counted.index("PhantomLandings.died("), counted.index("hunter.landedSpot = null;"))
        self.assertNotIn("isInParty", counted)
        # PACKHALF: половина без правила в счёт не идёт.
        packs = (CORE / "PhantomPacks.java").read_text(encoding="utf-8")
        self.assertIn("return !_half || inHalf(player.getName());", method(packs, "static boolean counted("))

    def test_every_choice_of_a_spot_asks(self):
        """Правило стоит внутри PhantomHardSpots.avoid, а его зовут все места выбора; у одиночки без вариантов есть запасной спот."""
        hard = (CORE / "PhantomHardSpots.java").read_text(encoding="utf-8")
        self.assertIn("return PhantomPacks.avoid(player, spot) || (", hard)
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        for head in ("private HuntSpot pickSpot(Player player, HuntSpot avoid, String region", "private static HuntSpot nearestSpot(", "private HuntSpot nearestFreeSpot(", "private void backToHunt(", "private HuntSpot leastLoaded("):
            self.assertIn("PhantomHardSpots.avoid(", method(manager, head), head)
        self.assertIn("quietest(player, avoid)", method(manager, "private HuntSpot pickSpot(Player player, HuntSpot avoid)\n"))

    def test_death_by_a_player_is_not_the_spot(self):
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        died = method(manager, "private void died(")
        self.assertIn("if (!slain && (hunter.spot != null)", died)
        self.assertLess(died.index("if (!slain"), died.index("PhantomTrouble.died("))
        self.assertIn("hunter.slainAt = System.currentTimeMillis();", method(manager, "private void onKilled("))


class SpotLoad(unittest.TestCase):
    def test_goes_where_more_monsters_are_left(self):
        text = (CORE / "PhantomSpotLoad.java").read_text(encoding="utf-8")
        body = text[text.index("final class PhantomSpotLoad"):]
        result = run("import java.util.*;import java.util.function.*;" + body + """
class Check{static void check(boolean ok,String what){if(!ok){System.out.println(what);System.exit(1);}}
public static void main(String[] a){
 Map<String,Double> share=Map.of("толпа",0.4,"тесно",1.9,"ладно",2.5,"свободно",6.0,"просторно",9.0);
 List<String> all=List.of("толпа","тесно","ладно","свободно","просторно");
 check(PhantomSpotLoad.choose(all,share::get,n->{check(n==3,"из трёх: "+n);return 2;}).equals("ладно"),"третье по простору");
 check(PhantomSpotLoad.choose(List.of("толпа","тесно","ладно"),share::get,n->{check(n==1,"хватает в одном: "+n);return 0;}).equals("ладно"),"тесные не берёт");
 check(PhantomSpotLoad.choose(List.of("толпа","тесно"),share::get,n->0).equals("тесно"),"не хватает нигде — где просторнее");
 check(PhantomSpotLoad.choose(List.<String>of(),share::get,n->0)==null,"не из чего");
 // Тысяча охотников на двадцать полей: никто не собирает толпу.
 int[] mobs=new int[20];for(int i=0;i<20;i++)mobs[i]=20+i*10;int[] came=new int[20];var rnd=new Random(1);
 List<Integer> spots=new ArrayList<>();for(int i=0;i<20;i++)spots.add(i);
 for(int i=0;i<1000;i++)came[PhantomSpotLoad.choose(spots,s->mobs[s]/(came[s]+1.0),rnd::nextInt)]++;
 double least=1e9,most=0;for(int i=0;i<20;i++){least=Math.min(least,(double)mobs[i]/came[i]);most=Math.max(most,(double)mobs[i]/came[i]);}
 check(most/least<1.6,"мобов на охотника поровну: "+least+".."+most);}}
""")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_key_changes_three_places(self):
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        for head in ("private HuntSpot pickSpot(Player player, HuntSpot avoid)\n", "private HuntSpot nearestFreeSpot(", "private void backToHuntNearby("):
            self.assertIn("HUNTER_SPOT_LOAD", method(manager, head), head)
        # Пати с живым: место рядом ногами, как решил автор.
        self.assertIn("HUNTER_SPOT_LOAD && !stays", method(manager, "private void backToHuntNearby("))
        # Живой уходит раньше, чем напарника отпускают: признак копится, а заново ставится при вступлении.
        self.assertIn("hunter.withHuman |= PhantomHunterLoot.hasHumanParty(player);", method(manager, "private void think("))
        self.assertIn("hunter.withHuman = PhantomHunterLoot.hasHumanParty(player);", method(manager, "public void joinedParty("))
        self.assertIn("backToHuntNearby(hunter, player, hunter.withHuman);", manager)
        self.assertIn("backToHuntNearby(hunter, player, true);", method(manager, "private void recruit("))
        # Раскладка не ведёт в стаю и с выключенным HunterPackSpots; запасной спот спрашивает о той же силе пачки.
        self.assertIn("!PhantomPacks.deadly(player, spot)", method(manager, "private HuntSpot leastLoaded("))
        self.assertIn("PhantomPacks.risk(player, spot) < PhantomPacks.risk(player, best)", method(manager, "private HuntSpot quietest("))
        # Место для пачки помнят обеими дорогами, а поредевшая уходит с него, как только её не бьют; вылазку клана не разворачивают.
        for head in ("private static void moveToSpot(", "private static void walkTo("):
            self.assertIn("rememberPack(hunter, player, spot);", method(manager, head), head)
        self.assertIn("PhantomPacks.needsPack(spot) && !PhantomPacks.avoid(player, spot) ? spot : null", method(manager, "private static void rememberPack("))
        stranded = method(manager, "private static boolean stranded(")
        self.assertNotIn("isInCombat", stranded)
        self.assertIn("player.isInParty() ? PhantomPacks.avoid(player, hunter.spot) : PhantomPacks.needsPack(hunter.spot)", stranded)
        self.assertIn("partyAttacked(player)", stranded)
        self.assertIn("hunter.packSpot = null;", method(manager, "void sendTo("))
        packs = (CORE / "PhantomPacks.java").read_text(encoding="utf-8")
        self.assertIn("HUNTER_PACK_SPOTS || PhantomHuntersConfig.HUNTER_SPOT_LOAD", method(packs, "static void control("))


class DeathPenalty(unittest.TestCase):
    def test_price_and_purse(self):
        text = (CORE / "PhantomDeathPenalty.java").read_text(encoding="utf-8")
        costs = re.search(r"private static final int\[\] COSTS =\s*(\{[^}]*\})", text).group(1)
        body = "\n".join(method(text, head) for head in ("static int price(", "static int affordable("))
        result = run("class Check{static final int[] COSTS=" + costs + ";" + body + """
static void check(boolean ok,String what){if(!ok){System.out.println(what);System.exit(1);}}
public static void main(String[] a){
 check(price(0)==3600&&price(3)==50400&&price(5)==144000&&price(7)==144000,"цены судьи");
 check(affordable(4,3600,1000000)==4,"хватает на всё");
 check(affordable(15,144000,1000000)==3,"на сколько хватает: "+affordable(15,144000,1000000));
 check(affordable(2,144000,200000)==0,"последнее не отдаёт");}}
""")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_lift(self):
        """Старое прощается один раз и только тем, у кого было; дальше — за адену, сколько по карману."""
        text = (CORE / "PhantomDeathPenalty.java").read_text(encoding="utf-8")
        body = text[text.index("final class PhantomDeathPenalty"):]
        result = run("""import java.util.*;
enum ItemProcessType{FEE}
class Vars{final Map<String,Boolean> all=new HashMap<>();boolean getBoolean(String k,boolean d){return all.getOrDefault(k,d);}void set(String k,boolean v){all.put(k,v);}}
class Player{int penalty,grade;long adena;final Vars vars=new Vars();Vars getVariables(){return vars;}long getAdena(){return adena;}}
class PhantomCompat{static int deathPenalty(Player p){return p.penalty;}static void reduceDeathPenalty(Player p){p.penalty--;}static int expertiseLevel(Player p){return p.grade;}
static boolean reduceAdena(Player p,ItemProcessType t,long n,Player r,boolean m){if(p.adena<n)return false;p.adena-=n;return true;}}
""" + body + """
class Check{static void check(boolean ok,String what){if(!ok){System.out.println(what);System.exit(1);}}
public static void main(String[] a){
 Player old=new Player();old.penalty=15;old.grade=5;old.adena=1000;
 check(PhantomDeathPenalty.lift(old)!=null&&old.penalty==0&&old.adena==1000,"накопленное даром");
 old.penalty=3;check(PhantomDeathPenalty.lift(old)==null&&old.penalty==3,"второй раз даром нельзя");
 old.adena=700000;check(PhantomDeathPenalty.lift(old)!=null&&old.penalty==1&&old.adena==412000,"по карману два: "+old.penalty+" "+old.adena);
 Player fresh=new Player();fresh.adena=100000;check(PhantomDeathPenalty.lift(fresh)==null,"штрафа нет");
 fresh.penalty=2;check(PhantomDeathPenalty.lift(fresh)!=null&&fresh.penalty==0&&fresh.adena==92800,"новый штраф — за адену: "+fresh.adena);
 fresh.penalty=4;PhantomDeathPenalty.clear(fresh);check(fresh.penalty==0&&fresh.adena==92800,"помощнику даром");}}
""")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_walking_pawn_pays_before_shopping(self):
        errands = (ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom/PhantomTownErrands.java").read_text(encoding="utf-8")
        start = method(errands, "PhantomTownErrands(Player player, PhantomTownStop.Shopping job)")
        self.assertLess(start.index("liftPenalty(player);"), start.index("buyGear("))
        trade = method(errands, "private void trade(Player player)")
        self.assertLess(trade.index("sellJunk("), trade.index("liftPenalty(player);"))
        self.assertLess(trade.index("liftPenalty(player);"), trade.index("shop.buy("))
        companions = (CORE / "PersonalCompanions.java").read_text(encoding="utf-8")
        self.assertEqual(companions.count("PhantomDeathPenalty.clear(p);"), 2)

    def test_prices_are_the_judges(self):
        """Цены сверены с её скриптом, если дерево сервера на месте."""
        servers = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
        found = sorted(servers.glob("ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data/scripts/**/BlackJudge.java"))
        if not found:
            self.skipTest("нет собранного мира")
        judge = [int(n) for n in re.search(r"COSTS =.*?\{(.*?)\}", found[0].read_text(encoding="utf-8"), re.S).group(1).replace("\n", " ").split(",")]
        text = (CORE / "PhantomDeathPenalty.java").read_text(encoding="utf-8")
        ours = [int(n) for n in re.search(r"COSTS =\s*\{(.*?)\}", text, re.S).group(1).split(",")]
        self.assertEqual(ours, judge)

    def test_town_lifts_it_before_shopping(self):
        outfit = (CORE / "PhantomHunterOutfit.java").read_text(encoding="utf-8")
        chores = method(outfit, "static List<String> townChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, boolean walked)\n")
        self.assertLess(chores.index("sellJunk("), chores.index("PhantomDeathPenalty.lift("))
        self.assertLess(chores.index("PhantomDeathPenalty.lift("), chores.index("buyProfession("))

    def test_every_chronicle_answers(self):
        for chronicle in CHRONICLES:
            text = (ROOT / "phantoms" / chronicle / "java" / "org" / "l2jmobius" / "gameserver" / "managers" / "phantom" / "PhantomCompat.java").read_text(encoding="utf-8")
            real = chronicle in ("ct26_highfive", "interlude", "epilogue")
            self.assertIn("return player.getDeathPenaltyBuffLevel();" if real else "return 0;", method(text, "public static int deathPenalty(Player player)"), chronicle)
            self.assertEqual("player.reduceDeathPenaltyBuffLevel();" in method(text, "public static void reduceDeathPenalty(Player player)"), real, chronicle)


if __name__ == "__main__":
    unittest.main()
