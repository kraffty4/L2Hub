// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.actor.holders.player.AutoPlaySettingsHolder;
import org.l2jmobius.gameserver.entity.actor.holders.player.AutoUseSettingsHolder;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.skill.EffectScope;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: профессия, скиллы и хозяйство охотника — как у живого игрока на x1 (раздел 4.2 docs/PHANTOMS.md).<br>
 * Профессия ветки — на 20, 40 и 76; новые скиллы — после каждого уровня. Стартовый шмот — бесплатно, как при создании персонажа; дальше всё за свою адену:
 * стрелы и сосы под грейд надетого оружия, шмот по частям (оружие, потом броня) по цене магазина и GM-шопа, на что не хватает — грейдом ниже. Удачный дроп надевает сам, хлам сдаёт NPC за полцены, ценное — в лавку.
 */
final class PhantomHunterOutfit
{
	private static final Logger LOGGER = Logger.getLogger(PhantomHunterOutfit.class.getName());
	/** Автоатака в AutoUse (как в AutoPlayTaskManager): без неё AutoPlay считает игрока кастером и не бьёт оружием. */
	private static final Integer AUTO_ATTACK_ACTION = 2;
	/** Моб ближе этого и бьёт мага — каст собьют, отмахнуться оружием. */
	private static final int MELEE_RANGE = 150;
	/** Сосы, BSS, стрелы и болты по уровню грейда оружия (CrystalType.getLevel: NONE 0, D 1 … S 5, S80 6, S84 7; у S80 и S84 — S-грейдовые). */
	private static final int[] SOULSHOTS =
	{
		1835,
		1463,
		1464,
		1465,
		1466,
		1467,
		1467,
		1467
	};
	private static final int[] SPIRITSHOTS =
	{
		3947,
		3948,
		3949,
		3950,
		3951,
		3952,
		3952,
		3952
	};
	/** Обычные: вдвое дешевле и слабее благословенных. */
	private static final int[] PLAIN_SPIRITSHOTS =
	{
		2509,
		2510,
		2511,
		2512,
		2513,
		2514,
		2514,
		2514
	};
	/** Соски новичка — подарок стартовых квестов: без грейда, не продать и не отдать, только выстрелить. */
	private static final int NOVICE_SOULSHOT = 5789;
	private static final int NOVICE_SPIRITSHOT = 5790;
	private static final int[] ARROWS =
	{
		17,
		1341,
		1342,
		1343,
		1344,
		1345,
		1345,
		1345
	};
	private static final int[] BOLTS =
	{
		9632,
		9633,
		9634,
		9635,
		9636,
		9637,
		9637,
		9637
	};
	/** Порядок покупки шмота: сначала оружие. */
	static final int[] SLOTS =
	{
		Inventory.PAPERDOLL_RHAND,
		Inventory.PAPERDOLL_CHEST,
		Inventory.PAPERDOLL_LEGS,
		Inventory.PAPERDOLL_HEAD,
		Inventory.PAPERDOLL_GLOVES,
		Inventory.PAPERDOLL_FEET,
		Inventory.PAPERDOLL_LHAND
	};
	static final Set<BodyPart> JEWELS = Set.of(BodyPart.NECK, BodyPart.R_EAR, BodyPart.L_EAR, BodyPart.LR_EAR, BodyPart.R_FINGER, BodyPart.L_FINGER, BodyPart.LR_FINGER);
	/** Сколько сосов и стрел держать в запасе при покупке шмота: новая вещь не оставит охотника без них. */
	private static final int SHOT_RESERVE = 300;
	private static final int AMMO_RESERVE = 500;
	private static final int AMMO_LOAN = 300;
	/**
	 * Хилки по уровню: Lesser (1060, до 20), Greater (1061, до 40), Greater (1539, дальше) — так в датапаке H5; их охотник покупает ({@link #potionId}).
	 * HP Potion (91912) — из наград заданий дня Essence и Classic, не продаётся: её не покупает, а пьёт, когда своей нет. В остальных хрониках такого id нет.
	 */
	private static final int[] HEALING_POTIONS =
	{
		1060,
		1061,
		1539,
		91912
	};
	private static final int POTION_HP_PERCENT = 40;
	/** Мага бьют вплотную: ждать 40 % ему нельзя. */
	private static final int POTION_HP_DANGER = 65;
	/** Мана-банки по уровню: 726 (до 40), 728 (до 60), 10153 (дальше). Пьёт только в пати ({@link #partySupplies}): на споте одиночка садится отдыхать, так и задумано. */
	private static final int[] MANA_POTIONS =
	{
		726,
		728,
		10153
	};
	private static final int POTION_MP_PERCENT = 30;
	private static final int MANA_STOCK_CASTER = 20;
	private static final int MANA_STOCK_OTHER = 5;
	/** Докупает банки в пати, когда осталось меньше. */
	private static final int PARTY_POTION_LOW = 3;
	/** Левые слоты — первыми: так их заполняет Inventory.equipItem, иначе вторая серьга и второе кольцо не покупались бы. */
	private static final int[] JEWEL_SLOTS =
	{
		Inventory.PAPERDOLL_NECK,
		Inventory.PAPERDOLL_LEAR,
		Inventory.PAPERDOLL_REAR,
		Inventory.PAPERDOLL_LFINGER,
		Inventory.PAPERDOLL_RFINGER
	};
	private static final Pattern JEWEL_SKIP = Pattern.compile(" - |Commendation|Event|Shadow|Common|Limited|Sealed|Olympiad|Hero|Lord|Test|Monster|Pvp|PvP|Retail|Baguette|Valakas|Antharas|Baium|Zaken|Orfen|Core|Queen Ant|Frintezza|Beleth|Freya");
	private static int[][] _jewels;
	/** Идти в город за сосами есть смысл, если хватает хотя бы на столько. */
	static final int RESTOCK_MIN = 100;
	/** Сумка почти полна с этой доли лимита слотов ({@link #bagFull}). */
	static final double BAG_FULL = 0.7;
	/** Полную сумку город разгружает до этой доли ({@link #sellCheapGoods}). */
	private static final double BAG_ROOMY = 0.6;
	/** Стартовые наборы, как у игроков (раздел 4.104): переменные доски Alt+B на грейды NG, D и C — у охотника, как у игрока, один набор на грейд. */
	private static final String[] KIT_VARIABLES =
	{
		"L2HubKit_ng",
		"L2HubKit_d",
		"L2HubKit_c"
	};
	/** Сосов в наборе и снарядов луку — как на доске. */
	private static final int KIT_SHOTS = 1000;
	/** Выключатель наборов TownStarterKits — тот же, что у доски. */
	private static final File TOWN_CONFIG = new File("./config/Custom/L2HubTown.ini");
	private static long _kitsReadAt;
	private static boolean _kits;

	private PhantomHunterOutfit()
	{
	}

	/**
	 * После входа в мир и после каждого нового уровня: профессия, скиллы, стартовый шмот новичку, бой, автососки.
	 * @param player охотник
	 * @param template его описание
	 */
	static void update(Player player, PhantomTemplate template)
	{
		// Лут и сосы весят: с перегрузом 4-й степени охотник встанет столбом.
		player.setDietMode(true);
		final int classId = template.getClassId(player.getLevel());
		// Профу не отнимают: смерть уронила ниже 20/40/76 — класс остаётся, как у живого (раньше охотник терял купленную профу и платил за неё снова).
		final PlayerClass target = PlayerClass.getPlayerClass(classId);
		final boolean downgrade = (target != null) && (target.level() < player.getPlayerClass().level());
		if ((player.getPlayerClass().getId() != classId) && !downgrade && !professionLocked(player, classId) && !PhantomProfessionQuest.holds(player, template))
		{
			player.setPlayerClass(classId);
			player.setBaseClass(classId);
		}
		player.giveAvailableSkills(true, true, true);

		// Только что созданный — без оружия: одеть, как при создании персонажа (стартовое снаряжение класса).
		if (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) == null)
		{
			final List<PhantomTemplate.Gear> all = template.getAllGear();
			if (!all.isEmpty() && (all.get(0).minLevel <= 1))
			{
				PhantomOutfit.dress(player, all.get(0));
				// Новичку-лучнику — пачка стрел, как в долг в городе ({@link #restockInTown}): без них он ушёл бы с первого же спота.
				topUp(player, ammoId(player), AMMO_LOAN);
			}
		}

