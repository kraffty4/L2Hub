# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Окно .alts, запомненный состав и исходящие приглашения на настоящих обработчиках."""
import re
import shutil
import subprocess
import unittest

if __package__:
    from .test_alts import IMPORTS, LIFE, ROOT, body, bridge, run_java
else:
    from test_alts import IMPORTS, LIFE, ROOT, body, bridge, run_java


def commands():
    """Регистрацию и выдачу отчёта об уходе проверяют другие тесты."""
    text = bridge("AltsCommand")
    buttons = text[text.index("\tpublic boolean onCommand("):text.index("\tstatic String report(")]
    head = text[text.index("\tprivate static final Logger"):text.index("\tstatic void register()")]
    code = head + buttons
    for name in ("Hero", "Leave"):
        code = re.sub(rf"(?<![\w.]){name}\b", "PhantomAlts." + name, code)
    return code + """
        static void register() {}
        static String last;
        static void send(Player p,String s) { last=s; }
        static String report(PhantomAlts.Session s,PhantomAltsModel.Totals t){return "report";}
        static void ask(Player p,boolean pet){}
    }
    record PlayerClass(int id) { static PlayerClass getPlayerClass(int id){return new PlayerClass(id);} }
    class ClassListData {
        static ClassListData getInstance(){return new ClassListData();}
        ClassListData getClass(PlayerClass job){return this;}
        String getClassName(){return "Healer";}
    }
    class PhantomClassNames { static String display(long id, String fallback){return "Лекарь <" + fallback + ">";} }
    class PhantomNear { static PhantomNear getInstance(){return new PhantomNear();} boolean isLive(Player p){return p==Check.me;} }
    """


def java():
    menu = LIFE[:LIFE.index("class PhantomAltsCommand {")] + "class PhantomAltsCommand {\n" + commands()
    menu += LIFE[LIFE.index("\n", LIFE.index("class PhantomAltsCommand {")):]
    menu = menu.replace("void sendMessage(String s){}", "List<String> notices=new ArrayList<>(); void sendMessage(String s){notices.add(s);}")
    menu = menu.replace('sql.contains("AND charId=?")', 'sql.contains("AND charId=?")||sql.contains("ORDER BY lastAccess")')
    menu = menu.replace("Db.name(id).equals(args.get(2))", 'sql.contains("ORDER BY lastAccess")||Db.name(id).equals(args.get(2))')
    team = re.sub(r"(?<![\w.])Hero\b", "PhantomAlts.Hero", bridge("AltsTeam"))
    return IMPORTS + menu + body("AltsModel") + "\n" + bridge("Alts") + "\n" + team


