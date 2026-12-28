# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""ИИ за рулём. Старый тик, выход и обрыв не оставляют управление второму владельцу; герой-пешка бережёт вещи и кошелёк хозяина."""
import re
import unittest
from tests.test_hunter_market_chat import ROOT
from tests.test_hunter_fishing import body, source, run_java


class Pilot(unittest.TestCase):
    def test_switch(self):
        pilot = body(source("Pilot", "ct26_highfive")).replace("System.currentTimeMillis()", "Check.now")
        for bad in ("setPlayer(", "setClient(", ".store(", "setExp(", ".addItem(", "Driver.prepare("):
            self.assertNotIn(bad, pilot)
        packets = sorted({*re.findall(r"packet instanceof (\w+)", pilot), "Move", "Attack", "Trade"})
        # Берём именно развилки Player.doDie из двух последовательных патчей.
        def added(name, part):
            lines = (ROOT / "patches/ct26_highfive" / name).read_text(encoding="utf8").splitlines()
            line, = [s[1:].strip() for s in lines if s.startswith("+") and part in s]
            return line.replace("org.l2jmobius.gameserver.managers.phantom.", "")
        delivery = "0760-watch-delivery.patch"
        death = "\n".join([added(delivery, "final boolean insured ="), "dead=true;",
            added(delivery, "final boolean driven ="), added("0710-alts.patch", "if (!driven)"), "items--;",
            added("0710-alts.patch", "if (!driven &&"), "xp--;",
            added(delivery, "if (!insured &&"), "penalty++;", added(delivery, "PhantomPilot.passed(this)")])
        run_java(self, STUB.replace("// DEATH", death) + pilot + "".join("class "+k+" extends ClientPacket{}\n" for k in packets))


class Guests(unittest.TestCase):
    """Сторож героя-пешки: настоящий PhantomGuests."""

    def test_bag_and_purse(self):
        run_java(self, GUESTS + body(source("Guests")).replace("public final class", "final class").replace("System.currentTimeMillis()", "Check.clock"))

    def test_gifts_are_neither_burnt_nor_worn(self):
        """Соски и банки из награды автобой не жжёт, а вещь хозяина герой надевает только в пустое место."""
        outfit = source("HunterOutfit")
        methods = "".join(cut(outfit, s) for s in ("static long count(Player player, int itemId)", "static void spareGifts(", "private static boolean equipJewel(",
                                                  "static int shotId(Player player)", "private static int noviceShot(", "private static long noviceShots("))
        run_java(self, GIFTS.replace("/* METHODS */", methods))
        drops = cut(outfit, "static int equipBetterDrops(")
        self.assertIn("> expertise) || !PhantomGuests.mayWear(player, item))", drops)
        self.assertLess(drops.index("mayWear(player, item)"), drops.index("equipJewel(player, item)"))
        # То же правило — на всех остальных путях: купленное, лежащее в сумке, лавка, пустые руки, расчёт по силе вещи, красный лучник.
        for method, rule in (("static boolean equipBought(", "candidate.isEquipable() && PhantomGuests.mayWear(player, candidate)"), ("static Item wear(", "if (!PhantomGuests.mayWear(player, item))"), ("static void rearm(", "&& PhantomGuests.mayWear(player, item))"),
                             ("static double upgradeRank(", "|| !PhantomGuests.mayWear(player, item))"), ("private static List<String> buyJewels(", "if (!PhantomGuests.mayBuy(player, slot, jewel(grade, slot)))"),
                             ("static List<Offer> buyOffers(Player player, PhantomTemplate template, Map<Integer, Long> goods)", "offers.removeIf(offer -> !PhantomGuests.mayBuy("), ("static List<String> buyGear(", "(spare != null) && PhantomGuests.mayBuy(player, spare) &&")):
            self.assertIn(rule, cut(outfit, method), method)
        equipment = source("Equipment", "ct26_highfive")
        self.assertTrue(cut(equipment, "private static boolean replaceable(").split("{", 1)[1].lstrip().startswith("if (!PhantomGuests.mayReplace(player, worn, next))"))
        self.assertIn("outOfAmmo(red) || PhantomGuests.is(red))", source("Red"))

    def test_owner_is_untouched_by_common_passes(self):
        manager, outfit = source("HunterManager"), source("HunterOutfit")
        think = manager[manager.index("\tprivate void think("):manager.index("\tprivate boolean announced(")]
        # Необратимое и чужие затеи герою закрыты в самом такте; общие обходы его не видят: _hunters.values() гостей не отдаёт.
        for call in ("PhantomClanInvite.getInstance().process(", "PhantomDuel.getInstance().drive(", "PhantomSiege.getInstance().drive(", "PhantomProfessionQuest.tick(",
                     "PhantomSorties.getInstance().scouts(", "PhantomSpotDispute.getInstance().tick(", "PhantomFarLife.getInstance().tick("):
            line = next(row for row in think.splitlines() if call in row)
            self.assertIn("!hunter.guest && ", line, call)
        for drive in ("event", "olympiad", "clanDuel", "caravan", "tradition", "newYear", "outcast", "meeting"):
            self.assertIn(f"PhantomEvents.Drive {drive} = hunter.guest ? PhantomEvents.Drive.NONE : ", think)
        chores = outfit[outfit.index("\tstatic List<String> guestChores("):]
        chores = chores[:chores.index("\n\t}\n")]
        for bad in ("Enchant", "buyProfession", "applyDyes", "ClanStock", "SevenSigns", "setPlayerClass", "giveAvailableSkills", "skillEnchant"):
            self.assertNotIn(bad, chores)
        tune = outfit[outfit.index("\tstatic void tune("):]
        tune = tune[:tune.index("\n\t}\n")]
        self.assertNotIn("setPlayerClass", tune)
        self.assertNotIn("giveAvailableSkills", tune)
        for name in ("despawn(", "despawnHunter(", "resetHunter("):
            text = source("Manager")
            at = text.index("public synchronized boolean " + name)
            self.assertIn("PhantomGuests.named(template.getName())", text[at:at + 260], name)
        self.assertNotIn("player.getAdena()", outfit, "решения о деньгах — через PhantomGuests.purse")


