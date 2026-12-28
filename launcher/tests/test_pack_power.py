# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Место по силам пачки (docs/PHANTOMS.md, 4.223)."""
import re
import unittest

if __package__:
    from .test_hunter_market_chat import run_java, source
else:
    from test_hunter_market_chat import run_java, source


def nested(name):
    text = source(name)
    return text[text.index(f"final class Phantom{name}"):].replace(f"final class Phantom{name}", f"static final class Phantom{name}", 1)


HEAD = "import java.util.*;\npublic class Check{\n"
PLAIN = """
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
"""
POWER = PLAIN + """
static int _id;
static PhantomPartyPlan.Mate mate(PhantomPartyPlan.Kind k,int level){return new PhantomPartyPlan.Mate(++_id,k,level,false,true,k==PhantomPartyPlan.Kind.TANK,false,k==PhantomPartyPlan.Kind.SUMMONER,false,false,false);}
static List<PhantomPartyPlan.Mate> pack(int level,PhantomPartyPlan.Kind... kinds){var r=new ArrayList<PhantomPartyPlan.Mate>();for(var k:kinds)r.add(mate(k,level));return r;}
/** Мобы своего уровня минус два: обычный кач. */
static PhantomPackPower.Place place(double health,double kin,double entrance,int level){return new PhantomPackPower.Place(health*(1+kin),health,entrance,false,level,0);}
static boolean fits(List<PhantomPartyPlan.Mate> pack,PhantomPackPower.Place place){return PhantomPackPower.judge(pack,place,false,true).fits();}
"""


def power_code():
    # Вложенный класс видит соседей и без импортов: их имена у него с приставкой.
    text = nested("PackPower")
    for name in ("Field", "Kind", "Mate", "Monsters"):
        text = re.sub(rf"(?<![\w.]){name}(?=[ .>(])", f"PhantomPartyPlan.{name}", text)
    return nested("PartyPlan") + nested("PartyTargets") + text


