# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Клановые вылазки. Настоящий код модуля (PhantomSortieModel, PhantomSorties), мир, пати и драка — заглушки."""
import json
import unittest

try:
    from .test_clan_life import pack
    from .test_clan_trials import CORE, ROOT, pair
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_clan_life import pack
    from test_clan_trials import CORE, ROOT, pair
    from test_hunter_market_chat import run_java


class ClanSortiesTest(unittest.TestCase):
    def test_wiring(self):
        read = lambda name: (CORE / f"Phantom{name}.java").read_text(encoding="utf8")
        wars = read("ClanWars")
        self.assertEqual(wars.count("PhantomSorties.getInstance().onContact("), 2)
        self.assertEqual(wars.count(", war.start);"), 4)
        self.assertIn("PhantomSorties.getInstance().onKill(victim, killer, war.start);", wars)
        chat = read("Chat")
        self.assertLess(chat.index("PhantomSorties.getInstance().onClanCall("), chat.index('route(speaker, text, phantoms, othersHuman, "clan")'))
        self.assertIn("PhantomSorties.getInstance().onDispute(hunter, living)", read("SpotDispute"))
        # Вылазка не обходит запретов драки: разница уровней, HP, карма и мирная зона проверяются там же, где у войны.
        brawl = read("Brawl")
        code = brawl[brawl.index("boolean sortie("):]
        code = code[:code.index("\n\t}")]
        self.assertIn("livingRefusal(angry, other) : refusal(angry, other,", code)
        self.assertIn("_pairNext.getOrDefault(pair, 0L)", code)
        # Обычная встреча по войне не тратит паузу пары, а мелкий повод сходить в город не распускает отряд.
        meet = brawl[brawl.index("public boolean warProvoked("):]
        self.assertLess(meet.index("getInstance().leads(other)"), meet.index("_pairNext.put("))
        town = read("HunterManager").split("private String townReason(", 1)[1]
        self.assertLess(town.index('"out of ammo"'), town.index("PhantomSorties.getInstance().leads(player)"))
        self.assertLess(town.index("PhantomSorties.getInstance().leads(player)"), town.index('"bag growth"'))
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "clansorties"]
        self.assertEqual((switch["key"], switch["chronicles"]), ("HunterClanSorties", ["ct26_highfive"]))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        for line in ("HunterClanSorties = False", "HunterClanSortieSize = 3", "HunterClanSortieGap = 60", "HunterClanSortiesMax = 2"):
            self.assertIn(f"\n{line}\n", ini)

    def test_rules(self):
        run_java(self, CHECK + pack() + pair("SortieModel", "Sorties").replace("PhantomPackLeader.Candidate", "Candidate"))


