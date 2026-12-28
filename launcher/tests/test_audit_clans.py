# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27: кланы пешек и живой в них, войны, Олимпиада, красные свои, лавки после орды. Настоящие методы на маленьком мире."""
import unittest

from tests.test_free_buffs import CORE, JAVA, ROOT, java, method

HIGH_FIVE = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom"


def text(name, folder=CORE):
    return (folder / f"Phantom{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n")


def taken(name, *signatures, folder=CORE):
    src = text(name, folder)
    return "\n".join(method(src, s).replace("private ", "", 1) for s in signatures)


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class AuditClansTest(unittest.TestCase):
    def test_one_death_of_the_living_counts_once(self):
        java("WarKill", """
import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.logging.*;
class Clan{final int id;Clan(int i){id=i;}}
class Player{final int id;final Clan clan;final boolean hunter;Player(int i,Clan c,boolean h){id=i;clan=c;hunter=h;}Clan getClan(){return clan;}int getClanId(){return clan.id;}int getObjectId(){return id;}String getName(){return "P"+id;}}
class PhantomRelations{static boolean isHunter(Player p){return p.hunter;}}
class PhantomSorties{static int kills;static PhantomSorties getInstance(){return new PhantomSorties();}void onKill(Player v,Player k,long s){kills++;}}
class PhantomClanWars{static final Logger LOGGER=Logger.getLogger("t");static final long SAME_DEATH=60;static int saved;
static class War{final int low=1,high=2;final String lowName="A",highName="B";final long start=1;final AtomicInteger killsLow=new AtomicInteger(),killsHigh=new AtomicInteger();final Map<Integer,Long> fallen=new ConcurrentHashMap<>();String name(int c){return c==1?lowName:highName;}}
final Map<Long,War> _wars=new ConcurrentHashMap<>();static long key(int a,int b){return Math.min(a,b)*100L+Math.max(a,b);}static void save(War w){saved++;}
""" + taken("ClanWars", "public void onKill(") + """
}
public class WarKill{public static void main(String[] a)throws Exception{PhantomClanWars.LOGGER.setLevel(Level.OFF);
Clan pawns=new Clan(1),people=new Clan(2);PhantomClanWars w=new PhantomClanWars();PhantomClanWars.War war=new PhantomClanWars.War();w._wars.put(PhantomClanWars.key(1,2),war);
Player live=new Player(9,people,false);for(int i=0;i<3;i++)w.onKill(live,new Player(10+i,pawns,true));
assert war.killsLow.get()==1&&PhantomSorties.kills==1&&PhantomClanWars.saved==1:"трое нападавших — одна смерть: "+war.killsLow;
Thread.sleep(90);w.onKill(live,new Player(10,pawns,true));assert war.killsLow.get()==2:"следующая смерть считается";
Player pawn=new Player(20,pawns,true);w.onKill(pawn,live);w.onKill(pawn,live);assert war.killsHigh.get()==2:"у пешки каждая смерть — своё событие";}}
""")

    def test_stock_keeps_the_gear_of_the_living(self):
        java("StockTake", """
import java.util.*;import java.util.logging.*;
class Grade{int level;Grade(int l){level=l;}int getLevel(){return level;}}
class ItemTemplate{Grade getCrystalType(){return new Grade(3);}long getReferencePrice(){return 5;}}
class Item{final int id;Item(int i){id=i;}int getObjectId(){return id;}String getName(){return "Sword";}ItemTemplate getTemplate(){return new ItemTemplate();}}
enum ItemProcessType{TRANSFER}
class ItemContainer{final List<Item> items=new ArrayList<>();boolean stuck;List<Item> getItems(){return items;}Item transferItem(ItemProcessType p,int id,long n,ItemContainer to,Object who,Object ref){World.log.add("transfer");if(stuck)return null;for(Item i:items)if(i.id==id){items.remove(i);to.items.add(i);return i;}return null;}}
class World{static final List<String> log=new ArrayList<>();}
class Clan{final ItemContainer stock=new ItemContainer();ItemContainer getWarehouse(){return stock;}String getName(){return "Vespera";}int getId(){return 7;}}
class Variables{boolean saveNow(){World.log.add("now "+PhantomClanStock.loans(null));return true;}}
class Player{final ItemContainer bag=new ItemContainer();final Clan clan=new Clan();ItemContainer getInventory(){return bag;}Clan getClan(){return clan;}String getName(){return "Buran";}int getLevel(){return 60;}long getAdena(){return 0;}Variables getVariables(){return new Variables();}void broadcastUserInfo(){}}
class PhantomTemplate{}class PhantomCompat{static void refreshExpertisePenalty(Player p){}}
class PhantomHunterOutfit{static final int[] SLOTS={1};static void wear(Player p,Item i){}}
class PhantomClanPower{static boolean living;static boolean hasLiving(Clan c){return living;}}
class PhantomClanStock{static final Logger LOGGER=Logger.getLogger("t");static final Map<Integer,Integer> LOANS=new HashMap<>();static Map<Integer,Integer> loans(Player p){return LOANS;}static void save(Player p){World.log.add("save "+LOANS);}
static boolean covered(Player p,int s){return false;}static boolean fits(Player p,PhantomTemplate t,Item i,int s){return true;}
""" + taken("ClanStock", "private static void take(") + """
}
public class StockTake{public static void main(String[] a){PhantomClanStock.LOGGER.setLevel(Level.OFF);
Player p=new Player();p.clan.stock.items.add(new Item(5));List<String> done=new ArrayList<>();
PhantomClanPower.living=true;PhantomClanStock.take(p,new PhantomTemplate(),done);assert done.isEmpty()&&p.clan.stock.items.size()==1&&PhantomClanStock.LOANS.isEmpty():"в клане с живым не берёт";
PhantomClanPower.living=false;p.clan.stock.stuck=true;PhantomClanStock.take(p,new PhantomTemplate(),done);assert PhantomClanStock.LOANS.isEmpty()&&done.isEmpty():"не отдали — и долга нет";
p.clan.stock.stuck=false;World.log.clear();PhantomClanStock.take(p,new PhantomTemplate(),done);
assert World.log.equals(List.of("save {5=7}","now {5=7}","transfer")):"долг в базе раньше вещи: "+World.log;assert p.bag.items.size()==1&&done.size()==1;}}
""")

    def test_trade_trial_fits_the_column(self):
        model = text("ClanTrialModel")
        java("TrialRow", model[model.index("import java"):].replace("final class PhantomClanTrialModel", "class PhantomClanTrialModel") + """
class TrialRow{public static void main(String[] a){long now=1798345925000L;
var t=new PhantomClanTrialModel.Trial(2147483647,"Sixteensymbolss1","Sixteensymbolss2",PhantomClanTrialModel.Style.FRIENDS,PhantomClanTrialModel.Kind.DEAL,85,3_000_000_000L,2_999_999_999L,86_400_000,99,PhantomClanTrialModel.State.CANCELLED,PhantomClanTrialModel.Reason.LEADER_AWAY,now,"");
t=new PhantomClanTrialModel.Trial(t.clan(),t.clanName(),t.name(),t.style(),t.kind(),t.level(),900_000_000_000L,1,t.left(),1,PhantomClanTrialModel.State.RUN,PhantomClanTrialModel.Reason.NONE,now,"");
for(int i=0;i<200;i++){t=PhantomClanTrialModel.deal(t,20000+i,1,now);assert PhantomClanTrialModel.encode(t).length()<=255:i+" "+PhantomClanTrialModel.encode(t).length();}
assert t.done()==201&&t.used().endsWith(",20199")&&!t.used().startsWith(","):t.used();
var again=PhantomClanTrialModel.deal(t,20199,1,now);assert again==t:"последний товар второй раз не считается";
String old=String.join(",",java.util.stream.IntStream.range(0,60).mapToObj(i->""+(10000+i)).toList());
var grown=new PhantomClanTrialModel.Trial(t.clan(),t.clanName(),t.name(),t.style(),t.kind(),t.level(),t.goal(),t.done(),t.left(),1,t.state(),t.reason(),now,old);
assert PhantomClanTrialModel.encode(grown).length()<=255:"уже выросшая запись чинится";assert PhantomClanTrialModel.decode(PhantomClanTrialModel.encode(grown)).used().endsWith("10059");}}
""")

    def test_own_people_do_not_hunt_a_red(self):
        java("OwnRed", """
class Player{int clan,ally;Player(int c,int a){clan=c;ally=a;}int getClanId(){return clan;}int getAllyId(){return ally;}}
class PhantomRelations{static boolean friend;static PhantomRelations getInstance(){return new PhantomRelations();}boolean isFriend(Player a,Player b){return friend;}}
class PhantomPk{""" + taken("Pk", "private static boolean own(") + """
}
public class OwnRed{public static void main(String[] a){assert PhantomPk.own(new Player(5,0),new Player(5,0)):"соклан";assert PhantomPk.own(new Player(5,9),new Player(6,9)):"союзник";
assert !PhantomPk.own(new Player(0,0),new Player(0,0)):"без клана — чужие";PhantomRelations.friend=true;assert PhantomPk.own(new Player(1,0),new Player(2,0)):"друг";}}
""")
        src = text("Pk")
        self.assertIn("(own(hunter, pk) && !manager.fights(hunter, pk))", src)
        self.assertIn("isHunting(hunter) && !own(hunter, pk) && brave(hunter, pk)", src)

    def test_olympiad_queue_gives_way(self):
        java("Queue", """
import java.util.*;
class Player{boolean mode;int game=-1;boolean isInOlympiadMode(){return mode;}int getOlympiadGameId(){return game;}int getObjectId(){return 3;}}
class PhantomCompat{static boolean ok=true;static int asked;static boolean olympiadUnregister(Player p){asked++;return ok;}}
class PhantomOlympiad{final Map<Integer,Long> _queued=new HashMap<>(Map.of(3,1L));""" + method(text("Olympiad"), "boolean leaveQueue(") + """
}
public class Queue{public static void main(String[] a){Player p=new Player();PhantomOlympiad o=new PhantomOlympiad();
p.game=2;assert !o.leaveQueue(p)&&PhantomCompat.asked==0:"пара уже есть";p.game=-1;p.mode=true;assert !o.leaveQueue(p)&&PhantomCompat.asked==0:"на стадионе";
p.mode=false;PhantomCompat.ok=false;assert !o.leaveQueue(p)&&o._queued.size()==1;PhantomCompat.ok=true;assert o.leaveQueue(p)&&o._queued.isEmpty();}}
""")
        invited = method(text("CompanionManager"), "public synchronized void onInvited(")
        self.assertLess(invited.index("availablePartySlots"), invited.index("leaveQueue(phantom)"))  # из очереди — только когда больше ничто не откажет
        self.assertLess(invited.index("leaveQueue(phantom)"), invited.index("acceptPartyJoin"))
        self.assertIn('PhantomSiege.getInstance().inBattle(player)', method(text("HunterManager"), "String inviteRefusal("))

    def test_stalls_return_after_the_horde(self):
        java("Stalls", """
import java.util.*;import java.util.concurrent.*;
class Location{final String n;Location(String s){n=s;}}
class Player{final int id;boolean store=true,dead;Location at;double far;Player(int i){id=i;}boolean isSpawned(){return true;}boolean isInStoreMode(){return store;}boolean isDead(){return dead;}int getInstanceId(){return 0;}int getObjectId(){return id;}double calculateDistance3D(Location l){return far;}void teleToLocation(Location l,boolean r){at=l;}}
class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class PhantomHorde{final Map<Integer,Location> _stalls=new ConcurrentHashMap<>();Location refuge(int id){return new Location("safe");}""" + method(text("Horde", HIGH_FIVE), "private void stallsHome(") + """
void go(){stallsHome();}}
public class Stalls{public static void main(String[] a){PhantomHorde h=new PhantomHorde();for(int i=1;i<4;i++)h._stalls.put(i,new Location("home"+i));
Player one=new Player(1),two=new Player(2);two.far=900;World.all.put(1,one);World.all.put(2,two);h.go();
assert one.at.n.equals("home1")&&two.at==null&&h._stalls.keySet().equals(Set.of(3)):"вернулась своя, ушедшая сама — не трогаем, не вошедшую ждём";
World.all.put(3,new Player(3));h.go();assert h._stalls.isEmpty();}}
""")
        src = text("Horde", HIGH_FIVE)
        self.assertIn("next._stalls.putAll(saved._stalls);\n\t\t\t\t\tnext.save();", src)
        self.assertEqual(src.count("sendHome(saved)"), 2)

    def test_tied_clan_is_not_dissolved(self):
        self.assertIn("|| PhantomClanFate.holds(clan))", method(text("ClanPower"), "private boolean tryCollapse("))
        self.assertIn("PhantomClanFate.holds(clan)", method(text("HunterClans"), "boolean dissolveLonely("))
        for name, signature in (("ClanPower", "private void collapse("), ("HunterClans", "private void dissolve(")):
            body = method(text(name), signature)
            self.assertLess(body.index("PhantomClanWars.forget(clan)"), body.index("destroyClan("))
        hall = text("ClanHall", HIGH_FIVE)
        for signature in ("private static void bid(", "private void functions(", "private static long goal("):
            self.assertIn("PhantomClanPower.hasLiving(clan)", method(hall, signature))


