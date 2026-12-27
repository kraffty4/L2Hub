package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.mechanics.olympiad.OlympiadManager;
import org.l2jmobius.gameserver.network.serverpackets.ActionFailed;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Hero;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Right;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.clientpackets.*;

/** У подключённого игрока меняется только источник команд. Нет входа твинка, загрузки или второй записи вещей. */
public final class PhantomPilot
{
	private static final Logger LOG = Logger.getLogger(PhantomPilot.class.getName());
	private static final Map<Player, PhantomPilot> ACTIVE = new ConcurrentHashMap<>();
	private final GameClient _client;
	private final Session _session;

	private PhantomPilot(Player p)
	{
		_client = p.getClient();
		final Location anchor = new Location(p.getX(), p.getY(), p.getZ(), p.getHeading());
		final Hero row = new Hero(p.getObjectId(), p.getName(), p.getAccountName(), "", p.getLevel(), p.getPlayerClass().getId(), anchor, p.getCurrentHp(), p.getCurrentMp(), p.getCurrentCp(), "");
		_session = new Session(row, null, Set.of(Right.HUNT));
		_session.hero = p;
		_session.drive.pilot = true;
		_session.anchor = anchor;
		_session.since = System.currentTimeMillis();
	}

	static boolean active(Player p)
	{
		return ACTIVE.containsKey(p);
	}

	/** Решение принимается до списаний Mobius. Смена режима после удара его не меняет. */
	public static boolean insured(Player p, Creature killer)
	{
		final PhantomPilot pilot = ACTIVE.isEmpty() ? null : ACTIVE.get(p);
		return (pilot != null) && (pilot._client != null) && (pilot._client == p.getClient()) && !pilot._client.isDetached()
			&& ((System.currentTimeMillis() - pilot._session.since) >= 30000L)
			&& (killer != null) && killer.isMonster() && !killer.isPlayable() && holds(p);
	}

	public static void passed(Player hero)
	{
		final PhantomPilot pilot = ACTIVE.isEmpty() ? null : ACTIVE.get(hero);
		if (pilot != null)
		{
			pilot.stop(true);
		}
	}

	private static boolean fits(Player p)
	{
		return holds(p) && !p.isProcessingTransaction();
	}

	/** Чужое приглашение в пати, обмен или дружбу управление не снимает: ответить хозяин всё равно не может, запрос истечёт. */
	private static boolean holds(Player p)
	{
		return PhantomHuntersConfig.HUNTER_PILOT && (p.getPvpFlag() == 0) && (p.getKarma() == 0) && !p.isCursedWeaponEquipped()
			&& !p.isInsideZone(ZoneId.PVP) && !OlympiadManager.getInstance().isRegistered(p)
			&& !PhantomAlts.isDriven(p) && !PhantomWatch.hidden(p) && p.isOnline() && !p.isAlikeDead() && !p.isAutoPlaying() && !p.isInOfflineMode() && !p.isInStoreMode() && (p.getActiveTradeList() == null) && !p.isFishing() && !p.isInDuel() && !p.isInSiege() && !p.isMounted() && !p.isRegisteredOnEvent() && !PhantomAlts.unfit(p);
	}

	public static void disconnected(GameClient client)
	{
		final Player hero = client.getPlayer();
		final PhantomPilot pilot = hero == null ? null : ACTIVE.get(hero);
		if ((pilot != null) && (pilot._client == client))
		{
			pilot.stop(false);
		}
	}

	public static boolean consume(Player hero, ClientPacket packet, String text)
	{
		final PhantomPilot running = ACTIVE.isEmpty() ? null : ACTIVE.get(hero);
		if ((packet instanceof Say2) && ".pilot".equals(text))
		{
			if (running != null)
			{
				running.stop(true);
			}
			else if (fits(hero) && !hero.isTeleporting() && !hero.isProcessingRequest() && (hero.getClient() != null))
			{
				final PhantomPilot pilot = new PhantomPilot(hero);
				if (ACTIVE.putIfAbsent(hero, pilot) == null)
				{
					pilot.start();
				}
			}
			else if (PhantomHuntersConfig.HUNTER_PILOT)
			{
				hero.sendMessage(PhantomSpeech.en() ? "Finish your current activity and turn off auto hunting first." : "Заверши текущее занятие и отключи автобой.");
			}
			return true;
		}
		if (running == null)
		{
			return false;
		}
		if ((packet instanceof Logout) || (packet instanceof RequestRestart))
		{
			// Команду ещё может отклонить canLogout. Принятый выход вызовет passed.
			return false;
		}
		if (hero.isDead() || !PhantomHuntersConfig.HUNTER_PILOT)
		{
			running.stop(true);
			return false;
		}
		// Голосовые команды могут перемещать персонажа и открывать сделки.
		if (packet instanceof Say2)
		{
			final String line = text == null ? "" : text.stripLeading();
			return line.isEmpty() || line.startsWith(".") || line.startsWith("/") || line.startsWith("!");
		}
		final boolean block = !((packet instanceof Appearing) || (packet instanceof RequestNetPing) || (packet instanceof GameGuardReply) || (packet instanceof RequestItemList) || (packet instanceof RequestSkillList) || (packet instanceof RequestSkillCoolTime) || (packet instanceof RequestQuestList) || (packet instanceof RequestShowMiniMap));
		if (block)
		{
			hero.sendPacket(ActionFailed.STATIC_PACKET);
		}
		return block;
	}

	private synchronized void start()
	{
		final Player hero = _session.hero;
		if (ACTIVE.get(hero) != this)
		{
			return;
		}
		try
		{
			PhantomAltsDriver.halt(hero);
			hero.sendMessage(PhantomSpeech.en() ? "AI is playing. Type .pilot to take control." : "Героем управляет ИИ. Введи .pilot, чтобы взять управление.");
			ThreadPool.schedule(this::step, 100);
		}
		catch (RuntimeException e)
		{
			stop(false);
			throw e;
		}
	}

	private synchronized void step()
	{
		final Player hero = _session.hero;
		if (ACTIVE.get(hero) != this)
		{
			return;
		}
		try
		{
			if ((_client == null) || (_client != hero.getClient()) || _client.isDetached() || (_client.getPlayer() != hero) || (World.getPlayer(_session.id) != hero) || !holds(hero))
			{
				stop(true);
				return;
			}
			// Список умений автобоя хозяина не переписываем даже временно.
			PhantomAltsDriver.think(_session, System.currentTimeMillis());
			if (_session.drive.giveBack)
			{
				stop(true);
				return;
			}
			ThreadPool.schedule(this::step, 1000);
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomPilot", e);
			stop(true);
		}
	}

	private synchronized void stop(boolean notify)
	{
		final Player hero = _session.hero;
		if (ACTIVE.get(hero) != this)
		{
			return;
		}
		try
		{
			PhantomAltsDriver.halt(hero);
			if (notify && (_client != null) && (_client == hero.getClient()) && !_client.isDetached())
			{
				hero.sendPacket(ActionFailed.STATIC_PACKET);
				hero.sendMessage(PhantomSpeech.en() ? "You are in control." : "Ты снова управляешь героем.");
			}
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomPilot.stop", e);
		}
		finally
		{
			ACTIVE.remove(hero, this);
		}
	}
}
