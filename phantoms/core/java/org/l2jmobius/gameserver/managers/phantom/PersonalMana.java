// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: напарник, для которого мана — главная работа (№95 свода; docs/PHANTOMS.md, «Напарники всех ролей»).<br>
 * Старейшина «на мане» льёт Recharge раньше обычного хила: сначала хилерам, потом магам, певцам и танцорам, бойцам — когда совсем пусто.
 * Свою ману бережёт на хил, а лечить бросается, когда кто-то умирает; нет в пати другого лекаря — раньше.<br>
 * Режим включают приказ «лей ману» и кнопка окна напарников, у профилей {@link #DUTY_PROFILES} он включён с призыва. Сам каст, подход и отдых — в
 * {@link PhantomSupport}: оно спрашивает {@link #target} перед хилом.
 */
final class PersonalMana
{
	/** Ключи профилей (tools/fake_companions_h5.py), у которых мана — работа с самого призыва. */
	private static final Set<String> DUTY_PROFILES = Set.of("mana_elven_elder", "mana_shillien_elder");

	/** Себе оставляет столько маны, %: на хил, если кто-то ляжет. */
	static final int OWN_RESERVE = 20;
	/** Ниже этого HP, % кто-то умирает — сперва хил: в пати есть другой лекарь и он единственный. */
	static final int DYING = 30;
	static final int DYING_ALONE = 70;
	/** Кому подливать, % маны: лекарю, магу и барду, остальным. */
	static final int HEALER_BELOW = 85;
	static final int CASTER_BELOW = 75;
	static final int FIGHTER_BELOW = 35;
	/** Кто просил сам, тому — почти до полного. */
	static final int ASKED_BELOW = 95;
	private static final long ASKED_TIME = 60000;

	/** Кого и насколько срочно подливать. */
	enum Need
	{
		HEALER,
		CASTER,
		FIGHTER
	}

	/**
	 * Участник пати глазами старейшины.
	 * @param hp HP, %
	 * @param mp MP, %
	 * @param recharges сам знает Recharge: такому его не залить (условие умения)
	 * @param asked просил маны только что
	 */
	record Mate(boolean dead, double hp, double mp, boolean recharges, Need need, boolean asked)
	{
	}

	private record Request(int player, long until)
	{
	}

	/** Режим, выбранный приказом: objectId старейшины → льёт ли ману. Нет записи — по профилю. */
	private static final Map<Integer, Boolean> ORDERED = new ConcurrentHashMap<>();
	private static final Map<Integer, Request> ASKED = new ConcurrentHashMap<>();

	private PersonalMana()
	{
	}

	/** Умеет ли он лить ману. */
	static boolean able(Player phantom)
	{
		return (phantom != null) && (phantom.getKnownSkill(PhantomSupport.RECHARGE) != null);
	}

	/** Профиль, для которого мана — работа (для подписей; копия класса — тоже). */
	static boolean dutyProfile(PhantomTemplate template)
	{
		final String key = (template == null) || template.isHunter() ? null : PersonalCompanionPool.baseKey(template);
		return (key != null) && DUTY_PROFILES.contains(key);
	}

	/** Льёт ли он сейчас ману раньше хила. */
	static boolean duty(Player phantom)
	{
		if (!able(phantom))
		{
			return false;
		}
		final Boolean ordered = ORDERED.get(phantom.getObjectId());
		return ordered != null ? ordered : dutyProfile(PhantomData.getInstance().getTemplate(phantom.getName()));
	}

	/** Позвали или приняли в пати: прежние приказы не в счёт. */
	static void reset(Player phantom)
	{
		ORDERED.remove(phantom.getObjectId());
		ASKED.remove(phantom.getObjectId());
	}

	/**
	 * Приказ «лей ману» или «хватит маны».
	 * @param speaker кто просит: ему — первому
	 * @return что сделано — для мозгов
	 */
	static String order(Player phantom, Player speaker, boolean on)
	{
		if (!able(phantom))
		{
			return "нельзя: ты не умеешь лить ману, это умеют эльфийские старейшины и старейшины Шилен";
		}
		if (!on)
		{
			ORDERED.put(phantom.getObjectId(), false);
			ASKED.remove(phantom.getObjectId());
			return "сделано: ману больше не караулишь, лечишь как обычно";
		}
		ORDERED.put(phantom.getObjectId(), true);
		final String name = speaker.getName();
		if (able(speaker))
		{
			return "сделано: следишь за маной пати; самому " + name + " её не залить — Recharge на старейшин не действует";
		}
		ASKED.put(phantom.getObjectId(), new Request(speaker.getObjectId(), System.currentTimeMillis() + ASKED_TIME));
		return "сделано: льёшь ману, первым — " + name + ", и следишь за маной магов и хилеров";
	}

	/**
	 * Кому лить ману вместо обычного хила. Зовёт {@link PhantomSupport} перед хилом.
	 * @param members пати рядом, вместе с самим фантомом
	 * @return цель Recharge или {@code null}: некому, нечем или кто-то умирает
	 */
	static Player target(Player phantom, List<Player> members)
	{
		if (!duty(phantom))
		{
			return null;
		}
		final Request request = ASKED.get(phantom.getObjectId());
		final boolean waiting = (request != null) && (System.currentTimeMillis() < request.until());
		final List<Player> players = new ArrayList<>();
		final List<Mate> mates = new ArrayList<>();
		boolean otherHealer = false;
		for (Player member : members)
		{
			if (member == phantom)
			{
				continue;
			}
			final PhantomTemplate.Role role = PersonalRoles.of(member);
			// На живого лекаря не рассчитывает: его руки заняты чем угодно. Другой старейшина на мане лечит по тем же правилам — тоже не в счёт.
			otherHealer |= (role == PhantomTemplate.Role.HEALER) && (PhantomData.getInstance().getTemplate(member.getName()) != null) && !member.isDead() && !duty(member) && (PhantomSupport.usableHeal(member) != null);
			players.add(member);
			mates.add(new Mate(member.isDead(), percent(member.getCurrentHp(), member.getMaxHp()), percent(member.getCurrentMp(), member.getMaxMp()), able(member),
				role == PhantomTemplate.Role.HEALER ? Need.HEALER : PhantomHunterOutfit.caster(member) || (role == PhantomTemplate.Role.BUFFER) ? Need.CASTER : Need.FIGHTER, waiting && (request.player() == member.getObjectId())));
		}
		final int index = pick(mates, percent(phantom.getCurrentHp(), phantom.getMaxHp()), percent(phantom.getCurrentMp(), phantom.getMaxMp()), otherHealer);
		return index < 0 ? null : players.get(index);
	}

	/**
	 * Само решение, без игры.
	 * @param ownHp HP старейшины, %
	 * @param ownMp его MP, %
	 * @param otherHealer в пати есть другой лекарь, который может лечить сейчас
	 * @return номер в списке или -1
	 */
	static int pick(List<Mate> mates, double ownHp, double ownMp, boolean otherHealer)
	{
		final int dying = otherHealer ? DYING : DYING_ALONE;
		if ((ownMp < OWN_RESERVE) || (ownHp < dying))
		{
			return -1;
		}
		int best = -1;
		for (int i = 0; i < mates.size(); i++)
		{
			final Mate mate = mates.get(i);
			if (mate.dead())
			{
				// Поднять некому, кроме него, — сперва рес.
				if (!otherHealer)
				{
					return -1;
				}
				continue;
			}
			if (mate.hp() < dying)
			{
				return -1;
			}
			if (!mate.recharges() && (mate.mp() < below(mate)) && ((best < 0) || before(mate, mates.get(best))))
			{
				best = i;
			}
		}
		return best;
	}

	private static int below(Mate mate)
	{
		return mate.asked() ? ASKED_BELOW : mate.need() == Need.HEALER ? HEALER_BELOW : mate.need() == Need.CASTER ? CASTER_BELOW : FIGHTER_BELOW;
	}

	private static boolean before(Mate one, Mate other)
	{
		if (one.asked() != other.asked())
		{
			return one.asked();
		}
		return one.need() != other.need() ? one.need().ordinal() < other.need().ordinal() : one.mp() < other.mp();
	}

	private static double percent(double now, double max)
	{
		return (now * 100) / Math.max(1, max);
	}
}
