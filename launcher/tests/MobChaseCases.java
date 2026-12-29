// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.world;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Исполняем MobChase без мира. Подставлены только состояние актёра, AI и настройки сервера. */
public class MobChaseCases
{
	static void check(boolean ok)
	{
		if (!ok)
		{
			throw new AssertionError();
		}
	}

	static void boundaries()
	{
		check(!MobChase.field(null) && !MobChase.field("") && !MobChase.field("None"));
		check(!MobChase.field("data\\spawns\\Others\\KrateisCube.xml") && !MobChase.field("Others/KrateisCube.xml"));
		check(MobChase.field("Catacombs/CatacombOfTheHeretic.xml"));
		final Monster mob = new Monster();
		final MobChase chase = new MobChase();
		mob.x = 5000;
		check(!chase.outside(mob, 0));
		chase.born(2000, 0, 0);
		check(!chase.outside(mob, 0) && chase.outside(mob, 2500));
		mob.x = 4500;
		check(!chase.outside(mob, 2500));
		mob.y = 90;
		check(chase.outside(mob, 2500));
		mob.x = 5001;
		check(chase.outside(mob, 4000) && chase.outside(mob, 0));
		for (int flag = 1; flag <= 7; flag++)
		{
			mob.flag = flag;
			check(!chase.outside(mob, 0));
		}
		final Monster scripted = new Monster() {};
		scripted.x = 6000;
		check(!chase.outside(scripted, 0));
		mob.flag = 0;
		chase.born(5020, 10, -10);
		check(!chase.outside(mob, 2500));
	}

	static void combat()
	{
		final MobChase chase = new MobChase();
		final Monster mob = new Monster();
		final Player human = new Player();
		final Player bot = new Player();
		final Player mage = new Player();
		final Creature pet = new Creature();
		pet.owner = mage;
		final Monster next = new Monster();
		mob.x = 3600;
		mob.target = bot;
		human.target = bot.target = pet.target = mob;
		mage.target = next;
		mage.ai.attack = mob;
		for (Creature attacker : new Creature[]{bot, human, pet})
		{
			mob.hate.put(attacker, 1);
			mob.hit.add(attacker);
		}
		chase.born(100, 100, 0);
		final Location home = chase.home();
		check(!chase.tick(mob));
		chase.leave(mob, home, p -> p != human);
		check(chase.returning() && mob.target == null && mob.ai.goal == home);
		check(mob.hate.isEmpty() && mob.hit.isEmpty() && mob.hp == 100 && mob.mp == 75);
		check(human.target == mob && !human.aborted);
		check(bot.target == null && bot.aborted && bot.cancelled && bot.ai.active);
		check(mage.target == next && mage.aborted && !mage.cancelled);
		check(pet.target == null && pet.aborted && pet.cancelled);
		chase.leave(mob, new Location(700, 10, 0), p -> true);
		mob.ai.goal = null;
		check(chase.tick(mob) && mob.ai.goal == home && !mob.warped);
		mob.x = mob.y = 100;
		mob.z = 800;
		check(chase.tick(mob) && chase.returning());
		mob.z = 0;
		mob.hp = 30;
		check(chase.tick(mob) && !chase.returning() && mob.hp == 100 && mob.ai.active);
		check(!chase.tick(mob));
	}

	static void blocked() throws ReflectiveOperationException
	{
		NpcConfig.AGGRO_DISTANCE_CHECK_RESTORE_LIFE = false;
		final MobChase chase = new MobChase();
		final Monster mob = new Monster();
		chase.born(200, 100, 10);
		mob.x = 3700;
		chase.leave(mob, chase.home(), p -> false);
		final var clock = MobChase.class.getDeclaredField("_moved");
		clock.setAccessible(true);
		clock.setLong(chase, 0);
		check(chase.tick(mob) && mob.warped && !chase.returning());
		check(mob.hp == 12 && mob.mp == 9 && mob.x == 200 && mob.y == 100 && mob.z == 10);
		mob.x = 3500;
		chase.leave(mob, chase.home(), p -> false);
		chase.born(3490, 150, 10);
		check(!chase.returning() && !chase.tick(mob));
	}

	public static void main(String[] args) throws Exception
	{
		boundaries();
		combat();
		blocked();
	}
}

class NpcConfig
{
	static int AGGRO_DISTANCE_CHECK_RANGE = 3000;
	static boolean AGGRO_DISTANCE_CHECK_RESTORE_LIFE = true;
}

record Location(int getX, int getY, int getZ) {}
record Spawn(int getChaseRange) {}

class AI
{
	Creature attack;
	Location goal;
	boolean active;
	void setIntentionMoveTo(Location loc) { goal = loc; }
	void setIntentionActive() { active = true; }
}

class PhantomCompat
{
	static Creature attackTarget(Creature c) { return c.ai.attack; }
}

class Creature
{
	Creature target;
	Player owner;
	boolean aborted, cancelled;
	final AI ai = new AI();
	AI getAI() { return ai; }
	boolean hasAI() { return true; }
	Player asPlayer() { return owner; }
	boolean isAlikeDead() { return false; }
	void abortAttack() { aborted = true; }
	void abortCast() { cancelled = true; }
	void setTarget(Creature c) { target = c; }
	Creature getTarget() { return target; }
}

class Player extends Creature
{
	@Override Player asPlayer() { return this; }
}

class Attackable extends Creature
{
	final Map<Creature, Integer> hate = new HashMap<>();
	final Set<Creature> hit = new HashSet<>();
	int x, y, z, flag, hp = 12, mp = 9;
	boolean warped;
	int getX() { return x; }
	int getY() { return y; }
	int getZ() { return z; }
	int getMaxHp() { return 100; }
	int getMaxMp() { return 75; }
	void setCurrentHp(int value) { hp = value; }
	void setCurrentMp(int value) { mp = value; }
	double calculateDistance2D(Location loc) { return Math.hypot(x - loc.getX(), y - loc.getY()); }
	boolean canReturnToSpawnPoint() { return flag != 1; }
	boolean isCoreAIDisabled() { return flag == 2; }
	boolean isFakePlayer() { return flag == 3; }
	boolean isWalker() { return flag == 4; }
	boolean isRaid() { return flag == 5; }
	boolean isMinion() { return flag == 6; }
	int getInstanceId() { return flag == 7 ? 1 : 0; }
	void clearAggroList() { hate.clear(); }
	Set<Creature> getAttackByList() { return hit; }
	Map<Creature, Integer> getAggroList() { return hate; }
	void setRunning() {}
	boolean isMoving() { return false; }
	Spawn getSpawn() { return new Spawn(2500); }
	void teleToLocation(Location loc, boolean random)
	{
		warped = !random;
		x = loc.getX();
		y = loc.getY();
		z = loc.getZ();
	}
}

class Monster extends Attackable {}
