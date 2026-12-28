# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27, файлы сборки High Five: банки в автобое, повторный старт TvT и мёртвые на арене, конец забега, навык у тренера,
телепорт доски с вардом. Куски патчей — настоящие, мир вокруг — заглушки."""
import re
import unittest
from pathlib import Path

try:
    from .test_audit_board import PATCHES, after
    from .test_free_buffs import JAVA, java, method
except ImportError:
    from test_audit_board import PATCHES, after
    from test_free_buffs import JAVA, java, method

ROOT = Path(__file__).resolve().parents[2]
POTIONS = "0787-autoplay-potion-slots.patch"
EVENTS = "0788-pvp-events-restart-and-dead.patch"
RACE = "0789-race-leaves-others-alone.patch"
SKILLS = "0790-skill-level-not-sold-twice.patch"
WARD = "0791-board-teleport-ward.patch"


def bare(source):
    """Полные имена классов — короткими: заглушки лежат в пакете по умолчанию."""
    return re.sub(r"\borg\.l2jmobius\.(?:[a-z0-9]+\.)+", "", source)


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class AuditPatchesTest(unittest.TestCase):
    def test_autoplay_drinks_when_separate_potions_are_off(self):
        use, play = after(POTIONS, "AutoUseTaskManager.java"), after(POTIONS, "AutoPlay.java")
        java("Potions", """
class Player{}
class AutoPotionsConfig{static boolean AUTO_POTIONS_ENABLED;}
class X10PlayerTools{static boolean live=true;static boolean managesPotions(Player p){return live;}}
public class Potions{""" + bare(method(use, "public static boolean separatePotions(")) + """
public static void main(String[] a){Player p=new Player();assert !separatePotions(p):"автопоты выключены владельцем — пьют слоты автобоя";
AutoPotionsConfig.AUTO_POTIONS_ENABLED=true;assert separatePotions(p):"включены — слоты молчат, даже если игрок их не запустил";
X10PlayerTools.live=false;assert !separatePotions(p):"у пешки свои слоты";}}
""")
        self.assertEqual(use.count("managesPotions("), 1)
        self.assertEqual(len(re.findall(r"if \(!?separatePotions\(player\) &&", use)), 3)
        self.assertNotIn("managesPotions(", play)
        self.assertEqual(play.count("AutoUseTaskManager.separatePotions(player)"), 3)

    def test_second_start_of_tvt_is_refused(self):
        start = after(EVENTS, "TvT.java")
        start = start[start.index("public boolean eventStart("):]
        java("Restart", """
class Player{}enum EventState{INACTIVE,PARTICIPATING,STARTED}
public class Restart{static EventState state=EventState.INACTIVE;static boolean IS_INACTIVE(){return state==EventState.INACTIVE;}static void setState(EventState s){state=s;}
""" + start + """return true;}
public static void main(String[] a){Restart t=new Restart();assert t.eventStart(null)&&state==EventState.PARTICIPATING;
state=EventState.STARTED;assert !t.eventStart(null)&&state==EventState.STARTED:"бой идёт дальше";}}
""")

    def test_the_dead_are_raised_before_the_arena(self):
        for file in ("TvT.java", "CtF.java", "Deathmatch.java"):
            with self.subTest(file):
                code = after(EVENTS, file)
                block = method(code, "if (participant.isDead())")
                self.assertLess(code.index(block), code.index("participant.setOnEvent(true);"))
                java("Raise", """
import java.util.*;
class Player{boolean dead;final List<String> log=new ArrayList<>();boolean isDead(){return dead;}void doRevive(){dead=false;log.add("revive");}void fullRestore(){log.add("restore");}}
public class Raise{public static void main(String[] a){for(boolean dead:new boolean[]{true,false}){Player participant=new Player();participant.dead=dead;
""" + block + """
assert !participant.dead&&participant.log.equals(dead?List.of("revive","restore"):List.of()):participant.log;}}}
""")

    def test_race_end_leaves_the_busy_where_they_are(self):
        race = after(RACE, "Race.java")
        stop = race[race.index("\t\t\tif (player.isOnline())\n\t\t\t{\n\t\t\t\t// L2Hub"):]
        sign = race[race.index('return "900103-onlist.htm";'):race.index('return "900103-signup.htm";')]
        java("RaceEnd", """
