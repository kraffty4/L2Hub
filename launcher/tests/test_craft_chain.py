# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Производство на заказ и дефицит сырья (раздел 4.204). Настоящий код книги заказов, кассы, кошелька High Five и моста; база — маленький SQL в памяти.

Главная проверка: обрыв перед каждым обращением к базе и после него, всех видов, на всей цепочке. После него ни одна вещь и ни одна адена не пропали и не раздвоились.
"""
import json
import re
import unittest

from l2hub import brain

try:
    from .test_escrow import CORE, ENGINE, IMPORTS, MODS, PEOPLE, ROOT, WORLD, body, money, nested
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_escrow import CORE, ENGINE, IMPORTS, MODS, PEOPLE, ROOT, WORLD, body, money, nested
    from test_hunter_market_chat import method, run_java, source


def store():
    src = nested(body(source("CraftChainStore")), "PhantomEscrow", "Deal", "Share")
    return nested(src, "PhantomCraftChainModel", "Need") + body(source("CraftChainModel"))


def chain():
    src = nested(body(source("CraftChain")), "PhantomEscrow", "Deal", "Paid")
    src = nested(src, "PhantomCraftChainModel", "Need", "Plan", "Step")
    src = nested(src, "PhantomCraftChainStore", "Due", "Order")
    src = nested(src, "PhantomReputeModel", "Kind", "Outcome")
    src = src.replace("org.l2jmobius.gameserver.entity.item.enums.ItemProcessType", "ItemProcessType")
    return re.sub(r"(?<![\w.])tr\(", "PhantomText.tr(", src).replace("public final class", "class").replace("private PhantomCraftChain()", "PhantomCraftChain()").replace("return SingletonHolder.INSTANCE;", "return Check.chain;")


def window():
    """Настоящее окно подтверждения заказа: только сборка страницы."""
    src = "\n".join(method("CraftChainCommand", "private static " + name) for name in ("void confirm(", "String button(", "String money("))
    src = nested(src, "PhantomCraftChain", "Bill", "Offer")
    return re.sub(r"(?<![\w.])tr\(", "PhantomText.tr(", src).replace("private static ", "static ").replace("+ COMMAND +", '+ "craft" +')


def orders(check):
    """Заказы целиком на маленьком мире; check — сценарий."""
    world = WORLD.replace("static final int PAPERDOLL_CHEST=0;", "static final int PAPERDOLL_CHEST=0,PAPERDOLL_LEGS=2;") \
        .replace("static final boolean ESCROW=true;", 'static final boolean ESCROW=true;static final String WIDE_BUTTON_BACK="b",WIDE_BUTTON_FORE="f";') \
        .replace("int getBodyPart(){return armor.contains(id)?1:-1;}", 'static int slot=1;static final Set<Integer> other=new HashSet<>();int getBodyPart(){return armor.contains(id)?slot:-1;}Object getItemType(){return other.contains(id)?"LIGHT":"HEAVY";}boolean isMagicWeapon(){return false;}')
    return IMPORTS + check + ENGINE + world + people() + CHAIN_WORLD.replace("/* окно */", window()) + money() + store() + chain()


def buyers():
    """Настоящие запрос, открытие и закрытие лавки скупки. Чего в коде нет, того нет и здесь: старый код падает на проверке, а не на сборке."""
    scarcity = source("Scarcity")
    parts = [re.search(r"(?m)^\tprivate static final Map<Integer, \w+> BUYERS = .*$", scarcity)[0], re.search(r"(?m)^\tprivate static final long BUYER_TIME = .*$", scarcity)[0]]
    for head in ("private record Buyer(", "private static Map<Integer, Long> demand(", "static PhantomMarket.Order buyOrder(", "private static boolean taken(", "static void opened(", "static void closed("):
        if "\t" + head in scarcity:
            parts.append(method("Scarcity", head))
    manager = "\n".join(method("HunterManager", "private static " + head).replace("private static", "static", 1) for head in ("boolean openBuyStore(", "void closeStore("))
    return BUYERS.replace("/* дефицит */", "\n".join(parts).replace("private static Map", "static Map")).replace("/* лавки */", manager)


class CraftChainTest(unittest.TestCase):
    def test_every_break(self):
        run_java(self, IMPORTS + STORE + ENGINE + WORLD + "class PhantomText{static String tr(String s){return s;}}\n" + money() + store())

    def test_orders(self):
        run_java(self, orders(CHAIN))

    def test_real_prices(self):
        """Рецепты из настройки на составе и ценах датапака High Five: пешка их заказывает."""
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        recipes, = re.findall(r"\nHunterCraftChainRecipes = (\S+)\n", ini)
        percent = {key: int(value) for key, value in re.findall(r"\n(HunterCraftChainOverpay|HunterCraftFeePercent) = (\d+)\n", ini)}
        setup = "".join(f"ItemTemplate.prices.put({i},{p}L);PhantomHunterOutfit.town.put({i},{p}L);" for i, p in PRICES.items())
        for recipe, (product, parts) in RECIPES.items():
            setup += f"RecipeData.real.put({recipe},new RealRecipe({product},new int[][]{{{','.join('{%d,%d}' % part for part in parts)}}}));"
        run_java(self, orders(REAL.replace("/* цены */", setup).replace("@recipes", recipes).replace("@overpay", str(percent.get("HunterCraftChainOverpay", 0))).replace("@fee", str(percent["HunterCraftFeePercent"]))).replace("MAX_ADENA=100000;", "MAX_ADENA=99900000000L;"))

    def test_buy_store_place(self):
        """Спросить о скупке — не занять место: занимает открытая лавка, закрытие освобождает."""
        run_java(self, buyers())

    def test_model(self):
        run_java(self, MODEL + body(source("CraftChainModel")))

    def test_scarcity(self):
        run_java(self, SCARCITY + body(source("ScarcityModel")))

    def test_wiring(self):
        for cid in MODS:
            compat = source("Compat", cid)
            self.assertEqual(compat.count("static boolean goods(Player player, Item debit, long take, int itemId, long count, PhantomEscrow.Work work)"), 1, cid)
            self.assertEqual("PhantomTownLedger.goods(" in compat, cid == "ct26_highfive", cid)
        manager = source("HunterManager")
        # Возврат отложенного не зависит от охотников в мире и от ключа.
        wanted = manager.index("\n\t\tif (_wanted)\n")
        self.assertLess(manager.index("PhantomCraftChain.getInstance().control(residents, now)"), wanted)
        self.assertLess(manager.index("PhantomScarcity.control(residents, now)"), wanted)
        # Сырьё сдаётся в заказ до прилавков и до сдачи хлама NPC.
        visit = manager.index("PhantomCraftChain.getInstance().visit(player, hunter.template, now)")
        self.assertLess(visit, manager.index("hunter.townStop = new PhantomTownStop("))
        self.assertLess(visit, manager.index("PhantomEnchantMarket.townChores("))
        # Нужное сырьё важнее привычного места, но только из подходящих мест.
        self.assertLess(manager.index("PhantomScarcity.choose(player, fit"), manager.index("PhantomRegulars.choose(player, fit"))
        self.assertIn("!PhantomScarcity.leaves(player, hunter.spot)", manager)
        self.assertIn("PhantomScarcity.price(item.getId(), ", manager)
        self.assertIn("addBuyItem(list, order.itemId(), order.count(), order.price())", manager)
        self.assertIn("PhantomScarcity.buyOrder(player, spent)", source("Market"))
        # Выдача из воздуха — не сделка.
        memory = source("MarketMemory")
        self.assertRegex(memory, r"if \(origin != Origin\.SYSTEM\)\s*\{[^}]*PhantomScarcity\.traded\(itemId, count\);")
        # В мосте и окне денег и вещей не двигают: только касса и книга.
        for name in ("CraftChainCommand", "Scarcity"):
            self.assertNotRegex(source(name), r"addAdena|reduceAdena|addItem\(|destroyItem|DatabaseFactory|PhantomEscrow\.(hold|settle|run)")
        live = source("CraftChain").split("// ---------- Самопроверка ----------")[0]
        self.assertNotRegex(live, r"addAdena|reduceAdena|addItem\(|destroyItem|DatabaseFactory")

    def test_one_desk(self):
        """Касса одна на всех: и заказы, и любой другой вид сделок двигают деньги только под общим замком."""
        src = source("CraftChain")
        for call in ("work(System.currentTimeMillis());", "deskTest(customer, supplier, maker, offer);"):
            self.assertRegex(src, r"synchronized \(PhantomEscrow\.DESK\)\s*\{\s*" + re.escape(call))
        self.assertIn("PhantomEscrow.tell(PhantomEscrow.payOut(now));", src)
        self.assertIn("PhantomEscrow.voice(PhantomCraftChainStore.KIND", src)
        for path in [*ROOT.glob("phantoms/core/java/**/*.java"), *ROOT.glob("phantoms/ct26_highfive/java/**/*.java")]:
            text = path.read_text(encoding="utf8")
            if "PhantomEscrow.payOut(" in text or "PhantomEscrow.sweep(" in text:
                self.assertIn("synchronized (PhantomEscrow.DESK)", text, path.name)

    def test_tick_has_no_database(self):
        """То, что зовёт тик охотника, в базу не ходит."""
        src = source("CraftChain")
        for name in ("boolean visit(", "private boolean useful(", "private static long errand(", "private Job wish(", "static Map<Integer, Long> missing(", "static long offer("):
            start = src.index(name)
            code = src[start:src.index("\n\t}\n", start)]
            self.assertNotRegex(code, r"PhantomCraftChainStore|PhantomEscrow\.(?!present|ready)", name)
        scarcity = source("Scarcity")
        for name in ("static HuntSpot choose(", "static boolean leaves(", "static PhantomMarket.Order buyOrder(", "static long price("):
            start = scarcity.index(name)
            self.assertNotRegex(scarcity[start:scarcity.index("\n\t}\n", start)], r"World\.getPlayers|getWarehouse|Files\.", name)

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for sid, key in (("craftchain", "HunterCraftChain"), ("scarcity", "HunterScarcity")):
            switch, = [s for s in table["switches"] if s["id"] == sid]
            self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), (key, False, ["ct26_highfive"]))
            self.assertTrue(any(sid in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'config.getBoolean("{key}", false)', config)
        recipes, = re.findall(r"\nHunterCraftChainRecipes = (\S+)\n", ini)
        self.assertIn(f'"HunterCraftChainRecipes", "{recipes}")', config)
        self.assertIn("\nHunterCraftChainOverpay = 10\n", ini)
        self.assertIn('"HunterCraftChainOverpay", 10)', config)
        self.assertIn("\nHunterCraftChainHours = 12\n", ini)
        self.assertIn('"HunterCraftChainHours", 12)', config)

    def test_lines_have_english(self):
        speech, text, src, window = source("Speech"), source("Text"), source("CraftChain"), source("CraftChainCommand")
        lines = [part for row in src.splitlines() if "_LINES = {" in row for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 3)
        lines += re.findall(r'PhantomSpeech\.format\("([^"]+)"', src)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)
        shown = re.findall(r'(?<!\w)tr\("([^"]+)"', src + window)
        for pair in re.findall(r'tr\([^"\n]+\? "([^"]+)" : "([^"]+)"', src):
            shown += pair
        self.assertGreater(len(shown), 35)
        for line in shown:
            self.assertIn(f'EN.put("{line}"', text)

    def test_brain(self):
        fact = brain.craft_fact({"role": "maker", "item": "Sealed Dark Crystal Gloves", "with": "Ann"})
        self.assertIn("Sealed Dark Crystal Gloves", fact)
        self.assertIn("Ann", fact)
        self.assertNotEqual(fact, brain.craft_fact({"role": "customer", "item": "Sealed Dark Crystal Gloves", "with": "Ann"}))
        self.assertIn("ищешь мастера", brain.craft_fact({"role": "customer", "item": "Gloves", "with": ""}))
        for junk in (None, {}, [], "x", {"role": "maker"}, {"role": "thief", "item": "x", "with": "y"}):
            self.assertEqual(brain.craft_fact(junk), "")


STORE = r"""
class Check {
    static final int STEEL=100, GEM=200, SEALED=5290, READY=5765;
    static Player ann, bob, cat, dan;
    static long now;
    static final long START=3000+2000+500;
    static final long COST=450, UNSEAL=87;
    static final Map<Integer,PhantomCraftChainModel.Need> NEEDS=new LinkedHashMap<>();
    static{NEEDS.put(STEEL,new PhantomCraftChainModel.Need(10,20));NEEDS.put(GEM,new PhantomCraftChainModel.Need(5,100));}
    static final long TOTAL=744;

