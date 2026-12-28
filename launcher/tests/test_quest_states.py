# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Квесты пешки из базы при входе (PhantomQuestStates, раздел 4.252): поднимаются все строки разом, чужие тоже."""
from pathlib import Path
import unittest

try:
    from .test_hunter_fishing import body
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_fishing import body
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


class QuestStatesTest(unittest.TestCase):
    def test_load(self):
        run_java(self, STUB + body(source("QuestStates", "ct26_highfive")).replace("RETRY = 300000", "RETRY = 200"))


STUB = r"""
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.concurrent.ConcurrentHashMap;
class Check {
    static Player in(String... rows){DatabaseFactory.data=List.of(rows);final Player p=new Player();PhantomQuestStates.entered(p);return p;}
    public static void main(String[] args){
        Logger.getLogger("PhantomQuestStates").setLevel(Level.OFF);
        // Сданный одноразовый, начатый с переменными, соски новичка (квест 57) и задания гида: у них строк состояния может не быть вовсе.
        Player p=in("Q1","<state>","Completed", "Q216","cond","4", "Q57","<state>","Completed", "Q216","<state>","Started", "Q216","memoState","2", "NewbieGuide","NRmemo","41", "Gone","<state>","Started");
        assert !PhantomQuestStates.broken(p) && DatabaseFactory.calls==1 : "один запрос";
        assert p.quests.keySet().equals(Set.of("Q1","Q216","Q57","NewbieGuide")) : p.quests.keySet();
        assert p.quests.get("Q1").state==State.COMPLETED && p.quests.get("Q57").state==State.COMPLETED && p.quests.get("Q216").state==State.STARTED;
        assert p.quests.get("Q216").vars.equals(Map.of("cond","4","memoState","2")) : p.quests.get("Q216").vars;
        assert p.quests.get("NewbieGuide").state==State.CREATED && p.quests.get("NewbieGuide").vars.equals(Map.of("NRmemo","41"));
        // Что уже в памяти, не трогаем: там свежее.
        final QuestState live=new QuestState(new Quest("Q1"),p,State.STARTED);
        DatabaseFactory.data=List.of("Q1","<state>","Completed");PhantomQuestStates.entered(p);
        assert p.quests.get("Q1")==live;
        assert in().quests.isEmpty() : "новичок";
        // Не прочиталось: в памяти пусто, до следующего входа квестов нет.
        for(String[] bad:new String[][]{{"Q216","cond","1","Q216","<state>","Finished"},{"Q1","<state>","Completed","FAIL","",""}}){
            p=in(bad);assert PhantomQuestStates.broken(p) && p.quests.isEmpty() : Arrays.toString(bad);
            DatabaseFactory.data=List.of("Q1","<state>","Completed");assert PhantomQuestStates.broken(p) : "до следующего входа";
            // Заминка базы не запирает его до перезапуска: через пять минут читает снова.
            try { Thread.sleep(250); } catch (InterruptedException e) { }
            assert !PhantomQuestStates.broken(p) && p.quests.get("Q1").state==State.COMPLETED;
            p=in(bad);DatabaseFactory.data=List.of("Q1","<state>","Completed");assert !PhantomQuestStates.broken(new Player()) : "другой вход того же охотника";
        }
        // Ключ включили в идущем мире: при входе не читали — читает один раз, когда спросили. Всем разом не дают.
        p=new Player();int calls=DatabaseFactory.calls;
        assert !PhantomQuestStates.broken(p) && !PhantomQuestStates.broken(p) && p.quests.get("Q1").state==State.COMPLETED && DatabaseFactory.calls==calls+1;
        int read=0;for(int i=0;i<1000;i++)read+=PhantomQuestStates.broken(new Player())?0:1;
        assert read>=40 && read<=150 : read;
    }
}
class Player { final Map<String,QuestState> quests=new LinkedHashMap<>(); int getObjectId(){return 91;} String getName(){return "Pine";} }
class Quest { final String name; Quest(String n){name=n;} QuestState getQuestState(Player p,boolean create){assert !create;return p.quests.get(name);} }
class ScriptManager { static ScriptManager getInstance(){return new ScriptManager();} Quest getScript(String n){return n.equals("Gone")?null:new Quest(n);} }
class QuestState { final byte state; final Map<String,String> vars=new HashMap<>(); QuestState(Quest q,Player p,byte s){state=s;p.quests.put(q.name,this);} void setInternal(String k,String v){assert !k.equals("<state>");vars.put(k,v);} }
class State { static final byte CREATED=0,STARTED=1,COMPLETED=2; static String getStateName(byte i){return i==1?"Started":i==2?"Completed":"Start";} static byte getStateId(String n){return (byte)(n.equals("Started")?1:n.equals("Completed")?2:0);} }
class DatabaseFactory {
    static int calls,index; static List<String> data;
    static Connection getConnection(){calls++;return make(Connection.class);}
    static <T> T make(Class<T> type){
        return type.cast(Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{type},(o,m,a)->{
            switch(m.getName()){
                case "prepareStatement": assert a[0].equals("SELECT name, var, value FROM character_quests WHERE charId = ?");return make(PreparedStatement.class);
                case "setInt": assert a[0].equals(1)&&a[1].equals(91);return null;
                case "executeQuery": index=-3;return make(ResultSet.class);
                case "next": index+=3;if(index<data.size()&&data.get(index).equals("FAIL"))throw new SQLException("lost");return index<data.size();
                case "getString": return data.get(index+(Integer)a[0]-1);
                case "close": return null;
                default: throw new AssertionError(m.toString());
            }
        }));
    }
}
"""


if __name__ == "__main__":
    unittest.main()
