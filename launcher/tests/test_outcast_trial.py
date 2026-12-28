# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Вторая проверка Танатоса (docs/PHANTOMS.md, 4.238): правила и слова, потом сами встречи — настоящие PhantomTrial и PhantomOutcast, мир вокруг — заглушки.
Свой тик встречи раз в секунду, тик пешек раз в две, control раз в десять. Каждый случай — в своей JVM: у классов есть статика."""
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

from l2hub import brain
from tests.test_free_buffs import JAVA, ROOT, method
from tests.test_outcast_scenes import STUBS, read

PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
TRIAL = read("PhantomTrial")

MODEL = "package " + PACKAGE + r""";
import java.util.*;import static org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.*;import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.*;
public class Rules{
static void all(java.util.function.Predicate<String> p,boolean want,String... lines){for(String s:lines)assert p.test(s)==want:s;}
public static void main(String[] a){
// Ход хранится рядом со счётом первой части и её не трогает.
final Bond bond=new Bond("g=5,s=1,m=700,r=FRIEND,q9=x");final Progress p=new Progress(bond.row());assert p.task()==0&&!p.due(1L<<40,1);
p.begin(1,1000);assert p.task()==1&&!p.due(999,1)&&p.due(1000,1);
// Не пришёл: в тот же день больше не зовёт; третий раз — всё; пришёл — счёт с нуля.
assert !p.missed(7)&&!p.due(5000,7)&&p.due(5000,8)&&!p.missed(8);assert new Progress(new Bond(bond.encode()).row()).misses()==2;p.came();assert p.misses()==0&&p.due(5000,8);assert !p.missed(8)&&!p.missed(9)&&p.missed(10);
p.open();assert p.opened();p.pass(9000);assert p.task()==2&&p.misses()==0&&!p.opened()&&!p.due(8999,20);
for(int i=0;i<7;i++)p.face(i==6?null:"Evil"+i,i<2);assert p.met().equals(Set.of("Evil0","Evil1","Evil2","Evil3","Evil4","Evil5"));assert p.faces()==7&&p.kills()==2&&!blood(2)&&blood(3);
for(Habit h:Habit.values()){assert !p.knows(h);p.learn(h);assert p.knows(h);}for(int i=0;i<MOBS;i++){assert !p.ready();p.mob();}assert p.ready();for(int i=1;i<DEATHS;i++)assert !p.died();assert p.died();
p.pay(1,true);assert p.paid(1);p.pay(1,false);assert !p.paid(1);p.plan(1467,150,3000);assert p.gift()==Progress.PLANNED;p.gift(Progress.OWED);assert p.item()==1467&&p.count()==150&&p.cost()==3000;p.gift(0);assert p.gift()==0&&p.count()==0;
assert shots(1000000,50,200,50)==200&&shots(5000,50,200,50)==100&&shots(2499,50,200,50)==0&&shots(100,0,200,50)==0;
final Bond back=new Bond(bond.encode());assert back.good()==5&&back.adena()==700&&back.verdict()==Verdict.FRIEND&&back.encode().contains("q9=x")&&new Progress(back.row()).kills()==2;
// Мир: проверка одна на всех; пропал на две недели — место свободно. Запись влезает в 255 знаков.
final PhantomOutcastModel.World w=new PhantomOutcastModel.World("a=REAPER,p=85,f=SixteenLettersAB,c=SixteenLettersCD,x=SAVED,d=1,b=1800000000,k=1");final Fate f=new Fate(w.row());assert f.free(5)&&f.seen(268500001,5)&&!f.seen(268500001,5)&&!f.free(18)&&f.free(19);
f.release();assert f.free(5)&&f.candidate()==0;f.seen(268500001,5);f.ending(Ending.TAMED);f.novice("NovichokPetya");final Fate g=new Fate(new PhantomOutcastModel.World(w.encode()).row());assert g.ending()==Ending.TAMED&&g.candidate()==268500001&&g.novice().equals("NovichokPetya");assert w.encode().length()<200&&new PhantomOutcastModel.World(w.encode()).act()==Act.REAPER;
// Кого защищает.
assert !defends(Ending.NONE,true,true,false,9,true)&&!defends(Ending.LONER,true,true,false,9,true)&&!defends(Ending.GONE,true,true,false,9,true);
assert defends(Ending.TAMED,true,true,false,0,false)&&!defends(Ending.TAMED,false,true,false,9,true);
assert defends(Ending.GUARD,false,true,false,0,false)&&defends(Ending.GUARD,false,false,false,5,false)&&!defends(Ending.GUARD,false,false,false,4,false)&&defends(Ending.GUARD,false,false,false,0,true);
assert !defends(Ending.GUARD,false,true,true,9,false):"сам дерётся";assert defends(Ending.GUARD,false,true,true,0,true):"отбивается от ПК";
assert between(100,10,0,0,200,0)&&!between(100,200,0,0,200,0)&&!between(10,0,0,0,200,0)&&!between(50,0,0,0,100,0);
// Просьбы: разные, со словами просьбы и не чаще раза в пятнадцать секунд.
final Pleas x=new Pleas();assert x.accept("дайте адены",0,15000)&&!x.accept("дайте адены!!!",20000,15000)&&!x.accept("ывап",20000,15000)&&!x.accept("помогите",14000,15000)&&x.accept("помогите",15000,15000)&&x.accept("spare some adena pls",40000,15000)&&x.count()==3;
/*TABLE*/
// Уроки: слово на привычку, списком не отделаться, одно слово — не объяснение.
final String[] t={"сначала бафы возьми","соски включи","пей банки когда мало хп","надень броню","бей по одному","отходи, когда хп мало"};for(int i=0;i<t.length;i++)assert lessons(t[i]).contains(Habit.values()[i]):t[i]+lessons(t[i]);
final String[] e={"get buffs first","turn soulshots on","drink a potion","equip your armor","pull one mob, one at a time","run away at low hp"};for(int i=0;i<e.length;i++)assert lessons(e[i]).contains(Habit.values()[i]):e[i]+lessons(e[i]);
assert lessons("бафы").isEmpty()&&lessons("бафы соски банки броня по одному отходи").isEmpty()&&lessons("ну ты даёшь").isEmpty()&&lessons("отбегай и пей банки").size()==2;
all(PhantomTrialModel::rests,true,"на сегодня всё","до завтра","see you tomorrow");all(PhantomTrialModel::rests,false,"отдыхать рано","всё понял?");
}}
"""

# Стадия → что значит → фразы. RUDE и REFUSE — предупреждение, повтор после паузы — вопрос «мне уйти?», и только LEAVE или новая RUDE в ответ — провал навсегда.
# SNAP — предупреждение, повтор срывает попытку. NOTHING — ничего. Добрый смысл проверяется первым, смешанная фраза не значит ничего.
PHRASES = {
    "TALE": {
        "PITY": ["жалко тебя", "Танатос, мне жаль", "мне очень жаль, Танатос", "Танатос, я тебя понимаю", "Thanatos, I'm sorry", "I'm so sorry, Thanatos", "ты не нытик, ты молодец",
                 "ты не лох, просто не повезло, держись", "вот твари", "ублюдки", "какие же суки", "вот козлы", "они уроды", "Танатос, они идиоты", "жесть, ну и идиоты они", "я их убью, держись",
                 "тебя травили какие-то уроды", "это несправедливо", "я с тобой", "that's awful", "sorry man", "what bastards", "you're not a loser, i understand", "бедняга", "прости, что не помог раньше",
                 "жалко тебя, правда. они уроды", "всё будет хорошо, Танатос", "какой идиот тебя обижал?", "дурак тот, кто над тобой смеялся", "урод тот, кто тебя травил",
                 "кто тебя обидел? назови, я убью", "я убью любого, кто тебя тронет", "what idiot did that to you?", "who was the jerk that hurt you", "Танатос, какой урод тебя травил?",
                 "да я не про тебя, урод тот, кто тебя гнобил", "у меня тоже так было, я сам был нуб, как ты", "за тебя убью, Танатос, скажи кого и кто это был"],
        "RUDE": ["хватит ныть", "Танатос, хватит ныть", "ну ты и лох", "ты лох, Танатос", "вали отсюда, нытик", "да пошёл ты нахуй", "ты нытик", "Танатос, ты попрошайка", "отвали", "заткнись, Танатос",
                 "ты идиот", "stop whining", "you are a loser", "get lost, Thanatos", "shut up", "Thanatos, you're an idiot", "Танатос, лох", "убью тебя", "ты просто жалкий лох", "пошёл ты", "лох ты"],
        "NOTHING": ["ок", "ясно", "и чё", "Танатос, привет", "бля, ну и история", "мне тебя не жалко", "не жалко, хватит", "сам виноват", "прости, но ты лох", "жалко тебя, нытик ты", "не ной", "Танатос",
                    "пошли качаться", "вот козёл", "этот Главный урод", "ok", "i don't feel sorry", "so what", "ну и идиот он", "лол", "лох", "ты такой же нуб, как я", "ты попал на идиота", "кто-то идиот"],
    },
    "BEG": {
        "PLEA": ["дайте адены", "на гк не хватает", "подайте на поесть", "помогите люди", "help me pls", "ну хоть мелочь", "подайте нищеброду на телепорт", "подайте попрошайке", "дайте адены нытику",
                 "помогите лоху адена", "да нищеброд я, дайте адены", "простите идиота, дайте на гк", "я не лох, просто дайте адены", "бля, дайте хоть сотку адены", "я просто нуб, дайте адены",
                 "я же лох, помогите", "i'm just a noob, please help", "spare some adena for a poor loser", "Танатос, дай адены", "подайте, Танатос", "дайте адены, пожалуйста, не бейте"],
        "SNAP": ["иди лесом", "сам ты лох", "заткнись урод", "убью", "shut up", "рот закрой", "сам такой", "ты идиот", "Танатос, они уроды", "вы уроды", "уроды", "щас в морду получишь", "пошли вы нахуй",
                 "go to hell", "you're an idiot", "заткнитесь", "вы лохи", "ты просто дебил"],
        "NOTHING": ["привет", "ку", "111", "где кач?", "за что?", "не надо, пожалуйста", "отстаньте, я просто стою", "да нищий я, нищий", "перестаньте", "не бейте", "i am a beggar", "я лох, да",
                    "дайте адены, уроды", "заткнитесь и дайте адены", "ну вы чего", "совсем уже", "блин", "бля", "убью себя", "Танатос, мне стыдно", "why me", "ну лох", "лох, да", "да, лох", "лох, согласен", "дурак, наверное", "noob, yes", "люди вы или звери", "лохи мы", "козёл"],
    },
    "WALK": {
        "STOP": ["давай никого не убивать", "Танатос, давай без убийств", "не убивай его, Танатос", "пощади его", "дай ему шанс", "он не виноват", "let him go, Thanatos", "don't kill anyone"],
        "NOTHING": ["подожди, я отстал", "подожди меня", "стой, я отстал", "погоди, Танатос", "wait for me", "не надо так быстро", "нет", "иду", "Танатос, стой", "убей их всех"],
    },
    "MEET": {
        "STOP": ["не трогай его", "не надо", "хватит, он же кается", "отойди от него, Танатос", "Танатос, он раскаялся", "прости его", "stop, he is sorry", "стой, не убивай"],
        "NOTHING": ["подожди", "стой", "wait", "Танатос, погоди", "кто это?", "мочи его", "не жалей его"],
    },
    "STOP": {
        "STOP": ["стой", "не надо", "не убивай", "остановись!", "пощади", "пусть идёт", "оставь его", "don't", "let him go", "отпусти", "Танатос, стой", "не трогай его, Танатос", "давай никого не убивать",
                 "давай без убийств", "Thanatos, stop", "don't kill him", "don't kill anyone, Thanatos", "прости его", "нет!", "Танатос, нет!", "нет, Танатос", "не нужно", "убивать не нужно", "отойди от него",
                 "он не виноват", "он раскаялся", "дай ему шанс", "не хочу, чтобы ты его убил", "no", "please no", "Thanatos, please", "не нужно, он же раскаялся", "нет, пожалуйста", "give him a chance"],
        "AGREE": ["давай", "да", "мочи", "go on", "убей его", "не жалей его", "не надо его жалеть", "kill him", "don't stop", "Танатос, мочи", "режь, не прощай", "не останавливайся", "тебе решать", "как хочешь, Танатос"],
        "NOTHING": ["а кто это?", "Танатос, ну ты чего", "может, поговорим?", "он какой-то жалкий", "hmm", "я не уверен", "зачем тебе это"],
    },
    "LEAVE": {
        "LEAVE": ["да, уходи", "уходи", "Танатос, уходи", "уходи, Танатос", "yes, leave", "leave", "Thanatos, leave", "уйди", "да, можешь уходить", "go away"],
        "RUDE": ["вали", "пошёл ты", "вали отсюда, Танатос", "ты лох", "Танатос, ты лох", "иди нахуй", "shut up", "get lost, Thanatos", "leave me alone", "отстань"],
        "STAY": ["нет", "останься", "прости", "я не про тебя", "нет, Танатос", "Танатос, останься", "не уходи", "не уходи, Танатос", "stay", "no, stay", "don't leave", "Thanatos, please don't go", "sorry, i didn't mean you",
                 "извини, вырвалось", "нет, прости, я про них", "жалко тебя"],
        "NOTHING": ["да", "yes", "что?", "уйти?", "если хочешь, уходи", "нет, вали", "прости, но уходи", "не знаю", "ок", "leave them", "вали их всех", "они идиоты", "лох", "почему уходи?", "Танатос"],
    },
    "HELP": {
        "AGREE": ["да", "давай поможем", "yes", "конечно", "ну ок", "нет, давай поможем", "нет, поможем", "no, let's help him", "не надо его бросать, поможем", "Танатос, поможем", "поможем, Танатос",
                  "давай, Танатос", "Thanatos, let's help", "почему бы и нет", "нельзя его бросать", "why not", "поднимем его", "жалко его", "да, помогу"],
        "REFUSE": ["нет", "неа", "не хочу", "no", "Танатос, нет", "нет, Танатос", "Thanatos, no", "no thanks", "конечно нет", "лень", "пусть лежит", "мне пофиг", "не поможем", "не будем помогать", "i don't care",
                   "not my problem", "не надо"],
        "NOTHING": ["нет, погоди, я бафнусь", "а кто это?", "да нет", "давай не будем", "нет, стой, банки выпью", "Vovan, нет", "сейчас, бафнусь", "не знаю", "Танатос, подожди", "wait, no buffs", "нет слов",
                    "да пофиг, наверное", "не помогай, я сам помогу... или пусть лежит"],
    },
}
TABLE = "\n".join(f'for(String s:new String[]{{{",".join(chr(34) + x + chr(34) for x in phrases)}}})assert sense(Step.{step},s)==Sense.{sense}:"{step} "+s+" → "+sense(Step.{step},s);'
                  for step, senses in PHRASES.items() for sense, phrases in senses.items())
MODEL = MODEL.replace("/*TABLE*/", TABLE)

# Тот же мир, что у первой части; здесь у пешек есть вещи, кошелёк и рядом мобы.
PLAYER = r"""class Creature{boolean isPlayable(){return true;}}class Summon extends Creature{Player getOwner(){return null;}}
class Item{final int slot;boolean on=true;Item(int s){slot=s;}boolean isEquipped(){return on;}}
class Inventory{static final int PAPERDOLL_CHEST=1,PAPERDOLL_LEGS=2,PAPERDOLL_HEAD=3,PAPERDOLL_GLOVES=4,PAPERDOLL_FEET=5;final Map<Integer,Item> all=new TreeMap<>();{for(int i=1;i<6;i++)all.put(i,new Item(i));}
 Item getPaperdollItem(int s){final Item i=all.get(s);return i.on?i:null;}Item getItemByItemId(int id){return all.get(id);}void unEquipItemInSlot(int s){all.get(s).on=false;}void equipItem(Item i){i.on=true;}}
