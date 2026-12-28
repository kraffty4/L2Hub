# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Серверные сценарии обещаний и советов. Игровые часы ускорены, сохранение переживает смену JVM."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

from l2hub import brain

if __package__:
    from .test_clan_recruit_result import JAVA, java_command
else:
    from test_clan_recruit_result import JAVA, java_command


class MemoryScenarios(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.java = java_command()
        if not cls.java:
            raise unittest.SkipTest("Нужен JDK 17+")
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.root = Path(tmp.name)
        # Оставляем целыми оба менеджера и обе модели. Импорты движка заменяет мир ниже.
        for name in ("PhantomPromises", "PhantomPromiseModel", "PhantomLearning", "PhantomLearningModel"):
            src = (JAVA / (name + ".java")).read_text(encoding="utf8")
            lines = [line for line in src.splitlines() if not line.startswith("import org.")
                     or ".managers.phantom." in line]
            code = "\n".join(lines).replace("System.currentTimeMillis()", "Scenario.now")
            (cls.root / (name + ".java")).write_text(code, encoding="utf8")
        (cls.root / "Scenario.java").write_text(WORLD, encoding="utf8")
        javac = cls.java.with_name("javac" + cls.java.suffix)
        r = subprocess.run([javac, "-encoding", "UTF-8", "-d", ".", *sorted(p.name for p in cls.root.glob("*.java"))],
                           cwd=cls.root, capture_output=True, timeout=60)
        if r.returncode:
            raise AssertionError((r.stdout + r.stderr).decode("utf8", "replace"))

    def stage(self, phase, save):
        cmd = [self.java, "-ea", "-Dfile.encoding=UTF-8", "-cp", ".",
               "org.l2jmobius.gameserver.managers.phantom.Scenario", phase, save]
        r = subprocess.run(cmd, cwd=self.root, capture_output=True, timeout=40)
        self.assertEqual(r.returncode, 0, (r.stdout + r.stderr).decode("utf8", "replace"))
        return [json.loads(line) for line in r.stdout.decode("utf8").splitlines()]

    def test_promise(self):
        self.stage("make", "meeting")
        for verdict in ("kept", "broken", "expired"):
            with self.subTest(verdict=verdict):
                self.stage(verdict, "meeting")
                self.stage("check", verdict)

    def test_source_trust(self):
        self.stage("ask", "advice")
        for outcome, weight in (("good", 0.30), ("bad", 0.10)):
            with self.subTest(outcome=outcome):
                before, after = self.stage(outcome, "advice")
                self.assertEqual(before["learning"]["advice"][0]["trust"], 0.20)
                self.assertEqual(after["learning"]["advice"][0]["trust"], weight)
                other, = [a for a in after["learning"]["advice"] if a["spot"] == "C"]
                self.assertEqual(other["trust"], 0.20)
                self.assertIn(f"{round(weight * 100)}%", brain.advice_words(after))
                self.assertEqual(self.stage("read", outcome), [after])
        legacy, = self.stage("legacy", "advice")
        self.assertNotIn("trust", legacy["learning"]["advice"][0])


WORLD = r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

class Scenario {
    static long now = 1700000000000L;
    static Player hunter = new Player(1), friend = new Player(2), source = friend;
    static List<String> chat = new ArrayList<>(), relations = new ArrayList<>();
    static PhantomPromises promises = PhantomPromises.getInstance();
    static PhantomLearning learning = PhantomLearning.getInstance();

    static void save(String name) throws Exception {
        var data = new Properties();
        data.setProperty("clock", Long.toString(now));
        data.setProperty("hunter", hunter.vars.saved);
        data.setProperty("world", GlobalVariablesManager.data.dump());
        try (var out = Files.newOutputStream(Path.of(name))) { data.store(out, null); }
    }
    static void load(String name) throws Exception {
        var data = new Properties();
        try (var in = Files.newInputStream(Path.of(name))) { data.load(in); }
        now = Long.parseLong(data.getProperty("clock"));
        hunter.vars.restore(data.getProperty("hunter"));
        GlobalVariablesManager.data.restore(data.getProperty("world"));
    }
    static void tick(int minutes) {
        for (int i=0; i<minutes; i++) { now+=60000; ThreadPool.task.run(); }
    }
    static void state(String verdict) {
        var actual = PhantomPromiseModel.parse(hunter.vars.getString("L2HubPromises","")).get(2);
        // Тихое истечение удаляет запись при сохранении.
        assert verdict.equals("expired") ? actual==null : actual!=null && actual.state.name().equalsIgnoreCase(verdict);
        var sb=new StringBuilder();
        promises.json(sb,hunter,friend);
        assert verdict.equals("expired") ? sb.length()==0 : sb.toString().contains("\"state\":\""+verdict+"\"");
    }
    static void make() {
        hunter.party=true;
        promises.start();
        tick(32);
        hunter.party=false;
        tick(1);
        assert chat.isEmpty() && hunter.vars.saved.isEmpty();
        PhantomHuntersConfig.HUNTER_PROMISES=true;
        tick(1);
        hunter.party=true;
        tick(29);
        hunter.party=false;
        tick(1);
        assert chat.isEmpty();
        hunter.party=true;
        tick(30);
        hunter.party=false;
        tick(1);
        assert chat.equals(List.of("PROMISE")) && promises.isOpen(hunter,friend);
        state("open");
        // Человек с двумя героями (§4.188) этого героя не сменит, пока друг в игре и уговор открыт.
        String stored=hunter.vars.getString("L2HubPromises","");
        assert promises.waitsOnline(stored,0) && !promises.waitsOnline(stored,friend.id) && !promises.waitsOnline("",0);
        friend.online=false;assert !promises.waitsOnline(stored,0);friend.online=true;
        PhantomHuntersConfig.HUNTER_PROMISES=false;assert !promises.waitsOnline(stored,0);PhantomHuntersConfig.HUNTER_PROMISES=true;
    }
    static void meet(String verdict) {
        now+=5*86400000L;
        PhantomHuntersConfig.HUNTER_PROMISES=true;
        promises.start();
        assert GlobalVariablesManager.data.getLong("L2HubPromiseDown",0)==5*86400L;
        assert promises.isOpen(hunter,friend);
        if (verdict.equals("expired")) friend.online=false;
        tick(59);
        assert chat.isEmpty();
        tick(1);
        assert Collections.frequency(chat,"PROMISE_REMIND")== (friend.online ? 1 : 0);
        if (verdict.equals("kept")) {
            hunter.party=true;
            tick(19);
            assert promises.isOpen(hunter,friend) && relations.isEmpty();
            tick(1);
        } else {
            tick(60);
            assert relations.isEmpty();
            now+=(3*86400-7200)*1000L;
            ThreadPool.task.run();
            assert promises.isOpen(hunter,friend);
            tick(1);
        }
        tick(2);
        assert !promises.isOpen(hunter,friend);
        state(verdict);
        assert !promises.waitsOnline(hunter.vars.getString("L2HubPromises",""),0);
        if (verdict.equals("expired")) assert chat.isEmpty() && relations.isEmpty();
        else {
            String kind="PROMISE_"+verdict.toUpperCase(Locale.ROOT);
            assert relations.equals(List.of(kind));
            assert chat.equals(List.of("PROMISE_REMIND",kind));
        }
    }
    static void ask(String place, Player speaker) {
        source=speaker;
        int count=chat.size();
        learning.control(hunter,place,true,now);
        assert chat.size()==count+1 && chat.get(count).equals("LEARNING_ASK");
        assert !learning.onWhisper(new Player(4),hunter,"да");
        assert !learning.onWhisper(speaker,hunter,"да, кинь реку");
        assert learning.onWhisper(speaker,hunter,"да");
        assert chat.get(count+1).equals("LEARNING_THANKS");
        assert !learning.onWhisper(speaker,hunter,"да");
    }
    static void result() {
        var sb=new StringBuilder();
        learning.json(sb,hunter,"B");
        assert sb.toString().startsWith("\"learning\":{\"advice\":[{\"spot\":\"B\"");
        System.out.println("{"+sb.substring(0,sb.length()-1)+"}");
    }
    static void hunt(boolean good) {
        result();
        String votes=hunter.vars.getString("L2HubLearnVotesV1","");
        assert !votes.isEmpty();
        for (int i=0;i<3;i++) {
            var c=new PhantomHunterStrategy.Choice();
            c.at=now+1;
            c.where.put("A",c.tracked);
            if (i==0) c.partyTime=1000; // Смешанный состав не подтверждает совет.
            // После первого чистого опыта проверяем противоположный результат.
            boolean successful = (i==2) ? !good : good;
            if (successful) hunter.exp+=5;
            else c.deaths=3;
            now+=c.tracked+1;
            learning.observe(hunter,c);
            String next=hunter.vars.getString("L2HubLearnVotesV1","");
            if (i==1) assert !next.equals(votes);
            else assert next.equals(votes);
            votes=next;
        }
        result();
    }
    public static void main(String[] args) throws Exception {
        String step=args[0], file=args[1];
        switch(step) {
            case "make" -> {make();save(file);}
            case "kept","broken","expired" -> {load(file);meet(step);save(step);}
            case "check" -> {
                load(file);
                PhantomHuntersConfig.HUNTER_PROMISES=true;
                promises.start();
                tick(2);
                state(file);
                assert relations.isEmpty() && chat.isEmpty();
            }
            case "ask" -> {
                learning.control(hunter,"A",false,now);
                assert chat.isEmpty();
                ask("A",friend);
                now+=1800000; ask("B",friend);
                now+=1800000; ask("C",new Player(3));
                save(file);
            }
            case "good","bad" -> {load(file);hunt(step.equals("good"));save(step);}
            case "legacy","read" -> {
                load(file);
                PhantomHuntersConfig.HUNTER_LEARNING_SOURCE_TRUST=step.equals("read");
                result();
            }
            default -> throw new AssertionError(step);
        }
    }
}

class Variables {
    Properties p=new Properties();
    String saved="";
    void set(String k,Object v){p.setProperty(k,v.toString());}
    String getString(String k,String def){return p.getProperty(k,def);}
    long getLong(String k,long def){return Long.parseLong(getString(k,""+def));}
    String dump() {
        try {
            var w=new java.io.StringWriter();
            p.store(w,null);
            return w.toString();
        } catch(java.io.IOException e) {throw new AssertionError(e);}
    }
    void restore(String text) throws Exception {p.load(new java.io.StringReader(text));saved=text;}
    void storeMe(){saved=dump();}
}
class GlobalVariablesManager extends Variables {
    static GlobalVariablesManager data=new GlobalVariablesManager();
    static GlobalVariablesManager getInstance(){return data;}
}
class Player {
    int id;
    boolean party,online=true;
    double exp;
    Variables vars=new Variables();
    Player(int id){this.id=id;}
    int getObjectId(){return id;}
    String getName(){return "P"+id;}
    Variables getVariables(){return vars;}
    boolean isInParty(){return party;}
    Player getParty(){return this;}
    List<Player> getMembers(){return World.getPlayers();}
    int calculateDistance2D(Player p){return 50;}
    int getLevel(){return 60;}
    long getAdena(){return 1000;}
    boolean isOnline(){return online;}
    boolean isDead(){return false;}
    boolean isInOlympiadMode(){return false;}
    boolean isInCombat(){return false;}
    boolean isTeleporting(){return false;}
    int getCurrentHp(){return 90;}
    int getMaxHp(){return 100;}
    Player getClient(){return this;}
    boolean isDetached(){return false;}
    boolean isInOfflineMode(){return false;}
}
class World {
    static List<Player> getPlayers(){return List.of(Scenario.hunter,Scenario.friend);}
    static Player getPlayer(int id){return getPlayers().get(id-1);}
    static List<Player> getVisibleObjectsInRange(Player h,Class<?> type,int r){return List.of(h,Scenario.source);}
}
class PhantomHuntersConfig {
    static boolean HUNTER_PROMISES;
    static int HUNTER_PROMISE_CHANCE=100,HUNTER_PROMISE_PAUSES;
    static boolean HUNTER_LEARNING=true,HUNTER_LEARNING_QUESTIONS=true,HUNTER_INITIATIVE=true,
        HUNTER_LEARNING_SOURCE_TRUST=true;
    static int HUNTER_LEARNING_EXP_PER_HOUR=20,HUNTER_LEARNING_ADENA_PER_HOUR=50000,
        HUNTER_LEARNING_QUESTION_COOLDOWN=1800,HUNTER_LEARNING_ANSWER_WAIT=120,
        HUNTER_LEARNING_ADVICE_DAYS=30,HUNTER_INITIATIVE_RANGE=1000;
}
class L2HubWorldConfig { static String LANGUAGE="ru"; }
class ThreadPool {
    static Runnable task;
    static void scheduleAtFixedRate(Runnable r,long delay,long period){assert period==60000;task=r;}
    static void execute(Runnable r){r.run();}
}
class Rnd {static int get(int max){return 0;}}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return p==Scenario.hunter;}
    boolean isSecret(Player p){return false;}
}
class PhantomHunterManager {
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    boolean isHunter(Player p){return p==Scenario.hunter;}
    boolean isHunting(Player p){return true;}
    PhantomMood mood(Player p){return null;}
}
enum PhantomMood {TIRED}
class PhantomRelations {
    enum Kind {PROMISE_BROKEN,PROMISE_KEPT}
    static PhantomRelations getInstance(){return new PhantomRelations();}
    boolean isEnemy(Player h,Player p){return false;}
    double grudge(Player h,Player p){return 0;}
    void record(Player h,Player p,Kind kind) {
        assert h==Scenario.hunter && p==Scenario.friend;
        Scenario.state(kind==Kind.PROMISE_KEPT ? "kept" : "broken");
        Scenario.relations.add(kind.name());
    }
}
class PhantomAbsence {
    static boolean enabled(){return false;}
    static boolean away(String name,long ms){return false;}
}
class PhantomInitiative {
    static PhantomInitiative getInstance(){return new PhantomInitiative();}
    static boolean ignored(Player p,int id){return false;}
    boolean mayAddress(Player h,Player p,long ms){return true;}
    void book(Player h,Player p,long ms){}
    void onSpoke(Player h,Player p){}
}
class PhantomRoutes {static void recheck(Object spots) {}} // своя проверка — test_route_memory.py
class PhantomQuiet {
    static int INITIATIVE;
    static PhantomQuiet getInstance(){return new PhantomQuiet();}
    boolean allowed(Player p,int kind,long ms){return true;}
}
class PhantomRaid {
    static PhantomRaid getInstance(){return new PhantomRaid();}
    Object raidOf(Player p){return null;}
}
class PhantomRoles {
    static int inviteGap(Player hunter, Player player, int usual){return usual;}
}
class PhantomEvents {
    static PhantomEvents getInstance(){return new PhantomEvents();}
    boolean isBusy(Player p){return false;}
}
class PhantomQuarrels {
    static PhantomQuarrels getInstance(){return new PhantomQuarrels();}
    boolean bars(Player a,Player b){return false;}boolean byTurn(Player a,Player b){return false;}
}
class PhantomChat {
    static PhantomChat getInstance(){return new PhantomChat();}
    static boolean ignores(Player listener,Player speaker){return false;}
    static boolean brainEnabled(){return true;}
    void hunterEvent(Player h,Player p,String kind,String context,String line,long ms,boolean whisper){
        assert h==Scenario.hunter && p==Scenario.source && whisper && !line.isEmpty();
        Scenario.chat.add(kind);
    }
}
class PhantomSpeech {
    static String format(String s,Object... args){return String.format(s,args);}
}
class FakePlayerBrain {
    static StringBuilder field(StringBuilder sb,String k,String v){
        return sb.append('"').append(k).append("\":\"").append(v).append('"');
    }
}
class PhantomHunterStrategy {
    enum Decision {HUNT}
    static double expGainPercent(Player p,Choice c){return (p.getLevel()-c.levelFrom)*100+p.exp-c.expFrom;}
    static class Choice {
        boolean started=true,away,test,done=true,ok=true;
        int levelFrom=60,deaths;
        long at,tracked=600000,partyTime,adenaFrom=1000;
        double expFrom=Scenario.hunter.exp;
        Decision decision=Decision.HUNT;
        Map<String,Long> where=new HashMap<>();
        AtomicInteger kills=new AtomicInteger(12);
    }
}
class PhantomText {static String spotName(String name){return name;}}
class PhantomLearningModelTest {static List<String> check(){throw new AssertionError();}}
class PhantomRussianSpeechTest {static List<String> check(){throw new AssertionError();}}
"""
