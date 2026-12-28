# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пешки с ПК-нравом, честный красный и ответ мира (раздел 4.246): решения чистыми классами, обвязка на заглушках, взнос казны — на базе в памяти с обрывом на каждом шаге."""
import json
from pathlib import Path
import re
import sys
import unittest

try:
    from .test_escrow import ENGINE, IMPORTS, WORLD, body, money, nested
    from .test_hunter_market_chat import ROOT, method, run_java, source
except ImportError:
    from test_escrow import ENGINE, IMPORTS, WORLD, body, money, nested
    from test_hunter_market_chat import ROOT, method, run_java, source

H5 = "ct26_highfive"
HEAD = "import java.util.concurrent.*;\nimport java.util.function.*;\nimport java.util.stream.*;\n"


def models():
    return body(source("RedModel")) + body(source("PkModel"))


def nature():
    src = nested(body(source("PkNature")), "PhantomPkModel", "Killer", "Motive", "Past", "Reason", "Victim")
    return src.replace("private PhantomPkNature()", "PhantomPkNature()")


class PkNatureTest(unittest.TestCase):
    def test_red_rules(self):
        run_java(self, RED_RULES + models())

    def test_pk_rules(self):
        run_java(self, PK_RULES + models() + body(source("BountyModel")))

    def test_sorties(self):
        run_java(self, HEAD + SORTIES + PEOPLE + nature() + models())

    def test_announced(self):
        """До удара тик нападающего и жертвы не доходит до их собственных дел; смерть, осада и зов живого — раньше него."""
        run_java(self, HEAD + ANNOUNCED.replace("// CODE", method("HunterManager", "private boolean announced(").replace("\tprivate ", "\t")))
        think = method("HunterManager", "private void think(")
        at = think.index("if (!red && announced(hunter, player, now))")
        for before in ("PhantomClanInvite.getInstance().process(", "PhantomSiege.getInstance().drive(", "PhantomMeetings.getInstance().drive(", "partyAsk(hunter, player, now)", "died(hunter, player, now)", "if (red(hunter, player, now))"):
            self.assertLess(think.index(before), at, before)
        for after in ("PhantomProfessionQuest.tick(", "PhantomFishing.drive(player, (hunter.phase", "PhantomRaid.getInstance().drive(", "PhantomRift.getInstance().drive(", "PhantomKamaloka.getInstance().drive(", "PhantomQuestTogether.alone(", '"inventory pressure"', '"bag before departure"', "earned(hunter, player, now)",
                      "goToSpot(hunter, player, null)", "walkTo(hunter, player, near)", "PhantomNeighbors.getInstance().tick(", "PhantomSpotDispute.getInstance().tick(", "yieldNow(", "PhantomHunterParty.getInstance().tick(", "packToTown(", "quest(hunter, player, now)", "cautiousRetreat(", "strategy(hunter, player, now)", "townReason(", "PhantomFarLife.getInstance().tick(", "rest(player, hunter.template)", "leash("):
            self.assertGreater(think.index(after), at, after)
        # Другие их не зовут: общий отбор знает о придержке, а само нападение спрашивает без неё.
        for head in ("static boolean leavesSoon(", "private boolean freeForGroup(", "public boolean isHunting("):
            self.assertIn("PhantomPkNature.getInstance().holds(player, ", method("HunterManager", head), head)
        for head in ("static boolean awaited(", "boolean hunts("):
            self.assertNotIn("holds", method("HunterManager", head), head)
        self.assertIn("!hunts(player)", method("HunterManager", "boolean startPk("))

    def test_force_attack(self):
        """Настоящий PhantomForceAttack: чем бить белого — скилл, подойти, ждать, оружие; площадь без прохожих; слуга."""
        run_java(self, HEAD + FORCE + body(source("ForceAttack")))
        strike = method("HunterManager", "private static void strike(")
        self.assertRegex(strike, r"if \(!PhantomForceAttack\.strike\(player, victim\)\)\s*\{\s*player\.getAI\(\)\.setIntentionAttack\(victim\);")

    def test_selftest_attempts(self):
        """Самопроверка PKNATURE: попытка сорвалась — следующая, с новыми людьми; прежние отпущены, в итоге строки только последней."""
        test = source("PkNatureTest")
        code = "\n".join(method("PkNatureTest", head) for head in ("private void note(", "private boolean kills(")).replace("\tprivate ", "\t")
        tries = re.search(r"TRIES = \d+;", test)[0]
        run_java(self, HEAD + ATTEMPTS.replace("// CODE", "static final int " + tries + "\n" + code))
        hunt = method("PkNatureTest", "private boolean hunt(")
        self.assertLess(hunt.index("stopAutoUseTask(victim)"), hunt.index("victim.setCurrentHp(1)"))
        self.assertIn("freeze(_victim)", method("PkNatureTest", "private void take("))
        # Замерший не бегает и от настоящего нападающего.
        flee = method("Pk", "private static void flee(")
        self.assertRegex(flee, r"frozen\(hunter\)\)\s*\{\s*return;")
        self.assertLess(flee.index("frozen(hunter)"), flee.index("abortAttack"))

    def test_red_pawn(self):
        """Настоящий PhantomRed: кто красный, от кого уходит, когда отбивается."""
        run_java(self, HEAD + WATCH + PEOPLE + nested(body(source("Red")), "PhantomRedModel", "Foe").replace("private PhantomRed()", "PhantomRed()") + models())

    def test_red_tick(self):
        """Тик красного в менеджере: из города прочь, место тихое и пешком, пати пешек распущена, смерть — сразу на спот."""
        heads = ("private boolean red(", "void redLeaves(", "private static void forgetRoad(", "private boolean redPlace(", "private static void redBroken(", "private boolean redStay(", "private static void redTo(", "private void goToSpot(", "private static void leap(")
        code = "\n".join(method("HunterManager", head) for head in heads).replace("\tprivate ", "\t")
        died = method("HunterManager", "private void died(")
        gate = method("HunterManager", "private static void toGatekeeper(")
        code += "\n" + gate[:gate.index("\t\tfinal Npc gatekeeper")].replace("\tprivate ", "\t") + "\t\tthrow new AssertionError(\"красный у гейткипера\");\n\t}\n"
        code += "\n\tvoid getsUp(Hunter hunter,Player player,long now){final Location town=new Location(0,0);" + died[died.index("\t\tplayer.teleToLocation(town, true);"):]
        roads = body(source("RedRoads"))
        run_java(self, HEAD + TICK.replace("// CODE", code) + roads + models())

    def test_roads(self):
        """Куда идти: своё место ногами и перегонами, потом послабее, платное — только если ногами некуда."""
        run_java(self, HEAD + ROADS + body(source("RedRoads")) + models())

    def test_hits(self):
        """Удар по площади, ответная драка с живым и осада: настоящие onDamaged и fight."""
        code = (method("HunterManager", "private void onDamaged(") + method("HunterManager", "private boolean fight(") + method("HunterManager", "private static void endFight(")).replace("\tprivate ", "\t").replace("System.currentTimeMillis()", "now")
        run_java(self, HEAD + HITS.replace("// CODE", code) + models())

    def test_shop_answers(self):
        """Патч 0745: у торговца без своей страницы отказа — общая, у открытого окна — сообщение; обе строки с английским."""
        patch = (ROOT / "patches/ct26_highfive/0745-karma-shop-answer.patch").read_text("utf-8")
        added = "\n".join(line[1:] for line in patch.splitlines() if line.startswith("+") and not line.startswith("+++"))
        self.assertIn('getTemplate().isType("Merchant") || getTemplate().isType("Fisherman")', added)
        self.assertIn("insertObjectIdAndShowChatWindow(player,", added)
        lines = re.findall(r'PhantomText\.tr\("([^"]+)"', added)
        self.assertEqual(len(lines), 3)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', source("Text"))
        self.assertEqual(patch.count("player.sendMessage("), 2)

    def test_think_order(self):
        """Красный не доходит до городских поводов: каждая ветка тика, что ведёт в город или к гейткиперу, закрыта."""
        think = method("HunterManager", "private void think(")
        self.assertLess(think.index("if (red(hunter, player, now))"), think.index("PhantomProfessionQuest.tick("))
        for line in ("if (!red && !hunter.guest && PhantomProfessionQuest.tick(", "&& (hunter.enemyId == 0) && !red && !(PhantomFishing.busy", "if (!red && (hunter.enemyId == 0) && ((now - hunter.lastTown) >= TOWN_COOLDOWN)", "if (!red && ((now - hunter.lastTown) >= TOWN_COOLDOWN) && PhantomHunterLoot.pressured(player)",
                     "if (!red && ((hunter.spot == null) ||", "if (!red && PhantomPackTown.handles(player) && packToTown(", "if (!red && quest(hunter, player, now))", "if (!red && cautiousRetreat(", "final String reason = red || PhantomSupportCalls.getInstance().waits(player, now) || PhantomPackTown.handles(player) ? null : townReason("):
            self.assertIn(line, think)
        manager = source("HunterManager")
        for head in ("static boolean awaited(", "boolean canAnswer(", "private boolean freeForGroup(", "boolean hunts(", "String clanInviteRefusal(", "private synchronized List<Hunter> lfm("):
            self.assertIn("PhantomRed.is(player)", method("HunterManager", head), head)
        self.assertIn("PhantomRed.is(phantom)", method("CompanionManager", "public synchronized void onInvited("))
        self.assertIn("PhantomRed.is(hunter)", source("SupportCalls"))
        self.assertIn("!PhantomRed.is(mate)", source("ClanFate"))
        self.assertIn("PhantomSupport.freeBuffs() && (hunter.red == 0)", manager)
        # Кровь за кровь — по ключу.
        self.assertRegex(source("Pk"), r"if \(!pk\.isCursedWeaponEquipped\(\)\)\s*\{\s*PhantomPkOutcry\.getInstance\(\)\.seen\(pk, around, now\);")
        self.assertRegex(source("Pk"), r"if \(PhantomHuntersConfig\.HUNTER_REVENGE\)\s*\{\s*revenge\(onSpots, now\);")

    def test_meeting_moves(self):
        code = method("Meetings", "private void postpone(")
        run_java(self, HEAD + MEETING.replace("// CODE", code) + models())

    def test_outcry(self):
        run_java(self, HEAD + OUTCRY + PEOPLE + body(source("PkOutcry")).replace("private PhantomPkOutcry()", "PhantomPkOutcry()"))

    def test_treasury_every_break(self):
        ledger = body(source("ClanLedger", H5)).replace("ItemContainer", "Store")
        run_java(self, IMPORTS + TREASURY + ENGINE + WORLD.replace("boolean isStackable(){return id<5000;}boolean equipped;", "boolean isStackable(){return id<5000;}void updateDatabase(boolean force){Db.set(\"items\",\"object_id\",objectId,\"count\",n);}boolean changeCount(ItemProcessType t,long d,Object a,Object b){n+=d;return true;}boolean equipped;", 1).replace("static final long MAX_ADENA=100000;", "static final long MAX_ADENA=100000;static final int ADENA_ID=57;", 1)
                 + "class PhantomText{static String tr(String s){return s;}}\n" + money() + ledger)

    def test_settings(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for line in ("HunterRevenge = True", "HunterPkShare = 0", "HunterPkMax = 3", "HunterPkGapHours = 12", "HunterPkVictimLevel = 20", "HunterPkPlayers = False", "HunterPkOutcry = False"):
            self.assertIn(f"\n{line}\n", ini)
            self.assertIn(f'"{line.split()[0]}", {line.split()[-1].lower()})', config)
        own = json.loads((ROOT / f"phantoms/{H5}/config.json").read_text(encoding="utf8"))["configs"]["game/config/Custom/PhantomHunters.ini"]
        self.assertEqual({k: v for k, v in own.items() if k.startswith("HunterPk") or k == "HunterRevenge"}, {"HunterPkOutcry": "True"}, "доля ПК у автора и друзей — ноль")
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        page = next(p for p in table["pages"] if p["id"] == "hunters")
        sub = next(s for s in page["subs"] if "pkplayers" in s.get("ids", []))
        self.assertEqual(sub["ids"], ["pkplayers", "pkoutcry", "revenge"])
        self.assertEqual([k[0] for k in sub["keys"]], ["HunterPkShare", "HunterPkMax", "HunterPkGapHours", "HunterPkVictimLevel"])
        for sid in sub["ids"]:
            switch, = [s for s in table["switches"] if s["id"] == sid]
            self.assertEqual((switch["bulk"], switch["chronicles"]), (False, [H5]), sid)

    def test_lines_have_english(self):
        speech = source("Speech")
        for name, count in (("PkNature", 6), ("Red", 2), ("PkOutcry", 1)):
            src = source(name)
            rows = [row for row in src.splitlines() if "_LINES = {" in row]
            self.assertGreaterEqual(len(rows), count, name)
            for line in [part for row in rows for part in row.split('"')[1::2]] + re.findall(r'hunterSay\(\w+, "([^"]+)"', src) + re.findall(r'PhantomSpeech\.format\("([^"]+)"', src):
                self.assertIn(f'EN.put("{line}"', speech)

    @unittest.skipUnless((ROOT / "docs/PHANTOMS.md").is_file(), "внутренний документ: в публичной копии его нет")
    def test_nobody_else_is_named(self):
        """О персонаже со своими правилами новое не рассказывает: ни словами, ни настройками."""
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        texts = [json.dumps([s for s in table["switches"] if s["id"] in ("pkplayers", "pkoutcry", "revenge")], ensure_ascii=False), (ROOT / "launcher/l2hub/world_temper.py").read_text(encoding="utf8")]
        texts += [source(name) for name in ("Red", "RedModel", "PkModel", "PkNature", "PkOutcry", "PkNatureTest")]
        phantoms = (ROOT / "docs/PHANTOMS.md").read_text(encoding="utf8")
        self.assertIn("\n## 4.246.", phantoms)
        texts.append(phantoms[phantoms.index("\n## 4.246."):].split("\n## ")[1])
        for text in texts:
            self.assertNotRegex(text, r"(?i)танатос|thanatos")


RED_RULES = r"""
class Check {
    static PhantomRedModel.Place place(int people,double far,int below){return new PhantomRedModel.Place(people,far,below);}
    static List<PhantomRedModel.Foe> foes(int... gaps){final List<PhantomRedModel.Foe> l=new ArrayList<>();for(int g:gaps)l.add(new PhantomRedModel.Foe(g));return l;}
    public static void main(String[] args){
        // Сначала — где меньше людей, потом ближе; мобы на много ниже — как лишняя дорога.
        assert PhantomRedModel.quiet(List.of())==-1&&PhantomRedModel.quiet(List.of(place(2,100,0),place(0,9000,0),place(0,4000,0)))==2;
        assert PhantomRedModel.quiet(List.of(place(0,4000,8),place(0,6000,2)))==1&&PhantomRedModel.quiet(List.of(place(0,4000,3),place(0,4500,0)))==0;
        // Один равный — не повод бежать; сильный, двое или раненый сам — повод.
        assert !PhantomRedModel.leaves(1,foes())&&!PhantomRedModel.leaves(1,foes(2))&&PhantomRedModel.leaves(1,foes(3))&&PhantomRedModel.leaves(1,foes(-3,-3))&&PhantomRedModel.leaves(0.4,foes(-3))&&!PhantomRedModel.leaves(0.4,foes());
        // Отбивается от одного равного; пятый убитый — последний, если нападающий белый, а рисковому всё равно.
        assert PhantomRedModel.stands(2,1,1,false,false,false)&&!PhantomRedModel.stands(3,1,1,false,false,false)&&!PhantomRedModel.stands(0,0.4,1,false,false,false)&&!PhantomRedModel.stands(0,1,2,false,false,false);
        assert !PhantomRedModel.stands(0,1,1,true,false,false)&&PhantomRedModel.stands(0,1,1,true,true,false)&&PhantomRedModel.stands(0,1,1,true,false,true);
        // Предел — от настройки сервера: при шести — пять убитых, при трёх (злой дроп) — два; ноль и один не значат «никогда».
        assert !PhantomRedModel.last(4,6)&&PhantomRedModel.last(5,6)&&!PhantomRedModel.last(1,3)&&PhantomRedModel.last(2,3)&&!PhantomRedModel.last(0,0)&&PhantomRedModel.last(1,1);
        // Час на двадцатом, десять минут на семьдесят шестом, по дороге меньше; карма вдвое — время вдвое.
        assert PhantomRedModel.wash(20,720)==53*60000L&&PhantomRedModel.wash(76,720)==600000&&PhantomRedModel.wash(85,1440)==1200000&&PhantomRedModel.wash(40,0)==0;
        long last=Long.MAX_VALUE;for(int level=1;level<=85;level++){final long time=PhantomRedModel.wash(level,720);assert time<=last&&time>=600000:level;last=time;}
        // Перенос: не раньше, чем отмоется, с запасом и до ровных десяти минут; назад — никогда.
        assert PhantomRedModel.later(0,1000,0)==1200000&&PhantomRedModel.later(0,600000,600000)==1800000&&PhantomRedModel.later(99999999,1000,0)==99999999;
        for(String s:List.of("чё красный?","ты чего красный","а почему ты красная?","откуда карма","за что карма","why are you red?"))assert PhantomRedModel.asks(s):s;
        for(String s:List.of("го в пати","красный свиток продам","где пк","привет","")) assert !PhantomRedModel.asks(s):s;
        assert !PhantomRedModel.asks(null)&&!PhantomRedModel.asks("чё красный"+" и так далее".repeat(9));
    }
}
"""

PK_RULES = r"""
class Check {
    static PhantomPkModel.Killer me=new PhantomPkModel.Killer(50,1,false,false,false,false);
    static PhantomPkModel.Victim prey(int level,double hp,int party){return new PhantomPkModel.Victim(level,hp,false,party,false,false,false,false,false,false,0,0,Long.MAX_VALUE);}
    static PhantomPkModel.Victim living(boolean sitting,long entered,long idle,long hit){return new PhantomPkModel.Victim(50,1,true,1,false,false,false,false,false,sitting,entered,idle,hit);}
    static String no(PhantomPkModel.Victim v){return PhantomPkModel.refusal(me,v,20,false);}
    static String play(PhantomPkModel.Victim v){return PhantomPkModel.refusal(me,v,20,true);}
    public static void main(String[] args){
        // Отбор постоянный, растёт вместе с долей и не берёт мирных.
        final double hot=PhantomPkModel.weight(1.5,1.5,false),plain=PhantomPkModel.weight(1,1,false);
        assert hot>10*plain&&PhantomPkModel.weight(1.5,1.5,true)==0&&PhantomPkModel.weight(0.5,1.5,false)==0;
        int three=0,ten=0,hots=0;
        for(int i=0;i<20000;i++){
            final String name="Pawn"+i;final boolean a=PhantomPkModel.born(name,plain,3),b=PhantomPkModel.born(name,plain,10);
            assert !a||b:"при большей доле никто не выпадает";assert a==PhantomPkModel.born(name.toUpperCase(),plain,3)&&!PhantomPkModel.born(name,hot,0);
            three+=a?1:0;ten+=b?1:0;hots+=PhantomPkModel.born(name,hot,3)?1:0;
        }
        assert Math.abs(three-420)<90&&Math.abs(ten-1400)<160&&hots>9000:three+" "+ten+" "+hots;
        // Предел: всего и один на десять уровней.
        assert PhantomPkModel.room(List.of(),45,3)&&!PhantomPkModel.room(List.of(41),45,3)&&PhantomPkModel.room(List.of(39,51),45,3)&&!PhantomPkModel.room(List.of(10,20,30),45,3);
        // Сам: занят, не там, ранен, пять за спиной.
        assert PhantomPkModel.refusal(me)==null&&PhantomPkModel.refusal(new PhantomPkModel.Killer(50,1,false,false,true,false))!=null&&PhantomPkModel.refusal(new PhantomPkModel.Killer(50,1,false,false,false,true))!=null;
        assert PhantomPkModel.refusal(new PhantomPkModel.Killer(50,0.69,false,false,false,false))!=null&&PhantomPkModel.refusal(new PhantomPkModel.Killer(50,1,true,false,false,false))!=null&&PhantomPkModel.refusal(new PhantomPkModel.Killer(50,1,true,true,false,false))==null;
        // Жертва.
        assert no(prey(47,1,1))==null&&no(prey(52,1,2))==null&&no(prey(46,1,1))!=null&&no(prey(53,1,1))!=null&&no(prey(50,0.69,1))!=null&&no(prey(50,1,3)).equals("a party");
        me=new PhantomPkModel.Killer(21,1,false,false,false,false);assert no(prey(19,1,1)).equals("a newbie")&&no(prey(20,1,1))==null;me=new PhantomPkModel.Killer(50,1,false,false,false,false);
        final var P=PhantomPkModel.class;
        assert no(new PhantomPkModel.Victim(50,1,false,1,true,false,false,false,false,false,0,0,Long.MAX_VALUE)).equals("a newbie")&&no(new PhantomPkModel.Victim(50,1,false,1,false,true,false,false,false,false,0,0,Long.MAX_VALUE)).equals("a friend");
        assert no(new PhantomPkModel.Victim(50,1,false,1,false,false,true,false,false,false,0,0,Long.MAX_VALUE)).equals("busy")&&no(new PhantomPkModel.Victim(50,1,false,1,false,false,false,true,false,false,0,0,Long.MAX_VALUE)).equals("peace zone or siege")&&no(new PhantomPkModel.Victim(50,1,false,1,false,false,false,false,true,false,0,0,Long.MAX_VALUE)).equals("red");
        // Живой: без ключа — никогда; с ключом — не того, кто сидит, вошёл только что, отошёл или уже получил сегодня.
        final long day=86400000;
        assert no(living(false,day,0,day)).equals("a player")&&play(living(false,day,0,day))==null&&play(living(true,day,0,day))!=null&&play(living(false,599999,0,day))!=null&&play(living(false,day,180000,day))!=null&&play(living(false,day,0,6*PhantomPkModel.HOUR-1))!=null;
        // Повод: враг, счёты, хлебное место голодному. Прохожий — нет.
        assert PhantomPkModel.reason(true,0,0,false,false)==PhantomPkModel.Reason.ENEMY&&PhantomPkModel.reason(false,1,0,true,true)==PhantomPkModel.Reason.SCORE&&PhantomPkModel.reason(false,2,3,false,true)==null;
        assert PhantomPkModel.reason(false,0,0,true,true)==PhantomPkModel.Reason.PLACE&&PhantomPkModel.reason(false,0,0,true,false)==null&&PhantomPkModel.reason(false,0.9,0,false,true)==null;
        assert PhantomPkModel.stands(0.8,2,0.5)&&!PhantomPkModel.stands(0.7,0,1)&&!PhantomPkModel.stands(1.5,3,1)&&!PhantomPkModel.stands(1.5,0,0.4);
        // Память: раз в 12 часов игры, одна жертва раз в трое суток; лишнее забывается; битая запись — пустая.
        PhantomPkModel.Past past=PhantomPkModel.Past.decode("");assert past.rested(0,12)&&!past.knows(7,day);
        past=past.after(5,7,day);assert !past.rested(16.9,12)&&past.rested(17,12)&&past.knows(7,day+3*day-1)&&!past.knows(7,day+3*day)&&!past.knows(8,day);
        assert past.rested(1,12):"часы обнулились со сбросом персонажа";
        for(int i=10;i<30;i++)past=past.after(i,i,day);final PhantomPkModel.Past back=PhantomPkModel.Past.decode(past.encode());assert back.equals(past)&&back.victims().size()==21&&back.knows(29,day)&&back.knows(7,day):past.encode();
        // Помнит трое суток, сколько бы жертв ни было: при HunterPkGapHours = 1 первая не становится целью снова через семь часов.
        final long hour=3600000;PhantomPkModel.Past often=PhantomPkModel.Past.decode("");for(int i=0;i<200;i++)often=PhantomPkModel.Past.decode(often.after(i,1000+i,day+i*hour).encode());for(int i=0;i<200;i++)assert often.knows(1000+i,day+199*hour)==(199-i<72):i;assert often.victims().size()==72&&often.encode().length()<2000:often.victims().size();
        // Записал и тут же прочитал: час округляется вниз, иначе он оказался бы в будущем и пешка сразу после убийства считалась бы отдохнувшей (живой прогон 2026-12-26).
        for(double h:new double[]{42.047,42.0499,0.006,17})assert !PhantomPkModel.Past.decode(new PhantomPkModel.Past(h,Map.of(7,day)).encode()).rested(h,12):h;
        for(String junk:List.of("x","5;7","5;a@b","5;7@","NaNa;1@2"))assert PhantomPkModel.Past.decode(junk).rested(0,12)&&PhantomPkModel.Past.decode(junk).victims().isEmpty():junk;
        // Казна: не больше десятой части, по броску, круглыми, мелочь не берём.
        assert PhantomBountyModel.clanStake(1000000,85,50,0.49)==100000&&PhantomBountyModel.clanStake(1000000,85,50,0.5)==0&&PhantomBountyModel.clanStake(9999,85,50,0)==0&&PhantomBountyModel.clanStake(0,85,50,0)==0;
        assert PhantomBountyModel.clanStake(1000000000,20,100,0)==200000;
        for(long t=0;t<3000000;t+=7919)assert PhantomBountyModel.clanStake(t,85,100,0)*10<=t:t;
    }
}
"""

FORCE = r"""
enum Intention{ACTIVE,ATTACK}
class AI{Intention i=Intention.ACTIVE;Object goal;Intention getIntention(){return i;}void setIntentionAttack(Creature c){i=Intention.ATTACK;goal=c;Check.log.add("sic");}void setIntentionMoveTo(Object o){Check.log.add("come");}}
class Creature{int x;boolean dead;Object target;final AI ai=new AI();AI getAI(){return ai;}Object getTarget(){return target;}void setTarget(Object t){target=t;}boolean isDead(){return dead;}boolean isAlikeDead(){return dead;}Object getLocation(){return x;}String getName(){return "x";}void abortAttack(){}}
class Playable extends Creature{Player owner;Player asPlayer(){return owner;}}
class Summon extends Playable{boolean follows;Summon(Player p){owner=p;}void followOwner(){follows=true;ai.i=Intention.ACTIVE;}}
class Monster extends Creature{Object victim;}
class Skill{final int id,range,affect;int area;boolean blocked,off;double mp=100;Skill(int i,int r,int a){id=i;range=r;affect=a;area=a>0?r>0?2:1:0;}boolean checkCondition(Object a,Object b,boolean c){return !blocked;}int getAffectRange(){return affect;}int getEffectRange(){return affect;}String getName(){return "s"+id;}}
class Stat{double getMpConsume(Skill s){return s.mp;}double getMpInitialConsume(Skill s){return s.mp/4;}}
class PhantomClassCards{static boolean may(Player p,Object s,Object t){return true;}static List<Integer> full(Player p){return p.getAutoUseSettings().getAutoSkills();}}
class Use{final List<Integer> s=new ArrayList<>();List<Integer> getAutoSkills(){return s;}}
class Player extends Playable{static int ids;final int id=++ids;double mp=1000;boolean auto,casting,caster=true;final Use use=new Use();final Map<Integer,Skill> known=new HashMap<>();Summon pet;Player(){owner=this;}int getObjectId(){return id;}Use getAutoUseSettings(){return use;}Skill getKnownSkill(int i){return known.get(i);}boolean isSkillDisabled(Skill s){return s.off;}double getCurrentMp(){return mp;}Stat getStat(){return new Stat();}boolean isAutoPlaying(){return auto;}boolean isCastingNow(){return casting;}void setRunning(){}Skill add(Skill s){known.put(s.id,s);use.s.add(s.id);return s;}}
class World{static final List<Creature> all=new ArrayList<>();static <T> List<T> getVisibleObjectsInRange(Creature c,Class<T> k,int r){return all.stream().filter(o->o!=c&&k.isInstance(o)&&Math.abs(o.x-c.x)<=r).map(k::cast).toList();}}
class GeoEngine{static boolean see=true;static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Object a,Object b){return see;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void stopAutoPlay(Player p){p.auto=false;}}
class PhantomHunterOutfit{static boolean isCaster(Player p){return p.caster;}static Object victimOf(Monster m){return m.victim;}}
class PhantomCompanionManager{static boolean inCastRange(Player p,Skill s,Creature c){return Math.abs(p.x-c.x)<=(s.range>0?s.range:s.affect);}}
class PhantomCompat{static Summon servitor(Player p){return p.pet;}static int area(Skill s){return s.area;}static boolean useMagic(Player p,Skill s,boolean force,boolean still){assert force&&!still&&p.getTarget() instanceof Player;Check.log.add("cast "+s.id);return true;}}
class Check {
    static final List<String> log=new ArrayList<>();static Player me,foe;static Skill first,second,storm;
    static void world(){log.clear();World.all.clear();GeoEngine.see=true;me=new Player();foe=new Player();foe.x=500;World.all.addAll(List.of(me,foe));first=me.add(new Skill(1,900,0));second=me.add(new Skill(2,700,0));}
    static boolean go(String... want){log.clear();final boolean on=PhantomForceAttack.strike(me,foe);assert log.equals(List.of(want)):log;return on;}
    public static void main(String[] a){
        LOGGER();
        // Первый готовый по порядку, с Ctrl; белого в цель ставит сам, автобой снимает.
        world();me.auto=true;assert go("cast 1")&&me.target==foe&&!me.auto;first.off=true;assert go("cast 2");first.off=false;first.blocked=true;assert go("cast 2");
        // Достаёт только второй, а он на откате — ждёт, не бежит; не достаёт никто или не видно — подходит; кастует — не дёргается.
        world();foe.x=800;assert go("cast 1");first.off=true;assert go();foe.x=1500;assert go("come");me.casting=true;assert go();me.casting=false;foe.x=500;first.off=false;GeoEngine.see=false;assert go("come");
        // Маны на первый нет — второй; нет ни на какой — оружие. Воин — оружие всегда.
        world();first.mp=800;assert go("cast 1");first.mp=801;assert go("cast 2");me.mp=124;assert !go();me.mp=125;assert go("cast 2");me.caster=false;assert !go();
        world();me.use.s.clear();assert !go();
        // По площади — только пока рядом с целью никого: пешка, её слуга. Мёртвый и далёкий не в счёт. Вокруг себя — считает от себя.
        world();me.use.s.clear();storm=me.add(new Skill(3,900,200));me.add(second);assert go("cast 3");final Player passer=new Player();passer.x=840;World.all.add(passer);assert go("cast 2");passer.x=860;assert go("cast 3");passer.x=500;passer.dead=true;assert go("cast 3");
        final Summon pet=new Summon(passer);pet.x=500;World.all.add(pet);assert go("cast 2");me.use.s.remove(1);assert !go():"одна площадь и прохожий — оружие";pet.x=5000;final Summon own=new Summon(me);own.x=500;World.all.add(own);assert go("cast 3");
        world();me.use.s.clear();me.add(new Skill(4,0,200));me.x=400;assert go("cast 4");final Player near=new Player();near.x=60;World.all.add(near);assert !go();near.x=40;assert go("cast 4");
        // Слуга — на ту же цель, один раз; занят мобом, который бьёт хозяина, — не дёргает. Воин со слугой: слуга идёт, сам бьёт оружием.
        world();me.pet=new Summon(me);assert go("sic","cast 1")&&me.pet.target==foe&&go("cast 1");final Monster mob=new Monster();me.pet.target=mob;assert go("sic","cast 1");me.pet.target=mob;mob.victim=me;assert go("cast 1");mob.dead=true;me.caster=false;assert !go("sic");
        // Конец драки: слуга — к хозяину; моба не бросает.
        PhantomForceAttack.calm(me);assert me.pet.follows&&me.pet.target==null;me.pet.follows=false;me.pet.target=mob;PhantomForceAttack.calm(me);assert !me.pet.follows&&me.pet.target==mob;
    }
    static void LOGGER(){Logger.getLogger("").setLevel(Level.OFF);}
}
"""

ATTEMPTS = r"""
class Player{final String n;Player(String n){this.n=n;}public String toString(){return n;}}
class Check {
    static final Logger LOGGER=Logger.getLogger("x");static final String TAG="";record Note(boolean ok,String what){}
    List<Note> _draft;int _ok;final List<String> _wrong=new ArrayList<>();Player _killer,_victim,_friend;
    static int good;static final List<String> log=new ArrayList<>();
    List<Player> cast(List<Player> on){return on.size()<3?List.of():List.copyOf(on.subList(0,3));}
    void take(List<Player> c){_killer=c.get(0);_victim=c.get(1);_friend=c.get(2);log.add("take "+c);}
    void release(){log.add("free "+_killer);_killer=null;}
    boolean hunt(Player k,Player v,Player f){good--;note(good==0,"karma "+k);note(true,"memory "+k);return good==0;}
    // CODE
    static Check go(int at,int people)throws Exception{log.clear();good=at;final Check c=new Check();final List<Player> on=new ArrayList<>();for(int i=0;i<people;i++)on.add(new Player("p"+i));final List<Player> first=c.cast(on);c.take(first);final boolean red=c.kills(first,on);assert red==(good==0);return c;}
    public static void main(String[] a)throws Exception{
        LOGGER.setLevel(Level.OFF);
        Check c=go(1,12);assert c._ok==2&&c._wrong.isEmpty()&&log.size()==1&&c._killer.n.equals("p0");
        c=go(2,12);assert c._ok==2&&c._wrong.isEmpty()&&log.equals(List.of("take [p0, p1, p2]","free p0","take [p3, p4, p5]"))&&c._killer.n.equals("p3"):log;
        c=go(9,12);assert good==6&&c._ok==1&&c._wrong.equals(List.of("karma p6"))&&c._killer.n.equals("p6"):c._wrong;
        c=go(9,5);assert good==8&&c._wrong.equals(List.of("karma p0"))&&c._killer.n.equals("p0")&&log.size()==1:"больше некому";
    }
}
"""

ANNOUNCED = r"""
class Player{boolean sitting,auto,moving,fishing;void standUp(){sitting=false;}boolean isSitting(){return sitting;}boolean isAutoPlaying(){return auto;}boolean isMoving(){return moving;}}
class PhantomPkNature{static boolean on=true;static PhantomPkNature getInstance(){return new PhantomPkNature();}boolean holds(Player p,long n){return on;}}
class PhantomFishing{static boolean busy(Player p){return p.fishing;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void startAutoPlay(Player p){p.auto=true;}}class AutoUseTaskManager{static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}void startAutoUseTask(Player p){}}
class Check {
    static final long TICK=2000;enum Phase{HUNT,TOWN,PARTY}static class Hunter{Phase phase=Phase.HUNT;Object spot="spot",gatekeeperSpot;int enemyId;long walkBackUntil,walkProgressAt;}
    static int fights;static boolean fight(Hunter h,Player p,long n){fights++;return true;}
    // CODE
    public static void main(String[] args){
        final Check c=new Check();Hunter h=new Hunter();Player p=new Player();
        assert c.announced(h,p,9)&&p.auto&&fights==0&&h.walkBackUntil==0;
        PhantomPkNature.on=false;assert !c.announced(h,p,9);PhantomPkNature.on=true;
        // Живой уже взял в пати, стоит в городе, удочка в воде — не держит.
        h.phase=Phase.PARTY;assert !c.announced(h,p,9);h.phase=Phase.HUNT;h.gatekeeperSpot="x";assert !c.announced(h,p,9);h.gatekeeperSpot=null;h.spot=null;assert !c.announced(h,p,9);h.spot="spot";p.fishing=true;assert !c.announced(h,p,9);p.fishing=false;
        // Напали раньше — отбивается. Сидит — встаёт. Бежит — не мешает. Был в дороге — время в пути стоит.
        h.enemyId=5;assert c.announced(h,p,9)&&fights==1;h.enemyId=0;p.auto=false;p.sitting=true;assert c.announced(h,p,9)&&!p.sitting&&!p.auto;p.moving=true;assert c.announced(h,p,9)&&!p.auto;h.walkBackUntil=100;assert c.announced(h,p,9)&&h.walkBackUntil==2100&&h.walkProgressAt==9;
    }
}
"""

PEOPLE = r"""
class PvpConfig{static int KARMA_PK_LIMIT=6;}
class Creature{Object target;Object getTarget(){return target;}}
class Grade{final int n;Grade(int n){this.n=n;}int getLevel(){return n;}}
enum ZoneId{PEACE,SIEGE,PVP,NO_PVP}
class Location{int x;Location(int x,int y){this.x=x;}}
class HuntSpot{final String name;final int radius=1000;Location entry;HuntSpot(String n,int x){name=n;entry=new Location(x,0);}}
class Vars{final Map<String,Object> v=new HashMap<>();int saved;String getString(String k,String d){return (String)v.getOrDefault(k,d);}long getLong(String k,long d){return (long)v.getOrDefault(k,d);}void set(String k,Object o){v.put(k,o);}int getInt(String k,int d){return (int)v.getOrDefault(k,d);}void remove(String k){v.remove(k);}void storeMe(){saved++;}}
class Party{final int n;Party(int n){this.n=n;}int getMemberCount(){return n;}}
class Item{static int serial;final int id=++serial;int grade;int getObjectId(){return id;}Grade getCrystalType(){return new Grade(grade);}final String name;final long price;final WeaponType type;boolean on;Item(String n,WeaponType t,long p){name=n;type=t;price=p;}boolean isWeapon(){return true;}boolean isEquipped(){return on;}Item getTemplate(){return this;}Object getItemType(){return type;}long getReferencePrice(){return price;}String getName(){return name;}}
enum WeaponType{BOW,SWORD}
class Inventory{static final int PAPERDOLL_RHAND=5;final List<Item> items=new ArrayList<>();List<Item> getItems(){return items;}void unEquipItemInSlot(int s){items.forEach(i->i.on=false);}void equipItem(Item i){i.on=true;}Item getItemByObjectId(int n){return items.stream().filter(i->i.id==n).findFirst().orElse(null);}Item getPaperdollItem(int s){return hand();}Item hand(){return items.stream().filter(i->i.on).findFirst().orElse(null);}}
class Player extends Creature {
    static int ids;final int id=++ids;final String name;int level=50,x,karma,pk,clan,ally,flag;double hp=100;boolean living,buddy,dead,sitting,combat,trading,asked,secret,blessed,store,online=true;Party party;HuntSpot spot;final Set<ZoneId> zones=new HashSet<>();final Vars vars=new Vars();long adena=1000000;final Inventory bag=new Inventory();
    Player(String n){name=n;World.all.add(this);}
    int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}int getInstanceId(){return 0;}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}int getPkKills(){return pk;}int getPvpFlag(){return flag;}
    boolean isCursedWeaponEquipped(){return false;}boolean isDead(){return dead;}boolean isSitting(){return sitting;}boolean isInCombat(){return combat;}boolean isInvisible(){return false;}boolean isGM(){return false;}boolean isOnEvent(){return false;}boolean isInOlympiadMode(){return false;}boolean isInDuel(){return false;}boolean isInStoreMode(){return store;}boolean isSpawnProtected(){return false;}boolean isProcessingRequest(){return asked;}Object getActiveTradeList(){return trading?this:null;}boolean isProtectionBlessingAffected(){return blessed;}boolean isOnline(){return online;}
    boolean isInsideZone(ZoneId z){return zones.contains(z);}boolean isInParty(){return party!=null;}Party getParty(){return party;}int getClanId(){return clan;}int getAllyId(){return ally;}Vars getVariables(){return vars;}long getAdena(){return adena;}Inventory getInventory(){return bag;}
    double calculateDistance2D(Player p){return Math.abs(x-p.x);}double calculateDistance2D(Location p){return Math.abs(x-p.x);}boolean isAutoAttackable(Player p){return flag>0||karma>0;}
}
class World{static final List<Player> all=new ArrayList<>();static int looks;static Player getPlayer(int id){return all.stream().filter(p->p.id==id).findFirst().orElse(null);}static List<Player> getPlayers(){looks++;return all;}static <T> List<Player> getVisibleObjectsInRange(Player p,Class<T> c,int range){looks++;return all.stream().filter(o->o!=p&&o.calculateDistance2D(p)<=range).toList();}}
class ThreadPool{static final List<Object[]> tasks=new ArrayList<>();static void execute(Runnable r){r.run();}static void schedule(Runnable r,long d){tasks.add(new Object[]{d,r});}static void run(){final List<Object[]> now=new ArrayList<>(tasks);tasks.clear();now.sort(Comparator.comparingLong(t->(long)t[0]));now.forEach(t->((Runnable)t[1]).run());}}
class Rnd{static int roll;static int get(int n){return roll%n;}static long get(long a,long b){return a;}static int get(int a,int b){return a;}}
class PhantomRelations{enum Kind{FRIEND_KILLED}static final Map<String,Double> grudge=new HashMap<>();static final Set<String> friends=new HashSet<>();static final List<String> records=new ArrayList<>();static PhantomRelations getInstance(){return new PhantomRelations();}static boolean isHunter(Player p){return !p.living&&!p.buddy;}boolean isFriend(Player a,Player b){return friends.contains(a.name+b.name);}double grudge(Player a,Player b){return grudge.getOrDefault(a.name+b.name,0.0);}double gratitude(Player a,Player b){return 0;}boolean isEnemy(Player a,Player b){return grudge(a,b)>=3;}int record(Player a,Player b,Kind k){records.add(a.name+">"+b.name);return 0;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return p.secret;}boolean isPhantom(Player p){return !p.living;}}
class PhantomOutcast{static boolean child(Player p){return false;}}
class PhantomTemplate{enum Role{DAMAGE,TANK,HEALER,BUFFER}Role role=Role.DAMAGE;float temper=1.5f,risk=1.5f;final String name;PhantomTemplate(String n){name=n;}String getName(){return name;}float getTemper(){return temper;}float getRisk(){return risk;}boolean isHunter(){return true;}boolean isReaper(){return false;}boolean isCautious(){return risk<=0.75f;}boolean isReckless(){return risk>=1.25f;}Role getRole(){return role;}}
class PhantomData{static final Map<String,PhantomTemplate> t=new HashMap<>();static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return t.computeIfAbsent(n,PhantomTemplate::new);}}
class PhantomCompanionManager{static boolean living(Player p){return p.living;}}
class PhantomCompat{static boolean way=true;static int karma(Player p){return p.karma;}static boolean isInTown(Player p){return p.zones.contains(ZoneId.PEACE);}static boolean canMoveToTarget(Object g,int a,int b,int c,int d,int e,int f,int i){return way;}static boolean isCrossbow(WeaponType t){return false;}static int expertiseLevel(Player p){return 3;}}
class GeoEngine{static GeoEngine getInstance(){return null;}}
class PhantomBanter{static boolean audience(Player p){return true;}}
class PhantomChat{static final List<String> said=new ArrayList<>(),shouts=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}void hunterSay(Player p,String s,String t){said.add(p.name+": "+s);}String hunterShout(Player p,String s){shouts.add(p.name+": "+s);return "";}void reply(Player a,Player b,String c,String s){said.add(a.name+"->"+b.name+": "+s);}}
class PhantomNews{static final List<String> news=new ArrayList<>();static void post(String k,String t,String w,Player at){news.add(t);}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomText{static String spotName(String s){return s;}}
class PhantomGestures{static PhantomGestures getInstance(){return new PhantomGestures();}void onVictory(Player p){}}
class PhantomFarLife{static final List<String> woken=new ArrayList<>();static PhantomFarLife getInstance(){return new PhantomFarLife();}void wake(Player p,String r){woken.add(p.name);}}
class PhantomClanWars{static PhantomClanWars getInstance(){return new PhantomClanWars();}boolean atWar(Player a,Player b){return false;}}
class PhantomFriendDefence{static boolean fair=true;static boolean fair(Player a,Player b){return fair;}}
class PhantomFishing{static boolean isRod(Item i){return false;}}
class PhantomHunterOutfit{static void syncShots(Player p){}static boolean dry;static boolean outOfAmmo(Player p){return dry&&p.bag.hand()!=null&&p.bag.hand().type==WeaponType.BOW;}static void rearm(Player p){p.bag.items.stream().max(Comparator.comparingLong(i->i.price)).ifPresent(i->i.on=true);}}
enum PhantomMood{TIRED,CALM}
"""

SORTIES = r"""
class PhantomHuntersConfig{static int HUNTER_PK_SHARE=100,HUNTER_PK_MAX=3,HUNTER_PK_GAP_HOURS=12,HUNTER_PK_VICTIM_LEVEL=20;static boolean HUNTER_PK_PLAYERS;}
class PhantomPk{static final long CHASE=90000;static final List<String> ran=new ArrayList<>();static boolean barredByCursed(Player a,Player b){return false;}static void run(Player p,Player from){ran.add(p.name);}}
class PhantomHunterManager{static double hours=100;static final Map<Integer,Integer> fights=new HashMap<>();static final Set<Player> busy=new HashSet<>();static boolean refuse;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    boolean isHunting(Player p){return hunts(p)&&!Check.n.holds(p,0);}boolean hunts(Player p){return !p.living&&!p.dead&&p.karma<=0&&!town.contains(p)&&!fights.containsKey(p.id);}static final Set<Player> town=new HashSet<>();boolean fights(Player a,Player b){return fights.getOrDefault(a.id,0)==b.id;}boolean startPk(Player a,Player b){if(refuse)return false;fights.put(a.id,b.id);return true;}int attackers(Player p){return (int)fights.values().stream().filter(v->v==p.id).count();}HuntSpot spotOf(Player p){return p.spot;}static HuntSpot spotAt(Player p){return p.spot;}static boolean homeland(HuntSpot s){return s!=null&&s.name.equals("home");}
    double playedHours(Player p){return hours;}PhantomMood mood(Player p){return PhantomMood.CALM;}static final Set<Player> waited=new HashSet<>();static boolean awaited(Player p,long now){return waited.contains(p);}static boolean engaged(Player p){return busy.contains(p);}static boolean danger;static boolean inDanger(Player p){return danger;}}
class Check {
    static PhantomPkNature n;static long now=1000000000L;static Player a,b;static final HuntSpot field=new HuntSpot("field",0);
    static Player pawn(String name,int x){final Player p=new Player(name);p.x=x;p.spot=field;return p;}
    static void world(){World.all.clear();ThreadPool.tasks.clear();PhantomHunterManager.fights.clear();PhantomHunterManager.busy.clear();PhantomHunterManager.town.clear();PhantomHunterManager.waited.clear();PhantomHunterManager.refuse=false;PhantomRelations.grudge.clear();PhantomRelations.friends.clear();PhantomChat.said.clear();PhantomNews.news.clear();PhantomPk.ran.clear();PhantomData.t.clear();PhantomFarLife.woken.clear();Rnd.roll=0;PhantomCompat.way=true;
        PhantomHuntersConfig.HUNTER_PK_SHARE=100;PhantomHuntersConfig.HUNTER_PK_MAX=3;PhantomHuntersConfig.HUNTER_PK_PLAYERS=false;PhantomHunterManager.hours=100;
        n=new PhantomPkNature();a=pawn("A",0);b=pawn("B",500);PhantomData.getInstance().getTemplate("B").temper=0.9f;PhantomData.getInstance().getTemplate("B").risk=0.5f;PhantomRelations.grudge.put("AB",3.0);now+=120000;}
    static void look(List<Player> reds){n.control(World.all.stream().filter(p->!p.living&&p.karma<=0&&!p.dead).toList(),reds,now);now+=60000;}
    static void look(){look(List.of());}
    static boolean hunts(){return PhantomHunterManager.fights.getOrDefault(a.id,0)==b.id;}
    /** Один ход: кто-то вышел на вылазку? */
    static boolean threat(){look();return n.stalks(a,b);}
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        // Доля 0: ни одного взгляда на мир.
        world();PhantomHuntersConfig.HUNTER_PK_SHARE=0;final int before=World.looks;look();look();assert World.looks==before&&!n.stalks(a,b)&&ThreadPool.tasks.isEmpty();
        // Враг рядом: угроза вслух, удар потом, один раз.
        world();assert threat()&&PhantomChat.said.get(0).startsWith("A: B")&&!hunts()&&PhantomFarLife.woken.equals(List.of("A","B"));
        assert ThreadPool.tasks.size()==2&&(long)ThreadPool.tasks.get(1)[0]>=5000&&a.vars.saved==1;ThreadPool.run();assert hunts()&&PhantomPk.ran.isEmpty()&&PhantomChat.said.get(1).startsWith("B: ");
        look();assert ThreadPool.tasks.isEmpty():"второй раз за двенадцать часов не идёт";
        // Убил белого — красный и новость; честный бой — без новости.
        a.karma=720;n.ended(a,b,PhantomPkModel.Motive.PREY,true);assert PhantomNews.news.size()==1&&!n.stalks(a,b);
        world();threat();ThreadPool.run();n.ended(a,b,PhantomPkModel.Motive.PREY,true);assert PhantomNews.news.isEmpty();n.ended(a,null,PhantomPkModel.Motive.PREY,false);
        // Прошло двенадцать часов игры: другую жертву — да, ту же — через трое суток.
        PhantomHunterManager.fights.clear();PhantomHunterManager.hours=112;assert !threat();now+=3*86400000L;assert threat();
        // Повода нет — прохожий цел. Голодному хватит места, но не каждый раз.
        world();PhantomRelations.grudge.clear();assert !threat();a.adena=100;assert threat();world();PhantomRelations.grudge.clear();a.adena=100;Rnd.roll=25;assert !threat();
        // Отказы мира.
        world();b.level=19;a.level=19;assert !threat();world();b.zones.add(ZoneId.PEACE);assert !threat();world();b.party=new Party(3);assert !threat();world();b.party=new Party(2);assert threat();
        world();b.zones.add(ZoneId.SIEGE);assert !threat();world();b.blessed=true;assert !threat();world();b.hp=60;assert !threat();world();a.hp=60;assert !threat();world();PhantomRelations.friends.add("BA");assert !threat();
        world();a.clan=b.clan=7;assert !threat();world();a.ally=b.ally=7;assert !threat();world();b.spot=new HuntSpot("home",0);assert !threat();world();b.secret=true;assert !threat();world();b.buddy=true;assert !threat():"напарник не жертва";world();PhantomHunterManager.busy.add(b);assert !threat();world();PhantomHunterManager.busy.add(a);assert !threat();
        world();PhantomCompat.way=false;assert !threat();world();b.karma=5;assert !threat();world();b.level=54;assert !threat();world();a.party=new Party(2);assert !threat();
        world();PhantomData.getInstance().getTemplate("A").role=PhantomTemplate.Role.HEALER;assert !threat();world();PhantomData.getInstance().getTemplate("A").risk=0.5f;assert !threat();
        // Предел: красные считаются, и один на десяток уровней.
        world();final Player red=pawn("R",90000);red.karma=9;red.level=55;look(List.of(red));assert !n.stalks(a,b);world();final Player low=pawn("R",90000);low.karma=9;low.level=30;look(List.of(low));assert n.stalks(a,b);
        world();PhantomHuntersConfig.HUNTER_PK_MAX=1;final Player far=pawn("R",90000);far.karma=9;far.level=30;look(List.of(far));assert !n.stalks(a,b);
        // Угроза прозвучала, а жертва ушла в город, села в пати, доля стала 0 или сам занялся — удара нет.
        for(int i=0;i<5;i++){world();threat();switch(i){case 0->b.zones.add(ZoneId.PEACE);case 1->b.party=new Party(3);case 2->PhantomHuntersConfig.HUNTER_PK_SHARE=0;case 3->b.x=9000;default->PhantomHunterManager.refuse=true;}ThreadPool.run();assert !hunts()&&!n.stalks(a,b):i;}
        // До удара держит обоих и больше никого; после — отпускает. Удар приходит, хотя своих дел им не дают.
        world();final Player other=pawn("O",90000);assert !n.holds(a,now);look();final long strike=now-60000+5000;assert n.holds(a,strike-1)&&n.holds(b,strike-1)&&n.holds(a,strike+1000)&&!n.holds(other,strike-1)&&!n.holds(a,strike+2000)&&!n.holds(b,strike+2000);
        // Обещанного другому в жертвы не берёт: к одной жертве с угрозой не подходят двое.
        world();final Player second=pawn("S",400);second.level=61;b.level=60;a.level=59;PhantomHuntersConfig.HUNTER_PK_MAX=9;PhantomRelations.grudge.put("SB",3.0);n.threaten(a,b,PhantomPkModel.Reason.ENEMY,now);n.control(List.of(second),List.of(),now);assert !n.stalks(second,b);
        // Забрало другое дело — вылазка не потрачена и память прежняя, но угрожает снова не раньше чем через десять минут.
        for(int i=0;i<8;i++){world();a.vars.v.put(PhantomPkNature.VARIABLE,"5.00;7@8");threat();assert !a.vars.v.get(PhantomPkNature.VARIABLE).equals("5.00;7@8");
            switch(i){case 0->PhantomHunterManager.town.add(a);case 1->PhantomHunterManager.waited.add(a);case 2->a.online=false;case 3->PhantomHunterManager.refuse=true;case 4->a.zones.add(ZoneId.PEACE);case 5->{PhantomHunterManager.town.add(b);b.x=90000;}case 6->{b.zones.add(ZoneId.PEACE);b.x=90000;}default->b.online=false;}
            ThreadPool.run();assert !hunts()&&a.vars.v.get(PhantomPkNature.VARIABLE).equals("5.00;7@8")&&a.vars.saved==2:i;
            PhantomHunterManager.town.clear();PhantomHunterManager.waited.clear();PhantomHunterManager.refuse=false;a.online=b.online=true;a.zones.clear();b.zones.clear();b.x=500;
            // Поток удара берёт время угрозы плюс пять секунд.
            for(int k=0;k<9;k++)assert !threat():i+" "+k;threat();assert threat():i;}
        // Убежала, ранена, передумал сам — потрачена.
        for(int i=0;i<3;i++){world();threat();switch(i){case 0->b.x=9000;case 1->b.hp=50;default->a.hp=50;}ThreadPool.run();assert !hunts()&&a.vars.saved==1:i;b.x=500;a.hp=b.hp=100;for(int k=0;k<15;k++)assert !threat();}
        // Жертва ударила первой: он занят дракой с ней, вылазка состоялась.
        world();threat();PhantomHunterManager.fights.put(a.id,b.id);ThreadPool.run();assert a.vars.saved==1&&!n.stalks(a,b);
        // За эти секунды в него вцепился моб: удару это не помеха, а новой вылазке — да.
        world();threat();PhantomHunterManager.danger=true;ThreadPool.run();assert hunts():"угроза без удара";PhantomHunterManager.fights.clear();world();assert !threat();PhantomHunterManager.danger=false;
        // Злой дроп: вещи теряют с трёх убитых — обычный останавливается на двух, рисковый идёт.
        world();PvpConfig.KARMA_PK_LIMIT=3;PhantomData.getInstance().getTemplate("A").risk=1;a.pk=1;assert threat();world();PhantomData.getInstance().getTemplate("A").risk=1;a.pk=2;assert !threat();world();a.pk=2;assert threat();PvpConfig.KARMA_PK_LIMIT=6;
        // Робкая жертва бежит с первого слова.
        world();PhantomData.getInstance().getTemplate("B").temper=0.5f;threat();ThreadPool.run();assert PhantomPk.ran.equals(List.of("B"))&&hunts();
        // Живой: без ключа не жертва никогда.
        world();b.living=true;assert !threat();
        world();b.living=true;PhantomHuntersConfig.HUNTER_PK_PLAYERS=true;assert !threat():"только вошёл";
        for(int i=0;i<11;i++){b.x=500+i;assert i>=9||!threat():"десять минут не прошло "+i;}
        b.x=600;assert n.stalks(a,b)||threat();assert PhantomChat.said.size()>0&&b.vars.v.containsKey(PhantomPkNature.HIT);
        b.zones.add(ZoneId.PEACE);ThreadPool.run();b.zones.clear();assert !hunts()&&a.vars.saved==1:"живой ушёл — угроза сработала";n=new PhantomPkNature();a.vars.v.clear();b.vars.v.clear();PhantomHuntersConfig.HUNTER_PK_MAX=0;for(int i=0;i<11;i++){b.x=600+i;look();}PhantomHuntersConfig.HUNTER_PK_MAX=3;b.x=620;assert threat();
        ThreadPool.run();assert hunts():"угроза на живого — и удар";
        final Player c=pawn("C",400);c.level=62;b.level=61;PhantomRelations.grudge.put("CB",3.0);PhantomHunterManager.fights.clear();for(int i=0;i<8;i++){b.x=700+i;look();}assert !n.stalks(c,b):"шесть часов не прошло";
        now+=6*3600000L;b.x=720;look();assert n.stalks(c,b);
        for(int i=0;i<6;i++){world();b.living=true;PhantomHuntersConfig.HUNTER_PK_PLAYERS=true;PhantomHuntersConfig.HUNTER_PK_MAX=0;for(int k=0;k<12;k++){b.x=500+k;look();}PhantomHuntersConfig.HUNTER_PK_MAX=3;b.x=520;
            switch(i){case 0->b.sitting=true;case 1->b.trading=true;case 2->b.store=true;case 3->b.hp=50;case 4->PhantomHunterManager.fights.put(999,b.id);default->{for(int k=0;k<5;k++){PhantomHuntersConfig.HUNTER_PK_MAX=0;look();}PhantomHuntersConfig.HUNTER_PK_MAX=3;}}assert !threat():i;}
    }
}
"""

WATCH = r"""
class PhantomPk{static final List<String> ran=new ArrayList<>();static final Set<Player> brave=new HashSet<>();static boolean barredByCursed(Player a,Player b){return false;}static void run(Player p,Player from){ran.add(p.name+"<"+from.name);}static boolean dares(Player h,Player pk){return brave.contains(h);}}
class PhantomHuntersConfig{static int HUNTER_PK_VICTIM_LEVEL=20;}
class PhantomHunterManager{static boolean road;boolean onTheWay(Player p){return road;}static int attackers;static int leaves;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}int attackers(Player p){return attackers;}void redLeaves(Player p){leaves++;}}
class Check {
    static PhantomRed r;static long now=1000000;static Player red;
    static Player who(String n,int x,boolean living){final Player p=new Player(n);p.x=x;p.living=living;return p;}
    static void world(){World.all.clear();r=new PhantomRed();red=who("Red",0,false);red.karma=720;PhantomPk.ran.clear();PhantomPk.brave.clear();PhantomHunterManager.leaves=0;PhantomHunterManager.attackers=0;PhantomRelations.friends.clear();PhantomData.t.clear();PhantomData.getInstance().getTemplate("Red").risk=1;now+=10000000;}
    static int watch(){PhantomHunterManager.leaves=0;r.watch(red,now);return PhantomHunterManager.leaves;}
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        world();assert PhantomRed.is(red)&&!PhantomRed.is(null);red.karma=0;assert !PhantomRed.is(red);red.karma=5;red.living=true;assert !PhantomRed.is(red);red.living=false;red.secret=true;assert !PhantomRed.is(red):"у кого свои правила — не наш";
        // Один, никого — качается. Один равный живой или трус — тоже.
        world();assert watch()==0;who("L",500,true);assert watch()==0;who("P",600,false);assert watch()==0;
        // Сильный живой рядом — уходит и убегает от него; далеко — просто меняет место.
        world();who("L",500,true).level=55;assert watch()==1&&PhantomPk.ran.equals(List.of("Red<L"));assert watch()==0:"не чаще";now+=45000;assert watch()==1;
        world();who("L",1800,true).level=55;assert watch()==1&&PhantomPk.ran.isEmpty();
        // В дороге не оглядывается: люди вокруг случайные.
        world();who("L",500,true).level=55;PhantomHunterManager.road=true;assert watch()==0;PhantomHunterManager.road=false;assert watch()==1;
        // Двое смелых — толпа; живой сильно младше не страшен; ранен — боится и одного.
        world();PhantomPk.brave.add(who("P",500,false));assert watch()==0;PhantomPk.brave.add(who("Q",500,false));assert watch()==1;
        world();who("L",500,true).level=45;who("M",500,true).level=45;assert watch()==0;world();red.hp=40;who("L",500,true);assert watch()==1;
        // Людно, хоть никто и не опасен: уходит, но без бега. Свои и лежачие — не люди вокруг.
        world();for(int i=0;i<3;i++)who("P"+i,500,false);assert watch()==1&&PhantomPk.ran.isEmpty();now+=45000;assert watch()==0;now+=300000;assert watch()==1;
        world();red.clan=3;for(int i=0;i<3;i++)who("P"+i,500,false).clan=3;who("D",500,true).dead=true;assert watch()==0;PhantomRelations.friends.add("RedF");who("F",500,true).level=80;assert watch()==0;
        // Бьют: равный один — отбивается; сильный — бежит, и второй раз оглядываться рано.
        world();final Player l=who("L",100,true);assert !r.runsFrom(red,l);l.level=53;assert r.runsFrom(red,l)&&PhantomPk.ran.size()==1&&PhantomHunterManager.leaves==1;assert r.runsFrom(red,l)&&PhantomPk.ran.size()==1;
        world();PhantomHunterManager.attackers=1;assert r.runsFrom(red,who("L",100,true)):"уже бьёт пешка, теперь и живой";world();red.pk=5;assert r.runsFrom(red,who("L",100,true));world();red.pk=5;final Player f=who("L",100,true);f.flag=1;assert !r.runsFrom(red,f);
        // Предел убитых — от настройки сервера.
        world();PvpConfig.KARMA_PK_LIMIT=3;red.pk=2;assert r.runsFrom(red,who("L",100,true));PvpConfig.KARMA_PK_LIMIT=6;world();red.pk=2;assert !r.runsFrom(red,who("L",100,true));
        // Новичку и тому, кто под благословением, в ответ не бьёт никогда, даже с флагом.
        world();red.level=20;final Player low=who("N",100,true);low.level=19;low.flag=1;assert r.runsFrom(red,low);world();final Player blessed=who("B",100,true);blessed.blessed=true;blessed.flag=1;assert r.runsFrom(red,blessed);
        // Задело по площади: живой бил моба. Целью выбрал красного сам или его слуга — это нападение. Пешек правило не касается.
        world();final Player aoe=who("L",100,true);aoe.target="mob";assert PhantomRed.splash(red,aoe,aoe);final Creature pet=new Creature();assert PhantomRed.splash(red,aoe,pet)&&PhantomRed.splash(red,aoe,null);pet.target=red;assert !PhantomRed.splash(red,aoe,pet);aoe.target=red;pet.target="mob";assert !PhantomRed.splash(red,aoe,pet);assert !PhantomRed.splash(red,aoe,aoe);final Player pawn=who("P",100,false);assert !PhantomRed.splash(red,pawn,pawn);
        // Лучник без стрел: меч из сумки, нет его — руки; отмылся — своё.
        world();PhantomHunterOutfit.dry=true;final Item bow=new Item("bow",WeaponType.BOW,900),sword=new Item("sword",WeaponType.SWORD,100);bow.on=true;red.bag.items.addAll(List.of(bow,sword));r.arm(red);assert red.bag.hand()==sword;r.arm(red);assert red.bag.hand()==sword;red.karma=0;r.washed(red,now,now);assert red.bag.hand()==bow&&red.vars.v.isEmpty();
        // Перезапуск посреди: лук помнит база, а не память. Дорогой меч того же вида его не вытеснит; слишком высокий грейд в руки не берёт.
        world();final Item big=new Item("big",WeaponType.SWORD,5000),own=new Item("own",WeaponType.BOW,900);big.grade=4;own.on=true;final Item cheap=new Item("cheap",WeaponType.SWORD,100),rich=new Item("rich",WeaponType.SWORD,2000);red.bag.items.addAll(List.of(own,big,cheap,rich));r.arm(red);assert red.bag.hand()==rich;r=new PhantomRed();red.karma=0;r.washed(red,now,now);assert red.bag.hand()==own;
        own.on=true;rich.on=false;red.karma=9;r.arm(red);r=new PhantomRed();r.restored(red);assert red.bag.hand()==rich:"ещё красный";red.karma=0;r.restored(red);assert red.bag.hand()==own;r.restored(red);assert red.bag.hand()==own;
        world();bow.on=true;red.bag.items.add(bow);r.arm(red);assert red.bag.hand()==null;PhantomHunterOutfit.dry=false;
        // Шутка — только от красного и только на вопрос.
        world();PhantomChat.said.clear();assert PhantomRed.onChat(l,red,"say","чё красный?")&&PhantomChat.said.size()==1&&!PhantomRed.onChat(l,red,"say","привет");red.karma=0;assert !PhantomRed.onChat(l,red,"say","чё красный?")&&PhantomRed.note(red).isEmpty();
    }
}
"""

TICK = r"""
enum ZoneId{PEACE}
enum TeleportWhereType{TOWN}
class Location{int x,y,z;Location(int x,int y){this.x=x;this.y=y;}int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
class HuntSpot{boolean isStarter(){return level<20&&region.equals("home");}final String name;String region="wild";final int level,min,max,radius=1000;final Location entry;boolean road=true;HuntSpot(String n,int l,int x){name=n;level=min=max=l;entry=new Location(x,0);HuntSpotData.all.add(this);}}
class HuntSpotData{static final List<HuntSpot> all=new ArrayList<>();static HuntSpotData getInstance(){return new HuntSpotData();}List<HuntSpot> getSpots(){return List.copyOf(all);}}
class Player{int karma,x,level=50;long adena;final String name;boolean living,party,human,peace,dead,casting,sitting,auto,moving;Player(String n){name=n;World.all.add(this);}String getName(){return name;}int getLevel(){return level;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}long getAdena(){return adena;}boolean isInParty(){return party;}boolean isInsideZone(ZoneId z){return peace;}boolean isCastingNow(){return casting;}boolean isSitting(){return sitting;}boolean isMoving(){return moving;}boolean isAutoPlaying(){return auto;}void standUp(){sitting=false;}double calculateDistance2D(Location l){return Math.abs(x-l.x);}double calculateDistance2D(Player l){return Math.abs(x-l.x);}Location getLocation(){return new Location(x,0);}void teleToLocation(Location l,boolean r){x=l.x;peace=Check.gatePeace;Check.log.add("tele");}}
class World{static final List<Player> all=new ArrayList<>();static List<Player> getPlayers(){return all;}}
class ThreadPool{static void execute(Runnable r){r.run();}}
class MapRegionData{static MapRegionData getInstance(){return new MapRegionData();}Location getTeleToLocation(Player p,TeleportWhereType t){return new Location(100,0);}}
class PhantomRed{static int turned,washed,armed;static PhantomRed getInstance(){return new PhantomRed();}static boolean is(Player p){return p.karma>0;}void turned(Player p){turned++;}void washed(Player p,long s,long n){washed++;}void arm(Player p){armed++;}}
class PhantomHunterStrategy{static final String NOT_DONE="";}
class Choice{void result(boolean b,String s){Check.log.add("choice");}}
class PhantomHunterLoot{static boolean hasHumanParty(Player p){return p.human;}}
class PhantomHunterParty{static PhantomHunterParty getInstance(){return new PhantomHunterParty();}void part(Player p,String r,long n){p.party=false;Check.log.add("part");}}
class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}static boolean living(Player p){return p.living;}void release(Object t,boolean q){Check.log.add("release");}}
class PhantomHardSpots{static final Set<HuntSpot> hard=new HashSet<>();static boolean avoid(Player p,HuntSpot s,long n){return hard.contains(s);}}
class PhantomPacks{static final Set<HuntSpot> packs=new HashSet<>();static Predicate<HuntSpot> closed(Player p){return packs::contains;}}
class PhantomDetour{static void haltWalk(Player p){}}
class PhantomNear{static Location eye;static boolean watched(Location l,int r){return eye!=null&&Math.abs(eye.x-l.x)<=r;}}
class PhantomWorldTime{static long natural(Player p){return 0;}}
class PhantomFares{static long price=9000;static boolean enabled(){return true;}static long ticket(Player p,Location l){return price;}}
class PhantomPk{static void run(Player p,Player from){Check.log.add("run "+from.name);p.x+=1500;}}
class PhantomTownRoads{static int asked;static CompletableFuture<List<Location>> ask(Player p,HuntSpot s){asked++;return CompletableFuture.completedFuture(s.road?List.of(s.entry):null);}static int length(int x,int y,List<Location> r){return 0;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void startAutoPlay(Player p){p.auto=true;Check.log.add("hunts");}}
class AutoUseTaskManager{static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}void startAutoUseTask(Player p){}}
class PhantomHunterManager{}
class Check {
    static final List<String> log=new ArrayList<>();static final Logger LOGGER=Logger.getLogger("x");static boolean gatePeace;
    static final int LEAP_SEEN=2500,HOME_LEVEL=15,GATEKEEPER_REACH=150;static final long EARN_CHECK=60000,LEAP_WAIT=180000,LEAP_RETRY=1,ROAD_WAIT=20000,RED_FLIGHT=3600000,GATEKEEPER_TIMEOUT=1;static final Map<Integer,Object> ROUTES=new HashMap<>();
    enum Phase{HUNT,TOWN,STORE,RECRUIT,PARTY}
    static class Hunter{Object template;HuntSpot spot,redAvoid,redFrom,redFly,gatekeeperSpot,packSpot,badSpot;long red,redLegUntil,redWaitUntil,redFlewAt,walkBackUntil,leapSince,spotSince,spotExp,badUntil,gatekeeperUntil;double walkLastDistance;int walkTurn;Location gatekeeperAt;boolean redOut,redMove,yieldRequested,needBuff,leapPays,leftTown,gatekeeperRisky;int recruiterId,enemyId,roams,walkFails;Phase phase=Phase.HUNT;Choice choice;CompletableFuture<PhantomRedRoads.Route> redPlan;CompletableFuture<List<Location>> redLeg;final Deque<HuntSpot> redRoad=new ArrayDeque<>();}
    final Map<String,Hunter> _hunters=new HashMap<>();static final Map<HuntSpot,Integer> people=new HashMap<>();
    static int shy(Hunter h,long n){return 0;}int crowd(HuntSpot s,Player p){return people.getOrDefault(s,0);}ToIntFunction<HuntSpot> crowds(Player p){return s->people.getOrDefault(s,0);}
    static boolean rests;static boolean rest(Player p,Object t){return rests;}
    void prepareClanInvite(Object t,Player p){hunter.gatekeeperSpot=null;log.add("drop");}static void endFight(Hunter h,Player p){h.enemyId=0;}static void stop(Player p){}static void clearGatekeeper(Hunter h){h.gatekeeperSpot=null;}
    static void land(Hunter h,Player p,HuntSpot s,long n){log.add("land");p.x=s.entry.x;}
    static boolean setOut(Hunter h,Player p,HuntSpot s,List<Location> r,boolean town){assert town;h.walkBackUntil=now+60000;h.leftTown=true;log.add("walk "+s.name);return true;}
    static boolean payTrip(Player p,Location l){assert p.adena>=PhantomFares.price;p.adena-=PhantomFares.price;log.add("pay");return true;}static void broke(Hunter h,Player p,HuntSpot s,long n){}HuntSpot pickSpot(Player p,HuntSpot a){log.add("pick");return null;}HuntSpot poorSpot(Hunter h,Player p,HuntSpot a,long n){return null;}void moveToSpot(Hunter h,Player p,HuntSpot s){log.add("move");}static void enterTown(Hunter h,Player p,long n,String r){log.add("town");h.phase=Phase.TOWN;}
    // CODE
    static Check c;static Hunter hunter;static Player pawn;static long now=1000000;static HuntSpot near,quiet,far;
    static void bare(){log.clear();people.clear();HuntSpotData.all.clear();World.all.clear();PhantomNear.eye=null;PhantomHardSpots.hard.clear();PhantomPacks.packs.clear();gatePeace=false;rests=false;PhantomTownRoads.asked=0;now+=10000000;c=new Check();hunter=new Hunter();pawn=new Player("P");c._hunters.put("p",hunter);pawn.karma=720;pawn.x=2000;}
    static void world(){bare();near=new HuntSpot("near",48,2000);quiet=new HuntSpot("quiet",47,9000);far=new HuntSpot("far",49,90000);}
    static boolean tick(){return c.red(hunter,pawn,now+=2000);}
    static void ticks(int n){for(int i=0;i<n;i++)tick();}
    /** Дошёл: поводок снял время в пути. */
    static void arrive(){assert hunter.walkBackUntil!=0;pawn.x=hunter.spot.entry.x;hunter.walkBackUntil=0;}
    static long count(String s){return log.stream().filter(s::equals).count();}
    public static void main(String[] args){
        LOGGER.setLevel(Level.OFF);Logger.getLogger("").setLevel(Level.OFF);
        // Белый — ничего. Покраснел один в глуши — остаётся; рядом люди — уходит на тихое, ногами.
        world();pawn.karma=0;assert !tick()&&log.isEmpty();
        world();hunter.spot=near;assert !tick()&&hunter.spot==near&&PhantomRed.turned==1&&hunter.red>0;
        world();hunter.spot=near;people.put(near,2);hunter.choice=new Choice();ticks(5);assert hunter.spot==quiet&&log.equals(List.of("choice","walk quiet")):log;
        // Живой у входа — тоже человек.
        world();hunter.spot=near;tick();final Player live=new Player("L");live.living=true;live.x=2100;hunter.redMove=true;ticks(5);assert hunter.spot==quiet;
        // В дороге «уйди отсюда» гаснет: идёт, куда шёл. На месте — снова слушается.
        live.x=80000;people.put(quiet,3);hunter.redMove=true;ticks(6);assert hunter.spot==quiet&&!hunter.redMove&&count("walk quiet")==1&&!log.contains("walk near"):log;arrive();hunter.redMove=true;ticks(6);assert hunter.spot==near;
        // Там не тише — с места не сходит и дорог не ищет.
        world();hunter.spot=near;people.put(near,1);people.put(quiet,1);tick();log.clear();PhantomTownRoads.asked=0;for(int i=0;i<5;i++){hunter.redMove=true;ticks(4);assert hunter.spot==near;}assert log.isEmpty()&&PhantomTownRoads.asked==0;
        // Из города и лавки — свитком за ворота, без лавки и гейткипера.
        for(Phase phase:List.of(Phase.TOWN,Phase.STORE,Phase.RECRUIT)){world();hunter.phase=phase;hunter.spot=near;pawn.peace=true;assert tick()&&hunter.phase==Phase.HUNT&&hunter.spot==null&&log.contains("drop")&&log.contains("tele"):phase;}
        // Точка для красных сама в мирной зоне: прыгнул один раз, дальше ногами, даже если стоит там час.
        bare();gatePeace=true;pawn.peace=true;hunter.phase=Phase.TOWN;for(int i=0;i<1800;i++)tick();assert count("tele")==1&&!log.contains("hunts"):log.subList(0,5);
        // Умер красным и встал в такой точке — не прыгает вовсе. Вышел и вошёл снова — опять вынесут.
        bare();pawn.peace=true;gatePeace=true;c.getsUp(hunter,pawn,now);log.clear();ticks(100);assert count("tele")==0;pawn.peace=false;tick();pawn.peace=true;tick();assert count("tele")==1;
        // Пати пешек — распущена, живого не бросает.
        world();hunter.spot=near;pawn.party=true;hunter.phase=Phase.PARTY;tick();assert log.contains("part")&&log.contains("release")&&hunter.phase==Phase.HUNT;world();hunter.spot=near;pawn.party=pawn.human=true;hunter.phase=Phase.PARTY;assert !tick()&&log.isEmpty();
        // Дерётся — не мешаем. Уходит — драка брошена, место другое.
        world();hunter.spot=near;tick();people.put(near,1);hunter.enemyId=5;hunter.redMove=true;assert !tick()&&hunter.spot==near;c.redLeaves(pawn);assert hunter.enemyId==0;ticks(5);assert hunter.spot==quiet;
        // Дороги нет — другое место, и второй раз туда не ищет; кончились — остаётся, где был.
        world();final HuntSpot other=new HuntSpot("other",47,9500);people.put(near,3);people.put(other,1);quiet.road=false;hunter.spot=near;ticks(12);assert hunter.spot==other&&PhantomTownRoads.asked==2:PhantomTownRoads.asked;
        world();quiet.road=false;hunter.spot=near;people.put(near,3);ticks(10);assert hunter.spot==near&&!hunter.redMove;
        // Дальнее место — перегонами: через места между ними, каждый перегон своей дорогой. По пути не охотится, на последнем остаётся.
        bare();final HuntSpot a=new HuntSpot("a",20,12000),b=new HuntSpot("b",52,22000),goal=new HuntSpot("goal",49,33000);ticks(4);assert hunter.spot==a;arrive();assert tick();ticks(3);assert hunter.spot==b;arrive();ticks(4);assert hunter.spot==goal;arrive();assert !tick()&&hunter.spot==goal&&hunter.redRoad.isEmpty();
        assert log.equals(List.of("walk a","walk b","walk goal")):log;
        // Поводок увёл на место рядом — остаётся там, прежний план забыт.
        bare();final HuntSpot a2=new HuntSpot("a",20,12000),goal2=new HuntSpot("goal",49,23000),side=new HuntSpot("side",49,12500);PhantomHardSpots.hard.add(side);ticks(4);hunter.spot=side;hunter.walkBackUntil=0;assert !tick()&&hunter.redRoad.isEmpty()&&hunter.spot==side;
        // Ногами некуда: платит по цене гейткипера, ровно билет; дешёвого «друга» нет.
        bare();far=new HuntSpot("far",49,90000);pawn.adena=9500;ticks(4);assert hunter.spot==far&&pawn.adena==500&&log.equals(List.of("pay","land")):log;
        // Второй раз за час — нет, даже с деньгами: стоит и бьёт, что есть. Час прошёл — можно.
        pawn.x=2000;hunter.spot=null;pawn.adena=90000;log.clear();ticks(900);assert !log.contains("pay")&&count("hunts")==1&&hunter.spot==null:log;now+=1800000;ticks(40);assert count("pay")==1&&hunter.spot==far;
        // Нет денег — то же; план заново — раз в минуту, а не каждый тик. Устал — сидит.
        bare();far=new HuntSpot("far",49,90000);pawn.adena=8999;ticks(200);assert !log.contains("pay")&&log.contains("hunts")&&pawn.adena==8999&&hunter.spot==null;bare();rests=true;ticks(10);assert log.isEmpty();
        // На глазах у живого не улетает — ни отсюда, ни к нему. Живой не уходит три минуты — отходит сама и улетает, когда он далеко.
        bare();far=new HuntSpot("far",49,90000);pawn.adena=90000;final Player eye=new Player("Eye");eye.living=true;eye.x=2000;PhantomNear.eye=new Location(2000,0);ticks(80);assert !log.contains("pay")&&!log.contains("run Eye");ticks(60);assert log.contains("run Eye");final int at=log.indexOf("run Eye");assert log.contains("pay")&&log.indexOf("pay")>at&&Math.abs(log.indexOf("land")-log.indexOf("pay"))==1:log;
        bare();far=new HuntSpot("far",49,90000);pawn.adena=90000;PhantomNear.eye=new Location(90500,0);ticks(300);assert !log.contains("pay")&&!log.contains("run Eye");
        // Застрял, спот пуст, у гейткипера — прежние «телепорт» и «новый спот» красному закрыты.
        world();hunter.spot=near;tick();log.clear();c.goToSpot(hunter,pawn,near);assert hunter.redMove&&log.isEmpty();leap(hunter,pawn,far,now);assert hunter.spot==null&&log.isEmpty();hunter.spot=near;toGatekeeper(hunter,pawn,near,true);assert hunter.spot==null&&hunter.gatekeeperSpot==null;
        // Умер красным — на спот, белым — в город.
        world();hunter.spot=null;hunter.phase=Phase.TOWN;c.getsUp(hunter,pawn,now);assert hunter.phase==Phase.HUNT&&!log.contains("town");pawn.karma=0;c.getsUp(hunter,pawn,now);assert log.contains("town");
        // Отмылся — бафы и свои дела вернулись, один раз; дорога красного забыта.
        world();hunter.spot=near;tick();hunter.redRoad.add(far);final int was=PhantomRed.washed;pawn.karma=0;assert !tick()&&!tick()&&PhantomRed.washed==was+1&&hunter.red==0&&hunter.needBuff&&hunter.redRoad.isEmpty();
    }
}
"""

ROADS = r"""
class HuntSpot{final int level,radius=1000;final Location entry=new Location();HuntSpot(int l){level=l;}}class Location{int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}}
class HuntSpotData{static HuntSpotData getInstance(){return null;}List<HuntSpot> getSpots(){return null;}}class Player extends Location{}class PhantomPacks{static Predicate<HuntSpot> closed(Player p){return null;}}
class Check {
    static final List<PhantomRedRoads.Node> n=new ArrayList<>();
    static int at(int x,int below,int people){n.add(new PhantomRedRoads.Node(x,0,below,people,true,true));return n.size()-1;}
    static int via(int x){n.add(new PhantomRedRoads.Node(x,0,-9,0,false,true));return n.size()-1;}
    static PhantomRedRoads.Plan plan(int avoid){return PhantomRedRoads.plan(0,0,n,avoid,(a,b)->false);}
    public static void main(String[] args){
        assert plan(-1).road().isEmpty()&&plan(-1).fly()==-1;
        // Своё место дальше двенадцати тысяч — перегонами; послабее, хоть и под носом, — только если своего ногами нет.
        final int weak=at(3000,8,0),via=via(11000),own=at(21000,2,0);assert plan(-1).road().equals(List.of(via,own)):plan(-1);
        assert PhantomRedRoads.plan(0,0,n,-1,(a,b)->b==own).road().equals(List.of(weak));assert PhantomRedRoads.plan(0,0,n,-1,(a,b)->a==-1&&b==via).road().equals(List.of(weak,via,own)):"закрыт только этот перегон";
        // Слабее, чем нужно для опыта, — не место.
        n.clear();n.add(new PhantomRedRoads.Node(3000,0,12,0,false,true));final int away=at(90000,1,0);assert plan(-1).road().isEmpty()&&plan(-1).fly()==away;
        // За плату — ближнее, а не самое тихое в мире; из ближних — тихое.
        n.clear();final int close=at(40000,1,2),calm=at(50000,1,1),end=at(200000,0,0);assert plan(-1).fly()==calm:plan(-1);
        // Дорога ногами не бесконечная.
        n.clear();for(int x=11000;x<100000;x+=11000)via(x);final int edge=at(59000,0,0),past=at(66000,0,0);assert plan(-1).road().getLast()==edge;n.remove(edge);assert plan(-1).road().isEmpty();
        // Через место не по силам не идёт, но прийти в такое может.
        n.clear();n.add(new PhantomRedRoads.Node(10000,0,0,5,true,false));at(14000,0,0);assert plan(-1).road().equals(List.of(0));
        // Из ближних — тихое, но не за тридевять земель.
        n.clear();final int home=at(5000,0,1),beside=at(11000,0,0);via(16000);at(27000,0,0);assert plan(-1).road().equals(List.of(beside));n.set(beside,new PhantomRedRoads.Node(11000,0,-9,0,false,true));assert plan(-1).road().equals(List.of(home));
        // Уходит от людей: только туда, где тише, и недалеко.
        n.clear();final int here=at(0,0,2),same=at(5000,0,2);assert plan(here).stay();final int better=at(8000,0,1);assert plan(here).road().equals(List.of(better))&&!plan(here).stay();
        n.clear();final int here2=at(0,0,2);via(11000);at(21000,0,0);assert plan(here2).stay():"за две дороги от толпы не бежит";
    }
}
"""

HITS = r"""
enum ZoneId{PEACE,NO_PVP}enum Intention{ATTACK}
class Creature{Object target;Object getTarget(){return target;}Player owner(){return null;}}
class Pet extends Creature{final Player o;Pet(Player p){o=p;}Player owner(){return o;}}
class AI{Intention getIntention(){return null;}void setIntentionAttack(Player p){Check.struck.add(p.name);}void setIntentionActive(){}}
class Settings{void setNextTargetMode(int n){}}
class Player extends Creature{static int ids;final int id=++ids;final String name;int karma,flag,x,level=50;boolean living,dead,siege,war;Player(String n,boolean l){name=n;living=l;}Player owner(){return this;}int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}boolean isDead(){return dead;}boolean isOnline(){return true;}boolean isInDuel(){return false;}int getDuelId(){return 0;}boolean isCursedWeaponEquipped(){return false;}boolean isInsideZone(ZoneId z){return false;}double calculateDistance2D(Player p){return Math.abs(x-p.x);}int getPvpFlag(){return flag;}double getCurrentHp(){return 100;}double getMaxHp(){return 100;}boolean isAutoAttackable(Player p){return flag>0||karma>0;}void abortAttack(){}AI getAI(){return new AI();}boolean isSitting(){return false;}void standUp(){}boolean isAutoPlaying(){return true;}void setTarget(Object t){target=t;}Settings getAutoPlaySettings(){return new Settings();}}
class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class CombatEventPolicy{static boolean sanctioned(Player a,Player b){return false;}}
class PhantomOutcast{static PhantomOutcast getInstance(){return new PhantomOutcast();}boolean struck(Player a,Player b){return false;}}
class PhantomCaravan{static boolean struck(Player a,Player b){return false;}static boolean opposed(Player a,Player b){return false;}}
class PhantomRelations{enum Kind{ATTACKED}static int records;static PhantomRelations getInstance(){return new PhantomRelations();}void threat(Creature a,Player b){}static boolean isHunter(Player p){return !p.living;}int record(Player a,Player b,Kind k){return ++records;}}
class PhantomThanatos{static boolean is(Player p){return false;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return !p.living;}}
class PhantomPk{static final long CHASE=90000;static PhantomPk getInstance(){return new PhantomPk();}static boolean barredByCursed(Player a,Player b){return false;}boolean fleeFromAttacker(Player a,Player b){return false;}void onRevengeKill(Player a,Player b){}}
class PhantomSiege{static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return p.siege;}}
class PhantomRed{static int ran;static boolean runs;static PhantomRed getInstance(){return new PhantomRed();}static boolean is(Player p){return p.karma>0&&!p.living;}static boolean splash(Player r,Player f,Creature a){return f.living&&f.target!=r&&a.target!=r;}boolean runsFrom(Player a,Player b){ran++;return runs;}}
class PhantomPkNature{static int ended;static PhantomPkNature getInstance(){return new PhantomPkNature();}boolean stalks(Player a,Player b){return false;}void ended(Player a,Player b,PhantomPkModel.Motive m,boolean k){ended++;}}
class PhantomFriendDefence{static PhantomFriendDefence getInstance(){return new PhantomFriendDefence();}boolean deserved(Player a,Player b){return false;}}
class PhantomBanter{static boolean audience(Player p){return false;}}
class PhantomChat{static PhantomChat getInstance(){return new PhantomChat();}void hunterEvent(Player a,Player b,String k,String w,String f,long c){}}
class PhantomCompat{static int karma(Player p){return p.karma;}}
class PhantomBrawl{static final long GRACE=6000;}
class PhantomClanWars{static PhantomClanWars getInstance(){return new PhantomClanWars();}boolean atWar(Player a,Player b){return false;}void onKill(Player a,Player b){}}
class PhantomRivalModel{enum Contest{PVP}}class PhantomRivals{static PhantomRivals getInstance(){return new PhantomRivals();}void contest(Player a,Player b,PhantomRivalModel.Contest c){}}
class PhantomGestures{static PhantomGestures getInstance(){return new PhantomGestures();}void onVictory(Player p){}}
class PhantomForceAttack{static boolean casts;static int calls,calms;static boolean strike(Player a,Player b){calls++;return casts;}static void calm(Player p){calms++;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void startAutoPlay(Player p){}void stopAutoPlay(Player p){}}class AutoUseTaskManager{static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}void startAutoUseTask(Player p){}}
class Check {
    static final Logger LOGGER=Logger.getLogger("x");static final List<String> struck=new ArrayList<>();static long now=1000000;
    enum Phase{HUNT,PARTY}static class Hunter{Phase phase=Phase.HUNT;int enemyId;long enemySeen,brawlSince;boolean brawlAggressor,revenge;PhantomPkModel.Motive motive;}
    static Player actingPlayer(Creature c){return c==null?null:c.owner();}static int grudge(Player a,Player b){return 0;}static String describe(Player p){return p.name;}
    // CODE
    static Check c=new Check();static Hunter h;static Player red,live;
    static void world(){struck.clear();h=new Hunter();red=new Player("Red",false);red.karma=720;live=new Player("L",true);World.all.put(red.id,red);World.all.put(live.id,live);PhantomRed.ran=0;PhantomRed.runs=false;PhantomRelations.records=0;PhantomPkNature.ended=0;}
    static boolean fights(){final boolean on=h.enemyId!=0&&c.fight(h,red,now);now+=2000;return on;}
    public static void main(String[] args){
        LOGGER.setLevel(Level.OFF);Logger.getLogger("").setLevel(Level.OFF);
        // Живой бьёт мобов по площади и задевает красного — сам или слугой: ни драки, ни бега, ни обиды.
        world();live.target="mob";for(int i=0;i<20;i++)c.onDamaged(h,red,live);c.onDamaged(h,red,new Pet(live));assert h.enemyId==0&&PhantomRed.ran==0&&PhantomRelations.records==0&&!fights()&&struck.isEmpty();
        // Выбрал красного целью и бьёт — отбивается, пока тот бьёт.
        world();live.target=red;for(int i=0;i<10;i++){c.onDamaged(h,red,live);assert fights():i;}assert struck.contains("L")&&h.motive==PhantomPkModel.Motive.DEFENCE;
        // Перестал — и он перестал, хотя живой рядом. Удары по площади драку не продлевают.
        live.target="mob";int more=0;while(fights()){c.onDamaged(h,red,live);more++;}assert more<=4&&h.enemyId==0&&!h.revenge&&h.motive==null&&PhantomPkNature.ended==1:more;
        // То же с белой пешкой; с красным врагом — до конца, как всякая драка с ПК.
        world();live.living=false;c.onDamaged(h,red,live);more=0;while(fights())more++;assert more<=4;world();live.karma=9;live.target=red;c.onDamaged(h,red,live);for(int i=0;i<20;i++)assert fights();
        // Кровь за кровь и вылазка гонятся, как раньше.
        world();h.enemyId=live.id;h.revenge=h.brawlAggressor=true;h.brawlSince=h.enemySeen=now;h.motive=PhantomPkModel.Motive.PREY;for(int i=0;i<40;i++)assert fights();
        // Насмерть белого бьёт скиллами; кончилась мана — оружием; ответил и флагнулся — дальше автобой. В махаче скиллов нет. Драка кончилась — слугу отозвали.
        world();h.enemyId=live.id;h.revenge=h.brawlAggressor=true;h.brawlSince=h.enemySeen=now;PhantomForceAttack.calls=PhantomForceAttack.calms=0;PhantomForceAttack.casts=true;assert fights()&&PhantomForceAttack.calls==1&&struck.isEmpty();
        PhantomForceAttack.casts=false;assert fights()&&PhantomForceAttack.calls==2&&struck.contains("L");live.flag=1;assert fights()&&PhantomForceAttack.calls==2;assert PhantomForceAttack.calms==0;live.dead=true;assert !fights()&&PhantomForceAttack.calms==1;
        world();h.enemyId=live.id;h.brawlAggressor=true;h.brawlSince=h.enemySeen=now;assert fights()&&PhantomForceAttack.calls==2&&struck.contains("L");
        // На осаде своего клана не бегает и не мстит: удар — как у белой.
        world();red.siege=true;live.target=red;PhantomRed.runs=true;c.onDamaged(h,red,live);assert PhantomRed.ran==0&&h.enemyId==live.id&&h.motive==null&&!h.revenge;
        world();live.target=red;PhantomRed.runs=true;c.onDamaged(h,red,live);assert PhantomRed.ran==1&&h.enemyId==0;
    }
}
"""
MEETING = r"""
import java.time.*;
class PhantomRed{static long wash(Player p){return p.wash;}}
class Player{long wash=1800000;int getObjectId(){return 1;}}
class PhantomSpeech{static String format(String s,Object... a){return String.format(s,a);}}
class PhantomMeetingModel{static String when(long at,ZonedDateTime z,boolean en){return ""+at;}}
class Check {
    static final Logger LOGGER=Logger.getLogger("x");static final int MOVES=2;
    static class Meeting{final int player;final String name,place;final long at,made;final int x,y,z;Meeting(int p,String n,long a,long m,int x,int y,int z,String w){player=p;name=n;at=a;made=m;this.x=x;this.y=y;this.z=z;place=w;}}
    final Map<String,Integer> _moved=new HashMap<>();final Map<String,Meeting> _meetings=new HashMap<>();final Map<Integer,Object> _walks=new HashMap<>();static final List<String> said=new ArrayList<>();static int saved;
    static void whisper(Player a,Player b,String s){said.add(s);}void remove(String n,String w){_meetings.remove(n);}void save(String n){saved++;}static String when(Meeting m){return ""+m.at;}
    // CODE
    public static void main(String[] args){
        LOGGER.setLevel(Level.OFF);Logger.getLogger("").setLevel(Level.OFF);final Check c=new Check();final long now=600000L*1000;final Player p=new Player();
        c._meetings.put("P",new Meeting(7,"L",now,1,2,3,4,"у ворот"));c._walks.put(1,"way");
        c.postpone("P",c._meetings.get("P"),p,p,now);final Meeting later=c._meetings.get("P");
        assert later.at==now+1800000+600000&&later.player==7&&later.x==2&&later.place.equals("у ворот")&&saved==1&&c._walks.isEmpty()&&said.get(0).contains(""+later.at):later.at-now;
        c.postpone("P",later,p,p,later.at);assert c._meetings.get("P").at>later.at;c.postpone("P",c._meetings.get("P"),p,p,later.at);assert c._meetings.isEmpty()&&said.size()==3:"третий раз — договариваться заново";
    }
}
"""

OUTCRY = r"""
class PhantomHuntersConfig{static boolean HUNTER_PK_OUTCRY=true;}
class PhantomHunterManager{static PhantomHunterManager getInstance(){return new PhantomHunterManager();}static HuntSpot spotAt(Player p){return p.spot;}List<Player> inWorld(){return World.all;}}
class Check {
    static PhantomPkOutcry o;static Player killer,victim;
    static void world(){World.all.clear();PhantomRelations.friends.clear();PhantomRelations.records.clear();PhantomChat.shouts.clear();ThreadPool.tasks.clear();PhantomFriendDefence.fair=true;PhantomHuntersConfig.HUNTER_PK_OUTCRY=true;Rnd.roll=0;o=new PhantomPkOutcry();killer=new Player("K");victim=new Player("V");killer.spot=new HuntSpot("Cruma",0);
        for(int i=0;i<8;i++){new Player("F"+i);PhantomRelations.friends.add("F"+i+"V");}new Player("X");}
    static void murder(boolean counted){o.killed(victim,killer);if(counted){killer.pk++;killer.karma=720;}ThreadPool.run();}
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);final long now=System.currentTimeMillis();
        // Сервер засчитал убийство: помнят друзья, не больше пяти, и место известно.
        world();murder(true);assert PhantomRelations.records.size()==5&&PhantomRelations.records.get(0).equals("F0>K")&&o.trace(killer.id,now).spot().equals("Cruma");
        murder(true);assert PhantomRelations.records.size()==5:"раз в час";
        // Честный бой, флаг, красная жертва, своя пати или арена, ключ выключен — никто не в обиде.
        world();murder(false);assert PhantomRelations.records.isEmpty()&&o.trace(killer.id,now)==null;world();killer.karma=5;murder(false);assert PhantomRelations.records.isEmpty():"красный убил честно";world();victim.flag=1;murder(true);assert PhantomRelations.records.isEmpty();world();victim.karma=1;murder(true);assert PhantomRelations.records.isEmpty();
        world();PhantomFriendDefence.fair=false;murder(true);assert PhantomRelations.records.isEmpty();world();PhantomHuntersConfig.HUNTER_PK_OUTCRY=false;murder(true);assert PhantomRelations.records.isEmpty();
        // Друг обоим не судья; соклановцы жертвы узнают своим путём, соклановцы убийцы молчат.
        world();PhantomRelations.friends.add("F0K");victim.clan=4;killer.clan=5;World.all.get(3).clan=4;World.all.get(4).clan=5;murder(true);assert PhantomRelations.records.equals(List.of("F3>K","F4>K","F5>K","F6>K","F7>K")):PhantomRelations.records;
        // Свидетели: место помнят, кричат изредка, через час след остыл.
        world();killer.karma=5;final Player w=new Player("W");o.seen(killer,List.of(),now);assert o.trace(killer.id,now)==null;o.seen(killer,List.of(w),now);assert PhantomChat.shouts.size()==1&&PhantomChat.shouts.get(0).contains("Cruma")&&PhantomChat.shouts.get(0).startsWith("W: ");
        o.seen(killer,List.of(w),now+61000);assert PhantomChat.shouts.size()==1&&o.trace(killer.id,now+3660000)!=null&&o.trace(killer.id,now+3662000)==null;o.seen(killer,List.of(w),now+1300000);assert PhantomChat.shouts.size()==2;
        PhantomHuntersConfig.HUNTER_PK_OUTCRY=false;assert o.trace(killer.id,now+1300000)==null;
    }
}
"""

TREASURY = r"""
class Store{Item cash;final int owner;Store(int o){owner=o;}Item addItem(ItemProcessType t,int id,long n,Object a,Object b){cash.n+=n;return cash;}Item getItemByItemId(int id){return cash;}int getOwnerId(){return owner;}}
class Check {
    static final int CLAN=77;static Store stock;static Player cat;static long now;static final long START=50000;
    static void load(){stock=new Store(CLAN);for(Map<String,Object> r:Db.rows("items"))if(((Number)r.get("owner_id")).intValue()==CLAN)stock.cash=new Item(((Number)r.get("object_id")).intValue(),57,((Number)r.get("count")).longValue());}
    static void world(){
        Db.wipe();World.clear();now=1000;PhantomTownStop.blocked.clear();PhantomTownSchema.ok=true;
        try{PhantomEscrow.create();}catch(SQLException e){throw new AssertionError(e);}
        cat=new Player(3,"Cat",0);Db.rows("items").add(new HashMap<>(Map.of("owner_id",(long)CLAN,"object_id",900L,"item_id",57L,"count",START,"loc","CLANWH")));Db.rows("clan_data").add(new HashMap<>(Map.of("clan_id",(long)CLAN)));load();
        PhantomCompat.treasury=(clan,delta,work,proof)->clan==CLAN&&PhantomClanLedger.move(stock,delta,work,proof);PhantomCompat.settle=PhantomClanLedger::settle;
    }
    static long money(){return Db.sum("items","count")+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static boolean hold(long n,long until){return PhantomEscrow.holdClan(CLAN,"Wolves",n,"test",9,"Pike",until,now);}
    static long deal()throws SQLException{final var open=PhantomEscrow.open("test");return open.isEmpty()?0:open.get(0).id();}
    interface Steps{void run()throws SQLException;}
    static void paid()throws SQLException{hold(5000,5000);final long id=deal();if(id!=0)PhantomEscrow.settle(id,(con,total)->List.of(new PhantomEscrow.Share(3,"Cat",total)),true,now);PhantomEscrow.payOut(now);}
    static void expired()throws SQLException{hold(5000,5000);hold(1000,9000);PhantomEscrow.sweep(5000);}
    static int breaks(Steps steps,boolean returns)throws SQLException{
        int runs=0;
        for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();Db.arm(fault,at);boolean killed=false;
                try{steps.run();}catch(Killed e){killed=true;}catch(SQLException | RuntimeException e){}
                final boolean fired=Db.fired;final boolean blind=Db.down;Db.arm(Db.Fault.NONE,0);final String where=fault+" at "+at;
                if(killed){World.clear();cat=cat.reload();load();}else{cat.updateDatabase();stock.cash.updateDatabase(true);if(blind)PhantomCompat.treasurySettle();}
                // Склад в памяти и в базе — одно и то же; исход у суммы один.
                assert stock.cash.n==Db.purse(CLAN):where;
                assert money()==START:where+": "+money();
                PhantomEscrow.sweep(10000);if(PhantomTownStop.blocked.contains(cat))cat=cat.reload();else cat.updateDatabase();stock.cash.updateDatabase(true);PhantomEscrow.sweep(10001);cat.updateDatabase();
                assert money()==START&&PhantomEscrow.open("test").isEmpty()&&Db.sum("l2hub_escrow_part","rest")==0&&Db.sum("l2hub_escrow_due","rest")==0&&PhantomEscrow.audit(20000)==0:where+" swept";
                assert stock.cash.n+cat.purse()==START&&(!returns||stock.cash.n==START)&&Set.of(0L,5000L).contains(cat.purse()):where+" "+stock.cash.n;
                if(!fired)break;runs++;
            }
        }
        return runs;
    }
    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        world();paid();assert stock.cash.n==45000&&cat.purse()==5000;world();expired();assert stock.cash.n==START&&cat.purse()==0;
        final int a=breaks(Check::paid,false),b=breaks(Check::expired,true);assert a>150&&b>150:a+" "+b;
        // Отказы: последнее не берём, пустой казны нет, схема не готова, срок вышел, чужой взнос посреди — ничего не записано.
        world();assert !hold(START,5000)&&!hold(START+1,5000)&&!hold(0,5000)&&!hold(-5,5000)&&!hold(5,1000)&&Db.count("l2hub_escrow")==0&&stock.cash.n==START&&Db.purse(CLAN)==START;
        PhantomTownSchema.ok=false;assert !hold(5,5000);PhantomTownSchema.ok=true;final Item cash=stock.cash;stock.cash=null;assert !hold(5,5000);stock.cash=cash;
        // Казны некому вернуть: распался клан — деньги ушли вместе с ним, но не раньше суток.
        world();hold(5000,5000);Db.rows("clan_data").clear();PhantomCompat.treasury=(clan,delta,work,proof)->false;PhantomEscrow.sweep(5000);assert Db.sum("l2hub_escrow_due","rest")==5000;assert PhantomEscrow.audit(6000)==0&&Db.sum("l2hub_escrow_due","rest")==5000&&PhantomEscrow.audit(100000000L)==0&&Db.sum("l2hub_escrow_due","gone")==5000;
        // Клан слился: и открытый взнос, и невыданный возврат — преемнику, до адены; чужие строки целы. База молчит — повторить, и второй раз ничего не портит.
        for(int stage=0;stage<2;stage++){
            world();final Store heir=new Store(88);heir.cash=new Item(901,57,100);Db.rows("items").add(new HashMap<>(Map.of("owner_id",88L,"object_id",901L,"item_id",57L,"count",100L,"loc","CLANWH")));Db.rows("clan_data").add(new HashMap<>(Map.of("clan_id",88L)));
            cat.bag.cash=new Item(950,57,700);Db.rows("items").add(new HashMap<>(Map.of("owner_id",3L,"object_id",950L,"item_id",57L,"count",700L,"loc","INVENTORY")));
            hold(5000,5000);assert PhantomEscrow.hold(cat,700,"test",9,"Pike",5000,now);
            if(stage==1){PhantomCompat.treasury=(clan,delta,work,proof)->false;World.players.remove(3);PhantomEscrow.sweep(5000);World.players.put(3,cat);assert Db.sum("l2hub_escrow_due","rest")==5700;}
            PhantomCompat.treasury=(clan,delta,work,proof)->clan==88&&PhantomClanLedger.move(heir,delta,work,proof);Db.rows("clan_data").removeIf(r->((Number)r.get("clan_id")).intValue()==CLAN);
            Db.arm(Db.Fault.DOWN,3);assert !PhantomEscrow.inherit(CLAN,88,"Heirs");Db.arm(Db.Fault.NONE,0);
            assert PhantomEscrow.inherit(CLAN,88,"Heirs")&&PhantomEscrow.inherit(CLAN,88,"Heirs");PhantomEscrow.sweep(5000);PhantomEscrow.sweep(5001);
            assert heir.cash.n==5100&&cat.purse()==700&&PhantomEscrow.audit(100000000L)==0&&Db.sum("l2hub_escrow_due","gone")==0&&Db.sum("l2hub_escrow_due","rest")==0:stage+" "+heir.cash.n+" "+cat.purse();
        }
        // Клан жив, а склад занят: ждёт, сколько надо.
        world();hold(5000,5000);final PhantomCompat.Treasury real=PhantomCompat.treasury;PhantomCompat.treasury=(clan,delta,work,proof)->false;PhantomEscrow.sweep(5000);assert PhantomEscrow.audit(100000000L)==0&&Db.sum("l2hub_escrow_due","rest")==5000;PhantomCompat.treasury=real;PhantomEscrow.payOut(200000000L);assert stock.cash.n==START&&Db.sum("l2hub_escrow_due","rest")==0;
    }
}
"""

class Newcomers(unittest.TestCase):
    def test_quick_relogin_starts_the_protection_again(self):
        """Вышел и зашёл между двумя осмотрами (10 с): тот же номер, но другой Player — десять минут защиты с начала."""
        text = source("PkNature")
        record = text[text.index("private record Seen("):]
        record = record[:record.index("}") + 1]
        run_java(self, "public class Check{static class Player{final int id;int x;Player(int i,int a){id=i;x=a;}int getObjectId(){return id;}int getX(){return x;}int getY(){return 0;}boolean isInCombat(){return false;}}\n"
                 "static class World{static final List<Player> all=new ArrayList<>();static List<Player> getPlayers(){return all;}static Player getPlayer(int id){return all.stream().filter(p->p.id==id).findFirst().orElse(null);}}static class PhantomCompanionManager{static boolean living(Player p){return true;}}\n"
                 "final Map<Integer,Seen> _living=new java.util.concurrent.ConcurrentHashMap<>();" + record + method("PkNature", "private void look(long now)") + """
public static void main(String[] a){final Check c=new Check();final Player first=new Player(7,100);World.all.add(first);c.look(1000);first.x=200;c.look(11000);assert c._living.get(7).entered()==1000&&c._living.get(7).moved()==11000;c.look(21000);assert c._living.get(7).moved()==11000:"стоит";
World.all.set(0,new Player(7,900));c.look(700000);assert c._living.get(7).entered()==700000&&c._living.get(7).moved()==700000:"зашёл заново";World.all.clear();c.look(710000);assert c._living.isEmpty();}}""")


if __name__ == "__main__":
    sys.exit(unittest.main())