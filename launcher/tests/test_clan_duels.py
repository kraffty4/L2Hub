# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Дуэль кланов у ворот (docs/PHANTOMS.md, 4.239). Правила и обвязка — настоящий код модуля, мир, пати и дуэль Mobius — заглушки."""
import json
import re
import unittest

if __package__:
    from .test_clan_trials import ROOT, body, pair
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_clan_trials import ROOT, body, pair
    from test_hunter_market_chat import method, run_java, source

KINDS = re.search(r"enum Kind\s*\{[^}]*\}", source("PartyPlan")).group(0) + "\nenum Style{WAR,TRADE,RAID,FRIENDS}\n"
PATCH = (ROOT / "patches/ct26_highfive/0741-clan-duel-field.patch").read_text(encoding="utf-8")


def bridge() -> str:
    """Обвязка объявлена public ради врезки в DuelManager, а pair ждёт класс без него."""
    return pair("ClanDuelModel", "ClanDuels").replace("public class PhantomClanDuels", "class PhantomClanDuels").replace(" * @return ", " * ")


def section(path: str) -> str:
    """Часть патча про один файл."""
    return next(part for part in PATCH.split("diff --git ")[1:] if part.split(" ", 1)[0].endswith(path))


def added(path: str, first: str, stop: str) -> str:
    """Добавленные патчем методы целиком: от first до stop."""
    lines = section(path).splitlines()
    start = next(i for i, line in enumerate(lines) if first in line)
    end = next(i for i, line in enumerate(lines) if stop in line and i > start)
    code = [line for line in lines[start:end]]
    assert all(line.startswith("+") for line in code), "в метод попали строки Mobius"
    return "\n".join(line[1:] for line in code)


class ClanDuels(unittest.TestCase):
    def test_rules(self):
        run_java(self, "import java.util.function.*;\n" + RULES + KINDS + body(source("ClanDuelModel")).replace("final class", "class").replace("private PhantomClanDuelModel()", "PhantomClanDuelModel()"))

    def test_world(self):
        run_java(self, "import java.util.function.*;\nimport java.util.concurrent.*;\n" + WORLD + KINDS + re.sub(r"(?<![.\w])Drive\b(?=[ .])", "PhantomEvents.Drive", bridge()))

    def test_field_duel(self):
        """Штатная дуэль без арены: заводит только модуль, назад никого не телепортирует, на других хрониках её нет."""
        self.assertIn("if (field && !org.l2jmobius.gameserver.managers.phantom.PhantomClanDuels.getInstance().starts(playerA, playerB))", PATCH)
        self.assertEqual(PATCH.count("(player, _partyDuel && !_field)"), 2)
        self.assertIn("+\t\tif (!_partyDuel || _field)\n", PATCH)
        for cid in ("interlude", "epilogue", "classic_tales", "ess_crow"):
            self.assertIn("return false;", method("Compat", "static boolean fieldDuels()", cid))
        self.assertIn("return true;", method("Compat", "static boolean fieldDuels()", "ct26_highfive"))

    def test_border(self):
        """Граница дуэли: туда и обратно не проходит ничего, выбывший не трогает никого, вне полевой дуэли — прежнее поведение без поиска дуэли."""
        run_java(self, BORDER.replace("//CODE", added("managers/DuelManager.java", "public static boolean barred(", "public void removeDuel(")))

    def test_border_is_everywhere(self):
        """Удар, урон, эффект, массовое умение, слуга, древко — каждый путь к чужому персонажу спрашивает границу."""
        for path, calls in {"actor/Creature.java": ["barred(this, target)", "barred(this, obj)", "barred(this, obj.asCreature())"], "actor/Player.java": ["barred(this, target.asCreature())"],
                            "status/PlayerStatus.java": ["barred(attacker, player)"], "status/SummonStatus.java": ["barred(attacker, summon)"],
                            "skill/Skill.java": ["дуэль кланов у ворот.\n+\t\t\t\tif (DuelManager.barred(caster, target))\n", "(effected == null) || DuelManager.barred(effector, effected)", "barred(caster, target))\n+\t\t\t{\n+\t\t\t\tcontinue;"]}.items():
            for call in calls:
                self.assertIn(call, section(path), path)
        # Урон гасят раньше, чем он успеет поднять из лавки, разбудить или снять оглушение.
        self.assertIn("If OFFLINE_MODE_NO_DAMAGE", section("status/PlayerStatus.java").split("barred(attacker, player)")[1])

    def test_nothing_is_left(self):
        """Любой конец — выход из пати, вылет, сорванный отсчёт, победа, ничья — возвращает своё здоровье и умения и снимает круг команды и запрет дуэлей."""
        code = added("holders/player/Duel.java", "private List<Player> team(Player player)", "public void setFinished(")
        run_java(self, LEFT.replace("//CODE", code))
        duel = section("holders/player/Duel.java")
        self.assertRegex(duel, r"if \(_field\)\n\+\t\t\{\n\+\t\t\tfor \(Player player : roster\(\)\)\n\+\t\t\t\{\n\+\t\t\t\tletGo\(player\);")
        self.assertRegex(duel, r"isField\(\) && !_duel\.isAssembled\(\)\)\n\+\t\t\t\{\n\+\t\t\t\t_duel\.callOff\(\);")
        self.assertRegex(duel, r"if \(_field\)\n\+\t\t\{\n\+\t\t\tleave\(player\);")
        self.assertRegex(duel, r"if \(_field\)\n\+\t\t\{\n\+\t\t\thalt\(player\);")
        door = section("network/Disconnection.java").replace("\r", "")
        self.assertRegex(door, r"onLogout\(_player\);\n \t\t\t\t_player\.storeMe\(\);")

    def test_wiring(self):
        think = source("HunterManager").split("private void think(Hunter hunter,", 1)[1]
        self.assertLess(think.index("PhantomEvents.getInstance().drive("), think.index("PhantomClanDuels.getInstance().drive("))
        self.assertLess(think.index("PhantomClanDuels.getInstance().drive("), think.index("PhantomSiege.getInstance().drive("))
        self.assertIn("PhantomClanDuels.getInstance().fights(player)", method("Duel", "public boolean isBusy("))
        finish = method("Sorties", "private void finish(")
        self.assertLess(finish.index(".grievance("), finish.index("(end == End.LIVING) || (end == End.LEADER)"))
        chat = method("Chat", "public void onClanChat(")
        self.assertLess(chat.index("PhantomClanDuels.getInstance().onClanChat("), chat.index("onClanCall("))
        self.assertIn("\nHunterClanDuels = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterClanDuels": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "clanduels"]
        self.assertEqual((switch["key"], switch["chronicles"]), ("HunterClanDuels", ["ct26_highfive"]))
        self.assertEqual([i for page in table["pages"] for sub in page.get("subs", []) for i in sub.get("ids", [])].count("clanduels"), 1)


