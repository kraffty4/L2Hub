# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Места пешек при пределе HuntersMax: новые ветки классов видны в новом мире, а живущих в начатом мире никто не вытесняет (docs/PHANTOMS.md, 4.120)."""
import unittest
import xml.etree.ElementTree as ET

from tests.test_free_buffs import CORE, JAVA, ROOT, java


def model():
    text = (CORE / "PhantomSeatModel.java").read_text(encoding="utf-8")
    return text[text.index("import java.util.ArrayList"):].replace("final class PhantomSeatModel", "class PhantomSeatModel")


def table():
    """Настоящая таблица High Five строками «ветка,взрослый,запас»."""
    root = ET.parse(ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubPhantoms.xml").getroot()
    return ";".join(f'{p.get("classes").split(",")[-1]},{bool(p.get("startLevel"))},{p.get("reserve") == "true"}'.lower()
                    for p in root.iter("phantom") if p.get("kind") == "hunter")


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class Seats(unittest.TestCase):
    def test_seats(self):
        rows = table()
        parts = " + ".join(f'"{rows[i:i + 9000]}"' for i in range(0, len(rows), 9000))
        java("Seats", "import java.util.Arrays;import java.util.Set;import java.util.TreeSet;\n" + model() + """
public class Seats{
static final Set<String> NEW=Set.of("98","100","107","115","116","132","133");
static List<PhantomSeatModel.Row> rows=new ArrayList<>();
static boolean[] made(int regular){final boolean[] b=new boolean[rows.size()];int seat=0;for(int i=0;i<b.length;i++)if(!rows.get(i).reserve())b[i]=seat++<regular;return b;}
static List<Integer> inWorld(int[] order,int max){final List<Integer> r=new ArrayList<>();for(int i=0;i<order.length;i++)if(!rows.get(i).reserve()&&order[i]<max)r.add(i);return r;}
static long fresh(List<Integer> list){return list.stream().filter(i->NEW.contains(rows.get(i).branch())).count();}
static void whole(int[] order){final int[] s=order.clone();Arrays.sort(s);for(int i=0;i<s.length;i++)assert s[i]==i:"место "+i;
 int last=-1;boolean reserve=false;for(int k=0;k<order.length;k++){int row=-1;for(int i=0;i<order.length;i++)if(order[i]==k)row=i;
  if(rows.get(row).reserve()){assert row>last:"запас — по порядку таблицы";last=row;reserve=true;}else assert !reserve:"запас — за всеми";}}
public static void main(String[] a){
 for(String r:(""" + parts + """).split(";")){final String[] p=r.split(",");rows.add(new PhantomSeatModel.Row(p[0],p[1].equals("true"),p[2].equals("true")));}
 final int regular=(int)rows.stream().filter(r->!r.reserve()).count();assert regular==1221:regular;

 // Новый мир: при любом пределе новые ветки на месте, поровну, и среди них есть и взрослые, и новички; прежние — в порядке таблицы.
 PhantomSeatModel.Plan plan=PhantomSeatModel.first(rows,made(0));assert plan.kept()==0;
 int[] order=PhantomSeatModel.order(rows,plan);whole(order);
 for(int max:new int[]{50,100,300,500,1000}){final List<Integer> world=inWorld(order,max);assert world.size()==max;final long n=fresh(world);
  assert Math.abs(n-max*221.0/1221)<=1:max+" "+n;
  final Set<String> seen=new TreeSet<>();world.forEach(i->seen.add(rows.get(i).branch()));assert seen.containsAll(NEW):max+" "+seen;
  final long grown=world.stream().filter(i->NEW.contains(rows.get(i).branch())&&rows.get(i).veteran()).count();assert Math.abs(grown-n/3.0)<=3:max+" взрослых "+grown+" из "+n;}
 int seat=-1;for(int i=0;i<rows.size();i++)if(!rows.get(i).reserve()&&!NEW.contains(rows.get(i).branch())){assert order[i]>seat:i;seat=order[i];}

 // Мир начат до новых веток: первые тысяча — те же, что по таблице, при любом пределе.
 plan=PhantomSeatModel.first(rows,made(1000));assert plan.kept()==1000;order=PhantomSeatModel.order(rows,plan);whole(order);
 for(int max:new int[]{1,100,999,1000}){int k=0;for(int i:inWorld(order,max))assert i==(k<max?nth(k++):-1):max;}
 assert fresh(inWorld(order,1100))==100;

 // Мир с пределом 300: триста на месте, а поднимут число — на свободные места придут и новые.
 plan=PhantomSeatModel.first(rows,made(300));order=PhantomSeatModel.order(rows,plan);whole(order);
 for(int k=0;k<300;k++)assert order[nth(k)]==k;final long more=fresh(inWorld(order,500));assert more>=40&&more<=55:more;

 // Создан один далеко в хвосте — ни одно место до него не двигается.
 final boolean[] one=made(0);one[nth(1100)]=true;assert PhantomSeatModel.first(rows,one).kept()==1101;

 // План переживает перезапуск и рост таблицы: места прежних строк те же, новые строки — за ними.
 plan=PhantomSeatModel.first(rows,made(0));order=PhantomSeatModel.order(rows,plan);
 final int size=rows.size();for(int i=0;i<200;i++)rows.add(new PhantomSeatModel.Row(i%2==0?"136":"88",false,i%10==0));
 final PhantomSeatModel.Plan back=PhantomSeatModel.parse(plan.encode(),rows.size());assert plan.equals(back);
 final int[] later=PhantomSeatModel.order(rows,back);whole(later);
 for(int i=0;i<size;i++)if(!rows.get(i).reserve())assert later[i]==order[i]:i;
 for(String bad:new String[]{null,"","5","a:b","0:0","9:5","0:99999","-1:5","1:2:3"})assert PhantomSeatModel.parse(bad,rows.size())==null:bad;
}
static int nth(int seat){for(int i=0;i<rows.size();i++)if(!rows.get(i).reserve()&&seat--==0)return i;throw new AssertionError();}
}
""")

    def test_server_uses_the_plan(self):
        """Менеджер, жизненный цикл и самопроверка считают места одинаково; план лежит в базе сразу, а без базы места — по таблице."""
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        for part in ("PhantomSeats.order(table)", "new Hunter(template, seats[row++])", "(order >= PhantomHuntersConfig.HUNTERS_MAX)",
                     "all.sort(Comparator.comparingInt(hunter -> hunter.order))"):
            self.assertIn(part, manager)
        self.assertIn("PhantomHunterManager.getInstance().tableNames()", (CORE / "PhantomHuntersMaxTest.java").read_text(encoding="utf-8"))
        seats = (CORE / "PhantomSeats.java").read_text(encoding="utf-8")
        self.assertIn("PhantomGlobals.save(VARIABLE)", seats)
        self.assertIn("new PhantomSeatModel.Plan(rows.size(), rows.size())", seats[seats.index("catch (Exception e)"):])


if __name__ == "__main__":
    unittest.main()
