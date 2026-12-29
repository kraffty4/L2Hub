# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Биография пешки (docs/PHANTOMS.md, §4.243). Настоящий код модуля, сервер — заглушки."""
import json
from pathlib import Path
import re
import unittest

from l2hub import brain

try:
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import "))).replace("public final class", "final class")


def engine():
    """В одном файле нет пакетов: вложенные имена модели — полностью."""
    src = body(source("Biography")).replace(" tr(", " Check.tr(").replace("(tr(", "(Check.tr(")
    for name in ("Ask", "Kind", "Life", "Line", "Row"):
        src = re.sub(rf"(?<![\w.\"]){name}(?=[ .>;(),:])", f"PhantomBiographyModel.{name}", src)
    labels = ROOT / "phantoms/core/dist/game/data/L2HubClassNames.properties"
    names = body(source("ClassNames")).replace('"data/L2HubClassNames.properties"', f'"{labels.as_posix()}"')
    return src + "\n" + names


class BiographyTest(unittest.TestCase):
    def test_model(self):
        run_java(self, MODEL + LEGEND + body(source("BiographyModel")))

    def test_engine(self):
        run_java(self, ENGINE + LEGEND + engine() + body(source("BiographyModel")))

    def test_paper_link_needs_a_page(self):
        """Поломка: одного ключа газеты для ссылки мало."""
        broken = engine().replace("if (PhantomCompat.heraldPage())", "if (PhantomHerald.enabled())")
        self.assertNotEqual(broken, engine())
        with self.assertRaisesRegex(AssertionError, "gazette is closed"):
            run_java(self, ENGINE + LEGEND + broken + body(source("BiographyModel")))

    def test_clan_gossip_is_not_a_meeting(self):
        """Обида и помощь, разошедшиеся по клану, знакомством не считаются."""
        run_java(self, """
class Player{} class Relation{Deque<Object[]> reasons=new ArrayDeque<>();}
class Check { enum Kind{HEALED("healed"),KILLED("killed"),CLAN_HARM("clan_harm"),CLAN_HELP("clan_help");final String key;Kind(String k){key=k;}}
  Relation relation; Relation get(Player a,Player b){return relation;} Map<Integer,Relation> relations(Player p){return new HashMap<>();}
""" + method("Relations", "long since(Player hunter, Player player)") + """
  static long since(Object... rows){final Check c=new Check();c.relation=new Relation();for(int i=0;i<rows.length;i+=2)c.relation.reasons.add(new Object[]{rows[i],(long)(int)(Integer)rows[i+1]});return c.since(null,null);}
  public static void main(String[] a){
    assert new Check().since(null,null)==0; assert since()==0;
    assert since("clan_harm",5)==0:"чужая обида"; assert since("clan_help",5,"clan_harm",7)==0:"чужая помощь";
    assert since("clan_help",5,"healed",9,"killed",8)==8000:"своё — считается";
  }}
""")

    def test_pairs_are_remembered(self):
        """Пара узнаётся по записи: до первого подбора после старта и при выключенном ключе память у героев всё равно общая."""
        run_java(self, """
import java.util.concurrent.ConcurrentHashMap;
class PhantomPersonModel{record Person(String main,String twin){} static Person decode(String main,String v){return v.equals("bad")?null:new Person(main,v);}}
class GlobalVariablesManager{static Map<String,Object> all=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}Map<String,Object> getSet(){return all;}}
class Check { static final String VARIABLE="P_"; static final Check ONE=new Check(); static Check getInstance(){return ONE;} volatile Set<String> _shared;
""" + (method("Persons", "static boolean paired(String name)") + method("Persons", "private Set<String> shared()") + method("Persons", "private static Map<String, Person> load()")).replace("Person>", "PhantomPersonModel.Person>").replace("Person p", "PhantomPersonModel.Person p") + """
  public static void main(String[] a){ GlobalVariablesManager.all.putAll(Map.of("P_Ann","Bob","P_Cat","bad","Other","Dan"));
    assert paired("Ann") && paired("Bob") && !paired("Cat") && !paired("Dan") && !paired("Other"); }}
""")
        self.assertIn("shared().addAll(List.of(p.main(), p.twin()));", method("Persons", "private void save(Person p)"))

    def test_lines_have_english(self):
        speech = source("Speech")
        table = dict(re.findall(r'EN\.put\("((?:[^"\\]|\\.)*)", "((?:[^"\\]|\\.)*)"\)', speech))
        model = source("BiographyModel")
        said = {x for x in re.findall(r'"((?:[^"\\]|\\.)*)"', model[model.index("static Line line("):model.index("// ---------- Вопросы")]) if x}
        said |= set(re.findall(r'PhantomSpeech\.(?:line|format)\("((?:[^"\\]|\\.)*)"', source("Biography")))
        self.assertGreater(len(said), 45)
        for text in said:
            self.assertIn(text, table)
            self.assertEqual(text.count("%s"), table[text].count("%s"), text)

    def test_wiring(self):
        """События приходят только отсюда, а базы в проходе нет."""
        for name, text in (("Relations", "PhantomBiography.getInstance().deed(hunter, player, kind, since, wasFriend, wasEnemy);"), ("Relations", "PhantomBiography.getInstance().peace(hunter, player);"),
                           ("Relations", "PhantomBiography.getInstance().json(sb, hunter, player, channel);"), ("Dreams", "PhantomBiography.getInstance().dream(hunter, page, title("),
                           ("Raid", "PhantomBiography.getInstance().raid(hunters, players, raid.bossName, raid.epic);"), ("Siege", "PhantomBiography.getInstance().siege(folk, battle.castle.getName(), held);"),
                           ("HunterManager", "PhantomBiography.getInstance().control(residents);"), ("HunterUi", "PhantomBiography.link(hunter)"), ("Chat", "PhantomBiography.getInstance().answer("), ("Chat", "!PhantomBiography.quiet(phantom, speaker, channel))"), ("Chat", "PhantomRelations.getInstance().json(sb, phantom, player, channel);"), ("HunterManager", "PhantomBiography.getInstance().slain(player, enemy);"),
                           ("Chat", "PhantomBiography.getInstance().talked(phantom, speaker);")):
            self.assertEqual(source(name).count(text), 1, (name, text))
        record = source("Relations")
        record = record[record.index("public int record("):record.index("void reconcile(")]
        self.assertLess(record.index("since(hunter, player)"), record.index("store(hunter, player, kind"), "знакомы ли — до поступка")
        killed = source("HunterManager")
        killed = killed[killed.index("private void onKilled("):killed.index("private void seekCursed(")]
        self.assertLess(killed.index("player.isOnEvent()"), killed.index(".slain("), "арена — не в счёт")
        self.assertLess(killed.index(".slain("), killed.index("deserved("), "а заслуженная смерть — тоже смерть")
        self.assertLess(killed.index(".slain("), killed.index("isPhantom(enemy)"), "и от напарника")
        code = source("Biography")
        for banned in ("DatabaseFactory", "storeMe", "PhantomArchive"):
            self.assertNotIn(banned, code)

    def test_key(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        row, = (s for s in table["switches"] if s["id"] == "hunterbiography")
        self.assertEqual(row["key"], "HunterBiography")
        self.assertEqual(re.findall(r"^HunterBiography = (.*)$", ini, re.M), ["False"])
        self.assertIn('config.getBoolean("HunterBiography", false);', config)
        own = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_bytes())
        self.assertIn('"HunterBiography": "True"', json.dumps(own))

    def test_brain(self):
        text = "24.12.2026 — дружба с тобой"
        self.assertIn(text, brain.biography_fact(text))
        for junk in (None, 5, {}, "", "  "):
            self.assertEqual(brain.biography_fact(junk), "")
        self.assertLess(len(brain.biography_fact("а" * 5000)), 500)


