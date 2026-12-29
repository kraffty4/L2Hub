// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.DualboxCheckConfig;
import org.l2jmobius.gameserver.config.custom.FactionSystemConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.AntiFeedManager;
import org.l2jmobius.gameserver.managers.InstanceManager;
import org.l2jmobius.gameserver.managers.PunishmentManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Right;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Row;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Totals;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentAffect;
import org.l2jmobius.gameserver.mechanics.punishment.PunishmentType;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.CharSelected;
import org.l2jmobius.gameserver.network.serverpackets.LeaveWorld;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListUpdate;
import org.l2jmobius.gameserver.network.serverpackets.SSQInfo;

/**
 * L2Hub: настоящий герой под ИИ (docs/PHANTOMS.md, раздел 4.198; ключ {@code HunterAlts}). Здесь — кому герой принадлежит сейчас: вызов, отзыв, вход хозяина, запись в базу.
 * Как он себя ведёт — {@link PhantomAltsDriver}, окно и команды — {@link PhantomAltsCommand}, правила — {@link PhantomAltsModel}.<br>
 * Экземпляр героя один. Вызов сначала бронирует номер в {@link #SESSIONS}, потом смотрит, не входит ли ({@link #LOGINS}) и не сохраняется ли ({@link #LEAVING}) сам хозяин;
 * вход сначала пишет себя в {@link #LOGINS}, потом закрывает вызов. Каждый сперва объявляет себя, затем смотрит на другого, поэтому разминуться они не могут.<br>
 * {@link #isDriven} и {@link #origin} зовутся из сохранения и смерти героя под чужими замками: читают снимки и ничего не ждут.
 */
public final class PhantomAlts
{
	private static final Logger LOGGER = Logger.getLogger(PhantomAlts.class.getName());

	/** То же, слово в слово, создаёт лаунчер ({@code l2hub/alts.py}). */
	private static final String TABLE = "CREATE TABLE IF NOT EXISTS l2hub_alts (scope CHAR(1) NOT NULL, target VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, live TINYINT NULL, summon TINYINT NULL, hunt TINYINT NULL, party TINYINT NULL, trade TINYINT NULL, craft TINYINT NULL, upgrade TINYINT NULL, events TINYINT NULL, PRIMARY KEY (scope, target)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
	private static final String SETTINGS = "SELECT * FROM l2hub_alts";
	private static final String HERO = "SELECT charId, char_name, account_name, CAST(createDate AS CHAR) AS born, level, classid, x, y, z, heading, curHp, curMp, curCp, online, karma, deletetime, accesslevel, isin7sdungeon, (SELECT COUNT(*) FROM cursed_weapons WHERE cursed_weapons.charId = characters.charId) AS cursed FROM characters WHERE account_name <> ?";
	private static final String STORED = "SELECT x, y, z, classid, exp, sp, level, karma FROM characters WHERE charId=?";
	private static final String STORED_SUBCLASS = "SELECT exp, sp, level FROM character_subclasses WHERE charId=? AND class_index=?";
	private static final String STORED_ITEMS = "SELECT object_id, item_id, count, enchant_level, loc, loc_data FROM items WHERE owner_id=? AND loc IN ('INVENTORY','PAPERDOLL')";

	/** Столько ждём чужую работу с тем же героем: вход хозяина не должен висеть. */
	private static final long LOCK_WAIT = 8000;
	/** Отметка «сохраняется после выхода» старше этого — забыта. */
	private static final long LEAVING_LIFE = 60000;
	/** База отвечает, но запись не сходится дольше этого — снимаем обычным выходом, с записью в лог. */
	private static final long SAVE_PATIENCE = 60000;
	private static final long SAVE_RETRY = 5000;
	private static final long RIGHTS_PERIOD = 30000;
	private static final int REPORTS_MAX = 200;
	/** Вопрос на выходе задан: второе нажатие в этот срок проходит. */
	private static final long CHOICE_LIFE = 60000;
	/** Клиент выбрал героя и грузится: дольше не ждём, ИИ ведёт дальше. */
	private static final long LOADING_LIFE = 180000;

	private static final Map<Integer, Session> SESSIONS = new ConcurrentHashMap<>();
	private static final Map<Integer, Login> LOGINS = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> LEAVING = new ConcurrentHashMap<>();
	/** Что было, пока вёл ИИ: хозяин увидит при следующем входе этим героем. */
	private static final Map<Integer, String> REPORTS = new ConcurrentHashMap<>();
	private static final Map<Integer, Away> AWAY = new ConcurrentHashMap<>();
	private static final Map<Integer, Choice> CHOICES = new ConcurrentHashMap<>();
	private static final AtomicBoolean TICKING = new AtomicBoolean();
	private static volatile boolean _stopping;

	/** Герой из базы. */
	record Hero(int id, String name, String account, String born, int level, int classId, Location place, double hp, double mp, double cp, String refusal)
	{
	}

	private record Login(GameClient client, AtomicBoolean selecting)
	{
	}

	/** Что хозяин ответил на выходе. */
	enum Leave
	{
		STAY,
		TOWN,
		QUIT
	}

	/**
	 * @param restart вопрос задан на «Перезапуск», иначе на «Выход»
	 */
	private record Choice(Leave leave, long at, boolean restart)
	{
	}

	private record ItemState(int itemId, long count, int enchant, String location, int slot)
	{
	}

	private record Progress(int classId, long exp, long sp, int level, int karma, long subExp, long subSp, int subLevel, Map<Integer, ItemState> items)
	{
	}

