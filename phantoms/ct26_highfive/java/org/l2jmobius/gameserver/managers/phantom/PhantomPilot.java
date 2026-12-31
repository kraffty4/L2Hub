// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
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
import org.l2jmobius.gameserver.network.serverpackets.ValidateLocation;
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
	/** Клиент не подтвердил прилёт (завис, свёрнут на загрузке): дальше ждать нечего. */
	private static final long TELEPORT_WAIT = 60000L;
	/** Дольше этого — с отчётом: что нажил и потратил. */
	private static final long REPORT_AFTER = 120000L;
	private final GameClient _client;
	private final Session _session;
	private long _teleport;
	private boolean _moved;
	private String _doing = "";
	private long _told;
	/** Сменился только счёт (мобы, трофеи) — напоминать не чаще этого. */
	private static final long TELL_COUNT = 300000L;

	private PhantomPilot(Player p)
	{
		_client = p.getClient();
		final Location anchor = new Location(p.getX(), p.getY(), p.getZ(), p.getHeading());
		final Hero row = new Hero(p.getObjectId(), p.getName(), p.getAccountName(), "", "", p.getLevel(), p.getPlayerClass().getId(), anchor, p.getCurrentHp(), p.getCurrentMp(), p.getCurrentCp(), "");
		_session = new Session(row, null, Set.of(Right.HUNT));
		_session.hero = p;
		_session.drive.pilot = true;
		_session.anchor = anchor;
		_session.since = System.currentTimeMillis();
		_session.before = PhantomAlts.totals(p);
	}

	public static boolean active(Player p)
	{
		return ACTIVE.containsKey(p);
	}

	/** Решение принимается до списаний Mobius. Смена режима после удара его не меняет. */
	public static boolean insured(Player p, Creature killer)
	{
		final PhantomPilot pilot = ACTIVE.isEmpty() ? null : ACTIVE.get(p);
		return (pilot != null) && (pilot._client != null) && (pilot._client == p.getClient()) && !pilot._client.isDetached()
			&& ((System.currentTimeMillis() - pilot._session.since) >= 30000L)
			&& (killer != null) && killer.isMonster() && !killer.isPlayable();
	}

	/** Смерть управления не возвращает: герой встанет в городе и пойдёт дальше сам, хозяин мог и отойти. */
	public static void passed(Player hero)
	{
		final PhantomPilot pilot = ACTIVE.isEmpty() ? null : ACTIVE.get(hero);
		if ((pilot != null) && !hero.isDead())
		{
			pilot.stop(true);
		}
	}
	
	private static boolean fits(Player p)
	{
		return holds(p) && !p.isProcessingTransaction();
	}

	/** Включать можно, пока герой ничем не занят. Уже включённый пилот своих дел сам не пугается ({@link #mine}). Чужое приглашение в пати, обмен или дружбу управление не снимает: ответить хозяин всё равно не может, запрос истечёт. */
	private static boolean holds(Player p)
	{
		return PhantomHuntersConfig.HUNTER_PILOT && (p.getPvpFlag() == 0) && (p.getKarma() == 0) && !p.isCursedWeaponEquipped()
			&& !p.isInsideZone(ZoneId.PVP) && !OlympiadManager.getInstance().isRegistered(p)
			&& !PhantomAlts.isDriven(p) && !PhantomWatch.hidden(p) && p.isOnline() && !p.isAlikeDead() && !p.isAutoPlaying() && !p.isInOfflineMode() && !p.isInStoreMode() && (p.getActiveTradeList() == null) && !p.isFishing() && !p.isInDuel() && !p.isInSiege() && !p.isMounted() && !p.isRegisteredOnEvent() && !PhantomAlts.unfit(p);
	}

	/** Героя сейчас запишут и уберут из мира, кто бы это ни решил. */
	static void leaving(Player hero)
	{
		final PhantomPilot pilot = ACTIVE.isEmpty() ? null : ACTIVE.get(hero);
		if (pilot != null)
		{
			pilot.stop(false);
		}
	}
	
	/** Герой цел, и смотрит за ним тот же хозяин. */
	private boolean mine(Player p)
	{
		return PhantomHuntersConfig.HUNTER_PILOT && (_client != null) && (_client == p.getClient()) && !_client.isDetached() && (_client.getPlayer() == p) && (World.getPlayer(_session.id) == p) && p.isOnline()
			&& (p.getKarma() == 0) && !p.isCursedWeaponEquipped() && !OlympiadManager.getInstance().isRegistered(p) && !PhantomAlts.isDriven(p) && !PhantomWatch.hidden(p);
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
		// Выход и «в деревню» решает хозяин: управление сперва возвращается ему, и вопрос «продолжить с ИИ» задаётся как обычно.
		if ((packet instanceof Logout) || (packet instanceof RequestRestart) || (hero.isDead() && (packet instanceof RequestRestartPoint)) || !PhantomHuntersConfig.HUNTER_PILOT)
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
		if (looks(packet))
		{
			return false;
		}
		// Своё место клиент знает хуже сервера: принять его — сдёрнуть героя назад.
		if (!((packet instanceof ValidatePosition) || (packet instanceof CannotMoveAnymore) || (packet instanceof StartRotating) || (packet instanceof FinishRotating)))
		{
			hero.sendPacket(ActionFailed.STATIC_PACKET);
		}
		return true;
	}
	
	/** Окна, в которых можно только смотреть, и то, без чего клиент зависнет. */
	private static boolean looks(ClientPacket packet)
	{
		return (packet instanceof Appearing) || (packet instanceof EndScenePlayer) || (packet instanceof RequestNetPing) || (packet instanceof GameGuardReply) || (packet instanceof RequestItemList) || (packet instanceof RequestSkillList) || (packet instanceof RequestSkillCoolTime)
			|| (packet instanceof RequestQuestList) || (packet instanceof RequestShowMiniMap) || (packet instanceof RequestPledgeInfo) || (packet instanceof RequestPledgeMemberList) || (packet instanceof RequestPledgeMemberInfo) || (packet instanceof RequestPledgeCrest)
			|| (packet instanceof RequestAllCastleInfo) || (packet instanceof RequestCursedWeaponLocation) || (packet instanceof RequestFriendList) || (packet instanceof RequestAllyInfo) || (packet instanceof RequestSSQStatus) || (packet instanceof RequestRecipeBookOpen)
			|| (packet instanceof RequestRecipeItemMakeInfo) || (packet instanceof RequestExEnchantSkillInfo) || (packet instanceof RequestExRqItemLink) || (packet instanceof RequestRecordInfo) || (packet instanceof RequestKeyMapping) || (packet instanceof RequestHennaItemList)
			|| (packet instanceof RequestReceivedPostList);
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
			hero.sendMessage(PhantomSpeech.en() ? "Your character now lives on its own: hunts, goes to town, buys supplies. Type .pilot to take control." : "Герой живёт сам: качается, ходит в город, закупается. Введи .pilot, чтобы взять управление.");
			ThreadPool.schedule(this::step, 100);
		}
		catch (RuntimeException e)
		{
			stop(false);
			throw e;
		}
	}

	private void step()
	{
		final Player hero = _session.hero;
		if (ACTIVE.get(hero) != this)
		{
			return;
		}
		try
		{
			if (!mine(hero))
			{
				stop(true);
				return;
			}
			final long now = System.currentTimeMillis();
			if (hero.isTeleporting())
			{
				if (_teleport == 0)
				{
					_teleport = now;
				}
				else if ((now - _teleport) >= TELEPORT_WAIT)
				{
					_teleport = 0;
					hero.onTeleported();
				}
			}
			else
			{
				_teleport = 0;
				if (_session.lock.tryLock())
				{
					try
					{
						if (ACTIVE.get(hero) == this)
						{
							PhantomAltsDriver.live(_session, now);
						}
					}
					finally
					{
						_session.lock.unlock();
					}
				}
				if (_session.drive.giveBack)
				{
					stop(true);
					return;
				}
				tell(hero);
				// Встал — поправить картинку: сам клиент о своём месте серверу сейчас не говорит.
				final boolean moving = hero.isMoving();
				if (_moved && !moving)
				{
					hero.sendPacket(new ValidateLocation(hero));
				}
				_moved = moving;
			}
			ThreadPool.schedule(this::step, 1000);
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomPilot", e);
			stop(true);
		}
	}
	
	/** Дело сменилось — сказать хозяину: иначе стоящий герой не отличается от зависшего. */
	private void tell(Player hero)
	{
		final String doing = PhantomHunterManager.getInstance().guestDoing(hero);
		final long now = System.currentTimeMillis();
		if ((doing != null) && !doing.equals(_doing) && (!doing.replaceAll("\\d+", "").equals(_doing.replaceAll("\\d+", "")) || ((now - _told) >= TELL_COUNT)))
		{
			_told = now;
			_doing = doing;
			hero.sendMessage(doing);
		}
	}
	
	private void stop(boolean notify)
	{
		final Player hero = _session.hero;
		if (!ACTIVE.remove(hero, this))
		{
			return;
		}
		// Начатая мысль доводится до конца: после замка пешка его уже не тронет.
		_session.lock.lock();
		try
		{
			PhantomAltsDriver.release(_session);
			PhantomAltsDriver.halt(hero);
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomPilot.stop", e);
		}
		finally
		{
			_session.lock.unlock();
		}
		if (notify && (_client != null) && (_client == hero.getClient()) && !_client.isDetached())
		{
			hero.sendPacket(ActionFailed.STATIC_PACKET);
			hero.sendPacket(new ValidateLocation(hero));
			hero.sendMessage(PhantomSpeech.en() ? "You are in control." : "Ты снова управляешь героем.");
			if (((System.currentTimeMillis() - _session.since) >= REPORT_AFTER) || PhantomRealQuests.moved(hero, _session.lock))
			{
				PhantomAltsCommand.send(hero, PhantomAltsCommand.report(_session, PhantomAlts.totals(hero)));
			}
		}
	}
}