		setupCombat(player);
		syncShots(player);
	}

	// ---------- Профессия за адену ----------

	/**
	 * @param tier ступень профессии: 1 — первая (с 20-го), 2 — вторая, 3 — третья
	 * @return уровень, с которого она, и цена по HunterProfessionPrices; нет в настройках — {@code null} (тогда бесплатно, как раньше)
	 */
	private static Map.Entry<Integer, Long> tier(int tier)
	{
		int i = 0;
		for (Map.Entry<Integer, Long> entry : PhantomHuntersConfig.HUNTER_PROFESSION_PRICES.entrySet())
		{
			if (++i == tier)
			{
				return entry;
			}
		}
		return null;
	}

	/**
	 * Следующая ступень класса сама не выдаётся: за неё охотник платит в городе ({@link #buyProfession}).
	 */
	private static boolean professionLocked(Player player, int classId)
	{
		final PlayerClass target = PlayerClass.getPlayerClass(classId);
		final Map.Entry<Integer, Long> next = tier(player.getPlayerClass().level() + 1);
		return (target != null) && (target.level() > player.getPlayerClass().level()) && (next != null) && (next.getValue() > 0);
	}

	/**
	 * @return сколько стоит профа, до которой охотник дорос, но ещё не купил; 0 — такой нет. Пока не купил, всё на неё и копит.
	 */
	static long professionDue(Player player)
	{
		final Map.Entry<Integer, Long> next = tier(player.getPlayerClass().level() + 1);
		return (next != null) && (player.getLevel() >= next.getKey()) ? next.getValue() : 0;
	}

	/**
	 * Оружие отстало от уровня: без грейда при экспертизе C и выше или на три грейда ниже экспертизы. Так бывает после рейда, поднявшего за один килл на десятки уровней
	 * (на x10 и x15 в пати — с 23-го на 57-й). Таким оружием на мобах своего уровня не заработать, а запас на профу не давал купить другое: круг «смерть, город, телепорт за плату» до нуля адены (раздел 4.97).
	 */
	static boolean gearBehind(Player player)
	{
		final int worn = Math.max(0, wornGrade(player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND)));
		return (PhantomCompat.expertiseLevel(player) - worn) >= (worn == 0 ? 2 : 3);
	}

	/**
	 * @return сколько адены отложено на профу: пока оружие отстало от уровня ({@link #gearBehind}) — ничего, сначала шмот
	 */
	static long professionReserve(Player player)
	{
		return gearBehind(player) ? 0 : professionDue(player);
	}

	/**
	 * @return на сколько уровней ниже своего охотник может уйти за мобами, пока оружие отстало от уровня ({@link #gearBehind}): до тех, под которых это оружие сделано; 0 — не отстало
	 */
	static int behindLevels(Player player)
	{
		if (!gearBehind(player))
		{
			return 0;
		}
		final int worn = Math.max(0, wornGrade(player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND)));
		return Math.max(0, player.getLevel() - expertiseLevel(worn + 1));
	}

	/**
	 * Профа в городе, как у классмастера: дорос и накопил — платит и получает класс со скиллами; не накопил — копит.
	 * @return что сделал — для лога, {@code null} — профа не нужна
	 */
	private static String buyProfession(Player player, PhantomTemplate template)
	{
		final List<String> done = new ArrayList<>();
		long price;
		while (((price = professionDue(player)) > 0) && !PhantomProfessionQuest.holds(player, template))
		{
			if (PhantomGuests.purse(player) < price)
			{
				done.add("копит на профу: " + PhantomHunterManager.money(PhantomGuests.purse(player)) + " из " + PhantomHunterManager.money(price));
				break;
			}

			final int classId = template.getClassId(tier(player.getPlayerClass().level() + 1).getKey());
			if ((classId == player.getPlayerClass().getId()) || !PhantomCompat.reduceAdena(player, ItemProcessType.FEE, price, player, false))
			{
				break; // у класса нет следующей ступени
			}

			player.setPlayerClass(classId);
			player.setBaseClass(classId);
			player.giveAvailableSkills(true, true, true);
			setupCombat(player);
			player.broadcastUserInfo();
			done.add("профа " + player.getPlayerClass().name() + " за " + PhantomHunterManager.money(price));
		}
		return done.isEmpty() ? null : String.join(", ", done);
	}

	// ---------- Расходники ----------

	private static int weaponId(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return weapon == null ? 0 : weapon.getId();
	}

	private static int weaponGrade(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return weapon == null ? 0 : Math.min(7, weapon.getTemplate().getCrystalType().getLevel());
	}

	/** Prophet, Overlord, Warcryer и их третьи ступени: для Mobius маги, а дерутся оружием. */
	private static final Set<Integer> WEAPON_SUPPORTS = Set.of(17, 98, 51, 115, 52, 116);
	/** Ступени до них: по классу ещё не видно, лекарь или маг это либо будущий саппорт с оружием. */
	private static final Set<Integer> SUPPORT_NOVICES = Set.of(10, 15, 49, 50);

	/**
	 * Бьёт умениями-заклинаниями, а не оружием. От этого зависят заряды, запас маны, автоатака, выбор оружия и дистанция. {@code isMageClass()} здесь не годится:
	 * Prophet, Overlord и Warcryer для Mobius маги, но с физическим оружием в руках дерутся им; с посохом они, как и прежде, маги. Живых это тоже касается.
	 * @param player кто угодно
	 * @return {@code true} — кастер
	 */
	static boolean caster(Player player)
	{
		final Item weapon = player.isCursedWeaponEquipped() ? null : player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return caster(player, (weapon == null) || !weapon.isWeapon() || PhantomFishing.isRod(weapon) ? null : weapon.getTemplate());
	}

	/** То же с оружием, которое ещё только купит: от него зависят заряды в запасе. Без оружия ({@code null}) решает класс. */
	static boolean caster(Player player, ItemTemplate weapon)
	{
		final int classId = player.getPlayerClass().getId();
		if (!player.isMageClass())
		{
			// Soul Breaker с посохом — чистый маг, хоть камаэль для сервера и воин. Посох ему даёт набор, поэтому и с выключенными карточками.
			return SOUL_BREAKERS.contains(classId) && (weapon != null) && weapon.isMagicWeapon();
		}
		final boolean support = WEAPON_SUPPORTS.contains(classId);
		if (!support && !SUPPORT_NOVICES.contains(classId))
		{
			return true;
		}
		return weapon == null ? !support : weapon.isMagicWeapon();
	}

	/** Soul Breaker: удары у него под рапиру, а магии хватает и посоха. */
	private static final Set<Integer> SOUL_BREAKERS = Set.of(128, 129, 132, 133);
	/** Bladedancer: без дуалов нет ни танцев, ни ударов вокруг себя. */
	private static final Set<Integer> BLADEDANCERS = Set.of(34, 107);
	private static final int WARRIOR = 1;
	private static final int ORC_MYSTIC = 49;
	private static final Set<Integer> SWORDSINGERS = Set.of(21, 100);
	/** Удар, который бьёт только по своей метке: Checkmate — по Death Mark. Метку ставит {@link PhantomSouls}, без метки автобой удар пропускает. */
	private static final Map<Integer, Integer> MARKED = Map.of(506, 1435);
	/** Под какое оружие ветке со своим оружием собран автобой: сменила — собрать заново ({@link #syncShots}). */
	private static final Map<Integer, Integer> TUNED = new java.util.concurrent.ConcurrentHashMap<>();

	static boolean isRapier(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return (weapon != null) && isRapier(weapon.getTemplate());
	}

	/** @return вид оружия в руках для карточки класса: магическое — {@code STAFF}, остальное — как в датапаке; пусто — безоружен */
	static String weaponKind(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		return (weapon == null) || !weapon.isWeapon() ? "" : weapon.getTemplate().isMagicWeapon() ? PhantomClassCardModel.STAFF : ((WeaponType) weapon.getTemplate().getItemType()).name();
	}

	/** Души нужны ему и с рапирой, и с посохом. */
	static boolean usesSouls(Player player)
	{
		return isRapier(player) || (SOUL_BREAKERS.contains(player.getPlayerClass().getId()) && caster(player));
	}

	/** По имени вида: у Interlude рапир нет и в перечислении. */
	private static boolean isRapier(ItemTemplate item)
	{
		return item.isWeapon() && "RAPIER".equals(((WeaponType) item.getItemType()).name());
	}

	/**
	 * Ветки, у которых бой завязан на своё оружие: саппорты с оружием, певец, танцор, Soul Breaker и все, кто уже взял рапиру. Удары не под это оружие
	 * слотов автобоя не занимают. Остальным классам автобой собирается, как раньше.
	 */
	private static boolean ownWeapon(Player player)
	{
		final int classId = player.getPlayerClass().getId();
		return SOUL_BREAKERS.contains(classId) || BLADEDANCERS.contains(classId) || SWORDSINGERS.contains(classId) || isRapier(player) || (player.isMageClass() && !caster(player));
	}

	/** Оружие из набора, которому замены другого вида нет: рапира, кастет, дуалы танцора, меч певца в одной руке. */
	private static boolean own(Player player, ItemTemplate wanted)
	{
		final int classId = player.getPlayerClass().getId();
		return isRapier(wanted) || (wanted.getItemType() == WeaponType.DUALFIST) || (BLADEDANCERS.contains(classId) && (wanted.getItemType() == WeaponType.DUAL)) || SWORDSINGERS.contains(classId);
	}

	/** @return этот вид оружия ветке нужнее других, даже грейдом выше */
	private static boolean ownKind(int classId, ItemTemplate weapon)
	{
		return SOUL_BREAKERS.contains(classId) ? isRapier(weapon) || (weapon.isMagicWeapon() && PhantomClassCards.enabled()) : BLADEDANCERS.contains(classId) ? weapon.getItemType() == WeaponType.DUAL : WEAPON_SUPPORTS.contains(classId) && !weapon.isMagicWeapon();
	}

	/** Удар под то, что в руках. Без карточек классов сверялись все условия умения, кроме ударов на зарядах: их число в минуту настройки случайно. */
	static boolean armed(Player player, Skill skill)
	{
		return PhantomClassCards.enabled() ? PhantomCompat.weaponFits(player, skill) : (skill.getChargeConsumeCount() > 0) || skill.checkCondition(player, player, false);
	}

	/** Умение наносит урон, а не только оглушает или ослабляет. */
	static boolean strikes(Skill skill)
	{
		return skill.hasEffectType(EffectType.PHYSICAL_ATTACK, EffectType.MAGICAL_ATTACK, EffectType.HP_DRAIN, EffectType.DEATH_LINK, EffectType.PHYSICAL_ATTACK_HP_LINK);
	}

	/** Удар ветки со своим оружием встанет: оружие подходит, воин не тратит слот на заклинание, а удару по метке есть чем её поставить. */
	private static boolean fits(Player player, Skill skill)
	{
		if (player.isMageClass() && skill.isMagic())
		{
			return false;
		}
		final Integer mark = MARKED.get(skill.getId());
		if (mark != null)
		{
			return isRapier(player) && (player.getKnownSkill(mark) != null);
		}
		return armed(player, skill);
	}

	/**
	 * Из атак класса убирает то, что в очереди только мешало бы: удары не под оружие в руках (без ключа {@code HunterClassCards} — только у веток со своим оружием), у воина заклинания,
	 * с ключом {@code HunterAreaSkills} — массовые. Оружие — раньше массовых: одиночный удар, который не встанет, не повод убирать массовый.
	 * @param attacks атаки по убыванию силы ({@link #attackList}); список меняется
	 * @return он же
	 */
	static List<Skill> trim(Player player, List<Skill> attacks)
	{
		if (ownWeapon(player))
		{
			attacks.removeIf(skill -> !fits(player, skill));
			TUNED.put(player.getObjectId(), weaponId(player));
		}
		else if (PhantomClassCards.enabled() || PhantomGuests.is(player))
		{
			final boolean guest = PhantomGuests.is(player);
			final boolean fighter = PhantomClassCards.enabled() && !caster(player);
			attacks.removeIf(skill -> !armed(player, skill) || (fighter && skill.isMagic() && !PhantomClassCards.names(player, skill.getId()))
				// Герою хозяина — ещё и остальные условия: клиенту каждая неудачная попытка — строка в чат.
				|| (guest && (skill.getChargeConsumeCount() == 0) && !skill.checkCondition(player, player, false)));
			TUNED.put(player.getObjectId(), weaponId(player));
		}
		else
		{
			TUNED.remove(player.getObjectId());
		}
		PhantomAreaSkills.split(player, attacks);
		return attacks;
	}

	/** Шесть веток, которых раньше среди охотников не было, со второй профессии. */
	static boolean newBranch(Player player)
	{
		final int classId = player.getPlayerClass().getId();
		return WEAPON_SUPPORTS.contains(classId) || SWORDSINGERS.contains(classId) || BLADEDANCERS.contains(classId) || SOUL_BREAKERS.contains(classId);
	}

	/** Больше зарядов за один удар не берёт ни одно оружие. */
	private static final int SHOT_LEFTOVER = 20;

	/** Для самопроверки CLASSFIGHT: что в снаряжении или автобое не подходит классу; {@code null} — всё на месте. */
	static String fightProblem(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		if ((weapon == null) || player.isCursedWeaponEquipped() || PhantomFishing.isRod(weapon))
		{
			return weapon == null ? "no weapon" : null;
		}
		final int classId = player.getPlayerClass().getId();
		if ((SOUL_BREAKERS.contains(classId) || BLADEDANCERS.contains(classId)) && !ownKind(classId, weapon.getTemplate()) && !caster(player))
		{
			return "holds " + weapon.getTemplate().getName() + ", not a weapon of its class";
		}
		final int shot = shotId(player);
		// Пара последних зарядов не в счёт: на удар их нужно больше, и сервер сам снимает автозаряд.
		if ((count(player, shot) >= SHOT_LEFTOVER) && !player.getAutoSoulShot().contains(shot))
		{
			return "has shots " + shot + " but does not use them";
		}
		if (!caster(player) && !player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION))
		{
			return "does not attack with the weapon";
		}
		if (ownWeapon(player))
		{
			for (Integer id : player.getAutoUseSettings().getAutoSkills())
			{
				final Skill skill = player.getKnownSkill(id);
				if ((skill != null) && !fits(player, skill))
				{
					return "queues " + skill.getName() + " that this weapon cannot use";
				}
			}
		}
		return null;
	}

	/** @return скилл метки, без которой этот удар не бьёт; 0 — бьёт и так */
	static int markFor(int skillId)
	{
		return MARKED.getOrDefault(skillId, 0);
	}

	/** Prophet, Overlord или Warcryer, который дерётся оружием, а не посохом. */
	static boolean armedSupport(Player player)
	{
		return WEAPON_SUPPORTS.contains(player.getPlayerClass().getId()) && !caster(player);
	}

	/** Певец или танцор. */
	static boolean bard(Player player)
	{
		final int classId = player.getPlayerClass().getId();
		return BLADEDANCERS.contains(classId) || SWORDSINGERS.contains(classId);
	}

	/** Саппорту и барду мана нужна на бафы, хоть он и бьёт оружием. */
	static boolean manaHungry(Player player)
	{
		return caster(player) || WEAPON_SUPPORTS.contains(player.getPlayerClass().getId()) || bard(player);
	}

	private static boolean caster(Player player, PhantomTemplate.Gear gear)
	{
		return caster(player, gear.rhand > 0 ? ItemData.getInstance().getTemplate(gear.rhand) : null);
	}

	/**
	 * @return id сосов под надетое оружие: сперва соски новичка, пока есть, потом свои ({@link #ordinaryShot})
	 */
	static int shotId(Player player)
	{
		return noviceShots(player) >= perCast(player) ? noviceShot(player) : PhantomShotStock.prefer(player, ordinaryShot(player));
	}

	/** @return какие соски новичка заряжаются в его оружие; 0 — никакие: оружие с грейдом или сосы там все без грейда */
	private static int noviceShot(Player player)
	{
		final boolean mage = caster(player);
		return (weaponGrade(player) > 0) || (PhantomCompat.gradelessShot(mage) > 0) ? 0 : mage ? NOVICE_SPIRITSHOT : NOVICE_SOULSHOT;
	}

	private static long noviceShots(Player player)
	{
		return count(player, noviceShot(player));
	}

	/** Сосы под его оружие, какими он сейчас бил бы: и соски новичка, и свои. */
	private static long shotsHeld(Player player)
	{
		return noviceShots(player) + count(player, ordinaryShot(player));
	}

	/** Сколько своих сосов держать: пока есть соски новичка, докупать столько же незачем. */
	static int shotStock(Player player)
	{
		final long need = PhantomHuntersConfig.HUNTER_SHOT_COUNT - noviceShots(player);
		return need < Math.min(RESTOCK_MIN, PhantomHuntersConfig.HUNTER_SHOT_COUNT) ? 0 : (int) need;
	}

	/**
	 * @return id сосов, которые продают: BSS у кастеров, соулшоты у тех, кто бьёт оружием ({@link #caster}). Кастер, которому BSS не по карману, берёт обычные спиритшоты.
	 */
	static int ordinaryShot(Player player)
	{
		final boolean mage = caster(player);
		final int grade = weaponGrade(player);
		final int shot = shotId(mage, grade);
		return plainShots(player) ? spiritshot(player, shot, PLAIN_SPIRITSHOTS[grade]) : shot;
	}

	/** Сперва добивает то, что лежит в сумке, лишь бы хватило на один заряд; пусто — те, что купил бы сейчас. */
	private static int spiritshot(Player player, int blessed, int plain)
	{
		if (count(player, blessed) >= perCast(player))
		{
			return blessed;
		}
		return count(player, plain) >= RESTOCK_MIN ? plain : cheaper(player, blessed, plain);
	}

	/** BSS, если на них хватает бюджета, иначе обычные. */
	private static int cheaper(Player player, int blessed, int plain)
	{
		final long budget = shotBudget(player) / (spiritToo(player) ? 2 : 1);
		return (price(plain) <= 0) || (budget >= (price(blessed) * RESTOCK_MIN)) ? blessed : plain;
	}

	/**
	 * Какие сосы покупать. Не то же, что {@link #ordinaryShot}: обычные спиритшоты в сумке он добьёт, а докупать их, когда по карману благословенные, незачем.
	 */
	static int shotToBuy(Player player)
	{
		final int grade = weaponGrade(player);
		return plainShots(player) ? cheaper(player, shotId(true, grade), PLAIN_SPIRITSHOTS[grade]) : ordinaryShot(player);
	}

	/** Бьёт и оружием, и магией ({@link PhantomClassCards#spiritshots}): к соулшотам — спиритшоты. */
	private static boolean spiritToo(Player player)
	{
		return PhantomClassCards.spiritshots(player) && !caster(player) && (PhantomCompat.gradelessShot(true) <= 0);
	}

	/** @return спиритшоты к его соулшотам: какие есть в сумке, а нет — какие по карману */
	private static int spiritToo(Player player, boolean buying)
	{
		final int grade = weaponGrade(player);
		return buying ? cheaper(player, SPIRITSHOTS[grade], PLAIN_SPIRITSHOTS[grade]) : spiritshot(player, SPIRITSHOTS[grade], PLAIN_SPIRITSHOTS[grade]);
	}

	/** Второй вид зарядов при закупке. У чистого кастера и обычного воина его нет. */
	static int secondShot(Player player)
	{
		return spiritToo(player) ? spiritToo(player, true) : 0;
	}

	/** Кастер, у которого есть выбор между благословенными и обычными. */
	private static boolean plainShots(Player player)
	{
		return PhantomClassCards.enabled() && caster(player) && (PhantomCompat.gradelessShot(true) <= 0);
	}

	/** Сосы своего грейда, которыми он ещё будет бить: и те, что заряжены, и второй вид. */
	private static boolean ownShot(Player player, int itemId)
	{
		final int grade = weaponGrade(player);
		return (itemId == ordinaryShot(player)) || ((plainShots(player) || spiritToo(player)) && ((itemId == shotId(true, grade)) || (itemId == PLAIN_SPIRITSHOTS[grade])));
	}

	static int shotId(Player player, boolean mage)
	{
		return shotId(mage, weaponGrade(player));
	}

	/**
	 * @return id сосов грейда: по таблицам, а где торговцы продают только сосы без грейда (Classic, Essence) — их
	 */
	private static int shotId(boolean mage, int grade)
	{
		final int gradeless = PhantomCompat.gradelessShot(mage);
		return gradeless > 0 ? gradeless : mage ? SPIRITSHOTS[grade] : SOULSHOTS[grade];
	}

	/**
	 * @return id стрел или болтов под надетый лук или арбалет, 0 — оружию они не нужны
	 */
	static int ammoId(Player player)
	{
		final Item weapon = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		if ((weapon == null) || !weapon.isWeapon())
		{
			return 0;
		}

		final WeaponType type = (WeaponType) weapon.getTemplate().getItemType();
		return type == WeaponType.BOW ? ARROWS[weaponGrade(player)] : PhantomCompat.isCrossbow(type) ? BOLTS[weaponGrade(player)] : 0;
	}

	static long count(Player player, int itemId)
	{
		final Item item = itemId > 0 ? player.getInventory().getItemByItemId(itemId) : null;
		return (item == null ? 0 : PhantomGuests.free(player, itemId, item.getCount())) + PhantomShotStock.extra(player, itemId);
	}

	/** Свои соски и банки героя кончились, остались подаренные под ИИ: автобой их не трогает, дальше — своими другими или без них. */
	static void spareGifts(Player player)
	{
		if (!PhantomGuests.gifted(player))
		{
			return;
		}
		final int potion = player.getAutoUseSettings().getAutoPotionItem();
		if (player.getAutoSoulShot().stream().anyMatch(shot -> count(player, shot) <= 0) || ((potion > 0) && (count(player, potion) <= 0)))
		{
			syncShots(player);
		}
	}

	/**
	 * @return оставшаяся доля запаса зарядов и стрел, от 0 до 1 по самому малому остатку
	 */
	static double suppliesLeft(Player player)
	{
		double left = Math.min(1, shotsHeld(player) / (double) Math.max(1, PhantomHuntersConfig.HUNTER_SHOT_COUNT));
		final int second = secondShot(player);
		// Не уходить с охоты за дорогой добавкой, если не купить даже минимальную пачку.
		if ((second > 0) && (price(second) > 0) && (shotBudget(player) / 2 >= price(second) * RESTOCK_MIN))
		{
			left = Math.min(left, count(player, spiritToo(player, false)) / (double) Math.max(1, PhantomHuntersConfig.HUNTER_SHOT_COUNT));
		}
		final int ammo = ammoId(player);
		if (ammo > 0)
		{
			left = Math.min(left, count(player, ammo) / (double) Math.max(1, PhantomHuntersConfig.HUNTER_AMMO_COUNT));
		}
		return left;
	}

	/**
	 * Поход за запасом поможет надолго: чего-то осталось меньше доли {@code low}, и денег хватит довести это до половины полного. Сосы и стрелы — порознь:
	 * лучнику с полным колчаном на сосы может и не хватить.
	 */
	static boolean restockHelps(Player player, double low)
	{
		final int ammo = ammoId(player);
		final int second = secondShot(player);
		final long all = shotBudget(player);
		final long budget = shotShare(player, all);
		return affords(count(player, ammo), PhantomHuntersConfig.HUNTER_AMMO_COUNT, low, ammo, PhantomGuests.purse(player))
			|| affords(shotsHeld(player), PhantomHuntersConfig.HUNTER_SHOT_COUNT, low, shotToBuy(player), budget)
			|| ((second > 0) && (budget < all) && affords(count(player, spiritToo(player, false)), PhantomHuntersConfig.HUNTER_SHOT_COUNT, low, second, budget));
	}

	private static boolean affords(long have, int stock, double low, int itemId, long budget)
	{
		return (itemId > 0) && (have < (stock * low)) && (price(itemId) > 0) && ((((stock / 2) - have) * price(itemId)) <= budget);
	}

	/** Самопроверка: сосов нет, а денег на новые хватает. */
	static void dropShotsForTest(Player player)
	{
		for (int id : new int[]
		{
			noviceShot(player),
			ordinaryShot(player)
		})
		{
			final Item shots = id > 0 ? player.getInventory().getItemByItemId(id) : null;
			if (shots != null)
			{
				player.destroyItem(ItemProcessType.NONE, shots, player, false);
			}
		}
		PhantomCompat.addAdena(player, ItemProcessType.NONE, 10000000, player, false);
	}

	/**
	 * @return хватит ли бюджета на сосы (HunterShotBudget % свободной адены — не отложенной на профу) хотя бы на {@value #RESTOCK_MIN} сосов (или стрел у лучника): нет — бьёт без них, в город за ними не идёт
	 */
	static boolean canRestock(Player player)
	{
		final long need = Math.min(price(shotToBuy(player)), ammoId(player) > 0 ? price(ammoId(player)) : Long.MAX_VALUE);
		return shotShare(player, shotBudget(player)) >= (need * RESTOCK_MIN);
	}

	/**
	 * Поднятый и ветеран при включённом возрасте мира ({@link PhantomManager}): банки, стрелы и сосы своего грейда, как после закупки в городе. Иначе до первого похода в город
	 * (без нужды — через {@code HunterTownInterval}) он на споте своего уровня без хилки.
	 */
	static void giveSupplies(Player player)
	{
		topUp(player, potionId(player), PhantomHuntersConfig.HUNTER_POTION_COUNT);
		topUp(player, ammoId(player), PhantomHuntersConfig.HUNTER_AMMO_COUNT);
		topUp(player, ordinaryShot(player), shotStock(player));
		final int spirit = secondShot(player);
		if (spirit > 0)
		{
			topUp(player, spirit, PhantomHuntersConfig.HUNTER_SHOT_COUNT);
		}
	}

	/**
	 * В пати садиться отдыхать некогда: хилка и мана-банка своего уровня, как у живого. Охотник докупает, когда почти кончились, на четверть свободной адены (отложенное на профу не трогает),
	 * напарнику по призыву платить нечем — банки ему даются. Зовётся только там, где есть слот маны ({@link PhantomCompat#hasAutoMana}).
	 * @param player охотник или напарник в пати
	 * @param free {@code true} — напарник по призыву
	 */
	static void partySupplies(Player player, boolean free)
	{
		restock(player, potionId(player), PhantomHuntersConfig.HUNTER_POTION_COUNT, free);
		restock(player, manaId(player), manaHungry(player) ? MANA_STOCK_CASTER : MANA_STOCK_OTHER, free);
		syncPotion(player);
		syncMana(player);
	}

	private static void restock(Player player, int itemId, int stock, boolean free)
	{
		if (count(player, itemId) >= PARTY_POTION_LOW)
		{
			return;
		}

		if (free)
		{
			topUp(player, itemId, stock);
		}
		else
		{
			buy(player, itemId, stock, Math.max(0, PhantomGuests.purse(player) - professionReserve(player)) / 4);
		}
	}

	private static void topUp(Player player, int itemId, int count)
	{
		final long have = count(player, itemId);
		if ((itemId > 0) && (have < count))
		{
			PhantomCompat.addItem(player, ItemProcessType.REWARD, itemId, count - have, null);
		}
	}

	/**
	 * Сосы с умом: на них — не больше HunterShotBudget % свободной адены (всё, кроме отложенного на профу).
	 */
	private static long shotBudget(Player player)
	{
		return shotBudget(player, professionReserve(player));
	}

	static long shotBudget(Player player, long reserve)
	{
		return (Math.max(0, PhantomGuests.purse(player) - reserve) * PhantomHuntersConfig.HUNTER_SHOT_BUDGET) / 100;
	}

	/**
	 * Сколько из бюджета на сосы идёт на один вид. Пополам с вторым видом ({@link #secondShot}) — только если половины хватает и на его минимальную пачку:
	 * иначе новичок оставался и без спиритшотов, и без соулшотов.
	 */
	static long shotShare(Player player, long budget)
	{
		final int second = secondShot(player);
		return (second > 0) && ((budget / 2) >= (price(second) * RESTOCK_MIN)) ? budget / 2 : budget;
	}

	/**
	 * @return нужны ли оружию стрелы, а их нет: такой охотник стоять будет, а не бить
	 */
	static boolean outOfAmmo(Player player)
	{
		final int ammo = ammoId(player);
		return (ammo > 0) && (count(player, ammo) <= 0);
	}

	/**
	 * Сумка охотника как при стандартных 80 слотах и 100 у гномов, даже если живым дали больше ({@code MaximumSlotsForNoDwarf}): поводы идти в город и в лавку от этого не меняются.
	 * @param player охотник
	 * @return лимит слотов для его решений
	 */
	static int bagLimit(Player player)
	{
		return Math.min(player.getInventoryLimit(), "DWARF".equals(player.getRace().name()) ? 100 : 80);
	}

	/**
	 * Сумка почти полна: занято {@value #BAG_FULL} лимита слотов (надетое тоже в счёте, вес — нет: у охотников {@code dietMode}). Один порог и для города, и для лавки
	 * от нужды: до 2026-10-29 у лавки было 75 %, и охотник с сумкой на 70–75 % шёл в город, а в лавку не садился (раздел 4.56).
	 */
	static boolean bagFull(Player player)
	{
		return bagFull(player, 0);
	}

	/** Станет ли сумка полной, если занять ещё столько ячеек. */
	static boolean bagFull(Player player, int more)
	{
		return (player.getInventory().getSize() + more) >= (bagLimit(player) * BAG_FULL);
	}

	/** Напарник по профессии (каталог Essence). */
	private static boolean profession(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && (template.getProfession() != null);
	}

	/** Ключ карточек сменили на ходу: автобой собирается заново. Напарника по профессии и саппорта с пустым автобоем не трогаем. */
	static void rebuild(Player player)
	{
		if (!profession(player) && !(player.getAutoUseSettings().getAutoActions().isEmpty() && player.getAutoUseSettings().getAutoSkills().isEmpty()))
		{
			setupCombat(player);
		}
	}

	/** Благословенные спиритшоты или соски новичка кончились посреди спота, а другие в сумке есть: дальше бьёт ими. */
	private static void swapShots(Player player)
	{
		if (!plainShots(player) && (noviceShot(player) == 0))
		{
			return;
		}
		final int shot = shotId(player);
		if (!player.getAutoSoulShot().contains(shot) && (count(player, shot) >= perCast(player)))
		{
			syncShots(player);
		}
	}

	/** Сколько его сосов уходит на один заряд: часть посохов тратит по два. */
	private static int perCast(Player player)
	{
		final Weapon weapon = player.getActiveWeaponItem();
		return Math.max(1, weapon == null ? 1 : caster(player) ? weapon.getSpiritShotCount() : weapon.getSoulShotCount());
	}

	/** Оружие сменилось мимо {@link #syncShots} — собрать автобой под новое. Кончились соски одного вида — перейти на другой. */
	static void retune(Player player)
	{
		swapShots(player);
		final Integer tuned = TUNED.get(player.getObjectId());
		if ((tuned != null) && (tuned != weaponId(player)))
		{
			syncShots(player);
			// Пустой автобой саппорта не собирается заново — запомнить оружие и так, чтобы не возвращаться к нему каждый такт.
			TUNED.put(player.getObjectId(), weaponId(player));
		}
	}

	/**
	 * Автососки — на сосы своего грейда, если они есть.
	 */
	static void syncShots(Player player)
	{
		// Сменил оружие: удары под новое другие. У напарника-саппорта автобой пуст, его не трогаем.
		final Integer tuned = TUNED.get(player.getObjectId());
		// У напарника по профессии в очереди все его удары, оружие проверяется перед каждым: пересобирать нечего.
		if (!profession(player) && (tuned == null ? ownWeapon(player) : tuned != weaponId(player)) && !(player.getAutoUseSettings().getAutoActions().isEmpty() && player.getAutoUseSettings().getAutoSkills().isEmpty()))
		{
			setupCombat(player);
		}
		player.getAutoSoulShot().clear();
		final int shotId = shotId(player);
		if (count(player, shotId) > 0)
		{
			player.addAutoSoulShot(shotId);
			PhantomCompat.rechargeShots(player);
		}
		if (spiritToo(player) && (count(player, spiritToo(player, false)) > 0))
		{
			player.addAutoSoulShot(PhantomShotStock.prefer(player, spiritToo(player, false)));
			PhantomCompat.rechargeShots(player);
		}
		syncPotion(player);
	}

	/**
	 * Стадион (раздел 4.131): Mobius выключил автососки и разрядил оружие, вернуть. Длинные откаты — первыми: {@code castSkill} идёт по списку сверху и берёт первый готовый, и сильный скилл в конце списка мог не дождаться очереди. Порядок кача вернёт {@link #afterOlympiad}.
	 */
	static void olympiadSetup(Player player)
	{
		// До перестановки: карточка отдаёт очередь целиком, массовые удары возвращаются на свои места.
		PhantomClassCards.release(player);
		PhantomAreaSkills.whole(player, true);
		syncShots(player);
		final List<Integer> skills = player.getAutoUseSettings().getAutoSkills();
		final List<Integer> order = new ArrayList<>();
		for (Integer skillId : skills)
		{
			final Skill skill = player.getKnownSkill(skillId);
			if ((skill != null) && (skill.getReuseDelay() > LONG_REUSE))
			{
				order.add(skillId);
			}
		}
		for (Integer skillId : skills)
		{
			if (!order.contains(skillId))
			{
				order.add(skillId);
			}
		}
		skills.clear();
		skills.addAll(order);
		player.getAutoUseSettings().resetSkillOrder();
	}

	/**
	 * С матча на кач (раздел 4.131): прежний порядок скиллов и автососки своего грейда.
	 */
	static void afterOlympiad(Player player)
	{
		setupCombat(player);
		syncShots(player);
	}

	// ---------- Город ----------

	/**
	 * Дела в городе: надеть удачный дроп, сдать хлам, купить шмот, стрелы и сосы.
	 * @param player охотник
	 * @param template его описание
	 * @param unsold сколько раз вещь (objectId) не продалась в лавке: после двух — NPC
	 * @return что сделал — для лога
	 */
	static List<String> townChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold)
	{
		return townChores(player, template, unsold, false);
	}

	/**
	 * @param walked покупки и сдача уже сделаны ногами ({@code HunterTownErrands})
	 * @param stock дела со складом клана — здесь; {@code false} — их делают у кладовщика ({@link #clanStock}, {@code HunterTownWarehouse})
	 */
	static List<String> townChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, boolean walked, boolean stock)
	{
		return stock ? townChores(player, template, unsold, walked) : PhantomClanStock.without(player, () -> townChores(player, template, unsold, walked));
	}

	static List<String> townChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, boolean walked)
	{
		// Герой хозяина бывает в городе и с чужой пати: заточка, тату и печати не для него и там.
		if (PhantomGuests.is(player))
		{
			return guestChores(player, template, unsold);
		}
		
		// Пришёл прямо из стойки Vanguard: сперва свои меч и щит в руки, иначе купит вторые.
		PhantomCardGear.restore(player);
		final List<String> done = new ArrayList<>();
		final int equipped = equipBetterDrops(player);
		if (equipped > 0)
		{
			done.add("надел дроп: " + equipped);
		}

		PhantomClanStock.settle(player, template, done);
		unsold.keySet().removeIf(id -> player.getInventory().getItemByObjectId(id) == null);
		final long sold = walked ? 0 : sellJunk(player, unsold);
		if (sold > 0)
		{
			done.add("сдал хлам на " + sold);
		}
		final long dumped = walked ? 0 : sellCheapGoods(player, unsold);
		if (dumped > 0)
		{
			done.add("сдал дешёвый товар на " + dumped);
		}

		// Профа — первой; не накопил — откладывает на неё всё: шмот, банки и сосы — только со свободной адены.
		// Оружие отстало от уровня — наоборот, сначала шмот и без заточки (раздел 4.97). Решение на весь заход: купил оружие — запас на профу вернётся со следующего.
		final boolean behind = gearBehind(player);
		// Штраф смерти режет всё сразу, поэтому он раньше шмота и профы.
		final String penalty = PhantomDeathPenalty.lift(player);
		if (penalty != null)
		{
			done.add(penalty);
		}
		final String profession = behind ? "оружие отстало: сначала шмот" : buyProfession(player, template);
		if (profession != null)
		{
			done.add(profession);
		}
		final long reserve = behind ? 0 : professionDue(player);

		PhantomClanStock.borrow(player, template, done);
		done.addAll(buyGear(player, template, reserve, behind, walked));
		// Тату по роли класса (BotClassKits.ini) — на то, что осталось после шмота; оружие отстало — не до них.
		if (!behind)
		{
			done.addAll(PhantomClassKits.applyDyes(player, false, Math.max(0, buyBudget(player) - reserve)));
		}

		// Заточка — на то, что осталось; сломал — новая вещь на что хватит, совсем без оружия — стартовое, как у нового персонажа.
		final List<String> enchanted = behind ? List.of() : walked
			? PhantomEnchant.chore(player, template, PhantomEnchant.Mode.WALK, -1) : PhantomEnchant.chore(player, template);
		done.addAll(enchanted);
		if (enchanted.stream().anyMatch(line -> line.startsWith("сломал")))
		{
			done.addAll(buyGear(player, template, reserve, behind, walked));
			if (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) == null)
			{
				update(player, template);
			}
		}
		if (!behind)
		{
			done.addAll(PhantomCompat.skillEnchant(player, template));
		}

		if (walked)
		{
			// Без стрел охотник не может заработать на следующую пачку. Выручаем только тех, кому не на что купить даже одну.
			if (outOfAmmo(player) && (PhantomGuests.purse(player) < Math.max(1, price(ammoId(player)))))
			{
				player.getInventory().addItem(ItemProcessType.REWARD, ammoId(player), AMMO_LOAN, player, null);
				done.add("взял стрел в долг: " + AMMO_LOAN);
			}
		}
		else
		{
			restockInTown(player, reserve, done);
		}
		if (!behind)
		{
			// Второе оружие покупает на остаток и после обхода прилавков.
			PhantomCardGear.buy(player, done);
		}

		final long clanLevel = PhantomHunterClans.levelSaving(player);
		if (clanLevel > 0)
		{
			done.add("копит на уровень клана: " + PhantomHunterManager.money(PhantomGuests.purse(player)) + " из " + PhantomHunterManager.money(clanLevel));
		}

		// Снятое за этот заход — на склад клана; что осталось сверх своих целей — в казну на холл.
		PhantomClanStock.settle(player, template, done);
		if (!PhantomClanStock.closed(player))
		{
			PhantomClanHallLogic.INSTANCE.town(player, template, done);
		}

		// Семь печатей (раздел 4.42): в неделю соревнования — вступить у жреца или сдать найденные камни.
		PhantomSevenSigns.getInstance().townVisit(player, template, done);
		syncShots(player);
		return done;
	}

	/** Всё, за чем стоит идти к кладовщику: вещи клана и взнос в казну. */
	static boolean clanStockNeeded(Player player, PhantomTemplate template)
	{
		return PhantomClanStock.needed(player, template) || PhantomClanHallLogic.INSTANCE.owes(player, template);
	}

	/** У кладовщика: вернуть и сдать, взять недостающее, снятое — следом на склад, остаток сверх своих целей — в казну. */
	static void clanStock(Player player, PhantomTemplate template, List<String> done)
	{
		PhantomClanStock.settle(player, template, done);
		PhantomClanStock.borrow(player, template, done);
		PhantomClanStock.settle(player, template, done);
		PhantomClanHallLogic.INSTANCE.town(player, template, done);
	}

	private static void restockInTown(Player player, long reserve, List<String> done)
	{
		// Стрелы — первыми: без них лук не стреляет. На сосы — не больше половины того, что осталось.
		final long arrows = buy(player, ammoId(player), PhantomHuntersConfig.HUNTER_AMMO_COUNT, PhantomGuests.purse(player));
		if (arrows > 0)
		{
			done.add("купил стрел: " + arrows);
		}
		else if (outOfAmmo(player) && !PhantomGuests.is(player))
		{
			// Совсем без денег и без стрел лучник стоял бы столбом: пачка стрел в долг (единственная поблажка экономики).
			player.getInventory().addItem(ItemProcessType.REWARD, ammoId(player), AMMO_LOAN, player, null);
			done.add("взял стрел в долг: " + AMMO_LOAN);
		}

		// Банки — на четверть свободной адены (копит на профу — на десятую всей: без банок помрёт): хилка своего уровня, AutoUse пьёт её на 40 % HP.
		final long free = Math.max(0, PhantomGuests.purse(player) - reserve);
		final long potions = buy(player, potionId(player), PhantomHuntersConfig.HUNTER_POTION_COUNT, free > 0 ? free / 4 : PhantomGuests.purse(player) / 10);
		if (potions > 0)
		{
			done.add("купил банок: " + potions);
		}

		// Сосы с умом: бюджет — HunterShotBudget % свободной адены; меньше чем на RESTOCK_MIN — не берёт вовсе, бьёт без них.
		final int spirit = secondShot(player);
		final long all = shotBudget(player, reserve);
		final long budget = shotShare(player, all);
		final int shot = shotToBuy(player);
		final long shots = budget >= (price(shot) * RESTOCK_MIN) ? buy(player, shot, shotStock(player), budget) : 0;
		if (shots > 0)
		{
			done.add("купил сосов: " + shots);
		}
		if ((spirit > 0) && (budget < all))
		{
			final long spirits = budget >= (price(spirit) * RESTOCK_MIN) ? buy(player, spirit, PhantomHuntersConfig.HUNTER_SHOT_COUNT, budget) : 0;
			if (spirits > 0)
			{
				done.add("купил спиритшотов: " + spirits);
			}
		}


		// Призыватель и рыцари с кубиками (разделы 4.37, 4.55): кристаллы, которые едят призыв и свои кубики, — запас на CRYSTAL_STOCK призывов и CUBIC_STOCK
		// кастов кубика, на четверть свободной адены. У Interlude и Epilogue кубики едят D-кристаллы, а призыв со второй профы — C.
		for (Map.Entry<Integer, Long> need : PhantomSummoner.crystalNeeds(player).entrySet())
		{
			final long crystals = buy(player, need.getKey(), need.getValue().intValue(), crystalBudget(player));
			if (crystals > 0)
			{
				done.add("купил на призыв " + ItemData.getInstance().getTemplate(need.getKey()).getName() + ": " + crystals);
			}
		}

		// Камни и руда для умений карточки (раздел 4.251): на десятую свободной адены, так что без денег не берёт.
		for (PhantomClassCardModel.Pick need : PhantomClassCards.stock(player))
		{
			final long stones = buy(player, need.id(), need.least(), free / 10);
			if (stones > 0)
			{
				done.add("купил " + ItemData.getInstance().getTemplate(need.id()).getName() + ": " + stones);
			}
		}
		// Вода на Cleanse и руда на благословение (раздел 4.124): на четверть свободной адены.
		for (Map.Entry<Integer, Long> need : PhantomSupport.supplyNeeds(player).entrySet())
		{
			final long supplies = buy(player, need.getKey(), need.getValue().intValue(), free > 0 ? free / 4 : PhantomGuests.purse(player) / 10);
			if (supplies > 0)
			{
				done.add("купил реагент " + ItemData.getInstance().getTemplate(need.getKey()).getName() + ": " + supplies);
			}
		}
	}

	// ---------- Для стратега ----------

	/** Названия частей шмота в порядке {@link #SLOTS}. */
	private static final String[] SLOT_NAMES =
	{
		"оружие",
		"нагрудник",
		"штаны",
		"шлем",
		"перчатки",
		"ботинки",
		"щит"
	};

	/**
	 * Для стратега: что надето по грейдам и чего не хватает до сета лучшего разрешённого грейда — те же вещи и тот же порядок, что у покупок в городе.
	 * @return «надето: оружие D, нагрудник D, …, бижа 2/5; до сета C не хватает: оружие (~1.2кк), … — всего ~3.4кк; дальше — B с 52 ур.»
	 */
	static String gearReport(Player player, PhantomTemplate template)
	{
		final List<PhantomTemplate.Gear> grades = new ArrayList<>();
		for (PhantomTemplate.Gear gear : template.getAllGear())
		{
			if ((gear.minLevel <= player.getLevel()) && (grade(gear.rhand) <= PhantomCompat.expertiseLevel(player)))
			{
				grades.add(0, PhantomCardGear.gear(player, gear)); // лучший грейд — первым
			}
		}
		final PhantomTemplate.Gear best = grades.isEmpty() ? null : grades.get(0);

		final StringBuilder worn = new StringBuilder("надето:");
		final List<String> missing = new ArrayList<>();
		long missingPrice = 0;
		for (int i = 0; i < SLOTS.length; i++)
		{
			final int slot = SLOTS[i];
			final boolean skip = ((slot == Inventory.PAPERDOLL_LEGS) && (wornBodyPart(player, Inventory.PAPERDOLL_CHEST) == BodyPart.FULL_ARMOR)) || ((slot == Inventory.PAPERDOLL_LHAND) && ((wornBodyPart(player, Inventory.PAPERDOLL_RHAND) == BodyPart.LR_HAND) || (best == null) || (best.lhand <= 0)));
			if (skip)
			{
				continue;
			}

			final Item current = player.getInventory().getPaperdollItem(slot);
			final int currentGrade = wornGrade(current);
			worn.append(' ').append(SLOT_NAMES[i]).append(' ').append(currentGrade < 0 ? "—" : gradeName(currentGrade)).append(',');

			final ItemTemplate wanted = best == null ? null : ItemData.getInstance().getTemplate(itemFor(best, slot));
			if ((wanted != null) && outranks(player, current, wanted))
			{
				missing.add(SLOT_NAMES[i] + " (~" + PhantomHunterManager.money(HunterShopPrices.buyPrice(wanted)) + ")");
				missingPrice += HunterShopPrices.buyPrice(wanted);
			}
		}

		int jewels = 0;
		for (int slot : JEWEL_SLOTS)
		{
			final Item current = player.getInventory().getPaperdollItem(slot);
			if (current != null)
			{
				jewels++;
			}
			else if (missing.isEmpty() && (best != null))
			{
				final ItemTemplate wanted = ItemData.getInstance().getTemplate(jewel(Math.min(7, grade(best.rhand)), slot));
				if (wanted != null)
				{
					missing.add("бижа (~" + PhantomHunterManager.money(HunterShopPrices.buyPrice(wanted)) + ")");
					missingPrice += HunterShopPrices.buyPrice(wanted);
				}
			}
		}
		worn.append(" бижа ").append(jewels).append('/').append(JEWEL_SLOTS.length);

		if (best != null)
		{
			final String setGrade = gradeName(grade(best.rhand));
			worn.append(missing.isEmpty() ? "; сет " + setGrade + " собран" : "; до сета " + setGrade + " не хватает: " + String.join(", ", missing) + " — всего ~" + PhantomHunterManager.money(missingPrice));
			for (PhantomTemplate.Gear gear : template.getAllGear())
			{
				if (grade(gear.rhand) > grade(best.rhand))
				{
					worn.append("; дальше — ").append(gradeName(grade(gear.rhand))).append(" с ").append(Math.max(gear.minLevel, expertiseLevel(grade(gear.rhand)))).append(" ур.");
					break;
				}
			}
		}
		final long due = professionDue(player);
		if (due > 0)
		{
			worn.append("; профа: дорос до следующей, но она стоит ").append(PhantomHunterManager.money(due)).append(gearBehind(player) ? " — оружие отстало от уровня, сначала шмот" : " — копишь, шмот пока не покупаешь");
		}
		final long clanLevel = PhantomHunterClans.levelSaving(player);
		if (clanLevel > 0)
		{
			worn.append("; уровень клана стоит ").append(PhantomHunterManager.money(clanLevel)).append(" из твоего кармана — копишь: не точишь и не вносишь в казну, шмот покупаешь как обычно");
		}
		final long scrolls = PhantomHeroDream.saving(player);
		if (scrolls > 0)
		{
			worn.append("; метишь в герои: на свитки заточки нужно ещё ").append(PhantomHunterManager.money(scrolls)).append(", на казну и сезонные покупки не тратишься");
		}
		return worn.toString();
	}

	/**
	 * Для стратега: сосы, стрелы и банки против запаса из PhantomHunters.ini.
	 * @return «сосы D 1500/2000, стрелы 2000/3000, банок 12/30»
	 */
	static String suppliesReport(Player player)
	{
		final StringBuilder sb = new StringBuilder();
		sb.append(caster(player) ? "BSS " : "сосы ").append(gradeName(weaponGrade(player))).append(' ').append(count(player, shotId(player))).append('/').append(PhantomHuntersConfig.HUNTER_SHOT_COUNT);
		final int ammo = ammoId(player);
		if (ammo > 0)
		{
			sb.append(", стрелы ").append(count(player, ammo)).append('/').append(PhantomHuntersConfig.HUNTER_AMMO_COUNT);
		}
		long potions = 0;
		for (int potion : HEALING_POTIONS)
		{
			potions += count(player, potion);
		}
		return sb.append(", банок ").append(potions).append('/').append(PhantomHuntersConfig.HUNTER_POTION_COUNT).toString();
	}

	// ---------- Покупка и продажа по решению стратега (протокол v1: BUY и SELL) ----------

	/** Названия бижи в порядке {@link #JEWEL_SLOTS}. */
	private static final String[] JEWEL_NAMES =
	{
		"ожерелье",
		"серьга",
		"серьга",
		"кольцо",
		"кольцо"
	};

	/**
	 * Вещь для стратега: шаблон, имя как в датапаке, цена (BUY — магазина, SELL — сколько даст NPC за все), сколько штук; у BUY — часть набора, грейд и по карману ли.
	 */
	record Offer(int itemId, String name, long price, long count, String part, String grade, boolean afford)
	{
	}

	/**
	 * @return свободная адена для BUY: всё, кроме запаса на {@value #SHOT_RESERVE} сосов своего грейда и платы за телепорт (выше {@code MaxFreeTeleportLevel})
	 */
	static long buyBudget(Player player)
	{
		return PhantomGuests.purse(player) - shotReserve(player) - travelReserve(player);
	}

	/**
	 * Для BUY: что лучше надетого продают в городе, куда он пойдёт ({@link #townGoods}), — то, что живой игрок купил бы сам, по цене продавца.
	 * Для каждой части набора — вещь лучшего разрешённого грейда, как у {@link #buyGear}: его набора, а не продают её — такая же того же грейда из продаваемых;
	 * не хватает на неё — ещё и грейдом ниже (если это лучше надетого). Бижа — из продаваемой: грейд не выше набора, в пустой слот или вместо бижи грейдом ниже.
	 * Грейд выше того, что продают в городе, сюда не попадает: его покупает TOWN по правилам ({@link #buyGear}).
	 * @return вещи в порядке частей (оружие первым, бижа последней) с пометкой, по карману ли ({@link #buyBudget}); пусто — в городе нечего купить лучше надетого
	 */
	static List<Offer> buyOffers(Player player, PhantomTemplate template)
	{
		return buyOffers(player, template, townGoods(player));
	}

	static List<Offer> buyOffers(Player player, PhantomTemplate template, Map<Integer, Long> goods)
	{
		final List<Offer> offers = new ArrayList<>();
		final List<PhantomTemplate.Gear> grades = allowedGrades(player, template);
		if (goods.isEmpty() || grades.isEmpty())
		{
			return offers;
		}

		final long budget = buyBudget(player);
		final int promised = PhantomCraftChain.promised(player); // эту вещь ему уже делают на заказ
		for (int i = 0; i < SLOTS.length; i++)
		{
			final int slot = SLOTS[i];
			if ((slot == promised) || blockedSlot(player, slot))
			{
				continue;
			}

			final Item current = player.getInventory().getPaperdollItem(slot);
			final int currentGrade = wornGrade(current);
			for (PhantomTemplate.Gear gear : grades)
			{
				final int itemId = itemFor(gear, slot);
				final ItemTemplate wanted = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
				if (wanted == null)
				{
					// Шлема, перчаток или ботинок в этом наборе нет (у NG-наборов так и задумано) — а продают: живой купил бы. Того же грейда, что набор.
					final int setGrade = grade(gear.rhand);
					if (!GENERIC_SLOTS.contains(slot) || (setGrade < 0))
					{
						continue;
					}
					if (setGrade <= currentGrade)
					{
						break;
					}
					final ItemTemplate item = soldForSlot(goods, slot, setGrade, budget);
					if (item == null)
					{
						continue;
					}
					final long price = goods.get(item.getId());
					offers.add(new Offer(item.getId(), item.getName(), price, 1, SLOT_NAMES[i], gradeName(item), price <= budget));
					if (price <= budget)
					{
						break;
					}
					continue;
				}
				if (!outranks(player, current, wanted) || ((current != null) && (current.getId() == itemId)))
				{
					break; // надетое не хуже этого грейда, ниже искать нечего
				}

				final ItemTemplate item = goods.containsKey(itemId) ? wanted : sold(goods, wanted, budget);
				if (item == null)
				{
					continue; // такого грейда в городе не продают — посмотреть грейд ниже
				}

				final long price = goods.get(item.getId());
				offers.add(new Offer(item.getId(), item.getName(), price, 1, SLOT_NAMES[i], gradeName(item), price <= budget));
				if (price <= budget)
				{
					break; // по карману — грейд ниже не нужен
				}
			}
		}

		final int setGrade = grade(grades.get(0).rhand);
		final Set<Integer> seen = new HashSet<>();
		// Обе серьги и оба кольца выбираются одинаково: весь товар перебираем раз на вид, а не на слот.
		final ItemTemplate[] jewels = soldJewels(goods, setGrade);
		for (int i = 0; i < JEWEL_SLOTS.length; i++)
		{
			final ItemTemplate item = jewels[jewelKind(JEWEL_SLOTS[i])];
			final Item current = player.getInventory().getPaperdollItem(JEWEL_SLOTS[i]);
			if ((item == null) || seen.contains(item.getId()) || ((current != null) && (current.getTemplate().getCrystalType().getLevel() >= item.getCrystalType().getLevel())))
			{
				continue;
			}

			seen.add(item.getId());
			final long price = goods.get(item.getId());
			offers.add(new Offer(item.getId(), item.getName(), price, 1, JEWEL_NAMES[i], gradeName(item), price <= budget));
		}
		if (PhantomGuests.is(player))
		{
			offers.removeIf(offer -> !PhantomGuests.mayBuy(player, ItemData.getInstance().getTemplate(offer.itemId())));
		}
		return offers;
	}

	/**
	 * Вещь того же вида, что {@code wanted}, из продаваемых в городе: то же место, тот же тип оружия или брони (и магическое ли оружие), тот же грейд;
	 * лучшая по карману (дороже — лучше), а не по карману ни одна — самая дешёвая.
	 * @return вещь или {@code null} — такой в городе не продают
	 */
	private static ItemTemplate sold(Map<Integer, Long> goods, ItemTemplate wanted, long budget)
	{
		ItemTemplate best = null;
		long bestPrice = 0;
		for (Map.Entry<Integer, Long> entry : goods.entrySet())
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
			if ((item == null) || (item.getBodyPart() != wanted.getBodyPart()) || (item.getItemType() != wanted.getItemType()) || (item.getCrystalType() != wanted.getCrystalType()) || (item.isWeapon() && (item.isMagicWeapon() != wanted.isMagicWeapon())) || item.isHeroItem() || item.isPvpItem() || (item.getTime() > 0))
			{
				continue;
			}

			final long price = entry.getValue();
			final boolean better = price <= budget ? (bestPrice > budget) || (price > bestPrice) : (bestPrice > budget) && (price < bestPrice);
			if ((best == null) || better)
			{
				best = item;
				bestPrice = price;
			}
		}
		return best;
	}

	/** Части, которые подходят любому классу: их BUY берёт из продаваемых, даже если в наборе шаблона их нет. */
	private static final Set<Integer> GENERIC_SLOTS = Set.of(Inventory.PAPERDOLL_HEAD, Inventory.PAPERDOLL_GLOVES, Inventory.PAPERDOLL_FEET);

	/**
	 * Шлем, перчатки или ботинки грейда {@code grade} из продаваемых в городе — когда в наборе шаблона этой части нет: лучшие по карману (дороже — лучше), а не по карману — самые дешёвые.
	 * @return вещь или {@code null} — такой в городе не продают
	 */
	private static ItemTemplate soldForSlot(Map<Integer, Long> goods, int slot, int grade, long budget)
	{
		ItemTemplate best = null;
		long bestPrice = 0;
		for (Map.Entry<Integer, Long> entry : goods.entrySet())
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
			if ((item == null) || !item.isArmor() || item.isHeroItem() || item.isPvpItem() || (Inventory.getPaperdollIndex(item.getBodyPart()) != slot) || (item.getCrystalType().getLevel() != grade))
			{
				continue;
			}

			final long price = entry.getValue();
			final boolean better = price <= budget ? (bestPrice > budget) || (price > bestPrice) : (bestPrice > budget) && (price < bestPrice);
			if ((best == null) || better)
			{
				best = item;
				bestPrice = price;
			}
		}
		return best;
	}

	/** @return вид бижи слота: 0 — ожерелье, 1 — серьга, 2 — кольцо */
	private static int jewelKind(int slot)
	{
		return slot == Inventory.PAPERDOLL_NECK ? 0 : (slot == Inventory.PAPERDOLL_REAR) || (slot == Inventory.PAPERDOLL_LEAR) ? 1 : 2;
	}

	/**
	 * Бижа из продаваемой в городе: обычная (как в {@link #jewels}), лучшего грейда не выше {@code grade}, в нём — самая дешёвая.
	 * Имя проверяется последним: регулярное выражение стоит дороже всех остальных условий вместе, а до него доходят только лучшие кандидаты.
	 * @return по виду ({@link #jewelKind}) вещь или {@code null} — такой в городе не продают
	 */
	private static ItemTemplate[] soldJewels(Map<Integer, Long> goods, int grade)
	{
		final ItemTemplate[] best = new ItemTemplate[3];
		final long[] bestPrice = new long[3];
		for (Map.Entry<Integer, Long> entry : goods.entrySet())
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
			if ((item == null) || !item.isArmor())
			{
				continue;
			}

			final BodyPart part = item.getBodyPart();
			final int kind = part == BodyPart.NECK ? 0 : (part == BodyPart.LR_EAR) || (part == BodyPart.R_EAR) || (part == BodyPart.L_EAR) ? 1 : (part == BodyPart.LR_FINGER) || (part == BodyPart.R_FINGER) || (part == BodyPart.L_FINGER) ? 2 : -1;
			final int level = item.getCrystalType().getLevel();
			if ((kind < 0) || (level > grade) || item.isHeroItem() || item.isPvpItem())
			{
				continue;
			}

			final int bestLevel = best[kind] == null ? -1 : best[kind].getCrystalType().getLevel();
			if (((level > bestLevel) || ((level == bestLevel) && (entry.getValue() < bestPrice[kind]))) && (item.getName() != null) && !JEWEL_SKIP.matcher(item.getName()).find())
			{
				best[kind] = item;
				bestPrice[kind] = entry.getValue();
			}
		}
		return best;
	}

	// ---------- Товары городов для BUY: торговцы NPC и GM-шоп ----------

	/** GM-шоп у гейткиперов (мод 0003): продаёт за адену по своим мультиселлам. Выключен TownGmShop — его нет в мире, и в выбор он не попадает. */
	static final int GM_SHOP = 50010;
	/** Торговец дальше этого от точки возврата в свой город — не в городе (форт, деревня в округе): охотник со свитком туда не попадёт. */
	private static final int TOWN_RADIUS = 6000;
	/** Товары городов: город (как у {@link MapRegionData#getClosestTownName}) → id вещи → цена. Пересобираются раз в {@link #TOWN_GOODS_TTL}: первый запрос бывает сразу после старта, когда не все NPC в мире, а налог замка меняется. */
	private static Map<String, Map<Integer, Long>> _townGoods;
	private static long _townGoodsAt;
	private static final long TOWN_GOODS_TTL = 30 * 60 * 1000;
	/** Что GM-шоп продаёт за адену — читается из мультиселлов один раз. */
	private static Map<Integer, Long> _gmShop;

	/**
	 * @return что продают в городе, куда он пойдёт (куда вернёт свиток, {@link PhantomReturnTown}): торговцы NPC — по своим спискам с налогом, как в RequestBuyItem, GM-шоп — по своим ценам; одно и то же — дешевле
	 */
	static Map<Integer, Long> townGoods(Player player)
	{
		final Map<String, Map<Integer, Long>> towns = townGoods();
		final Map<Integer, Long> goods = towns.get(PhantomReturnTown.name(player));
		return goods != null ? goods : towns.getOrDefault(MapRegionData.getInstance().getClosestTownName(player), Map.of());
	}

	private static synchronized Map<String, Map<Integer, Long>> townGoods()
	{
		final long now = System.currentTimeMillis();
		if ((_townGoods != null) && ((now - _townGoodsAt) < TOWN_GOODS_TTL))
		{
			return _townGoods;
		}

		final boolean first = _townGoods == null;
		final Map<String, Map<Integer, Long>> towns = new HashMap<>();
		final Set<Integer> listIds = fileIds("data/buylists", "data/buylists/custom");
		int merchants = 0;
		for (int npcId : PhantomCompat.merchantNpcIds(listIds))
		{
			for (Npc npc : townNpcs(npcId))
			{
				PhantomCompat.merchantGoods(npc, listIds, towns.computeIfAbsent(MapRegionData.getInstance().getClosestTownName(npc), town -> new HashMap<>()));
				merchants++;
			}
		}

		if (_gmShop == null)
		{
			_gmShop = gmShopGoods();
		}
		final Map<Integer, Long> gmShop = _gmShop;
		int gmShops = 0;
		if (!gmShop.isEmpty())
		{
			for (Npc npc : townNpcs(GM_SHOP))
			{
				final Map<Integer, Long> goods = towns.computeIfAbsent(MapRegionData.getInstance().getClosestTownName(npc), town -> new HashMap<>());
				gmShop.forEach((itemId, price) -> goods.merge(itemId, price, Math::min));
				gmShops++;
			}
		}
		final String summary = PhantomHunterOutfit.class.getSimpleName() + ": goods for BUY: " + towns.size() + " towns, " + merchants + " merchants (" + listIds.size() + " buylists), " + gmShops + " GM shops (" + gmShop.size() + " items).";
		if (first)
		{
			LOGGER.info(summary);
		}
		else
		{
			LOGGER.fine(summary);
		}
		_townGoods = towns;
		_townGoodsAt = now;
		return towns;
	}

	/**
	 * @return NPC с этим id, что стоят в городах: в мире и не дальше {@value #TOWN_RADIUS} от точки возврата в свой город
	 */
	private static List<Npc> townNpcs(int npcId)
	{
		final List<Npc> npcs = new ArrayList<>();
		for (Spawn spawn : SpawnTable.getInstance().getSpawns(npcId))
		{
			final Npc npc = spawn.getLastSpawn();
			final Location town = npc == null ? null : MapRegionData.getInstance().getTeleToLocation(npc, TeleportWhereType.TOWN);
			if ((town != null) && (npc.calculateDistance2D(town) <= TOWN_RADIUS))
			{
				npcs.add(npc);
			}
		}
		return npcs;
	}

	/**
	 * @return номера списков — имена файлов XML в папках датапака, как их читает BuyListData
	 */
	static Set<Integer> fileIds(String... dirs)
	{
		final Set<Integer> ids = new LinkedHashSet<>();
		for (String dir : dirs)
		{
			final File[] files = new File(ServerConfig.DATAPACK_ROOT, dir).listFiles((folder, name) -> name.endsWith(".xml"));
			if (files == null)
			{
				continue;
			}
			for (File file : files)
			{
				try
				{
					ids.add(Integer.parseInt(file.getName().replace(".xml", "")));
				}
				catch (NumberFormatException e)
				{
					// не список
				}
			}
		}
		return ids;
	}

	/**
	 * Что GM-шоп продаёт за адену: мультиселлы с его NPC ({@value #GM_SHOP}), у товара один ингредиент — адена, на выходе одна вещь. XML читается сам: у MultisellData хроник API разный.
	 * @return id вещи → цена
	 */
	private static Map<Integer, Long> gmShopGoods()
	{
		final Map<Integer, Long> goods = new HashMap<>();
		final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		for (String dir : new String[]
		{
			"data/multisell",
			"data/multisell/custom"
		})
		{
			final File[] files = new File(ServerConfig.DATAPACK_ROOT, dir).listFiles((folder, name) -> name.endsWith(".xml"));
			if (files == null)
			{
				continue;
			}
			for (File file : files)
			{
				try
				{
					final Document document = factory.newDocumentBuilder().parse(file);
					if (!forNpc(document, GM_SHOP))
					{
						continue;
					}

					final NodeList items = document.getElementsByTagName("item");
					for (int i = 0; i < items.getLength(); i++)
					{
						final Element item = (Element) items.item(i);
						final NodeList ingredients = item.getElementsByTagName("ingredient");
						final NodeList productions = item.getElementsByTagName("production");
						if ((ingredients.getLength() != 1) || (productions.getLength() != 1))
						{
							continue;
						}

						final Element ingredient = (Element) ingredients.item(0);
						final Element production = (Element) productions.item(0);
						if ("57".equals(ingredient.getAttribute("id")) && "1".equals(production.getAttribute("count")))
						{
							goods.merge(Integer.parseInt(production.getAttribute("id")), Long.parseLong(ingredient.getAttribute("count")), Math::min);
						}
					}
				}
				catch (Exception e)
				{
					LOGGER.warning(PhantomHunterOutfit.class.getSimpleName() + ": " + file.getName() + " — не прочитан для BUY: " + e.getMessage());
				}
			}
		}
		return goods;
	}

	/**
	 * @return мультиселл разрешён этому NPC ({@code <npcs><npc>id</npc></npcs>})
	 */
	private static boolean forNpc(Document document, int npcId)
	{
		final NodeList npcs = document.getElementsByTagName("npc");
		for (int i = 0; i < npcs.getLength(); i++)
		{
			if (String.valueOf(npcId).equals(npcs.item(i).getTextContent().strip()))
			{
				return true;
			}
		}
		return false;
	}

	/** Сколько вещей можно назвать в одном BUY: {@code [[BUY A; B; C]]}. */
	static final int MAX_BUY_NAMES = 3;

	/**
	 * Итог BUY списком: сколько купил и почему не всё.
	 * @param bought сколько вещей купил (купил бы — до похода проверяется только первая)
	 * @param why {@code null} — купил всё; иначе причина по-русски: ничего не купил — отказ, купил часть — про первую некупленную
	 */
	record Purchase(int bought, String why)
	{
	}

	/**
	 * BUY по решению стратега: одна вещь или список через «;» ({@code [[BUY A; B]]}, не больше {@value #MAX_BUY_NAMES}) — по порядку, пока хватает свободной адены ({@link #buyNamed}).
	 * До похода в город проверяется первая: не выйдет она — отказ; остальное — как хватит адены в городе. У списка причина — с именем: «не хватает адены на B: …», «B: нет в списке».
	 * @param arg аргумент из ответа модели
	 * @param dry только проверить — до похода в город
	 * @param log что сделал — для лога
	 */
	static Purchase buyNamedList(Player player, PhantomTemplate template, String arg, boolean dry, StringBuilder log)
	{
		final List<String> names = new ArrayList<>();
		for (String name : (arg == null ? "" : arg).split(";"))
		{
			if (!name.isBlank() && (names.size() < MAX_BUY_NAMES))
			{
				names.add(name.strip());
			}
		}
		if (names.isEmpty())
		{
			return new Purchase(0, "не назвал, что купить");
		}

		int bought = 0;
		for (String name : names)
		{
			final String why = buyNamed(player, template, name, dry, log);
			if (why != null)
			{
				return new Purchase(bought, names.size() == 1 ? why : why.startsWith("не хватает адены") ? why.replaceFirst("не хватает адены", "не хватает адены на " + name) : name + ": " + why);
			}
			bought++;
			if (dry)
			{
				break;
			}
		}
		return new Purchase(bought, null);
	}

	/**
	 * Купить у NPC вещь по имени из {@link #buyOffers} по цене продавца и надеть; снятое — {@link #retire}, как у покупок по правилам.
	 * @param name имя из ответа модели (без регистра и лишних пробелов)
	 * @param dry только проверить — до похода в город
	 * @param log что сделал — для лога
	 * @return {@code null} — купил (купил бы); иначе причина отказа по-русски — для {@code last}
	 */
	private static String buyNamed(Player player, PhantomTemplate template, String name, boolean dry, StringBuilder log)
	{
		final String wanted = normalize(name);
		if (wanted.isEmpty())
		{
			return "не назвал, что купить";
		}

		Offer offer = null;
		for (Offer candidate : buyOffers(player, template))
		{
			if (normalize(candidate.name()).equals(wanted))
			{
				offer = candidate;
				break;
			}
		}
		if (offer == null)
		{
			return notOffered(player, wanted);
		}
		if (!offer.afford())
		{
			return "не хватает адены: нужно " + PhantomHunterManager.money(offer.price()) + ", свободно " + PhantomHunterManager.money(Math.max(0, buyBudget(player)));
		}
		if (dry)
		{
			return null;
		}

		if (!PhantomCompat.reduceAdena(player, ItemProcessType.BUY, offer.price(), player, false))
		{
			return "не хватает адены: нужно " + PhantomHunterManager.money(offer.price()) + ", есть " + PhantomHunterManager.money(PhantomGuests.purse(player));
		}
		final Item added = player.getInventory().addItem(ItemProcessType.BUY, offer.itemId(), 1, player, null);
		if ((added == null) || !added.isEquipable())
		{
			return "не вышло купить";
		}

		final Item old = wear(player, added);
		PhantomCompat.refreshExpertisePenalty(player);
		player.broadcastUserInfo();
		syncShots(player);
		log.append(log.isEmpty() ? "" : ", ").append("buys ").append(offer.name()).append(" for ").append(offer.price()).append(" and wears it").append(old != null ? " (was " + old.getName() + ")" : "");
		return null;
	}

	/**
	 * Почему вещи нет в выборе BUY: она надета или надетое в её слоте не хуже — «уже надето», «надето лучше»; иначе (не из его набора, не его грейд, такой нет) — «нет в списке».
	 */
	private static String notOffered(Player player, String wanted)
	{
		for (int slot = 0; slot < Inventory.PAPERDOLL_TOTALSLOTS; slot++)
		{
			final Item worn = player.getInventory().getPaperdollItem(slot);
			if ((worn != null) && normalize(worn.getName()).equals(wanted))
			{
				return "уже надето: " + worn.getName();
			}
		}

		for (ItemTemplate item : ItemData.getInstance().getAllItems())
		{
			if ((item == null) || (!item.isWeapon() && !item.isArmor()) || npcOnly(item) || !normalize(item.getName()).equals(wanted))
			{
				continue;
			}

			final BodyPart part = item.getBodyPart();
			final int[] slots = JEWELS.contains(part) ? jewelSlots(part) : new int[]
			{
				BodyPart.getPaperdollIndex(part)
			};
			Item weakest = null;
			for (int slot : slots)
			{
				final Item worn = slot < 0 ? null : player.getInventory().getPaperdollItem(slot);
				if (worn == null)
				{
					weakest = null;
					break;
				}
				if ((weakest == null) || weaker(worn, weakest))
				{
					weakest = worn;
				}
			}
			if ((weakest != null) && (weakest.getTemplate().getCrystalType().getLevel() >= item.getCrystalType().getLevel()))
			{
				return "надето лучше: " + weakest.getName();
			}
			// Шлем, перчатки, ботинки вне набора: в выборе одна вещь на место — лучшая по карману. Эту продают, но она уже не по карману (списком купил что-то до неё).
			final Long price = GENERIC_SLOTS.contains(Inventory.getPaperdollIndex(part)) ? townGoods(player).get(item.getId()) : null;
			final long budget = buyBudget(player);
			if ((price != null) && (price > budget))
			{
				return "не хватает адены: нужно " + PhantomHunterManager.money(price) + ", свободно " + PhantomHunterManager.money(Math.max(0, budget));
			}
			break;
		}
		return "нет в списке";
	}

	/**
	 * Надеть купленное: бижу — в пустой слот её вида или вместо самой слабой (грейд, потом цена), остальное — в свой слот; снятое — {@link #retire}.
	 * @return снятая вещь или {@code null}
	 */
	static Item wear(Player player, Item item)
	{
		if (!PhantomGuests.mayWear(player, item))
		{
			return null;
		}
		final BodyPart part = item.getTemplate().getBodyPart();
		Item old = null;
		if (JEWELS.contains(part))
		{
			int target = -1;
			for (int slot : jewelSlots(part))
			{
				final Item worn = player.getInventory().getPaperdollItem(slot);
				if (worn == null)
				{
					old = null;
					target = -1;
					break;
				}
				if ((old == null) || weaker(worn, old))
				{
					old = worn;
					target = slot;
				}
			}
			// Освободить слот самой слабой: Inventory.equipItem кладёт бижу в первый пустой слот её вида.
			if (target >= 0)
			{
				player.getInventory().unEquipItemInSlot(target);
			}
		}
		else
		{
			final int slot = BodyPart.getPaperdollIndex(part);
			old = slot < 0 ? null : player.getInventory().getPaperdollItem(slot);
		}
		player.getInventory().equipItem(item);
		retire(player, old);
		return old;
	}

	/**
	 * @return {@code a} слабее {@code b}: грейд ниже, при равном — дешевле
	 */
	private static boolean weaker(Item a, Item b)
	{
		final int ga = a.getTemplate().getCrystalType().getLevel();
		final int gb = b.getTemplate().getCrystalType().getLevel();
		return (ga < gb) || ((ga == gb) && (a.getTemplate().getReferencePrice() < b.getTemplate().getReferencePrice()));
	}

	/**
	 * Для SELL: что из сумки купит NPC ({@link #junk}: не надето, не адена, не квестовое, не свои сосы, стрелы, банки и кристаллы на призыв), одинаковые — вместе;
	 * цена — сколько даст NPC (полцены магазина) за все.
	 * @return вещи, дорогое первым
	 */
	static List<Offer> sellOffers(Player player)
	{
		final Map<Integer, Offer> stacks = new LinkedHashMap<>();
		for (Item item : player.getInventory().getItems())
		{
			if (junk(player, item))
			{
				final long price = (item.getTemplate().getReferencePrice() / 2L) * item.getCount();
				stacks.merge(item.getId(), new Offer(item.getId(), item.getName(), price, item.getCount(), "", "", true), (a, b) -> new Offer(a.itemId(), a.name(), a.price() + b.price(), a.count() + b.count(), "", "", true));
			}
		}
		final List<Offer> offers = new ArrayList<>(stacks.values());
		offers.sort((a, b) -> Long.compare(b.price(), a.price()));
		return offers;
	}

	/**
	 * SELL по решению стратега: продать NPC за полцены все такие вещи из сумки (не надетые).
	 * @param name имя из ответа модели (без регистра и лишних пробелов)
	 * @param dry только проверить — до похода в город
	 * @param log что сделал — для лога
	 * @return {@code null} — продал (продал бы); иначе причина отказа по-русски — для {@code last}
	 */
	static String sellNamed(Player player, String name, boolean dry, StringBuilder log)
	{
		return sellNamed(player, name, dry, log, Set.of());
	}

	static String sellNamed(Player player, String name, boolean dry, StringBuilder log, Set<Integer> reserved)
	{
		final String wanted = normalize(name);
		if (wanted.isEmpty())
		{
			return "не назвал, что продать";
		}

		final List<Item> items = new ArrayList<>();
		boolean worn = false;
		boolean kept = false;
		for (Item item : player.getInventory().getItems())
		{
			if (!normalize(item.getName()).equals(wanted))
			{
				continue;
			}
			if (item.isEquipped())
			{
				worn = true;
			}
			else if (reserved.contains(item.getId()) || !junk(player, item))
			{
				kept = true;
			}
			else
			{
				items.add(item);
			}
		}
		if (items.isEmpty())
		{
			return worn ? "надето — сначала смени" : kept ? "это не на продажу: расходники или квестовое" : "нет у тебя такого";
		}
		if (dry)
		{
			return null;
		}

		long count = 0;
		long total = 0;
		for (Item item : items)
		{
			final long quantity = item.getCount();
			final long paid = sell(player, item);
			if ((paid == 0) && (COUNTER.get() != null))
			{
				return "торговец не принял товар";
			}
			count += quantity;
			total += paid;
		}
		log.append("sells ").append(count).append(" for ").append(total);
		return null;
	}

	/**
	 * Грейды его набора, которые уже можно (по уровню и экспертизе), лучший — первым.
	 */
	static List<PhantomTemplate.Gear> allowedGrades(Player player, PhantomTemplate template)
	{
		final int expertise = PhantomCompat.expertiseLevel(player);
		final List<PhantomTemplate.Gear> grades = new ArrayList<>();
		for (PhantomTemplate.Gear gear : template.getAllGear())
		{
			if ((gear.minLevel <= player.getLevel()) && (grade(gear.rhand) <= expertise))
			{
				grades.add(0, PhantomCardGear.gear(player, gear));
			}
		}
		return grades;
	}

	/**
	 * @return имя для сравнения с ответом модели: без регистра и лишних пробелов
	 */
	private static String normalize(String name)
	{
		return name == null ? "" : name.replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
	}

	/**
	 * @return грейд вещи как в датапаке хроники (NG, D … S84, R95, EVENT): без таблиц, поэтому и у грейдов Classic и Essence
	 */
	private static String gradeName(ItemTemplate item)
	{
		return item.getCrystalType().getLevel() == 0 ? "NG" : item.getCrystalType().name();
	}

	private static String gradeName(int grade)
	{
		return switch (grade)
		{
			case 0 -> "NG";
			case 1 -> "D";
			case 2 -> "C";
			case 3 -> "B";
			case 4 -> "A";
			case 5 -> "S";
			case 6 -> "S80";
			default -> "S84";
		};
	}

	/**
	 * @return с какого уровня грейд без штрафа (как у игроков H5)
	 */
	private static int expertiseLevel(int grade)
	{
		return switch (grade)
		{
			case 0 -> 1;
			case 1 -> 20;
			case 2 -> 40;
			case 3 -> 52;
			case 4 -> 61;
			case 5 -> 76;
			case 6 -> 80;
			default -> 84;
		};
	}

	/**
	 * @return хилка по уровню: до 20 — 1060, до 40 — 1061, дальше — 1539
	 */
	static int potionId(Player player)
	{
		return player.getLevel() < 20 ? HEALING_POTIONS[0] : player.getLevel() < 40 ? HEALING_POTIONS[1] : HEALING_POTIONS[2];
	}

	/**
	 * Авто-банка: своя хилка, а нет её — любая из оставшихся; пьёт на {@value #POTION_HP_PERCENT} % HP, если карточка класса не велит иначе.
	 */
	private static void syncPotion(Player player)
	{
		int potion = 0;
		for (int i = HEALING_POTIONS.length - 1; i >= 0; i--)
		{
			if (count(player, HEALING_POTIONS[i]) > 0)
			{
				potion = HEALING_POTIONS[i];
				if (potion == potionId(player))
				{
					break;
				}
			}
		}
		player.getAutoUseSettings().setAutoPotionItem(potion);
		player.getAutoPlaySettings().setAutoPotionPercent(PhantomClassCards.potion(player, POTION_HP_PERCENT));
	}

	/**
	 * Мага бьют вплотную ({@link PhantomMageRetreat}): хилку пить раньше.
	 * @return прежний порог: у охотника и личного напарника он разный, после боя вернуть надо именно его
	 */
	static int potionInDanger(Player player)
	{
		final int usual = player.getAutoPlaySettings().getAutoPotionPercent();
		player.getAutoPlaySettings().setAutoPotionPercent(Math.max(usual, POTION_HP_DANGER));
		return usual;
	}

	/**
	 * @return мана-банка по уровню: до 40 — 726, до 60 — 728, дальше — 10153, а в хронике без неё (Interlude) — 728
	 */
	private static int manaId(Player player)
	{
		if (player.getLevel() < 40)
		{
			return MANA_POTIONS[0];
		}
		return (player.getLevel() < 60) || (ItemData.getInstance().getTemplate(MANA_POTIONS[2]) == null) ? MANA_POTIONS[1] : MANA_POTIONS[2];
	}

	/**
	 * Слот маны: своя банка, а нет её — любая из оставшихся; пьёт на {@value #POTION_MP_PERCENT} % MP.
	 */
	private static void syncMana(Player player)
	{
		int potion = 0;
		for (int i = MANA_POTIONS.length - 1; i >= 0; i--)
		{
			if (count(player, MANA_POTIONS[i]) > 0)
			{
				potion = MANA_POTIONS[i];
				if (potion == manaId(player))
				{
					break;
				}
			}
		}
		PhantomCompat.setAutoMana(player, potion, POTION_MP_PERCENT);
	}

	/**
	 * Вышел из пати: слот маны пуст, дальше садится отдыхать, как все. Банки остаются до следующей пати, в хлам не идут ({@link #junk}).
	 */
	static void clearMana(Player player)
	{
		PhantomCompat.setAutoMana(player, 0, POTION_MP_PERCENT);
	}
	/** Вернуть мана-банку, которую убирал отход под неуязвимостью ({@link PhantomClassCards#escapes}). */
	static void mana(Player player, int itemId)
	{
		PhantomCompat.setAutoMana(player, itemId, POTION_MP_PERCENT);
	}


	/**
	 * Бижутерия (шея, две серьги, два кольца) — после полного сета брони: самая дешёвая обычная своего грейда, по цене магазина. Не хватает — копит.
	 * @param grade грейд шмота, который он сейчас носит по набору
	 * @param reserve запас на расходники и телепорт
	 * @param gift из стартового набора ({@link #kitFor}): даром, без запаса
	 * @return что купил
	 */
	private static List<String> buyJewels(Player player, int grade, long reserve, boolean gift, boolean kitOnly)
	{
		final List<String> bought = new ArrayList<>();
		for (int slot : JEWEL_SLOTS)
		{
			if (!PhantomGuests.mayBuy(player, slot, jewel(grade, slot)))
			{
				continue;
			}
			final int itemId = jewel(grade, slot);
			final ItemTemplate item = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
			final Item current = player.getInventory().getPaperdollItem(slot);
			if ((item == null) || HunterShopPrices.notForSale(item) || ((current != null) && (current.getTemplate().getCrystalType().getLevel() >= item.getCrystalType().getLevel())))
			{
				continue;
			}

			if (!gift && (((PhantomGuests.purse(player) - reserve) < HunterShopPrices.buyPrice(item)) || !PhantomCompat.reduceAdena(player, ItemProcessType.BUY, HunterShopPrices.buyPrice(item), player, false)))
			{
				break;
			}

			final Item added = player.getInventory().addItem(gift ? ItemProcessType.REWARD : ItemProcessType.BUY, itemId, 1, player, null);
			if (added == null)
			{
				break;
			}
			if (current != null)
			{
				player.getInventory().unEquipItemInSlot(slot);
			}
			player.getInventory().equipItem(added);
			if (!kitOnly)
			{
				retire(player, current);
			}
			bought.add(item.getName());
		}
		return bought;
	}

	/**
	 * @return самая дешёвая обычная бижутерия грейда для слота (нет в грейде — грейдом ниже); 0 — нет
	 */
	private static int jewel(int grade, int slot)
	{
		final int kind = slot == Inventory.PAPERDOLL_NECK ? 0 : (slot == Inventory.PAPERDOLL_REAR) || (slot == Inventory.PAPERDOLL_LEAR) ? 1 : 2;
		final int[][] catalog = jewels();
		for (int g = Math.min(7, grade); g >= 0; g--)
		{
			if (catalog[g][kind] > 0)
			{
				return catalog[g][kind];
			}
		}
		return 0;
	}

	/**
	 * Каталог бижутерии [грейд][шея, серьга, кольцо] — собирается один раз из ItemData: продаётся, передаётся, с ценой, без SA, наградных, ивентовых и геройских.
	 */
	private static synchronized int[][] jewels()
	{
		if (_jewels != null)
		{
			return _jewels;
		}

		final int[][] catalog = new int[8][3];
		final long[][] best = new long[8][3];
		for (ItemTemplate item : ItemData.getInstance().getAllItems())
		{
			if ((item == null) || !item.isArmor() || (HunterShopPrices.buyPrice(item) <= 0) || !item.isSellable() || !item.isTradeable() || item.isQuestItem() || item.isHeroItem() || item.isPvpItem() || npcOnly(item))
			{
				continue;
			}

			final BodyPart part = item.getBodyPart();
			final int kind = part == BodyPart.NECK ? 0 : (part == BodyPart.LR_EAR) || (part == BodyPart.R_EAR) || (part == BodyPart.L_EAR) ? 1 : (part == BodyPart.LR_FINGER) || (part == BodyPart.R_FINGER) || (part == BodyPart.L_FINGER) ? 2 : -1;
			final String name = item.getName();
			if ((kind < 0) || (name == null) || JEWEL_SKIP.matcher(name).find())
			{
				continue;
			}

			final int grade = Math.min(7, item.getCrystalType().getLevel());
			if ((catalog[grade][kind] == 0) || (HunterShopPrices.buyPrice(item) < best[grade][kind]))
			{
				catalog[grade][kind] = item.getId();
				best[grade][kind] = HunterShopPrices.buyPrice(item);
			}
		}
		_jewels = catalog;
		return catalog;
	}

	/**
	 * Докупить расходник до запаса по цене магазина.
	 * @return сколько купил
	 */
	private static long buy(Player player, int itemId, int stock, long budget)
	{
		if ((itemId > 0) && HunterShopPrices.notForSale(ItemData.getInstance().getTemplate(itemId)))
		{
			return 0; // в шопе только за жетоны или обменом — не покупает
		}
		final long price = Math.max(1, price(itemId));
		final long want = itemId <= 0 ? 0 : Math.min(stock - count(player, itemId), budget / price);
		if ((want <= 0) || !PhantomCompat.reduceAdena(player, ItemProcessType.BUY, want * price, player, false))
		{
			return 0;
		}

		PhantomCompat.addItem(player, ItemProcessType.BUY, itemId, want, null);
		return want;
	}

	/**
	 * @return почём пешка покупает вещь ({@link HunterShopPrices}: цена GM-шопа или, без неё, цена предмета)
	 */
	static long price(int itemId)
	{
		final ItemTemplate template = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
		return HunterShopPrices.buyPrice(template);
	}

	/**
	 * Шмот по частям: оружие, потом броня. Для каждой части — лучший разрешённый грейд из своего набора, на который хватает адены (с запасом на сосы, стрелы и телепорт); не хватает — грейдом ниже, если это лучше надетого; и на это нет — копит, следующие части не покупает.
	 * Оружие отстало от уровня ({@code behind}, {@link #gearBehind}) — не копит: оружие берёт из продаваемых ({@link #spareWeapon}), броня его не ждёт, только бижа ждёт всех. Старое — NPC за полцены.
	 * @return что купил — для лога
	 */
	/**
	 * Вещь только для NPC: флаг {@code for_npc} (Dailaon Knife, Giant Cannon, Dusk) или монстровое оружие без него — иконка {@code weapon_monster}
	 * (Silenos Blowgun, Dreadbane), имя «NPC only…» и «Monster Only…». У клиента нет на нём анимаций игрока — Т-поза. С 2026-11-06 ещё
	 * модель монстра в иконке ({@code weapon_mon_…}, {@code shield_mon_…}: Gracian Soldier) и имена «Exclusive to Monsters…», «For Monster…»,
	 * «For NPC…» — тот же признак в патче GM-шопа H5 {@code 0247}. В {@code tools/fake_players.py} ({@code npc_only}) остался узкий:
	 * расширенный в таблицах снаряжения пяти хроник ничего не находит (проверено 2026-11-06), а правку генератора пришлось бы сверять
	 * перегенерацией всех хроник.
	 */
	static boolean npcOnly(ItemTemplate item)
	{
		final String icon = item.getIcon();
		final String name = item.getName();
		return item.isForNpc() || ((icon != null) && (icon.contains("weapon_monster") || MON_ICON.matcher(icon).find())) || ((name != null) && (name.startsWith("NPC only") || name.startsWith("Monster Only") || name.startsWith("Exclusive to Monsters") || name.startsWith("For Monster") || name.startsWith("For NPC") || NPC_WEAPON_NAMES.contains(name)));
	}

	/**
	 * Оружие NPC без всех признаков выше. Lizardspear (2507) стоит как кинжал D, но цена и урон у него те же, что у Dailaon Knife:
	 * генератор давал его всем кинжальщикам на D, и они бегали в Т-позе (жалоба пользователя 2026-11-06). Остальные — по хватке
	 * из weapongrp клиентов High Five и Эпилога ({@code tools/weapon_grip_check.py}, 2026-11-07): у Draconic Peltast Weapon (кинжал D
	 * в GM-шопе) хватка NPC, как у Lizardspear; Airship Cannon Briquet и Baguette's Two-handed Hammer — с хваткой не своего типа.
	 * Elrokian Trap — ловушка Первобытного Острова: числится булавой A, физической атаки нет. Раньше набор давал её булавочникам, теперь они меняют её первой покупкой.
	 * Тот же список — {@code NPC_WEAPON_NAMES} в {@code tools/fake_players.py}.
	 */
	private static final java.util.Set<String> NPC_WEAPON_NAMES = java.util.Set.of("Lizardspear", "Draconic Peltast Weapon", "Airship Cannon Briquet", "Baguette's Two-handed Hammer", "Elrokian Trap", "_");

	/** Модель монстра в имени иконки: {@code icon.weapon_mon_gracia_soldier_sword_i00}, {@code icon.mon_dragon_centurion_spear_i00}. */
	private static final java.util.regex.Pattern MON_ICON = java.util.regex.Pattern.compile("(^|[._])mon_");

	/**
	 * Грейд надетого для сравнения с покупкой: пусто, не шмот или вещь только для NPC ({@link #npcOnly}) — -1, хуже любой: заменит первой же покупкой.
	 */
	static int wornGrade(Item current)
	{
		return (current == null) || current.isEtcItem() || npcOnly(current.getTemplate()) ? -1 : current.getTemplate().getCrystalType().getLevel();
	}

	/** Вещь своего набора уже лежит в сумке, а надето хуже: выдали заказ, когда пешка была в пати с игроком, или сервер перезапустился. Надевает и тот, кто покупает у прилавков ногами. */
	private static void wearOwn(Player player, List<PhantomTemplate.Gear> grades, boolean onFoot)
	{
		if (player.getPrivateStoreType() != PrivateStoreType.NONE)
		{
			return;
		}
		for (int slot : SLOTS)
		{
			if (blockedSlot(player, slot))
			{
				continue;
			}
			final Item current = player.getInventory().getPaperdollItem(slot);
			// У прилавка такую вещь ради грейда не снял бы, и здесь тоже. Кто покупает на месте, грейд сравнивает и дальше: пропуск привёл бы к покупке второй.
			if (onFoot && (current != null) && ((current.getEnchantLevel() > 3) || current.isAugmented() || current.getTemplate().isHeroItem()))
			{
				continue;
			}
			for (PhantomTemplate.Gear gear : grades)
			{
				final int itemId = itemFor(gear, slot);
				final ItemTemplate item = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
				if (item == null)
				{
					continue;
				}
				if (!outranks(player, current, item) || ((current != null) && (current.getId() == itemId)) || equipBought(player, itemId))
				{
					break;
				}
			}
		}
	}

	/** Лучник с мечом: лук того же грейда ему нужнее, даже если новичком он получил меч. Герою хозяина оружие другого вида не навязываем. */
	private static boolean needsBow(Player player, Item current, ItemTemplate wanted)
	{
		return PhantomClassCards.enabled() && !PhantomGuests.is(player) && (current != null) && current.isWeapon() && (wanted.getItemType() == WeaponType.BOW) && !isRanged(current.getId());
	}

	/** Warrior с дуалами: до второй профессии ударов под них нет, меч или дубина того же грейда ему нужнее. */
	private static boolean needsSword(Player player, Item current, ItemTemplate wanted)
	{
		return PhantomClassCards.enabled() && !PhantomGuests.is(player) && (player.getPlayerClass().getId() == WARRIOR) && (player.getLevel() < 40) && (current != null) && (current.getTemplate().getItemType() == WeaponType.DUAL)
			&& ((wanted.getItemType() == WeaponType.SWORD) || (wanted.getItemType() == WeaponType.BLUNT));
	}

	/** Орк-мистик живёт ударами: с них возвращается мана. Стартовый кастет к 15-му уже не пробивает, а до D-грейда ещё пять уровней. */
	private static boolean needsClaws(Player player, Item current, ItemTemplate wanted)
	{
		return PhantomClassCards.enabled() && !PhantomGuests.is(player) && (player.getPlayerClass().getId() == ORC_MYSTIC) && (current != null) && (current.getTemplate().getItemType() == WeaponType.DUALFIST)
			&& (wanted.getItemType() == WeaponType.DUALFIST) && (wanted.getReferencePrice() > (current.getTemplate().getReferencePrice() * 2L));
	}

	/** Вещь ему лучше надетой: грейдом старше, а лук лучнику с мечом, меч Warrior с дуалами и кастет получше орк-мистику — и того же грейда. */
	static boolean outranks(Player player, Item current, ItemTemplate wanted)
	{
		final int level = wanted.getCrystalType().getLevel();
		final int worn = wornGrade(current);
		return (level > worn) || ((level == worn) && (needsBow(player, current, wanted) || needsSword(player, current, wanted) || needsClaws(player, current, wanted)));
	}

	static List<String> buyGear(Player player, PhantomTemplate template, long professionReserve, boolean behind, boolean kitOnly)
	{
		final List<String> bought = new ArrayList<>();
		final List<PhantomTemplate.Gear> grades = allowedGrades(player, template);
		wearOwn(player, grades, kitOnly);

		// Стартовый набор, как у игрока (раздел 4.104): вещи лучшего грейда своего набора, если это NG, D или C, — даром, один раз на грейд; адена остаётся на профу и расходники.
		final String kit = kitFor(player, grades);
		if (kitOnly && (kit == null))
		{
			return bought;
		}
		boolean kitGiven = false;
		boolean stopped = false;
		final int promised = kitOnly ? -1 : PhantomCraftChain.promised(player);
		for (int slot : SLOTS)
		{
			// Штаны к цельному доспеху и щит к двуручу не покупаются: надев их, он снял бы доспех или оружие.
			if (blockedSlot(player, slot))
			{
				continue;
			}

			final Item current = player.getInventory().getPaperdollItem(slot);
			final int currentGrade = wornGrade(current);
			boolean saving = false; // есть вещь лучше надетой, но не хватает ни на один грейд
			for (PhantomTemplate.Gear gear : grades)
			{
				final int itemId = itemFor(gear, slot);
				if (itemId <= 0)
				{
					continue;
				}

				final ItemTemplate item = ItemData.getInstance().getTemplate(itemId);
				if (HunterShopPrices.notForSale(item))
				{
					continue; // в шопе только за жетоны или обменом — посмотреть грейд ниже
				}
				if ((item == null) || !outranks(player, current, item) || ((current != null) && (current.getId() == itemId)))
				{
					break; // надетое не хуже этого грейда, ниже искать нечего
				}
				if (!PhantomGuests.mayBuy(player, item))
				{
					saving = false; // надетое хозяином не снимает, а его запасную надевает только он сам
					break;
				}
				if (slot == promised)
				{
					saving = false; // эту вещь ему уже делают на заказ
					break;
				}
				saving = true;
				final boolean gift = (kit != null) && (gear == grades.get(0));
				if (kitOnly && !gift)
				{
					break;
				}

				// Запас на расходники того грейда, под который покупается (новое оружие меняет грейд сосов).
				final int g = Math.min(7, grade(gear.rhand));
				final long ammoReserve = slot == Inventory.PAPERDOLL_RHAND ? ammoReserve(item, g) : ammoReserve(player);
				final long reserve = (price(shotId(caster(player, gear), g)) * SHOT_RESERVE) + ammoReserve + travelReserve(player) + professionReserve;
				if (!gift && ((PhantomGuests.purse(player) - reserve) < HunterShopPrices.buyPrice(item)))
				{
					continue; // не хватает — посмотреть грейд ниже
				}

				if (!gift && !PhantomCompat.reduceAdena(player, ItemProcessType.BUY, HunterShopPrices.buyPrice(item), player, false))
				{
					break;
				}

				saving = false;
				final Item added = player.getInventory().addItem(gift ? ItemProcessType.REWARD : ItemProcessType.BUY, itemId, 1, player, null);
				if ((added != null) && added.isEquipable())
				{
					player.getInventory().equipItem(added);
					if (!kitOnly)
					{
						retire(player, current);
					}
					bought.add(item.getName());
					kitGiven |= gift;
				}
				break;
			}

			// Не хватает на эту вещь — копит на неё, остальное потом (сначала оружие, как у игроков).
			if (saving)
			{
				stopped = true;
				if (!behind)
				{
					break;
				}

				final ItemTemplate spare = !kitOnly && (slot == Inventory.PAPERDOLL_RHAND) ? spareWeapon(player, ItemData.getInstance().getTemplate(grades.get(0).rhand), currentGrade) : null;
				if ((spare != null) && PhantomGuests.mayBuy(player, spare) && PhantomCompat.reduceAdena(player, ItemProcessType.BUY, townGoods(player).get(spare.getId()), player, false))
				{
					final Item added = player.getInventory().addItem(ItemProcessType.BUY, spare.getId(), 1, player, null);
					if ((added != null) && added.isEquipable())
					{
						player.getInventory().equipItem(added);
						retire(player, current);
						bought.add(spare.getName());
					}
				}
			}
		}

		// Броня собрана — бижутерия своего грейда (из набора — и без полной брони, она в наборе тоже).
		if ((!stopped || (kit != null)) && !grades.isEmpty())
		{
			final int g = Math.min(7, grade(grades.get(0).rhand));
			final long reserve = (price(shotId(caster(player, grades.get(0)), g)) * SHOT_RESERVE) + ammoReserve(player) + travelReserve(player) + professionReserve;
			final List<String> jewels = buyJewels(player, g, reserve, kit != null, kitOnly);
			bought.addAll(jewels);
			kitGiven |= (kit != null) && !jewels.isEmpty();
		}

		// Набор взят: отметка на грейд (та же, что у доски) и, как в наборе игрока, 1000 сосов, луку — ещё 1000 стрел.
		if (kitGiven)
		{
			final int g = grade(grades.get(0).rhand);
			player.getVariables().set(kit, true);
			PhantomCompat.addItem(player, ItemProcessType.REWARD, shotId(caster(player, grades.get(0)), g), KIT_SHOTS, null);
			if (ammoId(player) > 0)
			{
				PhantomCompat.addItem(player, ItemProcessType.REWARD, ammoId(player), KIT_SHOTS, null);
			}
			bought.add(0, "стартовый набор " + gradeName(g));
		}

		if (!bought.isEmpty())
		{
			PhantomCompat.refreshExpertisePenalty(player);
			player.broadcastUserInfo();
		}
		return bought;
	}

	// ---------- Стартовый набор (раздел 4.104) ----------

	/**
	 * Выключатель TownStarterKits в config/Custom/L2HubTown.ini — тот же, что у доски Alt+B. Нет файла или ключа — на хронике наборов нет (Classic, Essence), выключено.
	 * Файл перечитывается не чаще раза в минуту: окно лаунчера меняет его на ходу.
	 */
	static synchronized boolean starterKits()
	{
		final long now = System.currentTimeMillis();
		if ((now - _kitsReadAt) < 60000)
		{
			return _kits;
		}
		_kitsReadAt = now;
		boolean on = false;
		if (TOWN_CONFIG.isFile())
		{
			try (java.io.Reader reader = java.nio.file.Files.newBufferedReader(TOWN_CONFIG.toPath(), java.nio.charset.StandardCharsets.UTF_8))
			{
				final java.util.Properties properties = new java.util.Properties();
				properties.load(reader);
				final String value = properties.getProperty("TownStarterKits");
				on = (value != null) && !"false".equalsIgnoreCase(value.trim());
			}
			catch (Exception e)
			{
				LOGGER.warning("L2Hub: " + TOWN_CONFIG + " не прочитан, стартовых наборов охотникам нет: " + e.getMessage());
			}
		}
		_kits = on;
		return on;
	}

	/**
	 * Набор, который охотник может взять сейчас: лучший грейд его набора по уровню и экспертизе — NG, D или C, наборы включены, этот набор он ещё не брал.
	 * @param grades грейды его набора, лучший — первым (как в {@link #buyGear})
	 * @return переменная набора или {@code null} — набора нет
	 */
	private static String kitFor(Player player, List<PhantomTemplate.Gear> grades)
	{
		// Набор даётся один раз, и берёт его хозяин.
		if (grades.isEmpty() || PhantomGuests.is(player))
		{
			return null;
		}
		final int grade = grade(grades.get(0).rhand);
		return (grade < KIT_VARIABLES.length) && !player.getVariables().getBoolean(KIT_VARIABLES[grade], false) && starterKits() ? KIT_VARIABLES[grade] : null;
	}

	/**
	 * Повод идти в город ({@code PhantomHunterManager.needsTown}): дорос до 20-го или 40-го, набор нового грейда ждёт, а оружие ещё старого.
	 */
	static boolean kitWaiting(Player player, PhantomTemplate template)
	{
		final int expertise = PhantomCompat.expertiseLevel(player);
		PhantomTemplate.Gear best = null;
		for (PhantomTemplate.Gear gear : template.getAllGear())
		{
			if ((gear.minLevel <= player.getLevel()) && (grade(gear.rhand) <= expertise))
			{
				best = gear; // как в buyGear: последний подходящий — лучший
			}
		}
		return (best != null) && (kitFor(player, List.of(best)) != null) && (wornGrade(player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND)) < grade(best.rhand));
	}

	/**
	 * Оружие для того, кто отстал от уровня, а на своё из набора не хватает ни в одном грейде: продаётся в городе, лучше надетого, по экспертизе, по карману (с запасом на сосы, стрелы и телепорт).
	 * Того же рода, что своё: магическое к магическому, лук к луку; ближнему бою годятся ещё мечи и дубины, если своего вида ему не по карману. Лучший грейд, в нём — самое дешёвое: останется на броню.
	 * @param wanted оружие из его набора
	 * @param currentGrade грейд надетого
	 * @return вещь или {@code null} — такой нет
	 */
	private static ItemTemplate spareWeapon(Player player, ItemTemplate wanted, int currentGrade)
	{
		if (wanted == null)
		{
			return null;
		}

		final int expertise = PhantomCompat.expertiseLevel(player);
		final boolean ranged = isRanged(wanted.getId());
		final long teleport = travelReserve(player);
		ItemTemplate best = null;
		long bestPrice = 0;
		for (Map.Entry<Integer, Long> entry : townGoods(player).entrySet())
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
			if ((item == null) || !item.isWeapon() || item.isHeroItem() || item.isPvpItem() || (item.isMagicWeapon() != wanted.isMagicWeapon()))
			{
				continue;
			}

			// Танцору и Soul Breaker меч взамен не годится: без дуалов и рапиры у них нет ударов. Певцу — только одной рукой, со щитом.
			final boolean own = own(player, wanted);
			if (own && (item.getBodyPart() != wanted.getBodyPart()))
			{
				continue;
			}
			final boolean kind = (item.getItemType() == wanted.getItemType()) || (!ranged && (!own || SWORDSINGERS.contains(player.getPlayerClass().getId())) && ((item.getItemType() == WeaponType.SWORD) || (item.getItemType() == WeaponType.BLUNT)));
			final int grade = item.getCrystalType().getLevel();
			if (!kind || (grade <= currentGrade) || (grade > expertise) || (entry.getValue() <= 0) || (item.getName() == null) || npcOnly(item) || JEWEL_SKIP.matcher(item.getName()).find())
			{
				continue;
			}

			final long reserve = weaponSupplies(player, item) + teleport;
			if ((PhantomGuests.purse(player) - reserve) < entry.getValue())
			{
				continue;
			}

			final int bestGrade = best == null ? -1 : best.getCrystalType().getLevel();
			if ((grade > bestGrade) || ((grade == bestGrade) && (entry.getValue() < bestPrice)))
			{
				best = item;
				bestPrice = entry.getValue();
			}
		}
		return best;
	}

	/**
	 * Снятое после покупки: NPC за полцены; с грейдом ({@code HunterSellOldGear}) — в сумку, на рынок: у младших охотников и у игрока на него спрос,
	 * а NPC оно уйдёт само, если дважды не продастся в лавке или окажется дешевле порога лавки ({@link #sellJunk}).
	 */
	private static void retire(Player player, Item old)
	{
		if ((old == null) || old.isEquipped() || old.isEtcItem() || PhantomClanStock.isLoan(player, old))
		{
			return;
		}
		if (PhantomHuntersConfig.HUNTER_SELL_OLD_GEAR && (old.getTemplate().getCrystalType().getLevel() > 0) && old.isTradeable())
		{
			return;
		}
		sell(player, old);
	}

	/**
	 * Купленное в своей лавке скупки — надеть, как покупку в магазине ({@link #buyGear}), снятое — {@link #retire}.
	 * @param player охотник
	 * @param itemId что скупал
	 * @return надел
	 */
	static boolean equipBought(Player player, int itemId)
	{
		Item item = null;
		for (Item candidate : player.getInventory().getAllItemsByItemId(itemId))
		{
			if (!candidate.isEquipped() && candidate.isEquipable() && PhantomGuests.mayWear(player, candidate))
			{
				item = candidate;
				break;
			}
		}
		if ((item == null) || (item.getTemplate().getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)))
		{
			return false;
		}

		final int slot = BodyPart.getPaperdollIndex(item.getTemplate().getBodyPart());
		final Item current = slot < 0 ? null : player.getInventory().getPaperdollItem(slot);
		player.getInventory().equipItem(item);
		retire(player, current);
		PhantomCompat.refreshExpertisePenalty(player);
		player.broadcastUserInfo();
		return true;
	}

	/**
	 * @return место надетой в слоте вещи или {@code null}
	 */
	static BodyPart wornBodyPart(Player player, int slot)
	{
		final Item item = slot < 0 ? null : player.getInventory().getPaperdollItem(slot);
		return item == null ? null : item.getTemplate().getBodyPart();
	}

	static boolean blockedSlot(Player player, int slot)
	{
		return ((slot == Inventory.PAPERDOLL_LEGS) && (wornBodyPart(player, Inventory.PAPERDOLL_CHEST) == BodyPart.FULL_ARMOR))
			|| ((slot == Inventory.PAPERDOLL_LHAND) && (wornBodyPart(player, Inventory.PAPERDOLL_RHAND) == BodyPart.LR_HAND));
	}

	private static boolean isRanged(int itemId)
	{
		final ItemTemplate item = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
		return (item != null) && item.isWeapon() && ((item.getItemType() == WeaponType.BOW) || PhantomCompat.isCrossbow(item.getItemType()));
	}

	/**
	 * Удачный дроп: разрешённого грейда и дороже надетого. Оружие — того же вида и хвата (и магическое у мага), броня — того же типа и места; бижутерия — в пустой слот или вместо самой дешёвой. Старое потом уйдёт NPC как хлам.
	 * @return сколько вещей надел
	 */
	static int equipBetterDrops(Player player)
	{
		final int expertise = PhantomCompat.expertiseLevel(player);
		int count = 0;
		final List<Item> items = new ArrayList<>(player.getInventory().getItems());
		if (PhantomWallet.careful())
		{
			// Сначала корпус задаёт комплект, после остальных частей имеет смысл проверять щит.
			items.sort(java.util.Comparator.comparingInt(i -> switch (BodyPart.getPaperdollIndex(i.getTemplate().getBodyPart()))
			{
				case Inventory.PAPERDOLL_CHEST -> 0;
				case Inventory.PAPERDOLL_LHAND -> 2;
				default -> 1;
			}));
		}
		for (Item item : items)
		{
			if (item.isEquipped() || !item.isEquipable() || (!item.isWeapon() && !item.isArmor()) || npcOnly(item.getTemplate()) || (item.getTemplate().getCrystalType().getLevel() > expertise) || !PhantomGuests.mayWear(player, item))
			{
				continue;
			}

			final ItemTemplate drop = item.getTemplate();
			if (JEWELS.contains(drop.getBodyPart()))
			{
				if (equipJewel(player, item))
				{
					count++;
				}
				continue;
			}

			if (rankForSlot(player, item) == 0)
			{
				continue;
			}

			player.getInventory().equipItem(item);
			count++;
		}

		if (count > 0)
		{
			PhantomCompat.refreshExpertisePenalty(player);
			player.broadcastUserInfo();
		}
		return count;
	}

	/**
	 * Вещь из чужой лавки — апгрейд (патч 0035, рынок): те же правила, что у удачного дропа ({@link #equipBetterDrops}) — разрешённого грейда,
	 * того же вида, хвата и места, дороже надетого; бижутерия — если наденет: есть пустой слот её вида или она дороже самой дешёвой надетой (патч 0041).
	 * @param player охотник
	 * @param item вещь продавца
	 * @return надел бы вместо своей
	 */
	static boolean isUpgrade(Player player, Item item)
	{
		return upgradeRank(player, item) > 0;
	}

	/** Одинаковые правила у витрины и при примерке. Единица — обычное улучшение, выше — приоритет комплекта. */
	static double upgradeRank(Player player, Item item)
	{
		final ItemTemplate drop = item.getTemplate();
		if (!item.isEquipable() || (!item.isWeapon() && !item.isArmor()) || npcOnly(drop) || (drop.getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)) || !PhantomGuests.mayWear(player, item))
		{
			return 0;
		}
		if (JEWELS.contains(drop.getBodyPart()))
		{
			return PhantomWallet.careful() ? PhantomCompat.jewelRank(player, item, false) : (jewelUpgrade(player, drop) ? 1 : 0);
		}
		return rankForSlot(player, item);
	}

	private static double rankForSlot(Player player, Item item)
	{
		final ItemTemplate drop = item.getTemplate();
		final int slot = BodyPart.getPaperdollIndex(drop.getBodyPart());
		final Item current = slot < 0 ? null : player.getInventory().getPaperdollItem(slot);
		if (PhantomWallet.careful() && item.isWeapon())
		{
			return PhantomCompat.weaponRank(player, item);
		}
		if (PhantomWallet.careful() && item.isArmor() && PhantomWallet.setSlot(slot))
		{
			final int rank = PhantomCompat.setRank(player, item, slot, current);
			if (rank >= 0)
			{
				return rank;
			}
		}
		if ((current == null) || current.isEtcItem() || (current.getTemplate().getItemType() != drop.getItemType()) || (current.getTemplate().getBodyPart() != drop.getBodyPart()) || (!npcOnly(current.getTemplate()) && (drop.getReferencePrice() <= current.getTemplate().getReferencePrice())))
		{
			return 0;
		}
		return !item.isWeapon() || (drop.isMagicWeapon() == current.getTemplate().isMagicWeapon()) ? 1 : 0;
	}

	/**
	 * Свободная адена (патч 0035): за вычетом того, что отложено на профу, запаса на сосы и платы за телепорт.
	 * @param player охотник
	 * @return сколько можно потратить на рынке
	 */
	static long freeAdena(Player player)
	{
		return buyBudget(player) - professionReserve(player);
	}

	static long shotReserve(Player player)
	{
		return price(ordinaryShot(player)) * SHOT_RESERVE;
	}

	/** Сколько адены можно отдать за кристаллы призыва: четверть свободной, а копит на профу или клан — десятая всей. По этим деньгам и решает идти за ними, и покупает. */
	static long crystalBudget(Player player)
	{
		final long purse = PhantomGuests.purse(player);
		final long free = purse - professionReserve(player) - travelReserve(player) - PhantomHunterClans.levelSaving(player);
		return Math.max(free / 4, purse / 10);
	}

	static long travelReserve(Player player)
	{
		return PhantomFares.reserve(player);
	}

	/** При смене оружия сохраняем запас и под новый грейд, включая болты арбалета. */
	static long weaponSupplies(Player player, Item item)
	{
		return weaponSupplies(player, item.getTemplate());
	}

	static long weaponSupplies(Player player, ItemTemplate weapon)
	{
		final int grade = Math.min(7, weapon.getCrystalType().getLevel());
		return (price(shotId(caster(player, weapon), grade)) * SHOT_RESERVE) + ammoReserve(weapon, grade);
	}

	private static long ammoReserve(ItemTemplate weapon, int grade)
	{
		final Object type = weapon.getItemType();
		final int ammo = type == WeaponType.BOW ? ARROWS[grade] : PhantomCompat.isCrossbow(type) ? BOLTS[grade] : 0;
		return ammo > 0 ? price(ammo) * AMMO_RESERVE : 0;
	}

	static long ammoReserve(Player player)
	{
		final int ammo = ammoId(player);
		return ammo > 0 ? price(ammo) * AMMO_RESERVE : 0;
	}

	/**
	 * Адена на то, что может подождать: заточка и взнос в казну. У главы, что копит на уровень клана ({@link PhantomHunterClans#levelSaving}), — за вычетом его цены; шмот, профа и рынок считают по {@link #freeAdena}.
	 * @param player охотник
	 * @return сколько можно потратить на необязательное
	 */
	static long spareAdena(Player player)
	{
		return freeAdena(player) - PhantomHunterClans.levelSaving(player) - PhantomDreams.saving(player);
	}

	/**
	 * Сколько адены не хватает на ближайшую цель (патч 0035, лавка от нужды): на профу, до которой дорос, или на первую вещь, на которую копит ({@link #buyGear}).
	 * @param player охотник
	 * @param template его шаблон
	 * @return нехватка; 0 — ни на что не копит, всё по карману
	 */
	static long shortfall(Player player, PhantomTemplate template)
	{
		final long due = professionReserve(player);
		if (due > PhantomGuests.purse(player))
		{
			return due - PhantomGuests.purse(player);
		}
		final Want want = gearWant(player, template, due);
		return want == null ? 0 : want.missing();
	}

	/**
	 * Вещь, на которую копит (рынок, лавка скупки): первая из {@link #buyGear}, на которую не хватает ни в одном грейде, — самый дешёвый из этих грейдов.
	 * @param itemId вещь
	 * @param price её цена в магазине
	 * @param missing сколько не хватает с учётом запаса на сосы, стрелы, телепорт и профу: потратить на неё можно {@code price − missing}
	 */
	record Want(int itemId, long price, long missing)
	{
	}

	/**
	 * @param player охотник
	 * @param template его шаблон
	 * @return вещь, на которую копит, или {@code null}: копит на профу или всё по карману
	 */
	static Want want(Player player, PhantomTemplate template)
	{
		final long due = professionReserve(player);
		return due > PhantomGuests.purse(player) ? null : gearWant(player, template, due);
	}

	/**
	 * Сухой прогон {@link #buyGear}: по тем же правилам и в том же порядке «покупает» на бумаге; первая вещь, на которую не хватает ни в одном грейде, — нехватка до самой дешёвой из них.
	 */
	private static Want gearWant(Player player, PhantomTemplate template, long professionReserve)
	{
		return gearWant(player, template, professionReserve, null);
	}

	/** Объяснение по запросу. В обычном расчёте рынка дополнительный список не создаётся. */
	static Want gearWant(Player player, PhantomTemplate template, long professionReserve, List<Want> affordable)
	{
		final List<PhantomTemplate.Gear> grades = allowedGrades(player, template);
		final String kit = kitFor(player, grades); // вещи из стартового набора — даром, на них не копит
		long adena = PhantomGuests.purse(player);
		long wornAmmo = ammoReserve(player);
		final int promised = PhantomCraftChain.promised(player);
		for (int slot : SLOTS)
		{
			if ((slot == promised) || blockedSlot(player, slot))
			{
				continue;
			}

			final Item current = player.getInventory().getPaperdollItem(slot);
			final int currentGrade = wornGrade(current);
			Want missing = null;
			boolean bought = false;
			for (PhantomTemplate.Gear gear : grades)
			{
				final int itemId = itemFor(gear, slot);
				if (itemId <= 0)
				{
					continue;
				}

				final ItemTemplate item = ItemData.getInstance().getTemplate(itemId);
				if (HunterShopPrices.notForSale(item))
				{
					continue;
				}
				if ((item == null) || !outranks(player, current, item) || ((current != null) && (current.getId() == itemId)))
				{
					break;
				}
				if (!PhantomGuests.mayBuy(player, item))
				{
					break;
				}
				final int g = Math.min(7, grade(gear.rhand));
				final long ammoReserve = slot == Inventory.PAPERDOLL_RHAND ? ammoReserve(item, g) : wornAmmo;
				if ((kit != null) && (gear == grades.get(0)))
				{
					wornAmmo = ammoReserve;
					bought = true;
					break;
				}

				final long reserve = (price(shotId(caster(player, gear), g)) * SHOT_RESERVE) + ammoReserve + travelReserve(player) + professionReserve;
				if ((adena - reserve) >= HunterShopPrices.buyPrice(item))
				{
					if ((affordable != null) && affordable.isEmpty())
					{
						affordable.add(new Want(itemId, HunterShopPrices.buyPrice(item), 0));
					}
					adena -= HunterShopPrices.buyPrice(item);
					// Для следующих слотов считаем боеприпасы к уже выбранному оружию.
					wornAmmo = ammoReserve;
					bought = true;
					break;
				}
				missing = new Want(itemId, HunterShopPrices.buyPrice(item), (HunterShopPrices.buyPrice(item) + reserve) - adena); // грейдом ниже — дешевле: остаётся самая маленькая нехватка
			}
			if (!bought && (missing != null) && (missing.missing() > 0))
			{
				return missing;
			}
		}
		return null;
	}

	/**
	 * Бижутерия с рынка (патч 0041): надел бы, как в {@link #equipJewel}, — есть пустой слот её вида или она дороже самой дешёвой надетой.
	 */
	private static boolean jewelUpgrade(Player player, ItemTemplate drop)
	{
		long cheapest = Long.MAX_VALUE;
		for (int slot : jewelSlots(drop.getBodyPart()))
		{
			final Item worn = player.getInventory().getPaperdollItem(slot);
			if (worn == null)
			{
				return true;
			}
			cheapest = Math.min(cheapest, worn.getTemplate().getReferencePrice());
		}
		return cheapest < drop.getReferencePrice();
	}

	static int[] jewelSlots(BodyPart part)
	{
		final int[] slots;
		switch (part)
		{
			case NECK:
			{
				slots = new int[]
				{
					Inventory.PAPERDOLL_NECK
				};
				break;
			}
			case R_EAR:
			case L_EAR:
			case LR_EAR:
			{
				slots = new int[]
				{
					Inventory.PAPERDOLL_REAR,
					Inventory.PAPERDOLL_LEAR
				};
				break;
			}
			default:
			{
				slots = new int[]
				{
					Inventory.PAPERDOLL_RFINGER,
					Inventory.PAPERDOLL_LFINGER
				};
				break;
			}
		}
		return slots;
	}

	private static boolean equipJewel(Player player, Item item)
	{
		if (PhantomWallet.careful())
		{
			return PhantomCompat.jewelRank(player, item, true) > 0;
		}
		final int[] slots = jewelSlots(item.getTemplate().getBodyPart());
		Item cheapest = null;
		for (int slot : slots)
		{
			final Item worn = player.getInventory().getPaperdollItem(slot);
			if (worn == null)
			{
				player.getInventory().equipItem(item);
				return true;
			}
			if (!PhantomGuests.mayReplace(player, worn, item))
			{
				continue;
			}
			if ((cheapest == null) || (worn.getTemplate().getReferencePrice() < cheapest.getTemplate().getReferencePrice()))
			{
				cheapest = worn;
			}
		}

		if ((cheapest == null) || (cheapest.getTemplate().getReferencePrice() >= item.getTemplate().getReferencePrice()))
		{
			return false;
		}

		player.getInventory().unEquipItemInSlot(cheapest.getLocationSlot());
		player.getInventory().equipItem(item);
		return true;
	}

	/**
	 * Хлам — NPC за полцены: всё ненадетое, что продаётся и дешевле порога лавки, и то, что дважды не продалось в лавке. Адена, сосы и стрелы своего грейда, квестовое не трогаются.
	 * @return сколько адены выручил
	 */
	static long sellJunk(Player player, Map<Integer, Integer> unsold)
	{
		return sellJunk(player, unsold, Set.of());
	}

	static long sellJunk(Player player, Map<Integer, Integer> unsold, Set<Integer> reserved)
	{
		long total = 0;
		final boolean emergency = PhantomHunterLoot.pressured(player);
		final BulkSale bulk = PhantomHuntersConfig.HUNTER_SELL_TOGETHER ? BULK.get() : null;
		final List<Item> batch = new ArrayList<>();
		for (Item item : PhantomHunterLoot.saleOrder(player))
		{
			if (reserved.contains(item.getId()) || !junk(player, item) || PhantomHunterLoot.keep(item))
			{
				continue;
			}
			// В лавку — пока сумка не переполнена; в аварию продаётся и товар лавки, кроме апгрейдов себе.
			if (isStoreGood(player, item) && (unsold.getOrDefault(item.getObjectId(), 0) < 2))
			{
				if (emergency)
				{
					// Тесно ли ещё в сумке, видно только после продажи уже отобранного.
					total += sellBatch(player, batch, bulk, unsold);
				}
				if (!emergency || !PhantomHunterLoot.reliefNeeded(player) || isUpgrade(player, item))
				{
					continue;
				}
			}
			if (bulk != null)
			{
				batch.add(item);
				if (batch.size() >= BULK_LIMIT)
				{
					total += sellBatch(player, batch, bulk, unsold);
				}
				continue;
			}
			final long paid = sell(player, item);
			if ((paid > 0) || (COUNTER.get() == null))
			{
				total += paid;
				unsold.remove(item.getObjectId());
			}
		}
		return total + sellBatch(player, batch, bulk, unsold);
	}

	/**
	 * На билет не хватает (раздел 4.244): торговцу за полцены — сперва хлам, потом товар для лавки, от дешёвого, пока не наберётся. Апгрейды себе, заточенное и чужое не трогает.
	 * Не наберётся и со всей сумкой — не продаёт ничего: товар ещё пригодится лавке.
	 * @param need сколько нужно на руках
	 * @return набралось
	 */
	static boolean sellForTrip(Player player, Map<Integer, Integer> unsold, long need)
	{
		final List<Item> goods = new ArrayList<>(PhantomHunterLoot.saleOrder(player));
		goods.removeIf(item -> !junk(player, item) || PhantomHunterLoot.keep(item) || isUpgrade(player, item));
		if ((PhantomGuests.purse(player) + goods.stream().mapToLong(item -> (item.getTemplate().getReferencePrice() / 2) * item.getCount()).sum()) < need)
		{
			return false;
		}
		goods.sort(Comparator.comparing(item -> isStoreGood(player, item)));
		for (Item item : goods)
		{
			if (PhantomGuests.purse(player) >= need)
			{
				break;
			}
			if (sell(player, item) > 0)
			{
				unsold.remove(item.getObjectId());
			}
		}
		return PhantomGuests.purse(player) >= need;
	}

	/**
	 * Идти некуда и не на что: продаёт одну вещь, самую дешёвую из тех, которой хватит на билет, — запас банок и зарядов, запасную или с себя. Оружие в руках, заточенное и клановое оставляет.
	 * @return набралось
	 */
	static boolean sellOwn(Player player, long need)
	{
		// Со своего плеча герой хозяина не торгует: не хватает на дорогу — идёт пешком.
		if (PhantomGuests.is(player))
		{
			return false;
		}
		
		for (Item item : PhantomHunterLoot.saleOrder(player))
		{
			if ((!item.isEquipped() || item.getTemplate().isArmor()) && (item.getId() != 57) && item.isSellable() && !item.isQuestItem() && !PhantomHunterLoot.keep(item) && !bound(player, item) && ((PhantomGuests.purse(player) + ((item.getTemplate().getReferencePrice() / 2) * item.getCount())) >= need))
			{
				return (sell(player, item) > 0) && (PhantomGuests.purse(player) >= need);
			}
		}
		return false;
	}

	/**
	 * Отобранный хлам — одной сделкой ({@code HunterSellTogether}). Условия на каждую вещь те же, что у {@link #sell}. Сделка не состоялась — по одной, как без ключа.
	 * @return выручка; список после вызова пуст
	 */
	private static long sellBatch(Player player, List<Item> batch, BulkSale bulk, Map<Integer, Integer> unsold)
	{
		if (batch.isEmpty())
		{
			return 0;
		}
		final List<Item> items = new ArrayList<>();
		final long[] counts = new long[batch.size()];
		long total = 0;
		for (Item item : batch)
		{
			final long unit = item.getTemplate().getReferencePrice() / 2L;
			final long count = item.getCount();
			if ((unit > 0) && (count > 0) && (count <= ((Long.MAX_VALUE - total) / unit)) && !PhantomCompat.catacombStock(item.getId()) && !PhantomGuests.keeps(player, item) && !PhantomClanStock.isLoan(player, item) && (!PhantomHuntersConfig.HUNTER_AUGMENT || !item.isAugmented()))
			{
				counts[items.size()] = count;
				items.add(item);
				total += unit * count;
			}
		}
		if ((items.size() > 1) && bulk.execute(player, items, java.util.Arrays.copyOf(counts, items.size()), total))
		{
			items.forEach(item -> unsold.remove(item.getObjectId()));
		}
		else
		{
			total = 0;
			for (Item item : items)
			{
				final long paid = sell(player, item);
				if (paid > 0)
				{
					total += paid;
					unsold.remove(item.getObjectId());
				}
			}
		}
		batch.clear();
		return total;
	}

	/**
	 * Сумка почти полна и после хлама — NPC за полцены самое дешёвое из товара для лавки, пока сумка не станет меньше {@value #BAG_ROOMY} лимита. Самые дорогие вещи
	 * (столько, сколько влезает в лавку) остаются для неё. Лавка выставляет только их, а дешёвый товар до неё не доходил и копился: LunaTik на H5 носил 27 вещей
	 * «для лавки», сумка 60 из 80 (раздел 4.56).
	 * @return сколько адены выручил
	 */
	static long sellCheapGoods(Player player, Map<Integer, Integer> unsold)
	{
		return sellCheapGoods(player, unsold, Set.of());
	}

	static long sellCheapGoods(Player player, Map<Integer, Integer> unsold, Set<Integer> reserved)
	{
		if (!bagFull(player))
		{
			return 0;
		}
		final List<Item> goods = storeGoods(player);
		long total = 0;
		for (int i = goods.size() - 1; (i >= player.getPrivateSellStoreLimit()) && (player.getInventory().getSize() >= (bagLimit(player) * BAG_ROOMY)); i--)
		{
			final Item item = goods.get(i);
			if (reserved.contains(item.getId()) || PhantomHunterLoot.keep(item) || isUpgrade(player, item))
			{
				continue;
			}
			final long paid = sell(player, item);
			if ((paid > 0) || (COUNTER.get() == null))
			{
				total += paid;
				unsold.remove(item.getObjectId());
			}
		}
		return total;
	}

	/**
	 * @return ценное для лавки: ненадетое, продаваемое, не дешевле порога; дорогое — первым
	 */
	static List<Item> storeGoods(Player player)
	{
		final List<Item> goods = new ArrayList<>();
		for (Item item : player.getInventory().getItems())
		{
			if (junk(player, item) && isStoreGood(player, item) && item.isTradeable())
			{
				goods.add(item);
			}
		}
		goods.sort((a, b) -> Long.compare(b.getTemplate().getReferencePrice() * b.getCount(), a.getTemplate().getReferencePrice() * a.getCount()));
		return goods;
	}

	/** Не отдаёт ни при какой нужде: с камнем, отложенное под заточку, рыбалку и заказ, чужое, вещи питомца. */
	private static boolean bound(Player player, Item item)
	{
		return PhantomCompat.catacombStock(item.getId()) || PhantomGuests.keeps(player, item) || (PhantomHuntersConfig.HUNTER_AUGMENT && (item.isAugmented() || PhantomCompat.keepStone(item))) || PhantomScrollStock.keeps(player, item) || PhantomCompat.keepBook(player, item) || PhantomFishing.keeps(player, item) || PhantomCraftChain.keeps(player, item)
			|| ((item.getId() == PhantomCraftOrders.SKIN) && PhantomCraftOrders.keepsSkins(player)) || PhantomClanStock.isLoan(player, item) || PhantomPets.isPetItem(item.getId()) || PhantomRealQuests.keeps(player, item) || PhantomCardGear.keeps(player, item);
	}

	/**
	 * То, что охотник может отдать: не надето, не адена, не квестовое, продаётся NPC; сосы и стрелы — только чужого грейда (остались от прошлого оружия);
 * кристаллы, которые ест его призыв, — не отдаёт (прогон H5 2026-10-22: Vedma выставила в лавку свой запас Spirit Ore).
	 */
	static boolean junk(Player player, Item item)
	{
		final int id = item.getId();
		if (bound(player, item) || item.isEquipped() || (id == 57) || item.isQuestItem() || !item.isSellable() || (item.getTemplate().getReferencePrice() <= 0))
		{
			return false;
		}
		for (int potion : HEALING_POTIONS)
		{
			if (id == potion)
			{
				return false;
			}
		}
		for (int potion : MANA_POTIONS)
		{
			if (id == potion)
			{
				return false;
			}
		}
		// Печатные камни (6360–6362) — жрецу Семи печатей, а не в магазин (раздел 4.42). Кристаллы на свои призыв и кубики — тоже не хлам.
		return !ownShot(player, id) && (id != ammoId(player)) && !PhantomSummoner.crystalNeeds(player).containsKey(id) && !PhantomSupport.supplyNeeds(player).containsKey(id) && !PhantomClassCards.stocks(player, id) && ((id < 6360) || (id > 6362));
	}

	/**
	 * Ценное для лавки — не дешевле порога своего уровня (HunterStoreMinPrices); у пачек (ресурсы, рецепты, заточки) — по цене всей пачки.
	 */
	static boolean isStoreGood(Player player, Item item)
	{
		final long price = item.getTemplate().getReferencePrice();
		return (item.isStackable() ? price * item.getCount() : price) >= storeMinPrice(player.getLevel());
	}

	static long storeMinPrice(int level)
	{
		final Map.Entry<Integer, Long> entry = PhantomHuntersConfig.HUNTER_STORE_MIN_PRICES.floorEntry(level);
		return entry == null ? Long.MAX_VALUE : entry.getValue();
	}

	@FunctionalInterface
	interface Sale
	{
		long execute(Player player, Item item, long price);
	}

	/** Несколько вещей одной сделкой: {@code true} — проданы все, {@code false} — ни одной. */
	@FunctionalInterface
	interface BulkSale
	{
		boolean execute(Player player, List<Item> items, long[] counts, long price);
	}

	/** Больше вещей в одной сделке не берём: сумка пешки закрыта для других потоков, пока сделка идёт. */
	private static final int BULK_LIMIT = 20;
	private static final ThreadLocal<Sale> COUNTER = new ThreadLocal<>();
	private static final ThreadLocal<BulkSale> BULK = new ThreadLocal<>();

	/** Только пока конкретная пешка у прилавка. У других хроник остаётся их способ продажи. */
	static void atCounter(Sale sale, BulkSale bulk, Runnable trade)
	{
		COUNTER.set(sale);
		BULK.set(bulk);
		try
		{
			trade.run();
		}
		finally
		{
			COUNTER.remove();
			BULK.remove();
		}
	}

	/**
	 * Продать NPC за полцены (как у торговца).
	 * @return выручка
	 */
	private static long sell(Player player, Item item)
	{
		if (PhantomCompat.catacombStock(item.getId()) || PhantomGuests.keeps(player, item) || PhantomClanStock.isLoan(player, item) || (PhantomHuntersConfig.HUNTER_AUGMENT && item.isAugmented()))
		{
			return 0;
		}
		final long unit = item.getTemplate().getReferencePrice() / 2L;
		final Sale counter = COUNTER.get();
		if (counter != null)
		{
			return (unit > 0) && (item.getCount() <= Long.MAX_VALUE / unit) ? counter.execute(player, item, unit * item.getCount()) : 0;
		}
		final long price = unit * item.getCount();
		if (item.isEquipped())
		{
			player.getInventory().unEquipItemInSlot(item.getLocationSlot());
		}
		if (!player.destroyItem(ItemProcessType.SELL, item, player, false))
		{
			return 0;
		}
		if (price > 0)
		{
			PhantomCompat.addAdena(player, ItemProcessType.SELL, price, player, false);
		}
		return price;
	}

	static int itemFor(PhantomTemplate.Gear gear, int slot)
	{
		switch (slot)
		{
			case Inventory.PAPERDOLL_RHAND:
			{
				return gear.rhand;
			}
			case Inventory.PAPERDOLL_LHAND:
			{
				return gear.lhand;
			}
			case Inventory.PAPERDOLL_HEAD:
			{
				return gear.head;
			}
			case Inventory.PAPERDOLL_CHEST:
			{
				return gear.chest;
			}
			case Inventory.PAPERDOLL_LEGS:
			{
				return gear.legs;
			}
			case Inventory.PAPERDOLL_GLOVES:
			{
				return gear.gloves;
			}
			default:
			{
				return gear.feet;
			}
		}
	}

	private static int grade(int itemId)
	{
		final ItemTemplate item = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
		return item == null ? 0 : item.getCrystalType().getLevel();
	}

	/**
	 * Самопроверка GEARBEHIND (раздел 4.97, только на копии базы): всё снаряжение — в ничто, на нём стартовое оружие набора, адены ровно {@code adena}.
	 */
	static void testStrip(Player player, PhantomTemplate template, long adena)
	{
		for (Item item : new ArrayList<>(player.getInventory().getItems()))
		{
			if (item.isEquipable())
			{
				if (item.isEquipped())
				{
					player.getInventory().unEquipItemInSlot(item.getLocationSlot());
				}
				player.getInventory().destroyItem(ItemProcessType.NONE, item, player, null);
			}
		}
		update(player, template);
		PhantomDeathPenalty.clear(player);
		// Самопроверки считают покупки за адену: стартовые наборы (раздел 4.104) этому охотнику уже выданы.
		for (String kit : KIT_VARIABLES)
		{
			player.getVariables().set(kit, true);
		}
		if (PhantomGuests.purse(player) > adena)
		{
			PhantomCompat.reduceAdena(player, ItemProcessType.FEE, PhantomGuests.purse(player) - adena, player, false);
		}
		else if (PhantomGuests.purse(player) < adena)
		{
			PhantomCompat.addAdena(player, ItemProcessType.REWARD, adena - PhantomGuests.purse(player), null, false);
		}
	}

	/**
	 * Самопроверка CLANSTOCK: продать NPC в обход проверок вызывающего.
	 * @return выручка
	 */
	static long testSell(Player player, Item item)
	{
		return sell(player, item);
	}

	/**
	 * @return род оружия из набора для самопроверки GEARBEHIND: {@code magic}, {@code ranged} или {@code melee}
	 */
	static String testKind(PhantomTemplate template)
	{
		final List<PhantomTemplate.Gear> all = template.getAllGear();
		final int weapon = all.isEmpty() ? 0 : all.get(all.size() - 1).rhand;
		final ItemTemplate item = weapon > 0 ? ItemData.getInstance().getTemplate(weapon) : null;
		return (item != null) && item.isMagicWeapon() ? "magic" : isRanged(weapon) ? "ranged" : "melee";
	}

	/**
	 * @return грейд оружия в руках для самопроверки GEARBEHIND
	 */
	static int testWeaponGrade(Player player)
	{
		return weaponGrade(player);
	}

	// ---------- Бой ----------

	/**
	 * AutoPlay и AutoUse: цель — мобы рядом, не отбивать чужих мобов, подбирать лут; два-три самых сильных атакующих скилла класса. Воин бьёт ещё и оружием; кастер без атакующих скиллов (хилер) — тоже.
	 */
	/** Бой личного помощника (PersonalCompanions.configureCombat) — тот же, что у охотника. */
	static void setupCompanionCombat(Player player)
	{
		setupCombat(player);
	}

	static void setupProfessionCombat(Player player)
	{
		setupCombat(player, true);
	}

	/** Кто бы ни пересобирал автобой, напарник по профессии получает свою очередь, а не два-три удара охотника. */
	/** Настроить бой под автобой, ничего не меняя в самом герое ({@link PhantomGuests}): профессия и умения — выбор хозяина. */
	static void tune(Player player)
	{
		// Добыча весит: с перегрузом он встанет столбом.
		player.setDietMode(true);
		if (PhantomClassCards.card(player) != null)
		{
			// Бафы ведёт карточка. То, что отметил хозяин, автобой жал бы и там, где она не велит: отменённый каст сбивает бег и снимает неуязвимость. Список вернётся вместе с героем.
			player.getAutoUseSettings().getAutoBuffs().clear();
		}
		setupCombat(player);
		syncShots(player);
	}
	
	/**
	 * Дела героя-гостя в городе: надеть добытое получше, сдать хлам, снять штраф смерти, купить шмот, стрелы, банки и соски. Вещи хозяина и нетронутую долю кошелька бережёт {@link PhantomGuests}.
	 * Заточки, тату, склада клана, Семи печатей и смены профессии здесь нет: они необратимы.
	 * @return что сделал — для лога
	 */
	static List<String> guestChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold)
	{
		final List<String> done = new ArrayList<>();
		final int equipped = equipBetterDrops(player);
		if (equipped > 0)
		{
			done.add("надел дроп: " + equipped);
		}
		unsold.keySet().removeIf(id -> player.getInventory().getItemByObjectId(id) == null);
		final long sold = sellJunk(player, unsold) + sellCheapGoods(player, unsold);
		if (sold > 0)
		{
			done.add("сдал хлам на " + sold);
		}
		final String penalty = PhantomDeathPenalty.lift(player);
		if (penalty != null)
		{
			done.add(penalty);
		}
		done.addAll(buyGear(player, template, 0, gearBehind(player), false));
		restockInTown(player, 0, done);
		syncShots(player);
		return done;
	}
	
	private static void setupCombat(Player player)
	{
		setupCombat(player, profession(player));
	}

	private static void setupCombat(Player player, boolean profession)
	{
		// Заряды воина (раздел 4.150): с набором зарядов в бафах автобоя скиллы на зарядах не отсекаются — автобой сам заряжается и пропускает удар, пока зарядов мало.
		final Skill focus = PhantomHuntersConfig.HUNTER_COMBAT_FIXES ? focusSkill(player) : null;
		// Мастерство (раздел 4.153): ветеран ставит атаки по связке своего класса, новичок — как раньше.
		// Очередь профессии полная и в своём порядке: отсев под оружие и слоты автобоя её обрезали бы.
		final List<Skill> attacks = profession ? attackList(player, focus, true) : PhantomClassCombos.order(player, attackList(player, focus, false));

		final boolean caster = caster(player) && !attacks.isEmpty();
		final AutoUseSettingsHolder use = player.getAutoUseSettings();
		use.getAutoSkills().clear();
		use.getAutoActions().clear();
		use.resetSkillOrder();
		if (!caster)
		{
			use.getAutoActions().add(AUTO_ATTACK_ACTION);
		}
		final List<Integer> slots = (profession ? attacks : autoAttacks(attacks, (caster || (focus != null)) ? 3 : 2)).stream().map(Skill::getId).toList();
		use.getAutoSkills().addAll(slots);
		if ((focus != null) && !use.getAutoBuffs().contains(focus.getId()))
		{
			use.getAutoBuffs().add(focus.getId());
		}
		if (!profession)
		{
			PhantomClassCards.setup(player, slots);
		}

		final AutoPlaySettingsHolder play = player.getAutoPlaySettings();
		play.setNextTargetMode(1); // мобы
		// Дальний поиск (LongRange, 1400): споты — по 1500 в радиусе; с ближним (600) охотник стоял и ждал, пока моб подойдёт (патч 0028).
		play.setShortRange(false);
		play.setRespectfulHunting(true);
		play.setPickup(true);
	}

	/**
	 * Для самопроверки COMBOS: какой была бы очередь атак автобоя при этом мастерстве.
	 */
	static List<Integer> testQueue(Player player, PhantomClassCombos.Mastery mastery)
	{
		final Skill focus = PhantomHuntersConfig.HUNTER_COMBAT_FIXES ? focusSkill(player) : null;
		final List<Skill> attacks = PhantomClassCombos.order(player, attackList(player, focus, false), mastery);
		final List<Integer> ids = new ArrayList<>();
		for (Skill skill : autoAttacks(attacks, ((caster(player) && !attacks.isEmpty()) || (focus != null)) ? 3 : 2))
		{
			ids.add(skill.getId());
		}
		return ids;
	}

	/**
	 * @return атакующие скиллы для автобоя по силе; с набором зарядов первыми — до {@value #CHARGED_SLOTS} ударов на зарядах
	 */
	private static List<Skill> attackList(Player player, Skill focus, boolean profession)
	{
		final List<Skill> attacks = new ArrayList<>();
		for (Skill skill : player.getAllSkills())
		{
			if (profession)
			{
				if (PhantomCompat.professionAttackSkill(player, skill))
				{
					attacks.add(skill);
				}
				continue;
			}
			if (!skill.isActive() || skill.isToggle() || (skill.getItemConsumeCount() > 0) || ((skill.getChargeConsumeCount() > 0) && (focus == null)) || !PhantomCompat.isAttackSkillTarget(skill))
			{
				continue;
			}

			if (strikes(skill))
			{
				attacks.add(skill);
			}
		}
		attacks.sort((a, b) -> Double.compare(PhantomCompat.skillPower(b), PhantomCompat.skillPower(a)));
		if (profession)
		{
			// Сначала пригодные дебафы, затем атаки по силе. Остальные атаки остаются в очереди на время откатов.
			attacks.sort(Comparator.comparing(skill -> !skill.isDebuff()));
			return attacks;
		}
		if (focus != null)
		{
			// Сила удара на зарядах — в эффекте (EnergyDamage), у скилла она 0, и по силе он уходил в конец. Первыми — самые тяжёлые по зарядам, остальные слоты — обычным.
			final List<Skill> charged = new ArrayList<>();
			for (Skill skill : attacks)
			{
				if (skill.getChargeConsumeCount() > 0)
				{
					charged.add(skill);
				}
			}
			charged.sort((a, b) -> Integer.compare(b.getChargeConsumeCount(), a.getChargeConsumeCount()));
			attacks.removeIf(skill -> skill.getChargeConsumeCount() > 0);
			attacks.addAll(0, charged.subList(0, Math.min(CHARGED_SLOTS, charged.size())));
		}
		return attacks;
	}

	/**
	 * @return скилл набора зарядов на себя (Sonic Focus, Focused Force: эффект {@code FocusEnergy}); {@code null} — не знает. Полные заряды он не жмёт: в датапаке условие на
	 *         максимум, автобой его пропустит.
	 */
	private static Skill focusSkill(Player player)
	{
		for (Skill skill : player.getAllSkills())
		{
			if (!skill.isActive() || !"SELF".equals(skill.getTargetType().name()))
			{
				continue;
			}
			final List<AbstractEffect> effects = skill.getEffects(EffectScope.GENERAL);
			if (effects == null)
			{
				continue;
			}
			for (AbstractEffect effect : effects)
			{
				if ("FocusEnergy".equals(effect.getClass().getSimpleName()))
				{
					return skill;
				}
			}
		}
		return null;
	}

	/** Сколько ударов на зарядах ставить в очередь воина (раздел 4.150); остальные слоты — обычным. */
	private static final int CHARGED_SLOTS = 2;

	/** Самопроверка CHARGES: сколько смотреть бой, мс, и как часто. */
	private static final long CHARGES_TEST_WATCH = 180000;
	private static final long CHARGES_TEST_STEP = 1000;

	/**
	 * Самопроверка CHARGES ({@code HuntersSelfTest}, раздел 4.150, только на копии базы): у каждого охотника в мире с набором зарядов — набор в бафах автобоя, скиллы на
	 * зарядах в очереди атак; потом {@value #CHARGES_TEST_WATCH} мс смотрит бой: заряды растут, удары на зарядах уходят в откат. Итог — {@code PASS}, если настройка верна у
	 * всех, а из тех, кто дрался, ударом на зарядах бил хотя бы каждый второй.
	 * @param online кто в мире
	 */
	static void chargesSelfTest(java.util.function.Supplier<List<Player>> online)
	{
		org.l2jmobius.commons.threads.ThreadPool.execute(() ->
		{
			final String tag = "SelfTest CHARGES: ";
			try
			{
				LOGGER.info(tag + "HunterCombatFixes " + PhantomHuntersConfig.HUNTER_COMBAT_FIXES + ", in the world " + online.get().size() + ".");
				final Map<Player, List<Skill>> watched = new LinkedHashMap<>();
				int wrong = 0;
				for (Player player : online.get())
				{
					final Skill focus = focusSkill(player);
					if (focus == null)
					{
						continue;
					}
					final List<Skill> consumers = new ArrayList<>();
					final List<Skill> queued = new ArrayList<>();
					for (Skill skill : player.getAllSkills())
					{
						if (skill.isActive() && (skill.getChargeConsumeCount() > 0) && PhantomCompat.isAttackSkillTarget(skill) && skill.hasEffectType(EffectType.PHYSICAL_ATTACK, EffectType.PHYSICAL_ATTACK_HP_LINK))
						{
							consumers.add(skill);
							if (player.getAutoUseSettings().getAutoSkills().contains(skill.getId()))
							{
								queued.add(skill);
							}
						}
					}
					final boolean ok = player.getAutoUseSettings().getAutoBuffs().contains(focus.getId()) && (consumers.isEmpty() || !queued.isEmpty());
					wrong += ok ? 0 : 1;
					LOGGER.info(tag + (ok ? "" : "WRONG ") + player.getName() + " level " + player.getLevel() + " " + player.getPlayerClass().name() + ": focus " + focus.getName() + " in buffs " + player.getAutoUseSettings().getAutoBuffs().contains(focus.getId()) + ", queue " + names(player, player.getAutoUseSettings().getAutoSkills()) + ", charge skills known " + consumers.size() + ", queued " + queued.size() + ".");
					if (!queued.isEmpty())
					{
						watched.put(player, queued);
					}
				}

				final Map<Player, Set<String>> used = new LinkedHashMap<>();
				final Map<Player, Integer> charges = new HashMap<>();
				final Set<Player> fought = new HashSet<>();
				for (long waited = 0; waited < CHARGES_TEST_WATCH; waited += CHARGES_TEST_STEP)
				{
					Thread.sleep(CHARGES_TEST_STEP);
					for (Map.Entry<Player, List<Skill>> entry : watched.entrySet())
					{
						final Player player = entry.getKey();
						if (player.isAttackingNow() || player.isCastingNow() || player.isInCombat())
						{
							fought.add(player);
						}
						charges.merge(player, player.getCharges(), Math::max);
						for (Skill skill : entry.getValue())
						{
							if (player.isSkillDisabled(skill))
							{
								used.computeIfAbsent(player, p -> new LinkedHashSet<>()).add(skill.getName());
							}
						}
					}
				}
				int hit = 0;
				for (Player player : watched.keySet())
				{
					final Set<String> skills = used.getOrDefault(player, Set.of());
					hit += fought.contains(player) && !skills.isEmpty() ? 1 : 0;
					LOGGER.info(tag + player.getName() + " level " + player.getLevel() + " " + player.getPlayerClass().name() + ": fought " + fought.contains(player) + ", max charges " + charges.getOrDefault(player, 0) + ", charge skills used " + skills + ".");
				}
				final long fighters = watched.keySet().stream().filter(fought::contains).count();
				final boolean pass = (wrong == 0) && !watched.isEmpty() && (fighters > 0) && ((hit * 2) >= fighters);
				LOGGER.info(tag + (pass ? "PASS" : "FAIL") + ": wrong setup " + wrong + ", watched " + watched.size() + ", fought " + fighters + ", used charge skills " + hit + ".");
			}
			catch (InterruptedException e)
			{
				Thread.currentThread().interrupt();
			}
			catch (Exception e)
			{
				LOGGER.warning(tag + "failed: " + e);
			}
			LOGGER.info(tag + "done.");
		});
	}

	private static List<String> names(Player player, List<Integer> skillIds)
	{
		final List<String> result = new ArrayList<>();
		for (Integer id : skillIds)
		{
			final Skill skill = player.getKnownSkill(id);
			result.add(skill == null ? String.valueOf(id) : skill.getName() + (skill.getChargeConsumeCount() > 0 ? " (" + skill.getChargeConsumeCount() + " charges)" : ""));
		}
		return result;
	}

	/** Откат длиннее этого — не основной скилл автобоя ({@link #autoAttacks}). */
	private static final int LONG_REUSE = 60000;

	/**
	 * Какие атакующие скиллы отдать автобою, по порядку. У магов с 76-го три самых сильных скилла откатываются по 5 минут (Elemental Assault, Aura Symphony, Inferno): они занимали все слоты, Prominence с откатом в секунду не попадал, и маг почти не бил. С {@code HunterCombatFixes} (раздел 4.119) в слоты идут скиллы с коротким откатом, а самый сильный из длинных — последним, сверх слотов; если коротких не хватило, длинные добирают.
	 * @param attacks атакующие скиллы по убыванию силы
	 * @param slots сколько основных
	 * @return список для AutoUse
	 */
	private static List<Skill> autoAttacks(List<Skill> attacks, int slots)
	{
		// Удар по метке большую часть боя ждёт её: на него — слот сверх обычных.
		if (attacks.stream().anyMatch(skill -> MARKED.containsKey(skill.getId())))
		{
			slots++;
		}
		if (!PhantomHuntersConfig.HUNTER_COMBAT_FIXES)
		{
			return new ArrayList<>(attacks.subList(0, Math.min(slots, attacks.size())));
		}

		final List<Skill> picked = new ArrayList<>();
		final List<Skill> longReuse = new ArrayList<>();
		for (Skill skill : attacks)
		{
			if (skill.getReuseDelay() > LONG_REUSE)
			{
				longReuse.add(skill);
			}
			else if (picked.size() < slots)
			{
				picked.add(skill);
			}
		}
		picked.addAll(longReuse.subList(0, Math.min(Math.max(1, slots - picked.size()), longReuse.size())));
		return picked;
	}

	/**
	 * @param player охотник
	 * @return кастер: маг с атакующими скиллами в AutoUse — бьёт ими, а не оружием ({@link #setupCombat}). По классу, а не по автоатаке: её включает {@link #syncMelee}.
	 */
	static boolean isCaster(Player player)
	{
		return caster(player) && (!player.getAutoUseSettings().getAutoSkills().isEmpty() || PhantomClassCards.waits(player)) && !player.isCursedWeaponEquipped();
	}

	/**
	 * @param player охотник
	 * @return моб, который бьёт его вплотную (ближе {@link #MELEE_RANGE}): кастовать бесполезно — удар сбивает каст ({@code AltGameCancelByHit}); {@code null} — никто
	 */
	static Monster meleeAttacker(Player player)
	{
		Monster nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(player, Monster.class, MELEE_RANGE))
		{
			if (monster.isAlikeDead() || (victimOf(monster) != player) || (!monster.isInCombat() && (monster.getAI().getIntention() != Intention.ATTACK)))
			{
				continue;
			}

			final double distance = player.calculateDistance2D(monster);
			if (distance < nearestDistance)
			{
				nearest = monster;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Кого бьёт моб (патч 0034). В драке {@code AttackableAI} пишет цель только в ИИ ({@code getAI().getAttackTarget()}), а {@code getTarget()} моба
	 * остаётся пустым или старым: проверки «моб бьёт меня» по {@code getTarget()} почти всегда отвечали «нет» — охотник не отбивался от агро.
	 * @param monster моб
	 * @return кого он атакует; не атакует — его {@code getTarget()}
	 */
	static WorldObject victimOf(Monster monster)
	{
		final Creature attackTarget = PhantomCompat.attackTarget(monster);
		return (attackTarget != null) && (monster.getAI().getIntention() == Intention.ATTACK) ? attackTarget : monster.getTarget();
	}

	/**
	 * @param player охотник
	 * @return маны не хватает ни на один атакующий скилл из AutoUse. Очередь, которую карточка опустошила намеренно, — не про ману ({@link PhantomClassCards#waits})
	 */
	static boolean outOfMana(Player player)
	{
		if (PhantomClassCards.waits(player))
		{
			return false;
		}
		for (Integer skillId : player.getAutoUseSettings().getAutoSkills())
		{
			final Skill skill = player.getKnownSkill(skillId);
			if ((skill != null) && (player.getCurrentMp() >= (skill.getMpInitialConsume() + skill.getMpConsume())))
			{
				return false;
			}
		}
		return true;
	}

	/** Номер оружия, с которым он ходил до проклятого. */
	static final String OWN_WEAPON = "L2HubOwnWeapon";

	/** Проклятое уже в руках: запомнить, чем он дрался. Переживает перезапуск, оружие могло истечь и без него. */
	static void keepOwn(Player player, Item own)
	{
		if ((own != null) && own.isWeapon() && !PhantomFishing.isRod(own))
		{
			player.getVariables().set(OWN_WEAPON, own.getObjectId());
			ThreadPool.execute(() -> player.getVariables().storeMe());
		}
	}

	/**
	 * Руки пусты: проклятое оружие истекло или выпало, а своё лежит в сумке. Берёт то, с которым ходил ({@link #keepOwn}); неизвестно какое — вида из своего набора, из таких — старшее по грейду.
	 * @param player охотник
	 */
	static void rearm(Player player)
	{
		if (player.isCursedWeaponEquipped())
		{
			return;
		}
		final int ownId = player.getVariables().getInt(OWN_WEAPON, 0);
		if (ownId != 0)
		{
			player.getVariables().remove(OWN_WEAPON);
		}
		// getActiveWeaponItem() при пустой руке отдаёт кулаки: смотреть на саму вещь.
		if (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) != null)
		{
			return;
		}

		// Взятое в клане он и носил: своё — и оно.
		final Item own = ownId == 0 ? null : player.getInventory().getItemByObjectId(ownId);
		final boolean fits = (own != null) && own.isEquipable() && (own.getTemplate().getCrystalType().getLevel() <= PhantomCompat.expertiseLevel(player)) && PhantomGuests.mayWear(player, own);
		Item best = fits ? own : null;
		for (Item item : fits ? List.<Item> of() : player.getInventory().getItems())
		{
			if (item.isWeapon() && !item.isEquipped() && !PhantomFishing.isRod(item) && item.isEquipable() && (item.getTemplate().getCrystalType().getLevel() <= PhantomCompat.expertiseLevel(player)) && !PhantomClanStock.isLoan(player, item) && ((best == null) || preferred(player, item, best)) && PhantomGuests.mayWear(player, item))
			{
				best = item;
			}
		}
		if (best != null)
		{
			player.getInventory().equipItem(best);
			PhantomCardGear.rearmShield(player, best);
			syncShots(player);
		}
	}

	/** Такое оружие есть в его наборе: кинжальщику добытый меч или лук того же грейда не замена. */
	private static boolean kit(Player player, ItemTemplate weapon)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && allowedGrades(player, template).stream().map(gear -> ItemData.getInstance().getTemplate(gear.rhand)).anyMatch(own -> (own != null) && (own.getItemType() == weapon.getItemType()) && (own.getBodyPart() == weapon.getBodyPart()) && (own.isMagicWeapon() == weapon.isMagicWeapon()));
	}

	/** Свой вид оружия важнее грейда: Soul Breaker с мечом старшего грейда бил бы без ударов, а кинжальщик — с любым мечом. Среди своих решает грейд. */
	private static boolean preferred(Player player, Item item, Item best)
	{
		final int classId = player.getPlayerClass().getId();
		final boolean own = ownKind(classId, item.getTemplate());
		if (own != ownKind(classId, best.getTemplate()))
		{
			return own;
		}
		final boolean kit = kit(player, item.getTemplate());
		if (kit != kit(player, best.getTemplate()))
		{
			return kit;
		}
		final int grade = item.getTemplate().getCrystalType().getLevel();
		final int bestGrade = best.getTemplate().getCrystalType().getLevel();
		if (grade != bestGrade)
		{
			return grade > bestGrade;
		}
		return (item.getTemplate().getBodyPart() == BodyPart.R_HAND) && (best.getTemplate().getBodyPart() == BodyPart.LR_HAND) && PhantomCardGear.knight(player);
	}

	/**
	 * На споте (патч 0028): маг, которого бьют вплотную, или без маны — с автоатакой, AutoPlay бьёт оружием; отбился — снова кастер.
	 * @param player охотник
	 */
	static void syncMelee(Player player)
	{
		// С проклятым оружием скиллы класса закрыты, бьёт только им, и маг тоже.
		if (player.isCursedWeaponEquipped())
		{
			if (!player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION))
			{
				player.getAutoUseSettings().getAutoActions().add(AUTO_ATTACK_ACTION);
			}
			return;
		}

		if (!isCaster(player))
		{
			return;
		}

		final boolean melee = (meleeAttacker(player) != null) || outOfMana(player);
		final AutoUseSettingsHolder use = player.getAutoUseSettings();
		if (melee && !use.getAutoActions().contains(AUTO_ATTACK_ACTION))
		{
			use.getAutoActions().add(AUTO_ATTACK_ACTION);
		}
		else if (!melee && use.getAutoActions().contains(AUTO_ATTACK_ACTION))
		{
			use.getAutoActions().remove(AUTO_ATTACK_ACTION);
			if (player.getAI().getIntention() == Intention.ATTACK)
			{
				player.abortAttack();
				player.getAI().setIntentionActive();
			}
		}
	}
}
