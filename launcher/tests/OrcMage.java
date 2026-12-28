// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.Clock;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;

/** Орк-маг на настоящем сервере: заклинания в очереди у того, кто бьёт рукой, Soul Cry, два вида зарядов, лечение с моба и мана с ударов. Аргументы: профессия, уровень, вещи через запятую, жмёт ли стан. */
public class OrcMage
{
	private static final int SOUL_CRY = 1001;
	private static final int DRAIN = 1090;
	private static final int STUN = 100;
	private static final PhantomHunterManager MANAGER = PhantomHunterManager.getInstance();
	private static final List<String> BAD = new ArrayList<>();
	private static final List<Integer> CASTS = new ArrayList<>();
	private static Player _player;
	private static Object _hunter;
	private static Method _think;
	private static HuntSpot _spot;
	private static List<NpcTemplate> _kinds;
	private static long _tick;

	private static void check(boolean good, String what)
	{
		System.out.println((good ? "да   " : "НЕТ  ") + what);
		if (!good)
		{
			BAD.add(what);
		}
	}

	private static void set(String field, Object value) throws Exception
	{
		final Field f = _hunter.getClass().getDeclaredField(field);
		f.setAccessible(true);
		f.set(_hunter, value);
	}

	private static Monster mob(int far)
	{
		final Monster mob = new Monster(_kinds.get(_kinds.size() / 2));
		mob.setCurrentHpMp(mob.getMaxHp(), mob.getMaxMp());
		final int x = _player.getX() + far;
		mob.spawnMe(x, _player.getY(), GeoEngine.getInstance().getHeight(x, _player.getY(), _player.getZ()));
		return mob;
	}

	private static void step() throws Exception
	{
		if (Clock.now >= _tick)
		{
			_tick = Clock.now + 2000;
			set("lastTown", Clock.now);
			_think.invoke(MANAGER, _hunter, _player, Clock.now);
			PhantomClassCards.settle(_player, Clock.now);
		}
		ThreadPool.live(50);
	}

	/** Что начал кастовать за бой. */
	private static List<Integer> fight(Monster mob, int seconds, double keepHp) throws Exception
	{
		CASTS.clear();
		for (int i = 0; (i < (seconds * 20)) && !mob.isDead() && !_player.isDead(); i++)
		{
			step();
			if (keepHp > 0)
			{
				_player.setCurrentHp(_player.getMaxHp() * keepHp);
			}
		}
		return new ArrayList<>(CASTS);
	}

	private static void quiet(int seconds) throws Exception
	{
		_player.setTarget(null);
		for (int i = 0; i < (seconds * 20); i++)
		{
			step();
		}
	}

	private static long bag(int id)
	{
		return _player.getInventory().getInventoryItemCount(id, -1);
	}

	private static void fresh(double hp, double mp)
	{
		_player.setCurrentHpMp(_player.getMaxHp() * hp, _player.getMaxMp() * mp);
	}

