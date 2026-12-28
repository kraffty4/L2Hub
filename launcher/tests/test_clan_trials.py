# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Испытания клана. Настоящий код модуля (PhantomClanTrialModel, PhantomClanTrials), мир, база и чат — заглушки."""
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


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


def pair(model, bridge):
    """Правила и мост в одном файле: мост наследует правила и так видит их вложенные типы без import. Время — ручное."""
    rules = body(source(model)).replace(f"final class Phantom{model}", f"class Phantom{model}").replace(f"\tprivate Phantom{model}()", f"\tPhantom{model}()")
    code = body(source(bridge)).replace(f"final class Phantom{bridge}\n{{", f"class Phantom{bridge} extends Phantom{model}\n{{\n\tstatic String tr(String text) {{return text;}}")
    return rules + code.replace(f"\tprivate Phantom{bridge}()", f"\tPhantom{bridge}()").replace("System.currentTimeMillis()", "Clock.now")


class ClanTrialsTest(unittest.TestCase):
    def test_wiring(self):
        clans = (CORE / "PhantomHunterClans.java").read_text(encoding="utf8")
        # Друзей, новичков в академию и самопроверку испытание не трогает, прошедшему место обещано.
        self.assertIn("if (yes && !friend && !force && !juniors && PhantomClanTrials.getInstance().begin(clan, leader, other))", clans)
        self.assertLess(clans.index("PhantomClanTrials.getInstance().begin("), clans.index("return finishRecruit("))
        self.assertIn("if (!passed && sated(clan))", clans)
        self.assertLess(clans.index("if (friend || passed)"), clans.index("else if (invite && PhantomClanTrials.enabled())"))
        self.assertLess(clans.index("PhantomClanTrials.getInstance().onWhisper("), clans.index("if (!isAsk(text))"))
        self.assertIn('return "clan trial";', (CORE / "PhantomClanPower.java").read_text(encoding="utf8"))
        for name, count in (("Stores", 3), ("Market", 2), ("Trade", 1)):
            self.assertEqual((CORE / f"Phantom{name}.java").read_text(encoding="utf8").count("PhantomClanTrials.getInstance().onDeal("), count, name)
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            patch = (ROOT / "patches" / cid / "0688-private-store-deals.patch").read_text(encoding="utf8")
            for call in ("_items, adena - player.getAdena());", "java.util.List.of(_items), player.getAdena() - adena);"):
                self.assertIn("PhantomStores.onPrivateDeal(player, storePlayer, " + call, patch, cid)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "clantrials"]
        self.assertEqual((switch["key"], switch["chronicles"]), ("HunterClanTrials", ["ct26_highfive"]))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterClanTrials = False\n", ini)
        self.assertIn("\nHunterClanTrialHours = 6\n", ini)

    def test_brain_words(self):
        run = {"kind": "hunt", "state": "run", "done": 3, "goal": 30, "reason": "none"}
        self.assertIn("3 из 30", brain.trial_fact(run))
        self.assertIn("не успел в срок", brain.trial_fact(dict(run, state="refused", reason="time")))
        self.assertIn("стал врагом", brain.trial_fact(dict(run, state="refused", reason="enemy")))
        self.assertIn("прошёл", brain.trial_fact(dict(run, state="passed")))
        self.assertIn("отказался", brain.trial_fact(dict(run, state="cancelled")))
        for junk in (None, "", 5, {}, dict(run, kind="?"), dict(run, goal=0), dict(run, done="3"), dict(run, state="accepted")):
            self.assertEqual(brain.trial_fact(junk), "")

    def test_rules(self):
        run_java(self, CHECK + STUBS + pair("ClanTrialModel", "ClanTrials"))


