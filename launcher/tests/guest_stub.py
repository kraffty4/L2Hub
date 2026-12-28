# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Заглушки для учебных стендов: герой хозяина под ИИ (раздел 4.250) в них не участвует, карточки классов (4.251) выключены, у пешек всё по-прежнему."""
import re


CARDS = """
class PhantomClassCards{record Mana(double sit,double stand){}static boolean enabled(){return false;}static <T> void setup(Object p,java.util.List<T> a){}static void forget(Object p){}static boolean mayHold(Object p,Object m,Object s){return true;}static boolean rules(Object p,int id){return false;}static boolean may(Object p,Object s,Object t){return true;}static boolean busy(Object p,long now){return false;}static boolean escaping(Object p){return false;}static boolean formBlocks(Object p,Object s){return false;}static boolean stocks(Object p,int id){return false;}static boolean escapes(Object p,long now){return false;}static boolean tough(Object m){try{final java.lang.reflect.Field f=m.getClass().getDeclaredField("tough");f.setAccessible(true);return f.getBoolean(m);}catch(ReflectiveOperationException e){return false;}}
static void tick(Object p,long now){}static boolean act(Object p,long now,boolean brawl){return false;}static boolean lastStand(Object p){return false;}static boolean names(Object p,int id){return false;}static boolean waits(Object p){return false;}static boolean melee(Object p){return false;}static boolean closes(Object p){return false;}static void settle(Object p,long now){}static void hunts(Object p,long now){}static void release(Object p){}static int hold(Object p){return 0;}static boolean sprint(Object p){return false;}
static boolean servitorFights(Object p){return false;}static int servitorHeal(Object p){return 0;}static int servitorPain(Object p){return 0;}static int servitorOre(Object p){return 0;}static boolean savesServitor(Object p,Object s){return false;}static <T> java.util.List<T> places(Object p,java.util.List<T> spots){return spots;}static boolean heals(Object p,boolean hurt,long now){return false;}
static int keepAway(Object p){return 0;}static int edge(Object p){return 0;}static int hitEdge(Object p){return 1;}static boolean buffing(Object p){return false;}static boolean spiritshots(Object p){return false;}static <T> java.util.List<T> stock(Object p){return java.util.List.of();}static boolean light(Object p,Object m){return true;}static boolean stepsBack(Object p,java.util.List<?> coming,int steps){return false;}static boolean beaten(Object p){return false;}static void stepped(Object p){}
static int potion(Object p,int usual){return usual;}static int potionBeaten(Object p,int usual){return usual;}static double restHp(Object p,double usual){return usual;}}
"""


def with_guests(text: str) -> str:
    # В стендах без стартового набора действуют те же правила, что и в четырёх хрониках без учебной стопки.
    if "PhantomShotStock." in text and "class PhantomShotStock" not in text:
        text += ("\nclass PhantomShotStock { static int prefer(Object p, int id) { return id; }"
                 " static long extra(Object p, int id) { return 0; } }\n")
    if "PhantomClassCards." in text and "class PhantomClassCards" not in text:
        text += CARDS
    if "PhantomClassCardModel." in text and "class PhantomClassCardModel" not in text:
        text += "class PhantomClassCardModel{static final String STAFF=\"STAFF\";record Pick(int id,int least){}}\n"
    if "hunter.guest" in text and "boolean guest;" not in text:
        text = re.sub(r"(\bclass Hunter\s*\{)", r"\1 boolean guest; ", text)
    if "if (mute(" in text and "boolean mute(" not in text:
        text = re.sub(r"(\bclass PhantomChat\b[^{]*\{)", r"\1 static boolean mute(Player p){return false;} ", text, count=1)
    if "return guestChores(" in text and "List<String> guestChores(" not in text:
        text = text.replace("return guestChores(player, template, unsold);", "return null;")
    if "PhantomGuests." not in text or "class PhantomGuests" in text:
        return text
    # Player в стендах бывает вложенным и без public: деньги спрашиваем отражением.
    purse = ("static long purse(Object p){try{for(Class<?> c=p.getClass();c!=null;c=c.getSuperclass())for(java.lang.reflect.Method m:c.getDeclaredMethods())"
             "if(m.getName().equals(\"getAdena\")){m.setAccessible(true);return ((Number)m.invoke(p)).longValue();}}catch(Exception e){throw new AssertionError(e);}return 0;}"
             ) if "PhantomGuests.purse(" in text else ""
    if "PhantomGuests.player(" in text:
        purse += "static <T> T player(Object t){return null;}"
    return (text + "\nclass PhantomGuests{static boolean is(Object p){return false;}static boolean named(String n){return false;}"
            "static boolean watched(Object p){return false;}static boolean keeps(Object p,Object i){return false;}static long free(Object p,int id,long have){return have;}static boolean gifted(Object p){return false;}static void lent(Object p,long n){}static boolean mayWear(Object p,Object i){return true;}static boolean mayBuy(Object p,Object i){return true;}static boolean mayBuy(Object p,int slot,int id){return true;}static boolean mayReplace(Object p,Object w,Object n){return true;}static boolean spare(Object p,int id){return false;}"
            "static Object template(String n){return null;}" + purse + "}\n")