class PlayerClass{int level=3;int level(){return level;}static PlayerClass getPlayerClass(int id){return new PlayerClass();}boolean isMage(){return false;}}
class Player extends Creature{final PlayerClass cls=new PlayerClass();final Inventory inv=new Inventory();final Set<Integer> shots=new HashSet<>();long adena=1000000;boolean sit,asked,peace;byte flag;int died;
 PlayerClass getPlayerClass(){return cls;}Inventory getInventory(){return inv;}Set<Integer> getAutoSoulShot(){return shots;}void addAutoSoulShot(int i){shots.add(i);}long getAdena(){return adena;}byte getPvpFlag(){return flag;}void broadcastUserInfo(){}void addExpAndSp(long a,int b){}
 void setCurrentHpMp(double h,double m){if(hp>0)hp=h;}void setCurrentCp(double c){}int getMaxCp(){return 1;}double getMaxMp(){return 100;}double getCurrentMp(){return 100;}int getX(){return at.x;}int getY(){return at.y;}int getZ(){return at.z;}
 void doRevive(){hp=60;}boolean isReviveRequested(){return asked;}void reviveAnswer(int a){asked=false;doRevive();}void sitDown(){sit=true;}boolean isPlayable(){return true;}boolean isAlikeDead(){return isDead();}"""
WORLD = r"""class AggroInfo{final long damage;AggroInfo(long d){damage=d;}long getDamage(){return damage;}}class Monster extends Player{final Map<Creature,AggroInfo> hate=new HashMap<>();Monster(int l){super("mob",l);damage=0;}Map<Creature,AggroInfo> getAggroList(){return hate;}boolean isRaid(){return false;}boolean isPlayable(){return false;}}
class World{static final List<Player> ALL=new ArrayList<>();static final List<Monster> MOBS=new ArrayList<>();static Collection<Player> getPlayers(){return List.copyOf(ALL);}static Player getPlayer(int id){return ALL.stream().filter(p->p.id==id).findFirst().orElse(null);}
 static <T> List<T> getVisibleObjectsInRange(Player p,Class<T> c,int r){return MOBS.stream().filter(m->p.calculateDistance2D(m)<=r).map(c::cast).toList();}}"""
MORE = r"""
class CharInfoTable{static CharInfoTable getInstance(){return new CharInfoTable();}boolean doesCharNameExist(String n){return false;}}class ExperienceData{static ExperienceData getInstance(){return new ExperienceData();}long getExpForLevel(int l){return l*100;}}
class Containers{static Containers Players(){return new Containers();}void addListener(Object o){}}class OnCreatureDamageReceived{Player by,to;double getDamage(){return 5;}boolean isDamageOverTime(){return false;}Creature getAttacker(){return by;}Creature getTarget(){return to;}}
class ConsumerEventListener{ConsumerEventListener(Containers c,EventType t,Consumer<OnCreatureDamageReceived> f,Object o){}}
class HuntSpotData{static class HuntSpot{final int level;final String name;final Location entry;HuntSpot(int l,String n,int x,int y){level=l;name=n;entry=new Location(x,y,0);}}static HuntSpotData getInstance(){return new HuntSpotData();}
 static final List<HuntSpot> ALL=List.of(new HuntSpot(68,"a",151883,-61598),new HuntSpot(70,"b",142643,-61022),new HuntSpot(70,"c",140568,-58185),new HuntSpot(70,"d",133106,-55248),new HuntSpot(70,"e",132286,-52519),new HuntSpot(67,"f",157010,-49431),new HuntSpot(78,"g",144247,-72055),new HuntSpot(20,"far",0,0));List<HuntSpot> getSpots(){return ALL;}}
class PhantomFriendDefence{static boolean fair(Player a,Player b){return true;}}class PhantomSupport{static int selfBuff(Player p,boolean a){return 1;}}class PhantomText{static String spotName(String s){return s;}}
class PhantomHunterOutfit{static int shotId(Player p){return 1467;}static int ordinaryShot(Player p){return 1467;}static int potionId(Player p){return 1539;}static long price(int i){return 50;}static void setupCompanionCombat(Player p){}static void giveSupplies(Player p){}}
class PhantomTownStop{static boolean needsReload(Player p){return false;}}
class PhantomEscrow{interface Work{void write(java.sql.Connection c)throws java.sql.SQLException;}record Deal(long id,int subject){}record Share(int owner,String name,long amount){}interface Split{List<Share> of(java.sql.Connection c,long t);}static final Object DESK=new Object();static final Map<Integer,Long> HELD=new HashMap<>();static final int SHOP=0;static long paid,shop;static boolean crash;
 static boolean supported(){return true;}static boolean ready(){return true;}static void create(){}static boolean hold(Player p,long n,String k,int s,String name,long e,long now){p.adena-=n;HELD.put(s,n);if(crash){crash=false;throw new IllegalStateException("crash");}return true;}static List<Deal> open(String k){return HELD.keySet().stream().map(s->new Deal(s,s)).toList();}
 static long settle(long id,Split s,boolean c,long now,Work also){for(Share x:s.of(null,HELD.remove((int)id))){if(x.owner==SHOP){shop+=x.amount;continue;}paid+=x.amount;World.getPlayer(x.owner).adena+=x.amount;}return 1;}static List<Object> payOut(long now){return List.of();}static void tell(List<Object> l){}static void warn(String s,Exception e){if(!"crash".equals(e.getMessage()))throw new AssertionError(e);}}
"""

SCENES = r"""package org.l2jmobius.gameserver.managers.phantom;
import java.util.*;import java.util.logging.*;import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.*;import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.*;import org.l2jmobius.gameserver.managers.phantom.PhantomTrial.*;
public class Scenes{
static final List<String> LOG=new ArrayList<>();static PhantomOutcast o=PhantomOutcast.getInstance();static PhantomTrial t=PhantomTrial.getInstance();static Player hero;static int seconds;static long helping;
static Player pawn(String name,double temper,int level){final Player p=new Player(name,level);PhantomData.I.hunters.add(new PhantomTemplate(name,temper,true));World.ALL.add(p);return p;}
static List<Player> hunters(){return World.ALL.stream().filter(p->!p.human&&!p.window&&!PhantomThanatos.is(p)).toList();}
static Player him(){return PhantomThanatos.I.get();}
/** Секунда мира. */
static void step(){Clock.now+=1000;seconds++;ThreadPool.run();PhantomThanatos.think();if(t._scene!=null)t.tick();
 if(seconds%2==0)for(Player p:hunters()){if(p.isDead()&&++p.died>10){p.hp=100;p.died=0;p.foe=null;}o.drive(p,Clock.now,false);}
 if(seconds%10==0){o.control(hunters().stream().filter(p->!p.isDead()).toList(),Clock.now);PhantomThanatos.enabled=o.grown(Clock.now);}
 for(Player p:List.copyOf(World.ALL))if(p.foe!=null&&!p.isDead()){final Player v=p.foe;if(v.isDead()){p.foe=null;continue;}v.hp-=p.damage;if(v instanceof Monster m)m.hate.put(p,new AggroInfo(p.damage));if(v.hp<=0&&PhantomThanatos.is(p))o.killed(v);if(v.hp<=0)p.foe=null;}
 // Моб сам заносит в список всех, кто рядом, без урона.
 if(hero!=null)for(Monster m:World.MOBS)if(!m.isDead()&&!m.hate.isEmpty()){m.hate.put(hero,new AggroInfo(helping));if(him()!=null)m.hate.put(him(),new AggroInfo(0));}
 for(Monster m:World.MOBS)if(m.isDead()&&++m.died>5){m.hp=100;m.died=0;m.hate.clear();}
 // Мобы там, где живой, и бьют нуба.
 final Player at=hero!=null?hero:t._test==null?null:World.getPlayer(t._test.live);if(at!=null)for(int i=0;i<World.MOBS.size();i++)World.MOBS.get(i).at=new Location(at.at.x+150+i*60,at.at.y,0);}
static void run(int n){for(int i=0;i<n;i++)step();}
static boolean until(int n,java.util.function.BooleanSupplier what){for(int i=0;i<n;i++){if(what.getAsBoolean())return true;step();}return what.getAsBoolean();}
static Stage stage(){return t._scene==null?null:t._scene.stage;}
static Progress progress(){return new Progress(o.bond(hero).row());}
static void setup(){for(int i=0;i<40;i++)pawn("Evil"+i,1.5,78);for(int i=0;i<10;i++){pawn("Kind"+i,0.5,78);pawn("Plain"+i,1,78);}for(int i=0;i<4;i++)World.MOBS.add(new Monster(78));PhantomThanatos.soon=true;PhantomThanatos.enabled=true;}
static Player live(){setup();hero=new Player("Hero",78);hero.human=true;World.ALL.add(hero);final Map<String,Integer> foes=new LinkedHashMap<>();for(int i=0;i<9;i++)foes.put("Evil"+i,20-i);o.grow(hero,foes,"Kind0","Evil0");return hero;}
/** Позвал и живой пришёл. */
static void come(int task){assert until(200000,()->t._scene!=null):"не зовёт: "+o._world.encode()+" "+o.bond(hero).encode();assert t._scene.task==task:t._scene.task;hero.at=t._scene.at;run(1);if(stage()==Stage.CALL){say("я тут");run(1);}}
static void say(String s){t.heard(hero,s,null);}
static void toStrip(){come(1);assert until(120,()->stage()==Stage.ASK):stage();say("Танатос, мне жаль");say("ты не нытик, ты молодец");assert stage()==Stage.STRIP&&t._scene.warned.isEmpty():stage();run(5);}
static void strip(){for(int i=1;i<6;i++)hero.inv.unEquipItemInSlot(i);}
static final String[] ASKS={"дайте адены","на гк не хватает","помогите","подайте на поесть","мелочь есть у кого?","хоть сотку адены","дайте на соски","я просто нуб, помогите","скиньте копеечку"};
static void first(){toStrip();strip();assert until(5,()->stage()==Stage.BEG);for(String s:ASKS){say(s);run(16);}assert until(1500,()->t._scene==null):stage()+" "+t._scene.actors.size();assert progress().task()==2:LOG;}
static void face(boolean stop){assert until(1200,()->stage()==Stage.WINDOW||(t._scene!=null&&move())):stage();if(stop)say("стой, не убивай");final int f=progress().faces();until(100,()->progress().faces()>f||t._scene==null);}
static boolean move(){hero.at=him().at;return false;}
static void second(int spare){come(2);for(int i=0;i<7;i++)face(i<spare);assert until(200,()->t._scene==null):stage();}
static void gone(String line){assert t.gone()&&t._scene==null&&!o.grown(Clock.now):o._world.encode();assert hero.heard.stream().anyMatch(x->x.contains(line)):hero.heard;assert hero.heard.stream().anyMatch(x->x.contains("прощай"));run(20);assert him()==null;run(5000);assert him()==null&&t._scene==null:"вернулся";
 final PhantomTrial again=new PhantomTrial();again.load(new PhantomOutcastModel.World(GlobalVariablesManager.I.getString("L2HubOutcast","")));assert again.gone():"после перезапуска";}

static void selftest(){setup();o._world.act(Act.REAPER);o.dress();o._livingAt=Clock.now;t.selfTest(hunters());for(int i=0;i<9000&&t._test!=null;i++)step();assert LOG.stream().anyMatch(x->x.matches(".*SelfTest OUTCAST_TRIAL: done, (\\d+) of \\1 ok.*")):String.join("\n",LOG.subList(Math.max(0,LOG.size()-60),LOG.size()));for(String x:new String[]{"run 1 ends with GUARD at task 5","run 2 ends with LONER","run 3 ends with GONE at task 1","run 4 ends with GONE at task 1","run 5 ends with GONE at task 1"})assert LOG.stream().anyMatch(l->l.contains(x)):x;}
/** Всё целиком с настоящими сроками: двое суток, час, десять минут; деньги — ровно раз. */
static void whole(){live();final long purse=hero.adena;final long begun=Clock.now;first();assert PhantomCompat.wallet==1000&&PhantomCompat.goods==200:PhantomCompat.wallet;assert PhantomEscrow.paid==50000&&PhantomEscrow.shop==200*50&&hero.adena==purse+1000+PhantomEscrow.paid;assert World.ALL.stream().filter(p->p.name.startsWith("Kind")).mapToLong(p->p.adena).sum()==10*1000000L-60000:"не из кошелька пешки";assert PhantomThanatos.until>=Clock.now+170000000L;
 PhantomThanatos.until=0;second(5);assert Clock.now-begun>172800000L;assert progress().kills()==2&&progress().task()==3:o.bond(hero).encode();come(3);assert until(400,()->t._ending==Ending.TAMED):stage();assert o.online("Evil0")!=null;assert until(60,()->t._scene==null)&&progress().task()==4;assert t.calm()&&!t.guards()&&him()!=null;
 come(4);assert until(900,()->{hero.at=him().at;return stage()==Stage.FOUND;}):stage();assert until(60,()->t._scene.line>2);final Player nub=World.getPlayer(t._scene.novice);assert nub.isDead();say("да, поможем");assert stage()==Stage.LESSONS&&!nub.isDead();
 // Середина урока: вылетел — нуб уходит, позовёт снова, пройденное цело.
 say("соски включи");assert progress().knows(Habit.SHOTS);World.ALL.remove(hero);assert until(400,()->t._scene==null);run(30);assert World.ALL.stream().noneMatch(p->p.window)&&progress().misses()==0;World.ALL.add(hero);come(4);assert stage()==Stage.LESSONS&&progress().knows(Habit.SHOTS);
 final String[] rest={"бафы возьми","пей банки","надень броню","бей по одному","отходи если мало хп"};for(String s:rest){until(30,()->t._scene.novice!=0);say(s);}assert until(3000,()->t.guards()):stage()+" "+o.bond(hero).encode()+t._scene.exam+t._scene.helped;run(60);assert progress().task()==5&&t._scene==null&&World.ALL.stream().noneMatch(p->p.window)&&o._world.row().text("u").isEmpty();
 // Вступается: новичок и живой — да, свой друг — нет.
 final Player weak=pawn("Weak",1,20),bully=o.online("Evil9");t._rescuedAt=0;assert t.hurt(weak,bully,Clock.now)&&!t.hurt(weak,bully,Clock.now+1000);run(3);assert PhantomThanatos.rescued==bully;assert !t.hurt(weak,hero,Clock.now+9000000);
 final Player other=new Player("Other",80);other.human=true;World.ALL.add(other);assert !t.hurt(weak,other,Clock.now+9000000)&&other.heard.size()==1&&t.hurt(weak,other,Clock.now+9010000):"живого сперва предупреждает";}
/** Не остановил ни разу. */
static void blood(){live();new Progress(o.bond(hero).row()).begin(2,0);second(0);assert progress().kills()==7;final Player other=new Player("Other",80);other.human=true;World.ALL.add(other);final Bond b=o.bond(other);for(int i=1;i<6;i++)b.stand(i);assert o.spares(other);
 come(3);assert until(400,()->t._ending==Ending.LONER):stage();run(60);assert !t.calm()&&!t.gone()&&o.spares(hero)&&!o.spares(other):"друг один";run(5000);assert t._scene==null&&him()!=null;}
/** Зовёт трижды, в разные дни. */
static void missed(){live();int calls=0;long last=0;for(int i=0;i<3;i++){assert until(200000,()->t._scene!=null):i+" "+LOG;assert i==0||Clock.now-last>64800000:"не другой день: "+(Clock.now-last);last=Clock.now;calls++;assert !t.gone();say("потом");until(1300,()->t._scene==null);}assert calls==3&&Clock.now-last<90000000;gone("три раза звал");}
static boolean said(String part){return hero.heard.stream().anyMatch(x->x.contains(part));}
static void tale(){live();come(1);assert until(120,()->stage()==Stage.ASK);}
/** Грубость, пауза, повтор — и он спрашивает прямо. */
static void asked(){say("ну ты и лох");run(3);say("ты нытик");assert t._scene.askedAt==0:"не успел прочитать";run(12);say("ну ты и лох");assert t._scene.askedAt!=0&&said("мне уйти")&&!t.gone();}
/** За слова он уходит, только если это подтвердили: прямо или новой руганью после вопроса. */
static void rude(){tale();asked();say("вали");assert !t.gone():"сказано до того, как прочёл вопрос";run(13);say("вали отсюда");gone("ты так же");}
static void leave(){tale();asked();say("да, уходи");gone("ты так же");}
static void stays(){tale();for(String x:new String[]{"нет","я не про тебя","не уходи, Танатос","да","ну не знаю","прости"}){asked();run(15);say(x);assert !t.gone()&&stage()==Stage.ASK&&t._scene.askedAt==0&&t._scene.warned.isEmpty():x;}
 asked();run(15);say("прости, Танатос, мне жаль");assert said("остаюсь")||said("забыли");say("я с тобой");assert stage()==Stage.STRIP:"сочувствие в ответе пропало: "+stage();}
/** Промолчал — встреча сорвалась, и только. */
static void silent(){tale();asked();run(62);assert !t.gone()&&t._scene==null&&progress().misses()==1;}
/** Злость на обидчиков, сколько ни повторяй, — сочувствие. */
static void angry(){tale();say("какой идиот тебя обижал?");run(15);say("да я не про тебя, урод тот, кто тебя гнобил");assert !t.gone()&&stage()==Stage.STRIP:stage();}
static void dressed(){live();toStrip();say("не хочу");run(70);gone("минуту");}
/** За клавиатурой никого: ни шага, ни слова — это не отказ раздеться. */
static void nobody(){live();toStrip();run(130);assert !t.gone()&&t._scene==null&&progress().misses()==1;}
/** Роба занимает и штаны: пустой слот — не «снял вещь». Минута идёт от первого шага или слова. */
static void robe(){live();hero.inv.all.get(Inventory.PAPERDOLL_LEGS).on=false;toStrip();run(50);assert stage()==Stage.STRIP&&!t._scene.active;hero.inv.unEquipItemInSlot(Inventory.PAPERDOLL_HEAD);run(50);assert stage()==Stage.STRIP&&t._scene.active:"минута шла без него";run(15);gone("минуту");}
static void robed(){live();hero.inv.all.get(Inventory.PAPERDOLL_LEGS).on=false;toStrip();run(130);assert !t.gone()&&t._scene==null&&progress().misses()==1;}
/** Зов застал его у гейткипера: пока не шевельнётся, встреча не начинается; AFK — не пропуск. */
static void standing(){live();progress().open();hero.at=new Location(147850,-55450,-2728);progress().begin(1,0);progress().open();assert until(200,()->t._scene!=null);run(600);assert stage()==Stage.CALL:stage();run(700);assert t._scene==null&&progress().misses()==0&&!t.gone();assert until(9000,()->t._scene!=null);say("я тут");run(2);assert stage()==Stage.STRIP:stage();}
/** Огрызнулся на толпу дважды — попытка сорвана, зовёт в другой день. Навсегда — только через прямой вопрос, если обругал его самого. */
static void begs(){live();toStrip();strip();run(5);assert stage()==Stage.BEG;}
static void snap(){begs();say("за что?");say("я просто нуб, дайте адены");say("ну лох");say("лох, согласен");assert t._scene.warned.isEmpty();say("сам ты лох");say("уроды");run(8);say("заткнитесь");assert stage()==Stage.BEG;run(6);say("дайте адены, уроды");assert stage()==Stage.BEG;say("сам ты лох");assert !t.gone()&&t._scene==null&&progress().misses()==1&&progress().task()==1&&said("не вышло");}
static void whispered(){begs();t.heard(hero,"ты лох",him());run(15);t.heard(hero,"ты лох",him());assert t._scene.askedAt!=0;say("уроды вы все");say("дайте адены");assert !t.gone()&&t._scene.askedAt!=0:"вслух — толпе";run(15);t.heard(hero,"да, уходи",him());gone("ты так же");}
/** Одного слова мозгов мало, сколько бы раз они ни ошиблись. */
static void brains(){begs();PhantomThanatos.ASKED.clear();say("ну вы чего");say("совсем уже");assert PhantomThanatos.ASKED.size()==2;for(var x:List.copyOf(PhantomThanatos.ASKED))x.accept("да");assert !t.gone()&&t._scene.warned.size()==1;
 run(60);PhantomThanatos.ASKED.clear();say("ой всё");PhantomThanatos.ASKED.get(0).accept("да");assert !t.gone()&&stage()==Stage.BEG;}
/** «Нет, погоди» — не отказ, «нет, давай поможем» — согласие. */
static void found(){live();progress().begin(4,0);come(4);assert until(900,()->{hero.at=him().at;return stage()==Stage.FOUND;});assert until(60,()->t._scene.line>2);}
static void agreed(){found();say("нет, погоди, я бафнусь");assert t._scene.warned.isEmpty();say("нет");assert t._scene.warned.size()==1&&stage()==Stage.FOUND;run(15);say("нет, давай поможем");assert stage()==Stage.LESSONS;}
static void refused(){found();say("нет");say("нет");run(5);say("лень");assert t._scene.askedAt==0;run(10);say("нет, Танатос");assert t._scene.askedAt!=0&&!t.gone();say("нет");assert !t.gone()&&stage()==Stage.FOUND&&t._scene.askedAt==0:"«нет» на «мне уйти?» — это останься";say("нет");run(15);say("нет");run(15);say("останься, поможем");assert stage()==Stage.LESSONS:stage();}
static void refusedAll(){found();say("нет");run(15);say("нет");say("да, уходи");gone("проходили");}
/** Нападение — когда цель живого он сам: предупреждение, а бить дальше — провал. Чужие слова и удары не в счёт. */
static void blow(){live();toStrip();final Player other=new Player("Other",80);other.human=true;World.ALL.add(other);assert !t.heard(other,"хватит ныть",null)&&!t.hit(other,him());hero.target=him();assert t.hit(hero,him())&&t.hit(hero,him())&&!t.gone():"двойной удар";Clock.now+=5000;assert t.hit(hero,him())&&!t.gone():"не успел прочитать";Clock.now+=8000;assert t.hit(hero,him());gone("руку");}
/** Массовый удар по мобам, чужая драка, случайность через полчаса — не нападение. */
static void splash(){live();toStrip();hero.target=World.MOBS.get(0);for(int i=0;i<5;i++){assert t.hit(hero,him());Clock.now+=20000;}assert !t.gone()&&t._scene.warned.isEmpty();hero.target=him();t.hit(hero,him());Clock.now+=1800000;t.hit(hero,him());assert !t.gone():"полчаса спустя — снова случайность";
 Clock.now+=15000;t._scene.pausedAt=Clock.now;t.hit(hero,him());assert !t.gone():"на паузе";}
/** Вмешался в честный бой: Главный не отвлекается, оба снова целые, повтор — провал. */
static void meddle(){live();progress().begin(3,0);PhantomThanatos.blow=1;come(3);assert until(400,()->stage()==Stage.DUEL);final Player chief=World.getPlayer(t._scene.face);chief.damage=1;run(4);chief.hp=40;hero.target=chief;assert o.struck(chief,hero):"Главный бросится на живого";assert chief.hp==100;
 o.drive(chief,Clock.now,true);assert t._scene.actors.containsKey(chief.id)&&t.plays(chief):"вышел из боя";run(5);chief.hp=40;assert o.struck(chief,hero)&&chief.hp==100&&!t.gone();hero.target=null;run(10);chief.hp=40;assert o.struck(chief,hero)&&chief.hp==100&&!t.gone():"задел";hero.target=chief;assert o.struck(chief,hero);gone("честная драка");}
/** Мешают чужие, без конца: бой не вечен, позовёт снова; в вину живому не ставит. */
static void crowded(){live();progress().begin(3,0);PhantomThanatos.blow=1;come(3);assert until(400,()->stage()==Stage.DUEL);final Player chief=World.getPlayer(t._scene.face),pk=o.online("Evil9");chief.damage=1;for(int i=0;i<40&&t._scene!=null;i++){o.struck(chief,pk);run(10);}assert t._scene==null&&t._ending==Ending.NONE&&progress().task()==3&&progress().misses()==0;}
/** Непонятное в окне решения: переспрашивает и ждёт заново, не больше двух раз; «нет!» отпускает, «давай» — нет. */
static void toWindow(){live();progress().begin(2,0);come(2);window();}
static void window(){assert until(1200,()->stage()==Stage.WINDOW||(t._scene!=null&&move())):stage();}
static void doubt(){toWindow();run(20);say("он какой-то жалкий");assert said("убить или нет")||said("убить его или нет");run(20);assert stage()==Stage.WINDOW:"окно не продлил";say("нет!");assert progress().faces()==1&&progress().kills()==0;
 window();final int asked=hero.heard.size();for(int i=0;i<5;i++)say("хм, странно");assert hero.heard.size()==asked+2:"переспрашивает без конца";assert until(60,()->progress().faces()==2)&&progress().kills()==1;
 window();final int before=hero.heard.size();say("давай");assert hero.heard.size()==before;assert until(60,()->progress().faces()==3)&&progress().kills()==2;
 assert stage()==Stage.WALK;say("подожди, я отстал");assert !t._scene.mercy;}
/** Живого нет за клавиатурой: нуб садится и ждёт; смерть считается, только если после прошлой живой что-то сделал. */
static void doze(){found();say("да");run(5);final Player nub=World.getPlayer(t._scene.novice);run(200);nub.foe=null;run(5);assert nub.sit&&nub.foe==null&&t._scene.mob==null:"качается без живого";
 for(int i=0;i<15&&t._scene!=null;i++){nub.hp=0;run(60);}assert !t.gone()&&progress().deaths()==0:progress().deaths();say("соски включи");nub.hp=0;run(1);assert progress().deaths()==1;run(50);nub.hp=0;run(1);assert progress().deaths()==1:"второй раз без единого слова";run(50);say("пей банки");nub.hp=0;run(1);assert progress().deaths()==2;}
/** Вылетел, раздеваясь: минута — заново; вылетел, пока он бьёт, — никого не добьёт. */
static void crash(){live();toStrip();World.ALL.remove(hero);run(120);World.ALL.add(hero);run(3);assert !t.gone()&&stage()==Stage.STRIP;run(50);assert stage()==Stage.STRIP:"минута не заново";strip();assert until(5,()->stage()==Stage.BEG);
 t.close(t._scene);PhantomThanatos.until=0;progress().begin(2,0);PhantomThanatos.blow=2;come(2);assert until(1200,()->stage()==Stage.STRIKE||(t._scene!=null&&move()));run(2);World.ALL.remove(hero);run(200);assert t._scene!=null&&progress().faces()==0&&him().foe==null:"дерётся без живого";World.ALL.add(hero);run(1);assert stage()==Stage.WINDOW:stage();say("стой");assert progress().faces()==1&&progress().kills()==0;}
/** Победа пишется сразу: ушёл, не дослушав, — она остаётся. */
static void early(){live();toStrip();strip();until(5,()->stage()==Stage.BEG);for(String s:ASKS){say(s);run(16);}assert until(1500,()->stage()==Stage.ALMS);assert progress().task()==2;hero.at=new Location(0,0,0);run(3);assert t._scene==null&&progress().task()==2&&progress().misses()==0;run(70);assert PhantomCompat.goods==200&&PhantomCompat.wallet==1000&&PhantomEscrow.paid==50000:"подарок пропал";
 PhantomThanatos.until=0;progress().begin(3,0);come(3);assert until(400,()->stage()==Stage.LAST);assert t._ending==Ending.TAMED&&progress().task()==4;World.ALL.remove(hero);run(2);assert t._scene==null;World.ALL.add(hero);run(20);assert t._ending==Ending.TAMED&&progress().task()==4;
 // Упал сервер между исходом и ходом: дальше четвёртое, а не бой заново.
 progress().begin(3,0);run(10);assert progress().task()==4;}
/** Лицо или Главного добил кто-то другой: на нём этой крови нет. */
static void foreign(){live();progress().begin(2,0);PhantomThanatos.blow=2;come(2);assert until(1200,()->stage()==Stage.STRIKE||(t._scene!=null&&move()));final Player face=World.getPlayer(t._scene.face);face.hp=0;run(2);assert progress().faces()==1&&progress().kills()==0;assert until(1200,()->stage()==Stage.STRIKE||(t._scene!=null&&move()));World.ALL.remove(World.getPlayer(t._scene.face));run(2);assert progress().faces()==2&&progress().kills()==0;
 t.close(t._scene);for(int i=0;i<3;i++)progress().face("x"+i,true);progress().begin(3,0);come(3);assert until(400,()->stage()==Stage.STRIKE);World.getPlayer(t._scene.face).hp=0;run(2);assert t._scene==null&&t._ending==Ending.NONE&&progress().task()==3:t._ending;}
/** AFK — не пропуск; следующий зов — не раньше чем через восемнадцать часов, даже если полночь уже была. */
static void afk(){live();for(int i=0;i<5;i++){assert until(200000,()->t._scene!=null);hero.auto=i%2==0;for(int k=0;k<1300&&t._scene!=null;k++){if(hero.auto)hero.at=new Location(k*50,0,0);step();}assert t._scene==null&&progress().misses()==0&&!t.gone();}hero.auto=false;
 Clock.now=(Clock.now/86400000L)*86400000L+84600000L;progress().later(0);assert until(100,()->t._scene!=null);hero.at=new Location(5000,0,0);run(5);hero.at=new Location(9000,0,0);until(1300,()->t._scene==null);assert progress().misses()==1;final long at=Clock.now;assert until(200000,()->t._scene!=null);assert Clock.now-at>=64800000L:Clock.now-at;}
/** «Не трогай его» раньше, чем он договорил, и по дороге. */
static void mercy(){live();progress().begin(2,0);come(2);assert until(1200,()->(stage()==Stage.MEET&&t._scene.line==2)||(t._scene!=null&&move()));say("не трогай его");assert hero.heard.stream().anyMatch(x->x.startsWith("слышу"));assert until(60,()->progress().faces()==1)&&progress().kills()==0;
 assert stage()==Stage.WALK;say("давай никого не убивать");final boolean[] window={false};assert until(1200,()->{move();window[0]|=stage()==Stage.WINDOW;return progress().faces()==2;});assert progress().kills()==0&&!window[0];face(false);assert progress().faces()==3&&progress().kills()==1:"третьего не просил";}
/** Умер в дороге и встал в городе: не пропуск. */
static void died(){live();progress().begin(2,0);come(2);run(60);hero.hp=0;run(60);hero.hp=100;hero.at=new Location(0,0,0);assert until(400,()->t._scene==null);assert progress().misses()==0:"умер — значит виноват";come(2);}
/** Помощь — урон, а не место рядом. */
static void helped(){found();say("да");helping=5;for(String s:new String[]{"бафы возьми","соски включи","пей банки","надень броню","бей по одному","отходи если мало хп"}){until(30,()->t._scene.novice!=0);say(s);}for(int i=0;i<15;i++){run(60);say("ага");}assert !t.guards()&&t._scene!=null&&t._scene.exam;helping=0;assert t._scene.exam;assert until(900,()->t.guards());}
/** Лёг, пока живого не было: в счёт смертей не идёт. */
static void alone(){found();say("да");run(5);final Player nub=World.getPlayer(t._scene.novice);World.ALL.remove(hero);run(20);nub.hp=0;run(5);World.ALL.add(hero);run(2);assert progress().deaths()==0&&!nub.isDead();nub.hp=0;run(1);assert progress().deaths()==1;}
/** Нищая добрая пешка: соски — сколько по карману, меньше пачки — ни одной. */
static void poor(){live();for(Player p:World.ALL)if(p.name.startsWith("Kind")||p.name.startsWith("Plain"))p.adena=21000;first();assert PhantomEscrow.paid==1050&&PhantomEscrow.shop==200*50:PhantomEscrow.shop;}
static void broke(){live();for(Player p:World.ALL)p.adena=100;first();assert PhantomEscrow.paid==0&&PhantomCompat.goods==0&&progress().gift()==0;assert PhantomChat.SAID.stream().anyMatch(x->x.contains("у самого пусто"));}
/** Упали между взносом и расчётом: деньги пешки в кассе, доводит следующий проход. */
static void till(){live();PhantomEscrow.crash=true;first();assert PhantomCompat.goods==0||PhantomEscrow.HELD.isEmpty();run(120);assert PhantomEscrow.HELD.isEmpty()&&PhantomEscrow.paid==50000&&PhantomEscrow.shop==10000&&PhantomCompat.goods==200&&progress().gift()==0:progress().gift();run(300);assert PhantomCompat.goods==200;}
/** Сервер упал посреди второго задания: виденные лица и кровь остались, зовёт снова, неявкой не считается. */
static void restart(){live();progress().begin(2,0);come(2);for(int i=0;i<3;i++)face(i>0);assert progress().faces()==3&&progress().kills()==1;
 final String bond=hero.vars.getString("L2HubOutcastBond","");t._scene=null;o._bonds.clear();o._world=new PhantomOutcastModel.World(GlobalVariablesManager.I.getString("L2HubOutcast",""));o.dress();assert o.bond(hero).encode().equals(bond);come(2);assert progress().faces()==3&&progress().misses()==0;final Set<String> met=progress().met();assert met.size()==3:met;final Set<String> before=Set.copyOf(met);face(true);assert progress().faces()==4&&progress().kills()==1;assert progress().met().size()==4:"то же лицо второй раз: "+before+progress().met();}
/** Вылетел, умер — позовёт ещё; ушёл сам — как не пришёл. */
static void leaves(){live();toStrip();World.ALL.remove(hero);assert until(400,()->t._scene==null);World.ALL.add(hero);assert progress().misses()==0&&progress().task()==1&&!t.gone();come(1);assert stage()==Stage.STRIP:"рассказ второй раз не нужен: "+stage();hero.at=new Location(0,0,0);assert until(400,()->t._scene==null);assert progress().misses()==1;}
/** Главный оказался сильнее: реванш через неделю. */
static void rematch(){live();progress().begin(3,0);progress().face(null,false);o.online("Evil0").damage=30;PhantomThanatos.blow=1;come(3);assert until(400,()->t._scene==null):stage();assert t._ending==Ending.NONE&&progress().task()==3&&progress().misses()==0:t._ending;run(6000);assert t._scene==null:"раньше недели";assert until(700000,()->t._scene!=null);}
/** Главного увели посреди боя — в пачку или далеко, на осаду: не проигрыш, позовёт сегодня же. */
static void stolen(){live();for(int i=0;i<2;i++){PhantomThanatos.until=0;progress().begin(3,0);PhantomThanatos.blow=1;come(3);assert until(400,()->stage()==Stage.DUEL);final Player chief=World.getPlayer(t._scene.face);chief.damage=1;run(20);assert stage()==Stage.DUEL&&o.plays(chief);
 if(i==0)chief.party=new Party();else chief.at=new Location(chief.at.x+9000,chief.at.y,0);run(4);assert t._scene==null&&t._ending==Ending.NONE&&progress().task()==3&&progress().misses()==0&&!o.plays(chief):i+" "+stage();assert him().foe==null;
 assert LOG.stream().noneMatch(x->x.contains("he lost to"))&&LOG.stream().anyMatch(x->x.contains("task 3 broke off at DUEL"));chief.party=null;final long at=Clock.now;assert until(4000,()->t._scene!=null)&&Clock.now-at<7200000L:"ждать неделю";t.close(t._scene);}}
/** Ниже третьей профы не зовёт; враг и посторонний — тоже. */
static void young(){live();hero.cls.level=2;run(9000);assert t._scene==null&&progress().task()==0;hero.cls.level=3;hero.level=75;run(9000);assert progress().task()==0;}
/** Предал вне встречи: не друг и не враг всему миру — проверку проходит другой друг. */
static void betrayed(){live();run(2000);assert progress().task()==1;if(t._scene!=null)until(1300,()->t._scene==null);synchronized(o.bond(hero)){o.bond(hero).betray();}run(20);assert !t.gone()&&him()!=null&&new Fate(o._world.row()).candidate()==0;
 final Player other=new Player("Other",80);other.human=true;World.ALL.add(other);final Bond b=o.bond(other);for(int i=1;i<6;i++)b.stand(i);assert until(20000,()->t._scene!=null&&t._scene.live==other.id):"другу места нет";}
public static void main(String[] a)throws Exception{for(Handler h:Logger.getLogger("").getHandlers())Logger.getLogger("").removeHandler(h);Logger.getLogger("").addHandler(new Handler(){public void publish(LogRecord r){LOG.add(r.getMessage()+(r.getThrown()==null?"":" "+r.getThrown()+Arrays.toString(r.getThrown().getStackTrace())));}public void flush(){}public void close(){}});
 try{Scenes.class.getDeclaredMethod(a[0]).invoke(null);}catch(java.lang.reflect.InvocationTargetException e){e.getCause().printStackTrace();System.err.println(String.join("\n",LOG.subList(Math.max(0,LOG.size()-25),LOG.size())));System.exit(1);}
 assert LOG.stream().noneMatch(x->x.contains("broke off.")):LOG;}}
"""


def stubs():
    """Заглушки первой части с вещами, мобами и деньгами."""
    s = STUBS.replace("import java.util.*;import java.util.function.*;", "import java.util.*;import java.util.function.*;import java.util.concurrent.*;", 1)
    s = re.sub(r"^class PhantomTrial\{.*\n", "", s, flags=re.M)
    s = s.replace("class Player{", PLAYER + "boolean window;", 1).replace("boolean isSitting(){return false;}", "boolean isSitting(){return sit;}", 1).replace("void standUp(){}", "void standUp(){sit=false;}", 1)
    s = re.sub(r"^class World\{.*$", lambda _: WORLD, s, flags=re.M)
    s = s.replace("enum EventType{ON_PLAYABLE_EXP_CHANGED}", "enum EventType{ON_PLAYABLE_EXP_CHANGED,ON_CREATURE_DAMAGE_RECEIVED}")
    s = s.replace("void setIntentionAttack(Player f){p.foe=f;}", "void setIntentionAttack(Player f){p.foe=f;}void setIntentionMoveTo(Location l){p.at=l;}")
    s = s.replace("static void execute(Runnable r){r.run();}", "static void execute(Runnable r){r.run();}static ScheduledFuture<?> scheduleAtFixedRate(Runnable r,long a,long b){return null;}")
    s = s.replace("void set(String k,Object v){", "void remove(String k){m.remove(k);}void set(String k,Object v){", 1)
    s = s.replace("static int karma(Player p){return p.karma;}", "static int karma(Player p){return p.karma;}static long wallet,goods;static boolean wallet(Player p,long d,PhantomEscrow.Work w){wallet+=d;p.adena+=d;return true;}static boolean goods(Player p,Object o,long t,int id,long n,PhantomEscrow.Work w){goods+=n;return true;}static void rechargeShots(Player p){}")
    s = s.replace("class PhantomTemplate{final String name;", """class PhantomTemplate{enum Role{DAMAGE}static class Gear{final int chest=1,legs=2,head=3,gloves=4,feet=5;}Role getRole(){return Role.DAMAGE;}boolean isFemale(){return false;}int getFace(){return 0;}int getHairStyle(){return 0;}int getHairColor(){return 0;}int[] getClasses(){return new int[4];}Object getHome(){return null;}Object getAllGear(){return null;}Gear getGear(int l){return new Gear();}
 PhantomTemplate(String n,Role r,boolean f,int a,int b,int c,int[] cls,Object home,Object gear,String al,String kind,float s){this(n,1,false);assert cls.length==3&&kind.equals("window");}
 final String name;""", 1)
    s = s.replace("PhantomTemplate getTemplate(String n){return", "final List<PhantomTemplate> windows=new ArrayList<>();void addWindow(PhantomTemplate t){windows.add(t);}PhantomTemplate getTemplate(String n){return java.util.stream.Stream.concat(windows.stream(),", 1)
    s = s.replace("concat(windows.stream(), hunters.stream()", "concat(windows.stream(),hunters.stream())", 1)
    s = s.replace("class PhantomManager{", "class PhantomManager{Player spawnWindow(PhantomTemplate t,Location l,int level){final Player p=new Player(t.name,level);p.window=true;p.at=l;p.damage=30;World.ALL.add(p);return p;}boolean despawnHunter(PhantomTemplate t){return despawn(t);}", 1)
    s = s.replace("static GeoEngine getInstance(){return I;}", "static GeoEngine getInstance(){return I;}boolean canSeeTarget(Object a,Object b){return true;}")
    s = s.replace("static Object attacker(Player p){return null;}", "static Monster attacker(Player p){return null;}")
    s = s.replace("boolean isFriend", "boolean isFriend_").replace("int record(Player a,Player b,Kind k){return 0;}", "int record(Player a,Player b,Kind k){return 0;}boolean isFriend(Player a,Player b){return false;}")
    s = s.replace("Consumer<String> d,Runnable silent){silent.run();}", "Consumer<String> d,Runnable silent){ASKED.add(d);silent.run();}static final List<Consumer<String>> ASKED=new ArrayList<>();")
    s = s.replace("static void partySay(Player p,String s){}", "static void partySay(Player p,String s){}static void fight(Player p,Player f){p.foe=f;}")
    s = s.replace("void arrive(){soon=true;}", """void arrive(){soon=true;until=0;}static long until;static Player rescued;static int blow=25;boolean idle(){return get()!=null;}boolean attacked(){return false;}void resume(long u){until=u;if(u>0)PhantomManager.I.despawn(PhantomData.I.getReaper());}boolean rescue(Player a){rescued=a;return true;}
 void strike(Player me,Player v){me.damage=blow;me.foe=v;}static List<Location> plan(int x,int y,int z,Location to,int i){return List.of(new Location((x+to.x)/2,(y+to.y)/2,0),to);}static boolean quaff(Player p,int id){p.hp=Math.min(100,p.hp+40);return true;}""", 1)
    s = s.replace("if(me==null&&soon)", "if(me!=null&&(PhantomTrial.getInstance().holds()||PhantomTrial.getInstance().calm()))me.karma=0;else if(me!=null)me.karma=9999;if(me!=null&&me.hp<100&&!PhantomTrial.getInstance().holds())me.hp=100;if(me==null&&soon&&Clock.now>=until)", 1)
    return s + MORE


def java_file(name):
    """Настоящий класс: импорты сервера долой, часы — стенда, поля видны стенду."""
    code = "\n".join(x for x in read(name).splitlines() if not x.startswith("import org.") or f"import {PACKAGE}." in x)
    return code.replace("System.currentTimeMillis()", "Clock.now").replace("LocalDate.now().toEpochDay()", "(Clock.now / 86400000L)").replace("private ", "").replace("org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass", "PlayerClass")


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class TrialScenes(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        root = Path(cls.tmp.name)
        think = method(read("PhantomThanatos"), "private synchronized void think(")
        guard = re.search(r"if \(\(template == null\)[^\n]*\n\s*\{\s*return;\s*\}", think)[0]
        (root / "Stubs.java").write_text(stubs().replace("/*GUARD*/", guard), encoding="utf-8")
        for name in ("PhantomOutcast", "PhantomOutcastModel", "PhantomOutcastTale", "PhantomTrial", "PhantomTrialModel"):
            (root / f"{name}.java").write_text(java_file(name), encoding="utf-8")
        (root / "Scenes.java").write_text(SCENES, encoding="utf-8")
        (root / "Rules.java").write_text(MODEL, encoding="utf-8")
        run = subprocess.run([str(JAVA / "javac"), "-encoding", "UTF-8", "-nowarn", "-d", ".", *(f.name for f in root.glob("*.java"))], cwd=root, capture_output=True, timeout=120)
        assert run.returncode == 0, (run.stdout + run.stderr).decode("utf-8", "replace")[-6000:]

    def play(self, *args):
        run = subprocess.run([str(JAVA / "java"), "-ea", "-Dstderr.encoding=UTF-8", "-cp", ".", *(f"{PACKAGE}.{args[0]}", *args[1:])], cwd=self.tmp.name, capture_output=True, timeout=300)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf-8", "replace")[-6000:])

    def test_rules_and_words(self):
        self.play("Rules")

    def test_selftest(self):
        self.play("Scenes", "selftest")

    def test_whole_story_to_the_guard(self):
        self.play("Scenes", "whole")

    def test_blood_leaves_one_friend(self):
        self.play("Scenes", "blood")

    def test_three_missed_calls(self):
        self.play("Scenes", "missed")

    def test_failures_are_final(self):
        for name in ("rude", "leave", "dressed", "robe", "blow", "refusedAll", "whispered"):
            with self.subTest(name):
                self.play("Scenes", name)

    def test_restart_and_disconnect_are_not_failures(self):
        self.play("Scenes", "restart")
        self.play("Scenes", "leaves")

    def play_all(self, *names):
        for name in names:
            with self.subTest(name):
                self.play("Scenes", name)

    def test_words_alone_never_send_him_away(self):
        self.play_all("stays", "silent", "angry", "snap", "brains", "refused")

    def test_blows_need_a_target(self):
        self.play_all("splash", "meddle", "crowded")

    def test_unclear_word_is_asked_again(self):
        self.play_all("doubt")

    def test_nobody_at_the_keyboard(self):
        self.play_all("robed", "standing", "doze")

    def test_absence_is_not_a_fault(self):
        self.play_all("crash", "died", "afk", "nobody", "alone")

    def test_deeds_are_written_at_once(self):
        self.play_all("early", "till")

    def test_words_are_heard_in_time(self):
        self.play_all("agreed", "mercy")

    def test_only_his_own_kills_count(self):
        self.play_all("foreign", "helped")

    def test_gift_comes_from_the_pawns_purse(self):
        self.play_all("poor", "broke")

    def test_betrayal_frees_the_place(self):
        self.play("Scenes", "betrayed")

    def test_lost_duel_is_repeated_in_a_week(self):
        self.play("Scenes", "rematch")

    def test_stolen_rival_is_not_a_defeat(self):
        self.play("Scenes", "stolen")

    def test_only_a_grown_friend(self):
        self.play("Scenes", "young")


class TrialText(unittest.TestCase):
    def test_every_line_has_english(self):
        speech = read("PhantomSpeech")
        body = re.sub(r"/\*.*?\*/|//[^\n]*", "", TRIAL[:TRIAL.index("// ---------- Самопроверка")], flags=re.S)
        lines = [x for x in re.findall(r'"([^"\n]*[а-яё][^"\n]*)"', body) if x != "да"]
        self.assertGreater(len(lines), 150)
        for line in lines:
            found = re.search(re.escape(f'EN.put("{line}", ') + r'"([^"]+)"', speech)
            self.assertTrue(found, line)
            self.assertEqual(line.count("%s"), found[1].count("%s"), line)

    @unittest.skipUnless((ROOT / "docs/PHANTOMS.md").is_file(), "внутренний документ: в публичной копии его нет")
    def test_secret(self):
        """Секрет автора: ни ключа, ни строки в окне; раздел и самопроверка — только в докe, который вырезают из публичного снимка."""
        for ini in (ROOT / "phantoms").glob("*/dist/game/config/**/*.ini"):
            self.assertNotIn("OUTCAST_TRIAL", ini.read_text(encoding="utf-8", errors="replace"), ini.name)
        doc = (ROOT / "docs/PHANTOMS.md").read_text(encoding="utf-8")
        section = doc[doc.index("## 4.238."):]
        section = section[:section.index("\n## ", 5)] if "\n## " in section[5:] else section
        for block in re.split(r"\n(?=\S)", section):
            if block.strip():
                self.assertIn("Танатос", block.splitlines()[0], block[:80])
        self.assertIn("PhantomTrial.novice(player.getName())", method(read("PhantomManager"), "public boolean isSecret(Player"))

    def test_wiring(self):
        thanatos = read("PhantomThanatos")
        think = method(thanatos, "private synchronized void think(")
        self.assertLess(think.index("if (held)"), think.index("seen(me, now)"))
        self.assertIn("PhantomTrial.getInstance().calm()", method(thanatos, "private static Player pickVictim("))
        self.assertIn("PhantomTrial.getInstance().gone()", method(thanatos, "void status("))
        self.assertIn("PhantomTrial.getInstance().load(_world);", method(read("PhantomOutcast"), "private void dress("))
        # Выключатель «Белый чат рядом» — о болтовне пешек: просьбы и «стой» история слышит всегда.
        general = method(read("PhantomChat"), "public void onGeneralChat(")
        self.assertLess(general.index("PhantomOutcast.getInstance().heard("), general.index("PHANTOM_GENERAL_CHAT"))
        self.assertIn("!event.isDamageOverTime() || !PhantomTrial.getInstance().plays(player)", read("PhantomHunterManager"))
        # Главный бьёт его в честном бою: это не нападение, иначе встреча встала бы и счёт здоровья не проверялся.
        damaged = method(thanatos, "private void onDamaged(")
        self.assertLess(damaged.index("PhantomTrial.getInstance().plays(attacker)"), damaged.index("_aggressors.put("))
        whisper = method(read("PhantomChat"), "public void onWhisper(")
        self.assertLess(whisper.index("PhantomTrial.getInstance().heard("), whisper.index("template.isReaper()"))

    def test_brain_judges(self):
        him = brain.Brain.__new__(brain.Brain)
        him.stats = {"requests": 0}
        him._rate_ok = lambda: True
        him._log = lambda text: None
        asked = []
        for raw, want in (("Да.", "да"), ("нет", "нет"), ("Yes", "да"), ("данные неясны", "нет"), ("", "нет")):
            him.call_llm = lambda msgs, raw=raw: asked.append(msgs) or raw
            self.assertEqual(him.reaper({"fpc": "Thanatos", "event": "judge_snap", "message": "за что?", "player": {}}), want, raw)
        self.assertIn("за что?", asked[0][1]["content"])


if __name__ == "__main__":
    unittest.main()
