# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""X10. При полном кошельке отложенная выплата остаётся целиком."""
import unittest

try:
    from .test_party_roles import ROOT, method, run_java
except ImportError:
    from test_party_roles import ROOT, method, run_java


WORLD = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/world"


class EventPayTest(unittest.TestCase):
    def test_wallet_limit(self):
        pay = (WORLD / "X10EventPay.java").read_text(encoding="utf8")
        code = method(pay, "static void retry(") + method(pay, "private static boolean settle(")
        run_java(self, "Check", MODEL.replace("/*PAY*/", code))


MODEL = r"""
import java.util.*;
import java.util.logging.*;
import java.sql.SQLException;

class Check {
    static final Logger LOGGER=Logger.getLogger("test");
    static final String PENDING="L2HubX10PendingPay";
    static final String DUE="event:2026-12-26:hunger:1,500,40,1|";
    static final Set<String> ledger=new HashSet<>();
    static class PlayerConfig { static long MAX_ADENA=10000; }
    enum ItemProcessType { REWARD }
    static class Player {
        long money,exp,sp;
        boolean online=true;
        String pending=DUE;
        boolean isOnline(){return online;}
        int getObjectId(){return 1;}
        long getAdena(){return money;}
        Player getVariables(){return this;}
        String getString(String key,String fallback){return pending;}
        void remove(String key){pending="";}
        void set(String key,String value){pending=value;}
        void storeMe(){}
        void addExpAndSp(long a,long b){exp+=a;sp+=b;}
        // Как в Player.addAdena: при переполнении доступна только оставшаяся часть.
        void addAdena(ItemProcessType type,long amount,Player player,boolean show){
            money+=Math.min(amount,PlayerConfig.MAX_ADENA-money);
        }
    }
    static boolean paid(int id,String source){return ledger.contains(source);}
    static void record(Object con,int id,String source){assert ledger.add(source);}
    static class PhantomEventPay {
        static boolean enabled;
        static boolean ready(Player p){return enabled;}
        static boolean adena(Player p,long amount,java.util.function.Consumer<Object> entry){
            if(amount>PlayerConfig.MAX_ADENA-p.money)return false;
            entry.accept(null);p.money+=amount;return true;
        }
    }
    static class X10Economy {
        static int change(int id,int coins,int style,String source,boolean debit){
            return ledger.add(source)?1:0;
        }
    }
    static class X10Contracts {static void refreshDailyCount(Player p){}}
    /*PAY*/
    public static void main(String[] args){
        for(boolean active:List.of(false,true)){
            PhantomEventPay.enabled=active;ledger.clear();
            var p=new Player();p.money=10000;
            retry(p);
            assert p.money==10000&&p.pending.equals(DUE)&&ledger.isEmpty():"full: "+ledger;
            p.money--;
            retry(p);retry(p);
            assert p.money==9999&&p.pending.equals(DUE)&&p.exp==0&&p.sp==0&&ledger.isEmpty():"partial: "+p.money;
            p.money=9500;p.online=false;retry(p);
            assert p.money==9500&&p.pending.equals(DUE);
            p.online=true;retry(p);
            assert p.money==10000&&p.exp==40&&p.sp==1&&p.pending.isEmpty()&&ledger.size()==2;
            p.pending=DUE;retry(p);
            assert p.money==10000&&p.exp==40&&p.sp==1&&p.pending.isEmpty()&&ledger.size()==2;
        }
    }
}
"""
