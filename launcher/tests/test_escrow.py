# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Резерв оплаты и награда за голову ПК. Настоящий код кассы, кошелька High Five и наград; база — маленький SQL в памяти.

Проверка денег одна на все сценарии: обрыв перед каждым обращением к базе и после него, всех видов, и сумма аден до и после сходится.
"""
import json
from pathlib import Path
import re
import unittest

from l2hub import brain

try:
    from .test_brain_party_promise import hunter, request
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_brain_party_promise import hunter, request
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


def nested(src, owner, *names):
    """В одном файле нет импорта вложенных имён: пишем полностью."""
    for name in names:
        src = re.sub(rf"(?<![\w.]){name}(?=\b)", f"{owner}.{name}", src)
    return src


def money():
    """Касса и кошелёк — ровно то, что едет на сервер. Кому сказали, что выплата — не доход с охоты, помнит Income."""
    escrow, call = body(source("Escrow")), "PhantomHunterManager.getInstance().paid(player, amount);"
    assert escrow.count(call) == 1, "выплата кассы попала в доход с охоты"
    income = "class Income{static final java.util.Map<Integer,Long> paid=new java.util.concurrent.ConcurrentHashMap<>();static void add(Player player,long amount){paid.merge(player.getObjectId(),amount,Long::sum);}static long of(Player player){return paid.getOrDefault(player.getObjectId(),0L);}}"
    return "\n".join((escrow.replace(call, "Income.add(player, amount);"), body(source("EscrowModel")), body(source("TownLedger", "ct26_highfive")), income))


def bounty():
    src = nested(body(source("Bounty")), "PhantomEscrow", "Deal", "Paid", "Share")
    src = nested(src, "PhantomBountyModel", "Tie")
    src = re.sub(r"(?<![\w.])tr\(", "PhantomText.tr(", src).replace("public final class", "class").replace("private PhantomBounty()", "PhantomBounty()")
    return src + body(source("BountyModel"))


class EscrowTest(unittest.TestCase):
    def test_every_break(self):
        run_java(self, IMPORTS + ESCROW + ENGINE + WORLD + "class PhantomText{static String tr(String s){return s;}}\n" + money())

    def test_bounty(self):
        run_java(self, IMPORTS + BOUNTY + ENGINE + WORLD + PEOPLE + money() + bounty())

    def test_wiring(self):
        for cid in MODS:
            compat = source("Compat", cid)
            self.assertIn(f"static final boolean ESCROW = {'true' if cid == 'ct26_highfive' else 'false'};", compat, cid)
            self.assertEqual(compat.count("static boolean wallet(Player player, long delta, PhantomEscrow.Work work)"), 1, cid)
        manager = source("HunterManager")
        # Расчёт не зависит от охотников в мире и от ключа, отряд — только при них.
        control, wanted = manager.index("PhantomBounty.getInstance().control(now)"), manager.index("\n\t\tif (_wanted)\n")
        self.assertLess(control, wanted)
        self.assertLess(wanted, manager.index("PhantomBounty.getInstance().posse(onSpots, now)"))
        self.assertIn("PhantomBounty.getInstance().tempts(hunter, pk)", source("Pk"))
        # Одна касса: заявки денег идут только через неё.
        self.assertNotRegex(source("Bounty"), r"addAdena|reduceAdena|addItem|destroyItem")

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "bounties"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("HunterBounties", False, ["ct26_highfive"]))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for line in ("HunterBounties = False", "HunterBountyDays = 3", "HunterBountyShare = 10"):
            self.assertIn(f"\n{line}\n", ini)
            self.assertIn(f'"{line.split()[0]}", {line.split()[-1].lower()})', config)

    def test_lines_have_english(self):
        speech, text, src, board, model = source("Speech"), source("Text"), source("Bounty"), source("BountyBoard"), source("BountyModel")
        lines = [part for row in src.splitlines() if "_LINES = {" in row for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 6)
        lines += re.findall(r'PhantomSpeech\.format\("([^"]+)"', src)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)
        shown = re.findall(r'(?<!\w)tr\("([^"]+)"', src + board) + re.findall(r'return "([^"]+)"', model) + list(re.findall(r'back\(\) \? "([^"]+)" : "([^"]+)"', src)[0])
        self.assertGreater(len(shown), 30)
        for line in shown:
            self.assertIn(f'EN.put("{line}"', text)

    def test_brain_stranger(self):
        """Награда за голову не делает незнакомого старым приятелем."""
        b = hunter()
        for channel, wrong in (("whisper", "по прежней пати"), ("initiative", "по игре ты его помнишь"), ("event", "об уговоре")):
            with self.subTest(channel=channel):
                data = request(channel=channel)
                data["player"]["bounty"] = 50000
                prompt = b.phantom_prompt(data)
                self.assertIn("50000 аден", prompt)
                self.assertNotIn(wrong, prompt)
                data["player"]["pact"] = "pause"
                self.assertIn(wrong, b.phantom_prompt(data))

    def test_brain(self):
        self.assertIn("50000 аден", brain.bounty_fact(50000))
        for junk in (None, 0, -5, "много", True, 1.5):
            self.assertEqual(brain.bounty_fact(junk), "")


IMPORTS = r"""
import java.math.BigInteger;
import java.sql.*;
import java.lang.reflect.Proxy;
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.*;
"""

ESCROW = r"""
class Check {
    static Player ann, bob, cat, dan;
    static long now;
    static final long START=5000;

    static void world(){
        Db.wipe(); World.clear(); now=1000;
        ann=new Player(1,"Ann",3000); bob=new Player(2,"Bob",2000); cat=new Player(3,"Cat",0); dan=new Player(4,"Dan",0);
        try{PhantomEscrow.create();}catch(SQLException e){throw new AssertionError(e);}
    }
    /** Где лежат деньги по базе. */
    static long money(){return Db.sum("items","count")+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static void same(String where){assert money()==START:where+": "+money()+" of "+START;}

    /** Процесс убит: в памяти пусто, сумки читаются из базы. */
    static void reboot(){
        PhantomTownStop.blocked.clear(); World.clear();
        ann=ann.reload(); bob=bob.reload(); cat=cat.reload(); dan=dan.reload();
    }
    /** Замороженный перечитывает сумку, остальных сохраняет обычный автосейв: старое число в памяти показало бы копию или потерю. */
    static void settleDown(){
        if(PhantomTownStop.blocked.contains(ann))ann=ann.reload(); else ann.updateDatabase();
        if(PhantomTownStop.blocked.contains(bob))bob=bob.reload(); else bob.updateDatabase();
        if(PhantomTownStop.blocked.contains(cat))cat=cat.reload(); else cat.updateDatabase();
        if(PhantomTownStop.blocked.contains(dan))dan=dan.reload(); else dan.updateDatabase();
    }
    static PhantomEscrow.Split all(Player... who){
        return (con,total)->{
            final long[] shares=PhantomEscrowModel.split(total,who.length);
            final List<PhantomEscrow.Share> list=new ArrayList<>();
            for(int i=0;i<shares.length;i++)list.add(new PhantomEscrow.Share(who[i].id,who[i].name,shares[i]));
            return list;
        };
    }
    static long deal()throws SQLException{final var open=PhantomEscrow.open("test");return open.isEmpty()?0:open.get(0).id();}

    interface Steps{void run()throws SQLException;}
    /** Двое скинулись, третьему — часть, потом всё третьему и четвёртому, повтор расчёта, выдача. */
    static void paid()throws SQLException{
        PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);
        PhantomEscrow.hold(bob,201,"test",9,"Pike",9000,now);
        final long id=deal();
        if(id!=0){
            PhantomEscrow.settle(id,(con,total)->List.of(new PhantomEscrow.Share(cat.id,"Cat",Math.min(100,total))),false,now);
            PhantomEscrow.settle(id,all(cat,dan),true,now);
            assert PhantomEscrow.settle(id,all(dan),true,now)==-1;
        }
        PhantomEscrow.payOut(now);
    }
    /** Никто не пришёл: каждому своё. */
    static void expired()throws SQLException{
        PhantomEscrow.hold(ann,3000,"test",9,"Pike",5000,now);
        PhantomEscrow.hold(bob,200,"test",9,"Pike",9000,now);
        PhantomEscrow.hold(ann,1,"test",9,"Pike",9000,now);
        PhantomEscrow.sweep(5000);
    }

