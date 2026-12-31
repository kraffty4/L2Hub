# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящие герои под ИИ: настройки по персонажам, наследование и связки (docs/PHANTOMS.md, 4.198)."""
import json
import re
import sqlite3
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import alts, worlds
from l2hub.api import Api

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
P = {"id": "ct26_highfive", "ports": {"db": 3306}}


def body(name):
    return "\n".join(line for line in source(name, "ct26_highfive").splitlines() if not line.startswith(("package ", "import ")))


class Base:
    """База мира на sqlite: запросы модуля идут как есть, кроме хвоста CREATE TABLE."""

    def __init__(self):
        self.con = sqlite3.connect(":memory:")
        self.con.execute("CREATE TABLE characters (charId INT, char_name TEXT, account_name TEXT, level INT, classid INT, online INT, createDate TEXT)")
        self.con.executemany("INSERT INTO characters VALUES (?,?,?,?,?,?,?)", [
            (1, "Hero", "Host", 80, 90, 1, "2026-01-01"), (2, "Heal", "Host", 60, 97, 0, "2026-02-01"),
            (3, "Friend", "o'neil", 40, 0, 0, "2026-03-01"), (4, "Bot", "l2hub_phantom", 70, 0, 0, "2026-01-01")])

    def query(self, p, sql):
        if sql.startswith("SHOW TABLES LIKE"):
            sql = f"SELECT name FROM sqlite_master WHERE name = {sql.split()[-1]}"
        return [["NULL" if v is None else str(v) for v in row] for row in self.con.execute(sql.replace("\\'", "''"))]

    def script(self, p, sql, ragged=False):
        self.con.executescript(sql.replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci", "").replace("\\'", "''"))
        return []


class AltsTest(unittest.TestCase):
    def setUp(self):
        self.db = Base()
        for target in (patch.object(alts.servers, "db_query", self.db.query), patch.object(alts.servers, "db_script", self.db.script)):
            target.start()
            self.addCleanup(target.stop)

    def chars(self):
        return {c["name"]: c for a in alts.read(P)["accounts"] for c in a["chars"]}

    def test_defaults_without_table(self):
        data = alts.read(P)
        self.assertEqual(data["server"], alts.FIELDS)
        self.assertTrue(data["server"]["summon"])  # решение автора: сначала охвачены все
        self.assertEqual([a["name"] for a in data["accounts"]], ["Host", "o'neil"])  # пешки — не люди
        self.assertEqual([c["name"] for c in data["accounts"][0]["chars"]], ["Hero", "Heal"])
        self.assertEqual(self.db.query(P, "SHOW TABLES LIKE 'l2hub_alts'"), [])  # чтение базу не меняет

    def test_save_and_inherit(self):
        self.assertIsNone(alts.save(P, "server", "", "hunt", False))
        self.assertIsNone(alts.save(P, "account", "O'NEIL", "summon", False))
        self.assertIsNone(alts.save(P, "char", "3", "summon", True))
        self.assertIsNone(alts.save(P, "char", "3", "party", False))
        data = alts.read(P)
        self.assertEqual(data["server"], {**alts.FIELDS, "hunt": False})
        self.assertEqual(data["accounts"][1]["set"], {"summon": False})
        self.assertEqual(self.chars()["Friend"]["set"], {"summon": True, "party": False})
        self.assertEqual(self.chars()["Heal"]["set"], {})
        # «Как выше» снимает только своё поле, последнее — убирает строку.
        self.assertIsNone(alts.save(P, "char", "3", "summon", None))
        self.assertEqual(self.chars()["Friend"]["set"], {"party": False})
        self.assertIsNone(alts.save(P, "char", "3", "party", None))
        self.assertEqual(self.db.query(P, "SELECT count(*) FROM l2hub_alts WHERE scope='c'"), [["0"]])

    def test_new_hero_with_old_number(self):
        alts.save(P, "char", "2", "summon", False)
        self.db.con.execute("UPDATE characters SET createDate='2026-12-20', char_name='New' WHERE charId=2")
        self.assertEqual(self.chars()["New"]["set"], {})
        alts.save(P, "char", "2", "hunt", False)
        self.assertEqual(self.chars()["New"]["set"], {"hunt": False})  # и чужое не подмешалось

    def test_refusals(self):
        for args in (("world", "", "hunt", True), ("server", "", "money", True), ("server", "", "hunt", None), ("server", "x", "hunt", True),
                     ("char", "99", "hunt", True), ("char", "1 OR 1=1", "hunt", True), ("account", "l2hub_phantom", "hunt", True), ("server", "", "hunt", "да")):
            self.assertTrue(alts.save(P, *args), args)
        self.assertEqual(self.db.query(P, "SHOW TABLES LIKE 'l2hub_alts'"), [])

    def test_server_reads_the_same(self):
        """Лаунчер показывает «как выше», сервер решает: ответ обязан быть один."""
        cases = []
        for scope, target, field, value in (("server", "", "hunt", False), ("account", "Host", "hunt", True), ("char", "1", "hunt", False), ("char", "2", "trade", True),
                                            ("account", "o'neil", "summon", False), ("char", "3", "summon", True), ("char", "3", "live", False)):
            self.assertIsNone(alts.save(P, scope, target, field, value))
            data = alts.read(P)
            rows = self.db.query(P, f"SELECT scope, target, born, {alts.COLUMNS} FROM l2hub_alts")
            java = ", ".join('new PhantomAltsModel.Row("%s","%s","%s",new Boolean[]{%s})' % (s, t, b, ",".join({"NULL": "null", "0": "false", "1": "true"}[v] for v in vals)) for s, t, b, *vals in rows)
            for account in data["accounts"]:
                for c in account["chars"]:
                    want = {**data["server"], **account["set"], **c["set"]}
                if account["set"].get("summon") is False:
                    want["summon"] = False
                    born = self.db.query(P, f"SELECT createDate FROM characters WHERE charId={c['id']}")[0][0]
                    cases.append('check(List.of(%s), "%s", %d, "%s", "%s");' % (java, account["name"], c["id"], born, " ".join(f for f in alts.FIELDS if want[f])))
        run_java(self, "public class Check { static void check(List<PhantomAltsModel.Row> rows, String account, int id, String born, String want) {"
                       "StringJoiner got = new StringJoiner(\" \"); for (var r : PhantomAltsModel.rights(rows, account, id, born)) got.add(r.column());"
                       "assert got.toString().equals(want) : got + \" / \" + want; }\n public static void main(String[] a) {" + "\n".join(cases)
                 + 'assert PhantomAltsModel.rights(List.of(new PhantomAltsModel.Row("c","5","2020-01-01",new Boolean[]{false,false,false,false,true,true,true,true})),"x",5,"2026-01-01").size()==4;'
                 + "}}\n" + body("AltsModel"))

    def test_api(self):
        api = Api()
        with patch("l2hub.api.catalog.profile", return_value=P), patch("l2hub.api._db_refusal", return_value=None), \
                patch("l2hub.api.catalog.server_dir", return_value=Path("x")), patch("l2hub.api._class_names", return_value={97: "Cardinal"}), \
                patch("l2hub.alts.switch", return_value=False) as switch:
            data = api.alts("ct26_highfive")
            self.assertFalse(data["enabled"])
            self.assertEqual(data["accounts"][0]["chars"][1]["class"], "Cardinal")
            self.assertTrue(api.set_alts("ct26_highfive", "char", "2", "summon", False)["ok"])
            self.assertEqual(api.alts("ct26_highfive")["accounts"][0]["chars"][1]["set"], {"summon": False})
            self.assertFalse(api.set_alts("ct26_highfive", "char", "77", "summon", False)["ok"])
            with patch("l2hub.api._db_refusal", return_value="чужая база"):
                self.assertEqual(api.set_alts("ct26_highfive", "char", "2", "summon", True), {"ok": False, "error": "чужая база"})
            switch.return_value = None  # хроника без .alt
            self.assertEqual(api.alts("ct26_highfive"), {"ok": True, "supported": False})
            self.assertFalse(api.set_alts("ct26_highfive", "char", "2", "summon", True)["ok"])
        self.assertEqual(self.chars()["Heal"]["set"], {"summon": False})

    def test_wiring(self):
        self.assertIn("l2hub_alts", worlds.PRIVATE_TABLES)
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for sid, key in (("hunteralts", "HunterAlts"), ("altshandover", "HunterAltsHandover")):
            s, = (s for s in table["switches"] if s["id"] == sid)
            self.assertEqual((s["key"], s["bulk"], s["chronicles"]), (key, False, ["ct26_highfive"]))
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'config.getBoolean("{key}", false)', config)
        self.assertIn({"fields": ["altshandover"], "needs": ["hunteralts"]}, table["requires"])

