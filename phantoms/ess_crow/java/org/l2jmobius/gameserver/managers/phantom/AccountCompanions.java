package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.instancezone.Instance;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.NoSummonFriendZone;
import org.l2jmobius.gameserver.entity.zone.type.ResidenceZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.PunishmentManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentAffect;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentType;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.network.GameClient;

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
		SELECT x,y,z,heading,classid,exp,sp,curHp,curMp,curCp,online,lastAccess,reputation,expBeforeDeath,deaths,level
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
	private static boolean _teleportsRegistered;
	private static boolean _stopping;

	private record ItemState(int itemId, long count, int enchant, String location, int slot)
	{
	}

	private record SavedState(int playerClass, long experience, long sp, double hp, double mp, double cp,
		int reputation, long experienceBeforeDeath, int deaths, int level, Map<Integer, ItemState> items)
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
				player.getExpBeforeDeath(), player.getTotalDeaths(), player.getStat().getBaseLevel(), items);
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
		final Entry entry = OWNERS.get(owner.getObjectId());
		return (entry != null) && (entry.owner == owner) && entry.activated && !entry.closing && (World.getPlayer(entry.actor.getObjectId()) == entry.actor) ? entry.actor : null;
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
		if (OWNERS.values().stream().anyMatch(entry -> account.equalsIgnoreCase(entry.actor.getAccountName())))
		{
			return text("Персонаж этого аккаунта уже вызван.", "A companion from this account is already summoned.");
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
			OWNERS.put(owner.getObjectId(), entry);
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
			actor.spawnMe(owner.getX(), owner.getY(), owner.getZ());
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
		final Entry entry = OWNERS.get(owner.getObjectId());
		if ((entry == null) || (entry.owner != owner) || !authenticated(owner, entry.client))
		{
			return text("У тебя нет вызванного персонажа аккаунта.", "You have no summoned account companion.");
		}
		return close(entry) ? null : closeError(entry);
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
		OWNERS.remove(entry.owner.getObjectId(), entry);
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
		return player.isInsideZone(ZoneId.NO_SUMMON_FRIEND) || player.isInsideZone(ZoneId.CASTLE)
			|| player.isInsideZone(ZoneId.CLAN_HALL) || player.isInsideZone(ZoneId.FORT)
			|| ((player.getInstanceId() == 0) && restrictedOrigin(player.getLocation()));
	}

	private static boolean eligibleState(Player player)
	{
		return !player.isAlikeDead() && (player.getReputation() >= 0) && (player.getPvpFlag() == 0)
			&& !player.isInStoreMode() && !player.isOfflinePlay() && !player.isAutoPlaying() && !player.isChangingClass()
			&& !player.isInOlympiadMode() && !player.isOnEvent() && !player.isInDuel() && !player.inObserverMode()
			&& !player.isJailed() && !player.isPrisoner() && !player.isInsideZone(ZoneId.PVP) && !player.isInsideZone(ZoneId.SIEGE)
			&& !player.isMounted() && !player.isInBoat() && !player.isInAirShip() && !player.isInTraingCamp();
	}

	/** Нативная помощь в PvE: держаться рядом и атаковать только обычного монстра, которого атакует владелец. */
	private static void assist(Player owner, Player actor)
	{
		final double distance = actor.calculateDistance3D(owner);
		if ((distance <= ASSIST_DISTANCE) && !actor.isInsideZone(ZoneId.PEACE) && !owner.isInsideZone(ZoneId.PEACE)
			&& (owner.isAttackingNow() || (owner.getAI().getIntention() == Intention.ATTACK))
			&& (owner.getTarget() instanceof Monster target) && !target.isAlikeDead() && !target.isRaid() && !target.isRaidMinion()
			&& !target.isInsideZone(ZoneId.PVP) && !target.isInsideZone(ZoneId.SIEGE) && !target.isInsideZone(ZoneId.PEACE)
			&& (target.getInstanceId() == actor.getInstanceId()) && (actor.calculateDistance3D(target) <= ASSIST_DISTANCE)
			&& (owner.calculateDistance3D(target) <= ASSIST_DISTANCE) && target.isAutoAttackable(actor)
			&& GeoEngine.getInstance().canSeeTarget(actor, target))
		{
			if ((actor.getAI().getIntention() != Intention.ATTACK) || (actor.getTarget() != target))
			{
				actor.setTarget(target);
				actor.setRunning();
				actor.getAI().setIntentionAttack(target);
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
		if (distance > FOLLOW_DISTANCE)
		{
			if ((actor.getAI().getIntention() != Intention.FOLLOW) || (actor.getAI().getTarget() != owner))
			{
				actor.setRunning();
				actor.getAI().setIntentionFollow(owner);
			}
		}
		else if (actor.getAI().getIntention() == Intention.FOLLOW)
		{
			actor.getAI().setIntentionIdle();
			actor.stopMove(null);
		}
	}

	private static void ensureCleanup()
	{
		if (!_teleportsRegistered)
		{
			PhantomCompat.registerProfessionTeleports(AccountCompanions.class, player ->
			{
				final Entry entry = OWNERS.get(player.getObjectId());
				if ((entry != null) && (entry.owner == player))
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
		for (Entry entry : new ArrayList<>(OWNERS.values()))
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
		if (OWNERS.isEmpty() && (_cleanup != null))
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
		if (entry.closing || dangerWaiting || (!entry.actor.isTeleporting() && (restrictedTravel(entry.actor) || ((actorInstance != null) && !actorInstance.isAllowed(entry.actor)))) || (active(entry.owner) != entry.actor) || entry.died || !authenticated(entry.owner, entry.client)
			|| !eligibleState(entry.owner) || !eligibleState(entry.actor) || entry.actor.isTransformed() || (party == null)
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
			assist(entry.owner, entry.actor);
		}
	}

	/** Сопровождение уже вызванного персонажа использует правила допуска профессиональных напарников. */
	private static boolean syncTravel(Entry entry)
	{
		final Player owner = entry.owner;
		final Player actor = entry.actor;
		final Instance destinationInstance = owner.getInstanceWorld();
		if (restrictedTravel(owner) || ((destinationInstance != null) && !destinationInstance.isAllowed(actor))
			|| !PhantomCompat.canFollowProfessionTravel(actor, owner))
		{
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
		if ((actor.getInstanceWorld() != destinationInstance) || (teleported && (distance > FOLLOW_DISTANCE))
			|| ((destinationInstance == null) && (distance > PhantomPartyConfig.PHANTOM_CATCH_UP_RANGE)))
		{
			final Location destination = owner.getLocation();
			if ((owner.getInstanceWorld() != destinationInstance) || owner.isTeleporting() || restrictedTravel(owner)
				|| ((destinationInstance == null) && restrictedOrigin(destination))
				|| !PhantomCompat.canFollowProfessionTravel(actor, owner) || (owner.getInstanceWorld() != destinationInstance))
			{
				return true;
			}
			stopTravelAction(actor);
			final Location entrance = ((destinationInstance != null) && (actor.getInstanceWorld() != destinationInstance)) ? destinationInstance.getEnterLocation() : null;
			actor.teleToLocation(entrance == null ? destination : entrance, false, destinationInstance);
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
		for (Entry entry : new ArrayList<>(OWNERS.values()))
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
