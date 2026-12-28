# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Настоящий PhantomPets и выбор слуги на маленьком мире без игры."""
import json
import os
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch as mock_patch

from l2hub import modes

from tests.test_class_combat import run
from tests.test_fight_tactics import JAVA, method

ROOT = Path(__file__).resolve().parents[2]


def source(name):
    java = (JAVA / f"{name}.java").read_text(encoding="utf8")
    return "\n".join(line for line in java.splitlines() if not line.startswith(("package ", "import "))).replace("public final class PhantomPets", "final class PhantomPets")


def world(check):
    return IMPORTS + check + WORLD + method("PhantomSummoner", "static Skill summonSkill(") + "\n" + method("PhantomSummoner", "static boolean hasServitor(") + "\n}\n" + source("PhantomPets") + source("PhantomPetNeed")


class BabyPetsTest(unittest.TestCase):
    def test_switch(self):
        conf = ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini"
        self.assertIn("\nHunterBabyPets = False\n", conf.read_text(encoding="utf8"))
        config = (JAVA.parents[1] / "config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        self.assertIn('config.getBoolean("HunterBabyPets", false)', config)
        settings = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [row for row in settings["switches"] if row.get("key") == "HunterBabyPets"]
        self.assertEqual((switch["bulk"], switch["chronicles"]), (False, ["ct26_highfive"]))
        self.assertIn(switch["id"], next(sub["ids"] for page in settings["pages"] if page["id"] == "hunters" for sub in page["subs"] if "classcards" in sub.get("ids", [])))
        for cid in ("ct26_highfive", "epilogue", "interlude", "ess_crow", "classic_tales"):
            path = ROOT / "phantoms" / cid / JAVA.relative_to(ROOT / "phantoms/core") / "PhantomCompat.java"
            self.assertIn(f"static final boolean BABY_PETS = {str(cid == 'ct26_highfive').lower()};", path.read_text(encoding="utf8"))
        with mock_patch.object(modes.catalog, "server_dir", return_value=ROOT / "phantoms/core/dist"):
            for cid in ("ct26_highfive", "epilogue", "interlude", "ess_crow", "classic_tales"):
                rows = {r["id"]: r for r in modes.switches({"id": cid, "type": "mobius"})}
                self.assertEqual(rows.get(switch["id"], {}).get("available", False), cid == "ct26_highfive")
                if cid == "ct26_highfive":
                    self.assertFalse(rows[switch["id"]]["value"])
        patch, = (ROOT / "patches/ct26_highfive").glob("*-baby-pets-support.patch")
        self.assertIn("!org.l2jmobius.gameserver.managers.phantom.PhantomPets.supportOnly(player, summon)", patch.read_text(encoding="utf8"))
        manager = (JAVA / "PhantomHunterManager.java").read_text(encoding="utf8")
        self.assertIn("PhantomPets.tick(player, PhantomCompat.isInTown(player), now, true);", manager)
        town = manager[manager.index("private void town(Hunter hunter"):]
        self.assertLess(town.index("PhantomPetVisit.tick("), town.index("PhantomTownStop.enabled()"))
        self.assertIn("pack != PhantomPackTown.Stage.BACK", town.split("PhantomPetVisit.tick(", 1)[0].split("if (")[-1])
        self.assertIn("PhantomPackTown.stage(player) == PhantomPackTown.Stage.TOWN", manager)

    def test_quest_for_a_pet(self):
        """HunterPetQuests: переключатель — сразу за соседним про петов, волка идущему за птичкой не покупают, а путь призывателя отсекается по датапаку."""
        settings = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ids = next(sub["ids"] for page in settings["pages"] if page["id"] == "hunters" for sub in page["subs"] if "babypets" in sub.get("ids", []))
        self.assertEqual(ids[ids.index("babypets") + 1], "petquests")
        run(hunters(r"""
        PhantomHuntersConfig.HUNTER_PETS = PhantomHuntersConfig.HUNTER_BABY_PETS = true; PhantomHuntersConfig.HUNTER_PETS_SHARE = 100;
        for (boolean goes : new boolean[]{true, false}) for (int lvl : new int[]{25, 36}) {
            PhantomRealQuests.awaits = goes;
            Player p = owner(1, false, 0); p.level = lvl; tick(p, true);
            assert (p.paid == 0) == goes && (p.pet == null) == goes : goes + " " + lvl;
        }
        PhantomRealQuests.awaits = true;
        Player dog = owner(1, false, 2375); dog.level = 25; tick(dog, true); assert dog.pet != null : "свой волк ходит с ним и дальше";
        for (int id : new int[]{6648, 6650, 10311, 10313}) assert PhantomPets.owned(owner(1, false, id)) : id;
        assert !PhantomPets.owned(owner(1, false, 2375)) && !PhantomPets.owned(owner(1, false, 7585));
        assert !PhantomPets.servitorAhead(null) && PhantomPets.servitorAhead(new PhantomTemplate(10, 11, 14)) && !PhantomPets.servitorAhead(new PhantomTemplate(10, 11, 12)) && PhantomPets.servitorAhead(new PhantomTemplate(53, 56, 57)) && !PhantomPets.servitorAhead(new PhantomTemplate(53, 54, 55));
        // Дудочка появилась между тактами: не ждать десять секунд, корм и вызов сразу.
        Player fresh = owner(16, true, 0); tick(fresh, true); fresh.bag.add(6650, 1); PhantomPets.tick(fresh, true, now += 1000); final boolean waited = fresh.pet == null;
        PhantomPets.improved(fresh); PhantomPets.tick(fresh, true, now += 1000); assert fresh.pet != null && fresh.bag.count(7582) == 10;
"""))
        if servers := os.environ.get("L2HUB_TEST_SERVERS"):
            trees = Path(servers) / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data/stats/players/skillTrees"
            summons = set(map(int, re.findall(r"^\t\t(\d+),? // Summon", (JAVA / "PhantomSummoner.java").read_text(encoding="utf8"), re.M))) | {25}
            # С первой профессией магов слуга появляется уже на 20-м, но птичка у них в приоритете (prefersBird).
            first, learns = {11, 26, 39}, set()
            for tree in (t for f in trees.rglob("*.xml") for t in ET.parse(f).getroot().iter("skillTree") if t.get("type") == "classSkillTree"):
                if any((int(skill.get("skillId")) in summons) and (skill.get("skillLevel") == "1") for skill in tree.iter("skill")):
                    learns.add(int(tree.get("classId")))
            code = (JAVA / "PhantomPets.java").read_text(encoding="utf8")
            self.assertGreater(len(learns), 9)
            ahead = set(map(int, re.search(r"Stream\.of\(([\d, ]+)\)\.anyMatch\(template::plays\)", code)[1].split(",")))
            self.assertEqual(learns - first - {96, 104, 111}, ahead, "третьи профессии призывателей идут после вторых")

    def test_visit(self):
        run(town(MANAGER))

    def test_hunters(self):
        run(world(HUNTERS))

    def test_level_after_exchange(self):
        before = MANAGER[:MANAGER.index("    public static void main")]
        after = MANAGER[MANAGER.index("class PhantomPackTown"):]
        run(town(before + r"""
    public static void main(String[] args) {
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        PhantomConsta.on = PhantomSupport.free = true;
        for (int job : new int[]{12, 94, 16, 97, 52}) for (int age : new int[]{80, 55, 65, 85}) {
            for (int lvl : new int[]{71, 80, 70, 65}) {
                Player p = owner(true); p.id = job; p.level = lvl; p.pet.level = age;
                boolean group = job != 12 && job != 94;
                sample(p, group, true, !group);
                World.n = new Npc(); World.n.near = true;
                boolean acted = PhantomPetVisit.tick(p, 1, 30);
                assert acted == (lvl <= 70) : "после обмена птица 55, хозяин " + lvl + ", малыш " + age;
                assert World.n.called == (acted ? 1 : 0) && p.bag.count(6650) == (acted ? 0 : 1);
            }
        }
        PhantomSupport.free = false;
        Player p = owner(false); p.level = 80; p.pet.level = 80;
        sample(p, false, true, true);
        World.n = new Npc(); World.n.near = true;
        assert PhantomPetVisit.tick(p, 1, 30) && p.bag.count(10311) == 1 : "на бычка штраф Recharge не переносим";
    }
}
""" + after))

    def test_buffalo_needs_a_reason_to_rest(self):
        before = MANAGER[:MANAGER.index("    public static void main")]
        after = MANAGER[MANAGER.index("class PhantomPackTown"):]
        run(town(before + r"""
    public static void main(String[] args) {
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        PhantomSupport.free = false;
        for (int hp : new int[]{100, 55}) for (int rests : new int[]{0, 1, 2, 3}) {
            Player p = owner(false); p.level = 75; p.pet.level = 75;
            World.n = new Npc(); World.n.near = true;
            for(int i=0;i<30;i++) {
                p.sitting = i < rests; p.combat = !p.sitting; p.hp = p.sitting ? hp : 100;
                PhantomPetNeed.observe(p, 6648, -300000+i*10000);
            }
            p.sitting = p.combat = false;
            boolean need = hp == 55 && rests >= 2;
            assert PhantomPetVisit.tick(p, 1, 30) == need : "здоровье " + hp + ", наблюдений сидя " + rests;
            assert p.bag.count(6648) == (need ? 0 : 1) && World.n.called == (need ? 1 : 0);
        }
    }
}
""" + after))

    def test_saved_pet_before_servitor(self):
        tick = method("PhantomSummoner", "static boolean tick(")
        # Участок непосредственно перед применением умения. Слуга выбран, ресурс и слот проверены.
        before = tick[tick.rindex("\n\t\tSTANDING_UP.remove("):tick.index("\n\t\tfinal boolean queued =")]
        run(hunters(r"""
        for (int id : new int[]{6650, 10313, 6648, 10311}) {
            Player p = owner(12, true, id); p.skill = 1111;
            CharSummonTable.pets.put(p.oid, id);
            assert PhantomSummoner.summonSkill(p) != null;
            assert start(p) : "восстановление пета блокирует слугу " + id;
            assert p.bag.count(id) == 1;
        }
        Player human = owner(12, true, 6650); human.hunter = false;
        CharSummonTable.pets.put(human.oid, 6650);
        assert !start(human); human.pilot = true; assert !start(human) : "герой под ИИ сохраняет отметку";
        Player dog = owner(12, true, 2375); CharSummonTable.pets.put(dog.oid, 2375);
        assert start(dog) && dog.bag.count(2375) == 1 : "отметка о волке навсегда запрещает слугу";
        Player hatchling = owner(13, true, 3500); hatchling.skill = 1129; CharSummonTable.pets.put(hatchling.oid, 3500);
        assert start(hatchling) : "отметка о хетчлинге навсегда запрещает слугу";
        Player present = owner(12, true, 6650); present.pet = new Pet(present.bag.getItemByItemId(6650));
        CharSummonTable.pets.put(present.oid, 6650); assert !start(present) : "питомец ещё в мире";
    }
    static boolean start(Player player) {
        Map<Integer,Long> STANDING_UP = new HashMap<>(), NEXT_TRY = new HashMap<>(); long RETRY = 30000;
""" + before + r"""
        return !CharSummonTable.getInstance().getPets().containsKey(player.getObjectId());
"""))

    def test_servitor_comes_later(self):
        """Некроманта карточка до 44-го ведёт без слуги, чтобы беречь опыт. Питомец на эти четыре уровня съел бы его и потом мешал призыву."""
        run(hunters(r"""
        PhantomHuntersConfig.HUNTER_PETS = true; PhantomHuntersConfig.HUNTER_PETS_SHARE = 100;
        Player p = owner(13, true, 0); p.skill = 1111; PhantomClassCards.later.add(p);
        assert PhantomSummoner.summonSkill(p) == null && PhantomSummoner.hasServitor(p) && !PhantomPets.wantsPet(p) : "покупает хетчлинга на четыре уровня";
        Player warrior = owner(2, true, 0); warrior.skill = 0; assert !PhantomSummoner.hasServitor(warrior) && PhantomPets.wantsPet(warrior) : "воину питомец положен";
"""))

    def test_restock_after_hunger(self):
        run(hunters(r"""
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        for (int id : new int[]{6650, 10313}) {
            int food = id == 6650 ? 7582 : 10425;
            Player p = owner(12, true, id); p.skill = 1111;
            tick(p, false); p.pet.fed = 10; tick(p, false);
            assert p.pet == null && PhantomSummoner.summonSkill(p) != null : "есть дудочка, но корм кончился";
            p.servitor = new Summon(); p.money = 0;
            tick(p, true); assert p.paid == 0 && PhantomSummoner.summonSkill(p) != null;
            p.money = 100000; tick(p, true);
            assert p.bag.count(food) == 10 && p.servitor != null && p.pet == null;
            assert PhantomSummoner.summonSkill(p) == null : "с запасом корма птица снова в приоритете";
            p.servitor = null; tick(p, false); assert p.pet.control.id == id;
        }
        Player field = owner(12, true, 6650); field.skill = 1111;
        tick(field, false); field.pet.fed = 5; tick(field, false);
        field.bag.add(7582, 1); tick(field, false);
        assert field.pet != null && field.paid == 0 && PhantomSummoner.summonSkill(field) == null;
"""))

    def test_turn_off_in_town_and_party(self):
        run(hunters(r"""
        for (boolean party : new boolean[]{true, false}) for (int id : new int[]{6650, 10313, 6648, 10311}) {
            PhantomHuntersConfig.HUNTER_BABY_PETS = true;
            Player p = owner(12, id == 6650 || id == 10313, id);
            tick(p, false); assert p.pet != null;
            PhantomHuntersConfig.HUNTER_BABY_PETS = false;
            PhantomPets.tick(p, false, now += 11000, party);
            assert p.pet == null && p.bag.count(id) == 1 : "выключены оба ключа, пета пора отозвать";
        }
        Player dog = owner(1,false,2375); dog.pet = new Pet(dog.bag.getItemByItemId(2375));
        tick(dog, true); assert dog.pet != null : "волков не трогать";
"""))
        manager = (JAVA / "PhantomHunterManager.java").read_text(encoding="utf8")
        self.assertNotIn("PhantomPets.babies()", manager.split("PhantomPets.tick(player, PhantomCompat.isInTown(player)", 1)[0].split("if (")[-1])

    def test_missing_control(self):
        run(hunters(r"""
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        for (int id : new int[]{10313, 10311}) {
            Player p = owner(12, id == 10313, id); tick(p, false);
            p.bag.items.remove(id); p.pet.control = null;
            tick(p, false);
            assert p.pet == null && p.paid == 0 : "без предмета у хозяина всё ещё активный питомец";
        }
"""))

    def test_adults_stay_in_full_life(self):
        run(hunters(r"""
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        for (int id : new int[]{10313, 10311}) {
            Player p = owner(12, id == 10313, id); tick(p, false);
            assert !PhantomPets.canRecall(p) : "нельзя получать темп взрослого питомца без затрат";
            assert !PhantomPets.recallForFar(p) && p.pet != null;
        }
"""))

    def test_whistles_do_not_drop(self):
        edits, = (ROOT / "patches/ct26_highfive").glob("*-baby-pets-drop.patch")
        lines = edits.read_text(encoding="utf8").splitlines()
        code = settings = "\n".join(line[1:] for line in lines if line.startswith("+"))
        if servers := os.environ.get("L2HUB_TEST_SERVERS"):
            # Дерево могли ещё не пересобрать: патч либо уже наложен, либо его прежние строки на месте.
            src = Path(servers) / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive"
            for file, part in (("java/org/l2jmobius/gameserver/entity/actor/Player.java", "_summon.getControlObjectId()"), ("dist/game/config/PVP.ini", "ListOfPetItems ")):
                was, now = ([line[1:].strip() for line in lines if line.startswith(sign) and part in line] for sign in "-+")
                tree = [line.strip() for line in (src / file).read_text(encoding="utf8").splitlines()]
                self.assertEqual((len(was), len(now)), (1, 1))
                self.assertTrue(was[0] in tree or now[0] in tree, file)
        code = "\n".join(s.strip() for s in code.splitlines() if "_summon.getControlObjectId() == itemDrop." in s)
        with self.subTest("вызванный"):
            self.assertIn("_summon.getControlObjectId() == itemDrop.getObjectId()", code)
            self.assertNotIn("_summon.getControlObjectId() == itemDrop.getId()", code)
        with self.subTest("отозванный"):
            items, = [line.split("=", 1)[1] for line in settings.splitlines() if line.startswith("ListOfPetItems ")]
            self.assertTrue({2375, 6648, 6650, 10311, 10313}.issubset(map(int, items.split(","))))


def hunters(body):
    return world(HUNTERS[:HUNTERS.index("    public static void main")] + "    public static void main(String[] args) {\n" + body + "\n    }\n}\n")


def town(check):
    stop = "class PhantomTownStop {\n" + method("PhantomTownStop", "static boolean safe(Player player)")
    stop += method("PhantomTownStop", "static boolean safe(Player player,")
    return world(check) + source("PhantomPetVisit") + stop + "\n}"


IMPORTS = """
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import java.util.stream.Stream;
"""

HUNTERS = r"""
class Check {
    static long now = 100000;
    static void tick(Player p, boolean town) { PhantomPets.tick(p, town, now += 11000); }
    static Player owner(int profession, boolean mage, int flute) {
        Player p = new Player(); p.mage = mage; p.id = profession; if (flute != 0) p.bag.add(flute, 1); return p;
    }
    public static void main(String[] args) {
        Logger.getLogger("PhantomPets").setLevel(java.util.logging.Level.OFF);
        Player priest = owner(16, true, 6650);
        tick(priest, true);
        assert priest.pet == null && priest.paid == 0 : "по умолчанию выключено";
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        tick(priest, true);
        assert priest.pet != null && priest.pet.control.id == 6650 : "лекарю с дудочкой нужна птичка и при доле волков 0";
        assert PhantomPets.supportOnly(priest, priest.pet) && !PhantomPets.supportOnly(priest, new Summon());
        Player humanOwner = owner(16, true, 6650); humanOwner.hunter = false;
        Pet theirPet = new Pet(humanOwner.bag.items.get(6650)); humanOwner.pet = theirPet;
        assert !PhantomPets.supportOnly(humanOwner, theirPet) && !PhantomPets.canRecall(humanOwner);
        humanOwner.pilot = true; assert PhantomPets.supportOnly(humanOwner, theirPet) && !PhantomPets.canRecall(humanOwner);
        assert !PhantomPets.supportOnly(priest, new Pet(new Item(2375, 1)));
        assert !PhantomPets.supportOnly(priest, new Pet(new Item(4422, 1)));
        assert PhantomPets.canRecall(priest);
        Player farPawn = owner(5, false, 6648); tick(farPawn, false);
        assert PhantomPets.recallForFar(farPawn) && farPawn.pet == null;
        farPawn.far = true; tick(farPawn, false); assert farPawn.pet == null;
        farPawn.far = false; tick(farPawn, false); assert farPawn.pet.control.id == 6648;
        assert priest.paid == 1000 && priest.bag.count(7582) == 10 : "цена десяти порций, без оплаты дудочки";
        priest.pet.fed = 40;
        tick(priest, false);
        assert priest.bag.count(7582) == 9 && priest.pet.bag.count(7582) == 1 && priest.pet.fed == 40 : "одна порция в сумке питомца, остальное делает FeedTask";
        tick(priest, false);
        assert priest.pet.bag.count(7582) == 1 : "не дублировать выданную порцию";
        priest.pet.bag.items.clear(); priest.sitting = true; tick(priest, false);
        assert priest.pet.bag.count(7582) == 1 && priest.sitting : "питомец ест, пока лекарь отдыхает";
        priest.sitting = false;
        Pet dead = priest.pet; dead.dead = true; tick(priest, false);
        assert !dead.dead && priest.pet == null && priest.bag.count(6650) == 1 : "поднять и отозвать";
        tick(priest, false); assert priest.pet != null : "повторный вызов";
        Player tank = owner(5, false, 6648); tank.bag.add(6650, 1); tick(tank, false);
        assert tank.pet.control.id == 6648 && tank.paid == 0 : "воину бычка без похода в магазин";
        for (int id : new int[]{16,17,30,43,51,52,97,98,105,112,115,116}) {
            Player support = owner(id, true, 6650); support.bag.add(6648, 1);
            tick(support, false); assert support.pet != null && support.pet.control.id == 6650 : id;
        }
        for (int id : new int[]{11,12,94,26,27,103,39,40,110}) {
            Player wiz = owner(id, true, 6650); wiz.skill = 1111;
            assert PhantomSummoner.summonSkill(wiz) == null : "у мага остался слабый призыв первой профессии";
            tick(wiz, false); assert wiz.pet != null && wiz.pet.control.id == 6650 : id;
        }
        for (int id : new int[]{14,28,41,96,104,111}) {
            Player warlock = owner(id, true, 6650); tick(warlock, true);
            assert warlock.pet == null && warlock.paid == 0 : "даже если навык ещё не выучен";
            warlock.skill = 1111; assert PhantomSummoner.summonSkill(warlock) != null;
        }
        for (int id : new int[]{13,95,6,91,57,118}) {
            boolean mage = id == 13 || id == 95;
            Player other = owner(id, mage, mage ? 6650 : 6648); other.skill = mage ? 1334 : 283;
            tick(other, true); assert other.pet == null && other.paid == 0 : id;
        }
        Player live = owner(12, true, 6650); live.servitor = new Summon(); tick(live, true);
        assert live.pet == null && live.servitor != null && live.paid == 0 : "не вытеснять живого слугу";
        Player human = owner(12, true, 6650); human.hunter = false; human.skill = 1111;
        assert PhantomSummoner.summonSkill(human) != null : "человек и напарник сохраняют выбор";
        for (int id : new int[]{0,7583,7585,6648,6649,10311,10312}) {
            Player missing = owner(12, true, id); missing.skill = 1111; tick(missing, true);
            assert missing.pet == null && missing.paid == 0 && PhantomSummoner.summonSkill(missing) != null : "ни квест, ни подмена вещи " + id;
        }
        for (int id : new int[]{6648,6650,10311,10313,7582,10425,7583,7585}) assert PhantomPets.isPetItem(id) : id;
        assert !PhantomPets.isPetItem(6649) && !PhantomPets.isPetItem(10312);
        for (boolean mage : new boolean[]{true, false}) {
            Player p = owner(mage ? 105 : 90, mage, mage ? 6650 : 6648); int id = mage ? 10313 : 10311;
            p.bag.add(id, 1); tick(p, true);
            assert p.pet.control.id == id && p.paid == 10000 && p.bag.count(10425) == 10 && p.bag.count(7582) == 0 : "взрослый в приоритете и корм другой";
            p.pet.fed = 12; tick(p, false); assert p.pet.bag.count(10425) == 1;
            p.far = true; p.pet = null; tick(p, false); assert p.pet == null : "вдали не призываем";
        }
        Player poor = owner(16, true, 6650); poor.money = 99; tick(poor, true);
        assert poor.pet != null && poor.paid == 0 && poor.bag.count(7582) == 0;
        poor.pet.fed = 15; tick(poor, false); tick(poor, false);
        assert poor.pet == null : "с голоду не бросить и не вызывать голодного по кругу";
        poor.money = 10000; tick(poor, true); assert poor.pet != null && poor.paid == 1000;
        Player party = owner(30, true, 6650);
        PhantomPets.tick(party, true, now += 11000, true);
        PhantomPets.tick(party, false, now += 11000, true);
        assert party.pet.bag.count(7582) == 1 : "корм в группе";
        party.shop = true; tick(party, true); assert party.pet == null : "не голодать во время лавки";
        Player busy = owner(16, true, 6650); busy.combat = true; tick(busy, false); assert busy.pet == null;
        busy.combat = false; busy.casting = true; tick(busy, false); assert busy.pet == null;
        PhantomHuntersConfig.HUNTER_PETS = true; PhantomHuntersConfig.HUNTER_PETS_SHARE = 100;
        for (int id : new int[]{14,28,41,96,104,111}) {
            Player professional = owner(id, true, 6650); professional.bag.add(2375, 1); professional.level = 28;
            tick(professional, true);
            assert professional.pet == null && professional.paid == 0 : "слот не отдаём и волку " + id;
        }
        Player dog = owner(1, false, 2375); dog.level = 21;
        PhantomPets.tick(dog, true, now += 11000, true);
        assert dog.pet == null && dog.paid == 0 : "пати не включает волков";
        tick(dog, true);
        assert dog.pet.control.id == 2375;
        dog.bag.add(6648, 1); tick(dog, true); assert dog.pet == null : "не кормить волка неподходящей едой";
        tick(dog, true); assert dog.pet.control.id == 6648;
        PhantomHuntersConfig.HUNTER_BABY_PETS = false;
        tick(dog, false); assert dog.pet == null : "не кормить бычка волчьей едой";
        tick(dog, true); assert dog.pet.control.id == 2375 : "старый выбор";
    }
}
"""

MANAGER = r"""
class Check {
    static void sample(Player p, boolean party, boolean fight, boolean rest) {
        p.mp = 30; p.party = party;
        for(int i=0; i<15; i++) {
            p.combat = fight && i<8; p.sitting = rest && i>=8;
            p.hp = !p.mage && p.sitting ? 60 : 100;
            PhantomPetNeed.observe(p, p.pet.control.id, -150000 + i*10000);
        }
        p.sitting = p.combat = p.party = false;
    }
    static Player owner(boolean mage) {
        Player p = new Player(); p.mage = mage; p.id = mage ? 16 : 5;
        int flute = mage ? 6650 : 6648;
        p.bag.add(flute, 1); p.pet = new Pet(p.bag.getItemByItemId(flute)); p.pet.owner = p;
        p.pet.bag.add(7582, 1);
        return p;
    }
    public static void main(String[] args) {
        PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        Player quiet = owner(true); World.n = new Npc(); World.n.near = true;
        assert !PhantomPetVisit.tick(quiet,1,10) && World.n.called == 0 : "уровня 55 для выгодного улучшения мало";
        PhantomConsta.on=true;
        sample(quiet, true, false, true);
        assert !PhantomPetNeed.worth(quiet,6650,5) : "лекарь в пати без флага атаки";
        Player wiz=owner(true); wiz.id=12; wiz.level=65; PhantomSupport.free=true;
        sample(wiz,false,true,false);assert !PhantomPetNeed.worth(wiz,6650,5) : "не отдыхает";
        sample(wiz,false,true,true); sample(wiz,false,true,true);
        assert PhantomPetNeed.worth(wiz,6650,5);
        wiz.level=80; assert !PhantomPetNeed.worth(wiz,6650,5) : "после обмена птица будет 55-го уровня";
        wiz.level=65;
        assert !PhantomPetNeed.worth(wiz,6650,700000) : "наблюдение протухло";
        PhantomSupport.free=false;assert !PhantomPetNeed.worth(wiz,6650,5) : "самой надо тратить ману на бафы";
        wiz.buffed=true;assert PhantomPetNeed.worth(wiz,6650,5);
        Player war=owner(false);war.buffed=true;sample(war,false,true,true);
        assert !PhantomPetNeed.worth(war,6648,5) : "бафер в пати уже помогает";
        war.buffed=false;sample(war,false,true,true);sample(war,false,true,true);
        assert PhantomPetNeed.worth(war,6648,5);war.bow=true;
        assert !PhantomPetNeed.worth(war,6648,5) : "для лучника пока данных нет";
        war.bow=false;PhantomSupport.free=true;assert !PhantomPetNeed.worth(war,6648,5) : "город дублирует";
        PhantomSupport.free=false;
        for (boolean mage : new boolean[]{true, false}) {
            Player p = owner(mage); Npc n = World.n = new Npc(); p.level = 65; sample(p,mage,true,!mage);
            p.party = mage;
            if (mage) {
                assert !PhantomPetVisit.tick(p, 1, 5) : "за случайной пати не идём";
                PhantomPackTown.stage = PhantomPackTown.Stage.BACK;
                assert !PhantomPetVisit.tick(p, 1, 6) : "пора к гейткиперу";
                PhantomPackTown.stage = PhantomPackTown.Stage.TOWN;
                assert !PhantomTownStop.safe(p) : "обычные дела всё ещё только в одиночку";
            }
            p.money = 2000; assert !PhantomPetVisit.tick(p, 1, 9) : "нет денег на взрослый корм"; p.money = 100000;
            p.pet.level = 54; assert !PhantomPetVisit.tick(p, 1, 10) : "важен уровень питомца";
            p.pet.level = 55; p.town = false; assert !PhantomPetVisit.tick(p, 1, 11) : "поле";
            p.town = true;
            assert PhantomPetVisit.tick(p, 1, 12) && p.dest != null && n.called == 0 : "вначале подошёл";
            n.near = true; n.visible = false;
            assert PhantomPetVisit.tick(p, 1, 4000) && n.called == 0 : "через стену нельзя";
            n.visible = true; p.bag.room = false;
            assert !PhantomPetVisit.tick(p, 1, 6100) && n.called == 0 && p.pet.bag.count(7582) == 1 : "вещам некуда вернуться";
            p.bag.room = true; assert !PhantomPetVisit.tick(p, 1, 7200) : "не задерживать текущий заход";
            p.pet.bag.add(42, 1); p.pet.bag.items.get(42).equipped = true;
            assert PhantomPetVisit.tick(p, 2, 20000) && n.called == 1 : "следующий заход";
            assert p.bag.count(7582) == 1 && p.bag.count(42) == 1 && n.command.equals(mage ? "evolve 4" : "evolve 3");
            assert p.bag.count(mage ? 10313 : 10311) == 1 && p.bag.count(mage ? 6650 : 6648) == 0;
            assert !PhantomPetVisit.tick(p, 2, 24000) && n.called == 1;
        }
        Player p = owner(true); Npc n = World.n = new Npc(); sample(p,true,true,false); assert !PhantomPetVisit.busy(p, 1, 20);
        assert PhantomPetVisit.tick(p, 1, 20) && PhantomPetVisit.busy(p, 1, 40) && !PhantomPetVisit.busy(p, 2, 40) && !PhantomPetVisit.busy(p, 1, 61000); assert !PhantomPetVisit.tick(p, 1, 61000) && n.called == 0 && !PhantomPetVisit.busy(p, 1, 61000) : "таймаут";
        n.near = true; p.pet.dead = true;
        assert !PhantomPetVisit.tick(p, 2, 80000) && n.called == 0 : "запрещено вызывать обработчик на трупе";
        p.pet.dead = false; n.id = 36478;
        assert !PhantomPetVisit.tick(p, 3, 90000) && n.called == 0 : "не тот NPC";
        n.id = 30827; p.pet.bag.stuck = true;
        assert !PhantomPetVisit.tick(p, 4, 99000) && n.called == 0 : "вещь не вернулась, обмена нет";
        p.pet.bag.stuck = false; p.bag.items.remove(6650);
        assert !PhantomPetVisit.tick(p, 5, 110000) && n.called == 0 : "нет действующей дудочки";
    }
}
class PhantomPackTown {
    enum Stage { NONE, TOWN, BACK }
    static Stage stage = Stage.NONE;
    static Stage stage(Player p) { return p.party ? stage : Stage.NONE; }
}
class World {
    static Npc n;
    static Npc getNearestVisibleObjectInRange(Player p, Class<Npc> type, int radius, java.util.function.Predicate<Npc> ok) { return ok.test(n) ? n : null; }
}
class GeoEngine {
    static GeoEngine getInstance() { return new GeoEngine(); }
    boolean canSeeTarget(Player p, Npc n) { return n.visible; }
}
class Npc {
    boolean near, visible = true; int called, id = 30827; String command;
    int getId() { return id; } Npc getTemplate() { return this; }
    boolean isType(String s) { return s.equals("PetManager"); }
    boolean isSpawned() { return true; } boolean isDead() { return false; }
    int getInstanceId() { return 0; } int getZ() { return 0; } int getX() { return 800; } int getY() { return 0; }
    boolean canInteract(Player p) { return near; }
    void onBypassFeedback(Player p, String cmd) {
        assert visible && near && p.town && !p.pet.dead && p.pet.bag.items.isEmpty();
        called++; command = cmd;
        assert p.bag.items.remove(p.mage ? 6650 : 6648) != null;
        int flute = p.mage ? 10313 : 10311; p.bag.add(flute, 1); p.pet = new Pet(p.bag.items.get(flute)); p.pet.owner = p;
    }
}
"""

WORLD = r"""
record Location(int x, int y, int z) { int getX() { return x; } int getY() { return y; } }
enum ItemProcessType { NONE, BUY, TRANSFER }
record Skill(int id) {}
record Profession(int id) { int getId() { return id; } }
record ItemTemplate(int id) {
    long getReferencePrice() { return id == 7582 ? 100 : id == 10425 ? 1000 : 1; }
    boolean isType(String type) { return type.equals("BabyPet") && Set.of(6648, 6650, 10311, 10313, 6649).contains(id); }
}
class ItemData {
    static ItemData getInstance() { return new ItemData(); }
    ItemTemplate getTemplate(int id) { return new ItemTemplate(id); }
}
class Item {
    int id; long n;
    Item(int id, long n) { this.id = id; this.n = n; }
    int getId() { return id; } long getCount() { return n; }
    int getObjectId() { return id; } boolean equipped; boolean isEquipped() { return equipped; } int getLocationSlot() { return id; }
}
class Bag {
    boolean room = true, stuck; Bag target;
    int getSize() { return items.size(); } int getTotalWeight() { return items.size(); }
    boolean validateCapacity(long count) { return room; } boolean validateWeight(long n) { return true; }
    Collection<Item> getItems() { return items.values(); }
    void unEquipItemInSlot(int id) { items.get(id).equipped = false; }
    void transferItemsToOwner() {
        if (!stuck) for (Item i : List.copyOf(items.values())) {
            assert !i.equipped; transferItem(ItemProcessType.TRANSFER, i.id, i.n, target, null, null);
        }
    }
    Map<Integer,Item> items = new HashMap<>();
    void add(int id, long n) { items.computeIfAbsent(id, k -> new Item(k, 0)).n += n; }
    long count(int id) { return items.containsKey(id) ? items.get(id).n : 0; }
    Item getItemByItemId(int id) { return items.get(id); }
    Item getItemByObjectId(int id) { return items.get(id); }
    void equipItem(Item i) {}
    boolean validateCapacity(Item i) { return true; }
    boolean validateWeight(Item i, long n) { return true; }
    Item destroyItem(ItemProcessType why, int id, long n, Player p, Object ref) {
        Item i = items.get(id); if (i == null || i.n < n) return null;
        i.n -= n; if (i.n == 0) items.remove(id); return i;
    }
    Item transferItem(ItemProcessType why, int id, long n, Bag target, Player p, Object ref) {
        if (destroyItem(why, id, n, p, ref) == null) return null;
        target.add(id, n); return target.items.get(id);
    }
}
class Summon {
    boolean dead; boolean isDead() { return dead; } void doRevive() { dead = false; }
    void unSummon(Player p) { assert !dead && p.pet == this; p.pet = null; }
}
class Pet extends Summon {
    int level = 55; Player owner;
    int getId() { return control.id == 6650 ? 12781 : 12780; }
    int getLevel() { return level; } Player getOwner() { return owner; }
    boolean isAlikeDead() { return dead; }
    int fed = 100; Item control; Bag bag = new Bag();
    final int itemId;
    Pet(Item item) { control = item; itemId = item.id; }
    int getCurrentFed() { return fed; } int getMaxFed() { return 100; } void setCurrentFed(int n) { fed = n; }
    Item getControlItem() { return control; } Bag getInventory() { bag.target = owner == null ? null : owner.bag; return bag; }
    ItemTemplate getTemplate() { return new ItemTemplate(itemId); }
}
class Player {
    boolean town = true; Location dest;
    int getInstanceId() { return 0; } int getZ() { return 0; } int getX() { return 0; } int getY() { return 0; }
    boolean isMovementDisabled() { return false; } boolean isProcessingTransaction() { return false; }
    boolean isOnEvent() { return false; } boolean isInSiege() { return false; }
    void stopMove(Object o) { dest = null; } void setRunning() {} boolean isMoving() { return dest != null; }
    int getXdestination() { return dest.x(); } int getYdestination() { return dest.y(); }
    Player getAI() { return this; } void setIntentionMoveTo(Location to) { dest = to; }
    static int seq; int oid = ++seq, level = 42, skill, id;
    boolean mage, far, combat, casting, pilot, hunter = true;
    long paid, money = 100000; Pet pet; Summon servitor; Bag bag = new Bag();
    int getObjectId() { return oid; } String getName() { return "Pawn" + oid; }
    int getLevel() { return level; } Profession getPlayerClass() { return new Profession(id); }
    Skill getKnownSkill(int id) { return id == skill ? new Skill(id) : null; }
    boolean isMageClass() { return mage; } Bag getInventory() { return bag; }
    boolean sitting, shop, party, buffed, bow;
    double hp = 100; double getCurrentHp() { return hp; } double getMaxHp() { return 100; }
    double mp = 100; double getCurrentMp() { return mp; } double getMaxMp() { return 100; }
    boolean isAttackingNow() { return false; } boolean isInDuel() { return false; }
    boolean isInOlympiadMode() { return false; } boolean isInsideZone(ZoneId zone) { return town; }
    boolean isInParty() { return party; } boolean isAffectedBySkill(int skill) { return buffed; }
    boolean isDead() { return false; } boolean isSitting() { return sitting; }
    boolean isInStoreMode() { return shop; } boolean isTeleporting() { return false; }
    boolean isMounted() { return false; } boolean dismount() { return false; }
    boolean isInCombat() { return combat; } boolean isCastingNow() { return casting; }
    boolean isAllSkillsDisabled() { return false; } void broadcastUserInfo() {}
}
enum ZoneId { PEACE }
class PhantomHuntersConfig { static boolean HUNTER_PETS, HUNTER_BABY_PETS; static int HUNTER_PETS_SHARE; }
enum AbnormalType { PA_UP, PA_PD_UP, ATTACK_TIME_DOWN }
class PhantomClassCards { static final Set<Player> later = new HashSet<>(); static PhantomClassCardModel.Card card(Player p) { return later.contains(p) ? new PhantomClassCardModel.Card() : null; } }
class PhantomClassCardModel { static class Card { List<Integer> list(String name) { return name.equals("summon") ? List.of(1129) : List.of(); } int summon(int level, java.util.function.IntPredicate learned) { return 0; } } }
class PhantomSupport { static boolean free; static boolean freeBuffs() { return free; } }
class PhantomTactics { static boolean isBow(Player p) { return p.bow; } }
class PhantomConsta {
    static boolean on; static boolean enabled() { return on; }
    static PhantomConsta getInstance() { return new PhantomConsta(); }
    Object of(String name) { return on ? name : null; }
}
class PhantomCompat {
    static boolean farPlain(Player p, boolean entering) { return (p.pet == null && p.servitor == null) || (entering && PhantomPets.canRecall(p)); }
    static boolean isInTown(Player p) { return p.town; }
    static final boolean BABY_PETS = true;
    static Object buffByAbnormal(Player p, AbnormalType t) { return p.buffed ? t : null; }
    static Summon pet(Player p) { return p.pet; }
    static Summon servitor(Player p) { return p.servitor; }
    static boolean summonPet(Player p, Item item) {
        assert p.pet == null && p.servitor == null;
        p.pet = new Pet(item); return true;
    }
    static boolean reduceAdena(Player p, ItemProcessType why, long cost, Player ref, boolean show) {
        if (p.money < cost) return false; p.paid += cost; p.money -= cost; return true;
    }
    static void addItem(Player p, ItemProcessType why, int id, long count, Player ref) { p.bag.add(id, count); }
}
class PhantomHunterOutfit { static long freeAdena(Player p) { return p.money; } }
class PhantomMarketMemory {
    enum Origin { SYSTEM }
    static double factor(int id) { return 1; }
    static void deal(int id, long n, long price, boolean trade, int q, Origin origin) {}
}
class PhantomRealQuests { static boolean awaits; static boolean awaitsPet(Player p) { return awaits; } }
class PhantomTemplate { final int[] path; PhantomTemplate(int... path) { this.path = path; } boolean plays(int id) { return Arrays.stream(path).anyMatch(own -> own == id); } }
class PhantomRelations { static boolean isHunter(Player p) { return p.hunter; } }
class PhantomManager {
    static PhantomManager getInstance() { return new PhantomManager(); }
    boolean isPhantom(Player p) { return p.hunter || p.pilot; }
}
class PhantomFarLife {
    static PhantomFarLife getInstance() { return new PhantomFarLife(); }
    boolean isFar(Player p) { return p.far; }
}
class CharSummonTable {
    static Map<Integer,Integer> pets = new HashMap<>();
    static CharSummonTable getInstance() { return new CharSummonTable(); }
    Map<Integer,Integer> getPets() { return pets; }
}
class PhantomSummoner {
    static final int[] SUMMONS = {1334, 1111, 283};
"""