def bridge(name):
    """Настоящий класс одним файлом с заглушками: без пакетов, часы — тестовые."""
    text = body(name)
    # Герой-пешка (раздел 4.250) — в test_phantom_pilot, здесь прежний помощник и сеансы.
    for first, last in {"Alts": [("\t/** Самопроверка PILOT", "\t/** Следующий вход — в ближайшем городе")],
                        "AltsDriver": [("\t/** Автобой, соски, режим груза", "\tprivate PhantomAltsDriver()"),
                                       ("\t/**\n\t * Вести героя, за которым нет хозяина", "\tstatic void think(")]}.get(name, []):
        text = text[:text.index(first)] + text[text.index(last, text.index(first)):]
    code = re.sub(r"(?<![\w.])tr\(", "PhantomText.tr(", text.replace("System.currentTimeMillis()", "Clock.now").replace("private Keep keep;", "").replace("remember(session.drive, hero);", ""))
    for nested in ("Right", "Row", "Totals"):
        code = re.sub(rf"(?<![\w.]){nested}(?=[\s>.\[(,]|::)(?!\s*=)", f"PhantomAltsModel.{nested}", code)
    for nested in ("Session",) if name != "Alts" else ():
        code = re.sub(rf"(?<![\w.]){nested}(?=[\s>.\[(,])", f"PhantomAlts.{nested}", code)
    if name == "Alts":
        code += "\n" + bridge("AltsTravel")
    return code.replace("org.l2jmobius.gameserver.managers.world.X10World", "X10World").replace("public final class", "final class")


