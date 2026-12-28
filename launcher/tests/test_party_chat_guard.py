# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Выход из группы между проверкой и отправкой реплики напарника."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
BANK = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PhantomChatBank.java"


class PartyChatGuardTest(unittest.TestCase):
    def test_party_during_pick(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")

        bank = BANK.read_text(encoding="utf8")
        start = bank.index("\tvoid partyTick(")
        end = bank.index("\n\t}", start) + 3
        # В заглушке прежняя проверка членства вернула true, но ссылка уже могла исчезнуть.
        # После подбора текста состав может смениться второй раз.
        source = STUB + bank[start:end] + CASES
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "PartyCase.java"
            path.write_bytes(source.encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


STUB = """import java.util.*;
public class PartyCase {
static class PhantomTemplate {}
static class Player {
    Party g;
    boolean isInParty(){return true;}
    Party getParty(){return g;}
    boolean isDead(){return false;} boolean isCastingNow(){return false;} boolean isInCombat(){return false;}
    int getCurrentMp(){return 10;} int getMaxMp(){return 10;} String getName(){return "P";} Object getTarget(){return null;}
}
static class Party {
    List<Player> members=new ArrayList<>(); int id=11; int calls=0;
    List<Player> getMembers(){return members;} int getLeaderObjectId(){return id;}
    void broadcastCreatureSay(CreatureSay c,Player p){calls++;}
}
static class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isSecret(Player p){return false;}
}
static class Rnd {static boolean nextBoolean(){return true;}}
static class Monster {boolean isRaid(){return false;}}
static class ChatType {static int PARTY=0;}
record CreatureSay(Player a,int b,String c,String d){}
record Query(String a,String b){}
final int PARTY_GAP=30000; final double LOW_MANA=20;
Map<Integer,Long> _partyNext=new HashMap<>();
boolean needed(){return true;} boolean hasLive(List<Player> members){return members.size()>=2;}
Runnable inPick=()->{};
String pick(Player p,PhantomTemplate t,Query q,String channel,boolean f){inPick.run();return "ok";}
"""

CASES = """
static void check(boolean b){if(!b)throw new AssertionError();}
public static void main(String[] args){
    PartyCase c=new PartyCase(); Player p=new Player(); PhantomTemplate t=new PhantomTemplate();
    Party a=new Party(),b=new Party(); a.members.add(p);a.members.add(new Player());b.members.add(p);b.members.add(new Player());
    c.partyTick(p,t,1);check(c._partyNext.isEmpty());
    p.g=a;c.inPick=()->p.g=b;c.partyTick(p,t,2);check(a.calls==0 && b.calls==0);
    p.g=a;c.inPick=()->p.g=null;c.partyTick(p,t,40000);check(a.calls==0);
    p.g=a;c.inPick=()->a.members.remove(p);c.partyTick(p,t,80000);check(a.calls==0);
    a.members.add(p);a.id=0;c.inPick=()->{};c.partyTick(p,t,120000);check(a.calls==0);
    a.id=11;c.partyTick(p,t,130000);check(a.calls==1);c.partyTick(p,t,130001);check(a.calls==1);

}
}
"""