CHECK = r"""
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Clock {static long now=1_800_000_000_000L;}
class Check extends PhantomSortieModel {
    static PhantomSorties sorties;static Clan ours,foes;static Player tank,sword,priest,priest2,weak,foe;
    static final HuntSpot HOME=new HuntSpot("Home",0),FIELD=new HuntSpot("Field",20000),CAVE=new HuntSpot("Cave",50000),TWIN=new HuntSpot("Field",70000);
    static final long M=60000;
    static View view(int squad,boolean arrived,int seen,boolean strong,boolean fighting,boolean elsewhere,int moves,long inStep){return new View(true,false,true,true,squad,arrived,seen,strong,fighting,elsewhere,moves,inStep);}
    static void model(){
        final Report r=new Report(Purpose.SPOT,1,2,100,"A","B",40,"Field",1000);
        assert usable(r,100,1000+FRESH)&&!usable(r,100,1001+FRESH)&&!usable(r,0,1000)&&!usable(r,200,1000)&&!usable(r,100,999);
        final Report help=new Report(Purpose.HELP,1,2,100,"A","B",40,"Field",500),later=new Report(Purpose.SPOT,1,2,100,"A","C",40,"Cave",2000);
        assert pick(List.of(r,help,later),x->100L,3000)==help&&pick(List.of(r,later),x->100L,3000)==later&&pick(List.of(r,later),x->0L,3000)==null;
        assert !strong(List.of(40,40),List.of(40,40))&&strong(List.of(40,40),List.of(40,40,40))&&strong(List.of(40,40),List.of(48,48))&&strong(List.of(70,70),List.of(20,20,20,20));
        // Порядок важен: выключили, живой, перемирие — раньше всего прочего.
        assert review(Step.FIGHT,new View(false,true,false,false,0,true,9,true,true,true,0,0)).end()==End.OFF;
        assert review(Step.FIGHT,new View(true,true,false,false,0,true,9,true,true,true,0,0)).end()==End.LIVING;
        assert review(Step.FIGHT,new View(true,false,false,false,0,true,9,true,true,true,0,0)).end()==End.TRUCE;
        assert review(Step.GO,new View(true,false,true,false,3,true,0,false,false,false,0,0)).end()==End.LEADER;
        assert review(Step.GO,view(1,true,0,false,false,false,0,0)).end()==End.ALONE;
        for(Step step:Step.values())assert review(step,view(3,true,5,true,true,true,0,0)).end()==End.STRONG;
        assert review(Step.GO,view(3,false,0,false,false,false,0,0)).step()==Step.GO&&review(Step.GO,view(3,true,0,false,false,false,0,0)).step()==Step.SEARCH;
        assert review(Step.GO,view(3,false,0,false,false,false,0,GO_MAX+1)).end()==End.LATE;
        assert review(Step.SEARCH,view(3,true,0,false,false,false,0,SEARCH_MAX+1)).end()==End.GONE&&review(Step.SEARCH,view(3,true,1,false,true,false,0,0)).step()==Step.FIGHT;
        assert review(Step.SEARCH,view(3,true,0,false,false,true,0,0)).move()&&!review(Step.SEARCH,view(3,true,0,false,false,true,MOVES,0)).move()&&!review(Step.SEARCH,view(3,true,1,false,false,true,0,0)).move();
        assert review(Step.FIGHT,view(3,true,1,false,true,false,0,FIGHT_MAX+1)).end()==End.OVER&&review(Step.FIGHT,view(3,true,0,false,false,false,0,CALM+1)).end()==End.OVER&&review(Step.FIGHT,view(3,true,0,false,false,false,0,CALM)).step()==Step.FIGHT;
        for(String yes:new String[]{"кто на вылазку?","помогите, меня бьют","го отомстим","need help at cruma"})assert isCall(yes):yes;
        for(String no:new String[]{null,"","привет","помогите советом","как собрать вылазку","нужна помощь с квестом","помощь не нужна","how do i call a sortie"})assert !isCall(no):no;
        assert isStop("всё, отбой")&&!isStop("отбойник")&&!isStop(null);
    }
    static Player member(Clan clan,String name,int level,boolean bot){final Player p=new Player(name,level,bot);p.clan=clan;clan.list.add(new ClanMember(p));World.all.put(p.id,p);return p;}
    static void world(){
        World.all.clear();ClanTable.all.clear();PhantomHunterManager.reset();PhantomClanWars.start=100;PhantomBrawl.fights.clear();PhantomBrawl.yes=true;PhantomChat.said.clear();
        ours=new Clan(1,"Ours",true);foes=new Clan(2,"Foes",true);
        tank=member(ours,"Tank",41,true);sword=member(ours,"Sword",40,true);priest=member(ours,"Priest1",40,true);priest2=member(ours,"Priest2",42,true);weak=member(ours,"Weak",20,true);
        // Читатель клан-чата: без живого пешки между собой не говорят.
        member(ours,"Reader",1,false).x=200000;
        foe=member(foes,"Foe",41,true);place(foe,FIELD);
        for(Player p:List.of(tank,sword,priest,priest2,weak))place(p,HOME);
        sorties=new PhantomSorties();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=true;PhantomHuntersConfig.HUNTER_CLAN_SORTIE_SIZE=3;
        sorties.control(Clock.now);
    }
    static void place(Player p,HuntSpot spot){PhantomHunterManager.spots.put(p,spot);p.x=spot.entry.x;}
    static void tick(double minutes){for(int left=(int)Math.round(minutes*6);left>0;left--){Clock.now+=10000;sorties.control(Clock.now);}}
    static String now(Player p){final var sb=new StringBuilder();sorties.status(sb,p);return sb.toString();}
    static boolean out(){return !now(tank).isEmpty();}
    /** Мир прогрет, отряд вышел на Field. */
    static void march(){world();tick(10);sorties.onKill(sword,foe,100);tick(0.2);assert out():"не вышли";}
    public static void main(String[] args){
        Logger.getLogger("PhantomSorties").setLevel(Level.OFF);
        model();gathering();purpose();war();living();clan();dispute();packs();call();
    }
    static void gathering(){
        // Выключено: сведения не копятся.
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;sorties.onKill(sword,foe,100);PhantomHuntersConfig.HUNTER_CLAN_SORTIES=true;tick(12);assert !out();
        // После старта мир расходится по спотам: десять минут никто не идёт.
        world();sorties.onKill(sword,foe,100);tick(9);assert !out();tick(1.5);assert out();
        // Ведёт боец, а не хил; лекарь один, мелких не берут, все вместе — не больше ключа.
        assert tank.party.members().size()==3&&tank.party.members().contains(sword)&&!tank.party.members().contains(weak):tank.party;
        assert PhantomHunterManager.spots.get(tank)==FIELD;
        // Второй раз тот же клан — не раньше паузы.
        PhantomClanWars.start=0;tick(0.2);assert !out();PhantomClanWars.start=100;tank.party=null;sword.party=null;priest.party=null;priest2.party=null;
        tick(20);sorties.onKill(sword,foe,100);tick(1);assert !out():"мясорубка";
        tick(38);sorties.onKill(sword,foe,100);tick(2);assert out();
        // Старое сообщение — не повод.
        world();sorties.onKill(sword,foe,100);PhantomHunterManager.free=false;tick(16);PhantomHunterManager.free=true;tick(20);assert !out();
        // Врага там уже нет — отряд не собирают, а повод забыт; вернулся и попался снова — идут. Погиб один, но рядом другой из того же клана — тоже идут.
        world();tick(10);sorties.onKill(sword,foe,100);foe.x=90000;tick(0.2);assert !out():"в пустое место";foe.x=FIELD.entry.x;tick(3);assert !out():"повод не забыт";
        sorties.onKill(sword,foe,100);tick(0.2);assert out();
        world();tick(10);sorties.onKill(sword,foe,100);foe.dead=true;tick(0.2);assert !out();sorties.onKill(sword,foe,100);place(member(foes,"Mate",41,true),FIELD);tick(0.2);assert out();
        // Противник ведущему не по уровню — никто не идёт.
        world();tick(10);foe.level=60;sorties.onKill(sword,foe,100);tick(1);assert !out();
        // Пешка для сервера всегда офлайн, но враг она настоящий; а лавка вышедшего игрока — нет.
        world();foes.hunters=false;foe.bot=false;foe.away=true;tick(10);sorties.onKill(sword,foe,100);tick(1);assert !out():"пустая лавка";
        // Во всём мире — не больше предела.
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES_MAX=0;tick(10);sorties.onKill(sword,foe,100);tick(5);assert !out();PhantomHuntersConfig.HUNTER_CLAN_SORTIES_MAX=2;
        // Мест больше, чем подходящих: мелкий всё равно дома.
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIE_SIZE=5;tick(10);sorties.onKill(sword,foe,100);tick(1);assert out()&&tank.party.members().size()==3:tank.party;
        // Повод отработан: по тому же сообщению второй раз не идут, даже если пауза короче его срока.
        PhantomHuntersConfig.HUNTER_CLAN_SORTIE_GAP=10;march();place(foe,FIELD);tank.x=FIELD.entry.x;foe.x=90000;tick(4.5);assert !out();
        for(var p:List.of(tank,sword,priest,priest2))p.party=null;tick(8);assert !out();PhantomHuntersConfig.HUNTER_CLAN_SORTIE_GAP=60;
        // Без денег на билет не берут: гейткипер ждал бы всю пачку, и ведущий вместо вылазки ушёл бы в город.
        world();tick(10);PhantomFares.poor.add(sword);sorties.onKill(sword,foe,100);tick(1);PhantomFares.poor.clear();assert out()&&!tank.party.members().contains(sword):tank.party;
        // Туда, где мобы сильнее отряда, не идут: лягут от них, а не от врага.
        world();tick(10);FIELD.level=tank.level+4;sorties.onKill(sword,foe,100);tick(1);assert !out();FIELD.level=40;
        march();place(foe,CAVE);CAVE.level=60;sorties.onContact(sword,foe,100);tick(0.2);assert PhantomHunterManager.spots.get(tank)==FIELD:"и по дороге туда не сворачивают";CAVE.level=40;
        // Клан живого — не толпой: предел нападающих.
        world();foes.hunters=false;PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS=2;tick(10);sorties.onKill(sword,foe,100);tick(1);assert out()&&tank.party.members().size()==2;
        PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS=3;
    }
    static void purpose(){
        // Пришёл, нашёл, подрался, вернулся.
        march();assert sorties.leads(tank)&&!sorties.leads(sword)&&!sorties.leads(foe)&&!sorties.leads(new Player("NoClan",40,true));tank.x=FIELD.entry.x;tick(0.2);assert now(tank).contains("SEARCH")&&PhantomBrawl.fights.size()==1:PhantomBrawl.fights;
        PhantomHunterManager.fighting=true;tick(0.2);assert now(tank).contains("FIGHT")&&PhantomBrawl.fights.size()==1;
        PhantomHunterManager.fighting=false;foe.dead=true;tick(1);assert !out()&&!sorties.leads(tank)&&PhantomHunterManager.spots.get(tank)==HOME&&PhantomHunterManager.calmed==0&&PhantomClanDuels.called==0:"удачная вылазка — не повод";
        // Ушёл — ищут четыре минуты и расходятся.
        march();tank.x=FIELD.entry.x;foe.x=90000;tick(3);assert out();tick(2);assert !out()&&PhantomBrawl.fights.isEmpty()&&PhantomChat.said.contains("никого не нашли, расходимся"):PhantomChat.said;
        // Врага у входа не видно: ведущий бросает мобов и идёт туда, где его видели, потом обходит место кругом.
        march();tank.x=FIELD.entry.x;final int last=foe.x;foe.x=90000;tick(0.2);assert now(tank).contains("SEARCH");
        final Set<Integer> been=new TreeSet<>();
        for(int i=0;i<40&&out();i++){tank.target=foe;tank.auto=true;final boolean led=sorties.scouts(tank,i==1,Clock.now);assert !(led&&i==1)&&!sorties.scouts(sword,false,Clock.now);if(led){been.add(PhantomHunterManager.ran.x);assert !tank.auto&&tank.target==null;}tick(0.1);}
        assert been.contains(last+PhantomSortieModel.SWEEP)&&been.contains(last-PhantomSortieModel.SWEEP):been+" "+last;
        // Мобы держат — часы поиска стоят, но не дольше пяти минут.
        march();tank.x=FIELD.entry.x;foe.x=90000;tick(0.2);
        for(int i=0;i<150;i++){Clock.now+=2000;sorties.scouts(tank,true,Clock.now);if(i%5==4)sorties.control(Clock.now);}assert out():"отбивался пять минут — ещё ищет";
        for(int i=0;i<180;i++){Clock.now+=2000;sorties.scouts(tank,true,Clock.now);if(i%5==4)sorties.control(Clock.now);}assert !out():"бесконечно не ищут";
        // Сел отдохнуть или пачка отходит — поиск ждёт.
        march();tank.x=FIELD.entry.x;foe.x=90000;tick(0.2);tank.sits=true;assert !sorties.scouts(tank,false,Clock.now);tank.sits=false;PhantomPartyRetreat.on=true;assert !sorties.scouts(tank,false,Clock.now);PhantomPartyRetreat.on=false;
        // Соклановец стоит рядом с врагом: отряд идёт к нему, а не в пустое место, и бой начинается. Дальше 5000 от спота след не ведёт: там поводок.
        march();tank.x=FIELD.entry.x;foe.x=FIELD.entry.x+4500;final Player scout=member(ours,"Scout",40,true);scout.x=foe.x+500;tick(0.2);
        assert sorties.scouts(tank,false,Clock.now)&&PhantomHunterManager.ran.x==foe.x;tick(0.2);assert PhantomBrawl.fights.size()==1:PhantomBrawl.fights;
        march();tank.x=FIELD.entry.x;foe.x=FIELD.entry.x+7000;member(ours,"Scout",40,true).x=foe.x;tick(0.2);assert !sorties.scouts(tank,false,Clock.now)||PhantomHunterManager.ran.x!=foe.x;
        // У имени два места: идут на то, где врага видели.
        world();tick(10);place(foe,TWIN);sorties.onKill(sword,foe,100);tick(0.2);assert PhantomHunterManager.spots.get(tank)==TWIN:PhantomHunterManager.spots;
        // Ушёл, и его видели на другом споте: место меняют один раз.
        march();place(foe,CAVE);sorties.onContact(sword,foe,100);tick(0.2);assert PhantomHunterManager.spots.get(tank)==CAVE&&now(tank).contains("Cave");
        place(foe,FIELD);sorties.onAttack(sword,foe,100);tick(0.2);assert PhantomHunterManager.spots.get(tank)==CAVE:"гоняться по карте не будут";
        // Подошла подмога врага — отходят без драки.
        march();tank.x=FIELD.entry.x;for(int i=0;i<5;i++)place(member(foes,"More"+i,41,true),FIELD);
        tick(0.2);assert !out()&&PhantomBrawl.fights.isEmpty()&&PhantomHunterManager.calmed==1&&PhantomChat.said.contains("их больше, отходим");
        // Ведущий погиб, отряд распался, ключ выключили.
        PhantomClanDuels.called=0;march();tank.dead=true;tick(0.2);assert !out()&&PhantomClanDuels.called==1:"ведущий погиб — есть за что вызвать";
        march();sword.dead=priest.dead=priest2.dead=true;tick(0.2);assert !out();
        march();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;tick(0.2);assert !out()&&PhantomHunterManager.calmed==1&&PhantomHunterManager.spots.get(tank)==HOME;
    }
    static void war(){
        // Перемирие в пути: назад. Новая война той же пары по старым сведениям не начинается.
        march();PhantomClanWars.start=0;tick(0.2);assert !out()&&PhantomHunterManager.calmed==1&&PhantomChat.said.contains("перемирие, отбой");
        world();tick(10);PhantomHunterManager.free=false;sorties.onKill(sword,foe,100);tick(0.2);PhantomHunterManager.free=true;
        PhantomClanWars.start=200;tick(12);assert !out()&&PhantomBrawl.fights.isEmpty();
        // Война сменилась, пока шли, — тоже стоп.
        march();PhantomClanWars.start=200;tank.x=FIELD.entry.x;tick(0.2);assert !out()&&PhantomBrawl.fights.isEmpty();
    }
    static void living(){
        // Живой забрал отряд: ни домой, ни в бой их больше не гонят.
        march();final Player man=member(ours,"Man",41,false);tank.party.members().add(man);tick(0.2);
        assert !out()&&PhantomHunterManager.spots.get(tank)==FIELD&&PhantomHunterManager.calmed==0;
        // На живого врага не наваливаются: с ним уже дерутся.
        march();foe.bot=false;tank.x=FIELD.entry.x;PhantomHunterManager.attackers=1;tick(0.5);assert PhantomBrawl.fights.isEmpty();
        PhantomHunterManager.attackers=0;tick(0.2);assert PhantomBrawl.fights.size()==1;
        // Живой в клане пешек: войны с игроками выключены или отряд больше разрешённого — его не трогают.
        march();foe.bot=false;tank.x=FIELD.entry.x;PhantomHuntersConfig.HUNTER_CLAN_WARS_PLAYER=false;tick(0.5);assert PhantomBrawl.fights.isEmpty();PhantomHuntersConfig.HUNTER_CLAN_WARS_PLAYER=true;
        march();foe.bot=false;tank.x=FIELD.entry.x;PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS=2;tick(0.5);assert PhantomBrawl.fights.isEmpty();PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS=3;
        // С этим врагом боец только что разошёлся: ведёт другой.
        world();tick(10);PhantomBrawl.waits.put(tank,60000L);sorties.onKill(sword,foe,100);tick(0.2);assert !out()&&now(sword).contains("Field"):now(sword);
    }
    static void clan(){
        // Клан живого сам не ходит, только по зову.
        world();ours.hunters=false;final Player man=member(ours,"Man",41,false);place(man,HOME);tick(10);sorties.onKill(sword,foe,100);tick(1);assert !out();
        assert !sorties.onClanCall(man,ours,"привет всем")&&!sorties.onClanCall(man,ours,"отбой");
        assert sorties.onClanCall(man,ours,"помогите, меня бьют")&&PhantomHunterManager.came.isEmpty():"отвечает поток охотников";
        PhantomChat.said.clear();tick(0.2);
        assert PhantomHunterManager.came.size()==2&&!PhantomHunterManager.came.contains(weak):PhantomHunterManager.came;
        assert PhantomChat.said.contains("Foe видели на Field, можно туда"):PhantomChat.said;
        // Повтор — обычный разговор; отбой отпускает пришедших и тех, кто в дороге.
        assert !sorties.onClanCall(man,ours,"помогите");
        PhantomCompanionManager.owned.add(PhantomHunterManager.came.get(0).name);
        assert sorties.onClanCall(man,ours,"отбой")&&PhantomCompanionManager.released.size()==1&&PhantomHunterManager.dismissed==1;
        assert !sorties.onClanCall(man,ours,"отбой");
        // Некому — честный ответ, и следующий зов сразу можно.
        world();ours.hunters=false;final Player lone=member(ours,"Lone",41,false);PhantomHunterManager.answers=false;
        assert sorties.onClanCall(lone,ours,"подмога нужна");tick(0.2);assert PhantomChat.said.isEmpty();tick(1);
        assert PhantomChat.said.equals(List.of("сейчас все заняты, попробуй чуть позже")):PhantomChat.said;
        lone.level=80;assert sorties.onClanCall(lone,ours,"подмога нужна");tick(1);assert PhantomChat.said.contains("наши все не твоего уровня, толку не будет");
        lone.level=41;PhantomHunterManager.slots=0;assert sorties.onClanCall(lone,ours,"подмога нужна");tick(1);assert PhantomChat.said.contains("у тебя в пати места нет или лидер не ты");
        // Живой позвал клан пешек, а отряд уже в поле: отряд уступает ему.
        march();final Player guest=member(ours,"Guest",41,false);assert sorties.onClanCall(guest,ours,"кто на вылазку?");tick(0.2);
        assert !out()&&PhantomHunterParty.yielded==1;tick(0.2);assert PhantomHunterManager.came.size()==2;
        // Пришедший давно ушёл, и живой взял его уже сам: «отбой» прежнего зова его не касается.
        final Player back=PhantomHunterManager.came.get(0);PhantomHunterManager.way.clear();tick(0.2);PhantomCompanionManager.owned.add(back.name);
        assert !sorties.onClanCall(guest,ours,"отбой")&&PhantomCompanionManager.released.isEmpty();
        // У зовущего нет места — отряд из-за него не распускают.
        march();final Player full=member(ours,"Full",41,false);PhantomHunterManager.slots=0;assert sorties.onClanCall(full,ours,"кто на вылазку?");tick(0.2);assert out()&&PhantomHunterParty.yielded==0;
    }
    /** HunterClanWarPacks: полная пачка по ролям, на одинокого живого — по-прежнему не толпой. */
    static void packs(){
        PhantomHuntersConfig.HUNTER_CLAN_WAR_PACKS=true;march();
        assert tank.party.members().size()==4&&tank.party.members().containsAll(List.of(priest,priest2,sword))&&!tank.party.members().contains(weak):tank.party;
        // Живой один: пачка его не трогает; пришёл с пачкой — бой.
        foe.bot=false;tank.x=FIELD.entry.x;tick(0.2);assert PhantomBrawl.fights.isEmpty();
        final var gang=new ArrayList<Player>(List.of(foe));for(int i=0;i<3;i++){final Player p=member(foes,"Gang"+i,30,false);p.x=foe.x;p.clan=null;gang.add(p);}foe.party=new Party(gang);
        tick(0.2);assert PhantomBrawl.fights.size()==1;
        gang.get(1).x=90000;PhantomBrawl.fights.clear();tick(0.2);assert PhantomBrawl.fights.isEmpty():"против троих — трое";
        // Лежачий своего отряда не в счёт: втроём на троих можно. Отставший — в счёт, он догонит посреди боя.
        priest.x=90000;tick(0.2);assert PhantomBrawl.fights.isEmpty():"отставший";priest.x=0;priest.dead=true;tick(0.2);assert PhantomBrawl.fights.size()==1:"лежачий";
        // Пачка вылазки помечена своей, а с концом вылазки снова обычная пати, чем бы та ни кончилась.
        march();assert PhantomHunterParty.wars.contains(tank);tank.dead=true;tick(0.2);assert !out()&&PhantomHunterParty.wars.isEmpty();
        // Против клана живых идут сразу не больше, чем их рядом.
        world();foes.hunters=false;tick(10);sorties.onKill(sword,foe,100);tick(0.2);assert tank.party.members().size()==3:tank.party;
        // Не набрать троих — как раньше, вдвоём.
        world();for(var p:List.of(priest,priest2))p.level=20;tick(10);sorties.onKill(sword,foe,100);tick(0.2);assert out()&&tank.party.members().size()==2:tank.party;
        // Большая пачка после дела расходится.
        PhantomHuntersConfig.HUNTER_PARTY_MAX=3;march();foe.x=90000;tank.x=FIELD.entry.x;tick(5);assert !out()&&PhantomHunterParty.parted==1;
        PhantomHuntersConfig.HUNTER_PARTY_MAX=5;PhantomHuntersConfig.HUNTER_CLAN_WAR_PACKS=false;
    }
    /** HunterClanCall: «кто на рб» в клан-чате, и без вылазок; занятые бросают пати пешек. */
    static void call(){
        world();final Player man=member(ours,"Man",41,false);place(man,HOME);
        assert !sorties.onClanCall(man,ours,"кто на рб?");
        PhantomHuntersConfig.HUNTER_CLAN_CALL=true;PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;
        assert !sorties.onClanCall(man,ours,"привет")&&sorties.onClanCall(man,ours,"кто на рб?");tick(0.2);
        assert PhantomHunterManager.came.size()==2&&PhantomChat.said.contains("иду, на рб я всегда"):PhantomChat.said;
        assert sorties.onClanCall(man,ours,"отбой")&&PhantomHunterManager.dismissed==2;
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;final Player lone=member(ours,"Lone",41,false);
        for(var p:List.of(tank,sword,priest,priest2,weak))p.party=new Party(new ArrayList<>(List.of(p)));
        assert sorties.onClanCall(lone,ours,"помогите");tick(0.2);assert PhantomHunterManager.came.isEmpty()&&PhantomHunterParty.pulled==2&&weak.party!=null:PhantomHunterParty.pulled;
        tick(0.2);assert PhantomHunterManager.came.size()==2&&PhantomHunterParty.pulled==2;
        // Один свободен — отзывают одного, и рядового раньше ведущего: пати ведущего разошлась бы вся.
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;final Player near=member(ours,"Near",41,false);final var trio=new Party(new ArrayList<>(List.of(tank,sword,priest)));
        for(var p:List.of(tank,sword,priest))p.party=trio;priest2.level=70;assert sorties.onClanCall(near,ours,"го на рб");tick(0.2);assert PhantomHunterParty.pulled==2&&tank.party==trio:"ведущий остался";
        priest2.level=42;world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;final Player one=member(ours,"One",41,false);for(var p:List.of(tank,sword,priest))p.party=new Party(new ArrayList<>(List.of(p)));
        assert sorties.onClanCall(one,ours,"го на рб");tick(0.2);assert PhantomHunterParty.pulled==1:PhantomHunterParty.pulled;
        // Место в пати одно — и зовут одного.
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;final Player last=member(ours,"Last",41,false);PhantomHunterManager.slots=1;for(var p:List.of(tank,sword,priest,priest2))p.party=new Party(new ArrayList<>(List.of(p)));
        assert sorties.onClanCall(last,ours,"го на рб");tick(0.2);assert PhantomHunterParty.pulled==1:PhantomHunterParty.pulled;
        // Лекарь нужен один: второго не отзывают, хоть оба и рядовые, а при свободном не трогают ни одного.
        for(boolean spare:new boolean[]{false,true}){
            world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;final Player sick=member(ours,"Sick",41,false);for(var p:List.of(tank,sword))p.party=new Party(new ArrayList<>(List.of(p)));
            for(var p:List.of(priest,priest2))p.party=new Party(new ArrayList<>(List.of(new Player("Lead",40,true),p)));if(spare)priest.party=null;
            assert sorties.onClanCall(sick,ours,"го на рб");tick(0.2);assert PhantomHunterParty.pulled==(spare?1:2)&&(priest.party==null)!=(priest2.party==null):priest.party+" "+priest2.party;
            tick(0.2);assert PhantomHunterManager.came.size()==2:PhantomHunterManager.came;
        }
        // Рейд, конста и чужой живой держат: никого не дёргают, ответ честный.
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;final Player late=member(ours,"Late",41,false);PhantomHunterParty.spare=false;
        for(var p:List.of(tank,sword,priest,priest2,weak))p.party=new Party(new ArrayList<>(List.of(p)));
        assert sorties.onClanCall(late,ours,"го на рб");tick(1);assert PhantomHunterParty.pulled==0&&PhantomChat.said.equals(List.of("сейчас все заняты, попробуй чуть позже")):PhantomChat.said;
        PhantomHunterParty.spare=true;PhantomHuntersConfig.HUNTER_CLAN_CALL=false;
    }
    static void dispute(){
        world();final Player rival=new Player("Rival",40,false);place(sword,FIELD);
        assert sorties.onDispute(sword,rival)!=null&&PhantomHunterManager.spots.values().stream().filter(s->s==FIELD).count()==4:"двое к хозяину, враг тоже там";
        assert PhantomBrawl.fights.isEmpty()&&sorties.onDispute(sword,rival)==null:"не чаще паузы клана";
        world();PhantomHuntersConfig.HUNTER_CLAN_SORTIES=false;assert sorties.onDispute(sword,rival)==null;
        world();rival.clan=ours;place(sword,FIELD);assert sorties.onDispute(sword,rival)==null;
    }
}
class Loc {final int x;Loc(int v){x=v;}int getX(){return x;}int getY(){return 0;}}
class Location extends Loc {final int y;Location(int a,int b,int c){super(a);y=b;}}
class GeoEngine {static GeoEngine getInstance(){return new GeoEngine();}int getHeight(int x,int y,int z){return z;}}
class PhantomPartyRetreat {static boolean on;static boolean active(Player p){return on;}}
class PhantomPartyMind {static boolean holds(Player p,long now){return false;}}
class AutoPlayTaskManager {static int stopped;static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void stopAutoPlay(Player p){stopped++;p.auto=false;}}
class PhantomFares {static final Set<Player> poor=new HashSet<>();static boolean affords(Player p,Loc to){return !poor.contains(p);}}
class HuntSpot {int level=40;final String name;final Loc entry;final int radius=2000;HuntSpot(String n,int x){name=n;entry=new Loc(x);}}
enum ZoneId {PEACE}
class Player {
    static int ids=10;final int id=ids++;final String name;int level,x;boolean bot,dead,away;Clan clan;Party party;
    Player(String n,int l,boolean b){name=n;level=l;bot=b;}
    int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}Clan getClan(){return clan;}int getClanId(){return clan==null?0:clan.id;}
    boolean isOnline(){return true;}boolean isDead(){return dead;}boolean isTeleporting(){return false;}boolean isInvisible(){return false;}boolean isInOfflineMode(){return bot||away;}
    int getInstanceId(){return 0;}boolean isInsideZone(ZoneId z){return false;}boolean isInParty(){return party!=null;}Party getParty(){return party;}
    double calculateDistance2D(Loc l){return Math.abs(x-l.x);}double calculateDistance2D(Player p){return Math.abs(x-p.x);}
    boolean auto=true,sits,moving;Object target;boolean isSitting(){return sits;}Object getTarget(){return target;}Player getAI(){return this;}void setIntentionActive(){}void abortAttack(){}int getX(){return x;}int getY(){return 5;}int getZ(){return 0;}boolean isCastingNow(){return false;}boolean isAutoPlaying(){return auto;}boolean isMoving(){return moving;}void setTarget(Object o){target=o;}
    public String toString(){return name;}
}
record Party(List<Player> members){List<Player> getMembers(){return members;}int getMemberCount(){return members.size();}}
record ClanMember(Player getPlayer){}
class Clan {
    final int id;final String name;boolean hunters;final List<ClanMember> list=new ArrayList<>();
    Clan(int i,String n,boolean h){id=i;name=n;hunters=h;ClanTable.all.put(i,this);}int getId(){return id;}String getName(){return name;}Collection<ClanMember> getMembers(){return list;}
}
class ClanTable {static final Map<Integer,Clan> all=new HashMap<>();static ClanTable getInstance(){return new ClanTable();}Clan getClan(int id){return all.get(id);}}
class World {
    static final Map<Integer,Player> all=new LinkedHashMap<>();static Player getPlayer(int id){return all.get(id);}
    static Player getPlayer(String name){return all.values().stream().filter(p->p.name.equals(name)).findFirst().orElse(null);}
    static List<Player> getVisibleObjectsInRange(Player who,Class<Player> type,int range){return all.values().stream().filter(p->p!=who&&p.calculateDistance2D(who)<=range).toList();}
}
class Rnd {static int get(int n){return 0;}}
class PhantomHuntersConfig {
    static boolean HUNTER_CLAN_WAR_PACKS,HUNTER_CLAN_CALL,HUNTER_CLANS=true,HUNTER_CLAN_SORTIES,HUNTER_PARTIES=true,HUNTER_CLAN_WARS_PLAYER=true;
    static int HUNTER_CLAN_SORTIE_SIZE=3,HUNTER_CLAN_SORTIE_GAP=60,HUNTER_CLAN_SORTIES_MAX=2,HUNTER_PARTY_MAX=5,HUNTER_BRAWL_LEVEL_GAP=5,HUNTER_CLAN_WAR_PLAYER_ATTACKERS=3;
}
class PhantomClanTrialModel {enum Style{WAR,TRADE}static Style style(int clan){return Style.TRADE;}}
class PhantomClanTemper {static PhantomClanTrialModel.Style of(Clan c){return null;}static int sortie(PhantomClanTrialModel.Style s,Object purpose,int usual){return usual;}}
class PhantomPartyRoster {static Kind kindOf(Player p){return p.name.startsWith("Priest")?Kind.HEALER:p.name.equals("Tank")?Kind.TANK:Kind.WARRIOR;}}
class PhantomSupport {static boolean townBuffer(){return true;}}
/** Проигранная вылазка — повод для дуэли кланов (4.239). */
class PhantomClanDuels {static int called;static PhantomClanDuels getInstance(){return new PhantomClanDuels();}void grievance(int a,int b,long n){called++;}}
class PhantomClanWars {static long start;static PhantomClanWars getInstance(){return new PhantomClanWars();}long warStart(int a,int b){return start;}}
class PhantomHunterClans {static boolean isHunterClan(Clan c){return c!=null&&c.hunters;}}
class PhantomClans {static PhantomClans getInstance(){return new PhantomClans();}boolean living(Player p){return p!=null&&!p.bot;}boolean isTestPlayer(Player p){return false;}}
class PhantomRelations {static PhantomRelations getInstance(){return new PhantomRelations();}static boolean isHunter(Player p){return p.bot;}boolean isFriend(Player a,Player b){return false;}boolean isEnemy(Player a,Player b){return false;}}
class PhantomTemplate {enum Role{HEALER,DPS}final String name;PhantomTemplate(String n){name=n;}String getName(){return name;}Role getRole(){return name.startsWith("Priest")?Role.HEALER:Role.DPS;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate(n);}}
class PhantomCompanionManager {
    static final Set<String> owned=new HashSet<>(),released=new HashSet<>();static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
    boolean isOwner(Player p,PhantomTemplate t){return owned.contains(t.name);}void release(PhantomTemplate t,boolean x){released.add(t.name);}
}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.bot;}static boolean ownerAway(Player p){return p.isInOfflineMode()&&!getInstance().isPhantom(p);}}
class PhantomBrawl {
    static final List<Player> fights=new ArrayList<>();static final Map<Player,Long> waits=new HashMap<>();static boolean yes=true;static PhantomBrawl getInstance(){return new PhantomBrawl();}
    long pairWait(Player a,Player b,long now){return waits.getOrDefault(a,0L);}
    boolean sortie(Player a,Player b,String clan,long now){if(!yes||!fights.isEmpty())return false;fights.add(b);return true;}
}
class PhantomHunterParty {
    static final Set<Player> wars=new HashSet<>();void war(Player p){wars.add(p);}void warOver(Player p){wars.remove(p);}
    static int yielded,pulled,parted;static boolean spare=true;String stateRefusal(Player a,Player b,long now){return null;}int warmth(Player a,Player b){return 1;}
    boolean pack(Player a,List<Integer> crew,long now){a.party=new Party(new ArrayList<>(List.of(a)));for(int id:crew){final Player p=World.getPlayer(id);a.party.members().add(p);p.party=a.party;}return true;}
    boolean spare(Player p){return spare&&p.party!=null;}void pull(Player p,long now){pulled++;p.party=null;}void part(Player p,String why,long now){parted++;for(Player m:List.copyOf(p.party.members()))m.party=null;}
    static PhantomHunterParty getInstance(){return new PhantomHunterParty();}
    String ask(Player a,Player b,boolean force,long now){if(a.party==null)a.party=new Party(new ArrayList<>(List.of(a)));a.party.members().add(b);b.party=a.party;return null;}
    boolean isLeader(Player p){return p.party!=null&&p.party.members().get(0)==p;}
    void yieldToClanInvite(Player p,long now){yielded++;for(Player m:List.copyOf(p.party.members()))m.party=null;}
}
class PhantomHunterManager {
    static final Map<Player,HuntSpot> spots=new LinkedHashMap<>();static final List<Player> came=new ArrayList<>();
    static boolean free,fighting,answers;static int calmed,attackers,slots,dismissed;
    static void reset(){spots.clear();came.clear();way.clear();PhantomBrawl.waits.clear();free=answers=true;fighting=false;calmed=attackers=dismissed=0;slots=5;PhantomHunterParty.wars.clear();PhantomHunterParty.yielded=PhantomHunterParty.pulled=PhantomHunterParty.parted=0;PhantomCompanionManager.owned.clear();PhantomCompanionManager.released.clear();}
    static boolean raidCall(String s){return s.contains("рб");}static boolean engaged(Player p){return false;}
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    HuntSpot spotOf(Player p){return spots.get(p);}static HuntSpot spotAt(Player p){return spots.get(p);}
    /** Два места с одним именем, как на живых картах: верно то, что ближе к точке. */
    static HuntSpot spotNamed(String n,int x,int y){if(n.equals("Field")&&x>60000)return Check.TWIN;return n.equals("Field")?Check.FIELD:n.equals("Cave")?Check.CAVE:Check.HOME;}
    boolean sortieFree(Player p,long now){return free;}boolean fits(Player p,HuntSpot s){return true;}void sendTo(Player p,HuntSpot s){spots.put(p,s);}
    static Loc ran;static void runTo(Player p,Loc to){ran=to;p.x=to.x;}
    void calm(Player p){calmed++;}int slots(Player p){return slots;}boolean fights(Player a,Player b){return fighting;}int attackers(Player p){return attackers;}
    boolean canAnswer(Player p,Player c){return answers&&p.party==null;}boolean answerCall(Player p,Player c,long now){came.add(p);way.add(p);return true;}void dismissCall(PhantomTemplate t,Player c){dismissed++;}
    static final Set<Player> way=new HashSet<>();boolean coming(Player p,Player c){return way.contains(p);}
}
class PhantomText {static String spotName(String s){return s;}}
class PhantomSpeech {static String format(String s,Object... a){return String.format(s,a);}}
class FakePlayerBrain {static StringBuilder field(StringBuilder sb,String k,String v){return sb.append(k).append(' ').append(v);}}
class PhantomChat {static final List<String> said=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}void clanEvent(Player h,Player o,Clan c,String kind,String what,String line,long gap){said.add(line);}}
"""


if __name__ == "__main__":
    unittest.main()
