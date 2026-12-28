# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Герой хозяина под ИИ и пешка с питомцем: стыки карточек классов с тем, что не их.

Мир и часы — от test_class_minute: настоящие карточки, отход, слуга, тактика и отдых. Поверх них — настоящие Keep, live и release из PhantomAltsDriver: передал, подрался, забрал в любой момент.
Сравнивается всё сразу, а не по одному: чего нет в снимке, то ИИ вправе потерять, поэтому новое, что он меняет в герое, дописывать и сюда.
"""
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

import test_class_minute as minute

DRIVER = minute.ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom/PhantomAltsDriver.java"


def nested(text, sig):
    """Вложенный тип целиком."""
    begin = text.index("\t" + sig)
    return text[begin:text.index("\n\t}", begin) + 3]


def shot_stock():
    """В обоих мирах Keep возвращает автозаряд по настоящей таблице пар."""
    stock = DRIVER.with_name("PhantomShotStock.java").read_text(encoding="utf-8")
    kits = (DRIVER.parents[1] / "world/StarterKitItems.java").read_text(encoding="utf-8")
    return ("\nclass PhantomShotStock {\n" + minute.method(stock, "public static int restoreId(") + "\n}\n"
            + kits[kits.index("final class StarterKitItems"):])


def world():
    text = DRIVER.read_text(encoding="utf-8").replace("System.currentTimeMillis()", "Clock.now")
    parts = [nested(text, "private record Keep("), *(minute.method(text, s) for s in ("static void halt(", "static void live(", "static void release(", "private static void remember(") if "\t" + s in text)]
    code = "\n".join(parts).replace("private record Keep", "record Keep").replace("AutoUseSettingsHolder use", "Player use").replace("AutoPlaySettingsHolder play", "Player play")
    remembers = "remember(session.drive, session.hero);" if "remember(" in text else ""
    tune = minute.method(minute.source("PhantomHunterOutfit"), "static void tune(")
    danger = minute.method(minute.source("PhantomHunterOutfit"), "static int potionInDanger(").replace("POTION_HP_DANGER", "65")
    java = minute.world()
    for old, new in (
        ("enum AbnormalType { NONE,", "enum AbnormalType { NONE, TRANSFORM,"),
        ("record Location(int x, int y, int z) {", "record Location(int x, int y, int z) { Location(int x, int y, int z, int heading) { this(x, y, z); }"),
        ("	Skill effect(AbnormalType t, int sec) {", SKILL + "	Skill effect(AbnormalType t, int sec) {"),
        ("static PhantomHunterManager getInstance() { return new PhantomHunterManager(); }", MANAGER + "static PhantomHunterManager getInstance() { return new PhantomHunterManager(); }"),
        # Темп каста и Relax на настоящем сервере проверяет HeroScenes.java.
        ("	static boolean castSkill(", "	static void forgetPace(Player p) {}\n\n	static boolean castSkill("),
        # Автобой держит отмеченные хозяином бафы: пока бафа нет, жмёт его каждые 300 мс, и посреди отхода тоже.
        ("if ((charge != null) && !p.casting && (p.charges < charge.rank) && p.useMagic(charge)) return; }", "if ((charge != null) && !p.casting && !p.attacking() && ((charge.rank > 0) ? (p.charges < charge.rank) : !p.isAffectedBySkill(id)) && p.useMagic(charge)) return; }"),
        ("static int potionInDanger(Player p) { return 0; }", danger + tune + "\n\tstatic void setupCombat(Player p) { p.skills.clear(); p.actions.clear(); if (!caster(p)) p.actions.add(2); p.build(); p.target = null; p.supplyMode(); } static void syncShots(Player p) { p.shots.clear(); p.shots.add(p.mage ? 3949 : 1465); p.sip = PhantomClassCards.potion(p, 50); p.potion = 1539; p.bank = true; }\n"),
        ("boolean formSpot, spare, armed, pair, guest, human;", "boolean formSpot, spare, armed, pair, guest, human;\n" + HERO),
    ):
        assert java.count(old) == 1, old
        java = java.replace(old, new)
    begin = java.index("	public static void main(String[] args)")
    java = java[:begin] + CHECK + java[java.index("\n\t}\n", begin) + 3:]
    # Вызов из пати: думает прежний мозг, а бьёт такт напарника.
    return java + shot_stock() + STUBS.replace("/*DRIVER*/", code).replace("/*REMEMBERS*/", remembers)


REAL = r"""
    /** Рассылке вида соседям нужен мир с базой, а стойка к этому времени уже снята. Любая другая ошибка — ошибка. */
    static void quiet(Runnable action) {
        try { action.run(); }
        catch (Throwable ex) { for (StackTraceElement at : ex.getStackTrace()) { if (at.getMethodName().equals("broadcastUserInfo")) return; } throw ex; }
    }

    static void stance(Player hero, int id) throws Exception {
        final Field active = Player.class.getDeclaredField("_transformation"); active.setAccessible(true);
        final StatSet set = new StatSet(); set.set("id", id); set.set("type", "MODE_CHANGE"); active.set(hero, id == 0 ? null : new Transform(set));
    }

    public static void main(String[] args) {
        int exit = 0;
        try {
            final Player hero = player();
            // ИИ вошёл в инквизитора: стенд и сервер видят это одинаково, хоть getTransformationId и молчит.
            final Keep plain = Keep.of(hero); stance(hero, 316);
            if ((formId(hero) != 316) || (hero.getTransformationId() != 0) || !hero.isInStance() || hero.isTransformed()) throw new AssertionError("форма " + formId(hero));
            quiet(() -> dropForm(hero)); if ((hero.getTransformation() != null) || (formId(hero) != 0)) throw new AssertionError("dropForm стойку не снял");
            stance(hero, 316); quiet(() -> plain.giveBack(hero, false)); if (hero.isInStance()) throw new AssertionError("герой вернулся хозяину инквизитором");
            hero.getAutoPlaySettings().setAutoPotionPercent(30); final Keep keep = Keep.of(hero); hero.getAutoPlaySettings().setAutoPotionPercent(65); hero.getAutoUseSettings().getAutoBuffs().add(1040);
            keep.giveBack(hero, false); if ((hero.getAutoPlaySettings().getAutoPotionPercent() != 30) || !hero.getAutoUseSettings().getAutoBuffs().isEmpty()) throw new AssertionError("настройки");
            System.out.println("стойка снята");
        } catch (Throwable ex) { ex.printStackTrace(); exit = 2; }
        System.exit(exit);
    }
