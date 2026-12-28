# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Напарники всех ролей High Five (docs/PHANTOMS.md, раздел 4.215): таблица и данные, мана, танк, приказы, подписи режимов.

Решения — настоящие PersonalMana, PhantomOrders, PersonalRoles и куски PersonalTank на заглушках Mobius."""
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
DATA = ROOT / "phantoms/ct26_highfive/dist/game/data"
sys.path.insert(0, str(ROOT / "tools"))
import fake_companions_h5  # noqa: E402

OLD = ["Vesna", "Mityai", "Zarya", "Savelich", "Lilit", "Agafya", "Bulat", "Gromila", "Kulak", "Vityaz", "Vyuga", "Ineya", "Plamya", "Kostey"]


def text(name):
    return (CORE / f"{name}.java").read_text(encoding="utf-8")


def body(name):
    """Класс без package и импортов: классы Mobius — заглушки рядом."""
    source = re.sub(r"^package .*$|^import .*$", "", text(name), flags=re.M)
    return re.sub(r"^public (final )?class", r"\1class", source, flags=re.M)


def cut(source, start, end):
    at = source.index(start)
    return source[at:source.index(end, at) + len(end)]


def jdk():
    roots = [Path(os.environ["JAVA_HOME"])] if os.environ.get("JAVA_HOME") else []
    roots += (ROOT / "runtime").glob("jdk-*")
    exe = ".exe" if os.name == "nt" else ""
    return next(((r / "bin" / f"java{exe}", r / "bin" / f"javac{exe}") for r in roots if (r / "bin" / f"javac{exe}").is_file()), None)


class TableTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.phantoms = list(ET.parse(DATA / "L2HubPhantoms.xml").getroot().iter("phantom"))
        cls.mates = [p for p in cls.phantoms if p.get("kind", "companion") == "companion"]
        cls.new = {c["name"]: c for c in fake_companions_h5.COMPANIONS_H5}

    def test_new_companions_follow_the_old_ones(self):
        # Прежние — первыми и в прежнем порядке: по нему роль «healer» и «buffer» берёт свободного.
        self.assertEqual([p.get("name") for p in self.mates], OLD + list(self.new))
        self.assertEqual(fake_companions_h5.companions(("servers", "interlude")), [])

    def test_names_and_aliases_are_free(self):
        taken = {}
        for p in self.phantoms:
            for word in {p.get("name").lower(), *filter(None, p.get("aliases", "").lower().split(";"))}:
                taken.setdefault(word, set()).add(p.get("name"))
        town = json.loads((DATA / "L2HubFakePersonas.json").read_text(encoding="utf-8"))["personas"]
        for name, c in self.new.items():
            for word in (name.lower(), *c["aliases"].split(";")):
                self.assertEqual(taken[word], {name}, word)
            self.assertNotIn(name, town)

    def test_every_catalog_class_has_its_companion(self):
        catalog = dict(re.findall(r'new Profile\("(\w+)","\w+",PhantomText\.tr\("[^"]+"\),(\d+)', text("PersonalBattleCatalog")))
        mates = {p.get("profile"): p for p in self.mates}
        self.assertEqual(set(catalog) | {"buffer"}, set(mates))  # buffer — Mityai, его копии зовёт кнопка «Баффер»
        for key, class_id in catalog.items():
            self.assertEqual(mates[key].get("classes").split(",")[-1], class_id, key)

    def test_roles_and_gear(self):
        roles = {p.get("profile"): p for p in self.mates}
        self.assertEqual({k: roles[k].get("role") for k in ("paladin", "silver_ranger", "swordsinger", "overlord", "mana_elven_elder")},
                         {"paladin": "TANK", "silver_ranger": "DAMAGE", "swordsinger": "BUFFER", "overlord": "BUFFER", "mana_elven_elder": "HEALER"})
        for key in ("paladin", "swordsinger"):  # щит с первого грейда: у сета Tallum своего нет
            for gear in roles[key].iter("gear"):
                self.assertTrue(gear.get("lhand") or gear.get("grade") == "NONE", (key, gear.get("grade")))
        personas = json.loads((DATA / "L2HubPhantomPersonas.json").read_text(encoding="utf-8"))["personas"]
        for name in self.new:
            self.assertTrue(personas[name]["companion"] and personas[name]["traits"] and personas[name]["style"] and personas[name]["bio"], name)

    def test_english_labels(self):
        table = dict(re.findall(r'EN\.put\("((?:[^"\\]|\\.)*)", "((?:[^"\\]|\\.)*)"\);', text("PhantomText")))
        for source in ("PersonalBattleCatalog", "PersonalRoles", "PersonalSavedParty"):
            for word in re.findall(r'\btr\("((?:[^"\\]|\\.)*)"\)', text(source)):
                self.assertIn(word, table, source)


class RulesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        found = jdk()
        if not found:
            raise unittest.SkipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        cls.java, javac = found
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        tank = body("PersonalTank").replace("private static List<Threat> threats(", "static List<Threat> threats(")
        roles = re.sub(r"\btr\(", "PhantomText.tr(", body("PersonalRoles") + body("PhantomPartyRoles"))
        source = STUBS + tank + roles + "".join(body(name) for name in ("PersonalMana", "PhantomOrders", "PhantomText"))
        file = Path(cls.tmp.name) / "Rules.java"
        file.write_bytes(source.encode())
        r = subprocess.run([str(javac), "-encoding", "UTF-8", "-nowarn", "-d", cls.tmp.name, str(file)], capture_output=True, timeout=120,
                           encoding="utf-8", errors="replace")
        assert r.returncode == 0, r.stdout + r.stderr

    def ask(self, *args):
        r = subprocess.run([str(self.java), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8", "-cp", self.tmp.name, "Rules"],
                           input="\n".join(args) + "\n", capture_output=True, timeout=60, encoding="utf-8", errors="replace")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        return r.stdout.splitlines()

    # ---------- мана ----------

    def mana(self, *rows):
        """Строка: «своё HP/своё MP/есть ли другой лекарь | HP MP нужда [r — сам льёт, a — просил, d — лежит]; …» → номер цели."""
        return [int(x) for x in self.ask(*("mana " + row for row in rows))]

    def test_mana_goes_to_healers_then_mages_then_fighters(self):
        self.assertEqual(self.mana(
            "100/100/no | 100 10 FIGHTER; 100 60 CASTER; 100 80 HEALER",  # лекарь — первым, хотя у бойца пусто
            "100/100/no | 100 10 FIGHTER; 100 74 CASTER; 100 30 CASTER",  # из магов — у кого меньше
            "100/100/no | 100 30 FIGHTER; 100 80 CASTER; 100 90 HEALER",  # боец — когда остальным хватает
            "100/100/no | 100 40 FIGHTER; 100 76 CASTER"), [2, 2, 0, -1])

    def test_asked_player_is_first_and_filled_up(self):
        self.assertEqual(self.mana("100/100/no | 100 20 HEALER; 100 90 FIGHTER a", "100/100/no | 100 20 HEALER; 100 96 FIGHTER a"), [1, 0])

    def test_elder_does_not_recharge_another_elder(self):
        self.assertEqual(self.mana("100/100/no | 100 5 HEALER r; 100 50 CASTER", "100/100/no | 100 5 HEALER r"), [1, -1])

    def test_heal_comes_first_when_someone_is_dying(self):
        self.assertEqual(self.mana(
            "100/100/no | 65 100 FIGHTER; 100 10 CASTER",    # лекарь один — лечит уже с 70 %
            "100/100/yes | 65 100 FIGHTER; 100 10 CASTER",   # есть второй — маг получает ману
            "100/100/yes | 25 100 FIGHTER; 100 10 CASTER",   # совсем плохо — лечат оба
            "60/100/no | 100 10 CASTER",                     # бьют его самого
            "100/100/no | 0 0 FIGHTER d; 100 10 CASTER",     # поднять некому, кроме него
            "100/100/yes | 0 0 FIGHTER d; 100 10 CASTER"), [-1, 1, -1, -1, -1, 1])

    def test_elder_keeps_his_own_reserve(self):
        self.assertEqual(self.mana("100/19/yes | 100 10 CASTER", "100/21/yes | 100 10 CASTER"), [-1, 0])

    # ---------- танк ----------

    def tank(self, *rows):
        """«радиус | aura/single/strangers | жертва расстояние; …» → «номер ход»."""
        return self.ask(*("tank " + row for row in rows))

    def test_tank_takes_the_mob_off_the_healer_first(self):
        self.assertEqual(self.tank(
            "600 | -/single/- | OTHER 50; CASTER 100; HEALER 500",
            "600 | -/single/- | OTHER 50; HEALER 700",              # до лекаря агро не достаёт — снимает с ближнего
            "600 | -/single/- | CASTER 300; CASTER 120",
            "600 | -/-/- | HEALER 100",                             # всё в откате
            "600 | -/single/- |"), ["2 SINGLE", "0 SINGLE", "1 SINGLE", "0 NONE", "-1 NONE"])

    def test_a_fighter_rescues_the_healer_only_without_a_tank(self):
        """«роль цель_командира расстояние_до_танка [лежит] | кого бьёт расстояние; …» → до какого моба идти."""
        self.assertEqual(self.ask(*("rescue " + row for row in (
            "DAMAGE mob - | BISHOP HEALER 300; BISHOP HEALER 120",
            "DAMAGE mob - | SPELLSINGER DAMAGE 50; PROPHET BUFFER 200",  # маг сам за себя, бафер — нет
            "DAMAGE raid - | BISHOP HEALER 120",                         # с босса не уходят
            "DAMAGE mob 400 | BISHOP HEALER 120",                        # танк рядом — его работа
            "DAMAGE mob 400 dead | BISHOP HEALER 120",
            "DAMAGE mob 1500 | BISHOP HEALER 120",                       # танк далеко
            "BUFFER mob - | BISHOP HEALER 120"))), ["120", "200", "-", "-", "120", "120", "-"])

    def test_aura_only_among_mobs_that_already_fight_the_party(self):
        self.assertEqual(self.tank(
            "600 | aura/single/- | HEALER 100; OTHER 150",
            "600 | aura/single/strangers | HEALER 100; OTHER 150",  # рядом спящий или чужой моб
            "600 | aura/single/- | HEALER 100; OTHER 350",          # второй далеко — хватит одиночного
            "200 | aura/-/- | HEALER 100",                          # Aggression в откате
            "200 | aura/-/strangers | HEALER 100"), ["0 AURA", "0 SINGLE", "0 SINGLE", "0 AURA", "0 NONE"])

    def seen(self, *victims):
        """«класс оружие роль-или-минус HP», свой HP 100 → кем танк считает жертву моба; «-» — не его забота."""
        return self.ask(*(f"victim {v}" for v in victims))

    def test_tank_does_not_fight_another_tank_for_the_mob(self):
        # Живой Paladin, вторая копия Oplot, охотник-танк; выручает, только когда тому совсем плохо, а самому нет.
        self.assertEqual(self.seen("PALADIN sword - 90 100", "PALADIN sword TANK 41 100", "PALADIN sword TANK 39 100", "PALADIN sword TANK 30 30"), ["-", "-", "OTHER", "-"])
        # Aggression знают и певец с танцором: они не танки, моба с них снимать.
        self.assertEqual(self.seen("SWORDSINGER sword - 90 100", "BLADEDANCER duals BUFFER 90 100"), ["CASTER", "CASTER"])

    def test_live_mage_is_not_a_healer(self):
        # Heal учат все маги, а лекарь — по классу. Шаман с дубиной — баффер, с посохом тоже; воин — просто боец.
        self.assertEqual(self.seen("SORCERER staff - 90 100", "BISHOP staff - 90 100", "ELDER staff - 90 100", "WARCRYER blunt - 90 100", "GLADIATOR duals - 90 100"),
                         ["CASTER", "HEALER", "HEALER", "CASTER", "OTHER"])
        # Мана: маг 10 % и лекарь 80 % — первым всё равно лекарь; магу хватает 75 %, а не 85 %.
        self.assertEqual(self.ask("pour SORCERER staff - 10; BISHOP staff - 80", "pour SORCERER staff - 80", "pour SORCERER staff - 70", "pour GLADIATOR duals - 60"), ["1", "-1", "0", "-1"])

    # ---------- приказы ----------

    def orders(self, *phrases):
        return self.ask(*("order " + p for p in phrases))

    def test_mana_orders(self):
        for phrase in ("лей ману", "Криница, лей ману", "залей мне ману", "следи за маной", "ману", "реч", "mana", "watch the mana", "recharge me", "lei manu"):
            self.assertEqual(self.orders(phrase), ["MANA"], phrase)
        for phrase in ("хватит маны", "хватит лить ману", "stop mana", "stop the mana", "лечи как обычно"):
            self.assertEqual(self.orders(phrase), ["NOMANA"], phrase)
        # Разговор о мане и отрицание — не приказ, прежние приказы прежние.
        self.assertEqual(self.orders("у меня мана кончилась", "не лей ману", "есть мана?", "лечи", "стой", "веди", "кач тут", "stop"),
                         ["-", "-", "-", "HEAL", "STAY", "LEAD", "HUNT", "STAY"])

    def test_buttons_say_what_the_orders_understand(self):
        ui = text("PhantomUi")
        said = re.findall(r'SAID(?:_EN)?\.put\(Order\.(\w+), "([^"]+)"\)', ui)
        self.assertEqual(len(said), 24)
        for order, phrase in said:
            self.assertEqual(self.orders(phrase), [order], phrase)

    # ---------- подписи ----------

    def test_every_mode_has_its_own_label(self):
        for lang in ("ru", "en"):
            for who in ("DAMAGE - -", "TANK - -", "BUFFER armed -"):
                labels = self.ask(*(f"label {lang} {who} {mode}" for mode in ("ASSIST", "FOLLOW", "STAY", "HUNT", "LEAD")))
                self.assertEqual(len(set(labels)), 5, labels)
                if lang == "en":
                    self.assertFalse(re.search("[а-яё]", " ".join(labels)), labels)
        self.assertEqual(self.ask("label ru DAMAGE - - HUNT", "label ru DAMAGE - - LEAD", "label ru HEALER - - ASSIST", "label ru HEALER - mana STAY"),
                         ["качается рядом с тобой: сам бьёт всех мобов вокруг", "ведёт кач: сам выбирает мобов, ты идёшь за ним", "идёт за тобой, лечит и поднимает",
                          "стоит на месте, льёт ману магам и хилерам, лечит, если кому-то плохо"])


STUBS = """
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.regex.*;
import java.util.stream.*;
class L2HubWorldConfig { static String LANGUAGE = "ru"; }
class ItemTemplate { boolean isWeapon() { return true; } boolean isMagicWeapon() { return false; } }
class ItemData { static ItemData getInstance() { return new ItemData(); } ItemTemplate getTemplate(int id) { return new ItemTemplate(); } }
class Skill { String getName() { return "S"; } }
class WorldObject { }
enum Intention { ATTACK, ACTIVE }
enum ZoneId { PEACE }
class Stat { int getMpConsume(Skill s) { return 0; } int getMpInitialConsume(Skill s) { return 0; } }
class Creature extends WorldObject { Player asPlayer() { return this instanceof Player p ? p : null; } boolean isInsideZone(ZoneId z) { return false; } }
class Monster extends Creature { Player victim; double far = 10; boolean raid; Monster(Player v) { victim = v; } Monster(Player v, double f, boolean r) { victim = v; far = f; raid = r; } boolean isRaid() { return raid; } boolean isAlikeDead() { return false; } boolean isFakePlayer() { return false; } int getInstanceId() { return 0; } String getName() { return "M"; }
    Monster getAI() { return this; } Intention getIntention() { return Intention.ATTACK; } boolean isAutoAttackable(Player p) { return true; } }
