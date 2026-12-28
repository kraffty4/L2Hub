# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Карточки классов с 40-го (docs/PHANTOMS.md, раздел 4.251): чтение файла, условия строк, дополнение хроники. Модель проверяется сама по себе, без мира."""
import os
import re
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from tests.test_class_cards import COMMON as HELPERS
from tests.test_class_cards import IMPORTS, MODULE, body, run, world
from tests.test_hunter_market_chat import method

COMMON = MODULE / "core/dist/game/data/L2HubClassCards.xml"
OWN = MODULE / "ct26_highfive/dist/game/data/L2HubClassCardsOwn.xml"
SERVER = Path(os.environ.get("L2HUB_TEST_SERVERS") or MODULE.parent / "servers") / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data"


class ClassCards40Test(unittest.TestCase):
    def test_reading(self):
        """Опечатка в одной карточке не оставляет без карточек остальных, а незнакомое условие не пропускается молча."""
        run(IMPORTS + READING + body("PhantomClassCardModel"))

    def test_coverage(self):
        """Каждой ветке с 40-го по 85-й, даже если задержалась со сменой класса, подходит ровно одна карточка."""
        branches = {12: 94, 13: 95, 27: 103, 40: 110, 16: 97, 30: 105, 43: 112, 17: 98, 51: 115, 52: 116,
                    5: 90, 6: 91, 20: 99, 33: 106, 21: 100, 34: 107, 135: 136}
        cards = list(ET.parse(OWN).iter("card"))
        for first, last in branches.items():
            for level in range(40, 86):
                for cid in (first, last) if level >= 76 else (first,):
                    matches = [c for c in cards if str(cid) in c.get("classes").split(",")
                               and int(c.get("minLevel", 1)) <= level <= int(c.get("maxLevel", 85))]
                    self.assertEqual(len(matches), 1, (cid, level))
                    card = matches[0]
                    if first == 135:
                        self.assertNotIn("1480", [line.get("id") for line in card], "паралич от Soul Harmony")
                    if first in (16, 30, 43):
                        self.assertTrue({"1398", "1399"}.isdisjoint(line.get("id") for line in card), "Mana Burn против моба")
                    if first == 27:
                        self.assertEqual(card.get("stock"), "3031:60", (cid, level))
                    if first in (5, 6, 20, 33):
                        self.assertTrue(card.get("second"))
                        self.assertTrue(card.get("dual") == "1" if first in (6, 33) else not card.get("dual"))

    @unittest.skipUnless(SERVER.is_dir(), "нет датапака High Five (servers/ не в git)")
    def test_weapon_data(self):
        """Смена оружия не даёт более высокий грейд. Подходят хватка, тип, заряды и цена."""
        cache = {}

        def item(ident):
            lo = int(ident) // 100 * 100
            if lo not in cache:
                cache[lo] = ET.parse(SERVER / f"stats/items/{lo:05d}-{lo + 99:05d}.xml")
            element = cache[lo].find(f"./item[@id='{ident}']")
            self.assertIsNotNone(element, ident)
            self.assertEqual(element.get("type"), "Weapon", ident)
            values = {s.get("name"): s.get("val") for s in element.findall("set")}
            self.assertEqual(values["bodypart"], "lrhand", ident)
            self.assertNotEqual(values.get("is_magic_weapon"), "true", ident)
            self.assertGreater(int(values["price"]), 0, ident)
            self.assertGreater(int(values["soulshots"]), 0, ident)
            return values

        for card in ET.parse(OWN).iter("card"):
            if card.get("swap"):
                for pair in card.get("swap").split(","):
                    sword, club = map(item, pair.split(":"))
                    self.assertEqual(sword["crystal_type"], club["crystal_type"], pair)
                    self.assertEqual(club["weapon_type"], "BLUNT", pair)
            if card.get("second"):
                kinds = {"DUAL"} if card.get("dual") == "1" else {"SWORD", "BLUNT"}
                for ident in card.get("second").split(","):
                    self.assertIn(item(ident)["weapon_type"], kinds, ident)

    def test_weapons(self):
        """Варк покупает дубину. Танк меняет две свои вещи на одну из сумки и получает обратно именно их."""
        run(IMPORTS + GEAR + body("PhantomClassCardModel") + body("PhantomCardGear"))

    def gear_case(self, check):
        outfit = "\n".join(method("HunterOutfit", sig) for sig in ("static void rearm(", "private static boolean kit(", "private static boolean preferred("))
        tick = method("ClassCards", "static void tick(").split("\n\t\tif (!enabled())", 1)[0] + "\n\t}"
        gear = GEAR.replace("/* перевооружение */", outfit).replace("/* перед стойкой */", check).replace("/* такт */", tick)
        run(IMPORTS + gear + body("PhantomClassCardModel") + body("PhantomCardGear"))

    def test_vanguard_save(self):
        """Ошибка записи не снимает щит. Завершившаяся фоновая запись тоже годится."""
        self.gear_case("""
        p.vars.failed = true;
        assert !PhantomCardGear.prepare(p, p.card) : "не записал номера, а меч уже снял";
        assert (bag.right == hand) && (bag.left == shield) && p.vars.isEmpty() && (p.notices == 0);
        p.vars.failed = false; p.vars.written = true;
        assert PhantomCardGear.prepare(p, p.card);
        assert bag.before.equals(Map.of("L2HubVanguardHand", hand.getObjectId(), "L2HubVanguardShield", shield.getObjectId(),
            "L2HubVanguardSecond", second.getObjectId())) : "номера обязаны пережить сбой перед сменой оружия";
        p.vars.clear(); p.vars.putAll(bag.before);
        p.cursed = true; PhantomCardGear.restore(p); assert bag.right == second && !p.vars.isEmpty(); p.cursed = false;
        PhantomCardGear.restore(p);
        assert (bag.right == hand) && (bag.left == shield) && p.vars.isEmpty();
        p.notices = p.penalties = 0; p.vars.written = false;
        """)

    def test_vanguard_recovery(self):
        """Старое сохранение без номеров. Вернуть своё только в мире, вне особых режимов."""
        self.gear_case("""
        bag.equipItem(second);
        assert PhantomCardGear.keeps(p, hand) && PhantomCardGear.keeps(p, shield) : "продажа до первого такта";
        p.casting = true; PhantomClassCards.tick(p, 0); assert bag.right == second; p.casting = false;
        p.form = 312; PhantomClassCards.tick(p, 0); assert bag.right == second; p.form = 0;
        p.guest = true; PhantomClassCards.tick(p, 0); assert bag.right == second; p.guest = false;
        p.event = true; PhantomClassCards.tick(p, 0); assert bag.right == second; p.event = false;
        p.cursed = true; PhantomClassCards.tick(p, 0); assert bag.right == second; p.cursed = false;
        p.store = true; PhantomClassCards.tick(p, 0); assert bag.right == second; p.store = false;
        p.loan = shield; PhantomClassCards.tick(p, 0); assert bag.right == second; p.loan = null;
        p.expertise = 0; PhantomClassCards.tick(p, 0); assert bag.right == second; p.expertise = 1;
        PhantomClassCards.tick(p, 0);
        assert (bag.right == hand) && (bag.left == shield) : "после перезапуска остался двуручник";
        assert (p.notices == 1) && (p.penalties == 1) && PhantomCardGear.keeps(p, second);
        p.notices = p.penalties = 0;
        """)

    def test_vanguard_rearm(self):
        """После проклятого оружия из пустых рук к мечу и щиту при обоих порядках обхода."""
        self.gear_case("""
        for (int i = 0; i < 2; i++)
        {
            java.util.Collections.reverse(bag.all);
            bag.right = bag.left = null;
            PhantomHunterOutfit.rearm(p);
            assert bag.right == hand && bag.left == shield : "запасное вытеснило основное";
            assert PhantomCardGear.keeps(p, second);
        }
        p.notices = p.penalties = 0;
        """)

    def test_terms(self):
        """Каждое условие строки: когда верно и когда нет."""
        run(IMPORTS + TERMS + body("PhantomClassCardModel"))

    def test_fight(self):
        """Бой по карточке с 40-го: заряды, переключатели, отход под неуязвимостью, заход за спину, проверка перед кастом."""
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp) / "data"
            data.mkdir()
            (data / "L2HubClassCards.xml").write_text("<list/>", encoding="utf-8")
            (data / "L2HubClassCardsOwn.xml").write_text(CARDS, encoding="utf-8")
            run(world(FIGHT, Path(tmp)))

    def test_escape_first(self):
        """Под неуязвимостью такт кончается раньше, чем дойдёт до удара, спойла и бафа; начатого каста ждёт тоже он."""
        text = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomTactics.java").read_text(encoding="utf-8")
        tick = text[text.index("static boolean tick(Player player, PhantomTemplate template, long now, boolean brawl)"):]
        order = [tick.index(s) for s in ("PhantomClassCards.tick(player, now);", "if (PhantomClassCards.escapes(player, now))", "if (player.isCastingNow())", "PhantomSpoil.tick", "PhantomSouls.tick")]
        self.assertEqual(order, sorted(order))

    def test_shield_is_back_before_shopping(self):
        """Рыцарь приходит в город и прямо из стойки: пока щит в сумке, закупка купила бы второй."""
        text = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterOutfit.java").read_text(encoding="utf-8")
        chores = text[text.index("return guestChores(player, template, unsold);"):text.index("buyGear(player, template, reserve, behind, walked)")]
        self.assertLess(chores.index("PhantomCardGear.restore(player);"), chores.index("equipBetterDrops(player)"))

    def test_everyone_asks_before_pressing(self):
        """Жмут умения три пути: автобой, такт напарника и удар по белому. Запрет перед самым кастом отката не ставит, поэтому спросить надо до нажатия; занятого отходом не трогает никто."""
        source = MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom"
        companion = (source / "PhantomCompanionManager.java").read_text(encoding="utf-8")

        def part(text, sig):
            return text[text.index(sig):text.index("\n\t}", text.index(sig))]

        cast = part(companion, "private static boolean castSkill(")
        self.assertLess(cast.index("!PhantomClassCards.may(phantom, skill, enemy)"), cast.index("PhantomCompat.useMagic("))
        force = part((source / "PhantomForceAttack.java").read_text(encoding="utf-8"), "static boolean strike(")
        self.assertLess(force.index("PhantomClassCards.may(player, skill, enemy)"), force.index("PhantomCompat.useMagic("))
        attack = part(companion, "private static void attack(Player phantom, Creature enemy, boolean professionAssist)")
        self.assertLess(attack.index("if (PhantomClassCards.busy(phantom,"), min(attack.index(s) for s in ("PhantomAreaSkills.against(", "castSkill(", "setIntentionAttack(")))
        pace = part(companion, "private static void paceCasts(")
        self.assertLess(pace.index("PhantomClassCards.busy(phantom, now)"), pace.index("castSkill("))
        think = companion[companion.index("PhantomHunterOutfit.partySupplies(phantom") - 400:companion.index("lead(companion, phantom, anchor);")]
        self.assertIn("&& !PhantomClassCards.escaping(phantom))", think, "закупка вернула бы пороги зелья и маны посреди отхода")
        self.assertIn("PhantomClassCards.busy(phantom, now)", think)
        patch = (MODULE.parent / "patches/epilogue/0512-native-legacy-gameplay.patch").read_text(encoding="utf-8")
        self.assertRegex(patch, r"\n\+[^\n]*!PhantomClassCards\.may\(phantom, skill, enemy\)")

    def test_flank(self):
        """Обход мирного моба: идёт в точку за спиной, пока далеко — времени не считает, повернулся — идёт к новой, за семь секунд не вышло — бьёт как есть."""
        run(FLANK + body("PhantomFlank").replace("final class", "class"))

    @unittest.skipUnless(SERVER.is_dir(), "нет датапака High Five (servers/ не в git)")
    def test_numbers_match_the_server(self):
        """Опечатка в номере молчала бы: такого умения пешка просто не знает. Заряды, камни и дистанция рывка — тоже из датапака."""
        parents, learned, skills = {}, {}, {}
        for file in (SERVER / "stats/players/skillTrees").rglob("*.xml"):
            for tree in ET.parse(file).getroot().iter("skillTree"):
                if tree.get("type") == "classSkillTree" and tree.get("classId"):
                    parents[tree.get("classId")] = tree.get("parentClassId")
                    levels = learned.setdefault(tree.get("classId"), {})
                    for skill in tree.iter("skill"):
                        levels[skill.get("skillId")] = min(levels.get(skill.get("skillId"), 99), int(skill.get("getLevel")))
        cards = list(ET.parse(OWN).getroot().iter("card"))
        named = {line.get("id") for card in cards for line in card.iter("attack")} | {card.get("stance") for card in cards if card.get("stance")}
        for file in (SERVER / "stats/skills").rglob("*.xml"):
            for skill in ET.parse(file).getroot().iter("skill"):
                if skill.get("id") in named:
                    skills[skill.get("id")] = skill

        def knows(class_id, skill_id):
            level = 99
            while class_id:
                level = min(level, learned.get(class_id, {}).get(skill_id, 99))
                class_id = parents.get(class_id)
            return level

        for card in cards:
            numbers = [line.get("id") for line in card] + [n for line in card for n in (line.get("saves") or "").split(",") if n]
            numbers += [n.split(":")[0] for a in ("last", "escape", "spoil", "massSpoil", "sweep", "charge", "fury", "convert", "sprint", "trap", "summon", "pain", "stance") for n in (card.get(a) or "").split(",") if n]
            if card.get("form"):
                form = card.get("form")
                name = card.get("name")
                self.assertEqual(skills[card.get("stance")].findtext("./effects/effect[@name='Transformation']/id"), form, name)
                tree = ET.parse(SERVER / f"stats/transformations/{int(form):05d}.xml").find("transform")
                self.assertEqual(tree.get("id"), form, name)
                extra = {line.get("id") for line in card.iter("attack") if line.get("form") == "true"}
                self.assertTrue(extra, name)
                for sex in ("Male", "Female"):
                    learned_form = {s.get("id") for s in tree.find(sex).findall("./skills/skill")}
                    self.assertIn(card.get("cancel"), learned_form, name)
                    self.assertLessEqual(extra, learned_form, name)
                numbers = [n for n in numbers if n not in extra]
            for number in set(numbers):
                self.assertLessEqual(min(knows(c, number) for c in card.get("classes").split(",")), int(card.get("maxLevel", 85)), f"{card.get('name')}: {number} не учит никто")
            last = {n for n in (card.get("last") or "").split(",") if n}
            for line in card.iter("attack"):
                skill, name = skills[line.get("id")], f"{card.get('name')}: {line.get('id')}"
                self.assertNotEqual(skill.findtext("targetType"), "SELF", f"{name} — умение на себя: в очереди ударов оно запирает её в пати, его жмёт такт (self)")
                if skill.findtext("affectRange") and skill.findtext("targetType") != "ONE":
                    self.assertTrue(line.get("pack") or line.get("lone"), f"{name} бьёт по кругу и соседей не смотрит")
                if last and (skill.findtext("mpConsume") or "0") not in ("0", "5") and not line.get("manaAbove") and not card.get("near"):
                    kept = {n for n in (line.get("saves") or "").split(",") if n}
                    # Удар, ради которого бережёт, сам бережёт ману на спасение: этого хватает.
                    kept |= {n for other in card.iter("attack") if other.get("id") in kept for n in (other.get("saves") or "").split(",") if n}
                    self.assertTrue(last & kept, f"{name} съест ману на спасение")
                text = re.sub(r"<not>.*?</not>", "", ET.tostring(skills[line.get("id")], encoding="unicode"), flags=re.S)
                need = re.search(r'Charges="(\d+)"', text)
                if need and line.get("charges") not in ("half", "full"):
                    self.assertGreaterEqual(int(line.get("charges", 0)), int(need[1]), f"{card.get('name')}: зарядов на {line.get('id')}")
                item = [re.search(rf"<{tag}>(\d+)<", text) for tag in ("itemConsumeId", "itemConsumeCount")]
                if all(item):
                    self.assertEqual(line.get("item"), f"{item[0][1]}:{item[1][1]}", f"{card.get('name')}: расходник на {line.get('id')}")
                leap = re.search(r'mindistance="(\d+)"', text)
                if leap:
                    self.assertGreaterEqual(int(line.get("beyond", 0)), int(leap[1]), f"{card.get('name')}: рывок {line.get('id')} вплотную")

    def test_files_read_without_a_word(self):
        """Всё, что написано в файлах, код понимает: ни одной пропущенной карточки."""
        files = [f for f in [COMMON, MODULE / "ess_crow/dist/game/data/L2HubClassCards.xml", OWN] if f.exists()]
        run(IMPORTS + """class Check { public static void main(String[] a) throws Exception { for (String f : List.of(%s)) { final List<String> said = new ArrayList<>(); final PhantomClassCardModel.Sheet sheet = PhantomClassCardModel.read(new File(f), said::add);
            assert said.isEmpty() : f + ": " + said; assert !sheet.cards().isEmpty(); } } }
        """ % ", ".join(f'"{f.as_posix()}"' for f in files) + body("PhantomClassCardModel"))


