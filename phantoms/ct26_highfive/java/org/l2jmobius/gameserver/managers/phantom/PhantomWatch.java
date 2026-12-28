// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.mechanics.olympiad.OlympiadManager;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterManager.HunterView;
import org.l2jmobius.gameserver.network.clientpackets.*;
import org.l2jmobius.gameserver.network.serverpackets.*;

/** Камера H5. Владельцем соединения и сумки всегда остаётся исходный герой. */
public final class PhantomWatch
{
	private static final Logger LOG = Logger.getLogger(PhantomWatch.class.getName());
	private static final Map<Player, PhantomWatch> ACTIVE = new ConcurrentHashMap<>();
	private final Player _viewer;
	private volatile Player _pawn;
	private final Location _home;
	private final GameClient _client;
	private long _next;
	private long _update;
	private boolean _panel = true;

	private PhantomWatch(Player viewer)
	{
		_viewer = viewer;
		_client = viewer.getClient();
		_home = new Location(viewer);
	}

	public static Location origin(Player hero, Location alt)
	{
		final PhantomWatch session = ACTIVE.isEmpty() ? null : ACTIVE.get(hero);
		return session == null ? alt : session._home;
	}

	public static void disconnected(GameClient client)
	{
		final Player viewer = client.getPlayer();
		final PhantomWatch session = viewer == null ? null : ACTIVE.get(viewer);
		if ((session != null) && (session._client == client))
		{
			// При обрыве штатный выход использует сохранённую _lastLoc. Телепорт в мёртвый клиент не посылаем.
			synchronized (session)
			{
				ACTIVE.remove(viewer,session);
			}
		}
	}

	public static boolean hidden(Object actor)
	{
		return !ACTIVE.isEmpty() && (actor instanceof Player) && ACTIVE.containsKey(actor);
	}

	public static Collection<Player> participants(Collection<Player> all)
	{
		return ACTIVE.isEmpty() ? all : all.stream().filter(p -> !hidden(p)).toList();
	}

	private static boolean allowed(Player viewer)
	{
		return PhantomHuntersConfig.HUNTER_WATCH && (!PhantomHuntersConfig.HUNTER_WATCH_GM || viewer.isGM());
	}

	private static String text(String ru, String en)
	{
		return PhantomSpeech.en() ? en : ru;
	}

	private static boolean safe(Player p)
	{
		return p.isOnline() && !p.isInOfflineMode() && !p.isAlikeDead() && !p.inObserverMode() && !p.isInCombat() && !p.isCastingNow() && !p.isTeleporting() && !p.isInStoreMode() && !p.isInParty() && !p.isInDuel() && !p.isOnEvent() && !p.isRegisteredOnEvent() && !p.isInSiege() && !p.isInOlympiadMode() && !OlympiadManager.getInstance().isRegistered(p) && !p.isProcessingRequest() && !p.isProcessingTransaction() && !p.isJailed() && !p.isFishing() && !p.isMounted() && !p.isInVehicle() && !p.isParalyzed() && !p.isSitting() && !p.hasSummon() && !p.hasPet() && !p.isAutoPlaying() && (p.getInstanceId() == 0) && p.isInsideZone(ZoneId.PEACE) && !PhantomAlts.isDriven(p) && !PhantomPilot.active(p);
	}

	/** До runImpl. Кнопки только из фиксированного списка, объект берём из сеанса. */
	public static boolean consume(Player viewer, ClientPacket packet, String message)
	{
		if (PhantomHuntersConfig.HUNTER_THREADS && (packet instanceof Say2) && (message != null) && (message.equals(".threads") || message.startsWith(".threads ")))
		{
			PhantomThreads.show(viewer,message.substring(8).strip());
			return true;
		}
		final PhantomWatch session = ACTIVE.isEmpty() ? null : ACTIVE.get(viewer);
		final boolean command = (packet instanceof Say2) && (message != null) && (message.equals(".watch") || message.startsWith(".watch "));
		if ((session == null) && !command)
		{
			return false;
		}
		if (command)
		{
			final String name = message.substring(6).trim();
			if (name.isEmpty() && (session != null))
			{
				session.finish();
			}
			else if (allowed(viewer) && (name.length() <= 32))
			{
				synchronized (ACTIVE)
				{
					if (session != ACTIVE.get(viewer))
					{
						return true;
					}
					if ((session == null) && !safe(viewer))
					{
						viewer.sendMessage(text("Нужен мирный город. Заверши дела, выйди из группы и убери питомца.", "Stand idle in town, solo, without a pet."));
						return true;
					}
					final PhantomWatch watch = session == null ? new PhantomWatch(viewer) : session;
					watch.select(name, false);
				}
			}
			else
			{
				viewer.sendMessage(text("Наблюдение недоступно. Проверь HunterWatch и права GM.", "Observation unavailable. Check HunterWatch and GM access."));
			}
			return true;
		}
		if ((packet instanceof Logout) || (packet instanceof RequestRestart) || (packet instanceof ObserverReturn))
		{
			session.finish();
			return packet instanceof ObserverReturn;
		}
		if ((packet instanceof RequestBypassToServer) && (message != null) && message.startsWith("watch "))
		{
			session.button(message.substring(6));
		}
		if ((packet instanceof Appearing) || (packet instanceof RequestNetPing) || (packet instanceof GameGuardReply))
		{
			return false;
		}
		viewer.sendPacket(ActionFailed.STATIC_PACKET);
		return true;
	}

