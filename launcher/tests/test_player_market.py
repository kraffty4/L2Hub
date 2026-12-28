# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Рынок для игрока (раздел 4.228): заявка «куплю» ждёт без него, живой мастер, живой продаёт услуги.

Настоящий код книг, кассы и кошелька High Five; база — маленький SQL в памяти. Обрыв ставится перед каждым обращением к базе и после него, всех видов:
после него у каждой адены и каждой вещи ровно одно место, а после следующего прохода — ровно один исход.
"""
import json
import re
import unittest

try:
    from .test_craft_chain import CHAIN_WORLD, people, store
    from .test_escrow import ENGINE, IMPORTS, MODS, PEOPLE, ROOT, WORLD, body, money, nested
    from .test_hunter_market_chat import run_java, source
    from . import test_services
except ImportError:
    from test_craft_chain import CHAIN_WORLD, people, store
    from test_escrow import ENGINE, IMPORTS, MODS, PEOPLE, ROOT, WORLD, body, money, nested
    from test_hunter_market_chat import run_java, source
    import test_services

H5 = "ct26_highfive"
swap = test_services.swap


def local(src):
    return re.sub(r"(?<![\w.])tr\(", "PhantomText.tr(", src).replace("public final class", "class")


def request_store():
    return nested(body(source("RequestStore")), "PhantomEscrow", "Deal", "Share")


def query():
    text = source("MarketQuery")
    return text[text.index("record PhantomMarketQuery("):]


def requests():
    src = nested(body(source("Requests")), "PhantomEscrow", "Deal")
    src = nested(src, "PhantomRequestModel", "Named")
    src = nested(src, "PhantomRequestStore", "Due", "Request")
    return local(src).replace("return SingletonHolder.INSTANCE;", "return Check.book;")


def request_world():
    return swap(
        WORLD,
        ("static final long MAX_ADENA=100000;", "static final long MAX_ADENA=100000;static final int ADENA_ID=57;"),
        ("boolean validateWeightByItemId(int id,long n){return true;}", "long load=Long.MAX_VALUE;boolean validateWeightByItemId(int id,long n){return n<=load;}"),
        ("boolean isTradeable(){return true;}", "boolean isTradeable(){return id!=77;}boolean isQuestItem(){return false;}"),
        ("class ItemData{static ItemData getInstance(){return new ItemData();}", "class ItemData{static ItemData getInstance(){return new ItemData();}ItemTemplate[] getAllItems(){return new ItemTemplate[]{null,new ItemTemplate(77),new ItemTemplate(100),new ItemTemplate(101),new ItemTemplate(1870),new ItemTemplate(6000)};}"),
    )


def crafter():
    src = nested(body(source("PlayerCrafter")), "PhantomEscrow", "Deal")
    src = nested(src, "PhantomCraftChainModel", "Need")
    src = nested(src, "PhantomCraftChainStore", "Order")
    src = nested(src, "PhantomErrandModel", "Reply", "Word")
    src = nested(src, "PhantomPlayerCrafterModel", "Part")
    src = nested(src, "PhantomReputeModel", "Kind", "Outcome")
    src = src[:src.index("\t// ---------- Самопроверка ----------")] + "}\n"
    return local(src).replace("private static", "static").replace("private enum", "enum") + body(source("PlayerCrafterModel"))


def chain():
    try:
        from .test_craft_chain import chain as real
    except ImportError:
        from test_craft_chain import chain as real
    return real()


def crafter_world():
    world = WORLD.replace("static final int PAPERDOLL_CHEST=0;", "static final int PAPERDOLL_CHEST=0,PAPERDOLL_LEGS=2;")
    world = world.replace("int getBodyPart(){return armor.contains(id)?1:-1;}", 'int getBodyPart(){return armor.contains(id)?1:-1;}Object getItemType(){return "HEAVY";}boolean isMagicWeapon(){return false;}')
    world = swap(
        world,
        ("class Location{final int x;Location(int x){this.x=x;}}", "class Location{final int x;Location(int x){this.x=x;}Location(int x,int y,int z){this.x=x;}}"),
        ("static Player getPlayer(int id){return players.get(id);}", "static Player getPlayer(int id){return players.get(id);}static Collection<Player> getPlayers(){return players.values();}"),
        ("boolean isInCombat(){return false;}", "boolean fight;boolean isInCombat(){return fight;}"),
        ("    int craft,grade;double mp;", """    final List<RecipeList> book=new ArrayList<>();PrivateStoreType store=PrivateStoreType.NONE;final Map<Integer,ManufactureItem> listed=new HashMap<>();
    Collection<RecipeList> getDwarvenRecipeBook(){return book;}boolean hasRecipeList(int id){return book.stream().anyMatch(r->r.getId()==id);}PrivateStoreType getPrivateStoreType(){return store;}Map<Integer,ManufactureItem> getManufactureItems(){return listed;}
    boolean isSitting(){return false;}void standUp(){}void setRunning(){}Player getAI(){return this;}void setIntentionMoveTo(Location l){x+=Math.clamp(l.x-x,-1000,1000);}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}double getMaxMp(){return 500;}
    int craft,grade;double mp;"""),
    )
    extra = CHAIN_WORLD
    extra = re.sub(r"(?m)^class PhantomPlayerCrafter\{.*\n", "", extra).replace("/* окно */", "")
    extra = swap(
        extra,
        ("class PhantomHuntersConfig{static boolean HUNTER_CRAFT_CHAIN=true;", "class PhantomHuntersConfig{static boolean HUNTER_PLAYER_CRAFTER=true;static boolean HUNTER_CRAFT_CHAIN=false;"),
        ("boolean isCautious()", "List<String> getAliases(){return List.of(name.toLowerCase());}boolean isCautious()"),
        ("static boolean equipBought(", "static int shot=0;static int shotId(Player p){return shot;}static int ordinaryShot(Player p){return shot;}static long count(Player p,int id){return p.has(id);}static boolean equipBought("),
        ("enum Outcome{DONE,LATE,FAILED}", "enum Outcome{DONE,LATE,FAILED,RETURNED}"),
        ("class RecipeList{final int rate;", "class RecipeList{int getId(){return 546;}final int rate;"),
    )
    return world + people() + extra + """
