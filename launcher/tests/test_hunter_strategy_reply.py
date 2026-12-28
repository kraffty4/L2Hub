# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запоздавшие ответы стратега. Проверяем обратные вызовы Java без сервера и сети."""
import unittest

from tests.test_hunter_market_chat import method, run_java


class HunterStrategyReplyTest(unittest.TestCase):
    def test_only_current_question_can_change_the_hunter(self):
        ask = method("HunterManager", "private void ask(")
        delivery = ask[ask.index("\t\tfinal CompletableFuture<String> answer"):]
        run_java(self, WORLD
                 + method("HunterManager", "private record BrainQuestion(")
                 + method("HunterManager", "private void acceptAnswer(")
                 + method("HunterManager", "private void decided(")
                 + """
    void ask(Hunter hunter, Player player, Facts facts, Map<Decision,String> options, long now) {
""" + delivery + "\n}\n")


WORLD = """
import java.util.concurrent.CompletableFuture;
class Check {
    static final long STRATEGY_LOG_INTERVAL=5000, THINK_TIMEOUT=60000;
    long _lastStrategyFailLog;
    static final Logger LOGGER=Logger.getLogger("test");
    static String spotLabel(String s){return "spot";}
    enum Decision { TRADE }
    static class Hunter {
        String template, spot;
        BrainQuestion question;
        Choice lastChoice, choice;
    }
    static class Player {
        int stores; String value;
        String getName(){return "hunter";}
        int getLevel(){return 40;}
        Player getVariables(){return this;}
        void set(String key,String v){value=v;}
        void storeMe(){stores++;}
    }
    static class Choice {
        String thought="trade",goal="go to store"; boolean test; long at;
        void start(Player p,long now){starts++;}
    }
    static class PhantomHunterStrategy {
        static String GOAL_VARIABLE="goal";
        static String request(Player p,String t,Facts f,Map<Decision,String> options){return "";}
        static Choice parse(String reply,Set<Decision> options,long now){return new Choice();}
    }
    static class Facts {String test="",goal="";}
    static class PhantomFocus {
        static PhantomFocus getInstance(){return new PhantomFocus();}
        Object of(Player p){return null;}
    }
    static class PhantomLearning {
        static PhantomLearning getInstance(){return new PhantomLearning();}
        void observe(Player p,Choice choice){learned++;}
    }
    static int starts, learned;
    static class ThreadPool {
        static Runnable delayed;
        static void execute(Runnable r){delayed=r;}
    }
    static class PhantomManager {
        static Player current;
        static PhantomManager getInstance(){return new PhantomManager();}
        Player getPhantom(String name){return current;}
    }
    static class PhantomChat {static final int FOCUS_TIMEOUT=50;}
    static class FakePlayerBrain {
        static final FakePlayerBrain b=new FakePlayerBrain();
        static FakePlayerBrain getInstance(){return b;}
        java.util.function.Consumer<String> ok;
        Runnable fail;
        void send(String q,java.util.function.Consumer<String> a,Runnable x,int limit){ok=a;fail=x;}
    }
    public static void main(String[] args){
        final Check m = new Check();
        final Hunter h = new Hunter();
        final Player old = new Player(), fresh = new Player();
        final Map<Decision,String> choices=Map.of(Decision.TRADE, "trade");
        final FakePlayerBrain api=FakePlayerBrain.b;
        PhantomManager.current=old;
        m.ask(h,old,new Facts(),choices,1000);
        final var late=api.ok;
        // Выход, тот же id после входа. Прежний ответ не меняет ни ожидания, ни цель.
        h.question=null;
        PhantomManager.current=fresh;
        m.ask(h,fresh,new Facts(),choices,10000);
        final BrainQuestion live=h.question;
        late.accept("TRADE");
        m.acceptAnswer(h,fresh,11000);
        assert h.question==live && h.choice==null && old.value==null && learned==0 && starts==0;
        // Смена запроса у того же персонажа, затем опоздавший отказ.
        final Runnable failure=api.fail;
        m.acceptAnswer(h,fresh,71000);
        assert h.question==null;
        m.ask(h,fresh,new Facts(),choices,72000);
        final BrainQuestion current=h.question;
        failure.run();
        m.acceptAnswer(h,fresh,73000);
        assert h.question==current && h.choice==null && fresh.value==null;
        // Успех обрабатывается ровно раз, на тике.
        api.ok.accept("TRADE");
        assert h.choice==null && fresh.value==null;
        m.acceptAnswer(h,fresh,74000);
        m.acceptAnswer(h,fresh,75000);
        assert h.question==null && h.choice==h.lastChoice && h.choice!=null && fresh.value.equals("go to store");
        assert learned==1 && starts==1;
        // До отложенной записи игрок уже вышел.
        PhantomManager.current=old;
        ThreadPool.delayed.run();
        assert fresh.stores==0;
        // Даже без сброса полей ответ другого объекта отвергается.
        h.choice=null;
        m.ask(h,fresh,new Facts(),choices,80000);
        api.ok.accept("TRADE");
        m.acceptAnswer(h,old,81000);
        assert h.choice==null && starts==1 && learned==1;
        // Штатный отказ и штатная запись.
        m.ask(h,old,new Facts(),choices,82000);
        api.fail.run();
        m.acceptAnswer(h,old,83000);
        assert h.question==null && h.choice==null;
        m.ask(h,old,new Facts(),choices,84000);
        api.ok.accept("TRADE");
        m.acceptAnswer(h,old,85000);
        ThreadPool.delayed.run();
        assert old.stores==1 && starts==2 && learned==2;
    }
"""
