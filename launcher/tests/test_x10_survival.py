# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Арена выживания, голодные игры и опоздавший вместо пешки (docs/PHANTOMS.md, 4.235): правила, снимок бафов и вещей, цена награды."""
import json
import os
import re
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]
H5 = ROOT / "phantoms/ct26_highfive"
WORLD = H5 / "java/org/l2jmobius/gameserver/managers/world"
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
ITEMS = H5 / "dist/game/data/stats/items/custom/L2HubX10Hunger.xml"
PATCH = ROOT / "patches/ct26_highfive/0740-pvp-late-join.patch"
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
DATA = SERVERS / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data"


def pure(path):
    """Класс без пакета и импортов: несколько таких собираются одним файлом."""
    text = re.sub(r"^(package|import) .*$", "", path.read_text(encoding="utf8"), flags=re.M)
    return text.replace("public final class", "final class")


def text(name):
    return (WORLD / f"{name}.java").read_text(encoding="utf8")


class SurvivalTest(unittest.TestCase):
    def test_rules(self):
        schedule = re.sub(r"\bKind\b", "X10EventRules.Kind", pure(WORLD / "X10EventSchedule.java"))
        classes = "".join(pure(WORLD / f"{n}.java") for n in ("X10EventPayRules", "X10SurvivalRules", "X10HungerRules", "X10KeepState"))
        progress = "final class X10EventProgress { static int coins(int a, long b, long c) { return 0; } }\n"
        run_java(self, CHECK + classes + progress + pure(WORLD / "X10EventRules.java") + schedule + pure(CORE / "PhantomLateSeat.java"))

    def test_arena_items_match_rules(self):
        items = {int(i.get("id")): {s.get("name"): s.get("val") for s in i.findall("set")} for i in ET.parse(ITEMS).getroot().iter("item")}
        slots = re.search(r"enum Slot\s*\{(.*?);", text("X10HungerRules"), re.S)[1]
        count = len(re.findall(r"[A-Z_]+", slots))
        self.assertEqual(set(items), {40100 + tier * 20 + n for tier in range(5) for n in range(count)} | {40200})
        for number, own in items.items():
            self.assertNotEqual(int(own["displayId"]), number)
            for flag in ("is_tradable", "is_dropable", "is_sellable", "is_depositable", "is_freightable", "enchant_enabled"):
                self.assertEqual(own[flag], "false", (number, flag))
            self.assertNotIn("crystal_count", own)
            self.assertEqual(own["price"], "0")
        grades = [items[40100 + tier * 20]["crystal_type"] for tier in range(5)]
        self.assertEqual(grades, list("DCBAS"))

    def test_generated_from_datapack(self):
        if not (DATA / "stats/items").is_dir():
            self.skipTest("нет датапака High Five")
        sys.path.insert(0, str(ROOT / "tools"))
        self.addCleanup(sys.path.remove, str(ROOT / "tools"))
        import x10_hunger_items
        import x10_mob_price
        self.assertEqual(x10_hunger_items.build(DATA).encode(), ITEMS.read_bytes())
        rows = re.findall(r"\{(\d+), (\d+), (\d+), (\d+), (\d+)\}", text("X10EventPayRules"))
        self.assertEqual([tuple(map(int, r)) for r in rows], x10_mob_price.table(DATA))

    def test_snapshot_goes_first_and_leaves_last(self):
        event = text("X10FarmEvent")
        enter = event[event.index("static void enter(Player player, Room room, Location arrival)"):]
        self.assertLess(enter.index("X10Keep.take("), enter.index("set(RETURN"))
        self.assertLess(enter.index("set(RETURN"), enter.index("abortAttack"))
        opened = text("X10Hunger")
        opened = opened[opened.index("private static void open("):opened.index("private static void confine(")]
        self.assertLess(opened.index("X10FarmEvent.enter("), opened.index("X10Keep.strip("))
        keep = text("X10Keep")
        back = keep[keep.index("static synchronized void giveBack("):keep.index("private static List<Integer> worn(")]
        self.assertLess(back.index("purge(player)"), back.index("dress(player"))
        self.assertLess(back.index("dress(player"), back.index("enchant(player"))
        self.assertLess(back.index("enchant(player"), back.index("remove(KEY)"))
        self.assertIn("return;", back[back.index("catch (RuntimeException"):back.index("remove(KEY)")])
        # Возвращённое ложится в базу раньше, чем исчезает снимок.
        self.assertLess(back.index("player.store(true)"), back.index("remove(KEY)"))
        # Проход мира возвращает снимок любому, кто не на ивенте: после обрыва, перезапуска и чужих ивентов.
        recover = event[event.index("static synchronized void recover(Player player, boolean credit)"):event.index("private static void retryReward(")]
        self.assertIn("if (!player.isOnEvent()) { X10Keep.giveBack(player); }", recover)
        self.assertIn("X10FarmEvent.recover(player);", text("X10World"))

    def test_keep_against_a_model(self):
        """Настоящий X10Keep на игрушечном персонаже: смерть, лавка, стойка, старый снимок, падение сервера."""
        run_java(self, KEEP_MODEL + pure(WORLD / "X10Keep.java") + pure(WORLD / "X10KeepState.java") + pure(WORLD / "X10HungerRules.java"))

    def test_cancelled_hunger_leaves_no_snapshot(self):
        """Не набралось четверых или база не ответила: ни снимка, ни закрытой лавки, а прежний снимок с TvT цел."""
        hunger = text("X10Hunger")
        begin = hunger[hunger.index("static void begin("):hunger.index("private static boolean fits(")]
        model = KEEP_MODEL[KEEP_MODEL.index("class L2HubX10Config"):]
        model = model.replace("static boolean KEEP_BUFFS = true;", "static boolean KEEP_BUFFS = true, EVENT_HUNTERS = false; static int HUNGER_ROOM = 16;")
        model = model.replace("	int stored;\n", "	int stored;\n	int getLevel() { return 60; }\n")
        keep = KEEP_MODEL[:KEEP_MODEL.index("	public static void main(")]
        run_java(self, keep + CANCEL_MODEL.replace("// CODE", begin) + model + pure(WORLD / "X10Keep.java") + pure(WORLD / "X10KeepState.java") + pure(WORLD / "X10HungerRules.java"))

    def test_entry_and_reconnect(self):
        event = text("X10FarmEvent")
        entry = event[event.index("static String entryError(Player player, Kind requested)"):event.index("static void notice(Player player")]
        hungry = event[event.index("static boolean hungry(Player player)"):event.index("/** Голодные игры: вещь арены. Обычный подбор")]
        entry = entry.replace("org.l2jmobius.gameserver.entity.zone.", "")
        run_java(self, ENTRY_MODEL.replace("// CODE", entry + hungry))
        self.assertIn("return enabled && X10FarmEvent.hungry(player);", text("X10World"))
        self.assertIn("+		if ((playable.isOnEvent() || org.l2jmobius.gameserver.managers.world.X10World.hungry(", PATCH.read_text(encoding="utf8"))

    def test_nobody_is_stripped_without_a_snapshot(self):
        hunger = text("X10Hunger")
        begin = hunger[hunger.index("static void begin("):hunger.index("private static boolean fits(")]
        self.assertLess(begin.index("if (!X10Keep.take(player, true))"), begin.index("group.size() < MIN_PLAYERS"))
        enter = text("X10FarmEvent")
        enter = enter[enter.index("static void enter(Player player, Room room, Location arrival)"):]
        self.assertRegex(enter[enter.index("set(RETURN"):], r"^[^\n]*\n\s*player\.getVariables\(\)\.saveNow\(\);")

    def test_whole_stack_falls(self):
        hunger = text("X10Hunger")
        out = hunger[hunger.index("private static void out("):hunger.index("// ---------- Поведение пешек")]
        self.assertIn("new Found(item.getId(), item.getCount())", out)
        self.assertIn("drop(member.room, item.id(), item.count(), ", out)
        self.assertLess(out.index("item.getCount()"), out.index("X10Keep.purge(player)"))
        self.assertIn("ItemManager.createItem(ItemProcessType.NONE, itemId, count, null)", hunger)

    def test_late_share_ends_with_the_fight(self):
        """Доля одного опоздания не должна урезать следующий бой на любом из трёх ивентов."""
        patch = PATCH.read_text(encoding="utf8")
        files = {name: part for part in patch.split("diff --git ")[1:] for name in ("TvT.java", "CtF.java", "Deathmatch.java") if name in part.splitlines()[0]}
        self.assertEqual(len(files), 3)
        for name, part in files.items():
            self.assertEqual(part.count("lateReset(PLAYER_LIST)"), 1, name)
            reset = part.index("lateReset(PLAYER_LIST)")
            self.assertLess(reset, part.index("X10World.keep(participant)"), name)
            self.assertRegex(part[reset:], r"^[^\n]*\n\s+for \(Player participant : PLAYER_LIST\)", name)

    def test_pay_has_one_outcome(self):
        pay = text("X10EventPay")
        settle = pay[pay.index("private static boolean settle("):pay.index("private static boolean paid(")]
        self.assertLess(settle.index("paid(id, source)"), settle.index("PhantomEventPay.adena("))
        self.assertLess(settle.index("X10Economy.change("), settle.index("player.addAdena("))
        self.assertLess(settle.index("PhantomEventPay.adena("), settle.index("addExpAndSp("))

    def test_late_seat_patch(self):
        patch = PATCH.read_text(encoding="utf8")
        self.assertEqual(patch.count('case "L2HubLate"'), 2)
        self.assertEqual(patch.count("X10World.keep(participant)"), 3)
        self.assertEqual(patch.count("X10World.giveBack(participant)"), 3)
        for late in patch.split("private String joinLate(")[1:]:
            late = late[:late.index("private boolean canRegister(Player player, boolean late)")]
            self.assertLess(late.index("PLAYER_LIST.add(player)"), late.index("PLAYER_LIST.remove(pawn)"))
            self.assertLess(late.index("player.setOnEvent(true)"), late.index("X10World.keep(player)"))
            self.assertLess(late.index("X10World.keep(player)"), late.index("player.teleToLocation("))
            self.assertLess(late.index("player.joinParty(party)"), late.index("pawn.leaveParty()"))
        self.assertIn("+PvpLateJoin = False", patch)
        board = (CORE / "PhantomEventBoard.java").read_text(encoding="utf8")
        self.assertIn('call(name, "L2HubLate", player)', board)
        self.assertIn("parts.length > 7", board)

    def test_switches(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        own = json.loads((H5 / "config.json").read_bytes())["configs"]
        ini = (H5 / "dist/game/config/Custom/L2HubX10.ini").read_text(encoding="utf8")
        for file, key in (("L2HubX10.ini", "SurvivalEnabled"), ("L2HubX10.ini", "HungerEnabled"), ("L2HubX10.ini", "EventKeepBuffs"), ("L2HubEvents.ini", "PvpLateJoin")):
            switch, = (s for s in table["switches"] if s.get("key") == key)
            self.assertEqual(switch["file"], file)
            self.assertEqual(own["game/config/Custom/" + file][key], "True")
            self.assertTrue(any(switch["id"] in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])), key)
            if file == "L2HubX10.ini":
                self.assertIn(f"{key} = False", ini)
        config = (H5 / "java/org/l2jmobius/gameserver/config/custom/L2HubX10Config.java").read_text(encoding="utf8")
        for key in re.findall(r"^((?:Survival|Hunger|EventKeep|EventMobs)\w+) = ", ini, re.M):
            self.assertTrue(f'"{key}"' in config or re.sub("^(Survival|Hunger)", "", key) in ("Enabled", "IntervalMinutes", "FirstDelayMinutes", "Minutes"), key)
            self.assertIn(key, table["validation"]["L2HubX10.ini"])