"""

HERO = r"""
	final List<Integer> supplies = new ArrayList<>(List.of(5592)); int potion = 1060, manaItem = 728, manaPercent = 25, options = 4, mode = 3; boolean pickup, shortRange = true, respectful, diet, offline; final Set<Integer> shots = new HashSet<>(Set.of(2509));
	void supplyMode() { mode = 1; shortRange = false; respectful = pickup = true; options = 0; }
	List<Integer> getAutoSupplyItems() { return supplies; } int getAutoPotionItem() { return potion; } void setAutoPotionItem(int id) { potion = id; } int getAutoManaItem() { return bank ? manaItem : 0; } void setAutoManaItem(int id) { bank = id != 0; if (bank) manaItem = id; }
	int getAutoManaPercent() { return manaPercent; } void setAutoManaPercent(int p) { manaPercent = p; } int getOptions() { return options; } void setOptions(int o) { options = o; } int getNextTargetMode() { return mode; } void setNextTargetMode(int m) { mode = m; }
	boolean doPickup() { return pickup; } void setPickup(boolean on) { pickup = on; } boolean isShortRange() { return shortRange; } void setShortRange(boolean on) { shortRange = on; } boolean isRespectfulHunting() { return respectful; } void setRespectfulHunting(boolean on) { respectful = on; }
	Set<Integer> getAutoSoulShot() { return shots; } void addAutoSoulShot(int id) { shots.add(id); } void removeAutoSoulShot(int id) { shots.remove(id); } int spent; Object getItemByItemId(int id) { return id == spent ? null : this; } void sendPacket(Object o) {}
	boolean getDietMode() { return diet; } void setDietMode(boolean on) { diet = on; } boolean isOfflinePlay() { return offline; } void setOfflinePlay(boolean on) { offline = on; } Object getClient() { return this; }
	Player getEffectList() { return this; } void stopMove(Object o) { moving = false; }
	List<BuffInfo> getEffects() { final List<BuffInfo> all = new ArrayList<>(); for (int id : glow) all.add(new BuffInfo(learned.get(id), -1)); if (pain) all.add(new BuffInfo(learned.get(1262), -1)); if (form != 0) all.add(new BuffInfo(stance(), 3600)); return all; }
	/** Умение, которым вошли в эту стойку. */
	Skill stance() { return learned.values().stream().filter(s -> s.stance == form).findFirst().orElseThrow(); }

	/** Всё, что у героя принадлежит хозяину. */
	Map<String, Object> owned()
	{
		final Map<String, Object> all = new LinkedHashMap<>();
		all.put("удары", List.copyOf(skills)); all.put("действия", Set.copyOf(actions)); all.put("автобафы", List.copyOf(buffs)); all.put("припасы", List.copyOf(supplies)); all.put("зелье", potion); all.put("мана-банка", getAutoManaItem());
		all.put("порог зелья", sip); all.put("порог маны", manaPercent); all.put("что делает автобой", options + " " + mode + " " + pickup + " " + shortRange + " " + respectful); all.put("соски", Set.copyOf(shots)); all.put("груз", diet); all.put("офлайн", offline);
		all.put("оружие", weapon.type + " " + armed); all.put("стойка", form); all.put("включённые умения", new TreeSet<>(glow)); all.put("Transfer Pain", pain);
		return all;
	}
