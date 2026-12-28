# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27: доска Alt+B, летопись и газета. Куски патчей и методы модуля — настоящие, мир вокруг — заглушки."""
import re
import unittest

from tests.test_free_buffs import CORE, JAVA, ROOT, java, method

HIGH_FIVE = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom"
PATCHES = ROOT / "patches/ct26_highfive"


def text(name, folder=CORE):
    return (folder / f"Phantom{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n")


def after(patch, file):
    """Как выглядит тронутое место файла после патча: контекст и новые строки."""
    whole = (PATCHES / patch).read_bytes().decode("utf-8").replace("\r\n", "\n")
    part = next(p for p in re.split(r"(?m)^diff --git ", whole) if p.split("\n", 1)[0].endswith("/" + file))
    return "\n".join(line[1:] for line in part[part.index("\n@@"):].split("\n") if line[:1] in ("+", " "))


BOARD = "0782-board-switches-and-refusals.patch"
STUBS = """
import java.util.*;import java.util.function.*;
class Player{int instance;long adena=100;boolean jail,peace=true;final List<String> said=new ArrayList<>();void sendMessage(String s){said.add(s);}boolean isJailed(){return jail;}int getInstanceId(){return instance;}Player getInventory(){return this;}long getInventoryItemCount(int id,int e){return adena;}boolean isInsideZone(ZoneId z){return peace;}}
enum ZoneId{PEACE}
class Place{int getX(){return 1;}int getY(){return 2;}int getZ(){return 3;}}
class CommunityBoardConfig{static boolean COMMUNITYBOARD_COMBAT_DISABLED=true,COMMUNITYBOARD_PEACE_ONLY=true,COMMUNITYBOARD_ENABLE_BUFFS=true,COMMUNITYBOARD_ENABLE_HEAL=true;static int COMMUNITYBOARD_CURRENCY=57,COMMUNITYBOARD_TELEPORT_PRICE=50;static Map<String,Place> COMMUNITY_AVAILABLE_TELEPORTS=Map.of("Giran",new Place());}
class CommunityBoardHandler{static final CommunityBoardHandler I=new CommunityBoardHandler();static final List<String> sent=new ArrayList<>();static CommunityBoardHandler getInstance(){return I;}void handleParseCommand(String c,Player p){sent.add(c);}}
"""


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class AuditBoardTest(unittest.TestCase):
    def test_old_shop_window_obeys_the_switch(self):
        java("Shop", STUBS + """
class L2HubBoard{static boolean shop;static boolean townOn(String k){assert k.equals("TownGmShop");return shop;}}
public class Shop{static boolean open(String command,Player player){""" + method(after(BOARD, "HomeBoard.java"), 'if ((command.startsWith("_bbsmultisell")') + """return true;}
public static void main(String[] a){Player p=new Player();for(String c:List.of("_bbsmultisell;600014,merchant/main","_bbsexcmultisell;600014,merchant/main","_bbssell;merchant/main","_bbstop;merchant/main.html")){
L2HubBoard.shop=false;CommunityBoardHandler.sent.clear();assert !open(c,p)&&CommunityBoardHandler.sent.equals(List.of("_bbshubshop")):c;
L2HubBoard.shop=true;assert open(c,p)&&CommunityBoardHandler.sent.size()==1:c;}
L2HubBoard.shop=false;assert open("_bbsteleport;Giran",p)&&open("_bbstop;premium/main.html",p);}}
""")

    def test_refused_teleport_returns_the_page(self):
        home = after(BOARD, "HomeBoard.java")
        fly = home[home.index("if (player.isJailed()"):home.index("player.disableAllSkills();")].replace("org.l2jmobius.gameserver.managers.phantom.", "")
        java("Refused", STUBS + """
class L2HubBoard{static String tr(String s){return s;}}
class PhantomHorde{static boolean shut;static boolean closed(Player p,int x,int y,int z){return shut;}}
public class Refused{static boolean fight;static final BiPredicate<String,Player> COMBAT_CHECK=(c,p)->fight;
static boolean on(String command,Player player){""" + method(home, "if (CommunityBoardConfig.COMMUNITYBOARD_COMBAT_DISABLED") + method(home, "if (CommunityBoardConfig.COMMUNITYBOARD_PEACE_ONLY") + """
final String teleBuypass=command.replace("_bbsteleport;","");""" + fly + """return true;}return false;}
""" + method(home, "private static boolean refused(") + """
static void no(Player p,int said){CommunityBoardHandler.sent.clear();assert !on("_bbsteleport;Giran",p)&&CommunityBoardHandler.sent.equals(List.of("_bbshubspots"))&&p.said.size()==said:p.said+" "+CommunityBoardHandler.sent;}
public static void main(String[] a){Player p=new Player();assert on("_bbsteleport;Giran",p)&&CommunityBoardHandler.sent.isEmpty();
fight=true;no(p,1);CommunityBoardHandler.sent.clear();assert !on("_bbsheal",p)&&CommunityBoardHandler.sent.isEmpty():"страница городов — только кнопкам городов";fight=false;
p=new Player();p.peace=false;no(p,1);p=new Player();p.jail=true;no(p,1);p=new Player();p.instance=5;no(p,1);p=new Player();p.adena=49;no(p,1);
PhantomHorde.shut=true;no(new Player(),0);}}
""")

    def test_board_buffs_and_heal_obey_their_switches(self):
        board = after(BOARD, "L2HubBoard.java")
        town = text("BoardTown", HIGH_FIVE)
        java("Switches", STUBS + """
class PhantomBoardSheet{static String t(String ru,String en){return ru;}}
class Town{static boolean npc;static boolean on(String k){assert k.equals("TownBuffer");return npc;}
""" + method(town, "static boolean buffs()") + method(town, "static boolean buffer()") + """}
public class Switches{static final String BUFF="_bbshubbuff";static String tr(String s){return s;}static String button(String l,String c,int w){return "["+c+"]";}
static String page(){final boolean heal=CommunityBoardConfig.COMMUNITYBOARD_ENABLE_HEAL;""" + method(board, "if (!CommunityBoardConfig.COMMUNITYBOARD_ENABLE_BUFFS)") + """return "full";}
static void set(boolean npc,boolean buffs,boolean heal){Town.npc=npc;CommunityBoardConfig.COMMUNITYBOARD_ENABLE_BUFFS=buffs;CommunityBoardConfig.COMMUNITYBOARD_ENABLE_HEAL=heal;}
public static void main(String[] a){set(true,true,true);assert Town.buffs()&&Town.buffer()&&page().equals("full");
set(true,false,true);assert !Town.buffs()&&Town.buffer()&&page().contains("[_bbshubbuff heal]")&&!page().contains(" set ");
set(true,false,false);assert !Town.buffs()&&!Town.buffer()&&!page().contains(" heal")&&page().contains("CommunityEnableBuffs");
set(true,true,false);assert Town.buffs()&&Town.buffer();set(false,true,true);assert !Town.buffs()&&!Town.buffer();}}
""")
        for case, guard in (("set", "if (buffs && canUse(player))"), ("one", "if (buffs && canUse(player) && (args.length > 2))"), ("heal", "if (CommunityBoardConfig.COMMUNITYBOARD_ENABLE_HEAL && canUse(player))")):
            start = board.index(f'case "{case}":')
            self.assertIn(guard, board[start:start + 200], case)
        self.assertIn('if (buffs && (action.equals("schemes") || action.startsWith("scheme_")))', board)
        self.assertRegex(board, r'if \(heal\)\n\t\t\{\n.*BUFF \+ " heal " \+ category')
        self.assertIn('"_bbshubbuff", PhantomBoardTown::buffer)', text("Board", HIGH_FIVE))
        self.assertIn("PhantomBoardTown.buffs()", text("BoardHome", HIGH_FIVE))
        # Баффер у гейткипера показывает страницу доски: с выключенной доской у него остаётся своё окно.
        npc = after(BOARD, "L2HubTownBuffer.java")
        self.assertIn("COMMUNITYBOARD_ENABLE_BUFFS && CommunityBoardConfig.COMMUNITYBOARD_ENABLE_HEAL && CommunityBoardHandler", npc)

    def test_chronicle_names_only_the_visible(self):
        chronicle = after("0784-chronicle-named.patch", "L2HubChronicle.java")
        java("Named", """
import java.util.*;
class Party{final List<Player> all;Party(Player... p){all=List.of(p);for(Player x:p)x.party=this;}int getMemberCount(){return all.size();}Player getLeader(){return all.get(0);}}
class Player{final String name;Party party;Player(String n){name=n;}Party getParty(){return party;}String getName(){return name;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return p.name.equals("Hidden");}}
class Attackable{}record Kill(Attackable target,Player killer){Attackable getTarget(){return target;}Player getAttacker(){return killer;}}
public class Named{static String tr(String s){return s;}static boolean hunter(Player p){return !p.name.equals("Live");}static String note;
static String who(Player player){""" + chronicle[chronicle.index("final Party party = player.getParty();"):chronicle.index("/** Чьё имя")] + method(chronicle, "private static Player named(") + """
static void onKill(Kill event){final Attackable target=event.getTarget();final Player killer=event.getAttacker();
""" + method(chronicle, "if ((target == null) || (killer == null)") + """
note=who(killer);}
static String kill(Player p){note=null;onKill(new Kill(new Attackable(),p));return note;}
public static void main(String[] a){Player hidden=new Player("Hidden"),live=new Player("Live"),pawn=new Player("Pawn");
assert kill(hidden)==null:"один — записи нет";assert kill(live).equals("игрок Live")&&kill(pawn).equals("пешка Pawn");
new Party(hidden,live);assert kill(live).equals("пати Live (2)"):note;assert kill(hidden)==null:"добил сам, он же глава";
new Party(live,hidden);assert kill(hidden).equals("пати Live (2)")&&kill(live).equals("пати Live (2)"):note;}}
""")

    def test_login_summary_skips_the_hidden(self):
        welcome = text("Welcome")
        fields = "\n".join(re.search(rf"(?m)^\tprivate static final [^=]* {name} = .*$", welcome).group() for name in ("CHRONICLE", "ENTRY", "MINOR", "SKIP"))
        java("Summary", """
import java.nio.charset.StandardCharsets;import java.nio.file.*;import java.util.*;import java.util.regex.*;
class Clan{String getName(){return "Vespera";}}class Player{Clan getClan(){return null;}String getName(){return "Live";}}
class PhantomStories{static boolean enabled(){return false;}static boolean loud(String k){return false;}}
class PhantomBiography{static boolean hiddenText(String t){return t.contains("Hidden");}}
public class Summary{record Note(long time,String kind,String text,int rank){}
""" + fields + method(welcome, "private static List<Note> notes(Player player, long since, long until,") + method(welcome, "private static String unescape(") + """
public static void main(String[] a)throws Exception{Files.createDirectories(Path.of("log"));Files.writeString(Path.of("log/L2HubChronicle.json"),"{\\"version\\":1,\\"entries\\":[\\n{\\"time\\":5,\\"kind\\":\\"super_killed\\",\\"text\\":\\"убит: пешка Hidden\\"},\\n{\\"time\\":6,\\"kind\\":\\"super_killed\\",\\"text\\":\\"убит: пешка Pawn\\"}\\n]}");
var notes=notes(new Player(),1,9,List.of(),5);assert notes.size()==1&&notes.get(0).text().contains("Pawn"):notes;}}
""")

    def test_last_deals_reach_the_base(self):
        herald, archive = text("Herald"), text("Archive")
        worker = archive[archive.index("private static final ScheduledExecutorService WORKER"):archive.index("private static boolean _ready")]
        java("Deals", """
import java.sql.SQLException;import java.time.*;import java.util.*;import java.util.concurrent.*;import java.util.logging.*;
class PhantomHuntersConfig{static boolean HUNTER_HERALD=true;}class PhantomHeraldModel{static int day(LocalDate d){return 7;}}
class PhantomArchive{static final Logger LOGGER=Logger.getLogger("t");static final long RETRY=30;interface Job{void run()throws SQLException;}static final List<String> base=Collections.synchronizedList(new ArrayList<>());static void tables(){}
static String cut(String s,int n){return s;}static int update(String sql,Object... x)throws SQLException{base.add(x[1]+"x"+x[4]);return 1;}
""" + worker + "".join(method(archive, s) for s in ("static void run(", "static void plain(", "static void finish(", "private static void attempt(")) + """}
class PhantomHerald{static final int SHUTDOWN_SECONDS=1;static final PhantomHerald I=new PhantomHerald();static PhantomHerald getInstance(){return I;}static ZoneId zone(){return ZoneId.systemDefault();}int closed(){return 6;}
static class Sales{final String name;long deals,units,adena;Sales(String n){name=n;}}final Map<Integer,Map<Integer,Sales>> _sales=new HashMap<>();
""" + "".join(method(herald, s) for s in ("static boolean enabled()", "public static void shutdown()", "private void sold(", "private void flush()")).replace("private void sold", "void sold") + """}
public class Deals{public static void main(String[] a)throws Exception{PhantomArchive.LOGGER.setLevel(Level.OFF);
PhantomArchive.plain("slow",1,()->{try{Thread.sleep(300);}catch(InterruptedException e){}PhantomArchive.base.add("slow");});
PhantomHerald.I.sold(57,"Soulshot",10,500);PhantomHerald.shutdown();assert PhantomArchive.base.equals(List.of("slow","57x10")):"и то, что ждало в очереди: "+PhantomArchive.base;
PhantomHuntersConfig.HUNTER_HERALD=false;PhantomHerald.I.sold(57,"Soulshot",1,50);PhantomHerald.shutdown();assert PhantomArchive.base.size()==2:"выключена — базу не трогает";
PhantomHuntersConfig.HUNTER_HERALD=true;PhantomArchive.plain("stuck",1,()->{try{Thread.sleep(20000);}catch(InterruptedException e){}});
long t=System.nanoTime();PhantomHerald.shutdown();assert (System.nanoTime()-t)<5_000_000_000L:"занятая база остановку не держит";}}
""")


