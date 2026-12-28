# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Плата нанятым орды: у каждой сделки один исход — после гибели, победы, осады, рестарта, потерянного ответа и отказа базы."""
import unittest
from tests.test_hunter_fishing import body, source, run_java


class HordePay(unittest.TestCase):
    def test_one_outcome(self):
        run_java(self, STAND + body(source("HordePay", "ct26_highfive")).replace("private static", "static"))

    def test_no_money_beside_the_till(self):
        """Орда сама адену не снимает и писем с деньгами не шлёт."""
        src = source("Horde", "ct26_highfive")
        for word in ("reduceAdena(", "addAdena(", "MailMessage", "hires"):
            self.assertNotIn(word, src)


STAND = """
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.sql.*;
class Check {
 static void pass(){PhantomHordePay._next=0;PhantomHordePay.tick(System.currentTimeMillis());}
 public static void main(String[] args) throws Exception {
  Player boss=new Player(1,1000),a=new Player(11,0),b=new Player(12,0);
  // Таблиц ещё нет: проход тихо уходит и больше не дёргается.
  pass();assert !PhantomHordePay._todo;
  assert PhantomHordePay.take(boss,a,100) && PhantomHordePay.take(boss,b,100) && boss.cash==800;
  PhantomHordePay._todo=true;pass();assert boss.cash==800 && PhantomEscrow.deals.size()==2; // дозор идёт — деньги лежат
  PhantomHordePay.end(11,true);PhantomHordePay.end(11,false);pass();assert a.cash==100 && boss.cash==800; // первый исход и последний
  PhantomHordePay.end(12,false);pass();pass();assert b.cash==0 && boss.cash==900 && PhantomEscrow.deals.isEmpty();
  // Тот же защитник нанят снова раньше, чем закрылась прошлая сделка.
  assert PhantomHordePay.take(boss,a,100);PhantomHordePay.end(11,true);
  assert PhantomHordePay.take(boss,a,100) && a.cash==200 && boss.cash==700;
  // Рестарт: в памяти пусто, открытое возвращается, и ровно один раз. Орда при этом может быть выключена.
  PhantomHordePay.WATCH.clear();PhantomHordePay._todo=true;pass();PhantomHordePay._todo=true;pass();assert boss.cash==800 && a.cash==200;
  // Взнос записан, а ответ базы потерян: наём не состоялся, проход возвращает.
  PhantomEscrow.lost=true;assert !PhantomHordePay.take(boss,b,100);PhantomEscrow.lost=false;assert boss.cash==700;pass();assert boss.cash==800;
  // База молчит: проход не забывает.
  assert PhantomHordePay.take(boss,b,100);PhantomHordePay.end(12,true);PhantomEscrow.down=true;pass();assert PhantomHordePay._todo && b.cash==0;
  PhantomEscrow.down=false;pass();assert b.cash==100 && boss.cash==700;
  assert boss.cash+a.cash+b.cash==1000;
  // Нанимателя нет в игре: деньги ждут, и проход к ним возвращается, даже если остальные сделки выключены.
  assert PhantomHordePay.take(boss,b,100);boss.away=true;PhantomHordePay.end(12,false);pass();assert boss.cash==600 && PhantomHordePay._todo;
  boss.away=false;pass();assert boss.cash==700 && !PhantomHordePay._todo;
  // База упала внутри нового найма, пока закрывалась прошлая сделка: её исход не забыт.
  assert PhantomHordePay.take(boss,b,100);PhantomHordePay.end(12,true);PhantomEscrow.down=true;
  try{PhantomHordePay.take(boss,a,100);assert false;}catch(SQLException expected){}
  assert PhantomHordePay._todo;PhantomEscrow.down=false;pass();assert b.cash==200 && boss.cash==600;
 }
}
class ThreadPool{static void execute(Runnable r){r.run();}}
class PhantomSpeech{static boolean en(){return false;}}
class Player{static Map<Integer,Player> all=new HashMap<>();int id;long cash;boolean away;Player(int i,long c){id=i;cash=c;all.put(i,this);}int getObjectId(){return id;}String getName(){return "p"+id;}}
record Share(int owner,String name,long amount){} record Deal(long id,int subject,String name,long total,int payer){} record Paid(boolean back,long amount){}
class PhantomEscrow{
 static final Object DESK=new Object();static boolean made,lost,down;static long next=1;static Map<Long,Deal> deals=new LinkedHashMap<>();static List<long[]> due=new ArrayList<>();
 interface Split{List<Share> of(Object con,long total);}
 static void check() throws SQLException{assert Thread.holdsLock(DESK);if(down)throw new SQLException("down");}
 static void voice(String k,Function<Paid,String> f){}static void warn(String s,Exception e){}static void tell(Object o){}
 static boolean supported(){return true;}static boolean exists() throws SQLException{check();return made;}static void create() throws SQLException{check();made=true;}
 static boolean hold(Player p,long n,String kind,int subject,String name,long until,long now){assert Thread.holdsLock(DESK) && p.cash>=n;p.cash-=n;long id=next++;deals.put(id,new Deal(id,subject,name,n,p.id));return !lost;}
 static List<Deal> open(String kind) throws SQLException{check();return List.copyOf(deals.values());}
 static long settle(long id,Split split,boolean close,long now) throws SQLException{check();Deal d=deals.remove(id);assert d!=null && close;
  if(split==null)due.add(new long[]{d.payer(),d.total()});else for(Share s:split.of(null,d.total()))due.add(new long[]{s.owner(),s.amount()});return d.total();}
 static List<Paid> payOut(long now) throws SQLException{check();due.removeIf(x->{Player p=Player.all.get((int)x[0]);if(p.away)return false;p.cash+=x[1];return true;});return List.of();}
 interface Work{void write(Connection con) throws SQLException;}
 /** Из запросов кассе орды нужен один: остались ли невыданные строки. */
 static void run(Work w) throws SQLException{check();w.write(null);}
 static PreparedStatement prepare(Connection con,String sql,Object... a){assert sql.contains("l2hub_escrow_due")&&a[0].equals("horde");
  final ResultSet rs=(ResultSet)java.lang.reflect.Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{ResultSet.class},(o,m,x)->m.getName().equals("next")?!due.isEmpty():null);
  return (PreparedStatement)java.lang.reflect.Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(o,m,x)->m.getName().equals("executeQuery")?rs:null);}
}
"""


if __name__ == "__main__":
    unittest.main()
