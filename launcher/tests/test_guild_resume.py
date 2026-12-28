# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Восстановление Q216 при входе охотника без обработчиков входа игрока."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class GuildResumeTest(unittest.TestCase):
    def test_restore(self):
        paths = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            paths.append(Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((p / "bin" / exe for p in paths if (p / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        file = next((ROOT / "phantoms/ct26_highfive").rglob("PhantomGuildResume.java"))
        body = file.read_text(encoding="utf8")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_text(STUB + body[body.index("/**"):], encoding="utf8")
            r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=50)
            self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace"))


STUB = """
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
class Check {
    public static void main(String[] args) throws SQLException {
        Quest q=new Quest();
        Player p=new Player();
        DatabaseFactory.data=List.of("cond","1","<state>","Started");
        QuestState st=PhantomGuildResume.load(p,q);
        assert st.state==1 && st.vars.equals(Map.of("cond","1"));
        assert PhantomGuildResume.load(p,q)==st && DatabaseFactory.calls==1;
        Player next=new Player();
        DatabaseFactory.data=List.of("cond","5","<state>","Started");
        assert PhantomGuildResume.load(next,q).vars.get("cond").equals("5");
        for (List<String> bad:List.of(List.of("cond","1"),List.of("<state>","unknown"))) {
            Player broken=new Player();
            DatabaseFactory.data=bad;
            try {PhantomGuildResume.load(broken,q); throw new AssertionError();}
            catch(SQLException ok) {assert broken.state==null;}
        }
        DatabaseFactory.data=List.of();
        Player fresh=new Player();
        assert PhantomGuildResume.load(fresh,q).state==0;
        assert PhantomGuildResume.load(fresh,q)==fresh.state;
        DatabaseFactory.data=List.of("<state>","Started","cond","1");
        DatabaseFactory.fail=true;
        Player lost=new Player();
        try {PhantomGuildResume.load(lost,q); throw new AssertionError();}
        catch(SQLException ok) {assert lost.state==null;}
    }
}
class Player {QuestState state; int getObjectId(){return 91;}}
class Quest {
    String getName(){return "Q00216_TrialOfTheGuildsman";}
    QuestState getQuestState(Player p,boolean create){
        if(create&&p.state==null)new QuestState(this,p,(byte)0);
        return p.state;
    }
}
class QuestState {
    final byte state;
    Map<String,String> vars=new HashMap<>();
    QuestState(Quest quest,Player player,byte value){player.state=this;state=value;}
    void setInternal(String key,String value){vars.put(key,value);}
}
class State {
    static String getStateName(byte id){return id==1?"Started":"Start";}
    static byte getStateId(String name){return (byte)("Started".equals(name)?1:0);}
}
class DatabaseFactory {
    static int calls,index;
    static boolean fail;
    static List<String> data;
    static Connection getConnection(){calls++;return make(Connection.class);}
    static <T> T make(Class<T> type){
        return type.cast(Proxy.newProxyInstance(Check.class.getClassLoader(),new Class<?>[]{type},(o,m,a)->{
            switch(m.getName()){
                case "prepareStatement":
                    assert a[0].equals("SELECT var, value FROM character_quests WHERE charId = ? AND name = ?");
                    return make(PreparedStatement.class);
                case "setInt": assert a[0].equals(1)&&a[1].equals(91);return null;
                case "setString": assert a[0].equals(2)&&a[1].equals("Q00216_TrialOfTheGuildsman");return null;
                case "executeQuery":index=-2;return make(ResultSet.class);
                case "next":
                    index+=2;
                    if(fail&&index>0)throw new SQLException();
                    return index<data.size();
                case "getString":return data.get(index+(Integer)a[0]-1);
                case "close":return null;
                default:throw new AssertionError(m.toString());
            }
        }));
    }
}
"""
