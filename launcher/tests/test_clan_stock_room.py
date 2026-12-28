# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Склад клана пешек полон: новая вещь меняется на самую дешёвую того грейда, которого там больше всего (docs/PHANTOMS.md, 4.207)."""
import unittest

from tests.test_free_buffs import CORE, JAVA, java, method

STOCK = (CORE / "PhantomClanStock.java").read_text(encoding="utf-8").replace("\r\n", "\n")


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class ClanStockRoom(unittest.TestCase):
    def test_exchange(self):
        java("Stock", """
import java.util.*;import java.util.logging.*;
class Grade{int level;Grade(int l){level=l;}int getLevel(){return level;}}
class ItemTemplate{int grade;long price;ItemTemplate(int g,long p){grade=g;price=p;}Grade getCrystalType(){return new Grade(grade);}long getReferencePrice(){return price;}}
class PhantomClanPower{static boolean living;static boolean hasLiving(Clan c){return living;}}
class Item{static int ids;int enchant;int getEnchantLevel(){return enchant;}final int object=++ids,id;final ItemTemplate t;Item(int i,int g,long p){id=i;t=new ItemTemplate(g,p);}int getId(){return id;}int getObjectId(){return object;}String getName(){return "item"+id;}ItemTemplate getTemplate(){return t;}}
enum ItemProcessType{TRANSFER}enum PrivateStoreType{NONE,SELL}
class ItemContainer{final List<Item> items=new ArrayList<>();int slots=200;boolean stuck;List<Item> getItems(){return items;}int getSize(){return items.size();}boolean validateCapacity(int n){return items.size()+n<=slots;}
List<Item> getAllItemsByItemId(int id){return items.stream().filter(i->i.id==id).toList();}
Item transferItem(ItemProcessType p,int object,long n,ItemContainer to,Object who,Object ref){for(Item i:items)if(i.object==object){if(stuck)return null;items.remove(i);to.items.add(i);return i;}return null;}}
class Clan{final ItemContainer stock=new ItemContainer();ItemContainer getWarehouse(){return stock;}String getName(){return "Vespera";}}
class Player{final ItemContainer bag=new ItemContainer();final Clan clan=new Clan();ItemContainer getInventory(){return bag;}Clan getClan(){return clan;}String getName(){return "Buran";}int getLevel(){return 76;}PrivateStoreType getPrivateStoreType(){return PrivateStoreType.NONE;}}
class PhantomHunterOutfit{static boolean junk(Player p,Item i){return true;}}class PhantomCompat{static int expertiseLevel(Player p){return 5;}}
class PhantomClanStock{
static final int COPIES=2,STOCK_LIMIT=150;static final Logger LOGGER=Logger.getLogger("t");static boolean hasStock(Player p){return true;}static boolean gear(Item i){return i.t.grade>0;}
""" + "\n".join(method(STOCK, s).replace("private ", "", 1) for s in ("private static boolean gift(", "private static boolean room(", "private static Item weakest(", "private static void donate(")) + """
}
public class Stock{
static Player full(){Player p=new Player();for(int i=0;i<100;i++)p.clan.stock.items.add(new Item(1000+i,4,1000+i));for(int i=0;i<49;i++)p.clan.stock.items.add(new Item(2000+i,1,10+i));p.clan.stock.items.add(new Item(57,0,1));return p;}
static List<Integer> ids(ItemContainer c){return c.items.stream().map(i->i.id).toList();}
public static void main(String[] a){PhantomClanStock.LOGGER.setLevel(Level.OFF);
Player p=new Player();List<String> log=new ArrayList<>();p.bag.items.add(new Item(5,4,14));PhantomClanStock.donate(p,log);assert ids(p.clan.stock).equals(List.of(5))&&log.size()==1&&p.bag.items.isEmpty():"место есть";
p=full();log.clear();p.bag.items.add(new Item(5,4,14000));PhantomClanStock.donate(p,log);assert ids(p.clan.stock).contains(5)&&p.clan.stock.getSize()==150&&ids(p.bag).equals(List.of(1000)):"место за место: ушла самая дешёвая из многих";
p=full();log.clear();p.clan.stock.items.get(0).enchant=3;p.bag.items.add(new Item(5,4,14000));PhantomClanStock.donate(p,log);assert ids(p.bag).equals(List.of(1001)):"точёное остаётся";
PhantomClanPower.living=true;p=full();log.clear();p.bag.items.add(new Item(5,4,14000));PhantomClanStock.donate(p,log);assert log.isEmpty()&&ids(p.bag).equals(List.of(5))&&p.clan.stock.getSize()==150:"в клане живой: со склада не продаём";PhantomClanPower.living=false;
p=full();log.clear();p.bag.items.add(new Item(6,1,1));PhantomClanStock.donate(p,log);assert ids(p.clan.stock).contains(6)&&ids(p.bag).equals(List.of(1000)):"вещь младшим не вытеснена дорогими";
p=new Player();for(int i=0;i<75;i++){p.clan.stock.items.add(new Item(1000+i,1,10+i));p.clan.stock.items.add(new Item(3000+i,2,100+i));}log.clear();p.bag.items.add(new Item(5,2,500));PhantomClanStock.donate(p,log);assert log.isEmpty()&&ids(p.bag).equals(List.of(5)):"грейдов поровну — не меняет";
p.clan.stock.items.removeIf(i->i.id==3074);p.clan.stock.items.add(new Item(1080,1,90));p.bag.items.clear();p.bag.items.add(new Item(5,2,500));PhantomClanStock.donate(p,log);assert ids(p.bag).equals(List.of(1000)):"на две больше — меняет";
final Item back=p.bag.items.remove(0);log.clear();p.bag.items.add(back);PhantomClanStock.donate(p,log);assert log.isEmpty():"и обратно уже не просится";
p=full();log.clear();p.bag.items.add(new Item(7,4,999));PhantomClanStock.donate(p,log);assert log.isEmpty()&&ids(p.bag).equals(List.of(7)):"хуже худшей — продаст сам";
p=full();log.clear();p.clan.stock.stuck=true;p.bag.items.add(new Item(8,4,14000));PhantomClanStock.donate(p,log);assert log.isEmpty()&&ids(p.bag).equals(List.of(8))&&p.clan.stock.getSize()==150:"старое не отдалось — новое остаётся у него";
p=full();p.clan.stock.slots=100;log.clear();assert ids(p.clan.stock).contains(57);p.bag.items.add(new Item(9,4,14000));PhantomClanStock.donate(p,log);assert ids(p.clan.stock).contains(57):"адену не трогает";}}
""")


if __name__ == "__main__":
    unittest.main()