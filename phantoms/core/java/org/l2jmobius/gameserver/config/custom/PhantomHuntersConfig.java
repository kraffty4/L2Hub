// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.config.custom;

import java.util.Arrays;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.ConfigReader;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompat;

/**
 * L2Hub: охотники-фантомы (config/Custom/PhantomHunters.ini). Сервер перечитывает файл на ходу, когда он меняется: режим и сброс прогресса ставит лаунчер L2Hub.
 */
public class PhantomHuntersConfig
{
	// File
	public static final String PHANTOM_HUNTERS_CONFIG_FILE = "./config/Custom/PhantomHunters.ini";
	private static final Logger LOGGER = Logger.getLogger(PhantomHuntersConfig.class.getName());

	// Constants
	public static String HUNTERS_MODE;
	public static int HUNTERS_MAX;
	public static boolean RESTART_HINT;
	public static int RESTART_HINT_HEAP_PERCENT;
	public static int RESTART_HINT_REPEAT_MINUTES;
	public static int HUNTER_SPAWN_TICK_MS;
	public static volatile boolean HUNTER_TICK_BUDGET;
	public static volatile boolean HUNTER_SAVE_TOGETHER;
	public static volatile boolean HUNTER_SELL_TOGETHER;
	public static volatile boolean HUNTER_TOWN_PLAN_LATER;
	public static volatile boolean HUNTER_SAVE_COMMIT_LATER;
	public static volatile boolean HUNTER_PATH_STATES;
	public static volatile boolean HUNTER_ROUTE_MEMORY;
	public static volatile boolean HUNTER_TOWN_ROADS;
	public static boolean DAILY_RHYTHM;
	public static int DAILY_RHYTHM_STRENGTH;
	public static int DAILY_RHYTHM_SHIFT;
	public static String HUNTERS_RESET;
	public static int HUNTERS_RESET_ID;
	public static String HUNTERS_SELF_TEST;
	public static int HUNTERS_SELF_TEST_ID;
	public static int HUNTERS_IDLE_TIMEOUT;
	public static int HUNTER_RESPAWN_DELAY;
	public static int HUNTER_SHOT_COUNT;
	public static int HUNTER_SHOT_BUDGET;
	public static int HUNTERS_PER_SPOT;
	public static volatile boolean HUNTER_SPOT_FLOORS;
	public static boolean HUNTER_RAID_RIVALS;
	public static int HUNTER_RAID_RIVAL_CHANCE;
	public static boolean HUNTER_RAID_WATCH;
	public static int HUNTER_RAID_WATCH_MINUTES;
	public static boolean HUNTER_RAID_TAKE_BUSY;
	public static boolean HUNTER_SPOT_DISPUTES;
	public static int HUNTER_SPOT_DISPUTE_SHARE;
	public static int HUNTER_SPOT_DISPUTE_MINUTES;
	public static boolean HUNTER_STORIES;
	public static int HUNTER_STORY_GAP_MINUTES;
	public static boolean HUNTER_LEGENDS;
	public static int HUNTER_LEGEND_RUMOR_DAYS;
	public static boolean HUNTER_HERALD;
	public static int HUNTER_HERALD_DAYS;
	public static boolean HUNTER_NEW_YEAR;
	public static int HUNTER_NEW_YEAR_CROWD;
	public static boolean HUNTER_TROUBLE_LOG;
	public static boolean HUNTER_TRADITIONS;
	public static int HUNTER_TRADITIONS_MAX;
	public static int HUNTER_TRADITION_BUDGET;
	public static volatile boolean CARAVAN_ENABLED;
	public static volatile int CARAVAN_GATHER_MINUTES;
	public static volatile int CARAVAN_MINUTES;
	public static volatile int CARAVAN_IDLE_MINUTES;
	public static volatile int CARAVAN_GUARDS;
	public static volatile int CARAVAN_AMBUSHES;
	public static volatile int CARAVAN_ROBBER_CHANCE;
	public static volatile int CARAVAN_ROBBERS;
	public static volatile int CARAVAN_GUARD_SHARE;
	public static volatile int CARAVAN_LOOT_PERCENT;
	public static volatile double CARAVAN_MOBS_PER_MINUTE;
	public static volatile long CARAVAN_CARGO_ADENA;
	public static boolean HUNTER_ABSENCES;
	public static int HUNTER_ABSENCE_CHANCE;
	public static int HUNTER_ABSENCE_DAYS_MIN;
	public static int HUNTER_ABSENCE_DAYS_MAX;
	public static int HUNTER_ABSENCE_RAGE_CHANCE;
	public static int HUNTER_WORLD_AGE_DAYS;
	public static boolean HUNTER_TWINKS;
	public static int HUNTER_TWINK_COUNT;
	public static boolean HUNTER_GIFTS;
	public static boolean HUNTER_LOOT_FIGHTS;
	public static boolean HUNTER_SCAMS;
	public static int HUNTER_MOMENT_GAP_MINUTES;
	public static boolean PETITION_ANSWER;
	public static boolean HUNTER_HARD_SPOTS;
	public static volatile boolean HUNTER_PACK_SPOTS;
	public static volatile boolean HUNTER_SPOT_LOAD;
	public static boolean HUNTER_MAGE_RETREAT;
	public static boolean HUNTER_AREA_SKILLS;
	public static boolean HUNTER_REGULARS;
	public static int HUNTER_REGULARS_SHARE;
	public static int HUNTER_REGULARS_PLACES;
	public static int HUNTER_REGULARS_CROWD;
	public static int HUNTER_REGULARS_NEAR_LIVING;
	public static int HUNTER_AMMO_COUNT;
	public static int HUNTER_POTION_COUNT;
	public static int HUNTER_TELEPORT_FEE;
	public static int HUNTER_TOWN_INTERVAL;
	public static boolean HUNTER_TOWN_STOPS;
	public static NavigableMap<Integer, Long> HUNTER_STORE_MIN_PRICES;
	public static float HUNTER_DROP_CHANCE_MULTIPLIER;
	public static NavigableMap<Integer, Long> HUNTER_PROFESSION_PRICES;
	public static boolean HUNTER_SHOP_PRICES;
	public static boolean HUNTER_QUESTS;
	public static int[] HUNTER_QUEST_LEVELS;
	public static int HUNTER_QUEST_MIN_MINUTES;
	public static int HUNTER_QUEST_MAX_MINUTES;
	public static int HUNTER_QUEST_REWARD;
	public static int HUNTER_MAX_STORES;
	public static int HUNTER_STORE_MIN_MINUTES;
	public static int HUNTER_STORE_MAX_MINUTES;
	public static boolean HUNTER_BUY_STORES;
	public static boolean HUNTER_STORE_PRICES_FOLLOW_RATES;
	public static boolean HUNTER_RECOMMENDATIONS;
	public static boolean HUNTER_ENCHANT;
	public static boolean HUNTER_ENCHANT_BUY_FROM_STORES;
	public static boolean HUNTER_ENCHANT_STOCK;
	public static boolean HUNTER_ENCHANT_RESALE;
	public static boolean HUNTER_MARKET_CHAT;
	public static volatile boolean HUNTER_MARKET_DEALS;
	public static volatile boolean HUNTER_REPUTE;
	public static volatile boolean HUNTER_SERVICES;
	public static volatile boolean HUNTER_HIRE_PLAYERS;
	public static volatile boolean HUNTER_BUY_REQUESTS;
	public static int HUNTER_BUY_REQUEST_HOURS;
	public static volatile boolean HUNTER_PLAYER_CRAFTER;
	public static volatile boolean HUNTER_MARKET_TOWNS;
	public static volatile boolean HUNTER_REAL_FARES;
	public static boolean HUNTER_WALLET;
	public static boolean HUNTER_MARKET_GEAR;
	// При несовместимой базе перечитывание ini не должно повторно включать сделки.
	private static volatile boolean townDealsAllowed = true;

	public static void disableTownDeals()
	{
		townDealsAllowed = false;
		HUNTER_AUGMENT = false;
		HUNTER_TOWN_ERRANDS = false;
	}

