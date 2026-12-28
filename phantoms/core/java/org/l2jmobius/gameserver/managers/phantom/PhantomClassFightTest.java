// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Самопроверка CLASSFIGHT ({@code HuntersSelfTest}): у всех пешек в мире оружие, заряды и автобой подходят классу ({@link PhantomHunterOutfit#fightProblem}), а новые
 * ветки (саппорты с оружием, певец, танцор, Soul Breaker) за {@value #WATCH} мс и правда дерутся: кто дрался, должен был ударить умением или оружием. Мир не меняет.
 */
final class PhantomClassFightTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClassFightTest.class.getName());
	private static final long WATCH = 180000;
	private static final long STEP = 1000;

	private PhantomClassFightTest()
	{
	}

	static void run(Supplier<List<Player>> online)
	{
		ThreadPool.execute(() ->
		{
			final String tag = "SelfTest CLASSFIGHT: ";
			int ok = 0;
			int wrong = 0;
			try
			{
				final List<Player> doubtful = new ArrayList<>();
				final Map<Player, Set<String>> watched = new LinkedHashMap<>();
				for (Player player : online.get())
				{
					final String problem = PhantomHunterOutfit.fightProblem(player);
					if (problem != null)
					{
						// Новый уровень или покупка: автобой пересоберётся на ближайшем тике. Считается то, что осталось к концу.
						doubtful.add(player);
						LOGGER.info(tag + "checks later " + who(player) + ": " + problem + ".");
					}
					else
					{
						ok++;
					}
					if (PhantomHunterOutfit.newBranch(player))
					{
						watched.put(player, new TreeSet<>());
					}
				}
				LOGGER.info(tag + "watching " + watched.size() + " of the new branches.");
				final Map<Player, Integer> fought = new HashMap<>();
				final Map<Player, int[]> busy = new HashMap<>();
				for (long waited = 0; (waited < WATCH) && !watched.isEmpty(); waited += STEP)
				{
					Thread.sleep(STEP);
					for (Map.Entry<Player, Set<String>> entry : watched.entrySet())
					{
						final Player player = entry.getKey();
						if (player.isInCombat())
						{
							fought.merge(player, 1, Integer::sum);
							final int[] doing = busy.computeIfAbsent(player, p -> new int[5]);
							doing[player.isCastingNow() ? 0 : player.isMoving() ? 1 : player.isSitting() ? 2 : 3]++;
							doing[4] += player.getTarget() instanceof Monster ? 1 : 0;
						}
						if (player.isAttackingNow())
						{
							entry.getValue().add("weapon");
						}
						for (Integer id : player.getAutoUseSettings().getAutoSkills())
						{
							final Skill skill = player.getKnownSkill(id);
							if ((skill != null) && player.isSkillDisabled(skill))
							{
								entry.getValue().add(skill.getName());
							}
						}
					}
				}
				for (Player player : doubtful)
				{
					final String problem = PhantomHunterOutfit.fightProblem(player);
					if (problem == null)
					{
						ok++;
						continue;
					}
					wrong++;
					LOGGER.warning(tag + "WRONG " + who(player) + ": " + problem + state(player) + ".");
				}
				for (Map.Entry<Player, Set<String>> entry : watched.entrySet())
				{
					final int seconds = fought.getOrDefault(entry.getKey(), 0);
					// Пара секунд боя — это ещё дорога к мобу.
					final boolean idle = (seconds >= 15) && entry.getValue().isEmpty();
					wrong += idle ? 1 : 0;
					ok += !idle && (seconds > 0) ? 1 : 0;
					LOGGER.info(tag + (idle ? "WRONG " : "") + who(entry.getKey()) + ": fought " + seconds + " s, used " + entry.getValue() + ", souls " + PhantomCompat.souls(entry.getKey()) + (idle ? state(entry.getKey()) + ", in combat casts/moves/sits/stands/has a target " + java.util.Arrays.toString(busy.get(entry.getKey())) : "") + ".");
				}
			}
			catch (InterruptedException e)
			{
				Thread.currentThread().interrupt();
			}
			catch (Exception e)
			{
				wrong++;
				LOGGER.warning(tag + "failed: " + e);
			}
			LOGGER.info(tag + "done, " + ok + " ok, " + wrong + " wrong.");
		});
	}

	/** Что он делает сейчас: по этому видно, почему не дерётся. */
	private static String state(Player player)
	{
		return "; at " + player.getX() + ", " + player.getY() + ", " + player.getZ() + ", HP " + (int) player.getCurrentHpPercent() + "%, MP " + (int) ((player.getCurrentMp() * 100) / Math.max(1, player.getMaxMp())) + "%, " + player.getAI().getIntention() + ", target " + (player.getTarget() == null ? "-" : player.getTarget().getName()) + (player.isAutoPlaying() ? ", autoplay" : "") + (player.isSitting() ? ", sits" : "") + (player.isMoving() ? ", moves" : "") + (player.isInParty() ? ", in a party" : "") + (player.isDead() ? ", dead" : "");
	}

	private static String who(Player player)
	{
		return player.getName() + " " + player.getLevel() + " " + player.getPlayerClass().name();
	}
}
