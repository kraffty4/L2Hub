# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Окно .buddy с большим кланом личных помощников: сервер режет страницу на 17200 знаках, и нижние кнопки пропадали (находка 32 ревью 1.7.0).

Настоящие PhantomUi.render, PersonalBattleCatalog, PersonalRoles и PhantomText на заглушках Mobius; стенд — из независимого ревью."""
import re
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from tests.test_new_companions import CORE, DATA, ROOT, jdk

LIMIT = 17200
IMPORTS = ("package p;import java.util.*;import java.util.concurrent.*;import java.util.function.*;import java.util.stream.*;"
           "import p.PhantomCompanionManager.Mode;import java.nio.file.*;import java.io.IOException;import java.util.logging.Logger;import static p.PhantomText.tr;\n")


def source(name):
    return re.sub(r"^package .*$|^import .*$", "", (CORE / f"{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n"), flags=re.M)


def without(text, start, end):
    at = text.index(start)
    return text[:at] + text[text.index(end, at):]


class BuddyWindowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        found = jdk()
        if not found:
            raise unittest.SkipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        cls.java, javac = found
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        ui = source("PhantomUi")
        ui = without(ui, "	/** Активный напарник из каталога", "	private static final String BUTTON")
        ui = without(ui, "	/** Кнопки приказов: действие", "	private PhantomUi()")
        ui = without(ui, "	public static String handle(", "	/**\n	 * Окно открыто заново")
        ui = without(ui, "	private static PhantomTemplate find(", "	private static void cell(")
        catalog = source("PersonalBattleCatalog")
        catalog = catalog[:catalog.index(" static String add(Player owner")] + "}\n"
        saved = (CORE / "PersonalSavedParty.java").read_text(encoding="utf-8")
        stub = STUB.replace("/*SUMMARY*/", next(line for line in saved.splitlines() if line.startswith(" static String summary")))
        root = Path(cls.tmp.name)
        labels = ROOT / "phantoms/core/dist/game/data/L2HubClassNames.properties"
        (root / "data").mkdir()
        (root / "data" / labels.name).write_bytes(labels.read_bytes())
        for name, code in (("PhantomUi", ui), ("PersonalRoles", source("PersonalRoles")), ("PhantomText", source("PhantomText")), ("PersonalBattleCatalog", catalog),
                           ("PhantomClassNames", source("PhantomClassNames")), ("Stub", stub)):
            (root / f"{name}.java").write_text(IMPORTS + code, encoding="utf-8")
        r = subprocess.run([str(javac), "-encoding", "UTF-8", "-nowarn", "-d", cls.tmp.name, *map(str, root.glob("*.java"))], capture_output=True, timeout=120,
                           encoding="utf-8", errors="replace")
        assert r.returncode == 0, r.stdout + r.stderr
        (root / "mates.txt").write_text("\n".join("\t".join((p.get("name"), p.get("role"), p.get("classes"), p.get("profile") or ""))
                                                  for p in ET.parse(DATA / "L2HubPhantoms.xml").getroot().iter("phantom") if p.get("kind", "companion") == "companion"), encoding="utf-8")

    def window(self, copies, lang="ru", clicks=()):
        """Все 23 напарника и copies копий в клане игрока, восемь — с ним в пати. Возвращает страницу с обвязкой окна."""
        r = subprocess.run([str(self.java), "-Dstdout.encoding=UTF-8", "-cp", self.tmp.name, "p.Stub", str(Path(self.tmp.name) / "mates.txt"), str(copies), lang, *clicks],
                           cwd=self.tmp.name, capture_output=True, timeout=60, encoding="utf-8", errors="replace")
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout

    def test_any_clan_fits(self):
        for lang in ("ru", "en"):
            for copies in (0, 17, 60):
                self.assertLess(len(self.window(copies, lang)), LIMIT, (copies, lang))

    def test_every_helper_is_on_some_page(self):
        first = self.window(17)
        pages = int(re.search(r"<td>1 / (\d+)</td>", first).group(1))
        self.assertIn('.buddy page l1"', first)  # «Дальше» листает список, а не прежние страницы Эпилога
        called = []
        for page in range(pages):
            window = first if page == 0 else self.window(17, "ru", ["l%d" % page])
            self.assertLess(len(window), LIMIT)
            self.assertIn(f"<td>{page + 1} / {pages}</td>", window)
            called += re.findall(r'\.buddy summon (\w+)" width=85', window)
        mine = set(re.findall(r"\.buddy dismiss (\w+)", first))
        self.assertEqual(len(mine), 8)
        free = [name for name in called if name not in mine]
        self.assertEqual((len(free), len(set(free))), (23 + 17 - 8, 23 + 17 - 8))

    def test_page_that_is_gone_shows_the_last_one(self):
        self.assertRegex(self.window(17, "ru", ["l50"]), r"<td>(\d+) / \1</td>")


STUB = r"""
class L2HubWorldConfig { static String LANGUAGE; }
class ItemTemplate { boolean isWeapon() { return true; } boolean isMagicWeapon() { return false; } }
class ItemData { static ItemData getInstance() { return new ItemData(); } ItemTemplate getTemplate(int id) { return new ItemTemplate(); } }
record PlayerClass(int getId, String name) { static PlayerClass getPlayerClass(int id) { return new PlayerClass(id, "PHANTOM_SUMMONER_" + id); } }
class Player { String name; int level; PhantomTemplate t;
    int getObjectId() { return 1; } String getName() { return name; } int getLevel() { return level; } Object getClan() { return this; } int getClanId() { return 1; }
    double getCurrentMp() { return 1; } double getMaxMp() { return 1; } PlayerClass getPlayerClass() { return PlayerClass.getPlayerClass(t.getClassId(level)); } }
