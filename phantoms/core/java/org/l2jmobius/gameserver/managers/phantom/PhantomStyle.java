// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Fight;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Habits;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Learner;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Mob;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Pick;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Result;
import org.l2jmobius.gameserver.managers.phantom.PhantomStyleModel.Verdict;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageDealt;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: пешка перенимает приёмы боя у живого товарища по пати (docs/PHANTOMS.md, раздел 4.199; ключ {@code HunterPlayStyle}, по умолчанию выключен).
 * Смотрит, в каком порядке он бьёт умениями, когда лечит, когда отходит и кого бьёт первым; пробует бой через бой и оставляет только то, от чего стало лучше.
 * Выученное показывает другим пешкам своей роли в той же пати. Что выучено — в переменной пешки, без имени учителя.
 */
final class PhantomStyle
{
	private static final Logger LOGGER = Logger.getLogger(PhantomStyle.class.getName());

	/** Приёмы, их счёт и то, от чего отказался. */
	static final String VARIABLE = "L2HubFightStyle";

	private static final long TICK = 1000;
	/** Столько никто никого не бьёт — бой кончился. */
	private static final long PAUSE = 6000;
	/** Сплошной кач без пауз делим на куски. */
	private static final long LONGEST = 60000;
	private static final int FIGHT_RANGE = 900;
	/** Отошёл от того, кто бил вплотную, на столько. */
	private static final int STEPPED_BACK = 250;
	/** Кому-то совсем плохо, %. */
	private static final int LOW_HP = 40;
	/** Обычный порог сильного хила ({@link PhantomSupport}) и границы выученного: ниже опасно, выше — мана впустую. */
	private static final int HEAL_AT = PhantomSupport.PACE_HEAL_HP;
	private static final int HEAL_MIN = 50;
	private static final int HEAL_MAX = 90;
	private static final long SAY_GAP = 600000;

	/** Живой, за которым смотрят. */
	private static final class Teacher
	{
		final Habits habits = new Habits();
		int target;
		Monster attacker;
		double lowest;
		double hp;
	}

	private static final class Pupil
	{
		final Learner learner;
		volatile Fight fight;
		/** Чем уже бил по нынешней цели. */
		final Set<Integer> used = ConcurrentHashMap.newKeySet();
		volatile int target;
		double mana;
		final Set<Integer> dead = new HashSet<>();
		String saved;

		Pupil(String saved)
		{
			this.saved = saved;
			learner = Learner.decode(saved);
		}
	}

	private final Map<Integer, Teacher> _teachers = new ConcurrentHashMap<>();
	private final Map<Integer, Pupil> _pupils = new ConcurrentHashMap<>();
	/** Участник пати → id пешек, которые в ней учатся. Собирается заново каждый тик. */
	private volatile Map<Integer, List<Integer>> _watched = Map.of();
	/** Порядок ударов до выученного: с ним сравнивают контрольные бои, автобой-то уже переставлен. */
	private final Map<Integer, List<Integer>> _usual = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _said = new ConcurrentHashMap<>();
	private boolean _running;

	private PhantomStyle()
	{
	}

