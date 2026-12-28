# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Стиль и обязанности пачки (docs/PHANTOMS.md, 4.221): перебор всех составов и сценарии."""
import unittest

if __package__:
    from .test_hunter_market_chat import run_java, source
else:
    from test_hunter_market_chat import run_java, source

HEAD = """import java.util.*;
public class Check{
"""
HELP = """
static int ids;
static PhantomPartyPlan.Mate m(PhantomPartyPlan.Kind k,int level){return m(k,level,false,true);}
static PhantomPartyPlan.Mate m(PhantomPartyPlan.Kind k,int level,boolean human,boolean acts){
 boolean sup=k==PhantomPartyPlan.Kind.SHAMAN,res=(k==PhantomPartyPlan.Kind.HEALER||k==PhantomPartyPlan.Kind.ELDER||k==PhantomPartyPlan.Kind.BUFFER)&&level>=20;
 return new PhantomPartyPlan.Mate(++ids,k,level,human,acts,k==PhantomPartyPlan.Kind.TANK&&level>=24,sup,k==PhantomPartyPlan.Kind.SUMMONER,res,k==PhantomPartyPlan.Kind.MAGE&&level>=25,k==PhantomPartyPlan.Kind.DWARF);}
static List<PhantomPartyPlan.Mate> pack(int level,PhantomPartyPlan.Kind... kinds){List<PhantomPartyPlan.Mate> r=new ArrayList<>();for(var k:kinds)r.add(m(k,level));return r;}
/** Мобы твои («бей мою цель») или тяжёлые — играют по ролям; здесь первое, чтобы видеть и число мобов. */
static PhantomPartyPlan.Field even(int level){return new PhantomPartyPlan.Field(null,PhantomPartyPlan.Monsters.EVEN,false,false,level);}
static PhantomPartyPlan.Field field(PhantomPartyPlan.Monsters x,int level){return new PhantomPartyPlan.Field(null,x,true,false,level);}
static PhantomPartyPlan.Field word(PhantomPartyPlan.Style w){return new PhantomPartyPlan.Field(w,PhantomPartyPlan.Monsters.EVEN,true,false,60);}
static PhantomPartyPlan.Kind who(PhantomPartyPlan.Plan p,PhantomPartyPlan.Duty d){return p.who(d)==null?null:p.who(d).kind();}
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
"""


def core():
    text = source("PartyPlan")
    return text[text.index("final class PhantomPartyPlan"):].replace("final class PhantomPartyPlan", "static final class PhantomPartyPlan", 1)


