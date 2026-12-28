# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Консты: постоянные пати пешек с местом для живого. Настоящий код модуля, мир, пати и чат — заглушки, время двигает тест."""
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
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
NESTED = ("Consta", "Seat", "Guest", "Outcome", "Candidate", "Role", "Goal")


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


def bridge():
    """Мост без пакетов: вложенные имена модели — полностью, часы — тестовые."""
    code = body(source("Consta")).replace("public final class", "final class")
    out = []
    for line in code.splitlines():
        if line.lstrip().startswith(("*", "/*", "//")):
            continue
        parts = re.split(r'("(?:[^"\\]|\\.)*")', line)
        for i in range(0, len(parts), 2):
            parts[i] = re.sub(r"(?<![\w.])(%s)(?=[\s>.(,:])(?!\s*=)" % "|".join(NESTED), r"PhantomConstaModel.\1", parts[i])
        out.append("".join(parts))
    return "\n".join(out).replace("System.currentTimeMillis()", "Clock.now").replace("private PhantomConsta()", "PhantomConsta()")


class ConstaTest(unittest.TestCase):
    def test_wiring(self):
        """Без этих связок конста не собралась бы, отдала своих рейду или потеряла пешку, с которой играет живой."""
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        self.assertLess(manager.index("PhantomConsta.getInstance().control(hunting, now)"), manager.index("PhantomRaid.getInstance().control(hunting, now)"))
        line, = [x for x in manager.splitlines() if "hunter.scheduled = !rhythm" in x]
        self.assertIn("|| PhantomConsta.due(name, now)", line)
        # Перерыв и уход насовсем сильнее консты.
        self.assertLess(manager.index("PhantomConsta.due(name, now)"), manager.index("PhantomAbsence.away(name, now)"))
        self.assertIn("PhantomConsta.note(player, member)", manager)
        self.assertIn("|| PhantomConsta.calling(template.getName())", method("ClanInvite", "boolean dispatching("))
        self.assertIn("!PhantomClanInvite.getInstance().dispatching(template) && !PhantomHunterManager.getInstance().acceptsInvite(template, requestor)",
                      (CORE / "PhantomCompanionManager.java").read_text(encoding="utf8"))
        self.assertIn("!PhantomConsta.waits(name)", (CORE / "PhantomLifecycle.java").read_text(encoding="utf8"))
        self.assertIn("PhantomConsta.getInstance().json(sb, hunter, player)", (CORE / "PhantomRelations.java").read_text(encoding="utf8"))
        # Личность решается в одном месте.
        src = (CORE / "PhantomConsta.java").read_text(encoding="utf8")
        self.assertEqual(src.count("static String person(String name)"), 1)
        # Мозги зовут json под чужими замками: читать только снимки.
        for sig in ("void json(", "void status(", "static boolean due(", "static boolean waits(", "static boolean calling(", "Consta of(String", "Consta of(Player"):
            row, = [x for x in src.splitlines() if sig in x and x.startswith("\t") and not x.startswith("\t\t")]
            self.assertNotIn("synchronized", row)

    def test_settings(self):
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "hunterconsta"]
        self.assertEqual(switch["key"], "HunterConsta")
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for key, value in (("HunterConsta", "False"), ("HunterConstaMax", "3"), ("HunterConstaLiveSeats", "2"), ("HunterConstaHold", "5")):
            self.assertIn(f"\n{key} = {value}\n", ini)
            self.assertIn(f'("{key}", {value.lower()})', config)

    def test_lines_have_english(self):
        speech = (CORE / "PhantomSpeech.java").read_text(encoding="utf8")
        src = (CORE / "PhantomConsta.java").read_text(encoding="utf8")
        lines = [part for row in src.splitlines() if "_LINES = {" in row or "FOUND_SHOUT = " in row for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 27)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)
        text = (CORE / "PhantomText.java").read_text(encoding="utf8")
        window = re.findall(r'(?<!\w)tr\("([^"]+)"\)', (CORE / "PhantomConstaCommand.java").read_text(encoding="utf8") + src)
        self.assertGreater(len(window), 40)
        for line in window + ["пн", "вт", "ср", "чт", "пт", "сб", "вс"]:
            self.assertIn(f'EN.put("{line}"', text)

    def test_brain_words(self):
        base = {"leader": "Pine", "next": "пт 20:00", "tonight": False, "goal": "level", "target": 45}
        mine = brain.consta_fact({**base, "member": True, "trial": False, "missed": 2, "room": False})
        for part in ("Pine", "пт 20:00", "45", "постоянное место", "подряд: 2"):
            self.assertIn(part, mine)
        self.assertIn(".consta", brain.consta_fact({**base, "member": False, "room": True}))
        self.assertNotIn(".consta", brain.consta_fact({**base, "member": False, "room": False}))
        for junk in (None, "", 5, {}, {"leader": ""}, {"leader": 7}):
            self.assertEqual(brain.consta_fact(junk), "")
        src = (ROOT / "launcher/l2hub/brain.py").read_text(encoding="utf8")
        self.assertIn('consta = consta_fact(player.get("consta"))', src)
        self.assertIn("if consta:\n            lines.append(consta)\n", src)

    def test_model(self):
        run_java(self, MODEL_CHECK + body(source("ConstaModel")).replace("final class PhantomConstaModel", "class PhantomConstaModel"))

    def test_evenings(self):
        code = bridge()
        self.assertIn("Collections.shuffle(cores)", code)
        code = body(source("ConstaModel")).replace("final class PhantomConstaModel", "class PhantomConstaModel") + code.replace("Collections.shuffle(cores)", "Check.first(cores)")
        # Вокруг кого сложится, решает случай: проверяем оба исхода, лидер — танк и лидер — боец.
        for lead in ("Tank", "Bow"):
            with self.subTest(lead):
                run_java(self, BRIDGE_CHECK.replace("@LEAD@", lead) + code)
        # Находки независимой проверки: те же заглушки, свой сценарий.
        head, rest = BRIDGE_CHECK.split("    public static void main(String[] a){", 1)
        stubs = rest[rest.index("class Parties {"):]
        for name, scenario in REVIEW.items():
            with self.subTest(name):
                run_java(self, (head + REVIEW_START + scenario + "    }\n}\n" + stubs).replace("@LEAD@", "Tank") + code)

    def test_reset_and_rooms(self):
        """Полный сброс охотников забирает и консты; комнату поиска пати лидер консты не держит."""
        reset = method("HunterManager", "private void reset()")
        self.assertLess(reset.index("resetHunter("), reset.index("PhantomConsta.getInstance().onReset(all ? null : list)"))
        run_java(self, ROOM_CHECK.replace("// CODE", method("PartyMatching", "private static boolean roomLeader(").replace("private ", "")))
        window = (CORE / "PhantomConstaCommand.java").read_text(encoding="utf8")
        self.assertEqual(window.count("PhantomConsta.freeLive(consta)"), 2)
        self.assertNotIn("liveSeats()", window)

    def test_party(self):
        """Настоящий код пати пешек: чужих в консту не пускает, из случайной пати своих забирает, пати с живым не трогает."""
        signatures = ("public void check(", "public boolean hasRoom(", "private void invite(Player leader, Player member, Group existing, long now)",
                      "private void invite(Player leader, Player member, Group existing, long until", "boolean gather(", "boolean isConsta(", "boolean spare(", "void pull(",
                      "private void disband(", "private static void fell(", "private static class Group")
        run_java(self, PARTY_CHECK.replace("// CODE", "\n".join(method("HunterParty", x) for x in signatures).replace("private ", "")))


ROOM_CHECK = r"""
class Check {
    // CODE
    public static void main(String[] a){
        final Player p=new Player();
        assert roomLeader(p);PhantomHunterParty.consta=true;assert !roomLeader(p);
    }
}
class Player {boolean isInParty(){return true;}Party getParty(){return new Party();}int getInstanceId(){return 0;}}
class Party {boolean isLeader(Player p){return true;}int getMemberCount(){return 3;}}
class PhantomHunterParty {static boolean consta;static PhantomHunterParty getInstance(){return new PhantomHunterParty();}boolean isConsta(Player p){return consta;}}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return true;}}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean isHunting(Player p){return true;}}
class PhantomRaid {static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;}}
class PhantomRift {static PhantomRift getInstance(){return new PhantomRift();}boolean inRun(Player p){return false;}}
class PhantomKamaloka {static PhantomKamaloka getInstance(){return new PhantomKamaloka();}boolean inRun(Player p){return false;}}
class PhantomCompat {static boolean inRift(Player p){return false;}}
"""