	private static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PLAY_STYLE;
	}

	// ---------- Врезки ----------

	/** Раз в проверку настроек (10 с). */
	static void control()
	{
		if (enabled())
		{
			getInstance().start();
		}
	}

	private synchronized void start()
	{
		if (!_running)
		{
			_running = true;
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_DAMAGE_DEALT, (OnCreatureDamageDealt event) -> onDamage(event.getAttacker(), event.getTarget(), event.getDamage()), this));
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_SKILL_USE, (OnCreatureSkillUse event) -> onSkill(event), this));
			ThreadPool.scheduleAtFixedRate(this::tick, TICK, TICK);
		}
	}

	private static String active(Player pawn, Kind kind)
	{
		if (!enabled())
		{
			return null;
		}
		// Только в пати с живым: там приём и проверялся.
		final Pupil pupil = getInstance()._pupils.get(pawn.getObjectId());
		return pupil == null ? null : pupil.learner.active(kind);
	}

	/** Чем бить сейчас. Чем можно, решает карточка класса ({@link PhantomClassCards}), приём — только в каком порядке. @param own удары пешки по её порядку */
	static List<Integer> attacks(Player pawn, List<Integer> own)
	{
		final List<Integer> allowed = List.copyOf(own);
		if (allowed.isEmpty())
		{
			return own;
		}
		// Что карточка сейчас убрала; пусто — убирать нечего, всё как без неё.
		final List<Integer> held = PhantomClassCards.full(pawn).stream().filter(id -> !allowed.contains(id)).toList();
		final String order = active(pawn, Kind.ORDER);
		final Pupil pupil = enabled() ? getInstance()._pupils.get(pawn.getObjectId()) : null;
		if (order == null)
		{
			final List<Integer> usual = pupil == null ? null : getInstance()._usual.get(pawn.getObjectId());
			if ((usual == null) || held.isEmpty())
			{
				return usual == null ? own : usual.subList(0, Math.min(own.size(), usual.size()));
			}
			return Stream.concat(usual.stream().filter(allowed::contains), allowed.stream().filter(id -> !usual.contains(id))).toList();
		}
		final int target = pawn.getTarget() == null ? 0 : pawn.getTarget().getObjectId();
		final List<Integer> ids = PhantomStyleModel.split(order).stream().filter(id -> !held.contains(id)).toList();
		if ((pupil == null) || (pupil.target != target) || pupil.used.containsAll(ids))
		{
			if (pupil != null)
			{
				pupil.used.clear();
				pupil.target = target;
			}
			return PhantomStyleModel.rotation(ids, Set.of(), own);
		}
		return PhantomStyleModel.rotation(ids, pupil.used, own);
	}

	/** Проверенный порядок ударов — и для кача без живого: автобой берёт первые удары списка ({@link PhantomClassCombos}). */
	static List<Skill> learned(Player pawn, List<Skill> attacks)
	{
		final String saved = enabled() ? pawn.getVariables().getString(VARIABLE, "") : "";
		if (saved.isEmpty())
		{
			getInstance()._usual.remove(pawn.getObjectId());
			return attacks;
		}
		final Pupil pupil = getInstance()._pupils.get(pawn.getObjectId());
		final String order = (pupil == null ? Learner.decode(saved) : pupil.learner).learned(Kind.ORDER);
		if (order == null)
		{
			getInstance()._usual.remove(pawn.getObjectId());
			return attacks;
		}
		getInstance()._usual.put(pawn.getObjectId(), attacks.stream().map(Skill::getId).toList());
		final List<Skill> result = new ArrayList<>();
		for (int id : PhantomStyleModel.split(order))
		{
			attacks.stream().filter(skill -> skill.getId() == id).forEach(result::add);
		}
		attacks.stream().filter(skill -> !result.contains(skill)).forEach(result::add);
		return result;
	}

	/** При каком HP товарища лечить сильным хилом; 0 — как обычно. */
	static int healAt(Player healer)
	{
		final String at = active(healer, Kind.HEAL);
		return at == null ? 0 : Integer.parseInt(at);
	}

	/** Отбегать ли при нынешнем HP. @param ranged лучник или маг: без выученного отбегает всегда, остальные — никогда */
	static boolean retreats(Player pawn, boolean ranged)
	{
		final String at = active(pawn, Kind.RETREAT);
		return at == null ? ranged : hp(pawn) <= Integer.parseInt(at);
	}

	static boolean choosesTarget(Player pawn)
	{
		return active(pawn, Kind.TARGET) != null;
	}

	/** Кого из дерущихся с пати бить первым. @return {@code null} — решать как обычно */
	static Monster pick(Player pawn, List<Monster> fighting)
	{
		final String pick = active(pawn, Kind.TARGET);
		final Mob mob = pick == null ? null : PhantomStyleModel.pick(Pick.valueOf(pick), mobs(pawn, fighting), pawn.getTarget() == null ? 0 : pawn.getTarget().getObjectId());
		return mob == null ? null : fighting.stream().filter(monster -> monster.getObjectId() == mob.id()).findFirst().orElse(null);
	}

	// ---------- События боя ----------

	private void onDamage(Creature attacker, Creature target, double damage)
	{
		final Map<Integer, List<Integer>> watched = _watched;
		if (watched.isEmpty() || (attacker == null) || (target == null) || (damage <= 0))
		{
			return;
		}
		final Player dealer = attacker.asPlayer();
		final boolean dealt = (dealer != null) && (target instanceof Monster);
		if (!dealt && !((attacker instanceof Monster) && (target instanceof Player)))
		{
			return;
		}
		final Player member = dealt ? dealer : (Player) target;
		final Monster monster = (Monster) (dealt ? target : attacker);
		final List<Integer> pupils = watched.get(member.getObjectId());
		if ((pupils == null) || monster.isRaid())
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final double part = Math.min(1, damage / Math.max(1, target.getMaxHp()));
		for (int id : pupils)
		{
			final Pupil pupil = _pupils.get(id);
			if (pupil == null)
			{
				continue;
			}
			final Fight fight;
			synchronized (pupil)
			{
				if (pupil.fight == null)
				{
					pupil.fight = new Fight(now);
				}
				fight = pupil.fight;
			}
			if (dealt)
			{
				fight.dealt(part, id == member.getObjectId(), now);
			}
			else
			{
				fight.taken(part, now);
			}
		}
	}

	private void onSkill(OnCreatureSkillUse event)
	{
		if (!enabled() || !(event.getCaster() instanceof Player caster) || (event.getSkill() == null))
		{
			return;
		}
		final Skill skill = event.getSkill();
		final Pupil pupil = _pupils.get(caster.getObjectId());
		if (pupil != null)
		{
			pupil.used.add(skill.getId());
			return;
		}
		final Teacher teacher = _teachers.get(caster.getObjectId());
		if (teacher == null)
		{
			return;
		}
		if (attack(skill))
		{
			if (caster.getTarget() instanceof Monster monster)
			{
				teacher.habits.hit(monster.getObjectId(), skill.getId());
			}
		}
		else if (PhantomSupport.singleHeal(skill.getId()))
		{
			for (WorldObject object : PhantomCompat.skillTargets(event))
			{
				if ((object instanceof Player hurt) && !hurt.isDead() && hurt.isInCombat() && (hp(hurt) < 98))
				{
					teacher.habits.healed(hp(hurt));
				}
			}
		}
	}

	/** Те же удары, из которых собирает автобой {@link PhantomHunterOutfit}. */
	private static boolean attack(Skill skill)
	{
		return skill.isActive() && !skill.isToggle() && (skill.getItemConsumeCount() == 0) && PhantomCompat.isAttackSkillTarget(skill)
			&& skill.hasEffectType(EffectType.PHYSICAL_ATTACK, EffectType.MAGICAL_ATTACK, EffectType.HP_DRAIN, EffectType.DEATH_LINK, EffectType.PHYSICAL_ATTACK_HP_LINK);
	}

	// ---------- Раз в секунду ----------

	private void tick()
	{
		try
		{
			if (!enabled())
			{
				// Недоигранный бой не в счёт, выученное записано.
				_watched = Map.of();
				_teachers.clear();
				_pupils.clear();
				return;
			}
			final long now = System.currentTimeMillis();
			final Map<Integer, List<Integer>> watched = new HashMap<>();
			final Set<Integer> teachers = new HashSet<>();
			final Set<Integer> pupils = new HashSet<>();
			for (Player live : World.getPlayers())
			{
				if (!live.isInParty() || !PhantomNear.isVisibleHuman(live) || live.isInOlympiadMode())
				{
					continue;
				}
				final List<Player> members = List.copyOf(live.getParty().getMembers());
				final List<Player> pawns = members.stream().filter(member -> PhantomManager.getInstance().isPhantom(member)).toList();
				if (pawns.isEmpty())
				{
					continue;
				}
				teachers.add(live.getObjectId());
				watch(live, members);
				for (Player pawn : pawns)
				{
					if (pupils.add(pawn.getObjectId()))
					{
						study(pawn, members, now);
						members.forEach(member -> watched.computeIfAbsent(member.getObjectId(), id -> new ArrayList<>()).add(pawn.getObjectId()));
					}
				}
			}
			_watched = watched;
			_teachers.keySet().retainAll(teachers);
			_pupils.keySet().retainAll(pupils);
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": tick failed.", e);
		}
	}

	/** Что события не скажут: выбор цели и отход. */
	private void watch(Player live, List<Player> members)
	{
		final Teacher teacher = _teachers.computeIfAbsent(live.getObjectId(), id -> new Teacher());
		final double before = teacher.hp;
		teacher.hp = hp(live);
		if (live.isDead())
		{
			teacher.attacker = null;
			return;
		}
		if ((live.getTarget() instanceof Monster target) && live.isInCombat() && !target.isAlikeDead())
		{
			if (teacher.target != target.getObjectId())
			{
				teacher.target = target.getObjectId();
				final List<Monster> fighting = fighting(live, members);
				if ((fighting.size() > 1) && fighting.contains(target))
				{
					teacher.habits.picked(PhantomStyleModel.choice(target.getObjectId(), mobs(live, fighting)));
				}
			}
		}
		final Monster attacker = PhantomHunterOutfit.meleeAttacker(live);
		if (teacher.attacker == null)
		{
			teacher.attacker = attacker;
			teacher.lowest = teacher.hp;
			return;
		}
		if (teacher.attacker.isAlikeDead())
		{
			teacher.habits.stood(teacher.lowest);
			teacher.attacker = null;
		}
		else if (live.calculateDistance2D(teacher.attacker) >= STEPPED_BACK)
		{
			// Моб гонится за ним, а не ушёл к другому.
			if (PhantomHunterOutfit.victimOf(teacher.attacker) == live)
			{
				teacher.habits.retreated(before);
			}
			teacher.attacker = null;
		}
		else
		{
			teacher.lowest = Math.min(teacher.lowest, teacher.hp);
		}
	}

	private static List<Monster> fighting(Player viewer, List<Player> members)
	{
		final List<Monster> fighting = new ArrayList<>();
		for (Monster monster : World.getVisibleObjectsInRange(viewer, Monster.class, FIGHT_RANGE))
		{
			if (!monster.isAlikeDead() && monster.isInCombat() && members.contains(PhantomHunterOutfit.victimOf(monster)))
			{
				fighting.add(monster);
			}
		}
		return fighting;
	}

	private static List<Mob> mobs(Player viewer, List<Monster> monsters)
	{
		final List<Mob> mobs = new ArrayList<>();
		for (Monster monster : monsters)
		{
			final WorldObject victim = PhantomHunterOutfit.victimOf(monster);
			mobs.add(new Mob(monster.getObjectId(), viewer.calculateDistance2D(monster), hp(monster), monster.getLevel(), (victim instanceof Player) && (victim != viewer)));
		}
		return mobs;
	}

	private void study(Player pawn, List<Player> members, long now)
	{
		final Pupil pupil = _pupils.computeIfAbsent(pawn.getObjectId(), id -> new Pupil(pawn.getVariables().getString(VARIABLE, "")));
		int deaths = 0;
		boolean low = false;
		for (Player member : members)
		{
			if (!member.isDead())
			{
				pupil.dead.remove(member.getObjectId());
				low |= hp(member) < LOW_HP;
			}
			else if (pupil.dead.add(member.getObjectId()))
			{
				deaths++;
			}
		}
		final double mana = pawn.getCurrentMp() / Math.max(1, pawn.getMaxMp());
		final double spent = pupil.mana - mana;
		pupil.mana = mana;

		final Fight fight = pupil.fight;
		if (fight == null)
		{
			if (!pupil.learner.trying())
			{
				learn(pawn, pupil, members, now);
			}
			return;
		}
		fight.second(low, spent, deaths);
		if (((now - fight.last()) < PAUSE) && ((now - fight.since) < LONGEST))
		{
			return;
		}
		pupil.fight = null;
		if (fight.counts() && !pupil.learner.isEmpty())
		{
			tell(pawn, pupil.learner.finish(fight, now), now);
			save(pawn, pupil);
		}
	}

	private void save(Player pawn, Pupil pupil)
	{
		final String text = pupil.learner.encode();
		if (!text.equals(pupil.saved))
		{
			pupil.saved = text;
			pawn.getVariables().set(VARIABLE, text);
		}
	}

	private void tell(Player pawn, Result result, long now)
	{
		if (result.verdict() == Verdict.NONE)
		{
			return;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + pawn.getName() + (result.verdict() == Verdict.ACCEPTED ? " learned " : " forgot ") + result.trick().describe() + ".");
		if ((result.verdict() == Verdict.ACCEPTED) && ((now - _said.getOrDefault(pawn.getObjectId(), 0L)) >= SAY_GAP))
		{
			_said.put(pawn.getObjectId(), now);
			switch (result.trick().kind)
			{
				case ORDER -> PhantomCompanionManager.partySay(pawn, "о, подсмотрел у тебя порядок скиллов, так реально быстрее");
				case HEAL -> PhantomCompanionManager.partySay(pawn, "буду лечить как ты, так спокойнее выходит");
				case RETREAT -> PhantomCompanionManager.partySay(pawn, "понял, когда отходить, спасибо за науку");
				case TARGET -> PhantomCompanionManager.partySay(pawn, "буду цели выбирать как ты, меньше огребаем");
			}
		}
	}

	/** Чему поучиться у товарищей: сперва у живых, потом у пешек, которые приём уже проверили. */
	private void learn(Player pawn, Pupil pupil, List<Player> members, long now)
	{
		for (boolean live : new boolean[] { true, false })
		{
			for (Player member : members)
			{
				final Teacher teacher = live ? _teachers.get(member.getObjectId()) : null;
				final Pupil mate = live || (member == pawn) ? null : _pupils.get(member.getObjectId());
				if ((teacher == null) && (mate == null))
				{
					continue;
				}
				for (Kind kind : Kind.values())
				{
					final String value = fit(pawn, member, kind, teacher != null ? teacher.habits.value(kind) : mate.learner.learned(kind));
					if (pupil.learner.offer(kind, value, now))
					{
						LOGGER.info(getClass().getSimpleName() + ": " + pawn.getName() + " tries " + kind + " " + value + (live ? " of a player." : " of " + member.getName() + "."));
						save(pawn, pupil);
						return;
					}
				}
			}
		}
	}

	/** Приём под этого ученика. @return {@code null} — не по роли, нечем или он и так это делает */
	private static String fit(Player pawn, Player teacher, Kind kind, String value)
	{
		final PhantomTemplate template = value == null ? null : PhantomData.getInstance().getTemplate(pawn.getName());
		if (template == null)
		{
			return null;
		}
		final boolean support = PhantomSupport.isSupport(template);
		switch (kind)
		{
			case ORDER:
			{
				final List<Integer> shown = PhantomStyleModel.split(value);
				final List<Integer> known = shown.stream().filter(id -> (pawn.getKnownSkill(id) != null) && attack(pawn.getKnownSkill(id))).toList();
				final List<Integer> own = new ArrayList<>(PhantomClassCards.full(pawn));
				return support || ((known.size() * 2) < shown.size()) || known.isEmpty() || own.isEmpty() || known.equals(own.subList(0, Math.min(known.size(), own.size()))) ? null : PhantomStyleModel.join(known);
			}
			case HEAL:
			{
				final int at = Math.max(HEAL_MIN, Math.min(HEAL_MAX, Integer.parseInt(value)));
				return (template.getRole() != PhantomTemplate.Role.HEALER) || (Math.abs(at - HEAL_AT) < 10) ? null : String.valueOf(at);
			}
			case RETREAT:
			{
				// Танку отходить нельзя; маг у воина и воин у мага этому не научатся.
				final boolean ranged = PhantomTactics.ranged(pawn);
				final int at = Integer.parseInt(value);
				return (template.getRole() == PhantomTemplate.Role.TANK) || (ranged != (PhantomTactics.isBow(teacher) || PhantomHunterOutfit.caster(teacher))) || (ranged ? at > 85 : at < 15) ? null : value;
			}
			case TARGET:
			{
				// Напарник из каталога бьёт цель лидера, саппорт не бьёт никого.
				return support || (template.getProfession() != null) || Pick.valueOf(value) == Pick.NEAR ? null : value;
			}
			default:
			{
				return null;
			}
		}
	}

	private static double hp(Creature creature)
	{
		return (creature.getCurrentHp() * 100) / Math.max(1, creature.getMaxHp());
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = STYLE}: два охотника одной профессии, у каждого свой учитель. Учителя и бои придуманы, умения, геодата и решения — настоящие. Мир и записи не трогает.
	 * Самих боёв не ведёт: сравнивает, что каждый сделал бы в одном и том же положении.
	 */
	static void selfTest(List<Player> online)
	{
		final String tag = "PhantomStyle: SelfTest STYLE: ";
		if (!enabled())
		{
			LOGGER.info(tag + "WRONG: HunterPlayStyle is off.");
			return;
		}
		final Map<Integer, Player> first = new HashMap<>();
		for (Player pawn : online)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(pawn.getName());
			if (pawn.isInParty() || (template == null) || PhantomSupport.isSupport(template) || (pawn.getAutoUseSettings().getAutoSkills().size() < 2))
			{
				continue;
			}
			final Player other = first.putIfAbsent(pawn.getPlayerClass().getId(), pawn);
			if (other == null)
			{
				continue;
			}
			final List<Integer> own = new ArrayList<>(pawn.getAutoUseSettings().getAutoSkills());
			own.removeIf(id -> other.getKnownSkill(id) == null);
			if (own.size() < 2)
			{
				continue;
			}
			final List<Integer> back = new ArrayList<>(own);
			java.util.Collections.reverse(back);
			final PhantomStyle style = getInstance();
			final List<String> does = new ArrayList<>();
			try
			{
				for (Player pupil : List.of(pawn, other))
				{
					final Pupil taught = new Pupil("");
					taught.learner.offer(Kind.ORDER, PhantomStyleModel.join(pupil == pawn ? own : back), 0);
					final int spent = proven(taught.learner);
					style._pupils.put(pupil.getObjectId(), taught);
					does.add(pupil.getName() + " after " + spent + " fights casts " + attacks(pupil, own).stream().map(id -> pupil.getKnownSkill(id).getName()).toList());
				}
				final boolean differ = !attacks(pawn, own).get(0).equals(attacks(other, own).get(0));
				LOGGER.info(tag + (differ ? "PASS" : "WRONG") + ": " + pawn.getPlayerClass().name() + ", " + String.join("; ", does) + ".");
			}
			finally
			{
				style._pupils.remove(pawn.getObjectId());
				style._pupils.remove(other.getObjectId());
			}
			return;
		}
		LOGGER.info(tag + "WRONG: no two free hunters of one class with two attacks.");
	}

	/** Бои, где с приёмом вдвое быстрее. @return сколько понадобилось */
	private static int proven(Learner learner)
	{
		for (int fight = 1; fight <= 100; fight++)
		{
			final Fight fought = new Fight(0);
			fought.dealt((learner.active(Kind.ORDER) == null ? 1 : 2) + ((fight % 3) * 0.1), true, 30000);
			if (learner.finish(fought, 0).verdict() == Verdict.ACCEPTED)
			{
				return fight;
			}
		}
		return -1;
	}

	public static PhantomStyle getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		private static final PhantomStyle INSTANCE = new PhantomStyle();
	}
}
