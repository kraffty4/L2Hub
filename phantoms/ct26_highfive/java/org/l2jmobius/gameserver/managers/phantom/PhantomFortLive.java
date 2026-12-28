// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ScheduledFuture;
import java.util.logging.Level;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.FortSiege;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.RadarControl;

/**
 * Самопроверка {@code HuntersSelfTest = FORTLIVE} (раздел 4.245): штурм, где клан ведёт живой игрок. Ждёт первого, кто войдёт в мир, поднимает и одевает его, собирает ему клан из напарников и отпускает:
 * к торговцу он идёт сам, лагерь ставит сам, флаг тоже. Живого не телепортируют. Персонаж живого меняется насовсем — только на копии базы.
 */
final class PhantomFortLive extends PhantomFortTest
{
	private static final long SECOND = 1000;
	/** Столько ждут живого, а после боя — следующей записи. */
	private static final long PATIENCE = 3600000;
	/** Не записался сам за столько — записывает проверка. */
	private static final long HELP = 900000;
	/** Вместо часа до боя. */
	private static final long WAIT = 300000;
	private static final long POINT = 10000;
	private static final int CLAN_LEVEL = 5;
	private static final long PURSE = 10000000;
	/** Три лагеря: свой, разрушенный и второй заход. */
	private static final int GEMS = 900;
	private static final int[] POTIONS = { 1539, 728 };
	private static final int DOSES = 200;

	/** Живой: после перезахода это уже другой {@link Player}. */
	private int _leader;
	private long _pointAt;
	private boolean _dead;
	private int _falls;
	/** Чем он занимался: занятие → сколько секунд. */
	private final Map<String, Integer> _deeds = new TreeMap<>();

	private PhantomFortLive()
	{
		super("FORTLIVE");
	}

	static void start()
	{
		ThreadPool.execute(() -> new PhantomFortLive().run());
	}

	@Override
	List<Player> people()
	{
		final List<Player> people = new ArrayList<>(_team.keySet());
		final Player leader = leader();
		if (leader != null)
		{
			people.add(leader);
		}
		return people;
	}

	/** Весь бой до конца: час и запас. */
	@Override
	long window()
	{
		return PATIENCE + WAIT;
	}

	private Player leader()
	{
		return World.getPlayer(_leader);
	}