CHECK = """
class Check
{
	static int checks;

	static void check(boolean ok, String what)
	{
		checks++;
		if (!ok)
		{
			throw new AssertionError(what);
		}
	}

	static void pay()
	{
		double last = 0;
		for (int level = 1; level <= 90; level++)
		{
			final double adena = X10EventPayRules.mob(level, X10EventPayRules.ADENA);
			check(adena >= last, "adena grows at " + level);
			last = adena;
		}
		check(X10EventPayRules.pay(75, X10EventPayRules.ADENA, 10, 1) == 41480, "ten mobs at 75");
		check(X10EventPayRules.pay(75, X10EventPayRules.EXP, 0, 50) == 0, "nothing for nothing");
		check(X10EventPayRules.capped(100, 60000, 2) == 2, "cap");
		check(X10EventPayRules.capped(1, 60000, 2) == 1, "below cap");
		check(X10EventPayRules.capped(5, -1, 2) == 0, "left before the start");
	}

	static void survival()
	{
		for (int wave = 1; wave <= 100; wave++)
		{
			check(X10SurvivalRules.boss(wave, 5) == ((wave % 5) == 0), "boss");
			check(X10SurvivalRules.size(wave, 6, 1, 20) <= 20, "size cap");
			check(X10SurvivalRules.size(wave + 1, 6, 1, 20) >= X10SurvivalRules.size(wave, 6, 1, 20), "size grows");
			check(X10SurvivalRules.growth(wave + 1, 10) > X10SurvivalRules.growth(wave, 10), "hp grows");
			check((X10SurvivalRules.level(80, wave, 5) >= 75) && (X10SurvivalRules.level(80, wave, 5) <= 85), "level");
		}
		check(X10SurvivalRules.level(1, 1, 5) == 1, "level floor");
		// Девять мобов с обычным HP на девятерых — один моб каждому, и вся пачка вместе получает не больше, чем набила.
		check(X10SurvivalRules.worth(9, 9, 0) == 1, "own share");
		check(X10SurvivalRules.worth(1, 1, 0) == 1, "solo");
		check(X10SurvivalRules.worth(1, 1, 2) == 1.5, "greed adds up");
		// Забег девятерых на умолчаниях: десять волн — меньше пятнадцати обычных мобов на каждого.
		double earned = 0;
		for (int wave = 1; wave <= 10; wave++)
		{
			earned += X10SurvivalRules.worth(0.5 * X10SurvivalRules.growth(wave, 10) * (X10SurvivalRules.size(wave, 6, 1, 20) + (X10SurvivalRules.boss(wave, 5) ? 4 * 9 : 0)), 9, 0);
		}
		check((earned > 14) && (earned < 16), "ten waves are worth " + earned);
		for (int seed = 0; seed < 200; seed++)
		{
			final var offer = X10SurvivalRules.offer(new Random(seed));
			check((offer.size() == 4) && (new HashSet<>(offer).size() == 4) && (offer.get(3) == X10SurvivalRules.Boon.GREED), "offer");
		}
	}

	static void hunger()
	{
		final Set<Integer> items = new HashSet<>(Set.of(X10HungerRules.POTION));
		for (int tier = 0; tier < X10HungerRules.TIERS; tier++)
		{
			for (X10HungerRules.Slot slot : X10HungerRules.Slot.values())
			{
				final int id = X10HungerRules.item(tier, slot);
				check(items.add(id) && X10HungerRules.isEventItem(id) && (X10HungerRules.slot(id) == slot), "own number " + id);
			}
		}
		for (int id : new int[] {0, 57, 1539, 6364, 40001, 40002, 40003, 40099, 40119, 40139, 40199, 40201})
		{
			check(!X10HungerRules.isEventItem(id), "foreign " + id);
		}
		final int[][] tiers = {{20, 0}, {39, 0}, {40, 1}, {51, 1}, {52, 2}, {60, 2}, {61, 3}, {75, 3}, {76, 4}, {85, 4}};
		for (int[] row : tiers)
		{
			check(X10HungerRules.tier(row[0]) == row[1], "tier " + row[0]);
		}
		final Random random = new Random(1);
		for (int n = 0; n < 5000; n++)
		{
			final int id = X10HungerRules.roll(2, random);
			check((id == X10HungerRules.POTION) || ((id >= 40140) && (id < 40160) && (X10HungerRules.slot(id) != null)), "roll " + id);
		}
		int last = Integer.MAX_VALUE;
		for (long at = -10; at <= 610000; at += 1000)
		{
			final int radius = X10HungerRules.radius(at, 600000, 1100, 200);
			check((radius <= last) && (radius <= 1100) && (radius >= 200), "ring " + radius);
			last = radius;
		}
		check(X10HungerRules.radius(150000, 600000, 1100, 200) == 1100, "first quarter is quiet");
		check(X10HungerRules.radius(540000, 600000, 1100, 200) == 200, "narrow at the end");
		check((X10HungerRules.burn(0, 600000) == 2) && (X10HungerRules.burn(600000, 600000) == 10), "burn");
		// Каждому стилю есть и оружие, и броня; чужое не берут.
		for (X10HungerRules.Style style : X10HungerRules.Style.values())
		{
			boolean weapon = false;
			boolean chest = false;
			for (X10HungerRules.Slot slot : X10HungerRules.Slot.values())
			{
				final int use = X10HungerRules.use(slot, style, null);
				weapon |= slot.weapon() && (use == 2);
				chest |= slot.name().endsWith("CHEST") && (use == 2);
				check(!slot.kamael() || (use == 0) == (style != X10HungerRules.Style.KAMAEL), "kamael weapon");
			}
			check(weapon && chest, "gear for " + style);
		}
		check(X10HungerRules.use(X10HungerRules.Slot.DAGGER, X10HungerRules.Style.FIGHTER, X10HungerRules.Slot.DAGGER) == 2, "favourite");
		check(X10HungerRules.use(X10HungerRules.Slot.SWORD, X10HungerRules.Style.FIGHTER, X10HungerRules.Slot.DAGGER) == 1, "any other");
		check(X10HungerRules.mobs(600000, 1, false, 2) == 10, "ten minutes");
		check(X10HungerRules.mobs(600000, 1, true, 2) == 20, "winner");
		check(X10HungerRules.mobs(-5, 1, true, 2) == 0, "nothing");
	}

	static void keep()
	{
		final List<X10KeepState.Buff> buffs = new ArrayList<>();
		for (int n = 0; n < 60; n++)
		{
			buffs.add(new X10KeepState.Buff(1000 + n, 1 + (n % 9), n % 7 == 0 ? 0 : 3600 - n));
		}
		for (X10KeepState state : new X10KeepState[] {new X10KeepState(List.of(268435456, 1), buffs), new X10KeepState(List.of(), List.of()), new X10KeepState(List.of(5), List.of())})
		{
			final String line = state.encode();
			check(state.equals(X10KeepState.decode(line)), "same after a restart: " + line);
			// Обрезанная строка — не снимок: лучше ничего не трогать, чем вернуть половину.
			for (int cut = 0; cut < line.length() - 1; cut++)
			{
				final X10KeepState part = X10KeepState.decode(line.substring(0, cut));
				check((part == null) || part.equals(state), "cut at " + cut);
			}
		}
		check((X10KeepState.decode(null) == null) && (X10KeepState.decode("") == null) && (X10KeepState.decode("2;;;") == null) && (X10KeepState.decode("1;a;;") == null), "junk");
	}

	static PhantomLateSeat.Seat pawn(int id, int team, int level, int score) { return new PhantomLateSeat.Seat(id, team, level, score, false, false); }

	static void seat()
	{
		final int[] even = {0, 0};
		check(PhantomLateSeat.pick(List.of(), even, 60, 3) == 0, "empty arena");
		check(PhantomLateSeat.pick(List.of(new PhantomLateSeat.Seat(1, 0, 60, 0, true, false)), even, 60, 3) == 0, "never a live player");
		check(PhantomLateSeat.pick(List.of(new PhantomLateSeat.Seat(1, 0, 60, 0, false, true)), even, 60, 3) == 0, "never a flag carrier");
		check(PhantomLateSeat.pick(List.of(pawn(1, 0, 70, 0)), even, 60, 3) == 0, "level gap");
		check(PhantomLateSeat.pick(List.of(pawn(1, 0, 70, 0)), even, 60, 0) == 1, "no gap");
		check(PhantomLateSeat.pick(List.of(pawn(1, 0, 60, 0), pawn(2, 1, 60, 0)), new int[] {5, 2}, 60, 3) == 2, "losing team");
		check(PhantomLateSeat.pick(List.of(pawn(1, 0, 60, 0), pawn(2, 1, 60, 0), new PhantomLateSeat.Seat(3, 1, 60, 0, true, false)), new int[] {5, 2}, 60, 3) == 1, "team with fewer live players");
		check(PhantomLateSeat.pick(List.of(pawn(1, 0, 80, 0), pawn(2, 1, 60, 0), new PhantomLateSeat.Seat(3, 1, 60, 0, true, false)), even, 60, 3) == 2, "other team when the first has nobody");
		check(PhantomLateSeat.pick(List.of(pawn(1, 0, 58, 0), pawn(2, 0, 61, 9), pawn(3, 0, 61, 4)), even, 60, 3) == 3, "closest level, lowest score");
		check((PhantomLateSeat.share(210000, 420000) == 0.5) && (PhantomLateSeat.share(480000, 420000) == 1) && (PhantomLateSeat.share(-1, 420000) == 0), "share");
	}

	static void schedule()
	{
		final var old = new EnumMap<X10EventRules.Kind, X10EventSchedule.Spec>(X10EventRules.Kind.class);
		old.put(X10EventRules.Kind.FARM, new X10EventSchedule.Spec(true, 120, 60, 7));
		old.put(X10EventRules.Kind.SURVIVAL, new X10EventSchedule.Spec(true, 240, 30, 15));
		final var plan = new X10EventSchedule(old, 60, 10, 4000, "1|-1|0|true,120,60,9000|false,240,120,7200|false,240,240,14400");
		check(plan.nextFor(X10EventRules.Kind.FARM, 4000) == 9400, "old countdown goes on after the new event: " + plan.nextFor(X10EventRules.Kind.FARM, 4000));
		check(plan.nextFor(X10EventRules.Kind.SURVIVAL, 4000) == 5800, "new format starts counting");
		check(plan.nextFor(X10EventRules.Kind.HUNGER, 4000) == -1, "off");
		check(new X10EventSchedule(old, 60, 10, 5000, plan.encode()).nextFor(X10EventRules.Kind.SURVIVAL, 5000) == 5800, "survives a restart");
	}

	public static void main(String[] args)
	{
		pay();
		survival();
		hunger();
		keep();
		seat();
		schedule();
		System.out.println(checks + " checks passed");
	}
}
"""


