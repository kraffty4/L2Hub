# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отход мага от мобов (HunterMageRetreat), удары по площади (HunterAreaSkills), души и метка Soul Breaker, украденная Vengeance.

Настоящие PhantomMageRetreat, PhantomAreaSkills и PhantomSouls на подставном мире: мобы, геодата, вода и часы задаёт проверка."""
import re
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes
try:
    from .test_class_combat import run
except ImportError:
    from test_class_combat import run

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"
STEAL = ROOT / "patches/ct26_highfive/0731-steal-self-effects.patch"


def body(name):
    text = (JAVA / f"{name}.java").read_text(encoding="utf8")
    return text[re.search(r"^final class ", text, re.M).start():]


def method(name, signature):
    text = (JAVA / f"{name}.java").read_text(encoding="utf8")
    start = text.index("\t" + signature)
    return text[start:text.index("\n\t}", start) + 3]


class FightTacticsTest(unittest.TestCase):
    def test_switches(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
                profile = {"id": cid, "type": "mobius"}
                rows = {r["id"]: r for r in modes.switches(profile)}
                for sid, key in (("mageretreat", "HunterMageRetreat"), ("areaskills", "HunterAreaSkills")):
                    if sid == "areaskills" and cid not in ("ct26_highfive", "interlude"):
                        self.assertFalse(sid in rows and rows[sid]["available"])
                        continue
                    self.assertTrue(rows[sid]["available"])
                    self.assertFalse(rows[sid]["value"])
                    self.assertFalse(rows[sid]["bulk"])
                    self.assertEqual(rows[sid]["keys"], [key])
                    self.assertEqual([(p["id"], s["title"]) for p in modes.pages(profile) for s in p["subs"] if sid in s.get("ids", [])], [("hunters", "Охота")])

    def test_order_in_tactics(self):
        """Очередь ударов правится и посреди каста; новый отход бросает каст сам, танк не отходит никогда."""
        tick = method("PhantomTactics", "static boolean tick(")
        places = [tick.index(s) for s in ("PhantomAreaSkills.tick(player);", "if (player.isCastingNow())", "Role.TANK) && PhantomMageRetreat.applies(player)", "PhantomSpoil.tick", "|| taunt(player, now)", "return kite(player, now) || PhantomSouls.tick")]
        self.assertEqual(places, sorted(places))
        self.assertLess(tick.index("PhantomClassCards.lastStand(player)"), tick.index("|| taunt(player, now)"), "танк при смерти сперва спасает себя")
        self.assertLess(tick.index("PhantomClassCards.tick(player, now);"), tick.index("if (player.isCastingNow())"), "карточка меняет очередь и посреди каста")
        kite = method("PhantomTactics", "private static boolean kite(")
        self.assertLess(kite.index("PhantomMageRetreat.applies(player)"), kite.index("PhantomStyle.retreats"))

    def test_fights(self):
        attack = method("PhantomCompanionManager", "private static void attack(Player phantom, Creature enemy, boolean professionAssist)")
        self.assertLess(attack.index("PhantomAreaSkills.against(phantom, enemy);"), attack.index("castSkill("), "очередь под цель — до удара: рейд, дуэль и стадион мимо тика охоты")
        setup = method("PhantomHunterOutfit", "static void olympiadSetup(")
        self.assertLess(setup.index("PhantomAreaSkills.whole(player, true);"), setup.index("getAutoSkills()"))
        run(WORLD + body("PhantomMageRetreat") + body("PhantomAreaSkills") + body("PhantomSouls"))

    def test_stolen_buff(self):
        """Из патча берутся сами строки: Vengeance крадётся вместе с защитой, обычный баф — как раньше."""
        text = STEAL.read_text(encoding="utf8")
        added = "\n".join(line[1:] for line in text.splitlines() if line.startswith("+") and not line.startswith(("+++", "+import")))
        run(STOLEN.replace("/* патч */", added))


STOLEN = r"""
import java.util.*;
class Check
{
	static EffectScope applied; static boolean instant;
	public static void main(String[] args)
	{
		final AbstractEffect taunt = new AbstractEffect(), shield = new AbstractEffect(), might = new AbstractEffect();
		steal(new BuffInfo(new Skill(List.of(taunt), List.of(shield)), List.of(shield)));
		assert (applied == EffectScope.SELF) && !instant : "Vengeance";
		steal(new BuffInfo(new Skill(List.of(might), null), List.of(might)));
		assert (applied == EffectScope.GENERAL) && instant : "обычный баф";
		steal(new BuffInfo(new Skill(List.of(might), List.of(shield)), List.of(might)));
		assert applied == EffectScope.GENERAL : "баф, у которого есть и эффекты на себя, но висят общие";
	}
	static void steal(BuffInfo infoToSteal)
	{
		final BuffInfo stolen = null;
/* патч */
	}
}
enum EffectScope { GENERAL, SELF }
class AbstractEffect {}
record BuffInfo(Skill skill, List<AbstractEffect> effects) { Skill getSkill() { return skill; } List<AbstractEffect> getEffects() { return effects; } }
record Skill(List<AbstractEffect> general, List<AbstractEffect> self)
{
	List<AbstractEffect> getEffects(EffectScope s) { return s == EffectScope.SELF ? self : general; } boolean hasEffects(EffectScope s) { return getEffects(s) != null; }
	void applyEffectScope(EffectScope s, BuffInfo i, boolean instant, boolean continuous) { Check.applied = s; Check.instant = instant; }
}
"""


WORLD = r"""
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

