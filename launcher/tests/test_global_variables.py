# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Общий снимок High Five, точечные записи и защита от повторного сброса пешек."""
import unittest

try:
    from .test_party_roles import ROOT, body, method, plain, run_java
except ImportError:
    from test_party_roles import ROOT, body, method, plain, run_java


PATCH = ROOT / "patches/ct26_highfive/0778-global-variables.patch"


class GlobalVariablesTest(unittest.TestCase):
    def test_save_and_reset(self):
        patch, game = PATCH.read_text(encoding="utf8").split("\ndiff --git ", 1)
        text = "\n".join(line[1:] for line in patch.splitlines() if line.startswith(("+", " ")))
        methods = ("protected GlobalVariablesManager()", "public static boolean isReady()",
                   "private static Map<String, String> readAll()", "public synchronized boolean restoreMe()",
                   "public synchronized boolean storeMe()", "public static GlobalVariablesManager getInstance()")
        code = "".join(method(text, name) for name in methods)
        code = code.replace("Thread.sleep(5000)", "Thread.sleep(1)")
        hunters = body("PhantomHunterManager")
        reset = method(hunters, "private void reset()").split("final String names =", 1)[0]
        self.assertIn("if (!GlobalVariablesManager.isReady())", game)
        self.assertIn("System.exit(1)", game)
        run_java(self, "Check", MODEL.replace("/*GLOBAL*/", code)
                 .replace("/*PARTIAL*/", plain(body("PhantomGlobals")))
                 .replace("/*RESET*/", method(hunters, "private static boolean beginReset(") + reset))


