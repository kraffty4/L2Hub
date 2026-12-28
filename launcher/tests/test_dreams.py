# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мечты пешек и улучшения по кошельку (docs/PHANTOMS.md, §4.201). Настоящий код модуля, сервер — заглушки."""
import json
from pathlib import Path
import re
import unittest

from l2hub import brain, live_presets

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import "))).replace("public final class", "final class")


def dreams_source():
    """В одном файле нет пакетов: вложенные имена модели — полностью."""
    src = body(source("Dreams"))
    for name in ("Dream", "Event", "Facts", "Kind", "Nature", "Note", "Turn"):
        src = re.sub(rf"(?<![\w.\"]){name}(?=[ .>;(),])", f"PhantomDreamModel.{name}", src)
    return src.replace("Rivalry rivalry", "PhantomRivalModel.Rivalry rivalry")


class DreamsTest(unittest.TestCase):
    def test_model(self):
        run_java(self, MODEL + body(source("DreamModel")))

    def test_engine(self):
        run_java(self, ENGINE + dreams_source() + body(source("DreamModel")))

    def test_skill_enchant(self):
        """Заточка умений: шанс и цена сервера, неудача возвращает обычное умение, без SP, денег и книги — ничего."""
        src = source("SkillEnchant", "ct26_highfive")
        run_java(self, SKILLS + src[src.index("final class PhantomSkillEnchant"):])

    def test_wiring(self):
        """Мечта трогает деньги и дела только через эти места."""
        self.assertIn("- PhantomHunterClans.levelSaving(player) - PhantomDreams.saving(player);", source("HunterOutfit"))
        for name, text in (("Enchant", "PhantomDreams.enchantGoal(player, PhantomHeroDream.enchantGoal("), ("HunterClans", "PhantomDreamModel.Kind.CLAN) ? DREAM_FACTOR : 1"),
                           ("Siege", "PhantomDreamModel.Kind.CASTLE"), ("Consta", "PhantomDreamModel.Kind.CONSTA"), ("Chat", "PhantomDreams.onWhisper(speaker, phantom, template, text) || PhantomHeroDream"),
                           ("Raid", "PhantomDreams.getInstance().failed(team, PhantomDreamModel.Kind.EPIC);"), ("Relations", "PhantomDreams.getInstance().json(sb, hunter, player);"),
                           ("HunterManager", "PhantomDreams.getInstance().control(residents, now);"), ("HunterManager", "PhantomDreams.getInstance().onReset(all ? null : list);")):
            self.assertEqual(source(name).count(text), 1, (name, text))
        for cid in MODS:
            src = source("Compat", cid)
            for sign in ("List<String> skillEnchant(Player player, PhantomTemplate template)", "boolean keepBook(Player player, Item item)",
                         "String skillPlan(Player player, PhantomTemplate template, boolean en)", "boolean keepsGear(Player player, Item worn, ItemTemplate next)"):
                self.assertEqual(src.count(sign), 1, (cid, sign))

    def test_switches(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        rows = {s["id"]: s for s in table["switches"]}
        for sid, key, only in (("hunterdreams", "HunterDreams", None), ("gearupgrades", "HunterGearUpgrades", ["ct26_highfive"]), ("skillenchant", "HunterSkillEnchant", ["ct26_highfive"])):
            self.assertEqual((rows[sid]["key"], rows[sid].get("chronicles")), (key, only))
            self.assertEqual(re.findall(rf"^{key} = (.*)$", ini, re.M), ["False"])
            self.assertIn(f'config.getBoolean("{key}", false);', config)
            self.assertIn(sid, live_presets.WORLD)

    def test_brain(self):
        text = "Мечта — замок для нашего клана. Чтобы про нас знал весь сервер."
        self.assertIn(text, brain.big_dream(text))
        for junk in (None, 5, {}, "", "  "):
            self.assertEqual(brain.big_dream(junk), "")
        self.assertLess(len(brain.big_dream("а" * 5000)), 600)


MODEL = """
class Check {
    static final PhantomDreamModel.Nature CALM=new PhantomDreamModel.Nature(1,1,1);
    static PhantomDreamModel.Facts facts(Set<PhantomDreamModel.Kind> open,int level,long adena,int grade,int best,int enchant,int clan,boolean leader,int evenings,int score){
        return new PhantomDreamModel.Facts(open,false,level,adena,grade,best,enchant,false,false,leader,clan,false,false,evenings,score<0?77:0,score);
    }
    static PhantomDreamModel.Dream dream(PhantomDreamModel.Kind kind,long goal,long mark){return new PhantomDreamModel.Dream(kind,1,goal,mark,0,0,List.of());}
    public static void main(String[] a){
        final var K=PhantomDreamModel.Kind.class; final var all=EnumSet.allOf(K);
        // Устойчивость: тот же ник при тех же обстоятельствах выбирает то же самое; прошлую мечту подряд не берёт.
        final var f=facts(all,60,5_000_000,3,6,3,0,false,-1,-2);
        final Map<PhantomDreamModel.Kind,Integer> count=new EnumMap<>(K);
        for(int i=0;i<3000;i++){
            final var one=PhantomDreamModel.choose(null,f,CALM,i*7919L,5); assert one.kind()==PhantomDreamModel.choose(null,f,CALM,i*7919L,900).kind() && one.last().event()==PhantomDreamModel.Event.CHOSEN && one.since()==5;
            count.merge(one.kind(),1,Integer::sum);
            final var next=PhantomDreamModel.choose(one,f,CALM,i*7919L,6); assert next.kind()!=one.kind();
        }
        assert count.size()==8 && !count.containsKey(PhantomDreamModel.Kind.HERO) && !count.containsKey(PhantomDreamModel.Kind.CASTLE):count;
        // Характер решает: рисковый точит, осторожный копит, общительный зовёт в клан, вспыльчивый хочет реванша.
        final PhantomDreamModel.Nature bold=new PhantomDreamModel.Nature(1,1,1.6), shy=new PhantomDreamModel.Nature(1,1,0.4), warm=new PhantomDreamModel.Nature(1.8,1,1), cold=new PhantomDreamModel.Nature(0.4,1,1);
        assert PhantomDreamModel.weight(PhantomDreamModel.Kind.ENCHANT,f,bold)>4*PhantomDreamModel.weight(PhantomDreamModel.Kind.ENCHANT,f,shy);
        assert PhantomDreamModel.weight(PhantomDreamModel.Kind.RICH,f,shy)>3*PhantomDreamModel.weight(PhantomDreamModel.Kind.RICH,f,bold);
        assert PhantomDreamModel.weight(PhantomDreamModel.Kind.CLAN,f,warm)>4*PhantomDreamModel.weight(PhantomDreamModel.Kind.CLAN,f,cold);
        // Невозможное не выбирается: оружие уже лучшее, соперника нет, клан чужой, богатство уже есть.
        final var rich=facts(all,60,90_000_000,6,6,16,4,false,5,3); 
        for(var kind:List.of(PhantomDreamModel.Kind.WEAPON,PhantomDreamModel.Kind.CLAN,PhantomDreamModel.Kind.REVENGE)) assert PhantomDreamModel.weight(kind,rich,CALM)==0:kind;
        for(int i=0;i<500;i++) assert !Set.of(PhantomDreamModel.Kind.RICH,PhantomDreamModel.Kind.CONSTA,PhantomDreamModel.Kind.ENCHANT).contains(PhantomDreamModel.choose(null,rich,CALM,i*31L,1).kind());
        assert PhantomDreamModel.choose(null,facts(EnumSet.noneOf(K),60,0,3,6,0,0,false,-1,0),CALM,1,1)==null;
        // Мечтает о геройстве — другой большой цели нет.
        final var hero=new PhantomDreamModel.Facts(all,true,78,0,6,6,0,true,false,false,0,false,false,-1,0,0);
        for(int i=0;i<300;i++) assert PhantomDreamModel.choose(null,hero,CALM,i*77L,1).kind()==PhantomDreamModel.Kind.HERO;
        // Путь: шаг, срыв, та же мечта; терпение кончилось — бросил и назавтра ищет другую.
        var d=dream(PhantomDreamModel.Kind.ENCHANT,10,303);
        var t=PhantomDreamModel.review(d,facts(all,60,0,3,6,7,0,false,-1,0),CALM,1,3);
        assert t.event()==PhantomDreamModel.Event.STEP && t.dream().mark()==307 && t.dream().kind()==PhantomDreamModel.Kind.ENCHANT;
        assert PhantomDreamModel.review(t.dream(),facts(all,60,0,3,6,7,0,false,-1,0),CALM,1,4).event()==null;
        // Грейд старше заточки: новое оружие без плюсов — шаг вперёд, а сломанное — срыв.
        assert PhantomDreamModel.review(t.dream(),facts(all,60,0,4,6,0,0,false,-1,0),CALM,1,4).event()==PhantomDreamModel.Event.STEP;
        int broken=0; d=t.dream();
        for(int day=5;d.kind()!=null;day++){
            t=PhantomDreamModel.review(new PhantomDreamModel.Dream(d.kind(),d.since(),d.goal(),307,d.setbacks(),d.done(),d.notes()),facts(all,60,0,0,6,0,0,false,-1,0),CALM,1,day); d=t.dream(); broken++;
            assert t.event()==(d.kind()==null?PhantomDreamModel.Event.TIRED:PhantomDreamModel.Event.SETBACK);
        }
        assert broken==PhantomDreamModel.patience(CALM)+1 && d.done()==0 && d.last().event()==PhantomDreamModel.Event.TIRED;
        assert PhantomDreamModel.patience(new PhantomDreamModel.Nature(1,2,1))<PhantomDreamModel.patience(new PhantomDreamModel.Nature(1,0.5,1));
        // Богатый потратился — это не провал.
        t=PhantomDreamModel.review(dream(PhantomDreamModel.Kind.RICH,1000,3),facts(all,60,100,3,6,0,0,false,-1,0),CALM,1,3); assert t.event()==PhantomDreamModel.Event.SETBACK && t.dream().setbacks()==0;
        // Сбылось: отдых, счёт исполненных, другая мечта не раньше срока.
        t=PhantomDreamModel.review(dream(PhantomDreamModel.Kind.CONSTA,4,2),facts(all,60,0,3,6,0,0,false,3,0),CALM,1,10); assert t.event()==PhantomDreamModel.Event.DONE && t.dream().done()==1 && t.dream().kind()==null;
        final int until=t.dream().since(); assert until>=12 && until<=14:until;
        assert PhantomDreamModel.review(t.dream(),f,CALM,1,until-1).event()==null && PhantomDreamModel.review(t.dream(),f,CALM,1,until).event()==PhantomDreamModel.Event.CHOSEN;
        // Стало невозможно: ключ выключили или соперник ушёл.
        t=PhantomDreamModel.review(dream(PhantomDreamModel.Kind.REVENGE,77,-2),facts(EnumSet.of(PhantomDreamModel.Kind.RICH),60,0,3,6,0,0,false,-1,0),CALM,1,3); assert t.event()==PhantomDreamModel.Event.CLOSED && t.dream().kind()==null;
        // Соперника обошёл — мечта сбылась; ничья — ещё нет.
        assert PhantomDreamModel.review(dream(PhantomDreamModel.Kind.REVENGE,77,-2),facts(all,60,0,3,6,0,0,false,-1,0),CALM,1,3).event()==PhantomDreamModel.Event.STEP;
        assert PhantomDreamModel.review(dream(PhantomDreamModel.Kind.REVENGE,77,0),facts(all,60,0,3,6,0,0,false,-1,1),CALM,1,3).event()==PhantomDreamModel.Event.DONE;
        // Проигранный рейд считается только у того, кто о нём мечтал.
        d=dream(PhantomDreamModel.Kind.EPIC,1,0); assert PhantomDreamModel.failed(d,PhantomDreamModel.Kind.CASTLE,CALM,3).event()==null && PhantomDreamModel.failed(null,PhantomDreamModel.Kind.EPIC,CALM,3).event()==null;
        t=PhantomDreamModel.failed(d,PhantomDreamModel.Kind.EPIC,CALM,3); assert t.event()==PhantomDreamModel.Event.SETBACK && t.dream().setbacks()==1 && t.dream().kind()==PhantomDreamModel.Kind.EPIC;
        // История короткая и переживает запись; кривая запись — мечту выберет заново.
        d=dream(PhantomDreamModel.Kind.EPIC,1,0); for(int i=0;i<9;i++) d=PhantomDreamModel.failed(new PhantomDreamModel.Dream(PhantomDreamModel.Kind.EPIC,1,1,0,0,2,d.notes()),PhantomDreamModel.Kind.EPIC,CALM,i).dream();
        assert d.notes().size()==PhantomDreamModel.NOTES && d.last().day()==8 && PhantomDreamModel.decode(PhantomDreamModel.encode(d)).equals(d);
        final var big=new PhantomDreamModel.Dream(PhantomDreamModel.Kind.RICH,99999,300_000_000L,4,8,999,Collections.nCopies(5,new PhantomDreamModel.Note(99999,PhantomDreamModel.Kind.REVENGE,PhantomDreamModel.Event.SETBACK,Integer.MIN_VALUE)));
        assert PhantomDreamModel.encode(big).length()<255 && PhantomDreamModel.decode(PhantomDreamModel.encode(big)).equals(big):PhantomDreamModel.encode(big).length();
        for(String bad:new String[]{null,"","1","2;0;0;0;0;0;0;","1;99;0;0;0;0;0;","1;0;0;0;0;-1;0;","1;0;0;0;0;0;0;1.2","1;0;0;0;0;0;0;1.99.0.0","1;x;0;0;0;0;0;"}) assert PhantomDreamModel.decode(bad)==null:bad;
    }
}
"""

ENGINE = """
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.*;
class Check {
    static long clock=1000;
    static PhantomDreams make()throws Exception{final var c=PhantomDreams.class.getDeclaredConstructor();c.setAccessible(true);return c.newInstance();}
    static Object field(Object o,String n)throws Exception{final var f=PhantomDreams.class.getDeclaredField(n);f.setAccessible(true);return f.get(o);}
    static void look(Player... who){clock+=2_000_000;PhantomDreams.getInstance().control(List.of(who),clock);}
    static String ask(Player who){PhantomCompanionManager.last=null;assert PhantomDreams.onWhisper(new Player(99,"Me"),who,PhantomTemplate.ONE,"О чём мечтаешь?");return PhantomCompanionManager.last;}
    static void put(String name,PhantomDreamModel.Kind kind,long goal,long mark){GlobalVariablesManager.vars.put("L2HubDream_"+name,PhantomDreamModel.encode(new PhantomDreamModel.Dream(kind,1,goal,mark,0,0,List.of())));}
    public static void main(String[] a)throws Exception{
        Logger.getLogger("PhantomDreams").setLevel(Level.OFF);
        final Player pine=new Player(1,"Pine"),oak=new Player(2,"Oak"),elm=new Player(3,"Elm"),ash=new Player(4,"Ash"),fir=new Player(5,"Fir");
        for(Player p:List.of(pine,oak,elm,ash,fir)) World.map.put(p.id,p);
        pine.weapon.enchant=3; put("Pine",PhantomDreamModel.Kind.ENCHANT,10,403); put("Oak",PhantomDreamModel.Kind.CLAN,4,0); put("Elm",PhantomDreamModel.Kind.EPIC,1,0); put("Ash",PhantomDreamModel.Kind.WEAPON,6,4); GlobalVariablesManager.vars.put("L2HubDream_Bad","мусор");
        // Ключ выключен: ни денег, ни дел, ни ответов.
        look(pine); assert !PhantomDreams.wants(pine,PhantomDreamModel.Kind.ENCHANT) && PhantomDreams.saving(ash)==0 && PhantomDreams.enchantGoal(pine,3)==3 && !PhantomDreams.onWhisper(oak,pine,PhantomTemplate.ONE,"мечта") && PhantomGlobals.saves==0;
        PhantomHuntersConfig.HUNTER_DREAMS=true;
        // Точит дальше остальных, осторожного предела не держит; у других всё по-старому.
        assert PhantomDreams.wants(pine,PhantomDreamModel.Kind.ENCHANT) && PhantomDreams.enchantGoal(pine,3)==10 && PhantomDreams.enchantGoal(pine,16)==16 && PhantomDreams.enchantGoal(oak,3)==3;
        assert ask(pine).equals("Мечта — оружие, заточенное на +10. Люблю рискнуть. Сейчас +3, коплю на свитки."):PhantomCompanionManager.last;
        // Заточил дальше — шаг; сломал — срыв, но мечта та же, и он об этом помнит.
        pine.weapon.enchant=6; look(pine); assert PhantomGlobals.saves==1 && GlobalVariablesManager.vars.get("L2HubDream_Pine").toString().startsWith("1;2;1;10;406;0;0;");
        look(pine); assert PhantomGlobals.saves==1;
        pine.weapon=null; look(pine); assert ask(pine).endsWith("Прошлое сломал, сперва нужно новое. Уже срывалось, раз: 1, но я не бросаю."):PhantomCompanionManager.last;
        // Перезапуск: всё то же самое из базы, кривая запись не мешает.
        final var again=(Map<?,?>)field(make(),"_dreams"); assert again.size()==4 && again.equals(field(PhantomDreams.getInstance(),"_dreams"));
        // Сбылось: летопись, крик, отдых и другая мечта — не та же самая.
        pine.weapon=new Item(4,10); look(pine); assert PhantomNews.last.equals("dream Pine: мечта сбылась — оружие, заточенное на +10") && PhantomChat.last.contains("столько мечтал"):PhantomNews.last;
        assert ask(pine).equals("Пока ни о чём большом. До этого хотел большую заточку — сбылось."):PhantomCompanionManager.last;
        assert PhantomDreams.enchantGoal(pine,3)==3 && PhantomDreams.saving(pine)==0;
        // Биография (§4.243) узнаёт о срыве и о сбывшемся, но не о каждом шаге; для старой пешки то же берётся из записей мечты.
        assert PhantomBiography.log.equals(List.of("Pine DREAM_FAIL оружие, заточенное на +10","Pine DREAM оружие, заточенное на +10")):PhantomBiography.log;
        final var past=PhantomDreams.getInstance().past(pine); assert past.size()==2 && past.get(0).kind()==PhantomBiographyModel.Kind.DREAM_FAIL && past.get(1).kind()==PhantomBiographyModel.Kind.DREAM && past.get(1).text().equals("большая заточка"):past;
        assert java.time.Instant.ofEpochMilli(past.get(1).at()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()==3 && PhantomDreams.getInstance().past(new Player(50,"Nobody")).isEmpty();
        // Часы мира ушли от календаря — настоящего дня не знаем и не выдумываем.
        PhantomDayCycle.real=40; assert PhantomDreams.getInstance().past(pine).stream().allMatch(row->row.at()==0) && PhantomDreams.getInstance().past(pine).size()==2; PhantomDayCycle.real=3;
        PhantomWorldTime.day+=9; look(pine); final String next=ask(pine); assert next.startsWith("Мечта — ") && next.endsWith("До этого хотел большую заточку — сбылось.") && !next.contains("заточенное"):next;
        // Свой клан: до основания копит на первые уровни, у главы копит уже клан; позвали в чужой — не сложилось.
        look(oak); assert PhantomDreams.saving(oak)==300 && ask(oak).contains("Надоело самому по себе"):PhantomCompanionManager.last;
        oak.clan=new Clan(1); oak.leader=true; look(oak); assert PhantomDreams.saving(oak)==0 && PhantomDreams.wants(oak,PhantomDreamModel.Kind.CLAN) && ask(oak).contains("Клан пока 1-го уровня."):PhantomCompanionManager.last;
        oak.leader=false; look(oak); assert ask(oak).equals("Пока ни о чём большом. До этого хотел свой клан, но не сложилось."):PhantomCompanionManager.last;
        // Оружие: откладывает на то, что собирается купить, и называет, сколько не хватает.
        PhantomHunterOutfit.want=new PhantomHunterOutfit.Want(70,9_000_000,2_000_000); look(ash); assert PhantomDreams.saving(ash)==9_000_000 && ask(ash).contains("Коплю на Item 70, не хватает 2кк."):PhantomCompanionManager.last;
        PhantomHunterOutfit.want=null; look(ash); assert PhantomDreams.saving(ash)==0 && ask(ash).contains("Сначала расту до 80-го, там грейд G6."):PhantomCompanionManager.last;
        // Проигранный эпик — срыв только у мечтателя; другой рейд не считается.
        final int saves=PhantomGlobals.saves; PhantomDreams.getInstance().failed(List.of(2,3,4,77),PhantomDreamModel.Kind.EPIC); assert PhantomGlobals.saves==saves+1 && ask(elm).contains("Уже срывалось, раз: 1"):PhantomCompanionManager.last;
        // Мозгам — готовый рассказ; тому, кто мечтает о геройстве, — нет: о нём пишет PhantomHeroDream.
        final var sb=new StringBuilder(); PhantomDreams.getInstance().json(sb,elm,ash); assert sb.toString().startsWith("\\"dream\\":\\"Мечта — эпическая бижутерия."):sb;
        PhantomHeroDream.on=true; look(fir); assert PhantomDreams.wants(fir,PhantomDreamModel.Kind.HERO) && ask(fir).equals("Хочу стать героем."):PhantomCompanionManager.last;
        final int size=sb.length(); PhantomDreams.getInstance().json(sb,fir,ash); assert sb.length()==size; PhantomHeroDream.on=false; look(fir); assert !PhantomDreams.wants(fir,PhantomDreamModel.Kind.HERO);
        // Английский мир: вопрос и ответ по-английски.
        PhantomSpeech.en=true; assert PhantomDreams.answer(elm,PhantomTemplate.ONE,ash).equals("I dream of this: epic jewelry. Very few people here have it. I go wherever they gather against an epic boss. It fell through already, times: 1, but I'm not giving up."):PhantomDreams.answer(elm,PhantomTemplate.ONE,ash); PhantomSpeech.en=false;
        // Сброс охотника уносит и мечту.
        PhantomDreams.getInstance().onReset(List.of("Elm")); assert !PhantomDreams.wants(elm,PhantomDreamModel.Kind.EPIC) && !GlobalVariablesManager.vars.containsKey("L2HubDream_Elm") && GlobalVariablesManager.vars.containsKey("L2HubDream_Pine");
        PhantomDreams.getInstance().onReset(null); assert ((Map<?,?>)field(PhantomDreams.getInstance(),"_dreams")).isEmpty();
        // Тысяча охотников: за один ход — немного, за проход — все и по одному разу.
        final List<Player> crowd=new ArrayList<>(); for(int i=0;i<200;i++) crowd.add(new Player(1000+i,"C"+i));
        clock+=5_000_000; int ticks=0; final var dreams=(Map<?,?>)field(PhantomDreams.getInstance(),"_dreams"); while(dreams.size()<200){final int was=dreams.size();clock+=5000;PhantomDreams.getInstance().control(crowd,clock);ticks++;assert dreams.size()-was<=8&&ticks<=25;} assert ticks==25:ticks;
    }
}
class Player {
    final int id;final String name;Clan clan;boolean leader;long adena=5000;Item weapon=new Item(4,0);final List<Item> bag=new ArrayList<>();
    Player(int i,String n){id=i;name=n;} int getObjectId(){return id;}String getName(){return name;}int getLevel(){return 60;}long getAdena(){return adena;}Clan getClan(){return clan;}boolean isClanLeader(){return leader;}
    boolean cursed;int bow;Object party;boolean isCursedWeaponEquipped(){return cursed;}Player getVariables(){return this;}int getInt(String k,int d){return bow;}boolean isInParty(){return party!=null;}Object getParty(){return party;}
    boolean isNoble(){return false;}boolean isHero(){return false;}Player getInventory(){return this;}Item getPaperdollItem(int s){return weapon;}List<Item> getItems(){return bag;}
}
record Clan(int getLevel){int getCastleId(){return 0;}}
class Item { boolean rod;int grade,enchant;Item(int g,int e){grade=g;enchant=e;}int getId(){return grade*10;}String getName(){return "item"+getId();}int getEnchantLevel(){return enchant;} }
class ItemTemplate { final int id;ItemTemplate(int i){id=i;}ItemTemplate getCrystalType(){return this;}int getLevel(){return id/10;}String name(){return "G"+(id/10);}boolean isWeapon(){return true;}String getName(){return "Item "+id;} }
class ItemData { static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return new ItemTemplate(id);} }
class Inventory { static final int PAPERDOLL_RHAND=0; }
class PhantomTemplate { static class Gear{int rhand,minLevel;Gear(int r,int m){rhand=r;minLevel=m;}} static final PhantomTemplate ONE=new PhantomTemplate(); float getSocial(){return 1;}float getTemper(){return 1;}float getRisk(){return 1;} List<Gear> getAllGear(){return List.of(new Gear(40,52),new Gear(60,80));} }
class PhantomData { static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return PhantomTemplate.ONE;} }
class World { static final Map<Integer,Player> map=new HashMap<>();static Player getPlayer(int id){return map.get(id);} }
class PhantomHuntersConfig { static boolean HUNTER_DREAMS,HUNTER_CLANS=true,HUNTER_ENCHANT=true,HUNTER_OLYMPIAD=true,HUNTER_SIEGES=true,HUNTER_RAIDS=true,HUNTER_EPIC_RAIDS=true;static int HUNTER_OLYMPIAD_LEVEL=76; }
class GlobalVariablesManager { static final Map<String,Object> vars=new HashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}Map<String,Object> getSet(){return vars;}void set(String k,Object v){vars.put(k,v);}void remove(String k){vars.remove(k);} }
class PhantomGlobals { static int saves;static void save(String... v){saves++;} }
class ThreadPool { static void execute(Runnable r){r.run();} }
class Rnd { static int get(int n){return 0;} }
class PhantomDayCycle { static long real=3;static long day(long ms){return ms==0?PhantomWorldTime.day:real;} }
class PhantomWorldTime { static int day=3;static long now(){return 0;} }
class SiegeManager { static SiegeManager getInstance(){return new SiegeManager();}int getSiegeClanMinLevel(){return 5;} }
class PhantomHunterOutfit { record Want(int itemId,long price,long missing){}static Want want;static Want want(Player p,PhantomTemplate t){return want;}static int wornGrade(Item i){return i.grade;}static boolean gearBehind(Player p){return true;} }
class PhantomHunterClans { static PhantomHunterClans getInstance(){return new PhantomHunterClans();}boolean isLoner(Player p){return false;}static boolean isHunterClan(Clan c){return true;}static boolean clanmates(Player a,Player b){return a.clan!=null&&a.clan==b.clan;} }
class PhantomCompat { static long clanLevelAdena(int n){return n*100;} }
class PhantomHeroDream { static boolean on;static boolean enabled(){return on;}static boolean dreams(Player p){return on;}static boolean asks(String t){return t.startsWith("О чём")||t.equals("мечта");}static String answer(Player h,Player p){return "Хочу стать героем.";}static boolean confides(Player h,Player p){return PhantomDreams.confides(h,p);} }
class PhantomConstaModel { static class Seat{int evenings;}static class Consta{int with;Seat seat(String n){return null;}Seat seat(String n,int id){return id==with?new Seat():null;}} }
class PhantomConsta { static boolean enabled(){return true;}static PhantomConsta getInstance(){return new PhantomConsta();}static PhantomConstaModel.Consta one;PhantomConstaModel.Consta of(String n){return one;} }
class PhantomRivalModel { static class Rivalry{int other(int i){return 0;}int wins(int i){return 0;}String otherName(int i){return "Rain";}} }
class PhantomRivals { static PhantomRivals getInstance(){return new PhantomRivals();}PhantomRivalModel.Rivalry of(Player p){return null;} }
class PhantomManager { static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return false;} }
class PhantomRelations { static boolean enemy,friend=true;static double good;static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return enemy;}boolean isFriend(Player a,Player b){return friend;}double gratitude(Player a,Player b){return good;}static boolean isHunter(Player p){return true;} }
class PhantomFishing { static boolean busy;static boolean busy(Player p){return busy;}static boolean isRod(Item i){return i!=null&&i.rod;} }
class PhantomRed { static final String BOW="L2HubRedBow"; }
class PhantomBiographyModel { enum Kind{DREAM,DREAM_LOST,DREAM_FAIL} record Row(Kind kind,long at,int day,int who,String name,boolean live,long arg,String text){} }
class PhantomBiography { static final List<String> log=new ArrayList<>();static boolean enabled(){return true;}static PhantomBiography getInstance(){return new PhantomBiography();}void dream(Player h,PhantomBiographyModel.Kind k,String t,boolean hero){log.add(h.name+" "+k+" "+t+(hero?" hero":""));} }
class PhantomNews { static String last;static void post(String k,String t,String w,Player p){last=k+" "+t;} }
class PhantomSpeech { static boolean en;static boolean en(){return en;} }
class PhantomWallet { static boolean mayAnswer(Player p,Player h){return true;}static String plan(Player p,PhantomTemplate t,boolean en){return "plan";} }
class PhantomCompanionManager { static String last;static void whisper(Player f,Player t,String s){last=s;} }
class PhantomChat { static String last;static PhantomChat getInstance(){return new PhantomChat();}String hunterShout(Player h,String s){last=s;return s;} }
class FakePlayerBrain { static StringBuilder field(StringBuilder sb,String k,String v){return sb.append('"').append(k).append("\\":\\"").append(v).append('"');} }
"""

SKILLS = """
import java.util.stream.*;
class Check {
    static PhantomTemplate t=new PhantomTemplate();
    public static void main(String[] a){
        final Player p=new Player(); p.skills.put(1,10); p.skills.put(2,10); p.skills.put(3,37);
        // Рано, ключ выключен, нет профы.
        assert PhantomSkillEnchant.next(p,0)==null && !PhantomSkillEnchant.keeps(p,new Item(6622));
        PhantomHuntersConfig.HUNTER_SKILL_ENCHANT=true; p.level=75; assert PhantomSkillEnchant.next(p,0)==null; p.level=78; p.tier=2; assert PhantomSkillEnchant.next(p,0)==null; p.tier=3;
        assert PhantomSkillEnchant.keeps(p,new Item(6622)) && !PhantomSkillEnchant.keeps(p,new Item(57));
        // Точит то, чем бьёт: баф не трогает, невыученное до конца и без маршрута — тоже.
        var step=PhantomSkillEnchant.next(p,0); assert step.skill().id()==1 && step.level()==101 && step.chance()==92 && step.book() && step.sp()==500 && step.adena()==1000:step;
        // Книга с рынка, SP и адена списаны один раз.
        assert PhantomSkillEnchant.chore(p,t).equals(List.of("заточил умение Skill 1 +1","заточил умение Skill 1 +2","заточил умение Skill 1 +3")):p.log;
        assert p.skills.get(1)==103 && p.sp==100000-1500 && p.adena==1_000_000-3000-5000:p.adena;
        // Осторожному +3 хватает — берётся за следующее; своя книга дешевле рынка.
        p.book=1; step=PhantomSkillEnchant.next(p,0); assert step.skill().id()==2; long was=p.adena; Rnd.value=99;
        assert PhantomSkillEnchant.chore(p,t).equals(List.of("сорвал заточку умения Skill 2 +1")) && p.skills.get(2)==10 && p.book==0 && p.adena==was-1000;
        // Начатое — первым; неудача сбрасывает до обычного и на этом заход кончается.
        PhantomEnchant.temper=95; p.skills.put(1,104); assert PhantomSkillEnchant.next(p,95).level()==105; assert PhantomSkillEnchant.chore(p,t).size()==1 && p.skills.get(1)==10;
        // Осторожный не жмёт при малом шансе, рисковый жмёт до +10.
        p.skills.put(1,107); p.skills.remove(2); assert PhantomSkillEnchant.next(p,95).chance()==56 && PhantomSkillEnchant.next(p,70)==null; p.skills.put(1,110); assert PhantomSkillEnchant.next(p,95)==null;
        // Нет SP, нет денег, нет книги и цены, занят — ничего не тратится.
        p.skills.put(1,10); Rnd.value=0; p.book=0; was=p.adena; p.sp=100; assert PhantomSkillEnchant.chore(p,t).isEmpty() && PhantomSkillEnchant.plan(p,t,false).contains("не хватает SP: 400"); p.sp=100000;
        PhantomHunterOutfit.spare=4000; assert PhantomSkillEnchant.chore(p,t).isEmpty() && PhantomSkillEnchant.plan(p,t,false).endsWith("когда свободных будет 24000."):PhantomSkillEnchant.plan(p,t,false); PhantomHunterOutfit.spare=400000;
        PhantomEnchant.price=0; assert PhantomSkillEnchant.chore(p,t).isEmpty(); PhantomEnchant.price=5000; p.busy=true; assert PhantomSkillEnchant.chore(p,t).isEmpty(); p.busy=false; assert p.adena==was && p.skills.get(1)==10;
        // Уровня нет в данных — денег не берём.
        SkillData.missing=101; assert PhantomSkillEnchant.next(p,95)==null && PhantomSkillEnchant.plan(p,t,true).isEmpty();
    }
}
record Skill(int id,int level){
    int getId(){return id;}int getLevel(){return level;}String getName(){return "Skill "+id;}boolean isDamage(){return id!=3;}
}
class PhantomClassCards { static List<Integer> full(Player p) { return p.getAutoSkills(); } }
class Player {
    final Map<Integer,Integer> skills=new TreeMap<>();int level=78,tier=3,book;long sp=100000,adena=1_000_000;boolean busy;List<String> log=new ArrayList<>();
    Player getPlayerClass(){return this;}int level(){return tier;}int getLevel(){return level;}Player getAutoUseSettings(){return this;}List<Integer> getAutoSkills(){return List.of(1,2,3);}
    Collection<Skill> getAllSkills(){return skills.entrySet().stream().map(e->new Skill(e.getKey(),e.getValue())).toList();}int getSkillLevel(int id){return skills.getOrDefault(id,0);}
    Player getInventory(){return this;}Item getItemByItemId(int id){return book>0?new Item(id):null;}boolean isAllowedToEnchantSkills(){return !busy;}long getSp(){return sp;}
    boolean destroyItemByItemId(ItemProcessType t,int id,int n,Player w,boolean m){book-=n;return true;}Player getStat(){return this;}boolean removeExpAndSp(long e,long s,boolean m){sp-=s;return true;}
    void addSkill(Skill s,boolean store){skills.put(s.id(),s.level());}void sendSkillList(){}
}
record Item(int getId){}
enum ItemProcessType {FEE}
class PlayerConfig {static boolean ES_SP_BOOK_NEEDED=true;}
class PhantomHuntersConfig {static boolean HUNTER_SKILL_ENCHANT;}
class PhantomTemplate {String getName(){return "Pine";}}
class PhantomEnchant {static int temper;static long price=5000;static int temper(String n){return temper;}static long marketPrice(int id){return price;}}
class PhantomHunterOutfit {static long spare=400000;static long spareAdena(Player p){return spare;}}
class PhantomCompat {static boolean reduceAdena(Player p,ItemProcessType t,long n,Player w,boolean m){if(p.adena<n)return false;p.adena-=n;return true;}}
class Rnd {static int value;static int get(int n){return value;}}
class SkillData {static int missing;static SkillData getInstance(){return new SkillData();}Skill getSkill(int id,int level){return level==missing?null:new Skill(id,level);}}
class EnchantSkillGroupsData {
    static final int NORMAL_ENCHANT_BOOK=6622,NORMAL_ENCHANT_COST_MULTIPLIER=1;
    record Learn(int id){
        Set<Integer> getAllRoutes(){return new TreeSet<>(Set.of(1,2));}int getMinSkillLevel(int next){return next%100==1?10:next-1;}boolean isMaxEnchant(int level){return level%100==30;}int getBaseLevel(){return 10;}
        Cost getEnchantSkillHolder(int next){return new Cost(next%100);}
    }
    record Cost(int plus){int getRate(Player p){return 92-Math.max(0,plus-5)*12;}int getSpCost(){return 500;}int getAdenaCost(){return 1000;}}
    static EnchantSkillGroupsData getInstance(){return new EnchantSkillGroupsData();}Learn getSkillEnchantmentBySkillId(int id){return id==3?null:new Learn(id);}
}
"""


if __name__ == "__main__":
    unittest.main()
