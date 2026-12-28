// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import static org.l2jmobius.gameserver.managers.world.X10Text.text;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.l2jmobius.gameserver.config.custom.L2HubX10Config;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.phantom.PhantomManager;
import org.l2jmobius.gameserver.managers.world.X10FarmEvent.Member;
import org.l2jmobius.gameserver.managers.world.X10FarmEvent.Room;
import org.l2jmobius.gameserver.managers.world.X10SurvivalRules.Boon;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncMul;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/**
 * Арена выживания (docs/PHANTOMS.md, 4.235): пачка живых и пешек в Колизее, волны растут, каждая пятая с боссом, после босса каждый выбирает усиление.
 * Запись, копии, выбывание и возврат — общие с Обороной ({@link X10FarmEvent}). Все методы — под его замком.
 */
final class X10Survival
{
	private X10Survival()
	{
	}

	static void prepare(Room room, long now)
	{
		room.wave++;
		room.waveSpawned = false;
		room.waveWork = 0;
		room.nextWave = now + ((room.choosing ? L2HubX10Config.SURVIVAL_CHOICE : L2HubX10Config.SURVIVAL_PAUSE) * 1000L);
		final boolean boss = X10SurvivalRules.boss(room.wave, L2HubX10Config.SURVIVAL_BOSS_EVERY);
		for (Member member : room.players)
		{
			if (member.player.isOnline())
			{
				X10FarmEvent.notice(member.player, room.city + text(": волна ", ": wave ") + room.wave + (boss ? text(" · БОСС", " · BOSS") : ""));
			}
		}
	}

	static void tick(Room room, long now) throws Exception
	{
		if (X10FarmEvent.dropOuts(room, now))
		{
			X10FarmEvent.finishDefenceRoom(room, true, false);
			return;
		}
		if (!room.waveSpawned && (now >= room.nextWave))
		{
			settleChoices(room);
			final int size = X10SurvivalRules.size(room.wave, L2HubX10Config.SURVIVAL_FIRST, L2HubX10Config.SURVIVAL_GROWTH, L2HubX10Config.SURVIVAL_CAP);
			for (int n = 0; n < size; n++)
			{
				spawn(room, n, false);
			}
			if (X10SurvivalRules.boss(room.wave, L2HubX10Config.SURVIVAL_BOSS_EVERY))
			{
				spawn(room, size, true);
			}
			room.waveSpawned = true;
		}
		if (room.waveSpawned && X10FarmEvent.MOBS.values().stream().noneMatch(value -> value == room))
		{
			cleared(room);
			if (room.wave >= L2HubX10Config.SURVIVAL_WAVES)
			{
				X10FarmEvent.finishDefenceRoom(room, true, true);
				return;
			}
			prepare(room, now);
		}
		X10FarmEvent.advance(room);
	}

	private static void spawn(Room room, int index, boolean boss) throws Exception
	{
		final int level = X10SurvivalRules.level(room.level, room.wave, L2HubX10Config.SURVIVAL_LEVEL_OFFSET);
		// Шаблоны Обороны есть на каждый уровень, у босса Зачистки — через пять. Каждый пятый в волне стрелок, каждый седьмой маг.
		final int variant = (index % 5) == 4 ? 1 : (index % 7) == 6 ? 2 : 0;
		final Spawn spawn = new Spawn(NpcData.getInstance().getTemplate(boss ? 902100 + Math.max(1, (level / 5) * 5) : 901000 + (variant * 100) + level));
		final double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
		final int distance = ThreadLocalRandom.current().nextInt(500, 800);
		final Location point = X10FarmArenas.point(room.center, (int) (Math.cos(angle) * distance), (int) (Math.sin(angle) * distance), room.instance.getId());
		spawn.setXYZ(point.getX(), point.getY(), point.getZ());
		spawn.setInstanceId(room.instance.getId());
		spawn.stopRespawn();
		final Npc npc = spawn.doSpawn(false);
		if (npc == null)
		{
			throw new IllegalStateException("Survival spawn failed");
		}
		npc.getVariables().set("L2HubX10Event", true);
		npc.setName(boss ? text("Чемпион арены", "Arena champion") : text("Боец арены", "Arena fighter"));
		npc.setTitle(text("Волна ", "Wave ") + room.wave);
		// HP — от обычного моба этого уровня: из него же считается цена волны.
		final double ordinary = X10EventPayRules.mob(level, X10EventPayRules.HP);
		final double hp = ((ordinary * L2HubX10Config.SURVIVAL_HP_PERCENT) / 100.0) * X10SurvivalRules.growth(room.wave, L2HubX10Config.SURVIVAL_HP_GROWTH) * (boss ? L2HubX10Config.SURVIVAL_BOSS_HP * room.entered : 1);
		npc.addStatFunc(new FuncMul(Stat.MAX_HP, 0x70, room, hp / Math.max(1, npc.getMaxHp()), null));
		final double attack = X10SurvivalRules.growth(room.wave, L2HubX10Config.SURVIVAL_ATTACK_GROWTH) * (boss ? L2HubX10Config.SURVIVAL_BOSS_ATTACK : 1);
		npc.addStatFunc(new FuncMul(Stat.POWER_ATTACK, 0x70, room, attack, null));
		npc.addStatFunc(new FuncMul(Stat.MAGIC_ATTACK, 0x70, room, attack, null));
		npc.setCurrentHp(npc.getMaxHp());
		room.waveWork += npc.getMaxHp() / ordinary;
		room.spawns.add(spawn);
		X10FarmEvent.MOBS.put(npc.getObjectId(), room);
		X10FarmEvent.HEALTH.put(npc.getObjectId(), npc.getCurrentHp());
	}