	private static int interest(Player p)
	{
		if (p.isDead())
		{
			return 0;
		}
		if (p.isInsideZone(ZoneId.SIEGE) || (PhantomRaid.getInstance().raidOf(p) != null))
		{
			return 4;
		}
		if (p.getTarget() instanceof Player other && PhantomRelations.getInstance().isEnemy(p, other))
		{
			return 3;
		}
		return p.isInCombat() ? 2 : p.isMoving() ? 1 : 0;
	}

	private synchronized void select(String name, boolean live)
	{
		if ((System.currentTimeMillis() < _next) || !allowed(_viewer))
		{
			return;
		}
		_next = System.currentTimeMillis() + 600;
		final List<Player> rows = PhantomHunterManager.getInstance().views().stream().map(v -> v.player).filter(p -> (p.getInstanceId() == 0) && p.isSpawned() && !p.isTeleporting()).sorted(Comparator.comparing(Player::getName)).toList();
		final Player next;
		if (!name.isEmpty())
		{
			next = rows.stream().filter(p -> p.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
		}
		else if (live)
		{
			next = rows.stream().filter(p -> p != _pawn).max(Comparator.comparingInt(PhantomWatch::interest)).orElse(null);
		}
		else
		{
			next = rows.isEmpty() ? null : rows.get((rows.indexOf(_pawn) + 1) % rows.size());
		}
		if (next == null)
		{
			_viewer.sendMessage(text("Сейчас такой пешки нет в открытом мире.", "No such hunter in the open world."));
			return;
		}
		final boolean first = _pawn == null;
		_pawn = next;
		_panel = true;
		_update = 0;
		if (first)
		{
			PhantomHunterManager.cameras = ACTIVE::size;
			PhantomFarLife.filming = () -> !ACTIVE.isEmpty();
			PhantomFarLife.camera = player -> !ACTIVE.isEmpty() && ACTIVE.values().stream().anyMatch(w -> w._pawn == player);
			if (ACTIVE.putIfAbsent(_viewer, this) != null)
			{
				return;
			}
			try
			{
				synchronized (_viewer)
				{
					_viewer.stopMove(null);
					_viewer.store(true);
					_viewer.enterObserverMode(next.getLocation());
				}
				ThreadPool.schedule(this::follow, 500);
			}
			catch (RuntimeException e)
			{
				finish();
				throw e;
			}
		}
	}

	private synchronized void follow()
	{
		if (ACTIVE.get(_viewer) != this)
		{
			return;
		}
		try
		{
			if (!allowed(_viewer) || !_viewer.inObserverMode() || (_viewer.getClient() == null) || _viewer.getClient().isDetached() || !_viewer.isOnline() || !_viewer.isInvul() || !_viewer.isInvisible() || (_pawn.getInstanceId() != 0) || (World.getPlayer(_pawn.getObjectId()) != _pawn) || PhantomManager.getInstance().isSecret(_pawn) || !PhantomHunterManager.getInstance().isHunter(_pawn))
			{
				finish();
				return;
			}
			if (!_viewer.isTeleporting() && !_pawn.isTeleporting() && _pawn.isSpawned())
			{
				final double distance = _viewer.calculateDistance3D(_pawn);
				if (distance > 900)
				{
					_viewer.sendPacket(new ObservationMode(_pawn.getLocation()));
					_viewer.teleToLocation(_pawn.getLocation(), false);
				}
				else if (distance > 45)
				{
					_viewer.setXYZ(_pawn.getX(), _pawn.getY(), _pawn.getZ());
					_viewer.sendPacket(new MoveToPawn(_viewer, _pawn, 40));
					_viewer.sendPacket(new ObservationMode(_pawn.getLocation()));
				}
				if (_panel && (System.currentTimeMillis() >= _update))
				{
					render();
					_update = System.currentTimeMillis() + 5000;
				}
			}
			ThreadPool.schedule(this::follow, 500);
		}
		catch (RuntimeException e)
		{
			LOG.log(Level.WARNING, "PhantomWatch", e);
			finish();
		}
	}

	private synchronized void finish()
	{
		if (ACTIVE.get(_viewer) != this)
		{
			return;
		}
		synchronized (_viewer)
		{
			try
			{
				if (_viewer.inObserverMode() && (_viewer.getClient() != null) && !_viewer.getClient().isDetached() && (World.getPlayer(_viewer.getObjectId()) == _viewer))
				{
					_viewer.leaveObserverMode();
					_viewer.sendPacket(ActionFailed.STATIC_PACKET);
				}
			}
			finally
			{
				ACTIVE.remove(_viewer, this);
			}
		}
	}

	private synchronized void button(String action)
	{
		if ((ACTIVE.get(_viewer) != this) || !allowed(_viewer) || !_viewer.inObserverMode() || (PhantomHunterManager.getInstance().watched(_pawn) == null))
		{
			finish();
			return;
		}
		switch (action)
		{
			case "next" -> select("", false);
			case "live" -> select("", true);
			case "stop" -> finish();
			case "bag" -> _viewer.sendPacket(new GMViewItemList(_pawn));
			case "skills" -> _viewer.sendPacket(new GMViewSkillInfo(_pawn));
			case "stats" -> _viewer.sendPacket(new GMViewCharacterInfo(_pawn));
			case "quests" -> _viewer.sendPacket(new GmViewQuestInfo(_pawn));
			case "panel" -> { _panel = !_panel; render(); }
		}
	}

	private static String link(String key, String label)
	{
		return "<a action=\"bypass -h watch " + key + "\">" + label + "</a> ";
	}

	private static String escape(String value)
	{
		return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	private void render()
	{
		final var manager = PhantomHunterManager.getInstance();
		final HunterView v = manager.watched(_pawn);
		if (v == null)
		{
			finish();
			return;
		}
		final var mood = manager.mood(_pawn);
		final var target = _pawn.getTarget();
		final String plan = manager.watchPlan(_pawn);
		final StringBuilder sb = new StringBuilder("<html><body><center><font color=LEVEL>");
		sb.append(escape(_pawn.getName())).append(" / ").append(_pawn.getLevel()).append(" / ").append(v.phase).append("</font><br1>");
		sb.append("HP ").append((int) _pawn.getCurrentHp()).append("/").append(_pawn.getMaxHp()).append("   MP ").append((int) _pawn.getCurrentMp()).append("/").append(_pawn.getMaxMp()).append("</center><br>");
		String subject = "-";
		if (target != null)
		{
			final String name = String.valueOf(target.getName());
			final boolean secret = target.isInvisible() || PhantomBiography.hidden(name) || PhantomBiography.hiddenText(name) || ((target instanceof Player p) && PhantomManager.getInstance().isSecret(p));
			subject = secret ? text("кто-то","someone") : escape(name);
		}
		sb.append(text("Цель ", "Target ")).append(subject);
		sb.append(" / ").append(_pawn.getAI().getIntention()).append("<br1>");
		if (mood != null)
		{
			sb.append(escape(text(mood.getWord(), mood.getKey()))).append("<br1>");
		}
		sb.append(escape(plan.substring(0, Math.min(500, plan.length())))).append("<br>");
		final String quest = PhantomRealQuests.note(_pawn);
		if (!quest.isEmpty())
		{
			sb.append(text("Квест ", "Quest ")).append(escape(quest)).append("<br>");
		}
		if (v.professionDue > 0)
		{
			sb.append(text("До профессии ", "Class change shortfall ")).append(v.professionDue).append("<br>");
		}
		sb.append("<center>").append(link("bag", text("Сумка", "Bag"))).append(link("skills", text("Умения", "Skills"))).append(link("stats", text("Герой", "Stats"))).append(link("quests", text("Задания", "Quests"))).append("<br>");
		sb.append(link("next", text("Следующая", "Next"))).append(link("live", text("Где бой?", "Action"))).append("<br>");
		sb.append(link("panel", _panel ? text("Пауза окна", "Pause panel") : text("Обновлять", "Resume"))).append(link("stop", text("Вернуться", "Return")));
		_viewer.sendPacket(new NpcHtmlMessage(sb.append("</center></body></html>").toString()));
	}
}
