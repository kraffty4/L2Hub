package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.request.PartyRequest;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.PunishmentManager;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentAffect;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentType;
import org.l2jmobius.gameserver.network.GameClient;

/** Изолированный пилот вызова обычного персонажа той же учётной записи в Essence 542. */
public final class AccountCompanions
{
	private static final Logger LOGGER = Logger.getLogger(AccountCompanions.class.getName());
	private static final boolean ENABLED = "true".equalsIgnoreCase(System.getenv("L2HUB_ACCOUNT_COMPANION_PILOT"));
	private static final String ELIGIBLE = """
		SELECT x,y,z,heading FROM characters c
		WHERE c.charId=? AND c.account_name=? AND c.deletetime=0 AND c.accesslevel=0 AND c.online=0 AND c.curHp>0 AND c.transform_id=0
		AND NOT EXISTS (SELECT 1 FROM character_offline_trade t WHERE t.charId=c.charId)
		AND NOT EXISTS (SELECT 1 FROM character_offline_trade_items t WHERE t.charId=c.charId)
		AND NOT EXISTS (SELECT 1 FROM character_offline_play p WHERE p.charId=c.charId)
		""";
	private static final String STORED_CHARACTER = """
		SELECT x,y,z,heading,classid,exp,sp,curHp,curMp,curCp,online,lastAccess
		FROM characters WHERE charId=? AND account_name=?
		""";
	private static final String STORED_ITEMS = """
		SELECT object_id,item_id,count,enchant_level,loc,loc_data FROM items
		WHERE owner_id=? AND loc IN ('INVENTORY','PAPERDOLL')
		""";

	// Хуки нативного сохранения вызываются под монитором Player и не берут монитор сервиса.
	private static final Map<Integer, Entry> ACTORS = new ConcurrentHashMap<>();
	private static final Map<Integer, Entry> OWNERS = new ConcurrentHashMap<>();
	private static ScheduledFuture<?> _cleanup;
	private static boolean _stopping;

	private record ItemState(int itemId, long count, int enchant, String location, int slot)
	{
	}