	public static void main(String[] args) throws Exception
	{
		Logger.getLogger("").setLevel(Level.SEVERE);
		StanceCircle.boot();
		// Броски на добычу и бой идут из одного генератора. Фиксируем режим, при котором снимали эти бои.
		RatesConfig.DROP_BY_MOB_LIST = true;
		PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
		final int classId = Integer.parseInt(args[0]);
		final int level = Integer.parseInt(args[1]);
		final boolean club = args[3].equals("stun");
		_spot = HuntSpotData.getInstance().getSpots().stream().filter(spot -> (spot.min <= level) && (spot.max >= level) && !StanceCircle.water(spot)).findFirst().orElseThrow();
		_kinds = StanceCircle.usual(level - 2, level, false);
		_player = StanceCircle.create("Orc", classId, level, _spot.entry);
		for (String id : args[2].split(","))
		{
			_player.getInventory().equipItem(_player.addItem(ItemProcessType.REWARD, Integer.parseInt(id), 1, null, false));
		}
		_player.addItem(ItemProcessType.REWARD, 57, 5000000, null, false);
		PhantomHunterOutfit.giveSupplies(_player);
		final PhantomTemplate person = PhantomData.getInstance().getHunters().stream().filter(one -> one.getClassId(level) == classId).findFirst().orElseThrow();
		final Class<?> type = Class.forName(PhantomHunterManager.class.getName() + "$Hunter");
		final Constructor<?> constructor = type.getDeclaredConstructor(PhantomTemplate.class, int.class);
		constructor.setAccessible(true);
		_hunter = constructor.newInstance(person, 0);
		set("guest", true);
		set("spot", _spot);
		set("level", level);
		set("spotSince", Clock.now);
		set("nextThink", Long.MAX_VALUE);
		StanceCircle.table(MANAGER, "_hunters").put("orc", _hunter);
		StanceCircle.table(PhantomManager.getInstance(), "_phantoms").put(_player.getObjectId(), person);
		_think = PhantomHunterManager.class.getDeclaredMethod("think", type, Player.class, long.class);
		_think.setAccessible(true);
		PhantomHunterOutfit.tune(_player);
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_SKILL_USE, (OnCreatureSkillUse event) ->
		{
			// Травы с мобов — тоже умения, но не его.
			if ((event.getCaster() == _player) && !event.getSkill().isToggle() && (_player.getKnownSkill(event.getSkill().getId()) != null))
			{
				CASTS.add(event.getSkill().getId());
			}
		}, OrcMage.class));

		final int fire = classId == 49 ? 1100 : 1107;
		check(!PhantomHunterOutfit.caster(_player), "бьёт оружием, а не посохом");
		final int soul = PhantomHunterOutfit.ordinaryShot(_player);
		final int spirit = PhantomHunterOutfit.secondShot(_player);
		check((spirit > 0) && (bag(soul) > 100) && (bag(spirit) > 100) && _player.getAutoSoulShot().containsAll(List.of(soul, spirit)), "оба вида зарядов в сумке и включены: " + _player.getAutoSoulShot());

		// Свои бафы — между мобами, каждый по разу.
		final Monster none = mob(4000);
		List<Integer> casts = fight(none, 60, 1);
		none.deleteMe();
		check(casts.contains(1010) && (casts.contains(1007) == (level >= 14)) && (casts.stream().distinct().count() == casts.size()), "свои бафы по разу: " + casts);

		// Полон сил: поджигает один раз, дальше рукой; Soul Cry включён и бьёт сильнее.
		fresh(1, 1);
		final double plain = _player.getPAtk(null);
		final long spirits = bag(spirit);
		Monster mob = mob(400);
		casts = fight(mob, 8, 1);
		check(_player.isAffectedBySkill(SOUL_CRY) && (_player.getPAtk(null) > plain), String.format("Soul Cry в бою: сила удара %.0f → %.0f", plain, (double) _player.getPAtk(null)));
		casts.addAll(fight(mob, 90, 1));
		check(mob.isDead() && (casts.stream().filter(id -> id == fire).count() == 1), "огонь один раз на моба: " + casts);
		check(!casts.contains(DRAIN) && !casts.contains(STUN), "здоровый не лечится и не глушит: " + casts);
		check(bag(spirit) < spirits, "спиритшоты тратятся: " + (spirits - bag(spirit)));

		// Мана с ударов: десятая доля урона, в тот же миг.
		fresh(1, 0.2);
		mob = mob(60);
		double hurt = 0;
		double back = 0;
		for (int i = 0; (i < 1200) && !mob.isDead(); i++)
		{
			final double hp = mob.getCurrentHp();
			final double mp = _player.getCurrentMp();
			final boolean hits = !_player.isCastingNow();
			step();
			_player.setCurrentHp(_player.getMaxHp());
			if (hits && !mob.isDead() && (mob.getCurrentHp() < hp) && (_player.getCurrentMp() > mp))
			{
				hurt += hp - mob.getCurrentHp();
				back += _player.getCurrentMp() - mp;
			}
		}
		check((hurt > 50) && (Math.abs((back / hurt) - 0.1) < 0.03), String.format("удар рукой возвращает ману: урона %.0f, маны %.1f", hurt, back));

		// Раненый: пьёт с моба, а не садится.
		// Трава жизни с прошлого моба долечила бы его сама: ждём, пока кончится.
		quiet(30);
		mob = mob(300);
		fresh(0.65, 0.9);
		double healed = 0;
		CASTS.clear();
		boolean sat = false;
		for (int i = 0; (i < 600) && !mob.isDead() && (healed <= 0); i++)
		{
			final double hp = _player.getCurrentHp();
			final double left = mob.getCurrentHp();
			step();
			sat |= _player.isSitting();
			// Лечит в тот же миг, что бьёт.
			healed = CASTS.contains(DRAIN) && (mob.getCurrentHp() < left) && ((_player.getCurrentHp() - hp) > (_player.getMaxHp() * 0.03)) ? _player.getCurrentHp() - hp : 0;
		}
		check(!CASTS.isEmpty() && (CASTS.getFirst() == DRAIN) && (healed > 0) && !sat, String.format("раненый начинает с Life Drain и не садится: %s, +%.0f HP из %.0f", CASTS, healed, (double) _player.getMaxHp()));
		fight(mob, 90, 1);

		// Маны нет: не садится и бьёт рукой.
		fresh(1, 0.02);
		mob = mob(200);
		casts = fight(mob, 90, 1);
		check(mob.isDead() && !casts.contains(fire) && !_player.isSitting(), "без маны добивает рукой и не садится: " + casts);

		if (classId == 50)
		{
			fresh(1, 1);
			mob = mob(60);
			final Monster second = mob(80);
			second.addDamageHate(_player, 0, 999);
			second.getAI().setIntentionAttack(_player);
			mob.addDamageHate(_player, 0, 999);
			mob.getAI().setIntentionAttack(_player);
			casts = fight(mob, 40, 1);
			check(casts.contains(STUN) == club, (club ? "двое бьют — глушит: " : "с мечом стана нет: ") + casts);
			second.deleteMe();
		}
		quiet(20);
		check(!_player.isAffectedBySkill(SOUL_CRY), "после боя Soul Cry гаснет");
		ThreadPool.ERRORS.stream().filter(e -> java.util.Arrays.stream(e.getStackTrace()).noneMatch(line -> line.getClassName().contains("SevenSigns"))).limit(2).forEach(e ->
		{
			e.printStackTrace();
			BAD.add(e.toString());
		});
		System.exit(BAD.isEmpty() ? 0 : 1);
	}
}