READING = r"""
class Check
{
	static List<String> said = new ArrayList<>();

	static PhantomClassCardModel.Sheet sheet(String cards) throws Exception
	{
		final File file = File.createTempFile("cards", ".xml");
		java.nio.file.Files.writeString(file.toPath(), "<list>" + cards + "</list>");
		said.clear();
		final PhantomClassCardModel.Sheet sheet = PhantomClassCardModel.read(file, said::add);
		file.delete();
		return sheet;
	}

	public static void main(String[] args) throws Exception
	{
		final String good = "<card name='A' classes='1' last='121,139' lastBelow='30' staff='true'><attack id='*' fresh='true' alone='false' tries='2' saves='5,5'/><buff id='7' fight='true'/></card>";
		PhantomClassCardModel.Sheet s = sheet(good);
		final PhantomClassCardModel.Card card = s.card(1, 50);
		assert said.isEmpty() && card.list("last").equals(List.of(new PhantomClassCardModel.Pick(121, 0), new PhantomClassCardModel.Pick(139, 0))) && (card.value("staff", 0) == 1) : said;
		final PhantomClassCardModel.Attack line = card.attacks().get(0);
		assert line.fresh() && !line.alone() && (line.term("tries") == 2) && line.saves().equals(List.of(5, 5)) && (line.id() == PhantomClassCardModel.ANY) && card.buffs().get(0).fight();
		// Каждая из ошибок стоит своей карточки, но не чужих.
		for (String bad : List.of("<card name='B' classes='2' restHp='много'/>", "<card name='B' classes='2' fly='1'/>", "<card name='B' classes='2'><attack id='1' selfOver='5'/></card>", "<card name='B' classes='2'><attack id='1' tries='раз'/></card>",
			"<card name='B' classes='2'><attack/></card>", "<card name='B' classes='2'><buff id='1' pack='3'/></card>", "<card name='B' classes='2'><jump id='1'/></card>", "<card name='B' classes='2' last='121;139'/>"))
		{
			s = sheet(bad + good); assert (said.size() == 1) && said.get(0).startsWith("card B is skipped") && (s.cards().size() == 1) && (s.card(1, 50) != null) : bad + ": " + said;
		}
		s = sheet("<heals ids='1,x'/><convert id='1157' hp='75'/><shield/>" + good); assert (said.size() == 2) && (s.convert().id() == 1157) && s.heals().isEmpty() && (s.cards().size() == 1) : said;
		// Дополнение хроники: его карточки раньше, остальное — общее.
		final PhantomClassCardModel.Sheet common = sheet("<heals ids='1,2'/><convert id='3' hp='75'/><card name='Общая' classes='1,2'/>"), own = sheet("<heals ids='9,1'/><card name='Своя' classes='1' minLevel='40'/>"), both = common.with(own);
		assert both.card(1, 40).name().equals("Своя") && both.card(1, 39).name().equals("Общая") && both.card(2, 40).name().equals("Общая") && both.heals().equals(List.of(9, 1, 2)) && (both.convert().id() == 3);
	}
}
"""