	private record SavedState(int playerClass, long experience, long sp, double hp, double mp, double cp, Map<Integer, ItemState> items)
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
				player.getCurrentHp(), player.getCurrentMp(), player.getCurrentCp(), items);
		}
	}

	private static final class Entry
	{
		final Player owner;
		final GameClient client;
		final Player actor;
		final Location original;
		final AccountCompanionReservation.SummonLease lease;
		final AtomicLong baseSaves = new AtomicLong();
		Party party;
		boolean published;
		volatile boolean closing;
		SavedState saved;
		long removedAt;
		long retryAt;

		Entry(Player owner, GameClient client, Player actor, Location original, AccountCompanionReservation.SummonLease lease)
		{
			this.owner = owner;
			this.client = client;
			this.actor = actor;
			this.original = original;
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

	public static int partyQuota()
	{
		return ENABLED ? PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER : 0;
	}

	public static boolean isActiveActor(Player player)
	{
		final Entry entry = player == null ? null : ACTORS.get(player.getObjectId());
		return (entry != null) && (entry.actor == player);
	}

	/** Вызывается под монитором состава пати. Читает только конкурентные карты. */
	public static boolean usesPartyQuota(Player player)
	{
		return isActiveActor(player) || PhantomManager.getInstance().isTemplateCompanion(player);
	}

	static String partyQuotaMessage()
	{
		return text("Достигнут лимит напарников на всю пати.", "The party companion limit has been reached.");
	}

	static Party joinSummoned(Player owner, Player actor, Party expectedParty, PartyDistributionType distribution)
	{
		if (owner.getParty() != expectedParty)
		{
			return null;
		}
		final Party party = expectedParty == null ? new Party(owner, distribution) : expectedParty;
		final PartyRequest request = new PartyRequest(owner, actor, party);
		try
		{
			return request.send() && request.answer(true) ? party : null;
		}
		finally
		{
			request.onTimeout();
		}
	}

	public static Player active(Player owner)
	{
		final Entry entry = OWNERS.get(owner.getObjectId());
		return (entry != null) && (entry.owner == owner) && !entry.closing && (World.getPlayer(entry.actor.getObjectId()) == entry.actor) ? entry.actor : null;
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
		if (OWNERS.values().stream().anyMatch(entry -> account.equalsIgnoreCase(entry.actor.getAccountName())))
		{
			return text("Персонаж этого аккаунта уже вызван.", "A companion from this account is already summoned.");
		}
		final Party ownerParty = owner.getParty();
		if ((ownerParty != null) && !ownerParty.isLeader(owner))
		{
			return text("Вызвать персонажа аккаунта может только лидер пати.", "Only the party leader can summon an account companion.");
		}
		if (PhantomCompat.availablePartySlots(owner) == 0)
		{
			return full();
		}
		if ((ownerParty != null) && !ownerParty.hasCompanionQuota())
		{
			return partyQuotaMessage();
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
			if ((original == null) || (World.findObject(objectId) != null) || denied(account, objectId))
			{
				return ineligible();
			}
			final Player actor = Player.load(objectId);
			if (actor == null)
			{
				return ineligible();
			}
			if (!account.equalsIgnoreCase(actor.getAccountName()) || actor.isGM() || actor.isAlikeDead() || actor.isJailed()
				|| actor.isPrisoner() || actor.isInStoreMode() || actor.isOfflinePlay() || actor.isAutoPlaying() || actor.isTransformed()
				|| (actor.getDeleteTimer() != 0) || (actor.getClient() != null) || !authenticated(owner, client) || !canSummonHere(owner))
			{
				discardUnpublished(actor);
				return ineligible();
			}
			actor.setLastLocation();
			entry = new Entry(owner, client, actor, original, lease);
			OWNERS.put(owner.getObjectId(), entry);
			ACTORS.put(objectId, entry);
			ensureCleanup();
			actor.setOnlineStatus(true, false);
			actor.spawnMe(owner.getX(), owner.getY(), owner.getZ());
			entry.published = present(actor);
			if ((World.getPlayer(objectId) != actor) || !authenticated(owner, client))
			{
				return rollback(entry, ineligible());
			}
			entry.party = joinSummoned(owner, actor, ownerParty, PartyDistributionType.FINDERS_KEEPERS);
			if (entry.party == null)
			{
				return rollback(entry, full());
			}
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
		final Entry entry = OWNERS.get(owner.getObjectId());
		if ((entry == null) || (entry.owner != owner) || !authenticated(owner, entry.client))
		{
			return text("У тебя нет вызванного персонажа аккаунта.", "You have no summoned account companion.");
		}
		return close(entry) ? null : unavailable();
	}

	private static String rollback(Entry entry, String error)
	{
		return close(entry) ? error : unavailable();
	}

	private static boolean close(Entry entry)
	{
		entry.closing = true;
		entry.retryAt = System.currentTimeMillis() + 3000;
		final Player actor = entry.actor;
		try
		{
			if (present(actor))
			{
				actor.setInvul(true);
				actor.abortAttack();
				actor.abortCast();
				actor.stopMove(null);
				actor.stopAllTasks();
				actor.getStatus().stopHpMpRegeneration();
				if (actor.isInParty())
				{
					actor.leaveParty();
				}
				actor.setHeading(entry.original.getHeading());
				final long stamp = entry.baseSaves.get();
				final SavedState expected = SavedState.read(actor);
				actor.storeMe();
				if ((entry.baseSaves.get() == stamp) || !confirmed(entry, expected, 0))
				{
					return false;
				}
				entry.saved = expected;
				entry.removedAt = System.currentTimeMillis();
				actor.deleteMe();
			}
			else if (entry.saved == null)
			{
				if (entry.published)
				{
					// Объект исчез по другому пути. Неподтверждённое сохранение нельзя считать успешным отзывом.
					return false;
				}
				discardUnpublished(actor);
			}
			if ((World.findObject(actor.getObjectId()) != null) || ((entry.saved != null) && !confirmed(entry, entry.saved, entry.removedAt))
				|| !entry.lease.release())
			{
				return false;
			}
			ACTORS.remove(actor.getObjectId(), entry);
			OWNERS.remove(entry.owner.getObjectId(), entry);
			LOGGER.info("C1.2: освобождён персонаж " + actor.getObjectId() + ".");
			return true;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "C1.2: сохранение или отзыв персонажа " + actor.getObjectId() + " не подтверждены.", e);
			return false;
		}
	}

	private static boolean present(Player actor)
	{
		return (World.getPlayer(actor.getObjectId()) == actor) || (World.findObject(actor.getObjectId()) == actor);
	}

	private static void discardUnpublished(Player actor)
	{
		actor.setOnlineStatus(false, false);
		actor.stopAllTasks();
		actor.getStatus().stopHpMpRegeneration();
		// Player.load регистрирует вещи в World ещё до появления игрока. При отказе ничего не сохраняем.
		for (var container : List.of(actor.getInventory(), actor.getWarehouse(), actor.getFreight()))
		{
			for (var item : container.getItems())
			{
				item.stopAllTasks();
				if (World.findObject(item.getObjectId()) == item)
				{
					World.removeObject(item);
				}
			}
		}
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
					|| (row.getInt("online") != 0) || (row.getLong("lastAccess") < removedAt))
				{
					return false;
				}
			}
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
			return items.equals(expected.items());
		}
	}

	private static Location eligibleLocation(String account, int id) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection(); var query = con.prepareStatement(ELIGIBLE))
		{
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

	private static boolean canSummonHere(Player owner)
	{
		return !owner.isAlikeDead() && !owner.isInCombat() && !owner.isInStoreMode() && !owner.isOfflinePlay() && !owner.isAutoPlaying()
			&& !owner.isTeleporting() && !owner.isInOlympiadMode() && !owner.isOnEvent() && !owner.isInDuel() && !owner.inObserverMode()
			&& !owner.isJailed() && !owner.isPrisoner() && (owner.getInstanceId() == 0) && !owner.isInsideZone(ZoneId.TIMED_HUNTING);
	}

	private static void ensureCleanup()
	{
		if (_cleanup == null)
		{
			_cleanup = ThreadPool.scheduleAtFixedRate(AccountCompanions::maintain, 1000, 1000);
		}
	}

	private static synchronized void maintain()
	{
		for (Entry entry : new ArrayList<>(OWNERS.values()))
		{
			final Party party = entry.party;
			if ((System.currentTimeMillis() >= entry.retryAt) && (entry.closing || !authenticated(entry.owner, entry.client) || (party == null)
				|| (entry.owner.getParty() != party) || (entry.actor.getParty() != party) || !party.containsPlayer(entry.owner) || !party.containsPlayer(entry.actor)
				|| (entry.owner.getInstanceId() != entry.actor.getInstanceId())))
			{
				close(entry);
			}
		}
		if (OWNERS.isEmpty() && (_cleanup != null))
		{
			_cleanup.cancel(false);
			_cleanup = null;
		}
	}

	public static synchronized void shutdown()
	{
		_stopping = true;
		for (Entry entry : new ArrayList<>(OWNERS.values()))
		{
			if (!close(entry))
			{
				LOGGER.warning("C1.2: при остановке не подтверждено сохранение персонажа " + entry.actor.getObjectId() + ".");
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
}