class PackPower(unittest.TestCase):
    def test_known_packs(self):
        """Башня Дерзости — здоровье x3,3 и пятеро у входа; Кетра — x2 с роднёй, у входа двое; поляна — обычные мобы, у входа двое; Кузница — x5 с роднёй; Долина драконов — x10."""
        run_java(self, HEAD + power_code() + POWER + """
public static void main(String[] a){var T=PhantomPartyPlan.Kind.TANK;var W=PhantomPartyPlan.Kind.WARRIOR;var M=PhantomPartyPlan.Kind.MAGE;var B=PhantomPartyPlan.Kind.ARCHER;var H=PhantomPartyPlan.Kind.HEALER;var P=PhantomPartyPlan.Kind.BUFFER;var E=PhantomPartyPlan.Kind.ELDER;var S=PhantomPartyPlan.Kind.BARD;
var tower=place(3.3,0,5,61);var ketra=place(2,0.5,2,77);var dragons=place(10,0,3,83);var devils=place(2.3,0,5,45);var field=place(1,0,2,58);var forge=place(5,1,4,78);
is(fits(pack(63,M,M),tower),false,"двое магов в Башне");is(fits(pack(64,B,B),tower),false,"двое луков в Башне");is(fits(pack(64,T,H),tower),false,"танк с бишем в Башне");
is(fits(pack(60,B,B),field),true,"двое луков там, где у входа двое");is(fits(pack(60,M,H),field),true,"маг с лекарем");is(fits(pack(60,H,H),field),false,"бить некому");
is(fits(pack(60,W),field),false,"один — по правилам одиночки");is(fits(pack(79,B,B),ketra),false,"двоим без лекаря Кетра рано");is(fits(pack(79,T,H,M),ketra),true,"втроём с танком и лекарем");
is(fits(pack(80,T,H,W,M,P),forge),false,"впятером в Кузницу");
// Полной пачке открыто то, ради чего её собирают; тройке — нет. Драконов вдесятером здоровее обычных тройка не берёт.
var K9=new PhantomPartyPlan.Kind[]{T,H,E,P,S,W,W,M,M};is(fits(pack(63,K9),tower),true,"девятка в Башне");is(fits(pack(63,T,H,W),tower),false,"тройка в Башне");is(fits(pack(47,K9),devils),true,"девятка на Острове Дьявола");
is(fits(pack(84,T,H,W),dragons),false,"тройка у драконов");is(fits(pack(84,W,W,W,W),dragons),false,"четыре воина у драконов");
// Много бойцов справятся с тяжёлыми и без танка; трое саппортов — нет.
is(fits(pack(79,W,W,W,W,W,W,W,W,W),ketra),true,"девять воинов на Кетре");var smith=new ArrayList<>(pack(79,T,H));smith.add(mate(P,79));is(fits(smith,ketra),false,"танк и два саппорта на Кетре");
// На нежити лекарь — тоже боец.
var graves=new PhantomPackPower.Place(1,1,2,false,58,1);is(fits(pack(60,H,H),graves),true,"два лекаря на нежити");is(PhantomPackPower.judge(pack(80,T,H,E,P,S,W,W,M,M),forge,false,true).power()>=10,true,"полной пачке вес Кузницы по плечу");
// Там, где гибнут на прилёте, у входа ждут троих, даже если никого не видно.
var quiet=new PhantomPackPower.Place(1,1,0,true,58,0);is(fits(pack(60,B,B),quiet),false,"двое туда, где гибнут");is(fits(pack(60,W,M,H),quiet),true,"трое с лекарем");
// Малыш в пачке не в счёт, свои бафы и бесплатные — в плюс.
var kid=new ArrayList<>(pack(60,B));kid.add(mate(B,45));is(fits(kid,field),false,"ниже мобов на 13 — не боец");
// Профет за лекаря открывает место, только если подмена умеет лечить сама.
var pp=pack(45,W,W,P);var den=place(1.5,1,2,43);is(PhantomPackPower.judge(pp,den,false,true).fits(),true,"двое бойцов с профетом");is(PhantomPackPower.judge(pp,den,false,false).fits(),false,"профет не лечит");
double bare=PhantomPackPower.judge(pack(60,B,B,W),field,false,true).power(),free=PhantomPackPower.judge(pack(60,B,B,W),field,true,true).power();is(free>bare,true,"бесплатные бафы");}}""")

    def test_nobody_closes_a_place(self):
        """Ещё один человек ничего не закрывает; уровень, здоровье и толпа у входа действуют в свою сторону."""
        run_java(self, HEAD + power_code() + POWER + """
public static void main(String[] a){var rnd=new Random(11);var kinds=PhantomPartyPlan.Kind.values();int open=0;
for(int n=0;n<200000;n++){int level=30+rnd.nextInt(50);var pack=new ArrayList<PhantomPartyPlan.Mate>();int size=1+rnd.nextInt(8);for(int i=0;i<size;i++)pack.add(mate(kinds[rnd.nextInt(kinds.length)],level-6+rnd.nextInt(13)));
double health=rnd.nextInt(3)==0?1+rnd.nextInt(6):1,kin=rnd.nextInt(4)*0.5,undead=rnd.nextInt(3)*0.5;double entrance=rnd.nextInt(7);boolean closed=rnd.nextInt(5)==0,free=rnd.nextBoolean();
var place=new PhantomPackPower.Place(health*(1+kin),health,entrance,closed,level-2,undead);var v=PhantomPackPower.judge(pack,place,free,true);
if(size==1&&v.fits())throw new AssertionError("одиночке открыла пачка");
if(!v.fits())continue;open++;
var more=new ArrayList<>(pack);more.add(mate(kinds[rnd.nextInt(kinds.length)],level-15+rnd.nextInt(20)));
if(!PhantomPackPower.judge(more,place,free,true).fits())throw new AssertionError("лишний закрыл: "+pack+" + "+more.get(more.size()-1)+" "+place+" "+v+" "+PhantomPackPower.judge(more,place,free,true));
if(!PhantomPackPower.judge(pack,new PhantomPackPower.Place(place.weight(),health,Math.max(0,entrance-1),closed,level-2,undead),free,true).fits())throw new AssertionError("меньше у входа, а закрыто");
if(!PhantomPackPower.judge(pack,new PhantomPackPower.Place(place.weight(),health,entrance,false,level-2,undead),free,true).fits())throw new AssertionError("не гибнут, а закрыто");
if(!PhantomPackPower.judge(pack,place,true,true).fits())throw new AssertionError("бафы закрыли");
Collections.shuffle(more,rnd);if(!PhantomPackPower.judge(more,place,free,true).fits())throw new AssertionError("порядок важен");}
if(open<5000)throw new AssertionError("почти всё закрыто: "+open);}}""")


