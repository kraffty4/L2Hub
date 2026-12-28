# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Кого бьёт моб и что из-за этого делает саппорт (docs/PHANTOMS.md, 4.219)."""
import re
import unittest

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT_FILES = ("Support", "Near", "HunterManager", "CompanionManager")


class SupportTarget(unittest.TestCase):
    def test_rest_and_who_is_attacked(self):
        """Пати дерётся, а хилера не трогают — мана кончилась, он садится. Бьют его самого — не садится и встаёт. Цель моба — из ИИ, а не getTarget()."""
        parts = "\n".join(method("Support", s) for s in ("private static boolean rest(", "static boolean attacked("))
        numbers = "".join(re.search(rf"private static final int {n} = \d+;", source("Support")).group() for n in ("DANGER_RANGE", "REST_BELOW_MP", "REST_UNTIL_MP", "REST_OWNER_RANGE", "REST_LEASH"))
        run_java(self, """import java.util.*;
class WorldObject{}class Player extends WorldObject{boolean sit,fight,move;double mp;int far;boolean isSitting(){return sit;}void standUp(){sit=false;}void sitDown(){sit=true;}boolean isInCombat(){return fight;}boolean isMoving(){return move;}double calculateDistance2D(Player o){return far;}}
class Monster extends WorldObject{WorldObject ai,old;boolean dead,combat=true;boolean isAlikeDead(){return dead;}boolean isInCombat(){return combat;}WorldObject getTarget(){return old;}}
class World{static List<Monster> mobs=new ArrayList<>();static <T> List<T> getVisibleObjectsInRange(Player p,Class<T> c,int r){return (List<T>)mobs;}}
class PhantomHunterOutfit{static WorldObject victimOf(Monster m){return m.ai!=null?m.ai:m.old;}}
class PhantomChat{enum Event{REST}static PhantomChat getInstance(){return new PhantomChat();}void event(Player p,Player o,Event e,String a,String b){}}
class PhantomPartyMind{enum State{READY,FALLEN,PAUSE}static final int HEALER_READY=60;static State now=State.READY;static State state(Player o,long t){return now;}}
public class Check{static class State{boolean sitOrdered,restAnnounced,restInPause;long noRestUntil;}static boolean wanted;static double mpPercent(Player p){return p.mp;}
""" + numbers + parts + """
static boolean tick(State s,Player p,Player o,boolean urgent){return rest(s,p,o,attacked(p),urgent,wanted,1000);}
public static void main(String[] a){Player healer=new Player(),tank=new Player();State s=new State();Monster mob=new Monster();mob.ai=tank;World.mobs.add(mob);
healer.mp=20;assert tick(s,healer,tank,false)&&healer.sit:"танк держит моба, хилер садится на ману";
healer.mp=60;assert tick(s,healer,tank,false)&&healer.sit:"сидит до полной";assert tick(s,healer,tank,true)&&!healer.sit:"кому-то плохо — встал";
healer.mp=20;mob.ai=healer;mob.old=tank;assert !tick(s,healer,tank,false)&&!healer.sit:"бьют его, хотя прежняя цель моба — танк";
healer.sit=true;assert tick(s,healer,tank,false)&&!healer.sit:"сидел — встал";
mob.combat=false;assert tick(s,healer,tank,false)&&healer.sit:"моб не дерётся";
healer.sit=false;mob.combat=true;mob.dead=true;assert tick(s,healer,tank,false)&&healer.sit:"моб мёртв";
// Общая пауза: садится уже ниже 60, но не вместо лечения, и встаёт, когда она кончилась или кого-то пора лечить.
s=new State();healer.sit=false;healer.mp=45;assert !tick(s,healer,tank,false)&&!healer.sit:"паузы нет — маны хватает";PhantomPartyMind.now=PhantomPartyMind.State.PAUSE;wanted=true;assert !tick(s,healer,tank,false)&&!healer.sit:"сперва лечит";
wanted=false;assert tick(s,healer,tank,false)&&healer.sit:"сел вместе со всеми";assert tick(s,healer,tank,false)&&healer.sit;wanted=true;assert tick(s,healer,tank,false)&&!healer.sit:"встал лечить";wanted=false;assert tick(s,healer,tank,false)&&healer.sit;
PhantomPartyMind.now=PhantomPartyMind.State.READY;assert tick(s,healer,tank,false)&&!healer.sit:"пауза кончилась";PhantomPartyMind.now=PhantomPartyMind.State.PAUSE;healer.mp=70;assert !tick(s,healer,tank,false)&&!healer.sit:"маны и так хватает";
healer.mp=20;assert tick(s,healer,tank,false)&&healer.sit;PhantomPartyMind.now=PhantomPartyMind.State.READY;healer.mp=70;assert tick(s,healer,tank,false)&&healer.sit:"сел пустым — копит, как раньше";healer.mp=85;assert tick(s,healer,tank,false)&&!healer.sit;}}""")

    def test_nobody_reads_the_stale_target(self):
        """В драке getTarget() моба пуст или старый: спрашивать надо victimOf. Одно законное место — сам victimOf и разбор угроз охотника, где ИИ уже проверен."""
        stale = re.compile(r"\b(?:monster|mob|attackable)\.getTarget\(\)")
        from pathlib import Path
        root = Path(__file__).resolve().parents[2] / "phantoms"
        found = {}
        for path in root.glob("*/java/org/l2jmobius/gameserver/managers/phantom/*.java"):
            n = len(stale.findall(path.read_text(encoding="utf-8")))
            if n:
                found[path.name] = n
        self.assertEqual(found, {"PhantomHunterOutfit.java": 1, "PhantomHunterManager.java": 1})

    def test_personal_companion_knows_his_combo(self):
        """Личный напарник — мастер с первого дня; у охотника мастерство по-прежнему от имени и уровня."""
        run_java(self, """class Player{final String n;Player(String x){n=x;}String getName(){return n;}int getLevel(){return 10;}}
enum Mastery{NOVICE,LEARNING,VETERAN}enum Kind{TOURIST,CASUAL,REGULAR}record Life(Kind kind){}
class PhantomLifecycleModel{static Life create(String n,int l,int a,int b,boolean c){return new Life(n.equals("гость")||n.equals("напарник")?Kind.TOURIST:n.equals("казуал")?Kind.CASUAL:Kind.REGULAR);}}
class ExperienceData{static ExperienceData getInstance(){return new ExperienceData();}int getMaxLevel(){return 86;}}
class PhantomTemplate{}class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return n.equals("напарник")?new PhantomTemplate():null;}}
class PersonalCompanions{static boolean personal(PhantomTemplate t){return t!=null;}}
public class Check{""" + method("ClassCombos", "static Mastery mastery(") + """
public static void main(String[] a){assert mastery(new Player("напарник"))==Mastery.VETERAN;assert mastery(new Player("гость"))==Mastery.NOVICE;assert mastery(new Player("казуал"))==Mastery.LEARNING;assert mastery(new Player("свой"))==Mastery.VETERAN;}}""")


if __name__ == "__main__":
    unittest.main()
