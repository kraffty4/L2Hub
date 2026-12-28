# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Моб за препятствием (раздел 4.83): видно, а прямо не пройти. Одиночка идёт в обход, ведущий пачки берёт другого. Настоящие кусок think(), обход, раздача целей, поводок и привал; геодата — одна стена, автобой — как в Mobius."""
import re
import unittest

try:
    from .test_hunter_market_chat import method, run_java, source
    from .test_party_plan import core as plan
    from .test_party_targets import core
except ImportError:
    from test_hunter_market_chat import method, run_java, source
    from test_party_plan import core as plan
    from test_party_targets import core

MANAGER = source("HunterManager")
THINK = method("HunterManager", "private void think(")


def have(*heads):
    """Методы по заголовкам; которых ещё нет — пропустить: тогда проверка падает на поведении, а не на сборке."""
    return "\n".join(method("HunterManager", head) for head in heads if "\t" + head in MANAGER)


def share():
    """Раздача целей пачки как есть: заглушка, которая сама ставила цель, дважды не показала, что моба за обрывом возвращает именно она."""
    text = source("PartyHunt")
    code = text[text.index("final class PhantomPartyHunt"):].replace("final class PhantomPartyHunt", "static final class PhantomPartyHunt", 1)
    return "\n" + core() + plan() + re.sub(r"(?<![\w.])(Duty|Field|Mate|Monsters)(?=[ .(>])", r"PhantomPartyPlan.\1", code)


def numbers():
    names = "FROZEN_TIME|FROZEN_MOVE|RESTED_HP|DETOUR_\\w+|REFUSED|POCKET|WALK_SPEED|MOVE_STEP|ROUTE_REACH|ROUTE_REPLANS"
    return "\n".join(re.findall(rf"\tprivate static final (?:int|long|double) (?:{names}) = [^;]+;", MANAGER))


