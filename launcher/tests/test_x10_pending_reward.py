# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Коины за золотого моба и отложенный возврат не должны вытеснять друг друга."""
import unittest

try:
    from .test_party_roles import ROOT, method, run_java
except ImportError:
    from test_party_roles import ROOT, method, run_java


WORLD = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/world"


class PendingRewardTest(unittest.TestCase):
    def test_concurrent_reward(self):
        farm = (WORLD / "X10FarmEvent.java").read_text(encoding="utf-8")
        economy = (WORLD / "X10Economy.java").read_text(encoding="utf-8")
        methods = "".join(method(farm, "private static void " + key + "(")
                          for key in ("creditFarm", "retryReward", "retryAll"))
        code = MODEL.replace("/*FARM*/", methods).replace("/*OWE*/", method(economy, "static void owe("))
        run_java(self, "Check", code)


MODEL = r"""
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

class Check {
    static final Logger LOGGER=Logger.getLogger("reward");
    static final CountDownLatch snapshot=new CountDownLatch(1), release=new CountDownLatch(1);
    static final CountDownLatch appended=new CountDownLatch(1);
    static volatile Thread owing;
    static class Variables {
        volatile String line="", db="";
        String getString(String key,String fallback) {
            assert key.equals(X10Economy.PENDING);
            String previous=line;
            if(Thread.currentThread()==owing) {
                snapshot.countDown();
                try {if(!release.await(4,TimeUnit.SECONDS))throw new AssertionError("timeout");}
                catch(InterruptedException e){throw new AssertionError(e);}
            }
            return previous;
        }
        void set(String key,String value){
            line=value;
            if(value.contains("gold"))appended.countDown();
        }
        void storeMe(){db=line;}
        void saveNow(){db=line;}
    }
    static class Player {
        final Variables vars=new Variables();
        Variables getVariables(){return vars;}
        int getObjectId(){return 13;}
    }
    static class PhantomManager {
        static PhantomManager getInstance(){return new PhantomManager();}
        boolean isPhantom(Player p){return false;}
    }
    static class X10Contracts {static void refreshDailyCount(Player p){}}
    static class X10Economy {
        static final String PENDING="L2HubX10PendingRewards";
        static boolean offline=true;
        static Map<String,String> ledger=new HashMap<>();
        static int credit(Player p,long coins,long style,String source) {
            if(offline)return -1;
            return ledger.putIfAbsent(source,coins+","+style)==null?1:0;
        }
        /*OWE*/
    }
    /*FARM*/
    public static void main(String[] args)throws Exception{
        var p=new Player();
        try(var pool=Executors.newFixedThreadPool(2)){
            var refund=pool.submit(()->{
                owing=Thread.currentThread();
                X10Economy.owe(p,0,25,"refund:style");
            });
            assert snapshot.await(3,TimeUnit.SECONDS);
            var gold=pool.submit(()->creditFarm(p,40,"event:gold"));
            // До исправления чтение и добавление награды идут мимо замка возврата.
            appended.await(250,TimeUnit.MILLISECONDS);
            release.countDown();refund.get(4,TimeUnit.SECONDS);gold.get(4,TimeUnit.SECONDS);
        }
        assert p.vars.db.contains("refund:style,0,25|")&&p.vars.db.contains("event:gold,40,0|"):p.vars.db;
        X10Economy.offline=false;
        retryReward(p);retryReward(p);
        assert p.vars.db.isEmpty()&&X10Economy.ledger.equals(Map.of("event:gold","40,0","refund:style","0,25"));
    }
}
"""