RULES = r"""
public class Check extends PhantomClanDuelModel{
static int ids;static Fighter f(String kind,int level){return new Fighter(++ids,Kind.valueOf(kind),level,false);}static Fighter live(String kind,int level){return new Fighter(++ids,Kind.valueOf(kind),level,true);}
static List<Fighter> team(Object... x){final var l=new ArrayList<Fighter>();for(int i=0;i<x.length;i+=2)l.add(f((String)x[i],(Integer)x[i+1]));return l;}
static void equal(List<Pair> p,String what){if(p.isEmpty())return;assert p.size()>=MIN&&p.size()<=MAX:what;assert Math.abs(lead(p))<=TEAM_LEVELS:what+lead(p);final var seen=new HashSet<Integer>();int ha=0,hb=0,fight=0;
for(Pair q:p){assert seen.add(q.a().id())&&seen.add(q.b().id()):what;assert Math.abs(q.a().level()-q.b().level())<=PAIR_LEVELS:what;ha+=q.a().seat()==Seat.HEAL?1:0;hb+=q.b().seat()==Seat.HEAL?1:0;fight+=q.a().seat().fights()?1:0;}assert ha==hb&&ha<=2&&fight>=2:what;}
public static void main(String[] z){sides();seats();calls();acts();fight();words();score();}
static void sides(){
 var p=match(team("HEALER",60,"TANK",60,"MAGE",60,"WARRIOR",60,"BARD",60),team("ELDER",61,"TANK",60,"ARCHER",61,"DAGGER",59,"BARD",60));assert p.size()==5:p;equal(p,"полный");
 assert match(team("HEALER",60,"WARRIOR",60,"MAGE",60),team("WARRIOR",60,"WARRIOR",60,"MAGE",60)).isEmpty():"лекарь только против лекаря";
 assert match(team("WARRIOR",60,"WARRIOR",60,"WARRIOR",60),team("WARRIOR",70,"WARRIOR",70,"WARRIOR",70)).isEmpty():"не ровня";
 assert match(team("WARRIOR",64,"WARRIOR",64,"WARRIOR",64),team("WARRIOR",60,"WARRIOR",60,"WARRIOR",60)).isEmpty():"все на четыре уровня старше — перевес";
 assert match(team("HEALER",60,"HEALER",60,"HEALER",60),team("HEALER",60,"HEALER",60,"HEALER",60)).isEmpty():"одни лекари не дерутся";
 var many=match(Collections.nCopies(14,0).stream().map(i->f("WARRIOR",60)).toList(),Collections.nCopies(12,0).stream().map(i->f("MAGE",61)).toList());assert many.size()==9;
 final Fighter me=live("ARCHER",62);final var ours=team("WARRIOR",63,"WARRIOR",62,"TANK",62,"HEALER",62);ours.add(me);p=match(ours,team("WARRIOR",62,"TANK",62,"HEALER",62));assert p.size()==3&&p.stream().anyMatch(q->q.a()==me):"живой — первым";
 final var rnd=new Random(11);final var kinds=Kind.values();for(int i=0;i<20000;i++){final List<Fighter> a=new ArrayList<>(),b=new ArrayList<>();for(int n=rnd.nextInt(14);n>0;n--)a.add(f(kinds[rnd.nextInt(kinds.length)].name(),50+rnd.nextInt(12)));for(int n=rnd.nextInt(14);n>0;n--)b.add(f(kinds[rnd.nextInt(kinds.length)].name(),50+rnd.nextInt(12)));equal(match(a,b),a+" "+b);}
}
static void seats(){
 var p=match(team("HEALER",60,"WARRIOR",60,"MAGE",60),team("HEALER",60,"WARRIOR",60,"MAGE",60));
 assert seat(p,live("BISHOP".isEmpty()?"":"HEALER",61),true)>=0&&seat(p,live("ARCHER",62),false)>=0&&seat(p,live("ARCHER",70),true)==-1&&seat(p,live("BARD",60),true)==-1;
 final int i=seat(p,live("MAGE",60),true);assert p.get(i).a().kind()==Kind.MAGE:"на место мага";
 final var taken=new ArrayList<>(p);for(int k=0;k<3;k++)taken.set(k,new Pair(live("WARRIOR",60),p.get(k).b()));assert seat(taken,live("WARRIOR",60),true)==-1:"живого не выселяют";
 assert trim(p,id->id!=p.get(0).b().id()).size()==2:"садится и пара";
 // Живой пришёл, а его соперник нет: встаёт против другого. Не ровня или на стороне осталась бы одна живая — не встаёт.
 final Fighter me=live("MAGE",60);final var mine=new ArrayList<>(match(team("HEALER",60,"WARRIOR",60,"MAGE",60,"ARCHER",60),team("HEALER",60,"WARRIOR",60,"MAGE",60,"ARCHER",60)));int at=0;while(mine.get(at).a().kind()!=Kind.MAGE)at++;final int foe=mine.get(at).b().id();mine.set(at,new Pair(me,mine.get(at).b()));
 final var kept=keep(mine,id->id!=foe);assert kept.size()==3&&kept.stream().filter(q->q.a()==me&&q.b().seat().fights()).count()==1:kept;assert keep(mine,id->id!=foe&&id!=me.id()).stream().noneMatch(q->q.a()==me);
 final var old=new ArrayList<>(mine);old.set(at,new Pair(live("MAGE",70),mine.get(at).b()));assert keep(old,id->id!=foe).stream().noneMatch(q->q.a().first());
 final var lone=new ArrayList<>(mine);for(int k=0,left=2;k<4;k++)if(k!=at&&left-->0)lone.set(k,new Pair(live(mine.get(k).a().kind().name(),60),mine.get(k).b()));final int gone=lone.get(at).b().id();assert keep(lone,id->id!=gone).stream().noneMatch(q->q.a()==me):"последняя пешка ведёт";
}
static void calls(){
 assert patience(15)==6&&patience(5)==3;for(Style s:Style.values())assert accepts(s,Cause.REMATCH)==100&&accepts(s,Cause.WAR)>0&&accepts(s,Cause.WAR)<100;assert accepts(Style.WAR,Cause.GRUDGE)>accepts(Style.TRADE,Cause.GRUDGE);
 assert !surrenders(Style.WAR,1,9,false)&&surrenders(Style.TRADE,1,3,false)&&!surrenders(Style.TRADE,1,2,false)&&!surrenders(Style.TRADE,2,9,false)&&!surrenders(Style.TRADE,1,9,true);
}
static Act a(int pairs,int ready,boolean called,long left){return act(new Look(pairs,ready,called,false,left),1000);}
static void acts(){
 assert a(5,5,false,10)==Act.WAIT&&a(5,5,false,0)==Act.START&&a(5,4,false,-500)==Act.WAIT&&a(5,4,false,-1000)==Act.TRIM&&a(5,2,false,-1000)==Act.OFF&&a(2,2,false,50)==Act.OFF&&a(5,0,true,-9999)==Act.WAIT;
}
static void fight(){
 assert target(List.of())==0;assert target(List.of(new Foe(1,Seat.MELEE,300,100,false),new Foe(2,Seat.HEAL,400,100,false)))==2;assert target(List.of(new Foe(1,Seat.MELEE,100,100,false),new Foe(2,Seat.HEAL,1200,100,false)))==1:"не через всё поле";
 assert target(List.of(new Foe(1,Seat.MELEE,300,30,true),new Foe(2,Seat.HEAL,300,100,false)))==1:"почти добитого не бросают";assert target(List.of(new Foe(1,Seat.TANK,200,100,false),new Foe(2,Seat.RANGED,350,100,false)))==2;
}
static void words(){
 for(String s:new String[]{"вызываем Korwolf","го дуэль с korwolf, стенка на стенку","challenge Korwolf"})assert isCall(s)&&"Korwolf".equals(named(s,List.of("Korwolf","Kor","Silheim"))):s;
 for(String s:new String[]{null,"","как вызвать Korwolf на дуэль","когда дуэль?","не надо дуэлей","привет Korwolf"})assert !isCall(s):s;assert named("вызываем korwolfов",List.of("Korwolf"))==null&&named("вызываем кого-нибудь",List.of("Korwolf"))==null;
 for(String s:new String[]{"я в деле","+"," + ","запишите меня","встану за клан","i'm in","count me in"})assert isJoin(s):s;for(String s:new String[]{null,"я не приду","без меня","2+2","привет","кто в деле?"})assert !isJoin(s):s;
 assert isLeave("я передумал")&&isLeave("не, я не смогу")&&isLeave("i'm out")&&!isLeave("я в деле");
}
static void score(){
 Score s=Score.NONE;assert next(s,1)==0&&!rematch(s,1,99);s=s.won(1,true,2,false,1000);assert s.winner()==1&&s.lowWins()==1&&s.rematch()==2;
 assert next(s,2)==1000+REMATCH_FROM&&next(s,1)==1000+PAIR_GAP;assert !rematch(s,2,1000)&&rematch(s,2,1000+REMATCH_FROM)&&!rematch(s,2,1001+REMATCH_UNTIL)&&!rematch(s,1,1000+REMATCH_FROM);
 assert s.won(1,true,2,true,5000).rematch()==0:"проиграл и реванш — ждёт, как все";assert s.won(1,true,2,false,5000).rematch()==2:"старое право новому не помеха";assert s.won(2,false,1,false,5000).rematch()==1&&s.won(2,false,1,false,5000).highWins()==1;assert s.drawn(7).rematch()==0&&s.drawn(7).lowWins()==1;
 assert decode(encode(s)).equals(s)&&decode("")==Score.NONE&&decode(null)==Score.NONE&&decode("a;b;c;d;e")==Score.NONE;
}}
"""

