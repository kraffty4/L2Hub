# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Q216 с настоящими Java, XML и диалогами High Five, без сервера и БД.

L2HUB_H5_DATA — путь к dist/game/data локальных исходников Mobius. Скрипт
квеста компилируется только для теста, в репозиторий его не копируем.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

if __package__:
    from .test_clan_recruit_result import java_command
    from .test_guild_resume import STUB
else:
    from test_clan_recruit_result import java_command
    from test_guild_resume import STUB


ROOT = Path(__file__).resolve().parents[2]
MODULE = ROOT / "phantoms/ct26_highfive"
JAVA = MODULE / "java/org/l2jmobius/gameserver/managers/phantom"
QUEST = "Q00216_TrialOfTheGuildsman"


def program(script):
    source = (JAVA / "PhantomProfessionQuest.java").read_text(encoding="utf-8")
    trial = (JAVA / "PhantomGuildTrial.java").read_text(encoding="utf-8")
    resume = (JAVA / "PhantomGuildResume.java").read_text(encoding="utf-8")
    talk = (JAVA / "PhantomQuestTalk.java").read_text(encoding="utf-8")
    # Оставляем код от загрузки таблицы и tick до выбора цели включительно.
    # Фактический бой заменяем вызовом штатного onKill по выбранному мобу.
    start = source.index("final class PhantomProfessionQuest")
    end = source.index("\n\tstatic void attack(")
    return "\n".join((
        IMPORTS, source[start:end], SCENARIOS, WORLD,
        trial[trial.index("final class PhantomGuildTrial"):],
        resume[resume.index("final class PhantomGuildResume"):],
        # Подпись и разговор — настоящие; дорога к NPC здесь не нужна.
        talk[talk.index("final class PhantomQuestTalk"):talk.index("\n\t/** @return NPC, который")] + "\n}",
        STUB[STUB.index("class State {"):].replace("Check.class", "DatabaseFactory.class"),
        script[script.index(f"class {QUEST} extends Quest"):],
    ))


class GuildTrialScenarioTest(unittest.TestCase):
    def test_trial(self):
        java = java_command()
        if java is None:
            self.skipTest("Нужен JDK 17+")
        default = ROOT / "servers/ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data"
        data = Path(os.environ.get("L2HUB_H5_DATA", default))
        folder = data / "scripts/quests" / QUEST
        script = folder / (QUEST + ".java")
        if not script.is_file() and "L2HUB_H5_DATA" not in os.environ:
            self.skipTest("Для Q216 задайте L2HUB_H5_DATA — dist/game/data исходников High Five")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "guild" / "PhantomProfessionQuest.java"
            path.parent.mkdir()
            path.write_bytes(program(script.read_text(encoding="utf8")).encode())
            result = subprocess.run(
                [java, "-Xmx128m", "-Dfile.encoding=UTF-8", "-ea", path, MODULE / "dist/game", folder],
                capture_output=True, timeout=60, encoding="utf8", errors="replace",
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.strip(), "OK")


IMPORTS = """
package guild;
import guild.PhantomGuildTrial.*;
import java.io.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
"""