class AuditWiringTest(unittest.TestCase):
    def test_a_question_about_the_price_is_not_consent(self):
        answer = text("Services", HIGH_FIVE)
        body = answer[answer.index("reply.refuses(job.price)"):answer.index("private static void status(")]
        self.assertNotIn("reply.any()", body)
        self.assertIn("(reply.word() == Word.YES) || PhantomServiceModel.agrees(text, names)", body)

    def test_fishing_evening_ends_in_time(self):
        src = text("Fishing", HIGH_FIVE)
        shore = method(src, "private static Drive shore(")
        self.assertLess(shore.index("timeUp(evening, now)"), shore.index("walk(player, evening, now)"))
        self.assertIn("(evening.trip.until() > 0)", method(src, "private static boolean timeUp("))

    def test_shield_and_spot_of_the_day(self):
        yogi = text("Seasonal")
        self.assertLess(yogi.index("PAPERDOLL_LHAND"), yogi.index("equipItem(staff)"))
        self.assertLess(yogi.index("equipItem(weapon)"), yogi.index("equipItem(shield)"))
        daily = (CORE.parent / "world/WorldDaily.java").read_text(encoding="utf-8")
        self.assertIn("return (spot == null) || (", daily)

    def test_missed_deadline_is_blamed_only_when_remembered(self):
        step = method(text("PlayerCrafter"), "static void step(")
        self.assertIn("final boolean reported = PhantomCraftChain.report(order, Outcome.FAILED, 0, 0);", step)
        self.assertIn('reported ? tr("Срок вышел: %s для %s. Сырьё и плата вернулись заказчику, в твоё имя это пошло срывом.")', step)
        report = method(text("CraftChain"), "static boolean report(")
        self.assertIn("!PhantomRepute.enabled()", report)
        self.assertIn("return PhantomRepute.ordered(", report)

    def test_loser_of_a_clan_brings_its_wars_down(self):
        forget = method(text("ClanWars"), "static void forget(")
        self.assertIn("PhantomCompat.warDeclaredBy(other, clan)", forget)
        self.assertIn("PhantomCompat.endWar(clan, other)", forget)


class AuditPatchesTest(unittest.TestCase):
    PATCHES = ROOT / "patches/ct26_highfive"

    def test_santa_gives_to_the_one_he_found(self):
        patch = (self.PATCHES / "0780-saving-santa-gifts.patch").read_text(encoding="utf-8")
        added = [x for x in patch.splitlines() if x.startswith("+") and not x.startswith("+++")]
        self.assertFalse([x for x in added if " player.getVariables()" in x or "\tplayer.getVariables()" in x])
        self.assertIn("(pl.getClient() != null)", patch)

    def test_autoplay_settings_survive_a_hero_without_login(self):
        patch = (self.PATCHES / "0781-autoplay-keep-settings.patch").read_text(encoding="utf-8")
        self.assertIn("+\t\tLOADED.put(player.getObjectId(), player);", patch)
        self.assertLess(patch.index("LOADED.get(player.getObjectId()) != player"), patch.index("LOADED.remove("))


if __name__ == "__main__":
    unittest.main()