LEGEND = """
class PhantomLegendModel { enum Kind{SIEGE,EPIC,HERO,RECORD,QUARREL} enum Role{WINNER,LOSER,WITNESS,HEARSAY} record Folk(int id,String name,Role role){}
  record Legend(int id,String mark,Kind kind,long at,String place,String title,String outcome,String source,List<Folk> folk){Role role(int who){for(Folk f:folk)if(f.id()==who)return f.role();return null;}} }
"""

MODEL = """
class Check {
    static void is(Object want,Object got,String what){if(!Objects.equals(want,got))throw new AssertionError(what+": нужно "+want+", вышло "+got);}
    static PhantomBiographyModel.Row row(PhantomBiographyModel.Kind k,long at,int who,boolean live){return new PhantomBiographyModel.Row(k,at,1,who,who==0?"":"P"+who,live,0,"x"+at);}
    static PhantomBiographyModel.Life life(){return new PhantomBiographyModel.Life(1,true,Set.of(),0,"",10,List.of());}
    static List<PhantomBiographyModel.Kind> kinds(List<PhantomBiographyModel.Row> rows){return rows.stream().map(PhantomBiographyModel.Row::kind).toList();}
    static PhantomLegendModel.Legend siege(long at,boolean won,boolean held){return new PhantomLegendModel.Legend(1,"siege:3:1",PhantomLegendModel.Kind.SIEGE,at,"Giran","t",held?"Замок остался за кланом A":"Замок перешёл от клана A к клану B","s",List.of(new PhantomLegendModel.Folk(7,"H",won?PhantomLegendModel.Role.WINNER:PhantomLegendModel.Role.LOSER),new PhantomLegendModel.Folk(8,"W",PhantomLegendModel.Role.WITNESS)));}
    public static void main(String[] a){
        final var K=PhantomBiographyModel.Kind.class;
        // Осмотр: профессия, основал, ушёл, приняли; без перемен — тот же объект, писать нечего.
        var l=life(); is(true,l==PhantomBiographyModel.observe(l,5,1,10,"Fighter",0,"",false),"без перемен");
        l=PhantomBiographyModel.observe(l,5,1,20,"Warrior",0,"",false); l=PhantomBiographyModel.observe(l,6,1,20,"Warrior",3,"Red",true); l=PhantomBiographyModel.observe(l,7,1,20,"Warrior",4,"Blue",false); l=PhantomBiographyModel.observe(l,8,1,20,"Warrior",0,"",false);
        is(List.of(PhantomBiographyModel.Kind.PROFESSION,PhantomBiographyModel.Kind.CLAN_FOUND,PhantomBiographyModel.Kind.CLAN_LEFT,PhantomBiographyModel.Kind.CLAN_JOIN,PhantomBiographyModel.Kind.CLAN_LEFT),kinds(l.rows()),"профессия и кланы");
        is("Red",l.rows().get(2).text(),"из какого ушёл"); is("Blue",l.rows().get(4).text(),"из какого ушёл потом"); is(20,l.classId(),"профессия запомнена");
        // Первое остаётся первым: на жизнь и на человека.
        l=life(); for(int i=1;i<6;i++) for(var k:List.of(PhantomBiographyModel.Kind.KILLED,PhantomBiographyModel.Kind.DROP,PhantomBiographyModel.Kind.RAID,PhantomBiographyModel.Kind.MET,PhantomBiographyModel.Kind.FRIEND)) l=PhantomBiographyModel.add(l,row(k,i,1+i%2,true));
        is(1L,l.find(PhantomBiographyModel.Kind.KILLED,0).at(),"первая смерть"); is(1L,l.find(PhantomBiographyModel.Kind.DROP,0).at(),"первый дроп"); is(2L,l.find(PhantomBiographyModel.Kind.MET,1).at(),"знакомство с первым"); is(1L,l.find(PhantomBiographyModel.Kind.MET,2).at(),"знакомство со вторым"); is(7,l.rows().size(),"повторов нет");
        // Предел: мелочь важного не вытесняет, что бы ни сыпалось.
        l=life(); l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.PROFESSION,1,0,false)); l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.SIEGE,2,0,false)); l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.MET,3,99,true)); l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.HELP,4,99,true));
        for(int i=0;i<500;i++){l=PhantomBiographyModel.add(l,row(i%3==0?PhantomBiographyModel.Kind.QUARREL:i%3==1?PhantomBiographyModel.Kind.FRIEND:PhantomBiographyModel.Kind.CLAN_JOIN,10+i,1000+i,false));}
        is(PhantomBiographyModel.ROWS,l.rows().size(),"предел"); is(List.of(PhantomBiographyModel.Kind.PROFESSION,PhantomBiographyModel.Kind.SIEGE,PhantomBiographyModel.Kind.MET,PhantomBiographyModel.Kind.HELP),kinds(l.rows()).subList(0,4),"важное цело"); is(false,l.first(PhantomBiographyModel.Kind.FRIEND),"забытое случится снова — «впервые» уже не скажет"); is(true,l.first(PhantomBiographyModel.Kind.KILLED),"а о другом скажет");
        // И одинаково важное не вытесняет первого знакомства и первой осады.
        l=life(); l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.MET,1,99,true)); l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.SIEGE,2,0,false)); for(int i=0;i<200;i++) l=PhantomBiographyModel.add(l,row(PhantomBiographyModel.Kind.SIEGE,10+i,0,false));
        is(PhantomBiographyModel.Kind.MET,l.rows().get(0).kind(),"знакомство держится"); is(2L,l.rows().get(1).at(),"первая осада держится"); is(209L,l.rows().get(l.rows().size()-1).at(),"последняя тоже"); is(true,l.first(PhantomBiographyModel.Kind.MET),"осады считаются все, «впервые» не задето");
        // Было, но не записано: следующее — не первое. Уже записанное первым и остаётся.
        l=life().miss(PhantomBiographyModel.Kind.RAID); is(false,l.first(PhantomBiographyModel.Kind.RAID),"пропущенный рейд"); is(true,l.first(PhantomBiographyModel.Kind.DROP),"дроп ни при чём"); is(true,l==l.miss(PhantomBiographyModel.Kind.RAID),"второй раз не пишет"); l=PhantomBiographyModel.add(life(),row(PhantomBiographyModel.Kind.DROP,1,0,false)); is(true,l==l.miss(PhantomBiographyModel.Kind.DROP),"первый уже записан");
        // Об эпике сообщили двое — запись одна; через день — другая.
        l=life(); for(long at:new long[]{1000,1500,90000000L}) l=PhantomBiographyModel.add(l,new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.EPIC,at,1,0,"",false,0,"Core")); is(2,l.rows().size(),"эпик дважды");
        // День неизвестен — раньше всего, но после рождения.
        is(List.of(PhantomBiographyModel.Kind.BIRTH,PhantomBiographyModel.Kind.DREAM,PhantomBiographyModel.Kind.DROP),kinds(PhantomBiographyModel.ordered(List.of(row(PhantomBiographyModel.Kind.DROP,9,0,false),row(PhantomBiographyModel.Kind.DREAM,0,0,false),row(PhantomBiographyModel.Kind.BIRTH,5,0,false)))),"без даты");
        // Хранение: туда и обратно; разделители в имени не ломают; кривая строка пропадает одна.
        l=PhantomBiographyModel.add(new PhantomBiographyModel.Life(5,true,Set.of(PhantomBiographyModel.Kind.RAID,PhantomBiographyModel.Kind.KILLED),3,"Red",20,List.of()),new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.DREAM,1700000000000L,43,0,"",false,-5,"накопить; 5|кк"));
        final String text=PhantomBiographyModel.encode(l); is("накопить  5 кк",PhantomBiographyModel.decode(text).rows().get(0).text(),"разделители"); is(text,PhantomBiographyModel.encode(PhantomBiographyModel.decode(text)),"туда и обратно"); is(true,PhantomBiographyModel.decode(text).full(),"с рождения"); is(Set.of(PhantomBiographyModel.Kind.RAID,PhantomBiographyModel.Kind.KILLED),PhantomBiographyModel.decode(text).missed(),"пропущенное помнится"); is(false,PhantomBiographyModel.decode("1|5|1|3|Red|20|WHAT").full(),"кривое пропущенное"); is(true,PhantomBiographyModel.decode("1|5|1|3|Red|20").full(),"запись без него");
        final var broken=PhantomBiographyModel.decode(text+";WHAT|1|2;MET|x|1|1|a|1|0|"); is(1,broken.rows().size(),"кривые строки"); is(false,broken.full(),"потеряли — «впервые» не говорим");
        for(String bad:new String[]{null,"","1","1|x|1|0||5","junk"}) is(null,PhantomBiographyModel.decode(bad),"кривая запись "+bad);
        // Летопись: осады глазами участника, зевака ни при чём; держали, потеряли, взяли — вернули.
        is(null,PhantomBiographyModel.legend(siege(1,true,false),8),"стоял рядом"); is(null,PhantomBiographyModel.legend(siege(1,true,false),55),"не был");
        final List<PhantomBiographyModel.Row> war=new ArrayList<>(); final boolean[][] sieges={{false,true},{true,false},{true,true},{false,false},{false,true},{true,false}}; for(int i=0;i<6;i++) war.add(0,PhantomBiographyModel.legend(siege(10+i,sieges[i][0],sieges[i][1]),7));
        is(List.of("осада, %s: взять не вышло","осада, %s: замок взяли","осада, %s: замок удержали","осада, %s: замок ушёл другим","осада, %s: взять не вышло","осада, %s: замок вернули"),PhantomBiographyModel.ordered(war).stream().map(r->PhantomBiographyModel.line(r,true,0).text()).toList(),"история замка");
        final var epic=new PhantomLegendModel.Legend(1,"epicfail:Queen Ant:77",PhantomLegendModel.Kind.EPIC,1,"","рейд на эпика Queen Ant","o","s",List.of(new PhantomLegendModel.Folk(7,"H",PhantomLegendModel.Role.LOSER))); is("Queen Ant",PhantomBiographyModel.legend(epic,7).text(),"имя эпика"); is(PhantomBiographyModel.Kind.EPIC_FAIL,PhantomBiographyModel.legend(epic,7).kind(),"рейд лёг");
        // Кому что: чужому — общее, другу — личное, своё с собеседником — всегда и первым.
        final List<PhantomBiographyModel.Row> all=List.of(row(PhantomBiographyModel.Kind.BIRTH,1,0,false),row(PhantomBiographyModel.Kind.PROFESSION,2,0,false),row(PhantomBiographyModel.Kind.PROFESSION,3,0,false),row(PhantomBiographyModel.Kind.DREAM_LOST,4,0,false),row(PhantomBiographyModel.Kind.QUARREL,5,50,false),row(PhantomBiographyModel.Kind.MET,6,60,true),row(PhantomBiographyModel.Kind.MET,7,61,true));
        is(List.of(1L,3L),PhantomBiographyModel.pick(all,false,0,5).stream().map(PhantomBiographyModel.Row::at).toList(),"чужому"); is(List.of(1L,3L,6L),PhantomBiographyModel.pick(all,false,60,5).stream().map(PhantomBiographyModel.Row::at).toList(),"знакомому — и своё"); is(true,PhantomBiographyModel.pick(all,true,0,9).stream().anyMatch(r->r.kind()==PhantomBiographyModel.Kind.DREAM_LOST),"другу — срыв мечты"); is(6L,PhantomBiographyModel.pick(all,false,60,1).get(0).at(),"общее с собеседником важнее");
        // «Первый» — только если ведём с рождения.
        is(true,PhantomBiographyModel.line(all.get(5),true,60).text().contains("тобой"),"на ты"); is(false,PhantomBiographyModel.line(row(PhantomBiographyModel.Kind.KILLED,1,5,false),false,0).text().contains("перв"),"не первая"); is(true,PhantomBiographyModel.line(row(PhantomBiographyModel.Kind.KILLED,1,5,false),true,0).text().contains("перв"),"первая");
        final var party=new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.MET,6,1,60,"P60",true,PhantomBiographyModel.PARTY,""); is("познакомились %s, в одной пати",PhantomBiographyModel.met(party,true,"d").text(),"как познакомились"); is(true,PhantomBiographyModel.met(party,false,"d").text().startsWith("точно не скажу"),"старый мир"); is(true,PhantomBiographyModel.met(row(PhantomBiographyModel.Kind.MET,6,60,true),true,"d").text().startsWith("точно не скажу"),"знакомы раньше истории"); is("честно, не помню",PhantomBiographyModel.met(null,false,"").text(),"не выдумывает");
        for(var k:EnumSet.allOf(K)) for(boolean full:new boolean[]{true,false}) for(int who:new int[]{0,5}){final var line=PhantomBiographyModel.line(new PhantomBiographyModel.Row(k,1,1,5,"Name",true,0,"Text"),full,who); is(false,String.format(line.text(),line.args()).isBlank(),"слова "+k); is(line.args().length,line.text().split("%s",-1).length-1,"подстановки "+k);}
        // Вопросы и то, что на них похоже.
        for(String s:new String[]{"расскажи о себе","Расскажи мне немного про себя!","ну расскажи про свою жизнь","расскажи свою историю","tell me about yourself","what's your story?"}) is(PhantomBiographyModel.Ask.ABOUT,PhantomBiographyModel.ask(s),s);
        for(String s:new String[]{"кто ты?","ты кто","а ты кто такой","кто ты вообще?","who are you?"}) is(PhantomBiographyModel.Ask.WHO,PhantomBiographyModel.ask(s),s);
        for(String s:new String[]{"как мы познакомились?","помнишь, как мы с тобой познакомились","где мы познакомились","how did we meet?","when did we first meet"}) is(PhantomBiographyModel.Ask.MET,PhantomBiographyModel.ask(s),s);
        for(String s:new String[]{null,"","привет","кто тут хил?","ты кто по классу","расскажи про осаду","расскажи новости","а кто он?","где встретимся?","давай встретимся завтра","кто ты думаешь победит","знаешь что о себе думает лидер"}) is(PhantomBiographyModel.Ask.NONE,PhantomBiographyModel.ask(s),s);
    }
}
"""