TERMS = r"""
class Check
{
	static final Map<Integer, Long> bag = new HashMap<>();
	static final Set<Integer> wait = new HashSet<>(), marked = new HashSet<>();
	static int room;

	static PhantomClassCardModel.Skills skills = new PhantomClassCardModel.Skills()
	{
		public boolean marked(int id) { return marked.contains(id); } public boolean lone(int range) { return range <= room; } public boolean ready(int id) { return !wait.contains(id); } public long count(int id) { return bag.getOrDefault(id, 0L); } public int tries(int id) { return 0; } public double cost(int id) { return 10; } public double failure(int id) { return 0; } public int pack(int id) { return 1; }
	};

	static PhantomClassCardModel.Card card(String inside) throws Exception
	{
		final File file = File.createTempFile("cards", ".xml");
		java.nio.file.Files.writeString(file.toPath(), "<list><card classes='1' charge='8' restHp='60' summon='1334:56,1129:44' stance='1520' form='316' cancel='838' swap='78:7900' buySecond='25' songs='2' thirdMp='60' fighters='2' teamHp='85'>" + inside + "</card></list>");
		return PhantomClassCardModel.read(file, problem -> { throw new AssertionError(problem); }).cards().get(0);
	}

	static PhantomClassCardModel.View view(double hp, double mp, double targetHp, double distance, int charges, String... now) { return new PhantomClassCardModel.View(hp, mp, 100, targetHp, distance, charges, 5, new HashSet<>(List.of(now))); }

	/** Жмёт ли удар с этими условиями. */
	static boolean hits(String terms, PhantomClassCardModel.View view) throws Exception { return PhantomClassCardModel.queue(card("<attack id='1' " + terms + "/>"), List.of(1), view, skills).contains(1); }

	public static void main(String[] args) throws Exception
	{
		final PhantomClassCardModel.Card necro = card("");
		assert (necro.summon(43, id -> true) == 0) && (necro.summon(44, id -> true) == 1129) && (necro.summon(56, id -> true) == 1334);
		assert (necro.summon(76, id -> id == 1129) == 1129) && (necro.summon(76, id -> id == 1154) == 0) : "берёт только выученного слугу из списка";
		final PhantomClassCardModel.Card form = card("");
		assert !form.physical(1, 100) && !form.physical(2, 84) && form.physical(2, 85);
		final var heal = card("<self id='1488' aimSelf='true' under='1487'/><self id='1487' aimSelf='true' missing='1487'/>").acts();
		assert !PhantomClassCardModel.effects(heal.get(0), id -> false) && PhantomClassCardModel.effects(heal.get(0), id -> id == 1487);
		assert PhantomClassCardModel.effects(heal.get(1), id -> false) && !PhantomClassCardModel.effects(heal.get(1), id -> id == 1487);
		assert (form.songs(false, false, 90) == 2) && (form.songs(false, true, 59) == 2) && (form.songs(false, true, 60) == 3);
		assert form.songs(true, false, 60) == Integer.MAX_VALUE;
		assert (form.weapon(78) == 7900) && (form.weapon(71) == 71);
		assert form.spare(100, 25) && !form.spare(99, 25) && !form.spare(100, 0) && !form.spare(-1, 25) && !form.spare(Long.MAX_VALUE, Long.MAX_VALUE);
		assert form.form(false, false, view(80, 35, 100, -1, 0, "solo"), 1.2) && !form.form(false, false, view(79, 35, 100, -1, 0, "solo"), 1.2);
		assert form.form(true, false, view(65, 20, 100, -1, 0, "solo"), 1.2) && !form.form(true, false, view(64, 20, 100, -1, 0, "solo"), 1.2);
		assert !form.form(true, false, view(90, 19, 100, -1, 0, "solo"), 1) && !form.form(true, false, view(90, 99, 100, -1, 0, "party"), 1) && !form.form(false, false, view(90, 99, 100, -1, 0, "solo"), 1.21);
		assert form.form(true, true, view(48, 9, 100, -1, 0, "solo"), 1) && !form.form(false, true, view(48, 9, 100, -1, 0, "solo"), 1);
		assert hits("form='true'", view(80, 50, 100, 50, 0, "form")) && !hits("form='true'", view(80, 50, 100, 50, 0));
		assert hits("selfAbove='50'", view(60, 0, 100, 50, 0)) && !hits("selfAbove='50'", view(50, 0, 100, 50, 0));
		assert hits("beyond='200'", view(100, 0, 100, 200, 0)) && !hits("beyond='200'", view(100, 0, 100, 199, 0)) && !hits("beyond='200'", view(100, 0, 100, -1, 0)) : "рывок — только издалека, и в первый раз тоже";
		assert hits("tough='true'", view(100, 0, 100, 50, 0, "tough")) && !hits("tough='true'", view(100, 0, 100, 50, 0)) && hits("begun='true'", view(100, 0, 100, 50, 0, "begun")) && !hits("begun='true'", view(100, 0, 100, 50, 0));
		assert hits("position='back'", view(100, 0, 100, 50, 0, "back", "notFront")) && !hits("position='back'", view(100, 0, 100, 50, 0, "notFront")) && hits("position='notFront'", view(100, 0, 100, 50, 0, "notFront")) && !hits("position='notFront'", view(100, 0, 100, 50, 0));
		// Заряды: число, половина и все; из пяти половина — три.
		assert hits("charges='2'", view(100, 0, 100, 50, 2)) && !hits("charges='2'", view(100, 0, 100, 50, 1)) && hits("charges='half'", view(100, 0, 100, 50, 3)) && !hits("charges='half'", view(100, 0, 100, 50, 2)) && hits("charges='full'", view(100, 0, 100, 50, 5)) && !hits("charges='full'", view(100, 0, 100, 50, 4));
		assert hits("chargesBelow='full'", view(100, 0, 100, 50, 4)) && !hits("chargesBelow='full'", view(100, 0, 100, 50, 5)) && !hits("chargesBelow='1'", view(100, 0, 100, 50, 1));
		bag.put(5589, 2L); assert hits("item='5589:2'", view(100, 0, 100, 50, 0)) && !hits("item='5589:3'", view(100, 0, 100, 50, 0));
		for (String state : List.of("few", "calm", "held", "hitsMe", "party", "solo", "healer")) { assert hits(state + "='true'", view(100, 0, 100, 50, 0, state)) && !hits(state + "='true'", view(100, 0, 100, 50, 0)) : state; }
		marked.add(1435); assert hits("marked='1435'", view(100, 0, 100, 50, 0)) && !hits("marked='1512'", view(100, 0, 100, 50, 0)); room = 300; assert hits("lone='300'", view(100, 0, 100, 50, 0)) && !hits("lone='301'", view(100, 0, 100, 50, 0));
		// Пачка: две подряд легко — на одного больше, но не больше карточки; едва выжил — на одного меньше.
		assert (PhantomClassCardModel.pulls(2, 3, 2, 0.8) == 3) && (PhantomClassCardModel.pulls(2, 3, 1, 0.8) == 2) && (PhantomClassCardModel.pulls(3, 3, 2, 0.8) == 3) && (PhantomClassCardModel.pulls(3, 3, 0, 0.34) == 2) && (PhantomClassCardModel.pulls(2, 3, 0, 0.2) == 1) && (PhantomClassCardModel.pulls(1, 3, 0, 0.2) == 1) && PhantomClassCardModel.easy(0.6) && !PhantomClassCardModel.easy(0.59);
		// Без зарядов первое дело очередь не запирает.
		final PhantomClassCardModel.Card glad = card("<attack id='5' charges='3' alone='true'/><attack id='6' charges='2'/><attack id='1'/>");
		assert PhantomClassCardModel.queue(glad, List.of(5, 6, 1), view(100, 0, 100, 50, 3), skills).equals(List.of(5)) && PhantomClassCardModel.queue(glad, List.of(5, 6, 1), view(100, 0, 100, 50, 2), skills).equals(List.of(6, 1)) && PhantomClassCardModel.queue(glad, List.of(5, 6, 1), view(100, 0, 100, 50, 0), skills).equals(List.of(1));
		wait.add(5); assert PhantomClassCardModel.queue(glad, List.of(5, 6, 1), view(100, 0, 100, 50, 3), skills).equals(List.of(5, 6, 1)) : "на откате или не хватает камней — тоже"; wait.clear();
		// Заряжается: между мобами — до полного, в бою — только когда на удар не хватает и моб здоровый; побитый — никогда.
		assert PhantomClassCardModel.charges(glad, List.of(5, 6), view(100, 0, 100, -1, 4), false) && !PhantomClassCardModel.charges(glad, List.of(5, 6), view(100, 0, 100, -1, 5), false) && !PhantomClassCardModel.charges(glad, List.of(5, 6), view(20, 0, 100, -1, 0), false);
		assert !PhantomClassCardModel.charges(glad, List.of(5, 6), view(59, 0, 100, -1, 0), false) && PhantomClassCardModel.charges(glad, List.of(5, 6), view(60, 0, 100, -1, 0), false) && PhantomClassCardModel.charges(glad, List.of(5, 6), view(45, 0, 80, 50, 0), true) : "пора садиться: заряд застал бы такт в касте и повёл побитого в новый бой";
		assert PhantomClassCardModel.charges(glad, List.of(5, 6), view(100, 0, 80, 50, 1), true) && !PhantomClassCardModel.charges(glad, List.of(5, 6), view(100, 0, 80, 50, 2), true) && !PhantomClassCardModel.charges(glad, List.of(5, 6), view(100, 0, 40, 50, 0), true);
		assert !PhantomClassCardModel.charges(glad, List.of(1), view(100, 0, 80, 50, 0), true) : "удара на зарядах не знает";
		// Баф со своими порогами.
		final PhantomClassCardModel.Buff frenzy = card("<buff id='176' fight='true' selfBelow='60' selfAbove='30' targetAbove='40' tough='true'/>").buffs().get(0);
		assert PhantomClassCardModel.fits(frenzy, view(50, 0, 50, 50, 0, "tough")) && !PhantomClassCardModel.fits(frenzy, view(60, 0, 50, 50, 0, "tough")) && !PhantomClassCardModel.fits(frenzy, view(30, 0, 50, 50, 0, "tough")) && !PhantomClassCardModel.fits(frenzy, view(50, 0, 40, 50, 0, "tough")) && !PhantomClassCardModel.fits(frenzy, view(50, 0, 50, 50, 0));
		// Переключатель: пороги включения и выключения разные, иначе он щёлкал бы; вне боя боевой гаснет.
		final PhantomClassCardModel.Toggle fists = card("<toggle id='222' fight='true' selfOn='60' selfOff='40'/>").toggles().get(0), aura = card("<toggle id='481'/>").toggles().get(0), stance = card("<toggle id='312' position='back' tough='true' on='60' off='40'/>").toggles().get(0);
		assert (PhantomClassCardModel.turn(fists, false, true, view(60, 0, 100, 50, 0)) > 0) && (PhantomClassCardModel.turn(fists, false, true, view(59, 0, 100, 50, 0)) == 0) && (PhantomClassCardModel.turn(fists, true, true, view(41, 0, 100, 50, 0)) == 0) && (PhantomClassCardModel.turn(fists, true, true, view(39, 0, 100, 50, 0)) < 0);
		assert (PhantomClassCardModel.turn(fists, false, false, view(100, 0, 100, -1, 0)) == 0) && (PhantomClassCardModel.turn(fists, true, false, view(100, 0, 100, -1, 0)) < 0) && (PhantomClassCardModel.turn(aura, false, false, view(1, 0, 100, -1, 0)) > 0) && !aura.costly() && fists.costly() && stance.costly();
		assert (PhantomClassCardModel.turn(stance, false, true, view(100, 70, 100, 50, 0, "tough", "back")) > 0) && (PhantomClassCardModel.turn(stance, false, true, view(100, 70, 100, 50, 0, "tough")) == 0) && (PhantomClassCardModel.turn(stance, true, true, view(100, 70, 100, 50, 0, "tough")) == 0) : "моб повернулся — не щёлкать";
		assert (PhantomClassCardModel.turn(stance, true, true, view(100, 70, 100, 50, 0, "back")) < 0) && (PhantomClassCardModel.turn(stance, true, true, view(100, 39, 100, 50, 0, "tough", "back")) < 0);
		// Перед кастом смотрят только на то, что могло измениться по дороге; двум строкам одного удара хватает одной.
		final PhantomClassCardModel.Card dagger = card("<attack id='30' position='notFront' manaAbove='50'/><attack id='344' position='back'/><attack id='344' tough='true'/><attack id='315' selfAbove='45'/>");
		assert !PhantomClassCardModel.still(dagger, 30, view(100, 0, 100, 50, 0)) && PhantomClassCardModel.still(dagger, 30, view(100, 0, 100, 50, 0, "notFront")) && PhantomClassCardModel.still(dagger, 344, view(100, 0, 100, 50, 0)) && !PhantomClassCardModel.still(dagger, 315, view(40, 0, 100, 50, 0)) && PhantomClassCardModel.still(dagger, 315, view(50, 0, 100, 50, 0)) && PhantomClassCardModel.still(dagger, 999, view(1, 0, 100, 50, 0));
	}
}
"""