	public static boolean HUNTER_AUGMENT;
	public static boolean HUNTER_TOWN_ERRANDS;
	public static boolean HUNTER_TOWN_WAREHOUSE;
	public static boolean HUNTER_REGULAR_BUYERS;
	public static boolean HUNTER_SPOIL;
	public static boolean HUNTER_PETS;
	public static int HUNTER_PETS_SHARE;
	public static boolean HUNTER_BABY_PETS;
	public static boolean HUNTER_PARTY_MATCHING;
	public static boolean HUNTER_RIFT;
	public static int HUNTER_RIFT_INTERVAL;
	public static int HUNTER_RIFT_SIZE;
	public static boolean HUNTER_KAMALOKA;
	public static int HUNTER_KAMALOKA_INTERVAL;
	public static int HUNTER_KAMALOKA_SIZE;
	public static boolean HUNTER_FISHING;
	public static int HUNTER_FISHING_MAX;
	public static int HUNTER_FISHING_MINUTES;
	public static volatile boolean HUNTER_MANOR;
	public static volatile boolean HUNTER_RACES;
	public static volatile int HUNTER_HOBBIES_MAX;
	public static boolean HUNTER_CRAFT;
	public static boolean HUNTER_CRAFT_ORDERS;
	public static volatile boolean HUNTER_LEATHER_COMMAND;
	public static volatile boolean HUNTER_CRAFT_CHAIN;
	public static volatile String HUNTER_CRAFT_CHAIN_RECIPES = "";
	public static volatile int HUNTER_CRAFT_CHAIN_OVERPAY;
	public static int HUNTER_CRAFT_CHAIN_HOURS;
	public static volatile boolean HUNTER_SCARCITY;
	public static int HUNTER_CRAFT_SHARE;
	public static int HUNTER_CRAFT_FEE_PERCENT;
	public static int HUNTER_CRAFT_RECIPES;
	public static int HUNTER_CRAFT_MAX_WORKSHOPS;
	public static boolean HUNTER_SELL_OLD_GEAR;
	public static boolean HUNTER_EXCHANGE;
	public static int HUNTER_EXCHANGE_ADENA_PER_LCOIN;
	public static int HUNTER_EXCHANGE_LOTS;
	public static boolean HUNTER_RAIDS;
	public static int HUNTER_RAID_FIRST;
	public static int[] HUNTER_RAID_INTERVAL;
	public static int HUNTER_RAID_GATHER;
	public static boolean HUNTER_RAID_ADMISSION;
	/** Рейд добирает людей по ролям: танк и саппорт идут раньше прочих, чего не хватает — в крике и в .raid. */
	public static volatile boolean HUNTER_RAID_ROLES;
	public static int HUNTER_RAID_MIN;
	public static int HUNTER_RAID_MAX;
	public static int HUNTER_RAID_BOSS_LEVEL_MIN;
	public static int HUNTER_RAID_BOSS_LEVEL_MAX;
	public static float HUNTER_RAID_DAMAGE;
	public static float HUNTER_RAID_ARMOR;
	public static boolean HUNTER_EPIC_RAIDS;
	public static int HUNTER_EPIC_MIN;
	public static int HUNTER_EPIC_MAX;
	public static float HUNTER_EPIC_ARMOR;
	public static int HUNTER_EPIC_WAIT;
	public static int HUNTER_EPIC_EXHAUST;
	public static boolean HUNTER_PVP_EVENTS;
	public static int HUNTER_PVP_EVENT_MAX;
	public static int HUNTER_PVP_EVENT_CHANCE;
	public static boolean HUNTER_SEASONAL_EVENTS;
	public static boolean HUNTER_SUPER_CHAMPIONS;
	public static boolean HUNTER_SUPER_BOOST;
	public static boolean HUNTER_OLYMPIAD;
	public static int HUNTER_OLYMPIAD_LEVEL;
	public static int HUNTER_OLYMPIAD_MAX;
	public static int HUNTER_OLYMPIAD_CHANCE;
	/** Бои по классу и 3×3 (раздел 4.196). */
	public static boolean HUNTER_OLYMPIAD_CLASSED;
	public static boolean HUNTER_OLYMPIAD_TEAMS;
	/** Мечта стать героем ({@code PhantomHeroDream}) и сколько охотников её выбирает, %. */
	public static boolean HUNTER_HERO_DREAM;
	/** Мечты, замена точёных вещей на более сильные и заточка умений (раздел 4.201). */
	public static boolean HUNTER_DREAMS;
	public static volatile boolean HUNTER_BIOGRAPHY;
	public static boolean HUNTER_GEAR_UPGRADES;
	public static boolean HUNTER_SKILL_ENCHANT;
	public static int HUNTER_HERO_DREAM_SHARE;
	public static boolean HUNTER_DUELS;
	public static int HUNTER_DUEL_RIVAL_CHANCE;
	public static boolean HUNTER_FRIENDS;
	public static boolean HUNTER_TRADE;
	public static int HUNTER_CHAT_FLOW_PER_HOUR;
	public static int HUNTER_CHAT_FLOW_BRANCH_CHANCE;
	public static int HUNTER_CHAT_FLOW_ANSWER_CHANCE;
	public static boolean HUNTER_WELCOME;
	public static int HUNTER_WELCOME_MIN_AWAY;
	public static int HUNTER_WELCOME_LINES;
	public static int HUNTER_WELCOME_WHISPERS;
	public static boolean HUNTER_OFFLINE_WORLD;
	public static int HUNTER_OFFLINE_WORLD_SHARE;
	public static int HUNTER_OFFLINE_WORLD_MAX_DAYS;
	/** Темп мира, %. */
	public static volatile int HUNTER_WORLD_TEMPO;
	public static volatile boolean HUNTER_WORLD_PAUSE;
	public static boolean HUNTER_SIEGES;
	public static int HUNTER_SIEGE_ATTACKERS;
	public static int HUNTER_SIEGE_MIN_MEMBERS;
	public static int HUNTER_SIEGE_MIN_LEVEL;
	public static int HUNTER_SIEGE_REGISTER_HOURS;
	public static int HUNTER_SIEGE_GARRISON;
	public static volatile boolean HUNTER_SIEGE_ASK_LEAVE;
	/** Доска Alt+B по вкладкам клиента (docs/BOARD.md), только High Five. */
	public static volatile boolean HUNTER_BOARD_TABS;
	public static volatile boolean HORDE_ENABLED, HORDE_MILITIA;
	public static volatile int HORDE_MIN, HORDE_PER_WAVE, HORDE_GAP, HORDE_BOSS_HP, HORDE_BOSS_ATTACK, HORDE_SIEGE_HP;
	public static volatile int HORDE_REST, HORDE_LEASH, HORDE_GROWTH, HORDE_GUARD_LIMIT;
	public static volatile String HORDE_TOWNS;
	public static volatile int HORDE_INTERVAL, HORDE_COUNT, HORDE_PRICE, HORDE_DAYS, HORDE_POINTS, HORDE_WARNING, HORDE_WAVE, HORDE_SIZE;
	public static volatile boolean HUNTER_PILOT;
	/** Сколько процентов своих денег герой под ИИ может тратить; заработанное под ИИ — сверх того. */
	public static volatile int HUNTER_PILOT_SPEND = 50;
	/** Герой под ИИ разговаривает сам. */
	public static volatile boolean HUNTER_PILOT_TALK = true;
	/** Герой доводит квесты, которые взял хозяин; берёт новые. Оба — только с HunterRealQuests. */
	public static volatile boolean HUNTER_PILOT_QUESTS = true;
	public static volatile boolean HUNTER_PILOT_NEW_QUESTS;
	public static volatile boolean HUNTER_THREADS;
	public static volatile int HUNTER_THREADS_COUNT, HUNTER_THREADS_DELAY, HUNTER_THREADS_RADIUS;
	public static volatile boolean HUNTER_WATCH;
	public static volatile boolean HUNTER_WATCH_GM;
	public static volatile boolean HUNTER_FORTS;
	public static volatile boolean HUNTER_FORTS_PLAYER_OWNED;
	public static boolean HUNTER_SEVEN_SIGNS;
	public static boolean HUNTER_SEVEN_SIGNS_REPORT;
	public static boolean HUNTER_CATACOMBS;
	public static int HUNTER_SEVEN_SIGNS_LEVEL;
	public static int HUNTER_SEVEN_SIGNS_STONE_CHANCE;
	public static boolean HUNTER_CLAN_JOIN;
	public static int HUNTER_CLAN_JOIN_MAX;
	public static boolean HUNTER_CLAN_CRESTS;
	public static int HUNTER_CLAN_CREST_LEVEL;
	public static boolean HUNTER_CLAN_RECRUIT;
	public static int HUNTER_CLAN_RECRUIT_PER_MINUTE;
	public static int HUNTER_CLAN_RECRUIT_MAX;
	public static boolean HUNTER_CLAN_REPUTATION;
	public static int HUNTER_CLAN_RAID_REPUTATION_MIN;
	public static int HUNTER_CLAN_RAID_REPUTATION_MAX;
	public static int HUNTER_CLAN_REPUTATION_AWAY;
	public static boolean HUNTER_CLANS;
	public static boolean HUNTER_CLAN_RECRUIT_REPLY;
	public static volatile boolean HUNTER_CLAN_TRIALS;
	public static int HUNTER_CLAN_TRIAL_HOURS;
	public static int HUNTER_CLAN_FOUND_CHANCE;
	public static int HUNTER_CLAN_SIZE_MIN;
	public static int HUNTER_CLAN_SIZE_MAX;
	public static int HUNTER_CLAN_SHARE;
	public static boolean HUNTER_CLAN_SUB_UNITS;
	public static boolean HUNTER_CLAN_STOCK;
	public static boolean HUNTER_CLAN_HALL;
	public static int HUNTER_CLAN_HALL_SHARE;
	public static boolean HUNTER_CLAN_LEVEL_SAVING;
	public static boolean HUNTER_CLAN_INVITE_PRIORITY;
	public static boolean HUNTER_PARTY_NOBLESSE;
	public static boolean HUNTER_SUPPORT_CURES;
	public static boolean HUNTER_SUPPORT_FULL_BUFFS;
	public static boolean HUNTER_CHAT_BANK;
	public static boolean HUNTER_CHAT_BANK_MAT;
	public static int HUNTER_TICK_LOG_MINUTES;
	public static boolean HUNTER_CLAN_INVITE_PLAYERS;
	public static boolean HUNTER_CLAN_TITLES;
	public static boolean HUNTER_CLAN_RANKS;
	public static boolean HUNTER_CLAN_ALLIANCES;
	public static boolean HUNTER_CLAN_ALLY_ACCEPT;
	public static boolean HUNTER_CLAN_TOP;
	public static boolean HUNTER_CLAN_DRAMA;
	public static int HUNTER_CLAN_DRAMA_HOURS;
	public static boolean HUNTER_CLAN_WARS;
	public static int HUNTER_CLAN_WAR_GRUDGE;
	public static int HUNTER_CLAN_WAR_LEVEL;
	public static int HUNTER_CLAN_WAR_HOURS;
	public static int HUNTER_CLAN_WAR_KILLS;
	public static boolean HUNTER_CLAN_WAR_SURRENDER;
	public static int HUNTER_CLAN_WAR_TRUCE_HOURS;
	public static boolean HUNTER_CLAN_WAR_REPLY;
	public static boolean HUNTER_CLAN_WAR_WITNESS;
	public static boolean HUNTER_CLAN_WARS_PLAYER;
	public static int HUNTER_CLAN_WAR_PLAYER_ATTACKERS;
	public static volatile boolean HUNTER_CLAN_WAR_MAP;
	public static volatile boolean HUNTER_CLAN_SORTIES;
	public static int HUNTER_CLAN_SORTIE_SIZE;
	public static int HUNTER_CLAN_SORTIE_GAP;
	public static int HUNTER_CLAN_SORTIES_MAX;
	public static volatile boolean HUNTER_CLAN_WAR_PACKS;
	public static volatile boolean HUNTER_CLAN_CALL;
	public static volatile boolean HUNTER_CLAN_TEMPER;
	public static volatile boolean HUNTER_CLAN_HEIR;
	public static volatile boolean HUNTER_CLAN_MERGE;
	public static volatile boolean HUNTER_CLAN_DUELS;
	public static boolean HUNTER_LFM;
	public static boolean HUNTER_LEARNING;
	public static volatile boolean HUNTER_PLAY_STYLE;
	public static boolean HUNTER_LEARNING_SOURCE_TRUST;
	public static boolean HUNTER_LEARNING_QUESTIONS;
	public static int HUNTER_LEARNING_QUESTION_COOLDOWN;
	public static int HUNTER_LEARNING_ANSWER_WAIT;
	public static int HUNTER_LEARNING_ADVICE_DAYS;
	public static double HUNTER_LEARNING_EXP_PER_HOUR;
	public static double HUNTER_LEARNING_ADENA_PER_HOUR;
	public static boolean HUNTER_SLANG;
	public static boolean HUNTER_STRATEGY;
	public static String HUNTER_STRATEGY_WHEN;
	public static int HUNTER_STRATEGY_PER_HOUR;
	public static boolean HUNTER_MIND_EXTENDED;
	public static int HUNTER_FOCUS_MAX;
	public static int HUNTER_FOCUS_LINGER;
	public static int HUNTER_FOCUS_STRATEGY_MINUTES;
	public static boolean HUNTER_FOCUS_EVENTS;
	public static int HUNTER_FOCUS_EVENT_GAP;
	public static int HUNTER_SHARE_MINUTES;
	public static int HUNTER_TRADE_MINUTES;
	public static int HUNTER_STRATEGY_PER_MINUTE;
	public static int HUNTER_STRATEGY_RESERVE;
	public static int HUNTER_STRATEGY_SAY_CHANCE;
	public static boolean HUNTER_INITIATIVE;
	public static int HUNTER_INITIATIVE_RANGE;
	public static int HUNTER_INITIATIVE_CHANCE_KNOWN;
	public static int HUNTER_INITIATIVE_CHANCE_STRANGER;
	public static int HUNTER_INITIATIVE_HUNTER_COOLDOWN;
	public static int HUNTER_INITIATIVE_PAIR_COOLDOWN;
	public static int HUNTER_INITIATIVE_PLAYER_GAP;
	public static int HUNTER_INITIATIVE_PLAYER_PER_HOUR;
	public static int HUNTER_INITIATIVE_ANSWER_WAIT;
	public static int HUNTER_INITIATIVE_RECENT_TALK;
	public static boolean HUNTER_MOOD;
	public static int HUNTER_CHAT_QUIET;
	public static int HUNTER_CHAT_SPEAKER_GAP;
	public static int HUNTER_CHAT_TOPIC_GAP;
	public static boolean HUNTER_RELATIONS;
	public static int HUNTER_RELATION_HALF_LIFE;
	public static int HUNTER_RELATION_ENEMY;
	/** Договорённость «ещё раз вместе в пати» с живым (раздел 4.157). */
	public static volatile boolean HUNTER_PROMISES;
	/** Смена ключа даже между двумя минутными тиками прерывает встречу. */
	public static volatile int HUNTER_PROMISE_PAUSES;
	/** Шанс уговора после долгой пати, %. */
	public static int HUNTER_PROMISE_CHANCE;
	/** Охотник ждёт живого друга (раздел 4.186). */
	public static volatile boolean HUNTER_LEVEL_PACTS;
	/** Друг и тот, с кем договорились, идёт в пати и при большей разнице уровней. */
	public static volatile boolean HUNTER_FRIEND_INVITES;
	/** Встреча в назначенный час и уговоры словами (раздел 4.229). */
	public static volatile boolean HUNTER_MEETINGS;
	/** Сколько минут пешка ждёт опоздавшего. */
	public static volatile int HUNTER_MEETING_WAIT;
	/** Друзья вступаются, когда друга бьёт другой персонаж (раздел 4.229). */
	public static volatile boolean HUNTER_FRIEND_DEFENCE;
	public static volatile boolean HUNTER_LEADS_PLAYERS;
	public static volatile boolean HUNTER_SECOND_WINDOW;
	public static volatile boolean HUNTER_PACK_LEADERS;
	/** Патилидер кричит, куда идёт пачка, живой отвечает «+» ({@link org.l2jmobius.gameserver.managers.phantom.PhantomPackCall}). */
	public static volatile boolean HUNTER_PACK_CALLS;
	/** Свои места и доброе имя патилидера ({@link org.l2jmobius.gameserver.managers.phantom.PhantomPackFame}). */
	public static volatile boolean HUNTER_PACK_FAME;
	/** Пачка ходит в город вся и вместе возвращается ({@link org.l2jmobius.gameserver.managers.phantom.PhantomPackTown}). */
	public static volatile boolean HUNTER_PACK_TOWN;
	/** Врозь при замедлении — такая доля опыта, %. */
	public static int HUNTER_LEVEL_PACT_SHARE;
	/** Врозь при пределе отрыва — не больше стольких уровней впереди. */
	public static int HUNTER_LEVEL_PACT_GAP;
	/** За двумя охотниками стоит один человек (раздел 4.188). */
	public static volatile boolean HUNTER_PERSONS;
	/** Сколько таких людей. */
	public static int HUNTER_PERSON_COUNT;
	/** Настоящие герои под ИИ, .alt (раздел 4.198). */
	public static volatile boolean HUNTER_ALTS;
	/** Максимум званых героев одного хозяина. Меньший остаток в группе важнее. */
	public static volatile int HUNTER_ALTS_MAX = 8;
	/** Разрешено ли расходовать собственные заряды. */
	public static volatile boolean HUNTER_ALTS_SHOTS;
	/** Передача героя ИИ и обратно на месте. */
	public static volatile boolean HUNTER_ALTS_HANDOVER;
	/** Ссоры с поводом и примирение (PhantomQuarrels). */
	public static volatile boolean HUNTER_QUARRELS;
	/** Сколько часов спор о добыче меняет сбор пати. */
	public static int HUNTER_QUARREL_HOURS;
	/** Знакомый соперник (PhantomRivals). */
	public static volatile boolean HUNTER_RIVALS;
	/** Со скольких встреч ровесник — соперник. */
	public static int HUNTER_RIVAL_MEETINGS;
	/** Консты: постоянные пати с расписанием и местами для живых. */
	public static volatile boolean HUNTER_CONSTA;
	/** Больше стольких конст в мире не складывается. */
	public static int HUNTER_CONSTA_MAX;
	/** Мест для живых в каждой. */
	public static int HUNTER_CONSTA_LIVE_SEATS;
	/** Место держат столько пропущенных вечеров подряд. */
	public static int HUNTER_CONSTA_HOLD;
	public static int HUNTER_REVIVE_WAIT;
	/** Просьбы встреченных (раздел 4.78): «реснёшь?», «дай бафф», «продай», «подкинь на гейт». */
	public static boolean HUNTER_FAVORS;
	/** Шанс просьбы, %, × общительность охотника. */
	public static int HUNTER_FAVOR_CHANCE;
	/** Знакомый пишет шёпотом издалека (раздел 4.79). */
	public static boolean HUNTER_FAR_WHISPER;
	/** Одному игроку такое письмо не чаще, с. */
	public static int HUNTER_FAR_WHISPER_COOLDOWN;
	/** Когда кулдаун прошёл: шанс письма за минуту, %. */
	public static int HUNTER_FAR_WHISPER_CHANCE;
	/** Наставники живых новичков (раздел 4.142). */
	public static boolean HUNTER_MENTORS;
	/** С какого уровня охотник может быть наставником. */
	public static int HUNTER_MENTORS_MIN_LEVEL;
	/** До какого уровня включительно живой — новичок. */
	public static int HUNTER_MENTORS_NOVICE_LEVEL;
	/** К одному новичку не чаще, с. */
	public static int HUNTER_MENTORS_COOLDOWN;
	/** Когда кулдаун прошёл: шанс за проход (раз в 30 с), %. */
	public static int HUNTER_MENTORS_CHANCE;
	/** Звать новичка в пати: только где есть врезка опыта в Attackable (High Five). */
	public static boolean HUNTER_MENTORS_PARTY;
	/** Сколько минут наставник ходит в пати новичка: от и до. */
	public static int HUNTER_MENTORS_PARTY_MIN;
	public static int HUNTER_MENTORS_PARTY_MAX;
	/** Отказал в пати — столько часов наставники к нему не подходят. */
	public static int HUNTER_MENTORS_REFUSAL_HOURS;
	/** Старожилы, раздел 4.52: новый охотник со стартовым уровнем рождается сразу им. Выключено — с 1-го, уже живущих не трогает. */
	public static boolean HUNTER_VETERANS;
	/** Жизненный цикл, раздел 4.151: тип игрока, потолок уровня, уход насовсем и новички на освободившиеся места. */
	public static boolean HUNTER_LIFECYCLE;
	/** Жизненный цикл только в журнале: мир не меняется. */
	public static boolean HUNTER_LIFECYCLE_SHADOW;
	/** Новичков и уходов в день в среднем (± 1). */
	public static int HUNTER_LIFECYCLE_NEW_PER_DAY;
	/** Новичков и уходов в день — не больше. */
	public static int HUNTER_LIFECYCLE_MAX_NEW_PER_DAY;
	/** Мастерство по связкам классов, раздел 4.153: ветеран жмёт атаки по связке своего класса, новичок — хуже. */
	public static boolean HUNTER_CLASS_COMBOS;
	/** Пешка дерётся, лечится и отдыхает по карточке своего класса (раздел 4.251, {@code PhantomClassCards}). */
	public static boolean HUNTER_CLASS_CARDS;
	/** С проклятым оружием сам нападает на живых игроков и охотников рядом, раздел 4.114. */
	public static boolean HUNTER_CURSED_ATTACKS;
	/** Правки боя из вклада пользователя, раздел 4.119. */
	public static boolean HUNTER_COMBAT_FIXES;
	/** Охотник в пати живого живёт, как на кач: тактика в бою, городские дела в городе (раздел 4.146). */
	public static boolean HUNTER_PARTY_LIFE;
	/** Бой Олимпиады сопровождающего Эпилога: защиты, контроль, самолечение и снятие (раздел 4.149); точка — PhantomCompat.olympiadSkills. */
	public static boolean HUNTER_OLYMPIAD_SKILLS;
	/** Первая профа квестом (раздел 4.152). */
	public static boolean HUNTER_PROFESSION_QUESTS;
	public static boolean HUNTER_GUILD_TRIAL;
	public static boolean HUNTER_QUEST_TOGETHER;
	public static boolean HUNTER_REAL_QUESTS;
	public static boolean HUNTER_PET_QUESTS;
	/** Какие ступени профы квестом: 1 — первая, 2 — вторая. */
	public static java.util.Set<Integer> HUNTER_PROFESSION_QUEST_TIERS = java.util.Set.of(1);
	/** Жесты охотников (раздел 4.80). */
	public static boolean HUNTER_GESTURES;
	/** Стоит в городе без дела: раз в столько секунд, × 0,5–1,5, бросок на жест. */
	public static int HUNTER_GESTURE_IDLE_COOLDOWN;
	/** Шанс жеста при броске, %, × общительность охотника. */
	public static int HUNTER_GESTURE_IDLE_CHANCE;
	public static boolean HUNTER_NEIGHBORS;
	public static boolean HUNTER_BANTER;
	public static int HUNTER_BANTER_CHANCE;
	public static int HUNTER_BANTER_COOLDOWN;
	public static boolean HUNTER_PARTIES;
	public static boolean HUNTER_FAR_LIFE;
	public static int HUNTER_FAR_LIFE_LOG_MINUTES;
	public static int HUNTER_PARTY_MAX;
	public static int HUNTER_PARTY_CHANCE;
	public static int HUNTER_PARTY_CHANCE_FRIEND;
	public static int HUNTER_PARTY_CHANCE_HEALER;
	/** Саппорт без пати сам просится к живому. */
	public static volatile boolean HUNTER_SUPPORT_CALLS;
	public static int[] HUNTER_PARTY_MINUTES;
	public static boolean HUNTER_BRAWLS;
	public static int HUNTER_BRAWL_GRUDGE;
	public static int HUNTER_BRAWL_CHANCE;
	public static int HUNTER_BRAWL_COOLDOWN;
	public static int HUNTER_BRAWL_LEVEL_GAP;
	public static boolean HUNTER_BRAWL_WITNESS;
	public static boolean HUNTER_BOUNTIES;
	public static int HUNTER_BOUNTY_DAYS;
	public static int HUNTER_BOUNTY_SHARE;
	public static volatile boolean HUNTER_REVENGE = true;
	public static volatile int HUNTER_PK_SHARE;
	public static volatile int HUNTER_PK_MAX;
	public static volatile int HUNTER_PK_GAP_HOURS;
	public static volatile int HUNTER_PK_VICTIM_LEVEL;
	public static volatile boolean HUNTER_PK_PLAYERS;
	public static volatile boolean HUNTER_PK_OUTCRY;
	public static int HUNTER_CONTEST_RUDE_CHANCE;

