// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.ShortcutType;
import org.l2jmobius.gameserver.entity.actor.holders.player.Shortcuts;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.data.holders.TimedHuntingZoneHolder;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.instancezone.Instance;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.NoSummonFriendZone;
import org.l2jmobius.gameserver.entity.zone.type.ResidenceZone;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding;
import org.l2jmobius.gameserver.managers.PunishmentManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentAffect;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.ExPledgeCount;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListUpdate;
import org.l2jmobius.gameserver.util.LocationUtil;

/** Изолированный пилот вызова обычного персонажа той же учётной записи в Essence 542. */
public final class AccountCompanions
{
	private static final Logger LOGGER = Logger.getLogger(AccountCompanions.class.getName());
	private static final boolean ENABLED = "true".equalsIgnoreCase(System.getenv("L2HUB_ACCOUNT_COMPANION_PILOT"));
	private static final int FOLLOW_DISTANCE = 180;
	private static final int ASSIST_DISTANCE = 900;
	private static final int SAVE_ATTEMPTS = 2;
	private static final String ELIGIBLE = """
		SELECT x,y,z,heading FROM characters c
		WHERE c.charId=? AND c.account_name=? AND c.deletetime=0 AND c.accesslevel=0 AND c.online=0 AND c.curHp>0 AND c.transform_id=0 AND COALESCE(c.reputation,0)>=0
		AND NOT EXISTS (SELECT 1 FROM character_offline_trade t WHERE t.charId=c.charId)
		AND NOT EXISTS (SELECT 1 FROM character_offline_trade_items t WHERE t.charId=c.charId)
		AND NOT EXISTS (SELECT 1 FROM character_offline_play p WHERE p.charId=c.charId)
		""";
	private static final String STORED_CHARACTER = """
		SELECT x,y,z,heading,classid,exp,sp,curHp,curMp,curCp,online,lastAccess,reputation,expBeforeDeath,deaths,level,clanid,power_grade,subpledge,clan_join_expiry_time
		FROM characters WHERE charId=? AND account_name=?
		""";
	private static final String STORED_ITEMS = """
		SELECT object_id,item_id,count,enchant_level,loc,loc_data FROM items
		WHERE owner_id=? AND loc IN ('INVENTORY','PAPERDOLL')
		""";

	// Хуки нативного сохранения вызываются под монитором Player и не берут монитор сервиса.
	private static final Map<Integer, Entry> ACTORS = new ConcurrentHashMap<>();
	private static ScheduledFuture<?> _cleanup;
	private static boolean _teleportsRegistered;
	private static boolean _stopping;

	private record ItemState(int itemId, long count, int enchant, String location, int slot)
	{
	}

	private record SavedState(int playerClass, long experience, long sp, double hp, double mp, double cp,
		int reputation, long experienceBeforeDeath, int deaths, int level, int clanId, int powerGrade, int pledgeType,
		long clanJoinExpiryTime, Map<Integer, ItemState> items)
	{
		static SavedState read(Player player)
		{
			final Map<Integer, ItemState> items = new HashMap<>();
			player.getInventory().getItems().forEach(item ->
			{
				final ItemLocation location = item.getItemLocation();
				if ((location == ItemLocation.INVENTORY) || (location == ItemLocation.PAPERDOLL))
				{
					items.put(item.getObjectId(), new ItemState(item.getId(), item.getCount(), item.getEnchantLevel(), location.name(), item.getLocationSlot()));
				}
			});
			return new SavedState(player.getPlayerClass().getId(), player.getStat().getBaseExp(), player.getStat().getBaseSp(),
				player.getCurrentHp(), player.getCurrentMp(), player.getCurrentCp(), player.getReputation(),
				player.getExpBeforeDeath(), player.getTotalDeaths(), player.getStat().getBaseLevel(), player.getClanId(), player.getPowerGrade(),
				player.getPledgeType(), player.getClanJoinExpiryTime(), items);
		}
	}

	private static final class Entry
	{
		final Player owner;
		final GameClient client;
		final Player actor;
		final Location original;
		final String originalInstanceOrigin;
		final String originalInstanceRestore;
		final AccountCompanionReservation.SummonLease lease;
		final AtomicLong baseSaves = new AtomicLong();
		final AtomicBoolean ownerTeleported = new AtomicBoolean();
		Party party;
		volatile boolean activated;
		boolean terminationAttempted;
		boolean closeConfirmed = true;
		boolean terminated;
		List<Item> itemsToClear = List.of();
		volatile boolean died;
		volatile boolean closing;
		volatile boolean waitingForZone;
		volatile int timedZoneId;
		Location followDestination;
		Location templeAscentDestination;
		final AtomicBoolean attackedWhileWaiting = new AtomicBoolean();
		long retryAt;

		Entry(Player owner, GameClient client, Player actor, Location original, AccountCompanionReservation.SummonLease lease)
		{
			this.owner = owner;
			this.client = client;
			this.actor = actor;
			this.original = original;
			originalInstanceOrigin = actor.getVariables().getString(PlayerVariables.INSTANCE_ORIGIN, null);
			originalInstanceRestore = actor.getVariables().getString(PlayerVariables.INSTANCE_RESTORE, null);
			this.lease = lease;
		}
	}

	private AccountCompanions()
	{
	}

	public static boolean isEnabled()
	{
		return ENABLED;
	}

	public static boolean isActiveActor(Player player)
	{
		final Entry entry = player == null ? null : ACTORS.get(player.getObjectId());
		return (entry != null) && (entry.actor == player);
	}

	/** Время особой зоны принадлежит лидеру; состояние вызова не записывается в персонажа. */
	public static int timedZoneId(Player actor)
	{
		final Entry entry = ACTORS.get(actor.getObjectId());
		return (entry != null) && (entry.actor == actor) && entry.activated ? entry.timedZoneId : actor.getVariables().getInt(PlayerVariables.LAST_HUNTING_ZONE_ID, 0);
	}

	static Player timedZoneOwner(Player actor, int zoneId)
	{
		final Entry entry = ACTORS.get(actor.getObjectId());
		if ((entry == null) || (entry.actor != actor) || !active(entry) || (zoneId == 0) || (entry.timedZoneId != zoneId)
			|| (entry.owner.getParty() != entry.party) || (actor.getParty() != entry.party))
		{
			return null;
		}
		final TimedHuntingZoneHolder zone = PhantomCompat.activeTimedZone(entry.owner);
		return (zone != null) && !PhantomCompat.soloTimedZone(zone) && (zone.getZoneId() == zoneId) ? entry.owner : null;
	}

	static Party joinSummoned(Player owner, Player actor, Party expectedParty, PartyDistributionType distribution)
	{
		if (PhantomCompat.partyForRecruitment(owner) != expectedParty)
		{
			return null;
		}
		final Party party = expectedParty == null ? new Party(owner, distribution) : expectedParty;
		if (party.tryAddPartyMember(actor, owner) && (owner.getParty() == party) && (actor.getParty() == party)
			&& party.containsPlayer(owner) && party.containsPlayer(actor))
		{
			return party;
		}
		if (actor.getParty() == party)
		{
			actor.leaveParty();
		}
		if (expectedParty == null)
		{
			party.discardProvisionalParty(owner);
		}
		return null;
	}