class PackApproach(unittest.TestCase):
    def stand(self, check):
        rest = THINK[THINK.index("\t\t// Ведущий пати: кто-то лежит"):THINK.index("\t\t// Ведёт пачку (раздел 4.230)")]
        hunt = THINK[THINK.index("\t\t// Ведёт пачку (раздел 4.230)"):THINK.index("\t\tif (frozen(hunter, player, now))")]
        leash = method("HunterManager", "private void leash(")
        back = leash[leash.index("\t\tif (distance <= (spot.radius * 1.3))"):leash.index("\t\telse if ((hunter.walkBackUntil != 0) && (now > hunter.walkBackUntil))")] + leash[leash.rindex("\t\tif (distance > (spot.radius * 1.3))"):leash.index("\t\tif ((now - hunter.lastActive) > IDLE_ROAM)")]
        route = re.sub(r"\t\tfinal long createdAt.*?\n\t\t}\n", "", method("HunterManager", "private static final class Route"), flags=re.S)
        code = route + have("static void giveRoute(", "static void dropRoute(", "private static boolean waitForGate(", "static boolean runRoute(Player player, Location target)", "private static boolean runRoute(Player player, Location target, Hunter gate)",
                            "private static Monster prey(", "static boolean open(", "private static boolean open(", "private static boolean pressed(", "private static boolean walled(", "private void leads(", "private boolean pocketed(", "private boolean blocked(", "private boolean detours(", "private static void refuse(Hunter hunter, Player player, Monster mob", "private void refuse(Hunter hunter, Player player, Monster mob", "private static double length(",
                            "private static boolean maySearch(") + share()
        fields = "\n".join(re.findall(r"\tprivate static (?:int|long) _(?:detour|refused|pockets)\w*(?: = [^;]+)?;", MANAGER))
        detour = source("Detour")
        detour = detour[detour.index("final class PhantomDetour"):]
        tick = re.search(r"\t\thunter\.around\.tick\(.*;", THINK)[0]
        run_java(self, WORLD.replace("/* числа */", numbers() + "\n" + fields).replace("/* обход */", detour).replace("/* такт */", tick).replace("/* методы */", code)
                 .replace("/* привал */", rest).replace("/* охота */", hunt).replace("/* поводок */", back).replace("/* отдых */", method("HunterManager", "private static boolean rest(")).replace("/* проверка */", check))

    def test_goes_around(self):
        """Одиночка, стена между ним и мобом: обходит и бьёт, а не стоит полминуты."""
        self.stand('''
        final Monster mob = mob(1, 900, 0); alone(mob); live(20); assert lead.hits > 0 : "стоит у стены на " + lead;
        assert starts == 2 : "автобой: пошёл, снят на обход и вернулся один раз, а не " + starts; assert searches == 1 && lines < 25 : searches + " поисков, " + lines + " линий";
        // Прямая открыта — дорогу не ищет и линию считает один раз.
        reset(); alone(mob(2, -900, 0)); live(12); assert lead.hits > 0 && searches == 0 && lines <= 3 : searches + " " + lines;
        // Моб за стеной отошёл, пока он шёл: новая дорога к тому же.
        reset(); final Monster shy = mob(3, 900, 0); alone(shy); live(4); shy.y = 300; live(20); assert lead.hits > 0 : "" + lead;
        // Маг бьёт издалека: его автобой водит сам.
        reset(); lead.caster = true; alone(mob(4, 900, 0)); live(6); assert searches == 0;
        // Дороги нет или она втрое длиннее — другой моб.
        reset(); closed = true; final Monster walled = mob(5, 900, 0), free = mob(6, -500, 0); alone(walled); live(14); assert free.hits() && !walled.hits() && searches == 1 : "стоит на " + lead; reset(); detour = 4000; mob(8, -500, 0); alone(mob(7, 900, 0)); live(14); assert lead.hits > 0 : "обход в 4000 ради моба в 900";
        // Никого больше: на другой спот.
        reset(); closed = true; alone(mob(9, 900, 0)); live(12); assert moves == 1 && worst <= 10 : moves + " " + worst;
        ''')

    def test_attacked_on_the_way(self):
        """Одиночку в обходе укусили, а моб за обрывом по-прежнему виден: стоит и отбивается, а не добегает отрезок. Обидчика целью ему уже поставили — не перебивать."""
        self.stand('''
        wall = 900; alone(mob(1, 900, 0)); live(4); assert hunter.around.mob == 1 && lead.isMoving() : "" + lead; final int y = lead.y;
        final Monster bite = bites(mob(2, lead.x + 40, lead.y), lead); lead.target = bite; world.think(hunter, lead, clock); assert hunter.around.mob == 0 && !lead.isMoving() && lead.target == bite : lead + ", цель " + lead.target;
        live(4); assert bite.hit > 0 && Math.abs(lead.y - y) < 60 : "убежал от обидчика: " + lead;
        // Обидчика ещё не поставили: прежнего за обрывом не держит.
        reset(); wall = 900; final Monster far = mob(3, 900, 0); alone(far); live(4); bites(mob(4, lead.x + 40, lead.y), lead); world.think(hunter, lead, clock); assert lead.target != far && !lead.isMoving() : "" + lead;
        ''')

    def test_nothing_to_run_for(self):
        """Моба обхода добили без него или его посреди обхода взяли в пати: не добегает отрезок к пустому месту, а сразу берёт другого."""
        self.stand('''
        wall = 900; final Monster far = mob(1, 900, 0); alone(far); live(4); assert lead.isMoving(); far.dead = true; final Monster next = mob(2, lead.x - 100, lead.y); world.think(hunter, lead, clock); assert !lead.isMoving() && ROUTES.isEmpty() : "" + lead; live(4); assert next.hits() : "" + lead;
        reset(); wall = 900; alone(mob(3, 900, 0)); live(4); assert lead.isMoving(); mobs.get(3).dead = true; mob(4, lead.x - 100, lead.y); lead.group = new Party(lead, new Player()); lead.auto = true; world.think(hunter, lead, clock); assert !lead.isMoving() && hunter.around.mob == 0 : "" + lead;
        ''')

    def test_leader_is_bitten(self):
        """Ведущему выдан моб за обрывом, напарник занят своим, и тут ведущего кусают: через такт бьёт обидчика, а не стоит у обрыва под ударами."""
        self.stand('''
        final Player mate = mate(0, -100); bites(mob(1, 0, -160), mate); mate.target = mobs.get(1); final Monster cliff = mob(2, 900, 0); live(4);
        final Monster bite = bites(mob(3, lead.x - 60, lead.y), lead); world.think(hunter, lead, clock); assert lead.target == bite : "цель " + name(lead.target); second(); second(); assert bite.hits() && !cliff.hits() : "" + lead; live(6); assert worst <= 10 : worst;
        // Того, за обрывом, забыли и пока бьют других; спустился сам и кусает — отбивается.
        bite.dead = true; mob(4, lead.x - 30, lead.y - 30); cliff.x = lead.x + 50; cliff.y = lead.y; bites(cliff, lead); live(4); assert cliff.hits() : "к мобу под носом больше не подходит: " + name(lead.target);
        ''')

    def test_leader_takes_another(self):
        """Ведущий подбирает доступного за тот же такт. Если все за стеной, пачку с места не уводит."""
        self.stand('''
        mob(1, 500, 0); mob(2, 600, 100); mob(3, 700, -100); final Monster free = mob(4, -900, 0); lead.auto = true; world.think(hunter, lead, clock); assert lead.target == free : name(lead.target); live(8); assert free.hits() && searches == 0 && moves == 0 : "" + lead;
        reset(); for (int i = 0; i < 6; i++) mob(1 + i, 500 + (i * 60), 0); live(12); assert moves == 0 && hunter.around.empty == 0 : "переездов " + moves + ", стоял " + worst; reset(); mob(1, 500, 0); live(12); assert moves == 0 && hunter.around.empty == 0 : "один закрытый: " + moves + " " + worst;
        // Лучник с уступа бьёт его самого, а подойти не к кому: переезда всё равно нет.
        reset(); mate(0, -100); bites(mob(1, 900, 0), lead); live(12); assert moves == 0 && hunter.around.empty == 0 : "под стрелами: " + moves + " " + worst;
        // А есть к кому — бьёт того, и к лучнику его больше не тянет.
        reset(); bites(mob(1, 900, 0), lead); final Monster calm = mob(2, -600, 0); live(20); assert calm.hit > 120 && lead.target == calm && moves == 0 : calm.hit + " " + name(lead.target) + " " + lead;
        // Напарника бьют за стеной, других целей нет. Дольше порога одиночки, короче обычной проверки простоя.
        reset(); final Player ally = mate(0, -100); bites(mob(1, 900, 0), ally); live(20); assert moves == 0 && hunter.around.empty == 0 : "бросил товарища: " + moves;
        // Есть к кому подойти — остаётся.
        reset(); final Player mate = mate(0, -100); bites(mob(1, 900, 0), mate); final Monster near = mob(2, -600, 0); live(14); assert moves == 0 && near.hits() : moves + " " + lead;
        ''')

    def test_fights_of_others(self):
        """Товарищ дерётся с перерывами, а ведущему дан моб за обрывом: минуту между обходом и обрывом не ходит."""
        self.stand('''
        final Player mate = mate(0, -700); mob(1, 900, 0);
        for (int i = 0; i < 5; i++) { final Monster his = bites(mob(10 + i, 0, -760), mate); mate.target = his; live(8); his.dead = true; mate.target = null; live(2); }
        assert moves == 0 && searches <= 1 && hunter.around.empty == 0 && lead.hits > 0 && worst <= 10 : "искал дорогу " + searches + ", стоял " + worst + ", ударов " + lead.hits + ", переездов " + moves + ", " + lead;
        ''')

    def test_forgets_at_once(self):
        """Что бы ни сменилось — спот, пати, сам игрок, место, жизнь, занятие, — про обход забывает всё сразу: моба, срок, дорогу, отказ."""
        self.stand('''
        final List<Runnable> changes = List.of(() -> hunter.spot = new HuntSpot(), () -> { lead.x += 5000; }, () -> lead.dead = true, () -> hunter.phase = Phase.TOWN, () -> hunter.walkBackUntil = clock + 60000, () -> hunter.gatekeeperSpot = new HuntSpot(),
            () -> lead.group = new Party(lead), () -> lead.teleporting = true, () -> clock += 11000, () -> { final Player other = new Player(); other.id = lead.id; other.x = lead.x; other.y = lead.y; lead = other; });
        for (int i = 0; i < changes.size(); i++)
        {
            reset(); alone(mob(1, 900, 0)); live(4); final PhantomDetour a = hunter.around; assert a.mob == 1 && ROUTES.size() == 1 && a.until > 0 && a.lastMob == 1 : i;
            fill(a); changes.get(i).run(); hunter.around.tick(lead, hunter.spot, HUNTS.test(hunter), clock); assert left(a).isEmpty() && ROUTES.isEmpty() : "перемена " + i + ", осталось: " + left(a) + ", дорог " + ROUTES.size();
        }
        // Напали — то же. Ничего не сменилось — всё на месте. Чужую дорогу (к гейткиперу) не трогает.
        reset(); alone(mob(1, 900, 0)); live(4); fill(hunter.around); bites(mob(2, lead.x, lead.y), lead); world.think(hunter, lead, clock); assert hunter.around.until == 0 && hunter.around.mob == 0 && ROUTES.isEmpty();
        reset(); alone(mob(1, 900, 0)); live(4); fill(hunter.around); clock += 2000; hunter.around.tick(lead, hunter.spot, HUNTS.test(hunter), clock); assert hunter.around.mob == 1 && left(hunter.around).size() == fields().size() && ROUTES.size() == 1 : left(hunter.around);
        ROUTES.put(lead.id, new Route(new Location(9000, 9000, 0), List.of(new Location(9000, 9000, 0)))); hunter.around.forget(lead); assert ROUTES.size() == 1 : "забыл дорогу к гейткиперу";
        ''')

    def test_new_spot(self):
        """Пока шёл в обход, его увели на другой спот: к мобу старого не возвращается и дороги к нему не ищет."""
        self.stand('''
        alone(mob(1, 900, 0)); live(4); assert hunter.around.mob == 1; lead.target = null; final HuntSpot next = new HuntSpot(); next.entry = new Location(-900, 0, 0); hunter.spot = next; lead.x = -900; lead.y = 0; lead.to = null; final int before = routes + searches;
        live(8); assert Math.abs(lead.x + 900) < 60 && routes + searches == before && moves == 0 : lead + ", дорог " + (routes + searches - before);
        ''')

    def test_hung_move(self):
        """Ход повис посреди обхода: срок выходит и на ходу, иначе до проверки застывания тик не дошёл бы никогда."""
        self.stand('''
        alone(mob(1, 900, 0)); live(4); assert hunter.around.mob == 1; hung = true; live(60); assert hunter.around.mob == 0 && moves > 0 : "бежит на месте " + lead;
        ''')

    def test_cancelled_circle(self):
        """Удар вокруг себя отменили перед самым кастом, а useMagic ответил «да»: напарник бьёт следующим, а не жмёт отменённый каждый такт."""
        run_java(self, CIRCLE.replace("/* каст */", method("CompanionManager", "private static boolean castSkill(")))

    def test_searches_are_shared(self):
        """Тысяча одиночек разом: дорогу за такт ищут не больше двенадцати, остальные бегут по-старому и ждут очереди."""
        self.stand('''
        closed = true; final List<Player> all = new ArrayList<>(); final List<Hunter> minds = new ArrayList<>();
        for (int i = 0; i < 1000; i++) { final Player one = new Player(); one.group = null; one.target = mob(100 + i, 900, 0); all.add(one); minds.add(new Hunter()); }
        for (int i = 0; i < 1000; i++) world.blocked(minds.get(i), all.get(i), clock); assert searches == 12 : searches; clock += 2000; for (int i = 0; i < 1000; i++) world.blocked(minds.get(i), all.get(i), clock); assert searches == 24 : searches;
        // Такт сервера приходит и на миллисекунду раньше: это всё равно новый такт.
        clock += 1999; for (int i = 0; i < 1000; i++) world.blocked(minds.get(i), all.get(i), clock); assert searches == 36 : searches;
        ''')

    def test_leash_goes_around(self):
        """Ушёл за мобом за край спота и за стену: назад тоже в обход, а не лбом в ту же стену; идущему команду не повторяет."""
        self.stand('''
        lead.x = 900; spot.entry = new Location(-1500, 0, 0); spot.radius = 1000; lead.auto = false; final Monster far = mob(1, 2000, 0);
        for (int i = 0; i < 25; i++) { lead.target = far; world.leash(hunter, lead, clock); second(); second(); } assert Math.hypot(lead.x + 1500, lead.y) <= 1300 : "не вернулся: " + lead; assert routes <= 4 : "перестраивал маршрут на ходу: " + routes;
        // Уходил много раз и с разных сторон: каждый раз дорога новая, а не прежняя с израсходованными перестройками.
        for (int go = 0; go < 6; go++) { lead.to = null; lead.x = 900; lead.y = go * 90; routes = 0; for (int i = 0; i < 25 && Math.hypot(lead.x + 1500, lead.y) > 1300; i++) { lead.target = null; world.leash(hunter, lead, clock); second(); second(); if (i == 2) lead.to = null; }
            assert Math.hypot(lead.x + 1500, lead.y) <= 1300 && routes > 0 : "выход " + go + ": " + lead; lead.to = null; world.leash(hunter, lead, clock); assert ROUTES.isEmpty() : "дорога назад осталась"; }
        ''')

    def test_halt(self):
        """На общем привале ведущий-воин стоит, а не садится и встаёт по кругу. Маг и раненый сидят, пока не отдохнут."""
        self.stand('''
        PhantomPartyMind.halt = true; lead.mp = 40; live(60); assert lead.sat == 0 : "воин садился " + lead.sat;
        reset(); PhantomPartyMind.halt = true; lead.mp = 40; PhantomClassCards.mana = new PhantomClassCards.Mana(0.35, 0.9); live(20); assert lead.sat == 1 && lead.sitting : lead.sat; lead.mp = 95; live(4); assert !lead.sitting && lead.sat == 1;
        reset(); PhantomPartyMind.halt = true; PhantomClassCards.mana = null; lead.hp = 70; live(20); assert lead.sat == 1 && lead.sitting : "раненый " + lead.sat;
        ''')