class AuditBoardPatchesTest(unittest.TestCase):
    def test_world_page_closes_the_board_first(self):
        world = after(BOARD, "L2HubBoard.java")
        self.assertNotIn('"voice .', world)
        rows = after(BOARD, "L2HubHelp.java")
        for command in ("daily", "raid", "world"):
            self.assertIn(f'L2HubHelp.COMMAND + " run {command}"', world)
            self.assertRegex(rows, rf'\{{ "", "{command}", "[^"]+", "run" \}}')
        ru = re.search(r'"world", "([^"]+)"', rows).group(1)
        self.assertIn(f'java.util.Map.entry("{ru}", "', world)  # английская пара

    def test_only_the_leader_switches_the_notice(self):
        clan = after("0783-clan-notice-leader.patch", "ClanBoard.java")
        self.assertEqual(clan.count("if ((clan != null) && player.isClanLeader())"), 2)
        self.assertNotIn("if (clan != null)", clan)

    def test_herald_is_saved_before_the_base_closes(self):
        stop = after("0785-herald-shutdown.patch", "Shutdown.java")
        self.assertLess(stop.index("PhantomHerald.shutdown()"), stop.index("saveData();"))

    def test_board_list_needs_an_open_shop(self):
        for file in ("RequestBuyItem.java", "RequestSellItem.java"):
            self.assertRegex(after("0786-board-shop-list.patch", file), r"\(\(_listId != CUSTOM_CB_SELL_LIST\) \|\| !\S*PhantomLootSell\.canUse\(player\)\)")


if __name__ == "__main__":
    unittest.main()