CHECK = r"""
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Clock {static long now=1_800_000_000_000L;static void hours(double h){now+=(long)(h*3600000);}}
class Check extends PhantomClanTrialModel {
    static PhantomClanTrials trials;static Clan clan;static Player boss,mate;static int ids=100;
    static final long H=3600000;
    /** Клан нужного стиля: стиль зависит только от id. */
    static Clan clan(Style style){
        for(int id=ids++;;id=ids++)if(PhantomClanTrialModel.style(id)==style){
            clan=new Clan(id,"Clan"+id);ClanTable.all.put(id,clan);
            boss=member(clan,40);mate=member(clan,42);clan.leader=new ClanMember(boss);return clan;}
    }
    static Player member(Clan c,int level){final Player p=player(true,level);p.clan=c;c.list.add(new ClanMember(p));return p;}
    static Player player(boolean bot,int level){final Player p=new Player(ids++,bot,level);World.all.put(p.id,p);return p;}
    static Trial of(Player p){return PhantomClanTrialModel.decode((String)GlobalVariablesManager.vars.get("L2HubClanTrial_"+p.id));}
    static void tick(double hours){for(double left=hours*60;left>0;left--){Clock.now+=60000;trials.control(Clock.now);}}
    static PhantomClanTrials restart(){GlobalVariablesManager.vars.clear();GlobalVariablesManager.vars.putAll(PhantomGlobals.base);Containers.death=null;Containers.skill=null;trials=new PhantomClanTrials();trials.control(Clock.now);return trials;}
    /** Моб с уроном: игрок, сколько, игрок, сколько… */
    static void kill(Attackable mob,Object... damage){
        for(int i=0;i<damage.length;i+=2)mob.aggro.put((Creature)damage[i],new AggroInfo((Creature)damage[i],((Number)damage[i+1]).longValue()));
        Containers.death.accept(new OnCreatureDeath((Creature)damage[0],mob));
    }
    static void heal(Player who,Player whom,double before,double after,boolean revive){
        whom.hp=before;whom.dead=revive;Containers.skill.accept(new OnCreatureSkillUse(who,new Skill(revive),whom));
        whom.hp=after;whom.dead=false;ThreadPool.later();
    }
    static void party(Player... all){final Party p=new Party(List.of(all));for(var x:all)x.party=p;}
    static void model(){
        final Means all=new Means(false,true,true,true),pawn=new Means(true,true,true,true),none=new Means(false,false,false,false);
        for(Style style:Style.values())for(Role role:Role.values())for(int level:new int[]{1,19,40,76,85})for(Means means:List.of(all,pawn,none)){
            final Task task=choose(style,role,level,means,1);
            assert task.goal()>0:task;
            // Пешку на рейд и в лавки не шлют; чего в мире нет, того не требуют.
            if(means!=all)assert task.kind()!=Kind.RAID&&task.kind()!=Kind.DEAL:task;
            if(means==none)assert task.kind()==Kind.HUNT:task;
        }
        assert choose(Style.RAID,Role.TANK,40,all,1).kind()==Kind.RAID&&choose(Style.RAID,Role.TANK,19,all,1).kind()!=Kind.RAID;
        assert choose(Style.WAR,Role.HEALER,40,all,1).kind()==Kind.SUPPORT&&choose(Style.WAR,Role.DAMAGE,40,all,1).kind()==Kind.HUNT;
        assert choose(Style.WAR,Role.BUFFER,40,pawn,1).kind()==Kind.TOGETHER&&choose(Style.FRIENDS,Role.DAMAGE,40,all,1).kind()==Kind.TOGETHER;
        assert choose(Style.WAR,Role.TANK,40,all,1).goal()<choose(Style.WAR,Role.DAMAGE,40,all,1).goal();
        assert choose(Style.TRADE,Role.DAMAGE,40,all,3).goal()==3*choose(Style.TRADE,Role.DAMAGE,40,all,1).goal();
        final Trial one=new Trial(7,"Rain","Pine",Style.WAR,Kind.DEAL,40,300,10,5*H,2,State.RUN,Reason.NONE,9,"5,57");
        assert one.equals(PhantomClanTrialModel.decode(PhantomClanTrialModel.encode(one)));
        final String good=PhantomClanTrialModel.encode(one);
        for(String bad:new String[]{null,"","x",good+";1",good.replace("DEAL","NOPE"),good.replaceFirst("7;","0;"),good.replace(";300;",";0;"),good.replace(";300;",";q;")})
            assert PhantomClanTrialModel.decode(bad)==null:bad;
        // Повтор: после срока ждать дольше с каждой попыткой, после отмены — час, враг и чужой клан срока не дают.
        final Function<Trial,Long> wait=t->PhantomClanTrialModel.retryAt(t)-t.at();
        assert wait.apply(one.to(State.REFUSED,Reason.TIME,9))==12*H&&wait.apply(one.to(State.CANCELLED,Reason.NONE,9))==H&&wait.apply(one.to(State.REFUSED,Reason.ENEMY,9))==0;
    }
    public static void main(String[] args){
        Logger.getLogger("PhantomClanTrials").setLevel(Level.OFF);
        model();
        trials=new PhantomClanTrials();
        clan(Style.WAR);
        final Player pine=player(true,40);
        // Ключ выключен: клан набирает как раньше.
        trials.control(Clock.now);
        assert !trials.begin(clan,boss,pine)&&!trials.passed(pine,clan)&&!trials.pending(clan,pine)&&GlobalVariablesManager.vars.isEmpty()&&Containers.death==null;
        PhantomHuntersConfig.HUNTER_CLAN_TRIALS=true;
        trials.control(Clock.now);

        // Пешка: считается только моб своего уровня и своими руками; урон слуги — хозяина.
        assert trials.begin(clan,boss,pine)&&of(pine).kind()==Kind.HUNT&&of(pine).goal()==45;
        kill(new Attackable(40),pine,40,mate,60);
        kill(new Attackable(35),pine,100);
        kill(new Attackable(40),mate,100);
        assert of(pine).done()==0:"чужими руками";
        kill(new Attackable(36),pine,50,mate,50);
        kill(new Attackable(40),new Summon(pine),100);
        assert of(pine).done()==2;
        // Испытание идёт — второй раз не начинается и в другом клане тоже.
        final Clan first=clan;final Player firstBoss=boss,firstMate=mate;
        clan(Style.WAR);assert trials.begin(clan,boss,pine)&&of(pine).clan()==first.id;
        // Рестарт и другой глава: счёт цел.
        tick(0.1);restart();
        first.leader=new ClanMember(firstMate);
        assert of(pine).done()==2;
        for(int i=0;i<43;i++)kill(new Attackable(41),pine,100);
        assert of(pine).state()==State.PASSED&&trials.passed(pine,first)&&!trials.passed(pine,clan);
        // Главы нет — место ждёт; пришёл — принял.
        firstMate.online=false;tick(1);assert of(pine).state()==State.PASSED&&of(pine).reason()==Reason.LEADER_AWAY&&pine.clan==null;
        firstMate.online=true;tick(0.05);assert of(pine).state()==State.ACCEPTED&&pine.clan==first;

        // Не больше трёх пешек разом: четвёртую клан пока не берёт, но и мимо испытания не принимает.
        clan(Style.WAR);
        for(int i=0;i<4;i++)assert trials.begin(clan,boss,player(true,40));
        assert GlobalVariablesManager.vars.values().stream().filter(v->String.valueOf(v).startsWith(clan.id+";")).count()==3;

        // Живой: срок идёт только в игре и при включённом ключе.
        clan(Style.WAR);
        final Player rain=player(false,40);
        var answer=trials.decide(boss,rain,clan);
        assert !answer.accept()&&answer.why().startsWith("trial given")&&answer.fallback().contains("45"):answer;
        assert rain.lines.get(0).contains("осталось 6 ч"):rain.lines;
        tick(2);World.all.remove(rain.id);tick(20);World.all.put(rain.id,rain);
        rain.shop=true;tick(20);rain.shop=false;
        PhantomHuntersConfig.HUNTER_CLAN_TRIALS=false;tick(20);PhantomHuntersConfig.HUNTER_CLAN_TRIALS=true;trials.control(Clock.now);
        assert of(rain).state()==State.RUN&&Math.abs(of(rain).left()-4*H)<200000:of(rain).left()/60000;
        for(int i=0;i<12;i++)kill(new Attackable(41),rain,100);
        assert rain.last().contains("12 из 45"):"четверть пути — сказать: "+rain.lines;
        assert trials.decide(boss,rain,clan).why().equals("on trial")&&of(rain).done()==12;
        final Player other=player(false,40);
        assert trials.command(other,false).contains("нет");
        rain.lines.clear();PhantomChat.said.clear();
        tick(5);
        assert of(rain).state()==State.REFUSED&&of(rain).reason()==Reason.TIME;
        assert rain.last().contains("срок вышел, сделано 12 из 45")&&rain.last().contains("6 ч"):rain.lines;
        assert PhantomChat.said.contains("время вышло, не успел ты. потом дам ещё попытку"):PhantomChat.said;
        // Повтор — не сразу, потом вторая попытка с нуля. Сам клан его мимо испытания не зовёт.
        assert trials.decide(boss,rain,clan).why().equals("trial retry later")&&of(rain).attempt()==1&&trials.pending(clan,rain);
        Clock.hours(6);
        assert trials.decide(boss,rain,clan).why().startsWith("trial given")&&of(rain).attempt()==2&&of(rain).done()==0;
        // Отмена шёпотом; без слова «испытание» это обычный разговор.
        assert !trials.onWhisper(rain,boss,clan,"отмени")&&!trials.onWhisper(rain,boss,new Clan(1,"x"),"отмени испытание");
        assert trials.onWhisper(rain,mate,clan,"как там моё испытание?")&&of(rain).state()==State.RUN;
        for(String keep:List.of("не отменяй испытание","я не буду бросать испытание","как отменить испытание?","don't cancel my trial"))assert trials.onWhisper(rain,mate,clan,keep)&&of(rain).state()==State.RUN:keep;
        assert trials.onWhisper(rain,mate,clan,"отмени испытание")&&of(rain).state()==State.CANCELLED&&String.valueOf(PhantomGlobals.base.get("L2HubClanTrial_"+rain.id)).contains("CANCELLED")&&rain.last().contains("отменено"):rain.lines;
        assert !trials.cancel(rain);
        Clock.hours(1.1);trials.decide(boss,rain,clan);
        // Враг соклановца — отказ с этой причиной.
        PhantomRelations.enemies.add(rain);tick(0.05);PhantomRelations.enemies.clear();
        assert of(rain).reason()==Reason.ENEMY&&rain.last().contains("враг");
        // Прошёл: три окна и дальше по просьбе; штраф называется.
        trials.decide(boss,rain,clan);
        rain.penalty=Clock.now+H;
        for(int i=0;i<45;i++)kill(new Attackable(41),rain,100);
        tick(0.1);assert of(rain).reason()==Reason.PENALTY&&rain.last().contains("штраф")&&PhantomCompat.asked==0;
        tick(2);assert PhantomCompat.asked==3:PhantomCompat.asked;
        rain.clan=clan;tick(0.05);assert of(rain).state()==State.ACCEPTED;
        rain.clan=null;
        // Вступил в другой клан; клан распущен, а его id достался новому.
        trials.decide(boss,rain,clan);assert of(rain).attempt()==1;
        rain.clan=first;tick(0.05);assert of(rain).reason()==Reason.OTHER_CLAN;rain.clan=null;
        trials.decide(boss,rain,clan);
        // Клан расходится: испытание кончается, выполненное тоже не ведёт внутрь.
        for(int i=0;i<45;i++)kill(new Attackable(41),rain,100);PhantomClanFate.closing=true;final int asked=PhantomCompat.asked;tick(1);
        assert of(rain).reason()==Reason.CLAN_GONE&&PhantomCompat.asked==asked;PhantomClanFate.closing=false;trials.decide(boss,rain,clan);assert of(rain).state()==State.RUN;
        ClanTable.all.put(clan.id,new Clan(clan.id,"Newborn"));tick(0.05);
        assert of(rain).reason()==Reason.CLAN_GONE&&rain.last().contains("больше нет"):rain.lines;
        // Перенумерованный персонаж чужое испытание не наследует.
        final Player twin=new Player(rain.id,false,40);twin.name="Twin";assert !trials.pending(clan,twin)&&trials.command(twin,false).contains("нет");

        support();together();raid();deal();
        // База не приняла — запись дойдёт со следующей минутой.
        clan(Style.WAR);final Player last=player(true,40);
        PhantomGlobals.broken=true;trials.begin(clan,boss,last);
        assert !PhantomGlobals.base.containsKey("L2HubClanTrial_"+last.id);
        PhantomGlobals.broken=false;World.all.remove(last.id);tick(0.1);assert PhantomGlobals.base.containsKey("L2HubClanTrial_"+last.id);
        // Месяц не видно — запись убирается.
        World.all.remove(last.id);Clock.hours(24*31);trials.control(Clock.now);
        assert !PhantomGlobals.base.containsKey("L2HubClanTrial_"+last.id);
        final var sb=new StringBuilder();
        clan(Style.WAR);final Player snow=player(false,40);trials.decide(boss,snow,clan);
        trials.json(sb,firstBoss,snow);assert sb.isEmpty():"чужому клану это не известно";
        trials.json(sb,boss,snow);
        assert sb.toString().equals("\"clantrial\":{\"kind\":\"hunt\",\"state\":\"run\",\"done\":0,\"goal\":45,\"reason\":\"none\"},"):sb;
    }
    static void support(){
        clan(Style.WAR);final Player doc=player(false,40),hurt=player(true,40);PhantomHunterStrategy.role="хил";
        trials.decide(boss,doc,clan);PhantomHunterStrategy.role="мили";
        assert of(doc).kind()==Kind.SUPPORT;
        hurt.fight=false;heal(doc,hurt,300,600,false);hurt.fight=true;
        heal(doc,hurt,900,1000,false);heal(doc,doc,300,600,false);heal(doc,hurt,300,300,false);
        assert of(doc).done()==0:of(doc);
        heal(doc,hurt,300,600,false);heal(doc,hurt,300,600,false);
        assert of(doc).done()==1:"подряд не спамят";
        Clock.now+=3000;heal(doc,hurt,0,300,true);
        assert of(doc).done()==6;
    }
    static void together(){
        clan(Style.FRIENDS);final Player pal=player(true,40),alien=player(true,40);
        // Пешке пати находит клан, раз в десять минут.
        PhantomHunterParty.asked=0;trials.begin(clan,boss,pal);assert of(pal).kind()==Kind.TOGETHER;
        tick(0.3);assert PhantomHunterParty.asked==2:PhantomHunterParty.asked;
        // Занятых не трогают: ни кандидата с ивента, ни соклановца с осады.
        Busy.all.add(pal);tick(0.5);Busy.all.clear();Busy.all.addAll(List.of(boss,mate));tick(0.5);assert PhantomHunterParty.asked==2:PhantomHunterParty.asked;
        Busy.all.clear();tick(0.2);assert PhantomHunterParty.asked>2:PhantomHunterParty.asked;
        party(pal,alien);kill(new Attackable(40),pal,100);
        party(pal,mate);kill(new Attackable(40),mate,100);
        mate.far=5000;kill(new Attackable(40),pal,100);mate.far=0;
        kill(new Attackable(30),pal,100);
        assert of(pal).done()==0:of(pal);
        kill(new Attackable(40),mate,99,pal,1);assert of(pal).done()==1;
    }
    static void raid(){
        clan(Style.RAID);final Player hero=player(false,40);
        final Attackable alive=new Attackable(41);PhantomCompat.spawns.put(1,new Spawn(alive));
        trials.decide(boss,hero,clan);assert of(hero).kind()==Kind.RAID;
        kill(new Attackable(41),hero,100);
        final Attackable minion=new Attackable(41);minion.raid=minion.minion=true;kill(minion,hero,100);
        final Attackable low=new Attackable(27);low.raid=true;kill(low,hero,100);
        final Attackable crowd=new Attackable(41);crowd.raid=true;kill(crowd,mate,98,hero,2);
        assert of(hero).state()==State.RUN:"зритель";
        final Attackable real=new Attackable(41);real.raid=true;kill(real,mate,97,hero,3);
        assert of(hero).state()==State.PASSED;
        PhantomCompat.spawns.clear();
        final Player late=player(false,40);trials.decide(boss,late,clan);assert of(late).kind()==Kind.HUNT:"боссов нет — рейд не требуют";
    }
    static void deal(){
        clan(Style.TRADE);final Player rich=player(false,40);
        trials.decide(boss,rich,clan);final long goal=of(rich).goal();assert of(rich).kind()==Kind.DEAL&&goal==450000;
        trials.onDeal(rich,5,goal*10);trials.onDeal(rich,5,goal*10);
        assert of(rich).done()==goal/3:"вещь туда-обратно";
        trials.onDeal(rich,6,goal*10);assert of(rich).state()==State.RUN;
        trials.onDeal(rich,7,goal*10);assert of(rich).state()==State.PASSED;
    }
}
"""

