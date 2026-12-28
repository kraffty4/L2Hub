// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Event;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;

/**
 * Самопроверка {@code HuntersSelfTest = EVENTS} (docs/PHANTOMS.md, 4.235), только на копии базы: живых играют охотники. Снимок вещей и бафов туда и обратно, выплата один раз,
 * опоздавший на TvT вместо пешки, голодные игры от входа до возврата. Арену выживания без живого не проверить: без людей копия сразу закрывается.
 */
final class X10EventSelfTest
{
	private static final Logger LOGGER = Logger.getLogger(X10EventSelfTest.class.getName());
	private static final String TAG = "SelfTest EVENTS: ";
	private static final int[][] BUFFS =
	{
		{1204, 2, 517},
		{1040, 3, 301},
		{1068, 3, 1199}
	};

	private final List<String> _failed = new ArrayList<>();

	private X10EventSelfTest()
	{
	}

	static void run(List<Player> online)
	{
		final X10EventSelfTest test = new X10EventSelfTest();
		try
		{
			final List<Player> free = new ArrayList<>(online.stream().filter(player -> X10FarmEvent.availableHunter(player) && X10Hunger.entryError(player).isEmpty() && (player.getAdena() > 0)).toList());
			if (!X10World.enabled() || (free.size() < 8) || X10FarmEvent.running)
			{
				LOGGER.info(TAG + "needs the x10 engine, no running event and eight free hunters of level 20+, has " + free.size() + ".");
				return;
			}
			test.keep(free.get(0));
			test.pay(free.get(1));
			test.late(free);
			test.hunger(free);
		}
		catch (Exception e)
		{
			test._failed.add("исключение: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		LOGGER.info(TAG + (test._failed.isEmpty() ? "passed." : "FAILED: " + test._failed));
	}

	private void check(boolean ok, String what)
	{
		if (!ok)
		{
			_failed.add(what);
		}
		LOGGER.info(TAG + (ok ? "OK " : "WRONG ") + what);
	}

	private static boolean waitFor(int seconds, BooleanSupplier what) throws InterruptedException
	{
		for (int n = 0; n < (seconds * 2); n++)
		{
			if (what.getAsBoolean())
			{
				return true;
			}
			Thread.sleep(500);
		}
		return what.getAsBoolean();
	}

	private static Set<Integer> worn(Player player)
	{
		final Set<Integer> worn = new TreeSet<>();
		player.getInventory().getPaperdollItems().forEach(item -> worn.add(item.getObjectId()));
		return worn;
	}

	/** Время — с точностью до пяти секунд: пока проверка идёт, оно тает. */
	private static TreeMap<Integer, Integer> buffs(Player player)
	{
		final TreeMap<Integer, Integer> buffs = new TreeMap<>();
		for (BuffInfo info : player.getEffectList().getBuffs())
		{
			buffs.put((info.getSkill().getId() * 100) + info.getSkill().getLevel(), info.getTime());
		}
		return buffs;
	}

	private static boolean same(TreeMap<Integer, Integer> before, TreeMap<Integer, Integer> after)
	{
		return before.keySet().equals(after.keySet()) && before.entrySet().stream().allMatch(entry -> Math.abs(entry.getValue() - after.get(entry.getKey())) <= 5);
	}

	private static boolean carriesLoot(Player player)
	{
		return player.getInventory().getItems().stream().anyMatch(item -> X10HungerRules.isEventItem(item.getId()));
	}

	private void keep(Player player)
	{
		for (int[] buff : BUFFS)
		{
			SkillData.getInstance().getSkill(buff[0], buff[1]).applyEffects(player, player, false, buff[2]);
		}
		final Set<Integer> gear = worn(player);
		final TreeMap<Integer, Integer> effects = buffs(player);
		X10Keep.take(player, true);
		X10Keep.strip(player);
		check((player.getActiveWeaponInstance() == null) && buffs(player).isEmpty(), "снято всё, " + gear.size() + " вещей и " + effects.size() + " бафов");
		final Item sword = player.getInventory().addItem(ItemProcessType.NONE, X10HungerRules.item(X10HungerRules.tier(player.getLevel()), X10HungerRules.Slot.HELMET), 1, player, null);
		player.getInventory().equipItem(sword);
		// Как после падения сервера: всё, что есть, — строка в базе.
		check(X10KeepState.decode(player.getVariables().getString("L2HubX10Keep", "")) != null, "снимок читается");
		X10Keep.giveBack(player);
		check(worn(player).equals(gear), "вещи те же: " + gear + " / " + worn(player));
		check(same(effects, buffs(player)), "бафы те же: " + effects + " / " + buffs(player));
		check(!carriesLoot(player) && !X10Keep.kept(player), "вещей арены и снимка нет");
	}

	private void pay(Player player)
	{
		synchronized (X10FarmEvent.class)
		{
			final long before = player.getAdena();
			final String source = "event:selftest:" + System.nanoTime();
			X10EventPay.grant(player, 3, source);
			final long once = player.getAdena() - before;
			X10EventPay.grant(player, 3, source);
			check((once > 0) && ((player.getAdena() - before) == once), "выплата одна: " + once + ", после повтора " + (player.getAdena() - before));
		}
	}

	private void late(List<Player> free) throws Exception
	{
		final Quest tvt = ScriptManager.getInstance().getScript("TvT");
		if (!(tvt instanceof Event event) || !tvt.onEvent("L2HubStatus", null, null).startsWith("INACTIVE"))
		{
			check(false, "TvT свободен");
			return;
		}
		event.eventStart(null);
		final List<Player> fighters = new ArrayList<>();
		for (Player player : free)
		{
			if ((fighters.size() < 6) && "registration-success.html".equals(tvt.onEvent("Participate", null, player)))
			{
				fighters.add(player);
			}
		}
		final Player late = free.stream().filter(player -> !player.isRegisteredOnEvent() && fighters.stream().allMatch(other -> Math.abs(other.getLevel() - player.getLevel()) <= 3)).findFirst().orElse(null);
		try
		{
			if ((fighters.size() < 4) || (late == null))
			{
				check(false, "на TvT хватает охотников одного уровня: " + fighters.size());
				return;
			}
			tvt.onEvent("TeleportToArena", null, null);
			Thread.sleep(3000);
			final long onArena = fighters.stream().filter(Player::isOnEvent).count();
			final String answer = tvt.onEvent("L2HubLate", null, late);
			final List<Player> gone = fighters.stream().filter(player -> !player.isOnEvent()).toList();
			check("late-ok".equals(answer) && late.isOnEvent() && (gone.size() == 1) && (onArena == fighters.size()), "опоздавший вместо пешки: " + answer + ", ушли " + gone.size() + " (PvpLateJoin должен быть включён)");
			check((gone.size() == 1) && (gone.get(0).getInstanceId() == 0) && (late.getInstanceId() != 0) && (late.getTeam() != org.l2jmobius.gameserver.entity.actor.enums.creature.Team.NONE), "один дома, другой на арене в команде");
		}
		finally
		{
			event.eventStop();
			waitFor(15, () -> free.stream().noneMatch(player -> player.isOnEvent() || (player.getInstanceId() != 0)));
		}
	}

	private void hunger(List<Player> free) throws Exception
	{
		// Один грейд и близкие уровни, иначе копий будет несколько.
		final Player first = free.get(0);
		final List<Player> group = free.stream().filter(player -> (X10HungerRules.tier(player.getLevel()) == X10HungerRules.tier(first.getLevel())) && (Math.abs(player.getLevel() - first.getLevel()) <= 4) && X10FarmEvent.availableHunter(player)).limit(6).toList();
		final List<Set<Integer>> gear = group.stream().map(X10EventSelfTest::worn).toList();
		final List<TreeMap<Integer, Integer>> effects = group.stream().map(X10EventSelfTest::buffs).toList();
		synchronized (X10FarmEvent.class)
		{
			if (X10FarmEvent.running)
			{
				check(false, "очередь ивентов свободна");
				return;
			}
			X10FarmEvent.kind = X10EventRules.Kind.HUNGER;
			X10FarmEvent.started = System.currentTimeMillis();
			X10FarmEvent.beginSequence(X10FarmEvent.started);
			X10FarmEvent.running = true;
			X10Hunger.begin(group);
			if (X10FarmEvent.ROOMS.isEmpty())
			{
				X10FarmEvent.running = false;
			}
		}
		if (!X10FarmEvent.running)
		{
			check(false, "на голодные игры хватает охотников одного уровня: " + group.size());
			return;
		}
		check(group.stream().allMatch(player -> player.isOnEvent() && (player.getActiveWeaponInstance() == null) && player.isInvulSet()), "все на арене, без оружия, под перемирием");
		check(waitFor(40, () -> group.stream().filter(X10EventSelfTest::carriesLoot).count() >= 2), "пешки сами поднимают вещи");
		waitFor(30, () -> group.stream().anyMatch(player -> player.isOnEvent() && !player.isInvulSet()));
		// Места добрали пешки со стороны: пока они живы, игра идёт.
		for (Player player : X10FarmEvent.MEMBERS.values().stream().map(member -> member.player).filter(player -> player != first).toList())
		{
			if (player.isOnEvent() && !player.isDead())
			{
				player.doDie(null);
			}
		}
		check(waitFor(60, () -> !X10FarmEvent.running && group.stream().noneMatch(player -> player.isOnEvent() || player.isDead() || player.isTeleporting())), "игра закончилась, все дома и живы");
		for (int n = 0; n < group.size(); n++)
		{
			final Player player = group.get(n);
			check((player.getInstanceId() == 0) && worn(player).equals(gear.get(n)) && buffs(player).keySet().containsAll(effects.get(n).keySet()) && !carriesLoot(player) && !player.isInvulSet() && !player.isOnSoloEvent(), player.getName() + ": вещи и бафы на месте");
		}
	}
}