KEEP_MODEL = """
class Check
{
	static void check(boolean ok, String what)
	{
		if (!ok)
		{
			throw new AssertionError(what);
		}
	}

	static final Skill HASTE = new Skill(1, 1, AbnormalType.NONE, false);
	static final Skill SHIELD = new Skill(2, 3, AbnormalType.NONE, false);
	static final Skill TOGGLE = new Skill(3, 1, AbnormalType.NONE, true);
	static final Skill STANCE = new Skill(810, 1, AbnormalType.TRANSFORM, false);

	static Player fresh()
	{
		final Player player = new Player();
		player.inventory.equipItem(player.inventory.add(100, 7000, Inventory.PAPERDOLL_RHAND));
		player.inventory.equipItem(player.inventory.add(101, 7001, Inventory.PAPERDOLL_CHEST));
		player.effects.list.add(new BuffInfo(HASTE, 500));
		player.effects.list.add(new BuffInfo(TOGGLE, 0));
		player.effects.list.add(new BuffInfo(SHIELD, 300));
		return player;
	}

	static void whole(Player player, String what)
	{
		check(player.inventory.worn().equals(Set.of(100, 101)), what + ": gear " + player.inventory.worn());
		check(player.effects.names().equals(Map.of(1, 500, 3, 0, 2, 300)), what + ": buffs " + player.effects.names());
		check(!X10Keep.kept(player) && !player.variables.base.containsKey("L2HubX10Keep"), what + ": the snapshot is gone");
	}

	public static void main(String[] args)
	{
		// Падение сразу после входа: снимок уже в базе.
		Player player = fresh();
		check(X10Keep.take(player, true) && player.variables.base.containsKey("L2HubX10Keep"), "in the database at once");
		X10Keep.strip(player);
		player.inventory.equipItem(player.inventory.add(200, X10HungerRules.FIRST, Inventory.PAPERDOLL_RHAND));
		X10Keep.giveBack(player);
		whole(player, "plain");
		check(player.inventory.getItemByObjectId(200) == null, "arena item purged");
		check(player.stored == 1, "what was given back is stored before the snapshot goes");
		// База не ответила — раздевать нельзя.
		player = fresh();
		player.variables.broken = true;
		check(!X10Keep.take(player, true), "no snapshot, no stripping");
		// Вошёл мёртвым после TvT.
		player = fresh();
		check(X10Keep.take(player, false), "buffs only");
		player.effects.stopAllEffects();
		player.dead = true;
		X10Keep.giveBack(player);
		check(X10Keep.kept(player) && player.variables.base.containsKey("L2HubX10Keep"), "the dead one still has the snapshot");
		player.dead = false;
		X10Keep.giveBack(player);
		whole(player, "risen");
		// Окно личной лавки открыто.
		player = fresh();
		X10Keep.take(player, true);
		X10Keep.strip(player);
		player.store = PrivateStoreType.SELL_MANAGE;
		X10Keep.giveBack(player);
		whole(player, "store window");
		check(player.store == PrivateStoreType.NONE, "store closed");
		// Лавка без клиента: закрытие выводит из мира, снимок ждёт входа.
		player = fresh();
		X10Keep.take(player, true);
		X10Keep.strip(player);
		player.store = PrivateStoreType.SELL_MANAGE;
		player.offline = true;
		X10Keep.giveBack(player);
		check(X10Keep.kept(player), "gone with the store, snapshot stays");
		// Стойка и переключаемый навык вместе.
		player = fresh();
		player.effects.list.add(new BuffInfo(STANCE, 9000));
		player.stance = true;
		X10Keep.take(player, true);
		X10Keep.strip(player);
		check(!player.stance, "stance is off in the arena");
		X10Keep.giveBack(player);
		check(player.stance && player.effects.names().equals(Map.of(1, 500, 3, 0, 2, 300, 810, 9000)), "stance and toggle: " + player.effects.names());
		// Снимок одних бафов с TvT ещё не возвращён, а игрок уже на голодных играх.
		player = fresh();
		X10Keep.take(player, false);
		player.effects.stopAllEffects();
		check(X10Keep.take(player, true), "gear joins the old snapshot");
		X10Keep.strip(player);
		X10Keep.giveBack(player);
		whole(player, "old snapshot without gear");
		// Повторный вход на арену раздетым прежний снимок не портит.
		player = fresh();
		X10Keep.take(player, true);
		X10Keep.strip(player);
		X10Keep.take(player, true);
		X10Keep.giveBack(player);
		whole(player, "taken twice");
		// После падения успел надеть другое.
		player = fresh();
		X10Keep.take(player, true);
		X10Keep.strip(player);
		player.inventory.equipItem(player.inventory.add(300, 7002, Inventory.PAPERDOLL_HEAD));
		X10Keep.giveBack(player);
		whole(player, "something else was on");
	}
}

class L2HubX10Config { static boolean KEEP_BUFFS = true; }
enum AbnormalType { NONE, TRANSFORM, LIFE_FORCE_OTHERS }
enum PrivateStoreType { NONE, SELL_MANAGE }
enum ItemProcessType { DESTROY }
enum SkillFinishType { REMOVED }

class SkillData
{
	static SkillData getInstance() { return new SkillData(); }
	Skill getSkill(int id, int level) { return List.of(Check.HASTE, Check.SHIELD, Check.TOGGLE, Check.STANCE).stream().filter(s -> s.id == id && s.level == level).findFirst().orElse(null); }
}

class Skill
{
	final int id, level;
	final AbnormalType type;
	final boolean toggle;
	Skill(int id, int level, AbnormalType type, boolean toggle) { this.id = id; this.level = level; this.type = type; this.toggle = toggle; }
	int getId() { return id; }
	int getLevel() { return level; }
	boolean isToggle() { return toggle; }
	AbnormalType getAbnormalType() { return type; }
	// Как EffectList.add и Player.transform у Mobius.
	void applyEffects(Player from, Player to, boolean instant, int seconds)
	{
		if (to.dead) { return; }
		if (type == AbnormalType.TRANSFORM)
		{
			check(!to.stance);
			to.stance = true;
			to.effects.list.removeIf(info -> info.skill.toggle);
		}
		to.effects.list.add(new BuffInfo(this, seconds));
	}
	private static void check(boolean ok) { if (!ok) { throw new AssertionError("stance twice"); } }
}

class BuffInfo
{
	final Skill skill;
	final int time;
	BuffInfo(Skill skill, int time) { this.skill = skill; this.time = time; }
	Skill getSkill() { return skill; }
	int getTime() { return time; }
}

class EffectList
{
	final Player owner;
	final List<BuffInfo> list = new ArrayList<>();
	EffectList(Player owner) { this.owner = owner; }
	List<BuffInfo> getEffects() { return new ArrayList<>(list); }
	void remove(SkillFinishType type, BuffInfo info) { list.remove(info); }
	void stopAllEffects() { list.clear(); owner.stance = false; }
	boolean isAffectedBySkill(int id) { return list.stream().anyMatch(info -> info.skill.id == id); }
	Map<Integer, Integer> names() { final Map<Integer, Integer> names = new HashMap<>(); list.forEach(info -> names.put(info.skill.id, info.time)); return names; }
}

class Item
{
	final int object, id, slot;
	boolean on;
	Item(int object, int id, int slot) { this.object = object; this.id = id; this.slot = slot; }
	int getObjectId() { return object; }
	int getId() { return id; }
	int getLocationSlot() { return slot; }
	boolean isEquipped() { return on; }
}

class Inventory
{
	static final int PAPERDOLL_UNDER = 0, PAPERDOLL_HEAD = 1, PAPERDOLL_NECK = 4, PAPERDOLL_RHAND = 5, PAPERDOLL_CHEST = 6, PAPERDOLL_LHAND = 7, PAPERDOLL_REAR = 8, PAPERDOLL_LEAR = 9, PAPERDOLL_GLOVES = 10, PAPERDOLL_LEGS = 11, PAPERDOLL_FEET = 12, PAPERDOLL_RFINGER = 13, PAPERDOLL_LFINGER = 14, PAPERDOLL_DECO1 = 17, PAPERDOLL_DECO2 = 18, PAPERDOLL_DECO3 = 19, PAPERDOLL_DECO4 = 20, PAPERDOLL_DECO5 = 21, PAPERDOLL_DECO6 = 22, PAPERDOLL_CLOAK = 23, PAPERDOLL_BELT = 24;
	final Player owner;
	final List<Item> items = new ArrayList<>();
	Inventory(Player owner) { this.owner = owner; }
	Item add(int object, int id, int slot) { final Item item = new Item(object, id, slot); items.add(item); return item; }
	List<Item> getItems() { return items; }
	Item getItemByObjectId(int id) { return items.stream().filter(item -> item.object == id).findFirst().orElse(null); }
	Item getPaperdollItem(int slot) { return items.stream().filter(item -> item.on && item.slot == slot).findFirst().orElse(null); }
	Item unEquipItemInSlot(int slot) { final Item item = getPaperdollItem(slot); if (item != null) { item.on = false; } return item; }
	void equipItem(Item item) { if (owner.isInStoreMode()) { return; } unEquipItemInSlot(item.slot); item.on = true; }
	void destroyItem(ItemProcessType process, Item item, Player actor, Object reference) { items.remove(item); }
	Set<Integer> worn() { final Set<Integer> worn = new HashSet<>(); items.forEach(item -> { if (item.on) { worn.add(item.object); } }); return worn; }
}

class Variables
{
	final Map<String, String> memory = new HashMap<>(), base = new HashMap<>();
	boolean scheduled, broken;
	int saves;
	String getString(String key, String other) { return memory.getOrDefault(key, other); }
	void set(String key, String value) { memory.put(key, value); }
	void remove(String key) { memory.remove(key); }
	// Первый вызов только назначает запись через минуту, как PlayerVariables.
	boolean storeMe() { if (!scheduled) { scheduled = true; return true; } return saveNow(); }
	boolean saveNow() { if (broken) { return false; } saves++; base.clear(); base.putAll(memory); return true; }
}

class Player
{
	final Inventory inventory = new Inventory(this);
	final EffectList effects = new EffectList(this);
	final Variables variables = new Variables();
	PrivateStoreType store = PrivateStoreType.NONE;
	boolean dead, stance, offline, gone;
	int stored;
	int getObjectId() { return 1; }
	Inventory getInventory() { return inventory; }
	EffectList getEffectList() { return effects; }
	Variables getVariables() { return variables; }
	boolean isDead() { return dead; }
	boolean isInStance() { return stance; }
	boolean isTransformed() { return false; }
	boolean isInStoreMode() { return store != PrivateStoreType.NONE; }
	boolean isOnline() { return !gone; }
	void setPrivateStoreType(PrivateStoreType type) { store = type; gone = offline; }
	void standUp() { }
	void broadcastUserInfo() { }
	void refreshExpertisePenalty() { }
	void sendItemList(boolean open) { }
	void store(boolean effects) { if (!variables.memory.containsKey("L2HubX10Keep")) { throw new AssertionError("stored too late"); } stored++; }
	double getCurrentHp() { return 1; }
	double getCurrentMp() { return 1; }
	double getCurrentCp() { return 1; }
	int getMaxHp() { return 1; }
	int getMaxMp() { return 1; }
	int getMaxCp() { return 1; }
	void setCurrentHpMp(double hp, double mp) { }
	void setCurrentCp(double cp) { }
}

class PhantomManager
{
	static PhantomManager getInstance() { return new PhantomManager(); }
	boolean isPhantom(Player player) { return false; }
}
"""

