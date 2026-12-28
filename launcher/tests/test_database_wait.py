# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""База легла — охотники ждут (docs/PHANTOMS.md, §4.185). Настоящий PhantomDatabase; пул HikariCP — MBean с тем же именем."""
import unittest

try:
    from .test_hunter_market_chat import run_java, source
    from .test_level_pact import body
except ImportError:
    from test_hunter_market_chat import run_java, source
    from test_level_pact import body


class DatabaseWaitTest(unittest.TestCase):
    def test_pool(self):
        run_java(self, CHECK + body(source("Database")).replace("final class PhantomDatabase", "class PhantomDatabase"))

    def test_tick(self):
        """Проверка — до первого решения тика и после каждого, кто думал долго; при лежащей базе дальше никого не спрашивают."""
        text = source("HunterManager")
        tick = text[text.index("\tprivate void tick()"):text.index("\tprivate void noteTick(")]
        gate = tick.index("if (_database.down(now))")
        self.assertLess(gate, tick.index("control(now);"))
        self.assertIn("return;", tick[gate:gate + 60])
        loop = tick[tick.index("for (Hunter hunter : _hunters.values())"):]
        self.assertLess(loop.index("(System.nanoTime() - last) > PhantomDatabase.SLOW"), loop.index("PhantomManager.getInstance().getPhantom("))
        # Очереди закрываются и тогда, когда тик оборван на середине.
        self.assertLess(loop.index("break;"), loop.index("SAVES.end();"))


CHECK = r"""
import java.lang.management.ManagementFactory;
import java.util.logging.*;
import javax.management.*;
class Check {
    public interface PoolMBean {int getTotalConnections();}
    public static class Pool implements PoolMBean {int n=10;public int getTotalConnections(){return n;}}
    public static void main(String[] args) throws Exception {
        final List<String> log=new ArrayList<>();
        final Logger logger=Logger.getLogger("PhantomDatabase");logger.setUseParentHandlers(false);
        logger.addHandler(new Handler(){public void publish(LogRecord r){log.add(r.getLevel()+" "+r.getMessage());}public void flush(){}public void close(){}});
        final PhantomDatabase base=new PhantomDatabase();
        // Пула не видно: чужая сборка, другой пул. Всё как раньше.
        assert !base.down(1000)&&log.isEmpty();
        final Pool pool=new Pool();
        ManagementFactory.getPlatformMBeanServer().registerMBean(new StandardMBean(pool,PoolMBean.class),new ObjectName("com.zaxxer.hikari:type=Pool (L2JMobiusPool)"));
        assert !base.down(2000)&&log.isEmpty();
        pool.n=0;for(int i=0;i<5;i++)assert base.down(10_000+i*1000);
        assert log.size()==1&&log.get(0).startsWith("WARNING"):log;
        pool.n=1;assert !base.down(52_000)&&!base.down(53_000);
        assert log.size()==2&&log.get(1).contains("after 42 s"):log;
        pool.n=0;assert base.down(60_000)&&log.size()==3;
    }
}
"""


if __name__ == "__main__":
    unittest.main()