	/** Один герой под ИИ. Меняется только под {@link #lock}; {@code volatile} — то, что читают хуки. */
	static final class Session
	{
		final int id;
		final Hero row;
		final ReentrantLock lock = new ReentrantLock();
		volatile Player hero;
		/** Где героя оставил хозяин; {@code null} — там, где стоит. */
		volatile Location origin;
		/** Кто позвал; {@code null} — хозяин оставил героя в мире сам. */
		volatile Player owner;
		volatile Set<Right> rights;
		volatile boolean dying;
		/** Клиент хозяина уже выбрал героя и грузит мир: ИИ ведёт до его готовности. */
		volatile GameClient incoming;
		long incomingAt;
		/** Место, которое грузит клиент. */
		Location loading;
		/** Где хозяин оставил героя одного: дальше отсюда он не уходит. */
		Location anchor;
		final Set<String> company = new LinkedHashSet<>();
		Party party;
		List<Integer> skills;
		long since;
		long rightsAt;
		long failSince;
		long retryAt;
		Totals before;
		int deaths;
		final PhantomAltsDriver.State drive = new PhantomAltsDriver.State();

		Session(Hero row, Player owner, Set<Right> rights)
		{
			id = row.id();
			this.row = row;
			this.owner = owner;
			this.rights = rights;
		}

		boolean may(Right right)
		{
			return rights.contains(right);
		}
	}

	private PhantomAlts()
	{
	}

	/** Со стартом мира: команды и отчёт при входе. */
	public static void start()
	{
		PhantomAltsCommand.register();
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_ALTS && !_stopping;
	}

	// ---------- Хуки ядра: без ожиданий ----------

	/**
	 * @return этого героя сейчас ведёт ИИ: смерть без потерь ({@code Player.doDie})
	 */
	public static boolean isDriven(Player player)
	{
		return session(player) != null;
	}

	/**
	 * @return место, которое пишется в базу вместо настоящего ({@code Player.storeCharBase}); {@code null} — писать как есть
	 */
	public static Location origin(Player player)
	{
		final Session session = session(player);
		return session == null ? null : session.origin;
	}

	static Session session(Player player)
	{
		if (SESSIONS.isEmpty() || (player == null))
		{
			return null;
		}
		final Session session = SESSIONS.get(player.getObjectId());
		return (session != null) && (session.hero == player) ? session : null;
	}

	/** Игрок выходит и сейчас будет записан: до {@link #left} звать его нельзя, даже если в мире его уже нет ({@code Disconnection}). */
	public static void leaving(Player player)
	{
		if (player != null)
		{
			// Выключение сервера, кик, второе окно: настройки хозяина вернуть до записи.
			PhantomPilot.leaving(player);
			LEAVING.put(player.getObjectId(), System.currentTimeMillis());
		}
	}

	public static void left(Player player)
	{
		if (player != null)
		{
			LEAVING.remove(player.getObjectId());
		}
	}

	// ---------- Вход хозяина ----------

	/**
	 * Хозяин выбрал героя на экране персонажей ({@code CharacterSelect}). Ведёт ИИ — закончить и записать.
	 * @return можно грузить; иначе клиенту уже объяснили, и загружать нельзя: последнее ещё не в базе
	 */
	public static boolean beginLogin(GameClient client, int id)
	{
		final Login login = new Login(client, new AtomicBoolean(true));
		LOGINS.put(id, login);
		final Session session = SESSIONS.get(id);
		if ((session == null) || close(session, tr("хозяин вернулся")))
		{
			return true;
		}
		LOGINS.remove(id, login);
		client.sendPacket(new NpcHtmlMessage("<html><body>" + tr("Героя ведёт ИИ, и записать его в базу пока не вышло. Он цел и ждёт в мире. Попробуй войти ещё раз через несколько секунд.") + "</body></html>"));
		return false;
	}

	/** Выбор закончен: вошёл или нет — дальше видно по клиенту. */
	public static void endLogin(GameClient client, int id)
	{
		final Login login = LOGINS.get(id);
		if ((login != null) && (login.client() == client))
		{
			login.selecting().set(false);
			if (!holds(login, id))
			{
				LOGINS.remove(id, login);
			}
		}
	}

	/**
	 * Перед удалением и восстановлением персонажа на экране выбора ({@code GameClient}).
	 * @return ИИ его больше не ведёт
	 */
	public static boolean release(int id)
	{
		// Сперва бронь: иначе его успели бы позвать между проверкой и удалением.
		LEAVING.put(id, System.currentTimeMillis());
		final Session session = SESSIONS.get(id);
		return (session == null) || close(session, tr("хозяин вернулся"));
	}

	// ---------- Передача на месте (HunterAltsHandover) ----------

	private static boolean handover()
	{
		return enabled() && PhantomHuntersConfig.HUNTER_ALTS_HANDOVER;
	}

	/**
	 * Хозяин нажал «Выход» или «Перезапуск» и по правилам игры может выйти ({@code Logout}, {@code RequestRestart}): спросить, что делать с героем.
	 * @return вопрос на экране, выход пока отклонить; повторное нажатие проходит всегда
	 */
	public static boolean asks(Player player, boolean restart)
	{
		if (!handover() || player.isGM())
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final Choice choice = CHOICES.get(player.getObjectId());
		if ((choice != null) && ((now - choice.at()) < CHOICE_LIFE))
		{
			return false;
		}
		CHOICES.remove(player.getObjectId());
		if (!fits(player))
		{
			return false;
		}
		try
		{
			final Hero row = heroes(player.getName()).stream().filter(hero -> hero.id() == player.getObjectId()).findFirst().orElse(null);
			if ((row == null) || !rights(settings(), row).contains(Right.LIVE))
			{
				return false;
			}
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not read the settings, leaving as usual.", e);
			return false;
		}
		CHOICES.put(player.getObjectId(), new Choice(Leave.QUIT, now, restart));
		PhantomAltsCommand.ask(player, player.hasSummon());
		return true;
	}

	private static boolean fits(Player player)
	{
		return (place(player) == null) && !player.isMounted() && !player.isTransformed() && !player.isFishing() && !player.isProcessingRequest() && !player.isProcessingTransaction() && (player.getActiveTradeList() == null);
	}

