# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Конкуренция при оплате в лавках High Five. Для теста не нужны учётные записи и порты."""
from pathlib import Path
import unittest

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source


class StoreSafetyTest(unittest.TestCase):
    def test_covered_transfers_in_h5(self):
        glue = (Path(__file__).resolve().parents[2] / "phantoms/ct26_highfive/glue.patch").read_text(encoding="utf8")
        changes = {}
        for diff in glue.split("diff --git ")[1:]:
            name = diff.splitlines()[0].rsplit("/", 1)[-1]
            changes[name] = "\n".join(line[1:] for line in diff.splitlines() if line.startswith("+"))
        for name in ("SendWareHouseDepositList", "SendWareHouseWithDrawList", "RequestPackageSend",
                     "RequestSendPost", "RequestCancelPostAttachment", "RequestPostAttachment",
                     "RequestRefundItem", "RequestSellItem", "RequestGiveItemToPet", "RequestGetItemFromPet"):
            with self.subTest(name=name):
                added = changes[name + ".java"]
                method = "receiveMail(player, msg.getSenderId())" if name == "RequestPostAttachment" else "transfer(player, null)"
                reserve = added.index("try (var ticket = org.l2jmobius.gameserver.managers.phantom.PhantomStoreSafety." + method)
                self.assertLess(reserve, added.index("if (ticket != null)"))
                self.assertLess(added.index("if (ticket != null)"), added.index("withReservedInventory(player"))
        trade = changes["TradeList.java"]
        self.assertIn("PhantomStoreSafety.transfer(_owner, partnerList.getOwner())", trade)
        self.assertEqual(trade.count("PhantomStoreSafety.transfer(player, _owner)"), 2)
        self.assertIn("success = partnerList.TransferItems(", trade)
        self.assertIn("&& TransferItems(partnerList.getOwner()", trade)
        self.assertIn("!item.isDepositable(isPrivate)", changes["SendWareHouseDepositList.java"])
        self.assertIn("SystemMessageId.INCORRECT_ITEM", changes["SendWareHouseDepositList.java"])

    def test_reserve_whole_operation(self):
        code = source("StoreSafety", "ct26_highfive")
        code = code[code.index("public final class PhantomStoreSafety"):].replace(
            "public final class PhantomStoreSafety", "final class PhantomStoreSafety")
        run_java(self, MODEL[:MODEL.index("class Check")] + TRANSFER + MODEL[MODEL.index("class Player {"):] + code)

    def test_ordinary_player_and_hunter(self):
        code = source("StoreSafety", "ct26_highfive")
        code = code[code.index("public final class PhantomStoreSafety"):].replace(
            "public final class PhantomStoreSafety", "final class PhantomStoreSafety")
        run_java(self, MODEL + code)