	@Override
	void run()
	{
		final boolean was = PhantomHuntersConfig.HUNTER_FORTS;
		ScheduledFuture<?> driver = null;
		Clan clan = null;
		Fort fort = null;
		boolean made = false;
		int battles = 0;
		int taken = 0;
		try
		{
			if (!copy(DatabaseConfig.DATABASE_URL))
			{
				_wrong.add("not a copy of the base, this test changes the living player for good");
				return;
			}
			_forts._test = true;
			PhantomHuntersConfig.HUNTER_FORTS = true;
			final Player living = arrival();
			if (living == null)
			{
				_wrong.add("nobody came in an hour");
				return;
			}
			_leader = living.getObjectId();
			final Npc merchant = freeMerchant();
			if (merchant == null)
			{
				_wrong.add("no free small fortress with a merchant");
				return;
			}
			made = living.getClan() == null;
			outfit(living);
			clan = clan(living);
			if (clan == null)
			{
				_wrong.add("no clan for " + living.getName());
				return;
			}
			crew(merchant.getLocation());
			for (Player player : _team.keySet())
			{
				PhantomCompat.joinClan(living, player, 0);
			}
			money();
			LOGGER.info(_tag + "leader " + living.getName() + ", level " + living.getLevel() + " " + living.getPlayerClass() + (living.isGM() ? ", GM" : "") + (living.isInvisible() ? ", INVISIBLE" : "") + (living.isInvul() ? ", INVULNERABLE" : "") + ", clan " + clan.getName() + " of " + clan.getMembersCount() + ", level " + clan.getLevel() + ", " + _team.size() + " fighters at " + merchant.getFort().getName() + ".");
			if (_team.size() < FEWEST)
			{
				_wrong.add("needs " + FEWEST + " free fighters, found " + _team.size());
				return;
			}
			greet(living, clan, merchant);
			driver = ThreadPool.scheduleAtFixedRate(this::drive, STEP, STEP);
			while ((fort = registration(clan, battles == 0 ? merchant : null)) != null)
			{
				if (!countdown(fort, clan))
				{
					tell("Запись отменена. Запишешься снова — начнём сначала.", "The registration is cancelled. Sign up again and we start over.");
					continue;
				}
				battles++;
				taken += battle(fort, clan) ? 1 : 0;
				release(fort, clan);
				tell("Форт снова ничей, торговец на месте. Хочешь ещё раз — запиши клан снова, у тебя час.", "The fortress is free again and the merchant is back. For another try sign up again, you have an hour.");
			}
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, _tag + "failed.", e);
		}
		finally
		{
			if (fort != null)
			{
				release(fort, clan);
			}
			if (driver != null)
			{
				driver.cancel(false);
			}
			PhantomHuntersConfig.HUNTER_FORTS = was;
			_forts._test = false;
			if ((clan != null) && made)
			{
				ClanTable.getInstance().destroyClan(clan.getId());
			}
			else if (clan != null)
			{
				for (Player player : _team.keySet())
				{
					clan.removeClanMember(player.getObjectId(), 0);
				}
			}
			dismiss();
			LOGGER.info(_tag + "done, battles " + battles + ", taken " + taken + ", " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	// ---------- До боя ----------

	/** Первый живой в мире, кто бы это ни был. Пешку узнают по учётке: в списке фантомов она появляется чуть позже, чем в мире. */
	private Player arrival() throws InterruptedException
	{
		final long since = System.currentTimeMillis();
		long reported = since;
		LOGGER.info(_tag + "waits for a living player.");
		while ((System.currentTimeMillis() - since) < PATIENCE)
		{
			final Player living = World.getPlayers().stream().filter(player -> !PhantomManager.isPhantomAccount(player) && player.isOnline() && !player.isInOfflineMode() && !player.isTeleporting()).findFirst().orElse(null);
			if (living != null)
			{
				// Клиент ещё рисует мир.
				Thread.sleep(10 * SECOND);
				if (World.getPlayer(living.getObjectId()) == living)
				{
					return living;
				}
			}
			reported = minute(reported, "still nobody, " + ((System.currentTimeMillis() - since) / 60000) + " min");
			Thread.sleep(SECOND);
		}
		return null;
	}

	private long minute(long reported, String what)
	{
		final long now = System.currentTimeMillis();
		if ((now - reported) < REPORT)
		{
			return reported;
		}
		LOGGER.info(_tag + what + ".");
		return now;
	}

	private void outfit(Player living)
	{
		final int own = living.getPlayerClass().getId();
		final PhantomTemplate template = PhantomData.getInstance().getTemplates().stream().filter(one -> (one.getProfession() == null) && !one.isReaper() && Arrays.stream(one.getClasses()).anyMatch(id -> id == own) && (one.getGear(LEVEL) != null)).findFirst().orElse(null);
		if (template == null)
		{
			note(false, "no outfit for class " + living.getPlayerClass());
		}
		else
		{
			PhantomOutfit.guest(living, template, LEVEL);
		}
		PhantomCompat.addAdena(living, ItemProcessType.REWARD, PURSE, living, true);
		PhantomCompat.addItem(living, ItemProcessType.REWARD, GEMSTONE_C, GEMS, null);
		for (int potion : POTIONS)
		{
			PhantomCompat.addItem(living, ItemProcessType.REWARD, potion, DOSES, null);
		}
		final int ammo = PhantomHunterOutfit.ammoId(living);
		if (ammo > 0)
		{
			PhantomCompat.addItem(living, ItemProcessType.REWARD, ammo, DOSES * 20, null);
		}
		living.sendSkillList();
		living.broadcastUserInfo();
	}

	private static Clan clan(Player living)
	{
		if (living.getClan() == null)
		{
			living.setClanCreateExpiryTime(0);
			ClanTable.getInstance().createClan(living, name());
		}
		final Clan clan = living.getClan();
		if (clan == null)
		{
			return null;
		}
		if (clan.getLeaderId() != living.getObjectId())
		{
			clan.setNewLeader(clan.getClanMember(living.getObjectId()));
		}
		if (clan.getLevel() < CLAN_LEVEL)
		{
			clan.changeLevel(CLAN_LEVEL);
		}
		return clan;
	}

	private void greet(Player living, Clan clan, Npc merchant)
	{
		final String fort = merchant.getFort().getName();
		final String town = MapRegionData.getInstance().getClosestTownName(merchant);
		tell("Проверка штурма. Ты глава клана " + clan.getName() + ", с тобой " + _team.size() + " бойцов. Ты поднят до " + living.getLevel() + "-го и одет, в сумке адена, банки и самоцветы C на лагерь.", "Fortress test. You lead clan " + clan.getName() + ", " + _team.size() + " fighters are with you. You are level " + living.getLevel() + " and geared, with adena, potions and Gemstones C for the camp.");
		tell("Доберись до форта " + fort + " (ближний город " + town + ", метка на карте) и запиши клан у Suspicious Merchant. Годится и любой другой форт с торговцем. Не успеешь за 15 минут — запишу я.", "Get to " + fort + " Fortress (closest town " + town + ", marked on the map) and sign the clan up at the Suspicious Merchant. Any other fortress with a merchant will do. If you don't make it in 15 minutes, I will.");
		tell("Бой начнётся через 5 минут после записи. До начала стой снаружи со своими: там тебя обкастуют, а тех, кто внутри, сервер отправит в город.", "The battle starts 5 minutes after that. Until then stay outside with your people: they will buff you, and whoever is inside gets sent to town.");
		tell("Начался бой — шагни на поле и поставь лагерь: погибшие будут вставать в нём.", "Once it starts, step onto the field and set up the camp: the fallen will rise there.");
		tell("Командуй в клан-чат: «собрались», «на командира», «отходим», «за мной». Молчишь — воюют сами. В свою пати бойцов не зови: в ней они идут за тобой, а стражу не бьют.", "Give orders in clan chat: \"gather\", \"attack\", \"retreat\", \"follow me\". Say nothing and they fight on their own. Don't invite them to your party: there they only follow you and ignore the guards.");
		if (org.l2jmobius.gameserver.mechanics.siege.FortObjectives.enabled())
		{
			tell("В занятом форте защити капитана наёмников, иначе флагов не будет. В большом форте захвати казармы и отключи питание с кузнецом.", "Protect the mercenary captain in an occupied fort or there will be no flags. In a large fort take the camps and cut power with a Warsmith.");
		}
		tell("Когда откроется штаб — возьми флаг в штабе и поставь на флагшток на крыше, это 3 минуты. Поставить может только глава, то есть ты.", "When headquarters opens, take the flag in the headquarters and plant it on the roof, it takes 3 minutes. Only the leader can, that is you.");
		mark(merchant.getLocation());
	}

	private void tell(String ru, String en)
	{
		final Player leader = leader();
		if ((leader != null) && !_team.isEmpty())
		{
			final Player voice = _team.keySet().iterator().next();
			leader.sendPacket(new CreatureSay(voice, ChatType.WHISPER, voice.getName(), PhantomSiege.en() ? en : ru));
		}
	}

	private void mark(Location at)
	{
		final Player leader = leader();
		if (leader != null)
		{
			leader.sendPacket(new RadarControl(0, 1, at.getX(), at.getY(), at.getZ()));
		}
	}

	/**
	 * Ждёт записи клана на любой форт.
	 * @param merchant у кого записать самим, если живой не успел; {@code null} — сами не записываем
	 */
	private Fort registration(Clan clan, Npc merchant) throws InterruptedException
	{
		final long since = System.currentTimeMillis();
		long reported = since;
		long played = 0;
		while ((System.currentTimeMillis() - since) < PATIENCE)
		{
			final Fort fort = FortManager.getInstance().getForts().stream().filter(one -> one.getSiege().checkIsAttacker(clan)).findFirst().orElse(null);
			if (fort != null)
			{
				note(true, "the leader signed the clan up for " + fort.getName());
				return fort;
			}
			final Player leader = leader();
			// Вышел — его время стоит.
			played += leader == null ? 0 : SECOND;
			if ((merchant != null) && (played >= HELP) && (leader != null))
			{
				final boolean ok = PhantomFort.ask(merchant, leader, merchant.getFort());
				note(ok, "the leader was late, the check signs the clan up for " + merchant.getFort().getName());
				tell(ok ? "Время вышло, я записал клан на " + merchant.getFort().getName() + "." : "Время вышло, а торговец клан не записал. Запиши сам, у тебя час.", ok ? "Time is up, I signed the clan up for " + merchant.getFort().getName() + "." : "Time is up and the merchant refused. Sign up yourself, you have an hour.");
				merchant = null;
				continue;
			}
			reported = minute(reported, "waits for the registration, " + ((System.currentTimeMillis() - since) / 60000) + " min, the leader " + (leader == null ? "is offline" : "is at " + leader.getX() + " " + leader.getY() + " " + leader.getZ()));
			Thread.sleep(SECOND);
		}
		return null;
	}

	/** @return {@code false} — запись отменили */
	private boolean countdown(Fort fort, Clan clan) throws InterruptedException
	{
		final FortSiege siege = fort.getSiege();
		final long start = System.currentTimeMillis() + WAIT;
		siege.getSiegeDate().setTimeInMillis(start - SECOND);
		for (Player player : _team.keySet())
		{
			if (player.isDead())
			{
				player.doRevive();
			}
		}
		tell("Записаны на " + fort.getName() + ", бой через 5 минут. Собираемся снаружи.", "Signed up for " + fort.getName() + ", the battle is in 5 minutes. We gather outside.");
		boolean shown = false;
		boolean last = false;
		while (System.currentTimeMillis() < start)
		{
			Thread.sleep(SECOND);
			if (!siege.checkIsAttacker(clan))
			{
				return false;
			}
			final PhantomFort.Battle battle = _forts.battle(fort);
			if (!shown && (battle != null) && (battle.rally != null))
			{
				shown = true;
				mark(battle.rally);
				tell("Точка сбора — метка на карте.", "The rally point is marked on the map.");
			}
			if (!last && ((start - System.currentTimeMillis()) < 60000))
			{
				last = true;
				tell("Минута до боя. Стой снаружи, у своих.", "One minute left. Stay outside with your people.");
			}
		}
		return true;
	}

	// ---------- Бой ----------

	private boolean battle(Fort fort, Clan clan) throws InterruptedException
	{
		final PhantomFort.Battle battle = _forts.battle(fort);
		note((battle != null) && (battle.rally != null), "the way in is known");
		if ((battle == null) || (battle.rally == null))
		{
			return false;
		}
		gathered(battle);
		final Player leader = leader();
		LOGGER.info(_tag + "the leader is " + (leader == null ? "offline" : (int) leader.calculateDistance2D(battle.rally) + " away from the rally point" + (fort.checkIfInZone(leader.getX(), leader.getY(), leader.getZ()) ? ", INSIDE the field" : "")) + ".");
		_deeds.clear();
		_falls = 0;
		_nanos.set(0);
		_ticks.set(0);
		fort.getSiege().startSiege();
		note(fort.getSiege().isInProgress(), "the battle is on");
		tell("Бой начался! Ставь лагерь и вперёд.", "The battle is on! Set up the camp and go.");
		final boolean taken = fight(fort, clan, battle);
		LOGGER.info(_tag + "the leader died " + _falls + " times, seconds spent: " + _deeds + ".");
		LOGGER.info(_tag + "tick of one fighter: " + ((_nanos.get() / Math.max(1, _ticks.get())) / 1000) + " us on average, " + _ticks.get() + " ticks.");
		tell(taken ? "Форт взят!" : "Время вышло, форт не взят.", taken ? "The fortress is ours!" : "Time is up, the fortress is not taken.");
		return taken;
	}

	/** Где живой и что делает: строка раз в десять секунд, счёт — каждую. */
	@Override
	void second(PhantomFort.Battle battle, long now)
	{
		final Player leader = leader();
		final String deed = deed(leader);
		_deeds.merge(deed.split(" ")[0], 1, Integer::sum);
		final boolean dead = (leader != null) && leader.isDead();
		_falls += dead && !_dead ? 1 : 0;
		_dead = dead;
		if ((now - _pointAt) >= POINT)
		{
			_pointAt = now;
			LOGGER.info(_tag + "leader " + (leader == null ? "offline" : leader.getX() + " " + leader.getY() + " " + leader.getZ() + ", to the flagpole " + (int) leader.calculateDistance3D(battle.fort.getFlagPole()) + ", HP " + leader.getCurrentHpPercent() + "%, " + deed) + ".");
		}
	}

	/** Первое слово — вид занятия. */
	private static String deed(Player leader)
	{
		if (leader == null)
		{
			return "offline";
		}
		if (leader.isDead())
		{
			return "dead";
		}
		if (leader.isCombatFlagEquipped())
		{
			return leader.isCastingNow() ? "plants the flag" : "carries the flag";
		}
		final WorldObject target = leader.getTarget();
		final String at = target instanceof Creature ? " " + target.getName() : "";
		if (leader.isCastingNow())
		{
			return "casts at" + at;
		}
		if (leader.isAttackingNow())
		{
			return "hits" + at;
		}
		return leader.isMoving() ? "runs" : leader.isSitting() ? "sits" : "stands";
	}
}
