# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Между фиксацией вклада и обновлением счёта в памяти пропал ответ."""
import subprocess
import tempfile
import unittest
from pathlib import Path

from tests.test_new_companions import ROOT, jdk

PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
JAVA = ROOT / "phantoms/ct26_highfive/java" / PACKAGE.replace(".", "/")


class SealBookTest(unittest.TestCase):
    def test_recovery(self):
        found = jdk()
        if not found:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        java, javac = found
        sources = ["PhantomSealStones", "PhantomSealAccount", "PhantomSealCounter", "PhantomSealBook"]
        with tempfile.TemporaryDirectory() as temp:
            mocks = []
            for name, content in CASES.items():
                dest = Path(temp) / (name + ".java")
                dest.write_text(content, encoding="utf-8")
                mocks.append(dest)

            def run(args):
                result = subprocess.run(args, capture_output=True, encoding="utf-8", errors="replace", timeout=90)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

            run([javac, "-encoding", "UTF-8", "-proc:none", "-d", temp,
                 *[JAVA / (name + ".java") for name in sources], *mocks])
            run([java, "-ea", "-cp", temp, PACKAGE + ".Check"])


CASES = {
    "PhantomTownLedger": r"""
package org.l2jmobius.gameserver.managers.phantom;
class PhantomTownLedger {
    interface Credit { void write(java.sql.Connection con) throws java.sql.SQLException; }
}
""",
    "DatabaseFactoryWait": r"""
package org.l2jmobius.commons.database;
public class DatabaseFactoryWait implements AutoCloseable {
    public DatabaseFactoryWait(boolean recovery) { assert recovery; }
    public void close() {}
}
""",
    "DatabaseFactory": r"""
package org.l2jmobius.commons.database;
import java.sql.*;
public class DatabaseFactory {
    public static Connection con;
    public static boolean down;
    public static Connection getConnection() throws SQLException {
        if (down) throw new SQLException("нет связи");
        return con;
    }
}
""",
    "SevenSigns": r"""
package org.l2jmobius.gameserver.mechanics.sevensigns;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealBook;
public class SevenSigns {
    private static final SevenSigns INSTANCE = new SevenSigns();
    public static SevenSigns getInstance() { return INSTANCE; }
    public static final int CABAL_DAWN=2;
    public static String getCabalShortName(int side) { assert side==2; return "dawn"; }
    public record StoneDeposit(int blue,int green,int red) {}
    public int red, owed, points, side, period=1, fault;
    public int getCurrentCycle() { return 5; }
    public int getCurrentPeriod() { return period; }
    public int getPlayerCabal(int id) { assert id==77; return 2; }
    public int getPlayerSeal(int id) { assert id==77; return 1; }
    public StoneDeposit getStoneDeposit(int id) { assert id==77; return new StoneDeposit(0,0,red); }
    public int getPlayerAdenaCollect(int id) { assert id==77; return owed; }
    public int getPlayerContribScore(int id) { assert id==77; return points; }
    public long addPlayerStoneContrib(int id,long b,long g,long r) {
        assert id==77 && b==0 && g==0 && r==2 && PhantomSealBook.ready(this,id);
        if (fault==1) return -1;
        red+=r; owed+=20; points+=20; side+=20;
        assert PhantomSealBook.ready(this,0);
        if (fault==2) throw new IllegalStateException("ошибка после начисления");
        return 20;
    }
    public int getAncientAdenaReward(int id,boolean remove) {
        assert id==77 && remove && PhantomSealBook.ready(this,id);
        int result=owed;
        red=owed=0;
        if (fault==2) throw new IllegalStateException("ошибка после выплаты");
        return result;
    }
}
""",
    "Check": r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.*;
import java.sql.*;
import java.util.Arrays;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.*;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

class Check implements Desk {
    static final SevenSigns S=SevenSigns.getInstance();
    // Из-за отложенной записи в БД старые значения. В памяти уже есть один красный.
    static final Object[] OLD={"dawn",1,0,0,0,0,0};
    static Object[] row;
    static int engines=3;
    static <T> T stub(Class<T> type,InvocationHandler h) {
        return type.cast(Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{type},h));
    }
    static ResultSet rows(Object[] values) {
        return stub(ResultSet.class,(rs,f,a)->switch(f.getName()) {
            case "next" -> true;
            case "getString" -> values[(int)a[0]-1];
            case "getInt" -> ((Number)values[(int)a[0]-1]).intValue();
            case "getLong" -> ((Number)values[(int)a[0]-1]).longValue();
            case "close" -> null;
            default -> throw new AssertionError(f);
        });
    }
    static PreparedStatement sql(String q) {
        Object[] params=new Object[8];
        return stub(PreparedStatement.class,(ps,f,a)->switch(f.getName()) {
            case "setInt","setLong","setString" -> { params[(int)a[0]-1]=a[1]; yield null; }
            case "setQueryTimeout","close" -> null;
            case "executeQuery" -> {
                if (q.contains("information_schema")) yield rows(new Object[]{engines});
                assert q.contains("FOR UPDATE") && params[0].equals(77);
                yield rows(row);
            }
            case "executeUpdate" -> {
                if (q.contains("seven_signs_status")) {
                    assert q.contains("dawn_stone_score") && params[0].equals(320L);
                    assert params[1].equals(5) && params[2].equals(1);
                } else {
                    assert q.startsWith("UPDATE seven_signs SET") && params[7].equals(77);
                    row=Arrays.copyOf(params,7);
                }
                yield 1;
            }
            default -> throw new AssertionError(f);
        });
    }
    final Snapshot original;
    final PhantomSealBook book;
    Check(Action action) {
        row=OLD;
        S.period=action==Action.CONTRIBUTE ? 1 : 3;
        S.fault=0; S.owed=S.points=10; S.red=1; S.side=300;
        Visit v=new Visit(77,22,2,5,S.period,2,2,1,true);
        Balance b=new Balance(new PhantomSealStones(0,0,2),15,10,10);
        original=new Snapshot(v,new Totals(b,new PhantomSealStones(0,0,1),300),1000);
        Step step=original.preview(action);
        book=new PhantomSealBook(this,original,step,original.totals().after(step));
    }
    public Snapshot read() { return original; }
    public boolean fits(Step step) { return true; }
    public boolean post(Snapshot before,Step step,Totals after) { throw new AssertionError(); }
    public void uncertain(Step step,Exception ex) { throw new AssertionError(); }
    static PhantomSealBook write(Action action) throws Exception {
        var book=new Check(action).book;
        book.write(DatabaseFactory.con);
        return book;
    }
    static void retry() throws Exception {
        var delay=PhantomSealBook.class.getDeclaredField("_checkAt");
        delay.setAccessible(true);
        delay.setLong(null,0);
        assert PhantomSealBook.ready(S,0);
    }
    static void exactlyOnce(int others) {
        assert S.red==3 && S.owed==30 && S.points==30 && S.side==320+others;
        assert PhantomSealBook.ready(S,77) && PhantomSealBook.ready(S,0);
    }
    public static void main(String[] args) throws Exception {
        DatabaseFactory.con=stub(Connection.class,(con,f,a)->switch(f.getName()) {
            case "prepareStatement" -> sql((String)a[0]);
            case "close","rollback","setNetworkTimeout","setAutoCommit" -> null;
            default -> throw new AssertionError(f);
        });
        try {
            PhantomSealBook.ready(S,0);
            throw new AssertionError("нет монитора");
        } catch (IllegalStateException expected) {}
        synchronized (S) {
            engines=2;
            try {
                write(Action.CONTRIBUTE);
                throw new AssertionError("нет транзакций");
            } catch (SQLException expected) {}
            assert row==OLD;
            engines=3;
            assert write(Action.CONTRIBUTE).finish(true,false);
            exactlyOnce(0);
            for (boolean commit:new boolean[]{false,true}) {
                var book=write(Action.CONTRIBUTE);
                if (!commit) row=OLD;
                DatabaseFactory.down=true;
                assert !book.finish(false,true);
                assert PhantomSealBook.ready(S,88);
                assert !PhantomSealBook.ready(S,77) && !PhantomSealBook.ready(S,0);
                S.side+=25;
                DatabaseFactory.down=false;
                retry();
                if (commit) exactlyOnce(25);
                else assert S.red==1 && S.points==10 && S.owed==10 && S.side==325;
            }
            // Фиксация подтверждена, но учёт в памяти отклонён. Общая запись должна подождать.
            var book=write(Action.CONTRIBUTE);
            S.fault=1;
            assert !book.finish(true,false);
            assert !PhantomSealBook.ready(S,0);
            S.fault=0;
            retry();
            exactlyOnce(0);
            // Немедленная запись из Mobius упала уже после изменения полей. Второго начисления быть не может.
            for (var action:new Action[]{Action.CONTRIBUTE,Action.RECEIVE}) {
                book=write(action);
                S.fault=2;
                assert !book.finish(false,true);
                S.fault=0;
                retry();
                if (action==Action.CONTRIBUTE) exactlyOnce(0);
                else assert S.red==0 && S.owed==0 && S.points==10 && S.side==300;
            }
            assert write(Action.EXCHANGE).finish(true,false);
            assert row==OLD && S.red==1 && S.owed==10 && S.points==10;
        }
    }
}
""",
}