class PhantomTemplate { enum Role { HEALER, BUFFER, TANK, DAMAGE } static class Gear { int rhand; } String name, profile; Role role; int[] classes;
    Role getRole() { return role; } String getName() { return name; } Object getProfession() { return null; } List<Gear> getAllGear() { return List.of(new Gear()); } int getClassId(int level) { return classes[level < 20 ? 0 : level < 40 ? 1 : level < 76 ? 2 : 3]; } }
class PhantomPartyRoles { static String role(String playerClass) { return "DAMAGE"; } }
class PhantomSupport{static boolean buffsParty(Player p){return true;}static boolean townBuffer(){return true;}}
class PhantomHunterOutfit { static boolean caster(Player p) { return false; } }
class PhantomData { static final List<PhantomTemplate> ALL = new ArrayList<>(); static PhantomData getInstance() { return new PhantomData(); } List<PhantomTemplate> getCompanions() { return ALL; }
    PhantomTemplate getTemplate(String n) { return ALL.stream().filter(x -> x.name.equals(n)).findFirst().orElse(null); } }
class PhantomManager { static final Map<String, Player> WORLD = new HashMap<>(); static PhantomManager getInstance() { return new PhantomManager(); } Player getPhantom(PhantomTemplate t) { return WORLD.get(t.name); } }
class PhantomCompanionManager { enum Mode { ASSIST, FOLLOW, STAY, HUNT, LEAD } static PhantomCompanionManager getInstance() { return new PhantomCompanionManager(); } static int companionLimit() { return 0; }
    boolean isOwner(Player p, PhantomTemplate t) { return PhantomManager.WORLD.containsKey(t.name); } Object busyWith(Player p, PhantomTemplate t) { return null; } boolean isPartiedWith(Player p, PhantomTemplate t) { return isOwner(p, t); }
    String describe(Player v, PhantomTemplate t) { Player x = PhantomManager.WORLD.get(t.name); return x == null ? PhantomText.tr("свободен") : PhantomText.tr("в пати с тобой: ") + PersonalRoles.label(t.role, Mode.HUNT, PersonalRoles.armed(x, t), PersonalMana.duty(x), false); } }
