// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.WorldExchangeConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.data.holders.TimedHuntingZoneHolder;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.data.xml.EnchantSkillGroupsData;
import org.l2jmobius.gameserver.data.xml.SkillEnchantData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.actor.holders.player.ClientSettings;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.request.PartyRequest;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanWar;
import org.l2jmobius.gameserver.entity.clan.enums.ClanWarState;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.instancezone.Instance;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantResultType;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.enums.WorldExchangeItemStatusType;
import org.l2jmobius.gameserver.entity.item.enums.WorldExchangeItemSubType;
import org.l2jmobius.gameserver.entity.item.enums.WorldExchangeSortType;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.holders.ItemSkillHolder;
import org.l2jmobius.gameserver.entity.item.holders.PetItemHolder;
import org.l2jmobius.gameserver.entity.item.holders.WorldExchangeHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.entity.zone.type.TimedHuntingZone;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.DatabaseSpawnManager;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.InstanceManager;
import org.l2jmobius.gameserver.managers.WorldExchangeManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.buylist.Product;
import org.l2jmobius.gameserver.mechanics.buylist.ProductList;
import org.l2jmobius.gameserver.mechanics.effects.EffectFlag;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillFinishCast;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureTeleported;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.npc.OnAttackableKill;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerItemAdd;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerSocialAction;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.olympiad.CompetitionType;
import org.l2jmobius.gameserver.mechanics.olympiad.OlympiadManager;
import org.l2jmobius.gameserver.mechanics.skill.ISkillCondition;
import org.l2jmobius.gameserver.mechanics.skill.SkillConditionScope;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.TaxType;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.EffectScope;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.SkillCaster;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.mechanics.skill.targets.AffectObject;
import org.l2jmobius.gameserver.mechanics.skill.targets.AffectScope;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.clientpackets.RequestJoinPledge;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinPledge;
import org.l2jmobius.gameserver.network.serverpackets.ExPledgeCount;
import org.l2jmobius.gameserver.network.serverpackets.ExVoteSystemInfo;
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
 * в phantoms/&lt;id&gt;/java — сборка кладёт в исходники нужную. Здесь — Essence Samurai Crow (как Classic Tales Untold): адена и количество предметов {@code long},
 * есть камаэли и арбалеты, кнопки окон — текстуры {@code L2UI_CT1}. В отличие от CT-хроник: инстанс — объект {@code Instance},
 * вместо кармы — отрицательная репутация, нет зоны города, другая модель целей скиллов (цель + область), нет 7 печатей.
 */