    static int breaks(String name,Steps steps,boolean returns)throws SQLException{
        int runs=0;
        for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();
                Db.arm(fault,at);
                boolean killed=false;
                try{steps.run();}
                catch(Killed e){killed=true;}
                catch(SQLException | RuntimeException e){/* база не ответила: вызывающий повторит */}
                final boolean fired=Db.fired;
                Db.arm(Db.Fault.NONE,0);
                final String where=name+" "+fault+" at "+at;
                if(killed)reboot(); else settleDown();
                same(where+", after the break");
                // Пока не вышел срок, каждая адена на месте; потом у любой суммы исход один.
                PhantomEscrow.payOut(now);same(where+", paid out");
                PhantomEscrow.sweep(10000);settleDown();PhantomEscrow.sweep(10001);settleDown();
                same(where+", swept");
                assert PhantomEscrow.open("test").isEmpty() && Db.sum("l2hub_escrow_part","rest")==0 && Db.sum("l2hub_escrow_due","rest")==0:where;
                assert PhantomEscrow.audit(20000)==0:where;
                assert ann.purse()+bob.purse()+cat.purse()+dan.purse()==START:where;
                assert ann.purse()==Db.purse(1) && bob.purse()==Db.purse(2) && cat.purse()==Db.purse(3) && dan.purse()==Db.purse(4):where;
                final long got=cat.purse()+dan.purse();
                if(returns)assert ann.purse()==3000 && bob.purse()==2000:where;
                else assert Set.of(0L,100L,201L,300L,501L).contains(got):where+" "+got;
                if(!fired)break;
                runs++;
            }
        }
        return runs;
    }

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Без обрывов: точные доли до последней адены.
        world();paid();
        assert ann.purse()==2700 && bob.purse()==1799 && cat.purse()==301 && dan.purse()==200:cat.purse()+" "+dan.purse();
        world();expired();
        assert ann.purse()==3000 && bob.purse()==2000 && Db.count("l2hub_escrow_part")==2;

        final int a=breaks("paid",Check::paid,false), b=breaks("expired",Check::expired,true);
        assert a>300 && b>200:a+" "+b;

        // Отказы: нет аден, ноль, просроченное, вне игры, заморожен — ничего не записано.
        world();
        assert !PhantomEscrow.hold(ann,3001,"test",9,"Pike",5000,now) && !PhantomEscrow.hold(ann,0,"test",9,"Pike",5000,now) && !PhantomEscrow.hold(ann,-5,"test",9,"Pike",5000,now);
        assert !PhantomEscrow.hold(ann,5,"test",9,"Pike",1000,now);
        World.players.remove(1);assert !PhantomEscrow.hold(ann,5,"test",9,"Pike",5000,now);World.players.put(1,ann);
        assert Db.count("l2hub_escrow")==0 && ann.purse()==3000;
        assert PhantomEscrow.hold(ann,5,"test",9,"Pike",5000,now) && !PhantomEscrow.hold(bob,5,"test",9,"Pike",9000,5000);
        assert PhantomEscrow.open("test").get(0).expires()==5000;
        // Больше, чем есть, не платим.
        final long id=deal();
        try{PhantomEscrow.settle(id,(con,total)->List.of(new PhantomEscrow.Share(3,"Cat",6)),true,now);throw new AssertionError();}catch(SQLException expected){}
        same("overpay");assert deal()==id;
        assert PhantomEscrow.settle(id,(con,total)->List.of(),true,now)==0 && deal()==id;

        // Получатель вне игры — ждёт; вошёл — получил. Плательщик вне игры — возврат ждёт его.
        world();
        PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);
        World.players.remove(3);
        assert PhantomEscrow.settle(deal(),all(cat),true,now)==300 && PhantomEscrow.payOut(now).isEmpty();same("offline");
        PhantomTownStop.blocked.add(cat);World.players.put(3,cat);assert PhantomEscrow.payOut(now).isEmpty();
        PhantomTownStop.blocked.clear();assert PhantomEscrow.payOut(now).size()==1 && cat.purse()==300 && PhantomEscrow.payOut(now).isEmpty();
        // Второй проход влез между чтением «ждёт» и выдачей: платит только один.
        world();
        PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);PhantomEscrow.settle(deal(),all(cat),true,now);
        final int[] twice={0};
        PhantomStoreSafety.between=()->{PhantomStoreSafety.between=null;try{twice[0]=PhantomEscrow.payOut(now).size();}catch(SQLException e){throw new AssertionError(e);}};
        assert PhantomEscrow.payOut(now).isEmpty() && twice[0]==1 && cat.purse()==300 && Db.purse(3)==300;same("two passes");
        // Адена с нуля: клиенту показана новая стопка, а не только сообщение.
        world();
        PhantomEscrow.hold(ann,3000,"test",9,"Pike",5000,now);assert ann.bag.cash==null;
        PhantomEscrow.sweep(5000);assert ann.purse()==3000 && ann.shown==ann.bag.cash;
        // Проверка схемы не прошла: расчёт записан, выдача ждёт перезапуска.
        world();
        final List<String> warned=new ArrayList<>();final Logger log=Logger.getLogger("PhantomEscrow");
        log.setUseParentHandlers(false);log.setLevel(Level.WARNING);
        log.addHandler(new Handler(){public void publish(LogRecord r){warned.add(r.getMessage());}public void flush(){}public void close(){}});
        PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);PhantomTownSchema.ok=false;PhantomEscrow.payOut(now);assert warned.isEmpty();
        assert !PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now) && PhantomEscrow.settle(deal(),all(cat),true,now)==300 && PhantomEscrow.payOut(now).isEmpty() && PhantomEscrow.payOut(now).isEmpty();same("wallet off");
        // В логе одна причина, а не строка каждые полминуты.
        assert warned.size()==1 && warned.get(0).contains("1 payments wait"):warned;
        PhantomTownSchema.ok=true;assert PhantomEscrow.payOut(now).size()==1 && cat.purse()==300;
        // Предел адены: влезает часть, остальное ждёт.
        world();
        PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);
        bob.set(Inventory.MAX_ADENA-120);final long before=money();
        PhantomEscrow.settle(deal(),all(bob),true,now);
        final long known=Income.of(bob);final var part=PhantomEscrow.payOut(now);
        assert Income.of(bob)==known+120:"в доход не идёт ровно выданное";
        assert part.size()==1 && part.get(0).amount()==120 && part.get(0).left()==180 && PhantomEscrow.payOut(now).isEmpty() && money()==before;
        bob.set(1000);assert PhantomEscrow.payOut(now).get(0).amount()==180 && bob.purse()==1180 && Income.of(bob)==known+300;
        // Номер достался новому персонажу: чужих денег он не получит, а удалённый унёс свои с собой.
        world();
        PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);PhantomEscrow.settle(deal(),all(cat),true,now);
        Db.set("characters","charId",3,"createDate","2026-02-02");
        assert PhantomEscrow.payOut(now).isEmpty() && cat.purse()==0;
        assert PhantomEscrow.audit(now+1)==0 && Db.sum("l2hub_escrow_due","rest")==300;
        assert PhantomEscrow.audit(now+90000000L)==0 && Db.sum("l2hub_escrow_due","rest")==0 && Db.sum("l2hub_escrow_due","gone")==300;
        // Старое убирается, недосдача видна.
        assert PhantomEscrow.audit(now+70L*86400000)==0 && Db.count("l2hub_escrow")==0 && Db.count("l2hub_escrow_part")==0;
        world();PhantomEscrow.hold(ann,300,"test",9,"Pike",5000,now);Db.set("l2hub_escrow_part","payer",1,"rest",299L);assert PhantomEscrow.audit(now)==1;
        // Делёж.
        assert Arrays.equals(PhantomEscrowModel.split(10,3),new long[]{4,3,3}) && Arrays.equals(PhantomEscrowModel.split(2,3),new long[]{2}) && PhantomEscrowModel.split(5,0).length==0;
        final Random random=new Random(7);
        for(int i=0;i<2000;i++){
            final long[] rests=random.longs(1+random.nextInt(6),1,1+(1L<<random.nextInt(2,59))).toArray();
            final long total=Arrays.stream(rests).sum(), pay=random.nextLong(total+1);
            final long[] taken=PhantomEscrowModel.take(rests,pay);
            assert Arrays.stream(taken).sum()==pay;
            for(int k=0;k<rests.length;k++)assert taken[k]>=0 && taken[k]<=rests[k];
        }
    }
}
"""

ENGINE = r"""
class Killed extends Error{}
/** Ровно тот SQL, на котором написаны касса и кошелёк: незнакомый запрос — ошибка теста, а не тихий пропуск. */
class Db {
    enum Fault{NONE,THROW,KILL,DOWN,LOST_ACK,LOST_ACK_DOWN,KILL_AFTER}
    static Map<String,List<Map<String,Object>>> data=new TreeMap<>();
    static long ids; static int step, at; static Fault fault=Fault.NONE; static boolean fired, down;
    static void wipe(){data=new TreeMap<>();ids=0;arm(Fault.NONE,0);}
    static void arm(Fault f,int n){fault=f;at=n;step=0;fired=false;down=false;}
    static Map<String,List<Map<String,Object>>> copy(Map<String,List<Map<String,Object>>> from){
        final Map<String,List<Map<String,Object>>> to=new TreeMap<>();
        from.forEach((k,v)->{final List<Map<String,Object>> rows=new ArrayList<>();v.forEach(r->rows.add(new HashMap<>(r)));to.put(k,rows);});
        return to;
    }
    static List<Map<String,Object>> rows(String t){return data.computeIfAbsent(t,x->new ArrayList<>());}
    static long sum(String t,String c){return rows(t).stream().mapToLong(r->((Number)r.getOrDefault(c,0L)).longValue()).sum();}
    static int count(String t){return rows(t).size();}
    static long purse(int owner){return bag(owner,57);}
    static long bag(int owner,int item){return rows("items").stream().filter(r->((Number)r.get("owner_id")).intValue()==owner&&((Number)r.get("item_id")).intValue()==item).mapToLong(r->((Number)r.get("count")).longValue()).sum();}
    static void set(String t,String key,long id,String c,Object v){rows(t).stream().filter(r->((Number)r.get(key)).longValue()==id).forEach(r->r.put(c,v));}

