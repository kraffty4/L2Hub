package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;

/**
 * L2Hub: английский готовой речи ботов — заготовок, которые они говорят, шепчут и кричат без мозгов, названий их комнат и мастерских и строк летописи мира ({@link PhantomNews}).<br>
 * Язык — ключ L2HubLanguage в L2HubWorld.ini (ru или en). Строки в коде остаются русскими, при en их подменяет таблица; чего в ней нет, остаётся по-русски. Ключ — литерал целиком, как в коде,
 * подстановки ({@code %s}, {@code %d}) в переводе те же и в том же порядке; пропустить или переставить — только с номером ({@code %1$s}).<br>
 * Где подменяется: готовую строку целиком переводят сами стоки речи — {@code partySay} и {@code whisper} напарников, {@code hunterShout} и {@code hunterSay} с темой в {@link PhantomChat},
 * заготовки событий в {@link PhantomChatBank}; вызывающему хватает строки в таблице. Строку с именем или числом вызывающий собирает через {@link #format}, строку из набора с подстановками
 * оборачивает в {@link #line} до {@code String.format}. Окна и системные сообщения сюда не идут — они в {@link PhantomText}. Что не переведено — {@code tools/phantoms_speech.py}.
 */
public final class PhantomSpeech
{
	private static final Map<String, String> EN = new HashMap<>();
	/** Заготовки, которые вызывающий склеил с именем сам, а обернуть его нельзя: строка под патчем хроники ({@code patches/epilogue}). Узнаются по образцу уже в стоке. */
	private static final Map<Pattern, String> BUILT = new LinkedHashMap<>();
	static
	{
		// PhantomChat: ответ на приказ и на шёпот без мозгов
		EN.put("ага", "yeah");
		EN.put("угу", "mhm");
		EN.put("щас, погоди", "sec, hold on");
		EN.put("иду", "omw");
		EN.put("стою", "staying here");
		EN.put("понял", "got it");
		EN.put("бафаю", "buffing");
		EN.put("хилю", "healing");
		EN.put("ща подниму", "sec, ressing");
		EN.put("сажусь", "sitting down");
		EN.put("встаю", "getting up");
		EN.put("ну пока, зови если что", "cya, call me if you need me");
		EN.put("го, мочим всех", "go, killing everything");
		EN.put("го за мной, щас натаскаем", "follow me, i'll pull some");
		// PhantomCompanionManager, PhantomSupport: напарники
		EN.put("тут, иду за тобой", "here, following you");
		EN.put("я тут, кидай пати: /invite %s", "i'm here, send pt: /invite %s");
		EN.put("ушёл, зови если что", "i'm off, call me if you need me");
		EN.put("ладно, я дальше качаться, удачи", "ok, back to my grind, gl");
		EN.put("сорри, я соло качаюсь)", "sry, i'm soloing)");
		EN.put("в пати, хилю", "in pt, healing");
		EN.put("в пати, ща бафну", "in pt, buffs inc");
		EN.put("в пати, иду за тобой и бью твою цель", "in pt, following you and assisting");
		EN.put("тут пусто, пошли за мной", "it's empty here, follow me");
		EN.put("грац с %s!", "gz on %s!");
		EN.put("спс за рес", "ty for res");
		EN.put("держись!", "hang on!");
		EN.put("сяду на мп", "sitting for mp");
		built("ресаю %s", "ressing %s");
		// PhantomEvents, PhantomOlympiad, PhantomSeasonal
		built("записался на %s, кто ещё?", "signed up for %s, who else?");
		built("%s — го, кто не трус)", "%s, let's go, unless you're scared)");
		EN.put("ну всё, я теперь дворянин, на оли пойду)", "that's it, i'm a noble now, going to oly)");
		EN.put("дворянство взял! кто на олимпиаду?", "got noblesse! who's up for olympiad?");
		EN.put("выменял у %s %s)", "traded with %s for %s)");
		EN.put("%s за ивент, норм)", "%s from the event, nice)");
		// PhantomHunterManager: поиск пати, роли, стычки
		EN.put("лфп %s %d, возьмите в пати", "lfp %s %d, take me in pt");
		EN.put("ищу пати, %s %d ур", "looking for pt, %s lvl %d");
		EN.put("кто на кач? %s %d, кидайте инвайт", "anyone xping? %s %d, send inv");
		EN.put("го в пати кто-нибудь, %s %d", "anyone wanna pt up, %s %d");
		EN.put("хил", "healer");
		EN.put("баффер", "buffer");
		EN.put("танк", "tank");
		EN.put("лук", "archer");
		EN.put("маг", "mage");
		EN.put("дд", "dd");
		EN.put("возьмёшь в пати? %s %s", "can i join your pt? %s %s");
		EN.put("иду на рб, я %s", "coming for the rb, i'm %s");
		EN.put("го, я %s, кинь пати", "sure, i'm %s, send pt");
		EN.put("ты чё творишь?!", "wtf are you doing?!");
		EN.put("всё, достал!", "that's it, i've had enough!");
		EN.put("за клан!", "for the clan!");
		EN.put("о, %s. ну держись", "oh look, %s. brace yourself");
		EN.put("кровь за кровь!", "blood for blood!");
		EN.put("опять ты... ну погоди", "you again... just you wait");
		EN.put("ну ты и гад...", "you jerk...");
		EN.put("с дороги", "out of my way");
		EN.put("ссыкло, даже не отвечаешь", "coward, not even fighting back");
		EN.put("изи)", "ez)");
		EN.put("о, опять ты...", "oh, you again...");
		EN.put("%.1fкк", "%.1fkk");
		EN.put("к", "k");
		EN.put("ладно, бывай, хорошо покачались)", "ok, take care, good xp session)");
		EN.put("ты качался на споте «%s»? мне %s-му, стоит тут качаться или лучше мобов послабее?", "have you xped at %s? i'm lvl %s, is it worth staying here or should i find weaker mobs?");
		EN.put("понял, спасибо. попробую тут ещё", "got it, thanks. i'll try here a bit more");
		EN.put("понял, спасибо. буду осторожнее, гляну другое место", "got it, thanks. i'll be careful and check another spot");
		// PhantomPromises: уговор «ещё раз вместе в пати»
		EN.put("хорошо посидели) давай как-нибудь ещё сходим", "good run) let's do it again sometime");
		EN.put("спс за пати) в следующий раз опять вместе?", "ty for the pt) team up again next time?");
		EN.put("норм покачались, зови ещё, я в деле", "nice grind, hit me up again, i'm in");
		EN.put("привет) мы ж собирались ещё вместе покачаться — го?", "hey) we said we'd grind together again, wanna go?");
		EN.put("о, ты тут. помнишь, договаривались ещё сходить? я свободен", "oh, you're on. remember we said we'd go again? i'm free");
		EN.put("кидай пати, если не передумал, я свободен", "send pt if you're still up for it, i'm free");
		EN.put("о, как и договаривались)", "oh nice, just like we said)");
		EN.put("вот это я понимаю, слово держишь)", "now that's keeping your word)");
		EN.put("рад, что снова вместе)", "glad we're teamed up again)");
		EN.put("мы ж договаривались. ну ок", "we had a deal. ok then");
		EN.put("так и не позвал. ну и ладно", "never sent me an invite. fine");
		EN.put("эх, а ведь договаривались...", "meh, and we had a deal...");
		// PhantomNeighbors, PhantomSpotDispute: мобы и споты
		EN.put("эй, это мой моб!", "hey, that's my mob!");
		EN.put("тут занято, соседний спот свободен", "this spot's taken, the next one's free");
		EN.put("это мой спот, иди на соседний", "this is my spot, go to the next one");
		EN.put("слышь, я тут давно стою. поищи другое место", "hey, i've been here a while. find another spot");
		EN.put("этот моб мой", "that mob's mine");
		EN.put("я предупреждал, мобы тут мои", "i warned you, the mobs here are mine");
		EN.put("не успел — твои проблемы", "too slow, your problem");
		EN.put("щас кореша позову, вдвоём быстрее решим", "gonna call a friend, two of us will sort this out");
		EN.put("ладно, зову своих", "ok, calling my guys");
		EN.put("сам напросился, сейчас подойдут", "you asked for it, they're on their way");
		// PhantomNear: зовёт на спот, продаёт с рук
		EN.put("иди к нам: %s", "come join us: %s");
		EN.put("%s, мобы %s-%s", "%s, mobs %s-%s");
		EN.put("продам %s за %s, лавка тут", "selling %s for %s, shop's right here");
		// PhantomRecs: реки
		EN.put("кинул, держи", "done, there you go");
		EN.put("тебе? после всего? нет", "you? after everything? no");
		EN.put("так я ж тебе уже кидал, завтра приходи", "i already gave you one, come back tomorrow");
		EN.put("мне рано, реки с 10 лвла", "i'm too low, recs start at lvl 10");
		EN.put("реки кончились, сорян", "out of recs, sry");
		EN.put("у тебя и так 255, куда больше", "you've already got 255, can't go higher");
		EN.put("подойди, отсюда не достану", "come closer, can't reach you from here");
		// PhantomPk
		EN.put("все на ПК!", "everyone on the PK!");
		EN.put("толпой его, толпой", "get him, all together");
		EN.put("бей ПК!", "kill the PK!");
		EN.put("ПК, ну держись", "PK, you're dead");
		EN.put("ПК %s %s лвл тут, кто рядом — помогите", "PK %s lvl %s here, anyone nearby pls help");
		EN.put("осторожно, ПК %s %s лвл тут бегает", "careful, PK %s lvl %s running around here");
		EN.put("ПК %s режет народ, не ходите сюда", "PK %s is killing ppl, stay away");
		EN.put("кровь за кровь", "blood for blood");
		EN.put("теперь квиты", "now we're even");
		// PhantomDuel
		EN.put("%s, на дуэль выйдешь?", "%s, wanna duel?");
		EN.put("ну вот, без дуэли обошлось", "well, no duel then");
		EN.put("ладно, в другой раз", "ok, another time");
		EN.put(" только моба добью, погоди", " lemme finish this mob first");
		EN.put("мелковат ты ещё для дуэли со мной)", "you're a bit small to duel me)");
		EN.put("ты меня на %s ур. старше, нашёл с кем драться)", "you're %s lvls above me, pick on someone your own size)");
		EN.put("о, давно хотел тебе вломить. давай!", "oh, been wanting to smack you for a while. let's go!");
		EN.put("не сегодня. но я тебя запомнил", "not today. but i'll remember you");
		EN.put("ахах, ну давай) только потом не плачь", "haha ok) just don't cry after");
		EN.put("не, с тобой не буду, мы ж свои)", "nah, not with you, we're friends)");
		EN.put("ну давай, посмотрим кто кого", "ok, let's see who wins");
		EN.put("не, я просто так не дерусь", "nah, i don't fight for no reason");
		EN.put("не до тебя щас, качаюсь", "no time for you now, i'm xping");
		EN.put("гг) приходи ещё", "gg) come again");
		EN.put("гг, неплохо держался", "gg, you held up well");
		EN.put("гг, сильный... в следующий раз отыграюсь", "gg, you're strong... i'll get you next time");
		EN.put("ладно, твоя взяла. гг", "ok, you win. gg");
		EN.put("ничья, ну такое. потом добьём", "a draw, meh. we'll finish it later");
		// PhantomClans: зовут в клан игрока
		EN.put("всем привет) спасибо что взяли. качаюсь сам, на рб зовите", "hi all) thx for the invite. i xp solo, call me for rb");
		EN.put("я глава %s, своих не брошу) хочешь — давай к нам", "i'm the leader of %s, not leaving my guys) come join us if you want");
		EN.put("не, я в %s, своих не бросаю", "nah, i'm in %s, not leaving my guys");
		EN.put("я б пошёл, но у вас мест нет)", "i'd join but you're full)");
		EN.put("в твой клан? после всего? не смеши", "your clan? after all that? don't make me laugh");
		EN.put("не, я соло. кланы не моё", "nah, i'm solo. clans aren't my thing");
		EN.put("всем привет) качаюсь сам, но на рб зовите — приду", "hi all) i xp solo but call me for rb, i'll come");
		EN.put("не, к незнакомым в клан не иду) покачаемся вместе — тогда поговорим", "nah, i don't join strangers) let's xp together first, then we'll talk");
		EN.put("всё, я из клана. с %s в одном клане не буду", "that's it, i'm leaving. not staying in one clan with %s");
		// PhantomHunterClans: кланы пешек
		EN.put("клан %s (%d лвл) набирает народ: кач, рб, без нытья. пиши в пм «возьми в клан»", "clan %s (lvl %d) recruiting: xp, rb, no whining. pm me 'take me in the clan'");
		EN.put("%s ищет людей в клан, клан %d лвл, на рб ходим. кто хочет — в пм", "%s looking for members, clan lvl %d, we do rb. pm if interested");
		EN.put("набор в клан %s! адекватным рады, пишите мне в личку", "clan %s recruiting! chill people welcome, pm me");
		EN.put("в %s есть места) кто без клана — стучите в пм", "%s has open spots) no clan? pm me");
		EN.put("основал клан %s, набираю людей — пишите в пм", "just made clan %s, recruiting, pm me");
		EN.put("у нас новый клан — %s! кто без клана, стучите в личку", "new clan here: %s! no clan? pm me");
		EN.put("всем привет)", "hi all)");
		EN.put("привет, клан! рад к вам", "hi clan! glad to be here");
		EN.put("в клан берёт %s, пиши ему", "clan invites go through %s, pm them");
		EN.put("так ты ж уже у нас)", "you're already in)");
		EN.put("у тебя ж свой клан. выйдешь — пиши", "you already have a clan. leave it and pm me");
		EN.put("у тебя штраф на вступление, как спадёт — пиши", "you've got a join penalty, pm me when it's gone");
		EN.put("тебя? в мой клан? не смеши", "you? in my clan? don't make me laugh");
		EN.put("после того, что ты сделал %s? нет", "after what you did to %s? no");
		EN.put("сорян, мы набрались. может позже", "sry, we're full. maybe later");
		EN.put("не, пока не беру. покачаемся вместе — тогда посмотрим", "nah, not yet. let's xp together first, then we'll see");
		EN.put("хотел кинуть инвайт, а не даёт. попробуем позже", "tried to invite you but it won't let me. let's try later");
		EN.put("погоди минуту, щас с другим инвайтом разберусь", "gimme a min, dealing with another invite");
		EN.put("спасибо, я уже в клане", "thanks, I already have a clan");
		EN.put("%s, добро пожаловать в академию %s!", "%s, welcome to the %s Academy!");
		EN.put("%s, добро пожаловать в клан %s!", "%s, welcome to clan %s!");
		EN.put("%s, передумаешь насчёт %s — пиши", "%s, let me know if you change your mind about joining %s");
		EN.put("конечно, кидаю инвайт — жми да)", "sure, sending invite, hit yes)");
		EN.put("ладно, давай к нам. кинул инвайт", "ok, come join us. invite sent");
		// PhantomClanWars: войны кланов
		EN.put("клан %1$s объявляет войну клану %2$s. встретим — ляжете", "clan %1$s declares war on clan %2$s. we see you, you drop");
		EN.put("%2$s, вы допрыгались. %1$s объявляет вам войну!", "%2$s, you asked for it. %1$s declares war on you!");
		EN.put("война: %1$s против %2$s. сами напросились", "war: %1$s vs %2$s. you had it coming");
		EN.put("%2$s, вы перешли черту. клан %1$s объявляет вам войну", "%2$s, you crossed the line. clan %1$s declares war on you");
		EN.put("%1$s объявляет войну клану %2$s. за наших ответите", "%1$s declares war on clan %2$s. you'll pay for our guys");
		EN.put("%2$s, ждите гостей. %1$s идёт войной", "%2$s, expect company. %1$s is at war with you");
		EN.put("%2$s, войну хотели? %1$s принимает", "%2$s, you wanted war? %1$s accepts");
		EN.put("%1$s отвечает клану %2$s: принято. сами напросились", "%1$s to clan %2$s: war accepted. you asked for it");
		EN.put("%2$s, объявили — получайте. %1$s на войне", "%2$s, you declared it, now deal with it. %1$s is at war");
		EN.put("война с %s. сами полезли, видите их — бейте", "war with %s. they started it, kill on sight");
		EN.put("%s приняли войну. держимся вместе", "%s accepted the war. stick together");
		EN.put("война с %s. видите их — бейте", "war with %s. kill on sight");
		EN.put("%s объявили нам войну. держимся вместе", "%s declared war on us. stick together");
		EN.put("%s объявили нам войну. не прощаем", "%s declared war on us. no mercy");
		EN.put("мир с %s. %s:%s, неплохо", "peace with %s. %s:%s, not bad");
		EN.put("перемирие. %s:%s... в следующий раз отыграемся", "truce. %s:%s... we'll get them next time");
		// PhantomRaid: рейды, очередь за боссом, караул у респа
		EN.put("собираем рейд на %s (%d ур), сбор у %s, через %d мин начинаем — кто с нами?", "raid on %s (lvl %d), meet at %s, starting in %d min, who's in?");
		EN.put("го на РБ %s %d лвл! сбор у %s, стартуем через %d мин", "rb %s lvl %d, let's go! meet at %s, starting in %d min");
		EN.put("рейд на %s (%d), %s, через %d мин бьём, нужны люди", "raid on %s (%d), %s, pulling in %d min, need ppl");
		EN.put("кто на %s %d ур? сбор у %s, %d мин на подход", "anyone for %s lvl %d? meet at %s, %d min to get here");
		EN.put("на %s уже собираются? мы тоже идём, мы следующие", "someone's already gathering for %s? we're coming too, we're next");
		EN.put("вижу сбор на %s, встаём за вами", "i see a pt for %s, we're next in line");
		EN.put("%s один, нас тоже пати, кто первый того и рб", "only one %s and we've got a pt too, first come first served");
		EN.put("%s наш, мы раньше собрались", "%s is ours, we were here first");
		EN.put("э, %s занят, стойте в очереди", "hey, %s is taken, wait your turn");
		EN.put("куда на %s? мы первые, ждите", "going for %s? we're first, wait");
		EN.put("слились? ну теперь наша очередь на %s", "wiped? then it's our turn on %s");
		EN.put("%s свободен, заходим", "%s is free, we're going in");
		EN.put("наш черёд, идём на %s", "our turn, going for %s");
		EN.put("не будем мы ждать, бьём %s", "we're not waiting, hitting %s");
		EN.put("%s общий, кто больше набьёт того и лут", "%s is free for all, top dmg takes the loot");
		EN.put("очередь отменяется, идём на %s", "forget the queue, going for %s");
		EN.put("ну и забирайте %s, расходимся", "fine, take %s, we're out");
		EN.put("увели %s, ладно, следующий наш", "they took %s, ok, next one's ours");
		EN.put("%s ушёл не к нам, расходимся", "lost %s to them, we're out");
		EN.put("легендарный чемпион %s (%d ур) у %s! собираемся, через %d мин бьём", "legendary champion %s (lvl %d) at %s! gather up, pulling in %d min");
		EN.put("суперчемп %s %d лвл, сбор у %s, %d мин на подход — кто с нами?", "super champ %s lvl %d, meet at %s, %d min to get here, who's in?");
		EN.put("на %s (%d) идём пати, он у %s, через %d мин начинаем", "pt going for %s (%d), it's at %s, starting in %d min");
		EN.put("собираем рейд на эпика %s (%d ур)! сбор у %s, ждём живых %d мин — без вас не пойдём", "epic raid on %s (lvl %d)! meet at %s, waiting %d min for real players, not going without you");
		EN.put("го на %s %d лвл, эпик! сбор у %s, %d мин ждём — кто с нами? (.raid)", "%s lvl %d, epic, let's go! meet at %s, waiting %d min, who's in? (.raid)");
		EN.put("эпик %s (%d) у %s, идём большой пати, %d мин на подход — нужен хоть один живой", "epic %s (%d) at %s, going with a big pt, %d min to get here, need at least one real player");
		EN.put("ещё ждём на %s у %s! кто с нами — .raid", "still waiting for %s at %s! wanna join? .raid");
		EN.put("на %s пати собрана, у %s, ждём живого, .raid", "pt for %s is ready at %s, waiting for a real player, .raid");
		EN.put("%s: стоим у %s, без живых не пойдём — .raid", "%s: we're at %s, not going without real players, .raid");
		EN.put("%s лёг! спасибо %s, красавцы", "%s is down! ty %s, nice job");
		EN.put("завалили %s, gg %s", "%s dead, gg %s");
		EN.put("%s готов, всем спасибо: %s", "%s done, ty everyone: %s");
		EN.put("всем", "all");
		EN.put("рейд на %s слился(( в другой раз", "raid on %s wiped(( next time");
		EN.put("%s нас разобрал, расходимся", "%s wrecked us, we're out");
		EN.put("не вывезли %s, позже ещё попробуем", "couldn't handle %s, we'll try again later");
		EN.put("караулим %s (%d ур) у %s, скоро встанет, кто с нами?", "camping %s (lvl %d) at %s, spawning soon, who's in?");
		EN.put("кто на %s %d лвл? мы уже стоим у %s, ждём реса", "anyone for %s lvl %d? we're already at %s, waiting for respawn");
		EN.put("%s (%d) вот-вот реснется, стоим у %s, подходите", "%s (%d) is about to spawn, we're at %s, come over");
		EN.put("сторожим респ %s %d ур у %s, он наш", "camping %s lvl %d spawn at %s, it's ours");
		EN.put("%s встал, бьём!", "%s is up, go!");
		EN.put("вот он, %s! го", "there it is, %s! go");
		EN.put("дождались, %s реснулся, начинаем", "finally, %s spawned, starting");
		EN.put("%s так и не встал, расходимся", "%s never spawned, we're out");
		EN.put("надоело ждать %s, пошли качаться", "tired of waiting for %s, back to xp");
		EN.put("с %s сегодня не судьба, разбегаемся", "no luck with %s today, splitting up");
		EN.put("собираем охоту на Танатоса! он у %s, все 70+ — ко мне, .raid", "hunting Thanatos! he's at %s, everyone 70+ on me, .raid");
		EN.put("Танатос у %s — идём его валить, кто 70+ — .raid, через минуту выходим", "Thanatos is at %s, we're going to kill him, 70+ type .raid, leaving in a minute");
		EN.put("Танатос ушёл, расходимся", "Thanatos is gone, we're out");
		EN.put("Танатос исчез... расходимся", "Thanatos vanished... we're out");
		EN.put("никто не пришёл на %s, расходимся", "nobody showed up for %s, we're out");
		EN.put("без живых %s не потянем, в другой раз", "can't do %s without real players, next time");
		EN.put("расходимся", "we're out");
		EN.put("о, живые подошли! минута — и начинаем", "oh, real players are here! one min and we start");
		EN.put("все в сборе, бафаемся, через минуту го", "everyone's here, buff up, going in a minute");
		EN.put("за мной, валим жнеца!", "follow me, let's kill the reaper!");
		EN.put("все на Танатоса!", "everyone on Thanatos!");
		EN.put("го, бьём %s!", "go, hit %s!");
		EN.put("погнали!", "let's go!");
		EN.put("он сбежал, за ним!", "he ran, after him!");
		EN.put("%s ушёл, за ним!", "%s moved, follow it!");
		EN.put("держу личинку, чтобы няньки королеву не лечили", "holding the larva so the nurses don't heal the queen");
		EN.put("%s лёг, веду я! не расходимся", "%s is down, i'm leading! stay together");
		EN.put("лидер упал — слушаем меня, бьём дальше", "leader's down, listen to me, keep hitting");
		EN.put("%s, велкам, держись за хилом", "%s, welcome, stay behind the healer");
		EN.put("о, %s с нами, норм", "oh, %s is with us, nice");
		// PhantomKamaloka
		EN.put("кама %d, нас %d, кто с нами — .kama join", "kama %d, %d of us, wanna join? .kama join");
		EN.put("собираем камалоку %d, хил есть", "kamaloka %d pt forming, got a healer");
		EN.put("го с нами в каму %d, одному там не вывезти", "come do kama %d with us, can't solo that");
		EN.put("у нас пати в камалоку, пиши .kama join", "we've got a kamaloka pt, type .kama join");
		EN.put("кама с пати — быстро и без смертей, залетай", "kama with a pt is fast and no deaths, hop in");
		EN.put("идём в камалоку (%d ур.), зал полный", "going into kamaloka (lvl %d), pt full");
		EN.put("кама %d пати собрана, погнали", "kama %d pt ready, let's go");
		EN.put("кто в камалоку %d? мы уже идём", "anyone for kamaloka %d? we're going in");
		EN.put("камалока %d закрыта, босс лёг", "kamaloka %d done, boss down");
		EN.put("сходили в камалоку %d, лут норм", "did kamaloka %d, loot's decent");
		EN.put("кама %d всё, завтра снова", "kama %d done, again tomorrow");
		EN.put("слились в камалоке %d, хил лёг первым", "wiped in kamaloka %d, healer died first");
		EN.put("кама %d не зашла, завтра реванш", "kama %d didn't work out, rematch tomorrow");
		EN.put("лёгкая была", "that was easy");
		EN.put("с меня дроп не упал((", "no drop for me((");
		EN.put("гг, норм пати", "gg, nice pt");
		EN.put("не пустили в камалоку, отбой", "couldn't get into kamaloka, calling it off");
		EN.put("%s, велкам в каму", "%s, welcome to kama");
		// PhantomRift
		EN.put("рекрут", "recruit");
		EN.put("солдат", "soldier");
		EN.put("офицер", "officer");
		EN.put("капитан", "captain");
		EN.put("командир", "commander");
		EN.put("герой", "hero");
		EN.put("рифт %s, нас %d, кто с нами — .rift join", "rift %s, %d of us, wanna join? .rift join");
		EN.put("собираем рифт %s, хил есть, залетайте", "rift %s pt forming, got a healer, hop in");
		EN.put("в рифт %s не хватает пары человек, го к нам", "need a couple more for rift %s, come join");
		EN.put("го с нами в рифт, в соло там делать нечего", "come to the rift with us, no point going solo");
		EN.put("у нас хил, в рифте с пати раза в три быстрее", "we've got a healer, rift with a pt is like 3x faster");
		EN.put("рифт %s собираем, пиши .rift join, вместе веселее", "rift %s pt forming, type .rift join, more fun together");
		EN.put("одному в рифт — только фраги жечь. давай к нам", "solo rift just burns your fragments. come with us");
		EN.put("идём в рифт (%s), фрагов хватает", "going into the rift (%s), got enough fragments");
		EN.put("рифт %s пати собрана, погнали", "rift %s pt ready, let's go");
		EN.put("кто в рифт %s? мы уже идём", "anyone for rift %s? we're going in");
		EN.put("вышли из рифта, норм сходили", "out of the rift, good run");
		EN.put("рифт всё, лут поделили", "rift done, loot split");
		EN.put("рифт кончился, кто-то лёг, но вынесли", "rift's over, someone died but we made it");
		EN.put("не пустили в рифт, отбой", "couldn't get into the rift, calling it off");
		EN.put("слились в рифте, лидер лёг", "wiped in the rift, leader died");
		EN.put("%s, велкам в рифт", "%s, welcome to the rift");
		// PhantomThanatos: предчувствие жертвы и тревога свидетеля
		EN.put("По спине пробежал холодок. Кто-то смотрит на тебя.", "A chill runs down your spine. Someone is watching you.");
		EN.put("Тишина вокруг стала слишком густой. Кто-то идёт за тобой.", "The silence around you has grown too thick. Someone is following you.");
		EN.put("Ты слышишь тяжёлые шаги. Они не похожи на шаги монстра.", "You hear heavy footsteps. They do not sound like a monster's.");
		EN.put("Воздух пахнет железом. Беги.", "The air smells of iron. Run.");
		EN.put("ТАНАТОС у %s!!! бегите", "THANATOS at %s!!! run");
		EN.put("жнец у %s, валите оттуда!", "reaper at %s, get out of there!");
		EN.put("Танатос на %s, я сваливаю, кто может — тоже", "Thanatos at %s, i'm out, run if you can");
		EN.put("осторожно, Танатос бегает у %s", "careful, Thanatos is roaming near %s");
		// PhantomPartyMatching, PhantomCraft: комнаты, приветствия, названия мастерских (до 29 знаков)
		EN.put("кач %d-%d, нужен хил", "xp %d-%d, need healer");
		EN.put("пати %d-%d, го к нам", "pt %d-%d, join us");
		EN.put("кач %d-%d, бафер есть", "xp %d-%d, have buffer");
		EN.put("%s, велкам", "%s, welcome");
		EN.put("о, живой) %s, держись рядом", "oh, a real one) %s, stay close");
		EN.put("%s с нами, погнали", "%s is with us, let's go");
		EN.put("Крафт, ресы ваши", "Crafting, bring mats");
		EN.put("Крафчу недорого", "Cheap crafting");
		EN.put("Крафт шмота и шотов", "Gear & shots craft");
		EN.put("Мастерская, заходи", "Workshop, come in");
		// Летопись мира (PhantomNews): кланы
		EN.put("%s (пешка, %s) основал%s клан «%s»", "%1$s (pawn, %2$s) founded clan %4$s");
		EN.put("Клан пешек «%s» — %s-й уровень", "Pawn clan %s reached level %s");
		EN.put("Клан пешек «%s» распался: %s", "Pawn clan %s fell apart: %s");
		EN.put("в нём так никто и не остался", "nobody ever stayed in it");
		EN.put("%s ушла из клана пешек «%s» в клан «%s» к %s", "%s left pawn clan %s for clan %s to join %s");
		EN.put("%s ушёл из клана пешек «%s» в клан «%s» к %s", "%s left pawn clan %s for clan %s to join %s");
		EN.put("%s окончил академию клана «%s» и остался в клане", "%s graduated from the academy of clan %s and stayed in the clan");
		EN.put("Клан пешек «%s» открыл %s «%s»", "Pawn clan %s opened %s %s");
		EN.put("академию", "the academy");
		EN.put("гвардию", "the royal guard");
		EN.put("рыцарский орден", "the order of knights");
		EN.put("Клан «%s» принял войну клана игрока «%s»", "Clan %s accepted the war declared by player clan %s");
		EN.put("Клан «%s» объявил войну клану игрока «%s»", "Clan %s declared war on player clan %s");
		EN.put("Клан «%s» объявил войну клану «%s»", "Clan %s declared war on clan %s");
		EN.put("Война кланов «%s» и «%s»", "The war between clans %s and %s");
		EN.put("Война клана «%s» с кланом игрока «%s»", "The war between clan %s and player clan %s");
		EN.put("%s окончена: %s", "%s is over: %s");
		EN.put("ничья, %s:%s", "a draw, %s:%s");
		EN.put("победил «%s», %s:%s", "%s won, %s:%s");
		EN.put("войны кланов выключены", "clan wars are switched off");
		EN.put("войны с кланами игроков выключены", "wars with player clans are switched off");
		EN.put("клан «%s» сдался", "clan %s surrendered");
		EN.put("клан «%s» вышел из войны", "clan %s left the war");
		EN.put("Война кланов «%s» и «%s» окончена: клана «%s» больше нет", "The war between clans %s and %s is over: clan %s is gone");
		// PhantomClanHall (phantoms/<хроника>/java): кланхоллы кланов пешек
		EN.put("Клан пешек «%s» получил кланхолл %s", "Pawn clan %s acquired clan hall %s");
		EN.put("Клан пешек «%s» потерял кланхолл %s: нечем платить", "Pawn clan %s lost clan hall %s: could not pay the fee");
		EN.put("Клан пешек «%s» поставил на кланхолл %s", "Pawn clan %s placed a bid on clan hall %s");
		// Летопись мира: ПК, дуэли, проклятое оружие
		EN.put("%s подобрал проклятое оружие", "%s picked up a cursed weapon");
		EN.put("Кровь за кровь: %1$s (пешка, %2$s) отомстил%3$s игроку %4$s (%5$s)", "Blood for blood: %1$s (pawn, %2$s) took revenge on player %4$s (%5$s)");
		EN.put("Кровь за кровь: %1$s (пешка, %2$s) отомстил%3$s игроку %4$s (%5$s) — и стал%3$s ПК", "Blood for blood: %1$s (pawn, %2$s) took revenge on player %4$s (%5$s) and went PK");
		EN.put("ПК %s (%s) получил по заслугам: пешка %s (%s)", "PK %s (%s) got what was coming: killed by pawn %s (%s)");
		EN.put("ПК %s (%s) получил по заслугам: игрок %s (%s)", "PK %s (%s) got what was coming: killed by player %s (%s)");
		EN.put("Дуэль: %s победил%s %s", "Duel: %1$s beat %3$s");
		EN.put("игрок ", "player ");
		EN.put("игрока ", "player ");
		EN.put(" (пешка, ", " (pawn, ");
		// Летопись мира: рейды и Танатос
		EN.put("Пешки %s (%s) собирают охоту на Танатоса", "%s's pawn party (%s) is gathering to hunt Thanatos");
		EN.put("Пешки %s (%s) собирают рейд на эпика %s (%s ур.) у %s и ждут живых", "%s's pawn party (%s) is gathering an epic raid on %s (lvl %s) at %s and waiting for real players");
		EN.put("Рейд пешек %s на эпика %s не удался: у босса %s%% HP", "%s's pawn raid on epic %s failed: the boss has %s%% HP");
		EN.put(", он измотан и %s мин не восстановится", ", it is exhausted and will not recover for %s min");
		EN.put("Охота на Танатоса не удалась", "The hunt for Thanatos failed");
		EN.put(": он ушёл живым", ": he got away alive");
		EN.put("Пешки %s (%s) караулят респ РБ %s (%s ур.) у %s", "%s's pawn party (%s) is camping the respawn of raid boss %s (lvl %s) at %s");
		EN.put("Пешки %s и %s не поделили РБ %s (%s ур.) у %s", "Pawn parties of %s and %s are fighting over raid boss %s (lvl %s) at %s");
		EN.put("Пешки %s отбили РБ %s (%s ур.) у пешек %s", "%s's pawn party took raid boss %s (lvl %s) from %s's pawns");
		EN.put("Танатос забрал пешку %s (%s)", "Thanatos took pawn %s (%s)");
		EN.put("Танатос забрал игрока %s (%s)", "Thanatos took player %s (%s)");
		EN.put(": его убил пешка %s (%s)", ": slain by pawn %s (%s)");
		EN.put(": его убил игрок %s (%s)", ": slain by player %s (%s)");
		EN.put("Танатос пал%s. Сутки его не будет", "Thanatos has fallen%s. He will be gone for a day");
		// Летопись мира: Семь печатей
		EN.put("Семь печатей, цикл %s: неделя соревнования — жрецы Рассвета и Заката набирают сторонников, в городах сдают печатные камни", "Seven Signs, cycle %s: competition week. The Priests of Dawn and Dusk are gathering supporters, seal stones are being turned in at the towns");
		EN.put("Семь печатей, цикл ", "Seven Signs, cycle ");
		EN.put("ничья — печатей никто не сдал, Маммон не придёт", "a draw: nobody turned in any seal stones, Mammon will not come");
		EN.put("победил ", "winner: ");
		EN.put("; Печать Алчности — ", "; Seal of Avarice: ");
		EN.put(", Гнозиса — ", ", Gnosis: ");
		EN.put(", Раздора — ", ", Strife: ");
		EN.put(". Маммон: купец ", ". Mammon: the merchant ");
		EN.put(", кузнец ", ", the blacksmith ");
		EN.put("придёт", "will come");
		EN.put("не придёт", "will not come");
		EN.put("ничья", "no one");
		EN.put("Рассвет", "Dawn");
		EN.put("Закат", "Dusk");
		// Эпилог: чат и системные сообщения (заготовки patches/epilogue/0512 и 0513 вместо строк ядра)
		EN.put("а?", "huh?");
		EN.put("в смысле?", "what do you mean?");
		EN.put("ты про что?", "what are you on about?");
		EN.put("погоди, это о чём?", "wait, what's this about?");
		EN.put("ок", "ok");
		EN.put("го на кач", "let's go grind");
		EN.put("го за мной", "follow me");
		EN.put("встал, щас гляну где", "up, let me see where i am");
		EN.put("на твт записался, кто ещё?", "signed up for TvT, who else?");
		EN.put("кто на твт? я уже записался", "who's in for TvT? i'm signed up already");
		EN.put("всем привет) рад вступить, на совместные дела зовите", "hi all) glad to join, call me for group stuff");
	}