class Check
{
	static long now = 1_000_000;
	static Player mage(int x)
	{
		final Player p = new Player();
		p.x = x;
		World.mobs.clear(); World.players.clear();
		GeoEngine.walls.clear(); ZoneManager.water.clear();
		now += 100_000;
		return p;
	}
	static Monster mob(Player victim, int x, int y) { final Monster m = new Monster(); m.x = x; m.y = y; m.victim = victim; m.combat = victim != null; World.mobs.add(m); return m; }

	public static void main(String[] args)
	{
		retreat();
		reload();
		control();
		tank();
		healer();
		area();
		whole();
		souls();
	}

	static void reload()
	{
		// Другой объект персонажа с тем же id не должен получить прежнюю цель и чужой порог банки.
		Player old = mage(0); old.objectId = 8700; old.potion = 50;
		Monster left = mob(old, 100, 0); old.target = left; assert PhantomMageRetreat.act(old, now);
		Player back = mage(0); back.objectId = old.objectId;
		assert !PhantomMageRetreat.act(back, now) && (back.target == null) : "после нового входа выбрал старую цель";
		assert !PhantomMageRetreat.act(back, now + 1000) && (back.potion == 40) : back.potion;
	}

	static void retreat()
	{
		Player p = mage(0);
		Monster a = mob(p, 100, 0);
		p.target = a;
		assert !PhantomMageRetreat.applies(p) : "ключ выключен";
		PhantomHuntersConfig.HUNTER_MAGE_RETREAT = true;
		assert PhantomMageRetreat.applies(p);
		p.mage = false; assert !PhantomMageRetreat.applies(p) : "саппорт с оружием дерётся"; p.bow = true; assert PhantomMageRetreat.applies(p); p.bow = false; p.mage = true;

		assert PhantomMageRetreat.act(p, now);
		assert (p.dest.x() == -450) && (p.dest.y() == 0) && !p.auto && (p.potion == 65) : p.dest;
		assert PhantomMageRetreat.act(p, now + 1000) && (p.moves == 1) : "дойти, а не развернуться";
		p.moving = false; p.target = null; p.x = -450;
		assert !PhantomMageRetreat.act(p, now + 2000) && (p.target == a) : "дошёл — бить своего";
		assert !PhantomMageRetreat.act(p, now + 2500) && (p.potion == 40) : "отбился — порог хилки прежний";
		// Догнал: между отходами бьёт, всего три отхода за бой.
		a.x = -350;
		assert !PhantomMageRetreat.act(p, now + 4000);
		int runs = 1;
		for (int t = 6000; t < 60000; t += 1000) { p.moving = false; a.x = p.x + 100; if (PhantomMageRetreat.act(p, now + t) && p.moving) { runs++; p.x = p.dest.x(); } }
		assert (runs == 3) && (p.moves == 3) : runs;
		// Бой кончился и начался другой — снова три.
		a.dead = true;
		for (int t = 60000; t < 75000; t += 1000) { p.moving = false; assert !PhantomMageRetreat.act(p, now + t); }
		a.dead = false; a.x = p.x + 100;
		assert PhantomMageRetreat.act(p, now + 76000);

		// У личного напарника порог хилки свой: после боя — прежний.
		p = mage(0); p.potion = 50; a = mob(p, 100, 0); PhantomMageRetreat.act(p, now); assert p.potion == 65; a.dead = true; p.moving = false; PhantomMageRetreat.act(p, now + 1000); PhantomMageRetreat.act(p, now + 2000); assert p.potion == 50 : p.potion;

		// Быстрый моб догонит: бегать незачем. Выученное у живого «отхожу при малом HP» тоже в силе.
		p = mage(0); a = mob(p, 100, 0); a.speed = 170;
		assert !PhantomMageRetreat.act(p, now) && (p.moves == 0);
		a.held = true; assert PhantomMageRetreat.act(p, now + 10) : "связанный не догонит";
		p = mage(0); mob(p, 100, 0); PhantomStyle.retreats = false; assert !PhantomMageRetreat.act(p, now); PhantomStyle.retreats = true;
		// Дальний стрелок и моб, который бьёт другого, — не повод.
		p = mage(0); mob(p, 600, 0); mob(new Player(), 100, 0); assert !PhantomMageRetreat.act(p, now);

		// Стена, вода и чужая агрессивная пачка: другое направление; некуда — остаётся и отход не тратит.
		p = mage(0); mob(p, 100, 0); GeoEngine.walls.add("-450,0"); assert PhantomMageRetreat.act(p, now) && (p.dest.y() != 0) : p.dest;
		p = mage(0); mob(p, 100, 0); ZoneManager.water.add("-450,0"); assert PhantomMageRetreat.act(p, now) && (p.dest.y() != 0) : p.dest;
		p = mage(0); mob(p, 100, 0); Monster other = mob(null, -500, 0); other.aggro = 100; assert PhantomMageRetreat.act(p, now) && (p.dest.y() != 0) : p.dest;
		other = mob(null, -200, 0); other.aggro = 300; p.moving = false; p.dest = null; assert !PhantomMageRetreat.act(p, now + 6000) && (p.dest == null) : "везде разбудит";
		World.mobs.removeIf(m -> m.victim == null); mob(null, -450, 0); p.moving = false; assert PhantomMageRetreat.act(p, now + 7000) && (p.dest.y() == 0) : "мирный не мешает";

		p = mage(0); mob(p, 100, 0); mob(null, -225, 0).aggro = 60; assert PhantomMageRetreat.act(p, now) && (p.dest.y() != 0) : "сквозь чужую пачку не бежит";

		// Напарник по профессии отходит не дальше поводка от лидера: другое направление, а не подходит ни одно — остаётся.
		p = mage(0); mob(p, 100, 0); PhantomTactics.leash = 440; assert PhantomMageRetreat.act(p, now) && (p.dest.x() > -440) : p.dest;
		p = mage(0); mob(p, 100, 0); PhantomTactics.leash = 0; assert !PhantomMageRetreat.act(p, now) && (p.dest == null); PhantomTactics.leash = 9999;

		// Каст: одного моба с полным HP терпит три секунды, двоих и с малым HP — бросает сразу.
		p = mage(0); mob(p, 100, 0); p.casting = true;
		assert !PhantomMageRetreat.act(p, now) && !PhantomMageRetreat.act(p, now + 2000) && p.casting;
		assert PhantomMageRetreat.act(p, now + 3000) && !p.casting;
		p = mage(0); mob(p, 100, 0); mob(p, 100, 20); p.casting = true; assert PhantomMageRetreat.act(p, now) && !p.casting;
		p = mage(0); mob(p, 100, 0); p.casting = true; p.hp = 50; assert PhantomMageRetreat.act(p, now) && !p.casting;
	}