enum PrivateStoreType{NONE,MANUFACTURE}
record ManufactureItem(long cost){long getCost(){return cost;}}
class PhantomQuarrels{static boolean foes;static PhantomQuarrels getInstance(){return new PhantomQuarrels();}boolean bars(Player a,Player b){return foes;}}
class PhantomCompanionManager{static final List<String> lines=new ArrayList<>();static void whisper(Player from,Player to,String text){lines.add(from.name+": "+text);}}
/** Рецепт, который иногда сгорает. */
class RiskyRecipe extends RecipeList{RiskyRecipe(){super(60,StatType.MP);}int getId(){return 77;}}
"""


class PlayerMarketTest(unittest.TestCase):
    # ---------- Заявка «куплю» ----------

    def test_request_words(self):
        run_java(self, REQUEST_WORDS.replace("@button", re.search(r'" new (\$count[^"]*)"', source("RequestCommand"))[1]) + body(source("RequestModel")) + body(source("ErrandModel")) + query())

    def test_request_every_break(self):
        run_java(self, IMPORTS + REQUEST_STORE + ENGINE + request_world() + "class PhantomText{static String tr(String s){return s;}}\n" + money() + request_store())

    def test_requests(self):
        run_java(self, IMPORTS + REQUESTS + ENGINE + request_world() + REQUEST_PEOPLE + money() + request_store() + body(source("RequestModel")) + body(source("ErrandModel")) + query() + requests())

    # ---------- Живой мастер ----------

    def test_crafter_model(self):
        run_java(self, CRAFTER_MODEL + body(source("PlayerCrafterModel")))

    def test_crafter(self):
        run_java(self, IMPORTS + CRAFTER + ENGINE + crafter_world() + money() + store() + chain() + crafter()
                 + body(source("ErrandModel")) + body(source("ServiceModel")) + body(source("PartyRoles")))

    # ---------- Живой продаёт услуги ----------

    def test_offers(self):
        run_java(self, "import java.util.function.*;\n" + OFFERS + test_services.model())

    def test_selling(self):
        run_java(self, IMPORTS + "import java.io.File;\nimport java.nio.charset.StandardCharsets;\nimport java.nio.file.Files;\n"
                 + SELLING + ENGINE + test_services.world() + test_services.PEOPLE + money() + test_services.services() + test_services.model())

    # ---------- Обвязка ----------

    def test_wiring(self):
        manager = source("HunterManager")
        # Возврат не зависит от охотников в мире и от ключа.
        self.assertLess(manager.index("PhantomRequests.getInstance().control(now)"), manager.index("\n\t\tif (_wanted)\n"))
        visit = manager.index("PhantomPlayerCrafter.visit(player, hunter.template, now) || PhantomRequests.getInstance().visit(player, now)")
        self.assertLess(visit, manager.index("hunter.townStop = new PhantomTownStop("))
        self.assertIn("PhantomPlayerMarketTest.start(inWorld())", manager)
        chat = source("Chat")
        self.assertLess(chat.index("PhantomPlayerCrafter.onWhisper("), chat.index("PhantomServices.onWhisper("))
        for name in ("TownChat", "ChatFlow"):
            self.assertRegex(source(name), r"PhantomRequests\.onChat\(\w+, text\)")
            self.assertRegex(source(name), r"PhantomPlayerCrafter\.onChat\(\w+, text\)")
        # Деньги и вещи — только через кассу и книги; окна базы не касаются.
        for name in ("Requests", "PlayerCrafter"):
            self.assertNotRegex(source(name).split("// ---------- Самопроверка ----------")[0], r"addAdena|reduceAdena|addItem\(|destroyItem|DatabaseFactory", name)
        self.assertNotRegex(source("RequestCommand"), r"PhantomEscrow|PhantomRequestStore\.\w+\(")
        self.assertRegex(source("Requests"), r"synchronized \(PhantomEscrow\.DESK\)\s*\{\s*work\(")
        # Кто разорвал пати: все пути, где решил живой, говорят об этом услугам, а уход самой пешки — нет.
        companion = source("CompanionManager")
        for head in ("public synchronized String dismiss(Player owner, PhantomTemplate template, boolean quiet)", "private synchronized void cleanupOfflineCompanion(", "private synchronized void releaseSeparatedHunter("):
            start = companion.index(head)
            part = companion[start:companion.index("\n\t}\n", start)]
            self.assertLess(part.index("PhantomServices.dropped("), part.index("release(template, "), head)
        self.assertEqual(companion.count("PhantomServices.dropped("), 3)
        self.assertIn("static void dropped(Player worker)", source("Services"))
        # Тик в базу не ходит.
        src = source("Requests")
        for name in ("boolean visit(", "private static List<Item> goods(", "static Map<Integer, Long> missing("):
            start = src.index(name)
            self.assertNotRegex(src[start:src.index("\n\t}\n", start)], r"PhantomRequestStore\.\w+\(|PhantomEscrow\.(?!present|ready)", name)
        worlds = (ROOT / "launcher/l2hub/worlds.py").read_text(encoding="utf8")
        for table in ("l2hub_request ", "l2hub_request_part "):
            self.assertIn(table, worlds)

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        own = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf8"))["configs"]["game/config/Custom/PhantomHunters.ini"]
        for sid, key in (("hireplayers", "HunterHirePlayers"), ("buyrequests", "HunterBuyRequests"), ("playercrafter", "HunterPlayerCrafter")):
            switch, = [s for s in table["switches"] if s["id"] == sid]
            self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), (key, False, [H5]))
            self.assertTrue(any(sid in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'config.getBoolean("{key}", false)', config)
            self.assertEqual(own[key], "True")
        self.assertIn("\nHunterBuyRequestHours = 48\n", ini)
        self.assertIn('"HunterBuyRequestHours", 48)', config)
        self.assertIn({"fields": ["hireplayers"], "needs": ["services"]}, table["requires"])

    def test_lines_have_english(self):
        speech, text = source("Speech"), source("Text")
        shown = set()
        for name in ("Requests", "RequestCommand", "PlayerCrafter", "CraftChainCommand"):
            src = source(name)
            shown |= set(re.findall(r'(?<!\w)tr\("([^"]+)"', src))
            for pair in re.findall(r'tr\([^"\n;]*\? "([^"]+)" : "([^"]+)"', src):
                shown |= set(pair)
        self.assertGreater(len(shown), 60)
        for line in shown:
            pair = re.search(r'EN\.put\("' + re.escape(line) + r'", "((?:[^"\\]|\\.)*)"\)', text)
            self.assertIsNotNone(pair, line)
            self.assertEqual(pair[1].count("%s"), line.count("%s"), line)
        src = source("PlayerCrafter")
        lines = {line for row in src.split("// ---------- Самопроверка")[0].splitlines() if re.search(r"\bsay\(|PhantomSpeech\.format", row) for line in re.findall(r'"([^"]*[а-яё][^"]*)"', row)}
        self.assertGreater(len(lines), 8)
        for line in lines:
            pair = re.search(r'EN\.put\("' + re.escape(line) + r'", "((?:[^"\\]|\\.)*)"\)', speech)
            self.assertIsNotNone(pair, line)
            self.assertEqual(re.findall(r"%s|%%", pair[1]), re.findall(r"%s|%%", line), line)

    def test_other_chronicles_stay_silent(self):
        for cid in MODS:
            self.assertEqual("static final boolean ESCROW = true;" in source("Compat", cid), cid == H5, cid)
        for name in ("Requests", "PlayerCrafter"):
            self.assertRegex(source(name), r"static boolean enabled\(\)\s*\{\s*return PhantomHuntersConfig\.\w+ && PhantomEscrow\.supported\(\);")
        self.assertIn("static List<String> sellTest(", source("Services"))


REQUEST_WORDS = r"""
class Check {
    static void said(String text,String want){final var q=PhantomRequestModel.said(text);final String got=q==null?"-":q.name()+" x"+q.count()+" p"+q.limit();assert got.equals(want):text+" -> "+got;}
    public static void main(String[] a){
        said("заявка: куплю 500 угля по 300","угля x500 p300");said("Оставлю заявку на 20 Steel по 1к","steel x20 p1000");said("заявка 100 угля","угля x100 p0");said("+Заявка - куплю EWD по 2кк","ewd x0 p2000000");
        said("request: wtb 50 coal at 300","coal x50 p300");said("place a buy request for 5 ewd at 1m","ewd x5 p1000000");
        for(String no:List.of("куплю 500 угля по 300","заявка в клан","продам уголь","заявка: продам уголь по 5","привет","подал заявку","какая заявка?"))assert PhantomRequestModel.said(no)==null:no;
        assert PhantomRequestModel.wanted("500 угля по 300").count()==500&&PhantomRequestModel.wanted("куплю уголь").name().equals("уголь")&&PhantomRequestModel.wanted("")==null&&PhantomRequestModel.wanted("продам уголь")==null;
        final var all=List.of(new PhantomRequestModel.Named(1870,"Coal"),new PhantomRequestModel.Named(1871,"Charcoal"),new PhantomRequestModel.Named(5,"Recipe: Blue Coal Ring"),new PhantomRequestModel.Named(1880,"Steel"),new PhantomRequestModel.Named(9,"Steel"));
        assert PhantomRequestModel.find("coal",all).equals(List.of(all.get(0)))&&PhantomRequestModel.find("Угля",all).equals(List.of(all.get(0))):"имя и прозвище — одна вещь";
        assert PhantomRequestModel.find("steel",all).size()==2:"тёзок показываем обоих";
        assert PhantomRequestModel.find("blue ring",all).equals(List.of(all.get(2)))&&PhantomRequestModel.find("меч",all).isEmpty()&&PhantomRequestModel.find("st",all).isEmpty()&&PhantomRequestModel.find("oal",all).get(0).id()==1870;
        assert PhantomRequestModel.total(10,20,1000)==200&&PhantomRequestModel.total(10,101,1000)==-1&&PhantomRequestModel.total(0,5,1000)==-1&&PhantomRequestModel.total(5,0,1000)==-1&&PhantomRequestModel.total(Long.MAX_VALUE,Long.MAX_VALUE,1000)==-1&&PhantomRequestModel.total(PhantomRequestModel.MAX_COUNT+1,1,Long.MAX_VALUE)==-1;
        // Поля окна: клиент подставляет их в строку кнопки. Пустое соседних не сдвигает, «1к» — тысяча, непонятное — ошибка, а не одна штука.
        final String[][] typed={{"","300","Animal Bone","animal bone x0 p300"},{"5","","Animal Bone","animal bone x5 p0"},{"1 000","1,500","Coal","coal x1000 p1500"},{"1к","1.5кк","Coal","coal x1000 p1500000"},{"много","5","Coal","coal x-1 p5"},{"5","дорого","Coal","coal x-1 p0"},{"","","Coal","coal x0 p0"}};
        for(String[] t:typed){final var q=PhantomRequestModel.fields("@button".replace("$count",t[0]).replace("$price",t[1]).replace("$name",t[2]));final String got=q.name().toLowerCase()+" x"+q.count()+" p"+q.limit();assert got.equals(t[3]):String.join("|",t)+" -> "+got;}
        assert PhantomRequestModel.fields(" year gift")==null&&PhantomRequestModel.amount("-5")==-1;
        assert PhantomRequestModel.lowest(100)==50&&PhantomRequestModel.lowest(1)==1&&PhantomRequestModel.fits(100,n->n<=30)==25&&PhantomRequestModel.fits(100,n->true)==100&&PhantomRequestModel.fits(1,n->false)==0;
    }
}
"""

REQUEST_STORE = r"""
class Check {
    static final int COAL=1870, SWORD=6000;
    static Player ann, bob, cat;
    static long now;
    static final long START=3000+2000+500;
    static void world(){
        Db.wipe();World.clear();PhantomTownStop.blocked.clear();PhantomTownSchema.ok=true;now=1000;
        ann=new Player(1,"Ann",3000);bob=new Player(2,"Bob",2000);bob.pawn=true;cat=new Player(3,"Cat",500);cat.pawn=true;
        bob.put(COAL,30);cat.put(COAL,20);
        try{PhantomEscrow.create(PhantomRequestStore.TABLES);}catch(SQLException e){throw new AssertionError(e);}
    }
    static void reboot(){PhantomTownStop.blocked.clear();World.clear();ann=ann.reload();bob=bob.reload();cat=cat.reload();}
    static Player keep(Player p){if(PhantomTownStop.blocked.contains(p))return p.reload();p.updateDatabase();return p;}
    static void settleDown(){ann=keep(ann);bob=keep(bob);cat=keep(cat);}
    static long items(int item){return Db.rows("items").stream().filter(r->((Number)r.get("item_id")).longValue()==item).mapToLong(r->((Number)r.get("count")).longValue()).sum();}
    /** Каждая адена и каждый уголь ровно в одном месте. */
    static void same(String where){
        final long money=items(57)+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");
        assert money==START:where+": adena "+money;
        assert items(COAL)+Db.sum("l2hub_request_part","rest")==50:where+": coal "+items(COAL)+" "+Db.sum("l2hub_request_part","rest");
    }
    static PhantomRequestStore.Request request()throws SQLException{final var open=PhantomRequestStore.open();return open.isEmpty()?null:open.get(0);}
    static long deal()throws SQLException{final var open=PhantomEscrow.open("request");return open.isEmpty()?0:open.get(0).id();}
    static void place()throws SQLException{
        final long id=PhantomRequestStore.create(ann,COAL,10,20,9000,now);
        PhantomEscrow.hold(ann,200,"request",(int)id,"Coal",90000,now);
        PhantomRequestStore.mend(now);
    }
    static void giveAll()throws SQLException{for(var due:PhantomRequestStore.waiting())PhantomRequestStore.give(World.getPlayer(due.owner()),due,due.rest(),now);}
    static boolean bring(Player p,long n)throws SQLException{return PhantomRequestStore.bring(p,request(),p.bag.getItemByItemId(COAL),n,now);}