class LifeTest(unittest.TestCase):
    """Один герой — один экземпляр, и ни шага назад: настоящий PhantomAlts, база и мир — заглушки."""

    def run_life(self, scenario):
        run_java(self, IMPORTS + LIFE.replace("// SCENARIO", scenario) + body("AltsModel") + "\n" + bridge("Alts"))

    def test_party_instance(self):
        self.run_life("""
            ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2);
            assert PhantomAltsTravel.mayEnter(me,heal);
            assert !PhantomAltsTravel.mayEnter(friend,heal);
            InstanceManager.allowed.add(heal);
            assert !PhantomAltsTravel.mayEnter(me,heal) : "сохранён допуск в другой мир";
            InstanceManager.allowed.add(me); me.instance=heal.instance=17; ThreadPool.tick();
            assert PhantomAlts.isDriven(heal) && heal.party==me.party;
            assert !PhantomAltsTravel.canCatchUp(PhantomAlts.session(heal),heal,me);
            ThreadPool.tick(); assert World.getPlayer(2)==null;
        """)

    def test_both_permissions_required(self):
        self.run_life("""
            for(int miss=0; miss<5; miss++){
                me.instance=0; InstanceManager.allowed.clear(); InstanceManager.exists=true;
                ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2);
                if(miss!=0)InstanceManager.allowed.add(me);
                if(miss!=1)InstanceManager.allowed.add(heal);
                if(miss==2)InstanceManager.exists=false;
                me.instance=17; heal.instance=miss==3?0:miss==4?18:17;
                ThreadPool.tick(); assert World.getPlayer(2)==null : miss;
            }
        """)

    def test_gatekeeper(self):
        self.run_life("""
            ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2);
            DungeonGatekeeper gate=new DungeonGatekeeper(); me.inside=true;
            assert PhantomAlts.summon(me,"Heal")!=null;
            PhantomAltsTravel.through(gate,me,"cata 0",new TeleportLocation(0));
            ThreadPool.tick(); assert gate.attempts==1 && heal.inside && PhantomAlts.isCalled(heal);
            me.inside=false; PhantomAltsTravel.through(gate,me,"exit 0",new TeleportLocation(0));
            ThreadPool.tick(); assert gate.attempts==2 && !heal.inside && PhantomAlts.isCalled(heal);
            me.inside=true; gate.pass=false; PhantomAltsTravel.through(gate,me,"necro 0",new TeleportLocation(0));
            assert !heal.inside && gate.attempts==3;
            ThreadPool.tick(); assert World.getPlayer(2)==null : "не догонять после отказа";
        """)

    def test_gatekeeper_guards(self):
        self.run_life("""
            for(int miss=0; miss<6; miss++){
                me.inside=false; Db.down=false; Db.settings.clear();
                ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2);
                DungeonGatekeeper gate=new DungeonGatekeeper(); me.inside=true;
                if(miss==0)gate.near=false;
                if(miss==1)Db.down=true;
                if(miss==2)Db.settings.add(new Object[]{"a","host","",null,0});
                if(miss==3)heal.pvp=1;
                PhantomAltsTravel.through(gate,me,miss==4?"cata 1":"cata 0",new TeleportLocation(miss==5?1:0));
                Db.down=false; ThreadPool.tick();
                assert gate.attempts==0 && !heal.inside && World.getPlayer(2)==null : miss;
            }
        """)

    def test_off_means_untouched(self):
        self.run_life("""
            PhantomHuntersConfig.HUNTER_ALTS=false; String was=Db.snapshot();
            assert PhantomAlts.summon(me,"Heal")!=null && Player.loads==0 && Db.snapshot().equals(was) && !Db.created;
            assert PhantomAlts.beginLogin(friend.client,2); PhantomAlts.endLogin(friend.client,2);""")

    def test_call_play_and_login(self):
        self.run_life("""
            ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2);
            assert heal!=null && heal.party==me.party && PhantomAlts.isDriven(heal) && !PhantomAlts.isDriven(me);
            assert heal.x==me.x && Db.i("x")==100 : "в базе — где оставил хозяин";
            assert heal.hp==55 && heal.effects && PhantomAltsDriver.auto(heal).equals("[ai]");
            PhantomHuntersConfig.HUNTER_ALTS_MAX=1;
            assert PhantomAlts.summon(me,"Friend").contains("предел"); PhantomHuntersConfig.HUNTER_ALTS_MAX=8;
            assert PhantomAlts.summon(friend,"Heal").contains("уже в мире");
            heal.exp=2000; heal.level=61; heal.adena(500); heal.autoSave(); assert Db.i("x")==100 && Db.i("exp")==2000;
            heal.exp=3000; heal.adena(700);
            assert PhantomAlts.beginLogin(friend.client,2);
            assert World.getPlayer(2)==null && heal.party==null && PhantomAltsDriver.auto(heal).equals("[owner]");
            Player back=Player.load(2); assert back.exp==3000 && back.level==61 && back.items.get(9).count==700 && back.x==100 && Player.live(2)==1;
            String report=PhantomAlts.takeReport(2); assert report.equals("report +2000"):report; assert PhantomAlts.takeReport(2)==null;""")

    TEAM = """
        Db.team(); PhantomCompat.slots=8;
        ok(PhantomAlts.summon(me,"Heal")); ok(PhantomAlts.summon(me,"Alt4"));
        Player heal=World.getPlayer(2), second=World.getPlayer(4);
        assert heal!=second && heal.party==me.party && second.party==me.party;
        assert PhantomAlts.of(me).size()==2 && PhantomAlts.of(friend).isEmpty();
    """

    def test_full_party_and_individual_release(self):
        self.run_life(self.TEAM + """
            for(int id=5;id<=10;id++) ok(PhantomAlts.summon(me,"Alt"+id));
            assert me.party.getMembers().size()==9 && PhantomAlts.of(me).size()==8;
            assert PhantomAlts.summon(me,"Alt11")!=null && World.getPlayer(11)==null;
            var one=PhantomAlts.called(me,"aLt4"); assert one.hero==second;
            assert PhantomAlts.dismiss(friend,one)!=null && World.getPlayer(4)==second;
            ok(PhantomAlts.dismiss(me,one)); assert World.getPlayer(4)==null && PhantomAlts.of(me).size()==7;
            ok(PhantomAlts.summon(me,"Alt4"));
            assert PhantomAlts.dismiss(me,one)!=null && World.getPlayer(4)!=null : "старая кнопка";
            ok(PhantomAlts.dismiss(me)); assert PhantomAlts.of(me).isEmpty() && me.party.getMembers().size()==1;""")

    def test_separate_saves_and_one_late_inventory(self):
        self.run_life(self.TEAM + """
for(int id=5;id<=10;id++) ok(PhantomAlts.summon(me,"Alt"+id));
var members=List.of(2,4,5,6,7,8,9,10);
for(int id:members){
    Player p=World.getPlayer(id); p.exp=9000+id; p.sp=600+id; p.adena(500+id);
    p.items.put(200+id,new Item(p,200+id,10+id)); p.x=me.x+id;
}
Db.missed=6; assert PhantomAlts.dismiss(me)!=null;
assert PhantomAlts.of(me).size()==1 && PhantomAlts.of(me).getFirst().id==6;
assert Db.bag(6).size()==1 && Db.bag(6).get(Db.coin(6))[1]==106;
Clock.now+=80000; ThreadPool.tick(); assert World.getPlayer(6)!=null;
Db.missed=0; Clock.now+=5100; ThreadPool.tick(); assert PhantomAlts.of(me).isEmpty();
for(int id:members){
    assert World.getPlayer(id)==null;
    Player p=Player.load(id);
    assert p.exp==9000+id && p.sp==600+id && p.x==(id==2?100:100+id);
    assert p.items.size()==2 && p.items.get(Db.coin(id)).count==500+id && p.items.get(200+id).count==10+id;
    assert PhantomAlts.takeReport(id)!=null && PhantomAlts.takeReport(id)==null;
}""")

    def test_slots_and_companion_without_share(self):
        self.run_life(self.TEAM + """
            friend.joinParty(me.party);
            Db.settings.add(new Object[]{"c","5","2026-01-01",null,null,0});
            ok(PhantomAlts.summon(me,"Alt5")); assert World.getPlayer(5).party==null;
            for(int id=6;id<=9;id++)ok(PhantomAlts.summon(me,"Alt"+id));
            assert PhantomAlts.summon(me,"Alt10").contains("места") && World.getPlayer(10)==null;
            assert me.party.getMembers().size()==8;
            ok(PhantomAlts.dismiss(me)); assert friend.party==me.party && me.party.getMembers().size()==2;""")

    def test_group_stops(self):
        for why, change in (
                ("leave", "PhantomAlts.leaving(me);"), ("real-login", "assert PhantomAlts.beginLogin(friend.client,2);"),
                ("leader", "friend.joinParty(me.party);me.party.leader=friend;"),
                ("disband", "me.party=null; heal.party=null; second.party=null;")):
            with self.subTest(why=why):
                self.run_life(self.TEAM + change + """
                    ThreadPool.tick(); assert World.getPlayer(2)==null && World.getPlayer(4)==null;
                    assert World.getPlayer(1)==me && World.getPlayer(3)==friend && PhantomAlts.of(me).isEmpty();""")

    def test_kick_and_permission_loss_are_local(self):
        self.run_life(self.TEAM + """
            second.leaveParty(); ThreadPool.tick(); assert World.getPlayer(4)==null && World.getPlayer(2)==heal;
            ok(PhantomAlts.summon(me,"Alt4"));
            Db.settings.add(new Object[]{"c","2","2026-01-01",null,0}); Clock.now+=30000;
            ThreadPool.tick(); assert World.getPlayer(2)==null && PhantomAlts.isDriven(World.getPlayer(4));""")

    def test_one_seat_two_calls(self):
        self.run_life(self.TEAM + """
            PhantomHuntersConfig.HUNTER_ALTS_MAX=3;
            for(int i=0;i<24;i++) {
                var gate=new java.util.concurrent.CyclicBarrier(2); var count=new AtomicInteger();
                var bad=new AtomicReference<Throwable>();
                class Call extends Thread {
                    final String name; Call(String s){name=s;}
                    public void run(){try {gate.await(); if(PhantomAlts.summon(me,name)==null)count.incrementAndGet();}catch(Throwable e){bad.set(e);}}
                }
                Thread a=new Call("Alt5"), b=new Call("Alt6"); a.start(); b.start(); a.join(); b.join();
                assert bad.get()==null : bad.get();
                assert count.get()==1 && PhantomAlts.of(me).size()==3;
                ok(PhantomAlts.dismiss(me,PhantomAlts.of(me).get(2)));
            }""")

    def test_company_keeps_the_secret(self):
        """Скрытый персонаж в пати героя: ни в отчёте при входе, ни на доске его имени нет."""
        scenario = """PhantomBiography.HIDDEN.add("Friend"); ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); friend.party=heal.party; var session=PhantomAlts.session(heal);
            ThreadPool.tick(); assert heal.party.getMembers().contains(friend) && session.company.contains("Hero") && !session.company.contains("Friend") : session.company;
            ok(PhantomAlts.dismiss(me)); assert PhantomAlts.lastAway(2).company().equals(List.of("Hero"));"""
        self.run_life(scenario)
        broken = bridge("Alts").replace(" && !PhantomBiography.hidden(member.getName())", "")
        with self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
            run_java(self, IMPORTS + LIFE.replace("// SCENARIO", scenario) + body("AltsModel") + "\n" + broken)

    def test_lazy_items_are_written(self):
        self.run_life("""ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.adena(900); heal.storeMe();
            assert Db.items.get(9)[1]==100 : "обычное сохранение ленивые вещи пропускает"; ok(PhantomAlts.dismiss(me)); assert Db.items.get(9)[1]==900;""")

    def test_database_down(self):
        self.run_life("""
            ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.exp=2000; Db.down=true;
            assert !PhantomAlts.beginLogin(friend.client,2) && friend.client.told==1; PhantomAlts.endLogin(friend.client,2);
            assert World.getPlayer(2)==heal && heal.exp==2000 && PhantomAlts.isDriven(heal);
            for(int i=0;i<200;i++){Clock.now+=1000;ThreadPool.tick();} assert World.getPlayer(2)==heal : "без базы не отпускать, сколько ни ждать";
            Db.down=false; assert PhantomAlts.beginLogin(friend.client,2) && Db.i("exp")==2000 && World.getPlayer(2)==null;""")

    def test_row_does_not_match(self):
        self.run_life("""
            ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.exp=2000; Db.deaf=true;
            assert !PhantomAlts.beginLogin(friend.client,2) && World.getPlayer(2)==heal; PhantomAlts.endLogin(friend.client,2);
            Clock.now+=30000; ThreadPool.tick(); assert World.getPlayer(2)==heal;
            Clock.now+=40000; ThreadPool.tick(); assert World.getPlayer(2)==heal && PhantomAlts.isDriven(heal);
            assert !PhantomAlts.beginLogin(friend.client,2) && !PhantomAlts.release(2) : "несовпадение не снимает бронь";
            Clock.now+=180000; ThreadPool.tick(); assert World.getPlayer(2)==heal && Db.i("exp")==1000;
            Db.deaf=false; Clock.now+=5001; ThreadPool.tick();
            assert World.getPlayer(2)==null && Db.i("exp")==2000;
            assert PhantomAlts.beginLogin(friend.client,2);""")

    def test_unconfirmed_save_after_external_logout(self):
        self.run_life("""
ok(PhantomAlts.summon(me,"Heal")); Player h=World.getPlayer(2); h.exp=2345; h.adena(548); Db.deaf=true;
assert PhantomAlts.dismiss(me)!=null; h.deleteMe(); h.items.clear();
Db.deaf=false; Clock.now+=72000; ThreadPool.tick();
assert !PhantomAlts.release(2) && Db.i("exp")==1000 && Db.items.get(9)[1]==100 : "снятый объект нельзя записывать";
Db.hero.put("exp",2345); Clock.now+=5100; ThreadPool.tick();
assert !PhantomAlts.release(2) : "ещё не записаны вещи";
Db.items.get(9)[1]=548; Clock.now+=5100; ThreadPool.tick();
assert PhantomAlts.of(me).isEmpty() && PhantomAlts.beginLogin(friend.client,2);""")

    def test_shutdown_never_confirms_a_mismatch(self):
        self.run_life("""
            ok(PhantomAlts.summon(me,"Heal")); Player h=World.getPlayer(2); h.exp=3456; Db.deaf=true;
            PhantomAlts.shutdown(); assert World.getPlayer(2)==h && PhantomAlts.isDriven(h);
            assert Db.i("exp")==1000; Db.deaf=false;
            PhantomAlts.shutdown(); assert World.getPlayer(2)==null && Db.i("exp")==3456;""")

    def test_owner_comes_first(self):
        self.run_life("""
            assert PhantomAlts.beginLogin(friend.client,2); assert PhantomAlts.summon(me,"Heal").contains("входят"); assert Player.loads==0;
            Player heal=Player.load(2); friend.client.player=heal; PhantomAlts.endLogin(friend.client,2);
            assert PhantomAlts.summon(me,"Heal").contains("входят") : "экран загрузки: в мире ещё нет, но герой занят";
            PhantomAlts.leaving(heal); friend.client.player=null; assert PhantomAlts.summon(me,"Heal").contains("сохраняется");
            heal.gone=true; PhantomAlts.left(heal); ok(PhantomAlts.summon(me,"Heal")); assert Player.live(2)==1;""")

    def test_race(self):
        self.run_life("""
            for(int round=0;round<300;round++){ var gate=new CyclicBarrier(2); var fail=new AtomicReference<Throwable>();
              Thread call=new Thread(()->{try{gate.await();PhantomAlts.summon(me,"Heal");}catch(Throwable e){fail.set(e);}});
              Thread enter=new Thread(()->{try{gate.await(); if(PhantomAlts.beginLogin(friend.client,2)){Player p=Player.load(2);friend.client.player=p;World.add(p);} PhantomAlts.endLogin(friend.client,2);}catch(Throwable e){fail.set(e);}});
              call.start();enter.start();call.join();enter.join(); if(fail.get()!=null)throw new Error(fail.get());
              assert Player.live(2)==1 && World.getPlayer(2)==friend.client.player : round+": "+Player.live(2);
              Player p=friend.client.player; PhantomAlts.leaving(p); friend.client.player=null; p.storeMe(); p.deleteMe(); PhantomAlts.left(p); assert Player.live(2)==0; }""")

    def test_refusals(self):
        self.run_life("""
            for(String bad:new String[]{"deletetime","accesslevel","karma","cursed","isin7sdungeon"}){ Db.hero.put(bad,1); assert PhantomAlts.summon(me,"Heal")!=null:bad; Db.hero.put(bad,0); }
            Db.hero.put("curHp",0); assert PhantomAlts.summon(me,"Heal").contains("мёртв"); Db.hero.put("curHp",55);
            PunishmentManager.bad=true; assert PhantomAlts.summon(me,"Heal")!=null; PunishmentManager.bad=false;
            Db.settings.add(new Object[]{"a","host","",null,0}); assert PhantomAlts.summon(me,"Heal").contains("запрещено"); Db.settings.add(new Object[]{"c","2","2026-01-01",null,1});
            assert PhantomAlts.summon(me,"Heal").contains("запрещено") : "разрешение героя не сильнее запрета аккаунта";
            Db.settings.remove(0);
            me.pvp=1; assert PhantomAlts.summon(me,"Heal")!=null; me.pvp=0; me.instance=5; assert PhantomAlts.summon(me,"Heal")!=null; me.instance=0;
            assert PhantomAlts.summon(me,"Nobody").contains("нет"); PhantomCompat.slots=0; assert PhantomAlts.summon(me,"Heal")!=null; PhantomCompat.slots=5;
            assert Player.loads==0; ok(PhantomAlts.summon(me,"Heal"));""")

    def test_personal_refusal_and_lost_database(self):
        self.run_life("""
            Db.settings.add(new Object[]{"a","host","",null,1}); Db.settings.add(new Object[]{"c","2","2026-01-01",null,0});
            assert PhantomAlts.summon(me,"Heal").contains("запрещено");
            Db.settings.clear(); ok(PhantomAlts.summon(me,"Heal")); Player h=World.getPlayer(2);
            Db.down=true; Clock.now+=30000; ThreadPool.tick();
            assert World.getPlayer(2)==h && PhantomAlts.session(h).failSince!=0;
            Db.down=false; Clock.now+=5001; ThreadPool.tick(); assert World.getPlayer(2)==null;""")

    def test_everything_ends(self):
        """Любой конец — одинаково чистый: хозяин ушёл, выгнал из пати, ключ и разрешение сняли, герой погиб, сервер гаснет."""
        for name, act, check in (
                ("owner", "World.drop(me);", ""), ("offline", "me.client=null;", ""), ("party", "heal.party=null;", ""),
                ("key", "PhantomHuntersConfig.HUNTER_ALTS=false;", ""),
                ("right", 'Db.settings.add(new Object[]{"s","","",null,0}); Clock.now+=31000;', ""),
                ("instance", "me.instance=7;", ""),
                ("dead", "heal.dead=true; heal.hp=0; PhantomAltsDriver.dying=true;", 'assert Db.i("curHp")==30 && !heal.dead;')):
            with self.subTest(name):
                self.run_life('ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.exp=2222;' + act
                              + "ThreadPool.tick(); assert World.getPlayer(2)==null && Db.i(\"exp\")==2222 && Db.i(\"x\")==100 && Player.live(2)==0;" + check
                              + "assert !PhantomAlts.isDriven(heal) && PhantomAlts.origin(heal)==null;")
        self.run_life("""ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.exp=2222; Db.deaf=false; PhantomAlts.shutdown();
            assert World.getPlayer(2)==null && Db.i("exp")==2222; assert PhantomAlts.summon(me,"Heal")!=null : "сервер уже гаснет";""")
        # Сняли мимо нас (кик): запись штатная, место прежнее, бронь не висит.
        self.run_life("""ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.exp=2222; heal.storeMe(); heal.deleteMe(); assert Db.i("x")==100;
            ThreadPool.tick(); assert !PhantomAlts.isDriven(heal); ok(PhantomAlts.summon(me,"Heal"));""")

    def test_killed_server(self):
        self.run_life("""ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); assert Db.effects : "чтение стёрло бафы, сразу вернули"; heal.x=999; heal.autoSave();
            Player again=Player.load(2); assert again.x==100;""")

    def test_delete_slot(self):
        self.run_life("""ok(PhantomAlts.summon(me,"Heal")); World.getPlayer(2).exp=2222; assert PhantomAlts.release(2) && World.getPlayer(2)==null && Db.i("exp")==2222; assert PhantomAlts.release(3); assert PhantomAlts.summon(me,"Heal")!=null : "удаляется прямо сейчас";""")

    HOLD = """assert PhantomAlts.asks(me,false) && me.client==host && World.getPlayer(1)==me : "первое нажатие спрашивает";
        assert PhantomAlts.choose(me,PhantomAlts.Leave.STAY).contains("ещё раз"); assert !PhantomAlts.asks(me,false); assert PhantomAlts.stays(host,me);"""

    def test_question(self):
        self.run_life("""
            PhantomHuntersConfig.HUNTER_ALTS_HANDOVER=false; assert !PhantomAlts.asks(me,false) && !PhantomAlts.stays(host,me); PhantomHuntersConfig.HUNTER_ALTS_HANDOVER=true;
            assert !PhantomAlts.stays(host,me) : "без вопроса"; assert PhantomAlts.asks(me,true); assert !PhantomAlts.asks(me,true) : "второе нажатие проходит всегда"; assert !PhantomAlts.stays(host,me) : "не выбрал — обычный выход";
            assert PhantomAlts.asks(me,true); assert PhantomAlts.choose(me,PhantomAlts.Leave.TOWN).contains("«Перезапуск»"); assert !PhantomAlts.stays(host,me) && me.vars.get("RESTORE").equals("7;8;9") && me.client==host;
            assert PhantomAlts.asks(me,true); PhantomAlts.choose(me,PhantomAlts.Leave.STAY); Clock.now+=61000; assert !PhantomAlts.stays(host,me) : "выбор протух";
            me.pet=true; assert PhantomAlts.asks(me,true); assert PhantomAlts.choose(me,PhantomAlts.Leave.STAY).contains("питомца"); assert !PhantomAlts.stays(host,me); me.pet=false;
            for(int late=0;late<2;late++){ Clock.now+=61000; assert PhantomAlts.asks(me,false); PhantomAlts.choose(me,PhantomAlts.Leave.STAY); if(late==0)me.pet=true; else me.pvp=1; assert !PhantomAlts.stays(host,me) && me.client==host : "передумал мир, а не хозяин"; me.pet=false; me.pvp=0; }
            for(Runnable bad:new Runnable[]{()->me.gm=true,()->me.mounted=true,()->me.instance=3,()->me.karma=5}){ Clock.now+=61000; me.gm=me.mounted=false; me.instance=me.karma=0; bad.run(); assert !PhantomAlts.asks(me,false); }
            me.gm=me.mounted=false; me.instance=me.karma=0; Db.settings.add(new Object[]{"a","host","",0,null}); assert !PhantomAlts.asks(me,false) : "жить в мире запрещено";""")

    def test_stay_and_return(self):
        self.run_life(self.HOLD + """
            assert !me.shots && me.client==null && host.player==null && World.getPlayer(1)==me && PhantomAlts.isDriven(me) && PhantomAlts.origin(me)==null; int loads=Player.loads;
            me.x=5200; me.exp+=700; me.adena(150); ThreadPool.tick(); assert World.getPlayer(1)==me;
            GameClient back=new GameClient(); assert PhantomAlts.comesBack(back,1) && back.player==me && me.client==null && back.state==ConnectionState.ENTERING : "до готовности клиента ведёт ИИ";
            ThreadPool.tick(); assert PhantomAlts.isDriven(me); PhantomHuntersConfig.HUNTER_ALTS_HANDOVER=false; ThreadPool.tick(); assert World.getPlayer(1)==me : "на экране загрузки не уходить";
            assert PhantomAlts.entered(back) && me.client==back && !PhantomAlts.isDriven(me) && World.getPlayer(1)==me && me.x==5200 && Player.loads==loads && PhantomAltsEntry.shown==1;
            assert PhantomAltsDriver.auto(me).equals("[owner]") && PhantomAltsCommand.last.equals("report +700"); assert !PhantomAlts.entered(back) : "второй раз не отдаётся"; assert PhantomAlts.takeReport(1)==null;""")

    def test_called_hero_returns_by_the_ordinary_login(self):
        """Позванный через .alt штатных шагов входа не проходил: хозяин входит обычно, на своё место, со всем нажитым."""
        self.run_life("""PhantomHuntersConfig.HUNTER_ALTS_HANDOVER=true; ok(PhantomAlts.summon(me,"Heal")); Player heal=World.getPlayer(2); heal.exp=2222; Party party=heal.party; GameClient back=new GameClient();
            assert heal.bonus && party!=null; assert !PhantomAlts.comesBack(back,2) && back.player==null; assert PhantomAlts.beginLogin(back,2) && World.getPlayer(2)==null && heal.party==null && Player.live(2)==0; assert Db.i("exp")==2222 && Db.i("x")==100;""")

    def test_window_count_is_returned(self):
        """Окно закрыто, герой остался: место в счётчике окон с одного адреса освобождается один раз."""
        for limit in 0, 2:
            self.run_life(f"DualboxCheckConfig.DUALBOX_CHECK_MAX_PLAYERS_PER_IP={limit};" + self.HOLD + f"assert AntiFeedManager.seats=={-1 if limit else 0};")

    def test_failed_call_is_repeated(self):
        """Первый вызов с запуска сервера сорвался, а база молчит: уход повторит тик."""
        self.run_life("""PhantomCompat.asked=()->{if(World.getPlayer(2)!=null){PhantomCompat.slots=0;Db.down=true;}}; me.party=new Party(me,PartyDistributionType.FINDERS_KEEPERS); assert PhantomAlts.summon(me,"Heal")!=null;
            assert World.getPlayer(2)!=null && ThreadPool.every!=null : "повторять некому"; Db.down=false; Clock.now+=6000; ThreadPool.tick(); assert World.getPlayer(2)==null;""")

    def test_connection_lost_while_loading(self):
        self.run_life(self.HOLD + """
            GameClient gone=new GameClient(); assert PhantomAlts.comesBack(gone,1); assert PhantomAlts.lost(gone) && gone.player==null && World.getPlayer(1)==me && PhantomAlts.isDriven(me) && Disconnection.done==0 : "обрыв на загрузке не выводит героя"; ThreadPool.tick(); assert World.getPlayer(1)==me;
            GameClient back=new GameClient(); assert PhantomAlts.comesBack(back,1); back.connected=false; ThreadPool.tick(); assert back.player==null && World.getPlayer(1)==me && PhantomAlts.isDriven(me); assert !PhantomAlts.lost(back) && !PhantomAlts.lost(new GameClient());
            GameClient slow=new GameClient(); assert PhantomAlts.comesBack(slow,1); Clock.now+=181000; ThreadPool.tick(); assert slow.player==null && slow.closed && PhantomAlts.entered(slow) && me.client==null;
            GameClient one=new GameClient(), two=new GameClient(); assert PhantomAlts.comesBack(one,1) && PhantomAlts.comesBack(two,1) && one.player==null && one.closed; assert PhantomAlts.entered(one) && me.client==null; assert PhantomAlts.entered(two) && me.client==two; assert !PhantomAlts.lost(two) : "после передачи обрыв обычный";""")
        self.run_life(self.HOLD + """
            GameClient back=new GameClient(); assert PhantomAlts.comesBack(back,1); back.connected=false; assert PhantomAlts.entered(back); assert World.getPlayer(1)==null && Disconnection.done==1 : "призрак без клиента и без ИИ";""")

    def test_return_when_handover_is_off(self):
        self.run_life(self.HOLD + """PhantomHuntersConfig.HUNTER_ALTS_HANDOVER=false; GameClient back=new GameClient(); assert !PhantomAlts.comesBack(back,1); me.x=5300; me.hp=80; assert PhantomAlts.beginLogin(back,1) && World.getPlayer(1)==null && !PhantomAlts.isDriven(me);""")
        self.run_life(self.HOLD + """GameClient back=new GameClient(); assert PhantomAlts.comesBack(back,1); PhantomAlts.shutdown(); assert World.getPlayer(1)==null && back.player==null && back.closed; assert PhantomAlts.entered(back);""")

    def test_alone_until_death(self):
        self.run_life(self.HOLD + """me.dead=true; PhantomAltsDriver.dying=true; ThreadPool.tick(); assert World.getPlayer(1)==null && !me.dead && "7;8;9".equals(me.vars.get("RESTORE")) : "в город, а не к убийцам";""")
        self.run_life(self.HOLD + """Db.settings.add(new Object[]{"a","host","",0,null}); ThreadPool.tick(); assert World.getPlayer(1)==me; Clock.now+=31000; ThreadPool.tick(); assert World.getPlayer(1)==null;""")

    def test_leave_and_return_race(self):
        """Выход с ИИ и тут же два входа разом: управление получает ровно один клиент."""
        self.run_life(self.HOLD + """
            for(int round=0;round<200;round++){ GameClient[] c={new GameClient(),new GameClient()}; var gate=new CyclicBarrier(3); var fail=new AtomicReference<Throwable>(); Thread[] t=new Thread[2];
              for(int i=0;i<2;i++){ GameClient mine=c[i]; t[i]=new Thread(()->{try{gate.await(); if(PhantomAlts.comesBack(mine,1)) PhantomAlts.entered(mine);}catch(Throwable e){fail.set(e);}}); t[i].start(); }
              gate.await(); ThreadPool.tick(); t[0].join(); t[1].join(); if(fail.get()!=null)throw new Error(fail.get());
              int in=(c[0].player==me?1:0)+(c[1].player==me?1:0); assert in==1 && me.client.player==me && !PhantomAlts.isDriven(me) : round+" "+in;
              GameClient now=me.client; Clock.now+=61000; assert PhantomAlts.asks(me,false); PhantomAlts.choose(me,PhantomAlts.Leave.STAY); assert PhantomAlts.stays(now,me); }""")