	public static Player active(Player owner)
	{
		return owned(owner).stream().filter(AccountCompanions::active).map(entry -> entry.actor).findFirst().orElse(null);
	}

	/** Список персонажей доступен только подтверждённой сессии своего аккаунта. */
	static String menu(Player owner, String bypass)
	{
		final GameClient client = owner.getClient();
		if (!ENABLED || !authenticated(owner, client))
		{
			return "";
		}
		final StringBuilder html = new StringBuilder("<br><font color=LEVEL>").append(text("Мои персонажи", "My characters")).append("</font><br1>");
		html.append(text("Основные умения: включи автоиспользование на панели каждого персонажа перед выходом из него.", "Enable core skills on each character's shortcut bar before logging out.")).append("<br1>");
		try (Connection con = DatabaseFactory.getConnection(); var query = con.prepareStatement("SELECT charId,char_name,level,clanid FROM characters WHERE account_name=? AND charId<>? AND deletetime=0 ORDER BY char_name"))
		{
			query.setString(1, client.getAccountName());
			query.setInt(2, owner.getObjectId());
			try (var rows = query.executeQuery())
			{
				while (rows.next())
				{
					final int id = rows.getInt("charId");
					final Entry entry = ACTORS.get(id);
					final boolean summoned = (entry != null) && (entry.owner == owner);
					final int clanId = summoned ? entry.actor.getClanId() : rows.getInt("clanid");
					final String name = rows.getString("char_name").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
					html.append(name).append(" (").append(rows.getInt("level")).append(") ");
					html.append("<button value=\"").append(PhantomText.tr(summoned ? "Отпустить" : "Позвать"))
						.append("\" action=\"").append(bypass).append(summoned ? " account-recall " : " account-summon ").append(id)
						.append("\" width=90 height=21 back=\"").append(PhantomCompat.BUTTON_BACK).append("\" fore=\"").append(PhantomCompat.BUTTON_FORE).append("\">");
					if (clanId != 0)
					{
						html.append(" <font color=LEVEL>").append(clanId == owner.getClanId() ? text("В твоём клане", "In your clan") : text("В другом клане", "In another clan")).append("</font>");
					}
					else if (summoned && active(entry) && (owner.getClan() != null))
					{
						html.append("<button value=\"").append(text("В клан", "Join clan")).append("\" action=\"").append(bypass).append(" account-clan ").append(id)
							.append("\" width=90 height=21 back=\"").append(PhantomCompat.BUTTON_BACK).append("\" fore=\"").append(PhantomCompat.BUTTON_FORE).append("\">");
					}
					html.append("<br1>");
				}
			}
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Не удалось прочитать список персонажей аккаунта.", e);
			html.append(text("Список недоступен.", "Character list unavailable.")).append("<br1>");
		}
		return html.toString();
	}

	private static boolean active(Entry entry)
	{
		return entry.activated && !entry.closing && (World.getPlayer(entry.actor.getObjectId()) == entry.actor);
	}

	private static List<Entry> owned(Player owner)
	{
		return ACTORS.values().stream().filter(entry -> entry.owner == owner).sorted(Comparator.comparingInt(entry -> entry.actor.getObjectId())).toList();
	}

	/** Сохранённые включённые ячейки панели персонажа, в порядке панели. Автоохота игрока не запускается. */
	static Set<Integer> selectedSkills(Player actor)
	{
		final List<Integer> positions = actor.getVariables().getIntegerList(PlayerVariables.AUTO_USE_SHORTCUTS);
		final Set<Integer> selected = new LinkedHashSet<>();
		actor.getAllShortcuts().stream().filter(shortcut -> (shortcut.getType() == ShortcutType.SKILL) && (shortcut.getCharacterType() == 1))
			.sorted(Comparator.comparingInt(shortcut -> shortcut.getSlot() + (shortcut.getPage() * Shortcuts.MAX_SHORTCUTS_PER_BAR)))
			.filter(shortcut -> positions.contains(shortcut.getSlot() + (shortcut.getPage() * Shortcuts.MAX_SHORTCUTS_PER_BAR)))
			.map(shortcut -> PhantomCompat.professionSkillId(actor, shortcut.getId())).filter(id -> actor.getKnownSkill(id) != null).forEach(selected::add);
		return selected;
	}

	public static Location originalLocation(Player actor)
	{
		final Entry entry = ACTORS.get(actor.getObjectId());
		if ((entry == null) || (entry.actor != actor))
		{
			return null;
		}
		final Location location = entry.original;
		return new Location(location.getX(), location.getY(), location.getZ(), location.getHeading());
	}

	public static void baseStored(Player actor)
	{
		final Entry entry = ACTORS.get(actor.getObjectId());
		if ((entry != null) && (entry.actor == actor))
		{
			entry.baseSaves.incrementAndGet();
		}
	}

	/** Штатная смерть целиком обработана; отзыв произойдёт в очередном тике без автоматического воскрешения. */
	public static void actorDied(Player actor)
	{
		final Entry entry = ACTORS.get(actor.getObjectId());
		if ((entry != null) && (entry.actor == actor))
		{
			entry.died = true;
			if (authenticated(entry.owner, entry.client))
			{
				entry.owner.sendMessage(text("Вызванный персонаж аккаунта погиб. Он будет отозван; применяются штатные последствия смерти.", "Your account companion has died and will be recalled. Normal death penalties apply."));
			}
		}
	}