	/**
	 * Кнопка в вопросе.
	 * @return что сказать; {@code null} — уже вышел
	 */
	static String choose(Player player, Leave leave)
	{
		final Choice asked = CHOICES.get(player.getObjectId());
		if (!handover() || (asked == null) || ((System.currentTimeMillis() - asked.at()) > CHOICE_LIFE))
		{
			return tr("Сначала нажми «Выход» или «Перезапуск».");
		}
		if ((leave != Leave.QUIT) && !fits(player))
		{
			return tr("Сначала закончи то, чем занят.");
		}
		if ((leave == Leave.STAY) && player.hasSummon())
		{
			return tr("Сначала отзови питомца: без тебя он убежит.");
		}
		CHOICES.put(player.getObjectId(), new Choice(leave, System.currentTimeMillis(), asked.restart()));
		return asked.restart() ? tr("Принято. Нажми «Перезапуск» ещё раз.") : tr("Принято. Нажми «Выход» ещё раз.");
	}

	/**
	 * Выход подтверждён, дальше штатное сохранение и уход ({@code Logout}, {@code RequestRestart}).
	 * @return герой остался в мире под ИИ, клиент от него отвязан: штатный уход не нужен
	 */
	public static boolean stays(GameClient client, Player player)
	{
		final Choice choice = CHOICES.remove(player.getObjectId());
		if ((choice == null) || (choice.leave() == Leave.QUIT) || ((System.currentTimeMillis() - choice.at()) > CHOICE_LIFE) || !handover() || !fits(player))
		{
			return false;
		}
		if (choice.leave() == Leave.TOWN)
		{
			toTown(player);
			return false;
		}
		return !player.hasSummon() && hold(client, player);
	}

