// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/**
 * L2Hub: охотники пати ходят в Dimensional Rift (docs/PHANTOMS.md; ключ {@code HunterRift} в PhantomHunters.ini).<br>
 * Раз в {@code HunterRiftInterval} минут менеджер ищет 3–5 свободных охотников одного яруса Rift
 * (Recruit 20+ … Hero 70+), самый высокий становится лидером (лекарь — только если больше некому): собирает пати (как рейд, но без телепорта к сбору),
 * проверяет у всех Dimensional Fragment (кого не хватает — докупает за свою адену на рынке, не хватило адены — не идёт),
 * кричит о походе в торговый чат, и пати входит в Rift через штатный менеджер Mobius.
 * Внутри охотники бьются родным AutoPlay, комнаты Rift переключает сам Mobius.
 * Лёг или пропал лидер — ведёт следующий, легли все — живых выводят в зал ожидания ({@link PhantomTrip}, раздел 4.226).
 * Когда пати оказалась вне Rift (выкинуло по таймеру, легли все или пати распалась), лидер кричит итог,
 * пати распускается, охотники возвращаются на кач.<br>
 * Охотник в походе уходит из правил кача: его ведёт {@link #drive} из {@code PhantomHunterManager.think}.
 */
public class PhantomRift
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRift.class.getName());

	/** Dimensional Fragment — вход в Rift: id у хроник общий. */
	private static final int FRAGMENT_ID = 7079;
	/** Цена фрагмента на рынке, если на нём ещё не торговали. */
	private static final int DEFAULT_FRAGMENT_PRICE = 300;
	/** Минимум охотников для похода. */
	private static final int MIN_PARTY = 3;
	/** Страховка: поход дольше часа снимается (штатный Rift — до 3 × 10 минут и комната босса 15). */
	private static final long RIFT_TIME = 60 * 60000L;
	/** Охотник принимает инвайт, только если разница уровней с лидером не больше пяти ({@code LFM_LEVEL_GAP}). */
	private static final int LEVEL_GAP = 5;
	/** Сбор с живыми в зале ожидания: 3 минуты. */
	private static final long GATHER_TIME = 180000;
	/** Рядом с кем из пати живому шепчут намёк. */
	private static final int WHISPER_RANGE = 1500;
	/** Полная пати: с ней сбор сразу кончается. */
	private static final int FULL_PARTY = 9;

	/** Ярус Rift по уровню: для криков. */
	private static final String[] TYPE_NAMES = { "", "рекрут", "солдат", "офицер", "капитан", "командир", "герой" };

	/** Крик о сборе с живыми, в пати есть лекарь (%s — ярус, %d — сколько охотников). */
	private static final String[] GATHER_SHOUTS =
	{
		"рифт %s, нас %d, кто с нами — .rift join",
		"собираем рифт %s, хил есть, залетайте",
		"в рифт %s не хватает пары человек, го к нам"
	};
	/** То же, а лекаря нет. */
	private static final String GATHER_NO_HEALER = "рифт %s, нас %d, ищем хила — .rift join";

	/** Шёпот-намёк живому рядом (%s — ярус; строки без %s формат игнорирует). */
	private static final String[] WHISPER_LINES =
	{
		"го с нами в рифт, в соло там делать нечего",
		"рифт %s собираем, пиши .rift join, вместе веселее",
		"одному в рифт — только фраги жечь. давай к нам"
	};
	/** То же, если лекарь в пати правда есть. */
	private static final String HEALER_WHISPER = "у нас хил, в рифте с пати раза в три быстрее";
	/** Шёпот живым, которые уже в своей пати. */
	private static final String PARTY_WHISPER = "вы уже пати? выйдите из неё и по одному .rift join, всех возьмём";

	/** Крик о походе (%s — ярус). */
	private static final String[] GO_SHOUTS =
	{
		"идём в рифт (%s), фрагов хватает",
		"рифт %s пати собрана, погнали",
		"кто в рифт %s? мы уже идём"
	};

	/** Крик итога. */
	private static final String[] DONE_SHOUTS =
	{
		"вышли из рифта, норм сходили",
		"рифт всё, лут поделили",
		"рифт кончился, кто-то лёг, но вынесли"
	};

	/** Что делает охотник на этом тике ({@link #drive}). */
	public enum Drive
	{
		/** Не в походе — правила кача. */
		NONE,
		/** Ведёт поход — правила кача не трогать. */
		LEADS,
		/** Поход кончился — назад на кач. */
		DONE
	}

	/** Поход в Rift: лидер, охотники пати, ярус, когда начался, вошли ли уже внутрь. */
	private static final class Run
	{
		volatile int leaderId;
		final Set<Integer> members = ConcurrentHashMap.newKeySet();
		int type;
		long startedAt;
		volatile boolean entered;
		final PhantomTrip.Down down = new PhantomTrip.Down();        // ведущего нет на ногах
		long gatherUntil;                                            // 0 — сбора нет
		final Set<Integer> players = ConcurrentHashMap.newKeySet();  // живые игроки похода
		final Set<Integer> whispered = ConcurrentHashMap.newKeySet(); // кому уже шептали
	}

	/** Текущий поход: один за раз. */
	private Run _run;
	/** Когда следующий поход. */
	private long _nextAt;
	/** Кто только что вышел из похода: {@link #drive} вернёт {@link Drive#DONE} и уберёт. */
	private final Set<Integer> _justLeft = ConcurrentHashMap.newKeySet();

	private PhantomRift()
	{
		VoicedCommandHandler.getInstance().registerHandler(new PhantomRiftCommand());
	}

	/**
	 * Раз в общий тик из {@code PhantomHunterManager.control}: пора — собрать поход в Rift из охотников на каче.
	 * @param hunting охотники, которых можно позвать (отфильтрованы менеджером)
	 * @param now текущее время
	 */
	synchronized void control(List<Player> hunting, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_RIFT || !PhantomCompat.riftExists() || (_run != null) || (now < _nextAt))
		{
			return;
		}
		// Ставится до попытки сбора: неудачный сбор не повторяется каждый тик.
		_nextAt = now + (PhantomHuntersConfig.HUNTER_RIFT_INTERVAL * 60000L);

		// Свободные охотники 20-го уровня и выше — только с кача: из города и лавки лидер увёз бы в Rift свою лавку и дела.
		final List<Player> free = new ArrayList<>();
		for (Player player : hunting)
		{
			if ((player != null) && !player.isInParty() && !player.isDead() && (player.getLevel() >= 20) && !player.isInStoreMode() && PhantomHunterManager.getInstance().isHunting(player) && (PhantomRaid.getInstance().raidOf(player) == null))
			{
				free.add(player);
			}
		}

		// Группируем по ярусу Rift; идём в случайный ярус, где хотя бы трое.
		final Map<Integer, List<Player>> tiers = new HashMap<>();
		for (Player player : free)
		{
			tiers.computeIfAbsent(Integer.valueOf(riftType(player.getLevel())), k -> new ArrayList<>()).add(player);
		}
		final List<Integer> full = new ArrayList<>();
		for (Map.Entry<Integer, List<Player>> entry : tiers.entrySet())
		{
			if (entry.getValue().size() >= MIN_PARTY)
			{
				full.add(entry.getKey());
			}
		}
		if (full.isEmpty())
		{
			return;
		}
		final int type = full.get(Rnd.get(full.size())).intValue();

		// Лидер — самый высокий не лекарь; к нему лекарь и случайные, никто не ниже старшего на пять уровней (дальше охотник инвайт не примет).
		final List<Player> group = tiers.get(Integer.valueOf(type));
		final int top = group.stream().mapToInt(Player::getLevel).max().orElse(0);
		group.removeIf(player -> (top - player.getLevel()) > LEVEL_GAP);
		if (group.size() < MIN_PARTY)
		{
			return;
		}
		// Есть живые этого яруса — им места: сколько их, но не больше трёх.
		final List<Player> live = livePlayersFor(type);
		final List<Player> team = PhantomTripModel.pick(group, PhantomTripModel.size(PhantomHuntersConfig.HUNTER_RIFT_SIZE, live.size(), FULL_PARTY, MIN_PARTY), PhantomTrip::healer, Player::getLevel);

		// Фрагменты у каждого; кому не хватило адены — в Rift не идёт.
		final List<Player> ready = new ArrayList<>();
		for (Player member : team)
		{
			if (payFragments(member, type))
			{
				ready.add(member);
			}
		}
		if (ready.size() < MIN_PARTY)
		{
			LOGGER.info(PhantomRift.class.getSimpleName() + ": not enough fragments for a rift party (tier " + type + ").");
			return;
		}

		final Player leader = PhantomTripModel.next(ready, PhantomTrip::healer, Player::getLevel);
		final Run run = new Run();
		run.leaderId = leader.getObjectId();
		run.type = type;
		formParty(leader, ready, run.members);
		if (run.members.size() < 2)
		{
			release(run);
			return;
		}

		// Mobius пускает в Rift, только когда вся пати в зале ожидания: туда — сразу, вход — на следующем тике.
		// Только тех, кто правда в пати: отказавший от инвайта остался бы в зале один.
		PhantomCompat.riftWaitingRoom(leader);
		for (int id : run.members)
		{
			final Player member = World.getPlayer(id);
			if (member != null)
			{
				PhantomCompat.riftWaitingRoom(member);
			}
		}

		// Есть живой этого яруса — сначала сбор в зале ожидания и зов живых.
		if (!live.isEmpty())
		{
			run.gatherUntil = now + GATHER_TIME;
			run.entered = false;
			run.startedAt = now; // страховка по времени считает и сбор; при входе enter() начнёт отсчёт заново
			_run = run;
			PhantomChat.getInstance().hunterShout(leader, String.format(PhantomSpeech.line(PhantomTrip.healed(leader) ? GATHER_SHOUTS[Rnd.get(GATHER_SHOUTS.length)] : GATHER_NO_HEALER), PhantomSpeech.line(TYPE_NAMES[type]), run.members.size() + 1));
			callPlayers(run, live);
			LOGGER.info(PhantomRift.class.getSimpleName() + ": " + leader.getName() + " gathers for a rift (tier " + type + ", " + (run.members.size() + 1) + " hunters) and calls live players.");
			return;
		}

		// Без живых — короткий сбор в зале ожидания: войти на следующем тике, когда все уже там.
		run.gatherUntil = now + 15000;
		run.entered = false;
		run.startedAt = now;
		_run = run;
		LOGGER.info(PhantomRift.class.getSimpleName() + ": " + leader.getName() + " leads a rift party (tier " + type + ", " + (run.members.size() + 1) + " hunters).");
	}

	/**
	 * Вход пати в Rift: крик о походе, штатный менеджер; не пустили — крик «отбой» и роспуск.
	 * @param run поход
	 * @param leader лидер пати
	 * @param now текущее время
	 * @return пати внутри Rift
	 */
	private boolean enter(Run run, Player leader, long now)
	{
		PhantomTrip.takeLead(leader);
		PhantomChat.getInstance().hunterShout(leader, String.format(PhantomSpeech.line(GO_SHOUTS[Rnd.get(GO_SHOUTS.length)]), PhantomSpeech.line(TYPE_NAMES[run.type])));
		// Кто не в зале ожидания: охотника — туда; живого (не дошёл или остался без фрагментов) — из пати, иначе Mobius не пустит никого.
		if (leader.isInParty())
		{
			for (Player member : new ArrayList<>(leader.getParty().getMembers()))
			{
				final boolean waits = PhantomCompat.inRiftWaitingRoom(member);
				if (PhantomManager.getInstance().isPhantom(member))
				{
					if (!waits)
					{
						PhantomCompat.riftWaitingRoom(member);
					}
					continue;
				}
				final String problem = waits ? noFragments(member, run.type) : tr("Ты не в зале ожидания Rift — пати ушла без тебя.");
				if (problem != null)
				{
					member.sendMessage(problem);
					member.leaveParty();
					run.players.remove(member.getObjectId());
				}
			}
		}
		if (!PhantomCompat.riftEnter(leader, run.type))
		{
			PhantomChat.getInstance().hunterShout(leader, "не пустили в рифт, отбой");
			release(run);
			return false;
		}
		run.entered = true;
		run.startedAt = now;
		return true;
	}

	/**
	 * Раз в общий тик ({@code PhantomHunterManager.control}): вход, страховка по времени, лидер лёг или пропал, поход кончился.
	 * @param now текущее время
	 */
	synchronized void check(long now)
	{
		final Run run = _run;
		if (run == null)
		{
			return;
		}
		// Сбор с живыми: ждём в зале ожидания, шепчем намёки, потом — вход.
		if (!run.entered && (run.gatherUntil > 0))
		{
			final Player leader = keepLeader(run, now) ? World.getPlayer(run.leaderId) : null;
			if (leader == null)
			{
				release(run);
				_run = null;
				return;
			}
			if (leader.isDead())
			{
				return;
			}
			hint(run, leader);
			if ((now >= run.gatherUntil) || (leader.isInParty() && (leader.getParty().getMemberCount() >= FULL_PARTY)))
			{
				if (!enter(run, leader, now))
				{
					_run = null;
				}
			}
			return;
		}
		if ((now - run.startedAt) > RIFT_TIME)
		{
			LOGGER.info(PhantomRift.class.getSimpleName() + ": rift timeout, tier " + run.type + ".");
			release(run);
			_run = null;
			return;
		}
		if (!run.entered)
		{
			return;
		}
		final Player any = pawn(run, false);
		if (pawn(run, true) == null)
		{
			// Пешек в Rift больше нет: время вышло, вывели или пати распалась.
			if (any != null)
			{
				PhantomChat.getInstance().hunterShout(any, DONE_SHOUTS[Rnd.get(DONE_SHOUTS.length)]);
			}
			release(run);
			_run = null;
		}
		else if (!keepLeader(run, now))
		{
			LOGGER.info(PhantomRift.class.getSimpleName() + ": all pawns are down, the rift run is over.");
			if (any != null)
			{
				PhantomCompanionManager.partySay(any, "всё, легли. выходим все, пока живы");
				PhantomChat.getInstance().hunterShout(any, "слились в рифте, легли все");
			}
			release(run);
			_run = null;
		}
	}

	/** @return пешка похода, ведущий первым; {@code inRift} — только та, чья пати ещё в Rift */
	private static Player pawn(Run run, boolean inRift)
	{
		final List<Integer> ids = new ArrayList<>(run.members);
		ids.add(0, run.leaderId);
		return ids.stream().map(World::getPlayer).filter(player -> (player != null) && (!inRift || PhantomCompat.inRift(player))).findFirst().orElse(null);
	}

	/**
	 * Ведущий на ногах или ему нашлась замена ({@link PhantomTrip#lead}). Кого подняли в зале ожидания, тот уже не в комнатах.
	 * @return {@code false} — вести некому, поход кончен
	 */
	private static boolean keepLeader(Run run, long now)
	{
		final int leaderId = PhantomTrip.lead(run.leaderId, run.members, run.players, run.down, player -> !run.entered || (PhantomCompat.inRift(player) && !PhantomCompat.inRiftWaitingRoom(player)), now);
		if (leaderId == 0)
		{
			return false;
		}
		run.leaderId = leaderId;
		run.members.remove(leaderId);
		return true;
	}

	/**
	 * Тик охотника (из {@code PhantomHunterManager.think}, фаза HUNT): в походе правила кача не трогают; поход кончился — {@link Drive#DONE}.
	 * @param player охотник
	 * @param now текущее время
	 * @return что с ним делать на этом тике
	 */
	Drive drive(Player player, long now)
	{
		final Run run = _run;
		if (run == null)
		{
			return _justLeft.remove(Integer.valueOf(player.getObjectId())) ? Drive.DONE : Drive.NONE;
		}
		final int id = player.getObjectId();
		if ((run.leaderId != id) && !run.members.contains(Integer.valueOf(id)))
		{
			return Drive.NONE;
		}
		// Внутри Rift лидер бьётся сам: включаем AutoPlay, если остановился. Во время сбора в зале ожидания бить некого.
		if ((run.leaderId == id) && run.entered && !player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().startAutoPlay(player);
			AutoUseTaskManager.getInstance().startAutoUseTask(player);
		}
		return Drive.LEADS;
	}

	/** Ведёт поход в Rift: {@code PhantomRaid.raidOf} отдаёт это всем модулям как занятость (смерть, выход из игры, ивенты, клан). */
	boolean leads(Player player)
	{
		final Run run = _run;
		return (run != null) && (run.leaderId == player.getObjectId());
	}

	/** Участник текущего похода: лидер или охотник его пати. */
	boolean inRun(Player player)
	{
		final Run run = _run;
		return (run != null) && ((run.leaderId == player.getObjectId()) || run.members.contains(Integer.valueOf(player.getObjectId())));
	}

	/**
	 * Живые игроки (не фантомы) этого яруса, не на олимпиаде: их зовут в поход. Кто уже в своей пати — тоже: выйдет и вступит.
	 * @param type ярус Rift
	 * @return живые игроки яруса
	 */
	private static List<Player> livePlayersFor(int type)
	{
		final List<Player> live = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if ((player != null) && PhantomTrip.living(player) && (riftType(player.getLevel()) == type) && !player.isInOlympiadMode())
			{
				live.add(player);
			}
		}
		return live;
	}

	/**
	 * Сообщение живым этого яруса: охотники зовут в Rift.
	 * @param run поход
	 * @param live живые игроки яруса
	 */
	private static void callPlayers(Run run, List<Player> live)
	{
		for (Player player : live)
		{
			player.sendMessage(tr("Пешки идут в Dimensional Rift (") + PhantomSpeech.line(TYPE_NAMES[run.type]) + tr(") — .rift join: вступить, .rift go: телепорт к ним") + (player.isInParty() ? tr(". Вы уже в пати: выйдите из неё и вступайте по одному.") : ""));
		}
	}

	/**
	 * Шёпот-намёк: живой рядом с охотником похода — один шёпот за тик, одному игроку за поход.
	 * @param run поход
	 * @param leader лидер пати
	 */
	private static void hint(Run run, Player leader)
	{
		final List<Player> hunters = new ArrayList<>();
		hunters.add(leader);
		for (int id : run.members)
		{
			final Player member = World.getPlayer(id);
			if (member != null)
			{
				hunters.add(member);
			}
		}
		for (Player hunter : hunters)
		{
			for (Player player : World.getVisibleObjectsInRange(hunter, Player.class, WHISPER_RANGE))
			{
				final int id = player.getObjectId();
				if (PhantomTrip.living(player) && (riftType(player.getLevel()) == run.type) && !player.isInOlympiadMode() && !run.whispered.contains(Integer.valueOf(id)) && !run.players.contains(Integer.valueOf(id)))
				{
					run.whispered.add(Integer.valueOf(id));
					final int line = Rnd.get(WHISPER_LINES.length + (PhantomTrip.healed(leader) ? 1 : 0));
					PhantomCompanionManager.whisper(hunter, player, player.isInParty() ? PARTY_WHISPER : String.format(PhantomSpeech.line(line < WHISPER_LINES.length ? WHISPER_LINES[line] : HEALER_WHISPER), PhantomSpeech.line(TYPE_NAMES[run.type])));
					return;
				}
			}
		}
	}

	/**
	 * Диапазон уровней яруса Rift: для сообщения живому.
	 * @param type ярус 1…6
	 * @return текст диапазона
	 */
	private static String tierLevels(int type)
	{
		return type >= 6 ? "70+" : (((type + 1) * 10) + "–" + (((type + 1) * 10) + 9));
	}

	/**
	 * @return чего не хватает живому на вход; {@code null} — фрагментов довольно
	 */
	private static String noFragments(Player player, int type)
	{
		final Item fragments = player.getInventory().getItemByItemId(FRAGMENT_ID);
		final long have = fragments == null ? 0 : fragments.getCount();
		final int need = PhantomCompat.riftFragments(player, type);
		return have >= need ? null : tr("Нужно ") + need + tr(" Dimensional Fragment, у тебя ") + have + tr(".");
	}

	/**
	 * Вступить в пати похода ({@code .rift join}), пока идёт сбор.
	 * @param player живой игрок
	 * @return ошибка или {@code null}
	 */
	synchronized String join(Player player)
	{
		final Run run = _run;
		final Player leader = run == null ? null : World.getPlayer(run.leaderId);
		if ((run == null) || run.entered || (run.gatherUntil == 0) || (leader == null))
		{
			return tr("Сейчас пешки в Rift не собираются.");
		}
		if (riftType(player.getLevel()) != run.type)
		{
			return tr("Этот Rift для уровней ") + tierLevels(run.type) + tr(".");
		}
		if (player.isInParty())
		{
			return player.getParty() == leader.getParty() ? tr("Ты уже с ними.") : tr("Сначала выйди из своей пати.") + tr(" Друзья — так же: вступают по одному.");
		}
		if (player.isInOlympiadMode())
		{
			return tr("Не с олимпиады.");
		}
		final String fragments = noFragments(player, run.type);
		if (fragments != null)
		{
			return fragments;
		}
		if (leader.isInParty() && (leader.getParty().getMemberCount() >= FULL_PARTY))
		{
			return tr("Пати полная.");
		}
		if (!leader.isInParty())
		{
			return tr("Сейчас пешки в Rift не собираются.");
		}
		player.joinParty(leader.getParty());
		run.players.add(Integer.valueOf(player.getObjectId()));
		if (player.isInParty())
		{
			PhantomCompanionManager.partySay(leader, PhantomSpeech.format(Rnd.nextBoolean() ? "%s, велкам в рифт" : "о, %s с нами, норм", player.getName()));
		}
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") joins the rift party (tier " + run.type + ").");
		return null;
	}

	/**
	 * Телепорт живого в зал ожидания Rift ({@code .rift go}), пока идёт сбор.
	 * @param player живой игрок
	 * @return ошибка или {@code null}
	 */
	synchronized String teleport(Player player)
	{
		final Run run = _run;
		if ((run == null) || !run.players.contains(Integer.valueOf(player.getObjectId())))
		{
			return tr("Сначала .rift join.");
		}
		if (run.entered || (run.gatherUntil == 0))
		{
			return tr("Уже ушли внутрь.");
		}
		PhantomCompat.riftWaitingRoom(player);
		return null;
	}

	/**
	 * Статус похода для живого ({@code .rift} без аргументов): идёт ли сбор, ярус, лидер, до входа.
	 * @param player живой игрок
	 */
	synchronized void show(Player player)
	{
		final Run run = _run;
		final Player leader = run == null ? null : World.getPlayer(run.leaderId);
		if ((run == null) || run.entered || (run.gatherUntil == 0) || (leader == null))
		{
			player.sendMessage(tr("Сейчас пешки в Rift не собираются."));
			return;
		}
		player.sendMessage(tr("Пешки собираются в Dimensional Rift (") + PhantomSpeech.line(TYPE_NAMES[run.type]) + tr("), лидер — ") + leader.getName() + tr(", в пати ") + (leader.isInParty() ? leader.getParty().getMemberCount() : 1) + tr("."));
		player.sendMessage(tr("До входа ~") + Math.max(0, (run.gatherUntil - System.currentTimeMillis()) / 1000) + tr(" с. .rift join — вступить, .rift go — телепорт к ним."));
	}

	/**
	 * Роспуск похода: сначала вся пати — из комнат в зал ожидания, чтобы живые не остались среди мобов; потом пешки уходят из неё. Все id — в «только что вышли».
	 * @param run поход
	 */
	private void release(Run run)
	{
		if (run.entered)
		{
			// Пешек могло уже не остаться, а живые ещё там.
			final List<Integer> ids = new ArrayList<>(run.members);
			ids.add(run.leaderId);
			ids.addAll(run.players);
			ids.stream().map(World::getPlayer).filter(player -> (player != null) && PhantomCompat.inRift(player)).findFirst().ifPresent(PhantomCompat::riftExit);
		}
		PhantomTrip.release(run.leaderId, run.members, _justLeft);
	}

	/**
	 * Пати без сбора в одной точке: участники к лидеру в пати, бафы, как перед рейдом.
	 * @param leader лидер
	 * @param team охотники пати (лидер первый)
	 * @param into кто реально оказался в пати лидера
	 */
	private static void formParty(Player leader, List<Player> team, Set<Integer> into)
	{
		PhantomHunterManager.getInstance().raidStarts(leader);
		for (Player member : team)
		{
			if (member == leader)
			{
				continue; // лидер не зовёт сам себя
			}
			PhantomHunterManager.getInstance().prepareForRaid(member);
			PhantomCompanionManager.getInstance().onInvited(leader, member, PartyDistributionType.RANDOM);
			if (member.isInParty() && (member.getParty() == leader.getParty()))
			{
				into.add(member.getObjectId());
			}
		}
	}

	/**
	 * Dimensional Fragment у охотника: хватает — мимо; не хватает — докупить за свою адену по рыночной цене.
	 * Списывать фрагменты при входе будет сам Mobius.
	 * @param player охотник
	 * @param type ярус Rift
	 * @return фрагменты в нужном количестве
	 */
	private static boolean payFragments(Player player, int type)
	{
		final int need = PhantomCompat.riftFragments(player, type);
		if (need == 0)
		{
			return true;
		}
		final Item fragments = player.getInventory().getItemByItemId(FRAGMENT_ID);
		final long have = fragments == null ? 0 : fragments.getCount();
		if (have >= need)
		{
			return true;
		}
		final long missing = need - have;
		long price = marketPrice(FRAGMENT_ID);
		if (price <= 0)
		{
			price = DEFAULT_FRAGMENT_PRICE;
		}
		final long total = price * missing;
		if (PhantomHunterOutfit.freeAdena(player) < total)
		{
			return false;
		}
		if (!PhantomCompat.reduceAdena(player, ItemProcessType.BUY, total, player, false))
		{
			return false;
		}
		PhantomMarketMemory.deal(FRAGMENT_ID, missing, price, true, 1, PhantomMarketMemory.Origin.SYSTEM);
		PhantomCompat.addItem(player, ItemProcessType.BUY, FRAGMENT_ID, missing, player);
		return true;
	}

	/**
	 * Ярус Rift по уровню: меньше 20 — не ходит, дальше Recruit…Hero (High Five).
	 * @param level уровень охотника
	 * @return ярус, 0 — не ходит
	 */
	static int riftType(int level)
	{
		if (level < 20)
		{
			return 0;
		}
		if (level >= 70)
		{
			return 6;
		}
		return ((level - 20) / 10) + 1;
	}

	/**
	 * Рыночная цена вещи: цена магазина × текущий фактор рынка (как свитки в {@code PhantomEnchant}).
	 * @param itemId вещь
	 * @return средняя цена за штуку, 0 — нет данных
	 */
	private static long marketPrice(int itemId)
	{
		final ItemTemplate item = ItemData.getInstance().getTemplate(itemId);
		return item == null ? 0 : Math.round(item.getReferencePrice() * PhantomMarketMemory.factor(itemId));
	}

	public static PhantomRift getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomRift INSTANCE = new PhantomRift();
	}
}