    static void world(){
        Db.wipe();World.clear();PhantomTownStop.blocked.clear();now=1000;
        ann=new Player(1,"Ann",3000);bob=new Player(2,"Bob",2000);cat=new Player(3,"Cat",500);dan=new Player(4,"Dan",0);
        ann.put(STEEL,3);bob.put(STEEL,50);
        try{PhantomEscrow.create(PhantomCraftChainStore.TABLES);}catch(SQLException e){throw new AssertionError(e);}
    }
    static Player reread(Player p){return p.reload();}
    static void reboot(){PhantomTownStop.blocked.clear();World.clear();ann=reread(ann);bob=reread(bob);cat=reread(cat);dan=reread(dan);}
    /** Замороженный перечитывает сумку, остальных сохраняет обычный автосейв. */
    static void settleDown(){
        if(PhantomTownStop.blocked.contains(ann))ann=reread(ann);else ann.updateDatabase();
        if(PhantomTownStop.blocked.contains(bob))bob=reread(bob);else bob.updateDatabase();
        if(PhantomTownStop.blocked.contains(cat))cat=reread(cat);else cat.updateDatabase();
        if(PhantomTownStop.blocked.contains(dan))dan=reread(dan);else dan.updateDatabase();
    }
    static long num(Map<String,Object> r,String c){return ((Number)r.get(c)).longValue();}
    static long items(int item){return Db.rows("items").stream().filter(r->num(r,"item_id")==item).mapToLong(r->num(r,"count")).sum();}
    static long due(int item){return Db.rows("l2hub_craft_due").stream().filter(r->num(r,"item")==item).mapToLong(r->num(r,"rest")).sum();}
    static String state(long job){return (String)Db.rows("l2hub_craft_order").stream().filter(r->num(r,"id")==job).findFirst().orElseThrow().get("state");}
    static long parts(int item,String... states){return Db.rows("l2hub_craft_part").stream().filter(r->num(r,"item")==item&&List.of(states).contains(state(num(r,"job")))).mapToLong(r->num(r,"amount")).sum();}
    static long made(){return Db.rows("l2hub_craft_order").stream().filter(r->"MADE".equals(r.get("state"))).count();}

    /** Каждая вещь ровно в одном месте; потрачено только то, что вошло в готовое; адена убыла только в магазин и кузнецу. */
    static void same(String where){
        final long bought=Db.rows("l2hub_craft_part").stream().filter(r->num(r,"owner")==cat.id).count();
        final long money=items(57)+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");
        assert money==START-bought*COST-items(READY)*UNSEAL:where+": adena "+money+", bought "+bought;
        assert items(STEEL)+parts(STEEL,"NEW","OPEN","MADE")+due(STEEL)==53:where+": steel "+items(STEEL)+" "+parts(STEEL,"NEW","OPEN","MADE")+" "+due(STEEL);
        assert items(GEM)+parts(GEM,"NEW","OPEN","MADE")+due(GEM)==bought*5:where+": gems";
        assert items(SEALED)+items(READY)+due(SEALED)==made():where+": product "+items(SEALED)+" "+items(READY)+" "+due(SEALED)+" of "+made();
    }
    static PhantomCraftChainStore.Order order()throws SQLException{final var open=PhantomCraftChainStore.open();return open.isEmpty()?null:open.get(0);}
    static long deal()throws SQLException{final var open=PhantomEscrow.open("craft");return open.isEmpty()?0:open.get(0).id();}
    static void place()throws SQLException{
        final long id=PhantomCraftChainStore.create(ann,546,SEALED,1,NEEDS,44,9000,now);
        PhantomEscrow.hold(ann,TOTAL,"craft",(int)id,"Gloves",90000,now);
        PhantomCraftChainStore.mend(now);
    }
    static void giveAll()throws SQLException{
        for(var due:PhantomCraftChainStore.waiting()){
            final Player who=World.getPlayer(due.owner());
            final boolean product=due.item()==SEALED;
            PhantomCraftChainStore.give(who,due,due.rest(),product?READY:due.item(),who.bag.cash,product?UNSEAL:0,now);
        }
    }