IMPORTS = "import java.sql.*;\nimport java.util.concurrent.*;\nimport java.util.concurrent.locks.*;\nimport java.util.logging.*;\nimport java.lang.reflect.*;\n"
LIFE = r"""
public class Check {
    static Player me, friend;
    static void ok(String refusal){ assert refusal==null : refusal; }
    public static void main(String[] args) throws Exception {
        Logger.getLogger("PhantomAlts").setLevel(Level.OFF);
        me=new Player(1); me.name="Hero"; me.x=5000; me.exp=1000; me.level=60; me.items.put(9,new Item(me,9,100)); me.client=new GameClient(); me.client.player=me; me.online=true; World.add(me);
        friend=new Player(3); friend.name="Friend"; friend.x=7000; friend.client=new GameClient(); friend.client.player=friend; friend.online=true; World.add(friend);
        PhantomHuntersConfig.HUNTER_ALTS_HANDOVER=true; GameClient host=me.client;
        { // SCENARIO
        }
    }
}
class Clock { static volatile long now=1000000; }
class PhantomHuntersConfig { static volatile boolean HUNTER_ALTS=true, HUNTER_ALTS_HANDOVER, HUNTER_ALTS_SHOTS; static volatile int HUNTER_ALTS_MAX=8; }
class PhantomsConfig { static String PHANTOM_ACCOUNT="bots"; }
class PlayerConfig { static boolean STORE_SKILL_COOLTIME=true, NEVIT_ENABLED=true; }
class PhantomText { static String tr(String s){return s;} }
class PhantomBiography { static final Set<String> HIDDEN=new HashSet<>(); static boolean hidden(String name){return HIDDEN.contains(name);} }
class PhantomCompat { static int slots=5; static Runnable asked=()->{}; static int availablePartySlots(Player p){asked.run();return Math.min(slots,p.party==null?8:9-p.party.getMembers().size());} }
class X10World { static boolean inPveEvent(Player p){return false;} }
class PhantomAltsCommand { static void register(){} static String last; static void ask(Player p,boolean pet){} static void send(Player p,String s){last=s;} static String report(PhantomAlts.Session s, PhantomAltsModel.Totals after){ return "report +"+(after.exp()-s.before.exp()); } }
class PhantomPilot { static void leaving(Player p){} }
class PhantomAltsDriver { static boolean dying; static class State{}
    static String auto(Player p){return p.auto.toString();}
    static void prepare(PhantomAlts.Session s){ s.hero.auto=new ArrayList<>(List.of("ai")); } static void restore(PhantomAlts.Session s){ s.hero.auto=new ArrayList<>(List.of("owner")); }
    static void halt(Player p){} static void think(PhantomAlts.Session s,long now){ s.dying=dying; } static void live(PhantomAlts.Session s,long now){ think(s,now); } static void release(PhantomAlts.Session s){} }
class ThreadPool { static Runnable every; static void scheduleAtFixedRate(Runnable r,long a,long b){every=r;} static void execute(Runnable r){r.run();} static void tick(){every.run();} }
class NpcHtmlMessage { NpcHtmlMessage(String s){} }
class PledgeShowMemberListUpdate { PledgeShowMemberListUpdate(Player p){} }
enum ConnectionState {ENTERING,IN_GAME} class Keys{int playOkID1=5;} class CharSelected{CharSelected(Player p,int k){}} class SSQInfo{} class LeaveWorld{static Object STATIC_PACKET="bye";}
class DualboxCheckConfig{static int DUALBOX_CHECK_MAX_PLAYERS_PER_IP;} class AntiFeedManager{static final int GAME_ID=0; static int seats; static AntiFeedManager getInstance(){return new AntiFeedManager();} boolean removeClient(int e,GameClient c){seats--;return true;}} class FactionSystemConfig{static boolean FACTION_SYSTEM_ENABLED;} enum TeleportWhereType{TOWN} class PlayerVariables{static final String RESTORE_LOCATION="RESTORE";}
class MapRegionData{static MapRegionData getInstance(){return new MapRegionData();} Location getTeleToLocation(Player p,TeleportWhereType t){return new Location(7,8,9,0);}}
class PhantomAltsEntry{static int shown; static void show(Player p,Location l){assert p.client!=null; shown++;}}
class Disconnection{static int done; Player p; static Disconnection of(GameClient c,Player p){Disconnection d=new Disconnection();d.p=p;c.setPlayer(null);p.setClient(null);return d;} void storeAndDelete(){done++;p.storeMe();p.deleteMe();}}
class GameClient { volatile Player player; int told; volatile boolean connected=true,closed; volatile ConnectionState state; void setPlayer(Player p){player=p;} void close(Object o){closed=true;connected=false;} boolean isConnected(){return connected;} void setConnectionState(ConnectionState s){state=s;} Keys getSessionId(){return new Keys();} String getIp(){return "ip";} Player getPlayer(){return player;} boolean isDetached(){return false;} void sendPacket(Object o){told++;} }
enum ZoneId {SIEGE,JAIL,NO_SUMMON_FRIEND} enum PartyDistributionType {FINDERS_KEEPERS} enum ItemLocation {INVENTORY,PAPERDOLL,WAREHOUSE}
enum PunishmentType {BAN,JAIL,PARTY_BAN} enum PunishmentAffect {CHARACTER,ACCOUNT,IP}
class PunishmentManager { static boolean bad; static PunishmentManager getInstance(){return new PunishmentManager();} boolean hasPunishment(Object k,PunishmentAffect a,PunishmentType t){return bad;} }
class InstanceManager {
    static InstanceManager getInstance(){return new InstanceManager();} int getPlayer(int id){return 0;}
    static Set<Player> allowed=new HashSet<>();
    static boolean exists=true;
    InstanceManager getPlayerWorld(Player p){return allowed.contains(p)?this:null;}
    InstanceManager getWorld(int id){return exists && id==17?this:null;}
    boolean isAllowed(Player p){return allowed.contains(p);}
}
record TeleportLocation(long cost) {long getFeeCount(){return cost;}}
class DungeonGatekeeper {
    boolean near=true, pass=true; int attempts;
    boolean canInteract(Player p){return near;}
    void onBypassFeedback(Player p,String cmd){attempts++; if(pass)p.inside=!cmd.equals("exit 0");}
}
class Clan { ClanMember getClanMember(int id){return null;} void broadcastToOtherOnlineMembers(Object o,Player p){} } class ClanMember { void setPlayer(Player p){} }
record Location(int x,int y,int z,int h){ int getX(){return x;} int getY(){return y;} int getZ(){return z;} int getHeading(){return h;} }
class Party { Player leader; Party(Player l,PartyDistributionType t){leader=l;} List<Player> getMembers(){return World.P.values().stream().filter(p->p.party==this).toList();} boolean isLeader(Player p){return p==leader;} }
class World { static final Map<Integer,Player> P=new ConcurrentHashMap<>(); static Player getPlayer(int id){return P.get(id);} static Object findObject(int id){return P.get(id);} static Object getPet(int id){return null;}
    static void add(Player p){ assert P.putIfAbsent(p.id,p)==null : "дубль в мире"; } static void drop(Player p){P.remove(p.id,p);} }
class Item { int id=57,obj; long count; Player owner; Item(Player p,int o,long c){owner=p;obj=o;count=c;} int getObjectId(){return obj;} int getId(){return id;} long getCount(){return count;} int getEnchantLevel(){return 0;} int getLocationSlot(){return 0;}
    ItemLocation getItemLocation(){return ItemLocation.INVENTORY;} void updateDatabase(boolean force){ if(!Db.down&&!Db.deaf&&force&&Db.missed!=owner.id) Db.bag(owner.id).put(obj,new long[]{id,count}); } }
class Player {
    static volatile int loads; static final List<Player> ALL=new CopyOnWriteArrayList<>(); static int live(int id){int n=0;for(Player p:ALL)if(p.id==id&&!p.gone)n++;return n;}
    final int id; String name; volatile int x,y=1,z=2,h=3,level,pvp,karma,instance; volatile long exp; int sp; double hp; volatile boolean online,dead,effects,gone; volatile Party party; volatile GameClient client; List<String> auto=new ArrayList<>(List.of("owner"));
    final Map<Integer,Item> items=new ConcurrentHashMap<>(); Player(int i){id=i;}
    static Player load(int id){ loads++; Player p=new Player(id); p.name=Db.name(id); p.vars.put("L2HubAltId",Db.stamps.getOrDefault(id,"")); synchronized(Db.class){ var row=Db.row(id);
        p.x=row.get("x"); p.exp=row.get("exp"); p.level=row.get("level"); p.sp=row.get("sp"); p.online=true; Db.bag(id).forEach((o,v)->p.items.put(o,new Item(p,o,v[1]))); } ALL.add(p); return p; }
    void adena(long c){items.get(Db.coin(id)).count=c;}
    void storeMe(){ if(Db.down||Db.deaf)return; synchronized(Db.class){ Location o=PhantomAlts.origin(this); var row=Db.row(id);
        row.put("x",o!=null?o.x():x); row.put("exp",(int)exp); row.put("sp",sp); row.put("level",level); row.put("curHp",(int)hp); if(effects)Db.effects=true; } }
    void autoSave(){storeMe();} boolean bonus; void startNevitHourglassTask(){bonus=true;}
    boolean deleteMe(){ online=false; gone=true; World.drop(this); return true; }
    void restoreEffects(){effects=true;Db.effects=false;}
    void spawnMe(int a,int b,int c){x=a;World.add(this);} void joinParty(Party p){party=p;} void leaveParty(){party=null;} Party getParty(){return party;} void setParty(Party p){party=p;} boolean isInParty(){return party!=null;}
    int getObjectId(){return id;} String getName(){return name;} String getAccountName(){return "host";} GameClient getClient(){return client;} boolean isOnline(){return online;} boolean isInOfflineMode(){return client==null;} void setOnlineStatus(boolean a,boolean b){online=a;}
    int getX(){return x;} int getY(){return y;} int getZ(){return z;} int getHeading(){return h;} void setHeading(int v){h=v;} Clan getClan(){return null;} int getInstanceId(){return instance;} boolean inside; boolean isIn7sDungeon(){return inside;}
    boolean isDead(){return dead;} void doRevive(){dead=false;} double getMaxHp(){return 100;} void setCurrentHp(double v){hp=v;} void setCurrentMp(double v){} void setCurrentCp(double v){}
    boolean isAlikeDead(){return dead;} boolean isInCombat(){return false;} boolean isTeleporting(){return false;} boolean isInStoreMode(){return false;} boolean isInDuel(){return false;} int getPvpFlag(){return pvp;} int getKarma(){return karma;} boolean isCursedWeaponEquipped(){return false;}
    boolean isInOlympiadMode(){return false;} boolean inObserverMode(){return false;} boolean isOnEvent(){return false;} boolean isFestivalParticipant(){return false;} boolean isJailed(){return false;} boolean isFlying(){return false;} boolean isInBoat(){return false;} boolean isInVehicle(){return false;} boolean isInsideZone(ZoneId z){return false;}
    void setRunning(){} void setEnteredWorld(){} void broadcastUserInfo(){} void sendMessage(String s){} int getClassIndex(){return 0;} int getLevel(){return level;}
    boolean gm,mounted,pet,shots=true; void disableAutoShotsAll(){shots=false;} final Map<String,String> vars=new ConcurrentHashMap<>(); boolean isGM(){return gm;} boolean isMounted(){return mounted;} boolean hasSummon(){return pet;} boolean isTransformed(){return false;} boolean isFishing(){return false;} boolean isProcessingRequest(){return false;} boolean isProcessingTransaction(){return false;} Object getActiveTradeList(){return null;} void setClient(GameClient c){client=c;}
    PlayerClassId getPlayerClass(){return new PlayerClassId();} Stat getStat(){return new Stat();} Inv getInventory(){return new Inv();} Vars getVariables(){return new Vars();}
    class PlayerClassId{int getId(){return 97;}} class Vars{boolean saveNow(){if(Db.down)return false; Db.stamps.put(id,vars.getOrDefault("L2HubAltId",""));return true;} void set(String k,String v){vars.put(k,v);} String getString(String k,String def){return vars.getOrDefault(k,def);}} class Inv{Collection<Item> getItems(){return items.values();} void applyItemSkills(){}}
    class Stat{long getExp(){return exp;}long getSp(){return sp;}int getLevel(){return level;}long getBaseExp(){return exp;}long getBaseSp(){return sp;}int getBaseLevel(){return level;}}
}
class Db {
    static final Map<Integer,String> stamps=new ConcurrentHashMap<>();
    static final Map<Integer,String> born=new ConcurrentHashMap<>();
    static final Map<Integer,String> extra=new ConcurrentHashMap<>();
    static String name(int id){return extra.getOrDefault(id,"Heal");}
    static volatile int missed;
    static final Map<Integer,Map<String,Integer>> cards=new ConcurrentHashMap<>();
    static final Map<Integer,Map<Integer,long[]>> bags=new ConcurrentHashMap<>();
    static Map<String,Integer> row(int id){return cards.getOrDefault(id,hero);}
    static Map<Integer,long[]> bag(int id){return bags.getOrDefault(id,items);}
    static int coin(int id){return extra.containsKey(id)?100+id:9;}
    static void team(){
        for(int id=4;id<=12;id++){
            extra.put(id,"Alt"+id);
            var ch=new ConcurrentHashMap<>(hero); ch.put("charId",id); ch.put("x",100+id); ch.put("exp",1000+id);
            cards.put(id,ch); bags.put(id,new ConcurrentHashMap<>(Map.of(coin(id),new long[]{57,100+id})));
        }
    }
    static volatile boolean down,deaf,created,effects=true; static final Map<String,Integer> hero=new ConcurrentHashMap<>(); static final Map<Integer,long[]> items=new ConcurrentHashMap<>(); static final List<Object[]> settings=new CopyOnWriteArrayList<>();
    static { hero.putAll(Map.of("x",100,"y",1,"z",2,"heading",3,"exp",1000,"level",60,"curHp",55,"karma",0,"deletetime",0)); hero.putAll(Map.of("accesslevel",0,"isin7sdungeon",0,"cursed",0,"curMp",10,"curCp",5,"classid",97,"sp",0,"charId",2)); items.put(9,new long[]{57,100}); }
    static int i(String k){return hero.get(k);} static String snapshot(){return new TreeMap<>(hero)+" "+items.get(9)[1];}
}
class DatabaseFactory {
    static Connection getConnection() throws SQLException { if(Db.down)throw new SQLException("нет базы");
        return (Connection)Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{Connection.class},(o,m,a)->m.getName().equals("prepareStatement")?statement((String)a[0]):null); }
    static PreparedStatement statement(String sql){ Map<Integer,Object> args=new HashMap<>();
        return (PreparedStatement)Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(o,m,a)->{ switch(m.getName()){
            case "setInt","setString"->{args.put((Integer)a[0],a[1]);return null;} case "execute"->{ if(sql.startsWith("CREATE"))Db.created=true; return true;}
            case "executeQuery"->{return rows(sql,args);} default->{return null;} } }); }
    static ResultSet rows(String sql, Map<Integer,Object> args){ List<Map<String,Object>> rows=new ArrayList<>();
        synchronized(Db.class){
        if(sql.contains("FROM l2hub_alts")) for(Object[] s:Db.settings){ Map<String,Object> r=new HashMap<>(); r.put("scope",s[0]);r.put("target",s[1]);r.put("born",s[2]);r.put("live",s[3]);r.put("summon",s[4]); if(s.length>5)r.put("party",s[5]); rows.add(r); }
        else if(sql.contains("FROM items")) Db.bag((Integer)args.get(1)).forEach((k,v)->rows.add(Map.of("object_id",k,"item_id",(int)v[0],"count",v[1],"enchant_level",0,"loc","INVENTORY","loc_data",0)));
        else if(sql.contains("char_name=?")&&"Hero".equals(args.get(2))){ Map<String,Object> r=new HashMap<>(Db.hero); r.put("charId",1); r.put("char_name","Hero");r.put("account_name","host");r.put("born","2026-01-01"); r.put("alt_id",""); rows.add(r); }
        else if(sql.contains("char_name=?")||sql.contains("AND charId=?")){
            for(int id=2;id<=12;id++)if((id==2||Db.extra.containsKey(id))&&(Db.name(id).equals(args.get(2))||Integer.valueOf(id).equals(args.get(2)))){
                Map<String,Object> row=new HashMap<>(Db.row(id)); row.put("charId",id); row.put("char_name",Db.name(id));
                row.put("alt_id",Db.stamps.getOrDefault(id,"")); row.put("account_name",id>8?"second":"host"); row.put("born",Db.born.getOrDefault(id,"2026-01-01")); rows.add(row);
            }
        }
        else { Map<String,Object> r=new HashMap<>(Db.row((Integer)args.get(1))); r.put("char_name","Heal");r.put("account_name","host");r.put("born","2026-01-01"); r.put("alt_id",""); rows.add(r); } }
        int[] at={-1}; Object[] last={null};
        return (ResultSet)Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{ResultSet.class},(o,m,a)->{ if(m.getName().equals("next"))return ++at[0]<rows.size(); if(m.getName().equals("wasNull"))return last[0]==null; if(m.getName().equals("close"))return null;
            Object v=rows.get(at[0]).get(a[0]); last[0]=v; return switch(m.getName()){case "getInt"->v==null?0:((Number)v).intValue();case "getLong"->v==null?0L:((Number)v).longValue();case "getDouble"->v==null?0d:((Number)v).doubleValue();default->v;}; }); }
}
"""


