# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Ссоры, примирение и знакомые соперники (PhantomQuarrels, PhantomRivals). Настоящий код модуля, мир, база и чат — заглушки."""
import json
from pathlib import Path
import re
import unittest

from l2hub import brain, live_presets, worldtalk

try:
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def flat(name, nested):
    """Класс модуля для одного файла без пакетов: вложенные имена моделей — полностью."""
    src = "\n".join(line for line in source(name).splitlines() if not line.startswith(("package ", "import ")))
    for owner, names in nested.items():
        src = re.sub(rf"(?<![\w.\"])({names})\b(?!:)", rf"{owner}.\1", src)
    return (src.replace(f"public final class Phantom{name}", f"class Phantom{name}").replace(f"final class Phantom{name}", f"class Phantom{name}")
            .replace(f"\tprivate Phantom{name}()", f"\tPhantom{name}()"))


QUARREL = {"PhantomQuarrelModel": "Deed|Grievance|Intent|Refusal|State|Terms|Way", "PhantomRelations": "Kind"}
RIVAL = {"PhantomRivalModel": "Contest|Mood|Rivalry|Stage", "PhantomRelations": "Kind"}


class QuarrelsTest(unittest.TestCase):
    def test_wiring(self):
        """Правила живут в своих классах, но без этих связок их никто не спросит."""
        hooks = {
            "Relations": ["PhantomQuarrels.getInstance().start()", "PhantomRivals.getInstance().start()", "PhantomQuarrels.getInstance().onRecord(hunter, player, kind)",
                          "PhantomRivals.getInstance().onRecord(hunter, player, kind)", "PhantomQuarrels.getInstance().json(sb, hunter, player)", "PhantomRivals.getInstance().json(sb, hunter, player)"],
            "Moments": ["PhantomQuarrels.getInstance().about(complainer, looter, Kind.LOOT_FIGHT, what, worth)", "PhantomQuarrels.turns(player.getParty())"],
            "HunterParty": ["PhantomQuarrels.getInstance().bars(hunter, other)", "PhantomQuarrels.getInstance().bars(asker, other)", "turn ? PartyDistributionType.BY_TURN : PartyDistributionType.RANDOM"],
            "HunterManager": ["PhantomQuarrels.getInstance().bars(player, shouter)", "(raid && PhantomQuarrels.getInstance().byTurn(player, shouter))",
                              "PhantomRivals.getInstance().contest(player, enemy, PhantomRivalModel.Contest.PVP)"],
            "CompanionManager": ["PhantomQuarrels.getInstance().inviteTerms(requestor, phantom, type)"],
            "Trade": ["PhantomQuarrels.getInstance().compensation(phantom, player)", "PhantomQuarrels.getInstance().paid(hunter, player, value)"],
            "Chat": ["PhantomQuarrels.getInstance().talk(speaker, phantom, template, text)"],
            "Duel": ["PhantomRivalModel.Contest.DUEL"], "Raid": ["PhantomRivalModel.Contest.RAID"], "Events": ["PhantomRivalModel.Contest.PVP"],
        }
        for name, calls in hooks.items():
            src = source(name)
            for call in calls:
                self.assertEqual(src.count(call), 1, (name, call))

    def test_refuses_before_giving_up_anything(self):
        """Условие по спору о добыче звучит до того, как охотник бросит свои дела или позовёт сам."""
        defer = method("ClanInvite", "boolean defer(")
        self.assertLess(defer.index("inviteTerms(owner, bot, type)"), defer.index("_pending.put("))
        process = method("ClanInvite", "boolean process(")
        for step in ("olympiadUnregister(bot)", "cancelForClanInvite(bot)", "yieldToClanInvite(bot, now)"):
            self.assertLess(process.index("inviteTerms(owner, bot, invite.type())"), process.index(step))
        ask = method("HunterManager", "private String partyRefusal(")
        self.assertIn("if (PhantomQuarrels.getInstance().bars(player, other) || (real && !other.isInParty() && PhantomQuarrels.getInstance().byTurn(player, other)))", ask)
        self.assertLess(ask.index("bars(player, other)"), ask.rindex("return null;"))

    def test_living_rival_death_counts(self):
        """Живого соперника охотник победил — очко охотнику, один раз, до выхода из боя; охотника считает его собственная смерть."""
        src = source("HunterManager")
        at = src.index("contest(player, enemy, PhantomRivalModel.Contest.PVP)")
        guard = src[src.rindex("if (", 0, at):at]
        for part in ("enemy.isDead()", "!gone", "!hunterEnemy"):
            self.assertIn(part, guard)
        self.assertLess(at, src.index("PhantomPk.getInstance().onRevengeKill(player, enemy)", at))
        self.assertLess(src.index("onRevengeKill(player, enemy)", at), src.index("endFight(hunter, player)", at))

    def test_leaves_before_the_peace(self):
        """Уходит раньше, чем полчаса вместе закроют спор; отметка опаздывает до пяти минут."""
        early = int(re.search(r"long EARLY = (\d+);", source("Quarrels"))[1])
        together = int(re.search(r"long TOGETHER_STEP = (\d+);", source("HunterManager"))[1])
        self.assertLess(early + 2 * 300000, together)

    def test_settings(self):
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        for sid, key in (("quarrels", "HunterQuarrels"), ("rivals", "HunterRivals")):
            switch, = [s for s in modes["switches"] if s["id"] == sid]
            self.assertEqual(switch["key"], key)
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(sid, live_presets.WORLD)
            self.assertTrue(any(sid in r["fields"] and r["needs"] == ["PhantomHunters.ini:HunterRelations"] for r in modes["requires"]))

    def test_lines_have_english(self):
        speech = source("Speech")
        lines = set()
        for name in ("Quarrels", "Rivals"):
            src = source(name)
            for row in src.splitlines():
                if "_LINES = {" in row or "PEACE_" in row and "= {" in row:
                    lines.update(row.split('"')[1::2])
            lines.update(re.findall(r'PhantomSpeech\.(?:line|format)\("([^"]+)"', src))
            lines.update(re.findall(r'\? "([^"]+)" : "[^"]+"\)', src))
        lines.update(re.findall(r'whisper\(hunter, player, "([^"]+)"', source("Trade")))
        model = source("QuarrelModel")
        for name in ("victimLine", "offenderLine"):
            lines.update(re.findall(r'-> "([^"]+)"', model[model.index(f"static String {name}"):].split("\n\t}", 1)[0]))
        lines = {x for x in lines if re.search("[а-я]", x)}
        self.assertGreater(len(lines), 55)
        for line in sorted(lines):
            found = re.search(r'EN\.put\("' + re.escape(line) + r'", "(.*)"\);', speech)
            self.assertTrue(found, line)
            # Лишней подстановки String.format не простит.
            self.assertLessEqual(set(re.findall(r"%\d\$s", found[1])), set(re.findall(r"%\d\$s", line)), line)
            self.assertEqual(len(re.findall(r"%s", found[1])), len(re.findall(r"%s", line)), line)

    def test_brain_words(self):
        record = {"deed": "loot_fight", "thing": "Homunkulus's Sword", "place": "Cruma Tower", "state": "refused", "why": "proud", "way": "words", "ago": 7200, "times": 2, "price": 80000}
        text = brain.quarrel_fact(record, "Rain", True)
        for part in ("Rain забрала вещь", "Homunkulus's Sword", "Cruma Tower", "2 ч назад", "2 раза", "не поверил словам", "решает игра"):
            self.assertIn(part, text)
        self.assertIn("У тебя своя правда", brain.quarrel_fact(record, "Rain", False, True))
        self.assertIn("помирились: попросил общий друг", brain.quarrel_fact({**record, "state": "forgiven", "way": "friend"}, "Rain"))
        for junk in (None, 5, "x", {}, {**record, "ago": "1"}, {**record, "deed": "other"}):
            self.assertEqual(brain.quarrel_fact(junk, "Rain"), "")
        rival = {"name": "Dorn", "stage": "rival", "score": "2:1", "duel": "2:0", "pvp": "0:0", "raid": "0:1", "level": "0:0"}
        self.assertIn("счёт 2:1 (первый — твой): дуэли 2:0, боссы 0:1", brain.rival_fact(rival))
        self.assertIn("уважаете", brain.rival_fact({**rival, "stage": "respect"}))
        for junk in (None, [], {}, {**rival, "stage": "faded"}, {**rival, "name": ""}):
            self.assertEqual(brain.rival_fact(junk), "")
        for kind in ("peace", "rival"):
            self.assertIn(kind, worldtalk.NEWS_KINDS)
        # Каждый код поступка из ядра мозгам известен.
        for code in re.findall(r'^\t\t[A-Z]+\("(\w+)", \d\)', source("QuarrelModel"), re.M):
            self.assertIn(code, brain.FAULT_RU)
            self.assertIn(code, brain.REASON_RU)

    def test_quarrels(self):
        run_java(self, QUARREL_CHECK + STUBS + flat("Cooldowns", {}) + flat("QuarrelModel", {}) + flat("Quarrels", QUARREL)
                 + "class PhantomOrders {\n" + method("Orders", "static String normalize(") + "\n}\n")

    def test_trade(self):
        trade = source("Trade")
        consts = "\n".join(re.findall(r"^\tprivate static final (?:int|long|double) .*;$", trade, re.M))
        body = "\n".join(method("Trade", x) for x in ("private static class Deal", "private void step(", "private void price(", "private void confirm(", "private static long countOf(", "private static long worth(", "private static long adena(", "private static String names("))
        run_java(self, TRADE_CHECK.replace("//BODY", consts + "\n" + body))

    def test_rivals(self):
        run_java(self, RIVAL_CHECK + STUBS + flat("RivalModel", {}) + flat("Rivals", RIVAL))