    interface Steps{void run()throws SQLException;}
    /** Заказ, поставка из сумки, поставка из магазина, работа, выдача с распечаткой. */
    static void whole()throws SQLException{
        place();
        PhantomCraftChainStore.assign(order().id(),dan,now);
        PhantomCraftChainStore.supply(bob,order(),bob.bag.getItemByItemId(STEEL),4,60,now);
        PhantomCraftChainStore.pay(deal(),order().id(),now);
        PhantomEscrow.payOut(now);
        PhantomCraftChainStore.supply(bob,order(),bob.bag.getItemByItemId(STEEL),6,90,now);
        PhantomCraftChainStore.buy(cat,order(),GEM,5,COST,500,now);
        final long id=order().id(), deal=deal();
        if(order().full()){
            assert PhantomCraftChainStore.make(deal,id,dan,now);
            assert !PhantomCraftChainStore.make(deal,id,dan,now);
        }
        giveAll();PhantomEscrow.payOut(now);
    }
    /** Заказчик сдал своё, другой — за деньги, потом отмена. */
    static void cancelled()throws SQLException{
        place();
        PhantomCraftChainStore.supply(ann,order(),ann.bag.getItemByItemId(STEEL),3,0,now);
        PhantomCraftChainStore.supply(bob,order(),bob.bag.getItemByItemId(STEEL),2,40,now);
        PhantomCraftChainStore.back(deal(),order().id(),now);
        giveAll();PhantomEscrow.payOut(now);
    }
    /** Заказ ничего не собрал: в кассе платить некому, она закрывается отдельной транзакцией. */
    static void empty()throws SQLException{place();PhantomCraftChainStore.back(deal(),order().id(),now);PhantomEscrow.payOut(now);}
    /** Кассу закрыли без нас: деньги у заказчика, сырьё — обратно сдатчику. */
    static void closedDeal()throws SQLException{
        place();
        PhantomCraftChainStore.supply(ann,order(),ann.bag.getItemByItemId(STEEL),3,0,now);
        PhantomCraftChainStore.supply(bob,order(),bob.bag.getItemByItemId(STEEL),2,40,now);
        final long id=order().id();
        PhantomEscrow.settle(deal(),null,true,now);
        PhantomCraftChainStore.back(0,id,now);
        giveAll();PhantomEscrow.payOut(now);
    }

    /** Следующий проход: читает базу и доделывает. */
    static void recover()throws SQLException{
        final var deals=PhantomCraftChainStore.mend(now);
        for(var order:PhantomCraftChainStore.open()){
            final var deal=deals.get((int)order.id());
            if(deal==null){PhantomCraftChainStore.back(0,order.id(),now);continue;}
            if(order.unpaid()>0)PhantomCraftChainStore.pay(deal.id(),order.id(),now);
            if(order.full())PhantomCraftChainStore.make(deal.id(),order.id(),dan,now);else PhantomCraftChainStore.back(deal.id(),order.id(),now);
        }
        PhantomCraftChainStore.mend(now);
        giveAll();PhantomEscrow.payOut(now);
    }

    static int breaks(String name,Steps steps)throws SQLException{
        int runs=0;
        for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();Db.arm(fault,at);
                boolean killed=false;
                try{steps.run();}
                catch(Killed e){killed=true;}
                catch(SQLException | RuntimeException e){/* база не ответила: доделает следующий проход */}
                final boolean fired=Db.fired;Db.arm(Db.Fault.NONE,0);
                final String where=name+" "+fault+" at "+at;
                if(killed)reboot();else settleDown();
                same(where+", after the break");
                recover();settleDown();same(where+", recovered");
                recover();settleDown();same(where+", again");
                assert PhantomCraftChainStore.open().isEmpty()&&PhantomEscrow.open("craft").isEmpty()&&PhantomCraftChainStore.waiting().isEmpty():where;
                assert Db.sum("l2hub_escrow_due","rest")==0&&PhantomEscrow.audit(20000)==0:where;
                assert Db.rows("l2hub_craft_order").stream().allMatch(r->Set.of("MADE","BACK","VOID").contains(r.get("state"))):where;
                // Память сошлась с базой: ни копии, ни потери после следующего сохранения.
                for(Player p:List.of(ann,bob,cat,dan))for(int item:new int[]{57,STEEL,GEM,SEALED,READY})assert p.has(item)==Db.bag(p.id,item):where+" "+p.name+" "+item;
                if(made()==0)assert dan.purse()==0&&ann.purse()+bob.purse()+cat.purse()==START-(items(GEM)>0?COST:0):where;
                else assert ann.has(READY)==1&&dan.purse()==44&&bob.has(STEEL)==40&&ann.purse()==3000-60-90-500-44-UNSEAL&&bob.purse()==2150&&cat.purse()==550:where+" "+ann.purse()+" "+bob.purse()+" "+cat.purse();
                if(!fired)break;
                runs++;
            }
        }
        return runs;
    }

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Без обрывов.
        world();whole();same("whole");
        assert made()==1&&ann.has(READY)==1&&bob.purse()==2150&&cat.purse()==550&&dan.purse()==44&&ann.purse()==3000-694-UNSEAL:ann.purse();
        world();cancelled();same("cancelled");
        assert ann.has(STEEL)==5&&bob.has(STEEL)==48&&bob.purse()==2040&&ann.purse()==2960;
        world();closedDeal();same("closed deal");
        assert ann.has(STEEL)==3&&bob.has(STEEL)==50&&bob.purse()==2000&&ann.purse()==3000;
        world();empty();assert ann.purse()==3000&&deal()==0;

        final int a=breaks("whole",Check::whole), b=breaks("cancelled",Check::cancelled), c=breaks("empty",Check::empty), d=breaks("closed deal",Check::closedDeal);
        assert a>900&&b>400&&c>150&&d>400:a+" "+b+" "+c+" "+d;

        // Лишнее, дорогое, чужое сырьё и закрытый заказ не принимаются, сумка цела.
        world();place();
        final var steel=bob.bag.getItemByItemId(STEEL);
        assert !PhantomCraftChainStore.supply(bob,order(),steel,11,100,now)&&!PhantomCraftChainStore.supply(bob,order(),steel,2,41,now)&&!PhantomCraftChainStore.supply(bob,order(),steel,0,0,now)&&!PhantomCraftChainStore.supply(bob,order(),steel,51,51,now);
        assert !PhantomCraftChainStore.supply(ann,order(),ann.put(300,5),1,1,now);ann.bag.goods.removeIf(i->i.id==300);Db.rows("items").removeIf(r->num(r,"item_id")==300);
        assert PhantomCraftChainStore.supply(bob,order(),steel,7,140,now)&&!PhantomCraftChainStore.supply(bob,order(),steel,4,1,now)&&PhantomCraftChainStore.supply(bob,order(),steel,3,60,now);
        assert !PhantomCraftChainStore.buy(cat,order(),GEM,6,300,300,now)&&!PhantomCraftChainStore.buy(cat,order(),GEM,5,501,500,now);
        // Собрано не всё — не сделать.
        try{PhantomCraftChainStore.make(deal(),order().id(),dan,now);throw new AssertionError();}catch(SQLException expected){}
        same("refusals");
        final var old=order();PhantomCraftChainStore.back(deal(),old.id(),now);
        assert !PhantomCraftChainStore.supply(bob,old,steel,1,1,now);
        try{PhantomCraftChainStore.back(0,old.id(),now);throw new AssertionError();}catch(SQLException expected){}
        same("closed");
        world();place();final var shut=order();PhantomCraftChainStore.back(deal(),shut.id(),now);
        assert !PhantomCraftChainStore.supply(bob,shut,bob.bag.getItemByItemId(STEEL),1,1,now)&&!PhantomCraftChainStore.buy(cat,shut,GEM,1,90,100,now)&&bob.has(STEEL)==50&&cat.purse()==500;same("closed for all");
        // Сумка полна: вещь ждёт, место появилось — выдана один раз.
        giveAll();PhantomEscrow.payOut(now);world();whole();
        world();ann.bag.slots=1;whole();assert made()==1&&ann.has(READY)==0&&due(SEALED)==1&&ann.purse()==3000-694;same("full bag");
        final var waits=PhantomCraftChainStore.waiting().get(0);
        // Без адены на распечатку — не даром.
        assert !PhantomCraftChainStore.give(ann,waits,1,READY,null,UNSEAL,now);
        ann.bag.slots=80;giveAll();giveAll();assert ann.has(READY)==1&&!PhantomCraftChainStore.give(ann,waits,1,READY,ann.bag.cash,UNSEAL,now)&&ann.purse()==3000-694-UNSEAL;same("given");
        // Номер персонажа достался другому: чужого не получит, через сутки вещь закрыта.
        world();ann.bag.slots=1;whole();ann.bag.slots=80;Db.set("characters","charId",1,"createDate","2026-02-02");
        giveAll();assert ann.has(READY)==0&&due(SEALED)==1;
        PhantomCraftChainStore.tidy(now+1);assert due(SEALED)==1;PhantomCraftChainStore.tidy(now+90000000L);assert due(SEALED)==0&&Db.sum("l2hub_craft_due","gone")==1;
        // Сдатчика удалили до оплаты: его доля вернулась заказчику, заказ не встал.
        world();place();PhantomCraftChainStore.supply(bob,order(),bob.bag.getItemByItemId(STEEL),10,200,now);PhantomCraftChainStore.buy(cat,order(),GEM,5,COST,500,now);
        Db.set("characters","charId",2,"createDate","2026-02-02");
        assert PhantomCraftChainStore.make(deal(),order().id(),dan,now);PhantomEscrow.payOut(now);assert bob.purse()==2000&&ann.purse()==3000-544&&PhantomEscrow.audit(now)==0;
        // Старое убирается, но не раньше, чем всё выдано.
        world();ann.bag.slots=1;whole();PhantomCraftChainStore.tidy(now+70L*86400000);assert Db.count("l2hub_craft_order")==1;
        ann.bag.slots=80;giveAll();PhantomCraftChainStore.tidy(now+70L*86400000);assert Db.count("l2hub_craft_order")==0&&Db.count("l2hub_craft_part")==0&&Db.count("l2hub_craft_due")==0;
        // Клиенту показаны и новая вещь, и пополненная стопка.
        world();cancelled();assert ann.shown!=null&&ann.shown.id==STEEL;
    }
}
"""


def people():
    """Те же люди, что у наград, но с ремеслом, охотой и магазином."""
    text = PEOPLE
    for name in ("PhantomHuntersConfig", "PhantomHunterOutfit", "Rnd", "PhantomTemplate", "PhantomData"):
        text = re.sub(rf"(?m)^class {name}\{{.*\n", "", text)
    return text


CHAIN_WORLD = r"""
class PhantomHuntersConfig{static boolean HUNTER_CRAFT_CHAIN=true;static String HUNTER_CRAFT_CHAIN_RECIPES="546:87:5765/5766/5767, 77, 78, x";static int HUNTER_CRAFT_CHAIN_OVERPAY=10,HUNTER_CRAFT_CHAIN_HOURS=10,HUNTER_CRAFT_FEE_PERCENT=5;}
class Rnd{static int roll=0;static int get(int n){return Math.min(roll,n-1);}}
class PhantomTemplate{final String name;PhantomTemplate(String n){name=n;}boolean isCautious(){return name.startsWith("Shy");}boolean isReckless(){return false;}}
class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return World.players.values().stream().anyMatch(p->p.name.equals(n)&&p.pawn)?new PhantomTemplate(n):null;}}
class PhantomHunterOutfit {static boolean caster(Player p){return p.isMageClass();}
    /** Вещь из набора пешки; занят ли слот цельным доспехом или двуручем. */
    static int set=5765;static boolean blocked;static final Set<Integer> JEWELS=Set.of(9);
    static List<String> allowedGrades(Player p,PhantomTemplate t){return List.of("A");}static int itemFor(String gear,int slot){return set;}static boolean blockedSlot(Player p,int slot){return blocked;}
    static boolean equipBought(Player p,int id){p.worn=p.bag.getItemByItemId(id);if(p.worn!=null)p.worn.equipped=true;return p.worn!=null;}
    static final Map<Integer,Long> town=new HashMap<>();static final Set<Integer> dear=new HashSet<>();
    static long spareAdena(Player p){return p.getAdena();}static Map<Integer,Long> townGoods(Player p){return town;}static boolean junk(Player p,Item i){return !dear.contains(p.id);}
}
class HunterShopPrices{static long shop=90000;static long buyPrice(int id){return shop;}}
class PhantomScarcity{static final Map<Integer,Double> lack=new HashMap<>();static long ceiling(int id){return 0;}static double index(int id){return lack.getOrDefault(id,0.0);}static String name(int id){return "item"+id;}}
/** Живой мастер — в test_player_market.py. */
class PhantomPlayerCrafter{static boolean enabled(){return false;}static void control(long now){}static void place(Player p,long now){}static void make(Player p,long id,long now){}static void refuse(Player p,long id,long now){}static void step(PhantomCraftChainStore.Order o,PhantomEscrow.Deal d,long now){}}
class PhantomCraftChainCommand{static int registered;static void register(){registered++;}
/* окно */
}
class PhantomCraft{static boolean isCrafter(Player p){return p.craft>0;}static int createItemLevel(Player p){return p.craft;}}
class PhantomReputeModel{enum Kind{CRAFT}enum Outcome{DONE,LATE,FAILED}}
class PhantomRepute{static final List<String> said=new ArrayList<>();static String favourite="";
    static boolean enabled(){return true;}
    static boolean ordered(int id,String name,String account,String customer,String buyer,PhantomReputeModel.Outcome o,long paid,long usual){
        if(account==null||buyer==null)return false;
        assert account.equals(name)&&buyer.equals(customer);
        said.add(name+">"+customer+" "+o);return true;}
    static List<Player> choose(Player c,Collection<Player> l,PhantomReputeModel.Kind k){final List<Player> all=new ArrayList<>(l);all.sort(Comparator.comparing((Player p)->!p.name.equals(favourite)).thenComparing(p->p.id));return all;}}