STUBS = r"""
class WorldObject {int far;boolean isMonster(){return false;}Player asPlayer(){return null;}}
class Creature extends WorldObject {
    int level;boolean raid,minion;double hp=1000;boolean dead,fight;
    int getLevel(){return level;}boolean isRaid(){return raid;}boolean isRaidMinion(){return minion;}boolean isDead(){return dead;}
    double getCurrentHp(){return hp;}int getMaxHp(){return 1000;}boolean isInCombat(){return fight;}
    double calculateDistance2D(WorldObject o){return Math.abs(far-o.far);}
}
class Npc extends Creature {}
class Attackable extends Npc {
    final Map<Creature,AggroInfo> aggro=new LinkedHashMap<>();
    Attackable(int l){level=l;}@Override boolean isMonster(){return true;}Map<Creature,AggroInfo> getAggroList(){return aggro;}
}
class Summon extends Creature {final Player owner;Summon(Player p){owner=p;}@Override Player asPlayer(){return owner;}}
record AggroInfo(Creature getAttacker,long getDamage){}
record Spawn(Npc getLastSpawn){}
record Skill(boolean revive){boolean hasEffectType(EffectType t){return revive==(t==EffectType.RESURRECTION);}int getHitTime(){return 100;}}
enum EffectType {HEAL,RESURRECTION}
enum EventType {ON_CREATURE_DEATH,ON_CREATURE_SKILL_USE}
record OnCreatureDeath(Creature getAttacker,Creature getTarget){}
record OnCreatureSkillUse(Creature getCaster,Skill getSkill,Player target){}
class ConsumerEventListener {
    @SuppressWarnings("unchecked") <T> ConsumerEventListener(Object where,EventType type,Consumer<T> call,Object owner){
        if(type==EventType.ON_CREATURE_DEATH)Containers.death=(Consumer<OnCreatureDeath>)(Object)call;else Containers.skill=(Consumer<OnCreatureSkillUse>)(Object)call;}
}
class Containers {
    static Consumer<OnCreatureDeath> death;static Consumer<OnCreatureSkillUse> skill;
    static Containers Global(){return new Containers();}void addListener(ConsumerEventListener l){}
}
class Player extends Creature {
    final int id;final boolean bot;String name;Clan clan;boolean online=true,shop;long penalty;Party party;final List<String> lines=new ArrayList<>();
    Player(int i,boolean b,int l){id=i;bot=b;level=l;name=(b?"Bot":"Man")+i;}
    @Override Player asPlayer(){return this;}int getObjectId(){return id;}String getName(){return name;}Clan getClan(){return clan;}int getClanId(){return clan==null?0:clan.id;}
    boolean isOnline(){return online;}boolean isInOfflineMode(){return shop||bot;}boolean event;boolean isInOlympiadMode(){return false;}boolean isOnEvent(){return event;}boolean isInStoreMode(){return false;}boolean isProcessingRequest(){return false;}long getClanJoinExpiryTime(){return penalty;}
    boolean isInParty(){return party!=null;}Party getParty(){return party;}void sendMessage(String s){lines.add(s);}String last(){return lines.get(lines.size()-1);}
}
record Party(List<Player> getMembers){}
record ClanMember(Player getPlayer){}
class Clan {
    final int id;final String name;ClanMember leader;final List<ClanMember> list=new ArrayList<>();
    Clan(int i,String n){id=i;name=n;}int getId(){return id;}String getName(){return name;}ClanMember getLeader(){return leader;}List<ClanMember> getMembers(){return list;}
    boolean checkClanJoinCondition(Player a,Player b,int unit){return true;}
}
class ClanTable {static final Map<Integer,Clan> all=new HashMap<>();static ClanTable getInstance(){return new ClanTable();}Clan getClan(int id){return all.get(id);}}
class World {static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class GlobalVariablesManager {
    static final Map<String,Object> vars=new ConcurrentHashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
    Map<String,Object> getSet(){return vars;}void set(String k,Object v){vars.put(k,v);}void remove(String k){vars.remove(k);}
}
class PhantomGlobals {
    static final Map<String,Object> base=new HashMap<>();static boolean broken;
    static boolean save(String... names){
        if(broken)return false;
        for(String n:names)if(GlobalVariablesManager.vars.containsKey(n))base.put(n,GlobalVariablesManager.vars.get(n));else base.remove(n);
        return true;}
}
class ThreadPool {
    static final List<Runnable> jobs=new ArrayList<>();static void execute(Runnable r){r.run();}static void schedule(Runnable r,long after){jobs.add(r);}
    static void later(){final var all=List.copyOf(jobs);jobs.clear();all.forEach(Runnable::run);}
}
class PhantomHuntersConfig {static boolean HUNTER_CLANS=true,HUNTER_CLAN_TRIALS,HUNTER_PARTIES=true;static int HUNTER_CLAN_TRIAL_HOURS=6;}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.bot;}static boolean ownerAway(Player p){return p.isInOfflineMode()&&!p.bot;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();}Object getTemplate(String name){return name.startsWith("Bot")?name:null;}}
class PhantomRelations {static final Set<Player> enemies=new HashSet<>();static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return enemies.contains(b);}}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();}static String describe(Player p){return p.name;}boolean isHunting(Player p){return true;}}
class Busy {static final Set<Player> all=new HashSet<>();}
class PhantomEvents {static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return Busy.all.contains(p);}}
class PhantomOlympiad {static PhantomOlympiad getInstance(){return new PhantomOlympiad();}boolean isBusy(Player p){return false;}}
class PhantomRaid {static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;}}
class PhantomTrade {static PhantomTrade getInstance(){return new PhantomTrade();}boolean holds(Player p){return false;}}
class PhantomConsta {static boolean due(String n,long now){return false;}}
class PhantomHunterParty {static int asked;static PhantomHunterParty getInstance(){return new PhantomHunterParty();}String ask(Player a,Player b,boolean force,long now){asked++;return "занят";}boolean hasRoom(Player p){return true;}}
class PhantomClanFate {static boolean closing;static boolean closing(Clan c){return closing;}}
class PhantomHunterClans {
    record Answer(boolean accept,String why,String what,String fallback){}
    static PhantomHunterClans getInstance(){return new PhantomHunterClans();}static boolean isHunterClan(Clan c){return c!=null;}
    boolean join(Clan c,Player leader,Player who,boolean friend){who.clan=c;return true;}
}
class PhantomCompat {
    static int asked;static final Map<Integer,Spawn> spawns=new HashMap<>();
    static boolean askJoinClan(Player a,Player b){asked++;return true;}static Map<Integer,Spawn> raidSpawns(){return spawns;}
    static List<WorldObject> skillTargets(OnCreatureSkillUse e){return List.of(e.target());}
}
class PhantomStores {static boolean any(){return true;}}
class PhantomMarket {static double rateFactor(){return 1;}}
class PhantomHunterStrategy {static String role="мили";static String role(Player p){return role;}}
class PhantomSpeech {static String format(String s,Object... a){return String.format(s,a);}}
class FakePlayerBrain {static StringBuilder field(StringBuilder sb,String k,String v){return sb.append(k).append(v);}}
class PhantomChat {
    static final List<String> said=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}
    void hunterEvent(Player h,Player p,String kind,String what,String line,long gap,boolean whisper){assert whisper&&!p.bot&&!line.isBlank();said.add(line);}
}
"""


if __name__ == "__main__":
    unittest.main()