def cut(text, signature):
    at = text.index("\t" + signature)
    return text[at:text.index("\n\t}", at) + 3] + "\n"


GIFTS = """
import java.util.*;import java.util.stream.*;
class Check{static final int NOVICE_SPIRITSHOT=5790,NOVICE_SOULSHOT=5789;static final EnumSet<BodyPart> JEWELS=EnumSet.of(BodyPart.NECK,BodyPart.LR_FINGER);
 static boolean caster(Player p){return false;}static int weaponGrade(Player p){return 0;}static int ordinaryShot(Player p){return 1835;}static int perCast(Player p){return 1;}
 static int[] jewelSlots(BodyPart b){return b==BodyPart.NECK?new int[]{4}:new int[]{13,14};}
 static int synced;static void syncShots(Player p){synced++;p.shots.clear();if(count(p,shotId(p))>0)p.shots.add(shotId(p));p.potion=count(p,1061)>0?1061:0;}
/* METHODS */
 public static void main(String[] a){Player p=new Player();p.bag.put(1835,500L);p.bag.put(1061,30L);syncShots(p);assert p.shots.equals(Set.of(1835))&&p.potion==1061;synced=0;spareGifts(p);assert synced==0;
  // Квест дал соски новичка и банки: заряжает и пьёт по-прежнему своё.
  p.bag.put(5789,7000L);p.bag.put(1061,130L);PhantomGuests.gifts.put(5789,7000L);PhantomGuests.gifts.put(1061,100L);assert shotId(p)==1835&&count(p,5789)==0&&count(p,1061)==30;spareGifts(p);assert synced==0;
  // Свои банки и соски вышли: подаренное не трогает.
  p.bag.put(1061,110L);spareGifts(p);assert synced==1&&p.potion==0&&p.shots.equals(Set.of(1835));p.bag.remove(1835);spareGifts(p);assert p.shots.isEmpty()&&count(p,1061)==0;int once=synced;spareGifts(p);assert synced==once;
  PhantomGuests.gifts.clear();assert shotId(p)==5789:"пешка жжёт соски новичка, как жгла";
  // Кольцо: пустой палец, потом самое дешёвое из тех, что снять можно.
  Item gold=new Item(BodyPart.LR_FINGER,500),iron=new Item(BodyPart.LR_FINGER,10),ruby=new Item(BodyPart.LR_FINGER,900);assert equipJewel(p,iron)&&equipJewel(p,gold)&&p.worn.size()==2;PhantomGuests.locked=iron;assert equipJewel(p,ruby)&&p.worn.containsValue(iron)&&!p.worn.containsValue(gold);PhantomGuests.locked=null;assert equipJewel(p,gold)&&!p.worn.containsValue(iron);}}
class PhantomWallet{static boolean careful(){return false;}}
enum BodyPart{NECK,LR_FINGER,LR_HAND,R_HAND,L_HAND,FULL_ARMOR,LEGS,CHEST;static int getPaperdollIndex(BodyPart b){return switch(b){case NECK->4;case LR_FINGER->13;case LR_HAND,R_HAND->5;case L_HAND->7;case FULL_ARMOR,CHEST->6;case LEGS->11;};}BodyPart getBodyPart(){return this;}}
class Inventory{static final int PAPERDOLL_RHAND=5,PAPERDOLL_LHAND=7,PAPERDOLL_CHEST=6,PAPERDOLL_LEGS=11;}
class Item{BodyPart part;long n;int slot;Item(BodyPart b,long price){part=b;n=price;}Item(long c){n=c;}Item getTemplate(){return this;}BodyPart getBodyPart(){return part;}long getReferencePrice(){return n;}int getLocationSlot(){return slot;}long getCount(){return n;}}
class PhantomCompat{static int gradelessShot(boolean mage){return 0;}static double jewelRank(Player p,Item i,boolean e){return 0;}}
class PhantomGuests{static Item locked;static Map<Integer,Long> gifts=new HashMap<>();static boolean mayReplace(Player p,Item w,Item n){return w!=locked;}static boolean gifted(Player p){return !gifts.isEmpty();}static long free(Player p,int id,long have){long g=gifts.getOrDefault(id,0L);return g==0?have:have-g>20?have-g:0;}}
class Player{Map<Integer,Long> bag=new HashMap<>();Map<Integer,Item> worn=new HashMap<>();void unEquipItemInSlot(int s){worn.remove(s);}void equipItem(Item i){i.slot=worn.containsKey(13)?14:13;worn.put(i.slot,i);}Set<Integer> shots=new TreeSet<>();int potion;Player getInventory(){return this;}Item getItemByItemId(int id){return bag.containsKey(id)?new Item(bag.get(id)):null;}Item getPaperdollItem(int s){return worn.get(s);}Set<Integer> getAutoSoulShot(){return shots;}Player getAutoUseSettings(){return this;}int getAutoPotionItem(){return potion;}}
"""