class SpotWeights(unittest.TestCase):
    def test_health_and_kin(self):
        """Обычный моб — самый частый; родня слышит только рядом и своего клана; чужой уровень, этаж и даль не в счёт."""
        text = nested("SpotWeights")
        cut = text.index("\tprivate static volatile Map<HuntSpot, Weight> _weights")
        code = text[:cut] + text[text.index("\t/** Самое частое отношение"):]
        code = re.sub(r"\tprivate static final Logger LOGGER[^\n]*\n", "", code)
        code = code.replace("final class PhantomSpotWeights\n{\n", "final class PhantomSpotWeights\n{\n\trecord Pay(Map<Integer, Double> exp, int mobs) {}\n", 1)
        run_java(self, HEAD + code + PLAIN + """
static PhantomSpotWeights.Mob mob(int x,int y,int z,int level,double health,int range,Integer... clans){return new PhantomSpotWeights.Mob(x,y,z,level,health,range,Set.of(clans),Set.of(clans).contains(99),level==61,0);}
public static void main(String[] a){
var ratios=new ArrayList<Double>();for(int i=0;i<70;i++)ratios.add(1.58);for(int i=0;i<30;i++)ratios.add(3.16);for(int i=0;i<20;i++)ratios.add(6.32);
is(Math.round(ratios.get(80)/PhantomSpotWeights.usual(ratios)*10),20L,"вдвое здоровее");is(PhantomSpotWeights.usual(List.of()),1.0,"мир пуст");
// Обычное здоровье уровня — середина: толстый по шаблону дракон её не сдвигает, а сам виден. Видов мало — помогают соседние уровни.
var bases=new HashMap<Integer,List<Double>>();bases.put(83,List.of(3000.0,3100.0,3200.0,3300.0,30000.0));bases.put(50,List.of(9000.0));bases.put(49,List.of(1000.0,1100.0));bases.put(51,List.of(1200.0,1300.0));
is(PhantomSpotWeights.norm(bases,83),3200.0,"83-й");is(PhantomSpotWeights.norm(bases,50),1200.0,"один вид, и тот дракон");is(PhantomSpotWeights.norm(bases,20),1.0,"уровня нет");is(new PhantomSpotWeights.Weight(0.5,1,0).total(),2.0,"хилый моб места не облегчает");
// Тройка одного клана на границе клеток, чужак рядом, родич этажом выше и родич вдали.
var pack=List.of(mob(-50,1990,0,60,3,300,7),mob(50,2010,0,60,3,300,7),mob(0,2100,0,61,3,300,7),mob(0,2050,0,60,1,300,8),mob(0,2000,900,60,1,300,7),mob(1500,2000,0,60,1,300,7),mob(10,2000,0,80,9,300,9));
var grid=PhantomSpotWeights.grid(pack);is(PhantomSpotWeights.kin(grid,pack.get(0)),2,"двое своих");is(PhantomSpotWeights.kin(grid,pack.get(3)),0,"чужой клан");is(PhantomSpotWeights.kin(grid,mob(0,2000,0,60,1,300)),0,"без клана");
var w=PhantomSpotWeights.weigh(grid,new HashMap<>(),0,2000,0,400,58,62);is(w.health(),2.5,"среднее здоровье");is(w.kin(),1.5,"в среднем родни");is(w.total(),6.25,"вес");is(w.undead(),0.25,"доля нежити");is(PhantomSpotWeights.kin(grid,mob(0,2000,0,60,1,300,99)),5,"клан ALL зовёт всех, у кого есть клан");is(PhantomSpotWeights.weigh(grid,new HashMap<>(),0,2000,0,400,20,25),null,"никого нет");
var crowd=new ArrayList<PhantomSpotWeights.Mob>();for(int i=0;i<30;i++)crowd.add(mob(i,0,0,60,1,300,7));is(PhantomSpotWeights.kin(PhantomSpotWeights.grid(crowd),crowd.get(0)),5,"толпа считается до пяти");}}""")