# Конста: танк, лекарь, баффер, лук и живой Rain; дальше у каждой находки свой вечер.
REVIEW_START = r"""
    static Player relog(Player was){final var p=new Player(was.id,was.name,false,was.role,was.level);p.accepts=was.accepts;all.put(was.name,p);World.put(p);return p;}
    static void out(Player p){if(p.party!=null)p.party.members.remove(p);p.party=null;}
    static List<Player> bots(){final var list=new ArrayList<Player>(all.values());list.removeIf(p->!p.bot);return list;}
    public static void main(String[] a){
        Logger.getLogger("PhantomConsta").setLevel(Level.WARNING);
        final Player tank=add(1,"Tank",true,"TANK",41),heal=add(2,"Heal",true,"HEALER",41),buff=add(3,"Buff",true,"BUFFER",41),bow=add(4,"Bow",true,"DAMAGE",41);
        final Player spare=add(5,"Spare",true,"DAMAGE",41);
        Player rain=add(50,"Rain",false,"DAMAGE",41);final Player snow=add(51,"Snow",false,"DAMAGE",41);
        PhantomHuntersConfig.HUNTER_CONSTA=true;
        bonds(tank,heal,buff,bow);pass(15);
        PhantomConsta.note(heal,rain);
        final int id=one().id;
        assert consta.apply(rain,id)==PhantomConsta.Answer.TAKEN&&one().seat("Rain").charId==50;
        rain.accepts=true;
        final long start=begins();
"""

REVIEW = {
    "1: вылет — не уход": r"""
        until(start+15*60_000L);assert with(rain,"Tank");
        // Вылетел, вернулся через две минуты.
        World.drop(rain);rain.party=null;pass(2);rain=relog(rain);pass(1);
        assert with(rain,"Tank"):"после вылета не позвали";
        // Перезашёл быстрее одного прохода.
        out(rain);rain=relog(rain);pass(1);
        assert with(rain,"Tank"):"быстрый релог принят за уход";
        // Вышел сам — не зовут, пока не попросит.
        out(rain);pass(10);assert rain.party==null;
        assert consta.come(rain)==PhantomConsta.Come.ASKED&&with(rain,"Tank");
""",
    "2: одна пешка — одна конста": r"""
        PhantomHuntersConfig.HUNTER_CONSTA_MAX=2;World.drop(rain);
        final Player rock=add(6,"Rock",true,"TANK",41),elf=add(7,"Elf",true,"HEALER",41),axe=add(8,"Axe",true,"DAMAGE",44);
        until(start+25*60_000L);
        assert with(spare,"Tank")&&one().guest("Spare").here&&axe.party!=null;
        // Подменяет здесь — в новую консту не берут.
        bonds(spare,rock,elf);pass(25);
        assert consta.all().size()==1:"сложилась из гостя";PhantomHuntersConfig.HUNTER_CONSTA_MAX=1;
        until(start+151*60_000L);
        assert one().guest("Spare").evenings==1;
        // Второй вечер: побыл, перерос замену и ушёл в новую консту — здесь места уже не дают.
        until(begins()+25*60_000L);
        assert one().guest("Spare").here;PhantomHuntersConfig.HUNTER_CONSTA_MAX=2;
        final long end=begins()+151*60_000L;
        out(spare);out(rock);out(elf);spare.level=rock.level=elf.level=48;
        pass(25);
        assert consta.all().size()==2&&consta.of("Spare").id!=id:consta.all().size();
        until(end);
        assert consta.all().stream().filter(c->c.seat("Spare")!=null).count()==1&&consta.of("Spare").id!=id;
""",
    "2а: у человека один вечер на двух героев": r"""
        PhantomHuntersConfig.HUNTER_CONSTA_MAX=2;World.drop(rain);
        final Player rock=add(6,"Rock",true,"TANK",41),elf=add(7,"Elf",true,"HEALER",41),axe=add(8,"Axe",true,"DAMAGE",41);
        // Rock — второй герой Tank, у которого место уже есть; Elf и Axe — оба героя одного человека.
        PhantomPersons.twins.put("Tank","Rock");
        bonds(rock,elf,axe);pass(25);
        assert consta.all().size()==1:"второй герой собрал свою консту";
        PhantomPersons.twins.clear();PhantomPersons.twins.put("Elf","Axe");pass(25);
        assert consta.all().stream().noneMatch(c->c.seat("Elf")!=null&&c.seat("Axe")!=null):"оба героя в одной консте";
        PhantomPersons.twins.clear();pass(25);
        assert consta.all().size()==2:"по отдельности они бы сложились";
""",
    "3: выключенный сервер консту не губит": r"""
        World.drop(rain);
        for(int i=0;i<8;i++){
            until(begins()+3*60_000L);assert one().open!=0;
            restart();assert one().open!=0:"начало вечера записано сразу";Clock.now+=86_400_000L;pass(1);
            assert one().open==0&&one().failed==0&&one().seat("Rain").missed==0:i;
        }
        // Поиграли полчаса, и сервер встал до утра: тоже не пропуск.
        until(begins()+45*60_000L);restart();Clock.now+=86_400_000L;pass(1);
        assert one().evenings==1&&one().seat("Rain").missed==0&&one().seat("Tank").evenings==1;
        // Работал весь вечер, а никто не пришёл — срыв. Шестой подряд — распад, и живому скажут при входе, хоть после перезапуска.
        for(Player p:bots())p.town=true;
        for(int i=1;i<=6;i++){until(begins()+149*60_000L);assert one().failed==i-1;pass(3);}
        assert consta.all().isEmpty()&&rain.told.isEmpty();
        restart();pass(2);
        World.put(rain);pass(1);pass(1);
        assert rain.told.size()==1&&rain.told.get(0).contains("Tank"):rain.told;
        restart();pass(2);assert rain.told.size()==1:"сказали дважды";
""",
    "3а: место отдали без него": r"""
        World.drop(rain);PhantomHuntersConfig.HUNTER_CONSTA_HOLD=1;
        for(int i=0;i<2;i++)until(begins()+151*60_000L);
        assert one().seat("Rain")==null;
        World.put(rain);pass(1);
        assert rain.told.size()==1&&rain.told.get(0).contains("место"):rain.told;
""",
    "4: вайп вечера не бросает": r"""
        until(start+60*60_000L);assert with(heal,"Tank");
        final Runnable wipe=()->{Parties.groups.clear();for(Player p:all.values()){p.party=null;p.town=p.bot;}};
        wipe.run();pass(1);
        var list=bots();consta.control(list,Clock.now);
        assert !list.contains(heal)&&!list.contains(tank):"рейд забрал своих сразу после вайпа";
        pass(46);list=bots();consta.control(list,Clock.now);assert list.contains(heal):"и через сорок пять минут не отпустили";
        for(Player p:all.values())p.town=false;
        pass(2);assert with(heal,"Tank")&&with(rain,"Tank");
        wipe.run();pass(1);list=bots();consta.control(list,Clock.now);assert !list.contains(heal):"собрались снова — снова держат";
""",
    "5: место — персонажа, а не имени": r"""
        // Переименовался в игре.
        all.remove("Rain");rain.name="Rein";all.put("Rein",rain);pass(1);
        assert one().seat("Rein")!=null&&one().seat("Rain")==null&&consta.of(rain)!=null&&consta.apply(rain,id)==PhantomConsta.Answer.ALREADY;
        // Старая запись без objectId: узнаёт его при встрече.
        final var old=PhantomConstaModel.decode(id,PhantomConstaModel.encode(one()));old.seat("Rein").charId=0;
        PhantomGlobals.db.keySet().removeIf(k->k.startsWith("L2HubConsta_"));int n=0;
        for(String row:PhantomConstaModel.split(PhantomConstaModel.encode(old).replaceAll(":0(?=;|$)",""),240))PhantomGlobals.db.put("L2HubConsta_"+id+"_"+n++,row);
        restart();assert one().seat("Rein").charId==0;pass(1);assert one().seat("Rein").charId==50;
        // Удалён, а база молчит — место цело. Имя взял другой: чужого места не получил.
        World.drop(rain);all.remove("Rein");DatabaseFactory.down=true;Logger.getLogger("PhantomConsta").setLevel(Level.OFF);
        pass(61);assert one().seat("Rein")!=null;
        final Player thief=add(60,"Rein",false,"DAMAGE",41);pass(1);
        assert consta.of(thief)==null&&!consta.leave(thief)&&consta.come(thief)==PhantomConsta.Come.NO;
        final var sb=new StringBuilder();consta.json(sb,heal,thief);assert sb.toString().contains("\"member\":false");
        // База ответила: место свободно, и он просится как все.
        DatabaseFactory.down=false;assert consta.apply(thief,id)==PhantomConsta.Answer.FULL;pass(1);
        assert one().seat("Rein")==null&&consta.apply(thief,id)==PhantomConsta.Answer.TRIAL&&one().seat("Rein").charId==60;
        // Проверка — раз в час, а не каждый проход.
        World.drop(thief);pass(1);final int asked=DatabaseFactory.asked;pass(30);assert DatabaseFactory.asked-asked<=1;
""",
    "6: врага не зовут": r"""
        PhantomCompat.max=5;PhantomRelations.foe=rain;final int asks=PhantomCompat.asks;
        until(start+25*60_000L);
        assert rain.party==null&&PhantomCompat.asks==asks&&with(buff,"Tank")&&!PhantomChat.said.contains("CONSTA_CALL")&&!PhantomChat.said.contains("CONSTA_REMIND"):PhantomChat.said;
        assert consta.come(rain)==PhantomConsta.Come.ENEMY&&one().seat("Rain")!=null;
        assert with(spare,"Tank"):"место в пати за врагом не держат";
        PhantomRelations.foe=null;pass(1);assert with(rain,"Tank");
        // Враждует замена, а не свой: её рядом с ним не зовут, место его.
        PhantomRelations.foe=rain;PhantomRelations.hater="Spare";rain.accepts=false;
        until(start+151*60_000L);Parties.groups.clear();for(Player p:all.values())p.party=null;
        until(begins()+15*60_000L);assert spare.party==null&&heal.party!=null&&PhantomCompat.asks>asks+1:spare.party+" "+PhantomCompat.asks+" "+asks;
""",
    "7: мест не больше, чем в пати": r"""
        PhantomCompat.partyMax=5;
        assert one().seats.size()==5&&PhantomConsta.liveSeats()==2&&PhantomConsta.freeLive(one())==0;
        final var sb=new StringBuilder();consta.json(sb,heal,snow);
        assert sb.toString().contains("\"room\":false"):sb;
        assert consta.apply(snow,id)==PhantomConsta.Answer.FULL;
        for(int i=0;i<2;i++)PhantomConsta.note(heal,snow);
        PhantomChat.said.clear();pass(2);assert !PhantomChat.said.contains("CONSTA_OFFER");
""",
    "8: замену ради молчуна не гонят": r"""
        World.drop(rain);PhantomCompat.max=5;
        until(start+25*60_000L);
        assert with(spare,"Tank")&&PhantomCompat.availablePartySlots(tank)==0;
        // Занят другим окном: замена на месте.
        rain.accepts=false;rain.busy=true;World.put(rain);pass(2);
        assert with(spare,"Tank"):"выгнали, а игрок занят";
        // Свободен — место освободили и позвали, но он молчит: после двух приглашений замена вернулась и больше не уходит.
        rain.busy=false;final int asks=PhantomCompat.asks;pass(6);
        assert spare.party==null&&PhantomCompat.asks>asks;
        pass(14);assert with(spare,"Tank")&&PhantomCompat.asks==asks+2:PhantomCompat.asks-asks;
        pass(30);assert with(spare,"Tank")&&PhantomCompat.asks==asks+2;
        // Очнулся и нажал кнопку.
        rain.accepts=true;assert consta.come(rain)==PhantomConsta.Come.ASKED&&with(rain,"Tank")&&spare.party==null;
""",
    "8а: в чужой пати — место не держат": r"""
        PhantomCompat.max=5;rain.party=new Party(rain);rain.party.members.add(snow);snow.party=rain.party;
        until(start+25*60_000L);
        assert with(spare,"Tank")&&rain.party.leader==rain;
""",
    "8б: прежняя замена уже в чужой пати": r"""
        World.drop(rain);PhantomCompat.max=5;
        until(start+25*60_000L);
        assert with(spare,"Tank")&&PhantomCompat.availablePartySlots(tank)==0;
        // Гость уже у другого игрока, последнее место занято до сверки состава на следующем тике.
        out(spare);snow.party=new Party(snow);snow.party.members.add(spare);spare.party=snow.party;
        var alt=add(15,"Alt",true,"DAMAGE",41);alt.party=tank.party;tank.party.members.add(alt);
        World.put(rain);rain.accepts=true;
        assert consta.come(rain)==PhantomConsta.Come.NO;
        assert spare.party==snow.party&&snow.party.members.contains(spare):"consta pulled a guest out of somebody else's party";
        assert with(alt,"Tank")&&PhantomCompat.availablePartySlots(tank)==0;
""",
    "9: сброс охотников": r"""
        consta.onReset(List.of("heal"));
        assert one().seat("Heal")==null&&one().seat("Tank")!=null&&one().seat("Rain")!=null;
        restart();assert one().seat("Heal")==null;
        consta.onReset(null);
        assert consta.all().isEmpty()&&PhantomGlobals.db.keySet().stream().noneMatch(k->k.startsWith("L2HubConsta_"));
        pass(1);assert rain.told.size()==1&&consta.of(rain)==null;
""",
}

