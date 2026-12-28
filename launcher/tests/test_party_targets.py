# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Кто кого бьёт на обычном каче (docs/PHANTOMS.md, 4.222)."""
import unittest

if __package__:
    from .test_hunter_market_chat import run_java, source
else:
    from test_hunter_market_chat import run_java, source


def core():
    text = source("PartyTargets")
    return text[text.index("final class PhantomPartyTargets"):].replace("final class PhantomPartyTargets", "static final class PhantomPartyTargets", 1)


HEAD = "import java.util.*;\npublic class Check{\n"
HELP = """
static PhantomPartyTargets.Fighter f(int id,int x,int target){return new PhantomPartyTargets.Fighter(id,x,0,target,true);}
static PhantomPartyTargets.Mob mob(int id,int x,int need){return new PhantomPartyTargets.Mob(id,x,0,need,100,0,0,false);}
static PhantomPartyTargets.Mob mob(int id,int x,int need,int hp,int victim){return new PhantomPartyTargets.Mob(id,x,0,need,hp,victim,0,false);}
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
static long on(Map<Integer,Integer> r,int id){return r.values().stream().filter(v->v==id).count();}
"""


class PartyTargets(unittest.TestCase):
    def test_need(self):
        """Обычный — на одного, толстый — на двоих-четверых, чемпион дороже, РБ — на всех; не потянул один раз — в другой раз зовут."""
        run_java(self, HEAD + core() + HELP + """
public static void main(String[] a){is(PhantomPartyTargets.need(1,0,false,false,0),1,"обычный");is(PhantomPartyTargets.need(2,0,false,false,0),2,"x2");is(PhantomPartyTargets.need(4,0,false,false,0),3,"x4");is(PhantomPartyTargets.need(6,0,false,false,0),4,"x6");
is(PhantomPartyTargets.need(1,4,false,false,0),2,"выше на 4");is(PhantomPartyTargets.need(1,0,true,false,0),3,"чемпион");is(PhantomPartyTargets.need(1,0,false,false,1),2,"уже знают");is(PhantomPartyTargets.need(1,0,false,false,9),3,"не бесконечно");is(PhantomPartyTargets.need(1,0,false,true,0),Integer.MAX_VALUE,"рб");}}""")

    def test_closed_to_one(self):
        """За стеной для одного бойца. Даже если стреляет по нему, помогают другие."""
        run_java(self, HEAD + core() + HELP + """
public static void main(String[] a){
var lead=f(1,50,7);var dd=f(2,70,0);var fs=List.of(lead,dd);
var arrow=new PhantomPartyTargets.Mob(7,50,0,1,100,1,0,false,1);
var mobs=List.of(arrow,mob(8,200,1));
is(PhantomPartyTargets.assign(fs,mobs,2,true),Map.of(1,8,2,7),"стрелок не возвращается через самозащиту");
is(PhantomPartyTargets.together(fs,mobs,1,true,true),Map.of(2,7),"вместе добивают те, кто может подойти");
var quiet=new PhantomPartyTargets.Mob(7,50,0,1,100,0,0,false,1);
is(PhantomPartyTargets.assign(fs,List.of(quiet),2,true),Map.of(2,7),"до спокойного второй доберётся");}}""")

    def test_the_authors_cases(self):
        """Слова автора 2026-12-24: разные мобы, не толпой за полуживым, помочь тому, кто нарвался, на сильного — сразу вместе."""
        run_java(self, HEAD + core() + HELP + """
public static void main(String[] a){
// Трое бойцов, четыре обычных моба: каждый своего.
var r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,100,0),f(3,200,0)),List.of(mob(11,0,1),mob(12,100,1),mob(13,200,1),mob(14,300,1)),3,true);is(new HashSet<>(r.values()).size(),3,"разные мобы");
// Моба добивает один: остальные за ним не бегут, а берут своих.
r=PhantomPartyTargets.assign(List.of(f(1,0,11),f(2,50,0)),List.of(mob(11,0,1,50,1),mob(12,300,1)),2,true);is(r.get(2),12,"полуживого добьёт первый");
// Маг нарвался на чемпиона: свободные идут к нему, а не за новыми, хоть новые и ближе.
r=PhantomPartyTargets.assign(List.of(f(1,0,11),f(2,900,0),f(3,1000,0)),List.of(mob(11,0,3,80,1),mob(12,900,1),mob(13,1000,1)),3,true);is(on(r,11),3L,"все на чемпиона");
// Чемпион почти лёг — не срываются.
r=PhantomPartyTargets.assign(List.of(f(1,0,11),f(2,900,0)),List.of(mob(11,0,3,20,1),mob(12,900,1)),4,true);is(r.get(2),12,"добьёт сам");
// Сильного знают: идут сразу вместе; людей не хватает — не трогают, берут обычного.
r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,50,0),f(3,90,0)),List.of(mob(11,20,3)),3,true);is(on(r,11),3L,"вместе");
r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,50,0)),List.of(mob(11,20,3),mob(12,400,1)),2,true);is(on(r,11),0L,"вдвоём не лезут");is(on(r,12),1L,"а обычного берут");
// Не собирают со всех сторон: дальше круга пачки не берут, места кончились — не берут.
r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,0,0)),List.of(mob(11,1301,1)),2,true);is(r.size(),0,"далеко");
r=PhantomPartyTargets.assign(List.of(f(1,0,11),f(2,0,0)),List.of(mob(11,0,1,90,1),mob(12,50,1,90,9)),2,true);is(r.get(2),12,"сначала того, кто бьёт своего");
r=PhantomPartyTargets.assign(List.of(f(1,0,11),f(2,0,12),f(3,0,0)),List.of(mob(11,0,1),mob(12,0,1),mob(13,50,1)),2,true);is(r.containsKey(3),false,"больше не тянем");
r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,0,0)),List.of(new PhantomPartyTargets.Mob(11,50,0,1,100,0,3,false)),2,true);is(r.size(),1,"у всех рядом родня: берёт один, а не стоят");r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,0,0)),List.of(new PhantomPartyTargets.Mob(11,50,0,1,100,0,3,false),mob(12,400,1)),2,true);is(on(r,12),1L,"сперва того, кто один");is(on(r,11),0L,"родню не цепляют, пока есть другие");
// Поводок: далёкого от командира не берут и не держат, а бьющего своих — бьют.
r=PhantomPartyTargets.assign(List.of(new PhantomPartyTargets.Fighter(1,600,0,11,true,0,0,700)),List.of(mob(11,900,1)),1,true);is(r.size(),0,"за поводком");r=PhantomPartyTargets.assign(List.of(new PhantomPartyTargets.Fighter(1,600,0,0,true,0,0,700)),List.of(mob(11,900,1,90,1)),1,true);is(r.get(1),11,"отбивается и за поводком");
// Пауза: новых нет, но бьющего своих бьют. Спящего не трогают. Обессиленный нового не берёт.
r=PhantomPartyTargets.assign(List.of(f(1,0,0),f(2,0,0)),List.of(mob(11,50,1),mob(12,60,1,100,1)),2,false);is(on(r,11),0L,"пауза");is(r.get(1),12,"отбивается");
is(PhantomPartyTargets.assign(List.of(f(1,0,11)),List.of(new PhantomPartyTargets.Mob(11,0,0,1,100,0,0,true)),1,true).size(),0,"спящий");is(PhantomPartyTargets.assign(List.of(new PhantomPartyTargets.Fighter(1,0,0,0,false)),List.of(mob(11,0,1)),1,true).size(),0,"без сил");
// Лишний у своего моба идёт помогать, а тот, кого бьют, своего не бросает.
r=PhantomPartyTargets.assign(List.of(f(1,0,11),f(2,0,11),f(3,300,12)),List.of(mob(11,0,1,90,1),mob(12,300,2,90,3)),3,true);is(on(r,12),2L,"помог");is(r.get(1),11,"первый при своём");}}""")

    def test_gathering_for_a_champion(self):
        """На чемпиона собираются: занятые добивают своих, свободные не берут новых, потом идут вместе."""
        run_java(self, HEAD + core() + HELP + """
static Map<Integer,Integer> go(List<PhantomPartyTargets.Fighter> f,List<PhantomPartyTargets.Mob> m){return PhantomPartyTargets.assign(f,m,f.size(),true,0,0,99);}
public static void main(String[] a){var champ=mob(99,300,3);
var r=go(List.of(f(1,0,11),f(2,50,0),f(3,90,0)),List.of(mob(11,0,1,60,1),mob(12,60,1),champ));is(r,Map.of(1,11),"первый добивает, остальные ждут его");
r=go(List.of(f(1,0,0),f(2,50,0),f(3,90,0)),List.of(mob(12,60,1),champ));is(on(r,99),3L,"все свободны — все на чемпиона, хоть другой и ближе");
r=go(List.of(f(1,0,0),f(2,50,0),f(3,90,0)),List.of(mob(12,60,1,90,2),champ));is(r.get(2),12,"сперва отбивается тот, кого бьют");is(on(r,99),0L,"и без него не идут");
r=go(List.of(f(1,0,99),f(2,50,99),f(3,90,0)),List.of(mob(12,60,1),mob(99,300,3,80,1)));is(on(r,99),3L,"бой уже идёт — помогают");}}""")

    def test_hard_place_together(self):
        """Тяжёлое место: открывает один, остальные ждут, пока моб не вцепится, и бьют его вместе."""
        run_java(self, HEAD + core() + HELP + """
public static void main(String[] a){
var pack=List.of(f(1,0,0),f(2,50,0),f(3,90,0));
// Танк (1) идёт один, остальные ждут.
var r=PhantomPartyTargets.together(pack,List.of(mob(11,300,3),mob(12,600,3)),1,true,true);is(r,Map.of(1,11),"открывает танк");
// Моб вцепился — на него все, даже если рядом ближе другой.
r=PhantomPartyTargets.together(List.of(f(1,0,11),f(2,50,0),f(3,90,0)),List.of(mob(11,300,3,90,1),mob(12,60,3)),1,true,true);is(on(r,11),3L,"все на одного");
// Прибежали двое: сперва цель открывшего, а у открывшего её нет — кому меньше осталось.
r=PhantomPartyTargets.together(List.of(f(1,0,12),f(2,50,0)),List.of(mob(11,0,3,40,1),mob(12,0,3,90,1)),1,true,true);is(on(r,12),2L,"цель танка");
r=PhantomPartyTargets.together(List.of(f(1,0,0),f(2,50,0)),List.of(mob(11,0,3,40,2),mob(12,0,3,90,2)),1,true,true);is(on(r,11),2L,"добить слабого");
// Идёт к мобу и ещё не дошёл: цель не меняет, остальные ждут.
r=PhantomPartyTargets.together(List.of(f(1,0,12),f(2,50,0)),List.of(mob(11,10,3),mob(12,600,3)),1,true,true);is(r,Map.of(1,12),"начатое не бросает");
// Живому моба не выбирают; в паузе новых нет; слишком толстого вдвоём не открывают; из двух — с кем меньше родни.
is(PhantomPartyTargets.together(pack,List.of(mob(11,300,3)),1,false,true).size(),0,"живой решает сам");
is(PhantomPartyTargets.together(pack,List.of(mob(11,300,3)),1,true,false).size(),0,"пауза");
is(PhantomPartyTargets.together(List.of(f(1,0,0),f(2,50,0)),List.of(mob(11,300,3)),1,true,true).size(),0,"не по зубам");
r=PhantomPartyTargets.together(pack,List.of(new PhantomPartyTargets.Mob(11,100,0,3,100,0,4,false),mob(12,700,3)),1,true,true);is(r,Map.of(1,12),"крайнего");
// Живой танк ударил: моб ранен, а вцепиться ещё не успел.
r=PhantomPartyTargets.together(List.of(f(1,0,11),f(2,50,0)),List.of(mob(11,300,3,95,0)),1,false,true);is(on(r,11),2L,"за живым");
is(PhantomPartyTargets.together(List.of(f(2,0,0)),List.of(mob(11,0,3,90,2)),1,true,true).size(),0,"открывать некому");}}""")

    def test_rules_never_break(self):
        """Сто тысяч случайных драк: на моба не идёт больше нужного, начатых не бросают без причины, спящих не трогают, лишнего не берут."""
        run_java(self, HEAD + core() + HELP + """
public static void main(String[] a){var rnd=new Random(7);
for(int n=0;n<100000;n++){int fs=1+rnd.nextInt(8),ms=rnd.nextInt(9);List<PhantomPartyTargets.Mob> mobs=new ArrayList<>();for(int i=0;i<ms;i++)mobs.add(new PhantomPartyTargets.Mob(100+i,rnd.nextInt(2400)-1200,rnd.nextInt(2400)-1200,1+rnd.nextInt(4),1+rnd.nextInt(100),rnd.nextInt(3)==0?1+rnd.nextInt(fs):0,rnd.nextInt(3),rnd.nextInt(6)==0));
List<PhantomPartyTargets.Fighter> fighters=new ArrayList<>();for(int i=1;i<=fs;i++)fighters.add(new PhantomPartyTargets.Fighter(i,rnd.nextInt(800)-400,rnd.nextInt(800)-400,ms>0&&rnd.nextInt(2)==0?100+rnd.nextInt(ms):0,rnd.nextInt(5)>0));
boolean pull=rnd.nextInt(3)>0;var r=PhantomPartyTargets.assign(fighters,mobs,fs,pull);Map<Integer,Integer> before=new HashMap<>();for(var f:fighters)before.merge(f.target(),1,Integer::sum);
for(var m:mobs){long now=on(r,m.id());int was=before.getOrDefault(m.id(),0);boolean fresh=m.victim()==0&&was==0;
if(m.asleep()&&now>0)throw new AssertionError("спящий");if(!m.asleep()&&fresh&&now>0&&(!pull||now!=m.need()))throw new AssertionError("новый не по правилам: "+m+" "+now);
if(!m.asleep()&&now>m.need()&&now>was&&fighters.stream().filter(f->Objects.equals(r.get(f.id()),m.id())&&f.target()!=m.id()).anyMatch(f->m.victim()!=f.id()))throw new AssertionError("толпой: "+m+" было "+was+" стало "+now);}
for(var f:fighters){var own=mobs.stream().filter(m->m.id()==f.target()&&!m.asleep()).findFirst().orElse(null);if(own!=null&&own.victim()==f.id()&&!Objects.equals(r.get(f.id()),own.id()))throw new AssertionError("бросил того, кто его бьёт");}}}}""")


if __name__ == "__main__":
    unittest.main()