	/** Две доли одного боя подряд: свой же каст контроля не обрывает, а спящий рядом — не бьющий. */
	static void control()
	{
		Player q = mage(0); Monster one = mob(q, 100, 0), two = mob(q, 0, 100); q.target = one; q.slow = true; q.learn(1069, "SLEEP", 600); q.learned.get(1069).hitTime = 3000;
		assert PhantomMageRetreat.act(q, now) && (q.cast == 1069) && (q.castAt == two) && q.casting;
		q.hp = 50; assert PhantomMageRetreat.act(q, now + 2000) && q.casting && (q.moves == 0) : "сон начат — докастовать"; q.hp = 100;
		// Сон прошёл, начат обычный удар: бьёт один, второй спит — не бросать. Спят оба — никто не бьёт, и порог хилки обычный.
		q.cast = 11; assert PhantomMageRetreat.act(q, now + 2500) && !q.casting : "чужой каст под двумя бросает и после своего сна";
		q = mage(0); one = mob(q, 100, 0); two = mob(q, 0, 100); two.asleep = two.held = true; q.casting = true; assert !PhantomMageRetreat.act(q, now) && q.casting && (q.moves == 0) && (q.potion == 65);
		one.asleep = one.held = true; q.hp = 50; assert !PhantomMageRetreat.act(q, now + 5000) && q.casting && (q.potion == 40);
		// Десять секунд Sleep вплотную не докастовать: берёт короткое.
		q = mage(0); one = mob(q, 100, 0); two = mob(q, 0, 100); q.target = one; q.learn(1069, "SLEEP", 600); q.learned.get(1069).hitTime = 10000; q.learn(1184, "SPEED_DOWN", 600);
		assert PhantomMageRetreat.act(q, now) && (q.cast == 1184) : q.cast;
		q = mage(0); q.target = mob(q, 100, 0); mob(q, 0, 100); q.learn(1069, "SLEEP", 600); q.learned.get(1069).hitTime = 10000; assert PhantomMageRetreat.act(q, now) && (q.cast == 0) && (q.moves == 1) : "кроме долгого сна вязать нечем — отходит";
		q = mage(0); one = mob(q, 100, 0); two = mob(q, 0, 100); q.target = one; q.castSpeed = 1500; q.learn(1069, "SLEEP", 600); q.learned.get(1069).hitTime = 10000; assert PhantomMageRetreat.act(q, now) && (q.cast == 1069) : "быстрый успеет";

		// Один: сон снял бы свой же удар, поэтому не спит, а замедляется. Потом отход, а замедленного второй раз не трогает.
		Player p = mage(0); Monster a = mob(p, 100, 0); p.target = a;
		p.learn(1069, "SLEEP", 600); p.learn(1184, "SPEED_DOWN", 600); p.learn(4, "MIGHT", 600);
		assert PhantomMageRetreat.act(p, now) && (p.cast == 1184) && (p.castAt == a) && (p.moves == 0);
		a.affected.add(1184); p.cast = 0;
		assert PhantomMageRetreat.act(p, now + 1000) && (p.cast == 0) && (p.moves == 1);
		p = mage(0); a = mob(p, 100, 0); a.affected.add(1184); p.learn(1184, "SPEED_DOWN", 600); assert PhantomMageRetreat.act(p, now) && (p.cast == 0) : "уже замедлен";
		p = mage(0); a = mob(p, 100, 0); a.speed = 170; p.learn(1184, "SPEED_DOWN", 600); int tries = 0;
		for (int t = 0; t < 60000; t += 1000) { tries += PhantomMageRetreat.act(p, now + t) ? 1 : 0; }
		assert (tries == 2) && (p.moves == 0) : "устоял дважды — просто бьёт: " + tries;
		// Двое: усыпляет лишнего и дальше бьёт своего.
		p = mage(0); a = mob(p, 100, 0); Monster b = mob(p, 0, 100); p.target = a; p.learn(1184, "SPEED_DOWN", 600); p.learn(1069, "SLEEP", 600);
		World.mobs.remove(a); World.mobs.add(a);
		assert PhantomMageRetreat.act(p, now) && (p.cast == 1069) && (p.castAt == b) && (p.target == a) : p.cast;
		// Нет маны на умение, на рейде и за реагент — не связывает.
		p = mage(0); a = mob(p, 100, 0); a.raid = true; p.learn(1184, "SPEED_DOWN", 600); assert PhantomMageRetreat.act(p, now) && (p.cast == 0);
		p = mage(0); mob(p, 100, 0); p.learn(1184, "SPEED_DOWN", 600); p.mp = 0; assert PhantomMageRetreat.act(p, now) && (p.cast == 0);
		p = mage(0); mob(p, 100, 0); p.learn(1184, "SPEED_DOWN", 0); assert PhantomMageRetreat.act(p, now) && (p.cast == 0) : "аура";
	}