WORLD = r"""
class Clock {static long now=1_800_000_000_000L;}
class Check {
    static PhantomClanDuels d;static Clan a,b;static List<Player> hunters;static Player man;
    static Player hunter(Clan c,String n,Kind k,int level){final Player p=new Player(n,k,level,false);p.clan=c;if(c!=null)c.list.add(p);World.all.put(p.id,p);hunters.add(p);p.x=50000;return p;}
    static Clan clan(int id,String n){final Clan c=new Clan(id,n);ClanTable.all.put(id,c);final Kind[] k={Kind.WARRIOR,Kind.TANK,Kind.HEALER,Kind.MAGE,Kind.ARCHER};for(int i=0;i<5;i++)hunter(c,n+i,k[i],60+i%2);return c;}
    static void world(){World.all.clear();ClanTable.all.clear();GlobalVariablesManager.map.clear();PhantomChat.said.clear();PhantomSiege.soon.clear();DuelManager.reset();PhantomHunterManager.real=0;PhantomHunterManager.free=true;PhantomClanFate.closing.clear();PhantomClanWars.war=0;PhantomClanWars.grudge=0;PhantomHuntersConfig.HUNTER_CLAN_DUELS=true;Rnd.roll=0;PhantomCompat.asked.clear();PhantomNear.watched=true;PhantomMeetings.who=PhantomTrade.who="";PhantomFares.on=false;PhantomFares.fare=0;PhantomFares.giran=-1;
        hunters=new ArrayList<>();a=clan(1,"Alpha");b=clan(2,"Beta");d=new PhantomClanDuels();d.control(hunters,Clock.now);}
    /** Секунды: тик у каждой пешки, проход раз в десять. */
    static void run(int seconds){for(int i=1;i<=seconds;i++){Clock.now+=1000;for(Player p:List.copyOf(World.all.values()))if(!p.living&&!p.away)p.last=d.drive(p,new PhantomTemplate(p.kind),Clock.now,p.called);if(i%10==0)d.control(hunters,Clock.now);DuelManager.tick();}}
    static void minutes(int m){run(m*60);}
    static void quarrel(){world();PhantomClanWars.grudge=10;minutes(21);assert d.holds(a.list.get(0))&&PhantomNews.said.contains("вызвал"):"вызова нет "+PhantomNews.said;}
    static Player live(Clan c,Kind k,int level){final Player p=new Player("Man",k,level,true);p.clan=c;c.list.add(p);World.all.put(p.id,p);p.x=90000;PhantomHunterManager.real=1;return p;}
    static boolean in(Player p){return d.fights(p);}
    public static void main(String[] x){java.util.logging.Logger.getLogger("PhantomClanDuels").setLevel(java.util.logging.Level.OFF);reasons();bout();outcome();crowd();living();calls();trouble();fares();}

    static void reasons(){
        // Без повода никто никого не зовёт, первые двадцать минут — тоже.
        world();minutes(40);assert !d.holds(a.list.get(0))&&PhantomNews.said.isEmpty():PhantomNews.said;world();PhantomClanWars.grudge=10;minutes(15);assert !d.holds(a.list.get(0));
        world();PhantomClanWars.war=1;minutes(26);assert in(a.list.get(0));
        world();d.grievance(1,2,Clock.now+19*60000);minutes(26);assert in(b.list.get(0))&&PhantomChat.said.stream().anyMatch(s->s.contains("Alpha ждёт")):PhantomChat.said;
        // Отказ помнят шесть часов.
        world();PhantomClanWars.grudge=10;Rnd.roll=99;minutes(60);assert !d.holds(a.list.get(0))&&PhantomChat.said.stream().filter(s->s.contains("Beta")&&s.contains("воротами")||s.contains("Alpha")&&s.contains("воротами")).count()==1:PhantomChat.said;
        // Поводов много, а вызов за проход один, даже если отказали.
        world();clan(3,"Gamma");clan(4,"Delta");PhantomClanWars.war=1;Rnd.roll=99;minutes(21);assert PhantomChat.said.stream().filter(s->s.contains("минут")||s.contains(" мин")).count()==1:PhantomChat.said;
        // Осада вот-вот, клан расходится, ключ выключен.
        world();PhantomClanWars.grudge=10;PhantomSiege.soon.add(2);minutes(40);assert !d.holds(a.list.get(0))&&PhantomNews.said.isEmpty():PhantomNews.said;world();PhantomClanWars.grudge=10;PhantomClanFate.closing.add(1);minutes(40);assert !d.holds(a.list.get(0))&&PhantomNews.said.isEmpty():PhantomNews.said;world();PhantomClanWars.grudge=10;PhantomHuntersConfig.HUNTER_CLAN_DUELS=false;minutes(40);assert !d.holds(a.list.get(0))&&PhantomNews.said.isEmpty():PhantomNews.said;
    }
    static void bout(){
        quarrel();assert a.list.get(0).last==PhantomEvents.Drive.NONE:"до времени каждый при своём деле";
        assert !d.starts(a.list.get(0),b.list.get(0)):"раньше срока и пакетом не завести";
        minutes(6);assert DuelManager.started==1:DuelManager.started;final var pa=DuelManager.first.party;final var pb=DuelManager.second.party;assert pa.list.size()==5&&pb.list.size()==5&&DuelManager.first.clan.list.containsAll(pa.list)&&DuelManager.second.clan.list.containsAll(pb.list)&&DuelManager.first.clan!=DuelManager.second.clan;
        for(Player p:a.list)assert Math.abs(p.x-PhantomClanDuelsField.x(d))<=900&&!p.autoplay;
        for(Player p:pa.list)p.hp=10;run(3);assert PhantomCompanionManager.hits>0&&PhantomCompanionManager.foul==0&&DuelManager.surrendered==null&&!d.starts(DuelManager.first,DuelManager.second);
    }
    static void outcome(){
        quarrel();minutes(6);DuelManager.win(a);run(30);assert !d.holds(a.list.get(0))&&a.list.stream().allMatch(p->p.party==null)&&DuelManager.defeats==0;
        final var s=PhantomClanDuels.score(1,2);assert s.winner()==1&&s.rematch()==2&&PhantomGlobals.saved==1:s;assert PhantomRelations.log.contains("Beta0<Alpha0:DUEL_WIN")||PhantomRelations.log.stream().anyMatch(l->l.endsWith(":DUEL_WIN"));
        assert a.list.stream().filter(p->p.last==PhantomEvents.Drive.DONE||p.done).count()==5:"все вернулись на кач";
        assert PhantomChat.said.stream().anyMatch(l->l.contains("реванш")||l.contains("отыграемся")):PhantomChat.said;
        // Реванш: обид уже нет, а проигравшие зовут, и отказать нельзя.
        PhantomClanWars.grudge=0;Rnd.roll=99;PhantomChat.said.clear();minutes(100);assert PhantomChat.said.stream().anyMatch(l->l.contains("Alpha, реванш")):PhantomChat.said;
        // Ничья — права на реванш нет.
        quarrel();minutes(6);DuelManager.draw();run(30);assert PhantomClanDuels.score(1,2).winner()==0&&PhantomClanDuels.score(1,2).rematch()==0&&PhantomClanDuels.score(1,2).at()>0;
        // Mobius не завёл — счёта нет, пати расходятся.
        quarrel();DuelManager.broken=true;minutes(10);assert !d.holds(a.list.get(0))&&PhantomClanDuels.score(1,2).at()==0&&a.list.stream().allMatch(p->p.party==null);
    }
    static void crowd(){
        // Живых в игре нет — смотреть не идёт никто; есть — не больше четырнадцати, и болельщиков у клана не больше пяти.
        quarrel();for(int i=0;i<30;i++)hunter(i<8?a:null,"X"+i,Kind.WARRIOR,30);minutes(5);assert World.all.values().stream().noneMatch(p->d.watches(p));
        quarrel();for(int i=0;i<30;i++)hunter(i<8?a:null,"X"+i,Kind.WARRIOR,30);PhantomHunterManager.real=1;minutes(6);final var w=World.all.values().stream().filter(p->d.watches(p)).toList();assert w.size()==14&&w.stream().filter(p->p.clan==a).count()==5:w.size();
        assert w.stream().allMatch(p->p.party==null&&!p.duel&&!d.fights(p)&&d.holds(p))&&PhantomChat.near.size()>0;
        // Зеваку позвали — уходит, и после боя его на кач не гонят.
        final Player one=w.get(0);one.called=true;run(2);assert !d.watches(one)&&one.last==PhantomEvents.Drive.NONE;one.called=false;DuelManager.win(b);run(40);assert !one.done;
        assert w.get(1).done;
        // Наняли в караван или позвали на сцену — отпускает сразу: рейс ждёт возницу две минуты, а бой идёт пять.
        for(int i=0;i<2;i++){
            quarrel();for(int k=0;k<30;k++)hunter(k<8?a:null,"X"+k,Kind.WARRIOR,30);PhantomHunterManager.real=1;minutes(6);final Player hired=World.all.values().stream().filter(p->d.watches(p)).findFirst().orElseThrow();assert hired.last==PhantomEvents.Drive.FIGHTS;
            if(i==0)PhantomCaravan.on=hired;else PhantomHunterManager.booked=hired;run(2);assert !d.watches(hired)&&hired.last==PhantomEvents.Drive.NONE:i;PhantomCaravan.on=PhantomHunterManager.booked=null;DuelManager.win(b);run(40);assert !hired.done;
        }
    }
    static void living(){
        // «Я в деле» — место обещано, но без окна пати в бой не ставят.
        quarrel();man=live(a,Kind.WARRIOR,61);assert d.onClanChat(man,a,"я в деле")&&in(man)&&PhantomChat.replies.getLast().startsWith("красава"):PhantomChat.replies;
        minutes(5);assert PhantomCompat.asked.isEmpty():"к месту не пришёл — окна нет";minutes(3);assert DuelManager.started==1&&!man.duel&&DuelManager.first.party.list.size()==5&&!in(man):"не пришёл — вернулась пешка";
        // Пришёл, но окно не принял: звали не больше трёх раз, бьётся пешка.
        quarrel();man=live(a,Kind.WARRIOR,61);d.onClanChat(man,a,"+");man.x=PhantomClanDuelsField.x(d);minutes(8);assert PhantomCompat.asked.size()==3&&!man.duel&&DuelManager.started==1:PhantomCompat.asked;
        // Пришёл и принял.
        quarrel();man=live(a,Kind.WARRIOR,61);d.onClanChat(man,a,"i'm in");man.x=PhantomClanDuelsField.x(d);man.agrees=true;minutes(7);assert DuelManager.started==1&&man.duel&&man.party.list.size()==5&&man.party.list.get(0)!=man;
        // Ушёл с поля — выбыл, как побеждённый.
        man.x+=3000;run(2);assert man.state==Duel.DUELSTATE_DEAD;
        // Двое живых: один принял пати, второй не пришёл, и вернулся глава. Пати первого остаётся целой.
        quarrel();final Player late=live(a,Kind.WARRIOR,60);d.onClanChat(late,a,"я в деле");assert in(late)&&!a.list.get(0).equals(late);man=live(a,Kind.HEALER,60);d.onClanChat(man,a,"я в деле");man.x=PhantomClanDuelsField.x(d);man.agrees=true;minutes(8);
        assert DuelManager.started==1&&man.duel&&!late.duel&&a.list.get(0).duel&&man.party.list.size()==5:DuelManager.started;
        // Не пришёл соперник ведущего: пати переходит к новому, живой остаётся в ней и дерётся.
        quarrel();man=live(a,Kind.MAGE,61);d.onClanChat(man,a,"я в деле");man.x=PhantomClanDuelsField.x(d);man.agrees=true;b.list.get(0).away=true;minutes(8);
        assert DuelManager.started==1&&man.duel&&man.party.list.size()==4&&man.party.getLeader()!=a.list.get(0)&&a.list.get(0).party==null&&man.party.list.containsAll(List.of(man.party.getLeader())):DuelManager.started+" "+man.party;
        // Не пришёл соперник самого живого: он встаёт против другого, и ему об этом говорят.
        quarrel();man=live(a,Kind.MAGE,61);d.onClanChat(man,a,"я в деле");man.x=PhantomClanDuelsField.x(d);man.agrees=true;b.list.get(3).away=true;minutes(8);
        assert DuelManager.started==1&&man.duel&&man.party.list.size()==4&&PhantomChat.replies.getLast().contains("против другого"):PhantomChat.replies;
        // Встать не к кому — тоже говорят.
        quarrel();man=live(a,Kind.HEALER,60);d.onClanChat(man,a,"я в деле");man.x=PhantomClanDuelsField.x(d);man.agrees=true;b.list.get(2).away=true;minutes(8);
        assert DuelManager.started==1&&!man.duel&&man.party==null&&PhantomChat.replies.getLast().contains("другой ровни нет"):PhantomChat.replies;
        // Не дождались — говорят, кто дерётся вместо него.
        quarrel();man=live(a,Kind.WARRIOR,61);d.onClanChat(man,a,"я в деле");minutes(8);assert PhantomChat.replies.getLast().contains("не дождались"):PhantomChat.replies;
        // Ведущий вылетел, а живой с ним уже в пати: ведёт другая пешка, живой дерётся.
        quarrel();man=live(a,Kind.MAGE,61);d.onClanChat(man,a,"я в деле");man.x=PhantomClanDuelsField.x(d);man.agrees=true;b.list.get(1).away=true;minutes(5);assert man.party!=null&&DuelManager.started==0;final Player gone=man.party.getLeader();
        World.all.remove(gone.id);a.list.remove(gone);gone.party.list.remove(gone);gone.party=null;minutes(3);assert DuelManager.started==1&&man.duel&&!man.party.getLeader().living:DuelManager.started;
        // Окно от прежнего ведущего живой принял, когда ведёт уже другой: пати всё равно наша.
        quarrel();final Player second=live(a,Kind.WARRIOR,60);d.onClanChat(second,a,"я в деле");man=live(a,Kind.MAGE,61);d.onClanChat(man,a,"я в деле");final Player boss=a.list.get(0);assert in(second)&&in(man);
        man.x=second.x=PhantomClanDuelsField.x(d);second.agrees=true;boss.party=new Party();boss.party.list.addAll(List.of(boss,man));man.party=boss.party;minutes(8);assert DuelManager.started==1&&man.duel&&second.duel&&man.party==second.party:DuelManager.started+" "+man.duel+second.duel;
        // Бывшего ведущего за время дуэли позвал чужой живой: её конец эту пати не трогает.
        quarrel();run(20);final Player was=a.list.get(0);b.list.get(0).away=true;minutes(8);assert DuelManager.started==1&&!was.duel;final Player guest=new Player("Guest",Kind.MAGE,60,true);
        was.party=new Party();was.party.list.addAll(List.of(guest,was));guest.party=was.party;DuelManager.win(b);run(60);assert was.party!=null&&was.party==guest.party:"пати живого цела";
        // Не ровня, передумал, уже в составе.
        quarrel();man=live(a,Kind.WARRIOR,80);assert d.onClanChat(man,a,"я в деле")&&!in(man)&&PhantomChat.replies.getLast().contains("ровни");
        quarrel();man=live(a,Kind.HEALER,60);d.onClanChat(man,a,"я в деле");d.onClanChat(man,a,"я в деле");assert PhantomChat.replies.getLast().startsWith("ты уже");assert d.onClanChat(man,a,"я не приду")&&!in(man)&&a.list.stream().filter(p->in(p)).count()==5;
        // Зритель из чужого клана — просто зритель.
        quarrel();final Clan c=new Clan(3,"Gamma");ClanTable.all.put(3,c);man=live(c,Kind.WARRIOR,60);assert !d.onClanChat(man,c,"я в деле")&&!in(man);
    }
    static void calls(){
        world();man=live(a,Kind.ARCHER,61);assert !d.onClanChat(man,a,"привет Beta")&&!d.onClanChat(man,a,"вызываем Omega");
        assert d.onClanChat(man,a,"вызываем Beta")&&in(man)&&in(b.list.get(0)):PhantomChat.replies;
        // Позвал и не пришёл — дерутся без него и без его пары.
        minutes(8);assert DuelManager.started==1&&!man.duel&&DuelManager.first.party.list.size()==4&&DuelManager.second.party.list.size()==4:DuelManager.first.party.list;
        world();man=live(a,Kind.ARCHER,90);d.onClanChat(man,a,"вызываем Beta");assert !in(man)&&PhantomChat.replies.getLast().contains("пары по уровню");
        world();man=live(a,Kind.ARCHER,61);PhantomSiege.soon.add(1);d.onClanChat(man,a,"вызываем Beta");assert !in(man)&&PhantomChat.replies.getLast().contains("осада");
        // Согласие решают они: отказали — так и сказано, и второй раз сразу не зовут.
        world();man=live(a,Kind.ARCHER,61);Rnd.roll=99;d.onClanChat(man,a,"вызываем Beta");assert !in(man)&&PhantomChat.replies.getLast().contains("отказались");Rnd.roll=0;d.onClanChat(man,a,"вызываем Beta");assert !in(man)&&PhantomChat.replies.getLast().contains("недавно звали");
    }
    static void purses(long adena){for(Player p:hunters)p.adena=adena;}
    static void fares(){
        // Издалека едут за свои, один раз; кто рядом — даром. Ключ выключен — как раньше, с пустым кошельком.
        world();PhantomFares.on=true;PhantomFares.fare=5000;purses(10000);PhantomClanWars.grudge=10;minutes(21);assert in(a.list.get(0));minutes(6);assert DuelManager.started==1&&DuelManager.first.party.list.size()==5&&a.list.stream().allMatch(p->p.paid==5000&&p.adena==5000):a.list.get(0).paid;
        quarrel();PhantomFares.fare=5000;minutes(6);assert DuelManager.started==1&&a.list.get(0).paid==0;
        // На дорогу туда хватает, а оттуда нет — не зовут; у каждой стороны остались те, кому хватает, и поровну.
        world();PhantomFares.on=true;PhantomFares.fare=5000;purses(10000);a.list.get(0).adena=9999;PhantomClanWars.grudge=10;minutes(21);assert !in(a.list.get(0))&&a.list.stream().filter(p->in(p)).count()==4&&b.list.stream().filter(p->in(p)).count()==4;
        // Место выбирают то, куда доедут: до остальных ворот дорого. Не доехать никуда — и вызова нет.
        for(int i=0;i<8;i++){world();PhantomFares.on=true;PhantomFares.fare=50000;PhantomFares.giran=5000;purses(10000);PhantomClanWars.grudge=10;minutes(21);assert in(a.list.get(0))&&PhantomClanDuelsField.x(d)==76533;}
        world();PhantomFares.on=true;PhantomFares.fare=50000;purses(10000);PhantomClanWars.grudge=10;minutes(40);assert !d.holds(a.list.get(0))&&PhantomNews.said.isEmpty();
        man=live(a,Kind.ARCHER,61);d.onClanChat(man,a,"вызываем Beta");assert !in(man)&&PhantomChat.replies.getLast().contains("на гейткипера"):PhantomChat.replies;
        PhantomFares.fare=5000;d.onClanChat(man,a,"вызываем Beta");assert in(man);
        // Не доехать как раз сопернику живого — без него и не зовут, хотя остальные собрались бы.
        world();PhantomFares.on=true;PhantomFares.fare=5000;purses(10000);man=live(a,Kind.HEALER,60);b.list.get(2).adena=0;d.onClanChat(man,a,"вызываем Beta");assert !in(man)&&!d.holds(a.list.get(0))&&PhantomChat.replies.getLast().contains("на гейткипера"):PhantomChat.replies;
        // Деньги ушли, пока ждали: никуда не летит и не платит, не бегает за охотой автобоя, садится вместе с парой.
        world();PhantomFares.on=true;PhantomFares.fare=5000;purses(10000);PhantomClanWars.grudge=10;minutes(21);final Player broke=a.list.get(0);broke.adena=9000;broke.autoplay=true;minutes(8);
        assert broke.x==50000&&broke.adena==9000&&broke.autoplay&&broke.last==PhantomEvents.Drive.NONE&&!broke.done&&DuelManager.started==1&&DuelManager.first.party.list.size()==4:broke.x+" "+broke.adena;
        // Зевакам — тоже за свои: бедного не зовут, а обеднел по дороге — не ждут.
        world();PhantomFares.on=true;PhantomFares.fare=5000;for(int i=0;i<6;i++)hunter(null,"X"+i,Kind.WARRIOR,30);purses(10000);final Player x0=hunters.get(10),x1=hunters.get(11);x0.adena=9999;PhantomHunterManager.real=1;PhantomClanWars.grudge=10;minutes(21);run(200);
        for(int i=0;i<30&&!d.watches(x1);i++){assert !d.watches(x0);run(1);}assert d.watches(x1)&&!d.watches(x0);minutes(1);assert x1.paid==5000&&x0.paid==0&&x0.x==50000;
        world();PhantomFares.on=true;PhantomFares.fare=5000;for(int i=0;i<6;i++)hunter(null,"X"+i,Kind.WARRIOR,30);purses(10000);final Player x2=hunters.get(12),x3=hunters.get(13);x3.adena=9999;PhantomHunterManager.real=1;PhantomClanWars.grudge=10;minutes(21);
        for(int i=0;i<400&&!d.watches(x2);i++)d.control(hunters,Clock.now+=1000);assert d.watches(x2)&&!d.watches(x3);x2.adena=0;run(2);assert !d.watches(x2)&&x2.x==50000&&!x2.done;
    }
    static void trouble(){
        // Осада объявилась — отбой; ключ выключили — тоже.
        quarrel();PhantomSiege.soon.add(1);run(10);assert !d.holds(a.list.get(0));quarrel();PhantomHuntersConfig.HUNTER_CLAN_DUELS=false;run(10);assert !d.holds(a.list.get(0));
        // Один не дошёл — садится и его пара; осталось двое — отбой.
        quarrel();a.list.get(0).away=true;minutes(8);assert DuelManager.started==1&&DuelManager.first.party.list.size()==4&&DuelManager.second.party.list.size()==4;
        quarrel();for(int i=0;i<3;i++)a.list.get(i).away=true;minutes(8);assert DuelManager.started==0&&!d.holds(a.list.get(3));
        // Торгует в лавке или попал в чужую пати — его не дёргают, пара садится с ним.
        quarrel();a.list.get(1).store=true;b.list.get(3).party=new Party();minutes(8);assert a.list.get(1).x==50000&&b.list.get(3).x==50000&&DuelManager.started==1&&DuelManager.first.party.list.size()==3:DuelManager.started;
        // Обещал живому встречу или меняется с ним — дуэль его не забирает.
        quarrel();PhantomMeetings.who="Alpha1";PhantomTrade.who="Beta3";minutes(8);assert a.list.get(1).x==50000&&b.list.get(3).x==50000&&DuelManager.started==1&&DuelManager.first.party.list.size()==3;
        // Уже на месте, а живой открыл с ним обмен: дуэль обмен не рвёт.
        quarrel();run(225);assert a.list.get(1).x!=50000;PhantomTrade.who="Alpha1";minutes(5);assert DuelManager.started==1&&!a.list.get(1).duel&&DuelManager.first.party.list.size()==4;
        // Отсчёт сорвался — составы проверили и начали снова.
        quarrel();DuelManager.broken=true;minutes(5);assert DuelManager.started==0;DuelManager.broken=false;minutes(2);assert DuelManager.started==1;
        // Автоохота в бою выключена: удар по мобу выводит из дуэли.
        quarrel();minutes(6);a.list.get(0).autoplay=true;run(1);assert !a.list.get(0).autoplay;
        // Последний против троих сдаётся, если клан не военный.
        for(Style s:Style.values()){PhantomClanTrialModel.style=s;quarrel();minutes(6);final var side=DuelManager.first.party.list;final Player cap=DuelManager.first;for(Player p:side)if(p!=cap)p.state=Duel.DUELSTATE_DEAD;cap.hp=10;run(3);assert (DuelManager.surrendered==cap)==(s!=Style.WAR):s;}
        PhantomClanTrialModel.style=Style.RAID;
    }
}
class PhantomClanDuelsField {static int x(PhantomClanDuels d){try{var f=PhantomClanDuels.class.getDeclaredField("_bout");f.setAccessible(true);var b=f.get(d);var g=b.getClass().getDeclaredField("field");g.setAccessible(true);var v=g.get(b);var m=v.getClass().getDeclaredMethod("at");m.setAccessible(true);return ((Location)m.invoke(v)).getX();}catch(Exception e){throw new AssertionError(e);}}}
class ThreadPool {static void execute(Runnable r){r.run();}static void schedule(Runnable r,long t){r.run();}}
class Rnd {static int roll;static final Random r=new Random(3);static int get(int n){return n==100?roll:r.nextInt(n);}static int get(int a,int b){return a;}static boolean nextBoolean(){return r.nextBoolean();}}
class PhantomHuntersConfig {static boolean HUNTER_CLANS=true,HUNTER_CLAN_DUELS=true;static String HUNTERS_SELF_TEST="";}
class Location {final int x,y,z;Location(int a,int b,int c){x=a;y=b;z=c;}int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
enum ZoneId {PEACE}
class Duel {static final int DUELSTATE_NODUEL=0,DUELSTATE_DUELLING=1,DUELSTATE_DEAD=2,DUELSTATE_WINNER=3,DUELSTATE_INTERRUPTED=4;}
class AI {final Player p;AI(Player q){p=q;}void setIntentionActive(){}void setIntentionMoveTo(Location l){p.x=l.x;}}
class Player {
    static int ids=100;final int id=++ids;final String name;final Kind kind;final int level;final boolean living;Clan clan;Party party;int x,state;double hp=100;boolean duel,away,called,autoplay,agrees,done,store;PhantomEvents.Drive last;
    Player(String n,Kind k,int l,boolean v){name=n;kind=k;level=l;living=v;}public String toString(){return name;}
    long adena,paid;long getAdena(){return adena;}int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}Clan getClan(){return clan;}int getClanId(){return clan==null?0:clan.id;}Party getParty(){return party;}boolean isInParty(){return party!=null;}int getInstanceId(){return 0;}boolean isOnline(){return true;}boolean isDead(){return false;}boolean isTeleporting(){return false;}boolean isInStoreMode(){return store;}
    boolean isAutoPlaying(){return autoplay;}boolean isSitting(){return false;}void standUp(){}void sitDown(){}boolean isMoving(){return false;}void setRunning(){}boolean isInCombat(){return false;}boolean isCastingNow(){return false;}int getPvpFlag(){return 0;}boolean canDuel(){return !duel;}boolean isInDuel(){return duel;}int getDuelState(){return state;}boolean isInsideZone(ZoneId z){return false;}boolean isClanLeader(){return clan!=null&&clan.list.get(0)==this;}
    double getCurrentHp(){return hp;}double getMaxHp(){return 100;}double getCurrentMp(){return 100;}double getMaxMp(){return 100;}double calculateDistance2D(Location l){return Math.abs(x-l.x);}double calculateDistance2D(Player p){return Math.abs(x-p.x);}AI getAI(){return new AI(this);}void teleToLocation(Location l,boolean b){x=l.x;}void broadcastPacket(Object o){}
    void leaveParty(){final Party q=party;party=null;if(q!=null){q.list.remove(this);if(q.list.size()==1){q.list.get(0).party=null;q.list.clear();}}}
}
class Party {Player getLeader(){return list.get(0);}void setLeader(Player p){assert list.contains(p);list.remove(p);list.add(0,p);}final List<Player> list=new ArrayList<>();List<Player> getMembers(){return list;}}
enum PartyDistributionType {FINDERS_KEEPERS}
class ClanMember {final Player p;ClanMember(Player q){p=q;}Player getPlayer(){return p;}}
class Clan {final int id;final String name;final List<Player> list=new ArrayList<>();Clan(int i,String n){id=i;name=n;}int getId(){return id;}String getName(){return name;}List<Player> getOnlineMembers(int x){return List.copyOf(list);}List<ClanMember> getMembers(){return list.stream().map(ClanMember::new).toList();}}
class ClanTable {static final Map<Integer,Clan> all=new LinkedHashMap<>();static ClanTable getInstance(){return new ClanTable();}Clan getClan(int i){return all.get(i);}Collection<Clan> getClans(){return all.values();}}
class World {static final Map<Integer,Player> all=new LinkedHashMap<>();static Player getPlayer(int i){return all.get(i);}}
class GeoEngine {static GeoEngine getInstance(){return new GeoEngine();}int getHeight(int x,int y,int z){return z;}}
class GlobalVariablesManager {static final Map<String,String> map=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}String getString(String k,String d){return map.getOrDefault(k,d);}void set(String k,Object v){map.put(k,v.toString());}}
class PhantomGlobals {static int saved;static boolean save(String k){saved++;return true;}}
class DuelManager {
    static int started,defeats;static Player first,second,surrendered;static boolean broken,ending;static int endIn;static void reset(){started=defeats=0;first=second=surrendered=null;broken=ending=false;PhantomGlobals.saved=0;PhantomRelations.log.clear();PhantomChat.replies.clear();PhantomChat.near.clear();PhantomNews.said="";PhantomCompanionManager.hits=PhantomCompanionManager.foul=0;}
    static DuelManager getInstance(){return new DuelManager();}static List<Player> all(){final var l=new ArrayList<Player>(first.party.list);l.addAll(second.party.list);return l;}
    static void start(Player a,Player b){assert Check.d.starts(a,b)||broken;assert !Check.d.starts(b,a);if(broken)return;started++;first=a;second=b;for(Player p:all()){p.duel=true;p.state=1;}}
    static void end(){ending=true;endIn=5;}static void win(Clan c){for(Player p:all())p.state=p.clan==c?3:2;end();}static void draw(){end();}
    static void tick(){for(Player p:World.all.values())p.done|=p.last==PhantomEvents.Drive.DONE;if(ending&&--endIn==0){ending=false;for(Player p:all()){p.duel=false;p.state=0;}}}
    void onPlayerDefeat(Player p){defeats++;p.state=2;}void doSurrender(Player p){surrendered=p;}
}
class Siege {boolean isInProgress(){return false;}}
class SiegeManager {static SiegeManager getInstance(){return new SiegeManager();}Siege getSiege(int x,int y,int z){return null;}}
class AutoPlayTaskManager {static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void startAutoPlay(Player p){p.autoplay=true;}void stopAutoPlay(Player p){p.autoplay=false;}}
class SocialAction {SocialAction(int a,int b){}}
class PhantomTemplate {enum Role{HEALER,DAMAGE}final Kind k;PhantomTemplate(Kind x){k=x;}Role getRole(){return k==Kind.HEALER?Role.HEALER:Role.DAMAGE;}}
class PhantomEvents {enum Drive{NONE,FIGHTS,DONE}}
class PhantomCompat {static final List<Player> asked=new ArrayList<>();static boolean fieldDuels(){return true;}static void fieldDuel(Player a,Player b){DuelManager.start(a,b);}static boolean canMoveToTarget(GeoEngine g,int a,int b,int c,int d,int e,int f,int i){return true;}
    static boolean acceptPartyJoin(Player l,Player m,PartyDistributionType t){assert !m.living:"живого без окна";if(l.party==null){l.party=new Party();l.party.list.add(l);}l.party.list.add(m);m.party=l.party;return true;}
    static boolean askJoinParty(Player l,Player m){asked.add(m);if(m.agrees){if(l.party==null){l.party=new Party();l.party.list.add(l);}l.party.list.add(m);m.party=l.party;}return true;}}
class PhantomHunterClans {static PhantomHunterClans getInstance(){return new PhantomHunterClans();}int testClanId(){return 0;}static boolean isHunterClan(Clan c){return c!=null;}}
class PhantomClanFate {static final Set<Integer> closing=new HashSet<>();static boolean closing(Clan c){return closing.contains(c.id);}}
class PhantomSiege {static final Set<Integer> soon=new HashSet<>();static boolean soon(Clan c,long n){return soon.contains(c.id);}}
class PhantomSorties {static PhantomSorties getInstance(){return new PhantomSorties();}boolean out(Clan c){return false;}}
class PhantomClanPower {static boolean allied(Clan a,Clan b){return false;}}
class PhantomClanWars {static long war;static double grudge;static PhantomClanWars getInstance(){return new PhantomClanWars();}long warStart(int a,int b){return war;}static double grudges(List<Player> a,List<Player> b){return grudge/2;}static double patience(Clan a,Clan b){return 15;}}
class PhantomClanTemper {static boolean enabled(){return true;}}
class PhantomClanTrialModel {static Style style=Style.RAID;static Style style(int i){return style;}}
class PhantomRelations {static final List<String> log=new ArrayList<>();enum Kind{DUEL_WIN,DUEL_LOSS}static PhantomRelations getInstance(){return new PhantomRelations();}static boolean isHunter(Player p){return !p.living;}void record(Player a,Player b,Kind k){log.add(a+"<"+b+":"+k);}}
class PhantomCompanionManager {static int hits,foul;static boolean living(Player p){return p.living;}static void fight(Player a,Player b){hits++;if(a.clan==b.clan||b.state!=1)foul++;}}
class PhantomCaravan {static Player on;static boolean busy(Player p){return p==on;}}
class PhantomHunterManager {static int real;static boolean free;static Player booked;static boolean booked(Player p){return p==booked;}static PhantomHunterManager getInstance(){return new PhantomHunterManager();}int getRealPlayers(){return real;}boolean festive(Player p,long n){return free&&!p.living&&p.party==null&&!Check.d.holds(p);}static void runTo(Player p,Location l){p.x=l.x;}static boolean payTrip(Player p,Location l){final long price=PhantomFares.ticket(p,l);if(p.adena<price)return false;p.adena-=price;p.paid+=price;return true;}}
/** Билет в одну сторону — fare, обратно — столько же; к Гирану — свой, если задан. Рядом даром. */
class PhantomFares {static boolean on;static long fare,giran=-1;static boolean enabled(){return on;}static long ticket(Player p,Location l){return Math.abs(p.x-l.x)<=4000?0:giran>=0&&l.x==76533?giran:fare;}static boolean bothWays(Player p,Location l){return !on||p.adena>=ticket(p,l)*2;}}
class PhantomPartyRoster {static Kind kindOf(Player p){return p.kind;}}
class PhantomSupport {static boolean duelAct(Player p,long n){return false;}}
class PhantomTactics {static boolean kiteFrom(Player a,Player b,long n){return false;}}
class PhantomDuel {static Object attacker(Player p){return null;}}
class PhantomRaid {static PhantomRaid getInstance(){return new PhantomRaid();}String raidOf(Player p){return null;}}
class PhantomMeetings {static String who="";static boolean goes(String n,long t){return n.equals(who);}}
class PhantomTrade {static String who="";static PhantomTrade getInstance(){return new PhantomTrade();}boolean holds(Player p){return p.name.equals(who);}}
class PhantomNear {static boolean watched;static boolean watched(Location l,int r){return watched;}}
class PhantomNewYear {static Location arrival(int x,int y,int z,int i){return new Location(x-1200,y,z);}}
class PhantomClans {static PhantomClans getInstance(){return new PhantomClans();}boolean living(Player p){return p.living;}}
class PhantomNews {static String said="";static void post(String k,String t,String w,Player p){said+=t;}}
class PhantomSpeech {static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomSaid {static void invited(Player a,Player b){}}
class PhantomChat {static final List<String> said=new ArrayList<>(),near=new ArrayList<>();static final LinkedList<String> replies=new LinkedList<>();static PhantomChat getInstance(){return new PhantomChat();}String hunterShout(Player p,String s){said.add(s);return "";}void hunterSay(Player p,String s,String k){near.add(s);}void reply(Player a,Player b,String c,String s){replies.add(s);}void clanEvent(Player h,Player o,Clan c,String k,String w,String f,long g){}}
"""