CANCEL_MODEL = """
	static final int MIN_PLAYERS = 4;
	static int opened;
	static String text(String ru, String en) { return en; }
	static boolean fits(Player hunter, int level, int tier) { return false; }
	static void open(List<Player> group, int level, int tier) { opened = group.size(); }

	// CODE

	static List<Player> four() { return List.of(fresh(), fresh(), fresh(), fresh()); }

	static void clean(Player player, String what)
	{
		check(!X10Keep.kept(player) && !player.variables.base.containsKey("L2HubX10Keep"), what + ": no snapshot");
		// Сел торговать, пока ждал: проход мира лавку не закроет.
		player.store = PrivateStoreType.SELL_MANAGE;
		X10Keep.giveBack(player);
		check(player.store == PrivateStoreType.SELL_MANAGE, what + ": the store is still open");
	}

	public static void main(String[] args) throws Exception
	{
		// Троих мало: базу не трогаем вовсе.
		List<Player> group = List.of(fresh(), fresh(), fresh());
		begin(group);
		check(opened == 0, "cancelled");
		for (Player player : group)
		{
			check(player.variables.saves == 0, "nothing was written");
			clean(player, "three");
		}
		// Четвёртому не записали снимок: отмена всем, у ждавшего бафов после TvT остаётся прежний снимок.
		group = four();
		X10Keep.take(group.get(1), false);
		final String before = X10Keep.saved(group.get(1));
		group.get(3).variables.broken = true;
		begin(group);
		check(opened == 0, "cancelled by the database");
		clean(group.get(0), "written");
		clean(group.get(2), "written too");
		clean(group.get(3), "refused");
		check(before.equals(X10Keep.saved(group.get(1))) && before.equals(group.get(1).variables.base.get("L2HubX10Keep")), "the old snapshot is back");
		// Прежний снимок вернули посреди отмены: заново он не появляется.
		final Player back = fresh();
		X10Keep.take(back, false);
		final String old = X10Keep.saved(back);
		X10Keep.take(back, true);
		X10Keep.giveBack(back);
		X10Keep.forget(back, old);
		whole(back, "given back meanwhile");
		// Набралось — снимки на месте.
		group = four();
		begin(group);
		check((opened == 4) && group.stream().allMatch(X10Keep::kept), "the game is on");
	}
}

class World { static List<Player> getPlayers() { return List.of(); } }
class X10FarmEvent { static void notice(Player player, String text) { } }

"""