CARDS = """<list>
	<card name="глад" classes="2" charge="8" last="442,121" lastBelow="30" escape="442" stock="5589:90" stockParty="1"><attack id="7" charges="2" item="5589:3" alone="true"/><attack id="6" charges="2"/><attack id="315" selfAbove="45"/><buff id="78" fight="true"/><buff id="176" fight="true" selfBelow="60" selfAbove="30" targetAbove="20"/></card>
	<card name="кинжал" classes="8" sneak="1"><attack id="30" position="notFront" targetAbove="25" alone="true"/><attack id="263"/></card>
	<card name="тирант" classes="48"><attack id="54"/><toggle id="222" fight="true" selfOn="60" selfOff="40"/><toggle id="481"/><buff id="77"/><buff id="91"/></card>
	<card name="дестр" classes="46" restHp="60" potion="50" last="121,139" lastBelow="25" fury="176" furyHp="30" convert="417" convertHp="85"><attack id="315" few="true" alone="true"/><attack id="190"/></card>
	<card name="дозор" classes="23" last="111,769,922" lastBelow="30" escape="922"><attack id="263"/><toggle id="312" position="back" tough="true" on="60" off="40"/><toggle id="481"/></card>
	<card name="певец заклинаний" classes="27" stock="3031:60"><attack id="1235"/><buff id="1047"/><buff id="1238"/></card>
<card name="хладнокровный маг" classes="12" staff="1" hits="2" potionHit="85" near="250" edge="10" hitEdge="25"><attack id="1177"/></card>
	<card name="ветеран" classes="89"><self id="121" selfBelow="60"/><attack id="36" pack="2"/></card>
	<card name="варлорд" classes="3" pull="3" pullWeak="80"><attack id="36" pack="2"/></card>
<card name="Кто пьёт ману" classes="110"><attack id="200" manaAbove="50" /></card>
</list>"""

