# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""От ответа лавки до сделки (раздел 4.200): цена на вопрос, бронь, вести о товаре и личка. Без БД, портов и модели."""
import json
import unittest

from tests.test_hunter_market_chat import MARKET, ROOT, SQUARE, deals, method, one_town, run_java, source


class MarketDealsTest(unittest.TestCase):
    def run_check(self, check):
        query = source("MarketQuery")
        chat = source("MarketChat")
        stubs = MARKET[MARKET.index("class PhantomHuntersConfig"):].replace("// NPC", method("Stores", "static void quotes("))
        run_java(self, check + stubs + query[query.index("record PhantomMarketQuery("):]
                 + chat[chat.index("final class PhantomMarketChat"):].replace("Quote", "PhantomMarketQuery.Quote") + deals() + one_town(SQUARE))

    def test_switch(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        row, = (s for s in table["switches"] if s["id"] == "marketdeals")
        self.assertEqual((row["key"], row["bulk"]), ("HunterMarketDeals", False))
        self.assertIn({"fields": ["marketdeals"], "needs": ["marketchat"]}, table["requires"])
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterMarketDeals = False\n", ini)
        self.assertIn('getBoolean("HunterMarketDeals", false)',
                      (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8"))

    def test_pledges(self):
        self.run_check(PLEDGES)

    def test_talk(self):
        self.run_check(TALK)

    def test_every_phantom_purchase_respects_the_hold(self):
        """Пешка берёт из лавки только этими путями: каждый сверяется с бронью под замком самой лавки."""
        buy = method("Market", "static boolean buy(")
        self.assertLess(buy.index("synchronized (list)"), buy.index("PhantomMarketDeals.taken("))
        self.assertLess(buy.index("PhantomMarketDeals.taken("), buy.index("privateStoreBuy("))
        sell = method("Market", "static boolean sell(")
        self.assertLess(sell.index("PhantomMarketDeals.taken("), sell.index("privateStoreSell("))
        self.assertIn("PhantomMarketDeals.taken(", method("Market", "static Offer findGear("))
        self.assertIn("PhantomMarketDeals.taken(", method("Market", "static Offer findSale("))
        self.assertIn("PhantomMarketDeals.spare(", method("EnchantMarket", "static PhantomMarket.Offer find("))
        scroll = method("EnchantMarket", "static boolean buy(")
        self.assertLess(scroll.index("synchronized (list)"), scroll.index("PhantomMarketDeals.spare("))
        self.assertLess(scroll.index("PhantomMarketDeals.taken("), scroll.index("privateStoreBuy("))
        self.assertIn("PhantomMarketDeals.spare(0", method("Stores", "static List<Trade> trade("))
        self.assertIn("PhantomMarketDeals.waits(", method("HunterManager", "private void store("))


PLEDGES = r"""
class Check {
    static PhantomMarketQuery.Quote quote(int store,int object,long stock,long price){
        return new PhantomMarketQuery.Quote(store,object,1870,"Coal",0,stock,price,100);
    }
    public static void main(String[] args) {
        var p=new PhantomMarketPledges(); long hold=PhantomMarketPledges.HOLD, rest=PhantomMarketPledges.REST;
        var ask=PhantomMarketQuery.parse("куплю 100 угля");
        var first=p.promise(1,ask,quote(7,3,300,50),0,0,0,0,1000);
        assert first.held() && first.count()==100 && first.until()==1000+hold;
        assert p.reserved(7,3,1870,0,1000)==100 && p.reserved(7,3,1870,1,1000)==0 && p.reserved(7,4,1870,0,1000)==0 && p.reserved(8,3,1870,0,1000)==0;
        assert p.reserved(0,3,1870,0,1000)==100 && p.waits(7,1000) && !p.waits(8,1000);
        // Второй спросил о том же: ему достаётся остаток, обе брони живут.
        p.promise(2,ask,quote(7,3,200,50),0,0,0,0,1000);
        assert p.reserved(7,3,1870,0,1000)==200 && p.reserved(7,3,1870,2,1000)==100 && p.reserved(7,3,1870,1,1000)==0;
        // Повторный вопрос бронь не продлевает.
        var again=p.promise(1,ask,quote(7,3,300,60),0,0,0,0,50000);
        assert again.until()==first.until() && again.price()==60 && p.live(50000).size()==2;
        assert p.live(1000+hold).isEmpty() && p.reserved(7,3,1870,0,1000+hold)==0 && !p.waits(7,1000+hold);
        // Не пришёл — десять минут ту же строку не держат, но отвечают.
        assert !p.promise(1,ask,quote(7,3,300,50),0,0,0,0,2000+hold).held() && p.reserved(7,3,1870,0,2000+hold)==0;
        assert p.promise(1,ask,quote(9,3,300,50),0,0,0,0,2000+hold).held();
        assert p.promise(3,ask,quote(7,3,300,50),0,0,0,0,2000+hold).held();
        p.clear();
        p.promise(1,ask,quote(7,3,300,50),0,0,0,0,0);
        p.live(hold+1);
        assert p.promise(1,ask,quote(7,3,300,50),0,0,0,0,hold+rest+1).held();
        // Пришёл и купил: бронь снята целиком, снова придержат сразу.
        assert p.fulfil(1,7,4,1870,hold+rest+2)==null && p.fulfil(2,7,3,1870,hold+rest+2)==null;
        assert p.fulfil(1,7,3,0,hold+rest+2).count()==100 && p.live(hold+rest+2).isEmpty();
        assert p.promise(1,ask,quote(7,3,300,50),0,0,0,0,hold+rest+3).held();
        // Скупка: вещь у продавца своя, строка находится по шаблону.
        p.clear();
        p.promise(1,PhantomMarketQuery.parse("продам уголь"),quote(7,0,40,50),0,0,0,0,0);
        assert p.reserved(7,555,1870,0,1)==40 && p.reserved(0,555,1870,0,1)==0;
        assert p.fulfil(1,7,555,1871,1)==null && p.fulfil(1,7,555,1870,1)!=null;
        // Больше четырёх обещаний одному не дают: снимается самое старое.
        p.clear();
        for(int i=1;i<=6;i++) p.promise(1,ask,quote(i,3,300,50),0,0,0,0,0);
        assert p.live(0).size()==PhantomMarketPledges.LIMIT && p.reserved(1,3,1870,0,0)==0 && p.reserved(6,3,1870,0,0)==100;
        // Снять обещание может только один: второй раз не говорим.
        var last=p.live(0).get(0);
        assert p.update(last,5,70) && !p.update(last,5,70) && !p.drop(last) && p.drop(last.now(5,70)) && !p.drop(last.now(5,70));
        var C=PhantomMarketPledges.Change.class;
        assert PhantomMarketPledges.change(first,null)==PhantomMarketPledges.Change.SOLD;
        assert PhantomMarketPledges.change(first,quote(7,3,100,50))==PhantomMarketPledges.Change.SAME;
        assert PhantomMarketPledges.change(first,quote(7,3,99,50))==PhantomMarketPledges.Change.LESS;
        assert PhantomMarketPledges.change(first,quote(7,3,300,49))==PhantomMarketPledges.Change.PRICE;
        assert PhantomMarketPledges.side(100,0,false).equals("восток") && PhantomMarketPledges.side(0,-100,false).equals("север")
            && PhantomMarketPledges.side(-70,70,true).equals("southwest") && PhantomMarketPledges.side(-100,-1,true).equals("west");
        // Вопрос о цене и о товаре.
        for(String s:new String[]{"почём уголь?","сколько стоит уголь","Цена угля? ","а сколько стоит уголь","price of coal","pc coal","how much is coal?","!почем уголь"}){
            var q=PhantomMarketQuery.price(s.replace("Цена угля","цена на уголь")); assert q!=null && q.buying() && q.matches(1870,"Coal",1L<<40):s;
        }
        for(String s:new String[]{"цена","почём","сколько стоит","куплю уголь","сколько времени",null}) assert PhantomMarketQuery.price(s)==null:s;
        for(String s:new String[]{"что продаёшь?","Че в лавке","what do you sell?","чем торгуешь"}) assert PhantomMarketQuery.goods(s):s;
        for(String s:new String[]{"что делаешь","привет","почём уголь",null}) assert !PhantomMarketQuery.goods(s):s;
        assert PhantomMarketQuery.parse("куплю *")==null || !PhantomMarketQuery.parse("куплю *").matches(5,"Any",1);
    }
}
"""

TALK = r"""
class Check {
    static Player me;
    static void reset() {
        World.objects.clear(); PhantomStores.STORES.clear(); ThreadPool.tasks.clear(); ThreadPool.watch=null;
        PhantomHuntersConfig.HUNTER_MARKET_DEALS=false; PhantomMarketDeals.check(0); PhantomHuntersConfig.HUNTER_MARKET_DEALS=true;
        PhantomSpeech.en=false; me=new Player(false,0,0);
    }
    static List<String> take(Player p){var l=List.copyOf(p.lines); p.lines.clear(); return l;}
    static List<String> ask(Player p,String text){assert PhantomMarketChat.hear(p,text):text; ThreadPool.finish(); return take(p);}
    /** Говорят со второго шага. */
    static List<String> news(){
        long now=System.currentTimeMillis();
        PhantomMarketDeals.check(now); assert me.lines.isEmpty():me.lines;
        PhantomMarketDeals.check(now); ThreadPool.finish(); return take(me);
    }
    static boolean whisper(Player shop,String text){return PhantomMarketDeals.onWhisper(me,shop,text);}
    public static void main(String[] args) {
        PhantomHuntersConfig.HUNTER_MARKET_CHAT=true;
        reset(); PhantomHuntersConfig.HUNTER_MARKET_DEALS=false;
        Player shop=new Player(true,100,300);
        assert !PhantomMarketChat.hear(me,"почём уголь") && !whisper(shop,"почём уголь");
        String line=ask(me,"куплю угля").get(0);
        assert line.endsWith("/target "+shop.getName()):line; // ключ выключен — ответ прежний
        assert PhantomMarketDeals.spare(shop.id,3,1870,300)==300 && !PhantomMarketDeals.waits(shop,0) && ThreadPool.watch==null;

        // Ответ называет место и бронь. Пешкам — только остаток, другому игроку — тоже.
        reset(); shop=new Player(true,100,300); shop.dist=600;
        line=ask(me,"куплю 200 угля").get(0);
        assert line.contains("×300 по 100 аден") && line.contains("шагов 600, на восток") && line.contains("Придержу для тебя 200 шт., 2 мин"):line;
        assert me.radar==shop.id && ThreadPool.watch!=null;
        long now=System.currentTimeMillis();
        assert PhantomMarketDeals.waits(shop,now) && !PhantomMarketDeals.waits(me,now);
        assert !PhantomMarketDeals.taken(shop,shop.list,3,1870,100) && PhantomMarketDeals.taken(shop,shop.list,3,1870,101);
        assert !PhantomMarketDeals.taken(shop,shop.list,4,1870,300) && !PhantomMarketDeals.taken(me,me.list,3,1870,300);
        assert PhantomMarketDeals.spare(shop.id,3,1870,300)==100 && PhantomMarketDeals.spare(0,3,1870,150)==0;
        Player second=new Player(false,0,0);
        line=ask(second,"куплю угля").get(0); assert line.contains("×100 по 100") && line.contains("Придержу для тебя 100"):line;
        assert news().isEmpty(); // всё на месте — молчат
        // Живой забрал половину: одна весть, не каждый шаг.
        shop.list.rows.get(0).count=250; shop.inv.count=250;
        var said=news(); assert said.isEmpty():said; // первому хватает, меньше стало второму
        said=take(second); assert said.size()==1 && said.get(0).contains("осталось: Coal ×50 по 100"):said;
        shop.list.rows.get(0).count=150; shop.inv.count=150;
        said=news(); assert said.size()==1 && said.get(0).contains("осталось: Coal ×150 по 100"):said;
        said=take(second); assert said.get(0).contains("уже забрали"):said;
        assert news().isEmpty() && take(second).isEmpty();
        shop.list.rows.get(0).price=120;
        said=news(); assert said.size()==1 && said.get(0).contains("цена уже другая") && said.get(0).contains("по 120"):said;
        // Лавка закрылась, пока шёл: сказали, метку сняли, нашлась другая.
        Player other=new Player(true,130,500);
        shop.closed=true;
        said=news(); assert said.size()==2 && said.get(0).contains("лавку свернул") && said.get(1).contains("×500 по 130") && said.get(1).contains(other.getName()):said;
        assert me.radar==other.id && PhantomMarketDeals.waits(other,now) && !PhantomMarketDeals.waits(shop,now);
        // И та распродана, третьей нет.
        other.list.rows.clear();
        said=news(); assert said.size()==2 && said.get(0).contains("уже забрали") && said.get(1).startsWith("sys:Других таких лавок"):said;
        assert me.radar==0 && news().isEmpty();

        // Дошёл и купил сам: вестей о проданном нет.
        reset(); shop=new Player(true,100,300);
        ask(me,"куплю угля");
        PhantomMarketDeals.check(System.currentTimeMillis());
        shop.list.rows.clear();
        PhantomMarketDeals.check(System.currentTimeMillis()); assert me.lines.isEmpty(); // пакет покупки ещё не дописан
        assert PhantomMarketDeals.done(me,shop.id,3,0,300,100)==1870;
        assert news().isEmpty() && PhantomMarketDeals.done(me,shop.id,3,0,1,100)==0;

        // Скупщик потратил деньги.
        reset(); Player buyer=new Player(true,400,500); buyer.buy=true; buyer.money=4000;
        line=ask(me,"продам уголь").get(0); assert line.contains("куплю Coal ×10 по 400"):line;
        assert PhantomMarketDeals.taken(buyer,buyer.list,0,1870,1); // весь спрос обещан игроку
        buyer.money=1700;
        said=news(); assert said.size()==1 && said.get(0).contains("возьму уже меньше: Coal ×4"):said;
        buyer.money=0;
        said=news(); assert said.get(0).contains("мне уже не нужно"):said;

        // Вопрос о цене: продавца нет — ответит скупщик, нет никого — фраза уходит обычному чату.
        reset(); buyer=new Player(true,400,500); buyer.buy=true; buyer.money=4000;
        line=ask(me,"почём уголь?").get(0); assert line.startsWith("куплю Coal"):line;
        reset(); assert !PhantomMarketChat.hear(me,"почём уголь?") && me.lines.isEmpty();
        // «Куплю» без продавцов и второй вопрос подряд не остаются без ответа.
        said=ask(me,"куплю уголь до 5"); assert said.size()==1 && said.get(0).contains("никто не продаёт за такую цену"):said;
        assert PhantomMarketChat.hear(me,"продам уголь") && take(me).get(0).contains("Повтори"):me.lines;

        // Цена сменилась, пока лавка набирала ответ: спросили заново.
        reset(); shop=new Player(true,100,300);
        PhantomMarketChat.hear(me,"куплю угля"); ThreadPool.step(); shop.list.rows.get(0).price=110; ThreadPool.finish();
        said=take(me); assert said.size()==1 && said.get(0).contains("по 110"):said;

        // Личка: о своём товаре, издали тоже. Чужое — обычному разговору.
        reset(); shop=new Player(true,100,300); me.dist=9000;
        assert !whisper(shop,"привет") && !whisper(shop,"как дела?") && me.lines.isEmpty();
        assert whisper(shop,"почём уголь"); ThreadPool.finish();
        line=take(me).get(0); assert line.contains("×300 по 100") && line.contains("на площади у гейткипера"):line;
        reset(); shop=new Player(true,100,300);
        assert whisper(shop,"что продаёшь?"); ThreadPool.finish(); line=take(me).get(0); assert line.equals("продаю: Coal ×300 по 100"):line;
        reset(); shop=new Player(true,100,300);
        assert whisper(shop,"куплю ewd"); ThreadPool.finish(); line=take(me).get(0); assert line.equals("такого нет. продаю: Coal ×300 по 100"):line;
        reset(); shop=new Player(true,100,300); shop.closed=true; assert !whisper(shop,"почём уголь");
        reset(); shop=new Player(true,100,300); shop.blocked=true; assert !whisper(shop,"почём уголь");
        reset(); Npc npc=new Npc(); PhantomStores.STORES.put(npc.id,new PhantomStores.Store());
        assert PhantomMarketDeals.onWhisper(me,npc,"сколько стоит уголь"); ThreadPool.finish();
        line=take(me).get(0); assert line.contains("×4 по 200"):line;
        assert PhantomMarketDeals.spare(0,4,1870,4)==0;
        assert !PhantomMarketDeals.onWhisper(me,new Npc(),"сколько стоит уголь");

        // Выключили посреди обещания: брони нет, вестей нет. Ушёл из игры — то же.
        PhantomHuntersConfig.HUNTER_MARKET_DEALS=false;
        assert PhantomMarketDeals.spare(0,4,1870,4)==4; PhantomMarketDeals.check(0);
        PhantomHuntersConfig.HUNTER_MARKET_DEALS=true;
        assert PhantomMarketDeals.spare(0,4,1870,4)==4;
        reset(); shop=new Player(true,100,300); ask(me,"куплю угля"); World.objects.remove(me);
        PhantomMarketDeals.check(System.currentTimeMillis()); assert !PhantomMarketDeals.waits(shop,System.currentTimeMillis());

        reset(); shop=new Player(true,100,300); PhantomSpeech.en=true;
        line=ask(me,"wtb 5 coal").get(0); assert line.contains("Holding 5 for you, 2 min"):line;
    }
}
"""
