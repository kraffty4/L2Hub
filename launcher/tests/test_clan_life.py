# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Жизнь клана (docs/PHANTOMS.md, 4.234): пачка на войну, нрав, осада и пати живого, преемник и слияние. Правила — настоящий код модуля."""
import json
import re
import unittest

if __package__:
    from .test_clan_trials import ROOT, body
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_clan_trials import ROOT, body
    from test_hunter_market_chat import method, run_java, source

KINDS = re.search(r"enum Kind\s*\{[^}]*\}", source("PartyPlan")).group(0)
KEYS = {"clanwarpacks": "HunterClanWarPacks", "clancall": "HunterClanCall", "clantemper": "HunterClanTemper", "clanheir": "HunterClanHeir", "clanmerge": "HunterClanMerge", "siegeleave": "HunterSiegeAskLeave"}


def pack():
    """PhantomClanPack и PhantomPackLeader.compose — верхнего уровня, вложенные типы без import."""
    text = source("PackLeader")
    compose = text[text.index("	static List<Integer> compose("):text.index("	// ---------- Сбор")]
    return KINDS + "\nrecord Candidate(int id, Kind kind, int warmth, double distance){}\nclass PhantomPackLeader{static final int SMALLEST=3;" + compose + "}\n" + body(source("ClanPack"))


def temper():
    return "enum Style{WAR,TRADE,RAID,FRIENDS}\nenum Purpose{HELP,REVENGE,SPOT}\nclass Clan{}\n" + re.sub(r"	static boolean enabled\(\).*?\n	}\n", "", re.sub(r"	static Style of\(Clan clan\).*?\n	}\n", "", body(source("ClanTemper")), flags=re.S), flags=re.S)


