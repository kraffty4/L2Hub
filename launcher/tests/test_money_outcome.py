# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""У каждой удержанной суммы один исход (проверка 2026-12-27, data: review_money): передачи одним действием, покупка за коины одной фиксацией, склад клана и просроченная почта не теряют вещей."""
import re
import unittest
from tests.test_hunter_fishing import ROOT, body, run_java, source

H5 = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers"


class MoneyOutcome(unittest.TestCase):
    def test_hand_over(self):
        """Получатель ждёт базу или занят обменом — вещь остаётся у хозяина, а не пропадает между списанием и начислением."""
        run_java(self, STAND + body(source("Handover")))

    def test_nobody_pays_by_halves(self):
        """Где пешка отдаёт пешке, пары «списать, начислить» больше нет."""
        for name, method in (("Twinks", "private void settle("), ("Moments", "private boolean scam("), ("SecondWindow", "private static void settle(")):
            src = source(name)
            part = src[src.index(method):]
            part = part[:part.index("\n\t}\n")]
            self.assertIn("PhantomHandover.pass(", part, name)
            self.assertNotRegex(part, r"addAdena\(|reduceAdena\(|\.addItem\(", name)
        self.assertIn("PhantomHandover.busy(mentor, novice)", source("Mentors"))

    def test_coins_and_goods_in_one_commit(self):
        """Плата коинами пишется внутри выдачи вещи; неудачное начисление ждёт, а сумка до него по кошельку не режется."""
        economy = (H5 / "world/X10Economy.java").read_text(encoding="utf-8")
        buy = economy[economy.index("static String buy(Player player, int itemId, long amount)"):]
        till = buy[buy.index("PhantomEventPay.goods("):]
        self.assertLess(till.index("write(con, player.getObjectId(), -goods.coins * portion"), till.index("break;"))
        sync = economy[economy.index("static void syncInventory("):]
        self.assertLess(sync.index("PENDING"), sync.index("balance(player)"))
        self.assertIn("vars.saveNow();", economy[economy.index("static void owe("):])
        world = (H5 / "world/X10World.java").read_text(encoding="utf-8")
        self.assertRegex(world, r"!enabled \|\| \(X10Economy\.change\([^;]+< 0\)\) \{ X10Economy\.owe\(")
        style = (H5 / "world/X10Style.java").read_text(encoding="utf-8")
        self.assertNotIn("vars.storeMe();\n\t\ttick(player);", style)

    def test_clan_warehouse_patch(self):
        """Ставка холла, урожай и аренда пишутся в базу сразу, отказ базы возвращает ставку, письмо без хозяина в игре уходит на его склад."""
        patch = (ROOT / "patches/ct26_highfive/0770-clan-warehouse-and-mail.patch").read_text(encoding="utf-8")
        self.assertEqual(patch.count("keep("), 4)
        self.assertIn("+\t\t\titem.updateDatabase(true);", patch)
        self.assertIn("+\t\t\t\treturnItem(bidder.getClan().getName(), requiredAdena, false);", patch)
        self.assertIn("item.setOwnerId(message.getReceiverId());", patch)
        cancel = patch[patch.index("Auction.cancelBid("):]
        self.assertIn("+\t\t\treturn;", cancel[:200], "ставка не снята — денег не возвращаем")
        self.assertIn("if (bidInDb(bidder.getClanId()) == 0)", patch)
        for old, new in re.findall(r"@@ -\d+,(\d+) \+\d+,(\d+) @@", patch):
            self.assertLessEqual(int(old), int(new))


STAND = """
class Check {
 public static void main(String[] args) {
  Player a=new Player(100),b=new Player(5);
  assert PhantomHandover.pass(a,b,57,40) && a.cash==60 && b.cash==45;
  assert !PhantomHandover.pass(a,b,57,61) && !PhantomHandover.pass(a,b,57,0) && !PhantomHandover.pass(a,b,58,1);
  for(Player busy:new Player[]{a,b}){busy.frozen=true;assert !PhantomHandover.pass(a,b,57,10);busy.frozen=false;busy.trade=true;assert !PhantomHandover.pass(a,b,57,10);busy.trade=false;}
  assert a.cash==60 && b.cash==45 && PhantomHandover.pass(b,a,57,45) && a.cash==105 && b.cash==0;
 }
}
class Item{Player own;Item(Player p){own=p;}long getCount(){return own.cash;}int getObjectId(){return 7;}}
class Player{long cash;boolean frozen,trade;Player(long c){cash=c;}Player getInventory(){return this;}Item getItemByItemId(int id){return id==57?new Item(this):null;}boolean isProcessingTransaction(){return trade;}}
class PhantomTownStop{static boolean needsReload(Player p){return p.frozen;}}
class PhantomCompat{static Item transferItem(Player from,int id,long n,Player to){assert id==7&&!from.frozen&&!to.frozen;from.cash-=n;to.cash+=n;return new Item(to);}}
"""


if __name__ == "__main__":
    unittest.main()