PARTY_CHECK = r"""
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.*;
class Check {
    static Player p(int id,String n,boolean bot){final var x=new Player(id,n,bot);World.all.put(id,x);return x;}
    public static void main(String[] a){
        Logger.getLogger("PhantomHunterParty").setLevel(Level.OFF);
        final var hub=new PhantomHunterParty();
        final Player tank=p(1,"Tank",true),heal=p(2,"Heal",true),bow=p(3,"Bow",true),odd=p(4,"Odd",true),rain=p(5,"Rain",false),mage=p(6,"Mage",true),buff=p(7,"Buff",true);
        // Случайная пати: до двух, живёт двадцать минут.
        hub.invite(odd,heal,null,0);
        assert hub.spare(heal)&&hub.spare(odd)&&!hub.isConsta(odd);
        hub.invite(odd,mage,hub._groups.get(4),0);assert mage.party==null:"HunterPartyMax";
        // Своего забрали: сначала вышел, следующим проходом встал в консту.
        assert !hub.gather(tank,heal,9_000_000,0)&&heal.party==null&&hub.gather(tank,heal,9_000_000,1);
        hub.check(odd,true,1);assert odd.party==null&&!hub._groups.containsKey(4);
        // Больше HunterPartyMax, до полной пати; чужих не зовёт.
        assert hub.gather(tank,bow,9_000_000,1)&&hub.gather(tank,buff,9_000_000,1)&&tank.party.size()==4&&hub.isConsta(tank);
        assert !hub.hasRoom(tank);hub.invite(tank,odd,hub._groups.get(1),1);assert odd.party==null;
        assert !hub.spare(heal)&&!hub.gather(odd,heal,9_000_000,1)&&heal.party==tank.party:"из консты в чужую не тянут";
        assert !hub.gather(tank,mage,9_000_000,1)&&mage.party==null:"пати полна";
        // Дольше обычной пати и ровно до конца вечера.
        hub.check(tank,true,8_999_999);assert hub.isConsta(tank);
        // Замена уступила место: из пати вышла одна она.
        hub.pull(buff,2);assert buff.party==null&&tank.party.size()==3&&!hub._groups.get(1).members.contains(7);
        PhantomHuntersConfig.HUNTER_PARTY_MAX=9;assert !hub.hasRoom(tank):"место есть, но не для случайных";PhantomHuntersConfig.HUNTER_PARTY_MAX=2;
        // Остались лидер и живой — пати живёт; ключ «пати пешек» консты не касается, свой ключ — распускает.
        tank.party.add(rain);rain.party=tank.party;
        hub.pull(heal,3);hub.pull(bow,3);PhantomHuntersConfig.HUNTER_PARTIES=false;
        hub.check(tank,true,4);assert hub.isConsta(tank);
        PhantomConsta.on=false;hub.check(tank,true,5);assert !hub.isConsta(tank)&&tank.party==null;
        PhantomConsta.on=true;PhantomHuntersConfig.HUNTER_PARTIES=true;
        // Лидер ушёл с кача, время вышло.
        assert hub.gather(tank,heal,100,6);hub.check(tank,false,7);assert heal.party==null;
        assert hub.gather(tank,heal,100,6);hub.check(tank,true,100);assert heal.party==null&&tank.party==null;
        // Пати с живым не рушат: ни его напарника, ни лидера, который кач ведёт для живого.
        rain.party=new Party(rain);rain.party.add(heal);heal.party=rain.party;
        assert !hub.spare(heal)&&!hub.gather(tank,heal,9_000_000,8)&&heal.party==rain.party;
        assert !hub.gather(heal,bow,9_000_000,8)&&bow.party==null;
        hub.invite(odd,mage,null,0);odd.party.add(rain);assert !hub.spare(odd)&&!hub.spare(mage);
        // Лидер консты вёл случайную пати: она распалась, конста собралась.
        odd.party.members.remove(rain);
        assert hub.gather(odd,bow,9_000_000,9)&&hub.isConsta(odd)&&mage.party==null&&bow.party==odd.party;
        // После спора о добыче обычная пати вдвое короче, вечер консты прежний.
        odd.leaveParty();for(Player p:World.all.values())p.party=null;hub._groups.clear();PhantomQuarrels.sore=true;
        hub.invite(odd,mage,null,0);hub.check(odd,true,599_999);assert odd.party!=null;hub.check(odd,true,600_000);assert odd.party==null;
        for(Player p:World.all.values())p.party=null;hub._groups.clear();
        assert hub.gather(tank,heal,9_000_000,10);hub.check(tank,true,8_999_999);assert hub.isConsta(tank)&&tank.party!=null;
    }
}
class PhantomHunterParty {
    static final Logger LOGGER=Logger.getLogger("PhantomHunterParty");
    final Map<Integer,Group> _groups=new ConcurrentHashMap<>();final Map<Integer,Long> _restUntil=new ConcurrentHashMap<>();
    static long restAfter(Player p){return 1;}static String names(Player l,Group g){return "";}
    // CODE
}
class Party {
    final Player leader;final List<Player> members=new ArrayList<>();Party(Player p){leader=p;members.add(p);}
    void add(Player p){members.add(p);}int size(){return members.size();}int getMemberCount(){return size();}Player getLeader(){return leader;}boolean isLeader(Player p){return p==leader;}List<Player> getMembers(){return members;}
}
class Player {
    final int id;final String name;final boolean bot;Party party;Player(int i,String n,boolean b){id=i;name=n;bot=b;}
    int getObjectId(){return id;}String getName(){return name;}boolean isInParty(){return party!=null;}Party getParty(){return party;}boolean isDead(){return false;}
    void leaveParty(){final Party p=party;if(p==null)return;p.members.remove(this);party=null;if(p.members.size()<2||p.leader==this)for(var m:List.copyOf(p.members)){m.party=null;p.members.remove(m);}}
}
class World {static Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}static Player find(String n){return all.values().stream().filter(p->p.name.equals(n)).findFirst().get();}}
class PhantomCompat {static int availablePartySlots(Player p){return p.party==null?3:4-p.party.size();}}
class PhantomConsta {static boolean on=true;static boolean enabled(){return on;}}
class PhantomPartyLead {static boolean leads(Player p){return false;}static void leaveTo(Player p){}static void farewell(Player p,String why){}}
class PhantomPackLeader {static void forget(Player p){}}
class PhantomPackFame {static void ended(Player p,boolean won){}}
class PhantomSecondWindow {static boolean isWindow(String n){return false;}}
enum PartyDistributionType{RANDOM,BY_TURN}
class PhantomQuarrels {static boolean sore;static PhantomQuarrels getInstance(){return new PhantomQuarrels();}boolean byTurn(Player a,Player b){return sore;}}
class PhantomHuntersConfig {static boolean HUNTER_PARTIES=true;static int HUNTER_PARTY_MAX=2;static int[] HUNTER_PARTY_MINUTES={20,20};}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.bot;}}
class PhantomTemplate {enum Role{HEALER,BUFFER,TANK,DAMAGE}final String name;PhantomTemplate(String n){name=n;}Role getRole(){return Role.DAMAGE;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return World.find(n).bot?new PhantomTemplate(n):null;}}
enum Mode {ASSIST,HUNT}
class PhantomCompanionManager {
    static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
    void onInvited(Player l,Player m,Object o){if(l.party==null)l.party=new Party(l);l.party.add(m);m.party=l.party;}
    void setMode(Player l,PhantomTemplate t,Mode m){}void release(PhantomTemplate t,boolean b){World.find(t.name).leaveParty();}
}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean slainByPlayer(Player p,long now){return false;}void ledParty(Player p){}static String describe(Player p){return "";}}
class PhantomSupport {static boolean townBuffer(){return true;}}
class PhantomBanter {static boolean audience(Player p){return false;}}
class PhantomChat {static PhantomChat getInstance(){return new PhantomChat();}void banter(Object... o){}void hunterEvent(Object... o){}}
class Rnd {static int get(int a,int b){return a;}}
"""

