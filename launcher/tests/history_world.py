# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мир-заглушка для истории мира: маленькая база в памяти со сбоями на любом шаге, часы и персонажи.

Код модуля берётся как есть, в своих пакетах: Java сама собирает дерево исходников вокруг запускаемого файла (JDK 22+).
"""
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = Path("java/org/l2jmobius/gameserver/managers/phantom")
PHANTOM = "org/l2jmobius/gameserver/managers/phantom/"
REAL = ("Files", "Archive", "Pot", "LegendModel", "Legends", "HeraldModel", "HeraldStory", "Herald", "TraditionModel", "Traditions")


def real(name, cid="core"):
    return (ROOT / "phantoms" / cid / JAVA / f"Phantom{name}.java").read_text(encoding="utf-8")


def run_world(test, check, broken=(), own=(), stubs=""):
    """check — тело main. broken — намеренные поломки: (класс без Phantom, было, стало); без них проверка обязана пройти.
    own — классы слоя High Five, stubs — заглушки к ним."""
    roots = list((ROOT / "runtime").glob("jdk-*"))
    if os.environ.get("JAVA_HOME"):
        roots.insert(0, Path(os.environ["JAVA_HOME"]))
    exe = "java.exe" if os.name == "nt" else "java"
    java = next((root / "bin" / exe for root in roots if (root / "bin" / exe).is_file()), None)
    if java is None:
        test.skipTest("Нужен JDK 22+ в runtime или JAVA_HOME")
    files = {}
    for part in re.split(r"(?m)^//// ", STUBS + stubs)[1:]:
        name, text = part.split("\n", 1)
        files[name.strip()] = text
    sources = {name: real(name) for name in REAL} | {name: real(name, "ct26_highfive") for name in ("TownLedger", *own)}
    for name, old, new in broken:
        test.assertIn(old, sources[name])
        sources[name] = sources[name].replace(old, new)
    for name, text in sources.items():
        text = text.replace("System.currentTimeMillis()", "org.l2jmobius.Clock.now()").replace("LocalDate.now(zone())", "org.l2jmobius.Clock.today()")
        # Перезапуск сервера — новый экземпляр вместо старого.
        text = text.replace(f"private Phantom{name}()", f"Phantom{name}()").replace("private static class SingletonHolder", "static class SingletonHolder")
        text = text.replace(f"protected static final Phantom{name} INSTANCE", f"static Phantom{name} INSTANCE")
        files[PHANTOM + f"Phantom{name}.java"] = text.replace("RETRY = 30;", "RETRY = 0;")
    files[PHANTOM + "Check.java"] = HEAD + check + "\n}\n"
    # Герой хозяина под ИИ (раздел 4.250) в этих стендах не участвует.
    files.setdefault(PHANTOM + "PhantomGuests.java", "package org.l2jmobius.gameserver.managers.phantom;\npublic final class PhantomGuests{public static boolean is(Object p){return false;}"
                     "public static boolean named(String n){return false;}public static boolean watched(Object p){return false;}static boolean keeps(Object p,Object i){return false;}}\n")
    with tempfile.TemporaryDirectory() as tmp:
        for name, text in files.items():
            path = Path(tmp) / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        (Path(tmp) / "log").mkdir()
        result = subprocess.run([str(java), "-ea", "-Duser.timezone=America/Halifax", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", PHANTOM + "Check.java"],
                                cwd=tmp, timeout=240, encoding="utf-8", errors="replace", capture_output=True)
    return result


HEAD = r"""package org.l2jmobius.gameserver.managers.phantom;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.logging.*;
import org.l2jmobius.Clock;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.database.Crash;
import org.l2jmobius.gameserver.config.custom.*;
import org.l2jmobius.gameserver.data.sql.*;
import org.l2jmobius.gameserver.entity.*;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.olympiad.Hero;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Note;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldStory.Story;

