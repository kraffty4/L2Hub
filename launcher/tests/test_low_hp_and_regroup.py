# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Боевое усиление на низком HP и сбор группы (вклад соавтора, docs/PHANTOMS.md).

Настоящие PhantomLowHpCombat, CompanionRegroup и PhantomOrders на заглушках Mobius. Главное: лекарь ради «Бешенства» не ждёт, а обычные
напарники по «за мной» бой не бросают."""
import re
import tempfile
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import run_java, source
else:
    from test_hunter_market_chat import run_java, source


PHANTOMS = Path(__file__).resolve().parents[2] / "phantoms"
PACKAGE = "java/org/l2jmobius/gameserver/managers/phantom"
CORE = PHANTOMS / "core" / PACKAGE


def body(name):
    text = re.sub(r"^package .*$|^import .*$", "", (CORE / f"{name}.java").read_text(encoding="utf-8"), flags=re.M)
    return re.sub(rf"^(public )?(final )?class {name}\b", f"static final class {name}", text, count=1, flags=re.M)


def method(text, head):
    start = text.index(head)
    return text[start:text.index("\n\t}\n", start)]


LOW = """import java.io.*;import java.util.*;import java.util.concurrent.*;import java.util.logging.*;import javax.xml.parsers.*;import org.w3c.dom.Element;
public class Check{
static class ServerConfig{static File DATAPACK_ROOT;}
static class Skill{final int id;boolean magic;Skill(int i){id=i;}int getId(){return id;}boolean isMagic(){return magic;}double getHpConsume(){return 0;}boolean checkCondition(Player a,Player b,boolean c){return a.allowed;}}
static class Stat{int getMpConsume(Skill s){return 20;}int getMpInitialConsume(Skill s){return 5;}}
static class Effects{Object getBuffInfoBySkillId(int id){return on.contains(id)?"":null;}final Set<Integer> on=new HashSet<>();}
static class Player{double hp=100,mp=100;boolean allowed=true,cooling,muted;final Effects e=new Effects();final Map<Integer,Skill> known=new HashMap<>();String getName(){return "P";}Skill getKnownSkill(int id){return known.get(id);}double getCurrentHp(){return hp;}double getMaxHp(){return 100;}double getCurrentMp(){return mp;}Stat getStat(){return new Stat();}boolean isSkillDisabled(Skill s){return cooling;}boolean isMuted(){return false;}boolean isPhysicalMuted(){return muted;}Effects getEffectList(){return e;}}
static class PhantomTemplate{}static class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return null;}}
static class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean isCompanion(PhantomTemplate t){return true;}}
static class PhantomCompat{static int professionSkillId(Player p,int id){return id;}static boolean isSelfTarget(Skill s){return true;}}static class PhantomSupport{static boolean hasSkillSupply(Player p,Skill s){return true;}}
"""

XML = {
    "00100-00199.xml": '<list><skill id="175" name="X"/><skill id="176" name="Frenzy"><conditions><player hp="60"/></conditions><effects><effect><conditions><player hp="5"/></conditions></effect></effects></skill></list>',
    "00400-00499.xml": '<list><skill id="406" name="Angelic Icon"><conditions><player hp="30"/></conditions></skill><skill id="420" name="Zealot"><conditions><player hp="30"/></conditions></skill></list>',
}

GROUP = """import java.util.*;import java.util.logging.*;import java.util.regex.*;import java.util.stream.*;
public class Check{
static class Location{final int x;Location(int a,int b,int c,int d){x=a;}}
static class Party{final List<Player> m=new ArrayList<>();List<Player> getMembers(){return m;}Player getLeader(){return m.get(0);}}
static class Player{final String name;Party party;boolean account;PhantomTemplate t;int x;Player(String n){name=n;}String getName(){return name;}String getAccountName(){return account||t==null?"me":"bot";}Party getParty(){return party;}boolean isInParty(){return true;}boolean isOnline(){return true;}boolean isAlikeDead(){return false;}int getInstanceId(){return 0;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}int getHeading(){return 0;}double calculateDistance3D(Player p){return Math.abs(x-p.x);}double calculateDistance3D(Location p){return Math.abs(x-p.x);}}
static class PhantomTemplate{final String name;final Object prof;PhantomTemplate(String n,Object p){name=n;prof=p;}Object getProfession(){return prof;}String getName(){return name;}List<String> getAliases(){return List.of(name.toLowerCase());}boolean isHunter(){return false;}}
static final Map<String,PhantomTemplate> ALL=new HashMap<>();
static class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return ALL.get(n);}Collection<PhantomTemplate> getTemplates(){return ALL.values();}}
static class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.t!=null;}}
static class PersonalCompanionPool{static String baseKey(PhantomTemplate t){return null;}}
static class PhantomCompat{static boolean isAccountCompanion(Player p){return p.account;}}
static class PhantomCompanionManager{static final List<String> said=new ArrayList<>();static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean mayOrder(Player s,PhantomTemplate t,PhantomOrders.Order o){return true;}static void partySay(Player p,String s){said.add(p.name+": "+s);}}
"""


class LowHpCombat(unittest.TestCase):
    def test_only_frenzy_and_only_when_the_health_is_already_low(self):
        """Порог — из датапака; условие внутри эффекта (бонус двуручного меча) порогом не считается. Zealot и Angelic Icon режут лечение — сами не жмутся."""
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp, "data/stats/skills")
            folder.mkdir(parents=True)
            for name, text in XML.items():
                (folder / name).write_text(text, encoding="utf-8")
            run_java(self, LOW + body("PhantomLowHpCombat") + f"""