QUARREL_CHECK = r"""
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Check {
    static final int H=3600;
    static PhantomQuarrelModel.Grievance g(PhantomQuarrelModel.Deed deed,long at,int times){
        return new PhantomQuarrelModel.Grievance(7,"Rain",deed,"","Cruma",at,times,PhantomQuarrelModel.State.OPEN,null,null,0,0,0,1000);
    }
    static PhantomQuarrelModel.Refusal words(PhantomQuarrelModel.Grievance g,long now,int roll){return PhantomQuarrelModel.decide(g,PhantomQuarrelModel.Way.WORDS,1,false,0,now,roll);}
    static PhantomQuarrelModel.Refusal friend(PhantomQuarrelModel.Grievance g,long now,boolean close,int roll){return PhantomQuarrelModel.decide(g,PhantomQuarrelModel.Way.FRIEND,1,close,0,now,roll);}
    static void model(){
        final var LOOT=PhantomQuarrelModel.Deed.LOOT;final var KILLED=PhantomQuarrelModel.Deed.KILLED;final var MOB=PhantomQuarrelModel.Deed.CONTESTED;
        final long t=1_000_000;
        // Один случай — одна обида; повтор через час — второй раз и дороже; старая тяжёлая не меняется на мелочь.
        final var one=PhantomQuarrelModel.add(null,7,"Rain",MOB,"Cruma",t,1000);
        assert PhantomQuarrelModel.add(one,7,"Rain",MOB,"Cruma",t+60,1000)==one;
        final var two=PhantomQuarrelModel.add(one,7,"Rain",MOB,"Giran",t+H,1000);
        assert two.times()==2&&two.price()==1500&&two.place().equals("Giran"):two;
        assert PhantomQuarrelModel.add(one,7,"Rain",KILLED,"Cruma",t+60,9000).deed()==KILLED;
        final var kill=PhantomQuarrelModel.add(null,7,"Rain",KILLED,"Cruma",t,9000);
        final var later=PhantomQuarrelModel.add(kill,7,"Rain",MOB,"Giran",t+H,1000);
        assert later.deed()==KILLED&&later.times()==2&&later.place().equals("Cruma")&&later.price()==9000;
        final var week=PhantomQuarrelModel.add(kill.withPaid(4000),7,"Rain",MOB,"Giran",t+8*86400,1000);
        assert week.times()==1&&week.deed()==KILLED&&week.rest()==5000:"неделя прощает счёт, а не убийство и не внесённое: "+week;
        final var again=PhantomQuarrelModel.add(two.withPaid(1200),7,"Rain",MOB,"Giran",t+9*86400,1000);
        assert again.times()==1&&again.paid()==1200&&again.rest()==300:again;
        assert PhantomQuarrelModel.add(kill,7,"Rain",MOB,"Giran",t+15*86400,1000).deed()==MOB;
        // Спор о добыче и пати: 6 часов нет, до 24 — по кругу, потом как раньше.
        final var loot=g(LOOT,t,1);
        assert PhantomQuarrelModel.terms(loot,t+5*H,24)==PhantomQuarrelModel.Terms.NO;
        assert PhantomQuarrelModel.terms(loot,t+7*H,24)==PhantomQuarrelModel.Terms.TURN;
        assert PhantomQuarrelModel.terms(loot,t+24*H,24)==PhantomQuarrelModel.Terms.NONE;
        assert PhantomQuarrelModel.terms(g(LOOT,t,3),t+20*H,24)==PhantomQuarrelModel.Terms.NO;
        assert PhantomQuarrelModel.terms(g(MOB,t,1),t,24)==PhantomQuarrelModel.Terms.NONE&&PhantomQuarrelModel.terms(loot.forgiven(PhantomQuarrelModel.Way.PAY,false),t,24)==PhantomQuarrelModel.Terms.NONE;
        // Слова: сгоряча, за убийство, в третий раз — нет.
        assert words(loot,t+60,0)==PhantomQuarrelModel.Refusal.FRESH&&words(g(KILLED,t,1),t+H,0)==PhantomQuarrelModel.Refusal.HEAVY&&words(g(LOOT,t,3),t+H,0)==PhantomQuarrelModel.Refusal.AGAIN;
        assert words(loot,t+H,0)==null&&words(loot,t+H,99)==PhantomQuarrelModel.Refusal.PROUD;
        // Не поверил — тут же переспрашивать бесполезно, причина помнится; друга выслушает и сразу.
        final var no=loot.refused(PhantomQuarrelModel.Refusal.PROUD,PhantomQuarrelModel.Way.WORDS,t+H);
        assert no.state()==PhantomQuarrelModel.State.REFUSED&&no.tries()==1&&words(no,t+H+60,0)==PhantomQuarrelModel.Refusal.PROUD&&words(no,t+2*H,0)==null;
        assert no.refused(PhantomQuarrelModel.Refusal.PROUD,PhantomQuarrelModel.Way.WORDS,t+H+60).retryAt()==no.retryAt():"назойливость срок не продлевает";
        assert friend(no,t+H+60,true,0)==null&&friend(no,t+H+60,false,0)==PhantomQuarrelModel.Refusal.STRANGER;
        assert no.refused(PhantomQuarrelModel.Refusal.STRANGER,PhantomQuarrelModel.Way.FRIEND,t+H).why()==PhantomQuarrelModel.Refusal.PROUD;
        // Отказал другу — ни словами, ни мелочью паузу не снять.
        final var begged=g(KILLED,t,1).refused(PhantomQuarrelModel.Refusal.PROUD,PhantomQuarrelModel.Way.FRIEND,t+H);
        for(var way:List.of(PhantomQuarrelModel.Way.WORDS,PhantomQuarrelModel.Way.PAY)){
            final var after=begged.refused(way==PhantomQuarrelModel.Way.PAY?PhantomQuarrelModel.Refusal.LITTLE:PhantomQuarrelModel.Refusal.HEAVY,way,t+H+60);
            assert after.why()!=PhantomQuarrelModel.Refusal.PROUD&&friend(after,t+H+120,true,0)==PhantomQuarrelModel.Refusal.PROUD&&friend(after,begged.retryAt(),true,0)==null:after;
        }
        // За убийство друг упросить может.
        assert friend(g(KILLED,t,1),t+H,true,0)==null;
        // Возмещение копится.
        final var part=loot.withPaid(400);
        assert PhantomQuarrelModel.decide(part,PhantomQuarrelModel.Way.PAY,1,false,599,t,0)==PhantomQuarrelModel.Refusal.LITTLE&&PhantomQuarrelModel.decide(part,PhantomQuarrelModel.Way.PAY,1,false,600,t,0)==null;
        assert part.withPaid(Long.MAX_VALUE).rest()==0;
        assert PhantomQuarrelModel.price(LOOT,40,0)==80000&&PhantomQuarrelModel.price(LOOT,40,1_000_000)==500000&&PhantomQuarrelModel.price(LOOT,40,Long.MAX_VALUE)==800000&&PhantomQuarrelModel.price(MOB,1,0)==500;
        // Запись: туда и обратно, кривые строки не роняют соседние, разделители в названиях не ломают.
        final Map<Integer,PhantomQuarrelModel.Grievance> all=new LinkedHashMap<>();
        all.put(7,no.about("Sword|of;Fire",5000));all.put(8,PhantomQuarrelModel.add(null,8,"Snow",KILLED,"",t,9000));
        final String stored=PhantomQuarrelModel.encode(all);
        assert PhantomQuarrelModel.decode(stored).equals(all):stored;
        assert PhantomQuarrelModel.decode("junk;9|A|nope|||1|1|OPEN||||0|0|0;x|A|killed|||1|1|OPEN|||0|0|0|0;"+stored+"|new field").equals(all);
        assert PhantomQuarrelModel.decode(null).isEmpty()&&PhantomQuarrelModel.decode("").isEmpty();
        for(int i=100;i<120;i++)all.put(i,PhantomQuarrelModel.add(null,i,"A",MOB,"",t+i,500));
        all.put(200,PhantomQuarrelModel.add(null,200,"A",MOB,"",t+999,500).forgiven(PhantomQuarrelModel.Way.WORDS,false));
        PhantomQuarrelModel.trim(all);
        assert all.size()==PhantomQuarrelModel.LIMIT&&!all.containsKey(200)&&all.containsKey(119);
    }
    static void speech(){
        final Map<String,PhantomQuarrelModel.Intent> says=new LinkedHashMap<>();
        for(String s:List.of("Извини за тот дроп","прости, брат","сорян","давай мириться!","Мир?","sorry about that","my bad","i apologize"))says.put(s,PhantomQuarrelModel.Intent.SORRY);
        for(String s:List.of("за что ты на меня обиделся?","чё ты злишься","что я тебе сделал?","why are you mad at me?","what did I do"))says.put(s,PhantomQuarrelModel.Intent.WHY);
        for(String s:List.of("сколько я тебе должен?","чем загладить?","компенсирую","how much do I owe you?","let me make it up"))says.put(s,PhantomQuarrelModel.Intent.PRICE);
        for(String s:List.of("не буду извиняться","извинись!","i'm not sorry","say sorry","привет, го в пати","мирный город","почём банки?","хил"))says.put(s,null);
        for(var e:says.entrySet())assert PhantomQuarrelModel.intent(PhantomOrders.normalize(e.getKey()))==e.getValue():e;
        assert PhantomQuarrelModel.plea(PhantomOrders.normalize("Dorn, прости Rainа"))&&PhantomQuarrelModel.plea("помирись с rain")&&PhantomQuarrelModel.plea("forgive rain")&&!PhantomQuarrelModel.plea("где rain качается");
        assert PhantomQuarrelModel.names("помирись с rainом","rain")&&PhantomQuarrelModel.names("прости rain","rain")&&!PhantomQuarrelModel.names("прости rainbow","rain")&&!PhantomQuarrelModel.names("прости ivana","iva");
    }
    static PhantomQuarrels q;static Player dorn,rain,nick,pal;
    static void fight(Player hurt,Player who,String thing,long worth){PhantomRelations.getInstance().record(hurt,who,PhantomRelations.Kind.LOOT_FIGHT);q.about(hurt,who,PhantomRelations.Kind.LOOT_FIGHT,thing,worth);}
    static String[] field(Player p){return p.vars.get("L2HubQuarrels").toString().split("\\|",-1);}
    /** Сдвинуть обиду в прошлое и «перезапустить» сервер. */
    static void age(Player hurt,long hours){
        final String[] f=field(hurt);f[5]=String.valueOf(Long.parseLong(f[5])-hours*H);if(!f[10].equals("0"))f[10]=String.valueOf(Long.parseLong(f[10])-hours*H);
        hurt.vars.put("L2HubQuarrels",String.join("|",f));q=new PhantomQuarrels();PhantomRelations.quarrels=q;q.bars(hurt,hurt);q.open(hurt,rain);
    }
    static void clean(){for(Player p:World.all.values()){p.vars.clear();p.party=null;p.adena=1_000_000;}PhantomRelations.grudges.clear();PhantomRelations.friends.clear();PhantomChat.said.clear();PhantomNews.posts.clear();q=new PhantomQuarrels();PhantomRelations.quarrels=q;Rnd.value=0;}
    static PhantomQuarrels.Result says(Player who,Player hunter,String text){return q.talk(who,hunter,hunter.template,text);}
    @SuppressWarnings("unchecked") public static void main(String[] args) throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        model();speech();
        dorn=World.add(1,"Dorn",true);rain=World.add(2,"Rain",true);pal=World.add(3,"Pal",true);nick=World.add(9,"Nick",false);
        clean();
        // Ключ выключен — ничего не пишется и не меняется.
        fight(dorn,nick,"Sword",1_000_000);
        assert dorn.vars.isEmpty()&&!q.bars(dorn,nick)&&says(nick,dorn,"извини")==null&&q.inviteTerms(nick,dorn,null)==null;
        PhantomHuntersConfig.HUNTER_QUARRELS=true;

        // Живой забрал вещь: обида с поводом, рассказ, отказ от пати.
        clean();fight(dorn,nick,"Sword",1_000_000);
        assert q.open(dorn,nick).thing().equals("Sword")&&q.open(dorn,nick).place().equals("Cruma")&&q.open(dorn,nick).price()==500_000;
        String told=says(nick,dorn,"за что ты на меня злишься?").line();
        assert told.contains("ты забрал Sword")&&told.contains("Cruma")&&told.contains("только что"):told;
        assert q.inviteTerms(nick,dorn,PartyDistributionType.BY_TURN)!=null;
        assert says(nick,dorn,"прости").note().startsWith("нельзя")&&q.open(dorn,nick).why()==PhantomQuarrelModel.Refusal.FRESH;
        // Через 10 часов — только по кругу; отказ и причина пережили перезапуск.
        age(dorn,10);
        assert q.open(dorn,nick).why()==PhantomQuarrelModel.Refusal.FRESH;
        assert q.inviteTerms(nick,dorn,PartyDistributionType.BY_TURN)==null&&q.inviteTerms(nick,dorn,PartyDistributionType.FINDERS_KEEPERS)!=null;
        nick.party=new Party(List.of(nick),PartyDistributionType.FINDERS_KEEPERS);assert q.inviteTerms(nick,dorn,PartyDistributionType.BY_TURN)!=null;nick.party=null;
        // Извинение принято: мир, пати, обида снижена.
        PhantomRelations.set(dorn,nick,4);
        assert says(nick,dorn,"ладно, извини").note().startsWith("сделано")&&q.open(dorn,nick)==null&&!PhantomRelations.getInstance().isEnemy(dorn,nick)&&q.inviteTerms(nick,dorn,null)==null;
        assert PhantomNews.posts.size()==1&&says(nick,dorn,"извини")==null;

        // Убийство: словами нельзя, возмещение по частям; мимоходом подаренное без обиды — не возмещение.
        clean();
        assert q.paid(dorn,nick,500)==null;
        PhantomRelations.getInstance().record(dorn,nick,PhantomRelations.Kind.KILLED);age(dorn,1);
        assert says(nick,dorn,"извини").note().contains("словами не отделаться");
        final long price=q.open(dorn,nick).rest();
        assert price==240_000:price;
        assert q.compensation(dorn,nick)&&q.paid(dorn,nick,price-40_000).line().contains("40к")&&q.open(dorn,nick).rest()==40_000;
        assert dorn.savedNow>0:"адена уже отдана — запись сразу в базу";
        assert q.paid(dorn,nick,40_000).note().contains("мир")&&q.open(dorn,nick)==null&&!q.compensation(dorn,nick);
        // Враг сразу открыл обмен — услышит сумму один раз.
        clean();PhantomRelations.getInstance().record(dorn,nick,PhantomRelations.Kind.KILLED);
        assert q.expects(dorn,nick).contains("240к")&&q.expects(dorn,nick)==null;
        // Во что оценил и сколько останется; несёт много лишнего — предупредит.
        assert q.counts(dorn,nick,100_000).contains("100к")&&q.counts(dorn,nick,100_000).contains("140к")&&!q.generous(dorn,nick,300_000);
        assert q.counts(dorn,nick,240_000).contains("хватит")&&q.generous(dorn,nick,2_000_000)&&q.counts(dorn,nick,2_000_000).contains("сдачи не дам");
        // Не враг и цену не спрашивал — обмен обычный, вещи не пропадут даром.
        clean();fight(dorn,nick,"Ring",0);PhantomRelations.set(dorn,nick,1);
        assert !q.compensation(dorn,nick);
        assert says(nick,dorn,"сколько я тебе должен?").line().contains("80к")&&q.compensation(dorn,nick);

        // Посредник: чужому откажет, друга послушает; причина отказа самому обидчику от этого не меняется.
        clean();fight(dorn,rain,"Bow",0);age(dorn,10);
        assert says(nick,dorn,"Dorn, помирись с Rain").note().contains("не настолько знаком")&&q.open(dorn,rain).why()==PhantomQuarrelModel.Refusal.STRANGER;
        assert says(nick,dorn,"что у вас с Rain случилось?").line().startsWith("Rain забрал Bow");
        assert says(nick,rain,"почему Dorn на тебя злится?").line().contains("Bow игра сама отдала мне");
        PhantomRelations.friends.add("1:9");
        assert says(nick,dorn,"помирись с Rain").note().startsWith("сделано")&&q.open(dorn,rain)==null;
        // Уговорить обидчика.
        clean();fight(dorn,rain,"Bow",0);age(dorn,10);PhantomRelations.friends.add("1:9");
        assert says(nick,rain,"извинись перед Dorn").note().startsWith("сделано")&&q.open(dorn,rain)==null;
        // Обидчика нет в мире: простил, а отношение догонит, когда тот войдёт.
        clean();fight(dorn,rain,"Bow",0);PhantomRelations.set(dorn,rain,4);age(dorn,10);PhantomRelations.friends.add("1:9");World.all.remove(2);
        assert says(nick,dorn,"прости Rain").note().startsWith("сделано")&&PhantomRelations.getInstance().isEnemy(dorn,rain);
        World.all.put(2,rain);ticks(5);assert !PhantomRelations.getInstance().isEnemy(dorn,rain);
        // Это один раз. А простили при нём — новая вражда (вред клану) сама не гаснет.
        PhantomRelations.set(dorn,rain,4);ticks(5);assert PhantomRelations.getInstance().isEnemy(dorn,rain);
        clean();fight(dorn,rain,"Bow",0);age(dorn,10);PhantomRelations.friends.add("1:9");assert says(nick,dorn,"прости Rain").note().startsWith("сделано");
        PhantomRelations.set(dorn,rain,4);ticks(5);assert PhantomRelations.getInstance().isEnemy(dorn,rain):"вражда без повода от Rain погасла даром";
        // Пока решал, простить ли, обидел снова — новая обида цела.
        clean();fight(dorn,nick,"Bow",0);age(dorn,10);Rnd.before=()->PhantomRelations.getInstance().record(dorn,nick,PhantomRelations.Kind.KILLED);
        assert says(nick,dorn,"извини").note().startsWith("нельзя")&&q.open(dorn,nick).deed()==PhantomQuarrelModel.Deed.KILLED;

        // Охотники между собой: пати, лут по кругу и мир после неё.
        clean();fight(dorn,rain,"Bow",0);
        assert q.bars(dorn,rain)&&q.bars(rain,dorn)&&!q.byTurn(dorn,rain);
        rain.party=new Party(List.of(pal,rain),PartyDistributionType.BY_TURN);pal.party=rain.party;assert q.bars(pal,dorn):"в пати сидит тот, с кем спор";
        rain.party=pal.party=null;
        age(dorn,10);assert !q.bars(dorn,rain)&&q.byTurn(rain,dorn);
        dorn.party=rain.party=new Party(List.of(dorn,rain),PartyDistributionType.FINDERS_KEEPERS);
        assert q.bars(dorn,rain);PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.HUNTED);assert q.open(dorn,rain)!=null;
        dorn.party=rain.party=new Party(List.of(dorn,rain),PartyDistributionType.BY_TURN);
        PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.HUNTED);assert q.open(dorn,rain)==null;
        // Мирятся сами: слова бесплатно, за убийство — адена, ни копейки не пропало.
        clean();fight(dorn,rain,"Bow",0);age(dorn,10);ticks(5);assert q.open(dorn,rain)==null&&dorn.adena==1_000_000&&!PhantomChat.said.isEmpty();
        clean();PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);ticks(5);
        assert q.open(dorn,rain)==null&&dorn.adena==1_240_000&&rain.adena==760_000:dorn.adena+" "+rain.adena;
        // Получатель в это время подобрал адену — долг всё равно уплачен, и один раз.
        clean();PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);PhantomCompat.during=()->dorn.adena+=300;ticks(5);
        assert q.open(dorn,rain)==null&&rain.adena==760_000&&dorn.adena==1_240_300:rain.adena;
        // Живой уговаривает его в ту же секунду — вторых денег не будет.
        clean();PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);PhantomCompat.during=()->says(nick,rain,"извинись перед Dorn");ticks(5);
        assert q.open(dorn,rain)==null&&rain.adena==760_000:rain.adena;
        // Пока платил, убил снова: внесённое засчитано новой обиде.
        clean();PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);PhantomCompat.during=()->PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);ticks(5);
        assert rain.adena==760_000&&q.open(dorn,rain).times()==2&&q.open(dorn,rain).rest()==120_000:q.open(dorn,rain);
        // Нечем платить и просить некому — обида остаётся; есть общий друг — мирит он.
        clean();rain.adena=100;PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);ticks(5);
        assert q.open(dorn,rain)!=null&&rain.adena==100;
        PhantomRelations.friends.add("1:3");PhantomRelations.friends.add("3:2");q=new PhantomQuarrels();PhantomRelations.quarrels=q;ticks(5);assert q.open(dorn,rain)==null&&rain.adena==100;
        // Не вышел перенос — не простил и адена цела.
        clean();PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);PhantomCompat.broken=true;ticks(30);PhantomCompat.broken=false;
        assert q.open(dorn,rain)!=null&&rain.adena==1_000_000&&dorn.adena==1_000_000;
        // Сохранение одного из двоих ждёт базу — его сумка стоит, денег не берут и не дают.
        for(Player p:new Player[]{rain,dorn}){final long a=rain.adena,b=dorn.adena;PhantomChat.said.clear();
            clean();PhantomRelations.getInstance().record(dorn,rain,PhantomRelations.Kind.KILLED);age(dorn,1);PhantomTownStop.frozen=p;ticks(30);PhantomTownStop.frozen=null;
            assert q.open(dorn,rain)!=null&&rain.adena==a&&dorn.adena==b;}
        // Пара не пробует каждую минуту.
        assert PhantomChat.said.stream().filter(s->s.startsWith("QUARREL_PEACE")).count()==1:PhantomChat.said;
        clean();fight(dorn,rain,"Bow",0);Rnd.value=99;age(dorn,10);
        // Ключ выключили посреди — записи целы, поведение прежнее; вернули — продолжилось.
        PhantomHuntersConfig.HUNTER_QUARRELS=false;assert !q.bars(dorn,rain)&&!q.byTurn(dorn,rain);ticks(5);PhantomHuntersConfig.HUNTER_QUARRELS=true;assert q.open(dorn,rain)!=null;
        // Остыло — забылось; скрытый охотник в ссоры не попадает.
        PhantomRelations.set(dorn,rain,0);age(dorn,30);ticks(5);assert q.open(dorn,rain)==null&&dorn.vars.get("L2HubQuarrels").equals("");
        clean();PhantomManager.secret=rain;fight(dorn,rain,"Bow",0);assert dorn.vars.isEmpty();PhantomManager.secret=null;
        // Уходит раньше: с живым, не сразу и не из боя.
        clean();fight(dorn,nick,"Bow",0);age(dorn,10);Rnd.value=99;
        dorn.party=nick.party=new Party(List.of(nick,dorn),PartyDistributionType.BY_TURN);ticks(20);assert PhantomCompanionManager.released==0;
        final var early=PhantomQuarrels.class.getDeclaredField("_early");early.setAccessible(true);
        ((Map<Integer,Long>)early.get(q)).put(1,System.currentTimeMillis()-16*60_000);ticks(5);assert PhantomCompanionManager.released==1;
        // JSON для мозгов читается.
        final var sb=new StringBuilder();q.json(sb,dorn,nick);q.json(sb,nick,dorn);
        assert sb.toString().contains("\"quarrel\":{\"deed\":\"loot_fight\",\"thing\":\"Bow\"")&&sb.toString().endsWith("},"):sb;
        // Самопроверка живого мира на тех же заглушках.
        clean();PhantomRelations.friends.clear();
        final List<String> log=new ArrayList<>();
        final Logger logger=Logger.getLogger("PhantomQuarrels");logger.setLevel(Level.ALL);logger.setUseParentHandlers(false);
        logger.addHandler(new Handler(){public void publish(LogRecord r){log.add(r.getMessage());}public void flush(){}public void close(){}});
        q.selfTest(List.of(dorn,rain));
        assert log.get(log.size()-1).endsWith("all OK."):String.join("\n",log);
        assert dorn.adena==1_000_000&&rain.adena==1_000_000&&dorn.vars.get("L2HubQuarrels").equals("");
    }
    static PhantomQuarrels started;
    static void ticks(int n){if(started!=q){ThreadPool.jobs.clear();q.start();started=q;}for(int i=0;i<n;i++)ThreadPool.jobs.get(0).run();}
}
class PhantomHunterParty {static PhantomHunterParty getInstance(){return new PhantomHunterParty();}String stateRefusal(Player a,Player b,long now){return PhantomRelations.quarrels.bars(a,b)?"нет":null;}}
class PhantomRivals {}
"""