ENTRY_MODEL = """
class Check
{
	enum Kind { FARM, DEFENCE, HUNT, SURVIVAL, HUNGER }
	enum ZoneId { SIEGE }
	static class Room { boolean closed; }
	static class Member { Player player; Room room = new Room(); }
	static class Player
	{
		int karma;
		int getObjectId() { return 7; }
		boolean isDead() { return false; }
		boolean isInOlympiadMode() { return false; }
		boolean isOnEvent() { return false; }
		boolean isRegisteredOnEvent() { return false; }
		boolean isJailed() { return false; }
		boolean isInSiege() { return false; }
		int getSiegeState() { return 0; }
		boolean isInsideZone(ZoneId zone) { return false; }
	}
	static class PhantomCompat
	{
		static boolean olympiadRegistered(Player player) { return false; }
		static int karma(Player player) { return player.karma; }
	}
	static class X10Hunger { static String entryError(Player player) { return ""; } }
	static final Map<Integer, Player> QUEUE = new HashMap<>();
	static final Map<Integer, Member> MEMBERS = new HashMap<>();
	static Kind nextKind, kind;
	static boolean running;
	static String text(String ru, String en) { return ru; }

	// CODE

	public static void main(String[] args)
	{
		final Player player = new Player();
		for (Kind event : Kind.values()) { assert entryError(player, event).isEmpty(); }
		player.karma = 150;
		assert !entryError(player, Kind.HUNGER).isEmpty() && !entryError(player, Kind.SURVIVAL).isEmpty() : "karma is not washed off";
		assert entryError(player, Kind.DEFENCE).isEmpty() : "the older formats keep their rules";

		// Вошёл заново: в списке ещё прежний объект, свои вещи всё равно закрыты.
		final Member member = new Member();
		member.player = player;
		MEMBERS.put(7, member);
		kind = Kind.HUNGER;
		running = true;
		assert hungry(new Player()) : "the new object is the same character";
		assert !hungry(null);
		member.room.closed = true;
		assert !hungry(new Player());
		member.room.closed = false;
		kind = Kind.FARM;
		assert !hungry(new Player());
	}
}
"""


if __name__ == "__main__":
    unittest.main()
