# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""История мира: легенды, «Вестник» с архивом, традиции (docs/PHANTOMS.md). Настоящий код модуля на базе в памяти, со сбоем на каждом шаге."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import tempfile
import time
import unittest

from l2hub.worldtalk import WorldTalk

try:
    from .history_world import real, run_world
except ImportError:
    from history_world import real, run_world

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")
PATCH = ROOT / "patches/ct26_highfive/0684-herald-issues.patch"


class WorldHistoryTest(unittest.TestCase):
    def check(self, check, *breakage):
        """Проверка проходит, а с каждой поломкой — падает на assert: иначе она ничего не ловит."""
        result = run_world(self, check)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        with ThreadPoolExecutor(3) as pool:
            results = list(pool.map(lambda broken: run_world(self, check, [broken]), breakage))
        for broken, result in zip(breakage, results):
            with self.subTest(broken=broken[1]):
                self.assertNotEqual(result.returncode, 0, "поломка не замечена")
                self.assertIn("AssertionError", result.stderr, result.stderr[-3000:])

    def test_money(self):
        """Взнос, выплата, возврат: сбой или падение на любом шаге не плодит и не теряет адену, решение — одно."""
        self.check(MONEY, ("Pot", "WHERE purpose = ? AND state = 'HELD'\", purpose", "WHERE purpose = ?\", purpose"),
                   ("Pot", "return taken || held(purpose, payer.getObjectId());", "return taken;"),
                   ("Pot", "one(PhantomArchive.update(con, \"UPDATE l2hub_pot SET state = 'DONE'", "one(1 + 0 * PhantomArchive.update(\"UPDATE l2hub_pot SET state = 'DONE'"))

    def test_tradition_survives_any_crash(self):
        """Весь розыгрыш, праздник и турнир с падением сервера на каждом запросе."""
        self.check(CRASHES, ("Traditions", "int winner = PhantomTraditionModel.decided(stakes);", "int winner = 0;"))

    def test_tradition_rules(self):
        self.check(RULES, ("TraditionModel", "now <= (start + GRACE) ? Step.START : Step.MISSED", "Step.START"),
                   ("Traditions", "heirs();\n\t\t\tPhantomPot.sweep", "PhantomPot.sweep"),
                   ("Traditions", "next.absent() >= PhantomTraditionModel.ABSENT_MAX", "false"),
                   ("TraditionModel", "Math.max(now, tradition.next())", "now"))

    def test_tradition_people(self):
        """Кого зовут и ведут, у кого роль и сколько он платит."""
        self.check(PEOPLE, ("Traditions", "call.came && !busy ?", "true ?"), ("Traditions", "FIGHT_GRACE = 30000", "FIGHT_GRACE = 3000000"),
                   ("Traditions", "(why.isEmpty() || fits(World.getPlayer(entrant.who())))", "fits(World.getPlayer(entrant.who()))"),
                   ("Traditions", "if (prize != tradition.prize())", "if (false)"),
                   ("Traditions", "_waited.put(tradition.id(), tradition.next());\n\t\t\t\t\treturn;", "return;"),
                   ("Traditions", "(strangers >= STRANGERS) || ", ""),
                   ("Traditions", "(giveBack(tradition) > 0) || (tradition.stage()", "(tradition.stage()"),
                   ("Traditions", "stakes.stream().anyMatch(stake -> !\"HELD\".equals(stake.state()))", "false"),
                   ("Traditions", "PhantomArchive.plain(\"traditions\"", "PhantomArchive.run(\"traditions\""),
                   ("Traditions", "(entrant.who() != giver) && !gone", "(entrant.who() != tradition.organizer()) && !gone"))

    def test_legends(self):
        self.check(LEGENDS, ("Legends", "INSERT IGNORE INTO l2hub_legends", "REPLACE INTO l2hub_legends"),
                   ("LegendModel", "(now - rumor.at()) >= (days * DAY)", "false"),
                   ("LegendModel", "(hops <= HOPS_MAX) && ", ""),
                   ("Legends", "if (!secret(player) && !player.isInCombat()", "if (!player.isInCombat()"),
                   ("Legends", "final boolean first = !_records.containsKey(HEROES);", "final boolean first = false;"))

    def test_herald(self):
        self.check(HERALD, ("Herald", "paper != null ? paper.castles() : ", ""),
                   ("Herald", "if (day <= closed())\n\t\t{\n\t\t\tLOGGER", "if (false)\n\t\t{\n\t\t\tLOGGER"),
                   ("Herald", "|| ((reaper != null) && text.contains(reaper.getName()))", ""),
                   ("HeraldModel", "!note.rumor() && (note.section() != TALKS)", "true"),
                   ("HeraldModel", "case '<' -> '(';", ""), ("Herald", "if (_swept != today)", "if (_swept == 0)"),
                   ("HeraldModel", "if (grade >= BIG)", "if (false)"), ("Archive", "throw cause;", "throw e;"),
                   ("Herald", "WHERE day BETWEEN ? AND ? GROUP BY item", "WHERE day <> ? AND day <> ? GROUP BY item"))

    def test_legend_is_never_updated(self):
        for path in CORE.glob("*.java"):
            text = path.read_text(encoding="utf-8")
            for word in ("UPDATE l2hub_legends", "REPLACE INTO l2hub_legends", "UPDATE l2hub_herald SET"):
                self.assertNotIn(word, text, path.name)

    def test_wiring(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8")
        for key in ("HunterLegends", "HunterHerald", "HunterTraditions"):
            self.assertIn(f"\n{key} = False\n", ini)
        for cid in MODS:
            compat = real("Compat", cid)
            self.assertEqual((compat.count("static boolean purseReady()"), compat.count("static boolean purse(")), (1, 1), cid)
            # Где сумка и база не меняются вместе, денег у традиций нет.
            self.assertEqual("return PhantomTownLedger.purse(" in compat, cid == "ct26_highfive", cid)
        manager = real("HunterManager")
        # Закрыть номер и вернуть взносы надо и при выключенных охотниках.
        self.assertLess(manager.index("PhantomTraditions.getInstance().control("), manager.index("if (_wanted)", manager.index("PhantomKamaloka.getInstance().check(now)")))
        self.assertLess(manager.index("PhantomSiege.getInstance().drive("), manager.index("PhantomTraditions.getInstance().drive("))
        for name, call in (("Siege", "remember(battle, clan"), ("Raid", "PhantomLegends.getInstance().epicFailed("), ("Stories", "PhantomLegends.quarrel("),
                           ("Enchant", 'record("enchant"'), ("MarketMemory", "PhantomHerald.trade("), ("Chat", "PhantomLegends.getInstance().answer(")):
            self.assertIn(call, real(name))
        patch = PATCH.read_bytes()
        for call in (b"PhantomHerald.note(kind, text, who);", b"PhantomLegends.epicKilled(target, killer, text);", b"PhantomHerald.page(player, args)"):
            self.assertIn(call, patch)
        # Победу над эпиком пишет летопись каждой хроники: иначе о нём остались бы одни поражения.
        for cid in MODS[1:]:
            self.assertIn(b"PhantomLegends.epicKilled(target, killer, text);", (ROOT / "patches" / cid / "0684-legend-epics.patch").read_bytes())
        # Файл летописи у Mobius в CRLF, доски — в LF: патч обязан это сохранить.
        chronicle, board = patch.split(b"diff --git ")[1:]
        self.assertIn(b"note(kind, text, who);\r\n", chronicle)
        self.assertNotIn(b"\r", board)

    def test_brain_fact(self):
        with tempfile.TemporaryDirectory() as tmp:
            data = {"version": 1, "time": int(time.time() * 1000), "legends": [
                {"id": 4, "time": 1, "kind": "SIEGE", "title": "осада замка Giran", "outcome": "Замок остался за кланом Wolves.", "source": "запись осады",
                 "folk": {"Ada": "WINNER", "Bob": "LOSER", "Eve": "WITNESS"}}], "rumors": [{"legend": 4, "hops": 1, "time": 1, "name": "Newbie", "teller": "Ada"}]}
            (Path(tmp) / "L2HubLegends.json").write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
            talk = WorldTalk(Path(tmp), {})
            facts = {name: talk.text(name, message="слышал про осаду?") for name in ("Ada", "Bob", "Eve", "Newbie", "Stranger")}
            self.assertEqual(len(set(facts.values())), 5)
            for name in ("Ada", "Bob", "Eve"):
                self.assertIn("Итог: Замок остался за кланом Wolves.", facts[name])
            self.assertIn("слух от Ada", facts["Newbie"])
            self.assertNotIn("Wolves", facts["Newbie"])
            self.assertEqual(facts["Stranger"], "")
            self.assertEqual(talk.text("Ada", message="привет, как кач?"), "")
            self.assertEqual(talk.text("Ada", message="кто у нас герой?"), "")
            self.assertLess(max(map(len, facts.values())), 500)


MONEY = r"""
    static void reset(){PhantomTownStop.blocked.clear();world(4,10_000);sync();DatabaseFactory.fault(0,false,false);DatabaseFactory.down=false;}
    static final String P="tradition:1:5";
    static Player at(int id){return World.getPlayer(id);}
    interface Act {void run()throws Exception;}
    static void take()throws Exception{for(int i=1;i<=3;i++){
        final boolean taken=PhantomPot.take(at(i),P,100*i);
        // Ответ обязан совпасть с базой: по нему жителя пускают в участники.
        final long payer=i;assert taken==DatabaseFactory.rows("l2hub_pot").stream().anyMatch(r->r.get("payer").equals(payer)):"take "+i;
    }}
    /** Перезапуск или перезагрузка пешки: сумка снова из базы. */
    static void reload(boolean all){
        DatabaseFactory.down=false;
        for(Player p:World.list())if(all||PhantomTownStop.needsReload(p)){PhantomTownStop.blocked.remove(p);World.put(new Player(p.getObjectId(),p.getName()));}
    }
    public static void main(String[] a)throws Exception{
        quiet();
        int broke=0;
        for(int op=0;op<4;op++)for(int mode=0;mode<5;mode++)for(int step=1;step<60;step++){
            reset();
            final Act[] acts={Check::take,()->PhantomPot.pay(P,4),()->PhantomPot.refund(P),()->PhantomPot.deliver(Check::at)};
            if(op>0)take();
            if(op==3)PhantomPot.pay(P,4);
            // Последний вид: COMMIT прошёл, ответа нет, и переспросить базу сразу тоже не вышло.
            DatabaseFactory.fault(step,mode%2==1||mode==4,mode==2||mode==3);DatabaseFactory.again=mode==4?1:0;
            boolean crash=false;
            try{acts[op].run();}catch(SQLException e){}catch(Crash e){crash=true;}
            final boolean hit=DatabaseFactory.failAt==0;broke+=hit?1:0;
            assert bags()+pots()==40_000:op+"/"+mode+"/"+step+": "+bags()+"+"+pots();
            reload(crash);
            for(Player p:World.list())assert p.getAdena()==DatabaseFactory.bag(p.getObjectId()):p.getName()+" "+op+"/"+mode+"/"+step;
            // Повтор того же после сбоя, потом до конца: у каждой суммы один исход.
            DatabaseFactory.fault(0,false,false);
            acts[op].run();
            if(op==0){assert PhantomPot.stakes(P).size()==3;PhantomPot.pay(P,4);}
            if(op==1)assert PhantomPot.refund(P)==0;
            if(op==2)assert PhantomPot.pay(P,4)==0;
            for(int i=0;i<3;i++)PhantomPot.deliver(Check::at);
            assert pots()==0 && bags()==40_000 && PhantomPot.open().isEmpty();
            for(int i=1;i<=4;i++){
                final long want=op==2?10_000:i==4?10_600:10_000-100*i;
                assert at(i).getAdena()==want && DatabaseFactory.bag(i)==want:op+"/"+mode+"/"+step+" "+i+": "+at(i).getAdena();
            }
            if(!hit)break;
        }
        assert broke>60:broke;

        reset();
        // Два решения разом: второе опоздало.
        take();assert PhantomPot.pay(P,4)==3 && PhantomPot.pay(P,1)==0 && PhantomPot.refund(P)==0;
        assert PhantomPot.stakes(P).stream().allMatch(s->s.heir()==4&&s.state().equals("DUE"));
        // Получателя нет в мире или он в лавке — ждёт; ушёл насовсем — преемнику.
        assert PhantomPot.deliver(i->null)==0;at(4).shop=true;assert PhantomPot.deliver(Check::at)==0;
        assert PhantomPot.inherit(4,2)==3 && PhantomPot.deliver(Check::at)==3 && at(2).getAdena()==10_400;
        // Последнее не берём, лавочника и дважды одного не трогаем, без кошелька хроники денег нет.
        assert !PhantomPot.take(at(1),"x",at(1).getAdena()) && !PhantomPot.take(at(1),"x",0) && !PhantomPot.take(at(4),"x",5);
        final long before=at(3).getAdena();assert PhantomPot.take(at(3),"y",7) && PhantomPot.take(at(3),"y",7) && at(3).getAdena()==before-7;
        PhantomCompat.money=false;assert !PhantomPot.take(at(1),"z",5);
    }
"""

TRADITION = r"""
    static PhantomTraditions live;
    static Object get(String name){try{final var f=PhantomTraditions.class.getDeclaredField(name);f.setAccessible(true);return f.get(live);}catch(Exception e){throw new AssertionError(e);}}
    @SuppressWarnings("unchecked") static PhantomTraditionModel.Tradition only(){final var m=(Map<Integer,PhantomTraditionModel.Tradition>)get("_traditions");return m.isEmpty()?null:m.values().iterator().next();}
    static void restart(){sync();DatabaseFactory.down=false;PhantomTownStop.blocked.clear();for(Player p:World.list()){final Player q=new Player(p.getObjectId(),p.getName());q.exp=p.exp;World.put(q);}live=new PhantomTraditions();}
    static void pass(){live.control(World.list(),Clock.now);sync();for(Player p:World.list())if(PhantomTownStop.needsReload(p)){PhantomTownStop.blocked.remove(p);World.put(new Player(p.getObjectId(),p.getName()));}}
    static void go(long until,long step){while(Clock.now<until){Clock.now+=Math.min(step,until-Clock.now);pass();for(Player p:World.list())live.drive(p,Clock.now,false);}}
    static void begin(int count,PhantomTraditionModel.Kind kind,long prize){
        world(count,1_000_000);PhantomLifecycle.gone.clear();PhantomNews.posted.clear();PhantomHuntersConfig.HUNTER_TRADITIONS=true;PhantomHuntersConfig.HUNTER_TRADITIONS_MAX=1;PhantomRelations.friends=true;
        DatabaseFactory.fault(0,false,false);DatabaseFactory.down=false;PhantomTownStop.blocked.clear();
        final var date=ZonedDateTime.ofInstant(Instant.ofEpochMilli(Clock.now+DAY),ZoneId.systemDefault()).withHour(20).withMinute(0).withSecond(0).withNano(0);
        try{PhantomArchive.update("INSERT INTO l2hub_traditions (kind, organizer, name, place, x, y, z, weekday, minute, fee, prize, stage, next_at, held, missed, absent) VALUES (?, 1, 'BotA', 'Giran', 5000, 0, 0, ?, 1200, ?, ?, 'WAIT', ?, 0, 0, 0)",kind.name(),date.getDayOfWeek().getValue(),kind.fee()?2000L:0L,prize,date.toInstant().toEpochMilli());}catch(SQLException e){throw new AssertionError(e);}
        live=new PhantomTraditions();
    }
"""

CRASHES = TRADITION + r"""
    public static void main(String[] a){
        quiet();world(1,1);sync();
        final long start=Clock.now;int total=0;
        for(var kind:List.of(PhantomTraditionModel.Kind.RAFFLE,PhantomTraditionModel.Kind.HOLIDAY,PhantomTraditionModel.Kind.TOURNAMENT))for(int late=0;late<2;late++)for(int step=1;;step+=step<40?1:3){
            Clock.now=start;org.l2jmobius.commons.util.Rnd.random=new Random(step*0x9E3779B97F4A7C15L);begin(5,kind,20_000);pass();
            final long date=only().next();
            Clock.now=date-90*MIN;
            DatabaseFactory.fault(step,late==1,true);
            for(int i=0;i<30&&!DatabaseFactory.down;i++){Clock.now+=5*MIN;pass();for(Player p:World.list()){live.drive(p,Clock.now,false);if(p.getObjectId()==2)p.exp+=300;}}
            final boolean hit=DatabaseFactory.failAt==0;total+=hit?1:0;
            DatabaseFactory.fault(0,false,false);
            // Решение, принятое до падения, видно в базе; после него победитель другим не станет.
            final Set<Object> heirs=new HashSet<>();for(var r:DatabaseFactory.rows("l2hub_pot"))if(!r.get("state").equals("HELD")&&!r.get("heir").equals(r.get("payer")))heirs.add(r.get("heir"));
            assert bags()+pots()==5_000_000:kind+" "+late+"/"+step+": "+bags()+"+"+pots();
            if(hit)restart();
            org.l2jmobius.commons.util.Rnd.random=new Random(~step*0x9E3779B97F4A7C15L);
            for(int i=0;i<8;i++){Clock.now+=5*MIN;pass();for(Player p:World.list())live.drive(p,Clock.now,false);}
            go(date+3*60*MIN,30*MIN);
            assert pots()==0 && bags()==5_000_000:kind+" "+late+"/"+step+": "+DatabaseFactory.rows("l2hub_pot");
            for(Player p:World.list())assert p.getAdena()==DatabaseFactory.bag(p.getObjectId());
            if(kind!=PhantomTraditionModel.Kind.HOLIDAY){
                final Set<Object> got=new HashSet<>();for(var r:DatabaseFactory.rows("l2hub_pot"))if(!r.get("heir").equals(r.get("payer")))got.add(r.get("heir"));
                assert got.size()<=1 && got.containsAll(heirs):kind+" "+late+"/"+step+": "+heirs+" "+got;
                // В новости — тот, кто деньги и получил.
                for(String s:PhantomNews.posted)if(s.contains("победил")&&!got.isEmpty())assert s.contains(World.getPlayer(((Long)got.iterator().next()).intValue()).getName()+","):s+" "+got;
            }
            assert only().next()>date && only().stage()==PhantomTraditionModel.Stage.WAIT:kind+" "+late+"/"+step+" "+only();
            if(!hit)break;
        }
        assert total>150:total;
    }
"""

RULES = TRADITION + r"""
    static boolean news(String part){return PhantomNews.posted.stream().anyMatch(s->s.contains(part));}
    public static void main(String[] a)throws Exception{
        quiet();world(1,1);sync();
        // Обычный розыгрыш: за два часа собрали, постояли, один забрал весь банк, следующая дата через неделю в тот же час.
        begin(5,PhantomTraditionModel.Kind.RAFFLE,20_000);pass();
        long date=only().next();
        go(date-121*MIN,60*MIN);assert only().stage()==PhantomTraditionModel.Stage.WAIT && pots()==0;
        go(date-100*MIN,MIN);assert only().stage()==PhantomTraditionModel.Stage.OPEN && pots()==70_000:pots();
        assert news("зовёт на розыгрыш банка");
        final Player busy=World.getPlayer(3);busy.party=true;
        go(date+5*MIN,MIN);assert only().stage()==PhantomTraditionModel.Stage.RUN;
        assert World.getPlayer(1).teleported && Math.abs(World.getPlayer(1).x-5000)<=150 && busy.x==0;
        go(date+14*MIN,MIN);
        assert only().held()==1 && only().missed()==0 && only().next()==ZonedDateTime.ofInstant(Instant.ofEpochMilli(date),ZoneId.systemDefault()).plusWeeks(1).toInstant().toEpochMilli();
        assert pots()==0 && World.list().stream().filter(p->p.getAdena()>1_000_000).count()==1 && World.getPlayer(1).getAdena()==950_000;
        assert news("банк 70000 адены"):PhantomNews.posted;
        for(Player p:World.list())assert live.drive(p,Clock.now,false)==PhantomEvents.Drive.NONE;
        // Отстоял — назад на кач один раз; кто так и не пришёл или занят, того не трогаем.
        begin(5,PhantomTraditionModel.Kind.MEETING,0);pass();date=only().next();go(date+3*MIN,MIN);
        final Player fighter=World.getPlayer(2);fighter.party=true;
        assert live.drive(World.getPlayer(3),date+20*MIN,false)==PhantomEvents.Drive.DONE && live.drive(World.getPlayer(3),date+20*MIN,false)==PhantomEvents.Drive.NONE;
        assert live.drive(fighter,date+20*MIN,false)==PhantomEvents.Drive.NONE;

        // Сервер выключен с самого сбора и до послезавтра: взносы назад, дата — следующая неделя, а не прошедшая.
        begin(5,PhantomTraditionModel.Kind.RAFFLE,20_000);pass();date=only().next();
        go(date-100*MIN,MIN);assert pots()==70_000;
        Clock.now=date+2*DAY;restart();pass();
        assert only().missed()==1 && only().held()==0 && only().next()>Clock.now && only().next()-date>=6*DAY && pots()==0;
        for(Player p:World.list())assert p.getAdena()==1_000_000;
        assert news("не состоялось");
        // Месяц простоя не превращается в четыре встречи подряд.
        Clock.now+=30*DAY;restart();pass();assert only().missed()==2 && only().next()>Clock.now;

        // Организатор ушёл насовсем посреди сбора: роль у того, кто бывал, его деньги — ему же, адена вся на месте.
        begin(5,PhantomTraditionModel.Kind.RAFFLE,20_000);
        pass();date=only().next();go(date-100*MIN,MIN);
        PhantomArchive.update("UPDATE l2hub_tradition_folk SET visits = 3 WHERE who = ?",4);restart();
        PhantomLifecycle.gone.add("BotA");World.drop(World.getPlayer(1));
        pass();Clock.now+=MIN;pass();
        assert only().organizer()==4 && only().name().equals("BotD") && news("теперь собирает BotD"):only();
        PhantomHuntersConfig.HUNTER_TRADITIONS=false;go(Clock.now+20*MIN,MIN);
        assert pots()==0 && bags()==5_000_000 && DatabaseFactory.bag(4)==1_050_000 && only().stage()==PhantomTraditionModel.Stage.WAIT:DatabaseFactory.bag(4);
        assert (Boolean)get("_idle");

        // Ушёл последний, кто мог принять: традиции нет, взносы вернулись.
        begin(1,PhantomTraditionModel.Kind.MEETING,0);pass();PhantomLifecycle.gone.add("BotA");go(Clock.now+MIN,MIN/2);
        assert only()==null && news("больше не собираются");

        // Дважды не явился — роль переходит; сон сервера прогулом не считается.
        begin(5,PhantomTraditionModel.Kind.MEETING,0);pass();date=only().next();
        PhantomArchive.update("REPLACE INTO l2hub_tradition_folk (tradition, who, name, visits, occurrence, start_score, score) VALUES (?, 2, 'BotB', 5, 0, 0, 0)",only().id());restart();
        final Player lazy=World.getPlayer(1);World.drop(lazy);
        go(date,10*MIN);assert only().missed()==1 && only().absent()==1 && only().organizer()==1;
        go(date+7*DAY,30*MIN);assert only().organizer()==2 && only().absent()==0:only();

        // Не набралось — следующая дата, а не та же самая.
        begin(2,PhantomTraditionModel.Kind.RAFFLE,20_000);pass();date=only().next();go(date+MIN,MIN);
        assert only().next()>date && pots()==0 && bags()==2_000_000 && news("не набралось");

        // Тайного не зовут, живой не участвует, хроника без общей транзакции заводит только встречи.
        begin(5,PhantomTraditionModel.Kind.MEETING,0);final Player reaper=new Player(9,"Reaper",1_000_000);World.put(reaper);PhantomManager.live.add("BotE");
        pass();date=only().next();go(date-60*MIN,MIN);
        assert DatabaseFactory.rows("l2hub_tradition_folk").size()==4:DatabaseFactory.rows("l2hub_tradition_folk");
        PhantomManager.live.clear();
        PhantomCompat.money=false;world(6,1_000_000);PhantomHuntersConfig.HUNTER_TRADITIONS_MAX=4;live=new PhantomTraditions();
        for(int i=0;i<6;i++){Clock.now+=DAY;pass();}
        final var made=DatabaseFactory.rows("l2hub_traditions");
        assert made.size()==4 && made.stream().allMatch(r->r.get("kind").equals("MEETING")&&r.get("prize").equals(0L)):made;
        PhantomCompat.money=true;world(6,1_000_000);live=new PhantomTraditions();
        for(int i=0;i<4;i++){Clock.now+=DAY;pass();}
        assert DatabaseFactory.rows("l2hub_traditions").stream().map(r->r.get("kind")).distinct().count()==4:DatabaseFactory.rows("l2hub_traditions");

        // Календарь: переход часов не сдвигает вечер, строго после.
        final ZoneId zone=ZoneId.systemDefault();
        final long sunday=ZonedDateTime.of(2026,10,25,20,0,0,0,zone).toInstant().toEpochMilli();
        final long next=PhantomTraditionModel.next(7,1200,sunday,zone);
        assert Instant.ofEpochMilli(next).atZone(zone).getHour()==20 && next-sunday==7*DAY+60*MIN;
        assert PhantomTraditionModel.next(7,1200,sunday-1,zone)==sunday;
    }
"""

PEOPLE = TRADITION + r"""
    static void purse(int who,long adena)throws SQLException{PhantomArchive.update("UPDATE items SET count = ? WHERE owner_id = ?",adena,who);}
    static void visited(int who,int visits)throws SQLException{PhantomArchive.update("REPLACE INTO l2hub_tradition_folk (tradition, who, name, visits, occurrence, start_score, score) VALUES (?, ?, ?, ?, 0, 0, 0)",only().id(),who,World.getPlayer(who).getName(),visits);}
    public static void main(String[] a)throws Exception{
        quiet();world(1,1);sync();
        final var NONE=PhantomEvents.Drive.NONE;final var FIGHTS=PhantomEvents.Drive.FIGHTS;final var DONE=PhantomEvents.Drive.DONE;
        // Кто всю встречу провёл в пати с живым или в рейде, того её конец не трогает; кого вели, но потом позвали в пати, — тоже.
        begin(6,PhantomTraditionModel.Kind.MEETING,0);pass();long date=only().next();
        World.getPlayer(2).party=true;PhantomRaid.raid.add("BotC");
        go(date+5*MIN,MIN);final Player late=World.getPlayer(4);assert live.drive(late,Clock.now,false)==FIGHTS;PhantomMeetings.gone.add(late.getName());assert live.drive(late,Clock.now,false)==NONE;PhantomMeetings.gone.clear();PhantomOutcast.on=late.getName();assert live.drive(late,Clock.now,false)==NONE:"сняли со сцены";PhantomOutcast.on="";assert live.drive(late,Clock.now,false)==FIGHTS&&live.awaits(late);late.party=true;assert live.drive(late,Clock.now,false)==NONE;
        Clock.now=date+11*MIN;pass();late.party=false;
        for(int i:new int[]{2,3,4})assert live.drive(World.getPlayer(i),Clock.now,false)==NONE:i;
        assert live.drive(World.getPlayer(5),Clock.now,false)==DONE&&!live.awaits(late);PhantomRaid.raid.clear();

        // Красного в город не ведём и в новую дату не берём; ждёт живой, враг или проклятое оружие — тоже не до встречи.
        begin(6,PhantomTraditionModel.Kind.MEETING,0);pass();date=only().next();PhantomRed.on.add("BotF");
        go(date+5*MIN,MIN);final Player red=World.getPlayer(2),called=World.getPlayer(3);
        assert DatabaseFactory.rows("l2hub_tradition_folk").stream().noneMatch(r->r.get("name").equals("BotF")):DatabaseFactory.rows("l2hub_tradition_folk");
        assert live.drive(red,Clock.now,false)==FIGHTS;PhantomRed.on.add("BotB");assert live.drive(red,Clock.now,false)==NONE&&live.drive(called,Clock.now,true)==NONE;
        Clock.now=date+11*MIN;pass();assert live.drive(red,Clock.now,false)==NONE&&live.drive(called,Clock.now,false)==NONE;PhantomRed.on.clear();

        // Застали в бою с мобом: полминуты добивает, потом бросает и уходит, хотя флаг боя ещё висит. Дерётся с персонажем — не трогаем.
        begin(6,PhantomTraditionModel.Kind.MEETING,0);pass();date=only().next();go(date-MIN,MIN);
        final Player mob=World.getPlayer(2),duel=World.getPlayer(3),flagged=World.getPlayer(4);
        mob.combat=duel.combat=flagged.combat=true;mob.target=new org.l2jmobius.gameserver.entity.WorldObject();duel.target=mob;flagged.pvp=1;
        Clock.now=date+1000;pass();
        assert live.drive(mob,Clock.now,false)==NONE && live.drive(mob,Clock.now+20_000,false)==NONE && mob.x==0;
        assert live.drive(mob,Clock.now+31_000,false)==FIGHTS && mob.teleported && live.drive(mob,Clock.now+33_000,false)==FIGHTS && mob.x==5000;
        assert live.drive(duel,Clock.now,false)==NONE && live.drive(duel,Clock.now+60_000,false)==NONE && live.drive(flagged,Clock.now+60_000,false)==NONE;

        // Организатор ушёл насовсем, а сервер только поднялся и в мире никого: традиция жива, роль у самого частого.
        begin(5,PhantomTraditionModel.Kind.MEETING,0);pass();visited(3,1);visited(4,6);restart();PhantomLifecycle.gone.add("BotA");
        final List<Player> all=World.list();all.forEach(World::drop);
        pass();assert only()!=null && only().organizer()==4:only();all.forEach(World::put);
        // Из бывавших никого не осталось — вот теперь всё.
        final int old=only().id();for(Player p:all)PhantomLifecycle.gone.add(p.getName());Clock.now+=MIN;pass();assert (only()==null || only().id()!=old) && PhantomNews.posted.stream().anyMatch(n->n.contains("больше не собираются")):only();

        // Обеднел за неделю — платит долю от нынешнего кошелька, и записано столько же.
        begin(5,PhantomTraditionModel.Kind.RAFFLE,500_000);purse(1,600_000);restart();pass();date=only().next();go(date-119*MIN,MIN);
        assert only().prize()==30_000 && only().fee()==3_000 && DatabaseFactory.bag(1)==570_000:only()+" "+DatabaseFactory.bag(1);
        assert DatabaseFactory.rows("l2hub_traditions").get(0).get("prize").equals(30_000L);
        // Совсем не по карману две даты подряд — роль переходит, а не «не состоялся» каждую неделю.
        begin(5,PhantomTraditionModel.Kind.RAFFLE,500_000);purse(1,1_000);pass();visited(2,2);restart();pass();date=only().next();
        go(date,10*MIN);assert only().absent()==1 && only().organizer()==1 && PhantomNews.posted.stream().anyMatch(s->s.contains("нет денег")):only();
        go(date+7*DAY,30*MIN);assert only().organizer()==2:only();
        go(date+14*DAY+15*MIN,5*MIN);assert only().held()==1 && pots()==0:only();

        // Свои первыми, чужих на дату не больше трёх, хоть мир и большой.
        begin(60,PhantomTraditionModel.Kind.RAFFLE,20_000);PhantomRelations.friends=false;PhantomRelations.pals.addAll(List.of("BotB","BotC","BotD","BotE","BotF"));
        pass();date=only().next();go(date-20*MIN,MIN/2);
        final List<Long> came=DatabaseFactory.rows("l2hub_tradition_folk").stream().map(r->(Long)r.get("who")).sorted().toList();
        assert came.size()==9 && came.subList(0,6).equals(List.of(1L,2L,3L,4L,5L,6L)):came;
        PhantomRelations.pals.clear();PhantomRelations.friends=true;

        // Живой сказал «приду»: организатор зовёт к началу и рад пришедшему; кто передумал или не дошёл — тому ни слова.
        begin(5,PhantomTraditionModel.Kind.MEETING,0);pass();date=only().next();final Player rain=new Player(50,"Rain",10),snow=new Player(51,"Snow",10),lost=new Player(52,"Lost",10);
        assert !live.visit(only().id(),rain,true,date-3*DAY) && !live.visit(77,rain,true,date-MIN);
        go(date-100*MIN,MIN);assert live.today(date-MIN).size()==1 && live.visit(only().id(),rain,true,date-MIN) && live.visit(only().id(),snow,true,date-MIN) && live.visit(only().id(),lost,true,date-MIN);
        live.visit(only().id(),snow,false,date-MIN);assert live.visits(only().id(),rain) && !live.visits(only().id(),snow);
        rain.x=snow.x=only().x();rain.y=snow.y=only().y();lost.x=only().x()+5000;for(Player p:List.of(rain,snow,lost)){p.exp=10_000;World.put(p);}
        go(date+12*MIN,MIN);final var told=PhantomCompanionManager.said;
        assert only().held()==1 && told.stream().filter(s->s.startsWith("BotA -> Rain")).count()==2 && told.stream().filter(s->s.startsWith("BotA -> Lost")).count()==1 && told.stream().noneMatch(s->s.contains("Snow")):told;
        assert PhantomRelations.kept.equals(List.of("BotA Rain")) && live.today(date+12*MIN).isEmpty():PhantomRelations.kept;
        for(Player p:List.of(rain,snow,lost))World.drop(p);

        // Подарки внесены не все, праздник не объявлен, ключ выключили: деньги назад, проход успокоился.
        begin(5,PhantomTraditionModel.Kind.HOLIDAY,20_000);pass();date=only().next();go(date-125*MIN,30*MIN);
        assert PhantomPot.take(World.getPlayer(1),only().purpose()+":0",5_000) && pots()==5_000;
        PhantomHuntersConfig.HUNTER_TRADITIONS=false;go(Clock.now+2*MIN,MIN);
        assert pots()==0 && DatabaseFactory.bag(1)==1_000_000 && (Boolean)get("_idle") && only().next()>date:pots();
        // Упали между возвратом и записью: на эту дату второй раз не собирают и без банка не играют.
        begin(5,PhantomTraditionModel.Kind.RAFFLE,20_000);pass();date=only().next();go(date-125*MIN,30*MIN);
        assert PhantomPot.take(World.getPlayer(1),only().purpose(),5_000);PhantomPot.refund(only().purpose());
        go(date-100*MIN,MIN);assert only().next()>date && only().stage()==PhantomTraditionModel.Stage.WAIT && pots()==0 && bags()==5_000_000:only();

        // Таблицы завести не вышло — проход не застревает навсегда.
        begin(5,PhantomTraditionModel.Kind.MEETING,0);final var ready=PhantomArchive.class.getDeclaredField("_ready");ready.setAccessible(true);ready.set(null,false);
        DatabaseFactory.lost=true;Clock.now+=MIN;live.control(World.list(),Clock.now);sync();
        DatabaseFactory.lost=false;Clock.now+=MIN;pass();assert only()!=null && !((java.util.concurrent.atomic.AtomicBoolean)get("_busy")).get();

        // Роль перешла посреди сбора: новый организатор платил взнос и играет наравне, прежний свой же банк не выиграет.
        final Set<Object> winners=new HashSet<>();
        for(int i=0;i<16;i++){
            begin(3,PhantomTraditionModel.Kind.RAFFLE,20_000);pass();date=only().next();go(date-100*MIN,MIN);assert only().stage()==PhantomTraditionModel.Stage.OPEN;
            PhantomLifecycle.gone.add("BotA");World.drop(World.getPlayer(1));Clock.now+=MIN;pass();assert only().organizer()==2:only();
            go(date+12*MIN,MIN);assert pots()==0 && bags()==3_000_000;
            for(var r:DatabaseFactory.rows("l2hub_pot"))winners.add(r.get("heir"));
        }
        assert winners.equals(Set.of(2L,3L)):winners;
    }
"""

LEGENDS = r"""
    static PhantomLegends live(){return PhantomLegends.getInstance();}
    static void restart(){sync();PhantomLegends.SingletonHolder.INSTANCE=new PhantomLegends();PhantomHerald.SingletonHolder.INSTANCE=new PhantomHerald();for(int i=0;i<2;i++){live().control(World.list(),Clock.now);sync();}}
    static void spread(int times){for(int i=0;i<times;i++){Clock.now+=5*MIN;live().control(World.list(),Clock.now);sync();}}
    static Object outcome(){return DatabaseFactory.rows("l2hub_legends").get(0).get("outcome");}
    public static void main(String[] a){
        quiet();final var all=world(8,10);final Player reaper=new Player(9,"Reaper",10);World.put(reaper);
        PhantomHuntersConfig.HUNTER_HERALD=false;
        restart();DatabaseFactory.updated.clear();
        final List<Folk> folk=List.of(new Folk(1,"BotA",Role.WINNER),new Folk(2,"BotB",Role.LOSER),new Folk(3,"BotC",Role.WITNESS));
        live().siege(3,"Giran",Clock.now-30*MIN,Clock.now,"Foxes","Wolves",false,folk);
        live().siege(3,"Giran",Clock.now-30*MIN,Clock.now,"Foxes","Liars",false,List.of());sync();
        final String official="Замок перешёл от клана Foxes к клану Wolves, бой шёл 30 мин.";
        assert outcome().equals(official):outcome();
        // Один бой, три рассказа; новичок пока ничего не знает.
        final String ask="слышал про осаду?";
        final String won=live().answer(all.get(0),ask),lost=live().answer(all.get(1),ask),saw=live().answer(all.get(2),ask);
        assert new HashSet<>(List.of(won,lost,saw)).size()==3 && saw.contains(official) && live().answer(all.get(5),ask)==null;
        assert live().answer(all.get(0),"привет")==null && live().answer(all.get(0),"кто герой?")==null && live().answer(reaper,ask)==null;
        spread(40);
        final var rumors=DatabaseFactory.rows("l2hub_rumors");
        assert rumors.size()==5 && rumors.stream().noneMatch(r->r.get("name").equals("Reaper")||r.get("teller").equals("Reaper")):rumors;
        assert rumors.stream().allMatch(r->(Long)r.get("hops")<=PhantomLegendModel.HOPS_MAX);
        final String heard=live().answer(all.get(5),ask);
        assert heard!=null && !heard.contains("Wolves") && heard.contains((String)rumors.stream().filter(r->r.get("name").equals("BotF")).findFirst().get().get("teller")):heard;
        assert PhantomChat.said.size()>=5 && outcome().equals(official) && DatabaseFactory.rows("l2hub_legends").size()==1;
        assert !DatabaseFactory.updated.contains("l2hub_legends");
        // Мозгам — то же самое: роли и слухи, тайного нет.
        final String json=live().json(Clock.now);
        assert json.contains("\"BotB\":\"LOSER\"") && json.contains("\"name\":\"BotF\"") && !json.contains("Reaper"):json;
        // Перезапуск ничего не теряет. Через неделю слух стёрся, легенда у бывших там осталась.
        restart();assert live().answer(all.get(5),ask).equals(heard) && live().answer(all.get(1),ask).equals(lost);
        Clock.now+=8*DAY;spread(3);
        assert live().answer(all.get(5),ask)==null && DatabaseFactory.rows("l2hub_rumors").isEmpty();
        assert live().answer(all.get(1),ask).equals(lost) && outcome().equals(official);

        // Дальше третьего пересказа слух не идёт: каждый раз в городе только двое.
        final Legend legend=live().legend(1);
        assert PhantomLegendModel.news(legend,7,null,3) && !PhantomLegendModel.news(legend,7,null,4) && !PhantomLegendModel.news(legend,1,null,1);
        assert !PhantomLegendModel.news(legend,7,new Rumor(1,7,"x","y",1,0),2) && PhantomLegendModel.news(legend,7,new Rumor(1,7,"x","y",3,0),1);

        // Прежние герои — не новость, новый и повторный — легенда.
        world(4,10);Hero.HEROES.put(2,new org.l2jmobius.gameserver.util.StatSet("BotB",1));
        restart();sync();assert DatabaseFactory.rows("l2hub_legends").isEmpty():DatabaseFactory.rows("l2hub_legends");
        Hero.HEROES.put(3,new org.l2jmobius.gameserver.util.StatSet("BotC",2));Hero.HEROES.put(9,new org.l2jmobius.gameserver.util.StatSet("Reaper",1));World.put(reaper);
        spread(3);spread(3);restart();
        assert DatabaseFactory.rows("l2hub_legends").size()==1 && ((String)outcome()).startsWith("BotC — герой"):DatabaseFactory.rows("l2hub_legends");
        // Рекорд: первый — точка отсчёта, побитый — легенда, меньший не пишется.
        for(int[] r:new int[][]{{12,1},{11,2},{14,2},{14,3}})live().record("enchant",r[0],r[1],"Bot"+(char)('A'+r[1]-1),"Лучшая заточка: +"+r[0]);
        sync();
        final var records=DatabaseFactory.rows("l2hub_legends").stream().filter(r->r.get("kind").equals("RECORD")).toList();
        assert records.size()==1 && records.get(0).get("folk").equals("2:WINNER:BotB,1:LOSER:BotA") && live().records().size()==1:records;
        // База моргнула — легенда допишется, и одна.
        for(int step=1;step<4;step++)for(int late=0;late<2;late++){
            DatabaseFactory.fault(step,late==1,false);live().add("retry:"+step+late,Kind.EPIC,Clock.now,"","т","и","с",folk);sync();final String mark="retry:"+step+late;
            assert DatabaseFactory.rows("l2hub_legends").stream().filter(r->r.get("mark").equals(mark)).count()==1:mark;
        }
        // Полка: мелкое и старое уходит первым. Длинное не роняет запись.
        final List<Legend> many=new ArrayList<>();for(int i=1;i<=6;i++)many.add(new Legend(i,"m"+i,i<4?Kind.QUARREL:Kind.SIEGE,i,"","","","",List.of()));
        assert PhantomLegendModel.surplus(many,4).equals(List.of(1,2));
        live().add("long",Kind.EPIC,Clock.now,"п".repeat(200),"т".repeat(500),"и".repeat(900),"с".repeat(200),folk);sync();
        assert DatabaseFactory.rows("l2hub_legends").stream().anyMatch(r->r.get("mark").equals("long"));
        // Выключили — молчит, но не забыл.
        PhantomHuntersConfig.HUNTER_LEGENDS=false;assert live().answer(all.get(1),"рекорд?")==null;
        PhantomHuntersConfig.HUNTER_LEGENDS=true;assert live().answer(all.get(1),"рекорд?")!=null;
        for(boolean en:new boolean[]{false,true})for(Role role:Role.values())for(Kind kind:Kind.values()){
            final String text=PhantomLegendModel.tell(new Legend(1,"m",kind,0,"","T","O","S",folk),role,"Bob",new Rumor(1,1,"Bob","Ann",2,0),en);
            assert !text.contains("%") && text.contains("T") && text.matches("(?s).*[а-я].*")!=en:text;
        }
    }
"""

HERALD = r"""
    static String page(String args){final String html=PhantomHerald.page(null,("_bbshubpaper "+args).strip().split(" "));assert html!=null:args;assert html.length()<9000:args+": "+html.length();return html;}
    static void turn(){PhantomHerald.getInstance().control(Clock.now);sync();}
    static void restart(){sync();PhantomLegends.SingletonHolder.INSTANCE=new PhantomLegends();PhantomHerald.SingletonHolder.INSTANCE=new PhantomHerald();PhantomLegends.getInstance().control(World.list(),Clock.now);turn();}
    static String day(){return String.valueOf(PhantomHeraldModel.day(Clock.today()));}
    static int count(String text,String part){return text.split(java.util.regex.Pattern.quote(part),-1).length-1;}
    public static void main(String[] a){
        quiet();world(5,10);World.put(new Player(9,"Reaper",10));
        ClanTable.CLANS.put(1,new Clan(1,"Wolves"));ClanTable.CLANS.put(2,new Clan(2,"Foxes"));
        final Castle giran=new Castle("Giran",1);org.l2jmobius.gameserver.managers.CastleManager.CASTLES.add(giran);
        restart();
        PhantomHerald.note("siege_taken","Клан Wolves взял печать замка Giran!","Wolves");
        PhantomHerald.note("clan_war","Война: «Foxes» против «Wolves»",null);
        PhantomHerald.note("level","BotA достиг 76-го уровня","BotA");
        PhantomHerald.note("thanatos","Пешки собирают охоту","BotA");PhantomHerald.note("raid_killed","Рейд-босс X убит: пешка Reaper","пешка Reaper");PhantomHerald.note("enchant","x","Reaper");PhantomHerald.note("unknown","x",null);
        PhantomHerald.note("enchant","BotB заточил <a action=\"bypass _x\">Sword</a> & \"y\" на +9","BotB");
        final List<Folk> folk=List.of(new Folk(1,"BotA",Role.WINNER),new Folk(2,"BotB",Role.LOSER),new Folk(3,"BotC",Role.WITNESS));
        PhantomLegends.getInstance().siege(1,"Giran",Clock.now-30*MIN,Clock.now,"Foxes","Wolves",false,folk);sync();
        final Legend legend=PhantomLegends.getInstance().legend(1);
        PhantomHerald.getInstance().rumor(legend,new Rumor(1,4,"BotD","BotA",2,Clock.now));
        PhantomHerald.trade(57,3,100);PhantomHerald.trade(57,1,500);PhantomHerald.trade(1,2,Long.MAX_VALUE);PhantomHerald.trade(8,0,5);
        Clock.now+=10*MIN;turn();
        final String first=day();String front=page("");
        assert DatabaseFactory.rows("l2hub_herald").stream().anyMatch(r->r.get("legend").equals(1L)&&r.get("section").equals(2L)&&r.get("grade").equals(3L));
        assert front.contains("Главное · ") || front.contains("Кланы · ");
        assert front.contains("Замки: Giran — Wolves") && front.contains("номер пишется") && !front.contains("Reaper") && !front.contains("охоту"):front;
        // Чужой текст командой не станет, ссылки — только числа.
        assert front.contains("(a action='bypass _x')Sword(/a) + 'y'") && !front.contains("bypass _x\""):front;
        assert front.contains("bypass _bbshubpaper legend 1\"") && front.contains("bypass _bbshubpaper who 1\"") && front.contains("bypass _bbshubpaper clan 1\""):front;
        // Слух: отдельной рубрикой, другим цветом и со словом «Слух»; на первой полосе его нет.
        final String rumors=page(first+" 5");
        assert !front.contains("8F86A8") && !front.contains("Слух · ") && rumors.contains("8F86A8") && rumors.contains("Слух · ") && !rumors.contains("Wolves"):rumors;
        final String talks=page(first+" 6");
        assert talks.contains("BotA (победитель)") && talks.contains("BotB (проигравший)"):talks;
        final String story=page("legend 1");
        assert story.contains("Официальный итог: Замок перешёл от клана Foxes к клану Wolves") && story.contains("Источник: запись осады") && story.contains("who 2\""):story;
        final String market=page("market "+first);
        assert market.contains("Сделок: 2, оборот: 800") && market.contains("в среднем 200") && market.contains("день ещё идёт") && count(market,"Сделки")==2:market;
        assert page("records").contains("Самая крупная сделка") && page("who 2").contains("BotB") && page("clan 2").contains("Foxes");
        // Мусор в ссылке — не ошибка.
        for(String junk:List.of("99999999 9 9","20261399","-5","who x","legend 77","clan 0","market 1","archive 500","\"><a"))page(junk);

        // Полночь: номер закрыт. Замок сменил владельца, клан переименован, летопись ушла вперёд — старый номер тот же.
        Clock.now=ZonedDateTime.ofInstant(Instant.ofEpochMilli(Clock.now),ZoneId.systemDefault()).plusDays(1).withHour(0).withMinute(1).toInstant().toEpochMilli();
        turn();final String yesterday=day();
        final List<String> old=List.of(page(first),page(first+" 2"),page(first+" 5"),page("market "+first));
        assert old.get(0).contains("номер закрыт") && old.get(0).contains("Замки: Giran — Wolves");
        giran.owner=2;ClanTable.CLANS.get(1).name="Dogs";
        PhantomHerald.note("siege_taken","Клан Foxes взял печать замка Giran!","Foxes");Clock.now+=6*MIN;turn();
        assert page("").contains("Замки: Giran — Foxes");
        restart();
        assert old.equals(List.of(page(first),page(first+" 2"),page(first+" 5"),page("market "+first)));
        assert page("clan 1").contains("Клан Dogs") && page("clan 1").contains("Клан Wolves взял печать");
        // Опоздавшее в закрытый номер не попадает.
        final long now=Clock.now;final int rows=DatabaseFactory.rows("l2hub_herald").size();
        Clock.now-=30*MIN;PhantomHerald.note("siege_taken","Клан Foxes взял печать замка Aden!","Foxes");sync();Clock.now=now;
        assert DatabaseFactory.rows("l2hub_herald").size()==rows && old.get(0).equals(page(first));

        // Сервер простоял через полночь: незакрытый день закроется при старте.
        Clock.now+=3*DAY;assert page(yesterday).contains("номер пишется");restart();assert page(yesterday).contains("номер закрыт");
        // База моргнула ровно при закрытии — закроется со следующим сбросом, а не через сутки.
        Clock.now+=DAY;PhantomHerald.note("level","Дневная","BotA");sync();final String blink=day();Clock.now+=DAY;
        DatabaseFactory.down=true;turn();DatabaseFactory.down=false;Clock.now+=6*MIN;turn();assert page(blink).contains("номер закрыт");
        assert page("archive").contains(first) && page("archive").contains("Архив, номеров: 3"):page("archive");
        // Предел номера: мелочи не вытесняют крупное, товаров в закрытом дне не больше полусотни.
        for(int i=0;i<400;i++)PhantomHerald.note("level","Мелочь "+"ы".repeat(400)+i,null);
        for(int i=0;i<300;i++)PhantomHerald.note("enchant","Заточка "+i,null);
        for(int i=0;i<200;i++)PhantomHerald.note("siege_taken","Клан Foxes взял печать "+"ы".repeat(400),"Foxes");
        for(int i=1;i<=80;i++)PhantomHerald.trade(100+i,1,i);
        sync();final String full=day();
        final var notes=DatabaseFactory.rows("l2hub_herald").stream().filter(r->r.get("day").equals(Long.valueOf(full))).toList();
        // День из мелочей и заточек вечернюю осаду не вытеснил, а номер всё равно конечен.
        assert notes.size()==PhantomHeraldModel.NOTES_MAX+PhantomHeraldModel.BIG_MAX && notes.stream().filter(r->r.get("grade").equals(3L)).count()==PhantomHeraldModel.BIG_MAX:notes.size();
        assert notes.stream().filter(r->r.get("grade").equals(1L)).count()==PhantomHeraldModel.SMALL_MAX:notes.size();
        page(full);page(full+" 4 7");page("clan 2");
        Clock.now+=DAY;turn();
        final var goods=DatabaseFactory.rows("l2hub_herald_trade").stream().filter(r->r.get("day").equals(Long.valueOf(full))).toList();
        assert goods.size()==51 && goods.stream().mapToLong(r->(Long)r.get("adena")).sum()==80*81/2:goods.size();
        assert page("market "+full).contains("Сделок: 80, оборот: 3 240");
        // Соединения нет (у Mobius это RuntimeException) — сделки дня дождутся базы.
        PhantomHerald.trade(57,7,10);DatabaseFactory.lost=true;Clock.now+=6*MIN;turn();DatabaseFactory.lost=false;Clock.now+=6*MIN;turn();
        assert page("market "+day()).contains("Сделок: 1, оборот: 70"):page("market "+day());
        // База не ответила — доска покажет прежнюю газету; старше срока номера уходят.
        DatabaseFactory.down=true;assert PhantomHerald.page(null,new String[]{"_bbshubpaper"})==null;DatabaseFactory.down=false;
        PhantomHuntersConfig.HUNTER_HERALD_DAYS=7;Clock.now+=6*DAY;turn();
        assert DatabaseFactory.rows("l2hub_herald").stream().noneMatch(r->r.get("day").equals(Long.valueOf(first))) && DatabaseFactory.rows("l2hub_herald").stream().anyMatch(r->r.get("day").equals(Long.valueOf(full)));
        PhantomHuntersConfig.HUNTER_HERALD=false;assert PhantomHerald.page(null,new String[]{"_bbshubpaper"})==null;
    }
"""


if __name__ == "__main__":
    unittest.main()