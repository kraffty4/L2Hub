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
		EN.put("давай, я за. зови как соберёшься", "sure, i'm in. hit me up when you're ready");
		EN.put("ок, сходим ещё)", "ok, let's go again sometime)");
		EN.put("договорились, кинешь пати", "deal, just send pt");
		EN.put("привет) мы ж собирались ещё вместе покачаться — го?", "hey) we said we'd grind together again, wanna go?");
		EN.put("о, ты тут. помнишь, договаривались ещё сходить? я свободен", "oh, you're on. remember we said we'd go again? i'm free");
		EN.put("кидай пати, если не передумал, я свободен", "send pt if you're still up for it, i'm free");
		EN.put("о, как и договаривались)", "oh nice, just like we said)");
		EN.put("вот это я понимаю, слово держишь)", "now that's keeping your word)");
		EN.put("рад, что снова вместе)", "glad we're teamed up again)");
		EN.put("мы ж договаривались. ну ок", "we had a deal. ok then");
		EN.put("так и не позвал. ну и ладно", "never sent me an invite. fine");
		EN.put("эх, а ведь договаривались...", "meh, and we had a deal...");
		// PhantomClanTrials: испытания клана
		EN.put("возьму, но сперва испытание: завали рб своего уровня, и чтоб не стоял в сторонке", "I'll take you, but trial first: down a raid boss of your level, and no standing on the side");
		EN.put("возьму, но сперва испытание: вытащи наших в бою хилом, раз %s", "I'll take you, but trial first: save people in fights with your heals, %s times or so");
		EN.put("возьму, но сперва испытание: набей сам %s мобов своего уровня", "I'll take you, but trial first: kill %s mobs of your level on your own");
		EN.put("возьму, но сперва испытание: наторгуй на %s аден, товары бери разные", "I'll take you, but trial first: trade for %s adena, different goods");
		EN.put("возьму, но сперва испытание: походи с нашими в пати, мобов %s набейте", "I'll take you, but trial first: party with our people and kill %s mobs together");
		EN.put("рано ещё. передохни, потом дам новое испытание", "too early. rest a bit, then I'll give you a new trial");
		EN.put("по испытанию у тебя %s из %s", "your trial is at %s of %s");
		EN.put("сначала испытание. у тебя пока %s из %s", "trial first. you're at %s of %s so far");
		EN.put("ты ж у «%s» испытание проходишь. закончи или отмени, потом приходи", "you're on a trial for \"%s\". finish or cancel it, then come");
		EN.put("вижу, ты уже в другом клане. тогда без нас", "I see you're in another clan already. never mind then");
		EN.put("время вышло, не успел ты. потом дам ещё попытку", "time's up, you didn't make it. I'll give you another try later");
		EN.put("всё, испытание снято. с моими ты теперь враг", "the trial is off. you're an enemy of my people now");
		EN.put("добро пожаловать, заслужил)", "welcome, you earned it)");
		EN.put("испытание закрыто. хочешь ещё раз — просись у главы", "the trial is closed. want another go? ask the leader");
		EN.put("испытание ты прошёл, вступай", "you passed the trial, join us");
		EN.put("испытание ты прошёл, но мест сейчас нет. место появится — позову", "you passed the trial, but we have no room now. I'll call you when we do");
		EN.put("красава, испытание прошёл. кидаю инвайт", "nice, you passed the trial. sending an invite");
		EN.put("место отдали, ты так и не вступил", "we gave your place away, you never joined");
		EN.put("ок, испытание отменили. надумаешь — пиши", "ok, the trial is cancelled. write if you change your mind");

		// PhantomSorties: клановые вылазки
		EN.put("%s в беде, идём на %s", "%s is in trouble, we're going to %s");
		EN.put("%s видели на %s, можно туда", "%s was seen at %s, we can go there");
		EN.put("за %s ответят. идём на %s", "they'll pay for %s. we're going to %s");
		EN.put("меня %s убил, это на %s", "%s killed me, it's at %s");
		EN.put("на меня %s напал! я на %s", "%s attacked me! I'm at %s");
		EN.put("по словам %s, враги на %s. идём туда", "%s says the enemy is at %s. let's go there");
		EN.put("всё, хватит с них. возвращаемся", "ok, they've had enough. heading back");
		EN.put("их больше, отходим", "too many of them, falling back");
		EN.put("лечу, держись", "on my way, hold on");
		EN.put("ща буду", "be right there");
		EN.put("наши все не твоего уровня, толку не будет", "none of ours are near your level, we'd be no use");
		EN.put("никого не нашли, расходимся", "found nobody, let's split up");
		EN.put("перемирие, отбой", "it's a truce, stand down");
		EN.put("сейчас все заняты, попробуй чуть позже", "everyone's busy now, try a bit later");
		EN.put("у тебя в пати места нет или лидер не ты", "your party is full or you're not its leader");

		// PhantomHeroDream: Олимпиада, реванш и геройство
		EN.put("вот и реванш! теперь квиты", "there's my rematch! we're even now");
		EN.put("ну наконец-то, должок вернул)", "finally, debt repaid)");
		EN.put("а я говорил, что ещё встретимся", "told you we'd meet again");
		EN.put("запомнил тебя. ещё встретимся на оли", "i'll remember you. see you at oly again");
		EN.put("ладно, твоя взяла. жди реванша", "ok, you got me. expect a rematch");
		EN.put("неплохо. в следующий раз будет иначе", "not bad. next time will be different");
		EN.put("опять ты... всё равно дожму", "you again... i'll get you anyway");
		EN.put("второй раз подряд. ну ничего, готовлюсь", "again. never mind, i'm preparing");
		EN.put("да что ж такое, снова ты", "oh come on, you again");
		EN.put("Я ГЕРОЙ! шёл к этому не один сезон", "I'M A HERO! been working for this for a while");
		EN.put("геройство моё! спасибо всем, кто дрался", "hero status is mine! thanks to everyone who fought");
		EN.put("ну всё, мечта сбылась, я герой)", "that's it, dream came true, i'm a hero)");
		// PhantomPact: качаемся только вместе
		EN.put("договорились, без тебя вперёд не убегу)", "deal, i won't run ahead without you)");
		EN.put("ок, жду тебя. вместе веселее", "ok, i'll wait for you. more fun together");
		EN.put("замётано, качаемся вместе", "deal, we level together");
		EN.put("о, дождался) погнали", "finally you're here) let's go");
		EN.put("наконец-то, а то я тут на месте топчусь)", "at last, i've been stuck in place here)");
		EN.put("ну что, поехали дальше вместе", "alright, let's keep going together");
		EN.put("не могу, я уже с другим человеком договорился вместе качаться", "can't, i already agreed to level with someone else");
		EN.put("сорян, я уже жду другого друга", "sorry, i'm already waiting for another friend");
		EN.put("не, давай без этого", "nah, let's not");
		EN.put("после того что было? не", "after what happened? no");
		EN.put("ок, тогда качаюсь как обычно", "ok, back to my usual pace then");
		// PhantomPersons: второй герой того же человека
		EN.put("это я, %1$s, зашёл на %2$s", "it's me, %1$s, i'm on my %2$s");
		EN.put("это я, %1$s, зашла на %2$s", "it's me, %1$s, i'm on my %2$s");
		EN.put("о, привет. это %1$s, я сейчас на %2$s)", "oh, hi. it's %1$s, i'm on my %2$s now)");
		EN.put("хила", "healer");
		EN.put("баффера", "buffer");
		EN.put("гнома", "dwarf");
		EN.put("танка", "tank");
		EN.put("всё, я тут. это %1$s", "ok i'm here. it's %1$s");
		EN.put("перезашёл, это %1$s. зови", "relogged, it's %1$s. invite me");
		EN.put("перезашла, это %1$s. зови", "relogged, it's %1$s. invite me");
		EN.put("ок, ща перезайду, пара минут", "ok, relogging, give me a couple of min");
		EN.put("ща, дай пару минут", "sec, give me a couple of min");
		EN.put("ок, доделаю тут и перезайду", "ok, i'll finish up here and relog");
		EN.put("ща закончу и перезайду", "let me wrap this up and i'll relog");
		EN.put("не могу, я тут с человеком договорился", "can't, i've made plans with someone on this char");
		EN.put("сорян, меня тут ждут этим персом", "sorry, someone's counting on me on this char");
		EN.put("понял, дальше сам по себе. зови если что", "got it, i'm on my own then. call me if anything");
		// PhantomBounty: награда за голову ПК
		EN.put("скидываюсь на голову %s, кто ещё с ним сталкивался?", "chipping in on %s's head, who else has run into them?");
		EN.put("%s меня положил. скинулся на награду, присоединяйтесь", "%s dropped me. put some adena on the bounty, join in");
		EN.put("за голову %s теперь платят, я добавил", "there's a price on %s's head now, i added mine");
		EN.put("за %s дают награду. поехали заберём", "there's a bounty on %s. let's go get it");
		EN.put("голова %s сама себя не принесёт, выдвигаемся", "%s's head won't bring itself in, moving out");
		EN.put("видели %s? за него платят, я пошёл", "seen %s? they pay for that one, i'm off");
		EN.put("собираю ресы на %s, плачу по заказу", "gathering mats for %s, paying per order");
		EN.put("заказал %s у гнома. у кого есть ресы — сдавайте, заплатят", "ordered %s from a dwarf. got mats? hand them in, it pays");
		EN.put("кому ресы некуда девать? идёт сборка на %s", "mats lying around? we are putting together %s");
		EN.put("Мастер %s сделал на заказ %s для %s", "Crafter %s made %s to order for %s");
		EN.put("Награда за голову ПК %s — %s аден — достаётся: %s", "The bounty on PK %s, %s adena, goes to %s");
		EN.put("За голову ПК %s назначена награда: начал %s, %s аден", "There is a bounty on PK %s now: started by %s with %s adena");
		// PhantomConsta: постоянная пати
		EN.put("взяли тебя, место твоё. по вечерам вместе", "you're in, the spot is yours. evenings together");
		EN.put("ок, ты с нами. время смотри в .consta", "ok, you're with us. check the time in .consta");
		EN.put("добро пожаловать в консту)", "welcome to the cp)");
		EN.put("давай на пробу: сходишь вечер с нами, а там решим", "let's do a trial: one evening with us, then we decide");
		EN.put("ок, приходи на сбор, посмотрим как пойдёт", "ok, come to the next gathering, we'll see how it goes");
		EN.put("не, после того что было не возьмём", "nah, not after what happened");
		EN.put("в консту? с тобой? не", "in our cp? you? nope");
		EN.put("скоро сбор консты, ты с нами?", "cp gathers soon, you in?");
		EN.put("сегодня собираемся, не теряйся)", "we're gathering tonight, don't vanish)");
		EN.put("через полчаса сбор, место твоё ждёт", "gathering in half an hour, your spot is waiting");
		EN.put("мы собрались, кидаю пати", "we're all here, sending pt");
		EN.put("конста в сборе, лови инвайт", "cp is up, catch the inv");
		EN.put("го к нам, твоё место свободно", "come join us, your spot is free");
		EN.put("о, вернулся) место твоё никто не занял", "oh, you're back) nobody took your spot");
		EN.put("наконец-то, без тебя не то", "finally, it's not the same without you");
		EN.put("с возвращением, всё как раньше", "welcome back, just like before");
		EN.put("тебя долго не было, место пришлось отдать. захочешь назад — просись", "you were gone for long, we had to give your spot away. ask again if you want back in");
		EN.put("мы взяли другого, ты совсем пропал. без обид", "we took someone else, you totally vanished. no hard feelings");
		EN.put("жаль. если что, просись обратно", "too bad. ask again if you change your mind");
		EN.put("понял, удачи. с тобой было норм", "got it, gl. it was good with you");
		EN.put("слушай, мы с тобой часто ходим. давай к нам в консту, пиши .consta", "hey, we party a lot. join our cp, type .consta");
		EN.put("у нас в консте есть место, .consta — и ты с нами", "we have a spot in our cp, .consta and you're in");
		EN.put("свой подошёл, спс что подменил", "our guy is here, ty for filling in");
		EN.put("спс за помощь, наш вернулся", "ty for the help, our guy is back");
		EN.put("есть! цель взяли, ставим новую", "yes! goal done, setting a new one");
		EN.put("красавцы, дошли все. дальше больше", "gj everyone, we all made it. onwards");
		EN.put("собрали консту, играем по вечерам. кто хочет к нам — .consta", "we've got a cp, playing in the evenings. wanna join? .consta");
		// PhantomFishing: вечер у воды
		EN.put("о, компания) садись, тут тихо", "oh, company) have a seat, it's quiet here");
		EN.put("падай рядом, клюёт вроде", "sit down, they seem to be biting");
		EN.put("тсс, рыбу не пугай)", "shh, don't scare the fish)");
		EN.put("тоже надоело мобов бить? посиди, поболтаем", "tired of mobs too? sit down, let's chat");
		EN.put("есть! ещё одна)", "got it! another one)");
		EN.put("во, пошло дело", "now we're talking");
		EN.put("неплохая попалась", "not a bad catch");
		EN.put("мелочь, но в хозяйстве пригодится", "small one, but i'll take it");
		EN.put("это что за хрень я вытащил?!", "what the hell did i just pull out?!");
		EN.put("ой, это не рыба...", "uh, that's not a fish...");
		EN.put("так, отложим удочку", "ok, rod down for now");
		// PhantomQuestTogether: квест вдвоём
		EN.put("го) сначала к Клейну у Зала Пламени, потом к Хильде в Годдард", "let's go) Klein at the Hall of Flames first, then Hilda in Goddard");
		EN.put("давай, я в деле. берём у Клейна и к Хильде в Годдард", "sure, i'm in. grab it from Klein, then Hilda in Goddard");
		EN.put("слушай, мне на Into the Flame надо, го вместе?", "hey, i need to do Into the Flame, wanna go together?");
		EN.put("не хочешь на квест сходить? Into the Flame, вдвоём быстрее", "wanna do a quest? Into the Flame, faster with two");
		EN.put("туда с 60-го берут, рано ещё", "it's 60+, too early");
		EN.put("не, на этот квест нужен 60-й", "nah, that quest needs lvl 60");
		EN.put("сорян, я с незнакомыми на квесты не хожу. покачаемся вместе, там видно будет", "sorry, i don't quest with strangers. let's xp together first, then we'll see");
		EN.put("давай сначала просто в пати походим, а там и на квест", "let's just party up a bit first, quests later");
		EN.put("не, с тобой не пойду", "nah, not going with you");
		EN.put("после того что было? сам иди", "after what happened? go yourself");
		EN.put("не могу щас, давай потом", "can't right now, later");
		EN.put("я сегодня уже находился по квестам, в другой раз", "done enough quests for today, some other time");
		EN.put("у меня руды уже хватает, добивай ты, а то тебе не падает", "i have enough ore, you take the last hit or you won't get any");
		EN.put("я набрал. последний удар теперь твой", "i'm full. last hits are yours now");
		EN.put("у тебя уже полный набор, дай мне добивать, а то мне не падает", "you're full already, let me take the last hits or i won't get any");
		EN.put("мне ещё руда нужна, последний удар за мной ок?", "i still need ore, last hit is mine ok?");
		EN.put("всё, у обоих полный набор, погнали к Хильде", "ok we're both full, let's go to Hilda");
		EN.put("набрали) теперь к Хильде в Годдард", "got it all) now Hilda in Goddard");
		EN.put("я у NPC не отметился, сбегаю и вернусь", "i skipped the npc, gonna run there and come back");
		EN.put("ща, я быстро до NPC и назад", "sec, quick trip to the npc and back");
		EN.put("всё, сдал) спасибо за компанию", "done, turned it in) thanks for the company");
		EN.put("готово, камень у меня. вдвоём и правда быстрее", "done, got the stone. it really is faster with two");
		EN.put("ну ладно, передумал так передумал", "alright, no worries");
		EN.put("ок, тогда без квеста", "ok, no quest then");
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
		// Ссоры и соперники (PhantomQuarrels, PhantomRivals)
		EN.put("это всё в счёт той истории, не покупаю. тут на %s, а с тебя %s, сдачи не дам. точно отдаёшь?", "this all goes toward that business, I'm not buying. it's worth %s and you owe %s, no change given. sure?");
		EN.put("это в счёт той истории, хватит. жми ок, и мир", "this goes toward that business, it's enough. hit ok and we have peace");
		EN.put("это в счёт той истории, тяну на %s. останется ещё %s", "this goes toward that business, I count it as %s. %s more to go");
		EN.put("если точно отдаёшь, кинь обмен ещё раз и подожди, пока я гляну", "if you really mean it, open the trade again and wait till I take a look");
		EN.put("ладно, проехали", "fine, let's drop it");
		EN.put("ок, мир. но больше так не надо", "ok, peace. just don't do it again");
		EN.put("забыли. бывает", "forget it. it happens");
		EN.put("вот это разговор. в расчёте, зла не держу", "now we're talking. we're even, no hard feelings");
		EN.put("принято, забыли", "accepted, all forgotten");
		EN.put("ради тебя, ладно. зла больше не держу", "fine, for you. no hard feelings");
		EN.put("ну раз ты просишь... проехали", "well, since it's you asking... let it go");
		EN.put("%s, давай мириться, хватит дуться", "%s, let's make peace, enough sulking");
		EN.put("%s, извини за тот раз, без обид?", "%s, sorry about that time, no hard feelings?");
		EN.put("%s, держи адену за тот раз, и мир", "%s, take some adena for that time, and peace");
		EN.put("%s, вот тебе за тот раз. в расчёте?", "%s, this is for that time. are we even?");
		EN.put("не, после той истории с дропом я с тобой пока не хожу", "nah, after that drop business I'm not grouping with you for now");
		EN.put("пойду, только если лут по очереди. поставь в пати и зови", "I'll come only if loot is by turn. set it for the party and invite me");
		EN.put("ты", "you");
		EN.put("с тебя %s адены или вещами на столько же. кидай обмен, и забыли", "you owe me %s adena, or items worth that much. open a trade and we're good");
		EN.put("не тебе меня учить", "you're not the one to lecture me");
		EN.put("ок, с %s помирились", "ok, %s and I made peace");
		EN.put("да я пробовал, %s ни в какую", "I tried, %s won't have it");
		EN.put("не сейчас, дай остыть", "not now, let me cool down");
		EN.put("за такое словами не отделаться. %s адены через обмен, тогда поговорим", "words won't fix that. %s adena in a trade, then we'll talk");
		EN.put("это уже не первый раз, словам не верю. %s адены, и мир", "this isn't the first time, words won't do. %s adena and we have peace");
		EN.put("не верю я в эти извинения. потом поговорим", "I don't buy that apology. we'll talk later");
		EN.put("этого мало, ещё %s, и забыли", "that's not enough, %s more and it's forgotten");
		EN.put("мы с тобой не так близко знакомы, чтобы за других просить", "we're not close enough for you to ask on someone's behalf");
		EN.put("Помирились: %s и %s", "%s and %s have made peace");
		EN.put("ладно, мне хватит на сегодня. спасибо, что по-честному", "ok, that's enough for me today. thanks for keeping it fair");
		EN.put("дроп", "the drop");
		EN.put(", и не в первый раз", ", and not for the first time");
		EN.put("только что", "just now");
		EN.put("%s ч назад", "%sh ago");
		EN.put("%s дн. назад", "%sd ago");
		EN.put("%1$s меня убил%2$s", "%1$s killed me");
		EN.put("%1$s кинул%2$s меня в обмене", "%1$s scammed me in a trade");
		EN.put("%1$s забрал%2$s %3$s, а вещь была нужна мне", "%1$s took %3$s, and I needed it");
		EN.put("%1$s на меня напал%2$s", "%1$s attacked me");
		EN.put("%1$s отжал%2$s у меня моба %3$s", "%1$s stole my mob %3$s");
		EN.put("%1$s меня послал%2$s", "%1$s told me to get lost");
		EN.put("%1$s обещал%2$s позвать в пати и не позвал%2$s", "%1$s promised to invite me and never did");
		EN.put("это была честная драка, кто слабее, тот и лежит", "it was a fair fight, the weaker one lies down");
		EN.put("в окне обмена всё было видно, надо было смотреть", "it was all there in the trade window, should have looked");
		EN.put("%3$s игра сама отдала мне, я тут при чём?", "the game gave me %3$s, how is that on me?");
		EN.put("мне показалось, что лезут на меня", "I thought I was being attacked");
		EN.put("моб %3$s был ничей, на нём не написано", "that mob %3$s was nobody's, no name on it");
		EN.put("нечего было лезть с предъявами", "shouldn't have come at me with claims");
		EN.put("дела были, не до пати", "I was busy, no time for a party");
		EN.put("%1$s, счёт %2$s, догоняй)", "%1$s, it's %2$s, catch up)");
		EN.put("о, %1$s. %2$s в мою пользу, не забыл?", "oh, %1$s. %2$s in my favor, remember?");
		EN.put("%1$s, опять за мной по пятам? %2$s", "%1$s, on my heels again? %2$s");
		EN.put("%1$s, рано радуешься, %2$s ещё отыграю", "%1$s, don't celebrate yet, I'll win back that %2$s");
		EN.put("о, %1$s. пока %2$s, но это пока", "oh, %1$s. %2$s for now, but only for now");
		EN.put("%1$s, реванш за мной, счёт помню: %2$s", "%1$s, I want a rematch, I remember the score: %2$s");
		EN.put("о, %1$s, опять ты) ну что, кто кого?", "oh, %1$s, you again) so, who wins this time?");
		EN.put("%1$s, %2$s. кто следующий ошибётся?", "%1$s, %2$s. who slips next?");
		EN.put("%1$s, ноздря в ноздрю идём)", "%1$s, neck and neck)");
		EN.put("ага, посмотрим ещё)", "yeah, we'll see)");
		EN.put("мечтай)", "dream on)");
		EN.put("увидимся у следующего уровня", "see you at the next level");
		EN.put("Соперники: %s и %s, кто кого", "Rivals: %s and %s, who beats whom");
		EN.put("%s и %s больше не соперники: уважают друг друга, счёт %s", "%s and %s are no longer rivals but respect each other, score %s");
		EN.put("Соперничество %s и %s дошло до вражды", "The rivalry of %s and %s turned into a feud");
		// Поручения напарнику (PhantomErrands).
		EN.put("%s шт. ты не унесёшь: места по весу на %s.", "You can't carry %s of them: by weight you have room for %s.");
		EN.put("Не знаю, у кого такое купить. Расходники и материалы у торговцев возьму, а остальное лучше сам.", "I don't know who sells that. I can get supplies and materials from merchants, the rest is better bought yourself.");
		EN.put("Я с прошлым поручением ещё не закончил. «Отмена» — и вернусь.", "I'm not done with the last errand yet. Say \"cancel\" and I'll come back.");
		EN.put("Сначала возьми меня в пати.", "Take me into the party first.");
		EN.put("Отсюда не уйти. Выйдем — сгоняю.", "Can't leave from here. Once we're out, I'll go.");
		EN.put("%s — сколько штук брать?", "%s: how many should I get?");
		EN.put("%s сейчас по %s. Дороже скольки за штуку не брать?", "%s goes for %s now. What's the most you'd pay for one?");
		EN.put("Столько аден ни у кого нет.", "Nobody has that much adena.");
		EN.put("На это нужно %s аден, а у тебя столько нет.", "That takes %s adena and you don't have it.");
		EN.put("По %s не отдают, тут %s. Брать?", "They won't sell at %s, it's %s here. Should I buy?");
		EN.put("Ладно, никуда не еду.", "Okay, not going anywhere.");
		EN.put("Поздно, уже купил: %s, %s шт. за %s. Несу, сдачи %s.", "Too late, already bought: %s, %s pcs for %s. On my way, %s change.");
		EN.put("Понял, сворачиваюсь.", "Got it, wrapping up.");
		EN.put("Понял, отбой. Ничего не потратил, возвращаю все %s.", "Got it, calling it off. Spent nothing, bringing back all %s.");
		EN.put("Стою у прилавка: %s тут по %s, а ты говорил до %s. Брать?", "I'm at the counter: %s costs %s here and you said up to %s. Should I buy?");
		EN.put("Купил: %s, %s шт. за %s. Сдачи %s, возвращаюсь.", "Bought: %s, %s pcs for %s. %s change, heading back.");
		EN.put("Ничего не купил, возвращаюсь с деньгами: %s.", "Bought nothing, heading back with the money: %s.");
		EN.put("Ещё не купил, я в пути: %s. При мне %s аден.", "Haven't bought it yet, on my way: %s. I have %s adena on me.");
		EN.put("Не дождался ответа — не беру. Везу деньги обратно.", "No answer, so I'm not buying. Bringing the money back.");
		EN.put("Пока дерёмся, никуда не уеду. Позови потом.", "I'm not leaving in the middle of a fight. Ask me later.");
		EN.put("Не нашёл, у кого тут купить %s. Возвращаюсь с деньгами.", "Couldn't find anyone here selling %s. Heading back with the money.");
		EN.put("Не вышло взять деньги. Закрой обмен или лавку и повтори.", "Couldn't take the money. Close your trade or store and ask again.");
		EN.put("Взял %s аден. Куплю в %s: %s.", "Took %s adena. I'll buy in %s: %s.");
		EN.put("Добавить не вышло, возьму на сколько хватит: %s.", "Couldn't take more, I'll buy as much as this covers: %s.");
		EN.put("Ничего не взял: цена %s, при мне %s аден, а унесёшь ты %s шт. Возвращаюсь.", "Bought nothing: the price is %s, I have %s adena and you can carry %s pcs. Heading back.");
		EN.put("Не могу отдать: освободи сумку, у меня %s, %s шт.", "Can't hand it over: free up your bag, I have %s, %s pcs.");
		EN.put("Держи: %s, %s шт. по %s. Потратил %s, сдачи %s.", "Here you go: %s, %s pcs at %s each. Spent %s, change %s.");
		// Рынок услуг (PhantomServices).
		EN.put("У меня уже есть заказ.", "I already have a job.");
		EN.put("Туда мне к тебе не попасть. Выйдешь — пиши.", "I can't get to you in there. Message me once you're out.");
		EN.put("У тебя пати полная или лидер не ты. Разберись и зови.", "Your party is full or you're not its leader. Sort it out and call me.");
		EN.put("С тобой я никуда не пойду.", "I'm not going anywhere with you.");
		EN.put("Сейчас не могу, занят.", "Can't right now, I'm busy.");
		EN.put("На тебе уже всё висит, мне добавить нечего.", "You already have everything I could add.");
		EN.put("Я не баффер, поищи другого.", "I'm not a buffer, look for someone else.");
		EN.put("Маловат я для такого, ищи кого постарше.", "My level is too low for that, look for someone higher.");
		EN.put("Я лекарь, в драке от меня толку мало.", "I'm a healer, not much use in a fight.");
		EN.put("Я тебя сильно старше: в пати со мной опыт почти не пойдёт.", "I'm far above your level: you'd get almost no XP in a party with me.");
		EN.put("Сначала закончим это. «Отмена» — и расходимся.", "Let's finish this one first. Say \"cancel\" and we part ways.");
		EN.put("У тебя уже договор: %s. Скажи ему «отмена», тогда поговорим.", "You already have a deal with %s. Tell them \"cancel\", then we'll talk.");
		EN.put("Не знаю такого места. Назови, как у гейткипера.", "I don't know that place. Use the gatekeeper's name for it.");
		EN.put("Кого бьём? Возьми его в цель и повтори или напиши имя, как в игре.", "Who are we killing? Target it and say it again, or write its name as in the game.");
		EN.put("%s мне не по зубам, ищи кого постарше.", "%s is too tough for me, look for someone higher.");
		EN.put("%s — не про меня, за такими собирают рейд.", "%s is not for me, that one takes a raid.");
		EN.put("Так ты уже там.", "You're already there.");
		EN.put("Там мобы %s уровня, меня самого съедят. Ищи кого постарше.", "Mobs there are level %s, they'd eat me alive. Look for someone higher.");
		EN.put("Пешком отсюда туда не дойти.", "You can't walk there from here.");
		EN.put("Пешком отсюда туда не дойти. Туда возит гейткипер: %s.", "You can't walk there from here. The gatekeeper goes there: %s.");
		EN.put("Пешком отсюда туда не дойти. Лети гейтом: %s, а оттуда доведу.", "You can't walk there from here. Take the gatekeeper to %s and I'll guide you from there.");
		EN.put("За %s не пойду. Давай %s?", "I won't do it for %s. How about %s?");
		EN.put("Доведу за %s аден: %s. Деньги полежат в кассе, заберу, когда дойдём. Идёт?", "I'll guide you for %s adena: %s. The money waits in escrow, I take it when we arrive. Deal?");
		EN.put("Прилечу и забафаю за %s аден. Идёт?", "I'll come over and buff you for %s adena. Deal?");
		EN.put("Покачаю %s мин за %s аден. Уйдёшь раньше — остаток вернётся. Идёт?", "I'll level you for %s min for %s adena. Leave early and the rest comes back. Deal?");
		EN.put("Похожу с тобой %s мин за %s аден. Уйдёшь раньше — остаток вернётся. Идёт?", "I'll go along with you for %s min for %s adena. Leave early and the rest comes back. Deal?");
		EN.put("Прикрою от ПК %s мин за %s аден. Не уберегу — последние минуты не считаю. Идёт?", "I'll cover you from PKs for %s min for %s adena. If I fail, the last minutes are free. Deal?");
		EN.put("Помогу убить: %s, %s шт., за %s аден. Платишь за убитых. Идёт?", "I'll help you kill: %s, %s of them, for %s adena. You pay per kill. Deal?");
		EN.put("Ладно, как знаешь.", "Okay, up to you.");
		EN.put("Понял, отбой.", "Got it, calling it off.");
		EN.put("Жду твоего слова: %s аден. Идёт?", "Waiting for your word: %s adena. Deal?");
		EN.put("Уже лечу к тебе.", "On my way to you.");
		EN.put("Всё, рассчитываемся.", "That's it, settling up.");
		EN.put("Прошли %s%% дороги.", "We're %s%% of the way there.");
		EN.put("Бафаю, постой рядом.", "Buffing, stay close.");
		EN.put("Убили %s из %s: %s.", "Killed %s of %s: %s.");
		EN.put("Отработал %s мин из %s.", "Worked %s min of %s.");
		EN.put("Иду впереди, держись рядом. Отстанешь — подожду.", "I'll go first, stay close. If you fall behind, I'll wait.");
		EN.put("Стой рядом, бафаю.", "Stay close, I'm buffing.");
		EN.put("Я тут. Бей первым, я помогу: %s, %s шт.", "I'm here. Hit first, I'll help: %s, %s of them.");
		EN.put("Я тут, время пошло. Держись рядом, бью всё вокруг.", "I'm here, the clock is ticking. Stay close, I'll hit everything around.");
		EN.put("Я тут, время пошло. Держись рядом, полезут — отобьёмся.", "I'm here, the clock is ticking. Stay close, we'll fight off anyone who tries.");
		EN.put("Я тут, время пошло. Куда идём?", "I'm here, the clock is ticking. Where to?");
		EN.put("Не уберёг, извини. Последние минуты не считаю.", "Couldn't keep you safe, sorry. The last minutes are on me.");
		EN.put("Договорились, %s аден в кассе. Лечу к тебе.", "Deal, %s adena in escrow. On my way to you.");
		EN.put("Не вышло до конца, извини. Вернул %s аден.", "Didn't get it all done, sorry. Returned %s adena.");
		EN.put("Не вышло, извини. Вернул все %s аден.", "It didn't work out, sorry. Returned all %s adena.");
		EN.put("Ладно, расходимся. За сделанное взял %s, вернул %s.", "Okay, we're done here. Took %s for the work, returned %s.");
		EN.put("Ладно, расходимся. Вернул всё: %2$s.", "Okay, we're done here. Returned everything: %2$s.");
		EN.put("Пришли. Спасибо, удачи тут!", "Here we are. Thanks, good luck out there!");
		EN.put("Готово, бафы висят. Удачи!", "Done, you're buffed. Good luck!");
		EN.put("Готово, всех убили: %s. Спасибо!", "Done, killed them all: %s. Thanks!");
		EN.put("Время вышло, спасибо! Понадоблюсь — пиши.", "Time's up, thanks! Message me if you need me again.");
		// Приёмы боя (PhantomStyle)
		EN.put("о, подсмотрел у тебя порядок скиллов, так реально быстрее", "oh, I copied your skill order, it really is faster");
		EN.put("буду лечить как ты, так спокойнее выходит", "I'll heal the way you do, it goes smoother");
		EN.put("понял, когда отходить, спасибо за науку", "got it, now I know when to step back, thanks");
		EN.put("буду цели выбирать как ты, меньше огребаем", "I'll pick targets like you do, we take less damage");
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