FIGHT = r"""
class Check
{""" + HELPERS + r"""
	static boolean veto(Player p, int id, Object target) { final TerminateReturn back = FunctionEventListener.last.apply(new OnCreatureSkillUse(p, p.learned.get(id), (WorldObject) target)); return (back != null) && back.terminate(); }

	static boolean may(Player p, int id, Object target) { return PhantomClassCards.may(p, p.learned.get(id), (WorldObject) target); }

	public static void main(String[] args)
	{
		ore();
		charges();
		escape();
		sneak();
		toggles();
		fury();
		saved();
		self();
		reviewed();
		pull();
		press();
		worn();
		drinks();
	}

	/** Порог маны бережёт её на потом. Ведомому с банками беречь нечего: он в пати пьёт и докупает сам. */
	static void drinks()
	{
		final Player p = player(110, 200); PhantomClassCards.setup(p, List.of(200)); p.target = mob(p, 50); p.mp = 30; p.bank = 726; assert queue(p).isEmpty() : "один бережёт";
		p.party = new Party(List.of(p)); assert queue(p).equals(List.of(200)) : "в пати с банками бережёт ману"; p.bank = 0; assert queue(p).isEmpty() : "банок нет"; p.mp = 60; assert queue(p).equals(List.of(200));
	}

	static void ore()
	{
		final Player p = player(27, 1235, 1047, 1238);
		p.mage = true;
		final Skill regen = p.learned.get(1047);
		regen.item = 3031;
		regen.items = 15;
		for (int count : List.of(0, 14))
		{
			p.bag.put(3031, count);
			PhantomSupport.buffs.clear();
			assert PhantomClassCards.act(p, now, false) && PhantomSupport.buffs.equals(List.of(1238)) : PhantomSupport.buffs;
		}
		PhantomSupport.on.add(1238);
		assert !PhantomClassCards.act(p, now, false) : "не ждёт руды между мобами";
		assert PhantomClassCards.stock(p).equals(List.of(new PhantomClassCardModel.Pick(3031, 60)));
		assert PhantomClassCards.stocks(p, 3031);
		p.bag.put(3031, 15);
		PhantomSupport.buffs.clear();
		assert PhantomClassCards.act(p, now, false) && PhantomSupport.buffs.equals(List.of(1047));
		PhantomSupport.on.add(1047);
		assert !PhantomClassCards.act(p, now, false);
		p.learned.remove(1047);
		assert PhantomClassCards.stock(p).isEmpty() : "ещё не знает бафа";
	}

	static void charges()
	{
		Player p = player(2, 6, 315, 7, 8, 78, 176); p.learned.get(8).level = 5; p.learned.get(7).charges = 0; p.learned.get(7).item = 5589; p.learned.get(7).items = 3; p.learned.get(6).charges = 2; PhantomClassCards.setup(p, List.of(6, 315));
		p.target = null; step(p); assert p.buffs.equals(List.of(8)) : "между мобами заряжается"; p.charges = 5; step(p); assert p.buffs.isEmpty() : "полный";
		final Monster a = mob(p, 50); p.target = a; p.charges = 1; step(p); assert p.buffs.contains(8) && p.skills.equals(List.of(315)) : "на удар не хватает: " + p.skills + p.buffs; p.charges = 2; assert queue(p).equals(List.of(6, 315)) && p.buffs.isEmpty() : p.skills;
		p.bag.put(5589, 3); assert queue(p).equals(List.of(7)) : "камни есть: " + p.skills; p.gift = 3; assert !queue(p).contains(7) : "тратит камни хозяина: " + p.skills; p.gift = 0;
		// Расходник кончился между сверкой и ударом: умение в очереди есть, а жать его нечем — остальные не ждут.
		p.learned.get(7).items = 4; assert queue(p).equals(List.of(7, 6, 315)) : p.skills; p.learned.get(7).items = 3; p.bag.clear();
		a.hp = 30; p.charges = 0; step(p); assert p.buffs.isEmpty() : "моб почти готов — не до зарядов"; a.hp = 100;
		p.charges = 0; step(p); assert p.buffs.contains(8); PhantomClassCards.release(p); assert p.buffs.isEmpty(); PhantomHuntersConfig.HUNTER_COMBAT_FIXES = true; step(p); p.charges = 5; step(p); assert p.buffs.isEmpty(); PhantomClassCards.release(p); assert p.buffs.contains(8) : "охота кончилась — как собирал автобой"; PhantomHuntersConfig.HUNTER_COMBAT_FIXES = false;
		// Удар за своё HP: перед кастом проверяется ещё раз, и на боссе, где карточка очередь отпустила, тоже.
		step(p); p.hp = 100; assert !veto(p, 315, a); assert may(p, 315, a); p.hp = 40; assert veto(p, 315, a) && !veto(p, 6, a) && !may(p, 315, a) && may(p, 6, a);
		// Запрет перед кастом отката не ставит: такой удар не должен даже попасть в очередь, иначе босса пешка не бьёт вообще.
		p.hp = 100; a.raid = true; step(p); assert p.skills.contains(315) && !p.skills.contains(7) : "камни на одного босса: " + p.skills; p.hp = 40; step(p); assert !p.skills.contains(315) && p.skills.contains(6) && veto(p, 315, a) : "жмёт запрещённое: " + p.skills; p.hp = 100; step(p); assert p.skills.contains(315) && !veto(p, 315, a);
		final Player other = new Player(); other.learn(315, "NONE", 40); assert !veto(other, 315, a) : "чужих и живых не касается";
		// Боевой баф со своими порогами: и HP, и здоровье моба — из карточки, а не «половина моба».
		a.raid = false; p.hp = 50; a.hp = 25; PhantomSupport.on.add(78); p.cast = 0; assert PhantomClassCards.act(p, now, false) && (p.cast == 176); p.cast = 0; p.hp = 70; assert !PhantomClassCards.act(p, now, false) && (p.cast == 0); p.hp = 50; a.hp = 15; assert !PhantomClassCards.act(p, now, false);
		// Камни — тому, кто ходит в пати.
		assert PhantomClassCards.stock(p).isEmpty() : "одиночке массовые удары ни к чему"; p.party = new Party(List.of(p)); assert PhantomClassCards.stock(p).equals(List.of(new PhantomClassCardModel.Pick(5589, 90))); p.party = null; PhantomConsta.all.add(p.getName()); assert PhantomClassCards.stock(p).size() == 1; p.learned.remove(7); assert PhantomClassCards.stock(p).isEmpty() : "удара ещё не знает"; PhantomConsta.all.clear();
	}

	static void escape()
	{
		Player p = player(2, 442, 121, 6, 8); p.learned.get(442).charges = 5; p.learned.get(8).level = 8; final Monster a = mob(p, 50); p.target = a; p.potion = 50; p.hp = 20; step(p);
		// Зарядов на первое спасение нет — второе, и после него дерётся дальше.
		p.cast = 0; assert PhantomClassCards.lastStand(p) && (p.cast == 121) && p.auto && !PhantomClassCards.escapes(p, now) && (p.potion == 50);
		p.charges = 5; p.cast = 0; p.buffs.add(8); p.intention = Intention.ATTACK; assert PhantomClassCards.lastStand(p) && (p.cast == 442) && !p.auto && (p.potion == 0) && (p.intention != Intention.ATTACK) : "атака и зелье сняли бы неуязвимость";
		// Под неуязвимостью не работает ничего: ни удар, ни заряд, ни зелье, ни мана-банка; само спасение — можно.
		assert !may(p, 6, a) && veto(p, 6, a) && may(p, 442, p) && !veto(p, 442, p) && (p.bank == 0) && p.buffs.isEmpty(); p.charges = 0; p.hp = 45; step(p); assert p.skills.isEmpty() && p.buffs.isEmpty() : "заряд снял бы неуязвимость: " + p.skills + p.buffs; p.hp = 20; assert PhantomClassCards.potion(p, 50) == 0 : "закупка в пати вернула бы порог"; assert PhantomClassCards.escaping(p) && PhantomClassCards.busy(p, now); p.moving = false;
		p.casting = true; assert PhantomClassCards.escapes(p, now) && !p.moving; p.casting = false; p.moves = 0; assert PhantomClassCards.escapes(p, now) && (p.moves == 1) : "уходит"; assert PhantomClassCards.escapes(p, now + 10400);
		assert !PhantomClassCards.escapes(p, now + 11100) && (p.potion == 50) && (p.bank == 726) : "время вышло — зелье снова можно"; assert !PhantomClassCards.escapes(p, now) && may(p, 6, a);
		// Никто не гонится — отходить не от кого: пора садиться.
		p.charges = 5; assert PhantomClassCards.lastStand(p) && PhantomClassCards.escaping(p); a.victim = null; assert !PhantomClassCards.escapes(p, now) && (p.potion == 50);
		// Охота кончилась посреди отхода (позвали на дуэль): заряжаться начнёт, только когда неуязвимость спадёт.
		a.victim = p; p.hp = 20; p.charges = 5; p.cast = 0; PhantomHuntersConfig.HUNTER_COMBAT_FIXES = true; assert PhantomClassCards.lastStand(p) && (p.cast == 442); PhantomClassCards.release(p); assert !p.buffs.contains(8) : "заряд снял бы её: " + p.buffs; assert !PhantomClassCards.escapes(p, now + 11100) && p.buffs.contains(8) : p.buffs; PhantomHuntersConfig.HUNTER_COMBAT_FIXES = false;
		// Героя забрал хозяин посреди отхода: зелье снова пьётся.
		a.victim = p; p.hp = 20; PhantomClassCards.lastStand(p); assert p.potion == 0; PhantomClassCards.forget(p); assert (p.potion == 50) && (p.bank == 726);
	}

	static void sneak()
	{
		Player p = player(8, 30, 263); step(p); assert p.skills.isEmpty() && !p.actions.contains(2) : "моба ещё нет, а автоатака уже снята: иначе автобой ударил бы его в лицо";
		final Monster a = mob(null, 500); p.target = a; PhantomFlank.sneak = PhantomFlank.Sneak.WALKS; assert queue(p).isEmpty() && !p.actions.contains(2) : "обходит: " + p.skills;
		PhantomFlank.sneak = PhantomFlank.Sneak.BEHIND; assert queue(p).equals(List.of(30)) && !p.actions.contains(2) : "за спиной: " + p.skills;
		a.hp = 60; a.victim = p; a.combat = true; a.x = 50; PhantomFlank.side = 0; assert queue(p).equals(List.of(263)) && p.actions.contains(2) : "началось, моб смотрит на него: " + p.skills;
		PhantomFlank.side = 1; assert queue(p).equals(List.of(30)) : "сбоку удар проходит"; assert !veto(p, 30, a) && may(p, 30, a); PhantomFlank.side = 0; assert veto(p, 30, a) && !veto(p, 263, a) && !may(p, 30, a) && may(p, 263, a) : "обернулся, пока шёл каст";
		a.raid = true; step(p); assert p.skills.equals(List.of(263)) : "боссу в морду: " + p.skills; PhantomFlank.side = 1; step(p); assert p.skills.contains(30); PhantomFlank.side = 0; a.raid = false; p.duel = true; assert !may(p, 30, a) && PhantomClassCards.full(p).contains(30) : "в дуэли спрашивает тот, кто жмёт"; p.duel = false; step(p);
		// Не выходит, удар на откате, моб злой, пати — дерётся как обычно.
		World.mobs.clear(); final Monster b = mob(null, 500); p.target = b; PhantomFlank.sneak = PhantomFlank.Sneak.WALKS; assert queue(p).isEmpty(); PhantomFlank.sneak = PhantomFlank.Sneak.GIVES_UP; assert queue(p).equals(List.of(263)) && p.actions.contains(2) : p.skills; PhantomFlank.sneak = PhantomFlank.Sneak.WALKS;
		step(p); assert !p.actions.contains(2); p.disabled.add(30); step(p); assert p.actions.contains(2) : "на откате"; p.disabled.clear(); step(p); assert !p.actions.contains(2); b.aggro = 300; step(p); assert p.actions.contains(2) : "злой"; b.aggro = 0; step(p); assert !p.actions.contains(2); p.party = new Party(List.of(p)); step(p); assert p.actions.contains(2) : "пати"; p.party = null; step(p); assert !p.actions.contains(2) : "снова один: " + p.skills;
		p.auto = false; step(p); assert p.actions.contains(2) && !p.skills.isEmpty() : "спор за моба: атаку ставят другие"; p.auto = true; step(p); assert !p.actions.contains(2);
		PhantomClassCards.release(p); assert p.actions.contains(2) : "охота кончилась — автоатака на месте";
	}

	static void fury()
	{
		Player p = player(46, 190, 176, 121, 139, 417); p.learned.get(417).hpConsume = 8; for (int id : new int[] {176, 139}) { p.learned.put(id, new Skill(id, "PA_UP", 0, 0, 0)); } final Monster a = mob(p, 50); p.target = a; p.potion = 50; p.hp = 45; step(p);
		assert (PhantomClassCards.restHp(p, 0.45) == 0.6) && (p.potion == 50); p.affected.add(176); step(p); assert (PhantomClassCards.restHp(p, 0.45) == 0.3) && (p.potion == 30) : "под яростью раненым быть выгодно: " + p.potion;
		p.affected.clear(); step(p); assert (p.potion == 50) && (PhantomClassCards.restHp(p, 0.45) == 0.6);
		// Guts лёг бы поверх Frenzy. Без неё — второй в списке.
		p.hp = 20; p.disabled.add(121); p.cast = 0; assert PhantomClassCards.lastStand(p) && (p.cast == 139); p.affected.add(176); p.cast = 0; assert !PhantomClassCards.lastStand(p) && (p.cast == 0) : p.cast; p.disabled.clear(); assert PhantomClassCards.lastStand(p) && (p.cast == 121);
		// Обмен HP на ману — свой у карточки; общий на весь файл этому классу не подходит.
		p.affected.clear(); World.mobs.clear(); p.hp = 90; p.mp = 20; p.cast = 0; assert PhantomClassCards.converts(p, true) && (p.cast == 417); p.hp = 80; p.casting = false; assert !PhantomClassCards.converts(p, true) : "ниже порога карточки";
	}

	/** Своё умение нажато посреди замаха: пока оно ждёт, удар автобоя его не вытесняет. */
	static void press()
	{
		Player p = player(2, 6, 78, 121); p.learned.get(6).charges = 0; p.charges = 5; final Monster a = mob(p, 50); p.target = a; assert queue(p).contains(6); p.cast = 0;
		assert PhantomClassCards.act(p, now, false) && (p.cast == 78) && p.skills.isEmpty() : "удар вытеснил бы боевой баф: " + p.skills; assert queue(p).isEmpty(); p.casting = true; assert queue(p).contains(6) : "каст пошёл — очередь снова на месте"; p.casting = false; assert queue(p).contains(6);
		p.cast = 0; PhantomClassCards.act(p, now, false); assert queue(p).isEmpty(); now += 2000; assert queue(p).contains(6) : "умение не пошло — не ждать же его вечно"; PhantomSupport.on.add(78);
		p.hp = 20; p.cast = 0; assert PhantomClassCards.lastStand(p) && (p.cast == 121) && p.skills.isEmpty() : "и спасение тоже"; p.hp = 100;
		// Долгих бафов бывает пять подряд: автобой между ними моба не берёт, и такт, который застал каст, его не включает.
		p = player(48, 54, 77, 91); World.mobs.clear(); p.target = null; step(p); PhantomSupport.buffs.clear();
		for (int i = 0; i < 2; i++) { p.auto = true; assert PhantomClassCards.act(p, now, false) && !p.auto : i; } p.casting = true; p.cast = 77; assert PhantomClassCards.buffing(p); p.cast = 54; assert !PhantomClassCards.buffing(p); p.casting = false;
		p.auto = true; assert PhantomClassCards.act(p, now, false) && p.auto : "бафы не держатся: слоты полны; воевать всё равно надо"; p.target = mob(null, 300); step(p); p.auto = true; p.target = null; World.mobs.clear(); step(p); PhantomClassCards.act(p, now, false); assert !p.auto : "новый моб — счёт заново";
	}

	/** Добил моба побитым: автобой следующего уже не берёт, отдых решит такт охотника. */
	static void worn()
	{
		Player p = player(46, 190); final Monster a = mob(p, 50); p.target = a; p.hp = 55; step(p); p.auto = true; a.dead = true; Containers.last.consumer.accept(new OnCreatureDeath(p, a)); assert !p.auto : "взял бы нового моба с половиной HP";
		p.auto = true; p.hp = 70; p.target = null; step(p); final Monster b = mob(p, 50); p.target = b; step(p); b.dead = true; Containers.last.consumer.accept(new OnCreatureDeath(p, b)); assert p.auto : "здоров — дальше"; b.dead = false;
		step(p); p.hp = 55; final Monster c = mob(p, 80); p.target = b; step(p); b.dead = true; p.auto = true; Containers.last.consumer.accept(new OnCreatureDeath(p, b)); assert p.auto : "бьёт ещё один: отдыхать рано";
	}

	/** Второе спасение, с откатом в те же четверть часа, не тратит, пока держится первое. */
	static void saved()
	{
		Player p = player(23, 263, 111, 769, 922, 121); for (int id : new int[] {111, 769}) { final Skill skill = new Skill(id, "PA_UP", 0, 0, 0); skill.lasts = 30; p.learned.put(id, skill); } final Monster a = mob(p, 50); p.target = a; p.hp = 29; step(p);
		p.cast = 0; assert PhantomClassCards.lastStand(p) && (p.cast == 111); p.affected.add(111); p.disabled.add(111); p.cast = 0; now += 3000; assert !PhantomClassCards.lastStand(p) && (p.cast == 0) : "сжёг второе через два секунды после первого: " + p.cast;
		// На самом краю — можно, но не то, что сняло бы первое: слот у них один.
		p.hp = 14; assert PhantomClassCards.lastStand(p) && (p.cast == 922) : p.cast; p.hp = 29;
		// Первое кончилось — второе в свой черёд.
		p = player(23, 263, 111, 769); p.learned.get(111).lasts = 30; p.target = mob(p, 50); p.hp = 29; step(p); PhantomClassCards.lastStand(p); p.disabled.add(111); p.cast = 0; now += 31000; assert PhantomClassCards.lastStand(p) && (p.cast == 769);
	}

	/** Рёв лечит: его жмёт такт, а не очередь, и в пати, где автобоя нет, — тоже. */
	static void self()
	{
		for (boolean party : new boolean[] {false, true})
		{
			final Player p = player(89, 36, 121); if (party) { p.party = new Party(List.of(p)); p.auto = false; } final Monster a = mob(p, 50); p.target = a; mob(p, 60); PhantomSupport.on.add(121); p.hp = 55; step(p); assert p.skills.equals(List.of(36)) : "рёв запер очередь: " + p.skills;
			p.cast = 0; assert PhantomClassCards.act(p, now, false) && (p.cast == 121) : "баф ещё висит, а лечить пора, пати: " + party; assert PhantomClassCards.busy(p, now) && queue(p).isEmpty() : "ждёт конца замаха"; now += 2000; assert !PhantomClassCards.busy(p, now) && queue(p).contains(36); p.hp = 70; p.cast = 0; assert !PhantomClassCards.act(p, now, false) && (p.cast == 0); p.party = null;
		}
	}

	/** Прочее из независимой проверки: стойка у хозяина, рисковый, камни, трое. */
	static void reviewed()
	{
		// Стойка берёт ману и вне боя: отпустил бой или забрал хозяин — гаснет, а бесплатная броня остаётся.
		Player p = player(23, 263, 312, 481); p.learned.get(312).toggle = p.learned.get(481).toggle = true; Monster a = mob(p, 50); a.max = a.hp = 200; p.target = a; PhantomFlank.side = 2; step(p); assert p.affected.equals(Set.of(312, 481)) : p.affected; PhantomClassCards.release(p); assert p.affected.equals(Set.of(481)) : "стойка тянет ману: " + p.affected;
		step(p); assert p.affected.contains(312); PhantomClassCards.forget(p); assert p.affected.equals(Set.of(481)); PhantomFlank.side = 0;
		// Рисковый отдыхает ниже 25 %: останавливать его раньше незачем, только время терять.
		p = player(46, 190); p.reckless = true; a = mob(p, 50); p.target = a; p.hp = 45; step(p); p.auto = true; a.dead = true; Containers.last.consumer.accept(new OnCreatureDeath(p, a)); assert p.auto : "рисковый с 45 %"; a.dead = false; step(p); p.hp = 20; a.dead = true; Containers.last.consumer.accept(new OnCreatureDeath(p, a)); assert !p.auto;
		// Камни под удары карточки — не хлам, и когда пати разошлась.
		p = player(2, 6, 7); p.party = null; assert PhantomClassCards.stocks(p, 5589) && !PhantomClassCards.stocks(p, 57) && !PhantomClassCards.stocks(player(46, 190), 5589);
		// hitEdge: побитый бежит только от того, кто и правда отстанет, а не меняет удар на пробежку; зелье пьёт и так.
		for (int speed : new int[] {118, 88}) { p = player(12, 1177); a = mob(p, 100); a.speed = speed; p.target = a; step(p); p.hp = 95; step(p); p.hp = 88; step(p); assert PhantomClassCards.beaten(p) && (PhantomMageRetreat.act(p, now) == (speed == 88)) && (p.potion == 85) : speed + ", " + p.potion; }
		// Трое бьют — удар за своё HP не жмёт: оно нужно ему самому.
		p = player(46, 190, 315); a = mob(p, 50); p.target = a; mob(p, 60); assert queue(p).equals(List.of(315)) : p.skills; mob(p, 70); assert queue(p).equals(List.of(190)) : p.skills;
	}

	static Monster near(int x) { final Monster m = mob(null, x); return m; }

	static void pull()
	{
		// Двух обычных берёт сразу, третьего — только когда две пачки подряд дались легко, и только хилого.
		Player p = player(3, 36); Monster a = mob(p, 50); p.target = a; Monster b = near(200), c = near(300); step(p); assert p.target == b : "за вторым";
		for (int i = 0; i < 2; i++) { b.victim = p; b.combat = true; b.x = 60; p.target = a; now += 7000; step(p); step(p); assert p.target == a : "третьего ещё не берёт"; b.victim = a.victim = null; b.combat = a.combat = false; b.x = 200; step(p); a.victim = p; a.combat = true; }
		b.victim = p; b.combat = true; b.x = 60; p.target = a; now += 7000; step(p); assert p.target == a : "трое обычных — много"; a.max = a.hp = b.max = b.hp = c.max = c.hp = 80; now += 7000; step(p); assert p.target == c : "трое хилых";
		// Столько же мирных может разбудить массовый удар: берёт троих, двое уже бьют — ещё одного.
		p.target = a; now += 7000; c.victim = null; c.combat = false; PhantomClassCards.tick(p, now); assert PhantomAreaSkills.spare >= 0;
		// Едва выжил — снова по двое, ещё раз — по одному; через десять минут пробует опять.
		for (int left = 2; left > 0; left--) { p.hp = 30; p.target = a; now += 7000; step(p); p.hp = 100; a.victim = b.victim = c.victim = null; a.combat = b.combat = c.combat = false; p.target = null; step(p); a.victim = p; a.combat = true; b.victim = left == 2 ? p : null; b.combat = left == 2; p.target = a; now += 7000; step(p); assert p.target == a : left; b.victim = p; b.combat = true; }
		b.victim = null; b.combat = false; p.target = a; now += 601_000; step(p); step(p); assert p.target != a : "через десять минут";
	}

	static void toggles()
	{
		Player p = player(48, 54, 222, 481); p.learned.get(222).toggle = p.learned.get(481).toggle = true; p.hp = 100; step(p); assert p.affected.equals(Set.of(481)) : p.affected;
		final Monster a = mob(p, 50); p.target = a; step(p); assert p.affected.contains(222); p.hp = 50; step(p); assert p.affected.contains(222); p.hp = 35; step(p); assert !p.affected.contains(222) : "HP мало"; p.hp = 100; step(p); assert p.affected.contains(222);
		// Между мобами подряд не щёлкает, а бой кончился — гаснет. Садится — тоже, раньше.
		p.target = null; World.mobs.clear(); step(p); assert p.affected.contains(222); now += 6000; step(p); assert p.affected.equals(Set.of(481)) : p.affected;
		p.target = mob(p, 50); step(p); assert p.affected.contains(222); PhantomClassCards.sit(p, true); assert p.affected.equals(Set.of(481)) && p.sitting; p.sitting = false; step(p); assert p.affected.contains(222); PhantomClassCards.release(p); assert !p.affected.contains(222) : "ушёл со спота";
	}
}
"""