class AltsTeam(unittest.TestCase):
    def play(self, actions):
        start = """Db.team(); PhantomCompat.slots=8; var ui=new PhantomAltsCommand();"""
        run_java(self, java().replace("// SCENARIO", start + actions))

    def test_buttons_and_stale_session(self):
        self.play("""
            ui.onCommand("alts",me,null); String html=PhantomAltsCommand.last;
            assert html.indexOf("Позвать состав")>=0 && html.indexOf("Позвать состав")<100;
            assert html.contains("<td fixwidth=184>") && html.contains("<td fixwidth=80 align=right>") && !html.contains("<td width=");
            assert html.contains("Лекарь &lt;Healer&gt;") && html.contains("</font></td>");
            assert html.contains("voice .alts call 2@2026-01-01") && html.length()<17200;
            ui.onCommand("alts",me,"call 2@2026-01-01"); var first=World.getPlayer(2); assert first!=null;
            String leave="dismiss 2@"+PhantomAlts.session(first).order;
            assert PhantomAltsCommand.last.contains("voice .alts "+leave);
            ui.onCommand("alts",me,"call 2@2026-01-01"); assert World.getPlayer(2)==first;
            ui.onCommand("alts",me,leave); assert World.getPlayer(2)==null;
            ui.onCommand("alts",me,leave); assert World.getPlayer(2)==null;
            ui.onCommand("alt",me,"Heal"); Player next=World.getPlayer(2); assert next!=null && next!=first;
            ui.onCommand("alts",me,leave); assert World.getPlayer(2)==next;
            ui.onCommand("alt",me,"Alt4"); ui.onCommand("alt",me,"heal");
            assert World.getPlayer(2)==null && World.getPlayer(4)!=null;
            ui.onCommand("alt",me,null); assert PhantomAlts.of(me).isEmpty();
            ui.onCommand("alts",me,"call 9999999999@2026-01-01"); assert PhantomAlts.of(me).isEmpty();""")

    def test_recall_not_a_namesake(self):
        self.play("""
            for (String n:List.of("Alt6","Heal","Alt5","Alt4")) ok(PhantomAlts.summon(me,n));
            ui.onCommand("alts",me,"save");
            assert PhantomAltsTeam.saved(me).stream().map(k -> k.substring(0,k.lastIndexOf("@"))).toList().equals(List.of("6@2026-01-01","2@2026-01-01","5@2026-01-01","4@2026-01-01"));
            assert PhantomAltsTeam.saved(friend).isEmpty();
            ui.onCommand("alts",me,"release"); Db.born.put(6,"2026-01-02");
            Db.settings.add(new Object[]{"c","2","2026-01-01",null,0});
            me.notices.clear(); ui.onCommand("alts",me,"recall");
            assert World.getPlayer(6)==null && World.getPlayer(2)==null && World.getPlayer(5)!=null && World.getPlayer(4)!=null;
            assert me.notices.size()==4 && me.notices.get(0).contains("больше нет") && me.notices.get(1).contains("запрещено");
            assert PhantomAlts.of(me).get(0).id==5;
            Db.settings.clear(); ui.onCommand("alts",me,"recall");
            assert PhantomAlts.of(me).size()==3 && PhantomAlts.of(me).get(2).id==2;
            ui.onCommand("alts",me,"recall"); assert PhantomAlts.of(me).size()==3;
            Db.down=true; ui.onCommand("alts",me,"save");
            assert PhantomAltsTeam.saved(me).size()==4 && me.notices.getLast().contains("База");
            assert PhantomAltsCommand.last.contains("Отпустить всех") : "пропал выход при недоступной базе";""")

    def test_same_day_reissued_number(self):
        self.play("""
ok(PhantomAlts.summon(me,"Heal")); ui.onCommand("alts",me,"save");
var old=PhantomAltsTeam.saved(me); assert old.size()==1;
ui.onCommand("alts",me,"recall"); assert PhantomAlts.of(me).size()==1;
ok(PhantomAlts.dismiss(me)); Db.stamps.remove(2);
ui.onCommand("alts",me,"recall");
assert World.getPlayer(2)==null && me.notices.getLast().contains("больше нет");
ok(PhantomAlts.summon(me,"Heal")); ui.onCommand("alts",me,"save");
assert !PhantomAltsTeam.saved(me).equals(old) : "старый номер и имя, но герой новый";
ok(PhantomAlts.dismiss(me)); ui.onCommand("alts",me,"recall");
assert World.getPlayer(2)!=null;""")

    def test_permissions_and_real_seat(self):
        self.play("""
            Db.settings.add(new Object[]{"a","second","",null,0});
            ui.onCommand("alts",me,"call 9@2026-01-01");
            assert World.getPlayer(9)==null && !PhantomAltsCommand.last.contains("Alt9");
            assert !me.notices.getLast().contains("Alt9");
            PhantomCompat.slots=1; Db.settings.add(new Object[]{"c","4","2026-01-01",null,null,0});
            ok(PhantomAlts.summon(me,"Alt4")); assert !PhantomAlts.canInvite(me) && PhantomAlts.canInvite(friend);
            assert PhantomAlts.isCalled(World.getPlayer(4)) && !PhantomAlts.isCalled(me);
            ok(PhantomAlts.dismiss(me)); assert PhantomAlts.canInvite(me);""")

    def test_server_patch(self):
        patch = (ROOT / "patches/ct26_highfive/0816-heroes-party-seats.patch").read_text(encoding="utf-8")
        self.assertIn("synchronized (requestor)", patch)
        self.assertIn("!org.l2jmobius.gameserver.managers.phantom.PhantomAlts.canInvite(requestor)", patch)
        self.assertEqual(patch.count("!org.l2jmobius.gameserver.managers.phantom.PhantomAlts.isCalled(this)"), 2)
        compat = body("Compat").split("boolean acceptPartyJoin(", 1)[1].split("\n\t}", 1)[0]
        self.assertLess(compat.index("synchronized (requestor)"), compat.index("PhantomAlts.canInvite(requestor)"))
        self.assertLess(compat.index("PhantomAlts.canInvite(requestor)"), compat.index("member.joinParty("))

    @staticmethod
    def admission():
        path = ROOT / "patches/ct26_highfive/0817-heroes-admission.patch"
        return "\n".join(line[1:] for line in path.read_text(encoding="utf-8").splitlines() if line.startswith("+") and not line.startswith("+++"))

    def test_each_party_member(self):
        added = self.admission()
        self.assertIn("_isIn7sDungeon && !org.l2jmobius.gameserver.managers.phantom.PhantomAlts.isCalled(this)", added)
        self.assertIn("!GeneralConfig.RESTORE_PLAYER_INSTANCE || org.l2jmobius.gameserver.managers.phantom.PhantomAlts.isCalled(this)", added)
        self.assertEqual(added.count("admitted.addAll(party.getMembers())"), 1)
        self.assertIn("admitted.size() > MAX_PARTY_SIZE[index]", added)
        self.assertEqual(added.count("for (Player partyMember : admitted)"), 2)
        self.assertIn("(partyMember.getParty() != party)", added)
        self.assertIn("!party.isLeader(player)", added)
        self.assertIn("!partyMember.isInsideRadius3D(player, 1000) || !org.l2jmobius.gameserver.managers.phantom.PhantomAltsTravel.mayEnter(player, partyMember)", added)

    def test_actual_gate(self):
        added = self.admission()
        self.assertEqual(added.count("passGate(player, command,"), 3)
        self.assertEqual(added.count("return false;"), 9)
        start = added.index("private void passGate(")
        method = added[start:added.index("\n\t}", start) + 3]
        method = method.replace("org.l2jmobius.gameserver.managers.phantom.", "")
        run_java(self, """
class Check {
    static class Player {
        boolean online = true, inside;
        boolean isOnline(){return online;}
        void setIn7sDungeon(boolean on){inside=on;}
        void sendPacket(Object o){}
    }
    static class TeleportHolder {
        int attempts; boolean go;
        List<Integer> getLocations(){return List.of(1);}
        Integer getLocation(int id){return getLocations().get(id);}
        boolean tryTeleport(Player p, Check npc, int id){attempts++;return go;}
    }
    static class TeleporterData {
        static TeleportHolder holder;
        static TeleporterData getInstance(){return new TeleporterData();}
        TeleportHolder getHolder(int id, String type){return holder;}
    }
    static class ActionFailed {static final Object STATIC_PACKET = new Object();}
    enum TeleportType {OTHER}
    static class PhantomAltsTravel {
        static int calls;
        static void through(Check npc, Player p, String cmd, Integer destination){
           calls++; assert p.inside == !cmd.equals("exit 0") && destination==1;
        }
    }
    int getId(){return 12;}
    public static void main(String[] args){
        final Check npc = new Check();
        final Player p = new Player();
        npc.passGate(p, "cata 0", 0, true);
        final TeleportHolder holder=TeleporterData.holder=new TeleportHolder();
        npc.passGate(p, "necro 1", 1, true);
        npc.passGate(p, "cata -1", -1, true);
        p.online=false; npc.passGate(p, "necro 0", 0, true);
        assert holder.attempts == 0 && !p.inside && PhantomAltsTravel.calls==0;
        p.online=true; npc.passGate(p, "cata 0", 0, true);
        assert holder.attempts == 1 && !p.inside && PhantomAltsTravel.calls==0;
        holder.go=true; npc.passGate(p, "necro 0", 0, true);
        assert p.inside && PhantomAltsTravel.calls==1;
        holder.go=false; npc.passGate(p, "exit 0", 0, false);
        assert p.inside && PhantomAltsTravel.calls==1;
        holder.go=true; npc.passGate(p, "exit 0", 0, false);
        assert !p.inside && PhantomAltsTravel.calls==2;
    }
""" + method + "\n}")


@unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
class AltsLauncher(unittest.TestCase):
    def test_account_blocks_call_only(self):
        src = (ROOT / "launcher/l2hub/ui/app.js").read_text(encoding="utf-8")
        render = src[src.index("const ALT_FIELDS ="):src.index("async function renderChars()")]
        script = r"""
const assert = require('node:assert/strict');
const old={summon:true, hunt:true};
const char={id:4,name:'Alt',level:40,class:'Mage',set:old};
const who={name:'Team',set:{summon:false,hunt:false},chars:[char]};
let value, selected='ct26_highfive';
const r={ok:true,supported:true,enabled:true,server:{summon:true,hunt:true},accounts:[who]};
const api={alts:async()=>r,set_alts:async(...args)=>{value=args;return {ok:true}}};
const one={dataset:{scope:'char',target:'4',field:'summon'},value:''};
const box={querySelectorAll:s=>s==='select'?[one]:[]}, $=()=>box, esc=s=>s;
""" + render + r"""
function opts(field){
  const key='data-scope="char" data-target="4" data-field="'+field+'">';
  return box.innerHTML.split(key)[1].split('</select>')[0];
}
(async()=>{
  altOpen='c:4'; await renderAlts();
  assert.match(opts('summon'),/value="1" disabled selected>Да [(]не действует[)]/);
  assert.match(opts('summon'),/как выше: нет/);
  assert.match(opts('hunt'),/value="1" selected>Да/);
  await one.onchange();
  assert.deepEqual(value,[selected,'char','4','summon',null]);
  delete who.set.summon; await renderAlts();
  assert.match(opts('summon'),/value="1" selected>Да/);
  r.server.summon=false; await renderAlts();
  assert(!opts('summon').includes('disabled'));
  assert(opts('summon').includes('как выше: нет'));
  old.summon=false; await renderAlts();
  assert.match(opts('summon'),/value="0" selected>Нет/);
})().catch(e=>{console.error(e);process.exitCode=1;});
"""
        result = subprocess.run(["node", "-"], input=script, encoding="utf-8", capture_output=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stderr)