import java.util.*;
enum ZoneId{SIEGE}
class Player{int instance;boolean olympiad,event,siege,zone,registered,queue,frog=true;String at="field",said;
boolean isOnline(){return true;}boolean isInInstance(){return instance>0;}boolean isInOlympiadMode(){return olympiad;}boolean isOnEvent(){return event;}boolean isInSiege(){return siege;}boolean isInsideZone(ZoneId z){return zone;}
boolean isRegisteredOnEvent(){return registered;}boolean isAffectedBySkill(int id){return id==6201&&frog;}void untransform(){frog=false;}void teleToLocation(int x,int y,int z,boolean r){at="Dion";}void sendMessage(String s){said=s;}int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}}
class OlympiadManager{static OlympiadManager getInstance(){return new OlympiadManager();}boolean isRegistered(Player p){return p.queue;}}
class L2HubWorldConfig{static String LANGUAGE="ru";}
public class RaceEnd{static final int _skill=6201;static final Player _npc=new Player();static final Set<Player> _players=new HashSet<>();
""" + bare("\n".join(method(race, s) for s in ("private static boolean away(", "private static boolean busy(", "private static String busyText("))) + """
static void stop(List<Player> players){for(Player player:players){""" + method(stop, "if (player.isOnline())") + """}}
static String signup(Player player){if(_players.contains(player)){""" + sign + """return "900103-signup.htm";}
public static void main(String[] a){Player plain=new Player(),stadium=new Player(),tvt=new Player(),siege=new Player(),kamaloka=new Player();stadium.instance=7;stadium.olympiad=true;tvt.event=true;siege.zone=true;kamaloka.instance=9;kamaloka.frog=false;
stop(List.of(stadium,plain,tvt,siege,kamaloka));assert plain.at.equals("Dion")&&!plain.frog;
for(Player p:List.of(stadium,tvt,siege,kamaloka))assert p.at.equals("field")&&!p.frog:"остался, где был, и не лягушкой";
Player queue=new Player(),listed=new Player(),free=new Player();queue.queue=true;listed.registered=true;
assert signup(queue)==null&&signup(listed)==null&&queue.said.startsWith("Нельзя")&&_players.isEmpty();
assert "900103-signup.htm".equals(signup(free))&&_players.contains(free)&&free.said==null;
L2HubWorldConfig.LANGUAGE="en";assert busyText().startsWith("You cannot");}}
""")
        # На старте отсев стоит раньше превращения.
        self.assertLess(race.index("if (busy(player))"), race.index("transformPlayer(player);"))

    def test_race_can_be_quit_after_the_start(self):
        pages = (PATCHES / RACE).read_bytes().decode("utf-8")
        self.assertEqual(len(re.findall(r'(?m)^\+<button .*bypass -h Script Race quit"', pages)), 2)

    def test_lowered_skill_is_not_sold_again(self):
        choice, packet = after(SKILLS, "SkillLevelChoice.java"), after(SKILLS, "RequestAcquireSkill.java")
        target = choice[choice.index("final int earned = Math.max("):choice.index("if (context.cooling(id, earned))")]
        java("Sold", """
import java.util.*;
class Skill{final int level;Skill(int l){level=l;}int getLevel(){return level;}}
class Player{Skill known;Skill getKnownSkill(int id){return known;}}
public class Sold{record Choice(int selected,int earned){}record View(int known,NavigableSet<Integer> available){}static Map<Integer,Choice> saved=new HashMap<>();static Map<Integer,Choice> choices(Player p){return saved;}
""" + method(choice, "public static boolean alreadyEarned(") + """
static String back(View view,Choice previous){int target=0;boolean store=false;""" + target + """return target+" "+store;}
public static void main(String[] a){Player p=new Player();p.known=new Skill(3);assert !alreadyEarned(p,121,4):"выбора нет — обычная учёба";
saved.put(121,new Choice(3,10));assert alreadyEarned(p,121,4)&&alreadyEarned(p,121,10):"4-10 изучены";assert !alreadyEarned(p,121,11);assert !alreadyEarned(p,122,4);
p.known=new Skill(10);assert !alreadyEarned(p,121,11):"следующий уровень продаётся";p.known=null;assert !alreadyEarned(p,121,1):"навык пропал совсем — учить можно";
TreeSet<Integer> all=new TreeSet<>(),low=new TreeSet<>();for(int i=1;i<=10;i++)all.add(i);for(int i=1;i<=8;i++)low.add(i);
assert back(new View(3,all),new Choice(3,10)).equals("10 true"):"возврат пишется в базу";
assert back(new View(3,low),new Choice(3,10)).equals("8 false"):"упал уровень персонажа — высший в базе не срезается";}}
""")
        self.assertIn("player.addSkill(skill, store);", choice)
        self.assertIn("useLevel(id, level, false);", choice)
        self.assertIn("context.useLevel(id, target, store);", choice)
        refusal = method(packet, "if (SkillLevelChoice.alreadyEarned(player, _id, _level))")
        self.assertIn("return;", refusal)
        self.assertLess(packet.index(refusal), packet.index("getSkillLearn(_skillType, _id, _level, player)"))

    def test_board_does_not_carry_the_ward(self):
        for file in ("L2HubBoard.java", "HomeBoard.java"):
            with self.subTest(file):
                line = next(x for x in after(WARD, file).split("\n") if "player.isJailed()" in x).split("//")[0].strip()
                java("Ward", """
class Player{boolean jail,flag;int instance;boolean isJailed(){return jail;}int getInstanceId(){return instance;}boolean isCombatFlagEquipped(){return flag;}}
public class Ward{static boolean held(Player player){""" + line + """return true;return false;}
public static void main(String[] a){Player p=new Player();assert !held(p);p.flag=true;assert held(p):"вард в руках";p.flag=false;p.instance=3;assert held(p);}}
""")

    def test_hunter_window_does_not_carry_the_ward(self):
        """Телепорт к охотнику — третье место, откуда вард можно было унести; в Interlude ни вардов, ни флагов нет."""
        phantom = "java/org/l2jmobius/gameserver/managers/phantom/"
        self.assertIn("(player.getInstanceId() != 0) || PhantomCompat.holdsFlag(player))", (ROOT / "phantoms/core" / phantom / "PhantomHunterUi.java").read_text(encoding="utf-8"))
        for cid, answer in (("ct26_highfive", "player.isCombatFlagEquipped()"), ("epilogue", "player.isCombatFlagEquipped()"), ("classic_tales", "player.isCombatFlagEquipped()"),
                            ("ess_crow", "player.isCombatFlagEquipped()"), ("interlude", "false")):
            compat = (ROOT / "phantoms" / cid / phantom / "PhantomCompat.java").read_text(encoding="utf-8")
            self.assertRegex(compat, r"static boolean holdsFlag\(Player player\)\s*\{\s*return " + answer.replace("(", "\\(").replace(")", "\\)") + ";", cid)


if __name__ == "__main__":
    unittest.main()