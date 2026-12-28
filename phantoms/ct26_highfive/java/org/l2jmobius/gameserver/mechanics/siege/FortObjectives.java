// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.mechanics.siege;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.FortSiegeManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomSpeech;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/** Дополнительные цели осады High Five. Состояние принадлежит одной осаде, не переживает её конец. */
public final class FortObjectives
{
	private static final java.util.Map<FortSiege, FortObjectives> ACTIVE = new java.util.concurrent.ConcurrentHashMap<>();

	private static volatile boolean _enabled;

	public static void configure(boolean enabled)
	{
		_enabled = enabled;
	}

	public static boolean enabled()
	{
		return _enabled;
	}

	public enum Duty { NORMAL, STRIKE, POST, LEAVE, WAIT }

	public static Npc captain(FortSiege siege)
	{
		final FortObjectives game = ACTIVE.get(siege);
		return (game == null) || game._closed || game._power.won() ? null : game._captain;
	}

	/** При выключенном ключе и после открытия штаба действует прежняя тактика. */
	public static Duty duty(FortSiege siege, boolean attacker, boolean post)
	{
		final FortObjectives game = ACTIVE.get(siege);
		if ((game == null) || game._closed || game._power.won())
		{
			return Duty.NORMAL;
		}
		final Unit cap = game._captain;
		if ((cap != null) && (cap.isDead() || !cap.isSpawned()))
		{
			return attacker ? Duty.LEAVE : Duty.NORMAL;
		}
		if ((cap != null) && !attacker)
		{
			return Duty.STRIKE;
		}
		if (attacker && (cap != null) && post)
		{
			return Duty.POST;
		}
		return attacker && siege.getCommanders().isEmpty() && !game._power.off() ? Duty.WAIT : Duty.NORMAL;
	}
	// По fortress_id в stats/npcs. У больших фортов за 17 номеров до капитана идёт Main Machine.
	private static final int[] CAPTAINS = {35686, 35724, 35755, 35793, 35824, 35855, 35893, 35924, 35962, 36000, 36031, 36069, 36107, 36138, 36169, 36207, 36245, 36283, 36314, 36352, 36390};
	private static final Logger LOGGER = Logger.getLogger(FortObjectives.class.getName());

	private enum Kind { MAIN, BACKUP, PANEL, CAPTAIN }

	private final FortSiege _siege;
	private final Fort _fort;
	private final Runnable _flags;
	private final List<Unit> _units = new ArrayList<>();
	private final List<Door> _doors = new ArrayList<>();
	private final List<Spawn> _replaced = new ArrayList<>();
	private FortPower _power;
	private Unit _captain;
	private int _card;
	private ScheduledFuture<?> _timer;
	private int _round;
	private volatile boolean _closed;

	private FortObjectives(FortSiege siege, Runnable flags)
	{
		_siege = siege;
		_fort = siege.getFort();
		_flags = flags;
	}

	/** Неполный датапак не должен оставить форт без возможности победить. */
	static FortObjectives start(FortSiege siege, Runnable flags)
	{
		final FortObjectives game = new FortObjectives(siege, flags);
		try
		{
			game.prepare();
			ACTIVE.put(siege, game);
			return game;
		}
		catch (RuntimeException e)
		{
			game.close();
			LOGGER.log(Level.WARNING, "Fort " + game._fort.getResidenceId() + ": using standard siege", e);
			return null;
		}
	}

	private void prepare()
	{
		final int id = _fort.getResidenceId();
		final int captain = CAPTAINS[id - 101];
		final List<Spawn> guards = _siege.getSiegeGuardManager().getSiegeGuardSpawn().get(id);
		int count = 0;
		if (_fort.getFortType() != 0)
		{
			final int main = captain - 17;
			int machines = 0;
			for (Spawn spawn : guards)
			{
				final int offset = spawn.getId() - main;
				if ((offset < 0) || (offset > 2))
				{
					continue;
				}
				final Kind kind = switch (offset)
				{
					case 0 -> Kind.MAIN;
					case 1 -> Kind.BACKUP;
					default -> Kind.PANEL;
				};
				final Unit unit = new Unit(spawn.getId(), kind, count);
				_replaced.add(spawn);
				if (kind == Kind.PANEL)
				{
					final var params = unit.getTemplate().getParameters();
					_card = params.getInt("DoorKey");
					final String first = params.getString("DoorName1");
					final String second = params.getString("DoorName2");
					for (Door door : _fort.getDoors())
					{
						if (first.equals(door.getDoorName()) || second.equals(door.getDoorName()))
						{
							_doors.add(door);
						}
					}
				}
				else if (kind == Kind.BACKUP)
				{
					count++;
				}
				else
				{
					machines++;
				}
			}
			if ((machines != 1) || (count == 0) || (_doors.size() != 2) || (_card <= 0))
			{
				throw new IllegalStateException("Incomplete control room");
			}
		}
		_power = new FortPower(count, Rnd.get(100, 999));
		if (_fort.getOwnerClan() != null)
		{
			_captain = new Unit(captain, Kind.CAPTAIN, 0);
			final var params = _captain.getTemplate().getParameters();
			_captain.place(params.getInt("x0"), params.getInt("y0"), params.getInt("z0"), 0);
		}
		for (int i = 0; i < _replaced.size(); i++)
		{
			final Spawn spawn = _replaced.get(i);
			_units.get(i).place(spawn.getX(), spawn.getY(), spawn.getZ(), spawn.getHeading());
		}
	}

