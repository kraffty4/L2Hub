# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отход пачкой (docs/PHANTOMS.md, 4.236): когда бросать бой, куда бежать и когда хватит."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


def model():
    text = source("RetreatModel")
    return text[text.index("final class PhantomRetreatModel") + len("final class PhantomRetreatModel\n{"):text.rindex("}")].replace("\tprivate PhantomRetreatModel()\n\t{\n\t}\n", "")


HEAD = """import java.util.*;import java.util.regex.*;
public class Check{""" + model() + """
static long now=1000;static Retreat r=new Retreat();
/** Пятеро, живой командует или пешка; кто-то лежит; мобов foes, и каждый стоит целого бойца. */
static View v(int dead,boolean healer,int foes,double ours,boolean living,boolean down,double fled,boolean gathered,boolean rested,boolean apart){return w(5,dead,healer,foes,foes,ours,false,living,down,fled>0,fled,true,gathered,rested,apart);}
static View w(int size,int dead,boolean healer,int foes,double theirs,double ours,boolean special,boolean living,boolean down,boolean moves,double fled,boolean way,boolean gathered,boolean rested,boolean apart){return new View(size,dead,healer,foes,theirs,ours,special,living,down,moves,fled,false,way,gathered,rested,apart,false,false);}
static View pawns(int dead,boolean healer,int foes,double ours){return v(dead,healer,foes,ours,false,false,0,false,false,false);}
static View man(int dead,boolean healer,int foes,double ours,double fled){return v(dead,healer,foes,ours,true,false,fled,false,false,false);}
static void is(View view,Stage want,String what){Stage got=decide(r,view,now);if(got!=want)throw new AssertionError(now+" "+what+": "+got+" вместо "+want);}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
"""


