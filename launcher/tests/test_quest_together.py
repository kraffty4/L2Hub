# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Квест вдвоём (HunterQuestTogether): настоящие код модуля, скрипт и диалоги Q618, остальной мир — заглушки.

Скрипт квеста берётся из исходников Mobius на этой машине; L2HUB_H5_DATA — путь к их dist/game/data. Без них сценарий пропускается.
"""
import json
import os
from pathlib import Path
import re
import unittest

from l2hub import brain

try:
    from .test_hunter_fishing import body, package_methods
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_fishing import body, package_methods
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
H5 = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom"
QUEST = "Q00618_IntoTheFlame"


class QuestTogetherTest(unittest.TestCase):
    def test_wiring(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterQuestTogether = False\n", ini)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "questtogether"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("HunterQuestTogether", False, ["ct26_highfive"]))
        self.assertFalse([r for r in modes["requires"] if "questtogether" in r["fields"]])
        companions = (CORE / "PhantomCompanionManager.java").read_text(encoding="utf8")
        # Раньше «догнать телепортом»: иначе пешку у NPC тут же вернёт к владельцу.
        self.assertLess(companions.index("PhantomQuestTogether.drive(phantom, owner, now)"), companions.index("final int catchUp ="))
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        for call in ("control(now)", "restored(player, now)", "alone(player, now)", "selfTest(inWorld())"):
            self.assertIn("PhantomQuestTogether." + call, manager)

    def test_stub_matches(self):
        self.assertEqual(package_methods(CORE / "PhantomQuestTogether.java") - package_methods(H5 / "PhantomQuestTogether.java"), set())
        self.assertEqual(len(package_methods(CORE / "PhantomQuestTogether.java")), 8)

    def test_lines_have_english(self):
        speech = (CORE / "PhantomSpeech.java").read_text(encoding="utf8")
        src = (H5 / "PhantomQuestTogether.java").read_text(encoding="utf8")
        lines = [part for row in src.splitlines() if "_LINES = {" in row for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 26)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)
        text = (CORE / "PhantomText.java").read_text(encoding="utf8")
        for line in re.findall(r'tr\("([^"]+)"\)', src):
            self.assertIn(f'EN.put("{line}"', text)

    def test_brain(self):
        self.assertIn("у тебя 17", brain.together_fact({"mine": 2, "friend": 3, "ore": 17}))
        self.assertIn("уже сдал", brain.together_fact({"mine": 4, "friend": 5, "ore": 0}))
        for junk in (None, {}, 5, {"mine": 9, "friend": 1}, {"mine": 1}, {"mine": 1, "friend": "2"}):
            self.assertEqual(brain.together_fact(junk), "")

    def test_model(self):
        run_java(self, MODEL + body(source("QuestTogetherModel")))

    def test_together(self):
        default = ROOT / "servers/ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data"
        folder = Path(os.environ.get("L2HUB_H5_DATA", default)) / "scripts/quests" / QUEST
        script = folder / (QUEST + ".java")
        if not script.is_file():
            self.skipTest("Для Q618 задайте L2HUB_H5_DATA — dist/game/data исходников High Five")
        bridge = body(source("QuestTogether", "ct26_highfive"))
        bridge = re.sub(r"(?<![\w.])Deal(?=[ (])", "PhantomQuestTogetherModel.Deal", bridge).replace("System.currentTimeMillis()", "Clock.now").replace(" tr(", " Text.tr(").replace("(tr(", "(Text.tr(")
        run_java(self, SCENARIO.replace("FOLDER_HERE", folder.as_posix()) + body(source("QuestTogetherModel")) + bridge + body(source("QuestTalk", "ct26_highfive"))
                 + body(script.read_text(encoding="utf8")).replace("public class", "class"))


MODEL = r"""
class Check {
    static void check(boolean ok,Object what){if(!ok)throw new AssertionError(what);}
    public static void main(String[] args){
        final var one=new PhantomQuestTogetherModel.Deal(7,"Rain",3,1700000000000L);
        check(one.equals(PhantomQuestTogetherModel.decode(one.encode())),"codec");
        for(String bad:new String[]{null,"","7;Rain;3","0;Rain;3;5","7;;3;5","7;Rain;9;5","x;Rain;1;5","7;Rain;1;5;6"})check(PhantomQuestTogetherModel.decode(bad)==null,bad);
        // Друг: взял, идёт, сдал; бросил — это не сдал.
        check(PhantomQuestTogetherModel.progress(0,0)==0&&PhantomQuestTogetherModel.progress(0,1)==1&&PhantomQuestTogetherModel.progress(4,0)==5&&PhantomQuestTogetherModel.progress(5,0)==5&&PhantomQuestTogetherModel.progress(2,0)==-1&&PhantomQuestTogetherModel.progress(3,0)==5&&PhantomQuestTogetherModel.progress(5,1)==5&&PhantomQuestTogetherModel.progress(3,2)==2,"progress");
        check(PhantomQuestTogetherModel.behind(0,1)&&PhantomQuestTogetherModel.behind(3,4)&&PhantomQuestTogetherModel.behind(4,5)&&!PhantomQuestTogetherModel.behind(2,5)&&!PhantomQuestTogetherModel.behind(1,1)&&!PhantomQuestTogetherModel.behind(3,2),"behind");
        check(PhantomQuestTogetherModel.yields(3,2,21274,20)&&!PhantomQuestTogetherModel.yields(3,2,21274,80)&&!PhantomQuestTogetherModel.yields(2,2,21274,20)&&!PhantomQuestTogetherModel.yields(3,3,21274,20)&&!PhantomQuestTogetherModel.yields(3,2,20001,20),"yields");
        check(PhantomQuestTogetherModel.repair(3,49,0)==2&&PhantomQuestTogetherModel.repair(2,50,0)==3&&PhantomQuestTogetherModel.repair(4,0,1)==4&&PhantomQuestTogetherModel.repair(4,0,0)==2&&PhantomQuestTogetherModel.repair(4,50,0)==3&&PhantomQuestTogetherModel.repair(1,0,0)==1&&PhantomQuestTogetherModel.repair(3,50,0)==3,"repair");
        for(String yes:new String[]{"го на квест","Пойдём на квест?","погнали into the flame","сходим в пламя?","go quest","wanna do Into the Flame?","let's do a quest"})check(PhantomQuestTogetherModel.asks(yes),yes);
        for(String no:new String[]{null,"","привет","какой квест ты делаешь","не пойдём на квест","не хочу на квест, давай потом","давай качаться","вчера сделал квест","go away","помоги мне понять где тут берут квест на вторую профу"})check(!PhantomQuestTogetherModel.asks(no),no);
        check(Boolean.TRUE.equals(PhantomQuestTogetherModel.answer("Го!"))&&Boolean.TRUE.equals(PhantomQuestTogetherModel.answer("let's go"))&&Boolean.FALSE.equals(PhantomQuestTogetherModel.answer("не сейчас"))&&PhantomQuestTogetherModel.answer("а где это?")==null&&PhantomQuestTogetherModel.answer("")==null,"answer");
        final long day=86400000L;
        check(!PhantomQuestTogetherModel.expired(new PhantomQuestTogetherModel.Deal(7,"R",1,day),3*day)&&PhantomQuestTogetherModel.expired(new PhantomQuestTogetherModel.Deal(7,"R",1,day),5*day),"expired");
        check(PhantomQuestTogetherModel.rested(0,1)&&!PhantomQuestTogetherModel.rested(day,day+5)&&PhantomQuestTogetherModel.rested(day,2*day)&&PhantomQuestTogetherModel.rested(2*day,day),"rested");
    }
}
"""

SCENARIO = r"""
import java.nio.file.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.*;
class Check {
    static final int KLEIN=31540,HILDA=31271,ORE=7265,STONE=7267;
    static Q00618_IntoTheFlame quest; static Player pine,rain; static Npc klein=new Npc(KLEIN,100000,0),hilda=new Npc(HILDA,50000,0);
    static void check(boolean ok,Object what){if(!ok)throw new AssertionError(what);}
    static int cond(Player p){final QuestState q=quest.getQuestState(p,false);return q==null||!q.isStarted()?0:q.getCond();}
    static boolean tick(){Clock.now+=2000;return PhantomQuestTogether.drive(pine,rain,Clock.now);}
    static void ticks(int n){for(int i=0;i<n;i++)tick();}
    static void both(int x){pine.x=x;rain.x=x;}
    static void together(boolean on){pine.party=rain.party=on?new Party():null;}
    static void talk(Player p,Npc n){PhantomQuestTalk.talk(quest,n,p);}
    static void kill(Player killer,int times){for(int i=0;i<times;i++){quest.last=null;quest.onKill(new Npc(21274,0,0),killer,false);}}
    static boolean said(String kind){return PhantomChat.said.contains("QUEST_"+kind);}
    static void fresh(){
        pine=new Player(1,"Pine",70);rain=new Player(7,"Rain",68);World.all.clear();World.all.put(1,pine);World.all.put(7,rain);
        PhantomChat.said.clear();PhantomRelations.gratitude=1;both(0);together(false);
    }
    static void ask(){PhantomQuestTogether.onWhisper(rain,pine,"го на квест");}
    static void leave(){World.all.remove(1);PhantomQuestTogether.control(Clock.now);World.all.put(1,pine);}
    public static void main(String[] args){
        Logger.getLogger("PhantomQuestTogether").setLevel(Level.OFF);
        quest=new Q00618_IntoTheFlame();
        fresh();
        // Ключ выключен: слова уходят мозгам.
        check(!PhantomQuestTogether.onWhisper(rain,pine,"го на квест"),"off");
        PhantomHuntersConfig.HUNTER_QUEST_TOGETHER=true;PhantomQuestTogether.control(Clock.now);

        // Отказы: незнакомый, враг, мал.
        PhantomRelations.gratitude=0;ask();check(said("NO")&&!pine.isInParty(),"stranger");PhantomRelations.gratitude=1;
        PhantomRelations.enemy=true;ask();check(!pine.isInParty(),"enemy");PhantomRelations.enemy=false;
        rain.level=59;ask();check(!pine.isInParty(),"level");rain.level=68;
        check(!PhantomQuestTogether.onWhisper(rain,pine,"привет"),"other words");
        // Он в этой пати ходит за другим: на квест не уйдёт.
        together(true);PhantomCompanionManager.other=rain;ask();check(!pine.vars.containsKey("L2HubQuestTogether"),"another owner");PhantomCompanionManager.other=null;together(false);

        // Вся цепочка вместе.
        ask();check(said("START")&&pine.isInParty()&&!pine.vars.get("L2HubQuestTogether").toString().isEmpty(),"start");
        // Для второго героя: ждут, пока друг в игре; просьба самого друга не считается, при выключенном ключе не ждут.
        final String deal=pine.vars.get("L2HubQuestTogether").toString();
        for(Player hero:new Player[]{pine,null}){check(PhantomQuestTogether.waitsOnline(hero,deal,0,Clock.now)&&!PhantomQuestTogether.waitsOnline(hero,deal,rain.id,Clock.now),"waits");World.all.remove(7);check(!PhantomQuestTogether.waitsOnline(hero,deal,0,Clock.now),"friend is off");World.all.put(7,rain);}
        check(!PhantomQuestTogether.waitsOnline(null,"",0,Clock.now)&&!PhantomQuestTogether.waitsOnline(null,"x;y",0,Clock.now),"no deal");
        PhantomHuntersConfig.HUNTER_QUEST_TOGETHER=false;check(!PhantomQuestTogether.waitsOnline(null,deal,0,Clock.now),"key off");PhantomHuntersConfig.HUNTER_QUEST_TOGETHER=true;
        check(!tick(),"far from Klein: follows as usual");
        both(klein.x);talk(rain,klein);ticks(8);check(cond(pine)==1&&cond(rain)==1,"Klein "+cond(pine));
        both(hilda.x);talk(rain,hilda);ticks(8);check(cond(pine)==2&&cond(rain)==2,"Hilda "+cond(pine));
        both(0);
        // Руда падает и убийце, и другу; у каждого своя.
        for(int i=0;i<200&&cond(pine)==2&&cond(rain)==2;i++){kill(pine,1);kill(rain,1);tick();}
        check(pine.count(ORE)>10&&rain.count(ORE)>10,pine.count(ORE)+" "+rain.count(ORE));
        check(cond(pine)+cond(rain)==5,"one is first");
        final boolean first=cond(pine)==3;
        // Закончил один: его добивания другому ничего не дают (так устроен скрипт), второй добивает сам.
        final Player full=first?pine:rain,other=first?rain:pine;final long had=other.count(ORE);
        kill(full,50);check(other.count(ORE)==had,"script drops nothing");
        tick();check(said(first?"MINE_FULL":"YOURS_FULL"),PhantomChat.said);
        kill(other,200);tick();check(cond(pine)==3&&cond(rain)==3&&pine.count(ORE)==50&&rain.count(ORE)==50&&said("BOTH_FULL"),"both full "+PhantomChat.said);
        both(hilda.x);talk(rain,hilda);ticks(8);check(cond(pine)==4&&cond(rain)==4,"Hilda again "+cond(pine));
        both(klein.x);talk(rain,klein);ticks(8);
        check(pine.count(STONE)==1&&rain.count(STONE)==1&&said("DONE")&&!pine.vars.containsKey("L2HubQuestTogether"),"reward "+pine.count(STONE));
        // Награда одна: ещё сутки охотник не идёт, лишние тики ничего не дают.
        ticks(20);ask();ticks(8);check(pine.count(STONE)==1&&cond(pine)==0,"once");

        // Уступить добивание: моб почти убит, руда нужна другу.
        fresh();ask();quest.set(pine,3);pine.add(ORE,50);quest.set(rain,2);
        final Monster beast=new Monster(21274);beast.hp=60;pine.target=beast;pine.combat=true;World.mobs.put(beast.getObjectId(),beast);
        check(!tick()&&pine.target==beast,"fights a healthy mob");beast.hp=20;
        check(tick()&&pine.target==null,"spares");
        for(int i=0;i<10;i++)tick();pine.target=beast;check(!tick()&&pine.target==beast,"nobody finishes it: does not stand under blows");
        pine.combat=false;pine.target=null;

        // Пропустил разговор: сбегал за плату и продолжил.
        fresh();ask();quest.set(rain,2);final int paid=PhantomHunterManager.fees;
        ticks(5);check(cond(pine)==0&&PhantomHunterManager.fees==paid,"waits first");
        ticks(12);check(cond(pine)==1&&PhantomHunterManager.fees==paid+1,"errand to Klein "+cond(pine));
        pine.x=0;ticks(20);check(cond(pine)==2&&PhantomHunterManager.fees==paid+2&&said("ERRAND"),"errand to Hilda");
        pine.x=0;check(!tick(),"and back to hunting");
        // В бою никуда не убегает.
        fresh();ask();quest.set(rain,2);pine.combat=true;ticks(30);check(cond(pine)==0&&pine.x==0,"in combat");pine.combat=false;

        // Друг бросил квест: пешка тоже, без хвоста в журнале.
        fresh();ask();quest.set(pine,2);quest.set(rain,2);tick();quest.getQuestState(rain,false).exitQuest(true);tick();
        check(said("DROPPED")&&cond(pine)==0&&!pine.vars.containsKey("L2HubQuestTogether"),"dropped");

        // Друг вышел, своё собрано: сдаёт сам, награда одна.
        fresh();ask();quest.set(pine,3);pine.add(ORE,50);quest.set(rain,2);tick();together(false);World.all.remove(7);
        check(PhantomQuestTogether.alone(pine,Clock.now)==PhantomQuestTogether.Drive.NONE,"waits for the friend");
        PhantomQuestTogether.Drive end=null;
        for(int i=0;i<200&&end!=PhantomQuestTogether.Drive.DONE;i++){Clock.now+=2000;end=PhantomQuestTogether.alone(pine,Clock.now);}
        check(end==PhantomQuestTogether.Drive.DONE&&pine.count(STONE)==1&&cond(pine)==0,"alone "+pine.count(STONE));
        check(PhantomQuestTogether.alone(pine,Clock.now)==PhantomQuestTogether.Drive.NONE,"free");

        // Перезапуск с расхождением: этап записан, руда нет. Собирает дальше, а не упирается в Хильду.
        fresh();ask();quest.set(pine,3);pine.add(ORE,31);quest.set(rain,2);leave();
        check(!tick(),"forgotten while away");
        PhantomQuestTogether.restored(pine,Clock.now);check(cond(pine)==2,"repaired "+cond(pine));
        kill(pine,200);check(cond(pine)==3&&pine.count(ORE)==50,"goes on");
        // Недособранное ждёт три дня и снимается.
        fresh();ask();quest.set(pine,2);tick();together(false);
        PhantomQuestTogether.alone(pine,Clock.now+2*86400000L);check(cond(pine)==2,"still waits");
        PhantomQuestTogether.alone(pine,Clock.now+4*86400000L);check(cond(pine)==0&&!pine.vars.containsKey("L2HubQuestTogether"),"expired");
        // База не прочиталась — уговор не теряется.
        fresh();ask();leave();PhantomGuildResume.broken=true;PhantomQuestTogether.restored(pine,Clock.now);PhantomGuildResume.broken=false;
        check(pine.vars.containsKey("L2HubQuestTogether"),"kept in the database");

        // Пешка зовёт сама и понимает «давай»; второму игроку честно отказывает.
        fresh();Clock.now+=100000;PhantomQuestTogether.control(Clock.now);check(!said("OFFER"),"asked not long ago");
        Clock.now+=4*3600000L;PhantomQuestTogether.control(Clock.now);
        check(said("OFFER"),PhantomChat.said);
        check(!PhantomQuestTogether.onWhisper(rain,pine,"а где это?"),"a question goes to the brain");
        check(PhantomQuestTogether.onWhisper(rain,pine,"давай")&&pine.isInParty()&&said("START"),"agreed");
        final Player snow=new Player(8,"Snow",70);World.all.put(8,snow);PhantomChat.said.clear();PhantomQuestTogether.onWhisper(snow,pine,"го на квест");check(said("NO")&&!snow.isInParty(),"taken");
        final var sb=new StringBuilder();PhantomQuestTogether.json(sb,pine,rain);PhantomQuestTogether.json(sb,pine,snow);
        check(sb.toString().equals("\"together\":{\"mine\":0,\"friend\":0,\"ore\":0},"),sb);

        // Самопроверка в мире проходит на том же скрипте и не оставляет следов.
        fresh();PhantomQuestTogether.selfTest(List.of(pine));check(pine.count(STONE)==0&&cond(pine)==0&&pine.count(ORE)==0,"self test");
    }
}
class Clock { static long now=1_800_000_000_000L; }
class PhantomHuntersConfig { static boolean HUNTER_QUEST_TOGETHER; }
class Rnd { static final Random R=new Random(5); static int get(int n){return n==100?0:R.nextInt(n);} static int get(int a,int b){return a+R.nextInt(b-a+1);} }
class WorldObject { int x,y,z; int getObjectId(){return 0;} int getX(){return x;} int getY(){return y;} int getZ(){return z;} double calculateDistance2D(WorldObject o){return Math.hypot(x-o.x,y-o.y);} }
class Location extends WorldObject { Location(int a,int b,int c){x=a;y=b;z=c;} }
class Npc extends WorldObject { final int id; Npc(int i,int a,int b){id=i;x=a;y=b;} int getId(){return id;} String getName(){return "Npc"+id;} boolean isSpawned(){return true;} Location getLocation(){return new Location(x,y,0);} }
class Monster extends Npc { double hp=100; Monster(int i){super(i,0,0);} int getObjectId(){return 5000;} boolean isDead(){return false;} double getCurrentHpPercent(){return hp;} }
class Spawn { final Npc n; Spawn(Npc x){n=x;} Npc getLastSpawn(){return n;} }
class SpawnTable { static SpawnTable getInstance(){return new SpawnTable();} Spawn getAnySpawn(int id){return id==31540?new Spawn(Check.klein):id==31271?new Spawn(Check.hilda):null;} }
class World { static final Map<Integer,Player> all=new LinkedHashMap<>(); static final Map<Integer,WorldObject> mobs=new HashMap<>(); static Player getPlayer(int i){return all.get(i);} static Player getPlayer(String s){return null;} static Collection<Player> getPlayers(){return all.values();} static WorldObject findObject(int i){return mobs.get(i);}
    static List<Player> getVisibleObjectsInRange(Player p,Class<Player> c,int r){return all.values().stream().filter(o->o!=p).toList();} }
