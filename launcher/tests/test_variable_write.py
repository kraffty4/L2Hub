# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Сохранение персонажа не должно снять отметку до записи значения."""
import unittest

try:
    from .test_party_roles import ROOT, method, run_java
except ImportError:
    from test_party_roles import ROOT, method, run_java


PATCH = ROOT / "patches/ct26_highfive/0777-variable-write-lock.patch"


class VariableWriteTest(unittest.TestCase):
    def test_set_while_saving(self):
        patch = PATCH.read_text(encoding="utf-8").split("/AbstractVariables.java\n@@", 1)[1]
        text = "\n".join(line[1:] for line in patch.splitlines() if line.startswith(("+", " ")))
        types = "boolean byte short int long float double String Enum<?> Object".split()
        writes = "".join(method(text, f"public void set(String name, {kind} value)") for kind in types)
        writes += method(text, "public void set(String name, String value, boolean markAsChanged)")
        writes += method(text, "private void setTracked(")
        run_java(self, "Check", MODEL.replace("/*WRITES*/", writes))


MODEL = r"""
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.*;

class Check {
    static class StatSet {
        final Map<String,Object> values=new ConcurrentHashMap<>();
        public void set(String name,Object value) { if (value!=null) values.put(name,value); }
    }

    // Те же порядок и замок, что у trackChange и saveNowSync. Вместо JDBC — снимок строки.
    static class Vars extends StatSet {
        final ReentrantLock _saveLock=new ReentrantLock();
        final Set<String> dirty=new HashSet<>();
        final Map<String,Object> stored=new HashMap<>();
        CountDownLatch marked, saved;

        void trackChange(String name) {
            _saveLock.lock();
            try { dirty.add(name); } finally { _saveLock.unlock(); }
            if (marked!=null) {
                marked.countDown();
                // Старая версия допускает полное сохранение здесь, пока значение ещё старое.
                if (!_saveLock.isHeldByCurrentThread()) {
                    try { if (!saved.await(5,TimeUnit.SECONDS)) throw new AssertionError("saveNow"); }
                    catch(InterruptedException ex){throw new AssertionError(ex);}
                }
            }
        }

        void saveNow() {
            _saveLock.lock();
            try {
                for(String key:dirty) if(values.containsKey(key)) stored.put(key,values.get(key));
                dirty.clear();
            } finally { _saveLock.unlock(); }
        }

        /*WRITES*/
    }

    public static void main(String[] args) throws Exception {
        Vars v=new Vars();
        v.set("read","restored",false);
        assert v.dirty.isEmpty() && v.values.get("read").equals("restored");
        Object ref=new Object();
        v.set("b",true); v.set("n",(byte)2); v.set("s",(short)3); v.set("i",4); v.set("l",5L);
        v.set("f",6f); v.set("d",7d); v.set("e",TimeUnit.SECONDS); v.set("o",ref);
        v.set("t","value"); v.set("read","updated",true);
        v.saveNow();
        assert v.stored.equals(v.values)&&v.stored.size()==11;
        assert v.stored.get("n").equals((byte)2)&&v.stored.get("s").equals((short)3);
        assert v.stored.get("e")==TimeUnit.SECONDS&&v.stored.get("o")==ref;

        try(var pool=Executors.newFixedThreadPool(2)) {
            for(String name:List.of("pending","t")) {
                v.marked=new CountDownLatch(1); v.saved=new CountDownLatch(1);
                var writer=pool.submit(()->v.set(name,"due"));
                assert v.marked.await(5,TimeUnit.SECONDS);
                v.saveNow(); v.saved.countDown();
                writer.get(5,TimeUnit.SECONDS); v.saveNow();
                assert "due".equals(v.stored.get(name)) : name;
            }
            v.marked=null;
            int rounds=5000;
            var barrier=new CyclicBarrier(2);
            var saver=pool.submit(()->{
                for(int i=0;i<rounds;i++) {
                    barrier.await(5,TimeUnit.SECONDS); v.saveNow(); barrier.await(5,TimeUnit.SECONDS);
                }
                return null;
            });
            for(int i=0;i<rounds;i++) {
                barrier.await(5,TimeUnit.SECONDS);
                if(i%2==0) v.set("pending","event:"+i); else v.set("pending","event:"+i,true);
                barrier.await(5,TimeUnit.SECONDS);
                v.saveNow();
                assert ("event:"+i).equals(v.stored.get("pending")) : i;
            }
            saver.get(5,TimeUnit.SECONDS);
        }
    }
}
"""