    interface Steps{void run()throws SQLException;}
    /** Принёс один, хозяин забрал часть, принёс другой — собрано. */
    static void whole()throws SQLException{
        place();bring(bob,4);PhantomRequestStore.pay(deal(),request().id(),now);PhantomEscrow.payOut(now);
        for(var due:PhantomRequestStore.waiting())PhantomRequestStore.give(ann,due,3,now);
        bring(cat,6);PhantomRequestStore.close(deal(),request().id(),now);giveAll();PhantomEscrow.payOut(now);
    }
    /** Принесли часть, хозяин снял заявку. */
    static void cancelled()throws SQLException{place();bring(bob,4);PhantomRequestStore.close(deal(),request().id(),now);giveAll();PhantomEscrow.payOut(now);}
    static void empty()throws SQLException{place();PhantomRequestStore.close(deal(),request().id(),now);PhantomEscrow.payOut(now);}
    /** Кассу закрыли без нас: деньги у хозяина, уголь — обратно пешке. */
    static void orphan()throws SQLException{
        place();bring(bob,4);final long id=request().id();PhantomEscrow.settle(deal(),null,true,now);PhantomRequestStore.close(0,id,now);giveAll();PhantomEscrow.payOut(now);
    }
    /** Следующий проход: читает базу и доделывает. */
    static void recover()throws SQLException{
        final var deals=PhantomRequestStore.mend(now);
        for(var request:PhantomRequestStore.open()){final var deal=deals.get((int)request.id());PhantomRequestStore.close(deal==null?0:deal.id(),request.id(),now);}
        PhantomRequestStore.mend(now);giveAll();PhantomEscrow.payOut(now);
    }
    static int breaks(String name,Steps steps)throws SQLException{
        int runs=0;
        for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();Db.arm(fault,at);boolean killed=false;
                try{steps.run();}catch(Killed e){killed=true;}catch(SQLException | RuntimeException e){/* доделает следующий проход */}
                final boolean fired=Db.fired;Db.arm(Db.Fault.NONE,0);final String where=name+" "+fault+" at "+at;
                if(killed)reboot();else settleDown();
                same(where+", after the break");recover();settleDown();same(where+", recovered");recover();settleDown();same(where+", again");
                assert PhantomRequestStore.open().isEmpty()&&PhantomEscrow.open("request").isEmpty()&&PhantomRequestStore.waiting().isEmpty()&&Db.sum("l2hub_escrow_due","rest")==0&&PhantomEscrow.audit(20000)==0:where;
                // Исход один: сколько угля у хозяина, столько и заплачено, каждому продавцу — за своё.
                final long got=ann.has(COAL);
                assert ann.purse()==3000-20*got&&bob.purse()==2000+20*(30-bob.has(COAL))&&cat.purse()==500+20*(20-cat.has(COAL)):where+" "+got+" "+ann.purse()+" "+bob.purse()+" "+cat.purse();
                for(Player p:List.of(ann,bob,cat))for(int item:new int[]{57,COAL})assert p.has(item)==Db.bag(p.id,item):where+" "+p.name+" "+item;
                if(!fired)break;
                runs++;
            }
        }
        return runs;
    }
    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        world();whole();same("whole");assert ann.has(COAL)==10&&ann.purse()==2800&&bob.purse()==2080&&cat.purse()==620;
        world();cancelled();same("cancelled");assert ann.has(COAL)==4&&ann.purse()==2920&&bob.purse()==2080;
        world();orphan();same("orphan");assert ann.has(COAL)==0&&ann.purse()==3000&&bob.has(COAL)==30&&bob.purse()==2000;
        final int a=breaks("whole",Check::whole),b=breaks("cancelled",Check::cancelled),c=breaks("empty",Check::empty),d=breaks("orphan",Check::orphan);
        assert a>500&&b>300&&c>100&&d>300:a+" "+b+" "+c+" "+d;

        // Лишнее, чужая вещь, своя же заявка, закрытая и просроченная — отказ, сумка цела.
        world();place();assert !bring(bob,11)&&!bring(bob,0)&&bring(bob,7)&&!bring(cat,4)&&bring(cat,3);same("too much");
        world();place();ann.put(COAL,5);Db.rows("items").removeIf(r->((Number)r.get("owner_id")).intValue()==1&&((Number)r.get("item_id")).intValue()==COAL);assert !PhantomRequestStore.bring(ann,request(),ann.bag.getItemByItemId(COAL),1,now);
        world();place();final var wrong=bob.put(200,5);assert !PhantomRequestStore.bring(bob,request(),wrong,1,now);
        world();place();final var old=request();assert !PhantomRequestStore.bring(bob,old,bob.bag.getItemByItemId(COAL),1,9000);PhantomRequestStore.close(deal(),old.id(),now);assert !PhantomRequestStore.bring(bob,old,bob.bag.getItemByItemId(COAL),1,now)&&bob.has(COAL)==30;
        try{PhantomRequestStore.close(0,old.id(),now);throw new AssertionError();}catch(SQLException expected){}
        // Неоплаченное не отдают; одно и то же дважды — тоже.
        world();place();bring(bob,4);assert PhantomRequestStore.waiting().isEmpty();PhantomRequestStore.pay(deal(),request().id(),now);PhantomRequestStore.pay(deal(),request().id(),now);PhantomEscrow.payOut(now);assert bob.purse()==2080;
        final var due=PhantomRequestStore.waiting().get(0);assert PhantomRequestStore.give(ann,due,4,now)&&!PhantomRequestStore.give(ann,due,4,now)&&!PhantomRequestStore.give(ann,due,1,now)&&!PhantomRequestStore.give(bob,due,1,now);same("twice");
        // Предел адены: лишнее ждёт, а не пропадает.
        world();place();bob.set(Inventory.MAX_ADENA-30);bring(bob,4);PhantomRequestStore.close(deal(),request().id(),now);PhantomEscrow.payOut(now);assert bob.purse()==Inventory.MAX_ADENA&&Db.sum("l2hub_escrow_due","rest")==50;
        bob.set(1000);PhantomEscrow.payOut(now);assert bob.purse()==1050&&Db.sum("l2hub_escrow_due","rest")==0;
        // Номер хозяина достался другому: чужого не получит, через сутки закрыто. Продавца удалили до оплаты: его доля — хозяину.
        world();cancelledBut(1);assert ann.has(COAL)==0&&Db.sum("l2hub_request_part","rest")==4;PhantomRequestStore.tidy(now+1);assert Db.sum("l2hub_request_part","rest")==4;PhantomRequestStore.tidy(now+90000000L);assert Db.sum("l2hub_request_part","rest")==0&&Db.sum("l2hub_request_part","gone")==4;
        world();cancelledBut(2);assert ann.has(COAL)==4&&ann.purse()==3000&&bob.purse()==2000&&PhantomEscrow.audit(now)==0;
        // Старое убирается, но не раньше, чем всё забрали.
        world();place();bring(bob,4);PhantomRequestStore.close(deal(),request().id(),now);PhantomRequestStore.tidy(now+70L*86400000);assert Db.count("l2hub_request")==1;giveAll();PhantomRequestStore.tidy(now+70L*86400000);assert Db.count("l2hub_request")==0&&Db.count("l2hub_request_part")==0;
    }
    static void cancelledBut(int gone)throws SQLException{place();bring(bob,4);Db.set("characters","charId",gone,"createDate","2026-02-02");PhantomRequestStore.close(deal(),request().id(),now);giveAll();PhantomEscrow.payOut(now);}
}
"""

REQUEST_PEOPLE = re.sub(r"(?m)^class PhantomHunterOutfit\{.*\n", "", re.sub(r"(?m)^class PhantomHuntersConfig\{.*\n", "", PEOPLE)) + r"""
class PhantomHuntersConfig{static boolean HUNTER_BUY_REQUESTS=true;static int HUNTER_BUY_REQUEST_HOURS=48;}
class PhantomHunterOutfit{static final Set<Integer> dear=new HashSet<>();static boolean junk(Player p,Item i){return !dear.contains(p.id);}}
class PhantomScarcity{static String name(int id){return "item"+id;}}
class PhantomQuarrels{static boolean foes;static PhantomQuarrels getInstance(){return new PhantomQuarrels();}boolean bars(Player a,Player b){return foes;}}
class PhantomRepute{static final List<String> said=new ArrayList<>();static void dealt(Player k,Player v,int item,long n,long price,boolean buys){said.add(k.name+"<"+v.name+" "+n+"x"+price);}}
class PhantomRequestCommand{static int shown;static void register(){}static void show(Player p,PhantomMarketQuery q){shown++;}}
"""

REQUESTS = r"""
class Check {
    static final int COAL=1870, SWORD=6000;static final long HOUR=3600000;
    static Player liv, bob, cat;static PhantomRequests book;static long now;
    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomTownSchema.ok=true;PhantomHuntersConfig.HUNTER_BUY_REQUESTS=true;PhantomHunterOutfit.dear.clear();PhantomQuarrels.foes=false;PhantomRepute.said.clear();
        ItemTemplate.prices.put(COAL,40L);ItemTemplate.prices.put(SWORD,2000L);
        liv=new Player(1,"Liv",50000);bob=new Player(2,"Bob",100);cat=new Player(3,"Cat",100);bob.pawn=cat.pawn=true;
        for(Player p:List.of(liv,bob,cat))p.zones.add(ZoneId.PEACE);
        book=new PhantomRequests();now=System.currentTimeMillis();tick();
    }
    static void tick(){book.control(now);if(!ThreadPool.tasks.isEmpty())work();}
    static void work(){ThreadPool.tasks.clear();book.work(now);try{final var f=PhantomRequests.class.getDeclaredField("_working");f.setAccessible(true);((AtomicBoolean)f.get(book)).set(false);}catch(Exception e){throw new AssertionError(e);}}
    static void later(long ms){now+=ms;tick();}
    static boolean visit(Player p){final boolean held=book.visit(p,now);work();assert !book.visit(p,now):"still held";return held;}
    static String ask(Player p,String what,long id,long n,long price){final String no=book.ask(p,what,id,n,price);work();return no;}
    static String last(){return liv.said.isEmpty()?"":liv.said.getLast();}
    static long money(){return Db.rows("items").stream().filter(r->((Number)r.get("item_id")).intValue()==57).mapToLong(r->((Number)r.get("count")).longValue()).sum()+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static void reboot(){World.clear();PhantomTownStop.blocked.clear();liv=liv.reload();bob=bob.reload();cat=cat.reload();for(Player p:List.of(liv,bob,cat))p.zones.add(ZoneId.PEACE);book=new PhantomRequests();tick();}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Главное: заявка, выход из игры, пешка принесла, перезапуск, вход, забрал, снял — остаток вернулся.
        world();final long start=money();
        assert ask(liv,"place",COAL,100,30)==null&&liv.purse()==47000&&book.own(liv).size()==1&&last().contains("Можешь выходить"):last();
        World.players.remove(1);bob.put(COAL,40);assert visit(bob)&&bob.has(COAL)==0&&bob.purse()==100+1200;
        reboot();World.players.remove(1);tick();cat.put(COAL,10);assert visit(cat)&&cat.purse()==400;
        liv=liv.reload();liv.said.clear();liv.zones.add(ZoneId.PEACE);later(60000);assert last().contains("Тебя ждёт товар"):last();final int told=liv.said.size();later(60000);assert liv.said.size()==told:"напоминание одно за вход";
        assert liv.has(COAL)==0&&book.waits(liv).equals(Map.of(COAL,50L));
        assert ask(liv,"take",0,0,0)==null&&liv.has(COAL)==50&&book.waits(liv).isEmpty()&&last().contains("50 шт"):last();
        assert ask(liv,"cancel",book.own(liv).get(0).id(),0,0)==null&&book.own(liv).isEmpty()&&liv.purse()==50000-1500&&money()==start&&PhantomEscrow.audit(now)==0:liv.purse();

        // Полная сумка и вес: берёт сколько влезет, остальное ждёт.
        world();ask(liv,"place",COAL,100,30);bob.put(COAL,100);visit(bob);assert book.own(liv).isEmpty()&&liv.purse()==47000;
        liv.bag.slots=0;ask(liv,"take",0,0,0);assert liv.has(COAL)==0&&last().contains("не влезло")&&book.waits(liv).get(COAL)==100;
        liv.bag.slots=80;liv.bag.load=30;ask(liv,"take",0,0,0);assert liv.has(COAL)==25&&book.waits(liv).get(COAL)==75:liv.has(COAL);
        liv.bag.load=1000;ask(liv,"take",0,0,0);assert liv.has(COAL)==100&&book.waits(liv).isEmpty();ask(liv,"take",0,0,0);assert liv.has(COAL)==100&&last().contains("ничего не ждёт");
        liv.zones.clear();assert ask(liv,"take",0,0,0).contains("в городе");

        // Нестопочное — по одной; точёное, надетое и нужное себе пешка не отдаёт.
        world();ask(liv,"place",SWORD,2,1500);bob.put(SWORD,1);bob.put(SWORD,1);bob.put(SWORD,1);bob.bag.goods.get(0).equipped=true;assert visit(bob)&&bob.has(SWORD)==1&&bob.purse()==3100;ask(liv,"take",0,0,0);assert liv.has(SWORD)==2;
        world();ask(liv,"place",COAL,5,30);bob.put(COAL,5);PhantomHunterOutfit.dear.add(2);assert !visit(bob)&&bob.has(COAL)==5;
        world();PhantomQuarrels.foes=true;ask(liv,"place",COAL,5,30);bob.put(COAL,5);assert !visit(bob):"обиженная не носит";
        world();ask(liv,"place",COAL,5,30);bob.put(COAL,5);bob.zones.clear();assert !visit(bob):"не в городе";
        world();ask(liv,"place",COAL,5,30);bob.put(COAL,3);visit(bob);cat.put(COAL,9);later(60000);visit(cat);assert cat.has(COAL)==7&&book.own(liv).isEmpty()&&PhantomRepute.said.equals(List.of("Liv<Bob 3x30","Liv<Cat 2x30")):PhantomRepute.said;
        // Кто платит больше, тому раньше.
        world();final Player sam=new Player(4,"Sam",9000);sam.zones.add(ZoneId.PEACE);ask(liv,"place",COAL,5,30);ask(sam,"place",COAL,5,35);bob.put(COAL,6);visit(bob);assert book.own(sam).isEmpty()&&book.own(liv).get(0).got()==1;
        // Чужую не снять, пешка окном не пользуется.
        ask(sam,"cancel",book.own(liv).get(0).id(),0,0);assert book.own(liv).size()==1;assert ask(bob,"place",COAL,1,30)!=null;

        // Отказы: дёшево, не по карману, не та вещь, слишком много, шестая.
        world();assert ask(liv,"place",COAL,5,19).contains("Дешевле 20")&&ask(liv,"place",COAL,2000,30).contains("нет")&&ask(liv,"place",77,1,30).contains("нельзя")&&ask(liv,"place",57,1,30).contains("нельзя")&&ask(liv,"place",COAL,0,30).contains("Проверь")&&ask(liv,"place",COAL,900000,900000).contains("Проверь")&&liv.purse()==50000;
        for(int i=0;i<5;i++)assert ask(liv,"place",COAL,1,30)==null;assert ask(liv,"place",COAL,1,30).contains("Больше 5")&&liv.purse()==50000-150;

        // Срок и выключенный ключ: остаток вернулся, принесённое не пропало.
        world();ask(liv,"place",COAL,10,30);bob.put(COAL,4);visit(bob);later(48*HOUR-60000);assert book.own(liv).size()==1;later(60000);assert book.own(liv).isEmpty()&&liv.purse()==50000-120&&last().contains("4 из 10")||liv.said.stream().anyMatch(s->s.contains("4 из 10")):liv.said;ask(liv,"take",0,0,0);assert liv.has(COAL)==4;
        world();ask(liv,"place",COAL,10,30);bob.put(COAL,4);visit(bob);PhantomHuntersConfig.HUNTER_BUY_REQUESTS=false;liv.zones.clear();later(60000);assert liv.purse()==50000-120&&liv.has(COAL)==0&&PhantomRequests.missing().isEmpty();liv.zones.add(ZoneId.PEACE);later(60000);assert liv.has(COAL)==4:"ключ выключен — отдают сами";
        final int steps=Db.step;later(HOUR);later(HOUR);assert Db.step==steps:"хранить нечего — базу не трогаем";
        world();Db.wipe();PhantomEscrow.create();PhantomHuntersConfig.HUNTER_BUY_REQUESTS=false;book=new PhantomRequests();tick();assert !Db.data.containsKey("l2hub_request");
        // Касса закрыла сделку без нас: деньги у хозяина, уголь вернулся пешке.
        world();ask(liv,"place",COAL,10,30);bob.put(COAL,4);final var request=PhantomRequestStore.open().get(0);PhantomRequestStore.bring(bob,request,bob.bag.getItemByItemId(COAL),4,now);PhantomEscrow.settle(PhantomEscrow.open("request").get(0).id(),null,true,now);later(60000);assert liv.purse()==50000&&bob.has(COAL)==4&&bob.purse()==100:bob.has(COAL);
        // База молчит: деньги на месте, человеку сказали, пешка не застряла.
        world();Db.down=true;assert ask(liv,"place",COAL,10,30)==null&&liv.purse()==50000&&last().contains("база");Db.down=false;later(60000);assert ask(liv,"place",COAL,10,30)==null;bob.put(COAL,4);Db.down=true;assert visit(bob)&&bob.has(COAL)==4;Db.down=false;
        // Чего ждут — для добытчиков; слова в чате открывают окно.
        assert PhantomRequests.missing().equals(Map.of(COAL,10L))&&PhantomRequests.onChat(liv,"заявка: куплю 5 угля по 30")&&PhantomRequestCommand.shown==1&&!PhantomRequests.onChat(liv,"куплю 5 угля")&&!PhantomRequests.onChat(bob,"заявка: куплю 5 угля по 30");
        assert book.find("item1870").size()==1&&book.find("item77").isEmpty();
        // Выручка от рук живых: пять заявок подряд, случайные продавцы, перезапуски — адена и уголь сходятся.
        final Random random=new Random(5);
        for(int round=0;round<40;round++){
            world();final long all=money();long coal=0;
            for(int i=0;i<30;i++){
                switch(random.nextInt(6)){
                    case 0->ask(liv,"place",COAL,1+random.nextInt(50),20+random.nextInt(30));
                    case 1,2->{final Player p=random.nextBoolean()?bob:cat;final long n=1+random.nextInt(20);final Item stack=p.bag.getItemByItemId(COAL);if(stack==null)p.put(COAL,n);else{stack.n+=n;p.updateDatabase();}coal+=n;later(11*60000);visit(p);}
                    case 3->ask(liv,"take",0,0,0);
                    case 4->{final var own=book.own(liv);if(!own.isEmpty())ask(liv,"cancel",own.get(random.nextInt(own.size())).id(),0,0);}
                    default->reboot();
                }
                assert money()==all:round+"/"+i+" "+money()+" of "+all;
                assert liv.has(COAL)+bob.has(COAL)+cat.has(COAL)+Db.sum("l2hub_request_part","rest")==coal:round+"/"+i;
            }
            assert PhantomEscrow.audit(now)==0;
        }
    }
}
"""

CRAFTER_MODEL = r"""
class Check {
    public static void main(String[] a){
        final var own=new PhantomPlayerCrafterModel.Part(1,10,30,0,20);final var half=new PhantomPlayerCrafterModel.Part(2,5,2,100,90);final var none=new PhantomPlayerCrafterModel.Part(3,1,0,0,50);
        assert PhantomPlayerCrafterModel.buy(List.of(own,half))==300&&PhantomPlayerCrafterModel.buy(List.of(own,none))==-1&&PhantomPlayerCrafterModel.value(List.of(own,half))==100+300+90;
        // Не больше 2,2 обычной платы и не дороже магазина; при шансе 60 % вещь обходится дороже.
        assert PhantomPlayerCrafterModel.highest(500,100,100,10000,10)==220&&PhantomPlayerCrafterModel.highest(500,100,100,600,10)==160&&PhantomPlayerCrafterModel.highest(500,100,100,400,10)==0&&PhantomPlayerCrafterModel.highest(500,100,60,1000,0)==100&&PhantomPlayerCrafterModel.highest(500,100,60,0,0)==220;
        for(String yes:List.of("готово","Готово!","держи","сделал","done","все готово","скрафтил, забирай"))assert PhantomPlayerCrafterModel.makes(yes):yes;
        for(String no:List.of("не готово","скоро будет","привет","когда готово?","готово?",""))assert !PhantomPlayerCrafterModel.makes(no):no;
        for(String yes:List.of("крафчу, ресы ваши","Скрафчу недорого","принимаю заказы на крафт","беру заказы","wts craft","crafting, your mats"))assert PhantomPlayerCrafterModel.offers(yes):yes;
        for(String no:List.of("кто крафтит?","ищу крафтера","куплю крафт","крафт щит 5к","не крафчу"))assert !PhantomPlayerCrafterModel.offers(no):no;
    }
}
"""

CRAFTER = r"""
class Check {
    static final int STEEL=100, GEM=200, THING=5290;static final long HOUR=3600000;
    static Player liv, ann, bob;static PhantomCraftChain chain;static List<Player> pawns;static long now;static final RecipeList GOOD=new RecipeList(100,StatType.MP);
    static void world(){
        Db.wipe();forget();PhantomTownSchema.ok=true;PhantomHuntersConfig.HUNTER_PLAYER_CRAFTER=true;PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=false;PhantomRepute.said.clear();PhantomCompanionManager.lines.clear();PhantomNews.news.clear();PhantomQuarrels.foes=false;Rnd.roll=0;PhantomHunterOutfit.dear.clear();
        ItemTemplate.prices.put(STEEL,20L);ItemTemplate.prices.put(GEM,100L);ItemTemplate.prices.put(THING,1000L);ItemTemplate.armor.add(THING);PhantomHunterOutfit.set=THING;PhantomHunterOutfit.town.clear();PhantomHunterOutfit.town.put(GEM,100L);HunterShopPrices.shop=1000;
        RecipeData.real.put(546,GOOD);RecipeData.real.put(77,new RiskyRecipe());
        liv=new Player(1,"Liv",500);ann=new Player(2,"Ann",5000);bob=new Player(3,"Bob",5000);ann.pawn=bob.pawn=true;ann.grade=bob.grade=5;
        dress();ann.put(STEEL,12);ann.put(GEM,2);chain=new PhantomCraftChain();now=System.currentTimeMillis();tick();
    }
    static void forget(){World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomPlayerCrafter.TALKS.clear();PhantomPlayerCrafter.BUSY.clear();PhantomPlayerCrafter.REST.clear();PhantomPlayerCrafter.OPEN.clear();PhantomPlayerCrafter._makers=List.of();}
    static void dress(){for(Player p:List.of(liv,ann,bob))p.zones.add(ZoneId.PEACE);liv.craft=7;liv.mp=500;liv.book.clear();liv.book.add(GOOD);pawns=List.of(ann,bob);PhantomPlayerCrafter.OPEN.add(1);}
    static void tick(){chain.control(pawns,now);work();}
    static void work(){ThreadPool.tasks.clear();chain.work(now);try{final var f=PhantomCraftChain.class.getDeclaredField("_working");f.setAccessible(true);((AtomicBoolean)f.get(chain)).set(false);}catch(Exception e){throw new AssertionError(e);}}
    static void later(long ms){now+=ms;tick();}
    static boolean visit(Player p){chain.visit(p,new PhantomTemplate(p.name),now);return PhantomPlayerCrafter.visit(p,new PhantomTemplate(p.name),now);}
    static boolean say(Player pawn,String text){final boolean b=PhantomPlayerCrafter.onWhisper(liv,pawn,text);work();return b;}
    static String last(){return PhantomCompanionManager.lines.isEmpty()?"":PhantomCompanionManager.lines.getLast();}
    static String ask(String what,long id){final String no=chain.ask(liv,what,id,0);work();return no;}
    static void reboot(){forget();liv=liv.reload();ann=ann.reload();bob=bob.reload();dress();chain=new PhantomCraftChain();tick();}
    static Player keep(Player p){if(PhantomTownStop.blocked.contains(p))return p.reload();p.updateDatabase();return p;}
    static long bag(int item){return Db.rows("items").stream().filter(r->((Number)r.get("item_id")).intValue()==item).mapToLong(r->((Number)r.get("count")).longValue()).sum();}
    static long money(){return bag(57)+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static long bought(){return Db.rows("l2hub_craft_part").stream().filter(r->((Number)r.get("item")).intValue()==GEM&&((Number)r.get("amount")).longValue()==3).count()*300;}
    static void deal(){assert visit(ann)&&last().contains("Скрафтишь item5290"):last();assert say(ann,"да");}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Подошла, спросила, договорились: сырьё и плата в резерве, недостающее куплено; сделал — плата и имя, вещь у пешки, она её надела.
        world();final long start=money();liv.x=3000;assert visit(ann)&&last().isEmpty();for(int i=0;i<3;i++){now+=1000;visit(ann);}assert ann.x>=2800&&last().contains("за работу 100 аден"):ann.x+last();
        assert say(ann,"да")&&chain.taken(liv).size()==1&&ann.has(STEEL)==2&&ann.has(GEM)==0&&ann.purse()==5000-300-100&&last().contains("в кассе"):last()+ann.purse();
        final var order=chain.taken(liv).get(0);assert order.carried()&&order.full()&&order.fee()==100&&!visit(ann):"разговор окончен";
        later(60000);assert chain.taken(liv).size()==1:"сам собой заказ не делается";
        assert say(ann,"готово")&&liv.purse()==600&&liv.mp==308&&chain.taken(liv).isEmpty()&&ann.has(THING)==1&&PhantomRepute.said.equals(List.of("Liv>Ann DONE"))&&last().contains("спасибо"):liv.said+last();
        chain.visit(ann,new PhantomTemplate("Ann"),now);assert ann.worn!=null&&ann.worn.id==THING;assert money()==start-300&&PhantomEscrow.audit(now)==0;
        assert !say(ann,"готово"):"второй раз — не о заказе";

        // Торг: своя цена до предела, дороже — предел, «нет» — ушла; молчание — ушла.
        world();visit(ann);assert say(ann,"150")&&chain.taken(liv).get(0).fee()==150;
        world();visit(ann);assert say(ann,"нет, давай 5000")&&last().contains("Дороже 220 не дам")&&chain.taken(liv).isEmpty()&&say(ann,"ок")&&chain.taken(liv).get(0).fee()==220:last();
        // Отказ с числом — отказ; время и посторонние числа — не цена.
        for(String no:List.of("нет, 100 мало","не, 50 давай сам","100 мало")){world();visit(ann);assert say(ann,no)&&last().contains("поищу")&&chain.taken(liv).isEmpty()&&ann.purse()==5000:no;}
        for(String yes:List.of("да, через 5 минут","ок, 2 мин","да, лвл 40","идёт, я на 7 лвле")){world();visit(ann);assert say(ann,yes)&&chain.taken(liv).get(0).fee()==100:yes+" "+chain.taken(liv);}
        world();visit(ann);assert !say(ann,"через 50 минут")&&!say(ann,"ща, 90 мин")&&!say(ann,"1.5 часа подожди")&&chain.taken(liv).isEmpty()&&ann.purse()==5000;assert say(ann,"да, давай 150")&&chain.taken(liv).get(0).fee()==150;
        world();visit(ann);assert say(ann,"нет")&&last().contains("поищу")&&!visit(ann)&&ann.purse()==5000;
        world();visit(ann);assert !say(ann,"а ты кто?");now+=130000;assert !visit(ann)&&last().contains("поищу")&&PhantomPlayerCrafter.BUSY.isEmpty();
        // Мастерская со своей ценой: называет её; дороже предела — не подходит.
        world();liv.store=PrivateStoreType.MANUFACTURE;liv.listed.put(546,new ManufactureItem(180));visit(ann);assert last().contains("180 аден"):last();world();liv.store=PrivateStoreType.MANUFACTURE;liv.listed.put(546,new ManufactureItem(9000));assert !visit(ann);
        // Не подходит: не принимает, не гном, рецепта нет, не в городе, ссора, вещь не нужна, сырьё негде взять, дороже магазина, денег нет, выключено.
        world();PhantomPlayerCrafter.toggle(liv);assert !PhantomPlayerCrafter.open(liv);tick();assert !visit(ann);
        world();liv.craft=0;tick();assert !visit(ann);world();liv.craft=6;assert !visit(ann);world();liv.book.clear();assert !visit(ann);world();liv.zones.clear();assert !visit(ann);world();PhantomQuarrels.foes=true;assert !visit(ann);
        world();ann.worn=new Item(1,THING,1);assert !visit(ann);world();PhantomHunterOutfit.town.clear();assert !visit(ann);world();HunterShopPrices.shop=400;assert !visit(ann);world();ann.set(350);assert !visit(ann);world();PhantomHuntersConfig.HUNTER_PLAYER_CRAFTER=false;tick();assert !visit(ann)&&!PhantomPlayerCrafter.onChat(liv,"крафчу");
        world();liv.x=9000;assert !visit(ann):"далеко";
        // Один разговор на мастера; вторая пешка подождёт.
        world();bob.put(STEEL,10);bob.put(GEM,5);assert visit(ann)&&!visit(bob);
        // Крик открывает приём.
        world();PhantomPlayerCrafter.OPEN.clear();assert PhantomPlayerCrafter.onChat(liv,"крафчу, ресы ваши")&&PhantomPlayerCrafter.open(liv)&&!PhantomPlayerCrafter.onChat(ann,"крафчу");

        // Сгорело: сырья нет, работа оплачена, имени не вредит.
        world();liv.book.clear();liv.book.add(RecipeData.real.get(77));HunterShopPrices.shop=3000;Rnd.roll=99;visit(ann);assert last().contains("Шанс 60%"):last();say(ann,"да");final long id=chain.taken(liv).get(0).id();
        assert ask("make",id)==null&&liv.purse()==600&&ann.has(THING)==0&&ann.has(STEEL)==2&&chain.taken(liv).isEmpty()&&last().contains("сгорело")&&PhantomRepute.said.equals(List.of("Liv>Ann DONE")):last();
        // Нельзя: в бою, мало MP, не в городе — заказ цел. Чужой заказ — не его.
        world();deal();final long hard=chain.taken(liv).get(0).id();liv.fight=true;ask("make",hard);assert liv.said.getLast().contains("не в бою");liv.fight=false;liv.mp=10;ask("make",hard);assert liv.said.getLast().contains("192 MP");liv.mp=500;liv.zones.clear();assert ask("make",hard)!=null;liv.zones.add(ZoneId.PEACE);
        final Player sam=new Player(7,"Sam",0);sam.zones.add(ZoneId.PEACE);sam.craft=7;sam.mp=500;sam.book.add(GOOD);chain.ask(sam,"make",hard,0);work();chain.ask(sam,"refuse",hard,0);work();assert chain.taken(liv).size()==1&&sam.purse()==0&&sam.said.getLast().contains("уже нет");
        // Мастер отказался: всё вернулось, и купленное — тоже.
        assert ask("refuse",hard)==null&&chain.taken(liv).isEmpty()&&ann.has(STEEL)==12&&ann.has(GEM)==5&&ann.purse()==4700&&liv.purse()==500&&PhantomRepute.said.contains("Liv>Ann RETURNED"):ann.purse()+" "+PhantomRepute.said;
        // Вышел и не вернулся до срока: всё назад, срыв записан и на того, кого нет.
        world();deal();World.players.remove(1);later(9*HOUR);assert Db.sum("l2hub_escrow_part","rest")==100;later(2*HOUR);assert ann.has(STEEL)==12&&ann.has(GEM)==5&&ann.purse()==4700&&PhantomRepute.said.equals(List.of("Liv>Ann FAILED")):PhantomRepute.said;
        // Заказ пережил перезапуск, пешки в игре нет: плата мастеру, вещь ждёт её.
        world();deal();reboot();assert chain.taken(liv).size()==1;World.players.remove(2);assert ask("make",chain.taken(liv).get(0).id())==null&&liv.purse()==600&&Db.sum("l2hub_craft_due","rest")==1;ann=ann.reload();ann.zones.add(ZoneId.PEACE);later(60000);assert ann.has(THING)==1;
        assert PhantomRepute.said.equals(List.of("Liv>Ann DONE")):PhantomRepute.said;
        world();deal();World.players.remove(2);assert ask("refuse",chain.taken(liv).get(0).id())==null&&PhantomRepute.said.equals(List.of("Liv>Ann RETURNED"));
        world();deal();World.players.remove(2);World.players.remove(1);later(11*HOUR);assert PhantomRepute.said.equals(List.of("Liv>Ann FAILED"));
        // Ключ выключили: всё назад.
        world();deal();PhantomHuntersConfig.HUNTER_PLAYER_CRAFTER=false;later(60000);assert ann.has(STEEL)==12&&ann.purse()==4700&&liv.purse()==500&&PhantomRepute.said.isEmpty();
        // Обычные заказы чужого сырья не видят: никто сюда не сдаёт.
        world();deal();bob.put(STEEL,50);PhantomHuntersConfig.HUNTER_CRAFT_CHAIN=true;later(60000);chain.visit(bob,new PhantomTemplate("Bob"),now);work();assert bob.has(STEEL)==50&&PhantomCraftChain.missing().isEmpty();
        // Предел адены у мастера: лишнее ждёт.
        world();deal();liv.set(Inventory.MAX_ADENA-40);say(ann,"готово");assert liv.purse()==Inventory.MAX_ADENA&&Db.sum("l2hub_escrow_due","rest")==60;

        // Обрыв в каждой точке: оформление, работа, выдача; отказ.
        int runs=0;
        for(int story=0;story<3;story++)for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();if(story==2){liv.book.clear();liv.book.add(RecipeData.real.get(77));HunterShopPrices.shop=3000;Rnd.roll=99;}
                final long all=money();final String where=story+" "+fault+" at "+at;visit(ann);Db.arm(fault,at);boolean killed=false;
                try{say(ann,"да");if(!chain.taken(liv).isEmpty())ask(story==1?"refuse":"make",chain.taken(liv).get(0).id());}catch(Killed e){killed=true;}
                final boolean fired=Db.fired;Db.arm(Db.Fault.NONE,0);
                if(killed)reboot();else{liv=keep(liv);ann=keep(ann);bob=keep(bob);dress();}
                assert money()==all-bought():where+" "+money()+" of "+all+" bought "+bought();
                for(int i=0;i<3;i++){later(60000);liv=keep(liv);ann=keep(ann);dress();}
                // Что уцелело открытым, довести до срока.
                later(11*HOUR);liv=keep(liv);ann=keep(ann);dress();later(60000);
                assert money()==all-bought()&&Db.sum("l2hub_escrow_part","rest")==0&&Db.sum("l2hub_escrow_due","rest")==0&&Db.sum("l2hub_craft_due","rest")==0&&PhantomEscrow.audit(1)==0:where;
                final long wage=liv.purse()-500;final boolean made=ann.has(THING)==1;final boolean spent=ann.has(STEEL)==2;
                assert wage==0||wage==100:where;assert (wage==100)==spent&&made==(spent&&story!=2):where+" wage "+wage+" made "+made+" steel "+ann.has(STEEL);
                assert spent?bag(STEEL)==2&&bag(GEM)==0:bag(STEEL)==12&&bag(GEM)==2+bought()/100:where+" "+bag(STEEL)+" "+bag(GEM);
                assert ann.purse()==5000-bought()-wage:where+" "+ann.purse();
                assert Db.rows("l2hub_craft_order").stream().allMatch(r->Set.of("MADE","BURNT","BACK","VOID").contains(r.get("state"))):where;
                for(Player p:List.of(liv,ann))for(int item:new int[]{57,STEEL,GEM,THING})assert p.has(item)==Db.bag(p.id,item):where+" "+p.name+" "+item;
                if(!fired)break;
                runs++;
            }
        }
        assert runs>600:runs;
    }
}
"""

OFFERS = r"""
class Check {
    static final List<String> NAMES=List.of("гром","grom");static final List<String> bad=new ArrayList<>();
    static void offer(String text,String want){final var a=PhantomServiceModel.offer(text,NAMES);final String got=a==null?"-":a.kind()+"("+a.object()+") m"+a.minutes()+" p"+a.price();if(!got.equals(want))bad.add(text+" -> "+got);}
    public static void main(String[] args){
        offer("бафаю за 20к","BUFF() m0 p20000");offer("Гром, забафаю тебя за 5к","BUFF() m0 p5000");offer("бафну недорого","BUFF() m0 p0");offer("кто хочет, бафаю за 5к","BUFF() m0 p5000");offer("buffing 10k","BUFF() m0 p10000");offer("i can buff for 10k","BUFF() m0 p10000");
        offer("проведу до Dragon Valley за 50к","GUIDE(dragon valley) m0 p50000");offer("провожу до крумы, 30к","GUIDE(крумы) m0 p30000");offer("i'll guide you to Dragon Valley for 50k","GUIDE(dragon valley) m0 p50000");
        offer("прикрою от пк на час за 100к","GUARD() m60 p100000");offer("охраняю полчаса, 40к","GUARD() m30 p40000");offer("i will guard you for 30 min for 20k","GUARD() m30 p20000");
        for(String no:List.of("бафаю","проведу тебя","прикрою","забафай за 10к","проведи до Dragon Valley за 50к","нужна охрана, плачу 100к","бафаешь за 5к?","не бафаю за 5к","продам баф свитки за 5к","куплю баф","привет","покачай час за 200к","продам уголь по 300",""))offer(no,"-");
        assert bad.isEmpty():String.join("\n",bad);
        // Дороже полутора обычных цен и четверти кошелька не платит; нет и половины цены — не нанимает.
        assert PhantomServiceModel.most(10000,1000000)==15000&&PhantomServiceModel.most(10000,40000)==10000&&PhantomServiceModel.most(10000,20000)==5000&&PhantomServiceModel.most(10000,19000)==0&&PhantomServiceModel.most(10000,0)==0;
        for(long usual=1;usual<3000000;usual=usual*3+7)for(long spare=0;spare<10000000;spare=spare*2+11){final long most=PhantomServiceModel.most(usual,spare);assert most<=Math.max(1,usual*1.5)&&most<=Math.max(1,spare/4):usual+" "+spare+" "+most;}
    }
}
"""

SELLING = r"""
class Check {
    static final long WAGE=900000;static Player liv,hunter;static PhantomTemplate mate;static long now;
    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomTownSchema.ok=true;PhantomHuntersConfig.HUNTER_SERVICES=PhantomHuntersConfig.HUNTER_HIRE_PLAYERS=true;PhantomPath.road=true;PhantomSupport.can=true;PhantomQuarrels.foes=false;PhantomRepute.shuns=false;PhantomHunterManager.free=8;PhantomHunterManager.busy.clear();PhantomRepute.told.clear();PhantomData.all.clear();
        liv=new Player(1,"Liv",10);hunter=new Player(2,"Grom",WAGE);hunter.pawn=true;hunter.level=42;liv.level=45;mate=new PhantomTemplate("Grom");PhantomData.all.put("Grom",mate);forget();
    }
    static void forget(){PhantomServices.JOBS.clear();PhantomServices.WORKERS.clear();PhantomServices.SHOUTS.clear();PhantomServices.RECENT.clear();PhantomServices._ready=false;PhantomServices._absent=false;PhantomServices._nextWork=0;PhantomServices.WORKING.set(false);PhantomServices._warned=0;PhantomHunterManager.calls.clear();PhantomCompanionManager.owners.clear();PhantomCompanionManager.lines.clear();now=System.currentTimeMillis();}
    static void reboot(){ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();World.clear();forget();liv=liv.reload();hunter=hunter.reload();}
    static Player keep(Player p){if(PhantomTownStop.blocked.contains(p))return p.reload();p.updateDatabase();return p;}
    static void save(){liv=keep(liv);hunter=keep(hunter);}
    static boolean say(String text){final boolean b=PhantomServices.onWhisper(liv,hunter,text);ThreadPool.drain();return b;}
    static PhantomServices.Job job(){return PhantomServices.JOBS.get(1);}static String stage(){return job()==null?"":job().stage.toString();}
    static String last(){return PhantomCompanionManager.lines.isEmpty()?"":PhantomCompanionManager.lines.getLast();}
    static void come(){if(stage().equals("COME")){PhantomHunterManager.calls.remove(2);PhantomCompanionManager.owners.put("Grom",1);tick(1000);}}
    static void tick(long ms){now+=ms;final var j=job();if(j!=null)j.retryAt=0;if(PhantomCompanionManager.owners.containsKey("Grom")){PhantomServices.tick(hunter,liv,now);assert !PhantomServices.lead(hunter,liv,now);}ThreadPool.drain();}
    static void pass(){PhantomServices._nextWork=0;PhantomServices.control(now);ThreadPool.drain();}
    static long escrow(){return Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static void fair(String where){assert liv.purse()+hunter.purse()+escrow()==WAGE+10:where+" liv "+liv.purse()+" hunter "+hunter.purse()+" escrow "+escrow();}
    static void done(String where,long earned)throws SQLException{fair(where);assert job()==null&&PhantomServices.WORKERS.isEmpty()&&liv.purse()==10+earned&&escrow()==0&&PhantomEscrow.audit(1)==0:where+" liv "+liv.purse()+" wants "+earned+" escrow "+escrow()+" "+stage()+" "+PhantomCompanionManager.lines;assert !PhantomCompanionManager.owners.containsKey("Grom"):where;}
    static void work(String text){assert say(text):text;if(stage().equals("ASK"))assert say("идёт"):last();assert stage().equals("COME"):text+" "+stage()+" "+PhantomCompanionManager.lines;come();assert stage().equals("WORK"):stage();}
    static void buff(int id){hunter.effects.buffs.add(new BuffInfo(liv,id));tick(1000);}
    static void over(){for(int i=0;i<200&&job()!=null;i++)tick(1000);}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        TeleporterData.all.put(1,Map.of("a",new TeleportHolder(new TeleportLocation("Dragon Valley",10000),new TeleportLocation("Giran Harbor",60000))));
        HuntSpotData.spots.add(new HuntSpotData.HuntSpot("Dragon Valley · вход",44,10500));
        final long price=PhantomServiceModel.usual(PhantomServiceModel.Kind.BUFF,42,1,1);

        // Баф: деньги ушли у пешки в кассу, а не живому; платит по числу новых бафов, четыре — вся цена.
        world();assert say("Гром, забафаю за "+price)&&stage().equals("COME")&&hunter.purse()==WAGE-price&&escrow()==price&&liv.purse()==10:last();come();assert last().contains("бафай");
        for(int i=1;i<=5;i++)buff(i);assert liv.purse()==10:"вперёд не платят";over();done("full buff",price);assert last().contains("Спасибо за бафы")&&PhantomRepute.told.equals(List.of("Liv DONE "+price)):last()+PhantomRepute.told;
        assert say("забафаю за "+price)&&last().contains("Недавно")&&job()==null;
        world();work("забафаю за "+price);buff(1);buff(2);over();done("half a buff",price/2);
        // Один и тот же баф пять раз, свои прежние и чужие — не работа.
        world();hunter.effects.buffs.add(new BuffInfo(hunter,7));work("забафаю за "+price);buff(7);buff(1);buff(1);buff(1);hunter.effects.buffs.add(new BuffInfo(hunter,9));over();done("the same buff",price/4);
        world();work("забафаю за "+price);over();done("no buffs",0);assert last().contains("Деньги забираю");
        world();work("забафаю за "+price);buff(1);assert say("отмена");done("quits after one",price/4);
        // Песни и танцы — тоже бафы.
        world();work("забафаю за "+price);for(int i=1;i<=4;i++)hunter.effects.dances.add(new BuffInfo(liv,i));over();done("songs",price);

        // Торг: своя цена; дорого — предел; «нет, давай N»; молчание.
        world();assert say("забафаю недорого")&&stage().equals("ASK")&&last().contains("дам "+price):last();assert say("да")&&escrow()==price;say("отмена");done("off on the way",0);
        final long most=PhantomServiceModel.most(price,WAGE);world();assert say("забафаю за "+price*50)&&stage().equals("ASK")&&last().contains("Дороже "+most)&&hunter.purse()==WAGE:last();assert say("нет, давай "+price*40)&&last().contains("Дороже "+most)&&stage().equals("ASK")&&say("ок")&&escrow()==most:last();say("отмена");done("dear",0);
        world();say("забафаю недорого");assert say("нет")&&job()==null;world();say("забафаю недорого");job().since-=200000;pass();done("silence",0);
        for(String no:List.of("не, "+price+" мало","нет, "+price/2,price+" маловато")){world();say("забафаю недорого");assert say(no)&&job()==null&&hunter.purse()==WAGE&&last().contains("как знаешь"):no;}
        for(String yes:List.of("да, минут через 10","да, через 5 минут","ок, лвл 40")){world();say("забафаю недорого");assert say(yes)&&escrow()==price:yes+" "+escrow();}
        world();say("забафаю недорого");assert !say("через 5 минут")&&stage().equals("ASK")&&hunter.purse()==WAGE;
        world();say("забафаю недорого");assert say(String.valueOf(price*11/10))&&escrow()==price*11/10;

        // Проводка: платит на месте; не довёл, улетел, бросил — ничего; пешка пропала на полпути — не больше половины.
        world();work("проведу до dragon valley недорого");final long road=job().price;assert last().contains("Веди");for(int i=0;i<60&&job()!=null;i++){liv.x+=300;hunter.x=Math.max(0,liv.x-200);tick(1000);}done("guide",road);assert last().contains("Пришли");
        world();work("проведу до dragon valley недорого");liv.x=10000;for(int i=0;i<5;i++){liv.x=10000;hunter.x=0;PhantomServices.tick(hunter,liv,now+=60000);}ThreadPool.drain();assert liv.purse()==10:"сам дошёл, а пешку не довёл";
        world();work("проведу до dragon valley недорого");liv.x=3000;hunter.x=3000;now+=20000;tick(1000);liv.x=90000;tick(1000);done("flew away",0);assert PhantomRepute.told.get(0).startsWith("Liv FAILED");
        world();work("проведу до dragon valley недорого");liv.x=3000;hunter.x=3000;now+=20000;tick(1000);assert say("отмена");done("quits",0);
        world();work("проведу до dragon valley недорого");final long half=job().price;liv.x=9000;hunter.x=9000;now+=60000;tick(1000);PhantomCompanionManager.owners.clear();pass();done("the bot left",half/2);assert PhantomRepute.told.get(0).startsWith("Liv CUSTOMER");
        // Выгнал её с полпути: как «отмена», а не как её уход.
        world();work("проведу до dragon valley недорого");liv.x=9000;hunter.x=9000;now+=60000;tick(1000);PhantomServices.dropped(hunter);PhantomCompanionManager.owners.clear();pass();done("kicked",0);assert PhantomRepute.told.get(0).startsWith("Liv FAILED"):PhantomRepute.told;
        // Пока пешка летела, улетел к месту сам: дороги не было — платить не за что. Пролетел часть — платят за остаток; отошёл на пару шагов — вся цена.
        world();assert say("проведу до dragon valley недорого")&&say("идёт")&&stage().equals("COME");liv.x=hunter.x=9900;come();assert last().contains("вести некуда")||PhantomCompanionManager.lines.stream().anyMatch(s->s.contains("вести некуда")):PhantomCompanionManager.lines;ThreadPool.drain();done("flew ahead",0);
        world();say("проведу до dragon valley недорого");liv.x=9900;say("идёт");hunter.x=9900;come();ThreadPool.drain();done("flew ahead while haggling",0);
        for(int from:new int[]{6000,2000}){world();say("проведу до dragon valley недорого");say("идёт");final long whole=job().price;liv.x=hunter.x=from;come();assert stage().equals("WORK");for(int i=0;i<60&&job()!=null;i++){liv.x+=300;hunter.x=liv.x-200;tick(1000);}done("met on the road at "+from,from==6000?(long)(whole*.4):whole);}
        // Взял в пати по /invite до её прилёта: пока она далеко, дорога не началась, а меряют её по живому, а не по споту пешки.
        world();say("проведу до dragon valley недорого");say("идёт");liv.x=9900;hunter.x=0;come();assert stage().equals("COME"):stage();hunter.x=9900;tick(1000);ThreadPool.drain();done("invited from the end of the road",0);assert PhantomCompanionManager.lines.stream().anyMatch(s->s.contains("вести некуда")):PhantomCompanionManager.lines;
        for(int spot:new int[]{9800,4000}){world();say("проведу до dragon valley недорого");say("идёт");final long whole=job().price;hunter.x=spot;come();assert stage().equals("COME"):spot+" "+PhantomCompanionManager.lines;for(int i=0;i<60&&job()!=null;i++){liv.x+=300;hunter.x=Math.max(0,liv.x-200);tick(1000);}done("invited from the spot at "+spot,whole);}
        world();say("проведу до dragon valley недорого");say("идёт");liv.x=1500;hunter.x=2900;come();assert stage().equals("WORK")&&job().road==1:job().road;
        world();say("проведу до dragon valley недорого");say("идёт");hunter.x=9000;come();job().since-=200001;pass();done("never came",0);
        world();work("проведу до dragon valley недорого");for(int i=0;i<380&&job()!=null;i++)tick(1000);done("stands still",0);
        world();assert say("проведу до giran harbor за 5к")&&last().contains("Мне туда")&&job()==null:last();world();hunter.level=20;assert say("проведу до dragon valley за 5к")&&last().contains("не по уровню");world();PhantomPath.road=false;assert say("проведу до dragon valley за 5к")&&last().contains("не дойти")&&job()==null;

        // Охрана: по минутам, частями; убили при нём — последние минуты не в счёт; вышел — за отработанное.
        world();work("прикрою от пк на 10 минут недорого");final long wage=job().price;assert PhantomCompanionManager.mode==PhantomCompanionManager.Mode.HUNT;for(int i=0;i<301;i++)tick(1000);final long first=liv.purse()-10;assert first>=wage/2&&first<wage*6/10:first+" of "+wage;over();for(int i=0;i<400&&job()!=null;i++)tick(1000);done("guard",wage);
        world();pass();work("прикрою от пк на 20 минут недорого");for(int i=0;i<400;i++)tick(1000);final long taken=liv.purse();hunter.dead=true;Containers.on.accept(new OnCreatureDeath(new Player(7,"Pk",0),hunter));ThreadPool.drain();assert last().contains("где ты был")&&job().served==job().paidFor;hunter.dead=false;say("хватит");done("failed to guard",taken-10);
        // Сначала легли охранник, потом пешка: всё равно не уберёг. О той же смерти сказали дважды — вычет один.
        world();pass();work("прикрою от пк на 20 минут недорого");for(int i=0;i<400;i++)tick(1000);liv.dead=true;tick(1000);final long before=job().served;hunter.dead=true;for(int i=0;i<2;i++){Containers.on.accept(new OnCreatureDeath(new Player(7,"Pk",0),hunter));ThreadPool.drain();}assert job().served==job().paidFor&&job().served<before:job().served+" "+before;
        world();pass();work("прикрою от пк на 60 минут недорого");job().paidFor=0;job().served=1500000;for(int i=0;i<2;i++){Containers.on.accept(new OnCreatureDeath(new Player(7,"Pk",0),hunter));ThreadPool.drain();}assert job().served==1200000:job().served;
        world();work("прикрою от пк на 10 минут недорого");final long part=job().price;for(int i=0;i<60;i++)tick(1000);World.players.remove(1);pass();now+=95000;pass();pass();liv=liv.reload();pass();fair("logged out");assert liv.purse()-10>part/20&&liv.purse()-10<part/5&&escrow()==0&&job()==null:liv.purse()+" of "+part;
        // Вышел из игры — для имени то же, что бросил; нанять его снова — через час. Дал все бафы и вышел — работа сделана.
        assert PhantomRepute.told.equals(List.of("Liv RETURNED away")):PhantomRepute.told;assert say("прикрою от пк на 10 минут недорого")&&last().contains("Недавно"):last();
        world();say("забафаю за "+price);World.players.remove(1);pass();assert PhantomRepute.told.equals(List.of("Liv FAILED away"))&&hunter.purse()==WAGE:PhantomRepute.told;
        world();work("забафаю за "+price);for(int i=1;i<=4;i++)buff(i);World.players.remove(1);pass();now+=95000;pass();pass();assert PhantomRepute.told.isEmpty()&&job()==null:PhantomRepute.told;
        world();work("прикрою от пк на 10 минут недорого");for(int i=0;i<60;i++)tick(1000);PhantomHuntersConfig.HUNTER_HIRE_PLAYERS=false;pass();pass();assert job()==null&&escrow()==0&&liv.purse()>10;fair("the key is off");

        // Не нужно: бафы висят, сам баффер, живой не умеет, ссора, имя, занята, младше, денег нет.
        world();for(int i=20;i<28;i++)hunter.effects.buffs.add(new BuffInfo(hunter,i));assert say("забафаю за 5к")&&last().contains("всё висит")&&job()==null;world();mate.support=true;assert say("забафаю за 5к")&&last().contains("всё висит");world();PhantomSupport.can=false;assert say("забафаю за 5к")&&last().contains("точно баффер");
        world();PhantomQuarrels.foes=true;assert say("забафаю за 5к")&&last().contains("дел больше");world();PhantomRepute.shuns=true;assert say("забафаю за 5к")&&last().contains("дел больше");world();PhantomHunterManager.busy.add(2);assert say("забафаю за 5к")&&last().contains("занят");
        world();liv.level=30;assert say("прикрою от пк за 5к")&&last().contains("младше");world();hunter.set(price);assert say("забафаю недорого")&&last().contains("денег сейчас нет")&&job()==null;
        world();PhantomHuntersConfig.HUNTER_HIRE_PLAYERS=false;assert !say("забафаю за 5к")&&!PhantomServices.onShout(liv,"бафаю за 5к");
        // Крик: одна пешка, нет желающих — крик слышат остальные; бесплатное предложение — не сделка.
        world();assert PhantomServices.onShout(liv,"бафаю за "+price);ThreadPool.drain();assert stage().equals("COME")&&hunter.purse()==WAGE-price;world();PhantomHunterManager.busy.add(2);assert !PhantomServices.onShout(liv,"бафаю за 5к");world();assert !PhantomServices.onShout(liv,"бафаю всех");
        // Прежний наём рядом работает как раньше: платит живой.
        world();liv.level=40;liv.set(500000);assert say("покачай меня 30 минут")&&say("да")&&liv.purse()==500000-job().price&&hunter.purse()==WAGE&&PhantomServices.leads(hunter)==false:last();

        // Предел адены у живого: лишнее ждёт.
        world();work("забафаю за "+price);for(int i=1;i<=4;i++)buff(i);liv.set(Inventory.MAX_ADENA-5);over();assert liv.purse()==Inventory.MAX_ADENA&&Db.sum("l2hub_escrow_due","rest")==price-5;
        // Сервер упал посреди дела: остаток — пешке.
        world();work("прикрою от пк на 10 минут недорого");for(int i=0;i<301;i++)tick(1000);save();final long kept=liv.purse()-10;reboot();pass();pass();done("crash",kept);

        // Обрыв в каждой точке: сколько ушло у пешки, столько пришло живому, и не больше договора.
        int runs=0;
        for(int story=0;story<2;story++)for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();final String where=story+" "+fault+" at "+at;Db.arm(fault,at);boolean killed=false;long full=price;
                try{
                    say(story==0?"забафаю за "+price:"прикрою от пк на 10 минут недорого");if(story==1){say("да");if(job()!=null)full=job().price;}
                    come();if(story==0)for(int i=1;i<=4;i++)buff(i);
                    for(int i=0;i<(story==0?40:620)&&job()!=null;i++){if(PhantomTownStop.blocked.contains(liv))liv=liv.reload();if(PhantomTownStop.blocked.contains(hunter))hunter=hunter.reload();if(i==(story==0?20:300))Db.down=false;tick(1000);}
                }catch(Killed e){killed=true;}
                final boolean fired=Db.fired;Db.arm(Db.Fault.NONE,0);if(killed)reboot();else save();
                fair(where);if(at%2==0)reboot();
                for(int i=0;i<4;i++){now+=20000;for(var j:PhantomServices.JOBS.values())j.retryAt=0;pass();save();}
                if(job()!=null){say("отмена");for(int i=0;i<3;i++){now+=20000;for(var j:PhantomServices.JOBS.values())j.retryAt=0;pass();save();}}
                fair(where);final long earned=liv.purse()-10;
                assert job()==null&&escrow()==0:where+" "+stage()+" "+escrow();assert earned>=0&&earned<=full&&(story==1||earned==0||earned==full):where+" "+earned+" of "+full;
                assert Db.rows("l2hub_escrow").stream().allMatch(r->!"OPEN".equals(r.get("state")))&&PhantomEscrow.audit(1)==0:where;
                if(!fired)break;
                runs++;
            }
        }
        assert runs>250:runs;
    }
}
"""


if __name__ == "__main__":
    unittest.main()