	static void tank()
	{
		Player p = mage(0); mob(p, 100, 0); final Player t = new Player(); t.role = "TANK"; t.x = 700; p.party = new Party(List.of(p, t));
		assert PhantomMageRetreat.act(p, now) && (p.dest.x() == 450) : "к танку, хоть он и за мобом";
		p = mage(0); mob(p, 100, 0); t.x = 200; p.party = new Party(List.of(p, t)); assert !PhantomMageRetreat.act(p, now) : "танк рядом";
		p = mage(0); mob(p, 100, 0); t.x = 700; t.dead = true; p.party = new Party(List.of(p, t)); assert PhantomMageRetreat.act(p, now) && (p.dest.x() == -450) : "танк лежит";
		// Мирный сородич погони: она зовёт своих оттуда, где стоит, на каждый удар. Чужой и далёкий не прибежит.
		p = mage(0); Monster foe = mob(p, 100, 0), kin; foe.clan = 7; kin = mob(null, -800, 0); kin.clan = 7; assert PhantomMageRetreat.act(p, now) && (p.dest.y() != 0) : "привёл моба к сородичу: " + p.dest;
		p = mage(0); foe = mob(p, 100, 0); foe.clan = 7; kin = mob(null, -800, 0); kin.clan = 8; assert PhantomMageRetreat.act(p, now) && (p.dest.x() == -450); p = mage(0); foe = mob(p, 100, 0); foe.clan = 7; kin = mob(null, -900, 0); kin.clan = 7; assert PhantomMageRetreat.act(p, now) && (p.dest.x() == -450) : "не услышит";
		p = mage(0); mob(p, 100, 0).clan = 7; mob(p, 120, 0).clan = 7; assert PhantomMageRetreat.act(p, now) && (p.dest.x() == -450) : "сородич уже гонится сам";
		p = mage(0); mob(p, 100, 0); t.dead = false; t.x = 700; mob(null, 450, 0).aggro = 200; p.party = new Party(List.of(p, t)); assert !PhantomMageRetreat.act(p, now) : "к танку через чужую пачку не бежит";
		// Пачку танк уже держит: она никого не заметит.
		p = mage(0); mob(p, 100, 0); p.party = new Party(List.of(p, t)); for (int i = 0; i < 3; i++) { mob(t, 740, i * 30).aggro = 1000; } assert PhantomMageRetreat.act(p, now) && (p.dest.x() == 450);
		p = mage(0); mob(p, 100, 0); final Player f = new Player(); f.x = -100; p.party = new Party(List.of(p, f)); mob(f, -100, 190).aggro = 1000; assert PhantomMageRetreat.act(p, now) && (p.dest.x() == -450) : "моб товарища";
		p = mage(0); mob(p, 100, 0); p.party = new Party(List.of(p, f)); mob(new Player(), -100, 190).aggro = 1000; assert !PhantomMageRetreat.act(p, now) : "моб чужого игрока";
	}

	static void healer()
	{
		final Player friend = new Player();
		for (int hp : new int[] {90, 70, 40})
		{
			Player p = mage(0); mob(p, 100, 0).speed = 170; p.template = new PhantomTemplate(PhantomTemplate.Role.HEALER); p.learn(1201, "ROOT", 600); friend.hp = hp; p.party = new Party(List.of(p, friend));
			assert PhantomMageRetreat.act(p, now) == (hp == 90) : "вяжет, только когда лечить некого: " + hp;
			// Медленный моб: отбежать можно, пока товарищ не при смерти.
			p = mage(0); mob(p, 100, 0); p.template = new PhantomTemplate(PhantomTemplate.Role.HEALER); p.party = new Party(List.of(p, friend));
			assert PhantomMageRetreat.act(p, now) == (hp >= 50) : hp;
			// Начатый хил не бросает, хоть бьют и двое.
			p = mage(0); mob(p, 100, 0); mob(p, 100, 20); p.casting = true; p.template = new PhantomTemplate(PhantomTemplate.Role.HEALER); p.party = new Party(List.of(p, friend));
			assert (PhantomMageRetreat.act(p, now) ? !p.casting : p.casting) && (p.casting == (hp < 75)) : hp;
		}
		friend.hp = 40; Player p = mage(0); mob(p, 100, 0); p.template = new PhantomTemplate(PhantomTemplate.Role.DAMAGE); p.party = new Party(List.of(p, friend)); assert PhantomMageRetreat.act(p, now) : "маг не лекарь";
		p = mage(0); mob(p, 100, 0).speed = 170; p.hp = 60; p.template = new PhantomTemplate(PhantomTemplate.Role.HEALER); p.learn(1201, "ROOT", 600); assert !PhantomMageRetreat.act(p, now) : "сам побит — сперва лечится";
	}

