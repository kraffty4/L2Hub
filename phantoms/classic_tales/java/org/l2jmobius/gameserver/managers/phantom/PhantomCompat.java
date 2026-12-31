// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.holders.player.ClientSettings;
import org.l2jmobius.gameserver.entity.actor.request.PartyRequest;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanWar;
import org.l2jmobius.gameserver.entity.clan.enums.ClanWarState;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantResultType;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.holders.ItemSkillHolder;
import org.l2jmobius.gameserver.entity.item.holders.PetItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.DatabaseSpawnManager;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.InstanceManager;
import org.l2jmobius.gameserver.mechanics.buylist.Product;
import org.l2jmobius.gameserver.mechanics.buylist.ProductList;
import org.l2jmobius.gameserver.mechanics.effects.EffectFlag;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.npc.OnAttackableKill;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerItemAdd;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerSocialAction;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.olympiad.CompetitionType;
import org.l2jmobius.gameserver.mechanics.olympiad.OlympiadManager;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.TaxType;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.ISkillCondition;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.SkillConditionScope;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.clientpackets.RequestJoinPledge;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinParty;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinPledge;
import org.l2jmobius.gameserver.network.serverpackets.ExPledgeCount;
import org.l2jmobius.gameserver.network.serverpackets.ExVoteSystemInfo;
import org.l2jmobius.gameserver.network.serverpackets.JoinParty;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowInfoUpdate;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListAdd;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListDelete;
import org.l2jmobius.gameserver.network.serverpackets.SendTradeRequest;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.network.serverpackets.TradeOtherAdd;
import org.l2jmobius.gameserver.network.serverpackets.friend.FriendAddRequestResult;
import org.l2jmobius.gameserver.network.serverpackets.friend.FriendStatus;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * L2Hub: отличия API хроник для общего кода фантомов (phantoms/core). У каждой хроники своя копия класса
 * в phantoms/&lt;id&gt;/java — сборка кладёт в исходники нужную. Здесь — Classic Tales Untold: адена и количество предметов {@code long},
 * есть камаэли и арбалеты, кнопки окон — текстуры {@code L2UI_CT1}. В отличие от CT-хроник: инстанс — объект {@code Instance},
 * вместо кармы — отрицательная репутация, нет зоны города, другая модель целей скиллов (цель + область), нет 7 печатей.
 */