	public static synchronized String summon(Player owner, int objectId)
	{
		if (!ENABLED || _stopping)
		{
			return text("Пилот персонажей аккаунта выключен.", "The account companion pilot is disabled.");
		}
		final GameClient client = owner.getClient();
		if (!authenticated(owner, client) || !canSummonHere(owner) || (objectId <= 0) || (objectId == owner.getObjectId()))
		{
			return ineligible();
		}
		final String account = client.getAccountName();
		if (ACTORS.values().stream().anyMatch(entry -> account.equalsIgnoreCase(entry.actor.getAccountName()) && (entry.owner != owner)))
		{
			return text("Аккаунт уже используется другой сессией напарников.", "This account is already used by another companion session.");
		}
		final Party ownerParty = PhantomCompat.partyForRecruitment(owner);
		if ((ownerParty != null) && !ownerParty.isLeader(owner))
		{
			return text("Вызвать персонажа аккаунта может только лидер пати.", "Only the party leader can summon an account companion.");
		}
		if (PhantomCompat.availablePartySlots(owner) == 0)
		{
			return full();
		}
		final AccountCompanionReservation.SummonLease lease = AccountCompanionReservation.trySummon(objectId);
		if (lease == null)
		{
			return ineligible();
		}
		Entry entry = null;
		try
		{
			final Location original = eligibleLocation(account, objectId);
			if ((original == null) || restrictedOrigin(original) || (World.findObject(objectId) != null) || (World.getPet(objectId) != null) || denied(account, objectId))
			{
				return ineligible();
			}
			final Player actor = Player.loadAccountCompanion(objectId);
			if (actor == null)
			{
				return ineligible();
			}
			entry = new Entry(owner, client, actor, original, lease);
			ACTORS.put(objectId, entry);
			ensureCleanup();
			if (!account.equalsIgnoreCase(actor.getAccountName()) || actor.isGM() || actor.isAlikeDead() || actor.isJailed()
				|| actor.isPrisoner() || actor.isInStoreMode() || actor.isOfflinePlay() || actor.isAutoPlaying() || actor.isTransformed()
				|| actor.hasSummon() || actor.isCursedWeaponEquipped() || (actor.getReputation() < 0) || (actor.getPvpFlag() != 0)
				|| (actor.getDeleteTimer() != 0) || (actor.getClient() != null) || !authenticated(owner, client) || !canSummonHere(owner))
			{
				return rollback(entry, ineligible());
			}
			if (!loadedInventoryMatches(actor) || !actor.prepareAccountCompanion() || actor.hasSummon() || actor.isAlikeDead())
			{
				return rollback(entry, unavailable());
			}
			actor.setLastLocation();
			actor.setOnlineStatus(true, false);
			actor.setHeading(owner.getHeading());
			final Location position = formationPosition(owner, ownerParty == null ? 0 : ownerParty.getMembers().size() - 1);
			actor.spawnMe(position.getX(), position.getY(), position.getZ());
			if ((World.getPlayer(objectId) != actor) || !authenticated(owner, client) || !canSummonHere(owner) || !safeWorld(actor))
			{
				return rollback(entry, ineligible());
			}
			entry.party = joinSummoned(owner, actor, ownerParty, PartyDistributionType.FINDERS_KEEPERS);
			if (entry.party == null)
			{
				return rollback(entry, full());
			}
			actor.setEnteredWorld();
			if (!actor.activateAccountCompanion())
			{
				return rollback(entry, unavailable());
			}
			entry.activated = true;
			bindClanMember(actor);
			final Entry activatedEntry = entry;
			actor.addListener(new ConsumerEventListener(actor, EventType.ON_CREATURE_DAMAGE_RECEIVED, (OnCreatureDamageReceived event) ->
			{
				if (activatedEntry.waitingForZone && (event.getDamage() > 0) && (event.getAttacker() != actor))
				{
					activatedEntry.attackedWhileWaiting.set(true);
				}
			}, activatedEntry));
			actor.setRunning();
			actor.broadcastUserInfo();
			LOGGER.info("C1.2: вызван персонаж " + objectId + ", владелец " + owner.getObjectId() + ".");
			return null;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "C1.2: ошибка вызова персонажа " + objectId + ".", e);
			return entry != null ? rollback(entry, unavailable()) : unavailable();
		}
		finally
		{
			if (entry == null)
			{
				lease.release();
			}
		}
	}

	public static synchronized String recall(Player owner)
	{
		return recall(owner, 0);
	}

	/** Приглашение своего вызванного персонажа в клан через штатную механику. */
	public static synchronized String joinClan(Player owner, int objectId)
	{
		final Entry entry = ACTORS.get(objectId);
		if (!ENABLED || _stopping || (entry == null) || (entry.owner != owner) || !authenticated(owner, entry.client) || !active(entry)
			|| entry.died || entry.actor.isAlikeDead() || (entry.party == null) || (owner.getParty() != entry.party) || (entry.actor.getParty() != entry.party)
			|| !entry.party.containsPlayer(owner) || !entry.party.containsPlayer(entry.actor))
		{
			return ineligible();
		}
		final Clan clan = owner.getClan();
		if (clan == null)
		{
			return PhantomText.tr("Сначала вступи в клан.");
		}
		synchronized (clan)
		{
			if (owner.getClan() != clan)
			{
				return PhantomText.tr("Клан изменился. Открой меню заново.");
			}
			final String error = PersonalCompanionClans.enroll(owner, entry.actor, false);
			if (error != null)
			{
				return error;
			}
			for (int attempt = 0; attempt < SAVE_ATTEMPTS; attempt++)
			{
				final var member = clan.getClanMember(objectId);
				if ((entry.actor.getClan() != clan) || (member == null) || (member.getPlayer() != entry.actor))
				{
					return PhantomText.tr("Клан изменился. Открой меню заново.");
				}
				if (attempt > 0)
				{
					entry.actor.storeMe();
				}
				if (savedClanMembership(entry.actor, clan.getId()))
				{
					owner.sendMessage(entry.actor.getName() + text(" принят в клан. Членство сохраняется после отзыва.", " joined the clan. Membership is retained after dismissal."));
					return null;
				}
			}
			return text("Персонаж принят в клан, но запись членства не подтверждена.", "The character joined the clan, but saving the membership could not be confirmed.");
		}
	}

	private static boolean savedClanMembership(Player actor, int clanId)
	{
		try (Connection con = DatabaseFactory.getConnection(); var query = con.prepareStatement("SELECT clanid,power_grade,subpledge,clan_join_expiry_time FROM characters WHERE charId=? AND account_name=?"))
		{
			query.setInt(1, actor.getObjectId());
			query.setString(2, actor.getAccountName());
			try (var row = query.executeQuery())
			{
				return row.next() && (row.getInt("clanid") == clanId) && (actor.getClanId() == clanId) && (row.getInt("power_grade") == actor.getPowerGrade())
					&& (row.getInt("subpledge") == actor.getPledgeType()) && (row.getLong("clan_join_expiry_time") == actor.getClanJoinExpiryTime());
			}
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Не подтверждено сохранение клана персонажа аккаунта " + actor.getObjectId(), e);
			return false;
		}
	}

	/** Восстановление связи ClanMember с вошедшим в мир персонажем без клиента. */
	private static void bindClanMember(Player actor)
	{
		final Clan clan = actor.getClan();
		if (clan == null)
		{
			return;
		}
		synchronized (clan)
		{
			final var member = clan.getClanMember(actor.getObjectId());
			if (member == null)
			{
				actor.setClan(null);
				return;
			}
			member.setPlayer(actor);
			clan.broadcastToOtherOnlineMembers(new PledgeShowMemberListUpdate(actor), actor);
			clan.broadcastToOnlineMembers(new ExPledgeCount(clan));
		}
	}

	public static synchronized String recall(Player owner, int objectId)
	{
		final List<Entry> entries = owned(owner).stream().filter(entry -> ((objectId == 0) || (entry.actor.getObjectId() == objectId)) && authenticated(owner, entry.client)).toList();
		if (entries.isEmpty())
		{
			return text("У тебя нет вызванного персонажа аккаунта.", "You have no summoned account companion.");
		}
		String error = null;
		for (Entry entry : entries)
		{
			if (!close(entry))
			{
				error = closeError(entry);
			}
		}
		return error;
	}

	private static String rollback(Entry entry, String error)
	{
		return close(entry) ? error : closeError(entry);
	}

	private static boolean close(Entry entry)
	{
		entry.closing = true;
		entry.retryAt = System.currentTimeMillis() + 3000;
		final Player actor = entry.actor;
		if (!entry.terminationAttempted)
		{
			entry.terminationAttempted = true;
			SavedState expected = null;
			final boolean published = present(actor);
			try
			{
				actor.freezeAccountCompanion();
				stopControl(actor);
				// Отзыв возвращает персонажа в исходную точку сохранения, а не в инстанс хозяина при следующем входе.
				actor.setInstance(null);
				restoreInstanceVariable(actor, PlayerVariables.INSTANCE_ORIGIN, entry.originalInstanceOrigin);
				restoreInstanceVariable(actor, PlayerVariables.INSTANCE_RESTORE, entry.originalInstanceRestore);
				if (actor.isInParty())
				{
					actor.leaveParty();
				}
				if (entry.activated && published)
				{
					// Не пересохраняем уже удалённый инвентарь. Обе попытки идут под тем же резервом.
					actor.setHeading(entry.original.getHeading());
					expected = saveBeforeRemoval(entry);
					entry.closeConfirmed = expected != null;
				}
				else if (entry.activated)
				{
					entry.closeConfirmed = false;
				}
			}
			catch (Exception e)
			{
				entry.closeConfirmed = false;
				LOGGER.log(Level.WARNING, "Не подтверждена остановка или запись персонажа аккаунта " + actor.getObjectId() + ".", e);
			}
			final long removedAt = System.currentTimeMillis();
			entry.itemsToClear = ownedItems(actor);
			try
			{
				if (present(actor) && !actor.deleteMe())
				{
					entry.closeConfirmed = false;
				}
			}
			catch (Exception e)
			{
				entry.closeConfirmed = false;
				LOGGER.log(Level.WARNING, "Штатное удаление персонажа аккаунта не завершилось: " + actor.getObjectId(), e);
			}
			finally
			{
				// При сбое сверки или БД не оставляем неуязвимого персонажа и не держим резерв бесконечно.
				try
				{
					if (!discardActor(actor, entry.itemsToClear, published))
					{
						entry.closeConfirmed = false;
					}
				}
				catch (Exception e)
				{
					entry.closeConfirmed = false;
					LOGGER.log(Level.WARNING, "Не подтверждена очистка персонажа аккаунта " + actor.getObjectId() + ".", e);
				}
				finally
				{
					actor.releaseAccountCompanion();
				}
			}
			if (entry.closeConfirmed && entry.activated)
			{
				try
				{
					entry.closeConfirmed = (expected != null) && confirmed(entry, expected, removedAt);
				}
				catch (SQLException e)
				{
					entry.closeConfirmed = false;
					LOGGER.log(Level.WARNING, "Не подтверждена запись после удаления персонажа аккаунта " + actor.getObjectId() + ".", e);
				}
			}
			entry.activated = false;
		}
		else if (present(actor) || hasWorldItems(actor, entry.itemsToClear))
		{
			// Повторяется лишь очистка мира. Запись старой сессии уже закрыта.
			discardActor(actor, entry.itemsToClear, false);
		}
		if (hasWorldItems(actor, entry.itemsToClear) || !entry.lease.release())
		{
			return false;
		}
		ACTORS.remove(actor.getObjectId(), entry);
		entry.terminated = true;
		if (!entry.closeConfirmed)
		{
			LOGGER.warning("Персонаж аккаунта " + actor.getObjectId() + " удалён из мира, резерв освобождён, последнее сохранение не подтверждено.");
		}
		return entry.closeConfirmed;
	}

	private static SavedState saveBeforeRemoval(Entry entry)
	{
		for (int attempt = 0; attempt < SAVE_ATTEMPTS; attempt++)
		{
			try
			{
				final long stamp = entry.baseSaves.get();
				final SavedState expected = SavedState.read(entry.actor);
				if (entry.actor.storeAccountCompanion() && (entry.baseSaves.get() != stamp) && confirmed(entry, expected, 0))
				{
					return expected;
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "Ошибка сохранения персонажа аккаунта " + entry.actor.getObjectId() + ".", e);
			}
		}
		return null;
	}

	private static void stopControl(Player actor)
	{
		actor.abortAttack();
		actor.abortCast();
		actor.stopMove(null);
		actor.setTarget(null);
		if (actor.hasAI())
		{
			actor.getAI().setIntentionIdle();
			actor.getAI().stopAITask();
		}
		actor.stopAllTasks();
		actor.getStatus().stopHpMpRegeneration();
	}

	private static void restoreInstanceVariable(Player actor, String key, String original)
	{
		if (original == null)
		{
			actor.getVariables().remove(key);
		}
		else
		{
			actor.getVariables().set(key, original);
		}
	}

	private static boolean present(Player actor)
	{
		return (World.getPlayer(actor.getObjectId()) == actor) || (World.findObject(actor.getObjectId()) == actor);
	}

	private static List<Item> ownedItems(Player actor)
	{
		final List<Item> objects = new ArrayList<>();
		try
		{
			for (var container : List.of(actor.getInventory(), actor.getWarehouse(), actor.getFreight()))
			{
				objects.addAll(container.getItems());
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "Не удалось прочитать все контейнеры персонажа аккаунта " + actor.getObjectId() + ".", e);
		}
		return objects;
	}

	private static boolean discardActor(Player actor, List<Item> items, boolean published)
	{
		boolean clean = true;
		try
		{
			stopControl(actor);
			actor.getEffectList().stopAllEffectsWithoutExclusions(false, false);
			if (actor.isInParty())
			{
				actor.leaveParty();
			}
		}
		catch (Exception e)
		{
			clean = false;
			LOGGER.log(Level.WARNING, "Ошибка остановки задач персонажа аккаунта " + actor.getObjectId() + ".", e);
		}
		// Удаляем только объекты именно этого экземпляра, оставшиеся после ошибки native deleteMe или отмены до входа.
		for (Item item : items)
		{
			try
			{
				if ((item.getOwnerId() == actor.getObjectId()) && (World.findObject(item.getObjectId()) == item))
				{
					try
					{
						item.stopAllTasks();
					}
					finally
					{
						if ((item.getOwnerId() == actor.getObjectId()) && (World.findObject(item.getObjectId()) == item))
						{
							World.removeObject(item);
						}
					}
				}
			}
			catch (Exception e)
			{
				clean = false;
				LOGGER.log(Level.WARNING, "Не удалось очистить предмет вызванного персонажа " + item.getObjectId() + ".", e);
			}
		}
		try
		{
			if (present(actor))
			{
				actor.setOnlineStatus(false, published);
				actor.setTeleporting(false);
				actor.decayMe();
			}
			else if (actor.isOnline())
			{
				actor.setOnlineStatus(false, false);
			}
		}
		catch (Exception e)
		{
			clean = false;
			LOGGER.log(Level.WARNING, "Ошибка удаления из мира персонажа аккаунта " + actor.getObjectId() + ".", e);
		}
		finally
		{
			try
			{
				if (present(actor))
				{
					actor.setTeleporting(false);
					World.removeObject(actor);
				}
			}
			catch (Exception e)
			{
				clean = false;
				LOGGER.log(Level.WARNING, "Не удалось завершить удаление персонажа аккаунта " + actor.getObjectId() + ".", e);
			}
			finally
			{
				actor.setInvul(false);
			}
		}
		return clean && !present(actor);
	}

	private static boolean hasWorldItems(Player actor, List<Item> items)
	{
		return items.stream().anyMatch(item -> (item.getOwnerId() == actor.getObjectId()) && (World.findObject(item.getObjectId()) == item));
	}

	private static boolean confirmed(Entry entry, SavedState expected, long removedAt) throws SQLException
	{
		final int id = entry.actor.getObjectId();
		final Location origin = entry.original;
		try (Connection con = DatabaseFactory.getConnection(); var query = con.prepareStatement(STORED_CHARACTER))
		{
			query.setInt(1, id);
			query.setString(2, entry.actor.getAccountName());
			try (var row = query.executeQuery())
			{
				if (!row.next() || (row.getInt("x") != origin.getX()) || (row.getInt("y") != origin.getY()) || (row.getInt("z") != origin.getZ())
					|| (row.getInt("heading") != origin.getHeading()) || (row.getInt("classid") != expected.playerClass()) || (row.getLong("exp") != expected.experience())
					|| (row.getLong("sp") != expected.sp()) || (Math.abs(row.getDouble("curHp") - expected.hp()) >= 1)
					|| (Math.abs(row.getDouble("curMp") - expected.mp()) >= 1) || (Math.abs(row.getDouble("curCp") - expected.cp()) >= 1)
					|| (row.getInt("reputation") != expected.reputation()) || (row.getLong("expBeforeDeath") != expected.experienceBeforeDeath())
					|| (row.getInt("deaths") != expected.deaths()) || (row.getInt("level") != expected.level())
					|| (row.getInt("clanid") != expected.clanId()) || (row.getInt("power_grade") != expected.powerGrade()) || (row.getInt("subpledge") != expected.pledgeType())
					|| (row.getLong("clan_join_expiry_time") != expected.clanJoinExpiryTime())
					|| (row.getInt("online") != 0) || (row.getLong("lastAccess") < removedAt))
				{
					return false;
				}
			}
			return storedItems(con, id).equals(expected.items());
		}
	}

	private static boolean loadedInventoryMatches(Player player) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection())
		{
			return storedItems(con, player.getObjectId()).equals(SavedState.read(player).items());
		}
	}

	private static Map<Integer, ItemState> storedItems(Connection con, int id) throws SQLException
	{
		final Map<Integer, ItemState> items = new HashMap<>();
		try (var itemQuery = con.prepareStatement(STORED_ITEMS))
		{
			itemQuery.setInt(1, id);
			try (var row = itemQuery.executeQuery())
			{
				while (row.next())
				{
					items.put(row.getInt("object_id"), new ItemState(row.getInt("item_id"), row.getLong("count"), row.getInt("enchant_level"),
						row.getString("loc"), row.getInt("loc_data")));
				}
			}
		}
		return items;
	}

	private static Location eligibleLocation(String account, int id) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection(); var query = con.prepareStatement(ELIGIBLE))
		{
			// Пилот сохраняет бафы и откаты транзакционно; старая нетранзакционная схема не подходит.
			try (var tables = con.prepareStatement("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('character_skills_save','character_item_reuse_save') AND engine='InnoDB'");
				var row = tables.executeQuery())
			{
				if (!row.next() || (row.getInt(1) != 2))
				{
					LOGGER.warning("Для вызова персонажа аккаунта таблицы сохранённых эффектов и откатов должны поддерживать транзакции.");
					return null;
				}
			}
			query.setInt(1, id);
			query.setString(2, account);
			try (var row = query.executeQuery())
			{
				return row.next() ? new Location(row.getInt("x"), row.getInt("y"), row.getInt("z"), row.getInt("heading")) : null;
			}
		}
	}

	private static boolean denied(String account, int id)
	{
		final PunishmentManager punishments = PunishmentManager.getInstance();
		for (PunishmentType type : new PunishmentType[] { PunishmentType.BAN, PunishmentType.JAIL, PunishmentType.PARTY_BAN })
		{
			if (punishments.hasPunishment(account, PunishmentAffect.ACCOUNT, type) || punishments.hasPunishment(id, PunishmentAffect.CHARACTER, type))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean authenticated(Player owner, GameClient client)
	{
		return (client != null) && !client.isDetached() && (client.getPlayer() == owner) && (owner.getClient() == client)
			&& (client.getAccountName() != null) && client.getAccountName().equalsIgnoreCase(owner.getAccountName())
			&& !client.getAccountName().equalsIgnoreCase(PhantomsConfig.PHANTOM_ACCOUNT) && owner.isOnline() && owner.hasEnteredWorld()
			&& (World.getPlayer(owner.getObjectId()) == owner);
	}

	private static boolean restrictedOrigin(Location location)
	{
		return ZoneManager.getInstance().getZones(location).stream().anyMatch(zone -> (zone instanceof NoSummonFriendZone) || (zone instanceof ResidenceZone));
	}

	private static boolean canSummonHere(Player owner)
	{
		return !owner.isInCombat() && safeWorld(owner);
	}

	private static boolean safeWorld(Player player)
	{
		return eligibleState(player) && !player.isTeleporting() && (player.getInstanceId() == 0)
			&& !player.isInsideZone(ZoneId.TIMED_HUNTING) && !player.isInTimedHuntingZone()
			&& !restrictedTravel(player);
	}

	private static boolean restrictedTravel(Player player)
	{
		return restrictedTravel(player, false);
	}

	private static boolean restrictedTravel(Player player, boolean admitted)
	{
		return (!admitted && player.isInsideZone(ZoneId.NO_SUMMON_FRIEND)) || player.isInsideZone(ZoneId.CASTLE)
			|| player.isInsideZone(ZoneId.CLAN_HALL) || player.isInsideZone(ZoneId.FORT)
			|| (!admitted && (player.getInstanceId() == 0) && restrictedOrigin(player.getLocation()));
	}

	private static boolean eligibleState(Player player)
	{
		final TimedHuntingZoneHolder zone = PhantomCompat.activeTimedZone(player);
		final boolean sharedCombatZone = (zone != null) && !PhantomCompat.soloTimedZone(zone) && zone.isPvpZone();
		return !player.isAlikeDead() && (player.getReputation() >= 0) && (player.getPvpFlag() == 0)
			&& !player.isInStoreMode() && !player.isOfflinePlay() && !player.isChangingClass()
			&& !player.isInOlympiadMode() && !player.isOnEvent() && !player.isInDuel() && !player.inObserverMode()
			&& !player.isJailed() && !player.isPrisoner() && (!player.isInsideZone(ZoneId.PVP) || sharedCombatZone) && !player.isInsideZone(ZoneId.SIEGE)
			&& !player.isMounted() && !player.isInBoat() && !player.isInAirShip() && !player.isInTraingCamp();
	}

	/** Нативная помощь в PvE: держаться рядом и атаковать монстра или босса, с которым сражается владелец. */
	private static void assist(Entry entry)
	{
		final Player owner = entry.owner;
		final Player actor = entry.actor;
		AccountCompanionFollowTrail.remember(owner);
		final double distance = actor.calculateDistance3D(owner);
		final long now = System.currentTimeMillis();
		final PhantomTemplate.Role role = ProfessionCompanionCatalog.accountRole(actor);
		final Set<Integer> selected = selectedSkills(actor);
		final boolean regroup = CompanionRegroup.active(actor);
		if (regroup && (actor.isAttackingNow() || (actor.getAI().getIntention() == Intention.ATTACK) ||
			((actor.getTarget() instanceof Monster) && (actor.isCastingNow() || (actor.getAI().getIntention() == Intention.CAST)))))
		{
			actor.abortAttack();
			actor.abortCast();
			actor.setTarget(null);
			actor.getAI().setIntentionIdle();
		}
		if (actor.isCastingNow() || (actor.getAI().getIntention() == Intention.CAST))
		{
			// Лечение и баф доводятся до конца, атаку за пределами поводка прекращаем.
			if ((distance <= ASSIST_DISTANCE) || !(actor.getTarget() instanceof Monster))
			{
				return;
			}
			actor.abortCast();
			actor.getAI().setIntentionIdle();
		}
		Monster enemy = null;
		if (!regroup && (distance <= ASSIST_DISTANCE) && !actor.isInsideZone(ZoneId.PEACE) && !owner.isInsideZone(ZoneId.PEACE))
		{
			final Monster danger = PersonalTank.professionEnemy(actor);
			if ((role == PhantomTemplate.Role.TANK) && (owner.getTarget() instanceof Monster boss) && boss.isRaid() && !boss.isRaidMinion() && commandedCombat(entry, boss))
			{
				enemy = boss;
			}
			else if ((danger != null) && commandedCombat(entry, danger))
			{
				enemy = danger;
			}
			else if ((owner.getTarget() instanceof Monster target) && commandedCombat(entry, target))
			{
				enemy = target;
			}
			else if ((actor.getTarget() instanceof Monster target) && commandedCombat(entry, target))
			{
				enemy = target;
			}
			else
			{
				// Атака в ответ: рядом с группой помогаем против уже напавшего на союзника монстра.
				for (Monster threat : World.getVisibleObjectsInRange(actor, Monster.class, ASSIST_DISTANCE))
				{
					if (commandedCombat(entry, threat) && ((enemy == null) || (actor.calculateDistance3D(threat) < actor.calculateDistance3D(enemy))))
					{
						enemy = threat;
					}
				}
			}
		}
		final boolean support = (role == PhantomTemplate.Role.HEALER) || (role == PhantomTemplate.Role.BUFFER);
		if (regroup)
		{
			if (support && PhantomSupport.healAway(actor, role, 50, now))
			{
				return;
			}
		}
		else if (!actor.isInsideZone(ZoneId.PEACE))
		{
			// Лечение ближайших союзников не зависит от цели и расстояния до лидера.
			if (((distance <= ASSIST_DISTANCE) && ((role == PhantomTemplate.Role.TANK) || (actor.getPlayerClass().getId() == 100)) && PhantomTactics.professionTaunt(actor, now))
				|| ((support || (distance <= ASSIST_DISTANCE)) && PhantomSupport.accountRecovery(actor, role, now))
				|| ((distance <= ASSIST_DISTANCE) && (enemy == null) && PhantomSupport.accountBuffs(actor, selected, now)))
			{
				return;
			}
		}
		if (enemy != null)
		{
			entry.templeAscentDestination = null;
			if (PhantomSupport.situationalCombatBuff(actor, enemy, now) || ((!support || PhantomSupport.canAssistAttack(actor)) && attackSkill(actor, enemy, selected, now)))
			{
				return;
			}
			if ((actor.getAI().getIntention() != Intention.ATTACK) || (actor.getTarget() != enemy))
			{
				entry.followDestination = null;
				actor.setTarget(enemy);
				actor.setRunning();
				actor.getAI().setIntentionAttack(enemy);
			}
			return;
		}
		if (actor.getAI().getIntention() == Intention.ATTACK)
		{
			actor.abortAttack();
			actor.abortCast();
			actor.setTarget(null);
			actor.getAI().setIntentionIdle();
		}
		final Location slot = formationPosition(owner, formationIndex(entry));
		final Location destination = followPosition(entry, slot);
		final int settledRange = entry.templeAscentDestination == null ? 55 : 12;
		if (regroup && (actor.calculateDistance3D(slot) <= settledRange))
		{
			CompanionRegroup.settled(actor, owner, slot);
		}
		if (actor.calculateDistance3D(destination) > settledRange)
		{
			if (!actor.isMoving() || (entry.followDestination == null) || (LocationUtil.calculateDistance(destination, entry.followDestination, true, false) > 80))
			{
				if (owner.isRunning() || (distance > 300))
				{
					actor.setRunning();
				}
				else
				{
					actor.setWalking();
				}
				actor.getAI().setIntentionMoveTo(destination);
				entry.followDestination = destination;
			}
		}
		else if (entry.followDestination != null)
		{
			actor.getAI().setIntentionIdle();
			actor.stopMove(null);
			entry.followDestination = null;
		}
	}

	private static boolean commandedCombat(Entry entry, Monster target)
	{
		final Player owner = entry.owner;
		final Player actor = entry.actor;
		if (target.isAlikeDead() || target.isFakePlayer() || target.isInsideZone(ZoneId.PVP) || target.isInsideZone(ZoneId.SIEGE) || target.isInsideZone(ZoneId.PEACE)
			|| (target.getInstanceId() != actor.getInstanceId()) || (actor.calculateDistance3D(target) > ASSIST_DISTANCE)
			|| (owner.calculateDistance3D(target) > ASSIST_DISTANCE) || !target.isAutoAttackable(actor))
		{
			return false;
		}
		final var victim = PhantomHunterOutfit.victimOf(target);
		return (((victim instanceof Player ally) && entry.party.containsPlayer(ally) && PhantomCompanionManager.fighting(target))
			|| (owner.isAttackingNow() && (owner.getTarget() == target))
			|| ((owner.getAI().getIntention() == Intention.ATTACK) && (PhantomCompat.attackTarget(owner) == target))
			|| ((owner.getAI().getIntention() == Intention.CAST) && (owner.getAI().getCastTarget() == target))
			|| owner.getSkillCasters().stream().anyMatch(caster -> (caster.getTarget() == target) && (caster.getSkill().hasNegativeEffect() || caster.getSkill().isDebuff())))
			&& GeoEngine.getInstance().canSeeTarget(actor, target);
	}

	private static Location followPosition(Entry entry, Location slot)
	{
		final Player owner = entry.owner;
		final Player actor = entry.actor;
		final Instance instance = actor.getInstanceWorld();
		// На поверхности клиент ещё может считать игрока пловцом, хотя активная водная зона уже позади.
		boolean ownerSwimming = false;
		if (PhantomCompat.professionSwims(owner))
		{
			for (var zone : ZoneManager.getInstance().getZones(owner.getLocation()))
			{
				if ((zone instanceof WaterZone) && zone.isEnabled(owner.getInstanceId()))
				{
					ownerSwimming = true;
					break;
				}
			}
		}
		final boolean enteringWater = ownerSwimming && !PhantomCompat.professionSwims(actor);
		if ((instance != null) && (instance.getTemplateId() == 2008) && (owner.getInstanceWorld() == instance) && (enteringWater || ((owner.getZ() - actor.getZ()) > 300)))
		{
			// В Храме Воды путь напрямую к следующему этажу упирается в перекрытие, пока персонаж не вошёл в воду.
			final Location previous = entry.templeAscentDestination;
			if (actor.isMoving() && (previous != null) && (previous.getZ() <= owner.getZ()) && (actor.calculateDistance3D(previous) > 12))
			{
				return previous;
			}
			final Location ascent = templeAscent(actor, owner);
			if (ascent != null)
			{
				entry.templeAscentDestination = ascent;
				return ascent;
			}
		}
		entry.templeAscentDestination = null;
		return ownerSwimming ? PhantomCompat.professionSwimmingSlot(actor, owner, slot) :
			PhantomCompat.professionSwims(actor) ? slot : AccountCompanionFollowTrail.destination(actor, owner, slot, entry.followDestination);
	}

	private static Location templeAscent(Player actor, Player owner)
	{
		final int actorZ = actor.getZ();
		final WaterZone water = ZoneManager.getInstance().getAllZones(WaterZone.class).stream()
			.filter(zone -> (zone.getName() != null) && zone.getName().startsWith("Water Temple ") && zone.isEnabled(actor.getInstanceId()))
			.filter(zone -> (actorZ >= zone.getZone().getLowZ()) && (actorZ <= zone.getZone().getHighZ()))
			.min(Comparator.comparingDouble(zone -> actor.calculateDistance2D(zone.getZone().getCenterPoint()))).orElse(null);
		if (water == null)
		{
			return null;
		}
		final Location center = water.getZone().getCenterPoint();
		final int x = actor.getX();
		final int y = actor.getY();
		final double distance = Math.hypot(center.getX() - x, center.getY() - y);
		if (PhantomCompat.professionSwims(actor))
		{
			// Штатный пловец не принимает перемещение с нулевым смещением XY. Поднимаемся короткими отрезками внутри бассейна.
			final int dx = distance > 80 ? (int) (80 * (center.getX() - x) / distance) : (x <= center.getX() ? 80 : -80);
			final int dy = distance > 80 ? (int) (80 * (center.getY() - y) / distance) : 0;
			return new Location(x + dx, y + dy, Math.min(owner.getZ(), actorZ + 500));
		}
		// Сначала заходим в бассейн на текущем этаже. Проверяем несколько точек по направлению к его центру.
		final GeoEngine geo = GeoEngine.getInstance();
		Location fallback = null;
		for (double step = Math.min(128, distance); step <= distance; step = Math.min(step + 64, distance))
		{
			final double fraction = distance == 0 ? 1 : step / distance;
			final int px = x + (int) ((center.getX() - x) * fraction);
			final int py = y + (int) ((center.getY() - y) * fraction);
			final int pz = geo.getHeight(px, py, actorZ);
			if (water.isInsideZone(px, py, pz) && (Math.abs(pz - actorZ) <= 150) && (step >= 64))
			{
				final Location candidate = new Location(px, py, pz);
				if (fallback == null)
				{
					fallback = candidate;
				}
				if (geo.canMoveToTarget(x, y, actorZ, px, py, pz, actor.getInstanceWorld()))
				{
					return candidate;
				}
			}
			if (step == distance)
			{
				break;
			}
		}
		if (fallback != null)
		{
			// Путь к воде может огибать колонну или стену. Нативный MOVE_TO до точки в воде пропускает поиск пути,
			// поэтому сначала идём к ближайшему узлу штатного поиска пути на суше.
			final var path = PathFinding.getInstance().findPath(x, y, actorZ, fallback.getX(), fallback.getY(), fallback.getZ(), actor.getInstanceWorld(), true);
			if (path != null)
			{
				for (var node : path)
				{
					final Location waypoint = new Location(node.getX(), node.getY(), node.getZ());
					if ((actor.calculateDistance3D(waypoint) > 12) && geo.canMoveToTarget(x, y, actorZ, waypoint.getX(), waypoint.getY(), waypoint.getZ(), actor.getInstanceWorld()))
					{
						return waypoint;
					}
				}
			}
		}
		return null;
	}

	private static int formationIndex(Entry entry)
	{
		return Math.max(0, entry.party.getMembers().indexOf(entry.actor) - 1);
	}

	/** Непересекающиеся места позади лидера, с поправкой на геодату и ширину прохода. */
	private static Location formationPosition(Player owner, int index)
	{
		final double behind = (owner.getHeading() * 2 * Math.PI / 65536) + Math.PI;
		final GeoEngine geo = GeoEngine.getInstance();
		WaterZone water = null;
		if (PhantomCompat.professionSwims(owner))
		{
			for (var zone : ZoneManager.getInstance().getZones(owner.getLocation()))
			{
				if ((zone instanceof WaterZone pool) && zone.isEnabled(owner.getInstanceId()))
				{
					water = pool;
					break;
				}
			}
		}
		final List<Location> assigned = new ArrayList<>();
		for (int member = 0; member <= index; member++)
		{
			final int side = (member % 2) == 0 ? 1 : -1;
			final int radius = 115 + (member / 2 * 45);
			final double angle = behind + side * Math.toRadians(40 + (member / 2 * 15));
			Location chosen = null;
			Location swimmingSlot = null;
			// Если место за спиной упирается в стену, подбираем другое место вдоль прохода.
			search:
			for (int length : new int[]{radius, radius / 2, radius + 70, radius + 140, radius + 210})
			{
				for (int offset : new int[]{0, 30, -30, 60, -60, 90, -90, 120, -120, 180})
				{
					final double direction = angle + Math.toRadians(offset);
					final int x = owner.getX() + (int) (Math.cos(direction) * length);
					final int y = owner.getY() + (int) (Math.sin(direction) * length);
					final int z = (water != null) || !geo.hasGeo(x, y) ? owner.getZ() : geo.getHeight(x, y, owner.getZ());
					final Location candidate = new Location(x, y, z, owner.getHeading());
					if (!PhantomCompat.timedZoneContainsSlot(owner, candidate))
					{
						continue;
					}
					boolean free = true;
					for (Location occupied : assigned)
					{
						if (LocationUtil.calculateDistance(candidate, occupied, true, false) < 70)
						{
							free = false;
							break;
						}
					}
					if (!free)
					{
						continue;
					}
					if ((water != null) && water.isInsideZone(x, y, z) && (swimmingSlot == null))
					{
						swimmingSlot = candidate;
					}
					if ((Math.abs(z - owner.getZ()) <= 150) && geo.canMoveToTarget(owner.getX(), owner.getY(), owner.getZ(), x, y, z, owner.getInstanceWorld()))
					{
						chosen = candidate;
						break search;
					}
				}
			}
			assigned.add(chosen != null ? chosen : swimmingSlot != null ? swimmingSlot : owner.getLocation());
		}
		return assigned.getLast();
	}

	private static boolean attackSkill(Player actor, Monster enemy, Set<Integer> selected, long now)
	{
		// Сначала короткие дебафы, затем включённые владельцем удары по порядку панели.
		final Set<Integer> skills = new LinkedHashSet<>();
		actor.getAllSkills().stream().filter(skill -> PhantomCompat.professionSituationalAttack(actor, skill))
			.sorted(Comparator.comparingInt(Skill::getId)).map(Skill::getId).forEach(skills::add);
		skills.addAll(selected);
		for (int id : skills)
		{
			final Skill skill = actor.getKnownSkill(id);
			if ((skill == null) || !PhantomCompat.professionAttackSkill(actor, skill) || !PhantomCompat.professionAttackReady(actor, skill, enemy))
			{
				continue;
			}
			final var previous = actor.getTarget();
			actor.setTarget(enemy);
			if (PhantomCompat.useMagic(actor, skill, false, true))
			{
				ProfessionDebuffs.started(actor, skill, enemy, now);
				return true;
			}
			actor.setTarget(previous);
		}
		return false;
	}

	private static void ensureCleanup()
	{
		if (!_teleportsRegistered)
		{
			PhantomCompat.registerProfessionTeleports(AccountCompanions.class, player ->
			{
				for (Entry entry : owned(player))
				{
					entry.ownerTeleported.set(true);
				}
			});
			_teleportsRegistered = true;
		}
		if (_cleanup == null)
		{
			_cleanup = ThreadPool.scheduleAtFixedRate(AccountCompanions::maintain, 1000, 1000);
		}
	}

	private static synchronized void maintain()
	{
		for (Entry entry : new ArrayList<>(ACTORS.values()))
		{
			try
			{
				maintainEntry(entry);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "Ошибка обслуживания персонажа аккаунта " + entry.actor.getObjectId() + ".", e);
				if (!entry.closing)
				{
					try
					{
						close(entry);
					}
					catch (Exception cleanupError)
					{
						LOGGER.log(Level.WARNING, "Ошибка завершения сессии персонажа аккаунта " + entry.actor.getObjectId() + ".", cleanupError);
					}
				}
			}
		}
		if (ACTORS.isEmpty() && (_cleanup != null))
		{
			_cleanup.cancel(false);
			_cleanup = null;
		}
	}

	private static void maintainEntry(Entry entry)
	{
		if (System.currentTimeMillis() < entry.retryAt)
		{
			return;
		}
		final Party party = entry.party;
		// В ожидании вне зоны не оставляем настоящего персонажа без защиты.
		final boolean dangerWaiting = entry.attackedWhileWaiting.get();
		if (dangerWaiting && !entry.closing && !entry.died && authenticated(entry.owner, entry.client))
		{
			entry.owner.sendMessage(text("Ожидающий персонаж аккаунта атакован и отзывается.", "Your waiting account companion is under attack and is being recalled."));
		}
		final Instance actorInstance = entry.actor.getInstanceWorld();
		final boolean timedAdmission = entry.timedZoneId != 0;
		final boolean admitted = timedAdmission || ((actorInstance != null) && actorInstance.isAllowed(entry.actor));
		if (entry.closing || dangerWaiting || (!entry.actor.isTeleporting() && (restrictedTravel(entry.actor, admitted) || ((actorInstance != null) && !admitted))) || !active(entry) || entry.died || !authenticated(entry.owner, entry.client)
			|| !eligibleState(entry.owner) || !eligibleState(entry.actor) || entry.actor.isAutoPlaying() || entry.actor.isTransformed() || (party == null)
			|| (entry.owner.getParty() != party) || (entry.actor.getParty() != party) || !party.containsPlayer(entry.owner) || !party.containsPlayer(entry.actor))
		{
			final boolean confirmed = close(entry);
			if (!confirmed && entry.terminated && authenticated(entry.owner, entry.client))
			{
				entry.owner.sendMessage(closeError(entry));
			}
		}
		else if (!entry.owner.isTeleporting() && !entry.actor.isTeleporting() && !syncTravel(entry))
		{
			assist(entry);
		}
	}

	/** Сопровождение уже вызванного персонажа использует правила допуска профессиональных напарников. */
	private static boolean syncTravel(Entry entry)
	{
		final Player owner = entry.owner;
		final Player actor = entry.actor;
		final Instance destinationInstance = owner.getInstanceWorld();
		final TimedHuntingZoneHolder zone = PhantomCompat.activeTimedZone(owner);
		final boolean sharedTimed = (zone != null) && !PhantomCompat.soloTimedZone(zone) && (owner.getTimedHuntingZoneRemainingTime(zone.getZoneId()) > 0)
			&& (actor.getLevel() >= zone.getMinLevel()) && (actor.getLevel() <= zone.getMaxLevel()) && (!zone.zonePremiumUserOnly() || owner.hasPremiumStatus());
		final int previousZone = entry.timedZoneId;
		if (sharedTimed)
		{
			entry.timedZoneId = zone.getZoneId();
		}
		final boolean admitted = sharedTimed || ((destinationInstance != null) && destinationInstance.isAllowed(owner) && destinationInstance.isAllowed(actor));
		if (restrictedTravel(owner, admitted) || ((zone != null) && !sharedTimed) || ((destinationInstance != null) && !admitted)
			|| !PhantomCompat.canFollowProfessionTravel(actor, owner))
		{
			entry.timedZoneId = previousZone;
			if (!entry.waitingForZone)
			{
				entry.waitingForZone = true;
				stopTravelAction(actor);
				owner.sendMessage(text("Персонаж аккаунта ждёт снаружи: вход в зону недоступен.", "The account companion is waiting outside: entry to the zone is unavailable."));
			}
			return true;
		}
		if (entry.attackedWhileWaiting.get())
		{
			return true;
		}
		entry.waitingForZone = false;
		final boolean teleported = entry.ownerTeleported.getAndSet(false);
		final double distance = actor.calculateDistance3D(owner);
		final boolean timedTransition = sharedTimed ? (previousZone != entry.timedZoneId) || (PhantomCompat.activeTimedZone(actor) != zone) : previousZone != 0;
		if (timedTransition || (actor.getInstanceWorld() != destinationInstance) || (teleported && (distance > FOLLOW_DISTANCE))
			|| ((destinationInstance == null) && (distance > PhantomPartyConfig.PHANTOM_CATCH_UP_RANGE)))
		{
			final Location destination = PhantomCompat.timedZoneSlot(owner, formationPosition(owner, formationIndex(entry)));
			if (owner.isTeleporting() || restrictedTravel(owner, admitted)
				|| (!admitted && (destinationInstance == null) && restrictedOrigin(destination))
				|| !PhantomCompat.canFollowProfessionTravel(actor, owner) || (owner.getInstanceWorld() != destinationInstance))
			{
				entry.timedZoneId = previousZone;
				return true;
			}
			stopTravelAction(actor);
			entry.followDestination = null;
			entry.templeAscentDestination = null;
			final Location entrance = (!sharedTimed && (destinationInstance != null) && (actor.getInstanceWorld() != destinationInstance)) ? destinationInstance.getEnterLocation() : null;
			actor.teleToLocation(entrance == null ? destination : entrance, false, destinationInstance);
			if (!sharedTimed)
			{
				entry.timedZoneId = 0;
			}
			return true;
		}
		return false;
	}

	private static void stopTravelAction(Player actor)
	{
		actor.abortAttack();
		actor.abortCast();
		actor.stopMove(null);
		actor.setTarget(null);
		actor.getAI().setIntentionIdle();
	}

	public static synchronized void shutdown()
	{
		_stopping = true;
		for (Entry entry : new ArrayList<>(ACTORS.values()))
		{
			try
			{
				if (!close(entry))
				{
					LOGGER.warning("При остановке не подтверждено сохранение персонажа аккаунта " + entry.actor.getObjectId() + ".");
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "Ошибка завершения сессии персонажа аккаунта при остановке " + entry.actor.getObjectId() + ".", e);
			}
		}
	}

	private static String text(String russian, String english)
	{
		return "en".equals(L2HubWorldConfig.LANGUAGE) ? english : russian;
	}

	private static String ineligible()
	{
		return text("Этот персонаж сейчас недоступен для вызова.", "This character is unavailable to summon.");
	}

	private static String full()
	{
		return text("В пати нет свободного места для персонажа аккаунта.", "The party has no free slot for the account companion.");
	}

	private static String unavailable()
	{
		return text("Операция с персонажем аккаунта не подтверждена.", "The account companion operation could not be confirmed.");
	}

	private static String closeError(Entry entry)
	{
		return entry.terminated ? text("Персонаж аккаунта отозван, но последнее сохранение не подтверждено.",
			"The account companion has been recalled, but its final save could not be confirmed.") : unavailable();
	}
}