class Check {
    static final long MIN=60000,DAY=86400000;
    static void quiet(){Logger.getLogger("").setLevel(Level.OFF);}
    /** Дождаться потока архива. */
    static void sync(){
        try{
            PhantomArchive.run("tables",1,()->{});
            for(int i=0;i<3;i++){final var done=new java.util.concurrent.CountDownLatch(1);PhantomArchive.plain("sync",1,done::countDown);assert done.await(20,java.util.concurrent.TimeUnit.SECONDS):"archive is stuck";}
        }catch(InterruptedException e){throw new AssertionError(e);}
    }
    static List<Player> world(int count,long adena){
        World.clear();DatabaseFactory.wipe();
        final List<Player> all=new ArrayList<>();
        for(int i=1;i<=count;i++){final Player p=new Player(i,"Bot"+(char)('A'+i-1),adena);World.put(p);all.add(p);}
        return all;
    }
    static long bags(){return DatabaseFactory.sum("items","count",null,null);}
    static long pots(){return DatabaseFactory.has("l2hub_pot")?DatabaseFactory.sum("l2hub_pot","amount",null,null)-DatabaseFactory.sum("l2hub_pot","amount","state","DONE"):0;}
"""

STUBS = r"""
//// org/l2jmobius/Clock.java
package org.l2jmobius;
import java.time.*;
public class Clock {
    public static volatile long now=ZonedDateTime.of(2026,12,7,12,0,0,0,ZoneId.systemDefault()).toInstant().toEpochMilli();
    public static long now(){return now;}
    public static LocalDate today(){return Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate();}
}
//// org/l2jmobius/commons/database/Crash.java
package org.l2jmobius.commons.database;
/** Падение сервера: код модуля его не ловит. */
public class Crash extends Error {}
//// org/l2jmobius/commons/database/DatabaseFactoryWait.java
package org.l2jmobius.commons.database;
public class DatabaseFactoryWait implements AutoCloseable {public DatabaseFactoryWait(){}public DatabaseFactoryWait(boolean fresh){}public void close(){}}
//// org/l2jmobius/commons/database/DatabaseFactory.java
package org.l2jmobius.commons.database;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import java.util.regex.*;
/** Кусочек SQL, которым пользуется модуль: столбцы, их ширина, уникальные ключи, транзакции. Сбой ставится на любой запрос или COMMIT. */
public class DatabaseFactory {
    static class Table {
        final Map<String,Integer> cols=new LinkedHashMap<>();final List<List<String>> unique=new ArrayList<>();String auto;long next=1;
        List<Map<String,Object>> rows=new ArrayList<>();
        Table copy(){final Table t=new Table();t.cols.putAll(cols);t.unique.addAll(unique);t.auto=auto;t.next=next;for(var r:rows)t.rows.add(new LinkedHashMap<>(r));return t;}
    }
    static Map<String,Table> db=new HashMap<>();
    /** Шаг, на котором сломать (с 1), 0 — не ломать; after — запрос уже выполнен; crash — сервер упал. */
    public static int failAt,again;static int more;public static boolean after,crash,down;public static volatile boolean lost;public static int steps;
    public static final Set<String> updated=new HashSet<>();
    public static synchronized void fault(int at,boolean late,boolean fatal){failAt=at;after=late;crash=fatal;steps=0;again=0;more=0;}
    public static synchronized void wipe(){db.values().forEach(t->{t.rows.clear();t.next=1;});table("items");}
    static Table table(String name){
        if(name.equals("items")&&!db.containsKey(name)){final Table t=new Table();for(String c:List.of("object_id","owner_id","item_id","count","loc"))t.cols.put(c,99);t.unique.add(List.of("object_id"));db.put(name,t);}
        return db.get(name);
    }
    public static synchronized void item(int owner,long count){final var r=new LinkedHashMap<String,Object>();r.put("object_id",owner+1000L);r.put("owner_id",(long)owner);r.put("item_id",57L);r.put("count",count);r.put("loc","INVENTORY");table("items").rows.add(r);}
    public static synchronized long bag(int owner){return table("items").rows.stream().filter(r->r.get("owner_id").equals((long)owner)).mapToLong(r->(Long)r.get("count")).sum();}
    public static synchronized boolean has(String name){return db.containsKey(name);}
    public static synchronized List<Map<String,Object>> rows(String name){return db.containsKey(name)?db.get(name).copy().rows:List.of();}
    public static synchronized long sum(String name,String col,String by,String value){return rows(name).stream().filter(r->by==null||value.equals(r.get(by))).mapToLong(r->(Long)r.get(col)).sum();}
    static void step(boolean done)throws SQLException{
        if(!done){if(down)throw new SQLException("down");steps++;if(more>0){more--;throw new SQLException("fault again");}}
        if(failAt>0&&steps==failAt&&done==after){failAt=0;more=again;if(crash){down=true;throw new Crash();}throw new SQLException("fault");}
    }
    static <T> T proxy(Class<T> type,Call call){return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->call.run(m.getName(),a)));}
    interface Call {Object run(String name,Object[] a)throws SQLException;}
    @SuppressWarnings("unchecked")
    public static Connection getConnection(){
        // Как у Mobius: «нет соединения» приходит не SQLException.
        if(lost)throw new RuntimeException("Unable to obtain a database connection.",new SQLException("lost"));
        final Map<String,Table>[] view=new Map[1];
        return proxy(Connection.class,(m,a)->{synchronized(DatabaseFactory.class){switch(m){
            case "setAutoCommit":if(!(Boolean)a[0]){view[0]=new HashMap<>();db.forEach((k,t)->view[0].put(k,t.copy()));}return null;
            case "commit":step(false);db=view[0];step(true);return null;
            case "rollback":view[0]=null;return null;
            case "prepareStatement":return prepare((String)a[0],view);
            default:return null;
        }}});
    }
    @SuppressWarnings("unchecked")
    static PreparedStatement prepare(String sql,Map<String,Table>[] view){
        final List<Object> args=new ArrayList<>();
        return proxy(PreparedStatement.class,(m,a)->{synchronized(DatabaseFactory.class){
            if(m.startsWith("set")&&a.length==2){while(args.size()<(int)a[0])args.add(null);args.set((int)a[0]-1,a[1] instanceof Number n?(Object)n.longValue():a[1]);return null;}
            if(m.equals("executeUpdate")||m.equals("executeQuery")){
                step(false);final Map<String,Table> on=view[0]!=null?view[0]:db;
                final Object out=new Query(sql,args,on).run();step(true);
                return out instanceof Integer?out:results((List<Map<String,Object>>)out);
            }
            return null;
        }});
    }
    static ResultSet results(List<Map<String,Object>> rows){
        final int[] at={-1};
        return proxy(ResultSet.class,(m,a)->{
            if(m.equals("next"))return ++at[0]<rows.size();
            if(!m.startsWith("get"))return null;
            final var row=rows.get(at[0]);
            if(a[0] instanceof String s&&!row.containsKey(s))throw new SQLException("no column "+s);
            final Object v=a[0] instanceof String s?row.get(s):new ArrayList<>(row.values()).get((int)a[0]-1);
            return switch(m){case "getInt"->v==null?0:Math.toIntExact((Long)v);case "getLong"->v==null?0L:(Long)v;default->v==null?null:String.valueOf(v);};
        });
    }
    interface Ex {Object of(Map<String,Object> row,List<Map<String,Object>> group,Map<String,Object> fresh);}
    record Out(Ex ex,String name){}
    static class Query {
        final List<String> t=new ArrayList<>();final List<Object> args;final Map<String,Table> on;int i,arg;boolean grouped;
        Query(String sql,List<Object> args,Map<String,Table> on)throws SQLException{
            this.args=args;this.on=on;final Matcher m=Pattern.compile("\\s*('[^']*'|[A-Za-z_][A-Za-z_0-9.]*|\\d+|<>|<=|>=|[(),=<>*+?])").matcher(sql);int end=0;
            while(m.find()&&m.start()==end){t.add(m.group(1));end=m.end();}
            if(!sql.substring(end).isBlank())throw new SQLException("SQL: "+sql.substring(end));
        }
        boolean is(String w){return i<t.size()&&t.get(i).equalsIgnoreCase(w);}
        boolean eat(String w){if(is(w)){i++;return true;}return false;}
        void need(String w)throws SQLException{if(!eat(w))throw new SQLException("SQL: ждали "+w+" в "+t+" на "+i);}
        Table at(String name)throws SQLException{if(name.equals("items"))table("items");final Table x=on.get(name);if(x==null)throw new SQLException("no table "+name);return x;}
        Object run()throws SQLException{
            final String w=t.get(i).toUpperCase();
            if(w.equals("CREATE"))return create();
            if(w.equals("ALTER"))return alter();
            if(w.equals("SELECT"))return select();
            if(w.equals("INSERT")||w.equals("REPLACE"))return insert();
            if(w.equals("UPDATE")){
                i++;final String name=t.get(i++);final Table x=at(name);updated.add(name);need("SET");final Map<String,Ex> set=sets(x);final Ex where=eat("WHERE")?or():null;int n=0;
                for(var r:x.rows)if(where==null||yes(where.of(r,null,null))){for(var e:set.entrySet()){final Object v=e.getValue().of(r,null,null);fits(x,e.getKey(),v);r.put(e.getKey(),v);}n++;}
                end();return n;
            }
            need("DELETE");need("FROM");final Table x=at(t.get(i++));final Ex where=eat("WHERE")?or():null;end();final int n=x.rows.size();x.rows.removeIf(r->where==null||yes(where.of(r,null,null)));return n-x.rows.size();
        }
        void end()throws SQLException{if(i!=t.size())throw new SQLException("SQL: хвост "+t.subList(i,t.size()));}
        Map<String,Ex> sets(Table x)throws SQLException{final Map<String,Ex> out=new LinkedHashMap<>();do{final String c=t.get(i++);if(!x.cols.containsKey(c))throw new SQLException("no column "+c);need("=");out.put(c,sum());}while(eat(","));return out;}
        static void fits(Table x,String col,Object v)throws SQLException{if(v==null)throw new SQLException(col+" is null");if(v instanceof String s&&s.length()>x.cols.get(col))throw new SQLException("Data too long: "+col+" "+s.length());if(!col.equals("loc")&&v instanceof String!=(x.cols.get(col)!=99))throw new SQLException("type of "+col+": "+v);}
        Object create()throws SQLException{
            i+=5;final String name=t.get(i++);if(on.containsKey(name))return 0;final Table x=new Table();need("(");
            do{
                if(eat("PRIMARY")||is("UNIQUE")||is("KEY")){final boolean plain=is("KEY")&&!t.get(i-1).equalsIgnoreCase("PRIMARY");eat("UNIQUE");need("KEY");if(!is("("))i++;need("(");final List<String> key=new ArrayList<>();do key.add(t.get(i++));while(eat(","));need(")");if(!plain)x.unique.add(key);continue;}
                final String col=t.get(i++),type=t.get(i++).toUpperCase();int max=99;
                if(type.equals("VARCHAR")){need("(");max=Integer.parseInt(t.get(i++));max=max==99?98:max;need(")");}else if(type.equals("TEXT"))max=65535/4;
                x.cols.put(col,max);
                while(!is(",")&&!is(")")){if(eat("AUTO_INCREMENT"))x.auto=col;else if(eat("PRIMARY")){need("KEY");x.unique.add(List.of(col));}else if(eat("UNIQUE"))x.unique.add(List.of(col));else i++;}
            }while(eat(","));
            need(")");on.put(name,x);if(on!=db)db.put(name,x);return 0;
        }
        Object alter()throws SQLException{
            i+=2;final Table x=at(t.get(i++));
            do{
                need("ADD");need("COLUMN");need("IF");need("NOT");need("EXISTS");final String col=t.get(i++),type=t.get(i++).toUpperCase();int max=99;
                if(type.equals("VARCHAR")){need("(");max=Integer.parseInt(t.get(i++));need(")");}
                need("NOT");need("NULL");need("DEFAULT");final Object value=prim().of(null,null,null);
                if(!x.cols.containsKey(col)){x.cols.put(col,max);for(var r:x.rows)r.put(col,value);}
            }while(eat(","));
            end();return 0;
        }
        Object insert()throws SQLException{
            final boolean replace=t.get(i++).equalsIgnoreCase("REPLACE"),ignore=eat("IGNORE");need("INTO");final Table x=at(t.get(i++));need("(");
            final List<String> cols=new ArrayList<>();do cols.add(t.get(i++));while(eat(","));need(")");need("VALUES");need("(");
            final Map<String,Object> row=new LinkedHashMap<>();for(String c:x.cols.keySet())row.put(c,null);
            for(int n=0;n<cols.size();n++){if(n>0)need(",");if(!x.cols.containsKey(cols.get(n)))throw new SQLException("no column "+cols.get(n));row.put(cols.get(n),sum().of(null,null,null));}
            need(")");if(x.auto!=null&&row.get(x.auto)==null)row.put(x.auto,x.next);
            for(var e:row.entrySet())fits(x,e.getKey(),e.getValue());
            final List<Map<String,Object>> same=x.rows.stream().filter(r->x.unique.stream().anyMatch(k->k.stream().allMatch(c->r.get(c).equals(row.get(c))))).toList();
            if(eat("ON")){need("DUPLICATE");need("KEY");need("UPDATE");final var set=sets(x);end();if(!same.isEmpty()){for(var e:set.entrySet())same.get(0).put(e.getKey(),e.getValue().of(same.get(0),null,row));return 2;}}
            else end();
            if(!same.isEmpty()){if(ignore)return 0;if(!replace)throw new SQLException("Duplicate");x.rows.removeAll(same);}
            if(x.auto!=null)x.next=Math.max(x.next,(Long)row.get(x.auto)+1);
            x.rows.add(row);return 1;
        }
        List<Map<String,Object>> source()throws SQLException{
            if(eat("(")){final List<Map<String,Object>> out=new ArrayList<>(select());while(eat("UNION"))for(var r:select())if(!out.contains(r))out.add(r);need(")");i++;return out;}
            final String name=t.get(i++);
            if(name.equals("information_schema.tables"))return on.keySet().stream().map(k->{final Map<String,Object> r=new HashMap<>();r.put("table_name",k);r.put("table_schema","db");return r;}).toList();
            return at(name).rows;
        }
        List<Map<String,Object>> select()throws SQLException{
            need("SELECT");final boolean distinct=eat("DISTINCT"),outer=grouped;grouped=false;final List<Out> outs=new ArrayList<>();boolean all=false;
            do{if(eat("*")){all=true;continue;}final int from=i;final Ex e=or();String name=String.join("",t.subList(from,i));if(!is(",")&&!is("FROM"))name=t.get(i++);outs.add(new Out(e,name));}while(eat(","));
            need("FROM");final List<Map<String,Object>> src=source();final Ex where=eat("WHERE")?or():null;
            List<List<Map<String,Object>>> groups=new ArrayList<>();final List<Map<String,Object>> hit=src.stream().filter(r->where==null||yes(where.of(r,null,null))).toList();
            if(eat("GROUP")){need("BY");final String c=t.get(i++);final Map<Object,List<Map<String,Object>>> by=new LinkedHashMap<>();for(var r:hit)by.computeIfAbsent(r.get(c),k->new ArrayList<>()).add(r);groups.addAll(by.values());}
            else if(grouped)groups.add(hit);else for(var r:hit)groups.add(List.of(r));
            final List<Object[]> rows=new ArrayList<>();
            for(var g:groups){final Map<String,Object> first=g.isEmpty()?Map.of():g.get(0),out=new LinkedHashMap<>();if(all)out.putAll(first);for(Out o:outs)out.put(o.name(),o.ex().of(first,g,null));final Map<String,Object> both=new HashMap<>(first);both.putAll(out);rows.add(new Object[]{out,both});}
            if(eat("ORDER")){need("BY");Comparator<Object[]> cmp=null;do{final Ex e=or();Comparator<Object[]> c=Comparator.comparing(r->key(e.of(map(r[1]),null,null)));if(eat("DESC"))c=c.reversed();cmp=cmp==null?c:cmp.thenComparing(c);}while(eat(","));rows.sort(cmp);}
            int limit=Integer.MAX_VALUE;if(eat("LIMIT"))limit=Integer.parseInt(t.get(i++));if(eat("FOR")){i++;if(eat("WAIT"))i++;}
            if(!is("UNION")&&!is(")"))end();grouped=outer;
            final List<Map<String,Object>> out=new ArrayList<>();for(Object[] r:rows)if(out.size()<limit&&(!distinct||!out.contains(r[0])))out.add(map(r[0]));return out;
        }
        @SuppressWarnings("unchecked") static Map<String,Object> map(Object o){return (Map<String,Object>)o;}
        @SuppressWarnings("unchecked") static Comparable<Object> key(Object o){return (Comparable<Object>)(o instanceof Boolean b?(Object)(b?1L:0L):o);}
        static boolean yes(Object o){return Boolean.TRUE.equals(o);}
        Ex or()throws SQLException{Ex l=and();while(eat("OR")){final Ex a=l,b=and();l=(r,g,f)->yes(a.of(r,g,f))|yes(b.of(r,g,f));}return l;}
        Ex and()throws SQLException{Ex l=cmp();while(eat("AND")){final Ex a=l,b=cmp();l=(r,g,f)->yes(a.of(r,g,f))&yes(b.of(r,g,f));}return l;}
        Ex cmp()throws SQLException{
            final Ex a=sum();
            if(eat("BETWEEN")){final Ex lo=sum();need("AND");final Ex hi=sum();return (r,g,f)->((Long)a.of(r,g,f))>=(Long)lo.of(r,g,f)&&((Long)a.of(r,g,f))<=(Long)hi.of(r,g,f);}
            for(String op:List.of("<=",">=","<>","=","<",">"))if(eat(op)){final Ex b=sum();return (r,g,f)->{final int c=key(a.of(r,g,f)).compareTo(b.of(r,g,f));return switch(op){case "="->c==0;case "<>"->c!=0;case "<"->c<0;case ">"->c>0;case "<="->c<=0;default->c>=0;};};}
            return a;
        }
        Ex sum()throws SQLException{Ex l=prim();while(eat("+")){final Ex a=l,b=prim();l=(r,g,f)->(Long)a.of(r,g,f)+(Long)b.of(r,g,f);}return l;}
        Ex prim()throws SQLException{
            final String w=t.get(i++);
            if(w.equals("?")){final Object v=args.get(arg++);return (r,g,f)->v;}
            if(w.equals("(")){final Ex e=or();need(")");return e;}
            if(w.startsWith("'")){final String v=w.substring(1,w.length()-1);return (r,g,f)->v;}
            if(Character.isDigit(w.charAt(0))){final Long v=Long.valueOf(w);return (r,g,f)->v;}
            if(!eat("(")){return (r,g,f)->{if(!r.containsKey(w))throw new IllegalArgumentException("no column "+w);return r.get(w);};}
            switch(w.toUpperCase()){
                case "DATABASE":need(")");return (r,g,f)->"db";
                case "VALUES":{final String c=t.get(i++);need(")");return (r,g,f)->f.get(c);}
                case "COUNT":need("*");need(")");grouped=true;return (r,g,f)->(long)g.size();
                case "COALESCE":{final Ex a=sum();need(",");final Ex b=sum();need(")");return (r,g,f)->{final Object v=a.of(r,g,f);return v==null?b.of(r,g,f):v;};}
                case "MAX":{final Ex a=sum();need(")");grouped=true;return (r,g,f)->g.stream().map(x->a.of(x,null,null)).max((x,y)->key(x).compareTo(y)).orElse(null);}
                case "SUM":{final Ex a=sum();need(")");grouped=true;return (r,g,f)->g.isEmpty()?null:(Object)g.stream().mapToLong(x->(Long)a.of(x,null,null)).sum();}
                default:throw new SQLException("function "+w);
            }
        }
    }
}
//// org/l2jmobius/commons/util/Rnd.java
package org.l2jmobius.commons.util;
public class Rnd {public static java.util.Random random=new java.util.Random(7);public static int get(int n){return random.nextInt(n);}public static int get(int a,int b){return a+random.nextInt(b-a+1);}}
//// org/l2jmobius/gameserver/config/custom/L2HubWorldConfig.java
package org.l2jmobius.gameserver.config.custom;
public class L2HubWorldConfig {public static String LANGUAGE="ru";}
//// org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java
package org.l2jmobius.gameserver.config.custom;
public class PhantomHuntersConfig {
    public static boolean HUNTER_LEGENDS=true,HUNTER_HERALD=true,HUNTER_TRADITIONS=true,HUNTER_BOARD_TABS,HUNTER_CLAN_TOP;
    public static int HUNTER_LEGEND_RUMOR_DAYS=7,HUNTER_HERALD_DAYS=365,HUNTER_TRADITIONS_MAX=4,HUNTER_TRADITION_BUDGET=5;
    public static void disableTownDeals(){}
}
//// org/l2jmobius/gameserver/data/xml/MapRegionData.java
package org.l2jmobius.gameserver.data.xml;
public class MapRegionData {public static MapRegionData getInstance(){return new MapRegionData();}public String getClosestTownName(Object at){return "Giran";}}
//// org/l2jmobius/gameserver/data/xml/ItemData.java
package org.l2jmobius.gameserver.data.xml;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
public class ItemData {public static ItemData getInstance(){return new ItemData();}public ItemTemplate getTemplate(int id){return new ItemTemplate(id);}}
//// org/l2jmobius/gameserver/data/xml/ExperienceData.java
package org.l2jmobius.gameserver.data.xml;
public class ExperienceData {public static ExperienceData getInstance(){return new ExperienceData();}public int getMaxLevel(){return 86;}public long getExpForLevel(int level){return level*1000L;}}
//// org/l2jmobius/gameserver/data/sql/CharInfoTable.java
package org.l2jmobius.gameserver.data.sql;
import java.util.*;
public class CharInfoTable {
    public static final Map<Integer,String> NAMES=new HashMap<>();
    public static CharInfoTable getInstance(){return new CharInfoTable();}
    public String getNameById(int id){return NAMES.get(id);}
    public int getIdByName(String name){return NAMES.entrySet().stream().filter(e->e.getValue().equals(name)).map(Map.Entry::getKey).findFirst().orElse(-1);}
}
//// org/l2jmobius/gameserver/data/sql/ClanTable.java
package org.l2jmobius.gameserver.data.sql;
import java.util.*;
import org.l2jmobius.gameserver.entity.clan.Clan;
public class ClanTable {
    public static final Map<Integer,Clan> CLANS=new HashMap<>();
    public static ClanTable getInstance(){return new ClanTable();}
    public Clan getClan(int id){return CLANS.get(id);}
    public Clan getClanByName(String name){return CLANS.values().stream().filter(c->c.getName().equals(name)).findFirst().orElse(null);}
}
//// org/l2jmobius/gameserver/entity/clan/Clan.java
package org.l2jmobius.gameserver.entity.clan;
public class Clan {final int id;public String name;public Clan(int i,String n){id=i;name=n;}public int getLevel(){return 4;}public String getLeaderName(){return "Boss";}public int getId(){return id;}public String getName(){return name;}}
//// org/l2jmobius/gameserver/entity/WorldObject.java
package org.l2jmobius.gameserver.entity;
public class WorldObject {public String getName(){return "Antharas";}}
//// org/l2jmobius/gameserver/entity/Location.java
package org.l2jmobius.gameserver.entity;
public class Location {final int x,y,z;public Location(int a,int b,int c){x=a;y=b;z=c;}public int getX(){return x;}public int getY(){return y;}public int getZ(){return z;}}
//// org/l2jmobius/gameserver/entity/World.java
package org.l2jmobius.gameserver.entity;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.entity.actor.Player;
public class World {
    static final Map<Integer,Player> ALL=new ConcurrentHashMap<>();
    public static void clear(){ALL.clear();CharInfoTable.NAMES.clear();}
    public static void put(Player p){ALL.put(p.getObjectId(),p);CharInfoTable.NAMES.put(p.getObjectId(),p.getName());}
    public static void drop(Player p){ALL.remove(p.getObjectId());}
    public static List<Player> list(){return new ArrayList<>(ALL.values());}
    public static Collection<Player> getPlayers(){return ALL.values();}
    public static Player getPlayer(int id){return ALL.get(id);}
    public static Player getPlayer(String name){return ALL.values().stream().filter(p->p.getName().equals(name)).findFirst().orElse(null);}
    public static void addObject(Object o){throw new AssertionError();}
    public static <T> List<T> getVisibleObjectsInRange(WorldObject at,Class<T> type,int range){return ALL.values().stream().filter(p->p!=at).map(type::cast).toList();}
}
//// org/l2jmobius/gameserver/entity/actor/Npc.java
package org.l2jmobius.gameserver.entity.actor;
public class Npc extends org.l2jmobius.gameserver.entity.WorldObject {}
//// org/l2jmobius/gameserver/entity/actor/Player.java
package org.l2jmobius.gameserver.entity.actor;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
public class Player extends org.l2jmobius.gameserver.entity.WorldObject {
    public void sendInventoryUpdate(org.l2jmobius.gameserver.network.serverpackets.InventoryUpdate u){}
    final int id;final String name;public Inventory inv;public long exp=40_000;public int x,y;public boolean shop,dead,combat,party,town=true;
    public boolean teleported,ran;
    /** Кошелёк — из базы, как при входе. */
    public Player(int i,String n){id=i;name=n;inv=new Inventory(new Item(i+1000,DatabaseFactory.bag(i)));}
    public Player(int i,String n,long adena){id=i;name=n;DatabaseFactory.item(i,adena);inv=new Inventory(new Item(i+1000,adena));}
    public int getObjectId(){return id;}public String getName(){return name;}public Inventory getInventory(){return inv;}
    public long getAdena(){return inv.cash.count;}public long getExp(){return exp;}public int getLevel(){return (int)(exp/1000);}
    public int getX(){return x;}public int getY(){return y;}public int getZ(){return 0;}
    public int getInstanceId(){return 0;}
    public double calculateDistance2D(Location l){return Math.hypot(x-l.getX(),y-l.getY());}
    public boolean isOnline(){return true;}public boolean isDead(){return dead;}public boolean isInCombat(){return combat;}public int pvp;public org.l2jmobius.gameserver.entity.WorldObject target;public int getPvpFlag(){return pvp;}public org.l2jmobius.gameserver.entity.WorldObject getTarget(){return target;}public boolean isInParty(){return party;}public Object getParty(){return party?this:null;}
    public boolean isInStoreMode(){return shop;}public Object getActiveTradeList(){return null;}public boolean isTeleporting(){return false;}public boolean isInDuel(){return false;}
    public boolean isAutoPlaying(){return false;}public boolean isSitting(){return false;}public void standUp(){}public boolean isMoving(){return false;}public void setRunning(){}
    public Player getAI(){return this;}public void setIntentionActive(){}
    public void teleToLocation(Location l,boolean r){x=l.getX();y=l.getY();teleported=true;}
    public Player getAppearance(){return this;}public boolean isFemale(){return id%2==0;}
    public boolean destroyItem(ItemProcessType t,Item i,Player p,boolean b){throw new AssertionError();}
    public boolean destroyItem(ItemProcessType t,Item i,int n,Npc p,boolean b){throw new AssertionError();}
    public boolean destroyItem(ItemProcessType t,Item i,long n,Player p,boolean b){throw new AssertionError();}
    public void broadcastUserInfo(){}
    public static class Variables {final java.util.Map<String,Integer> all=new java.util.HashMap<>();public int getInt(String k,int d){return all.getOrDefault(k,d);}public void set(String k,int v){all.put(k,v);}}
    public final Variables vars=new Variables();public final java.util.List<String> got=new java.util.ArrayList<>();public org.l2jmobius.gameserver.entity.clan.Clan clan;
    public int getKarma(){return 0;}public boolean isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId z){return true;}public boolean isCastingNow(){return false;}public boolean isCastingSimultaneouslyNow(){return false;}public boolean isInOlympiadMode(){return false;}public boolean isAlikeDead(){return dead;}public boolean isOnEvent(){return false;}
    public Object client;public int packets;public org.l2jmobius.gameserver.network.GameClient getClient(){return (org.l2jmobius.gameserver.network.GameClient)client;}public void sendPacket(Object p){packets++;}
    public Variables getVariables(){return vars;}public void sendMessage(String t){got.add(t);}public org.l2jmobius.gameserver.entity.clan.Clan getClan(){return clan;}
}
//// org/l2jmobius/gameserver/entity/item/ItemTemplate.java
package org.l2jmobius.gameserver.entity.item;
public class ItemTemplate {final int id;public ItemTemplate(int i){id=i;}public String getName(){return id==57?"Adena":"Item"+id;}public int getTime(){return -1;}public int getDuration(){return -1;}public boolean isStackable(){return true;}public int getDefaultEnchantLevel(){return 0;}}
//// org/l2jmobius/gameserver/entity/item/enums/ItemProcessType.java
package org.l2jmobius.gameserver.entity.item.enums;
public enum ItemProcessType {BUY,SELL,FEE,REWARD,TRANSFER}
//// org/l2jmobius/gameserver/entity/item/instance/Item.java
package org.l2jmobius.gameserver.entity.item.instance;
import org.l2jmobius.gameserver.mechanics.options.Augmentation;
public class Item {
    final int object;public long count;public Item(int o,long c){object=o;count=c;}
    public int getObjectId(){return object;}public int getId(){return 57;}public long getCount(){return count;}
    public boolean isEquipped(){return false;}public boolean isStackable(){return true;}public boolean isAugmented(){return false;}public int getLocationSlot(){return 0;}
    public boolean setAugmentation(Augmentation a){return false;}public static Item restoreFromDb(int owner,java.sql.ResultSet rs){throw new AssertionError();}
}
//// org/l2jmobius/gameserver/entity/itemcontainer/Inventory.java
package org.l2jmobius.gameserver.entity.itemcontainer;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
public class Inventory {
    public static final long MAX_ADENA=99_900_000_000L;public final Item cash;public Inventory(Item c){cash=c;}
    public Item getItemByItemId(int id){return id==57?cash:null;}public Item getItemByObjectId(int id){return cash;}public Item getAdenaInstance(){return cash;}
    public Item addItem(ItemProcessType t,Item i,Player p,Object o){throw new AssertionError();}public void updateDatabase(){}
    public boolean validateCapacityByItemId(int id,long n){return true;}public boolean validateWeightByItemId(int id,long n){return true;}
}
//// org/l2jmobius/gameserver/network/serverpackets/InventoryUpdate.java
package org.l2jmobius.gameserver.network.serverpackets;
public class InventoryUpdate {public void addNewItem(org.l2jmobius.gameserver.entity.item.instance.Item i){}public void addModifiedItem(org.l2jmobius.gameserver.entity.item.instance.Item i){}}
//// org/l2jmobius/gameserver/entity/zone/ZoneId.java
package org.l2jmobius.gameserver.entity.zone;
public enum ZoneId {PEACE,SIEGE,PVP}
//// org/l2jmobius/gameserver/network/GameClient.java
package org.l2jmobius.gameserver.network;
public class GameClient {}
//// org/l2jmobius/gameserver/mechanics/options/Augmentation.java
package org.l2jmobius.gameserver.mechanics.options;
public class Augmentation {public int getAugmentationId(){return 0;}public void applyBonus(Object p){}}
//// org/l2jmobius/gameserver/mechanics/siege/Castle.java
package org.l2jmobius.gameserver.mechanics.siege;
public class Castle {final String name;public int owner;public Castle(String n,int o){name=n;owner=o;}public String getName(){return name;}public int getOwnerId(){return owner;}}
//// org/l2jmobius/gameserver/mechanics/olympiad/Hero.java
package org.l2jmobius.gameserver.mechanics.olympiad;
import java.util.*;
import org.l2jmobius.gameserver.util.StatSet;
public class Hero {
    public static final Map<Integer,StatSet> HEROES=new HashMap<>();
    public static Hero getInstance(){return new Hero();}public Map<Integer,StatSet> getHeroes(){return HEROES;}public boolean isHero(int id){return HEROES.containsKey(id);}
}
//// org/l2jmobius/gameserver/util/StatSet.java
package org.l2jmobius.gameserver.util;
public class StatSet {final String name;final int count;public StatSet(String n,int c){name=n;count=c;}public String getString(String k,String d){return k.equals("char_name")?name:d;}public int getInt(String k,int d){return k.equals("count")?count:d;}}
//// org/l2jmobius/gameserver/managers/CastleManager.java
package org.l2jmobius.gameserver.managers;
import java.util.*;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
public class CastleManager {public static final List<Castle> CASTLES=new ArrayList<>();public static CastleManager getInstance(){return new CastleManager();}public List<Castle> getCastles(){return CASTLES;}}
//// org/l2jmobius/gameserver/managers/IdManager.java
package org.l2jmobius.gameserver.managers;
public class IdManager {public static IdManager getInstance(){throw new AssertionError();}public int getNextId(){return 0;}public void releaseId(int id){}}
//// org/l2jmobius/gameserver/managers/FakePlayerBrain.java
package org.l2jmobius.gameserver.managers;
public class FakePlayerBrain {public static StringBuilder field(StringBuilder sb,String k,String v){return sb.append('"').append(k).append("\":\"").append(v.replace("\\","\\\\").replace("\"","\\\"")).append('"');}}
//// org/l2jmobius/gameserver/taskmanagers/AutoPlayTaskManager.java
package org.l2jmobius.gameserver.taskmanagers;
public class AutoPlayTaskManager {public static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}public void stopAutoPlay(Object p){}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
class PhantomCompat {
    static final String BUTTON_BACK="B",BUTTON_FORE="F";static boolean money=true,paper;static boolean heraldPage(){return paper;}
    static boolean isInTown(Player p){return p.town;}
    static boolean purseReady(){return money;}
    static boolean purse(Player p,long delta,PhantomPot.Entry e){return PhantomTownLedger.purse(p,delta,e::write);}
    static boolean reduceAdena(Player p,ItemProcessType t,long n,Object ref,boolean b){p.inv.cash.count-=n;return true;}
    static Item addItem(Player p,ItemProcessType t,int id,long n,Object ref){p.inv.cash.count+=n;return p.inv.cash;}
}
//// org/l2jmobius/gameserver/managers/phantom/PhantomTownSchema.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomTownSchema {static boolean enabled(){return true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomSaveTogether.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomSaveTogether {static void items(Object p){}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomStoreSafety.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomStoreSafety implements AutoCloseable {
    public void close(){}static PhantomStoreSafety reserve(Player a,Player b){return new PhantomStoreSafety();}static void freeze(Player p){PhantomTownStop.blocked.add(p);}
    static class Guard implements AutoCloseable {boolean hold(Player p){return true;}public void close(){}}
}
//// org/l2jmobius/gameserver/managers/phantom/PhantomTownStop.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomTownStop {static final java.util.Set<Player> blocked=java.util.concurrent.ConcurrentHashMap.newKeySet();static boolean needsReload(Player p){return blocked.contains(p);}static boolean safe(Player p){return true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomManager.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
public class PhantomManager {
    static final java.util.Set<String> live=new java.util.HashSet<>();public static PhantomManager getInstance(){return new PhantomManager();}
    public boolean isPhantom(Player p){return p!=null&&!live.contains(p.getName());}public boolean isSecret(Player p){return p!=null&&p.getName().equals("Reaper");}
}
//// org/l2jmobius/gameserver/managers/phantom/PhantomTemplate.java
package org.l2jmobius.gameserver.managers.phantom;
public class PhantomTemplate {public String getName(){return "Reaper";}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomData.java
package org.l2jmobius.gameserver.managers.phantom;
public class PhantomData {public static PhantomData getInstance(){return new PhantomData();}public PhantomTemplate getReaper(){return new PhantomTemplate();}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomOutcast.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomOutcast {static String child="Kid";static boolean named(String w,String t){return child.equals(w)||(t!=null&&t.contains(child));}static String on="";static PhantomOutcast getInstance(){return new PhantomOutcast();}boolean plays(Player p){return on.equals(p.getName());}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomRaid.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
public class PhantomRaid {static final java.util.Set<String> raid=new java.util.HashSet<>();public static PhantomRaid getInstance(){return new PhantomRaid();}public String raidOf(Player p){return raid.contains(p.getName())?"R":null;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomRelations.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
public class PhantomRelations {static boolean friends=true,enemies;static final java.util.Set<String> pals=new java.util.HashSet<>();public static PhantomRelations getInstance(){return new PhantomRelations();}public boolean isEnemy(Player a,Player b){return enemies;}public boolean isFriend(Player a,Player b){return friends||pals.contains(a.getName());}enum Kind{MEETING_KEPT}static final java.util.List<String> kept=new java.util.ArrayList<>();int record(Player a,Player b,Kind k){kept.add(a.getName()+" "+b.getName());return 0;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomCompanionManager.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomCompanionManager {static final java.util.List<String> said=new java.util.ArrayList<>();static void whisper(Player a,Player b,String t){said.add(a.getName()+" -> "+b.getName()+": "+t);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomRed.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomRed {static final java.util.Set<String> on=new java.util.HashSet<>();static boolean is(org.l2jmobius.gameserver.entity.actor.Player p){return p!=null&&on.contains(p.getName());}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomMeetings.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomMeetings {static final java.util.Set<String> gone=new java.util.HashSet<>();static boolean goes(String n,long now){return gone.contains(n);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomSpeech.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomSpeech {static boolean en(){return "en".equals(org.l2jmobius.gameserver.config.custom.L2HubWorldConfig.LANGUAGE);}static String line(String t){return t;}static String format(String t,Object... a){return String.format(t,a);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomQuiet.java
package org.l2jmobius.gameserver.managers.phantom;
public class PhantomQuiet {public static PhantomQuiet getInstance(){return new PhantomQuiet();}public boolean allowed(Object p,String t,long n){return true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBanter.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBanter {static boolean audience(Object p){return true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomChat.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
public class PhantomChat {static final java.util.List<String> said=new java.util.concurrent.CopyOnWriteArrayList<>();public static PhantomChat getInstance(){return new PhantomChat();}boolean hunterSay(Player p,String t){return said.add(p.getName()+": "+t);}void hunterSay(Player p,String t,String topic){said.add(p.getName()+": "+t);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomLifecycle.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomLifecycle {static final java.util.Set<String> gone=new java.util.HashSet<>();static PhantomLifecycle getInstance(){return new PhantomLifecycle();}boolean retired(String n){return gone.contains(n);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomNews.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomNews {static final java.util.Map<String,String> places=new java.util.HashMap<>();static String where(String t){return places.get(t);}static final java.util.List<String> posted=new java.util.concurrent.CopyOnWriteArrayList<>();static void post(String kind,String text,String who,Player at){posted.add(kind+": "+text);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomWorldTime.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomWorldTime {static int today=1;static int today(){return today;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomNear.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomNear {static boolean isHuman(Player p){return !PhantomManager.getInstance().isPhantom(p);}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomEvents.java
package org.l2jmobius.gameserver.managers.phantom;
public class PhantomEvents {public enum Drive {NONE,FIGHTS,DONE}public static PhantomEvents getInstance(){return new PhantomEvents();}public boolean isBusy(Object p){return false;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomOlympiad.java
package org.l2jmobius.gameserver.managers.phantom;
public class PhantomOlympiad {public static PhantomOlympiad getInstance(){return new PhantomOlympiad();}public boolean isBusy(Object p){return false;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
public class PhantomHunterManager {static void runTo(Player p,Location l){p.x=l.getX();p.y=l.getY();p.ran=true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomMarketMemory.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomMarketMemory {}
//// org/l2jmobius/gameserver/managers/phantom/PhantomSiege.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomSiege {}
//// org/l2jmobius/gameserver/managers/phantom/PhantomStories.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomStories {}
//// org/l2jmobius/gameserver/managers/phantom/PhantomHistoryTest.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomHistoryTest {static void finished(Object t,boolean done,java.util.List<String> p){}}
"""