RIVAL_CHECK = r"""
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Check {
    static PhantomRivals r;static Player a,b,c,nick;
    static void model(){
        final var D=PhantomRivalModel.Contest.DUEL;final var L=PhantomRivalModel.Contest.LEVEL;
        final long t=1_000_000;
        // Стороны — по номеру, как ни назови.
        var x=PhantomRivalModel.start(9,"Nick",2,"Rain",5,40,t);
        assert x.low()==2&&x.lowName().equals("Rain")&&x.otherName(2).equals("Nick");
        x=x.won(9,D).won(9,D).won(2,PhantomRivalModel.Contest.RAID);
        assert PhantomRivalModel.score(x,9).equals("2:1")&&PhantomRivalModel.score(x,2).equals("1:2")&&x.wins(9,D)==2;
        assert PhantomRivalModel.mood(x,9,40,41)==PhantomRivalModel.Mood.LEADS&&PhantomRivalModel.mood(x,2,40,41)==PhantomRivalModel.Mood.TRAILS;
        // Уровень: очко первому, вместе — никому, догнавшему — ничего, смерть с потерей уровня не даёт взять его дважды.
        var y=PhantomRivalModel.levels(x,41,40);assert y.wins(2,L)==1&&y.top()==41;
        assert PhantomRivalModel.levels(y,41,41)==y&&PhantomRivalModel.levels(y,40,41)==y;
        assert PhantomRivalModel.levels(y,42,42).wins(9,L)==0&&PhantomRivalModel.levels(y,42,42).top()==42;
        // Исходы.
        final var R=PhantomRivalModel.Stage.RIVAL;final var F=PhantomRivalModel.Stage.FADED;final var E=PhantomRivalModel.Stage.ENEMY;final var OK=PhantomRivalModel.Stage.RESPECT;
        assert PhantomRivalModel.next(x,t,5,false,false)==R&&PhantomRivalModel.next(x,t,6,false,false)==F&&PhantomRivalModel.next(x,t,0,false,true)==F&&PhantomRivalModel.next(x,t+15*86400,0,false,false)==F;
        assert PhantomRivalModel.next(x,t,9,true,false)==E;
        var z=x.won(2,D).won(9,D).won(2,D);
        assert PhantomRivalModel.next(z,t+90000,0,false,false)==OK&&PhantomRivalModel.next(z,t+3600,0,false,false)==R;
        assert PhantomRivalModel.next(x.won(9,D).won(9,D).won(9,D),t+90000,0,false,false)==OK&&PhantomRivalModel.next(x.won(9,D).won(9,D).won(9,D).won(9,D),t+90000,0,false,false)==R:"в одни ворота — не уважение";
        var levels=PhantomRivalModel.start(2,"A",9,"B",5,40,t);for(int i=0;i<8;i++)levels=levels.won(i%2==0?2:9,L);
        assert PhantomRivalModel.next(levels,t+90000,0,false,false)==R:"одними уровнями уважения не заслужить";
        assert x.seen(t+60)==x&&x.seen(t+3600).meets()==6;
        assert PhantomRivalModel.decode(PhantomRivalModel.encode(z)).equals(z);
        assert PhantomRivalModel.decode("2|9|A|B|RIVAL|1|1|5|40|1,2").score().equals(List.of(1,2,0,0,0,0,0,0));
        for(String bad:new String[]{null,"","2|9|A|B|RIVAL|1|1|5|40","9|2|A|B|RIVAL|1|1|5|40|0","2|9||B|RIVAL|1|1|5|40|0","2|9|A|B|NOPE|1|1|5|40|0","x|9|A|B|RIVAL|1|1|5|40|0"})assert PhantomRivalModel.decode(bad)==null:bad;
        // Знакомые лица.
        final Map<Integer,long[]> f=new LinkedHashMap<>();
        assert face(f,5,t,false)==1&&face(f,5,t+60,false)==0&&face(f,5,t+60,true)==2&&face(f,5,t+3660,false)==3;
        assert face(f,5,t+20*86400,false)==1:"давно не виделись — заново";
        for(int i=10;i<20;i++)face(f,i,t+30*86400+i,false);
        assert f.size()==PhantomRivalModel.FACES&&!f.containsKey(5)&&f.containsKey(19);
        // Вытесняют того, кого видели реже, а живого — последним, как бы ни спешило время мира.
        f.clear();PhantomRivalModel.face(f,99,true,t,t+20*86400,false);for(int i=0;i<2;i++)PhantomRivalModel.face(f,1,false,t,t+20*86400,true);
        for(int i=10;i<20;i++)PhantomRivalModel.face(f,i,false,t+60,t+20*86400+i,false);
        assert f.size()==PhantomRivalModel.FACES&&f.containsKey(99)&&f.containsKey(1)&&f.containsKey(19)&&!f.containsKey(10):f.keySet();
        final var kept=PhantomRivalModel.decodeFaces(PhantomRivalModel.encodeFaces(f));assert kept.get(99)[2]==1&&kept.get(1)[2]==0&&kept.get(1)[0]==2;
        // Просроченный место не держит, сколько бы встреч ни было.
        PhantomRivalModel.face(f,50,false,t+60,t+40*86400,false);assert !f.containsKey(1)&&f.containsKey(99)&&f.size()==2:f.keySet();
        assert PhantomRivalModel.encodeFaces(PhantomRivalModel.decodeFaces("bad;5:2:100;;7:x:1")).equals("5:2:100");
    }
    static int face(Map<Integer,long[]> f,int who,long now,boolean contest){return PhantomRivalModel.face(f,who,false,now,now,contest);}
    static void hours(int n){for(int i=0;i<n;i++){PhantomWorldTime.at+=3_600_000;tick();}}
    static void tick(){ThreadPool.jobs.get(ThreadPool.jobs.size()-1).run();}
    static void restart(){r=new PhantomRivals();r.start();}
    static void clean(){for(Player p:World.all.values()){p.vars.clear();p.party=null;p.level=40;p.spot=null;p.clan=null;}GlobalVariablesManager.vars.clear();PhantomRelations.grudges.clear();PhantomRelations.recorded.clear();PhantomChat.said.clear();PhantomNews.posts.clear();restart();}
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        model();
        a=World.add(1,"Dorn",true);b=World.add(2,"Rain",true);c=World.add(3,"Pal",true);nick=World.add(9,"Nick",false);
        final HuntSpot cruma=new HuntSpot("Cruma"),giran=new HuntSpot("Giran");
        clean();a.spot=b.spot=cruma;
        // Выключено — ни встреч, ни записей.
        hours(9);r.contest(a,b,PhantomRivalModel.Contest.DUEL);assert a.vars.isEmpty()&&GlobalVariablesManager.vars.isEmpty();
        PhantomHuntersConfig.HUNTER_RIVALS=true;
        // Пять встреч по разу в час; за минуту стоя рядом — одна.
        for(int i=0;i<9;i++)tick();assert !r.are(a,b);
        hours(3);assert !r.are(a,b);hours(1);assert r.are(a,b)&&r.are(b,a)&&PhantomNews.posts.size()==1&&PhantomGlobals.saved.equals(Set.of("L2HubRival_1_2"));
        // Перезапуск: соперники и счёт на месте.
        r.contest(a,b,PhantomRivalModel.Contest.DUEL);r.contest(b,a,PhantomRivalModel.Contest.RAID);r.contest(a,b,PhantomRivalModel.Contest.PVP);
        restart();assert PhantomRivalModel.score(r.of(a),1).equals("2:1")&&r.of(b).meets()==5&&r.of(c)==null;
        final var sb=new StringBuilder();r.json(sb,b,a);r.json(sb,b,c);
        assert sb.toString().startsWith("\"rival\":{\"name\":\"Dorn\",\"stage\":\"rival\",\"score\":\"1:2\",\"duel\":\"0:1\"")&&sb.toString().endsWith("},"):sb;
        // Второго соперника у охотника нет, сколько ни встречай.
        PhantomChat.said.clear();c.spot=cruma;hours(9);assert !r.are(a,c)&&!r.are(b,c);
        // Подначка слышна и не каждую минуту.
        final long lines=PhantomChat.said.stream().filter(x->x.startsWith("RIVAL|")).count();assert lines==1:PhantomChat.said;
        // Уровень ушёл — погасло; снова соперниками сразу не станут.
        c.spot=null;a.level=46;tick();assert !r.are(a,b);a.level=40;hours(9);assert !r.are(a,b);
        // Клан, вражда.
        clean();a.spot=b.spot=cruma;hours(5);a.clan=b.clan="X";tick();assert !r.are(a,b);
        clean();a.spot=b.spot=cruma;hours(5);PhantomRelations.set(a,b,5);tick();assert !r.are(a,b)&&PhantomNews.posts.size()==1;
        // Враг, не ровесник, своя пати, другой спот, скрытый — не соперники.
        clean();a.spot=b.spot=cruma;PhantomRelations.set(b,a,5);hours(9);assert !r.are(a,b)&&PhantomNews.posts.isEmpty();
        clean();a.spot=b.spot=cruma;b.level=43;hours(9);assert !r.are(a,b);
        clean();a.spot=b.spot=cruma;a.party=b.party=new Party(List.of(a,b),PartyDistributionType.BY_TURN);hours(9);assert !r.are(a,b);
        clean();a.spot=cruma;b.spot=giran;hours(9);assert !r.are(a,b);
        clean();a.spot=b.spot=cruma;PhantomManager.secret=b;hours(9);assert !r.are(a,b);PhantomManager.secret=null;
        // Уважение: сутки, шесть побед, и отношение с обеих сторон.
        clean();a.spot=b.spot=cruma;hours(5);
        for(int i=0;i<3;i++){r.contest(a,b,PhantomRivalModel.Contest.DUEL);r.contest(b,a,PhantomRivalModel.Contest.PVP);}
        tick();assert r.are(a,b);hours(25);
        assert !r.are(a,b)&&PhantomRelations.recorded.equals(List.of("1:2:respected","2:1:respected")):PhantomRelations.recorded;
        // Пропал на две недели — гаснет и без него; итог через месяц стирается.
        clean();a.spot=b.spot=cruma;hours(5);World.all.remove(2);PhantomWorldTime.at+=15L*86_400_000;tick();assert !r.are(a,b)&&r.of(a)==null&&GlobalVariablesManager.vars.size()==1;
        PhantomWorldTime.at+=31L*86_400_000;tick();assert GlobalVariablesManager.vars.isEmpty();World.all.put(2,b);
        // Живой: часы настоящие, у него соперников несколько, у охотника он один.
        clean();for(int i=0;i<5;i++)r.contest(nick,a,PhantomRivalModel.Contest.DUEL);assert r.are(a,nick)&&PhantomRivalModel.score(r.of(a),9).equals("1:0"):"до соперничества счёт не вели";
        for(int i=0;i<5;i++)r.contest(b,nick,PhantomRivalModel.Contest.RAID);assert r.are(b,nick)&&r.are(a,nick);
        for(int i=0;i<9;i++)r.contest(a,b,PhantomRivalModel.Contest.DUEL);assert !r.are(a,b);
        PhantomWorldTime.at+=40L*86_400_000;tick();assert r.are(a,nick):"время мира на пару с живым не влияет";
        // Толпа охотников на споте живого из памяти не вытесняет.
        clean();PhantomWorldTime.at=System.currentTimeMillis()+20L*86_400_000;r.contest(nick,a,PhantomRivalModel.Contest.DUEL);r.contest(nick,a,PhantomRivalModel.Contest.DUEL);
        for(int i=0;i<9;i++){final Player p=World.add(200+i,"Pass"+i,true);r.contest(a,p,PhantomRivalModel.Contest.DUEL);World.all.remove(p.id);}
        for(int i=0;i<3;i++)r.contest(nick,a,PhantomRivalModel.Contest.DUEL);assert r.are(a,nick);
        // Соперников в мире немного: каждый десятый, но не меньше трёх пар.
        clean();final List<Player> crowd=new ArrayList<>();for(int i=0;i<40;i++){final Player p=World.add(100+i,"Bot"+i,true);p.spot=i%2==0?new HuntSpot("S"+i):crowd.get(i-1).spot;crowd.add(p);}
        hours(9);assert GlobalVariablesManager.vars.size()==3:GlobalVariablesManager.vars.size();
        for(Player p:crowd)World.all.remove(p.id);
        // Самопроверка живого мира на тех же заглушках.
        clean();
        final List<String> log=new ArrayList<>();
        final Logger logger=Logger.getLogger("PhantomRivals");logger.setLevel(Level.ALL);logger.setUseParentHandlers(false);
        logger.addHandler(new Handler(){public void publish(LogRecord x){log.add(x.getMessage());}public void flush(){}public void close(){}});
        r.selfTest(List.of(a,b,c));
        assert log.get(log.size()-1).endsWith("all OK."):String.join("\n",log);
        assert GlobalVariablesManager.vars.isEmpty();
    }
}
class PhantomClanTrials{static PhantomClanTrials getInstance(){return new PhantomClanTrials();}void onDeal(Player p,int item,long paid){}}
class PhantomQuarrels {boolean bars(Player a,Player b){return false;}void onRecord(Player a,Player b,PhantomRelations.Kind k){}}
"""