class World { static List<Monster> monsters = new ArrayList<>(); @SuppressWarnings("unchecked") static <T> List<T> getVisibleObjectsInRange(WorldObject o, Class<T> c, int range) { return (List<T>) monsters; } }
class GeoEngine { static GeoEngine getInstance() { return new GeoEngine(); } boolean canSeeTarget(WorldObject a, WorldObject b) { return true; } }
class PhantomCompat { static Creature attackTarget(Monster m) { return m.victim; } static boolean useMagic(Player p, Skill s, boolean a, boolean b) { return true; } }
class PersonalCompanions { static boolean personal(PhantomTemplate t) { return true; } }
class Party { boolean containsPlayer(Player p) { return true; } List<Player> getMembers() { return Player.pack; } Player getLeader() { return null; } }
class PhantomTactics { static Skill usable(Player p, int id) { return p.getKnownSkill(id); } }
class PhantomCompanionManager { static boolean fighting(Monster m) { return true; } }
record PlayerClass(String name) { int getId() { return 0; } }
class Player extends Creature {
    static List<Player> pack = List.of(); static int next; final int id = ++next; double far = 10; boolean dead; WorldObject target; String cls = "PALADIN", weapon = "sword"; PhantomTemplate.Role role; double hp = 100, mp = 100;
    /* класс оружие роль|- проценты */
    static Player of(String row) { String[] v = row.strip().split(" "); Player p = new Player(); p.cls = v[0]; p.weapon = v[1]; if (!v[2].equals("-")) { p.role = PhantomTemplate.Role.valueOf(v[2]); } p.hp = p.mp = Double.parseDouble(v[3]); return p; }
    PlayerClass getPlayerClass() { return new PlayerClass(cls); } boolean isAlikeDead() { return dead; } Party getParty() { return new Party(); } boolean isInParty() { return true; } int getInstanceId() { return 0; } double calculateDistance2D(WorldObject o) { return o instanceof Monster m ? m.far : 10; } double calculateDistance3D(WorldObject o) { return far; }
    boolean isSitting() { return false; } boolean isCastingNow() { return false; } int getMagicalAttackRange(Skill s) { return 600; } WorldObject getTarget() { return target; } void setTarget(WorldObject o) { } boolean isSkillDisabled(Skill s) { return false; } Stat getStat() { return new Stat(); }
    int getObjectId() { return id; } String getName() { return "P" + id; } Skill getKnownSkill(int skill) { return cls.equals("SHILLIEN_ELDER") ? new Skill() : null; } boolean isDead() { return false; }
    double getCurrentHp() { return hp; } double getMaxHp() { return 100; } double getCurrentMp() { return mp; } double getMaxMp() { return 100; }
}
class PhantomTemplate {
    enum Role { HEALER, BUFFER, TANK, DAMAGE }
    static class Gear { int rhand; }
    Role role = Role.BUFFER; Role getRole() { return role; } Object getProfession() { return null; } List<Gear> getAllGear() { return List.of(new Gear()); } String getName() { return "Krinitsa"; }
    boolean isHunter() { return false; } List<String> getAliases() { return List.of("криница", "krinitsa"); }
}
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } static final Map<String, PhantomTemplate> KNOWN = new HashMap<>(); PhantomTemplate getTemplate(String name) { return KNOWN.get(name); } List<PhantomTemplate> getTemplates() { return List.of(new PhantomTemplate()); } }
class PersonalCompanionPool { static String baseKey(PhantomTemplate template) { return null; } }
class PhantomSupport { static final int RECHARGE = 1013; static Skill knownHeal(Player p) { return null; } static Skill usableHeal(Player p) { return null; } static boolean buffsParty(Player p) { return true; } }
class PhantomHunterOutfit { static boolean caster(Player p) { return p.weapon.equals("staff"); } static WorldObject victimOf(Monster m) { return m.victim; } }
class Rules {
    public static void main(String[] args) {
        for (String line : new Scanner(System.in, "UTF-8").useDelimiter("\\\\n").tokens().map(String::strip).filter(x -> !x.isEmpty()).toList()) {
            String[] w = line.split(" ", 2);
            System.out.println(switch (w[0]) {
                case "mana" -> mana(w[1]);
                case "tank" -> tank(w[1]);
                case "victim" -> { int at = w[1].lastIndexOf(' '); Player tank = new Player(), victim = known(Player.of(w[1].substring(0, at))); tank.hp = Double.parseDouble(w[1].substring(at)); World.monsters = List.of(new Monster(victim));
                    List<PersonalTank.Threat> t = PersonalTank.threats(tank, new ArrayList<>(), false); yield t.isEmpty() ? "-" : t.get(0).victim().name(); }
                case "pour" -> { Player elder = new Player(); elder.cls = "SHILLIEN_ELDER"; List<Player> party = new ArrayList<>(List.of(elder)); for (String m : w[1].split(";")) { Player p = known(Player.of(m)); p.hp = 100; party.add(p); }
                    PersonalMana.order(elder, elder, true); Player to = PersonalMana.target(elder, party); yield "" + (to == null ? -1 : party.indexOf(to) - 1); }
                case "rescue" -> { String[] at = w[1].split("\\\\|"), first = at[0].strip().split(" "); Player fighter = known(Player.of("GLADIATOR sword " + first[0] + " 100")), owner = Player.of("GLADIATOR sword - 100"); Player.pack = new ArrayList<>(List.of(fighter, owner));
                    owner.target = first[1].equals("raid") ? new Monster(null, 0, true) : first[1].equals("mob") ? new Monster(null, 0, false) : null;
                    if (!first[2].equals("-")) { Player tank = known(Player.of("PALADIN sword TANK 100")); tank.far = Double.parseDouble(first[2]); tank.dead = first.length > 3; Player.pack.add(tank); }
                    World.monsters = new ArrayList<>(); for (String m : at[1].split(";")) { String[] v = m.strip().split(" "); World.monsters.add(new Monster(known(Player.of(v[0] + " staff " + v[1] + " 100")), Double.parseDouble(v[2]), false)); }
                    Monster got = PersonalTank.rescue(fighter, owner); Player.pack = List.of(); yield got == null ? "-" : "" + (int) got.far; }
                case "order" -> { List<PhantomOrders.Order> o = PhantomOrders.parse(w[1]); yield o.isEmpty() ? "-" : o.stream().map(Enum::name).collect(Collectors.joining(",")); }
                default -> { String[] a = w[1].split(" "); L2HubWorldConfig.LANGUAGE = a[0];
                    yield PersonalRoles.label(PhantomTemplate.Role.valueOf(a[1]), Mode.valueOf(a[4]), a[2].equals("armed"), a[3].equals("mana"), false); }
            });
        }
    }
    static Player known(Player p) { if (p.role != null) { PhantomTemplate t = new PhantomTemplate(); t.role = p.role; PhantomData.KNOWN.put(p.getName(), t); } return p; }
    static String mana(String row) {
        String[] parts = row.split("\\\\|"), own = parts[0].strip().split("/"); List<PersonalMana.Mate> mates = new ArrayList<>();
        for (String m : parts[1].split(";")) { String[] v = m.strip().split(" "); String f = v.length > 3 ? v[3] : "";
            mates.add(new PersonalMana.Mate(f.contains("d"), Double.parseDouble(v[0]), Double.parseDouble(v[1]), f.contains("r"), PersonalMana.Need.valueOf(v[2]), f.contains("a"))); }
        return "" + PersonalMana.pick(mates, Double.parseDouble(own[0]), Double.parseDouble(own[1]), own[2].equals("yes"));
    }
    static String tank(String row) {
        String[] parts = row.split("\\\\|"), can = parts[1].strip().split("/"); List<PersonalTank.Threat> threats = new ArrayList<>();
        for (String m : parts.length > 2 ? parts[2].split(";") : new String[0]) { if (m.isBlank()) continue; String[] v = m.strip().split(" "); threats.add(new PersonalTank.Threat(PersonalTank.Victim.valueOf(v[0]), Double.parseDouble(v[1]))); }
        int first = PersonalTank.first(threats, Double.parseDouble(parts[0].strip()));
        return first + " " + PersonalTank.move(threats, can[0].equals("aura"), can[1].equals("single"), first, can[2].equals("strangers"));
    }
}
enum Mode { ASSIST, FOLLOW, STAY, HUNT, LEAD }
"""


if __name__ == "__main__":
    unittest.main()