MODEL_CHECK = r"""
import java.util.function.*;
class Check {
    static final int MAX=9,LIVE=2,HOLD=2;
    static UnaryOperator<String> person=n->n.toLowerCase();
    static PhantomConstaModel.Candidate one(String n,PhantomConstaModel.Role r,int l){return new PhantomConstaModel.Candidate(n,r,l);}
    static PhantomConstaModel.Consta restart(PhantomConstaModel.Consta c){
        final String text=PhantomConstaModel.encode(c);
        final var rows=PhantomConstaModel.split(text,240);
        for(String row:rows)assert row.length()<=255;
        final var read=PhantomConstaModel.decode(c.id,PhantomConstaModel.join(rows));
        assert text.equals(PhantomConstaModel.encode(read)):text;
        return read;
    }
    static PhantomConstaModel.Consta make(){
        final var c=new PhantomConstaModel.Consta(3);
        c.days=0b0010101;c.start=20*60;c.length=150;c.founded=100;c.leader="Tank";
        for(var who:List.of(one("Tank",PhantomConstaModel.Role.TANK,41),one("Heal",PhantomConstaModel.Role.HEALER,40),one("Buff",PhantomConstaModel.Role.BUFFER,42),one("Bow",PhantomConstaModel.Role.DAMAGE,43)))
            assert PhantomConstaModel.admit(c,who,false,false,100,MAX,LIVE,person)!=null;
        return c;
    }
    // Вечер целиком: открыт в день day, были present.
    static PhantomConstaModel.Outcome night(PhantomConstaModel.Consta c,long day,String... present){
        assert PhantomConstaModel.open(c,day,c.start):day;
        PhantomConstaModel.attend(c,List.of(present),PhantomConstaModel.ATTEND);
        return end(c,HOLD);
    }
    // Сервер работал весь вечер, вечер закрыт вовремя, у гостей других конст нет.
    static PhantomConstaModel.Outcome end(PhantomConstaModel.Consta c,int hold){c.worked=9000;return PhantomConstaModel.close(c,hold,MAX,LIVE,person,n->true,true);}
    public static void main(String[] a){
        // Понедельник, среда, пятница: 104 — четверг эпохи + 104.
        long mon=4+7*20;
        assert Math.floorMod(mon+3,7)==0;
        var c=make();

        // Час сбора, опоздание, полночь, следующий вечер.
        assert PhantomConstaModel.evening(c,mon,1199)<0&&PhantomConstaModel.evening(c,mon,1200)==mon&&PhantomConstaModel.evening(c,mon,1349)==mon&&PhantomConstaModel.evening(c,mon,1350)<0;
        assert PhantomConstaModel.evening(c,mon+1,1200)<0;
        assert PhantomConstaModel.next(c,mon,1100)==mon&&PhantomConstaModel.next(c,mon,1400)==mon+2&&PhantomConstaModel.next(c,mon+4,1400)==mon+7;
        c.start=1380;assert PhantomConstaModel.evening(c,mon+1,30)==mon&&PhantomConstaModel.evening(c,mon+1,95)<0;c.start=1200;
        assert !PhantomConstaModel.open(c,mon,1200+131)&&c.open==0;

        // Живой: место на пробу, после первого вечера — своё. Мест для живых два.
        final var live=PhantomConstaModel.admit(c,one("Rain",PhantomConstaModel.Role.DAMAGE,41),true,true,mon,MAX,LIVE,person);
        assert live.trial;
        c=restart(c);
        var end=night(c,mon,"Tank","Heal","Buff","Rain");
        assert end.held&&end.joined.size()==1&&!c.seat("Rain").trial&&c.seat("Bow").missed==1&&c.seat("Rain").evenings==1;
        assert !PhantomConstaModel.open(c,mon,1210):"вечер уже был";

        // Второй вечер — без игрока, прямо посреди него перезапуск: место за ним, замена его не заняла.
        c=restart(c);
        assert PhantomConstaModel.open(c,mon+2,1205);
        var gaps=PhantomConstaModel.gaps(c,List.of("Tank","Heal","Buff","Bow"),MAX,LIVE);
        assert gaps.get(0).getValue().equals("Rain"):gaps;
        assert PhantomConstaModel.invite(c,one("Sub",PhantomConstaModel.Role.DAMAGE,40),"Rain",person)!=null;
        PhantomConstaModel.attend(c,List.of("Tank","Heal","Buff","Bow","Sub"),400);
        c=restart(c);
        assert c.open==mon+2&&c.guest("Sub").here&&!PhantomConstaModel.open(c,mon+2,1300);
        PhantomConstaModel.attend(c,List.of("Tank","Heal","Buff","Bow","Sub"),400);
        end=end(c,HOLD);
        assert end.held&&end.lost.isEmpty()&&c.seat("Rain").missed==1&&c.seat("Bow").missed==0&&c.seat("Sub")==null&&c.guest("Sub").evenings==1;

        // Третий — вернулся на то же место, состав прежний.
        c=restart(c);
        end=night(c,mon+4,"Tank","Heal","Buff","Bow","Rain");
        assert end.held&&c.seat("Rain").missed==0&&c.seat("Rain").evenings==2&&c.seat("Rain").since==mon;
        assert c.seats.stream().map(s->s.name).toList().equals(List.of("Tank","Heal","Buff","Bow","Rain")):c.seats.size();
        assert c.evenings==3&&c.leader.equals("Tank");

        // Сервер неделю стоял: вечера не открывались, пропусков нет. Сорвавшийся сбор — тоже не пропуск.
        c=restart(c);
        end=night(c,mon+14,"Tank");
        assert !end.held&&c.failed==1&&c.seat("Rain").missed==0&&c.seat("Heal").missed==0;
        // Один свой с двумя заменами вечера не делают.
        assert PhantomConstaModel.open(c,mon+16,1200);
        for(String n:List.of("S1","S2"))PhantomConstaModel.invite(c,one(n,PhantomConstaModel.Role.DAMAGE,40),"",person);
        PhantomConstaModel.attend(c,List.of("Tank","S1","S2"),700);
        assert !end(c,HOLD).held&&c.failed==2;

        // Срок удержания: два пропуска — место держат, третий — отдают. Лидер так же, ведёт следующий.
        long day=mon+21;
        assert night(c,day,"Heal","Buff","Bow").lost.isEmpty()&&night(c,day+2,"Heal","Buff","Bow").lost.isEmpty()&&c.seat("Rain").missed==2;
        assert c.failed==0:"собрались — счёт срывов заново";
        end=night(c,day+4,"Heal","Buff","Bow");
        assert end.lost.stream().map(s->s.name).toList().equals(List.of("Tank","Rain"))&&c.seat("Rain")==null;
        assert end.leader.equals("Bow")&&c.leader.equals("Bow"):"лекарь пати не ведёт: "+c.leader;
        assert PhantomConstaModel.room(c,PhantomConstaModel.Role.DAMAGE,true,MAX,LIVE);

        // Проба: на первый сбор можно не прийти, на второй — уже нет.
        PhantomConstaModel.admit(c,one("Snow",PhantomConstaModel.Role.TANK,41),true,true,day+5,MAX,LIVE,person);
        assert night(c,day+7,"Heal","Buff","Bow").lost.isEmpty();
        assert night(c,day+9,"Heal","Buff","Bow").lost.size()==1;
        // Взяли в день сбора: этот вечер пропуском не считается.
        PhantomConstaModel.admit(c,one("Snow",PhantomConstaModel.Role.TANK,41),true,false,day+11,MAX,LIVE,person);
        night(c,day+11,"Heal","Buff","Bow");assert c.seat("Snow").missed==0;

        // Гость: два вечера на пустом месте — свой; место танка занял живой — пешку-танка насовсем не берут.
        for(int i=0;i<2;i++){
            assert PhantomConstaModel.open(c,day+14+i*2,1200);
            PhantomConstaModel.invite(c,one("Wolf",PhantomConstaModel.Role.DAMAGE,41),"",person);
            PhantomConstaModel.invite(c,one("Rock",PhantomConstaModel.Role.TANK,41),"Snow",person);
            PhantomConstaModel.attend(c,List.of("Heal","Buff","Bow","Wolf","Rock"),700);
            end(c,30);
        }
        assert c.seat("Wolf")!=null&&c.seat("Rock")==null&&c.guest("Rock").evenings==2;

        // Гость, у которого уже есть место в другой консте, второго не получает.
        assert PhantomConstaModel.open(c,day+18,1200);
        PhantomConstaModel.invite(c,one("Deer",PhantomConstaModel.Role.DAMAGE,41),"",person);c.guest("Deer").evenings=5;
        PhantomConstaModel.attend(c,List.of("Heal","Buff","Bow","Wolf","Deer"),700);c.worked=9000;
        PhantomConstaModel.close(c,30,MAX,LIVE,person,n->!n.equals("Deer"),true);
        assert c.seat("Deer")==null&&c.seat("Wolf").missed==0&&c.guest("Deer").evenings==6;

        // Прерванный вечер: кто был — был, остальным ни пропуска, ни срыва.
        for(int i=0;i<4;i++){
            final var cut=make();cut.seat("Bow").missed=1;assert PhantomConstaModel.open(cut,mon,1200);
            if(i<2)PhantomConstaModel.attend(cut,List.of("Tank","Heal","Buff"),700);
            cut.worked=i%2==0?PhantomConstaModel.WORKED-1:9000;final var back=restart(cut);assert back.worked==cut.worked;
            PhantomConstaModel.close(back,HOLD,MAX,LIVE,person,n->true,i%2==0);
            assert back.failed==0&&back.seat("Bow").missed==1&&back.evenings==(i<2?1:0)&&back.closed==mon&&back.worked==0:i;
        }

        // Места живых: и по ключу, и по пределу пати.
        final var full=make();
        for(int i=0;i<3;i++)assert PhantomConstaModel.admit(full,one("Ax"+i,PhantomConstaModel.Role.DAMAGE,41),false,false,1,MAX,LIVE,person)!=null;
        for(String n:List.of("Rain","Snow"))assert PhantomConstaModel.admit(full,one(n,PhantomConstaModel.Role.DAMAGE,41),true,false,1,MAX,LIVE,person)!=null;
        assert full.seats.size()==MAX&&PhantomConstaModel.freeLive(full,MAX,4)==0&&!PhantomConstaModel.room(full,PhantomConstaModel.Role.DAMAGE,true,MAX,4);
        PhantomConstaModel.remove(full,"Ax0");assert PhantomConstaModel.freeLive(full,MAX,4)==1&&PhantomConstaModel.freeLive(full,MAX,2)==0;

        // Две персоны одной личности: ни место, ни замена, ни основание.
        final UnaryOperator<String> twins=n->n.toLowerCase().replace("alt","");
        assert PhantomConstaModel.admit(c,one("AltWolf",PhantomConstaModel.Role.DAMAGE,41),false,false,1,MAX,LIVE,twins)==null;
        assert PhantomConstaModel.invite(c,one("AltWolf",PhantomConstaModel.Role.DAMAGE,41),"",twins)==null;
        assert PhantomConstaModel.invite(c,one("Fox",PhantomConstaModel.Role.DAMAGE,41),"",twins)!=null;
        assert PhantomConstaModel.invite(c,one("AltFox",PhantomConstaModel.Role.DAMAGE,41),"",twins)==null:"сегодня в составе его второй персонаж";
        assert PhantomConstaModel.admit(c,one("AltWolf",PhantomConstaModel.Role.DAMAGE,41),false,false,1,MAX,LIVE,person)!=null:"по умолчанию личность = персонаж";

        // Основание: роли вперёд, враг и далёкий уровень не идут, меньше трёх — не конста.
        final var pool=List.of(one("D1",PhantomConstaModel.Role.DAMAGE,40),one("D2",PhantomConstaModel.Role.DAMAGE,40),one("H1",PhantomConstaModel.Role.HEALER,41),one("H2",PhantomConstaModel.Role.HEALER,41),one("Foe",PhantomConstaModel.Role.TANK,40),one("Far",PhantomConstaModel.Role.BUFFER,60),one("AltD1",PhantomConstaModel.Role.DAMAGE,40),one("New",PhantomConstaModel.Role.TANK,40));
        // Foe дружит с D2, но враг D1, а тот уже в составе.
        final PhantomConstaModel.Bond bond=(x,y)->x.equals("Foe")||y.equals("Foe")?(x+y).contains("D1")?-1:(x+y).contains("D2")?3:1:x.equals("New")||y.equals("New")?1:3;
        final var team=PhantomConstaModel.compose(one("Core",PhantomConstaModel.Role.HEALER,40),pool,bond,2,5,MAX,LIVE,twins).stream().map(x->x.name()).toList();
        assert team.size()==3&&team.get(0).equals("D1")&&team.contains("Core")&&team.contains("D2"):team;
        assert PhantomConstaModel.compose(one("Core",PhantomConstaModel.Role.HEALER,40),pool.subList(0,1),bond,2,5,MAX,LIVE,twins).isEmpty();

        // Расписание — когда основатели играют: будни после 21:00, среда закрыта.
        final var plan=new PhantomConstaModel.Consta(1);
        PhantomConstaModel.schedule(plan,List.of("A","B"),(n,d,m)->m>=1260&&Math.floorMod(d+3,7)<4&&Math.floorMod(d+3,7)!=2,1000,5,150);
        assert plan.start>=1260&&plan.days==0b0001011:plan.start+" "+plan.days;

        // Общая цель: всем дорасти; расти некуда — вечера.
        final var g=make();PhantomConstaModel.aim(g,80);
        assert g.target==45&&!PhantomConstaModel.reached(g);
        g.seats.forEach(s->s.level=45);assert PhantomConstaModel.reached(g)&&PhantomConstaModel.progress(g)==4;
        g.seat("Heal").level=44;assert !PhantomConstaModel.reached(g);
        g.seats.forEach(s->s.level=80);PhantomConstaModel.aim(g,80);assert g.goal==PhantomConstaModel.Goal.EVENINGS&&g.target==10;

        // Распад: меньше трёх пешек или шесть сорванных сборов.
        assert !PhantomConstaModel.broken(g);g.failed=6;assert PhantomConstaModel.broken(g);g.failed=0;
        PhantomConstaModel.remove(g,"Heal");assert !PhantomConstaModel.broken(g);PhantomConstaModel.remove(g,"Bow");assert PhantomConstaModel.broken(g);

        // Кривые записи: шапка — нет консты, место — нет одного места.
        for(String bad:new String[]{null,"","1","2:Tank:21:1200:150:LEVEL:45:0:0:100:0:0","1:Tank:0:1200:150:LEVEL:45:0:0:100:0:0","1:Tank:21:9999:150:LEVEL:45:0:0:100:0:0","1:Tank:21:1200:150:NOPE:45:0:0:100:0:0","1::21:1200:150:LEVEL:45:0:0:100:0:0"})
            assert PhantomConstaModel.decode(3,bad)==null:bad;
        final var part=PhantomConstaModel.decode(3,"1:Gone:21:1200:150:LEVEL:45:0:0:100:0:0;s:Heal:0:HEALER:40:1:1:0:0:0:0;s:Bow:0:DAMAGE:x:1:1:0:0:0:0;s:Ax:0:DAMAGE:40:1:1:0:0:0:0;s:");
        assert part.seats.size()==2&&part.leader.equals("Ax");
        assert PhantomConstaModel.join(List.of("3|a","b"))==null&&PhantomConstaModel.join(List.of("1|a","старый хвост")).equals("a")&&PhantomConstaModel.join(List.of())==null;

        // Кто с кем играет: счёт, забывание, предел.
        String s="";
        for(int i=0;i<3;i++)s=PhantomConstaModel.bond(s,7,200);
        s=PhantomConstaModel.bond(s,8,190);
        assert PhantomConstaModel.bonds(s,200).get(7)[0]==3&&!PhantomConstaModel.bonds(s,215).containsKey(8)&&PhantomConstaModel.bonds(s,215).containsKey(7);
        for(int i=100;i<130;i++)s=PhantomConstaModel.bond(s,i,201);
        assert PhantomConstaModel.bonds(s,201).size()==12&&PhantomConstaModel.bonds(s,201).containsKey(7)&&PhantomConstaModel.bonds("x;1:2;3:a:b;:::",1).isEmpty();
    }
}
"""