    /** Обрыв до обращения или, для COMMIT и записи, сразу после него. */
    static void before()throws SQLException{
        if(down)throw new SQLException("the database is down");
        step++;
        if((step!=at)||fault==Fault.NONE)return;
        fired=true;
        switch(fault){
            case THROW->throw new SQLException("lost");
            case DOWN->{down=true;throw new SQLException("down");}
            case KILL->throw new Killed();
            default->{}
        }
    }
    static void after()throws SQLException{
        if((step!=at)||!fired)return;
        switch(fault){
            case LOST_ACK->throw new SQLException("no answer");
            case LOST_ACK_DOWN->{down=true;throw new SQLException("no answer, down");}
            case KILL_AFTER->throw new Killed();
            default->{}
        }
    }
    static <T> T proxy(Class<T> type,java.lang.reflect.InvocationHandler h){return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},h));}
    static class Tx{Map<String,List<Map<String,Object>>> work;boolean auto=true;}
    static Connection connect()throws SQLException{
        before();after();
        final Tx tx=new Tx();tx.work=copy(data);
        return proxy(Connection.class,(o,m,a)->{
            switch(m.getName()){
                case "setNetworkTimeout":return null;
                case "setAutoCommit":assert !(boolean)a[0];tx.auto=false;return null;
                case "prepareStatement":before();after();return prepare(tx,(String)a[0]);
                case "createStatement":return proxy(Statement.class,(s,n,b)->{
                    if(n.getName().equals("executeUpdate")){
                        final Matcher c=Pattern.compile("CREATE TABLE IF NOT EXISTS (\\w+) .*ENGINE=InnoDB").matcher((String)b[0]);
                        assert c.matches():b[0];before();rows(c.group(1));tx.work=copy(data);after();
                    }
                    return n.getReturnType()==int.class?0:null;
                });
                case "commit":before();assert !tx.auto;data=copy(tx.work);after();return null;
                case "rollback":before();tx.work=copy(data);after();return null;
                case "close":return null;
                default:throw new AssertionError(m);
            }
        });
    }
    static final Pattern COND=Pattern.compile("(\\w+)(>=|<=|=|<|>)(\\?|'[^']*'|\\d+)");
    static class Args{final Map<Integer,Object> v=new HashMap<>();int next=1;
        Object read(String token){
            if(token.equals("?")){assert v.containsKey(next):next;return v.get(next++);}
            if(token.startsWith("'"))return token.substring(1,token.length()-1);
            return token.equals("NULL")?null:(Object)Long.parseLong(token);
        }}
    static int compare(Object a,Object b){
        if(a instanceof Number x && b instanceof Number y)return Long.compare(x.longValue(),y.longValue());
        return String.valueOf(a).compareTo(String.valueOf(b));
    }
    static Predicate<Map<String,Object>> where(String text,Args args){
        Predicate<Map<String,Object>> all=r->true;
        for(String one:text.split(" AND ")){
            final Matcher c=COND.matcher(one.strip());assert c.matches():one;
            final String col=c.group(1), op=c.group(2);final Object want=args.read(c.group(3));
            all=all.and(r->{
                final Object have=r.get(col);if(have==null)return false;
                final int d=compare(have,want);
                return switch(op){case "="->d==0;case ">"->d>0;case "<"->d<0;case ">="->d>=0;default->d<=0;};
            });
        }
        return all;
    }
    static PreparedStatement prepare(Tx tx,String sql){
        final Args args=new Args();final long[] key=new long[1];
        return proxy(PreparedStatement.class,(o,m,a)->{
            final String name=m.getName();
            if(name.startsWith("set")&&(a.length==2)){args.v.put((int)a[0],a[1]);return null;}
            switch(name){
                case "setQueryTimeout":case "close":return null;
                case "getGeneratedKeys":return table(List.of("k"),List.of(Map.of("k",key[0])));
                case "executeUpdate":{before();args.next=1;final int n=write(tx,sql,args,key);if(tx.auto)data=copy(tx.work);after();return n;}
                case "executeQuery":{before();args.next=1;final ResultSet rs=read(tx,sql,args);after();return rs;}
                default:throw new AssertionError(m);
            }
        });
    }
    static ResultSet read(Tx tx,String sql,Args args){
        if(sql.contains("information_schema.TABLES"))return table(List.of("n"),data.containsKey(args.v.get(1))?List.of(Map.of("n","x")):List.of());
        final Matcher s=Pattern.compile("SELECT ([\\w,]+) FROM (\\w+)(?: WHERE (.*?))?( ORDER BY id)?( FOR UPDATE( WAIT 2)?)?").matcher(sql);
        assert s.matches():sql;
        final List<Map<String,Object>> found=new ArrayList<>();
        final Predicate<Map<String,Object>> fit=s.group(3)==null?r->true:where(s.group(3),args);
        for(Map<String,Object> r:tx.work.getOrDefault(s.group(2),List.of()))if(fit.test(r))found.add(new HashMap<>(r));
        return table(List.of(s.group(1).split(",")),found);
    }
    static ResultSet table(List<String> columns,List<? extends Map<String,?>> rows){
        final int[] at={-1};
        return proxy(ResultSet.class,(o,m,a)->{
            if(m.getName().equals("next"))return ++at[0]<rows.size();
            if(m.getName().equals("close"))return null;
            final Object v=rows.get(at[0]).get(a[0] instanceof Integer i?columns.get(i-1):(String)a[0]);
            return switch(m.getName()){case "getInt"->((Number)v).intValue();case "getLong"->((Number)v).longValue();case "getString"->v==null?null:v.toString();default->throw new AssertionError(m);};
        });
    }
    static int write(Tx tx,String sql,Args args,long[] key)throws SQLException{
        Matcher s=Pattern.compile("INSERT INTO (\\w+) \\(([\\w,]+)\\) VALUES \\((.*)\\)").matcher(sql);
        if(s.matches()){
            final String[] cols=s.group(2).split(","), vals=s.group(3).split(",");assert cols.length==vals.length:sql;
            final Map<String,Object> row=new HashMap<>();
            for(int i=0;i<cols.length;i++)row.put(cols[i],args.read(vals[i]));
            final List<Map<String,Object>> rows=tx.work.computeIfAbsent(s.group(1),x->new ArrayList<>());
            if(row.get("open_key")!=null)for(Map<String,Object> r:rows)if(row.get("open_key").equals(r.get("open_key")))throw new SQLException("duplicate");
            if(!s.group(1).equals("items")){row.put("id",key[0]=++ids);for(String zero:List.of("closed","gone","paid"))row.putIfAbsent(zero,0L);}
            rows.add(row);return 1;
        }
        s=Pattern.compile("UPDATE (\\w+) SET (.*?) WHERE (.*)").matcher(sql);
        if(s.matches()){
            final Map<String,Object> to=new HashMap<>();
            for(String one:s.group(2).split(",")){final String[] pair=one.split("=");to.put(pair[0],args.read(pair[1]));}
            final Predicate<Map<String,Object>> fit=where(s.group(3),args);int n=0;
            for(Map<String,Object> r:tx.work.getOrDefault(s.group(1),List.of()))if(fit.test(r)){r.putAll(to);n++;}
            return n;
        }
        s=Pattern.compile("DELETE FROM (\\w+) WHERE (.*)").matcher(sql);assert s.matches():sql;
        final List<Map<String,Object>> rows=tx.work.computeIfAbsent(s.group(1),x->new ArrayList<>());final int was=rows.size();
        rows.removeIf(where(s.group(2),args));return was-rows.size();
    }
}
class DatabaseFactory{static Connection getConnection()throws SQLException{return Db.connect();}}
class DatabaseFactoryWait implements AutoCloseable{DatabaseFactoryWait(){}DatabaseFactoryWait(boolean fresh){}public void close(){}}
"""

WORLD = r"""
enum ItemProcessType{BUY,SELL,FEE,REWARD,TRANSFER}
class Stock{Item cash;long getAdena(){return cash==null?0:cash.n;}}
class Clan{final int id;final Stock stock=new Stock();Clan(int id){this.id=id;}int getId(){return id;}String getName(){return "Clan"+id;}int getAllyId(){return 0;}Stock getWarehouse(){return stock;}}
class Augmentation{int getAugmentationId(){return 1;}void applyBonus(Player p){}}
class Npc{}
class Item {
    final int objectId,id;long n;Item(int objectId,int id,long n){this.objectId=objectId;this.id=id;this.n=n;}
    int getObjectId(){return objectId;}int getId(){return id;}long getCount(){return n;}
    boolean isStackable(){return id<5000;}boolean equipped;boolean isEquipped(){return equipped;}boolean isAugmented(){return false;}int getLocationSlot(){return 0;}
    ItemTemplate getTemplate(){return new ItemTemplate(id);}int getEnchantLevel(){return 0;}Object getItemType(){return "HEAVY";}
    boolean setAugmentation(Augmentation b){throw new AssertionError();}
    static Item restoreFromDb(int owner,ResultSet rs)throws SQLException{return new Item(rs.getInt("object_id"),rs.getInt("item_id"),rs.getLong("count"));}
}
class Inventory {
    static final long MAX_ADENA=100000;
    /** Кроме адены: вещи с номером до 5000 — стопкой, дальше — поштучно. */
    static final int PAPERDOLL_CHEST=0;Item getPaperdollItem(int slot){return slot==0?null:owner.worn;}long getInventoryItemCount(int id,int enchant){return owner.has(id);}
    final Player owner;Item cash;final List<Item> goods=new ArrayList<>();int slots=80;Inventory(Player p){owner=p;}void updateDatabase(){owner.updateDatabase();}
    List<Item> getAllItemsByItemId(int id){return goods.stream().filter(i->i.id==id).toList();}
    Item getItemByItemId(int id){return id==57?cash:goods.stream().filter(i->i.id==id).findFirst().orElse(null);}Item getAdenaInstance(){return cash;}
    Item getItemByObjectId(int id){return cash!=null&&cash.objectId==id?cash:goods.stream().filter(i->i.objectId==id).findFirst().orElse(null);}
    Item addItem(ItemProcessType t,Item it,Player p,Object ref){if(it.id!=57){assert getItemByItemId(it.id)==null||!it.isStackable();goods.add(it);return it;}assert cash==null;return cash=it;}
    boolean validateCapacityByItemId(int id,long n){return goods.size()<slots||(id<5000&&getItemByItemId(id)!=null);}boolean validateWeightByItemId(int id,long n){return true;}
}
class Creature{Player asPlayer(){return null;}}
/** Ловушка: сама не игрок, бьёт за хозяина. */
class Trap extends Creature{final Player owner;Trap(Player p){owner=p;}Player asPlayer(){return owner;}}
class InventoryUpdate{final List<Item> fresh=new ArrayList<>();void addNewItem(Item i){fresh.add(i);}void addModifiedItem(Item i){fresh.add(i);}}
class Player extends Creature {
    boolean cursed;Item shown;Player asPlayer(){return this;}boolean isCursedWeaponEquipped(){return cursed;}
    void sendInventoryUpdate(InventoryUpdate u){shown=u.fresh.get(0);}
    final int id;final String name;final Inventory bag=new Inventory(this);
    boolean pawn,offline,dead;int karma,flag,pk,level=40,clan,ally;String account,ip;Party party;final Set<Integer> friends=new HashSet<>();final List<String> said=new ArrayList<>();
    static int serial=1000;
    Player(int id,String name,long purse){
        this.id=id;this.name=name;account=name;ip="10.0.0."+id;World.players.put(id,this);
        final Map<String,Object> row=new HashMap<>();row.put("charId",(long)id);row.put("char_name",name);row.put("account_name",account);row.put("createDate","2026-01-0"+id);Db.rows("characters").add(row);
        if(purse>0){bag.cash=new Item(++serial,57,purse);Db.rows("items").add(new HashMap<>(Map.of("owner_id",(long)id,"object_id",(long)serial,"item_id",57L,"count",purse,"loc","INVENTORY")));}
    }
    private Player(Player old){
        id=old.id;name=old.name;account=old.account;ip=old.ip;pawn=old.pawn;level=old.level;karma=old.karma;pk=old.pk;clan=old.clan;ally=old.ally;friends.addAll(old.friends);
        for(Map<String,Object> r:Db.rows("items"))if(((Number)r.get("owner_id")).intValue()==id){
            final Item it=new Item(((Number)r.get("object_id")).intValue(),((Number)r.get("item_id")).intValue(),((Number)r.get("count")).longValue());
            if(it.id==57)bag.cash=it;else bag.goods.add(it);
        }
        World.players.put(id,this);PhantomTownStop.blocked.remove(old);
    }
    Player reload(){return new Player(this);}
    /** Обычное сохранение Mobius: число из памяти. */
    void updateDatabase(){if(bag.cash!=null)Db.set("items","object_id",bag.cash.objectId,"count",bag.cash.n);for(Item i:bag.goods)Db.set("items","object_id",i.objectId,"count",i.n);}
    Item put(int item,long n){final Item i=new Item(++serial,item,n);bag.goods.add(i);Db.rows("items").add(new HashMap<>(Map.of("owner_id",(long)id,"object_id",(long)serial,"item_id",(long)item,"count",n,"loc","INVENTORY")));return i;}
    long has(int item){return item==57?purse():bag.goods.stream().filter(i->i.id==item).mapToLong(i->i.n).sum();}
    void set(long n){bag.cash.n=n;updateDatabase();}
    long purse(){return bag.cash==null?0:bag.cash.n;}long getAdena(){return purse();}
    Inventory getInventory(){return bag;}int getObjectId(){return id;}String getName(){return name;}
    boolean isOnline(){return World.players.get(id)==this;}boolean isInOfflineMode(){return offline;}
    boolean destroyItem(ItemProcessType t,Item it,Player p,boolean b){throw new AssertionError();}
    boolean destroyItem(ItemProcessType t,Item it,int n,Npc npc,boolean b){throw new AssertionError();}
    boolean destroyItem(ItemProcessType t,Item it,long n,Player p,boolean b){if(!bag.goods.contains(it)||it.n<n)return false;it.n-=n;if(it.n==0)bag.goods.remove(it);return true;}
    void broadcastUserInfo(){}
    int getPkKills(){return pk;}int getPvpFlag(){return flag;}boolean isDead(){return dead;}int getLevel(){return level;}
    String getAccountName(){return account;}String getIPAddress(){return ip;}Party getParty(){return party;}int getClanId(){return clan;}int getAllyId(){return ally;}
    Collection<Integer> getFriendList(){return friends;}Clan home;Clan getClan(){return home;}int getInstanceId(){return 0;}boolean isInsideZone(ZoneId z){return zones.contains(z);}final Set<ZoneId> zones=new HashSet<>();
    double calculateDistance2D(Player p){return Math.abs(x-p.x);}int x;boolean isInvisible(){return false;}double getCurrentHp(){return 100;}double getMaxHp(){return 100;}
    void teleToLocation(Location to,boolean r){x=to.x;}void sendMessage(String s){said.add(s);}
    int craft,grade;double mp;Item worn;double getCurrentMp(){return mp;}void setCurrentMp(double v){mp=v;}boolean isInCombat(){return false;}boolean isMageClass(){return false;}boolean isMoving(){return false;}
}
enum ZoneId{PVP,SIEGE,PEACE}
class Location{final int x;Location(int x){this.x=x;}}
class Party{final List<Player> members;Party(Player... p){members=List.of(p);for(Player m:p)m.party=this;}Player getLeader(){return members.get(0);}List<Player> getMembers(){return members;}}
class World {
    static final Map<Integer,Player> players=new HashMap<>();static void clear(){players.clear();}
    static Player getPlayer(int id){return players.get(id);}static void addObject(Item i){}
    static <T> List<Player> getVisibleObjectsInRange(Player p,Class<T> c,int range){final List<Player> l=new ArrayList<>();for(Player o:players.values())if(o!=p&&o.calculateDistance2D(p)<=range)l.add(o);return l;}
}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}static boolean ownerAway(Player p){return p.isInOfflineMode()&&!p.pawn;}boolean isPhantom(Player p){return p!=null&&p.pawn;}boolean isSecret(Player p){return false;}}
class PhantomSaveTogether{static void items(Player p){p.updateDatabase();}}
class PhantomTownSchema{static boolean ok=true;static boolean enabled(){return ok;}}
class PhantomTownStop{static final Set<Player> blocked=new HashSet<>();static boolean needsReload(Player p){return blocked.contains(p);}}
class PhantomStoreSafety implements AutoCloseable {
    static Runnable between;
    public void close(){}static PhantomStoreSafety reserve(Player a,Player b){if(between!=null)between.run();return PhantomTownStop.needsReload(a)?null:new PhantomStoreSafety();}
    static class Guard implements AutoCloseable{boolean hold(Player p){return true;}public void close(){}}
    static void freeze(Player p){PhantomTownStop.blocked.add(p);}
}
class PhantomCompat {
    static final boolean ESCROW=true;
    static boolean walletReady(){return PhantomTownSchema.enabled();}
    static int karma(Player p){return p.karma;}static int expertiseLevel(Player p){return p.grade;}
    static boolean wallet(Player player,long delta,PhantomEscrow.Work work){return PhantomTownLedger.wallet(player,delta,work::write);}
    /** Казна клана: чей-то склад, если тест его завёл. */
    interface Treasury{boolean move(int clan,long delta,PhantomEscrow.Work work,PhantomEscrow.Proof proof);}static Treasury treasury=(clan,delta,work,proof)->false;static Runnable settle=()->{};static void treasurySettle(){settle.run();}
    static boolean treasury(int clan,long delta,PhantomEscrow.Work work,PhantomEscrow.Proof proof){return treasury.move(clan,delta,work,proof);}
    static boolean goods(Player player,Item debit,long take,int id,long count,PhantomEscrow.Work work){return PhantomTownLedger.goods(player,debit,take,id,count,work::write);}
    static boolean reduceAdena(Player p,ItemProcessType t,long amount,Object ref,boolean b){
        if(p.purse()<amount)return false;p.bag.cash.n-=amount;if(p.bag.cash.n==0)p.bag.cash=null;return true;
    }
    static Item addItem(Player p,ItemProcessType t,int id,long amount,Object ref){if(id!=57){final Item i=p.bag.getItemByItemId(id);i.n+=amount;return i;}assert p.purse()+amount<=Inventory.MAX_ADENA;p.bag.cash.n+=amount;return p.bag.cash;}
}
class IdManager{static final IdManager I=new IdManager();static IdManager getInstance(){return I;}int getNextId(){return ++Player.serial;}void releaseId(int id){}}
class CrystalType{final int level;CrystalType(int level){this.level=level;}int getLevel(){return level;}}
class ItemTemplate {
    static final Map<Integer,Long> prices=new HashMap<>();static final Set<Integer> armor=new HashSet<>();final int id;ItemTemplate(int id){this.id=id;}
    int getId(){return id;}boolean isStackable(){return id<5000;}int getDefaultEnchantLevel(){return 0;}int getDuration(){return -1;}int getTime(){return -1;}
    String getName(){return "item"+id;}long getReferencePrice(){return prices.getOrDefault(id,10L);}boolean isTradeable(){return true;}
    int getBodyPart(){return armor.contains(id)?1:-1;}CrystalType getCrystalType(){return new CrystalType(id<5000?0:4);}
}
class ItemData{static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return new ItemTemplate(id);}}
"""

PEOPLE = r"""
class PhantomHuntersConfig{static boolean HUNTER_BOUNTIES=true;static int HUNTER_BOUNTY_DAYS=3,HUNTER_BOUNTY_SHARE=10;}
class ThreadPool {
    static final Deque<Runnable> tasks=new ArrayDeque<>();
    static void execute(Runnable r){tasks.add(r);}static void schedule(Runnable r,long delay){tasks.add(r);}
    static void drain(){while(!tasks.isEmpty())tasks.poll().run();}
}
class Rnd{static int get(int n){return 0;}static long get(long a,long b){return a;}static double nextDouble(){return 0;}}
class Containers{static final Containers G=new Containers();static Consumer<Object> on;static Containers Global(){return G;}void addListener(ConsumerEventListener l){on=l.c;}}
enum EventType{ON_CREATURE_DEATH}
record OnCreatureDeath(Creature getAttacker,Creature getTarget){}
class ConsumerEventListener{final Consumer<Object> c;@SuppressWarnings("unchecked") ConsumerEventListener(Object at,EventType t,Consumer<OnCreatureDeath> c,Object owner){this.c=(Consumer<Object>)(Consumer<?>)c;}}
class CombatEventPolicy{static boolean arena;static boolean sanctioned(Player a,Player b){return arena;}}
class PhantomThanatos{static boolean is(Player p){return false;}}
class PhantomBountyBoard{static int registered;static void register(){registered++;}}
class PhantomRelations {
    static final Set<Integer> friends=new HashSet<>();static PhantomRelations getInstance(){return new PhantomRelations();}
    static boolean isHunter(Player p){return p!=null&&p.pawn&&!p.name.startsWith("Buddy");}
    boolean isFriend(Player a,Player b){return friends.contains(a.id);}int kills(Player a,Player b){return 1;}double grudge(Player a,Player b){return 3;}
}
class PhantomHunterManager {
    static final List<String> fights=new ArrayList<>();static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    boolean isHunting(Player p){return true;}
    boolean engagePk(Player p,Player t){fights.add(p.name+">"+t.name);return true;}void raidStarts(Player p){}static boolean payTrip(Player p,Location to){return true;}
}
class PhantomPk{static boolean barredByCursed(Player a,Player b){return false;}}
class PhantomFares{static boolean covers(Player p,Location to){return true;}}
class PhantomRaid{static Location rally(Player p){return new Location(p.x);}}
class PhantomHunterClans{static boolean isHunterClan(Clan c){return true;}}class PhantomClanFate{static boolean closing(Clan c){return false;}}
class PhantomClanTemper{enum Cause{BLOOD}static double share(Object style,int base,Cause c){return base;}static Object of(Clan c){return null;}}
class PhantomPkOutcry{static boolean on;static Trace seen;record Trace(String spot,long at){}static boolean enabled(){return on;}static PhantomPkOutcry getInstance(){return new PhantomPkOutcry();}Trace trace(int id,long now){return seen;}}
class PhantomHunterOutfit{static long spareAdena(Player p){return p.getAdena();}}
class PhantomTemplate{float getTemper(){return 1.2f;}boolean isCautious(){return false;}boolean isReckless(){return true;}}
class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate();}}
class PhantomChat{static final List<String> lines=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}void hunterShout(Player p,String s){lines.add(s);}}
class PhantomNews{static final List<String> news=new ArrayList<>();static void post(String kind,String text,String who,Player at){news.add(text);}}
class PhantomSpeech{static String format(String s,Object... a){return String.format(s,a);}}
class PhantomText{static String tr(String s){return s;}static String spotName(String s){return s;}}
"""

BOUNTY = r"""
class Check {
    static Player pk, ann, pine, hero, mate, late;
    static PhantomBounty bounty;
    static final long START=50000+90000+0+500+0+0;

    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomRelations.friends.clear();PhantomNews.news.clear();PhantomHunterManager.fights.clear();
        CombatEventPolicy.arena=false;PhantomTownSchema.ok=true;PhantomHuntersConfig.HUNTER_BOUNTIES=true;
        ann=new Player(1,"Ann",50000);pine=new Player(2,"Pine",90000);pine.pawn=true;hero=new Player(3,"Hero",0);mate=new Player(4,"Mate",500);late=new Player(5,"Late",0);pk=new Player(6,"Pike",0);
        hero.level=mate.level=late.level=42;
        bounty=new PhantomBounty();tick();
    }
    static long money(){return Db.sum("items","count")+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static void tick(){bounty.control(System.currentTimeMillis());ThreadPool.drain();}
    /** Полный проход, не дожидаясь паузы. */
    static void work(long plus){bounty.work(System.currentTimeMillis()+plus);}
    static void die(Player victim,Creature killer){Containers.on.accept(new OnCreatureDeath(killer,victim));}
    /** Как на сервере: событие, потом смерть, потом карма. */
    static void murder(Player victim,Player killer){die(victim,killer);victim.dead=true;killer.pk++;killer.karma=500;ThreadPool.drain();victim.dead=false;}
    static void kill(Creature killer){die(pk,killer);pk.dead=true;ThreadPool.drain();}
    static void later(){pk.dead=false;}
    static long open(){try{return PhantomEscrow.open("bounty").stream().mapToLong(PhantomEscrow.Deal::total).sum();}catch(SQLException e){throw new AssertionError(e);}}
    static void reboot(){
        ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();World.clear();
        ann=ann.reload();pine=pine.reload();hero=hero.reload();mate=mate.reload();late=late.reload();pk=pk.reload();
        bounty=new PhantomBounty();tick();
    }
    static void save(){
        if(PhantomTownStop.blocked.contains(ann))ann=ann.reload();else ann.updateDatabase();
        if(PhantomTownStop.blocked.contains(hero))hero=hero.reload();else hero.updateDatabase();
        if(PhantomTownStop.blocked.contains(late))late=late.reload();else late.updateDatabase();
    }
    static void funded(){murder(ann,pk);assert bounty.offer(ann,6,10000)==null;ThreadPool.drain();assert open()==10000:open();}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Розыск — по счётчику сервера, а не по словам: убили по-честному, на арене, флагнутого, в пати с кармой — не розыск.
        world();
        die(ann,pk);ThreadPool.drain();assert bounty.wanted(6)==null;
        CombatEventPolicy.arena=true;murder(ann,pk);assert bounty.wanted(6)==null;CombatEventPolicy.arena=false;
        ann.zones.add(ZoneId.PVP);murder(ann,pk);assert bounty.wanted(6)==null;ann.zones.clear();pk.karma=0;
        ann.flag=1;murder(ann,pk);assert bounty.wanted(6)==null;ann.flag=0;
        assert bounty.offer(ann,6,10000).contains("не в розыске");
        die(ann,pk);murder(ann,pk);assert bounty.wanted(6).kills()==1 && ann.said.getLast().contains(".bounty") && Db.count("l2hub_bounty_kill")==1;
        assert bounty.offer(ann,6,999).contains("Меньше") && bounty.offer(ann,6,50001).contains("нет") && bounty.offer(pk,6,1000).contains("свою голову") && bounty.offer(pine,6,1000)!=null;

        // Проклятое оружие: счётчик и карма растут, но ПК сервер не засчитывает.
        world();pk.cursed=true;murder(ann,pk);murder(pine,pk);assert bounty.wanted(6)==null && Db.count("l2hub_bounty_kill")==0;pk.cursed=false;
        // Ловушка добила — награда хозяину. Моб добил — никому.
        world();funded();kill(new Creature());assert open()==10000;later();kill(new Trap(hero));assert hero.purse()==10000 && open()==0;
        // Клан убитой добавляет из казны: не больше десятой части, один раз за награду, не на своего и не с выключенным ключом.
        final PhantomCompat.Treasury none=PhantomCompat.treasury;final Clan wolves=new Clan(77);
        for(int i=0;i<4;i++){
            world();final List<Long> took=new ArrayList<>();wolves.stock.cash=new Item(900,57,30000);
            PhantomCompat.treasury=(clan,delta,work,proof)->{took.add(delta);wolves.stock.cash.n+=delta;return false;};
            pine.home=wolves;pine.clan=77;PhantomPkOutcry.on=i!=1;if(i==2)pk.clan=77;if(i==3)PhantomHuntersConfig.HUNTER_BOUNTIES=false;
            murder(pine,pk);bounty.control(System.currentTimeMillis()+61000);ThreadPool.drain();
            assert took.equals(i==0?List.of(-3000L):List.of()):i+" "+took;
        }
        world();pine.home=wolves;pine.clan=77;PhantomPkOutcry.on=true;wolves.stock.cash=new Item(900,57,30000);final int[] stakes={0};
        PhantomCompat.treasury=(clan,delta,work,proof)->{try(Connection con=DatabaseFactory.getConnection()){con.setAutoCommit(false);work.write(con);con.commit();stakes[0]++;return true;}catch(SQLException e){throw new AssertionError(e);}};
        for(int i=0;i<2;i++){murder(pine,pk);bounty.control(System.currentTimeMillis()+61000);ThreadPool.drain();}
        assert stakes[0]==1&&PhantomEscrow.open("bounty").get(0).payers().contains(77)&&PhantomChat.lines.stream().anyMatch(s->s.contains("Clan77")):stakes[0]+" "+PhantomChat.lines;
        PhantomCompat.treasury=none;PhantomPkOutcry.on=false;
        world();murder(ann,pk);
        // Живой внёс, пешка скинулась сама, награда — поровну пати рядом; дальний и напарник без доли.
        funded();assert ann.purse()==40000;
        murder(pine,pk);
        bounty.control(System.currentTimeMillis()+61000);ThreadPool.drain();
        final long stake=open()-10000;assert stake>=1000 && stake<=9000 && pine.purse()==90000-stake && PhantomChat.lines.getLast().contains("Pike"):stake;
        murder(pine,pk);bounty.control(System.currentTimeMillis()+61000);ThreadPool.drain();assert open()==10000+stake;
        final Player buddy=new Player(7,"Buddy",0);buddy.pawn=true;late.x=5000;
        new Party(hero,mate,late,buddy);
        kill(buddy);
        assert open()==0 && hero.purse()+mate.purse()-500==10000+stake && Math.abs(hero.purse()-(mate.purse()-500))<=1 && late.purse()==0 && buddy.purse()==0:hero.purse()+" "+mate.purse();
        assert PhantomNews.news.getLast().contains("достаётся: Hero, Mate") && Db.sum("l2hub_escrow_due","rest")==0;
        // Вторая смерть ничего не платит: награды больше нет.
        later();final long was=hero.purse();kill(hero);assert hero.purse()==was;

        // Два претендента на одну смерть: событие пришло дважды — платят раз.
        world();funded();die(pk,hero);die(pk,late);pk.dead=true;ThreadPool.drain();work(0);
        assert hero.purse()==10000 && late.purse()==0 && open()==0;
        // Второй опоздал, а за голову уже скинулись снова: новая награда — за следующую смерть.
        world();funded();die(pk,hero);die(pk,late);pk.dead=true;
        ThreadPool.tasks.poll().run();final Runnable second=ThreadPool.tasks.poll();ThreadPool.drain();assert hero.purse()==10000;
        Thread.sleep(5);assert bounty.offer(ann,6,5000)==null;ThreadPool.drain();second.run();ThreadPool.drain();assert late.purse()==0 && open()==5000;
        // Смерти не случилось (вмешался слушатель) или кармы уже нет — награда на месте.
        world();funded();die(pk,hero);ThreadPool.drain();assert open()==10000;pk.karma=0;kill(hero);assert open()==10000 && hero.purse()==0;

        // Накрутка: свой аккаунт, адрес, пати, клан, альянс, друг в списке с любой стороны.
        final List<Runnable> ties=List.of(()->hero.account=pk.account,()->hero.ip=pk.ip,()->new Party(hero,pk),()->hero.clan=pk.clan=5,()->hero.ally=pk.ally=5,()->hero.friends.add(6),()->pk.friends.add(3));
        for(Runnable tie:ties){world();funded();tie.run();kill(hero);assert open()==10000 && hero.purse()==0 && hero.said.getLast().contains("не выплачена"):ties.indexOf(tie);}
        world();funded();hero.pawn=true;PhantomRelations.friends.add(3);kill(hero);assert open()==10000;
        world();funded();kill(pk);assert open()==10000;
        // Связанный член пати доли не получает.
        world();funded();mate.friends.add(6);new Party(hero,mate);kill(hero);assert hero.purse()==10000 && mate.purse()==500;
        // Та же голова тому же человеку на той же неделе не оплачивается, другому — да.
        world();funded();kill(hero);assert hero.purse()==10000;later();murder(ann,pk);assert bounty.offer(ann,6,5000)==null;ThreadPool.drain();
        kill(hero);assert open()==5000 && hero.purse()==10000 && hero.said.getLast().contains("уже платили");later();kill(late);assert late.purse()==5000 && open()==0;

        // Срок вышел — каждому своё; ключ выключили — тоже, и таблиц без ключа не заводим.
        world();funded();murder(mate,pk);bounty.offer(mate,6,500);bounty.offer(mate,6,1000);work(3*86400000L+60000);
        assert ann.purse()==50000 && mate.purse()==500 && open()==0 && ann.said.getLast().contains("Вернулся");
        world();funded();PhantomHuntersConfig.HUNTER_BOUNTIES=false;work(0);assert ann.purse()==50000 && open()==0 && bounty.offer(ann,6,5000)!=null;
        Db.wipe();bounty=new PhantomBounty();bounty.work(1);assert Db.data.isEmpty():Db.data;
        // Ключ выключили, пока сервера не было, а деньги лежат: вернутся при старте.
        world();funded();PhantomHuntersConfig.HUNTER_BOUNTIES=false;reboot();assert ann.purse()==50000 && open()==0;

        // Розыск и награда переживают перезапуск.
        world();funded();reboot();assert bounty.wanted(6).kills()==1 && bounty.rewards().get(0).total()==10000;kill(hero);assert hero.purse()==10000;

        // Награда пережила розыск: после перезапуска к ней по-прежнему можно добавить.
        world();
        PhantomEscrow.hold(ann,10000,"bounty",6,"Pike",System.currentTimeMillis()+9*86400000L,System.currentTimeMillis()-86400000L);
        Db.rows("l2hub_bounty_kill").add(new HashMap<>(Map.of("id",77L,"killer",6L,"killer_name","Pike","victim",1L,"victim_name","Ann","at",System.currentTimeMillis()-8*86400000L)));
        ann.set(40000);reboot();assert bounty.offer(ann,6,1000)==null;ThreadPool.drain();assert open()==11000;
        // Кошелёк не готов: награда записана за победителем, взносы не берём, причина названа, после перезапуска всё на месте.
        world();funded();murder(pine,pk);PhantomTownSchema.ok=false;
        assert bounty.offer(ann,6,1000).contains("недоступны");
        bounty.control(System.currentTimeMillis()+61000);ThreadPool.drain();assert open()==10000;
        kill(hero);assert open()==0 && hero.purse()==0 && Db.sum("l2hub_escrow_due","rest")==10000 && hero.said.getLast().contains("после перезапуска");
        for(String line:PhantomNews.news)assert !line.contains("выплачена"):line;
        PhantomTownSchema.ok=true;reboot();assert hero.purse()==10000 && ann.purse()==40000;
        // Проверка схемы ещё шла, а потом прошла: решение пешки не пропало.
        world();funded();murder(pine,pk);PhantomTownSchema.ok=false;bounty.control(System.currentTimeMillis()+61000);ThreadPool.drain();
        PhantomTownSchema.ok=true;bounty.control(System.currentTimeMillis()+62000);ThreadPool.drain();assert open()>10000;
        // База молчит после смерти цели, срок за это время вышел: платят убийце, а не возвращают.
        world();funded();Db.down=true;kill(hero);assert hero.purse()==0;work(1);Db.down=false;work(4*86400000L);assert hero.purse()==10000 && ann.purse()==40000 && open()==0:hero.purse();
        // Смерть до срока, но рабочий поток дошёл до неё после него, — награда; смерть после срока — возврат.
        world();murder(ann,pk);PhantomHuntersConfig.HUNTER_BOUNTY_DAYS=0;
        PhantomEscrow.hold(ann,10000,"bounty",6,"Pike",System.currentTimeMillis()+400,System.currentTimeMillis());work(0);
        die(pk,hero);pk.dead=true;Thread.sleep(500);work(0);assert open()==10000;ThreadPool.drain();assert hero.purse()==10000;
        world();murder(ann,pk);PhantomEscrow.hold(ann,10000,"bounty",6,"Pike",System.currentTimeMillis()+100,System.currentTimeMillis());work(0);
        Thread.sleep(200);kill(hero);assert hero.purse()==0 && open()==10000;work(20000);assert ann.purse()==50000 && open()==0;PhantomHuntersConfig.HUNTER_BOUNTY_DAYS=3;
        // Взнос при молчащей базе: деньги у хозяина, ответ честный.
        world();murder(ann,pk);Db.down=true;assert bounty.offer(ann,6,10000)==null;ThreadPool.drain();Db.down=false;assert ann.purse()==50000 && open()==0 && ann.said.getLast().contains("не оформлен");

        // Обрыв в каждой точке: взнос, подтверждение убийства, расчёт, выдача.
        int runs=0;
        for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();murder(ann,pk);
                Db.arm(fault,at);
                boolean killed=false;
                try{bounty.offer(ann,6,10000);ThreadPool.drain();die(pk,hero);die(pk,late);pk.dead=true;ThreadPool.drain();}
                catch(Killed e){killed=true;}
                final boolean fired=Db.fired;final String where=fault+" at "+at;
                Db.arm(Db.Fault.NONE,0);
                if(killed)reboot();else save();
                assert money()==START:where+" "+money();
                work(1);save();work(2);save();
                // Награда либо целиком у одного, либо ещё открыта, либо не начиналась.
                assert money()==START && (hero.purse()==0||late.purse()==0):where;
                assert Set.of(0L,10000L).contains(hero.purse()+late.purse()+open()):where;
                assert killed || (open()==0) || (hero.purse()+late.purse()==0):where;
                work(4*86400000L);save();work(4*86400000L+1);save();
                assert open()==0 && ann.purse()+hero.purse()+late.purse()==50000:where+" "+ann.purse()+" "+hero.purse()+" "+late.purse();
                assert ann.purse()==Db.purse(1) && hero.purse()==Db.purse(3) && late.purse()==Db.purse(5) && PhantomEscrow.audit(1)==0:where;
                if(!fired)break;
                runs++;
            }
        }
        assert runs>300:runs;

        // Отряд: двое едут, если цель видели; друг цели и слабый — нет; повторно не раньше паузы.
        world();funded();bounty.offer(ann,6,40000);ThreadPool.drain();pk.karma=500;
        for(Player p:List.of(hero,mate,late))p.pawn=true;
        PhantomBounty.class.getDeclaredMethod("posse",List.class,long.class);
        final long now=System.currentTimeMillis();
        assert !PhantomBountyModel.tempts(50000,42,1.2,false);
        for(Player p:List.of(hero,mate,late))p.level=30;pk.level=30;late.friends.add(6);
        bounty.posse(List.of(hero,mate,late),now);assert PhantomHunterManager.fights.size()==2 && !PhantomHunterManager.fights.contains("Late>Pike"):PhantomHunterManager.fights;
        bounty.posse(List.of(hero,mate,late),now+70000);assert PhantomHunterManager.fights.size()==2;
        bounty.posse(List.of(hero,mate,late),now+1000000);assert PhantomHunterManager.fights.size()==4;
        // Характер и кошелёк.
        assert PhantomBountyModel.stake(500,80,1.5,3,6,false,true,10,0,1)==0;
        assert PhantomBountyModel.stake(1000000,40,1.5,3,6,false,true,10,0,1)==100000 && PhantomBountyModel.stake(1000000000,40,1.5,3,6,false,true,10,0,1)==320000;
        assert PhantomBountyModel.stake(1000000,40,0.5,1,0,true,false,10,0.2,1)==0 && PhantomBountyModel.stake(1000000,40,1.5,1,3,false,false,10,0.2,1)>0;
        final StringBuilder json=new StringBuilder();bounty.json(json,pk);bounty.json(json,ann);assert json.toString().equals("\"bounty\":50000,"):json;
    }
}
"""


if __name__ == "__main__":
    unittest.main()