"""

SKILL = r"""
	boolean hasEffectType(EffectType t) { return false; }
	/** Номер стойки, в которую вводит. */
	int stance; Skill stance(int form) { stance = form; type = AbnormalType.TRANSFORM; return this; }
	void applyEffects(Player by, Player at) { if (id == 1262) at.pain = true; else at.glow.add(id); }
	void applyEffects(Player by, Player at, boolean instant, int seconds) { at.form = stance; }
"""

MANAGER = r"""
	/** Как в менеджере: герой становится пешкой, бой ему настраивает tune; возврат — остановить, снять карточку, отпустить. */
	boolean adoptGuest(Player p, Object lock) { p.guest = true; PhantomHunterOutfit.tune(p); return true; }
	void releaseGuest(Player p) { if (!p.guest) return; p.auto = false; p.target = null; p.abortAttack(); p.abortCast(); PhantomClassCards.forget(p); p.guest = false; }
	"""

STUBS = r"""
record BuffInfo(Skill getSkill, int getTime) {}
enum EffectType { RELAXING }
class ExAutoSoulShot { ExAutoSoulShot(int id, int on) {} }
class PhantomAltsDriver
{
	static final long PAWN_RETRY = 60000;
	static final class State { long deadSince, pawnAt; boolean died; Keep keep; }
	static final class Session { Player hero; State drive = new State(); Location anchor; Object incoming, lock; int deaths; }
/*DRIVER*/
	/** В пати героя ведёт прежний мозг: настройки запоминает и он, а бьёт такт напарника. */
	static void think(Session session, long now) { /*REMEMBERS*/ }
}
"""

CHECK = r"""
	/** Что ИИ хоть раз менял к минуте возврата: чего он не трогал, то проверка и не проверила. */
	static final Set<String> touched = new TreeSet<>(); static int returned, dead;

	public static void main(String[] args)
	{
		PhantomHuntersConfig.HUNTER_MAGE_RETREAT = true; PhantomHuntersConfig.HUNTER_COMBAT_FIXES = true;
		for (int s = 0; s < SHIFTS.length; s++)
		{
			_shift = s; final String at = "сдвиг " + s + ", ";
			for (int cut = 250; cut < 45000; cut += 1750 + (s * 50))
			{
				now = at + "гладиатор, забрал через " + cut; handover(gladiatorHero(), cut);
				now = at + "маг, забрал через " + cut; handover(mageHero(false), cut);
				now = at + "маг в пати, забрал через " + cut; handover(mageHero(true), cut);
				now = at + "епископ, забрал через " + cut; handover(bishopHero(), cut);
				now = at + "призыватель, забрал через " + cut; handover(summonerHero(false), cut);
				now = at + "призыватель со своим Transfer Pain, забрал через " + cut; handover(summonerHero(true), cut);
				now = at + "кинжал, забрал через " + cut; handover(daggerHero(), cut);
				now = at + "паладин в своей стойке, забрал через " + cut; handover(paladinHero(), cut);
			}
			now = at + "автобафы хозяина"; ownBuffs();
			now = at + "герой со своим питомцем"; ownPet();
			now = at + "моб бьёт питомца"; bittenPet();
			now = at + "заряды кончились под ИИ"; spentShots();
			now = at + "умер под ИИ"; afterDeath();
			now = at + "далёкая жизнь"; farLife();
		}
		now = "сила проверки"; check(dead * 10 < returned, "погибло " + dead + " из " + (dead + returned));
		for (String need : List.of("88 удары", "88 действия", "88 автобафы", "88 порог зелья", "88 мана-банка", "11 порог зелья", "11 в пати порог зелья", "16 стойка", "14 Transfer Pain", "8 включённые умения", "5 стойка", "88 соски", "88 груз", "88 что делает автобой", "88 зелье")) check(touched.contains(need), "ИИ ни разу не менял: " + need + " из " + touched);
		final Map<String, Integer> all = new TreeMap<>(); wrong.forEach(w -> all.merge(w.replaceAll("сдвиг \\d+, ", "").replaceAll("\\d+", "#"), 1, Integer::sum));
		all.forEach((what, times) -> System.out.println(times + " раз: " + what)); wrong.stream().limit(12).forEach(System.out::println);
		if (!wrong.isEmpty()) System.exit(1);
	}

	// ---------- Кого передают ----------

	/** Побит: Sonic Barrier, заряды, свои War Cry и Rage в автобафах. */
	static Player gladiatorHero()
	{
		final Player p = player(88, 80, new Weapon("DUAL", 0), 900, self(8, 900, 0, 5, 0).gives(1).rank(8).blood(4), strike(6, 600, 1900, 3000, 40, 300).charges(2), strike(345, 600, 1500, 0, 5, 220).gives(1).blood(8), self(442, 2000, 900000, 65, 10).charges(5).effect(AbnormalType.INVINCIBILITY, 10), self(78, 1500, 45000, 19, 60), self(176, 1500, 600000, 25, 90), self(300, 0, 0, 0, 0).switched(0));
		p.charges = 8; p.hp = 360; p.buffs.addAll(List.of(78, 176)); p.glow.add(300); p.sip = 30; gang(p, 3, 80, 12); for (Monster m : World.mobs) m.hp = m.max = 2500; return p;
	}

	static Player mageHero(boolean party)
	{
		final Player p = player(11, 32, STAFF, 1500, spell(1220, 2800, 1200, 20, 300, 31), spell(1184, 2100, 2000, 12, 120, 20), spell(1177, 2800, 1200, 9, 150, 14), self(1040, 4000, 6000, 20, 1200));
		p.sip = 30; p.party = party; p.buffs.add(1040); gang(p, 2, 32, 12); if (party) p.target = World.mobs.get(0); return p;
	}

	/** Лёгкое место: ИИ войдёт в инквизитора. Shield в автобафах спал. */
	static Player bishopHero()
	{
		final Player p = player(16, 64, STAFF, 1800, spell(1177, 2800, 1200, 9, 200, 14), self(1520, 5000, 30000, 39, 21600).stance(316), self(1040, 4000, 6000, 20, 1200)); p.formSpot = true; p.buffs.add(1040);
		p.extra.put(1523, spell(1523, 4000, 1000, 50, 560, 64)); p.extra.put(1524, spell(1524, 1500, 2000, 20, 0, 64).effect(AbnormalType.OTHER, 30)); p.extra.put(838, self(838, 5000, 15000, 0, 0));
		World.mobs.clear(); final Random random = new Random(3); for (int i = 0; i < 6; i++) spawn(random, 64, false); return p;
	}

	static Player summonerHero(boolean own)
	{
		final Player p = player(14, 45, STAFF, 1500, spell(1558, 2000, 8000, 40, 400, 45), spell(1220, 2800, 1200, 25, 250, 40), self(1262, 0, 0, 0, 0).switched(0)); p.servitor = new Servitor(p); p.pain = own;
		World.mobs.clear(); final Random random = new Random(3); for (int i = 0; i < 6; i++) spawn(random, 45, false); return p;
	}

	/** Свой переключатель хозяина, о котором карточка знает и который гасит, и свой, о котором молчит. */
	static Player daggerHero()
	{
		final Player p = player(8, 60, new Weapon("DAGGER", 0), 900, strike(30, 40, 1080, 3000, 60, 600).flank(), strike(263, 40, 1080, 3000, 36, 260), self(312, 0, 0, 0, 0).switched(0), self(221, 0, 0, 0, 0).switched(0), self(111, 1000, 900000, 20, 30));
		p.glow.addAll(List.of(312, 221)); p.sip = 45; gang(p, 2, 60, 14); return p;
	}

	/** Хозяин вошёл в Vanguard сам, со своим двуручником. */
	static Player paladinHero()
	{
		final Player p = player(5, 66, SWORD, 1250, self(810, 5000, 30000, 31, 21600).stance(312), strike(984, 40, 1080, 6000, 45, 280)); p.form = 312; p.granted = 0; p.armed = true; p.formSpot = true;
		p.extra.put(816, strike(816, 40, 1080, 4000, 40, 300)); p.extra.put(838, self(838, 5000, 15000, 0, 0)); gang(p, 3, 66, 26); return p;
	}

	// ---------- Передал, подрался, забрал ----------

	static void handover(Player p, int cut)
	{
		final Set<Integer> glow = Set.copyOf(p.glow); PhantomClassCards.forget(p); p.glow.addAll(glow); p.skills.clear(); p.skills.addAll(List.of(5, 1)); p.actions.clear(); p.actions.add(7); // хозяин отметил своё
		final Map<String, Object> before = p.owned(); final PhantomAltsDriver.Session session = new PhantomAltsDriver.Session(); session.hero = p;
		PhantomAltsDriver.live(session, Clock.now); check(p.guest != p.party, "не взялся за героя"); p.hunting = p.auto = !p.party;
		final long end = Clock.now + cut; final boolean[] back = new boolean[1];
		live(p, (cut / 1000) + 4, () ->
		{
			// Темп каста в пати (paceCasts → peel): моб вплотную — сперва отойти.
			if (p.party && !back[0] && (Clock.now % 500 == 0) && (p.target != null) && PhantomMageRetreat.applies(p)) PhantomMageRetreat.act(p, Clock.now);
			if (back[0] || (Clock.now < end)) return;
			back[0] = true; if (p.dead) { dead++; p.hunting = p.auto = false; return; }
			returned++; final Map<String, Object> led = p.owned(); before.forEach((name, value) -> { if (!value.equals(led.get(name))) touched.add(p.classId + (p.party ? " в пати " : " ") + name); });
			PhantomAltsDriver.release(session); p.hunting = p.auto = p.party = false; differs(before, p.owned(), "вернул не как было: ");
		});
		// Сверка, отложенное добивание и темп каста пати уже не его.
		if (!p.dead) differs(before, p.owned(), "изменил уже после возврата: ");
	}

	static void differs(Map<String, Object> before, Map<String, Object> after, String what)
	{
		before.forEach((name, value) -> check(value.equals(after.get(name)), what + name + " " + value + " → " + after.get(name)));
	}

	// ---------- Поодиночке ----------

	/** Shield хозяина спал, а в форме и под неуязвимостью карточка его не даёт: автобой не должен и пробовать, отменённый каст сбивает бег. */
	static void ownBuffs()
	{
		for (boolean healer : new boolean[] {true, false})
		{
			final Player p = healer ? bishopHero() : gladiatorHero(); final PhantomAltsDriver.Session session = new PhantomAltsDriver.Session(); session.hero = p; PhantomAltsDriver.live(session, Clock.now);
			live(p, 40, () -> {}); check(p.vetoed == 0, "класс " + p.classId + ": автобой сбивал сам себя, раз " + p.vetoed); check(p.casts(healer ? 1523 : 442) >= (healer ? 2 : 1), "класс " + p.classId + " до дела не дошёл " + p.names());
		}
	}

	/** Место слуги занято питомцем хозяина: сидит, пока не наберёт маны, а не встаёт каждые полминуты призывать. */
	static void ownPet()
	{
		final Player p = player(12, 45, STAFF, 1500, spell(1220, 2800, 1200, 25, 250, 40), self(1111, 15000, 5000, 60, 0)); p.guest = true; p.pet = new Servitor(p); World.mobs.clear(); p.mp = 60; p.mpSit = 0.6;
		check(PhantomSummoner.summonSkill(p) == null, "зовёт слугу на место питомца"); live(p, 90, () -> {}); check(p.sits.size() == 1, "садился раз: " + p.sits); check(p.casts(1111) == 0, "призывал слугу");
		p.pet = null; check(PhantomSummoner.summonSkill(p) != null, "питомца отпустил, а слугу не зовёт");
	}

	/** Моб перекинулся на бычка, который лечит: добил своего и побитый не садится, а берёт его. */
	static void bittenPet()
	{
		final Player p = player(2, 45, new Weapon("DUAL", 0), 700, strike(6, 600, 1900, 3000, 30, 200)); World.mobs.clear(); p.pet = new Servitor(p); p.pet.px = -80; p.pet.max = p.pet.hp = 90000; p.hp = p.max * 0.5;
		final Monster mine = mob(60), his = mob(-140); mine.hp = 250; mine.blow = 1; his.hp = his.max = 1500; his.blow = 1; mine.hurt(1, p, "gang"); his.victim = p.pet; his.ai.intention = Intention.ATTACK; his.ai.attack = p.pet; his.target = p.pet; his.combatUntil = Clock.now + 90000; p.target = mine;
		final boolean[] stopped = new boolean[1]; live(p, 25, () -> { his.combatUntil = Clock.now + 90000; stopped[0] |= mine.dead && !his.dead && !p.auto; }); check(!stopped[0], "добил своего и встал столбом до такта охотника"); check(mine.dead, "не добил своего"); check(his.hp < his.max, "сел, пока моб добивает его питомца, HP моба " + (int) his.hp); check(p.sits.isEmpty() || his.dead, "сидел при живом мобе");
	}

	/** Умер под ИИ, его подняли: переключатели и стойку сняла смерть, и с возвратом они сами не зажигаются. Остальное — как было. */
	static void spentShots()
	{
		for (int id : List.of(40301, 1463, 2509))
		{
			final Player p = gladiatorHero();
			p.shots.clear();
			p.shots.add(id);
			final PhantomAltsDriver.Keep keep = PhantomAltsDriver.Keep.of(p);
			p.spent = id;
			p.shots.clear();
			p.shots.add(1465);
			keep.giveBack(p, false);
			check(p.shots.equals(id == 2509 ? Set.of() : Set.of(id == 40301 ? 1463 : 40301)), "автозаряд после " + id + ": " + p.shots);
		}
	}

	static void afterDeath()
	{
		for (Player p : List.of(daggerHero(), paladinHero()))
		{
			final PhantomAltsDriver.Session session = new PhantomAltsDriver.Session(); session.hero = p; final int sip = p.sip; PhantomAltsDriver.live(session, Clock.now); live(p, 5, () -> {});
			p.dead = true; p.glow.clear(); p.form = 0; PhantomAltsDriver.live(session, Clock.now); p.dead = false; PhantomAltsDriver.live(session, Clock.now); live(p, 3, () -> {}); PhantomAltsDriver.release(session);
			check(p.glow.isEmpty() && (p.form == 0), "зажёг снятое смертью: " + p.glow + ", стойка " + p.form); check(p.sip == sip, "порог зелья " + p.sip);
		}
	}

	static Monster mob(int x) { final Monster m = new Monster(); m.px = x; m.level = 45; World.mobs.add(m); return m; }

	/** Рядом никого, и он вот-вот уйдёт в далёкую жизнь: в стойку не встаёт, а из надетой выходит, но не посреди боя. Пока лекаря туда не берут, воюет в стойке. */
	static void farLife()
	{
		PhantomFarLife.alone = true;
		try
		{
			Player p = bishopHero(); live(p, 30, () -> {}); check((p.form == 0) && (p.casts(1520) == 0), "встал в стойку, а из неё в далёкую жизнь не берут");
			PhantomFarLife.alone = false; p = bishopHero(); final Player seen = p; live(p, 25, () -> {}); check(p.form == 316, "при зрителе не встал " + p.names()); PhantomFarLife.alone = true; World.mobs.clear(); live(p, 14, () -> {}); check(seen.form == 0, "зритель ушёл, а он в стойке");
			// Далёкая жизнь лекаря ещё не берёт: ждать её без стойки ему нечем.
			PhantomFarLife.ready = false; final Player waits = bishopHero(); live(waits, 25, () -> {}); check((waits.form == 316) && (waits.casts(1523) >= 2), "далёкая жизнь не готова, а он без стойки " + waits.names()); PhantomFarLife.ready = true;
			// Сосед ушёл посреди боя: сперва добить, потом выходить.
			PhantomFarLife.alone = false; final Player busy = bishopHero(); World.mobs.clear(); busy.form = 316; final Monster foe = mob(300); foe.level = 64; foe.hp = foe.max = 9000; foe.blow = 1; foe.turnOn(busy); busy.target = foe; live(busy, 5, () -> {});
			final int before = busy.casts(1523); PhantomFarLife.alone = true; live(busy, 14, () -> {}); check(!foe.dead && (busy.form == 316) && (busy.casts(838) == 0) && (busy.casts(1523) >= (before + 2)), "бросил начатый бой ради далёкой жизни: " + busy.names() + ", у моба " + foe.hp);
			foe.hp = 1; live(busy, 14, () -> {}); check(foe.dead && (busy.form == 0), "добил, а из стойки не вышел");
		}
		finally { PhantomFarLife.alone = false; PhantomFarLife.ready = true; }
	}
