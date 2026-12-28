// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Playable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Buff;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Card;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Pick;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Sheet;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Skills;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Toggle;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Turn;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.View;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.events.listeners.FunctionEventListener;
import org.l2jmobius.gameserver.mechanics.events.returns.TerminateReturn;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * Пешка дерётся по карточке своего класса (ключ {@code HunterClassCards}, раздел 4.251): что жать сейчас, когда лечиться, пить и отдыхать. Сами карточки — {@link PhantomClassCardModel}
 * и {@code data/L2HubClassCards.xml}. Кастует по-прежнему автобой: здесь меняется только его очередь, раз в {@value #STEP} мс, потому что такт охотника вчетверо реже, а новый моб
 * попадается и посреди него.
 */
final class PhantomClassCards
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClassCards.class.getName());
	private static final String FILE = "data/L2HubClassCards.xml";
	/** Дополнение хроники к общему файлу: её классы, которых там нет, и свои карточки вместо общих. Есть не у всех. */
	private static final String OWN_FILE = "data/L2HubClassCardsOwn.xml";
	private static final long STEP = 500;
	/** Столько без такта охотника — охота кончилась, а сказать об этом было некому: очередь возвращает общая сверка. */
	private static final long STALE = 5000;
	/** Удары идут подряд, если между ними не больше этого. */
	private static final long HITS_ROW = 8000;
	/** Удар с дальностью до этой — почти в упор (Aura Burn, Aura Flare): магу он не повод бежать к мобу. */
	private static final int CLOSE_CAST = 200;
	private static final int CLOSE_MARGIN = 50;
	/** Столько ударов стоит моб, пока по себе не знает. */
	private static final int STRIKES_GUESS = 4;
	private static final int RELAX = 226;
	/** Выстрел из лука тратит ману. Не хватает на столько выстрелов — на моба, — садится; накопил на столько — встаёт; умения не трогают маны на столько. */
	private static final int SHOTS_LOW = 10;
	private static final int SHOTS_FULL = 60;
	private static final int SHOTS_KEEP = 20;
	private static final double FULL_MP = 0.9;
	/** Маг в пати садится не позже этого: выше порога общего привала. */
	private static final int PARTY_REST_MP = PhantomPartyMind.HEALER_EMPTY + 5;
	private static final int MELEE = 150;
	/** Как в {@code PhantomHunterOutfit}: автоатака. */
	private static final Integer AUTO_ATTACK_ACTION = 2;
	/** Слуга не вцепился в моба столько — хозяин начинает сам. */
	private static final long ENGAGE_WAIT = 8000;
	/** Баф в бою стоит каста, пока у моба HP больше этой доли. */
	private static final double FIGHT_BUFF_HP = 0.5;
	/** Второго моба берёт, пока своего HP не меньше этой доли. */
	private static final double PULL_HP = 0.75;
	private static final int PULL_RANGE = 400;
	/** Едва выжил с пачкой и по двое больше не берёт: через столько пробует снова. */
	private static final long PULL_REST = 600000;
	private static final int HEALER_NEAR = 1000;
	private static final long PULL_TIME = 6000;
	/** HP в ману переливает, пока маны меньше этой доли. */
	private static final double CONVERT_MP = 0.6;
	/** Откат призыва дольше — слугу берегут на толстого моба или тяжёлое место. */
	private static final int LONG_SUMMON = 1800000;
	/** Во сколько раз моб здоровее, а место тяжелее обычного, чтобы звать туда такого слугу. */
	private static final double HARD = 1.5;

	/** Меньше стольких бьют — «немного». */
	private static final int FEW = 3;
	/** Спасение дольше этого, с, — ещё и долгий баф: следующему оно не мешает. */
	private static final int SAVED = 60;
	/** После неуязвимости и невидимости только отходит, пока они держатся, но не дольше. */
	private static final int ESCAPE = 10;
	/** Своё умение ждёт конца замаха не дольше: автобой за это время нажал бы удар поверх него. */
	private static final long PRESS = 2000;
	private static final int ESCAPE_RANGE = 1100;
	/** Столько без драки — бой кончился: боевые переключатели гаснут. Между мобами подряд проходит меньше. */
	private static final long FIGHT_OVER = 6000;
	/** Спойлер ближе этого ещё придёт за своим трупом. */
	private static final int SWEEP_NEAR = 1500;

	private static final Map<Integer, Fight> FIGHTS = new ConcurrentHashMap<>();
	private static final AtomicBoolean STARTED = new AtomicBoolean();
	private static volatile Sheet _sheet;

	/** Что пешка помнит о бое. Меняется под своим замком: очередь сверяют и такт охотника, и общая сверка. */
	private static final class Fight
	{
		final WeakReference<Player> owner;
		Card card;
		/** Все удары, из которых карточка выбирает; {@code null} — очередь обычная, не трогаем. */
		List<Integer> known;
		/** Они же без станов и ослаблений, которые урона не наносят: такая очередь у него там, где карточка молчит. */
		List<Integer> strikes = List.of();
		/** Очередь сейчас полная, карточка её не режет: только что собрана или отдана ({@link #release}). */
		volatile boolean whole = true;
		/** Очередь пуста намеренно: ждёт слугу или смотрит, зашло ли замедление. */
		volatile boolean waiting;
		boolean closed;
		volatile long tickedAt;
		int target;
		int casting;
		final Map<Integer, Integer> tries = new ConcurrentHashMap<>();
		double hp;
		int hits;
		long hitAt;
		double mpAtStart;
		/** Сколько маны в среднем уходит на моба. */
		double spent;
		long exp;
		/** Опыт за последнего моба. */
		long gain;
		boolean healing;
		boolean converting;
		long targetAt;
		/** Все заклинания отстали: бьёт посохом. */
		volatile boolean staff;
		/** Прошлая его цель: с её трупа он и лечится. */
		int previous;
		/** Второй моб, за которым пошёл, не бросая первого. */
		int pulled;
		long pulledAt;
		/** Труп, с которого уже пробовал лечиться. */
		int corpse;
		/** До этого времени только отходит: неуязвимость или невидимость снял бы первый же удар или глоток; 0 — нет. */
		volatile long escapeUntil;
		/** Что вынуто из отпущенной очереди и откуда: сейчас нельзя ({@link #trim}). */
		final Map<Integer, Integer> held = new LinkedHashMap<>();
		/** Порог зелья и мана-банка до отхода. */
		int potion;
		int mana;
		/** Спасение, которое нажал последним, если оно недолгое: пока держится, следующее не тратит. */
		int saved;
		/** Обходит мирного моба: автоатака снята, чтобы не ударить в лицо. */
		volatile boolean sneaking;
		/** Когда последний раз дрался. */
		long foughtAt;
		/** Нажал своё — баф, спасение, — но ещё не кастует: до этого времени очередь пуста. */
		volatile long pressedUntil;
		/** Цель, по которой охотник уже разрешил удары формы. На отходе и вне охоты — 0. */
		volatile int formTarget;
		/** Берёт второе оружие и вот-вот начнёт каст стойки: щит не возвращать. */
		volatile boolean entering;
		/** Долгий баф, который кастует между мобами; 0 — нет. И сколько их прочёл подряд, без нового моба. */
		volatile int buffing;
		int buffs;
		/** Висит ярость (Frenzy): пока она есть, раненым быть выгодно. */
		boolean furious;
		/** Сколько мобов берёт разом, до какой доли HP просел с этой пачкой (больше единицы — пачки нет) и сколько их подряд дались легко. */
		int size = 2;
		double low = 2;
		int easy;
		long sizedAt;

		/** Звёздочка действует только на удары из автобоя. Бафы и спасение из last под неё не попадают. */
		boolean otherStrike(int id)
		{
			return whole && (card != null) && card.names(PhantomClassCardModel.ANY) && strikes.contains(id);
		}

		Fight(Player player)
		{
			owner = new WeakReference<>(player);
		}
	}

	/** Мана ему нужна: садится, когда доля ниже {@code sit}, встаёт с {@code stand}. */
	record Mana(double sit, double stand)
	{
	}

	private PhantomClassCards()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CLASS_CARDS;
	}

	private static Sheet sheet()
	{
		Sheet sheet = _sheet;
		if (sheet == null)
		{
			synchronized (PhantomClassCards.class)
			{
				sheet = _sheet;
				if (sheet == null)
				{
					sheet = load();
					_sheet = sheet;
				}
			}
		}
		return sheet;
	}

	private static Sheet load()
	{
		final Sheet common = read(FILE);
		final Sheet sheet = new File(ServerConfig.DATAPACK_ROOT, OWN_FILE).isFile() ? common.with(read(OWN_FILE)) : common;
		LOGGER.info(PhantomClassCards.class.getSimpleName() + ": " + sheet.cards().size() + " class cards.");
		return sheet;
	}

	private static Sheet read(String name)
	{
		try
		{
			return PhantomClassCardModel.read(new File(ServerConfig.DATAPACK_ROOT, name), problem -> LOGGER.warning(PhantomClassCards.class.getSimpleName() + ": " + name + ": " + problem));
		}
		catch (Exception e)
		{
			LOGGER.warning(PhantomClassCards.class.getSimpleName() + ": could not read " + name + ": " + e.getMessage());
			return new Sheet(List.of(), List.of(), null, null);
		}
	}


	/** @return карточка его класса; {@code null} — нет или ключ выключен */
	static Card card(Player player)
	{
		final Card card = enabled() ? sheet().card(player.getPlayerClass().getId(), player.getLevel(), PhantomHunterOutfit.weaponKind(player)) : null;
		// Карточка мага — для посоха. Кто с мечом (будущий профет), дерётся им, и заклинания ему ни к чему.
		return (card != null) && (card.value("staff", 0) != 0) && !PhantomHunterOutfit.caster(player) ? null : card;
	}

	/** Карточка без строк, которые нужны только другой ветке. */
	private static Card own(Player player)
	{
		final Card card = card(player);
		if (card == null)
		{
			return null;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return card.branch(classId -> (template != null) && template.plays(classId));
	}

	/** Удар назван в его карточке: заклинание воину она разрешает сама. */
	static boolean names(Player player, int skillId)
	{
		final Card card = own(player);
		return (card != null) && card.names(skillId);
	}

	private static Fight fight(Player player)
	{
		return FIGHTS.compute(player.getObjectId(), (id, old) -> (old != null) && (old.owner.get() == player) ? old : new Fight(player));
	}

	/** @return что помнит о бое; {@code null} — автобой ему ещё не собирали */
	private static Fight known(Player player)
	{
		final Fight fight = FIGHTS.get(player.getObjectId());
		return (fight != null) && (fight.owner.get() == player) ? fight : null;
	}

	/** @return все его удары, даже если сейчас карточка оставила в очереди не всё */
	static List<Integer> full(Player player)
	{
		final Fight fight = known(player);
		return (fight == null) || (fight.known == null) ? player.getAutoUseSettings().getAutoSkills() : fight.strikes;
	}

	/** Пешкой он больше не управляется: его автобой не наш. */
	static void forget(Player player)
	{
		if (PhantomGuests.is(player))
		{
			dropForm(player);
		}
		if (PhantomCompat.formId(player) == 0)
		{
			PhantomCardGear.restore(player);
		}
		final Fight fight = FIGHTS.remove(player.getObjectId());
		if (fight != null)
		{
			// Порог зелья на время отхода и боевые переключатели хозяину не нужны.
			if (fight.owner.get() == player)
			{
				escaped(player, fight);
				if (fight.card != null)
				{
					quiet(player, fight.card);
				}
			}
			synchronized (fight)
			{
				fight.closed = true;
			}
		}
	}

	// ---------- Очередь автобоя ----------

	/**
	 * Автобой только что собран. До тактов охотника ({@link #tick}) порядок свободный. Если уже дерётся с мобом, запрещённые по нему удары убираем сразу.
	 * @param slots что автобой взял в очередь. Из самой очереди не читаем: общая сверка могла успеть вписать туда прежние удары
	 */
	static void setup(Player player, List<Integer> slots)
	{
		if (!enabled())
		{
			FIGHTS.remove(player.getObjectId());
			return;
		}
		final Card card = own(player);
		final List<Integer> known = new ArrayList<>(slots);
		if (card != null)
		{
			// Стан щитом и замедление — не удары, автобой их сам не берёт.
			card.attacks().stream().map(PhantomClassCardModel.Attack::id).filter(id -> (id != PhantomClassCardModel.ANY) && !known.contains(id)).forEach(id ->
			{
				final Skill skill = player.getKnownSkill(id);
				if ((skill != null) && skill.isActive() && PhantomCompat.weaponFits(player, skill))
				{
					known.add(id);
				}
			});
		}
		final List<Integer> strikes = known.stream().filter(id -> slots.contains(id) || strikes(player.getKnownSkill(id))).toList();
		final Fight fight = fight(player);
		synchronized (fight)
		{
			fight.card = card;
			// Следить есть за чем и без карточки: у мага — удар в упор и заклинания, которые отстали от уровня, у спойлера и мастера — запас маны.
			fight.known = (card != null) || (PhantomHunterOutfit.caster(player) && !known.isEmpty()) || (reserve(player) > 0) ? List.copyOf(known) : null;
			fight.strikes = strikes;
			fight.held.clear();
			fight.whole = true;
			fight.waiting = false;
			fight.staff = false;
			fight.tickedAt = 0;
			fight.formTarget = 0;
			final List<Integer> queue = player.getAutoUseSettings().getAutoSkills();
			if (!queue.equals(slots))
			{
				queue.clear();
				queue.addAll(slots);
				player.getAutoUseSettings().resetSkillOrder();
			}
			if (player.isAutoPlaying() && (player.getTarget() instanceof Monster))
			{
				trim(player, fight);
			}
		}
	}

	/** Такт охотника в бою: сверить очередь, и если моб умер, а бьёт уже другой, — взять его, а не идти за новым. */
	static void tick(Player player, long now)
	{
		if (!player.isCastingNow() && (PhantomCompat.formId(player) == 0))
		{
			PhantomCardGear.restore(player);
			PhantomCardGear.unstick(player);
		}
		if (!enabled())
		{
			final Fight active = known(player);
			if ((active != null) && inForm(player, active.card))
			{
				// Выключили карточки посреди стойки. Вернёт исходную очередь и щит после Switch Stance.
				return;
			}
			if (known(player) != null)
			{
				// Ключ выключили на ходу: сперва вся очередь, потом сборка без карточки.
				release(player);
				forget(player);
				PhantomHunterOutfit.rebuild(player);
			}
			return;
		}
		PhantomHunterOutfit.retune(player);
		if (known(player) == null)
		{
			// Включили на ходу: карточку заводит сборка автобоя.
			PhantomHunterOutfit.rebuild(player);
		}
		final Fight fight = known(player);
		if (fight == null)
		{
			return;
		}
		fight.tickedAt = now;
		if (STARTED.compareAndSet(false, true))
		{
			ThreadPool.scheduleAtFixedRate(PhantomClassCards::beat, STEP, STEP);
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_DEATH, (OnCreatureDeath event) -> onDeath(event.getAttacker(), event.getTarget()), PhantomClassCards.class));
			Containers.Global().addListener(new FunctionEventListener(Containers.Global(), EventType.ON_CREATURE_SKILL_USE, (OnCreatureSkillUse event) -> mayCast(event) ? null : new TerminateReturn(true, false, false), PhantomClassCards.class));
		}
		if ((fight.card != null) && !inForm(player, fight.card))
		{
			turn(player, fight, now);
			pull(player, fight, now);
			toggles(player, fight, now);
			fury(player, fight);
		}
		sync(player, fight, now);
	}

	/** Охота идёт, но на этом такте до боя может и не дойти: призывает, лечит слугу. */
	static void hunts(Player player, long now)
	{
		final Fight fight = known(player);
		if ((fight != null) && (fight.tickedAt != 0))
		{
			fight.formTarget = 0;
			fight.tickedAt = now;
		}
	}

	/** Такт охотника кончился. Если вела его не охота — дуэль, дорога, ивент, осада, рейд, город, — урезанная очередь там ни к чему. Сидящий отдыхает на споте: встанет — такты пойдут снова. */
	static void settle(Player player, long now)
	{
		final Fight fight = known(player);
		if ((fight != null) && (fight.tickedAt != now) && !player.isSitting())
		{
			// Щит с мечом — сразу, а не после пятисекундного выхода: закупка в городе увидела бы пустую руку и купила бы второй щит.
			PhantomCardGear.restore(player);
			leaveForm(player, fight.card);
			release(player);
		}
	}

	/**
	 * Вся очередь на месте, посох убран. Единственное место, где карточка отпускает автобой: зовут, когда охота кончилась, ключ выключен, началась дуэль, стадион, босс или драка с игроком.
	 * Режет снова только следующий такт охоты.
	 */
	static void release(Player player)
	{
		final Fight fight = known(player);
		if (fight != null)
		{
			synchronized (fight)
			{
				full(player, fight);
				fight.formTarget = 0;
				fight.tickedAt = 0;
			}
		}
	}

	/** @return очередь сейчас полная и карточка её не ведёт: дорога, босс, игрок, чужой такт */
	static boolean released(Player player)
	{
		final Fight fight = known(player);
		return (fight == null) || fight.whole;
	}

	private static void full(Player player, Fight fight)
	{
		if (!fight.closed && inForm(player, fight.card))
		{
			// Switch Stance ещё не закончился. Очередь обычных умений вернётся при следующей сверке.
			waitForForm(player, fight);
			return;
		}
		if (fight.closed || (fight.known == null))
		{
			return;
		}
		if (fight.whole)
		{
			// Другая цель или передача управления: не ждём следующей общей сверки.
			trim(player, fight);
			return;
		}
		fight.whole = true;
		fight.waiting = false;
		fight.staff = false;
		put(player, fight.strikes);
		fight.held.clear();
		sneaks(player, fight, false);
		if (fight.card != null)
		{
			// Под неуязвимостью — не раньше, чем она кончится.
			charge(player, fight, PhantomHuntersConfig.HUNTER_COMBAT_FIXES && (fight.escapeUntil == 0));
			quiet(player, fight.card);
		}
		if (PhantomHunterOutfit.caster(player) && !player.isCursedWeaponEquipped() && !fight.known.isEmpty())
		{
			sheathe(player);
		}
		trim(player, fight);
	}

	private static void beat()
	{
		final long now = System.currentTimeMillis();
		for (Map.Entry<Integer, Fight> entry : FIGHTS.entrySet())
		{
			final Fight fight = entry.getValue();
			final Player player = fight.owner.get();
			if (player == null)
			{
				FIGHTS.remove(entry.getKey(), fight);
				continue;
			}
			if ((fight.known == null) || !player.isOnline())
			{
				continue;
			}
			try
			{
				if (fight.tickedAt == 0)
				{
					trim(player, fight);
				}
				else if (!enabled() || (((now - fight.tickedAt) > STALE) && !player.isSitting()))
				{
					release(player);
				}
				else if ((now - fight.tickedAt) <= STALE)
				{
					shield(player, fight);
					sync(player, fight, now);
					if (fight.formTarget != 0)
					{
						formBeat(player, fight, now);
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.warning(PhantomClassCards.class.getSimpleName() + ": " + player.getName() + ": " + e);
				fight.tickedAt = 0;
			}
		}
	}

	/**
	 * Добил моба. Нового автобой возьмёт раньше общей сверки, а в очереди удары под прежнего, и у мага, которого били вплотную, ещё включён посох: сверить сразу.
	 * Событие приходит из потока удара, поэтому сама сверка — в своём.
	 */
	private static void onDeath(Creature attacker, Creature target)
	{
		final Player player = (attacker == null) || !(target instanceof Monster) ? null : attacker.asPlayer();
		final Fight fight = player == null ? null : known(player);
		if ((fight != null) && (fight.tickedAt != 0) && (fight.target == target.getObjectId()))
		{
			ThreadPool.execute(() ->
			{
				sync(player, fight, System.currentTimeMillis());
				if ((fight.card != null) && player.isAutoPlaying() && !player.isDead() && worn(player) && hitters(player, ESCAPE_RANGE).isEmpty() && !PhantomHunterManager.inDanger(player))
				{
					// Отдых решает такт охотника, а он раз в две секунды: автобой успел бы взять нового моба, и так без конца, до самой смерти. Охота включит его снова.
					AutoPlayTaskManager.getInstance().stopAutoPlay(player);
				}
			});
		}
	}

	/** Пора отдыхать: HP ниже его порога, того же, что у такта охотника, или мало нужной ему маны. */
	private static boolean worn(Player player)
	{
		final Mana mana = mana(player);
		return (share(player) < PhantomHunterManager.restHp(player, PhantomData.getInstance().getTemplate(player.getName()))) || ((mana != null) && tired(player, mana));
	}

	private static void sync(Player player, Fight fight, long now)
	{
		synchronized (fight)
		{
			if (fight.closed || (fight.known == null))
			{
				return;
			}
			final Monster target = (player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() ? mob : null;
			watch(player, fight, target, now);
			if (now < fight.escapeUntil)
			{
				// Заряд, удар или баф из очереди снял бы неуязвимость.
				fight.whole = false;
				put(player, List.of());
				charge(player, fight, false);
				return;
			}
			final boolean led = player.isInDuel() || player.isInOlympiadMode() || facesPlayer(player);
			if (led || ((target != null) && target.isRaid()))
			{
				// На стадионе, в дуэли и в драке с игроком порядок ставят другие: вернуть всё один раз и не мешать.
				full(player, fight);
				return;
			}
			fight.whole = false;
			if (inForm(player, fight.card))
			{
				waitForForm(player, fight);
				return;
			}
			if (fight.staff && (target == null))
			{
				return; // между мобами остаётся при посохе: следующий, скорее всего, такой же
			}
			final boolean caster = PhantomHunterOutfit.caster(player);
			// Умение по нежити: пока моба нет, не угадать, чем его встретить.
			final boolean opening = caster && (opening(player, fight, target) || ((target == null) && (fight.card != null) && fight.card.attacks().stream().anyMatch(line -> line.is("undead"))));
			if (now < fight.pressedUntil)
			{
				if (!player.isCastingNow())
				{
					put(player, List.of());
					return;
				}
				fight.pressedUntil = 0;
			}
			final List<Integer> behind = caster || opening ? null : sneak(player, fight, target, now);
			final List<Integer> wanted = opening ? List.of() : behind != null ? behind : wanted(player, fight, target, now);
			// Чего ждёт пустая очередь, говорим раньше, чем опустошим её: рядом её читают без замка. Отстали ли заклинания, видно только по мобу.
			fight.waiting = caster && wanted.isEmpty() && !fight.known.isEmpty() && (opening || (target == null) || servitorLeads(player));
			if (caster && !opening)
			{
				staff(player, fight, wanted.isEmpty() && !fight.waiting);
			}
			put(player, wanted);
			sneaks(player, fight, behind != null);
			if ((fight.card != null) && (fight.card.value("charge", 0) != 0))
			{
				charge(player, fight, PhantomClassCardModel.charges(fight.card, fight.known, view(player, fight, target, distance(player, target), now), (target != null) && begun(player, target)));
			}
			// Без автобоя атаку посохом ставят другие: спор за моба, помощь живому, пати, где у мага кончилась мана.
			if (caster && !fight.staff && player.isAutoPlaying())
			{
				// Моба, который бил вплотную, уже нет: к новому маг пошёл бы с посохом. Начатую атаку сервер возвращает и после каста.
				if (player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION))
				{
					PhantomHunterOutfit.syncMelee(player);
				}
				if (!player.isCastingNow() && (player.getAI().getIntention() == Intention.ATTACK) && !player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION))
				{
					player.abortAttack();
					player.getAI().setIntentionActive();
				}
			}
		}
	}

	private static Skills skills(Player player, Fight fight, Monster target)
	{
		return new Skills()
		{
			@Override
			public boolean marked(int skillId)
			{
				return PhantomClassCards.marked(player, target, skillId);
			}

			@Override
			public boolean taken(int skillId)
			{
				return friendMarks(player, target, skillId);
			}

			@Override
			public boolean ready(int skillId)
			{
				return PhantomClassCards.ready(player, skillId);
			}

			@Override
			public int tries(int skillId)
			{
				return (target != null) && (target.getObjectId() == fight.target) ? fight.tries.getOrDefault(skillId, 0) : 0;
			}

			@Override
			public double cost(int skillId)
			{
				return PhantomClassCards.cost(player, skillId);
			}

			@Override
			public double failure(int skillId)
			{
				return target == null ? 0 : PhantomClassCards.failure(spell(player, skillId), target.getLevel());
			}

			@Override
			public boolean lone(int range)
			{
				return (target != null) && World.getVisibleObjectsInRange(target, Monster.class, range).stream().noneMatch(mob -> (mob != target) && !mob.isAlikeDead());
			}

			@Override
			public long count(int itemId)
			{
				return PhantomHunterOutfit.count(player, itemId);
			}

			@Override
			public int pack(int skillId)
			{
				return target == null ? 0 : PhantomAreaSkills.pack(player, target, spell(player, skillId), spare(player, fight));
			}
		};
	}

	// ---------- Заход за спину ----------

	/**
	 * Кинжал один на один: мирного моба обходит и открывает бой ударом в спину. Пока не ударил, автоатака снята и очередь пуста. Без автобоя (спор за моба, помощь живому) не обходит:
	 * ударить из-за спины было бы некому.
	 * @return что жать, пока обходит; {@code null} — дерётся как обычно
	 */
	private static List<Integer> sneak(Player player, Fight fight, Monster target, long now)
	{
		if ((fight.card == null) || (fight.card.value("sneak", 0) == 0) || player.isInParty() || ((target != null) && (!player.isAutoPlaying() || begun(player, target) || target.isInCombat() || target.isAggressive())))
		{
			return null;
		}
		// Удар проверяем так, будто за спиной уже стоит: сейчас важно, готов ли он и хватает ли на него маны.
		final View view = view(player, fight, target, 0, now);
		view.now().addAll(Set.of("back", "notFront"));
		final List<Integer> openers = PhantomClassCardModel.openers(fight.card, fight.known, view, skills(player, fight, target));
		if (openers.isEmpty())
		{
			return null;
		}
		return target == null ? List.of() : switch (PhantomFlank.sneak(player, target, now))
		{
			case BEHIND -> openers;
			case WALKS -> List.of();
			case GIVES_UP -> null;
		};
	}

	private static void sneaks(Player player, Fight fight, boolean on)
	{
		if (fight.sneaking == on)
		{
			return;
		}
		fight.sneaking = on;
		if (on)
		{
			sheathe(player);
		}
		else if (!player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION))
		{
			player.getAutoUseSettings().getAutoActions().add(AUTO_ATTACK_ACTION);
		}
	}

	// ---------- Переключатели и отход ----------

	/** Держит включённым то, что в карточке, пока идёт бой и хватает своего HP и маны. */
	private static void toggles(Player player, Fight fight, long now)
	{
		if (fight.card.toggles().isEmpty() || player.isCastingNow() || player.isSitting() || player.isDead())
		{
			return;
		}
		final Monster target = (player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() ? mob : null;
		if ((target != null) && begun(player, target))
		{
			fight.foughtAt = now;
		}
		final View view = view(player, fight, target, distance(player, target), now);
		for (Toggle toggle : fight.card.toggles())
		{
			final Skill skill = player.getKnownSkill(toggle.id());
			if ((skill == null) || !skill.isToggle())
			{
				continue;
			}
			final int turn = PhantomClassCardModel.turn(toggle, player.isAffectedBySkill(toggle.id()), (now - fight.foughtAt) < FIGHT_OVER, view);
			if (turn < 0)
			{
				player.stopSkillEffects(SkillFinishType.REMOVED, toggle.id());
			}
			else if ((turn > 0) && (PhantomTactics.usable(player, toggle.id()) != null) && PhantomCompat.weaponFits(player, skill))
			{
				PhantomCompat.useMagic(player, skill, false, false);
			}
		}
	}

	/** Садится, уходит со спота или его забирает хозяин: гаснет всё, что берёт HP или ману. Бесплатное (Dark Armor) остаётся. */
	private static void quiet(Player player, Card card)
	{
		for (Toggle toggle : card.toggles())
		{
			if (toggle.costly() && player.isAffectedBySkill(toggle.id()))
			{
				player.stopSkillEffects(SkillFinishType.REMOVED, toggle.id());
			}
		}
	}


	/**
	 * После неуязвимости или невидимости только отходит: первый же удар или глоток снял бы её.
	 * @return занят отходом
	 */
	static boolean escapes(Player player, long now)
	{
		final Fight fight = known(player);
		if ((fight == null) || (fight.escapeUntil == 0))
		{
			return false;
		}
		if (enabled() && (now < fight.escapeUntil) && !player.isDead() && (player.isCastingNow() || !hitters(player, ESCAPE_RANGE).isEmpty()))
		{
			if (!player.isCastingNow() && !player.isMoving())
			{
				PhantomMageRetreat.flee(player, now);
			}
			return true;
		}
		escaped(player, fight);
		synchronized (fight)
		{
			if (fight.whole && (fight.card != null))
			{
				charge(player, fight, PhantomHuntersConfig.HUNTER_COMBAT_FIXES);
			}
		}
		return false;
	}

	// ---------- Что выбирает карточка ----------

	private static List<Integer> wanted(Player player, Fight fight, Monster target, long now)
	{
		final double distance = distance(player, target);
		List<Integer> queue = fight.known;
		final boolean leads = servitorLeads(player);
		if (fight.card != null)
		{
			final Skills skills = skills(player, fight, target);
			// Пока бой ведёт слуга, паузы хозяин ничем не заполняет: копит ману.
			final Card card = leads ? fight.card.only(line -> !line.filler()) : fight.card;
			final View view = view(player, fight, target, distance, now);
			queue = PhantomClassCardModel.queue(card, fight.known, view, skills);
			if ((target != null) && PhantomHunterOutfit.caster(player) && PhantomClassCardModel.opens(card, queue))
			{
				// Замедление ложится и там, где урон уже срывается. Но только если дальше есть чем бить: с посохом замедлять незачем.
				final List<Integer> next = PhantomClassCardModel.queue(card.only(line -> !line.fresh()), fight.known.stream().filter(id -> !PhantomClassCardModel.opens(card, List.of(id))).toList(), view, skills);
				if (!PhantomClassCardModel.current(next, skills::failure, skills::ready, leads).isEmpty())
				{
					return queue;
				}
				queue = next;
			}
		}
		if (!PhantomHunterOutfit.caster(player))
		{
			// Сначала Spoil: удары ждут, пока он выйдет, но не дольше, чем велит карточка.
			if ((fight.card != null) && (target != null) && ((now - fight.targetAt) < (fight.card.value("spoilWait", 0) * 1000L)) && PhantomSpoil.opens(player, target))
			{
				return List.of();
			}
			final double reserve = reserve(player);
			return reserve == 0 ? queue : queue.stream().filter(id -> (player.getCurrentMp() - cost(player, id)) >= reserve).toList();
		}
		if (distance > CLOSE_CAST)
		{
			final List<Integer> far = queue.stream().filter(id -> reaches(player.getKnownSkill(id), distance)).toList();
			// Кроме ударов в упор ничего и нет — придётся подойти.
			queue = far.isEmpty() ? queue : far;
		}
		return target == null ? queue : PhantomClassCardModel.current(queue, id -> failure(player.getKnownSkill(id), target.getLevel()), id -> ready(player, id), leads);
	}

	/**
	 * Отход ({@link PhantomMageRetreat}) связывает и оглушает мимо очереди, но по той же карточке: неприкосновенный запас маны цел, а попытки по этому мобу общие.
	 * @return умением можно вязать этого моба
	 */
	static boolean mayHold(Player player, Monster mob, Skill skill)
	{
		final Fight fight = enabled() ? known(player) : null;
		final Card card = fight == null ? null : fight.card;
		if (card == null)
		{
			return true;
		}
		if ((player.getCurrentMp() - cost(player, skill.getId())) < reserve(player))
		{
			return false;
		}
		final int limit = card.attacks().stream().filter(line -> line.fresh() && (line.id() == skill.getId())).mapToInt(line -> line.term("tries")).max().orElse(0);
		return (limit == 0) || (fight.target != mob.getObjectId()) || (fight.tries.getOrDefault(skill.getId(), 0) < limit);
	}

	/** Не на откате, и зарядов с расходником хватает: иначе то, что жмут первым делом, без них заперло бы очередь. */
	private static boolean ready(Player player, int skillId)
	{
		final Skill skill = spell(player, skillId);
		return (skill != null) && !player.isSkillDisabled(skill) && (player.getCharges() >= skill.getChargeConsumeCount()) && ((skill.getItemConsumeCount() <= 0) || (player.getInventory().getInventoryItemCount(skill.getItemConsumeId(), -1) >= skill.getItemConsumeCount()));
	}

	/** @return сколько зарядов он умеет набрать: столько, какого уровня умение; 0 — не набирает */
	private static int fullCharges(Player player, Card card)
	{
		final Skill skill = card.value("charge", 0) == 0 ? null : player.getKnownSkill(card.value("charge", 0));
		return skill == null ? 0 : skill.getLevel();
	}

	/** Заряжает автобой, умением из своих бафов и посреди ударов тоже: карточка говорит ему, когда пора. */
	private static void charge(Player player, Fight fight, boolean on)
	{
		final int id = fight.card == null ? 0 : fight.card.value("charge", 0);
		if ((id == 0) || (player.getKnownSkill(id) == null) || (player.getAutoUseSettings().getAutoBuffs().contains(id) == on))
		{
			return;
		}
		if (on)
		{
			player.getAutoUseSettings().getAutoBuffs().add(id);
		}
		else
		{
			player.getAutoUseSettings().getAutoBuffs().remove(Integer.valueOf(id));
		}
	}

	/**
	 * Можно ли это умение сейчас по этой цели. Жмут его три разных пути — очередь автобоя, такт напарника (пати, дуэль, стадион, рейд) и удар по белому, — и каждый спрашивает здесь до нажатия.
	 * Удар в спину в лицо не проходит никогда, удар за своё HP побитому дорог, а под неуязвимостью любое умение её снимет.
	 */
	static boolean may(Player player, Skill skill, WorldObject target)
	{
		final Fight fight = enabled() && (skill != null) ? known(player) : null;
		if (fight == null)
		{
			return true;
		}
		if (fight.escapeUntil > System.currentTimeMillis())
		{
			// Само спасение могло ещё ждать конца замаха.
			return (fight.card != null) && fight.card.list("escape").stream().anyMatch(way -> way.id() == skill.getId());
		}
		if (formBlocks(player, skill))
		{
			return false;
		}
		if (fight.card == null)
		{
			return true;
		}
		// В дороге и после пробуждения порядок свободный. По обычному мобу условия каждой строки всё равно действуют.
		final boolean named = fight.card.names(skill.getId());
		if (fight.whole && (target instanceof Monster mob) && !mob.isAlikeDead() && !mob.isRaid() && !player.isInDuel() && !player.isInOlympiadMode() && (named || fight.otherStrike(skill.getId())))
		{
			final View view = view(player, fight, mob, distance(player, mob), System.currentTimeMillis());
			return PhantomClassCardModel.permits(fight.card, named ? skill.getId() : PhantomClassCardModel.ANY, skill.getId(), view, skills(player, fight, mob));
		}
		if (!named)
		{
			return true;
		}
		// На боссе и против игрока очередь полная. Даже там воин не тратит ману на вампирик при полном HP.
		if (skill.isMagic() && !PhantomHunterOutfit.caster(player) && fight.card.attacks().stream().filter(line -> line.id() == skill.getId()).noneMatch(line -> drainFits(player, line)))
		{
			return false;
		}
		final Set<String> states = new HashSet<>();
		if (target instanceof Creature creature)
		{
			position(player, creature, states);
		}
		return PhantomClassCardModel.still(fight.card, skill.getId(), new View(share(player) * 100, 0, 0, 100, 0, 0, 0, states));
	}

	/**
	 * Последняя страховка, перед самым кастом: пока умение шло к мобу, тот обернулся, а своего HP стало меньше. Отката отменённый каст не ставит и сбивает атаку, поэтому до него доходить не должно:
	 * сперва спрашивают {@link #may}.
	 */
	private static boolean mayCast(OnCreatureSkillUse event)
	{
		final Player player = (event.getCaster() instanceof Player) && enabled() ? (Player) event.getCaster() : null;
		final Fight fight = player == null ? null : known(player);
		if ((fight == null) || (!inForm(player, fight.card) && (fight.escapeUntil == 0) && !fight.otherStrike(event.getSkill().getId()) && ((fight.card == null) || !fight.card.names(event.getSkill().getId()))))
		{
			return true;
		}
		final List<WorldObject> targets = PhantomCompat.skillTargets(event);
		final WorldObject target = targets.isEmpty() ? null : targets.get(0);
		// Удар вокруг себя: в событии сам игрок, а число мобов считали вокруг него по выбранной цели.
		if (fight.whole && ((target == player) || (target == null)) && (fight.card != null) && fight.card.attacks().stream().anyMatch(line -> (line.id() == event.getSkill().getId()) && line.is("pack")))
		{
			return may(player, event.getSkill(), player.getTarget());
		}
		// А на High Five в событии все мобы круга в случайном порядке, и цель игрока в этот миг — он сам. Выбранный моб среди них: строка подошла хоть одному — бьёт, мирный рядом не подпустит ни к одному.
		if (fight.whole && (event.getSkill().getCastRange() <= 0) && (targets.size() > 1))
		{
			return targets.stream().anyMatch(one -> may(player, event.getSkill(), one));
		}
		return may(player, event.getSkill(), target);
	}

	/** Занят своим и бить сейчас не должен: отходит под неуязвимостью или нажал своё умение и ждёт конца замаха. */
	static boolean busy(Player player, long now)
	{
		if (escapes(player, now))
		{
			return true;
		}
		final Fight fight = enabled() ? known(player) : null;
		return (fight != null) && (now < fight.pressedUntil) && !player.isCastingNow();
	}


	private static void position(Player player, Creature target, Set<String> states)
	{
		put(states, "back", PhantomFlank.behind(player, target));
		put(states, "notFront", !PhantomFlank.front(player, target));
	}



	/**
	 * Очередь мага пуста намеренно: ждёт слугу или смотрит, зашло ли замедление. Мана тут ни при чём, и посох ему не нужен. Пустая очередь бывает ещё двух видов: заклинания отстали
	 * ({@link #melee}) или автобоя у него нет вовсе. Нехватка маны очередь не опустошает. Кто смотрит на пустоту очереди, спрашивает и здесь.
	 */
	static boolean waits(Player player)
	{
		final Fight fight = known(player);
		return (fight != null) && fight.waiting && player.getAutoUseSettings().getAutoSkills().isEmpty();
	}

	/** Маг, у которого проходящих заклинаний не осталось: бьёт посохом. */
	static boolean melee(Player player)
	{
		final Fight fight = known(player);
		return (fight != null) && fight.staff;
	}

	/** Перед ним игрок, с которым он может драться: карточка — про мобов, а удар по игроку выбирают из всей очереди. */
	private static boolean facesPlayer(Player player)
	{
		return (player.getTarget() instanceof Player other) && (other != player) && (other.isAutoAttackable(player) || !player.isInParty());
	}

	/** @return сколько маны стоит обычный выстрел; 0 — бьёт не луком или выстрел её не тратит (арбалет, Silent Mind) */
	private static double shot(Player player)
	{
		final Weapon weapon = PhantomHunterOutfit.caster(player) ? null : player.getActiveWeaponItem();
		return (weapon == null) || !weapon.getItemType().isRanged() ? 0 : PhantomCompat.shotMana(player, weapon.getMpConsume());
	}

	/** @return мана на столько Spoil, сколько велит карточка; 0 — он не спойлер или карточка о запасе молчит */
	private static double spoils(Player player, String key)
	{
		final Card card = card(player);
		final int count = card == null ? 0 : card.value(key, 0);
		return count > 0 ? PhantomSpoil.cost(player) * count : 0;
	}

	/** Мана, которую удары не трогают: у мастера — на нового голема, у лучника — на обычные выстрелы, у спойлера — на Spoil, если так велит карточка. */
	private static double reserve(Player player)
	{
		if (PhantomHunterOutfit.caster(player))
		{
			return 0;
		}
		return Math.min(player.getMaxMp() / 2.0, Math.max(shot(player) * SHOTS_KEEP, Math.max(spoils(player, "spoilKeep"), PhantomSummoner.golem(player))));
	}

	/**
	 * Маг кастует то, что вешает на моба эффект: пока не видно, повис ли он, следующего удара не решить. Без этой паузы автобой успевал бы нажать и повтор по уже замедленному,
	 * и главный удар вместо второй попытки.
	 */
	private static boolean opening(Player player, Fight fight, Monster target)
	{
		if ((target == null) || (fight.card == null) || !player.isCastingNow() || !PhantomHunterOutfit.caster(player))
		{
			return false;
		}
		final int casting = PhantomCompat.castingSkillId(player);
		return fight.card.attacks().stream().anyMatch(line -> line.fresh() && (line.id() == casting) && !marked(player, target, line.mark() > 0 ? line.mark() : casting));
	}

	/** Ведомый в пати и напарник: мана-банка в слоте автобоя, и докупает он их сам ({@code partySupplies}). */
	private static boolean drinksMana(Player player)
	{
		return player.isInParty() && (PhantomCompat.autoManaItem(player) > 0);
	}

	private static View view(Player player, Fight fight, Monster target, double distance, long now)
	{
		final double hp = share(player) * 100;
		// Кто пьёт ману из банок, тому пороги карточки только мешают: сбережённое и так вернулось бы.
		final double mp = drinksMana(player) ? 100 : (player.getCurrentMp() * 100) / Math.max(1, player.getMaxMp());
		final Set<String> states = new HashSet<>();
		put(states, "few", fight.card.asks("few") && (hitters(player, MELEE).size() < FEW));
		put(states, "pressed", (hp < 50) || (fight.card.asks("pressed") && (hitters(player, MELEE).size() > 1)));
		put(states, "party", player.isInParty());
		put(states, "solo", !player.isInParty());
		put(states, "form", inForm(player, fight.card));
		put(states, "healer", player.isInParty() && fight.card.asks("healer") && player.getParty().getMembers().stream().anyMatch(member -> (member != player) && !member.isDead() && "HEALER".equals(PhantomBufferSets.classRole(member)) && (player.calculateDistance2D(member) <= HEALER_NEAR)));
		if (target != null)
		{
			put(states, "undead", target.isUndead());
			put(states, "begun", begun(player, target));
			put(states, "tough", tough(target));
			if (distance <= MELEE)
			{
				position(player, target, states);
			}
			final WorldObject victim = PhantomHunterOutfit.victimOf(target);
			put(states, "calm", !target.isInCombat() && (share(target) >= 1));
			put(states, "hitsMe", victim == player);
			put(states, "held", (victim != null) && (victim != player));
			put(states, "engaged", !servitorLeads(player) || target.isInCombat() || (share(target) < 1) || ((now - fight.targetAt) > ENGAGE_WAIT));
		}
		// Неприкосновенный запас вычитаем сразу: иначе удар и умение, ради которого он маны не трогал, рассчитывали бы на один и тот же остаток.
		return new View(hp, mp, player.getCurrentMp() - reserve(player), target == null ? 100 : share(target) * 100, distance, player.getCharges(), fight.card == null ? 0 : fullCharges(player, fight.card), states);
	}

	/** Моб уже дерётся с ним или со своими. */
	private static boolean begun(Player player, Monster mob)
	{
		if (share(mob) < 1)
		{
			return true;
		}
		final WorldObject victim = mob.isInCombat() ? PhantomHunterOutfit.victimOf(mob) : null;
		final Player whose = victim == null ? null : victim.asPlayer();
		return (whose != null) && ((whose == player) || (player.isInParty() && player.getParty().getMembers().contains(whose)));
	}

	/** Толстый моб или чемпион: на обычном метка, ослабление и удар за своё HP не успевают окупиться. Рейдовый босс — разговор отдельный. */
	static boolean tough(Monster mob)
	{
		return !mob.isRaid() && (mob.isChampion() || (PhantomSpotWeights.health(mob) >= HARD));
	}

	private static void put(Set<String> states, String state, boolean on)
	{
		if (on)
		{
			states.add(state);
		}
	}


	private static double distance(Player player, Monster target)
	{
		return target == null ? -1 : Math.max(0, player.calculateDistance2D(target) - player.getTemplate().getCollisionRadius() - target.getTemplate().getCollisionRadius());
	}

	/** Кто бьёт его ближе этого. */
	private static List<Monster> hitters(Player player, int range)
	{
		final List<Monster> hitters = new ArrayList<>();
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, range))
		{
			if (!mob.isAlikeDead() && mob.isInCombat() && (PhantomHunterOutfit.victimOf(mob) == player))
			{
				hitters.add(mob);
			}
		}
		return hitters;
	}

	/** У воина даже в полной очереди вампирик ждёт ранения и оставляет ману на защиту. */
	private static boolean drainFits(Player player, PhantomClassCardModel.Attack line)
	{
		if (!line.is("selfBelow"))
		{
			return true;
		}
		final double mp = player.getCurrentMp();
		return (share(player) * 100 < line.term("selfBelow")) && (mp * 100 > player.getMaxMp() * line.term("manaAbove"))
			&& (mp - cost(player, line.id()) >= line.saves().stream().mapToDouble(id -> cost(player, id)).sum());
	}

	private static double cost(Player player, int skillId)
	{
		final Skill skill = spell(player, skillId);
		return skill == null ? 0 : player.getStat().getMpConsume(skill) + player.getStat().getMpInitialConsume(skill);
	}

	/** @return в скольких случаях из ста заклинание по мобу этого уровня сорвётся */
	static double failure(Skill skill, int level)
	{
		return (skill == null) || !skill.isMagic() || !PlayerConfig.CALCULATE_MAGIC_SUCCESS_BY_SKILL_MAGIC_LEVEL ? 0 : PhantomClassCardModel.failure(skill.getMagicLevel(), level);
	}

	/** Заклинаний, которые проходят, не осталось: дальше бьёт посохом. */
	private static void staff(Player player, Fight fight, boolean staff)
	{
		if (staff && !player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION))
		{
			player.getAutoUseSettings().getAutoActions().add(AUTO_ATTACK_ACTION);
		}
		else if (!staff && fight.staff)
		{
			sheathe(player);
		}
		fight.staff = staff;
	}

	/** Маг снова маг: автоатака снята, и начатая тоже. */
	private static void sheathe(Player player)
	{
		if (player.getAutoUseSettings().getAutoActions().remove(AUTO_ATTACK_ACTION) && (player.getAI().getIntention() == Intention.ATTACK))
		{
			player.abortAttack();
			player.getAI().setIntentionActive();
		}
	}

	/** Товарищ по пати уже кастует это по той же цели: пачка магов, открывая бой, замедляла одного моба вчетвером. */
	private static boolean friendMarks(Player player, Monster target, int skillId)
	{
		if ((target == null) || !player.isInParty())
		{
			return false;
		}
		for (Player friend : player.getParty().getMembers())
		{
			if ((friend != player) && friend.isCastingNow() && (friend.getTarget() == target) && (PhantomCompat.castingSkillId(friend) == skillId))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean marked(Player player, Monster target, int skillId)
	{
		if (target == null)
		{
			return false;
		}
		if (target.isAffectedBySkill(skillId))
		{
			return true;
		}
		final Skill skill = player.getKnownSkill(skillId);
		return (skill != null) && (skill.getAbnormalType() != AbnormalType.NONE) && (PhantomCompat.buffByAbnormal(target, skill.getAbnormalType()) != null);
	}

	private static boolean reaches(Skill skill, double distance)
	{
		return (skill == null) || (skill.getCastRange() <= 0) || (skill.getCastRange() > CLOSE_CAST) || (distance <= (skill.getCastRange() + CLOSE_MARGIN));
	}

	/** Удар с уроном и не за расходник: камни на массовый удар по одному боссу или сопернику не тратит. */
	private static boolean strikes(Skill skill)
	{
		return PhantomHunterOutfit.strikes(skill) && (skill.getItemConsumeCount() <= 0);
	}

	/** Массовым ударом, который назван в карточке, сейчас правит она: порог маны, своего HP и запаса у неё свои, и {@link PhantomAreaSkills} его не трогает. */
	static boolean rules(Player player, int skillId)
	{
		final Fight fight = enabled() ? known(player) : null;
		return (fight != null) && (fight.tickedAt != 0) && (fight.card != null) && (inForm(player, fight.card) || fight.card.names(skillId));
	}

	/**
	 * Отпущенная очередь идёт, как шла, и порядок в ней ставят другие, но жмёт её автобой: в дороге, на боссе, в драке с игроком. Сам он о карточке не спросит, поэтому то, чего сейчас
	 * нельзя ({@link #may}), вынимается, а как станет можно — встаёт на прежнее место. Условия по мобу действуют и здесь, в том числе число целей и уже наложенный эффект.
	 * Без автобоя очередь цела, напарник сам спрашивает перед нажатием.
	 */
	private static void trim(Player player, Fight fight)
	{
		synchronized (fight)
		{
			final boolean auto = player.isAutoPlaying();
			if (fight.closed || !fight.whole || (fight.card == null))
			{
				return;
			}
			final List<Integer> queue = player.getAutoUseSettings().getAutoSkills();
			final WorldObject target = player.getTarget();
			if ((fight.tickedAt == 0) && ((target instanceof Monster) || (fight.target != 0)))
			{
				// Попытки относятся к одному мобу. У напарника нет автобоя, но проверяет их тот же may.
				watch(player, fight, (target instanceof Monster mob) && !mob.isAlikeDead() ? mob : null, System.currentTimeMillis());
			}
			if (!auto && fight.held.isEmpty())
			{
				return;
			}
			// Два удара могут вернуться в разное время. Места считаем в полной очереди, сохраняя чужой порядок остальных.
			final List<Integer> order = new ArrayList<>(queue);
			for (Map.Entry<Integer, Integer> entry : fight.held.entrySet())
			{
				if (!order.contains(entry.getKey()))
				{
					order.add(Math.min(entry.getValue(), order.size()), entry.getKey());
				}
			}
			fight.held.clear();
			for (int i = 0; i < order.size(); i++)
			{
				final Integer id = order.get(i);
				if (auto && !may(player, player.getKnownSkill(id), target))
				{
					fight.held.put(id, i);
					queue.remove(id);
				}
				else if (!queue.contains(id))
				{
					queue.add(Math.min(i - fight.held.size(), queue.size()), id);
				}
			}
			// У мага все доступные удары могут быть по нежити или по группе. Оставлять его без автоатаки тогда нельзя.
			if (!order.isEmpty() && PhantomHunterOutfit.caster(player) && !player.isCursedWeaponEquipped() && (fight.escapeUntil == 0))
			{
				final boolean empty = auto && queue.isEmpty() && (target instanceof Monster mob) && !mob.isAlikeDead();
				fight.waiting = empty && servitorLeads(player);
				staff(player, fight, empty && !fight.waiting);
			}
		}
	}

	/** Массовый удар, который поставил {@link PhantomAreaSkills}, остаётся первым. Пустым список по дороге не бывает: его читает автобой. */
	private static void put(Player player, List<Integer> wanted)
	{
		final List<Integer> queue = player.getAutoUseSettings().getAutoSkills();
		final Integer area = PhantomAreaSkills.queued(player);
		final List<Integer> next = new ArrayList<>(wanted);
		if ((area != null) && queue.contains(area) && !rules(player, area) && (PhantomCompat.formId(player) == 0))
		{
			next.remove(area);
			next.add(0, area);
		}
		if (next.equals(queue))
		{
			return;
		}
		for (int i = 0; i < next.size(); i++)
		{
			if (i < queue.size())
			{
				queue.set(i, next.get(i));
			}
			else
			{
				queue.add(next.get(i));
			}
		}
		while (queue.size() > next.size())
		{
			queue.remove(queue.size() - 1);
		}
		player.getAutoUseSettings().resetSkillOrder();
	}

	/** Что произошло с прошлой сверки: новый моб, каст, пропущенный удар, опыт. */
	private static void watch(Player player, Fight fight, Monster target, long now)
	{
		final int id = target == null ? 0 : target.getObjectId();
		final double mp = player.getCurrentMp();
		if (id != fight.target)
		{
			if ((fight.target != 0) && (fight.mpAtStart > mp))
			{
				final double spent = fight.mpAtStart - mp;
				fight.spent = fight.spent == 0 ? spent : ((fight.spent * 2) + spent) / 3;
			}
			fight.previous = fight.target == 0 ? fight.previous : fight.target;
			fight.target = id;
			fight.targetAt = now;
			fight.buffs = id == 0 ? fight.buffs : 0;
			fight.mpAtStart = mp;
			fight.tries.clear();
		}
		final int casting = player.isCastingNow() ? PhantomCompat.castingSkillId(player) : 0;
		if ((casting != 0) && (casting != fight.casting))
		{
			fight.tries.merge(casting, 1, Integer::sum);
		}
		// Умение тратит HP само (Body To Mind, Crush of Doom, Soul of Sagittarius): это не удар.
		final boolean spends = bleeds(player, casting) || bleeds(player, fight.casting);
		fight.casting = casting;
		final double hp = player.getCurrentHp();
		if ((hp < (fight.hp - 1)) && !spends)
		{
			fight.hits = (now - fight.hitAt) > HITS_ROW ? 1 : fight.hits + 1;
			fight.hitAt = now;
		}
		fight.hp = hp;
		final long exp = player.getExp();
		if ((fight.exp > 0) && (exp > fight.exp))
		{
			fight.gain = exp - fight.exp;
		}
		fight.exp = exp;
	}

	private static boolean bleeds(Player player, int skillId)
	{
		final Skill skill = skillId == 0 ? null : player.getKnownSkill(skillId);
		return (skill != null) && (skill.getHpConsume() > 0);
	}

	private static double share(Creature creature)
	{
		return creature.getCurrentHp() / Math.max(1, creature.getMaxHp());
	}

	private static void turn(Player player, Fight fight, long now)
	{
		if ((player.getTarget() != null) && (player.getTarget().getObjectId() == fight.pulled) && ((now - fight.pulledAt) < PULL_TIME))
		{
			return;
		}
		if (player.isInParty() || player.isCastingNow() || ((player.getTarget() != null) && !(player.getTarget() instanceof Monster)))
		{
			return;
		}
		if ((player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() && (mob.isInCombat() || (share(mob) < 1)))
		{
			return;
		}
		final Summon pet = PhantomCompat.pet(player);
		Monster nearest = null;
		double distance = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, 900))
		{
			final WorldObject victim = PhantomHunterOutfit.victimOf(mob);
			// Сперва свой обидчик, потом тот, кто бьёт питомца.
			final double range = player.calculateDistance2D(mob) + (victim == player ? 0 : 900);
			if (!mob.isAlikeDead() && mob.isInCombat() && ((victim == player) || ((pet != null) && (victim == pet))) && (range < distance))
			{
				nearest = mob;
				distance = range;
			}
		}
		if (nearest != null)
		{
			player.setTarget(nearest);
			if (player.getAI().getIntention() == Intention.ATTACK)
			{
				// Автобой уже послал его к другому: без этого меч бил бы того, а умения — этого.
				player.getAI().setIntentionAttack(nearest);
			}
		}
	}

	/**
	 * Воин с целой шкурой берёт ещё моба, чтобы бить всех сразу: ткнул — и тот пришёл сам. Сколько разом, решает по прошлым пачкам: {@link PhantomClassCardModel#pulls}.
	 */
	private static void pull(Player player, Fight fight, long now)
	{
		final int most = fight.card.value("pull", 0);
		if ((most < 2) || player.isInParty() || player.isCastingNow())
		{
			return;
		}
		final List<Monster> around = hitters(player, PULL_RANGE);
		size(player, fight, around.size(), most, now);
		if (around.isEmpty() || (around.size() >= Math.min(most, fight.size)) || (share(player) < PULL_HP) || !(player.getTarget() instanceof Monster mob) || mob.isAlikeDead() || !mob.isInCombat() || (share(mob) < FIGHT_BUFF_HP) || !fight.card.attacks().stream().anyMatch(line -> (line.term("pack") > 1) && fight.known.contains(line.id())))
		{
			return;
		}
		// Больше двух — только хилых: один и без чужих бафов тройку обычных не вытянет.
		final double weak = around.size() < 2 ? HARD : fight.card.value("pullWeak", 1000) / 100.0;
		if ((around.size() > 1) && around.stream().anyMatch(other -> PhantomSpotWeights.health(other) > weak))
		{
			return;
		}
		Monster next = null;
		double nearest = Double.MAX_VALUE;
		for (Monster other : World.getVisibleObjectsInRange(player, Monster.class, PULL_RANGE))
		{
			final double distance = player.calculateDistance2D(other);
			if ((other != mob) && !other.isAlikeDead() && light(player, other) && (PhantomSpotWeights.health(other) <= weak) && !other.isInCombat() && other.isAutoAttackable(player) && (distance < nearest)
				&& PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), player.getX(), player.getY(), player.getZ(), other.getX(), other.getY(), other.getZ(), player.getInstanceId()))
			{
				next = other;
				nearest = distance;
			}
		}
		if (next != null)
		{
			fight.pulled = next.getObjectId();
			fight.pulledAt = now;
			player.setTarget(next);
			player.getAI().setIntentionAttack(next);
		}
	}

	/** Такого моба можно взять в пачку: обычный и не старше него. */
	static boolean light(Player player, Monster mob)
	{
		return !mob.isRaid() && !tough(mob) && (mob.getLevel() <= player.getLevel());
	}

	/** @return сколько мирных мобов он готов взять ещё: столько массовый удар может и разбудить */
	private static int spare(Player player, Fight fight)
	{
		final int most = Math.min(fight.card.value("pull", 0), fight.size);
		return (most < 2) || player.isInParty() || (share(player) < PULL_HP) ? 0 : Math.max(0, most - hitters(player, PULL_RANGE).size() - (((System.currentTimeMillis() - fight.pulledAt) < PULL_TIME) && (World.findObject(fight.pulled) instanceof Monster mob) && !mob.isInCombat() ? 1 : 0));
	}

	private static void size(Player player, Fight fight, int around, int most, long now)
	{
		if (around > 1)
		{
			fight.low = Math.min(fight.low, share(player));
		}
		else if ((around == 0) && (fight.low <= 1))
		{
			final double low = fight.low;
			fight.low = 2;
			fight.easy = PhantomClassCardModel.easy(low) ? fight.easy + 1 : 0;
			final int size = PhantomClassCardModel.pulls(fight.size, most, fight.easy, low);
			if (size != fight.size)
			{
				fight.size = size;
				fight.easy = 0;
				fight.sizedAt = now;
			}
		}
		if ((fight.size < 2) && ((now - fight.sizedAt) > PULL_REST))
		{
			fight.size = 2;
		}
	}

	/** Ярость началась или кончилась: порог зелья другой. */
	private static void fury(Player player, Fight fight)
	{
		final boolean furious = furious(player, fight.card);
		if ((furious != fight.furious) && (fight.escapeUntil == 0))
		{
			fight.furious = furious;
			player.getAutoPlaySettings().setAutoPotionPercent(potion(player, player.getAutoPlaySettings().getAutoPotionPercent()));
		}
	}

	/** Висит его ярость: раненым ему сейчас выгодно. */
	static boolean furious(Player player, Card card)
	{
		return (card.value("fury", 0) != 0) && player.isAffectedBySkill(card.value("fury", 0));
	}


	// ---------- Отход и зелье ----------

	/** @return ближе этого моба не подпускает; 0 — карточка об этом молчит */
	static int keepAway(Player player)
	{
		final Card card = card(player);
		return (card == null) || !(PhantomHunterOutfit.caster(player) || PhantomTactics.isBow(player)) || closes(player) ? 0 : card.value("near", 0);
	}

	/** Одинокий маг с посохом: стрелять ему нечем, и отходить от моба незачем. В пати отходит к танку. */
	static boolean closes(Player player)
	{
		return melee(player) && !player.isInParty();
	}

	/** @return лишнего моба связывает или усыпляет, пока тот бежит и он ближе этого; 0 — нет */
	static int hold(Player player)
	{
		final Card card = player.isInParty() || melee(player) ? null : card(player);
		return (card == null) || !PhantomHunterOutfit.caster(player) ? 0 : card.value("hold", 0);
	}

	/** Прижали, а бежать не с чем: сперва ускориться. */
	static boolean sprint(Player player)
	{
		final Card card = card(player);
		final Skill skill = card == null ? null : PhantomTactics.usable(player, card.value("sprint", 0));
		return (skill != null) && !player.isAffectedBySkill(skill.getId()) && PhantomCompat.useMagic(player, skill, false, false);
	}

	/** @return насколько быстрее моба надо бежать, чтобы отход помогал; 0 — карточка об этом молчит */
	static int edge(Player player)
	{
		final Card card = card(player);
		return card == null ? 0 : card.value("edge", 0);
	}
	/** @return то же для побитого: по умолчанию бежит от любого, кто хоть немного медленнее */
	static int hitEdge(Player player)
	{
		final Card card = card(player);
		return card == null ? 1 : card.value("hitEdge", 1);
	}


	/** Мобы ещё бегут к нему: отойти ли заранее. */
	static boolean stepsBack(Player player, List<Monster> coming, int steps)
	{
		final Card card = card(player);
		double fastest = 0;
		for (Monster mob : coming)
		{
			fastest = Math.max(fastest, mob.isMovementDisabled() ? 0 : mob.getRunSpeed());
		}
		return (card != null) && PhantomClassCardModel.stepsBack(player.getRunSpeed(), fastest, steps, card.value("edge", 0));
	}

	/** Получил столько ударов подряд, сколько терпит карточка. */
	static boolean beaten(Player player)
	{
		final Card card = card(player);
		final Fight fight = card == null ? null : known(player);
		return (fight != null) && (card.value("hits", 0) > 0) && (fight.hits >= card.value("hits", 0)) && ((System.currentTimeMillis() - fight.hitAt) <= HITS_ROW);
	}

	/** Отошёл: удары считаются заново. */
	static void stepped(Player player)
	{
		final Fight fight = known(player);
		if (fight != null)
		{
			fight.hits = 0;
		}
	}

	/** Бьёт и оружием, и магией: нужны сосы обоих видов сразу. */
	static boolean spiritshots(Player player)
	{
		final Card card = card(player);
		return (card != null) && (card.value("spiritshots", 0) != 0);
	}

	/** @return ниже скольких процентов HP пить зелье */
	static int potion(Player player, int usual)
	{
		final Card card = card(player);
		// Под неуязвимостью не пьёт: закупка в пати обновляет порог и посреди отхода.
		return card == null ? usual : escaping(player) ? 0 : card.value(furious(player, card) ? "furyHp" : "potion", usual);
	}


	static int potionBeaten(Player player, int usual)
	{
		final Card card = card(player);
		return card == null ? usual : Math.max(usual, card.value("potionHit", usual));
	}

	/** Свои песни и танцы. Обычный план группы и расход маны всё равно проверит PhantomBuffPlan. */
	static int songs(Player player, boolean asked, boolean danger, double mp)
	{
		final Card card = card(player);
		return card == null ? Integer.MAX_VALUE : card.songs(asked, danger, mp);
	}

	// ---------- Боевые формы High Five ----------

	/** AutoUseTaskManager ищет удар в getKnownSkill. Удар формы жмёт такт охотника. */
	private static void waitForForm(Player player, Fight fight)
	{
		fight.whole = false;
		fight.waiting = PhantomHunterOutfit.caster(player);
		if (fight.waiting)
		{
			staff(player, fight, false);
		}
		put(player, List.of());
	}

	private static boolean inForm(Player player, Card card)
	{
		return (card != null) && (card.value("form", 0) != 0) && (PhantomCompat.formId(player) == card.value("form", 0));
	}

	/** В своей стойке не пытается колдовать обычными умениями, которых нет среди выданных формой. */
	static boolean formBlocks(Player player, Skill skill)
	{
		final Fight fight = known(player);
		return (fight != null) && inForm(player, fight.card) && (PhantomCompat.formSkill(player, skill.getId()) == null) && (player.getKnownSkill(skill.getId()) != null);
	}

	/** Только выданное сервером. Умения формы не входят в постоянный список и приходят после самого превращения. */
	private static Skill spell(Player player, int id)
	{
		final Skill skill = player.getKnownSkill(id);
		return (skill == null) && (PhantomCompat.formId(player) != 0) ? PhantomCompat.formSkill(player, id) : skill;
	}

	/** Героя забирает хозяин: в чужую стойку его не ставил, выйдет сразу, а начатый в неё каст обрывает. */
	private static void dropForm(Player player)
	{
		final Fight fight = known(player);
		final Card card = fight == null ? null : fight.card;
		if (inForm(player, card))
		{
			// В Vanguard ИИ героя не ставит (запасного оружия у него не ищет): значит, это стойка самого хозяина.
			if (card.list("second").isEmpty())
			{
				PhantomCompat.dropForm(player);
			}
		}
		else if ((card != null) && (card.value("stance", 0) != 0) && player.isCastingNow() && (PhantomCompat.castingSkillId(player) == card.value("stance", 0)))
		{
			player.abortCast();
		}
	}

	/** Выходит тем же пятисекундным кастом, что игрок. Посторонние превращения не трогает. */
	private static boolean leaveForm(Player player, Card card)
	{
		if (!inForm(player, card) || player.isDead() || player.isSitting() || player.isCastingNow())
		{
			return false;
		}
		final Skill cancel = PhantomCompat.formSkill(player, card.value("cancel", 0));
		return (cancel != null) && !player.isSkillDisabled(cancel) && press(player, cancel);
	}

	/**
	 * Такт охотника разрешает смену стойки, отход и начало боя. В обычном автобое временных умений нет.
	 * В пати, в городе или при выключении карточек надо успеть вернуться к своему набору.
	 */
	static boolean stance(Player player, long now, boolean brawl)
	{
		final Fight fight = known(player);
		final int form = PhantomCompat.formId(player);
		final Card card = (fight != null) && (fight.card != null) ? fight.card : form == 0 ? null : sheet().card(player.getPlayerClass().getId(), player.getLevel());
		if ((card == null) || (card.value("form", 0) == 0) || ((form != 0) && (form != card.value("form", 0))))
		{
			return false;
		}
		final boolean active = form != 0;
		final boolean here = (fight != null) && (fight.card != null) && enabled() && !brawl && soloHunt(player) && (!active || PhantomCardGear.armed(player, card));
		if ((fight != null) && (!here || !active))
		{
			// Бой мог закончиться во время каста. Сверка не должна успеть начать ещё один.
			fight.formTarget = 0;
		}
		if (player.isCastingNow())
		{
			final int casting = PhantomCompat.castingSkillId(player);
			if ((casting == card.value("stance", 0)) || (casting == card.value("cancel", 0)))
			{
				return true;
			}
			if (active && here && PhantomMageRetreat.applies(player) && PhantomMageRetreat.act(player, now))
			{
				fight.formTarget = 0;
			}
			return active;
		}
		if (!here)
		{
			return active && leaveForm(player, card);
		}
		fight.formTarget = 0;
		final Monster target = (player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() ? mob : null;
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(player);
		final View view = view(player, fight, target, distance(player, target), now);
		final boolean fighting = PhantomHunterManager.inDanger(player) || ((target != null) && begun(player, target));
		if ((!active || !fighting) && PhantomFarLife.getInstance().awaits(player, PhantomHunterOutfit.caster(player), now))
		{
			// Далёкая жизнь ждёт, а из стойки туда не берут. Начатый в ней бой сперва доведёт.
			return active && leaveForm(player, card);
		}
		// Танку выход возвращает щит. Инквизитору, пока его бьют, вне формы нечем ответить.
		final boolean finish = active && fighting && PhantomHunterOutfit.caster(player) && card.attacks().stream().anyMatch(line -> line.is("form")
			&& !line.is("pack") && !line.fresh() && (PhantomCompat.formSkill(player, line.id()) != null) && (cost(player, line.id()) <= view.mana()));
		if ((spot == null) || ((target != null) && target.isRaid()) || !card.form(active, finish, view, PhantomSpotWeights.of(spot).total()))
		{
			return active && leaveForm(player, card);
		}
		if (active && !fighting && PhantomHunterOutfit.caster(player) && ((view.mp() < card.value("restMp", 0)) || (view.hp() < card.value("restHp", 0))))
		{
			// Автобой мог уже выбрать следующую цель. До первого удара отдаём такт отдыху.
			return false;
		}
		if (!fighting && !player.isAttackingNow() && (!active || (target == null)) && (fight.buffs < card.buffs().size())
			&& card.buffs().stream().anyMatch(buff -> !buff.fight() && (availableBuff(player, buff, view) != null)))
		{
			return active && leaveForm(player, card);
		}
		if (!active)
		{
			// Лекарю вне стойки бить нечем: после отдыха автобой хватает моба раньше такта, и он две минуты махал бы посохом. Рыцарь сперва добьёт мечом и щитом.
			if ((player.isAttackingNow() || fighting) && !needsForm(player))
			{
				return false;
			}
			final Skill enter = PhantomTactics.usable(player, card.value("stance", 0));
			if ((enter == null) || !enter.isActive() || !enter.checkCondition(player, player, false))
			{
				return false;
			}
			fight.entering = true;
			try
			{
				return PhantomCardGear.prepare(player, card) && enter(player, fight, enter, now);
			}
			finally
			{
				fight.entering = false;
			}
		}
		if (PhantomMageRetreat.applies(player) && PhantomMageRetreat.act(player, now))
		{
			return true;
		}
		if ((target == null) || (player.getTarget() != target) || !target.isAutoAttackable(player) || (PhantomCompat.formSkill(player, card.value("cancel", 0)) == null))
		{
			return false;
		}
		synchronized (fight)
		{
			fight.formTarget = target.getObjectId();
			return strikeInForm(player, fight, card, target, view, now, true);
		}
	}

	private static boolean enter(Player player, Fight fight, Skill stance, long now)
	{
		final boolean entered = press(player, stance);
		if (!entered)
		{
			PhantomCardGear.restore(player);
		}
		// Смена оружия пересобрала автобой и обнулила отметку такта: без неё settle() счёл бы, что охота кончилась, и вернул бы щит ещё до конца каста.
		fight.tickedAt = now;
		return entered;
	}

	/**
	 * Вышел из стойки: меч и щит — сразу, до первого удара. Такт охотника раз в две секунды и ждёт паузы между кастами, а удары из вернувшейся очереди её не дают: рыцарь по десять секунд
	 * дрался вторым оружием.
	 */
	private static void shield(Player player, Fight fight)
	{
		// Порядок важен: второе оружие берут при поднятом entering, а опускают его, когда каст входа уже идёт.
		if (PhantomCardGear.spare(player) && !fight.entering && !player.isCastingNow() && (PhantomCompat.formId(player) == 0))
		{
			final long ticked = fight.tickedAt;
			PhantomCardGear.restore(player);
			if (fight.tickedAt == 0)
			{
				// Её обнулила сборка автобоя, а охота идёт.
				fight.tickedAt = ticked;
			}
		}
	}

	private static boolean soloHunt(Player player)
	{
		return !player.isCursedWeaponEquipped() && !player.isInParty() && !player.isInDuel() && !player.isInOlympiadMode() && !facesPlayer(player) && !player.isInsideZone(ZoneId.PEACE);
	}

	/** Короткие заклинания готовы раньше следующего такта охотника. Не начинает новый бой и не прерывает отход. */
	private static void formBeat(Player player, Fight fight, long now)
	{
		synchronized (fight)
		{
			if (fight.closed || (fight.tickedAt == 0) || ((now - fight.tickedAt) > (STALE / 2)) || !enabled() || !inForm(player, fight.card)
				|| player.isCastingNow() || player.isMoving() || player.isDead() || player.isSitting() || !soloHunt(player) || (now < fight.pressedUntil)
				|| !(player.getTarget() instanceof Monster target) || (target.getObjectId() != fight.formTarget) || target.isAlikeDead() || target.isRaid() || !target.isAutoAttackable(player))
			{
				return;
			}
			strikeInForm(player, fight, fight.card, target, view(player, fight, target, distance(player, target), now), now, false);
		}
	}

	private static boolean strikeInForm(Player player, Fight fight, Card card, Monster target, View view, long now, boolean main)
	{
		if (player.isCastingNow() || player.isSitting() || (now < fight.pressedUntil))
		{
			return false;
		}
		final List<Integer> known = card.attacks().stream().filter(line -> line.is("form") && (PhantomCompat.formSkill(player, line.id()) != null)).map(PhantomClassCardModel.Attack::id).distinct().toList();
		if (known.isEmpty())
		{
			fight.formTarget = 0;
			return main && leaveForm(player, card);
		}
		final Skills skills = skills(player, fight, target);
		final List<Integer> queue = PhantomClassCardModel.queue(card, known, view, skills);
		for (int id : PhantomClassCardModel.current(queue, skills::failure, skills::ready, false))
		{
			final Skill skill = PhantomCompat.formSkill(player, id);
			if ((skill != null) && skill.isActive() && skills.ready(id) && (skills.cost(id) <= view.mana()) && PhantomCompat.weaponFits(player, skill) && press(player, skill))
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Свои бафы, лечение, отдых ----------

	/**
	 * Что ещё делает по карточке, когда бить и отходить не нужно: крайний случай, ловушка, баф, труп.
	 * @param brawl дерётся с игроком: цели у него в этот миг может и не быть
	 */
	static boolean act(Player player, long now, boolean brawl)
	{
		if (brawl || ((player.getTarget() instanceof Playable other) && (other != player) && other.isAutoAttackable(player)))
		{
			// Дерётся с игроком: ни бафы на четыре секунды, ни трупы.
			return false;
		}
		final Fight fight = enabled() ? known(player) : null;
		if ((fight == null) || inForm(player, fight.card) || player.isSitting() || player.isCastingNow() || player.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		final Monster target = (player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() ? mob : null;
		final Card card = card(player) == null ? null : fight.card;
		return ((card != null) && (lastStand(player) || self(player, card, target, now) || trap(player, card) || buff(player, card, target, now))) || drain(player, fight);
	}

	/** Крайний случай: бьют, а HP почти нет. Первое на откате — следующее. Не на стадионе и не в дуэли: там это проигрыш. */
	static boolean lastStand(Player player)
	{
		final Card card = card(player);
		if ((card == null) || card.list("last").isEmpty() || inForm(player, card) || player.isInDuel() || player.isInOlympiadMode() || ((share(player) * 100) >= card.value("lastBelow", 0)) || player.isSitting() || player.isCastingNow() || hitters(player, MELEE).isEmpty())
		{
			return false;
		}
		final Fight fight = known(player);
		final Skill held = (fight == null) || (fight.saved == 0) || !player.isAffectedBySkill(fight.saved) ? null : player.getKnownSkill(fight.saved);
		if ((held != null) && ((share(player) * 200) >= card.value("lastBelow", 0)))
		{
			// Прошлое спасение ещё держится: второе, с откатом в те же четверть часа, — только на самом краю.
			return false;
		}
		for (Pick pick : card.list("last"))
		{
			final Skill skill = PhantomTactics.usable(player, pick.id());
			// Guts лёг бы поверх Frenzy, а второе уклонение — поверх первого, оно слабее: слот у них один.
			if ((skill == null) || !ready(player, pick.id()) || ((held != null) && (held.getAbnormalType() != AbnormalType.NONE) && (skill.getAbnormalType() == held.getAbnormalType())) || (furious(player, card) && (skill.getAbnormalType() == player.getKnownSkill(card.value("fury", 0)).getAbnormalType())))
			{
				continue;
			}
			final boolean escape = card.list("escape").stream().anyMatch(way -> way.id() == pick.id());
			if (escape)
			{
				// Начатую атаку сервер вернул бы после каста, и она сняла бы неуязвимость.
				player.abortAttack();
				player.getAI().setIntentionActive();
			}
			if (press(player, skill))
			{
				if (fight != null)
				{
					fight.saved = skill.getAbnormalTime() <= SAVED ? skill.getId() : 0;
				}
				if (escape)
				{
					escape(player, skill);
				}
				return true;
			}
		}
		return false;
	}


	/** Отход кончился: зелье и мана снова пьются. */
	private static void escaped(Player player, Fight fight)
	{
		if (fight.escapeUntil == 0)
		{
			return;
		}
		fight.escapeUntil = 0;
		player.getAutoPlaySettings().setAutoPotionPercent(fight.potion);
		PhantomHunterOutfit.mana(player, fight.mana);
	}

	/** Сейчас только отходит: неуязвим или невидим. */
	static boolean escaping(Player player)
	{
		final Fight fight = known(player);
		return (fight != null) && (fight.escapeUntil > System.currentTimeMillis());
	}

	/** Нажал своё посреди боя. Пока идёт замах, оно только ждёт, и следующий удар автобоя его бы вытеснил: очередь до каста пуста. */
	private static boolean press(Player player, Skill skill)
	{
		if (!PhantomCompat.useMagic(player, skill, false, false))
		{
			return false;
		}
		final Fight fight = known(player);
		if ((fight != null) && !player.isCastingNow())
		{
			synchronized (fight)
			{
				if (!fight.closed && !fight.whole && (fight.known != null))
				{
					fight.pressedUntil = System.currentTimeMillis() + PRESS;
					// Мага без очереди приняли бы за оставшегося без маны и послали бы с посохом.
					fight.waiting = PhantomHunterOutfit.caster(player);
					put(player, List.of());
				}
			}
		}
		return true;
	}

	/** Кастует свой долгий баф между мобами: такт ждёт его, иначе автобой взял бы моба, и до остальных бафов дело не дошло бы. */
	static boolean buffing(Player player)
	{
		final Fight fight = enabled() ? known(player) : null;
		return (fight != null) && (fight.buffing != 0) && player.isCastingNow() && (PhantomCompat.castingSkillId(player) == fight.buffing);
	}

	private static void escape(Player player, Skill skill)
	{
		final Fight fight = known(player);
		if (fight == null)
		{
			return;
		}
		if (fight.escapeUntil == 0)
		{
			fight.potion = player.getAutoPlaySettings().getAutoPotionPercent();
			fight.mana = PhantomCompat.autoManaItem(player);
		}
		fight.escapeUntil = System.currentTimeMillis() + skill.getHitTime() + (Math.min(ESCAPE, skill.getAbnormalTime()) * 1000L);
		player.getAutoPlaySettings().setAutoPotionPercent(0);
		PhantomHunterOutfit.clearMana(player);
		synchronized (fight)
		{
			// Сам каст спасения уже идёт или ждёт замаха, а заряжать и бить автобой мог бы и без охоты.
			charge(player, fight, false);
		}
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
	}

	/** Умение на себя посреди боя: рёв лечит, даже когда баф от него ещё висит. */
	private static boolean self(Player player, Card card, Monster target, long now)
	{
		if (card.acts().isEmpty())
		{
			return false;
		}
		final View view = view(player, known(player), target, distance(player, target), now);
		for (Buff act : card.acts())
		{
			final Skill skill = PhantomTactics.usable(player, act.id());
			if ((skill == null) || !skill.isActive() || !ready(player, act.id()) || !PhantomCompat.weaponFits(player, skill) || !PhantomClassCardModel.fits(act, view)
				|| !PhantomClassCardModel.effects(act, player::isAffectedBySkill))
			{
				continue;
			}
			// Третью ступень 5562/5564 проверяет само умение. Заряды оружия тут ни при чём.
			if (act.terms().containsKey("physical") && (!physical(player, card, skill) || !skill.checkCondition(player, player, false)))
			{
				continue;
			}
			if (act.terms().containsKey("aimSelf") ? aimSelf(player, skill) : press(player, skill))
			{
				return true;
			}
		}
		return false;
	}

	/** Пока герой делает замах, каст мог бы попасть в отложенные действия и взять чужую цель. */
	private static boolean aimSelf(Player player, Skill skill)
	{
		if (player.isAttackingNow() || !skill.checkCondition(player, player, false))
		{
			return false;
		}
		final WorldObject previous = player.getTarget();
		player.setTarget(player);
		try
		{
			return press(player, skill);
		}
		finally
		{
			if (player.getTarget() == player)
			{
				player.setTarget(previous);
			}
		}
	}

	/** Только своей постоянной группе пешек, собранной целиком из её участников. Живому лидеру решение оставляет. */
	private static boolean physical(Player player, Card card, Skill skill)
	{
		if (!player.isInParty() || !PhantomConsta.enabled() || PhantomHunterLoot.hasHumanParty(player))
		{
			return false;
		}
		final var team = PhantomConsta.getInstance().of(player.getName());
		if (team == null)
		{
			return false;
		}
		int fighters = 0;
		double weakest = 100;
		for (Player member : player.getParty().getMembers())
		{
			if (member.isDead() || !team.equals(PhantomConsta.getInstance().of(member.getName())) || (player.calculateDistance2D(member) > 1000)
				|| (PhantomCompat.buffByAbnormal(member, skill.getAbnormalType()) != null))
			{
				return false;
			}
			weakest = Math.min(weakest, share(member) * 100);
			if ((member != player) && !PhantomHunterOutfit.caster(member) && (PhantomConsta.role(member) == PhantomConstaModel.Role.DAMAGE))
			{
				fighters++;
			}
		}
		return card.physical(fighters, weakest);
	}

	/** Моб уже бежит, но ещё не дошёл: ловушка встанет у него на дороге. */
	private static boolean trap(Player player, Card card)
	{
		final Skill skill = card.value("trap", 0) == 0 ? null : PhantomTactics.usable(player, card.value("trap", 0));
		return (skill != null) && !hitters(player, 500).isEmpty() && hitters(player, MELEE).isEmpty() && PhantomCompat.useMagic(player, skill, false, false);
	}

	/** Свой баф, который действительно можно наложить вне формы. Проверяем и руду, иначе неудачный каст повторится на каждом такте. */
	private static Skill availableBuff(Player player, Buff buff, View view)
	{
		final Summon servitor = buff.servitor() ? PhantomCompat.servitor(player) : null;
		if (!PhantomClassCardModel.fits(buff, view) || ((buff.unless() > 0) && (player.getKnownSkill(buff.unless()) != null)) || (buff.servitor() && ((servitor == null) || servitor.isDead())))
		{
			return null;
		}
		final Skill skill = PhantomTactics.usable(player, buff.id());
		return (skill != null) && skill.isActive() && ready(player, buff.id()) && PhantomCompat.weaponFits(player, skill) && !PhantomSupport.covered(player, skill) ? skill : null;
	}

	/** Долгие бафы — между мобами. Боевые — в начале драки, цели не сбивая. */
	private static boolean buff(Player player, Card card, Monster target, long now)
	{
		final boolean fight = (target != null) && (target.isInCombat() || (share(target) < 1));
		if (card.buffs().stream().noneMatch(buff -> buff.fight() == fight) || (!fight && (player.isAttackingNow() || PhantomHunterManager.inDanger(player))))
		{
			return false;
		}
		if (!fight && player.isInParty())
		{
			// У лекаря в пати долгие бафы ведёт PhantomSupport, после раненых и с запасом маны.
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if ((template != null) && (template.getRole() == PhantomTemplate.Role.HEALER))
			{
				return false;
			}
		}
		final Fight state = known(player);
		if (!fight && (card.value("form", 0) != 0) && (state.buffs >= card.buffs().size()))
		{
			// При полных слотах бафы вытесняют друг друга. Новый круг — только после следующего моба.
			return false;
		}
		final View view = view(player, state, target, distance(player, target), now);
		for (Buff buff : card.buffs())
		{
			if ((buff.fight() != fight) || (fight && !buff.terms().containsKey("targetAbove") && (share(target) < FIGHT_BUFF_HP)))
			{
				continue;
			}
			final Skill skill = availableBuff(player, buff, view);
			if ((skill != null) && (fight ? press(player, skill) : PhantomSupport.buffSelf(player, List.of(buff.id()), now)))
			{
				state.buffing = fight ? 0 : buff.id();
				if (!fight)
				{
					state.buffs++;
				}
				if (!fight && player.isAutoPlaying() && (state.buffs <= card.buffs().size()))
				{
					// Их бывает пять подряд, а автобой между ними взял бы моба, и до остальных дело не дошло бы. Охота включит его снова.
					AutoPlayTaskManager.getInstance().stopAutoPlay(player);
				}
				return true;
			}
		}
		return false;
	}

	/** Побитый лечится с трупа своего моба: тело при этом исчезает. */
	private static boolean drain(Player player, Fight fight)
	{
		final Turn corpse = sheet().corpse();
		if ((corpse == null) || ((share(player) * 100) >= corpse.hp()))
		{
			return false;
		}
		// Умение раньше, чем обход мобов: у большинства его нет.
		final Skill skill = PhantomTactics.usable(player, corpse.id());
		if ((skill == null) || PhantomHunterManager.inDanger(player))
		{
			return false;
		}
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, Math.max(200, skill.getCastRange())))
		{
			if (mob.isDead() && (mob.getObjectId() != fight.corpse) && ((mob.getObjectId() == fight.previous) || (mob.getObjectId() == fight.target)) && !awaitsSweep(mob))
			{
				fight.corpse = mob.getObjectId();
				final WorldObject target = player.getTarget();
				player.setTarget(mob);
				if (PhantomCompat.useMagic(player, skill, false, false))
				{
					return true;
				}
				player.setTarget(target);
				return false;
			}
		}
		return false;
	}

	/** Труп заспойлен, и спойлер рядом: ему ещё собирать. */
	private static boolean awaitsSweep(Monster mob)
	{
		return mob.isSpoiled() && (World.findObject(mob.getSpoilerObjectId()) instanceof Player spoiler) && !spoiler.isDead() && (spoiler.calculateDistance2D(mob) <= SWEEP_NEAR);
	}

	/**
	 * Побит, а лечить себя умеет: сперва хил, потом отдых. Зовут, когда рядом никто не бьёт.
	 * @param hurt HP ниже порога отдыха
	 * @return лечится
	 */
	static boolean heals(Player player, boolean hurt, long now)
	{
		final Fight fight = enabled() ? known(player) : null;
		if ((fight == null) || inForm(player, fight.card))
		{
			return false;
		}
		if (player.isCastingNow())
		{
			return fight.healing || fight.converting;
		}
		fight.healing = PhantomClassCardModel.heals(fight.healing, hurt, share(player)) && PhantomSupport.healSelf(player, affordable(player, sheet().heals()), now);
		if (fight.healing && player.isAutoPlaying())
		{
			// Автобой между двумя хилами взял бы нового моба; охота включит его снова.
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		return fight.healing;
	}

	/** Лечение тоже не трогает неприкосновенного запаса: стрелок без маны на выстрелы сел бы сразу после хила. */
	private static List<Integer> affordable(Player player, List<Integer> skills)
	{
		final double reserve = reserve(player);
		return reserve == 0 ? skills : skills.stream().filter(id -> (player.getCurrentMp() - cost(player, id)) >= reserve).toList();
	}

	/**
	 * Маны мало, а HP полно: переливает одно в другое, а не садится.
	 * @param tired пора бы сесть ради маны
	 */
	static boolean converts(Player player, boolean tired)
	{
		final Card card = card(player);
		final Turn convert = (card != null) && (card.value("convert", 0) != 0) ? new Turn(card.value("convert", 0), card.value("convertHp", 0)) : enabled() ? sheet().convert() : null;
		final Fight fight = convert == null ? null : known(player);
		if ((fight == null) || inForm(player, card) || player.isCastingNow())
		{
			return false;
		}
		final Skill skill = player.getKnownSkill(convert.id());
		final boolean wanted = (skill != null) && ((share(player) * 100) >= convert.hp()) && ((player.getCurrentHp() - skill.getHpConsume()) >= (player.getMaxHp() / 2.0))
			&& (tired || (fight.converting && ((player.getCurrentMp() / Math.max(1, player.getMaxMp())) < CONVERT_MP)));
		if (wanted && fight.converting && player.isSkillDisabled(skill))
		{
			// Откат длиннее каста: подождать, а не брать нового моба.
			return true;
		}
		fight.converting = wanted && (PhantomTactics.usable(player, convert.id()) != null) && PhantomCompat.useMagic(player, skill, false, false);
		if (!fight.converting)
		{
			return false;
		}
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		return true;
	}

	/** Сесть. Воин, который знает Relax, садится им: HP растут быстрее, а мана ему не нужна. */
	static void sit(Player player, boolean hurt)
	{
		final Card card = card(player);
		if (card != null)
		{
			quiet(player, card);
		}
		if (enabled() && hurt && (mana(player) == null) && !player.isAffectedBySkill(RELAX))
		{
			final Skill relax = PhantomTactics.usable(player, RELAX);
			if ((relax != null) && relax.isToggle())
			{
				PhantomCompat.useMagic(player, relax, false, false);
			}
		}
		player.sitDown();
	}

	/** @return доля HP, ниже которой садится */
	static double restHp(Player player, double usual)
	{
		final Card card = card(player);
		if (card == null)
		{
			return usual;
		}
		// Под яростью он бьёт сильнее, пока ранен: садиться — значит её потерять.
		return furious(player, card) ? card.value("furyHp", 0) / 100.0 : Math.max(usual, card.value("restHp", 0) / 100.0);
	}


	/**
	 * Кому мана нужна (карточки, автор 2026-12-27): кастеру; саппорту с оружием; певцу и танцору в пати; мастеру на голема; лучнику на выстрелы. Воину и танку ради неё не сидеть.
	 * Спойлеру — как велит карточка ({@code spoilSit}): с запасом на Spoil он собирает больше трупов, а мобов убивает меньше.
	 * Без ключа — прежнее правило: певец с танцором всегда, танк в пати тоже.
	 * @return {@code null} — не нужна
	 */
	static Mana mana(Player player)
	{
		final boolean cards = enabled();
		if (PhantomHunterOutfit.manaHungry(player) && (!cards || !PhantomHunterOutfit.bard(player) || player.isInParty()))
		{
			return new Mana(PhantomHunterOutfit.isCaster(player) ? 0.3 : 0.15, FULL_MP);
		}
		if (!cards && player.isInParty() && (PhantomConsta.role(player) == PhantomConstaModel.Role.TANK))
		{
			return new Mana(0.15, FULL_MP);
		}
		final double max = Math.max(1, player.getMaxMp());
		final double shot = shot(player);
		if (shot > 0)
		{
			return new Mana(Math.min(0.5, (shot * SHOTS_LOW) / max), Math.min(FULL_MP, (shot * SHOTS_FULL) / max));
		}
		if (!cards)
		{
			return null;
		}
		// Чужой призыв (пантера рыцаря) не в счёт.
		final double golem = PhantomSummoner.golem(player) > 0 ? PhantomSummoner.cost(player) : 0;
		if (golem > 0)
		{
			return new Mana(Math.min(FULL_MP - 0.05, golem / max), Math.min(0.95, (golem * 1.2) / max));
		}
		final double spoil = spoils(player, "spoilSit");
		return spoil > 0 ? new Mana(Math.min(0.5, spoil / max), Math.min(FULL_MP, Math.max(spoil * 2, spoils(player, "spoilFull")) / max)) : null;
	}

	/** Расходник под умения его карточки: не хлам, даже если сейчас он не в пати. */
	static boolean stocks(Player player, int itemId)
	{
		final Card card = card(player);
		return (card != null) && card.list("stock").stream().anyMatch(pick -> pick.id() == itemId);
	}

	/** @return список из карточки; она о нём молчит — {@code usual} */
	static List<Pick> picks(Player player, String list, List<Pick> usual)
	{
		final Card card = card(player);
		return (card == null) || card.list(list).isEmpty() ? usual : card.list(list);
	}

	/**
	 * Расходники под удары и бафы карточки (Energy Stone, Spirit Ore). С {@code stockParty} — только тем, кто ходит в пати: одиночке массовый удар камней не стоит.
	 * @return номер и сколько держать
	 */
	static List<Pick> stock(Player player)
	{
		final Card card = card(player);
		if ((card == null) || ((card.value("stockParty", 0) != 0) && !player.isInParty() && !(PhantomConsta.enabled() && (PhantomConsta.getInstance().of(player.getName()) != null))))
		{
			return List.of();
		}
		return card.list("stock").stream().filter(pick -> card.attacks().stream().anyMatch(line -> (line.item() != null) && (line.item().id() == pick.id()) && (player.getKnownSkill(line.id()) != null))
			|| card.buffs().stream().map(buff -> player.getKnownSkill(buff.id())).anyMatch(skill -> (skill != null) && (skill.getItemConsumeId() == pick.id()) && (skill.getItemConsumeCount() > 0))).toList();
	}

	/** Инквизитору-одиночке на следующего моба нужны силы на вход в стойку даже при рисковом характере. */
	static boolean needsForm(Player player)
	{
		final Card card = card(player);
		return (card != null) && (card.value("form", 0) != 0) && (card.value("stance", 0) != 0) && !player.isInParty()
			&& PhantomHunterOutfit.caster(player) && (player.getKnownSkill(card.value("stance", 0)) != null);
	}

	/** Маны мало: пора сесть. У карточки свой порог, и она не сядет, если маны хватит ещё на моба или вот-вот уровень. */
	static boolean tired(Player player, Mana mana)
	{
		final double mp = player.getCurrentMp();
		final double share = mp / Math.max(1, player.getMaxMp());
		final Card card = card(player);
		final int below = card == null ? 0 : card.value("restMp", 0);
		final Fight fight = below == 0 ? null : known(player);
		if ((fight == null) || (fight.known == null) || !PhantomHunterOutfit.caster(player))
		{
			return share < mana.sit();
		}
		if (servitorHeal(player) > 0)
		{
			// Сидит и копит: моба бьёт слуга.
			return (share * 100) < below;
		}
		if (needsForm(player))
		{
			// В форме садится до порога выхода. Вне её копит на вход, иначе к следующему мобу пойдёт с посохом.
			return (share * 100) < (inForm(player, card) ? below : card.value("formMp", 20) + 15);
		}
		if (player.isInParty() && ((share * 100) < PARTY_REST_MP))
		{
			// Ещё один моб — и маны станет меньше PhantomPartyMind.HEALER_EMPTY, а тогда стоит вся пачка. Пока он отдыхает раньше, ведомые воюют.
			return true;
		}
		double strike = Double.MAX_VALUE;
		for (Integer id : fight.known)
		{
			final Skill skill = player.getKnownSkill(id);
			if (skill != null)
			{
				strike = Math.min(strike, skill.getMpInitialConsume() + skill.getMpConsume());
			}
		}
		final ExperienceData table = ExperienceData.getInstance();
		final boolean near = PhantomClassCardModel.levelNear(table.getExpForLevel(player.getLevel() + 1) - player.getExp(), fight.gain);
		return PhantomClassCardModel.sitsForMana(share, below, mp, fight.spent > 0 ? fight.spent : strike * STRIKES_GUESS, strike, near);
	}

	// ---------- Призыватель ----------

	/** @return бой ведёт слуга: ниже скольких процентов HP его лечить; 0 — хозяин дерётся сам */
	static int servitorHeal(Player player)
	{
		final Card card = card(player);
		return card == null ? 0 : card.value("servitor", 0);
	}

	/** Слуга жив и ведёт бой. В пати цель общая, там хозяин бьёт вместе со всеми. */
	private static boolean servitorLeads(Player player)
	{
		final Summon servitor = (servitorHeal(player) == 0) || player.isInParty() ? null : PhantomCompat.servitor(player);
		return (servitor != null) && !servitor.isDead();
	}

	/** Некромант бьёт вместе со слугой, даже когда делит с ним урон. У призывателя порог тот же, что для лечения. */
	static int painHp(Player player)
	{
		final Card card = card(player);
		return card == null ? 0 : card.value("painHp", card.value("servitor", 0));
	}

	/** @return умение, которое держит, пока слуга здоров (Transfer Pain); 0 — нет */
	static int servitorPain(Player player)
	{
		final Card card = card(player);
		return card == null ? 0 : card.value("pain", 0);
	}

	/** @return то же умение, даже когда ключ выключен: включённое надо чем-то снять */
	static int painSkill(Player player)
	{
		final Card card = sheet().card(player.getPlayerClass().getId(), player.getLevel());
		return card == null ? 0 : card.value("pain", 0);
	}

	/** @return сколько кристаллов слуга ест в час; 0 — карточка об этом молчит */
	static int servitorOre(Player player)
	{
		final Card card = card(player);
		return card == null ? 0 : card.value("ore", 0);
	}

	/** Слуга дерётся, хозяин ждёт: он не застыл и не без дела. */
	static boolean servitorFights(Player player)
	{
		final Summon servitor = servitorHeal(player) == 0 ? null : PhantomCompat.servitor(player);
		return (servitor != null) && !servitor.isDead() && (servitor.getTarget() instanceof Monster mob) && !mob.isAlikeDead() && (mob.isInCombat() || servitor.isMoving());
	}

	/** Слуга живёт двадцать минут, а новый — через полтора часа: на обычного моба его не зовут. */
	static boolean savesServitor(Player player, Skill summon)
	{
		final Card card = card(player);
		if ((card == null) || (card.value("saveServitor", 0) == 0) || (summon.getReuseDelay() < LONG_SUMMON))
		{
			return false;
		}
		if (player.isInParty() && player.isInCombat())
		{
			// Пати уже дерётся. А до боя ждёт: слуга ушёл бы раньше, чем все доедут.
			return false;
		}
		if ((player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() && (tough(mob) || (mob.getLevel() > (player.getLevel() + 1))))
		{
			return false;
		}
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(player);
		return (spot == null) || (PhantomSpotWeights.of(spot).total() < HARD);
	}

	// ---------- Место ----------

	/** Одинокому лекарю — туда, где нежить: по ней он бьёт сам. Таких мест среди подходящих нет — любое. */
	static List<HuntSpot> places(Player player, List<HuntSpot> spots)
	{
		final Card card = player.isInParty() ? null : card(player);
		final int share = card == null ? 0 : card.value("undead", 0);
		if (share == 0)
		{
			return spots;
		}
		final List<HuntSpot> undead = spots.stream().filter(spot -> (PhantomSpotWeights.of(spot).undead() * 100) >= share).toList();
		return undead.isEmpty() ? spots : new ArrayList<>(undead);
	}
}