class Party { boolean isLeader(Player p){return true;} List<Player> getMembers(){return List.of(Check.pine,Check.rain);} }
enum PartyDistributionType { FINDERS_KEEPERS } enum ItemProcessType { QUEST }
class Vars { final Map<String,Object> m; Vars(Map<String,Object> x){m=x;} void set(String k,Object v){m.put(k,v);} void remove(String k){m.remove(k);} String getString(String k,String d){return m.getOrDefault(k,d).toString();} long getLong(String k,long d){return m.containsKey(k)?(Long)m.get(k):d;} }
class AI { final Player p; AI(Player x){p=x;} void setIntentionMoveTo(WorldObject o){p.x=o.x;p.y=o.y;} }
class Player extends WorldObject { final int id; final String name; int level; Party party; boolean combat; WorldObject target; final Map<Integer,Long> bag=new HashMap<>(); final Map<String,Object> vars=new HashMap<>(); final Map<String,QuestState> quests=new HashMap<>();
    Player(int i,String n,int l){id=i;name=n;level=l;} int getObjectId(){return id;} String getName(){return name;} int getLevel(){return level;} boolean isInParty(){return party!=null;} Party getParty(){return party;} boolean isOnline(){return true;} boolean isInOfflineMode(){return false;} int getClanId(){return 0;} boolean isInCombat(){return combat;} boolean isDead(){return false;} boolean isCastingNow(){return false;} boolean isSitting(){return false;} void standUp(){} boolean isMoving(){return false;} void setRunning(){} AI getAI(){return new AI(this);} int getInstanceId(){return 0;}
    WorldObject getTarget(){return target;} void setTarget(WorldObject o){target=o;} double getCurrentHpPercent(){return 100;} Vars getVariables(){return new Vars(vars);} Player getInventory(){return this;} Item getItemByItemId(int i){return count(i)>0?new Item(count(i)):null;} long getInventoryItemCount(int i,int e){return count(i);} long count(int i){return bag.getOrDefault(i,0L);} void add(int i,long n){bag.merge(i,n,Long::sum);}
    void addItem(Object t,int i,long n,Object r,boolean b){add(i,n);} void destroyItemByItemId(Object t,int i,long n,Object r,boolean b){add(i,-n);} void teleToLocation(WorldObject o,boolean b){x=o.x;y=o.y;} void sendMessage(String s){} QuestState getQuestState(String n){return quests.get(n);} }