TRADE_CHECK = r"""
import java.util.logging.*;
class Check {
    static final Logger LOGGER=Logger.getLogger("t");final Map<Integer,Deal> _deals=new HashMap<>();
    static class Inventory {static final int ADENA_ID=57;}
//BODY
    static void say(Deal d,String what){said.add(what);}void close(Deal d){closed=true;}
    static List<String> said=new ArrayList<>();static boolean closed;
    static Player nick,dorn;
    Deal open(){said.clear();closed=false;nick=new Player("Nick");dorn=new Player("Dorn");nick.list.partner=dorn;dorn.list.partner=nick;return new Deal(nick,dorn,new PhantomTemplate());}
    void wait(Deal d){d.lastChange-=5000;step(d);}
    public static void main(String[] args){
        LOGGER.setLevel(Level.OFF);final Check c=new Check();
        // Возмещение вещами: оценку говорит один раз на набор, докладывать можно с паузами, долго молчать — нет.
        PhantomQuarrels.on=true;PhantomQuarrels.rest=100;
        Deal d=c.open();nick.put(1,"Ring",40);c.step(d);c.wait(d);c.wait(d);assert said.equals(List.of("в счёт 40")):said;
        nick.put(2,"Bow",50);c.step(d);assert !closed:said;c.wait(d);assert said.equals(List.of("в счёт 40","в счёт 90"))&&!closed:said;
        d.lastChange-=IDLE;c.step(d);assert closed:"зависшее окно";
        // Отдаёт много больше и ОК нажал сразу: окно закрыто, вещь цела; услышал оценку — его воля.
        d=c.open();nick.put(1,"Sword",2000);nick.list.ok=true;c.step(d);assert closed&&!dorn.list.ok&&said.get(0).equals("в счёт 2000")&&said.size()==2:said;
        d=c.open();nick.put(1,"Sword",2000);c.step(d);c.wait(d);nick.list.ok=true;c.step(d);assert closed&&dorn.list.ok&&PhantomQuarrels.got==2000;
        // Ровно столько, сколько должен, — без лишних вопросов.
        d=c.open();nick.put(1,"Ring",100);nick.list.ok=true;c.step(d);assert dorn.list.ok&&PhantomQuarrels.got==100;
        // Обычный обмен прежний: цена один раз, доложил после неё — окно закрыто.
        PhantomQuarrels.on=false;d=c.open();nick.put(1,"Ring",40);c.step(d);c.wait(d);assert d.paid==40;nick.put(2,"Bow",50);c.step(d);assert closed&&!dorn.list.ok;
    }
}
class Player {
    final String name;long adena=1000;final TradeList list=new TradeList();Player(String n){name=n;}
    void put(int id,String n,long price){list.items.add(new TradeItem(id,n,price));}
    TradeList getActiveTradeList(){return list;}void cancelActiveTrade(){}String getName(){return name;}int getObjectId(){return 1;}
    boolean isDead(){return false;}boolean isOnline(){return true;}boolean isInCombat(){return false;}double calculateDistance3D(Player p){return 10;}
    Player getInventory(){return this;}Item getAdenaInstance(){return new Item(57,"Adena",1,adena);}long getAdena(){return adena;}
    Item getItemByObjectId(int id){if(list.partner.list.ok)return null;for(TradeItem i:list.items)if(i.id==id)return new Item(id,"",0,1);return null;}
}
class TradeList {Player partner;boolean ok;final List<TradeItem> items=new ArrayList<>();Player getPartner(){return partner;}Collection<TradeItem> getItems(){return items;}boolean isConfirmed(){return ok;}boolean confirm(){ok=true;return true;}}
class Item {final int id;final String name;final long price,count;Item(int i,String n,long p,long c){id=i;name=n;price=p;count=c;}int getId(){return id;}int getObjectId(){return id;}String getName(){return name;}long getReferencePrice(){return price;}long getCount(){return count;}}
class TradeItem extends Item {TradeItem(int i,String n,long p){super(i,n,p,1);}Item getItem(){return this;}}
class PhantomTemplate {}
class ScheduledFuture<T> {}
class PhantomTownStop {static boolean needsReload(Player p){return false;}}
class PhantomMarket {static double buyFactor(PhantomTemplate t){return 1;}}
class PhantomCompat {static TradeItem addTradeItem(TradeList l,int id,long n,int x){return new TradeItem(id,"Adena",1);}static void tradeOtherAdd(Player p,TradeItem i){}}
class PhantomCompanionManager {static void whisper(Player h,Player p,String s){Check.said.add(s);}}
class PhantomChat {static PhantomChat getInstance(){return new PhantomChat();}void hunterEvent(Player h,Player p,String k,String a,String b,long g,boolean w){}}
class PhantomFavors {static PhantomFavors getInstance(){return new PhantomFavors();}void onSold(Player h,Player p){}}
class PhantomRelations {enum Kind{GIFTED}static PhantomRelations getInstance(){return new PhantomRelations();}void record(Player h,Player p,Kind k){}}
class PhantomClanTrials{static PhantomClanTrials getInstance(){return new PhantomClanTrials();}void onDeal(Player p,int item,long paid){}}
class PhantomOutcast{static PhantomOutcast getInstance(){return new PhantomOutcast();}static boolean child(Player p){return false;}void gift(Player h,Player p,long adena){}}
class PhantomQuarrels {
    record Result(String note,String line){}static boolean on;static long rest,got;static PhantomQuarrels getInstance(){return new PhantomQuarrels();}
    boolean compensation(Player h,Player p){return on;}String counts(Player h,Player p,long v){return "в счёт "+v;}boolean generous(Player h,Player p,long v){return on&&v>rest*5/4;}
    Result paid(Player h,Player p,long v){got=v;return on?new Result("",""):null;}
}
"""