class PartyPlan(unittest.TestCase):
    def test_every_pack_has_a_plan(self):
        """Все составы от двух до девяти из тринадцати ролей: стиль есть у каждого, и ни одна нужная обязанность не повисла."""
        run_java(self, HEAD + core() + HELP + """
static long seen;static PhantomPartyPlan.Kind[] all=PhantomPartyPlan.Kind.values();static PhantomPartyPlan.Mate[][] of=new PhantomPartyPlan.Mate[9][all.length];
static void walk(List<PhantomPartyPlan.Mate> pack,int from,int size){
 if(pack.size()==size){check(pack);return;}
 for(int i=from;i<all.length;i++){pack.add(of[pack.size()][i]);walk(pack,i,size);pack.remove(pack.size()-1);}}
static void check(List<PhantomPartyPlan.Mate> pack){seen++;
 for(var x:new PhantomPartyPlan.Monsters[]{PhantomPartyPlan.Monsters.HARD,PhantomPartyPlan.Monsters.BOSS}){var p=PhantomPartyPlan.plan(pack,field(x,60));boolean fight=pack.stream().anyMatch(PhantomPartyPlan::fights),healer=pack.stream().anyMatch(q->PhantomPartyPlan.healing(q)>0);
 if(p.style()==null||p.pull()<1||who(p,PhantomPartyPlan.Duty.LEADS)==null)throw new AssertionError(pack+" "+p);
 if((who(p,PhantomPartyPlan.Duty.HEALS)!=null)!=healer)throw new AssertionError("лечит: "+pack+" "+p);
 var boss=x==PhantomPartyPlan.Monsters.BOSS;
 if(!boss&&who(p,PhantomPartyPlan.Duty.OPENS)==null)throw new AssertionError("некому открыть: "+pack+" "+p);
 if((p.style()==PhantomPartyPlan.Style.BEHIND_TANK||p.style()==PhantomPartyPlan.Style.BEHIND_STURDY)&&who(p,PhantomPartyPlan.Duty.HOLDS)==null)throw new AssertionError("некому держать: "+pack+" "+p);
 if(pack.stream().anyMatch(q->PhantomPartyPlan.fights(q)&&PhantomPartyPlan.healing(q)<20)&&who(p,PhantomPartyPlan.Duty.LEADS)==PhantomPartyPlan.Kind.HEALER)throw new AssertionError("ведёт лекарь: "+pack+" "+p);
 if(p.who(PhantomPartyPlan.Duty.HOLDS)!=null&&p.who(PhantomPartyPlan.Duty.HOLDS)==p.who(PhantomPartyPlan.Duty.HEALS)&&pack.stream().filter(PhantomPartyPlan::fights).count()>1)throw new AssertionError("держит лекарь: "+pack+" "+p);}}
public static void main(String[] a){for(int level:new int[]{12,60}){for(var row:of)for(int i=0;i<all.length;i++)row[i]=m(all[i],level);for(int size=2;size<=(level==60?9:6);size++)walk(new ArrayList<>(),0,size);}
if(seen<490000)throw new AssertionError("составов "+seen);}}""")

    def test_scenarios(self):
        """Случаи, на которых замысел ломали: у каждого — что должно быть видно в игре."""
        run_java(self, HEAD + core() + HELP + """
public static void main(String[] a){
var K=new Object(){final PhantomPartyPlan.Kind T=PhantomPartyPlan.Kind.TANK,W=PhantomPartyPlan.Kind.WARRIOR,P=PhantomPartyPlan.Kind.POLEARM,D=PhantomPartyPlan.Kind.DAGGER,A=PhantomPartyPlan.Kind.ARCHER,M=PhantomPartyPlan.Kind.MAGE,S=PhantomPartyPlan.Kind.SUMMONER,H=PhantomPartyPlan.Kind.HEALER,E=PhantomPartyPlan.Kind.ELDER,B=PhantomPartyPlan.Kind.BUFFER,O=PhantomPartyPlan.Kind.SHAMAN,R=PhantomPartyPlan.Kind.BARD,G=PhantomPartyPlan.Kind.DWARF;};
var TANK=PhantomPartyPlan.Style.BEHIND_TANK;var STURDY=PhantomPartyPlan.Style.BEHIND_STURDY;var AFAR=PhantomPartyPlan.Style.FROM_AFAR;var ALONE=PhantomPartyPlan.Style.SUPPORTS_ONLY;
var HOLDS=PhantomPartyPlan.Duty.HOLDS;var OPENS=PhantomPartyPlan.Duty.OPENS;var HEALS=PhantomPartyPlan.Duty.HEALS;var LEADS=PhantomPartyPlan.Duty.LEADS;var RAISES=PhantomPartyPlan.Duty.RAISES;var MANA=PhantomPartyPlan.Duty.MANA;
// Полная пачка: держит танк, лечит биш, ману льёт старейшина, поднимает биш.
var p=PhantomPartyPlan.plan(pack(60,K.T,K.H,K.E,K.B,K.R,K.W,K.D,K.M,K.G),even(60));is(p.style(),TANK,"фулл");is(who(p,HOLDS),K.T,"держит");is(who(p,HEALS),K.H,"лечит");is(who(p,PhantomPartyPlan.Duty.SECOND_HEALS),K.E,"второй лечит");is(who(p,MANA),K.E,"мана");is(who(p,RAISES),K.H,"поднимает");is(who(p,PhantomPartyPlan.Duty.SECOND_HOLDS),K.W,"второй держит");is(who(p,PhantomPartyPlan.Duty.CONTROLS),K.M,"сон");is(who(p,PhantomPartyPlan.Duty.SPOILS),K.G,"спойл");is(p.pull(),5,"сколько");
// Танка нет: держит дестр, хоть магов трое. Кинжал магов не прикроет. Одни маги бьют сами.
p=PhantomPartyPlan.plan(pack(60,K.W,K.M,K.M,K.M,K.H),even(60));is(p.style(),STURDY,"дестр и маги");is(who(p,HOLDS),K.W,"держит дестр");
p=PhantomPartyPlan.plan(pack(60,K.D,K.M,K.M),even(60));is(p.style(),AFAR,"кинжал и маги");is(who(p,HOLDS),null,"никто не держит");is(who(p,LEADS),K.M,"ведёт дальний");
p=PhantomPartyPlan.plan(pack(60,K.M,K.M,K.E),even(60));is(p.style(),AFAR,"маг-пати");is(who(p,HEALS),K.E,"лечит старейшина");is(who(p,OPENS),K.M,"открывает маг");
p=PhantomPartyPlan.plan(pack(60,K.A,K.A,K.M,K.H),even(60));is(who(p,OPENS),K.A,"открывает лучник");
p=PhantomPartyPlan.plan(pack(60,K.S,K.A,K.E),even(60));is(p.style(),STURDY,"слуга держит");is(who(p,HOLDS),K.S,"слуга");
// Подмена лекаря: профет до 50-го лечит всерьёз, дальше — чем может; маг — только у новичков.
p=PhantomPartyPlan.plan(pack(45,K.W,K.B),even(45));is(who(p,HEALS),K.B,"профет лечит");is(p.pull(),2,"с лекарем двоих");p=PhantomPartyPlan.plan(pack(70,K.W,K.B),even(70));is(who(p,HEALS),K.B,"больше некому");is(p.pull(),1,"но лекарем не считается");
p=PhantomPartyPlan.plan(pack(28,K.W,K.M),even(28));is(who(p,HEALS),K.M,"маг с батл хилом");p=PhantomPartyPlan.plan(pack(60,K.W,K.M),even(60));is(who(p,HEALS),null,"в 60 уже нет");
// Новички: будущие биш и профет дерутся, а не кричат «нужен дд». Взрослые одни — кричат.
p=PhantomPartyPlan.plan(pack(10,K.H,K.B),even(10));if(p.style()==ALONE)throw new AssertionError("новички");p=PhantomPartyPlan.plan(pack(60,K.H,K.E,K.B),even(60));is(p.style(),ALONE,"саппорты одни");is(who(p,OPENS),K.B,"открывает профет");is(p.pull(),1,"по одному");
// Профет с молотом и хил: держит профет.
p=PhantomPartyPlan.plan(List.of(new PhantomPartyPlan.Mate(900,K.B,60,false,true,false,true,false,true,false,false),m(K.H,60)),even(60));is(p.style(),STURDY,"профет дерётся");is(who(p,HOLDS),K.B,"профет держит");
// Без танка и лекаря бойцов не штрафуют дважды.
is(PhantomPartyPlan.plan(pack(60,K.W,K.W,K.W),even(60)).pull(),3,"трое бойцов");is(PhantomPartyPlan.plan(pack(60,K.T,K.H),field(PhantomPartyPlan.Monsters.HARD,60)).pull(),1,"тяжёлый один");
// Рыцарь без Агрессии или слишком мелкий — не танк, но крепкий.
p=PhantomPartyPlan.plan(pack(15,K.T,K.M,K.M),even(15));is(p.style(),STURDY,"будущий танк");is(who(p,HOLDS),K.T,"держит он");p=PhantomPartyPlan.plan(List.of(m(K.H,64),m(K.T,55)),even(66));is(p.style(),STURDY,"мелкий танк");
// Живой: стоит без дела — обязанностей не держит; спину лекаря прикрывает пешка.
var idle=m(K.T,60,true,false);p=PhantomPartyPlan.plan(List.of(idle,m(K.W,60),m(K.H,60)),even(60));is(p.style(),STURDY,"живой танк отошёл");is(who(p,HOLDS),K.W,"держит воин");var me=m(K.T,60,true,true);p=PhantomPartyPlan.plan(List.of(me,m(K.W,60),m(K.H,60)),even(60));is(p.who(HOLDS),me,"танк — ты");is(who(p,PhantomPartyPlan.Duty.COVERS_HEALER),K.W,"спину прикрывает воин");
// Обычный кач: танк не нужен и всех за собой не водит. Тяжёлые мобы — уже по ролям.
var usual=field(PhantomPartyPlan.Monsters.EVEN,60);p=PhantomPartyPlan.plan(pack(60,K.T,K.M,K.W,K.H),usual);is(p.style(),PhantomPartyPlan.Style.SCATTERED,"обычный кач");is(p.pull(),3,"каждый своего");is(who(p,HEALS),K.H,"лекарь лечит всё равно");
is(PhantomPartyPlan.plan(pack(60,K.T,K.M,K.W,K.H),field(PhantomPartyPlan.Monsters.HARD,60)).style(),TANK,"на тяжёлых за танком");is(PhantomPartyPlan.plan(pack(60,K.M,K.H),usual).style(),AFAR,"один боец и хил");
// Слово игрока; невозможное слово не ломает пачку.
is(PhantomPartyPlan.plan(pack(60,K.T,K.M,K.H),word(PhantomPartyPlan.Style.SCATTERED)).style(),PhantomPartyPlan.Style.SCATTERED,"кач тут");is(PhantomPartyPlan.plan(pack(60,K.T,K.M,K.H),word(AFAR)).style(),AFAR,"маги сами");is(PhantomPartyPlan.plan(pack(60,K.W,K.M,K.H),word(TANK)).style(),STURDY,"танка нет");
// Паровоз: только пешки, только когда сошлось, с 43-го и с лекарем.
var train=new PhantomPartyPlan.Field(null,PhantomPartyPlan.Monsters.EVEN,true,true,60);var ALL=PhantomPartyPlan.Style.SCATTERED;is(PhantomPartyPlan.plan(pack(60,K.P,K.H,K.W),train).style(),PhantomPartyPlan.Style.TRAIN,"паровоз");is(PhantomPartyPlan.plan(pack(60,K.P,K.W,K.W),train).style(),ALL,"без лекаря нет");is(PhantomPartyPlan.plan(pack(40,K.P,K.H,K.W),new PhantomPartyPlan.Field(null,PhantomPartyPlan.Monsters.EVEN,true,true,40)).style(),ALL,"рано");
// Танк лёг — обязанность переходит.
var full=pack(60,K.T,K.P,K.W,K.H);full.remove(0);is(who(PhantomPartyPlan.plan(full,even(60)),HOLDS),K.W,"за танком — воин");}}""")


if __name__ == "__main__":
    unittest.main()