MODEL = r"""
import java.lang.ref.WeakReference;
import java.util.concurrent.*;
import java.util.concurrent.locks.*;
import java.util.logging.Logger;

class Check {
    public static void main(String[] args) throws Exception {
        Player a=new Player(7),b=new Player(9),c=new Player(11);
        var pool=Executors.newSingleThreadExecutor();
        var entered=new CountDownLatch(1);
        Future<Boolean> after;
        try{
            try(var ticket=PhantomStoreSafety.reserve(a,b);var guard=new PhantomStoreSafety.Guard()){
                assert ticket!=null && guard.hold(a) && guard.hold(b);
                assert !PhantomStoreSafety.frozenItem(a.item);
                assert !PhantomStoreSafety.frozenItem(b.item);
                assert pool.submit(()->{
                    assert PhantomStoreSafety.reserve(c,a)==null;
                    try(var unrelated=PhantomStoreSafety.reserve(c,null)){assert unrelated!=null;}
                    assert PhantomStoreSafety.frozenItem(a.item);
                    assert PhantomStoreSafety.frozenItem(b.item);
                    assert !PhantomStoreSafety.frozenItem(c.item);
                    return !a.lock.readLock().tryLock();
                }).get(2,TimeUnit.SECONDS);
                // Штатная передача в потоке расчёта использует ту же сумку.
                assert b.lock.readLock().tryLock();
                b.lock.readLock().unlock();
                after=pool.submit(()->{
                    entered.countDown();
                    a.lock.readLock().lock();
                    try{return !PhantomStoreSafety.frozenItem(a.item);}
                    finally{a.lock.readLock().unlock();}
                });
                assert entered.await(2,TimeUnit.SECONDS);
                assert !after.isDone();
            }
            assert after.get(2,TimeUnit.SECONDS);
            try(var again=PhantomStoreSafety.reserve(b,a)){assert again!=null;}
            // Идёт другое изменение. Не ждём освобождения второй сумки и отпускаем первую.
            b.lock.readLock().lock();
            try {
                assert pool.submit(()->{
                    try(var guard=new PhantomStoreSafety.Guard()){
                        return guard.hold(a) && !guard.hold(b);
                    }
                }).get(2,TimeUnit.SECONDS);
            }finally{b.lock.readLock().unlock();}
            assert !PhantomStoreSafety.frozenItem(a.item);
            assert !a.lock.isWriteLocked();
            World.current=a;
            PhantomStoreSafety.freeze(a);
            assert a.message && PhantomStoreSafety.frozen(a) && PhantomStoreSafety.frozenItem(a.item);
            PhantomStoreSafety.release(a);
            assert !PhantomStoreSafety.frozen(a) && !PhantomStoreSafety.frozenItem(a.item);
            PhantomStoreSafety.freeze(a);
            assert PhantomStoreSafety.reserve(a,null)==null;
            ThreadPool.task.run();
            assert a.left;
            var fresh=new Player(7);
            World.current=fresh;
            ThreadPool.task.run();
            assert !fresh.left && !PhantomStoreSafety.frozen(fresh) && !PhantomStoreSafety.frozenItem(fresh.item);
            assert PhantomStoreSafety.frozenItem(a.item);
            PhantomStoreSafety.freeze(b);
            assert b.reload && !b.left;
        }finally{pool.shutdownNow();}
    }
}
class Player {
    final Item item;final int id;boolean left,message,reload;
    ReentrantReadWriteLock lock=new ReentrantReadWriteLock();
    Player(int id){this.id=id;item=new Item(id+100);}
    int getObjectId(){return id;}
    List<Item> getItems(){return List.of(item);}
    Player getInventory(){return this;}
    ReentrantReadWriteLock townDealLock(){return lock;}
    void sendMessage(String s){message=!s.isBlank();}
    List<Object> sent=new ArrayList<>();
    void sendPacket(Object packet){sent.add(packet);}
}
record Item(int getObjectId){}
class PhantomTownStop {
    static void reloaded(Player p){stopped.remove(p);}
    static Set<Player> stopped=ConcurrentHashMap.newKeySet();
    static void requireReload(Player p){stopped.add(p);}
    static boolean needsReload(Player p){return stopped.contains(p);}
}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return p.id==9;}
    void reloadAfterDeal(Player p){p.reload=true;}
}
class ThreadPool {
    static Runnable task;
    static void schedule(Runnable t,int ms){task=t;}
}
class World {static Player current;static Player getPlayer(int id){return current;}}
record Disconnection(Player who){
    static Disconnection of(Player p){return new Disconnection(p);}
    void storeAndDeleteWith(Object arg){who.left=true;}
}
class LeaveWorld {static Object STATIC_PACKET=new Object();}
class ActionFailed {static Object STATIC_PACKET=new Object();}
class SystemMessageId {static Object PLEASE_TRY_AGAIN_LATER=new Object();}
class PhantomSpeech {static boolean en(){return false;}}
"""


TRANSFER = r"""
class Check {
    public static void main(String[] args) throws Exception {
        Player a=new Player(7), b=new Player(9), c=new Player(11);
        var pool=Executors.newSingleThreadExecutor();
        try {
            // Первой занята лавка. Склад, наложенный платёж и обмен не дойдут до списания.
            try(var sale=PhantomStoreSafety.reserve(a,b)){
                assert sale!=null;
                pool.submit(()->{
                    assert PhantomStoreSafety.transfer(a,null)==null;
                    assert a.sent.equals(List.of(SystemMessageId.PLEASE_TRY_AGAIN_LATER,ActionFailed.STATIC_PACKET));
                    assert PhantomStoreSafety.transfer(c,b)==null;
                    assert PhantomStoreSafety.receiveMail(c,a.id)==null;
                    try(var free=PhantomStoreSafety.transfer(c,null)){assert free!=null;}
                }).get(2,TimeUnit.SECONDS);
            }
            // Первым идёт прямой обмен. Попытка занять вторую сумку не оставит за собой первую.
            try(var trade=PhantomStoreSafety.transfer(a,c)){
                assert trade!=null;
                assert pool.submit(()->{
                    assert PhantomStoreSafety.reserve(b,a)==null;
                    assert PhantomStoreSafety.reserve(c,b)==null;
                    try(var ok=PhantomStoreSafety.reserve(b,null)){return ok!=null;}
                }).get(2,TimeUnit.SECONDS);
            }
            // В почте резерв сохраняется даже при входе отправителя в середине расчёта.
            World.current=null;
            try(var mail=PhantomStoreSafety.receiveMail(a,c.id)){
                assert mail!=null;
                World.current=new Player(c.id);
                assert PhantomStoreSafety.reserve(World.current,null)==null;
                assert PhantomStoreSafety.reserve(b,a)==null;
                throw new IllegalStateException("test");
            } catch(IllegalStateException expected){assert expected.getMessage().equals("test");}
            try(var again=PhantomStoreSafety.reserve(a,c)){assert again!=null;}
            World.current=c;
            PhantomTownStop.requireReload(c);
            assert PhantomStoreSafety.receiveMail(a,c.id)==null;
            assert PhantomStoreSafety.transfer(a,c)==null;
            try(var fresh=PhantomStoreSafety.transfer(new Player(c.id),a)){assert fresh!=null;}
            try(var self=PhantomStoreSafety.receiveMail(a,a.id)){assert self!=null;}
            try(var system=PhantomStoreSafety.receiveMail(a,0)){assert system!=null;}
        }finally{pool.shutdownNow();}
    }
}
"""