STUBS = r"""
class Player {
    final int id;final String name;final boolean bot;int level=40,savedNow;long adena=1_000_000;Party party;String clan;HuntSpot spot;final PhantomTemplate template;final Map<String,Object> vars=new HashMap<>();
    Player(int i,String n,boolean b){id=i;name=n;bot=b;template=new PhantomTemplate();}
    int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}int getInstanceId(){return 0;}
    boolean isInParty(){return party!=null;}Party getParty(){return party;}String getClan(){return clan;}
    boolean isDead(){return false;}boolean isInCombat(){return false;}boolean isProcessingTransaction(){return false;}boolean isInStoreMode(){return false;}
    double calculateDistance2D(Player p){return 100;}Set<Integer> getFriendList(){return Set.of();}
    Player getAppearance(){return this;}boolean isFemale(){return false;}
    Player getInventory(){return this;}Item getAdenaInstance(){return new Item(57,adena);}long getAdena(){return adena;}
    Player getVariables(){return this;}String getString(String k,String other){return String.valueOf(vars.getOrDefault(k,other));}void set(String k,Object v){vars.put(k,v);}
    boolean saveNow(){savedNow++;return true;}boolean storeMe(){return true;}
}
class Item {final int id;final long count;Item(int i,long c){id=i;count=c;}int getObjectId(){return id;}long getCount(){return count;}}
class HuntSpot {final String name;HuntSpot(String n){name=n;}}
class Party {
    final List<Player> list;final PartyDistributionType type;Party(List<Player> l,PartyDistributionType t){list=l;type=t;}
    List<Player> getMembers(){return list;}Player getLeader(){return list.get(0);}PartyDistributionType getDistributionType(){return type;}
}
enum PartyDistributionType {FINDERS_KEEPERS,RANDOM,RANDOM_INCLUDING_SPOIL,BY_TURN,BY_TURN_INCLUDING_SPOIL}
class PhantomTemplate {boolean isHunter(){return true;}boolean isReaper(){return false;}double getTemper(){return 1;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String name){for(Player p:World.known.values())if(p.name.equals(name))return p.bot?p.template:null;return null;}}
class World {
    static final Map<Integer,Player> all=new LinkedHashMap<>(),known=new HashMap<>();
    static Player add(int id,String name,boolean bot){final Player p=new Player(id,name,bot);all.put(id,p);known.put(id,p);return p;}
    static Player getPlayer(int id){return all.get(id);}static Collection<Player> getPlayers(){return new ArrayList<>(all.values());}
    static List<Player> getVisibleObjectsInRange(Player p,Class<?> type,int range){return List.of();}
}
class PhantomHuntersConfig {static boolean HUNTER_RELATIONS=true,HUNTER_QUARRELS,HUNTER_RIVALS;static int HUNTER_QUARREL_HOURS=24,HUNTER_RIVAL_MEETINGS=5;}
class MapRegionData {static MapRegionData getInstance(){return new MapRegionData();}String getClosestTownName(Player p){return "Giran";}}
class PhantomManager {static Player secret;static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return p==secret;}}
class PhantomNear {static PhantomNear getInstance(){return new PhantomNear();}boolean isLive(Player p){return !p.bot;}}
class PhantomHunterManager {
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}HuntSpot huntSpot(Player p){return p.spot!=null?p.spot:new HuntSpot("Cruma");}
    boolean isHunting(Player p){return p.bot&&p.spot!=null;}static String describe(Player p){return p.name;}
}
class PhantomHunterClans {static boolean clanmates(Player a,Player b){return a.clan!=null&&a.clan.equals(b.clan);}}
class PhantomRegulars {static boolean knows(Player a,Player b){return false;}}
class PhantomTownStop {static Player frozen;static boolean needsReload(Player p){return p==frozen;}}
class PhantomHunterOutfit {static long freeAdena(Player p){return p.adena;}}
class PhantomBanter {static boolean audience(Player p){return true;}}
class PhantomQuiet {static PhantomQuiet getInstance(){return new PhantomQuiet();}boolean allowed(Player p,String topic,long now){return true;}}
class PhantomStories {static boolean enabled(){return true;}}
class PhantomNews {static List<String> posts=new ArrayList<>();static void post(String kind,String text,String who,Player at){posts.add(kind+":"+text);}}
class PhantomSpeech {static boolean en(){return false;}static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class FakePlayerBrain {static StringBuilder field(StringBuilder sb,String k,String v){return sb.append('"').append(k).append("\":\"").append(v).append('"');}}
class PhantomCompat {
    static boolean broken;static Runnable during;static boolean atWar(String a,String b){return false;}
    static Item transferItem(Player from,int id,long count,Player to){if(broken)return null;final Runnable now=during;during=null;if(now!=null)now.run();from.adena-=count;to.adena+=count;return new Item(id,count);}
}
class PhantomCompanionManager {static int released;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}void release(PhantomTemplate t,boolean quiet){released++;}}
class PhantomChat {
    static List<String> said=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}
    void hunterEvent(Player h,Player p,String kind,String what,String line,long gap){hunterEvent(h,p,kind,what,line,gap,false);}
    void hunterEvent(Player h,Player p,String kind,String what,String line,long gap,boolean whisper){assert !line.isBlank()&&!line.contains("%"):line;said.add(kind+"|"+line);}
}
class ThreadPool {
    static List<Runnable> jobs=new ArrayList<>();static void execute(Runnable r){r.run();}static void schedule(Runnable r,long after){r.run();}
    static void scheduleAtFixedRate(Runnable r,long after,long every){jobs.add(r);}
}
class Rnd {static int value;static Runnable before;static int get(int n){final Runnable now=n==100?before:null;if(now!=null){before=null;now.run();}return Math.min(value,n-1);}static int get(int a,int b){return a;}static boolean nextBoolean(){return true;}}
class PhantomWorldTime {static long at=1_700_000_000_000L;static long now(){return at;}}
class PhantomGlobals {static final Set<String> saved=new HashSet<>();static void save(String... names){saved.addAll(List.of(names));}}
class GlobalVariablesManager {
    static Map<String,Object> vars=new ConcurrentHashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
    Map<String,Object> getSet(){return vars;}void set(String k,Object v){vars.put(k,v);}void remove(String k){vars.remove(k);}String getString(String k,String o){return String.valueOf(vars.getOrDefault(k,o));}
}
class PhantomRelations {
    enum Kind {KILLED("killed"),ATTACKED("attacked"),CONTESTED("contested"),LOOT_FIGHT("loot_fight"),APOLOGIZED("apologized"),SAVED("saved"),REVIVED("revived"),HUNTED("hunted"),RESPECTED("respected");final String key;Kind(String k){key=k;}}
    static PhantomQuarrels quarrels;static final Map<String,Double> grudges=new HashMap<>();static final Set<String> friends=new HashSet<>();static final List<String> recorded=new ArrayList<>();
    static PhantomRelations getInstance(){return new PhantomRelations();}static boolean isHunter(Player p){return p.bot;}
    static void set(Player h,Player p,double v){grudges.put(h.id+":"+p.id,v);}double grudge(Player h,Player p){return grudges.getOrDefault(h.id+":"+p.id,0.0);}
    boolean isEnemy(Player h,Player p){return grudge(h,p)>=3;}boolean isFriend(Player h,Player p){return friends.contains(h.id+":"+p.id);}
    void record(Player h,Player p,Kind k){recorded.add(h.id+":"+p.id+":"+k.key);final double w=k==Kind.KILLED?3:k==Kind.LOOT_FIGHT||k==Kind.CONTESTED?1:0;if(w>0)set(h,p,grudge(h,p)+w);if(quarrels!=null)quarrels.onRecord(h,p,k);}
    void reconcile(Player h,Player p){set(h,p,Math.min(0.5,grudge(h,p)));}
}
"""


if __name__ == "__main__":
    unittest.main()