class PartyRetreat(unittest.TestCase):
    def test_when_the_pack_runs(self):
        """Бегут от проигранного боя, а не от всякого: трое мобов, половина или лекарь, сил не хватает, и это держится две секунды."""
        run_java(self, HEAD + """
public static void main(String[] a){
is(pawns(1,true,4,2.5),Stage.NONE,"ещё миг");now+=1000;is(pawns(1,true,4,2.5),Stage.NONE,"ещё миг");now+=1000;is(pawns(1,true,4,2.5),Stage.RUN,"лёг лекарь");
r=new Retreat();now+=1000;is(pawns(3,false,3,1.2),Stage.NONE,"половина");now+=2000;is(pawns(3,false,3,1.2),Stage.RUN,"легла половина");
// Выигранный бой, двое мобов, один лежачий из пяти, рейд — не повод.
for(View good:List.of(pawns(1,true,3,3.0),pawns(3,false,2,0.5),pawns(2,false,6,2.0),w(5,3,true,9,9,1,true,false,false,false,0,true,false,false,false),w(5,3,true,9,9,1,false,false,false,false,0,false,false,false,false))){r=new Retreat();for(int i=0;i<30;i++){now+=1000;is(good,Stage.NONE,"дерутся: "+good);}}
// Беда мелькнула и прошла.
r=new Retreat();is(pawns(1,true,4,2.5),Stage.NONE,"мелькнула");now+=1000;is(pawns(1,true,2,2.5),Stage.NONE,"прошла");now+=1500;is(pawns(1,true,4,2.5),Stage.NONE,"счёт заново");
// Все легли — бежать некому; один без пачки — не пачка.
r=new Retreat();now+=9000;is(pawns(5,true,4,0),Stage.NONE,"легли все");check(!losing(w(1,0,true,9,9,1,false,false,false,false,0,true,false,false,false)),"один");}}""")

    def test_does_not_run_back_and_forth(self):
        """Добежали — отдых, отдохнули — две минуты сами не бегут, что бы ни случилось. Дольше сорока секунд не бегут, дольше минуты не сидят."""
        run_java(self, HEAD + """
static void lose(){r=new Retreat();now+=1000000;is(pawns(1,true,4,2),Stage.NONE,"миг");now+=2000;is(pawns(1,true,4,2),Stage.RUN,"бегут");}
public static void main(String[] a){lose();
now+=5000;is(pawns(1,true,0,2),Stage.RUN,"погони нет, но не добежали");now+=5000;is(v(1,true,2,2,false,false,0,true,false,false),Stage.REST,"добежали");
now+=4000;is(v(1,true,0,2,false,false,0,true,true,false),Stage.REST,"отдышаться");now+=1000;is(v(1,true,0,2,false,false,0,true,true,false),Stage.NONE,"отдохнули");
long back=now;for(;now<back+AGAIN;now+=1000)is(pawns(1,true,8,1),Stage.NONE,"второй раз подряд не бегут");now+=3000;is(pawns(1,true,8,1),Stage.NONE,"миг");now+=2000;is(pawns(1,true,8,1),Stage.RUN,"через две минуты — снова");
lose();now+=RUN_LIMIT-1;is(pawns(1,true,4,2),Stage.RUN,"бегут");now+=1;is(pawns(1,true,4,2),Stage.NONE,"не дошли — дерутся");
lose();now+=1000;is(v(1,true,3,2,false,false,0,true,false,false),Stage.REST,"добежали");now+=REST_LIMIT-1;is(v(1,true,3,2,false,false,0,true,false,false),Stage.REST,"отдых");now+=1;is(v(1,true,3,2,false,false,0,true,false,false),Stage.NONE,"не дольше минуты");
lose();now+=1000;is(pawns(5,true,4,0),Stage.NONE,"легли на бегу");
// Случайные бои: за любые две минуты не больше одного отхода, и каждый кончается.
var rnd=new Random(11);for(int n=0;n<300;n++){r=new Retreat();now+=1000000;long ran=-AGAIN;Stage was=Stage.NONE;for(int i=0;i<900;i++){now+=1000;int dead=rnd.nextInt(6);View view=v(dead,rnd.nextBoolean(),rnd.nextInt(7),rnd.nextDouble()*4,false,false,0,rnd.nextInt(20)==0,rnd.nextInt(20)==0,false);Stage got=decide(r,view,now);if(got==Stage.RUN&&was==Stage.NONE){check(now-ran>=AGAIN,"чаще раза в две минуты");ran=now;}check(got==Stage.NONE||now-ran<=RUN_LIMIT+REST_LIMIT+2000,"не кончается");check(got!=Stage.ASK&&got!=Stage.FOLLOW,"пешки никого не спрашивают");was=got;}}}}""")

    def test_living_decides(self):
        """Живого спрашивают и ждут: ушли, если велел, побежал сам или лёг. Слово против — две минуты ни вопроса, ни бегства."""
        run_java(self, HEAD + """
static void ask(){r=new Retreat();now+=1000000;is(man(1,true,4,2,0),Stage.NONE,"миг");now+=2000;is(man(1,true,4,2,0),Stage.ASK,"отходим?");}
public static void main(String[] a){ask();
for(int i=0;i<20;i++){now+=1000;is(man(1,true,4,2,0),Stage.ASK,"сами не бегут");}r.ordered=true;now+=1000;is(man(1,true,4,2,0),Stage.RUN,"велел");
now+=1000;is(man(1,true,4,2,650),Stage.FOLLOW,"побежал в другую сторону — за ним");now+=1000;is(man(1,true,4,2,900),Stage.FOLLOW,"бежит");now+=1000;is(man(1,true,2,2,0),Stage.FOLLOW,"встал");now+=4000;is(man(1,true,2,2,0),Stage.NONE,"добежал");
ask();now+=1000;is(man(1,true,4,2,599),Stage.ASK,"отбежал от моба — не бегство");now+=1000;is(man(1,true,4,2,600),Stage.FOLLOW,"побежал сам");now+=1000;is(v(2,true,4,1,true,true,0,false,false,false),Stage.RUN,"лёг на бегу — туда, откуда пришли");
ask();now+=1000;is(v(2,true,4,1,true,true,0,false,false,false),Stage.RUN,"лёг, не ответив");now+=1000;is(v(2,true,1,1,true,true,0,true,false,false),Stage.REST,"добежали");
// Живой остался там: ждут двадцать секунд.
ask();r.ordered=true;now+=1000;is(man(1,true,4,2,0),Stage.RUN,"велел");now+=1000;is(v(1,true,0,2,true,false,0,true,false,true),Stage.REST,"ждут");now+=APART_LIMIT;is(v(1,true,0,2,true,false,0,true,false,true),Stage.NONE,"вернулись к нему");
ask();refuse(r,now);for(long end=now+AGAIN;now<end;now+=1000)is(man(1,true,6,1,0),Stage.NONE,"держимся");
// Не ответил, стало легче, снова плохо: вопрос — не чаще раза в минуту.
ask();long asked=now;now+=5000;is(man(1,true,1,2,0),Stage.ASK,"вопрос ещё в силе");now+=5000;is(man(1,true,1,2,0),Stage.NONE,"обошлось");for(;now<asked+ASK_AGAIN;now+=1000)is(man(1,true,4,2,0),Stage.NONE,"не пристаёт");now+=3000;is(man(1,true,4,2,0),Stage.ASK,"переспросил");
// «Отходим» без всякой беды и без пути: просто за ним.
r=new Retreat();r.ordered=true;is(w(3,0,false,1,1,3,true,true,false,false,0,false,false,false,false),Stage.FOLLOW,"по слову — всегда");
r=new Retreat();check(!troubled(r),"спокойно");refuse(r,now);now+=1000;is(man(1,true,4,2,0),Stage.NONE,"миг");now+=2000;is(man(1,true,4,2,0),Stage.ASK,"«бей» в мирное время вопроса не отменяет");
check(covers(90,100,1000)&&!covers(30,100,1000)&&!covers(90,600,1000)&&!covers(90,100,6000)&&!covers(90,Double.MAX_VALUE,0),"танк последним, но не до смерти");}}""")

    def test_living_runs_along(self):
        """Живой бежит туда же, куда пачка: это не бегство в сторону. Танк прикрывает, у точки встречают погоню и отдыхают вместе. Ушёл оттуда — его не ждут."""
        run_java(self, HEAD + """
static View along(double fled,boolean toward,boolean gathered,boolean apart){return new View(5,1,true,4,4,2,false,true,false,fled>0,fled,toward,true,gathered,false,apart,false,false);}
public static void main(String[] a){r.ordered=true;is(along(0,false,false,true),Stage.RUN,"велел");for(int i=0;i<8;i++){now+=1000;is(along(700+i*100,true,false,false),Stage.RUN,"бежит вместе");}now+=1000;is(along(1500,true,true,false),Stage.REST,"отдых, а не бег за ним");
now+=1000;is(along(1500,true,true,false),Stage.REST,"рядом");now+=1000;is(along(3000,false,true,true),Stage.NONE,"ушёл — за ним сразу");
r=new Retreat();now+=1000000;is(along(0,false,false,true),Stage.NONE,"миг");now+=2000;is(along(0,false,false,true),Stage.ASK,"вопрос");now+=1000;is(along(650,true,false,false),Stage.RUN,"побежал к точке, не ответив: отход со всеми правилами");
now+=1000;is(along(1500,false,false,true),Stage.FOLLOW,"свернул — за ним");
Point to=new Point(0,0,0);check(toward(to,1500,0,900,0)&&!toward(to,1500,0,1400,0)&&!toward(to,1500,0,1500,900)&&!toward(null,1500,0,0,0),"к точке или от неё");}}""")

    def test_back_for_the_fallen(self):
        """Отдохнули — назад к своим лежачим, если есть кому поднять; туда идут недолго, и отход на этом кончен."""
        run_java(self, HEAD + """
static View back(boolean gathered,boolean rested,boolean back,boolean reached){return new View(5,2,false,0,0,3,false,false,false,false,0,false,true,gathered,rested,false,back,reached);}
static void rest(){r=new Retreat();r.stage=Stage.REST;now+=1000000;r.since=now;}
public static void main(String[] a){rest();now+=BACK_LIMIT-1;is(back(true,false,true,false),Stage.REST,"отдых");now+=1;is(back(true,false,true,false),Stage.RETURN,"пешка ждёт реса две минуты: полминуты отдыха хватит");now+=5000;is(back(false,false,true,false),Stage.RETURN,"идут");now+=5000;is(back(false,false,true,true),Stage.NONE,"пришли");check(r.quietUntil>now,"сами снова не бегут");
rest();now+=REST_MIN;is(back(true,true,true,false),Stage.RETURN,"отдохнули раньше");now+=1000;is(back(true,true,false,false),Stage.NONE,"подняли или ушли в город");
rest();now+=REST_MIN;is(back(true,true,true,false),Stage.RETURN,"снова");now+=RETURN_LIMIT;is(back(true,true,true,false),Stage.NONE,"не дошли за срок");
rest();now+=BACK_LIMIT;is(back(true,false,false,false),Stage.REST,"возвращаться не к кому — обычный отдых");check(BACK_LIMIT+RUN_LIMIT+RETURN_LIMIT<=120000,"пешка дождётся");}}""")

    def test_once_more(self):
        """«Отходим» во время отдыха уводит дальше от мобов, а не к той же точке; некуда — за живым."""
        run_java(self, HEAD + """
static View rest(boolean way,boolean down){return new View(5,1,true,3,3,2,false,true,down,false,0,false,way,true,false,false,false,false);}
public static void main(String[] a){for(int i=0;i<3;i++){r=new Retreat();r.stage=Stage.REST;r.since=now;r.ordered=true;now+=1000;is(rest(i==0,i==2),i==0?Stage.RUN:i==1?Stage.FOLLOW:Stage.REST,"случай "+i);}
var points=List.of(new Point(0,0,0),new Point(700,0,0),new Point(1500,0,0),new Point(2200,0,0),new Point(3000,0,0));check(beyond(points,new Point(1500,0,0),3000,0).equals(points.subList(0,2)),"только дальше от боя");check(choose(beyond(points,new Point(1500,0,0),3000,0),List.of(0,0),1500,0,1900).x()==0,"новая точка");check(choose(beyond(points,new Point(0,0,0),3000,0),List.of(),0,0,1900)==null,"дальше некуда");}}""")

    def test_words(self):
        run_java(self, HEAD + """
static void all(Word want,String... lines){for(String s:lines)check(word(s)==want,s+": "+word(s)+" вместо "+want);}
public static void main(String[] a){
all(Word.RUN,"отходим","Отходим!","все назад","назад!!","валим","валим отсюда","бежим","уходим отсюда","отступаем","ретрит","run","fall back","retreat","othodim","да, отходим","ладно, валим","да, давай, отходим","ок отступаем");
all(Word.STAND,"не отходим","Не бежим!","держимся","стоим до конца","добиваем","рано ещё","деремся дальше","don't run","hold","не, держимся","нет, не отходим","да держимся","no, hold");
all(Word.YES,"да","ага","го","ok");all(Word.NO,"нет","не","не надо","no");
all(Word.NONE,"отходим?","валим рб","бежим на спот","бей","стой","назад к гк пойдем","да ладно","нет хила","уходим в лес","");}}""")

    def test_where(self):
        """Туда, откуда пришли: не под ноги и не через полмира, где спокойнее, а при равном — где мобы уже отстанут. Телепорт след обрывает."""
        run_java(self, HEAD + """
public static void main(String[] a){Trail t=new Trail();t.at(0,0,0);check(t.wants(0,0),"первая");t.add(0,0,0);for(int x=100;x<=1500;x+=100){t.at(x,0,0);if(t.wants(x,0))t.add(x,0,0);}
check(t.points().size()==6,"через триста шагов: "+t.points());
check(choose(t.points(),List.of(0,0,0,0,0,0),1500,0,1900).x()==0,"вход");check(choose(t.points(),List.of(2,1,1,0,0,0),1500,0,1900)==null||choose(t.points(),List.of(2,1,1,0,0,0),1500,0,1900).x()==300,"у входа злые мобы: "+choose(t.points(),List.of(2,1,1,0,0,0),1500,0,1900));
check(choose(t.points(),List.of(0,0,0,0,0,0),1500,0,1000).x()==600,"дальше предела не бегут");check(choose(t.points(),List.of(0,0,0,0,0,0),300,0,500)==null,"некуда");
t.at(1600,0,0);check(t.points().size()==6,"шаг");t.at(9000,0,0);check(t.points().isEmpty(),"телепорт");t.add(9000,0,0);t.at(9000,0,5);check(t.points().isEmpty(),"другой инстанс");
for(int i=0;i<50;i++)t.add(i*300,0,0);check(t.points().size()==16&&t.points().get(0).x()==34*300,"помнит последние");}}""")

    def test_in_the_world(self):
        """Настоящая обвязка на игрушечном мире: пачка пешки бежит сама, танк последним, кому велено стоять — стоит; пачка живого — только по слову; ключ выключен — ничего."""
        text = source("PartyRetreat")
        code = text[text.index("final class PhantomPartyRetreat"):].replace("final class PhantomPartyRetreat", "static final class PhantomPartyRetreat", 1).replace("org.l2jmobius.gameserver.entity.zone.", "")
        code = re.sub(r"(?<![\w.])(Point|Retreat|Stage|Trail|View|Word)\b", r"PhantomRetreatModel.\1", code)
        run_java(self, WORLD.replace("// MODEL", "static final class PhantomRetreatModel{" + model() + "}").replace("// CODE", code))

    def test_wiring(self):
        think = method("CompanionManager", "private void think(")
        self.assertLess(think.index("owner.getInstanceId() != phantom.getInstanceId()"), think.index("retreats(companion, template"))
        self.assertLess(think.index("retreats(companion, template"), think.index("PhantomSecondWindow.busyElsewhere("))
        self.assertLess(think.index("retreats(companion, template"), think.index("chooseEnemy("))
        self.assertIn("if ((!profession || CompanionRegroup.active(phantom)) && retreats(", think)
        hunter = method("HunterManager", "private void think(")
        self.assertLess(hunter.index("retreats(player, now)"), hunter.index("PhantomTactics.tick("))
        self.assertLess(hunter.index("PhantomPartyRetreat.running(player)"), hunter.index("PhantomFarLife.getInstance().isFar(player) && PhantomTactics.tick(player, hunter.template, now))"))
        order = method("CompanionManager", "public String order(")
        self.assertEqual(order.count("PhantomPartyRetreat.refuse(owner);"), 2)
        self.assertIn("PhantomPartyRetreat.refuse(owner);", method("PartyMind", "static void go("))
        route = method("Chat", "private boolean route(")
        self.assertLess(route.index("PhantomPartyRetreat.onChat(speaker, text)"), route.index("PhantomOrders.parse(text)"))
        # Выключено — ни один вход ничего не делает.
        for head in ("static Step step(", "static boolean active(", "static boolean returns(", "static boolean running(", "static void refuse(", "static boolean onChat("):
            self.assertIn("enabled()", method("PartyRetreat", head), head)

    def test_review_wiring(self):
        """Находки рецензии: на отдыхе ведущая пешка не отдаёт тик кача, лечат и слышат приказы на бегу, к лежачим идут, не хватая мобов."""
        leads = method("HunterManager", "private static boolean retreats(")
        self.assertEqual(leads.count("return false;"), 1)
        self.assertLess(leads.index("PhantomPartyRetreat.chaser(player)"), leads.index("PhantomCompanionManager.fight(player, chaser)"))
        self.assertIn("PhantomPartyRetreat.returns(owner)", method("PartyMind", "static boolean holds("))
        mate = method("CompanionManager", "private static boolean retreats(")
        follow = mate[mate.index("Step.FOLLOW"):mate.index("resetFollowPosition(")]
        self.assertLess(follow.index("PhantomSupport.healAway(phantom, template.getRole(), AWAY_HEAL, now)"), follow.index("follow(companion"))
        run = mate[mate.index("Step.RUN"):mate.index("// Добежали")]
        self.assertIn("PhantomSupport.healAway(phantom, template.getRole(), 0, now)", run)

    def test_heals_on_the_run(self):
        """Приказ исполняют и на бегу; «рес» ждёт, пока у тела мобы, и не пропадает; за живым лечат тех, кто плох."""
        support = source("Support")
        run_java(self, """import java.util.*;
class Player{int id;double hp=100;boolean dead;int x;Player(int i){id=i;}boolean isDead(){return dead;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}}class Monster{boolean isAlikeDead(){return false;}boolean isAggressive(){return true;}boolean isInCombat(){return false;}}
class PhantomTemplate{enum Role{HEALER,BUFFER}}class World{static Map<Integer,Player> all=new HashMap<>();static List<Monster> mobs=new ArrayList<>();static Player getPlayer(int id){return all.get(id);}static <T> List<T> getVisibleObjectsInRange(Player p,Class<T> c,int r){return (List<T>)mobs;}}
public class Check{static final int SUPPORT_RANGE=900;static final long ORDER_TIMEOUT=20000;static class State{int resTarget,healTarget;long resUntil,healUntil;}static State st=new State();static State state(Player p){return st;}static List<Player> party=new ArrayList<>();static String did="";static boolean cast;
static boolean casting(State s,Player p,long now){return cast;}static boolean orders(State s,Player p,long now){if(s.resTarget!=0&&now>s.resUntil)s.resTarget=0;if(s.resTarget!=0){did+="res";s.resTarget=0;return true;}if(s.healTarget!=0&&now>s.healUntil)s.healTarget=0;if(s.healTarget!=0&&p.calculateDistance2D(World.getPlayer(s.healTarget))<=900){did+="order";s.healTarget=0;return true;}return false;}
static List<Player> partyNearby(Player p){return party;}static boolean someoneBelow(List<Player> l,int hp){return l.stream().anyMatch(m->m.dead||m.hp<hp);}static boolean healNormally(State s,Player p,List<Player> l,long now){if(l.stream().anyMatch(m->m.dead))throw new AssertionError("сам не поднимает");did+="heal";return true;}static boolean standIn(Player p,long now){did+="stand";return true;}
""" + method("Support", "static boolean healAway(") + method("Support", "private static boolean calmBody(") + re.search(r"\tprivate static final int CALM_RANGE = \d+;", support).group() + """
static String go(Player p,int below,long now){did="";healAway(p,PhantomTemplate.Role.HEALER,below,now);return did;}static void is(String got,String want,String what){if(!got.equals(want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){Player h=new Player(1),me=new Player(2),body=new Player(3);body.dead=true;for(Player p:List.of(h,me,body)){World.all.put(p.id,p);party.add(p);}
me.hp=40;is(go(h,0,1),"","бежит к точке — сам не останавливается");is(go(h,50,1),"heal","за живым лечит того, кто плох");me.hp=70;is(go(h,50,1),"","царапина подождёт");is(go(h,100,1),"heal","на отдыхе лечит всех");
st.healTarget=2;st.healUntil=20000;is(go(h,0,2),"order","«хил» и на бегу");
World.mobs.add(new Monster());st.resTarget=3;st.resUntil=20000;for(long now=0;now<60000;now+=1000)is(go(h,0,now),"","у тела мобы");if(st.resTarget!=3)throw new AssertionError("приказ пропал");World.mobs.clear();is(go(h,0,60000),"res","чисто — поднял");
st.resTarget=3;st.resUntil=70000;body.x=2000;for(long now=60000;now<120000;now+=1000)go(h,0,now);body.x=100;is(go(h,0,120000),"res","тело далеко — ждал");st.healTarget=2;st.healUntil=121000;me.x=1500;for(long now=120000;now<180000;now+=1000)go(h,0,now);me.x=0;is(go(h,0,180000),"order","и «хил» дождался");}}""")

    def test_key_and_words(self):
        self.assertIn("\nPhantomPartyRetreat = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomParty.ini").read_text(encoding="utf-8"))
        self.assertIn('"PhantomPartyRetreat": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "partyretreat"]
        self.assertEqual((switch["file"], switch["key"], switch["bulk"]), ("PhantomParty.ini", "PhantomPartyRetreat", False))
        self.assertTrue(any("partyretreat" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        speech = source("Speech")
        lines = re.findall(r'partySay\([^;]*?"([^"]+)"(?: : "([^"]+)")?\);', source("PartyRetreat"))
        self.assertGreaterEqual(len(lines), 5)
        for line in {part for pair in lines for part in pair if part}:
            self.assertIn('EN.put("' + line + '"', speech)


WORLD = r"""import java.lang.ref.WeakReference;import java.util.*;import java.util.regex.*;import java.util.concurrent.*;
public class Check{
enum Intention{ACTIVE,ATTACK,MOVE_TO,CAST}enum ZoneId{SIEGE}enum Kind{TANK,WARRIOR,HEALER,ELDER,BUFFER,SHAMAN,BARD,MAGE}
record Location(int x,int y,int z){int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
static class WorldObject{static int ids;final int id=++ids;double x,y;int getObjectId(){return id;}int getX(){return (int)x;}int getY(){return (int)y;}int getZ(){return 0;}Player asPlayer(){return null;}double calculateDistance2D(WorldObject o){return Math.hypot(x-o.x,y-o.y);}}
static class AI{Intention intention=Intention.ACTIVE;Location to;Intention getIntention(){return intention;}}
static class Player extends WorldObject{final String name="p"+id;final Kind kind;final boolean alive;boolean dead,sits,fights,moves;double hp=100,mp=100;int inst;Party party;Player boss;boolean stays;final AI ai=new AI();Player(Kind k,boolean living,int at){kind=k;alive=living;x=at;}
Player asPlayer(){return this;}String getName(){return name;}WorldObject getTarget(){return null;}Party getParty(){return party;}boolean isInParty(){return party!=null;}boolean isDead(){return dead;}int getInstanceId(){return inst;}boolean isTeleporting(){return false;}int getLevel(){return 60;}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}double getCurrentMp(){return mp;}double getMaxMp(){return 100;}boolean isMoving(){return moves||ai.to!=null;}boolean isInCombat(){return fights;}boolean isOnEvent(){return false;}boolean isInOlympiadMode(){return false;}boolean isInDuel(){return false;}boolean isInsideZone(ZoneId z){return false;}boolean isCastingNow(){return false;}boolean isAttackingNow(){return false;}void abortCast(){}void stopMove(Object o){ai.to=null;}boolean isSitting(){return sits;}boolean isReviveRequested(){return false;}void sitDown(){sits=true;}void standUp(){sits=false;}void setRunning(){}AI getAI(){return ai;}
void go(double step){if(ai.to==null)return;double d=Math.hypot(ai.to.x-x,ai.to.y-y);if(d<=step){x=ai.to.x;y=ai.to.y;ai.to=null;return;}x+=(ai.to.x-x)/d*step;y+=(ai.to.y-y)/d*step;}}
static class Monster extends WorldObject{Player victim;double hp=100;Monster(int at,Player v){x=at;victim=v;}boolean isAlikeDead(){return hp<=0;}boolean isRaid(){return false;}boolean isRaidMinion(){return false;}boolean isChampion(){return false;}boolean isAggressive(){return true;}int getLevel(){return 60;}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}}
static class Party{final List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}boolean containsPlayer(Player p){return all.contains(p);}}
static class World{static final List<Monster> mobs=new ArrayList<>();static <T> List<T> getVisibleObjectsInRange(WorldObject p,Class<T> c,int r){return (List<T>)mobs.stream().filter(m->m.calculateDistance2D(p)<=r).toList();}}
static class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}int getHeight(int x,int y,int z){return z;}}
static class PhantomTemplate{Object getProfession(){return null;}}static class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate();}}
static class CompanionRegroup{static boolean active(Player p){return false;}}static class PhantomPartyConfig{static boolean PHANTOM_PARTY_RETREAT=true;static int PHANTOM_CATCH_UP_RANGE=2000;}
static class PhantomCompanionManager{static final List<String> said=new ArrayList<>();static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}static boolean living(Player p){return p.alive;}Player commanderOf(Player p){return p.boss;}boolean stays(Player p){return p.stays;}void leavePost(Player p){p.stays=false;}static boolean fighting(Monster m){return true;}static void calmDown(Player p){p.ai.intention=Intention.ACTIVE;}static void partySay(Player p,String s){said.add(s);}}
static class PhantomSecondWindow{static boolean visiting(Player p){return false;}}static class PhantomPartyRoster{static Kind kindOf(Player p){return p.kind;}}static class PhantomErrands{static String activity(Player p){return null;}}static class PhantomRaid{static PhantomRaid getInstance(){return new PhantomRaid();}String raidOf(Player p){return null;}}static class PhantomEvents{static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;}}
static class PhantomPartyMind{static final int WELL=80,HEALER_READY=60;}static class PhantomSupport{static boolean isSupport(PhantomTemplate t){return false;}static boolean raises(Player p){return p.kind==Kind.HEALER;}static boolean attacked(Player p){return World.mobs.stream().anyMatch(m->m.victim==p);}}
static class PhantomHunterOutfit{static WorldObject victimOf(Monster m){return m.victim;}}static class PhantomSpotWeights{static double health(Monster m){return 1;}}static class PhantomPartyTargets{static int price=1;static int need(double h,int above,boolean c,boolean r,int k){return price;}}
static class PhantomHunterManager{static boolean runRoute(Player p,Location to){p.ai.to=to;p.ai.intention=Intention.MOVE_TO;return true;}static void runTo(Player p,Location to){}}static class PhantomCompat{static boolean canMoveToTarget(GeoEngine g,int a,int b,int c,int x,int y,int z,int i){return true;}}static class PhantomPartyLead{static boolean hint(Player p){return p.party.all.stream().anyMatch(m->!m.alive&&m.boss==null);}}
// MODEL
// CODE
static long now=1000;static Party party;
static boolean revived;static Player man(Kind k,boolean living,Player boss){Player p=new Player(k,living,0);p.party=party;p.boss=boss;party.all.add(p);return p;}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(now+" "+what+" "+PhantomCompanionManager.said);}
/** Секунда: каждая пешка на ногах делает ход, бегущие проходят 180. */
static Map<Player,PhantomPartyRetreat.Step> second(Player boss){now+=1000;Map<Player,PhantomPartyRetreat.Step> steps=new HashMap<>();for(Player p:List.copyOf(party.all))if(!p.alive&&!p.dead)steps.put(p,PhantomPartyRetreat.step(p,boss,now));party.all.forEach(p->p.go(180));return steps;}
/** Пришли издалека, у мобов лёг лекарь, бьют пятеро. */
static void walk(Player boss){World.mobs.clear();for(int x=0;x<=1500;x+=150){for(Player p:party.all)p.x=x;second(boss);}for(int i=0;i<5;i++)World.mobs.add(new Monster(1500,party.all.get(1)));party.all.forEach(p->{p.hp=45;p.fights=true;});}
public static void main(String[] a){var RUN=PhantomPartyRetreat.Step.RUN;var NONE=PhantomPartyRetreat.Step.NONE;var REST=PhantomPartyRetreat.Step.REST;
// 1. Пачка пешки. Без живых — молча.
party=new Party();Player boss=man(Kind.WARRIOR,false,null),tank=man(Kind.TANK,false,boss),mage=man(Kind.MAGE,false,boss),healer=man(Kind.HEALER,false,boss),guard=man(Kind.WARRIOR,false,boss);guard.stays=true;walk(boss);
for(int i=0;i<5;i++)check(second(boss).values().stream().allMatch(s->s==NONE),"лекарь жив — дерутся");healer.dead=true;second(boss);var steps=second(boss);check(steps.values().stream().allMatch(s->s==NONE),"ещё не верят");steps=second(boss);
check(steps.get(boss)==RUN&&steps.get(mage)==RUN,"бегут: "+steps);check(steps.get(tank)==NONE,"танк прикрывает");check(steps.get(guard)==NONE,"велено стоять — стоит");
double ahead=0;int tankWent=0;for(int i=0;i<4;i++){steps=second(boss);if(tankWent==0&&steps.get(tank)==RUN){tankWent=i+1;ahead=tank.calculateDistance2D(mage);}}check(tankWent>0&&ahead>=400,"танк последним: "+ahead);
int rested=0;for(int i=0;i<20&&rested==0;i++){steps=second(boss);if(steps.get(mage)==REST)rested=i+1;}check(rested>0,"добежали");check(boss.calculateDistance2D(guard)>=700&&mage.x<800&&tank.x<800,"далеко от мобов: "+boss.x+" "+mage.x+" "+tank.x);check(PhantomPartyRetreat.active(boss)&&!PhantomPartyRetreat.running(mage),"отдыхают");
PhantomPartyRetreat.settle(mage,boss);check(mage.sits,"сидят");party.all.forEach(p->p.hp=100);PhantomPartyRetreat.settle(tank,boss);check(!tank.sits,"здоровому незачем");for(int i=0;i<6;i++)steps=second(boss);check(steps.values().stream().allMatch(s->s==NONE)&&!PhantomPartyRetreat.active(boss),"дальше как обычно");check(PhantomCompanionManager.said.isEmpty(),"говорить некому");
party.all.forEach(p->p.hp=20);for(int i=0;i<60;i++)check(second(boss).values().stream().noneMatch(s->s==RUN),"второй раз подряд не бегут");
// 2. Пачка живого: спрашивает и ждёт слова. Его слово помечается настоящими часами.
now=System.currentTimeMillis();
party=new Party();Player me=man(Kind.WARRIOR,true,null),one=man(Kind.MAGE,false,me),two=man(Kind.WARRIOR,false,me),bish=man(Kind.HEALER,false,me);two.stays=true;walk(me);check(!PhantomPartyRetreat.onChat(me,"да")&&!PhantomPartyRetreat.onChat(me,"держимся"),"вне беды — просто слова");bish.dead=true;for(int i=0;i<20;i++)check(second(me).values().stream().allMatch(s->s==NONE),"без слова не бегут");check(PhantomCompanionManager.said.equals(List.of("не вывозим, отходим?")),"спросили один раз");
check(PhantomPartyRetreat.onChat(me,"держимся"),"слышат");for(int i=0;i<30;i++)second(me);check(PhantomCompanionManager.said.equals(List.of("не вывозим, отходим?","ок, держимся")),"больше не спрашивают");
check(PhantomPartyRetreat.onChat(me,"отходим!")&&!two.stays,"по слову снялись все");steps=second(me);check(steps.get(one)==RUN&&steps.get(two)==RUN,"бегут: "+steps);PhantomPartyRetreat.refuse(me);steps=second(me);check(steps.get(one)==NONE,"«бей» — вернулись");
// Лёг сам — ждать некого.
now+=200000;me.dead=true;one.x=two.x=1500;PhantomPartyRetreat.onChat(me,"");for(int i=0;i<4;i++)steps=second(me);check(steps.get(one)==RUN,"хозяин лёг: "+steps);
// 3. Пешка-патилидер и живой гость: приказ не его, ему подсказывают.
party=new Party();Player lead=man(Kind.WARRIOR,false,null),guest=man(Kind.MAGE,true,null);guest.fights=true;check(PhantomPartyRetreat.onChat(guest,"отходим"),"подсказали, как взять лидера");
// 4. Легла половина, среди них живой, лекарь цел: отдохнули — ведущая пешка идёт к живому, хотя пешка ближе, и чужих мобов не берут.
now+=1000000;party=new Party();Player chief=man(Kind.WARRIOR,false,null),far=man(Kind.MAGE,true,null),cleric=man(Kind.HEALER,false,chief),other=man(Kind.WARRIOR,false,chief);walk(chief);World.mobs.clear();for(int i=0;i<9;i++)World.mobs.add(new Monster(1500,chief));far.dead=other.dead=true;far.x=1600;other.x=1400;for(int i=0;i<4;i++)steps=second(chief);check(steps.get(chief)==RUN,"легла половина: "+steps);
for(int i=0;i<30&&steps.get(chief)!=REST;i++)steps=second(chief);check(steps.get(chief)==REST&&chief.x<900,"отошли: "+chief.x);
// Погоня задела: бить обидчика, а не бежать на спот; погнался далеко — назад к точке; бежал — встал.
Monster hound=World.mobs.get(0);hound.x=chief.x+200;check(PhantomPartyRetreat.chaser(chief)==hound,"обидчик виден");double spot=chief.x;chief.x=spot+600;PhantomPartyRetreat.settle(chief,chief);check(chief.ai.to!=null&&chief.ai.to.x()<spot+200,"назад к своим");chief.x=spot;chief.ai.to=new Location(1500,0,0);chief.sits=false;PhantomPartyRetreat.settle(chief,chief);check(chief.ai.to==null&&chief.sits,"не добегает к толпе, а садится");
World.mobs.forEach(m->{m.victim=null;m.x=1500;});party.all.forEach(p->{if(!p.dead)p.hp=100;});chief.sits=cleric.sits=false;for(int i=0;i<8&&!PhantomPartyRetreat.returns(chief);i++)steps=second(chief);check(PhantomPartyRetreat.returns(chief)&&steps.get(cleric)==NONE,"идут за своими, лекарь следом");for(int i=0;i<20&&PhantomPartyRetreat.returns(chief);i++)second(chief);check(chief.calculateDistance2D(far)<=350,"у живого: "+chief.x);check(!PhantomPartyRetreat.active(chief),"дальше поднимают как обычно");
// Живой цел, а вокруг пешки толпа не по силам и живого среди лежачих нет — за ней не идут.
now+=1000000;party=new Party();chief=man(Kind.WARRIOR,false,null);cleric=man(Kind.HEALER,false,chief);other=man(Kind.WARRIOR,false,chief);Player third=man(Kind.MAGE,false,chief);walk(chief);World.mobs.clear();for(int i=0;i<9;i++)World.mobs.add(new Monster(1500,chief));other.dead=third.dead=true;for(int i=0;i<4;i++)steps=second(chief);check(steps.get(chief)==RUN,"бегут");World.mobs.forEach(m->m.victim=null);party.all.forEach(p->{if(!p.dead)p.hp=100;});for(int i=0;i<90;i++){second(chief);check(!PhantomPartyRetreat.returns(chief),"толпа не по силам");}
// Толпу у тела меряют ценой, а не головами: два обычных моба — пойдут, два тяжёлых — нет.
for(int price:new int[]{1,3}){now+=1000000;PhantomPartyTargets.price=1;party=new Party();chief=man(Kind.WARRIOR,false,null);cleric=man(Kind.HEALER,false,chief);other=man(Kind.WARRIOR,false,chief);third=man(Kind.MAGE,false,chief);walk(chief);other.dead=third.dead=true;for(int i=0;i<4;i++)steps=second(chief);check(steps.get(chief)==RUN,"бегут");World.mobs.subList(2,5).clear();World.mobs.forEach(m->m.victim=null);PhantomPartyTargets.price=price;party.all.forEach(p->{if(!p.dead)p.hp=100;});boolean went=false;for(int i=0;i<90;i++){second(chief);went|=PhantomPartyRetreat.returns(chief);}check(went==(price==1),"цена "+price+": "+went);}PhantomPartyTargets.price=1;
// Лежат двое, вокруг ближнего толпа: идут к дальнему и по дороге к ближнему не сворачивают. Подошёл моб к выбранному — не разворачиваются.
now+=1000000;party=new Party();chief=man(Kind.WARRIOR,false,null);cleric=man(Kind.HEALER,false,chief);other=man(Kind.WARRIOR,false,chief);third=man(Kind.MAGE,false,chief);walk(chief);other.dead=third.dead=true;other.x=1500;third.x=1500;third.y=1500;for(int i=0;i<4;i++)steps=second(chief);check(steps.get(chief)==RUN,"бегут");for(int i=0;i<4;i++)World.mobs.add(new Monster(1500,null));World.mobs.forEach(m->m.victim=null);party.all.forEach(p->{if(!p.dead)p.hp=100;});
boolean went=false;for(int i=0;i<90;i++){second(chief);if(PhantomPartyRetreat.returns(chief)){went=true;check(chief.ai.to==null||chief.ai.to.y()>1000,"свернул к недоступному: "+chief.ai.to);if(World.mobs.size()==9)for(int n=0;n<9;n++){Monster late=new Monster(1500,null);late.y=1500;World.mobs.add(late);}}}check(went&&chief.calculateDistance2D(third)<=350,"дошёл до выбранного: "+chief.x+" "+chief.y);
// 5. Живой бежит вместе с пачкой: отдых, а не бег за ним. Потом «отходим» ещё раз — дальше.
now=System.currentTimeMillis()+5000000;party=new Party();me=man(Kind.WARRIOR,true,null);one=man(Kind.MAGE,false,me);two=man(Kind.WARRIOR,false,me);for(int x=0;x<=3600;x+=150){for(Player p:party.all)p.x=x;World.mobs.clear();second(me);}for(int i=0;i<5;i++)World.mobs.add(new Monster(3600,one));party.all.forEach(p->p.fights=true);check(PhantomPartyRetreat.onChat(me,"отходим"),"велел");
for(int i=0;i<25&&steps.get(one)!=REST;i++){steps=second(me);if(me.x>2150){me.x-=180;me.moves=true;}else me.moves=false;check(steps.get(one)!=PhantomPartyRetreat.Step.FOLLOW,"бежит туда же: "+me.x);}check(steps.get(one)==REST,"отдыхают вместе: "+one.x);double first=one.x;check(PhantomPartyRetreat.onChat(me,"отходим"),"ещё раз");steps=second(me);check(steps.get(one)==RUN&&one.ai.to!=null&&one.ai.to.x()<first-500,"дальше прежнего: "+one.ai.to);
// 6. Та же хозяйка распустила старую группу на бегу и тут же позвала новых.
check(PhantomPartyRetreat.active(me),"старая группа отходит");
party.all.clear();me.party=null;
check(!PhantomPartyRetreat.active(me),"после распада пати");World.mobs.clear();me.fights=false;
party=new Party();me.party=party;party.all.add(me);
one=man(Kind.MAGE,false,me);one.x=me.x;
check(!PhantomPartyRetreat.active(me)&&!PhantomPartyRetreat.asks(me),"состояние до первого шага");
check(second(me).get(one)==NONE && one.ai.to==null,"новая группа побежала к прежнему укрытию");
check(!PhantomPartyRetreat.active(me)&&!PhantomPartyRetreat.asks(me),"активен старый отход");
one.fights=true;check(PhantomPartyRetreat.onChat(me,"отходим"),"приказ старой группе");one.fights=false;
party=new Party();me.party=party;party.all.add(me);one=man(Kind.MAGE,false,me);
check(!PhantomPartyRetreat.onChat(me,"держимся"),"новая пати не получала приказа об отходе");
check(second(me).get(one)==NONE && !PhantomPartyRetreat.active(me),"приказ не перенесён через чат");
// 7. Выключено.
PhantomPartyConfig.PHANTOM_PARTY_RETREAT=false;check(PhantomPartyRetreat.step(one,me,now)==NONE&&!PhantomPartyRetreat.onChat(me,"отходим")&&!PhantomPartyRetreat.active(me),"ключ выключен");}}"""


if __name__ == "__main__":
    unittest.main()