class Roster(unittest.TestCase):
    def test_every_class_has_a_kind(self):
        """Все профессии High Five по местам; старшая не теряет роль младшей."""
        text = nested("PartyRoster")
        code = "".join(re.findall(r"\tprivate static final Pattern [^\n]*\n", text)) + text[text.index("\tstatic Kind kind("):text.rindex("}")]
        run_java(self, "import java.util.*;import java.util.regex.*;\npublic class Check{\nenum Kind{TANK, WARRIOR, POLEARM, DAGGER, ARCHER, MAGE, SUMMONER, HEALER, ELDER, BUFFER, SHAMAN, BARD, DWARF}\n" + code + PLAIN + """
static void all(Kind kind,boolean mage,String names){for(String n:names.split(" "))is(kind(n,mage),kind,n);}
public static void main(String[] a){
all(Kind.TANK,false,"KNIGHT PALADIN DARK_AVENGER ELVEN_KNIGHT TEMPLE_KNIGHT PALUS_KNIGHT SHILLIEN_KNIGHT PHOENIX_KNIGHT HELL_KNIGHT EVA_TEMPLAR SHILLIEN_TEMPLAR");
all(Kind.HEALER,true,"CLERIC BISHOP CARDINAL");all(Kind.ELDER,true,"ORACLE ELDER EVA_SAINT SHILLIEN_ORACLE SHILLIEN_ELDER SHILLIEN_SAINT");all(Kind.BUFFER,true,"PROPHET HIEROPHANT");all(Kind.SHAMAN,true,"ORC_SHAMAN OVERLORD DOMINATOR WARCRYER DOOMCRYER");
all(Kind.BARD,false,"SWORDSINGER SWORD_MUSE BLADEDANCER SPECTRAL_DANCER");all(Kind.POLEARM,false,"WARLORD DREADNOUGHT");all(Kind.DAGGER,false,"ROGUE TREASURE_HUNTER ADVENTURER ELVEN_SCOUT PLAINS_WALKER WIND_RIDER ASSASSIN ABYSS_WALKER GHOST_HUNTER");
all(Kind.ARCHER,false,"HAWKEYE SAGITTARIUS SILVER_RANGER MOONLIGHT_SENTINEL PHANTOM_RANGER GHOST_SENTINEL ARBALESTER TRICKSTER");all(Kind.SUMMONER,true,"WARLOCK ARCANA_LORD ELEMENTAL_SUMMONER ELEMENTAL_MASTER PHANTOM_SUMMONER SPECTRAL_MASTER");
all(Kind.DWARF,false,"DWARVEN_FIGHTER SCAVENGER BOUNTY_HUNTER FORTUNE_SEEKER ARTISAN WARSMITH MAESTRO");all(Kind.MAGE,true,"MAGE WIZARD SORCERER NECROMANCER ARCHMAGE SOULTAKER ELVEN_MAGE SPELLSINGER MYSTIC_MUSE DARK_MAGE SPELLHOWLER STORM_SCREAMER ORC_MAGE");
all(Kind.WARRIOR,false,"FIGHTER WARRIOR GLADIATOR DUELIST ORC_FIGHTER DESTROYER TITAN TYRANT GRAND_KHAVATARI BERSERKER DOOMBRINGER MALE_SOULBREAKER FEMALE_SOUL_HOUND INSPECTOR JUDICATOR");}}""")


if __name__ == "__main__":
    unittest.main()