BORDER = r"""
import java.util.*;
class Creature{Player owner;Creature(Player p){owner=p;}Player asPlayer(){return owner;}}
class Player extends Creature{int id;int state;Player(){super(null);}Player in(int d,int s){id=d;state=s;return this;}Player asPlayer(){return this;}boolean isInDuel(){return id!=0;}int getDuelId(){return id;}int getDuelState(){return state;}}
class Duel{static final int DUELSTATE_DUELLING=1;final boolean field;Duel(boolean f){field=f;}boolean isField(){return field;}}
class DuelManager{static final DuelManager one=new DuelManager();static int looked,removed;final Map<Integer,Duel> duels=new HashMap<>(Map.of(1,new Duel(true),2,new Duel(true),3,new Duel(false),4,new Duel(false)));static DuelManager getInstance(){looked++;return one;}Duel getDuel(int i){looked++;return duels.get(i);}void onRemoveFromParty(Player p){removed++;}
//CODE
}
public class Check{
static Player p(int d,int s){return new Player().in(d,s);}static void both(Player a,Player b,boolean no,String what){assert DuelManager.barred(a,b)==no:what;assert DuelManager.barred(b,a)==no:what+" обратно";assert DuelManager.barred(new Creature(a),b)==no&&DuelManager.barred(a,new Creature(b))==no&&DuelManager.barred(new Creature(b),new Creature(a))==no:what+", слуги";}
public static void main(String[] x){
 // Весь остальной мир: ничего не запрещено, и дуэль даже не ищут.
 final Player free=p(0,0),other=p(0,0);both(free,other,false,"обычный бой");assert !DuelManager.barred(null,free)&&!DuelManager.barred(free,null)&&!DuelManager.barred(new Creature(null),free)&&!DuelManager.barred(free,new Creature(null))&&!DuelManager.barred(p(1,1),new Creature(null))&&DuelManager.looked==0:"вне дуэлей — без поиска";
 final Player self=p(1,2);assert !DuelManager.barred(self,self)&&!DuelManager.barred(new Creature(self),self):"себя можно всегда";
 // Полевая дуэль: свои бьют и лечат своих, посторонние — никого.
 both(p(1,1),p(1,1),false,"участники");both(p(1,1),free,true,"зевака");both(p(1,1),p(2,1),true,"другая полевая");both(p(1,1),p(3,1),true,"обычная дуэль рядом");
 for(int s:new int[]{2,3,4}){assert DuelManager.barred(p(1,s),p(1,1)):"выбывший бьёт "+s;assert !DuelManager.barred(p(1,1),p(1,s)):s;both(p(1,s),free,true,"выбывший и зевака");}
 // Обычная дуэль живых — как было в Mobius.
 for(int s=1;s<5;s++){both(p(3,s),free,false,"обычная дуэль");both(p(3,s),p(3,1),false,"обычная дуэль");both(p(3,s),p(4,1),false,"две обычных");}
 both(p(9,1),free,false,"дуэли уже нет");
 DuelManager.one.onLogout(null);DuelManager.one.onLogout(free);DuelManager.one.onLogout(p(3,1));assert DuelManager.removed==0;DuelManager.one.onLogout(p(1,1));assert DuelManager.removed==1;
}}
"""

