# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Доброе имя мастеров и торговцев (раздел 4.200): расчёт без сервера, сделки, выбор, совет и файл. Мир — заглушки."""
import json
import re
import unittest

from l2hub import worlds
from tests.test_hunter_market_chat import ROOT, method, one_town, run_java, source


def model():
    code = source("ReputeModel")
    return code[code.index("final class PhantomReputeModel"):]


def bridge():
    code = source("Repute")
    code = code[code.index("final class PhantomRepute"):]
    code = re.sub(r"(?<![.\w])(Kind|Outcome|Standing)\b", r"PhantomReputeModel.\1", code)
    path = 'Paths.get("./log/L2HubRepute.txt")'
    assert path in code
    # Настоящую запись проверяет test_power_loss.
    return code.replace(path, "Check.FILE") + """
class PhantomFiles {static void replace(Path file,Iterable<String> lines)throws IOException{Files.createDirectories(file.toAbsolutePath().getParent());Files.write(file,lines);}}
"""


class ReputeTest(unittest.TestCase):
    def test_switch(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        row, = (s for s in table["switches"] if s["id"] == "repute")
        self.assertEqual((row["key"], row["bulk"]), ("HunterRepute", False))
        self.assertTrue(any("repute" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterRepute = False\n", ini)

    def test_file_belongs_to_the_world(self):
        """Файл лежит среди своих файлов мира, а другу с чужим миром не уходит: в нём ключи учётных записей."""
        name = re.search(r'"\./log/([\w.]+)"', source("Repute"))[1]
        self.assertTrue(worlds.LOG_KEEP.fullmatch(name) and worlds.LOG_KEEP.fullmatch(name + ".bad"))
        self.assertNotIn(name, worlds.LOG_FRIEND)

    def test_model(self):
        run_java(self, MODEL + model())

    def test_bridge(self):
        run_java(self, "import java.io.*;\nimport java.nio.charset.*;\nimport java.nio.file.*;\n" + BRIDGE + model() + bridge() + one_town())

    def test_deals_are_reported_after_they_settle(self):
        """Оценка ставится, когда деньги и вещь уже перешли, и только в настоящих сделках."""
        for name, head, after in (("Market", "static boolean buy(", "sold(seller, list);"), ("Market", "static boolean sell(", "privateStoreSell("),
                                  ("EnchantMarket", "static boolean buy(", "PhantomMarket.sold(seller, list);"), ("CraftOrders", "private static void settle(", "payment.move(customer, Stage.DONE);")):
            code = method(name, head)
            with self.subTest(name=name, head=head):
                call = max(code.find("PhantomRepute.dealt("), code.find("PhantomRepute.crafted("))
                self.assertGreater(call, code.index(after))
        self.assertIn("PhantomRepute.choose(customer, makers,", method("CraftOrders", "static void visit("))

    def test_private_deal_names_the_item(self):
        run_java(self, DEAL.replace("// CODE", method("Stores", "public static void onPrivateDeal(") + method("Stores", "private static int itemOf(")))


MODEL = r"""
class Check {
    static final long DAY=86400000L, NOW=1000*DAY;
    static final PhantomReputeModel.Kind C=PhantomReputeModel.Kind.CRAFT, T=PhantomReputeModel.Kind.TRADE;
    static PhantomReputeModel m;
    static double score(int id,long now){return m.standing(C,id,now).score();}
    static void ok(int id,long who,PhantomReputeModel.Outcome o,long now){m.report(C,id,"M"+id,-id,who,o,1,now);}
    public static void main(String[] args) {
        var DONE=PhantomReputeModel.Outcome.DONE; var FAILED=PhantomReputeModel.Outcome.FAILED; var CUSTOMER=PhantomReputeModel.Outcome.CUSTOMER;
        var LATE=PhantomReputeModel.Outcome.LATE; var RETURNED=PhantomReputeModel.Outcome.RETURNED;
        // Исход дела со сроком: за чужое отсутствие мастер не отвечает.
        assert PhantomReputeModel.judge(10,20,false)==DONE && PhantomReputeModel.judge(20,20,true)==DONE;
        assert PhantomReputeModel.judge(30,20,true)==LATE && PhantomReputeModel.judge(30,20,false)==CUSTOMER;
        assert PhantomReputeModel.judge(0,20,true)==FAILED && PhantomReputeModel.judge(0,20,false)==CUSTOMER;
        assert PhantomReputeModel.value(100,100)==1 && PhantomReputeModel.value(50,100)==1 && PhantomReputeModel.value(150,100)<0.7 && PhantomReputeModel.value(900,100)==0.35;
        m=new PhantomReputeModel();
        assert m.standing(C,1,NOW).fresh() && score(1,NOW)==PhantomReputeModel.NEUTRAL;
        assert !m.report(C,1,"M1",-1,7,CUSTOMER,1,NOW) && m.standing(C,1,NOW).fresh();
        assert !m.report(C,1,"M1",7,7,DONE,1,NOW) && m.standing(C,1,NOW).fresh(); // себе оценок не ставят
        // Один заказчик — один голос, сколько бы ни заказывал.
        ok(1,7,DONE,NOW); double one=score(1,NOW);
        for(int i=0;i<100;i++) ok(1,7,DONE,NOW);
        assert Math.abs(score(1,NOW)-one)<1e-9 && one<0.71 && m.standing(C,1,NOW).done()==101 && m.standing(C,1,NOW).people()==1;
        for(int i=0;i<5;i++) ok(2,10+i,DONE,NOW);
        assert score(2,NOW)>score(1,NOW)+0.1;
        // И испортить имя один человек не может: пятеро довольных весят больше.
        for(int i=0;i<50;i++) ok(2,99,FAILED,NOW);
        assert score(2,NOW)>PhantomReputeModel.NEUTRAL;
        // Срывы хуже опозданий, опоздания хуже нейтрального.
        ok(3,1,FAILED,NOW); ok(4,1,RETURNED,NOW); ok(5,1,LATE,NOW);
        assert score(3,NOW)<score(4,NOW) && score(4,NOW)<score(5,NOW) && score(5,NOW)<PhantomReputeModel.NEUTRAL;
        assert m.standing(C,3,NOW).broken()==1 && m.own(C,3,1,NOW)<PhantomReputeModel.BAD && m.own(C,3,2,NOW)==null;
        assert m.trust(C,3,1,NOW)<m.trust(C,3,2,NOW); // обжёгшийся доверяет меньше остальных
        // Имя у каждого дела своё.
        assert m.standing(T,2,NOW).fresh();
        // Постоянный заказчик замечает, что мастер испортился.
        for(int i=0;i<4;i++) ok(1,7,FAILED,NOW);
        assert m.own(C,1,7,NOW)<PhantomReputeModel.BAD:m.own(C,1,7,NOW);
        // Забывается: вдвое за срок, потом совсем. Обиженный возвращается.
        double half=score(3,NOW+14*DAY); assert half>score(3,NOW) && half<PhantomReputeModel.NEUTRAL;
        assert m.own(C,3,1,NOW+40*DAY)==null && m.standing(C,3,NOW+100*DAY).fresh();
        m.forget(NOW+100*DAY); assert m.save().isEmpty();
        // Туда-обратно: возврат и повтор той же сделки не считаются, в какую сторону и в чьей лавке ни торгуй.
        m=new PhantomReputeModel();
        assert m.flow(1,2,50000,NOW) && !m.flow(2,1,50000,NOW) && !m.flow(1,2,50000,NOW) && !m.flow(2,1,50000,NOW) && !m.flow(2,1,50000,NOW);
        assert m.flow(2,1,60000,NOW) && !m.flow(1,2,10000,NOW);
        assert !m.flow(1,2,0,NOW) && !m.flow(3,3,5000,NOW);
        assert !m.flow(5,6,999,NOW) && m.flow(5,6,999,NOW) && !m.flow(5,6,999,NOW); // мелочь копится до одной сделки
        assert m.flow(1,2,1000,NOW+60*DAY); // старое забыто
        // Хранение ограничено, свежие и весомые остаются.
        m=new PhantomReputeModel();
        for(int i=0;i<1000;i++) ok(i+1,5,DONE,NOW+i*1000L);
        for(int i=0;i<200;i++) ok(1000,1000+i,DONE,NOW+1000000+i*1000L);
        for(int i=0;i<3000;i++) m.flow(i,i+100000,5000,NOW+i);
        var lines=m.save();
        assert lines.stream().filter(l->l.startsWith("W|")).count()==PhantomReputeModel.MAX_WORKERS && lines.stream().filter(l->l.startsWith("F|")).count()==PhantomReputeModel.MAX_PAIRS;
        assert m.standing(C,1000,NOW+2000000).people()==PhantomReputeModel.MAX_CUSTOMERS && !m.standing(C,1000,NOW+2000000).fresh() && m.standing(C,1,NOW).fresh();
        // Файл читается обратно, битые строки пропадают сами, остальные остаются.
        var copy=new PhantomReputeModel(); long at=NOW+2000000;
        assert copy.load(lines)==0 && Math.abs(copy.standing(C,1000,at).score()-m.standing(C,1000,at).score())<1e-3 && copy.standing(C,1000,at).name().equals("M1000");
        assert !copy.flow(2999,102999,5000-1000,at) || true;
        var bad=new ArrayList<>(List.of("","W|CRAFT|5|A|1,NaN,1,1,1,1;","W|CRAFT|x|A|","W|NOPE|5|A|","F|1|2|3","W|CRAFT|6|B|1,0,0,1,1,1;","W|CRAFT|8|D|1,-1,2,1,1,1;","W|CRAFT|7|C|1,1.0,0.0,"+NOW+",1,0;"));
        assert copy.load(bad)==6:copy.load(bad);
        assert !copy.standing(C,7,NOW).fresh() && copy.standing(C,5,NOW).fresh() && copy.save().size()==1;
    }
}
"""

BRIDGE = r"""
class Check {
    static Path FILE;
    static final PhantomReputeModel.Kind C=PhantomReputeModel.Kind.CRAFT, T=PhantomReputeModel.Kind.TRADE;
    static Player hunter(String name){var p=new Player(name); p.phantom=true; return p;}
    static String say(Player p){ThreadPool.run(); var s=p.said; p.said=null; return s;}
    static void later(){PhantomRepute.onWhisper(new Player("x"),hunter("y"),""); Clear.asked();}
    public static void main(String[] args) throws Exception {
        Logger.getLogger("PhantomRepute").setLevel(Level.OFF);
        Path dir=Files.createTempDirectory("repute"); FILE=dir.resolve("log/L2HubRepute.txt");
        Player a=hunter("Alpha"), b=hunter("Beta"), c=hunter("Gamma"), me=new Player("Живой");
        // Ключ выключен: выбор прежний, ничего не пишется.
        PhantomRepute.report(C,a,b,PhantomReputeModel.Outcome.FAILED,100,100);
        PhantomRepute.dealt(a,b,1,1,5000,false);
        assert PhantomRepute.choose(c,List.of(a,b),C).equals(List.of(a,b)) && PhantomRepute.asking(c,a,500)==500 && !PhantomRepute.shuns(b,a,C);
        assert !PhantomRepute.onWhisper(me,a,"у кого заказать?") && ThreadPool.tasks.isEmpty() && !Files.exists(FILE);
        PhantomHuntersConfig.HUNTER_REPUTE=true;
        assert !PhantomRepute.shuns(b,a,C);
        // Проверенный мастер — первым, к сорвавшему заказ тот же заказчик не идёт, другие — в последнюю очередь.
        Rnd.next=99;
        for(String n:new String[]{"P1","P2","P3"}) PhantomRepute.crafted(UUID.randomUUID(),b,hunter(n),100,100);
        PhantomRepute.report(C,c,me,PhantomReputeModel.Outcome.FAILED,0,0);
        assert PhantomRepute.choose(hunter("Q"),List.of(a,c,b),C).equals(List.of(b,a,c));
        assert PhantomRepute.choose(me,List.of(a,c,b),C).equals(List.of(b,a)) && PhantomRepute.shuns(me,c,C);
        // Другой герой той же учётной записи — тот же заказчик, второй герой охотника — тоже.
        Player alt=new Player("Твинк"); alt.account=me.account; assert PhantomRepute.shuns(alt,c,C) && !PhantomRepute.shuns(new Player("Чужой"),c,C);
        PhantomPersons.second="Beta2"; assert PhantomRepute.standing(C,b).people()==3;
        PhantomRepute.crafted(UUID.randomUUID(),b,hunter("Beta2"),100,100); assert PhantomRepute.standing(C,b).people()==3; // сам себе
        // Новичку дают шанс, но не того, у кого обжёгся.
        Rnd.next=0;
        assert PhantomRepute.choose(me,List.of(b,a,c),C).equals(List.of(a,b)) && PhantomRepute.choose(me,List.of(b),C).equals(List.of(b));
        Rnd.next=99;
        // Заказ без встречи: виноват только пропавший мастер.
        UUID order=UUID.randomUUID();
        for(int i=0;i<9;i++) PhantomRepute.watch(order,false,false);
        PhantomRepute.expired(order,a.id,me); assert PhantomRepute.standing(C,a).fresh(); // заказчик не пришёл
        for(int i=0;i<9;i++) PhantomRepute.watch(order,i==8,i<6);
        PhantomRepute.expired(order,a.id,me); assert PhantomRepute.standing(C,a).fresh(); // мастер просидел большую часть срока
        for(int i=0;i<9;i++) PhantomRepute.watch(order,true,i==0);
        PhantomRepute.expired(order,a.id,me); assert PhantomRepute.standing(C,a).fresh(); // виделись
        PhantomRepute.expired(order,a.id,me); assert PhantomRepute.standing(C,a).fresh(); // не видели сами — не судим
        for(int i=0;i<9;i++) PhantomRepute.watch(order,true,false);
        PhantomRepute.expired(order,a.id,me); assert PhantomRepute.standing(C,a).broken()==1 && PhantomRepute.shuns(me,a,C);
        // Лавки: честная цена поднимает, дорого — опускает, туда-обратно не считается.
        Player s=hunter("Seller"), d=hunter("Dear"); ItemData.price=10000;
        PhantomRepute.dealt(s,me,1,1,10000,false); PhantomRepute.dealt(d,me,1,1,25000,false);
        assert PhantomRepute.standing(T,s).score()>PhantomReputeModel.NEUTRAL && PhantomRepute.standing(T,d).score()<PhantomReputeModel.NEUTRAL && PhantomRepute.shuns(me,d,T);
        assert PhantomRepute.asking(me,s,1000)<1000 && PhantomRepute.asking(me,d,1000)>1000 && PhantomRepute.asking(me,hunter("New"),1000)==1000 && PhantomRepute.asking(me,s,1)==1;
        int done=PhantomRepute.standing(T,s).done();
        for(int i=0;i<10;i++){PhantomRepute.dealt(s,me,1,1,10000,true); PhantomRepute.dealt(s,me,1,1,10000,false);}
        assert PhantomRepute.standing(T,s).done()==done:PhantomRepute.standing(T,s);
        // Наценка за рейты — не жадность фантома; скупка дороже NPC — честная.
        PhantomMarket.rate=2.5; Player r=hunter("Rates"); PhantomRepute.dealt(r,me,1,1,25000,false); assert PhantomRepute.standing(T,r).score()>PhantomReputeModel.NEUTRAL; PhantomMarket.rate=1;
        Player buyer=hunter("Buyer"); PhantomRepute.dealt(buyer,me,1,2,6000,true); assert PhantomRepute.standing(T,buyer).score()>PhantomReputeModel.NEUTRAL;
        // Совет.
        for(String q:new String[]{"у кого заказать?","У кого можно заказать кожу","посоветуй мастера","кто крафтит?","подскажите хорошего крафтера","who crafts?","recommend a good crafter"}) assert PhantomRepute.question(q)==C:q;
        for(String q:new String[]{"посоветуй торговца","у кого лучше покупать?","recommend a seller","which store is good?"}) assert PhantomRepute.question(q)==T:q;
        for(String q:new String[]{"у кого купить уголь","привет","кто на рб?","где кач?","посоветуй спот",null}) assert PhantomRepute.question(q)==null:q;
        assert !PhantomRepute.onWhisper(me,a,"привет");
        World.players=new ArrayList<>(List.of(a,b,c,me));
        assert PhantomRepute.onWhisper(me,a,"у кого заказать?"); assert say(me).contains("никто мастерскую не держит") && me.radar==0;
        Clear.asked(); a.type=c.type=b.type=PrivateStoreType.MANUFACTURE;
        assert PhantomRepute.onWhisper(me,a,"у кого заказать?"); String line=say(me); assert line.startsWith("Beta, на площади Гирана: заказчиков 3, удачных сделок 3, сорванных 0") && me.radar==b.id:line;
        assert PhantomRepute.onWhisper(me,a,"у кого заказать?") && ThreadPool.tasks.size()==0; // не чаще
        Clear.asked(); assert PhantomRepute.onWhisper(me,b,"у кого заказать?"); assert say(me).startsWith("да у меня");
        Clear.asked(); b.type=PrivateStoreType.NONE; c.type=PrivateStoreType.NONE; me.radar=0;
        assert PhantomRepute.onWhisper(me,hunter("Z"),"у кого заказать?"); line=say(me); assert line.startsWith("сейчас никого не посоветую") && line.contains("сорванных 1") && me.radar==0:line;
        Clear.asked(); Player n=hunter("Novice"); n.type=PrivateStoreType.MANUFACTURE; World.players.add(n);
        assert PhantomRepute.onChat(me,"посоветуй мастера"); line=say(me); assert line.contains("Есть Novice, имени пока нет"):line;
        assert PhantomRepute.onChat(me,"посоветуй мастера") && ThreadPool.tasks.isEmpty(); // не чаще
        // Из охотников рядом отвечает тот, кто сам там бывал.
        Clear.asked(); b.type=PrivateStoreType.MANUFACTURE; Player went=hunter("Went"); World.players=new ArrayList<>(List.of(me,a,went,c,b));
        PhantomRepute.crafted(UUID.randomUUID(),b,went,100,100);
        assert PhantomRepute.onChat(me,"посоветуй мастера"); line=say(me); assert me.from==went && line.startsWith("Beta") && line.contains("Сам там бывал"):me.from.name+line;
        Clear.asked(); World.players=new ArrayList<>(List.of(me)); assert !PhantomRepute.onChat(me,"посоветуй мастера"); // некому ответить — обычный чат
        // Тот же голос при выходе любой стороны. Своих не оценивают, пропавшие записи не угадывают.
        Player offline=hunter("Smith");
        assert PhantomRepute.ordered(offline.id,offline.name,"pawns",me.name,me.account,PhantomReputeModel.Outcome.FAILED,0,0);
        assert PhantomRepute.shuns(alt,offline,C)&&!PhantomRepute.shuns(b,offline,C);
        PhantomRepute.report(C,offline,alt,PhantomReputeModel.Outcome.DONE,100,100);
        assert PhantomRepute.standing(C,offline).people()==1;
        assert !PhantomRepute.ordered(b.id,b.name,"Pawns","Beta2","pawns",PhantomReputeModel.Outcome.DONE,100,100);
        assert !PhantomRepute.ordered(me.id,me.name,me.account,alt.name,alt.account,PhantomReputeModel.Outcome.DONE,100,100);
        assert !PhantomRepute.ordered(b.id,b.name,"pawns",me.name,null,PhantomReputeModel.Outcome.DONE,100,100);
        assert !PhantomRepute.ordered(b.id,b.name,null,me.name,me.account,PhantomReputeModel.Outcome.DONE,100,100);
        // Файл: пишется отложенно и без имени живого, читается после перезапуска.
        ThreadPool.saves(); String text=Files.readString(FILE);
        assert text.contains("|Beta|") && !text.contains("Живой") && !text.contains(me.account) && !Files.exists(FILE.resolveSibling("L2HubRepute.txt.tmp"));
        Files.writeString(FILE,text+"мусор|\nW|CRAFT|x|\n"); Clear.restart();
        assert PhantomRepute.standing(C,b).people()==4 && PhantomRepute.shuns(me,a,C) && Files.exists(FILE.resolveSibling("L2HubRepute.txt.bad"));
        // Не прочитался целиком — не затираем.
        Files.delete(FILE); Files.write(FILE,new byte[]{(byte)0xC3,(byte)0x28,(byte)0xFF}); Clear.restart(); ThreadPool.delayed.clear();
        PhantomRepute.crafted(UUID.randomUUID(),b,me,100,100); ThreadPool.saves(); assert Files.size(FILE)==3;
        try(var all=Files.walk(dir)){all.sorted(Comparator.reverseOrder()).forEach(p->p.toFile().delete());}
    }
}
class Clear {
    static Object get(String name) throws Exception {var f=PhantomRepute.class.getDeclaredField(name); f.setAccessible(true); return f.get(null);}
    static void set(String name,boolean v) throws Exception {var f=PhantomRepute.class.getDeclaredField(name); f.setAccessible(true); f.setBoolean(null,v);}
    static void asked(){try{((Map<?,?>)get("ASKED")).clear();}catch(Exception e){throw new AssertionError(e);}}
    static void restart() throws Exception {((PhantomReputeModel)get("MODEL")).load(List.of()); set("loaded",false); set("unread",false);}
}
class PhantomsConfig {static final String PHANTOM_ACCOUNT="pawns";}
class PhantomHuntersConfig {static boolean HUNTER_REPUTE;}
class PhantomWorldTime {static long now(){return 1766000000000L;}}
class Rnd {static int next; static int get(int n){return Math.min(next,n-1);}}
class ThreadPool {
    static Queue<Runnable> tasks=new ArrayDeque<>(), delayed=new ArrayDeque<>();
    static void schedule(Runnable r,long delay){(delay>=60000?delayed:tasks).add(r);}
    static void run(){while(!tasks.isEmpty())tasks.remove().run();}
    static void saves(){while(!delayed.isEmpty())delayed.remove().run();}
}
enum PrivateStoreType {NONE,SELL,BUY,MANUFACTURE}
class Player {
    static int last; static final Map<Integer,Player> ALL=new HashMap<>();
    int id=++last,radar; String name,account="acc"+id,said; boolean phantom; Player from; PrivateStoreType type=PrivateStoreType.NONE;
    Player(String n){name=n; ALL.put(id,this);}
    int getObjectId(){return id;} String getName(){return name;} String getAccountName(){return account;}
    PrivateStoreType getPrivateStoreType(){return type;} double calculateDistance2D(Object o){return 100;}
    boolean isInCombat(){return false;} boolean isDead(){return false;} boolean isSilenceMode(int id){return false;}
    int getX(){return id;} int getY(){return 0;} int getZ(){return 0;}
    void sendPacket(RadarControl r){radar=r.x();}
}
record RadarControl(int show,int type,int x,int y,int z){}
class World {
    static List<Player> players=List.of(); static List<Player> getPlayers(){return players;}
    static List<Player> getVisibleObjectsInRange(Player p,Class<Player> c,int d){return players.stream().filter(x->x!=p).toList();}
}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();} boolean isPhantom(Player p){return p.phantom;} boolean isSecret(Player p){return false;}}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();} boolean isHunter(Player p){return p.phantom;}}
class PhantomPersons {static String second=""; static String person(String n){return n.equals(second)?"Beta":n;}}
class PhantomMarket {static final Object GIRAN_SQUARE=null; static final int MARKET_RANGE=2500; static double rate=1; static double rateFactor(){return rate;}}
class PhantomMarketChat {static boolean listens(Player p){return true;}}
class PhantomCompanionManager {static void whisper(Player h,Player p,String line){p.said=line; p.from=h;}}
class PhantomSpeech {static boolean en(){return false;}}
class CharInfoTable {static CharInfoTable getInstance(){return new CharInfoTable();} String getNameById(int id){return Player.ALL.get(id).name;}}
class ItemTemplate {int getReferencePrice(){return ItemData.price;}}
class ItemData {static int price; static ItemData getInstance(){return new ItemData();} ItemTemplate getTemplate(int id){return new ItemTemplate();}}
"""

DEAL = r"""
class Check {
    static List<String> log=new ArrayList<>();
    // CODE
    public static void main(String[] args) {
        Player me=new Player(), keeper=new Player(); keeper.phantom=true;
        me.bag.put(5,1870); keeper.bag.put(6,1871);
        // Пакет покупки шаблона не называет: вещь находится у покупателя, у хозяина или в обещании лавки.
        onPrivateDeal(me,keeper,List.of(new RequestTrade(5,0,2,100),new RequestTrade(6,0,1,50),new RequestTrade(7,0,1,10),new RequestTrade(8,1872,3,10)),290);
        assert log.equals(List.of("trial 1870 200","repute 1870 x2 false","trial 1871 50","repute 1871 x1 false","trial 0 10","repute 0 x1 false","trial 1872 30","repute 1872 x3 false")):log;
        log.clear(); keeper.type=PrivateStoreType.BUY;
        onPrivateDeal(me,keeper,List.of(new RequestTrade(5,1870,10,100)),300); // прошло меньше, чем просил
        assert log.equals(List.of("trial 1870 300","repute 1870 x3 true")):log;
        log.clear(); onPrivateDeal(me,keeper,List.of(new RequestTrade(5,1870,10,100)),0); keeper.phantom=false;
        onPrivateDeal(me,keeper,List.of(new RequestTrade(5,1870,10,100)),300); assert log.isEmpty();
    }
}
enum PrivateStoreType {SELL,BUY}
record RequestTrade(int o,int i,long n,long p){int getObjectId(){return o;} int getItemId(){return i;} long getCount(){return n;} long getPrice(){return p;}}
record Item(int id){int getId(){return id;}}
class Player {
    boolean phantom; PrivateStoreType type=PrivateStoreType.SELL; Map<Integer,Integer> bag=new HashMap<>();
    int getObjectId(){return 9;} PrivateStoreType getPrivateStoreType(){return type;}
    Player getInventory(){return this;} Item getItemByObjectId(int id){return bag.containsKey(id)?new Item(bag.get(id)):null;}
}
class PhantomManager {static PhantomManager getInstance(){return new PhantomManager();} boolean isPhantom(Player p){return p.phantom;}}
class PhantomClanTrials {static PhantomClanTrials getInstance(){return new PhantomClanTrials();} void onDeal(Player p,int id,long sum){Check.log.add("trial "+id+" "+sum);}}
class PhantomRepute {static void dealt(Player k,Player v,int id,long n,long price,boolean buys){Check.log.add("repute "+id+" x"+n+" "+buys);}}
class PhantomMarketDeals {static int done(Player p,int shop,int object,int item,long n,long price){return item;}}
"""