	private static void cleared(Room room)
	{
		room.completedWaves++;
		room.choosing = X10SurvivalRules.boss(room.wave, L2HubX10Config.SURVIVAL_BOSS_EVERY) && (room.wave < L2HubX10Config.SURVIVAL_WAVES);
		for (Member member : room.players)
		{
			if (member.eliminated)
			{
				continue;
			}
			member.completedWaves++;
			final int greed = (int) member.boons.stream().filter(boon -> boon == Boon.GREED).count();
			member.earned += X10SurvivalRules.worth(room.waveWork, room.entered, greed);
			if (room.choosing)
			{
				member.offer = X10SurvivalRules.offer(ThreadLocalRandom.current());
				if (PhantomManager.getInstance().isPhantom(member.player))
				{
					take(member, member.offer.get(0));
				}
				else
				{
					showOffer(member);
				}
			}
		}
	}

	// ---------- Усиления ----------

	private static String title(Boon boon)
	{
		return switch (boon)
		{
			case MIGHT -> text("Сила: атака +10%", "Might: attack +10%");
			case HASTE -> text("Натиск: скорость атаки и каста +8%", "Haste: attack and casting speed +8%");
			case GUARD -> text("Броня: защита +15%", "Guard: defence +15%");
			case VIGOR -> text("Живучесть: HP +15%", "Vigor: HP +15%");
			case SWIFT -> text("Лёгкость: скорость бега +10%", "Swiftness: running speed +10%");
			case GREED -> text("Жадность: HP −15%, награда за волны +25%", "Greed: HP −15%, wave reward +25%");
		};
	}

	private static Stat[] stats(Boon boon)
	{
		return switch (boon)
		{
			case MIGHT -> new Stat[] {Stat.POWER_ATTACK, Stat.MAGIC_ATTACK};
			case HASTE -> new Stat[] {Stat.POWER_ATTACK_SPEED, Stat.MAGIC_ATTACK_SPEED};
			case GUARD -> new Stat[] {Stat.POWER_DEFENCE, Stat.MAGIC_DEFENCE};
			case VIGOR, GREED -> new Stat[] {Stat.MAX_HP};
			case SWIFT -> new Stat[] {Stat.MOVE_SPEED};
		};
	}

	private static void showOffer(Member member)
	{
		if (!member.player.isOnline())
		{
			return;
		}
		final StringBuilder html = new StringBuilder("<html><title>").append(text("Арена выживания", "Survival arena")).append("</title><body><br><font color=\"LEVEL\">").append(text("Чемпион повержен. Выбирай, с чем дальше:", "The champion is down. Pick what you go on with:")).append("</font><br><br>");
		for (int n = 0; n < member.offer.size(); n++)
		{
			html.append("<table width=280 cellpadding=2><tr><td width=190>").append(title(member.offer.get(n))).append("</td><td width=80>").append(X10Text.button(text("Взять", "Take"), "bypass voice .boon " + (n + 1), 75)).append("</td></tr></table>");
		}
		html.append("<br><font color=\"AFAFAF\">").append(text("Действует до конца забега, повторы складываются. На выбор ", "Lasts until the run ends, repeats add up. You have ")).append(L2HubX10Config.SURVIVAL_CHOICE).append(text(" сек, не успел — достанется первое.", " sec, otherwise you get the first one.")).append("</font></body></html>");
		member.player.sendPacket(new NpcHtmlMessage(0, html.toString()));
	}