	boolean off()
	{
		return _power.off();
	}

	/** Штатный спавн пропускает только три типа, которым уже созданы интерактивные замены. */
	boolean replaces(Spawn spawn)
	{
		return _replaced.stream().anyMatch(original -> original == spawn);
	}

	/** Как первая павшая казарма, так и отключённый первым пункт начинают общий отсчёт. */
	void progress()
	{
		if (_closed || _power.won())
		{
			return;
		}
		if (_power.win(_siege.getCommanders().isEmpty(), (_captain == null) || (_captain.isSpawned() && !_captain.isDead())))
		{
			cancel();
			_flags.run();
			return;
		}
		if ((_captain != null) && _captain.isDead())
		{
			_siege.announceToPlayer(new SystemMessage(text("Капитан погиб. Штаб останется закрытым.", "The captain has fallen. Headquarters will stay closed.")));
		}
		else if (_siege.getCommanders().isEmpty() && !_power.off())
		{
			_siege.announceToPlayer(new SystemMessage(text("Все казармы взяты. Осталось отключить питание в пункте управления.", "All camps taken. Cut the power in the control room.")));
		}
		else
		{
			_siege.announceToPlayer(new SystemMessage(SystemMessageId.THE_BARRACKS_HAVE_BEEN_SEIZED));
		}
		if (_timer == null)
		{
			final int round = _round;
			_timer = ThreadPool.schedule(() ->
			{
				synchronized (_siege)
				{
					if (!_closed && (round == _round) && _siege.isInProgress() && !_power.won())
					{
						_siege.resetSiege();
						_siege.announceToPlayer(new SystemMessage(SystemMessageId.THE_BARRACKS_FUNCTION_HAS_BEEN_RESTORED));
					}
				}
			}, FortSiegeManager.getInstance().getCountDownLength() * 60000L);
		}
	}

	private void cancel()
	{
		_round++;
		if (_timer != null)
		{
			_timer.cancel(false);
			_timer = null;
		}
	}

	/** Пульт стоит снаружи. До закрытия дверей выводим к нему стоящих на ярусе главной машины. */
	private void clearRoom()
	{
		if (!_power.open())
		{
			return;
		}
		final Unit panel = _units.stream().filter(u -> u._kind == Kind.PANEL).findFirst().orElse(null);
		final Unit main = _units.stream().filter(u -> u._kind == Kind.MAIN).findFirst().orElse(null);
		if ((main != null) && (panel != null))
		{
			for (Player player : World.getVisibleObjectsInRange(main, Player.class, 520))
			{
				if ((Math.abs(player.getZ() - main.getZ()) <= 110) && !player.isTeleporting())
				{
					player.teleToLocation(panel.getLocation(), false);
				}
			}
		}
	}

	void reset()
	{
		cancel();
		clearRoom();
		_power.reset(Rnd.get(100, 999));
		for (Unit unit : _units)
		{
			if (unit._kind == Kind.BACKUP)
			{
				unit.setCurrentHp(unit.getMaxHp());
				unit.broadcastInfo();
			}
		}
	}

	void close()
	{
		_closed = true;
		ACTIVE.remove(_siege, this);
		cancel();
		if (_power != null)
		{
			clearRoom();
		}
		for (Unit unit : _units)
		{
			if (unit.isSpawned())
			{
				unit.deleteMe();
			}
		}
	}

	private static String text(String ru, String en)
	{
		return PhantomSpeech.en() ? en : ru;
	}

	private final class Unit extends Npc
	{
		private final Kind _kind;
		private final int _number;

		Unit(int id, Kind kind, int number)
		{
			super(id);
			_kind = kind;
			_number = number;
			_units.add(this);
		}

		void place(int x, int y, int z, int heading)
		{
			setCurrentHpMp(getMaxHp(), getMaxMp());
			setHeading(heading);
			setImmobilized(true);
			setInvul((_kind == Kind.MAIN) || (_kind == Kind.PANEL));
			spawnMe(x, y, z);
			setRandomWalking(false);
		}

		@Override
		public boolean doDie(Creature killer)
		{
			synchronized (_siege)
			{
				if (!super.doDie(killer))
				{
					return false;
				}
				if ((_kind == Kind.CAPTAIN) && !_closed && !_power.won())
				{
					_siege.announceToPlayer(new SystemMessage(text("Капитан наёмников погиб. В этой осаде флагов не будет.", "The mercenary captain has fallen. No flags will appear in this siege.")));
				}
				return true;
			}
		}