class ClanLife(unittest.TestCase):
    def test_war_pack(self):
        """Девятка: роли раньше бойцов, второй лекарь в большой, пустых мест при свободных людях нет; саппорт не ведёт."""
        run_java(self, """public class Check{
static int ids;static Candidate c(String kind,int warmth,int far){return new Candidate(++ids,Kind.valueOf(kind),warmth,far);}
static String crew(String leader,int size,boolean free,Candidate... all){var by=new HashMap<Integer,Candidate>();for(var x:all)by.put(x.id(),x);return PhantomClanPack.crew(Kind.valueOf(leader),List.of(all),size,free).stream().map(id->by.get(id).kind().name()).toList().toString();}
static void is(String got,String want,String what){if(!got.equals(want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){
var many=new Candidate[]{c("WARRIOR",1,1),c("WARRIOR",1,2),c("WARRIOR",1,3),c("WARRIOR",1,4),c("HEALER",1,5),c("ELDER",1,6),c("TANK",1,7),c("SHAMAN",1,8),c("BARD",1,9),c("ARCHER",1,10)};
is(crew("WARRIOR",9,false,many),"[HEALER, TANK, SHAMAN, BARD, ARCHER, WARRIOR, ELDER, WARRIOR]","полная");
is(crew("WARRIOR",3,true,many),"[HEALER, TANK]","на одиночку — трое");
is(crew("MAGE",9,true,c("WARRIOR",1,1),c("WARRIOR",1,2),c("WARRIOR",1,3),c("WARRIOR",1,4)),"[WARRIOR, WARRIOR, WARRIOR, WARRIOR]","одни воины — идут все");
is(crew("WARRIOR",9,true,c("HEALER",1,1)),"[]","вдвоём — не пачка");
assert PhantomClanPack.against(3,1)==3&&PhantomClanPack.against(3,3)==3&&PhantomClanPack.against(3,9)==9;
assert !PhantomClanPack.leads(Kind.HEALER)&&!PhantomClanPack.leads(Kind.BARD)&&PhantomClanPack.leads(Kind.TANK);
var rnd=new Random(5);var kinds=Kind.values();for(int i=0;i<20000;i++){var list=new ArrayList<Candidate>();for(int n=rnd.nextInt(14);n>0;n--)list.add(new Candidate(++ids,kinds[rnd.nextInt(kinds.length)],rnd.nextInt(3),rnd.nextInt(9999)));int size=2+rnd.nextInt(8);var r=PhantomClanPack.crew(Kind.WARRIOR,list,size,rnd.nextBoolean());long fighters=list.stream().filter(x->PhantomClanPack.leads(x.kind())).count();
if((r.size()+1>size)||(new HashSet<>(r).size()!=r.size()))throw new AssertionError(list+" → "+r);
long in=list.stream().filter(x->r.contains(x.id())&&PhantomClanPack.leads(x.kind())).count();
if(!r.isEmpty()&&(r.size()+1<size)&&(in<fighters))throw new AssertionError("пустое место: "+list+" → "+r);}}}
""" + pack())

    def test_temper(self):
        """Военный воюет чаще, торговый реже всех; проигранная война одного злит, другого учит; без нрава всё как было."""
        run_java(self, """public class Check{
static double p(Style s,boolean lost){return PhantomClanTemper.patience(s,15,lost);}
public static void main(String[] a){
assert p(null,false)==15&&p(null,true)==15&&PhantomClanTemper.share(null,25,PhantomClanTemper.Cause.WORD)==25&&PhantomClanTemper.sortie(null,Purpose.SPOT,60)==60;
assert p(Style.WAR,false)<p(Style.RAID,false)&&p(Style.RAID,false)<p(Style.FRIENDS,false)&&p(Style.FRIENDS,false)<p(Style.TRADE,false);
assert p(Style.WAR,true)<p(Style.WAR,false)&&p(Style.TRADE,true)>p(Style.TRADE,false);
for(Style s:Style.values()){for(var c:PhantomClanTemper.Cause.values()){double x=PhantomClanTemper.share(s,90,c);assert x>0&&x<=100;}
for(Purpose u:Purpose.values()){int x=PhantomClanTemper.sortie(s,u,60);assert x>0&&x<=100&&PhantomClanTemper.sortie(Style.WAR,u,60)>=x;}
assert PhantomClanTemper.recruiting(s).contains("%s")&&!PhantomClanTemper.word(s).isEmpty();}
assert PhantomClanTemper.share(Style.FRIENDS,25,PhantomClanTemper.Cause.HELP)>25&&PhantomClanTemper.share(Style.TRADE,25,PhantomClanTemper.Cause.WORD)<10;
assert !PhantomClanTemper.besieges(Style.TRADE,false)&&PhantomClanTemper.besieges(Style.TRADE,true)&&PhantomClanTemper.besieges(null,false)&&PhantomClanTemper.besieges(Style.WAR,false);
assert PhantomClanTemper.siegeRank(Style.WAR)<PhantomClanTemper.siegeRank(Style.TRADE)&&PhantomClanTemper.raidRank(Style.RAID)<PhantomClanTemper.raidRank(null);}}
""" + temper())

    def test_siege_leave(self):
        """Сперва слова, потом конец боя, потом уход; босса добивают; остался по просьбе — остался."""
        run_java(self, """public class Check extends PhantomSiegeLeave{
static Step s(boolean living,boolean side,boolean stay,long asked,boolean fight,boolean boss){return step(new View(living,side,stay,asked,fight,boss));}
public static void main(String[] a){
assert s(false,false,false,-1,true,true)==Step.FREE;
assert s(true,true,false,-1,false,false)==Step.STAY&&s(true,false,true,99999999,false,false)==Step.STAY;
assert s(true,false,false,-1,false,false)==Step.ASK&&s(true,false,false,-1,true,true)==Step.ASK;
assert s(true,false,false,0,false,false)==Step.WAIT&&s(true,false,false,GRACE,false,false)==Step.GO;
assert s(true,false,false,GRACE,true,false)==Step.WAIT&&s(true,false,false,PATIENCE,true,false)==Step.GO;
assert s(true,false,false,PATIENCE*9,true,true)==Step.WAIT;
assert soon(1)&&soon(NOTICE)&&!soon(0)&&!soon(-5)&&!soon(NOTICE+1);
for(String yes:new String[]{"останься","не уходи плиз","не бросай нас","stay pls","don't go"})assert asksToStay(yes):yes;
for(String no:new String[]{null,"","давай","удачи на осаде","ок иди"})assert !asksToStay(no):no;}}
""" + body(source("SiegeLeave")).replace("final class", "class").replace("private PhantomSiegeLeave()", "PhantomSiegeLeave()"))

    def test_fate(self):
        """Передача главы — в среду 6:30; слияние — только без живых, со всеми запретами мастера; склад пустеет раньше роспуска."""
        run_java(self, "import java.time.*;\nimport java.time.temporal.*;\n" + """public class Check extends PhantomClanFateModel{
static final ZoneId Z=ZoneId.of("America/Halifax");
static long at(String s){return LocalDateTime.parse(s).atZone(Z).toInstant().toEpochMilli();}
static HeirStep h(boolean parted,int pending,int ours,long filed,boolean leader,boolean heir,long now){return heir(new Heir(parted,pending,ours,filed,leader,heir),now,Z);}
static Side side(int members,int level,Style style,boolean living,boolean bound,boolean closing,boolean leader,long fading){return new Side(members,15,20,level,style,living,bound,closing,leader,fading);}
static Side ok(int members,int level){return side(members,level,Style.RAID,false,false,false,true,FADING);}
static MergeStep n(boolean from,boolean into,boolean war,int others,int ready,boolean goods,boolean leader,boolean leaders,boolean dissolving,long age){return next(new Look(from,into,war,others,ready,goods,leader,leaders,dissolving,age));}
public static void main(String[] a){
// 2026-12-24 — четверг.
assert maintenance(at("2026-12-24T12:00"),Z)==at("2026-12-30T06:30");
assert maintenance(at("2026-12-30T06:29"),Z)==at("2026-12-30T06:30")&&maintenance(at("2026-12-30T06:30"),Z)==at("2027-01-06T06:30");
assert parted(true,0)&&parted(false,7)&&!parted(false,6);
long t=at("2026-12-24T12:00");
assert h(true,0,0,0,true,true,t)==HeirStep.FILE&&h(true,0,0,0,true,false,t)==HeirStep.NONE&&h(false,0,0,0,true,true,t)==HeirStep.NONE;
assert h(true,5,5,t,false,true,t+DAY)==HeirStep.NONE&&h(true,5,5,t,false,true,at("2026-12-30T08:00"))==HeirStep.APPLY;
assert h(false,5,5,t,true,false,t+DAY)==HeirStep.CANCEL&&h(false,5,5,t,false,false,t+DAY)==HeirStep.NONE;
assert h(false,5,7,t,true,true,at("2027-01-30T08:00"))==HeirStep.NONE:"чужое прошение";
assert !small(1,25)&&small(2,5)&&!small(3,5)&&small(10,25)&&!small(11,25);
assert fits(ok(4,3),ok(6,3),false,false)&&!fits(ok(6,3),ok(4,3),false,false)&&fits(ok(6,3),ok(4,4),false,false)&&!fits(ok(4,4),ok(6,3),false,false);
assert !fits(ok(4,3),ok(6,3),true,false)&&!fits(ok(4,3),ok(6,3),false,true)&&!fits(ok(8,3),ok(9,3),false,false):"не влезут";
Side good=ok(6,3);
assert !fits(side(4,3,Style.RAID,true,false,false,true,FADING),good,false,false)&&!fits(ok(4,3),side(6,3,Style.RAID,true,false,false,true,0),false,false):"живых не трогаем";
assert !fits(side(4,3,Style.RAID,false,true,false,true,FADING),good,false,false)&&fits(ok(4,3),side(6,3,Style.RAID,false,true,false,true,0),false,false);
assert !fits(side(4,3,Style.RAID,false,false,true,true,FADING),good,false,false)&&!fits(ok(4,3),side(6,3,Style.RAID,false,false,true,true,0),false,false);
assert !fits(side(4,3,Style.RAID,false,false,false,false,FADING),good,false,false)&&!fits(side(4,3,Style.RAID,false,false,false,true,FADING-1),good,false,false);
assert !akin(Style.WAR,Style.TRADE)&&!akin(Style.TRADE,Style.WAR)&&akin(Style.WAR,Style.RAID)&&akin(Style.TRADE,Style.TRADE);
assert n(false,true,false,3,3,true,true,true,false,0)==MergeStep.DONE;
assert n(true,false,false,3,3,true,true,true,true,0)==MergeStep.CANCEL&&n(true,true,true,0,0,false,true,true,true,0)==MergeStep.CANCEL;
assert n(true,true,false,3,2,true,true,true,false,0)==MergeStep.LEAVE&&n(true,true,false,3,0,true,true,true,false,0)==MergeStep.WAIT;
assert n(true,true,false,0,0,true,true,true,false,0)==MergeStep.GOODS&&n(true,true,false,0,0,true,true,false,false,0)==MergeStep.WAIT:"склад полон — не распускать";
assert n(true,true,false,0,0,false,true,false,false,0)==MergeStep.DISSOLVE&&n(true,true,false,0,0,false,false,false,false,0)==MergeStep.WAIT;
assert n(true,true,false,2,0,false,true,true,false,STRAGGLERS)==MergeStep.DISSOLVE;
assert n(true,true,false,0,0,false,true,true,true,GIVE_UP*2)==MergeStep.WAIT&&n(true,true,false,0,0,true,true,true,true,0)==MergeStep.GOODS:"вернули взятое";
assert n(true,true,false,2,0,true,true,false,false,GIVE_UP+1)==MergeStep.CANCEL;
// Ни один путь не распускает клан с вещами на складе, на войне или с живым.
for(int m=0;m<1024;m++){boolean f=(m&1)>0,i=(m&2)>0,w=(m&4)>0,g=(m&8)>0,l=(m&16)>0,b=(m&32)>0,d=(m&64)>0;if((n(f,i,w,(m>>7)&3,(m>>9)&1,g,l,b&&l,d,DAY*((m>>7)&7))==MergeStep.DISSOLVE)&&(!f||!i||w||g||!l||d))throw new AssertionError(m);}
var list=List.of(new Merge(1,2,3),new Merge(4,5,6));assert decode(encode(list)).equals(list)&&decode("").isEmpty()&&decode(null).isEmpty()&&decode("x,y,z;7,8,9;1").equals(List.of(new Merge(7,8,9)));}}
enum Style{WAR,TRADE,RAID,FRIENDS}
""" + body(source("ClanFateModel")).replace("final class", "class").replace("private PhantomClanFateModel()", "PhantomClanFateModel()"))

    def test_switches(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8")
        own = (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8")
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        shown = [i for page in table["pages"] for sub in page.get("subs", []) for i in sub.get("ids", [])]
        for name, key in KEYS.items():
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'"{key}": "True"', own)
            self.assertEqual([s["key"] for s in table["switches"] if s["id"] == name], [key])
            self.assertEqual(shown.count(name), 1, name)

    def test_official_terms(self):
        """Штраф за выход остаётся, роспуск и передача главы — через мастера кланов."""
        step = method("ClanFate", "boolean step(")
        self.assertIn("PhantomCompat.leaveClan(mate);", step)
        self.assertNotIn("setClanJoinExpiryTime", source("ClanFate"))
        self.assertNotIn("destroyClan", source("ClanFate"))
        self.assertIn('ask(leader, "dissolve_clan");', step)
        self.assertIn('ask(leader, "change_clan_leader " + heir.getName());', source("ClanFate"))
        self.assertIn("hunter.getClanJoinExpiryTime() > now", method("ClanFate", "void promises("))
        self.assertIn("!PhantomClanPower.hasLiving(from) && !PhantomClanPower.hasLiving(into)", step)

    def test_living_party(self):
        """Осада не трогает пешку в пати живого, пока та не отпросилась; расходящийся клан не набирает и не воюет."""
        siege = source("Siege")
        self.assertIn("&& !withLiving(player);", method("Siege", "boolean inBattle("))
        drive = siege[siege.index("PhantomEvents.Drive drive("):]
        self.assertLess(drive.index("askLeave(player, template, now);"), drive.index("if (!inBattle(player)"))
        self.assertLess(drive.index("raidOf(player) == null"), drive.index("askLeave(player, template, now);"))
        self.assertIn("PhantomClanFate.closing(clan)", method("HunterClans", "private void life("))
        self.assertEqual(source("ClanWars").count("PhantomClanFate.closing("), 3)
        self.assertIn("!PhantomClanFate.promised(hunter)", method("HunterClans", "private static boolean free("))
        lfm = source("HunterManager").split("private synchronized List<Hunter> lfm(", 1)[1]
        self.assertLess(lfm.index("PhantomSorties.calls()"), lfm.index("clan.contains(hunter) ? 0 : bonded.contains(hunter) ? 1 : 2"))


if __name__ == "__main__":
    unittest.main()