WORLD = r"""
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.*;
class Location { int x, y, z; Location(int x, int y, int z) { this.x = x; this.y = y; this.z = z; } int getX() { return x; } int getY() { return y; } int getZ() { return z; } }
enum Intention { IDLE, ACTIVE, ATTACK, MOVE_TO } enum Phase { HUNT, TOWN }
class WorldObject extends Location { WorldObject() { super(0, 0, 0); } int id; int getObjectId() { return id; } Player asPlayer() { return null; } double calculateDistance2D(Location o) { return Math.hypot(x - o.x, y - o.y); } }
class PhantomHunterManager { static void dropRoute(Player p, Location at) { Check.dropRoute(p, at); } static boolean open(Player p, Monster m) { return Check.open(p, m); } }
class PhantomRoutes { static void follow(Player p, List<Location> road) { } static void stuck(Player p) { } }
/* обход */
class Creature extends WorldObject { boolean dead; boolean isAlikeDead() { return dead; } }
class NpcTemplate { int getClanHelpRange() { return 0; } }
class Monster extends Creature { boolean fights; WorldObject victim; int hit; boolean hits() { return hit > 0; } boolean isInCombat() { return fights; } int getId() { return 1; } double getCurrentHp() { return 100; } double getMaxHp() { return 100; } int getLevel() { return 70; } boolean isChampion() { return false; } boolean isRaid() { return false; } NpcTemplate getTemplate() { return new NpcTemplate(); } boolean isInMyClan(Monster m) { return false; } }
class Party { final List<Player> all = new ArrayList<>(); Party(Player... who) { for (Player p : who) { all.add(p); p.group = this; } } List<Player> getMembers() { return all; } boolean containsPlayer(Player p) { return all.contains(p); } }
class Player extends WorldObject {
    static int ids = 10000; WorldObject target; boolean auto, sitting, caster, attacking; Player asPlayer() { return this; } boolean isInCombat() { return target != null; } Intention intention = Intention.IDLE; Location to; int hits, sat; double hp = 100, mp = 100; Player() { id = ++ids; }
    WorldObject getTarget() { return target; } void setTarget(WorldObject o) { target = o; } boolean isAutoPlaying() { return auto; } boolean isSitting() { return sitting; } Party group; boolean isInParty() { return group != null; } Party getParty() { return group; } boolean dead, teleporting; boolean isDead() { return dead; } boolean isTeleporting() { return teleporting; } boolean isMoving() { return to != null; } boolean isMovementDisabled() { return false; }
    boolean isAttackingNow() { return attacking; } boolean isCastingNow() { return false; } int getInstanceId() { return 0; } int getPhysicalAttackRange() { return 40; } void setRunning() { } void abortAttack() { attacking = false; } void abortCast() { } void stopMove(Object o) { to = null; } String getName() { return "Ведущий"; } int getLevel() { return 70; }
    double getCurrentHp() { return hp; } double getMaxHp() { return 100; } double getCurrentMp() { return mp; } double getMaxMp() { return 100; } void sitDown() { sitting = true; sat++; to = null; } void standUp() { sitting = false; }
    Player getAI() { return this; } Intention getIntention() { return intention; } void setIntentionActive() { intention = Intention.IDLE; to = null; attacking = false; } void setIntentionIdle() { setIntentionActive(); } void setIntentionMoveTo(Location at) { intention = Intention.MOVE_TO; to = new Location(at.x, at.y, 0); attacking = false; }
    void setIntentionAttack(WorldObject o) { intention = Intention.ATTACK; to = new Location(o.x, o.y, 0); }
    public String toString() { return x + ", " + y + " " + intention + (to == null ? " стоит" : " идёт") + (auto ? ", автобой" : ""); }
}
class GeoEngine { static GeoEngine getInstance() { return new GeoEngine(); } boolean canSeeTarget(Player a, WorldObject b) { return true; } }
class PhantomCompat { static boolean asleep(Monster m) { return false; } /** Стена x=400, от -600 до 600. */ static boolean canMoveToTarget(GeoEngine g, int x, int y, int z, int tx, int ty, int tz, int i) { Check.lines++; return Check.clear(x, y, tx, ty); } }
class PhantomPath { static List<Location> find(int x, int y, int z, int tx, int ty, int tz, int reach, int instance, int nodes) { Check.searches++; return Check.closed ? null : Check.around(x, y, tx, ty); } static List<Location> find(int x, int y, int z, int tx, int ty, int tz, int reach, int instance) { Check.routes++; return Check.around(x, y, tx, ty); } }
class World { static WorldObject findObject(int id) { return Check.mobs.get(id); } @SuppressWarnings("unchecked") static <T> List<T> getVisibleObjectsInRange(WorldObject p, Class<T> c, int r) { return (List<T>) Check.mobs.values().stream().filter(m -> !m.dead && m.calculateDistance2D(p) <= r).toList(); } }
class PhantomPartyConfig { static final boolean PHANTOM_PARTY_TARGETS = true; } class PhantomSpotWeights { static double health(Monster m) { return 1; } }
class PhantomPartyMind { static boolean halt; static boolean holds(Player p, long n) { return halt; } static boolean sits(Player p, Player o, int reach, long n) { return halt && !p.isMoving() && (p.hp < 80 || p.mp < 60); } }
class PhantomClassCards { record Mana(double sit, double stand) { } static Mana mana; static Mana mana(Player p) { return mana; } static boolean enabled() { return true; } static boolean heals(Player p, boolean h, long n) { return false; } static boolean tired(Player p, Mana m) { return p.mp < m.sit() * 100; } static boolean converts(Player p, boolean t) { return false; } static void sit(Player p, boolean h) { p.sitDown(); } }
class PhantomHunterOutfit { static boolean isCaster(Player p) { return p.caster; } static void syncMelee(Player p) { } static WorldObject victimOf(Monster m) { return m.victim; } }
class PhantomCompanionManager { static final int HUNT_LEASH = 1450, HUNT_RUN_LEASH = 700; static PhantomCompanionManager getInstance() { return new PhantomCompanionManager(); } boolean hunts(Player p, Player boss) { return p != boss || p.auto || Check.hunter.around.mob != 0; } boolean leads(Player p) { return false; } static boolean freeFor(Player p, Monster m, int level) { return true; } static boolean inReach(Player p, Monster m, int range) { return p.calculateDistance2D(m) <= range + 20; } static boolean fighting(Monster m) { return m.fights; } }
class PhantomTemplate { }
class AutoPlayTaskManager { static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); } void startAutoPlay(Player p) { p.auto = true; Check.starts++; } void stopAutoPlay(Player p) { p.auto = false; } }
class AutoUseTaskManager { static AutoUseTaskManager getInstance() { return new AutoUseTaskManager(); } void startAutoUseTask(Player p) { } }
class HuntSpot { Location entry = new Location(0, 0, 0); int radius = 5000; String name = "Лес"; }
class Hunter { HuntSpot spot = Check.spot, gatekeeperSpot; Phase phase = Phase.HUNT; long lastActive, walkBackUntil, frozenAvoidUntil, gatekeeperUntil; int frozenMob, roams, walkFails; long walkRetryAt, leapSince; boolean leftTown, leapPays; final PhantomDetour around = new PhantomDetour(); }
class Check {
    static final Logger LOGGER = Logger.getLogger("t"); static final long TICK = 2000;
/* числа */
    static final HuntSpot spot = new HuntSpot(); static final Map<Integer, Monster> mobs = new HashMap<>(); static Player lead; static Hunter hunter; static final Check world = new Check(); static long clock = 1_800_000_000_000L; static int lines, searches, starts, moves, routes; static boolean closed, hung; static int detour, wall = 600, lastX, lastY, lastHits, lastMoves; /** Дольше всего стоял, не ударив и не сдвинувшись, секунд. */ static long worst, stood;
    static final java.util.function.Predicate<Hunter> HUNTS = hunter -> (hunter.phase == Phase.HUNT) && (hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null);
    static boolean clear(int x, int y, int tx, int ty) { if ((x < 400) == (tx < 400)) return true; final double at = y + (ty - y) * (400.0 - x) / (tx - x); return Math.abs(at) > wall; }
    static List<Location> around(int x, int y, int tx, int ty) { if (clear(x, y, tx, ty)) return List.of(new Location(tx, ty, 0)); final int far = wall + 100 + detour / 2; return List.of(new Location(x < 400 ? 300 : 500, far, 0), new Location(x < 400 ? 500 : 300, far, 0), new Location(tx, ty, 0)); }
    /** Поля обхода; с подчёркивания — к чему он относится. Новое поле попадёт сюда само. */
    static List<java.lang.reflect.Field> fields() { return Arrays.stream(PhantomDetour.class.getDeclaredFields()).filter(f -> !f.isSynthetic() && !f.getName().startsWith("_") && !java.lang.reflect.Modifier.isStatic(f.getModifiers())).peek(f -> f.setAccessible(true)).toList(); }
    static void fill(PhantomDetour a) { try { for (var f : fields()) { if (f.getType() == int.class && f.getInt(a) == 0) f.setInt(a, 7); else if (f.getType() == long.class && f.getLong(a) == 0) f.setLong(a, 7); } } catch (ReflectiveOperationException e) { throw new AssertionError(e); } }
    static List<String> left(PhantomDetour a) { try { final List<String> left = new ArrayList<>(); for (var f : fields()) { final Object v = f.get(a); if (v != null && !(v instanceof Number n && n.longValue() == 0) && !Boolean.FALSE.equals(v)) left.add(f.getName()); } return left; } catch (ReflectiveOperationException e) { throw new AssertionError(e); } }
    static Monster mob(int id, int x, int y) { final Monster m = new Monster(); m.id = id; m.x = x; m.y = y; mobs.put(id, m); return m; }
    /** Один, и этот моб уже выбран: автобой сам берёт только тех, к кому прямо. */
    static void alone(Monster at) { lead.group = null; lead.target = at; }
    static Monster bites(Monster m, Player who) { m.fights = true; m.victim = who; return m; } static String name(WorldObject o) { return o == null ? "никто" : "моб " + o.id; }
    static Player mate(int x, int y) { final Player m = new Player(); m.x = x; m.y = y; m.group = lead.group; lead.group.all.add(m); return m; }
    static class PhantomPartyRoster { static List<PhantomPartyPlan.Mate> near(Player p, long now) { return p.group.all.stream().map(m -> new PhantomPartyPlan.Mate(m.id, PhantomPartyPlan.Kind.WARRIOR, 70, false, true, false, false, false, false, false, false)).toList(); } }
    static void reset() { lead = new Player(); new Party(lead); hunter = new Hunter(); mobs.clear(); worst = 0; stood = clock + 60000; PhantomPartyMind.halt = false; PhantomClassCards.mana = null; lines = searches = starts = moves = routes = detour = 0; wall = 600; closed = hung = false; ROUTES.clear(); clock += 60000; }
    /** Секунда мира: ход по прямой до стены и автобой раз в 700 мс. С живой целью он посылает в атаку стоящего, без неё берёт ближнего, к кому прямо. */
    static void second() { for (int i = 0; i < 10; i++) { clock += 100; step(lead); if (lead.auto && !lead.sitting && clock % 700 < 100) {
        if (lead.target instanceof Monster m && !m.dead) { if (!lead.isMoving() && !lead.attacking) lead.setIntentionAttack(m); }
        else { lead.attacking = false; lead.target = lead.caster ? null : mobs.values().stream().filter(m -> !m.dead && clear(lead.x, lead.y, m.x, m.y)).min(Comparator.comparingDouble(lead::calculateDistance2D)).orElse(null); if (lead.target != null) lead.setIntentionAttack(lead.target); } }
        if (lead.x != lastX || lead.y != lastY || lead.hits != lastHits || moves != lastMoves) { stood = clock; lastX = lead.x; lastY = lead.y; lastHits = lead.hits; lastMoves = moves; } worst = Math.max(worst, (clock - stood) / 1000); } }
    static void step(Player p) {
        if (hung && p.to != null) return;
        if (p.intention == Intention.ATTACK && p.target instanceof Monster m && !m.dead && p.calculateDistance2D(m) <= 60) { p.to = null; p.attacking = true; p.hits++; m.hit++; return; }
        if (p.to == null) return; final double left = Math.hypot(p.to.x - p.x, p.to.y - p.y); final double go = Math.min(20, left); final int nx = (int) Math.round(p.x + (p.to.x - p.x) * go / Math.max(1, left)), ny = (int) Math.round(p.y + (p.to.y - p.y) * go / Math.max(1, left));
        if (!clear(p.x, p.y, nx, ny)) { p.to = null; if (p.intention == Intention.MOVE_TO) p.intention = Intention.IDLE; return; } p.x = nx; p.y = ny; if (left <= 20) { p.to = null; }
    }
    static final Map<Integer, Route> ROUTES = new HashMap<>(); static class GATE_QUEUE { static boolean allow(int id) { return true; } }
    static List<Location> findRoute(Player p, Location to, Hunter gate) { return PhantomPath.find(p.x, p.y, 0, to.x, to.y, 0, 0, 0); }
    static void runTo(Player p, Location to) { p.setIntentionMoveTo(to); } static void walkStep(Hunter h, Player p, HuntSpot s, double d) { } static void arrived(Hunter h, Player p, HuntSpot s, long n) { }
    static void stop(Player p) { p.auto = false; p.target = null; p.attacking = false; } void goToSpot(Hunter h, Player p, HuntSpot s) { moves++; }
    static boolean partyAttacked(Player p) { return mobs.values().stream().anyMatch(m -> m.fights && !m.dead); } static boolean inDanger(Player p) { return mobs.values().stream().anyMatch(m -> m.fights && m.victim == p); } static double restHp(Player p, PhantomTemplate t) { return 0.45; }
/* методы */
/* отдых */
    void leash(Hunter hunter, Player player, long now) { final HuntSpot spot = hunter.spot; final double distance = player.calculateDistance2D(spot.entry);
/* поводок */
    }
    void think(Hunter hunter, Player player, long now) {
/* такт */
        if (rest(player, null)) return;
/* привал */
/* охота */
    }
    static void live(int seconds) { for (int i = 0; i < seconds; i += 2) { world.think(hunter, lead, clock); second(); second(); } }
    public static void main(String[] args) { LOGGER.setLevel(Level.OFF); reset(); starts = 0;
/* проверка */
    }
}
"""