class BodyPart{static int getPaperdollIndex(int part){return part;}}
class FakePlayerBrain{static StringBuilder field(StringBuilder sb,String k,String v){return sb.append('"').append(k).append("\":\"").append(v).append('"');}}
enum StatType{HP,MP}
class RecipePart{final int id,n;RecipePart(int id,int n){this.id=id;this.n=n;}int getItemId(){return id;}int getQuantity(){return n;}}
class RecipeUse{final StatType t;final int v;RecipeUse(StatType t,int v){this.t=t;this.v=v;}StatType getType(){return t;}int getValue(){return v;}}
class RecipeList{final int rate;final StatType use;RecipeList(int rate,StatType use){this.rate=rate;this.use=use;}
    boolean isDwarvenRecipe(){return true;}int getSuccessRate(){return rate;}int getItemId(){return 5290;}int getCount(){return 1;}int getLevel(){return 7;}
    RecipePart[] getRecipes(){return new RecipePart[]{new RecipePart(100,10),new RecipePart(200,5)};}RecipeUse[] getStatUse(){return new RecipeUse[]{new RecipeUse(use,192)};}}
/** Рецепт с настоящим составом. */
class RealRecipe extends RecipeList{final int product;final int[][] parts;RealRecipe(int product,int[][] parts){super(100,StatType.MP);this.product=product;this.parts=parts;}int getItemId(){return product;}RecipePart[] getRecipes(){return Arrays.stream(parts).map(p->new RecipePart(p[0],p[1])).toArray(RecipePart[]::new);}}
class RecipeData{static final Map<Integer,RecipeList> real=new HashMap<>();static RecipeData getInstance(){return new RecipeData();}RecipeList getRecipeList(int id){return real.containsKey(id)?real.get(id):switch(id){case 546->new RecipeList(100,StatType.MP);case 77->new RecipeList(60,StatType.MP);case 78->new RecipeList(100,StatType.HP);default->null;};}}
"""

CHAIN = r"""
class Check {
    static final int STEEL=100, GEM=200;
    static final long HOUR=3600000, T0=1000000;
    static Player ann, bob, cat, dan, eve, liv;
    static PhantomCraftChain chain;
    static List<Player> pawns;
    static long now;

    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomNews.news.clear();PhantomChat.lines.clear();PhantomRepute.said.clear();PhantomRepute.favourite="";
        PhantomScarcity.lack.clear();PhantomHunterOutfit.town.clear();PhantomHunterOutfit.dear.clear();PhantomTownSchema.ok=true;PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=true;Rnd.roll=0;HunterShopPrices.shop=90000;
        ItemTemplate.prices.put(STEEL,20L);ItemTemplate.prices.put(GEM,100L);ItemTemplate.prices.put(5290,1000L);for(int i=5765;i<5768;i++){ItemTemplate.prices.put(i,2000L);ItemTemplate.armor.add(i);}
        ann=new Player(1,"Ann",20000);bob=new Player(2,"Bob",2000);cat=new Player(3,"Cat",50000);dan=new Player(4,"Dan",10);eve=new Player(5,"Eve",10);liv=new Player(6,"Liv",20000);
        pawns=List.of(ann,bob,cat,dan,eve);
        for(Player p:pawns){p.pawn=true;p.zones.add(ZoneId.PEACE);}liv.zones.add(ZoneId.PEACE);
        dan.craft=7;eve.craft=8;dan.mp=eve.mp=500;ann.grade=0;for(Player p:List.of(bob,cat,dan,eve))p.grade=0;ann.grade=5;
        chain=new PhantomCraftChain();now=T0;tick();
    }
    static void tick(){chain.control(pawns,now);if(!ThreadPool.tasks.isEmpty())work();}
    static void later(long ms){now+=ms;tick();}
    /** Окно и заход в город берут время из часов сервера: рабочий поток тоже, поэтому проход делаем сами. */
    static void work(){ThreadPool.tasks.clear();chain.work(now);free();}
    static void free(){try{final var f=PhantomCraftChain.class.getDeclaredField("_working");f.setAccessible(true);((AtomicBoolean)f.get(chain)).set(false);}catch(Exception e){throw new AssertionError(e);}}
    static boolean visit(Player p){final boolean held=chain.visit(p,new PhantomTemplate(p.name),now);work();assert !chain.visit(p,new PhantomTemplate(p.name),now):"still held";return held;}
    static String ask(Player p,String what,long id,long most){final String no=chain.ask(p,what,id,most);work();return no;}
    static PhantomCraftChainStore.Order order(){return chain.orders().isEmpty()?null:chain.orders().get(0);}
    static String page(Player p){final StringBuilder sb=new StringBuilder();PhantomCraftChainCommand.confirm(sb,p,chain.offers().get(546));return sb.toString().replace("\u00a0"," ").replaceAll("(\\d)[ ,.](\\d{3})\\b","$1$2");}
    static long adena(){return Db.rows("items").stream().filter(r->((Number)r.get("item_id")).intValue()==57).mapToLong(r->((Number)r.get("count")).longValue()).sum()+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Рецепты с шансом ниже 100 %, с HP и мусор в настройке не принимаются.
        world();assert chain.offers().keySet().equals(Set.of(546))&&PhantomCraftChainCommand.registered==1;

        // Пешка заказывает сама: своё сырьё, добытое другим, работа мастера, распечатка, доброе имя.
        final long start=adena();
        assert visit(ann)&&order()!=null&&order().customer()==1&&order().maker()==4&&PhantomChat.lines.size()==1:order();
        final long total=10*21+5*103+100;assert ann.purse()==20000-total:ann.purse();
        assert PhantomCraftChain.missing().equals(Map.of(STEEL,10L,GEM,5L))&&PhantomCraftChain.offer(STEEL,now)==16&&PhantomCraftChain.offer(300,now)==0;
        assert !visit(ann):"заглядывает не чаще паузы";
        bob.put(STEEL,30);assert visit(bob)&&bob.has(STEEL)==20&&bob.purse()==2160&&order().missing(STEEL)==0:bob.purse();
        cat.put(GEM,2);PhantomHunterOutfit.dear.add(3);assert !visit(cat)&&cat.has(GEM)==2:"нужное себе не сдаёт";
        PhantomHunterOutfit.dear.clear();later(HOUR);assert visit(cat)&&order().missing(GEM)==3;
        final StringBuilder sb=new StringBuilder();chain.json(sb,dan);assert sb.toString().equals("\"craft\":{\"role\":\"maker\",\"item\":\"item5290\",\"with\":\"Ann\"},"):sb;
        // Торговец продаёт недостающее: до четверти срока не бегают.
        PhantomHunterOutfit.town.put(GEM,100L);later(HOUR);assert !visit(cat);later(2*HOUR);
        PhantomHunterOutfit.town.put(GEM,104L);assert !visit(cat):"дороже потолка не берут";
        later(HOUR);PhantomHunterOutfit.town.put(GEM,100L);final long purse=cat.purse();dan.zones.clear();
        assert visit(cat)&&order().full()&&cat.purse()==purse+9:cat.purse()-purse;
        // Мастер не в городе — ждём; пришёл — сделал.
        later(60000);assert order()!=null&&PhantomRepute.said.isEmpty();
        dan.zones.add(ZoneId.PEACE);dan.mp=100;later(60000);assert order()!=null:"MP мало";
        dan.mp=500;later(60000);
        assert order()==null&&ann.has(5765)==1&&ann.has(5290)==0&&dan.purse()==110&&dan.mp==308&&PhantomRepute.said.equals(List.of("Dan>Ann DONE"))&&PhantomNews.news.size()==1:PhantomRepute.said;
        assert adena()==start-300-87&&PhantomEscrow.open("craft").isEmpty():adena()-start;

        // Живой: окно, чужие цены, своё сырьё даром, вторая заявка, отмена.
        world();
        assert ask(liv,"order",546,total-1)==null&&order()==null&&liv.said.get(0).contains("Цены сменились");
        assert ask(liv,"order",546,total)==null&&order().customer()==6&&liv.purse()==20000-total;
        assert ask(liv,"order",546,total).contains("уже есть заказ");
        liv.put(STEEL,4);assert ask(liv,"give",order().id(),0)==null&&liv.has(STEEL)==0&&liv.purse()==20000-total&&order().missing(STEEL)==6;
        bob.put(STEEL,1);assert visit(bob);
        ask(bob,"cancel",order().id(),0);assert order()!=null;
        final var stranger=new Player(7,"Sam",0);stranger.zones.add(ZoneId.PEACE);ask(stranger,"cancel",order().id(),0);assert order()!=null:"чужой заказ не отменить";
        assert ask(liv,"cancel",order().id(),0)==null&&order()==null&&liv.has(STEEL)==5&&liv.purse()==20000-16&&bob.purse()==2016:liv.purse();
        liv.zones.clear();assert ask(liv,"order",546,total).contains("в городе")&&chain.orders().isEmpty();
        // Живому вещь отдают запечатанной.
        world();ask(liv,"order",546,total);bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(30000);assert liv.has(5290)==1&&liv.has(5765)==0;

        // Дефицит: осторожный мастер не берётся, обычный — до предела; срок и цена растут.
        world();PhantomScarcity.lack.put(GEM,0.6);
        ask(liv,"order",546,99999);assert order().expires()-order().created()==16*HOUR&&order().needs().get(GEM).top()==134:order();
        world();PhantomScarcity.lack.put(GEM,0.8);ask(liv,"order",546,99999);assert order()==null&&liv.purse()==20000&&liv.said.get(0).contains("дефицит");
        PhantomHunterOutfit.town.put(GEM,100L);ask(liv,"order",546,99999);assert order()!=null:"у торговца есть — дефицита нет";

        // Мастер пропал: заказ другому, прежнему — провал.
        world();ask(liv,"order",546,total);bob.put(STEEL,10);bob.put(GEM,5);dan.zones.clear();eve.zones.clear();visit(bob);
        later(HOUR);assert order().maker()==4;later(HOUR+60000);assert order().maker()==5&&PhantomRepute.said.equals(List.of("Dan>Liv FAILED")):order().maker();
        eve.zones.add(ZoneId.PEACE);later(60000);assert order()==null&&liv.has(5290)==1&&eve.purse()==110;
        // Покупатель вышел. Готовность и оплата учтены до выдачи, повторный проход не даёт второго голоса.
        world();ask(liv,"order",546,total);World.players.remove(6);bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(60000);
        assert order()==null&&Db.sum("l2hub_craft_due","rest")==1&&PhantomRepute.said.equals(List.of("Dan>Liv DONE")):PhantomRepute.said;
        liv=liv.reload();later(60000);assert liv.has(5290)==1&&PhantomRepute.said.size()==1;
        // Мастера выгрузили. После замены срыв принадлежит прежнему, успех — следующему.
        world();ask(liv,"order",546,total);World.players.remove(4);bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(2*HOUR+60000);
        assert order().maker()==5&&PhantomRepute.said.equals(List.of("Dan>Liv FAILED"));
        later(60000);assert order()==null&&PhantomRepute.said.equals(List.of("Dan>Liv FAILED","Eve>Liv DONE"));
        // Некого поставить на замену. Второго штрафа за сам возврат нет.
        world();ask(liv,"order",546,total);World.players.remove(4);World.players.remove(5);bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(2*HOUR+60000);
        assert order().maker()==0;later(13*HOUR);assert order()==null&&PhantomRepute.said.equals(List.of("Dan>Liv FAILED"));
        // Заказчик удалён. Новый герой с тем же номером и именем не участвует даже заочно.
        world();ask(liv,"order",546,total);World.players.remove(6);Db.set("characters","charId",6,"createDate","2026-02-02");
        bob.put(STEEL,10);bob.put(GEM,5);visit(bob);assert order()==null&&PhantomRepute.said.isEmpty();
        // Имя решает, к кому идти.
        world();PhantomRepute.favourite="Eve";ask(liv,"order",546,total);assert order().maker()==5;

        // Срок: сырьё и остаток — заказчику, сдатчик получил своё.
        world();ask(liv,"order",546,total);bob.put(STEEL,4);visit(bob);later(10*HOUR-60000);assert order()!=null;later(60000);
        assert order()==null&&liv.has(STEEL)==4&&liv.purse()==20000-64&&bob.purse()==2064&&PhantomRepute.said.isEmpty();
        // Собрано, но никто не сделал: ждём ещё, потом назад, виноват мастер.
        world();ask(liv,"order",546,total);dan.craft=0;eve.craft=0;bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(13*HOUR);assert order()==null&&liv.has(GEM)==5&&PhantomRepute.said.contains("Dan>Liv FAILED");

        // Ключ выключили посреди дела: всё назад, потом тишина.
        world();ask(liv,"order",546,total);bob.put(STEEL,4);visit(bob);PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=false;later(60000);
        assert chain.orders().isEmpty()&&liv.has(STEEL)==4&&liv.purse()==20000-64&&!chain.visit(bob,new PhantomTemplate("Bob"),now+HOUR)&&PhantomCraftChain.missing().isEmpty();
        assert ask(liv,"order",546,total).contains("недоступны");
        // Выключено и таблиц нет: базу не трогаем.
        world();Db.wipe();PhantomEscrow.create();PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=false;chain=new PhantomCraftChain();tick();assert !Db.data.containsKey("l2hub_craft_order")&&Db.data.containsKey("l2hub_escrow_due");final int steps=Db.step;later(HOUR);assert Db.step==steps;

        // Процесс убит посреди заказа: новый читает базу.
        world();ask(liv,"order",546,total);bob.put(STEEL,10);visit(bob);chain=new PhantomCraftChain();now+=60000;tick();
        assert order().customer()==6&&order().missing(STEEL)==0&&order().missing(GEM)==5;bob.put(GEM,5);assert visit(bob);later(30000);assert liv.has(5290)==1;
        // База лежит: деньги на месте, человеку сказали, пешка не застряла.
        world();Db.down=true;assert ask(liv,"order",546,total)==null&&liv.purse()==20000&&liv.said.get(0).contains("база");
        assert visit(ann)&&ann.purse()==20000;
        Db.down=false;later(60000);assert order()==null&&ask(liv,"order",546,total)==null&&order()!=null;

        // Сделанное пешка надевает в городе, даже в пустой слот; живой и вернувшееся сырьё ни при чём.
        world();assert PhantomCraftChain.promised(ann)==-1;assert visit(ann)&&PhantomCraftChain.promised(ann)==1&&PhantomCraftChain.promised(bob)==-1:"вторую такую не покупает";PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=false;assert PhantomCraftChain.promised(ann)==-1;PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=true;
        bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(60000);assert ann.has(5765)==1&&ann.worn==null;assert PhantomCraftChain.promised(ann)==1&&PhantomCraftChain.keeps(ann,ann.bag.getItemByItemId(5765))&&!PhantomCraftChain.keeps(bob,ann.bag.getItemByItemId(5765)):"и не продаёт";
        later(HOUR);visit(ann);assert ann.worn!=null&&ann.worn.id==5765&&chain.own(ann)==null:"надела и второй раз не заказала";assert PhantomCraftChain.promised(ann)==-1&&!PhantomCraftChain.keeps(ann,ann.worn);
        // Надела мимо городского дела (в пати с игроком): место снова свободно для покупок.
        world();visit(ann);bob.put(STEEL,10);bob.put(GEM,5);visit(bob);later(60000);assert PhantomCraftChain.promised(ann)==1;ann.bag.getItemByItemId(5765).equipped=true;assert PhantomCraftChain.promised(ann)==-1&&!PhantomCraftChain.keeps(ann,ann.bag.getItemByItemId(5765));
        world();assert visit(ann)&&PhantomCraftChain.promised(ann)==1;later(13*HOUR);assert chain.own(ann)==null&&PhantomCraftChain.promised(ann)==-1:"срок вышел — покупает снова";

        // Окно: магазин дешевле аванса с распечаткой — сказано, дороже или не продают — нет.
        world();assert !page(liv).contains("Выгоднее магазин");
        PhantomHunterOutfit.town.put(5765,total+86);assert page(liv).contains("Выгоднее магазин: готовая вещь там стоит "+(total+86)+" аден."):page(liv);
        PhantomHunterOutfit.town.put(5765,total+87);assert !page(liv).contains("Выгоднее магазин");

        // Пешка не заказывает, когда не по грейду, не по карману, дороже магазина или надето лучше.
        world();ann.grade=0;assert !visit(ann);
        world();ann.set(800);assert !visit(ann);
        world();HunterShopPrices.shop=700;assert !visit(ann);
        // Заказ с распечаткой — 912: переплата до 10 % — ещё заказ, больше — уже нет; ноль — не дороже магазина.
        world();HunterShopPrices.shop=830;assert visit(ann);world();HunterShopPrices.shop=829;assert !visit(ann);
        world();PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_OVERPAY=0;HunterShopPrices.shop=911;assert !visit(ann);world();HunterShopPrices.shop=912;assert visit(ann);PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_OVERPAY=10;
        // Чужого не заказывает: пустой слот — только своим набором, к двуручу щит не нужен, другой вид не наденет, корпус и штаны чужого комплекта — тоже.
        world();PhantomHunterOutfit.set=1;assert !visit(ann);ItemTemplate.armor.add(100);world();ann.worn=new Item(1,100,1);assert visit(ann);
        world();ann.worn=new Item(1,100,1);ItemTemplate.other.add(100);assert !visit(ann);ItemTemplate.other.clear();
        world();ann.worn=new Item(1,100,1);ItemTemplate.slot=2;assert !visit(ann);PhantomHunterOutfit.set=5765;world();ann.worn=new Item(1,100,1);assert visit(ann);ItemTemplate.slot=1;ItemTemplate.armor.remove(100);
        world();PhantomHunterOutfit.blocked=true;assert !visit(ann);PhantomHunterOutfit.blocked=false;
        world();ann.worn=new Item(1,5767,1);assert !visit(ann);
        world();ann.worn=new Item(1,100,1);assert visit(ann);
        world();Rnd.roll=99;assert !visit(ann);
    }
}
"""

# Выжимка из датапака High Five: Recipes.xml, stats/items и мультиселлы GM-шопа (цены предмета и шопа одинаковые).
RECIPES = {
    384: (110, ((4154, 1), (4077, 13), (4046, 1), (1890, 9), (1888, 3), (1894, 3), (4043, 3), (1460, 20), (2132, 4))),
    532: (5305, ((5355, 1), (5489, 13), (5551, 1), (1894, 40), (1895, 24), (4043, 8), (1460, 21), (2132, 39))),
    546: (5290, ((5393, 1), (5508, 13), (5552, 1), (1894, 20), (1885, 12), (4043, 4), (1460, 18), (2132, 19))),
}
PRICES = {
    110: 649800, 5305: 1670000, 2405: 1670000, 5290: 890000, 5765: 890000, 5766: 890000, 5767: 890000,
    4154: 16900, 4077: 4446, 4046: 90400, 1890: 13100, 1888: 6600, 1894: 5700, 4043: 6000, 1460: 9000, 2132: 10000,
    5355: 43400, 5489: 15153, 5551: 238000, 1895: 700, 5393: 23200, 5508: 8530, 5552: 385000, 1885: 2400,
}

REAL = r"""
class Check {
    static PhantomCraftChain chain;static Player ann;static long now=1000000;
    /** Заказывает ли пешка единственный рецепт; сколько отложено. */
    static long order(String recipe,int overpay){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownSchema.ok=true;ItemTemplate.armor.clear();
        PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_RECIPES=recipe;PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_OVERPAY=overpay;PhantomHuntersConfig.HUNTER_CRAFT_FEE_PERCENT=@fee;
        /* цены */
        ann=new Player(1,"Ann",5000000);final Player dan=new Player(2,"Dan",10);
        for(Player p:List.of(ann,dan)){p.pawn=true;p.grade=5;p.zones.add(ZoneId.PEACE);}dan.craft=7;dan.mp=500;
        chain=new PhantomCraftChain();chain.control(List.of(ann,dan),now);chain.work(now);
        assert chain.offers().size()==1:recipe;
        final PhantomCraftChain.Offer offer=chain.offers().values().iterator().next();
        final int thing=offer.plan().variant(0,offer.product());ItemTemplate.armor.add(thing);PhantomHunterOutfit.set=thing;HunterShopPrices.shop=PhantomHunterOutfit.town.get(thing);
        chain.visit(ann,new PhantomTemplate("Ann"),now);chain.work(now);
        return chain.orders().isEmpty()?0:5000000-ann.purse();
    }
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        for(String recipe:"@recipes".split(","))for(int overpay:new int[]{@overpay,0})assert order(recipe,overpay)>0:"пешка не заказывает "+recipe+" при переплате "+overpay;
        // Сырьё по потолку и работа, без распечатки: 574 643 + 32 490 и 1 390 700 + 83 500.
        assert order("384",0)==607133&&order("532:162750:2405",0)==1474200;
        // Прежний рецепт: одно сырьё дороже готовых перчаток.
        assert order("546:87000:5765/5766/5767",@overpay)==0;
    }
}
"""

BUYERS = r"""
import java.util.concurrent.*;
class Check {
    static final int ORE=1;
    static Player hunter(int id){final Player p=new Player(id);World.players.add(p);return p;}
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        final Player ann=hunter(1),bob=hunter(2),live=hunter(3);final PhantomHunterManager.Hunter a=new PhantomHunterManager.Hunter(),b=new PhantomHunterManager.Hunter();
        // Спросили дважды, потом другой: место никто не занял.
        assert PhantomScarcity.buyOrder(ann,0)!=null&&PhantomScarcity.buyOrder(ann,0)!=null:"второй запрос отвечает так же";
        assert PhantomScarcity.buyOrder(bob,0)!=null:"чужой вопрос места не занимает";
        // Живой скупает то же сырьё, лавок пешек ещё нет.
        live.shop.items.add(new TradeItem(ORE,40,50));live.store=PrivateStoreType.BUY;
        assert PhantomScarcity.demand().get(ORE)==140:"спрос живого виден "+PhantomScarcity.demand();
        assert PhantomHunterManager.openBuyStore(a,ann,0)&&ann.store==PrivateStoreType.BUY&&a.buyItemId==ORE:"лавка открылась после вопроса";
        assert PhantomScarcity.demand().get(ORE)==140:"своя лавка уже в заказе, живой — сверх него "+PhantomScarcity.demand();
        assert PhantomScarcity.buyOrder(bob,0)==null&&!PhantomHunterManager.openBuyStore(b,bob,0):"на предмет один скупщик";
        assert PhantomScarcity.buyOrder(ann,0)!=null:"себе место не закрывает";
        // Закрыл — место свободно.
        PhantomHunterManager.closeStore(a,ann);
        assert ann.store==PrivateStoreType.NONE&&PhantomHunterManager.openBuyStore(b,bob,0):"закрытие освобождает место";
        assert PhantomScarcity.buyOrder(ann,0)==null;PhantomHunterManager.closeStore(b,bob);
        // Лавка с вещью не для заказа сырьё не занимает.
        PhantomMarket.gear=new PhantomMarket.Order(9,5,10,"sword",1);assert PhantomHunterManager.openBuyStore(a,ann,0)&&PhantomScarcity.buyOrder(bob,0)!=null;
        PhantomScarcity.on=false;assert PhantomScarcity.buyOrder(bob,0)==null;
    }
}
class PhantomScarcity {
    static boolean on=true;static final Set<Integer> _raw=Set.of(Check.ORE);static boolean enabled(){return on;}static double index(int id){return 0.5;}
    /* дефицит */
}
class PhantomHunterManager {
    static final Logger LOGGER=Logger.getLogger("test");
    static class Hunter{boolean storeOpen;int buyItemId,storeTries,bagAfterTown,slotsAfterTown;long lastStoreSession,phaseUntil,loadAfterTown;PhantomTemplate template;Map<Integer,Integer> unsold=new HashMap<>();}
    /* лавки */
}
class PhantomTemplate{}
class PhantomCraftChain{static Map<Integer,Long> missing(){return Map.of(Check.ORE,100L);}static long offer(int id,long now){return 100;}}
class PhantomRequests{static Map<Integer,Long> missing(){return Map.of(Check.ORE+1,7L);}}
class PhantomMarketTowns{record Town(String en){}static Town name(Player p){return new Town("Giran");}}
class PhantomMarket{record Order(int itemId,long price,long shopPrice,String name,long count){}static Order gear;static Order buyOrder(Player p,PhantomTemplate t){return gear!=null?gear:PhantomScarcity.buyOrder(p,0);}}
class PhantomHunterOutfit{static long spareAdena(Player p){return 100000;}static boolean equipBought(Player p,int id){return false;}static List<Item> storeGoods(Player p){return List.of();}}
class PhantomHuntersConfig{static int HUNTER_STORE_MIN_MINUTES=20,HUNTER_STORE_MAX_MINUTES=40;}
class PhantomPets{static void leaveSaddle(Player p){}}
class PhantomText{static String tr(String s){return s;}}
class PhantomCompat{static TradeItem addBuyItem(TradeList l,int id,long n,long price){final TradeItem t=new TradeItem(id,n,price);l.items.add(t);return t;}}
class Rnd{static int get(int a,int b){return a;}}
class World{static final List<Player> players=new ArrayList<>();static List<Player> getPlayers(){return players;}}
enum PrivateStoreType{NONE,BUY,SELL}
record PrivateStoreMsgBuy(Player p){}
class ItemTemplate{int id;ItemTemplate(int id){this.id=id;}int getId(){return id;}String getName(){return "item"+id;}long getReferencePrice(){return 100;}boolean isTradeable(){return true;}boolean isStackable(){return true;}}
class ItemData{static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return new ItemTemplate(id);}}
class Item{int getObjectId(){return 0;}}
class TradeItem{final int id;final long n,price;TradeItem(int id,long n,long price){this.id=id;this.n=n;this.price=price;}ItemTemplate getItem(){return new ItemTemplate(id);}long getCount(){return n;}int getObjectId(){return 0;}}
class TradeList{final List<TradeItem> items=new ArrayList<>();List<TradeItem> getItems(){return items;}int getItemCount(){return items.size();}void clear(){items.clear();}void setTitle(String s){}}
class Bag{int getSize(){return 0;}int getNonQuestSize(){return 0;}Item getItemByObjectId(int id){return null;}}
class Player{
    final int id;final TradeList shop=new TradeList();PrivateStoreType store=PrivateStoreType.NONE;Player(int id){this.id=id;}int getObjectId(){return id;}String getName(){return "P"+id;}long getAdena(){return 100000;}
    TradeList getBuyList(){return shop;}TradeList getSellList(){return shop;}PrivateStoreType getPrivateStoreType(){return store;}void setPrivateStoreType(PrivateStoreType t){store=t;}void broadcastUserInfo(){}void broadcastPacket(Object o){}
    boolean isSitting(){return false;}void sitDown(){}void standUp(){}Bag getInventory(){return new Bag();}long getCurrentLoad(){return 0;}
}
"""

MODEL = r"""
class Check {
    public static void main(String[] a){
        final List<String> wrong=new ArrayList<>();
        final var plans=PhantomCraftChainModel.plans("546:87000:5765/5766/5767, 25; 7:1, x, -3, 9:5:0/1,",wrong);
        assert plans.keySet().equals(Set.of(546,25))&&wrong.equals(List.of("7:1","x","-3","9:5:0/1")):plans+" "+wrong;
        final var gloves=plans.get(546);
        assert gloves.unseal()==87000&&gloves.variant(0,5290)==5765&&gloves.variant(2,5290)==5767&&plans.get(25).variant(2,1882)==1882;
        final Map<Integer,PhantomCraftChainModel.Need> needs=new LinkedHashMap<>();needs.put(5,new PhantomCraftChainModel.Need(3,100));needs.put(4,new PhantomCraftChainModel.Need(1,7));
        assert PhantomCraftChainModel.unpack(PhantomCraftChainModel.pack(needs)).equals(needs)&&PhantomCraftChainModel.cost(needs)==307;
        // Потолок: торговец важнее цены предмета, дефицит поднимает цену только того, чего он не продаёт.
        assert PhantomCraftChainModel.top(1000,5,1)==1030&&PhantomCraftChainModel.top(0,1000,0)==1030&&PhantomCraftChainModel.top(0,1000,1)==1545;
        assert PhantomCraftChainModel.worth(110,100,10)&&!PhantomCraftChainModel.worth(111,100,10)&&PhantomCraftChainModel.worth(100,100,0)&&!PhantomCraftChainModel.worth(101,100,0)&&PhantomCraftChainModel.worth(5,0,0);
        // Цена растёт к середине срока и никогда не выше потолка.
        long last=0;for(long t=0;t<=100;t+=5){final long p=PhantomCraftChainModel.offer(1000,0,100,t);assert p>=last&&p>=750&&p<=1000;last=p;}
        assert PhantomCraftChainModel.offer(1000,0,100,0)==750&&PhantomCraftChainModel.offer(1000,0,100,50)==1000&&PhantomCraftChainModel.offer(1,0,100,0)==1;
        assert !PhantomCraftChainModel.errands(0,100,24)&&PhantomCraftChainModel.errands(0,100,25);
        assert PhantomCraftChainModel.term(10,0)==36000000&&PhantomCraftChainModel.term(10,1)==72000000;
        assert PhantomCraftChainModel.takes(0,0.5,false,false)&&!PhantomCraftChainModel.takes(0,0.5,true,false)&&!PhantomCraftChainModel.takes(0,0.8,false,false)&&PhantomCraftChainModel.takes(0,0.8,false,true)&&!PhantomCraftChainModel.takes(2,0,false,true);
        final long late=PhantomCraftChainModel.LATE;
        assert PhantomCraftChainModel.step(false,100,99)==PhantomCraftChainModel.Step.GATHER&&PhantomCraftChainModel.step(false,100,100)==PhantomCraftChainModel.Step.RETURN
            &&PhantomCraftChainModel.step(true,100,99+late)==PhantomCraftChainModel.Step.CRAFT&&PhantomCraftChainModel.step(true,100,100+late)==PhantomCraftChainModel.Step.RETURN;
    }
}
"""

SCARCITY = r"""
class Check {
    static final int ORE=1, SOLD=2;
    static final long ROUND=600000;
    public static void main(String[] a){
        // Потолок у торговца: сколько ни проси, дефицита нет.
        final var m=new PhantomScarcityModel();
        for(int i=0;i<50;i++)assert !m.measure(SOLD,true,0,0,0,0.17,100000,i);
        assert m.index(SOLD)==0&&m.good(SOLD).index==0;
        // Без спроса — тоже.
        for(int i=0;i<50;i++)assert !m.measure(ORE,false,0,0,0,0.17,0,i);
        m.forget();assert m.good(ORE)==null&&m.good(SOLD)!=null;

        // Мир из 1000 охотников: появился спрос, запаса нет. 200 спотов, на трёх падает руда.
        final var world=new PhantomScarcityModel();
        final int people=1000;final int[] spot=new int[people];final Random r=new Random(4);
        for(int i=0;i<people;i++)spot[i]=3+r.nextInt(197);
        long stock=0, gained=0, now=0;int began=-1, over=-1, most=0, visitors=0;final List<Integer> crowd=new ArrayList<>();
        for(int round=0;round<150;round++){
            now+=ROUND;
            // Спрос: 600 штук разом, расходуется понемногу; с 100-го круга не нужно ничего.
            final long demand=round>=100?0:600;
            final boolean flip=world.measure(ORE,false,stock,gained,0,ROUND/3600000.0,demand,now);
            if(flip&&began<0)began=round;else if(flip&&over<0)over=round;
            world.wanted(world.index(ORE)>0&&demand>0?Map.of(ORE,world.index(ORE)):Map.of());
            gained=0;
            // Каждый круг четверть охотников возвращается из города и выбирает место.
            for(int i=0;i<people;i++){
                final String name="n"+i;final long at=now+(long)i*ROUND/people;
                final int mine=world.digging(name,at);
                if(r.nextInt(4)==0){
                    if(mine!=0){spot[i]=r.nextInt(3);}
                    else if(world.open(name,ORE,people,at)&&world.hire(name,ORE,people,r.nextDouble(),at)){spot[i]=r.nextInt(3);visitors++;}
                    else if(spot[i]<3)spot[i]=3+r.nextInt(197);
                }
                if(spot[i]<3)gained+=5;
            }
            stock+=gained;
            final int now3=(int)Arrays.stream(spot).filter(s->s<3).count();crowd.add(now3);most=Math.max(most,now3);
        }
        assert began>=0&&began<4:"дефицит заметен за несколько подсчётов: "+began;
        assert over>began&&over<60:"добыча закрыла спрос: "+over;
        assert visitors>=2&&most>=2&&most<=PhantomScarcityModel.MAX_DIGGERS+4:"занятие сменили немногие: "+visitors+", разом "+most;
        assert crowd.get(149)==0&&world.diggers()==0:"после насыщения разошлись: "+crowd;
        assert world.index(ORE)==0;

        // Пороги разные: около границы признак не дрожит.
        final var edge=new PhantomScarcityModel();int flips=0;
        for(int i=0;i<200;i++)flips+=edge.measure(ORE,false,i%2==0?50:80,0,0,0.17,100,i)?1:0;
        assert flips==1:flips;

        // Наём: по одному с паузой, не больше предела, отдых после срока.
        final var h=new PhantomScarcityModel();h.wanted(Map.of(ORE,1.0));
        assert h.hire("a",ORE,1000,0,0)&&!h.hire("b",ORE,1000,0,1)&&h.hire("b",ORE,1000,0,PhantomScarcityModel.HIRE_GAP);
        assert h.digging("a",PhantomScarcityModel.SPELL_MIN-1)==ORE&&h.digging("a",PhantomScarcityModel.SPELL_MIN)==0&&!h.open("a",ORE,1000,PhantomScarcityModel.SPELL_MIN+1)&&h.open("a",ORE,1000,PhantomScarcityModel.SPELL_MIN+PhantomScarcityModel.REST+1);
        // Хватило — отпустили раньше срока.
        h.wanted(Map.of());assert h.digging("b",PhantomScarcityModel.HIRE_GAP+1)==0&&!h.hire("c",ORE,1000,0,PhantomScarcityModel.HIRE_GAP*9);
        // Доля мира: в мире из десяти человек добытчиков двое.
        final var small=new PhantomScarcityModel();small.wanted(Map.of(1,1.0,2,1.0,3,1.0));int n=0;
        for(int i=0;i<30;i++)n+=small.hire("s"+i,1+i%3,10,1,i*PhantomScarcityModel.HIRE_GAP)?1:0;
        assert n==2:n;
        assert PhantomScarcityModel.limit(0)==0&&PhantomScarcityModel.limit(0.05)==1&&PhantomScarcityModel.limit(1)==PhantomScarcityModel.MAX_DIGGERS;

        // Перепроданное — не добыча.
        final var t=new PhantomScarcityModel();t.measure(ORE,false,10,100,100,1,50,0);assert t.good(ORE).mined==0&&t.good(ORE).traded>0;
        // Цена: дороже не больше чем в полтора раза и не дороже торговца.
        assert PhantomScarcityModel.price(1000,1,0)==1500&&PhantomScarcityModel.price(1000,0,0)==1000&&PhantomScarcityModel.price(1000,1,1200)==1200&&PhantomScarcityModel.price(1300,1,1200)==1300;
        // Выгода: ради копеек на пустое место не идут.
        assert PhantomScarcityModel.pays(100,10,100)&&!PhantomScarcityModel.pays(100,0,100)&&!PhantomScarcityModel.pays(10,5,100)&&PhantomScarcityModel.pays(10,60,100);

        // Перезапуск: состояние то же, битое пропущено.
        final var s=new PhantomScarcityModel();for(int i=0;i<4;i++)s.measure(ORE,false,0,0,0,0.17,100,7);
        final var back=new PhantomScarcityModel();final List<String> lines=new ArrayList<>(s.save());lines.add("2;NaN;true;0;0;0");lines.add("3;0.5");lines.add("");
        assert back.load(lines)==3&&back.index(ORE)==s.index(ORE)&&back.index(ORE)>0&&back.goods().size()==1;
    }
}
"""

if __name__ == "__main__":
    unittest.main()