FLANK = r"""
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
record Location(int x, int y, int z) { int getX() { return x; } int getY() { return y; } int getZ() { return z; } }
class Creature { int x, y, heading; int getX() { return x; } int getY() { return y; } int getZ() { return 0; } int getHeading() { return heading; } record Body(double getCollisionRadius) {} Body getTemplate() { return new Body(10); } }
class Monster extends Creature { long born; int getObjectId() { return 7; } long getSpawnTime() { return born; } boolean isInCombat() { return false; } }
class Player extends Creature { Location to; boolean moving; int getObjectId() { return 1; } boolean isInParty() { return false; } boolean isMoving() { return moving; } boolean isCastingNow() { return false; } boolean isMovementDisabled() { return false; } int getInstanceId() { return 0; } void abortAttack() {} void setRunning() {} Player getAI() { return this; } void setIntentionMoveTo(Location l) { to = l; moving = true; } double calculateDistance2D(Creature c) { return Math.hypot(x - c.x, y - c.y); } Player getInventory() { return this; } Item getPaperdollItem(int slot) { return null; } }
class Item { boolean isWeapon() { return true; } Item getTemplate() { return this; } WeaponType getItemType() { return WeaponType.DAGGER; } } enum WeaponType { DAGGER } class Inventory { static final int PAPERDOLL_RHAND = 5; }
class GeoEngine { static GeoEngine getInstance() { return new GeoEngine(); } int getHeight(int x, int y, int z) { return 0; } }
class PhantomCompat { static boolean way = true; static boolean canMoveToTarget(GeoEngine g, int... at) { return way; } }
class PhantomClassCards { static boolean enabled() { return true; } } class PhantomHunterOutfit { static Player victimOf(Monster m) { return null; } }
class Check
{
	public static void main(String[] args)
	{
		final Player p = new Player(); final Monster m = new Monster(); p.x = 900; // моб в нуле смотрит на восток, прямо на него
		assert PhantomFlank.front(p, m) && !PhantomFlank.behind(p, m); p.x = -900; assert PhantomFlank.behind(p, m) && !PhantomFlank.front(p, m); p.x = 0; p.y = 900; assert !PhantomFlank.behind(p, m) && !PhantomFlank.front(p, m) : "сбоку"; p.x = 900; p.y = 0;
		assert (PhantomFlank.sneak(p, m, 0) == PhantomFlank.Sneak.WALKS) && (p.to.x() < 0) && (Math.abs(p.to.y()) < 5) : p.to;
		// Далеко — время не идёт. Моб повернулся — новая точка.
		assert PhantomFlank.sneak(p, m, 60000) == PhantomFlank.Sneak.WALKS; m.heading = 16384; assert (PhantomFlank.sneak(p, m, 60500) == PhantomFlank.Sneak.WALKS) && (p.to.y() < 0) : p.to; m.heading = 0; PhantomFlank.sneak(p, m, 60600);
		p.x = -45; assert PhantomFlank.sneak(p, m, 61000) == PhantomFlank.Sneak.BEHIND; p.x = 100; assert PhantomFlank.sneak(p, m, 61000) == PhantomFlank.Sneak.WALKS;
		assert PhantomFlank.sneak(p, m, 67000) == PhantomFlank.Sneak.WALKS; assert PhantomFlank.sneak(p, m, 68700) == PhantomFlank.Sneak.GIVES_UP; m.born = 70000; assert PhantomFlank.sneak(p, m, 70000) == PhantomFlank.Sneak.WALKS : "номер тот же, а моб уже другой";
		// До точки не дойти, а до моба далеко: бежит к нему как обычно, а не рывками «заход — отказ».
		m.born = 80000; p.x = 900; PhantomCompat.way = false; p.moving = false; assert PhantomFlank.sneak(p, m, 80000) == PhantomFlank.Sneak.GIVES_UP; p.moving = true; for (int i = 1; i < 5; i++) { p.x -= 60; assert PhantomFlank.sneak(p, m, 80000 + (i * 500)) == PhantomFlank.Sneak.GIVES_UP : i; } PhantomCompat.way = true; assert PhantomFlank.sneak(p, m, 83000) == PhantomFlank.Sneak.WALKS : "проход открылся"; m.born = 70000; p.x = 100; PhantomFlank.sneak(p, m, 68700); m.born = 70000;
		PhantomCompat.way = false; p.moving = false; assert PhantomFlank.sneak(p, m, 70500) == PhantomFlank.Sneak.GIVES_UP; PhantomCompat.way = true; assert PhantomFlank.sneak(p, m, 71000) == PhantomFlank.Sneak.GIVES_UP : "не пройти — больше не пробует";
	}
}
"""