public final class PhantomCompat
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCompat.class.getName());
	private static final int MAX_CRITICAL_HEAL_DELAY_MS = 700;
	private static final Set<Player> SOLO_WAITERS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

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
		final Party existing = partyForRecruitment(requestor);
		final Party party = existing == null ? new Party(requestor, distribution) : existing;
		if (!party.tryAddPartyMember(member, requestor))
		{
			if (existing == null)
			{
				party.discardProvisionalParty(requestor);
			}
			return false;
		}
		return true;
	}

	/** Новая пати с распределением лута: у Classic и Essence оно задаётся только пати. */
	public static void newParty(Player leader, PartyDistributionType distribution)
	{
		if (leader.getParty() == null)
		{
			final Party party = new Party(leader, distribution);
			if (!party.attachLeader(leader))
			{
				party.discardProvisionalParty(leader);
			}
		}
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

	private static boolean professionDirectDamage(Skill skill)
	{
		return skill.hasEffectType(EffectType.PHYSICAL_ATTACK, EffectType.PHYSICAL_ATTACK_HP_LINK, EffectType.MAGICAL_ATTACK,
			EffectType.HP_DRAIN, EffectType.DEATH_LINK, EffectType.LETHAL_ATTACK, EffectType.REGULAR_ATTACK, EffectType.DUAL_RANGE);
	}

	// Короткие классовые усиления 542. Длительные ступени тех же умений ведёт обычный алгоритм бафов.
	private static final List<Integer> PROFESSION_DEFENSIVE_BUFFS = List.of(109, 110, 111, 139, 287, 406, 442, 443, 445, 446, 447, 499, 622, 914, 916, 1514, 1515, 1556,
		1605, 47061, 47266, 47318, 47348, 47350, 47351, 47440, 47476, 47676, 47981, 87067, 87068, 87069, 88254, 88475, 88490, 88580, 341, 528, 47307, 47310);
	private static final List<Integer> PROFESSION_OFFENSIVE_BUFFS = List.of(176, 420, 536, 768, 769, 770, 917, 1507, 1533, 45449, 47259, 47675, 47681, 47682, 47683,
		47834, 88113, 88329, 88330, 88486, 89161);

	static List<Integer> professionCombatBuffs(Player player)
	{
		final List<Integer> result = new ArrayList<>();
		for (List<Integer> ids : List.of(PROFESSION_DEFENSIVE_BUFFS, PROFESSION_OFFENSIVE_BUFFS))
		{
			for (int id : ids)
			{
				final Skill skill = player.getKnownSkill(player.getReplacementSkill(id));
				if ((skill != null) && skill.isActive() && !skill.isToggle() && !skill.isTransformation() && (skill.getBaseAbnormalTime() > 0) && (skill.getBaseAbnormalTime() < 300))
				{
					result.add(skill.getId());
				}
			}
		}
		return result;
	}

	/** Выбираем получателя короткого усиления с учётом реального боя и текущей ступени. */
	static Player professionCombatBuffTarget(Player player, Skill skill, Creature enemy)
	{
		final int id = player.getOriginalSkill(skill.getId());
		Player recipient = player;
		if (PROFESSION_DEFENSIVE_BUFFS.contains(id))
		{
			final Creature victim = enemy == null ? null : attackTarget(enemy);
			if ((id == 341) || (id == 528) || (id == 47307) || (id == 47310))
			{
				if (id != 341)
				{
					int wounded = 0;
					for (Player ally : professionAreaRecipients(player, skill))
					{
						if ((ally.getCurrentHpPercent() < 70) && (++wounded >= 2))
						{
							return skill.checkCondition(player, player, false) ? player : null;
						}
					}
				}
				if (!(victim instanceof Player ally) || (ally.isAlikeDead()) || (ally.getCurrentHpPercent() >= 50) ||
					((ally != player) && ((player.getParty() == null) || !player.getParty().containsPlayer(ally))) ||
					(isSelfTarget(skill) && !professionAreaRecipients(player, skill).contains(ally)))
				{
					return null;
				}
				recipient = ally;
			}
			else if ((victim != player) || (player.getCurrentHpPercent() >= 75) || ((id == 110) && !player.isInsideRadius3D(enemy, 150)) ||
				((id == 916) && enemy.getSkillCasters().stream().noneMatch(caster -> caster.getSkill().isMagic())))
			{
				return null;
			}
		}
		else
		{
			if (enemy == null)
			{
				return null;
			}
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if (((template != null) && PhantomSupport.isSupport(template) && !PhantomSupport.canAssistAttack(player)) ||
				((id == 176) && !player.isInsideRadius3D(enemy, 150)))
			{
				return null;
			}
			final boolean inRange = (id == 176) || PhantomCompanionManager.inReach(player, enemy, player.getPhysicalAttackRange()) ||
				(AccountCompanions.isActiveActor(player) ? AccountCompanions.selectedSkills(player) : player.getAutoUseSettings().getAutoSkills()).stream()
					.map(player::getKnownSkill).anyMatch(attack -> (attack != null) && professionAttackReady(player, attack, enemy));
			if (!inRange)
			{
				return null;
			}
		}
		final WorldObject target = skill.getTarget(player, isSelfTarget(skill) ? player : recipient, false, true, false);
		return (target != null) && skill.checkCondition(player, target, false) ? recipient : null;
	}

	private static Skill professionEnemySkill(Player player, Skill skill)
	{
		final Skill attached = skill.getAttachedSkill(player);
		final Skill active = (attached == null) ? skill : attached;
		return (active.getAlternateEnemySkillId() > 0) ? SkillData.getInstance().getSkill(active.getAlternateEnemySkillId(), active.getLevel(), active.getSubLevel()) : active;
	}

	/** Не для общей цели пати: агро и провокация стягивают мобов и снимают их с танка (танк провоцирует сам, {@link PhantomTactics#tauntForProfession}), страх и растерянность их разгоняют, сон снимает первый же удар. */
	private static final Set<String> PROFESSION_HARMFUL_KINDS = Set.of("TARGET_LOCK", "PROVOKE", "TURN_FLEE", "CONFUSION", "TURN_PASSIVE", "SLEEP");
	private static final Set<String> PROFESSION_HARMFUL_EFFECTS = Set.of("GetAgro", "TargetMe", "Fear", "Confuse", "Distrust", "Passive");
	/** Удары, у которых то же самое делает вызванное умение: 47608 и 89155 притягивают и берут агро с каждого задетого, 88441 пугает. */
	private static final Set<Integer> PROFESSION_HARMFUL_SKILLS = Set.of(47608, 88441, 89155);
	/** Peace и Repose сбрасывают агро. */
	private static final Set<Integer> PROFESSION_HATE_DROPS = Set.of(1034, 1075);

	private static boolean professionHarmful(Skill skill)
	{
		if (PROFESSION_HARMFUL_KINDS.contains(skill.getAbnormalType().name()) || PROFESSION_HARMFUL_SKILLS.contains(skill.getId()))
		{
			return true;
		}
		final List<AbstractEffect> effects = skill.getEffects(EffectScope.GENERAL);
		return (effects != null) && effects.stream().anyMatch(effect -> PROFESSION_HARMFUL_EFFECTS.contains(effect.getClass().getSimpleName()));
	}

	/** Изученные классовые атаки и дебафы, годные для общей цели пати, включая требующие руды духов или зарядов. */
	static boolean professionAttackSkill(Player player, Skill skill)
	{
		if (!skill.isActive() || skill.isToggle() || (player.getReplacementSkill(skill.getId()) != skill.getId()) ||
			(SkillTreeData.getInstance().getClassSkill(player.getOriginalSkill(skill.getId()), skill.getLevel(), player.getPlayerClass()) == null))
		{
			return false;
		}
		final Skill active = professionEnemySkill(player, skill);
		return (active != null) && (player.getOriginalSkill(skill.getId()) != 45455) && !active.isTransformation() && isAttackSkillTarget(active) && !professionHarmful(active)
			&& (!isSelfTarget(active) || (active.getAffectScope() != AffectScope.SINGLE))
			&& (active.hasNegativeEffect() || active.isDebuff() || professionDirectDamage(active));
	}

	/** Дебаф без ударного компонента — ситуационный, если короткий и разрешён тактикой профессии. */
	static boolean professionSituationalAttack(Player player, Skill skill)
	{
		final Skill active = professionEnemySkill(player, skill);
		return (active != null) && active.isDebuff() && !professionDirectDamage(active) && (active.getBaseAbnormalTime() > 0) && (active.getBaseAbnormalTime() < 300);
	}

	/** Цель, дальность, состояние и расходники берём из текущей ступени штатного умения. */
	static boolean professionAttackReady(Player player, Skill skill, Creature enemy)
	{
		final Skill active = professionEnemySkill(player, skill);
		if ((active == null) || player.isSkillDisabled(active) || (player.getCharges() < active.getChargeConsumeCount())
			|| (player.getCurrentMp() < (player.getStat().getMpInitialConsume(active) + player.getStat().getMpConsume(active)))
			|| ((active.getItemConsumeCount() > 0) && (player.getInventory().getInventoryItemCount(active.getItemConsumeId(), -1) < active.getItemConsumeCount())))
		{
			return false;
		}
		if (active.isDebuff() && !professionDirectDamage(active) && !ProfessionDebuffs.ready(player, active, enemy, System.currentTimeMillis()))
		{
			return false;
		}
		// Сброс агро — только при угрозе самому напарнику.
		if (PROFESSION_HATE_DROPS.contains(player.getOriginalSkill(skill.getId())) && ((attackTarget(enemy) != player) || (player.getCurrentHpPercent() >= 75)))
		{
			return false;
		}
		final WorldObject target = active.getTarget(player, enemy, false, true, false);
		if ((target == null) || !active.checkCondition(player, target, false))
		{
			return false;
		}
		if (active.getAffectScope() == AffectScope.SINGLE)
		{
			return target == enemy;
		}
		final List<WorldObject> targets = active.getTargetsAffected(player, target);
		return (targets != null) && targets.contains(enemy) && (!enemy.isMonster() || (targets.stream().noneMatch(object -> (object != player) && object.isPlayable()) && !professionWakes(player, active, target, enemy, targets)));
	}

	/**
	 * Удар по площади заденет моба, который с пати не дерётся или спит. Число целей у удара ограничено, и лишний моб мог не попасть в список, но попасть под удар,
	 * поэтому в круге смотрим на всех.
	 */
	private static boolean professionWakes(Player player, Skill skill, WorldObject centre, Creature enemy, List<WorldObject> targets)
	{
		final List<Monster> hit = new ArrayList<>();
		for (WorldObject object : targets)
		{
			if (object instanceof Monster monster)
			{
				hit.add(monster);
			}
		}
		if ((skill.getAffectScope() == AffectScope.RANGE) || (skill.getAffectScope() == AffectScope.POINT_BLANK))
		{
			for (Monster monster : World.getVisibleObjectsInRange(centre, Monster.class, skill.getAffectRange()))
			{
				if (!monster.isAlikeDead() && GeoEngine.getInstance().canSeeTarget(centre, monster))
				{
					hit.add(monster);
				}
			}
		}
		return hit.stream().anyMatch(monster -> (monster != enemy) && !PhantomAreaSkills.ours(player, monster));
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
		final var players = Containers.Players();
		players.addListener(new ConsumerEventListener(players, EventType.ON_CREATURE_TELEPORTED,
			(OnCreatureTeleported event) ->
			{
				if (event.getCreature() instanceof Player player)
				{
					handler.accept(player);
				}
			}, owner));
	}

	static TimedHuntingZoneHolder activeTimedZone(Player player)
	{
		if (player == null)
		{
			return null;
		}
		final TimedHuntingZoneHolder zone = player.getTimedHuntingZone();
		if (zone == null)
		{
			return null;
		}
		final Instance instance = player.getInstanceWorld();
		if (zone.getInstanceId() == 0)
		{
			return (instance == null) && (player.isInsideZone(ZoneId.TIMED_HUNTING) || (player.isTeleporting() && TimedHuntingZone.isEntryDestination(player, zone))) ? zone : null;
		}
		return (instance != null) && (instance.getTemplateId() == zone.getInstanceId()) ? zone : null;
	}

	static boolean soloTimedZone(TimedHuntingZoneHolder zone)
	{
		return (zone != null) && (zone.getInstanceId() != 0) && zone.isSoloInstance();
	}

	private static TimedHuntingZoneHolder professionSummonZone(Player owner)
	{
		final TimedHuntingZoneHolder zone = activeTimedZone(owner);
		return (zone != null) && !soloTimedZone(zone) && (owner.getTimedHuntingZoneRemainingTime(zone.getZoneId()) > 0) ? zone : null;
	}

	static boolean canSummonProfessionHere(Player owner)
	{
		return ((owner.getInstanceId() == 0) && !owner.isInsideZone(ZoneId.TIMED_HUNTING)) || (professionSummonZone(owner) != null) || soloTimedZone(activeTimedZone(owner));
	}

	/** Из одиночного инстанса зовём напарника в точку штатного возвращения, не расходуя INSTANCE_ORIGIN владельца. */
	static Location professionSummonLocation(Player owner, Location destination)
	{
		final TimedHuntingZoneHolder zone = activeTimedZone(owner);
		if (!soloTimedZone(zone))
		{
			return timedZoneSlot(owner, destination);
		}
		if (owner.getVariables().contains(PlayerVariables.INSTANCE_ORIGIN))
		{
			final int[] origin = owner.getVariables().getIntArray(PlayerVariables.INSTANCE_ORIGIN, ";");
			if ((origin != null) && (origin.length == 3))
			{
				final Location location = new Location(origin[0], origin[1], origin[2]);
				if (townWaitLocation(location))
				{
					return location;
				}
			}
		}
		final Location exit = zone.getExitLocation();
		return (exit != null) && townWaitLocation(exit) ? exit : MapRegionData.getInstance().getTeleToLocation(owner, TeleportWhereType.TOWN);
	}

	private static boolean townWaitLocation(Location location)
	{
		return ZoneManager.getInstance().getZones(location.getX(), location.getY(), location.getZ()).stream()
			.anyMatch(zone -> (zone instanceof PeaceZone) && zone.isEnabled(0));
	}

	static boolean timedZoneContainsSlot(Player owner, Location destination)
	{
		final TimedHuntingZone current = ZoneManager.getInstance().getZone(owner, TimedHuntingZone.class);
		final TimedHuntingZone target = ZoneManager.getInstance().getZone(destination, TimedHuntingZone.class);
		return (current == null || !current.isEnabled(owner.getInstanceId())) ? (target == null || !target.isEnabled(owner.getInstanceId())) : (target == current);
	}

	static Location timedZoneSlot(Player owner, Location destination)
	{
		return timedZoneContainsSlot(owner, destination) ? destination : new Location(owner);
	}

	static boolean professionUsesOwnerAnchor(Player phantom, Player owner, Player leader)
	{
		return SOLO_WAITERS.contains(phantom) || (activeTimedZone(owner) != null) || (activeTimedZone(leader) != null) || (activeTimedZone(phantom) != null);
	}

	static boolean professionTimedZoneTransition(Player phantom, Player leader)
	{
		return (activeTimedZone(phantom) != activeTimedZone(leader)) || (SOLO_WAITERS.contains(phantom) && (leader.getInstanceId() == 0));
	}

	/** Профессиональные напарники используют один таймер владельца, в том числе после продления. */
	public static Player professionTimedHuntingOwner(Player phantom, int zoneId)
	{
		if (phantom.isAccountCompanionActor())
		{
			return AccountCompanions.timedZoneOwner(phantom, zoneId);
		}
		if (!PhantomManager.getInstance().isPhantom(phantom) || !phantom.isInTimedHuntingZone(zoneId))
		{
			return null;
		}
		final Player owner = PhantomCompanionManager.getInstance().professionOwner(phantom);
		final TimedHuntingZoneHolder zone = activeTimedZone(owner);
		return (zone != null) && !soloTimedZone(zone) && (zone.getZoneId() == zoneId) ? owner : null;
	}

	/** Личный напарник получает только оставшееся время владельца, без отдельной платы за вход. */
	static void prepareProfessionSummon(Player phantom, Player owner)
	{
		final TimedHuntingZoneHolder zone = professionSummonZone(owner);
		if (zone == null)
		{
			if (soloTimedZone(activeTimedZone(owner)))
			{
				SOLO_WAITERS.add(phantom);
			}
			else
			{
				SOLO_WAITERS.remove(phantom);
			}
			if (!phantom.isSpawned())
			{
				phantom.stopTimedHuntingZoneTask();
				phantom.getVariables().set(PlayerVariables.LAST_HUNTING_ZONE_ID, 0);
				phantom.setInstance(null);
			}
			return;
		}
		SOLO_WAITERS.remove(phantom);
		final int id = zone.getZoneId();
		phantom.stopTimedHuntingZoneTask();
		phantom.getVariables().set(PlayerVariables.LAST_HUNTING_ZONE_ID, id);
		phantom.getVariables().set(PlayerVariables.HUNTING_ZONE_TIME + id, owner.getTimedHuntingZoneRemainingTime(id));
		phantom.getVariables().set(PlayerVariables.HUNTING_ZONE_ENTRY + id, owner.getTimedHuntingZoneInitialEntry(id));
		final Instance instance = owner.getInstanceWorld();
		if (instance != null)
		{
			if (!phantom.isSpawned())
			{
				phantom.setInstance(instance);
			}
		}
	}

	static void teleportProfessionSummon(Player phantom, Player owner, Location destination)
	{
		phantom.teleToLocation(destination, false, soloTimedZone(activeTimedZone(owner)) ? null : owner.getInstanceWorld());
	}

	static boolean professionSwims(Player player)
	{
		return player.isInsideZone(ZoneId.WATER) && !player.isInsideZone(ZoneId.CASTLE);
	}

	/** При плавании держим высоту лидера, а смещение по горизонтали — внутри той же активной зоны воды. */
	static Location professionSwimmingSlot(Player phantom, Player leader, Location groundSlot)
	{
		final int z = leader.getZ();
		final var water = ZoneManager.getInstance().getZones(leader.getX(), leader.getY(), z).stream()
			.filter(zone -> (zone instanceof WaterZone) && zone.isEnabled(leader.getInstanceId())).findFirst().orElse(null);
		if (water == null)
		{
			return new Location(leader);
		}

		final boolean validSlot = water.isInsideZone(groundSlot.getX(), groundSlot.getY(), z);
		final int x = validSlot ? groundSlot.getX() : leader.getX();
		final int y = validSlot ? groundSlot.getY() : leader.getY();
		if ((x == phantom.getX()) && (y == phantom.getY()) && (z != phantom.getZ()))
		{
			// Штатное движение в воде гасит запрос с нулевым смещением по XY, даже если Z различается.
			if ((leader.getX() != x) || (leader.getY() != y))
			{
				return new Location(leader);
			}
			for (int[] offset : new int[][] {{16, 0}, {-16, 0}, {0, 16}, {0, -16}})
			{
				if (water.isInsideZone(x + offset[0], y + offset[1], z))
				{
					return new Location(x + offset[0], y + offset[1], z, leader.getHeading());
				}
			}
		}
		return new Location(x, y, z, leader.getHeading());
	}

	static boolean canFollowProfessionTravel(Player companion, Player leader)
	{
		if (leader.isInOlympiadMode() || leader.isInDuel() || leader.isJailed() || leader.isOnEvent())
		{
			return false;
		}

		final Instance destination = leader.getInstanceWorld();
		final TimedHuntingZoneHolder zone = activeTimedZone(leader);
		if (zone != null)
		{
			if (soloTimedZone(zone) || (companion.getTimedHuntingZone() != zone) || (professionTimedHuntingOwner(companion, zone.getZoneId()) != leader)
				|| (leader.getTimedHuntingZoneRemainingTime(zone.getZoneId()) <= 0))
			{
				return false;
			}
			// Общий мир не регистрирует персонажей в постоянном allowed: это мешало бы входу в другие инстансы после выхода.
			return (destination == null) || ((InstanceManager.getInstance().getInstance(destination.getId()) == destination)
				&& destination.containsPlayer(leader));
		}
		if (leader.isInsideZone(ZoneId.TIMED_HUNTING))
		{
			return false;
		}

		if ((destination == null) || (destination == companion.getInstanceWorld()))
		{
			return true;
		}
		final InstanceManager instances = InstanceManager.getInstance();
		if ((instances.getInstance(destination.getId()) != destination) || !destination.isAllowed(leader) || !destination.isAllowed(companion))
		{
			return false;
		}
		final var template = instances.getInstanceTemplate(destination.getTemplateId());
		final var group = template == null ? null : template.getEnterGroup(leader);
		return (group != null) && group.contains(companion);
	}

	static void teleportProfessionCompanion(Player companion, Player leader, Location destination)
	{
		final Instance instance = leader.getInstanceWorld();
		final boolean timed = activeTimedZone(leader) != null;
		final Location entrance = (!timed && (instance != null) && (companion.getInstanceWorld() != instance)) ? instance.getEnterLocation() : null;
		companion.teleToLocation(entrance == null ? timedZoneSlot(leader, destination) : entrance, false, instance);
		if (!timed && (instance == null) && (companion.getInstanceId() == 0) && companion.isInsideRadius3D(leader, 300))
		{
			SOLO_WAITERS.remove(companion);
		}
		if (!timed && (companion.getTimedHuntingZone() != null))
		{
			companion.stopTimedHuntingZoneTask();
			companion.getVariables().set(PlayerVariables.LAST_HUNTING_ZONE_ID, 0);
		}
	}

	static List<Player> professionAreaRecipients(Player caster, Skill skill)
	{
		return professionAreaRecipients(caster, skill, caster);
	}

	static List<Player> professionAreaRecipients(Player caster, Skill skill, Player target)
	{
		final List<WorldObject> targets = skill.getTargetsAffected(caster, target);
		if (targets == null)
		{
			return List.of();
		}
		return targets.stream().filter(Player.class::isInstance).map(Player.class::cast)
			.filter(player -> !player.isAlikeDead() && !player.isTeleporting() && (player.getInstanceId() == caster.getInstanceId()))
			.distinct().toList();
	}

	/** Амадей и Фламенко вызывают отдельные восьмисекундные эффекты для союзников. */
	static List<PhantomSupport.PartyAura> professionBardAuras(Player player)
	{
		final List<PhantomSupport.PartyAura> auras = new ArrayList<>();
		for (int id : new int[]{87101, 87103, 89023, 89024})
		{
			final Skill source = player.getKnownSkill(player.getReplacementSkill(id));
			if (source == null)
			{
				continue;
			}
			final Skill effect = switch (source.getId())
			{
				case 87101 -> SkillData.getInstance().getSkill(87102, 1);
				case 87103 -> SkillData.getInstance().getSkill(87104, 1);
				case 45583 -> SkillData.getInstance().getSkill(45585, 1);
				case 45586 -> SkillData.getInstance().getSkill(45588, 1);
				case 89037, 89039 -> source;
				default -> null;
			};
			if (effect != null)
			{
				auras.add(new PhantomSupport.PartyAura(source, effect));
			}
		}
		return auras;
	}

	/** Доступные по уровню книжные умения, без потери прежней заточки. */
	static void completeProfessionSkills(Player player)
	{
		final List<Skill> previous = new ArrayList<>(player.getAllSkills());
		ProfessionSkillProgression.learnAvailable(player, player.getReplacedSkills(), player::removeReplacedSkill);
		// Штатное дерево пропускает замены, не входящие в деревья профессий.
		// В 542 ReplaceSkillBySkill наследует ступень исходного умения. Изучаем её
		// по дереву профессии, сохраняем исходный ID и обновляем действующую замену.
		final SkillTreeData trees = SkillTreeData.getInstance();
		final SkillData skills = SkillData.getInstance();
		// Общая настройка автоизучения Божественного Вдохновения действует на живых игроков.
		// Напарнику доступны все ступени его дерева профессии на текущем уровне.
		final int inspirationId = 1405;
		int inspirationLevel = Math.max(0, player.getSkillLevel(inspirationId));
		for (SkillLearn next = trees.getClassSkill(inspirationId, inspirationLevel + 1, player.getPlayerClass());
			(next != null) && (next.getGetLevel() <= player.getLevel());
			next = trees.getClassSkill(inspirationId, inspirationLevel + 1, player.getPlayerClass()))
		{
			inspirationLevel++;
		}
		if (inspirationLevel > player.getSkillLevel(inspirationId))
		{
			player.addSkill(skills.getSkill(inspirationId, inspirationLevel), true);
		}
		ProfessionSkillProgression.advanceReplacements(player, player.getReplacedSkills(), trees::isRemoveSkill);
		player.getStat().recalculateStats(true);
		if (PhantomPartyConfig.PHANTOM_PROFESSION_BOOSTS)
		{
			restoreProfessionEnchants(player, previous);
			maximizeProfessionEnchants(player);
			ProfessionRelics.refresh(player, true);
		}
		else
		{
			dropProfessionEnchants(player);
		}
	}

	static void refreshProfessionRelics(Player player)
	{
		if (PhantomPartyConfig.PHANTOM_PROFESSION_BOOSTS)
		{
			ProfessionRelics.refresh(player, false);
		}
	}

	/** Автобафы не должны вытеснять уже действующие усиления из заполненной панели. */
	static boolean professionBuffFits(Player player, Skill skill)
	{
		final var effects = player.getEffectList();
		return (effects.getBuffInfoBySkillId(skill.getId()) != null) ||
			((skill.getAbnormalType() != AbnormalType.NONE) && (buffByAbnormal(player, skill.getAbnormalType()) != null)) ||
			buffSlotFree(player, skill.isDance(), effects.getBuffCount(), effects.getDanceCount());
	}

	private static final Set<Player> WATCHED_CASTS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

	/**
	 * Сообщать о кастах напарника, дошедших до конца: оборванный каст движок не отличает от законченного.
	 * @return следит (один слушатель на персонажа)
	 */
	static boolean watchProfessionCasts(Player player, Consumer<Skill> finished)
	{
		if (WATCHED_CASTS.add(player))
		{
			player.addListener(new ConsumerEventListener(player, EventType.ON_CREATURE_SKILL_FINISH_CAST, (OnCreatureSkillFinishCast event) -> finished.accept(event.getSkill()), player));
		}
		return true;
	}

	static PhantomSupport.BuffTarget professionBuffTarget(Player player, Skill skill)
	{
		final int duration = skill.getBaseAbnormalTime();
		if (!skill.isActive() || skill.isTransformation() || (skill.getAbnormalType() == AbnormalType.KAMAEL_TRANSFORM) || (duration < 300) || skill.hasNegativeEffect() ||
			!skill.getBuffType().isBuff() && !skill.getBuffType().isDance() &&
				!(skill.getBuffType().isTrigger() && isSelfTarget(skill) && (skill.getAffectScope() == AffectScope.SINGLE)) ||
			skill.hasEffectType(EffectType.PHYSICAL_ATTACK, EffectType.PHYSICAL_ATTACK_HP_LINK, EffectType.MAGICAL_ATTACK, EffectType.HP_DRAIN, EffectType.SUMMON, EffectType.SUMMON_NPC, EffectType.SUMMON_PET) ||
			(SkillTreeData.getInstance().getClassSkill(player.getOriginalSkill(skill.getId()), skill.getLevel(), player.getPlayerClass()) == null))
		{
			return PhantomSupport.BuffTarget.NONE;
		}
		if (isSelfTarget(skill))
		{
			return switch (skill.getAffectScope())
			{
				case SINGLE -> PhantomSupport.BuffTarget.SELF;
				case PARTY, PARTY_PLEDGE, PLEDGE -> PhantomSupport.BuffTarget.AREA;
				default -> PhantomSupport.BuffTarget.NONE;
			};
		}
		final AffectObject affect = skill.getAffectObject();
		if ((skill.getAffectScope() == AffectScope.SINGLE) && (affect != AffectObject.NOT_FRIEND) && (affect != AffectObject.NOT_FRIEND_PC) &&
			((skill.getTargetType() == TargetType.MY_PARTY) || (skill.getTargetType() == TargetType.TARGET) ||
			(skill.getTargetType() == TargetType.TARGET_OR_SELF) || (skill.getTargetType() == TargetType.ENEMY_NOT)))
		{
			return PhantomSupport.BuffTarget.ALLY;
		}
		return PhantomSupport.BuffTarget.NONE;
	}

	// Каждый раз читаем активные касты движка: отмена, смерть и конец каста сразу освобождают цель.
	static PhantomSupport.PendingRecovery professionPendingRecovery(Player healer)
	{
		final Party party = healer.getParty();
		if (party == null)
		{
			return PhantomSupport.PendingRecovery.NONE;
		}

		final Map<Player, Double> hp = new HashMap<>();
		final Set<Player> unavailableMp = new HashSet<>();
		for (Player caster : party.getMembers())
		{
			if ((caster == healer) || !canReceivePartySupport(caster, healer))
			{
				continue;
			}
			if (caster.isMpBlocked() || (caster.getCurrentMp() >= caster.getMaxRecoverableMp()))
			{
				unavailableMp.add(caster);
			}
			addPendingRecovery(hp, unavailableMp, party, caster.getSkillCaster(SkillCaster::isNormalFirstType));
			addPendingRecovery(hp, unavailableMp, party, caster.getSkillCaster(SkillCaster::isNormalSecondType));
		}
		hp.replaceAll((ally, amount) ->
		{
			final double current = ally.getCurrentHp();
			final double gain = Math.min(amount, Math.max(0, ally.getMaxRecoverableHp() - current));
			return (current + gain) * 100 / Math.max(1, ally.getMaxHp());
		});
		return new PhantomSupport.PendingRecovery(hp, unavailableMp);
	}

	private static void addPendingRecovery(Map<Player, Double> hp, Set<Player> unavailableMp, Party party, SkillCaster cast)
	{
		if ((cast == null) || (cast.getItem() != null))
		{
			return;
		}
		final Skill skill = cast.getSkill();
		if (!skill.hasEffectType(EffectType.HEAL))
		{
			return;
		}

		final long delay = cast.getPendingEffectDelay();
		if (delay < 0)
		{
			return;
		}
		for (WorldObject target : cast.getPendingEffectTargets())
		{
			if (!(target instanceof Player ally) || !party.containsPlayer(ally) || !canReceivePartySupport(ally, cast.getCaster()))
			{
				continue;
			}
			if (skill.getId() == PhantomSupport.EVA_BLESSING)
			{
				unavailableMp.add(ally);
			}
			if ((ally.getCurrentHp() < ally.getMaxHp() * 0.35) && (delay > MAX_CRITICAL_HEAL_DELAY_MS))
			{
				continue;
			}
			for (AbstractEffect effect : skill.getEffects(EffectScope.GENERAL))
			{
				final double amount = effect.estimateHpHeal(cast.getCaster(), ally, skill);
				if (amount > 0)
				{
					hp.merge(ally, amount, Double::sum);
				}
			}
		}
	}

	private static boolean canReceivePartySupport(Player player, Creature other)
	{
		return player.isOnline() && !player.isAlikeDead() && !player.isTeleporting()
			&& (player.getInstanceId() == other.getInstanceId());
	}

	static int professionSkillId(Player player, int skillId)
	{
		return player.getReplacementSkill(skillId);
	}

	static void restoreProfessionEnchants(Player player, List<Skill> previous)
	{
		if (!PhantomPartyConfig.PHANTOM_PROFESSION_BOOSTS)
		{
			return;
		}
		for (Skill old : previous)
		{
			final int subLevel = old.getSubLevel();
			if (subLevel <= 0)
			{
				continue;
			}
			final Skill learned = player.getKnownSkill(old.getId());
			if ((learned == null) || (learned.getSubLevel() >= subLevel) || !learned.isEnchantable() ||
				(!EnchantSkillGroupsData.getInstance().getRouteForSkill(learned.getId(), learned.getLevel()).contains(subLevel - (subLevel % 1000) + 1)))
			{
				continue;
			}
			final Skill enchanted = SkillData.getInstance().getSkill(learned.getId(), learned.getLevel(), subLevel);
			if ((enchanted != null) && (enchanted.getSubLevel() == subLevel))
			{
				player.addSkill(enchanted, true);
			}
		}
	}

	/** Ключ выключен: заточка, полученная при включённом, снимается и в базе. Сам напарник умения не точит. */
	private static void dropProfessionEnchants(Player player)
	{
		final SkillData skills = SkillData.getInstance();
		for (Skill snapshot : List.copyOf(player.getAllSkills()))
		{
			final int originalId = player.getOriginalSkill(snapshot.getId());
			if ((snapshot.getSubLevel() <= 0) || (SkillTreeData.getInstance().getClassSkill(originalId, snapshot.getLevel(), player.getPlayerClass()) == null))
			{
				continue;
			}
			final Skill original = skills.getSkillExact(originalId, snapshot.getLevel(), 0);
			final Skill plain = skills.getSkillExact(snapshot.getId(), snapshot.getLevel(), 0);
			if ((original != null) && (plain != null))
			{
				learnProfessionSkill(player, original, plain);
			}
		}
	}

	/** В базе хранится исходное умение, действует — его замена, если она есть. */
	private static void learnProfessionSkill(Player player, Skill original, Skill active)
	{
		player.addSkill(original, true);
		if (original.getId() != active.getId())
		{
			player.addSkill(active, false);
			if (player.getKnownSkill(original.getId()) != null)
			{
				player.removeSkill(original, false, false);
			}
		}
	}

	/** Заточка изученных классовых умений до предела, доступного в этой версии датапака. */
	private static void maximizeProfessionEnchants(Player player)
	{
		final SkillData skills = SkillData.getInstance();
		final SkillTreeData trees = SkillTreeData.getInstance();
		final EnchantSkillGroupsData routes = EnchantSkillGroupsData.getInstance();
		for (Skill snapshot : List.copyOf(player.getAllSkills()))
		{
			final int originalId = player.getOriginalSkill(snapshot.getId());
			final Skill learned = player.getKnownSkill(player.getReplacementSkill(originalId));
			if ((learned == null) || (learned.getId() != snapshot.getId()) ||
				(trees.getClassSkill(originalId, learned.getLevel(), player.getPlayerClass()) == null) ||
				trees.isRemoveSkill(player.getPlayerClass(), originalId))
			{
				continue;
			}
			final var enchant = SkillEnchantData.getInstance().getSkillEnchant(originalId);
			if ((enchant == null) || !routes.getRouteForSkill(originalId, learned.getLevel()).contains(1001) ||
				!routes.getRouteForSkill(learned.getId(), learned.getLevel()).contains(1001))
			{
				continue;
			}
			for (int subLevel = 1000 + enchant.getMaxEnchantLevel(); subLevel > learned.getSubLevel() && subLevel > 1000; subLevel--)
			{
				final Skill original = skills.getSkillExact(originalId, learned.getLevel(), subLevel);
				final Skill upgraded = skills.getSkillExact(learned.getId(), learned.getLevel(), subLevel);
				if ((original == null) || (upgraded == null))
				{
					continue;
				}
				learnProfessionSkill(player, original, upgraded);
				break;
			}
		}
	}

	static IntFunction<Item> resetProfessionGear(Player player, PhantomTemplate template, PhantomTemplate.Gear gear)
	{
		return ProfessionGearPreservation.reset(player, template, gear)::take;
	}

	static boolean professionGearMatches(Player player, PhantomTemplate.Gear gear)
	{
		return ProfessionGearPreservation.matches(player, gear);
	}

	static void professionDyes(Player player, PhantomTemplate template)
	{
		ProfessionGearPreservation.dyes(player, template);
	}

	static boolean singleClassBodies()
	{
		return true;
	}

	static boolean prepareSingleClassBody(Player player, int classId)
	{
		if (player.isSubClassActive() || player.isChangingClass() || (PlayerTemplateData.getInstance().getTemplate(classId) == null))
		{
			return false;
		}
		player.getAutoUseSettings().getAutoSkills().clear();
		player.getAutoUseSettings().getAutoBuffs().clear();
		return true;
	}

	static String checkBodyAmmunition(Player player, int ammo)
	{
		final var weapon = player.getActiveWeaponItem();
		if (weapon == null)
		{
			return "";
		}
		final Item ammunition = weapon.getItemType().isCrossbow() ? player.getInventory().findBoltForCrossBow(weapon)
			: player.getInventory().findArrowForBow(weapon);
		if ((ammunition == null) || ammunition.isEquipped() || (ammunition.getCount() <= 0))
		{
			return " no matching ammunition in the bag;";
		}
		final long count = ammunition.getCount();
		player.getInventory().reduceAmmunitionCount(ammunition.getEtcItem().getItemType());
		return ammunition.getCount() == (count - 1) ? "" : " ammunition was not spent from the bag;";
	}

	// В Essence формы обходятся без сабклассов, эта ветка общей сборки недоступна.
	public static boolean addSubClass(Player player, int classId, int classIndex)
	{
		return false;
	}

	public static boolean modifySubClass(Player player, int classIndex, int classId)
	{
		return false;
	}

	static void raiseSubClass(Player player, int classIndex, int level)
	{
	}


	static Player loadPhantom(int charId, PhantomTemplate template)
	{
		if (template.getProfession() != null)
		{
			return Player.loadProfessionCompanion(charId);
		}
		return template.isReaper() ? Player.loadSingleClassPhantom(charId,
			PlayerTemplateData.getInstance().getTemplate(template.getStartClassId()).getRace()) : Player.load(charId);
	}

	public static void rechargeShots(Player player)
	{
		player.rechargeShots(true, true, false);
	}

	/**
	 * Грейд персонажа по уровню (что носит охотник, какой свиток в бонусе .daily), как у игроков H5 — D с 20, C с 40, B с 52, A с 61, S с 76.
	 * Expertise (239) у Essence нет ни в одном дереве скиллов, штрафа за грейд Mobius не считает — живой носит любой грейд, на какой хватит адены.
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

	/** Штрафа за грейд у Essence нет. */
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
		final SystemMessage message = new SystemMessage(SystemMessageId.C1_GIVES_YOU_A_RECOMMENDATION);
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

	/** «Приглашён не тот» (сообщение 152, у Essence — THE_TARGET_CANNOT_BE_INVITED). */
	public static void sendWrongInviteTarget(Player requestor)
	{
		requestor.sendPacket(SystemMessageId.THE_TARGET_CANNOT_BE_INVITED);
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
		final Party existing = requestor.getParty();
		final Party party = existing == null ? new Party(requestor, PartyDistributionType.FINDERS_KEEPERS) : existing;
		return new PartyRequest(requestor, target, party).send();
	}

	/** Зовущий передумал: ответ живого на это окно больше ничего не сделает. */
	static void cancelJoinParty(Player requestor, Player target)
	{
		final PartyRequest request = target.getRequest(PartyRequest.class);
		if ((request != null) && (request.getPlayer() == requestor))
		{
			request.onTimeout();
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
		return AccountCompanions.isEnabled();
	}

	static boolean isAccountCompanion(Player player)
	{
		return AccountCompanions.isActiveActor(player);
	}

	static String summonAccountCompanion(Player player, int objectId)
	{
		return AccountCompanions.summon(player, objectId);
	}

	static String recallAccountCompanion(Player player)
	{
		return AccountCompanions.recall(player);
	}

	static String recallAccountCompanion(Player player, int objectId)
	{
		return AccountCompanions.recall(player, objectId);
	}

	static String accountCompanionMenu(Player player, String bypass)
	{
		return AccountCompanions.menu(player, bypass);
	}

	static String joinAccountCompanionClan(Player player, int objectId)
	{
		return AccountCompanions.joinClan(player, objectId);
	}

	/** Расширенный запас расходников личных напарников предусмотрен только в Essence. */
	static boolean usesEnhancedPersonalStock()
	{
		return true;
	}

	static boolean usesManualCompanionBuffsInPeace()
	{
		return true;
	}
	
	/** В Essence минимальный состав рейда не уменьшается автоматически. */
	public static boolean usesStrictRaidMinimum()
	{
		return true;
	}
	
	/** Пользуется ли хроника личным лимитом напарников поверх размера группы. */
	static boolean usesPersonalCompanionLimit()
	{
		return PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER > 0;
	}

	/** Сколько человек в пати: AltPartyMaxMembers, как в RequestJoinParty. */
	public static int partyMax()
	{
		return PlayerConfig.ALT_PARTY_MAX_MEMBERS;
	}

	static int availablePartySlots(Player player)
	{
		final Party party = partyForRecruitment(player);
		return party == null ? partyMax() - 1 : party.getAvailableSlots();
	}

	static Party partyForRecruitment(Player player)
	{
		final Party party = player.getParty();
		if (party != null)
		{
			return party;
		}
		final PartyRequest invitation = player.getRequest(PartyRequest.class);
		return ((invitation != null) && (invitation.getPlayer() == player)) ? invitation.getParty() : null;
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

		final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_LEFT_THE_CLAN);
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
		target.sendPacket(new AskJoinPledge(leader, clan.getName()));
		return true;
	}

	/** До какого уровня клан охотников растёт сам ({@link PhantomHunterClans}): Essence — 5, выше — клановый опыт Mobius. */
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

	/** Нижняя граница уровня клана для войны игрока: здесь уровень задаёт только ключ {@code HunterClanWarLevel}. */
	public static int warLevelFloor()
	{
		return 1;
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

	// ---------- Мировая биржа (docs/PHANTOMS.md, раздел 4.51): фантом — игрок, всё — прямыми вызовами WorldExchangeManager ----------

	/**
	 * @return биржа включена (WorldExchange.ini: EnableWorldExchange)
	 */
	public static boolean exchangeEnabled()
	{
		return WorldExchangeConfig.ENABLE_WORLD_EXCHANGE;
	}

	/**
	 * @return L-Coin в сумке
	 */
	public static long lcoin(Player player)
	{
		return player.getInventory().getInventoryItemCount(Inventory.LCOIN_ID, -1);
	}

	/**
	 * Чужие выставленные лоты в разделах оружия, брони и бижутерии — как их видит покупатель в окне биржи.
	 * @param buyer охотник
	 * @return лоты, дешёвые первыми
	 */
	public static List<PhantomExchange.Lot> exchangeOffers(Player buyer)
	{
		final List<PhantomExchange.Lot> lots = new ArrayList<>();
		for (WorldExchangeItemSubType type : List.of(WorldExchangeItemSubType.WEAPON, WorldExchangeItemSubType.ARMOR, WorldExchangeItemSubType.ACCESSORY))
		{
			for (WorldExchangeHolder holder : WorldExchangeManager.getInstance().getItemBids(buyer.getObjectId(), type, WorldExchangeSortType.PRICE_ASCE, WorldExchangeConfig.WORLD_EXCHANGE_DEFAULT_LANG))
			{
				lots.add(exchangeLot(holder));
			}
		}
		return lots;
	}

	/**
	 * @param owner охотник
	 * @return его лоты: выставленные, проданные (ждут выручку) и просроченные (ждут возврата)
	 */
	public static List<PhantomExchange.Lot> exchangeOwnLots(Player owner)
	{
		final List<PhantomExchange.Lot> lots = new ArrayList<>();
		for (List<WorldExchangeHolder> holders : WorldExchangeManager.getInstance().getPlayerBids(owner.getObjectId()).values())
		{
			for (WorldExchangeHolder holder : holders)
			{
				lots.add(exchangeLot(holder));
			}
		}
		return lots;
	}

	private static PhantomExchange.Lot exchangeLot(WorldExchangeHolder holder)
	{
		final PhantomExchange.Status status = holder.getStoreType() == WorldExchangeItemStatusType.WORLD_EXCHANGE_SOLD ? PhantomExchange.Status.SOLD : holder.getStoreType() == WorldExchangeItemStatusType.WORLD_EXCHANGE_OUT_TIME ? PhantomExchange.Status.OUT_TIME : PhantomExchange.Status.REGISTERED;
		return new PhantomExchange.Lot(holder.getWorldExchangeId(), holder.getItemInstance(), holder.getPrice(), holder.getOldOwnerId(), status);
	}

	/**
	 * @return плата адены за лот этой цены — как в registerItemBid (AdenaFee, MaxAdenaFee)
	 */
	public static long exchangeFee(long price)
	{
		final long fee = Math.round(price * WorldExchangeConfig.WORLD_EXCHANGE_ADENA_FEE);
		return WorldExchangeConfig.WORLD_EXCHANGE_MAX_ADENA_FEE != -1 ? Math.min(fee, WorldExchangeConfig.WORLD_EXCHANGE_MAX_ADENA_FEE) : fee;
	}

	/**
	 * @return сколько L-Coin получит продавец за лот этой цены — как в takeBidMoney: минус LCoinFee, но не меньше одного L-Coin и не больше 20 000 (MaxLCoinFee)
	 */
	public static long exchangeNet(long price)
	{
		final long fee = Math.max(1, Math.min(20000, Math.round((price * WorldExchangeConfig.WORLD_EXCHANGE_LCOIN_TAX * 100) / 100)));
		return price - Math.min(fee, WorldExchangeConfig.WORLD_EXCHANGE_MAX_LCOIN_TAX != -1 ? WorldExchangeConfig.WORLD_EXCHANGE_MAX_LCOIN_TAX : Long.MAX_VALUE);
	}

	/**
	 * @return средняя цена лотов этой вещи на бирже, с проданными (0 — не было)
	 */
	public static long exchangeAverage(int itemId)
	{
		return WorldExchangeManager.getInstance().getAveragePriceOfItem(itemId);
	}

	/**
	 * Выставить вещь целиком. Раздел биржи Mobius узнаёт только из окна клиента (ExWorldExchangeItemList, putIfAbsent), а без раздела registerItemBid
	 * отрывает вещь из сумки и лота не делает — раздел ставим сами, если клиент его ещё не поставил.
	 * @param category раздел: 0 — оружие, 1 — броня, 2 — бижутерия
	 * @param price цена лота в L-Coin
	 * @return выставил
	 */
	public static boolean exchangeRegister(Player player, Item item, int category, long price)
	{
		final WorldExchangeManager manager = WorldExchangeManager.getInstance();
		manager.addCategoryType(List.of(item.getId()), category);
		final int before = manager.getPlayerBids(player.getObjectId()).getOrDefault(WorldExchangeItemStatusType.WORLD_EXCHANGE_REGISTERED, List.of()).size();
		manager.registerItemBid(player, item.getObjectId(), item.getCount(), price);
		return manager.getPlayerBids(player.getObjectId()).getOrDefault(WorldExchangeItemStatusType.WORLD_EXCHANGE_REGISTERED, List.of()).size() > before;
	}

	/**
	 * Купить лот за L-Coin.
	 * @return купил
	 */
	public static boolean exchangeBuy(Player player, long lotId)
	{
		final long before = lcoin(player);
		WorldExchangeManager.getInstance().buyItem(player, lotId);
		return lcoin(player) < before;
	}

	/**
	 * Свой проданный лот — забрать L-Coin, просроченный — вернуть вещь. Выставленный не трогает: getItemStatusAndMakeAction снял бы его с продажи.
	 * @return забрал
	 */
	public static boolean exchangeSettle(Player player, PhantomExchange.Lot lot)
	{
		if (lot.status() == PhantomExchange.Status.REGISTERED)
		{
			return false;
		}
		WorldExchangeManager.getInstance().getItemStatusAndMakeAction(player, lot.id());
		for (PhantomExchange.Lot left : exchangeOwnLots(player))
		{
			if (left.id() == lot.id())
			{
				return false;
			}
		}
		return true;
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
		to.sendPacket(new SendTradeRequest(from.getObjectId(), from.getLevel()));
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
		final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_BEEN_ADDED_TO_YOUR_FRIEND_LIST);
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
		return (henna != null) && henna.isAllowedClass(player);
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
	 * @return это тату уже нанесено (слоты Essence — с 1 по {@code getAvailableHennaSlots})
	 */
	static boolean hasHenna(Player player, int dyeId)
	{
		for (int slot = 1; slot <= player.getAvailableHennaSlots(); slot++)
		{
			final var henna = player.getHenna(slot);
			if ((henna != null) && (henna.getDyeId() == dyeId))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Нанести тату в первый свободный слот, без платы: плату берёт вызывающий.
	 * @return нанесено
	 */
	static boolean addHenna(Player player, int dyeId)
	{
		final var henna = org.l2jmobius.gameserver.data.xml.HennaData.getInstance().getHenna(dyeId);
		if (henna == null)
		{
			return false;
		}
		for (int slot = 1; slot <= player.getAvailableHennaSlots(); slot++)
		{
			if (player.getHenna(slot) == null)
			{
				return player.addHenna(slot, henna);
			}
		}
		return false;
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
