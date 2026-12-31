// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.ScheduledFuture;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.Shutdown;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.SchemeBufferTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.actor.holders.npc.BuffSkillHolder;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterStrategy.Choice;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterStrategy.Decision;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterStrategy.Facts;
import org.l2jmobius.gameserver.managers.world.WorldDaily;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.PrivateStoreMsgBuy;
import org.l2jmobius.gameserver.network.serverpackets.PrivateStoreMsgSell;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * L2Hub: охотники-фантомы (этап 5) — фермеры из 0006 как настоящие игроки без клиента. Начинают с 1 уровня в стартовой деревне своей расы и качаются сами на настоящем опыте.<br>
 * Бой — родной AutoPlay и AutoUse Mobius ({@link PhantomHunterOutfit} выбирает скиллы); здесь — «макро»-слой, тик 2 с на каждого:
 * <ul>
 * <li>спот по уровню из {@link HuntSpotData} (до 20-го — в родной зоне расы, не больше {@link PhantomHuntersConfig#HUNTERS_PER_SPOT} на спот), телепорт туда, бафы как у городского баффера;</li>
 * <li>поводок к споту, прогулка, если мобов рядом нет, отдых сидя по HP и MP;</li>
 * <li>смерть: через {@link PhantomHuntersConfig#HUNTER_RESPAWN_DELAY} — в город (как «в деревню» у игрока), потом снова на спот;</li>
 * <li>новый уровень: профессия на 20, 40 и 76, новые скиллы; спот перерос — следующий;</li>
 * <li>экономика x1 (раздел 4.2 docs/PHANTOMS.md): кончились сосы или стрелы, полон инвентарь, есть ценный дроп или просто давно не был — в город: хлам NPC, покупки за свою адену; ценное — в лавку в Гиране;</li>
 * <li>пати по крику: «лфм», «нужен хил» в общем, торговом чате и в крике — свободный охотник своей роли и уровня просится в пати и ходит там как напарник;</li>
 * <li>мозги-стратег ({@link PhantomHunterStrategy}): раз в несколько минут охотник на споте спрашивает модель, что делать дальше, и выполняет ответ через те же фазы; нет ответа — правила выше;</li>
 * <li>живой игрок подошёл — охотник иногда заговаривает с ним первым ({@link PhantomInitiative});</li>
 * <li>режим (выключены, всегда, только при живых игроках) и сброс прогресса — из PhantomHunters.ini, который сервер перечитывает на ходу.</li>
 * </ul>
 */
public class PhantomHunterManager
{
	private static final Logger LOGGER = Logger.getLogger(PhantomHunterManager.class.getName());

	private static final long TICK = 2000;
	private static final long CONTROL_INTERVAL = 10000;
	/** Завсегдатаи: шанс постоять в городе со знакомым, как далеко он может быть, сколько стоять. */
	private static final int HANG_OUT_CHANCE = 35;
	private static final int HANG_OUT_RANGE = 1500;
	private static final int HANG_OUT_MIN = 60000;
	private static final int HANG_OUT_MAX = 180000;
	private static final long STORE_INTERVAL = 300000;
	/** Не дрался и не шёл столько — мобов рядом нет: прогуляться по споту. */
	private static final long IDLE_ROAM = 45000;
	/** Телепорт на спот откладывается, пока место видит игрок: видно на столько, пробует снова через столько, ждёт не дольше. */
	private static final int LEAP_SEEN = 2500;
	private static final long LEAP_RETRY = 15000;
	private static final long LEAP_WAIT = 180000;
	/** Столько прогулок подряд без боя — спот пустой: сменить. */
	private static final int ROAMS_BEFORE_SWITCH = 3;
	/** Застыл (раздел 4.83): координаты не менялись больше чем на столько столько мс, а он бежит или держит моба в цели и не бьёт. */
	private static final int FROZEN_MOVE = 20;
	/** Отдохнул: с таким HP встаёт. */
	private static final double RESTED_HP = 0.95;
	private static final long FROZEN_TIME = 30000;
	/** Поисков дороги к мобу на всех охотников за такт: один — от доли миллисекунды до трёх десятков. Не досталось — бежит по-старому, прямо. */
	private static final int DETOUR_SEARCHES = 12;
	/** Столько узлов на один поиск: моб рядом, длинный обход всё равно не нужен. */
	private static final int DETOUR_NODES = 2400;
	/** Обход не длиннее двух расстояний до моба и ещё столько: иначе проще взять другого. */
	private static final int DETOUR_EXTRA = 800;
	private static final int DETOUR_MAX = 2500;
	/** Тот же запас к дальности удара, что у напарников. */
	private static final int DETOUR_SLACK = 50;
	private static final long REFUSED = 10000;
	/** Сверх времени самой дороги: точки маршрута меняются раз в такт. */
	private static final long DETOUR_SPARE = 10000;
	/** Столько тактов подряд некого бить, кроме мобов за препятствием, — на другой спот. Столько же закрытых ведущий перебирает за такт. */
	private static final int POCKET = 4;
	private static final long DETOUR_STATS = 600000;
	/** Сторож не смотрел на охотника дольше этого (сидел, лечил, отступал): прежняя отметка не годится, отсчёт заново. */
	private static final long FROZEN_GAP = 10000;
	private static final int DANGER_RANGE = 900;
	/** В дороге из города ведущий останавливается ради своих и дальше: за {@code PhantomCatchUpRange} их перенесло бы к нему прямо из боя. */
	private static final int ROAD_DANGER = 2000;
	/** Дольше дорогу боем не продлевает: моба, до которого не достать, ждать можно вечно. */
	private static final long ROAD_FIGHT = 300000;
	/** Спот ближе этого — к нему ногами (поводок, возврат на кач из пати и города), дальше — телепорт. */
	private static final int WALK_RANGE = 6000;
	/** Шёл к споту ногами столько и не дошёл (застрял в геодате) — телепорт; на дальнюю дорогу — больше, по расстоянию ({@link #walkTime}). */
	private static final long WALK_BACK_TIMEOUT = 90000;
	/** В дороге раз в столько проверяется, приблизился ли охотник; приблизился хотя бы на {@link #WALK_PROGRESS_MIN} — время в пути продлевается (патч 0044). */
	private static final long WALK_PROGRESS_CHECK = 30000;
	private static final int WALK_PROGRESS_MIN = 300;
	/** Скорость для расчёта времени в пути ногами: бег новичка — около 115–130, с запасом. */
	private static final int WALK_SPEED = 90;
	/** Отпустили из пати — спот рядом годится, даже если мобы до стольких уровней выше своего: игрок привёл туда, бафы ещё висят. */
	private static final int NEARBY_LEVEL_UP = 5;
	/** Вошёл в мир или перерос спот — ближайший спот, где мобы не выше стольких уровней (без бафов пати — осторожнее). */
	private static final int SPAWN_LEVEL_UP = 3;
	/** Вне города спот не дальше этого — ногами, а не телепортом (патч 0030). */
	private static final int WALK_TRAVEL = 12000;
	/** Столько ведущий ждёт, что поредевшая пачка снова соберётся ({@link #stranded}). */
	private static final long STRANDED = 45000;
	/**
	 * Дальше этого Mobius ведёт игрока по прямой без поиска пути (Creature.moveToLocation: «ткнул мышкой далеко — беги»), и первая скала или стена
	 * останавливает охотника. Поэтому к далёкой точке — отрезками не длиннее этого: на них путь по геодате ищется (патч 0040). Буфер поиска пути у Mobius —
	 * 64 + 2·Δ клеток по 16, не больше 500: на 2500 он почти полон, и промежуточная точка в скале оставляла без пути; 1500 — с запасом (патч 0045).
	 */
	private static final int MOVE_STEP = 1500;
	/** Ближе этого к точке маршрута ({@link PhantomPath}) — дошёл до неё, бежит к следующей. */
	private static final int ROUTE_REACH = 150;
	/** Встал, не дойдя до точки маршрута, — маршрут заново от места, не больше стольких раз за дорогу; дальше — обход поворотами. */
	private static final int ROUTE_REPLANS = 3;
	/** Маршрута нет — отрезки с поворотом, по очереди (патч 0045): обход скалы или стены, как жук. */
	private static final int[] WALK_TURNS =
	{
		0,
		40,
		-40,
		80,
		-80,
		120,
		-120
	};
	/** До этого уровня охотник качается в родной зоне расы, с него — уходит в мир: стартовые зоны не берёт, пока есть другие (патч 0039). */
	private static final int HOME_LEVEL = 15;
	/** Охотники на спотах ближе этого друг к другу — в одном месте: {@code HuntersPerSpot} считается на место, а не на спот (патч 0039). */
	private static final int CROWD_RANGE = PhantomSpotFloors.RANGE;
	/** Свободных мест нет — смотрит споты до стольких уровней в сторону от своих, как и обычный выбор. */
	private static final int LOAD_TOLERANCE = 3;
	/** Вошёл в мир или перерос спот — ногами на один из стольких ближайших свободных, а не всегда на самый ближний (патч 0039). */
	private static final int NEAREST_CHOICE = 3;
	/** Ближе этого к гейткиперу — «поговорил» с ним. */
	private static final int GATEKEEPER_REACH = 150;
	/** Пора ли пачке в город, ведущий смотрит не каждый тик. */
	private static final long PACK_TOWN_LOOK = 4000;
	/** Ведущий из города ушёл ногами: до стольких за ним бегут, дальше — летят. */
	private static final int PACK_FOLLOWS = 3000;
	/** Лучник без стрел и без денег водит пачку в город за стрелами в долг не чаще. */
	private static final long PACK_LOAN = 1800000;
	/** Бежал к гейткиперу столько и не добежал — телепорт с места. По длинному маршруту — дольше ({@link #walkTime}). */
	private static final long GATEKEEPER_TIMEOUT = 90000;
	/** Столько ждёт ответа, есть ли дорога из города; не дождался — к гейткиперу. */
	private static final long ROAD_WAIT = 20000;
	private static final PhantomGateQueue GATE_QUEUE = new PhantomGateQueue();
	// Отдельные очереди: завершение дел требует немедленного storeMe, выход собирает полный набор бафов.
	private static final PhantomGateQueue TOWN_FINISH = new PhantomGateQueue();
	private static final PhantomGateQueue TOWN_RETURN = new PhantomGateQueue();
	private static final PhantomSaveQueue SAVES = new PhantomSaveQueue(System::nanoTime);
	private static final String RESET_VARIABLE = "L2HubHuntersResetId";
	private static final String SELF_TEST_VARIABLE = "L2HubHuntersSelfTestId";
	/** Состояние охотников для лаунчера (от папки game). */
	private static final String STATUS_FILE = "./log/L2HubHunters.json";
	/** Самопроверка UI: окна //hunters и Alt+B, как их увидел бы первый охотник в мире. */
	private static final String UI_TEST_FILE = "./log/L2HubHuntersUi.html";
	/** Обиды охотника до патча 0031: кто и сколько раз его убивал (переменная персонажа). Теперь только читается — перенос в {@link PhantomRelations}. */
	static final String GRUDGE_VARIABLE = "L2HubGrudges";
	/** Часы игры охотника (секунды, переменная персонажа): по ним остывают отношения (патч 0032). */
	static final String PLAYED_VARIABLE = "L2HubPlayed";
	/** Качались вместе: за каждые столько мс в пати с живым игроком — благодарность, не больше {@link #TOGETHER_MAX} за пати. */
	private static final long TOGETHER_STEP = 1800000;
	private static final int TOGETHER_MAX = 3;
	/** Вместе — если живой игрок из пати не дальше этого (как делится опыт пати). */
	private static final int TOGETHER_RANGE = 1500;
	/** Живой игрок не дальше этого от трупа — охотник ждёт реса дольше. */
	private static final int REVIVE_RANGE = 1500;
	/** Квесты-симуляция: уровень последнего сданного квеста (переменная персонажа). */
	private static final String QUEST_VARIABLE = "L2HubHunterQuest";
	/**
	 * Взятый квест-симуляция: «уровень;сколько мс ещё качаться» (переменная персонажа). Квест переживает выход охотника из мира и рестарт сервера:
	 * в памяти он обнулялся при каждом входе, а охотники уходят из мира без живых игроков — сдавали единицы (логи 2026-10-26: Essence — взято 411,
	 * сдано 0; Epilogue — 451 и 8; Interlude — 482 и 50; High Five — 444 и 196).
	 */
	private static final String QUEST_TAKEN_VARIABLE = "L2HubHunterQuestTaken";
	/** Остаток взятого квеста — в переменную не реже этого (на случай рестарта без выхода охотников). */
	private static final long QUEST_SAVE_INTERVAL = 300000;

	// Экономика.
	/** Между походами в город не меньше этого; по сосам и ценному дропу — не чаще {@link #TOWN_SOFT_COOLDOWN}. */
	private static final long TOWN_COOLDOWN = 60000;
	private static final long TOWN_SOFT_COOLDOWN = 600000;
	/** За настоящим квестом с охоты — не чаще. */
	private static final long REAL_QUEST_TRIP = 300000;
	/** Свиток вернёт не дальше этого — он никуда не денется с места. */
	private static final int SAME_PLACE = 1500;
	/** По сумке в город — когда с прошлого города она выросла на столько от лимита слотов (не больше половины того, что тогда оставалось свободным). */
	private static final double TOWN_BAG_GROWTH = 0.1;
	/** С прошлой лавки прошло столько — ценный дроп снова повод идти в город. */
	private static final long STORE_COOLDOWN = 1800000;
	/** Дорога с лавкой не окупается: на каче пересчитывает не чаще. Товар за это время прибавится. */
	private static final long STORE_DEAR_GAP = 300000;
	/** Столько помнит, что до этого места ногами не вышло ({@code HunterRealFares}, раздел 4.244). */
	private static final long NO_WAY = 1800000;
	/** Подрабатывает на месте попроще: так часто смотрит, не хватает ли уже на своё. */
	private static final long EARN_CHECK = 60000;
	/** Красный платит за перелёт не чаще. */
	private static final long RED_FLIGHT = 3600000;
	private static final long POOR_SAY = 300000;
	/** Площадь Гирана у гейткипера: тут охотники ставят лавки. */
	private static final Location GIRAN_SQUARE = new Location(82698, 148638, -3470);
	static final int STORE_SPACING = 80;
	private static final int STORE_TRIES = 6;
	/**
	 * Место лавки — на уровне площади: не выше и не ниже её больше чем на столько, вокруг ровно (соседи в {@value #STORE_FLAT_RADIUS} — в пределах
	 * {@value #STORE_FLAT_Z}), от центра площади — прямой путь. Иначе охотник садился на постамент статуи (баг с живого H5 2026-10-23: z −3243 при площади −3464).
	 */
	private static final int STORE_Z_TOLERANCE = 50;
	private static final int STORE_FLAT_RADIUS = 48;
	private static final int STORE_FLAT_Z = 16;
	/** Рынок: не дошёл до продавца за столько — назад на кач. */
	private static final long SHOP_TIMEOUT = 120000;
	/** Ближе этого к продавцу — покупает. */
	static final int SHOP_REACH = 120;
	/** Продавец ближе этого — к нему пешком; дальше — телепорт на площадь Гирана. */
	static final int MARKET_WALK = 4000;
	/** Убитый в пати ждёт реса столько, потом уходит из пати в город. */
	private static final long PARTY_DEATH_WAIT = 120000;
	/** Сколько ждёт инвайта, позванный криком. */
	private static final long RECRUIT_WAIT = 180000;
	private static final long LFM_COOLDOWN = 60000;
	private static final int LFM_LEVEL_GAP = 5;
	/** Пати на РБ по крику (раздел 4.140): сколько охотников зовёт и насколько они могут отличаться по уровню от позвавшего. */
	private static final int RAID_LFM_SIZE = 6;
	private static final int RAID_LFM_LEVEL_GAP = 7;

	// Крик «ищу людей»: «лфм», «lfm», «нужен хил», «ищем танка», «го в пати» … Роли словами — в PhantomPartyRoles.
	private static final String END = "(?![\\p{L}])";
	private static final String START = "(^|[^\\p{L}])";
	private static final Pattern LFM = Pattern.compile(START + "(лфм|lfm|lf\\d|нужен|нужна|нужны|нужно|ищу|ищем|need|го в пати|кто в пати|в пати к|возьму|берём|берем)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern WANT_PARTY = Pattern.compile(START + "(пати|party|pt|людей|народ|кто|кого)" + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	// Пати на РБ (раздел 4.140): «собираю пати на рб», «го на рб», «лфм на босса», «кто на рейд».
	private static final Pattern RAID_WORD = Pattern.compile(START + "(рб|rb|рбшк\\p{L}*|рейд\\p{L}*|raid|босс\\p{L}*|boss)" + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern RAID_GATHER = Pattern.compile(START + "(собира\\p{L}*|сбор|го|пати|party|pt|кто (на|в|со мной|с нами|ид[её]т|пойд[её]т))" + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	// Не сбор пати (перенос с Эпилога): «кому нужен хил» — предлагает себя; «хил не нужен» — роль из сбора вычеркнуть; «ищу книгу, совет» — не про пати.
	// «Ищу пати» от игрока у нас по-прежнему зовёт охотников, они просят у него инвайт.
	private static final String ROLE_WORD = PhantomPartyRoles.ANY;
	private static final Pattern OFFERING_OWN_ROLE = Pattern.compile(START + "кому\\s+(?:нужен|нужна|нужны)\\s+" + ROLE_WORD + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern SEEKING_ITEM_OR_ADVICE = Pattern.compile(START + "ищ(?:у|ем)\\s+(?:книгу|книжку|рецепт|совет|информацию|гайд|предмет)" + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	// Мозги-стратег.
	/** Крик «ищу пати» (роль, уровень). */
	private static final String[] LFP_SHOUTS =
	{
		"лфп %s %d, возьмите в пати",
		"ищу пати, %s %d ур",
		"кто на кач? %s %d, кидайте инвайт",
		"lfp %s %d",
		"го в пати кто-нибудь, %s %d"
	};
	/** Один охотник кричит «лфп» не чаще, все вместе — не чаще: торговый чат не для спама. */
	private static final long LFP_COOLDOWN = 1200000;
	private static final long LFP_GLOBAL_COOLDOWN = 120000;
	/** Столько после крика охотник «ищет пати» (так и говорит в чате). */
	private static final long LFP_WINDOW = 300000;
	/** Самопроверка STRATEGY: столько стратег думает и без живых игроков. */
	private static final long STRATEGY_TEST_DURATION = 600000;
	/** Ответа мозгов нет столько — запрос считается потерянным. */
	private static final long THINK_TIMEOUT = 60000;
	/** Сервер отказал стратегу (нет спота, не по уровню, занято) — следующее решение не позже чем через столько: модель выберет другое. */
	private static final long REFUSED_RETHINK = 60000;
	/** [[PARTY имя]] (протокол v1): кого звать — в этом радиусе (тот же спот) и в ±этих уровнях. */
	private static final int PARTY_ASK_RANGE = 3000;
	private static final int PARTY_ASK_LEVEL_GAP = 5;
	/** Живой игрок: ответ на окно «вступить в пати?» (у Mobius запрос живёт 15–30 с) и инвайт от лидера после просьбы в личку — ждать столько. */
	private static final long PARTY_INVITE_WAIT = 40000;
	private static final long PARTY_ASK_WAIT = 120000;
	/** BUY и SELL: в город ушёл, а до дел там не дошло (рейд, ивент) — через столько забыть. */
	private static final long TOWN_TASK_TTL = 600000;
	/** Риск охотника («Разум 2.0», шаг 6): спот «рано», если мобы выше его на столько уровней (обычному — 4). */
	private static final int CAUTIOUS_EARLY = 2;
	private static final int RECKLESS_EARLY = 6;
	/** Риск: SPOT_UP — мобы не выше своего уровня на столько (обычному — 3). */
	private static final int CAUTIOUS_UP = 1;
	private static final int RECKLESS_UP = 5;
	/** Риск: садится отдыхать при HP ниже (обычный — 45 %) и идёт в город, когда сосов и банок меньше (обычный — 20 %). */
	private static final double CAUTIOUS_REST_HP = 0.6;
	private static final double RECKLESS_REST_HP = 0.25;
	private static final double CAUTIOUS_SUPPLIES = 0.35;
	private static final double RECKLESS_SUPPLIES = 0.1;
	/** Риск: осторожный после стольких смертей за час уходит на спот слабее — не чаще раза в {@link #CAUTIOUS_RETREAT_GAP} мс. */
	private static final int CAUTIOUS_DEATHS = 2;
	private static final long CAUTIOUS_RETREAT_GAP = 3600000;
	/** Самопроверка NEAR: между шагами сценария; сколько потом думают настоящие мозги с «живым» рядом и как часто (кроме событий). */
	private static final long NEAR_TEST_GAP = 20000;
	private static final long NEAR_TEST_FREE = 300000;
	private static final long NEAR_TEST_THINK = 90000;
	/** Самопроверка NEAR: «живой» не оказался рядом с проверяемым за столько — отбой; проверяемый не дошёл до спота после YIELD — «живой» идёт к нему туда, где он есть. */
	private static final long NEAR_TEST_MEET = 60000;
	private static final long NEAR_TEST_YIELD = 120000;
	/** Самопроверка NEAR: вещь для TRADE, если в сумке нечего предложить, — Hard Leather Shirt (есть во всех хрониках, 28 400 в магазине). */
	private static final int NEAR_TEST_ITEM = 27;
	/** Самопроверка NEAR: «живого» не подняли за столько — встаёт на месте сам. */
	private static final long NEAR_TEST_DEAD = 90000;
	/** TRADE: отойти от мобов и трупов, чтобы поставить лавку, — не дольше, потом пробовать как есть. */
	private static final long TRADE_ROOM_WAIT = 30000;
	/** Событие с живым рядом («Разум 2.0», шаг 6) старше этого — уже не повод и не идёт в запрос. */
	private static final long TRIGGER_TTL = 60000;
	/** Самопроверка MIND: между шагами сценария. */
	private static final long MIND_TEST_GAP = 20000;
	/** Самопроверка MIND ждёт, пока в мир войдут все охотники, но не дольше этого с первого подходящего. */
	private static final long MIND_TEST_WAIT = 120000;
	/** Возраст мира (раздел 4.90): охотники входят по одному раз в 2 с, ждём всех. */
	private static final long WORLD_AGE_TEST_WAIT = 420000;
	/** Лишний сверх {@code HuntersMax} столько ждёт конца боя и пати охотников, дальше выходит и так (раздел 4.120). */
	private static final long SPARE_LEAVE_GRACE = 180000;
	/** Самопроверке HUNTERSMAX нужны все: входят по одному за тик. */
	private static final long HUNTERS_MAX_TEST_WAIT = 1800000;
	private static final long STRATEGY_LOG_INTERVAL = 60000;
	/** Настроение (патч 0026): после нападения живого игрока или смерти охотник столько настороже. */
	private static final long GUARDED_TIME = 600000;
	/** Смерть на споте уводит охотника на мобов послабее: на столько уровней за смерть, всего не больше {@link #SHY_MAX} (раздел 4.56). */
	private static final int SHY_STEP = 2;
	private static final int SHY_MAX = 8;
	/** Без новой смерти охотник поднимается обратно на один шаг {@link #SHY_STEP} за столько. */
	/** Смерть от руки игрока или пешки: тик замечает её не сразу. */
	private static final long SLAIN_TIME = 10000;
	private static final long SHY_TIME = 1800000;

	/** Заготовки названий лавок (до 29 знаков). */
	// Keep literal tr() calls so tools/phantoms_lang.py can discover and validate each translation key.
	static String randomStoreTitle()
	{
		return switch (Rnd.get(8))
		{
			case 0 -> PhantomText.tr("Дроп с охоты, недорого");
			case 1 -> PhantomText.tr("Продам с кача");
			case 2 -> PhantomText.tr("Шмот и ресы, налетай");
			case 3 -> PhantomText.tr("Распродажа лута");
			case 4 -> PhantomText.tr("Дёшево, торг уместен");
			case 5 -> PhantomText.tr("Всё с фарма, по чесноку");
			case 6 -> PhantomText.tr("Продаю лишнее");
			default -> PhantomText.tr("Лут по сходной цене");
		};
	}

	/** Родная зона расы: до {@link #HOME_LEVEL} уровня охотник качается там, если есть подходящий спот. */
	private static final Map<Race, String> HOME_REGIONS = new EnumMap<>(Race.class);
	static
	{
		HOME_REGIONS.put(Race.HUMAN, "TalkingIsland");
		HOME_REGIONS.put(Race.ELF, "ElvenTerritory");
		HOME_REGIONS.put(Race.DARK_ELF, "DarkElfTerritory");
		HOME_REGIONS.put(Race.ORC, "OrcTerritory");
		HOME_REGIONS.put(Race.DWARF, "DwarvenTerritory");
		PhantomCompat.addHomeRegions(HOME_REGIONS);
	}

	/** За проклятым оружием бегут столько ближайших охотников с кача, не дальше этого. */
	private static final int CURSED_SEEKERS = 3;
	private static final int CURSED_RANGE = 8000;
	/** Не добежал за столько, мс: следующая попытка — через {@link #CURSED_RETRY}. */
	private static final long CURSED_TIMEOUT = 180000;
	private static final long CURSED_RETRY = 600000;
	private static final int CURSED_PICKUP = 70;
	/** С оружием в руках столько без дела, мс: идёт на ближайший спот. */
	private static final long CURSED_IDLE = 20000;
	/** Как часто охотник на каче и в пати смотрит, на месте ли бафы набора (раздел 4.139). */
	private static final long BUFF_CHECK = 20000;
	/** Свои бафы на себя, когда бесплатного набора нет: следующий — через столько (раздел 4.206). */
	private static final long OWN_BUFF_GAP = 3000;
	/** Перебаф от того, что бафы слетели, — не чаще этого (раздел 4.139); после смерти и реса — сразу. */
	private static final long REBUFF_GAP = 300000;
	/** С оружием нападает на ближайшего в этом радиусе ({@link #cursedPrey}). */
	private static final int CURSED_PREY_RANGE = 1000;

	private enum Phase
	{
		/** На споте: бой AutoPlay, отдых, поводок. */
		HUNT,
		/** В городе: дела (хлам, покупки), потом обратно. */
		TOWN,
		/** В Гиране на своей лавке. */
		STORE,
		/** Позвали криком: бежит к позвавшему и ждёт инвайта. */
		RECRUIT,
		/** В пати: ведёт {@link PhantomCompanionManager}, как напарника. */
		PARTY,
		/** Проклятое оружие: бежит за ним или держит в руках. Отдельная фаза: все дела охотника (город, лавка, пати, рейд, ивенты) — только из HUNT. */
		CURSED
	}

	/** У каждого вопроса свой ответ. После выхода и при замене вопроса старый ответ никто не заберёт. */
	private record BrainQuestion(Player player, long since, Facts facts, Map<Decision, String> options, CompletableFuture<String> answer)
	{
	}

	private static class Hunter
	{
		final PhantomTemplate template;
		volatile HuntSpot spot;
		final PhantomHardSpots.Retreat retreat = new PhantomHardSpots.Retreat();
		int level = -1;
		long deadSince;
		boolean entryProtected;
		boolean needBuff;
		/** Бафы (раздел 4.139): когда смотреть снова и сколько бафов набора было на нём после последнего бафа. */
		long buffCheckAt;
		int buffPeak;
		long rebuffAt;
		/** За чем бежит (фаза CURSED) и докуда. */
		WorldObject cursedItem;
		long cursedUntil;
		/** Снова бежать за проклятым оружием — не раньше. */
		long cursedRetry;
		/** Держит его в руках: пропадёт — взять своё оружие. */
		boolean cursedHeld;
		long cursedIdleSince;
		/** Место в очереди ({@link PhantomSeats}): предел {@code HuntersMax} оставляет первых. Запас «следующего поколения» (4.155) — за всеми. */
		final int order;
		/** По настоящим суткам сейчас в сети; выключены — всегда. */
		volatile boolean scheduled = true;
		/** Герой живого хозяина (раздел 4.250): клан, ПК, осады, свои лавки и прочее необратимое — не для него. */
		boolean guest;
		/** Человек выходит, чтобы зайти вторым героем (раздел 4.188): прощаться незачем. */
		boolean switching;
		long lastStore;
		long lastActive;
		int roams;
		/** Где и с каких пор стоит ({@link #frozen}), сколько раз подряд сбрасывался на этом месте. */
		int frozenX;
		int frozenY;
		long frozenSince;
		long frozenCheck;
		int frozenResets;
		/** Пачка ещё помнит прежнюю цель за стеной. Пока она не видна, её сразу обратно не ставим. */
		int frozenMob;
		long frozenAvoidUntil;
		/** Обход к мобу за препятствием и всё, что о нём помнит. */
		final PhantomDetour around = new PhantomDetour();
		long retryAt;
		/** Войти не вышло. Второй герой того же человека до этого времени играет вместо него ({@link PhantomPersons}). */
		volatile long stuckUntil;
		/** С какого времени ждёт, пока игрок отойдёт, чтобы улететь на спот; 0 — не ждёт. */
		long leapSince;
		/** Начало того ожидания, в котором уже попрощался с живым. */
		long wavedForLeap;
		/** За этот перелёт он платит, как у гейткипера. */
		boolean leapPays;
		/** Срок пешей дороги, при ненулевом leapSince — срок повтора перелёта. 0 — не в пути. */
		long walkBackUntil;
		/** Сколько раз подряд не дошёл до спота ногами (застрял в геодате). */
		int walkFails;
		/** Обход в дороге (патч 0045): номер поворота из {@link #WALK_TURNS} и расстояние до спота (в городе — до гейткипера, патч 0046) на прошлом тике; на маршруте — до его точки. */
		int walkTurn;
		double walkLastDistance;
		/** Маршрут дороги ногами ({@link PhantomPath}), точка, к которой бежит, и сколько раз маршрут строился заново. {@code null} — без маршрута, поворотами. */
		List<Location> walkRoute;
		int walkRouteIndex;
		int walkReplans;
		/** Дорога из города ({@link PhantomTownRoads}): обычному поиску она не по окну. */
		boolean walkTown;
		/** Сколько времени в этой дороге ушло на бой. */
		long walkFought;
		/** Вышел из города ногами и до спота ещё не добрался. Улетит — заплатит, как у гейткипера. */
		boolean leftTown;
		/** В пати ли он, пока жив: к разбору смерти пати погибшего ведущего уже распущена. */
		boolean leftPack;
		/** Только на текущий переход. Во время паузы не запускаем поиск каждый тик. */
		long walkRetryAt;
		HuntSpot emptySpot;
		long emptySince;
		/** Последняя проверка дороги и расстояние до спота тогда (патч 0044). */
		long walkProgressAt;
		double walkProgressDistance;
		/** Из города на далёкий спот: бежит к гейткиперу, у него — телепорт на этот спот. {@code null} — не бежит. */
		HuntSpot gatekeeperSpot;
		/** Место было опасным уже при выборе (других не нашлось): в дороге не отменять. */
		boolean gatekeeperRisky;
		Location gatekeeperAt;
		long gatekeeperUntil;
		/** Живой не пошёл с пачкой в город: возвращаются к нему сюда ({@link #toGuest}). */
		HuntSpot guestSpot;
		/** Когда снова смотреть, не пора ли в город всей пачкой ({@link PhantomPackTown}). */
		long packTownAt;
		/** Можно ли дойти ногами, считает отдельный поток; пока не ответил — стоит. {@code null} — не спрашивал. */
		CompletableFuture<List<Location>> road;
		/** Обход вне города. С гейткипером общий только режим ожидания ответа. */
		PhantomSpotPaths.Ticket detour;
		// Квесты-симуляция: какой взял (уровень, 0 — никакого), когда сделает, сделал — несёт сдавать.
		/** Место, куда квест его пока не зовёт. */
		HuntSpot questShun;
		long questShunUntil;
		/** В этот заход в город ходил по настоящему квесту. */
		boolean questWalk;
		int questLevel;
		long questUntil;
		boolean questReady;
		long questSaved;
		// Доход с охоты для лаунчера: прирост адены, пока он на споте, с выхода в мир.
		long earned;
		long lastAdena = -1;
		long earnedSince;
		/** Живой игрок, который на него напал (ПвП): охотник бьёт его, пока тот рядом. */
		volatile int enemyId;
		volatile long enemySeen;
		/** Махач (патч 0037): драку начал он сам — бьёт только того, кто ответил и флагнулся; когда начал. */
		volatile boolean brawlAggressor;
		volatile long brawlSince;
		/** Кровь за кровь (раздел 4.44, {@link PhantomPk}): напал на обидчика и добивает его — не отходит, как в махаче. */
		volatile boolean revenge;
		/** За что добивает; {@code null} — кровь за кровь. */
		volatile PhantomPkModel.Motive motive;
		/** Красный (раздел 4.246): с какого времени, пора ли сменить место, откуда ушёл, вынесли ли уже из города. */
		long red;
		volatile boolean redMove;
		HuntSpot redAvoid;
		boolean redOut;
		/** Дорога красного перегонами: план, оставшиеся места, откуда вышел, дорога до ближнего. */
		CompletableFuture<PhantomRedRoads.Route> redPlan;
		final Deque<HuntSpot> redRoad = new ArrayDeque<>();
		HuntSpot redFrom;
		CompletableFuture<List<Location>> redLeg;
		long redLegUntil;
		/** Дойти некуда: куда можно за плату, до какого времени не искать снова, когда платил последний раз. */
		HuntSpot redFly;
		long redWaitUntil;
		long redFlewAt;
		/** Ответил «сорян» на предъяву за моба (патч 0037) — уйти на другой спот на ближайшем тике. */
		volatile boolean yieldRequested;
		// Экономика и пати.
		volatile Phase phase = Phase.HUNT;
		long phaseUntil;
		boolean choresDone;
		PhantomTownStop townStop;
		PhantomTownStop.Shopping shopping;
		long lastTown;
		/** Сколько слотов сумки занято после прошлого города (и лавки): по сумке в город — только когда она с тех пор выросла ({@link #bagNeedsTown}). */
		int bagAfterTown;
		int slotsAfterTown;
		long loadAfterTown;
		boolean storeTrip;
		long lastStoreSession;
		boolean storeOpen;
		int storeTries;
		/** Лавка скупки (раздел 4.29): что скупает; 0 — лавка продажи. */
		int buyItemId;
		/** Сезонное событие (раздел 4.34): к какому NPC события идёт (objectId), до какого времени; когда был у NPC событий последний раз. */
		int eventNpcId;
		long eventUntil;
		long lastEventVisit;
		/** Для «Мой мир» (activity в L2HubHunters.json): событие, NPC, что сделал; стоит у NPC до этого времени. */
		String eventTitle;
		String eventNpcName;
		String eventResult;
		long eventStandUntil;
		/** Сколько раз вещь (objectId) не продалась в лавке: после двух — NPC. */
		final Map<Integer, Integer> unsold = new ConcurrentHashMap<>();
		volatile int recruiterId;
		volatile long recruitArriveAt;
		boolean recruitArrived;
		/** Позвали в пати на РБ (раздел 4.140): долетев, вступает сам, без инвайта. */
		volatile boolean recruitRaid;
		// Мозги-стратег.
		long nextThink;
		BrainQuestion question;
		/** Решение ждёт исполнения вне боя. */
		volatile Choice choice;
		volatile Choice lastChoice;
		/** Куда вели бы смены спота — посчитано при вопросе, модель видит названия. */
		HuntSpot upSpot;
		HuntSpot downSpot;
		long spotSince;
		/** {@link PhantomWorldTime#natural} на приходе. */
		long spotExp;
		final PhantomSpotPace pace = new PhantomSpotPace();
		long afkUntil;
		long lfpUntil;
		long lastLfp;
		/** Стратег решил сесть в лавку: в городе — в лавку, даже если с прошлой не прошло 30 минут. */
		boolean wantStore;
		/** Стратег велел купить или продать вещь по имени (BUY, SELL): в городе — первым делом, итог — в это решение. */
		Choice townTask;
		/** Стратег позвал живого игрока в пати или попросился к нему ([[PARTY имя]]): кого, до какого времени ждать и сам ли звал (окно «вступить в пати?»). */
		volatile Choice partyAsk;
		int partyAskId;
		long partyAskUntil;
		boolean partyAskInvited;
		/** «Разум 2.0», шаг 6: событие с живым рядом — внеочередное решение стратега, когда было прошлое; куда уйти по YIELD (посчитано при вопросе). */
		volatile PhantomNear.Trigger trigger;
		long lastTrigger;
		HuntSpot yieldSpot;
		/** Риск: осторожный уходил на спот слабее после смертей. */
		long lastRetreat;
		/** В каком городе сел или садится с лавкой ({@link PhantomMarketTowns}). */
		String storeTown = PhantomMarketTownModel.GIRAN.id();
		/** Ради чего летел с лавкой: билет окупает именно это. */
		PhantomStoreTrip.Kind storeKind = PhantomStoreTrip.Kind.ANY;
		/** Дорога с лавкой не окупалась: до этого времени на каче не пересчитывает. */
		long storeDearUntil;
		/** Сколько приносит заход между городами, сглаженно; меньше нуля — ещё не измерено (раздел 4.244). */
		long haul = -1;
		long earnedInTown;
		/** На билет не хватило, место попроще — заработать: здесь его «перерос» не гонит. */
		HuntSpot earnSpot;
		long earnCheckAt;
		/** Не на что и некуда: до этого времени новый спот не ищет. */
		long poorUntil;
		/** Говорил живому в пати, что не хватает на дорогу. */
		long poorSaid;
		/** Отсюда ушёл без денег на билет, потому что там пусто или не выходит: пока не возвращается. */
		HuntSpot badSpot;
		long badUntil;
		/** Куда ногами не вышло и когда. */
		final Map<HuntSpot, Long> noWay = new ConcurrentHashMap<>();
		/** Рынок (патч 0035): за чем идёт в лавку на площади Гирана и до какого времени; {@code null} — не идёт. */
		PhantomMarket.Offer shop;
		PhantomRegularBuyer regularBuyer;
		long shopUntil;
		final Deque<Long> deaths = new ArrayDeque<>();
		/** Последняя смерть — для настроения: его читают и потоки чата, а {@link #deaths} — только тик. */
		volatile long lastDeath;
		PhantomInstanceDeath lastFall;
		/** Когда его убил игрок или другая пешка: это не вина спота. */
		volatile long slainAt;
		/** Когда лёг на чужом деле: в караване, на сцене, по дороге к дуэли. Свой спот тут ни при чём. */
		volatile long awayAt;
		/** В последней пати был живой игрок. */
		boolean withHuman;
		/** Когда телепорт поставил его на спот. */
		long landedAt;
		/** Туда же, но только если прилетел один и смерть на этом прилёте ещё не засчитана ({@link PhantomLandings}). */
		HuntSpot landedSpot;
		/** Прилетел во главе пати: её смерть считается отдельно. */
		boolean landedPack;
		/** Место, закрытое одиночке, куда он привёл пати ({@link #stranded}). */
		HuntSpot packSpot;
		long strandedSince;
		/** После смертей на споте: на сколько уровней ниже обычного берёт мобов и когда поднимется на шаг ({@link #shy(Hunter, long)}). */
		int shy;
		long shyUntil;
		// Отношения (патч 0032): часы игры, мс; «качались вместе» — сколько мс с каждым живым из пати и сколько раз засчитано.
		volatile long played;
		volatile boolean playedLoaded;
		long playedTick;
		final Map<Integer, Long> together = new ConcurrentHashMap<>();
		final Map<Integer, Integer> togetherAwards = new ConcurrentHashMap<>();
		long togetherTick;
		/** С какого момента он сверх {@code HuntersMax}: 0 — в пределах. */
		volatile long spareSince;

		Hunter(PhantomTemplate template, int order)
		{
			this.template = template;
			this.order = order;
		}

		/**
		 * @return сверх предела {@code HuntersMax} (раздел 4.120): в мир не входит, персонаж, клан и связи ждут в базе
		 */
		boolean spare()
		{
			// Жизненный цикл (раздел 4.151): пришедший новичком на освободившееся место не лишний. Запас «следующего поколения» (4.155) — в мире только так.
			return (template.isReserve() || ((PhantomHuntersConfig.HUNTERS_MAX > 0) && (order >= PhantomHuntersConfig.HUNTERS_MAX))) && !PhantomLifecycle.getInstance().joined(template.getName());
		}
	}

	private final Roster _hunters = new Roster();
	
	/** Герой-гость ({@link PhantomGuests}) находится по имени, а в обходах, подсчётах и {@link #isHunter} его нет: то, что решают за всех сразу, его не касается. */
	private static final class Roster extends ConcurrentHashMap<String, Hunter>
	{
		private static final long serialVersionUID = 1L;
		final transient Map<String, Hunter> guests = new ConcurrentHashMap<>();
		
		@Override
		public Hunter get(Object name)
		{
			final Hunter hunter = super.get(name);
			return (hunter != null) || guests.isEmpty() ? hunter : guests.get(name);
		}
		
		@Override
		public boolean containsKey(Object name)
		{
			return super.get(name) != null;
		}
	}
	private final Map<Integer, Long> _lfmCooldowns = new ConcurrentHashMap<>();
	private volatile boolean _wanted;
	// Камеры поддерживают жизнь мира, но не входят в список покупателей, целей и участников событий.
	static volatile java.util.function.IntSupplier cameras = () -> 0;

	static boolean awake(int players)
	{
		return (players > 0) || (cameras.getAsInt() > 0);
	}

	/** Живых игроков в игре (раз в 10 с). */
	private volatile int _realPlayers;
	/** Счёт убитых мобов для итога решения (result) подписан. */
	private boolean _killListener;
	private volatile long _strategyTestUntil;
	private int _strategyTestCount;
	/** Самопроверка MIND: чей сценарий и какой шаг. */
	private volatile Hunter _mindTest;
	/** С какого времени самопроверка MIND ждёт входа всех охотников; 0 — не ждёт. */
	private long _mindWaitSince;
	private int _mindStep;
	/** Самопроверка NEAR: проверяемый, «живой» (охотник, которого шаг 6 считает живым игроком), шаг и время следующего, начало сценария, до какого времени думают настоящие мозги (0 — сценарий). */
	private volatile Hunter _nearTest;
	private volatile Hunter _nearLive;
	private int _nearStep;
	private long _nearNext;
	private long _nearStarted;
	private long _nearFreeUntil;
	private volatile long _lastLfp;
	private volatile long _lastStrategyLog;
	private volatile long _lastStrategyFailLog;
	private long _lastControl;
	private long _storeCheckAt = -1;
	private int _freeStores;
	private long _tickLogAt;
	private long _tickCount;
	private long _tickTotal;
	private long _tickMax;
	private long _tickOver;
	private long _configModified;
	/** Какой {@code HuntersMax} уже сказан в логе. */
	private int _maxLogged;
	private long _lastRealPlayer;
	private ScheduledFuture<?> _task;
	private final PhantomDatabase _database = new PhantomDatabase();

	protected PhantomHunterManager()
	{
	}

	/**
	 * Вызывается из {@link PhantomManager#onServerStart()}.
	 */
	public synchronized void start()
	{
		final File file = new File(PhantomHuntersConfig.PHANTOM_HUNTERS_CONFIG_FILE);
		_configModified = file.lastModified();
		final List<PhantomTemplate> table = PhantomData.getInstance().getHunters();
		final int[] seats = PhantomSeats.order(table);
		int row = 0;
		for (PhantomTemplate template : table)
		{
			_hunters.put(template.getName().toLowerCase(), new Hunter(template, seats[row++]));
		}
		final PhantomTemplate outcast = PhantomOutcast.getInstance().template();
		if ((outcast != null) && !_hunters.isEmpty())
		{
			adoptOutcast(outcast);
		}

		if (_hunters.isEmpty())
		{
			LOGGER.info(getClass().getSimpleName() + ": No hunters in L2HubPhantoms.xml.");
			return;
		}

		HuntSpotData.getInstance();
		PhantomRelations.getInstance().start();
		if (!_killListener)
		{
			_killListener = true;
			PhantomCompat.addAttackableKillListener(this, this::onMobKilled);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + _hunters.size() + " hunters, mode " + PhantomHuntersConfig.HUNTERS_MODE + ".");
		if ((_task == null) || _task.isDone())
		{
			_task = ThreadPool.scheduleAtFixedRate(this::tick, 5000, TICK);
		}
	}

	// ---------- Танатос, пока растёт (PhantomOutcast) ----------

	/** Место в мире у него вне очереди: предел {@code HuntersMax} и смена поколений его не касаются. */
	void adoptOutcast(PhantomTemplate template)
	{
		_hunters.put(template.getName().toLowerCase(), new Hunter(template, -1));
	}

	/** Вырос: из охотников уходит, персонаж остаётся в базе. */
	void releaseOutcast(PhantomTemplate template)
	{
		final Hunter hunter = _hunters.remove(template.getName().toLowerCase());
		final Player player = PhantomManager.getInstance().getPhantom(template);
		if ((hunter == null) || (player == null))
		{
			return;
		}
		if (hunter.phase == Phase.PARTY)
		{
			PhantomCompanionManager.getInstance().release(template, false);
		}
		closeStore(hunter, player);
		PhantomCatacombHunt.leaving(player);
		PhantomManager.getInstance().despawnHunter(template);
	}

	/** Может бросить кач ради сцены. */
	boolean outcastFree(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.phase != Phase.STORE) && freeForGroup(hunter, player, now);
	}

	/**
	 * @param template охотник
	 * @return чем он сейчас занят — для мозгов, от его лица
	 */
	public String stateForBrain(PhantomTemplate template)
	{
		final Hunter hunter = _hunters.get(template.getName().toLowerCase());
		final Player player = PhantomManager.getInstance().getPhantom(template);
		if ((hunter == null) || (player == null))
		{
			return "сейчас не в игре";
		}

		if (player.isDead())
		{
			if (System.currentTimeMillis() < PhantomRelations.getInstance().reviveCastUntil(player))
			{
				return "тебя убили, лежишь — и тебя как раз ресают";
			}
			return hunter.phase != Phase.PARTY && (PhantomHuntersConfig.HUNTER_REVIVE_WAIT > 0) && reviverNear(player) ? "тебя убили, лежишь и ждёшь реса — рядом игрок, может реснёт" : "тебя только что убили, лежишь и скоро вернёшься в город";
		}

		final String wallet = PhantomRed.note(player) + "; в кармане " + money(player.getAdena()) + " адены";
		switch (hunter.phase)
		{
			case TOWN:
			{
				final long afk = hunter.afkUntil - System.currentTimeMillis();
				if (afk > 0)
				{
					return "отдыхаешь в городе " + MapRegionData.getInstance().getClosestTownName(player) + ", сидишь афк ещё минут " + Math.max(1, afk / 60000) + ", потом снова на кач" + wallet;
				}
				return "зашёл в город " + MapRegionData.getInstance().getClosestTownName(player) + ": сдать хлам, купить сосы и шмот, потом обратно на кач" + wallet;
			}
			case STORE:
			{
				if (hunter.buyItemId > 0)
				{
					final TradeList list = player.getBuyList();
					final TradeItem wanted = list.getItemCount() > 0 ? list.getItems().iterator().next() : null;
					return "сидишь в " + PhantomMarketTowns.name(player).in() + " в лавке скупки: копишь на " + (wanted != null ? wanted.getItem().getName() + " и даёшь за неё " + money(wanted.getPrice()) + " — дешевле, чем в магазине" : "шмот") + wallet;
				}
				return "сидишь на своей лавке в " + PhantomMarketTowns.name(player).in() + ", продаёшь дроп с охоты" + wallet;
			}
			case RECRUIT:
			{
				final Player recruiter = World.getPlayer(hunter.recruiterId);
				return "идёшь в пати к " + (recruiter != null ? recruiter.getName() : "тому, кто звал в чате") + ", ждёшь инвайта" + wallet;
			}
			default:
			{
				final String raid = PhantomRaid.getInstance().raidOf(player);
				if (PhantomRaid.RIFT.equals(raid) || PhantomRaid.KAMALOKA.equals(raid))
				{
					return "ведёшь пати в " + (PhantomRaid.RIFT.equals(raid) ? "Dimensional Rift" : "Камалоку") + ": собрал пешек, ждёте вход или уже бьётесь внутри" + wallet;
				}
				if (raid != null)
				{
					return "ведёшь рейд на РБ " + raid + ": собрал пати, ждёте у босса остальных или уже бьёте его" + wallet;
				}
				final String fishing = PhantomFishing.stateForBrain(player);
				if (fishing != null)
				{
					return fishing + wallet;
				}
				final String where = hunter.spot != null ? "качаешься на споте " + hunter.spot.name + " (мобы " + hunter.spot.min + "-" + hunter.spot.max + " ур.)" : "только вышел в игру и выбираешь, где качаться";
				final long now = System.currentTimeMillis();
				final String lfp = now < hunter.lfpUntil ? "; ищешь пати — только что кричал в чат, ждёшь инвайта" : "; соло, ни с кем не ходишь";
				final Choice last = hunter.lastChoice;
				final String thought = (last != null) && !last.thought.isEmpty() && ((now - last.at) < 900000) ? "; недавно думал: «" + last.thought + "»" : "";
				return where + (player.isSitting() ? ", сейчас сидишь отдыхаешь" : "") + lfp + wallet + thought;
			}
		}
	}

	/**
	 * Настроение охотника (патч 0026) — из состояния, без модели: для «заговорить первым», «встрять» и мозгов.
	 * @param player фантом
	 * @return настроение; {@code null} — не охотник или настроение выключено ({@link PhantomHuntersConfig#HUNTER_MOOD})
	 */
	public PhantomMood mood(Player player)
	{
		final Hunter hunter = player != null ? _hunters.get(player.getName().toLowerCase()) : null;
		return hunter != null ? mood(hunter, player, System.currentTimeMillis()) : null;
	}

	private static PhantomMood mood(Hunter hunter, Player player, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_MOOD || player.isDead())
		{
			return null;
		}

		final Phase phase = hunter.phase;
		if ((player.getCurrentHp() < (player.getMaxHp() * 0.35)) || (player.getCurrentMp() < (player.getMaxMp() * 0.2)) || ((phase == Phase.HUNT) && player.isSitting()))
		{
			return PhantomMood.TIRED;
		}
		if ((hunter.enemyId != 0) || ((now - hunter.enemySeen) < GUARDED_TIME) || ((now - hunter.lastDeath) < GUARDED_TIME))
		{
			return PhantomMood.GUARDED;
		}
		final boolean afk = (phase == Phase.TOWN) && (hunter.afkUntil > now);
		if ((phase == Phase.RECRUIT) || (phase == Phase.PARTY) || ((phase == Phase.TOWN) && !afk) || (hunter.walkBackUntil > now))
		{
			return PhantomMood.FOCUSED;
		}
		if (afk || ((phase == Phase.HUNT) && (hunter.roams > 0)))
		{
			return PhantomMood.RESTLESS;
		}
		return hunter.template.getSocial() >= 1.5 ? PhantomMood.SOCIABLE : PhantomMood.CALM;
	}

	static String money(long adena)
	{
		if (adena >= 1000000)
		{
			return String.format(Locale.ROOT, PhantomSpeech.line("%.1fкк"), adena / 1000000.0);
		}
		return adena >= 1000 ? (adena / 1000) + PhantomSpeech.line("к") : String.valueOf(adena);
	}

	// ---------- Тик ----------

	private void tick()
	{
		// При остановке сервер сам выводит охотников при любом режиме массового входа.
		if (Shutdown.getInstance().isAlive())
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (_database.down(now))
		{
			return;
		}
		final long started = System.nanoTime();
		if ((now - _lastControl) >= CONTROL_INTERVAL)
		{
			_lastControl = now;
			if (PhantomHuntersConfig.HUNTER_PATH_STATES)
			{
				ROUTES.entrySet().removeIf(entry -> entry.getValue().expired(now));
			}
			try
			{
				control(now);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": control failed.", e);
			}
		}

		boolean spawnedOne = false;
		long spawnNanos = 0;
		final long spawnBudget = PhantomHuntersConfig.HUNTER_SPAWN_TICK_MS * 1000000L;
		final boolean budget = PhantomHuntersConfig.HUNTER_TICK_BUDGET;
		GATE_QUEUE.begin(budget);
		SAVES.begin(budget);
		final boolean stagger = budget && PhantomCompat.MARKET_GEAR && PhantomHuntersConfig.HUNTER_TOWN_ERRANDS;
		// Без торговли накопившаяся очередь опасна так же: просроченные записи шли бы все за один тик.
		SAVES.limitBacklog(budget && PhantomCompat.MARKET_GEAR);
		TOWN_FINISH.begin(stagger);
		TOWN_RETURN.begin(stagger);
		long last = System.nanoTime();
		for (Hunter hunter : _hunters.values())
		{
			if (Shutdown.getInstance().isAlive())
			{
				break;
			}
			// Прошлый думал долго: если это ждали базу, остальных до её возвращения не спрашиваем.
			if (((System.nanoTime() - last) > PhantomDatabase.SLOW) && _database.down(System.currentTimeMillis()))
			{
				break;
			}
			last = System.nanoTime();
			try
			{
				final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
				if (player == null)
				{
					hunter.question = null;
					// Входят по одному за тик, чтобы не грузить сервер разом; при HunterSpawnTickMs — сколько успеют за это время, один всегда войдёт.
					if (_wanted && hunter.scheduled && (!spawnedOne || (spawnNanos < spawnBudget)) && (now >= hunter.retryAt) && PhantomPersons.mayEnter(hunter.template.getName()))
					{
						// Поиск по имени мог ждать базу, пока сервер начал отключать игроков.
						if (Shutdown.getInstance().isAlive())
						{
							break;
						}
						spawnedOne = true;
						final long spawnStarted = System.nanoTime();
						spawn(hunter, now);
						spawnNanos += System.nanoTime() - spawnStarted;
					}
					continue;
				}

				if (!_wanted || (!hunter.scheduled && (mayLeave(hunter, player) || spareMayLeave(hunter, player, now) || (PhantomOutcast.child(hunter.template) && !player.isInCombat() && !player.isInParty()))))
				{
					if (_wanted)
					{
						if (hunter.spare())
						{
							LOGGER.info(getClass().getSimpleName() + ": " + hunter.template.getName() + " (" + player.getLevel() + ") logs off: " + (hunter.template.isReserve() ? "next generation reserve, not joined" : "beyond HuntersMax " + PhantomHuntersConfig.HUNTERS_MAX) + (player.isInParty() ? ", leaves the party" : "") + (player.isInCombat() ? ", drops the fight" : "") + ".");
							PhantomHunterParty.getInstance().leaderLeaves(player, now);
						}
						else
						{
							LOGGER.info(getClass().getSimpleName() + ": " + hunter.template.getName() + " (" + player.getLevel() + ") logs off " + (hunter.switching ? "to play " + PhantomPersons.other(hunter.template.getName()) : "by the daily rhythm") + ".");
							if (!hunter.switching)
							{
								PhantomAbsence.onLeave(player, now);
							}
						}
					}
					if (hunter.phase == Phase.PARTY)
					{
						PhantomCompanionManager.getInstance().release(hunter.template, false);
					}
					closeStore(hunter, player);
					if (PhantomHuntersConfig.HUNTER_QUESTS && (hunter.questLevel > 0))
					{
						saveQuest(hunter, player, now);
					}
					hunter.question = null;
					PhantomCatacombHunt.leaving(player);
					PhantomManager.getInstance().despawnHunter(hunter.template);
					continue;
				}

				if (PhantomTownStop.needsReload(player))
				{
					continue;
				}

				// До think(): у Эпилога в самом начале решения может вмешаться приглашение в пати.
				if (hunter.townStop != null)
				{
					final boolean waiting = hunter.townStop.waiting(now) && (hunter.phase == Phase.TOWN) && !hunter.choresDone
						&& (hunter.lastTown == hunter.townStop.visit) && (hunter.enemyId == 0);
					if (hunter.townStop.finish(player, waiting, now))
					{
						hunter.townStop = null;
					}
				}

				acceptAnswer(hunter, player, now);
				if (hunter.entryProtected)
				{
					hunter.entryProtected = false;
					player.setSpawnProtection(false);
				}
				think(hunter, player, now);
				PhantomClassCards.settle(player, now);
				PhantomFarLife.getInstance().after(player, onSpot(hunter) && !booked(player) ? hunter.spot : null, hunter.phase.name(), now);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + hunter.template.getName() + " tick failed.", e);
			}
		}
		for (Hunter hunter : _hunters.guests.values())
		{
			guest(hunter, now);
		}
		TOWN_FINISH.end();
		TOWN_RETURN.end();
		GATE_QUEUE.end();
		SAVES.end();
		final long took = System.nanoTime() - started;
		noteTick(took, now);
		PhantomFarLife.getInstance().tickTook(took);
	}

	/**
	 * Замер для нагрузочных прогонов (раздел 4.109, {@code HunterTickLogMinutes}): средний и худший тик за период, сколько тиков не уложились в свой период.
	 */
	private void noteTick(long nanos, long now)
	{
		if (PhantomHuntersConfig.HUNTER_TICK_LOG_MINUTES <= 0)
		{
			return;
		}

		_tickCount++;
		_tickTotal += nanos;
		_tickMax = Math.max(_tickMax, nanos);
		if (nanos > (TICK * 1000000))
		{
			_tickOver++;
		}
		if (_tickLogAt == 0)
		{
			_tickLogAt = now;
		}
		else if ((now - _tickLogAt) >= (PhantomHuntersConfig.HUNTER_TICK_LOG_MINUTES * 60000L))
		{
			LOGGER.info(getClass().getSimpleName() + ": Tick: " + _tickCount + " ticks, avg " + (_tickTotal / _tickCount / 1000000) + " ms, max " + (_tickMax / 1000000) + " ms, over period " + _tickOver + ", hunters in world " + inWorld().size() + ".");
			_tickLogAt = now;
			_tickCount = 0;
			_tickTotal = 0;
			_tickMax = 0;
			_tickOver = 0;
		}
	}

	/**
	 * Настоящие сутки (раздел 4.62): время вышло, но живого и начатое дело не бросают: пати живого, рейд, ивент, олимпиада, дуэль, бой, разговор, обмен, смерть. Сорванное сохранение сначала дописывается (раздел 4.185).
	 * @return можно выйти из игры сейчас
	 */
	private boolean mayLeave(Hunter hunter, Player player)
	{
		return (hunter.phase != Phase.PARTY) && !PhantomTownStop.needsReload(player) && !player.isDead() && !player.isInCombat() && (hunter.enemyId == 0) && !engaged(player) && !PhantomOlympiad.getInstance().isBusy(player);
	}

	/**
	 * Охотник сверх {@code HuntersMax} (раздел 4.120): по настоящим суткам он может часами ждать паузы в бою или конца чужой пати охотников. Подождал {@link #SPARE_LEAVE_GRACE} — выходит и из боя с мобом, и из такой пати.
	 * Живого не бросает: ни его пати, ни драку с ним; начатое дело тоже ({@link #engaged}) и матч олимпиады, с подбора пары: уход до телепорта — неявка, она отменила бы бой живому сопернику. Очередь на олимпиаду не держит: один в ней простоял бы до конца периода, а запись снимет сам выход.
	 * @return можно выйти из игры сейчас
	 */
	private boolean spareMayLeave(Hunter hunter, Player player, long now)
	{
		if (!hunter.spare() || (hunter.spareSince == 0) || ((now - hunter.spareSince) < SPARE_LEAVE_GRACE) || player.isDead() || engaged(player) || player.isInOlympiadMode() || (player.getOlympiadGameId() >= 0))
		{
			return false;
		}

		final PhantomManager phantoms = PhantomManager.getInstance();
		if (player.isInParty())
		{
			for (Player member : player.getParty().getMembers())
			{
				if (!phantoms.isPhantom(member))
				{
					return false;
				}
			}
		}
		final Player enemy = hunter.enemyId == 0 ? null : World.getPlayer(hunter.enemyId);
		return ((enemy == null) || phantoms.isPhantom(enemy)) && !(player.isInCombat() && (player.getTarget() instanceof Player target) && !phantoms.isPhantom(target));
	}

	/** Уже занят, хотя фаза у него прежняя: сцена, праздник, традиция. Другое дело пешек его оттуда не забирает. */
	static boolean booked(Player player)
	{
		return PhantomCatacombHunt.busy(player) || PhantomOutcast.getInstance().plays(player) || PhantomTrial.getInstance().standIn(player) || PhantomNewYear.getInstance().isGuest(player) || PhantomTraditions.getInstance().awaits(player);
	}

	/**
	 * @return начатое дело, которого не бросают: разговор и пати с живым (фокус), рейд, ивент, дуэль, обмен, сцена и праздник, тайна
	 */
	static boolean engaged(Player player)
	{
		final String focus = PhantomFocus.getInstance().of(player);
		return "talk".equals(focus) || "party".equals(focus) || PhantomMeetings.getInstance().attends(player) || (PhantomRaid.getInstance().raidOf(player) != null) || PhantomEvents.getInstance().isBusy(player) || PhantomDuel.getInstance().isBusy(player) || PhantomTrade.getInstance().holds(player) || booked(player) || PhantomManager.getInstance().isSecret(player);
	}

	/** Ещё качается, но его уже ждёт другое дело: дуэль, ивент, рейд, встреча, сцена, ответ живого на просьбу о пати. Сам пати не собирает и в чужую не просится. */
	static boolean leavesSoon(Player player, long now)
	{
		return awaited(player, now) || PhantomPkNature.getInstance().holds(player, now) || PhantomSupportCalls.getInstance().waits(player, now);
	}

	/** То же без объявленного нападения: о нём спрашивает само нападение. */
	static boolean awaited(Player player, long now)
	{
		return PhantomRed.is(player) || PhantomDuel.getInstance().isBusy(player) || PhantomEvents.getInstance().isBusy(player) || (PhantomRaid.getInstance().raidOf(player) != null) || booked(player) || PhantomMeetings.due(player.getName(), now);
	}

	/**
	 * Споры за спот (раздел 4.64): знакомый по уровню бросает свой кач и идёт на спот зовущего.
	 * @return кто идёт, {@code null} — некому
	 */
	Player callToSpot(Player caller)
	{
		final Hunter me = _hunters.get(caller.getName().toLowerCase());
		final HuntSpot spot = me == null ? null : me.spot;
		if (spot == null)
		{
			return null;
		}
		final long now = System.currentTimeMillis();
		for (Hunter other : _hunters.values())
		{
			final Player friend = other == me ? null : PhantomManager.getInstance().getPhantom(other.template);
			if ((friend != null) && isHunting(friend) && !friend.isInParty() && (other.spot != spot) && (Math.abs(friend.getLevel() - caller.getLevel()) <= 5) && (PhantomRaid.getInstance().raidOf(friend) == null) && PhantomRegulars.knows(caller, friend) && !PhantomNear.getInstance().isTestPlayer(friend) && !PhantomHardSpots.avoid(friend, spot, now) && (roadCost(other, friend, spot, now) >= 0))
			{
				moveToSpot(other, friend, spot);
				return friend;
			}
		}
		return null;
	}

	// ---------- Вылазки клана (PhantomSorties) ----------

	/**
	 * @return спот, где охотник качается, или {@code null}
	 */
	HuntSpot spotOf(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return hunter == null ? null : hunter.spot;
	}

	/**
	 * @return спот, на котором игрок сейчас стоит, или {@code null}
	 */
	static HuntSpot spotAt(Player player)
	{
		HuntSpot nearest = null;
		double best = Double.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			final double distance = player.calculateDistance2D(spot.entry);
			if ((distance < best) && (distance <= (spot.radius + 1500)))
			{
				nearest = spot;
				best = distance;
			}
		}
		return nearest;
	}

	/** Имена не уникальны: на High Five у 263 имён больше одного места, и первое с тем же именем бывает за тысячи шагов. Берём ближайшее к точке. */
	static HuntSpot spotNamed(String name, int x, int y)
	{
		HuntSpot nearest = null;
		double best = Double.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			final double distance = spot.name.equals(name) ? Math.hypot(spot.entry.getX() - x, spot.entry.getY() - y) : Double.MAX_VALUE;
			if (distance < best)
			{
				best = distance;
				nearest = spot;
			}
		}
		return nearest;
	}

	/** Земля расы целиком, включая старшие места. Для защиты от PK важна земля, для охоты — {@link HuntSpot#isStarter()}. */
	static boolean homeland(HuntSpot spot)
	{
		return (spot != null) && HOME_REGIONS.containsValue(spot.region);
	}

	/** Охотник сам по себе качается на споте: ни живого, ни дела, которого не бросают. */
	boolean sortieFree(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && isHunting(player) && freeForGroup(hunter, player, now) && !engaged(player) && !player.isCursedWeaponEquipped() && (mood(player) != PhantomMood.TIRED) && !PhantomConsta.due(player.getName(), now);
	}

	/** Свободен для праздника: качается или без дела в городе; ни пати, ни драки, ни консты, ни дела с живым. */
	boolean festive(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.phase != Phase.STORE) && freeForGroup(hunter, player, now) && !engaged(player) && !player.isCursedWeaponEquipped() && !PhantomConsta.due(player.getName(), now);
	}

	/** Место годится ему и его отряду. Отряд вылазки гонится за врагом, а не за мобами: сила пачки ({@link PhantomPackPower}) его не держит, как и раньше. */
	boolean fits(Player player, HuntSpot spot)
	{
		final long now = System.currentTimeMillis();
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && !outgrown(spot, player.getLevel(), shy(hunter, now), hunter.template) && (player.isInParty() || !PhantomHardSpots.avoid(player, spot, now)) && (roadCost(hunter, player, spot, now) >= 0);
	}

	void sendTo(Player player, HuntSpot spot)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter != null) && (hunter.phase == Phase.HUNT) && !player.isDead())
		{
			moveToSpot(hunter, player, spot);
			// Вылазка гонится за врагом, а не за мобами: по силе места её не разворачивают.
			hunter.packSpot = null;
		}
	}

	/** Отряд отходит: ведущий бросает драку. */
	void calm(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter != null) && (hunter.enemyId != 0))
		{
			endFight(hunter, player);
		}
	}

	/**
	 * @return сколько мест в пати живого, если ведёт её он сам
	 */
	int slots(Player caller)
	{
		return recruitmentSlots(caller);
	}

	/** Может прийти на зов живого: без пати, драки и дела, которого не бросают; дорога и разговор не мешают. */
	boolean canAnswer(Player player, Player caller)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && !player.isDead() && !player.isInParty() && !player.isTeleporting() && !player.isCursedWeaponEquipped() && !PhantomRed.is(player) && (recruitmentSlots(caller) > 0) && !PhantomRelations.getInstance().isEnemy(player, caller)
			&& (PhantomRaid.getInstance().raidOf(player) == null) && !PhantomEvents.getInstance().isBusy(player) && !PhantomOlympiad.getInstance().isBusy(player) && !PhantomDuel.getInstance().isBusy(player) && !PhantomOutcast.getInstance().plays(player) && !PhantomTrade.getInstance().holds(player) && !PhantomManager.getInstance().isSecret(player) && (!PhantomMeetings.due(player.getName(), System.currentTimeMillis()) || PhantomMeetings.with(player, caller)) && !inNearTest(hunter);
	}

	/** Живой соклан зовёт на вылазку: прийти к нему и вступить в его пати, как по крику на РБ ({@link #recruit}). */
	boolean answerCall(Player player, Player caller, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter == null) || !canAnswer(player, caller))
		{
			return false;
		}
		hunter.recruiterId = caller.getObjectId();
		hunter.recruitArrived = false;
		hunter.recruitRaid = true;
		hunter.recruitArriveAt = now + Rnd.get(8000, 25000);
		hunter.phaseUntil = now + RECRUIT_WAIT;
		hunter.phase = Phase.RECRUIT;
		return true;
	}

	/** Идёт на зов этого живого. */
	boolean coming(Player player, Player caller)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.phase == Phase.RECRUIT) && (hunter.recruiterId == caller.getObjectId());
	}

	/** Позвавший дал отбой, а охотник ещё в дороге: вернётся на кач своим тиком. */
	void dismissCall(PhantomTemplate template, Player caller)
	{
		final Hunter hunter = _hunters.get(template.getName().toLowerCase());
		if ((hunter != null) && (hunter.phase == Phase.RECRUIT) && (hunter.recruiterId == caller.getObjectId()))
		{
			hunter.phaseUntil = 0;
		}
	}

	/**
	 * Раз в 10 с: перечитать PhantomHunters.ini, если он изменился, выполнить сброс, решить, нужны ли охотники в мире.
	 */
	private void control(long now)
	{
		final File file = new File(PhantomHuntersConfig.PHANTOM_HUNTERS_CONFIG_FILE);
		if (file.lastModified() != _configModified)
		{
			_configModified = file.lastModified();
			PhantomHuntersConfig.load();
			LOGGER.info(getClass().getSimpleName() + ": PhantomHunters.ini reloaded, mode " + PhantomHuntersConfig.HUNTERS_MODE + ".");
		}

		reset();
		PhantomCooldowns.expire(now);
		PhantomWorldAge.control();
		PhantomWorldTime.getInstance().control();
		PhantomRoutes.control();
		PhantomStyle.control();
		selfTest();
		writeStatus(now);
		PhantomFarLife.getInstance().control(now);

		PhantomLeatherCommand.register();
		int realPlayers = 0;
		for (Player player : World.getPlayers())
		{
			if (PhantomGuests.watched(player) || (!PhantomManager.getInstance().isPhantom(player) && (player.getClient() != null) && !player.getClient().isDetached()))
			{
				realPlayers++;
				PhantomLeatherCommand.check(player, now);
			}
		}
		_realPlayers = realPlayers;
		final boolean realPlayer = awake(realPlayers);
		if (realPlayer)
		{
			_lastRealPlayer = now;
		}

		// Эпики малого мира (раздел 4.43): ослабить живых эпиков — и при выключенных охотниках, это свойство мира.
		PhantomEpics.getInstance().control();
		// Награда за голову ПК (HunterBounties): взносы, расчёт и возврат идут и без охотников в мире.
		PhantomBounty.getInstance().control(now);
		// Поручения напарникам: деньги и товар брошенных — назад хозяину.
		PhantomErrands.control(now);
		// Услуги за адену (HunterServices): кто не пришёл или пропал, выплаты и возвраты.
		PhantomServices.control(now);
		// Рейды охотников на РБ (раздел 4.32): лидер погиб — провал; пора — собрать новый из тех, кто на каче.
		PhantomRaid.getInstance().check(now);
		// Dimensional Rift (HunterRift): поход кончился — итог в чат, пати распустить.
		PhantomRift.getInstance().check(now);
		// Камалока (HunterKamaloka): поход кончился — хвастовство в чат, пати распустить.
		PhantomKamaloka.getInstance().check(now);
		// История мира: закрыть вчерашний номер и вернуть взносы надо и при выключенных охотниках.
		final List<Player> residents = inWorld();
		PhantomLegends.getInstance().control(residents, now);
		PhantomHerald.getInstance().control(now);
		PhantomTraditions.getInstance().control(residents, now);
		// Новый год (HunterNewYear): 31 декабря забегают к живым весь день, в ночь сходятся толпой.
		PhantomNewYear.getInstance().control(residents, now);
		// Встречи в назначенный час (HunterMeetings): напомнить, предупредить, обидеться.
		PhantomMeetings.getInstance().control(now);
		// Друзья вступаются (HunterFriendDefence): слушатель урона по ключу, старые стычки забыть.
		PhantomFriendDefence.getInstance().control(now);
		// Свод бед охотников по местам (HunterTroubleLog): раз в пять минут — в файл.
		PhantomTrouble.getInstance().control(now);
		PhantomPacks.control(now);
		PhantomDreams.getInstance().control(residents, now);
		// Биография (HunterBiography): профессия, клан, знакомые живые.
		PhantomBiography.getInstance().control(residents);
		// Производство на заказ и дефицит (раздел 4.204): вернуть отложенное надо и при выключенном ключе.
		PhantomCraftChain.getInstance().control(residents, now);
		// Заявки «куплю» живых (раздел 4.228): так же.
		PhantomRequests.getInstance().control(now);
		PhantomScarcity.control(residents, now);
		// Караван (раздел 4.241): груз и деньги надо вернуть и при выключенном ключе.
		PhantomCaravan.getInstance().control(residents, now);
		// Рынок не только в Гиране (раздел 4.240): где живёт народ.
		PhantomMarketTowns.control(residents, now);
		// Вечер рыбака (HunterFishing): места у воды ищутся один раз, вне тика.
		PhantomFishing.control(now);
		// Общий квест с живым (HunterQuestTogether): приглашения знакомым.
		PhantomQuestTogether.control(now);
		if (_wanted)
		{
			final List<Player> hunting = new ArrayList<>();
			for (Hunter hunter : _hunters.values())
			{
				final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
				// На каче (не в дороге) — кто угодно; в городе и в лавке — тоже: позовут в рейд — свернётся и пойдёт, как живой (лидера PhantomRaid берёт только с кача).
				if (freeForGroup(hunter, player, now) && !PhantomOutcast.child(hunter.template))
				{
					hunting.add(player);
				}
			}
			// Консты (HunterConsta): вечер по расписанию — раньше рейдов, кого ждут свои, те из списка уходят.
			PhantomConsta.getInstance().control(hunting, now);
			PhantomRaid.getInstance().control(hunting, now);
			// Окно поиска пати (HunterPartyMatching): охотники ждут пати в списке, держат комнаты, откликаются на комнаты живых.
			PhantomPartyMatching.getInstance().control(hunting, now);
			// Dimensional Rift (HunterRift): пати охотников одного яруса — из тех, кого рейд не взял.
			PhantomRift.getInstance().control(hunting, now);
			// Камалока (HunterKamaloka): раз в сутки на охотника — пати под один зал.
			PhantomKamaloka.getInstance().control(hunting, now);
			// К привратнику собираются свободные охотники в городе. Список нужен дальше ивентам.
			PhantomCatacombHunt.control(hunting, now);
			// PvP-ивенты (раздел 4.33): открыта регистрация — записываются охотники с кача.
			final List<Player> onSpots = new ArrayList<>();
			for (Player player : hunting)
			{
				if (isHunting(player) && !player.isInParty())
				{
					onSpots.add(player);
				}
			}
			PhantomEvents.getInstance().control(PhantomHuntersConfig.HUNTER_COMBAT_FIXES ? hunting : onSpots, now);
			// Олимпиада (раздел 4.39): дворянство с 76-го, запись в часы соревнований.
			PhantomOlympiad.getInstance().control(onSpots, now);
			// Дуэли (раздел 4.40): охотник вызывает соседа по споту.
			PhantomDuel.getInstance().control(onSpots, now);
			// Семь печатей (раздел 4.42): смена периода — в летопись.
			PhantomSevenSigns.getInstance().control(now);
			// ПК (раздел 4.44): ПК вокруг — приоритетная цель; кровь за кровь.
			PhantomPk.getInstance().control(onSpots, now);
			PhantomBounty.getInstance().posse(onSpots, now);
			seekCursed(onSpots, now);
			// Танатос (раздел 4.45): часть охотников-фантомов — охотники в мире, и он тоже.
			// До перелома его ведёт история: сцены, слухи и счёт поступков живых.
			PhantomOutcast.getInstance().control(residents, now);
			if (PhantomOutcast.getInstance().grown(now))
			{
				PhantomThanatos.getInstance().control(now);
			}
			else
			{
				PhantomThanatos.getInstance().disable();
			}
			// Живые кланы (раздел 4.50): основание, набор, уровни, скиллы, роспуск.
			PhantomHunterClans.getInstance().control(inWorld(), now);
			// Случайности людей (раздел 4.77): подарок новичку, кидок в трейде; разборка из-за дропа — по событию.
			PhantomMoments.getInstance().control(inWorld(), now);
			// «Разум 2.0»: кто из охотников рядом с живым игроком.
			final List<Player> online = new ArrayList<>();
			for (Hunter hunter : _hunters.values())
			{
				final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
				if (player != null)
				{
					online.add(player);
				}
			}
			PhantomFocus.getInstance().update(online, now);
		}
		else
		{
			PhantomThanatos.getInstance().disable();
		}

		switch (PhantomHuntersConfig.HUNTERS_MODE)
		{
			case "OFF":
			{
				_wanted = false;
				break;
			}
			case "WITH_PLAYERS":
			{
				_wanted = realPlayer || ((_lastRealPlayer > 0) && ((now - _lastRealPlayer) < (PhantomHuntersConfig.HUNTERS_IDLE_TIMEOUT * 1000L)));
				break;
			}
			default:
			{
				_wanted = true;
				break;
			}
		}
		PhantomTwinks.getInstance().control(_wanted, now);
		final boolean rhythm = PhantomDayCycle.enabled();
		final boolean absences = PhantomAbsence.enabled();
		if (PhantomHuntersConfig.HUNTERS_MAX != _maxLogged)
		{
			_maxLogged = PhantomHuntersConfig.HUNTERS_MAX;
			LOGGER.info(getClass().getSimpleName() + ": HuntersMax " + _maxLogged + ": " + worldSize() + " of " + _hunters.size() + " hunters in the table stay in the world.");
		}
		PhantomPersons.getInstance().control(_roster, now);
		for (Hunter hunter : _hunters.values())
		{
			if (PhantomOutcast.child(hunter.template))
			{
				hunter.scheduled = PhantomOutcast.getInstance().mayPlay(now);
				continue;
			}
			if (hunter.spare())
			{
				hunter.scheduled = false;
				if (hunter.spareSince == 0)
				{
					hunter.spareSince = now;
				}
				continue;
			}
			hunter.spareSince = 0;
			final String name = hunter.template.getName();
			final boolean expected = PhantomPersons.expected(name, now) || PhantomMeetings.due(name, now);
			hunter.scheduled = !rhythm || expected || PhantomDayCycle.wantsOnline(PhantomPersons.person(name), now) || PhantomConsta.due(name, now) || PhantomFort.getInstance().expects(name);
			if (absences && !expected && PhantomAbsence.away(name, now))
			{
				hunter.scheduled = false;
				// О человеке с двумя героями — один раз, под тем ником, которым он играл.
				if (!PhantomPersons.rests(name))
				{
					PhantomAbsence.notice(name, hunter.template.isFemale(), now);
				}
			}
			if (PhantomLifecycle.getInstance().retired(name))
			{
				hunter.scheduled = false;
			}
			// В мире один герой человека; второй входит через пару минут после выхода первого.
			hunter.switching = hunter.scheduled && !PhantomPersons.plays(name);
			hunter.scheduled &= !hunter.switching;
		}
		PhantomLifecycle.getInstance().control(now, this::tableNames);
	}

	/** Мир охотников для {@link PhantomPersons}. */
	private final PhantomPersons.Roster _roster = new PhantomPersons.Roster()
	{
		@Override
		public List<PhantomTemplate> all()
		{
			return _hunters.values().stream().map(hunter -> hunter.template).filter(template -> !PhantomOutcast.child(template)).toList();
		}

		@Override
		public boolean gone(String name)
		{
			final Hunter hunter = _hunters.get(name.toLowerCase());
			return (hunter == null) || hunter.spare() || PhantomLifecycle.getInstance().retired(name);
		}

		@Override
		public boolean stuck(String name, long now)
		{
			final Hunter hunter = _hunters.get(name.toLowerCase());
			return (hunter != null) && (now < hunter.stuckUntil);
		}

		@Override
		public Player online(String name)
		{
			final Hunter hunter = _hunters.get(name.toLowerCase());
			return hunter == null ? null : PhantomManager.getInstance().getPhantom(hunter.template);
		}

		@Override
		public boolean free(String name, long now)
		{
			final Hunter hunter = _hunters.get(name.toLowerCase());
			final Player player = online(name);
			return (hunter != null) && (player != null) && maySwitch(hunter, player);
		}

		@Override
		public boolean living()
		{
			return _realPlayers > 0;
		}
	};

	/**
	 * Выйти ради второго героя (раздел 4.188) можно только совсем свободному: выход по расписанию ({@link #mayLeave}) пускает и из города, и из пати охотников.
	 */
	private boolean maySwitch(Hunter hunter, Player player)
	{
		return mayLeave(hunter, player) && (hunter.phase == Phase.HUNT) && !player.isInParty() && !player.isTeleporting() && !player.isInStoreMode() && !hunter.storeOpen //
			&& (hunter.shop == null) && (hunter.townStop == null) && (hunter.shopping == null) && (hunter.townTask == null) && (hunter.gatekeeperSpot == null) && (hunter.eventNpcId == 0) //
			&& (hunter.partyAsk == null) && (hunter.recruiterId == 0) && (hunter.choice == null) && !PhantomCraftOrders.pending(player) && !player.isInOlympiadMode() && !PhantomSiege.getInstance().inBattle(player) && !inNearTest(hunter);
	}

	/**
	 * @return имена всей таблицы охотников по местам ({@link PhantomSeats}), запас — последним ({@link PhantomLifecycle})
	 */
	List<String> tableNames()
	{
		final List<Hunter> all = new ArrayList<>(_hunters.values());
		all.removeIf(hunter -> PhantomOutcast.child(hunter.template));
		all.sort(Comparator.comparingInt(hunter -> hunter.order));
		final List<String> names = new ArrayList<>(all.size());
		for (Hunter hunter : all)
		{
			names.add(hunter.template.getName());
		}
		return names;
	}

	/**
	 * @return сколько охотников из таблицы живёт в мире при нынешнем {@code HuntersMax}
	 */
	int worldSize()
	{
		// Запас «следующего поколения» (раздел 4.155) — не место в мире, пока не пришёл новичком.
		int size = 0;
		for (Hunter hunter : _hunters.values())
		{
			size += hunter.spare() ? 0 : 1;
		}
		return size;
	}

	/**
	 * Раздел 4.120: глава сверх предела не бросил клан, его просто нет в этом мире.
	 * @param name имя персонажа
	 * @return охотник сверх предела {@code HuntersMax}
	 */
	boolean isSpare(String name)
	{
		final Hunter hunter = name == null ? null : _hunters.get(name.toLowerCase());
		return (hunter != null) && hunter.spare();
	}

	/** Качается на своём споте: не в дороге и не в драке с игроком. */
	private static boolean onSpot(Hunter hunter)
	{
		return (hunter.phase == Phase.HUNT) && (hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.spot != null) && (hunter.enemyId == 0);
	}

	/** Идёт на свой спот из города или с прежнего места и ещё не дошёл. */
	boolean onTheWay(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.phase == Phase.HUNT) && ((hunter.walkBackUntil != 0) || (hunter.gatekeeperSpot != null));
	}

	/** Он лежит, и убил его игрок или другая пешка, а не мобы. */
	boolean slainByPlayer(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.slainAt != 0) && (((hunter.deadSince == 0 ? now : hunter.deadSince) - hunter.slainAt) < SLAIN_TIME);
	}

	/** Прямо сейчас ни с кем: не летит на зов, не нанят, не в дороге, и не секретный. Для пачки патилидера и добора в рейд: список кандидатов там старше. */
	boolean freeForRaid(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && !PhantomManager.getInstance().isSecret(player) && freeForGroup(hunter, player, now);
	}

	private boolean freeForGroup(Hunter hunter, Player player, long now)
	{
		final boolean onSpot = (hunter.phase == Phase.HUNT) && (hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.spot != null);
		final boolean idle = ((hunter.phase == Phase.TOWN) && (hunter.shop == null) && (hunter.afkUntil <= now)) || (hunter.phase == Phase.STORE);
		return (player != null) && (onSpot || idle) && !PhantomSupportCalls.getInstance().waits(player, now) && !PhantomRed.is(player) && !PhantomPkNature.getInstance().holds(player, now) && !PhantomFavors.getInstance().frozen(player) && !player.isDead() && !player.isInParty() && (hunter.enemyId == 0) && !player.isTeleporting() && !PhantomEvents.getInstance().isBusy(player) && !PhantomOlympiad.getInstance().isBusy(player) && !PhantomDuel.getInstance().isBusy(player) && !booked(player) && !PhantomMeetings.due(player.getName(), now) && !inNearTest(hunter);
	}

	/**
	 * Состояние охотников для лаунчера L2Hub ({@value #STATUS_FILE}, раз в 10 с): уровень, фаза, адена, где качается, лавка с товаром, с кем в пати,
	 * занятие сверх фазы ({@code activity}: рейд, PvP-ивент, сезонное событие — только пока идёт).
	 */
	private void writeStatus(long now)
	{
		final StringBuilder sb = new StringBuilder(8192);
		sb.append("{\"time\":").append(now).append(',');
		FakePlayerBrain.field(sb, "mode", PhantomHuntersConfig.HUNTERS_MODE).append(',');
		PhantomWorldTime.getInstance().json(sb);
		sb.append("\"wanted\":").append(_wanted).append(",\"hunters\":[");
		boolean first = true;
		for (Hunter hunter : _hunters.values())
		{
			if (PhantomOutcast.child(hunter.template))
			{
				continue;
			}
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			sb.append(first ? "" : ",").append('{');
			first = false;
			FakePlayerBrain.field(sb, "name", hunter.template.getName()).append(',');
			// Снимок для окна берём в том же цикле, что и подбор. Прогноз не запускает запись и не бросает жребий.
			if ((player != null) && PhantomEvents.forecastEnabled())
			{
				final boolean free = _wanted && freeForGroup(hunter, player, now) && (PhantomHuntersConfig.HUNTER_COMBAT_FIXES || isHunting(player)) && PhantomEvents.available(player);
				sb.append("\"pvpFree\":").append(free).append(',');
			}
			sb.append("\"online\":").append(player != null);
			if ((player == null) && PhantomAbsence.enabled() && PhantomAbsence.away(hunter.template.getName(), now))
			{
				// Бросил игру (раздел 4.67): сколько дней ещё не будет.
				sb.append(",\"awayDays\":").append(PhantomAbsence.daysLeft(hunter.template.getName(), now));
			}
			if (player != null)
			{
				final String phase = player.isDead() ? "DEAD" : hunter.phase.name();
				sb.append(",\"level\":").append(player.getLevel()).append(",\"classId\":").append(player.getPlayerClass().getId()).append(",\"adena\":").append(player.getAdena());
				// Координаты для карты мира в лаунчере.
				sb.append(",\"x\":").append(player.getX()).append(",\"y\":").append(player.getY()).append(",\"z\":").append(player.getZ()).append(",\"heading\":").append(player.getHeading()).append(',');
				FakePlayerBrain.field(sb, "phase", phase).append(',');
				FakePlayerBrain.field(sb, "spot", statusSpot(hunter, player)).append(',');
				FakePlayerBrain.field(sb, "town", MapRegionData.getInstance().getClosestTownName(player)).append(',');
				partyStatus(sb, player);
				final PhantomMood mood = mood(hunter, player, now);
				if (mood != null)
				{
					sb.append(',');
					FakePlayerBrain.field(sb, "mood", mood.getKey());
				}
				sb.append(",\"relations\":");
				PhantomRelations.getInstance().top(sb, player, 5);
				PhantomQuarrels.getInstance().status(sb, player);
				PhantomRivals.getInstance().status(sb, player);
				// Клан и одиночка (раздел 4.50).
				PhantomHunterClans.getInstance().status(sb, player);
				PhantomLearning.getInstance().status(sb, player);
				final Choice last = hunter.lastChoice;
				if (last != null)
				{
					sb.append(",\"strategy\":{\"at\":").append(last.at).append(',');
					FakePlayerBrain.field(sb, "decision", last.toString()).append(',');
					if (last.done)
					{
						// Протокол v1: выполнено ли, а нет — почему.
						sb.append("\"ok\":").append(last.ok).append(',');
						if (!last.ok)
						{
							FakePlayerBrain.field(sb, "reason", last.reason).append(',');
						}
					}
					FakePlayerBrain.field(sb, "thought", last.thought).append('}');
				}
				// Цель охотника от стратега ([[GOAL текст]], протокол v1).
				final String goal = player.getVariables().getString(PhantomHunterStrategy.GOAL_VARIABLE, "");
				if (!goal.isEmpty())
				{
					sb.append(',');
					FakePlayerBrain.field(sb, "goal", goal);
				}
				sb.append(",\"nextThink\":").append(hunter.nextThink);
				// «Разум 2.0»: охотник рядом с живым игроком — окно покажет, кто думает расширенно.
				final String focus = PhantomFocus.getInstance().of(player);
				if (focus != null)
				{
					sb.append(',');
					FakePlayerBrain.field(sb, "focus", focus);
				}
				// Занятие сверх фазы — PvP-ивент, рейд на РБ, сезонное событие; только пока идёт (разделы 4.32–4.34).
				if (!PhantomEvents.getInstance().activity(sb, player) && !PhantomRaid.getInstance().activity(sb, player) && !PhantomFishing.activity(sb, player) && !PhantomScarcity.activity(sb, player))
				{
					seasonalActivity(sb, hunter, now);
				}
				sb.append(",\"earnedPerHour\":").append(hunter.earnedSince > 0 ? (hunter.earned * 3600000L) / Math.max(600000L, now - hunter.earnedSince) : 0);
				if (hunter.questLevel > 0)
				{
					sb.append(",\"quest\":{\"level\":").append(hunter.questLevel).append(",\"until\":").append(hunter.questUntil).append(",\"ready\":").append(hunter.questReady).append('}');
				}
				final String realQuest = PhantomRealQuests.note(player);
				if (!realQuest.isEmpty())
				{
					sb.append(',');
					FakePlayerBrain.field(sb, "realQuest", realQuest);
				}
				final long due = PhantomHunterOutfit.professionDue(player);
				if (due > 0)
				{
					sb.append(",\"professionDue\":").append(due);
				}
				if (hunter.storeOpen && ((player.getPrivateStoreType() == PrivateStoreType.SELL) || (player.getPrivateStoreType() == PrivateStoreType.BUY)))
				{
					// kind: sell — лавка продажи, buy — скупка (раздел 4.29); items — товары или что скупает.
					final boolean buy = player.getPrivateStoreType() == PrivateStoreType.BUY;
					final TradeList list = buy ? player.getBuyList() : player.getSellList();
					sb.append(",\"store\":{\"kind\":\"").append(buy ? "buy" : "sell").append("\",\"until\":").append(hunter.phaseUntil).append(',');
					FakePlayerBrain.field(sb, "title", list.getTitle()).append(",\"items\":[");
					boolean firstItem = true;
					for (TradeItem trade : list.getItems())
					{
						sb.append(firstItem ? "" : ",").append('{');
						firstItem = false;
						FakePlayerBrain.field(sb, "name", trade.getItem().getName()).append(',');
						sb.append("\"count\":").append(trade.getCount()).append(",\"price\":").append(trade.getPrice()).append('}');
					}
					sb.append("]}");
				}
			}
			sb.append('}');
		}
		// Танатос (раздел 4.45) — последняя строка, только отметка и уровень.
		PhantomThanatos.getInstance().status(sb, first);
		sb.append(']');

		// Для карты мира в лаунчере: живые игроки онлайн (не фантомы) и напарники из .buddy с владельцем.
		sb.append(",\"players\":[");
		first = true;
		for (Player player : World.getPlayers())
		{
			if ((PhantomManager.getInstance().isPhantom(player) && !PhantomGuests.is(player)) || !player.isOnline())
			{
				continue;
			}
			sb.append(first ? "" : ",").append('{');
			first = false;
			FakePlayerBrain.field(sb, "name", player.getName()).append(',');
			sb.append("\"level\":").append(player.getLevel()).append(",\"classId\":").append(player.getPlayerClass().getId());
			sb.append(",\"x\":").append(player.getX()).append(",\"y\":").append(player.getY()).append(",\"z\":").append(player.getZ()).append('}');
		}
		sb.append("],\"companions\":");
		PhantomCompanionManager.getInstance().mapStatus(sb);
		PhantomConsta.getInstance().status(sb, now);
		PhantomDreams.getInstance().status(sb);
		sb.append('}');

		try
		{
			final Path file = Path.of(STATUS_FILE);
			final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, sb, StandardCharsets.UTF_8);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.FINE, getClass().getSimpleName() + ": could not write " + STATUS_FILE + ".", e);
		}
	}

	/** Пати для «Мой мир» (патч 0042): лидер первым; имена игроков — латиница и цифры, экранировать нечего. Секретного (Танатос) в составе нет. */
	private static void partyStatus(StringBuilder sb, Player player)
	{
		final Player leader = player.isInParty() ? player.getParty().getLeader() : null;
		if ((leader == null) || PhantomManager.getInstance().isSecret(leader))
		{
			sb.append("\"party\":\"\"");
			return;
		}
		sb.append("\"party\":\"").append(leader.getName()).append("\",\"partyMembers\":[\"").append(leader.getName()).append('"');
		for (Player member : player.getParty().getMembers())
		{
			if ((member != leader) && !PhantomManager.getInstance().isSecret(member))
			{
				sb.append(",\"").append(member.getName()).append('"');
			}
		}
		sb.append(']');
	}

	/** Отметку подтверждаем до сброса. Утраченный старый номер восстанавливаем без повторного удаления охотников. */
	private static boolean beginReset(int request)
	{
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		synchronized (variables)
		{
			final int done = variables.getInt(RESET_VARIABLE, 0);
			if (request == done)
			{
				return false;
			}
			final boolean known = variables.hasVariable(RESET_VARIABLE);
			variables.set(RESET_VARIABLE, request);
			if (!PhantomGlobals.save(RESET_VARIABLE))
			{
				if (known)
				{
					variables.set(RESET_VARIABLE, done);
				}
				else
				{
					variables.remove(RESET_VARIABLE);
				}
				LOGGER.warning("HuntersResetId " + request + ": запись не подтверждена, сброс отложен до следующей проверки.");
				return false;
			}
			if (!known && (request > 1))
			{
				LOGGER.warning("HuntersResetId " + request + ": прежняя отметка отсутствовала. Номер восстановлен, сброс пропущен для защиты охотников.");
				return false;
			}
			return true;
		}
	}

	/**
	 * Сброс прогресса: когда HuntersResetId отличается от выполненного в прошлый раз — удалить названных (или ALL) охотников из базы.
	 */
	private void reset()
	{
		if (!beginReset(PhantomHuntersConfig.HUNTERS_RESET_ID))
		{
			return;
		}
		final String names = PhantomHuntersConfig.HUNTERS_RESET;
		if (names.isEmpty())
		{
			return;
		}

		final boolean all = names.equalsIgnoreCase("ALL");
		if (all)
		{
			PhantomWorldAge.forget();
		}
		final List<String> list = new ArrayList<>();
		for (String name : names.split(","))
		{
			if (!name.isBlank())
			{
				list.add(name.strip().toLowerCase());
			}
		}

		int count = 0;
		for (Hunter hunter : _hunters.values())
		{
			if (all || list.contains(hunter.template.getName().toLowerCase()))
			{
				if (hunter.phase == Phase.PARTY)
				{
					PhantomCompanionManager.getInstance().release(hunter.template, false);
				}
				final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
				if (player != null)
				{
					closeStore(hunter, player);
				}
				PhantomManager.getInstance().resetHunter(hunter.template);
				PhantomTwinks.getInstance().onReset(hunter.template.getName());
				PhantomSecondWindow.onReset(hunter.template.getName());
				hunter.spot = null;
				hunter.level = -1;
				// Часы игры — у персонажа, а он новый: прочесть заново.
				hunter.playedLoaded = false;
				hunter.playedTick = 0;
				hunter.deadSince = 0;
				hunter.phase = Phase.HUNT;
				hunter.unsold.clear();
				hunter.question = null;
				hunter.choice = null;
				hunter.lastChoice = null;
				hunter.deaths.clear();
		hunter.lastFall = null;
				hunter.shy = 0;
				count++;
			}
		}
		PhantomConsta.getInstance().onReset(all ? null : list);
		PhantomDreams.getInstance().onReset(all ? null : list);
		PhantomHeroDream.getInstance().onReset(all ? null : list);
		PhantomPact.getInstance().onReset(all ? null : list);
		PhantomLifecycle.getInstance().onReset(all ? null : list);
		LOGGER.info(getClass().getSimpleName() + ": Reset " + count + " hunters (" + names + ").");
	}

	/** Как при входе игрока. Защиту снимет первое решение, а если тик задержится — таймер через два периода. */
	static void protectEntry(Player player)
	{
		player.setSpawnProtection(true);
		if (player.isSpawnProtected())
		{
			ThreadPool.schedule(() -> player.setSpawnProtection(false), 2 * TICK);
		}
	}

	/** У Hunter между сменами остаётся память, но маршрут и покупки относились к прошлому входу в мир. */
	private static void clearJourney(Hunter hunter, Player player)
	{
		clearGatekeeper(hunter);
		forgetRoad(hunter);
		ROUTES.remove(player.getObjectId());
		hunter.around.forget(player);
		hunter.walkBackUntil = 0;
		hunter.walkRoute = null;
		hunter.walkRetryAt = 0;
		hunter.walkFails = 0;
		hunter.leftTown = false;
		hunter.leapSince = 0;
		hunter.leapPays = false;
		hunter.packSpot = null;
		hunter.guestSpot = null;
		hunter.earnSpot = null;
		hunter.recruiterId = 0;
		hunter.shop = null;
		hunter.shopUntil = 0;
		hunter.storeTrip = false;
		hunter.eventNpcId = 0;
		hunter.eventStandUntil = 0;
		// Саму остановку закроет townStop.finish в тике, чтобы освободить занятое место.
		hunter.shopping = null;
		hunter.townTask = null;
	}

	private void listen(Hunter hunter, Player player)
	{
		// ПвП: кто ударил и кто убил — события приходят от сервера (асинхронно).
		player.addListener(new ConsumerEventListener(player, EventType.ON_CREATURE_DAMAGE_RECEIVED, (OnCreatureDamageReceived event) ->
		{
			// На встрече Танатоса яд — не новый удар: по ударам судят живого.
			if (!event.isDamageOverTime() || !PhantomTrial.getInstance().plays(player))
			{
				onDamaged(hunter, player, event.getAttacker());
			}
		}, this));
		player.addListener(new ConsumerEventListener(player, EventType.ON_CREATURE_DEATH, (OnCreatureDeath event) -> onKilled(hunter, player, event.getAttacker()), this));
	}
	
	// ---------- Герой живого хозяина (раздел 4.250) ----------
	
	/** Включили под стенами города — сперва в город. */
	private static final int NEAR_TOWN = 5000;
	private static final int ESCAPE_SCROLL = 736;
	
	/**
	 * Герой начинает жить как пешка: сам выбирает споты, ходит в город, закупается, вступает в пати. Замок сеанса уже взят.
	 * @return {@code false} — мир пешек не идёт или его имя носит пешка: герой остаётся как был
	 */
	public boolean adoptGuest(Player player, ReentrantLock lock)
	{
		final String name = player.getName().toLowerCase();
		if (!PhantomsConfig.PHANTOMS_ENABLED || (_task == null) || _task.isDone() || PhantomManager.getInstance().isPhantom(player) || (PhantomData.getInstance().getTemplate(name) != null) || PhantomTownStop.needsReload(player))
		{
			return false;
		}
		
		final long now = System.currentTimeMillis();
		final Hunter hunter = new Hunter(PhantomGuests.open(player, lock), -1);
		try
		{
			settle(hunter, player, now);
			_hunters.guests.put(name, hunter);
		}
		catch (RuntimeException e)
		{
			// Запись без мозга держала бы героя столбом.
			player.removeListenerIf(listener -> listener.getOwner() == this);
			PhantomGuests.close(player);
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + player.getName() + " could not start living as a pawn.", e);
			return false;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") lives as a pawn for the owner.");
		return true;
	}
	
	private void settle(Hunter hunter, Player player, long now)
	{
		hunter.guest = true;
		// Иначе первый же такт счёл бы его выросшим и переучил.
		hunter.level = player.getLevel();
		hunter.lastStore = now;
		hunter.lastActive = now;
		hunter.lastTown = now;
		hunter.lastAdena = player.getAdena();
		hunter.earnedSince = now;
		hunter.nextThink = now + Rnd.get(60000L, Math.max(60000L, PhantomHunterStrategy.nextDelay()));
		// С чем пришёл — не повод для города.
		rememberBag(hunter, player);
		PhantomHunterOutfit.tune(player);
		listen(hunter, player);
		// Включили в городе — сперва дела: на спот без банок и сосок не ходят. Окраины зона города не накрывает, а мирная — да.
		if (PhantomCompat.isInTown(player) || player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE))
		{
			enterTown(hunter, player, now, "guest");
		}
		else if (player.calculateDistance2D(MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN)) < NEAR_TOWN)
		{
			goToTown(hunter, player, now, "guest");
		}
	}
	
	/** Хозяин забирает героя: дела пешки кончены, он стоит на месте. Замок сеанса уже взят, поэтому такт сейчас не думает. */
	public void releaseGuest(Player player)
	{
		final Hunter hunter = PhantomGuests.is(player) ? _hunters.guests.remove(player.getName().toLowerCase()) : null;
		if (hunter == null)
		{
			return;
		}
		
		final long now = System.currentTimeMillis();
		hunter.question = null;
		hunter.choice = null;
		hunter.partyAsk = null;
		hunter.enemyId = 0;
		try
		{
			if (hunter.townStop != null)
			{
				hunter.townStop.finish(player, false, now);
				hunter.townStop = null;
			}
			PhantomHunterParty.getInstance().leaderLeaves(player, now);
			if (hunter.phase == Phase.PARTY)
			{
				PhantomCompanionManager.getInstance().forget(hunter.template, player);
			}
			PhantomNear.getInstance().drop(player);
			clearJourney(hunter, player);
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": could not finish the errands of " + player.getName() + ".", e);
		}
		finally
		{
			PhantomRealQuests.released(player);
			stop(player);
			AutoUseTaskManager.getInstance().stopAutoUseTask(player);
			player.stopMove(null);
			player.removeListenerIf(listener -> listener.getOwner() == this);
			PhantomGuests.close(player);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") is back with the owner.");
	}
	
	/**
	 * Чем герой занят — строкой для хозяина, который за ним смотрит. Меняется вместе с делом, а не с каждым шагом.
	 * @return {@code null} — героя ведёт не пешка
	 */
	String guestDoing(Player player)
	{
		final Hunter hunter = PhantomGuests.is(player) ? _hunters.guests.get(player.getName().toLowerCase()) : null;
		if (hunter == null)
		{
			return null;
		}
		
		final boolean en = PhantomSpeech.en();
		if (player.isDead())
		{
			return en ? "Killed. Waiting for a resurrection, then back to town." : "Убили. Подожду воскрешения, потом встану в городе.";
		}
		final String quest = (hunter.phase == Phase.TOWN ? !hunter.questWalk : (hunter.phase != Phase.HUNT) || (hunter.spot == null) || (hunter.walkBackUntil != 0) || (hunter.gatekeeperSpot != null)) ? "" : PhantomRealQuests.doing(player, hunter.phase == Phase.TOWN ? null : hunter.spot);
		if (!quest.isEmpty())
		{
			return quest;
		}
		if (hunter.phase == Phase.TOWN)
		{
			final String town = MapRegionData.getInstance().getClosestTownName(player);
			return hunter.choresDone ? (en ? "Done in town, heading out." : "В городе всё, собираюсь на кач.") : (en ? "In " + town + ": selling loot, buying supplies." : "В городе " + town + ": сдаю добычу и закупаюсь.");
		}
		if (hunter.phase == Phase.PARTY)
		{
			return en ? "In a party." : "Качаюсь в пати.";
		}
		if (hunter.gatekeeperSpot != null)
		{
			return (en ? "Running to the gatekeeper, going to " : "Бегу к гейткиперу, дальше — ") + hunter.gatekeeperSpot.name + ".";
		}
		if (hunter.spot == null)
		{
			return System.currentTimeMillis() < hunter.poorUntil ? (en ? "No money for the trip." : "На дорогу не хватает.") : (en ? "Choosing where to hunt." : "Выбираю, где качаться.");
		}
		final String place = hunter.spot.name + " (" + hunter.spot.min + "-" + hunter.spot.max + ")";
		if (waitingForLeap(hunter))
		{
			return (en ? "Waiting to travel to " : "Жду отправления на ") + place + ".";
		}
		return hunter.walkBackUntil > System.currentTimeMillis() ? (en ? "Walking to " : "Иду на ") + place + "." : (en ? "Hunting at " : "Качаюсь: ") + place + ".";
	}
	
	/** Такт героя — здесь же, в общем потоке пешек: их дела рассчитаны на один поток. Занят замок — хозяин как раз его забирает. */
	private void guest(Hunter hunter, long now)
	{
		final Player player = PhantomGuests.player(hunter.template);
		if (player == null)
		{
			// Из мира его сняли без нас (обрыв, кик): второй раз тем же номером войдёт уже хозяин.
			_hunters.guests.values().remove(hunter);
			PhantomGuests.drop(hunter.template);
			return;
		}
		
		final ReentrantLock lock = PhantomGuests.lock(player);
		if ((lock == null) || !lock.tryLock())
		{
			return;
		}
		try
		{
			if (!PhantomGuests.is(player) || PhantomTownStop.needsReload(player))
			{
				return;
			}
			// Отвечает только тому, кто сам на него напал и ещё с флагом: ни кармы, ни погони хозяину не нажить.
			final Player enemy = hunter.enemyId == 0 ? null : World.getPlayer(hunter.enemyId);
			if ((hunter.enemyId != 0) && ((enemy == null) || ((enemy.getPvpFlag() == 0) && (PhantomCompat.karma(enemy) <= 0))))
			{
				// Вместе с целью автобоя «персонажи»: иначе на мобов он больше не посмотрит.
				endFight(hunter, player);
				stop(player);
			}
			acceptAnswer(hunter, player, now);
			PhantomHunterOutfit.spareGifts(player);
			think(hunter, player, now);
			PhantomClassCards.settle(player, now);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + hunter.template.getName() + " (guest) tick failed.", e);
		}
		finally
		{
			lock.unlock();
		}
	}
	
	private void spawn(Hunter hunter, long now)
	{
		final Player player = PhantomManager.getInstance().spawnHunter(hunter.template);
		if (player == null)
		{
			hunter.retryAt = now + 300000;
			hunter.stuckUntil = now + 7200000;
			return;
		}

		hunter.lastFall = null;
		PhantomRealQuests.entered(player);
		hunter.level = player.getLevel();
		hunter.spot = null;
		clearJourney(hunter, player);
		hunter.retreat.reset();
		hunter.deadSince = 0;
		hunter.entryProtected = player.isSpawnProtected();
		hunter.needBuff = true;
		hunter.enemyId = 0;
		hunter.phase = Phase.HUNT;
		hunter.storeOpen = false;
		PhantomNear.getInstance().drop(player);
		listen(hunter, player);
		// Первая запись в базу — в случайный момент своих 5 минут: при быстром входе (HunterSpawnTickMs) иначе все пишутся в одном тике и он встаёт на секунды.
		PhantomOutcast.getInstance().onEnter(player);
		// Доход за простой — сразу: отметка «выдано» уже в базе, а сам он ещё нет (раздел 4.187).
		hunter.lastStore = PhantomOfflineWorld.getInstance().unsaved(player) ? 0 : now - Rnd.get(STORE_INTERVAL);
		hunter.lastActive = now;
		hunter.lastTown = now;
		hunter.slotsAfterTown = 0;
		hunter.loadAfterTown = 0;
		hunter.roams = 0;
		// Стратег: первое решение — в пределах обычного промежутка, у каждого своё время, чтобы не спрашивали все разом.
		hunter.nextThink = now + Rnd.get(60000L, Math.max(60000L, PhantomHunterStrategy.nextDelay()));
		hunter.question = null;
		hunter.choice = null;
		// Был вне игры после прошлого решения — его итог неполный, result не шлётся.
		final Choice last = hunter.lastChoice;
		if (last != null)
		{
			// Опыт (HunterLearning): решение оборвал выход из игры — учесть то, что успел, до пометки «неполный итог».
			PhantomLearning.getInstance().observe(player, last);
			last.away = true;
		}
		hunter.afkUntil = 0;
		hunter.lfpUntil = 0;
		hunter.wantStore = false;
		restoreQuest(hunter, player, now);
		// Рыбачил, когда сервер встал: вернуть оружие, а не кончился вечер — продолжить.
		PhantomFishing.restored(player, now);
		PhantomFort.getInstance().restored(player);
		PhantomQuestTogether.restored(player, now);
		// Отмылся, а оружие так и осталось чужое: сервер перезапускали.
		PhantomRed.getInstance().restored(player);
		PhantomCatacombHunt.restored(player);
		hunter.earned = 0;
		hunter.earnedInTown = 0;
		hunter.lastAdena = player.getAdena();
		hunter.earnedSince = now;
	}

	/** Снять автобой до дороги. Рейдовых даров в обычном зале нет. */
	void catacombStarts(Player player)
	{
		prepareForRaid(player);
		stop(player);
		if (player.isSitting())
		{
			player.standUp();
		}
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter != null) && !hunter.guest)
		{
			// В подземелье личный такт не попадает в обычную ветку HUNT. При выходе
			// из города проверяем тот же набор, что и у уходящего на поверхность.
			hunter.needBuff = true;
			keepBuffs(hunter, player, System.currentTimeMillis());
		}
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
	}

	boolean townForCatacombs(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && !hunter.guest && (hunter.phase == Phase.TOWN) && (hunter.shop == null) &&
			(hunter.townStop == null) && hunter.choresDone && (hunter.eventNpcId == 0) && !engaged(player);
	}

	private static void saveIfDue(Hunter hunter, Player player, long now)
	{
		if ((now - hunter.lastStore) > STORE_INTERVAL)
		{
			hunter.lastStore = now;
			player.getVariables().set(PLAYED_VARIABLE, hunter.played / 1000);
			if (!hunter.guest)
			{
				SAVES.request(player);
			}
		}
	}

	/** Свободная пешка продолжит обычный такт. В том числе если её надо воскресить. */
	private static boolean catacombTick(Hunter hunter, Player player, long now)
	{
		if (!hunter.guest && PhantomCatacombHunt.busy(player))
		{
			switch (PhantomCatacombHunt.drive(player, now))
			{
				case LEADS ->
				{
					hunter.lastActive = now;
					// Долгая охота не прерывает обычную пятиминутную запись. В кассе у жреца
					// запись идёт отдельно, после подтверждения расчёта.
					if (PhantomCatacombHunt.travelling(player) && !player.isTeleporting())
					{
						saveIfDue(hunter, player, now);
					}
					return true;
				}
				case TOWN ->
				{
					enterTown(hunter, player, now, "catacombs");
					return true;
				}
				case RETURN ->
				{
					goToTown(hunter, player, now, "catacombs");
					return true;
				}
				case FREE ->
				{
					// Смерть обрабатывается обычным путём ниже. Игроку не навязываем ход пешки.
					if (PhantomCompanionManager.living(player))
					{
						return true;
					}
				}
			}
		}
		return false;
	}

	private void think(Hunter hunter, Player player, long now)
	{
		played(hunter, player, now);
		if (catacombTick(hunter, player, now))
		{
			return;
		}
		if ((hunter.lastFall != null) && (hunter.lastFall.room() != PhantomInstanceDeath.roomOf(player)))
		{
			hunter.lastFall = null;
		}
		track(hunter, player, now);
		// Зовёт живой соклан (раздел 4.123): ответ только здесь, чтобы старое дело в городе не доехало уже в пати.
		if (!hunter.guest && PhantomClanInvite.getInstance().process(hunter.template, player, now))
		{
			hunter.lastActive = now;
			return;
		}
		// Раньше всех решений: сменилось, к чему обход относился, — забыть.
		hunter.around.tick(player, hunter.spot, (hunter.phase == Phase.HUNT) && (hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null), now);
		if (!hunter.guest)
		{
			PhantomCraftOrders.tick(player, now);
		}
		// Арена, стадион и осада забирают рыбака раньше, чем он сам уберёт удочку, а с ней в руке он не ударит ни разу.
		if (PhantomFishing.busy(player) && (player.isOnEvent() || player.isInOlympiadMode() || (player.getOlympiadGameId() >= 0) || PhantomSiege.getInstance().inBattle(player)))
		{
			PhantomFishing.drive(player, false, now);
		}
		// PvP-ивент (раздел 4.33): на арене охотника ведёт бой ивента, убитого поднимает сам ивент — до обработки смерти; кончился — назад на кач.
		final PhantomEvents.Drive event = hunter.guest ? PhantomEvents.Drive.NONE : PhantomEvents.getInstance().drive(player, hunter.template, now);
		if (event == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		// Олимпиада (раздел 4.39): на стадионе — бой матча, матч ведёт Mobius.
		final PhantomEvents.Drive olympiad = hunter.guest ? PhantomEvents.Drive.NONE : PhantomOlympiad.getInstance().drive(player, hunter.template, now);
		if (olympiad == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		// Матч кончился: на кач с бафами, как после ивента (раздел 4.131).
		if ((olympiad == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Дуэль (раздел 4.40): вызов принят — ждёт готовности и дерётся по правилам дуэли Mobius.
		if (!hunter.guest && PhantomDuel.getInstance().drive(player, hunter.template, now))
		{
			hunter.lastActive = now;
			return;
		}
		// Дуэль кланов у ворот (HunterClanDuels): собирается, дерётся или смотрит.
		final PhantomEvents.Drive clanDuel = hunter.guest ? PhantomEvents.Drive.NONE : PhantomClanDuels.getInstance().drive(player, hunter.template, now, (hunter.phase == Phase.RECRUIT) || (hunter.phase == Phase.CURSED) || (hunter.enemyId != 0));
		if (clanDuel == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		if ((clanDuel == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Самопроверка настоящих квестов (раздел 4.252): ведёт она.
		if (PhantomRealQuests.testing(player, now))
		{
			hunter.lastActive = now;
			return;
		}
		// Самопроверка просьб (раздел 4.78): «живой» стоит и ждёт.
		if (PhantomFavors.getInstance().frozen(player))
		{
			hunter.lastActive = now;
			return;
		}
		// Осада (раздел 4.74): клан на идущей осаде — бой ведёт она.
		if (!hunter.guest && PhantomSiege.getInstance().drive(player, hunter.template, now) == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		// Караван (CaravanEnabled): возница, охрана и грабители.
		final PhantomEvents.Drive caravan = hunter.guest ? PhantomEvents.Drive.NONE : PhantomCaravan.getInstance().drive(player, now);
		if (caravan == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		if ((caravan == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Традиция (HunterTraditions): позвали — идёт на встречу и стоит до конца.
		final PhantomEvents.Drive tradition = hunter.guest ? PhantomEvents.Drive.NONE : PhantomTraditions.getInstance().drive(player, now, (hunter.phase == Phase.RECRUIT) || (hunter.phase == Phase.CURSED) || (hunter.enemyId != 0));
		if (tradition == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		if ((tradition == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Новый год (HunterNewYear): гость идёт к живому и стоит рядом до конца праздника.
		final PhantomEvents.Drive newYear = hunter.guest ? PhantomEvents.Drive.NONE : PhantomNewYear.getInstance().drive(player, now, (hunter.phase == Phase.RECRUIT) || (hunter.phase == Phase.CURSED) || (hunter.enemyId != 0) || PhantomMeetings.goes(player.getName(), now));
		if (newYear == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		if ((newYear == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Сцены истории Танатоса (раздел 4.227): у ворот и на споте живого.
		final PhantomEvents.Drive outcast = hunter.guest ? PhantomEvents.Drive.NONE : PhantomOutcast.getInstance().drive(player, now, (hunter.phase == Phase.RECRUIT) || (hunter.phase == Phase.CURSED) || ((hunter.enemyId != 0) && !PhantomOutcast.getInstance().doomed(player)));
		if (outcast == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		if ((outcast == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Встреча с живым (HunterMeetings): идёт к месту и ждёт там.
		final PhantomEvents.Drive meeting = hunter.guest ? PhantomEvents.Drive.NONE : PhantomMeetings.getInstance().drive(player, now, (hunter.phase == Phase.RECRUIT) || (hunter.phase == Phase.CURSED) || (hunter.enemyId != 0));
		if (meeting == PhantomEvents.Drive.FIGHTS)
		{
			hunter.lastActive = now;
			return;
		}
		if ((meeting == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Обмен с живым (раздел 4.70): запрос или окно — стоит на месте.
		if (PhantomTrade.getInstance().holds(player) || PhantomMoments.getInstance().holds(player) || PhantomGestures.getInstance().holds(player, now))
		{
			hunter.lastActive = now;
			return;
		}
		if ((event == PhantomEvents.Drive.DONE) && !player.isDead())
		{
			backToHunt(hunter, player);
			return;
		}
		// Пати охотников (патч 0036): лидер ушёл с кача, погиб, время вышло — распустить.
		// В город вместе с пачкой (раздел 4.242) — не уход.
		PhantomPackTown.tick(player, hunter.phase == Phase.TOWN, now);
		PhantomHunterParty.getInstance().check(player, (hunter.phase == Phase.HUNT) || PhantomPackTown.travels(player), now);
		// Кто ответил на крик (раздел 4.236): раньше разговора ведущего, иначе вступившего сразу спросили бы, где он.
		PhantomPackCall.tick(player, now);
		// Ведёт пати с живыми (раздел 4.231): командует словами, отставшего ждёт, но не вечно.
		if ((hunter.phase == Phase.HUNT) && PhantomPartyLead.tick(player, hunter.spot == null ? null : hunter.spot.name, now))
		{
			PhantomHunterParty.getInstance().lostGuest(player, now);
		}
		// Стратег позвал живого игрока в пати ([[PARTY имя]]): согласился — в пати, нет ответа — отказ.
		partyAsk(hunter, player, now);
		// Самопроверка NEAR: «живой» качается рядом с проверяемым и никуда не уходит — ни в город, ни в пати, ни в рейд.
		if ((_nearLive == hunter) && nearLive(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}
		if (player.isDead())
		{
			died(hunter, player, now);
			return;
		}
		hunter.deadSince = 0;
		hunter.leftPack = player.isInParty();

		if (player.isTeleporting())
		{
			return;
		}

		// Проклятое оружие: в руках (подобрал или было при нём до рестарта сервера) — своя фаза; пропало (истекло, выпало при смерти) — назад к своему оружию.
		if (player.isCursedWeaponEquipped() && (hunter.phase != Phase.CURSED))
		{
			hunter.phase = Phase.CURSED;
			hunter.cursedItem = null;
		}
		else if (hunter.cursedHeld && !player.isCursedWeaponEquipped())
		{
			hunter.cursedHeld = false;
			PhantomHunterOutfit.rearm(player);
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " lost the cursed weapon.");
			if (hunter.phase == Phase.CURSED)
			{
				backToHunt(hunter, player);
				return;
			}
		}

		if (player.getLevel() != hunter.level)
		{
			leveled(hunter, player);
		}

		saveIfDue(hunter, player, now);

		// Красный (раздел 4.246): из города и чужой пати уходит, место ищет сам и ногами.
		if (red(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}
		final boolean red = hunter.red != 0;

		// Нападение объявлено: всё, что дальше, — его собственные дела, до удара они подождут. Смерть, осада и зов живого — выше.
		if (!red && announced(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}

		// Первая профа квестом (раздел 4.152): пока идёт квест, тик его.
		if (!red && !hunter.guest && PhantomProfessionQuest.tick(player, hunter.template, now))
		{
			hunter.lastActive = now;
			return;
		}

		// Доход с охоты: прирост адены, пока он на споте, один или в чужой пати (город, лавка и сдача квеста — не в счёт).
		final long adena = player.getAdena();
		if (((hunter.phase == Phase.HUNT) || ((hunter.phase == Phase.PARTY) && !player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE))) && (hunter.lastAdena >= 0) && (adena > hunter.lastAdena))
		{
			hunter.earned += adena - hunter.lastAdena;
		}
		hunter.lastAdena = adena;

		// Решение стратега пришло, а охотник уже занят другим (город по правилам, пати, лавка) — забыть.
		final Choice pending = hunter.choice;
		if ((pending != null) && (hunter.phase != Phase.HUNT))
		{
			hunter.choice = null;
			pending.result(false, PhantomHunterStrategy.NOT_DONE);
			LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " drops " + pending + ", busy (" + hunter.phase + ").");
		}

		// Вечер рыбака (HunterFishing): к торговцу, к воде, удочка, продажа улова; кончился — на кач. Позвали в пати, напал игрок, собирается конста — бросает удочку сам.
		final PhantomFishing.Drive fishing = PhantomFishing.drive(player, (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && !red && !(PhantomFishing.busy(player) && PhantomConsta.due(player.getName(), now)), now);
		if (fishing == PhantomFishing.Drive.LEADS)
		{
			hunter.lastActive = now;
			if (player.isFishing())
			{
				PhantomInitiative.getInstance().look(player, hunter.template, false, _realPlayers > 0, now);
				PhantomBanter.getInstance().tick(player, hunter.template, now);
			}
			return;
		}
		if (fishing == PhantomFishing.Drive.DONE)
		{
			backToHunt(hunter, player);
			return;
		}

		// Заговорить первым с живым игроком рядом (патч 0025): на каче, в городе и в лавке.
		if ((hunter.phase == Phase.HUNT) || (hunter.phase == Phase.TOWN) || (hunter.phase == Phase.STORE))
		{
			PhantomInitiative.getInstance().look(player, hunter.template, hunter.enemyId != 0, _realPlayers > 0, now);
			// Пет (HunterPets): волк, хетчлинг, страйдер — купить, призвать, кормить; в городе на страйдере верхом.
			if (!hunter.guest && !PhantomPackTown.travels(player))
			{
				PhantomPets.tick(player, hunter.phase == Phase.TOWN, now);
			}
			else if (!hunter.guest && (hunter.phase == Phase.TOWN) && PhantomCompat.BABY_PETS && (PhantomPackTown.stage(player) == PhantomPackTown.Stage.TOWN))
			{
				PhantomPets.tick(player, true, now, true);
			}
			// Опыт (HunterLearning): спросить живого о споте — только на самом споте и не в драке.
			if ((hunter.phase == Phase.HUNT) && (hunter.spot != null) && (hunter.enemyId == 0) && (hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && !PhantomOutcast.child(player))
			{
				PhantomLearning.getInstance().control(player, hunter.spot.name, _realPlayers > 0, now);
			}
			// Перепалки и приветствия с другими охотниками при живом зрителе (патч 0033).
			PhantomBanter.getInstance().tick(player, hunter.template, now);
			// Саппорт без пати просится к живому рядом или кричит (HunterSupportCalls).
			if ((hunter.phase != Phase.STORE) && (hunter.enemyId == 0) && (hunter.gatekeeperSpot == null) && (hunter.walkBackUntil == 0) && (hunter.shop == null) && (hunter.eventNpcId == 0))
			{
				PhantomSupportCalls.getInstance().tick(player, hunter.template, _realPlayers > 0, now);
			}
			// Стоит в городе без дела: свой жест (раздел 4.80).
			PhantomGestures.getInstance().tick(player, hunter.template, now);
		}

		// Вылазка клана ищет врага по следу: мобы по дороге подождут.
		if (!hunter.guest && (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && (hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.gatekeeperAt == null) && PhantomSorties.getInstance().scouts(player, inDanger(player), now))
		{
			hunter.lastActive = now;
			return;
		}

		// Бафы набора на месте — на каче, в рейде и в пати (раздел 4.139).
		if ((hunter.phase == Phase.HUNT) || (hunter.phase == Phase.PARTY))
		{
			keepBuffs(hunter, player, now);
		}

		// Ведёт рейд на РБ (раздел 4.32): правила кача не трогают; рейд кончился — назад на свой спот.
		if (hunter.phase == Phase.HUNT)
		{
			// Рейд и походы ведут лидера сами и до его песен внизу не доходят: бард и шаман бафают пати здесь.
			if ((PhantomRaid.getInstance().raidOf(player) != null) && PhantomSupport.huntBuffs(player, now))
			{
				hunter.lastActive = now;
				return;
			}
			final PhantomRaid.Drive drive = PhantomRaid.getInstance().drive(player, now);
			if (drive == PhantomRaid.Drive.LEADS)
			{
				hunter.lastActive = now;
				return;
			}
			if (drive == PhantomRaid.Drive.DONE)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is back from the raid.");
				backToHunt(hunter, player);
				return;
			}
			// Dimensional Rift (HunterRift): в походе правила кача не трогают; поход кончился — назад на свой спот.
			final PhantomRift.Drive rift = PhantomRift.getInstance().drive(player, now);
			if (rift == PhantomRift.Drive.LEADS)
			{
				hunter.lastActive = now;
				return;
			}
			if (rift == PhantomRift.Drive.DONE)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is back from the rift.");
				backToHunt(hunter, player);
				return;
			}
			// Камалока (HunterKamaloka): в походе правила кача не трогают; поход кончился — назад на свой спот.
			final PhantomKamaloka.Drive kamaloka = PhantomKamaloka.getInstance().drive(player, now);
			if (kamaloka == PhantomKamaloka.Drive.LEADS)
			{
				hunter.lastActive = now;
				return;
			}
			if (kamaloka == PhantomKamaloka.Drive.DONE)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is back from kamaloka.");
				backToHunt(hunter, player);
				return;
			}
			// Общий квест (HunterQuestTogether): живой вышел, а своё собрано — сдать самому.
			final PhantomQuestTogether.Drive together = hunter.enemyId == 0 ? PhantomQuestTogether.alone(player, now) : PhantomQuestTogether.Drive.NONE;
			if (together == PhantomQuestTogether.Drive.LEADS)
			{
				hunter.lastActive = now;
				return;
			}
			if (together == PhantomQuestTogether.Drive.DONE)
			{
				backToHunt(hunter, player);
				return;
			}
			// Ведёт пачку, и бой проигран (раздел 4.236): бегут все вместе, он тоже.
			if ((hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && (hunter.gatekeeperSpot == null) && PhantomHunterParty.getInstance().isLeader(player) && retreats(player, now))
			{
				hunter.lastActive = now;
				return;
			}
			// Одиночка в обычном бою. Только пешком, без смены спота, сброса агро и телепорта.
			if (PhantomHuntersConfig.HUNTER_HARD_SPOTS && (hunter.enemyId == 0) && (hunter.spot != null) && (hunter.gatekeeperSpot == null))
			{
				// Дойти до точки отхода: иначе следующий тик включал автобой, и охотник разворачивался к пачке с полпути.
				if (hunter.retreat.holds(player.isMoving(), now))
				{
					hunter.lastActive = now;
					PhantomClassCards.hunts(player, now);
					return;
				}
				final Location away = hunter.retreat.step(player, player.isInCombat(), now);
				if (away != null)
				{
					hunter.lastActive = now;
					PhantomClassCards.hunts(player, now);
					stop(player);
					player.setRunning();
					player.getAI().setIntentionMoveTo(away);
					LOGGER.fine(getClass().getSimpleName() + ": " + player.getName() + " backs away from a pack.");
					return;
				}
			}

			// Перегруженная сумка: выгрузиться при первой безопасной паузе, даже пока ещё висит боевой флаг.
			if (!red && (hunter.enemyId == 0) && ((now - hunter.lastTown) >= TOWN_COOLDOWN)
				&& newPressure(hunter, player) && !PhantomHunterLoot.hasHumanParty(player) && !PhantomPackTown.handles(player)
				&& !player.isInOlympiadMode() && !player.isInDuel() && !inDanger(player)
				&& ((player.getTarget() == null) || !player.getTarget().isPlayable()))
			{
				goToTown(hunter, player, now, "inventory pressure");
				return;
			}
			// Призыватель (раздел 4.37): на споте держит слугу, слуга бьёт его цель.
			if ((hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.spot != null) && PhantomSummoner.tick(player, now))
			{
				PhantomClassCards.hunts(player, now);
				hunter.lastActive = now;
				return;
			}
			// Тактика по классу (раздел 4.38): танк перетягивает агро с товарищей, лучник и маг держат дистанцию.
			if ((hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.spot != null) && !PhantomFarLife.getInstance().isFar(player) && PhantomTactics.tick(player, hunter.template, now, hunter.enemyId != 0))
			{
				hunter.lastActive = now;
				return;
			}
			// Ведёт пати без лекаря и сам умеет лечить: сперва это.
			if ((hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.spot != null) && PhantomSupport.standInCalls(player))
			{
				// Автобой перебил бы подход к раненому, а у мага и вовсе не даёт паузы между кастами.
				stop(player);
				if (player.isCastingNow() || PhantomSupport.standIn(player, now))
				{
					hunter.lastActive = now;
					return;
				}
			}
			// Певец, танцор, шаман: песни и чанты себе и своей пати.
			if ((hunter.walkBackUntil == 0) && (hunter.gatekeeperSpot == null) && (hunter.spot != null) && PhantomSupport.huntBuffs(player, hunter.template, now))
			{
				hunter.lastActive = now;
				return;
			}
		}

		switch (hunter.phase)
		{
			case CURSED:
			{
				cursed(hunter, player, now);
				return;
			}
			case PARTY:
			{
				// Распустили, выгнали, лидер ушёл — назад на кач.
				if (!PhantomCompanionManager.getInstance().isCompanion(hunter.template))
				{
					LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " left the party, back to hunting.");
					backToHuntNearby(hunter, player, hunter.withHuman);
					return;
				}
				// Живой уходит раньше, чем напарника отпускают: помним, что он был.
				hunter.withHuman |= PhantomHunterLoot.hasHumanParty(player);
				// Штраф смерти снимает, как только вместе зашли в город: на Epilogue других дел в пати живого нет.
				if ((PhantomCompat.deathPenalty(player) > 0) && PhantomCompat.isInTown(player) && !player.isInCombat())
				{
					PhantomDeathPenalty.lift(player);
				}
				// Пати с человеком не покидает: разгружает сумку, когда вместе пришли в мирную зону города.
				if (!red && ((now - hunter.lastTown) >= TOWN_COOLDOWN) && PhantomHunterLoot.pressured(player)
					&& player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE)
					&& !player.isInCombat() && !player.isAttackingNow() && !player.isCastingNow())
				{
					PhantomHunterOutfit.townChores(player, hunter.template, hunter.unsold);
					hunter.lastTown = now;
					rememberBag(hunter, player);
					SAVES.saveNow(player);
				}
				// Бежит вместе с пачкой (раздел 4.236): тактика развернула бы его к мобам.
				if (PhantomPartyRetreat.running(player))
				{
					hunter.lastActive = now;
					return;
				}
				if (!hunter.guest && PhantomCompat.BABY_PETS && !PhantomPackTown.travels(player))
				{
					PhantomPets.tick(player, PhantomCompat.isInTown(player), now, true);
				}
				// Тактика по классу и в чужой пати (раздел 4.38): танк держит агро, лучник и маг — дистанцию.
				// Слуга и в пати бьёт цель хозяина, а хозяин его лечит.
				if (PhantomSummoner.inParty(player) && !PhantomFarLife.getInstance().isFar(player) && PhantomSummoner.tick(player, now))
				{
					PhantomClassCards.hunts(player, now);
					hunter.lastActive = now;
					return;
				}
				if (!PhantomFarLife.getInstance().isFar(player) && PhantomTactics.tick(player, hunter.template, now))
				{
					hunter.lastActive = now;
					return;
				}
				together(hunter, player, now);
				return;
			}
			case RECRUIT:
			{
				recruit(hunter, player, now);
				return;
			}
			case TOWN:
			{
				town(hunter, player, now);
				return;
			}
			case STORE:
			{
				store(hunter, player, now);
				return;
			}
			default:
			{
				break;
			}
		}

		// Попросился к живому и ждёт ответа: ни к гейткиперу, ни в дорогу. На самом споте качается дальше.
		if (((hunter.spot == null) || (hunter.gatekeeperSpot != null) || (hunter.walkBackUntil != 0)) && standsBy(hunter, player, now))
		{
			return;
		}

		// Из города бежит к гейткиперу (патч 0027): у него — телепорт на спот.
		if (hunter.gatekeeperSpot != null)
		{
			gatekeeper(hunter, player, now);
			return;
		}

		// Вошёл в мир в городе с полной сумкой — сперва дела. Иначе платит гейткиперу, через минуту возвращается с тем же грузом и платит снова.
		if ((hunter.spot == null) && PhantomCompat.isInTown(player) && (bagNeedsTown(hunter, player) || newPressure(hunter, player))
			&& (hunter.enemyId == 0) && !PhantomHunterLoot.hasHumanParty(player))
		{
			enterTown(hunter, player, now, "bag before departure");
			return;
		}

		// Обидчик застал без спота (у воды, в дороге): сперва драка, а не телепорт из-под удара.
		if ((hunter.spot == null) && (hunter.enemyId != 0) && fight(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}
		if (!red)
		{
			earned(hunter, player, now);
		}
		// Красному место выбрал red(): подработка, «перерос» и гейткипер — потом.
		if (!red && ((hunter.spot == null) || ((hunter.spot != hunter.earnSpot) && outgrown(hunter.spot, player.getLevel(), shy(hunter, now), hunter.template) && !PhantomPartyLead.waits(player)) || stranded(hunter, player, now)))
		{
			if ((hunter.spot == null) && (now < hunter.poorUntil))
			{
				return;
			}
			final HuntSpot quest = questSpot(hunter, player, hunter.spot);
			if (quest != null)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") goes to " + quest.name + " for the quest.");
				moveToSpot(hunter, player, quest);
				return;
			}
			// Уезжает отсюда: что набрал по квесту, сперва сдаст.
			if ((hunter.spot != null) && ((now - hunter.lastTown) >= REAL_QUEST_TRIP) && (hunter.enemyId == 0) && PhantomRealQuests.parting(player, now))
			{
				goToTown(hunter, player, now, "a quest before leaving");
				return;
			}
			// Вошёл в мир или перерос спот (патч 0030): ближайший подходящий — ногами; рядом нет — выбрать и телепорт, как раньше.
			final HuntSpot near = nearestFreeSpot(player);
			if (near != null)
			{
				walkTo(hunter, player, near);
				return;
			}
			goToSpot(hunter, player, null);
			return;
		}

		// ПвП: пока обидчик рядом — драка с ним, без отдыха и поводка.
		if ((hunter.enemyId != 0) && fight(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}
		if (hunter.spot == null)
		{
			return; // красный отбился, место выберет на следующем тике
		}
		if (!hunter.guest)
		{
			noticeGrudges(player);
		}

		// «Разум 2.0», шаг 6: помощь живому и лавка для него по решению стратега, делёж спота; событие с живым рядом — думать сейчас.
		if (!hunter.guest && near(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}

		// Соседи-охотники (патч 0033): «отжал моба»; хилер хилит и ресает соседа — пока помогает, остальное ждёт.
		if (PhantomNeighbors.getInstance().tick(player, hunter.template, now))
		{
			hunter.lastActive = now;
			return;
		}

		// Споры за спот (раздел 4.64): отжимает моба у живого — остальное ждёт.
		if (!hunter.guest && PhantomSpotDispute.getInstance().tick(player, hunter.template, hunter.spotSince, hunter.enemyId != 0, now))
		{
			hunter.lastActive = now;
			return;
		}

		// «Сорян» на предъяву за моба (патч 0037): уйти на другой спот.
		if (hunter.yieldRequested && !PhantomPartyLead.waits(player))
		{
			yieldNow(hunter, player);
			return;
		}

		// Пати охотников по отношениям (патч 0036): собрать или позвать ещё одного; лидер тоже копит «качались вместе». Пара самопроверки NEAR — без пати.
		if (!inNearTest(hunter) && !PhantomOutcast.child(player) && !leavesSoon(player, now) && PhantomHunterParty.getInstance().tick(player, hunter.template, now))
		{
			return;
		}
		if (PhantomHunterParty.getInstance().isLeader(player))
		{
			together(hunter, player, now);
			// Патилидер (раздел 4.233): собрались — туда, где пачке самое место.
			if (!partyAttacked(player) && !PhantomPartyLead.waits(player) && PhantomPackLeader.marches(player, now))
			{
				final HuntSpot place = packSpot(hunter, player, now);
				// Место выбрано, пачка в сборе: крикнуть, куда идут и кого не хватает (раздел 4.236).
				PhantomPackCall.open(player, place != null ? place.name : hunter.spot.name, now);
				if ((place != null) && (place != hunter.spot))
				{
					moveToSpot(hunter, player, place);
					return;
				}
			}
		}

		// Запас кончается у него или у двоих в пачке — в город все вместе (раздел 4.242).
		if (!red && PhantomPackTown.handles(player) && packToTown(hunter, player, now))
		{
			return;
		}

		// Настоящий квест (HunterRealQuests): в деревне ждут — взять, продолжить или сдать.
		if (!red && !PhantomOutcast.child(player) && ((now - hunter.lastTown) >= REAL_QUEST_TRIP) && !player.isAttackingNow() && !player.isCastingNow() && (hunter.enemyId == 0) && PhantomRealQuests.wantsTown(player, now))
		{
			goToTown(hunter, player, now, "a quest in the village");
			return;
		}
		// Ему нужны мобы, которых здесь нет.
		if (!red && onSpot(hunter) && PhantomRealQuests.hunts(player, hunter.spot, now))
		{
			final HuntSpot place = questSpot(hunter, player, hunter.spot);
			if (place != null)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") leaves " + hunter.spot.name + " for " + place.name + " for the quest.");
				moveToSpot(hunter, player, place);
				return;
			}
		}

		// Квест сделан — в город сдавать.
		if (!red && quest(hunter, player, now))
		{
			return;
		}

		// Риск («Разум 2.0», шаг 6): осторожный после двух смертей за час на этом споте уходит на мобов слабее.
		if (!red && cautiousRetreat(hunter, player, now))
		{
			return;
		}

		// Мозги-стратег: решение модели выполняется тут, когда можно; нет решения — правила, как раньше.
		if (strategy(hunter, player, now))
		{
			return;
		}

		if (!player.isInCombat() && !player.isAttackingNow() && !player.isCastingNow())
		{
			final String reason = red || PhantomSupportCalls.getInstance().waits(player, now) || PhantomPackTown.handles(player) ? null : townReason(hunter, player, now);
			if (reason != null)
			{
				goToTown(hunter, player, now, reason);
				return;
			}
		}

		// Ни живых, ни чужих пешек давно нет (HunterFarLife, раздел 4.202): охота без боя, на споте тех же настоящих мобов.
		if (!hunter.guest && onSpot(hunter) && PhantomFarLife.getInstance().tick(player, hunter.spot, now))
		{
			hunter.lastActive = now;
			hunter.roams = 0;
			return;
		}

		if (leavePoorSpot(hunter, player, now))
		{
			return;
		}

		if (rest(player, hunter.template))
		{
			hunter.lastActive = now;
			// Сел отдохнуть в дороге — время в пути стоит: отдых не застревание (Pupsik на Interlude 2026-10-20 «застрял» в 2158 от спота).
			if (hunter.walkBackUntil != 0)
			{
				hunter.walkBackUntil += TICK;
				hunter.walkProgressAt = now;
			}
			return;
		}

		// В дороге на спот — бежит, а не охотится по пути (патч 0043): AutoPlay цеплял мобов вокруг и гонялся за ними, и охотник,
		// вошедший в мир посреди чужого поля, не уходил с места. Бьёт, только если бьют его.
		final boolean road = hunter.leftTown && (hunter.walkBackUntil > now);
		if (road && !waitingForLeap(hunter) && roadPause(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}
		if (((hunter.walkBackUntil > now) || waitingForLeap(hunter)) && !(road ? roadAttacked(player) : inDanger(player)))
		{
			if (player.isAutoPlaying())
			{
				stop(player);
			}
			leash(hunter, player, now);
			return;
		}

		// Ведущий пати: кто-то лежит или хилер без маны — новых мобов не берёт (раздел 4.220). Бьют его или своих — дерётся.
		if (player.isInParty() && PhantomPartyMind.holds(player, now) && !partyAttacked(player))
		{
			if (player.isAutoPlaying())
			{
				stop(player);
			}
			// Привал объявлен раньше, чем карточка велит садиться самому: маг копил бы ману стоя.
			else if (PhantomClassCards.enabled() && PhantomPartyMind.sits(player, player, 0, now))
			{
				// Только если rest() тут же не поднимет: воину с целым HP мана ни к чему, и он весь привал садился бы и вставал.
				final PhantomClassCards.Mana mana = PhantomClassCards.mana(player);
				if ((player.getCurrentHp() < (player.getMaxHp() * RESTED_HP)) || ((mana != null) && (player.getCurrentMp() < (player.getMaxMp() * mana.stand()))))
				{
					player.sitDown();
				}
			}
			hunter.lastActive = now;
			return;
		}

		// Ведёт пачку (раздел 4.230): место тяжёлое, моба открывает танк, — ждёт, пока тот вцепится.
		if (player.isInParty() && !partyAttacked(player) && PhantomPartyHunt.waits(player, player, now))
		{
			if (player.isAutoPlaying())
			{
				stop(player);
			}
			hunter.lastActive = now;
			return;
		}

		// Идёт к своему мобу в обход: автобой вернул бы его на прямую, и он снова упёрся бы.
		if (detours(hunter, player, now))
		{
			hunter.lastActive = now;
			return;
		}

		if (!player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		// Моба ему выбирает та же голова, что и остальным: за товарища вступится, на чемпиона один не полезет.
		if (player.isInParty())
		{
			leads(hunter, player, now);
		}
		// Маг под ударами вплотную или без маны — отмахивается оружием (патч 0028).
		PhantomHunterOutfit.syncMelee(player);

		if (blocked(hunter, player, now) || pocketed(hunter, player))
		{
			hunter.lastActive = now;
			return;
		}

		if (frozen(hunter, player, now))
		{
			return;
		}

		if (player.isInCombat() || player.isAttackingNow() || player.isCastingNow() || player.isMoving())
		{
			hunter.lastActive = now;
			// Своя разведочная прогулка не обнуляет счётчик безрезультатных поисков: иначе на пустом споте гуляют без конца.
			if (player.isInCombat() || player.isAttackingNow() || player.isCastingNow())
			{
				hunter.roams = 0;
			}
		}

		leash(hunter, player, now);
	}

	/**
	 * Он объявил нападение или услышал угрозу ({@link PhantomPkNature#holds}): до удара ни города, ни другого спота, ни отдыха — бьёт мобов, где стоит. Напали раньше — отбивается.
	 * @return этот тик ушёл на это
	 */
	private boolean announced(Hunter hunter, Player player, long now)
	{
		if ((hunter.phase != Phase.HUNT) || (hunter.spot == null) || (hunter.gatekeeperSpot != null) || !PhantomPkNature.getInstance().holds(player, now) || PhantomFishing.busy(player))
		{
			return false;
		}
		if ((hunter.enemyId != 0) && fight(hunter, player, now))
		{
			return true;
		}
		if (hunter.walkBackUntil != 0)
		{
			// Был в дороге на спот: это не застревание.
			hunter.walkBackUntil += TICK;
			hunter.walkProgressAt = now;
		}
		if (player.isSitting())
		{
			player.standUp();
		}
		else if (!player.isAutoPlaying() && !player.isMoving())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		return true;
	}

	/** @return ведущая пешка отходит со своей пачкой или отдыхает там, куда отошли. Погоню бьёт сам: обычный тик увёл бы его поводком спота обратно к мобам */
	private static boolean retreats(Player player, long now)
	{
		final PhantomPartyRetreat.Step step = PhantomPartyRetreat.step(player, player, now);
		if (step == PhantomPartyRetreat.Step.NONE)
		{
			return false;
		}
		if (step != PhantomPartyRetreat.Step.REST)
		{
			if (player.isAutoPlaying())
			{
				stop(player);
			}
			return true;
		}
		if (player.isAutoPlaying())
		{
			stop(player);
		}
		final Monster chaser = PhantomPartyRetreat.chaser(player);
		if (chaser == null)
		{
			PhantomPartyRetreat.settle(player, player);
		}
		else if (!player.isCastingNow())
		{
			PhantomCompanionManager.fight(player, chaser);
		}
		return true;
	}

	// ---------- Смерть ----------

	/** Назначение на охоту сохраняется в походе и в пати. В журнале нужно место, где лежит тело. */
	private static HuntSpot deathSpot(Player player, HuntSpot assigned)
	{
		final HuntSpot spot = PhantomNear.spotOf(player, assigned);
		return (spot != null) && (Math.abs((long) player.getZ() - spot.entry.getZ()) <= 400) ? spot : null;
	}

	/** Для окна мира без служебных номеров из журнала. */
	private static String statusSpot(Hunter hunter, Player player)
	{
		final PhantomInstanceDeath room = PhantomInstanceDeath.at(player);
		if (room != null)
		{
			return room.location(false);
		}
		final HuntSpot spot = player.isDead() ? deathSpot(player, hunter.spot) : hunter.spot;
		return spot == null ? "" : PhantomText.spotName(spot.name);
	}

	private static String deathPlace(Player player, HuntSpot spot, PhantomInstanceDeath fall)
	{
		if (fall != null)
		{
			return fall.location(true);
		}
		if (spot != null)
		{
			return spot.name + " (mobs " + spot.min + "-" + spot.max + ")";
		}
		return "(" + player.getX() + ", " + player.getY() + ", " + player.getZ() + ")";
	}

	/** Сначала отдать лидерство живому или другой пешке. Иначе уход ведущего может распустить всю пати. */
	private static void leaveRoom(Player player)
	{
		if (player.isReviveRequested())
		{
			player.reviveAnswer(player.isRevivingPet() ? 1 : 0);
		}
		final Party party = player.getParty();
		if ((party != null) && party.isLeader(player) && (party.getMemberCount() > 2))
		{
			PhantomPartyLead.leaveTo(player);
			if (party.isLeader(player))
			{
				party.getMembers().stream().filter(member -> member != player).findFirst().ifPresent(member -> party.changePartyLeader(member.getName()));
			}
		}
	}

	private void died(Hunter hunter, Player player, long now)
	{
		if (hunter.deadSince == 0)
		{
			hunter.retreat.reset();
			hunter.leapSince = 0;
			hunter.leapPays = false;
			hunter.deadSince = now;
			hunter.deaths.addLast(now);
			deathsHour(hunter, now);
			hunter.lastDeath = now;
			final PhantomInstanceDeath fall = PhantomInstanceDeath.at(player);
			final boolean repeated = !hunter.guest && (fall != null) && fall.repeats(hunter.lastFall);
			hunter.lastFall = fall;
			if (fall != null)
			{
				hunter.awayAt = now; // Ни маршрут, ни сила мобов на полевом споте здесь не проверялись.
			}
			final HuntSpot spot = fall == null ? deathSpot(player, hunter.spot) : null;
			// Погиб на споте от мобов, а не в рейде, на ивенте или в драке с обидчиком: дальше мобы послабее, иначе круг «спот, смерть, город, телепорт за плату» (раздел 4.56).
			final boolean slain = (now - hunter.slainAt) < SLAIN_TIME;
			if (!slain && (hunter.spot != null) && ((now - hunter.awayAt) >= SLAIN_TIME) && (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && (PhantomRaid.getInstance().raidOf(player) == null) && !PhantomRaid.getInstance().justLeft(player, now) && !PhantomEvents.getInstance().isBusy(player) && !PhantomNewYear.getInstance().isGuest(player))
			{
				hunter.shy = nextShy(shy(hunter, now), PhantomHunterOutfit.behindLevels(player));
				hunter.shyUntil = now + SHY_TIME;
				if (hunter.leftTown && (hunter.walkBackUntil != 0))
				{
					// Иначе из города он выйдет той же дорогой к тем же мобам.
					PhantomTownRoads.died(player.getX(), player.getY(), player.getZ(), player.getLevel(), hunter.leftPack);
				}
				if (onSpot(hunter) && (player.calculateDistance2D(hunter.spot.entry) <= (hunter.spot.radius * 2)))
				{
					PhantomTrouble.died(player, hunter.spot.name);
					if ((hunter.landedSpot == hunter.spot) && ((now - hunter.landedAt) <= PhantomLandings.SOON))
					{
						PhantomLandings.died(hunter.spot, hunter.landedPack, now);
						hunter.landedSpot = null;
					}
				}
			}
			// После смерти охотник просто оказывается в городе: без этой строки её не отличить от похода по делу (PHANTOMS 4.56).
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") dies at " + deathPlace(player, spot, fall)
				+ ", attacked by " + attackersText(player) + (slain ? ", killed by a player" : "") + "; " + hunter.deaths.size() + " deaths on record"
				+ (fall == null ? ", next mobs " + hunter.shy + " levels lower" : "")
				+ ((spot == null) || (spot != hunter.spot) || (hunter.landedAt == 0) ? "" : ", landed " + ((now - hunter.landedAt) / 1000) + " s ago")
				+ (spot == null ? "" : ", pack " + Math.round(PhantomPacks.pack(spot))) + ", penalty " + PhantomCompat.deathPenalty(player)
				+ (repeated ? ", second death here, back to town." : "."));
			final Choice last = hunter.lastChoice;
			if ((last != null) && !last.away)
			{
				if ((fall != null) || ((hunter.phase == Phase.PARTY) && (hunter.spot != null) && (spot != hunter.spot)))
				{
					// Поход или пати увели с места, которое оценивал стратег.
					last.away = true;
				}
				else
				{
					last.deaths++;
				}
			}
			final Choice pending = hunter.choice;
			if (pending != null)
			{
				pending.result(false, "не успел: умер");
			}
			hunter.choice = null;
			endFight(hunter, player);
			// «Разум 2.0», шаг 6: помощь и лавка для живого — с итогом «не дошло до дела».
			PhantomNear.getInstance().drop(player);
			if (hunter.phase != Phase.PARTY)
			{
				stop(player);
			}
			if (!repeated)
			{
				return;
			}
			// Вторая смерть на месте. Не ждём каста и не зовём на помощь.
		}
		else if (waitForRevive(hunter, player, now))
		{
			return;
		}

		final boolean leaving = hunter.lastFall != null;
		if (leaving)
		{
			leaveRoom(player);
		}
		PhantomRelations.getInstance().clearRevive(player);
		hunter.lastFall = null;

		if ((hunter.phase == Phase.PARTY) || (leaving && player.isInParty()))
		{
			PhantomCompanionManager.getInstance().release(hunter.template, true);
		}

		// Пачка с живым ждала реса и не дождалась: для имени патилидера это тот же вайп.
		PhantomHunterParty.getInstance().fell(player, now);
		// Как «в деревню» у игрока (RequestRestartPoint): телепорт в ближайший город с ресом по прилёту, там — дела.
		hunter.deadSince = 0;
		hunter.spot = null;
		hunter.needBuff = true;
		final Location town = MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
		PhantomCompat.setInstanceId(player, 0);
		player.setIsPendingRevive(true);
		player.teleToLocation(town, true);
		// Красный встал в точке за городом: дел у него там нет, лавки под стражей — сразу на спот (раздел 4.246).
		if (PhantomRed.is(player))
		{
			prepareClanInvite(hunter.template, player);
			hunter.phase = Phase.HUNT;
			hunter.redOut = true;
			hunter.redMove = false;
			hunter.redAvoid = null;
			forgetRoad(hunter);
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is red and gets up outside the town.");
			return;
		}
		enterTown(hunter, player, now, "revive");
	}

	/** Успел принять предложение, ждёт реса или пора уходить в город. */
	private static boolean waitForRevive(Hunter hunter, Player player, long now)
	{
		// Рядом живой с ресом — попросить (раздел 4.78, HunterFavors).
		PhantomFavors.getInstance().onDead(player, hunter.template, now);

		// Кто-то предложил рес — соглашаемся; «реснул» засчитывается тому, кто кастовал (патч 0032).
		if (player.isReviveRequested())
		{
			final boolean pet = player.isRevivingPet();
			player.reviveAnswer(1);
			if (pet)
			{
				return true; // Ответ касался питомца. Это всё та же смерть охотника.
			}
			hunter.deadSince = 0;
			// Реснули на месте: бафы слетели со смертью, перебафаться сразу, как игрок с доски (раздел 4.139).
			hunter.needBuff = true;
			PhantomRelations.getInstance().revived(player);
			return true;
		}

		// На него кастуют рес — ждать конца каста, а не улетать в город посреди него (патч 0032).
		if (now < PhantomRelations.getInstance().reviveCastUntil(player))
		{
			return true;
		}

		// В пати ждёт реса дольше; рядом живой игрок, не враг, — тоже: вдруг реснёт (патч 0032). Не дождался — в город.
		// Лидер рейда (раздел 4.32) ждёт реса, как в пати: в рейде есть хилер, улетит в город — рейд провален.
		long wait = (hunter.phase == Phase.PARTY) || (PhantomRaid.getInstance().raidOf(player) != null) || PhantomPartyLead.leads(player) ? PARTY_DEATH_WAIT : (PhantomHuntersConfig.HUNTER_RESPAWN_DELAY * 1000L);
		if ((hunter.phase != Phase.PARTY) && (PhantomHuntersConfig.HUNTER_REVIVE_WAIT > 0) && reviverNear(player))
		{
			wait = Math.max(wait, PhantomHuntersConfig.HUNTER_REVIVE_WAIT * 1000L);
		}
		if (((now - hunter.deadSince) < wait) || PhantomFavors.getInstance().holds(player, PhantomFavors.Favor.REVIVE, now))
		{
			return true;
		}
		return false;
	}

	// ---------- Красный (раздел 4.246) ----------

	/**
	 * Пешка с кармой, раз в тик до остальных дел. Из города, лавки и дороги к гейткиперу уходит свитком за ворота, на зов и в пати пешек не идёт; живого, с которым уже в пати, не бросает.
	 * Место выбирает тихое и такое, куда дойдёт. Отмылась — всё возвращается само.
	 * @return этот тик ушёл на это
	 */
	private boolean red(Hunter hunter, Player player, long now)
	{
		if (!PhantomRed.is(player))
		{
			if (hunter.red != 0)
			{
				PhantomRed.getInstance().washed(player, hunter.red, now);
				hunter.red = 0;
				hunter.redMove = false;
				hunter.redOut = false;
				hunter.needBuff = true;
				forgetRoad(hunter);
				hunter.redAvoid = null;
			}
			return false;
		}
		if (hunter.red == 0)
		{
			hunter.red = now;
			PhantomRed.getInstance().turned(player);
			// Там, где только что убил, оставаться глупо; одному в глуши — можно.
			hunter.redMove = (hunter.spot == null) || (crowd(hunter.spot, player) > 0);
			final Choice choice = hunter.choice;
			if (choice != null)
			{
				hunter.choice = null;
				choice.result(false, PhantomHunterStrategy.NOT_DONE);
			}
		}
		if (player.isInParty() || (hunter.phase == Phase.PARTY))
		{
			if (PhantomHunterLoot.hasHumanParty(player))
			{
				return (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && (hunter.spot == null) && redPlace(hunter, player, now);
			}
			PhantomHunterParty.getInstance().part(player, "взял карму", now);
			if (hunter.phase == Phase.PARTY)
			{
				PhantomCompanionManager.getInstance().release(hunter.template, false);
			}
			hunter.phase = Phase.HUNT;
			hunter.spot = null;
		}
		// Точка для красных бывает и в мирной зоне: оттуда уходит ногами, второй раз не прыгает.
		final boolean peace = player.isInsideZone(ZoneId.PEACE);
		if (!peace)
		{
			hunter.redOut = false;
		}
		if ((hunter.phase != Phase.HUNT) || (hunter.gatekeeperSpot != null) || (peace && !hunter.redOut))
		{
			prepareClanInvite(hunter.template, player);
			hunter.recruiterId = 0;
			hunter.phase = Phase.HUNT;
			hunter.spot = null;
			forgetRoad(hunter);
			if (peace)
			{
				hunter.redOut = true;
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is red, leaves the town.");
				player.teleToLocation(MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN), true);
			}
			return true;
		}
		if ((hunter.enemyId != 0) || player.isCastingNow())
		{
			return false;
		}
		PhantomRed.getInstance().arm(player);
		if (hunter.redMove || hunter.yieldRequested)
		{
			hunter.redMove = false;
			hunter.yieldRequested = false;
			// В дороге люди вокруг — чужие: идёт, куда шёл, а оглядится на месте.
			if ((hunter.spot != null) && (hunter.walkBackUntil == 0))
			{
				forgetRoad(hunter);
				hunter.redAvoid = hunter.spot;
				hunter.spot = null;
			}
		}
		if (!hunter.redRoad.isEmpty() && (hunter.spot != null) && (hunter.walkBackUntil == 0))
		{
			// Перегон пройден — следующий; поводок увёл на другое место — остаётся на нём.
			final HuntSpot reached = hunter.redRoad.poll();
			if (reached != hunter.spot)
			{
				hunter.redRoad.clear();
			}
			else if (!hunter.redRoad.isEmpty())
			{
				hunter.redFrom = reached;
				hunter.spot = null;
			}
		}
		return (hunter.spot == null) && redPlace(hunter, player, now);
	}

	/** Самопроверка PKNATURE: зашёл в город по делам или сидит в лавке. */
	boolean shops(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && ((hunter.phase == Phase.TOWN) || (hunter.phase == Phase.STORE));
	}

	/** Самопроверка PKNATURE: ногами не дошёл — на прежнее место. */
	void redToForTest(Player player, HuntSpot spot)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			final long now = System.currentTimeMillis();
			forgetRoad(hunter);
			redTo(hunter, player, spot, now);
			land(hunter, player, spot, now);
		}
	}

	/** Самопроверка PKNATURE: красный дошёл до места, где будет отмываться. */
	boolean settled(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.phase == Phase.HUNT) && (hunter.spot != null) && (hunter.walkBackUntil == 0) && hunter.redRoad.isEmpty() && !player.isDead() && (player.calculateDistance2D(hunter.spot.entry) <= (hunter.spot.radius * 1.5));
	}

	/** Красный уходит с места: сильные или людно ({@link PhantomRed}). Само место сменит его тик. */
	void redLeaves(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			if (hunter.enemyId != 0)
			{
				endFight(hunter, player);
			}
			hunter.redMove = true;
		}
	}

	private static void forgetRoad(Hunter hunter)
	{
		if (hunter.redLeg != null)
		{
			hunter.redLeg.cancel(false);
		}
		hunter.redLeg = null;
		hunter.redPlan = null;
		hunter.redRoad.clear();
		hunter.redFrom = null;
		hunter.redFly = null;
		hunter.redWaitUntil = 0;
	}

	/**
	 * Места у красного нет. План ({@link PhantomRedRoads}) и дорогу каждого перегона ({@link PhantomTownRoads}) считают вне тика, он только спрашивает, готово ли.
	 * Дойти некуда — {@link #redStay}.
	 */
	private boolean redPlace(Hunter hunter, Player player, long now)
	{
		if (hunter.redLeg != null)
		{
			if (!hunter.redLeg.isDone() && (now < hunter.redLegUntil))
			{
				return true;
			}
			final List<Location> road = hunter.redLeg.getNow(null);
			final HuntSpot next = hunter.redRoad.peek();
			hunter.redLeg.cancel(false);
			hunter.redLeg = null;
			if (road == null)
			{
				redBroken(hunter, player, next, now);
				return true;
			}
			redTo(hunter, player, next, now);
			setOut(hunter, player, next, road, true);
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is red and walks to " + next.name + " (мобы " + next.min + "-" + next.max + ", дорога " + PhantomTownRoads.length(player.getX(), player.getY(), road) + ")" + (hunter.redRoad.size() > 1 ? ", then " + (hunter.redRoad.size() - 1) + " more legs." : " to wash there."));
			return true;
		}
		if (!hunter.redRoad.isEmpty())
		{
			final HuntSpot next = hunter.redRoad.peek();
			if (player.calculateDistance2D(next.entry) <= (next.radius * 1.3))
			{
				redTo(hunter, player, next, now);
				return true;
			}
			hunter.redLeg = PhantomTownRoads.ask(player, next);
			hunter.redLegUntil = now + ROAD_WAIT;
			if (hunter.redLeg == null)
			{
				redBroken(hunter, player, next, now);
			}
			return true;
		}
		if (hunter.redPlan != null)
		{
			if (!hunter.redPlan.isDone())
			{
				return true;
			}
			final PhantomRedRoads.Route route = hunter.redPlan.getNow(null);
			hunter.redPlan = null;
			if ((route != null) && !route.road().isEmpty())
			{
				hunter.redRoad.addAll(route.road());
				return true;
			}
			if (hunter.redAvoid != null)
			{
				// Там не тише или дойти некуда: остаётся, где был.
				hunter.spot = hunter.redAvoid;
				hunter.redAvoid = null;
				return false;
			}
			hunter.redFly = route == null ? null : route.fly();
			hunter.redWaitUntil = now + EARN_CHECK;
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") is red and has nowhere to walk" + (hunter.redFly == null ? "." : ", the nearest place is " + hunter.redFly.name + "."));
		}
		if (now < hunter.redWaitUntil)
		{
			return redStay(hunter, player, now);
		}
		final int level = player.getLevel() - shy(hunter, now);
		final HuntSpot avoid = hunter.redAvoid;
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final List<Player> living = World.getPlayers().stream().filter(other -> (other != player) && PhantomCompanionManager.living(other)).toList();
		final CompletableFuture<PhantomRedRoads.Route> plan = new CompletableFuture<>();
		hunter.redPlan = plan;
		ThreadPool.execute(() ->
		{
			PhantomRedRoads.Route route = null;
			try
			{
				route = PhantomRedRoads.route(player, level, avoid, spot -> crowd.applyAsInt(spot) + (int) living.stream().filter(other -> other.calculateDistance2D(spot.entry) < (spot.radius + LEAP_SEEN)).count(), //
					spot -> ((level >= HOME_LEVEL) && (spot != null) && spot.isStarter()) || PhantomHardSpots.avoid(player, spot, now), now);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": no way for red " + player.getName() + ".", e);
			}
			plan.complete(route);
		});
		return true;
	}

	/** Дороги перегона нет: он закрыт на полчаса, план — заново отсюда. */
	private static void redBroken(Hunter hunter, Player player, HuntSpot to, long now)
	{
		// Стоит на месте, откуда уходит, — закрыт перегон и от него: иначе план повёл бы через это же место.
		PhantomRedRoads.broken(player, hunter.redFrom != null ? hunter.redFrom : hunter.redAvoid, to, now);
		hunter.redRoad.clear();
	}

	/**
	 * Пешком некуда. Ближайшее подходящее место — за плату, как у гейткипера, не чаще раза в {@link #RED_FLIGHT} и не на глазах у живого. Не хватает или рано — стоит у точки и бьёт, что есть вокруг.
	 * Живой не уходит дольше {@link #LEAP_WAIT} — отходит от него сама.
	 */
	private boolean redStay(Hunter hunter, Player player, long now)
	{
		final HuntSpot to = hunter.redFly;
		if ((to != null) && ((hunter.redFlewAt == 0) || ((now - hunter.redFlewAt) >= RED_FLIGHT)) && (player.getAdena() >= PhantomFares.ticket(player, to.entry)))
		{
			final boolean here = PhantomNear.watched(player.getLocation(), LEAP_SEEN);
			if (!here && !PhantomNear.watched(to.entry, LEAP_SEEN))
			{
				final long ticket = PhantomFares.ticket(player, to.entry);
				hunter.leapSince = 0;
				if (payTrip(player, to.entry))
				{
					hunter.redFlewAt = now;
					LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is red and pays " + ticket + " to get to " + to.name + ".");
					forgetRoad(hunter);
					redTo(hunter, player, to, now);
					land(hunter, player, to, now);
					return true;
				}
			}
			else if (!here)
			{
				hunter.leapSince = 0;
			}
			else
			{
				if (hunter.leapSince == 0)
				{
					hunter.leapSince = now;
				}
				else if (((now - hunter.leapSince) >= LEAP_WAIT) && !player.isMoving())
				{
					final Player viewer = World.getPlayers().stream().filter(other -> PhantomCompanionManager.living(other) && (other.calculateDistance2D(player) <= LEAP_SEEN)).findFirst().orElse(null);
					if (viewer != null)
					{
						stop(player);
						PhantomPk.run(player, viewer);
						return true;
					}
				}
			}
		}
		if (!player.isInsideZone(ZoneId.PEACE) && !player.isMoving() && !rest(player, hunter.template) && !player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		return true;
	}

	private static void redTo(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		stop(player);
		if (player.isSitting())
		{
			player.standUp();
		}
		clearGatekeeper(hunter);
		hunter.redAvoid = null;
		hunter.redFly = null;
		hunter.redWaitUntil = 0;
		hunter.spot = spot;
		hunter.packSpot = null;
		hunter.roams = 0;
		hunter.walkBackUntil = 0;
		hunter.walkFails = 0;
		hunter.leapSince = 0;
		hunter.leapPays = false;
		hunter.leftTown = false;
		hunter.spotSince = now;
		hunter.spotExp = PhantomWorldTime.natural(player);
	}
	/**
	 * @return кто рядом бьёт охотника: «Имя (уровень)» через запятую, для лога
	 */
	private static String attackersText(Player player)
	{
		final List<String> names = new ArrayList<>();
		for (Monster monster : World.getVisibleObjectsInRange(player, Monster.class, 900))
		{
			if (!monster.isAlikeDead() && (PhantomHunterOutfit.victimOf(monster) == player))
			{
				names.add(monster.getName() + " (" + monster.getLevel() + ")");
			}
		}
		return names.isEmpty() ? "nobody in sight" : String.join(", ", names);
	}

	// ---------- Уровень и спот ----------

	private void leveled(Hunter hunter, Player player)
	{
		final boolean up = (hunter.level > 0) && (player.getLevel() > hunter.level);
		hunter.level = player.getLevel();
		// С проклятым оружием шмот не перебирает: снял бы его из рук.
		if (hunter.guest)
		{
			// Профессию и умения выбирает хозяин.
			PhantomHunterOutfit.tune(player);
		}
		else
		{
			if (!player.isCursedWeaponEquipped())
			{
				PhantomHunterOutfit.update(player, hunter.template);
			}
			SAVES.request(player);
		}
		if (up)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " reached level " + player.getLevel() + " (" + player.getPlayerClass().name() + ", " + player.getAdena() + " adena).");
		}
	}

	/**
	 * Спот перерос (мобы слишком слабые) или после смерти с потерей опыта стал опасен.
	 */
	private static boolean outgrown(HuntSpot spot, int level)
	{
		return (level > (spot.max + 3)) || (level < (spot.min - 4));
	}

	/**
	 * То же по характеру («Разум 2.0», шаг 6): рисковому не рано на мобов до {@value #RECKLESS_EARLY} уровней выше себя («красных»), осторожному рано уже с {@value #CAUTIOUS_EARLY}.
	 */
	private static boolean outgrown(HuntSpot spot, int level, PhantomTemplate template)
	{
		return (level > (spot.max + 3)) || (level < (spot.min - early(template)));
	}

	/**
	 * То же после смертей: мобы на {@code shy} уровней слабее обычного ещё не переросшие. Верхняя граница — по настоящему уровню: иначе спот, куда охотника увёл стратег, тут же стал бы «рано».
	 */
	private static boolean outgrown(HuntSpot spot, int level, int shy, PhantomTemplate template)
	{
		return ((level - shy) > (spot.max + 3)) || (level < (spot.min - early(template)));
	}

	/**
	 * @return на сколько уровней ниже обычного охотник сейчас берёт мобов после смертей на споте: каждые {@link #SHY_TIME} без новой смерти — на шаг {@link #SHY_STEP} ближе к своему уровню
	 */
	private static int shy(Hunter hunter, long now)
	{
		while ((hunter.shy > 0) && (now >= hunter.shyUntil))
		{
			hunter.shy = Math.max(0, hunter.shy - SHY_STEP);
			hunter.shyUntil += SHY_TIME;
		}
		return hunter.shy;
	}

	private int shy(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return hunter == null ? 0 : shy(hunter, System.currentTimeMillis());
	}

	/**
	 * @param shy на сколько уровней ниже берёт мобов сейчас
	 * @param behind {@link PhantomHunterOutfit#behindLevels}: оружие отстало от уровня — восьми уровней вниз ему мало, он там так же никого не убьёт и не заработает
	 * @return на сколько уровней ниже после новой смерти: на {@link #SHY_STEP}, всего не больше {@link #SHY_MAX}; оружие отстало — втрое быстрее и до мобов под это оружие (раздел 4.97)
	 */
	private static int nextShy(int shy, int behind)
	{
		return behind > SHY_MAX ? Math.min(shy + (SHY_STEP * 3), behind) : Math.min(shy + SHY_STEP, SHY_MAX);
	}

	/**
	 * Оружие догнало уровень (купил, подарили): глубже обычного после смертей больше не держит.
	 */
	private static void relaxShy(Hunter hunter, Player player)
	{
		hunter.shy = Math.min(hunter.shy, Math.max(SHY_MAX, PhantomHunterOutfit.behindLevels(player)));
	}

	/**
	 * @return на сколько уровней ниже мобов спота охотнику ещё не рано: осторожному {@value #CAUTIOUS_EARLY}, рисковому {@value #RECKLESS_EARLY}, обычному 4
	 */
	private static int early(PhantomTemplate template)
	{
		return template == null ? 4 : template.isCautious() ? CAUTIOUS_EARLY : template.isReckless() ? RECKLESS_EARLY : 4;
	}

	/**
	 * Новый спот по уровню: мобы на уровень-три ниже и до своего; до {@link #HOME_LEVEL} — в родной зоне расы, если там есть, потом — в мире вне стартовых зон;
	 * не больше HuntersPerSpot охотников на место.
	 */
	private void goToSpot(Hunter hunter, Player player, HuntSpot avoid)
	{
		if (hunter.red != 0)
		{
			hunter.redMove = true; // место красному выбирает red()
			return;
		}
		final long now = System.currentTimeMillis();
		final HuntSpot shun = (avoid == null) && (now < hunter.badUntil) ? hunter.badSpot : avoid;
		HuntSpot spot = pickSpot(player, shun);
		if ((spot == null) && PhantomFares.enabled())
		{
			spot = poorSpot(hunter, player, shun, now);
		}
		if (spot == null)
		{
			return;
		}
		moveToSpot(hunter, player, spot);
	}

	// ---------- Дорога по карману (раздел 4.244) ----------

	/** Мобы спота для квеста ему сейчас по силам: не перерос и не рано. */
	static boolean questSuits(Player player, HuntSpot spot)
	{
		final int shy = getInstance().shy(player);
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return !outgrown(spot, player.getLevel(), shy, template) && (spot.level <= ((player.getLevel() - shy) + ((template != null) && template.isReckless() ? 2 : 1)));
	}

	/**
	 * Место под охоту его настоящего квеста (раздел 4.252): по силам, свободное и по карману, из таких — ближнее.
	 * @param current где он качается
	 * @return {@code null} — квеста нет, он уже на месте или идти некуда
	 */
	private HuntSpot questSpot(Hunter hunter, Player player, HuntSpot current)
	{
		final long now = System.currentTimeMillis();
		final List<HuntSpot> places = PhantomRealQuests.places(player, now);
		if (places.isEmpty() || ((current != null) && places.contains(current)))
		{
			return null;
		}
		return questFree(hunter, player, places, now).stream().min(Comparator.comparingDouble(spot -> player.calculateDistance2D(spot.entry))).orElse(null);
	}

	/** Из мест квеста — куда он правда может пойти сейчас. Уступленное и пустое полчаса не предлагать. */
	private List<HuntSpot> questFree(Hunter hunter, Player player, Collection<HuntSpot> places, long now)
	{
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final List<HuntSpot> fitting = new ArrayList<>(places);
		fitting.removeIf(spot -> !questSuits(player, spot) || PhantomHardSpots.avoid(player, spot, now) || ((spot == hunter.badSpot) && (now < hunter.badUntil)) || ((spot == hunter.questShun) && (now < hunter.questShunUntil)) || (crowd.applyAsInt(spot) >= PhantomHuntersConfig.HUNTERS_PER_SPOT));
		return affordable(player, fitting);
	}

	/** Прежде чем взять квест: есть ли где бить его мобов. */
	boolean questOpen(Player player, Collection<HuntSpot> places, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (((hunter.spot != null) && places.contains(hunter.spot) && questSuits(player, hunter.spot)) || !questFree(hunter, player, places, now).isEmpty());
	}

	/** С этого места ушёл не по своей воле или впустую: ради квеста сюда полчаса не возвращаться. */
	private static void questShun(Hunter hunter, long now)
	{
		hunter.questShun = hunter.spot;
		hunter.questShunUntil = now + NO_WAY;
	}

	/** Дойдёт ли ногами: близко, и ещё не проверено, что дороги нет. */
	private static boolean walks(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		final double distance = player.calculateDistance2D(spot.entry);
		if (distance > WALK_TRAVEL)
		{
			return false;
		}
		final Long since = hunter.noWay.get(spot);
		if ((since != null) && ((now - since) < NO_WAY))
		{
			return false;
		}
		return !PhantomCompat.isInTown(player) || (PhantomHuntersConfig.HUNTER_TOWN_ROADS ? !PhantomTownRoads.closed(player, spot) : distance <= WALK_RANGE);
	}

	/** @return во что обойдётся дорога: 0 — ногами или даром, −1 — билет не по карману ему или его пачке */
	private static long roadCost(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		if (!PhantomFares.enabled() || walks(hunter, player, spot, now))
		{
			return 0;
		}
		return PhantomFares.covers(player, spot.entry) ? PhantomFares.ticket(player, spot.entry) : -1;
	}

	/** Места по карману; из них — без тех, куда билет дороже трети захода, пока есть дешевле. */
	private List<HuntSpot> affordable(Player player, List<HuntSpot> places)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (!PhantomFares.enabled() || (hunter == null) || PhantomFares.free(player))
		{
			return places;
		}
		final long now = System.currentTimeMillis();
		return PhantomFares.choose(places, spot -> roadCost(hunter, player, spot, now), PhantomFares.limit(hunter.haul, player.getLevel()));
	}

	/** Возвращаться ли на свой спот: по карману и не дороже трети захода. Не хватает — в городе сперва сдаёт торговцу, что лежит в сумке; ради дороги, которая и так дорога, не сдаёт. */
	private static boolean returns(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		final long cost = roadCost(hunter, player, spot, now);
		if (cost == 0)
		{
			return true;
		}
		return (PhantomFares.ticket(player, spot.entry) <= PhantomFares.limit(hunter.haul, player.getLevel())) && ((cost > 0) || (sellTrip(hunter, player, spot.entry) && PhantomFares.covers(player, spot.entry)));
	}

	/** В городе сдаёт торговцу из сумки ровно на билет. Выручка — не доход с охоты. */
	private static boolean sellTrip(Hunter hunter, Player player, Location to)
	{
		if (!PhantomFares.enabled() || !PhantomCompat.isInTown(player))
		{
			return false;
		}
		final boolean enough = PhantomHunterOutfit.sellForTrip(player, hunter.unsold, PhantomFares.ticket(player, to));
		hunter.lastAdena = player.getAdena();
		return enough;
	}

	/** Ему добавили на билет: и это не доход с охоты. */
	void lent(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			hunter.lastAdena = player.getAdena();
		}
	}

	/** Касса выдала ему плату, выручку или вернула взнос ({@link PhantomEscrow#payOut}): и это не доход с охоты. Поднятое с прошлого тика им остаётся. */
	void paid(Player player, long amount)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter != null) && (hunter.lastAdena >= 0))
		{
			hunter.lastAdena += amount;
		}
	}

	/**
	 * Пачка летит без тех, кому не хватает на билет: ведущий говорит об этом в пати. Кто ещё в общем походе по городу, решит за себя сам ({@link #townWithPack}).
	 * @param all отпустить и их
	 */
	void leaveBehind(Player leader, List<Player> late, boolean all)
	{
		final long now = System.currentTimeMillis();
		PhantomCompanionManager.partySayAsIs(leader, PhantomSpeech.format("на гейткипера не хватает: %s. летим пока без них", String.join(", ", late.stream().map(Player::getName).toList())));
		for (Player member : late)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + member.getName() + " (" + member.getAdena() + " adena) cannot pay the gatekeeper and stays behind " + leader.getName() + ".");
			if (all || !PhantomPackTown.travels(member))
			{
				PhantomPackTown.returned(member);
				PhantomHunterParty.getInstance().pull(member, now);
			}
		}
	}

	/** Живой в пати, а дальше пешке не на что: говорит почему и расходится, а не пропадает молча. */
	private static void forsake(Hunter hunter, Player player, long now)
	{
		hunter.guestSpot = null;
		hunter.spot = null;
		PhantomCompanionManager.partySay(player, "мне на гейткипера не хватает, дальше без меня. спасибо за кач");
		PhantomHunterParty.getInstance().part(player, NO_FARE, now);
	}

	/** Остаётся с живым рядом, раз дальше не на что. Повторяет не чаще раза в пять минут. */
	private static void tellPoor(Hunter hunter, Player player, long now)
	{
		if ((now - hunter.poorSaid) >= POOR_SAY)
		{
			hunter.poorSaid = now;
			PhantomCompanionManager.partySay(player, "мне на гейткипера не хватает, пока покачаемся рядом");
		}
	}

	/**
	 * Мест своего уровня, куда он дойдёт или долетит, нет. По порядку: из поля — в город, как свитком возврата; сдать торговцу, что лежит в сумке; место попроще, где заработает на билет;
	 * последнее — продать вещь с себя. Пачка пешек, где не хватает кому-то, расходится: каждый выбирает по своему кошельку. От живого в пати не уходит: ищет рядом, а некуда — говорит почему и прощается.
	 * @param avoid отсюда он и уходит
	 */
	private HuntSpot poorSpot(Hunter hunter, Player player, HuntSpot avoid, long now)
	{
		final boolean human = PhantomHunterLoot.hasHumanParty(player);
		if (player.isInParty() && PhantomHunterParty.getInstance().isLeader(player) && !human)
		{
			PhantomHunterParty.getInstance().part(player, "на дорогу хватает не всем", now);
			return null;
		}
		final boolean town = PhantomCompat.isInTown(player);
		if (!town && !human)
		{
			if (avoid != null)
			{
				hunter.badSpot = avoid;
				hunter.badUntil = now + NO_WAY;
				hunter.spot = null;
			}
			goToTown(hunter, player, now, "no money for the gatekeeper");
			return null;
		}
		final int shy = shy(hunter, now);
		final List<HuntSpot> low = new ArrayList<>();
		HuntSpot own = null;
		long need = Long.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot == avoid) || (spot.level > (player.getLevel() - shy)) || PhantomHardSpots.avoid(player, spot, now))
			{
				continue;
			}
			low.add(spot);
			if (!outgrown(spot, player.getLevel(), shy, hunter.template) && !spot.isStarter())
			{
				final long ticket = PhantomFares.ticket(player, spot.entry);
				if (ticket < need)
				{
					need = ticket;
					own = spot;
				}
			}
		}
		if ((own != null) && sellTrip(hunter, player, own.entry))
		{
			final HuntSpot paid = pickSpot(player, avoid);
			if (paid != null)
			{
				return paid;
			}
		}
		final HuntSpot best = earnPlace(player, PhantomFares.choose(low, spot -> roadCost(hunter, player, spot, now), 0));
		if (best != null)
		{
			hunter.earnSpot = best;
			hunter.earnCheckAt = now + EARN_CHECK;
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") has " + player.getAdena() + " adena, not enough for the gatekeeper: earns at " + best.name + " (мобы " + best.min + "-" + best.max + ").");
			if (human)
			{
				tellPoor(hunter, player, now);
			}
			return best;
		}
		if (!town && (hunter.spot != null))
		{
			// С живым в поле: никуда не дойти — остаются, где были.
			hunter.earnSpot = hunter.spot;
			hunter.earnCheckAt = now + EARN_CHECK;
			tellPoor(hunter, player, now);
			return null;
		}
		if (town && (own != null) && PhantomHunterOutfit.sellOwn(player, need))
		{
			hunter.lastAdena = player.getAdena();
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") sells an own piece to pay the gatekeeper.");
			return pickSpot(player, avoid);
		}
		if (human)
		{
			forsake(hunter, player, now);
			return null;
		}
		if (hunter.guest && ((now - hunter.poorSaid) >= POOR_SAY))
		{
			hunter.poorSaid = now;
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ", guest) cannot pay the gatekeeper with " + PhantomGuests.purse(player) + " of " + player.getAdena() + " adena, waits.");
			player.sendMessage(PhantomSpeech.en() ? "Your character cannot afford the gatekeeper: the money you allowed it to spend is gone. It waits in town. Raise the limit or take control with .pilot." : "Герою не на что лететь дальше: деньги, которые ему можно тратить, кончились. Он ждёт в городе. Подними долю в настройках или возьми управление: .pilot.");
		}
		// Ни дойти, ни продать: просит у прохожих (PhantomFavors) и пробует снова.
		hunter.poorUntil = now + EARN_CHECK;
		return null;
	}

	/** Где подработать: из самых дешёвых по дороге — свободное, одно из старших. Все заняты — туда, где на охотника больше мобов: бедные не сбиваются в кучу. */
	private HuntSpot earnPlace(Player player, List<HuntSpot> cheap)
	{
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final List<HuntSpot> free = cheap.stream().filter(spot -> crowd.applyAsInt(spot) < PhantomHuntersConfig.HUNTERS_PER_SPOT).sorted(Comparator.comparingInt((HuntSpot spot) -> -spot.level)).limit(NEAREST_CHOICE).toList();
		return free.isEmpty() ? PhantomSpotLoad.choose(cheap, spot -> HuntSpotData.getInstance().mobsAround(spot) / (crowd.applyAsInt(spot) + 1.0), Rnd::get) : free.get(Rnd.get(free.size()));
	}

	/** Самопроверка FARES: дела в городе сделаны, спота нет — на кач. */
	void leaveTown(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			hunter.spot = null;
			hunter.poorUntil = 0;
			backToHunt(hunter, player);
		}
	}

	/** Подрабатывал на месте попроще и набрал на дорогу — дальше на своё. */
	private void earned(Hunter hunter, Player player, long now)
	{
		if (hunter.earnSpot == null)
		{
			return;
		}
		if ((hunter.spot != null) && (hunter.spot != hunter.earnSpot))
		{
			hunter.earnSpot = null;
		}
		else if ((now >= hunter.earnCheckAt) && onSpot(hunter) && !player.isInCombat())
		{
			hunter.earnCheckAt = now + EARN_CHECK;
			if (pickSpot(player, hunter.spot) != null)
			{
				hunter.earnSpot = null;
				hunter.spot = null;
			}
		}
	}

	/** Билет не по карману и у самого гейткипера: этот спот пока не для него. Из поля — в город, как свитком возврата. */
	private static void broke(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " cannot pay the gatekeeper " + PhantomFares.ticket(player, spot.entry) + " to " + spot.name + " (" + player.getAdena() + " adena).");
		final boolean guest = toGuest(hunter, player);
		clearGatekeeper(hunter);
		hunter.noWay.values().removeIf(since -> (now - since) >= NO_WAY);
		hunter.noWay.put(spot, now);
		hunter.walkBackUntil = 0;
		hunter.leapSince = 0;
		hunter.leapPays = false;
		hunter.leftTown = false;
		hunter.spot = null;
		if (guest)
		{
			forsake(hunter, player, now);
		}
		// Живого в поле не бросает: место рядом найдёт poorSpot.
		else if (!PhantomCompat.isInTown(player) && !PhantomHunterLoot.hasHumanParty(player))
		{
			goToTown(hunter, player, now, "no money for the gatekeeper");
		}
	}

	/**
	 * Телепорт на этот спот (у гейткипера, с платой выше {@code MaxFreeTeleportLevel}); в городе — сначала бегом к гейткиперу.
	 */
	private static void moveToSpot(Hunter hunter, Player player, HuntSpot spot)
	{
		hunter.spot = spot;
		hunter.roams = 0;
		hunter.leapSince = 0;
		hunter.leapPays = false;
		hunter.lastActive = System.currentTimeMillis();
		hunter.spotSince = hunter.lastActive;
		hunter.spotExp = PhantomWorldTime.natural(player);
		stop(player);
		if (player.isSitting())
		{
			player.standUp();
		}
		LOGGER.fine(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") goes to " + spot + ".");
		final Party party = player.getParty();
		rememberPack(hunter, player, spot);
		if (party != null)
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") leads " + party.getMemberCount() + " to " + spot.name + " (мобы " + spot.min + "-" + spot.max + "), " + (PhantomPacks.deadly(spot) ? "closed for one: " : "open for anybody: ") + PhantomPacks.why(player, spot) + ".");
		}
		travel(hunter, player, spot);
	}

	/**
	 * Телепорт на спот (патч 0027): в городе — как живой, бегом к ближайшему гейткиперу и телепорт у него ({@link #gatekeeper}); вне города или гейткипера рядом нет — с места.
	 */
	private static void travel(Hunter hunter, Player player, HuntSpot spot)
	{
		clearGatekeeper(hunter);
		final boolean town = PhantomCompat.isInTown(player);
		// Вне города и спот не дальше WALK_TRAVEL — ногами (патч 0030): смена спота стратегом, новый спот после входа в мир.
		final int distance = (int) player.calculateDistance2D(spot.entry);
		if (!town && (distance <= WALK_TRAVEL))
		{
			hunter.walkBackUntil = System.currentTimeMillis() + walkTime(distance);
			if (startWalk(hunter, player, spot, false))
			{
				return;
			}
			// Ногами туда не пройти (другой ярус, пещера, остров) — телепорт, а не бег до таймаута.
			PhantomTrouble.noWay(player, spot.entry, spot.name);
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " has no way on foot to " + spot.name + " (" + distance + "), teleports.");
		}
		// Из города недалеко — тоже ногами. Дорогу ищет свой поток: ответ разберёт gatekeeper.
		if (town && PhantomHuntersConfig.HUNTER_TOWN_ROADS && (distance <= WALK_TRAVEL))
		{
			hunter.road = PhantomTownRoads.ask(player, spot);
			if (hunter.road != null)
			{
				hunter.gatekeeperSpot = spot;
				hunter.gatekeeperUntil = System.currentTimeMillis() + ROAD_WAIT;
				return;
			}
		}
		toGatekeeper(hunter, player, spot, town);
	}

	/** Дорога из города посчитана: ногами, а нет её — к гейткиперу. */
	private static void leaveTown(Hunter hunter, Player player, long now)
	{
		if (!hunter.road.isDone() && (now < hunter.gatekeeperUntil))
		{
			return;
		}
		final HuntSpot spot = hunter.gatekeeperSpot;
		final List<Location> road = hunter.road.getNow(null);
		clearGatekeeper(hunter);
		if (road == null)
		{
			toGatekeeper(hunter, player, spot, true);
			return;
		}
		setOut(hunter, player, spot, road, true);
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " walks to " + spot.name + " (мобы " + spot.min + "-" + spot.max + ", " + (int) player.calculateDistance2D(spot.entry) + ", маршрут " + road.size() + ", дорога " + PhantomTownRoads.length(player.getX(), player.getY(), road) + ") from town.");
	}

	private static void toGatekeeper(Hunter hunter, Player player, HuntSpot spot, boolean town)
	{
		if (hunter.red != 0)
		{
			leap(hunter, player, spot, System.currentTimeMillis());
			return;
		}
		final Npc gatekeeper = town ? PhantomGates.nearest(player) : null;
		if (gatekeeper == null)
		{
			if (town)
			{
				fly(hunter, player, spot);
				return;
			}
			hunter.leapPays = true;
			leap(hunter, player, spot, System.currentTimeMillis());
			return;
		}

		hunter.gatekeeperSpot = spot;
		hunter.gatekeeperRisky = PhantomPacks.avoid(player, spot);
		hunter.gatekeeperAt = PhantomGates.stand(player, gatekeeper);
		hunter.gatekeeperUntil = System.currentTimeMillis() + GATEKEEPER_TIMEOUT;
		hunter.walkTurn = 0;
		hunter.walkLastDistance = player.calculateDistance2D(hunter.gatekeeperAt);
		// Остаток маршрута с прошлого захода в этот же город начинался в другом месте.
		ROUTES.remove(player.getObjectId());
		player.setRunning();
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " runs to gatekeeper " + gatekeeper.getName() + " (" + (int) player.calculateDistance2D(gatekeeper) + ") for " + spot.name + ".");
		// По маршруту (раздел 4.30); маршрута нет — отрезками с обходом поворотами (патч 0046).
		if (!runRoute(player, hunter.gatekeeperAt, hunter) && !flyWithoutWay(hunter, player))
		{
			runTo(player, hunter.gatekeeperAt);
		}
	}

	/**
	 * Перелёт на спот. Поход к гейткиперу закрыт до платы: второй раз за ту же дорогу не спишется.
	 */
	private static void fly(Hunter hunter, Player player, HuntSpot spot)
	{
		clearGatekeeper(hunter);
		stop(player);
		if (!payTrip(player, spot.entry) && !((sellTrip(hunter, player, spot.entry) || PhantomFares.borrow(player, spot.entry)) && payTrip(player, spot.entry)))
		{
			broke(hunter, player, spot, System.currentTimeMillis());
			return;
		}
		land(hunter, player, spot, System.currentTimeMillis());
	}

	/**
	 * Пешего пути к далёкому гейткиперу нет вовсе (внешние острова Хейна): не тыкаться в берег до таймаута, а заплатить один раз и улететь с места.
	 * @return улетел
	 */
	private static boolean flyWithoutWay(Hunter hunter, Player player)
	{
		final Route route = ROUTES.get(player.getObjectId());
		final int distance = (int) player.calculateDistance2D(hunter.gatekeeperAt);
		if ((route == null) || (route.points != null) || (route.replans > 0) || (distance <= MOVE_STEP))
		{
			return false;
		}
		if (closedMeanwhile(hunter, player))
		{
			return true;
		}
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " has no way on foot to the gatekeeper (" + distance + "), teleports.");
		fly(hunter, player, hunter.gatekeeperSpot);
		return true;
	}

	/**
	 * Пока он бежал к гейткиперу, место закрыли чужие смерти ({@link PhantomLandings}): за перелёт не платит, следующий тик выберет другое.
	 */
	private static boolean closedMeanwhile(Hunter hunter, Player player)
	{
		if (hunter.gatekeeperRisky || toGuest(hunter, player) || !PhantomPacks.avoid(player, hunter.gatekeeperSpot))
		{
			return false;
		}
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " changes mind, " + hunter.gatekeeperSpot.name + " got too dangerous.");
		clearGatekeeper(hunter);
		hunter.spot = null;
		return true;
	}

	/**
	 * Бежит к гейткиперу: добежал — телепорт на спот у него; застрял дольше {@link #GATEKEEPER_TIMEOUT} — телепорт с места.
	 * Встал и не приблизился с прошлой команды — следующий отрезок с поворотом из {@link #WALK_TURNS}, как в дороге на спот (патч 0046): в Глудио прямую от точек
	 * респа к Bella режет препятствие около (-13750, 122940), путь по геодате Mobius оттуда не находит, и охотник стоял у стены до таймаута.
	 */
	private static void gatekeeper(Hunter hunter, Player player, long now)
	{
		if (hunter.detour != null)
		{
			finishDetour(hunter, player, now);
			return;
		}
		if (hunter.road != null)
		{
			leaveTown(hunter, player, now);
			return;
		}
		final HuntSpot spot = hunter.gatekeeperSpot;
		final double distance = player.calculateDistance2D(hunter.gatekeeperAt);
		final boolean reached = (distance <= GATEKEEPER_REACH) && PhantomGates.sameFloor(player, hunter.gatekeeperAt);
		if (!reached && (now < hunter.gatekeeperUntil))
		{
			if (!player.isMoving())
			{
				player.setRunning();
				if (runRoute(player, hunter.gatekeeperAt, hunter) || flyWithoutWay(hunter, player))
				{
					return;
				}
				turnToGate(hunter, player, distance);
			}
			return;
		}

		if (closedMeanwhile(hunter, player))
		{
			return;
		}
		if (!reached)
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " did not reach the gatekeeper (" + (int) distance + "), teleports.");
		}
		fly(hunter, player, spot);
	}

	/** Маршрута к гейткиперу нет: отрезок прямо, а без прогресса — с поворотом. */
	private static void turnToGate(Hunter hunter, Player player, double distance)
	{
		if (distance < (hunter.walkLastDistance - 50))
		{
			hunter.walkTurn = 0;
		}
		else
		{
			hunter.walkTurn++;
		}
		hunter.walkLastDistance = distance;
		runTo(player, hunter.gatekeeperAt, WALK_TURNS[hunter.walkTurn % WALK_TURNS.length]);
	}

	/**
	 * Лидер рейда (раздел 4.32): AutoPlay — стоп, бафы, как перед качем; дорогу и поход забыть.
	 */
	void raidStarts(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			hunter.walkBackUntil = 0;
			hunter.leftTown = false;
			hunter.walkRoute = null;
			clearGatekeeper(hunter);
			hunter.choice = null;
		}
		stop(player);
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
		if (player.isSitting())
		{
			player.standUp();
		}
		raidBuff(player);
	}

	/** Рейд (раздел 4.32): к набору баффера — шаманские чанты и дары, воину и магу свои (уровни — из схем-баффера, мод 0004). */
	private static final int[] RAID_FIGHTER_BUFFS =
	{
		1363, // Chant of Victory
		1251, // Chant of Fury
		1253, // Chant of Rage
		1007, // Chant of Battle
		1009, // Chant of Shielding
		1310, // Chant of Vampiric
		1308, // Chant of Predator
		1309, // Chant of Eagle
		4700, // Gift of Queen
		4699, // Blessing of Queen
		1388, // Greater Might
		1389, // Greater Shield
		915, // Dance of Berserker
	};
	private static final int[] RAID_MAGE_BUFFS =
	{
		1413, // Magnus' Chant
		1009, // Chant of Shielding
		1006, // Chant of Fire
		1002, // Flame Chant
		4703, // Gift of Seraphim
		4702, // Blessing of Seraphim
		1389, // Greater Shield
		915, // Dance of Berserker
	};

	/**
	 * Бафы участнику рейда: набор баффера ({@link #buff}) и рейдовые — чанты шамана и дары (замечание автора 2026-10-21: «все баффы: с танцами песнями шаманскими?»).
	 */
	static void raidBuff(Player player)
	{
		buff(player);
		final SchemeBufferTable table = SchemeBufferTable.getInstance();
		for (int skillId : PhantomHunterOutfit.caster(player) ? RAID_MAGE_BUFFS : RAID_FIGHTER_BUFFS)
		{
			final BuffSkillHolder holder = table.getAvailableBuff(skillId);
			final Skill skill = holder == null ? null : SkillData.getInstance().getSkill(skillId, holder.getLevel());
			if (skill != null)
			{
				skill.applyEffects(player, player);
			}
		}
	}

	/**
	 * Участник рейда из города или лавки: свернуть лавку, забыть дела в городе и дорогу — дальше он в пати лидера (приём в пати ждёт фазу кача).
	 */
	void prepareForRaid(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter == null) || (hunter.phase == Phase.PARTY))
		{
			return;
		}
		closeStore(hunter, player);
		hunter.phase = Phase.HUNT;
		hunter.shop = null;
		hunter.afkUntil = 0;
		hunter.walkBackUntil = 0;
		hunter.leftTown = false;
		clearGatekeeper(hunter);
		hunter.choice = null;
	}

	/**
	 * Билет до места — охотнику и пешкам, которых он ведёт. С {@code HunterRealFares} ({@link PhantomFares}, раздел 4.244) — по цене гейткипера, без ключа — {@link #payTeleport}, сколько есть.
	 * @return заплачено, можно лететь; {@code false} — не хватает, не списано ничего
	 */
	static boolean payTrip(Player player, Location to)
	{
		if (PhantomFares.enabled())
		{
			return PhantomFares.pay(player, to);
		}
		payTeleport(player);
		return true;
	}

	/**
	 * Телепорт у гейткипера: до {@code MaxFreeTeleportLevel} из Player.ini включительно — бесплатно, как у живых (40, у Essence — 75); дальше —
	 * {@link PhantomHuntersConfig#HUNTER_TELEPORT_FEE} (сколько есть).
	 */
	private static void payTeleport(Player player)
	{
		if (!teleportFree(player))
		{
			final long fee = Math.min(PhantomGuests.purse(player), PhantomHuntersConfig.HUNTER_TELEPORT_FEE);
			if ((fee > 0) && PhantomCompat.reduceAdena(player, ItemProcessType.FEE, fee, player, false))
			{
				// Для замеров расходов можно включить только этот журнал, без остальных сообщений FINE.
				java.util.logging.Logger.getLogger(PhantomHunterManager.class.getName() + ".fees").fine(() ->
					PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " paid teleport fee: " + fee + " adena.");
			}
		}
	}

	/**
	 * @return телепорт у гейткипера охотнику сейчас даром: уровень не выше {@code MaxFreeTeleportLevel} или {@code HunterTeleportFee = 0} (мозгам — {@code teleportFree})
	 */
	static boolean teleportFree(Player player)
	{
		return (player.getLevel() <= PlayerConfig.MAX_FREE_TELEPORT_LEVEL) || (PhantomHuntersConfig.HUNTER_TELEPORT_FEE <= 0);
	}

	private HuntSpot pickSpot(Player player, HuntSpot avoid)
	{
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final int level = player.getLevel();
		// До HOME_LEVEL — сначала родная зона расы, даже с допуском по уровню пошире (у гномов, например, нет спотов 1–7 уровня), потом весь мир.
		if (level < HOME_LEVEL)
		{
			final HuntSpot home = pickSpot(player, avoid, HOME_REGIONS.get(player.getRace()), 4, false, crowd);
			if (home != null)
			{
				return home;
			}
			return pickSpot(player, avoid, null, 6, false, crowd);
		}
		// Дальше — мир (патч 0039): свободное место вне стартовых зон, мобы не выше трёх уровней своего; нет такого — как раньше, со стартовыми зонами.
		HuntSpot world = pickSpot(player, avoid, null, 3, true, crowd);
		if ((world == null) && PhantomHuntersConfig.HUNTER_SPOT_LOAD)
		{
			world = leastLoaded(player, avoid, crowd);
		}
		final HuntSpot any = world != null ? world : pickSpot(player, avoid, null, 6, false, crowd);
		return any != null ? any : quietest(player, avoid);
	}

	/**
	 * Свободных мест своего уровня нет ({@link PhantomSpotLoad}): туда, где на охотника остаётся больше мобов.
	 */
	private HuntSpot leastLoaded(Player player, HuntSpot avoid, ToIntFunction<HuntSpot> crowd, Hunter leaving, long now)
	{
		final int shy = shy(player);
		final int level = player.getLevel() - shy;
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		final int below = template == null ? 3 : template.isCautious() ? 4 : template.isReckless() ? 2 : 3;
		final int above = template == null ? 0 : template.isCautious() ? -1 : template.isReckless() ? 2 : 0;
		final String role = HuntSpotData.role(player);
		// У новичка выбор только в той же зоне. Остальные, как при обычной раскладке, уже ушли из стартовых зон.
		final boolean local = (leaving != null) && (player.getLevel() < HOME_LEVEL);
		final List<HuntSpot> fitting = new ArrayList<>();
		final List<HuntSpot> fair = new ArrayList<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot != avoid) && !outgrown(spot, player.getLevel(), shy, template) && (local ? spot.region.equals(avoid.region) : !spot.isStarter()) && (spot.level >= (level - below - LOAD_TOLERANCE)) && (spot.level <= (level + above + LOAD_TOLERANCE)) && !PhantomHardSpots.avoid(player, spot, now) && !PhantomPacks.deadly(player, spot))
			{
				if ((leaving != null) && !freshPlace(leaving, spot, now))
				{
					continue;
				}
				fitting.add(spot);
				if (!spot.against(role))
				{
					fair.add(spot);
				}
			}
		}
		return PhantomSpotLoad.choose(affordable(player, fair.isEmpty() ? fitting : fair), spot -> share(spot, crowd), Rnd::get);
	}

	/** Сколько мобов вокруг места достанется ему, если делить на всех. */
	private static double share(HuntSpot spot, ToIntFunction<HuntSpot> crowd)
	{
		return HuntSpotData.getInstance().mobsAround(spot) / (crowd.applyAsInt(spot) + 1.0);
	}

	private HuntSpot leastLoaded(Player player, HuntSpot avoid, ToIntFunction<HuntSpot> crowd)
	{
		return leastLoaded(player, avoid, crowd, null, System.currentTimeMillis());
	}

	/** Соседний вход в ту же толпу не поможет. Не возвращаемся на предыдущий пустой спот и туда, откуда едва ушли живыми. */
	private static boolean freshPlace(Hunter hunter, HuntSpot spot, long now)
	{
		if (((spot == hunter.badSpot) && (now < hunter.badUntil)) || ((spot == hunter.questShun) && (now < hunter.questShunUntil)))
		{
			return false;
		}
		final HuntSpot previous = hunter.pace.previous(now);
		final PhantomSpotFloors floors = PhantomHuntersConfig.HUNTER_SPOT_FLOORS ? HuntSpotData.getInstance().floors() : null;
		return !HuntSpotData.near(floors, hunter.spot, spot) && ((previous == null) || !HuntSpotData.near(floors, previous, spot));
	}

	/** Перехватывают мобов у самого входа: охотник без дела не стоит, но опыта почти нет. Место меняет одиночка или лидер пати пешек. */
	private boolean leavePoorSpot(Hunter hunter, Player player, long now)
	{
		final PhantomSpotPace pace = hunter.pace;
		if (!PhantomHuntersConfig.HUNTER_SPOT_LOAD || !onSpot(hunter) || hunter.guest || (hunter.red != 0) || (hunter.spot == hunter.earnSpot)
			|| (player.getInstanceId() != 0) || PhantomSpotDispute.getInstance().busy(player)
			|| (player.isInParty() && (!PhantomHunterParty.getInstance().isLeader(player) || PhantomHunterLoot.hasHumanParty(player))))
		{
			pace.pause();
			return false;
		}
		// Выскочил за мобом за край: счёт стоит, а не начинается заново. На малых местах такое каждую минуту. Ушёл надолго — счёт сбросится сам.
		if (player.calculateDistance2D(hunter.spot.entry) > (hunter.spot.radius * 1.3))
		{
			return false;
		}
		final long exp = PhantomWorldTime.natural(player);
		final double usual = PhantomSpotWeights.usual(hunter.spot, player.getLevel());
		if (!pace.poor(hunter.spot, hunter.spotSince, player.getLevel(), player.isInParty(), exp, usual, now, hunter.order))
		{
			return false;
		}
		if (player.isSitting() || player.isInCombat() || player.isAttackingNow() || player.isCastingNow() || partyAttacked(player))
		{
			return false;
		}
		final Party party = player.getParty();
		if ((party != null) && (!party.isLeader(player) || party.getMembers().stream().anyMatch(member -> member.isDead() || member.isInCombat() || member.isAttackingNow() || member.isCastingNow())))
		{
			return false;
		}
		pace.tried(now);
		final ExperienceData levels = ExperienceData.getInstance();
		if ((player.getExp() >= (levels.getExpForLevel(levels.getMaxLevel()) - 1)) || PhantomLifecycle.getInstance().blocked(player) || PhantomPact.waits(player.getName())
			|| PhantomOutcast.child(player) || leavesSoon(player, now) || engaged(player) || PhantomPartyLead.waits(player) || PhantomPackTown.travels(player)
			|| PhantomSorties.getInstance().leads(player) || !PhantomRealQuests.places(player, now).isEmpty())
		{
			return false;
		}
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final HuntSpot next = leastLoaded(player, hunter.spot, crowd, hunter, now);
		// Тесно везде: менять своё место на такое же или худшее незачем.
		if ((next == null) || ((share(next, crowd) < PhantomSpotLoad.ENOUGH) && (share(next, crowd) <= share(hunter.spot, crowd))))
		{
			return false;
		}
		// Уезжает отсюда: что набрал по квесту, сперва сдаст. Вернётся — место пересмотрит заново.
		if (((now - hunter.lastTown) >= REAL_QUEST_TRIP) && PhantomRealQuests.parting(player, now))
		{
			goToTown(hunter, player, now, "a quest before leaving");
			return true;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " leaves " + hunter.spot.name + " for " + next.name + ": low yield, " + pace.gained(exp) + " exp in " + pace.minutes() + " min, a mob here " + Math.round(usual) + ".");
		pace.left(now);
		moveToSpot(hunter, player, next);
		return true;
	}

	/** Стратегу: почему не поехал. */
	static final String NO_FARE = "на гейткипера не хватает адены";
	/** Столько своих мест у патилидера, и в таком проценте походов он выбирает из них. */
	private static final int PACK_OWN_PLACES = 3;
	private static final int PACK_OWN_PLACE = 75;

	/**
	 * Место для пачки патилидера: одному там делать нечего, а этой пачке по силам. Из трёх самых тяжёлых — любое: так он похож на себя, но не ходит по кругу.
	 */
	private HuntSpot packSpot(Hunter hunter, Player player, long now)
	{
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final int level = player.getLevel();
		final List<HuntSpot> known = new ArrayList<>();
		final List<HuntSpot> places = new ArrayList<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot.level >= (level - 5)) && (spot.level <= (level + 3)) && !spot.isStarter() && PhantomPacks.needsPack(spot))
			{
				known.add(spot);
				if ((spot != hunter.spot) && !PhantomPacks.deadly(player, spot) && !PhantomHardSpots.avoid(player, spot, now) && (crowd.applyAsInt(spot) == 0))
				{
					places.add(spot);
				}
			}
		}
		final List<HuntSpot> near = affordable(player, places);
		if (near.isEmpty() && dropPoor(player, places))
		{
			return packSpot(hunter, player, now); // состав другой — и места по силам другие
		}
		places.retainAll(near);
		if (places.isEmpty())
		{
			return null;
		}
		// Свои места (раздел 4.236): чаще всего он ведёт туда, где его знают.
		if (PhantomPackFame.enabled() && (Rnd.get(100) < PACK_OWN_PLACE))
		{
			final List<HuntSpot> own = PhantomRegulars.own(player.getName(), known, PACK_OWN_PLACES).stream().filter(places::contains).toList();
			if (!own.isEmpty())
			{
				return own.get(Rnd.get(own.size()));
			}
		}
		places.sort(Comparator.comparingDouble((HuntSpot spot) -> -PhantomSpotWeights.of(spot).total()));
		return places.get(Rnd.get(Math.min(3, places.size())));
	}

	/** Лететь некуда из-за чужих кошельков: до ближайшего по цене места, на которое хватает ведущему, — без тех, кому не хватает. */
	private boolean dropPoor(Player leader, List<HuntSpot> places)
	{
		final HuntSpot target = places.stream().filter(spot -> PhantomFares.affords(leader, spot.entry)).min(Comparator.comparingLong(spot -> PhantomFares.ticket(leader, spot.entry))).orElse(null);
		final List<Player> late = target == null ? List.of() : PhantomFares.late(leader, target.entry);
		if (late.isEmpty())
		{
			return false;
		}
		leaveBehind(leader, late, true);
		return late.stream().noneMatch(member -> member.isInParty() && (member.getParty() == leader.getParty()));
	}

	/** Самый дешёвый билет отсюда до места для пачки: без него звать незачем ({@link PhantomPackLeader}). Есть место, куда дойдут, или такого нет вовсе — 0. */
	long packFare(Player leader)
	{
		long least = Long.MAX_VALUE;
		for (HuntSpot spot : PhantomFares.enabled() ? HuntSpotData.getInstance().getSpots() : List.<HuntSpot> of())
		{
			if ((spot.level >= (leader.getLevel() - 5)) && (spot.level <= (leader.getLevel() + 3)) && !spot.isStarter() && PhantomPacks.needsPack(spot))
			{
				least = Math.min(least, leader.calculateDistance2D(spot.entry) <= WALK_TRAVEL ? 0 : PhantomFares.price(leader.getX(), leader.getY(), spot.entry));
			}
		}
		return least == Long.MAX_VALUE ? 0 : least;
	}

	/**
	 * Все подходящие споты — со стаей у входа ({@link PhantomPacks}): берётся тот, где она меньше. Без него он остался бы в городе без дела.
	 */
	private HuntSpot quietest(Player player, HuntSpot avoid)
	{
		final int shy = shy(player);
		final int level = player.getLevel() - shy;
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		final long now = System.currentTimeMillis();
		HuntSpot best = null;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot != avoid) && !outgrown(spot, player.getLevel(), shy, template) && !spot.isStarter() && (Math.abs(spot.level - level) <= 6) && ((best == null) || (PhantomPacks.risk(player, spot) < PhantomPacks.risk(player, best))) && ((hunter == null) || (roadCost(hunter, player, spot, now) >= 0)))
			{
				best = spot;
			}
		}
		return best;
	}

	/**
	 * @param region только эта зона или {@code null} — любая
	 * @param maxTolerance насколько расширять разброс уровня мобов
	 * @param skipHomes не брать места новичков ({@link HuntSpot#isStarter()}) и занятые места: {@code null}, если свободного вне стартовых зон нет
	 */
	private HuntSpot pickSpot(Player player, HuntSpot avoid, String region, int maxTolerance, boolean skipHomes, ToIntFunction<HuntSpot> crowd)
	{
		final long now = System.currentTimeMillis();
		final int shy = shy(player);
		final int level = player.getLevel() - shy;
		// Риск («Разум 2.0», шаг 6): обычный берёт мобов на 3 ниже и до своего уровня, осторожный — на 4 ниже и до уровня ниже своего, рисковый — на 2 ниже и до +2.
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		final int below = template == null ? 3 : template.isCautious() ? 4 : template.isReckless() ? 2 : 3;
		final int above = template == null ? 0 : template.isCautious() ? -1 : template.isReckless() ? 2 : 0;
		for (int tolerance = 0; tolerance <= maxTolerance; tolerance++)
		{
			final List<HuntSpot> fitting = new ArrayList<>();
			for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
			{
				// Перерос — не брать: иначе каждый тик телепорт на тот же спот (у тёмных эльфов дома споты только до 11-го).
				if ((spot != avoid) && !outgrown(spot, player.getLevel(), shy, template) && ((region == null) || spot.region.equals(region)) && (!skipHomes || !spot.isStarter()) && (spot.level >= (level - below - tolerance)) && (spot.level <= (level + above + tolerance))
					&& !PhantomHardSpots.avoid(player, spot, now))
				{
					fitting.add(spot);
				}
			}
			if (PhantomHuntersConfig.HUNTER_PATH_STATES && !fitting.isEmpty())
			{
				final Hunter me = _hunters.get(player.getName().toLowerCase());
				if ((me != null) && (me.emptySpot != null))
				{
					if (PhantomPath.State.EMPTY.expired(me.emptySince, System.currentTimeMillis()))
					{
						me.emptySpot = null;
					}
					else if (fitting.size() > 1)
					{
						// Это предпочтение: единственное подходящее место остаётся доступным.
						fitting.remove(me.emptySpot);
					}
				}
			}
			final List<HuntSpot> near = affordable(player, fitting);
			if (near.isEmpty())
			{
				continue;
			}

			// Свободные споты — в первую очередь.
			final List<HuntSpot> free = new ArrayList<>();
			for (HuntSpot spot : near)
			{
				if (crowd.applyAsInt(spot) < PhantomHuntersConfig.HUNTERS_PER_SPOT)
				{
					free.add(spot);
				}
			}
			// Одинокому лекарю милее нежить — но из свободных: заняты все такие места, идёт на обычное.
			final List<HuntSpot> open = free.isEmpty() ? near : free;
			final List<HuntSpot> choice = PhantomClassCards.places(player, open);
			final List<HuntSpot> fit = choice.size() < open.size() ? choice : near;

			final HuntSpot materials = PhantomScarcity.choose(player, fit, crowd);
			if (materials != null)
			{
				return materials;
			}

			if (PhantomRegulars.enabled())
			{
				final HuntSpot regular = PhantomRegulars.choose(player, fit, crowd);
				if (regular != null)
				{
					return regular;
				}
			}
			if (free.isEmpty() && skipHomes)
			{
				continue;
			}
			return HuntSpotData.choose(player, choice); // по роли из гайдов (docs/PHANTOMS.md, 4.147)
		}
		return null;
	}

	/**
	 * То же для целого выбора: охотники обходятся один раз, а не заново для каждого места. На полном мире выбор смотрит сотни мест.
	 */
	private ToIntFunction<HuntSpot> crowds(Player self)
	{
		final Hunter me = _hunters.get(self.getName().toLowerCase());
		final PhantomSpotFloors floors = PhantomHuntersConfig.HUNTER_SPOT_FLOORS ? HuntSpotData.getInstance().floors() : null;
		final Map<HuntSpot, Integer> taken = new IdentityHashMap<>();
		for (Hunter other : _hunters.values())
		{
			final HuntSpot spot = other.spot;
			if ((other != me) && (spot != null))
			{
				taken.merge(spot, 1, Integer::sum);
			}
		}
		final Map<HuntSpot, Integer> counted = new IdentityHashMap<>();
		return spot -> counted.computeIfAbsent(spot, key ->
		{
			int count = 0;
			for (Map.Entry<HuntSpot, Integer> entry : taken.entrySet())
			{
				if (HuntSpotData.near(floors, entry.getKey(), key))
				{
					count += entry.getValue();
				}
			}
			return count;
		});
	}

	/**
	 * Сколько охотников качается в этом месте: на этом споте или на соседнем ближе {@link #CROWD_RANGE} (патч 0039 — до него считались только на том же споте,
	 * и соседние споты одного поля заполнялись по два охотника каждый).
	 */
	private int crowd(HuntSpot spot, Player self)
	{
		final Hunter me = _hunters.get(self.getName().toLowerCase());
		final PhantomSpotFloors floors = PhantomHuntersConfig.HUNTER_SPOT_FLOORS ? HuntSpotData.getInstance().floors() : null;
		int count = 0;
		for (Hunter other : _hunters.values())
		{
			final HuntSpot taken = other.spot;
			if (other == me)
			{
				continue;
			}
			if ((taken != null) && HuntSpotData.near(floors, taken, spot))
			{
				count++;
			}
		}
		return count;
	}

	/**
	 * Бафы как у городского баффера: полный набор его роли, тот же, что у игрока на доске ({@link PhantomBufferSets#classGroup}).
	 * @return сколько бафов набора на нём после этого ({@link #buffsOn})
	 */
	private static int buff(Player player)
	{
		final String group = PhantomBufferSets.classGroup(player);
		final SchemeBufferTable table = SchemeBufferTable.getInstance();
		for (int skillId : table.getSkillsIdsByType(group))
		{
			final BuffSkillHolder holder = table.getAvailableBuff(group, skillId);
			final Skill skill = holder == null ? null : SkillData.getInstance().getSkill(skillId, holder.getLevel());
			if (skill != null)
			{
				skill.applyEffects(player, player);
			}
		}
		return buffsOn(player);
	}

	/**
	 * @return сколько бафов его набора ({@link PhantomBufferSets#classGroup}) сейчас на нём; песни и танцы не в счёт: без «Долгих бафов» они живут 2 минуты
	 */
	private static int buffsOn(Player player)
	{
		final String group = PhantomBufferSets.classGroup(player);
		final SchemeBufferTable table = SchemeBufferTable.getInstance();
		int count = 0;
		for (int skillId : table.getSkillsIdsByType(group))
		{
			final BuffSkillHolder holder = table.getAvailableBuff(group, skillId);
			final Skill skill = holder == null ? null : SkillData.getInstance().getSkill(skillId, holder.getLevel());
			if ((skill != null) && !skill.isDance() && player.isAffectedBySkill(skillId))
			{
				count++;
			}
		}
		return count;
	}

	/**
	 * Бафы держатся, как у игрока с доской Alt+B (раздел 4.139). Набор накладывается сразу при входе в мир, после города и после реса на месте; а раз в
	 * {@link #BUFF_CHECK} вне боя охотник смотрит, сколько бафов набора на нём осталось, и, если слетела четверть (сняли отменой, истекли на споте или в
	 * пати), перебафывается; если слетело меньше половины — не чаще {@link #REBUFF_GAP}. Четверть, а не любой баф: часть бафов набора перекрывает друг друга или не влезает в лимит, и
	 * их нет никогда. Песни и танцы не считаются ({@link #buffsOn}): без «Долгих бафов» они слетают через 2 минуты, и охотник бафался бы каждые 2 минуты
	 * (прогон 2026-11-06: 2062 перебафа за 17 минут на 368 охотников).
	 */
	private void keepBuffs(Hunter hunter, Player player, long now)
	{
		// С кармой доска закрыта и баффер не поможет: только свои бафы.
		final boolean free = PhantomSupport.freeBuffs() && (hunter.red == 0) && !hunter.guest;
		if (hunter.needBuff)
		{
			hunter.needBuff = false;
			hunter.buffPeak = free ? buff(player) : 0;
			hunter.buffCheckAt = now + BUFF_CHECK;
			hunter.rebuffAt = now + REBUFF_GAP;
			// Проклятое оружие истекло, пока он был вне игры: руки пусты.
			PhantomHunterOutfit.rearm(player);
			return;
		}
		if ((now < hunter.buffCheckAt) || player.isInCombat() || player.isCastingNow())
		{
			return;
		}
		hunter.buffCheckAt = now + BUFF_CHECK;
		if (!free)
		{
			// Баффера в городе и бафов на доске нет: свои бафы — на себя, а в пати бафает саппорт.
			// На бегу не кастует: сбил бы дорогу. Проверит снова, как только встанет.
			if ((hunter.phase == Phase.HUNT) && (player.isMoving() || PhantomSupport.buffSelf(player, now)))
			{
				hunter.buffCheckAt = now + OWN_BUFF_GAP;
			}
			return;
		}
		final int present = buffsOn(player);
		if ((present * 4) >= (hunter.buffPeak * 3))
		{
			hunter.buffPeak = Math.max(hunter.buffPeak, present);
			return;
		}
		// Слетело меньше половины — не чаще REBUFF_GAP; больше (рес без запроса, отмена) — сразу.
		if ((now < hunter.rebuffAt) && ((present * 2) >= hunter.buffPeak))
		{
			return;
		}
		hunter.rebuffAt = now + REBUFF_GAP;
		hunter.buffPeak = buff(player);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " rebuffs" + (hunter.phase == Phase.PARTY ? " in a party" : "") + ": " + present + " buffs left, " + hunter.buffPeak + " now.");
	}

	/** Новый заход в город или новый путь отменяет прежний гейт. Иначе по старому таймеру охотник платит за тот же перелёт ещё раз. */
	private static void clearGatekeeper(Hunter hunter)
	{
		hunter.gatekeeperSpot = null;
		hunter.gatekeeperAt = null;
		hunter.gatekeeperUntil = 0;
		hunter.detour = null;
		if (hunter.road != null)
		{
			hunter.road.cancel(false);
			hunter.road = null;
		}
	}

	// ---------- Город ----------

	/**
	 * @return первый сработавший повод для журнала или {@code null}, если охотник остаётся на споте
	 */
	private String townReason(Hunter hunter, Player player, long now)
	{
		// Записан на PvP-ивент — ждёт телепорта на арену на каче (раздел 4.33).
		if (PhantomEvents.getInstance().isBusy(player))
		{
			return null;
		}
		final long since = now - hunter.lastTown;
		if (since < TOWN_COOLDOWN)
		{
			return null;
		}
		// Победитель Олимпиады идёт в город к монументу забрать геройство (PhantomHeroClaim), с обычной безопасной паузой.
		if (PhantomHeroClaim.wantsTown(player, hunter.template, now))
		{
			return "hero claim";
		}

		if (PhantomHunterOutfit.outOfAmmo(player) && (!hunter.guest || PhantomHunterOutfit.canRestock(player)))
		{
			return "out of ammo";
		}
		// Ведёт вылазку клана: сумка и закупка подождут несколько минут, иначе отряд разойдётся на полпути.
		if (PhantomSorties.getInstance().leads(player))
		{
			return null;
		}
		// Ведёт пати: хлам, лавка и плановый заход подождут до её конца. Живьём 2026-12-24 пачки жили полторы минуты: ведущий уходил продавать, и все расходились.
		// За банками, кристаллами и от перегруза он уйдёт и сейчас, а с HunterPackTown — вместе со всеми. Рядовому в пачке повод нужен такой же.
		final boolean leads = player.isInParty() && ((hunter.phase == Phase.PARTY) || PhantomHunterParty.getInstance().isLeader(player));
		if (!leads && bagNeedsTown(hunter, player))
		{
			return "bag growth";
		}

		if (!leads && (since >= (PhantomHuntersConfig.HUNTER_TOWN_INTERVAL * 60000L)))
		{
			return "town interval";
		}

		if (since < TOWN_SOFT_COOLDOWN)
		{
			return null;
		}

		// Стартовый набор нового грейда ждёт (раздел 4.104): дорос до 20-го или 40-го — в город за ним, не дожидаясь обычного захода.
		if (!leads && PhantomHunterOutfit.kitWaiting(player, hunter.template))
		{
			return "starter kit";
		}

		// Призыватель без слуги и без кристаллов на призыв (раздел 4.55) — в город за ними, если хватит адены.
		if (PhantomSummoner.needsCrystals(player))
		{
			return "summon crystals";
		}

		// Риск («Разум 2.0», шаг 6): осторожный закупается раньше, рисковый — когда почти пусто.
		if ((PhantomHunterOutfit.suppliesLeft(player) < lowSupplies(hunter.template)) && PhantomHunterOutfit.canRestock(player))
		{
			return "low supplies";
		}

		// Ценный дроп — повод идти в город, только если нужна адена (лавка от нужды, патч 0035).
		return !leads && ((now - hunter.lastStoreSession) >= STORE_COOLDOWN) && reserveStoreTrip(hunter, player, now) ? "goods to sell" : null;
	}

	private static double lowSupplies(PhantomTemplate template)
	{
		return template.isCautious() ? CAUTIOUS_SUPPLIES : template.isReckless() ? RECKLESS_SUPPLIES : 0.2;
	}

	/** Не отправлять сотни охотников на одно место. Один обход за тик, с учётом тех, кто уже в городе ради лавки. */
	private int freeStoreTrips(long now)
	{
		if (_storeCheckAt != now)
		{
			_storeCheckAt = now;
			_freeStores = PhantomHuntersConfig.HUNTER_MAX_STORES - stores(true);
		}
		return _freeStores;
	}

	/** Пришедшему по другому делу тоже нужно место. Ранее занятое за собой повторно не вычитаем. */
	private boolean takeStorePlace(long now)
	{
		if (freeStoreTrips(now) <= 0)
		{
			return false;
		}
		_freeStores--;
		return true;
	}

	private boolean reserveStoreTrip(Hunter hunter, Player player, long now)
	{
		if (hunter.guest)
		{
			return false;
		}
		// При полном рынке даже не обходим инвентарь каждого претендента.
		if ((freeStoreTrips(now) <= 0) || (now < hunter.storeDearUntil) || PhantomHunterOutfit.storeGoods(player).isEmpty() || !PhantomMarket.needsStore(player, hunter.template))
		{
			return false;
		}
		if (planStore(hunter, player, now) == null)
		{
			hunter.storeDearUntil = now + STORE_DEAR_GAP;
			return false;
		}
		return takeStorePlace(now);
	}

	private static void rememberBag(Hunter hunter, Player player)
	{
		hunter.bagAfterTown = player.getInventory().getSize();
		hunter.slotsAfterTown = player.getInventory().getNonQuestSize();
		hunter.loadAfterTown = player.getCurrentLoad();
	}

	/**
	 * После разгрузки одни расходники и снаряжение могут весить больше половины лимита. Снова лететь из-за того же
	 * остатка незачем. Прежний порог действует сразу при первом пересечении, дальше — при росте на 5 % лимита
	 * (зазор по весу между разгрузкой и перегрузом), либо при заполнении сумки до предела.
	 */
	private static boolean newPressure(Hunter hunter, Player player)
	{
		final int slots = player.getInventory().getNonQuestSize();
		final int limit = player.getInventoryLimit();
		final long load = player.getCurrentLoad();
		final long maxLoad = player.getMaxLoad();
		final boolean bySlots = PhantomHunterLoot.pressured(slots, limit, 0, 0)
			&& (!PhantomHunterLoot.pressured(hunter.slotsAfterTown, limit, 0, 0) || pressureGrew(slots, hunter.slotsAfterTown, limit));
		final boolean byWeight = PhantomHunterLoot.pressured(0, 0, load, maxLoad)
			&& (!PhantomHunterLoot.pressured(0, 0, hunter.loadAfterTown, maxLoad) || pressureGrew(load, hunter.loadAfterTown, maxLoad));
		return bySlots || byWeight;
	}

	private static boolean pressureGrew(long current, long afterTown, long limit)
	{
		return (((current - afterTown) * 100) >= (limit * 5)) || ((current >= limit) && (afterTown < limit));
	}

	/**
	 * Сумка — повод для города, когда она почти полна ({@link PhantomHunterOutfit#bagFull}) и с прошлого города выросла на {@link #TOWN_BAG_GROWTH} лимита.
	 * Что город не берёт — товар для лавки у того, кому адена не нужна, вещи событий, которые NPC не покупает, — остаётся в сумке, и до 2026-10-29 такой охотник
	 * ходил в город каждую минуту: «nothing to do» или «сдал хлам на 50» (H5: Sova — 10 походов из 12 пустые, LunaTik, Vovan, Zloy; раздел 4.56).
	 */
	private static boolean bagNeedsTown(Hunter hunter, Player player)
	{
		if (hunter.guest)
		{
			// Вещи хозяина не продать: считается только нажитое, а ячеек у героя столько, сколько у живого.
			final int slots = player.getInventoryLimit();
			return ((player.getInventory().getSize() * 10) >= (slots * 7)) && ((player.getInventory().getSize() - hunter.bagAfterTown) >= Math.max(8, (int) (slots * TOWN_BAG_GROWTH)));
		}
		final int limit = PhantomHunterOutfit.bagLimit(player);
		final int growth = Math.max(1, Math.min((int) (limit * TOWN_BAG_GROWTH), (limit - hunter.bagAfterTown) / 2));
		return PhantomHunterOutfit.bagFull(player) && (player.getInventory().getSize() >= (hunter.bagAfterTown + growth));
	}

	private static void goToTown(Hunter hunter, Player player, long now, String reason)
	{
		stop(player);
		AutoUseTaskManager.getInstance().stopAutoUseTask(player);
		if (player.isSitting())
		{
			player.standUp();
		}

		// Как свиток возврата: в ближайший город. Герой хозяина за него платит, как в лавке.
		if (hunter.guest)
		{
			final long scroll = Math.min(PhantomGuests.purse(player), PhantomHunterOutfit.price(ESCAPE_SCROLL));
			if ((scroll > 0) && PhantomCompat.reduceAdena(player, ItemProcessType.FEE, scroll, player, false))
			{
				hunter.lastAdena = player.getAdena();
			}
		}
		player.teleToLocation(MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN), true);
		enterTown(hunter, player, now, reason);
	}

	// ---------- В город всей пачкой (раздел 4.242) ----------

	/**
	 * Ведущему или двоим пора в город — уходят все, и пати не распадается.
	 * @return ушли
	 */
	private boolean packToTown(Hunter hunter, Player player, long now)
	{
		if ((now < hunter.packTownAt) || !onSpot(hunter) || player.isCastingNow())
		{
			return false;
		}
		hunter.packTownAt = now + PACK_TOWN_LOOK;
		final List<Player> pawns = new ArrayList<>();
		final List<String> others = new ArrayList<>();
		pawns.add(player);
		for (Player member : player.getParty().getMembers())
		{
			final Hunter mate = member == player ? null : _hunters.get(member.getName().toLowerCase());
			if ((mate == null) || (mate.phase != Phase.PARTY) || member.isDead() || PhantomCompanionManager.living(member) || (member.getInstanceId() != player.getInstanceId()))
			{
				continue;
			}
			pawns.add(member);
			final String reason = packReason(mate, member, now);
			if (reason != null)
			{
				others.add(reason);
			}
		}
		final String own = packReason(hunter, player, now);
		final String reason = PhantomPackTownModel.reason(own, others);
		if (!PhantomPackTown.leaves(player, reason, own != null, !partyAttacked(player), now))
		{
			return false;
		}
		PhantomFarLife.getInstance().wake(player, "town");
		PhantomPackTown.begin(player, pawns, reason, own != null, now);
		// Город один на всех: тот, что ближе ведущему.
		final Location town = MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
		for (Player pawn : pawns)
		{
			final Hunter mate = _hunters.get(pawn.getName().toLowerCase());
			stop(pawn);
			AutoUseTaskManager.getInstance().stopAutoUseTask(pawn);
			pawn.abortCast();
			if (pawn.isSitting())
			{
				pawn.standUp();
			}
			pawn.teleToLocation(town, true);
			enterTown(mate, pawn, now, "with the pack");
		}
		return true;
	}

	/** Самопроверки PACKS и PACKCALLS: у него кончились сосы, а в городе он давно не был. */
	void emptyForTest(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			PhantomHunterOutfit.dropShotsForTest(player);
			hunter.lastTown = 0;
			hunter.packTownAt = 0;
		}
	}

	/** Повод, ради которого стоит вести в город всех: запас или перегруз, но не хлам и не лавка. */
	private String packReason(Hunter hunter, Player player, long now)
	{
		final String reason = townReason(hunter, player, now);
		final long since = now - hunter.lastTown;
		// Купить не на что: одиночка мотался бы за свой счёт, а здесь за каждый перелёт платят все. Без сосов он бьёт и так, а лучнику без стрел изредка дадут в долг.
		final boolean supplies = "low supplies".equals(reason) || "out of ammo".equals(reason);
		if ((reason != null) && (!supplies || PhantomHunterOutfit.restockHelps(player, lowSupplies(hunter.template)) || ("out of ammo".equals(reason) && (since >= PACK_LOAN))))
		{
			return reason;
		}
		return (since >= TOWN_COOLDOWN) && newPressure(hunter, player) ? "inventory pressure" : null;
	}

	/**
	 * Он в городе вместе с пачкой: сделал дела — к гейткиперу, там ждёт остальных. Пора назад — дела заканчивает сразу.
	 * @return дальше обычным городским правилам делать нечего
	 */
	private boolean townWithPack(Hunter hunter, Player player, PhantomPackTown.Stage stage, long now)
	{
		if (!hunter.choresDone)
		{
			if (stage == PhantomPackTown.Stage.BACK)
			{
				hunter.phaseUntil = Math.min(hunter.phaseUntil, now);
			}
			return false;
		}
		if (stage == PhantomPackTown.Stage.TOWN)
		{
			if (atPackGate(hunter, player, now))
			{
				PhantomPackTown.ready(player, now);
			}
			return true;
		}
		if (player.getParty().isLeader(player))
		{
			leadBack(hunter, player, now);
			return true;
		}
		final Player leader = player.getParty().getLeader();
		if (PhantomPackTown.travels(leader) || leader.isTeleporting() || leader.isDead() || departs(leader))
		{
			return true;
		}
		// Ушёл ногами — следом. Улетел — за ним, и за перелёт каждый платит сам, как одиночка.
		if (player.calculateDistance2D(leader) > PACK_FOLLOWS)
		{
			final Location at = new Location(leader.getX(), leader.getY(), leader.getZ());
			if (!payTrip(player, at) && !(sellTrip(hunter, player, at) && payTrip(player, at)))
			{
				// Ведущий его не ждёт: выходит и зарабатывает рядом с городом, как одиночка без денег (раздел 4.244).
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getAdena() + " adena) cannot pay the gatekeeper to follow " + leader.getName() + ".");
				PhantomCompanionManager.partySay(player, "на гейт так и не наскрёб, подработаю тут. дальше без меня");
				PhantomPackTown.returned(player);
				PhantomHunterParty.getInstance().pull(player, now);
				hunter.spot = null;
				backToHunt(hunter, player);
				return true;
			}
			player.teleToLocation(at, true);
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " flies after " + leader.getName() + ".");
		}
		rejoin(hunter, player);
		return true;
	}

	/** Ведущий ещё в городе: выбирает место, ищет дорогу или бежит к гейткиперу. */
	private boolean departs(Player leader)
	{
		final Hunter hunter = _hunters.get(leader.getName().toLowerCase());
		return (hunter != null) && ((hunter.spot == null) || (hunter.gatekeeperSpot != null));
	}

	/** Снова в строю: дальше его ведёт {@link PhantomCompanionManager}, как до города. */
	private static void rejoin(Hunter hunter, Player player)
	{
		PhantomPackTown.returned(player);
		PhantomEnchantMarket.leftTown(player);
		clearGatekeeper(hunter);
		hunter.phase = Phase.PARTY;
		hunter.lastActive = System.currentTimeMillis();
		if (hunter.choresDone)
		{
			// Ушли ногами, а город ещё не кончился: второй раз там не закупаются.
			hunter.lastTown = hunter.lastActive;
			PhantomCompanionManager.getInstance().townDone(hunter.template, hunter.lastActive);
		}
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
		if (player.isSitting())
		{
			player.standUp();
		}
	}

	/** @return дошёл до гейткипера, или идти не к кому, или не дошёл за срок: ждёт там, где стоит */
	private static boolean atPackGate(Hunter hunter, Player player, long now)
	{
		if (hunter.gatekeeperAt == null)
		{
			final Npc gatekeeper = PhantomGates.nearest(player);
			if (gatekeeper == null)
			{
				return true;
			}
			hunter.gatekeeperAt = PhantomGates.stand(player, gatekeeper);
			hunter.gatekeeperUntil = now + GATEKEEPER_TIMEOUT;
			hunter.walkTurn = 0;
			hunter.walkLastDistance = player.calculateDistance2D(hunter.gatekeeperAt);
			ROUTES.remove(player.getObjectId());
			if (player.isSitting())
			{
				player.standUp();
			}
		}
		final double distance = player.calculateDistance2D(hunter.gatekeeperAt);
		if (((distance <= GATEKEEPER_REACH) && PhantomGates.sameFloor(player, hunter.gatekeeperAt)) || (now >= hunter.gatekeeperUntil))
		{
			return true;
		}
		if (!player.isMoving())
		{
			player.setRunning();
			if (!runRoute(player, hunter.gatekeeperAt, hunter))
			{
				turnToGate(hunter, player, distance);
			}
		}
		return false;
	}

	/** Ведёт пачку назад: на тот же спот, если он ещё по силам и свободен; на споте остался живой — к нему в любом случае. */
	private void leadBack(Hunter hunter, Player player, long now)
	{
		final HuntSpot old = hunter.spot;
		hunter.guestSpot = PhantomPackTown.guestStays(player) ? old : null;
		// На билет к живому не хватает и занять не у кого: он узнаёт причину, а не ждёт впустую.
		if ((hunter.guestSpot != null) && (roadCost(hunter, player, old, now) < 0) && !sellTrip(hunter, player, old.entry) && !PhantomFares.borrow(player, old.entry))
		{
			PhantomPackTown.returned(player);
			forsake(hunter, player, now);
			backToHunt(hunter, player);
			return;
		}
		if ((old != null) && (hunter.guestSpot == null) && (PhantomPacks.avoid(player, old) || taken(old, player)))
		{
			hunter.spot = PhantomPacks.needsPack(old) ? packSpot(hunter, player, now) : null;
			if (hunter.spot != null)
			{
				rememberPack(hunter, player, hunter.spot);
			}
		}
		final String place = hunter.spot == null ? null : hunter.spot.name;
		PhantomCompanionManager.partySayAsIs(player, place == null ? PhantomSpeech.line("туда уже не вариант, ищем другое место") : PhantomSpeech.format(hunter.spot == old ? "летим обратно на %s, кого нет — догоняйте" : "там уже не вариант, летим на %s, кого нет — догоняйте", place));
		PhantomPackTown.returned(player);
		PhantomPartyLead.backFromTown(player, now);
		backToHunt(hunter, player);
	}

	/** На споте его ждёт живой, до которого пачка ещё не дошла: по силам ли это место без него, сейчас не спрашивают. */
	private static boolean toGuest(Hunter hunter, Player player)
	{
		return (hunter.guestSpot != null) && (hunter.guestSpot == hunter.spot) && PhantomPackTown.guestAlone(player);
	}

	/** Пока их не было, место заняли другие: свои в счёт не идут. */
	private boolean taken(HuntSpot spot, Player leader)
	{
		final PhantomSpotFloors floors = PhantomHuntersConfig.HUNTER_SPOT_FLOORS ? HuntSpotData.getInstance().floors() : null;
		int others = 0;
		for (Hunter other : _hunters.values())
		{
			final HuntSpot place = other.spot;
			// Рядовой чужой пачки помнит спот, с которого его позвали: качается он не там.
			if ((place == null) || (other.phase == Phase.PARTY) || !HuntSpotData.near(floors, place, spot))
			{
				continue;
			}
			final Player hunter = PhantomManager.getInstance().getPhantom(other.template);
			if ((hunter != null) && (hunter.getParty() != leader.getParty()))
			{
				others++;
			}
		}
		return others >= PhantomHuntersConfig.HUNTERS_PER_SPOT;
	}

	// ---------- Квесты-симуляция ----------

	/**
	 * Квесты-симуляция (HunterQuests) вместо квестов, на которых живые игроки на x1 живут до 20-го: на уровне из HunterQuestLevels
	 * охотник берёт квест, качается ещё HunterQuestMinutes (как за квестовыми мобами), потом идёт в город сдавать — награда в {@link #turnInQuest}.
	 * @return пошёл сдавать
	 */
	private boolean quest(Hunter hunter, Player player, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_QUESTS)
		{
			return false;
		}

		if (hunter.questLevel == 0)
		{
			final int next = nextQuest(player);
			if (next > 0)
			{
				hunter.questLevel = next;
				hunter.questReady = false;
				hunter.questUntil = now + (Rnd.get(PhantomHuntersConfig.HUNTER_QUEST_MIN_MINUTES, PhantomHuntersConfig.HUNTER_QUEST_MAX_MINUTES) * 60000L);
				saveQuest(hunter, player, now);
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") takes a quest (level " + next + ").");
			}
			return false;
		}
		if (!hunter.questReady && ((now - hunter.questSaved) >= QUEST_SAVE_INTERVAL))
		{
			saveQuest(hunter, player, now);
		}

		if (!hunter.questReady && (now >= hunter.questUntil))
		{
			hunter.questReady = true;
		}
		if (hunter.questReady && !(player.isInParty() && PhantomHunterParty.getInstance().isLeader(player)) && !player.isInCombat() && !player.isAttackingNow() && !player.isCastingNow() && !PhantomEvents.getInstance().isBusy(player))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " finished the quest (level " + hunter.questLevel + "), goes to town.");
			goToTown(hunter, player, now, "quest ready");
			return true;
		}
		return false;
	}

	/**
	 * @return квест, который можно взять: самый высокий из HunterQuestLevels не выше своего уровня и выше уже сданного (низкие пропускаются, как у игроков); 0 — нет
	 */
	private static int nextQuest(Player player)
	{
		// Квесты пешек — условность с наградой из воздуха: герою хозяина она вышла бы читом.
		if (PhantomGuests.is(player))
		{
			return 0;
		}
		// Ступень, на которой он сдал настоящий квест, уже оплачена.
		final int done = Math.max(player.getVariables().getInt(QUEST_VARIABLE, 0), PhantomRealQuests.paid(player));
		int best = 0;
		for (int level : PhantomHuntersConfig.HUNTER_QUEST_LEVELS)
		{
			if ((level > done) && (level <= player.getLevel()))
			{
				best = level;
			}
		}
		return best;
	}

	/**
	 * Сдать квест в городе: HunterQuestReward × уровень квеста² адены.
	 */
	private void turnInQuest(Hunter hunter, Player player)
	{
		final long reward = (long) PhantomHuntersConfig.HUNTER_QUEST_REWARD * hunter.questLevel * hunter.questLevel;
		if (reward > 0)
		{
			PhantomCompat.addAdena(player, ItemProcessType.QUEST, reward, player, false);
		}
		player.getVariables().set(QUEST_VARIABLE, hunter.questLevel);
		player.getVariables().remove(QUEST_TAKEN_VARIABLE);
		player.getVariables().storeMe();
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " turned in the quest (level " + hunter.questLevel + "): +" + reward + " adena.");
		hunter.questLevel = 0;
		hunter.questReady = false;
		hunter.questUntil = 0;
	}

	/**
	 * Взятый квест — в переменную персонажа: уровень и сколько ещё качаться ({@link #QUEST_TAKEN_VARIABLE}).
	 */
	private static void saveQuest(Hunter hunter, Player player, long now)
	{
		hunter.questSaved = now;
		player.getVariables().set(QUEST_TAKEN_VARIABLE, hunter.questLevel + ";" + Math.max(0, hunter.questUntil - now));
		player.getVariables().storeMe();
	}

	/**
	 * Вход в мир: взятый раньше квест — из переменной персонажа, с тем же остатком; сделанный — сразу несёт сдавать. Уже сданный уровень не возвращается.
	 */
	private void restoreQuest(Hunter hunter, Player player, long now)
	{
		hunter.questLevel = 0;
		hunter.questReady = false;
		hunter.questUntil = 0;
		// Выключенные квесты не тратят сохранённый остаток даже при обычном выходе из мира.
		if (!PhantomHuntersConfig.HUNTER_QUESTS)
		{
			return;
		}
		hunter.questSaved = now - Rnd.get(QUEST_SAVE_INTERVAL);
		final String taken = player.getVariables().getString(QUEST_TAKEN_VARIABLE, "");
		final int split = taken.indexOf(';');
		if (split <= 0)
		{
			return;
		}
		try
		{
			final int level = Integer.parseInt(taken.substring(0, split));
			final long left = Math.max(0, Long.parseLong(taken.substring(split + 1)));
			if (level <= player.getVariables().getInt(QUEST_VARIABLE, 0))
			{
				player.getVariables().remove(QUEST_TAKEN_VARIABLE);
				return;
			}
			hunter.questLevel = level;
			hunter.questUntil = now + left;
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") resumes the quest (level " + level + ", " + (left / 60000) + " min left).");
		}
		catch (NumberFormatException e)
		{
			player.getVariables().remove(QUEST_TAKEN_VARIABLE);
		}
	}

	private static void enterTown(Hunter hunter, Player player, long now, String reason)
	{
		final boolean interrupted = hunter.gatekeeperSpot != null;
		// Два города подряд — один заход.
		if ((now - hunter.lastTown) >= TOWN_SOFT_COOLDOWN)
		{
			hunter.haul = PhantomFares.haul(hunter.haul, hunter.earned - hunter.earnedInTown, player.getLevel());
			hunter.earnedInTown = hunter.earned;
		}
		hunter.leftTown = false;
		hunter.questWalk = false;
		clearGatekeeper(hunter);
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " enters town: " + reason
			+ ", slots " + player.getInventory().getNonQuestSize() + "/" + player.getInventoryLimit()
			+ ", weight " + player.getCurrentLoad() + "/" + player.getMaxLoad()
			+ ", since last " + ((now - hunter.lastTown) / 1000) + " s" + (interrupted ? ", cancelled gatekeeper trip" : "") + ".");
		hunter.phase = Phase.TOWN;
		hunter.shopping = null;
		hunter.storeTrip = "goods to sell".equals(reason) || "strategy store".equals(reason);
		hunter.choresDone = false;
		// За героем хозяина смотрят: топтаться полминуты у прилавка ему незачем.
		hunter.phaseUntil = now + (hunter.guest ? Rnd.get(4000, 9000) : Rnd.get(20000, 45000));
		hunter.lastTown = now;
		hunter.recruitArrived = false;
		hunter.shop = null;
		hunter.eventNpcId = 0;
		hunter.eventStandUntil = 0;
	}

	/** Ждёт ответа живого ({@link PhantomSupportCalls}): стоит на месте, пока его не бьют. Поход к гейткиперу выберет заново, дорога на спот подождёт. */
	private static boolean standsBy(Hunter hunter, Player player, long now)
	{
		if (!PhantomSupportCalls.getInstance().waits(player, now) || (hunter.enemyId != 0) || player.isInCombat() || inDanger(player))
		{
			return false;
		}
		if (hunter.gatekeeperSpot != null)
		{
			clearGatekeeper(hunter);
		}
		if (hunter.walkBackUntil != 0)
		{
			hunter.walkBackUntil += TICK;
			hunter.walkProgressAt = now;
		}
		if (player.isMoving())
		{
			player.stopMove(null);
		}
		hunter.lastActive = now;
		return true;
	}

	/**
	 * В городе: пройтись (как до торговца), сделать дела, постоять; с ценным дропом — в лавку, иначе назад на кач.
	 */
	private void town(Hunter hunter, Player player, long now)
	{
		PhantomPackTown.checkLeader(player, now);
		final PhantomPackTown.Stage pack = PhantomPackTown.stage(player);
		// Пати за это время повёл другой: дальше он идёт за ним.
		if ((pack == PhantomPackTown.Stage.NONE) && player.isInParty() && PhantomCompanionManager.getInstance().isCompanion(hunter.template))
		{
			rejoin(hunter, player);
			return;
		}
		if ((pack != PhantomPackTown.Stage.NONE) && townWithPack(hunter, player, pack, now))
		{
			return;
		}
		// Попросил на гейт (раздел 4.78): стоит и ждёт ответа.
		if (PhantomFavors.getInstance().holds(player, PhantomFavors.Favor.GATE, now))
		{
			return;
		}
		// Сам попросился к живому в пати (HunterSupportCalls): стоит и ждёт ответа, а не убегает к гейткиперу.
		if (standsBy(hunter, player, now))
		{
			return;
		}
		// Геройство: подойти к настоящему монументу и забрать только штатную запись победителя.
		if (!hunter.guest && PhantomHeroClaim.tick(player, hunter.template, now))
		{
			hunter.phaseUntil = Math.max(hunter.phaseUntil, now + 5000);
			return;
		}
		// Рынок (патч 0035): идёт к лавке в Гиране за покупкой.
		if (hunter.shop != null)
		{
			shop(hunter, player, now);
			return;
		}
		// Сезонное событие (раздел 4.34): идёт к NPC события.
		if (hunter.eventNpcId != 0)
		{
			eventVisit(hunter, player, now);
			return;
		}

		// Настоящий квест (HunterRealQuests): к NPC — раньше прилавков, а начатый поход по лавкам сперва кончится. Срок походов считается от захода в город, поэтому он сдвигается.
		if (!PhantomOutcast.child(player) && (pack == PhantomPackTown.Stage.NONE) && ((hunter.townStop == null) || hunter.townStop.idle()) && (hunter.shopping == null) && (hunter.enemyId == 0) && (hunter.afkUntil <= now) && !PhantomPetVisit.busy(player, hunter.lastTown, now) && PhantomRealQuests.town(player, now))
		{
			hunter.questWalk = true;
			hunter.lastTown = now;
			hunter.lastActive = now;
			hunter.phaseUntil = Math.max(hunter.phaseUntil, now + 8000);
			return;
		}
		// Между NPC бывает и поле, а в поле — обидчик: дерётся, как на охоте, а не исчезает у него на глазах. Драка кончится — квест продолжит.
		if (hunter.questWalk && (hunter.enemyId != 0))
		{
			hunter.lastActive = now;
			hunter.phaseUntil = Math.max(hunter.phaseUntil, now + 8000);
			// Обидчик ушёл в деревню: за ним по улицам не гоняется.
			final boolean home = PhantomCompat.isInTown(player);
			if (home)
			{
				endFight(hunter, player);
				player.getAI().setIntentionActive();
			}
			if (home || !fight(hunter, player, now))
			{
				stop(player);
				AutoUseTaskManager.getInstance().stopAutoUseTask(player);
			}
			return;
		}
		if (hunter.questWalk)
		{
			hunter.questWalk = false;
			// Квест увёл за ворота, а покупки и склад — только в городе. Из пещеры острова Душ свиток вернул бы в неё же: герой платил бы за шаг на месте.
			final Location shops = hunter.choresDone || PhantomCompat.isInTown(player) ? null : PhantomReturnTown.landing(player, player);
			if ((shops != null) && (player.calculateDistance2D(shops) > SAME_PLACE))
			{
				goToTown(hunter, player, now, "back from the quest");
				return;
			}
		}

		if (!hunter.choresDone)
		{
			if (!hunter.guest && (pack == PhantomPackTown.Stage.NONE) && (hunter.townStop == null) && (PhantomCraftChain.getInstance().visit(player, hunter.template, now) || PhantomPlayerCrafter.visit(player, hunter.template, now) || PhantomRequests.getInstance().visit(player, now)))
			{
				return;
			}
			if (!hunter.guest && (pack != PhantomPackTown.Stage.BACK) && (hunter.townStop == null) && (hunter.enemyId == 0) && PhantomPets.babies() && !inDanger(player)
				&& PhantomPetVisit.tick(player, hunter.lastTown, now))
			{
				hunter.phaseUntil = Math.max(hunter.phaseUntil, now + 5000);
				return;
			}
			if (!hunter.guest && PhantomTownStop.enabled())
			{
				// Только начатый поход по делам может пережить обычную паузу.
				if (((now < hunter.phaseUntil) || ((hunter.townStop != null) && hunter.townStop.walking(now))) && (hunter.enemyId == 0) && !player.isMoving() && !player.isSitting()
					&& !player.isMovementDisabled() && ((hunter.townStop == null) || hunter.townStop.arrived(player, now))
					&& PhantomTownStop.safe(player) && !inDanger(player))
				{
					if ((hunter.townStop == null) && (hunter.shopping == null))
					{
						if (PhantomCompat.MARKET_GEAR && PhantomHuntersConfig.HUNTER_TOWN_ERRANDS)
						{
							final Choice choice = ((hunter.townTask != null) && (now - hunter.townTask.at <= TOWN_TASK_TTL)) ? hunter.townTask : null;
							hunter.shopping = new PhantomTownStop.Shopping(hunter.template, hunter.unsold,
								(choice != null) && (choice.decision == Decision.BUY) ? choice.arg : null,
								(choice != null) && (choice.decision == Decision.SELL) ? choice.arg : null, new ArrayList<>());
						}
						hunter.townStop = new PhantomTownStop(player, hunter.lastTown, hunter.phaseUntil, now, hunter.shopping);
					}
					else if (hunter.townStop != null)
					{
						hunter.townStop.arrive(player, now);
					}
				}
			}
			// Идти некуда (мест нет, поход закончен, он в пати) — обычная прогулка, с HunterTownStops тоже.
			if (((hunter.townStop == null) || hunter.townStop.idle()) && !player.isMoving() && (Rnd.get(100) < 25))
			{
				wander(player, 150, 450);
			}

			if (PhantomTownStop.needsReload(player) || (now < hunter.phaseUntil) || ((hunter.townStop != null) && hunter.townStop.walking(now))
				|| !TOWN_FINISH.allow(player.getObjectId()))
			{
				return;
			}

			hunter.choresDone = true;
			if (hunter.questReady)
			{
				turnInQuest(hunter, player);
			}
			// Стратег велел купить или продать вещь (BUY, SELL) — первым делом, до покупок по правилам.
			final boolean stocked = (hunter.shopping != null) && hunter.shopping.stocked();
			if ((hunter.shopping != null) && !hunter.shopping.visited())
			{
				// Путь сорвался до первого прилавка. Обычное снабжение ещё не выполнялось, даже если он успел получить набор, скрафтить или зайти на склад.
				if (!hunter.shopping.receipts().isEmpty())
				{
					LOGGER.info("PhantomTownErrands: " + player.getName() + " " + hunter.shopping.receipts());
				}
				hunter.shopping = null;
			}
			final boolean walked = hunter.shopping != null;
			townTask(hunter, player, now);
			if (hunter.guest)
			{
				final List<String> errands = PhantomHunterOutfit.guestChores(player, hunter.template, hunter.unsold);
				relaxShy(hunter, player);
				rememberBag(hunter, player);
				PhantomCompat.store(player);
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ", guest) in " + MapRegionData.getInstance().getClosestTownName(player) + ": " + (errands.isEmpty() ? "nothing to do" : String.join(", ", errands)) + "; " + player.getAdena() + " adena.");
				hunter.wantStore = false;
				hunter.storeTrip = false;
				if (pack != PhantomPackTown.Stage.NONE)
				{
					return;
				}
				// Ни посиделок с пешками, ни «отошёл»: хозяин смотрит, как герой качается, а не как он стоит.
				hunter.afkUntil = 0;
				hunter.phaseUntil = now + Rnd.get(2000, 5000);
				return;
			}
			// Мировая биржа (раздел 4.51, Essence): выручка, покупка за L-Coin, выставить лишнее — до сдачи хлама NPC.
			PhantomExchange.visit(player);
			PhantomCraftOrders.visit(player, now);
			// Гном-твинк (раздел 4.91): не к спеху — ценное отдать ему, до сдачи хлама NPC.
			PhantomTwinks.getInstance().handOff(player, hunter.template);
			final List<String> done = PhantomEnchantMarket.townChores(player, hunter.afkUntil <= now, () -> PhantomHunterOutfit.townChores(player, hunter.template, hunter.unsold, walked, !stocked && !(walked && PhantomHuntersConfig.HUNTER_TOWN_WAREHOUSE)));
			if (hunter.shopping != null)
			{
				if (!hunter.shopping.receipts().isEmpty())
				{
					LOGGER.info("PhantomTownErrands: " + player.getName() + " " + hunter.shopping.receipts());
				}
				hunter.shopping = null;
			}
			relaxShy(hunter, player);
			rememberBag(hunter, player);
			SAVES.saveNow(player);
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") in " + MapRegionData.getInstance().getClosestTownName(player) + ": " + (done.isEmpty() ? "nothing to do" : String.join(", ", done)) + "; " + player.getAdena() + " adena.");
			// Пришёл с пачкой: ни лавки, ни рыбалки, его ждут.
			if (pack != PhantomPackTown.Stage.NONE)
			{
				hunter.wantStore = false;
				hunter.storeTrip = false;
				return;
			}
			final boolean afk = hunter.afkUntil > now;
			// Сезонное событие (раздел 4.34): рядом NPC идущего события — подойти, сдать, что умеет.
			if (!afk && goToEvent(hunter, player, now))
			{
				hunter.storeTrip = false;
				return;
			}
			// Рынок (патч 0035): в лавках Гирана есть вещь лучше надетой, не дороже магазина и по карману — сходить купить.
			if (!afk && goShopping(hunter, player, now))
			{
				return;
			}
			final PhantomStoreTrip trip = !afk && wantsStore(hunter, player, now) ? planStore(hunter, player, now) : null;
			if ((trip != null) && (hunter.storeTrip || takeStorePlace(now)) && goToStore(hunter, player, trip))
			{
				hunter.wantStore = false;
				return;
			}
			hunter.wantStore = false;
			hunter.storeTrip = false;
			// Вечер рыбака (HunterFishing): дела сделаны — с удочкой к воде.
			if (!afk && PhantomFishing.start(player, hunter.template, now))
			{
				hunter.phase = Phase.HUNT;
				hunter.spot = null;
				return;
			}
			// Стратег велел отдохнуть — сидит афк до назначенного, потом обратно.
			hunter.phaseUntil = Math.max(now + Rnd.get(5000, 15000), hunter.afkUntil);
			if (afk && !player.isSitting())
			{
				player.sitDown();
			}
			if (!afk)
			{
				hangOut(hunter, player, now);
			}
			return;
		}

		if ((now >= hunter.phaseUntil) && TOWN_RETURN.allow(player.getObjectId()))
		{
			if (hunter.afkUntil > 0)
			{
				hunter.afkUntil = 0;
				LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " is back from AFK.");
			}
			backToHunt(hunter, player);
		}
	}

	/**
	 * Завсегдатаи (раздел 4.63): дела в городе сделаны, рядом знакомый — подойти и постоять с ним.
	 */
	private void hangOut(Hunter hunter, Player player, long now)
	{
		if (!PhantomRegulars.enabled() || (Rnd.get(100) >= HANG_OUT_CHANCE))
		{
			return;
		}
		for (Hunter other : _hunters.values())
		{
			final Player mate = other == hunter ? null : PhantomManager.getInstance().getPhantom(other.template);
			if ((mate == null) || (other.phase != Phase.TOWN) || (other.shop != null) || mate.isDead() || (Math.hypot(mate.getX() - player.getX(), mate.getY() - player.getY()) > HANG_OUT_RANGE) || !PhantomRegulars.knows(player, mate))
			{
				continue;
			}
			final long until = now + Rnd.get(HANG_OUT_MIN, HANG_OUT_MAX);
			hunter.phaseUntil = Math.max(hunter.phaseUntil, until);
			other.phaseUntil = Math.max(other.phaseUntil, until);
			final int x = mate.getX() + Rnd.get(-70, 70);
			final int y = mate.getY() + Rnd.get(-70, 70);
			final int z = GeoEngine.getInstance().getHeight(x, y, player.getZ());
			if (PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), x, y, z, player.getInstanceId()))
			{
				player.getAI().setIntentionMoveTo(new Location(x, y, z));
			}
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " hangs out with " + mate.getName() + " in " + MapRegionData.getInstance().getClosestTownName(player) + " for " + ((until - now) / 1000) + " s.");
			return;
		}
	}

	/**
	 * Из города и лавки — обратно: на свой спот, если он ещё по уровню, иначе — выбрать новый.
	 * Спот рядом — бежит ногами, как живой (дальше дорогу ведёт {@link #leash}); далеко — телепорт за адену, в городе — у гейткипера ({@link #travel}).
	 */
	private void backToHunt(Hunter hunter, Player player)
	{
		PhantomEnchantMarket.leftTown(player); // раздел 4.158: свиток из лавки не купил — заточка, как раньше
		final long now = System.currentTimeMillis();
		hunter.phase = Phase.HUNT;
		hunter.needBuff = true;
		hunter.recruiterId = 0;
		hunter.lastActive = now;
		hunter.roams = 0;
		hunter.walkBackUntil = 0;
		hunter.walkFails = 0;
		hunter.leapSince = 0;
		hunter.leapPays = false;
		closeStore(hunter, player);
		PhantomHunterOutfit.clearMana(player);
		if ((hunter.spot != null) && (toGuest(hunter, player) || (!outgrown(hunter.spot, player.getLevel(), shy(hunter, now), null) && !PhantomHardSpots.avoid(player, hunter.spot, now) && !PhantomScarcity.leaves(player, hunter.spot) && (questSpot(hunter, player, hunter.spot) == null) && returns(hunter, player, hunter.spot, now))))
		{
			stop(player);
			if (player.isSitting())
			{
				player.standUp();
			}
			final int distance = (int) player.calculateDistance2D(hunter.spot.entry);
			// С HunterTownRoads дорогу из города ищет свой поток, а не этот тик.
			final boolean road = PhantomHuntersConfig.HUNTER_TOWN_ROADS && (distance <= WALK_TRAVEL) && PhantomCompat.isInTown(player);
			if (!road && (distance <= WALK_RANGE))
			{
				hunter.walkBackUntil = now + WALK_BACK_TIMEOUT;
				if (startWalk(hunter, player, hunter.spot, false))
				{
					return;
				}
				// Из города пешего пути обычно и нет: дальше — к гейткиперу. Бедой это не считается, а вне города отказ запишет travel.
			}
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + (road ? " leaves town for " : " teleports back to ") + hunter.spot.name + " (" + distance + ").");
			travel(hunter, player, hunter.spot);
			return;
		}
		hunter.spot = null;
	}

	/**
	 * Отпустили из пати или не дождался инвайта (патч 0027): ближайший спот по силам — ногами, без телепорта, как живой игрок, которого отпустили посреди локации.
	 * Мобы до {@link #NEARBY_LEVEL_UP} уровней выше своего годятся: игрок мог привести на спот посильнее, бафы ещё висят. Новых бафов не берёт — пати-бафы лучше.
	 * @param stays остаётся поблизости: был с живым или ждал его; {@code false} — из пати одних пешек
	 */
	private void backToHuntNearby(Hunter hunter, Player player, boolean stays)
	{
		final long now = System.currentTimeMillis();
		hunter.phase = Phase.HUNT;
		hunter.recruiterId = 0;
		hunter.lastActive = now;
		hunter.roams = 0;
		hunter.walkBackUntil = 0;
		hunter.walkFails = 0;
		clearGatekeeper(hunter);
		closeStore(hunter, player);
		PhantomHunterOutfit.clearMana(player);
		// Пати одних пешек распалась (HunterSpotLoad): место — как обычно, свободное рядом или в мире. Правило «ближний спот ногами» автор придумал для тех, кого отпустил или не дождался живой.
		hunter.withHuman = false;
		if (PhantomHuntersConfig.HUNTER_SPOT_LOAD && !stays)
		{
			hunter.spot = null;
			return;
		}
		final HuntSpot spot = nearestSpot(player, null);
		if (spot == null)
		{
			// Ничего по силам вокруг — выберет спот как обычно.
			hunter.spot = null;
			return;
		}
		walkTo(hunter, player, spot);
	}

	/**
	 * Ближайший к охотнику спот, на котором он не перерос мобов, а мобы не сильнее {@link #NEARBY_LEVEL_UP} уровней; после смертей ({@link #shy(Player)}) — без этого запаса.
	 * @param avoid этот не брать или {@code null}
	 */
	private static HuntSpot nearestSpot(Player player, HuntSpot avoid)
	{
		final int shy = getInstance().shy(player);
		final long now = System.currentTimeMillis();
		final int level = player.getLevel() - shy;
		HuntSpot nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot == avoid) || outgrown(spot, player.getLevel(), shy, null) || (spot.level > (level + (shy > 0 ? 0 : NEARBY_LEVEL_UP))) || (spot.level < (level - 9))
				|| PhantomHardSpots.avoid(player, spot, now))
			{
				continue;
			}

			final double distance = player.calculateDistance2D(spot.entry);
			if (distance < nearestDistance)
			{
				nearest = spot;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Вошёл в мир или перерос спот (патч 0030): ближайший спот по силам — мобы не выше {@link #SPAWN_LEVEL_UP} уровней, — свободный ({@code HuntersPerSpot}) первым.
	 * Патч 0039: из свободных — один из {@link #NEAREST_CHOICE} ближайших наугад, чтобы вошедшие в одном месте не шли на один спот; с {@link #HOME_LEVEL} уровня
	 * стартовые зоны рас (своя и чужие) не годятся — рядом с городом в них ничего нет, и охотник уходит в мир через {@link #pickSpot}.
	 * @return спот не дальше {@link #WALK_TRAVEL} или {@code null} — рядом подходящего нет
	 */
	private HuntSpot nearestFreeSpot(Player player)
	{
		final int shy = shy(player);
		final int level = player.getLevel() - shy;
		final boolean leftHome = player.getLevel() >= HOME_LEVEL;
		final Hunter me = _hunters.get(player.getName().toLowerCase());
		final long now = System.currentTimeMillis();
		// «Рано» — по характеру, как в think: без него осторожный 1-го уровня брал спот, который think тут же отвергал, и перевыбирал его каждый тик.
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		final ToIntFunction<HuntSpot> crowd = crowds(player);
		final List<HuntSpot> free = new ArrayList<>();
		HuntSpot any = null;
		double anyDistance = Double.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if (outgrown(spot, player.getLevel(), shy, template) || (spot.level > (level + (shy > 0 ? 0 : SPAWN_LEVEL_UP))) || (spot.level < (level - 9)) || (leftHome && spot.isStarter()))
			{
				continue;
			}

			final double distance = player.calculateDistance2D(spot.entry);
			if ((distance > WALK_TRAVEL) || PhantomHardSpots.avoid(player, spot, now) || ((me != null) && (((spot == me.badSpot) && (now < me.badUntil)) || (roadCost(me, player, spot, now) < 0))))
			{
				continue;
			}
			if (distance < anyDistance)
			{
				any = spot;
				anyDistance = distance;
			}
			if (crowd.applyAsInt(spot) < PhantomHuntersConfig.HUNTERS_PER_SPOT)
			{
				free.add(spot);
			}
		}
		if (free.isEmpty())
		{
			// Рядом всё занято: с раскладкой по мобам — в мир, а не в ту же толпу.
			return PhantomHuntersConfig.HUNTER_SPOT_LOAD && leftHome ? null : any;
		}
		free.sort(Comparator.comparingDouble(spot -> player.calculateDistance2D(spot.entry)));
		return free.get(Rnd.get(Math.min(NEAREST_CHOICE, free.size())));
	}

	/**
	 * Новый спот — ногами (без телепорта); уже на нём — просто качается дальше. Время в пути — по расстоянию.
	 * Из города дальше {@link #WALK_RANGE} или без пешего пути — к гейткиперу, как в {@link #backToHunt}.
	 */
	private static void walkTo(Hunter hunter, Player player, HuntSpot spot)
	{
		final long now = System.currentTimeMillis();
		final boolean same = hunter.spot == spot;
		hunter.spot = spot;
		if (!same)
		{
			rememberPack(hunter, player, spot);
			hunter.leapSince = 0;
			hunter.leapPays = false;
			hunter.spotSince = now;
			hunter.spotExp = PhantomWorldTime.natural(player);
		}
		stop(player);
		if (player.isSitting())
		{
			player.standUp();
		}

		final int distance = (int) player.calculateDistance2D(spot.entry);
		if (distance <= (spot.radius * 1.3))
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " stays at " + spot.name + " (мобы " + spot.min + "-" + spot.max + ").");
			return;
		}

		// Дальше WALK_TRAVEL ногами не ходят: ближайший по силам бывает за картой (отпустили из пати в городе — Tihon 2026-10-20 получил поход
		// на 25736; другой спот после «застрял») — тогда как дальний: в городе к гейткиперу, вне — телепорт.
		if (distance > WALK_TRAVEL)
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " goes to " + spot.name + " (мобы " + spot.min + "-" + spot.max + ", " + distance + "), too far on foot.");
			travel(hunter, player, spot);
			return;
		}

		final boolean town = PhantomCompat.isInTown(player);
		if (town && (PhantomHuntersConfig.HUNTER_TOWN_ROADS || (distance > WALK_RANGE)))
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " goes to " + spot.name + " (мобы " + spot.min + "-" + spot.max + ", " + distance + ") from town.");
			travel(hunter, player, spot);
			return;
		}

		hunter.walkBackUntil = now + walkTime(distance);
		if (startWalk(hunter, player, spot, true))
		{
			return;
		}
		if (!town)
		{
			PhantomTrouble.noWay(player, spot.entry, spot.name);
		}
		else
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " has no way on foot to " + spot.name + " (" + distance + ") from town.");
			travel(hunter, player, spot);
			return;
		}

		noWalkNearby(hunter, player, spot, now);
	}

	private static void noWalkNearby(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		final int distance = (int) player.calculateDistance2D(spot.entry);
		// Ногами туда не пройти (другой ярус, пещера, остров) — сразу другой спот рядом, второй раз подряд — телепорт: как после «застрял»,
		// только без бега поворотами до таймаута.
		final HuntSpot other = hunter.walkFails++ == 0 ? nearestSpot(player, spot) : null;
		if (other != null)
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " has no way on foot to " + spot.name + " (" + distance + "), tries " + other.name + ".");
			walkTo(hunter, player, other);
			return;
		}
		hunter.walkFails = 0;
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " has no way on foot to " + spot.name + " (" + distance + "), teleports.");
		leap(hunter, player, spot, now);
	}

	/**
	 * Застрявший улетает на спот — но не на глазах у игрока и не прямо к нему под нос: ждёт до {@value #LEAP_WAIT} мс, пока тот отойдёт. Ожидание ведёт поводок ({@link #leash}).
	 */
	private static void leap(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		if (hunter.red != 0)
		{
			// Красного гейткипер не возьмёт: сюда не дошёл — поищет другую дорогу.
			redBroken(hunter, player, spot, now);
			clearGatekeeper(hunter);
			hunter.walkBackUntil = 0;
			hunter.leapSince = 0;
			hunter.leftTown = false;
			hunter.spot = null;
			return;
		}
		if (((hunter.leapSince == 0) || ((now - hunter.leapSince) < LEAP_WAIT)) && (PhantomNear.watched(player.getLocation(), LEAP_SEEN) || PhantomNear.watched(spot.entry, LEAP_SEEN)))
		{
			if (hunter.leapSince == 0)
			{
				hunter.leapSince = now;
				LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " waits for a player to look away before teleporting to " + spot.name + ".");
			}
			PhantomDetour.haltWalk(player);
			hunter.walkBackUntil = now + LEAP_RETRY;
			return;
		}
		hunter.leapSince = 0;
		hunter.walkBackUntil = 0;
		if ((hunter.leapPays || hunter.leftTown) && !payTrip(player, spot.entry))
		{
			broke(hunter, player, spot, now);
			return;
		}
		hunter.leapPays = false;
		stop(player);
		clearGatekeeper(hunter);
		land(hunter, player, spot, now);
	}

	/** Место закрыто одному, но этой пачке по силам. Взятое от безвыходности ({@link #quietest}) сюда не идёт: уходить с него некуда. */
	private static void rememberPack(Hunter hunter, Player player, HuntSpot spot)
	{
		hunter.packSpot = player.isInParty() && PhantomPacks.needsPack(spot) && !PhantomPacks.avoid(player, spot) ? spot : null;
		hunter.strandedSince = 0;
	}

	/**
	 * Привёл пачку на место не для одиночки, а она распалась или поредела: здесь ему делать нечего. Один уходит сразу, с остатком — если за {@link #STRANDED} сила не вернулась:
	 * отставший добежит, упавшего поднимут.
	 */
	private static boolean stranded(Hunter hunter, Player player, long now)
	{
		if (toGuest(hunter, player))
		{
			hunter.strandedSince = 0;
			return false;
		}
		hunter.guestSpot = null;
		// Своего лежачего ждут, сколько решила голова пати: пока он встаёт, срок не идёт.
		// Остался один — с места для пачки уходит и тогда, когда стаи там нет, а мобы просто толстые.
		if ((hunter.packSpot == null) || (hunter.packSpot != hunter.spot) || !(player.isInParty() ? PhantomPacks.avoid(player, hunter.spot) : PhantomPacks.needsPack(hunter.spot)) || (PhantomPartyMind.state(player, now) == PhantomPartyMind.State.FALLEN))
		{
			hunter.strandedSince = 0;
			return false;
		}
		if (hunter.strandedSince == 0)
		{
			hunter.strandedSince = now;
		}
		// Боевой флаг между мобами не гаснет, поэтому уходят, как только никто не бьёт.
		if ((player.isInParty() && ((now - hunter.strandedSince) < STRANDED)) || partyAttacked(player))
		{
			return false;
		}
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " leaves " + hunter.spot.name + ", too few are left for it: " + PhantomPacks.why(player, hunter.spot) + ".");
		hunter.packSpot = null;
		hunter.strandedSince = 0;
		return true;
	}

	private static void land(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		arrived(hunter, player, spot, now);
		player.teleToLocation(spot.entry, true);
	}

	/** Прибыл — прилетел или пришёл из города: по этому счёту закрываются места, где гибнут сразу. */
	private static void arrived(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		hunter.leftTown = false;
		hunter.landedAt = now;
		// Один ли он, решается здесь: пати погибшего лидера к разбору смерти уже распущена.
		hunter.landedPack = player.isInParty();
		hunter.landedSpot = PhantomPacks.counted(player) ? spot : null;
		if (hunter.landedSpot != null)
		{
			PhantomLandings.landed(spot, hunter.landedPack, now);
		}
	}

	/** Сначала обычный поиск и пройденные дороги. Расширяем поле лишь после окончательного отказа вне города. */
	private static boolean startWalk(Hunter hunter, Player player, HuntSpot spot, boolean nearby)
	{
		final PhantomSpotPaths.Way way = spotWay(player, spot);
		final PhantomPath.Result path = PhantomPath.plan(way.x(), way.y(), way.z(), way.tx(), way.ty(), way.tz(), way.reach(), player.getInstanceId());
		if (setOut(hunter, player, spot, path.points(), false))
		{
			return true;
		}
		if ((path.state() != PhantomPath.State.NO_PATH) || PhantomCompat.isInTown(player))
		{
			return false;
		}
		hunter.detour = PhantomSpotPaths.ask(way, path.state(), player.getInstanceId(), nearby);
		if (hunter.detour == null)
		{
			return false;
		}
		hunter.gatekeeperSpot = spot;
		hunter.gatekeeperUntil = System.currentTimeMillis() + ROAD_WAIT;
		return true;
	}

	private static PhantomSpotPaths.Way spotWay(Player player, HuntSpot spot)
	{
		return new PhantomSpotPaths.Way(player.getX(), player.getY(), player.getZ(), spot.entry.getX(), spot.entry.getY(), spot.entry.getZ(), spot.radius);
	}

	private static void finishDetour(Hunter hunter, Player player, long now)
	{
		final PhantomSpotPaths.Ticket ticket = hunter.detour;
		final HuntSpot spot = hunter.gatekeeperSpot;
		if (!ticket.result().isDone() && (now < hunter.gatekeeperUntil))
		{
			return;
		}
		clearGatekeeper(hunter);
		if ((hunter.spot != spot) || (player.getInstanceId() != 0))
		{
			return;
		}
		if (!ticket.way().equals(spotWay(player, spot)))
		{
			// Сдвинули, пока искали. От новой точки до первой старой прямой может не быть.
			if (ticket.nearby())
			{
				walkTo(hunter, player, spot);
			}
			else
			{
				travel(hunter, player, spot);
			}
			return;
		}
		if (setOut(hunter, player, spot, ticket.points(), false))
		{
			return;
		}
		PhantomTrouble.noWay(player, spot.entry, spot.name);
		if (ticket.nearby())
		{
			noWalkNearby(hunter, player, spot, now);
		}
		else
		{
			toGatekeeper(hunter, player, spot, false);
		}
	}

	/** В путь по готовому маршруту. */
	private static boolean setOut(Hunter hunter, Player player, HuntSpot spot, List<Location> route, boolean town)
	{
		hunter.walkTurn = 0;
		hunter.walkReplans = 0;
		hunter.walkRetryAt = 0;
		hunter.walkTown = town;
		hunter.walkRoute = route;
		hunter.walkRouteIndex = 0;
		// При исчерпании бюджета A* повтор с того же места ничего не изменит. Решает вызывающий, как при тупике.
		if (hunter.walkRoute == null)
		{
			hunter.walkBackUntil = 0;
			return false;
		}
		if (town)
		{
			hunter.leftTown = true;
			hunter.walkFought = 0;
		}
		if (town || PhantomHuntersConfig.HUNTER_PATH_STATES)
		{
			hunter.walkProgressAt = System.currentTimeMillis();
			hunter.walkProgressDistance = walkLeft(hunter, player, spot);
		}
		player.setRunning();
		followRoute(hunter, player);
		if (!town)
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " walks to " + spot.name + " (мобы " + spot.min + "-" + spot.max + ", " + (int) player.calculateDistance2D(spot.entry) + ", маршрут " + hunter.walkRoute.size() + ").");
		}
		return true;
	}

	/**
	 * Маршрут построен заново или начат: время в пути — не меньше, чем по его длине, и бег к первой точке.
	 */
	private static void followRoute(Hunter hunter, Player player)
	{
		double length = 0;
		Location from = player.getLocation();
		for (Location point : hunter.walkRoute)
		{
			length += Math.hypot(point.getX() - from.getX(), point.getY() - from.getY());
			from = point;
		}
		hunter.walkBackUntil = Math.max(hunter.walkBackUntil, System.currentTimeMillis() + walkTime((int) length));
		PhantomRoutes.follow(player, hunter.walkRoute);
		final Location first = hunter.walkRoute.get(0);
		hunter.walkLastDistance = player.calculateDistance2D(first);
		player.getAI().setIntentionMoveTo(first);
	}

	/** Сколько осталось идти: по дороге из города — вдоль неё, иначе — до спота по прямой. */
	private static double walkLeft(Hunter hunter, Player player, HuntSpot spot)
	{
		return hunter.walkTown && (hunter.walkRoute != null) ? PhantomTownRoads.left(player.getX(), player.getY(), hunter.walkRoute, hunter.walkRouteIndex) : player.calculateDistance2D(spot.entry);
	}

	private static boolean roadAttacked(Player player)
	{
		return player.isInParty() ? partyAttacked(player, ROAD_DANGER) : inDanger(player);
	}

	/**
	 * Дорога из города, раз в тик: пока бьют его или своих, время в пути стоит — бой не застревание.
	 * @return {@code true} — ведущий стоит и ждёт: кто-то отстал, лежит или без маны
	 */
	private static boolean roadPause(Hunter hunter, Player player, long now)
	{
		final boolean attacked = roadAttacked(player);
		if (attacked)
		{
			if (hunter.walkFought >= ROAD_FIGHT)
			{
				return false;
			}
			hunter.walkFought += TICK;
		}
		else if (!player.isInParty() || !(PhantomPartyLead.waitsOnRoad(player) || PhantomPartyMind.holds(player, now) || PhantomPartyMind.waitsForPack(player, player, now)))
		{
			return false;
		}
		hunter.walkBackUntil += TICK;
		hunter.walkProgressAt = now;
		// Дальше — к той же точке дороги, а не «встал и не приблизился».
		hunter.walkLastDistance = Double.MAX_VALUE;
		if (attacked)
		{
			return false;
		}
		if (player.isAutoPlaying())
		{
			stop(player);
		}
		if (player.isMoving())
		{
			player.stopMove(null);
		}
		return true;
	}

	/** Время вышло, а дорога из города ещё в памяти: сперва назад на неё, и только потом другой спот или перелёт. */
	private static boolean backToRoad(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		if (!hunter.walkTown || (hunter.walkRoute == null) || (hunter.walkReplans >= ROUTE_REPLANS))
		{
			return false;
		}
		hunter.walkReplans++;
		final List<Location> rest = PhantomTownRoads.resume(player.getX(), player.getY(), player.getZ(), hunter.walkRoute, hunter.walkRouteIndex);
		if (rest == null)
		{
			return false;
		}
		hunter.walkRoute = rest;
		hunter.walkRouteIndex = 0;
		hunter.walkRetryAt = 0;
		hunter.walkProgressAt = now;
		hunter.walkProgressDistance = walkLeft(hunter, player, spot);
		player.setRunning();
		followRoute(hunter, player);
		return true;
	}

	/** На следующем тике поводок выберет другой спот или телепорт. */
	private static void failWalk(Hunter hunter, long now)
	{
		hunter.walkRetryAt = 0;
		hunter.walkRoute = null;
		hunter.walkBackUntil = 1;
		hunter.walkProgressDistance = 0;
		hunter.walkProgressAt = now;
	}

	/** Путь был, но движение прервалось. Попытки через 4, 8, 16 секунд от места остановки, затем обычный выход по таймауту. */
	private static void pauseWalk(Hunter hunter, long now)
	{
		if (hunter.walkReplans >= ROUTE_REPLANS)
		{
			failWalk(hunter, now);
			return;
		}
		hunter.walkRetryAt = now + (4000L << hunter.walkReplans);
	}

	/** Маршрут от места остановки: по дороге из города — назад на неё же, иначе и если туда не выйти — новый поиск. */
	private static PhantomPath.Result replan(Hunter hunter, Player player, HuntSpot spot)
	{
		final List<Location> rest = hunter.walkTown && (hunter.walkRoute != null) ? PhantomTownRoads.resume(player.getX(), player.getY(), player.getZ(), hunter.walkRoute, hunter.walkRouteIndex) : null;
		return rest != null ? new PhantomPath.Result(PhantomPath.State.READY, rest) : PhantomPath.plan(player.getX(), player.getY(), player.getZ(), spot.entry.getX(), spot.entry.getY(), spot.entry.getZ(), spot.radius, player.getInstanceId());
	}

	private static void retryWalk(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		if ((now < hunter.walkRetryAt) || player.isMovementDisabled() || player.isMoving())
		{
			return;
		}
		hunter.walkReplans++;
		final PhantomPath.Result result = replan(hunter, player, spot);
		PhantomPath.retried(result.state());
		if (result.state() == PhantomPath.State.TEMPORARY)
		{
			// Бюджет A* кончился и при перестройке. Не тратим его повторно на ту же задачу.
			failWalk(hunter, now);
			return;
		}
		if (result.state() == PhantomPath.State.NO_PATH)
		{
			// При повторе даже закрывшаяся дверь может выглядеть как тупик. Дадим ей время до исчерпания лимита.
			pauseWalk(hunter, now);
			return;
		}
		hunter.walkRetryAt = 0;
		hunter.walkRoute = result.points();
		hunter.walkRouteIndex = 0;
		player.setRunning();
		followRoute(hunter, player);
	}

	/**
	 * Шаг дороги ногами, раз в тик (из {@link #leash}). По маршруту: дошёл до точки — к следующей; встал, не дойдя (драка, геодата не пустила):
	 * приблизился к точке с прошлой команды — к ней же снова, нет — маршрут заново от места, не больше {@link #ROUTE_REPLANS} раз; заново не нашёлся —
	 * дорога кончена, на следующем тике {@link #leash} — другой спот рядом или телепорт. Перестраивал уже {@link #ROUTE_REPLANS} раз — дальше
	 * отрезками с обходом поворотами (патч 0045). Обходной отрезок добегает до конца и только потом сравнивается с расстоянием на момент команды:
	 * раньше его ставили заново каждый тик, и охотник под углом 120° убегал от цели до таймаута.
	 */
	private static void walkStep(Hunter hunter, Player player, HuntSpot spot, double distance)
	{
		final Location target = spot.entry;
		if (hunter.walkRetryAt != 0)
		{
			if (PhantomHuntersConfig.HUNTER_PATH_STATES)
			{
				retryWalk(hunter, player, spot, System.currentTimeMillis());
				return;
			}
			// Ключ выключили на ходу во время ожидания.
			hunter.walkRetryAt = 0;
			hunter.walkRoute = null;
			hunter.walkLastDistance = distance;
		}
		if (hunter.walkRoute != null)
		{
			final Location point = hunter.walkRoute.get(hunter.walkRouteIndex);
			final double toPoint = player.calculateDistance2D(point);
			boolean reached = toPoint <= ROUTE_REACH;
			if (reached && PhantomHuntersConfig.HUNTER_PATH_STATES && ((hunter.walkRouteIndex + 1) < hunter.walkRoute.size()))
			{
				// За углом следующий отрезок открыт от точки поворота, но не обязательно отсюда.
				// Если срезать нельзя, идём до поворота с обычной проверкой застревания ниже.
				final Location next = hunter.walkRoute.get(hunter.walkRouteIndex + 1);
				reached = PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), next.getX(), next.getY(), next.getZ(), player.getInstanceId());
			}
			if (reached)
			{
				if (++hunter.walkRouteIndex < hunter.walkRoute.size())
				{
					final Location next = hunter.walkRoute.get(hunter.walkRouteIndex);
					hunter.walkLastDistance = player.calculateDistance2D(next);
					player.getAI().setIntentionMoveTo(next);
					return;
				}
				// Маршрут кончился, а до входа на спот ещё далеко (спот сдвинулся или мерили не от того места) — дальше прямо.
				hunter.walkRoute = null;
				hunter.walkTurn = 0;
				hunter.walkLastDistance = distance;
				runTo(player, target);
				return;
			}
			if (player.isMoving())
			{
				return;
			}
			if (toPoint < (hunter.walkLastDistance - 50))
			{
				hunter.walkLastDistance = toPoint;
				player.getAI().setIntentionMoveTo(point);
				return;
			}
			PhantomRoutes.stuck(player);
			if (PhantomHuntersConfig.HUNTER_PATH_STATES)
			{
				pauseWalk(hunter, System.currentTimeMillis());
				return;
			}
			if (hunter.walkReplans < ROUTE_REPLANS)
			{
				hunter.walkReplans++;
				hunter.walkRoute = replan(hunter, player, spot).points();
				hunter.walkRouteIndex = 0;
				if (hunter.walkRoute != null)
				{
					followRoute(hunter, player);
					return;
				}
				// Отсюда ногами не пройти — время в пути вышло: следующий тик решит, как после «застрял» (проверку прогресса не ждать, она бы продлила).
				hunter.walkBackUntil = 1;
				hunter.walkProgressAt = System.currentTimeMillis();
				return;
			}
			hunter.walkRoute = null;
			hunter.walkTurn = 0;
			hunter.walkLastDistance = distance;
		}

		final int turn = WALK_TURNS[hunter.walkTurn % WALK_TURNS.length];
		if ((turn != 0) && player.isMoving())
		{
			return;
		}
		if (turn == 0)
		{
			if (distance < (hunter.walkLastDistance - 50))
			{
				hunter.walkLastDistance = distance;
			}
			else if (!player.isMoving())
			{
				hunter.walkTurn++;
				hunter.walkLastDistance = distance;
			}
		}
		else
		{
			hunter.walkTurn = distance < (hunter.walkLastDistance - 50) ? 0 : hunter.walkTurn + 1;
			hunter.walkLastDistance = distance;
		}
		runTo(player, target, WALK_TURNS[hunter.walkTurn % WALK_TURNS.length]);
	}

	/**
	 * Маршрут короткого забега ({@link #runRoute}): к гейткиперу, к продавцу, «паровоз» к споту и к владельцу.
	 */
	private static final class Route
	{
		final Location target;
		final List<Location> points;
		int index;
		int replans;
		double lastDistance = Double.MAX_VALUE;

		final long createdAt = System.currentTimeMillis();

		boolean expired(long now)
		{
			// Отказ при первом поиске и остановка на готовом пути — разные сроки. Ушедший игрок не оставляет маршрут навсегда.
			if (points != null)
			{
				return PhantomPath.State.READY.expired(createdAt, now);
			}
			final PhantomPath.State state = replans > 0 ? PhantomPath.State.TEMPORARY : PhantomPath.State.NO_PATH;
			return state.expired(createdAt, now);
		}

		Route(Location target, List<Location> points)
		{
			this.target = target;
			this.points = ((points == null) || points.isEmpty()) ? null : points;
		}
	}

	/** Маршруты коротких забегов по objectId бегущего; цель сменилась — маршрут строится заново. */
	private static final Map<Integer, Route> ROUTES = new ConcurrentHashMap<>();

	/**
	 * Бежать к точке по маршруту {@link PhantomPath} (раздел 4.30) — для забегов без своего учёта дороги: к гейткиперу, к продавцу, «паровоз» к споту
	 * и к владельцу. Звать, когда бегущий встал. Цель сменилась (дальше {@link #ROUTE_REACH} от прежней) — маршрут заново; ближе {@link #MOVE_STEP} — прямо,
	 * обход дома Mobius найдёт сам. Встал у точки маршрута и не приблизился к ней с прошлой команды (бой, геодата) — маршрут заново от места,
	 * не больше {@link #ROUTE_REPLANS} раз.
	 * @return {@code false} — маршрута нет: вызывающий бежит по-старому, отрезками ({@link #runTo}), и так до смены цели
	 */
	static boolean runRoute(Player player, Location target)
	{
		return runRoute(player, target, null);
	}

	/** Свиток возврата вне похода в город: пешке — даром, герою хозяина — по цене и только на то, что можно тратить. */
	static boolean payScroll(Player player)
	{
		if (!PhantomGuests.is(player))
		{
			return true;
		}
		final long price = PhantomHunterOutfit.price(ESCAPE_SCROLL);
		return (price <= 0) || ((PhantomGuests.purse(player) >= price) && PhantomCompat.reduceAdena(player, ItemProcessType.FEE, price, player, false));
	}

	/** Дорогу ему уже нашли ({@code PhantomQuestRoad}): дальше его ведёт {@link #runRoute(Player, Location)} к последней её точке. */
	static void giveRoute(Player player, List<Location> road)
	{
		ROUTES.put(player.getObjectId(), new Route(road.get(road.size() - 1), new ArrayList<>(road)));
		PhantomRoutes.follow(player, road);
	}

	/** Забег к этой точке кончен или больше не нужен. Дорогу в другое место не трогает: к гейткиперу и к продавцу ведут другие. */
	static void dropRoute(Player player, Location target)
	{
		ROUTES.computeIfPresent(player.getObjectId(), (id, route) -> Math.hypot(route.target.getX() - target.getX(), route.target.getY() - target.getY()) <= ROUTE_REACH ? null : route);
	}

	private static boolean waitForGate(Hunter gate, Player player)
	{
		if ((gate == null) || GATE_QUEUE.allow(player.getObjectId()))
		{
			return false;
		}
		// Ожидание не считается застреванием, не тратит попытку и не запускает обход.
		gate.gatekeeperUntil += TICK;
		return true;
	}

	/** Маршрут забега. К гейткиперу — ещё и мелкой сеткой, а времени на дорогу — по длине: с верхнего яруса Руны до нижнего 11000. */
	private static List<Location> findRoute(Player player, Location target, Hunter gate)
	{
		if (gate == null)
		{
			return PhantomPath.find(player.getX(), player.getY(), player.getZ(), target.getX(), target.getY(), target.getZ(), 0, player.getInstanceId());
		}
		final List<Location> points = PhantomPath.findGate(player.getX(), player.getY(), player.getZ(), target.getX(), target.getY(), target.getZ(), player.getInstanceId());
		if (points != null)
		{
			double length = 0;
			Location from = player.getLocation();
			for (Location point : points)
			{
				length += Math.hypot(point.getX() - from.getX(), point.getY() - from.getY());
				from = point;
			}
			gate.gatekeeperUntil = Math.max(gate.gatekeeperUntil, System.currentTimeMillis() + walkTime((int) length));
		}
		return points;
	}

	private static boolean runRoute(Player player, Location target, Hunter gate)
	{
		final double distance = player.calculateDistance2D(target);
		Route route = ROUTES.get(player.getObjectId());
		if ((route == null) || (Math.hypot(route.target.getX() - target.getX(), route.target.getY() - target.getY()) > ROUTE_REACH))
		{
			// Близко — маршрут из одной точки: прямо, но встал без прогресса — перестройка, как у дальнего.
			if ((distance > MOVE_STEP) && waitForGate(gate, player))
			{
				return true;
			}
			final List<Location> points = distance <= MOVE_STEP ? new ArrayList<>(List.of(target)) : findRoute(player, target, gate);
			route = new Route(target, points);
			ROUTES.put(player.getObjectId(), route);
			PhantomRoutes.follow(player, points);
		}
		if (route.points == null)
		{
			return false;
		}

		while ((route.index < route.points.size()) && (player.calculateDistance2D(route.points.get(route.index)) <= ROUTE_REACH))
		{
			route.index++;
			route.lastDistance = Double.MAX_VALUE;
		}
		if (route.index >= route.points.size())
		{
			ROUTES.remove(player.getObjectId());
			player.getAI().setIntentionMoveTo(target);
			return true;
		}

		final Location point = route.points.get(route.index);
		final double toPoint = player.calculateDistance2D(point);
		if (toPoint >= (route.lastDistance - 50))
		{
			// Встал и не приблизился — маршрут заново от места (драка увела в сторону, геодата не пустила).
			PhantomRoutes.stuck(player);
			if (route.replans >= ROUTE_REPLANS)
			{
				// Отдельная запись считает срок с момента отказа, даже если долго бежали по готовому пути.
				final Route failed = new Route(route.target, null);
				failed.replans = route.replans;
				ROUTES.replace(player.getObjectId(), route, failed);
				return false;
			}
			if (waitForGate(gate, player))
			{
				return true;
			}
			final int replans = route.replans + 1;
			route = new Route(target, findRoute(player, target, gate));
			route.replans = replans;
			ROUTES.put(player.getObjectId(), route);
			PhantomRoutes.follow(player, route.points);
			if (route.points == null)
			{
				return false;
			}
			player.getAI().setIntentionMoveTo(route.points.get(0));
			route.lastDistance = player.calculateDistance2D(route.points.get(0));
			return true;
		}
		route.lastDistance = toPoint;
		player.getAI().setIntentionMoveTo(point);
		return true;
	}

	/**
	 * Бежать к точке, как живой игрок: ближе {@link #MOVE_STEP} — прямо (путь по геодате Mobius найдёт сам), дальше — к промежуточной точке на {@link #MOVE_STEP}
	 * в её сторону. Дошёл до промежуточной и встал — следующий тик даёт следующую (патч 0040).
	 */
	static void runTo(Player player, Location target)
	{
		runTo(player, target, 0);
	}

	/**
	 * @param turn поворот отрезка от направления на цель, в градусах: обход препятствия (патч 0045)
	 */
	private static void runTo(Player player, Location target, int turn)
	{
		final double distance = player.calculateDistance2D(target);
		if ((distance <= MOVE_STEP) && (turn == 0))
		{
			player.getAI().setIntentionMoveTo(target);
			return;
		}

		final double angle = Math.atan2(target.getY() - player.getY(), target.getX() - player.getX()) + Math.toRadians(turn);
		final double step = Math.min(MOVE_STEP, distance);
		final int x = player.getX() + (int) (Math.cos(angle) * step);
		final int y = player.getY() + (int) (Math.sin(angle) * step);
		player.getAI().setIntentionMoveTo(new Location(x, y, GeoEngine.getInstance().getHeight(x, y, player.getZ())));
	}

	/**
	 * @return сколько ждать, пока дойдёт ногами: по расстоянию с запасом, не меньше {@link #WALK_BACK_TIMEOUT}
	 */
	private static long walkTime(int distance)
	{
		return Math.max(WALK_BACK_TIMEOUT, ((distance * 1000L) / WALK_SPEED) + 30000);
	}

	private static void wander(Player player, int min, int max)
	{
		final double angle = Rnd.nextDouble() * 2 * Math.PI;
		final int r = Rnd.get(min, max);
		final int x = player.getX() + (int) (Math.cos(angle) * r);
		final int y = player.getY() + (int) (Math.sin(angle) * r);
		final int z = GeoEngine.getInstance().getHeight(x, y, player.getZ());
		if (PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), x, y, z, player.getInstanceId()))
		{
			player.getAI().setIntentionMoveTo(new Location(x, y, z));
		}
	}

	// ---------- Рынок (патч 0035) ----------

	/**
	 * После дел в городе: в лавках на площади Гирана (охотники и живые игроки) есть вещь лучше надетой, не дороже магазина и по карману — туда:
	 * не в Гиране — телепорт на площадь (плата — как у гейткипера), дальше пешком к продавцу ({@link #shop}).
	 * @return пошёл за покупкой
	 */
	private static boolean goShopping(Hunter hunter, Player player, long now)
	{
		// Купить лучше надетого; нечего — продать из сумки в чью-нибудь скупку (раздел 4.29).
		PhantomMarket.Offer offer = PhantomMarket.findOffer(player);
		if (offer == null)
		{
			offer = PhantomMarket.findSale(player);
		}
		final Player seller = offer == null ? null : PhantomMarket.seller(offer);
		if (seller == null)
		{
			return false;
		}
		final boolean far = player.calculateDistance2D(seller) > MARKET_WALK;
		if (far && !payTicket(player, PhantomMarketTowns.ticket(player, seller)))
		{
			return false;
		}

		// Лишь купленный свиток можно сразу перепродать в своей лавке.
		hunter.storeTrip = hunter.storeTrip && !offer.sale() && offer.enchant();
		hunter.shop = offer;
		hunter.shopUntil = now + SHOP_TIMEOUT;
		if (offer.sale())
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " goes to sell " + offer.name() + (offer.count() > 1 ? " x" + offer.count() : "") + " to " + seller.getName() + " for " + offer.price() + (offer.count() > 1 ? " each" : "") + " (" + player.getAdena() + " adena).");
		}
		else
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " goes to buy " + offer.name() + " from " + seller.getName() + " for " + offer.price() + " (" + player.getAdena() + " adena).");
		}
		stop(player);
		if (player.isSitting())
		{
			player.standUp();
		}
		if (far)
		{
			player.teleToLocation(PhantomMarketTowns.arrival(seller), true);
		}
		return true;
	}

	/**
	 * Идёт к продавцу (или к скупщику, раздел 4.29); рядом — покупает в его лавке (продаёт в скупку), постоит и обратно на кач. Лавка свернулась
	 * или не дошёл за {@link #SHOP_TIMEOUT} — сразу обратно.
	 */
	private void shop(Hunter hunter, Player player, long now)
	{
		final Player seller = PhantomMarket.seller(hunter.shop);
		if ((seller == null) || (now > hunter.shopUntil))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " did not " + (hunter.shop.sale() ? "sell " : "buy ") + hunter.shop.name() + (seller == null ? ": the store is gone." : ": did not reach the " + (hunter.shop.sale() ? "buyer." : "seller.")));
			hunter.shop = null;
			backToHunt(hunter, player);
			return;
		}

		if (player.calculateDistance2D(seller) > SHOP_REACH)
		{
			if (!player.isMoving())
			{
				player.setRunning();
				final Location at = new Location(seller.getX(), seller.getY(), seller.getZ());
				if (!runRoute(player, at))
				{
					runTo(player, at);
				}
			}
			return;
		}

		boolean boughtScroll = false;
		if (hunter.shop.sale())
		{
			PhantomMarket.sell(player, hunter.shop);
		}
		else
		{
			final PhantomMarket.Offer offer = hunter.shop;
			boughtScroll = PhantomMarket.buy(player, offer) && offer.enchant();
			if (boughtScroll && PhantomHuntersConfig.HUNTER_REGULAR_BUYERS && !inNearTest(hunter))
			{
				if (hunter.regularBuyer == null)
				{
					hunter.regularBuyer = new PhantomRegularBuyer();
				}
				hunter.regularBuyer.bought(player, seller, offer.itemId(), offer.price(), now);
			}
		}
		hunter.shop = null;
		hunter.choresDone = true;
		final PhantomStoreTrip trip = boughtScroll && !inNearTest(hunter) && canResell(hunter, player, now) ? planStore(hunter, player, now) : null;
		if ((trip != null) && (hunter.storeTrip || takeStorePlace(now)) && goToStore(hunter, player, trip))
		{
			hunter.wantStore = false;
			return;
		}
		hunter.storeTrip = false;
		hunter.phaseUntil = now + Rnd.get(3000, 8000); // постоять у лавки, потом — town() вернёт на кач
	}

	// ---------- Сезонные события (раздел 4.34) ----------

	/** К NPC события — не чаще; дальше этого в городе не ходит; не дошёл за столько — бросил. */
	private static final long EVENT_VISIT_GAP = 1800000;
	private static final int EVENT_RANGE = 3000;
	private static final long EVENT_VISIT_TIMEOUT = 90000;

	/**
	 * В городе после дел: рядом стоит NPC идущего сезонного события ({@link PhantomSeasonal}) — сходить к нему.
	 * @return пошёл
	 */
	private static boolean goToEvent(Hunter hunter, Player player, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_SEASONAL_EVENTS || ((now - hunter.lastEventVisit) < EVENT_VISIT_GAP))
		{
			return false;
		}
		final Npc npc = PhantomSeasonal.nearestEventNpc(player, EVENT_RANGE);
		if (npc == null)
		{
			return false;
		}
		hunter.eventNpcId = npc.getObjectId();
		hunter.eventUntil = now + EVENT_VISIT_TIMEOUT;
		hunter.lastEventVisit = now;
		hunter.eventTitle = PhantomSeasonal.titleOf(npc);
		hunter.eventNpcName = npc.getName();
		hunter.eventResult = null;
		hunter.eventStandUntil = 0;
		if (player.isSitting())
		{
			player.standUp();
		}
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " goes to " + npc.getName() + " (" + PhantomSeasonal.eventOf(npc) + ", " + (int) player.calculateDistance2D(npc) + ").");
		return true;
	}

	/**
	 * Идёт к NPC события; рядом — делает, что умеет ({@link PhantomSeasonal#act}), стоит немного и обратно на кач (как после рынка).
	 */
	private void eventVisit(Hunter hunter, Player player, long now)
	{
		final WorldObject object = World.findObject(hunter.eventNpcId);
		final Npc npc = object instanceof Npc ? (Npc) object : null;
		if ((npc == null) || !npc.isSpawned() || (now > hunter.eventUntil))
		{
			hunter.eventNpcId = 0;
			hunter.eventStandUntil = 0;
			hunter.choresDone = true;
			hunter.phaseUntil = now + Rnd.get(3000, 8000);
			return;
		}
		if (player.calculateDistance2D(npc) > SHOP_REACH)
		{
			if (!player.isMoving())
			{
				player.setRunning();
				final Location at = new Location(npc.getX(), npc.getY(), npc.getZ());
				if (!runRoute(player, at))
				{
					runTo(player, at);
				}
			}
			return;
		}

		stop(player);
		final String done = PhantomSeasonal.act(player, npc);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " at " + npc.getName() + " (" + PhantomSeasonal.eventOf(npc) + "): " + (done != null ? done : "stands around") + ".");
		hunter.eventNpcId = 0;
		hunter.eventResult = done;
		hunter.choresDone = true;
		hunter.phaseUntil = now + Rnd.get(8000, 20000); // постоять у NPC события, потом — town() вернёт на кач
		hunter.eventStandUntil = hunter.phaseUntil;
	}

	/**
	 * Для «Мой мир» ({@code activity} в {@value #STATUS_FILE}): идёт к NPC сезонного события или стоит у него.
	 * @return дописал {@code ,"activity":{…}}
	 */
	private static boolean seasonalActivity(StringBuilder sb, Hunter hunter, long now)
	{
		final boolean going = hunter.eventNpcId != 0;
		if (!going && (now >= hunter.eventStandUntil))
		{
			return false;
		}
		sb.append(",\"activity\":{\"kind\":\"seasonal\",");
		FakePlayerBrain.field(sb, "title", hunter.eventTitle).append(',');
		FakePlayerBrain.field(sb, "stage", going ? "GOING" : "AT_NPC").append(',');
		FakePlayerBrain.field(sb, "npc", hunter.eventNpcName).append(",\"since\":").append(hunter.lastEventVisit);
		if (!going && (hunter.eventResult != null))
		{
			sb.append(',');
			FakePlayerBrain.field(sb, "result", hunter.eventResult);
		}
		sb.append('}');
		return true;
	}

	// ---------- Лавка ----------

	/** Партия для перепродажи сама даёт повод сесть в лавку. Лимит мест и перерыв между лавками прежние. */
	private boolean canResell(Hunter hunter, Player player, long now)
	{
		if (hunter.guest)
		{
			return false;
		}
		return ((now - hunter.lastStoreSession) >= STORE_COOLDOWN) && (PhantomScrollStock.offer(player, now) != null)
			&& (stores() < PhantomHuntersConfig.HUNTER_MAX_STORES);
	}

	private boolean wantsStore(Hunter hunter, Player player, long now)
	{
		if (hunter.guest)
		{
			return false;
		}
		// Пара самопроверки NEAR в Гиран лавкой не садится: шаги сценария ждут, пока проверяемый не в лавке (прогон H5 2026-10-26 — встал на 20 минут).
		if (inNearTest(hunter))
		{
			return false;
		}
		if (canResell(hunter, player, now))
		{
			return true;
		}
		// Ремесленник (HunterCraft): мастерская — не от нужды и не от товара, а по откату лавки; дальше общий предел мест.
		final boolean workshop = PhantomCraft.canOpenWorkshop(player) && ((now - hunter.lastStoreSession) >= STORE_COOLDOWN);
		// Продавать нечего — может, скупка (раздел 4.29): копит на вещь и накопил на неё больше половины.
		final boolean goods = !PhantomHunterOutfit.storeGoods(player).isEmpty();
		if (!workshop && ((!hunter.wantStore && ((now - hunter.lastStoreSession) < STORE_COOLDOWN)) || (!goods && (PhantomMarket.buyOrder(player, hunter.template) == null))))
		{
			return false;
		}
		// Лавка от нужды (патч 0035): садится, только когда не хватает адены на цель или сумка почти полна; стратег велел — садится и так.
		if (!workshop && goods && !hunter.wantStore && !PhantomMarket.needsStore(player, hunter.template))
		{
			return false;
		}

		return stores() < PhantomHuntersConfig.HUNTER_MAX_STORES;
	}

	/**
	 * На площадь Гирана: точка в кольце вокруг гейткипера на уровне площади ({@link #storePoint}); проверку зоны и соседей делает {@link #store} по прилёту.
	 * С {@code HunterMarketTowns} (раздел 4.240) часть лавок садится на втором рынке, а билет до площади стоит столько же, сколько у гейткипера.
	 * @return отправился; {@code false} — билет не оплачен, всё как было
	 */
	private static boolean goToStore(Hunter hunter, Player player, PhantomStoreTrip trip)
	{
		if (PhantomMarketTowns.blocked(trip.town()) || ((trip.fare() > 0) && !payTicket(player, trip.fare())))
		{
			return false;
		}
		hunter.phase = Phase.STORE;
		hunter.storeOpen = false;
		hunter.storeTries++;
		stop(player);
		if (player.isSitting())
		{
			player.standUp();
		}
		if ((trip.fare() > 0) || (hunter.storeTries <= 1))
		{
			hunter.storeKind = trip.kind(); // вторая попытка на той же площади — ради того же
		}
		if (!PhantomMarketTowns.enabled())
		{
			player.teleToLocation(storePoint(), false);
			return true;
		}
		hunter.storeTown = trip.town().id();
		player.teleToLocation(trip.town() == PhantomMarketTownModel.GIRAN ? storePoint() : PhantomMarketTowns.seat(trip.town()), false);
		return true;
	}

	/** @return куда лететь с лавкой и ради чего; {@code null} — дорога съест выручку (раздел 4.240) */
	private PhantomStoreTrip planStore(Hunter hunter, Player player, long now)
	{
		final PhantomMarketTownModel.Town town = PhantomMarketTowns.enabled() ? PhantomMarketTowns.choose(player, storesByTown(hunter), hunter.storeTries > 0 ? hunter.storeTown : null) : PhantomMarketTownModel.GIRAN;
		return (town == null) || PhantomMarketTowns.blocked(town) ? null : PhantomStoreTrip.plan(player, hunter.template, hunter.unsold, town, now);
	}

	/** Билет до рынка. С {@code HunterMarketTowns} — вся цена, и без неё не летит; без ключа — как прочие телепорты охотников. */
	private static boolean payTicket(Player player, long price)
	{
		if (!PhantomMarketTowns.enabled() && !PhantomFares.enabled())
		{
			payTeleport(player);
			return true;
		}
		if (price <= 0)
		{
			return true;
		}
		if ((player.getAdena() < price) || !PhantomCompat.reduceAdena(player, ItemProcessType.FEE, price, player, false))
		{
			return false;
		}
		java.util.logging.Logger.getLogger(PhantomHunterManager.class.getName() + ".fees").fine(() ->
			PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " paid teleport fee: " + price + " adena.");
		return true;
	}

	/**
	 * @return точка лавки: в кольце 250–800 вокруг гейткипера, на уровне площади ({@value #STORE_Z_TOLERANCE}), на ровном и с прямым путём от центра площади —
	 *         не постамент статуи и не ступени; не нашлось за 20 попыток — у самого центра площади
	 */
	static Location storePoint()
	{
		final Location safe = PhantomMarketTowns.refuge;
		if ((safe != null) && PhantomMarketTowns.blocked(PhantomMarketTownModel.GIRAN))
		{
			return new Location(safe.getX(), safe.getY(), safe.getZ());
		}
		final GeoEngine geo = GeoEngine.getInstance();
		for (int i = 0; i < 20; i++)
		{
			final double angle = Rnd.nextDouble() * 2 * Math.PI;
			final int r = Rnd.get(250, 800);
			final int x = GIRAN_SQUARE.getX() + (int) (Math.cos(angle) * r);
			final int y = GIRAN_SQUARE.getY() + (int) (Math.sin(angle) * r);
			final int z = geo.getHeight(x, y, GIRAN_SQUARE.getZ());
			if ((Math.abs(z - GIRAN_SQUARE.getZ()) > STORE_Z_TOLERANCE) || !flat(geo, x, y, z) || !PhantomCompat.canMoveToTarget(geo, GIRAN_SQUARE.getX(), GIRAN_SQUARE.getY(), GIRAN_SQUARE.getZ(), x, y, z, 0))
			{
				continue;
			}
			return new Location(x, y, z, Rnd.get(65536));
		}
		final int x = GIRAN_SQUARE.getX() + Rnd.get(-120, 120);
		final int y = GIRAN_SQUARE.getY() + Rnd.get(-120, 120);
		return new Location(x, y, geo.getHeight(x, y, GIRAN_SQUARE.getZ()), Rnd.get(65536));
	}

	/**
	 * @return вокруг точки ровно: высота соседей в {@value #STORE_FLAT_RADIUS} — в пределах {@value #STORE_FLAT_Z} (бордюр, край постамента — нет)
	 */
	private static boolean flat(GeoEngine geo, int x, int y, int z)
	{
		for (int dx = -STORE_FLAT_RADIUS; dx <= STORE_FLAT_RADIUS; dx += STORE_FLAT_RADIUS)
		{
			for (int dy = -STORE_FLAT_RADIUS; dy <= STORE_FLAT_RADIUS; dy += STORE_FLAT_RADIUS)
			{
				if (Math.abs(geo.getHeight(x + dx, y + dy, z) - z) > STORE_FLAT_Z)
				{
					return false;
				}
			}
		}
		return true;
	}

	private void store(Hunter hunter, Player player, long now)
	{
		if (!hunter.storeOpen)
		{
			if (!openStore(hunter, player, now))
			{
				if (hunter.storeTries >= STORE_TRIES)
				{
					hunter.storeTries = 0;
					hunter.lastStoreSession = now;
					backToHunt(hunter, player);
				}
				else
				{
					// Другая площадь — новый билет: и его должно окупить.
					final PhantomStoreTrip trip = planStore(hunter, player, now);
					if ((trip == null) || !goToStore(hunter, player, trip))
					{
						hunter.storeTries = 0;
						hunter.lastStoreSession = now;
						backToHunt(hunter, player);
					}
				}
			}
			return;
		}

		// Мастерская (HunterCraft): товара в ней нет — держится до конца времени; закрыли — тип лавки сменился, и ниже свернётся как обычная.
		if (player.getPrivateStoreType() == PrivateStoreType.MANUFACTURE)
		{
			if (now >= hunter.phaseUntil)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " closes the workshop; " + player.getAdena() + " adena.");
				backToHunt(hunter, player);
			}
			return;
		}

		// Время вышло, всё раскупили (в скупку — продали) или кто-то закрыл — свернуться и обратно на кач.
		final boolean buy = hunter.buyItemId > 0;
		if (((now >= hunter.phaseUntil) && !PhantomMarketDeals.waits(player, now)) || (player.getPrivateStoreType() != (buy ? PrivateStoreType.BUY : PrivateStoreType.SELL)) || ((buy ? player.getBuyList() : player.getSellList()).getItemCount() == 0))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " closes the store; " + player.getAdena() + " adena.");
			backToHunt(hunter, player);
		}
	}

	/**
	 * Настоящая личная лавка (как {@code SetPrivateStoreListSell}): ценное по цене магазина × характер, название — заготовка.
	 * @return открыл ли
	 */
	private boolean openStore(Hunter hunter, Player player, long now)
	{
		if (!player.canOpenPrivateStore() || (World.getFirstVisibleObject(player, Player.class, other -> other.isInStoreMode() && (player.calculateDistance2D(other) < STORE_SPACING)) != null))
		{
			return false;
		}

		final List<Item> goods = PhantomHunterOutfit.storeGoods(player);
		// Ремесленник (HunterCraft): мастерская — крафт из материалов покупателя, плата за работу. Есть что продать — через раз обычная лавка, иначе товар копился бы.
		final PhantomScrollStock.Lot scrolls = PhantomScrollStock.offer(player, now);
		if ((scrolls == null) && hunter.storeKind.workshop(!goods.isEmpty()) && PhantomCraft.openWorkshop(player))
		{
			hunter.storeOpen = true;
			hunter.storeTries = 0;
			hunter.lastStoreSession = now;
			hunter.phaseUntil = now + (Rnd.get(PhantomHuntersConfig.HUNTER_STORE_MIN_MINUTES, PhantomHuntersConfig.HUNTER_STORE_MAX_MINUTES) * 60000L);
			return true;
		}
		if (goods.isEmpty() && (scrolls == null))
		{
			if (openBuyStore(hunter, player, now))
			{
				return true;
			}
			hunter.storeTries = STORE_TRIES;
			return false;
		}

		// Цена — по характеру и от нужды (патч 0035): чем больше не хватает до цели, тем дешевле; не продалось раньше — ещё дешевле. И вслед за рейтами (раздел 4.92).
		final double factor = storeFactor(player, hunter.template, goods, hunter.unsold, 0);
		final TradeList list = player.getSellList();
		list.clear();
		list.setPackaged(false);
		final List<String> names = new ArrayList<>();
		final long listed = scrolls == null ? 0 : scrolls.list(player, list);
		if (listed > 0)
		{
			names.add(scrolls.item().getName() + " x" + listed + " " + scrolls.price() + " (paid " + scrolls.paid() + " each)");
		}
		final int slots = Math.max(0, player.getPrivateSellStoreLimit() - list.getItemCount());
		for (Item item : goods.subList(0, Math.min(goods.size(), slots)))
		{
			final long price = storePrice(item, factor);
			PhantomCompat.addTradeItem(list, item.getObjectId(), item.getCount(), price);
			names.add(item.getName() + (item.getCount() > 1 ? " x" + item.getCount() : "") + " " + price);
		}
		if (list.getItemCount() == 0)
		{
			hunter.storeTries = STORE_TRIES;
			return false;
		}

		list.setTitle(randomStoreTitle());
		PhantomPets.leaveSaddle(player); // HunterPets: лавка не верхом на страйдере
		player.sitDown();
		player.setPrivateStoreType(PrivateStoreType.SELL);
		player.broadcastUserInfo();
		player.broadcastPacket(new PrivateStoreMsgSell(player));
		hunter.storeOpen = true;
		hunter.storeTries = 0;
		hunter.lastStoreSession = now;
		hunter.phaseUntil = now + (Rnd.get(PhantomHuntersConfig.HUNTER_STORE_MIN_MINUTES, PhantomHuntersConfig.HUNTER_STORE_MAX_MINUTES) * 60000L);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " opens a store in " + PhantomMarketTowns.name(player).en() + ": " + list.getItemCount() + " items, price x" + String.format(Locale.ROOT, "%.2f", factor) + ": " + String.join(", ", names) + ".");
		return true;
	}

	/**
	 * Лавка скупки (раздел 4.29): «Куплю <вещь>» — то, на что копит, по цене из {@link PhantomMarket#buyOrder}. Адена на заказ у него есть: так проверяет и Mobius.
	 * @return открыл
	 */
	private static boolean openBuyStore(Hunter hunter, Player player, long now)
	{
		final PhantomMarket.Order order = PhantomMarket.buyOrder(player, hunter.template);
		if (order == null)
		{
			return false;
		}

		final TradeList list = player.getBuyList();
		list.clear();
		if (PhantomCompat.addBuyItem(list, order.itemId(), order.count(), order.price()) == null)
		{
			return false;
		}

		final String title = PhantomText.tr("Куплю ") + order.name();
		list.setTitle(title.length() > 29 ? title.substring(0, 29) : title);
		PhantomPets.leaveSaddle(player); // HunterPets: лавка не верхом на страйдере
		player.sitDown();
		player.setPrivateStoreType(PrivateStoreType.BUY);
		player.broadcastUserInfo();
		player.broadcastPacket(new PrivateStoreMsgBuy(player));
		hunter.storeOpen = true;
		hunter.buyItemId = order.itemId();
		PhantomScarcity.opened(player, order.itemId());
		hunter.storeTries = 0;
		hunter.lastStoreSession = now;
		hunter.phaseUntil = now + (Rnd.get(PhantomHuntersConfig.HUNTER_STORE_MIN_MINUTES, PhantomHuntersConfig.HUNTER_STORE_MAX_MINUTES) * 60000L);
		LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " opens a buy store in " + PhantomMarketTowns.name(player).en() + ": " + order.name() + (order.count() > 1 ? " x" + order.count() : "") + " for " + order.price() + " (shop " + order.shopPrice() + "); " + player.getAdena() + " adena.");
		return true;
	}

	/**
	 * Свернуть лавку; что не продалось — отметить (после двух лавок уйдёт NPC). Скупка: продали — надеть купленное.
	 */
	private static void closeStore(Hunter hunter, Player player)
	{
		if (!hunter.storeOpen)
		{
			return;
		}

		hunter.storeOpen = false;
		// Лот из прошлой лавки могли купить целиком. За оставшейся частью стопки сохраняем её историю.
		hunter.unsold.keySet().removeIf(id -> player.getInventory().getItemByObjectId(id) == null);
		if (hunter.buyItemId > 0)
		{
			final int itemId = hunter.buyItemId;
			hunter.buyItemId = 0;
			PhantomScarcity.closed(player);
			final boolean bought = player.getBuyList().getItemCount() == 0;
			player.getBuyList().clear();
			if (player.getPrivateStoreType() != PrivateStoreType.NONE)
			{
				player.setPrivateStoreType(PrivateStoreType.NONE);
				player.broadcastUserInfo();
			}
			if (player.isSitting())
			{
				player.standUp();
			}
			if (bought)
			{
				LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " got " + ItemData.getInstance().getTemplate(itemId).getName() + " in the buy store" + (PhantomHunterOutfit.equipBought(player, itemId) ? " and put it on" : "") + "; " + player.getAdena() + " adena.");
			}
			return;
		}
		for (Item item : PhantomHunterOutfit.storeGoods(player))
		{
			if (player.getSellList().getItems().stream().anyMatch(trade -> trade.getObjectId() == item.getObjectId()))
			{
				hunter.unsold.merge(item.getObjectId(), 1, Integer::sum);
			}
		}
		player.getSellList().clear();
		hunter.bagAfterTown = Math.min(hunter.bagAfterTown, player.getInventory().getSize());
		hunter.slotsAfterTown = Math.min(hunter.slotsAfterTown, player.getInventory().getNonQuestSize());
		hunter.loadAfterTown = Math.min(hunter.loadAfterTown, player.getCurrentLoad());
		if (player.getPrivateStoreType() != PrivateStoreType.NONE)
		{
			player.setPrivateStoreType(PrivateStoreType.NONE);
			player.broadcastUserInfo();
		}
		if (player.isSitting())
		{
			player.standUp();
		}
	}

	/** @param spent сколько ещё отдаст за дорогу до лавки */
	static double storeFactor(Player player, PhantomTemplate template, List<Item> goods, Map<Integer, Integer> unsold, long spent)
	{
		final boolean unsoldBefore = goods.stream().anyMatch(item -> unsold.containsKey(item.getObjectId()));
		return priceFactor(template) * PhantomMarket.desperation(player, template, unsoldBefore, spent) * PhantomMarket.rateFactor();
	}

	static long storePrice(Item item, double factor)
	{
		return PhantomScarcity.price(item.getId(), Math.max(1, Math.round(item.getTemplate().getReferencePrice() * factor)));
	}

	/**
	 * Характер в цене: 0,8–1,5 от цены магазина, у каждого своя (по имени).
	 */
	static double priceFactor(PhantomTemplate template)
	{
		return 0.8 + ((Math.abs(template.getName().toLowerCase().hashCode()) % 71) / 100.0);
	}

	// ---------- Пати по крику ----------

	/**
	 * Живой игрок написал в общий, торговый чат или крикнул (из {@code ChatGeneral}, {@code ChatTrade}, {@code ChatShout}): если это «ищу людей», свободные охотники его уровня и нужной роли просятся в пати.
	 * @param shouter кто написал
	 * @param type канал
	 * @param text что написал
	 * @return {@code true}, если кто-то откликнулся
	 */
	/**
	 * @param text строка в чате
	 * @return это поиск людей в пати: его разбирает {@link #onLfm}
	 */
	static boolean isLfm(String text)
	{
		if ((text == null) || OFFERING_OWN_ROLE.matcher(text).find() || SEEKING_ITEM_OR_ADVICE.matcher(text).find())
		{
			return false;
		}
		if (raidCall(text))
		{
			return true;
		}
		// «Лфм без бд» — сбор, «хил не нужен» — нет.
		final String requested = recruitmentText(text);
		return LFM.matcher(requested).find() && (PhantomPartyRoles.rejected(text).isEmpty() || !PhantomPartyRoles.wants(text).isEmpty() || gathering(requested));
	}

	/**
	 * @return это сбор пати на РБ (раздел 4.140): слово про РБ и слово про сбор или поиск людей
	 */
	static boolean raidCall(String text)
	{
		return RAID_WORD.matcher(text).find() && (LFM.matcher(text).find() || RAID_GATHER.matcher(text).find());
	}

	/**
	 * @return крик без вычеркнутых ролей («хил не нужен»): по нему ищутся нужные роли
	 */
	static String recruitmentText(String text)
	{
		return PhantomPartyRoles.requested(text);
	}

	/** Зовут в пати кого угодно: сказано про пати, людей или «лфм». */
	private static boolean gathering(String text)
	{
		final String line = text.toLowerCase();
		return WANT_PARTY.matcher(text).find() || line.contains("лфм") || line.contains("lfm");
	}

	public boolean onLfm(Player shouter, ChatType type, String text)
	{
		// «Нужен свс на час, 200к» — сначала наём ({@link PhantomServices}); взяться некому — обычный сбор. В белом чате услуг не слышат.
		return ((type != ChatType.GENERAL) && PhantomServices.hires(text) && PhantomServices.onShout(shouter, text)) || !lfm(shouter, type, text, false).isEmpty();
	}

	/** Самопроверка PARTYROLES: кричит охотник, откликнувшиеся сразу отпущены. */
	List<PhantomTemplate> shoutTest(Player shouter, String text)
	{
		final List<PhantomTemplate> came = new ArrayList<>();
		for (Hunter hunter : lfm(shouter, ChatType.SHOUT, text, true))
		{
			came.add(hunter.template);
			dismissCall(hunter.template, shouter);
		}
		return came;
	}

	private static int recruitmentSlots(Player recruiter)
	{
		final Party party = recruiter.getParty();
		return ((party == null) || party.isLeader(recruiter)) ? PhantomCompat.availablePartySlots(recruiter) : 0;
	}

	/**
	 * @param test самопроверка {@code HuntersSelfTest = LFM}: кричит сам охотник
	 * @return кто откликнулся
	 */
	private synchronized List<Hunter> lfm(Player shouter, ChatType type, String text, boolean test)
	{
		if (!PhantomHuntersConfig.HUNTER_LFM || !_wanted || (shouter == null) || (text == null) || !isLfm(text) || (!test && PhantomManager.getInstance().isPhantom(shouter)))
		{
			return List.of();
		}

		final boolean raid = raidCall(text);
		final List<PhantomPartyRoles.Part> wants = new ArrayList<>(PhantomPartyRoles.wants(text));
		// Таких охотников у хроники нет вовсе: «лфм нужен бафер» собирает, как «лфм».
		wants.removeIf(part -> _hunters.values().stream().noneMatch(hunter -> PhantomRoles.rank(part, hunter.template) >= 0));
		final List<PhantomPartyRoles.Part> rejected = PhantomPartyRoles.rejected(text);
		if (!raid && wants.isEmpty() && !gathering(text))
		{
			return List.of(); // «нужен совет» — не про пати
		}

		if (recruitmentSlots(shouter) == 0)
		{
			return List.of();
		}

		final long now = System.currentTimeMillis();
		final Long until = _lfmCooldowns.get(shouter.getObjectId());
		if ((until != null) && (now < until))
		{
			return List.of();
		}

		final int gap = raid ? RAID_LFM_LEVEL_GAP : LFM_LEVEL_GAP;
		final List<Hunter> candidates = new ArrayList<>();
		int pending = 0;
		for (Hunter hunter : _hunters.values())
		{
			if ((hunter.phase == Phase.RECRUIT) && (hunter.recruiterId == shouter.getObjectId()) && (now < hunter.phaseUntil))
			{
				pending++;
				continue;
			}
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player == null) || (player == shouter) || PhantomOutcast.child(hunter.template) || PhantomRed.is(player) || (hunter.phase != Phase.HUNT) || player.isDead() || player.isInParty() || (hunter.enemyId != 0) || (Math.abs(player.getLevel() - shouter.getLevel()) > PhantomRoles.inviteGap(player, shouter, gap)) || PhantomRelations.getInstance().isEnemy(player, shouter) || PhantomQuarrels.getInstance().bars(player, shouter) || (raid && PhantomQuarrels.getInstance().byTurn(player, shouter)))
			{
				continue;
			}
			// Свой рейд охотников, запись на ивент, дуэль, сцену и встречу с другим живым не бросает. С праздника на крик уходит.
			if ((PhantomRaid.getInstance().raidOf(player) != null) || PhantomEvents.getInstance().isBusy(player) || PhantomDuel.getInstance().isBusy(player) || PhantomOutcast.getInstance().plays(player) || (PhantomMeetings.due(player.getName(), now) && !PhantomMeetings.with(player, shouter)))
			{
				continue;
			}

			final boolean fits = PhantomPartyRoles.fits(raid, wants, rejected, hunter.template.getRole().name(), PhantomRoles.playerClass(hunter.template));
			if (!fits || ((type == ChatType.GENERAL) && (player.calculateDistance2D(shouter) > 1250)))
			{
				continue;
			}
			candidates.add(hunter);
		}

		final int slots = recruitmentSlots(shouter) - pending;
		if (candidates.isEmpty() || (slots <= 0))
		{
			return List.of();
		}

		Collections.shuffle(candidates);
		// Друг и тот, с кем договаривались, отзывается раньше прочих.
		final Set<Hunter> bonded = new HashSet<>();
		for (Hunter hunter : candidates)
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player != null) && PhantomRoles.bonded(player, shouter))
			{
				bonded.add(hunter);
			}
		}
		// Соклановцы — первыми (HunterClanCall).
		final Set<Hunter> clan = new HashSet<>();
		if (PhantomSorties.calls())
		{
			for (Hunter hunter : candidates)
			{
				if (PhantomHunterClans.clanmates(PhantomManager.getInstance().getPhantom(hunter.template), shouter))
				{
					clan.add(hunter);
				}
			}
		}
		candidates.sort(Comparator.comparingInt(hunter -> clan.contains(hunter) ? 0 : bonded.contains(hunter) ? 1 : 2));
		final List<Hunter> selected;
		if (raid)
		{
			selected = raidTeam(candidates, Math.min(RAID_LFM_SIZE, slots), wants, shouter);
		}
		else if (!wants.isEmpty())
		{
			selected = byRoles(candidates, wants, slots);
		}
		else
		{
			selected = mixed(new ArrayList<>(), candidates, Math.min(slots, 2), shouter);
		}
		final List<Hunter> recruited = new ArrayList<>();
		for (Hunter hunter : selected)
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player == null) || player.isDead() || player.isInParty() || (hunter.phase != Phase.HUNT))
			{
				continue;
			}
			hunter.recruiterId = shouter.getObjectId();
			hunter.recruitArrived = false;
			hunter.recruitRaid = raid;
			hunter.recruitArriveAt = now + Rnd.get(8000, 25000);
			hunter.phaseUntil = now + RECRUIT_WAIT;
			hunter.phase = Phase.RECRUIT;
			recruited.add(hunter);
			// Саппорт зовётся ролью: по «hierophant» не видно, что это пп, а будущий свс до сорокового — просто рыцарь.
			final String who = (hunter.template.getRole() == PhantomTemplate.Role.BUFFER ? PhantomSpeech.line(roleWord(hunter.template, player)) : player.getPlayerClass().name().replace('_', ' ').toLowerCase()) + " " + player.getLevel();
			if (raid)
			{
				PhantomChat.getInstance().hunterEvent(player, shouter, "LFM", shouter.getName() + " (" + shouter.getLevel() + " ур.) собирает пати на РБ: «" + text + "». Ты свободен и подходишь — напиши ему в личку коротко, что летишь к нему на РБ (ты " + who + ")", PhantomSpeech.format("иду на рб, я %s", who), 60000, true);
			}
			else
			{
				PhantomChat.getInstance().hunterEvent(player, shouter, "LFM", shouter.getName() + " (" + shouter.getLevel() + " ур.) пишет в чат: «" + text + "». Ты свободен и подходишь — напиши ему в личку коротко, что идёшь к нему в пати (ты " + who + ")", PhantomSpeech.format("го, я %s, кинь пати", who), 60000, true);
			}
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " answers the " + (raid ? "raid party call" : "LFM") + " of " + shouter.getName() + ".");
		}
		if (!recruited.isEmpty() && !test)
		{
			_lfmCooldowns.put(shouter.getObjectId(), now + LFM_COOLDOWN);
		}
		return recruited;
	}

	/**
	 * По одному на названную роль: сначала тот самый класс, нет его — любой этой роли, если просьба это терпит («нужен паладин» — да, «нужен свс» — нет).
	 */
	private static List<Hunter> byRoles(List<Hunter> candidates, List<PhantomPartyRoles.Part> wants, int slots)
	{
		final List<Hunter> team = new ArrayList<>();
		for (PhantomPartyRoles.Part want : wants)
		{
			Hunter best = null;
			int rank = Integer.MAX_VALUE;
			for (Hunter hunter : candidates)
			{
				final int one = PhantomRoles.rank(want, hunter.template);
				if ((one >= 0) && (one < rank) && !team.contains(hunter))
				{
					best = hunter;
					rank = one;
				}
			}
			if ((best != null) && (team.size() < slots))
			{
				team.add(best);
			}
		}
		return team;
	}

	/**
	 * Роли не названы. Бесплатных бафов в мире нет — первым идёт саппорт, если в пати никто не бафает; дальше бойцы и хилеры, последними — остальные бафферы.
	 * Второго певца, танцора, шамана и профета в пати не зовут.
	 * @param team кто уже идёт; сюда же добавляются остальные
	 * @param count сколько всего
	 */
	private static List<Hunter> mixed(List<Hunter> team, List<Hunter> candidates, int count, Player shouter)
	{
		final Set<String> seats = PhantomRoles.seats(shouter);
		team.forEach(hunter -> seats.add(PhantomRoles.seat(hunter.template)));
		seats.remove("");
		boolean needed = PhantomRoles.buffsNeeded() && !PhantomRoles.buffed(seats);
		for (int pass = 0; pass < 3; pass++)
		{
			for (Hunter hunter : candidates)
			{
				if (team.size() >= count)
				{
					return team;
				}
				final String seat = PhantomRoles.buffSeat(hunter.template);
				if (team.contains(hunter) || (seat.isEmpty() ? pass != 1 : seats.contains(seat) || !((pass == 2) || ((pass == 0) && needed))))
				{
					continue;
				}
				team.add(hunter);
				if (!seat.isEmpty())
				{
					seats.add(seat);
					needed = false;
				}
			}
		}
		return team;
	}

	/**
	 * Пати на РБ (раздел 4.140): названные роли, хилер, потом танк, если такие есть среди откликнувшихся, дальше — остальные.
	 * @param candidates свободные охотники, уже перемешанные
	 * @param slots сколько мест
	 * @param wants кого назвал позвавший
	 */
	private static List<Hunter> raidTeam(List<Hunter> candidates, int slots, List<PhantomPartyRoles.Part> wants, Player shouter)
	{
		final List<Hunter> team = byRoles(candidates, wants, slots);
		for (PhantomTemplate.Role role : new PhantomTemplate.Role[]
		{
			PhantomTemplate.Role.HEALER,
			PhantomTemplate.Role.TANK
		})
		{
			for (Hunter hunter : candidates)
			{
				if (team.stream().anyMatch(one -> one.template.getRole() == role))
				{
					break;
				}
				if ((team.size() < slots) && (hunter.template.getRole() == role))
				{
					team.add(hunter);
				}
			}
		}
		return mixed(team, candidates, slots, shouter);
	}

	/**
	 * Самопроверка SPOTDISPUTE ({@code HuntersSelfTest}, только на копии базы): живого играет охотник, его приводят на спот горячего охотника, рядом мобы. Дальше {@link PhantomSpotDispute#selfTest}.
	 */
	private void spotDisputeSelfTest()
	{
		final String tag = "PhantomSpotDispute: SelfTest SPOTDISPUTE: ";
		Hunter subject = null;
		Hunter other = null;
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player != null) && (player.getLevel() >= 10) && isHunting(player) && PhantomSpotDispute.hot(hunter.template, player.getName()) && !World.getVisibleObjectsInRange(player, Monster.class, 900).isEmpty())
			{
				subject = hunter;
				break;
			}
		}
		if (subject != null)
		{
			final Player player = PhantomManager.getInstance().getPhantom(subject.template);
			for (Hunter hunter : _hunters.values())
			{
				final Player candidate = hunter == subject ? null : PhantomManager.getInstance().getPhantom(hunter.template);
				if ((candidate != null) && isHunting(candidate) && (Math.abs(candidate.getLevel() - player.getLevel()) <= 3) && !PhantomRelations.getInstance().isFriend(player, candidate))
				{
					other = hunter;
					break;
				}
			}
		}
		if (other == null)
		{
			LOGGER.warning(tag + "no pair of a hot hunter on a spot with mobs and a peer to play the living player.");
			return;
		}
		final Player player = PhantomManager.getInstance().getPhantom(subject.template);
		final Player live = PhantomManager.getInstance().getPhantom(other.template);
		final long now = System.currentTimeMillis();
		stop(live);
		other.spot = subject.spot;
		other.roams = 0;
		other.lastActive = now;
		other.spotSince = now;
		other.nextThink = now + 3600000;
		other.choice = null;
		subject.spotSince = now - 600000;
		subject.nextThink = now + 3600000;
		live.teleToLocation(new Location(player.getX(), player.getY(), player.getZ()), true);
		PhantomNear.getInstance().testPlayer(live);
		PhantomSpotDispute.getInstance().selfTest(tag, player, live, subject.template, () -> PhantomNear.getInstance().testPlayer(null));
	}

	/**
	 * Самопроверка REGULARS ({@code HuntersSelfTest}, только на копии базы): сначала мир, какой он без завсегдатаев; ключ включается, охотники дважды выбирают спот заново,
	 * второй выбор сверяется с первым; через три минуты — кто реально стоит рядом с кем. Живого играет охотник: кто из ровни придёт к нему, не больше ли предела. Ключ возвращается.
	 */
	private void regularsSelfTest()
	{
		final String tag = getClass().getSimpleName() + ": SelfTest REGULARS: ";
		final boolean keyWas = PhantomHuntersConfig.HUNTER_REGULARS;
		PhantomHuntersConfig.HUNTER_REGULARS = false;
		regularsReport(tag, "key off, the world as it chose");
		PhantomHuntersConfig.HUNTER_REGULARS = true;
		final Map<String, HuntSpot> first = regularsPick();
		regularsReport(tag, "key on, first pick");
		ThreadPool.schedule(() ->
		{
			final Map<String, HuntSpot> second = regularsPick();
			int same = 0;
			for (Map.Entry<String, HuntSpot> entry : second.entrySet())
			{
				same += entry.getValue() == first.get(entry.getKey()) ? 1 : 0;
			}
			LOGGER.info(tag + "second pick: the same spot as the first for " + same + " of " + second.size() + " hunters.");
			regularsReport(tag, "key on, second pick");
		}, 60000);
		ThreadPool.schedule(() ->
		{
			regularsReport(tag, "key on, after three minutes");
			regularsLiving(tag);
			PhantomHuntersConfig.HUNTER_REGULARS = keyWas;
			LOGGER.info(tag + "done.");
		}, 240000);
	}

	private Map<String, HuntSpot> regularsPick()
	{
		final Map<String, HuntSpot> picked = new HashMap<>();
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player != null) && !player.isDead() && (hunter.phase == Phase.HUNT))
			{
				goToSpot(hunter, player, null);
				picked.put(hunter.template.getName(), hunter.spot);
			}
		}
		return picked;
	}

	/**
	 * В лог: сколько охотников выбрали места и с кем; сколько реально видит другого охотника в {@link #CROWD_RANGE}; самые людные места.
	 */
	private void regularsReport(String tag, String title)
	{
		final Map<String, Integer> places = new HashMap<>();
		final List<Player> world = inWorld();
		int planned = 0;
		int biggest = 0;
		int total = 0;
		for (Hunter hunter : _hunters.values())
		{
			final HuntSpot spot = hunter.spot;
			if ((spot == null) || (PhantomManager.getInstance().getPhantom(hunter.template) == null))
			{
				continue;
			}
			total++;
			places.merge(spot.name, 1, Integer::sum);
			final int around = crowd(spot, PhantomManager.getInstance().getPhantom(hunter.template));
			planned += around > 0 ? 1 : 0;
			biggest = Math.max(biggest, around + 1);
		}
		int seeing = 0;
		for (Player player : world)
		{
			for (Player other : world)
			{
				if ((other != player) && PhantomSpotFloors.close(player.getX(), player.getY(), player.getZ(), other.getX(), other.getY(), other.getZ(), CROWD_RANGE))
				{
					seeing++;
					break;
				}
			}
		}
		final List<Map.Entry<String, Integer>> top = new ArrayList<>(places.entrySet());
		top.sort(Map.Entry.<String, Integer> comparingByValue().reversed());
		final long hot = places.values().stream().filter(count -> count >= 3).count();
		LOGGER.info(tag + title + ": " + total + " hunters on " + places.size() + " places, " + hot + " places with 3+, biggest crowd " + biggest + "; with a neighbour by the spot " + planned + ", really seeing another hunter " + seeing + " of " + world.size() + "; top " + top.subList(0, Math.min(6, top.size())) + ".");
	}

	/**
	 * Живого играет охотник средних уровней на споте: его завсегдатаи — всегда одни и те же, на споте их не больше {@code HunterRegularsNearLiving}.
	 */
	private void regularsLiving(String tag)
	{
		Hunter living = null;
		Player livingPlayer = null;
		int best = -1;
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player != null) && (hunter.phase == Phase.HUNT) && (hunter.spot != null))
			{
				int peers = 0;
				for (Player other : inWorld())
				{
					peers += (other != player) && (Math.abs(other.getLevel() - player.getLevel()) <= 2) ? 1 : 0;
				}
				if (peers > best)
				{
					best = peers;
					living = hunter;
					livingPlayer = player;
				}
			}
		}
		if (livingPlayer == null)
		{
			LOGGER.warning(tag + "no hunter on a spot to play the living player.");
			return;
		}
		PhantomRegulars.testLiving(livingPlayer);
		try
		{
			final List<String> peers = new ArrayList<>();
			final List<String> regulars = new ArrayList<>();
			final List<String> came = new ArrayList<>();
			for (Hunter hunter : _hunters.values())
			{
				final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
				if ((player == null) || (player == livingPlayer) || player.isDead() || (hunter.phase != Phase.HUNT) || (Math.abs(player.getLevel() - livingPlayer.getLevel()) > 4))
				{
					continue;
				}
				peers.add(player.getName());
				if (PhantomRegulars.regularOf(player.getName(), livingPlayer.getName()))
				{
					regulars.add(player.getName());
				}
				goToSpot(hunter, player, null);
				if ((hunter.spot == living.spot) && !came.contains(player.getName()))
				{
					came.add(player.getName());
				}
			}
			LOGGER.info(tag + livingPlayer.getName() + " (" + livingPlayer.getLevel() + ") plays the living player on " + living.spot + ": peers " + peers.size() + ", his regulars " + regulars + ", came " + came + ", limit " + PhantomHuntersConfig.HUNTER_REGULARS_NEAR_LIVING + ", crowd on the spot now " + crowd(living.spot, livingPlayer) + ".");
		}
		finally
		{
			PhantomRegulars.testLiving(null);
		}
	}

	/**
	 * Самопроверка пати по крику без клиента ({@code HuntersSelfTest = LFM}, один раз на каждое новое {@code HuntersSelfTestId}): охотник «кричит» «лфм нужен дд», через 40 с — инвайт тому, кто откликнулся, через 100 с — отпустить. Каждый шаг — в лог с пометкой SelfTest.
	 */
	/**
	 * Самопроверка {@code HuntersSelfTest = GEARBEHIND} (раздел 4.97, только на копии базы): охотник ближнего боя, маг и лучник на 57-м с первой профой, в стартовом оружии — как после рейда, поднявшего за один килл.
	 * С 460к: профу не берёт, оружие и что осталось на броню покупает. Дальше оружие в грейде: запас на профу вернулся, шмот ждёт. Без денег: смерти уводят глубже обычных восьми уровней, спот находится; оружие догнало уровень — обычные восемь.
	 */
	private void gearBehindSelfTest()
	{
		final String tag = "SelfTest GEARBEHIND: ";
		final List<String> failed = new ArrayList<>();
		final Set<String> kinds = new HashSet<>();
		for (Player player : inWorld())
		{
			final Hunter hunter = _hunters.get(player.getName().toLowerCase());
			if ((hunter != null) && !player.isDead() && !player.isInParty() && (player.getLevel() < 57) && !hunter.template.isReaper() && kinds.add(PhantomHunterOutfit.testKind(hunter.template)))
			{
				gearBehindCase(tag + player.getName() + " (" + PhantomHunterOutfit.testKind(hunter.template) + "): ", hunter, player, failed);
			}
		}
		LOGGER.info(tag + "done, kinds " + kinds + ", " + (failed.isEmpty() ? "passed." : "FAILED: " + failed));
	}

	private void gearBehindCase(String tag, Hunter hunter, Player player, List<String> failed)
	{
		final PhantomTemplate template = hunter.template;
		player.setPlayerClass(template.getClassId(20));
		player.setBaseClass(template.getClassId(20));
		player.addExpAndSp(ExperienceData.getInstance().getExpForLevel(57) - player.getExp(), 0);
		PhantomHunterOutfit.testStrip(player, template, 460000);
		final int tier = player.getPlayerClass().level();
		final long due = PhantomHunterOutfit.professionDue(player);
		gearCheck(tag, failed, "1. отстал, запаса нет", PhantomHunterOutfit.gearBehind(player) && (PhantomHunterOutfit.professionReserve(player) == 0) && (due > 0), "уровень " + player.getLevel() + ", грейд " + PhantomHunterOutfit.testWeaponGrade(player) + ", профа " + due);

		List<String> done = PhantomHunterOutfit.townChores(player, template, hunter.unsold);
		gearCheck(tag, failed, "2. сначала оружие, профу не взял", (PhantomHunterOutfit.testWeaponGrade(player) >= 1) && (player.getPlayerClass().level() == tier) && done.contains("оружие отстало: сначала шмот"), done + ", адена " + player.getAdena());
		final int weapon = player.getInventory().getPaperdollItemId(Inventory.PAPERDOLL_RHAND);
		final int chest = player.getInventory().getPaperdollItemId(Inventory.PAPERDOLL_CHEST);
		gearCheck(tag, failed, "3. оружие догнало, запас вернулся", !PhantomHunterOutfit.gearBehind(player) && (PhantomHunterOutfit.professionReserve(player) == due), "оружие " + weapon + ", запас " + PhantomHunterOutfit.professionReserve(player));

		done = PhantomHunterOutfit.townChores(player, template, hunter.unsold);
		gearCheck(tag, failed, "4. копит на профу, шмот ждёт", (player.getInventory().getPaperdollItemId(Inventory.PAPERDOLL_RHAND) == weapon) && (player.getInventory().getPaperdollItemId(Inventory.PAPERDOLL_CHEST) == chest) && done.stream().anyMatch(line -> line.startsWith("копит на профу")), done.toString());

		PhantomHunterOutfit.testStrip(player, template, 0);
		final int limit = PhantomHunterOutfit.behindLevels(player);
		int shy = nextShy(0, limit);
		final int first = shy;
		for (int death = 0; death < 20; death++)
		{
			shy = nextShy(shy, limit);
		}
		gearCheck(tag, failed, "5. без денег смерти уводят до мобов под оружие", (first == (SHY_STEP * 3)) && (shy == limit) && (limit > SHY_MAX), "первая " + first + ", предел " + limit + ", итог " + shy);

		hunter.shy = limit;
		hunter.shyUntil = System.currentTimeMillis() + SHY_TIME;
		final HuntSpot low = pickSpot(player, null, null, 6, false, crowds(player));
		gearCheck(tag, failed, "6. спот для него есть и по оружию", (low != null) && (low.level <= ((player.getLevel() - limit) + 8)), low == null ? "нет" : low.name + ", мобы " + low.min + "-" + low.max);

		PhantomHunterOutfit.testStrip(player, template, 3000000);
		done = PhantomHunterOutfit.townChores(player, template, hunter.unsold);
		relaxShy(hunter, player);
		gearCheck(tag, failed, "7. оделся — обычные восемь уровней", !PhantomHunterOutfit.gearBehind(player) && (hunter.shy == SHY_MAX) && (nextShy(0, PhantomHunterOutfit.behindLevels(player)) == SHY_STEP), done + ", вниз " + hunter.shy);
		hunter.shy = 0;
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = CLANSAVE} (раздел 4.121, только на копии базы): глава клана 1-го уровня копит на 2-й. Оружие отстало — уровень не платит, шмот покупает; заточка и взносы ждут; ровно при цене уровня свободными — платит ровно её.
	 * Заодно патч 0200: закрытая лавка не выводит фантома из мира.
	 */
	private void clanSaveSelfTest()
	{
		final String tag = "SelfTest CLANSAVE: ";
		final List<String> failed = new ArrayList<>();
		final boolean key = PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING;
		PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING = true;
		try
		{
			Player leader = null;
			for (Player player : inWorld())
			{
				if ((player.getLevel() >= 40) && (player.getClan() != null) && (player.getClan().getLevel() == 1) && (PhantomHunterClans.levelSaving(player) > 0) && !player.isInParty())
				{
					leader = player;
					break;
				}
			}
			if (leader == null)
			{
				LOGGER.warning(tag + "needs a leader of level 40+ in a clan of level 1 with members for the next level.");
				return;
			}
			final Hunter hunter = _hunters.get(leader.getName().toLowerCase());
			final PhantomTemplate template = hunter.template;
			final Clan clan = leader.getClan();
			final PhantomHunterClans clans = PhantomHunterClans.getInstance();
			final long cost = PhantomHunterClans.levelSaving(leader);
			LOGGER.info(tag + leader.getName() + " (" + leader.getLevel() + "), clan " + clan.getName() + " of " + clan.getMembersCount() + ", " + leader.getAdena() + " adena, treasury " + clan.getWarehouse().getAdena() + ".");
			gearCheck(tag, failed, "1. копит на уровень", cost == PhantomCompat.clanLevelAdena(2), "копилка " + cost);

			PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING = false;
			gearCheck(tag, failed, "2. ключ выключен: копилки нет", (PhantomHunterClans.levelSaving(leader) == 0) && (PhantomHunterOutfit.spareAdena(leader) == (PhantomHunterOutfit.freeAdena(leader) - PhantomDreams.saving(leader))), "на необязательное " + PhantomHunterOutfit.spareAdena(leader));
			PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING = true;

			PhantomHunterOutfit.testStrip(leader, template, cost * 2);
			gearCheck(tag, failed, "3. оружие отстало: уровень не платит", PhantomHunterOutfit.gearBehind(leader) && !clans.levelUp(clan, leader) && (clan.getLevel() == 1) && (leader.getAdena() == (cost * 2)), "адена " + leader.getAdena() + ", грейд " + PhantomHunterOutfit.testWeaponGrade(leader));

			List<String> done = PhantomHunterOutfit.townChores(leader, template, hunter.unsold);
			gearCheck(tag, failed, "4. шмот не ждёт копилку", (PhantomHunterOutfit.testWeaponGrade(leader) >= 1) && (clan.getLevel() == 1) && done.stream().anyMatch(line -> line.startsWith("копит на уровень клана")), done + ", адена " + leader.getAdena());

			setAdena(leader, cost / 2);
			final long enchantBefore = leader.getAdena();
			final List<String> saved = PhantomEnchant.chore(leader, template);
			gearCheck(tag, failed, "5. заточка за адену ждёт", leader.getAdena() == enchantBefore, saved + ", адена " + enchantBefore + " -> " + leader.getAdena());
			PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING = false;
			final List<String> spent = PhantomEnchant.chore(leader, template);
			PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING = true;
			LOGGER.info(tag + "   ключ выключен, те же деньги: " + spent + ", адена " + enchantBefore + " -> " + leader.getAdena() + ".");
			setAdena(leader, cost / 2);

			final long treasury = clan.getWarehouse().getAdena();
			final List<String> gifts = new ArrayList<>();
			PhantomClanHallLogic.INSTANCE.town(leader, template, gifts);
			gearCheck(tag, failed, "6. взнос в казну ждёт", (clan.getWarehouse().getAdena() == treasury) && (PhantomHunterOutfit.spareAdena(leader) < 0), "казна " + treasury + " -> " + clan.getWarehouse().getAdena() + ", " + gifts + ", на вещь копит " + (PhantomHunterOutfit.want(leader, template) != null));

			gearCheck(tag, failed, "7. половины цены мало", !clans.levelUp(clan, leader) && (clan.getLevel() == 1), "адена " + leader.getAdena());

			setAdena(leader, ((cost - 1) - PhantomHunterOutfit.freeAdena(leader)) + leader.getAdena());
			gearCheck(tag, failed, "8. свободных на монету меньше цены: ждёт", !PhantomHunterOutfit.gearBehind(leader) && (PhantomHunterOutfit.freeAdena(leader) == (cost - 1)) && !clans.levelUp(clan, leader) && (clan.getLevel() == 1), "адена " + leader.getAdena() + ", свободных " + PhantomHunterOutfit.freeAdena(leader));

			setAdena(leader, leader.getAdena() + 1);
			final long before = leader.getAdena();
			gearCheck(tag, failed, "9. хватило: платит цену уровня", clans.levelUp(clan, leader) && (clan.getLevel() == 2) && ((before - leader.getAdena()) == cost), "уровень " + clan.getLevel() + ", заплатил " + (before - leader.getAdena()));
			gearCheck(tag, failed, "10. оплатил: копилки нет", PhantomHunterClans.levelSaving(leader) == 0, "копилка " + PhantomHunterClans.levelSaving(leader));

			leader.setPrivateStoreType(PrivateStoreType.SELL);
			leader.setPrivateStoreType(PrivateStoreType.NONE);
			gearCheck(tag, failed, "11. закрытая лавка не выводит из мира", (World.getPlayer(leader.getName()) == leader) && leader.isOnline() && PhantomManager.getInstance().isPhantom(leader), "в мире " + (World.getPlayer(leader.getName()) == leader) + ", клиента нет " + (leader.getClient() == null));
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, tag + e.getMessage(), e);
			failed.add(String.valueOf(e));
		}
		finally
		{
			PhantomHuntersConfig.HUNTER_CLAN_LEVEL_SAVING = key;
		}
		LOGGER.info(tag + "done, " + (failed.isEmpty() ? "passed." : "FAILED: " + failed));
	}

	private static void setAdena(Player player, long adena)
	{
		if (player.getAdena() > adena)
		{
			PhantomCompat.reduceAdena(player, ItemProcessType.FEE, player.getAdena() - adena, player, false);
		}
		else if (player.getAdena() < adena)
		{
			PhantomCompat.addAdena(player, ItemProcessType.REWARD, adena - player.getAdena(), null, false);
		}
	}

	private static void gearCheck(String tag, List<String> failed, String step, boolean ok, String detail)
	{
		LOGGER.info(tag + step + (ok ? ": ok" : ": FAIL") + " (" + detail + ").");
		if (!ok)
		{
			failed.add(tag + step);
		}
	}

	/** {@code HuntersSelfTest = FISHING}: охотники с кача, которым по карману, идут рыбачить сейчас. Дальше вечер идёт сам, итог — строки PhantomFishing в логе. */
	private void fishingSelfTest()
	{
		int sent = 0;
		String refused = "no hunters on a spot";
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player == null) || (hunter.phase != Phase.HUNT) || (hunter.enemyId != 0) || PhantomEvents.getInstance().isBusy(player) || (PhantomRaid.getInstance().raidOf(player) != null))
			{
				continue;
			}
			final String why = PhantomFishing.selfTest(player);
			if (why == null)
			{
				stop(player);
				hunter.spot = null;
				if (++sent >= PhantomHuntersConfig.HUNTER_FISHING_MAX)
				{
					break;
				}
			}
			else
			{
				refused = why;
			}
		}
		LOGGER.info(getClass().getSimpleName() + ": Self test FISHING: " + sent + " hunters go fishing" + (sent == 0 ? ", last refusal: " + refused : "") + ".");
	}

	private void selfTest()
	{
		final int done = GlobalVariablesManager.getInstance().getInt(SELF_TEST_VARIABLE, 0);
		if (PhantomHuntersConfig.HUNTERS_SELF_TEST_ID == done)
		{
			return;
		}

		// Рыбаку (FISHING) — места у воды: ищутся вне тика.
		if ("FISHING".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) && !PhantomFishing.ready())
		{
			return;
		}

		// Истории Танатоса — население: злые, добрые и свободная обычная пешка.
		if (("OUTCAST".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "OUTCAST_TRIAL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST)) && (inWorld().size() < Math.min(80, worldSize())))
		{
			return;
		}

		// Окнам нужен зритель: ждём, пока в мире появится хоть один охотник.
		final boolean ui = "UI".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final List<HunterView> views = ui ? views() : List.of();
		if (ui && views.isEmpty())
		{
			return;
		}
		// Стратегу нужен охотник на споте, лучше сильнее 20-го. Охотники входят по одному за тик, и сильный мог ещё не войти: ждём всех, но не дольше MIND_TEST_WAIT.
		// Шагу 6 (NEAR) — пара на споте: проверяемый (лучше хилер с ресом) и «живой» рядом по уровню.
		// Сезонным (SEASONAL) — сильнейший охотник: ждём всех так же (прогон H5 2026-10-26 — сразу после старта «no hunter in the world»).
		// Бирже (EXCHANGE) — покупатель посильнее и продавец: ждём так же.
		final boolean mind = "MIND".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean nearTest = "NEAR".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean seasonal = "SEASONAL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean exchange = "EXCHANGE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean regulars = "REGULARS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean dispute = "SPOTDISPUTE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean rivals = "RAIDRIVAL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean stories = "STORIES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean history = "HISTORY".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean absence = "ABSENCE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean worldAge = "WORLDAGE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean huntersMax = "HUNTERSMAX".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		if (mind || nearTest || seasonal || exchange || regulars || dispute || rivals || stories || history || absence || worldAge || huntersMax)
		{
			final String test = mind ? "MIND" : nearTest ? "NEAR" : seasonal ? "SEASONAL" : regulars ? "REGULARS" : dispute ? "SPOTDISPUTE" : rivals ? "RAIDRIVAL" : stories ? "STORIES" : history ? "HISTORY" : absence ? "ABSENCE" : worldAge ? "WORLDAGE" : huntersMax ? "HUNTERSMAX" : "EXCHANGE";
			final boolean ready = mind ? (mindTestHunter() != null) : nearTest ? (nearTestPair() != null) : !inWorld().isEmpty();
			if (!ready)
			{
				return;
			}
			final long now = System.currentTimeMillis();
			final long inWorld = _hunters.values().stream().filter(hunter -> PhantomManager.getInstance().getPhantom(hunter.template) != null).count();
			if (_mindWaitSince == 0)
			{
				_mindWaitSince = now;
				LOGGER.info(getClass().getSimpleName() + ": SelfTest " + test + ": waits for all hunters to enter (" + inWorld + " of " + worldSize() + "), at most " + (MIND_TEST_WAIT / 1000) + " s.");
			}
			if ((inWorld < worldSize()) && ((now - _mindWaitSince) < (huntersMax ? HUNTERS_MAX_TEST_WAIT : worldAge ? WORLD_AGE_TEST_WAIT : MIND_TEST_WAIT)))
			{
				return;
			}
			LOGGER.info(getClass().getSimpleName() + ": SelfTest " + test + ": picks hunters after " + ((now - _mindWaitSince) / 1000) + " s, " + inWorld + " of " + worldSize() + " hunters in the world.");
			_mindWaitSince = 0;
		}
		// Случайностям людей и петиции (разделы 4.76 и 4.77) нужны охотники в мире: входят по одному, случайностям — побольше.
		final boolean moments = "MOMENTS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean quarrels = "QUARRELS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean familiar = "RIVALS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean petition = "PETITION".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean twinks = "TWINKS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean buddies = "BUDDIES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean buddyRes = "BUDDYRES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean recs = "RECS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean eventBoard = "EVENTBOARD".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean events = "EVENTS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean gearBehind = "GEARBEHIND".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean raidReach = "RAIDREACH".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean bounty = "BOUNTY".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean errand = "ERRAND".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean service = "SERVICE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean chain = "CRAFTCHAIN".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean scarcity = "SCARCITY".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean caravan = "CARAVAN".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean marketTowns = "MARKETTOWNS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean fares = "FARES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean playerMarket = "PLAYERMARKET".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean newBuddies = "NEWBUDDIES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean friends = "FRIENDS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean bonds = "BONDS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean packs = "PACKS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanFate = "CLANFATE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean packCalls = "PACKCALLS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanDuelTest = "CLANDUEL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean pkNature = "PKNATURE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		if (((packs || pkNature || clanDuelTest || packCalls || friends || newBuddies || errand || service || chain || scarcity || bounty || moments || quarrels || familiar || twinks || buddies || buddyRes || recs || eventBoard || gearBehind || raidReach || playerMarket || bonds || clanFate || events || marketTowns || fares || caravan) && (inWorld().size() < 12)) || (petition && inWorld().isEmpty()))
		{
			return;
		}
		// Кланам нужны двое охотников в мире (раздел 4.41).
		final boolean clan = "CLAN".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		if (clan && (inWorld().size() < 2))
		{
			return;
		}
		// Живым кланам — пятеро свободных от 10-го уровня (раздел 4.50); охотники входят по одному — ждём. Войнам — так же.
		final boolean clanLife = "CLANLIFE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanWar = "CLANWAR".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanWarPlayer = "CLANWARPLAYER".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanBoard = "CLANBOARD".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean boardShop = "BOARDSHOP".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanCrest = "CLANCREST".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean allies = "ALLIES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		// Подгруппам, складу и холлу нужны кланы с людьми в мире: ждём большинство охотников.
		final boolean subUnits = "SUBUNITS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanStock = "CLANSTOCK".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanHall = "CLANHALL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanSave = "CLANSAVE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean chatBank = "CHATBANK".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean clanInvite = "CLANINVITE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean allyInvite = "ALLYINVITE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean noblesse = "NOBLESSE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		final boolean cures = "CURES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST);
		if ((subUnits || clanStock || clanHall || clanSave || chatBank || clanInvite || allyInvite || noblesse || cures || "PARTYBUFFS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST)) && (inWorld().size() < Math.min(80, worldSize())))
		{
			return;
		}
		if (("SIEGE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "FAVORS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "GESTURES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "ONLINE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST)) && (inWorld().stream().filter(p -> p.getClan() == null).count() < 12))
		{
			return;
		}
		if ((clanLife || clanWar || clanWarPlayer || clanBoard || boardShop || clanCrest || allies) && (inWorld().stream().filter(p -> (p.getLevel() >= 10) && (p.getClan() == null)).count() < 12))
		{
			return;
		}
		if (clanCrest && !PhantomClanCrests.getInstance().ready())
		{
			return;
		}
		// Мечте нужен осмотр: обходит по восемь охотников за пять секунд.
		if ("DREAMS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) && (PhantomDreams.chosen(inWorld()) < Math.min(400, (worldSize() * 2) / 5)))
		{
			return;
		}
		// Тату нужны пешки с 40-го и второй профой, совместному квесту — с 60-го: ждём большинство в мире.
		if (("KITS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "QUESTTOGETHER".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "REALQUESTS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST)) && (inWorld().size() < Math.min(80, worldSize())))
		{
			return;
		}
		// Заряды воина (раздел 4.150) и жизненный цикл (4.151): ждём большинство в мире.
		if (("CHARGES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "LIFECYCLE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "CONSTA".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "COMBOS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST)) && (inWorld().size() < Math.min(80, worldSize())))
		{
			return;
		}

		GlobalVariablesManager.getInstance().set(SELF_TEST_VARIABLE, PhantomHuntersConfig.HUNTERS_SELF_TEST_ID);
		GlobalVariablesManager.getInstance().storeMe();
		if ("STRATEGY".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			strategySelfTest();
			return;
		}
		if (bounty)
		{
			PhantomBounty.getInstance().selfTest(inWorld());
			return;
		}
		if (errand)
		{
			PhantomErrands.selfTest(inWorld());
			return;
		}
		if (service)
		{
			PhantomServices.selfTest(inWorld());
			return;
		}
		if (caravan)
		{
			PhantomCaravan.getInstance().selfTest(inWorld());
			return;
		}
		if (marketTowns)
		{
			PhantomMarketTownsTest.start(inWorld());
			return;
		}
		if (playerMarket)
		{
			PhantomPlayerMarketTest.start(inWorld());
			return;
		}
		if (chain)
		{
			PhantomCraftChain.getInstance().selfTest(inWorld());
			return;
		}
		if (scarcity)
		{
			PhantomScarcity.selfTest(inWorld());
			return;
		}
		if (subUnits || clanStock || clanHall)
		{
			synchronized (PhantomHunterClans.getInstance())
			{
				if (subUnits)
				{
					PhantomSubUnits.selfTest(inWorld());
				}
				else if (clanStock)
				{
					PhantomClanStock.selfTest(inWorld());
				}
				else
				{
					PhantomClanHallLogic.INSTANCE.selfTest(inWorld());
				}
			}
			return;
		}
		if (chatBank)
		{
			PhantomChatBank.selfTest(inWorld());
			return;
		}
		if (clanInvite)
		{
			PhantomClanInvite.selfTest(inWorld());
			return;
		}
		if (fares)
		{
			PhantomFaresTest.start(inWorld());
			return;
		}
		if (allyInvite)
		{
			PhantomAlly.selfTest(inWorld());
			return;
		}
		if (noblesse)
		{
			PhantomPartyNoblesse.selfTest(inWorld());
			return;
		}
		if (cures)
		{
			PhantomSupport.selfTest(inWorld());
			return;
		}
		if ("PARTYBUFFS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomPartyBuffsCheck.selfTest(inWorld());
			return;
		}
		if ("CONSTA".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomConsta.selfTest(inWorld());
			return;
		}
		if ("FARLIFE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomFarLife.getInstance().selfTest(System.currentTimeMillis());
			return;
		}
		if ("FISHING".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			fishingSelfTest();
			return;
		}
		if ("DREAMS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomDreams.selfTest(inWorld());
			return;
		}
		if ("QUESTTOGETHER".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomQuestTogether.selfTest(inWorld());
			return;
		}
		if ("REALQUESTS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomRealQuests.selfTest(inWorld());
			return;
		}
		if ("SIEGE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomSiege.getInstance().selfTest(inWorld());
			return;
		}
		if ("FORT".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST) || "FORTLIVE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomFort.getInstance().selfTest(inWorld());
			return;
		}
		if ("BOARDTABS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomBoard.selfTest(inWorld());
			return;
		}
		if ("FAVORS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomFavors.getInstance().selfTest(inWorld());
			return;
		}
		if ("TROUBLE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomTrouble.getInstance().selfTest();
			return;
		}
		if (bonds)
		{
			PhantomBondsTest.start(inWorld());
			return;
		}
		if ("CLASSCARDS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomClassCardsTest.start(this::inWorld);
			return;
		}
		if (PhantomHuntersConfig.HUNTERS_SELF_TEST.toUpperCase().startsWith("PILOT"))
		{
			PhantomPilotTest.start(PhantomHuntersConfig.HUNTERS_SELF_TEST);
			return;
		}
		if (PhantomHuntersConfig.HUNTERS_SELF_TEST.toUpperCase().startsWith("NEWYEAR"))
		{
			PhantomNewYear.getInstance().selfTest(inWorld(), PhantomHuntersConfig.HUNTERS_SELF_TEST);
			return;
		}
		if ("GESTURES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomGestures.getInstance().selfTest(inWorld());
			return;
		}
		if ("ONLINE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomOnline.selfTest(inWorld());
			return;
		}
		if (buddies)
		{
			PhantomCompanionManager.getInstance().selfTest(inWorld());
			return;
		}
		if (friends)
		{
			PersonalFriendsTest.start(inWorld());
			return;
		}
		if (clanDuelTest)
		{
			PhantomClanDuelsTest.start(inWorld());
			return;
		}
		if (pkNature)
		{
			PhantomPkNatureTest.start(inWorld());
			return;
		}
		if (clanFate)
		{
			PhantomClanFateTest.start(inWorld());
			return;
		}
		if (packs)
		{
			PhantomPacksTest.start(inWorld());
			return;
		}
		if (packCalls)
		{
			PhantomPackCallsTest.start(inWorld());
			return;
		}
		if (newBuddies)
		{
			PersonalRolesTest.start(inWorld());
			return;
		}
		if (buddyRes)
		{
			PhantomCompanionManager.getInstance().resSelfTest(inWorld());
			return;
		}
		if (recs)
		{
			PhantomRecs.getInstance().selfTest(inWorld());
			return;
		}
		if (events)
		{
			org.l2jmobius.gameserver.managers.world.X10World.selfTest(inWorld());
			return;
		}
		if (eventBoard)
		{
			PhantomEventBoard.getInstance().selfTest(inWorld());
			return;
		}
		if (gearBehind)
		{
			ThreadPool.execute(this::gearBehindSelfTest);
			return;
		}
		if (clanSave)
		{
			ThreadPool.execute(this::clanSaveSelfTest);
			return;
		}
		if (raidReach)
		{
			PhantomRaid.getInstance().selfTestReach();
			return;
		}
		if (ui)
		{
			uiSelfTest(views.get(0).player);
			return;
		}
		// Протокол v1 стратега (docs/MIND.md, шаг 3): решения по сценарию, без мозгов.
		if (mind)
		{
			mindSelfTest();
			return;
		}
		// Шаг 6 (docs/MIND.md, раздел 6): живого рядом играет охотник; сценарий, потом настоящие мозги.
		if (nearTest)
		{
			nearSelfTest();
			return;
		}
		// Кланы без клиента (раздел 4.41): живого игрока в клане играет охотник.
		if (clan)
		{
			PhantomClans.getInstance().selfTest(inWorld());
			return;
		}
		// Живые кланы (раздел 4.50): основание, набор, уровни, скиллы, верность, роспуск.
		if (clanLife)
		{
			PhantomHunterClans.getInstance().selfTest(inWorld());
			return;
		}
		// Войны кланов охотников (раздел 4.50, этап 3): объявление по обидам, драка без флага, счёт, перемирие.
		if (clanWar)
		{
			PhantomClanWars.getInstance().selfTest(inWorld());
			return;
		}
		if (rivals)
		{
			PhantomRaid.getInstance().selfTestRivals();
			return;
		}
		if (stories)
		{
			PhantomStories.selfTest(inWorld());
			return;
		}
		if (history)
		{
			PhantomHistoryTest.start(inWorld());
			return;
		}
		if ("LEARNING".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomLearning.selfTest();
			return;
		}
		if (huntersMax)
		{
			PhantomHuntersMaxTest.start(this::entered);
			return;
		}
		if (absence)
		{
			final List<String> names = new ArrayList<>();
			for (Hunter hunter : _hunters.values())
			{
				names.add(hunter.template.getName());
			}
			PhantomAbsence.selfTest(names, this::inWorld);
			return;
		}
		if ("SPOTDISPUTE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			spotDisputeSelfTest();
			return;
		}
		if (regulars)
		{
			regularsSelfTest();
			return;
		}
		if (moments)
		{
			PhantomMoments.getInstance().selfTest(inWorld());
			return;
		}
		if (quarrels)
		{
			PhantomQuarrels.getInstance().selfTest(inWorld());
			return;
		}
		if (familiar)
		{
			PhantomRivals.getInstance().selfTest(inWorld());
			return;
		}
		if (petition)
		{
			PhantomPetition.selfTest(inWorld().get(0));
			return;
		}
		if (twinks)
		{
			PhantomTwinks.getInstance().selfTest(inWorld());
			return;
		}
		if (worldAge)
		{
			PhantomWorldAge.selfTest(this::inWorld, player ->
			{
				final Hunter hunter = _hunters.get(player.getName().toLowerCase());
				return hunter == null ? "no hunter" : (player.isDead() ? "DEAD" : hunter.phase.name()) + ", spot " + (hunter.spot != null ? hunter.spot.name + " " + hunter.spot.level : "-") + ", deaths " + hunter.deaths.size();
			});
			return;
		}
		if ("DAYCYCLE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			final List<String> names = new ArrayList<>();
			for (Hunter hunter : _hunters.values())
			{
				names.add(hunter.template.getName());
			}
			PhantomDayCycle.selfTest(names, this::inWorld);
			return;
		}
		if ("CLANCREST".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			synchronized (PhantomHunterClans.getInstance())
			{
				PhantomClanCrests.getInstance().selfTest(inWorld());
			}
			return;
		}
		if ("KITS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			// У Эпилога свой PhantomClassKits (phantoms/epilogue/java) без этой самопроверки: вызов по имени, чтобы ядро собиралось и там.
			try
			{
				PhantomClassKits.class.getDeclaredMethod("selfTest", List.class).invoke(null, inWorld());
			}
			catch (NoSuchMethodException e)
			{
				LOGGER.warning("PhantomClassKits: SelfTest KITS: not available on this chronicle.");
			}
			catch (ReflectiveOperationException e)
			{
				LOGGER.log(Level.WARNING, "PhantomClassKits: SelfTest KITS: failed: " + e.getMessage(), e);
			}
			return;
		}
		if ("CLASSFIGHT".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomClassFightTest.run(this::inWorld);
		}
		if ("CHARGES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			// У Эпилога свой setupCombat (patches/epilogue/0512) без этой самопроверки: вызов по имени, чтобы ядро собиралось и там.
			try
			{
				PhantomHunterOutfit.class.getDeclaredMethod("chargesSelfTest", java.util.function.Supplier.class).invoke(null, (java.util.function.Supplier<List<Player>>) this::inWorld);
			}
			catch (NoSuchMethodException e)
			{
				LOGGER.warning("PhantomHunterOutfit: SelfTest CHARGES: not available on this chronicle.");
			}
			catch (ReflectiveOperationException e)
			{
				LOGGER.log(Level.WARNING, "PhantomHunterOutfit: SelfTest CHARGES: failed: " + e.getMessage(), e);
			}
			return;
		}
		if ("ROUTES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomRoutes.selfTest();
			return;
		}
		if ("STYLE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomStyle.selfTest(inWorld());
			return;
		}
		if (PhantomHuntersConfig.HUNTERS_SELF_TEST.toUpperCase().startsWith("PACK"))
		{
			PhantomPacks.selfTest(PhantomHuntersConfig.HUNTERS_SELF_TEST.toUpperCase());
			return;
		}
		if ("COMBOS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomClassCombos.selfTest(this::inWorld);
			return;
		}
		if ("LIFECYCLE".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomLifecycle.getInstance().selfTest(this::tableNames, this::inWorld);
			return;
		}
		if ("ALLIES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			synchronized (PhantomHunterClans.getInstance())
			{
				PhantomRaid.alliesSelfTest(inWorld());
			}
			return;
		}
		if ("BOARDSHOP".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomBufferSets.selfTest(inWorld());
			return;
		}
		if (clanBoard)
		{
			synchronized (PhantomHunterClans.getInstance())
			{
				PhantomClanBoard.getInstance().selfTest(inWorld());
			}
			return;
		}
		// Войны с кланом игрока (раздел 4.50, этап 4): живого играет охотник со своим кланом.
		if (clanWarPlayer)
		{
			PhantomClanWars.getInstance().selfTestPlayer(inWorld());
			return;
		}
		// Сезонные события (раздел 4.34): сильнейший охотник у мастера Йоги и помощника Санты.
		if (seasonal)
		{
			seasonalSelfTest();
			return;
		}
		// Мировая биржа (раздел 4.51, Essence): выставить, купить и надеть, забрать выручку.
		if (exchange)
		{
			PhantomExchange.selfTest(inWorld());
			return;
		}
		// Эпик без клиента (раздел 4.43): живого в рейде играет охотник.
		if ("EPIC".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomRaid.getInstance().selfTestEpic();
			return;
		}
		// Тела Танатоса по очереди, потом он сам в теле мага (раздел 4.45, «Новое тело»).
		if ("THANATOS_BODIES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomThanatos.getInstance().selfTestBodies();
			return;
		}
		// Смерть Танатоса от руки охотника и выход в новом теле, трижды (раздел 4.45, «Новое тело»).
		if ("THANATOS_DEATH".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomThanatos.getInstance().selfTestDeath();
			return;
		}
		// Детство и щелчок Танатоса за несколько минут (раздел 4.227).
		if ("OUTCAST".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomOutcast.getInstance().selfTest(inWorld());
			return;
		}
		// Вторая проверка Танатоса: четыре задания и все исходы (раздел 4.238).
		if ("OUTCAST_TRIAL".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomTrial.getInstance().selfTest(inWorld());
			return;
		}
		// Призыватели (раздел 4.55): каждый на споте теряет слугу и должен призвать снова.
		if ("SUMMON".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomSummoner.selfTest();
			return;
		}
		// Танатос сразу (раздел 4.45).
		if ("THANATOS".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomThanatos.getInstance().selfTest();
			return;
		}
		// Роли в пати: крик о каждой роли и кто откликнулся.
		if ("PARTYROLES".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			PhantomRoles.selfTest(inWorld());
			return;
		}
		if (!"LFM".equalsIgnoreCase(PhantomHuntersConfig.HUNTERS_SELF_TEST))
		{
			return;
		}

		// Кричит тот, у кого больше всего охотников-дамагеров рядом по уровню.
		Player shouter = null;
		int best = 0;
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player == null) || (hunter.phase != Phase.HUNT) || player.isDead() || player.isInParty())
			{
				continue;
			}

			int peers = 0;
			for (Hunter other : _hunters.values())
			{
				final Player peer = PhantomManager.getInstance().getPhantom(other.template);
				if ((peer != null) && (peer != player) && (other.phase == Phase.HUNT) && (other.template.getRole() == PhantomTemplate.Role.DAMAGE) && (Math.abs(peer.getLevel() - player.getLevel()) <= LFM_LEVEL_GAP))
				{
					peers++;
				}
			}
			if (peers > best)
			{
				best = peers;
				shouter = player;
			}
		}

		if (shouter == null)
		{
			LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: no free hunters to test with.");
			return;
		}

		final Player leader = shouter;
		final List<Hunter> recruited = lfm(leader, ChatType.SHOUT, "лфм нужен дд", true);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: " + leader.getName() + " (" + leader.getLevel() + ") shouts, " + recruited.size() + " answered" + (recruited.isEmpty() ? "." : ": " + recruited.get(0).template.getName() + "."));
		if (recruited.isEmpty())
		{
			return;
		}

		final Hunter hunter = recruited.get(0);
		ThreadPool.schedule(() ->
		{
			final Player member = PhantomManager.getInstance().getPhantom(hunter.template);
			if (member == null)
			{
				LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: " + hunter.template.getName() + " left the world.");
				return;
			}

			LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: " + member.getName() + " is " + hunter.phase + ", " + (int) member.calculateDistance2D(leader) + " from " + leader.getName() + "; inviting.");
			PhantomCompanionManager.getInstance().onInvited(leader, member, null);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: after invite " + member.getName() + " is " + hunter.phase + ", companion " + PhantomCompanionManager.getInstance().isCompanion(hunter.template) + ", party " + (member.isInParty() ? member.getParty().getLeader().getName() + " x" + member.getParty().getMemberCount() : "none") + ", level " + member.getLevel() + ".");
		}, 40000);
		ThreadPool.schedule(() ->
		{
			final Player member = PhantomManager.getInstance().getPhantom(hunter.template);
			if (member == null)
			{
				return;
			}

			LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: after 1 min in party " + member.getName() + " is " + (int) member.calculateDistance2D(leader) + " from " + leader.getName() + ", " + hunter.phase + "; releasing.");
			PhantomCompanionManager.getInstance().release(hunter.template, false);
		}, 100000);
		ThreadPool.schedule(() ->
		{
			final Player member = PhantomManager.getInstance().getPhantom(hunter.template);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest LFM: done, " + hunter.template.getName() + " is " + hunter.phase + (member != null ? ", party " + member.isInParty() + ", spot " + (hunter.spot != null ? hunter.spot.name : "none") : "") + ".");
		}, 115000);
	}

	/**
	 * Позвали криком: через несколько секунд — рядом с позвавшим (как телепорт к нему), ждёт инвайта; не дождался — назад.
	 */
	private void recruit(Hunter hunter, Player player, long now)
	{
		final Player recruiter = World.getPlayer(hunter.recruiterId);
		if ((recruiter == null) || !recruiter.isOnline() || (now >= hunter.phaseUntil) || (recruitmentSlots(recruiter) == 0))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " got no invite, back to hunting.");
			backToHuntNearby(hunter, player, true);
			return;
		}

		if (!hunter.recruitArrived)
		{
			if ((now < hunter.recruitArriveAt) || (recruiter.getInstanceId() != 0) || recruiter.isTeleporting())
			{
				return;
			}

			int slots = recruitmentSlots(recruiter);
			for (Hunter waiting : _hunters.values())
			{
				if ((waiting.phase == Phase.RECRUIT) && (waiting.recruiterId == hunter.recruiterId) && waiting.recruitArrived && (now < waiting.phaseUntil))
				{
					slots--;
				}
			}
			if (slots <= 0)
			{
				return;
			}

			hunter.recruitArrived = true;
			stop(player);
			AutoUseTaskManager.getInstance().stopAutoUseTask(player);
			if (player.isSitting())
			{
				player.standUp();
			}
			if (player.calculateDistance2D(recruiter) > 1500)
			{
				// Рядом, но не в нём: несколько точек вокруг по геодате, ни одна не годится — к нему самому.
				Location near = new Location(recruiter.getX(), recruiter.getY(), recruiter.getZ());
				for (int i = 0; i < 8; i++)
				{
					final double angle = Rnd.nextDouble() * 2 * Math.PI;
					final int r = Rnd.get(120, 250);
					final int x = recruiter.getX() + (int) (Math.cos(angle) * r);
					final int y = recruiter.getY() + (int) (Math.sin(angle) * r);
					final int z = GeoEngine.getInstance().getHeight(x, y, recruiter.getZ());
					if (PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), recruiter.getX(), recruiter.getY(), recruiter.getZ(), x, y, z, recruiter.getInstanceId()))
					{
						near = new Location(x, y, z);
						break;
					}
				}
				player.teleToLocation(near, false);
			}
			return;
		}

		// Пати на РБ (раздел 4.140): позвавший сам собирает пати — долетев, вступить, как по его инвайту. Не вышло — ждёт инвайта, как по обычному крику.
		if (hunter.recruitRaid && !player.isTeleporting() && (player.calculateDistance2D(recruiter) < 1500))
		{
			hunter.recruitRaid = false;
			PhantomCompanionManager.getInstance().onInvited(recruiter, player, PartyDistributionType.BY_TURN);
			if (player.isInParty())
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " joins the raid party of " + recruiter.getName() + ".");
				return;
			}
		}

		// Позвавший отошёл — подбежать, но остановиться в паре шагов от него, а не в нём.
		final double distance = player.calculateDistance2D(recruiter);
		if ((distance > 400) && !player.isMoving())
		{
			final double k = (distance - 120) / distance;
			final int x = player.getX() + (int) ((recruiter.getX() - player.getX()) * k);
			final int y = player.getY() + (int) ((recruiter.getY() - player.getY()) * k);
			player.setRunning();
			player.getAI().setIntentionMoveTo(new Location(x, y, GeoEngine.getInstance().getHeight(x, y, recruiter.getZ())));
		}
	}

	/**
	 * Инвайт охотнику (из {@link PhantomCompanionManager#onInvited}): позвал криком именно он — да; свободен, уровень близкий, не обидчик — тоже да.
	 * @param template охотник
	 * @param requestor кто приглашает
	 * @return пойдёт ли в пати
	 */
	public boolean acceptsInvite(PhantomTemplate template, Player requestor)
	{
		return inviteRefusal(template, requestor) == null;
	}

	/**
	 * Друг и тот, с кем договорились, идёт и при большей разнице уровней ({@link PhantomRoles#inviteGap}). Саппорт, который сам попросился в пати из города ({@link PhantomSupportCalls}), бросает дела.
	 * @return почему не идёт в пати, готовой строкой, или {@code null} — идёт
	 */
	String inviteRefusal(PhantomTemplate template, Player requestor)
	{
		final Hunter hunter = _hunters.get(template.getName().toLowerCase());
		final Player player = PhantomManager.getInstance().getPhantom(template);
		if ((hunter == null) || (player == null) || player.isDead())
		{
			return PhantomSpeech.line("меня убили, дай встать");
		}
		if (PhantomCaravan.busy(player))
		{
			return PhantomSpeech.line("я с караваном иду, позови, как дойдём");
		}
		// Сам нищий на своей сцене пати живого принимает.
		if (PhantomOutcast.getInstance().plays(player) && !PhantomOutcast.child(template))
		{
			return PhantomSpeech.line("не могу щас, давай потом");
		}

		if (hunter.phase == Phase.RECRUIT)
		{
			return hunter.recruiterId != requestor.getObjectId() ? PhantomSpeech.line("меня уже позвали, бегу к другим") : (System.currentTimeMillis() < hunter.phaseUntil) && (recruitmentSlots(requestor) > 0) ? null : PhantomSpeech.line("сорри, я соло качаюсь)");
		}
		if (PhantomSiege.getInstance().inBattle(player))
		{
			return PhantomSpeech.line("я на осаде, не брошу");
		}
		if (PhantomRelations.getInstance().isEnemy(player, requestor))
		{
			return PhantomSpeech.line("после того что было? не");
		}
		if (hunter.enemyId != 0)
		{
			return PhantomSpeech.line("не сейчас, я дерусь");
		}
		if (PhantomDuel.getInstance().isBusy(player))
		{
			return PhantomSpeech.line("у меня дуэль, позови потом");
		}
		if ((hunter.phase != Phase.HUNT) && !((hunter.phase == Phase.TOWN) && PhantomSupportCalls.getInstance().offered(player, requestor)))
		{
			return PhantomSpeech.line(hunter.phase == Phase.TOWN ? "я в городе по делам, позови чуть позже" : hunter.phase == Phase.STORE ? "я в лавке сижу, позови потом" : "сорри, я соло качаюсь)");
		}
		final int gap = Math.abs(player.getLevel() - requestor.getLevel());
		if (gap > PhantomRoles.inviteGap(player, requestor, LFM_LEVEL_GAP))
		{
			return PhantomSpeech.format("сорри, у нас %s ур. разницы, опыт в пати не пойдёт", gap);
		}
		return null;
	}

	/**
	 * Зовёт живой соклан ({@link PhantomClanInvite}): кач, город, лавка и пати охотников уступают, а это нет.
	 * @param template охотник
	 * @param owner кто зовёт
	 * @return почему не пойдёт или {@code null}
	 */
	String clanInviteRefusal(PhantomTemplate template, Player owner)
	{
		final Hunter hunter = _hunters.get(template.getName().toLowerCase());
		final Player player = PhantomManager.getInstance().getPhantom(template);
		if ((hunter == null) || (player == null))
		{
			return PhantomText.tr("Я сейчас не в мире.");
		}
		if (player.isDead())
		{
			return PhantomText.tr("Меня убили, дай встать.");
		}
		if (player.isInParty())
		{
			if (player.getParty() == owner.getParty())
			{
				return PhantomText.tr("Я уже в твоей пати.");
			}
			for (Player member : player.getParty().getMembers())
			{
				if (!PhantomManager.getInstance().isPhantom(member))
				{
					return PhantomText.tr("Я уже в группе другого игрока.");
				}
			}
		}
		if (PhantomCompanionManager.getInstance().ownedByOther(template, owner))
		{
			return PhantomText.tr("Я уже в группе другого игрока.");
		}
		if (player.isOnEvent())
		{
			return PhantomText.tr("Я на ивенте, не брошу.");
		}
		if (player.isInOlympiadMode())
		{
			return PhantomText.tr("Я на Олимпиаде, матч не брошу.");
		}
		if (PhantomDuel.getInstance().isBusy(player))
		{
			return PhantomText.tr("У меня дуэль, позови потом.");
		}
		if (PhantomSiege.getInstance().inBattle(player))
		{
			return PhantomText.tr("Я на осаде, не брошу.");
		}
		if ((PhantomRaid.getInstance().raidOf(player) != null) || (player.isInParty() && PhantomRaid.getInstance().takesPart(player)))
		{
			return PhantomText.tr("Я в рейде; нужно сначала закончить участие.");
		}
		if (PhantomCaravan.busy(player))
		{
			return PhantomText.tr("Я с караваном иду, позови, как дойдём.");
		}
		if (PhantomRed.is(player))
		{
			return PhantomText.tr("Я красный, сперва отмоюсь.");
		}
		if (player.isTeleporting())
		{
			return PhantomText.tr("Телепортируюсь, позови чуть позже.");
		}
		if (hunter.enemyId != 0)
		{
			return PhantomText.tr("Я сейчас дерусь с другим персонажем.");
		}
		if ((hunter.phase == Phase.CURSED) || PhantomManager.getInstance().isSecret(player) || PhantomOutcast.getInstance().plays(player) || (PhantomMeetings.due(player.getName(), System.currentTimeMillis()) && !PhantomMeetings.with(player, owner)))
		{
			return PhantomText.tr("Сейчас не могу.");
		}
		return null;
	}

	/**
	 * Перед пати соклана: старые дела забыты, лавка закрыта (из мира это не выводит, патч 0200), бой и шаг прерваны.
	 * @param template охотник
	 * @param player он в мире
	 */
	void prepareClanInvite(PhantomTemplate template, Player player)
	{
		final Hunter hunter = _hunters.get(template.getName().toLowerCase());
		if (hunter == null)
		{
			return;
		}

		final Choice choice = hunter.choice;
		if (choice != null)
		{
			hunter.choice = null;
			choice.result(false, PhantomHunterStrategy.NOT_DONE);
		}
		hunter.shop = null;
		hunter.shopUntil = 0;
		hunter.eventNpcId = 0;
		hunter.eventStandUntil = 0;
		clearGatekeeper(hunter);
		hunter.walkBackUntil = 0;
		hunter.leftTown = false;
		hunter.afkUntil = 0;
		closeStore(hunter, player);
		player.abortAttack();
		player.abortCast();
		player.stopMove(null);
	}

	/** Пора на встречу ({@link PhantomMeetings}): пати пешек, лавка и городские дела брошены. Живого в его пати к этому времени нет. */
	void leaveForMeeting(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter == null)
		{
			return;
		}
		PhantomHunterParty.getInstance().leaderLeaves(player, now);
		if (player.isInParty())
		{
			PhantomCompanionManager.getInstance().release(hunter.template, false);
		}
		prepareClanInvite(hunter.template, player);
		hunter.phase = Phase.HUNT;
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " leaves for a meeting.");
	}

	/**
	 * Охотник вступил в пати: дальше его ведёт {@link PhantomCompanionManager}, AutoPlay выключен.
	 * AutoUse работает (патч 0027): без AutoPlay он не бьёт скиллами, но пьёт банки; скиллы в бою кастует менеджер напарников.
	 * @param template охотник
	 */
	public void joinedParty(PhantomTemplate template)
	{
		final Hunter hunter = _hunters.get(template.getName().toLowerCase());
		final Player player = PhantomManager.getInstance().getPhantom(template);
		if ((hunter == null) || (player == null))
		{
			return;
		}

		// Саппорт попросился в пати прямо из города или позвал друг: покупки и дорогу забыть.
		if (hunter.phase == Phase.TOWN)
		{
			prepareClanInvite(template, player);
		}
		hunter.phase = Phase.PARTY;
		// Дальше его ведут другие: ни долга за перелёт, ни «пришёл из города» после этой пати уже нет.
		hunter.leftTown = false;
		hunter.withHuman = PhantomHunterLoot.hasHumanParty(player);
		hunter.together.clear();
		hunter.togetherAwards.clear();
		hunter.togetherTick = 0;
		hunter.recruiterId = 0;
		clearGatekeeper(hunter);
		PhantomNear.getInstance().drop(player);
		closeStore(hunter, player);
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
		if (player.isSitting())
		{
			player.standUp();
		}
	}

	// ---------- Живой рядом («Разум 2.0», шаг 6) ----------

	/**
	 * Шаг 6 ({@link PhantomNear}, docs/MIND.md, раздел 6): помощь живому и лавка для него по решению стратега, делёж спота; у охотника в фокусе — события с живыми рядом.
	 * Событие при расширенном режиме ({@code HunterMindExtended}, {@code HunterFocusEvents}) — внеочередное решение стратега, не чаще раза в {@code HunterFocusEventGap} секунд.
	 * @return {@code true}, пока помогает или сидит в лавке: остальной тик ждёт
	 */
	private boolean near(Hunter hunter, Player player, long now)
	{
		final boolean test = _nearTest == hunter;
		if (test)
		{
			nearTest(hunter, player, now);
		}
		final PhantomNear near = PhantomNear.getInstance();
		if (near.tick(player, hunter.spot, now))
		{
			return true;
		}
		if (!test && (PhantomFocus.getInstance().of(player) == null))
		{
			return false;
		}

		final boolean events = test || (PhantomHuntersConfig.HUNTER_MIND_EXTENDED && PhantomHuntersConfig.HUNTER_FOCUS_EVENTS && strategyOn(now));
		final PhantomNear.Trigger trigger = near.watch(player, hunter.spot, events, now);
		if ((trigger == null) || ((now - trigger.at()) > TRIGGER_TTL))
		{
			return false;
		}
		hunter.trigger = trigger;
		// Думать сейчас: не думает, решения не ждёт, с прошлого внеочередного прошло HunterFocusEventGap. В сценарии самопроверки NEAR событие идёт только в запрос.
		final boolean scripted = test && (_nearFreeUntil == 0);
		final boolean asks = !scripted && (hunter.choice == null) && (hunter.question == null) && ((now - hunter.lastTrigger) >= (PhantomHuntersConfig.HUNTER_FOCUS_EVENT_GAP * 1000L));
		if (asks)
		{
			hunter.lastTrigger = now;
			hunter.nextThink = now;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " sees " + trigger.event() + " of " + trigger.name() + (asks ? ", thinks now" : "") + (test ? " [SelfTest NEAR]." : "."));
		return false;
	}

	/** Учитываем последний час и без стратега. Длинная смена не должна накапливать все смерти. */
	private static int deathsHour(Hunter hunter, long now)
	{
		while (!hunter.deaths.isEmpty() && ((now - hunter.deaths.peekFirst()) > 3600000))
		{
			hunter.deaths.pollFirst();
		}
		return hunter.deaths.size();
	}

	/**
	 * Риск («Разум 2.0», шаг 6): осторожного положили {@value #CAUTIOUS_DEATHS} раза за час — уходит на мобов слабее, как живой, которого тут дважды убили. Не чаще раза в час.
	 * @return {@code true}, если ушёл
	 */
	private boolean cautiousRetreat(Hunter hunter, Player player, long now)
	{
		if (!hunter.template.isCautious() || (hunter.spot == null) || ((now - hunter.lastRetreat) < CAUTIOUS_RETREAT_GAP) || PhantomNear.fighting(player) || PhantomPartyLead.waits(player))
		{
			return false;
		}
		final int deaths = deathsHour(hunter, now);
		if (deaths < CAUTIOUS_DEATHS)
		{
			return false;
		}

		hunter.lastRetreat = now;
		final HuntSpot lower = shiftedSpot(hunter, player, false);
		if ((lower == null) || (roadCost(hunter, player, lower, now) < 0))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (cautious) died " + deaths + " times within an hour, but has no weaker spot than " + spotLabel(hunter.spot) + ".");
			return false;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (cautious) died " + deaths + " times within an hour, " + spotLabel(hunter.spot) + " -> " + spotLabel(lower) + ".");
		moveToSpot(hunter, player, lower);
		return true;
	}

	/**
	 * @return спот охотника или {@code null} — не охотник, не на споте
	 */
	HuntSpot huntSpot(Player phantom)
	{
		final Hunter hunter = phantom != null ? _hunters.get(phantom.getName().toLowerCase()) : null;
		return hunter != null ? hunter.spot : null;
	}

	// ---------- Мозги-стратег ----------

	/**
	 * Мозги-стратег на споте: пришло решение — выполнить (смену спота и город — между боями, как свиток у игрока); пора думать — спросить модель. Ответ приходит асинхронно и выполняется на одном из следующих тиков.
	 * @return {@code true}, если охотник по решению ушёл со спота и правилам на этом тике делать нечего
	 */
	private boolean strategy(Hunter hunter, Player player, long now)
	{
		// Записан на PvP-ивент (раздел 4.33) или ждёт дуэли, встречи, сцены — стратег не уводит его со спота и в пати.
		if (leavesSoon(player, now))
		{
			return false;
		}
		final Choice choice = hunter.choice;
		if (choice != null)
		{
			if ((now - choice.at) > PhantomHunterStrategy.CHOICE_TTL)
			{
				hunter.choice = null;
				choice.result(false, "не успел: всё время был в бою");
				LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " drops " + choice + ", no chance to do it.");
				return false;
			}

			// Шаг 6: помочь живому и поделить спот — и посреди боя.
			final boolean anytime = (choice.decision == Decision.HUNT) || (choice.decision == Decision.PARTY) || (choice.decision == Decision.HELP) || (choice.decision == Decision.SHARE);
			if (choice.decision == Decision.TRADE)
			{
				// Лавка на месте: своего моба добить без AutoPlay (новых не брать) и сесть, когда никто не бьёт; остальной тик ждёт — иначе он включит AutoPlay.
				if (PhantomNear.fighting(player))
				{
					AutoPlayTaskManager.getInstance().stopAutoPlay(player);
					return true;
				}
				// Лавку не открыть рядом с мобом, его трупом или NPC (PrivateStoreRange.ini) и кастуя: отойти и подождать, но не дольше TRADE_ROOM_WAIT.
				if (((now - choice.at) < TRADE_ROOM_WAIT) && PhantomNear.makeRoom(player))
				{
					return true;
				}
			}
			else if (!anytime && (player.isInCombat() || player.isAttackingNow() || player.isCastingNow()))
			{
				if ((now - choice.at) < (PhantomHunterStrategy.CHOICE_TTL / 2))
				{
					return false;
				}
				// Полсрока не было промежутка между боями (хил в пати охотников, моб за мобом): как живой со свитком — бросить бой и сделать, что решил.
				stop(player);
				LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " breaks off the fight for " + choice + ".");
			}

			hunter.choice = null;
			return apply(hunter, player, choice, now);
		}

		// «Разум 2.0»: охотник в фокусе при HunterMindExtended думает чаще — подтянуть срок, если он дальше.
		final long focusGap = PhantomFocus.getInstance().strategyGap(player);
		if ((focusGap > 0) && (hunter.question == null) && (hunter.nextThink > (now + focusGap)))
		{
			hunter.nextThink = now + focusGap;
		}
		if ((hunter.question == null) && (now >= hunter.nextThink))
		{
			ask(hunter, player, now);
		}
		return false;
	}

	/**
	 * Может ли стратег думать сейчас: включён, мозги включены, а при {@code HunterStrategyWhen = WITH_PLAYERS} в игре есть живой игрок (или идёт самопроверка STRATEGY).
	 */
	private boolean strategyOn(long now)
	{
		return PhantomHuntersConfig.HUNTER_STRATEGY && PhantomChat.brainEnabled() && ("ALWAYS".equals(PhantomHuntersConfig.HUNTER_STRATEGY_WHEN) || awake(_realPlayers) || (now < _strategyTestUntil));
	}

	/**
	 * Спросить модель, что делать дальше: состояние охотника и доступные варианты — в brain.py ({@code "kind":"strategy"}). Бюджет исчерпан, стратег выключен, ответа нет — решают правила.
	 */
	private void ask(Hunter hunter, Player player, long now)
	{
		// Мозги знают Танатоса взрослым: пока растёт, решают правила.
		if (PhantomOutcast.child(player))
		{
			hunter.nextThink = now + 3600000;
			return;
		}
		// Самопроверка MIND: ответ — по сценарию, без мозгов, бюджета и живых игроков; запрос — в лог.
		if (mindTest(hunter, player, now))
		{
			return;
		}
		// Самопроверка NEAR: по сценарию проверяемый сам не думает (шаги — в {@link #nearTest}); потом думают настоящие мозги, и без живых игроков.
		final boolean nearFree = (_nearTest == hunter) && (_nearFreeUntil > 0);
		if ((_nearTest == hunter) && !nearFree)
		{
			hunter.nextThink = now + NEAR_TEST_GAP;
			return;
		}
		if (!strategyOn(now) && !(nearFree && PhantomChat.brainEnabled()))
		{
			// Без живых игроков не думает; войдёт игрок — охотники начнут думать вразнобой, а не все разом.
			hunter.nextThink = now + Rnd.get(60000L, Math.max(60000L, PhantomHunterStrategy.nextDelay()));
			return;
		}

		final long focusGap = PhantomFocus.getInstance().strategyGap(player);
		if (!PhantomHunterStrategy.budget(now, focusGap > 0))
		{
			hunter.nextThink = now + Rnd.get(60000, 180000);
			if ((now - _lastStrategyLog) >= STRATEGY_LOG_INTERVAL)
			{
				_lastStrategyLog = now;
				LOGGER.info(getClass().getSimpleName() + ": Strategy: budget " + PhantomHuntersConfig.HUNTER_STRATEGY_PER_MINUTE + " per minute is spent, rules decide (" + player.getName() + " asks later).");
			}
			return;
		}

		hunter.nextThink = now + (nearFree ? NEAR_TEST_THINK : focusGap > 0 ? focusGap : PhantomHunterStrategy.nextDelay());
		final Facts facts = facts(hunter, player, now);
		final Map<Decision, String> options = options(hunter, player, now, facts);
		if (nearFree)
		{
			LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: free phase, " + player.getName() + " asks the brain; near: " + facts.players.stream().map(other -> other.getName() + " " + (int) player.calculateDistance2D(other)).toList() + ", real players " + facts.realPlayers + ", options " + options.keySet() + (facts.choices.containsKey(Decision.PARTY) ? ", party " + facts.choices.get(Decision.PARTY) : "") + ".");
		}
		final CompletableFuture<String> answer = new CompletableFuture<>();
		hunter.question = new BrainQuestion(player, now, facts, options, answer);
		FakePlayerBrain.getInstance().send(PhantomHunterStrategy.request(player, hunter.template, facts, options), answer::complete, () -> answer.complete(null), PhantomFocus.getInstance().of(player) != null ? PhantomChat.FOCUS_TIMEOUT : 0);
	}

	/** Только поток охотника разбирает результат своего текущего запроса. Ни ответа, ни отказа здесь не ждём. */
	private void acceptAnswer(Hunter hunter, Player player, long now)
	{
		final BrainQuestion question = hunter.question;
		if (question == null)
		{
			return;
		}
		if ((question.player() != player) || ((now - question.since()) > THINK_TIMEOUT))
		{
			hunter.question = null;
			return;
		}
		if (!question.answer().isDone())
		{
			return;
		}
		hunter.question = null;
		if (PhantomManager.getInstance().getPhantom(hunter.template) != player)
		{
			return;
		}
		final String reply = question.answer().getNow(null);
		final Facts facts = question.facts();
		if (reply != null)
		{
			decided(hunter, player, facts, question.options(), reply);
		}
		else
		{
			final long time = System.currentTimeMillis();
			if (!facts.test.isEmpty() || ((time - _lastStrategyFailLog) >= STRATEGY_LOG_INTERVAL))
			{
				_lastStrategyFailLog = time;
				LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " got no decision (brain failed or answered garbage), rules decide" + (facts.test.isEmpty() ? "." : " [SelfTest " + facts.test + "]."));
			}
		}
	}

	/** Разбор решения стратега, в том числе синхронных проб MIND и NEAR. */
	private void decided(Hunter hunter, Player player, Facts facts, Map<Decision, String> options, String reply)
	{
		hunter.question = null;
		final Choice choice = PhantomHunterStrategy.parse(reply, options.keySet(), System.currentTimeMillis());
		if (choice == null)
		{
			LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " got garbage from the brain («" + reply + "»), rules decide.");
			return;
		}

		if ((choice.goal != null) && !choice.goal.equals(facts.goal))
		{
			player.getVariables().set(PhantomHunterStrategy.GOAL_VARIABLE, choice.goal);
			ThreadPool.execute(() ->
			{
				if (PhantomManager.getInstance().getPhantom(hunter.template) == player)
				{
					player.getVariables().storeMe();
				}
			});
			LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + (choice.goal.isEmpty() ? " drops his goal." : " sets his goal «" + choice.goal + "»."));
		}
		choice.start(player, choice.at);
		choice.test = !facts.test.isEmpty();
		// Опыт (HunterLearning): прошлое решение закончилось — учесть его итог целиком. Решение самопроверки обрывает прошлое — тогда не учитываем.
		if (!choice.test)
		{
			PhantomLearning.getInstance().observe(player, hunter.lastChoice);
		}
		hunter.lastChoice = choice;
		hunter.choice = choice;
		LOGGER.info(getClass().getSimpleName() + ": Strategy: " + player.getName() + " (" + player.getLevel() + ", " + spotLabel(hunter.spot) + ") decides " + choice + ": «" + choice.thought + "»" + (facts.test.isEmpty() ? "." : " [SelfTest " + facts.test + "]."));
	}

	/**
	 * Итог прошлого решения («Разум 2.0», шаг 4): где охотник был этот тик — на своём споте (в радиусе, где поводок считает, что дошёл) или нет — и в пати ли.
	 */
	private void track(Hunter hunter, Player player, long now)
	{
		final Choice last = hunter.lastChoice;
		if ((last == null) || !last.started || last.away)
		{
			return;
		}

		// Начался отдельный поход. Доход, опыт и смерти из него не оценивают решение о полевой охоте.
		if (PhantomInstanceDeath.roomOf(player) != 0)
		{
			last.away = true;
			return;
		}
		final HuntSpot spot = hunter.spot;
		final boolean onSpot = (spot != null) && ((hunter.phase == Phase.HUNT) || (hunter.phase == Phase.PARTY)) && (player.calculateDistance2D(spot.entry) <= (spot.radius * 1.3));
		last.track(now, onSpot ? spot.name : "", player.isInParty());
	}

	/**
	 * Моб убит (событие, не тик): засчитать в итог решения убийце-охотнику и охотникам из его пати — опыт за моба идёт всей пати.
	 */
	private void onMobKilled(Player killer, Attackable mob)
	{
		if (mob instanceof Monster monster)
		{
			PhantomCatacombHunt.killed(killer, monster);
		}
		if (killer.isInParty())
		{
			for (Player member : killer.getParty().getMembers())
			{
				countKill(member);
			}
			return;
		}
		countKill(killer);
	}

	private void countKill(Player player)
	{
		final Hunter hunter = PhantomManager.getInstance().isPhantom(player) ? _hunters.get(player.getName().toLowerCase()) : null;
		final Choice last = hunter != null ? hunter.lastChoice : null;
		if (last != null)
		{
			last.kills.incrementAndGet();
		}
	}

	/**
	 * Что о нём знает менеджер — для запроса стратегу: сколько на споте и сколько там набрал, простой, смерти за час, давно ли был в городе и в лавке.
	 */
	private Facts facts(Hunter hunter, Player player, long now)
	{
		final Facts facts = new Facts();
		facts.spot = hunter.spot;
		facts.spotMinutes = hunter.spotSince > 0 ? (int) ((now - hunter.spotSince) / 60000) : 0;
		facts.spotExpPercent = hunter.spotSince > 0 ? PhantomHunterStrategy.expGainPercent(player, hunter.spotExp) : 0;
		facts.idleMinutes = (int) ((now - hunter.lastActive) / 60000);
		facts.roams = hunter.roams;
		facts.deathsHour = deathsHour(hunter, now);
		facts.townMinutes = (int) ((now - hunter.lastTown) / 60000);
		facts.storeMinutes = hunter.lastStoreSession > 0 ? (int) ((now - hunter.lastStoreSession) / 60000) : -1;
		final boolean nearTest = _nearTest == hunter;
		// «Живой» самопроверки NEAR — охотник без клиента, но мозгам проверяемого он живой игрок (иначе «живых на сервере: 0» — и мозги его не замечают).
		facts.realPlayers = _realPlayers + (nearTest ? 1 : 0);
		facts.goal = player.getVariables().getString(PhantomHunterStrategy.GOAL_VARIABLE, "");
		facts.last = hunter.lastChoice;
		// «Разум 2.0», шаг 6: живые рядом — у охотника в фокусе (и у проверяемого NEAR); событие, ради которого думает, — одно, свежее.
		final PhantomNear.Trigger trigger = hunter.trigger;
		hunter.trigger = null;
		facts.trigger = (trigger != null) && ((now - trigger.at()) <= TRIGGER_TTL) ? trigger : null;
		facts.players = nearTest || (!hunter.guest && (PhantomFocus.getInstance().of(player) != null)) ? PhantomNear.getInstance().players(player) : List.of();
		if (nearTest)
		{
			// Мозги видят пометку и не пишут решения самопроверки ни в журнал, ни в память охотника.
			facts.test = "near";
		}
		if (now < _strategyTestUntil)
		{
			// Самопроверка: первый ответ — мусор (откат на правила), следующие шесть — случайный вариант без модели (выполнение).
			final int n = _strategyTestCount++;
			facts.test = n == 0 ? "garbage" : n <= 6 ? "random" : "";
		}
		return facts;
	}

	/**
	 * Что стратегу можно выбрать сейчас, с пометкой для модели: смены спота — если есть куда, лавка — если есть что продать и место в Гиране, пати — если крик кто-то услышит и не было крика недавно
	 * или рядом есть кого позвать. У BUY, SELL и PARTY с именем выбор — в {@link Facts#choices} (протокол v1).
	 */
	private Map<Decision, String> options(Hunter hunter, Player player, long now, Facts facts)
	{
		final Map<Decision, String> options = new LinkedHashMap<>();
		options.put(Decision.HUNT, hunter.spot != null ? spotNote(hunter.spot) : "");
		hunter.upSpot = shiftedSpot(hunter, player, true);
		if (hunter.upSpot != null)
		{
			options.put(Decision.SPOT_UP, spotNote(hunter.upSpot));
		}
		hunter.downSpot = shiftedSpot(hunter, player, false);
		if (hunter.downSpot != null)
		{
			options.put(Decision.SPOT_DOWN, spotNote(hunter.downSpot));
		}
		// Протокол v1: любой спот по имени ({@link #namedSpot}) — подойдёт, если он его не перерос и мобы ему не рано.
		if (hunter.spot != null)
		{
			options.put(Decision.SPOT_TO, "имя спота из базы знаний; подойдёт, если мобы примерно от " + Math.max(1, player.getLevel() - 3) + " до " + (player.getLevel() + early(hunter.template)) + " ур.");
		}
		options.put(Decision.TOWN, PhantomReturnTown.name(player));
		final String drop = PhantomHunterStrategy.drop(player);
		if (!hunter.guest && !drop.isEmpty() && (freeStoreTrips(now) > 0))
		{
			options.put(Decision.STORE, drop);
		}
		// Протокол v1: купить у NPC вещь лучше надетой — если хоть одна по карману; продать NPC из сумки — если там есть вещь не дешевле порога лавки (мелочь TOWN сдаёт сам).
		// В выборе BUY — только то, что продают в городе (торговцы NPC, GM-шоп): нечего купить лучше надетого — без варианта, но с признаком buy_empty.
		final List<PhantomHunterOutfit.Offer> offers = PhantomHunterOutfit.buyOffers(player, hunter.template);
		final String buy = PhantomHunterStrategy.buyChoices(offers);
		if (buy != null)
		{
			options.put(Decision.BUY, "купить в " + PhantomReturnTown.name(player) + " у торговцев и надеть, по их цене; можно списком через «;» — купит по порядку, сколько хватит; свободно " + money(Math.max(0, PhantomHunterOutfit.buyBudget(player))) + " (остальное — на сосы и телепорт)");
			facts.choices.put(Decision.BUY, buy);
		}
		facts.buyEmpty = offers.isEmpty();
		if (!PhantomHunterOutfit.storeGoods(player).isEmpty())
		{
			final String sell = PhantomHunterStrategy.sellChoices(PhantomHunterOutfit.sellOffers(player));
			if (sell != null)
			{
				options.put(Decision.SELL, "продать NPC в ближайшем городе за полцены — быстро, а лавка на рынке дольше, но дороже");
				facts.choices.put(Decision.SELL, sell);
			}
		}
		final boolean shout = shoutReady(hunter, now);
		final String party = PhantomHunterStrategy.partyChoices(partyCandidates(player), nearLiveFor(player));
		if (shout || (party != null))
		{
			final String where = player.getLevel() >= 20 ? "крикнуть в торговый чат" : "крикнуть в общий чат рядом (торговый — с 20 ур.)";
			options.put(Decision.PARTY, party == null ? where : (shout ? "без имени — " + where + "; " : "") + "с именем — позвать его в пати или попроситься к нему");
			if (party != null)
			{
				facts.choices.put(Decision.PARTY, party);
			}
		}
		if (!hunter.guest)
		{
			options.put(Decision.AFK, "");
		}
		// Рейд по решению стратега (раздел 4.32): рейда нет, под него есть свободный РБ и команда с хилером.
		final String raid = hunter.guest ? null : PhantomRaid.getInstance().offer(player, now);
		if (raid != null)
		{
			options.put(Decision.RAID, raid);
		}
		// «Разум 2.0», шаг 6: с живыми рядом — помочь, поделить спот или позвать к себе, уступить спот, предложить вещь лавкой на месте.
		hunter.yieldSpot = null;
		if (!facts.players.isEmpty())
		{
			final PhantomNear near = PhantomNear.getInstance();
			final String help = near.helpChoices(player, facts.players);
			if (help != null)
			{
				options.put(Decision.HELP, "чем — решит игра по тому, что умеешь");
				facts.choices.put(Decision.HELP, help);
			}
			final String share = near.shareChoices(player, hunter.spot, facts.players, now);
			if (share != null)
			{
				options.put(Decision.SHARE, "на твоём споте — делить его " + PhantomHuntersConfig.HUNTER_SHARE_MINUTES + " мин; не на нём — шепнуть ему, где ты, и ждать 10 мин");
				facts.choices.put(Decision.SHARE, share);
			}
			final HuntSpot spot = hunter.spot;
			final List<Player> onSpot = spot == null ? List.of() : facts.players.stream().filter(other -> (PhantomNear.spotOf(other, spot) == spot) && !(player.isInParty() && (player.getParty() == other.getParty()))).toList();
			final HuntSpot other = onSpot.isEmpty() ? null : nearestSpot(player, spot);
			if ((other != null) && (other != spot) && !outgrown(other, player.getLevel(), hunter.template))
			{
				hunter.yieldSpot = other;
				options.put(Decision.YIELD, "уйти на " + spotNote(other));
				facts.choices.put(Decision.YIELD, PhantomHunterStrategy.nameChoices(onSpot));
			}
			final String trade = near.tradeChoices(player, facts.players);
			if (trade != null)
			{
				options.put(Decision.TRADE, "шепнуть ему и сидеть лавкой тут " + PhantomHuntersConfig.HUNTER_TRADE_MINUTES + " мин");
				facts.choices.put(Decision.TRADE, trade);
			}
		}
		return options;
	}

	/**
	 * Спот для смены по решению стратега. Выше — мобы сильнее нынешних, но не больше чем на 3 уровня выше своего; ниже — слабее нынешних, но не перерос.
	 * В первую очередь свободные, до {@link #HOME_LEVEL} — в родной зоне, с него — вне стартовых зон (патч 0039), ближе по уровню к нынешнему.
	 * @return спот или {@code null}, если некуда
	 */
	private HuntSpot shiftedSpot(Hunter hunter, Player player, boolean up)
	{
		final HuntSpot current = hunter.spot;
		if (current == null)
		{
			return null;
		}

		final int level = player.getLevel();
		// Риск («Разум 2.0», шаг 6): выше — не больше чем на 3 уровня над собой, осторожному — на 1, рисковому — на 5.
		final long now = System.currentTimeMillis();
		final int shy = shy(hunter, now);
		final int upLimit = (hunter.template.isCautious() ? CAUTIOUS_UP : hunter.template.isReckless() ? RECKLESS_UP : 3) - shy;
		final String home = level < HOME_LEVEL ? HOME_REGIONS.get(player.getRace()) : null;
		final List<HuntSpot> best = new ArrayList<>();
		int bestScore = Integer.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot == current) || outgrown(spot, level, shy, hunter.template) || PhantomHardSpots.avoid(player, spot, now) || (up ?((spot.level <= current.level) || (spot.level > (level + upLimit))) : ((spot.level >= current.level) || (spot.level < (level - 6)))))
			{
				continue;
			}

			// Меньше — лучше: занятое место, чужая зона до HOME_LEVEL или стартовая зона после, дальше по уровню от нынешнего.
			final boolean offRoute = (home != null) ? !home.equals(spot.region) : spot.isStarter();
			final int score = (crowd(spot, player) >= PhantomHuntersConfig.HUNTERS_PER_SPOT ? 1000 : 0) + (offRoute ? 100 : 0) + Math.abs(spot.level - current.level);
			if (score < bestScore)
			{
				bestScore = score;
				best.clear();
			}
			if (score == bestScore)
			{
				best.add(spot);
			}
		}
		return best.isEmpty() ? null : best.get(Rnd.get(best.size()));
	}

	/**
	 * Выполнить решение стратега через фазы охотника. Не вышло (некуда, нечего продавать) — остаётся на споте, дальше правила; причина — в итог решения
	 * ({@link Choice#result}), её увидит модель, и думает он снова скоро ({@link #refuse}).
	 * @return {@code true}, если охотник ушёл со спота
	 */
	private boolean apply(Hunter hunter, Player player, Choice choice, long now)
	{
		final String who = getClass().getSimpleName() + ": Strategy: " + player.getName() + " (" + player.getLevel() + ") " + choice;
		thinkAloud(player, choice);
		// Живой отстал, и ему сказали «жду» (раздел 4.231): с места до срока не уходят.
		if (((choice.decision == Decision.SPOT_UP) || (choice.decision == Decision.SPOT_DOWN) || (choice.decision == Decision.SPOT_TO) || (choice.decision == Decision.YIELD)) && PhantomPartyLead.waits(player))
		{
			refuse(hunter, choice, now, who + ": waits for the player, keeps hunting.", "ждёшь своего, он отстал");
			return false;
		}
		// Ведёт пачку (раздел 4.242): в город она ходит вся и только за запасом.
		if (((choice.decision == Decision.TOWN) || (choice.decision == Decision.STORE) || (choice.decision == Decision.BUY) || (choice.decision == Decision.SELL) || (choice.decision == Decision.AFK)) && PhantomPackTown.handles(player))
		{
			refuse(hunter, choice, now, who + ": leads a pack, keeps hunting.", "ведёшь пачку, без неё в город не уйдёшь");
			return false;
		}
		switch (choice.decision)
		{
			case SPOT_UP:
			case SPOT_DOWN:
			{
				final HuntSpot target = choice.decision == Decision.SPOT_UP ? hunter.upSpot : hunter.downSpot;
				if ((target == null) || outgrown(target, player.getLevel(), hunter.template) || PhantomHardSpots.avoid(player, target, now))
				{
					refuse(hunter, choice, now, who + ": no such spot now, keeps hunting.", "этого спота уже нет в вариантах");
					return false;
				}
				if (roadCost(hunter, player, target, now) < 0)
				{
					refuse(hunter, choice, now, who + ": cannot pay for the trip, keeps hunting.", NO_FARE);
					return false;
				}

				LOGGER.info(who + ": " + spotLabel(hunter.spot) + " -> " + spotLabel(target) + ".");
				choice.result(true, "");
				PhantomRealQuests.ordered(player, target, now);
				moveToSpot(hunter, player, target);
				return true;
			}
			case SPOT_TO:
			{
				final StringBuilder why = new StringBuilder();
				final HuntSpot target = namedSpot(hunter, player, choice.arg, why);
				if (target == null)
				{
					refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why.toString());
					return false;
				}

				LOGGER.info(who + ": " + spotLabel(hunter.spot) + " -> " + spotLabel(target) + " (" + (int) player.calculateDistance2D(target.entry) + ").");
				choice.result(true, "");
				PhantomRealQuests.ordered(player, target, now);
				moveToSpot(hunter, player, target);
				return true;
			}
			case TOWN:
			{
				if ((now - hunter.lastTown) < TOWN_COOLDOWN)
				{
					refuse(hunter, choice, now, who + ": was in town a minute ago, keeps hunting.", "только что был в городе");
					return false;
				}

				LOGGER.info(who + ": goes to town.");
				choice.result(true, "");
				goToTown(hunter, player, now, "strategy town");
				return true;
			}
			case STORE:
			{
				final boolean nothing = PhantomHunterOutfit.storeGoods(player).isEmpty();
				final boolean dear = !nothing && (planStore(hunter, player, now) == null);
				if (nothing || dear || !takeStorePlace(now))
				{
					refuse(hunter, choice, now, who + ": nothing to sell, the trip does not pay or no place on the market, keeps hunting.", nothing ? "нечего продать" : dear ? "дорога до рынка дороже выручки" : "на рынке нет места для лавки");
					return false;
				}

				hunter.wantStore = true;
				LOGGER.info(who + ": town, then a store.");
				choice.result(true, "");
				goToTown(hunter, player, now, "strategy store");
				return true;
			}
			case BUY:
			case SELL:
			{
				// Протокол v1: проверить до похода (нет в списке, не по карману, надето), сделать — в городе первым делом ({@link #townTask}), итог — там.
				final String why = choice.decision == Decision.BUY ? PhantomHunterOutfit.buyNamedList(player, hunter.template, choice.arg, true, null).why() : PhantomHunterOutfit.sellNamed(player, choice.arg, true, null);
				if (why != null)
				{
					refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why);
					return false;
				}

				LOGGER.info(who + ": goes to " + PhantomReturnTown.name(player) + " to " + (choice.decision == Decision.BUY ? "buy" : "sell") + " it.");
				goToTown(hunter, player, now, "strategy " + choice.decision);
				hunter.townTask = choice;
				return true;
			}
			case PARTY:
			{
				if (!choice.arg.isEmpty())
				{
					return partyNamed(hunter, player, choice, now, who);
				}
				if (!shoutReady(hunter, now))
				{
					final boolean heard = (_realPlayers > 0) || (now < _strategyTestUntil);
					refuse(hunter, choice, now, who + ": " + (heard ? "shouted not long ago" : "nobody to hear") + ", keeps hunting.", heard ? "кричал недавно" : "кричать некому: живых в игре нет");
					return false;
				}

				final String text = String.format(PhantomSpeech.line(LFP_SHOUTS[Rnd.get(LFP_SHOUTS.length)]), PhantomSpeech.line(roleWord(hunter.template, player)), player.getLevel());
				final String channel = PhantomChat.getInstance().hunterShout(player, text);
				hunter.lastLfp = now;
				hunter.lfpUntil = now + LFP_WINDOW;
				_lastLfp = now;
				LOGGER.info(who + ": shouts to " + channel + " chat «" + text + "», keeps hunting and waits for an invite.");
				choice.result(true, "");
				return false;
			}
			case RAID:
			{
				if (PhantomRaid.getInstance().request(player, now))
				{
					choice.result(true, "");
					return true;
				}
				refuse(hunter, choice, now, who + ": wanted to lead a raid, but it is not possible any more.", "рейд уже не собрать");
				return false;
			}
			case HELP:
			{
				// Шаг 6: чем помочь, решает сервер ({@link PhantomNear#startHelp}), итог — там, когда кончит.
				final String why = PhantomNear.getInstance().startHelp(player, choice, now);
				if (why != null)
				{
					refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why);
				}
				return false;
			}
			case SHARE:
			{
				final String why = PhantomNear.getInstance().share(player, hunter.spot, choice, now);
				if (why != null)
				{
					refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why);
				}
				return false;
			}
			case YIELD:
			{
				// Живой всё ещё на его споте, и есть куда уйти (посчитано при вопросе): мысль — ему вслух, и ногами или телепортом на другой спот.
				final Player other = PhantomNear.getInstance().find(player, choice.arg);
				final HuntSpot target = hunter.yieldSpot;
				final String why = other == null ? "нет такого рядом" : (hunter.spot == null) || (PhantomNear.spotOf(other, hunter.spot) != hunter.spot) ? "он не на твоём споте" : (target == null) || (target == hunter.spot) || outgrown(target, player.getLevel(), hunter.template) || PhantomHardSpots.avoid(player, target, now) ? "уходить некуда" : roadCost(hunter, player, target, now) < 0 ? NO_FARE : null;
				if (why != null)
				{
					refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why);
					return false;
				}

				if (!choice.thought.isEmpty())
				{
					PhantomChat.getInstance().hunterSay(player, choice.thought, "near");
				}
				LOGGER.info(who + ": yields " + spotLabel(hunter.spot) + " to " + other.getName() + ", goes to " + spotLabel(target) + ".");
				choice.result(true, "");
				questShun(hunter, now);
				moveToSpot(hunter, player, target);
				return true;
			}
			case TRADE:
			{
				final String why = PhantomNear.getInstance().trade(player, choice, now);
				if (why != null)
				{
					refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why);
				}
				return false;
			}
			case AFK:
			{
				hunter.afkUntil = now + (choice.minutes * 60000L);
				LOGGER.info(who + ": rests in town for " + choice.minutes + " min.");
				choice.result(true, "");
				goToTown(hunter, player, now, "strategy afk");
				return true;
			}
			default:
			{
				LOGGER.info(who + ": keeps hunting at " + spotLabel(hunter.spot) + ".");
				choice.result(true, "");
				return false;
			}
		}
	}

	/**
	 * Сервер отказал: итог с причиной для модели, в лог, и следующее решение — не позже чем через {@link #REFUSED_RETHINK} мс: модель выберет другое.
	 */
	private static void refuse(Hunter hunter, Choice choice, long now, String log, String reason)
	{
		choice.result(false, reason);
		hunter.nextThink = Math.min(hunter.nextThink, now + REFUSED_RETHINK);
		LOGGER.info(log);
	}

	/**
	 * BUY и SELL по решению стратега (протокол v1) — в городе первым делом, до покупок по правилам; итог — в решение, его увидит модель.
	 */
	private void townTask(Hunter hunter, Player player, long now)
	{
		final Choice task = hunter.townTask;
		if (task == null)
		{
			return;
		}

		hunter.townTask = null;
		final String who = getClass().getSimpleName() + ": Strategy: " + player.getName() + " (" + player.getLevel() + ") " + task;
		if ((now - task.at) > TOWN_TASK_TTL)
		{
			task.result(false, PhantomHunterStrategy.NOT_DONE);
			LOGGER.info(who + ": too late, forgets it.");
			return;
		}

		if (hunter.shopping != null)
		{
			final boolean done = hunter.shopping.fulfilled();
			task.result(done, done ? "" : PhantomHunterStrategy.NOT_DONE);
			LOGGER.info(who + ": town receipts " + hunter.shopping.receipts());
			return;
		}
		final StringBuilder log = new StringBuilder();
		// BUY списком: купил хоть одну — удача, а причина про первую некупленную уходит в last вместе с ok.
		final PhantomHunterOutfit.Purchase purchase = task.decision == Decision.BUY ? PhantomHunterOutfit.buyNamedList(player, hunter.template, task.arg, false, log) : null;
		final String why = purchase != null ? purchase.why() : PhantomHunterOutfit.sellNamed(player, task.arg, false, log);
		if ((why != null) && ((purchase == null) || (purchase.bought() == 0)))
		{
			task.result(false, why);
			LOGGER.info(who + ": refused in town (" + why + ").");
			return;
		}
		task.result(true, why == null ? "" : why);
		LOGGER.info(who + ": " + log + (why != null ? ", the rest not (" + why + ")" : "") + "; " + player.getAdena() + " adena.");
	}

	/**
	 * @return можно крикнуть «лфп»: крик кто-то услышит (живой игрок в игре или самопроверка STRATEGY), а сам он и все вместе давно не кричали
	 */
	/**
	 * Директор чата ({@link PhantomChatFlow}): соло-охотник кричит «ищу пати» и без стратега — с теми же кулдаунами и тем же ожиданием инвайта.
	 * @param player охотник
	 * @param now текущее время
	 * @return слово его роли для крика, на языке мира; {@code null} — кричать рано
	 */
	String lfpShout(Player player, long now)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter == null) || !shoutReady(hunter, now))
		{
			return null;
		}
		hunter.lastLfp = now;
		hunter.lfpUntil = now + LFP_WINDOW;
		_lastLfp = now;
		return PhantomSpeech.line(roleWord(hunter.template, player));
	}

	private boolean shoutReady(Hunter hunter, long now)
	{
		return ((_realPlayers > 0) || (now < _strategyTestUntil)) && ((now - hunter.lastLfp) >= LFP_COOLDOWN) && ((now - _lastLfp) >= LFP_GLOBAL_COOLDOWN);
	}

	/**
	 * Кого стратег может позвать по имени ({@code [[PARTY имя]]}, протокол v1) — по правилам {@link #partyRefusal}.
	 * @param player охотник
	 * @return ближние первыми
	 */
	List<Player> partyCandidates(Player player)
	{
		final List<Player> result = new ArrayList<>();
		if (player.isInParty() && !PhantomHunterParty.getInstance().isLeader(player))
		{
			return result;
		}
		for (Player other : World.getVisibleObjectsInRange(player, Player.class, PARTY_ASK_RANGE))
		{
			if (partyRefusal(player, other) == null)
			{
				result.add(other);
			}
		}
		result.sort(Comparator.comparingDouble(player::calculateDistance2D));
		return result;
	}

	/**
	 * Можно ли позвать его по имени: рядом ({@value #PARTY_ASK_RANGE}, тот же спот), уровень ±{@value #PARTY_ASK_LEVEL_GAP}; охотник — свободный или лидер пати охотников с местом и на каче,
	 * живой (не офлайн-торговец) — свободный или лидер пати с местом. Сам он — без пати или лидер пати охотников с местом; тогда — только свободных охотников.
	 * @return {@code null} — можно; иначе причина отказа по-русски
	 */
	private String partyRefusal(Player player, Player other)
	{
		if ((other == null) || (other == player) || !other.isOnline() || other.isDead() || (player.calculateDistance2D(other) > PARTY_ASK_RANGE))
		{
			return "нет такого рядом";
		}
		final boolean live = other == nearLiveFor(player);
		final boolean real = live || !PhantomManager.getInstance().isPhantom(other);
		if ((real && !live && ((other.getClient() == null) || other.getClient().isDetached())) || (!real && !PhantomRelations.isHunter(other)))
		{
			return "нет такого рядом";
		}
		if (Math.abs(other.getLevel() - player.getLevel()) > (real ? PhantomRoles.inviteGap(player, other, PARTY_ASK_LEVEL_GAP) : PARTY_ASK_LEVEL_GAP))
		{
			return "не по уровню: он " + other.getLevel() + "-го, ты " + player.getLevel() + "-го";
		}

		final PhantomHunterParty parties = PhantomHunterParty.getInstance();
		final boolean leads = parties.isLeader(player);
		if (player.isInParty() && !leads)
		{
			return "ты уже в пати";
		}
		if (leads && (real || other.isInParty()))
		{
			return "ты уже ведёшь пати — зови свободных людей";
		}
		if (leads && !parties.hasRoom(player))
		{
			return "у тебя полная пати";
		}
		if (other.isInParty())
		{
			if (real ? !other.getParty().isLeader(other) : !parties.isLeader(other))
			{
				return "он в чужой пати — звать может только лидер";
			}
			if (real ? (other.getParty().getMemberCount() >= PhantomCompat.partyMax()) : !parties.hasRoom(other))
			{
				return "у него полная пати";
			}
		}
		if (!real && (!isHunting(other) || PhantomEvents.getInstance().isBusy(other) || (PhantomRaid.getInstance().raidOf(other) != null)))
		{
			return "он сейчас занят, не качается";
		}
		// Окно «вступить в пати?» лут по кругу не предлагает: живого с таким условием сам не зовёт.
		if (PhantomQuarrels.getInstance().bars(player, other) || (real && !other.isInParty() && PhantomQuarrels.getInstance().byTurn(player, other)))
		{
			return "недавно не поделили добычу";
		}
		return null;
	}

	/**
	 * {@code [[PARTY имя]]} (протокол v1): охотника — позвать или попроситься к нему, решает он ({@link PhantomHunterParty#ask}); живого свободного — окно «вступить в пати?»,
	 * живого лидера — просьба в личку. Ответ живого ждёт {@link #partyAsk}.
	 * @return {@code true}, если вступил в чужую пати напарником и правилам на этом тике делать нечего
	 */
	private boolean partyNamed(Hunter hunter, Player player, Choice choice, long now, String who)
	{
		Player other = null;
		for (Player candidate : World.getVisibleObjectsInRange(player, Player.class, PARTY_ASK_RANGE))
		{
			if (candidate.getName().equalsIgnoreCase(choice.arg.strip()))
			{
				other = candidate;
				break;
			}
		}
		final String why = partyRefusal(player, other);
		if (why != null)
		{
			refuse(hunter, choice, now, who + ": refused (" + why + "), keeps hunting.", why);
			return false;
		}

		// «Живой» самопроверки NEAR — путём живого игрока: окно «вступить в пати?» уходит в пустоту, ответа нет — через PARTY_INVITE_WAIT «отказал».
		if (PhantomManager.getInstance().isPhantom(other) && (other != nearLiveFor(player)))
		{
			// Самопроверка MIND: позванный соглашается без броска — проверка механики.
			final String no = PhantomHunterParty.getInstance().ask(player, other, _mindTest == hunter, now);
			if (no != null)
			{
				refuse(hunter, choice, now, who + ": " + other.getName() + " says no (" + no + "), keeps hunting.", no);
				return false;
			}
			choice.result(true, "");
			LOGGER.info(who + ": in a party with " + other.getName() + (PhantomHunterParty.getInstance().isLeader(player) ? ", leads it." : ", goes along with him."));
			return hunter.phase != Phase.HUNT;
		}

		final long until;
		if (other.isInParty())
		{
			// Живой ведёт пати: самому позвать нельзя — попроситься в личку; инвайт от него охотник примет как обычно ({@link #acceptsInvite}).
			PhantomCompanionManager.whisper(player, other, PhantomSpeech.format("возьмёшь в пати? %s %s", PhantomSpeech.line(roleWord(hunter.template, player)), player.getLevel()));
			until = now + PARTY_ASK_WAIT;
			PhantomSupportCalls.getInstance().asked(player, other, until);
			hunter.partyAskInvited = false;
			hunter.lfpUntil = Math.max(hunter.lfpUntil, until);
			LOGGER.info(who + ": asks " + other.getName() + " in whisper to invite him, waits " + (PARTY_ASK_WAIT / 1000) + " s.");
		}
		else
		{
			if (!PhantomCompat.askJoinParty(player, other))
			{
				refuse(hunter, choice, now, who + ": " + other.getName() + " is busy with another request, keeps hunting.", "он сейчас занят другим запросом");
				return false;
			}
			until = now + PARTY_INVITE_WAIT;
			PhantomSaid.invited(player, other);
			hunter.partyAskInvited = true;
			LOGGER.info(who + ": invites " + other.getName() + " to his party, waits for the answer.");
		}
		hunter.partyAskId = other.getObjectId();
		hunter.partyAskUntil = until;
		hunter.partyAsk = choice;
		return false;
	}

	/**
	 * Ответ живого на {@code [[PARTY имя]]}: в одной пати с охотником — «да» (звал охотник — лидерство игроку, охотник — его напарник, {@link PhantomCompanionManager#adopt});
	 * время вышло — «отказал» (окно «вступить в пати?») или «не позвал» (просьба в личку).
	 */
	private void partyAsk(Hunter hunter, Player player, long now)
	{
		final Choice ask = hunter.partyAsk;
		if (ask == null)
		{
			return;
		}

		final Player other = World.getPlayer(hunter.partyAskId);
		final String who = getClass().getSimpleName() + ": Strategy: " + player.getName() + " (" + player.getLevel() + ") " + ask;
		if ((other != null) && player.isInParty() && (player.getParty() == other.getParty()))
		{
			hunter.partyAsk = null;
			if (hunter.partyAskInvited && !PhantomCompanionManager.getInstance().isCompanion(hunter.template))
			{
				if (PhantomPartyLead.enabled() && player.getParty().isLeader(player))
				{
					PhantomPartyLead.begin(player, other, now);
				}
				else
				{
					PhantomCompanionManager.getInstance().adopt(other, player);
				}
			}
			ask.result(true, "");
			LOGGER.info(who + ": " + other.getName() + (hunter.partyAskInvited ? PhantomPartyLead.leads(player) ? " accepted, he leads." : " accepted, leads the party, he goes along." : " invited him."));
			return;
		}
		if ((other == null) || !other.isOnline() || player.isDead() || (now >= hunter.partyAskUntil))
		{
			hunter.partyAsk = null;
			final String why = hunter.partyAskInvited ? "отказал" : "не позвал";
			ask.result(false, why);
			LOGGER.info(who + ": no party (" + why + ").");
		}
	}

	/**
	 * Спот по имени из ответа стратега ({@code [[SPOT_TO имя]]}). Имена в L2HubHuntSpots.xml не уникальны (у Dark Elf Starting · восток две точки), а имя без уточнения
	 * после « · » — вся группа: из таких — что он не перерос и где мобы ему не рано ({@link #outgrown}), не занятые (до {@link PhantomHuntersConfig#HUNTERS_PER_SPOT}
	 * охотников), не тот, где стоит; ближайший. Дорогу не проверяет: дальше {@link #WALK_TRAVEL} или ногами не пройти — телепорт, как у гейткипера ({@link #travel}).
	 * @param why причина отказа по-русски — для {@code last}
	 * @return спот или {@code null} — отказ
	 */
	private HuntSpot namedSpot(Hunter hunter, Player player, String name, StringBuilder why)
	{
		final String wanted = spotKey(name);
		if (wanted.isEmpty())
		{
			why.append("не назван спот");
			return null;
		}

		final List<HuntSpot> named = new ArrayList<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if (spotKey(spot.name).equals(wanted))
			{
				named.add(spot);
			}
		}
		if (named.isEmpty())
		{
			for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
			{
				if (spotKey(spot.name).startsWith(wanted + " ·"))
				{
					named.add(spot);
				}
			}
		}
		if (named.isEmpty())
		{
			why.append("нет такого спота");
			return null;
		}

		final int level = player.getLevel();
		final List<HuntSpot> fit = new ArrayList<>();
		int min = Integer.MAX_VALUE;
		int max = 0;
		for (HuntSpot spot : named)
		{
			min = Math.min(min, spot.min);
			max = Math.max(max, spot.max);
			if (!outgrown(spot, level, hunter.template))
			{
				fit.add(spot);
			}
		}
		if (fit.isEmpty())
		{
			why.append(level < (min - early(hunter.template)) ? "рано: мобы " + min + "-" + max + " ур., а ты " + level + "-го" : "перерос: мобы " + min + "-" + max + " ур., а ты " + level + "-го");
			return null;
		}
		fit.remove(hunter.spot);
		if (fit.isEmpty())
		{
			why.append("ты уже на этом споте");
			return null;
		}

		final long now = System.currentTimeMillis();
		fit.removeIf(spot -> PhantomHardSpots.avoid(player, spot, now));
		if (fit.isEmpty())
		{
			why.append(player.isInParty() ? "твоей пати это место сейчас не по силам" : "сейчас опасно идти туда одному");
			return null;
		}
		fit.removeIf(spot -> roadCost(hunter, player, spot, now) < 0);
		if (fit.isEmpty())
		{
			why.append(NO_FARE);
			return null;
		}

		HuntSpot best = null;
		double bestDistance = Double.MAX_VALUE;
		int crowded = 0;
		for (HuntSpot spot : fit)
		{
			final int crowd = crowd(spot, player);
			if (crowd >= PhantomHuntersConfig.HUNTERS_PER_SPOT)
			{
				crowded = Math.max(crowded, crowd);
				continue;
			}
			final double distance = player.calculateDistance2D(spot.entry);
			if (distance < bestDistance)
			{
				best = spot;
				bestDistance = distance;
			}
		}
		if (best == null)
		{
			why.append("занято: там уже " + crowded + " игроков");
		}
		return best;
	}

	/**
	 * @return имя спота для сравнения: без регистра и лишних пробелов
	 */
	private static String spotKey(String name)
	{
		return name == null ? "" : name.replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
	}

	/**
	 * Мысль вслух в общий чат рядом — изредка ({@link PhantomHuntersConfig#HUNTER_STRATEGY_SAY_CHANCE}), только если рядом есть живой игрок и вокруг тихо ({@link PhantomQuiet}).
	 * Шаг 6: у HELP, SHARE, YIELD и TRADE мысль — слова живому, их говорит само решение; охотник в фокусе думает чаще — и вслух вдвое реже.
	 */
	private static void thinkAloud(Player player, Choice choice)
	{
		if ((choice.decision == Decision.HELP) || (choice.decision == Decision.SHARE) || (choice.decision == Decision.YIELD) || (choice.decision == Decision.TRADE))
		{
			return;
		}
		final int chance = PhantomFocus.getInstance().of(player) != null ? PhantomHuntersConfig.HUNTER_STRATEGY_SAY_CHANCE / 2 : PhantomHuntersConfig.HUNTER_STRATEGY_SAY_CHANCE;
		if (choice.thought.isEmpty() || (Rnd.get(100) >= chance))
		{
			return;
		}

		if (World.getFirstVisibleObject(player, Player.class, other -> !PhantomManager.getInstance().isPhantom(other) && (player.calculateDistance2D(other) < 1250)) != null)
		{
			PhantomChat.getInstance().hunterSay(player, choice.thought);
		}
	}

	/**
	 * @return кем он себя называет в крике «лфп»
	 */
	static String roleWord(PhantomTemplate template, Player player)
	{
		return PhantomRoles.word(template, player);
	}

	/** Сколько лавок охотников в каждом рыночном городе, вместе с теми, кто туда только летит. {@code but} — кроме него. */
	private java.util.Map<String, Integer> storesByTown(Hunter but)
	{
		final java.util.Map<String, Integer> stores = new java.util.HashMap<>();
		for (Hunter other : _hunters.values())
		{
			if ((other != but) && (other.phase == Phase.STORE) && (PhantomManager.getInstance().getPhantom(other.template) != null))
			{
				stores.merge(other.storeTown, 1, Integer::sum);
			}
		}
		return stores;
	}

	private int stores()
	{
		return stores(false);
	}

	private int stores(boolean includePending)
	{
		int stores = 0;
		for (Hunter other : _hunters.values())
		{
			// phaseUntil задаёт начало дел. Бронь остаётся и после них, до открытия лавки или отказа от неё.
			final boolean pending = includePending && (other.phase == Phase.TOWN) && other.storeTrip;
			if ((pending || (other.phase == Phase.STORE)) && (PhantomManager.getInstance().getPhantom(other.template) != null))
			{
				stores++;
			}
		}
		return stores;
	}

	private static String spotLabel(HuntSpot spot)
	{
		return spot == null ? "no spot" : spot.name + " (" + spot.min + "-" + spot.max + ")";
	}

	private static String spotNote(HuntSpot spot)
	{
		return spot.name + " (мобы " + spot.min + "-" + spot.max + " ур.)";
	}

	/**
	 * Самопроверка стратега без клиента ({@code HuntersSelfTest = STRATEGY}): {@value #STRATEGY_TEST_DURATION} мс стратег думает и без живых игроков, все охотники спрашивают в ближайшие 3 минуты
	 * (в пределах бюджета в минуту). Первый ответ — нарочно мусор (проверка отката на правила), следующие шесть — случайный вариант без модели (проверка выполнения), остальные — модель.
	 */
	private void strategySelfTest()
	{
		final long now = System.currentTimeMillis();
		_strategyTestUntil = now + STRATEGY_TEST_DURATION;
		_strategyTestCount = 0;
		for (Hunter hunter : _hunters.values())
		{
			hunter.nextThink = now + Rnd.get(5000, 180000);
		}
		LOGGER.info(getClass().getSimpleName() + ": SelfTest STRATEGY: " + _hunters.size() + " hunters ask the strategist within 3 minutes, test runs " + (STRATEGY_TEST_DURATION / 60000) + " minutes" + (PhantomHuntersConfig.HUNTER_STRATEGY && PhantomChat.brainEnabled() ? "." : ", but the strategist or the brains are off."));
	}

	/**
	 * @return охотник для самопроверки MIND: на споте, в бою не занят; лучше сильнее 20-го (у них споты по уровню во всём мире), с вещью по карману у NPC, со свободным охотником рядом
	 *         и с вещью на продажу — чтобы сценарий прошёл весь
	 */
	/**
	 * @return охотники в мире, живые
	 */
	/**
	 * @return все вошедшие в мир, и лежащие мёртвыми ({@link #inWorld} их отбрасывает)
	 */
	private List<Player> entered()
	{
		final List<Player> result = new ArrayList<>();
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if (player != null)
			{
				result.add(player);
			}
		}
		return result;
	}

	List<Player> inWorld()
	{
		final List<Player> result = new ArrayList<>();
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player != null) && !player.isDead())
			{
				result.add(player);
			}
		}
		return result;
	}

	private Hunter mindTestHunter()
	{
		Hunter best = null;
		int bestScore = -1;
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player == null) || (hunter.phase != Phase.HUNT) || (hunter.spot == null) || player.isDead() || PhantomEvents.getInstance().isBusy(player))
			{
				continue;
			}
			final boolean affordable = PhantomHunterOutfit.buyOffers(player, hunter.template).stream().anyMatch(PhantomHunterOutfit.Offer::afford);
			final boolean partner = partyCandidates(player).stream().anyMatch(other -> PhantomManager.getInstance().isPhantom(other) && !other.isInParty());
			final int score = (player.getLevel() >= 20 ? 8 : 0) + (affordable ? 4 : 0) + (partner ? 2 : 0) + (PhantomHunterOutfit.sellOffers(player).isEmpty() ? 0 : 1);
			if ((score > bestScore) || ((score == bestScore) && (Rnd.get(3) == 0)))
			{
				best = hunter;
				bestScore = score;
			}
		}
		return best;
	}

	/**
	 * Самопроверка протокола v1 без клиента и без мозгов ({@code HuntersSelfTest = MIND}): охотник на споте получает ответы по сценарию — цель и спот, которого нет;
	 * спот не по уровню; пати с тем, кого нет; пати со свободным охотником рядом (соглашается без броска); покупка не по карману; продажа надетого; покупка по карману;
	 * продажа из сумки; подходящий спот (лучше — с одноимённой точкой); «качаться тут». Каждый запрос (с goal и last) и каждый итог — в лог с пометкой SelfTest MIND.
	 */
	private void mindSelfTest()
	{
		final Hunter hunter = mindTestHunter();
		final Player player = hunter != null ? PhantomManager.getInstance().getPhantom(hunter.template) : null;
		if (player == null)
		{
			return;
		}
		_mindTest = hunter;
		_mindStep = 0;
		hunter.nextThink = System.currentTimeMillis() + 5000;
		LOGGER.info(getClass().getSimpleName() + ": SelfTest MIND: " + player.getName() + " (" + player.getLevel() + ", " + spotLabel(hunter.spot) + ", " + player.getAdena() + " adena) gets scripted decisions: unknown spot with a goal, a spot of wrong level, PARTY with nobody, PARTY with a hunter nearby (brought in if none), BUY too dear, SELL worn, BUY affordable, SELL from the bag, a fitting spot, then HUNT.");
	}

	/**
	 * Самопроверка MIND, шаг «PARTY с охотником»: свободный охотник рядом, а нет его — привести. Из охотников на каче без пати с уровнем ±{@value #PARTY_ASK_LEVEL_GAP} —
	 * ближайший по уровню: телепорт к проверяемому, спот — его же, чтобы там и качался. Самопроверка идёт на копии базы, так что «позвал → согласился → пати» видно в логе без клиента.
	 * @return напарник или {@code null} — подходящего охотника в мире нет
	 */
	private Player mindPartner(Hunter hunter, Player player)
	{
		// Только те, кто не откажет ещё до броска (враги, устал, только что из пати): самопроверка проверяет «позвал → согласился → пати».
		final long now = System.currentTimeMillis();
		final PhantomHunterParty parties = PhantomHunterParty.getInstance();
		final Player near = partyCandidates(player).stream().filter(other -> PhantomManager.getInstance().isPhantom(other) && !other.isInParty() && (parties.stateRefusal(player, other, now) == null)).findFirst().orElse(null);
		if (near != null)
		{
			return near;
		}

		Hunter best = null;
		Player bestPlayer = null;
		for (Hunter other : _hunters.values())
		{
			final Player candidate = other == hunter ? null : PhantomManager.getInstance().getPhantom(other.template);
			if ((candidate == null) || candidate.isInParty() || !isHunting(candidate) || PhantomEvents.getInstance().isBusy(candidate) || (PhantomRaid.getInstance().raidOf(candidate) != null) || (Math.abs(candidate.getLevel() - player.getLevel()) > PARTY_ASK_LEVEL_GAP) || (parties.stateRefusal(player, candidate, now) != null))
			{
				continue;
			}
			if ((bestPlayer == null) || (Math.abs(candidate.getLevel() - player.getLevel()) < Math.abs(bestPlayer.getLevel() - player.getLevel())))
			{
				best = other;
				bestPlayer = candidate;
			}
		}
		if (best == null)
		{
			return null;
		}

		stop(bestPlayer);
		best.spot = hunter.spot;
		best.roams = 0;
		best.lastActive = now;
		best.spotSince = best.lastActive;
		best.spotExp = PhantomWorldTime.natural(bestPlayer);
		bestPlayer.teleToLocation(new Location(player.getX(), player.getY(), player.getZ()), true);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest MIND: brings " + bestPlayer.getName() + " (" + bestPlayer.getLevel() + ") to " + spotLabel(hunter.spot) + " for PARTY by name.");
		return bestPlayer;
	}

	/**
	 * Самопроверка MIND: этот охотник думает — ответ по сценарию, запрос в лог; дальше как с ответом мозгов ({@link #decided}).
	 * @return {@code true}, если ответ дан по сценарию
	 */
	private boolean mindTest(Hunter hunter, Player player, long now)
	{
		if (_mindTest != hunter)
		{
			return false;
		}

		final Facts facts = facts(hunter, player, now);
		final Map<Decision, String> options = options(hunter, player, now, facts);
		final int level = player.getLevel();
		final String reply;
		switch (_mindStep++)
		{
			case 0:
			{
				reply = "[[GOAL проверка: до " + (level + 2) + "-го и новый шмот]] [[SPOT_TO Нет Такого Спота]] ищу, где покачаться";
				break;
			}
			case 2:
			{
				reply = "[[PARTY Нет Такого]] го в пати";
				break;
			}
			case 3:
			{
				// Свободный охотник рядом (нет — приведён на этот спот): позовёт к себе, тот согласится без броска.
				final Player partner = mindPartner(hunter, player);
				reply = partner != null ? "[[PARTY " + partner.getName() + "]] давай вместе" : "[[HUNT]] свободных людей по уровню нет, пати пропускаю";
				break;
			}
			case 4:
			{
				// Не по карману: из того, что лучше надетого, нет — вещь, которой нет в списке.
				final PhantomHunterOutfit.Offer dear = PhantomHunterOutfit.buyOffers(player, hunter.template).stream().filter(offer -> !offer.afford()).findFirst().orElse(null);
				reply = "[[BUY " + (dear != null ? dear.name() : "Нет Такой Вещи") + "]] хочу обновку";
				break;
			}
			case 5:
			{
				final Item worn = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) != null ? player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) : player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_CHEST);
				reply = "[[SELL " + (worn != null ? worn.getName() : "Нет Такой Вещи") + "]] продам старьё";
				break;
			}
			case 6:
			{
				// Списком: первая по карману и ещё одна вещь на другую часть — купит, сколько хватит адены.
				final List<PhantomHunterOutfit.Offer> offers = PhantomHunterOutfit.buyOffers(player, hunter.template);
				final PhantomHunterOutfit.Offer cheap = offers.stream().filter(PhantomHunterOutfit.Offer::afford).findFirst().orElse(null);
				final PhantomHunterOutfit.Offer next = cheap == null ? null : offers.stream().filter(offer -> !offer.part().equals(cheap.part())).findFirst().orElse(null);
				reply = cheap == null ? "[[HUNT]] по карману ничего, покупку пропускаю" : "[[BUY " + cheap.name() + (next != null ? "; " + next.name() : "") + "]] беру, по карману";
				break;
			}
			case 7:
			{
				final List<PhantomHunterOutfit.Offer> goods = PhantomHunterOutfit.sellOffers(player);
				reply = "[[SELL " + (goods.isEmpty() ? "Нет Такой Вещи" : goods.get(0).name()) + "]] сдам барыге";
				break;
			}
			case 9:
			{
				reply = "[[HUNT]] тут нормально";
				break;
			}
			case 1:
			{
				// Не по уровню: самый низкий спот, где ему рано, — нет такого (капы), тогда самый высокий из переросших.
				HuntSpot wrong = null;
				for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
				{
					if ((level < (spot.min - 4)) && ((wrong == null) || (spot.min < wrong.min)))
					{
						wrong = spot;
					}
				}
				for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
				{
					if ((wrong == null) && (level > (spot.max + 3)))
					{
						wrong = spot;
					}
				}
				reply = "[[SPOT_TO " + (wrong != null ? wrong.name : "") + "]] рискну на мобов покрепче";
				break;
			}
			case 8:
			{
				// Подходящий: лучше имя, у которого несколько точек, — проверка выбора из одноимённых.
				final Map<String, Integer> points = new HashMap<>();
				for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
				{
					points.merge(spot.name, 1, Integer::sum);
				}
				HuntSpot fitting = null;
				for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
				{
					if ((spot != hunter.spot) && !outgrown(spot, level) && (crowd(spot, player) < PhantomHuntersConfig.HUNTERS_PER_SPOT) && ((fitting == null) || ((points.get(spot.name) > 1) && (points.get(fitting.name) == 1))))
					{
						fitting = spot;
					}
				}
				reply = "[[SPOT_TO " + (fitting != null ? fitting.name : "") + "]] переезжаю" + (fitting != null ? " (точек с этим именем: " + points.get(fitting.name) + ")" : "");
				break;
			}
			default:
			{
				_mindTest = null;
				LOGGER.info(getClass().getSimpleName() + ": SelfTest MIND: done, request after the scenario: " + PhantomHunterStrategy.request(player, hunter.template, facts, options));
				return false;
			}
		}
		// Отказы проверяются и там, где варианта сейчас нет (никого рядом, по карману ничего): тег сценария — в варианты, иначе ответ был бы мусором.
		final Matcher tag = Pattern.compile("\\[\\[([A-Z_]+)").matcher(reply.replaceFirst("^\\[\\[GOAL[^\\]]*\\]\\]\\s*", ""));
		if (tag.find())
		{
			options.putIfAbsent(Decision.valueOf(tag.group(1)), "самопроверка MIND");
		}
		final String request = PhantomHunterStrategy.request(player, hunter.template, facts, options);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest MIND: step " + _mindStep + ", request: " + request);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest MIND: step " + _mindStep + ", reply: " + reply);
		hunter.nextThink = now + MIND_TEST_GAP;
		decided(hunter, player, facts, options, reply);
		return true;
	}

	/**
	 * Пара для самопроверки NEAR: проверяемый — охотник на споте без пати (лучше с ресом, хил или бафер, где рядом нет агрессивных мобов — для TRADE), и «живой» —
	 * другой охотник на каче без пати, не враг, ближайший по уровню (не дальше 10).
	 * @return {проверяемый, «живой»} или {@code null}
	 */
	private Hunter[] nearTestPair()
	{
		// Проверяемым берём только того, у кого есть «живой» рядом по уровню: иначе сильный хилер с ресом без пары перекрывал всех.
		Hunter[] pair = null;
		int bestScore = -1;
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((player == null) || (hunter.phase != Phase.HUNT) || (hunter.spot == null) || player.isDead() || player.isInParty() || (player.getLevel() < 10) || PhantomEvents.getInstance().isBusy(player) || (PhantomRaid.getInstance().raidOf(player) != null))
			{
				continue;
			}
			final boolean calm = World.getFirstVisibleObject(player, Monster.class, monster -> !monster.isDead() && monster.isAggressive() && (player.calculateDistance2D(monster) < 1500)) == null;
			final PhantomTemplate.Role role = hunter.template.getRole();
			final int score = (player.getKnownSkill(PhantomNeighbors.RESURRECTION) != null ? 8 : 0) + ((role == PhantomTemplate.Role.HEALER) || (role == PhantomTemplate.Role.BUFFER) ? 4 : 0) + (calm ? 3 : 0) + (player.getLevel() >= 20 ? 2 : 0);
			if ((score < bestScore) || ((score == bestScore) && (Rnd.get(3) != 0)))
			{
				continue;
			}
			final Hunter live = nearTestLive(hunter, player);
			if (live != null)
			{
				pair = new Hunter[]
				{
					hunter,
					live
				};
				bestScore = score;
			}
		}
		return pair;
	}

	/**
	 * «Живой» для самопроверки NEAR: охотник на охоте, не в пати, не на ивенте и не в рейде, не враг проверяемому, ближе всех по уровню (не дальше 10).
	 */
	private Hunter nearTestLive(Hunter subject, Player player)
	{
		Hunter live = null;
		int bestGap = Integer.MAX_VALUE;
		for (Hunter hunter : _hunters.values())
		{
			final Player other = hunter == subject ? null : PhantomManager.getInstance().getPhantom(hunter.template);
			if ((other == null) || (hunter.phase != Phase.HUNT) || other.isDead() || other.isInParty() || PhantomEvents.getInstance().isBusy(other) || (PhantomRaid.getInstance().raidOf(other) != null) || PhantomRelations.getInstance().isEnemy(player, other))
			{
				continue;
			}
			final int gap = Math.abs(other.getLevel() - player.getLevel());
			if ((gap <= 10) && (gap < bestGap))
			{
				live = hunter;
				bestGap = gap;
			}
		}
		return live;
	}

	/**
	 * Самопроверка шага 6 без клиента ({@code HuntersSelfTest = NEAR}): «живого» играет охотник ({@link PhantomNear#testPlayer}) — его приводят на спот проверяемого, и тот получает
	 * ответы по сценарию: SHARE на своём споте; HELP с хилом (у «живого» 30 % HP); HELP с ресом (его убивает моб рядом); HELP с бафами; HELP тому, кого нет; TRADE вещи, которой нет;
	 * TRADE вещи из сумки по цене впятеро выше магазинной (сервер зажмёт до втрое); [[PRICE]] из ответа мозгов разговора; лавку закрыли; YIELD — и «живой» приходит к нему на новый спот
	 * (событие ARRIVED). Потом {@value #NEAR_TEST_FREE} мс думают настоящие мозги ({@code "test":"near"}: без журнала и памяти). Каждый запрос, событие и итог — в лог с пометкой SelfTest NEAR.
	 */
	private void nearSelfTest()
	{
		final Hunter[] pair = nearTestPair();
		final Player player = pair != null ? PhantomManager.getInstance().getPhantom(pair[0].template) : null;
		final Player live = pair != null ? PhantomManager.getInstance().getPhantom(pair[1].template) : null;
		if ((player == null) || (live == null))
		{
			LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: no pair of hunters to test with.");
			return;
		}

		final long now = System.currentTimeMillis();
		final Hunter subject = pair[0];
		final Hunter other = pair[1];
		stop(live);
		other.spot = subject.spot;
		other.roams = 0;
		other.lastActive = now;
		other.spotSince = now;
		other.spotExp = PhantomWorldTime.natural(live);
		other.nextThink = now + 3600000;
		other.choice = null;
		live.teleToLocation(new Location(player.getX(), player.getY(), player.getZ()), true);
		PhantomNear.getInstance().testPlayer(live);
		_nearTest = subject;
		_nearLive = other;
		_nearStep = 0;
		_nearStarted = now;
		_nearNext = now + 5000;
		_nearFreeUntil = 0;
		subject.nextThink = now + NEAR_TEST_GAP;
		final PhantomTemplate template = subject.template;
		LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + player.getName() + " (" + player.getLevel() + " " + template.getRole() + ", " + spotLabel(subject.spot) + ", res " + (player.getKnownSkill(PhantomNeighbors.RESURRECTION) != null) + ") meets «live» " + live.getName() + " (" + live.getLevel() + ") brought to his spot.");
		LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: risk of " + player.getName() + " " + template.getRisk() + (template.isCautious() ? " (cautious)" : template.isReckless() ? " (reckless)" : "") + ": spot early from +" + early(template) + " levels, SPOT_UP up to +" + (template.isCautious() ? CAUTIOUS_UP : template.isReckless() ? RECKLESS_UP : 3) + ", rests below " + (int) (100 * (template.isCautious() ? CAUTIOUS_REST_HP : template.isReckless() ? RECKLESS_REST_HP : 0.45)) + "% HP, town below " + (int) (100 * (template.isCautious() ? CAUTIOUS_SUPPLIES : template.isReckless() ? RECKLESS_SUPPLIES : 0.2)) + "% supplies" + (template.isCautious() ? ", leaves for weaker mobs after " + CAUTIOUS_DEATHS + " deaths within an hour" : "") + ".");
	}

	/**
	 * Самопроверка NEAR, шаг сценария (из {@link #near}): шаг — когда прошлое решение выполнено и он не помогает и не сидит в лавке (кроме шагов с лавкой). Ответ — как от мозгов ({@link #decided}).
	 */
	private void nearTest(Hunter hunter, Player player, long now)
	{
		final Hunter liveHunter = _nearLive;
		final Player live = liveHunter != null ? PhantomManager.getInstance().getPhantom(liveHunter.template) : null;
		if ((live == null) || ((_nearFreeUntil > 0) && (now >= _nearFreeUntil)))
		{
			nearTestDone(hunter, player, live == null ? "the «live» player left the world" : "the free phase is over");
			return;
		}
		// «Живой» сам не думает и качается на споте проверяемого.
		liveHunter.nextThink = now + 3600000;
		liveHunter.choice = null;
		final PhantomNear near = PhantomNear.getInstance();
		final int step = _nearStep;
		if ((_nearFreeUntil > 0) || (now < _nearNext) || (hunter.choice != null) || (near.busy(player) && (step != 7) && (step != 8)))
		{
			return;
		}

		final String name = live.getName();
		String reply = null;
		switch (step)
		{
			case 0:
			{
				// «Живой» должен быть рядом: в его пределах фокуса и в прямой видимости.
				if (!near.players(player).contains(live))
				{
					if ((now - _nearStarted) > NEAR_TEST_MEET)
					{
						nearTestDone(hunter, player, live.getName() + " is not near after " + (NEAR_TEST_MEET / 1000) + " s (" + (int) player.calculateDistance2D(live) + ")");
					}
					return;
				}
				LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + name + " is near " + player.getName() + " (" + (int) player.calculateDistance2D(live) + "), focus " + PhantomFocus.getInstance().of(player) + ".");
				reply = "[[SHARE " + name + "]] бей своих, я своих — места хватит";
				break;
			}
			case 1:
			{
				live.setCurrentHp(live.getMaxHp() * 0.3);
				reply = "[[HELP " + name + "]] держись, подлечу";
				break;
			}
			case 2:
			{
				// Его убивает моб рядом — ресать, если есть чем; нет — отказ «нет реса».
				final Monster mob = World.getVisibleObjectsInRange(live, Monster.class, 3000).stream().filter(monster -> !monster.isDead()).findFirst().orElse(null);
				if ((mob != null) && !live.isDead())
				{
					live.reduceCurrentHp(live.getCurrentHp() + 1, mob, null);
				}
				LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + name + (live.isDead() ? " is killed by " + (mob != null ? mob.getName() : "?") : " is alive (no mob nearby)") + ".");
				reply = "[[HELP " + name + "]] лежи, щас подниму";
				break;
			}
			case 3:
			{
				reply = "[[HELP " + name + "]] на, бафы";
				break;
			}
			case 4:
			{
				reply = "[[HELP Нет Такого]] помогу";
				break;
			}
			case 5:
			{
				reply = "[[TRADE " + name + "; Нет Такой Вещи; 1000]] продам";
				break;
			}
			case 6:
			{
				List<Item> goods = PhantomNear.tradeGoods(player);
				if (goods.isEmpty())
				{
					PhantomCompat.addItem(player, ItemProcessType.REWARD, NEAR_TEST_ITEM, 1, null);
					goods = PhantomNear.tradeGoods(player);
					LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: nothing to offer, " + player.getName() + " gets item " + NEAR_TEST_ITEM + ".");
				}
				final Item item = goods.isEmpty() ? null : goods.get(0);
				reply = item == null ? "[[HUNT]] продать нечего" : "[[TRADE " + name + "; " + item.getName() + "; " + (item.getTemplate().getReferencePrice() * 5) + "]] отдам " + item.getName() + ", лавка тут";
				break;
			}
			case 7:
			{
				// Мозги разговора сторговались: цена из [[PRICE N]] — тому, кому лавка; чужому — нет (-1).
				final StringBuilder trade = new StringBuilder();
				near.tradeJson(trade, player, live, now);
				final long current = trade.length() > 0 ? Long.parseLong(trade.toString().replaceAll(".*\"price\":(\\d+).*", "$1")) : 1000;
				final String answer = "ну ладно, уступлю [[PRICE " + ((current * 2) / 3) + "]]";
				final long tagged = PhantomChat.priceTag(answer);
				final long set = near.price(player, live, tagged);
				final long stranger = near.price(player, player, tagged);
				final StringBuilder after = new StringBuilder();
				near.tradeJson(after, player, live, now);
				LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: PRICE «" + answer + "» -> tag " + tagged + ", set for " + name + ": " + set + ", for a stranger: " + stranger + "; trade " + (after.length() > 0 ? after : "(no store)") + ".");
				_nearStep++;
				_nearNext = now + NEAR_TEST_GAP;
				return;
			}
			case 8:
			{
				// Лавку закрыли (живой так и не купил): итог «лавку закрыли».
				if (player.getPrivateStoreType() == PrivateStoreType.SELL)
				{
					player.setPrivateStoreType(PrivateStoreType.NONE);
					player.broadcastUserInfo();
					LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: the store of " + player.getName() + " is closed from outside.");
				}
				_nearStep++;
				_nearNext = now + 5000;
				return;
			}
			case 9:
			{
				reply = "[[YIELD " + name + "]] ладно, занимай, я на другой";
				break;
			}
			case 10:
			{
				// Ушёл по YIELD — «живой» приходит к нему на новый спот (событие ARRIVED), дальше думают настоящие мозги.
				final boolean there = (hunter.spot != null) && (PhantomNear.spotOf(player, hunter.spot) == hunter.spot) && !player.isMoving();
				if (!there && ((now - _nearNext) < NEAR_TEST_YIELD))
				{
					return;
				}
				stop(live);
				liveHunter.spot = hunter.spot;
				liveHunter.spotSince = now;
				liveHunter.spotExp = PhantomWorldTime.natural(live);
				live.teleToLocation(new Location(player.getX(), player.getY(), player.getZ()), true);
				_nearStep++;
				_nearFreeUntil = now + NEAR_TEST_FREE;
				hunter.nextThink = now + 5000;
				LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + name + " comes to " + player.getName() + " at " + spotLabel(hunter.spot) + (there ? "" : " (he did not reach it)") + "; real brains think for " + (NEAR_TEST_FREE / 1000) + " s" + (PhantomChat.brainEnabled() ? "." : ", but the brain is off."));
				return;
			}
			default:
			{
				return;
			}
		}

		_nearStep++;
		_nearNext = now + NEAR_TEST_GAP;
		final Facts facts = facts(hunter, player, now);
		final Map<Decision, String> options = options(hunter, player, now, facts);
		// Отказы проверяются и там, где варианта сейчас нет: тег сценария — в варианты, иначе ответ был бы мусором.
		final Matcher tag = Pattern.compile("\\[\\[([A-Z_]+)").matcher(reply);
		if (tag.find())
		{
			options.putIfAbsent(Decision.valueOf(tag.group(1)), "самопроверка NEAR");
		}
		LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: step " + _nearStep + ", request: " + PhantomHunterStrategy.request(player, hunter.template, facts, options));
		LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: step " + _nearStep + ", reply: " + reply);
		decided(hunter, player, facts, options, reply);
	}

	/**
	 * @return охотник — проверяемый или «живой» идущей самопроверки NEAR: их не зовут в рейды и пати, сами они пати не собирают
	 */
	private boolean inNearTest(Hunter hunter)
	{
		return (_nearTest != null) && ((hunter == _nearTest) || (hunter == _nearLive));
	}

	/**
	 * Самопроверка NEAR: «живой» держится рядом с проверяемым — бьёт мобов AutoPlay и никуда не уходит. Убили — лежит и ждёт реса, как живой, рес принимает;
	 * не подняли за {@value #NEAR_TEST_DEAD} мс — встаёт на месте. Отстал дальше фокуса от проверяемого, который стоит на своём споте (в свободной фазе — где бы
	 * тот ни был), — его приводят к проверяемому: прогон H5 2026-10-26 — проверяемый погиб, ушёл через город на другой спот, и полчаса шагов шли без «живого».
	 * @return {@code true} — остальной тик «живому» не нужен
	 */
	private boolean nearLive(Hunter hunter, Player player, long now)
	{
		final Hunter subjectHunter = _nearTest;
		final Player subject = subjectHunter != null ? PhantomManager.getInstance().getPhantom(subjectHunter.template) : null;
		if (subject == null)
		{
			return false;
		}
		if (player.isDead())
		{
			// Общий «соглашаемся на рес» в think() до «живого» не доходит — тик кончается здесь.
			if (player.isReviveRequested())
			{
				player.reviveAnswer(1);
				hunter.deadSince = 0;
				PhantomRelations.getInstance().revived(player);
				LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + player.getName() + " accepts the resurrection.");
				return true;
			}
			if (hunter.deadSince == 0)
			{
				hunter.deadSince = now;
			}
			if ((now - hunter.deadSince) > NEAR_TEST_DEAD)
			{
				hunter.deadSince = 0;
				player.doRevive();
				player.setCurrentHp(player.getMaxHp());
				LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + player.getName() + " was not revived in " + (NEAR_TEST_DEAD / 1000) + " s, gets up.");
			}
			return true;
		}
		hunter.deadSince = 0;
		if (player.isTeleporting())
		{
			return true;
		}
		final boolean settled = (subjectHunter.phase == Phase.HUNT) && (subjectHunter.spot != null) && (subjectHunter.walkBackUntil == 0) && (subjectHunter.gatekeeperSpot == null) && !subject.isMoving() && !subject.isTeleporting() && !subject.isDead() && (PhantomNear.spotOf(subject, subjectHunter.spot) == subjectHunter.spot);
		if (((_nearFreeUntil > 0) || settled) && (player.calculateDistance2D(subject) > PhantomFocus.NEAR_RANGE))
		{
			stop(player);
			if (settled)
			{
				hunter.spot = subjectHunter.spot;
				hunter.spotSince = now;
				hunter.spotExp = PhantomWorldTime.natural(player);
			}
			player.teleToLocation(new Location(subject.getX(), subject.getY(), subject.getZ()), true);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: " + player.getName() + " fell behind " + subject.getName() + (settled ? " (at " + spotLabel(subjectHunter.spot) + ")" : "") + ", brought back.");
			return true;
		}
		if (!player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		return true;
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = SEASONAL} (раздел 4.34), только на копии базы: охотник сильнее всех в мире (не в пати, не на ивенте) с 12 кк адены —
	 * у NPC каждого идущего события, где охотник умеет больше, чем постоять (мастер Йоги, помощник Санты; Санте — украшения на 12 ёлок и билет на оружие),
	 * четыре визита подряд ({@link PhantomSeasonal#act}). Каждый визит и что у него по событию, адена и оружие — в лог с пометкой SelfTest SEASONAL.
	 */
	private void seasonalSelfTest()
	{
		Player player = null;
		for (Hunter hunter : _hunters.values())
		{
			final Player candidate = PhantomManager.getInstance().getPhantom(hunter.template);
			if ((candidate != null) && !candidate.isDead() && !candidate.isInParty() && !PhantomEvents.getInstance().isBusy(candidate) && ((player == null) || (candidate.getLevel() > player.getLevel())))
			{
				player = candidate;
			}
		}
		if (player == null)
		{
			LOGGER.info(getClass().getSimpleName() + ": SelfTest SEASONAL: no hunter in the world.");
			return;
		}
		final long topUp = 12000000 - player.getAdena();
		if (topUp > 0)
		{
			PhantomCompat.addAdena(player, ItemProcessType.REWARD, topUp, null, false);
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		LOGGER.info(getClass().getSimpleName() + ": SelfTest SEASONAL: " + player.getName() + " (" + player.getLevel() + ", risk " + (template != null ? template.getRisk() : 1) + ", weapon " + (player.getActiveWeaponItem() != null ? player.getActiveWeaponItem().getName() : "none") + "), " + player.getAdena() + " adena" + (topUp > 0 ? " (+" + topUp + ")" : "") + ".");
		for (String event : List.of("MasterOfEnchanting", "SavingSanta"))
		{
			final Npc npc = PhantomSeasonal.anyEventNpc(event);
			if (npc == null)
			{
				LOGGER.info(getClass().getSimpleName() + ": SelfTest SEASONAL: " + event + " is not running.");
				continue;
			}
			PhantomSeasonal.testSupplies(player, event);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest SEASONAL: " + event + " at " + npc.getName() + ": " + PhantomSeasonal.testState(player, event) + ".");
			for (int visit = 1; visit <= 4; visit++)
			{
				final String done = PhantomSeasonal.act(player, npc);
				LOGGER.info(getClass().getSimpleName() + ": SelfTest SEASONAL: " + event + ", visit " + visit + ": " + (done != null ? done : "nothing") + "; " + PhantomSeasonal.testState(player, event) + ", " + player.getAdena() + " adena, weapon " + (player.getActiveWeaponItem() != null ? player.getActiveWeaponItem().getName() : "none") + ".");
			}
		}
	}

	private void nearTestDone(Hunter hunter, Player player, String why)
	{
		final long now = System.currentTimeMillis();
		if (player != null)
		{
			final Facts facts = facts(hunter, player, now);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest NEAR: done (" + why + "), request after the scenario: " + PhantomHunterStrategy.request(player, hunter.template, facts, options(hunter, player, now, facts)));
		}
		final Hunter live = _nearLive;
		if (live != null)
		{
			live.nextThink = now + Rnd.get(60000L, Math.max(60000L, PhantomHunterStrategy.nextDelay()));
		}
		PhantomNear.getInstance().testPlayer(null);
		_nearTest = null;
		_nearLive = null;
		_nearFreeUntil = 0;
		hunter.nextThink = now + Rnd.get(60000L, Math.max(60000L, PhantomHunterStrategy.nextDelay()));
	}

	// ---------- ПвП ----------

	/**
	 * Охотника ударил живой игрок (или его питомец): он — враг, охотник даёт сдачи. Флаг ставит сам сервер, когда охотник бьёт в ответ.
	 */
	private void onDamaged(Hunter hunter, Player player, Creature attacker)
	{
		final Player enemy = actingPlayer(attacker);
		// Sanctioned combat is controlled by its event AI, not world revenge/flee/chat.
		if (CombatEventPolicy.sanctioned(player, enemy)) return;
		if (PhantomOutcast.getInstance().struck(player, enemy))
		{
			return;
		}
		// Караван (раздел 4.241): кого бить, решает он; дело есть дело, обид не копят.
		if ((enemy != null) && (PhantomCaravan.struck(player, enemy) || PhantomCaravan.opposed(player, enemy)))
		{
			return;
		}
		if (hunter.guest)
		{
			if ((enemy != null) && (enemy != player) && !player.isDead() && (hunter.phase != Phase.PARTY) && !player.isInDuel() && (hunter.enemyId == 0) && ((enemy.getPvpFlag() != 0) || (PhantomCompat.karma(enemy) > 0)))
			{
				hunter.enemyId = enemy.getObjectId();
				hunter.enemySeen = System.currentTimeMillis();
			}
			return;
		}
		
		// Моб добивает охотника — убьёт его живой игрок, значит «спас» (патч 0032).
		PhantomRelations.getInstance().threat(attacker, player);
		// Напал живой игрок или охотник (махач, патч 0037); напарники из .buddy — нет.
		final boolean hunterEnemy = (enemy != null) && PhantomRelations.isHunter(enemy);
		// Танатос (раздел 4.45) — тоже враг: фантом, но не напарник.
		final boolean reaper = PhantomThanatos.is(enemy);
		if ((enemy == null) || (enemy == player) || (PhantomManager.getInstance().isPhantom(enemy) && !hunterEnemy && !reaper) || player.isDead() || (hunter.phase == Phase.PARTY) || (player.isInDuel() && enemy.isInDuel() && (player.getDuelId() == enemy.getDuelId())))
		{
			return;
		}

		// Проклятый бьёт, кого начал: иначе от каждого нового обидчика разворачивался бы посреди замаха.
		if (player.isCursedWeaponEquipped() && (hunter.enemyId != 0) && (hunter.enemyId != enemy.getObjectId()))
		{
			return;
		}

		// Задел тот, с кем Mobius драться не даст: не повод вставать столбом.
		if (player.isCursedWeaponEquipped() && PhantomPk.barredByCursed(player, enemy))
		{
			return;
		}

		// Красного бьют (раздел 4.246): от сильного и от толпы уходит, а не стоит под ударами. На осаде своего клана дерётся, как все.
		final boolean karma = !reaper && PhantomRed.is(player) && !PhantomSiege.getInstance().inBattle(player);
		// Удар живого по площади задевает красного и без его воли: это не нападение.
		if (karma && PhantomRed.splash(player, enemy, attacker))
		{
			return;
		}
		final boolean red = karma && (hunter.enemyId != enemy.getObjectId());
		if (red && PhantomRed.getInstance().runsFrom(player, enemy))
		{
			return;
		}

		// ПК или Танатос напал (раздел 4.44): слабый или трус не отвечает, а убегает — тогда убийство даст ПК карму. ПК с нравом ещё белый, но от него бегут так же.
		if (!player.isCursedWeaponEquipped() && ((PhantomCompat.karma(enemy) > 0) || reaper || PhantomPkNature.getInstance().stalks(enemy, player)) && (hunter.enemyId != enemy.getObjectId()) && PhantomPk.getInstance().fleeFromAttacker(player, enemy))
		{
			return;
		}

		final boolean fresh = hunter.enemyId != enemy.getObjectId();
		hunter.enemyId = enemy.getObjectId();
		hunter.enemySeen = System.currentTimeMillis();
		if (red)
		{
			// Нападающий на красного флага не получает: без этого драка кончалась бы на первом же тике.
			hunter.brawlAggressor = true;
			hunter.brawlSince = hunter.enemySeen;
			hunter.motive = PhantomPkModel.Motive.DEFENCE;
			hunter.revenge = true;
		}
		if (fresh)
		{
			// Бьёт тот, кто вступился за друга, а начал он сам: обижаться не на что, иначе стычка тянулась бы дальше.
			if (!PhantomFriendDefence.getInstance().deserved(player, enemy))
			{
				PhantomRelations.getInstance().record(player, enemy, PhantomRelations.Kind.ATTACKED);
			}
			final int grudge = grudge(player, enemy);
			// Охотник на охотника — вслух, только если есть кому слышать.
			if (!hunterEnemy || PhantomBanter.audience(player))
			{
				PhantomChat.getInstance().hunterEvent(player, enemy, "ATTACKED", "на тебя напал " + describe(enemy) + (grudge > 0 ? ", который уже убивал тебя (" + grudge + " раз)" : "") + ", ты даёшь сдачи", "ты чё творишь?!", 180000);
			}
		}
	}

	/**
	 * «Сорян» (патч 0037): охотник уступает спот тому, у кого отжал моба, — ногами на ближайший другой спот по силам; рядом такого нет — остаётся.
	 * @param player охотник
	 */
	void yieldSpot(Player player)
	{
		// Ответ модели приходит из чужого потока — сам уход делает тик охотника.
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			hunter.yieldRequested = true;
		}
	}

	private static void yieldNow(Hunter hunter, Player player)
	{
		hunter.yieldRequested = false;
		if ((hunter.phase != Phase.HUNT) || (hunter.enemyId != 0) || player.isDead())
		{
			return;
		}

		final HuntSpot other = nearestSpot(player, hunter.spot);
		if ((other == null) || (other == hunter.spot))
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": " + player.getName() + " has no other spot nearby to yield to.");
			return;
		}
		questShun(hunter, System.currentTimeMillis());
		walkTo(hunter, player, other);
	}

	/**
	 * Махач (патч 0037, {@link PhantomBrawl} решил): угроза вслух и первый удар — как ctrl+клик у игрока: AutoPlay не бьёт того, у кого нет флага.
	 * Дальше {@link #fight}: ответил и флагнулся — ПвП до конца, нет — зачинщик отходит.
	 * @param player зачинщик
	 * @param enemy враг
	 * @param why что случилось — для угрозы
	 */
	void startBrawl(Player player, Player enemy, String why)
	{
		engage(player, enemy, "BRAWL", "ты больше не можешь терпеть " + describe(enemy) + ": " + why + ". Ты на него нападаешь — скажи это ему в лицо", "всё, достал!", why);
	}

	/**
	 * Война кланов ({@link PhantomClanWars}, {@link PhantomBrawl#warProvoked} решил): как махач, но повод — война. Враг по войне атакуем и без флага,
	 * поэтому зачинщик не отходит, если тот не ответил ({@link #fight}).
	 * @param player зачинщик
	 * @param enemy враг из враждующего клана
	 * @param enemyClan его клан
	 */
	void startWarFight(Player player, Player enemy, String enemyClan)
	{
		engage(player, enemy, "WAR_FIGHT", "твой клан воюет с кланом «" + enemyClan + "», а рядом " + describe(enemy) + " из этого клана. Ты нападаешь — скажи ему что-нибудь", Rnd.nextBoolean() ? "за клан!" : PhantomSpeech.format("о, %s. ну держись", enemyClan), "clan war with " + enemyClan);
	}

	/**
	 * Война с кланом игрока (раздел 4.50, этап 4): на одного живого нападают не больше {@code HunterClanWarPlayerAttackers} разом.
	 * @return охотников, которые сейчас дерутся с ним (напали сами или отвечают), вместе с теми, кто бьёт его за ведущим пати
	 */
	int attackers(Player target)
	{
		int count = 0;
		for (Hunter hunter : _hunters.values())
		{
			if (hunter.enemyId == target.getObjectId())
			{
				count++;
			}
			else if (hunter.phase == Phase.PARTY)
			{
				final Player player = World.getPlayer(hunter.template.getName());
				if ((player != null) && (player.getTarget() == target) && player.isInCombat() && target.isAutoAttackable(player))
				{
					count++;
				}
			}
		}
		return count;
	}

	/**
	 * Самопроверка CLANWARPLAYER: спот другого охотника охотнику по уровню — перейдя на него, он там и останется (перерос — тик уведёт на другой).
	 */
	boolean fitsSpot(Player player, Player as)
	{
		final Hunter other = _hunters.get(as.getName().toLowerCase());
		return (other != null) && (other.spot != null) && !outgrown(other.spot, player.getLevel());
	}

	/**
	 * Самопроверка CLANWARPLAYER: охотник переходит на спот другого охотника, иначе тик «далеко от спота» вернёт его телепортом.
	 * @return перешёл
	 */
	boolean sameSpot(Player player, Player as)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		final Hunter other = _hunters.get(as.getName().toLowerCase());
		if ((hunter == null) || (other == null) || (other.spot == null))
		{
			return false;
		}
		hunter.spot = other.spot;
		hunter.walkBackUntil = 0;
		return true;
	}

	/**
	 * @return охотник сейчас дерётся с этим игроком (самопроверка CLANWARPLAYER)
	 */
	boolean isFighting(Player player, Player enemy)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.enemyId == enemy.getObjectId());
	}

	private void engage(Player player, Player enemy, String kind, String what, String fallback, String why)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter == null) || hunter.guest)
		{
			return;
		}

		final long now = System.currentTimeMillis();
		hunter.enemyId = enemy.getObjectId();
		hunter.enemySeen = now;
		hunter.brawlAggressor = true;
		hunter.brawlSince = now;
		if (player.isSitting())
		{
			player.standUp();
		}
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		player.setTarget(enemy);
		player.getAI().setIntentionAttack(enemy);
		if (PhantomBanter.audience(player))
		{
			PhantomChat.getInstance().hunterEvent(player, enemy, kind, what, fallback, 600000);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " attacks " + enemy.getName() + " (" + why + ").");
	}

	/**
	 * Кровь за кровь (раздел 4.44, {@link PhantomPk} решил): нападение на живого обидчика — как махач ({@link #fight}), но не отходит, а добивает;
	 * белого — с кармой, её даёт Mobius.
	 * @param player охотник
	 * @param victim обидчик
	 */
	void startRevenge(Player player, Player victim)
	{
		if (PhantomGuests.is(player))
		{
			return;
		}
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter == null)
		{
			return;
		}
		strike(hunter, player, victim, null);
		PhantomChat.getInstance().hunterEvent(player, victim, "REVENGE", "мимо проходит " + describe(victim) + ", который " + (grudge(player, victim) > 0 ? "убивал тебя (" + grudge(player, victim) + " раз)" : "нападал на тебя") + ". Кровь за кровь — ты нападаешь первым, скажи ему это", "кровь за кровь!", 600000);
	}

	/** Нападает и добивает: AutoPlay белого не бьёт, поэтому первый удар — свой, как ctrl+клик. */
	private static void strike(Hunter hunter, Player player, Player victim, PhantomPkModel.Motive motive)
	{
		final long now = System.currentTimeMillis();
		hunter.motive = motive;
		hunter.enemyId = victim.getObjectId();
		hunter.enemySeen = now;
		hunter.brawlAggressor = true;
		hunter.brawlSince = now;
		hunter.revenge = true;
		if (player.isSitting())
		{
			player.standUp();
		}
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		player.setTarget(victim);
		if (!PhantomForceAttack.strike(player, victim))
		{
			player.getAI().setIntentionAttack(victim);
		}
	}

	/**
	 * Вылазка пешки с ПК-нравом (раздел 4.246, {@link PhantomPkNature} решил и предупредил).
	 * @return напала: на каче и ни с кем не дерётся
	 */
	boolean startPk(Player player, Player victim)
	{
		if (PhantomGuests.is(player))
		{
			return false;
		}
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if ((hunter == null) || (hunter.enemyId != 0) || !hunts(player))
		{
			return false;
		}
		strike(hunter, player, victim, PhantomPkModel.Motive.PREY);
		return true;
	}

	/**
	 * Бить ПК (раздел 4.44): драка, как в ответ на нападение ({@link #fight}): AutoPlay по персонажам, цель — ПК (его бьют без кармы).
	 * @return начал (на каче и ни с кем не дерётся)
	 */
	boolean engagePk(Player player, Player pk)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		// Своя пати: в Rift и Камалоке до сброса драки дело не доходит, враг висел бы до конца похода.
		if ((hunter == null) || hunter.guest || (hunter.phase != Phase.HUNT) || (hunter.enemyId != 0) || player.isDead() || (player.isInParty() && (player.getParty() == pk.getParty())))
		{
			return false;
		}
		hunter.enemyId = pk.getObjectId();
		hunter.enemySeen = System.currentTimeMillis();
		hunter.brawlAggressor = false;
		hunter.revenge = false;
		hunter.motive = null;
		return true;
	}

	/**
	 * @return охотник уже дерётся с этим игроком: бьёт ПК ({@link #engagePk}), мстит или отвечает на нападение
	 */
	boolean fights(Player player, Player target)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		return (hunter != null) && (hunter.enemyId == target.getObjectId());
	}

	/**
	 * Рейд на эпика или охота на Танатоса (разделы 4.43, 4.45): лидер лёг — рейд ведёт этот охотник, он уже не напарник, а ведущий ({@link PhantomRaid#drive}).
	 */
	void takeRaidLead(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter == null)
		{
			return;
		}
		hunter.phase = Phase.HUNT;
		hunter.enemyId = 0;
		raidStarts(player);
	}

	/**
	 * Охотника убил живой игрок: запомнить обидчика (переменная персонажа, переживает рестарт) и высказаться.
	 */
	private void onKilled(Hunter hunter, Player player, Creature killer)
	{
		hunter.enemyId = 0;
		hunter.brawlAggressor = false;
		hunter.revenge = false;
		hunter.motive = null;
		// ПК (раздел 4.44) получил по заслугам — в летопись.
		final Player pkKiller = actingPlayer(killer);
		if ((pkKiller != null) && (pkKiller != player))
		{
			hunter.slainAt = System.currentTimeMillis();
		}
		if ((pkKiller != null) && (pkKiller != player) && (PhantomCompat.karma(player) > 0))
		{
			PhantomPk.getInstance().onPkKilled(player, pkKiller);
		}
		// PvP-ивент (раздел 4.33): смерть на арене — спорт, не обида; поднимет ивент, в город не уходит.
		if (player.isOnEvent())
		{
			return;
		}
		final Player enemy = actingPlayer(killer);
		if ((enemy != null) && (enemy != player))
		{
			PhantomBiography.getInstance().slain(player, enemy);
		}
		// До fell: погибшего охранника караван тут же вычёркивает, и к died() он уже ничем не занят.
		if (PhantomCaravan.busy(player) || PhantomDuel.getInstance().isBusy(player) || booked(player))
		{
			hunter.awayAt = System.currentTimeMillis();
		}
		final boolean caravan = PhantomCaravan.opposed(player, enemy);
		PhantomCaravan.fell(player, enemy);
		if (caravan)
		{
			return;
		}
		if (PhantomHuntersConfig.HUNTER_HARD_SPOTS && (killer instanceof Monster mob) && (hunter.phase == Phase.HUNT)
			&& (PhantomRaid.getInstance().raidOf(player) == null))
		{
			PhantomHardSpots.killed(player, hunter.spot, mob, System.currentTimeMillis());
		}
		// Война кланов (раздел 4.50): счёт стороне убийцы.
		PhantomClanWars.getInstance().onKill(player, enemy);
		PhantomPkOutcry.getInstance().killed(player, enemy);
		// Убил живой игрок или охотник в махаче (патч 0037).
		final boolean hunterEnemy = (enemy != null) && PhantomRelations.isHunter(enemy);
		if ((enemy == null) || (enemy == player) || (PhantomManager.getInstance().isPhantom(enemy) && !hunterEnemy))
		{
			return;
		}

		// Убил тот, кто вступился за друга, а начал он сам: обиды нет, иначе ссора пошла бы по кругу и по клану.
		final boolean deserved = PhantomFriendDefence.getInstance().deserved(player, enemy);
		final int count = deserved ? grudge(player, enemy) : addGrudge(player, enemy);
		if (!deserved && (!hunterEnemy || PhantomBanter.audience(player)))
		{
			PhantomChat.getInstance().hunterEvent(player, enemy, "KILLED", "тебя убил " + describe(enemy) + (count > 1 ? " — уже " + count + "-й раз" : "") + "; ты лежишь и скоро вернёшься в город", count > 1 ? "опять ты... ну погоди" : "ну ты и гад...", 60000);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " was killed by " + enemy.getName() + " (" + count + ").");
		if (hunterEnemy)
		{
			PhantomStories.fell(player, enemy);
			PhantomGestures.getInstance().onVictory(enemy);
		}
	}

	/**
	 * Проклятое оружие на земле (разнеслось на весь мир сообщением о регионе): бегут {@value #CURSED_SEEKERS} ближайших охотника с кача, как бежали живые. Обычный подбор его не берёт (IgnoredAutoPickItems), только этот забег.
	 */
	private void seekCursed(List<Player> onSpots, long now)
	{
		for (WorldObject weapon : PhantomCompat.cursedOnGround())
		{
			int running = 0;
			for (Hunter hunter : _hunters.values())
			{
				if (hunter.cursedItem == weapon)
				{
					running++;
				}
			}

			final List<Player> near = new ArrayList<>();
			for (Player player : onSpots)
			{
				if ((player.getInstanceId() == weapon.getInstanceId()) && (player.calculateDistance2D(weapon) <= CURSED_RANGE))
				{
					near.add(player);
				}
			}
			near.sort((first, second) -> Double.compare(first.calculateDistance2D(weapon), second.calculateDistance2D(weapon)));
			for (Player player : near)
			{
				final Hunter hunter = _hunters.get(player.getName().toLowerCase());
				if (running >= CURSED_SEEKERS)
				{
					break;
				}
				if ((hunter != null) && (now >= hunter.cursedRetry))
				{
					hunter.phase = Phase.CURSED;
					hunter.cursedItem = weapon;
					hunter.cursedUntil = now + CURSED_TIMEOUT;
					stop(player);
					running++;
					LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") runs for the cursed weapon, " + (int) player.calculateDistance2D(weapon) + " away.");
				}
			}
		}
	}

	/**
	 * Фаза {@link Phase#CURSED}: оружия ещё нет — бежит за ним; успели раньше или не добежал — назад на кач. Подобрал — {@link #holdCursed}.
	 */
	private void cursed(Hunter hunter, Player player, long now)
	{
		hunter.lastActive = now;
		if (player.isCursedWeaponEquipped())
		{
			holdCursed(hunter, player, now);
			return;
		}

		final WorldObject weapon = hunter.cursedItem;
		if ((weapon == null) || !weapon.isSpawned() || (now >= hunter.cursedUntil))
		{
			hunter.cursedItem = null;
			hunter.cursedRetry = now + CURSED_RETRY;
			backToHuntNearby(hunter, player, true);
			return;
		}

		if (player.calculateDistance2D(weapon) <= CURSED_PICKUP)
		{
			// Защита дропа первые секунды держит его за убившим моба: тогда не выйдет, следующий тик попробует снова.
			final Item own = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
			player.doPickupItem(weapon);
			if (player.isCursedWeaponEquipped())
			{
				PhantomHunterOutfit.keepOwn(player, own);
				hunter.cursedItem = null;
				hunter.cursedHeld = true;
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") picked up the cursed weapon.");
				PhantomNews.post("pk", PhantomSpeech.format("%s подобрал проклятое оружие", player.getName()), player.getName(), player);
			}
			return;
		}

		if (!player.isMoving())
		{
			final Location at = new Location(weapon.getX(), weapon.getY(), weapon.getZ());
			player.setRunning();
			if (!runRoute(player, at))
			{
				runTo(player, at);
			}
		}
	}

	/**
	 * Проклятое оружие в руках: кач рядом, отдых, сдача тому, кто напал. Города, лавки, пати, рейда и ивентов нет: дела охотника идут только из {@link Phase#HUNT}.
	 * Отвечает тому, кто бьёт, и сам нападает на соседей ({@link #cursedPrey}, решение автора 2026-11-01); для других охотников он ПК, они бьют его или бегут ({@link PhantomPk}).
	 */
	private void holdCursed(Hunter hunter, Player player, long now)
	{
		if (!hunter.cursedHeld)
		{
			// Было при нём до рестарта сервера: вход фантома идёт мимо EnterWorld, облик вернуть самим.
			hunter.cursedHeld = true;
			PhantomCompat.restoreCursedForm(player);
		}

		if ((hunter.enemyId != 0) && fight(hunter, player, now))
		{
			return;
		}

		// С оружием все вокруг — добыча: сила оружия растёт от убийств.
		if (PhantomHuntersConfig.HUNTER_CURSED_ATTACKS && (player.getCurrentHp() > (player.getMaxHp() / 2)))
		{
			final Player prey = cursedPrey(player);
			if (prey != null)
			{
				hunter.enemyId = prey.getObjectId();
				hunter.enemySeen = now;
				hunter.brawlAggressor = false;
				hunter.revenge = false;
				hunter.cursedIdleSince = 0;
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") with the cursed weapon attacks " + prey.getName() + " (" + prey.getLevel() + ").");
				if (PhantomBanter.audience(player))
				{
					PhantomChat.getInstance().hunterEvent(player, prey, "CURSED", "у тебя в руках проклятое оружие, и ты нападаешь на " + describe(prey), "с дороги", 600000);
				}
				fight(hunter, player, now);
				return;
			}
		}

		if (rest(player, hunter.template))
		{
			return;
		}

		if (!player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		PhantomHunterOutfit.syncMelee(player);

		if (player.isInCombat() || player.isAttackingNow() || player.isCastingNow() || player.isMoving())
		{
			hunter.cursedIdleSince = 0;
			return;
		}

		if (hunter.cursedIdleSince == 0)
		{
			hunter.cursedIdleSince = now;
			return;
		}

		if ((now - hunter.cursedIdleSince) >= CURSED_IDLE)
		{
			hunter.cursedIdleSince = 0;
			final HuntSpot spot = nearestSpot(player, null);
			if ((spot != null) && (player.calculateDistance2D(spot.entry) > spot.radius))
			{
				player.setRunning();
				if (!runRoute(player, spot.entry))
				{
					runTo(player, spot.entry);
				}
			}
		}
	}

	/**
	 * На кого нападает с проклятым оружием: ближайший живой игрок или охотник, до которого можно дойти. Не трогает своих по клану и пати, напарников, Танатоса, лавки, ГМ, мирные зоны, ивенты, олимпиаду, дуэли и тех, кому 20 и меньше.
	 * @param player держатель оружия
	 * @return цель или {@code null}
	 */
	private static Player cursedPrey(Player player)
	{
		if (player.isInsideZone(ZoneId.PEACE))
		{
			return null;
		}

		Player nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Player other : World.getVisibleObjectsInRange(player, Player.class, CURSED_PREY_RANGE))
		{
			if (other.isDead() || other.isInvisible() || other.isGM() || other.isInsideZone(ZoneId.PEACE) || other.isInsideZone(ZoneId.NO_PVP) || other.isInStoreMode() || other.isInOlympiadMode() || other.isInDuel() || other.isOnEvent() || other.isSpawnProtected() || PhantomThanatos.is(other) || PhantomPk.barredByCursed(player, other))
			{
				continue;
			}
			if ((PhantomManager.getInstance().isPhantom(other) && !PhantomRelations.isHunter(other)) || ((player.getClanId() != 0) && (other.getClanId() == player.getClanId())) || (player.isInParty() && player.getParty().containsPlayer(other)))
			{
				continue;
			}

			final double distance = player.calculateDistance2D(other);
			if ((distance < nearestDistance) && PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), other.getX(), other.getY(), other.getZ(), player.getInstanceId()))
			{
				nearest = other;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Драка с обидчиком: AutoPlay переключается на персонажей, цель — он; AutoUse бьёт скиллами. Обидчик ушёл, умер или стал неатакуемым — конец драки.
	 * @return {@code true}, если драка продолжается
	 */
	private boolean fight(Hunter hunter, Player player, long now)
	{
		final Player enemy = World.getPlayer(hunter.enemyId);
		// Охотник гонится за обидчиком, бьёт ПК — пока он рядом (раздел 4.44); за обидчиком — не дольше PhantomPk.CHASE.
		// Красный, что отбивается, за белым не гонится: тот перестал бить — и он перестал.
		final boolean defends = (hunter.motive == PhantomPkModel.Motive.DEFENCE) && (enemy != null) && (PhantomCompat.karma(enemy) <= 0);
		if ((enemy != null) && !defends && (hunter.revenge || (PhantomCompat.karma(enemy) > 0)) && (player.calculateDistance2D(enemy) <= 2500))
		{
			hunter.enemySeen = now;
		}
		final boolean gone = (enemy == null) || (defends && ((now - hunter.enemySeen) > PhantomRedModel.BLOW)) || !enemy.isOnline() || (player.calculateDistance2D(enemy) > 2500) || ((now - hunter.enemySeen) > 60000) || (hunter.revenge && ((now - hunter.brawlSince) > PhantomPk.CHASE));
		final boolean hunterEnemy = (enemy != null) && PhantomRelations.isHunter(enemy);

		// Проклятый бьёт и белых. Кто бьёт ПК, флага не получает (Player.updatePvPStatus), isAutoAttackable для него false, и без этого драка кончалась на первом же тике: держатель стоял и умирал.
		final boolean cursedFight = player.isCursedWeaponEquipped() && (enemy != null) && !player.isInsideZone(ZoneId.PEACE) && !enemy.isInsideZone(ZoneId.PEACE) && !enemy.isInsideZone(ZoneId.NO_PVP);

		// Махач (патч 0037): страх ПК. Зачинщик бьёт только того, кто ответил и флагнулся; не ответил за GRACE или почти мёртв без флага — отойти, белого не добивать.
		// Враг по войне кланов (раздел 4.50) — не белый: Mobius даёт бить его без флага и кармы.
		final boolean grace = hunter.brawlAggressor && ((now - hunter.brawlSince) < PhantomBrawl.GRACE);
		final boolean war = !gone && PhantomClanWars.getInstance().atWar(player, enemy);
		if (!gone && !war && !cursedFight && hunter.brawlAggressor && !hunter.revenge && !enemy.isDead() && (enemy.getPvpFlag() == 0) && (!grace || (enemy.getCurrentHp() < (enemy.getMaxHp() * 0.4))))
		{
			player.abortAttack();
			player.getAI().setIntentionActive();
			if (PhantomBanter.audience(player))
			{
				PhantomChat.getInstance().hunterEvent(player, enemy, "BRAWL_OFF", "ты напал на " + enemy.getName() + ", а он даже не отвечает — бить белого ниже твоего достоинства (и карму брать не хочешь), ты отходишь", "ссыкло, даже не отвечаешь", 600000);
			}
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " backs off " + enemy.getName() + ": no flag.");
			endFight(hunter, player);
			return false;
		}

		if (gone || enemy.isDead() || (!enemy.isAutoAttackable(player) && !grace && !hunter.revenge && !cursedFight))
		{
			// Живой соперник лёг от его руки; охотника считает его собственная смерть (onKilled).
			if ((enemy != null) && enemy.isDead() && !gone && !hunterEnemy && !cursedFight)
			{
				PhantomRivals.getInstance().contest(player, enemy, PhantomRivalModel.Contest.PVP);
			}
			if (hunter.revenge && (hunter.motive != null))
			{
				PhantomPkNature.getInstance().ended(player, enemy, hunter.motive, (enemy != null) && enemy.isDead() && !gone);
			}
			else if ((enemy != null) && enemy.isDead() && !gone && hunter.revenge)
			{
				PhantomPk.getInstance().onRevengeKill(player, enemy);
				PhantomGestures.getInstance().onVictory(player);
			}
			else if ((enemy != null) && enemy.isDead() && !gone && (!hunterEnemy || PhantomBanter.audience(player)))
			{
				// Живого врага по войне кланов счёт берёт здесь; охотника — его собственная смерть (onKilled).
				if (!hunterEnemy)
				{
					PhantomClanWars.getInstance().onKill(enemy, player);
				}
				PhantomGestures.getInstance().onVictory(player);
				PhantomChat.getInstance().hunterEvent(player, enemy, "WON", player.isCursedWeaponEquipped() ? "ты завалил " + enemy.getName() + " проклятым оружием" : hunter.brawlAggressor ? "ты завалил " + enemy.getName() + " в махаче" : "ты завалил " + enemy.getName() + ", который на тебя напал", "изи)", 180000);
			}
			endFight(hunter, player);
			return false;
		}

		if (player.isSitting())
		{
			player.standUp();
			return true;
		}

		// Цель держит он сам, как ctrl+клик: автобой ушёл бы на мобов.
		if (cursedFight)
		{
			if (player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().stopAutoPlay(player);
			}
			if ((player.getTarget() != enemy) || (player.getAI().getIntention() != Intention.ATTACK))
			{
				player.setTarget(enemy);
				player.getAI().setIntentionAttack(enemy);
			}
			return true;
		}

		// Пока у врага нет флага, AutoPlay его не бьёт — зачинщик бьёт сам, как ctrl+клик.
		if ((grace || hunter.revenge) && (enemy.getPvpFlag() == 0) && (PhantomCompat.karma(enemy) <= 0))
		{
			// Насмерть — всем, что есть; в махаче, пока тот не ответил, скиллов не тратит.
			if (hunter.revenge && PhantomForceAttack.strike(player, enemy))
			{
				return true;
			}
			if ((player.getTarget() != enemy) || (player.getAI().getIntention() != Intention.ATTACK))
			{
				player.setTarget(enemy);
				player.getAI().setIntentionAttack(enemy);
			}
			return true;
		}

		player.getAutoPlaySettings().setNextTargetMode(2); // персонажи
		if (player.getTarget() != enemy)
		{
			player.setTarget(enemy);
		}
		if (!player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		return true;
	}

	private static void endFight(Hunter hunter, Player player)
	{
		hunter.enemyId = 0;
		hunter.brawlAggressor = false;
		hunter.revenge = false;
		hunter.motive = null;
		player.getAutoPlaySettings().setNextTargetMode(1); // снова мобы
		PhantomForceAttack.calm(player);
		if ((player.getTarget() instanceof Player))
		{
			player.setTarget(null);
		}
	}

	/**
	 * Враг проходит мимо — охотник его узнаёт (не чаще раза в 15 минут на каждого). Остыла обида или помирились — молчит (патч 0032).
	 */
	private static void noticeGrudges(Player player)
	{
		if (!PhantomRelations.getInstance().hasEnemies(player))
		{
			return;
		}

		for (Player other : World.getVisibleObjectsInRange(player, Player.class, 700))
		{
			if (PhantomManager.getInstance().isPhantom(other) || other.isInvisible() || !PhantomRelations.getInstance().isEnemy(player, other))
			{
				continue;
			}

			final int count = grudge(player, other);
			PhantomChat.getInstance().hunterEvent(player, other, "GRUDGE", "мимо проходит " + describe(other) + ", который " + (count > 0 ? "убивал тебя (" + count + " раз)" : "нападал на тебя") + " — ты его узнал", "о, опять ты...", 900000);
		}
	}

	/**
	 * @return сколько раз этот игрок убивал охотника ({@link PhantomRelations}); враг ли он — {@link PhantomRelations#isEnemy}
	 */
	static int grudge(Player hunter, Player other)
	{
		return PhantomRelations.getInstance().kills(hunter, other);
	}

	private static int addGrudge(Player hunter, Player other)
	{
		return PhantomRelations.getInstance().record(hunter, other, PhantomRelations.Kind.KILLED);
	}

	/**
	 * Рядом с трупом охотника живой игрок, не враг, или охотник-хилер с ресом (патч 0033): может реснуть — охотник лежит дольше ({@link PhantomHuntersConfig#HUNTER_REVIVE_WAIT}).
	 */
	private static boolean reviverNear(Player player)
	{
		return World.getFirstVisibleObject(player, Player.class, other -> !other.isDead() && !other.isInvisible() && (player.calculateDistance2D(other) < REVIVE_RANGE) && !PhantomRelations.getInstance().isEnemy(player, other) && (!PhantomManager.getInstance().isPhantom(other) || PhantomNeighbors.getInstance().canRevive(other, player))) != null;
	}

	/**
	 * Часы игры охотника: копятся на тике, пока он в мире; сохраняются с персонажем ({@value #PLAYED_VARIABLE}).
	 */
	private static void played(Hunter hunter, Player player, long now)
	{
		if (!hunter.playedLoaded)
		{
			hunter.played = player.getVariables().getLong(PLAYED_VARIABLE, 0) * 1000;
			hunter.playedLoaded = true;
		}
		else if ((hunter.playedTick > 0) && ((now - hunter.playedTick) < (TICK * 5)))
		{
			hunter.played += now - hunter.playedTick;
		}
		hunter.playedTick = now;
	}

	/**
	 * @param player охотник
	 * @return сколько часов он провёл в мире — по ним остывают отношения ({@link PhantomRelations})
	 */
	public double playedHours(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter == null)
		{
			return 0;
		}
		if (!hunter.playedLoaded)
		{
			hunter.played = player.getVariables().getLong(PLAYED_VARIABLE, 0) * 1000;
			hunter.playedLoaded = true;
		}
		return hunter.played / 3600000.0;
	}

	/**
	 * @param player охотник
	 * @return он на каче, свободен и не дерётся с игроком — его можно звать в пати охотников (патч 0036)
	 */
	public boolean isHunting(Player player)
	{
		// Нападение объявлено (раздел 4.246): до удара ни его, ни жертву не зовут никуда.
		return hunts(player) && !PhantomPkNature.getInstance().holds(player, System.currentTimeMillis());
	}

	/** То же без объявленного нападения: о нём спрашивает само нападение ({@link PhantomPkNature}). */
	boolean hunts(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		// Ждёт дуэли или дерётся на ней (раздел 4.40) — не на каче: в пати, рейд и махач его не звать (прогон H5 2026-10-22: принявших вызов разобрали в пати охотников).
		// Возница, охрана и грабители каравана (раздел 4.241) заняты до конца рейса.
		// Пара самопроверки NEAR — тоже не звать: прогон 2026-10-26 — проверяемого увёл рейд посреди YIELD.
		// Красный (раздел 4.246) отмывается один: ни в рейд, ни в пати, ни на рынок.
		return (hunter != null) && !PhantomRed.is(player) && (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && (hunter.spot != null) && !player.isDead() && !PhantomDuel.getInstance().isBusy(player) && !PhantomMeetings.getInstance().attends(player) && !inNearTest(hunter) && !PhantomOutcast.child(hunter.template) && !PhantomCaravan.busy(player) && !booked(player);
	}

	/**
	 * Самопроверка NEAR (раздел 4.3): «живой» — охотник без клиента, но мозгам проверяемого и его {@code [[PARTY имя]]} он живой игрок —
	 * в выборе PARTY {@code real:true}, позвать — окном «вступить в пати?», как настоящего (прогон 2026-10-26: «живого» в выборе не было — пару NEAR {@link #isHunting} не зовёт).
	 * @param player охотник
	 * @return «живой», если {@code player} — проверяемый NEAR; иначе {@code null}
	 */
	private Player nearLiveFor(Player player)
	{
		final Hunter subject = _nearTest;
		final Hunter live = _nearLive;
		if ((subject == null) || (live == null) || (PhantomManager.getInstance().getPhantom(subject.template) != player))
		{
			return null;
		}
		return PhantomManager.getInstance().getPhantom(live.template);
	}

	/**
	 * Охотник собрал пати охотников (патч 0036): счёт «качались вместе» — с нуля, как у вступившего ({@link #joinedParty}).
	 * @param player лидер
	 */
	public void ledParty(Player player)
	{
		final Hunter hunter = _hunters.get(player.getName().toLowerCase());
		if (hunter != null)
		{
			hunter.together.clear();
			hunter.togetherAwards.clear();
			hunter.togetherTick = 0;
		}
	}

	/**
	 * Охотник в пати: время рядом с каждым живым или охотником из пати; за каждые {@link #TOGETHER_STEP} мс — «качались вместе» (не больше {@link #TOGETHER_MAX} за пати).
	 */
	private static void together(Hunter hunter, Player player, long now)
	{
		final long delta = hunter.togetherTick > 0 ? Math.min(now - hunter.togetherTick, TICK * 5) : 0;
		hunter.togetherTick = now;
		if ((delta <= 0) || !player.isInParty() || player.isDead())
		{
			return;
		}

		for (Player member : player.getParty().getMembers())
		{
			// С живыми и с охотниками (патч 0036: пати охотников); напарники из .buddy — нет.
			if ((member == player) || (PhantomManager.getInstance().isPhantom(member) && !PhantomRelations.isHunter(member) && !PhantomGuests.is(member)) || !member.isOnline() || member.isDead() || (player.calculateDistance2D(member) > TOGETHER_RANGE))
			{
				continue;
			}

			final int id = member.getObjectId();
			final long time = hunter.together.merge(id, delta, Long::sum);
			if ((time >= TOGETHER_STEP) && (hunter.togetherAwards.getOrDefault(id, 0) < TOGETHER_MAX))
			{
				hunter.together.put(id, time - TOGETHER_STEP);
				hunter.togetherAwards.merge(id, 1, Integer::sum);
				PhantomRelations.getInstance().record(player, member, PhantomRelations.Kind.HUNTED);
				PhantomConsta.note(player, member);
			}
		}
	}

	private static Player actingPlayer(Creature creature)
	{
		if (creature instanceof Player)
		{
			return (Player) creature;
		}
		if (creature instanceof Summon)
		{
			return ((Summon) creature).getOwner();
		}
		return null;
	}

	static String describe(Player other)
	{
		// Для мозгов: «hierophant» модель зовёт магом, а «dominator» — хилером.
		final String note = PhantomPartyRoles.note(other.getPlayerClass().name());
		return other.getName() + " (" + other.getLevel() + " ур., " + other.getPlayerClass().name().replace('_', ' ').toLowerCase() + (note.isEmpty() ? "" : " — " + note) + ")";
	}

	// ---------- На споте ----------

	/** @return доля HP, ниже которой он отдыхает: характер важнее карточки, кроме лекаря, которому надо вернуться в стойку. {@code template} бывает и {@code null} */
	static double restHp(Player player, PhantomTemplate template)
	{
		if ((template != null) && (template.isCautious() || template.isReckless()) && !PhantomClassCards.needsForm(player))
		{
			return template.isCautious() ? CAUTIOUS_REST_HP : RECKLESS_REST_HP;
		}
		return PhantomClassCards.restHp(player, 0.45);
	}

	/**
	 * Отдых сидя: HP ниже 45 % (осторожный — ниже 60 %, рисковый — ниже 25 %, «Разум 2.0», шаг 6; у карточки класса может быть свой порог) или мало маны, а она ему нужна
	 * ({@link PhantomClassCards#mana}); рядом никто не бьёт — сесть; встать при 95 % HP и 90 % MP или при опасности. Умеет лечить себя — сперва лечится.
	 * @return {@code true}, если отдыхает
	 */
	private static boolean rest(Player player, PhantomTemplate template)
	{
		final PhantomClassCards.Mana mana = PhantomClassCards.mana(player);
		final double restHp = restHp(player, template);
		final double hp = player.getCurrentHp() / Math.max(1, player.getMaxHp());
		final double mp = player.getCurrentMp() / Math.max(1, player.getMaxMp());
		final boolean danger = inDanger(player);
		if (player.isSitting())
		{
			if (danger || ((hp >= RESTED_HP) && ((mana == null) || (mp >= mana.stand()))))
			{
				player.standUp();
			}
			return true;
		}

		final boolean hurt = hp < restHp;
		if (!danger && !player.isAttackingNow() && PhantomClassCards.heals(player, hurt, System.currentTimeMillis()))
		{
			return true;
		}

		final boolean tired = (mana != null) && PhantomClassCards.tired(player, mana);
		if (!danger && !hurt && PhantomClassCards.converts(player, tired))
		{
			return true;
		}

		if ((hurt || tired) && !danger && (player.isAttackingNow() || player.isCastingNow()) && !player.isAutoPlaying() && !((player.getTarget() instanceof Creature target) && !target.isAlikeDead()))
		{
			// Добил, а замах или заряд ещё идёт: сесть сервер не даст. Автобой уже остановлен ({@link PhantomClassCards}), сядет на следующем такте.
			return true;
		}
		if ((hurt || tired) && !danger && !player.isAttackingNow() && !player.isCastingNow())
		{
			player.setTarget(null);
			player.abortAttack();
			player.getAI().setIntentionActive();
			PhantomClassCards.sit(player, hurt);
			return true;
		}
		return false;
	}

	private static boolean partyAttacked(Player player)
	{
		return partyAttacked(player, DANGER_RANGE);
	}

	private static boolean partyAttacked(Player player, int range)
	{
		final Party party = player.getParty();
		for (Player member : party == null ? List.of(player) : party.getMembers())
		{
			if (!member.isDead() && (member.calculateDistance2D(player) <= range) && inDanger(member))
			{
				return true;
			}
		}
		return false;
	}

	static boolean inDanger(Player player)
	{
		// Питомец, а не слуга: тот за хозяина и дерётся, а бычок с птичкой сами не бьют, и моб их добил бы у сидящего хозяина на глазах.
		final Summon pet = PhantomCompat.pet(player);
		for (Monster monster : World.getVisibleObjectsInRange(player, Monster.class, DANGER_RANGE))
		{
			if (monster.isAlikeDead())
			{
				continue;
			}

			// Цель моба в драке AttackableAI держит только в ИИ, getTarget() остаётся пустым или старым (находка параллельной сессии, патч 0034).
			final Creature attackTarget = PhantomCompat.attackTarget(monster);
			final boolean attacking = monster.getAI().getIntention() == Intention.ATTACK;
			final WorldObject victim = (attackTarget != null) && attacking ? attackTarget : monster.getTarget();
			if (((victim == player) || ((pet != null) && (victim == pet))) && (monster.isInCombat() || attacking))
			{
				return true;
			}
		}
		return false;
	}

	/** Отдельно от пешей дороги — ждёт повтора перелёта, а не бежит к точке назначения. */
	private static boolean waitingForLeap(Hunter hunter)
	{
		return (hunter.leapSince != 0) && (hunter.walkBackUntil != 0);
	}

	/** Повтор полёта после ожидания у зрителя. Если бьют, сначала отбивается. */
	private static void retryLeap(Hunter hunter, Player player, HuntSpot spot, long now)
	{
		if (player.isAttackingNow() || player.isCastingNow() || player.isInCombat() || inDanger(player))
		{
			return;
		}
		PhantomDetour.haltWalk(player);
		if ((now < hunter.walkBackUntil) && ((now - hunter.leapSince) < LEAP_WAIT))
		{
			return;
		}

		// За одиночкой всё ещё идут. Вместо побега или исчезновения на глазах — попрощаться и вернуться
		// в город как свитком. Группа остаётся вместе, за героя хозяина новый расход не выбираем.
		if ((hunter.red == 0) && !hunter.guest && !player.isInParty() && PhantomNear.watched(player.getLocation(), LEAP_SEEN))
		{
			if ((hunter.wavedForLeap != hunter.leapSince) && PhantomGestures.getInstance().farewell(player, now))
			{
				hunter.wavedForLeap = hunter.leapSince;
				return;
			}
			hunter.leapSince = 0;
			hunter.leapPays = false;
			hunter.walkBackUntil = 0;
			hunter.walkRoute = null;
			hunter.walkRetryAt = 0;
			hunter.leftTown = false;
			if (PhantomCompat.isInTown(player))
			{
				toGatekeeper(hunter, player, spot, true);
			}
			else
			{
				goToTown(hunter, player, now, "watched departure");
			}
			return;
		}
		leap(hunter, player, spot, now);
	}

	/**
	 * Поводок: убежал за мобами дальше радиуса спота — назад к центру; совсем далеко — телепорт. Мобов рядом нет — прогулка по споту, а после нескольких пустых прогулок — другой спот.
	 */
	private void leash(Hunter hunter, Player player, long now)
	{
		final HuntSpot spot = hunter.spot;
		final double distance = player.calculateDistance2D(spot.entry);
		// Ожидание не даёт шага по старому маршруту и не продлевается от приближения к цели.
		// Если уже на месте, ниже закроем дорогу как обычно.
		if (waitingForLeap(hunter) && (distance > (spot.radius * 1.3)))
		{
			retryLeap(hunter, player, spot, now);
			return;
		}
		// Идёт и приближается — не застрял, даже если обход по геодате и драки по дороге дольше расчёта по прямой (патч 0044).
		if ((hunter.walkBackUntil != 0) && ((now - hunter.walkProgressAt) >= WALK_PROGRESS_CHECK))
		{
			final double left = walkLeft(hunter, player, spot);
			final boolean progress = left < (hunter.walkProgressDistance - WALK_PROGRESS_MIN);
			if (progress)
			{
				hunter.walkBackUntil = Math.max(hunter.walkBackUntil, now + WALK_PROGRESS_CHECK);
			}
			hunter.walkProgressAt = now;
			if (!PhantomHuntersConfig.HUNTER_PATH_STATES || progress)
			{
				// Не продлевать дорогу бесконечно при беге туда-сюда между двумя точками.
				hunter.walkProgressDistance = left;
			}
		}
		if (distance <= (spot.radius * 1.3))
		{
			// Вернулся: дорога назад больше не нужна.
			hunter.around.arrived(player);
			if (hunter.leftTown)
			{
				arrived(hunter, player, spot, now);
			}
			if (hunter.walkBackUntil != 0)
			{
				hunter.walkBackUntil = 0;
				hunter.walkFails = 0;
				hunter.walkRetryAt = 0;
				hunter.leapSince = 0;
				hunter.leapPays = false;
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " reached " + spot.name + " on foot.");
			}
		}
		else if ((hunter.walkBackUntil != 0) && (now > hunter.walkBackUntil))
		{
			if ((hunter.walkFought < ROAD_FIGHT) && (player.isInCombat() || player.isAttackingNow() || player.isCastingNow()))
			{
				hunter.walkFought += WALK_PROGRESS_CHECK;
				// Срок вышел под ударами. Даём после боя ещё один интервал на движение по прежней дороге.
				hunter.walkBackUntil = now + WALK_PROGRESS_CHECK;
				hunter.walkProgressAt = now;
				hunter.walkLastDistance = Double.MAX_VALUE;
				return;
			}
			hunter.walkBackUntil = 0; // шёл и не дошёл — застрял в геодате
			if (backToRoad(hunter, player, spot, now))
			{
				return;
			}
			// Сначала — другой спот поблизости, тоже ногами; второй раз подряд не вышло — телепорт, как раньше.
			PhantomTrouble.stuck(player, spot.entry, spot.name);
			final HuntSpot other = hunter.walkFails++ == 0 ? nearestSpot(player, spot) : null;
			if (other != null)
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " got stuck walking to " + spot.name + " (" + (int) distance + (player.isInCombat() ? ", в бою" : "") + "), tries " + other.name + ".");
				walkTo(hunter, player, other);
				return;
			}
			hunter.walkFails = 0;
			if (PhantomHuntersConfig.HUNTER_TOWN_ROADS && PhantomCompat.isInTown(player))
			{
				// Застрял, не выйдя из города: улетает от гейткипера и с платой, а не с места.
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " got stuck leaving town for " + spot.name + " (" + (int) distance + ").");
				toGatekeeper(hunter, player, spot, true);
				return;
			}
			LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " got stuck walking back to " + spot.name + " (" + (int) distance + (player.isInCombat() ? ", в бою" : "") + "), teleports.");
			leap(hunter, player, spot, now);
			return;
		}
		// Далеко от спота — телепорт; кроме дороги ногами: её ведёт таймер выше.
		if ((distance > WALK_RANGE) && (hunter.walkBackUntil == 0))
		{
			leap(hunter, player, spot, now);
			return;
		}

		if (player.isAttackingNow() || player.isCastingNow())
		{
			return;
		}
		// Пачка из города: отбивают отставшего — ведущий дальше не бежит.
		if (hunter.leftTown && (hunter.walkBackUntil != 0) && player.isInParty() && partyAttacked(player, ROAD_DANGER))
		{
			return;
		}

		if (distance > (spot.radius * 1.3))
		{
			final WorldObject target = player.getTarget();
			if ((target == null) || !(target instanceof Monster) || ((Monster) target).isAlikeDead() || (player.calculateDistance2D(target) > 300))
			{
				player.setTarget(null);
				// В дороге ногами — по маршруту или с обходом ({@link #walkStep}); на споте убежал за мобами — назад к центру.
				if (hunter.walkBackUntil != 0)
				{
					walkStep(hunter, player, spot, distance);
				}
				// Назад тоже в обход: он ушёл за мобом за препятствие, и прямая к центру упиралась в то же самое. Идущему команду не повторять, иначе он тратил бы перестройки маршрута.
				else if (!player.isMoving() || (player.getAI().getIntention() != Intention.MOVE_TO))
				{
					player.setRunning();
					hunter.around.leads(spot.entry);
					if (!runRoute(player, spot.entry))
					{
						runTo(player, spot.entry);
					}
				}
			}
			return;
		}

		if ((now - hunter.lastActive) > IDLE_ROAM)
		{
			hunter.lastActive = now;
			// Живой отстал — с места без него не уходят.
			if (PhantomPartyLead.waits(player))
			{
				return;
			}
			hunter.roams++;
			if (hunter.roams > ROAMS_BEFORE_SWITCH)
			{
				if (PhantomHuntersConfig.HUNTER_PATH_STATES)
				{
					final Monster nearby = spotMonster(player, spot);
					if (PhantomPath.idle(nearby != null) == PhantomPath.State.EMPTY)
					{
						hunter.emptySpot = spot;
						hunter.emptySince = now;
					}
					else if (hunter.roams == (ROAMS_BEFORE_SWITCH + 1))
					{
						// Моб есть, но автобой его не взял. Одна попытка подойти, затем смена места без отметки «пусто».
						final Location at = nearby.getLocation();
						if (!runRoute(player, at))
						{
							runTo(player, at);
						}
						return;
					}
					hunter.roams = 0;
				}
				questShun(hunter, now);
				goToSpot(hunter, player, spot);
				return;
			}

			final double angle = Rnd.nextDouble() * 2 * Math.PI;
			final int r = Rnd.get(200, Math.max(250, spot.radius));
			final int x = spot.entry.getX() + (int) (Math.cos(angle) * r);
			final int y = spot.entry.getY() + (int) (Math.sin(angle) * r);
			final int z = GeoEngine.getInstance().getHeight(x, y, spot.entry.getZ());
			if (PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), x, y, z, player.getInstanceId()))
			{
				player.getAI().setIntentionMoveTo(new Location(x, y, z));
			}
		}
	}

	/** После серии прогулок проверяем видимых живых мобов в пределах самого спота. */
	private static Monster spotMonster(Player player, HuntSpot spot)
	{
		Monster closest = null;
		double best = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, 3 * spot.radius))
		{
			if (mob.isAlikeDead() || mob.isRaid() || (mob.calculateDistance2D(spot.entry) > spot.radius)
				|| (Math.abs(mob.getZ() - player.getZ()) > 400) || (mob.getLevel() < spot.min) || (mob.getLevel() > spot.max))
			{
				continue;
			}
			final double distance = player.calculateDistance2D(mob);
			if (distance < best)
			{
				best = distance;
				closest = mob;
			}
		}
		return closest;
	}

	// ---------- К мобу в обход (раздел 4.83) ----------

	private static long _detourTick;
	private static int _detourSearches;
	private static long _detourSince = System.currentTimeMillis();
	private static int _detoured;
	private static int _refused;
	private static int _pockets;

	/** Моб, которого бьёт; {@code null} — не моб или уже мёртв. */
	private static Monster prey(Player player)
	{
		return (player.getTarget() instanceof Monster monster) && !monster.isAlikeDead() ? monster : null;
	}

	/** Дотянется отсюда или добежит по прямой: одна линия по геодате. */
	static boolean open(Player player, Monster mob)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		return (PhantomCompanionManager.inReach(player, mob, player.getPhysicalAttackRange() + DETOUR_SLACK) && geo.canSeeTarget(player, mob)) || PhantomCompat.canMoveToTarget(geo, player.getX(), player.getY(), player.getZ(), mob.getX(), mob.getY(), mob.getZ(), player.getInstanceId());
	}

	/** Одиночку бьёт кто-то другой: тут не до обхода. */
	private static boolean pressed(Player player, Monster mob)
	{
		return inDanger(player) && (PhantomHunterOutfit.victimOf(mob) != player);
	}

	/** Моба видно, а прямо к нему не пройти: намерение ATTACK ведёт игрока по прямой, без поиска дороги, и он упирался и стоял от полуминуты. Смотрит раз на моба и когда встал. */
	private static boolean walled(Hunter hunter, Player player, Monster mob)
	{
		final PhantomDetour around = hunter.around;
		if ((mob == null) || PhantomHunterOutfit.isCaster(player) || player.isSitting() || player.isMovementDisabled() || player.isAttackingNow() || player.isCastingNow() || ((around.clearMob == mob.getObjectId()) && player.isMoving())
			|| (hunter.spot == null) || (player.calculateDistance2D(hunter.spot.entry) > (hunter.spot.radius * 1.3)))
		{
			return false;
		}
		if (!open(player, mob))
		{
			around.clearMob = 0;
			return true;
		}
		around.clearMob = mob.getObjectId();
		around.refusedMob = 0;
		return false;
	}

	/**
	 * Ведущий в обход не ходит. Если прямая закрыта, он запрашивает другую цель, а товарищи могут продолжать бой.
	 */
	private void leads(Hunter hunter, Player player, long now)
	{
		for (int i = 0; i < POCKET; i++)
		{
			final Monster shared = PhantomPartyHunt.target(player, player, now);
			if ((shared != null) && (shared != player.getTarget()) && ((shared.getObjectId() != hunter.frozenMob) || (now >= hunter.frozenAvoidUntil) || inDanger(player) || GeoEngine.getInstance().canSeeTarget(player, shared)))
			{
				player.setTarget(shared);
			}
			final Monster mob = prey(player);
			if (!walled(hunter, player, mob))
			{
				return;
			}
			PhantomPartyHunt.skip(player, mob, now);
			refuse(hunter, player, mob, now);
		}
	}

	/**
	 * Одиночка застрял за препятствием и не нашёл другой цели. Пачка меняет спот по прежним признакам простоя и пустого места.
	 * @return ушёл на другой спот: тик кончился
	 */
	private boolean pocketed(Hunter hunter, Player player)
	{
		final PhantomDetour around = hunter.around;
		around.empty = player.isInParty() || (around.refusedMob == 0) || (prey(player) != null) ? 0 : around.empty + 1;
		if (around.empty < POCKET)
		{
			return false;
		}
		_pockets++;
		around.forget(player);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is walled in at " + player.getX() + ", " + player.getY() + ", tries another spot.");
		goToSpot(hunter, player, hunter.spot);
		return true;
	}

	/**
	 * Одиночке моб мог отойти за угол. Он идёт в обход, а не пройти или далеко — берёт другого. Дорогу ищут не чаще {@value #DETOUR_SEARCHES} раз за такт на всех.
	 * @return пошёл в обход или отказался от моба: тик кончился
	 */
	private boolean blocked(Hunter hunter, Player player, long now)
	{
		final Monster mob = prey(player);
		final PhantomDetour around = hunter.around;
		if ((mob == null) || player.isInParty() || ((around.refusedMob == mob.getObjectId()) && (now < around.refusedUntil)) || !walled(hunter, player, mob))
		{
			return false;
		}
		if (pressed(player, mob))
		{
			around.forget(player);
			return false;
		}
		if (!maySearch(now))
		{
			return false;
		}
		final List<Location> road = PhantomPath.find(player.getX(), player.getY(), player.getZ(), mob.getX(), mob.getY(), mob.getZ(), 0, player.getInstanceId(), DETOUR_NODES);
		final double length = road == null ? Double.MAX_VALUE : length(player, road);
		final boolean far = length > Math.min(DETOUR_MAX, (player.calculateDistance2D(mob) * 2) + DETOUR_EXTRA);
		if (!far && ((around.lastMob != mob.getObjectId()) || (now >= (around.until + REFUSED))))
		{
			around.lastMob = mob.getObjectId();
			around.until = now + (((long) length * 1000) / WALK_SPEED) + DETOUR_SPARE;
		}
		if (far || (now >= around.until))
		{
			refuse(hunter, player, mob, now);
			return true;
		}
		_detoured++;
		around.mob = mob.getObjectId();
		around.to = road.get(road.size() - 1);
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		player.abortAttack();
		giveRoute(player, road);
		around.leads(around.to);
		return detours(hunter, player, now);
	}

	/** @return идёт в обход: автобой пока не нужен */
	private boolean detours(Hunter hunter, Player player, long now)
	{
		final PhantomDetour around = hunter.around;
		around.tick(player, hunter.spot, true, now);
		if (around.mob == 0)
		{
			return false;
		}
		final Monster mob = World.findObject(around.mob) instanceof Monster monster && !monster.isAlikeDead() ? monster : null;
		if ((mob == null) || pressed(player, mob))
		{
			// Моба не стало или напали: дальше не бежит, автобой в атаку посылает только стоящего. Обидчика целью могли уже поставить, его не трогать.
			around.forget(player);
			PhantomDetour.halt(player);
			if (player.getTarget() == mob)
			{
				player.setTarget(null);
			}
			return false;
		}
		if (player.isMovementDisabled() || open(player, mob))
		{
			// Дошёл: дальше как обычно.
			around.arrived(player);
			player.setTarget(mob);
			return false;
		}
		// Срок вышел и на ходу: ход Mobius умеет повиснуть, а до frozen() этот тик не доходит.
		if ((now < around.until) && player.isMoving())
		{
			return true;
		}
		if ((now < around.until) && (player.calculateDistance2D(around.to) <= FROZEN_MOVE))
		{
			// Пришёл, а моб уже не тут: новая дорога, срок прежний.
			around.arrived(player);
			player.setTarget(mob);
			return false;
		}
		player.setRunning();
		if ((now >= around.until) || !runRoute(player, around.to))
		{
			PhantomDetour.halt(player);
			refuse(hunter, player, mob, now);
		}
		return true;
	}

	/** К этому мобу не дойти: возьмёт другого. */
	private static void refuse(Hunter hunter, Player player, Monster mob, long now)
	{
		_refused++;
		hunter.around.arrived(player);
		hunter.around.refusedMob = mob.getObjectId();
		hunter.around.refusedUntil = now + REFUSED;
		player.setTarget(null);
		player.abortAttack();
		player.getAI().setIntentionActive();
	}

	private static double length(Player player, List<Location> road)
	{
		double length = 0;
		int x = player.getX();
		int y = player.getY();
		for (Location point : road)
		{
			length += Math.hypot(point.getX() - x, point.getY() - y);
			x = point.getX();
			y = point.getY();
		}
		return length;
	}

	/** Поиски делят все охотники: тик у них общий. Заодно раз в десять минут — сводка в журнал. */
	private static boolean maySearch(long now)
	{
		if ((now - _detourSince) >= DETOUR_STATS)
		{
			LOGGER.info(PhantomHunterManager.class.getSimpleName() + ": mobs behind obstacles in " + ((now - _detourSince) / 60000) + " min: went around " + _detoured + ", took another " + _refused + ", walled in " + _pockets + ".");
			_detourSince = now;
			_detoured = _refused = _pockets = 0;
		}
		// Время у всех пешек такта одно. По разнице считать нельзя: такт приходит и через 1999 мс.
		if (now != _detourTick)
		{
			_detourTick = now;
			_detourSearches = 0;
		}
		return _detourSearches++ < DETOUR_SEARCHES;
	}

	/**
	 * Застыл на споте (раздел 4.83): бежит на месте с повисшим ходом Mobius или держит моба, до которого не дойти. AutoPlay такого не будит, а поводок считает занятым.
	 * Первый раз — сброс цели, хода и намерения, второй раз подряд на том же месте — другой спот.
	 * До вызова тик доходит не всегда: пока охотник сидит, {@link #rest} кончает тик раньше. Поэтому простой считается только по тикам подряд:
	 * иначе вставший после минутного отдыха с первой же целью сходил за застывшего.
	 * @return {@code true}, если сбросил: тик кончился
	 */
	private boolean frozen(Hunter hunter, Player player, long now)
	{
		final WorldObject target = player.getTarget();
		final boolean working = player.isAttackingNow() || player.isCastingNow() || PhantomClassCards.servitorFights(player);
		final boolean unseen = (now - hunter.frozenCheck) > FROZEN_GAP;
		hunter.frozenCheck = now;
		final boolean moved = unseen || (Math.abs(player.getX() - hunter.frozenX) > FROZEN_MOVE) || (Math.abs(player.getY() - hunter.frozenY) > FROZEN_MOVE);
		if (working || moved)
		{
			hunter.frozenResets = 0;
		}
		if (working || moved || player.isSitting() || player.isMovementDisabled() || (!player.isMoving() && !(target instanceof Monster)))
		{
			hunter.frozenX = player.getX();
			hunter.frozenY = player.getY();
			hunter.frozenSince = now;
			return false;
		}
		if ((now - hunter.frozenSince) < FROZEN_TIME)
		{
			return false;
		}
		hunter.frozenSince = now;
		final boolean again = hunter.frozenResets++ > 0;
		final Intention intention = player.getAI().getIntention();
		final int skillId = intention == Intention.CAST ? PhantomCompat.castingSkillId(player) : 0;
		final Skill skill = skillId > 0 ? player.getKnownSkill(skillId) : null;
		final int range = skill == null ? -1 : player.getMagicalAttackRange(skill);
		final Monster mob = target instanceof Monster monster ? monster : null;
		final Boolean visible = mob == null ? null : GeoEngine.getInstance().canSeeTarget(player, mob);
		final boolean choose = !again && (mob != null) && !mob.isAlikeDead() && !visible && !player.isAttackingNow() && !player.isCastingNow() && !inDanger(player);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " froze at " + player.getX() + ", " + player.getY() + " (moving " + player.isMoving() + ", target " + (target == null ? "-" : target.getName()) + ", " + intention + frozenTarget(player, target) + ", skill range " + range + ", visible " + visible + ")" + (again ? ", tries another spot." : choose ? ", picks another target." : ", resets."));
		PhantomTrouble.froze(player, hunter.spot == null ? null : hunter.spot.name, target, new PhantomTroubleModel.Freeze(intention.name(), range, mob == null ? -1 : (int) player.calculateDistance2D(mob), visible));
		if (choose)
		{
			// Не сбрасываем память AutoPlay о недоступных мобах. Если других не видно, он выберет сам.
			hunter.frozenMob = mob.getObjectId();
			hunter.frozenAvoidUntil = now + FROZEN_TIME;
			player.stopMove(null);
			player.setTarget(null);
			player.getAI().setIntentionActive();
			if ((hunter.spot != null) && !player.isInParty())
			{
				final Monster next = anotherTarget(player, hunter.spot, mob);
				if (next != null)
				{
					player.setTarget(next);
				}
			}
			return true;
		}
		stop(player);
		player.stopMove(null);
		player.getAI().setIntentionIdle();
		if (again)
		{
			hunter.frozenResets = 0;
			goToSpot(hunter, player, hunter.spot);
		}
		return true;
	}

	/** Для одиночки — свободная цель на своём споте в пределах прямой видимости и хода. */
	private static Monster anotherTarget(Player player, HuntSpot spot, Monster blocked)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		return World.getNearestVisibleObjectInRange(player, Monster.class, DANGER_RANGE, mob -> (mob != blocked) && !mob.isAlikeDead() && !mob.isRaid() && !mob.isChampion() && !mob.isInCombat()
			&& mob.isTargetable() && !mob.isInvul() && mob.isAutoAttackable(player) && (PhantomHunterOutfit.victimOf(mob) == null)
			&& (mob.getLevel() >= spot.min) && (mob.getLevel() <= spot.max) && (mob.calculateDistance2D(spot.entry) <= spot.radius) && (Math.abs(mob.getZ() - player.getZ()) <= 400)
			&& !PhantomPartyHunt.tough(mob, player) && geo.canSeeTarget(player, mob)
			&& PhantomCompat.canMoveToTarget(geo, player.getX(), player.getY(), player.getZ(), mob.getX(), mob.getY(), mob.getZ(), player.getInstanceId()));
	}

	/**
	 * @return для журнала: жив ли моб в цели застывшего, далеко ли он и кого бьёт
	 */
	private static String frozenTarget(Player player, WorldObject target)
	{
		if (!(target instanceof Monster monster))
		{
			return "";
		}
		final WorldObject victim = PhantomHunterOutfit.victimOf(monster);
		return ", " + (monster.isAlikeDead() ? "dead" : "alive") + ", distance " + (int) player.calculateDistance2D(monster) + ", hits " + (victim == null ? "nobody" : victim == player ? "him" : victim.getName());
	}

	private static void stop(Player player)
	{
		AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		player.setTarget(null);
		player.abortAttack();
		player.abortCast();
	}

	/**
	 * Шанс дропа вещей (не адены) с моба, убитого охотником (NpcTemplate): HunterDropChanceMultiplier — чтобы было что ставить в лавку.
	 */
	public static double dropChanceMultiplier(Creature killer)
	{
		final Player player = killer == null ? null : killer.asPlayer();
		return (player != null) && getInstance().isHunter(player) ? PhantomHuntersConfig.HUNTER_DROP_CHANCE_MULTIPLIER : 1;
	}

	public boolean isHunter(Player player)
	{
		return _hunters.containsKey(player.getName().toLowerCase()) && PhantomManager.getInstance().isPhantom(player);
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = UI}: окно GM на вкладках «Все» и «Лавки», раздел доски на «Мой уровень» и «Все», .buddy, .daily, .raid и .clans — в {@link #UI_TEST_FILE}.
	 * Кнопки там не работают; смотреть, что строится, какой длины и как выглядит. При L2HubLanguage = en в лог — что в этих окнах осталось по-русски.
	 */
	private void uiSelfTest(Player viewer)
	{
		final String[][] admin =
		{
			{
				"admin_hunters"
			},
			{
				"admin_hunters",
				"store",
				"name",
				"0"
			}
		};
		final StringBuilder sb = new StringBuilder(65536);
		sb.append("<!doctype html><meta charset=\"utf-8\"><title>L2Hub: окна пешек</title><body style=\"background:#1b1b1b;color:#ddd;font:12px Tahoma\">");
		sb.append("<p>Зритель: ").append(viewer.getName()).append(" (").append(viewer.getLevel()).append(" ур.). Кнопки не работают.</p>");
		for (String[] args : admin)
		{
			final String html = PhantomHunterUi.admin(viewer, args);
			sb.append("<h3>//hunters ").append(String.join(" ", args).substring("admin_hunters".length())).append(" — ").append(html.length()).append(" символов (предел 17200)</h3>");
			sb.append("<div style=\"width:280px;border:1px solid #555;padding:4px\">").append(html).append("</div>");
		}
		for (String tab : new String[]
		{
			"near",
			"all"
		})
		{
			final String html = PhantomHunterUi.board(viewer, tab, 0, "bypass _bbshubhunters");
			sb.append("<h3>Alt+B, вкладка ").append(tab).append(" — ").append(html.length()).append(" символов</h3>");
			sb.append("<div style=\"width:560px;border:1px solid #555;padding:4px\">").append(html).append("</div>");
		}
		final String clans = String.join("<br>", PhantomHunterClans.getInstance().describe(viewer));
		final String[][] others =
		{
			{
				".buddy",
				PhantomUi.render(viewer, "bypass voice .buddy")
			},
			{
				".daily",
				WorldDaily.getInstance().html(viewer)
			},
			{
				".raid",
				PhantomRaid.getInstance().html(viewer)
			},
			{
				".clans",
				clans
			}
		};
		for (String[] window : others)
		{
			sb.append("<h3>").append(window[0]).append(" — ").append(window[1].length()).append(" символов</h3>");
			sb.append("<div style=\"width:280px;border:1px solid #555;padding:4px\">").append(window[1]).append("</div>");
		}
		sb.append("</body>");
		if ("en".equals(L2HubWorldConfig.LANGUAGE))
		{
			// Заголовки самого отчёта («символов», «вкладка») — по-русски: смотрим только окна.
			final List<String> left = new ArrayList<>();
			final java.util.regex.Matcher russian = java.util.regex.Pattern.compile("<div[^>]*>(.*?)</div>", java.util.regex.Pattern.DOTALL).matcher(sb);
			while (russian.find())
			{
				for (String piece : russian.group(1).split("<[^>]*>"))
				{
					if (piece.matches("(?s).*[\\u0400-\\u04FF].*") && !left.contains(piece))
					{
						left.add(piece);
					}
				}
			}
			LOGGER.info(getClass().getSimpleName() + ": SelfTest UI: language en, Russian left in the windows: " + left.size() + (left.isEmpty() ? "" : " — " + String.join(" | ", left.subList(0, Math.min(30, left.size())))));
		}

		try
		{
			Files.writeString(Path.of(UI_TEST_FILE), sb, StandardCharsets.UTF_8);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest UI: windows for " + viewer.getName() + " written to " + UI_TEST_FILE + ".");
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": SelfTest UI: could not write " + UI_TEST_FILE + ".", e);
		}
	}

	// ---------- Снимок для окон ----------

	/**
	 * Охотник в мире, как его видят окна //hunters и «Охотники» на Alt+B ({@link PhantomHunterUi}).
	 */
	public static final class HunterView
	{
		public final Player player;
		/** HUNT, TOWN, STORE, RECRUIT, PARTY или DEAD. */
		public final String phase;
		/** Спот, на котором качается или куда вернётся; {@code null} — ещё без спота. */
		public final HuntSpot spot;
		public final long earnedPerHour;
		/** Взятый квест (уровень), 0 — никакого. */
		public final int questLevel;
		public final long questUntil;
		public final boolean questReady;
		/** Сколько не хватает на профу, 0 — не копит. */
		public final long professionDue;
		/** Сидит в лавке (торговля открыта). */
		public final boolean storeOpen;
		/** Кто позвал его в пати криком (фаза RECRUIT), иначе пусто. */
		public final String recruiter;

		HunterView(Hunter hunter, Player player, long now)
		{
			this.player = player;
			phase = player.isDead() ? "DEAD" : hunter.phase.name();
			spot = hunter.spot;
			earnedPerHour = hunter.earnedSince > 0 ? (hunter.earned * 3600000L) / Math.max(600000L, now - hunter.earnedSince) : 0;
			questLevel = hunter.questLevel;
			questUntil = hunter.questUntil;
			questReady = hunter.questReady;
			professionDue = PhantomHunterOutfit.professionDue(player);
			storeOpen = hunter.storeOpen && (player.getPrivateStoreType() == PrivateStoreType.SELL);
			final Player recruiterPlayer = hunter.recruiterId != 0 ? World.getPlayer(hunter.recruiterId) : null;
			recruiter = (hunter.phase == Phase.RECRUIT) && (recruiterPlayer != null) ? recruiterPlayer.getName() : "";
		}
	}

	/** В горячем пути камеры не строим полную сводку по миру. */
	HunterView watched(Player player)
	{
		if ((player == null) || PhantomManager.getInstance().isSecret(player))
		{
			return null;
		}
		final Hunter h = _hunters.get(player.getName().toLowerCase());
		return ((h != null) && (PhantomManager.getInstance().getPhantom(h.template) == player)) ? new HunterView(h, player, System.currentTimeMillis()) : null;
	}

	String watchPlan(Player player)
	{
		final Hunter h = _hunters.get(player.getName().toLowerCase());
		if ((h == null) || (watched(player) == null))
		{
			return "";
		}
		final Choice choice = h.lastChoice;
		final String last = (choice == null) ? "" : " / " + choice.decision.name();
		final Player recruiter = h.recruiterId == 0 ? null : World.getPlayer(h.recruiterId);
		if ((recruiter != null) && PhantomBiography.hidden(recruiter.getName()))
		{
			return h.phase.name() + last;
		}
		final String plan = PhantomSpeech.en() ? h.phase.name() + (h.spot == null ? "" : " / " + h.spot.name) : stateForBrain(h.template);
		return (PhantomBiography.hiddenText(plan) ? h.phase.name() : plan) + last;
	}

	/**
	 * @return охотники, которые сейчас в мире и которых можно назвать
	 */
	public List<HunterView> views()
	{
		final long now = System.currentTimeMillis();
		final List<HunterView> result = new ArrayList<>(_hunters.size());
		for (Hunter hunter : _hunters.values())
		{
			final Player player = PhantomManager.getInstance().getPhantom(hunter.template);
			// Кого в списках не называют, того нет ни в окне, ни на доске, ни в счёте.
			if ((player != null) && !PhantomManager.getInstance().isSecret(player))
			{
				result.add(new HunterView(hunter, player, now));
			}
		}
		return result;
	}

	/**
	 * @return живых игроков в игре (считается раз в 10 с)
	 */
	public int getRealPlayers()
	{
		return _realPlayers;
	}

	public static PhantomHunterManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomHunterManager INSTANCE = new PhantomHunterManager();
	}
}