BRIDGE_CHECK = r"""
import java.time.*;
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Clock {static long now=LocalDate.of(2026,12,21).atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();}
class Check {
    static void first(List<Player> cores){cores.sort(Comparator.comparing(p->!p.name.equals("@LEAD@")));}
    static PhantomConsta consta=PhantomConsta.getInstance();
    static Map<String,Player> all=new LinkedHashMap<>();
    static Player add(int id,String n,boolean bot,String role,int level){final var p=new Player(id,n,bot,role,level);all.put(n,p);World.put(p);return p;}
    static List<Player> hunting(){return new ArrayList<>(all.values().stream().filter(p->p.bot&&World.ids.containsKey(p.id)&&p.party==null&&!p.town).toList());}
    static void pass(int minutes){for(int i=0;i<minutes*2;i++){Clock.now+=30_000;Parties.check();consta.control(hunting(),Clock.now);for(Player p:all.values())assert !PhantomConsta.calling(p.name);}}
    static void until(long at){while(Clock.now<at){final var c=consta.all().isEmpty()?null:consta.all().get(0);if(c==null||c.open==0){Clock.now=Math.min(at,Clock.now+600_000);Parties.check();consta.control(hunting(),Clock.now);}else pass(1);}}
    static PhantomConstaModel.Consta one(){return consta.all().get(0);}
    static long begins(){return PhantomConsta.nextAt(one(),Clock.now);}
    // Новый процесс: в памяти пусто, пати распались, переменные — строками из базы.
    static void restart(){
        GlobalVariablesManager.vars.clear();PhantomGlobals.db.forEach((k,v)->GlobalVariablesManager.vars.put(k,String.valueOf(v)));
        Parties.groups.clear();all.values().forEach(p->p.party=null);
        consta=new PhantomConsta();
    }
    static boolean with(Player p,String lead){return p.party!=null&&p.party.leader.name.equals(lead);}
    static void bonds(Player... ps){for(var x:ps)for(var y:ps)if(x!=y&&x.bot)for(int i=0;i<2;i++)PhantomConsta.note(x,y);}
    static String names(){return String.join(",",one().seats.stream().map(s->s.name).toList());}

    public static void main(String[] a){
        Logger.getLogger("PhantomConsta").setLevel(Level.WARNING);
        final Player tank=add(1,"Tank",true,"TANK",41),heal=add(2,"Heal",true,"HEALER",40),buff=add(3,"Buff",true,"BUFFER",40),bow=add(4,"Bow",true,"DAMAGE",42);
        final Player spare=add(5,"Spare",true,"DAMAGE",41),rock=add(6,"Rock",true,"TANK",41),far=add(7,"Far",true,"DAMAGE",70);
        final Player rain=add(50,"Rain",false,"DAMAGE",41),snow=add(51,"Snow",false,"DAMAGE",41),low=add(52,"Low",false,"DAMAGE",20);

        // Ключ выключен: ни счёта, ни конст, список не тронут.
        bonds(tank,heal,buff,bow);
        assert tank.vars.isEmpty();
        var list=hunting();consta.control(list,Clock.now);assert list.size()==7&&consta.all().isEmpty();
        assert consta.apply(rain,1)==PhantomConsta.Answer.OFF&&!PhantomConsta.due("Tank",Clock.now);

        // Сложилась сама из тех, кто часто вместе; одиночки не попали.
        PhantomHuntersConfig.HUNTER_CONSTA=true;
        bonds(tank,heal,buff,bow);
        pass(15);
        assert consta.all().size()==1&&one().seats.size()==4&&one().seat("Spare")==null&&one().leader.equals("@LEAD@"):consta.all().size();
        assert Integer.bitCount(one().days)==3&&one().target==45&&PhantomChat.shouts==1;
        final String lead=one().leader;
        final int id=one().id;

        // Просится: чужой уровень, обида, мест нет; знакомого — сразу насовсем, незнакомого — на пробу.
        assert consta.apply(low,id)==PhantomConsta.Answer.LEVEL&&consta.apply(rain,99)==PhantomConsta.Answer.FULL&&consta.apply(tank,id)==PhantomConsta.Answer.OFF;
        PhantomRelations.grudge=2;assert consta.apply(rain,id)==PhantomConsta.Answer.REFUSED;PhantomRelations.grudge=0;
        PhantomHuntersConfig.HUNTER_CONSTA_LIVE_SEATS=0;assert consta.apply(rain,id)==PhantomConsta.Answer.FULL;PhantomHuntersConfig.HUNTER_CONSTA_LIVE_SEATS=2;
        PhantomConsta.note(heal,rain);
        assert consta.apply(rain,id)==PhantomConsta.Answer.TAKEN&&consta.apply(rain,id)==PhantomConsta.Answer.ALREADY;
        assert consta.apply(snow,id)==PhantomConsta.Answer.TRIAL&&one().seat("Snow").trial&&consta.leave(snow)&&one().seat("Snow")==null&&!consta.leave(snow);
        assert PhantomConsta.waits("Heal")==PhantomConsta.getInstance().all().stream().anyMatch(c->c.seat("Heal")!=null);
        assert consta.of("rain")!=null&&PhantomConsta.person("Rain").equals("rain");

        // Вечер первый: за полчаса напомнил, все свои в пати, живого позвали на его место, рейду достались только чужие.
        PhantomChat.said.clear();
        until(begins()-600_000);
        assert PhantomChat.said.equals(List.of("CONSTA_REMIND")):PhantomChat.said;
        rain.accepts=true;
        until(begins()+600_000);
        list=hunting();consta.control(list,Clock.now);
        for(Player p:List.of(tank,heal,buff,bow,rain))assert with(p,lead):p.name;
        assert !list.contains(tank)&&!list.contains(bow);
        // Пустое место урона закрыла замена, знакомый танк второму танку места не отдал.
        pass(20);
        assert with(spare,lead)&&one().guest("Spare").here&&rock.party==null&&far.party==null:one().guests.keySet();
        until(begins()+151*60_000L);
        assert one().open==0&&one().evenings==1&&one().seat("Rain").evenings==1&&one().seat("Rain").missed==0&&tank.party==null:one().evenings;
        final String before=names();
        restart();

        // За неделю лекарь отстал на восемь уровней: своего всё равно берут.
        heal.level=all.get(lead).level-8;
        // Вечер второй: игрока нет, посреди вечера перезапуск. Место за ним.
        World.drop(rain);rain.party=null;
        final long second=begins();
        until(second+30*60_000L);
        assert with(heal,lead)&&one().open!=0;
        restart();
        assert one().open!=0&&one().seat("Heal").tonight>600:"время вечера из базы";
        until(second+151*60_000L);
        assert one().evenings==2&&one().seat("Rain").missed==1&&one().seat("Heal").missed==0&&names().startsWith(before):names();
        restart();

        // Вечер третий: вернулся — позвали на прежнее место, обрадовались, состав прежний.
        World.put(rain);PhantomChat.said.clear();
        final long third=begins();
        assert third>second;
        until(third+20*60_000L);
        assert with(rain,lead)&&PhantomChat.said.contains("CONSTA_BACK"):PhantomChat.said;
        until(third+151*60_000L);
        assert one().seat("Rain").missed==0&&one().seat("Rain").evenings==2&&names().startsWith(before)&&one().evenings==3;

        // Вечер четвёртый: лидера нет в игре — ведёт другой; танка заменил чужой; лидер пришёл — место его, замена уступила лишь при полной пати.
        final Player boss=all.get(lead);
        World.drop(boss);boss.party=null;
        final long fourth=begins();
        until(fourth+5*60_000L);
        assert heal.party==null:"десять минут ждут лидера";
        list=hunting();assert list.contains(heal);consta.control(list,Clock.now);assert !list.contains(heal)&&list.contains(far):"рейду своих не отдают";
        assert !PhantomConsta.calling("Heal");
        until(fourth+25*60_000L);
        final String deputy=heal.party.leader.name;
        assert !deputy.equals(lead)&&with(rain,deputy):deputy;
        World.put(boss);pass(3);
        assert with(boss,deputy)&&one().leader.equals(lead);
        // Полная пати: живой вышел в туалет с другим вечером — вернулся по «Иду».
        rain.accepts=false;rain.party.members.remove(rain);rain.party=null;
        final int asks=PhantomCompat.asks;
        pass(20);assert PhantomCompat.asks==asks:"вышел сам — не навязываемся";
        rain.accepts=true;assert consta.come(rain)==PhantomConsta.Come.ASKED&&with(rain,deputy);
        // Пати полна чужими — для своего место найдётся.
        rain.party.members.remove(rain);rain.party=null;
        PhantomCompat.max=heal.party.members.size();
        final boolean guests=one().guests.values().stream().anyMatch(g->g.here);
        assert guests||!lead.equals("Tank"):"танка подменяет Rock";
        assert (consta.come(rain)==PhantomConsta.Come.ASKED)==guests&&with(rain,deputy)==guests&&heal.party.members.size()==PhantomCompat.max:"уступает замена, а не свой";
        PhantomCompat.max=9;

        // Выключили посреди вечера: пати расходится, запись цела; включили — вечер продолжается.
        final String kept=PhantomConstaModel.encode(one());
        PhantomHuntersConfig.HUNTER_CONSTA=false;pass(2);
        assert heal.party==null&&PhantomConstaModel.encode(one()).equals(kept)&&!PhantomConsta.due("Heal",Clock.now);
        PhantomHuntersConfig.HUNTER_CONSTA=true;pass(15);
        assert heal.party!=null&&heal.party.members.contains(buff);
        until(fourth+151*60_000L);

        // С живым часто ходят, а место есть — зовут сами, но один раз.
        for(int i=0;i<2;i++)PhantomConsta.note(heal,snow);
        PhantomChat.said.clear();pass(20);
        assert Collections.frequency(PhantomChat.said,"CONSTA_OFFER")==1:PhantomChat.said;

        // Мозги, статус, уровни своих.
        final var sb=new StringBuilder();consta.json(sb,heal,rain);
        assert sb.toString().contains("\"member\":true,\"trial\":false")&&sb.toString().endsWith("},"):sb;
        sb.setLength(0);consta.json(sb,far,rain);assert sb.isEmpty();
        sb.setLength(0);consta.status(sb,Clock.now);assert sb.toString().startsWith(",\"constas\":[{\"id\":")&&sb.toString().endsWith("]}]"):sb;

        // Ушла насовсем пешка — место свободно; осталось двое — консты больше нет, в базе пусто.
        PhantomLifecycle.gone.addAll(List.of("Heal","Buff","Bow","Spare","Rock"));pass(1);
        assert consta.all().isEmpty()&&GlobalVariablesManager.vars.isEmpty()&&PhantomGlobals.db.isEmpty():GlobalVariablesManager.vars;
        assert rain.told.size()==1&&rain.told.get(0).contains("распалась"):rain.told;
        assert consta.of("Rain")==null&&!consta.leave(rain);

        // Кривая запись не роняет остальных и не затирается новой констой.
        PhantomGlobals.db.put("L2HubConsta_1_0","мусор");restart();
        Logger.getLogger("PhantomConsta").setLevel(Level.OFF);
        assert consta.all().isEmpty();
        PhantomLifecycle.gone.clear();pass(15);
        assert consta.all().size()==1&&one().id==2&&GlobalVariablesManager.vars.get("L2HubConsta_1_0").equals("мусор");
    }
}
class Parties {
    static Map<Integer,Long> groups=new HashMap<>();
    static void check(){
        for(int id:List.copyOf(groups.keySet())){
            final Player p=World.getPlayer(id);
            if(p==null||p.party==null||p.party.members.size()<2||Clock.now>=groups.get(id)||!PhantomConsta.enabled()){groups.remove(id);final Party party=Check.all.values().stream().filter(x->x.id==id).findFirst().get().party;if(party!=null)for(var m:List.copyOf(party.members))m.party=null;}
        }
    }
}
class Party {
    Player leader;final List<Player> members=new ArrayList<>();
    Party(Player p){leader=p;members.add(p);}
    List<Player> getMembers(){return members;}Player getLeader(){return leader;}int getMemberCount(){return members.size();}
}
class PlayerClass {String name="FIGHTER";String name(){return name;}}
class Player {
    final int id;String name;final String role;final boolean bot;int level;Party party;boolean town,accepts,busy;final List<String> told=new ArrayList<>();
    boolean isProcessingRequest(){return busy;}void sendMessage(String s){told.add(s);}
    final Map<String,Object> vars=new HashMap<>();
    Player(int i,String n,boolean b,String r,int l){id=i;name=n;bot=b;role=r;level=l;}
    int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}boolean isInParty(){return party!=null;}Party getParty(){return party;}
    boolean isOnline(){return World.ids.containsKey(id);}boolean isInOlympiadMode(){return false;}boolean isTeleporting(){return false;}int getInstanceId(){return 0;}boolean isCursedWeaponEquipped(){return false;}
    Object getClan(){return null;}Player getVariables(){return this;}PlayerClass getPlayerClass(){return new PlayerClass();}
    String getString(String k,String o){return (String)vars.getOrDefault(k,o);}void set(String k,Object v){vars.put(k,v);}
}
class PhantomHunterParty {
    static PhantomHunterParty getInstance(){return new PhantomHunterParty();}
    boolean isConsta(Player p){return Parties.groups.containsKey(p.id);}boolean spare(Player p){return false;}
    void pull(Player p,long now){if(p.party!=null){p.party.members.remove(p);p.party=null;}}
    void leaderLeaves(Player p,long now){}
    boolean gather(Player l,Player m,long until,long now){
        assert !m.isInParty()&&until>now;
        // Как PhantomCompanionManager.onInvited: дальше пяти уровней — только свой по консте.
        assert PhantomConsta.calling(m.name)==(Check.consta.of(m.name)!=null):m.name;
        if(Math.abs(l.level-m.level)>5&&!PhantomConsta.calling(m.name))return false;
        if(PhantomCompat.availablePartySlots(l)==0)return false;
        if(l.party==null){l.party=new Party(l);Parties.groups.put(l.id,until);}
        l.party.members.add(m);m.party=l.party;return true;
    }
}
class PhantomCompat {
    static int asks,max=9,partyMax=9;static int partyMax(){return partyMax;}static int availablePartySlots(Player p){return p.party==null?max-1:Math.max(0,max-p.party.members.size());}
    static boolean askJoinParty(Player l,Player p){asks++;if(p.accepts){assert l.party.members.size()<max;l.party.members.add(p);p.party=l.party;}return true;}
    static boolean atWar(Object a,Object b){return false;}
}
class PhantomDreamModel {enum Kind {CONSTA}}
class PhantomDreams {static boolean wants(Player p,PhantomDreamModel.Kind k){return false;}}
class PhantomHuntersConfig {static boolean HUNTER_CONSTA;static int HUNTER_CONSTA_MAX=1,HUNTER_CONSTA_LIVE_SEATS=2,HUNTER_CONSTA_HOLD=5,DAILY_RHYTHM_SHIFT=3;}
class PhantomPersons {static final Map<String,String> twins=new HashMap<>();static String person(String n){return twins.containsValue(n)?twins.entrySet().stream().filter(e->e.getValue().equals(n)).findFirst().get().getKey():n;}static String other(String n){return twins.containsKey(n)?twins.get(n):person(n).equals(n)?null:person(n);}}
class PhantomDayCycle {
    static LocalDateTime at(long now){return LocalDateTime.ofInstant(Instant.ofEpochMilli(now),ZoneId.systemDefault()).plusHours(PhantomHuntersConfig.DAILY_RHYTHM_SHIFT);}
    static long day(long now){return at(now).toLocalDate().toEpochDay();}static int minuteOfDay(long now){return at(now).getHour()*60+at(now).getMinute();}
    static boolean enabled(){return true;}static boolean wantsOnline(String n,long now){return minuteOfDay(now)>=1080;}
    static int mix(String n,long d,int salt,int bound){return Math.floorMod(n.hashCode()+(int)d*31+salt,bound);}
}
class World {
    static Map<Integer,Player> ids=new HashMap<>();
    static void put(Player p){ids.put(p.id,p);}static void drop(Player p){ids.remove(p.id);if(p.party!=null)p.party.members.remove(p);}
    static Player getPlayer(int id){return ids.get(id);}static Collection<Player> getPlayers(){return ids.values();}
    // Незнакомое имя ядро каждый раз ищет в базе: из тика так нельзя.
    static Player getPlayer(String n){throw new AssertionError("поиск по имени: "+n);}
}
class ExperienceData {static ExperienceData getInstance(){return new ExperienceData();}int getMaxLevel(){return 86;}}
class GlobalVariablesManager {
    static Map<String,Object> vars=new ConcurrentHashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
    Map<String,Object> getSet(){return vars;}void set(String k,Object v){assert String.valueOf(v).length()<=255;vars.put(k,v);}void remove(String k){vars.remove(k);}
}
// В базу попадает только то, что сохранили: перезапуск читает её, а не память.
class PhantomGlobals {static Map<String,Object> db=new HashMap<>();static boolean save(String... names){assert names.length>0;for(String n:names){final Object v=GlobalVariablesManager.vars.get(n);if(v==null)db.remove(n);else db.put(n,v);}return true;}}
class SQLException extends Exception {}
class DatabaseFactory {static boolean down;static int asked;static Connection getConnection() throws SQLException{if(down)throw new SQLException();return new Connection();}}
class Connection implements AutoCloseable {PreparedStatement prepareStatement(String s){return new PreparedStatement();}public void close(){}}
class PreparedStatement implements AutoCloseable {int id;void setInt(int i,int v){id=v;}ResultSet executeQuery() throws SQLException{DatabaseFactory.asked++;return new ResultSet(Check.all.values().stream().filter(p->p.id==id).findFirst().orElse(null));}public void close(){}}
class ResultSet implements AutoCloseable {Player p;ResultSet(Player x){p=x;}boolean next(){return p!=null;}String getString(int i){return p.name;}public void close(){}}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.bot;}Player getPhantom(PhantomTemplate t){return World.ids.values().stream().filter(p->p.bot&&p.name.equals(t.name)).findFirst().orElse(null);}boolean isSecret(Player p){return false;}}
class PhantomTemplate {enum Role{HEALER,BUFFER,TANK,DAMAGE}final String name;final Role role;PhantomTemplate(String n,String r){name=n;role=Role.valueOf(r);}Role getRole(){return role;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){final Player p=Check.all.get(n);return p==null||!p.bot?null:new PhantomTemplate(n,p.role);}}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean isHunter(Player p){return p.bot;}boolean isHunting(Player p){return p.bot&&p.party==null&&!p.town;}boolean isSpare(String n){return false;}}
class PhantomNear {static PhantomNear getInstance(){return new PhantomNear();}boolean isLive(Player p){return !p.bot;}}
class PhantomThanatos {static boolean is(Player p){return false;}}
class PhantomLifecycle {static Set<String> gone=new HashSet<>();static PhantomLifecycle getInstance(){return new PhantomLifecycle();}boolean retired(String n){return gone.contains(n);}}
class PhantomRaid {static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;}}
class PhantomEvents {static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;}}
class PhantomOlympiad {static PhantomOlympiad getInstance(){return new PhantomOlympiad();}boolean isBusy(Player p){return false;}}
class PhantomTrade {static PhantomTrade getInstance(){return new PhantomTrade();}boolean holds(Player p){return false;}}
class PhantomBufferSets {static String classRole(Player p){return "FIGHTER";}}
class PhantomSaid {static void invited(Player a,Player b){}}
class PhantomRoles {static boolean buffsNeeded(){return false;}static String buffSeat(Player p){return "";}static String buffSeat(PhantomTemplate t){return "";}}
class PhantomRelations {static double grudge;static Player foe;static PhantomRelations getInstance(){return new PhantomRelations();}static String hater="Buff";boolean isEnemy(Player a,Player b){return b==foe&&a.name.equals(hater);}boolean isFriend(Player a,Player b){return false;}double grudge(Player h,Player p){return grudge;}}
class PhantomCompanionManager {static void partySay(Player p,String s){assert !s.isBlank();}}
class PhantomConstaCommand {static void register(){}}
class PhantomText {static String tr(String s){return s;}}
class PhantomChat {
    static List<String> said=new ArrayList<>();static int shouts;static PhantomChat getInstance(){return new PhantomChat();}
    void hunterEvent(Player h,Player p,String kind,String what,String line,long gap,boolean whisper){assert whisper&&h.bot&&!p.bot&&!line.isBlank();said.add(kind);}
    String hunterShout(Player h,String s){shouts++;return s;}
}
class ThreadPool {static void execute(Runnable r){r.run();}static void schedule(Runnable r,long after){}}
class Rnd {static int get(int n){return n-1;}}
"""


if __name__ == "__main__":
    unittest.main()