class QuestState { final Quest q; final Player p; int cond; boolean started; QuestState(Quest a,Player b){q=a;p=b;} boolean isStarted(){return started;} boolean isCompleted(){return false;} int getMemoState(){return 0;} boolean isCreated(){return !started;} int getCond(){return cond;} boolean isCond(int c){return cond==c;} void setCond(int c){cond=c;} void setCond(int c,boolean s){cond=c;} void startQuest(){started=true;cond=1;}
    void exitQuest(boolean r){for(int i:q.items)p.bag.remove(i);p.quests.remove(q.getName());} void exitQuest(boolean r,boolean s){exitQuest(r);} }
enum QuestSound { ITEMSOUND_QUEST_ITEMGET }
abstract class Quest { int[] items={}; Object last; Quest(int id){} int getId(){return 618;} int[] getRegisteredItemIds(){return items;} String getHtm(Player p,String f){try{return Files.readString(Path.of("FOLDER_HERE",f));}catch(java.io.IOException e){throw new AssertionError(e);}} void addStartNpc(int i){} void addTalkId(int... i){} void addKillId(Set<Integer> s){} void registerQuestItems(int... i){items=i;} String getName(){return "Q00618_IntoTheFlame";} String getNoQuestMsg(Player p){return "";}
    QuestState getQuestState(Player p,boolean init){if(init&&!p.quests.containsKey(getName()))p.quests.put(getName(),new QuestState(this,p));return p.quests.get(getName());} void set(Player p,int c){final QuestState q=getQuestState(p,true);q.started=true;q.cond=c;}
    boolean hasQuestItems(Player p,int i){return p.count(i)>0;} long getQuestItemsCount(Player p,int i){return p.count(i);} void giveItems(Player p,int i,long n){p.add(i,n);} void takeItems(Player p,int i,long n){p.bag.remove(i);} void playSound(Player p,Object s){} int getRandom(int n){return Rnd.R.nextInt(n);}
    // Как Mobius: случайный из пати, у кого этот этап.
    Player getRandomPartyMember(Player p,int c){final List<Player> l=new ArrayList<>();for(Player m:p.party==null?List.of(p):p.party.getMembers())if(p.party==null?m==p:m.quests.containsKey(getName())&&m.quests.get(getName()).cond==c)l.add(m);l.removeIf(m->!m.quests.containsKey(getName())||m.quests.get(getName()).cond!=c);return l.isEmpty()?null:l.get(Rnd.R.nextInt(l.size()));}
    public abstract String onEvent(String e,Npc n,Player p); public abstract String onTalk(Npc n,Player p); public abstract void onKill(Npc n,Player p,boolean b); }