	private static volatile Runnable _warMapChange;

	/** Подписка после запуска фантомов и при смене ключа без перезапуска. */
	public static void onWarMapChange(Runnable change)
	{
		_warMapChange = change;
		change.run();
	}

	public static void load()
	{
		final ConfigReader config = new ConfigReader(PHANTOM_HUNTERS_CONFIG_FILE);
		HUNTERS_MODE = config.getString("HuntersMode", "ALWAYS").strip().toUpperCase();
		HUNTERS_MAX = Math.max(0, config.getInt("HuntersMax", 0));
		RESTART_HINT = config.getBoolean("RestartHint", false);
		RESTART_HINT_HEAP_PERCENT = Math.max(1, Math.min(100, config.getInt("RestartHintHeapPercent", 85)));
		RESTART_HINT_REPEAT_MINUTES = Math.max(1, config.getInt("RestartHintRepeatMinutes", 60));
		HUNTER_SPAWN_TICK_MS = Math.max(0, config.getInt("HunterSpawnTickMs", 0));
		HUNTER_TICK_BUDGET = config.getBoolean("HunterTickBudget", false);
		HUNTER_SAVE_TOGETHER = config.getBoolean("HunterSaveTogether", false);
		HUNTER_SELL_TOGETHER = config.getBoolean("HunterSellTogether", false);
		HUNTER_TOWN_PLAN_LATER = config.getBoolean("HunterTownPlanLater", false);
		HUNTER_SAVE_COMMIT_LATER = config.getBoolean("HunterSaveCommitLater", false);
		HUNTER_PATH_STATES = config.getBoolean("HunterPathStates", false);
		HUNTER_ROUTE_MEMORY = config.getBoolean("HunterRouteMemory", false);
		HUNTER_TOWN_ROADS = config.getBoolean("HunterTownRoads", false);
		DAILY_RHYTHM = config.getBoolean("DailyRhythm", false);
		DAILY_RHYTHM_STRENGTH = Math.max(0, Math.min(100, config.getInt("DailyRhythmStrength", 70)));
		DAILY_RHYTHM_SHIFT = Math.max(-12, Math.min(12, config.getInt("DailyRhythmShift", 0)));
		HUNTERS_RESET = config.getString("HuntersReset", "").strip();
		HUNTERS_RESET_ID = config.getInt("HuntersResetId", 0);
		HUNTERS_SELF_TEST = config.getString("HuntersSelfTest", "").strip();
		HUNTERS_SELF_TEST_ID = config.getInt("HuntersSelfTestId", 0);
		HUNTERS_IDLE_TIMEOUT = config.getInt("HuntersIdleTimeout", 300);
		HUNTER_RESPAWN_DELAY = config.getInt("HunterRespawnDelay", 20);
		HUNTER_SHOT_COUNT = config.getInt("HunterShotCount", 2000);
		HUNTER_SHOT_BUDGET = Math.max(0, Math.min(100, config.getInt("HunterShotBudget", 30)));
		HUNTER_RAID_RIVALS = config.getBoolean("HunterRaidRivals", false);
		HUNTER_RAID_RIVAL_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterRaidRivalChance", 35)));
		HUNTER_RAID_WATCH = config.getBoolean("HunterRaidWatch", false);
		HUNTER_RAID_WATCH_MINUTES = Math.max(3, config.getInt("HunterRaidWatchMinutes", 10));
		HUNTER_RAID_TAKE_BUSY = config.getBoolean("HunterRaidTakeBusy", true);
		HUNTER_SPOT_DISPUTES = config.getBoolean("HunterSpotDisputes", true);
		HUNTER_SPOT_DISPUTE_SHARE = Math.max(0, Math.min(100, config.getInt("HunterSpotDisputeShare", 25)));
		HUNTER_SPOT_DISPUTE_MINUTES = Math.max(1, config.getInt("HunterSpotDisputeMinutes", 30));
		HUNTER_STORIES = config.getBoolean("HunterStories", false);
		HUNTER_STORY_GAP_MINUTES = Math.max(0, config.getInt("HunterStoryGapMinutes", 30));
		HUNTER_LEGENDS = config.getBoolean("HunterLegends", false);
		HUNTER_LEGEND_RUMOR_DAYS = Math.max(1, Math.min(60, config.getInt("HunterLegendRumorDays", 7)));
		HUNTER_HERALD = config.getBoolean("HunterHerald", false);
		HUNTER_HERALD_DAYS = Math.max(7, Math.min(3650, config.getInt("HunterHeraldDays", 365)));
		HUNTER_NEW_YEAR = config.getBoolean("HunterNewYear", true);
		HUNTER_NEW_YEAR_CROWD = Math.max(10, Math.min(1000, config.getInt("HunterNewYearCrowd", 200)));
		HUNTER_TROUBLE_LOG = config.getBoolean("HunterTroubleLog", true);
		HUNTER_TRADITIONS = config.getBoolean("HunterTraditions", false);
		HUNTER_TRADITIONS_MAX = Math.max(1, Math.min(20, config.getInt("HunterTraditionsMax", 4)));
		HUNTER_TRADITION_BUDGET = Math.max(1, Math.min(25, config.getInt("HunterTraditionBudget", 5)));
		CARAVAN_ENABLED = config.getBoolean("CaravanEnabled", false);
		CARAVAN_GATHER_MINUTES = Math.max(3, Math.min(60, config.getInt("CaravanGatherMinutes", 10)));
		CARAVAN_MINUTES = Math.max(30, Math.min(10080, config.getInt("CaravanMinutes", 180)));
		CARAVAN_IDLE_MINUTES = Math.max(60, Math.min(10080, config.getInt("CaravanIdleMinutes", 720)));
		CARAVAN_GUARDS = Math.max(2, Math.min(8, config.getInt("CaravanGuards", 5)));
		CARAVAN_AMBUSHES = Math.max(0, Math.min(6, config.getInt("CaravanAmbushes", 3)));
		CARAVAN_ROBBER_CHANCE = Math.max(0, Math.min(100, config.getInt("CaravanRobberChance", 30)));
		CARAVAN_ROBBERS = Math.max(1, Math.min(8, config.getInt("CaravanRobbers", 4)));
		CARAVAN_GUARD_SHARE = Math.max(0, Math.min(90, config.getInt("CaravanGuardShare", 40)));
		CARAVAN_LOOT_PERCENT = Math.max(0, Math.min(100, config.getInt("CaravanLootPercent", 50)));
		CARAVAN_MOBS_PER_MINUTE = Math.max(0, Math.min(10, config.getDouble("CaravanMobsPerMinute", 2)));
		CARAVAN_CARGO_ADENA = Math.max(10000, Math.min(1000000000, config.getLong("CaravanCargoAdena", 3000000)));
		HUNTER_ABSENCES = config.getBoolean("HunterAbsences", false);
		HUNTER_ABSENCE_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterAbsenceChance", 35)));
		HUNTER_ABSENCE_DAYS_MIN = Math.max(1, Math.min(28, config.getInt("HunterAbsenceDaysMin", 3)));
		HUNTER_ABSENCE_DAYS_MAX = Math.max(HUNTER_ABSENCE_DAYS_MIN, Math.min(28, config.getInt("HunterAbsenceDaysMax", 10)));
		HUNTER_ABSENCE_RAGE_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterAbsenceRageChance", 25)));
		HUNTER_WORLD_AGE_DAYS = Math.max(0, config.getInt("HunterWorldAgeDays", 0));
		HUNTER_TWINKS = config.getBoolean("HunterTwinks", false);
		HUNTER_TWINK_COUNT = Math.max(0, config.getInt("HunterTwinkCount", 8));
		HUNTER_GIFTS = config.getBoolean("HunterGifts", false);
		HUNTER_LOOT_FIGHTS = config.getBoolean("HunterLootFights", false);
		HUNTER_SCAMS = config.getBoolean("HunterScams", false);
		HUNTER_MOMENT_GAP_MINUTES = Math.max(1, config.getInt("HunterMomentGapMinutes", 30));
		PETITION_ANSWER = config.getBoolean("PetitionAnswer", false);
		HUNTER_HARD_SPOTS = config.getBoolean("HunterHardSpots", false);
		HUNTER_PACK_SPOTS = config.getBoolean("HunterPackSpots", false);
		HUNTER_SPOT_LOAD = config.getBoolean("HunterSpotLoad", false);
		HUNTER_MAGE_RETREAT = config.getBoolean("HunterMageRetreat", false);
		HUNTER_AREA_SKILLS = config.getBoolean("HunterAreaSkills", false);
		HUNTER_REGULARS = config.getBoolean("HunterRegulars", false);
		HUNTER_REGULARS_SHARE = Math.max(0, Math.min(100, config.getInt("HunterRegularsShare", 70)));
		HUNTER_REGULARS_PLACES = Math.max(1, config.getInt("HunterRegularsPlaces", 2));
		HUNTER_REGULARS_CROWD = Math.max(1, config.getInt("HunterRegularsCrowd", 5));
		HUNTER_REGULARS_NEAR_LIVING = Math.max(0, config.getInt("HunterRegularsNearLiving", 3));
		HUNTERS_PER_SPOT = config.getInt("HuntersPerSpot", 2);
		HUNTER_SPOT_FLOORS = config.getBoolean("HunterSpotFloors", false);
		HUNTER_AMMO_COUNT = config.getInt("HunterAmmoCount", 3000);
		HUNTER_POTION_COUNT = config.getInt("HunterPotionCount", 30);
		HUNTER_TELEPORT_FEE = config.getInt("HunterTeleportFee", 15000);
		HUNTER_TOWN_INTERVAL = config.getInt("HunterTownInterval", 120);
		HUNTER_TOWN_STOPS = config.getBoolean("HunterTownStops", false);
		HUNTER_STORE_MIN_PRICES = levelMap(config.getString("HunterStoreMinPrices", "1:2000;20:5000;40:20000;52:50000;61:100000;76:300000"));
		HUNTER_DROP_CHANCE_MULTIPLIER = Math.max(0, config.getFloat("HunterDropChanceMultiplier", 2));
		HUNTER_PROFESSION_PRICES = levelMap(config.getString("HunterProfessionPrices", "20:50000;40:1000000;76:10000000"));
		HUNTER_SHOP_PRICES = config.getBoolean("HunterShopPrices", false);
		HUNTER_QUESTS = config.getBoolean("HunterQuests", true);
		HUNTER_QUEST_LEVELS = levels(config.getString("HunterQuestLevels", "6,10,14,17,20,23,26,30,34,38,42,46,50,55,60,65,70,75,80"));
		final int[] minutes = levels(config.getString("HunterQuestMinutes", "15,25"));
		HUNTER_QUEST_MIN_MINUTES = minutes.length > 0 ? Math.max(1, minutes[0]) : 15;
		HUNTER_QUEST_MAX_MINUTES = Math.max(HUNTER_QUEST_MIN_MINUTES, minutes.length > 1 ? minutes[1] : HUNTER_QUEST_MIN_MINUTES);
		HUNTER_QUEST_REWARD = Math.max(0, config.getInt("HunterQuestReward", 40));
		HUNTER_MAX_STORES = config.getInt("HunterMaxStores", 4);
		HUNTER_STORE_MIN_MINUTES = config.getInt("HunterStoreMinMinutes", 20);
		HUNTER_STORE_MAX_MINUTES = Math.max(HUNTER_STORE_MIN_MINUTES, config.getInt("HunterStoreMaxMinutes", 40));
		HUNTER_BUY_STORES = config.getBoolean("HunterBuyStores", true);
		HUNTER_STORE_PRICES_FOLLOW_RATES = config.getBoolean("HunterStorePricesFollowRates", true);
		HUNTER_RECOMMENDATIONS = config.getBoolean("HunterRecommendations", true);
		HUNTER_ENCHANT = config.getBoolean("HunterEnchant", true);
		HUNTER_ENCHANT_BUY_FROM_STORES = config.getBoolean("HunterEnchantBuyFromStores", false);
		HUNTER_ENCHANT_STOCK = config.getBoolean("HunterEnchantStock", false);
		HUNTER_ENCHANT_RESALE = config.getBoolean("HunterEnchantResale", false);
		HUNTER_MARKET_CHAT = config.getBoolean("HunterMarketChat", false);
		HUNTER_MARKET_DEALS = config.getBoolean("HunterMarketDeals", false);
		HUNTER_REPUTE = config.getBoolean("HunterRepute", false);
		HUNTER_SERVICES = config.getBoolean("HunterServices", false);
		HUNTER_HIRE_PLAYERS = config.getBoolean("HunterHirePlayers", false);
		HUNTER_BUY_REQUESTS = config.getBoolean("HunterBuyRequests", false);
		HUNTER_BUY_REQUEST_HOURS = Math.max(1, Math.min(168, config.getInt("HunterBuyRequestHours", 48)));
		HUNTER_PLAYER_CRAFTER = config.getBoolean("HunterPlayerCrafter", false);
		HUNTER_MARKET_TOWNS = config.getBoolean("HunterMarketTowns", false);
		HUNTER_REAL_FARES = config.getBoolean("HunterRealFares", false);
		HUNTER_WALLET = config.getBoolean("HunterWallet", false);
		HUNTER_MARKET_GEAR = config.getBoolean("HunterMarketGear", false);
		HUNTER_AUGMENT = townDealsAllowed && org.l2jmobius.gameserver.managers.phantom.PhantomCompat.MARKET_GEAR && config.getBoolean("HunterAugment", false);
		HUNTER_TOWN_ERRANDS = townDealsAllowed && config.getBoolean("HunterTownErrands", false);
		HUNTER_TOWN_WAREHOUSE = config.getBoolean("HunterTownWarehouse", false);
		HUNTER_REGULAR_BUYERS = config.getBoolean("HunterRegularBuyers", false);
		HUNTER_SPOIL = config.getBoolean("HunterSpoil", false);
		HUNTER_PETS = config.getBoolean("HunterPets", false);
		HUNTER_BABY_PETS = config.getBoolean("HunterBabyPets", false);
		HUNTER_PETS_SHARE = Math.max(0, Math.min(100, config.getInt("HunterPetsShare", 25)));
		HUNTER_PARTY_MATCHING = config.getBoolean("HunterPartyMatching", false);
		HUNTER_RIFT = config.getBoolean("HunterRift", false);
		HUNTER_RIFT_INTERVAL = Math.max(5, config.getInt("HunterRiftInterval", 40));
		HUNTER_RIFT_SIZE = Math.max(2, Math.min(9, config.getInt("HunterRiftSize", 4)));
		HUNTER_KAMALOKA = config.getBoolean("HunterKamaloka", false);
		HUNTER_KAMALOKA_INTERVAL = Math.max(5, config.getInt("HunterKamalokaInterval", 30));
		HUNTER_KAMALOKA_SIZE = Math.max(2, Math.min(6, config.getInt("HunterKamalokaSize", 4)));
		HUNTER_FISHING = config.getBoolean("HunterFishing", false);
		HUNTER_MANOR = config.getBoolean("HunterManor", false);
		HUNTER_RACES = config.getBoolean("HunterRaces", false);
		HUNTER_HOBBIES_MAX = Math.clamp(config.getInt("HunterHobbiesMax", 3), 1, 20);
		HUNTER_FISHING_MAX = Math.max(1, Math.min(20, config.getInt("HunterFishingMax", 3)));
		HUNTER_FISHING_MINUTES = Math.max(10, Math.min(180, config.getInt("HunterFishingMinutes", 40)));
		HUNTER_CRAFT = config.getBoolean("HunterCraft", false);
		HUNTER_CRAFT_ORDERS = config.getBoolean("HunterCraftOrders", false);
		HUNTER_LEATHER_COMMAND = config.getBoolean("HunterLeatherCommand", false);
		HUNTER_CRAFT_CHAIN = config.getBoolean("HunterCraftChain", false);
		HUNTER_CRAFT_CHAIN_RECIPES = config.getString("HunterCraftChainRecipes", "384,532:162750:2405");
		HUNTER_CRAFT_CHAIN_OVERPAY = Math.max(0, Math.min(100, config.getInt("HunterCraftChainOverpay", 10)));
		HUNTER_CRAFT_CHAIN_HOURS = Math.max(1, Math.min(168, config.getInt("HunterCraftChainHours", 12)));
		HUNTER_SCARCITY = config.getBoolean("HunterScarcity", false);
		HUNTER_CRAFT_SHARE = Math.max(0, Math.min(100, config.getInt("HunterCraftShare", 70)));
		HUNTER_CRAFT_FEE_PERCENT = Math.max(0, config.getInt("HunterCraftFeePercent", 5));
		HUNTER_CRAFT_RECIPES = Math.max(1, config.getInt("HunterCraftRecipes", 10));
		HUNTER_CRAFT_MAX_WORKSHOPS = Math.max(0, config.getInt("HunterCraftMaxWorkshops", 2));
		HUNTER_SELL_OLD_GEAR = config.getBoolean("HunterSellOldGear", true);
		HUNTER_EXCHANGE = config.getBoolean("HunterExchange", true);
		HUNTER_EXCHANGE_ADENA_PER_LCOIN = Math.max(1, config.getInt("HunterExchangeAdenaPerLCoin", 50000));
		HUNTER_EXCHANGE_LOTS = Math.max(0, config.getInt("HunterExchangeLots", 3));
		HUNTER_RAIDS = config.getBoolean("HunterRaids", true);
		HUNTER_RAID_FIRST = Math.max(1, config.getInt("HunterRaidFirst", 30));
		HUNTER_RAID_INTERVAL = levels(config.getString("HunterRaidInterval", "60,120"));
		HUNTER_RAID_GATHER = Math.max(1, config.getInt("HunterRaidGather", 4));
		HUNTER_RAID_ADMISSION = config.getBoolean("HunterRaidAdmission", false);
		HUNTER_RAID_ROLES = config.getBoolean("HunterRaidRoles", false);
		final int partyCapacity = PhantomCompat.partyMax();
		// В рейде оставляем одно место живому игроку.
		final int raidCapacity = partyCapacity - 1;
		final int[] raidSize = levels(config.getString("HunterRaidSize", "3,5"));
		HUNTER_RAID_MIN = Math.max(2, raidSize.length > 0 ? raidSize[0] : 3);
		HUNTER_RAID_MAX = PhantomCompat.usesStrictRaidMinimum() ? Math.min(raidCapacity, Math.max(HUNTER_RAID_MIN, raidSize.length > 1 ? raidSize[1] : 5)) : Math.max(HUNTER_RAID_MIN, Math.min(9, raidSize.length > 1 ? raidSize[1] : 5));
		final String[] bossLevel = config.getString("HunterRaidBossLevel", "-8,-4").split(",");
		HUNTER_RAID_BOSS_LEVEL_MIN = signed(bossLevel, 0, -8);
		HUNTER_RAID_BOSS_LEVEL_MAX = Math.max(HUNTER_RAID_BOSS_LEVEL_MIN, signed(bossLevel, 1, -4));
		HUNTER_RAID_DAMAGE = Math.max(1, config.getFloat("HunterRaidDamage", 4));
		HUNTER_RAID_ARMOR = Math.max(1, config.getFloat("HunterRaidArmor", 5));
		HUNTER_EPIC_RAIDS = config.getBoolean("HunterEpicRaids", true);
		final int[] epicSize = levels(config.getString("HunterEpicSize", "5,9"));
		HUNTER_EPIC_MIN = Math.max(2, epicSize.length > 0 ? epicSize[0] : 5);
		HUNTER_EPIC_MAX = PhantomCompat.usesStrictRaidMinimum() ? Math.min(raidCapacity, Math.max(HUNTER_EPIC_MIN, epicSize.length > 1 ? epicSize[1] : 9)) : Math.max(HUNTER_EPIC_MIN, Math.min(9, epicSize.length > 1 ? epicSize[1] : 9));
		if (HUNTER_RAIDS && (HUNTER_RAID_MIN > HUNTER_RAID_MAX))
		{
			LOGGER.warning("Рейды охотников на РБ не собираются. Минимум HunterRaidSize = " + HUNTER_RAID_MIN + ", с местом для живого игрока помещается " + raidCapacity + ".");
		}
		if (HUNTER_RAIDS && HUNTER_EPIC_RAIDS && (HUNTER_EPIC_MIN > HUNTER_EPIC_MAX))
		{
			LOGGER.warning("Рейды охотников на эпиков не собираются. Минимум HunterEpicSize = " + HUNTER_EPIC_MIN + ", с местом для живого игрока помещается " + raidCapacity + ".");
		}
		HUNTER_EPIC_ARMOR = Math.max(1, config.getFloat("HunterEpicArmor", 5));
		HUNTER_EPIC_WAIT = Math.max(1, config.getInt("HunterEpicWait", 10));
		HUNTER_EPIC_EXHAUST = Math.max(0, config.getInt("HunterEpicExhaust", 30));
		HUNTER_PVP_EVENTS = config.getBoolean("HunterPvpEvents", true);
		HUNTER_PVP_EVENT_MAX = Math.max(0, config.getInt("HunterPvpEventMax", 12));
		HUNTER_PVP_EVENT_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterPvpEventChance", 30)));
		HUNTER_SEASONAL_EVENTS = config.getBoolean("HunterSeasonalEvents", true);
		HUNTER_SUPER_CHAMPIONS = config.getBoolean("HunterSuperChampions", true);
		HUNTER_SUPER_BOOST = config.getBoolean("HunterSuperChampionBoost", false);
		HUNTER_OLYMPIAD = config.getBoolean("HunterOlympiad", true);
		HUNTER_OLYMPIAD_LEVEL = Math.max(1, config.getInt("HunterOlympiadLevel", 76));
		HUNTER_OLYMPIAD_MAX = Math.max(0, config.getInt("HunterOlympiadMax", 10));
		HUNTER_OLYMPIAD_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterOlympiadChance", 30)));
		HUNTER_OLYMPIAD_CLASSED = config.getBoolean("HunterOlympiadClassed", false);
		HUNTER_OLYMPIAD_TEAMS = config.getBoolean("HunterOlympiadTeams", false);
		HUNTER_HERO_DREAM_SHARE = Math.max(0, Math.min(100, config.getInt("HunterHeroDreamShare", 15)));
		HUNTER_HERO_DREAM = config.getBoolean("HunterHeroDream", false);
		HUNTER_DREAMS = config.getBoolean("HunterDreams", false);
		HUNTER_BIOGRAPHY = config.getBoolean("HunterBiography", false);
		HUNTER_GEAR_UPGRADES = config.getBoolean("HunterGearUpgrades", false);
		HUNTER_SKILL_ENCHANT = config.getBoolean("HunterSkillEnchant", false);
		HUNTER_DUELS = config.getBoolean("HunterDuels", true);
		HUNTER_DUEL_RIVAL_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterDuelRivalChance", 5)));
		HUNTER_FRIENDS = config.getBoolean("HunterFriends", true);
		HUNTER_TRADE = config.getBoolean("HunterTrade", true);
		HUNTER_CHAT_FLOW_PER_HOUR = config.getInt("HunterChatFlowPerHour", 60);
		HUNTER_CHAT_FLOW_BRANCH_CHANCE = config.getInt("HunterChatFlowBranchChance", 15);
		HUNTER_CHAT_FLOW_ANSWER_CHANCE = config.getInt("HunterChatFlowAnswerChance", 35);
		HUNTER_WELCOME = config.getBoolean("HunterWelcome", true);
		HUNTER_WELCOME_MIN_AWAY = config.getInt("HunterWelcomeMinAway", 60);
		HUNTER_WELCOME_LINES = config.getInt("HunterWelcomeLines", 4);
		HUNTER_WELCOME_WHISPERS = config.getInt("HunterWelcomeWhispers", 2);
		HUNTER_OFFLINE_WORLD = config.getBoolean("HunterOfflineWorld", true);
		HUNTER_OFFLINE_WORLD_SHARE = config.getInt("HunterOfflineWorldShare", 10);
		HUNTER_OFFLINE_WORLD_MAX_DAYS = config.getInt("HunterOfflineWorldMaxDays", 14);
		HUNTER_WORLD_TEMPO = Math.max(1, Math.min(1000, config.getInt("HunterWorldTempo", 100)));
		HUNTER_WORLD_PAUSE = config.getBoolean("HunterWorldPause", false);
		HUNTER_SIEGES = config.getBoolean("HunterSieges", true);
		HUNTER_SIEGE_ATTACKERS = config.getInt("HunterSiegeAttackers", 2);
		HUNTER_SIEGE_MIN_MEMBERS = config.getInt("HunterSiegeMinMembers", 8);
		HUNTER_SIEGE_MIN_LEVEL = config.getInt("HunterSiegeMinLevel", 60);
		HUNTER_SIEGE_REGISTER_HOURS = config.getInt("HunterSiegeRegisterHours", 168);
		HUNTER_SIEGE_GARRISON = Math.max(0, Math.min(100, config.getInt("HunterSiegeGarrison", 15)));
		HUNTER_SIEGE_ASK_LEAVE = config.getBoolean("HunterSiegeAskLeave", false);
		HUNTER_BOARD_TABS = config.getBoolean("HunterBoardTabs", false);
		HORDE_TOWNS = config.getString("HordeTowns", "dion");
		HORDE_INTERVAL = Math.clamp(config.getInt("HordeIntervalMinutes", 360), 1, 43200);
		HORDE_COUNT = Math.clamp(config.getInt("HordeCount", 60), 3, 60);
		HORDE_MIN = Math.clamp(config.getInt("HordeMin", 24), 3, HORDE_COUNT);
		HORDE_PER_WAVE = Math.clamp(config.getInt("HordePerWave", 6), 1, 60);
		HORDE_GAP = Math.clamp(config.getInt("HordeLevelGap", 5), 1, 20);
		HORDE_BOSS_HP = Math.clamp(config.getInt("HordeWarlordHp", 8), 1, 50);
		HORDE_BOSS_ATTACK = Math.clamp(config.getInt("HordeWarlordAttack", 2), 1, 10);
		HORDE_SIEGE_HP = Math.clamp(config.getInt("HordeSiegeHp", 3), 1, 20);
		HORDE_REST = Math.clamp(config.getInt("HordeRestSeconds", 180), 1, 7200);
		HORDE_LEASH = Math.clamp(config.getInt("HordeLeash", 2400), 500, 12000);
		HORDE_GROWTH = Math.clamp(config.getInt("HordeWaveGrowth", 2), 1, 10);
		HORDE_GUARD_LIMIT = Math.clamp(config.getInt("HordeGuardLimit", 24), 1, 60);
		HORDE_MILITIA = config.getBoolean("HordeMilitia", false);
		HORDE_PRICE = Math.max(1, config.getInt("HordeGuardPrice", 10000));
		HORDE_DAYS = Math.clamp(config.getInt("HordeDays", 0), 0, 365);
		HORDE_POINTS = Math.clamp(config.getInt("HordeRoadPoints", 12), 3, 30);
		HORDE_WARNING = Math.clamp(config.getInt("HordeWarningSeconds", 120), 5, 3600);
		HORDE_WAVE = Math.clamp(config.getInt("HordeWaveSeconds", 90), 10, 1800);
		HORDE_SIZE = Math.clamp(config.getInt("HordeWaveSize", 5), 1, 20);
		HORDE_ENABLED = config.getBoolean("HordeEnabled", false);
		HUNTER_PILOT = config.getBoolean("HunterPilot", false);
		HUNTER_PILOT_SPEND = Math.clamp(config.getInt("HunterPilotSpend", 50), 0, 100);
		HUNTER_PILOT_TALK = config.getBoolean("HunterPilotTalk", true);
		HUNTER_PILOT_QUESTS = config.getBoolean("HunterPilotQuests", true);
		HUNTER_PILOT_NEW_QUESTS = config.getBoolean("HunterPilotNewQuests", false);
		HUNTER_THREADS_COUNT = Math.clamp(config.getInt("HunterThreadsCount", 6), 1, 12);
		HUNTER_THREADS_DELAY = Math.clamp(config.getInt("HunterThreadsDelayMs", 2400), 1500, 10000);
		HUNTER_THREADS_RADIUS = Math.clamp(config.getInt("HunterThreadsRadius", 1200), 150, 1500);
		HUNTER_THREADS = config.getBoolean("HunterThreads", false);
		HUNTER_WATCH = config.getBoolean("HunterWatch", false);
		HUNTER_WATCH_GM = config.getBoolean("HunterWatchGmOnly", true);
		HUNTER_FORTS = config.getBoolean("HunterForts", false);
		HUNTER_FORTS_PLAYER_OWNED = config.getBoolean("HunterFortsPlayerOwned", false);
		HUNTER_SEVEN_SIGNS = config.getBoolean("HunterSevenSigns", true);
		HUNTER_SEVEN_SIGNS_REPORT = config.getBoolean("HunterSevenSignsReport", false);
		HUNTER_CATACOMBS = config.getBoolean("HunterCatacombs", false);
		HUNTER_SEVEN_SIGNS_LEVEL = Math.max(1, config.getInt("HunterSevenSignsLevel", 20));
		HUNTER_SEVEN_SIGNS_STONE_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterSevenSignsStoneChance", 5)));
		HUNTER_CLAN_JOIN = config.getBoolean("HunterClanJoin", true);
		HUNTER_CLAN_JOIN_MAX = Math.max(0, config.getInt("HunterClanJoinMax", 0));
		HUNTER_CLAN_CRESTS = config.getBoolean("HunterClanCrests", false);
		HUNTER_CLAN_CREST_LEVEL = Math.max(1, config.getInt("HunterClanCrestLevel", 3));
		HUNTER_CLAN_RECRUIT = config.getBoolean("HunterClanRecruit", false);
		HUNTER_CLAN_RECRUIT_PER_MINUTE = Math.max(1, config.getInt("HunterClanRecruitPerMinute", 3));
		HUNTER_CLAN_RECRUIT_MAX = Math.max(1, config.getInt("HunterClanRecruitMax", 10));
		HUNTER_CLAN_REPUTATION = config.getBoolean("HunterClanReputation", true);
		final int[] clanReputation = levels(config.getString("HunterClanRaidReputation", "100,300"));
		HUNTER_CLAN_RAID_REPUTATION_MIN = clanReputation.length > 0 ? clanReputation[0] : 100;
		HUNTER_CLAN_RAID_REPUTATION_MAX = clanReputation.length > 1 ? clanReputation[1] : HUNTER_CLAN_RAID_REPUTATION_MIN;
		HUNTER_CLAN_REPUTATION_AWAY = Math.max(0, Math.min(100, config.getInt("HunterClanReputationAway", 50)));
		HUNTER_CLANS = config.getBoolean("HunterClans", true);
		HUNTER_CLAN_RECRUIT_REPLY = config.getBoolean("HunterClanRecruitReply", false);
		HUNTER_CLAN_TRIALS = config.getBoolean("HunterClanTrials", false);
		HUNTER_CLAN_TRIAL_HOURS = Math.max(1, Math.min(168, config.getInt("HunterClanTrialHours", 6)));
		HUNTER_CLAN_FOUND_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterClanFoundChance", 10)));
		final int[] clanSize = levels(config.getString("HunterClanSize", "5,25"));
		HUNTER_CLAN_SIZE_MIN = Math.max(2, clanSize.length > 0 ? clanSize[0] : 5);
		HUNTER_CLAN_SIZE_MAX = Math.max(HUNTER_CLAN_SIZE_MIN, clanSize.length > 1 ? clanSize[1] : 25);
		HUNTER_CLAN_SUB_UNITS = config.getBoolean("HunterClanSubUnits", false);
		HUNTER_CLAN_STOCK = config.getBoolean("HunterClanStock", false);
		HUNTER_CLAN_HALL = config.getBoolean("HunterClanHall", false);
		HUNTER_CLAN_HALL_SHARE = Math.max(0, Math.min(100, config.getInt("HunterClanHallShare", 20)));
		HUNTER_CLAN_LEVEL_SAVING = config.getBoolean("HunterClanLevelSaving", false);
		HUNTER_CLAN_INVITE_PRIORITY = config.getBoolean("HunterClanInvitePriority", false);
		HUNTER_PARTY_NOBLESSE = config.getBoolean("HunterPartyNoblesse", false);
		HUNTER_SUPPORT_CURES = config.getBoolean("HunterSupportCures", false);
		HUNTER_SUPPORT_FULL_BUFFS = config.getBoolean("HunterSupportFullBuffs", false);
		HUNTER_CHAT_BANK = config.getBoolean("HunterChatBank", false);
		HUNTER_CHAT_BANK_MAT = config.getBoolean("HunterChatBankMat", false);
		HUNTER_TICK_LOG_MINUTES = Math.max(0, config.getInt("HunterTickLogMinutes", 0));
		HUNTER_CLAN_SHARE = Math.max(0, Math.min(100, config.getInt("HunterClanShare", 30)));
		HUNTER_CLAN_INVITE_PLAYERS = config.getBoolean("HunterClanInvitePlayers", true);
		HUNTER_CLAN_TITLES = config.getBoolean("HunterClanTitles", true);
		HUNTER_CLAN_RANKS = config.getBoolean("HunterClanRanks", true);
		HUNTER_CLAN_ALLIANCES = config.getBoolean("HunterClanAlliances", true);
		HUNTER_CLAN_ALLY_ACCEPT = config.getBoolean("HunterClanAllyAccept", false);
		HUNTER_CLAN_TOP = config.getBoolean("HunterClanTop", true);
		HUNTER_CLAN_DRAMA = config.getBoolean("HunterClanDrama", true);
		HUNTER_CLAN_DRAMA_HOURS = Math.max(0, config.getInt("HunterClanDramaHours", 24));
		HUNTER_CLAN_WARS = config.getBoolean("HunterClanWars", true);
		HUNTER_CLAN_WAR_GRUDGE = Math.max(1, config.getInt("HunterClanWarGrudge", 15));
		HUNTER_CLAN_WAR_LEVEL = Math.max(0, config.getInt("HunterClanWarLevel", 3));
		HUNTER_CLAN_WAR_HOURS = Math.max(0, config.getInt("HunterClanWarHours", 6));
		HUNTER_CLAN_WAR_SURRENDER = config.getBoolean("HunterClanWarSurrender", false);
		HUNTER_CLAN_WAR_KILLS = Math.max(0, config.getInt("HunterClanWarKills", 10));
		HUNTER_CLAN_WAR_TRUCE_HOURS = Math.max(0, config.getInt("HunterClanWarTruceHours", 24));
		HUNTER_CLAN_WAR_REPLY = config.getBoolean("HunterClanWarReply", false);
		HUNTER_CLAN_WAR_WITNESS = config.getBoolean("HunterClanWarWitness", false);
		HUNTER_CLAN_WARS_PLAYER = config.getBoolean("HunterClanWarsPlayer", true);
		HUNTER_CLAN_WAR_PLAYER_ATTACKERS = Math.max(1, config.getInt("HunterClanWarPlayerAttackers", 3));
		final boolean warMap = config.getBoolean("HunterClanWarMap", false);
		if (warMap != HUNTER_CLAN_WAR_MAP)
		{
			HUNTER_CLAN_WAR_MAP = warMap;
			if (_warMapChange != null)
			{
				_warMapChange.run();
			}
		}
		HUNTER_CLAN_SORTIES = config.getBoolean("HunterClanSorties", false);
		HUNTER_CLAN_SORTIE_SIZE = Math.max(2, Math.min(6, config.getInt("HunterClanSortieSize", 3)));
		HUNTER_CLAN_SORTIE_GAP = Math.max(10, config.getInt("HunterClanSortieGap", 60));
		HUNTER_CLAN_SORTIES_MAX = Math.max(1, config.getInt("HunterClanSortiesMax", 2));
		HUNTER_CLAN_WAR_PACKS = config.getBoolean("HunterClanWarPacks", false);
		HUNTER_CLAN_CALL = config.getBoolean("HunterClanCall", false);
		HUNTER_CLAN_TEMPER = config.getBoolean("HunterClanTemper", false);
		HUNTER_CLAN_HEIR = config.getBoolean("HunterClanHeir", false);
		HUNTER_CLAN_MERGE = config.getBoolean("HunterClanMerge", false);
		HUNTER_CLAN_DUELS = config.getBoolean("HunterClanDuels", false);
		HUNTER_LFM = config.getBoolean("HunterLfm", true);
		HUNTER_LEARNING = config.getBoolean("HunterLearning", false);
		HUNTER_PLAY_STYLE = config.getBoolean("HunterPlayStyle", false);
		HUNTER_LEARNING_SOURCE_TRUST = config.getBoolean("HunterLearningSourceTrust", false);
		HUNTER_LEARNING_QUESTIONS = config.getBoolean("HunterLearningQuestions", true);
		HUNTER_LEARNING_QUESTION_COOLDOWN = Math.max(300, config.getInt("HunterLearningQuestionCooldown", 1800));
		HUNTER_LEARNING_ANSWER_WAIT = Math.max(30, config.getInt("HunterLearningAnswerWait", 120));
		HUNTER_LEARNING_ADVICE_DAYS = Math.max(1, config.getInt("HunterLearningAdviceDays", 30));
		HUNTER_LEARNING_EXP_PER_HOUR = Math.max(1, config.getFloat("HunterLearningExpPerHour", 20));
		HUNTER_LEARNING_ADENA_PER_HOUR = Math.max(1, config.getFloat("HunterLearningAdenaPerHour", 50000));
		HUNTER_SLANG = config.getBoolean("HunterSlang", false);
		HUNTER_STRATEGY = config.getBoolean("HunterStrategy", true);
		HUNTER_STRATEGY_WHEN = config.getString("HunterStrategyWhen", "WITH_PLAYERS").strip().toUpperCase();
		HUNTER_STRATEGY_PER_HOUR = Math.max(1, config.getInt("HunterStrategyPerHour", 6));
		HUNTER_MIND_EXTENDED = config.getBoolean("HunterMindExtended", false);
		HUNTER_FOCUS_MAX = Math.max(0, config.getInt("HunterFocusMax", 5));
		HUNTER_FOCUS_LINGER = Math.max(0, config.getInt("HunterFocusLinger", 180));
		HUNTER_FOCUS_STRATEGY_MINUTES = Math.max(1, config.getInt("HunterFocusStrategyMinutes", 3));
		HUNTER_FOCUS_EVENTS = config.getBoolean("HunterFocusEvents", true);
		HUNTER_FOCUS_EVENT_GAP = Math.max(10, config.getInt("HunterFocusEventGap", 60));
		HUNTER_SHARE_MINUTES = Math.max(1, config.getInt("HunterShareMinutes", 30));
		HUNTER_TRADE_MINUTES = Math.max(1, config.getInt("HunterTradeMinutes", 5));
		HUNTER_STRATEGY_PER_MINUTE = config.getInt("HunterStrategyPerMinute", 6);
		HUNTER_STRATEGY_RESERVE = Math.max(0, Math.min(100, config.getInt("HunterStrategyReserve", 0)));
		HUNTER_STRATEGY_SAY_CHANCE = config.getInt("HunterStrategySayChance", 20);
		HUNTER_INITIATIVE = config.getBoolean("HunterInitiative", true);
		HUNTER_INITIATIVE_RANGE = Math.max(100, config.getInt("HunterInitiativeRange", 600));
		HUNTER_INITIATIVE_CHANCE_KNOWN = Math.max(0, Math.min(100, config.getInt("HunterInitiativeChanceKnown", 30)));
		HUNTER_INITIATIVE_CHANCE_STRANGER = Math.max(0, Math.min(100, config.getInt("HunterInitiativeChanceStranger", 4)));
		HUNTER_INITIATIVE_HUNTER_COOLDOWN = Math.max(0, config.getInt("HunterInitiativeHunterCooldown", 1800));
		HUNTER_INITIATIVE_PAIR_COOLDOWN = Math.max(0, config.getInt("HunterInitiativePairCooldown", 21600));
		HUNTER_INITIATIVE_PLAYER_GAP = Math.max(0, config.getInt("HunterInitiativePlayerGap", 600));
		HUNTER_INITIATIVE_PLAYER_PER_HOUR = Math.max(0, config.getInt("HunterInitiativePlayerPerHour", 3));
		HUNTER_INITIATIVE_ANSWER_WAIT = Math.max(10, config.getInt("HunterInitiativeAnswerWait", 120));
		HUNTER_INITIATIVE_RECENT_TALK = Math.max(0, config.getInt("HunterInitiativeRecentTalk", 1800));
		HUNTER_MOOD = config.getBoolean("HunterMood", true);
		HUNTER_CHAT_QUIET = Math.max(0, config.getInt("HunterChatQuiet", 45));
		HUNTER_CHAT_SPEAKER_GAP = Math.max(0, config.getInt("HunterChatSpeakerGap", 120));
		HUNTER_CHAT_TOPIC_GAP = Math.max(0, config.getInt("HunterChatTopicGap", 300));
		HUNTER_RELATIONS = config.getBoolean("HunterRelations", true);
		HUNTER_RELATION_HALF_LIFE = Math.max(0, config.getInt("HunterRelationHalfLife", 72));
		HUNTER_RELATION_ENEMY = Math.max(1, config.getInt("HunterRelationEnemy", 3));
		HUNTER_PROMISE_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterPromiseChance", 35)));
		final boolean promises = config.getBoolean("HunterPromises", false);
		if (HUNTER_PROMISES && !promises)
		{
			HUNTER_PROMISE_PAUSES++;
		}
		HUNTER_PROMISES = promises;
		HUNTER_LEVEL_PACT_SHARE = Math.max(1, Math.min(99, config.getInt("HunterLevelPactShare", 25)));
		HUNTER_LEVEL_PACT_GAP = Math.max(0, Math.min(20, config.getInt("HunterLevelPactGap", 2)));
		HUNTER_LEVEL_PACTS = config.getBoolean("HunterLevelPacts", false);
		HUNTER_FRIEND_INVITES = config.getBoolean("HunterFriendInvites", false);
		HUNTER_MEETING_WAIT = Math.max(3, Math.min(60, config.getInt("HunterMeetingWait", 15)));
		HUNTER_MEETINGS = config.getBoolean("HunterMeetings", false);
		HUNTER_FRIEND_DEFENCE = config.getBoolean("HunterFriendDefence", false);
		HUNTER_LEADS_PLAYERS = config.getBoolean("HunterLeadsPlayers", false);
		HUNTER_SECOND_WINDOW = config.getBoolean("HunterSecondWindow", false);
		HUNTER_PACK_LEADERS = config.getBoolean("HunterPackLeaders", false);
		HUNTER_PACK_CALLS = config.getBoolean("HunterPackCalls", false);
		HUNTER_PACK_FAME = config.getBoolean("HunterPackFame", false);
		HUNTER_PACK_TOWN = config.getBoolean("HunterPackTown", false);
		HUNTER_PERSON_COUNT = Math.max(0, Math.min(200, config.getInt("HunterPersonCount", 10)));
		HUNTER_PERSONS = config.getBoolean("HunterPersons", false);
		HUNTER_ALTS = config.getBoolean("HunterAlts", false);
		HUNTER_ALTS_MAX = Math.clamp(config.getInt("HunterAltsMax", 8), 1, 8);
		HUNTER_ALTS_SHOTS = config.getBoolean("HunterAltsShots", false);
		HUNTER_ALTS_HANDOVER = config.getBoolean("HunterAltsHandover", false);
		HUNTER_QUARREL_HOURS = Math.max(1, Math.min(168, config.getInt("HunterQuarrelHours", 24)));
		HUNTER_QUARRELS = config.getBoolean("HunterQuarrels", false);
		HUNTER_RIVAL_MEETINGS = Math.max(2, Math.min(50, config.getInt("HunterRivalMeetings", 5)));
		HUNTER_RIVALS = config.getBoolean("HunterRivals", false);
		HUNTER_CONSTA_MAX = Math.max(0, Math.min(20, config.getInt("HunterConstaMax", 3)));
		HUNTER_CONSTA_LIVE_SEATS = Math.max(0, Math.min(6, config.getInt("HunterConstaLiveSeats", 2)));
		HUNTER_CONSTA_HOLD = Math.max(1, Math.min(30, config.getInt("HunterConstaHold", 5)));
		HUNTER_CONSTA = config.getBoolean("HunterConsta", false);
		HUNTER_REVIVE_WAIT = Math.max(0, config.getInt("HunterReviveWait", 60));
		HUNTER_FAVORS = config.getBoolean("HunterFavors", false);
		HUNTER_FAVOR_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterFavorChance", 50)));
		HUNTER_FAR_WHISPER = config.getBoolean("HunterFarWhisper", false);
		HUNTER_FAR_WHISPER_COOLDOWN = Math.max(60, config.getInt("HunterFarWhisperCooldown", 3600));
		HUNTER_FAR_WHISPER_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterFarWhisperChance", 5)));
		HUNTER_MENTORS = config.getBoolean("HunterMentors", false);
		HUNTER_MENTORS_MIN_LEVEL = Math.max(1, config.getInt("HunterMentorsMinLevel", 40));
		HUNTER_MENTORS_NOVICE_LEVEL = Math.max(1, config.getInt("HunterMentorsNoviceLevel", 19));
		HUNTER_MENTORS_COOLDOWN = Math.max(60, config.getInt("HunterMentorsCooldown", 1800));
		HUNTER_MENTORS_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterMentorsChance", 10)));
		HUNTER_MENTORS_PARTY = config.getBoolean("HunterMentorsParty", false);
		HUNTER_MENTORS_PARTY_MIN = Math.max(1, config.getInt("HunterMentorsPartyMin", 10));
		HUNTER_MENTORS_PARTY_MAX = Math.max(HUNTER_MENTORS_PARTY_MIN, config.getInt("HunterMentorsPartyMax", 20));
		HUNTER_MENTORS_REFUSAL_HOURS = Math.max(0, config.getInt("HunterMentorsRefusalHours", 24));
		HUNTER_VETERANS = config.getBoolean("HunterVeterans", true);
		HUNTER_LIFECYCLE = config.getBoolean("HunterLifecycle", false);
		HUNTER_LIFECYCLE_SHADOW = config.getBoolean("HunterLifecycleShadow", true);
		HUNTER_LIFECYCLE_MAX_NEW_PER_DAY = Math.max(0, config.getInt("HunterLifecycleMaxNewPerDay", 4));
		HUNTER_LIFECYCLE_NEW_PER_DAY = Math.max(0, Math.min(HUNTER_LIFECYCLE_MAX_NEW_PER_DAY, config.getInt("HunterLifecycleNewPerDay", 2)));
		HUNTER_CLASS_COMBOS = config.getBoolean("HunterClassCombos", true);
		HUNTER_CLASS_CARDS = config.getBoolean("HunterClassCards", true);
		HUNTER_CURSED_ATTACKS = config.getBoolean("HunterCursedAttacks", true);
		HUNTER_COMBAT_FIXES = config.getBoolean("HunterCombatFixes", false);
		HUNTER_PARTY_LIFE = config.getBoolean("HunterPartyLife", false);
		HUNTER_OLYMPIAD_SKILLS = config.getBoolean("HunterOlympiadSkills", false);
		HUNTER_PROFESSION_QUESTS = config.getBoolean("HunterProfessionQuests", false);
		HUNTER_GUILD_TRIAL = config.getBoolean("HunterGuildTrial", false);
		HUNTER_QUEST_TOGETHER = config.getBoolean("HunterQuestTogether", false);
		HUNTER_REAL_QUESTS = config.getBoolean("HunterRealQuests", false);
		HUNTER_PET_QUESTS = config.getBoolean("HunterPetQuests", false);
		final java.util.Set<Integer> professionTiers = new java.util.HashSet<>();
		for (String tier : config.getString("HunterProfessionQuestTiers", "1").split(","))
		{
			if (tier.strip().matches("[12]"))
			{
				professionTiers.add(Integer.parseInt(tier.strip()));
			}
		}
		HUNTER_PROFESSION_QUEST_TIERS = java.util.Set.copyOf(professionTiers);
		HUNTER_GESTURES = config.getBoolean("HunterGestures", false);
		HUNTER_GESTURE_IDLE_COOLDOWN = Math.max(10, config.getInt("HunterGestureIdleCooldown", 300));
		HUNTER_GESTURE_IDLE_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterGestureIdleChance", 30)));
		HUNTER_NEIGHBORS = config.getBoolean("HunterNeighbors", true);
		HUNTER_BANTER = config.getBoolean("HunterBanter", true);
		HUNTER_BANTER_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterBanterChance", 30)));
		HUNTER_BANTER_COOLDOWN = Math.max(0, config.getInt("HunterBanterCooldown", 1800));
		HUNTER_PARTIES = config.getBoolean("HunterParties", true);
		HUNTER_FAR_LIFE = config.getBoolean("HunterFarLife", false);
		HUNTER_FAR_LIFE_LOG_MINUTES = Math.max(0, config.getInt("HunterFarLifeLogMinutes", 0));
		HUNTER_PARTY_MAX = Math.max(2, Math.min(PhantomCompat.usesStrictRaidMinimum() ? Math.min(9, partyCapacity) : 9, config.getInt("HunterPartyMax", 3)));
		HUNTER_PARTY_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterPartyChance", 25)));
		HUNTER_PARTY_CHANCE_FRIEND = Math.max(0, Math.min(100, config.getInt("HunterPartyChanceFriend", 80)));
		HUNTER_PARTY_CHANCE_HEALER = Math.max(0, Math.min(100, config.getInt("HunterPartyChanceHealer", 0)));
		HUNTER_SUPPORT_CALLS = config.getBoolean("HunterSupportCalls", false);
		HUNTER_PARTY_MINUTES = levels(config.getString("HunterPartyMinutes", "20,60"));
		HUNTER_BRAWLS = config.getBoolean("HunterBrawls", true);
		HUNTER_BRAWL_GRUDGE = Math.max(1, config.getInt("HunterBrawlGrudge", 5));
		HUNTER_BRAWL_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterBrawlChance", 50)));
		HUNTER_BRAWL_COOLDOWN = Math.max(0, config.getInt("HunterBrawlCooldown", 3600));
		HUNTER_BRAWL_LEVEL_GAP = Math.max(0, config.getInt("HunterBrawlLevelGap", 3));
		HUNTER_BRAWL_WITNESS = config.getBoolean("HunterBrawlWitness", true);
		HUNTER_BOUNTIES = config.getBoolean("HunterBounties", false);
		HUNTER_BOUNTY_DAYS = Math.max(1, Math.min(30, config.getInt("HunterBountyDays", 3)));
		HUNTER_BOUNTY_SHARE = Math.max(1, Math.min(50, config.getInt("HunterBountyShare", 10)));
		HUNTER_REVENGE = config.getBoolean("HunterRevenge", true);
		HUNTER_PK_SHARE = Math.max(0, Math.min(100, config.getInt("HunterPkShare", 0)));
		HUNTER_PK_MAX = Math.max(1, Math.min(50, config.getInt("HunterPkMax", 3)));
		HUNTER_PK_GAP_HOURS = Math.max(1, Math.min(1000, config.getInt("HunterPkGapHours", 12)));
		HUNTER_PK_VICTIM_LEVEL = Math.max(1, Math.min(85, config.getInt("HunterPkVictimLevel", 20)));
		HUNTER_PK_PLAYERS = config.getBoolean("HunterPkPlayers", false);
		HUNTER_PK_OUTCRY = config.getBoolean("HunterPkOutcry", false);
		HUNTER_CONTEST_RUDE_CHANCE = Math.max(0, Math.min(100, config.getInt("HunterContestRudeChance", 40)));
	}

	/**
	 * «уровень:значение;уровень:значение» → уровень → значение; кривые пары пропускаются.
	 */
	private static NavigableMap<Integer, Long> levelMap(String value)
	{
		final NavigableMap<Integer, Long> map = new TreeMap<>();
		for (String pair : value.split(";"))
		{
			final String[] parts = pair.strip().split(":");
			if (parts.length == 2)
			{
				try
				{
					map.put(Integer.parseInt(parts[0].strip()), Long.parseLong(parts[1].strip()));
				}
				catch (NumberFormatException e)
				{
					// пропуск
				}
			}
		}
		return map;
	}

	/**
	 * «6,10,14» → по возрастанию; не числа пропускаются.
	 */
	private static int signed(String[] parts, int index, int fallback)
	{
		try
		{
			return Integer.parseInt(parts[index].strip());
		}
		catch (Exception e)
		{
			return fallback;
		}
	}

	private static int[] levels(String value)
	{
		return Arrays.stream(value.split(",")).map(String::strip).filter(s -> s.matches("\\d+")).mapToInt(Integer::parseInt).sorted().toArray();
	}
}
