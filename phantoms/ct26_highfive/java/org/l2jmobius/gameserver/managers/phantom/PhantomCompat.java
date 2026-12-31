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
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.AutoPlayConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.data.xml.EnchantItemData;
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
import org.l2jmobius.gameserver.entity.actor.holders.player.CursedWeapon;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.groups.matching.PartyMatchRoom;
import org.l2jmobius.gameserver.entity.groups.matching.PartyMatchRoomList;
import org.l2jmobius.gameserver.entity.groups.matching.PartyMatchWaitingList;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantResultType;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantResultType;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.holders.PetItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.CursedWeaponsManager;
import org.l2jmobius.gameserver.managers.DimensionalRiftManager;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.InstanceManager;
import org.l2jmobius.gameserver.managers.RaidBossSpawnManager;
import org.l2jmobius.gameserver.mechanics.buylist.BuyListHolder;
import org.l2jmobius.gameserver.mechanics.buylist.Product;
import org.l2jmobius.gameserver.mechanics.conditions.Condition;
import org.l2jmobius.gameserver.mechanics.conditions.ConditionLogicAnd;
import org.l2jmobius.gameserver.mechanics.conditions.ConditionLogicOr;
import org.l2jmobius.gameserver.mechanics.conditions.ConditionUsingItemType;
import org.l2jmobius.gameserver.mechanics.conditions.ConditionUsingSlotType;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.npc.attackable.OnAttackableKill;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.inventory.OnPlayerItemAdd;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.olympiad.CompetitionType;
import org.l2jmobius.gameserver.mechanics.olympiad.OlympiadManager;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillHolder;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.clientpackets.RequestJoinPledge;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinParty;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinPledge;
import org.l2jmobius.gameserver.network.serverpackets.ExManagePartyRoomMember;
import org.l2jmobius.gameserver.network.serverpackets.FriendPacket;
import org.l2jmobius.gameserver.network.serverpackets.FriendStatusPacket;
import org.l2jmobius.gameserver.network.serverpackets.ExVoteSystemInfo;
import org.l2jmobius.gameserver.network.serverpackets.JoinParty;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowInfoUpdate;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListAdd;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListDelete;
import org.l2jmobius.gameserver.network.serverpackets.SendTradeRequest;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.network.serverpackets.TradeOtherAdd;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * L2Hub: отличия API хроник для общего кода фантомов (phantoms/core). У каждой хроники своя копия класса
 * в phantoms/&lt;id&gt;/java — сборка кладёт в исходники нужную. Здесь — High Five: адена и количество предметов {@code long},
 * есть камаэли и арбалеты, кнопки окон — текстуры {@code L2UI_CT1}.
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
	public static final String ICON_FRAME = "L2UI_CT1.ItemWindow_DF_Frame";
	/** Ширина таблиц окна охотников на доске Alt+B (поле справа от меню). */
	public static final int BOARD_WIDTH = 520;

	/** Имена профессий в окнах модуля сверены с русским клиентом High Five. */
	static final boolean HIGH_FIVE_CLASS_NAMES = true;
	
	/**
	 * @param castle замок на идущей осаде
	 * @return спавны его стражи (раздел 4.74)
	 */
	public static Collection<org.l2jmobius.gameserver.entity.spawns.Spawn> siegeGuards(Castle castle)
	{
		return castle.getSiege().getSiegeGuardManager().getSiegeGuardSpawn();
	}

	private PhantomCompat()
	{
	}

	/** Сохранить пешку, как {@code storeMe}. При {@code HunterSaveTogether} — одной фиксацией ({@link PhantomSaveTogether}). */
	static void store(Player player)
	{
		PhantomSaveTogether.store(player);
	}

	/** Плановое сохранение из очереди. При {@code HunterSaveCommitLater} фиксация не задерживает тик. */
	static void storePlanned(Player player)
	{
		PhantomSaveTogether.storePlanned(player);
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

	/** Живые рейд-боссы мира — для рейдов охотников (раздел 4.32): здесь их держит {@code RaidBossSpawnManager}. */
	public static Collection<? extends Npc> raidBosses()
	{
		return RaidBossSpawnManager.getInstance().getBosses().values();
	}

	/** Караул у респа (раздел 4.81): время респов, поставленных при старте сервера; менеджер держит их только в таймере. */
	public static final String RAID_RESPAWNS_SQL = "SELECT boss_id, respawn_time FROM raidboss_spawnlist WHERE respawn_time > 0";

	public static Map<Integer, Spawn> raidSpawns()
	{
		return RaidBossSpawnManager.getInstance().getSpawns();
	}

	public static Map<Integer, StatSet> raidStoredInfo()
	{
		return RaidBossSpawnManager.getInstance().getStoredInfo();
	}

	public static RequestTrade requestTrade(int objectId, int itemId, long count, long price)
	{
		return new RequestTrade(objectId, itemId, count, price);
	}

	public static boolean isCrossbow(Object type)
	{
		return type == WeaponType.CROSSBOW;
	}

	/** Сосы без грейда, если торговцы хроники продают только их (Classic, Essence); 0 — сосы по грейду оружия (таблицы PhantomHunterOutfit). */
	public static int gradelessShot(boolean mage)
	{
		return 0;
	}

	/** Призванный слуга (не пет): у CT он один — getSummon(). */
	public static Summon servitor(Player player)
	{
		final Summon summon = player.getSummon();
		return (summon != null) && summon.isServitor() ? summon : null;
	}

	/** Пет (не слуга): у CT призыв один — getSummon(), если это пет. */
	public static Summon pet(Player player)
	{
		final Summon summon = player.getSummon();
		return (summon != null) && summon.isPet() ? summon : null;
	}

	/**
	 * Призвать пета из ошейника или флейты без клиента: обработчик предмета (SummonItems) зовёт флуд-защиту клиента,
	 * у охотника её нет. Поэтому как он: держатель ошейника и каст скилла предмета, дальше пета создаёт эффект SummonPet.
	 * @return каст начат
	 */
	public static boolean summonPet(Player player, Item collar)
	{
		final SkillHolder[] skills = collar.getEtcItem() == null ? null : collar.getEtcItem().getSkills();
		final Skill skill = (skills == null) || (skills.length == 0) || (skills[0] == null) ? null : skills[0].getSkill();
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
		return manager.getRegisteredNonClassBased().contains(id) ? 1 : (own != null) && own.contains(id) ? 2 : manager.getRegisteredTeamsBased().stream().anyMatch(team -> team.contains(id)) ? 3 : 0;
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
		return new int[]
		{
			OlympiadManager.getInstance().getRegisteredTeamsBased().size(),
			org.l2jmobius.gameserver.config.OlympiadConfig.OLYMPIAD_TEAMS
		};
	}

	/** Годен в тройку: очки и бои недели ещё есть. Дворянина без записи заводит сама регистрация. */
	public static boolean olympiadTeamReady(Player player)
	{
		final org.l2jmobius.gameserver.mechanics.olympiad.Olympiad olympiad = org.l2jmobius.gameserver.mechanics.olympiad.Olympiad.getInstance();
		final int id = player.getObjectId();
		return ((olympiad.getNoblePoints(id) > 0) || (olympiad.getCompetitionDone(id) == 0)) && (olympiad.getRemainingWeeklyMatches(id) > 0) && (olympiad.getRemainingWeeklyMatchesTeam(id) > 0);
	}

	/** Записать тройку на бой 3×3. */
	public static boolean olympiadRegisterTeam(List<Player> team)
	{
		return OlympiadManager.getInstance().registerTeam(team.get(0), team);
	}

	/** Записан или уже в паре: от подбора до телепорта идёт отсчёт, и в этом окне участник не в очереди и не на стадионе (раздел 4.131). */
	public static boolean olympiadRegistered(Player player)
	{
		return OlympiadManager.getInstance().isRegisteredInComp(player);
	}

	/**
	 * Свои навыки фантома на стадионе (защита, контроль, самолечение, снятие) до обычного боя: бой сопровождающего Эпилога, раздел 4.149, ключ {@code HunterOlympiadSkills}.
	 * @return начал каст — дальше в этот тик не решать
	 */
	public static boolean olympiadSkills(Player player, Player opponent, long now)
	{
		return org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_OLYMPIAD_SKILLS && OlympiadCombatSkills.tick(player, opponent, now);
	}

	/**
	 * Реакция фантома на стадионе, пока он бежит или отходит: только самозащита, лечение, снятие ({@link OlympiadCombatSkills#reactiveTick}, ключ {@code HunterOlympiadSkills}).
	 * @return начал каст
	 */
	public static boolean olympiadReactive(Player player, Player opponent, long now)
	{
		return org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_OLYMPIAD_SKILLS && OlympiadCombatSkills.reactiveTick(player, opponent, now);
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
		return skill.canBeDispeled();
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

	/** Цели атакующих скиллов охотника: по одной цели и по области. */
	private static final Set<TargetType> ATTACK_TARGETS = Set.of(TargetType.ONE, TargetType.AREA, TargetType.FRONT_AREA, TargetType.AURA, TargetType.FRONT_AURA, TargetType.BEHIND_AREA, TargetType.BEHIND_AURA);

	/** Вещи, которые AutoPlay не подбирает. */
	public static Set<Integer> ignoredAutoPickItems()
	{
		return AutoPlayConfig.IGNORED_AUTO_PICK_ITEMS;
	}

	/** Проход по геодате; у Classic и Essence инстанс — объект. */
	public static boolean canMoveToTarget(GeoEngine geo, int x, int y, int z, int tx, int ty, int tz, int instanceId)
	{
		return geo.canMoveToTarget(x, y, z, tx, ty, tz, instanceId);
	}

	/** Имя шаблона, а не номер работающего экземпляра. */
	static String instanceName(int templateId)
	{
		return InstanceManager.getInstance().getInstanceIdName(templateId);
	}

	public static void setInstanceId(Player player, int instanceId)
	{
		player.setInstanceId(instanceId);
	}

	/** Приглашающий принят в пати напарника: ответ клиенту и пати, если её ещё нет. */
	public static boolean acceptPartyJoin(Player requestor, Player member, PartyDistributionType distribution)
	{
		synchronized (requestor)
		{
			final Party existing = requestor.getParty();
			if ((existing != null) && (!existing.isLeader(requestor) || (existing.getMemberCount() >= partyMax())))
			{
				return false;
			}
			if (member.isInParty() || !PhantomAlts.canInvite(requestor))
			{
				return false;
			}
			final Party party = existing == null ? new Party(requestor, distribution) : existing;
			if (existing == null)
			{
				requestor.setPartyDistributionType(distribution);
				requestor.setParty(party);
			}
			requestor.sendPacket(new JoinParty(1));
			member.joinParty(party);
			if ((requestor.getParty() != party) || (member.getParty() != party) || !party.containsPlayer(member))
			{
				return false;
			}
			return true;
		}
	}

	/** Новая пати с распределением лута. */
	public static void newParty(Player leader, PartyDistributionType distribution)
	{
		leader.setPartyDistributionType(distribution);
		leader.setParty(new Party(leader, distribution));
	}

	public static boolean useMagic(Player player, Skill skill, boolean forceUse, boolean dontMove)
	{
		return player.useMagic(skill, forceUse, dontMove);
	}

	/**
	 * Метка текущего каста для замка реса ({@link SupportResurrection}): тот же объект, пока идёт этот каст.
	 * @return {@code null}, если не кастует
	 */
	public static Object castingToken(Player player)
	{
		return player.getCurrentSkill();
	}

	/** @return id скилла текущего каста или 0 */
	public static int castingSkillId(Player player)
	{
		return player.getCurrentSkill() == null ? 0 : player.getCurrentSkill().getSkillId();
	}

	/** Рес в core идёт через замок {@link SupportResurrection}. На Эпилоге — {@code false}: там свой путь сопровождающего ({@code 0512}). */
	public static boolean coreResLock()
	{
		return true;
	}

	public static int karma(Player player)
	{
		return player.getKarma();
	}

	/**
	 * Танатос (раздел 4.45): карма ПК.
	 */
	public static void setKarma(Player player, int value)
	{
		player.setKarma(value);
	}

	public static boolean isInTown(Player player)
	{
		return player.isInsideZone(ZoneId.TOWN);
	}

	/** Цель моба в драке: {@code AttackableAI} держит её только в ИИ, {@code getTarget()} моба пустой или старый (патч 0034). */
	public static Creature attackTarget(Creature npc)
	{
		return npc.getAI().getAttackTarget();
	}

	/** Требования умения к вещам Mobius держит вместе с остальными условиями и наружу не отдаёт. */
	private static final java.lang.reflect.Field PRE_CONDITION = skillField("_preCondition");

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

	/** @return сколько маны возьмёт выстрел из лука, который по карточке предмета стоит столько: бафы и Silent Mind уже в счёте */
	static double shotMana(Player player, double cost)
	{
		return player.calcStat(Stat.BOW_MP_CONSUME_RATE, cost, null, null);
	}

	/** Номер превращения. Отдельный список умений сервер присылает чуть позже самого превращения. */
	static int formId(Player player)
	{
		// У стоек (Vanguard, инквизитор) getTransformationId() возвращает 0.
		final var form = player.getTransformation();
		return form == null ? 0 : form.getId();
	}

	/** Снять превращение сразу, без каста. */
	static void dropForm(Player player)
	{
		player.stopTransformation(true);
	}

	static Skill formSkill(Player player, int id)
	{
		return player.getTransformSkill(id);
	}

	/**
	 * @return оружие и щит в руках те, что требует умение. Остальные условия (заряды, HP, цель) здесь не в счёт: они меняются по ходу боя
	 */
	static boolean weaponFits(Player player, Skill skill)
	{
		if (PRE_CONDITION == null)
		{
			return true;
		}
		try
		{
			final List<?> conditions = (List<?>) PRE_CONDITION.get(skill);
			return (conditions == null) || conditions.stream().noneMatch(condition -> Boolean.FALSE.equals(held(player, skill, condition)));
		}
		catch (IllegalAccessException e)
		{
			return true;
		}
	}

	/** @return {@code null} — условие не про вещи */
	private static Boolean held(Player player, Skill skill, Object condition)
	{
		if ((condition instanceof ConditionUsingItemType) || (condition instanceof ConditionUsingSlotType))
		{
			return ((Condition) condition).test(player, player, skill);
		}
		if (condition instanceof ConditionLogicAnd and)
		{
			Boolean fits = null;
			for (Condition part : and.conditions)
			{
				final Boolean held = held(player, skill, part);
				if (Boolean.FALSE.equals(held))
				{
					return false;
				}
				fits = held == null ? fits : held;
			}
			return fits;
		}
		if (condition instanceof ConditionLogicOr or)
		{
			// Одна из ветвей не про вещи — может сработать и она.
			for (Condition part : or.conditions)
			{
				final Boolean held = held(player, skill, part);
				if (!Boolean.FALSE.equals(held))
				{
					return held;
				}
			}
			return or.conditions.length == 0 ? null : false;
		}
		return null;
	}

	/** Скилл бьёт врага по одной цели или по области; что это атака, а не баф, общий код проверяет по эффектам урона. */
	public static boolean isAttackSkillTarget(Skill skill)
	{
		return ATTACK_TARGETS.contains(skill.getTargetType());
	}

	/**
	 * Как скилл бьёт по площади ({@link PhantomAreaSkills}).
	 * @return 0 — по одной цели, 1 — вокруг себя, 2 — вокруг цели, 3 — перед собой, 4 — за спиной (не используем)
	 */
	static int area(Skill skill)
	{
		return switch (skill.getTargetType())
		{
			case AURA -> 1;
			case AREA -> 2;
			case FRONT_AREA, FRONT_AURA -> 3;
			case BEHIND_AREA, BEHIND_AURA -> 4;
			default -> 0;
		};
	}

	/** @return сколько душ у камаэля */
	static int souls(Player player)
	{
		return player.getChargedSouls();
	}

	/** @return цель спит, оглушена или парализована: ударить не может */
	static boolean helpless(Creature target)
	{
		return target.isSleeping() || target.isStunned() || target.isParalyzed();
	}

	/** @return цель спит: любой удар её разбудит */
	static boolean asleep(Creature target)
	{
		return target.isSleeping();
	}

	/** Сила атакующего скилла для выбора лучших. */
	public static double skillPower(Skill skill)
	{
		return skill.getPower();
	}

	/** Баф кастуется на себя или на пати. */
	static boolean castingSkill(Player player, Skill skill)
	{
		return player.isCastingNow() && (player.getLastSkillCast() != null) && (player.getLastSkillCast().getId() == skill.getId());
	}

	public static boolean isSelfTarget(Skill skill)
	{
		final TargetType type = skill.getTargetType();
		return (type == TargetType.SELF) || (type == TargetType.PARTY);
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
		player.giveAvailableSkills(true, true, true);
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
		return skillId;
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
		player.rechargeShots(true, true);
	}

	public static final boolean MARKET_GEAR = true;

	/** История {@link PhantomOutcast}: пока только High Five, остальные хроники — вместе со вторым этапом. */
	public static final boolean OUTCAST_STORY = true;

	/** Резерв оплаты ({@link PhantomEscrow}): адена и запись сделки одной транзакцией. */
	static final boolean ESCROW = true;

	/** Кошелёк готов: проверка схемы базы при старте могла не пройти, тогда {@link #wallet} отказывает до перезапуска. */
	static boolean walletReady()
	{
		return PhantomTownSchema.enabled();
	}

	/**
	 * @param delta меньше нуля — снять с игрока, больше — зачислить
	 * @param work что записать в той же транзакции
	 * @return записано и в базе, и в сумке
	 */
	static boolean wallet(Player player, long delta, PhantomEscrow.Work work)
	{
		return PhantomTownLedger.wallet(player, delta, work::write);
	}

	/**
	 * То же с аденой на складе клана.
	 * @param clanId номер клана
	 * @param proof как узнать по базе, что запись состоялась
	 * @return записано и в базе, и на складе
	 */
	static boolean treasury(int clanId, long delta, PhantomEscrow.Work work, PhantomEscrow.Proof proof)
	{
		final org.l2jmobius.gameserver.entity.clan.Clan clan = org.l2jmobius.gameserver.data.sql.ClanTable.getInstance().getClan(clanId);
		// Вернуть расходящемуся — значит сразу его преемнику: старый склад исчезнет вместе с кланом.
		return (clan != null) && PhantomClanLedger.move((delta > 0 ? PhantomClanFate.home(clan) : clan).getWarehouse(), delta, work, proof);
	}

	/** Выяснить исходы казны, на которые база не ответила. */
	static void treasurySettle()
	{
		PhantomClanLedger.settle();
	}

	/**
	 * Вещи и запись о них одной транзакцией ({@link PhantomCraftChain}).
	 * @param debit своя стопка, из которой берут {@code take} штук; {@code null} — ничего
	 * @param itemId что выдать; 0 — ничего
	 * @return записано и в базе, и в сумке
	 */
	static boolean goods(Player player, Item debit, long take, int itemId, long count, PhantomEscrow.Work work)
	{
		return PhantomTownLedger.goods(player, debit, take, itemId, count, work::write);
	}

	static void checkTownSchema()
	{
		PhantomTownSchema.start();
	}

	static String augmentReport(Player player, boolean en)
	{
		return PhantomAugment.report(player, en);
	}

	static boolean keepStone(Item item)
	{
		return PhantomAugment.keep(item);
	}

	/** Заточка умений охотником (раздел 4.201). */
	static List<String> skillEnchant(Player player, PhantomTemplate template)
	{
		return PhantomSkillEnchant.chore(player, template);
	}

	static boolean keepBook(Player player, Item item)
	{
		return PhantomSkillEnchant.keeps(player, item);
	}

	/** Надетое хозяином героя, чего ни грейд, ни цена не покажут: атрибут и собранный комплект. */
	static boolean treasured(Player player, Item worn)
	{
		return (worn.getElementals() != null) || PhantomArmorSets.whole(player, worn);
	}

	/** Надетое ценнее вещи с прилавка (раздел 4.201). */
	static boolean keepsGear(Player player, Item worn, ItemTemplate next)
	{
		return PhantomHuntersConfig.HUNTER_GEAR_UPGRADES && PhantomEquipment.keeps(player, worn, next);
	}

	static String skillPlan(Player player, PhantomTemplate template, boolean en)
	{
		return PhantomSkillEnchant.plan(player, template, en);
	}

	static PhantomTownStop.Errand townErrands(Player player, PhantomTownStop.Shopping purchases)
	{
		return new PhantomTownErrands(player, purchases);
	}

	static PhantomTownStop.Errand gemTrip(Player player)
	{
		return PhantomGemTrip.start(player);
	}

	/**
	 * Заказ кожи (раздел 4.162): та же бронь, что у лавок, почты, складов и обмена.
	 * @return {@code null} — один из двоих занят другой сделкой или ждёт перезагрузки сумки
	 */
	static PhantomCraftOrders.DealTicket dealTicket(Player customer, Player maker)
	{
		final PhantomStoreSafety.Reservation slots = PhantomStoreSafety.reserve(customer, maker);
		return slots == null ? null : slots::close;
	}

	static double weaponRank(Player player, Item item)
	{
		return PhantomEquipment.weapon(player, item);
	}

	static double jewelRank(Player player, Item item, boolean equip)
	{
		return PhantomEquipment.jewel(player, item, equip);
	}

	static int setRank(Player player, Item item, int slot, Item current)
	{
		return PhantomArmorSets.rank(player, item, slot, current);
	}

	static String setReport(Player player, boolean en)
	{
		return PhantomArmorSets.report(player, en);
	}

	/** Уровень штрафа смерти (скилл 5076); на хрониках без него — 0. */
	public static int deathPenalty(Player player)
	{
		return player.getDeathPenaltyBuffLevel();
	}

	public static void reduceDeathPenalty(Player player)
	{
		player.reduceDeathPenaltyBuffLevel();
	}

	public static int expertiseLevel(Player player)
	{
		return player.getExpertiseLevel();
	}

	public static void refreshExpertisePenalty(Player player)
	{
		player.refreshExpertisePenalty();
	}

	public static void refreshOverloaded(Player player)
	{
		player.refreshOverloaded();
	}

	public static void leave7sDungeon(Player player)
	{
		player.setIn7sDungeon(false);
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
		if (PlayerConfig.NEVIT_ENABLED)
		{
			target.sendPacket(new ExVoteSystemInfo(target));
		}
		storeRecom(hunter);
		storeRecom(target);
	}

	/**
	 * Записать реки игрока в базу.
	 * @param player игрок
	 */
	public static void storeRecom(Player player)
	{
		player.storeRecommendationValues();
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
		return creature.getEffectList().getBuffInfoByAbnormalType(type);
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

	/** Цели скилла: все из события, а если их нет — основная цель. */
	public static List<WorldObject> skillTargets(OnCreatureSkillUse event)
	{
		final Collection<WorldObject> targets = event.getTargets();
		final List<WorldObject> all = new ArrayList<>(targets != null ? targets : List.of());
		if (all.isEmpty() && (event.getTarget() != null))
		{
			all.add(event.getTarget());
		}
		return all;
	}

	// ---------- Семь печатей (docs/PHANTOMS.md, раздел 4.42) ----------

	/** Сохраняем припасы при сворачивании походов и после смены недели. */
	static boolean catacombStock(int itemId)
	{
		return (itemId == 4679) || (itemId == 5575) || ((itemId >= 6360) && (itemId <= 6362));
	}

	/** @return у хроники есть Семь печатей */
	public static boolean sevenSigns()
	{
		return true;
	}

	/** @return период: 0 — набор, 1 — соревнование, 2 — итоги, 3 — проверка печатей */
	public static int sevenSignsPeriod()
	{
		return SevenSigns.getInstance().getCurrentPeriod();
	}

	public static int sevenSignsCycle()
	{
		return SevenSigns.getInstance().getCurrentCycle();
	}

	/** @return сторона игрока: 0 — нет, 1 — Закат, 2 — Рассвет */
	public static int sevenSignsCabal(Player player)
	{
		return SevenSigns.getInstance().getPlayerCabal(player.getObjectId());
	}

	/** @return сторонников стороны */
	public static int sevenSignsMembers(int cabal)
	{
		return SevenSigns.getInstance().getTotalMembers(cabal);
	}

	/** @return голосов стороны за печать: 1 — Алчность, 2 — Гнозис, 3 — Раздор */
	public static int sevenSignsVotes(int cabal, int seal)
	{
		return SevenSigns.getInstance().getSealProportion(seal, cabal);
	}

	/** @return сторона с наибольшим счётом (0 — ничья) */
	public static int sevenSignsWinner()
	{
		return SevenSigns.getInstance().getCabalHighestScore();
	}

	/** @return чья печать (0 — ничья) */
	public static int sevenSignsSealOwner(int seal)
	{
		return SevenSigns.getInstance().getSealOwner(seal);
	}

	/**
	 * Вступить, как у жреца ({@code SignsPriest}): в Закат нельзя клану с замком, в Рассвет после второй профы — за адену, если у клана нет замка.
	 * @return вступил
	 */
	public static boolean sevenSignsJoin(Player player, int cabal, int seal)
	{
		final boolean castle = (player.getClan() != null) && (player.getClan().getCastleId() > 0);
		if ((cabal == SevenSigns.CABAL_DUSK) && FeatureConfig.ALT_GAME_CASTLE_DUSK && castle)
		{
			return false;
		}
		if ((cabal == SevenSigns.CABAL_DAWN) && FeatureConfig.ALT_GAME_CASTLE_DAWN && (player.getPlayerClass().level() >= 2) && !castle && !reduceAdena(player, ItemProcessType.FEE, FeatureConfig.SSQ_JOIN_DAWN_ADENA_FEE, player, false))
		{
			return false;
		}
		SevenSigns.getInstance().setPlayerInfo(player.getObjectId(), cabal, seal);
		return true;
	}

	/**
	 * Сдать жрецу все печатные камни: вклад и древняя адена — как у {@code SignsPriest}.
	 * @return очки вклада; 0 — нечего сдавать; -1 — вклад на пределе ({@code AltMaxPlayerContrib})
	 */
	public static long sevenSignsContribute(Player player)
	{
		final long blue = player.getInventory().getInventoryItemCount(SevenSigns.SEAL_STONE_BLUE_ID, -1);
		final long green = player.getInventory().getInventoryItemCount(SevenSigns.SEAL_STONE_GREEN_ID, -1);
		final long red = player.getInventory().getInventoryItemCount(SevenSigns.SEAL_STONE_RED_ID, -1);
		if ((blue + green + red) <= 0)
		{
			return 0;
		}
		final long score = SevenSigns.getInstance().addPlayerStoneContrib(player.getObjectId(), blue, green, red);
		if (score < 0)
		{
			return -1;
		}
		if (blue > 0)
		{
			player.destroyItemByItemId(ItemProcessType.FEE, SevenSigns.SEAL_STONE_BLUE_ID, blue, player, false);
		}
		if (green > 0)
		{
			player.destroyItemByItemId(ItemProcessType.FEE, SevenSigns.SEAL_STONE_GREEN_ID, green, player, false);
		}
		if (red > 0)
		{
			player.destroyItemByItemId(ItemProcessType.FEE, SevenSigns.SEAL_STONE_RED_ID, red, player, false);
		}
		return score;
	}

	/**
	 * Охотник зовёт живого игрока в пати (стратег, {@code [[PARTY имя]]}): обычное окно «вступить в пати?», как из RequestJoinParty; ответ разбирает RequestAnswerJoinParty Mobius.
	 * @return окно отправлено; {@code false} — у кого-то из двоих уже идёт другой запрос
	 */
	public static boolean askJoinParty(Player requestor, Player target)
	{
		if (requestor.isProcessingRequest() || target.isProcessingRequest())
		{
			return false;
		}
		target.sendPacket(new AskJoinParty(requestor.getName(), PartyDistributionType.FINDERS_KEEPERS));
		target.setActiveRequester(requestor);
		requestor.onTransactionRequest(target);
		requestor.setPartyDistributionType(PartyDistributionType.FINDERS_KEEPERS);
		return true;
	}

	/** Зовущий передумал: ответ живого на это окно больше ничего не сделает. */
	static void cancelJoinParty(Player requestor, Player target)
	{
		if (target.getActiveRequester() == requestor)
		{
			target.setActiveRequester(null);
			requestor.onTransactionResponse();
		}
	}

	/** @return сколько маны прибывает за один шаг восстановления, три секунды */
	static double mpRegen(Player player)
	{
		return org.l2jmobius.gameserver.mechanics.stats.Formulas.calcMpRegen(player);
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

	/** Сколько человек в пати: у CT — 9, как в RequestJoinParty. */
	public static int partyMax()
	{
		return 9;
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
			final BuyListHolder list = BuyListData.getInstance().getBuyList(listId);
			if ((list != null) && (list.getNpcsAllowed() != null))
			{
				npcs.addAll(list.getNpcsAllowed());
			}
		}
		return npcs;
	}

	/**
	 * Для BUY стратега: что торговец продаёт по своим спискам и почём — с налогом, как в RequestBuyItem (налог замка и базовый из MerchantPriceConfig).
	 * @param npc торговец в мире
	 * @param listIds номера списков (имена файлов data/buylists)
	 * @param goods куда сложить: id вещи → цена; одно и то же в двух списках — дешевле
	 */
	public static void merchantGoods(Npc npc, Collection<Integer> listIds, Map<Integer, Long> goods)
	{
		double tax = 0.5;
		if ((npc instanceof Merchant merchant) && (merchant.getMpc() != null))
		{
			tax = merchant.getMpc().getCastleTaxRate() + merchant.getMpc().getBaseTaxRate();
		}
		for (int listId : listIds)
		{
			final BuyListHolder list = BuyListData.getInstance().getBuyList(listId);
			if ((list == null) || !list.isNpcAllowed(npc.getId()))
			{
				continue;
			}
			for (Product product : list.getProducts())
			{
				if (product.getPrice() > 0)
				{
					goods.merge(product.getItemId(), (long) (product.getPrice() * (1 + tax)), Math::min);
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
		phantom.setClanJoinExpiryTime(0);
		phantom.broadcastUserInfo();
	}

	/** Дуэль пати на пати там, где стоят, без закрытой арены (патч 0741): есть только здесь. */
	static boolean fieldDuels()
	{
		return true;
	}

	/** Завести такую дуэль: ведущие двух пати ({@link PhantomClanDuels}). */
	static void fieldDuel(Player first, Player second)
	{
		org.l2jmobius.gameserver.managers.DuelManager.getInstance().addDuel(first, second, 2);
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
		clan.removeClanMember(phantom.getObjectId(), System.currentTimeMillis() + TimeUnit.DAYS.toMillis(PlayerConfig.ALT_CLAN_JOIN_DAYS));

		final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_WITHDRAWN_FROM_THE_CLAN);
		sm.addString(phantom.getName());
		clan.broadcastToOnlineMembers(sm);
		clan.broadcastToOnlineMembers(new PledgeShowMemberListDelete(phantom.getName()));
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
		target.sendPacket(new AskJoinPledge(leader.getObjectId(), null, 0, clan.getName()));
		return true;
	}

	/** До какого уровня клан охотников растёт сам ({@link PhantomHunterClans}): H5 — 10 (11-й — за территорию). */
	public static int clanMaxLevel()
	{
		return 10;
	}

	/** Уровни клана выше 5-го — за клановый опыт Mobius (ClanLevelData), а не за репутацию и членов из Feature.ini ({@code ClanLevelNRequirement} не действует). */
	public static boolean clanLevelByExp()
	{
		return false;
	}

	/** Адена главы за 1-й и 2-й уровень клана — как в Clan.levelUpClan; за остальные — 0. */
	public static long clanLevelAdena(int level)
	{
		return level == 1 ? 650000 : level == 2 ? 2500000 : 0;
	}

	/**
	 * Война кланов охотников (раздел 4.50): взаимная, как если бы оба главы объявили её друг другу ({@code RequestStartPledgeWar}).
	 * Враг по войне атакуем без флага, его смерть — без кармы, репутацию переносит {@code Player.doDie}.
	 */
	public static void startWar(Clan declarer, Clan other)
	{
		ClanTable.getInstance().storeClanWars(declarer.getId(), other.getId());
		ClanTable.getInstance().storeClanWars(other.getId(), declarer.getId());
		refreshWar(declarer, other);
	}

	/** Конец войны — с обеих сторон, как {@code RequestStopPledgeWar}, но без штрафа репутации. */
	public static void endWar(Clan a, Clan b)
	{
		ClanTable.getInstance().deleteClanWars(a.getId(), b.getId());
		ClanTable.getInstance().deleteClanWars(b.getId(), a.getId());
		refreshWar(a, b);
	}

	/** Война объявлена только с одной стороны: {@code source} объявил, {@code target} ещё нет. */
	public static boolean warDeclaredBy(Clan source, Clan target)
	{
		return (source != null) && (target != null) && source.isAtWarWith(target.getId()) && !target.isAtWarWith(source.getId());
	}

	/** Нижняя граница уровня клана для войны игрока: здесь уровень задаёт только ключ {@code HunterClanWarLevel}. */
	public static int warLevelFloor()
	{
		return 1;
	}

	/** Объявление с одной стороны, как {@code RequestStartPledgeWar}: для самопроверки ответа на войну. */
	public static void declareWar(Clan source, Clan target)
	{
		ClanTable.getInstance().storeClanWars(source.getId(), target.getId());
	}

	/** Кланы воюют друг с другом (оба объявили). */
	public static boolean atWar(Clan a, Clan b)
	{
		return (a != null) && (b != null) && a.isAtWarWith(b.getId()) && b.isAtWarWith(a.getId());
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
	 * Адена в цене клан-скилла ({@code RequestAcquireSkill}, PLEDGE): у CT — набор предметов, все нужны. Остальные предметы охотникам не нужны (раздел 4.50).
	 */
	public static long skillAdena(SkillLearn learn)
	{
		long adena = 0;
		for (ItemHolder item : learn.getRequiredItems())
		{
			if (item.getId() == Inventory.ADENA_ID)
			{
				adena += item.getCount();
			}
		}
		return adena;
	}

	/**
	 * Заточка вещи свитком на сервере, как кнопка живого ({@code RequestEnchantItem} без пакетов и без поддержки): свиток уходит, шанс — Mobius.
	 * Провал: защищённый свиток — уровень остаётся, благословлённый — 0, обычный — вещь ломается (кристаллы — как у Mobius). Охотникам — для посоха мастера Йоги (раздел 4.34).
	 * @return уровень заточки после; -1 — вещь сломалась; {@link Integer#MIN_VALUE} — свиток к ней не подходит
	 */
	public static int enchantEventItem(Player player, Item scroll, Item item)
	{
		final EnchantScroll template = EnchantItemData.getInstance().getEnchantScroll(scroll);
		if ((template == null) || !template.isValid(item, null) || (item.getEnchantLevel() >= template.getMaxEnchantLevel()) || (player.getInventory().destroyItem(ItemProcessType.FEE, scroll.getObjectId(), 1, player, item) == null))
		{
			return Integer.MIN_VALUE;
		}
		final EnchantResultType result = template.calculateSuccess(player, item, null);
		if (result == EnchantResultType.SUCCESS)
		{
			item.setEnchantLevel(item.getEnchantLevel() + 1);
			item.updateDatabase();
			return item.getEnchantLevel();
		}
		if ((result != EnchantResultType.FAILURE) || template.isSafe())
		{
			return item.getEnchantLevel();
		}
		if (template.isBlessed())
		{
			item.setEnchantLevel(0);
			item.updateDatabase();
			return 0;
		}
		if (item.isEquipped())
		{
			player.getInventory().unEquipItemInSlotAndRecord(item.getLocationSlot());
		}
		final int crystalId = item.getTemplate().getCrystalItemId();
		final int crystals = Math.max(1, item.getCrystalCount() - ((item.getTemplate().getCrystalCount() + 1) / 2));
		player.getInventory().destroyItem(ItemProcessType.DESTROY, item, player, null);
		if ((crystalId != 0) && item.getTemplate().isCrystallizable())
		{
			player.getInventory().addItem(ItemProcessType.COMPENSATE, crystalId, crystals, player, item);
		}
		return -1;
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
	 * Сабкласс фантому — тело Танатоса: тот же персонаж и раса базового класса, класс — другой.
	 * @return добавлен
	 */
	public static boolean addSubClass(Player player, int classId, int classIndex)
	{
		return player.addSubClass(classId, classIndex);
	}

	/**
	 * Тело Танатоса выше предела сабкласса ({@code MaxSubclassLevel}): уровень и опыт Mobius режет только в сеттерах, а новый держатель берёт как есть.
	 */
	static void raiseSubClass(Player player, int classIndex, int level)
	{
		final org.l2jmobius.gameserver.entity.actor.holders.player.SubClassHolder sub = player.getSubClasses().get(classIndex);
		player.getSubClasses().put(classIndex, new org.l2jmobius.gameserver.entity.actor.holders.player.SubClassHolder(sub.getId(), org.l2jmobius.gameserver.data.xml.ExperienceData.getInstance().getExpForLevel(level), (int) sub.getSp(), (byte) level, classIndex));
	}

	/**
	 * Сменить класс сабкласса (стереть прежний и добавить новый на том же месте).
	 * @return сменён
	 */
	public static boolean modifySubClass(Player player, int classIndex, int classId)
	{
		return player.modifySubClass(classIndex, classId);
	}

	/** Вещь из инвентаря фантома в инвентарь другого (раздел 4.91): настоящий перенос, как со склада. */
	static Item transferItem(Player from, int objectId, long count, Player to)
	{
		// Из рук героя, которого ведёт ИИ, ничего не уходит (раздел 4.250).
		if (PhantomGuests.is(from))
		{
			return null;
		}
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

	/** Жест живого (раздел 4.80): такого события у Mobius здесь нет, о жесте сообщает врезка в {@code RequestActionUse}. */
	static void addSocialActionListener(Object owner, BiConsumer<Player, Integer> handler)
	{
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
		player.sendPacket(new TradeOtherAdd(item));
	}

	/** Фантом принял заявку в друзья (раздел 4.70): то, что живому шлёт {@code RequestAnswerFriendInvite}. */
	static void friendAdded(Player player, Player phantom)
	{
		player.sendPacket(new SystemMessage(SystemMessageId.THAT_PERSON_HAS_BEEN_SUCCESSFULLY_ADDED_TO_YOUR_FRIEND_LIST));
		final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_BEEN_ADDED_TO_YOUR_FRIENDS_LIST);
		msg.addString(phantom.getName());
		player.sendPacket(msg);
		player.sendPacket(new FriendPacket(true, phantom.getObjectId()));
	}

	/** Фантом вошёл в мир (раздел 4.70): другу то, что шлют {@code EnterWorld} и {@code notifyFriends}. */
	static void friendLoggedIn(Player friend, Player phantom)
	{
		final SystemMessage msg = new SystemMessage(SystemMessageId.YOUR_FRIEND_S1_JUST_LOGGED_IN);
		msg.addString(phantom.getName());
		friend.sendPacket(msg);
		friend.sendPacket(new FriendStatusPacket(phantom.getObjectId()));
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

	// ---------- Охота без боя вдали от игроков (раздел 4.202) ----------

	/** Хроника умеет {@link PhantomFarLife}. */
	static final boolean FAR_LIFE = true;
	static final boolean BABY_PETS = true;

	/** Без слуги и пета (у них доля опыта и корм), на своих ногах, в общем мире. */
	static boolean farPlain(Player player, boolean entering)
	{
		return ((player.getSummon() == null) || (entering && PhantomPets.canRecall(player))) && !player.isMounted() && !player.isTransformed() && (player.getInstanceId() == 0);
	}

	static int autoManaItem(Player player)
	{
		return player.getAutoUseSettings().getAutoManaItem();
	}

	/** Переставить без телепорта и пакетов: рядом никого. */
	static void farMove(Player player, WorldObject to)
	{
		player.setXYZ(to.getX(), to.getY(), to.getZ());
		player.revalidateZone(true);
	}

	static void farSpend(Player player, int itemId, long count)
	{
		// Вдали расход — сразу за несколько ударов. В закупке обе стопки учтены вместе.
		final long training = Math.min(count, PhantomShotStock.extra(player, itemId));
		if (training > 0)
		{
			if (!player.destroyItemByItemId(ItemProcessType.NONE, org.l2jmobius.gameserver.managers.world.StarterKitItems.otherShot(itemId), training, null, false))
			{
				return;
			}
			count -= training;
		}
		if (count > 0)
		{
			player.destroyItemByItemId(ItemProcessType.NONE, itemId, count, null, false);
		}
	}

	/**
	 * Моб умирает от охотника, как от последнего удара: опыт, дроп, квесты, делёж в пати и респ — всё штатное. Умереть моб может один раз, поэтому двоим он не достанется.
	 */
	static boolean farKill(Player player, Attackable mob)
	{
		if (mob.isAlikeDead() || mob.isInvul() || !mob.isSpawned())
		{
			return false;
		}
		mob.addDamageHate(player, mob.getMaxHp(), 1);
		if (!mob.doDie(player))
		{
			return false;
		}
		// Соседи из клана моба пришли на помощь: бить некого, пусть стоят.
		World.forEachVisibleObjectInRange(mob, Attackable.class, Math.max(600, mob.getTemplate().getClanHelpRange()), called ->
		{
			if (!called.isDead() && called.hasAI() && (called.getAI().getAttackTarget() == player))
			{
				called.stopHating(player);
				called.setTarget(null);
				called.getAI().setIntentionActive();
			}
		});
		// Автолут выключен — добыча лежит у трупа.
		for (Item item : World.getVisibleObjectsInRange(mob, Item.class, 300))
		{
			if (item.getOwnerId() == player.getObjectId())
			{
				player.doPickupItem(item);
			}
		}
		return true;
	}

	/**
	 * @return есть ли второй слот автобанки, под ману (патч 0121)
	 */
	public static boolean hasAutoMana()
	{
		return true;
	}

	/**
	 * Слот маны в AutoUse.
	 * @param player кто пьёт
	 * @param itemId банка, 0 — пусто
	 * @param percent порог MP, %
	 */
	public static void setAutoMana(Player player, int itemId, int percent)
	{
		player.getAutoUseSettings().setAutoManaItem(itemId);
		player.getAutoPlaySettings().setAutoManaPercent(percent);
	}

	/**
	 * @return проклятое оружие, лежащее на земле
	 */
	public static List<WorldObject> cursedOnGround()
	{
		final List<WorldObject> items = new ArrayList<>();
		for (CursedWeapon weapon : CursedWeaponsManager.getInstance().getCursedWeapons())
		{
			if (weapon.isDropped() && !weapon.isActivated() && (weapon.getItem() != null) && weapon.getItem().isSpawned())
			{
				items.add(weapon.getItem());
			}
		}
		return items;
	}

	/**
	 * Вход фантома идёт мимо EnterWorld: облик проклятого оружия после рестарта сервера вернуть самим, остальное сделал {@code CursedWeaponsManager.checkPlayer} при загрузке.
	 * @param player кто держит оружие
	 */
	public static void restoreCursedForm(Player player)
	{
		final CursedWeapon weapon = player.isTransformed() ? null : CursedWeaponsManager.getInstance().getCursedWeapon(player.getCursedWeaponEquippedId());
		if (weapon != null)
		{
			weapon.doTransform();
		}
	}

	/** Окно поиска пати (охотники, HunterPartyMatching): у CT — PartyMatchRoomList и PartyMatchWaitingList. */
	public static boolean partyMatchingExists()
	{
		return true;
	}

	/** Поставить в список ожидающих пати ({@code true}) или убрать из него. */
	public static void partyMatchWait(Player player, boolean waiting)
	{
		if (waiting)
		{
			PartyMatchWaitingList.getInstance().addPlayer(player);
		}
		else
		{
			PartyMatchWaitingList.getInstance().removePlayer(player);
		}
	}

	/**
	 * Открыть комнату, как {@code RequestPartyMatchList}: владелец и его пати — в комнате.
	 * @return id комнаты
	 */
	public static int partyRoomOpen(Player owner, String title, int minLevel, int maxLevel, int maxMembers)
	{
		final PartyMatchRoomList rooms = PartyMatchRoomList.getInstance();
		final PartyMatchRoom room;
		final int id;
		synchronized (rooms)
		{
			id = rooms.getMaxId();
			room = new PartyMatchRoom(id, title, 0, minLevel, maxLevel, maxMembers, owner);
			rooms.addPartyMatchRoom(id, room);
		}
		PartyMatchWaitingList.getInstance().removePlayer(owner);
		if (owner.isInParty())
		{
			for (Player member : owner.getParty().getMembers())
			{
				if ((member != null) && (member != owner))
				{
					member.setPartyRoom(id);
					room.addMember(member);
				}
			}
		}
		owner.setPartyRoom(id);
		owner.broadcastUserInfo();
		return id;
	}

	/** Закрыть комнату: всем в ней — штатное «комната распущена». */
	public static void partyRoomClose(int roomId)
	{
		if (PartyMatchRoomList.getInstance().getRoom(roomId) != null)
		{
			PartyMatchRoomList.getInstance().deleteRoom(roomId);
		}
	}

	/** Все id комнат. */
	public static List<Integer> partyRooms()
	{
		final List<Integer> ids = new ArrayList<>();
		for (PartyMatchRoom room : PartyMatchRoomList.getInstance().getRooms())
		{
			ids.add(room.getId());
		}
		return ids;
	}

	/** Кто в комнате (вместе с владельцем); комнаты нет — пусто. */
	public static List<Player> partyRoomMembers(int roomId)
	{
		final PartyMatchRoom room = PartyMatchRoomList.getInstance().getRoom(roomId);
		return room == null ? new ArrayList<>() : new ArrayList<>(room.getPartyMembers());
	}

	/** Владелец комнаты; комнаты нет — {@code null}. */
	public static Player partyRoomOwner(int roomId)
	{
		final PartyMatchRoom room = PartyMatchRoomList.getInstance().getRoom(roomId);
		return room == null ? null : room.getOwner();
	}

	/** Уровни комнаты: {@code [min, max]}; комнаты нет — {@code [0, 0]}. */
	public static int[] partyRoomLevels(int roomId)
	{
		final PartyMatchRoom room = PartyMatchRoomList.getInstance().getRoom(roomId);
		return room == null ? new int[]
		{
			0,
			0
		} : new int[]
		{
			room.getMinLevel(),
			room.getMaxLevel()
		};
	}

	/**
	 * Войти в чужую комнату, как {@code RequestPartyMatchDetail}: уровень подходит и есть место.
	 * @return вошёл
	 */
	public static boolean partyRoomJoin(Player player, int roomId)
	{
		final PartyMatchRoom room = PartyMatchRoomList.getInstance().getRoom(roomId);
		if ((room == null) || (player.getLevel() < room.getMinLevel()) || (player.getLevel() > room.getMaxLevel()) || (room.getMembers() >= room.getMaxMembers()))
		{
			return false;
		}
		PartyMatchWaitingList.getInstance().removePlayer(player);
		player.setPartyRoom(roomId);
		for (Player member : room.getPartyMembers())
		{
			if (member == null)
			{
				continue;
			}
			member.sendPacket(new ExManagePartyRoomMember(player, room, 0));
			final SystemMessage sm = new SystemMessage(SystemMessageId.C1_HAS_ENTERED_THE_PARTY_ROOM);
			sm.addString(player.getName());
			member.sendPacket(sm);
		}
		room.addMember(player);
		player.broadcastUserInfo();
		return true;
	}

	/** Выйти из чужой комнаты, как {@code RequestWithdrawPartyRoom}: остальным — штатное «покинул комнату». */
	public static void partyRoomLeave(Player player, int roomId)
	{
		final PartyMatchRoom room = PartyMatchRoomList.getInstance().getRoom(roomId);
		if ((room != null) && (room.getOwner() != player))
		{
			room.deleteMember(player);
		}
		player.setPartyRoom(0);
		player.broadcastUserInfo();
	}

	/** Dimensional Rift (охотники, HunterRift): у CT он есть. */
	public static boolean riftExists()
	{
		return true;
	}

	/**
	 * Сколько Dimensional Fragment (7079) платит этот игрок за вход на ярус Rift.
	 * @param type ярус 1 (Recruit) … 6 (Hero)
	 * @return 0 — платить не надо: «малый мир» ({@code SmallWorldRift}) пускает фантомов без фрагментов
	 */
	public static int riftFragments(Player player, int type)
	{
		if (GeneralConfig.SMALL_WORLD_RIFT && PhantomManager.getInstance().isPhantom(player))
		{
			return 0;
		}
		return switch (type)
		{
			case 1 -> GeneralConfig.RIFT_ENTER_COST_RECRUIT;
			case 2 -> GeneralConfig.RIFT_ENTER_COST_SOLDIER;
			case 3 -> GeneralConfig.RIFT_ENTER_COST_OFFICER;
			case 4 -> GeneralConfig.RIFT_ENTER_COST_CAPTAIN;
			case 5 -> GeneralConfig.RIFT_ENTER_COST_COMMANDER;
			case 6 -> GeneralConfig.RIFT_ENTER_COST_HERO;
			default -> 0;
		};
	}

	/** Телепорт в зал ожидания Rift. */
	public static void riftWaitingRoom(Player player)
	{
		DimensionalRiftManager.getInstance().teleportToWaitingRoom(player);
	}

	/** Стоит ли игрок в зале ожидания Rift (там Mobius и проверяет перед входом). */
	public static boolean inRiftWaitingRoom(Player player)
	{
		return DimensionalRiftManager.getInstance().checkIfInPeaceZone(player.getX(), player.getY(), player.getZ());
	}

	/**
	 * Вход пати лидера в Rift. Все условия {@code DimensionalRiftManager.start} проверяются здесь: при отказе он показывает окно NPC,
	 * а NPC у охотника нет ({@code npc = null} — NPE).
	 * @return пати внутри Rift
	 */
	public static boolean riftEnter(Player leader, int type)
	{
		final Party party = leader.getParty();
		if ((party == null) || (party.getLeaderObjectId() != leader.getObjectId()) || party.isInDimensionalRift() || (party.getMemberCount() < GeneralConfig.RIFT_MIN_PARTY_SIZE) || !DimensionalRiftManager.getInstance().isAllowedEnter((byte) type))
		{
			return false;
		}
		for (Player member : party.getMembers())
		{
			if (!inRiftWaitingRoom(member))
			{
				return false;
			}
			final int need = riftFragments(member, type);
			final Item fragments = need == 0 ? null : member.getInventory().getItemByItemId(7079);
			if ((need > 0) && ((fragments == null) || (fragments.getCount() < need)))
			{
				return false;
			}
		}
		DimensionalRiftManager.getInstance().start(leader, (byte) type, null);
		return party.isInDimensionalRift();
	}

	/** Всю пати игрока — из комнат Rift в зал ожидания, как у стража выхода; комната освобождается. */
	public static void riftExit(Player player)
	{
		if (inRift(player))
		{
			player.getParty().getDimensionalRift().manualExitRift(player.getParty().getLeader(), null);
		}
	}

	/** Пати игрока внутри Rift. */
	public static boolean inRift(Player player)
	{
		return player.isInParty() && player.getParty().isInDimensionalRift();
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
	 * Продаёт ли GM-шоп вещь из списка ({@link HunterShopPrices}): флаги территорий и варды — только с
	 * {@code GmShopAllowTerritoryFlags} ({@link org.l2jmobius.gameserver.managers.GmShopTerritoryPolicy}); свитки заточки —
	 * по видам из {@code GmShopEnchantScrolls.ini} ({@link org.l2jmobius.gameserver.managers.GmShopEnchantPolicy}, патч 0415).
	 */
	static boolean gmShopSells(int listId, int itemId)
	{
		return (!org.l2jmobius.gameserver.managers.GmShopTerritoryPolicy.catalog(listId) || org.l2jmobius.gameserver.managers.GmShopTerritoryPolicy.allows(itemId)) && org.l2jmobius.gameserver.managers.GmShopEnchantPolicy.allows(itemId);
	}

	/**
	 * Опыт меняется ({@link PhantomPact}).
	 * @return сколько было и сколько станет
	 */
	static long[] expChange(org.l2jmobius.gameserver.mechanics.events.holders.IBaseEvent event)
	{
		final var change = (org.l2jmobius.gameserver.mechanics.events.holders.actor.playable.OnPlayableExpChanged) event;
		return new long[]
		{
			change.getOldExp(),
			change.getNewExp()
		};
	}

	/** Умеет ли хроника менять адену пешки и строку базы одной транзакцией ({@link PhantomPot}). */
	static boolean purseReady()
	{
		return PhantomTownSchema.enabled();
	}

	static boolean purse(Player player, long delta, PhantomPot.Entry entry)
	{
		return PhantomTownLedger.purse(player, delta, entry::write);
	}

	/** Кастует во вред: удар или дебафф. Лечение и бафы нападением не считаются. */
	static boolean castsHarm(Creature creature)
	{
		final Skill skill = creature.isCastingNow() ? creature.getLastSkillCast() : null;
		return (skill != null) && (skill.hasNegativeEffect() || skill.isDebuff());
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
		return PhantomBoardHerald.open();
	}

	/** В руках вард территории или боевой флаг: с ними телепорта нет ни у свитка, ни у стража. */
	public static boolean holdsFlag(Player player)
	{
		return player.isCombatFlagEquipped();
	}
}
