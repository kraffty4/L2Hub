// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.managers.world.X10World;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.data.SchemeBufferTable;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.npc.BuffSkillHolder;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;

/**
 * L2Hub: саппорты в пати (этап 3). Хилер лечит и поднимает, баффер держит бафы на всей пати; оба отдыхают по MP и не дерутся, кроме нежити ({@link #smiteUndead}).<br>
 * Каждый тик напарника (1 с) выбирается одно действие: отдых, хил или рес, баф. Скиллы — по id из таблиц ниже; берутся только выученные на текущем уровне, поэтому одна таблица годится для всей ветки (Cleric → Bishop → Cardinal,
 * Cleric → Prophet → Hierophant).<br>
 * Приказы словами (этап 4, {@link PhantomChat}): «хил» и «рес» выполняются раньше всего, «бафни» перекидывает свои бафы заново, «сядь» и «встань» — поверх отдыха по MP.
 */
final class PhantomSupport
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSupport.class.getName());

	static final int RAPID_RECHARGE = 1428;
	static final int SHILLIEN_STIGMA = 1539;
	static final int CHANT_OF_HEALING = 45463;
	static final int PAAGRIO_TOUCH = 45446;
	private static final int PAAGRIO_BARRIER = 45447;
	private static final int PAAGRIO_HONOR = 1305;
	private static final int PAAGRIO_CURE = 45448;

	/** Снятие дебаффов (раздел 4.124): Purify по таблице уровней, Cleanse за воду — всё остальное. */
	private static final int PURIFY = 1018;
	private static final int CLEANSE = 1409;
	private static final int HOLY_WATER = 8874;
	private static final long WATER_STOCK = 10;
	private static final long ORE_STOCK = 30;
	/** Выключает из боя: снимается раньше сильного хила. */
	private static final String[] HARD_DEBUFFS =
	{
		"PARAL",
		"STONE",
		"STUN",
		"SLEEP",
		"MUTE",
		"SILENCE",
		"ROOT",
		"FEAR"
	};
	/** Самопроверка: Poison 1-го уровня. */
	private static final int POISON_SKILL = 129;

	/** Удары по нежити, сильный первым: Might of Heaven, Disrupt Undead. */
	private static final int[] UNDEAD_STRIKES =
	{
		1028,
		1031
	};
	/** Ниже этого MP по нежити не бьёт: мана нужна на хил и бафы. */
	private static final int SMITE_MIN_MP = 50;
	/** Сильные одиночные хилы, по убыванию: Major Heal, Greater Heal, Heal. */
	private static final int[] STRONG_HEALS =
	{
		1401,
		1217,
		1011
	};
	/** Быстрые одиночные хилы, когда кто-то почти умер: Greater Battle Heal, Battle Heal, Heal. */
	private static final int[] FAST_HEALS =
	{
		1218,
		1015,
		1011
	};
	/** Групповые хилы: Major Group Heal, Greater Group Heal, Group Heal. */
	private static final int[] GROUP_HEALS =
	{
		1402,
		1219,
		1027
	};
	/** Benediction — вся пати разом, долгий откат: только когда низко сразу трое. */
	private static final int BENEDICTION = 1271;
	private static final int RESTORE_LIFE = 1258;
	private static final int LIFE_RESCUE = 1610;
	private static final int CHAIN_HEAL = 1553;
	private static final int TRANQUILITY = 45530;
	private static final int ADVANCED_CLEANSE = 47243;
	private static final int EVA_SERENADE = 1273;
	private static final int EVA_NOCTURNE = 47248;
	private static final int REMOVE = 47247;
	private static final int[] PROFESSION_GROUP_RECOVERY = {CHAIN_HEAL, 1552, TRANQUILITY};
	private static final int[] PROFESSION_EMERGENCY_GROUP_RECOVERY = {47241, 1426, 47242, TRANQUILITY};
	private static final Set<String> REMOVE_SLOTS = Set.of("PARALYZE", "STUN", "SLEEP", "TURN_FLEE", "IMPRISON", "TURN_STONE", "KNOCKDOWN");
	private static final int RESURRECTION = 1016;
	/** Recharge — мана другому (Elven Elder, Shillien Elder; у Bishop его нет): тому, у кого её меньше {@value #RECHARGE_BELOW_MP}%, маг — первым. */
	static final int RECHARGE = 1013;
	private static final int RECHARGE_BELOW_MP = 50;
	static final int EVA_BLESSING = 1506;
	private static final int EVA_BLESSING_BELOW_MP = 35;
	/** Баффер в городе (патч 0018, config/Custom/L2HubTown.ini: TownBuffer). */
	private static final String TOWN_CONFIG = "./config/Custom/L2HubTown.ini";
	/** Доска Alt+B (патч 0012): CommunityEnableBuffs. */
	private static final String BOARD_CONFIG = "./config/Custom/CommunityBoard.ini";
	/** Хилер и охотник бафают из своей маны, пока её не меньше стольких процентов: остальное — на хил и бой. */
	private static final int OWN_BUFF_MIN_MP = 50;
	private static volatile Boolean _townBuffer;
	private static volatile Boolean _boardBuffs;
	/** Greater Heal (1217) лечит ещё и со временем (LIFE_FORCE_OTHERS): поверх своего же действия его не кидаем. */
	private static final int GREATER_HEAL = 1217;
	private static final Set<Integer> PROFESSION_BUFF_PRIORITY = Set.of(1251, 1355, 1356, 1357, 45413, 45414, 89021, 89023, 89024, 89025);

	record PartyAura(Skill source, Skill effect) {}

	enum BuffTarget
	{
		NONE, SELF, AREA, ALLY
	}

	/** Бафы воину, по приоритету: Haste, Improved Combat, Might, Shield, Greater Might, Focus, Death Whisper, Guidance, Wind Walk, Improved Condition, Bless the Body, Bless the Soul, Magic Barrier, Mental Shield, Regeneration, Elemental Protection. */
	private static final int[] FIGHTER_BUFFS =
	{
		1086,
		1499,
		1068,
		1040,
		1388,
		1077,
		1242,
		1240,
		1204,
		1501,
		1045,
		1048,
		1036,
		1035,
		1044,
		1352
	};
	/** Бафы магу: Acumen, Wind Walk, Improved Combat, Shield, Greater Shield, Concentration, Improved Condition, Bless the Body, Bless the Soul, Magic Barrier, Mental Shield, Regeneration, Elemental Protection. */
	private static final int[] MAGE_BUFFS =
	{
		1085,
		1204,
		1499,
		1040,
		1389,
		1078,
		1501,
		1045,
		1048,
		1036,
		1035,
		1044,
		1352
	};
	/** Improved Combat (1499) заменяет Might и Shield, Improved Condition (1501) — Bless the Body и Bless the Soul: блокирует их слоты, и простой баф не встанет. */
	private static final Map<Integer, Integer> REPLACED_BY = Map.of(1068, 1499, 1040, 1499, 1045, 1501, 1048, 1501);
	private static final Set<AbnormalType> BLOCKED_BY_IMPROVED_COMBAT = Set.of(AbnormalType.PA_UP, AbnormalType.PD_UP, AbnormalType.PA_PD_UP);
	private static final Set<AbnormalType> BLOCKED_BY_IMPROVED_CONDITION = Set.of(AbnormalType.MAX_HP_UP, AbnormalType.MAX_MP_UP);

	/** Свой баф обновляется, когда до конца осталось меньше этого, секунд. */
	private static final int REBUFF_SECONDS = 60;
	/** Лечим и бафаем участников пати не дальше этого от себя. */
	static final int SUPPORT_RANGE = 900;
	/** Мобы ближе этого бьют кого-то из пати — опасно, не садимся. */
	private static final int DANGER_RANGE = 900;
	private static final int REST_BELOW_MP = 25;
	private static final int REST_UNTIL_MP = 85;
	/** Садится отдыхать, только если владелец не дальше этого; убежал дальше {@link #REST_LEASH} — встаёт и идёт следом. */
	private static final int REST_OWNER_RANGE = 400;
	private static final int REST_LEASH = 600;
	/** Каст дольше этого — флаг каста без клиента залип: прервать. */
	private static final long CAST_WATCHDOG = 10000;
	/** После каста бафа на цель — пауза, пока он встаёт; три неудачи подряд — баф на эту цель откладывается надолго. */
	private static final long BUFF_SETTLE = 8000;
	private static final long BUFF_GIVE_UP = 600000;

	/** Одиночный баф посреди боя — не чаще; на ком не хватает стольких, тот пуст: его только что подняли. */
	private static final long FIGHT_BUFF_GAP = 4000;
	private static final int BARE = 4;

	/** Приказ «хил» или «рес» ждёт выполнения не дольше этого. */
	private static final long ORDER_TIMEOUT = 20000;
	/** Приказ «бафни»: свои бафы перекидываются заново в течение этого времени. */
	private static final long REFRESH_TIME = 60000;
	/** Приказ «встань»: столько не садится на MP сам. */
	private static final long NO_REST_TIME = 60000;

	private static class State
	{
		long castSince;
		boolean restAnnounced;
		/** Сел ради общей паузы, а не потому, что мана кончилась. */
		boolean restInPause;
		/** Забежал обкастовать и уйдёт: кончающимся считает то, чему осталось столько секунд; 0 — как обычно. */
		volatile int early;
		final Map<Long, long[]> buffAttempts = new ConcurrentHashMap<>(); // ключ цель+скилл → {попыток подряд, не раньше чем}
		/** Баф профессии, который сейчас кастуется; каст дошёл до конца — {@code null} ({@link #settleBuff}). */
		volatile BuffCast buffCast;
		// Приказы словами (этап 4): ставит PhantomChat, выполняет тик.
		volatile int healTarget;
		volatile long healUntil;
		volatile int resTarget;
		volatile long resUntil;
		volatile long refreshUntil;
		final Set<Long> refreshed = ConcurrentHashMap.newKeySet(); // цель+скилл, перекинутые по приказу «бафни»
		volatile boolean sitOrdered;
		volatile long noRestUntil;
		int smiteTarget;
		long fightBuffAt;
		/** К кому идёт из-за угла (objectId): сколько уже шёл, последний шаг, когда сдался. */
		final Map<Integer, long[]> corners = new ConcurrentHashMap<>();
		/** Бафер ждёт, что труп поднимет хилер: труп (objectId) → с какого времени ждёт. */
		final Map<Integer, Long> resWaitSince = new HashMap<>();
	}

	/**
	 * @param attempt счётчик попыток на цель ({@code buffAttempts}) или {@code null}
	 * @param refreshed кому этот каст засчитан по приказу «бафни»
	 */
	private record BuffCast(int skillId, long[] attempt, List<Long> refreshed)
	{
	}

	/**
	 * Рес — на основе {@link SupportResurrection} сопровождающего Эпилога: идущий каст реса держит его замок.
	 * Поверх — заявка подхода: ресающий выбрал труп и идёт к нему, каста ещё нет. Один труп — один ресающий;
	 * остальные берут другой труп или ждут. Живёт {@link #RES_APPROACH_TIME} с последнего продления.
	 */
	private static final class ResApproach
	{
		final int casterId;
		final long until;

		ResApproach(int casterId, long until)
		{
			this.casterId = casterId;
			this.until = until;
		}
	}

	/** Труп (objectId) → заявка подхода. */
	private static final Map<Integer, ResApproach> RES_APPROACH = new ConcurrentHashMap<>();
	/** Заявка подхода без продления живёт столько, мс: ресающий отвлёкся — труп свободен. */
	private static final long RES_APPROACH_TIME = 8000;
	/** Бафер не берёт труп, пока свободный хилер пати с готовым Resurrection может поднять его сам, — но ждёт не дольше этого, мс. */
	private static final long HEALER_RES_FIRST = 10000;

	private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

	private PhantomSupport()
	{
	}

	/**
	 * Баффер в городе включён (патч 0018, {@code TownBuffer} в L2HubTown.ini; нет файла — баффер есть, как с патчем 0003): бафы на максимуме и на 3 часа даёт NPC,
	 * и чистый баффер охотников (BD, SWS, Prophet, Warcryer, Overlord) в пати не нужен как баффер — он качается рядом (мысль автора 2026-10-21, docs/PHANTOMS.md 4.36).
	 * Читается один раз: ключ меняется со следующего запуска сервера, как и сам баффер.
	 */
	static boolean townBuffer()
	{
		Boolean on = _townBuffer;
		if (on == null)
		{
			on = switchedOn(TOWN_CONFIG, "TownBuffer");
			_townBuffer = on;
		}
		return on;
	}

	/** Выключатель удобства в своём ini. Нет файла или ключа — выключателя нет: удобство есть. */
	private static boolean switchedOn(String file, String key)
	{
		final Properties config = new Properties();
		try (InputStream in = new FileInputStream(file))
		{
			config.load(in);
		}
		catch (Exception e)
		{
			return true;
		}
		return !"false".equalsIgnoreCase(config.getProperty(key, "True").trim());
	}

	/**
	 * Есть ли в мире бесплатный набор бафов: баффер у гейткиперов или бафы доски Alt+B. Нет ни того ни другого — нет его и у охотников (docs/PHANTOMS.md, 4.206):
	 * каждый держит свои бафы сам, а пати бафает саппорт, хилер тоже.
	 */
	static boolean freeBuffs()
	{
		if (townBuffer())
		{
			return true;
		}
		Boolean on = _boardBuffs;
		if (on == null)
		{
			on = switchedOn(BOARD_CONFIG, "CustomCommunityBoard") && switchedOn(BOARD_CONFIG, "CommunityEnableBuffs");
			_boardBuffs = on;
			if (!on)
			{
				LOGGER.info(PhantomSupport.class.getSimpleName() + ": no town buffer and no board buffs: hunters keep only their own buffs, healers buff their parties.");
			}
		}
		return on;
	}

	/**
	 * Охотник без пати бафает себя тем, что умеет: одним скиллом за раз, настоящим кастом и за свою ману.
	 * @return начал каст
	 */
	static boolean buffSelf(Player phantom, long now)
	{
		if (phantom.isSitting() || phantom.isMoving() || (mpPercent(phantom) < OWN_BUFF_MIN_MP))
		{
			return false;
		}
		final Skill missing = missingBuffs(phantom, phantom).stream().filter(skill -> !PhantomClassCards.formBlocks(phantom, skill)).findFirst().orElse(null);
		return (missing != null) && cast(state(phantom), phantom, missing, phantom, now);
	}

	/** Свои бафы по карточке класса ({@link PhantomClassCards#buffs}): первый, которого не хватает, настоящим кастом. */
	static boolean buffSelf(Player phantom, List<Integer> skillIds, long now)
	{
		for (int skillId : skillIds)
		{
			final Skill skill = usable(phantom, skillId);
			if ((skill != null) && skill.isActive() && !PhantomClassCards.formBlocks(phantom, skill) && !covered(phantom, skill))
			{
				return cast(state(phantom), phantom, skill, phantom, now);
			}
		}
		return false;
	}

	/** Лечит себя первым из хилов, который умеет и может кастовать сейчас ({@link PhantomClassCards#heals}). */
	static boolean healSelf(Player phantom, List<Integer> skillIds, long now)
	{
		for (int skillId : skillIds)
		{
			final Skill skill = usable(phantom, skillId);
			if ((skill != null) && skill.isActive() && cast(state(phantom), phantom, skill, phantom, now))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Самопроверка BUDDIES: подменить ответ {@link #townBuffer()}.
	 * @param on что отвечать; {@code null} — снова как в файле
	 */
	static void setTownBuffer(Boolean on)
	{
		_townBuffer = on;
	}

	/** Самопроверка PARTYBUFFS: подменить ответ {@link #freeBuffs()}; {@code null} — снова как в файлах. */
	static void testFree(Boolean on)
	{
		_townBuffer = on;
		_boardBuffs = on;
	}

	/**
	 * @param phantom напарник
	 * @return набор городского баффера для него (docs/PHANTOMS.md, раздел 4.94): полный набор его роли. Пассивки и мгновенные {@code applyEffects} не вешает (Might и Shield на Essence), их тут нет: иначе их не хватало бы вечно.
	 */
	static List<Skill> selfBuffSet(Player phantom)
	{
		final String group = PhantomBufferSets.classGroup(phantom);
		final SchemeBufferTable table = SchemeBufferTable.getInstance();
		final List<Skill> set = new ArrayList<>();
		for (int skillId : table.getSkillsIdsByType(group))
		{
			final BuffSkillHolder holder = table.getAvailableBuff(group, skillId);
			final Skill skill = holder == null ? null : SkillData.getInstance().getSkill(skillId, holder.getLevel());
			if ((skill != null) && skill.isContinuous() && PhantomPersonalNoblesse.allows(phantom, skillId))
			{
				set.add(skill);
			}
		}
		return set;
	}

	/**
	 * Напарник держит набор на себе: только то, чего нет, бесплатно и без каста, как охотник. Несколько скиллов одного типа в наборе (Essence) встают первым: тип уже есть, остальных не хватать не будет.<br>
	 * Что не влезает в слоты, не накладывается и не считается: сервер вытеснил бы самый старый баф, а следующая проверка вернула бы его, вытеснив другой.
	 * @param phantom напарник
	 * @param apply {@code false} — только посчитать, ничего не накладывая
	 * @return сколько скиллов набора наложено, а при {@code apply == false} — сколько не хватает из того, что влезет
	 */
	static int selfBuff(Player phantom, boolean apply)
	{
		int count = 0;
		int buffs = phantom.getBuffCount();
		int dances = phantom.getDanceCount();
		for (Skill skill : selfBuffSet(phantom))
		{
			if (hasBuff(phantom, skill) || !PhantomCompat.buffSlotFree(phantom, skill.isDance(), buffs, dances))
			{
				continue;
			}

			if (apply)
			{
				skill.applyEffects(phantom, phantom);
			}

			if (skill.isDance())
			{
				dances++;
			}
			else
			{
				buffs++;
			}
			count++;
		}
		return count;
	}

	/**
	 * @param buffer баффер-напарник
	 * @param member цель
	 * @return бафы из его таблицы, которые висят на цели от него самого
	 */
	static List<BuffInfo> buffsFrom(Player buffer, Player member)
	{
		final List<BuffInfo> buffs = new ArrayList<>();
		for (int skillId : buffsFor(buffer, member))
		{
			final Skill skill = buffer.getKnownSkill(skillId);
			final BuffInfo info = skill == null ? null : PhantomCompat.buffByAbnormal(member, skill.getAbnormalType());
			if ((info != null) && (info.getEffector() == buffer))
			{
				buffs.add(info);
			}
		}
		buffs.addAll(PhantomPartyBuffs.givenBy(buffer, member));
		return buffs;
	}

	/** Что из одиночных бафов проверять у этой цели: воину — воинское, магу — магическое; у кого полный каталог, ещё и бафы его класса ({@link PhantomPartyBuffs}). */
	private static int[] buffsFor(Player buffer, Player member)
	{
		final boolean caster = PhantomHunterOutfit.caster(member);
		return PhantomPartyBuffs.singles(buffer, member, caster, caster ? MAGE_BUFFS : FIGHTER_BUFFS);
	}

	/** Бафер умеет более сильный баф, который занял бы слот этого: простой не нужен. */
	static boolean outclassed(Player buffer, Player member, int skillId)
	{
		final Integer replacement = REPLACED_BY.get(skillId);
		return ((replacement != null) && (buffer.getKnownSkill(replacement) != null)) || PhantomPartyBuffs.outclassed(buffer, member, skillId);
	}

	/**
	 * Баф этого типа висит, откуда бы он ни был, или его слот закрыт. Скилл без типа — по его id.
	 */
	private static boolean hasBuff(Player phantom, Skill skill)
	{
		final AbnormalType type = skill.getAbnormalType();
		if (type == AbnormalType.NONE)
		{
			return phantom.isAffectedBySkill(skill.getId());
		}
		return (PhantomCompat.buffByAbnormal(phantom, type) != null) || slotBlocked(phantom, type);
	}

	/**
	 * @param template напарник
	 * @return {@code true}, если это саппорт: он не дерётся, а лечит или бафает
	 */
	static boolean isSupport(PhantomTemplate template)
	{
		return (template.getRole() == PhantomTemplate.Role.HEALER) || (template.getRole() == PhantomTemplate.Role.BUFFER);
	}

	/**
	 * Одно действие саппорта за тик.
	 * @param phantom фантом в пати с владельцем
	 * @param owner владелец
	 * @param role роль
	 * @param now текущее время
	 * @return {@code true}, если фантом занят (кастует, идёт на каст, отдыхает) и следовать за владельцем в этот тик не надо
	 */
	static boolean act(Player phantom, Player owner, PhantomTemplate.Role role, long now)
	{
		final State state = STATES.computeIfAbsent(phantom.getObjectId(), id -> new State());
		if (role == PhantomTemplate.Role.HEALER)
		{
			PhantomCompanionManager.keepHealPace(phantom);
		}

		// Кастует или идёт на дистанцию каста: ждём, но не вечно.
		if (phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST))
		{
			// Намерение могло остаться от чужого каста (атака напарника, цель пропала): тогда отсчёт начинается здесь.
			if (state.castSince == 0)
			{
				state.castSince = now;
			}
			if ((now - state.castSince) > CAST_WATCHDOG)
			{
				phantom.abortCast();
				phantom.getAI().setIntentionActive();
				state.castSince = 0;
				return false;
			}
			return true;
		}
		state.castSince = 0;
		// Велено стоять, а он ещё идёт следом: после каста ИИ возвращает прежнее намерение, и до hold() дело не дойдёт, пока есть кого лечить.
		if ((phantom.getAI().getIntention() == Intention.FOLLOW) && PhantomCompanionManager.getInstance().stays(phantom))
		{
			phantom.getAI().setIntentionActive();
		}

		if (orders(state, phantom, now))
		{
			return true;
		}

		final List<Player> members = partyNearby(phantom);
		// Пати под ударом — не повод стоять с пустой маной: раненых видно по HP, а благословение и бафы в бою как раз нужны. Нельзя — когда бьют его самого.
		final boolean attacked = attacked(phantom);
		final boolean urgent = role == PhantomTemplate.Role.HEALER ? needsHealer(phantom, members, 50) : standInHurt(phantom, members, 50) != null;
		final PhantomTemplate profession = professionTemplate(phantom);
		// Благословение на пати (раздел 4.124): плановое — пока все целы и его самого не бьют.
		if ((profession == null) && !attacked && !urgent && PhantomPartyNoblesse.protectParty(phantom, false, now))
		{
			state.castSince = now;
			return true;
		}
		if ((profession != null) && !X10World.inPveEvent(phantom))
		{
			if ((role == PhantomTemplate.Role.BUFFER) && (professionGroupSupport(state, phantom, now) ||
				(needsHealer(phantom, members, PACE_HEAL_HP) && healNormally(state, phantom, members, now))))
			{
				return true;
			}
			if ((role == PhantomTemplate.Role.HEALER) && (mpPercent(phantom) < 35) && (!urgent || (usableHeal(phantom) == null)))
			{
				final Skill recharge = usable(phantom, RAPID_RECHARGE);
				if ((recharge != null) && hasSkillSupply(phantom, recharge) && cast(state, phantom, recharge, phantom, now))
				{
					return true;
				}
			}
		}
		if (rest(state, phantom, owner, attacked, urgent || stillHurt(phantom, role, members), role == PhantomTemplate.Role.HEALER ? needsHealer(phantom, members, PACE_HEAL_HP) : standInHurt(phantom, members, 100) != null, now))
		{
			return true;
		}

		if (role == PhantomTemplate.Role.HEALER)
		{
			return healNormally(state, phantom, members, now) || (profession == null ? healerBuffs(state, phantom, members, attacked, now) : routineBuffs(phantom, profession, now));
		}
		return standIn(phantom, now) || buff(state, phantom, members, now);
	}

	/**
	 * Хилер на стадионе ({@link PhantomOlympiad}): лечит себя. Приказов пати и отдыха здесь нет: {@link #act} сажал его посреди матча (раздел 4.119).
	 * @param phantom хилер
	 * @param now текущее время
	 * @return занят кастом, бить соперника в этот тик не надо
	 */
	static boolean olympiadAct(Player phantom, long now)
	{
		// Кастует или идёт на каст: ветка ожидания из act, до приказов и отдыха она не доходит.
		if (phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST))
		{
			return act(phantom, phantom, PhantomTemplate.Role.HEALER, now);
		}
		final State state = STATES.computeIfAbsent(phantom.getObjectId(), id -> new State());
		state.castSince = 0;
		PhantomCompanionManager.keepHealPace(phantom);
		return healNormally(state, phantom, List.of(phantom), now);
	}

	/**
	 * Хилер в дуэли кланов ({@link PhantomClanDuels}): лечит тех из своей пати, кто ещё стоит. Как и на стадионе, без приказов и отдыха.
	 * @return занят кастом
	 */
	static boolean duelAct(Player phantom, long now)
	{
		if (phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST))
		{
			return act(phantom, phantom, PhantomTemplate.Role.HEALER, now);
		}
		final State state = STATES.computeIfAbsent(phantom.getObjectId(), id -> new State());
		state.castSince = 0;
		PhantomCompanionManager.keepHealPace(phantom);
		final List<Player> standing = new ArrayList<>(partyNearby(phantom));
		standing.removeIf(member -> member.getDuelState() != org.l2jmobius.gameserver.entity.actor.holders.player.Duel.DUELSTATE_DUELLING);
		return healNormally(state, phantom, standing, now);
	}

	/**
	 * Саппорт на штурме форта ({@code PhantomFort}): приказы, рес, хил, бафы своей пати. Отдыхать {@link #act} не даёт: стражу форта она за мобов не считает и садилась бы посреди боя; отдых — у лагеря.
	 * @return занят кастом
	 */
	static boolean stormAct(Player phantom, PhantomTemplate.Role role, long now)
	{
		if (phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST))
		{
			return act(phantom, phantom, role, now);
		}
		final State state = STATES.computeIfAbsent(phantom.getObjectId(), id -> new State());
		state.castSince = 0;
		if (orders(state, phantom, now))
		{
			return true;
		}
		final List<Player> members = partyNearby(phantom);
		if (role != PhantomTemplate.Role.HEALER)
		{
			return standIn(phantom, now) || buff(state, phantom, members, now);
		}
		PhantomCompanionManager.keepHealPace(phantom);
		return healNormally(state, phantom, members, now) || healerBuffs(state, phantom, members, true, now);
	}

	/**
	 * Следующий хил сразу после прошлого, не дожидаясь тика (раздел 4.130). Приказы пати и отдых — только на тике.
	 * @param phantom хилер, не кастует и не идёт
	 * @param now текущее время
	 */
	static void paceHeal(Player phantom, long now)
	{
		final State state = STATES.get(phantom.getObjectId());
		if (state == null)
		{
			return;
		}
		final List<Player> members = phantom.isInOlympiadMode() ? List.of(phantom) : partyNearby(phantom);
		final int healAt = PhantomStyle.healAt(phantom);
		if (someoneBelow(members, healAt > 0 ? healAt : PACE_HEAL_HP))
		{
			healNormally(state, phantom, members, now);
		}
	}

	/**
	 * Отход пачкой ({@link PhantomPartyRetreat}): приказы «хил» и «рес», потом те, кто рядом и плох. Сам лежачих не поднимает: за ними вернутся отдохнувшими.
	 * @param below лечить тех, у кого здоровья меньше стольких процентов; 0 — только по приказу, 100 — как обычно
	 * @return занят
	 */
	static boolean healAway(Player phantom, PhantomTemplate.Role role, int below, long now)
	{
		final State state = state(phantom);
		if (casting(state, phantom, now))
		{
			return true;
		}
		final Player hurt = state.healTarget == 0 ? null : World.getPlayer(state.healTarget);
		if ((hurt != null) && (phantom.calculateDistance2D(hurt) > SUPPORT_RANGE))
		{
			state.healUntil = now + ORDER_TIMEOUT;
		}
		// До тела не достать или вокруг мобы: приказ не пропадает, а ждёт.
		final int waits = (state.resTarget != 0) && !calmBody(phantom, World.getPlayer(state.resTarget)) ? state.resTarget : 0;
		if (waits != 0)
		{
			state.resTarget = 0;
		}
		final boolean ordered = orders(state, phantom, now);
		if ((waits != 0) && (state.resTarget == 0))
		{
			state.resTarget = waits;
			state.resUntil = now + ORDER_TIMEOUT;
		}
		if (ordered || (below <= 0))
		{
			return ordered;
		}
		final List<Player> standing = partyNearby(phantom).stream().filter(member -> !member.isDead()).toList();
		if ((below < 100) && !someoneBelow(standing, below))
		{
			return false;
		}
		return role == PhantomTemplate.Role.HEALER ? healNormally(state, phantom, standing, now) : standIn(phantom, now);
	}

	/** Поднимать можно сейчас: тело рядом, и злых мобов возле него нет. Тела уже нет — разберётся сам приказ. */
	private static boolean calmBody(Player phantom, Player dead)
	{
		return (dead == null) || !dead.isDead() || ((phantom.calculateDistance2D(dead) <= SUPPORT_RANGE) && World.getVisibleObjectsInRange(dead, Monster.class, CALM_RANGE).stream().noneMatch(monster -> !monster.isAlikeDead() && (monster.isAggressive() || monster.isInCombat())));
	}

	private static final int CALM_RANGE = 600;

	/** Одиночный хил, которым лечат и пешки: по нему видно, при каком HP лечит живой ({@link PhantomStyle}). */
	static boolean singleHeal(int skillId)
	{
		return contains(STRONG_HEALS, skillId) || contains(FAST_HEALS, skillId);
	}

	private static boolean contains(int[] ids, int id)
	{
		for (int one : ids)
		{
			if (one == id)
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Нежить ----------

	/**
	 * @return саппорт умеет бить нежить, и это не выключено
	 */
	static boolean smitesUndead(Player phantom)
	{
		return PhantomPartyConfig.PHANTOM_SUPPORT_SMITE_UNDEAD && (known(phantom, UNDEAD_STRIKES) != null);
	}

	/**
	 * Хилить и бафать некого, а пати дерётся с нежитью: саппорт бьёт её сам (docs/PHANTOMS.md, раздел 4.99). Хил и бафы идут раньше, их разбирает {@link #act}.
	 * Цель — только нежить, которая уже дерётся с пати: сам он мобов не поднимает. Скилл не достаёт с места — подходит, если не приказано стоять.
	 * @param phantom фантом в пати
	 * @param walk можно подойти к цели
	 * @param directedEnemy выбранная цель ассиста, либо {@code null} для самостоятельной защиты
	 * @param now текущее время
	 * @return занят: следовать за владельцем в этот тик не надо
	 */
	static boolean smiteUndead(Player phantom, boolean walk, Monster directedEnemy, long now)
	{
		if (!PhantomPartyConfig.PHANTOM_SUPPORT_SMITE_UNDEAD || !phantom.isInParty() || (mpPercent(phantom) < SMITE_MIN_MP))
		{
			return false;
		}

		final Skill skill = firstUsable(phantom, UNDEAD_STRIKES, null);
		if (skill == null)
		{
			return false;
		}

		Monster target = null;
		double nearest = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, SUPPORT_RANGE))
		{
			// Нежить на слуге призывателя — тоже наша.
			final WorldObject beaten = PhantomHunterOutfit.victimOf(monster);
			final Player victim = beaten == null ? null : beaten.asPlayer();
			if (((directedEnemy == null) || (directedEnemy == monster)) && !monster.isAlikeDead() && monster.isUndead() && monster.isInCombat()
				&& (victim != null) && phantom.getParty().containsPlayer(victim))
			{
				final double distance = phantom.calculateDistance2D(monster);
				if (distance < nearest)
				{
					nearest = distance;
					target = monster;
				}
			}
		}
		if (target == null)
		{
			return false;
		}

		if (!PhantomCompanionManager.inReach(phantom, target, phantom.getMagicalAttackRange(skill)))
		{
			if (!walk)
			{
				return false;
			}
			if (!phantom.isMoving())
			{
				if (directedEnemy != null)
				{
					phantom.setTarget(directedEnemy);
				}
				phantom.setRunning();
				phantom.getAI().setIntentionMoveTo(target);
			}
			return true;
		}

		final State state = state(phantom);
		if (!cast(state, phantom, skill, target, now))
		{
			return false;
		}
		if (state.smiteTarget != target.getObjectId())
		{
			state.smiteTarget = target.getObjectId();
			LOGGER.info(PhantomSupport.class.getSimpleName() + ": " + phantom.getName() + " smites " + target.getName() + " with " + skill.getName() + " at " + (int) nearest + ", MP " + (int) mpPercent(phantom) + "%.");
		}
		return true;
	}

	// ---------- Приказы словами (этап 4) ----------

	/**
	 * «Хильни»: подлечить того, кто просит, даже если до порога автохила ещё далеко. Мёртвого — поднять.
	 * @return что сделано — для мозгов
	 */
	static String orderHeal(Player phantom, Player target)
	{
		if (target.isDead())
		{
			return orderRes(phantom, target);
		}

		if ((known(phantom, STRONG_HEALS) == null) && (known(phantom, FAST_HEALS) == null))
		{
			return "нельзя: у тебя нет хила";
		}

		if (tooFar(phantom, target))
		{
			return "нельзя: " + target.getName() + " слишком далеко, пусть подойдёт";
		}
		if (hpPercent(target) >= 95)
		{
			return "нельзя: у " + target.getName() + " и так почти полное HP, лечить нечего";
		}

		final State state = state(phantom);
		state.healTarget = target.getObjectId();
		state.healUntil = System.currentTimeMillis() + ORDER_TIMEOUT;
		return "сделано: лечишь " + target.getName();
	}

	/** Просит кто-то из друзей с другого конца поля: чем обещать и забыть, сказать сразу. */
	private static boolean tooFar(Player phantom, Player target)
	{
		return phantom.calculateDistance2D(target) > (SUPPORT_RANGE * 1.5);
	}

	/**
	 * «Рес»: поднять того, кто просит (если лежит), иначе первого павшего рядом.
	 * @return что сделано — для мозгов
	 */
	static String orderRes(Player phantom, Player speaker)
	{
		if (phantom.getKnownSkill(RESURRECTION) == null)
		{
			return "нельзя: ты не умеешь ресать";
		}

		Player dead = speaker.isDead() ? speaker : null;
		if (dead == null)
		{
			for (Player member : partyNearby(phantom))
			{
				// Кому рес уже предложен, тот решает сам: сперва поднять других.
				if (member.isDead() && ((dead == null) || dead.isReviveRequested()))
				{
					dead = member;
				}
			}
		}

		if (dead == null)
		{
			return "нельзя: никто не лежит, поднимать некого";
		}

		if (tooFar(phantom, dead))
		{
			return "нельзя: " + dead.getName() + " лежит слишком далеко";
		}
		if (dead.isReviveRequested())
		{
			return "сделано: " + dead.getName() + " уже предложили рес, пусть примет";
		}

		final State state = state(phantom);
		state.resTarget = dead.getObjectId();
		state.resUntil = System.currentTimeMillis() + ORDER_TIMEOUT;
		// Заявка — сразу, а не в следующий тик: иначе труп успеет взять другой.
		claimRes(phantom, dead, System.currentTimeMillis(), true);
		return "сделано: поднимаешь " + dead.getName();
	}

	/**
	 * Заявка подхода жива: труп лежит без предложенного реса, ресающий в игре, жив, в том же инстансе и срок не вышел.
	 */
	private static boolean approachActive(int corpseId, ResApproach claim, long now)
	{
		final Player corpse = World.getPlayer(corpseId);
		final Player caster = World.getPlayer(claim.casterId);
		if ((corpse == null) || !corpse.isDead() || corpse.isReviveRequested() || (caster == null) || !caster.isOnline() || caster.isDead() || (caster.getInstanceId() != corpse.getInstanceId()))
		{
			return false;
		}
		return now < claim.until;
	}

	/**
	 * @return кастует или идёт на каст по этому трупу
	 */
	private static boolean castingOn(Player player, Player corpse)
	{
		return (player.getTarget() == corpse) && (player.isCastingNow() || (player.getAI().getIntention() == Intention.CAST));
	}

	/**
	 * По трупу уже идёт каст реса другого: замок {@link SupportResurrection} или каст и подход на каст у кого-то из пати
	 * (рес, начатый ИИ после подхода, в замок не попадает).
	 */
	private static boolean resBusy(Player phantom, Player corpse)
	{
		if (SupportResurrection.inProgress(corpse) && !(phantom.isCastingNow() && (phantom.getTarget() == corpse)))
		{
			return true;
		}
		if (phantom.isInParty())
		{
			for (Player member : phantom.getParty().getMembers())
			{
				if ((member != phantom) && (member != corpse) && !member.isDead() && castingOn(member, corpse))
				{
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * @return труп уже поднимает другой
	 */
	private static boolean claimedByOther(Player phantom, Player corpse, long now)
	{
		if (resBusy(phantom, corpse))
		{
			return true;
		}
		final ResApproach claim = RES_APPROACH.get(corpse.getObjectId());
		if ((claim == null) || (claim.casterId == phantom.getObjectId()))
		{
			return false;
		}
		if (approachActive(corpse.getObjectId(), claim, now))
		{
			return true;
		}
		RES_APPROACH.remove(corpse.getObjectId(), claim);
		return false;
	}

	/**
	 * Взять труп себе или продлить свою заявку подхода. {@code force} — приказ «рес» от игрока: главнее чужой заявки
	 * (начатый чужой каст не прерывает: его держит замок).
	 * @return труп за этим фантомом
	 */
	private static boolean claimRes(Player phantom, Player corpse, long now, boolean force)
	{
		if (!force && resBusy(phantom, corpse))
		{
			return false;
		}
		final int me = phantom.getObjectId();
		final ResApproach claim = RES_APPROACH.compute(corpse.getObjectId(), (id, old) -> force || (old == null) || (old.casterId == me) || !approachActive(id, old, now) ? new ResApproach(me, now + RES_APPROACH_TIME) : old);
		if (RES_APPROACH.size() > 32)
		{
			RES_APPROACH.entrySet().removeIf(entry -> !approachActive(entry.getKey(), entry.getValue(), now));
		}
		return claim.casterId == me;
	}

	/**
	 * @return фантом уже поднимает другой труп (кастует, идёт на каст или держит заявку подхода) — занят
	 */
	private static boolean ressingOther(Player phantom, Player corpse, long now)
	{
		if ((phantom.getTarget() instanceof Player) && (phantom.getTarget() != corpse) && ((Player) phantom.getTarget()).isDead() && castingOn(phantom, (Player) phantom.getTarget()))
		{
			return true;
		}
		for (Map.Entry<Integer, ResApproach> entry : RES_APPROACH.entrySet())
		{
			if ((entry.getValue().casterId == phantom.getObjectId()) && (entry.getKey() != corpse.getObjectId()) && approachActive(entry.getKey(), entry.getValue(), now))
			{
				return true;
			}
		}
		return false;
	}

	/** Умеет поднимать: в откате или без маны — тоже, это дело минуты. */
	static boolean raises(Player player)
	{
		return player.getKnownSkill(RESURRECTION) != null;
	}

	/**
	 * Resurrection готов и труп удалось взять себе — скилл, иначе {@code null}: труп поднимет другой.
	 */
	private static Skill resSkill(Player phantom, Player corpse, long now)
	{
		final Skill res = usable(phantom, RESURRECTION);
		return (res != null) && claimRes(phantom, corpse, now, false) ? res : null;
	}

	/**
	 * Пати без трупов, которые уже поднимает другой: хилер выбирает павшего только из свободных.
	 */
	private static List<Player> withoutClaimed(Player phantom, List<Player> members, long now)
	{
		final List<Player> result = new ArrayList<>(members.size());
		for (Player member : members)
		{
			if (!member.isDead() || !claimedByOther(phantom, member, now))
			{
				result.add(member);
			}
		}
		return result;
	}

	/**
	 * Хилер раньше бафера: в пати есть живой хилер-фантом с готовым Resurrection, не занятый другим трупом, —
	 * бафер ждёт его до {@link #HEALER_RES_FIRST}, потом поднимает сам.
	 */
	private static boolean healerResFirst(State state, Player phantom, Player corpse, List<Player> members, long now)
	{
		state.resWaitSince.keySet().removeIf(id ->
		{
			final Player player = World.getPlayer(id);
			return (player == null) || !player.isDead();
		});
		final long since = state.resWaitSince.computeIfAbsent(corpse.getObjectId(), id -> now);
		if ((now - since) >= HEALER_RES_FIRST)
		{
			return false;
		}
		for (Player member : members)
		{
			if ((member == phantom) || member.isDead())
			{
				continue;
			}
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
			if ((template != null) && (template.getRole() == PhantomTemplate.Role.HEALER) && (usable(member, RESURRECTION) != null) && !ressingOther(member, corpse, now) && reachable(state(member), member, corpse, now))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Самопроверка BUDDYRES.
	 * @return Resurrection фантома, если выучен
	 */
	static Skill resurrection(Player phantom)
	{
		return phantom.getKnownSkill(RESURRECTION);
	}

	/**
	 * Самопроверка BUDDYRES: снять откат Resurrection, чтобы следующий пункт не ждал его.
	 */
	static void resetResurrection(Player phantom)
	{
		final Skill res = phantom.getKnownSkill(RESURRECTION);
		if (res != null)
		{
			phantom.removeTimeStamp(res);
			phantom.enableSkill(res);
		}
	}

	/** Есть чем бафать пати. */
	static boolean canBuff(Player phantom)
	{
		return professionTemplate(phantom) == null ? (known(phantom, FIGHTER_BUFFS) != null) || (known(phantom, MAGE_BUFFS) != null) || PhantomPartyBuffs.knows(phantom) :
			!PhantomCompat.professionBardAuras(phantom).isEmpty() || phantom.getAllSkills().stream().anyMatch(skill -> PhantomCompat.professionBuffTarget(phantom, skill) != BuffTarget.NONE);
	}

	/**
	 * «Бафни»: свои бафы на пати перекидываются заново, отложенные после неудач — пробуются снова.
	 * @return что сделано — для мозгов
	 */
	static String orderBuff(Player phantom)
	{
		if (!canBuff(phantom))
		{
			return "нельзя: у тебя нет бафов, ты хилер — бафы у баффера";
		}

		final State state = state(phantom);
		state.buffAttempts.clear();
		state.refreshed.clear();
		state.refreshUntil = System.currentTimeMillis() + REFRESH_TIME;
		PhantomPartyBuffs.order(phantom, state.refreshUntil);
		if (PhantomCompat.usesManualCompanionBuffsInPeace() && phantom.isSitting())
		{
			phantom.standUp();
		}
		return "сделано: перебафываешь пати";
	}

	/** Автобафф личных напарников Essence, как у игрока: только вне мирной зоны. */
	static boolean canAutoBuff(Player phantom)
	{
		return !PhantomCompat.usesManualCompanionBuffsInPeace() || !phantom.isInsideZone(ZoneId.PEACE)
			|| ((professionTemplate(phantom) == null) && !PersonalCompanions.owned(phantom) && !PhantomCompat.isAccountCompanion(phantom));
	}

	static boolean mayBuff(Player phantom, long now)
	{
		return canAutoBuff(phantom) || (now < state(phantom).refreshUntil);
	}

	/**
	 * «Сядь» — сидит, пока не скажут встать или не начнётся драка (после неё садится снова); владелец ушёл дальше {@link #REST_LEASH} — встаёт и идёт следом.<br>
	 * «Встань» — встаёт и минуту не садится на MP сам.
	 * @return что сделано — для мозгов
	 */
	static String orderSit(Player phantom, boolean sit)
	{
		final State state = state(phantom);
		state.sitOrdered = sit;
		if (sit)
		{
			state.noRestUntil = 0;
			return attacked(phantom) ? "сделано: сядешь, как только отобьёшься — сейчас бьют тебя" : "сделано: садишься отдохнуть";
		}

		state.noRestUntil = System.currentTimeMillis() + NO_REST_TIME;
		return "сделано: встаёшь";
	}

	/** Новый хозяин задаёт свои приказы. Откаты умений и уже наложенные бафы не трогаем. */
	static void resetOrders(Player phantom)
	{
		final int id = phantom.getObjectId();
		final State state = STATES.get(id);
		if (state != null)
		{
			state.sitOrdered = false;
			state.noRestUntil = 0;
			state.healTarget = 0;
			state.healUntil = 0;
			state.resTarget = 0;
			state.resUntil = 0;
			state.refreshUntil = 0;
			state.refreshed.clear();
		}
		RES_APPROACH.values().removeIf(claim -> claim.casterId == id);
		PhantomPartyBuffs.resetOrders(phantom);
	}

	/**
	 * Новый приказ движения («за мной», «стой») отменяет «сядь».
	 */
	static void clearSit(Player phantom)
	{
		state(phantom).sitOrdered = false;
	}

	static boolean isSitOrdered(Player phantom)
	{
		final State state = STATES.get(phantom.getObjectId());
		return (state != null) && state.sitOrdered;
	}

	/**
	 * Приказанные хил и рес — раньше всего остального.
	 * @return {@code true}, если занят приказом в этот тик
	 */
	private static boolean orders(State state, Player phantom, long now)
	{
		// Сидя cast() только встаёт, за углом — идёт: приказ остаётся, пока каст не начался.
		if (state.resTarget != 0)
		{
			final Player dead = World.getPlayer(state.resTarget);
			if ((now > state.resUntil) || (dead == null) || !dead.isDead() || dead.isReviveRequested())
			{
				state.resTarget = 0;
			}
			// Приказ игрока главнее заявок: труп переходит к этому фантому, остальные его пропускают.
			else if (reachable(state, phantom, dead, now) && claimRes(phantom, dead, now, true) && (phantom.calculateDistance2D(dead) <= SUPPORT_RANGE) && cast(state, phantom, usable(phantom, RESURRECTION), dead, now))
			{
				if (state.castSince == now)
				{
					state.resTarget = 0;
					sayRes(state, phantom, dead, now);
				}
				return true;
			}
		}

		if (state.healTarget != 0)
		{
			final Player target = World.getPlayer(state.healTarget);
			if ((now > state.healUntil) || (target == null) || target.isDead() || (hpPercent(target) >= 95))
			{
				state.healTarget = 0;
			}
			else if (phantom.calculateDistance2D(target) <= SUPPORT_RANGE)
			{
				Skill heal = firstUsable(phantom, STRONG_HEALS, null);
				if (heal == null)
				{
					heal = firstUsable(phantom, FAST_HEALS, null);
				}

				if (cast(state, phantom, heal, target, now))
				{
					if (state.castSince == now)
					{
						state.healTarget = 0;
					}
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * @return первый выученный скилл из списка (откат и MP не важны) или {@code null}
	 */
	private static Skill known(Player phantom, int[] skillIds)
	{
		for (int skillId : skillIds)
		{
			final Skill skill = knownSupportSkill(phantom, skillId);
			if (skill != null)
			{
				return skill;
			}
		}
		return null;
	}

	private static State state(Player phantom)
	{
		return STATES.computeIfAbsent(phantom.getObjectId(), id -> new State());
	}

	// ---------- Хил и рес ----------

	record PendingRecovery(Map<Player, Double> hpPercent, Set<Player> unavailableMp)
	{
		static final PendingRecovery NONE = new PendingRecovery(Map.of(), Set.of());
	}

	/** Лёгкую рану уже лечит другой. При низком HP оставляем оба хила. */
	private static boolean healedByOther(Player phantom, Player member, double hp)
	{
		return (hp >= 60) && (hp < 95) && phantom.isInParty() && phantom.getParty().getMembers().stream().anyMatch(other ->
			(other != phantom) && (other != member) && !other.isDead() && castingOn(other, member) && singleHeal(PhantomCompat.castingSkillId(other)));
	}

	private static boolean healNormally(State state, Player phantom, List<Player> members, long now)
	{
		final boolean profession = ((professionTemplate(phantom) != null) || PhantomCompat.isAccountCompanion(phantom)) && !X10World.inPveEvent(phantom);
		final PendingRecovery pending = profession ? PhantomCompat.professionPendingRecovery(phantom) : PendingRecovery.NONE;
		Player worst = null;
		double worstHp = 100;
		boolean worstHidden = false;
		Player dead = null;
		int below70 = 0;
		int below40 = 0;
		final boolean stays = PhantomCompanionManager.getInstance().stays(phantom);
		// Старейшина на мане: Recharge раньше хила, пока никто не умирает (PersonalMana).
		final Player thirsty = PersonalMana.target(phantom, members);
		if ((thirsty != null) && reachable(state, phantom, thirsty, now) && cast(state, phantom, usable(phantom, RECHARGE), thirsty, now))
		{
			return true;
		}
		for (Player member : withoutClaimed(phantom, members, now))
		{
			if (member.isDead())
			{
				// До кого не дойти, того и не занимает: труп поднимет другой.
				if ((dead == null) && !member.isReviveRequested() && reachable(state, phantom, member, now))
				{
					dead = member;
				}
				continue;
			}

			final double hp = pending.hpPercent().getOrDefault(member, hpPercent(member));
			final boolean group = !X10World.inPveEvent(phantom) || member == phantom || (phantom.isInParty() && phantom.getParty().containsPlayer(member));
			if (group && hp < 70)
			{
				below70++;
			}
			if (group && hp < 40)
			{
				below40++;
			}
			final boolean hidden = (hp < 95) && (member != phantom) && !GeoEngine.getInstance().canSeeTarget(phantom, member);
			if (!healedByOther(phantom, member, hp) && !(hidden && (stays || gaveUp(state, member, now))) && !cutOff(state, phantom, member, HEAL_REACH, now) && worse(hp, hidden, worstHp, worstHidden))
			{
				worst = member;
				worstHp = hp;
				worstHidden = hidden;
			}
		}

		if ((below40 >= 3) && (cast(state, phantom, usable(phantom, BENEDICTION), phantom, now) ||
			(profession && professionGroupRecovery(state, phantom, worst, pending, PROFESSION_EMERGENCY_GROUP_RECOVERY, 40, 3, now))))
		{
			return true;
		}

		// Рейд на эпика, охота на Танатоса (разделы 4.43, 4.45): танк (кого бьёт босс) и лидер — первыми.
		for (Player vip : PhantomRaid.getInstance().keepAlive(phantom))
		{
			if (vip.isDead() || !members.contains(vip) || healedByOther(phantom, vip, pending.hpPercent().getOrDefault(vip, hpPercent(vip))))
			{
				continue;
			}
			final double hp = pending.hpPercent().getOrDefault(vip, hpPercent(vip));
			if ((hp < 50) && castFirst(state, phantom, FAST_HEALS, null, vip, now))
			{
				return true;
			}
			if ((hp < 85) && castFirst(state, phantom, STRONG_HEALS, PhantomCompat.buffByAbnormal(vip, AbnormalType.LIFE_FORCE_OTHERS) != null ? GREATER_HEAL : null, vip, now))
			{
				return true;
			}
		}

		if ((worst != null) && (worstHp < 50) && (castFirst(state, phantom, FAST_HEALS, null, worst, now) ||
			(profession && (worstHp < 35) && cast(state, phantom, usable(phantom, RESTORE_LIFE), worst, now))))
		{
			return true;
		}

		// Раздел 4.124: поднятому и потерявшему — благословение сразу, тяжёлый дебафф — раньше сильного хила.
		if (PhantomPartyNoblesse.protectParty(phantom, true, now))
		{
			state.castSince = now;
			return true;
		}
		if (cure(state, phantom, members, true, now))
		{
			return true;
		}

		if ((below70 >= 2) && (castFirst(state, phantom, GROUP_HEALS, null, phantom, now) ||
			(profession && professionGroupRecovery(state, phantom, worst, pending, PROFESSION_GROUP_RECOVERY, 70, 2, now))))
		{
			return true;
		}

		// Поднять павшего, если остальным ничего не грозит.
		final boolean raise = (dead != null) && (worstHp >= 50);
		// Порог сильного хила перенят у живого (HunterPlayStyle): выше обычного — лечить уже сейчас, ниже — ещё подождать.
		final int healAt = PhantomStyle.healAt(phantom);
		if ((healAt > 0) && (worstHp >= healAt))
		{
			worst = null;
		}
		else if ((healAt > 0) && !raise && castFirst(state, phantom, STRONG_HEALS, PhantomCompat.buffByAbnormal(worst, AbnormalType.LIFE_FORCE_OTHERS) != null ? GREATER_HEAL : null, worst, now))
		{
			return true;
		}
		if (raise)
		{
			final Skill res = resSkill(phantom, dead, now);
			if (cast(state, phantom, res, dead, now))
			{
				sayRes(state, phantom, dead, now);
				return true;
			}
		}

		if ((worst != null) && (worstHp < 85))
		{
			final Integer skip = PhantomCompat.buffByAbnormal(worst, AbnormalType.LIFE_FORCE_OTHERS) != null ? GREATER_HEAL : null;
			if (castFirst(state, phantom, STRONG_HEALS, skip, worst, now))
			{
				return true;
			}
			if (profession)
			{
				if (cast(state, phantom, usable(phantom, RESTORE_LIFE), worst, now))
				{
					return true;
				}
			}
		}

		if (cure(state, phantom, members, false, now))
		{
			return true;
		}

		if (dead != null)
		{
			final Skill res = resSkill(phantom, dead, now);
			if (cast(state, phantom, res, dead, now))
			{
				sayRes(state, phantom, dead, now);
				return true;
			}
		}

		if (profession)
		{
			final Skill blessing = usable(phantom, EVA_BLESSING);
			return (blessing != null) && refillFighterMp(state, phantom, members, pending.unavailableMp(), blessing, now);
		}

		// Elven Elder и Shillien Elder (мысль автора 2026-10-21): лечить нечего — держат ману пати.
		final Player drained = drained(state, phantom, members, now);
		return (drained != null) && cast(state, phantom, usable(phantom, RECHARGE), drained, now);
	}

	/** Дополнительное групповое лечение 542 с учётом фактических получателей текущей ступени. */
	private static boolean professionGroupRecovery(State state, Player phantom, Player worst, PendingRecovery pending, int[] ids, int hpThreshold, int minimum, long now)
	{
		for (int id : ids)
		{
			final Skill skill = usable(phantom, id);
			if ((skill == null) || !hasSkillSupply(phantom, skill) || ((id == TRANQUILITY) && !canAutoBuff(phantom)))
			{
				continue;
			}
			final Player target = PhantomCompat.isSelfTarget(skill) ? phantom : worst;
			if ((target != null) && (PhantomCompat.professionAreaRecipients(phantom, skill, target).stream()
				.filter(ally -> (pending.hpPercent().getOrDefault(ally, hpPercent(ally)) < hpThreshold) && ((id != TRANQUILITY) || !hasBuff(ally, skill))).count() >= minimum) && cast(state, phantom, skill, target, now))
			{
				return true;
			}
		}
		return false;
	}

	// Благословение с длинным откатом оставляем бойцу, который уже расходует MP в бою.
	private static boolean refillFighterMp(State state, Player phantom, List<Player> members, Set<Player> unavailableMp, Skill skill, long now)
	{
		Player best = null;
		double lowest = EVA_BLESSING_BELOW_MP;
		for (Player member : members)
		{
			if ((member == phantom) || member.isAlikeDead() || member.isTeleporting() || unavailableMp.contains(member)
				|| !(member.getTarget() instanceof Monster enemy) || enemy.isAlikeDead()
				|| !(member.isAttackingNow() || member.isCastingNow() || (member.getAI().getIntention() == Intention.ATTACK))
				|| !PhantomCompanionManager.inReach(phantom, member, phantom.getMagicalAttackRange(skill)))
			{
				continue;
			}

			final double mp = mpPercent(member);
			if ((mp < lowest) && reachable(state, phantom, member, now))
			{
				best = member;
				lowest = mp;
			}
		}
		return (best != null) && cast(state, phantom, skill, best, now);
	}

	/**
	 * @return кому нужен Recharge: живой из пати, не сам (себе нельзя), MP меньше {@value #RECHARGE_BELOW_MP}%; маги — первыми, из них — у кого меньше
	 */
	private static Player drained(State state, Player phantom, List<Player> members, long now)
	{
		if (phantom.getKnownSkill(RECHARGE) == null)
		{
			return null;
		}
		Player best = null;
		double bestMp = RECHARGE_BELOW_MP;
		boolean bestMage = false;
		for (Player member : members)
		{
			// На того, кто сам знает Recharge, он не действует (условие умения).
			if ((member == phantom) || member.isDead() || (member.getKnownSkill(RECHARGE) != null))
			{
				continue;
			}
			final double mp = mpPercent(member);
			final boolean mage = member.isMageClass();
			if ((mp < RECHARGE_BELOW_MP) && ((best == null) || (mage && !bestMage) || ((mage == bestMage) && (mp < bestMp))) && reachable(state, phantom, member, now))
			{
				best = member;
				bestMp = mp;
				bestMage = mage;
			}
		}
		return best;
	}

	// ---------- Бафы ----------

	/**
	 * Полный набор сначала владельцу и остальным, себе — в конце; воину и магу — свой набор.
	 */
	private static boolean buff(State state, Player phantom, List<Player> members, long now)
	{
		if (raise(state, phantom, members, now))
		{
			return true;
		}
		PhantomPartyBuffs.supply(phantom);

		final PhantomTemplate template = professionTemplate(phantom);
		if (template != null)
		{
			return routineBuffs(phantom, template, now);
		}
		return mayBuff(phantom, now) && (PhantomPartyBuffs.act(phantom, now) || giveBuffs(state, phantom, members, now));
	}

	/** Бафер с Resurrection поднимает павших из пати сам, как хилер, — описание в окне это обещает. */
	private static boolean raise(State state, Player phantom, List<Player> members, long now)
	{
		final Skill res = usable(phantom, RESURRECTION);
		if (res != null)
		{
			for (Player member : members)
			{
				// Один труп — один ресающий; свободный хилер пати поднимает раньше бафера.
				if (!member.isDead() || member.isReviveRequested() || claimedByOther(phantom, member, now) || !reachable(state, phantom, member, now) || healerResFirst(state, phantom, member, members, now) || !claimRes(phantom, member, now, false))
				{
					continue;
				}
				if (cast(state, phantom, res, member, now))
				{
					sayRes(state, phantom, member, now);
					return true;
				}
				break;
			}
		}
		return false;
	}

	// ---------- Подмена лекаря ({@link PhantomStandIn}, раздел 4.224) ----------

	/** Лечит всю пати понемногу пятнадцать секунд: шаман и варк. Heart of Pa'agrio овера в пати не годится — он только на соклановцев. */
	private static final int CHANT_OF_LIFE = 1229;
	/** Чант отстал от уровня сильнее — это уже не лечение: у овера он навсегда остаётся с 35-го. */
	private static final int CHANT_LAG = 15;

	/** Умеет ли он лечить так, чтобы подменить лекаря. */
	static boolean canStandIn(Player phantom)
	{
		return (knownHeal(phantom) != null) || (chant(phantom) != null);
	}

	private static Skill chant(Player phantom)
	{
		final Skill chant = phantom.getKnownSkill(CHANT_OF_LIFE);
		return (chant != null) && (chant.getMagicLevel() >= (phantom.getLevel() - CHANT_LAG)) ? chant : null;
	}

	/**
	 * Лекаря рядом нет, или он не справляется: лечит тот, кто умеет, — профет, шаман, маг новичков. Зовут перед боем и бафами.
	 * @return занят лечением
	 */
	static boolean standIn(Player phantom, long now)
	{
		if (!phantom.isInParty())
		{
			return false;
		}
		final List<Player> members = partyNearby(phantom);
		// Сел отдохнуть или по слову «сядь» — встаёт, только когда кто-то плох.
		final Player worst = standInHurt(phantom, members, phantom.isSitting() ? 50 : 100);
		if (worst == null)
		{
			return false;
		}
		final State state = state(phantom);
		if (casting(state, phantom, now))
		{
			return true;
		}
		// Ждать может: сперва поднять лежачего, если умеет и его никто не взял.
		if ((hpPercent(worst) >= 50) && raises(phantom) && (usable(phantom, RESURRECTION) != null) && members.stream().anyMatch(member -> member.isDead() && !member.isReviveRequested() && !claimedByOther(phantom, member, now)))
		{
			return false;
		}
		if (chant(phantom) != null)
		{
			final Skill chant = usable(phantom, CHANT_OF_LIFE);
			return (chant != null) && !Boolean.FALSE.equals(castAround(phantom, chant, now));
		}
		return castFirst(state, phantom, hpPercent(worst) < 50 ? FAST_HEALS : STRONG_HEALS, null, worst, now);
	}

	/** Ведущему-пешке: пора лечить своих, автобой остановить. */
	static boolean standInCalls(Player phantom)
	{
		return phantom.isInParty() && (standInHurt(phantom, partyNearby(phantom), phantom.isSitting() ? 50 : 100) != null);
	}

	/** @return кого подмене лечить сейчас; {@code null} — это не её дело, лечить нечем или некого. Откат не в счёт: дождётся */
	private static Player standInHurt(Player phantom, List<Player> members, int below)
	{
		if (!PhantomPartyConfig.PHANTOM_PARTY_MIND || !phantom.isInParty() || phantom.isInDuel() || phantom.isInOlympiadMode() || (professionTemplate(phantom) != null) || X10World.inPveEvent(phantom))
		{
			return null;
		}
		final int from = Math.min(below, PhantomStandIn.healsBelow(PhantomPartyRoster.stand(phantom), PhantomPartyRoster.stand(members.stream().filter(member -> !PhantomSecondWindow.visiting(member)).toList())));
		final Skill chant = from == 0 ? null : chant(phantom);
		if ((from == 0) || ((chant != null ? affordable(phantom, CHANT_OF_LIFE) : affordableHeal(phantom)) == null))
		{
			return null;
		}
		Player worst = null;
		double worstHp = from;
		for (Player member : members)
		{
			// Его уже лечит другой, чант на нём висит, до него не достать — следующий.
			if (member.isDead() || (hpPercent(member) >= worstHp) || ((chant != null) && hasBuff(member, chant)) || members.stream().anyMatch(other -> (other != phantom) && (other != member) && !other.isDead() && castingOn(other, member))
				|| ((member != phantom) && !GeoEngine.getInstance().canSeeTarget(phantom, member)))
			{
				continue;
			}
			worst = member;
			worstHp = hpPercent(member);
		}
		return worst;
	}

	// ---------- Бафер в бою ----------

	/**
	 * Певец, танцор и шаман дерутся вместе со всеми, а бафают между ударами: их бафы ложатся на всю пати разом. Prophet дерётся там, где есть бесплатный набор: добавлять ему почти нечего.
	 * Прежние напарники-Prophet и хроники без каталога — как раньше, только саппорт.
	 */
	static boolean fights(Player phantom, PhantomTemplate template)
	{
		return (template != null) && (template.getRole() == PhantomTemplate.Role.BUFFER) && (template.getProfession() == null) && PhantomPartyBuffs.loaded() && !X10World.inPveEvent(phantom)
			&& (PhantomPartyBuffs.knows(phantom) || (template.isHunter() && freeBuffs()));
	}

	/** Кастует или идёт кастовать на своего: ждёт, как в {@link #act}, но не вечно. Удар по врагу сюда не попадает. */
	private static boolean casting(State state, Player phantom, long now)
	{
		if (!phantom.isCastingNow() && !((phantom.getAI().getIntention() == Intention.CAST) && (phantom.getTarget() instanceof Player friend) && phantom.isInParty() && phantom.getParty().containsPlayer(friend)))
		{
			state.castSince = 0;
			return false;
		}
		if (state.castSince == 0)
		{
			state.castSince = now;
		}
		if ((now - state.castSince) <= CAST_WATCHDOG)
		{
			return true;
		}
		phantom.abortCast();
		phantom.getAI().setIntentionActive();
		state.castSince = 0;
		return false;
	}

	/** Дерущийся бафер, врага сейчас нет: «хильни» и «рес», поднять павшего, песни и чанты, одиночные бафы, отдых. */
	private static boolean calmBuffer(Player phantom, long now)
	{
		final State state = state(phantom);
		if (casting(state, phantom, now) || orders(state, phantom, now))
		{
			return true;
		}
		// Отдыхает возле того, за кем идёт: пати может вести друг на другом конце поля.
		final Player owner = PhantomCompanionManager.getInstance().commanderOf(phantom);
		final Party party = phantom.getParty();
		final List<Player> members = partyNearby(phantom);
		return rest(state, phantom, owner != null ? owner : party != null ? party.getLeader() : phantom, attacked(phantom), standInHurt(phantom, members, 50) != null, standInHurt(phantom, members, 100) != null, now) || buff(state, phantom, members, now);
	}

	/** Дерущийся бафер посреди драки: приказ, павший, одна песня или баф между ударами. Сидит по приказу — пусть сидит, сел отдохнуть — встаёт. */
	private static boolean fightingBuffer(Player phantom, long now)
	{
		final State state = state(phantom);
		if (casting(state, phantom, now) || orders(state, phantom, now))
		{
			return true;
		}
		if (phantom.isSitting())
		{
			if (!state.sitOrdered || attacked(phantom))
			{
				phantom.standUp();
			}
			return true;
		}
		final List<Player> members = partyNearby(phantom);
		return raise(state, phantom, members, now) || PhantomPartyBuffs.act(phantom, now) || buffInFight(state, phantom, members, now);
	}

	/** Одиночный баф посреди боя: по просьбе — сразу, на рейд-боссе и поднятому, на котором пусто, — раз в несколько секунд и не из последней маны. */
	private static boolean buffInFight(State state, Player phantom, List<Player> members, long now)
	{
		if (now >= state.refreshUntil)
		{
			if (!phantom.isInParty() || (now < state.fightBuffAt) || (mpPercent(phantom) < OWN_BUFF_MIN_MP))
			{
				return false;
			}
			state.fightBuffAt = now + FIGHT_BUFF_GAP;
			if (!PhantomPartyBuffs.boss(phantom, now) && members.stream().noneMatch(member -> !member.isDead() && (missingBuffs(phantom, member).size() >= BARE)))
			{
				return false;
			}
		}
		if (!mayBuff(phantom, now))
		{
			return false;
		}
		return giveBuffs(state, phantom, members, now);
	}

	/** Бафер держит песни и бафы на своей пати: тогда ману и бережёт. На дуэли, арене, осаде и в одиночку беречь её не для кого. */
	static boolean buffsParty(Player phantom)
	{
		return phantom.isInParty() && !phantom.isInDuel() && !phantom.isOnEvent() && !phantom.isInOlympiadMode() && !PhantomSiege.getInstance().inBattle(phantom);
	}

	/** Лидер рейда, похода в Rift или Камалоку: его ведут они, а бафает он сам. */
	static boolean huntBuffs(Player player, long now)
	{
		return huntBuffs(player, PhantomData.getInstance().getTemplate(player.getName()), now);
	}

	/**
	 * Бафер на своём каче: одиночка держит на себе две песни, лидер пати бафает своих. Зовёт {@code PhantomHunterManager} на споте.
	 * @return занят
	 */
	static boolean huntBuffs(Player player, PhantomTemplate template, long now)
	{
		if ((template == null) || (template.getRole() != PhantomTemplate.Role.BUFFER) || !PhantomPartyBuffs.loaded() || player.isSitting() || player.isCastingNow() || PhantomFarLife.getInstance().isFar(player))
		{
			return false;
		}
		if (player.isInCombat())
		{
			return player.isInParty() ? fightingBuffer(player, now) : PhantomPartyBuffs.act(player, now);
		}
		final boolean calm = !player.isMoving();
		// Бой кончился, а кто-то лежит: ведущий поднимает сам, больше некому.
		return (calm && player.isInParty() && raise(state(player), player, partyNearby(player), now)) || (calm && PhantomPartyBuffs.act(player, now)) || (calm && player.isInParty() && (mpPercent(player) >= OWN_BUFF_MIN_MP) && giveBuffs(state(player), player, partyNearby(player), now));
	}

	/**
	 * Каст вокруг себя: песня, чант, Pa'agrio. Цель боя остаётся прежней.
	 * @return начал; {@code null} — ещё только встаёт
	 */
	static Boolean castAround(Player phantom, Skill skill, long now)
	{
		if (phantom.isSitting())
		{
			phantom.standUp();
			return null;
		}
		final State state = state(phantom);
		final WorldObject previous = phantom.getTarget();
		final boolean started = cast(state, phantom, skill, phantom, now);
		phantom.setTarget(previous);
		return started;
	}

	/** Хилер бафает пати тем, что умеет: по просьбе («бафни», оплаченный баф) — сразу, сам — пока его не бьют и маны хватит на хил. */
	private static boolean healerBuffs(State state, Player phantom, List<Player> members, boolean attacked, long now)
	{
		if (!mayBuff(phantom, now))
		{
			return false;
		}
		PhantomPartyBuffs.supply(phantom);
		return ((now < state.refreshUntil) || (!attacked && (mpPercent(phantom) >= OWN_BUFF_MIN_MP))) && giveBuffs(state, phantom, members, now);
	}

	/**
	 * Твинк-баффер забежал обкастовать ({@link PhantomSecondWindow}): чанты своей пати, одиночные бафы — кому скажут, хоть он с ними и не в пати. На себя ману не тратит.
	 * @return начал каст, встаёт или идёт к тому, кого бафает
	 */
	static boolean visit(Player phantom, List<Player> people, long now)
	{
		// Второй раз за баф, который спадёт через минуту после его ухода, он не придёт: перекидывает сразу.
		final State state = state(phantom);
		state.early = PhantomVisitModel.FADES;
		PhantomPartyBuffs.early(phantom, PhantomVisitModel.FADES);
		return (phantom.isInParty() && PhantomPartyBuffs.act(phantom, now)) || giveInOrder(state, phantom, people, now);
	}

	/** Этому человеку не хватает того, что умеет баффер, — хватило бы маны, руды и отката. */
	static boolean owes(Player buffer, Player member)
	{
		if (buffer.isInParty() && PhantomPartyBuffs.canHelp(buffer, member))
		{
			return true;
		}
		for (int skillId : buffsFor(buffer, member))
		{
			final Skill skill = outclassed(buffer, member, skillId) ? null : knownSupportSkill(buffer, skillId);
			if ((skill != null) && reaches(buffer, member, skill) && !covered(member, skill, state(buffer).early))
			{
				return true;
			}
		}
		return false;
	}

	/** Баф ложится на этого человека по правилам самого умения: чужому пати-баф не достанется. */
	private static boolean reaches(Player buffer, Player member, Skill skill)
	{
		return (member == buffer) || (!selfOnly(skill) && ((buffer.isInParty() && (buffer.getParty() == member.getParty())) || !skill.getTargetType().name().startsWith("PARTY")));
	}

	/** Главного бафа — хаста воину, каста магу — нет, или он кончится за столько секунд. */
	static boolean buffFades(Player member, int seconds)
	{
		final AbnormalType type = PhantomHunterOutfit.caster(member) ? AbnormalType.CASTING_TIME_DOWN : AbnormalType.ATTACK_TIME_DOWN;
		if (slotBlocked(member, type))
		{
			return false;
		}
		final BuffInfo info = PhantomCompat.buffByAbnormal(member, type);
		return (info == null) || ((info.getSkill().getAbnormalTime() > 0) && (info.getTime() <= seconds));
	}

	/** Чего из своих бафов нет на ком-то из пати — один каст; себе — в конце. */
	private static boolean giveBuffs(State state, Player phantom, List<Player> members, long now)
	{
		final List<Player> order = new ArrayList<>(members);
		order.remove(phantom);
		order.add(phantom);
		return giveInOrder(state, phantom, order, now);
	}

	private static boolean giveInOrder(State state, Player phantom, List<Player> order, long now)
	{
		for (Player member : order)
		{
			if (member.isDead())
			{
				continue;
			}

			for (int skillId : buffsFor(phantom, member))
			{
				if (outclassed(phantom, member, skillId))
				{
					continue;
				}

				final Skill skill = usable(phantom, skillId);
				if ((skill == null) || !reaches(phantom, member, skill) || !needsBuff(state, member, skill, now))
				{
					continue;
				}
				// Не видно и не подойти: бафает остальных.
				if ((member != phantom) && !reachable(state, phantom, member, now))
				{
					break;
				}

				if (cast(state, phantom, skill, member, now))
				{
					// Встаёт или ещё идёт к нему: баф не наложен, это не попытка.
					if (state.castSince != now)
					{
						return true;
					}
					final long key = ((long) member.getObjectId() << 32) | skillId;
					final long[] attempt = state.buffAttempts.computeIfAbsent(key, k -> new long[2]);
					attempt[0]++;
					attempt[1] = now + (attempt[0] >= 3 ? BUFF_GIVE_UP : BUFF_SETTLE);
					if (now < state.refreshUntil)
					{
						state.refreshed.add(key);
					}
					return true;
				}
			}
		}

		// Перекидывать по приказу «бафни» больше нечего.
		state.refreshUntil = 0;
		return false;
	}

	private static PhantomTemplate professionTemplate(Player phantom)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		return (template != null) && (template.getProfession() != null) ? template : null;
	}

	/** Клеймо ослабляет защиту от магии и ближнего оружия у цели, с которой уже дерётся пати. */
	static boolean applyStigma(Player phantom, Skill skill, Monster enemy, long now)
	{
		return skill.isDebuff() && (mpPercent(phantom) >= SMITE_MIN_MP) && (hpPercent(enemy) > 30)
			&& ProfessionDebuffs.ready(phantom, skill, enemy, now)
			&& PhantomCompanionManager.inReach(phantom, enemy, phantom.getMagicalAttackRange(skill))
			&& castDebuff(phantom, skill, enemy, now);
	}

	private static boolean castDebuff(Player phantom, Skill skill, Monster enemy, long now)
	{
		if (!cast(state(phantom), phantom, skill, enemy, now))
		{
			return false;
		}
		ProfessionDebuffs.started(phantom, skill, enemy, now);
		return true;
	}

	/** Саппорт расходует ману на атаки, когда ближайшим участникам пати не требуется лечение. */
	static boolean canAssistAttack(Player phantom)
	{
		return (mpPercent(phantom) >= SMITE_MIN_MP) && !someoneBelow(partyNearby(phantom), PACE_HEAL_HP);
	}

	private static boolean professionGroupSupport(State state, Player phantom, long now)
	{
		final Skill barrier = usable(phantom, PAAGRIO_TOUCH);
		if ((barrier != null) && canAutoBuff(phantom) && hasSkillSupply(phantom, barrier)
			&& needsBarrier(phantom, barrier) && cast(state, phantom, barrier, phantom, now))
		{
			return true;
		}

		final Skill healing = usable(phantom, CHANT_OF_HEALING);
		if ((healing != null) && hasSkillSupply(phantom, healing)
			&& needsGroupRecovery(phantom, healing, true) && cast(state, phantom, healing, phantom, now))
		{
			return true;
		}
		final Skill rescue = usable(phantom, LIFE_RESCUE);
		if (rescue != null)
		{
			final Map<Player, Double> pending = PhantomCompat.professionPendingRecovery(phantom).hpPercent();
			final Player recipient = partyNearby(phantom).stream().filter(ally -> !ally.isAlikeDead() && !hasBuff(ally, rescue) &&
				(pending.getOrDefault(ally, hpPercent(ally)) < PACE_HEAL_HP) && PhantomCompanionManager.inReach(phantom, ally, phantom.getMagicalAttackRange(rescue)))
				.min(Comparator.comparingDouble(ally -> pending.getOrDefault(ally, hpPercent(ally)))).orElse(null);
			if ((recipient != null) && cast(state, phantom, rescue, recipient, now))
			{
				return true;
			}
		}

		// В Essence книга Лекарства Паагрио удаляет старое умение из дерева профессии.
		final Skill cure = usable(phantom, PAAGRIO_CURE);
		if ((cure != null) && hasSkillSupply(phantom, cure) && needsGroupRecovery(phantom, cure, true)
			&& cast(state, phantom, cure, phantom, now))
		{
			return true;
		}
		final Skill honor = usable(phantom, PAAGRIO_HONOR);
		return (honor != null) && needsGroupRecovery(phantom, honor, false) && cast(state, phantom, honor, phantom, now);
	}

	static List<Integer> professionRecoverySkills(Player phantom)
	{
		final List<Integer> ids = new ArrayList<>();
		for (int id : new int[]{RESTORE_LIFE, LIFE_RESCUE, CHAIN_HEAL, 1552, 47241, 1426, 47242, TRANQUILITY, ADVANCED_CLEANSE, EVA_SERENADE, EVA_NOCTURNE, REMOVE})
		{
			ids.add(PhantomCompat.professionSkillId(phantom, id));
		}
		return ids;
	}

	static boolean hasSkillSupply(Player phantom, Skill skill)
	{
		return (skill.getItemConsumeCount() <= 0)
			|| (phantom.getInventory().getInventoryItemCount(skill.getItemConsumeId(), -1) >= skill.getItemConsumeCount());
	}

	private static boolean needsGroupRecovery(Player phantom, Skill skill, boolean healsHp)
	{
		final Map<Player, Double> pending = healsHp ? PhantomCompat.professionPendingRecovery(phantom).hpPercent() : Map.of();
		int wounded = 0;
		for (Player ally : PhantomCompat.professionAreaRecipients(phantom, skill))
		{
			final double hp = pending.getOrDefault(ally, hpPercent(ally));
			if (healsHp && (hp < 35))
			{
				return true;
			}
			final boolean lowCp = (ally.getMaxCp() > 0) && (ally.getCurrentCp() < (ally.getMaxCp() * 0.6));
			if ((lowCp || (healsHp && (hp < 70))) && (++wounded >= 2))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean needsBarrier(Player phantom, Skill skill)
	{
		final List<Player> recipients = PhantomCompat.professionAreaRecipients(phantom, skill);
		int wounded = 0;
		for (Player ally : recipients)
		{
			final boolean lowCp = ally.isInCombat() && (ally.getMaxCp() > 0) && (ally.getCurrentCp() < (ally.getMaxCp() * 0.6));
			if ((ally.getEffectList().getBuffInfoBySkillId(PAAGRIO_BARRIER) == null) && ((hpPercent(ally) < 70) || lowCp) && (++wounded >= 2))
			{
				return true;
			}
		}
		final Set<Player> threatened = new HashSet<>();
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, skill.getAffectRange() + DANGER_RANGE))
		{
			if (monster.isAlikeDead() || (monster.getInstanceId() != phantom.getInstanceId())
				|| (monster.getAI().getIntention() != Intention.ATTACK))
			{
				continue;
			}
			final Creature target = PhantomCompat.attackTarget(monster);
			if ((target instanceof Player ally) && recipients.contains(ally)
				&& (ally.getEffectList().getBuffInfoBySkillId(PAAGRIO_BARRIER) == null)
				&& (monster.calculateDistance2D(ally) <= DANGER_RANGE) && threatened.add(ally)
				&& ((threatened.size() >= 2) || (hpPercent(ally) < 50)))
			{
				return true;
			}
		}
		return false;
	}

	/** Книжная аура барда действует короче личного бафа. Обновляем её штатным кастом, когда союзникам она нужна. */
	private static boolean bardPartyAura(Player phantom, PhantomTemplate template, long now)
	{
		return (template != null) && (template.getProfession() != null) && "BARD".equals(template.getProfession().group()) && bardPartyAura(phantom, now, null);
	}

	private static boolean bardPartyAura(Player phantom, long now, Set<Integer> selected)
	{
		if (phantom.isCastingNow() || phantom.isSitting() || X10World.inPveEvent(phantom) || !mayBuff(phantom, now))
		{
			return false;
		}
		final var party = phantom.getParty();
		if (party == null)
		{
			return false;
		}
		final State state = state(phantom);
		settleBuff(state, phantom, now);
		final boolean manual = now < state.refreshUntil;
		for (PartyAura aura : PhantomCompat.professionBardAuras(phantom))
		{
			final Skill skill = usable(phantom, aura.source().getId());
			if ((skill == null) || ((selected != null) && !selected.contains(skill.getId())) || !hasSkillSupply(phantom, skill))
			{
				continue;
			}
			final List<Player> recipients = PhantomCompat.professionAreaRecipients(phantom, aura.effect()).stream()
				.filter(ally -> (ally != phantom) && party.containsPlayer(ally)).toList();
			final int effectId = aura.effect().getId();
			final boolean missing = recipients.stream().anyMatch(ally -> manual
				? !state.refreshed.contains(((long) ally.getObjectId() << 32) | effectId)
				: auraFades(ally.getEffectList().getBuffInfoBySkillId(effectId), phantom.isInCombat()));
			if (!missing || !PhantomCompat.professionBuffFits(phantom, skill) ||
				recipients.stream().anyMatch(ally -> !PhantomCompat.professionBuffFits(ally, aura.effect())))
			{
				continue;
			}
			final var previousTarget = phantom.getTarget();
			if (cast(state, phantom, skill, phantom, now))
			{
				buffStarted(state, phantom, skill, null, manual ? recipients.stream().map(ally -> ((long) ally.getObjectId() << 32) | effectId).toList() : List.of());
				return true;
			}
			phantom.setTarget(previousTarget);
		}
		return false;
	}

	/** Ауры на восемь секунд обновлять заранее незачем, долгую песню — за минуту до конца, пока нет боя. */
	private static boolean auraFades(BuffInfo aura, boolean fight)
	{
		return (aura == null) || (!fight && (aura.getSkill().getAbnormalTime() > REBUFF_SECONDS) && (aura.getTime() <= REBUFF_SECONDS));
	}

	/** Каст бафа профессии начат: пока он не дойдёт до конца, попытка и отметка приказа «бафни» — под вопросом. */
	private static void buffStarted(State state, Player phantom, Skill skill, long[] attempt, List<Long> refreshed)
	{
		state.refreshed.addAll(refreshed);
		// Мгновенный каст уже кончился, оборвать его нельзя.
		final boolean going = phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST);
		state.buffCast = going && PhantomCompat.watchProfessionCasts(phantom, finished ->
		{
			final State own = state(phantom);
			final BuffCast cast = own.buffCast;
			if ((cast != null) && (cast.skillId() == finished.getId()))
			{
				own.buffCast = null;
			}
		}) ? new BuffCast(skill.getId(), attempt, refreshed) : null;
	}

	/** Прошлый баф оборвали (удар, телепорт, отход, цель ушла из дальности): это не попытка, и по приказу он не наложен. Три настоящие неудачи откладывают баф на десять минут. */
	private static void settleBuff(State state, Player phantom, long now)
	{
		final BuffCast cast = state.buffCast;
		if ((cast == null) || phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST))
		{
			return;
		}
		state.buffCast = null;
		if (cast.attempt() != null)
		{
			cast.attempt()[0] = Math.max(0, cast.attempt()[0] - 1);
			cast.attempt()[1] = now;
		}
		cast.refreshed().forEach(state.refreshed::remove);
	}

	static boolean routineBuffs(Player phantom, PhantomTemplate template, long now)
	{
		if (fights(phantom, template))
		{
			return calmBuffer(phantom, now);
		}
		if ((template == null) || (template.getProfession() == null) || phantom.isSitting() || phantom.isCastingNow() || !mayBuff(phantom, now))
		{
			return false;
		}
		final var party = phantom.getParty();
		// Лидер далеко: сперва догнать, бафы нужны и ему.
		if ((party == null) || PhantomCompanionManager.getInstance().leftBehind(phantom))
		{
			return false;
		}
		if (bardPartyAura(phantom, template, now))
		{
			return true;
		}
		return routineBuffs(phantom, now, null);
	}

	/** Плановые бафы персонажа аккаунта ограничены выбранными владельцем умениями. */
	static boolean accountBuffs(Player phantom, Set<Integer> selected, long now)
	{
		return !selected.isEmpty() && !phantom.isSitting() && !phantom.isCastingNow() && mayBuff(phantom, now)
			&& (bardPartyAura(phantom, now, selected) || routineBuffs(phantom, now, selected));
	}

	/** Реальный персонаж лечит и снимает дебафы по той же тактике, что напарник по профессии. */
	static boolean accountRecovery(Player phantom, PhantomTemplate.Role role, long now)
	{
		final State state = state(phantom);
		final List<Player> members = partyNearby(phantom);
		if (role == PhantomTemplate.Role.HEALER)
		{
			final Skill recharge = usable(phantom, RAPID_RECHARGE);
			if ((mpPercent(phantom) < 35) && !needsHealer(phantom, members, 50) && (recharge != null) && hasSkillSupply(phantom, recharge) && cast(state, phantom, recharge, phantom, now))
			{
				return true;
			}
			return healNormally(state, phantom, members, now);
		}
		if (role == PhantomTemplate.Role.BUFFER)
		{
			// Лечение бафером работает по тем же раненым и ожидаемым кастам, что лечение хилером.
			return professionGroupSupport(state, phantom, now) ||
				(needsHealer(phantom, members, PACE_HEAL_HP) && healNormally(state, phantom, members, now)) ||
				cure(state, phantom, members, true, now) || raise(state, phantom, members, now);
		}
		return standIn(phantom, now);
	}

	private static boolean routineBuffs(Player phantom, long now, Set<Integer> selected)
	{
		final var party = phantom.getParty();
		if (party == null)
		{
			return false;
		}
		if (phantom.isInCombat())
		{
			return false;
		}
		final State state = state(phantom);
		settleBuff(state, phantom, now);
		final List<Skill> known = new ArrayList<>(phantom.getAllSkills());
		known.sort(Comparator.comparing((Skill skill) -> !PROFESSION_BUFF_PRIORITY.contains(skill.getId())).thenComparingInt(Skill::getId));
		for (Skill skill : known)
		{
			if (((selected != null) && !selected.contains(skill.getId())) || (PhantomCompat.professionSkillId(phantom, skill.getId()) != skill.getId()))
			{
				continue;
			}
			final BuffTarget scope = PhantomCompat.professionBuffTarget(phantom, skill);
			if ((scope == BuffTarget.NONE) || (usable(phantom, skill.getId()) == null))
			{
				continue;
			}
			if (scope == BuffTarget.SELF)
			{
				if (applyRoutineBuff(state, phantom, skill, scope, phantom, phantom, now))
				{
					return true;
				}
				continue;
			}
			if (scope == BuffTarget.AREA)
			{
				for (Player ally : PhantomCompat.professionAreaRecipients(phantom, skill))
				{
					if (applyRoutineBuff(state, phantom, skill, scope, ally, phantom, now))
					{
						return true;
					}
				}
				continue;
			}
			final int range = skill.getCastRange();
			for (Player ally : party.getMembers())
			{
				if (!ally.isAlikeDead() && (ally.getInstanceId() == phantom.getInstanceId()) &&
					((ally == phantom) || ((range > 0) && phantom.isInsideRadius3D(ally, range))) &&
					((ally == phantom) || GeoEngine.getInstance().canSeeTarget(phantom, ally)) && applyRoutineBuff(state, phantom, skill, scope, ally, ally, now))
				{
					return true;
				}
			}
		}
		// Приказ «бафни» живёт до своего срока: часть бафов сейчас в откате, а в городе без приказа их уже не наложить. Дважды на одного не кладёт state.refreshed.
		return false;
	}

	private static boolean applyRoutineBuff(State state, Player phantom, Skill skill, BuffTarget scope, Player ally, Player target, long now)
	{
		final long key = ((long) ally.getObjectId() << 32) | skill.getId();
		final BuffInfo effect = ally.getEffectList().getBuffInfoBySkillId(skill.getId());
		final boolean manual = now < state.refreshUntil;
		final boolean refresh = (effect != null) && manual && !state.refreshed.contains(key);
		// За минуту до конца перекидывает заранее: в бою плановых бафов нет, и кончившийся посреди драки не вернулся бы.
		final boolean fades = (effect != null) && (effect.getTime() <= REBUFF_SECONDS);
		if ((manual && state.refreshed.contains(key)) || (!refresh && !fades && hasBuff(ally, skill)))
		{
			state.buffAttempts.remove(key);
			return false;
		}
		if (!PhantomCompat.professionBuffFits(ally, skill) || ((scope == BuffTarget.AREA) &&
			PhantomCompat.professionAreaRecipients(phantom, skill).stream().anyMatch(recipient -> !PhantomCompat.professionBuffFits(recipient, skill))))
		{
			return false;
		}
		final long[] attempt = state.buffAttempts.computeIfAbsent(key, id -> new long[2]);
		if (now < attempt[1])
		{
			return false;
		}
		attempt[0]++;
		attempt[1] = now + (attempt[0] >= 3 ? BUFF_GIVE_UP : BUFF_SETTLE);
		final var previousTarget = phantom.getTarget();
		if (cast(state, phantom, skill, target, now))
		{
			final List<Long> refreshed = new ArrayList<>();
			if (manual)
			{
				refreshed.add(key);
				if (scope == BuffTarget.AREA)
				{
					for (Player recipient : PhantomCompat.professionAreaRecipients(phantom, skill))
					{
						refreshed.add(((long) recipient.getObjectId() << 32) | skill.getId());
					}
				}
			}
			buffStarted(state, phantom, skill, attempt, refreshed);
			return true;
		}
		phantom.setTarget(previousTarget);
		return false;
	}

	/** Ситуационные усиления профессии в бою. */
	static boolean combatBuff(Player phantom, PhantomTemplate template, Creature enemy, long now)
	{
		if ((template.getProfession() == null) && lowHpCombatBuff(phantom, enemy, now))
		{
			return true;
		}
		if (fights(phantom, template))
		{
			return fightingBuffer(phantom, now);
		}
		if (bardPartyAura(phantom, template, now))
		{
			return true;
		}
		if ((template.getProfession() == null) || phantom.isSitting() || phantom.isCastingNow() || phantom.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		return situationalCombatBuff(phantom, enemy, now);
	}

	/** Кратковременные усиления выбираются по обстоятельствам боя. */
	static boolean situationalCombatBuff(Player phantom, Creature enemy, long now)
	{
		if (phantom.isSitting() || phantom.isCastingNow() || phantom.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		if (lowHpCombatBuff(phantom, enemy, now))
		{
			return true;
		}
		final var previousTarget = phantom.getTarget();
		for (int skillId : PhantomCompat.professionCombatBuffs(phantom))
		{
			final Skill skill = usable(phantom, skillId);
			if ((skill == null) || !hasSkillSupply(phantom, skill))
			{
				continue;
			}
			final Player recipient = PhantomCompat.professionCombatBuffTarget(phantom, skill, enemy);
			if ((recipient != null) && !hasBuff(recipient, skill) && cast(state(phantom), phantom, skill, recipient, now))
			{
				return true;
			}
			phantom.setTarget(previousTarget);
		}
		return false;
	}

	static boolean lowHpCombatBuff(Player phantom, Creature enemy, long now)
	{
		if ((enemy == null) || enemy.isAlikeDead() || phantom.isSitting() || phantom.isCastingNow() || phantom.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		final Skill skill = PhantomLowHpCombat.readyBuff(phantom);
		if (skill == null)
		{
			return false;
		}
		final var previousTarget = phantom.getTarget();
		if (cast(state(phantom), phantom, skill, phantom, now))
		{
			return true;
		}
		phantom.setTarget(previousTarget);
		return false;
	}

	private static boolean needsBuff(State state, Player member, Skill skill, long now)
	{
		final long key = ((long) member.getObjectId() << 32) | skill.getId();
		if (covered(member, skill, state.early) && !refreshing(state, member, skill, key, now))
		{
			state.buffAttempts.remove(key);
			return false;
		}

		final long[] attempt = state.buffAttempts.get(key);
		return (attempt == null) || (now >= attempt[1]);
	}

	/**
	 * Приказ «бафни»: висящий свой баф перекидывается заново, один раз на цель за приказ. Чужой баф того же типа не трогаем.
	 */
	private static boolean refreshing(State state, Player member, Skill skill, long key, long now)
	{
		if ((now >= state.refreshUntil) || state.refreshed.contains(key))
		{
			return false;
		}

		final BuffInfo info = PhantomCompat.buffByAbnormal(member, skill.getAbnormalType());
		return (info != null) && (info.getSkill().getId() == skill.getId());
	}

	/**
	 * Баф этого типа уже висит: свой — пока не подходит к концу, чужой (другой скилл того же типа, например с баффера в городе) — пока не спадёт. Improved Combat и Improved Condition закрывают свои слоты.
	 */
	static boolean covered(Player member, Skill skill)
	{
		return covered(member, skill, 0);
	}

	/** @param early {@link State#early}: тогда и чужой баф, который кончается, меняют на свой, если он не слабее */
	private static boolean covered(Player member, Skill skill, int early)
	{
		final AbnormalType type = skill.getAbnormalType();
		final BuffInfo info = type == AbnormalType.NONE ? member.getEffectList().getBuffInfoBySkillId(skill.getId()) : PhantomCompat.buffByAbnormal(member, type);
		if (info != null)
		{
			final boolean lasts = info.getTime() > Math.max(REBUFF_SECONDS, Math.min(early, skill.getAbnormalTime() / 2));
			if (lasts || ((info.getSkill().getId() != skill.getId()) && ((early <= 0) || (info.getSkill().getAbnormalLevel() > skill.getAbnormalLevel()))))
			{
				return true;
			}
		}
		return slotBlocked(member, type);
	}

	private static boolean slotBlocked(Player member, AbnormalType type)
	{
		if (BLOCKED_BY_IMPROVED_COMBAT.contains(type) && (PhantomCompat.buffByAbnormal(member, AbnormalType.IMPROVE_PA_PD_UP) != null))
		{
			return true;
		}
		return (BLOCKED_BY_IMPROVED_CONDITION.contains(type) && (PhantomCompat.buffByAbnormal(member, AbnormalType.IMPROVE_HP_MP_UP) != null)) || PhantomPartyBuffs.blocked(member, type);
	}

	// ---------- Отдых ----------

	/** Сесть на MP хилер может, когда лечить некого или нечем; уже сидит — встаёт только ради тяжёлого ({@code urgent}). */
	private static boolean stillHurt(Player phantom, PhantomTemplate.Role role, List<Player> members)
	{
		final int healAt = PhantomStyle.healAt(phantom);
		return (role == PhantomTemplate.Role.HEALER) && !phantom.isSitting() && needsHealer(phantom, members, healAt > 0 ? healAt : PACE_HEAL_HP) && (usableHeal(phantom) != null);
	}

	/**
	 * @param attacked мобы бьют его самого ({@link #attacked}): под ударами не сидит
	 * @param urgent кто-то плох: сидящий встаёт
	 * @param wanted кого-то пора лечить, и есть чем: в общей паузе не садится
	 */
	private static boolean rest(State state, Player phantom, Player owner, boolean attacked, boolean urgent, boolean wanted, long now)
	{
		final double mp = mpPercent(phantom);
		// В общей паузе (раздел 4.220) садится раньше обычного, зато встаёт вместе со всеми, а не ждёт почти полной маны.
		final boolean paused = PhantomPartyMind.state(owner, now) == PhantomPartyMind.State.PAUSE;
		final boolean far = phantom.calculateDistance2D(owner) > REST_LEASH;
		if (far)
		{
			state.sitOrdered = false;
		}

		if (phantom.isSitting())
		{
			// По приказу «сядь» сидит и с полным MP.
			if (attacked || urgent || far || (now < state.noRestUntil) || ((state.restInPause ? !paused || wanted : mp >= REST_UNTIL_MP) && !state.sitOrdered))
			{
				phantom.standUp();
				state.restAnnounced = false;
			}
			return true;
		}

		if (now < state.noRestUntil)
		{
			return false;
		}

		final boolean inPause = paused && !wanted && (mp >= REST_BELOW_MP) && (mp < PhantomPartyMind.HEALER_READY) && !state.sitOrdered;
		if (((mp < REST_BELOW_MP) || state.sitOrdered || inPause) && !attacked && !urgent && !phantom.isInCombat() && !phantom.isMoving() && (phantom.calculateDistance2D(owner) <= (state.sitOrdered ? REST_LEASH : REST_OWNER_RANGE)))
		{
			phantom.sitDown();
			state.restInPause = inPause;
			if (!state.restAnnounced && !inPause)
			{
				state.restAnnounced = true;
				if (!state.sitOrdered)
				{
					PhantomChat.getInstance().event(phantom, owner, PhantomChat.Event.REST, "у тебя кончается MP (" + (int) mp + "%), ты садишься отдохнуть", "сяду на мп");
				}
			}
			return true;
		}
		return false;
	}

	// ---------- Общее ----------

	/** Дальность одиночного хила, бафа и реса: к кому не подойти, но досюда достаёт, тот не потерян. */
	private static final int HEAL_REACH = 600;
	private static final int BUFF_REACH = 400;

	/** Идти ли к тому, кого не видно: не дольше {@link #CAST_WATCHDOG}, потом столько же вдвойне — остальные, иначе недоступный держал бы саппорта при себе. */
	private static boolean aroundCorner(State state, int target, long now)
	{
		state.corners.values().removeIf(walk -> (now - walk[1]) > (2 * CAST_WATCHDOG));
		final long[] walk = state.corners.computeIfAbsent(target, id -> new long[]
		{
			0,
			now,
			0
		});
		if (walk[2] == 0)
		{
			// Считается сама ходьба: пока лечил другого, срок не идёт.
			walk[0] += Math.min(now - walk[1], 2000);
			walk[1] = now;
			walk[2] = walk[0] > CAST_WATCHDOG ? now : 0;
		}
		return walk[2] == 0;
	}

	/** К нему уже ходил и не дошёл: пока не выйдет срок, лечить тех, кого видно. */
	private static boolean gaveUp(State state, Creature target, long now)
	{
		final long[] walk = state.corners.get(target.getObjectId());
		return (walk != null) && (walk[2] != 0) && ((now - walk[2]) <= (2 * CAST_WATCHDOG));
	}

	/** Видно, но не подойти: обрыв, забор. Срок ведёт Эпилог (0512, ключ со знаком минус); подошёл сам — помощь сразу. */
	private static boolean cutOff(State state, Player phantom, Creature target, int range, long now)
	{
		final long[] walk = state.corners.get(-target.getObjectId());
		return (walk != null) && (walk[2] != 0) && ((now - walk[2]) <= (2 * CAST_WATCHDOG)) && !PhantomCompanionManager.inReach(phantom, target, range);
	}

	/** Есть смысл браться: его видно или к нему можно подойти — не велено стоять, и ещё не сдался. */
	private static boolean reachable(State state, Player phantom, Creature target, long now)
	{
		if (cutOff(state, phantom, target, BUFF_REACH, now))
		{
			return false;
		}
		return GeoEngine.getInstance().canSeeTarget(phantom, target) || (!PhantomCompanionManager.getInstance().stays(phantom) && !gaveUp(state, target, now));
	}

	/** Кому хил нужнее: у кого меньше HP, но к тому, кого не видно, ещё идти — видимый тяжёлый раньше него. */
	private static boolean worse(double hp, boolean hidden, double worstHp, boolean worstHidden)
	{
		return (hp < worstHp) ? !hidden || worstHidden || (worstHp >= 50) : !hidden && worstHidden && (hp < 50);
	}

	/** «Ресаю» — когда каст начался, а не на каждом шаге к павшему. */
	private static void sayRes(State state, Player phantom, Player dead, long now)
	{
		if (state.castSince == now)
		{
			partySay(phantom, "ресаю " + dead.getName());
		}
	}

	/** Действует только на самого кастующего, соратнику не поможет (бафы Essence). */
	private static boolean selfOnly(Skill skill)
	{
		return "SELF".equals(skill.getTargetType().name()) && (skill.getAffectRange() <= 0);
	}

	private static boolean cast(State state, Player phantom, Skill skill, Creature target, long now)
	{
		if (skill == null || (X10World.inPveEvent(phantom) && target instanceof Player ally
			&& !X10World.pveAllies(phantom, SUPPORT_RANGE).contains(ally)))
		{
			return false;
		}

		// За углом каст срывается, и саппорт стоял на месте: к своему он подходит сам, как на Эпилоге. Дальность добирает ИИ.
		if ((target instanceof Player) && (target != phantom) && !phantom.isSitting() && !PhantomCompat.isSelfTarget(skill))
		{
			if (GeoEngine.getInstance().canSeeTarget(phantom, target))
			{
				state.corners.remove(target.getObjectId());
			}
			// Велено стоять — стоит.
			else if (!PhantomCompanionManager.getInstance().stays(phantom) && aroundCorner(state, target.getObjectId(), now))
			{
				phantom.setRunning();
				phantom.getAI().setIntentionFollow(target);
				state.castSince = 0;
				return true;
			}
		}

		// Рес по трупу — через замок SupportResurrection (механизм сопровождающего Эпилога): второй каст по тому же трупу не начнётся.
		// На Эпилоге этого нет (coreResLock = false): там свой путь из 0512.
		if (PhantomCompat.coreResLock() && (target instanceof Player) && ((Player) target).isDead())
		{
			if (phantom.isSitting())
			{
				phantom.standUp();
				return true;
			}
			phantom.setTarget(target);
			if (SupportResurrection.useMagic(phantom, skill, target))
			{
				state.castSince = now;
				return true;
			}
			return false;
		}

		if (phantom.isSitting())
		{
			phantom.standUp();
			return true;
		}

		phantom.setTarget(PhantomCompat.isSelfTarget(skill) ? phantom : target);
		if (PhantomCompat.useMagic(phantom, skill, false, false))
		{
			state.castSince = now;
			return true;
		}
		return false;
	}

	/**
	 * Хил по порядку: скилл сорвался на условиях — следующий, а не пустой тик посреди боя (раздел 4.119). Без {@code HunterCombatFixes} — только первый годный.
	 * @return начал каст
	 */
	private static boolean castFirst(State state, Player phantom, int[] skillIds, Integer skip, Creature target, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_COMBAT_FIXES)
		{
			return cast(state, phantom, firstUsable(phantom, skillIds, skip), target, now);
		}
		for (int skillId : skillIds)
		{
			if (((skip == null) || (skip != skillId)) && cast(state, phantom, usable(phantom, skillId), target, now))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * @return выученный скилл, который можно кастовать прямо сейчас (не на откате, хватает MP), или {@code null}
	 */
	static Skill usable(Player phantom, int skillId)
	{
		final Skill skill = knownSupportSkill(phantom, skillId);
		if ((skill == null) || phantom.isSkillDisabled(skill) || (phantom.getCurrentMp() < (skill.getMpConsume() + skill.getMpInitialConsume())))
		{
			return null;
		}
		return skill;
	}

	private static Skill knownSupportSkill(Player phantom, int skillId)
	{
		final int actualId = PhantomCompat.professionSkillId(phantom, skillId);
		return phantom.getKnownSkill(actualId);
	}

	private static Skill firstUsable(Player phantom, int[] skillIds, Integer skip)
	{
		for (int skillId : skillIds)
		{
			if ((skip != null) && (skip == skillId))
			{
				continue;
			}

			final Skill skill = usable(phantom, skillId);
			if (skill != null)
			{
				return skill;
			}
		}
		return null;
	}

	// ---------- Помощь живому рядом («Разум 2.0», шаг 6, {@link PhantomNear}) ----------

	/**
	 * @return выученный одиночный хил (откат и MP не важны) или {@code null} — не умеет
	 */
	static Skill knownHeal(Player phantom)
	{
		final Skill skill = known(phantom, STRONG_HEALS);
		return skill != null ? skill : known(phantom, FAST_HEALS);
	}

	/**
	 * @return одиночный хил, который можно кастовать сейчас, сильные первыми, или {@code null}
	 */
	static Skill usableHeal(Player phantom)
	{
		final Skill skill = firstUsable(phantom, STRONG_HEALS, null);
		return skill != null ? skill : firstUsable(phantom, FAST_HEALS, null);
	}

	/**
	 * @return выученный скилл, на который хватает MP (откат не важен: дождётся), или {@code null}
	 */
	static Skill affordable(Player phantom, int skillId)
	{
		final Skill skill = knownSupportSkill(phantom, skillId);
		return (skill == null) || (phantom.getCurrentMp() < (phantom.getStat().getMpConsume(skill) + phantom.getStat().getMpInitialConsume(skill))) ? null : skill;
	}

	/**
	 * @return одиночный хил, на который хватает MP (откат не важен), сильные первыми, или {@code null}
	 */
	static Skill affordableHeal(Player phantom)
	{
		for (int[] heals : new int[][]
		{
			STRONG_HEALS,
			FAST_HEALS
		})
		{
			for (int skillId : heals)
			{
				final Skill skill = affordable(phantom, skillId);
				if (skill != null)
				{
					return skill;
				}
			}
		}
		return null;
	}

	/**
	 * @return бафы из таблиц саппорта (воину или магу — по цели), которые охотник может кинуть сейчас и которых на цели нет; по приоритету таблицы
	 */
	static List<Skill> missingBuffs(Player buffer, Player target)
	{
		final List<Skill> result = new ArrayList<>();
		for (int skillId : buffsFor(buffer, target))
		{
			if (outclassed(buffer, target, skillId))
			{
				continue;
			}
			final Skill skill = usable(buffer, skillId);
			if ((skill != null) && ((buffer == target) || !selfOnly(skill)) && !covered(target, skill))
			{
				result.add(skill);
			}
		}
		return result;
	}

	/**
	 * @return {@code true}, когда бафферу нечего добавить: всё, что он умеет, на цели уже висит от другого скилла или сильнее его собственного. Свой уровень или слабее он перекинет ({@link #refreshing})
	 */
	static boolean nothingToAdd(Player buffer, Player target)
	{
		if (PhantomPartyBuffs.canHelp(buffer, target))
		{
			return false;
		}
		for (int skillId : buffsFor(buffer, target))
		{
			final Skill skill = outclassed(buffer, target, skillId) ? null : knownSupportSkill(buffer, skillId);
			if ((skill == null) || ((buffer != target) && selfOnly(skill)) || slotBlocked(target, skill.getAbnormalType()))
			{
				continue;
			}
			final BuffInfo info = PhantomCompat.buffByAbnormal(target, skill.getAbnormalType());
			if ((info == null) || ((info.getSkill().getId() == skill.getId()) && (info.getSkill().getAbnormalLevel() <= skill.getAbnormalLevel())))
			{
				return false;
			}
		}
		return true;
	}

	private static List<Player> partyNearby(Player phantom)
	{
		if (X10World.inPveEvent(phantom)) { return X10World.pveAllies(phantom, SUPPORT_RANGE); }
		final List<Player> result = new ArrayList<>();
		if (!phantom.isInParty())
		{
			result.add(phantom);
			return result;
		}

		for (Player member : phantom.getParty().getMembers())
		{
			if ((member == phantom) || (member.isOnline() && (member.getInstanceId() == phantom.getInstanceId()) && (phantom.calculateDistance2D(member) <= SUPPORT_RANGE)))
			{
				result.add(member);
			}
		}
		return result;
	}

	/** Мобы бьют его самого. Цель моба — из его ИИ: {@code getTarget()} в драке пуст или старый ({@link PhantomHunterOutfit#victimOf}). */
	static boolean attacked(Player phantom)
	{
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, DANGER_RANGE))
		{
			if (!monster.isAlikeDead() && monster.isInCombat() && (PhantomHunterOutfit.victimOf(monster) == phantom))
			{
				return true;
			}
		}
		return false;
	}

	/** Между тиками хил только по делу: как нижний порог обычного хила в {@link #heal}. */
	static final int PACE_HEAL_HP = 85;

	private static boolean someoneBelow(List<Player> members, int percent)
	{
		for (Player member : members)
		{
			if (member.isDead() || (hpPercent(member) < percent))
			{
				return true;
			}
		}
		return false;
	}

	/** То же для отдыха: повод не сидеть есть, только если помочь есть чем. Рес предложен, а друг отошёл от компьютера, или нет маны на рес и хил — сидим и копим. */
	private static boolean needsHealer(Player phantom, List<Player> members, int percent)
	{
		final boolean heals = affordableHeal(phantom) != null;
		for (Player member : members)
		{
			if (member.isDead() ? !member.isReviveRequested() && (usable(phantom, RESURRECTION) != null) : heals && (hpPercent(member) < percent))
			{
				return true;
			}
		}
		return false;
	}

	private static double hpPercent(Creature creature)
	{
		return (creature.getCurrentHp() * 100) / Math.max(1, creature.getMaxHp());
	}

	private static double mpPercent(Creature creature)
	{
		return (creature.getCurrentMp() * 100) / Math.max(1, creature.getMaxMp());
	}

	private static void partySay(Player phantom, String line)
	{
		partySayAsIs(phantom, PhantomSpeech.line(line));
	}

	/** Реплика в чат пати как есть; заготовку на язык мира переводит {@link #partySay}. */
	private static void partySayAsIs(Player phantom, String text)
	{
		if (phantom.isInParty())
		{
			phantom.getParty().broadcastCreatureSay(new CreatureSay(phantom, ChatType.PARTY, phantom.getName(), text), phantom);
		}
	}

	// ---------- Снятие дебаффов (раздел 4.124; вклад пользователя, только 1018 и 1409) ----------

	/**
	 * Снять дебафф с кого-то из пати, ключ {@code HunterSupportCures}.
	 * @param hard только то, что выключает из боя
	 * @return начал каст
	 */
	private static boolean cure(State state, Player phantom, List<Player> members, boolean hard, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_SUPPORT_CURES)
		{
			return false;
		}
		// Напарнику вода даром, как и шоты; охотник покупает сам ({@link #supplyNeeds}).
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		if ((template != null) && (template.getProfession() != null))
		{
			final Skill group = usable(phantom, EVA_NOCTURNE);
			if ((group != null) && hasSkillSupply(phantom, group) && (PhantomCompat.professionAreaRecipients(phantom, group).stream()
				.filter(ally -> curePriority(ally) >= (hard ? 2 : 1)).count() >= 2) && cast(state, phantom, group, phantom, now))
			{
				return true;
			}
		}
		if ((template != null) && !template.isHunter() && (phantom.getKnownSkill(CLEANSE) != null) && (phantom.getInventory().getInventoryItemCount(HOLY_WATER, -1) < 1))
		{
			PhantomCompat.addItem(phantom, ItemProcessType.REWARD, HOLY_WATER, WATER_STOCK, null);
		}
		// Переделка сопровождающего Эпилога (2026-11-07): у кого тяжелее — первым; кто в досягаемости — первым, к дальнему идёт, только если ближним снимать нечего.
		final List<Player> ordered = new ArrayList<>(members);
		ordered.sort((a, b) -> Integer.compare(curePriority(b), curePriority(a)));
		Player approach = null;
		Skill approachSkill = null;
		for (Player member : ordered)
		{
			final Skill skill = member.isDead() ? null : cureSkill(phantom, member, hard);
			if (skill == null)
			{
				continue;
			}
			final int range = phantom.getMagicalAttackRange(skill);
			if ((member != phantom) && (range >= 0)
				&& (!PhantomCompanionManager.inReach(phantom, member, range)
					|| !org.l2jmobius.gameserver.geoengine.GeoEngine.getInstance().canSeeTarget(phantom, member)))
			{
				if (approach == null)
				{
					approach = member;
					approachSkill = skill;
				}
				continue;
			}
			if (cast(state, phantom, skill, member, now))
			{
				return true;
			}
		}
		return (approach != null) && cast(state, phantom, approachSkill, approach, now);
	}

	/**
	 * Очередь снятия дебаффов: 2 — есть тяжёлый (выключает из боя), 1 — есть другой снимаемый, 0 — снимать нечего.
	 * @param player член пати
	 * @return вес в очереди, больше — раньше
	 */
	static int curePriority(Player player)
	{
		int result = 0;
		for (BuffInfo info : player.getEffectList().getEffects())
		{
			final Skill bad = info.getSkill();
			if (bad.isDebuff() && PhantomCompat.canBeDispeled(bad))
			{
				result = Math.max(result, isHard(String.valueOf(bad.getAbnormalType())) ? 2 : 1);
			}
		}
		return result;
	}

	/**
	 * @return чем снять: сначала Purify, если он это берёт, потом Cleanse при реагенте; {@code null} — нечем или нечего
	 */
	private static Skill cureSkill(Player phantom, Player target, boolean hard)
	{
		final Skill purify = usable(phantom, PURIFY);
		final Skill cleanse = phantom.getInventory().getInventoryItemCount(HOLY_WATER, -1) > 0 ? usable(phantom, CLEANSE) : null;
		final boolean profession = professionTemplate(phantom) != null;
		final Skill remove = profession ? usable(phantom, REMOVE) : null;
		final Skill fullCleanse = profession ? firstUsable(phantom, new int[]{ADVANCED_CLEANSE, EVA_SERENADE}, null) : null;
		if ((purify == null) && (cleanse == null) && (remove == null) && (fullCleanse == null))
		{
			return null;
		}

		boolean other = false;
		for (BuffInfo info : target.getEffectList().getEffects())
		{
			final Skill bad = info.getSkill();
			if (!bad.isDebuff() || !PhantomCompat.canBeDispeled(bad))
			{
				continue;
			}
			final String type = String.valueOf(bad.getAbnormalType());
			if (hard && !isHard(type))
			{
				continue;
			}
			if ((purify != null) && purifyCures(purify.getLevel(), type, bad.getAbnormalLevel()))
			{
				return purify;
			}
			if ((remove != null) && hasSkillSupply(phantom, remove) && REMOVE_SLOTS.contains(type))
			{
				return remove;
			}
			other = true;
		}
		return other ? ((fullCleanse != null) && hasSkillSupply(phantom, fullCleanse) ? fullCleanse : cleanse) : null;
	}

	private static boolean isHard(String type)
	{
		for (String word : HARD_DEBUFFS)
		{
			if (type.contains(word))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Таблица Purify, как в скилле: яд и кровотечение по уровню, паралич, камень со 2-го уровня.
	 * @param level уровень Purify
	 * @param type тип дебаффа
	 * @param abnormalLevel его уровень
	 * @return Purify его снимет
	 */
	static boolean purifyCures(int level, String type, int abnormalLevel)
	{
		switch (type)
		{
			case "POISON":
			case "BLEEDING":
			{
				return abnormalLevel <= (level >= 3 ? 9 : level == 2 ? 7 : 3);
			}
			case "PARALYZE":
			{
				return abnormalLevel <= 1;
			}
			case "TURN_STONE":
			{
				return (level >= 2) && (abnormalLevel <= 2);
			}
			default:
			{
				return false;
			}
		}
	}

	/**
	 * @return чем охотник запасается в городе ({@link PhantomHunterOutfit}): вода на Cleanse и руда на благословение при своих ключах, руда на пророчества и чанты; всё — если знает скилл
	 */
	static Map<Integer, Long> supplyNeeds(Player player)
	{
		final boolean cures = PhantomHuntersConfig.HUNTER_SUPPORT_CURES && (player.getKnownSkill(CLEANSE) != null);
		final boolean noblesse = PhantomHuntersConfig.HUNTER_PARTY_NOBLESSE && player.isNoble() && (player.getKnownSkill(PhantomPartyNoblesse.BLESSING) != null);
		final long ore = PhantomPartyBuffs.oreNeed(player);
		if (!cures && !noblesse && (ore <= 0))
		{
			return Map.of();
		}
		final Map<Integer, Long> needs = new HashMap<>();
		if (cures)
		{
			needs.put(HOLY_WATER, WATER_STOCK);
		}
		if (noblesse)
		{
			needs.put(PhantomPartyNoblesse.SPIRIT_ORE, ORE_STOCK);
		}
		if (ore > 0)
		{
			needs.merge(PhantomPartyNoblesse.SPIRIT_ORE, ore, Math::max);
		}
		return needs;
	}

	/**
	 * {@code HuntersSelfTest = CURES}: таблица Purify, реагенты по ключу; хилер в пати с «живым»: ключ выключен — яд на месте, включён — снят. Идёт в своём потоке: ждёт тиков напарника.
	 * @param world охотники в мире
	 */
	static void selfTest(List<Player> world)
	{
		ThreadPool.execute(() -> runSelfTest(world));
	}

	private static void runSelfTest(List<Player> world)
	{
		final String tag = "SelfTest CURES: ";
		final List<String> failed = new ArrayList<>();
		final boolean key = PhantomHuntersConfig.HUNTER_SUPPORT_CURES;
		Player owner = null;
		PhantomTemplate healerTemplate = null;
		Player member = null;
		PhantomTemplate memberTemplate = null;
		try
		{
			check(tag, failed, "1. таблица Purify", purifyCures(1, "POISON", 3) && !purifyCures(1, "POISON", 4) && purifyCures(2, "BLEEDING", 7) && !purifyCures(2, "BLEEDING", 8) && purifyCures(3, "POISON", 9) && !purifyCures(3, "POISON", 10) && purifyCures(1, "PARALYZE", 1) && !purifyCures(1, "TURN_STONE", 2) && purifyCures(2, "TURN_STONE", 2) && !purifyCures(3, "STUN", 1), "");

			Player healer = null;
			for (Player player : world)
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
				if ((template == null) || (template.getRole() != PhantomTemplate.Role.HEALER) || (player.getKnownSkill(PURIFY) == null) || player.isInParty() || player.isDead() || !PhantomHunterManager.getInstance().isHunting(player))
				{
					continue;
				}
				for (Player other : world)
				{
					if ((other != player) && !other.isInParty() && !other.isDead() && PhantomHunterManager.getInstance().isHunting(other) && PhantomHunterManager.getInstance().acceptsInvite(template, other))
					{
						healer = player;
						healerTemplate = template;
						owner = other;
						break;
					}
				}
				if (healer != null)
				{
					break;
				}
			}
			if (healer == null)
			{
				LOGGER.warning(tag + "needs a free healer with Purify and a hunter near his level.");
				LOGGER.info(tag + "done, " + failed.size() + " failed, the party part is skipped.");
				return;
			}
			LOGGER.info(tag + "healer " + healer.getName() + " (" + healer.getLevel() + "), Purify " + healer.getKnownSkill(PURIFY).getLevel() + ", owner " + owner.getName() + " (" + owner.getLevel() + ").");

			PhantomHuntersConfig.HUNTER_SUPPORT_CURES = false;
			check(tag, failed, "2. ключ выключен: реагент не нужен", !supplyNeeds(healer).containsKey(HOLY_WATER), "");
			PhantomHuntersConfig.HUNTER_SUPPORT_CURES = true;
			check(tag, failed, "3. ключ включён: вода нужна тому, кто знает Cleanse", supplyNeeds(healer).containsKey(HOLY_WATER) == (healer.getKnownSkill(CLEANSE) != null), "Cleanse " + (healer.getKnownSkill(CLEANSE) != null));
			PhantomHuntersConfig.HUNTER_SUPPORT_CURES = false;

			PhantomClans.getInstance().testPlayer(owner);
			PhantomFavors.getInstance().freeze(owner);
			PhantomCompanionManager.getInstance().onInvited(owner, healer, null);
			Thread.sleep(3000);
			if (!healer.isInParty() || (healer.getParty() != owner.getParty()))
			{
				check(tag, failed, "4. хилер вступил в пати", false, "в пати " + healer.isInParty());
				LOGGER.info(tag + "done, " + failed.size() + " failed: " + failed);
				return;
			}
			healer.setCurrentMp(healer.getMaxMp());
			owner.setCurrentHp(owner.getMaxHp());

			// Самый сильный яд, который берёт его Purify: слабый на высоком уровне почти всегда сопротивляется.
			final int purifyLevel = healer.getKnownSkill(PURIFY).getLevel();
			Skill poison = SkillData.getInstance().getSkill(POISON_SKILL, 1);
			for (int level = 2; level <= 5; level++)
			{
				final Skill stronger = SkillData.getInstance().getSkill(POISON_SKILL, level);
				if ((stronger != null) && purifyCures(purifyLevel, "POISON", stronger.getAbnormalLevel()))
				{
					poison = stronger;
				}
			}
			// Шанс дебаффа случайный: кладём, пока не ляжет.
			for (int i = 0; (i < 100) && (owner.getEffectList().getBuffInfoBySkillId(POISON_SKILL) == null); i++)
			{
				poison.applyEffects(owner, owner);
			}
			if (owner.getEffectList().getBuffInfoBySkillId(POISON_SKILL) == null)
			{
				check(tag, failed, "4. яд лёг", false, "уровень яда " + poison.getLevel());
				LOGGER.info(tag + "done, " + failed.size() + " failed: " + failed);
				return;
			}
			Thread.sleep(6000);
			check(tag, failed, "4. ключ выключен: яд на месте", owner.getEffectList().getBuffInfoBySkillId(POISON_SKILL) != null, "яд " + poison.getLevel() + ", дебафф " + poison.isDebuff() + ", снимается " + PhantomCompat.canBeDispeled(poison) + ", уровень " + poison.getAbnormalLevel());

			PhantomHuntersConfig.HUNTER_SUPPORT_CURES = true;
			healer.setCurrentMp(healer.getMaxMp());
			final long deadline = System.currentTimeMillis() + 15000;
			while ((owner.getEffectList().getBuffInfoBySkillId(POISON_SKILL) != null) && (System.currentTimeMillis() < deadline))
			{
				Thread.sleep(250);
			}
			check(tag, failed, "5. ключ включён: хилер снял яд", owner.getEffectList().getBuffInfoBySkillId(POISON_SKILL) == null, "HP " + hpPercent(owner));

			// Шаг 6 (мост, ep-cardinal-cleanse-skips-party-phantoms): тот же яд на охотнике в той же пати — снимает и его, а не только живого.
			for (Player player : world)
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
				if ((player != healer) && (player != owner) && (template != null) && !player.isInParty() && !player.isDead() && PhantomHunterManager.getInstance().isHunting(player) && PhantomHunterManager.getInstance().acceptsInvite(template, owner))
				{
					member = player;
					memberTemplate = template;
					break;
				}
			}
			if (member == null)
			{
				LOGGER.warning(tag + "6. no third hunter near the owner's level, the party member step is skipped.");
			}
			else
			{
				PhantomFavors.getInstance().freeze(member);
				member.teleToLocation(new Location(owner.getX() + 60, owner.getY(), owner.getZ()), false);
				PhantomCompanionManager.getInstance().onInvited(owner, member, null);
				Thread.sleep(3000);
				if (!member.isInParty() || (member.getParty() != owner.getParty()))
				{
					check(tag, failed, "6. охотник вступил в пати", false, member.getName() + " в пати " + member.isInParty());
				}
				else
				{
					member.setCurrentHp(member.getMaxHp());
					healer.setCurrentMp(healer.getMaxMp());
					for (int i = 0; (i < 100) && (member.getEffectList().getBuffInfoBySkillId(POISON_SKILL) == null); i++)
					{
						poison.applyEffects(member, member);
					}
					final boolean poisoned = member.getEffectList().getBuffInfoBySkillId(POISON_SKILL) != null;
					final long memberDeadline = System.currentTimeMillis() + 15000;
					while (poisoned && (member.getEffectList().getBuffInfoBySkillId(POISON_SKILL) != null) && (System.currentTimeMillis() < memberDeadline))
					{
						Thread.sleep(250);
					}
					check(tag, failed, "6. хилер снял яд с охотника в пати", poisoned && (member.getEffectList().getBuffInfoBySkillId(POISON_SKILL) == null), member.getName() + " (" + member.getLevel() + "), яд лёг " + poisoned + ", до хилера " + Math.round(healer.calculateDistance2D(member)));
						orderSteps(tag, failed, healer, owner, member, poison, purifyLevel);
				}
			}
			LOGGER.info(tag + "done, " + failed.size() + " failed" + (failed.isEmpty() ? "." : ": " + failed));
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, tag + "failed", e);
			LOGGER.info(tag + "done, stopped by an exception.");
		}
		finally
		{
			PhantomHuntersConfig.HUNTER_SUPPORT_CURES = key;
			PhantomClans.getInstance().testPlayer(null);
			if (healerTemplate != null)
			{
				PhantomCompanionManager.getInstance().release(healerTemplate, true);
			}
			if (memberTemplate != null)
			{
				PhantomCompanionManager.getInstance().release(memberTemplate, true);
				PhantomFavors.getInstance().unfreeze(member);
			}
			if (owner != null)
			{
				PhantomFavors.getInstance().unfreeze(owner);
				if (owner.isInParty())
				{
					owner.leaveParty();
				}
			}
		}
	}

	/**
	 * Шаги 7 и 8 CURES — порядок снятия (переделка сопровождающего Эпилога): тяжёлый дебафф раньше лёгкого, досягаемый раньше дальнего.
	 * Владелец первым в списке пати, поэтому без очереди хилер начинал бы с него.
	 */
	private static void orderSteps(String tag, List<String> failed, Player healer, Player owner, Player member, Skill poison, int purifyLevel) throws InterruptedException
	{
		// Шаг 7: на владельце яд, на охотнике рядом паралич, который берёт Purify, — первым снимается паралич.
		Skill paralysis = null;
		for (int id = 1; (id < 30000) && (paralysis == null); id++)
		{
			if (SkillData.getInstance().getMaxLevel(id) < 1)
			{
				continue;
			}
			final Skill skill = SkillData.getInstance().getSkill(id, 1);
			if ((skill != null) && skill.isDebuff() && PhantomCompat.canBeDispeled(skill) && "PARALYZE".equals(String.valueOf(skill.getAbnormalType())) && purifyCures(purifyLevel, "PARALYZE", skill.getAbnormalLevel()))
			{
				paralysis = skill;
			}
		}
		final int poisonId = poison.getId();
		if (paralysis == null)
		{
			LOGGER.warning(tag + "7. no paralysis Purify takes in the datapack, the hard-first step is skipped.");
		}
		else
		{
			owner.setCurrentHp(owner.getMaxHp());
			member.setCurrentHp(member.getMaxHp());
			healer.setCurrentMp(healer.getMaxMp());
			for (int i = 0; (i < 100) && (owner.getEffectList().getBuffInfoBySkillId(poisonId) == null); i++)
			{
				poison.applyEffects(owner, owner);
			}
			for (int i = 0; (i < 100) && (member.getEffectList().getBuffInfoBySkillId(paralysis.getId()) == null); i++)
			{
				paralysis.applyEffects(member, member);
			}
			final boolean laid = (owner.getEffectList().getBuffInfoBySkillId(poisonId) != null) && (member.getEffectList().getBuffInfoBySkillId(paralysis.getId()) != null);
			final long[] gone = waitCured(owner, poisonId, member, paralysis.getId(), laid);
			check(tag, failed, "7. тяжёлое первым: паралич охотника снят раньше яда владельца", laid && (gone[1] > 0) && ((gone[0] == 0) || (gone[1] < gone[0])),
				"паралич " + paralysis.getId() + ", лёг " + laid + ", приоритеты " + curePriority(owner) + "/" + curePriority(member) + ", яд снят через " + gone[0] + " мс, паралич через " + gone[1] + " мс");
			clearLeft(owner, poisonId);
			clearLeft(member, paralysis.getId());
		}

		// Шаг 8: оба отравлены, владелец вне досягаемости Purify (в пати, в радиусе поддержки), охотник рядом — каст идёт на охотника.
		// Решение берётся сразу после телепорта прямым вызовом cure: напарник бежит за владельцем и через пару секунд уже достаёт до него.
		final int range = healer.getMagicalAttackRange(healer.getKnownSkill(PURIFY));
		final int far = Math.min(SUPPORT_RANGE - 40, range + 220);
		owner.setCurrentHp(owner.getMaxHp());
		member.setCurrentHp(member.getMaxHp());
		healer.setCurrentMp(healer.getMaxMp());
		for (int i = 0; (i < 100) && (owner.getEffectList().getBuffInfoBySkillId(poisonId) == null); i++)
		{
			poison.applyEffects(owner, owner);
		}
		for (int i = 0; (i < 100) && (member.getEffectList().getBuffInfoBySkillId(poisonId) == null); i++)
		{
			poison.applyEffects(member, member);
		}
		final boolean laid = (owner.getEffectList().getBuffInfoBySkillId(poisonId) != null) && (member.getEffectList().getBuffInfoBySkillId(poisonId) != null);
		healer.abortCast();
		owner.teleToLocation(new Location(healer.getX() + far, healer.getY(), healer.getZ()), false);
		member.teleToLocation(new Location(healer.getX() + 60, healer.getY(), healer.getZ()), false);
		Thread.sleep(300);
		healer.abortCast();
		final int distance = (int) Math.round(healer.calculateDistance2D(owner));
		final boolean listed = partyNearby(healer).contains(owner) && partyNearby(healer).contains(member);
		final boolean first = !healer.getParty().getMembers().isEmpty() && (healer.getParty().getMembers().get(0) == owner);
		final boolean started = cure(new State(), healer, partyNearby(healer), false, System.currentTimeMillis());
		final WorldObject picked = healer.getTarget();
		final long[] gone = waitCured(owner, poisonId, member, poisonId, laid);
		// Цель сразу после вызова — только сведения: свой тик напарника может успеть навести её на себя. Проверка — кто вылечен первым.
		check(tag, failed, "8. досягаемый первым: дальний владелец первым в пати, яд охотника рядом снят раньше", laid && listed && first && (distance > (range + 40)) && (gone[1] > 0) && ((gone[0] == 0) || (gone[1] < gone[0])),
			"лёг " + laid + ", оба в радиусе поддержки " + listed + ", владелец первый в пати " + first + ", владелец в " + distance + " при дальности Purify " + range + ", первый каст " + started + " на " + (picked == null ? "нет" : picked.getName()) + ", яд владельца снят через " + gone[0] + " мс, охотника через " + gone[1] + " мс");
		clearLeft(owner, poisonId);
		clearLeft(member, poisonId);
	}

	/** Ждёт до 20 с, пока снимут оба дебаффа. @return через сколько мс снят первый и второй, 0 — не снят */
	private static long[] waitCured(Player first, int firstSkill, Player second, int secondSkill, boolean laid) throws InterruptedException
	{
		final long[] gone = new long[2];
		final long start = System.currentTimeMillis();
		while (laid && ((gone[0] == 0) || (gone[1] == 0)) && ((System.currentTimeMillis() - start) < 20000))
		{
			Thread.sleep(100);
			final long at = Math.max(1, System.currentTimeMillis() - start);
			if ((gone[0] == 0) && (first.getEffectList().getBuffInfoBySkillId(firstSkill) == null))
			{
				gone[0] = at;
			}
			if ((gone[1] == 0) && (second.getEffectList().getBuffInfoBySkillId(secondSkill) == null))
			{
				gone[1] = at;
			}
		}
		return gone;
	}

	/** Не оставлять самопроверочный дебафф: снять тем же путём, что и снятие в бою. */
	private static void clearLeft(Player player, int skillId)
	{
		if (player.getEffectList().getBuffInfoBySkillId(skillId) != null)
		{
			player.stopSkillEffects(SkillFinishType.REMOVED, skillId);
		}
	}

	private static void check(String tag, List<String> failed, String name, boolean ok, String detail)
	{
		LOGGER.info(tag + (ok ? "OK " : "FAIL ") + name + (detail.isEmpty() ? "" : " (" + detail + ")"));
		if (!ok)
		{
			failed.add(name);
		}
	}

	/**
	 * PvE-площадка x10 ({@link X10World#inPveEvent}, вклад пользователя): то же, что {@link #act}, но любой саппорт сначала лечит союзников площадки,
	 * потом бафает, и срочность — по ним. Отдельно от {@code act}: его строки — контекст патча 0512 Эпилога. Зовёт {@code PhantomEvents.drivePve}.
	 */
	static boolean pveAct(Player phantom, Player owner, PhantomTemplate.Role role, long now)
	{
		final State state = STATES.computeIfAbsent(phantom.getObjectId(), id -> new State());
		if (role == PhantomTemplate.Role.HEALER)
		{
			PhantomCompanionManager.keepHealPace(phantom);
		}

		// Кастует или идёт на дистанцию каста: ждём, но не вечно (как в act).
		if (phantom.isCastingNow() || (phantom.getAI().getIntention() == Intention.CAST))
		{
			if (state.castSince == 0)
			{
				state.castSince = now;
			}
			if ((now - state.castSince) > CAST_WATCHDOG)
			{
				phantom.abortCast();
				phantom.getAI().setIntentionActive();
				state.castSince = 0;
				return false;
			}
			return true;
		}
		state.castSince = 0;

		if (orders(state, phantom, now))
		{
			return true;
		}

		final List<Player> members = partyNearby(phantom);
		final boolean attacked = attacked(phantom);
		final boolean urgent = someoneBelow(members, 50);
		if (!attacked && !urgent && PhantomPartyNoblesse.protectParty(phantom, false, now))
		{
			state.castSince = now;
			return true;
		}
		if (rest(state, phantom, owner, attacked, urgent, urgent, now))
		{
			return true;
		}
		return healNormally(state, phantom, members, now) || buff(state, phantom, members, now);
	}
}