CIRCLE = r"""
enum Intention { IDLE, ACTIVE, ATTACK, CAST }
class Creature { boolean isPlayable() { return false; } }
class Skill { final int id, shape; Skill(int id, int shape) { this.id = id; this.shape = shape; } int getMpInitialConsume() { return 0; } int getMpConsume() { return 1; } int getCastRange() { return shape == 0 ? 40 : -1; } boolean checkCondition(Player p, Creature c, boolean b) { return true; } }
class Player extends Creature { Intention intention = Intention.ATTACK; boolean casting; Creature target; String getName() { return "Пешка"; } Skill getKnownSkill(int id) { return new Skill(id, id == 48 ? 1 : id == 9 ? 3 : 0); } boolean isSkillDisabled(Skill s) { return Check.instant && Check.pressed.contains(s.id); } double getCurrentMp() { return 100; } void setRunning() { } Creature getTarget() { return target; } void setTarget(Creature c) { target = c; }
    Player getAutoUseSettings() { return this; } List<Integer> getAutoSkills() { return Check.queue; } boolean isCastingNow() { return casting; } Player getAI() { return this; } Intention getIntention() { return intention; } }
class PersonalRoles { static boolean savesMana(Player p) { return false; } } class PhantomTemplate { Object getProfession() { return null; } } class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String n) { return null; } }
class GeoEngine { static GeoEngine getInstance() { return new GeoEngine(); } boolean canSeeTarget(Player a, Creature b) { return true; } } class PhantomStyle { static List<Integer> attacks(Player p, List<Integer> all) { return all; } }
class PhantomClassCards { static List<Integer> full(Player p) { return Check.queue; } static boolean may(Player p, Skill s, Creature c) { return true; } } class ProfessionDebuffs { static void started(Player p, Skill s, Creature c, long n) { } }
class PhantomCompat { static int professionSkillId(Player p, int id) { return id; } static boolean professionAttackReady(Player p, Skill s, Creature c) { return true; }
    static boolean useMagic(Player p, Skill s, boolean force, boolean stay) { Check.pressed.add(s.id); if (Check.instant || Check.refused.contains(s.id)) { p.casting = false; p.intention = Intention.IDLE; /* так у игрока отвечает setIntentionActive */ } else if (Check.queued) { p.intention = Intention.ATTACK; } else { p.casting = true; p.intention = Intention.CAST; } return true; } }
class Check {
    static List<Integer> queue; static Set<Integer> refused = Set.of(); static final List<Integer> pressed = new ArrayList<>(); static boolean queued, instant;
    static boolean inCastRange(Player p, Skill s, Creature c) { return true; }
/* каст */
    static boolean cast(int... ids) { queue = Arrays.stream(ids).boxed().toList(); pressed.clear(); return castSkill(new Player(), new Creature()); }
    public static void main(String[] args) {
        assert cast(48, 1) && pressed.equals(List.of(48)) : "разрешённый круг: " + pressed;
        refused = Set.of(48, 9); assert cast(48, 1) && pressed.equals(List.of(48, 1)) : "отменили круг, а он стоит: " + pressed; assert cast(9, 1) && pressed.equals(List.of(9, 1)) : pressed;
        assert !cast(48) : "отменили единственный удар — бьёт оружием";
        // Мгновенный удар кончился раньше, чем спросили: откат уже идёт, это не отказ.
        instant = true; assert cast(48, 1) && pressed.equals(List.of(48)) : pressed; instant = false;
        // Удар по цели идёт прежним путём; лучнику сервер ставит каст в очередь после выстрела — это не отказ.
        refused = Set.of(1); assert cast(1, 2) && pressed.equals(List.of(1)) : pressed; refused = Set.of(); queued = true; assert cast(48, 1) && pressed.equals(List.of(48)) : pressed;
    }
}
"""


if __name__ == "__main__":
    unittest.main()