GUESTS = """
import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.concurrent.locks.*;import java.util.stream.*;
class Check{static long clock=1;static Item gear(int id,BodyPart part,int grade,long price){Item i=new Item(id);i.type=id;i.t=new ItemTemplate(id,part,grade,price);return i;}
public static void main(String[] args){
 Item sword=new Item(1),loot=new Item(2);Player hero=new Player("Hero",7,10050);hero.bag.add(sword);World.now=hero;PhantomHuntersConfig.HUNTER_PILOT_SPEND=50;
 assert !PhantomGuests.is(hero)&&PhantomGuests.purse(hero)==10050&&!PhantomGuests.keeps(hero,sword)&&!PhantomGuests.named("hero");
 ReentrantLock lock=new ReentrantLock();PhantomTemplate t=PhantomGuests.open(hero,lock);hero.bag.add(loot);
 assert PhantomGuests.is(hero)&&PhantomGuests.named("HERO")&&PhantomGuests.template("hero")==t&&PhantomGuests.player(t)==hero&&PhantomGuests.lock(hero)==lock;
 assert PhantomGuests.keeps(hero,sword)&&!PhantomGuests.keeps(hero,loot):"добытое продавать можно";
 assert PhantomGuests.purse(hero)==5000;hero.adena+=700;assert PhantomGuests.purse(hero)==5700:"заработанное — сверх доли";hero.adena=5000;assert PhantomGuests.purse(hero)==0;
 assert Arrays.equals(t.classes,new int[]{44,45,46})&&t.gear.size()==1:"путь заканчивается нынешней профессией";
 assert !PhantomGuests.watched(hero);hero.client=new GameClient();assert PhantomGuests.watched(hero);
 // Награда за квест, подарок, письмо — вещь хозяина с той же минуты. Выбитое, поднятое, купленное и выручка — как раньше.
 hero.adena=9000;for(ItemProcessType how:ItemProcessType.values()){boolean own=!EnumSet.of(ItemProcessType.LOOT,ItemProcessType.PICKUP,ItemProcessType.SWEEP,ItemProcessType.BUY,ItemProcessType.SELL).contains(how);
  Item ring=new Item(100+how.ordinal());ring.type=1508;hero.bag.add(ring);PhantomGuests.received(hero,how,1508,1);assert PhantomGuests.keeps(hero,ring)==own:how;hero.bag.remove(ring);
  long before=PhantomGuests.purse(hero);hero.adena+=1000;PhantomGuests.received(hero,how,57,1000);assert PhantomGuests.purse(hero)-before==(own?0:1000):how+" "+(PhantomGuests.purse(hero)-before);}
 // Письмо с оплатой — деньги хозяина. А на билет товарищ даёт билетом и потратить.
 {long before=PhantomGuests.purse(hero);hero.adena+=700;PhantomGuests.received(hero,ItemProcessType.TRANSFER,57,700);assert PhantomGuests.purse(hero)==before;PhantomGuests.lent(hero,700);assert PhantomGuests.purse(hero)==before+700;}
 // Живой бросил на землю — подарок; своё, брошенное пешкой и выбитое с моба — добыча. Одна стопка гасит один подбор, кто бы ни поднял.
 {Player friend=new Player("Friend",20,0),pawn=new Player("Pawn",21,0);PhantomManager.pawns.add(pawn);Item blade=new Item(300);blade.type=77;Item pile=new Item(301);pile.type=57;pile.count=400;Item junk=new Item(302);junk.type=78;
  PhantomGuests.dropped(friend,blade);PhantomGuests.dropped(friend,pile);PhantomGuests.dropped(pawn,junk);PhantomGuests.received(hero,ItemProcessType.PICKUP,77,1);assert !PhantomGuests.keeps(hero,blade):"ещё лежит — подняли другое";
  blade.spawned=pile.spawned=junk.spawned=false;hero.bag.addAll(List.of(blade,junk));PhantomGuests.received(hero,ItemProcessType.PICKUP,77,1);PhantomGuests.received(hero,ItemProcessType.PICKUP,78,1);assert PhantomGuests.keeps(hero,blade)&&!PhantomGuests.keeps(hero,junk);
  long before=PhantomGuests.purse(hero);hero.adena+=400;PhantomGuests.received(hero,ItemProcessType.PICKUP,57,400);assert PhantomGuests.purse(hero)==before;hero.adena+=400;PhantomGuests.received(hero,ItemProcessType.PICKUP,57,400);assert PhantomGuests.purse(hero)==before+400;
  Item seen=new Item(303);seen.type=79;PhantomGuests.dropped(friend,seen);seen.spawned=false;PhantomGuests.received(friend,ItemProcessType.PICKUP,79,1);Item found=new Item(304);found.type=79;hero.bag.add(found);PhantomGuests.received(hero,ItemProcessType.PICKUP,79,1);assert !PhantomGuests.keeps(hero,found);hero.bag.removeAll(List.of(blade,junk,found));}
 assert PhantomGuests.gifted(hero)&&PhantomGuests.free(hero,1061,50)==50;PhantomGuests.received(hero,ItemProcessType.QUEST,1061,100);
 // Своих тридцать, подаренных сто: жечь можно свои, и с запасом на такт.
 assert PhantomGuests.free(hero,1061,130)==30&&PhantomGuests.free(hero,1061,121)==21&&PhantomGuests.free(hero,1061,120)==0&&PhantomGuests.free(hero,1061,60)==0&&PhantomGuests.free(hero,1061,0)==0;
 Player other=new Player("Other",9,10);assert PhantomGuests.free(other,1061,60)==60&&!PhantomGuests.gifted(other);PhantomGuests.received(other,ItemProcessType.QUEST,57,5);assert PhantomGuests.purse(other)==10;
 // Тот же номер после перезахода — уже хозяин, а не пешка.
 Player again=new Player("Hero",7,10);assert !PhantomGuests.is(again)&&PhantomGuests.purse(again)==10;World.now=again;assert PhantomGuests.player(t)==null;PhantomGuests.close(again);assert PhantomGuests.is(hero);
 PhantomGuests.drop(t);assert !PhantomGuests.is(hero)&&!PhantomGuests.named("hero");
 // Включил снова: доля та же, а не новая половина. Нажитое хозяином делится, подаренное не жгут. Полдня спустя или с другой долей — с чистого листа.
 PhantomHuntersConfig.HUNTER_PILOT_SPEND=50;Player rich=new Player("Rich",30,10000);World.now=rich;PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==5000;Item vial=new Item(400);vial.type=1061;vial.count=100;rich.bag.add(vial);PhantomGuests.received(rich,ItemProcessType.QUEST,1061,100);rich.adena=6000;PhantomGuests.close(rich);
 PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==1000&&PhantomGuests.free(rich,1061,100)==0:PhantomGuests.purse(rich);rich.adena=5000;PhantomGuests.close(rich);PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==0;PhantomGuests.close(rich);
 rich.adena+=2000;vial.count=40;PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==1000&&PhantomGuests.free(rich,1061,70)==30;PhantomGuests.close(rich);rich.adena=3000;PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==0;rich.adena+=10;assert PhantomGuests.purse(rich)==10:"заработанное — сверх";PhantomGuests.close(rich);
 clock+=13*3600000L;PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==1500&&!PhantomGuests.gifted(rich):PhantomGuests.purse(rich);PhantomTemplate gone=PhantomGuests.template("rich");rich.adena=1510;PhantomGuests.drop(gone);PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==0:"и после обрыва";PhantomGuests.close(rich);PhantomHuntersConfig.HUNTER_PILOT_SPEND=100;PhantomGuests.open(rich,lock);assert PhantomGuests.purse(rich)==1500;PhantomGuests.close(rich);
 // Надетое. Хозяйское снимает только ради заметно лучшего своего; точёное, с аугментом, геройское, с атрибутом и из комплекта — никогда. Вещь хозяина — только в пустое место.
 Player w=new Player("Worn",40,0);Item mine=gear(1,BodyPart.R_HAND,2,1000),spare=gear(2,BodyPart.R_HAND,3,9000);w.bag.addAll(List.of(mine,spare));mine.on=true;w.worn.put(5,mine);World.now=w;assert PhantomGuests.mayWear(w,spare)&&PhantomGuests.mayBuy(w,spare.t):"не под ИИ — не его дело";PhantomGuests.open(w,lock);
 assert !PhantomGuests.mayWear(w,spare)&&!PhantomGuests.mayBuy(w,spare.t)&&PhantomGuests.spare(w,2):"такая у хозяина уже есть";
 Item better=gear(3,BodyPart.R_HAND,3,9000),same=gear(4,BodyPart.R_HAND,2,1240),notable=gear(5,BodyPart.R_HAND,2,1250),lower=gear(6,BodyPart.R_HAND,1,90000);for(Item i:List.of(better,same,notable,lower))assert PhantomGuests.mayWear(w,i)==(i==better||i==notable)&&PhantomGuests.mayBuy(w,i.t)==PhantomGuests.mayWear(w,i):i.id;
 mine.enchant=1;assert !PhantomGuests.mayWear(w,better);mine.enchant=0;mine.augmented=true;assert !PhantomGuests.mayWear(w,better)&&!PhantomGuests.mayBuy(w,better.t);mine.augmented=false;mine.t.hero=true;assert !PhantomGuests.mayWear(w,better);mine.t.hero=false;PhantomCompat.treasure=mine;assert !PhantomGuests.mayWear(w,better);PhantomCompat.treasure=null;assert PhantomGuests.mayWear(w,better);
 w.bag.add(better);better.enchant=5;w.worn.put(5,better);assert PhantomGuests.mayWear(w,lower)&&!PhantomGuests.mayWear(w,spare):"надетое самим — как у пешки";w.worn.clear();assert PhantomGuests.mayWear(w,spare)&&PhantomGuests.mayWear(w,lower);
 Item shield=gear(7,BodyPart.L_HAND,2,500),pole=gear(8,BodyPart.LR_HAND,3,9000),arrows=gear(9,BodyPart.L_HAND,0,1),legs=gear(10,BodyPart.LEGS,2,500),robe=gear(11,BodyPart.FULL_ARMOR,3,9000),ring=gear(12,BodyPart.LR_FINGER,2,500),ring2=gear(13,BodyPart.LR_FINGER,2,500),gem=gear(14,BodyPart.LR_FINGER,3,900);arrows.etc=true;Player k=new Player("Knight",41,0);k.bag.addAll(List.of(shield,arrows,legs,ring,ring2));World.now=k;PhantomGuests.open(k,lock);
 k.worn.put(7,shield);assert PhantomGuests.mayWear(k,pole);shield.enchant=3;assert !PhantomGuests.mayWear(k,pole):"двуручное сняло бы щит";k.worn.put(7,arrows);assert PhantomGuests.mayWear(k,pole);k.worn.clear();
 k.worn.put(11,legs);legs.enchant=3;assert !PhantomGuests.mayWear(k,robe);k.worn.clear();k.bag.add(robe);k.worn.put(6,robe);assert !PhantomGuests.mayWear(k,legs);PhantomGuests.received(k,ItemProcessType.REWARD,0,0);k.worn.clear();
 k.worn.put(13,ring);assert PhantomGuests.mayWear(k,ring2);k.worn.put(14,ring2);assert !PhantomGuests.mayWear(k,ring)&&PhantomGuests.mayWear(k,gem);ring.enchant=1;assert PhantomGuests.mayWear(k,gem)&&!PhantomGuests.mayReplace(k,ring,gem)&&PhantomGuests.mayReplace(k,ring2,gem);ItemData.all.put(14,gem.t);ItemData.all.put(12,ring.t);assert !PhantomGuests.mayBuy(k,13,14)&&PhantomGuests.mayBuy(k,14,14)&&PhantomGuests.mayBuy(k,13,0)&&PhantomGuests.mayBuy(hero,13,14):"прилавок с бижутерией";ring2.enchant=1;assert !PhantomGuests.mayWear(k,gem);PhantomGuests.close(k);World.now=hero;
 PhantomHuntersConfig.HUNTER_PILOT_SPEND=0;hero.adena=99;PhantomGuests.open(hero,lock);assert PhantomGuests.purse(hero)==0;hero.adena+=5;assert PhantomGuests.purse(hero)==5;PhantomGuests.close(hero);assert !PhantomGuests.is(hero);
}}
class PhantomHuntersConfig{static int HUNTER_PILOT_SPEND;}
class Item{int id,type,enchant;long count=1;boolean spawned=true,on,augmented,etc;ItemTemplate t;Item(int i){id=i;}int getObjectId(){return id;}int getId(){return type;}long getCount(){return count;}boolean isSpawned(){return spawned;}boolean isEquipped(){return on;}int getEnchantLevel(){return enchant;}boolean isAugmented(){return augmented;}boolean isEtcItem(){return etc;}ItemTemplate getTemplate(){return t;}}
class ItemTemplate{int id,grade;long price;BodyPart part;boolean hero;ItemTemplate(int i,BodyPart b,int g,long p){id=i;part=b;grade=g;price=p;}int getId(){return id;}BodyPart getBodyPart(){return part;}ItemTemplate getCrystalType(){return this;}int getLevel(){return grade;}long getReferencePrice(){return price;}boolean isHeroItem(){return hero;}}
enum BodyPart{NECK,LR_FINGER,LR_HAND,R_HAND,L_HAND,FULL_ARMOR,LEGS,CHEST;static int getPaperdollIndex(BodyPart b){return switch(b){case NECK->4;case LR_FINGER->13;case LR_HAND,R_HAND->5;case L_HAND->7;case FULL_ARMOR,CHEST->6;case LEGS->11;};}}
class ItemData{static Map<Integer,ItemTemplate> all=new HashMap<>();static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return all.get(id);}}
class PhantomCompat{static Item treasure;static boolean treasured(Player p,Item i){return i==treasure;}}
class PhantomManager{static Set<Player> pawns=new HashSet<>();static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return pawns.contains(p)||PhantomGuests.is(p);}}
class PhantomHunterOutfit{static final Set<BodyPart> JEWELS=Set.of(BodyPart.NECK,BodyPart.LR_FINGER);static int[] jewelSlots(BodyPart b){return b==BodyPart.NECK?new int[]{4}:new int[]{13,14};}static BodyPart wornBodyPart(Player p,int s){return p.worn.containsKey(s)?p.worn.get(s).t.part:null;}}
enum ItemProcessType{NONE,DROP,LOOT,PICKUP,SWEEP,DEATH,COMPENSATE,TRANSFER,CRAFT,BUY,SELL,FEE,REFUND,RESTORE,REWARD,QUEST,DESTROY}
class Inventory{Item getPaperdollItem(int s){return ((Player)this).worn.get(s);}static final int ADENA_ID=57,PAPERDOLL_RHAND=5,PAPERDOLL_LHAND=7,PAPERDOLL_CHEST=6,PAPERDOLL_LEGS=11;}
class GameClient{boolean isDetached(){return false;}}
class PlayerClass{int id;PlayerClass parent;PlayerClass(int i,PlayerClass p){id=i;parent=p;}int getId(){return id;}PlayerClass getParent(){return parent;}}
class Location{Location(int a,int b,int c,int d){}}
class World{static Player now;static Player getPlayer(int id){return now;}}
class Player extends Inventory{Map<Integer,Item> worn=new HashMap<>();Item getItemByItemId(int t){return bag.stream().filter(i->i.type==t).findFirst().orElse(null);}String name;int id;long adena;List<Item> bag=new ArrayList<>();GameClient client;Player(String n,int i,long a){name=n;id=i;adena=a;}
 int getObjectId(){return id;}String getName(){return name;}long getAdena(){return adena;}Player getInventory(){return this;}List<Item> getItems(){return bag;}List<Item> getAllItemsByItemId(int t){return bag.stream().filter(i->i.type==t).toList();}GameClient getClient(){return client;}
 PlayerClass getPlayerClass(){return new PlayerClass(46,new PlayerClass(45,new PlayerClass(44,null)));}Player getAppearance(){return this;}boolean isFemale(){return false;}byte getFace(){return 0;}byte getHairStyle(){return 0;}byte getHairColor(){return 0;}
 int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}int getHeading(){return 0;}}
class PhantomConsta{enum R{DAMAGE}static R role(Player p){return R.DAMAGE;}}
class PhantomTemplate{enum Role{DAMAGE}static class Gear{}String name;int[] classes;List<Gear> gear;PhantomTemplate(String n,Role r,boolean f,byte a,byte b,byte c,int[] cl,Location l,List<Gear> g,String al,String k,float s){name=n;classes=cl;gear=g;assert k.equals("hunter");}
 String getName(){return name;}boolean plays(int id){return Arrays.stream(classes).anyMatch(x->x==id);}List<Gear> getAllGear(){return gear;}}
class PhantomData{static PhantomData getInstance(){return new PhantomData();}List<PhantomTemplate> getHunters(){return List.of(new PhantomTemplate("a",null,false,(byte)0,(byte)0,(byte)0,new int[]{1},null,List.of(),"","hunter",1),new PhantomTemplate("b",null,false,(byte)0,(byte)0,(byte)0,new int[]{44,45,46},null,List.of(new PhantomTemplate.Gear()),"","hunter",1));}}
"""