"""


@unittest.skipUnless((minute.JAVA / "java.exe").exists() or (minute.JAVA / "java").exists(), "нет JDK")
class HeroHandoverTest(unittest.TestCase):
    def test_everything_comes_back(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Check.java"
            file.write_text(world(), encoding="utf-8")
            done = subprocess.run([str(minute.JAVA / "java"), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)], capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-7000:])

    @unittest.skipUnless((minute.SERVERS / "ct26_highfive/server/libs/GameServer.jar").is_file(), "нет сборки High Five")
    def test_stance_on_the_server(self):
        """Те же formId, dropForm и Keep на настоящих Player и Transform: стенд обязан видеть стойку там же, где сервер."""
        from tests.test_class_stances import JAVA

        server = (minute.SERVERS / "ct26_highfive/server").resolve()
        driver, compat = DRIVER.read_text(encoding="utf-8"), minute.COMPAT.read_text(encoding="utf-8")
        begin = JAVA.index("    public static void main(")
        code = (JAVA[:begin] + REAL + "}\n").replace("/*FORM*/", minute.method(compat, "static int formId(") + "\n" + minute.method(compat, "static void dropForm(") + "\n" + nested(driver, "private record Keep("))
        code = "\n".join(line for line in driver.split("\n") if line.startswith("import ") and "managers.phantom" not in line) + code.replace("import org.l2jmobius.gameserver.entity.actor.Player;\n", "").replace("import java.util.List;\n", "")
        with tempfile.TemporaryDirectory() as tmp:
            for name in ("stats/players/experience.xml", "stats/statBonus.xml", "xsd/experience.xsd", "xsd/statBonus.xsd"):
                file = Path(tmp) / "data" / name
                file.parent.mkdir(exist_ok=True, parents=True)
                file.write_bytes((server / "game/data" / name).read_bytes())
            check = Path(tmp) / "Check.java"
            check.write_text(code + shot_stock(), encoding="utf-8")
            done = subprocess.run([str(minute.JAVA / "java"), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", str(server / "libs/*"), str(check)], cwd=tmp, capture_output=True, encoding="utf-8", errors="replace", timeout=90)
        self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-5000:])
        self.assertIn("стойка снята", done.stdout)

    def test_order_around_the_fight(self):
        """Далёкая пешка до тактики не доходит, а порог зелья из отхода мага снимается раньше, чем вернутся настройки хозяина."""
        manager = minute.source("PhantomHunterManager")
        self.assertRegex(manager, r"\(hunter\.spot != null\) && !PhantomFarLife\.getInstance\(\)\.isFar\(player\) && PhantomTactics\.tick\(player, hunter\.template, now, hunter\.enemyId != 0\)")
        driver = DRIVER.read_text(encoding="utf-8")
        release = minute.method(driver, "static void release(")
        self.assertLess(release.index("PhantomMageRetreat.forget(hero);"), release.index("keep.giveBack(hero, session.drive.died);"))
        self.assertIn("remember(session.drive, hero);", minute.method(driver, "static void think("))
        self.assertEqual(len(re.findall(r"session\.deaths\+\+;\s+state\.died = true;", driver)), driver.count("session.deaths++;"), "смерть считают в двух местах, и умения она снимает в обоих")
        # Всё, что Mobius хранит об автобое, есть в снимке.
        holder = next((minute.SERVERS / "ct26_highfive").glob("L2J_Mobius*/java/org/l2jmobius/gameserver/entity/actor/holders/player/AutoPlaySettingsHolder.java"), None)
        if holder is not None:
            keep = nested(driver, "private record Keep(")
            for setter in re.findall(r"public void (set\w+)\(", holder.read_text(encoding="utf-8")):
                self.assertIn(f"play.{setter}(", keep)


if __name__ == "__main__":
    unittest.main()
