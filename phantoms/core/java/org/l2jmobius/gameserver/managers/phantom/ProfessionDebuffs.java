// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Дебафы напарников по профессии. У одного класса бывает несколько умений одного вида: каждое сбивает или не пускает другое, и по проверке «висит ли это умение»
 * напарник накладывал бы их по кругу вместо ударов. Здесь смотрят на вид и силу дебафа, а после попытки ждут: цель могла устоять.
 */
final class ProfessionDebuffs
{
	/** Столько не повторяет дебаф того же вида на ту же цель, мс. */
	private static final long RETRY = 15000;

	/** Последняя цель напарника: вид дебафа → не раньше какого времени пробовать снова. Новая цель — счёт заново. */
	private record Tried(int target, Map<String, Long> until)
	{
	}

	private static final Map<Integer, Tried> TRIED = new ConcurrentHashMap<>();

	private ProfessionDebuffs()
	{
	}

	/** @return дебаф имеет смысл: такого же вида и не слабее на цели нет, и его только что не пробовали */
	static boolean ready(Player caster, Skill skill, Creature enemy, long now)
	{
		final AbnormalType type = skill.getAbnormalType();
		final BuffInfo same = type == AbnormalType.NONE ? enemy.getEffectList().getBuffInfoBySkillId(skill.getId()) : PhantomCompat.buffByAbnormal(enemy, type);
		if ((same != null) && (same.getSkill().getAbnormalLevel() >= skill.getAbnormalLevel()))
		{
			return false;
		}
		final Tried tried = TRIED.get(caster.getObjectId());
		return (tried == null) || (tried.target() != enemy.getObjectId()) || (now >= tried.until().getOrDefault(kind(skill), 0L));
	}

	/** Каст по врагу начат. */
	static void started(Player caster, Skill skill, Creature enemy, long now)
	{
		if (!skill.isDebuff())
		{
			return;
		}
		TRIED.compute(caster.getObjectId(), (id, old) -> (old != null) && (old.target() == enemy.getObjectId()) ? old : new Tried(enemy.getObjectId(), new ConcurrentHashMap<>())).until().put(kind(skill), now + RETRY);
	}

	private static String kind(Skill skill)
	{
		final AbnormalType type = skill.getAbnormalType();
		return type == AbnormalType.NONE ? "skill " + skill.getId() : type.name();
	}
}