	/** Самопроверка PILOT ({@link PhantomPilotTest}), только на копии мира: герой загружен в точку и сразу оставлен с ИИ, будто хозяин вышел. */
	static Session selfTest(String name, Location place) throws Exception
	{
		String wanted = name;
		if (wanted == null)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT char_name FROM characters WHERE account_name <> ? AND online = 0 AND accesslevel = 0 AND deletetime = 0 AND karma = 0 AND level BETWEEN 15 AND 60 ORDER BY lastAccess DESC LIMIT 1"))
			{
				ps.setString(1, org.l2jmobius.gameserver.config.custom.PhantomsConfig.PHANTOM_ACCOUNT);
				try (ResultSet rs = ps.executeQuery())
				{
					wanted = rs.next() ? rs.getString(1) : null;
				}
			}
		}
		final Hero row = wanted == null ? null : heroes(wanted).stream().findFirst().orElse(null);
		if (row == null)
		{
			return null;
		}
		final Session session = new Session(row, null, rights(settings(), row));
		session.lock.lock();
		try
		{
			if ((busy(session.id) != null) || (SESSIONS.putIfAbsent(session.id, session) != null))
			{
				return null;
			}
			final Player hero = Player.load(session.id);
			session.hero = hero;
			session.since = System.currentTimeMillis();
			session.rightsAt = session.since;
			session.before = totals(hero);
			hero.setOnlineStatus(true, true);
			hero.spawnMe(place.getX(), place.getY(), place.getZ());
			hero.setCurrentHpMp(hero.getMaxHp(), hero.getMaxMp());
			hero.setRunning();
			hero.setEnteredWorld();
			session.anchor = new Location(hero.getX(), hero.getY(), hero.getZ(), hero.getHeading());
			startTicking();
			return session;
		}
		finally
		{
			session.lock.unlock();
		}
	}
	
	/** Следующий вход — в ближайшем городе: так же Mobius выводит из инстанса. */
	private static void toTown(Player player)
	{
		final Location town = MapRegionData.getInstance().getTeleToLocation(player, TeleportWhereType.TOWN);
		player.getVariables().set(PlayerVariables.RESTORE_LOCATION, town.getX() + ";" + town.getY() + ";" + town.getZ());
	}

	private static boolean hold(GameClient client, Player hero)
	{
		final int id = hero.getObjectId();
		Session session = null;
		try
		{
			final Hero row = heroes(hero.getName()).stream().filter(other -> other.id() == id).findFirst().orElse(null);
			final Set<Right> rights = row == null ? null : rights(settings(), row);
			if ((rights == null) || !rights.contains(Right.LIVE))
			{
				return false;
			}
			session = new Session(row, null, rights);
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not read " + hero.getName() + ", leaving as usual.", e);
			return false;
		}
		session.lock.lock();
		try
		{
			if (SESSIONS.putIfAbsent(id, session) != null)
			{
				return false;
			}
			session.hero = hero;
			session.since = System.currentTimeMillis();
			session.rightsAt = session.since;
			session.before = totals(hero);
			session.anchor = new Location(hero.getX(), hero.getY(), hero.getZ(), hero.getHeading());
			PhantomAltsDriver.prepare(session);
			// Обрыв связи в эту же секунду увидит либо героя (и уйдёт штатно), либо пустой клиент (и героя не тронет).
			client.setPlayer(null);
			hero.setClient(null);
			if (DualboxCheckConfig.DUALBOX_CHECK_MAX_PLAYERS_PER_IP > 0)
			{
				// Окно закрыто, а без героя у клиента Mobius его место в счётчике не вернёт.
				AntiFeedManager.getInstance().removeClient(AntiFeedManager.GAME_ID, client);
			}
			// Соски хозяина ИИ не тратит; новый клиент всё равно начнёт с выключенных.
			hero.disableAutoShotsAll();
			hero.storeMe();
			startTicking();
			LOGGER.info("Alts: " + hero.getName() + " (" + id + ") stays in the world under the AI.");
			return true;
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not keep " + hero.getName() + ", leaving as usual.", e);
			SESSIONS.remove(id, session);
			PhantomAltsDriver.restore(session);
			hero.setClient(client);
			client.setPlayer(hero);
			return false;
		}
		finally
		{
			session.lock.unlock();
		}
	}

	/**
	 * Хозяин выбрал на экране персонажей героя, которого оставил в мире под ИИ ({@code CharacterSelect}, под замком клиента). Позванный через {@code .alt} возвращается обычным входом: штатных шагов входа (премиум, навыки замка, сторона осады) у него не было. Загружать нечего: клиент получает того же героя, а ИИ ведёт его,
	 * пока клиент не будет готов ({@link #entered}).
	 * @return клиент уже грузит мир; {@code false} — идти обычным путём
	 */
	public static boolean comesBack(GameClient client, int id)
	{
		final Session session = SESSIONS.get(id);
		// Ограничения входа (окна с одного адреса, фракции) проверяет обычный путь: с ними — только он.
		if ((session == null) || (session.owner != null) || !handover() || (DualboxCheckConfig.DUALBOX_CHECK_MAX_PLAYERS_PER_IP > 0) || FactionSystemConfig.FACTION_SYSTEM_ENABLED || !locked(session))
		{
			return false;
		}
		try
		{
			final Player hero = session.hero;
			if ((SESSIONS.get(id) != session) || (hero == null) || (World.getPlayer(id) != hero) || !hero.isOnline() || (session.failSince != 0) || hero.isTeleporting() || banned(client, session.row))
			{
				return false;
			}
			forget(session);
			// Пока клиент грузится, герой никуда не уходит: только отбивается.
			PhantomAltsDriver.release(session);
			session.loading = new Location(hero.getX(), hero.getY(), hero.getZ(), hero.getHeading());
			session.incomingAt = System.currentTimeMillis();
			session.incoming = client;
			client.setPlayer(hero);
			client.sendPacket(new SSQInfo());
			client.setConnectionState(ConnectionState.ENTERING);
			client.sendPacket(new CharSelected(hero, client.getSessionId().playOkID1));
			return true;
		}
		finally
		{
			session.lock.unlock();
		}
	}

	private static boolean banned(GameClient client, Hero row)
	{
		final PunishmentManager punishments = PunishmentManager.getInstance();
		return punishments.hasPunishment(row.id(), PunishmentAffect.CHARACTER, PunishmentType.BAN) || punishments.hasPunishment(row.account(), PunishmentAffect.ACCOUNT, PunishmentType.BAN) || punishments.hasPunishment(client.getIp(), PunishmentAffect.IP, PunishmentType.BAN);
	}

	/**
	 * Клиент загрузился ({@code EnterWorld}): ИИ отпускает героя, хозяин получает его там, где он сейчас, в той же пати и с теми же эффектами.
	 * @return вход закончен здесь; {@code false} — это обычный вход
	 */
	public static boolean entered(GameClient client)
	{
		final Player hero = client.getPlayer();
		final Session session = session(hero);
		if ((session == null) || (session.incoming != client))
		{
			// Пока клиент грузился, героя успели снять (выключение, кик): впускать не к кому.
			if ((hero == null) || (client.getPlayer() != hero))
			{
				client.close(LeaveWorld.STATIC_PACKET);
				return true;
			}
			return false;
		}
		final boolean mine = locked(session);
		if (!mine || (SESSIONS.get(session.id) != session) || (session.incoming != client))
		{
			if (mine)
			{
				session.lock.unlock();
			}
			client.setPlayer(null);
			client.close(LeaveWorld.STATIC_PACKET);
			return true;
		}
		final String report;
		try
		{
			report = PhantomAltsCommand.report(session, totals(hero));
			away(session);
			PhantomAltsDriver.release(session);
			PhantomAltsDriver.restore(session);
			session.incoming = null;
			hero.setClient(client);
			// С этой строки место, смерть и потери — снова хозяина.
			SESSIONS.remove(session.id, session);
			if (!client.isConnected())
			{
				// Связь оборвалась в эту самую секунду, и обрыв героя без клиента не заметил: выходит штатно, с этого места.
				Disconnection.of(client, hero).storeAndDelete();
				return true;
			}
			hero.setOnlineStatus(true, true);
		}
		finally
		{
			session.lock.unlock();
		}
		LOGGER.info("Alts: " + hero.getName() + " (" + session.id + ") is back with the owner.");
		try
		{
			PhantomAltsEntry.show(hero, session.loading);
			PhantomAltsCommand.send(hero, report);
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not show the world to " + hero.getName() + ".", e);
		}
		return true;
	}

	/**
	 * Связь оборвалась ({@code GameClient.onDisconnection}).
	 * @return клиент только грузился к герою: штатный выход не нужен, ИИ ведёт его дальше
	 */
	public static boolean lost(GameClient client)
	{
		final Session session = session(client.getPlayer());
		if ((session == null) || !locked(session))
		{
			return false;
		}
		try
		{
			// Пока ждали замка, хозяин мог принять героя: тогда это обычный обрыв.
			if ((SESSIONS.get(session.id) != session) || (session.incoming != client))
			{
				return false;
			}
			session.incoming = null;
			client.setPlayer(null);
			return true;
		}
		finally
		{
			session.lock.unlock();
		}
	}

	/** Клиент, который грузился к герою, больше не ждём. */
	private static void forget(Session session)
	{
		final GameClient client = session.incoming;
		session.incoming = null;
		if ((client != null) && (client.getPlayer() == session.hero))
		{
			client.setPlayer(null);
			client.close(LeaveWorld.STATIC_PACKET);
		}
	}

	private static boolean locked(Session session)
	{
		try
		{
			return session.lock.tryLock(LOCK_WAIT, TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private static boolean holds(Login login, int id)
	{
		if (login.selecting().get())
		{
			return true;
		}
		final Player player = login.client().getPlayer();
		return (player != null) && (player.getObjectId() == id);
	}

	/**
	 * @return почему героя нельзя грузить прямо сейчас: он уже где-то есть; {@code null} — свободен. Своя бронь к этому времени уже стоит.
	 */
	private static String busy(int id)
	{
		final Login login = LOGINS.get(id);
		if (login != null)
		{
			if (holds(login, id))
			{
				return tr("Этим героем сейчас входят в игру.");
			}
			LOGINS.remove(id, login);
		}
		final Long leaving = LEAVING.get(id);
		if ((leaving != null) && ((System.currentTimeMillis() - leaving) < LEAVING_LIFE))
		{
			return tr("Герой только что вышел из игры и ещё сохраняется. Повтори через пару секунд.");
		}
		return World.findObject(id) != null ? tr("Этот герой уже в мире.") : null;
	}

	// ---------- Вызов ----------

	/**
	 * {@code .alt имя}.
	 * @return почему не вышло; {@code null} — герой рядом
	 */
	static String summon(Player owner, String name)
	{
		if (!enabled())
		{
			return tr("Свои герои под ИИ выключены в настройках сервера.");
		}
		final String place = place(owner);
		if (place != null)
		{
			return place;
		}
		final Session mine = of(owner);
		if (mine != null)
		{
			return tr("Сначала отпусти того, кто уже с тобой: ") + mine.row.name() + ".";
		}
		final Party party = owner.getParty();
		if ((party != null) && !party.isLeader(owner))
		{
			return tr("Звать может лидер пати.");
		}
		if (PhantomCompat.availablePartySlots(owner) == 0)
		{
			return tr("В пати нет места.");
		}

		final Hero row;
		final Set<Right> rights;
		try
		{
			row = heroes(name).stream().findFirst().orElse(null);
			if (row == null)
			{
				return tr("Такого персонажа нет: ") + name;
			}
			rights = rights(settings(), row);
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not read " + name + ".", e);
			return tr("База не ответила, повтори позже.");
		}
		if (!rights.contains(Right.SUMMON))
		{
			return tr("Этого героя звать запрещено в настройках мира.");
		}
		if (row.refusal() != null)
		{
			return row.refusal();
		}

		final Session session = new Session(row, owner, rights);
		session.lock.lock();
		try
		{
			if (SESSIONS.putIfAbsent(session.id, session) != null)
			{
				return tr("Этот герой уже в мире.");
			}
			return enter(session);
		}
		finally
		{
			session.lock.unlock();
		}
	}

	/** Под замком вызова: бронь уже стоит. */
	private static String enter(Session session)
	{
		final String busy = busy(session.id);
		if (busy != null)
		{
			SESSIONS.remove(session.id, session);
			return busy;
		}
		final Player owner = session.owner;
		Player hero = null;
		try
		{
			// Второе чтение уже под бронью: между первым и бронью хозяин мог зайти, уйти и оставить героя в другом месте.
			final Hero row = heroes(session.row.name()).stream().filter(other -> other.id() == session.id).findFirst().orElse(null);
			if ((row == null) || (row.refusal() != null))
			{
				SESSIONS.remove(session.id, session);
				return row == null ? tr("Такого персонажа нет: ") + session.row.name() : row.refusal();
			}
			hero = Player.load(session.id);
			if (hero == null)
			{
				SESSIONS.remove(session.id, session);
				return tr("Не вышло загрузить героя, подробности — в логе сервера.");
			}
			session.origin = row.place();
			session.hero = hero;
			session.since = System.currentTimeMillis();
			session.rightsAt = session.since;
			session.before = totals(hero);
			hero.setOnlineStatus(true, true);
			final Clan clan = hero.getClan();
			final ClanMember member = clan == null ? null : clan.getClanMember(session.id);
			if (member != null)
			{
				member.setPlayer(hero);
				clan.broadcastToOtherOnlineMembers(new PledgeShowMemberListUpdate(hero), hero);
			}
			hero.setHeading(owner.getHeading());
			hero.spawnMe(owner.getX(), owner.getY(), owner.getZ());
			if (PlayerConfig.STORE_SKILL_COOLTIME)
			{
				hero.restoreEffects();
			}
			hero.getInventory().applyItemSkills();
			if (PlayerConfig.NEVIT_ENABLED)
			{
				// Без этой задачи уход записал бы бонус рекомендаций израсходованным.
				hero.startNevitHourglassTask();
			}
			// После бафов: иначе здоровье срезалось бы по небафанному потолку.
			hero.setCurrentHp(row.hp());
			hero.setCurrentMp(row.mp());
			hero.setCurrentCp(row.cp());
			hero.setRunning();
			hero.setEnteredWorld();
			PhantomAltsDriver.prepare(session);
			hero.broadcastUserInfo();
			// Чтение эффектов стирает их в базе: вернуть сразу, а не с автосохранением через четверть часа.
			hero.storeMe();
			// Уже сейчас: не выйдет записать уход — повторит тик.
			startTicking();
			if ((World.getPlayer(session.id) != hero) || (LOGINS.get(session.id) != null) || (place(owner) != null))
			{
				close(session, null);
				return tr("Не вышло: ты или герой уже заняты другим.");
			}
			if (session.may(Right.PARTY) && !join(owner, hero))
			{
				close(session, null);
				return tr("В пати нет места.");
			}
			session.party = hero.getParty();
			LOGGER.info("Alts: " + hero.getName() + " (" + session.id + ") joined " + owner.getName() + ".");
			return null;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not bring " + session.row.name() + " into the world.", e);
			if (hero == null)
			{
				SESSIONS.remove(session.id, session);
			}
			else
			{
				close(session, null);
				startTicking();
			}
			return tr("Не вышло загрузить героя, подробности — в логе сервера.");
		}
	}

	private static boolean join(Player owner, Player hero)
	{
		Party party = owner.getParty();
		if (party == null)
		{
			party = new Party(owner, PartyDistributionType.FINDERS_KEEPERS);
			owner.setParty(party);
		}
		else if (!party.isLeader(owner) || (PhantomCompat.availablePartySlots(owner) == 0))
		{
			return false;
		}
		hero.joinParty(party);
		return hero.getParty() == party;
	}

	/** {@code .alt} без имени: отпустить своего. */
	static String dismiss(Player owner)
	{
		final Session session = of(owner);
		if (session == null)
		{
			return tr("С тобой никого нет.");
		}
		return close(session, tr("ты его отпустил")) ? null : tr("Записать героя в базу пока не вышло. Он ждёт в мире, сервер повторит сам.");
	}

	static Session of(Player owner)
	{
		for (Session session : SESSIONS.values())
		{
			if (session.owner == owner)
			{
				return session;
			}
		}
		return null;
	}

	/**
	 * @return почему отсюда звать нельзя; {@code null} — можно
	 */
	static String place(Player owner)
	{
		final GameClient client = owner.getClient();
		if ((client == null) || client.isDetached() || (client.getPlayer() != owner) || (World.getPlayer(owner.getObjectId()) != owner))
		{
			return tr("Ты не в игре.");
		}
		if (owner.isAlikeDead() || owner.isInCombat() || owner.isTeleporting() || owner.isInStoreMode() || owner.isInDuel())
		{
			return tr("Сначала закончи то, чем занят.");
		}
		if ((owner.getPvpFlag() != 0) || (owner.getKarma() > 0) || owner.isCursedWeaponEquipped())
		{
			return tr("С флагом или кармой никого не позвать.");
		}
		return unfit(owner) ? tr("Здесь звать нельзя: выйди в обычный мир.") : null;
	}

	/** Инстанс, осада, олимпиада, ивент, полёт — место, куда героя водить нельзя. */
	static boolean unfit(Player owner)
	{
		return (owner.getInstanceId() != 0) || owner.isInOlympiadMode() || owner.inObserverMode() || owner.isOnEvent() || owner.isFestivalParticipant() || owner.isJailed() || owner.isFlying() || owner.isInBoat() || owner.isInVehicle() || owner.isInsideZone(ZoneId.SIEGE) || owner.isInsideZone(ZoneId.JAIL) || owner.isInsideZone(ZoneId.NO_SUMMON_FRIEND) || org.l2jmobius.gameserver.managers.world.X10World.inPveEvent(owner);
	}

	// ---------- Конец ----------

	/**
	 * Снять героя с ИИ: бой прерван, пати оставлена, всё записано и сверено, экземпляр убран.
	 * @param reason что сказать позвавшему; {@code null} — молча
	 * @return героя в мире нет и всё в базе. {@code false} — остался в мире, ИИ стоит, попытки продолжит тик
	 */
	static boolean close(Session session, String reason)
	{
		if (!locked(session))
		{
			return false;
		}
		try
		{
			if (SESSIONS.get(session.id) != session)
			{
				return true;
			}
			final Player hero = session.hero;
			if ((hero == null) || (World.getPlayer(session.id) != hero) || !hero.isOnline())
			{
				// Сняли без нас (кик, штатный выход) — тем же сохранением, с той же точкой.
				finish(session, reason);
				return true;
			}
			PhantomAltsDriver.release(session);
			PhantomAltsDriver.halt(hero);
			if (hero.isDead())
			{
				hero.doRevive();
				hero.setCurrentHp(hero.getMaxHp() * 0.3);
				if (session.origin == null)
				{
					// Своего места у него нет, а здесь его только что убили.
					toTown(hero);
				}
			}
			if (hero.isInParty())
			{
				hero.leaveParty();
			}
			PhantomAltsDriver.restore(session);
			if (!saved(session))
			{
				return false;
			}
			report(session);
			hero.deleteMe();
			if (World.getPlayer(session.id) == hero)
			{
				LOGGER.warning("Alts: " + hero.getName() + " is still in the world after leaving.");
				return false;
			}
			finish(session, reason);
			return true;
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not finish " + session.row.name() + ".", e);
			session.failSince = session.failSince == 0 ? System.currentTimeMillis() : session.failSince;
			session.retryAt = System.currentTimeMillis() + SAVE_RETRY;
			return false;
		}
		finally
		{
			session.lock.unlock();
		}
	}

	private static void finish(Session session, String reason)
	{
		forget(session);
		SESSIONS.remove(session.id, session);
		final Player owner = session.owner;
		if ((reason != null) && (owner != null) && owner.isOnline())
		{
			owner.sendMessage(session.row.name() + ": " + reason + ".");
		}
		LOGGER.info("Alts: " + session.row.name() + " (" + session.id + ") left the AI.");
	}

	/**
	 * Записать и сверить с базой. Не сошлось — герой остаётся: лучше стоять в мире, чем потерять нажитое.
	 */
	private static boolean saved(Session session)
	{
		final Player hero = session.hero;
		boolean answers = false;
		for (int attempt = 0; attempt < 2; attempt++)
		{
			final Progress wanted = progress(hero);
			hero.storeMe();
			hero.getVariables().saveNow();
			// При LazyItemsUpdate обычное сохранение вещи пропускает, их пишет только выход.
			hero.getInventory().getItems().forEach(item -> item.updateDatabase(true));
			try
			{
				if (matches(session, wanted))
				{
					session.failSince = 0;
					return true;
				}
				answers = true;
			}
			catch (SQLException e)
			{
				LOGGER.log(Level.WARNING, "Alts: the database did not confirm " + hero.getName() + ".", e);
			}
		}
		final long now = System.currentTimeMillis();
		if (session.failSince == 0)
		{
			session.failSince = now;
		}
		session.retryAt = now + SAVE_RETRY;
		if (_stopping || (answers && ((now - session.failSince) > SAVE_PATIENCE)))
		{
			LOGGER.severe("Alts: " + hero.getName() + " (" + session.id + ") was saved, but the database row does not match the game. Leaving as an ordinary logout.");
			return true;
		}
		return false;
	}

	private static Progress progress(Player hero)
	{
		final Map<Integer, ItemState> items = new HashMap<>();
		for (Item item : hero.getInventory().getItems())
		{
			final ItemLocation location = item.getItemLocation();
			if ((item.getCount() > 0) && ((location == ItemLocation.INVENTORY) || (location == ItemLocation.PAPERDOLL)))
			{
				items.put(item.getObjectId(), new ItemState(item.getId(), item.getCount(), item.getEnchantLevel(), location.name(), item.getLocationSlot()));
			}
		}
		return new Progress(hero.getPlayerClass().getId(), hero.getStat().getBaseExp(), hero.getStat().getBaseSp(), hero.getStat().getBaseLevel(), hero.getKarma(), hero.getStat().getExp(), hero.getStat().getSp(), hero.getStat().getLevel(), items);
	}

	private static boolean matches(Session session, Progress wanted) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection())
		{
			try (PreparedStatement ps = con.prepareStatement(STORED))
			{
				ps.setInt(1, session.id);
				try (ResultSet rs = ps.executeQuery())
				{
					if (!rs.next() || (rs.getInt("classid") != wanted.classId()) || (rs.getLong("exp") != wanted.exp()) || (rs.getLong("sp") != wanted.sp()) || (rs.getInt("level") != wanted.level()) || (rs.getInt("karma") != wanted.karma()))
					{
						return false;
					}
					final Location origin = session.origin;
					if ((origin != null) && ((rs.getInt("x") != origin.getX()) || (rs.getInt("y") != origin.getY()) || (rs.getInt("z") != origin.getZ())))
					{
						return false;
					}
				}
			}
			if (session.hero.getClassIndex() > 0)
			{
				try (PreparedStatement ps = con.prepareStatement(STORED_SUBCLASS))
				{
					ps.setInt(1, session.id);
					ps.setInt(2, session.hero.getClassIndex());
					try (ResultSet rs = ps.executeQuery())
					{
						if (!rs.next() || (rs.getLong("exp") != wanted.subExp()) || (rs.getLong("sp") != wanted.subSp()) || (rs.getInt("level") != wanted.subLevel()))
						{
							return false;
						}
					}
				}
			}
			final Map<Integer, ItemState> items = new HashMap<>();
			try (PreparedStatement ps = con.prepareStatement(STORED_ITEMS))
			{
				ps.setInt(1, session.id);
				try (ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						items.put(rs.getInt("object_id"), new ItemState(rs.getInt("item_id"), rs.getLong("count"), rs.getInt("enchant_level"), rs.getString("loc"), rs.getInt("loc_data")));
					}
				}
			}
			return items.equals(wanted.items());
		}
	}

	/** Сервер выключается: всех записать до общего выхода ({@code Shutdown}). */
	public static void shutdown()
	{
		_stopping = true;
		for (Session session : SESSIONS.values())
		{
			close(session, null);
		}
	}

	// ---------- Ход времени ----------

	private static void startTicking()
	{
		if (TICKING.compareAndSet(false, true))
		{
			ThreadPool.scheduleAtFixedRate(PhantomAlts::tick, 1000, 1000);
		}
	}

	private static void tick()
	{
		for (Session session : SESSIONS.values())
		{
			ThreadPool.execute(() -> tick(session));
		}
	}

	private static void tick(Session session)
	{
		if (!session.lock.tryLock())
		{
			return;
		}
		try
		{
			if ((SESSIONS.get(session.id) != session) || (session.hero == null))
			{
				return;
			}
			final long now = System.currentTimeMillis();
			if (session.failSince != 0)
			{
				if (now >= session.retryAt)
				{
					close(session, tr("записан и ушёл"));
				}
				return;
			}
			final String end = end(session, now);
			if (end != null)
			{
				close(session, end);
				return;
			}
			if (session.owner == null)
			{
				PhantomAltsDriver.live(session, now);
			}
			else
			{
				PhantomAltsDriver.think(session, now);
			}
			if (session.dying && (session.incoming == null))
			{
				close(session, tr("погиб, никто не поднял. Опыт и вещи целы"));
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "Alts: tick of " + session.row.name() + " failed.", e);
		}
		finally
		{
			session.lock.unlock();
		}
	}

	/**
	 * @return почему пора заканчивать; {@code null} — рано
	 */
	private static String end(Session session, long now)
	{
		final Player hero = session.hero;
		if ((World.getPlayer(session.id) != hero) || !hero.isOnline())
		{
			return tr("покинул мир");
		}
		if (hero.isInParty())
		{
			for (Player member : hero.getParty().getMembers())
			{
				if ((member != hero) && (session.company.size() < 12) && !PhantomBiography.hidden(member.getName()))
				{
					session.company.add(member.getName());
				}
			}
		}
		final GameClient incoming = session.incoming;
		if (incoming != null)
		{
			if (incoming.isConnected() && (incoming.getPlayer() == hero) && ((now - session.incomingAt) < LOADING_LIFE))
			{
				// Хозяин на экране загрузки: никуда не уходить.
				return null;
			}
			forget(session);
		}
		if (!enabled())
		{
			return tr("свои герои под ИИ выключены");
		}
		final Player owner = session.owner;
		if (owner == null)
		{
			return !handover() || !allowed(session, Right.LIVE, now) ? "" : null;
		}
		if ((World.getPlayer(owner.getObjectId()) != owner) || owner.isInOfflineMode())
		{
			return tr("ты вышел");
		}
		if (!owner.isTeleporting() && unfit(owner))
		{
			return tr("сюда ему нельзя");
		}
		if ((session.party != null) && (hero.getParty() != session.party))
		{
			return tr("пати закончилась");
		}
		return allowed(session, Right.SUMMON, now) ? null : tr("звать его запретили в настройках мира");
	}

	/** Перечитать разрешения, если пора: хозяин мог поменять их в лаунчере. */
	private static boolean allowed(Session session, Right right, long now)
	{
		if ((now - session.rightsAt) > RIGHTS_PERIOD)
		{
			session.rightsAt = now;
			try
			{
				session.rights = rights(settings(), session.row);
			}
			catch (SQLException e)
			{
				LOGGER.log(Level.WARNING, "Alts: could not read the settings.", e);
			}
		}
		return session.may(right);
	}

	// ---------- Настройки и герои ----------

	static List<Row> settings() throws SQLException
	{
		final List<Row> rows = new ArrayList<>();
		try (Connection con = DatabaseFactory.getConnection())
		{
			try (PreparedStatement ps = con.prepareStatement(TABLE))
			{
				ps.execute();
			}
			try (PreparedStatement ps = con.prepareStatement(SETTINGS);
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					final Boolean[] answers = new Boolean[Right.values().length];
					for (Right right : Right.values())
					{
						final int value = rs.getInt(right.column());
						answers[right.ordinal()] = rs.wasNull() ? null : value != 0;
					}
					rows.add(new Row(rs.getString("scope"), rs.getString("target"), rs.getString("born"), answers));
				}
			}
		}
		return rows;
	}

	static Set<Right> rights(Collection<Row> rows, Hero hero)
	{
		return PhantomAltsModel.rights(rows, hero.account(), hero.id(), hero.born());
	}

	/**
	 * @param name имя или {@code null} — все настоящие персонажи мира, последние игравшие первыми
	 */
	static List<Hero> heroes(String name) throws SQLException
	{
		final List<Hero> result = new ArrayList<>();
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(HERO + (name == null ? " ORDER BY lastAccess DESC LIMIT 300" : " AND char_name=?")))
		{
			ps.setString(1, PhantomsConfig.PHANTOM_ACCOUNT);
			if (name != null)
			{
				ps.setString(2, name);
			}
			try (ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					final Location place = new Location(rs.getInt("x"), rs.getInt("y"), rs.getInt("z"), rs.getInt("heading"));
					result.add(new Hero(rs.getInt("charId"), rs.getString("char_name"), rs.getString("account_name"), rs.getString("born"), rs.getInt("level"), rs.getInt("classid"), place, rs.getDouble("curHp"), rs.getDouble("curMp"), rs.getDouble("curCp"), refusal(rs)));
				}
			}
		}
		return result;
	}

	private static String refusal(ResultSet rs) throws SQLException
	{
		final int id = rs.getInt("charId");
		final Session session = SESSIONS.get(id);
		if (session != null ? session.hero != null : World.getPlayer(id) != null)
		{
			return tr("Этот герой уже в мире.");
		}
		if (rs.getLong("deletetime") != 0)
		{
			return tr("Герой стоит на удалении.");
		}
		if (rs.getInt("accesslevel") != 0)
		{
			return tr("Героев с правами GM ИИ не ведёт.");
		}
		if (rs.getDouble("curHp") < 1)
		{
			return tr("Герой мёртв: сначала подними его сам.");
		}
		if ((rs.getInt("karma") > 0) || (rs.getInt("cursed") > 0))
		{
			return tr("Герой с кармой или проклятым оружием: сначала отмойся.");
		}
		if ((rs.getInt("isin7sdungeon") != 0) || (InstanceManager.getInstance().getPlayer(id) > 0) || (World.getPet(id) != null))
		{
			return tr("Герой остался в подземелье или без присмотра оставил питомца: зайди им и выведи.");
		}
		final PunishmentManager punishments = PunishmentManager.getInstance();
		for (PunishmentType type : new PunishmentType[]
		{
			PunishmentType.BAN,
			PunishmentType.JAIL,
			PunishmentType.PARTY_BAN
		})
		{
			if (punishments.hasPunishment(id, PunishmentAffect.CHARACTER, type) || punishments.hasPunishment(rs.getString("account_name"), PunishmentAffect.ACCOUNT, type))
			{
				return tr("Герой наказан.");
			}
		}
		return null;
	}

	// ---------- Отчёт ----------

	static Totals totals(Player hero)
	{
		final Map<Integer, Long> items = new HashMap<>();
		hero.getInventory().getItems().forEach(item -> items.merge(item.getId(), item.getCount(), Long::sum));
		return new Totals(hero.getLevel(), hero.getStat().getExp(), items);
	}

	private static void report(Session session)
	{
		if (REPORTS.size() > REPORTS_MAX)
		{
			REPORTS.clear();
		}
		REPORTS.put(session.id, PhantomAltsCommand.report(session, totals(session.hero)));
		away(session);
	}

	/** Как герой жил под ИИ: с какого времени и по какое, уровни на входе и выходе, с кем ходил. */
	record Away(long since, long until, int from, int to, List<String> company)
	{
	}

	private static void away(Session session)
	{
		if (AWAY.size() > REPORTS_MAX)
		{
			AWAY.clear();
		}
		AWAY.put(session.id, new Away(session.since, System.currentTimeMillis(), session.before.level(), session.hero.getLevel(), List.copyOf(session.company)));
	}

	/** @return последняя такая жизнь героя с запуска сервера или {@code null} */
	static Away lastAway(int id)
	{
		return AWAY.get(id);
	}

	/**
	 * @return отчёт о том, что было без хозяина, один раз; {@code null} — ничего не было
	 */
	static String takeReport(int id)
	{
		return REPORTS.remove(id);
	}
}