LEFT = r"""
import java.util.*;import java.util.concurrent.*;
enum Team{NONE,BLUE,RED}
class AI{void setIntentionActive(){}}class Status{boolean regen=true;void stopHpMpRegeneration(){regen=false;}void startHpMpRegeneration(){regen=true;}}
class Party{final List<Player> list=new ArrayList<>();List<Player> getMembers(){return list;}}
class Summon{boolean stopped;boolean isDead(){return false;}void abortAttack(){stopped=true;}void abortCast(){}AI getAI(){return new AI();}void setTarget(Object o){}}
class Player{static int ids;final int id=++ids;Party party;int duel,state;double hp=80;boolean starting=true,online=true,skills=true,dead;Team team=Team.NONE;final Status status=new Status();Summon pet;
 int getObjectId(){return id;}int getDuelId(){return duel;}boolean isInDuel(){return duel!=0;}int getDuelState(){return state;}void setDuelState(int s){state=s;}boolean isOnline(){return online;}boolean isDead(){return dead;}Party getParty(){return party;}Status getStatus(){return status;}AI getAI(){return new AI();}void setTarget(Object o){}void abortAttack(){}void abortCast(){}void disableAllSkills(){skills=false;}void enableAllSkills(){skills=true;}void sendPacket(Object o){}void broadcastUserInfo(){}void setTeam(Team t){team=t;}boolean hasSummon(){return pet!=null;}Summon getSummon(){return pet;}
 // Как в Player Mobius: умения и восстановление возвращает только побеждённому.
 void setInDuel(int d){if(d>0){duel=d;state=1;}else{if(state==2){skills=true;status.regen=true;}duel=0;state=0;}starting=false;}
}
class PlayerCondition{final Player p;final double hp;PlayerCondition(Player q){p=q;hp=q.hp;}void restoreCondition(){assert p.isInDuel():"здоровье — раньше, чем он снова уязвим";p.hp=hp;}}
class ActionFailed{static Object STATIC_PACKET;}class ExDuelEnd{static Object PARTY_DUEL;}enum SystemMessageId{THE_DUEL_HAS_ENDED_IN_A_TIE}class SystemMessage{SystemMessage(SystemMessageId i){}}
class DuelManager{static int removed;static DuelManager getInstance(){return new DuelManager();}void removeDuel(Duel d){removed++;}}
class Duel{static final int DUELSTATE_DUELLING=1,DUELSTATE_WINNER=3;boolean _field=true;final int _duelId=7;Player _playerA,_playerB;final List<Player> _sideA=new CopyOnWriteArrayList<>(),_sideB=new CopyOnWriteArrayList<>();final Map<Integer,PlayerCondition> _playerConditions=new ConcurrentHashMap<>();
//CODE
void quit(Player p){leave(p);}void end(){for(Player p:roster())letGo(p);}List<Player> side(Player p){return team(p);}
}
public class Check{
static Player[] a,b;static Duel d;static Player[] team(){final Party y=new Party();final Player[] t=new Player[3];for(int i=0;i<3;i++){t[i]=new Player();t[i].party=y;y.list.add(t[i]);}return t;}
static void ready(){a=team();b=team();d=new Duel();d._playerA=a[0];d._playerB=b[0];d._sideA.addAll(List.of(a));d._sideB.addAll(List.of(b));DuelManager.removed=0;}
static void fight(){ready();for(Player p:all()){d._playerConditions.put(p.id,new PlayerCondition(p));p.setInDuel(7);p.team=Team.BLUE;p.hp=5;}}
static List<Player> all(){final var l=new ArrayList<Player>(List.of(a));l.addAll(List.of(b));return l;}
static void out(Player p){p.skills=false;p.status.regen=false;p.hp=1;p.state=2;}
static void clean(Player p,String what){assert !p.starting&&p.duel==0&&p.state==0&&p.team==Team.NONE&&p.skills&&p.status.regen&&p.hp==80:what+" hp "+p.hp+" "+p.team+" "+p.skills+" "+p.starting;}
public static void main(String[] x){
 // Отсчёт: вышел из пати, вылетел или пати распалась — запрет дуэлей снят со всех, здоровье не тронуто.
 ready();assert d.isAssembled();a[1].party=null;a[0].party.list.remove(a[1]);assert !d.isAssembled();ready();b[2].online=false;assert !d.isAssembled();ready();b[0].party=null;assert !d.isAssembled();ready();a[2].duel=9;assert !d.isAssembled();
 ready();a[1].hp=33;d.callOff();a[1].hp=80;for(Player p:all())clean(p,"сорванный отсчёт");assert DuelManager.removed==1&&d._playerA==null;
 ready();a[2].duel=9;a[2].state=1;d.callOff();assert a[2].duel==9&&a[2].state==1:"чужую дуэль не трогать";
 // Бой: вышел рядовой — чист он один, дуэль идёт; его слуга остановлен.
 fight();a[1].pet=new Summon();out(a[1]);d.quit(a[1]);clean(a[1],"вышел из пати");assert a[1].pet.stopped&&a[0].duel==7&&d.side(a[0]).size()==2&&b[0].state==1&&DuelManager.removed==0;
 // Вышел последний, кто стоял, — сторона проиграла, а не тянет до конца времени.
 fight();out(a[0]);out(a[1]);d.quit(a[2]);clean(a[2],"последний");for(Player p:b)assert p.state==3;d.end();for(Player p:all())clean(p,"конец");
 // Ушёл ведущий — дуэли нет, чисты все.
 fight();out(b[1]);d.quit(b[0]);for(Player p:all())clean(p,"ушёл ведущий");assert DuelManager.removed==1;
 // Выбывший из победившей стороны числится победителем: Mobius умений ему не вернул бы.
 fight();out(a[1]);for(Player p:a)p.state=3;for(Player p:b)out(p);d.end();for(Player p:all())clean(p,"победа");
 // Лежащего здоровьем не поднимают.
 fight();a[1].dead=true;a[1].hp=0;d.end();assert a[1].hp==0&&a[1].duel==0&&a[1].team==Team.NONE;
 // Обычная дуэль: сторона — это пати, как в Mobius.
 ready();d._field=false;assert d.side(a[1])==a[0].party.list;
}}
"""


if __name__ == "__main__":
    unittest.main()