STUB = """
import java.util.concurrent.*;
import java.util.concurrent.locks.*;
class Check {
 static Player p=World.p; static long now=1;
 static boolean consume(ClientPacket packet,String s){return PhantomPilot.consume(p,packet,s);}
 static void swap(){assert consume(new Say2(),".pilot");}
 public static void main(String[] args){
  swap();assert !PhantomPilot.active(p);
  PhantomHuntersConfig.HUNTER_PILOT=true;
  p.flag=1;swap();assert !PhantomPilot.active(p);p.flag=0;
  p.karma=1;swap();assert !PhantomPilot.active(p);p.karma=0;
  p.cursed=true;swap();assert !PhantomPilot.active(p);p.cursed=false;
  swap();assert PhantomPilot.active(p);
  var old=ThreadPool.job;old.run();assert PhantomAltsDriver.calls==1;
  for(var x:List.of(new Move(),new Attack(),new Trade()))assert consume(x,"");
  assert p.failed==3;
  for(var x:List.of(new RequestItemList(),new RequestSkillList(),new RequestQuestList(),new RequestShowMiniMap()))assert !consume(x,"");
  assert !consume(new Say2(),"привет") && consume(new Say2(),".trade");
  swap();assert p.failed==4;swap();old.run();assert PhantomAltsDriver.calls==1;
  PhantomPilot.disconnected(p.c);assert !PhantomPilot.active(p);
  ThreadPool.job.run();assert PhantomAltsDriver.calls==1;
  // Смерть управления не возвращает: пешка встанет в городе сама. «В деревню» нажал хозяин — решает он.
  swap();p.dead=true;ThreadPool.job.run();assert PhantomPilot.active(p);assert consume(new Move(),"")&&PhantomPilot.active(p);
  assert !consume(new RequestRestartPoint(),"")&&!PhantomPilot.active(p);p.dead=false;
  // Выход и рестарт: сперва управление хозяину, иначе вопрос «продолжить с ИИ» не задать.
  swap();assert !consume(new Logout(),"")&&!PhantomPilot.active(p);swap();assert !consume(new RequestRestart(),"")&&!PhantomPilot.active(p);
  // Место героя клиент не поправляет: молча, без «действие не удалось».
  swap();int failed=p.failed;assert consume(new ValidatePosition(),"")&&p.failed==failed;
  // Дела пешки управление не снимают, а включить посреди них нельзя.
  p.auto=true;ThreadPool.job.run();assert PhantomPilot.active(p);swap();assert !PhantomPilot.active(p);swap();assert !PhantomPilot.active(p);p.auto=false;
  // Дело сменилось — одна строка хозяину, а не по строке в секунду.
  p.said=0;swap();int hello=p.said;PhantomHunterManager.doing="Качаюсь";ThreadPool.job.run();ThreadPool.job.run();assert p.said==hello+1:p.said;PhantomHunterManager.doing="Иду";ThreadPool.job.run();assert p.said==hello+2;PhantomHunterManager.doing=null;swap();
  // Растёт только счёт квеста — не чаще раза в пять минут.
  swap();hello=p.said;for(int i=1;i<9;i++){PhantomHunterManager.doing="Делаю квест Orc Hunting: "+i+" из 10.";ThreadPool.job.run();now+=1000;}assert p.said==hello+1:p.said;now+=300000;PhantomHunterManager.doing="Делаю квест Orc Hunting: 9 из 10.";ThreadPool.job.run();assert p.said==hello+2;PhantomHunterManager.doing=null;swap();
  // Отчёт — после двух минут, а сдвинулся квест — и раньше.
  swap();int sent=PhantomAltsCommand.sent;swap();assert PhantomAltsCommand.sent==sent;swap();PhantomRealQuests.moved=true;swap();assert PhantomAltsCommand.sent==sent+1;PhantomRealQuests.moved=false;swap();now+=120000;swap();assert PhantomAltsCommand.sent==sent+2;
  // Клиент завис на загрузке: через минуту прилёт засчитывает сервер.
  swap();p.teleporting=true;ThreadPool.job.run();assert p.landed==0;now+=60000;ThreadPool.job.run();assert p.landed==1&&PhantomPilot.active(p);p.teleporting=false;swap();
  swap();int freed=PhantomAltsDriver.released;swap();assert PhantomAltsDriver.released==freed+1&&!PhantomPilot.active(p);
  swap();
  Creature mob=new Creature(); now+=29999;assert !PhantomPilot.insured(p,mob);
  now++;assert PhantomPilot.insured(p,mob);
  // Приглашение в пати от пешки рядом управление не снимает, открытый обмен — снимает.
  p.asked=true;assert PhantomPilot.insured(p,mob);int thought=PhantomAltsDriver.calls;ThreadPool.job.run();assert PhantomPilot.active(p) && PhantomAltsDriver.calls==thought+1;
  p.trade=mob;ThreadPool.job.run();assert PhantomPilot.active(p);p.trade=null;swap();
  swap();assert !PhantomPilot.active(p);p.asked=false;swap();assert PhantomPilot.active(p);now+=30000;
  assert !PhantomPilot.insured(p,p); 
  p.die(mob);assert PhantomPilot.active(p) && p.xp==100 && p.items==2 && p.penalty==0;
  p.dead=false;swap();swap();p.die(mob);assert p.xp<100 && p.items==1 && p.penalty==1;
  p.dead=false;PhantomPilot.passed(p);assert !PhantomPilot.active(p);
  swap();PhantomHuntersConfig.HUNTER_PILOT=false;ThreadPool.job.run();assert !PhantomPilot.active(p);
 }
}
class PhantomHuntersConfig {static boolean HUNTER_PILOT;}
class ThreadPool{static Runnable job;static void schedule(Runnable r,int ms){job=r;}}
class ClientPacket{}
class World{static Player p=new Player();static Player getPlayer(int id){return p;}}
class GameClient{Player getPlayer(){return World.p;}boolean isDetached(){return false;}}
class PhantomAlts{static boolean unfit(Player p){return false;}static boolean isDriven(Player p){return false;}static Object totals(Player p){return p;}}
class PhantomHunterManager{static String doing;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}String guestDoing(Player p){return doing;}}
class PhantomAltsCommand{static String report(Session s,Object after){return "";}static int sent;static void send(Player p,String s){sent++;}}
class PhantomRealQuests{static boolean moved;static boolean moved(Player p,ReentrantLock session){return moved;}}
class ValidateLocation{ValidateLocation(Player p){}}
class PhantomWatch{static boolean hidden(Player p){return false;}}
class PhantomSpeech{static boolean en(){return false;}}
class PhantomAltsDriver{static int calls,released; static void live(Session s,long t){assert s.hero==World.p && s.drive.pilot && s.lock.isHeldByCurrentThread(); calls++;}static void release(Session s){assert s.lock.isHeldByCurrentThread();released++;}static void halt(Player p){}}
record Location(int x,int y,int z,int h){}
enum Right{HUNT}
class Hero{Hero(Object...o){}}
class ActionFailed{static Object STATIC_PACKET=new Object();}
enum ZoneId{PVP}
class OlympiadManager{static OlympiadManager getInstance(){return new OlympiadManager();}boolean isRegistered(Player p){return false;}}
class Creature{boolean isMonster(){return true;}boolean isPlayable(){return false;}}
class Session{final ReentrantLock lock=new ReentrantLock();Object before;Session drive=this;boolean pilot,giveBack;int id;Player hero; Location anchor;long since;Session(Hero r,Player o,Set<Right> rights){}}
class Player extends Creature{
 int failed,flag,karma,xp=100,items=2,penalty; boolean cursed,pvp;
 boolean isMonster(){return false;}boolean isPlayable(){return true;}
 void sendPacket(Object o){if(o==ActionFailed.STATIC_PACKET)failed++;else assert o instanceof ValidateLocation;}
 boolean auto,teleporting;int landed;boolean isAutoPlaying(){return auto;}boolean isTeleporting(){return teleporting;}boolean isMoving(){return false;}void onTeleported(){landed++;}
 int getPvpFlag(){return flag;}int getKarma(){return karma;}boolean isCursedWeaponEquipped(){return cursed;}
 boolean isInsideZone(ZoneId z){return pvp;}
 void die(Creature killer){
  boolean insidePvpZone=pvp,insideSiegeZone=false;
  // DEATH
 }
 Player _nevitSystem=this;
 boolean isLucky(){return false;}boolean isOnEvent(){return false;}
 boolean asked;Object trade;boolean isProcessingTransaction(){return asked;}Object getActiveTradeList(){return trade;}
 boolean isAdventBlessingActive(){return false;}
 static class PlayerConfig{static boolean PLAYER_DELEVEL=true;
 }
 GameClient c=new GameClient();boolean dead;
 GameClient getClient(){return c;}int said;void sendMessage(String s){said++;}
 boolean isOnline(){return true;}boolean isAlikeDead(){return dead;}boolean isDead(){return dead;}
 Player getPlayerClass(){return this;}
""" + "".join("boolean is"+k+"(){return false;}\n" for k in
              "ProcessingRequest InOfflineMode InStoreMode Fishing InDuel InSiege Mounted RegisteredOnEvent".split()) + "".join(
    "int get"+k+"(){return 0;}\n" for k in "X Y Z Heading ObjectId AccountName Level Name Id CurrentHp CurrentMp CurrentCp".split()) + "}\n"

