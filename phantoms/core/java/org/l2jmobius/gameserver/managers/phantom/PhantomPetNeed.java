// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;

/** Улучшение необратимо. Смотрим на недавнюю охоту именно этого хозяина, а не только на уровень питомца. */
final class PhantomPetNeed
{
	private static final Map<Player, PhantomPetNeed> RECENT = Collections.synchronizedMap(new WeakHashMap<>());
	// До пяти минут, по одной отметке на тик ухода за питомцем. Разрыв в десять минут обнуляет наблюдения.
	private static final int WINDOW = 30;
	private static final int MASK = (1 << WINDOW) - 1;
	private int _samples;
	private int _manaRest;
	private int _healthRest;
	private int _canRecharge;
	private int _partyRecharge;
	private int _unbuffed;
	private long _last;
	private int _profession;

	private PhantomPetNeed()
	{
	}

	static void observe(Player player, int collar, long now)
	{
		if ((collar != PhantomPets.BIRD) && (collar != PhantomPets.BUFFALO))
		{
			return;
		}
		final PhantomPetNeed need = RECENT.computeIfAbsent(player, key -> new PhantomPetNeed());
		if ((need._profession != player.getPlayerClass().getId()) || ((now - need._last) > 600000))
		{
			need._samples = 0;
			need._manaRest = need._healthRest = need._canRecharge = need._partyRecharge = need._unbuffed = 0;
		}
		need._profession = player.getPlayerClass().getId();
		need._last = now;
		need._samples = Math.min(WINDOW, need._samples + 1);
		final boolean party = player.isInParty();
		final boolean bird = collar == PhantomPets.BIRD;
		final double mp = player.getCurrentMp() / Math.max(1.0, player.getMaxMp());
		// BabyPet применяет Recharge только в бою самого хозяина. Чистое лечение товарища этого не гарантирует.
		final boolean recharge = bird && player.isInCombat() && (mp < 0.6);
		need._canRecharge = mark(need._canRecharge, !party && recharge);
		need._partyRecharge = mark(need._partyRecharge, party && recharge);
		need._manaRest = mark(need._manaRest, bird && !party && player.isSitting() && (mp < 0.85));
		need._healthRest = mark(need._healthRest, !bird && !party && player.isSitting() && (player.getCurrentHp() < (player.getMaxHp() * 0.85)));
		need._unbuffed = mark(need._unbuffed, !bird && !party && player.isInCombat() && !PhantomSupport.freeBuffs() && !PhantomTactics.isBow(player)
			&& (PhantomCompat.buffByAbnormal(player, AbnormalType.PA_UP) == null) && (PhantomCompat.buffByAbnormal(player, AbnormalType.PA_PD_UP) == null)
			&& (PhantomCompat.buffByAbnormal(player, AbnormalType.ATTACK_TIME_DOWN) == null));
	}

	private static int mark(int history, boolean value)
	{
		return ((history << 1) | (value ? 1 : 0)) & MASK;
	}

	static boolean worth(Player player, int collar, long now)
	{
		final PhantomPetNeed need = RECENT.get(player);
		if ((need == null) || (need._samples < 12) || ((now - need._last) > 600000) || (need._profession != player.getPlayerClass().getId()))
		{
			return false;
		}
		if (collar == PhantomPets.BUFFALO)
		{
			// Если и с малышом почти не приходится отдыхать ради HP, потерю опыта бафы бычка могут не окупить.
			return !PhantomSupport.freeBuffs() && !PhantomTactics.isBow(player) && (Integer.bitCount(need._healthRest) >= 2)
				&& ((Integer.bitCount(need._unbuffed) * 2) >= need._samples);
		}

		// У птенца максимум 10 750 001 опыта, а для 56-го уровня взрослой птице нужно 13 643 420.
		// После обмена она 55-го уровня. У Recharge 5200/1 magicLevel 65, с 71-го у хозяина уже штраф.
		if ((collar != PhantomPets.BIRD) || (player.getLevel() > 70))
		{
			return false;
		}
		return switch (need._profession)
		{
			// У членов постоянной пати важен темп всей группы. Нужны настоящие окна для заливки.
			case 16, 17, 30, 43, 51, 52, 97, 98, 105, 112, 115, 116 -> (Integer.bitCount(need._partyRecharge) >= 3)
				&& PhantomConsta.enabled() && (PhantomConsta.getInstance().of(player.getName()) != null);
			// У сольного мага цена взрослой птицы — 35% опыта. На споте без долгой посадки она не окупается.
			case 11, 12, 26, 27, 39, 40, 94, 103, 110 -> ((Integer.bitCount(need._manaRest) * 100) >= (35 * need._samples))
				&& (Integer.bitCount(need._canRecharge) >= 3) && (PhantomSupport.freeBuffs() || (player.isAffectedBySkill(1085) && player.isAffectedBySkill(1059)));
			default -> false;
		};
	}
}
