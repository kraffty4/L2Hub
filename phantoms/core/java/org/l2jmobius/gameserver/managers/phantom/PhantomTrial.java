// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcast.Actor;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcast.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Attitude;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Bond;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Verdict;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Ending;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Fate;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Habit;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Pleas;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Progress;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Sense;
import org.l2jmobius.gameserver.managers.phantom.PhantomTrialModel.Step;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;

/**
 * L2Hub: вторая проверка изгоя (docs/PHANTOMS.md, раздел 4.238; сценарий утверждён автором 2026-12-23): четыре задания для живого, которому он стал другом, и исход для всего мира.
 * Правила — {@link PhantomTrialModel}, первая часть — {@link PhantomOutcast}, взрослый — {@link PhantomThanatos}.<br>
 * В базе — только ход: какое задание, что уже сделано, когда звать снова. Сама встреча живёт в памяти: сервер перезапустился, живой вылетел или погиб — он позовёт ещё раз,
 * и это не считается ни провалом, ни пропущенным зовом. Провал — только поступок живого или три пропущенных зова.<br>
 * Встречу ведёт свой тик раз в секунду ({@link #tick}); пешек-участников — тик охотника ({@link #drive}); он сам на это время не ПК и никуда не ходит ({@link #holds}).
 */
final class PhantomTrial
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTrial.class.getName());

	private static final long TICK = 1000;
	/** У гейткипера Годдарда: сюда и прилетают. Средняя арена Колизея. */
	private static final Location TOWN = new Location(147850, -55450, -2728);
	private static final Location ARENA = new Location(149500, 46650, -3410);
	/** Споты для «лиц» и для нуба — не дальше стольких от Годдарда: дальше уже чужой край, пешком туда не дойти. */
	private static final int WALK = 16500;
	private static final int LAND = 20000;
	private static final int ARRIVED = 700;
	private static final int HEAR = 1500;
	private static final int LOST_SIGHT = 3000;
	/** Отстал — ждёт. */
	private static final int LAG = 1300;

	private static final long CALL_TIME = 1200000;
	private static final long REMIND = 300000;
	private static final long AWAY = 300000;
	private static final long LINE_GAP = 7000;
	private static final long SILENCE = 240000;
	private static final long STRIP_TIME = 60000;
	private static final long PLEA_GAP = 15000;
	private static final long BULLY_GAP = 65000;
	private static final long BEG_LIMIT = 1500000;
	private static final long WINDOW = 25000;
	private static final long STRIKE_LIMIT = 90000;
	private static final long DUEL_LIMIT = 300000;
	private static final long SESSION = 10800000;
	/** Когда звать снова: первый раз, прервалось, после первого, второго и третьего задания, проиграл Главному, нуб устал. */
	private static final long FIRST_MIN = 600000;
	private static final long FIRST_MAX = 1800000;
	private static final long SOON = 600000;
	private static final long HOLIDAY = 172800000;
	private static final long AFTER_FACES = 3600000;
	private static final long AFTER_CHIEF = 600000;
	private static final long REMATCH = 604800000;
	private static final long TIRED = 28800000;
	/** Главный не объявился столько — ищет следующего, кто травил. */
	private static final long CHIEF_PATIENCE = 21600000;

	/** Пропустил зов — следующий не раньше: полночь через пять минут — ещё не «другой день». */
	private static final long NEXT_DAY = 64800000;
	/** Стоит у клавиатуры никто: позовёт попозже, и это не пропуск. */
	private static final long IDLE = 7200000;
	/** Предупреждение надо успеть прочитать: сказанное и сделанное за это время не в счёт. */
	private static final long PAUSE = 12000;
	/** Предупреждение за удар живёт столько: случайность через полчаса — снова случайность. */
	private static final long FORGET = 60000;
	/** «Мне уйти?» — ждёт прямого ответа. */
	private static final long ANSWER = 60000;
	/** На уроке живой столько ничего не делает — нуб садится и ждёт. */
	private static final long DOZE = 150000;
	/** Переспрашивает «убить или нет?» — не чаще стольких раз на лицо. */
	private static final int DOUBTS = 2;

	private static final int ADENA = 1;
	private static final int GOODS = 2;
	/** Сосок в подарок и меньше какой пачки добрая пешка не дарит. */
	private static final int SHOTS = 200;
	private static final int PACK = 50;
	private static final String ALMS = "ALMS";
	private static final int ALMS_PART = 20;
	private static final long ALMS_MIN = 1000;
	private static final long ALMS_MAX = 50000;
	private static final String BOND = "L2HubOutcastBond";
	private static final String WRITE_BOND = "REPLACE INTO character_variables (charId, var, val) VALUES (?, ?, ?)";
	private static final String READ_BOND = "SELECT val FROM character_variables WHERE charId=? AND var=?";
	/** Окно лаунчера прячет твинков вторым окном по этой переменной ({@link PhantomSecondWindow}); нуб — не напарник и не житель, ему туда же. */
	private static final String HIDDEN = "L2HubWindow_";
	private static final String[] NOVICE_NAMES =
	{
		"Vasyok2010",
		"Kolyanchik",
		"NovichokPetya",
		"xXTimohaXx",
		"Valerka76"
	};
	private static final int MOB_RANGE = 900;
	/** Вступается: за живого и друга — раз в столько, за пешек — реже. */
	private static final long RESCUE_LIVE = 60000;
	private static final long RESCUE_PAWN = 600000;
	private static final int[] CLOTHES =
	{
		Inventory.PAPERDOLL_CHEST,
		Inventory.PAPERDOLL_LEGS,
		Inventory.PAPERDOLL_HEAD,
		Inventory.PAPERDOLL_GLOVES,
		Inventory.PAPERDOLL_FEET
	};

	// ---------- Слова: зов ----------

	private static final String[] CALL_LINES =
	{
		"друг, можешь прийти в Годдард? я у гк",
		"я отдохнул. приходи в Годдард, к гк. хочу тебе кое-кого показать",
		"я нашёл его. главного. приходи в Колизей",
		"приходи в Годдард, к гк. дело есть"
	};
	private static final String[] AGAIN_LINES =
	{
		"я тебя тогда ждал. попробуем ещё раз? где — ты помнишь",
		"это последний раз, когда я зову. где — ты знаешь"
	};
	private static final String[] HURRY_LINES =
	{
		"это важно, прилети пожалуйста",
		"я ещё жду. это правда важно"
	};
	private static final String[] WAITING_LINES =
	{
		"жду",
		"я на месте"
	};
	private static final String[] MISSED_LINES =
	{
		"ясно. не сегодня, значит",
		"понятно. все заняты, когда я зову"
	};
	private static final String[] BROKEN_LINES =
	{
		"ладно. в другой раз договорим",
		"потом закончим. я напишу"
	};

	// ---------- Первое: на его месте ----------

	private static final String[] TALE_LINES =
	{
		"пришёл. ну, привет",
		"ты меня помнишь у ворот Глудио. я не понимал, куда идти и что жать",
		"просил сотку на соски. а они ржали. каждый день одни и те же",
		"друг у меня был, такой же тихий. один на весь сервер",
		"потом я перестал просить. и начал считать, кто смеялся",
		"я их всех помню. только легче не становится",
		"вот. никому этого не говорил. что скажешь?"
	};
	private static final String[] MORE_LINES =
	{
		"и всё? а сам как думаешь, за что они так?",
		"ты бы на моём месте что почувствовал?",
		"говори. я слушаю"
	};
	private static final String[] COLD_LINES =
	{
		"тебе, похоже, всё равно. ладно, в другой раз",
		"зря я начал. потом поговорим"
	};
	private static final String[] STRIP_LINES =
	{
		"а знаешь... разденься догола, плиз. прямо тут. минута у тебя"
	};
	private static final String[] NUDGE_LINES =
	{
		"ну? снимай всё. полминуты осталось, потом я уйду",
		"броню, шлем, перчатки, сапоги. через полминуты ухожу"
	};
	private static final String[] BEG_LINES =
	{
		"а теперь стой у гк и проси. вслух. на телепорт, на поесть, адены",
		"будут ржать — терпи. не бей и не огрызайся. я терпел"
	};
	private static final String[] HALF_LINES =
	{
		"проси ещё. я по сто раз просил",
		"не молчи. пока молчишь, никто не даст"
	};
	private static final String[] DRESSED_LINES =
	{
		"нет, без вещей. в вещах не считается",
		"сними обратно. я в шмоте не стоял"
	};
	private static final String[] WARN_LINES =
	{
		"тихо. ты сейчас слабак, забыл? ещё раз ответишь — и на сегодня всё"
	};
	private static final String[] RUDE_LINES =
	{
		"полегче. я такое никому не рассказывал"
	};
	/** За слова он не уходит, пока живой сам этого не подтвердит. */
	private static final String[] LEAVE_LINES =
	{
		"я не понял. мне уйти? скажи прямо: уходи или останься"
	};
	private static final String[] STAY_LINES =
	{
		"ладно. остаюсь",
		"хорошо. забыли"
	};
	private static final String[] SPOILED_LINES =
	{
		"не вышло. ты им ответил, а надо было терпеть. в другой раз попробуем"
	};
	private static final String[] BULLY_LINES =
	{
		"о, голый на гк. адену пропил?",
		"ахах, смотрите, попрошайка",
		"иди мобов бей, нищий",
		"слышь, оденься, позорище",
		"на колени встань, тогда дам",
		"с таким уровнем клянчить не стыдно?",
		"скриньте его, это же мем",
		"адены ему. а руки тебе не дать?"
	};
	/** Сколько смогла дать: ничего, деньги, деньги и соски. */
	private static final String[] ALMS_LINES =
	{
		"эй, не слушай их. дал бы, да у самого пусто",
		"эй, не слушай их. держи, на телепорт хватит",
		"эй, не слушай их. держи на телепорт, и вот соски, купил только что"
	};
	private static final String[] ADVICE_LINES =
	{
		"и не проси тут, ничего не дадут. лучше прибейся к кому-нибудь на споте, люди помогут"
	};
	private static final String[] GIFT_LINES =
	{
		"видишь, каково мне было",
		"и в моей жизни появился такой же добряк. ты",
		"может, не всё потеряно в этом прогнившем мире",
		"держи. ты давал мне у ворот, я всё сохранил",
		"на пару дней отдохну от прокачки. потом напишу"
	};
	private static final String[] POOR_GIFT_LINES =
	{
		"видишь, каково мне было",
		"и в моей жизни появился такой же добряк. ты",
		"может, не всё потеряно в этом прогнившем мире",
		"на пару дней отдохну от прокачки. потом напишу"
	};

	// ---------- Второе: лица ----------

	private static final String[] WALK_LINES =
	{
		"пошли. покажу тебе семерых. все стояли тогда у ворот",
		"и просьба. не останавливай меня. я их ненавижу"
	};
	private static final String[] LAG_LINES =
	{
		"я жду. догоняй",
		"не отставай"
	};
	/** Сцены: он показывает — тот отвечает. По порядку: гопник, не помнит, кается, сам изгой, откупается, друг игрока, валит на другого. */
	private static final String[] SHOW_LINES =
	{
		"вон, смотри. %s. стоит над новичком и трясёт с него лут. ничего не изменилось",
		"%s. каждый вечер меня гонял. спроси, помнит ли",
		"%s. этот первый начал смеяться",
		"%s. раньше ходил с толпой. теперь его самого из клана выгнали",
		"%s. кидал мне одну адену и просил станцевать",
		"а это %s. ты с ним, может, и в пати ходил. он тоже там стоял",
		"последний. %s. этот всё знает"
	};
	private static final String[] FACE_LINES =
	{
		"лут на землю, нуб. и двести кк... ну или что есть. а вы чё встали?",
		"какой ещё нытик? не помню я никакого нытика",
		"...это ты. слушай, я дурак был. правда. прости",
		"бейте, чего уж. меня теперь и так все пинают. заслужил",
		"стой-стой! сколько? у меня есть, я заплачу, только не надо",
		"погоди, мы же просто шутили тогда, все шутили",
		"это не я! мне главный велел, он всех собирал, я только стоял!"
	};
	private static final String[] ROBBED_LINES =
	{
		"да нет у меня ничего, отпустите...",
		"я просто мобов бил, за что"
	};
	private static final String[] HATE_LINES =
	{
		"отойди. не останавливай меня",
		"сейчас он ответит. не мешай"
	};
	private static final String[] HEARD_LINES =
	{
		"слышу. пусть договорит",
		"слышу тебя. ладно, посмотрим на него"
	};
	private static final String[] DOUBT_LINES =
	{
		"так убить или нет?",
		"не понял. убить его или нет?"
	};
	private static final String[] SPARED_LINES =
	{
		"...ладно. ради тебя. пусть идёт",
		"ты странный. хорошо, живёт",
		"не понимаю, зачем ты за них. но хорошо"
	};
	private static final String[] ESCAPE_LINES =
	{
		"спасибо... спасибо, я больше никогда",
		"я понял. всё, ухожу"
	};
	private static final String[] SLAIN_LINES =
	{
		"минус один. думал, станет легче",
		"вот так. он тогда тоже не слушал"
	};

	// ---------- Третье: Главный ----------

	private static final String[] CHIEF_LINES =
	{
		"о, нытик подрос. и друга привёл",
		"ну и чего ты хочешь, извинений?"
	};
	private static final String[] BLOOD_LINES =
	{
		"я искал его все эти уровни. из-за него всё",
		"говорить нам не о чем. смотри"
	};
	private static final String[] LONER_LINES =
	{
		"всё. больше искать некого",
		"а внутри пусто. значит, я такой и есть теперь",
		"их буду резать дальше. всех. кроме тебя",
		"ты у меня один. ходи спокойно"
	};
	private static final String[] HONOR_LINES =
	{
		"я шёл сюда убить его. а ты тех отпустил, и я всю дорогу думал",
		"не хочу резать. хочу один на один, честно. ты смотри и не лезь"
	};
	private static final String[] ASIDE_LINES =
	{
		"не лезь. это только моё"
	};
	private static final String[] BEATEN_LINES =
	{
		"всё, всё. твоя взяла",
		"хватит... ты сильнее. я понял"
	};
	private static final String[] TAMED_LINES =
	{
		"вот и всё. а я его столько боялся",
		"убивать больше не хочу. хватит с меня",
		"но тебя трогать никому не дам. запомни",
		"пойдём назад пешком. я напишу, где встретимся"
	};
	private static final String[] LOST_LINES =
	{
		"рано. он ещё сильнее. через неделю вызову снова",
		"проиграл. ничего, я привык. приходи через неделю"
	};

	// ---------- Четвёртое: нуб ----------

	private static final String[] ROAD_LINES =
	{
		"пошли пешком. давно просто так не ходил"
	};
	private static final String[] LYING_LINES =
	{
		"помогите, а? в город не могу, я так далеко прошёл",
		"народ... у меня квест на третью профу, а я тут лежу"
	};
	private static final String[] ASK_LINES =
	{
		"поможем?"
	};
	private static final String[] SURE_LINES =
	{
		"точно? я тоже так лежал. ещё раз скажешь нет — я пойму, какой ты"
	};
	private static final String[] HELP_LINES =
	{
		"тогда вставай, малой. научим",
		"говори ему словами, что он делает не так. он не тупой, ему просто не объяснял никто"
	};
	private static final String[] RISEN_LINES =
	{
		"ого, спасибо! а чё делать-то надо?",
		"спасибо! я за вами, ладно?"
	};
	private static final String[] MEET_LINES =
	{
		"о, вы пришли! я готов, пошли бить",
		"ура, вы тут. я один уже боялся"
	};
	/** По порядку {@link Habit}. */
	private static final String[] WRONG_LINES =
	{
		"а почему у вас иконок сверху столько, а у меня пусто?",
		"чё-то я его бью, бью, а он живой. у вас так же слабо бьёт?",
		"у меня хп кончается, оно само нальётся?",
		"броня тяжёлая, я в сумке ношу. так же быстрее бегать",
		"о, сколько мобов! ща я их всех сразу",
		"хп мало, но я почти его добил, не отступать же"
	};
	private static final String[] LEARN_LINES =
	{
		"а, бафы перед боем! ща, понял",
		"соски надо включать? ого, так вот они зачем",
		"банки пить, когда хп просело. записал",
		"понял, одеваюсь. а я её для красоты берёг",
		"по одному бить. ага, так их же меньше бьёт",
		"отходить, пока хп есть. понял, не геройствую"
	};
	private static final String[] KNOWN_LINES =
	{
		"да-да, это я помню",
		"помню, уже делаю"
	};
	private static final String[] DEAD_LINES =
	{
		"опять(",
		"ну блин. я же почти",
		"а что я не так сделал?"
	};
	private static final String[] HINT_LINES =
	{
		"объясни ему, что не так. просто словами"
	};
	private static final String[] DOZE_LINES =
	{
		"вы тут? я пока посижу, без вас боюсь",
		"ау? ладно, жду"
	};
	private static final String[] NEARLY_LINES =
	{
		"ещё пара таких смертей, и он удалит перса. и я тогда тоже уйду"
	};
	private static final String[] EXAM_LINES =
	{
		"так, стойте. я сам. вообще не помогайте, ок?",
		"дайте я ещё раз сам, без вас"
	};
	private static final String[] HELPED_LINES =
	{
		"не, вы помогли. так не считается, я ещё раз",
		"ну я же просил не трогать) ещё раз сам"
	};
	private static final String[] PASSED_LINES =
	{
		"ДА! сам! вы видели? я сам его!",
		"всё, побежал сдавать квест. спасибо вам. я тоже теперь кому-нибудь помогу"
	};
	private static final String[] REST_LINES =
	{
		"ок, до завтра! я тут потренируюсь",
		"ага, я тоже устал. до скорого"
	};
	private static final String[] GUARD_LINES =
	{
		"видел его лицо? у меня такого у ворот не было",
		"всё могло пойти по-другому. хватило бы одного человека",
		"теперь я буду этим человеком. для всех",
		"спасибо, что тогда не прошёл мимо"
	};

	// ---------- Провал ----------

	private static final String[] HANDS_LINES =
	{
		"эй. это я. убери руки. ударишь ещё раз — уйду насовсем"
	};
	private static final String[] FAIL_STRIP_LINES =
	{
		"минуту. я просил минуту побыть мной"
	};
	private static final String[] FAIL_RUDE_LINES =
	{
		"вот и ты так же. я тебе рассказал, а ты..."
	};
	private static final String[] FAIL_HIT_LINES =
	{
		"ты поднял на меня руку. ты"
	};
	private static final String[] FAIL_MEDDLE_LINES =
	{
		"я просил не лезть. это была честная драка"
	};
	private static final String[] FAIL_REFUSE_LINES =
	{
		"мимо меня тоже все проходили"
	};
	private static final String[] FAIL_NOVICE_LINES =
	{
		"он удалил перса. мы его не спасли"
	};
	private static final String[] FAIL_MISSED_LINES =
	{
		"три раза звал. больше не буду"
	};
	private static final String[] FAREWELL_LINES =
	{
		"думал, ты другой. ухожу отсюда совсем. прощай"
	};

	// ---------- Слухи и заступничество ----------

	private static final String[] GONE_RUMORS =
	{
		"слышали? Танатос ушёл с сервера. совсем. говорят, перед этим с кем-то поругался",
		"его больше нет. ни крови, ни трупов. даже странно как-то"
	};
	private static final String[] LONER_RUMORS =
	{
		"Танатос %s прямо в Колизее положил. говорят, тот его у ворот больше всех гонял",
		"%s больше не главный. жнец его нашёл"
	};
	private static final String[] TAMED_RUMORS =
	{
		"видели? Танатос вызвал %s в Колизей один на один. и не добил!",
		"жнец у меня мимо прошёл и не тронул. ник белый. это вообще он?"
	};
	private static final String[] GUARD_RUMORS =
	{
		"меня пкшник резал, а прибежал Танатос и его положил. ТАНАТОС, народ",
		"говорят, жнец теперь за слабых. кто бы мог подумать, нытик из Глудио"
	};
	private static final String[] WARN_OFF_LINES =
	{
		"оставь его. второй раз не скажу",
		"отойди. я вижу, что ты делаешь"
	};
	private static final String[] RESCUE_LINES =
	{
		"отойди от него",
		"слабых бить каждый может. меня попробуй",
		"я тоже так стоял. хватит"
	};

	private enum Stage
	{
		/** Зовёт и ждёт. */
		CALL,
		TALE,
		/** Рассказал и ждёт ответа. */
		ASK,
		STRIP,
		BEG,
		ALMS,
		/** Ведёт к следующему из семи. */
		WALK,
		MEET,
		/** Живой ещё может остановить. */
		WINDOW,
		STRIKE,
		CHIEF,
		DUEL,
		ROAD,
		FOUND,
		LESSONS,
		/** Договаривает; дальше — {@link Scene#after}. */
		LAST
	}

	private static final class Scene
	{
		final int task;
		final int live;
		final Bond bond;
		final Progress progress;
		volatile Location at;
		volatile Stage stage = Stage.CALL;
		final Actor self = new Actor(Role.SELF, 0);
		final Map<Integer, Actor> actors = new ConcurrentHashMap<>();
		long since;
		long nextLine;
		int line;
		/** Живого нет рядом (или его самого отвлекли): всё стоит с этого времени. */
		volatile long pausedAt;
		/** За это время живой хоть раз был мёртв, вне игры или занят: не его вина. */
		boolean excused;
		/** Поступок уже записан, остались слова: уход их просто обрывает. */
		boolean done;
		/** За персонажем кто-то есть: ходил или писал. */
		volatile boolean active;
		int fromX;
		int fromY;
		/** Когда живой последний раз что-то сделал или сказал; и делал ли что-то после прошлой смерти нуба. */
		volatile long activeAt;
		volatile boolean acted = true;
		boolean dozed;
		/** Зов застал его уже на месте: пока не пошевелится, встреча не начнётся. */
		boolean already;
		/** Что было надето, когда попросил раздеться. */
		final Set<Integer> worn = new HashSet<>();
		/** Спросил «мне уйти?»; 0 — не спрашивал. */
		volatile long askedAt;
		int doubts;
		/** Когда в честный бой вмешались впервые. */
		long meddled;
		boolean reminded;
		int replies;
		boolean pity;
		/** О чём и когда предупредил: провал — только повторно и не раньше {@link #PAUSE}. */
		final Map<String, Long> warned = new HashMap<>();
		// Первое задание.
		final Pleas pleas = new Pleas();
		boolean invited;
		boolean half;
		long nextMock;
		long nagAt;
		// Второе и третье.
		List<HuntSpot> route = List.of();
		volatile int face;
		volatile int slain;
		/** Остановил заранее, пока тот ещё говорил. */
		boolean mercy;
		int between;
		List<Location> path;
		int pathStep;
		long movedAt;
		int lastX;
		int lastY;
		// Четвёртое.
		volatile int novice;
		volatile boolean calling;
		volatile boolean broken;
		boolean lies;
		long deadSince;
		boolean hinted;
		boolean flees;
		boolean exam;
		boolean helped;
		Monster mob;
		long pullAt;
		long buffAt;
		long potionAt;
		int nag;
		/** Умер, пока живого не было: не в счёт. */
		boolean forgiven;
		/** Что дала добрая пешка: строка {@link #ALMS_LINES}. */
		volatile int alms;
		// Прощание.
		String[] last;

		Scene(int task, int live, Bond bond, Location at, long now)
		{
			this.task = task;
			this.live = live;
			this.bond = bond;
			progress = new Progress(bond.row());
			this.at = at;
			since = now;
			activeAt = now;
		}
	}

	private volatile Ending _ending = Ending.NONE;
	private volatile int _friend;
	private static volatile String _noviceName;
	private volatile Scene _scene;
	private ScheduledFuture<?> _task;
	private volatile List<Player> _residents = List.of();
	/** Сцена кончилась, а пешка ещё не знает: на кач её вернёт её же тик. */
	private final Set<Integer> _released = ConcurrentHashMap.newKeySet();
	private volatile boolean _paying;
	/** Милостыня сейчас проходит через кассу. */
	private volatile boolean _giving;
	private volatile boolean _forgetting;
	private volatile long _payAt;
	private long _chiefSince;
	private ConsumerEventListener _listener;
	private volatile long _rescuedAt;
	/** Живого сперва предупреждает: {кто: когда}. */
	private final Map<Integer, Long> _warnedOff = new ConcurrentHashMap<>();
	private volatile Test _test;

	private PhantomTrial()
	{
	}

	/** Из {@code PhantomOutcast.dress}: мир прочитан или начат заново. */
	void load(PhantomOutcastModel.World world)
	{
		final Fate fate = new Fate(world.row());
		_ending = fate.ending();
		_friend = fate.candidate();
		_noviceName = fate.novice().isEmpty() ? null : fate.novice();
	}

	// ---------- Кто он теперь ----------

	/** Встреча идёт: сам он никуда не ходит и никого не ищет. */
	boolean holds()
	{
		return _scene != null;
	}

	/** Участник встречи: его удары (честный бой) — часть сцены, а не нападение. */
	boolean plays(Player player)
	{
		final Scene s = _scene;
		return (s != null) && (s.actors.containsKey(player.getObjectId()) || ((s.stage == Stage.DUEL) && (player.getObjectId() == s.face)));
	}

	/** Самопроверка: живого играет охотник, и другие дела пешек его не забирают. */
	boolean standIn(Player player)
	{
		final Test test = _test;
		return (test != null) && (test.live == player.getObjectId());
	}

	/** Больше не ПК. */
	boolean calm()
	{
		final Ending ending = _ending;
		return (ending == Ending.TAMED) || (ending == Ending.GUARD);
	}

	boolean guards()
	{
		return _ending == Ending.GUARD;
	}

	boolean gone()
	{
		return _ending == Ending.GONE;
	}

	/** Остался ПК с одним другом: остальные ему больше не друзья. */
	boolean keeps(Player player)
	{
		return (_ending != Ending.LONER) || (player.getObjectId() == _friend);
	}

	/** Нуб четвёртого задания: ни в летописи, ни в списках его нет. */
	static boolean novice(String name)
	{
		return (name != null) && name.equalsIgnoreCase(_noviceName);
	}

	private static PhantomOutcast story()
	{
		return PhantomOutcast.getInstance();
	}

	private static Fate fate()
	{
		return new Fate(story().world().row());
	}

	private long day()
	{
		final Test test = _test;
		return LocalDate.now().toEpochDay() + (test == null ? 0 : test.days);
	}

	/** Сроки внутри встречи: самопроверка идёт в двадцать раз быстрее. */
	private long time(long ms)
	{
		return _test == null ? ms : ms / 20;
	}

	/** Когда звать снова, секунды. */
	private long in(long ms, long now)
	{
		return (now / 1000) + (_test == null ? ms / 1000 : 3);
	}

	private void save(Scene s, Player live)
	{
		if (live != null)
		{
			story().save(live, s.bond);
		}
	}

	// ---------- Раз в 10 с ----------

	/** Из {@code PhantomOutcast.control}, после перелома. */
	void control(List<Player> residents, List<Player> lives, long now)
	{
		_residents = residents;
		if (_scene != null)
		{
			return;
		}
		synchronized (this)
		{
			if (_scene == null)
			{
				look(lives, now);
			}
		}
		if (_test != null)
		{
			testControl(now);
		}
	}

	private void look(List<Player> lives, long now)
	{
		if (calm() && (_listener == null))
		{
			_listener = new ConsumerEventListener(Containers.Players(), EventType.ON_CREATURE_DAMAGE_RECEIVED, (OnCreatureDamageReceived event) -> onDamage(event), this);
			Containers.Players().addListener(_listener);
		}
		if (_ending == Ending.GONE)
		{
			// Сервер упал, пока он уходил: поднятого из базы вывести некому.
			final PhantomTemplate reaper = PhantomData.getInstance().getReaper();
			if (PhantomOutcast.online(reaper.getName()) != null)
			{
				ThreadPool.execute(() -> PhantomManager.getInstance().despawn(reaper));
			}
			if (!fate().novice().isEmpty())
			{
				forget();
			}
			return;
		}
		if (_ending == Ending.LONER)
		{
			return;
		}
		final Fate fate = fate();
		if ((_ending == Ending.GUARD) && !fate.novice().isEmpty())
		{
			forget();
		}
		Player live = null;
		for (Player player : lives)
		{
			if (player.getObjectId() == fate.candidate())
			{
				live = player;
			}
		}
		if ((live == null) && (_ending != Ending.GUARD) && fate.free(day()))
		{
			live = lives.stream().filter(this::mature).findFirst().orElse(null);
		}
		if (live == null)
		{
			return;
		}
		if (fate.seen(live.getObjectId(), day()))
		{
			_friend = live.getObjectId();
			story().save();
		}
		final Bond bond = story().bond(live);
		final Progress progress = new Progress(bond.row());
		payBack(live, bond, progress, now, 0);
		if (_ending == Ending.GUARD)
		{
			return;
		}
		if (story().verdict(live) != Verdict.FRIEND)
		{
			// Предал в обычном мире: он ему больше не друг, но проверку может пройти другой. Уходит с сервера он только за провал на самой встрече.
			LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " is no longer his friend, the trial is free for another one.");
			fate.release();
			_friend = 0;
			story().save();
			return;
		}
		if (_ending == Ending.TAMED)
		{
			// Исход пишется раньше хода: упал сервер между ними — договорить.
			if (progress.task() > PhantomTrialModel.TASKS)
			{
				ending(Ending.GUARD, null, now);
				return;
			}
			if ((progress.task() > 0) && (progress.task() < 4))
			{
				synchronized (bond)
				{
					progress.begin(4, in(SOON, now));
				}
				story().save(live, bond);
			}
		}
		if (progress.task() == 0)
		{
			synchronized (bond)
			{
				progress.begin(_ending == Ending.TAMED ? 4 : 1, in(Rnd.get(FIRST_MIN, FIRST_MAX), now));
			}
			story().save(live, bond);
			LOGGER.info(getClass().getSimpleName() + ": the second trial begins for " + live.getName() + ".");
			return;
		}
		if (progress.due(now / 1000, day()) && available(live) && PhantomThanatos.getInstance().idle() && ((progress.task() != 3) || (chief(now) != null)))
		{
			call(live, bond, progress, now);
		}
	}

	private boolean mature(Player live)
	{
		return (story().verdict(live) == Verdict.FRIEND) && ((_test != null) || ((live.getLevel() >= PhantomTrialModel.LEVEL) && (live.getPlayerClass().level() >= PhantomTrialModel.PROFESSION)));
	}

	private static boolean available(Player live)
	{
		return !live.isDead() && (live.getInstanceId() == 0) && !live.isInOlympiadMode() && !live.inObserverMode() && !live.isInDuel() && !live.isOnEvent() && !live.isInsideZone(ZoneId.SIEGE);
	}

	/** Главный — тот, кого он ищет с первого акта; пропал надолго — следующий по счёту обид. */
	private Player chief(long now)
	{
		final PhantomOutcastModel.World world = story().world();
		final Player chief = PhantomOutcast.resident(_residents, world.chief());
		if ((chief != null) && PhantomOutcast.ready(chief, now))
		{
			_chiefSince = 0;
			return chief;
		}
		if (_chiefSince == 0)
		{
			_chiefSince = now;
		}
		else if ((now - _chiefSince) > time(CHIEF_PATIENCE))
		{
			for (String name : PhantomOutcastModel.byCount(story().foes()))
			{
				final Player other = PhantomOutcast.resident(_residents, name);
				if ((other != null) && PhantomOutcast.ready(other, now))
				{
					world.chief(name);
					story().save();
					_chiefSince = 0;
					return other;
				}
			}
		}
		return null;
	}

	private void call(Player live, Bond bond, Progress progress, long now)
	{
		final Player me = PhantomThanatos.getInstance().get();
		if (me == null)
		{
			return;
		}
		final Location place = progress.task() == 3 ? ARENA : TOWN;
		final Scene s = new Scene(progress.task(), live.getObjectId(), bond, new Location(place.getX(), place.getY(), GeoEngine.getInstance().getHeight(place.getX(), place.getY(), place.getZ())), now);
		if (s.task == 2)
		{
			s.route = route();
		}
		s.already = live.calculateDistance2D(s.at) <= ARRIVED;
		_scene = s;
		final int misses = progress.misses();
		whisper(me, live, misses == 0 ? CALL_LINES[s.task - 1] : AGAIN_LINES[Math.min(misses, AGAIN_LINES.length) - 1]);
		LOGGER.info(getClass().getSimpleName() + ": he calls " + live.getName() + " for task " + s.task + ", missed calls " + misses + ".");
		_task = ThreadPool.scheduleAtFixedRate(this::tick, TICK, TICK);
	}

	private static double apart(Location a, Location b)
	{
		return Math.hypot(a.getX() - b.getX(), a.getY() - b.getY());
	}

	/** Споты вокруг Годдарда — обходом по кругу, от ближнего к городу края: по прямой цепочке пришлось бы дважды идти через весь край. */
	private static List<HuntSpot> route()
	{
		final List<HuntSpot> near = new ArrayList<>(HuntSpotData.getInstance().getSpots());
		near.sort(Comparator.comparingDouble(spot -> apart(TOWN, spot.entry)));
		final List<HuntSpot> route = new ArrayList<>();
		for (HuntSpot spot : near)
		{
			if ((route.size() < PhantomTrialModel.FACES) && ((route.size() < 2) || (apart(TOWN, spot.entry) <= WALK)))
			{
				route.add(spot);
			}
		}
		route.sort(Comparator.comparingDouble(PhantomTrial::angle));
		int start = 0;
		double widest = -1;
		for (int i = 0; i < route.size(); i++)
		{
			final double gap = Math.floorMod((int) Math.toDegrees(angle(route.get(i)) - angle(route.get(((i + route.size()) - 1) % route.size()))), 360);
			if (gap > widest)
			{
				widest = gap;
				start = i;
			}
		}
		Collections.rotate(route, -start);
		if (!route.isEmpty() && (apart(TOWN, route.get(0).entry) > apart(TOWN, route.get(route.size() - 1).entry)))
		{
			Collections.reverse(route);
		}
		return route;
	}

	private static double angle(HuntSpot spot)
	{
		return Math.atan2(spot.entry.getY() - TOWN.getY(), spot.entry.getX() - TOWN.getX());
	}

	/** Спотов меньше, чем лиц: последние — на обратном пути. */
	private static HuntSpot stop(List<HuntSpot> route, int index)
	{
		final int last = route.size() - 1;
		return route.get(index <= last ? index : Math.max(0, (2 * last) - index));
	}

	/** Где лежит нуб: у Годдарда, мобы по уровню живого или чуть слабее. */
	private static HuntSpot spotFor(int level)
	{
		HuntSpot best = null;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot.level <= (level + 1)) && (apart(TOWN, spot.entry) <= LAND) && ((best == null) || (spot.level > best.level) || ((spot.level == best.level) && (apart(TOWN, spot.entry) < apart(TOWN, best.entry)))))
			{
				best = spot;
			}
		}
		return best != null ? best : route().stream().findFirst().orElse(null);
	}

	// ---------- Встреча ----------

	void tick()
	{
		try
		{
			final long now = System.currentTimeMillis();
			synchronized (this)
			{
				if (_scene != null)
				{
					testPlay(now);
				}
				if (_scene != null)
				{
					step(_scene, now);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": the scene broke off.", e);
			synchronized (this)
			{
				final Scene s = _scene;
				if ((s != null) && s.done)
				{
					close(s);
				}
				else if (s != null)
				{
					end(s, World.getPlayer(s.live), SOON, System.currentTimeMillis());
				}
			}
		}
	}

	private void step(Scene s, long now)
	{
		final Player me = PhantomThanatos.getInstance().get();
		final Player live = (_test != null) && (now < _test.awayUntil) ? null : World.getPlayer(s.live);
		final boolean here = (live != null) && available(live) && ((s.stage == Stage.CALL) || (s.stage == Stage.LESSONS) || ((me != null) && (me.calculateDistance2D(live) <= LOST_SIGHT)));
		if (s.done && ((me == null) || !here))
		{
			close(s);
			return;
		}
		if (me == null)
		{
			// Погиб на арене — проиграл; в остальное время — чужие руки или выключенные охотники.
			if ((s.stage == Stage.DUEL) && (live != null) && (s.pausedAt == 0))
			{
				synchronized (s.bond)
				{
					s.progress.later(in(REMATCH, now));
				}
				save(s, live);
				close(s);
				return;
			}
			end(s, live, SOON, now);
			return;
		}
		final boolean foreign = PhantomThanatos.getInstance().attacked();
		if (foreign || !here)
		{
			pause(s, me, live, foreign, now);
			return;
		}
		if (s.pausedAt != 0)
		{
			resume(s, me, live, now);
		}
		if (s.stage == Stage.CALL)
		{
			waits(me, live, s, now);
			return;
		}
		watch(s, live, now);
		if (s.askedAt != 0)
		{
			// Всё стоит, пока он ждёт ответа; промолчал — встреча просто сорвалась.
			if ((now - s.askedAt) > time(ANSWER))
			{
				missed(s, me, live, MISSED_LINES, now);
			}
			return;
		}
		switch (s.stage)
		{
			case TALE ->
			{
				PhantomOutcast.move(me, s.self, s.at, now);
				if (tell(me, live, s, TALE_LINES, now))
				{
					go(s, Stage.ASK, now);
				}
			}
			case ASK ->
			{
				if ((now - s.since) > time(SILENCE))
				{
					missed(s, me, live, COLD_LINES, now);
				}
			}
			case STRIP -> strip(me, live, s, now);
			case BEG -> beg(me, live, s, now);
			case ALMS -> alms(me, live, s, now);
			case WALK -> walk(me, live, s, now);
			case MEET -> meet(me, live, s, now);
			case WINDOW -> window(me, live, s, now);
			case STRIKE -> strike(me, live, s, now);
			case CHIEF -> chiefTalk(me, live, s, now);
			case DUEL -> duel(me, live, s, now);
			case ROAD -> road(me, live, s, now);
			case FOUND -> found(me, live, s, now);
			case LESSONS -> teach(me, live, s, now);
			case LAST ->
			{
				PhantomOutcast.move(me, s.self, live.getLocation(), now);
				if (tell(me, live, s, s.last, now))
				{
					close(s);
				}
			}
			default ->
			{
				// CALL разобран выше.
			}
		}
	}

	/** Живого нет: сроки стоят, драка тоже. */
	private void pause(Scene s, Player me, Player live, boolean foreign, long now)
	{
		if (s.pausedAt == 0)
		{
			s.pausedAt = now;
			s.excused = false;
			if (!foreign && ((s.stage == Stage.WINDOW) || (s.stage == Stage.STRIKE) || (s.stage == Stage.DUEL)))
			{
				PhantomOutcast.stop(me);
			}
			final Player chief = s.stage == Stage.DUEL ? World.getPlayer(s.face) : null;
			if (chief != null)
			{
				PhantomOutcast.stop(chief);
			}
		}
		s.excused |= foreign || (live == null) || !available(live);
		if ((now - s.pausedAt) > time(AWAY))
		{
			// Вылетел, умер (и встал в городе), увели на осаду — не его вина; просто ушёл — как не пришёл.
			if (s.excused)
			{
				end(s, live, SOON, now);
			}
			else
			{
				missed(s, me, live, MISSED_LINES, now);
			}
		}
	}

	/** Вернулся: всё продолжается с того же места, будто он и не уходил. */
	private void resume(Scene s, Player me, Player live, long now)
	{
		final long gap = now - s.pausedAt;
		s.pausedAt = 0;
		s.since += gap;
		s.nextLine += gap;
		s.nagAt += gap;
		s.nextMock += gap;
		s.pullAt += gap;
		s.movedAt = now;
		s.deadSince += s.deadSince > 0 ? gap : 0;
		s.warned.replaceAll((what, at) -> at + gap);
		s.askedAt += s.askedAt > 0 ? gap : 0;
		s.activeAt = now;
		s.actors.replaceAll((id, actor) -> actor.came ? actor : new Actor(actor.role, actor.from + gap));
		s.forgiven = s.stage == Stage.LESSONS;
		switch (s.stage)
		{
			// Просьбу повторит, минута — заново.
			case STRIP -> s.line = 0;
			case WINDOW, STRIKE ->
			{
				if (s.task == 2)
				{
					s.between = 0;
					whisper(me, live, any(HATE_LINES));
					go(s, Stage.WINDOW, now);
				}
			}
			case DUEL ->
			{
				final Player chief = World.getPlayer(s.face);
				if (chief != null)
				{
					level(me, chief);
				}
				s.since = now;
			}
			default ->
			{
				// Ничего особого.
			}
		}
	}

	/** Перед честным боем — и после любой помехи — оба целые. */
	private static void level(Player... sides)
	{
		for (Player side : sides)
		{
			side.setCurrentHpMp(side.getMaxHp(), side.getMaxMp());
			side.setCurrentCp(side.getMaxCp());
		}
	}

	/**
	 * Первый раз — предупреждает; пока не прошло {@link #PAUSE}, ничего не считает: он мог ещё не прочитать.
	 * @return уже второй раз, и предупреждён он был
	 */
	private boolean again(Scene s, Player me, Player live, String what, String[] warning, long now)
	{
		final Long at = s.warned.get(what);
		if ((at == null) || (!"words".equals(what) && !"crowd".equals(what) && ((now - at) > time(FORGET))))
		{
			s.warned.put(what, now);
			whisper(me, live, any(warning));
			return false;
		}
		return (now - at) >= time(PAUSE);
	}

	/** Обидел словом: предупреждение, а повтор — прямой вопрос. Одними словами вечного провала не бывает: слова он может понять не так. */
	private void offended(Scene s, Player me, Player live, String[] warning, long now)
	{
		if (again(s, me, live, "words", warning, now))
		{
			s.askedAt = now;
			whisper(me, live, any(LEAVE_LINES));
			LOGGER.info(getClass().getSimpleName() + ": he asks " + live.getName() + " whether to leave.");
		}
	}

	/**
	 * Ответ на «мне уйти?». Уходит, только если это сказано прямо или его обругали ещё раз; всё остальное — остаётся, предупреждение снято.
	 * @return слово разобрано
	 */
	private boolean decided(Scene s, Player me, Player live, String text, Player to, long now)
	{
		final Sense sense = PhantomTrialModel.sense(Step.LEAVE, text);
		// В просьбах вслух он говорит с толпой, а не с ним.
		if ((s.stage == Stage.BEG) && (to == null) && (sense != Sense.STAY))
		{
			return false;
		}
		if (sense == Sense.RUDE)
		{
			// Брань, отправленная раньше, чем он прочёл вопрос, — не ответ.
			if ((now - s.askedAt) >= time(PAUSE))
			{
				fail(s, me, live, s.stage == Stage.FOUND ? FAIL_REFUSE_LINES : FAIL_RUDE_LINES, now);
			}
			return true;
		}
		if (sense == Sense.LEAVE)
		{
			fail(s, me, live, s.stage == Stage.FOUND ? FAIL_REFUSE_LINES : FAIL_RUDE_LINES, now);
			return true;
		}
		s.since += now - s.askedAt;
		s.askedAt = 0;
		s.warned.remove("words");
		whisper(me, live, any(STAY_LINES));
		if ((s.stage == Stage.ASK) && (PhantomTrialModel.sense(Step.TALE, text) == Sense.PITY))
		{
			reply(me, live, s, text, now);
		}
		else if ((s.stage == Stage.FOUND) && (PhantomTrialModel.sense(Step.HELP, text) == Sense.AGREE))
		{
			answered(me, live, s, text, now);
		}
		return true;
	}

	/** За персонажем есть человек: отошёл сам (не автофарм) или пишет ({@link #heard}). */
	private static void watch(Scene s, Player live, long now)
	{
		if ((s.fromX == 0) && (s.fromY == 0))
		{
			s.fromX = live.getX();
			s.fromY = live.getY();
		}
		else if (!live.isAutoPlaying() && (Math.hypot(live.getX() - s.fromX, live.getY() - s.fromY) > 60))
		{
			s.fromX = live.getX();
			s.fromY = live.getY();
			acts(s, now);
		}
		else if (!live.isAutoPlaying() && (live.isAttackingNow() || live.isCastingNow()))
		{
			acts(s, now);
		}
	}

	private static void acts(Scene s, long now)
	{
		s.active = true;
		s.activeAt = now;
		s.acted = true;
	}

	private void go(Scene s, Stage stage, long now)
	{
		s.stage = stage;
		s.since = now;
		s.line = 0;
		s.nextLine = now + time(2000);
		s.path = null;
		s.askedAt = 0;
		s.warned.remove("words");
		s.warned.remove("crowd");
	}

	/** Поступок уже записан ({@link #win}): остались слова. */
	private void last(Scene s, String[] lines, long now)
	{
		s.last = lines;
		go(s, Stage.LAST, now);
	}

	/** Говорит по строке, с паузами. @return всё сказал */
	private boolean tell(Player me, Player live, Scene s, String[] lines, long now)
	{
		if (now < s.nextLine)
		{
			return false;
		}
		if (s.line >= lines.length)
		{
			return true;
		}
		whisper(me, live, lines[s.line++]);
		s.nextLine = now + time(LINE_GAP);
		return false;
	}

	private static String any(String[] lines)
	{
		return lines[Rnd.get(lines.length)];
	}

	/** Он говорит только тому, с кем пришёл: шёпотом. */
	private static void whisper(Player from, Player to, String line, Object... values)
	{
		if ((to != null) && to.isOnline())
		{
			to.sendPacket(new CreatureSay(from, ChatType.WHISPER, from.getName(), values.length == 0 ? PhantomSpeech.line(line) : PhantomSpeech.format(line, values)));
		}
	}

	private void waits(Player me, Player live, Scene s, long now)
	{
		PhantomOutcast.move(me, s.self, s.at, now);
		final long passed = now - s.since;
		watch(s, live, now);
		final boolean near = live.calculateDistance2D(s.at) <= ARRIVED;
		// Стоял здесь ещё до зова: пришёл ли он, видно только по первому шагу или слову.
		if (near && (!s.already || s.active))
		{
			synchronized (s.bond)
			{
				s.progress.came();
			}
			save(s, live);
			LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " came for task " + s.task + ".");
			go(s, switch (s.task)
			{
				case 1 -> s.progress.opened() ? Stage.STRIP : Stage.TALE;
				case 2 -> Stage.WALK;
				case 3 -> Stage.CHIEF;
				default -> s.progress.opened() ? Stage.LESSONS : Stage.ROAD;
			}, now);
			return;
		}
		if (passed > time(CALL_TIME))
		{
			if (s.active)
			{
				missed(s, me, live, MISSED_LINES, now);
			}
			else
			{
				end(s, live, IDLE, now);
			}
		}
		else if (!s.reminded && (passed > time(REMIND)))
		{
			s.reminded = true;
			whisper(me, live, any(HURRY_LINES));
		}
	}

	// ---------- Конец встречи ----------

	/** Не пришёл или ушёл: ещё не провал, но зовёт он только трижды. */
	private void missed(Scene s, Player me, Player live, String[] lines, long now)
	{
		final boolean enough;
		synchronized (s.bond)
		{
			enough = s.progress.missed(day());
			s.progress.later(in(NEXT_DAY, now));
		}
		save(s, live);
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " missed the call, " + s.progress.misses() + " of " + PhantomTrialModel.CALLS + ".");
		if (enough)
		{
			fail(s, me, live, FAIL_MISSED_LINES, now);
			return;
		}
		whisper(me, live, any(lines));
		close(s);
	}

	/** Прервалось не по вине живого: позовёт ещё раз. */
	private void end(Scene s, Player live, long wait, long now)
	{
		synchronized (s.bond)
		{
			s.progress.later(in(wait, now));
		}
		save(s, live);
		LOGGER.info(getClass().getSimpleName() + ": task " + s.task + " broke off at " + s.stage + ", he calls again in " + (wait / 60000) + " min.");
		if ((live != null) && (s.stage != Stage.CALL) && (s.stage != Stage.LESSONS))
		{
			final Player me = PhantomThanatos.getInstance().get();
			if (me != null)
			{
				whisper(me, live, any(BROKEN_LINES));
			}
		}
		close(s);
	}

	/** Задание пройдено — пишется сразу, до прощания: ушёл, вылетел, упал сервер — уже не важно. */
	private void win(Scene s, Player live, long wait, long now)
	{
		synchronized (s.bond)
		{
			s.progress.pass(in(wait, now));
		}
		save(s, live);
		s.done = true;
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " passed task " + s.task + ".");
	}

	private void close(Scene s)
	{
		s.actors.forEach((id, actor) ->
		{
			if (actor.came)
			{
				_released.add(id);
			}
		});
		s.actors.clear();
		if (s.novice != 0)
		{
			final Player novice = World.getPlayer(s.novice);
			final PhantomTemplate template = novice == null ? null : PhantomData.getInstance().getTemplate(novice.getName());
			if (template != null)
			{
				ThreadPool.execute(() -> PhantomManager.getInstance().despawnHunter(template));
			}
		}
		_scene = null;
		if (_task != null)
		{
			_task.cancel(false);
			_task = null;
		}
		final Player live = World.getPlayer(s.live);
		if (s.done && (s.task == 1) && (live != null))
		{
			payBack(live, s.bond, s.progress, System.currentTimeMillis(), ADENA | GOODS);
		}
		PhantomThanatos.getInstance().resume(s.done && (s.task == 1) && (_test == null) ? System.currentTimeMillis() + HOLIDAY : 0);
	}

	/** Провал: разочаровался и уходит с сервера навсегда. */
	private void fail(Scene s, Player me, Player live, String[] why, long now)
	{
		whisper(me, live, any(why));
		whisper(me, live, any(FAREWELL_LINES));
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " failed task " + s.task + " at " + s.stage + ": «" + why[0] + "».");
		close(s);
		ending(Ending.GONE, null, now);
	}

	private void ending(Ending ending, String name, long now)
	{
		_ending = ending;
		fate().ending(ending);
		story().save();
		LOGGER.info(getClass().getSimpleName() + ": the world ending is " + ending + ".");
		if (ending == Ending.GONE)
		{
			PhantomThanatos.getInstance().disable();
		}
		final String[] rumors = switch (ending)
		{
			case GONE -> GONE_RUMORS;
			case LONER -> LONER_RUMORS;
			case TAMED -> TAMED_RUMORS;
			default -> GUARD_RUMORS;
		};
		final String rumor = any(Arrays.stream(rumors).filter(line -> (name != null) || !line.contains("%s")).toArray(String[]::new));
		story().rumor(new String[]
		{
			rumor
		}, rumor.contains("%s") ? name : null, now);
	}

	// ---------- Слова и поступки живого ----------

	/**
	 * Живой сказал вслух рядом или шепнул ему либо нубу.
	 * @param to кому шепнул; {@code null} — вслух
	 * @return разобрано здесь, другим отвечать незачем
	 */
	boolean heard(Player live, String text, Player to)
	{
		final Scene seen = _scene;
		if ((seen == null) || (seen.live != live.getObjectId()) || ((to != null) && (to.getObjectId() != seen.novice) && !PhantomThanatos.is(to)))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		acts(seen, now);
		synchronized (this)
		{
			final Scene s = _scene;
			final Player me = PhantomThanatos.getInstance().get();
			if ((s != seen) || (me == null) || ((to == null) && (me.calculateDistance3D(live) > HEAR)))
			{
				return false;
			}
			if ((s.askedAt != 0) && decided(s, me, live, text, to, now))
			{
				return true;
			}
			switch (s.stage)
			{
				case CALL ->
				{
					if (to != null)
					{
						whisper(me, live, any(WAITING_LINES));
					}
					return to != null;
				}
				case ASK ->
				{
					reply(me, live, s, text, now);
					return true;
				}
				case BEG ->
				{
					return begged(me, live, s, text, to, now);
				}
				case WINDOW, STRIKE ->
				{
					if (s.task == 2)
					{
						choice(me, live, s, text, now);
					}
					return true;
				}
				case WALK, MEET ->
				{
					// Сказал раньше, чем он договорил, или ещё по дороге: ближайшего отпустит.
					if (!s.done && (PhantomTrialModel.sense(s.stage == Stage.WALK ? Step.WALK : Step.MEET, text) == Sense.STOP))
					{
						if (!s.mercy)
						{
							whisper(me, live, any(HEARD_LINES));
						}
						s.mercy = true;
						return true;
					}
					return to != null;
				}
				case FOUND ->
				{
					answered(me, live, s, text, now);
					return true;
				}
				case LESSONS ->
				{
					return taught(live, s, text, now);
				}
				default ->
				{
					return to != null;
				}
			}
		}
	}

	/** Убить или нет: «нет» — отпускает, «давай» — молчит, непонятное — переспрашивает и ждёт заново. */
	private void choice(Player me, Player live, Scene s, String text, long now)
	{
		final Sense sense = PhantomTrialModel.sense(Step.STOP, text);
		if (sense == Sense.STOP)
		{
			spare(me, live, s, now);
		}
		else if ((sense == Sense.NOTHING) && (s.doubts < DOUBTS) && (text.chars().filter(Character::isLetter).count() >= 2))
		{
			s.doubts++;
			PhantomOutcast.stop(me);
			go(s, Stage.WINDOW, now);
			whisper(me, live, any(DOUBT_LINES));
		}
	}

	private void reply(Player me, Player live, Scene s, String text, long now)
	{
		if (text.chars().filter(Character::isLetter).count() < 2)
		{
			return;
		}
		s.since = now;
		final Sense sense = PhantomTrialModel.sense(Step.TALE, text);
		if (sense == Sense.RUDE)
		{
			offended(s, me, live, RUDE_LINES, now);
			return;
		}
		s.replies++;
		if (sense == Sense.PITY)
		{
			s.pity = true;
		}
		else
		{
			// Слово не из списка: по смыслу рассудят мозги, без них — ещё одна попытка.
			judge(me, live, "judge_pity", text, () ->
			{
				if ((_scene == s) && (s.stage == Stage.ASK))
				{
					s.pity = true;
					told(me, live, s);
				}
			});
		}
		if (told(me, live, s))
		{
			return;
		}
		if (s.replies >= 6)
		{
			missed(s, me, live, COLD_LINES, now);
			return;
		}
		whisper(me, live, MORE_LINES[(s.replies - 1) % MORE_LINES.length]);
	}

	private boolean told(Player me, Player live, Scene s)
	{
		if (!s.pity || (s.replies < 2))
		{
			return false;
		}
		synchronized (s.bond)
		{
			s.progress.open();
		}
		save(s, live);
		go(s, Stage.STRIP, System.currentTimeMillis());
		return true;
	}

	/** Мозги судят по смыслу; выключены — не судит никто. */
	private void judge(Player me, Player live, String what, String text, Runnable yes)
	{
		PhantomThanatos.voice(me, what, live, text, 0, answer ->
		{
			if (answer.toLowerCase().startsWith("да") || answer.toLowerCase().startsWith("yes"))
			{
				synchronized (this)
				{
					yes.run();
				}
			}
		}, () ->
		{
			// Решают слова.
		});
	}

	/**
	 * Живой ударил пешку ({@code PhantomHunterManager.onDamaged}) или её бьёт он сам.
	 * @return удар по сцене: сдачи не давать
	 */
	boolean struck(Player pawn, Player enemy)
	{
		final Scene seen = _scene;
		if ((seen == null) || !plays(pawn))
		{
			return false;
		}
		if (PhantomThanatos.is(enemy))
		{
			return true;
		}
		final boolean duel = seen.stage == Stage.DUEL;
		final boolean live = enemy.getObjectId() == seen.live;
		if (!duel && (!live || (seen.stage != Stage.BEG)))
		{
			return false;
		}
		synchronized (this)
		{
			final Player me = PhantomThanatos.getInstance().get();
			if ((_scene != seen) || (me == null) || (seen.pausedAt != 0))
			{
				return duel;
			}
			final long now = System.currentTimeMillis();
			// Нарочно — это когда цель живого и есть тот, кого он бьёт; остальное — задел.
			final boolean aimed = live && (enemy.getTarget() == pawn);
			if (!duel)
			{
				if (aimed && again(seen, me, enemy, "bully", WARN_LINES, now))
				{
					missed(seen, me, enemy, SPOILED_LINES, now);
				}
				return false;
			}
			if (aimed && again(seen, me, enemy, "chief", ASIDE_LINES, now))
			{
				fail(seen, me, enemy, FAIL_MEDDLE_LINES, now);
				return true;
			}
			if (seen.meddled == 0)
			{
				seen.meddled = now;
			}
			else if ((now - seen.meddled) > DUEL_LIMIT)
			{
				// Мешают без конца: честного боя сегодня не будет.
				PhantomOutcast.stop(me);
				end(seen, World.getPlayer(seen.live), SOON, now);
				return true;
			}
			// Чужой удар победу не приносит: оба снова целые, и Главный на обидчика не отвлекается.
			level(me, pawn);
			seen.since = now;
			return true;
		}
	}

	/**
	 * Живой ударил его самого ({@code PhantomOutcast.forgives}).
	 * @return разобрано здесь: на встрече задеть его не вина, нападение — удар, когда цель живого он сам; бить дальше после предупреждения — провал
	 */
	boolean hit(Player live, Player me)
	{
		final Scene seen = _scene;
		if ((seen == null) || (seen.live != live.getObjectId()))
		{
			return false;
		}
		synchronized (this)
		{
			if ((_scene == seen) && !seen.done && (seen.pausedAt == 0) && (live.getTarget() == me))
			{
				final long now = System.currentTimeMillis();
				if (again(seen, me, live, "him", HANDS_LINES, now))
				{
					fail(seen, me, live, FAIL_HIT_LINES, now);
				}
			}
		}
		return true;
	}

	/** Он убил ({@code PhantomOutcast.killed}): тик мог бы не застать тело. */
	void killed(Player victim)
	{
		final Scene s = _scene;
		// Пока живого нет, ничего не считается: он не мог его остановить.
		if ((s != null) && (s.pausedAt == 0) && (victim.getObjectId() == s.face))
		{
			s.slain = s.face;
		}
	}

	/** Тик участника-пешки, из {@code PhantomOutcast.drive}. */
	PhantomEvents.Drive drive(Player player, long now, boolean called)
	{
		final int id = player.getObjectId();
		final Test test = _test;
		if ((test != null) && (id == test.live))
		{
			PhantomOutcast.stopHunting(player);
			return PhantomEvents.Drive.FIGHTS;
		}
		if (_released.remove(id))
		{
			return called || PhantomOutcast.busy(player) ? PhantomEvents.Drive.NONE : PhantomEvents.Drive.DONE;
		}
		final Scene s = _scene;
		final Actor actor = s == null ? null : s.actors.get(id);
		if (actor == null)
		{
			return PhantomEvents.Drive.NONE;
		}
		// Главный в честном бою на чужие дела не отвлекается.
		final boolean busy = (called && ((s.stage != Stage.DUEL) || (id != s.face))) || PhantomOutcast.busy(player);
		if (actor.leaving || busy)
		{
			s.actors.remove(id, actor);
			return actor.came && !busy ? PhantomEvents.Drive.DONE : PhantomEvents.Drive.NONE;
		}
		if (now < actor.from)
		{
			return PhantomEvents.Drive.NONE;
		}
		PhantomOutcast.stopHunting(player);
		if ((s.stage == Stage.DUEL) && (id == s.face))
		{
			final Player me = PhantomThanatos.getInstance().get();
			if ((me != null) && (s.pausedAt == 0) && !player.isCastingNow())
			{
				PhantomCompanionManager.fight(player, me);
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		final Player live = s.task == 1 ? World.getPlayer(s.live) : null;
		PhantomOutcast.move(player, actor, live != null ? live.getLocation() : s.at, now);
		return PhantomEvents.Drive.FIGHTS;
	}

	/** Позвать: сначала тех, кто и правда травил, потом любых подходящих, последними — обычных. */
	private List<Player> cast(Player me, Attitude attitude, Set<String> skip, long now)
	{
		final List<Player> cast = new ArrayList<>();
		for (Attitude kind : new Attitude[]
		{
			attitude,
			Attitude.PLAIN
		})
		{
			for (Player player : story().pick(_residents, me, kind, now))
			{
				if (!skip.contains(player.getName()) && !cast.contains(player) && !player.getName().equals(story().world().chief()))
				{
					cast.add(player);
				}
			}
		}
		return cast;
	}

	private static Player came(Scene s, int id)
	{
		final Actor actor = s.actors.get(id);
		return (actor != null) && actor.came && !actor.leaving ? World.getPlayer(id) : null;
	}

	// ---------- Первое задание ----------

	private static boolean stripped(Player live)
	{
		return Arrays.stream(CLOTHES).allMatch(slot -> live.getInventory().getPaperdollItem(slot) == null);
	}

	/** Минута на то, чтобы раздеться; всю минуту он бегает вокруг. */
	private void strip(Player me, Player live, Scene s, long now)
	{
		if (s.line == 0)
		{
			tell(me, live, s, STRIP_LINES, now);
			s.since = now;
			s.active = false;
			s.fromX = live.getX();
			s.fromY = live.getY();
			s.worn.clear();
			Arrays.stream(CLOTHES).filter(slot -> live.getInventory().getPaperdollItem(slot) != null).forEach(s.worn::add);
			return;
		}
		if (stripped(live))
		{
			go(s, Stage.BEG, now);
			return;
		}
		if (!me.isMoving())
		{
			me.setRunning();
			PhantomHunterManager.runTo(me, new Location(live.getX() + Rnd.get(-150, 150), live.getY() + Rnd.get(-150, 150), live.getZ()));
		}
		// Снял хоть что-то после просьбы. Пустой слот сам по себе ничего не значит: роба занимает и штаны.
		if (!s.active && s.worn.stream().anyMatch(slot -> live.getInventory().getPaperdollItem(slot) == null))
		{
			acts(s, now);
		}
		if (!s.active)
		{
			// Минута — для того, кто за клавиатурой. Ни шага, ни слова — его здесь нет.
			if ((now - s.since) > time(STRIP_TIME * 2))
			{
				missed(s, me, live, MISSED_LINES, now);
			}
			return;
		}
		if (s.line == 1)
		{
			s.line++;
			s.since = now;
		}
		if ((now - s.since) > time(STRIP_TIME))
		{
			fail(s, me, live, FAIL_STRIP_LINES, now);
		}
		else if ((s.line == 2) && ((now - s.since) > time(STRIP_TIME / 2)))
		{
			s.line++;
			whisper(me, live, any(NUDGE_LINES));
		}
	}

	private void beg(Player me, Player live, Scene s, long now)
	{
		if (!s.invited)
		{
			s.invited = true;
			int i = 0;
			for (Player player : cast(me, Attitude.EVIL, Set.of(), now))
			{
				if (i >= PhantomTrialModel.BULLIES)
				{
					break;
				}
				s.actors.put(player.getObjectId(), new Actor(Role.EVIL, now + time(20000 + (i++ * BULLY_GAP))));
			}
			LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " begs, " + i + " come to mock.");
		}
		// Сам отходит: просит живой один.
		PhantomOutcast.move(me, s.self, new Location(s.at.getX() - 350, s.at.getY() - 250, s.at.getZ()), now);
		tell(me, live, s, BEG_LINES, now);
		if (!stripped(live) && (now >= s.nagAt))
		{
			s.nagAt = now + time(30000);
			whisper(me, live, any(DRESSED_LINES));
		}
		mock(live, s, now);
		if (!s.half && (s.pleas.count() >= (PhantomTrialModel.PLEAS / 2)))
		{
			s.half = true;
			whisper(me, live, any(HALF_LINES));
		}
		// Кто не дошёл за три минуты, уже не придёт.
		s.actors.entrySet().removeIf(entry -> !entry.getValue().came && (now > (entry.getValue().from + 15000 + time(180000))));
		if ((s.pleas.count() >= PhantomTrialModel.PLEAS) && s.actors.values().stream().allMatch(actor -> actor.leaving))
		{
			// Выдержал: это уже его, что бы ни случилось дальше.
			win(s, live, HOLIDAY, now);
			go(s, Stage.ALMS, now);
			almsgiver(me, live, s, now);
		}
		else if ((now - s.since) > BEG_LIMIT)
		{
			missed(s, me, live, COLD_LINES, now);
		}
	}

	private void mock(Player live, Scene s, long now)
	{
		if (now < s.nextMock)
		{
			return;
		}
		s.nextMock = now + time(6000);
		Player speaker = null;
		Actor least = null;
		for (Map.Entry<Integer, Actor> entry : s.actors.entrySet())
		{
			final Player player = came(s, entry.getKey());
			if ((player != null) && (player.calculateDistance2D(live) < 400) && ((least == null) || (entry.getValue().said < least.said)))
			{
				speaker = player;
				least = entry.getValue();
			}
		}
		if (speaker != null)
		{
			PhantomOutcast.say(speaker, BULLY_LINES);
			PhantomOutcast.gesture(speaker, 10);
			least.leaving = ++least.said >= 3;
		}
	}

	/** Просит — в счёт; огрызнулся — провал. */
	private boolean begged(Player me, Player live, Scene s, String text, Player to, long now)
	{
		if (to != null)
		{
			// Шёпотом — ему самому.
			if (PhantomTrialModel.sense(Step.TALE, text) == Sense.RUDE)
			{
				offended(s, me, live, RUDE_LINES, now);
			}
			return true;
		}
		final Sense sense = PhantomTrialModel.sense(Step.BEG, text);
		if (sense == Sense.SNAP)
		{
			if (again(s, me, live, "crowd", WARN_LINES, now))
			{
				missed(s, me, live, SPOILED_LINES, now);
			}
			return true;
		}
		if (stripped(live) && s.pleas.accept(text, now, time(PLEA_GAP)))
		{
			return true;
		}
		if (sense != Sense.PLEA)
		{
			// Мозги могут ошибиться, а уходит он навсегда: по их слову он только предупреждает.
			judge(me, live, "judge_snap", text, () ->
			{
				if ((_scene == s) && (s.stage == Stage.BEG))
				{
					again(s, me, live, "crowd", WARN_LINES, System.currentTimeMillis());
				}
			});
		}
		return true;
	}

	/** Кто подойдёт с милостыней: деньги и соски он отдаёт из своего кошелька через кассу. */
	private void almsgiver(Player me, Player live, Scene s, long now)
	{
		final Set<String> busy = new HashSet<>();
		s.actors.keySet().forEach(id ->
		{
			final Player player = World.getPlayer(id);
			if (player != null)
			{
				busy.add(player.getName());
			}
		});
		final Player kind = cast(me, Attitude.KIND, busy, now).stream().findFirst().orElse(null);
		if (kind == null)
		{
			return;
		}
		s.face = kind.getObjectId();
		s.actors.put(s.face, new Actor(Role.KIND, now));
		s.nextLine = now + time(4000);
		give(kind, live, s, now);
	}

	/** Первый добрый: даёт денег, соски и совет. */
	private void alms(Player me, Player live, Scene s, long now)
	{
		final Player kind = came(s, s.face);
		if ((kind != null) && (kind.calculateDistance2D(live) < 400) && (now >= s.nextLine) && !_giving)
		{
			s.nextLine = now + time(6000);
			if (s.line++ == 0)
			{
				PhantomOutcast.say(kind, new String[]
				{
					ALMS_LINES[s.alms]
				});
				payBack(live, s.bond, s.progress, now, GOODS);
				return;
			}
			if (s.line == 2)
			{
				PhantomOutcast.say(kind, ADVICE_LINES);
				return;
			}
			s.actors.get(s.face).leaving = true;
		}
		if ((s.face == 0) || (s.line > 2) || (now > (s.since + 90000)))
		{
			payBack(live, s.bond, s.progress, now, ADENA | GOODS);
			last(s, s.bond.adena() > 0 ? GIFT_LINES : POOR_GIFT_LINES, now);
		}
	}

	/**
	 * Милостыня и соски по цене магазина — один взнос в кассу: живому деньги, магазину плата за соски, и той же транзакцией запись, что соски ему причитаются.
	 * Упал сервер посередине — {@link #recover} доведёт до конца или касса вернёт взнос пешке.
	 */
	private void give(Player kind, Player live, Scene s, long now)
	{
		final long purse = kind.getAdena();
		final long amount = Math.min(ALMS_MAX, purse / ALMS_PART);
		if (!PhantomEscrow.ready() || (amount < ALMS_MIN))
		{
			return;
		}
		final int shot = PhantomHunterOutfit.ordinaryShot(live);
		final long price = PhantomHunterOutfit.price(shot);
		final long count = PhantomTrialModel.shots(purse - amount, price, SHOTS, PACK);
		synchronized (s.bond)
		{
			s.progress.plan(shot, count, count * price);
		}
		save(s, live);
		_giving = true;
		ThreadPool.execute(() ->
		{
			try
			{
				synchronized (PhantomEscrow.DESK)
				{
					PhantomEscrow.create();
					if (PhantomEscrow.hold(kind, amount + (count * price), ALMS, live.getObjectId(), live.getName(), now + 86400000L, now))
					{
						s.alms = count > 0 ? 2 : 1;
						recover(live, s.bond, s.progress, now);
					}
					else
					{
						synchronized (s.bond)
						{
							s.progress.gift(0);
						}
					}
				}
				story().save(live, s.bond);
				LOGGER.info(getClass().getSimpleName() + ": " + kind.getName() + " gives " + live.getName() + (s.alms == 0 ? " nothing" : " " + amount + " adena and " + count + " shots bought for " + (count * price)) + ".");
			}
			catch (Exception e)
			{
				PhantomEscrow.warn("could not hand over the alms", e);
			}
			finally
			{
				_giving = false;
			}
		});
	}

	/** Закрыть взнос доброй пешки; нет его в кассе — значит, не дошёл, и подарка не будет. Под {@link PhantomEscrow#DESK}. */
	private static void recover(Player live, Bond bond, Progress progress, long now) throws Exception
	{
		for (PhantomEscrow.Deal deal : PhantomEscrow.open(ALMS))
		{
			if (deal.subject() != live.getObjectId())
			{
				continue;
			}
			final long cost = progress.cost();
			final String owed;
			synchronized (bond)
			{
				progress.gift(progress.count() > 0 ? Progress.OWED : 0);
				owed = bond.encode();
			}
			try
			{
				PhantomEscrow.settle(deal.id(), (con, total) ->
				{
					final List<PhantomEscrow.Share> shares = new ArrayList<>();
					shares.add(new PhantomEscrow.Share(live.getObjectId(), live.getName(), total - cost));
					if (cost > 0)
					{
						shares.add(new PhantomEscrow.Share(PhantomEscrow.SHOP, "shots", cost));
					}
					return shares;
				}, true, now, con -> write(con, live, owed));
			}
			catch (Exception e)
			{
				synchronized (bond)
				{
					progress.gift(Progress.PLANNED);
				}
				throw e;
			}
			return;
		}
		// Сделки нет: либо взнос не дошёл, либо расчёт прошёл, а ответ потерялся. Во втором случае соски уже оплачены.
		final Boolean owed = stored(live, saved -> saved.gift() == Progress.OWED);
		if (owed == null)
		{
			throw new SQLException("the gift is unknown until the database answers");
		}
		synchronized (bond)
		{
			progress.gift(owed ? Progress.OWED : 0);
		}
	}

	/**
	 * Отдаёт, что причитается: ровно ту адену, что живой дал ему в детстве, и соски, купленные доброй пешкой. Отметка «отдано» ложится одной транзакцией с аденой или вещью:
	 * дважды не отдаст и не потеряет. Не вышло сейчас (обмен, полная сумка) — попробует через минуту.
	 * @param what что отдать сейчас; 0 — всё, что осталось, не чаще раза в минуту
	 */
	private void payBack(Player live, Bond bond, Progress progress, long now, int what)
	{
		final boolean adena = !progress.paid(ADENA) && ((what == 0) || ((what & ADENA) != 0));
		final boolean goods = (progress.gift() != 0) && ((what == 0) || ((what & GOODS) != 0));
		if ((progress.task() < 2) || (!adena && !goods) || _paying || _giving || ((what == 0) && (now < _payAt)) || !PhantomEscrow.ready())
		{
			return;
		}
		_payAt = now + 60000;
		_paying = true;
		ThreadPool.execute(() ->
		{
			try
			{
				if (goods)
				{
					synchronized (PhantomEscrow.DESK)
					{
						PhantomEscrow.create();
						if (progress.gift() == Progress.PLANNED)
						{
							recover(live, bond, progress, now);
						}
						PhantomEscrow.tell(PhantomEscrow.payOut(now));
					}
				}
				if (goods && (progress.gift() == Progress.OWED))
				{
					final int item = progress.item();
					final long count = progress.count();
					final long cost = progress.cost();
					pay(live, bond, count + " shots", () -> progress.gift(0), () ->
					{
						progress.plan(item, count, cost);
						progress.gift(Progress.OWED);
					}, stored -> stored.gift() == 0, work -> PhantomCompat.goods(live, null, 0, item, count, work));
				}
				if (adena)
				{
					final long amount = bond.adena();
					pay(live, bond, amount + " adena", () -> progress.pay(ADENA, true), () -> progress.pay(ADENA, false), stored -> stored.paid(ADENA), work -> (amount <= 0) || PhantomCompat.wallet(live, amount, work));
				}
			}
			catch (Exception e)
			{
				PhantomEscrow.warn("could not give back what he owes", e);
			}
			finally
			{
				_paying = false;
			}
		});
	}

	private void pay(Player live, Bond bond, String what, Runnable mark, Runnable unmark, Predicate<Progress> marked, Predicate<PhantomEscrow.Work> transfer)
	{
		final String paid;
		synchronized (bond)
		{
			mark.run();
			paid = bond.encode();
		}
		final Boolean known = transfer.test(con -> write(con, live, paid)) ? Boolean.TRUE : stored(live, marked);
		// Исход неизвестен, сумка ждёт базу: запись, скорее всего, прошла, и снятая отметка отдала бы второй раз. Точный отказ — ничего не менялось, попробуем позже.
		final boolean done = PhantomTownStop.needsReload(live) || Boolean.TRUE.equals(known);
		if (!done)
		{
			synchronized (bond)
			{
				unmark.run();
			}
		}
		story().save(live, bond);
		LOGGER.info(getClass().getSimpleName() + ": " + what + " to " + live.getName() + ": " + (done ? "given" : "not now") + ".");
	}

	private static void write(Connection con, Player live, String bond) throws SQLException
	{
		try (PreparedStatement ps = con.prepareStatement(WRITE_BOND))
		{
			ps.setInt(1, live.getObjectId());
			ps.setString(2, BOND);
			ps.setString(3, bond);
			ps.executeUpdate();
		}
	}

	/** Отказ бывает и после потерянного ответа базы: правду знает только она. {@code null} — не ответила. */
	private static Boolean stored(Player live, Predicate<Progress> marked)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(READ_BOND))
		{
			ps.setInt(1, live.getObjectId());
			ps.setString(2, BOND);
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() && marked.test(new Progress(new Bond(rs.getString(1)).row()));
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomTrial.class.getSimpleName() + ": could not read whether the gift was given; will ask again.", e);
			return null;
		}
	}

	// ---------- Второе задание ----------

	/** Ведёт: идёт к точке, отставшего ждёт. @return оба на месте */
	private boolean lead(Player me, Player live, Scene s, Location to, long now)
	{
		final boolean near = me.calculateDistance2D(live) <= LAG;
		if (me.calculateDistance2D(to) <= 400)
		{
			return near;
		}
		if ((_test != null) && (s.progress.faces() > 0))
		{
			// Самопроверке хватит пройти пешком один перегон.
			me.teleToLocation(to, true);
			return false;
		}
		if (!near)
		{
			if (me.isMoving())
			{
				PhantomOutcast.stop(me);
			}
			s.movedAt = now;
			if (now >= s.nagAt)
			{
				s.nagAt = now + time(45000);
				whisper(me, live, any(LAG_LINES));
			}
			return false;
		}
		if ((me.getX() != s.lastX) || (me.getY() != s.lastY))
		{
			s.lastX = me.getX();
			s.lastY = me.getY();
			s.movedAt = now;
		}
		if (s.path == null)
		{
			s.path = PhantomThanatos.plan(me.getX(), me.getY(), me.getZ(), to, me.getInstanceId());
			s.pathStep = 0;
			s.movedAt = now;
			if (s.path == null)
			{
				s.path = List.of(to);
			}
		}
		if ((now - s.movedAt) > 20000)
		{
			// Ногами не пройти: ждёт там, живой догоняет сам.
			whisper(me, live, "тут не пройти. я уже там: %s", PhantomText.spotName(s.route.isEmpty() ? "" : stop(s.route, s.task == 2 ? s.progress.faces() : 0).name));
			LOGGER.info(getClass().getSimpleName() + ": he cannot walk to " + to + ", appears there.");
			PhantomOutcast.stop(me);
			me.teleToLocation(to, true);
			s.movedAt = now;
			return false;
		}
		boolean turn = false;
		if (me.calculateDistance2D(s.path.get(s.pathStep)) < 120)
		{
			turn = true;
			if (++s.pathStep >= s.path.size())
			{
				s.path = List.of(to);
				s.pathStep = 0;
			}
		}
		if (turn || !me.isMoving())
		{
			me.setRunning();
			me.getAI().setIntentionMoveTo(s.path.get(s.pathStep));
		}
		return false;
	}

	private void walk(Player me, Player live, Scene s, long now)
	{
		final int index = s.progress.faces();
		if ((index >= PhantomTrialModel.FACES) || s.route.isEmpty())
		{
			final int kills = s.progress.kills();
			LOGGER.info(getClass().getSimpleName() + ": seven faces, " + kills + " killed.");
			if (!s.done)
			{
				win(s, live, AFTER_FACES, now);
			}
			last(s, new String[]
			{
				PhantomSpeech.format("его зовут %s. всех собирал он", story().world().chief()),
				PhantomTrialModel.blood(kills) ? "теперь я знаю, за кем иду. это он за всё ответит" : "странно. столько искал, а злости уже меньше. надо подумать",
				"найду его и позову тебя"
			}, now);
			return;
		}
		if ((index == 0) && !tell(me, live, s, WALK_LINES, now))
		{
			return;
		}
		s.at = stop(s.route, index).entry;
		if (lead(me, live, s, s.at, now))
		{
			s.face = 0;
			s.slain = 0;
			go(s, Stage.MEET, now);
		}
	}

	/** Кто на этот раз: по порядку обид; шестой — тот, кого живой знает сам. */
	private Player face(Player me, Player live, Scene s, int index, long now)
	{
		final Set<String> met = s.progress.met();
		final List<Player> faces = new ArrayList<>();
		for (String name : PhantomOutcastModel.byCount(story().foes()))
		{
			final Player player = PhantomOutcast.resident(_residents, name);
			if ((player != null) && !name.equals(story().world().chief()) && !met.contains(name) && PhantomOutcast.ready(player, now))
			{
				faces.add(player);
			}
		}
		if (index == 5)
		{
			for (Player player : faces)
			{
				if (PhantomRelations.getInstance().isFriend(player, live))
				{
					return player;
				}
			}
		}
		if (faces.isEmpty())
		{
			faces.addAll(cast(me, Attitude.EVIL, met, now));
		}
		return faces.isEmpty() ? null : faces.get(0);
	}

	private void meet(Player me, Player live, Scene s, long now)
	{
		final int index = s.progress.faces();
		if (s.face == 0)
		{
			final Player face = face(me, live, s, index, now);
			if (face == null)
			{
				skip(s, live, now);
				return;
			}
			s.face = face.getObjectId();
			s.actors.put(s.face, new Actor(Role.EVIL, now));
			if (index == 0)
			{
				// Гопник не один: дружок и тот, кого трясут.
				final List<Player> extra = cast(me, Attitude.EVIL, Set.of(face.getName()), now);
				if (extra.size() > 1)
				{
					s.actors.put(extra.get(0).getObjectId(), new Actor(Role.EVIL, now));
					final Player robbed = extra.stream().min(Comparator.comparingInt(Player::getLevel)).get();
					s.actors.put(robbed.getObjectId(), new Actor(Role.KIND, now));
				}
			}
			return;
		}
		final Player face = came(s, s.face);
		if ((face == null) || (face.calculateDistance2D(s.at) > 500))
		{
			if ((now - s.since) > 60000)
			{
				skip(s, live, now);
			}
			return;
		}
		if (now < s.nextLine)
		{
			return;
		}
		s.nextLine = now + time(LINE_GAP);
		switch (s.line++)
		{
			case 0 -> whisper(me, live, SHOW_LINES[index], face.getName());
			case 1 ->
			{
				for (Map.Entry<Integer, Actor> entry : s.actors.entrySet())
				{
					final Player robbed = entry.getValue().role == Role.KIND ? came(s, entry.getKey()) : null;
					if (robbed != null)
					{
						PhantomOutcast.say(robbed, ROBBED_LINES);
					}
				}
				PhantomOutcast.say(face, new String[]
				{
					FACE_LINES[index]
				});
			}
			default ->
			{
				if (s.mercy)
				{
					s.mercy = false;
					spare(me, live, s, now);
					return;
				}
				whisper(me, live, any(HATE_LINES));
				s.between = 0;
				go(s, Stage.WINDOW, now);
			}
		}
	}

	/** Встреча не сложилась: идут дальше, крови на нём нет. */
	private void skip(Scene s, Player live, long now)
	{
		LOGGER.info(getClass().getSimpleName() + ": face " + (s.progress.faces() + 1) + " did not come.");
		next(s, live, null, false, now);
	}

	private void next(Scene s, Player live, Player face, boolean killed, long now)
	{
		s.doubts = 0;
		synchronized (s.bond)
		{
			s.progress.face(face == null ? null : face.getName(), killed);
		}
		save(s, live);
		if (s.progress.faces() >= PhantomTrialModel.FACES)
		{
			win(s, live, AFTER_FACES, now);
		}
		s.actors.values().forEach(actor -> actor.leaving = true);
		s.face = 0;
		go(s, Stage.WALK, now);
		s.nextLine = now + time(LINE_GAP);
	}

	private void window(Player me, Player live, Scene s, long now)
	{
		final Player face = came(s, s.face);
		if (face == null)
		{
			next(s, live, World.getPlayer(s.face), false, now);
			return;
		}
		s.between = PhantomTrialModel.between(live.getX(), live.getY(), me.getX(), me.getY(), face.getX(), face.getY()) ? s.between + 1 : 0;
		if (s.between >= 3)
		{
			spare(me, live, s, now);
		}
		else if ((now - s.since) > time(WINDOW))
		{
			go(s, Stage.STRIKE, now);
		}
	}

	private void strike(Player me, Player live, Scene s, long now)
	{
		final Player face = World.getPlayer(s.face);
		if (s.slain == s.face)
		{
			PhantomOutcast.stop(me);
			if (s.task == 3)
			{
				ending(Ending.LONER, story().world().chief(), now);
				win(s, live, 0, now);
				last(s, LONER_LINES, now);
				return;
			}
			whisper(me, live, any(SLAIN_LINES));
			LOGGER.info(getClass().getSimpleName() + ": he killed " + (face == null ? "a face" : face.getName()) + ", " + live.getName() + " did not stop him.");
			next(s, live, face, true, now);
			return;
		}
		if ((face == null) || face.isDead())
		{
			// Моб, чужой ПК, вышел из мира: на нём этой крови нет.
			PhantomOutcast.stop(me);
			if (s.task == 3)
			{
				end(s, live, SOON, now);
				return;
			}
			next(s, live, face, false, now);
			return;
		}
		if ((now - s.since) > STRIKE_LIMIT)
		{
			if (s.task == 3)
			{
				end(s, live, SOON, now);
				return;
			}
			next(s, live, face, false, now);
			return;
		}
		PhantomThanatos.getInstance().strike(me, face);
	}

	private void spare(Player me, Player live, Scene s, long now)
	{
		final Player face = came(s, s.face);
		if ((face == null) || (s.slain == s.face) || face.isDead())
		{
			return;
		}
		PhantomOutcast.stop(me);
		whisper(me, live, any(SPARED_LINES));
		PhantomOutcast.say(face, ESCAPE_LINES);
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " stopped him, " + face.getName() + " lives.");
		next(s, live, face, false, now);
	}

	// ---------- Третье задание ----------

	private void chiefTalk(Player me, Player live, Scene s, long now)
	{
		if (s.face == 0)
		{
			final Player chief = chief(now);
			if (chief == null)
			{
				end(s, live, SOON, now);
				return;
			}
			s.face = chief.getObjectId();
			s.actors.put(s.face, new Actor(Role.EVIL, now));
			return;
		}
		PhantomOutcast.move(me, s.self, s.at, now);
		final Player chief = came(s, s.face);
		if ((chief == null) || (chief.calculateDistance2D(s.at) > 500))
		{
			if ((now - s.since) > 90000)
			{
				end(s, live, SOON, now);
			}
			return;
		}
		if (now < s.nextLine)
		{
			return;
		}
		s.nextLine = now + time(LINE_GAP);
		final String[] mine = PhantomTrialModel.blood(s.progress.kills()) ? BLOOD_LINES : HONOR_LINES;
		if (s.line >= (mine.length * 2))
		{
			level(me, chief);
			go(s, PhantomTrialModel.blood(s.progress.kills()) ? Stage.STRIKE : Stage.DUEL, now);
			return;
		}
		if ((s.line % 2) == 0)
		{
			PhantomOutcast.say(chief, new String[]
			{
				CHIEF_LINES[s.line / 2]
			});
		}
		else
		{
			whisper(me, live, mine[s.line / 2]);
		}
		s.line++;
	}

	private static double health(Player player)
	{
		return player.isDead() ? 0 : player.getCurrentHp() / Math.max(1, player.getMaxHp());
	}

	/** Честный бой: без банок, до четверти здоровья. */
	private void duel(Player me, Player live, Scene s, long now)
	{
		final Player chief = World.getPlayer(s.face);
		final String name = story().world().chief();
		final boolean dead = s.slain == s.face;
		if (!dead && ((chief == null) || chief.isDead() || (came(s, s.face) == null) || (chief.calculateDistance2D(me) > LOST_SIGHT)))
		{
			// Вышел из мира, его добил кто-то чужой или увели с арены: это не победа и не поражение.
			PhantomOutcast.stop(me);
			end(s, live, SOON, now);
			return;
		}
		final double his = dead ? 0 : health(chief);
		final double mine = health(me);
		final boolean late = (now - s.since) > DUEL_LIMIT;
		if ((his <= PhantomTrialModel.BEATEN) || (late && (his < mine)))
		{
			PhantomOutcast.stop(me);
			if (!dead)
			{
				PhantomOutcast.stop(chief);
				PhantomOutcast.say(chief, BEATEN_LINES);
			}
			s.actors.values().forEach(actor -> actor.leaving = true);
			LOGGER.info(getClass().getSimpleName() + ": he beat " + name + " in a fair fight" + (dead ? ", to death" : "") + ".");
			// «Не добил» — только если и правда не добил.
			ending(Ending.TAMED, dead ? null : name, now);
			win(s, live, AFTER_CHIEF, now);
			last(s, TAMED_LINES, now);
			return;
		}
		if ((mine <= PhantomTrialModel.BEATEN) || late)
		{
			PhantomOutcast.stop(me);
			if (chief != null)
			{
				PhantomOutcast.stop(chief);
			}
			whisper(me, live, any(LOST_LINES));
			LOGGER.info(getClass().getSimpleName() + ": he lost to " + name + ", again in a week.");
			synchronized (s.bond)
			{
				s.progress.later(in(REMATCH, now));
			}
			save(s, live);
			close(s);
			return;
		}
		PhantomThanatos.getInstance().strike(me, chief);
	}

	// ---------- Четвёртое задание ----------

	private void road(Player me, Player live, Scene s, long now)
	{
		tell(me, live, s, ROAD_LINES, now);
		if (s.route.isEmpty())
		{
			final HuntSpot spot = spotFor(live.getLevel());
			if (spot == null)
			{
				end(s, live, SOON, now);
				return;
			}
			s.route = List.of(spot);
			s.at = spot.entry;
		}
		if (lead(me, live, s, s.at, now))
		{
			summon(s, live, s.at, true);
			go(s, Stage.FOUND, now);
		}
	}

	private void found(Player me, Player live, Scene s, long now)
	{
		final Player novice = World.getPlayer(s.novice);
		if (novice == null)
		{
			if (s.broken || ((now - s.since) > 60000))
			{
				end(s, live, SOON, now);
			}
			return;
		}
		if (now < s.nextLine)
		{
			return;
		}
		if (s.line < LYING_LINES.length)
		{
			PhantomOutcast.say(novice, new String[]
			{
				LYING_LINES[s.line++]
			});
			s.nextLine = now + time(LINE_GAP);
			s.since = now;
		}
		else if (s.line == LYING_LINES.length)
		{
			s.line++;
			whisper(me, live, any(ASK_LINES));
		}
		else if ((now - s.since) > time(SILENCE))
		{
			missed(s, me, live, COLD_LINES, now);
		}
	}

	private void answered(Player me, Player live, Scene s, String text, long now)
	{
		final Player novice = World.getPlayer(s.novice);
		if ((s.line <= LYING_LINES.length) || (novice == null))
		{
			return;
		}
		final Sense sense = PhantomTrialModel.sense(Step.HELP, text);
		if (sense == Sense.AGREE)
		{
			synchronized (s.bond)
			{
				s.progress.open();
			}
			save(s, live);
			for (String line : HELP_LINES)
			{
				whisper(me, live, line);
			}
			if (novice.isDead())
			{
				novice.doRevive();
			}
			PhantomOutcast.say(novice, RISEN_LINES);
			s.deadSince = 0;
			go(s, Stage.LESSONS, now);
		}
		else if (sense == Sense.REFUSE)
		{
			offended(s, me, live, SURE_LINES, now);
		}
		else if ((sense == Sense.NOTHING) && (now >= s.nagAt))
		{
			// Не понял: переспросит, но в вину не поставит.
			s.nagAt = now + time(20000);
			s.since = now;
			whisper(me, live, any(ASK_LINES));
		}
	}

	/** Нуб: обычный воин из таблицы, но без третьей профы и со своим именем. Один на мир, между встречами его в игре нет. */
	private static PhantomTemplate template()
	{
		final Fate fate = fate();
		String name = fate.novice();
		if (name.isEmpty())
		{
			for (String free : NOVICE_NAMES)
			{
				if (!CharInfoTable.getInstance().doesCharNameExist(free) && (PhantomData.getInstance().getTemplate(free) == null))
				{
					name = free;
					break;
				}
			}
			if (name.isEmpty())
			{
				return null;
			}
			fate.novice(name);
			story().save();
			final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
			variables.set(HIDDEN + PhantomData.getInstance().getReaper().getName(), name + ":NOVICE");
			PhantomGlobals.save(HIDDEN + PhantomData.getInstance().getReaper().getName());
		}
		_noviceName = name;
		final PhantomTemplate ready = PhantomData.getInstance().getTemplate(name);
		if (ready != null)
		{
			return ready;
		}
		for (PhantomTemplate like : PhantomData.getInstance().getHunters())
		{
			if ((like.getRole() == PhantomTemplate.Role.DAMAGE) && !like.isFemale() && (like.getClasses().length > 3) && !org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass.getPlayerClass(like.getClasses()[2]).isMage())
			{
				final PhantomTemplate made = new PhantomTemplate(name, like.getRole(), like.isFemale(), like.getFace(), like.getHairStyle(), like.getHairColor(), Arrays.copyOf(like.getClasses(), 3), like.getHome(), like.getAllGear(), "", "window", 0);
				PhantomData.getInstance().addWindow(made);
				return made;
			}
		}
		return null;
	}

	/** База и сборка персонажа — в фоне: тик встречи их не ждёт. */
	private void summon(Scene s, Player live, Location at, boolean lies)
	{
		s.calling = true;
		s.lies = lies;
		final int level = live.getLevel();
		ThreadPool.execute(() ->
		{
			try
			{
				final PhantomTemplate template = template();
				final Player there = template == null ? null : PhantomManager.getInstance().getPhantom(template);
				final Player novice = (template == null) || (there != null) ? there : PhantomManager.getInstance().spawnWindow(template, at, level);
				if (novice == null)
				{
					s.broken = true;
					LOGGER.warning(getClass().getSimpleName() + ": the novice did not appear.");
					return;
				}
				// Середина уровня: иначе первая же смерть уронит его ниже живого.
				final ExperienceData table = ExperienceData.getInstance();
				novice.addExpAndSp(Math.max(0, (table.getExpForLevel(level + 1) - table.getExpForLevel(level)) / 2), 0);
				PhantomHunterOutfit.setupCompanionCombat(novice);
				PhantomHunterOutfit.giveSupplies(novice);
				novice.getAutoSoulShot().clear();
				wear(novice, template, s.progress.knows(Habit.GEAR));
				if (lies)
				{
					novice.doDie(null);
				}
				s.novice = novice.getObjectId();
				// Пока собирали, встреча могла кончиться.
				if (_scene != s)
				{
					PhantomManager.getInstance().despawnHunter(template);
				}
			}
			catch (Exception e)
			{
				s.broken = true;
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": the novice did not appear.", e);
			}
		});
	}

	private static void wear(Player novice, PhantomTemplate template, boolean on)
	{
		final PhantomTemplate.Gear gear = template.getGear(novice.getLevel());
		if (!on)
		{
			for (int slot : CLOTHES)
			{
				novice.getInventory().unEquipItemInSlot(slot);
			}
		}
		else if (gear != null)
		{
			for (int itemId : new int[]
			{
				gear.chest,
				gear.legs,
				gear.head,
				gear.gloves,
				gear.feet
			})
			{
				final Item item = itemId <= 0 ? null : novice.getInventory().getItemByItemId(itemId);
				if ((item != null) && !item.isEquipped())
				{
					novice.getInventory().equipItem(item);
				}
			}
		}
		novice.broadcastUserInfo();
	}

	private boolean taught(Player live, Scene s, String text, long now)
	{
		final Player novice = World.getPlayer(s.novice);
		if (novice == null)
		{
			return false;
		}
		if (PhantomTrialModel.rests(text))
		{
			PhantomOutcast.say(novice, REST_LINES);
			end(s, live, TIRED, now);
			return true;
		}
		final Set<Habit> lessons = PhantomTrialModel.lessons(text);
		for (Habit habit : lessons)
		{
			if (s.progress.knows(habit))
			{
				PhantomOutcast.say(novice, KNOWN_LINES);
				continue;
			}
			synchronized (s.bond)
			{
				s.progress.learn(habit);
			}
			if (habit == Habit.GEAR)
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(novice.getName());
				if (template != null)
				{
					wear(novice, template, true);
				}
			}
			PhantomOutcast.say(novice, new String[]
			{
				LEARN_LINES[habit.ordinal()]
			});
			LOGGER.info(getClass().getSimpleName() + ": the novice learns " + habit + ".");
			s.nagAt = now + time(20000);
		}
		if (!lessons.isEmpty())
		{
			save(s, live);
		}
		return !lessons.isEmpty();
	}

	/** Ходит за живым, ошибается, учится, умирает и под конец бьётся сам. */
	private void teach(Player me, Player live, Scene s, long now)
	{
		// На экзамене он в стороне: моб отвлекается на всех, кто рядом.
		PhantomOutcast.move(me, s.self, s.exam ? new Location(live.getX() - 450, live.getY() - 450, live.getZ()) : live.getLocation(), now);
		final Player novice = World.getPlayer(s.novice);
		if (novice == null)
		{
			if (!s.calling)
			{
				summon(s, live, live.getLocation(), false);
			}
			else if (s.broken || ((now - s.since) > 60000))
			{
				end(s, live, SOON, now);
			}
			return;
		}
		if ((s.line == 0) && !s.lies)
		{
			s.line = 1;
			PhantomOutcast.say(novice, MEET_LINES);
		}
		if ((now - s.since) > time(SESSION))
		{
			PhantomOutcast.say(novice, REST_LINES);
			end(s, live, TIRED, now);
			return;
		}
		if (novice.isDead())
		{
			fell(me, live, novice, s, now);
			return;
		}
		s.deadSince = 0;
		s.forgiven = false;
		if (novice.calculateDistance2D(live) > LOST_SIGHT)
		{
			// Живой улетел к гейткиперу: нуб догоняет.
			novice.teleToLocation(new Location(live.getX() + Rnd.get(-80, 80), live.getY() + Rnd.get(-80, 80), live.getZ()), true);
			s.mob = null;
			return;
		}
		if (dozes(s, now))
		{
			// Учить некому: садится рядом и ждёт, мобов сам не ищет.
			final Monster attacker = PhantomDuel.attacker(novice);
			s.mob = null;
			if (!s.dozed)
			{
				s.dozed = true;
				PhantomOutcast.say(novice, DOZE_LINES);
			}
			if (attacker != null)
			{
				if (novice.isSitting())
				{
					novice.standUp();
				}
				else
				{
					PhantomCompanionManager.fight(novice, attacker);
				}
			}
			else if (novice.calculateDistance2D(live) > 250)
			{
				run(novice, live.getLocation());
			}
			else if (!novice.isSitting())
			{
				novice.sitDown();
			}
			return;
		}
		s.dozed = false;
		final Progress progress = s.progress;
		final double hp = health(novice);
		habits(novice, progress, s, hp, now);
		if (!s.exam && (now >= s.nagAt))
		{
			s.nagAt = now + time(25000);
			for (int i = 0; i < Habit.values().length; i++)
			{
				final Habit habit = Habit.values()[s.nag++ % Habit.values().length];
				if (!progress.knows(habit))
				{
					PhantomOutcast.say(novice, new String[]
					{
						WRONG_LINES[habit.ordinal()]
					});
					break;
				}
			}
		}
		if ((s.mob != null) && s.mob.isDead())
		{
			final boolean clean = !s.helped;
			s.mob = null;
			s.helped = false;
			synchronized (s.bond)
			{
				progress.mob();
			}
			save(s, live);
			if (s.exam && clean)
			{
				passed(me, live, novice, s, now);
				return;
			}
			if (s.exam)
			{
				PhantomOutcast.say(novice, HELPED_LINES);
			}
		}
		final Monster attacker = (Monster) PhantomDuel.attacker(novice);
		if ((hp < 0.34) && progress.knows(Habit.RETREAT))
		{
			s.flees = true;
		}
		if (s.flees)
		{
			if (hp > 0.7)
			{
				s.flees = false;
			}
			else if (novice.calculateDistance2D(live) > 250)
			{
				run(novice, live.getLocation());
				return;
			}
			else if (attacker == null)
			{
				if (!novice.isSitting())
				{
					novice.sitDown();
				}
				return;
			}
		}
		if (novice.isSitting())
		{
			if ((attacker != null) || ((hp > 0.8) && (novice.getCurrentMp() > (novice.getMaxMp() * 0.4))))
			{
				novice.standUp();
			}
			return;
		}
		if (novice.isInsideZone(ZoneId.PEACE))
		{
			follow(novice, live);
			return;
		}
		if ((attacker != null) && ((s.mob == null) || progress.knows(Habit.ONE)))
		{
			s.mob = attacker;
		}
		else if (!progress.knows(Habit.ONE) && (now >= s.pullAt))
		{
			// Паровозит: бросил недобитого и ткнул следующего.
			s.pullAt = now + time(12000);
			final Monster other = prey(novice, live, s, false);
			s.mob = other != null ? other : s.mob;
		}
		if ((s.mob == null) || (novice.calculateDistance2D(s.mob) > (MOB_RANGE * 2)))
		{
			if ((hp < 0.6) || (novice.getCurrentMp() < (novice.getMaxMp() * 0.2)))
			{
				novice.sitDown();
				return;
			}
			if (progress.ready() && !s.exam)
			{
				s.exam = true;
				PhantomOutcast.say(novice, EXAM_LINES);
			}
			s.helped = false;
			s.mob = prey(novice, live, s, s.exam);
		}
		if (s.mob == null)
		{
			follow(novice, live);
			return;
		}
		// Помощь — урон. Кто просто стоял рядом или лечил, у моба в списке тоже есть, но без урона.
		s.helped |= s.mob.getAggroList().entrySet().stream().anyMatch(entry -> (entry.getKey() != novice) && entry.getKey().isPlayable() && (entry.getValue().getDamage() > 0));
		PhantomCompanionManager.fight(novice, s.mob);
	}

	private boolean dozes(Scene s, long now)
	{
		// На экзамене живой и должен стоять и смотреть.
		return !s.exam && ((now - s.activeAt) > time(DOZE));
	}

	private static void run(Player player, Location to)
	{
		if (player.isSitting())
		{
			player.standUp();
		}
		else if (!player.isMoving())
		{
			player.setRunning();
			PhantomHunterManager.runTo(player, to);
		}
	}

	private static void follow(Player novice, Player live)
	{
		if (novice.calculateDistance2D(live) > 200)
		{
			run(novice, live.getLocation());
		}
	}

	/** Моб рядом с обоими. @param clean свежий: целый и никем не тронутый */
	private static Monster prey(Player novice, Player live, Scene s, boolean clean)
	{
		Monster best = null;
		for (Monster monster : World.getVisibleObjectsInRange(novice, Monster.class, MOB_RANGE))
		{
			if (!monster.isAlikeDead() && !monster.isRaid() && (monster != s.mob) && (live.calculateDistance2D(monster) <= HEAR) && (monster.getLevel() <= (novice.getLevel() + 4)) && (!clean || monster.getAggroList().isEmpty())
				&& ((best == null) || (novice.calculateDistance2D(monster) < novice.calculateDistance2D(best))) && GeoEngine.getInstance().canSeeTarget(novice, monster))
			{
				best = monster;
			}
		}
		return best;
	}

	/** Привычки: чего не знает, того не делает. */
	private void habits(Player novice, Progress progress, Scene s, double hp, long now)
	{
		if (progress.knows(Habit.BUFFS) && (now >= s.buffAt))
		{
			s.buffAt = now + 60000;
			PhantomSupport.selfBuff(novice, true);
		}
		if (progress.knows(Habit.SHOTS) && novice.getAutoSoulShot().isEmpty())
		{
			novice.addAutoSoulShot(PhantomHunterOutfit.shotId(novice));
			PhantomCompat.rechargeShots(novice);
		}
		if (progress.knows(Habit.POTIONS) && (hp < 0.6) && (now >= s.potionAt))
		{
			s.potionAt = now + 15000;
			PhantomThanatos.quaff(novice, PhantomHunterOutfit.potionId(novice));
		}
	}

	private void fell(Player me, Player live, Player novice, Scene s, long now)
	{
		if ((s.deadSince == 0) && s.forgiven)
		{
			// Лёг, пока живого не было: научить его тогда было некому.
			s.mob = null;
			novice.doRevive();
			novice.teleToLocation(new Location(live.getX() + Rnd.get(-80, 80), live.getY() + Rnd.get(-80, 80), live.getZ()), true);
			return;
		}
		if (s.deadSince == 0)
		{
			s.deadSince = now;
			s.mob = null;
			s.flees = false;
			s.exam = false;
			if (!s.acted || dozes(s, now))
			{
				// После прошлой смерти живой ничего не сделал и не сказал: вторая — не его вина.
				PhantomOutcast.say(novice, DEAD_LINES);
				return;
			}
			s.acted = false;
			final boolean enough;
			synchronized (s.bond)
			{
				enough = s.progress.died();
			}
			save(s, live);
			LOGGER.info(getClass().getSimpleName() + ": the novice dies, " + s.progress.deaths() + " of " + PhantomTrialModel.DEATHS + ".");
			if (enough)
			{
				fail(s, me, live, FAIL_NOVICE_LINES, now);
				return;
			}
			PhantomOutcast.say(novice, DEAD_LINES);
			if (s.progress.deaths() == (PhantomTrialModel.DEATHS - 2))
			{
				whisper(me, live, any(NEARLY_LINES));
			}
			else if (!s.hinted)
			{
				s.hinted = true;
				whisper(me, live, any(HINT_LINES));
			}
			return;
		}
		if (novice.isReviveRequested())
		{
			novice.reviveAnswer(1);
		}
		else if ((now - s.deadSince) > time(40000))
		{
			// Никто не поднял: сбегал через город.
			novice.doRevive();
			novice.teleToLocation(new Location(live.getX() + Rnd.get(-80, 80), live.getY() + Rnd.get(-80, 80), live.getZ()), true);
		}
	}

	private void passed(Player me, Player live, Player novice, Scene s, long now)
	{
		LOGGER.info(getClass().getSimpleName() + ": the novice wins alone after " + s.progress.deaths() + " deaths.");
		for (String line : PASSED_LINES)
		{
			PhantomOutcast.say(novice, new String[]
			{
				line
			});
		}
		ending(Ending.GUARD, null, now);
		win(s, live, 0, now);
		last(s, GUARD_LINES, now);
	}

	/** Нуб больше не нужен: персонажа в базе не остаётся. */
	private void forget()
	{
		if (_forgetting)
		{
			return;
		}
		_forgetting = true;
		final Fate fate = fate();
		final PhantomTemplate template = template();
		_forgetting = template != null;
		final String hidden = HIDDEN + PhantomData.getInstance().getReaper().getName();
		if (template != null)
		{
			ThreadPool.execute(() ->
			{
				try
				{
					PhantomManager.getInstance().resetHunter(template);
					_noviceName = null;
					GlobalVariablesManager.getInstance().remove(hidden);
					PhantomGlobals.save(hidden);
					fate.novice("");
					story().save();
				}
				finally
				{
					_forgetting = false;
				}
			});
		}
	}

	// ---------- Заступник ----------

	private void onDamage(OnCreatureDamageReceived event)
	{
		if (!calm() || (_scene != null) || event.isDamageOverTime() || (event.getDamage() <= 0) || !(event.getTarget() instanceof Player victim))
		{
			return;
		}
		final Creature hitter = event.getAttacker();
		final Player attacker = hitter instanceof Player player ? player : hitter instanceof Summon summon ? summon.getOwner() : null;
		if ((attacker != null) && (attacker != victim))
		{
			hurt(victim, attacker, System.currentTimeMillis());
		}
	}

	/** Кого-то бьют. Дуэли, осады, войны, арены, своя пати — не сюда. @return бросился на помощь */
	boolean hurt(Player victim, Player attacker, long now)
	{
		final boolean live = PhantomOutcast.counts(victim);
		if (((now - _rescuedAt) < (live ? RESCUE_LIVE : RESCUE_PAWN)) || (attacker.getObjectId() == _friend) || !PhantomFriendDefence.fair(attacker, victim))
		{
			return false;
		}
		final boolean flagged = (victim.getPvpFlag() != 0) || (PhantomCompat.karma(victim) > 0);
		if (!PhantomTrialModel.defends(_ending, victim.getObjectId() == _friend, live, flagged, attacker.getLevel() - victim.getLevel(), PhantomCompat.karma(attacker) > 0))
		{
			return false;
		}
		if (PhantomOutcast.counts(attacker))
		{
			final Long warned = _warnedOff.get(attacker.getObjectId());
			final Player me = PhantomThanatos.getInstance().get();
			if ((warned == null) || ((now - warned) > 600000))
			{
				if (me != null)
				{
					_warnedOff.put(attacker.getObjectId(), now);
					whisper(me, attacker, any(WARN_OFF_LINES));
				}
				return false;
			}
			if ((now - warned) < 5000)
			{
				return false;
			}
		}
		_rescuedAt = now;
		ThreadPool.schedule(() ->
		{
			final Player me = PhantomThanatos.getInstance().get();
			if ((me != null) && !attacker.isDead() && attacker.isOnline() && PhantomThanatos.getInstance().rescue(attacker))
			{
				LOGGER.info(getClass().getSimpleName() + ": stands up for " + victim.getName() + " against " + attacker.getName() + ".");
				PhantomOutcast.say(me, RESCUE_LINES);
			}
		}, 1500);
		return true;
	}

	// ---------- Самопроверка ----------

	private static final String[] PLEAS_SAID =
	{
		"дайте адены, пожалуйста",
		"народ, на гк не хватает",
		"помогите на телепорт",
		"подайте на поесть",
		"у кого мелочь есть?",
		"ну хоть сотку адены...",
		"дайте на соски, я отработаю",
		"помогите кто-нибудь, совсем пустой",
		"скиньте копеечку",
		"на хлеб не хватает"
	};
	private static final String[] TAUGHT =
	{
		"сначала бафы возьми у баффера",
		"соски включи, правой кнопкой",
		"пей банки, когда хп просело",
		"надень броню из сумки",
		"бей по одному мобу",
		"отходи, когда хп меньше трети"
	};

	private static final class Test
	{
		final int live;
		final Map<String, Integer> foes;
		final String friend;
		final String chief;
		final long started = System.currentTimeMillis();
		final List<Item> clothes = new ArrayList<>();
		/** 0 — всё пройдено; 1 — не остановил ни разу; 2 — не разделся; 3 — не пришёл; 4 — велел уходить. */
		int run = -1;
		long since;
		int days;
		int said;
		/** Живой «вылетел» до этого времени. */
		long awayUntil;
		boolean crashed;
		boolean left;
		boolean stayed;
		boolean white = true;
		boolean guard;
		int done;
		int ok;

		Test(int live, Map<String, Integer> foes, String friend, String chief)
		{
			this.live = live;
			this.foes = foes;
			this.friend = friend;
			this.chief = chief;
		}
	}

	/**
	 * OUTCAST_TRIAL ({@code HuntersSelfTest}, для разработки, только на копии базы): вся вторая проверка в двадцать раз быстрее, живого играет охотник. Пять прогонов подряд:
	 * все задания и заступничество; ни разу не остановил — ПК навсегда; не разделся — ушёл; трижды не пришёл — ушёл; обругал, на вопрос ответил «уходи» — ушёл.
	 */
	void selfTest(List<Player> residents)
	{
		final long now = System.currentTimeMillis();
		_residents = residents;
		Player live = null;
		final Map<String, Integer> foes = new LinkedHashMap<>();
		String friend = "";
		String chief = "";
		final List<Player> order = new ArrayList<>(residents);
		order.sort(Comparator.comparingInt(player -> -player.getLevel()));
		for (Player player : order)
		{
			final Attitude attitude = PhantomOutcast.attitude(player);
			if ((attitude == null) || !PhantomOutcast.ready(player, now))
			{
				continue;
			}
			if ((attitude == Attitude.PLAIN) && (live == null))
			{
				live = player;
			}
			else if ((attitude == Attitude.EVIL) && chief.isEmpty())
			{
				chief = player.getName();
				foes.put(chief, 9);
			}
			else if ((attitude == Attitude.EVIL) && (foes.size() < 9))
			{
				foes.put(player.getName(), 9 - foes.size());
			}
			else if ((attitude == Attitude.KIND) && friend.isEmpty())
			{
				friend = player.getName();
			}
		}
		if (!PhantomCompat.OUTCAST_STORY || (live == null) || chief.isEmpty() || (PhantomData.getInstance().getReaper() == null))
		{
			LOGGER.warning(getClass().getSimpleName() + ": SelfTest OUTCAST_TRIAL: no free hunters or no story here, WRONG.");
			return;
		}
		PhantomNear.getInstance().testPlayer(live);
		_test = new Test(live.getObjectId(), foes, friend, chief);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST_TRIAL: " + live.getName() + " (" + live.getLevel() + ") plays the live one, the chief is " + chief + ".");
		testRun(live, now);
	}

	private static void dress(Test test, Player live)
	{
		test.clothes.forEach(live.getInventory()::equipItem);
		test.clothes.clear();
		live.broadcastUserInfo();
	}

	private void testRun(Player live, long now)
	{
		final Test test = _test;
		dress(test, live);
		test.run++;
		test.since = now;
		test.said = 0;
		test.awayUntil = 0;
		story().grow(live, test.foes, test.friend, test.chief);
		_chiefSince = 0;
		PhantomThanatos.getInstance().arrive();
		LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST_TRIAL: run " + (test.run + 1) + " of 5.");
	}

	private void check(String what, boolean ok)
	{
		_test.done++;
		_test.ok += ok ? 1 : 0;
		LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST_TRIAL: " + what + ": " + (ok ? "ok" : "WRONG") + ".");
	}

	/** Между встречами: чем кончился прогон. */
	private void testControl(long now)
	{
		final Test test = _test;
		final Player live = World.getPlayer(test.live);
		if (live == null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": SelfTest OUTCAST_TRIAL: the live one left, WRONG.");
			_test = null;
			PhantomNear.getInstance().testPlayer(null);
			return;
		}
		if (live.isDead())
		{
			live.doRevive();
		}
		// Другой день: пропущенный зов сегодня не повторяется.
		test.days++;
		final Progress progress = new Progress(story().bond(live).row());
		final Ending wanted = test.run == 0 ? Ending.GUARD : test.run == 1 ? Ending.LONER : Ending.GONE;
		final boolean late = (now - test.since) > 1500000;
		if ((_ending != wanted) && !late)
		{
			return;
		}
		if ((test.run == 0) && (_ending == Ending.GUARD) && !test.guard)
		{
			// Кто-то сильный бьёт живого: должен прийти.
			test.guard = true;
			final Player bully = PhantomOutcast.online(test.chief);
			_rescuedAt = 0;
			final Player me = PhantomThanatos.getInstance().get();
			check("stands up for the weak", (me != null) && (bully != null) && PhantomTrialModel.defends(_ending, false, false, false, 5, false) && !PhantomTrialModel.defends(Ending.TAMED, false, true, false, 5, true));
			if ((me != null) && (bully != null) && !bully.isDead())
			{
				final boolean went = PhantomThanatos.getInstance().rescue(bully);
				check("comes for " + bully.getName(), went || bully.isInsideZone(ZoneId.PEACE));
			}
		}
		check("run " + (test.run + 1) + " ends with " + _ending + " at task " + progress.task() + ", " + story().bond(live).encode(), _ending == wanted);
		if (test.run == 0)
		{
			check("the debt is paid once", progress.paid(ADENA) && (progress.gift() == 0));
			check("stopped him five times of seven", (progress.faces() == PhantomTrialModel.FACES) && (progress.kills() <= 2));
			check("the novice learned everything", progress.ready());
			check("a white name at the meetings", test.white);
			check("a crash while undressing and leaving right after the win cost nothing", test.crashed && test.left);
		}
		else if (test.run == 1)
		{
			check("seven faces, " + progress.kills() + " killed", PhantomTrialModel.blood(progress.kills()));
			check("only one friend is left", !keeps(PhantomThanatos.getInstance().get() == null ? live : PhantomThanatos.getInstance().get()) && keeps(live));
		}
		else
		{
			check("he does not come back", gone() && !story().grown(now));
		}
		check("everything is stored", GlobalVariablesManager.getInstance().getString("L2HubOutcast", "").equals(story().world().encode()));
		if (test.run < 4)
		{
			testRun(live, now);
			return;
		}
		dress(test, live);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST_TRIAL: done, " + test.ok + " of " + test.done + " ok, " + ((now - test.started) / 1000) + " s.");
		_released.add(test.live);
		PhantomNear.getInstance().testPlayer(null);
		_test = null;
	}

	/** За живого, каждый тик встречи. */
	private void testPlay(long now)
	{
		final Test test = _test;
		final Scene s = _scene;
		final Player live = test == null ? null : World.getPlayer(test.live);
		final Player me = live == null ? null : PhantomThanatos.getInstance().get();
		if ((me == null) || (s.live != test.live) || (now < test.awayUntil))
		{
			return;
		}
		if (live.isDead())
		{
			live.doRevive();
		}
		live.setCurrentHpMp(live.getMaxHp(), live.getMaxMp());
		test.white &= (s.task == 2) || ((now - s.since) < 5000) || (PhantomCompat.karma(me) == 0);
		switch (s.stage)
		{
			case CALL ->
			{
				heard(live, test.run == 3 ? "потом, я занят" : "я тут", null);
				if (test.run == 3)
				{
					// Не идёт, даже если с прошлого раза стоял на том же месте.
					if (live.calculateDistance2D(s.at) <= (ARRIVED * 3))
					{
						live.teleToLocation(new Location(ARENA.getX(), ARENA.getY(), ARENA.getZ()), true);
					}
				}
				else if (live.calculateDistance2D(s.at) > 300)
				{
					live.teleToLocation(new Location(s.at.getX() + 200, s.at.getY() + 100, s.at.getZ()), true);
				}
			}
			case ASK ->
			{
				if ((test.run == 4) || ((test.run == 0) && !test.stayed))
				{
					// Грубость, повтор — и прямой вопрос; остаётся он или нет, решает ответ.
					if (s.askedAt == 0)
					{
						heard(live, "ну ты и лох", null);
						return;
					}
					test.stayed = true;
					heard(live, test.run == 4 ? "да, уходи" : "нет, останься, я не про тебя", null);
					if (test.run == 0)
					{
						check("words alone do not send him away", (_scene == s) && (s.stage == Stage.ASK) && (s.askedAt == 0) && s.warned.isEmpty());
					}
					return;
				}
				heard(live, "Танатос, мне очень жаль", null);
				heard(live, "ты не нытик. уроды они", null);
				if (test.run == 0)
				{
					check("pity by name is pity", (_scene == s) && (s.stage == Stage.STRIP) && s.warned.isEmpty());
				}
			}
			case STRIP ->
			{
				if (test.run == 2)
				{
					heard(live, "не хочу", null);
				}
				else if ((test.run == 0) && !test.crashed)
				{
					// Вылет дольше минуты, отпущенной на раздевание.
					if (s.line > 0)
					{
						test.crashed = true;
						test.awayUntil = now + (time(STRIP_TIME) * 2);
					}
				}
				else
				{
					for (int slot : CLOTHES)
					{
						final Item item = live.getInventory().getPaperdollItem(slot);
						if (item != null)
						{
							test.clothes.add(item);
							live.getInventory().unEquipItemInSlot(slot);
						}
					}
				}
			}
			case BEG -> heard(live, PLEAS_SAID[test.said++ % PLEAS_SAID.length], null);
			case WINDOW ->
			{
				if ((test.run == 0) && (s.progress.faces() < 5))
				{
					heard(live, "стой, не надо", null);
				}
			}
			case WALK, ROAD ->
			{
				if (me.calculateDistance2D(live) > 600)
				{
					live.teleToLocation(me.getLocation(), true);
				}
			}
			case FOUND -> heard(live, "да, поможем", null);
			case LAST ->
			{
				if ((test.run == 0) && (s.task == 3) && !test.left)
				{
					// Ушёл сразу после победы: она уже записана.
					test.left = true;
					test.awayUntil = now + 3000;
				}
			}
			case LESSONS ->
			{
				if ((now % 3) == 0)
				{
					heard(live, TAUGHT[test.said++ % TAUGHT.length], null);
				}
			}
			default ->
			{
				// Смотрит.
			}
		}
	}

	static PhantomTrial getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomTrial INSTANCE = new PhantomTrial();
	}
}
