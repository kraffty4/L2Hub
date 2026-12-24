"""История Танатоса, первая часть (docs/PHANTOMS.md, 4.227): новый мир, акты, счёт каждого живого, приговор, слова, реплики."""
import json
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

from l2hub import brain
from tests.test_free_buffs import CORE, JAVA, ROOT, java, method

PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def read(name):
    return (CORE / f"{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n")


OUTCAST = read("PhantomOutcast")

CHECK = "package " + PACKAGE + r""";
import java.util.*;import static org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.*;
public class Check{
static Bond days(int n){final Bond b=new Bond("");for(int i=1;i<=n;i++)b.good(i);return b;}
public static void main(String[] a){
// Акты: щелчок на 25-м, раньше — только если друга убили, а никто из живых не вступился; перелом на 40-м.
assert next(Act.BEGGAR,24,Friend.WITH,false,true)==Act.BEGGAR&&next(Act.BEGGAR,25,Friend.WITH,false,false)==Act.BITTER;
assert next(Act.BEGGAR,25,Friend.WITH,false,true)==Act.BEGGAR:"сцена с другом ещё впереди";
assert next(Act.BEGGAR,20,Friend.DEAD,false,false)==Act.BITTER&&next(Act.BEGGAR,20,Friend.DEAD,true,false)==Act.BEGGAR;
assert next(Act.BEGGAR,20,Friend.SAVED,false,false)==Act.BEGGAR;
assert next(Act.BITTER,39,Friend.DEAD,false,false)==Act.BITTER&&next(Act.BITTER,40,Friend.WITH,true,false)==Act.REAPER;
assert next(Act.BEGGAR,85,Friend.WITH,false,false)==Act.BITTER:"через акт не прыгает";
assert next(Act.NONE,85,Friend.DEAD,false,false)==Act.NONE&&next(Act.REAPER,1,Friend.WITH,false,false)==Act.REAPER;
assert cap(Act.BEGGAR)==19&&cap(Act.BITTER)==39&&cap(Act.REAPER)>85;
// Мир: назад не идёт, запись переживает перезапуск, чужие ключи следующей версии целы.
final World w=new World("");assert w.act()==Act.NONE&&w.fate()==Friend.WITH;w.act(Act.BEGGAR);assert w.grew(23)&&!w.grew(23)&&!w.grew(5)&&w.peak()==23;
w.friend("Tihon");w.chief("Zloy");w.fate(Friend.DEAD);w.defend();
final World again=new World(w.encode()+",trial=2");assert again.act()==Act.BEGGAR&&again.peak()==23&&again.friend().equals("Tihon")&&again.chief().equals("Zloy")&&again.fate()==Friend.DEAD&&again.defended()&&again.encode().endsWith("trial=2");
assert new World("a=ЧУЖОЕ,p=x,,=").act()==Act.NONE&&new World(null).peak()==0;
// Приговор: пять разных дней и заступничество; за один день дружбу не купить.
final Bond rich=new Bond("");for(int i=0;i<50;i++){rich.good(7);rich.gave(1000000);}assert rich.good()==1&&rich.adena()==50000000&&rich.judge()==Verdict.STRANGER;
assert days(6).judge()==Verdict.STRANGER:"без заступничества";
final Bond four=days(3);four.stand(4);assert four.good()==4&&four.judge()==Verdict.STRANGER;
final Bond friend=days(4);friend.stand(5);friend.stand(5);assert friend.good()==5&&friend.stood()==2&&friend.judge()==Verdict.FRIEND;
// Приговор один раз: после перелома добро его не меняет, предательство — навсегда.
final Bond late=new Bond("");assert late.judge()==Verdict.STRANGER;for(int i=1;i<9;i++)late.stand(i);assert late.judge()==Verdict.STRANGER;
friend.betray();assert friend.judge()==Verdict.BETRAYER&&new Bond(friend.encode()).judge()==Verdict.BETRAYER;
// Обидел: слова — раз в день, убийство — каждый раз; враг — кто обидел больше, чем помог.
final Bond foe=new Bond("");assert foe.harm(1,1,true)&&!foe.harm(1,1,true)&&foe.harm()==1;assert foe.harm(1,2,false)&&foe.harm(1,2,false)&&foe.harm()==5&&foe.judge()==Verdict.FOE;
final Bond once=new Bond("");once.harm(1,1,true);assert once.judge()==Verdict.STRANGER;
final Bond mixed=days(5);mixed.stand(6);mixed.harm(6,2,false);assert mixed.judge()==Verdict.FRIEND;final Bond bad=days(5);bad.stand(6);bad.harm(6,2,false);bad.harm(6,2,false);assert bad.judge()==Verdict.STRANGER;
// Раз в три часа игры, первый раз — через час; счёт игры переживает запись.
Bond v=new Bond("");assert !v.visitDue();v.play(3600000);assert v.visitDue();v.visited();assert !v.visitDue();v=new Bond(v.encode());v.play(10799999);assert !v.visitDue();v.play(1);assert v.visitDue();
// Характер — по вспыльчивости из таблицы пешек.
assert attitude(1.5)==Attitude.EVIL&&attitude(0.5)==Attitude.KIND&&attitude(1)==Attitude.PLAIN&&attitude(1.2)==Attitude.PLAIN;
// Имена: 255 знаков в базе, кто травил больше — остаётся.
final Map<String,Integer> foes=new LinkedHashMap<>();for(int i=0;i<60;i++)foes.put("VeryLongName"+i,i+1);final String stored=names(foes);
assert stored.length()<=VALUE_MAX&&stored.startsWith("VeryLongName59:60,");assert names(stored).get("VeryLongName59")==60&&names("Zloy:3,x,:1,Bad:y").equals(Map.of("Zloy",3));
for(String s:new String[]{"отстань от него","Отвалите от пацана!","хватит уже","не трогай его","не бейте его","чё вы к нему пристали","leave him alone","back off","отвали от него, урод"})assert defends(s)&&!insults(s):s;
for(String s:new String[]{"привет","дай адены","не ходи туда","кто на кач?"})assert !defends(s):s;
for(String s:new String[]{"ну ты лох","вали отсюда","иди лесом, попрошайка","get lost"})assert insults(s):s;
for(String s:new String[]{"держи адену","иди к волкам у деревни","плохо быть нубом"})assert !insults(s):s;
for(String s:new String[]{"кто такой Танатос?","что за нытик","про Thanatos слышал?"})assert named(s):s;assert !named("пойдём ныть вместе");
for(String s:new String[]{"а где он","а кто он?","расскажи","Vovan, подробнее","за что?","почему он ушёл?","where is he?","tell me about him"})assert asksMore(s):s;for(String s:new String[]{"почём отдашь?","где фармишь?","го в пати?","ок","кто на кач?","что продаёшь?"})assert !asksMore(s):s;
for(String s:new String[]{"отвали, нытик","хватит ныть","отстань от меня","Танатос, вали","back off, beggar"})assert atHim(s):s;for(String s:new String[]{"отстаньте от нытика","не трогайте попрошайку","отвали от него, урод","заткнитесь","отстаньте от Танатоса","не трогайте нуба"})assert !atHim(s)&&defends(s):s;
// Заступничество обидой не пишется: приговор окончательный, а сомнительное — ни то ни другое.
for(String s:new String[]{"не бейте, он же нуб","отстаньте, он же нуб","хватит, он ещё нуб","Танатос, не бойся. отвалите, уроды","Thanatos со мной, отстаньте","отвалите от пацана, лох","оставь новичка, лох","back off, loser","stop bullying the noob","отвали, лох","Танатос, не бойся. отвали, урод","не ной, он со мной. отстаньте"})assert defends(s)&&!atHim(s):s;
for(String s:new String[]{"не бейте, он же нуб","Танатос, не бойся. отвалите, уроды","Thanatos со мной, отстаньте","отвалите от пацана, лох","stop bullying the noob"})assert to(s)==To.OTHERS&&!wrongs(s):s;assert to("back off, loser")==To.OTHERS;
for(String s:new String[]{"Танатос, привет! отвали уже","не ной. отстаньте"})assert to(s)==To.DOUBT:s;for(String s:new String[]{"отвали, лох","ну ты лох","хватит ныть","отвали, нытик"})assert wrongs(s):s;assert !wrongs("отвали");
// К рождению Танатоса уже был взрослым — история не о нём; первый игрок создан раньше, но мал.
final Bond old=new Bond("");assert old.meet(45,100,200)&&old.veteran()&&!old.meet(1,300,200);final Bond hero=new Bond("");assert hero.meet(3,100,200)&&!hero.veteran()&&!new Bond(hero.encode()).meet(45,100,200);assert new Bond("").meet(60,300,200);
for(String s:new String[]{"иди к волкам у деревни","go to the ruins"})assert advice(s):s;for(String s:new String[]{"хз","не знаю","вали отсюда лох"})assert !advice(s)||s.equals("не знаю"):s;
}}
"""