static void is(Player p,boolean want,String what){{if((PhantomLowHpCombat.readyBuff(p)!=null)!=want)throw new AssertionError(what);}}
public static void main(String[] a){{ServerConfig.DATAPACK_ROOT=new File("{Path(tmp).as_posix()}");Player p=new Player();for(int id:new int[]{{406,420}})p.known.put(id,new Skill(id));p.hp=20;is(p,false,"умения, которые режут лечение");
p.known.put(176,new Skill(176));is(p,true,"Бешенство");p.hp=61;is(p,false,"здоровья хватает");p.hp=60;is(p,true,"ровно порог");p.mp=24;is(p,false,"маны нет");p.mp=25;is(p,true,"маны впритык");
p.cooling=true;is(p,false,"откат");p.cooling=false;p.muted=true;is(p,false,"немота");p.muted=false;p.allowed=false;is(p,false,"условие умения");p.allowed=true;p.e.on.add(176);is(p,false,"уже висит");}}}}""")

    def test_the_healer_never_waits(self):
        support = source("Support")
        self.assertNotIn("Healing.WAIT", support)
        self.assertEqual(re.findall(r"PhantomLowHpCombat\.(\w+)", support), ["readyBuff"])
        self.assertIn("(hpPercent(member) < percent)", method(support, "static boolean needsHealer("))

    def test_only_professions_and_account_characters_drop_the_fight(self):
        run_java(self, GROUP + re.sub(r"(?<![\w.])Order\b", "PhantomOrders.Order", body("CompanionRegroup")) + body("PhantomOrders") + """
static Player add(Party q,String name,boolean account,boolean bot,Object prof){Player p=new Player(name);p.party=q;p.account=account;if(bot){p.t=new PhantomTemplate(name,prof);ALL.put(name,p.t);}p.x=2000;q.m.add(p);return p;}
static void is(boolean got,boolean want,String what){if(got!=want)throw new AssertionError(what);}
public static void main(String[] a){Party q=new Party();Player me=add(q,"Boss",false,false,null);me.x=0;Player plain=add(q,"Vesna",false,true,null),prof=add(q,"Oracle",false,true,"prophet"),own=add(q,"Second",true,false,null);
CompanionRegroup.onPartyChat(me,"за мной");is(CompanionRegroup.active(plain),false,"обычный напарник бой не бросает");is(CompanionRegroup.active(prof),true,"профессия собирается");is(CompanionRegroup.active(own),true,"свой персонаж собирается");
CompanionRegroup.onPartyChat(me,"бафни");is(CompanionRegroup.active(prof),true,"простая просьба сбор не отменяет");
for(String word:List.of("стой","веди","бей","качаемся тут")){CompanionRegroup.onPartyChat(me,"за мной");is(CompanionRegroup.active(prof),true,"снова сбор");CompanionRegroup.onPartyChat(me,word);is(CompanionRegroup.active(prof),false,word);}
CompanionRegroup.onPartyChat(me,"за мной");CompanionRegroup.cancel(me);is(CompanionRegroup.active(own),false,"кнопка");}}""")

    def test_an_order_reaches_ordinary_companions(self):
        """Ответ true — «приказ только персонажам аккаунта, дальше не разбирать»: пока в пати есть пешка, так отвечать нельзя."""
        run_java(self, GROUP + re.sub(r"(?<![\w.])Order\b", "PhantomOrders.Order", body("CompanionRegroup")) + body("PhantomOrders") + """
static Player add(Party q,String name,boolean account,boolean bot){Player p=new Player(name);p.party=q;p.account=account;if(bot){p.t=new PhantomTemplate(name,null);ALL.put(name,p.t);}p.x=2000;q.m.add(p);return p;}
static void is(boolean got,boolean want,String what){if(got!=want)throw new AssertionError(what);}
public static void main(String[] a){Party q=new Party();Player me=add(q,"Boss",false,false),own=add(q,"Second",true,false);
for(String word:List.of("за мной","бей"))is(CompanionRegroup.onPartyChat(me,word),true,"пешек нет: "+word);
add(q,"Vesna",false,true);for(String word:List.of("за мной","бей","качаемся тут"))is(CompanionRegroup.onPartyChat(me,word),false,"напарник слышит: "+word);
is(CompanionRegroup.active(own),false,"последним был «кач тут»");is(CompanionRegroup.onPartyChat(me,"second за мной"),true,"по имени — только ему");is(CompanionRegroup.active(own),true,"и он идёт");}}""")

    def test_who_looks_for_the_mob_on_the_healer(self):
        """Напарникам по профессии и персонажам аккаунта — professionEnemy: прежний enemy им всегда отвечает «никого»."""
        self.assertIn("PersonalTank.professionEnemy(", source("Tactics"))
        self.assertIn("PersonalTank.professionEnemy(", (PHANTOMS / "ess_crow" / PACKAGE / "AccountCompanions.java").read_text(encoding="utf-8"))
        manager = source("CompanionManager")
        self.assertEqual(manager.count("PersonalTank.enemy("), 1)
        self.assertIn("(PersonalTank.rescue(member, owner) == danger)", method(manager, "private static boolean rescueIsMine("))

    def test_the_button_cancels_too(self):
        command = method(source("Chat"), "public void command(Player owner, PhantomTemplate template, Order order, String said)")
        self.assertLess(command.index("PhantomOrders.tactical(order)"), command.index("CompanionRegroup.cancel(owner);"))
        self.assertLess(command.index("CompanionRegroup.cancel(owner);"), command.index("execute(owner, template, orders)"))


if __name__ == "__main__":
    unittest.main()