class ScriptManager { static ScriptManager getInstance(){return new ScriptManager();} Quest getQuest(int i){return Check.quest;} }
class PhantomGuildResume { static boolean broken; static QuestState load(Player p,Quest q) throws Exception{if(broken)throw new Exception("db");return q.getQuestState(p,true);} }
record Item(long getCount) {}
class PhantomRealQuestModel { interface Dialog { void start(); String next(String page,List<String> links); boolean again(boolean moved); } }
class PhantomHunterManager { static int fees; static PhantomHunterManager getInstance(){return new PhantomHunterManager();} boolean isHunter(Player p){return p.getName().equals("Pine");} boolean acceptsInvite(Object t,Player p){return true;} static boolean broke; static boolean payTrip(Player p,Location to){if(broke)return false;fees++;return true;} }
class PhantomManager { static PhantomManager getInstance(){return new PhantomManager();} boolean isSecret(Player p){return false;} } class PhantomData { static PhantomData getInstance(){return new PhantomData();} Object getTemplate(String n){return n;} }
class PhantomCompanionManager { static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();} static Player other; boolean isOwner(Player p,Object t){return p!=other;} void onInvited(Player a,Player b,Object t){a.party=b.party=new Party();} static void calmDown(Player p){p.target=null;} }
class PhantomClanInvite { static boolean waits; static PhantomClanInvite getInstance(){return new PhantomClanInvite();} boolean pending(Player p){return waits;} }
class PhantomCompat { static void store(Player p){} } class PhantomEvents { static PhantomEvents getInstance(){return new PhantomEvents();} boolean isBusy(Player p){return false;} }
class PhantomRelations { static double gratitude; static boolean enemy; static PhantomRelations getInstance(){return new PhantomRelations();} boolean isEnemy(Player a,Player b){return enemy;} boolean isFriend(Player a,Player b){return false;} double grudge(Player a,Player b){return 0;} double gratitude(Player a,Player b){return gratitude;} } class PhantomRegulars { static boolean knows(Player a,Player b){return false;} }
class PhantomNear { static PhantomNear getInstance(){return new PhantomNear();} boolean isLive(Player p){return !p.getName().equals("Pine");} } class PhantomInitiative { static PhantomInitiative getInstance(){return new PhantomInitiative();} boolean mayAddress(Player a,Player b,long n){return true;} Runnable book(Player a,Player b,long n){return null;} }
class PhantomChat { static final List<String> said=new ArrayList<>(); static PhantomChat getInstance(){return new PhantomChat();} void hunterEvent(Player a,Player b,String k,String w,String l,long c,boolean s){said.add(k);} }
class AutoPlayTaskManager { static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();} void stopAutoPlay(Player p){} } class Text { static String tr(String s){return s;} }
interface IVoicedCommandHandler { boolean onCommand(String c,Player p,String a); String[] getCommandList(); } class VoicedCommandHandler { static VoicedCommandHandler getInstance(){return new VoicedCommandHandler();} void registerHandler(IVoicedCommandHandler h){} }
"""


if __name__ == "__main__":
    unittest.main()