		@Override
		public boolean isAutoAttackable(Creature attacker)
		{
			final Player player = attacker == null ? null : attacker.asPlayer();
			if ((player == null) || _closed || !_siege.isInProgress() || _power.won() || isDead())
			{
				return false;
			}
			if (_kind == Kind.CAPTAIN)
			{
				return _siege.checkIsDefender(player.getClan());
			}
			return (_kind == Kind.BACKUP) && (getCurrentHp() > (getMaxHp() * FortPower.LOW)) && _siege.checkIsAttacker(player.getClan());
		}

		@Override
		public void reduceCurrentHp(double amount, Creature attacker, boolean awake, boolean dot, Skill skill)
		{
			synchronized (_siege)
			{
				if (!isAutoAttackable(attacker))
				{
					return;
				}
				// Даже сильный удар оставляет рубильник целым, чтобы кузнец мог его отключить.
				if (_kind == Kind.BACKUP)
				{
					amount = Math.min(amount, getCurrentHp() - 2);
				}
				super.reduceCurrentHp(amount, attacker, awake, dot, skill);
				if ((_kind == Kind.BACKUP) && (getCurrentHp() <= (getMaxHp() * FortPower.LOW)))
				{
					getStatus().stopHpMpRegeneration();
					broadcastInfo();
				}
			}
		}

		@Override
		public void showChatWindow(Player player)
		{
			onBypassFeedback(player, "");
		}

		@Override
		public void onBypassFeedback(Player player, String command)
		{
			synchronized (_siege)
			{
				if (_closed || !_siege.isInProgress() || _power.won() || !isSpawned() || isDead() || !canInteract(player) || !GeoEngine.getInstance().canSeeTarget(player, this))
				{
					return;
				}
				if (_kind == Kind.CAPTAIN)
				{
					player.sendMessage(text("Капитана нужно защищать до захвата всех казарм.", "Protect the captain until all camps are taken."));
					return;
				}
				if (!_siege.checkIsAttacker(player.getClan()))
				{
					return;
				}
				final PlayerClass job = player.getPlayerClass();
				final String body = interact(player, command, (job == PlayerClass.WARSMITH) || (job == PlayerClass.MAESTRO));
				final NpcHtmlMessage html = new NpcHtmlMessage(getObjectId());
				html.setHtml("<html><body>" + body + "</body></html>");
				player.sendPacket(html);
			}
		}

		private String link(String command, String title)
		{
			return "<br><a action=\"bypass -h npc_" + getObjectId() + "_" + command + "\">" + title + "</a>";
		}

		private String interact(Player player, String command, boolean smith)
		{
			if (_kind == Kind.BACKUP)
			{
				if ("cut".equals(command))
				{
					_power.cut(_number, smith, getCurrentHp() / getMaxHp());
				}
				if (_power.down(_number))
				{
					return text("Питание отключено. Фрагмент кода ", "Power off. Code fragment ") + _power.hint(_number % 3, smith);
				}
				return smith ? text("Сначала повреди блок до четверти HP.", "Damage the unit to 25% HP first.") + link("cut", text("Отключить", "Shut down")) : text("Нужен кузнец или мастер.", "A Warsmith or Maestro is required.");
			}
			if (_kind == Kind.PANEL)
			{
				if (_power.remaining() != 0)
				{
					return text("Осталось резервных блоков ", "Backup units left ") + _power.remaining();
				}
				if ("unlock".equals(command) && (_power.enter(() -> player.destroyItemByItemId(ItemProcessType.FEE, _card, 1, this, true)) == FortPower.Result.OPEN))
				{
					_doors.forEach(Door::openMe);
				}
				return _power.open() ? text("Путь открыт. Код ", "Door open. Code ") + _power.hint(2, smith) : text("Карта у гномов-артиллеристов.", "Get a card from a Dwarven Gunnery Sergeant.") + link("unlock", text("Использовать карту", "Use card"));
			}
			if (_power.off())
			{
				return text("Главное питание отключено.", "Main power off.");
			}
			if (!_power.open())
			{
				return text("Открой дверь картой.", "Use the card at the door first.");
			}
			String note = "";
			if (command.startsWith("code "))
			{
				switch (_power.type(command.substring(5).trim(), System.currentTimeMillis()))
				{
					case OFF ->
					{
						progress();
						return text("Главное питание отключено.", "Main power off.");
					}
					case LOCKED -> note = text("Блокировка на минуту.", "Locked for one minute.");
					case WRONG -> note = text("Неверный код.", "Wrong code.");
					default -> { return text("Отключено.", "Offline."); }
				}
			}
			return note + "<br>" + text("Введи три цифры с блоков и панели у двери.", "Enter three digits from the backup units and door panel.") + (smith ? " " + _power.hint(0, true) : "") + "<br><edit var=\"pin\" width=60 height=15>" + link("code $pin", text("Отключить", "Shut down"));
		}
	}
}