SCENARIOS = """
    private static void attack(Player p,Monster target){
        assert target==p.getTarget() && ScriptManager.script.kills.contains(target.id);
        ScriptManager.script.onKill(target,p,false);
        target.dead=true;
    }
    private static Npc npc(int id){return new Npc(id);}
    private static void come(Player p,Npc npc){}
    private static void arm(Player p,State s,Quest q){}
    private static void disarm(Player p,State s){}
    private static String selfTestEnd(Player p){throw new AssertionError();}
    private static boolean transfer(Player p,Path path,State s){throw new AssertionError();}
    private static boolean giveUp(Player p,State s,String why){throw new AssertionError(why);}

    static Player fresh(PlayerClass job){
        STATES.clear();
        FORCED.clear();
        World.visible=List.of();
        ScriptManager.available=true;
        DatabaseFactory.data=List.of();
        PhantomHuntersConfig.HUNTER_PROFESSION_QUESTS=true;
        PhantomHuntersConfig.HUNTER_PROFESSION_QUEST_TIERS=Set.of(1,2);
        PhantomHuntersConfig.HUNTER_GUILD_TRIAL=true;
        return new Player(job);
    }
    static boolean step(Player p){
        p.now+=1000;
        return tick(p,new PhantomTemplate(p.job==PlayerClass.SCAVENGER ? 55 : 57),p.now);
    }
    static void blocked(String reason,java.util.function.Consumer<Player> setup){
        Player p=fresh(PlayerClass.ARTISAN);
        setup.accept(p);
        long before=p.getAdena();
        assert !step(p) && guildPause(p).equals(reason) : reason;
        assert p.getAdena()==before && !has(p,3120) && p.vars.saved.isEmpty();
        assert p.state==null || !p.state.isStarted();
    }
    static void gates(){
        blocked("",p->PhantomHuntersConfig.HUNTER_PROFESSION_QUESTS=false);
        blocked("",p->PhantomHuntersConfig.HUNTER_PROFESSION_QUEST_TIERS=Set.of(1));
        blocked("",p->p.level=34);
        blocked("",p->p.sub=true);
        blocked("",p->p.vars.set("L2HubProfQuestEnd2","done"));
        blocked("MONEY",p->p.bag.items.put(57,1999));
        blocked("BUSY",p->p.store=true);
        blocked("BUSY",p->p.party=true);
        blocked("BUSY",p->p.combat=true);
        blocked("SCRIPT",p->p.vars.writable=false);
        blocked("SCRIPT",p->ScriptManager.available=false);
        blocked("CHECK",p->p.vars.set(PhantomGuildTrial.VARIABLE,"PAYING;NONE;0"));

        // Без специальной ветки сохраняется обычный путь профессии, в том числе в самопроверке.
        for(boolean forced:List.of(false,true)){
            Player p=fresh(PlayerClass.SCAVENGER);
            if(forced) FORCED.add(p.getObjectId());
            else PhantomHuntersConfig.HUNTER_GUILD_TRIAL=false;
            assert step(p) && has(p,3120) && p.getAdena()==0;
            assert guildPause(p).isEmpty() && !p.vars.containsKey(PhantomGuildTrial.VARIABLE);
            assert p.vars.saved.isEmpty();
        }
    }
    static void disableWhilePaused(){
        Player p=fresh(PlayerClass.SCAVENGER);
        p.store=true;
        assert !step(p) && guildPause(p).equals("BUSY");
        PhantomHuntersConfig.HUNTER_GUILD_TRIAL=false;
        assert guildPause(p).isEmpty();
        p.store=false;
        assert step(p) && p.count(3120)==1 && p.getAdena()==0;
        assert p.vars.saved.isEmpty();
        PhantomHuntersConfig.HUNTER_GUILD_TRIAL=true;
        assert step(p) && p.goal()==Step.HUNT && p.vars.saved.isEmpty();
    }
    static void runTrial(PlayerClass job,int mob,boolean retry){
        Player p=fresh(job);
        Quest q=ScriptManager.script;
        assert p.bag.items.equals(Map.of(57,2000));
        q.onKill(new Monster(mob),p,false);
        assert !has(p,3121);
        assert step(p) && p.getAdena()==0 && p.count(3120)==1 && p.count(7562)==85;
        assert p.vars.saved.equals(List.of("PAYING;NONE;0"));
        var wrong=new Monster(20079);
        var far=new Monster(mob);
        far.distance=5000;
        q.onKill(far,p,false);
        assert !has(p,3121);
        World.visible=List.of(wrong);
        assert step(p) && !has(p,3121) && !wrong.dead;
        assert p.goal()==Step.HUNT && STATES.get(91).pointer==2;

        // Повторный вход с оплаченным стартом. Строки квеста читаются через PhantomGuildResume.
        DatabaseFactory.data=List.of("<state>","Started","cond",Integer.toString(p.state.getCond()));
        p.state=null;
        STATES.clear();
        Monster plant=new Monster(mob);
        World.visible=List.of(wrong,plant);
        assert step(p) && plant.dead && !wrong.dead && p.count(3121)==1;
        assert p.state.getCond()==4 && p.count(3120)==1;
        q.onKill(new Monster(mob),p,false);
        assert p.count(3121)==1;

        if(retry){
            // При отказе записи перед обменом оба предмета остаются до нового диалога.
            p.vars.writable=false;
            assert !step(p) && guildPause(p).equals("SCRIPT");
            assert has(p,3120) && has(p,3121) && !has(p,3122);
            p.vars.writable=true;
            p.now+=PhantomGuildTrial.RETRY-2000;
            assert !step(p) && guildPause(p).equals("SCRIPT") && !has(p,3122);
        }
        assert step(p) && p.state.getCond()==5;
        assert !has(p,3120) && !has(p,3121) && p.count(3122)==1;
        assert p.count(3024)==1 && p.count(3123)==1 && p.count(3124)==1;
        assert p.vars.saved.equals(List.of("PAYING;NONE;0","EXCHANGING;NONE;0"));
        // Управление передано обычному пути, Пинтер забрал вторую рекомендацию.
        assert step(p) && p.goal()==Step.DONE && !has(p,3124) && p.count(3135)==1;
        assert p.count(3025)==(job==PlayerClass.ARTISAN ? 1 : 0);
        assert p.getAdena()==0 && p.count(7562)==85 && p.vars.saved.size()==2;
    }
    public static void main(String[] args){
        ServerConfig.DATAPACK_ROOT=new File(args[0]);
        Quest.html=new File(args[1]);
        if(!PhantomProfessionQuest.class.desiredAssertionStatus()) throw new AssertionError("Требуется -ea");
        gates();
        disableWhilePaused();
        for(PlayerClass job:List.of(PlayerClass.ARTISAN,PlayerClass.SCAVENGER)){
            for(int mob:new int[]{20154,20155,20156,20223}){
                runTrial(job,mob,false);
                runTrial(job,mob,true);
            }
        }
        System.out.println("OK");
    }
}
"""