GEAR = r"""
class Check
{
	static PhantomClassCardModel.Card card(String terms) throws Exception
	{
		final File f = File.createTempFile("gear", ".xml");
		java.nio.file.Files.writeString(f.toPath(), "<list><card classes='5' " + terms + "/></list>");
		return PhantomClassCardModel.read(f, problem -> { throw new AssertionError(problem); }).cards().get(0);
	}

	public static void main(String[] args) throws Exception
	{
		final Player p = new Player();
		final ItemTemplate sword = new ItemTemplate(78, WeaponType.SWORD, BodyPart.LR_HAND, Grade.B);
		final ItemTemplate club = new ItemTemplate(7900, WeaponType.BLUNT, BodyPart.LR_HAND, Grade.B);
		final ItemTemplate low = new ItemTemplate(71, WeaponType.SWORD, BodyPart.LR_HAND, Grade.C);
		final ItemTemplate twins = new ItemTemplate(2566, WeaponType.DUAL, BodyPart.LR_HAND, Grade.B);
		final ItemTemplate main = new ItemTemplate(142, WeaponType.SWORD, BodyPart.R_HAND, Grade.B);
		final ItemTemplate guard = new ItemTemplate(110, null, BodyPart.L_HAND, Grade.B);
		p.card = card("swap='78:7900,71:7900'");
		final PhantomTemplate.Gear kit = new PhantomTemplate.Gear(78);
		assert (PhantomCardGear.gear(p, kit).rhand == 7900) && (kit.rhand == 78);
		assert PhantomCardGear.gear(p, new PhantomTemplate.Gear(71)).rhand == 71 : "не повысить грейд";
		p.guest = true;
		assert PhantomCardGear.gear(p, kit) == kit;
		p.guest = false;
		p.card = card("stance='810' second='71,2566,78' buySecond='25'");
		final List<String> done = new ArrayList<>();
		final Inventory bag = p.bag;
		final Item hand = bag.right = bag.addItem(ItemProcessType.BUY, 142, 1, p, null);
		p.money = 400;
		PhantomCardGear.buy(p, done);
		assert (p.money == 400) && !PhantomCardGear.prepare(p, p.card) : "без щита";
		final Item shield = bag.left = bag.addItem(ItemProcessType.BUY, 110, 1, p, null);
		p.party = true;
		PhantomCardGear.buy(p, done);
		assert (p.money == 400) && done.isEmpty() : "в пати";
		p.party = false;
		p.money = 399;
		PhantomCardGear.buy(p, done);
		assert (p.money == 399) && done.isEmpty() : "полной цены в четверти нет";
		p.money = 1300;
		bag.fail = true;
		PhantomCardGear.buy(p, done);
		assert (p.money == 1300) && done.isEmpty() : "не выдано — плату вернул";
		bag.fail = false;
		PhantomCardGear.buy(p, done);
		PhantomCardGear.buy(p, done);
		assert (p.money == 1200) && (done.size() == 1) && (bag.all.size() == 3) && (bag.right == hand) && (bag.left == shield);
		final Item second = bag.all.get(2);
		assert (second.getId() == 78) && PhantomCardGear.keeps(p, second);
		/* перед стойкой */
		assert !PhantomCardGear.armed(p, p.card); assert PhantomCardGear.prepare(p, p.card) && (bag.right == second) && (bag.left == null) && PhantomCardGear.armed(p, p.card);
		assert (p.notices == 1) && (p.penalties == 1) : "не видно двуручника";
		assert PhantomCardGear.keeps(p, hand) && PhantomCardGear.keeps(p, shield);
		// Ушёл на арену прямо из стойки: там своё не надеть, а номера понадобятся после неё.
		p.event = true; PhantomCardGear.restore(p); assert (bag.right == second) && PhantomCardGear.armed(p, p.card) && PhantomCardGear.keeps(p, hand);
		bag.right = null; PhantomCardGear.restore(p); assert (bag.right == null) && !p.vars.isEmpty() : "на арене надел запертое своё"; bag.right = second; p.event = false; assert PhantomCardGear.armed(p, p.card) : "X10Keep вернул двуручник и стойку, а он её не признал";
		PhantomCardGear.restore(p);
		PhantomCardGear.restore(p);
		assert (p.notices == 2) && (p.penalties == 2) : "не видно щита либо лишняя рассылка";
		assert (bag.right == hand) && (bag.left == shield) && (bag.all.size() == 3) && p.vars.isEmpty() && !PhantomCardGear.armed(p, p.card);
		p.card = card("stance='811' dual='1' second='2566' buySecond='0'");
		assert !PhantomCardGear.prepare(p, p.card) : "двуручник вместо дуалов";
		PhantomCardGear.buy(p, done);
		assert p.money == 1200;
		final Item pair = bag.addItem(ItemProcessType.BUY, 2566, 1, p, null);
		// Герой вошёл в стойку сам, до ИИ, со своими дуалами: запомненного номера нет, а бить есть чем.
		bag.right = pair; bag.left = null; p.guest = true; assert PhantomCardGear.armed(p, p.card) : "выгнал из стойки хозяина"; p.guest = false; bag.right = hand; bag.left = shield;
		assert PhantomCardGear.prepare(p, p.card) && (bag.right == pair);
		PhantomCardGear.restore(p);
		assert (bag.right == hand) && (bag.left == shield) && (bag.all.size() == 4);
	}
}
enum BodyPart { R_HAND, LR_HAND, L_HAND }
enum Grade { C, B; int getLevel() { return ordinal(); } }
enum WeaponType { SWORD, BLUNT, DUAL }
enum ItemProcessType { BUY }
enum PrivateStoreType { NONE, SELL }
enum ArmorType { SHIELD, SIGIL }
record ItemTemplate(int id, WeaponType type, BodyPart getBodyPart, Grade getCrystalType)
{
	ItemTemplate { ItemData.all.put(id, this); }
	int getId() { return id; } String getName() { return "item" + id; } int getWeight() { return 10; }
	boolean isMagicWeapon() { return false; } boolean isHeroItem() { return false; } boolean isPvpItem() { return false; }
	int getTime() { return 0; } Object getItemType() { return type != null ? type : ArmorType.SHIELD; }
	boolean isWeapon() { return type != null; } boolean isArmor() { return !isWeapon(); }
}
record Item(Inventory bag, int getObjectId, ItemTemplate getTemplate)
{
	boolean isEquipped() { return (this == bag.left) || (this == bag.right); } boolean isWeapon() { return getTemplate.isWeapon(); }
	boolean isEquipable() { return true; } int getId() { return getTemplate.id(); }
}
class Inventory
{
	static final int PAPERDOLL_RHAND = 1, PAPERDOLL_LHAND = 2;
	Item left, right; boolean fail; Variables vars; Map<String,Integer> before;
	final List<Item> all = new ArrayList<>();
	List<Item> getItems() { return all; } Item getPaperdollItem(int slot) { return slot == PAPERDOLL_RHAND ? right : left; }
	boolean validateWeight(int n) { return true; } boolean validateCapacity(int n) { return true; }
	Item addItem(ItemProcessType t, int id, int count, Player p, Object o) { if (fail) return null; final Item item = new Item(this, all.size()+1, ItemData.all.get(id)); all.add(item); return item; }
	Item getItemByObjectId(int id) { return all.stream().filter(i -> i.getObjectId() == id).findFirst().orElse(null); }
	void equipItem(Item item) { before = vars.saved; if (!item.isWeapon()) left = item; else { right = item; if (item.getTemplate().getBodyPart() == BodyPart.LR_HAND) left = null; } }
}
class Variables extends HashMap<String, Integer>
{
	boolean failed, written;
	Map<String,Integer> saved = Map.of();
	int getInt(String k, int def) { return getOrDefault(k, def); }
	void set(String k, int v) { put(k,v); }
	boolean saveNow() { if (!failed) saved = Map.copyOf(this); return !failed && !written; }
	boolean hasChanges() { return !saved.equals(this); }
}
class Player
{
	Player() { bag.vars = vars; } String getName() { return "P"; }
	int expertise = 1; Item loan; boolean event, cursed, store, casting; int form; boolean isCastingNow() { return casting; }
	boolean isOnEvent() { return event; } boolean isCursedWeaponEquipped() { return cursed; }
	boolean isInDuel() { return false; } boolean isInOlympiadMode() { return false; }
	Object getActiveWeaponItem() { return bag.right; } Player getPlayerClass() { return this; } int getId() { return 5; }
	int penalties, notices; void broadcastUserInfo() { notices++; }
	PhantomClassCardModel.Card card; long money; boolean guest, party; final Inventory bag = new Inventory(); final Variables vars = new Variables();
	Inventory getInventory() { return bag; } Variables getVariables() { return vars; } boolean isInParty() { return party; }
	Object getKnownSkill(int id) { return this; } PrivateStoreType getPrivateStoreType() { return store ? PrivateStoreType.SELL : PrivateStoreType.NONE; }
}
class ItemData { static final Map<Integer,ItemTemplate> all = new HashMap<>(); static ItemData getInstance() { return new ItemData(); } ItemTemplate getTemplate(int id) { return all.get(id); } }
class PhantomTemplate { static class Gear { int rhand; Gear(int id) { rhand=id; } Gear withWeapon(int id) { return new Gear(id); } } }
class PhantomClassCards { static PhantomClassCardModel.Card card(Player p) { return p.card; } /* такт */ }
class PhantomGuests { static boolean is(Player p) { return p.guest; } static boolean mayWear(Player p, Item i) { return true; } }
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String name) { return new PhantomTemplate(); } }
class PhantomClanStock { static boolean isLoan(Player p, Item i) { return p.loan == i; } }
class PhantomFishing { static boolean isRod(Item i) { return false; } }
class PhantomHunterOutfit
{
	static boolean npcOnly(ItemTemplate t) { return false; } static long spareAdena(Player p) { return p.money; } static void syncShots(Player p) {}
	static boolean ownKind(int id, ItemTemplate t) { return false; } static final String OWN_WEAPON = "L2HubOwnWeapon"; static List<PhantomTemplate.Gear> allowedGrades(Player p, PhantomTemplate t) { return List.of(); }
	/* перевооружение */
}
class PhantomCompat
{
	static void refreshExpertisePenalty(Player p) { p.penalties++; }
	static int expertiseLevel(Player p) { return p.expertise; } static int formId(Player p) { return p.form; }
	static boolean reduceAdena(Player p, ItemProcessType t, long n, Player a, boolean b) { if (n > p.money) return false; p.money -= n; return true; }
	static void addAdena(Player p, ItemProcessType t, long n, Player a, boolean b) { p.money += n; }
}
class HunterShopPrices { static long buyPrice(ItemTemplate t) { return 100; } }
"""


if __name__ == "__main__":
    unittest.main()