	/** Ответ на {@code .boon N}. */
	static String choose(Member member, String params)
	{
		if (member.eliminated || member.offer.isEmpty())
		{
			return text("Сейчас выбирать нечего.", "There is nothing to pick now.");
		}
		try
		{
			final Boon boon = member.offer.get(Integer.parseInt(params.strip()) - 1);
			take(member, boon);
			return text("Взято: ", "Taken: ") + title(boon) + ".";
		}
		catch (RuntimeException e)
		{
			return text("Нет такого варианта.", "No such option.");
		}
	}

	private static void settleChoices(Room room)
	{
		room.choosing = false;
		for (Member member : room.players)
		{
			if (!member.eliminated && !member.offer.isEmpty())
			{
				final Boon boon = member.offer.get(0);
				take(member, boon);
				if (member.player.isOnline())
				{
					member.player.sendMessage(text("Не выбрал, досталось: ", "You did not pick, you got: ") + title(boon) + ".");
				}
			}
		}
	}

	private static void take(Member member, Boon boon)
	{
		member.offer = List.of();
		member.boons.add(boon);
		boost(member);
	}

	/** Усиления держатся на копии ивента, а не на бафах: в базу не попадают и с ней же снимаются. Переподключился — накладываются заново. */
	static void boost(Member member)
	{
		final Player player = member.player;
		player.removeStatsOwner(member.room);
		for (Boon boon : member.boons)
		{
			for (Stat stat : stats(boon))
			{
				player.addStatFunc(new FuncMul(stat, 0x70, member.room, boon.factor, null));
			}
		}
		player.setCurrentHp(Math.min(player.getCurrentHp(), player.getMaxHp()));
		player.broadcastUserInfo();
	}

	// ---------- Итог ----------

	/** Копия закрывается: снять усиления, заплатить. Возврат на место делает {@link X10FarmEvent}. */
	static void settle(Member member, boolean rewards)
	{
		final Player player = member.player;
		player.removeStatsOwner(member.room);
		final long lasted = (member.outAt > 0 ? member.outAt : System.currentTimeMillis()) - X10FarmEvent.started;
		final double mobs = rewards ? X10EventPayRules.capped((member.earned * L2HubX10Config.SURVIVAL_REWARD_PERCENT) / 100.0, lasted, L2HubX10Config.EVENT_MOBS_PER_MINUTE) : 0;
		final String result = text("Арена выживания. Волн пройдено: ", "Survival arena. Waves cleared: ") + member.completedWaves + ". "
			+ (rewards ? X10EventPay.grant(player, mobs, X10FarmEvent.source("survival")) : text("Забег отменён без награды.", "The run was cancelled without a reward."));
		player.getVariables().set("L2HubX10SurvivalResult", result);
		player.getVariables().storeMe();
		if (player.isOnline())
		{
			X10FarmEvent.notice(player, result);
		}
	}

	static String rules(Player player)
	{
		return X10Text.escape(player.getVariables().getString("L2HubX10SurvivalResult", "")) + "<br1>"
			+ text("Пачка до 9 в отдельной копии Колизея, свободные места занимают пешки твоего уровня. Лидер записывает всю пати, личная запись переносит только тебя. Волны растут без конца, каждая ", "A party of up to 9 in a private copy of the Coliseum; pawns of your level take the free places. The leader signs up the whole party, a personal sign-up brings only you. Waves keep growing, every ") + L2HubX10Config.SURVIVAL_BOSS_EVERY
			+ text("-я с боссом. После босса каждый выбирает одно из трёх усилений или жадность: меньше HP, больше награда. Умер — выбыл, заработанное твоё.", "th has a boss. After a boss everyone picks one of three boons or greed: less HP, more reward. If you die you are out, but you keep what you earned.") + "<br1>"
			+ text("Награда — адена и опыт, как за обычных мобов твоего уровня с тем же числом HP, поделённых на всю пачку; не больше ", "The reward is adena and experience as for ordinary monsters of your level with the same HP, split between the whole party; at most ") + X10Hunger.number(L2HubX10Config.EVENT_MOBS_PER_MINUTE) + text(" моба за минуту.", " monsters per minute.") + "<br1>";
	}
}
