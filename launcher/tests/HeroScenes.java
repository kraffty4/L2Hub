// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;

/**
 * Герой на настоящем сервере: то, что заглушки показывали не так, как есть.
 */
public class HeroScenes
{
	private static final Location FIELD = new Location(147000, 26000, -2000);
	private static int _wrong;

	public static void main(String[] args) throws Exception
	{
		java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.SEVERE);
		StanceCircle.boot();
		PhantomHuntersConfig.HUNTER_COMBAT_FIXES = true;
		barehanded();
		healerPace();
		relax();
		blessedDeath();
		System.out.println("сцены сыграны");
		System.exit(_wrong == 0 ? 0 : 1);
	}

	private static void check(boolean ok, String what)
	{
		if (!ok)
		{
			_wrong++;
			System.out.println("ПЛОХО: " + what);
		}
	}

	private static Player hero(String name, int classId) throws Exception
	{
		final Player hero = StanceCircle.create(name, classId, 76, FIELD);
		ThreadPool.live(1000);
		return hero;
	}

	private static Item gives(Player hero, int itemId)
	{
		return hero.addItem(ItemProcessType.REWARD, itemId, 1, null, false);
	}

	private static Item hand(Player hero)
	{
		return hero.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
	}

	/** Проклятое оружие пропало, рука пуста. Сервер при этом отдаёт в «оружии» кулаки. */
	private static void barehanded() throws Exception
	{
		final Player hero = hero("Barehand", 5);
		final Item sword = gives(hero, 2500);
		final Item late = gives(hero, 13458);
		check((hand(hero) == null) && (hero.getActiveWeaponItem() != null), "стенд: при пустой руке должны быть кулаки, а не " + hero.getActiveWeaponItem());
		PhantomHunterOutfit.rearm(hero);
		check(hand(hero) == sword, "без оружия взял " + hand(hero) + ", а в сумке меч по руке и " + late + " не по грейду");
		PhantomHunterOutfit.rearm(hero);
		check(hand(hero) == sword, "с мечом в руке перевооружился на " + hand(hero));
	}

	private static PhantomAlts.Session session(Player hero) throws Exception
	{
		final PhantomAlts.Session session = new PhantomAlts.Session(new PhantomAlts.Hero(hero.getObjectId(), hero.getName(), "stand", "", "", 76, hero.getPlayerClass().getId(), FIELD, 1, 1, 1, null), null, Set.of());
		session.hero = hero;
		final Method remember = PhantomAltsDriver.class.getDeclaredMethod("remember", PhantomAltsDriver.State.class, Player.class);
		remember.setAccessible(true);
		remember.invoke(null, session.drive, hero);
		return session;
	}

	/** Лекарь в пати, цели у темпа нет: забрали героя — темпа тоже. */
	private static void healerPace() throws Exception
	{
		final Player hero = hero("Pacer", 16);
		final PhantomAlts.Session session = session(hero);
		final Field field = PhantomCompanionManager.class.getDeclaredField("PACES");
		field.setAccessible(true);
		final Map<?, ?> paces = (Map<?, ?>) field.get(null);
		PhantomCompanionManager.keepHealPace(hero);
		check(paces.containsKey(hero.getObjectId()), "стенд: темп лекаря не завёлся");
		PhantomAltsDriver.release(session);
		check(!paces.containsKey(hero.getObjectId()), "героя забрали, а темп каста лекаря идёт");
	}

	private static Set<Integer> toggles(Player hero)
	{
		final Set<Integer> all = new TreeSet<>();
		hero.getEffectList().getEffects().stream().filter(info -> info.getSkill().isToggle()).forEach(info -> all.add(info.getSkill().getId()));
		return all;
	}

	private static void light(Player hero, int skillId)
	{
		hero.addSkill(SkillData.getInstance().getSkill(skillId, 1), false);
		hero.getKnownSkill(skillId).applyEffects(hero, hero);
	}

	/** Отдал героя сидящим с Relax, забирает стоящим: сажать его нельзя, обычный переключатель вернуть надо. */
	private static void relax() throws Exception
	{
		final Player hero = hero("Relaxed", 46);
		// При полном HP Relax гаснет сам.
		hero.setCurrentHp(hero.getMaxHp() * 0.2);
		light(hero, 221);
		light(hero, 226);
		ThreadPool.live(6000);
		check(hero.isSitting() && toggles(hero).equals(Set.of(221, 226)), "стенд: Relax не посадил, включено " + toggles(hero));
		final PhantomAlts.Session session = session(hero);
		hero.standUp();
		hero.stopSkillEffects(SkillFinishType.REMOVED, 221);
		ThreadPool.live(6000);
		check(!hero.isSitting() && toggles(hero).isEmpty(), "стенд: не встал, включено " + toggles(hero));
		PhantomAltsDriver.release(session);
		ThreadPool.live(6000);
		check(!hero.isSitting() && toggles(hero).equals(Set.of(221)), "вернулся хозяину " + (hero.isSitting() ? "сидя" : "стоя") + ", включено " + toggles(hero));
	}

	/** Под Noblesse Blessing смерть ничего не снимает: включённое хозяином и его стойка целы, включённое ИИ гаснет. Без благословения не зажигается ничего. */
	private static void blessedDeath() throws Exception
	{
		for (boolean blessed : new boolean[] {true, false})
		{
			final Player hero = hero(blessed ? "Blessed" : "Plain", 5);
			light(hero, 221);
			SkillData.getInstance().getSkill(810, 1).applyEffects(hero, hero);
			check(PhantomCompat.formId(hero) == 312, "стенд: в стойку не встал");
			light(hero, 221);
			if (toggles(hero).isEmpty())
			{
				light(hero, 221);
			}
			final PhantomAlts.Session session = session(hero);
			final Set<Integer> own = toggles(hero);
			light(hero, 312);
			if (blessed)
			{
				SkillData.getInstance().getSkill(1323, 1).applyEffects(hero, hero);
			}
			hero.doDie(null);
			final Field died = PhantomAltsDriver.State.class.getDeclaredField("died");
			died.setAccessible(true);
			died.set(session.drive, true);
			hero.doRevive();
			ThreadPool.live(1000);
			check(own.equals(Set.of(221)) && (toggles(hero).contains(221) == blessed) && ((PhantomCompat.formId(hero) == 312) == blessed), "стенд: после смерти включено " + toggles(hero) + ", стойка " + PhantomCompat.formId(hero));
			PhantomAltsDriver.release(session);
			ThreadPool.live(1000);
			check(toggles(hero).equals(blessed ? own : Set.of()) && (PhantomCompat.formId(hero) == (blessed ? 312 : 0)), (blessed ? "благословлённый" : "простой") + " вернулся со включённым " + toggles(hero) + " и стойкой " + PhantomCompat.formId(hero));
		}
	}
}