class DriverTest(unittest.TestCase):
    """Кого бить, когда не лезть и как держаться рядом: настоящий PhantomAltsDriver, бой и мир — заглушки."""

    def run_driver(self, scenario):
        travel = bridge("AltsTravel")
        start = travel.index("\tstatic boolean canCatchUp(")
        check = travel[start:travel.index("\n\t}", start) + 3]
        support = "class PhantomAltsTravel {\n" + check + "\n} class PhantomText { static String tr(String s){return s;} }"
        run_java(self, DRIVER.replace("// SCENARIO", scenario) + body("AltsModel") + "\n" + bridge("AltsDriver") + "\n" + support)

    def test_helps_the_owner(self):
        self.run_driver("""
            Monster mob=World.mob(300,60); owner.target=mob; think(); assert log().equals("") : "щёлкнул — ещё не напал";
            owner.ai.intention=Intention.ATTACK; think(); assert log().equals("fight 300"); s.rights.remove(PhantomAltsModel.Right.HUNT); think(); assert !log().contains("fight"); s.rights.add(PhantomAltsModel.Right.HUNT);
            owner.ai.intention=Intention.IDLE; mob.combat=true; mob.victim=owner; think(); assert log().equals("fight 300") : "бьют хозяина"; mob.victim=new Player("stranger"); think(); assert !log().contains("fight") : "чужой моб";
            owner.ai.intention=Intention.ATTACK; think(); assert !log().contains("fight"); mob.victim=null; mob.dead=true; think(); assert !log().contains("fight");""")

    def test_tank_and_private_shots(self):
        self.run_driver("""
            Monster mob=World.mob(300,60); owner.target=mob; owner.ai.intention=Intention.ATTACK;
            hero.party=owner.party=new Party(owner,hero,owner); PhantomConsta.role=PhantomConstaModel.Role.TANK;
            think(); assert log().equals("guard"); owner.pvp=1; think(); assert !log().contains("guard"); owner.pvp=0;
            s.rights.remove(PhantomAltsModel.Right.HUNT); think(); assert !log().contains("guard");
            s.rights.add(PhantomAltsModel.Right.HUNT); PhantomConsta.role=PhantomConstaModel.Role.DAMAGE;
            hero.stock=30; hero.shots.add(11); think(); assert log().equals("fight 300") && hero.shots.isEmpty();
            PhantomHuntersConfig.HUNTER_ALTS_SHOTS=true; hero.stock=1; think(); assert log().equals("fight 300") && hero.shots.isEmpty();
            hero.stock=2; think(); String both=log(); assert both.startsWith("charge") && both.endsWith("fight 300") && hero.shots.equals(Set.of(11));
            think(); assert log().equals("fight 300") && owner.shots.isEmpty();
            PhantomHuntersConfig.HUNTER_ALTS_SHOTS=false; think(); assert hero.shots.isEmpty();""")

    def test_never_flags(self):
        self.run_driver("""
            Monster mob=World.mob(300,60); owner.target=mob; owner.ai.intention=Intention.ATTACK; PhantomConsta.role=PhantomConstaModel.Role.HEALER;
            think(); assert log().equals("support"); owner.pvp=1; hero.ai.intention=Intention.CAST; think(); assert log().equals("halt"):hero; owner.pvp=0;
            Player third=new Player("third"); third.karma=10; hero.party=new Party(owner,owner,hero,third); hero.ai.intention=Intention.IDLE; think(); assert log().equals("") : "ПК в пати"; third.karma=0; think(); assert log().equals("support");""")

    def test_pilot_walks_only(self):
        self.run_driver("""
            s.owner=null; s.anchor=new Location(0,0,0); hero.party=new Party(owner,owner,hero);
            s.drive.pilot=true; owner.x=2501; think(); assert s.drive.giveBack && log().isEmpty();
            s.drive.giveBack=false; owner.x=600;
            for(int i=0;i<6 && !s.drive.giveBack;i++){think(); assert !log().contains("tele");}
            assert s.drive.giveBack;""")

    def test_wait_for_raid(self):
        self.run_driver("""
            Monster boss=World.mob(300,60); boss.raid=true; owner.target=boss; owner.ai.intention=Intention.ATTACK;
            hero.party=owner.party=new Party(owner,hero,owner); PhantomConsta.role=PhantomConstaModel.Role.TANK;
            think(); assert log().isEmpty() : "танк не начинает бой";
            PhantomConsta.role=PhantomConstaModel.Role.DAMAGE;
            think(); assert log().isEmpty() : "ждём начала боя";
            boss.combat=true; boss.victim=owner; think(); assert log().equals("fight 300");
        """)

    def test_no_jump_in_dungeon(self):
        self.run_driver("""
            owner.x=9000; owner.unfit=true; think(); assert !log().contains("tele") && s.ending!=null;
            s.ending=null; owner.x=700; hero.unfit=true;
            for(int i=0;i<8;i++){think(); assert !log().contains("tele");}
            assert s.ending!=null;
        """)

    def test_keeps_up(self):
        self.run_driver("""
            owner.x=600; think(); assert log().equals("move 520"); owner.x=9000; think(); assert log().equals("halt tele 8920");
            owner.x=hero.x+700; for(int i=0;i<4;i++){think(); assert log().startsWith("move");} int tele=0; for(int i=0;i<3;i++){think(); if(log().startsWith("tele"))tele++;} assert tele==1 : "застрял";
            owner.teleporting=true; owner.x=90000; think(); assert log().equals("");""")

    def test_death(self):
        self.run_driver("""
            hero.dead=true; think(); assert log().equals("") && s.deaths==1; Clock.now+=119000; think(); assert !s.dying && s.deaths==1; hero.offered=true; think(); assert log().equals("revive"); hero.offered=false; Clock.now+=2000; think(); assert s.dying;
            s.dying=false; for(int i=0;i<2;i++){ hero.dead=false; think(); hero.dead=true; think(); } assert s.deaths==3 && s.dying : "место не по силам";""")

    def test_third_death_with_revive_offer(self):
        self.run_driver("""
            hero.stand=true;
            for (int i=1; i<=3; i++) {
                // Между подъёмом и следующей смертью тика ИИ нет.
                hero.dead=true; hero.offered=true; think();
                assert s.deaths==i;
                if (i<3) { assert !hero.dead && !s.dying && log().equals("revive"); }
                else { assert hero.dead && s.dying && log().isEmpty(); }
            }""")

    def test_revive_too_late(self):
        self.run_driver("""
            hero.dead=true; think(); Clock.now+=120001;
            hero.offered=true; think();
            assert s.deaths==1 && s.dying && log().isEmpty();""")

    def test_skills_come_back(self):
        self.run_driver("""assert hero.skills.equals(List.of(7,8)); PhantomAltsDriver.prepare(s); PhantomAltsDriver.restore(s); assert hero.skills.equals(List.of(1,2)); hero.skills.add(3); PhantomAltsDriver.restore(s); assert hero.skills.size()==3;""")

    def test_alone(self):
        self.run_driver("""
            s.owner=null; s.anchor=new Location(0,0,0);
            Monster raid=World.mob(100,60); raid.raid=true; Monster champion=World.mob(110,60); champion.champion=true; World.mob(120,70); World.mob(130,40); Monster taken=World.mob(140,60); taken.combat=true; taken.victim=new Player("other"); Monster hurt=World.mob(150,60); hurt.hp=50;
            think(); assert log().equals("") : "нет добычи по силам"; World.mob(500,60); World.mob(300,58); think(); assert log().equals("fight 300");
            hero.hp=40; think(); assert log().equals("sit"); hero.hp=80; think(); assert log().equals("") : "сидит до 85"; hero.hp=90; think(); assert log().equals("stand"); think(); assert log().equals("fight 300");
            hero.hp=40; raid.combat=true; raid.victim=hero; think(); assert log().equals("fight 100") : "напали — отбивается и раненый"; raid.victim=null; raid.combat=false; hero.hp=100;
            hero.peace=true; think(); assert log().equals(""); hero.peace=false; hero.x=1300; World.ALL.clear(); World.mob(1500,60); think(); assert log().equals("move 0") : "обратно к стоянке"; hero.x=1000; think(); assert log().equals("") : "моб за кругом";
            hero.karma=1; World.mob(900,60); think(); assert log().equals(""); hero.karma=0; s.rights.clear(); think(); assert log().equals("");""")

    def test_guide(self):
        """Хозяин вышел, пати осталась: идти за живым, а не за пешкой, и не за тем, кто ушёл в инстанс."""
        self.run_driver("""
            s.owner=null; s.anchor=new Location(0,0,0); Player bot=new Player("bot"); bot.live=false; bot.x=600; owner.x=800; hero.party=new Party(bot,bot,hero,owner); think(); assert log().equals("move 720");
            hero.x=100; think(); log(); assert s.anchor.x==100 : "стоянка идёт за пати"; owner.live=false; think(); assert log().equals("move 520"); owner.live=true; owner.unfit=true; think(); assert log().equals(""); hero.party=new Party(hero,hero,bot); think(); assert log().equals("") : "лидер он сам — у стоянки";""")


