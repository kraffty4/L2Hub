// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;

import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;

/** Изучение доступных навыков и повышение ступеней штатных замен, наследующих уровень исходного умения. */
final class ProfessionSkillProgression
{
	private ProfessionSkillProgression()
	{
	}

	static void learnAvailable(Player player, Collection<Integer> originals, IntConsumer removeReplacement)
	{
		// После смены профессии действующая замена может исчезнуть раньше записи о ней.
		for (int originalId : List.copyOf(originals))
		{
			if (player.getKnownSkill(PhantomCompat.professionSkillId(player, originalId)) == null)
			{
				removeReplacement.accept(originalId);
			}
		}
		player.giveAvailableSkills(true, true, true);
	}

	static void advanceReplacements(Player player, Collection<Integer> originals, BiPredicate<PlayerClass, Integer> removedFromTree)
	{
		final SkillTreeData trees = SkillTreeData.getInstance();
		final SkillData skills = SkillData.getInstance();
		for (int originalId : List.copyOf(originals))
		{
			final int replacementId = PhantomCompat.professionSkillId(player, originalId);
			final Skill replacement = player.getKnownSkill(replacementId);
			if ((replacement == null) || (replacementId == originalId) || removedFromTree.test(player.getPlayerClass(), originalId))
			{
				continue;
			}
			int rank = replacement.getLevel();
			for (SkillLearn next = trees.getClassSkill(originalId, rank + 1, player.getPlayerClass());
				(next != null) && (next.getGetLevel() <= player.getLevel());
				next = trees.getClassSkill(originalId, rank + 1, player.getPlayerClass()))
			{
				final Skill learned = skills.getSkill(originalId, rank + 1);
				final Skill advanced = skills.getSkill(replacementId, rank + 1);
				if ((learned == null) || (advanced == null) || (learned.getLevel() != rank + 1) || (advanced.getLevel() != rank + 1))
				{
					break;
				}
				rank++;
			}
			if (rank > replacement.getLevel())
			{
				final Skill learned = skills.getSkill(originalId, rank);
				player.addSkill(learned, true);
				player.addSkill(skills.getSkill(replacementId, rank), false);
				// Запоминаем освоенную ступень исходного умения, пока действует замена.
				if (player.getKnownSkill(originalId) != null)
				{
					player.removeSkill(learned, false, false);
				}
			}
		}
	}
}
