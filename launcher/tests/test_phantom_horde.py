# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Состав орды. Смерти не дублируются, история не воскресает, бессрочность и срок независимы."""
import unittest
from tests.test_hunter_fishing import body, source, run_java, ROOT


class Horde(unittest.TestCase):
    def test_restart(self):
        run_java(self, CHECK + body(source("HordeModel", "ct26_highfive")) + body(source("HordeTribes", "ct26_highfive")))

    def test_gate_and_shutdown(self):
        src = source("Horde", "ct26_highfive")
        patch = (ROOT/"patches/ct26_highfive/0759-horde.patch").read_text(encoding="utf8")
        self.assertLess(patch.index("PhantomHorde.closed("), patch.index("shouldPayFee"))
        for call in ("PhantomHorde.respawn(", "PhantomHorde.enter(", "PhantomHorde.suppressed("):
            self.assertIn(call, patch)
        for token in ("zone.setEnabled(true)", "zone.setEnabled(false)", "zone.removeCharacter(creature)",
                      "npc.teleToLocation(home.place", "setMustRewardExpSp(false)", "PhantomBiography.story(p)",
                      "StandardCopyOption.ATOMIC_MOVE", "PhantomCaravan.onRoad(this::blocks)", "PhantomHerald.note("):
            self.assertIn(token, src)
        cfg = (ROOT/"phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHordeEnabled = False\n", cfg)
        self.assertIn("\nHordeDays = 0\n", cfg)


CHECK = """
class Check {
 public static void main(String[] args) {
  var sites=new ArrayList<PhantomHordeTribes.Site>();
  for(int j=0;j<6;j++)sites.add(new PhantomHordeTribes.Site(10+j,"Sel Mahum "+j,"sel",83,100,300,350,0));
  for(int j=0;j<3;j++)sites.add(new PhantomHordeTribes.Site(20+j,"Timak Orc "+(j==2?"Overlord":j),"orc",43+j,400-j,j==0?8:1,350,0));
  var tribes=PhantomHordeTribes.around(sites,0,0);
  assert tribes.size()==1 && tribes.getFirst().level()==44 && tribes.getFirst().name().equals("Timak Orc");
  var plan=new PhantomHordeModel("oren",20,44,1,5);
  plan.deploy(tribes.getFirst());
  assert Arrays.stream(plan.forms,0,10).filter(id->id==20).count()==8;
  assert plan.forms[19]==22 && plan.forms[10]==20;
  var restored=PhantomHordeModel.load(plan.save());
  assert Arrays.equals(restored.forms,plan.forms) && restored.tribe.equals("Timak Orc");
  assert PhantomHordeTribes.around(sites,20000,0).size()==1;
  assert PhantomHordeTribes.around(sites,26000,0).isEmpty();
  assert PhantomHordeTribes.around(sites.subList(0,1),0,0).isEmpty();
  var small=List.of(new PhantomHordeTribes.Site(1,"Enku Orc","enku",20,100,9,10,0),
   new PhantomHordeTribes.Site(2,"Enku Orc Guard","enku",21,100,10,10,0));
  assert PhantomHordeTribes.around(small,0,0).isEmpty();
  var camps=new ArrayList<>(small); camps.add(small.getFirst()); camps.addAll(sites);
  var alternates=PhantomHordeTribes.around(camps.subList(0,3),0,0);
  assert alternates.size()==1 && alternates.getFirst().column(10).length==10;
  var dion=List.of(new PhantomHordeTribes.Tribe("Delu",32,0,small),new PhantomHordeTribes.Tribe("Enku",20,0,small),
   new PhantomHordeTribes.Tribe("Eye",22,0,small));
  int[] guards={18,19,20,21,22};
  assert PhantomHordeTribes.pick(dion,0,null,guards,5,5)==1;
  assert PhantomHordeTribes.pick(dion,0,"Enku",guards,5,5)==2;
  assert PhantomHordeTribes.pick(dion,0,"Enku",guards,5,6)==-1;
  assert PhantomHordeTribes.pick(dion,2,"Enku",new int[]{15},5,1)==1;
  var forest=List.of(new PhantomHordeTribes.Site(1,"Liele","forest",49,100,17,10,0),
   new PhantomHordeTribes.Site(2,"Satyr","forest",49,100,10,10,0));
  assert PhantomHordeTribes.around(forest,0,0).getFirst().name().equals("forest creatures");
  for(int n=3;n<=60;n++) {
   var m=new PhantomHordeModel("dion",n,2,30000L,12);
   assert m.left()==n && !m.has(n) && !m.killed(-1);
   assert !m.expired(Long.MAX_VALUE,1);
   m.taken=60000;
   assert !m.expired(Long.MAX_VALUE,0) && !m.expired(60000+86399999,1) && m.expired(60000+86400000,1);
   for(int i=n-1;i>=0;i--) {
    assert m.killed(i);
    m=PhantomHordeModel.load(m.save());
    assert m.left()==i && !m.has(i) && !m.killed(i);
    assert m.taken==60000 && m.town.equals("dion") && m.points==12;
   }
  }
  try {new PhantomHordeModel("village",4,2,0,12);throw new AssertionError();}catch(IllegalArgumentException expected){}
 }
}
"""