class PersonalMana { static boolean able(Player p) { return p.t.role == PhantomTemplate.Role.HEALER; } static boolean duty(Player p) { return able(p); } static boolean dutyProfile(PhantomTemplate t) { return t.profile.startsWith("mana_"); } }
class PersonalCompanions { static boolean personal(PhantomTemplate t) { return true; } }
class PersonalCompanionNames { static Object named(String n) { return PhantomData.getInstance().getTemplate(n); } static String name(String key) { return PhantomData.ALL.stream().filter(x -> x.profile.equals(key)).map(x -> x.name).findFirst().orElse(key); } }
class PersonalCompanionPool { static String baseKey(PhantomTemplate t) { return t.profile; } static boolean dynamic(PhantomTemplate t) { return false; } static int ownerId(PhantomTemplate t) { return 0; } }
class PersonalCompanionClans { static boolean sameClan(Player p, PhantomTemplate t) { return true; } }
class ProfessionCompanionCatalog { static String render(Player p, String b) { return null; } static String menu(Player p, String b) { return ""; } static void close(Player p) { } static String label(PhantomTemplate t) { return ""; } static void actions(StringBuilder a, String b, Player c, PhantomTemplate d, Player e) { } }
class PersonalSavedParty { static class Store { List<String> get(int id) { return List.of("a", "b", "c", "d", "e", "f", "g", "h"); } } static final Store STORE = new Store(); static int seats() { return 8; } static boolean open(Player p) { return false; } static void close(Player p) { } static String board(Player p, String b) { return ""; }
    static String button(String label, String bypass, String action, int width) { return PersonalBattleCatalog.button(label, bypass, "squad", action, width); }
/*SUMMARY*/
}
class PhantomCompat { static boolean HIGH_FIVE_CLASS_NAMES = true; static final String BUTTON_BACK = "L2UI_CT1.Button_DF_Down", BUTTON_FORE = "L2UI_CT1.Button_DF"; static int partyMax() { return 9; } static int availablePartySlots(Player p) { return 0; } static boolean personalPrepareSupported() { return false; } static boolean usesManualCompanionBuffsInPeace() { return false; } static boolean accountCompanionPilotEnabled() { return false; } static String accountCompanionMenu(Player p, String bypass) { throw new AssertionError("пилот выключен"); } }
public class Stub { public static void main(String[] a) throws Exception {
    L2HubWorldConfig.LANGUAGE = a[2];
    for (var entry : Map.of(0,"Воин", 1,"Воитель", 10,"Мистик", 11,"Маг", 123,"Грешник", 124,"Грешница", 125,"Солдат", 126,"Надзиратель", 135,"Инспектор", 136,"Арбитр").entrySet()) {
        var job = new PlayerClass(entry.getKey(), "OLD_NAME");
        String expected = "en".equals(a[2]) ? "Old Name" : entry.getValue();
        if (!expected.equals(PhantomUi.className(job))) throw new AssertionError(entry);
    }
    if (!"?".equals(PhantomUi.className((PlayerClass) null))) throw new AssertionError("нет класса");
    for (long id : new long[] {-1, 58, 87, 119, 122, 137, 4294967297L}) {
        if (!"Unknown".equals(PhantomClassNames.display(id, "Unknown"))) throw new AssertionError(id);
    }
    PhantomCompat.HIGH_FIVE_CLASS_NAMES = false;
    if (!"Old Name".equals(PhantomUi.className(new PlayerClass(1, "OLD_NAME")))) throw new AssertionError("другая хроника");
    PhantomCompat.HIGH_FIVE_CLASS_NAMES = true;
    for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of(a[0]))) { String[] v = line.split("\t", -1); PhantomTemplate t = new PhantomTemplate(); t.name = v[0]; t.role = PhantomTemplate.Role.valueOf(v[1]); t.classes = Arrays.stream(v[2].split(",")).mapToInt(Integer::parseInt).toArray(); t.profile = v[3]; PhantomData.ALL.add(t); }
    List<PhantomTemplate> base = List.copyOf(PhantomData.ALL);
    for (int i = 0; i < Integer.parseInt(a[1]); i++) { PhantomTemplate b = base.get(i % base.size()), t = new PhantomTemplate(); t.name = "SapphirePounce" + i; t.role = b.role; t.classes = b.classes; t.profile = b.profile; PhantomData.ALL.add(t); }
    for (String name : List.of("Zapevala", "Plyaska", "Buben", "Voevoda", "Krinitsa", "Omut", "Oplot", "Strela")) { Player p = new Player(); p.name = name; p.level = 40; p.t = PhantomData.getInstance().getTemplate(name); PhantomManager.WORLD.put(name, p); }
    Player me = new Player(); me.name = "Me"; me.level = 40;
    for (int i = 3; i < a.length; i++) { String error = PersonalBattleCatalog.setPage(me, a[i]); if (error != null) { throw new IllegalStateException(error); } }
    System.out.print("<html><title>Напарники</title><body><center>" + PhantomUi.render(me, "bypass voice .buddy") + "</center></body></html>");
} }
"""


if __name__ == "__main__":
    unittest.main()