	/** Рейд, дуэль и стадион — полная очередь, охота — снова без массовых. */
	static void whole()
	{
		final Skill one = new Skill(11, "NONE", 900, 0, 0), aura = new Skill(12, "NONE", 0, 200, 1);
		PhantomHunterOutfit.attacks = List.of(aura, one);
		Player p = ready(one, aura); p.actions.add(2);
		final Monster boss = mob(p, 100, 0); boss.raid = true; p.target = boss;
		PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(12, 11)) && (PhantomHunterOutfit.setups == 1); PhantomAreaSkills.against(p, boss); assert PhantomHunterOutfit.setups == 1 : "второй раз не собирает";
		final Player live = new Player(); live.x = 250; live.flag = 1; World.players.add(live); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "у босса живой с флагом"; World.players.clear();
		final Player rival = new Player(); p.duel = true; PhantomAreaSkills.against(p, rival); assert p.skills.equals(List.of(12, 11)) : "дуэль"; p.duel = false;
		PhantomAreaSkills.against(p, rival); assert p.skills.equals(List.of(11)) : "просто драка с игроком"; p.stadium = true; PhantomAreaSkills.against(p, rival); assert p.skills.equals(List.of(12, 11)) : "стадион"; p.stadium = false;
		boss.raid = false; PhantomAreaSkills.against(p, boss); assert p.skills.equals(List.of(11)) : "обычный моб";
		// Ушёл с охоты с поставленным ударом: первый же бой с игроком его снимает.
		mob(p, 0, 100); mob(p, -100, 0); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(12, 11)); PhantomAreaSkills.against(p, rival); assert p.skills.equals(List.of(11));
		// У саппорта-напарника автобой пуст, и таким остаётся. Без ключа и без массовых — ничего.
		p.skills.clear(); p.actions.clear(); PhantomAreaSkills.whole(p, true); assert p.skills.isEmpty();
		final int before = PhantomHunterOutfit.setups; p = ready(one); p.skills.add(5); PhantomAreaSkills.whole(p, true); assert PhantomHunterOutfit.setups == before;
	}

	static List<Skill> attacks(Skill... skills) { return new ArrayList<>(List.of(skills)); }

	static void area()
	{
		final Skill one = new Skill(11, "NONE", 900, 0, 0), aura = new Skill(12, "NONE", 0, 200, 1), blast = new Skill(13, "NONE", 900, 150, 2), front = new Skill(14, "NONE", 0, 200, 3), behind = new Skill(15, "NONE", 0, 200, 4);
		Player p = mage(0);
		List<Skill> list = attacks(aura, one, blast);
		PhantomAreaSkills.split(p, list);
		assert list.size() == 3 : "ключ выключен";
		PhantomHuntersConfig.HUNTER_AREA_SKILLS = true;
		PhantomAreaSkills.split(p, list); assert list.equals(List.of(one));
		list = attacks(aura, behind); PhantomAreaSkills.split(p, list); assert list.size() == 2 : "других ударов нет";

		p = ready(one, aura); final Monster a = mob(p, 100, 0), b = mob(p, 0, 100); p.target = a;
		PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "двое";
		final Monster c = mob(p, -100, 0);
		PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(12, 11)) && (p.reset == 1) : p.skills;
		PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(12, 11)) && (p.reset == 1) : "второй раз не ставит";
		// Карточка класса ставит свой порог, а форму удара и посторонних смотрит здесь же.
		assert (PhantomAreaSkills.pack(p, a, aura) == 3) && (PhantomAreaSkills.pack(p, a, front) == 2) && (PhantomAreaSkills.pack(p, a, null) == 0) : "третий за спиной";
		final Monster calm = mob(null, 60, 60); assert PhantomAreaSkills.pack(p, a, aura) == 0 : "разбудит мирного"; assert (PhantomAreaSkills.pack(p, a, aura, 1) == 4) && (PhantomAreaSkills.pack(p, a, aura, 0) == 0) : "а в пачку его берёт и сам"; final Monster second = mob(null, 60, -60); assert PhantomAreaSkills.pack(p, a, aura, 1) == 0 : "двух лишних — уже нет"; World.mobs.remove(second);
		assert !PhantomAreaSkills.clean(p, a, aura) : "рядом мирный"; World.mobs.remove(calm); assert PhantomAreaSkills.clean(p, a, aura); final Monster lonely = mob(null, 900, 0); assert PhantomAreaSkills.clean(p, lonely, aura) : "сам он ещё не дерётся, а лишних вокруг нет"; World.mobs.remove(lonely); // лишние мешают, свой — нет
		 final Monster alien = mob(new Player(), 60, 60); assert PhantomAreaSkills.pack(p, a, aura) == 0 : "чужой моб"; World.mobs.remove(alien);
		c.dead = true; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "пачка кончилась"; c.dead = false;
		p.combat = false; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)); p.combat = true;

		final List<Monster> extra = new ArrayList<>();
		extra.add(mob(new Player(), 50, 50)); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "чужой моб в круге";
		World.mobs.removeAll(extra); extra.clear(); extra.add(mob(null, 50, 50)); extra.get(0).aggro = 300; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "спящая агрессивная пачка";
		extra.get(0).aggro = 0; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "одиночке мирный моб — лишний враг";
		final Player friend = new Player(); p.party = new Party(List.of(p, friend)); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(12, 11)) : "в пати мирный не мешает";
		extra.get(0).aggro = 300; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "агрессивную пачку не будит и в пати"; extra.get(0).aggro = 0; PhantomAreaSkills.tick(p);
		c.victim = friend; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(12, 11)) : "моб бьёт своего";
		c.asleep = true; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "усыплённого не будит"; c.asleep = false;
		b.fake = true; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11)) : "подделка под игрока"; b.fake = false;
		PhantomAreaSkills.tick(p); assert p.skills.size() == 2;
		final Player live = new Player(); live.x = 250; World.players.add(live); PhantomAreaSkills.tick(p); assert p.skills.size() == 2 : "мирный игрок рядом";
		live.flag = 1; PhantomAreaSkills.tick(p); assert p.skills.size() == 1 : "с флагом"; live.flag = 0; live.karma = 5; PhantomAreaSkills.tick(p); assert p.skills.size() == 1 : "с кармой";
		World.players.clear(); World.players.add(friend); friend.flag = 1; PhantomAreaSkills.tick(p); assert p.skills.size() == 2 : "свой с флагом";
		p.peace = true; PhantomAreaSkills.tick(p); assert p.skills.size() == 1 : "мирная зона"; p.peace = false;
		p.mp = 15; PhantomAreaSkills.tick(p); assert p.skills.size() == 1 : "маны на удар впритык"; p.mp = 100;
		p.disabled.add(12); PhantomAreaSkills.tick(p); assert p.skills.size() == 1 : "откат"; p.disabled.clear();
		p.target = null; PhantomAreaSkills.tick(p); assert p.skills.size() == 1;

		// Вокруг цели: считает у цели, а не у себя.
		p = ready(one, blast); p.target = mob(p, 600, 0); mob(p, 650, 0); mob(p, 600, 60); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(13, 11));
		p = ready(one, blast); p.target = mob(p, 600, 0); mob(p, 50, 0); mob(p, 60, 60); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11));
		// Перед собой: стоящие за спиной не в счёт. Цель дальше круга — рано.
		p = ready(one, front); p.target = mob(p, 100, 0); mob(p, 90, 50); final Monster back = mob(p, -100, 0); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11));
		back.x = 80; PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(14, 11));
		((Monster) p.target).x = 400; mob(p, 70, 10); PhantomAreaSkills.tick(p); assert p.skills.equals(List.of(11));
		// Что в связке класса — раньше.
		PhantomClassCombos.combo = List.of(13); p = ready(one, aura, blast); p.target = mob(p, 100, 0); mob(p, 100, 30); mob(p, 100, -30); PhantomAreaSkills.tick(p); assert p.skills.get(0) == 13; PhantomClassCombos.combo = null;
	}

	static Player ready(Skill... skills)
	{
		final Player p = mage(0);
		p.combat = true;
		final List<Skill> list = attacks(skills);
		PhantomAreaSkills.split(p, list);
		list.forEach(skill -> p.skills.add(skill.id));
		return p;
	}

	static void souls()
	{
		Player p = mage(0);
		p.learn(502, "NONE", 0); p.learn(1435, "DEATH_MARK", 600); p.learn(506, "NONE", 40);
		p.souls = 3;
		assert !PhantomSouls.tick(p, now) : "без рапиры"; p.rapier = true;
		p.learned.get(502).level = 3; assert !PhantomSouls.tick(p, now) : "двести HP за три души — дорого"; p.learned.get(502).level = 4; assert PhantomSouls.tick(p, now) && (p.cast == 502); p.cast = 0;
		p.hp = 70; assert !PhantomSouls.tick(p, now) : "души стоят HP"; p.hp = 100;
		p.souls = 10; assert !PhantomSouls.tick(p, now) : "хватает"; p.souls = -1; assert !PhantomSouls.tick(p, now) : "хроника без душ"; p.souls = 3;
		final Monster a = mob(p, 100, 0); p.target = a; p.combat = true;
		assert !PhantomSouls.tick(p, now) : "обычный моб ляжет раньше метки, а души — не в бою";
		a.tough = true; a.hp = a.max = 500; assert PhantomSouls.tick(p, now) && (p.cast == 1435) && (p.castAt == a); p.cast = 0;
		assert !PhantomSouls.tick(p, now + 5000) : "метка могла не встать, но не каждую секунду"; assert PhantomSouls.tick(p, now + 12000); p.cast = 0;
		a.affected.add(1435); assert !PhantomSouls.tick(p, now + 30000) : "метка висит"; a.affected.clear();
		a.hp = 150; assert !PhantomSouls.tick(p, now + 30000) : "почти убит"; a.tough = false; a.max = 90; a.hp = 80; assert !PhantomSouls.tick(p, now + 30000); a.raid = true; assert PhantomSouls.tick(p, now + 30000) : "рейд"; a.x = 900;
		assert !PhantomSouls.tick(p, now + 60000) : "далеко"; a.x = 100; p.learned.remove(506); assert !PhantomSouls.tick(p, now + 60000) : "Checkmate не выучен";
		p.learn(506, "NONE", 40); a.x = 900; a.victim = null; p.rapier = false; p.staff = true; p.souls = 3; p.combat = false; p.target = null; assert PhantomSouls.tick(p, now + 80000) && (p.cast == 502) : "души нужны и с посохом"; p.staff = false; p.rapier = true; p.combat = true; a.x = 100; a.victim = p; p.cast = 0; final Player rival = new Player(); assert PhantomSouls.mark(p, rival, now + 90000) && (p.castAt == rival) : "дуэль";
	}
}
class PhantomSummoner { static boolean covers(Player p, Monster m, int reach) { return false; } }
enum Intention { ATTACK, ACTIVE }
enum ZoneId { PEACE }
enum AbnormalType { NONE, SLEEP, SPEED_DOWN, MIGHT, DEATH_MARK, ROOT_MAGICALLY }
record PhantomTemplate(Role role) { enum Role { HEALER, DAMAGE } Role getRole() { return role; } }
class PhantomData { static Player of; static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String name) { return Player.names.get(name); } }
record Location(int x, int y, int z) {}
class WaterZone {}
class WorldObject
{
	int x, y; double hp = 100, max = 100; boolean dead, peace, raid; final Set<Integer> affected = new HashSet<>();
	int getX() { return x; } int getY() { return y; } int getZ() { return 0; } Player asPlayer() { return null; } boolean isInsideZone(ZoneId z) { return peace; }
}
class Creature extends WorldObject
{
	double getCurrentHp() { return hp; } double getMaxHp() { return max; } boolean isAlikeDead() { return dead; } boolean isDead() { return dead; } boolean isAffectedBySkill(int id) { return affected.contains(id); } boolean isRaid() { return raid; }
	boolean isMonster() { return false; } boolean isPlayable() { return false; } double calculateDistance2D(WorldObject o) { return Math.hypot(o.x - x, o.y - y); } boolean isInsideRadius2D(WorldObject o, int r) { return calculateDistance2D(o) <= r; }
}
class Monster extends Creature
{ boolean tough; int clan; record Body(double getCollisionRadius, Set<Integer> getClans, int getClanHelpRange) { boolean isClan(Set<Integer> other) { return getClans.stream().anyMatch(other::contains); } } Body getTemplate() { return clan == 0 ? new Body(10, Set.of(), 300) : new Body(10, Set.of(clan), 300); }
	int getObjectId() { return System.identityHashCode(this); }
	String getName() { return "mob"; } Player victim; boolean combat, held, asleep, fake; int aggro; double speed = 100;
	boolean isMonster() { return true; } boolean isInCombat() { return combat; } Monster getAI() { return this; } Intention getIntention() { return victim != null ? Intention.ATTACK : Intention.ACTIVE; }
	double getRunSpeed() { return speed; } boolean isMovementDisabled() { return held; } boolean isAggressive() { return aggro > 0; } int getAggroRange() { return aggro; } boolean isFakePlayer() { return fake; }
}
class Skill
{
	String getName() { return "skill" + id; } int level = 4; int getLevel() { return level; } int hitTime = 1000; int getHitTime() { return hitTime; } boolean isMagic() { return true; }
	final int id, castRange, affect, shape; final AbnormalType type;
	Skill(int id, String type, int castRange, int affect, int shape) { this.id = id; this.type = AbnormalType.valueOf(type.equals("ROOT") ? "ROOT_MAGICALLY" : type); this.castRange = castRange; this.affect = affect; this.shape = shape; }
	int getId() { return id; } boolean isActive() { return true; } boolean isToggle() { return false; } int getCastRange() { return castRange; } int getAffectRange() { return affect; } int getItemConsumeCount() { return 0; } AbnormalType getAbnormalType() { return type; }
	boolean checkCondition(Player p, Object o, boolean b) { return true; }
}
record Party(List<Player> members) { List<Player> getMembers() { return members; } }
class Player extends Creature
{
	int objectId = System.identityHashCode(this);
	boolean staff, mage = true, bow, auto = true, moving, casting, combat, rapier; int moves, potion = 40, cast, reset, souls, flag, karma; double mp = 100; Location dest; Object castAt; WorldObject target; Party party; String role = "MAGE";
	boolean slow, duel, stadium; int castSpeed = 333; PhantomTemplate template; static final Map<String, PhantomTemplate> names = new HashMap<>(); final Set<Integer> actions = new HashSet<>();
	String getName() { final String name = "p" + getObjectId(); names.put(name, template); return name; } int getMAtkSpd() { return castSpeed; } double getPAtkSpd() { return 333; } boolean isInDuel() { return duel; } boolean isInOlympiadMode() { return stadium; } Set<Integer> getAutoActions() { return actions; }
	Player getAutoPlaySettings() { return this; } int getAutoPotionPercent() { return potion; } void setAutoPotionPercent(int percent) { potion = percent; }
	final Map<Integer, Skill> learned = new LinkedHashMap<>(); final List<Integer> skills = new ArrayList<>(); final Set<Integer> disabled = new HashSet<>();
	void learn(int id, String type, int range) { learned.put(id, new Skill(id, type, range, 0, 0)); }
	Player asPlayer() { return this; } boolean isPlayable() { return true; } int getObjectId() { return objectId; } boolean isMoving() { return moving; } boolean isCastingNow() { return casting; } void abortCast() { casting = false; } boolean isInCombat() { return combat; }
	boolean isAutoPlaying() { return auto; } double getRunSpeed() { return 130; } WorldObject getTarget() { return target; } void setTarget(WorldObject t) { target = t; } Collection<Skill> getAllSkills() { return learned.values(); } Skill getKnownSkill(int id) { return learned.get(id); }
	boolean isInParty() { return party != null; } Party getParty() { return party; } int getInstanceId() { return 0; } Player getAutoUseSettings() { return this; } List<Integer> getAutoSkills() { return skills; } void resetSkillOrder() { reset++; }
	boolean isSkillDisabled(Skill s) { return disabled.contains(s.id); } double getCurrentMp() { return mp; } double getMaxMp() { return 100; } Player getStat() { return this; } int getMpConsume(Skill s) { return 8; } int getMpInitialConsume(Skill s) { return 2; }
	int getPvpFlag() { return flag; } boolean isAutoAttackable(Player p) { return false; }
}
class World
{
	static final List<Monster> mobs = new ArrayList<>(); static final List<Player> players = new ArrayList<>();
	static Object findObject(int id) { return mobs.stream().filter(m -> m.getObjectId() == id).findFirst().orElse(null); }
	@SuppressWarnings("unchecked") static <T extends WorldObject> List<T> getVisibleObjectsInRange(WorldObject from, Class<T> type, int range)
	{
		final List<T> found = new ArrayList<>();
		for (WorldObject o : type == Monster.class ? mobs : players) { if (Math.hypot(o.x - from.x, o.y - from.y) <= range) found.add((T) o); }
		return found;
	}
}
class GeoEngine { static final Set<String> walls = new HashSet<>(); static GeoEngine getInstance() { return new GeoEngine(); } int getHeight(int x, int y, int z) { return 0; } }
class ZoneManager { static final Set<String> water = new HashSet<>(); static ZoneManager getInstance() { return new ZoneManager(); } Object getZone(int x, int y, int z, Class<?> c) { return water.contains(x + "," + y) ? this : null; } }
class AutoPlayTaskManager { static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); } void stopAutoPlay(Player p) { p.auto = false; } }
class PhantomHuntersConfig { static boolean HUNTER_MAGE_RETREAT, HUNTER_AREA_SKILLS; }
class PhantomStyle { static boolean retreats = true; static boolean retreats(Player p, boolean ranged) { return retreats; } }
class PhantomBufferSets { static String classRole(Player p) { return p.role; } }
class PhantomClassCombos { static List<Integer> combo; static List<Integer> combo(Player p) { return combo; } }
class PhantomCompanionManager { static boolean inReach(Player p, Creature t, int range) { return p.calculateDistance2D(t) <= range; } }
class PhantomTactics
{
	static int leash = 9999; static boolean onLeash(Player p, int x, int y, int z) { return Math.max(Math.abs(x), Math.abs(y)) <= leash; }
	static boolean kiting(Player p, long now) { return p.moving; } static boolean isBow(Player p) { return p.bow; }
	static Skill usable(Player p, int id) { return p.mp < 10 ? null : p.learned.get(id); }
	static void backOff(Player p, Location to, long now) { p.dest = to; p.moving = true; p.moves++; }
	static void note(Player p, String what, long now) {}
}
class PhantomHunterOutfit
{
	static boolean caster(Player p) { return p.mage; } static boolean isRapier(Player p) { return p.rapier; } static boolean usesSouls(Player p) { return p.rapier || p.staff; } static int markFor(int id) { return id == 506 ? 1435 : 0; } static WorldObject victimOf(Monster m) { return m.victim; }
	static int potionInDanger(Player p) { final int usual = p.potion; p.potion = 65; return usual; }
	static List<Skill> attacks; static int setups;
	static void setupCompanionCombat(Player p) { setups++; final List<Skill> list = new ArrayList<>(attacks); PhantomAreaSkills.split(p, list); p.skills.clear(); list.forEach(s -> p.skills.add(s.id)); }
	static Monster meleeAttacker(Player p) { return World.mobs.stream().filter(m -> m.victim == p).findFirst().orElse(null); }
}
class PhantomCompat
{
	static boolean isAttackSkillTarget(Skill s) { return true; } static int area(Skill s) { return s.shape; } static boolean asleep(Monster m) { return m.asleep; } static boolean helpless(Monster m) { return m.asleep; } static int karma(Player p) { return p.karma; } static int castingSkillId(Player p) { return p.casting ? p.cast : -1; } static int souls(Player p) { return p.souls; }
	static boolean canMoveToTarget(GeoEngine g, int x, int y, int z, int tx, int ty, int tz, int instance) { return !GeoEngine.walls.contains(tx + "," + ty); }
	static boolean useMagic(Player p, Skill s, boolean force, boolean still) { p.cast = s.id; p.castAt = p.target; p.casting = p.slow; return true; }
}
"""


if __name__ == "__main__":
    unittest.main()