WORLD = """
class ServerConfig {static File DATAPACK_ROOT;}
class PhantomHuntersConfig {
    static boolean HUNTER_PROFESSION_QUESTS,HUNTER_GUILD_TRIAL;
    static Set<Integer> HUNTER_PROFESSION_QUEST_TIERS;
}
class ScriptManager {
    static boolean available;
    static final Quest script=new Q00216_TrialOfTheGuildsman();
    static ScriptManager getInstance(){return new ScriptManager();}
    Quest getQuest(int id){assert id==216;return available?script:null;}
}
enum PlayerClass {
    SCAVENGER(54,1),BOUNTY_HUNTER(55,2),ARTISAN(56,1),WARSMITH(57,2);
    final int id,tier;
    PlayerClass(int id,int tier){this.id=id;this.tier=tier;}
    static PlayerClass getPlayerClass(int id){return values()[id-54];}
    int getId(){return id;}
    int level(){return tier;}
    PlayerClass getParent(){return getPlayerClass(id-1);}
}
record PhantomTemplate(int target){int getClassId(int level){return target;}}
class Variables extends HashMap<String,Object> {
    boolean writable=true;
    List<String> saved=new ArrayList<>();
    void set(String key,Object value){put(key,value);}
    int getInt(String key,int fallback){return (int)getOrDefault(key,fallback);}
    String getString(String key,String fallback){return (String)getOrDefault(key,fallback);}
    boolean saveNow(){
        if(writable)saved.add(getString(PhantomGuildTrial.VARIABLE,""));
        return writable;
    }
}
record Item(int getCount){}
class Inventory {
    static final int ADENA_ID=57;
    Map<Integer,Integer> items=new HashMap<>(Map.of(ADENA_ID,2000));
    Item getItemByItemId(int id){return items.containsKey(id)?new Item(items.get(id)):null;}
}
class Creature {boolean isPlayer(){return this instanceof Player;}}
class Npc extends Creature {
    int id,distance=50;
    Npc(int id){this.id=id;}
    String getName(){return "N"+id;}
    int getId(){return id;}
    boolean isSweepActive(){return false;}
}
class PhantomRealQuestModel { interface Dialog { void start(); String next(String page,List<String> links); boolean again(boolean moved); } }
class PhantomQuestStates { static boolean broken(Player p){return false;} }
class PhantomHunterOutfit { static Object victimOf(Monster m){return m.getTarget();} }
class Monster extends Npc {
    boolean dead;
    Monster(int id){super(id);}
    boolean isAlikeDead(){return dead;}
    int getObjectId(){return id+100000;}
    int getZ(){return 0;}
    Object getTarget(){return null;}
}
record Party(List<Player> getMembers){}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return false;}
}
class Player extends Creature {
    final Inventory bag=new Inventory();
    final Variables vars=new Variables();
    final PlayerClass job;
    int level=35;
    long now=100000;
    boolean sub,store,party,combat;
    QuestState state;
    Monster target;
    Player(PlayerClass job){this.job=job;}
    int count(int id){return bag.items.getOrDefault(id,0);}
    Step goal(){return PhantomGuildTrial.read(vars.getString(PhantomGuildTrial.VARIABLE,"")).step();}
    int getObjectId(){return 91;}
    PlayerClass getPlayerClass(){return job;}
    int getLevel(){return level;}
    String getName(){return job.name();}
    Variables getVariables(){return vars;}
    Inventory getInventory(){return bag;}
    long getAdena(){return count(57);}
    boolean isInParty(){return party;}
    Party getParty(){return new Party(List.of(new Player(job)));}
    boolean isSubClassActive(){return sub;}
    boolean isInStoreMode(){return store;}
    boolean isInCombat(){return combat;}
    boolean isTeleporting(){return false;}
    boolean isAutoPlaying(){return false;}
    boolean isAttackingNow(){return false;}
    boolean isCastingNow(){return false;}
    boolean isMoving(){return false;}
    int getX(){return 0;} int getY(){return 0;} int getZ(){return 0;}
    Npc getTarget(){return target;}
    void setTarget(Monster m){target=m;}
    int calculateDistance3D(Npc n){return n.distance;}
    int calculateDistance3D(Spawn s){throw new AssertionError();}
    void teleToLocation(Location l,boolean random){throw new AssertionError();}
    AI getAI(){throw new AssertionError();}
    void sendPacket(SocialAction action){throw new AssertionError();}
}
class World {
    static List<Monster> visible;
    static List<Monster> getVisibleObjectsInRange(Player p,Class<Monster> c,int range){return visible;}
}
record Location(int x,int y,int z){}
record Spawn(int getId,int getX,int getY,int getZ){}
class SpawnTable {
    static SpawnTable getInstance(){return new SpawnTable();}
    List<Spawn> getSpawns(int id){return List.of();}
}
class Rnd {static int get(int a,int b){throw new AssertionError();}}
class AutoPlayTaskManager {
    static AutoPlayTaskManager getInstance(){throw new AssertionError();}
    void stopAutoPlay(Player p){}
}
class AI {void setIntentionMoveTo(Location loc){}}
class PlayerConfig {static int ALT_PARTY_RANGE=1500;}
class LocationUtil {
    static boolean checkIfInRange(int radius,Npc n,Player p,boolean z){return n.distance<=radius;}
}
record SocialAction(int id,int action){}
enum QuestSound {ITEMSOUND_QUEST_MIDDLE,ITEMSOUND_QUEST_ITEMGET}
class QuestState {
    final Player p;
    byte state;
    int cond;
    QuestState(Quest q,Player p,byte state){this.p=p;p.state=this;this.state=state;}
    void setInternal(String k,String v){assert k.equals("cond");cond=Integer.parseInt(v);}
    Player getPlayer(){return p;}
    boolean isCreated(){return state==0;}
    boolean isStarted(){return state==1;}
    boolean isCompleted(){return state==2;}
    void startQuest(){assert isCreated();state=1;cond=1;}
    int getCond(){return cond;}
    int getMemoState(){return 0;}
    void setCond(int value,boolean notify){cond=value;}
    void exitQuest(boolean repeat,boolean notify){throw new AssertionError();}
}
abstract class Quest {
    static File html;
    final Set<Integer> kills=new HashSet<>();
    int[] registered;
    Quest(int id){assert id==216;}
    int getId(){return 216;}
    String getName(){return getClass().getSimpleName();}
    void addStartNpc(int id){}
    void addTalkId(int... ids){}
    void addKillId(int... ids){for(int id:ids)kills.add(id);}
    void registerQuestItems(int... ids){registered=ids;}
    int[] getRegisteredItemIds(){return registered;}
    QuestState getQuestState(Player p,boolean create){
        if(p.state==null && create)new QuestState(this,p,(byte)0);
        return p.state;
    }
    String getHtm(Player p,String name) {
        try {return java.nio.file.Files.readString(new File(html,name).toPath());}
        catch(IOException e) {throw new UncheckedIOException(e);}
    }
    int getQuestItemsCount(Player p,int id){return p.count(id);}
    boolean hasQuestItems(Player p,int... ids){return Arrays.stream(ids).allMatch(id->p.count(id)>0);}
    boolean hasAtLeastOneQuestItem(Player p,int... ids){return Arrays.stream(ids).anyMatch(id->p.count(id)>0);}
    void takeItems(Player p,int id,int n){
        assert n>0 && p.count(id)>=n;
        if(n==p.count(id))p.bag.items.remove(id);else p.bag.items.put(id,p.count(id)-n);
    }
    void giveItems(Player p,int id,int n){p.bag.items.merge(id,n,Integer::sum);}
    void playSound(Player p,QuestSound sound){}
    String getNoQuestMsg(Player p){return null;}
    String getAlreadyCompletedMsg(Player p){return null;}
    QuestState getRandomPartyMemberState(Object... args){throw new AssertionError();}
    boolean getRandomBoolean(){throw new AssertionError();}
    void giveItemRandomly(Object... args){throw new AssertionError();}
    void giveAdena(Object... args){throw new AssertionError();}
    void addExpAndSp(Object... args){throw new AssertionError();}
    public abstract String onTalk(Npc npc,Player player);
    public abstract String onEvent(String event,Npc npc,Player player);
    public abstract void onKill(Npc npc,Player player,boolean summon);
    public abstract boolean checkPartyMember(Player player,Npc npc);
}
"""
