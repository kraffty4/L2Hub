// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.actor.stat.PlayerStat;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.world.WorldDaily;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListUpdate;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * L2Hub: фантомы — настоящие персонажи игроков без клиента (напарники).<br>
 * Приём тот же, что у Mobius для офлайн-игроков после рестарта ({@code OfflinePlayTable.restoreOfflinePlayers}): {@link Player#load}, вход в мир через {@code spawnMe}, {@code setOfflinePlay(true)} и
 * {@code setOnlineStatus(true, true)}. Персонажи живут на аккаунте {@link PhantomsConfig#PHANTOM_ACCOUNT}; вход под ним закрыт баном в таблице accounts.<br>
 * Кто из фантомов в мире, хранится в глобальной переменной {@value #ACTIVE_VARIABLE}: после рестарта они поднимаются на своих местах.
 */
public class PhantomManager
{
	private static final Logger LOGGER = Logger.getLogger(PhantomManager.class.getName());

	private static final String ACTIVE_VARIABLE = "L2HubPhantomsActive";
	private static final String FIND_CHARACTER = "SELECT charId FROM characters WHERE char_name=? AND account_name=?";
	private static final String BAN_ACCOUNT = "INSERT INTO accounts (login, password, accessLevel) VALUES (?, ?, -1) ON DUPLICATE KEY UPDATE accessLevel = -1";

	/** Фантомы в мире: objectId → напарник. */
	/** Адена ветерана при рождении: столько × уровень² (40 × L² × 3 — запас живого такого уровня). */
	private static final long VETERAN_ADENA = 120;
	/** Опыт ветерана сверх стартового уровня: столько процентов уровня, от и до. */
	private static final int VETERAN_EXP_MIN = 20;
	private static final int VETERAN_EXP_MAX = 60;
	/** Тишина в летописи после рождения ветерана, мс. */
	private static final long QUIET_MS = 30_000;

	private final Map<Integer, PhantomTemplate> _phantoms = new ConcurrentHashMap<>();
	/** Отдельно от резерва. Ведём и до включения ключа, чтобы он работал на ходу. */
	private final Map<String, Integer> _hunterIds = new ConcurrentSkipListMap<>(String.CASE_INSENSITIVE_ORDER);
	/** Ветераны, что сейчас рождаются (в нижнем регистре): {@link #isSecret}. */
	private final Set<String> _quiet = ConcurrentHashMap.newKeySet();

	protected PhantomManager()
	{
	}

	/**
	 * Вызывается при старте сервера, когда мир уже загружен: закрывает вход под аккаунтом фантомов и поднимает тех, кто был в мире.
	 */
	public void onServerStart()
	{
		PhantomCompat.checkTownSchema();
		// Живой мир (L2HubWorld.ini, docs/WORLD.md) — не зависит от фантомов: поручения дня и прочее. Его сбой не должен остановить фантомов.
		try
		{
			WorldDaily.getInstance().start();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": WorldDaily did not start.", e);
		}

		// Счётчик онлайна нужен и без фантомов: живые и городская толпа.
		PhantomOnline.start();
		PhantomRestartHint.start();

		// Часы мира идут и без фантомов: включат их снова — время работы сервера не сойдёт за простой.
		final PhantomWorldClock.Start start = PhantomWorldTime.getInstance().start();
		if (!PhantomsConfig.PHANTOMS_ENABLED)
		{
			LOGGER.info(getClass().getSimpleName() + ": Disabled.");
			return;
		}

		PhantomData.getInstance();
		// Новый ли это мир — видно только сейчас, пока в базе нет ни одного персонажа.
		PhantomOutcast.getInstance().start();
		PhantomClanCrests.refreshOnStartup();
		PhantomOfflineWorld.getInstance().start(start);
		if (PhantomsConfig.PHANTOM_BAN_ACCOUNT_LOGIN)
		{
			banLogin();
		}

		if (PhantomsConfig.PHANTOM_RESTORE_ON_STARTUP)
		{
			restore();
		}

		// Этап 5: охотники живут сами, по режиму из PhantomHunters.ini.
		PhantomHunterManager.getInstance().start();
		PhantomChatFlow.getInstance().start();
		PhantomWelcome.getInstance().start();
		PhantomSiege.getInstance().start();
		PhantomWarContacts.start();
		PhantomFarWhisper.getInstance().start();
		PhantomMentors.getInstance().start();
		PhantomGestures.getInstance().start();
	}

	/** Хозяин вышел, а персонаж остался в мире. У пешки клиента нет никогда, и {@code isInOfflineMode} отвечает о ней «да»: живую пешку так принимали за пустую лавку. */
	public static boolean ownerAway(Player player)
	{
		return player.isInOfflineMode() && !getInstance().isPhantom(player);
	}

	/**
	 * @param player игрок
	 * @return {@code true}, если это фантом в мире
	 */
	public boolean isPhantom(Player player)
	{
		return (player != null) && (_phantoms.containsKey(player.getObjectId()) || PhantomGuests.is(player));
	}

	/**
	 * Персонаж фантомов по аккаунту. В отличие от {@link #isPhantom} верно и во время выгрузки: {@link #despawn} убирает пешку из списка до сохранения,
	 * а событие об убитом мобе приходит с задержкой — тому, что пишется живому игроку, нужна эта проверка.
	 * @param player игрок
	 * @return {@code true}, если живого за ним не бывает
	 */
	public static boolean isPhantomAccount(Player player)
	{
		return (player != null) && PhantomsConfig.PHANTOM_ACCOUNT.equalsIgnoreCase(player.getAccountNamePlayer());
	}

	/**
	 * Секретный персонаж модуля — Танатос (docs/PHANTOMS.md, раздел 4.45): о нём не пишут ни летопись, ни окна. По имени, а не по {@link #isPhantom}:
	 * уровни и профессию он получает при сборке, ещё до входа в мир. Так же — ветеран при рождении (раздел 4.52): его уровни и профессии до стартового — не новость.
	 * @param player игрок
	 * @return это он
	 */
	public boolean isSecret(Player player)
	{
		if ((player != null) && (_quiet.contains(player.getName().toLowerCase()) || PhantomTrial.novice(player.getName())))
		{
			return true;
		}
		final PhantomTemplate reaper = player == null ? null : PhantomData.getInstance().getReaper();
		return (reaper != null) && reaper.getName().equalsIgnoreCase(player.getName());
	}

	/** @return ник секретного персонажа: для списков, где под рукой только имя */
	static boolean isSecret(String name)
	{
		final PhantomTemplate reaper = PhantomData.getInstance().getReaper();
		return (reaper != null) && reaper.getName().equalsIgnoreCase(name);
	}

	/**
	 * @param template напарник
	 * @return его фантом в мире или {@code null}
	 */
	public Player getPhantom(PhantomTemplate template)
	{
		final Player guest = PhantomGuests.player(template);
		if (guest != null)
		{
			return guest;
		}
		if (PhantomHuntersConfig.HUNTER_TICK_BUDGET && template.isHunter())
		{
			// World.getPlayer(String) перебирает имена, а для ещё не созданной пешки идёт в базу.
			final Integer id = _hunterIds.get(template.getName());
			final Player hunter = id == null ? null : World.getPlayer(id.intValue());
			return isPhantom(hunter) && template.getName().equalsIgnoreCase(hunter.getName()) ? hunter : null;
		}
		final Player player = World.getPlayer(template.getName());
		return isPhantom(player) ? player : null;
	}

	/**
	 * Ставит напарника в точку: создаёт персонажа при первом вызове, подтягивает до уровня (профа, скиллы, шмот грейда) и вводит в мир. Если он уже в мире — пересобирает и переставляет.
	 * @param template напарник
	 * @param location куда поставить
	 * @param requestedLevel уровень
	 * @return фантом или {@code null}, если не вышло (причина — в логе)
	 */
	public synchronized Player spawn(PhantomTemplate template, Location location, int requestedLevel)
	{
		return spawn(template, location, requestedLevel, null);
	}

	synchronized Player spawn(PhantomTemplate template, Location location, int requestedLevel, Player professionOwner)
	{
		final int level = Math.max(1, Math.min(requestedLevel, PlayerConfig.PLAYER_MAXIMUM_LEVEL - 1));
		Player phantom = getPhantom(template);
		if (phantom != null)
		{
			PhantomOutfit.build(phantom, template, template.getProfession() == null ? level : Math.max(level, phantom.getLevel()));
			if (professionOwner != null)
			{
				PhantomCompat.prepareProfessionSummon(phantom, professionOwner);
			}
			PhantomCompat.store(phantom);
			phantom.setHeading(location.getHeading());
			if (professionOwner != null)
			{
				PhantomCompat.teleportProfessionSummon(phantom, professionOwner, location);
			}
			else
			{
				phantom.teleToLocation(location, false);
			}
			phantom.broadcastUserInfo();
			setActive(template.getName(), true);
			return phantom;
		}

		if (World.getPlayer(template.getName()) != null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": " + template.getName() + " is online as a real player, phantom not spawned.");
			return null;
		}

		phantom = loadOrCreate(template);
		if (phantom == null)
		{
			return null;
		}

		phantom.setOnlineStatus(true, false);
		PhantomOutfit.build(phantom, template, template.getProfession() == null ? level : Math.max(level, phantom.getLevel()));
		if (professionOwner != null)
		{
			PhantomCompat.prepareProfessionSummon(phantom, professionOwner);
		}
		PhantomCompat.store(phantom);
		enterWorld(phantom, template, location);
		setActive(template.getName(), true);
		return phantom;
	}

	/**
	 * Подтянуть напарника в мире до уровня на месте, без телепорта (владелец получил уровень): профа, скиллы, шмот грейда.
	 * @param template напарник
	 * @param requestedLevel уровень
	 * @return {@code true}, если пересобран
	 */
	public synchronized boolean relevel(PhantomTemplate template, int requestedLevel)
	{
		final Player phantom = getPhantom(template);
		if ((phantom == null) || phantom.isDead())
		{
			return false;
		}

		PhantomOutfit.build(phantom, template, Math.max(1, Math.min(requestedLevel, PlayerConfig.PLAYER_MAXIMUM_LEVEL - 1)));
		PhantomCompat.store(phantom);
		phantom.broadcastUserInfo();
		return true;
	}

	/**
	 * Убирает напарника из мира. Персонаж остаётся в базе со своим уровнем и скиллами.
	 * @param template напарник
	 * @return {@code true}, если он был в мире
	 */
	public synchronized boolean despawn(PhantomTemplate template)
	{
		if (PhantomGuests.named(template.getName()))
		{
			return false;
		}
		setActive(template.getName(), false);
		final Player phantom = getPhantom(template);
		if (phantom == null)
		{
			return false;
		}

		// Сорванное сохранение ещё не дописано: последняя попытка, пока сумка в памяти.
		PhantomTownStop.recover(phantom);
		_phantoms.remove(phantom.getObjectId());
		_hunterIds.remove(phantom.getName(), phantom.getObjectId());
		if (phantom.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(phantom);
		}
		Disconnection.of(phantom).storeAndDelete();
		LOGGER.info(getClass().getSimpleName() + ": Despawned " + template.getName() + ".");
		return true;
	}

	/**
	 * Охотник входит на сохранённое место, после смерти — в город. Новый начинает в стартовой деревне своей расы.
	 * @param template охотник
	 * @return фантом или {@code null}, если не вышло (причина — в логе)
	 */
	public synchronized Player spawnHunter(PhantomTemplate template)
	{
		Player phantom = getPhantom(template);
		if (phantom != null)
		{
			return phantom;
		}

		if (World.getPlayer(template.getName()) != null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": " + template.getName() + " is online as a real player, hunter not spawned.");
			return null;
		}

		final boolean existed = findCharId(template.getName()) > 0;
		phantom = loadOrCreate(template);
		if (phantom == null)
		{
			return null;
		}

		phantom.setOnlineStatus(true, false);
		// Стартовый уровень — только новому (раздел 4.52), возраст мира — и тому, кто уже есть (раздел 4.90). Только вверх.
		final int from = phantom.getLevel();
		// Новичок на освободившееся место (жизненный цикл, раздел 4.151) — с 1-го, без старта ветерана и возраста мира.
		final boolean newcomer = PhantomLifecycle.getInstance().newcomer(template.getName()) || PhantomOutcast.child(template);
		final int aged = newcomer ? 0 : PhantomWorldAge.levelFor(phantom, template);
		// Старожилы выключены (HunterVeterans, раздел 4.52) — новый приходит с 1-го, как все; кто уже в базе, тот и так не меняется.
		final int start = Math.max((existed || newcomer || !org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_VETERANS) ? 0 : template.getStartLevel(), aged);
		if (start > Math.max(1, from))
		{
			veteran(phantom, template, start);
			if (aged > from)
			{
				PhantomWorldAge.risen(phantom, from);
			}
		}
		PhantomWorldAge.mark(phantom);
		final Location location;
		if (existed && ((phantom.getX() != 0) || (phantom.getY() != 0)))
		{
			phantom.restoreEffects();
			location = new Location(phantom.getX(), phantom.getY(), phantom.getZ(), phantom.getHeading());
		}
		else
		{
			location = template.getHome();
		}
		PhantomHunterOutfit.update(phantom, template);
		enterWorld(phantom, template, existed ? hunterEntry(phantom, location) : location);
		return phantom;
	}

	/** До spawnMe у охотника ещё нет первого хода. Смерть из сохранения уже учтена в прошлой игре (раздел 4.170). */
	private static Location hunterEntry(Player player, Location saved)
	{
		if (player.isDead())
		{
			final Location town = MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
			PhantomCompat.setInstanceId(player, 0);
			// Как у напарника до появления в мире. Пакет воскрешения и события зоны здесь преждевременны.
			player.setDead(false);
			player.setCurrentHp(Math.max(1, player.getMaxHp() * PlayerConfig.RESPAWN_RESTORE_HP));
			player.setCurrentMp(Math.max(player.getCurrentMp(), player.getMaxMp() * PlayerConfig.RESPAWN_RESTORE_MP));
			player.setCurrentCp(Math.max(player.getCurrentCp(), player.getMaxCp() * PlayerConfig.RESPAWN_RESTORE_CP));
			LOGGER.info(PhantomManager.class.getSimpleName() + ": " + player.getName() + " returns to town after a saved death.");
			return town;
		}

		PhantomHunterManager.protectEntry(player);
		return saved;
	}

	/**
	 * Ветеран (раздел 4.52; решение автора 2026-10-28 — ветераны для Зачистки Essence): новый охотник со {@code startLevel} рождается сразу этого уровня, как напарник, —
	 * опыт, класс по своей цепочке, скиллы, тир {@code <gear>} своего грейда, заряды. Адена — как у живого такого уровня, {@value #VETERAN_ADENA} × уровень²
	 * (около 0,7 млн на 76-м): на телепорты, сосы, гачу. Sayha's Grace — стартовая, как у любого нового ({@link #loadOrCreate}). Летопись его рождения не видит
	 * ({@link #isSecret}: события уровня и профессии у Mobius асинхронные — тишина держится {@value #QUIET_MS} мс).<br>
	 * Этим же путём возраст мира (раздел 4.90) поднимает того, кто уже живёт: сумка заменяется сборкой, адена не теряется.
	 */
	private void veteran(Player phantom, PhantomTemplate template, int requestedLevel)
	{
		final int level = Math.min(requestedLevel, PlayerConfig.PLAYER_MAXIMUM_LEVEL - 1);
		final String key = template.getName().toLowerCase();
		_quiet.add(key);
		ThreadPool.schedule(() -> _quiet.remove(key), QUIET_MS);
		// Сборка забирает всё, а поднятый возрастом мира (раздел 4.90) уже живёт: свою адену он не теряет.
		final long had = phantom.getAdena();
		PhantomOutfit.build(phantom, template, level);
		// Живой этого уровня — посреди уровня, а не на самой границе: первая же смерть не роняет ветерана ниже стартового.
		final long base = ExperienceData.getInstance().getExpForLevel(level);
		final long next = ExperienceData.getInstance().getExpForLevel(level + 1);
		if (next > base)
		{
			phantom.addExpAndSp(((next - base) * Rnd.get(VETERAN_EXP_MIN, VETERAN_EXP_MAX)) / 100, 0);
		}
		final long adena = Math.max(had, VETERAN_ADENA * level * level);
		PhantomCompat.addItem(phantom, ItemProcessType.REWARD, Inventory.ADENA_ID, adena, null);
		// Ключ возраста мира выключен — ветеран как раньше (раздел 4.90).
		if (PhantomWorldAge.days() > 0)
		{
			PhantomHunterOutfit.giveSupplies(phantom);
		}
		// Призыватель (раздел 4.55): кристаллы на призыв, как после закупки, — иначе слуги нет до первого похода в город.
		final long crystals = PhantomSummoner.giveCrystals(phantom);
		PhantomCompat.store(phantom);
		LOGGER.info(getClass().getSimpleName() + ": " + template.getName() + " is born a veteran: level " + phantom.getLevel() + " " + phantom.getPlayerClass().name() + ", " + adena + " adena" + (crystals > 0 ? ", " + crystals + " crystals to summon" : "") + ".");
	}

	/**
	 * Гном-твинк (раздел 4.91) входит в мир на площади, сохранённый или новый. Уровень и шмот ему не собираются; уходит через {@link #despawnHunter}.
	 * @param template описание твинка
	 * @param location место в рядах
	 * @return фантом или {@code null}, если не вышло (причина — в логе)
	 */
	public synchronized Player spawnTwink(PhantomTemplate template, Location location)
	{
		final Player online = getPhantom(template);
		if (online != null)
		{
			return online;
		}
		if (World.getPlayer(template.getName()) != null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": " + template.getName() + " is online as a real player, twink not spawned.");
			return null;
		}

		final Player phantom = loadOrCreate(template);
		if (phantom == null)
		{
			return null;
		}

		phantom.setOnlineStatus(true, false);
		enterWorld(phantom, template, location);
		return phantom;
	}

	/** Твинк вторым окном ({@link PhantomSecondWindow}): собран на уровень хозяина, как напарник, но после перезапуска сам в мир не вернётся. Уходит через {@link #despawnHunter}. */
	synchronized Player spawnWindow(PhantomTemplate template, Location location, int level)
	{
		if ((getPhantom(template) != null) || (World.getPlayer(template.getName()) != null))
		{
			return null;
		}
		final Player phantom = loadOrCreate(template);
		if (phantom == null)
		{
			return null;
		}
		phantom.setOnlineStatus(true, false);
		PhantomOutfit.build(phantom, template, Math.max(1, Math.min(level, PlayerConfig.PLAYER_MAXIMUM_LEVEL - 1)));
		PhantomCompat.store(phantom);
		enterWorld(phantom, template, location);
		return phantom;
	}

	/** Старая сумка заблокирована. Выгружаем только этот экземпляр пешки, когда база снова отвечает. */
	void reloadAfterDeal(Player player)
	{
		final PhantomTemplate template = _phantoms.get(player.getObjectId());
		if (template == null)
		{
			return;
		}
		ThreadPool.schedule(() ->
		{
			if ((World.getPlayer(player.getObjectId()) != player) || !PhantomTownStop.needsReload(player))
			{
				PhantomTownStop.giveUpRecovery(player);
				return;
			}
			try (Connection con = DatabaseFactory.getConnection())
			{
				if (!con.isValid(2))
				{
					reloadAfterDeal(player);
					return;
				}
			}
			catch (Exception e)
			{
				reloadAfterDeal(player);
				return;
			}
			if (PhantomTownStop.recover(player))
			{
				return;
			}
			if (PhantomTownStop.recoverable(player))
			{
				reloadAfterDeal(player);
				return;
			}
			synchronized (this)
			{
				if (getPhantom(template) == player)
				{
					despawnHunter(template);
				}
			}
		}, 5000);
	}

	/**
	 * Охотник уходит из мира с сохранением (режим охотников выключен или в игре никого).
	 * @param template охотник
	 * @return {@code true}, если он был в мире
	 */
	public synchronized boolean despawnHunter(PhantomTemplate template)
	{
		// Герой живого хозяина (раздел 4.250): из мира его выводит только хозяин.
		if (PhantomGuests.named(template.getName()))
		{
			return false;
		}
		final Player phantom = getPhantom(template);
		if (phantom == null)
		{
			return false;
		}

		// Сорванное сохранение ещё не дописано: последняя попытка, пока сумка в памяти.
		PhantomTownStop.recover(phantom);
		_phantoms.remove(phantom.getObjectId());
		_hunterIds.remove(phantom.getName(), phantom.getObjectId());
		AutoPlayTaskManager.getInstance().stopAutoPlay(phantom);
		AutoUseTaskManager.getInstance().stopAutoUseTask(phantom);
		Disconnection.of(phantom).storeAndDelete();
		return true;
	}

	/**
	 * Сброс прогресса охотника: уходит из мира и удаляется из базы целиком, как удалённый персонаж. В следующий раз создаётся заново с 1 уровня.
	 * @param template охотник
	 * @return {@code true}, если персонаж был в базе
	 */
	public synchronized boolean resetHunter(PhantomTemplate template)
	{
		if (PhantomGuests.named(template.getName()))
		{
			return false;
		}
		despawnHunter(template);
		final int charId = findCharId(template.getName());
		if (charId <= 0)
		{
			return false;
		}

		GameClient.deleteCharByObjId(charId);
		PhantomWorldTime.getInstance().forget(charId);
		LOGGER.info(getClass().getSimpleName() + ": Hunter " + template.getName() + " was reset (character " + charId + " deleted).");
		return true;
	}

	private void restore()
	{
		int restored = 0;
		for (String name : getActiveNames())
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
			if (template == null)
			{
				LOGGER.warning(getClass().getSimpleName() + ": Active phantom " + name + " is not in L2HubPhantoms.xml, dropped.");
				setActive(name, false);
				continue;
			}

			// Профиль профессии вызывается заново владельцем: на рестарте нет пати и её резерва.
			if (template.getProfession() != null)
			{
				setActive(name, false);
				continue;
			}
			try
			{
				final boolean existed = findCharId(template.getName()) > 0;
				final Player phantom = loadOrCreate(template);
				if (phantom == null)
				{
					continue;
				}

				phantom.setOnlineStatus(true, false);
				final Location location;
				if (existed && ((phantom.getX() != 0) || (phantom.getY() != 0)))
				{
					phantom.restoreEffects();
					PhantomOutfit.refresh(phantom, template);
					location = new Location(phantom.getX(), phantom.getY(), phantom.getZ(), phantom.getHeading());
				}
				else
				{
					PhantomOutfit.build(phantom, template, PhantomsConfig.PHANTOM_DEFAULT_LEVEL);
					PhantomCompat.store(phantom);
					location = template.getHome();
				}
				enterWorld(phantom, template, location);
				restored++;
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Could not restore phantom " + name + ".", e);
			}
		}
		LOGGER.info(getClass().getSimpleName() + ": Restored " + restored + " phantoms.");
	}

	/**
	 * Персонаж напарника из базы, а при первом вызове — новый: создаётся так же, как в {@code CharacterCreate}, сохраняется и загружается обратно полным {@link Player#load}.
	 */
	private Player loadOrCreate(PhantomTemplate template)
	{
		int charId = findCharId(template.getName());
		// Личная пачка: у профиля свой персонаж по сохранённому ID; переименование в PersonalCompanionNames.ini не создаёт нового.
		String previousName = null;
		int previousId = 0;
		final int trackedId = PersonalCompanionNames.characterId(template.getName());
		if (trackedId > 0)
		{
			previousName = CharInfoTable.getInstance().getNameById(trackedId);
			if ((previousName == null) || (findCharId(previousName) != trackedId))
			{
				LOGGER.warning(getClass().getSimpleName() + ": Stored personal identity is missing or belongs to another account; no replacement created.");
				return null;
			}
			previousId = trackedId;
		}
		else
		{
			for (String old : PersonalCompanionNames.candidates(template.getName()))
			{
				final int candidateId = findCharId(old);
				if (candidateId > 0)
				{
					if ((previousId > 0) && (previousId != candidateId))
					{
						LOGGER.warning(getClass().getSimpleName() + ": Conflicting legacy personal identities; no character changed.");
						return null;
					}
					previousId = candidateId;
					previousName = old;
				}
			}
		}
		final var resolution = PersonalCompanionNames.resolve(charId, previousId, CharInfoTable.getInstance().doesCharNameExist(template.getName()));
		if (resolution.conflict())
		{
			LOGGER.warning(getClass().getSimpleName() + ": Personal name collision: " + template.getName() + "; existing characters retained.");
			return null;
		}
		charId = resolution.charId();
		if (charId <= 0)
		{
			if (CharInfoTable.getInstance().doesCharNameExist(template.getName()))
			{
				LOGGER.warning(getClass().getSimpleName() + ": Name " + template.getName() + " is taken by a character of another account, phantom not created.");
				return null;
			}

			final PlayerTemplate playerTemplate = PlayerTemplateData.getInstance().getTemplate(template.getStartClassId());
			final Player created = Player.create(playerTemplate, PhantomsConfig.PHANTOM_ACCOUNT, template.getName(), new PlayerAppearance(template.getFace(), template.getHairColor(), template.getHairStyle(), template.isFemale()));
			if (created == null)
			{
				LOGGER.warning(getClass().getSimpleName() + ": Could not create character " + template.getName() + ".");
				return null;
			}

			// Как в CharacterCreate: полные бары до сохранения, иначе Player.load поднимет персонажа трупом (curHp = 0).
			created.setCurrentHp(created.getMaxHp());
			created.setCurrentMp(created.getMaxMp());
			created.setCurrentCp(created.getMaxCp());
			// И стартовая Sayha's Grace (vitality), как у живого: иначе созданный между недельными сбросами качается без её бонуса до ближайшего сброса.
			if (PlayerConfig.ENABLE_VITALITY)
			{
				created.setVitalityPoints(Math.min(PlayerConfig.STARTING_VITALITY_POINTS, PlayerStat.MAX_VITALITY_POINTS), true);
			}
			final Location home = template.getHome();
			created.setXYZInvisible(home.getX(), home.getY(), home.getZ());
			created.setTitle("");
			created.setOnlineStatus(true, false);
			Disconnection.of(created).storeAndDelete();
			charId = created.getObjectId();
			LOGGER.info(getClass().getSimpleName() + ": Created phantom character " + template.getName() + " (" + charId + ").");
		}

		// Персонаж напарника под именем пешки (копия с именем из банка): уровень, вещи и клан — его, пешке не отдаём.
		if (template.isHunter() && PersonalCompanionNames.storedIds().contains(charId))
		{
			LOGGER.warning(getClass().getSimpleName() + ": " + template.getName() + " is the character of a companion, the pawn does not enter.");
			return null;
		}

		final Player phantom = PhantomCompat.loadPhantom(charId, template);
		if (phantom == null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": Could not load phantom character " + template.getName() + " (" + charId + ").");
		}
		if ((phantom != null) && !PersonalCompanionNames.remember(template.getName(), charId, phantom.getName()))
		{
			return null;
		}
		if ((phantom != null) && !phantom.getName().equals(template.getName()))
		{
			phantom.setName(template.getName());
			PhantomCompat.store(phantom);
			if (findCharId(template.getName()) != charId)
			{
				phantom.setName(previousName);
				CharInfoTable.getInstance().addName(phantom);
				LOGGER.warning(getClass().getSimpleName() + ": Personal rename could not be saved; spawn cancelled.");
				return null;
			}
			CharInfoTable.getInstance().addName(phantom);
			if (!PersonalCompanionNames.remember(template.getName(), charId, phantom.getName()))
			{
				return null;
			}
		}
		return phantom;
	}

	/**
	 * Вход в мир по образцу {@code OfflinePlayTable.restoreOfflinePlayers}: клиента нет и не будет. {@code setOfflinePlay(true)} нужен, чтобы AutoPlay не принял фантома за офлайн-торговца.
	 */
	private void enterWorld(Player phantom, PhantomTemplate template, Location location)
	{
		_phantoms.put(phantom.getObjectId(), template);
		if (template.isHunter())
		{
			_hunterIds.put(phantom.getName(), phantom.getObjectId());
		}
		phantom.setHeading(location.getHeading());
		phantom.spawnMe(location.getX(), location.getY(), location.getZ());
		phantom.setOfflinePlay(true);
		phantom.setOnlineStatus(true, true);
		phantom.setRunning();
		phantom.broadcastUserInfo();
		joinClanOnline(phantom);
		PhantomFriends.getInstance().onEnter(phantom);
		if (template.isHunter())
		{
			// Память о людях — человека, а не героя (раздел 4.188).
			PhantomPersons.getInstance().onEnter(phantom);
			// До простоя: опыт за него тоже идёт по темпу мира (раздел 4.187) и по уговору (раздел 4.186).
			PhantomWorldTime.getInstance().onEnter(phantom);
			PhantomPact.getInstance().onEnter(phantom);
			PhantomOfflineWorld.getInstance().onEnter(phantom);
			PhantomAbsence.onEnter(phantom);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + template.getName() + " entered the world at " + location.getX() + ", " + location.getY() + ", " + location.getZ() + ".");
	}

	/**
	 * Живой член клана: у настоящего игрока это делает EnterWorld, фантом через него не идёт. Без этого {@code ClanMember.getPlayer()} после рестарта сервера
	 * пуст, и клан охотника замирает: нет уровней, набора и войн. На выходе обратное делает {@code Player.deleteMe}.
	 */
	private void joinClanOnline(Player phantom)
	{
		final Clan clan = phantom.getClan();
		if (clan == null)
		{
			return;
		}
		final ClanMember member = clan.getClanMember(phantom.getObjectId());
		if (member != null)
		{
			member.setPlayer(phantom);
		}
		clan.broadcastToOtherOnlineMembers(new PledgeShowMemberListUpdate(phantom), phantom);
	}

	private int findCharId(String name)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(FIND_CHARACTER))
		{
			ps.setString(1, name);
			ps.setString(2, PhantomsConfig.PHANTOM_ACCOUNT);
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getInt("charId") : 0;
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Could not look up " + name + ".", e);
			return 0;
		}
	}

	/**
	 * Закрывает вход под аккаунтом фантомов: строка в accounts с accessLevel = -1 (логин отвечает ACCOUNT_BANNED). Пароль — случайный, его никто не знает.
	 */
	private void banLogin()
	{
		final byte[] secret = new byte[24];
		new SecureRandom().nextBytes(secret);
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(BAN_ACCOUNT))
		{
			ps.setString(1, PhantomsConfig.PHANTOM_ACCOUNT);
			ps.setString(2, Base64.getEncoder().encodeToString(secret));
			ps.executeUpdate();
		}
		catch (Exception e)
		{
			LOGGER.warning(getClass().getSimpleName() + ": Could not ban login of account " + PhantomsConfig.PHANTOM_ACCOUNT + ": " + e.getMessage());
		}
	}

	/**
	 * @return имена напарников, которые были в мире (в порядке появления)
	 */
	public List<String> getActiveNames()
	{
		final List<String> names = new ArrayList<>();
		for (String name : GlobalVariablesManager.getInstance().getString(ACTIVE_VARIABLE, "").split(";"))
		{
			if (!name.isBlank())
			{
				names.add(PersonalCompanionNames.canonical(name.strip()));
			}
		}
		return names;
	}

	private synchronized void setActive(String name, boolean active)
	{
		final Set<String> names = new LinkedHashSet<>(getActiveNames());
		final boolean changed = active ? names.add(name) : names.remove(name);
		if (changed)
		{
			GlobalVariablesManager.getInstance().set(ACTIVE_VARIABLE, String.join(";", names));
			GlobalVariablesManager.getInstance().storeMe();
		}
	}

	/** Включены ли караваны (раздел 4.241): кнопка на доске ивентов. */
	public static boolean caravans()
	{
		return PhantomCaravan.enabled();
	}

	public static PhantomManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomManager INSTANCE = new PhantomManager();
	}
}