MODEL = r"""
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.*;
import java.util.concurrent.locks.*;
import java.util.logging.*;
import java.sql.SQLException;

class Check {
    static final Logger LOGGER=Logger.getLogger("test");
    static final String RESET_VARIABLE="L2HubHuntersResetId";
    static final String SELECT_QUERY="select", INSERT_QUERY="insert", DELETE_QUERY="delete";
    static final Map<String,String> table=new ConcurrentHashMap<>();
    static volatile boolean failRead,failOnce,failMark,disconnect,pause;
    static volatile int saves,reads,rollbacks;
    static final CountDownLatch between=new CountDownLatch(1), resume=new CountDownLatch(1);

    static class DatabaseFactoryWait implements AutoCloseable {
        DatabaseFactoryWait(boolean fresh){} public void close(){}
    }
    static class DatabaseFactory {
        static Connection getConnection(){return new Connection();}
    }
    static class Connection implements AutoCloseable {
        Map<String,String> view=table;
        void setAutoCommit(boolean auto){if(!auto)view=new HashMap<>(table);}
        Statement createStatement(){return new Statement(this);}
        PreparedStatement prepareStatement(String query)throws SQLException{
            if(failMark)throw new SQLException("marker");
            return new PreparedStatement(this,query);
        }
        void commit(){table.clear(); table.putAll(view); saves++;}
        void rollback()throws SQLException{rollbacks++;}
        public void close(){}
    }
    static class Statement implements AutoCloseable {
        final Connection con;
        Statement(Connection con){this.con=con;}
        void setQueryTimeout(int seconds){}
        ResultSet executeQuery(String sql){return new ResultSet();}
        void execute(String sql)throws SQLException{
            assert sql.equals(DELETE_QUERY);
            con.view.clear();
            if(disconnect)throw new SQLException("disconnected");
            if(pause){
                between.countDown();
                try{if(!resume.await(5,TimeUnit.SECONDS))throw new AssertionError("timeout");}
                catch(InterruptedException e){throw new AssertionError(e);}
            }
        }
        public void close(){}
    }
    static class ResultSet implements AutoCloseable {
        final boolean fail=failRead||failOnce;
        final Iterator<Entry<String,String>> records;
        Entry<String,String> row;
        ResultSet(){
            reads++; failOnce=false;
            records=(fail?Map.of("partial","bad"):table).entrySet().iterator();
        }
        boolean next()throws SQLException{
            if(records.hasNext()){row=records.next();return true;}
            if(fail)throw new SQLException("incomplete read");
            return false;
        }
        String getString(String k){return k.equals("var")?row.getKey():row.getValue();}
        public void close(){}
    }
    static class PreparedStatement extends Statement {
        final String sql;
        final String[] data=new String[3];
        PreparedStatement(Connection con,String sql){super(con);this.sql=sql;}
        void setString(int i,String s){data[i]=s;}
        void addBatch(){con.view.put(data[1],data[2]);}
        void executeBatch(){}
        void execute(){
            if(sql.startsWith("DELETE"))con.view.remove(data[1]);
            else con.view.put(data[1],data[2]);
            saves++;
        }
    }

    static class GlobalVariablesManager {
        final Lock _saveLock=new ReentrantLock();
        final Map<String,Object> memory=new ConcurrentHashMap<>();
        final boolean _loaded;
        // Инициализируем экземпляры отдельно для двух сценариев старта.
        static class SingletonHolder {static GlobalVariablesManager INSTANCE;}
        Map<String,Object> getSet(){return memory;}
        boolean hasVariable(String key){return memory.containsKey(key);}
        String getString(String key,String fallback){return hasVariable(key)?memory.get(key).toString():fallback;}
        int getInt(String key,int fallback){return Integer.parseInt(getString(key,""+fallback));}
        void set(String key,Object value){memory.put(key,value);}
        void set(String key,String value,boolean mark){set(key,value);}
        void remove(String key){memory.remove(key);}
        /*GLOBAL*/
    }
    /*PARTIAL*/

    static class PhantomHuntersConfig {static int HUNTERS_RESET_ID;}
    int erased;
    /*RESET*/
        erased++;
    }
    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        var start=Map.of(RESET_VARIABLE,"4","seq","17","clock","3");
        table.putAll(start);
        failRead=true;
        var failed=GlobalVariablesManager.SingletonHolder.INSTANCE=new GlobalVariablesManager();
        assert reads==12&&!GlobalVariablesManager.isReady()&&failed.memory.isEmpty();
        assert !failed.storeMe()&&!PhantomGlobals.save("clock")&&saves==0&&table.equals(start);
        failRead=false; failOnce=true;
        var g=GlobalVariablesManager.SingletonHolder.INSTANCE=new GlobalVariablesManager();
        assert reads==14&&GlobalVariablesManager.isReady()&&g.memory.equals(start);
        disconnect=true; g.set("seq",18);
        assert !g.storeMe()&&rollbacks==1&&table.equals(start);
        var m=new Check();
        PhantomHuntersConfig.HUNTERS_RESET_ID=4; m.reset(); assert m.erased==0;
        disconnect=false;
        assert g.storeMe()&&table.get("seq").equals("18");
        pause=true;
        try(var pool=Executors.newFixedThreadPool(2)){
            var all=pool.submit(()->g.storeMe());
            assert between.await(5,TimeUnit.SECONDS)&&table.get("clock").equals("3");
            g.set("clock",4);
            var started=new CountDownLatch(1);
            var single=pool.submit(()->{started.countDown();return PhantomGlobals.save("clock");});
            assert started.await(5,TimeUnit.SECONDS);
            try{single.get(100,TimeUnit.MILLISECONDS);throw new AssertionError("partial overtook snapshot");}
            catch(TimeoutException expected){} finally{resume.countDown();}
            assert all.get(5,TimeUnit.SECONDS)&&single.get(5,TimeUnit.SECONDS);
            assert table.get("clock").equals("4");
        }
        PhantomHuntersConfig.HUNTERS_RESET_ID=5;
        failMark=true; m.reset(); assert m.erased==0&&g.getInt(RESET_VARIABLE,0)==4;
        failMark=false; m.reset(); m.reset(); assert m.erased==1&&table.get(RESET_VARIABLE).equals("5");
        g.remove(RESET_VARIABLE); assert PhantomGlobals.save(RESET_VARIABLE);
        m.reset(); assert m.erased==1&&table.get(RESET_VARIABLE).equals("5");
        g.remove(RESET_VARIABLE); assert PhantomGlobals.save(RESET_VARIABLE);
        PhantomHuntersConfig.HUNTERS_RESET_ID=1;
        failMark=true; m.reset(); assert m.erased==1&&!g.hasVariable(RESET_VARIABLE);
        failMark=false; m.reset(); m.reset(); assert m.erased==2&&table.get(RESET_VARIABLE).equals("1");
    }
}
"""