	private PhantomSpeech()
	{
	}

	/**
	 * @param ru заготовка, склеенная у вызывающего: {@code %s} — имя или название
	 * @param en она же по-английски, подстановки те же
	 */
	private static void built(String ru, String en)
	{
		final StringBuilder regex = new StringBuilder();
		final String[] parts = ru.split("%s", -1);
		for (int i = 0; i < parts.length; i++)
		{
			regex.append(i == 0 ? "" : "(.+)").append(Pattern.quote(parts[i]));
		}
		BUILT.put(Pattern.compile(regex.toString(), Pattern.DOTALL), en);
	}

	/**
	 * @return язык мира — английский
	 */
	public static boolean en()
	{
		return "en".equals(L2HubWorldConfig.LANGUAGE);
	}

	/**
	 * @param text готовая реплика, строка набора или летописи по-русски; {@code null} — промолчать
	 * @return она же на языке мира; не из таблицы (ответ мозгов, имя) — как есть
	 */
	public static String line(String text)
	{
		if ((text == null) || !en())
		{
			return text;
		}
		final String exact = EN.get(text);
		if (exact != null)
		{
			return exact;
		}
		for (Map.Entry<Pattern, String> entry : BUILT.entrySet())
		{
			final Matcher matcher = entry.getKey().matcher(text);
			if (matcher.matches())
			{
				final Object[] args = new Object[matcher.groupCount()];
				for (int i = 0; i < args.length; i++)
				{
					args[i] = matcher.group(i + 1);
				}
				return String.format(entry.getValue(), args);
			}
		}
		return text;
	}

	/**
	 * Строка с подстановками на языке мира: по-русски выходит то же, что склейкой.
	 * @param text образец по-русски, как в таблице
	 * @param args что подставить
	 * @return готовая строка
	 */
	public static String format(String text, Object... args)
	{
		return String.format(line(text), args);
	}
}