ENGINE = """
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.*;
import java.time.LocalDate;
class Clan{int id;String name;Clan(int i,String n){id=i;name=n;}int getId(){return id;}String getName(){return name;}}
class Vars{Map<String,String> m=new HashMap<>();int sets;String getString(String k,String d){return m.getOrDefault(k,d);}void set(String k,Object v){m.put(k,String.valueOf(v));sets++;}}
class Party{List<Player> members=new ArrayList<>();Party channel;List<Player> getMembers(){return members;}boolean isInCommandChannel(){return channel!=null;}Party getCommandChannel(){return channel;}}
class Attackable{String name;boolean raid=true,minion;Attackable(String n){name=n;}String getName(){return name;}boolean isRaid(){return raid;}boolean isRaidMinion(){return minion;}}
class GrandBoss extends Attackable{GrandBoss(String n){super(n);}}
class GlobalVariablesManager{static Map<String,Object> all=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}long getLong(String k,long d){return all.containsKey(k)?(Long)all.get(k):d;}void set(String k,Object v){all.put(k,v);}}
class PhantomGlobals{static int saves;static boolean save(String... n){saves++;return true;}}
class ItemTemplate{long price;long getReferencePrice(){return price;}}
class Item{int id=5;ItemTemplate t=new ItemTemplate();Item(long p){t.price=p;}int getId(){return id;}boolean isQuestItem(){return false;}ItemTemplate getTemplate(){return t;}String getName(){return "Sword";}}
class Inventory{static final int ADENA_ID=57;}
enum ZoneId{PEACE}
class Player{int id;String name;Vars v=new Vars();Clan clan;Party party;boolean leader,peace,combat=true,sub,event,oly;double away;int cls=10,level=1;Calendar born=Calendar.getInstance();List<Object> sent=new ArrayList<>();
  Player(int i,String n){id=i;name=n;World.all.put(i,this);} int getObjectId(){return id;} String getName(){return name;} Vars getVariables(){return v;} Clan getClan(){return clan;} boolean isClanLeader(){return leader;} boolean isOnline(){return true;}
  int getBaseClass(){return cls;} boolean isSubClassActive(){return sub;} boolean isInParty(){return party!=null;} Party getParty(){return party;} Calendar getCreateDate(){return born;} int getLevel(){return level;} boolean isInCombat(){return combat;} boolean isInsideZone(ZoneId z){return peace;}
  boolean isOnEvent(){return event;} boolean isInOlympiadMode(){return oly;} double calculateDistance2D(Object o){return away;} void sendMessage(String s){sent.add(s);} void sendPacket(Object o){sent.add(o);} }
class World{static Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class ThreadPool{static List<Runnable> later=new ArrayList<>();static boolean hold;static void execute(Runnable r){if(hold)later.add(r);else r.run();}}
class PhantomHuntersConfig{static boolean HUNTER_BIOGRAPHY=true;}
class CharInfoTable{static CharInfoTable getInstance(){return new CharInfoTable();}String getNameById(int id){Player p=World.all.get(id);return p==null?null:p.name;}}
interface IVoicedCommandHandler{boolean onCommand(String c,Player p,String a);String[] getCommandList();}
class VoicedCommandHandler{static VoicedCommandHandler getInstance(){return new VoicedCommandHandler();}Object getHandler(String s){return null;}void registerHandler(Object o){}}
class FakePlayerBrain{static StringBuilder field(StringBuilder sb,String k,String v){return sb.append('"').append(k).append("\\":\\"").append(v).append('"');}}
class NpcHtmlMessage{String html;NpcHtmlMessage(String h){html=h;}}
class PhantomTemplate{String name;float temper=1,social=1;PhantomTemplate(String n){name=n;}String getName(){return name;}float getTemper(){return temper;}float getSocial(){return social;}}
class PhantomData{static PhantomTemplate reaper=new PhantomTemplate("Thanatos");static Set<String> pawns=new HashSet<>();static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getReaper(){return reaper;}PhantomTemplate getTemplate(String n){return pawns.contains(n)?new PhantomTemplate(n):null;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}static boolean isSecret(String n){return PhantomData.reaper.name.equals(n);}boolean isSecret(Player p){return isSecret(p.name)||p.name.equals("Newbie");}Player getPhantom(PhantomTemplate t){for(Player p:World.all.values())if(p.name.equals(t.name))return p;return null;}}
class PhantomOutcast{static String child="Kid";static boolean named(String w,String t){return child!=null&&(child.equals(w)||(t!=null&&t.contains(child)));}}
class PhantomTrial{static boolean novice(String n){return "Newbie".equals(n);}}
class PhantomCompanionManager{static boolean living(Player p){return !PhantomData.pawns.contains(p.name);}}
class PhantomNear{static PhantomNear getInstance(){return new PhantomNear();}boolean isLive(Player p){return PhantomCompanionManager.living(p);}}
class PhantomRelations{enum Kind{KILLED,ATTACKED,HEALED,REVIVED,SAVED,HUNTED,BUFFED,DEFENDED,MEETING_KEPT,INSULTED} record Past(int who,Kind kind,long at){} static Set<String> friends=new HashSet<>(),enemies=new HashSet<>();static List<Past> past=new ArrayList<>();static long since;
  static PhantomRelations getInstance(){return new PhantomRelations();}static boolean isHunter(Player p){return PhantomData.pawns.contains(p.name);}boolean isFriend(Player a,Player b){return friends.contains(a.name+b.name);}boolean isEnemy(Player a,Player b){return enemies.contains(a.name+b.name);}List<Past> past(Player h){return past;}long since(Player a,Player b){return since;}}
class PhantomDreams{static List<PhantomBiographyModel.Row> past=new ArrayList<>();static PhantomDreams getInstance(){return new PhantomDreams();}List<PhantomBiographyModel.Row> past(Player h){return past;}}
class PhantomPersons{static Set<String> pairs=new HashSet<>();static boolean paired(String n){return pairs.contains(n);}}
class PhantomLegends{static final int LEGENDS_MAX=1000;static boolean on;static List<PhantomLegendModel.Legend> all=new ArrayList<>();static boolean enabled(){return on;}static PhantomLegends getInstance(){return new PhantomLegends();}List<PhantomLegendModel.Legend> of(int id,int max){return all;}}
class PhantomWorldTime{static int today(){return 43;}}
class L2HubWorldConfig{static String LANGUAGE="ru";}
class PhantomUi{
    static String storedClassName(Player p){return "C"+p.cls;}
    static String className(Player p){return PhantomClassNames.display(p.cls,storedClassName(p));}
}
class PhantomCompat{static final boolean HIGH_FIVE_CLASS_NAMES=true;static boolean paper;static boolean heraldPage(){return paper;}static void addItemAddListener(Object o,BiConsumer<Player,Item> h){}static void addAttackableKillListener(Object o,BiConsumer<Player,Attackable> h){}}
class PhantomMoments{static long valuable(int level){return 100;}}
class PhantomOrders{static String normalize(String s){return s.toLowerCase();}static String withoutNames(String s){return s;}}
class PhantomHeraldModel{static final String COMMAND="_paper";static String clean(String s){return s;}static String dated(long at,java.time.ZoneId z){return java.time.Instant.ofEpochMilli(at).atZone(z).toLocalDate().toString();}}
class PhantomHerald{static boolean enabled(){return true;}static String command(){return PhantomHeraldModel.COMMAND;}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class Check {
    static String tr(String s){return s;}
    static void is(Object want,Object got,String what){if(!Objects.equals(want,got))throw new AssertionError(what+": нужно "+want+", вышло "+got);}
    static int ids=100;
    static Player pawn(String n){PhantomData.pawns.add(n);return new Player(ids++,n);}
    static List<PhantomBiographyModel.Kind> kinds(Player p){return PhantomBiography.story(p).stream().map(PhantomBiographyModel.Row::kind).toList();}
    static void pass(PhantomBiography b,Player... ps){for(int i=0;i<6;i++)b.control(List.of(ps));}
    static Calendar ago(int days){Calendar c=Calendar.getInstance();c.add(Calendar.DATE,-days);return c;}
    public static void main(String[] a)throws Exception{
        final PhantomBiography b=PhantomBiography.getInstance(); final var B=PhantomBiographyModel.Kind.BIRTH;
        final Player live=new Player(1,"Live"),other=new Player(2,"Other"),reaper=pawn("Thanatos"),kid=pawn("Kid"),newbie=pawn("Newbie"),foe=pawn("Foe");
        // Ключ выключен — ни записи, ни рассказа, ни ссылки.
        final Player h=pawn("Hera"); PhantomHuntersConfig.HUNTER_BIOGRAPHY=false; pass(b,h); b.deed(h,live,PhantomRelations.Kind.SAVED,0,false,false); b.talked(h,live); b.slain(h,foe); is(0,h.v.sets,"ключ выключен"); is(true,GlobalVariablesManager.all.isEmpty(),"и в базе ничего"); is("Hera",PhantomBiography.link(h),"без ссылки"); is(null,b.answer(live,h,new PhantomTemplate("Hera"),"кто ты?",false),"не отвечает"); PhantomHuntersConfig.HUNTER_BIOGRAPHY=true;
        // Новорождённая: ведём с рождения. Раз записано — проход без перемен переменную не трогает.
        pass(b,h); is(1,h.v.sets,"начало истории"); pass(b,h); is(1,h.v.sets,"перемен нет — не пишет"); is(List.of(B),kinds(h),"пока только рождение");
        h.cls=20; h.clan=new Clan(3,"Red"); pass(b,h); is(List.of(B,PhantomBiographyModel.Kind.PROFESSION,PhantomBiographyModel.Kind.CLAN_JOIN),kinds(h),"профессия и клан"); is(43,PhantomBiography.story(h).get(1).day(),"день мира");
        is("C20",PhantomBiography.story(h).get(1).text(),"язык окна не меняет запись");
    is(true,PhantomBiography.page(live,h).contains("новая профессия — Рыцарь Евы"),"название при показе");
    L2HubWorldConfig.LANGUAGE="en";
    is(true,PhantomBiography.page(live,h).contains("новая профессия — C20"),"старое имя на английском");
    L2HubWorldConfig.LANGUAGE="ru";
    is("",PhantomClassNames.display(20,""),"пустое имя не раскрывать");
    h.sub=true; pass(b,h); is(3,kinds(h).size(),"сабкласс — не новая профессия"); h.sub=false;
        // Живой вытащил: знакомство, помощь, дружба — по одному разу.
        PhantomRelations.friends.add("HeraLive"); b.deed(h,live,PhantomRelations.Kind.REVIVED,0,false,false); b.deed(h,live,PhantomRelations.Kind.SAVED,5,true,false); b.deed(h,live,PhantomRelations.Kind.MEETING_KEPT,5,true,false);
        is(List.of(PhantomBiographyModel.Kind.MET,PhantomBiographyModel.Kind.HELP,PhantomBiographyModel.Kind.FRIEND,PhantomBiographyModel.Kind.MEETING),PhantomBiography.kinds(h,live),"общее с живым");
        is((long)PhantomBiographyModel.AID,PhantomBiography.story(h).stream().filter(r->r.kind()==PhantomBiographyModel.Kind.MET).findFirst().get().arg(),"познакомились с помощи");
        // Другая пешка: помощь — будни, убийство и ссора — нет.
        b.deed(h,foe,PhantomRelations.Kind.SAVED,0,true,true); is(List.of(),PhantomBiography.kinds(h,foe),"помощь пешки не пишем"); PhantomRelations.enemies.add("HeraFoe"); b.slain(h,foe); b.deed(h,foe,PhantomRelations.Kind.KILLED,0,false,false); is(List.of(PhantomBiographyModel.Kind.KILLED,PhantomBiographyModel.Kind.QUARREL),PhantomBiography.kinds(h,foe),"убил и поссорились"); b.peace(h,foe); is(true,PhantomBiography.kinds(h,foe).contains(PhantomBiographyModel.Kind.PEACE),"помирились");
        // Секретных нет нигде: ни своей истории, ни места в чужой, ни в тексте, ни в прежней записи.
        final Player clean=pawn("Clean"); pass(b,clean); for(Player s:List.of(reaper,kid,newbie)) {b.deed(clean,s,PhantomRelations.Kind.KILLED,0,false,false); b.slain(clean,s);} is(List.of(B),kinds(clean),"убийца-секретный и не записан"); for(Player s:List.of(reaper,kid,newbie)) is(false,clean.v.m.get(PhantomBiography.VARIABLE).contains(s.name),"и в переменной его нет"); b.slain(clean,foe); is(false,PhantomBiography.page(foe,clean).contains("перв"),"вторая смерть первой не названа"); final Player fresh=pawn("Fresh"); pass(b,fresh); fresh.oly=true; b.slain(fresh,foe); is(List.of(B),kinds(fresh),"Олимпиада — спорт"); fresh.oly=false; b.slain(fresh,foe); is(true,PhantomBiography.page(foe,fresh).contains("первая смерть"),"а первая — названа");
        final int before=h.v.sets; for(Player s:List.of(reaper,kid,newbie)){b.deed(h,s,PhantomRelations.Kind.KILLED,0,false,false); b.slain(h,s); b.slain(s,live); b.deed(s,live,PhantomRelations.Kind.REVIVED,0,false,false); b.talked(s,live); pass(b,s); is(0,s.v.sets,"секретный "+s.name); is(List.of(),PhantomBiography.story(s),"истории нет"); is(s.name,PhantomBiography.link(s),"ссылки нет"); is(null,b.answer(live,s,new PhantomTemplate(s.name),"расскажи о себе",false),"не отвечает"); final StringBuilder sb=new StringBuilder(); b.json(sb,s,live,"whisper"); is("",sb.toString(),"мозгам — ничего"); }
        b.dream(h,PhantomBiographyModel.Kind.DREAM,"обойти Kid",false); b.dream(h,PhantomBiographyModel.Kind.DREAM,"обойти Thanatos",false); is(before,h.v.sets,"имя секретного не попало");
        live.sent.clear(); b.onCommand("bio",live,"Thanatos"); b.onCommand("bio",live,"Nobody"); is(live.sent.get(1),live.sent.get(0),"о секретном — как о несуществующем");
        final String kept=h.v.m.get(PhantomBiography.VARIABLE); h.v.m.put(PhantomBiography.VARIABLE,kept+";QUARREL|9999999999999|1|"+kid.id+"|Kid|0|0|;DREAM|9999999999999|1|0||0|0|обойти Kid"); is(false,PhantomBiography.page(live,h).contains("Kid"),"старая запись о секретном не видна"); PhantomOutcast.child=null; PhantomData.reaper=new PhantomTemplate("Kid"); is(true,PhantomBiography.page(live,h).contains("Kid")==false,"и когда вырос"); PhantomData.reaper=new PhantomTemplate("Thanatos"); PhantomOutcast.child="Kid"; h.v.m.put(PhantomBiography.VARIABLE,kept);
        // Рассказ: другу — своё и личное, вслух и чужому — общее, врагу — ничего.
        final PhantomTemplate t=new PhantomTemplate("Hera"); final String mine=b.answer(live,h,t,"расскажи о себе",false),strange=b.answer(other,h,t,"расскажи о себе",false); is(true,mine.contains("тобой"),mine); is(false,strange.contains("Foe")||strange.contains("Live"),strange); is(true,strange.contains("Рыцарь Евы")||strange.contains("Red"),strange); is(true,strange.split(";").length<=3,"не длиннее трёх вех");
        PhantomRelations.friends.add("HeraOther"); is(true,b.answer(other,h,t,"расскажи о себе",false).contains("Live"),"другу на ухо — личное"); is(false,b.answer(other,h,t,"расскажи о себе",true).contains("Live"),"при посторонних — нет"); is(true,PhantomBiography.page(other,h).contains("Foe"),"другу страница с личным"); 
        // Личное — только там, где слышит один собеседник: и готовой репликой, и мозгам.
        h.party=new Party(); h.party.members.addAll(List.of(h,other,foe)); is(true,PhantomBiography.quiet(h,other,"whisper")&&PhantomBiography.quiet(h,other,"party"),"шёпот и пати без посторонних"); for(String c:List.of("say","clan","event","initiative","overheard","banter")) is(false,PhantomBiography.quiet(h,other,c),c);
        for(String c:List.of("whisper","party","say","clan","event")){final StringBuilder j=new StringBuilder(); b.json(j,h,other,c); is(List.of("whisper","party").contains(c),j.toString().contains("Live"),"мозгам, "+c+": "+j);}
        h.party.members.add(live); is(false,PhantomBiography.quiet(h,other,"party"),"в пати другой живой"); final StringBuilder heard=new StringBuilder(); b.json(heard,h,other,"party"); is(false,heard.toString().contains("Live"),"и мозгам не даёт"); h.party=null; is(false,PhantomBiography.quiet(h,other,"party"),"пати нет — вслух");
        PhantomRelations.friends.remove("HeraOther"); is(false,PhantomBiography.page(other,h).contains("Foe"),"чужому — без личного"); is(true,PhantomBiography.page(other,h).contains("Личное"),"и сказано, что есть ещё");
        PhantomRelations.enemies.add("HeraOther"); is("тебе-то что? не твоё дело",b.answer(other,h,t,"кто ты?",false),"врагу"); final StringBuilder no=new StringBuilder(); b.json(no,h,other,"whisper"); is("",no.toString(),"и мозгам о враге"); PhantomRelations.enemies.remove("HeraOther");
        is("да мы вроде только познакомились)",b.answer(other,h,t,"как мы познакомились?",false),"впервые видит"); b.talked(h,other); is(List.of(PhantomBiographyModel.Kind.MET),PhantomBiography.kinds(h,other),"разговорились"); is(null,b.answer(live,h,t,"привет",false),"не о том"); is(true,b.answer(live,h,t,"кто ты?",false).startsWith("я Hera, Рыцарь Евы, 1 ур."),"кто ты");
        // Мозгам — не длиннее предела.
        for(int i=0;i<3;i++) b.dream(h,PhantomBiographyModel.Kind.DREAM,"очень длинная мечта ".repeat(12),false); final StringBuilder sb=new StringBuilder(); b.json(sb,h,live,"whisper"); is(true,sb.length()>10&&sb.length()<=PhantomBiography.DIGEST+12,"выжимка "+sb.length());
        // Старая пешка: прошлое — только из записей, «первый» не говорит; неизвестных и секретных в нём нет; начало — вне тика.
        final long day=86400000L,now=System.currentTimeMillis(); PhantomRelations.past=List.of(new PhantomRelations.Past(1,PhantomRelations.Kind.SAVED,now-5*day),new PhantomRelations.Past(foe.id,PhantomRelations.Kind.KILLED,now-9*day),new PhantomRelations.Past(foe.id,PhantomRelations.Kind.SAVED,now-9*day),new PhantomRelations.Past(kid.id,PhantomRelations.Kind.KILLED,now-20*day),new PhantomRelations.Past(777,PhantomRelations.Kind.KILLED,now-30*day)); PhantomDreams.past=List.of(new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.DREAM_LOST,now-7*day,0,0,"",false,0,"замок"));
        final Player old=pawn("Old"); old.born=ago(60); old.level=40; old.clan=new Clan(9,"Grey"); ThreadPool.hold=true; b.slain(old,foe); is(0,old.v.sets,"начало истории — не в тике"); ThreadPool.hold=false; ThreadPool.later.forEach(Runnable::run);
        is(List.of(B,PhantomBiographyModel.Kind.KILLED,PhantomBiographyModel.Kind.DREAM_LOST,PhantomBiographyModel.Kind.HELP),kinds(old),"прошлое из записей"); is(now-9*day,PhantomBiography.story(old).get(1).at(),"с настоящей датой"); is(false,PhantomBiography.page(foe,old).contains("перв"),"«первый» не говорит"); is(true,PhantomBiography.page(live,old).contains("не вели"),"страница предупреждает");
        PhantomRelations.since=now-5*day; b.talked(old,live); PhantomRelations.since=0; is(true,b.answer(live,old,t,"как мы познакомились?",false).startsWith("точно не скажу"),"дату знакомства не выдумывает");
        // Два героя одного человека: общая память второго не выдаёт.
        PhantomPersons.pairs.add("Twin"); final Player twin=pawn("Twin"); twin.born=ago(60); pass(b,twin); is(List.of(B,PhantomBiographyModel.Kind.DREAM_LOST),kinds(twin),"твинк");
        // Память переехала с первого героя: ни разговор, ни пати, ни поступок не выдают день, когда игрок встретил того.
        PhantomRelations.since=now-5*day; int road=0; for(String name:List.of("TwinA","TwinB","TwinC")){PhantomPersons.pairs.add(name); final Player one=pawn(name); one.born=ago(60); pass(b,one); if(road==0) b.talked(one,live); else if(road==1){one.party=new Party(); one.party.members.addAll(List.of(one,live)); pass(b,one);} else b.deed(one,live,PhantomRelations.Kind.HEALED,PhantomRelations.since,false,false); road++;
            final var met=PhantomBiography.story(one).stream().filter(x->x.kind()==PhantomBiographyModel.Kind.MET).findFirst().get(); is(true,met.at()>=now,name+": день знакомства — свой"); is(false,PhantomBiography.page(live,one).contains(PhantomHeraldModel.dated(now-5*day,java.time.ZoneId.systemDefault())+"</font></td><td width=190>знакомство"),name+": и на странице"); is(true,b.answer(live,one,t,"как мы познакомились?",false).startsWith("честно, не помню"),name+": отвечает"); }
        PhantomRelations.since=0; PhantomRelations.past=List.of();
        // Дни прошлых мечт: неизвестный — «когда-то», из будущего и до рождения — в своих пределах.
        final Player dreamer=pawn("Dreamer"); dreamer.born=ago(3); PhantomDreams.past=List.of(new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.DREAM_LOST,0,0,0,"",false,0,"x"),new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.DREAM,now+30*day,0,0,"",false,0,"y"),new PhantomBiographyModel.Row(PhantomBiographyModel.Kind.DREAM_FAIL,now-90*day,0,0,"",false,0,"z")); pass(b,dreamer);
        is(List.of(B,PhantomBiographyModel.Kind.DREAM_LOST,PhantomBiographyModel.Kind.DREAM_FAIL,PhantomBiographyModel.Kind.DREAM),kinds(dreamer),"порядок"); is(true,PhantomBiography.story(dreamer).get(3).at()<=System.currentTimeMillis(),"не в будущем"); is(dreamer.born.getTimeInMillis(),PhantomBiography.story(dreamer).get(2).at(),"не до рождения"); PhantomRelations.friends.add("DreamerLive"); is(true,PhantomBiography.page(live,dreamer).contains("когда-то"),"без даты"); PhantomDreams.past=List.of();
        // Рейд и осада: с летописью второй раз не хранит, без неё пишет сам.
        final Player r=pawn("Raider"); pass(b,r); b.raid(List.of(r.id),List.of(1),"Core",false); b.raid(List.of(r.id),List.of(1),"Core",false); is(List.of(B,PhantomBiographyModel.Kind.RAID,PhantomBiographyModel.Kind.RAID_WITH),kinds(r),"рейд с живым"); PhantomLegends.on=true; b.raid(List.of(r.id),List.of(),"Queen Ant",true); is(3,kinds(r).size(),"эпик есть в летописи"); b.dream(r,PhantomBiographyModel.Kind.DREAM,"стать героем",true); is(3,kinds(r).size(),"геройство — тоже");
        PhantomLegends.all=List.of(new PhantomLegendModel.Legend(1,"siege:3:1",PhantomLegendModel.Kind.SIEGE,now+day,"Giran","t","Замок перешёл","s",List.of(new PhantomLegendModel.Folk(r.id,"Raider",PhantomLegendModel.Role.WINNER)))); is(PhantomBiographyModel.Kind.SIEGE,kinds(r).get(3),"осада из летописи"); is(false,r.v.m.get(PhantomBiography.VARIABLE).contains("SIEGE"),"и не продублирована"); PhantomLegends.on=false;
        b.raid(List.of(r.id),List.of(),"Queen Ant",true); b.siege(List.of(new PhantomLegendModel.Folk(r.id,"Raider",PhantomLegendModel.Role.LOSER)),"Dion",true); is(true,kinds(r).containsAll(List.of(PhantomBiographyModel.Kind.EPIC,PhantomBiographyModel.Kind.SIEGE)),"без летописи пишет сам");
        // Ссылка на газету — только если её есть где открыть.
        is(false,PhantomBiography.page(live,h).contains("Что писала газета"),"gazette is closed"); PhantomCompat.paper=true; is(true,PhantomBiography.page(live,h).contains("Что писала газета"),"газета открыта");
        // Дроп: дорогой, в бою и не в городе; один раз.
        final var add=PhantomBiography.class.getDeclaredMethod("onItemAdd",Player.class,Item.class); add.setAccessible(true); final Player d=pawn("Digger"); pass(b,d);
        add.invoke(b,d,new Item(299)); d.peace=true; add.invoke(b,d,new Item(900)); d.peace=false; d.event=true; add.invoke(b,d,new Item(900)); d.event=false; is(1,kinds(d).size(),"дешёвое, покупка и арена — не дроп"); add.invoke(b,d,new Item(900)); add.invoke(b,d,new Item(900)); is(2,kinds(d).size(),"первый большой дроп один"); is(true,PhantomBiography.page(live,d).contains("первый большой дроп"),"и назван первым");
        final Player late=pawn("Late"); pass(b,late); late.combat=false; add.invoke(b,late,new Item(900)); is(1,kinds(late).size(),"после боя — неизвестно откуда"); late.combat=true; add.invoke(b,late,new Item(900)); is(true,PhantomBiography.page(live,late).contains("большой дроп")&&!PhantomBiography.page(live,late).contains("первый"),"и следующий первым не назван"); add.invoke(b,live,new Item(900)); is(0,live.v.sets,"живым историй не ведём");
        // В одной пати с живым — знакомство.
        final Player p=pawn("Pal"); p.party=new Party(); p.party.members.addAll(List.of(p,live,foe)); pass(b,p); is(List.of(PhantomBiographyModel.Kind.MET),PhantomBiography.kinds(p,live),"в одной пати"); is(List.of(),PhantomBiography.kinds(p,foe),"с пешкой — будни");
        // С живым в обычной пати: и дроп, и рейд-босс, хоть сбора пешек и не было.
        add.invoke(b,p,new Item(900)); is(true,kinds(p).contains(PhantomBiographyModel.Kind.DROP),"дроп в пати с живым"); final var kill=PhantomBiography.class.getDeclaredMethod("onKill",Player.class,Attackable.class); kill.setAccessible(true);
        final Attackable mob=new Attackable("Wolf"); mob.raid=false; kill.invoke(b,live,mob); mob.raid=true; mob.minion=true; kill.invoke(b,live,mob); is(false,kinds(p).contains(PhantomBiographyModel.Kind.RAID),"моб и охрана босса — не босс"); live.party=p.party; kill.invoke(b,live,new Attackable("Cabrio")); is(true,kinds(p).containsAll(List.of(PhantomBiographyModel.Kind.RAID,PhantomBiographyModel.Kind.RAID_WITH)),"рейд-босс с живым"); is(true,PhantomBiography.page(live,p).contains("первый рейд-босс: Cabrio"),"назван первым"); is(false,PhantomBiography.kinds(p,foe).contains(PhantomBiographyModel.Kind.RAID_WITH),"с пешкой — будни");
        final Player far=pawn("Far"); pass(b,far); far.away=9000; p.party.members.add(far); kill.invoke(b,live,new Attackable("Kernon")); is(List.of(B),kinds(far),"был далеко"); far.away=0; p.party.channel=new Party(); p.party.channel.members.addAll(p.party.members); final Player ally=pawn("Ally"); pass(b,ally); p.party.channel.members.add(ally); kill.invoke(b,live,new GrandBoss("Zaken")); is(true,kinds(ally).contains(PhantomBiographyModel.Kind.EPIC),"весь канал"); kill.invoke(b,live,new Attackable("Kernon")); is(true,PhantomBiography.page(live,ally).contains("рейд-босс: Kernon")&&!PhantomBiography.page(live,ally).contains("первый"),"после эпика рейд-босс не первый"); live.party=null;
        // Ключ выключали: что было без нас, неизвестно — «первый» об историях до пробела не говорит, о новых — говорит.
        is(0L,GlobalVariablesManager.all.get(PhantomBiography.GAP),"пробела ещё не было"); PhantomHuntersConfig.HUNTER_BIOGRAPHY=false; b.control(List.of(d)); PhantomHuntersConfig.HUNTER_BIOGRAPHY=true; b.control(List.of(d)); is(false,PhantomBiography.page(live,d).contains("первый"),"после пробела"); Thread.sleep(5); final Player next=pawn("Next"); pass(b,next); add.invoke(b,next,new Item(900)); is(true,PhantomBiography.page(live,next).contains("первый большой дроп"),"новая история"); is(true,PhantomGlobals.saves<=3,"в базу — только на переключении");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