public final class PhantomCompat
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCompat.class.getName());

	/** Текстуры кнопок HTML-окон фантомов: нажатая и обычная. */
	public static final String BUTTON_BACK = "L2UI_CT1.Button_DF_Down";
	public static final String BUTTON_FORE = "L2UI_CT1.Button_DF";

	/** Широкие кнопки (вкладки окон): текстура, которая растягивается. */
	public static final String WIDE_BUTTON_BACK = "L2UI_CT1.Button_DF_Down";
	public static final String WIDE_BUTTON_FORE = "L2UI_CT1.Button_DF";
	/** Рамка кнопки поверх иконки: у самой иконки пары «_Over» нет, и под мышью кнопка чернеет. Пусто — в клиенте хроники не смотрели, иконка остаётся картинкой кнопки. */
	public static final String ICON_FRAME = "";
	/** Ширина таблиц окна охотников на доске Alt+B (поле справа от меню). */
	public static final int BOARD_WIDTH = 520;

	/** Имена профессий в окнах модуля сверены с русским клиентом High Five. */
	static final boolean HIGH_FIVE_CLASS_NAMES = false;

	/**
	 * @param castle замок на идущей осаде
	 * @return спавны его стражи (раздел 4.74)
	 */
	public static Collection<org.l2jmobius.gameserver.entity.spawns.Spawn> siegeGuards(Castle castle)
	{
		return org.l2jmobius.gameserver.managers.SiegeGuardManager.getInstance().getSpawnedGuards(castle.getResidenceId());
	}

	private PhantomCompat()
	{
	}

	/** Сохранить пешку, как {@code storeMe}. Одной фиксацией ({@code HunterSaveTogether}) — только на High Five: нужна врезка в {@code DatabaseFactory}. */
	static void store(Player player)
	{
		player.storeMe();
	}

	/** Плановое сохранение из очереди. Отсрочка фиксации ({@code HunterSaveCommitLater}) — только на High Five. */
	static void storePlanned(Player player)
	{
		store(player);
	}

	public static boolean reduceAdena(Player player, ItemProcessType process, long count, WorldObject reference, boolean sendMessage)
	{
		return player.reduceAdena(process, count, reference, sendMessage);
	}

	public static void addAdena(Player player, ItemProcessType process, long count, WorldObject reference, boolean sendMessage)
	{
		player.addAdena(process, count, reference, sendMessage);
	}

	public static Item addItem(Player player, ItemProcessType process, int itemId, long count, Object reference)
	{
		return player.getInventory().addItem(process, itemId, count, player, reference);
	}

	public static TradeItem addTradeItem(TradeList list, int objectId, long count, long price)
	{
		return list.addItem(objectId, count, price);
	}

	/** Строка лавки скупки (раздел 4.29): вещь по шаблону, как {@code SetPrivateStoreListBuy}. */
	public static TradeItem addBuyItem(TradeList list, int itemId, long count, long price)
	{
		return list.addItemByItemId(itemId, count, price);
	}

	/** Живые рейд-боссы мира — для рейдов охотников: у Classic и Essence их держит {@code DatabaseSpawnManager} (вместе с другими NPC из базы). */
	public static Collection<? extends Npc> raidBosses()
	{
		return DatabaseSpawnManager.getInstance().getNpcs().values().stream().filter(Npc::isRaid).toList();
	}

	/** Караул у респа (раздел 4.81): время респов, поставленных при старте сервера; менеджер держит их только в таймере. */
	public static final String RAID_RESPAWNS_SQL = "SELECT id, respawnTime FROM npc_respawns WHERE respawnTime > 0";

	public static Map<Integer, Spawn> raidSpawns()
	{
		return DatabaseSpawnManager.getInstance().getSpawns();
	}

	public static Map<Integer, StatSet> raidStoredInfo()
	{
		return DatabaseSpawnManager.getInstance().getStoredInfo();
	}

	public static RequestTrade requestTrade(int objectId, int itemId, long count, long price)
	{
		return new RequestTrade(objectId, itemId, count, price);
	}

	public static boolean isCrossbow(Object type)
	{
		return (type instanceof WeaponType weapon) && weapon.isCrossbow();
	}

	/** Сосы без грейда: торговцы Classic и Essence продают только их (91927 Soulshot, 91930 Blessed Spiritshot), грейдовые там «Not Available». */
	public static int gradelessShot(boolean mage)
	{
		return mage ? 91930 : 91927;
	}

	/** Призванный слуга (не пет): у Classic и Essence их может быть несколько — любой. */
	public static Summon servitor(Player player)
	{
		return player.getAnyServitor();
	}

	/** Пет: у Classic и Essence он отдельно от слуг — getPet(). */
	public static Summon pet(Player player)
	{
		return player.getPet();
	}

	/**
	 * Призвать пета из ошейника без клиента: обработчик предмета (SummonItems) зовёт флуд-защиту клиента,
	 * у охотника её нет. Поэтому как он: держатель ошейника и каст скилла предмета, дальше пета создаёт эффект SummonPet.
	 * @return каст начат
	 */
	public static boolean summonPet(Player player, Item collar)
	{
		final List<ItemSkillHolder> skills = collar.getTemplate().getAllSkills();
		final Skill skill = (skills == null) || skills.isEmpty() ? null : skills.get(0).getSkill();
		if (skill == null)
		{
			return false;
		}
		player.addScript(new PetItemHolder(collar));
		return useMagic(player, skill, false, false);
	}

	/** Строка мастерской крафта: рецепт и плата за работу. */
	public static void addManufactureItem(Player player, int recipeId, long fee)
	{
		player.getManufactureItems().put(recipeId, new ManufactureItem(recipeId, fee));
	}

	/** Олимпиада: записать дворянина на матч без класса или своего класса (у H5, Classic и Essence — OlympiadManager с CompetitionType). */
	public static boolean olympiadRegister(Player player, boolean classed)
	{
		return OlympiadManager.getInstance().registerNoble(player, classed ? CompetitionType.CLASSED : CompetitionType.NON_CLASSED);
	}

	/** Очередь, где он ждёт: 0 — нигде (в том числе пара уже подобрана), 1 — без класса, 2 — свой класс, 3 — 3×3. */
	public static int olympiadQueue(Player player)
	{
		final OlympiadManager manager = OlympiadManager.getInstance();
		final Integer id = player.getObjectId();
		final Collection<Integer> own = manager.getRegisteredClassBased().get(player.getBaseClass());
		return manager.getRegisteredNonClassBased().contains(id) ? 1 : (own != null) && own.contains(id) ? 2 : 0;
	}

	/** Сколько ждут боя этого класса; -1 — у этой хроники не видно. */
	public static int olympiadClassQueue(int classId)
	{
		final Collection<Integer> waiting = OlympiadManager.getInstance().getRegisteredClassBased().get(classId);
		return waiting == null ? 0 : waiting.size();
	}

	/** Бои 3×3: сколько команд ждёт и с какого числа они начинаются; {@code null} — у этой хроники таких боёв нет. */
	public static int[] olympiadTeams()
	{
		return null;
	}

	/** Боёв 3×3 на этой хронике охотники не ведут. */
	public static boolean olympiadTeamReady(Player player)
	{
		return true;
	}

	/** Записать тройку на бой 3×3. */
	public static boolean olympiadRegisterTeam(List<Player> team)
	{
		return false;
	}

	public static boolean olympiadRegistered(Player player)
	{
		return OlympiadManager.getInstance().isRegistered(player);
	}

	/**
	 * Свои навыки фантома на стадионе (защита, самолечение) до обычного боя. Точка расширения хроники: здесь ничего.
	 * @return начал каст — дальше в этот тик не решать
	 */
	public static boolean olympiadSkills(Player player, Player opponent, long now)
	{
		return false;
	}

	/**
	 * Реакция фантома на стадионе, пока он бежит или отходит: только самозащита, лечение, снятие. Точка расширения хроники: здесь ничего.
	 * @return начал каст
	 */
	public static boolean olympiadReactive(Player player, Player opponent, long now)
	{
		return false;
	}

	/**
	 * Личная пачка (PersonalCompanions, общее ядро): подготовка помощника перед боем — баффы группы, свои баффы, банки маны.
	 * У Эпилога это его механика ({@code HunterSupport.ini}: PartyBuffs, CompanionSelfSkills, SupportSupplies); у остальных хроник
	 * подготовки нет: помощник готов сразу, кнопка «Бафы себе» не показывается.
	 */
	public static boolean personalPrepareSupported()
	{
		return false;
	}

	public static void personalRequest(Player player)
	{
	}

	public static void personalPrepare(Player player, long now)
	{
	}

	public static boolean personalReady(Player player)
	{
		return true;
	}

	public static void personalClear(Player player)
	{
	}

	public static void personalMana(Player player)
	{
	}

	/**
	 * Охотника ждёт приглашение в пати с приоритетом (соклан позвал): своих дел не начинать ({@link PhantomHeroClaim}); на этой хронике приоритета соклана нет.
	 * @return приглашение ждёт
	 */
	public static boolean partyInvitePending(Player player)
	{
		return false;
	}

	public static boolean olympiadUnregister(Player player)
	{
		return OlympiadManager.getInstance().unRegisterNoble(player);
	}

	public static boolean canBeDispeled(Skill skill)
	{
		return skill.canBeDispelled();
	}

	/** Родные зоны рас, которых нет в других хрониках. */
	public static void addHomeRegions(Map<Race, String> regions)
	{
		regions.put(Race.KAMAEL, "Kamael");
	}

	public static void sendMemberOfAnotherParty(Player requestor, Player target)
	{
		final SystemMessage sm = new SystemMessage(SystemMessageId.C1_IS_A_MEMBER_OF_ANOTHER_PARTY_AND_CANNOT_BE_INVITED);
		sm.addString(target.getName());
		requestor.sendPacket(sm);
	}

	public static void sendOlympiadNoInvite(Player requestor)
	{
		requestor.sendPacket(SystemMessageId.A_USER_CURRENTLY_PARTICIPATING_IN_THE_OLYMPIAD_CANNOT_SEND_PARTY_AND_FRIEND_INVITATIONS);
	}

	/** Вещи, которые AutoPlay не подбирает: у Classic список в {@code GeneralConfig}. */
	public static Set<Integer> ignoredAutoPickItems()
	{
		return GeneralConfig.IGNORED_AUTO_PICK_ITEMS;
	}

	/** Проход по геодате: у Classic инстанс — объект, 0 — основной мир. */
	public static boolean canMoveToTarget(GeoEngine geo, int x, int y, int z, int tx, int ty, int tz, int instanceId)
	{
		return geo.canMoveToTarget(x, y, z, tx, ty, tz, instanceId == 0 ? null : InstanceManager.getInstance().getInstance(instanceId));
	}

	/** Имя шаблона, а не номер работающего экземпляра. */
	static String instanceName(int templateId)
	{
		return InstanceManager.getInstance().getInstanceName(templateId);
	}

	public static void setInstanceId(Player player, int instanceId)
	{
		player.setInstanceById(instanceId);
	}

	/** Приглашающий принят в пати напарника: ответ клиенту и пати, если её ещё нет. */
	public static boolean acceptPartyJoin(Player requestor, Player member, PartyDistributionType distribution)
	{
		final Party existing = requestor.getParty();
		if ((existing != null) && (!existing.isLeader(requestor) || (existing.getMemberCount() >= partyMax())))
		{
			return false;
		}
		if (member.isInParty())
		{
			return false;
		}
		final Party party = existing == null ? new Party(requestor, distribution) : existing;
		if (existing == null)
		{
			requestor.setParty(party);
		}
		requestor.sendPacket(new JoinParty(1, requestor));
		member.joinParty(party);
		if ((requestor.getParty() != party) || (member.getParty() != party) || !party.containsPlayer(member))
		{
			return false;
		}
		return true;
	}

	/** Новая пати с распределением лута: у Classic и Essence оно задаётся только пати. */
	public static void newParty(Player leader, PartyDistributionType distribution)
	{
		leader.setParty(new Party(leader, distribution));
	}

	public static boolean useMagic(Player player, Skill skill, boolean forceUse, boolean dontMove)
	{
		return player.useMagic(skill, null, forceUse, dontMove);
	}

	/**
	 * Метка текущего каста для замка реса ({@link SupportResurrection}): обычный каст ({@code SkillCaster}) — новый объект на каждый каст.
	 * @return {@code null}, если не кастует
	 */
	public static Object castingToken(Player player)
	{
		return player.getSkillCaster(org.l2jmobius.gameserver.mechanics.skill.SkillCaster::isAnyNormalType);
	}

	/** @return id скилла текущего обычного каста или 0 */
	public static int castingSkillId(Player player)
	{
		final org.l2jmobius.gameserver.mechanics.skill.SkillCaster caster = player.getSkillCaster(org.l2jmobius.gameserver.mechanics.skill.SkillCaster::isAnyNormalType);
		return (caster == null) || (caster.getSkill() == null) ? 0 : caster.getSkill().getId();
	}

	/** Рес в core идёт через замок {@link SupportResurrection}. На Эпилоге — {@code false}: там свой путь сопровождающего ({@code 0512}). */
	public static boolean coreResLock()
	{
		return true;
	}

	/** Карма как в CT: у Classic это отрицательная репутация. */
	public static int karma(Player player)
	{
		return Math.max(0, -player.getReputation());
	}

	/**
	 * Танатос (раздел 4.45): карма ПК — у хроник с репутацией это отрицательная репутация.
	 */
	public static void setKarma(Player player, int value)
	{
		player.setReputation(-value);
	}

	/** Город: зоны TOWN у Classic нет, города — мирные зоны. */
	public static boolean isInTown(Player player)
	{
		return player.isInsideZone(ZoneId.PEACE);
	}

	/** Цель моба в драке: у Classic ИИ держит её в {@code getTarget()}. */
	public static Creature attackTarget(Creature npc)
	{
		final WorldObject target = npc.getAI().getTarget();
		return (target != null) && target.isCreature() ? target.asCreature() : null;
	}

	/** Требования умения к вещам Mobius держит вместе с остальными условиями и наружу не отдаёт. */
	private static final java.lang.reflect.Field CONDITIONS = skillField("_conditionLists");
	/** Условия про вещи в руках; сами классы — в скриптах сервера, ядру видны только их имена. */
	private static final Set<String> HELD = Set.of("EquipWeaponSkillCondition", "EquipShieldSkillCondition", "EquipSigilSkillCondition", "Op1hWeaponSkillCondition", "Op2hWeaponSkillCondition", "OpMagicWeaponSkillCondition", "OpNonMagicWeaponSkillCondition");

	private static java.lang.reflect.Field skillField(String name)
	{
		try
		{
			final java.lang.reflect.Field field = Skill.class.getDeclaredField(name);
			field.setAccessible(true);
			return field;
		}
		catch (ReflectiveOperationException | RuntimeException e)
		{
			LOGGER.warning("PhantomCompat: no Skill." + name + ", weapon requirements are unknown: " + e);
			return null;
		}
	}

	/** @return сколько маны возьмёт выстрел из лука, который по карточке предмета стоит столько: бесплатная стрельба уже в счёте */
	static double shotMana(Player player, double cost)
	{
		return player.isAffected(EffectFlag.CHEAPSHOT) ? 0 : cost;
	}

	/** Боевые стойки по карточкам пока только у High Five. */
	static int formId(Player player)
	{
		return 0;
	}

	/** Снять превращение сразу, без каста. */
	static void dropForm(Player player)
	{
		// Боевых форм карточки здесь не знают.
	}

	static Skill formSkill(Player player, int id)
	{
		return null;
	}

	/**
	 * @return оружие и щит в руках те, что требует умение. Остальные условия (заряды, HP, цель) здесь не в счёт: они меняются по ходу боя
	 */
	static boolean weaponFits(Player player, Skill skill)
	{
		if (CONDITIONS == null)
		{
			return true;
		}
		try
		{
			final List<?> conditions = (List<?>) ((Map<?, ?>) CONDITIONS.get(skill)).get(SkillConditionScope.GENERAL);
			return (conditions == null) || conditions.stream().noneMatch(condition -> HELD.contains(condition.getClass().getSimpleName()) && !((ISkillCondition) condition).canUse(player, skill, player));
		}
		catch (IllegalAccessException e)
		{
			return true;
		}
	}

	/**
	 * Скилл бьёт врага: у Classic цель — враг ({@code ENEMY}, {@code ENEMY_ONLY}) или сам кастер (удар по области вокруг себя);
	 * что это атака, а не баф, общий код проверяет по эффектам урона.
	 */
	public static boolean isAttackSkillTarget(Skill skill)
	{
		final TargetType type = skill.getTargetType();
		return (type == TargetType.ENEMY) || (type == TargetType.ENEMY_ONLY) || (type == TargetType.SELF);
	}

	/** Удары по площади ({@link PhantomAreaSkills}) на этой хронике выключены: здесь по площади бьют и обычные удары класса. */
	static int area(Skill skill)
	{
		return 0;
	}

	/** @return сколько душ у камаэля; -1 — на этой хронике пешка их не набирает */
	static int souls(Player player)
	{
		return -1;
	}

	/** @return цель спит, оглушена или парализована: ударить не может */
	static boolean helpless(Creature target)
	{
		return target.hasBlockActions();
	}

	/** @return цель спит: любой удар её разбудит */
	static boolean asleep(Creature target)
	{
		return target.hasAbnormalType(AbnormalType.SLEEP);
	}

	/** Сила атакующего скилла для выбора лучших: у Classic силы в скилле нет (она в эффекте) — магический уровень, при равных — расход MP. */
	public static double skillPower(Skill skill)
	{
		return skill.getMagicLevel() + ((skill.getMpConsume() + skill.getMpInitialConsume()) / 10000.0);
	}

	/** Баф кастуется на себя или на пати (у Classic пати — область вокруг себя). */
	static boolean castingSkill(Player player, Skill skill)
	{
		return player.getSkillCasters().stream().anyMatch(caster -> caster.getSkill().getId() == skill.getId());
	}

	public static boolean isSelfTarget(Skill skill)
	{
		return skill.getTargetType() == TargetType.SELF;
	}

	static void registerProfessionTeleports(Object owner, Consumer<Player> handler)
	{
	}

	static boolean canSummonProfessionHere(Player owner)
	{
		return owner.getInstanceId() == 0;
	}

	static Location professionSummonLocation(Player owner, Location destination)
	{
		return destination;
	}

	static boolean professionUsesOwnerAnchor(Player phantom, Player owner, Player leader)
	{
		return false;
	}

	static boolean professionTimedZoneTransition(Player phantom, Player leader)
	{
		return false;
	}

	static void prepareProfessionSummon(Player phantom, Player owner)
	{
	}

	static void teleportProfessionSummon(Player phantom, Player owner, Location destination)
	{
		phantom.teleToLocation(destination, false);
	}

	static boolean professionSwims(Player player)
	{
		return false;
	}

	static Location professionSwimmingSlot(Player phantom, Player leader, Location groundSlot)
	{
		return groundSlot;
	}

	static boolean canFollowProfessionTravel(Player companion, Player leader)
	{
		return false;
	}

	static void teleportProfessionCompanion(Player companion, Player leader, Location destination)
	{
	}

	static List<Player> professionAreaRecipients(Player caster, Skill skill)
	{
		return List.of();
	}

	static List<Player> professionAreaRecipients(Player caster, Skill skill, Player target)
	{
		return List.of();
	}

	/** Книжные умения профессии и нативные ауры бардов поддерживаются в Essence. */
	static List<PhantomSupport.PartyAura> professionBardAuras(Player player)
	{
		return List.of();
	}

	static void completeProfessionSkills(Player player)
	{
		ProfessionSkillProgression.learnAvailable(player, player.getReplacedSkills(), player::removeReplacedSkill);
		ProfessionSkillProgression.advanceReplacements(player, player.getReplacedSkills(), SkillTreeData.getInstance()::isRemoveSkill);
		player.getStat().recalculateStats(true);
	}

	static void refreshProfessionRelics(Player player)
	{
	}

	static List<Integer> professionCombatBuffs(Player player)
	{
		return List.of();
	}

	static Player professionCombatBuffTarget(Player player, Skill skill, Creature enemy)
	{
		return null;
	}

	static boolean professionBuffFits(Player player, Skill skill)
	{
		return true;
	}

	static boolean watchProfessionCasts(Player player, Consumer<Skill> finished)
	{
		return false;
	}

	static PhantomSupport.BuffTarget professionBuffTarget(Player player, Skill skill)
	{
		return PhantomSupport.BuffTarget.NONE;
	}

	static PhantomSupport.PendingRecovery professionPendingRecovery(Player healer)
	{
		return PhantomSupport.PendingRecovery.NONE;
	}

	static int professionSkillId(Player player, int skillId)
	{
		return player.getReplacementSkill(skillId);
	}

	static void restoreProfessionEnchants(Player player, List<Skill> previous)
	{
	}

	static IntFunction<Item> resetProfessionGear(Player player, PhantomTemplate template, PhantomTemplate.Gear gear)
	{
		return null;
	}

	static boolean professionGearMatches(Player player, PhantomTemplate.Gear gear)
	{
		return true;
	}

	static void professionDyes(Player player, PhantomTemplate template)
	{
	}

	static boolean singleClassBodies()
	{
		return false;
	}

	static boolean prepareSingleClassBody(Player player, int classId)
	{
		return false;
	}

	static String checkBodyAmmunition(Player player, int ammo)
	{
		final Item lhand = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		return ((lhand == null) || (lhand.getId() != ammo)) ? " no arrows;" : "";
	}


	static Player loadPhantom(int charId, PhantomTemplate template)
	{
		return Player.load(charId);
	}

	public static void rechargeShots(Player player)
	{
		player.rechargeShots(true, true, false);
	}

	/**
	 * Грейд персонажа по уровню (что носит охотник, какой свиток в бонусе .daily), как у игроков H5 — D с 20, C с 40, B с 52, A с 61, S с 76.
	 * Expertise (239) у Classic нет ни в одном дереве скиллов, штрафа за грейд Mobius не считает — живой носит любой грейд, на какой хватит адены.
	 */
	public static final boolean MARKET_GEAR = false;

	/** История {@link PhantomOutcast}: пока только High Five, остальные хроники — вместе со вторым этапом. */
	public static final boolean OUTCAST_STORY = false;

	/** Резерв оплаты ({@link PhantomEscrow}): адена и запись сделки одной транзакцией. */
	static final boolean ESCROW = false;

	/** Кошелёк готов: проверка схемы базы при старте могла не пройти, тогда {@link #wallet} отказывает до перезапуска. */
	static boolean walletReady()
	{
		return false;
	}

	/**
	 * @param delta меньше нуля — снять с игрока, больше — зачислить
	 * @param work что записать в той же транзакции
	 * @return записано и в базе, и в сумке
	 */
	static boolean wallet(Player player, long delta, PhantomEscrow.Work work)
	{
		return false;
	}

	/** Казна клана одной транзакцией с чужой записью: есть только у High Five. */
	static boolean treasury(int clanId, long delta, PhantomEscrow.Work work, PhantomEscrow.Proof proof)
	{
		return false;
	}

	static void treasurySettle()
	{
	}

	/**
	 * Вещи и запись о них одной транзакцией ({@link PhantomCraftChain}).
	 * @param debit своя стопка, из которой берут {@code take} штук; {@code null} — ничего
	 * @param itemId что выдать; 0 — ничего
	 * @return записано и в базе, и в сумке
	 */
	static boolean goods(Player player, Item debit, long take, int itemId, long count, PhantomEscrow.Work work)
	{
		return false;
	}

	static void checkTownSchema()
	{
		// Прямой расчёт с базой включается только на High Five.
	}

	static String augmentReport(Player player, boolean en)
	{
		return "";
	}

	static boolean keepStone(Item item)
	{
		return false;
	}

	/** Заточка умений охотником (раздел 4.201): пока только High Five. */
	static List<String> skillEnchant(Player player, PhantomTemplate template)
	{
		return List.of();
	}

	static boolean keepBook(Player player, Item item)
	{
		return false;
	}

	/** Надетое хозяином героя, чего ни грейд, ни цена не покажут: атрибут и собранный комплект. Героев под ИИ на этой хронике нет. */
	static boolean treasured(Player player, Item worn)
	{
		return false;
	}

	/** Надетое ценнее вещи с прилавка (раздел 4.201). */
	static boolean keepsGear(Player player, Item worn, ItemTemplate next)
	{
		return false;
	}

	static String skillPlan(Player player, PhantomTemplate template, boolean en)
	{
		return "";
	}

	static PhantomTownStop.Errand townErrands(Player player, PhantomTownStop.Shopping purchases)
	{
		return null;
	}

	static PhantomTownStop.Errand gemTrip(Player player)
	{
		return null;
	}

	/** Заказ кожи игроком (раздел 4.162). Общая бронь сумок на время сделки есть только на High Five. */
	static PhantomCraftOrders.DealTicket dealTicket(Player customer, Player maker)
	{
		return () ->
		{
		};
	}

	static double weaponRank(Player player, Item item)
	{
		return 0;
	}

	static double jewelRank(Player player, Item item, boolean equip)
	{
		return 0;
	}

	static int setRank(Player player, Item item, int slot, Item current)
	{
		return -1;
	}

	static String setReport(Player player, boolean en)
	{
		return "";
	}

	/** Штрафа смерти на этой хронике нет. */
	public static int deathPenalty(Player player)
	{
		return 0;
	}

	public static void reduceDeathPenalty(Player player)
	{
	}

	public static int expertiseLevel(Player player)
	{
		final int level = player.getLevel();
		return level >= 76 ? 5 : level >= 61 ? 4 : level >= 52 ? 3 : level >= 40 ? 2 : level >= 20 ? 1 : 0;
	}

	/** Штрафа за грейд у Classic нет. */
	public static void refreshExpertisePenalty(Player player)
	{
	}

	public static void refreshOverloaded(Player player)
	{
		player.refreshOverloaded(true);
	}

	/** Семи печатей у Classic нет. */
	public static void leave7sDungeon(Player player)
	{
	}

	/**
	 * Сколько рек у охотника на сутки (раздел 4.95): столько же, сколько у живого на этой хронике.
	 * @param hunter охотник
	 * @return запас; 0 — ещё не может кидать
	 */
	public static int recomAllowance(Player hunter)
	{
		return 20;
	}

	/**
	 * Поставить охотнику остаток рек от его памяти. Фантом не проходит {@code EnterWorld}: реки у него сами не вернутся.
	 * @param hunter охотник
	 * @param left сколько осталось
	 */
	public static void recomBudget(Player hunter, int left)
	{
		hunter.setRecomLeft(Math.max(0, left));
	}

	/**
	 * @param hunter охотник
	 * @param target кому
	 * @return ядро не помнит, что уже кидал этому игроку: на этой хронике такой памяти в нём нет
	 */
	public static boolean recomFree(Player hunter, Player target)
	{
		return true;
	}

	/**
	 * Кинуть реку: то же, что после проверок делает пакет живого.
	 * @param hunter кто
	 * @param target кому
	 */
	public static void giveRecom(Player hunter, Player target)
	{
		hunter.giveRecom(target);
		final SystemMessage message = new SystemMessage(SystemMessageId.YOU_HAVE_BEEN_RECOMMENDED_BY_C1);
		message.addPcName(hunter);
		target.sendPacket(message);
		target.broadcastUserInfo();
		target.sendPacket(new ExVoteSystemInfo(target));
		storeRecom(hunter);
		storeRecom(target);
	}

	/**
	 * Записать реки игрока в базу.
	 * @param player игрок
	 */
	public static void storeRecom(Player player)
	{
		player.storeRecommendations();
	}

	/**
	 * @param player игрок
	 * @return сколько у него рек в базе (для самопроверки)
	 */
	public static int storedRecomHave(Player player)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT rec_have FROM character_reco_bonus WHERE charId=?"))
		{
			ps.setInt(1, player.getObjectId());
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getInt(1) : -1;
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomCompat.class.getSimpleName() + ": could not read recommendations of " + player.getName() + ".", e);
			return -1;
		}
	}

	public static BuffInfo buffByAbnormal(Creature creature, AbnormalType type)
	{
		return creature.getEffectList().getFirstBuffInfoByAbnormalType(type);
	}

	/** Слушатель «игрок убил моба». */
	public static void addAttackableKillListener(Object owner, BiConsumer<Player, Attackable> handler)
	{
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_ATTACKABLE_KILL, (OnAttackableKill event) -> handler.accept(event.getAttacker(), event.getTarget()), owner));
	}

	/** «Приглашён не тот» (сообщение 152). */
	public static void sendWrongInviteTarget(Player requestor)
	{
		requestor.sendPacket(SystemMessageId.YOU_HAVE_INVITED_THE_WRONG_TARGET);
	}

	/** Цели скилла: у Classic событие их не несёт — цель кастера. */
	public static List<WorldObject> skillTargets(OnCreatureSkillUse event)
	{
		final List<WorldObject> targets = new ArrayList<>();
		final WorldObject target = event.getCaster().getTarget();
		if (target != null)
		{
			targets.add(target);
		}
		return targets;
	}

	// ---------- Семь печатей (docs/PHANTOMS.md, раздел 4.42): у хроники их нет ----------

	/** Сохраняем припасы при сворачивании походов и после смены недели. */
	static boolean catacombStock(int itemId)
	{
		return false;
	}

	public static boolean sevenSigns()
	{
		return false;
	}

	public static int sevenSignsPeriod()
	{
		return -1;
	}

	public static int sevenSignsCycle()
	{
		return 0;
	}

	public static int sevenSignsCabal(Player player)
	{
		return 0;
	}

	public static int sevenSignsMembers(int cabal)
	{
		return 0;
	}

	public static int sevenSignsVotes(int cabal, int seal)
	{
		return 0;
	}

	public static int sevenSignsWinner()
	{
		return 0;
	}

	public static int sevenSignsSealOwner(int seal)
	{
		return 0;
	}

	public static boolean sevenSignsJoin(Player player, int cabal, int seal)
	{
		return false;
	}

	public static long sevenSignsContribute(Player player)
	{
		return 0;
	}

	/**
	 * Охотник зовёт живого игрока в пати (стратег, {@code [[PARTY имя]]}): обычное окно «вступить в пати?», как из RequestJoinParty — пати в ожидании и PartyRequest
	 * на 30 с; ответ разбирает RequestAnswerJoinParty Mobius.
	 * @return окно отправлено; {@code false} — у кого-то из двоих уже идёт другой запрос в пати или игрок в настройках клиента
	 *         не принимает приглашения от чужих (а охотник ему не друг и не из клана)
	 */
	public static boolean askJoinParty(Player requestor, Player target)
	{
		if (requestor.hasRequest(PartyRequest.class) || target.hasRequest(PartyRequest.class) || partyRequestsRestricted(target, requestor))
		{
			return false;
		}
		// Зовущий уже в пати: новую сервер не признал бы, и согласие живого пропало бы молча.
		final Party existing = requestor.getParty();
		if ((existing != null) && existing.getPendingInvitation() && !existing.isInvitationRequestExpired())
		{
			return false;
		}
		final Party party = existing == null ? new Party(requestor, PartyDistributionType.FINDERS_KEEPERS) : existing;
		party.setPendingInvitation(true);
		final PartyRequest request = new PartyRequest(requestor, target, party);
		request.scheduleTimeout(30 * 1000);
		requestor.addRequest(request);
		target.addRequest(request);
		target.sendPacket(new AskJoinParty(requestor.getName(), party.getDistributionType()));
		return true;
	}

	/** Зовущий передумал: ответ живого на это окно больше ничего не сделает. */
	static void cancelJoinParty(Player requestor, Player target)
	{
		final PartyRequest request = target.getRequest(PartyRequest.class);
		if ((request != null) && (request.getPlayer() == requestor))
		{
			request.onTimeout();
			request.getParty().setPendingInvitation(false);
		}
	}

	/** Запрет приглашений в настройках клиента игрока — как RequestJoinParty.checkInviteByIgnoredSettings: от чужих нельзя, от друзей и клана — если разрешено. */
	private static boolean partyRequestsRestricted(Player target, Player requestor)
	{
		final ClientSettings settings = target.getClientSettings();
		if (!settings.isPartyRequestRestrictedFromOthers())
		{
			return false;
		}
		final boolean clan = (target.getClan() != null) && (target.getClan() == requestor.getClan());
		return !((!settings.isPartyRequestRestrictedFromFriends() && target.getFriendList().contains(requestor.getObjectId())) || (!settings.isPartyRequestRestrictedFromClan() && clan));
	}

	/** @return сколько маны прибывает за один шаг восстановления, три секунды */
	static double mpRegen(Player player)
	{
		return player.getStat().getValue(org.l2jmobius.gameserver.mechanics.stats.Stat.REGENERATE_MP_RATE);
	}

	static boolean accountCompanionPilotEnabled()
	{
		return false;
	}

	static boolean isAccountCompanion(Player player)
	{
		return false;
	}

	static String summonAccountCompanion(Player player, int objectId)
	{
		return PhantomText.tr("Неверная команда.");
	}

	static String recallAccountCompanion(Player player)
	{
		return PhantomText.tr("Неверная команда.");
	}

	static String recallAccountCompanion(Player player, int objectId)
	{
		return recallAccountCompanion(player);
	}

	static String accountCompanionMenu(Player player, String bypass)
	{
		return "";
	}

	static String joinAccountCompanionClan(Player player, int objectId)
	{
		return PhantomText.tr("Неверная команда.");
	}

	/** Расширенный запас расходников личных напарников предусмотрен только в Essence. */
	static boolean usesEnhancedPersonalStock()
	{
		return false;
	}

	static boolean usesManualCompanionBuffsInPeace()
	{
		return false;
	}

	static boolean professionAttackSkill(Player player, Skill skill)
	{
		return false;
	}

	static boolean professionAttackReady(Player player, Skill skill, Creature enemy)
	{
		return false;
	}
	
	/** В Essence минимальный состав рейда не уменьшается автоматически. */
	public static boolean usesStrictRaidMinimum()
	{
		return false;
	}
	
	/** Пользуется ли хроника личным лимитом напарников поверх размера группы. */
	static boolean usesPersonalCompanionLimit()
	{
		return true;
	}

	/** Сколько человек в пати: AltPartyMaxMembers, как в RequestJoinParty. */
	public static int partyMax()
	{
		return PlayerConfig.ALT_PARTY_MAX_MEMBERS;
	}

	/** Свободные места для приглашения с учётом уже занятых мест. */
	static int availablePartySlots(Player player)
	{
		final Party party = player.getParty();
		return (party == null) ? partyMax() - 1 : Math.max(0, partyMax() - party.getMemberCount());
	}

	/**
	 * Для BUY стратега: кому из NPC разрешены списки торговцев.
	 * @param listIds номера списков (имена файлов data/buylists)
	 * @return id NPC-торговцев
	 */
	public static Set<Integer> merchantNpcIds(Collection<Integer> listIds)
	{
		final Set<Integer> npcs = new HashSet<>();
		for (int listId : listIds)
		{
			final ProductList list = BuyListData.getInstance().getBuyList(listId);
			if ((list != null) && (list.getNpcsAllowed() != null))
			{
				npcs.addAll(list.getNpcsAllowed());
			}
		}
		return npcs;
	}

	/**
	 * Для BUY стратега: что торговец продаёт по своим спискам и почём — с налогом, как в RequestBuyItem (налог замка и базовый налог товара).
	 * У торговцев бывают вещи с ценой 0 (у Essence их много) — они не в счёт: бесплатно игроку их не продадут.
	 * @param npc торговец в мире
	 * @param listIds номера списков (имена файлов data/buylists)
	 * @param goods куда сложить: id вещи → цена; одно и то же в двух списках — дешевле
	 */
	public static void merchantGoods(Npc npc, Collection<Integer> listIds, Map<Integer, Long> goods)
	{
		final double castleTax = npc.getCastleTaxRate(TaxType.BUY);
		for (int listId : listIds)
		{
			final ProductList list = BuyListData.getInstance().getBuyList(listId);
			if ((list == null) || !list.isNpcAllowed(npc.getId()))
			{
				continue;
			}
			for (Product product : list.getProducts())
			{
				if (product.getPrice() > 0)
				{
					goods.merge(product.getItemId(), (long) (product.getPrice() * (1 + castleTax + product.getBaseTaxRate())), Math::min);
				}
			}
		}
	}

	/**
	 * Охотник-друг принял приглашение в клан ({@link PhantomClans}, раздел 4.41): ветка «да» из RequestAnswerJoinPledge без пакетов самому фантому — клиента у него нет.
	 * @param requestor кто позвал; условия Mobius ({@code checkClanJoinCondition}) уже проверены в RequestJoinPledge
	 * @param phantom охотник
	 * @param pledgeType подразделение клана
	 */
	public static void joinClan(Player requestor, Player phantom, int pledgeType)
	{
		final Clan clan = requestor.getClan();
		phantom.setPledgeType(pledgeType);
		if (pledgeType == Clan.SUBUNIT_ACADEMY)
		{
			phantom.setPowerGrade(9);
			phantom.setLvlJoinedAcademy(phantom.getLevel());
		}
		else
		{
			phantom.setPowerGrade(5);
		}
		clan.addClanMember(phantom);
		phantom.setClanPrivileges(clan.getRankPrivs(phantom.getPowerGrade()));

		final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_JOINED_THE_CLAN);
		sm.addString(phantom.getName());
		clan.broadcastToOnlineMembers(sm);
		if (clan.getCastleId() > 0)
		{
			final Castle castle = CastleManager.getInstance().getCastleByOwner(clan);
			if (castle != null)
			{
				castle.giveResidentialSkills(phantom);
			}
		}
		if (clan.getFortId() > 0)
		{
			final Fort fort = FortManager.getInstance().getFortByOwner(clan);
			if (fort != null)
			{
				fort.giveResidentialSkills(phantom);
			}
		}
		clan.broadcastToOtherOnlineMembers(new PledgeShowMemberListAdd(phantom), phantom);
		clan.broadcastToOnlineMembers(new PledgeShowInfoUpdate(clan));
		clan.broadcastToOnlineMembers(new ExPledgeCount(clan));
		phantom.setClanJoinExpiryTime(0);
		phantom.broadcastUserInfo();
	}

	/** Дуэли пати на пати без закрытой арены (High Five, патч 0741) у этой хроники нет. */
	static boolean fieldDuels()
	{
		return false;
	}

	static void fieldDuel(Player first, Player second)
	{
	}

	/**
	 * Охотник уходит из клана сам ({@link PhantomClans}: стал врагом соклановца) — как RequestWithdrawalPledge: штраф на вступление — ему, клану — нет.
	 * @param phantom охотник
	 */
	public static void leaveClan(Player phantom)
	{
		final Clan clan = phantom.getClan();
		if ((clan == null) || phantom.isClanLeader())
		{
			return;
		}
		clan.removeClanMember(phantom.getObjectId(), System.currentTimeMillis() + (PlayerConfig.ALT_CLAN_JOIN_MINS * 60000));

		final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_WITHDRAWN_FROM_THE_CLAN);
		sm.addString(phantom.getName());
		clan.broadcastToOnlineMembers(sm);
		clan.broadcastToOnlineMembers(new PledgeShowMemberListDelete(phantom.getName()));
		clan.broadcastToOnlineMembers(new ExPledgeCount(clan));
	}

	/**
	 * Глава клана охотников берёт живого игрока, который попросился шёпотом ({@link PhantomHunterClans}, раздел 4.50): обычное окно «вступить в клан?»,
	 * как из RequestJoinPledge; ответ разбирает RequestAnswerJoinPledge Mobius (условия — ещё раз там же).
	 * @return окно отправлено; {@code false} — у кого-то из двоих уже идёт другой запрос
	 */
	public static boolean askJoinClan(Player leader, Player target)
	{
		final Clan clan = leader.getClan();
		if ((clan == null) || !leader.getRequest().setRequest(target, new RequestJoinPledge()))
		{
			return false;
		}
		target.sendPacket(new AskJoinPledge(leader, 0, clan.getName()));
		return true;
	}

	/** До какого уровня клан охотников растёт сам ({@link PhantomHunterClans}): Classic — 5, выше — клановый опыт Mobius. */
	public static int clanMaxLevel()
	{
		return 5;
	}

	/** Уровни клана выше 5-го — за клановый опыт Mobius (ClanLevelData), а не за репутацию и членов из Feature.ini ({@code ClanLevelNRequirement} не действует). */
	public static boolean clanLevelByExp()
	{
		return true;
	}

	/** Адена главы за 1-й и 2-й уровень клана — как в Clan.levelUpClan; за остальные — 0. */
	public static long clanLevelAdena(int level)
	{
		return level == 1 ? 150000 : level == 2 ? 300000 : 0;
	}

	/**
	 * Война кланов охотников (раздел 4.50): сразу взаимная ({@link ClanWarState#MUTUAL}), как если бы второй клан ответил на объявление.
	 * Счёт убийств и репутацию ведёт {@code ClanWar.onKill}. Объявленная война принимается в той же записи: новая обнулила бы счёт и оставила таймер отмены старой.
	 */
	public static void startWar(Clan declarer, Clan other)
	{
		final ClanWar declared = declarer.getWarWith(other.getId());
		final ClanWar war = (declared != null) && (declared.getState() == ClanWarState.BLOOD_DECLARATION) ? declared : new ClanWar(declarer, other);
		war.mutualClanWarAccepted(declarer, other);
		war.mutualClanWarAccepted(other, declarer);
		ClanTable.getInstance().storeClanWars(war);
		refreshWar(declarer, other);
	}

	/** Конец войны — без победителя и штрафа репутации: запись войны просто убирается. */
	public static void endWar(Clan a, Clan b)
	{
		ClanTable.getInstance().deleteClanWars(a.getId(), b.getId());
		refreshWar(a, b);
	}

	/** Нижняя граница уровня клана для войны игрока: Mobius этой хроники объявляет войну от 5-го уровня ({@code RequestStartPledgeWar}), ключ её не опускает. */
	public static int warLevelFloor()
	{
		return 5;
	}

	/** Война объявлена только с одной стороны: {@code source} объявил, {@code target} ещё не ответил. */
	public static boolean warDeclaredBy(Clan source, Clan target)
	{
		if ((source == null) || (target == null))
		{
			return false;
		}
		final ClanWar war = source.getWarWith(target.getId());
		return (war != null) && (war.getState() == ClanWarState.BLOOD_DECLARATION) && (war.getAttackerClanId() == source.getId());
	}

	/** Объявление с одной стороны, как {@code RequestStartPledgeWar}. Ответ на уже объявленную войну делает её взаимной: так её понимает доска Alt+B. */
	public static void declareWar(Clan source, Clan target)
	{
		if (warDeclaredBy(target, source))
		{
			startWar(source, target);
			return;
		}
		ClanTable.getInstance().storeClanWars(new ClanWar(source, target));
		refreshWar(source, target);
	}

	/** Кланы воюют друг с другом (война взаимная). */
	public static boolean atWar(Clan a, Clan b)
	{
		if ((a == null) || (b == null))
		{
			return false;
		}
		final ClanWar war = a.getWarWith(b.getId());
		return (war != null) && (war.getState() == ClanWarState.MUTUAL);
	}

	private static void refreshWar(Clan a, Clan b)
	{
		for (Clan clan : List.of(a, b))
		{
			for (Player member : clan.getOnlineMembers(0))
			{
				member.broadcastUserInfo();
			}
		}
	}

	/**
	 * Адена в цене клан-скилла ({@code RequestAcquireSkill}, PLEDGE): у Classic и Essence — список «одно из»; если среди вариантов есть адена, платится она.
	 * Остальные предметы охотникам не нужны (раздел 4.50).
	 */
	public static long skillAdena(SkillLearn learn)
	{
		long adena = 0;
		for (List<ItemHolder> oneOf : learn.getRequiredItems())
		{
			for (ItemHolder item : oneOf)
			{
				if (item.getId() == Inventory.ADENA_ID)
				{
					adena += item.getCount();
					break;
				}
			}
		}
		return adena;
	}

	/**
	 * Заточка ивентовой вещи свитком (посох мастера Йоги, раздел 4.34): события MasterOfEnchanting в этой хронике нет.
	 * @return {@link Integer#MIN_VALUE} — свиток не подходит
	 */
	public static int enchantEventItem(Player player, Item scroll, Item item)
	{
		return Integer.MIN_VALUE;
	}

	/**
	 * Настоящий бросок заточки простым свитком (docs/LIVE_SERVER.md, п. 14).
	 * @return {@code null} — свиток к этой вещи не подходит
	 */
	public static EnchantResultType enchantRoll(Player player, EnchantScroll scroll, Item item)
	{
		return scroll.isValid(item, null) ? scroll.calculateSuccess(player, item, null) : null;
	}

	// ---------- Мировая биржа (только Essence; docs/PHANTOMS.md, раздел 4.51): здесь её нет ----------

	public static boolean exchangeEnabled()
	{
		return false;
	}

	public static long lcoin(Player player)
	{
		return 0;
	}

	public static List<PhantomExchange.Lot> exchangeOffers(Player buyer)
	{
		return List.of();
	}

	public static List<PhantomExchange.Lot> exchangeOwnLots(Player owner)
	{
		return List.of();
	}

	public static long exchangeFee(long price)
	{
		return 0;
	}

	public static long exchangeNet(long price)
	{
		return 0;
	}

	public static long exchangeAverage(int itemId)
	{
		return 0;
	}

	public static boolean exchangeRegister(Player player, Item item, int category, long price)
	{
		return false;
	}

	public static boolean exchangeBuy(Player player, long lotId)
	{
		return false;
	}

	public static boolean exchangeSettle(Player player, PhantomExchange.Lot lot)
	{
		return false;
	}

	// ---------- Тело Танатоса: сабкласс (раздел 4.45) ----------

	/**
	 * Сабкласс фантому — тело Танатоса: тот же персонаж и раса базового класса, класс — другой. Сабклассов у хроники нет ({@code MaxSubclass = 0}),
	 * а {@code addSubClass} Mobius сверяет только этот потолок: на время вызова он не ниже нужного. Живым сабклассы закрыты и так — им их негде взять.
	 * @return добавлен
	 */
	public static boolean addSubClass(Player player, int classId, int classIndex)
	{
		final int max = PlayerConfig.MAX_SUBCLASS;
		PlayerConfig.MAX_SUBCLASS = Math.max(max, classIndex);
		try
		{
			return player.addSubClass(classId, classIndex, false);
		}
		finally
		{
			PlayerConfig.MAX_SUBCLASS = max;
		}
	}

	/**
	 * Тело Танатоса выше предела сабкласса ({@code MaxSubclassLevel}): уровень и опыт Mobius режет в сеттерах, а дуал-классу разрешает больше.
	 */
	static void raiseSubClass(Player player, int classIndex, int level)
	{
		final var sub = player.getSubClasses().get(classIndex);
		final boolean dual = sub.isDualClass();
		sub.setDualClassActive(true);
		sub.setLevel(level);
		sub.setExp(org.l2jmobius.gameserver.data.xml.ExperienceData.getInstance().getExpForLevel(level));
		sub.setDualClassActive(dual);
	}

	/**
	 * Сменить класс сабкласса (стереть прежний и добавить новый на том же месте) — с тем же потолком, что {@link #addSubClass}.
	 * @return сменён
	 */
	public static boolean modifySubClass(Player player, int classIndex, int classId)
	{
		final int max = PlayerConfig.MAX_SUBCLASS;
		PlayerConfig.MAX_SUBCLASS = Math.max(max, classIndex);
		try
		{
			return player.modifySubClass(classIndex, classId, false);
		}
		finally
		{
			PlayerConfig.MAX_SUBCLASS = max;
		}
	}

	/** Вещь из инвентаря фантома в инвентарь другого (раздел 4.91): настоящий перенос, как со склада. */
	static Item transferItem(Player from, int objectId, long count, Player to)
	{
		return from.getInventory().transferItem(ItemProcessType.TRANSFER, objectId, count, to.getInventory(), from, to);
	}

	/** Фантом сам зовёт живого в обмен (раздел 4.77): конец {@code TradeRequest}, условия проверяет вызывающий. Ответ придёт штатно, в {@code AnswerTradeRequest}. */
	static void sendTradeRequest(Player from, Player to)
	{
		from.onTransactionRequest(to);
		to.sendPacket(new SendTradeRequest(from.getObjectId()));
	}

	/** Глобальный слушатель вещей в инвентаре (раздел 4.77): пакет события у хроник разный. */
	static void addItemAddListener(Object owner, BiConsumer<Player, Item> handler)
	{
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_PLAYER_ITEM_ADD, (OnPlayerItemAdd event) -> handler.accept(event.getPlayer(), event.getItem()), owner));
	}

	/** Жест живого (раздел 4.80): событие Mobius. */
	static void addSocialActionListener(Object owner, BiConsumer<Player, Integer> handler)
	{
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_PLAYER_SOCIAL_ACTION, (OnPlayerSocialAction event) -> handler.accept(event.getPlayer(), event.getSocialActionId()), owner));
	}

	/** Фантом отказал в обмене (раздел 4.70): то же, что шлёт {@code AnswerTradeRequest}. */
	static void tradeDenied(Player player, Player phantom)
	{
		final SystemMessage msg = new SystemMessage(SystemMessageId.C1_HAS_DENIED_YOUR_REQUEST_TO_TRADE);
		msg.addString(phantom.getName());
		player.sendPacket(msg);
	}

	/** Вещь фантома в окне обмена живого (раздел 4.70): то же, что шлёт {@code AddTradeItem}. */
	static void tradeOtherAdd(Player player, TradeItem item)
	{
		player.sendPacket(new TradeOtherAdd(1, item));
		player.sendPacket(new TradeOtherAdd(2, item));
	}

	/** Фантом принял заявку в друзья (раздел 4.70): то, что живому шлёт {@code RequestAnswerFriendInvite}. */
	static void friendAdded(Player player, Player phantom)
	{
		player.sendPacket(new SystemMessage(SystemMessageId.THAT_PERSON_HAS_BEEN_SUCCESSFULLY_ADDED_TO_YOUR_FRIEND_LIST));
		final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_BEEN_ADDED_TO_YOUR_FRIENDS_LIST);
		msg.addString(phantom.getName());
		player.sendPacket(msg);
		player.sendPacket(new FriendAddRequestResult(phantom, 1));
	}

	/** Фантом вошёл в мир (раздел 4.70): другу то, что шлют {@code EnterWorld} и {@code notifyFriends}. */
	static void friendLoggedIn(Player friend, Player phantom)
	{
		final SystemMessage msg = new SystemMessage(SystemMessageId.YOUR_FRIEND_S1_JUST_LOGGED_IN);
		msg.addString(phantom.getName());
		friend.sendPacket(msg);
		friend.sendPacket(new FriendStatus(phantom, FriendStatus.MODE_ONLINE));
	}

	/**
	 * Встанет ли ещё один баф, никого не вытеснив (docs/PHANTOMS.md, раздел 4.94). Лимиты раздельные: обычные бафы своим счётом, песни и танцы своим.
	 * @param player на кого
	 * @param dance песня или танец
	 * @param buffs сколько обычных бафов считать висящими
	 * @param dances сколько песен и танцев считать висящими
	 * @return {@code true}, если слот есть
	 */
	static boolean buffSlotFree(Player player, boolean dance, int buffs, int dances)
	{
		return dance ? dances < PlayerConfig.DANCES_MAX_AMOUNT : buffs < player.getStat().getMaxBuffCount();
	}

	// ---------- Охота без боя вдали от игроков (раздел 4.202): пока только High Five ----------

	static final boolean FAR_LIFE = false;
	static final boolean BABY_PETS = false;

	static boolean farPlain(Player player, boolean entering)
	{
		return false;
	}

	static int autoManaItem(Player player)
	{
		return 0;
	}

	static void farMove(Player player, WorldObject to)
	{
	}

	static void farSpend(Player player, int itemId, long count)
	{
	}

	static boolean farKill(Player player, Attackable mob)
	{
		return false;
	}

	/**
	 * @return есть ли второй слот автобанки, под ману: в этой хронике нет
	 */
	public static boolean hasAutoMana()
	{
		return false;
	}

	/**
	 * Слота маны в этой хронике нет.
	 * @param player кто пьёт
	 * @param itemId банка, 0 — пусто
	 * @param percent порог MP, %
	 */
	public static void setAutoMana(Player player, int itemId, int percent)
	{
	}

	/**
	 * @return проклятое оружие на земле: в этой хронике охотники за ним не бегают
	 */
	public static java.util.List<org.l2jmobius.gameserver.entity.WorldObject> cursedOnGround()
	{
		return java.util.List.of();
	}

	/**
	 * В этой хронике охотники проклятое оружие не подбирают.
	 * @param player кто держит оружие
	 */
	public static void restoreCursedForm(Player player)
	{
	}

	/** Окно поиска пати (охотники, HunterPartyMatching): у Classic и Essence оно другое (MatchingRoomManager) — пока охотников в нём нет. */
	public static boolean partyMatchingExists()
	{
		return false;
	}

	public static void partyMatchWait(Player player, boolean waiting)
	{
	}

	public static int partyRoomOpen(Player owner, String title, int minLevel, int maxLevel, int maxMembers)
	{
		return 0;
	}

	public static void partyRoomClose(int roomId)
	{
	}

	public static List<Integer> partyRooms()
	{
		return new ArrayList<>();
	}

	public static List<Player> partyRoomMembers(int roomId)
	{
		return new ArrayList<>();
	}

	public static Player partyRoomOwner(int roomId)
	{
		return null;
	}

	public static int[] partyRoomLevels(int roomId)
	{
		return new int[]
		{
			0,
			0
		};
	}

	public static boolean partyRoomJoin(Player player, int roomId)
	{
		return false;
	}

	public static void partyRoomLeave(Player player, int roomId)
	{
	}

	/** Dimensional Rift (охотники, HunterRift): у Classic и Essence его нет — охотники туда не ходят. */
	public static boolean riftExists()
	{
		return false;
	}

	public static int riftFragments(Player player, int type)
	{
		return 0;
	}

	public static void riftWaitingRoom(Player player)
	{
	}

	public static boolean inRiftWaitingRoom(Player player)
	{
		return false;
	}

	public static boolean riftEnter(Player leader, int type)
	{
		return false;
	}

	public static void riftExit(Player player)
	{
	}

	public static boolean inRift(Player player)
	{
		return false;
	}

	// ---------- Тату (A16, PhantomClassKits): у Essence другой API, тип Henna в ядре не называется ----------

	/**
	 * @return тату с этим id есть и подходит классу игрока
	 */
	static boolean hennaAllowed(Player player, int dyeId)
	{
		final var henna = org.l2jmobius.gameserver.data.xml.HennaData.getInstance().getHenna(dyeId);
		return (henna != null) && henna.isAllowedClass(player.getPlayerClass());
	}

	/**
	 * @return {id краски, сколько краски на нанесение, плата за нанесение}; {@code null} — такого тату нет
	 */
	static long[] hennaWear(int dyeId)
	{
		final var henna = org.l2jmobius.gameserver.data.xml.HennaData.getInstance().getHenna(dyeId);
		return henna == null ? null : new long[]
		{
			henna.getDyeItemId(),
			henna.getWearCount(),
			henna.getWearFee()
		};
	}

	/**
	 * @return это тату уже нанесено
	 */
	static boolean hasHenna(Player player, int dyeId)
	{
		for (var henna : player.getHennaList())
		{
			if ((henna != null) && (henna.getDyeId() == dyeId))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Нанести тату в свободный слот, без платы: плату берёт вызывающий.
	 * @return нанесено
	 */
	static boolean addHenna(Player player, int dyeId)
	{
		final var henna = org.l2jmobius.gameserver.data.xml.HennaData.getInstance().getHenna(dyeId);
		return (henna != null) && player.addHenna(henna);
	}

	/**
	 * Продаёт ли GM-шоп вещь из списка ({@link HunterShopPrices}): своих ограничений у этой хроники нет.
	 */
	static boolean gmShopSells(int listId, int itemId)
	{
		return true;
	}

	/**
	 * Опыт меняется ({@link PhantomPact}).
	 * @return сколько было и сколько станет
	 */
	static long[] expChange(org.l2jmobius.gameserver.mechanics.events.holders.IBaseEvent event)
	{
		final var change = (org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayableExpChanged) event;
		return new long[]
		{
			change.getOldExp(),
			change.getNewExp()
		};
	}

	/** Умеет ли хроника менять адену пешки и строку базы одной транзакцией ({@link PhantomPot}). */
	static boolean purseReady()
	{
		return false;
	}

	static boolean purse(Player player, long delta, PhantomPot.Entry entry)
	{
		return false;
	}

	/** Кастует во вред: удар или дебафф. Лечение и бафы нападением не считаются. */
	static boolean castsHarm(Creature creature)
	{
		return creature.getSkillCasters().stream().map(caster -> caster.getSkill()).anyMatch(skill -> (skill != null) && (skill.hasNegativeEffect() || skill.isDebuff()));
	}

	/** Лидер предложил сменить делёж добычи: у пешки окна нет, она согласна. Без её ответа запрос гас по сроку. */
	static void agreeLootChange(Player phantom)
	{
		final Party party = phantom.getParty();
		if (party != null)
		{
			party.answerLootChangeRequest(phantom, true);
		}
	}

	/** Есть ли где читать «Вестник»: о новом номере говорим, только если его можно открыть. Вкладка газеты есть только на High Five. */
	static boolean heraldPage()
	{
		return false;
	}

	/** В руках вард территории или боевой флаг: с ними телепорта нет ни у свитка, ни у стража. */
	public static boolean holdsFlag(Player player)
	{
		return player.isCombatFlagEquipped();
	}
}