class Outcast(unittest.TestCase):
    @unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
    def test_model(self):
        with tempfile.TemporaryDirectory() as tmp:
            Path(tmp, "PhantomOutcastModel.java").write_text(read("PhantomOutcastModel"), encoding="utf-8")
            Path(tmp, "Check.java").write_text(CHECK, encoding="utf-8")
            for args in ([str(JAVA / "javac"), "-encoding", "UTF-8", "-d", ".", "PhantomOutcastModel.java", "Check.java"], [str(JAVA / "java"), "-ea", PACKAGE + ".Check"]):
                run = subprocess.run(args, cwd=tmp, capture_output=True, timeout=120)
                self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf-8", "replace")[-3000:])

    @unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
    def test_new_world(self):
        """Новый мир — ни одного персонажа в базе; решение принимается один раз, а если база молчит — не принимается."""
        java("Fresh", """
import java.util.*;import java.util.logging.*;
public class Fresh{enum Act{NONE,BEGGAR,BITTER,REAPER}
static class World{Act act=Act.NONE;World(String s){if(!s.isEmpty())act=Act.valueOf(s);}Act act(){return act;}void act(Act a){act=a;}String encode(){return act.name();}}
static class PhantomOutcastModel{static class World extends Fresh.World{World(String s){super(s);}}static Map<String,Integer> names(String s){return Map.of();}}
static class PhantomCompat{static boolean OUTCAST_STORY=true;}static class PhantomData{static PhantomData getInstance(){return new PhantomData();}Object getReaper(){return this;}}
static class GlobalVariablesManager{static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}String getString(String k,String d){return DB.getOrDefault(k,d);}}
static final Map<String,String> DB=new HashMap<>();static final Logger LOGGER=Logger.getLogger("t");static final String WORLD="w",FOES="f",KIND="k";static int count;
World _world=new PhantomOutcastModel.World("");Map<String,Integer> _foes=new HashMap<>(),_kind=new HashMap<>();
static int characters(){return count;}void dress(){}void save(){DB.put(WORLD,_world.encode());}
""" + method(OUTCAST, "	void start()") + """
static Act boot(int characters){count=characters;final Fresh f=new Fresh();f.start();return f._world.act();}
public static void main(String[] a){LOGGER.setLevel(Level.OFF);
assert boot(-1)==Act.NONE&&DB.isEmpty():"база не ответила";assert boot(0)==Act.BEGGAR;assert boot(700)==Act.BEGGAR:"новый мир остаётся новым";
DB.clear();assert boot(1)==Act.NONE;assert boot(0)==Act.NONE:"начатый мир остаётся как был";
DB.clear();PhantomCompat.OUTCAST_STORY=false;assert boot(0)==Act.NONE&&DB.isEmpty();}}
""")

    def test_wiring(self):
        manager = read("PhantomManager")
        start = method(manager, "public void onServerStart()")
        self.assertLess(start.index("PhantomOutcast.getInstance().start()"), start.index("restore();"))
        hunters = read("PhantomHunterManager")
        # Ни окна, ни таблицы мест: лаунчер о нём не узнаёт, предел охотников его не касается.
        for signature in ("private void writeStatus(", "List<String> tableNames()", "public boolean isHunting("):
            self.assertIn("PhantomOutcast.child(", method(hunters, signature), signature)
        self.assertIn("new Hunter(template, -1)", hunters)
        self.assertIn("!template.getName().equals(_reaper.getName())", method(read("PhantomData"), "private List<PhantomTemplate> filter("))
        # Пока растёт, взрослый не выходит, а сам он не «жнец» ни для кого.
        self.assertIn("PhantomOutcast.getInstance().grown(now)", hunters)
        self.assertIn("!PhantomOutcast.child(player)", method(read("PhantomThanatos"), "public static boolean is("))
        for chronicle in MODS:
            compat = (ROOT / "phantoms" / chronicle / f"java/{PACKAGE.replace('.', '/')}/PhantomCompat.java").read_text(encoding="utf-8")
            self.assertIn(f"boolean OUTCAST_STORY = {'true' if chronicle == 'ct26_highfive' else 'false'};", compat, chronicle)

    def test_secret(self):
        """Решение автора: ни ключа, ни выключателя, ни строки в окне. Подсказки ini окно показывает, поэтому и самопроверки там нет."""
        for ini in (ROOT / "phantoms").glob("*/dist/game/config/**/*.ini"):
            self.assertNotRegex(ini.read_text(encoding="utf-8", errors="replace"), r"(?i)outcast", ini.name)
        for name in ("server_modes.json", "ui/i18n/keys_en.js", "ui/world.js", "ui/settings.js"):
            self.assertNotRegex((ROOT / "launcher/l2hub" / name).read_text(encoding="utf-8"), r"(?i)outcast", name)
        for text in re.findall(r"^#+ 4\.227.*$", (ROOT / "docs/PHANTOMS.md").read_text(encoding="utf-8"), re.M):
            self.assertIn("Танатос", text)

    def test_lines_have_english(self):
        speech = read("PhantomSpeech")
        arrays = [x for block in re.findall(r"_(?:LINES|RUMORS) =\s*\{(.*?)\};", OUTCAST, re.S) for x in re.findall(r'"([^"]+)"', block)]
        arrays += re.findall(r'PhantomSpeech\.format\("([^"]+)"', OUTCAST)
        self.assertGreater(len(arrays), 80)
        for line in arrays:
            if line != "...":
                self.assertIn(f'EN.put("{line}", ', speech)
                english = re.search(re.escape(f'EN.put("{line}", ') + r'"([^"]+)"', speech)[1]
                self.assertEqual(line.count("%s"), english.count("%s"), line)

    def test_brain(self):
        """Мозги знают его взрослым: пока растёт — другой промпт, другу и врагу — своя строка, старое ядро — как раньше."""
        him = brain.Brain.__new__(brain.Brain)
        him.personas = {"Thanatos": json.loads((ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubPhantomPersonas.json").read_text(encoding="utf-8"))["personas"]["Thanatos"]}
        him.cfg = {"alphabet": "cyrillic"}
        him.chronicle_name = "High Five"

        def prompt(stage=None):
            req = {"fpc": "Thanatos", "event": "whisper", "player": {"name": "Hero", "level": 12, "class": "ORC_FIGHTER"}, "reaper": {"level": 9, "class": "ORC_FIGHTER"}}
            return him.reaper_prompt(req if stage is None else req | {"stage": stage}, "", "")
        for stage in ("beggar", "bitter"):
            self.assertNotRegex(prompt(stage), r"(?i)жнец|единственный ПК|карма|забираешь")
            self.assertIn("Глудио", prompt(stage))
        self.assertEqual(prompt(), prompt(""))
        self.assertIn("жнец", prompt())
        self.assertIn("ты его не тронешь", prompt("friend"))
        self.assertIn("придёшь за ним", prompt("foe"))
        self.assertIn("не поверишь", prompt("betrayed"))


if __name__ == "__main__":
    unittest.main()
