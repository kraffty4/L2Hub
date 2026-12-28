# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""В High Five стойки записаны в Transform, но Player не считает их превращениями."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

from tests.test_hunter_market_chat import ROOT, method


class ClassStancesTest(unittest.TestCase):
    def test_real_player(self):
        """Вызываем formId на Player и Transform из серверного JAR без запуска мира."""
        servers = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
        server = Path(os.environ.get("L2HUB_TEST_H5_RUNTIME") or servers / "ct26_highfive/server").resolve()
        if not (server / "libs/GameServer.jar").is_file():
            self.skipTest("Нужна сборка High Five (L2HUB_TEST_H5_RUNTIME)")
        roots = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            roots.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((r / "bin" / exe for r in roots if (r / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK в runtime или JAVA_HOME")
        data = server / "game/data"
        forms = []
        for fid in range(312, 319):
            form = ET.parse(data / f"stats/transformations/{fid:05}.xml").find("transform")
            self.assertEqual(int(form.get("id")), fid)
            forms.append(f"{fid}:{form.get('type')}")
        code = JAVA.replace("/*FORM*/", method("Compat", "static int formId(Player player)", "ct26_highfive"))
        with tempfile.TemporaryDirectory() as tmp:
            # PlayerTemplate читает таблицы уровней и характеристик при создании игрока.
            for name in ("stats/players/experience.xml", "stats/statBonus.xml", "xsd/experience.xsd", "xsd/statBonus.xsd"):
                dest = Path(tmp) / "data" / name
                dest.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(data / name, dest)
            check = Path(tmp) / "Check.java"
            check.write_bytes(code.encode())
            proc = subprocess.run([str(java.resolve()), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                                   "-Dstderr.encoding=UTF-8", "-cp", str(server / "libs/*"),
                                   str(check), *forms], cwd=tmp, capture_output=True, encoding="utf-8",
                                  errors="replace", timeout=60)
            self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)

    def test_actions(self):
        """Помощь соседу, бафы и призыв в стойке. Вызываем методы модуля на стенде минуты боя."""
        from tests.test_class_minute import JAVA as JDK, world

        code = (ACTIONS.replace("/* СОСЕД */", method("Neighbors", "private static Skill usable("))
                .replace("/* БАФЫ */", method("Support", "static boolean buffSelf(Player phantom, long now)")
                         + method("Support", "static boolean buffSelf(Player phantom, List<Integer>")))
        program = (world().replace("public static void main(String[] args)", "static void minute(String[] args)")
                   .replace("class Check\n{", "class Check\n{\n" + code)
                   .replace("Role getRole() { return Role.DAMAGE; }", "Role getRole() { return Role.HEALER; }"))
        if not (JDK / ("java.exe" if os.name == "nt" else "java")).is_file():
            self.skipTest("Нужен JDK")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_bytes(program.encode())
            proc = subprocess.run([str(JDK / "java"), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                                   "-Dstderr.encoding=UTF-8", str(path)], capture_output=True, encoding="utf-8",
                                  errors="replace", timeout=60)
            self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)


ACTIONS = r"""
    public static void main(String[] args) {
        World.mobs.clear();
        Player p = inForm();
        p.learned.put(1011, self(1011, 1000, 1000, 20, 0));
        p.learned.put(1085, self(1085, 1500, 1500, 30, 1200));
        PhantomClassCards.tick(p, Clock.now);
        check(Neighbor.usable(p, 1011) == null, "в форме лечит соседа");
        check(!buffSelf(p, Clock.now), "общий баф недоступен в форме");
        check(!buffSelf(p, List.of(1085), Clock.now), "баф карточки недоступен в форме");
        p.form = 0;
        check(Neighbor.usable(p, 1011) != null && buffSelf(p, Clock.now) && buffSelf(p, List.of(1085), Clock.now), "запрет остался после выхода");

        final Player healer = player(16, 64, STAFF, 1800, self(1085, 1500, 1500, 30, 1200));
        healer.party = true; healer.mp = 270;
        PhantomClassCards.tick(healer, Clock.now);
        check(!PhantomClassCards.act(healer, Clock.now, false) && (healer.casts(1085) == 0), "лекарь в пати потратил ману на себя");
        healer.party = false;
        check(PhantomClassCards.act(healer, Clock.now, false), "одиночка потерял баф");

        final Player phoenix = player(90, 83, SWORD, 1800, self(912, 2000, 15000, 60, 0));
        phoenix.formSpot = true; phoenix.form = 312;
        PhantomClassCards.tick(phoenix, Clock.now);
        check(!PhantomSummoner.tick(phoenix, Clock.now) && (phoenix.vetoed == 0), "пробовал недоступный призыв");
        phoenix.form = 0;
        check(PhantomSummoner.tick(phoenix, Clock.now) && (phoenix.casts(912) == 1), "ложный откат при выходе");
        final Skill cat = self(283, 2000, 15000, 60, 0);
        final Player panther = player(6, 68, SWORD, 1800, cat);
        panther.formSpot = true; panther.form = 313; panther.extra.put(283, cat);
        PhantomClassCards.tick(panther, Clock.now);
        check(PhantomSummoner.tick(panther, Clock.now) && (panther.casts(283) == 1), "запретил пантеру");

        if (!wrong.isEmpty()) throw new AssertionError(wrong);
    }

    static class Neighbor { /* СОСЕД */ }
    static class State {}
    static final Map<Integer, State> STATES = new HashMap<>();
    static State state(Player p){return new State();}
    static final int OWN_BUFF_MIN_MP = 50;
    static List<Skill> missingBuffs(Player p, Player q){return List.of(p.getKnownSkill(1085));}
    static boolean covered(Player p, Skill s){return false;}
    static Skill usable(Player p, int id){return p.getKnownSkill(id);}
    static boolean cast(State s, Player p, Skill skill, Player q, long now){return skill != null;}
    static double mpPercent(Player p){return 100 * p.mp / p.maxMp;}
    /* БАФЫ */

"""

JAVA = """
import java.lang.reflect.Field;
import java.util.List;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.actor.transform.Transform;
import org.l2jmobius.gameserver.util.StatSet;

class Check {
    /*FORM*/

    static Player player() throws Exception {
        PlayerConfig.PLAYER_MAXIMUM_LEVEL = 86;
        StatSet base = new StatSet();
        for (String stat : List.of("CON", "MEN", "STR", "WIT", "DEX", "INT")) base.set("base" + stat, 30);
        base.set("classId", 5);
        base.set("collisionFemaleradius", 9);
        base.set("collisionFemaleheight", 19);
        PlayerTemplate template = new PlayerTemplate(base, List.of());
        var ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
        ctor.setAccessible(true);
        return ctor.newInstance(268501970, template, "unit", new PlayerAppearance((byte)0, (byte)0, (byte)0, false));
    }

    public static void main(String[] args) {
        int exit = 0;
        try {
            Player player = player();
            Field active = Player.class.getDeclaredField("_transformation");
            active.setAccessible(true);
            if (formId(player) != 0) throw new AssertionError("Без формы");
            for (String arg : args) {
                String[] tokens = arg.split(":");
                int id = Integer.parseInt(tokens[0]);
                StatSet set = new StatSet();
                set.set("id", id);
                set.set("type", tokens[1]);
                active.set(player, new Transform(set));
                if (!player.isInStance() || formId(player) != id) {
                    System.out.printf("Стойка %d, getTransformationId=%d, formId=%d%n",
                                      id, player.getTransformationId(), formId(player));
                    exit = 1;
                }
                active.set(player, null);
                if (formId(player) != 0) throw new AssertionError("После выхода из " + id);
            }
        } catch (Throwable ex) {
            ex.printStackTrace();
            exit = 2;
        }
        System.exit(exit);
    }
}
"""