DRIVER = r"""
public class Check { static final StringBuilder LOG=new StringBuilder(); static void log(String s){ if(LOG.length()>0)LOG.append(' '); LOG.append(s); } static String log(){String s=LOG.toString();LOG.setLength(0);return s;}
    static PhantomAlts.Session s=new PhantomAlts.Session(); static void think(){ PhantomAltsDriver.think(s,Clock.now); }
    public static void main(String[] args){ Player hero=s.hero=new Player("hero"), owner=s.owner=new Player("owner"); hero.live=false; PhantomAltsDriver.prepare(s); // SCENARIO
    } }
class Clock{static long now=1000000;} enum Intention{IDLE,ATTACK,CAST,MOVE} enum ZoneId{PEACE}
class Location{int x,y,z;Location(int a,int b,int c){x=a;y=b;z=c;}}
class PhantomAlts{ static boolean unfit(Player p){return p.unfit;} static class Session{Player hero,owner;String ending;Location anchor;int deaths;boolean dying;List<Integer> skills;Set<PhantomAltsModel.Right> rights=EnumSet.allOf(PhantomAltsModel.Right.class);PhantomAltsDriver.State drive=new PhantomAltsDriver.State();boolean may(PhantomAltsModel.Right r){return rights.contains(r);}} }
class Ai{Intention intention=Intention.IDLE;Intention getIntention(){return intention;} void setIntentionIdle(){intention=Intention.IDLE;Check.log("halt");} void setIntentionMoveTo(Location l){Check.log("move "+l.x);}}
class WorldObject{int x,y,z;int getX(){return x;}int getY(){return y;}int getZ(){return z;} double calculateDistance2D(WorldObject o){return Math.abs(o.x-x);} double calculateDistance2D(Location o){return Math.abs(o.x-x);} double calculateDistance3D(WorldObject o){return Math.abs(o.x-x);}}
class Creature extends WorldObject{Ai ai=new Ai();boolean dead,combat;double hp=100;Ai getAI(){return ai;}boolean isDead(){return dead;}boolean isAlikeDead(){return dead;}boolean isInCombat(){return combat;}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}int getCurrentHpPercent(){return (int)hp;}int getCurrentMpPercent(){return 100;}}
class Monster extends Creature{int level;boolean raid,champion;WorldObject victim;int getLevel(){return level;}boolean isRaid(){return raid;}boolean isRaidMinion(){return false;}boolean isChampion(){return champion;}boolean isFakePlayer(){return false;}boolean isAutoAttackable(Player p){return true;}boolean isInsideZone(ZoneId z){return false;}}
class Auto{List<Integer> l;Auto(List<Integer> a){l=a;}List<Integer> getAutoSkills(){return l;}}
class Player extends Creature{String name;int pvp,karma;boolean live=true,unfit,teleporting,offered,peace,sitting,stand;WorldObject target;Party party;List<Integer> skills=new ArrayList<>(List.of(1,2));Player(String n){name=n;}
    int stock; Set<Integer> shots=new HashSet<>(); Set<Integer> getAutoSoulShot(){return shots;}
    void disableAutoShotsAll(){shots.clear();} void addAutoSoulShot(int id){shots.add(id);} Weapon getActiveWeaponItem(){return new Weapon();}
    Auto getAutoUseSettings(){return new Auto(skills);}int getPvpFlag(){return pvp;}int getKarma(){return karma;}boolean isTeleporting(){return teleporting;}boolean isReviveRequested(){return offered;}boolean isRevivingPet(){return false;}void reviveAnswer(int a){Check.log("revive"); if(stand){dead=false;offered=false;}}
    WorldObject getTarget(){return target;}void setTarget(WorldObject t){target=t;}boolean isCastingNow(){return false;}void abortAttack(){}void abortCast(){}void stopMove(Object o){}boolean isInParty(){return party!=null;}Party getParty(){return party;}boolean isInsideZone(ZoneId z){return peace;}int getLevel(){return 60;}
    void teleToLocation(Location l,boolean r){x=l.x;Check.log("tele "+l.x);}boolean isSitting(){return sitting;}void sitDown(){sitting=true;Check.log("sit");}void standUp(){sitting=false;Check.log("stand");}boolean isMoving(){return false;}void setRunning(){}}
class Party{Player leader;List<Player> all;Party(Player l,Player... p){leader=l;all=List.of(p);}List<Player> getMembers(){return all;}Player getLeader(){return leader;}boolean containsPlayer(Player p){return all.contains(p);}}
class World{static List<Monster> ALL=new ArrayList<>();static Monster mob(int x,int level){Monster m=new Monster();m.x=x;m.level=level;ALL.add(m);return m;}static List<Monster> getVisibleObjectsInRange(Player p,Class<Monster> c,int r){return ALL.stream().filter(m->p.calculateDistance2D(m)<=r).toList();}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(WorldObject a,WorldObject b){return true;}boolean canMoveToTarget(WorldObject a,WorldObject b){return true;}Location getValidLocation(WorldObject a,Location b){return b;}}
class PhantomNear{static PhantomNear getInstance(){return new PhantomNear();}boolean isLive(Player p){return p.live;}}
class PhantomHuntersConfig { static boolean HUNTER_ALTS_SHOTS; }
class PhantomTactics { static boolean professionTaunt(Player p,long now){Check.log("guard");return true;} }
class PhantomCompat { static void rechargeShots(Player p){Check.log("charge");} }
class Weapon { int getSpiritShotCount(){return 2;} int getSoulShotCount(){return 1;} }
class PhantomClassCombos{enum Mastery{VETERAN}} class PhantomHunterOutfit{
    static int shotId(Player p){return 11;} static long count(Player p,int id){return p.stock;}
    static List<Integer> testQueue(Player p,PhantomClassCombos.Mastery m){return List.of(7,8);}static WorldObject victimOf(Monster m){return m.victim;}static boolean isCaster(Player p){return p.stock>0;}}
class PhantomTemplate{enum Role{HEALER,BUFFER}} class PhantomConstaModel{enum Role{TANK,HEALER,BUFFER,DAMAGE}} class PhantomConsta{static PhantomConstaModel.Role role=PhantomConstaModel.Role.DAMAGE;static PhantomConstaModel.Role role(Player p){return role;}}
class PhantomSupport{static boolean act(Player p,Player o,PhantomTemplate.Role r,long now){Check.log("support");return true;}}
class PhantomCompanionManager{static void fight(Player p,Monster m){Check.log("fight "+m.x);}static void calmDown(Player p){}static boolean pickUpNear(Player p){return false;}}
"""
