// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyRoles.Part;

/**
 * L2Hub: роль того, кто в мире (docs/PHANTOMS.md, «Роли в пати»). У пешки — по шаблону и классу, до которого она растёт: будущий свс и в двадцать лет свс, а не рыцарь.
 * У живого — по классу: профет не маг, оверлорд не хилер. Слова и правила — в {@link PhantomPartyRoles}.
 */
final class PhantomRoles
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRoles.class.getName());

	/** Друг и тот, с кем договорились, идёт в пати и при такой разнице: дальше опыт в пати почти не делится. */
	static final int BOND_LEVEL_GAP = 9;

	private PhantomRoles()
	{
	}

	private static PhantomTemplate template(Player player)
	{
		return PhantomManager.getInstance().isPhantom(player) ? PhantomData.getInstance().getTemplate(player.getName()) : null;
	}

	static String playerClass(PhantomTemplate template)
	{
		final PlayerClass last = PlayerClass.getPlayerClass(template.getClassId(Integer.MAX_VALUE));
		return last == null ? "" : last.name();
	}

	static String playerClass(Player player)
	{
		final PhantomTemplate template = template(player);
		return template != null ? playerClass(template) : player.getPlayerClass().name();
	}

	/**
	 * @return HEALER, BUFFER, TANK или DAMAGE
	 */
	static String role(Player player)
	{
		final PhantomTemplate template = template(player);
		return template != null ? template.getRole().name() : PhantomPartyRoles.role(player.getPlayerClass().name());
	}

	/** {@link PhantomPartyRoles#rank}: 0 — тот самый, больше — на худой конец, -1 — не тот. */
	static int rank(Part want, PhantomTemplate template)
	{
		return PhantomPartyRoles.rank(want, template.getRole().name(), playerClass(template));
	}

	/** {@link PhantomPartyRoles#bars}: эту роль из сбора вычеркнули. */
	static boolean bars(Part part, PhantomTemplate template)
	{
		return PhantomPartyRoles.bars(part, template.getRole().name(), playerClass(template));
	}

	static int rank(Part want, Player player)
	{
		return PhantomPartyRoles.rank(want, role(player), playerClass(player));
	}

	/** {@link PhantomPartyRoles#seat}: какое место саппорта он занимает. */
	static String seat(Player player)
	{
		return PhantomPartyRoles.seat(role(player), playerClass(player));
	}

	static String seat(PhantomTemplate template)
	{
		return PhantomPartyRoles.seat(template.getRole().name(), playerClass(template));
	}

	/** Место баффера: певец, танцор, шаман, профет; у остальных и у хилера — пусто. */
	static String buffSeat(Player player)
	{
		return "BUFFER".equals(role(player)) ? seat(player) : "";
	}

	static String buffSeat(PhantomTemplate template)
	{
		return template.getRole() == PhantomTemplate.Role.BUFFER ? seat(template) : "";
	}

	/**
	 * @return места саппортов, которые в его пати уже заняты, вместе с ним самим
	 */
	static Set<String> seats(Player player)
	{
		final Set<String> seats = new HashSet<>();
		for (Player member : player.isInParty() ? player.getParty().getMembers() : List.of(player))
		{
			final String seat = seat(member);
			if (!seat.isEmpty())
			{
				seats.add(seat);
			}
		}
		return seats;
	}

	/** Среди мест есть чей-то баф: профет, шаман, певец или танцор. */
	static boolean buffed(Set<String> seats)
	{
		return seats.stream().anyMatch(seat -> !"HEALER".equals(seat));
	}

	/** Бесплатных бафов в мире нет: без саппорта пати ходит голой. */
	static boolean buffsNeeded()
	{
		return !PhantomSupport.freeBuffs();
	}

	/**
	 * @return как его зовут в чате: «свс», «пп», «хил», «танк», «лук», «маг», «дд»
	 */
	static String word(PhantomTemplate template, Player player)
	{
		final String word = PhantomPartyRoles.word(template.getRole().name(), playerClass(template));
		return !"дд".equals(word) ? word : PhantomHunterOutfit.ammoId(player) > 0 ? "лук" : PhantomHunterOutfit.caster(player) ? "маг" : word;
	}

	/**
	 * Друг, открытое обещание «ещё сходим» или уговор качаться вместе (ключ {@code HunterFriendInvites}) либо назначенная встреча ({@link PhantomMeetings}): этого человека он ждёт.
	 */
	static boolean bonded(Player hunter, Player player)
	{
		return PhantomMeetings.with(hunter, player) || (PhantomHuntersConfig.HUNTER_FRIEND_INVITES && (PhantomRelations.getInstance().isFriend(hunter, player) || PhantomPromises.getInstance().isOpen(hunter, player) || !PhantomPact.getInstance().mode(hunter.getName(), player).isEmpty()));
	}

	/**
	 * @return с какой разницей уровней он идёт в пати к этому живому
	 */
	static int inviteGap(Player hunter, Player player, int usual)
	{
		return bonded(hunter, player) ? Math.max(usual, BOND_LEVEL_GAP) : usual;
	}

	/**
	 * @return разница уровней, которая мешает пати; в пределах {@link #inviteGap} — 0
	 */
	static int strain(Player hunter, Player player, int usual)
	{
		final int gap = Math.abs(hunter.getLevel() - player.getLevel());
		return gap <= inviteGap(hunter, player, usual) ? 0 : gap;
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = PARTYROLES}, только на копии базы: на каждую роль ищется пешка, другой охотник близкого уровня кричит «лфм нужен …», и смотрим, кто откликнулся; потом та же роль вычеркнута.
	 * Откликнувшихся тут же отпускают. Нет пешек роли или некому крикнуть — skipped.
	 */
	static void selfTest(List<Player> world)
	{
		ThreadPool.execute(() -> runSelfTest(world));
	}

	private static void runSelfTest(List<Player> world)
	{
		final String tag = "SelfTest PARTYROLES: ";
		final List<String> failed = new ArrayList<>();
		final List<String> skipped = new ArrayList<>();
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		int ok = 0;
		final List<Player> shuffled = new ArrayList<>(world);
		Collections.shuffle(shuffled);
		for (Part part : new Part[]
		{
			Part.HEALER,
			Part.TANK,
			Part.DAMAGE,
			Part.PROPHET,
			Part.SINGER,
			Part.DANCER,
			Part.OVERLORD,
			Part.WARCRYER,
			Part.SHAMAN,
			Part.BUFFER,
			Part.SUPPORT,
			Part.SOUL_BREAKER
		})
		{
			Player caller = null;
			boolean exists = false;
			for (Player subject : shuffled)
			{
				if (rank(part, subject) != 0)
				{
					continue;
				}
				exists = true;
				caller = shuffled.stream().filter(other -> (other != subject) && (rank(part, other) != 0) && manager.canAnswer(subject, other) && manager.canAnswer(other, subject) && (Math.abs(other.getLevel() - subject.getLevel()) <= 3)).findFirst().orElse(null);
				if (caller != null)
				{
					break;
				}
			}
			if (caller == null)
			{
				skipped.add(part.ru() + (exists ? " (некому крикнуть)" : " (нет пешек)"));
				continue;
			}
			final Player shouter = caller;
			final String shout = "лфм нужен " + part.ru();
			final List<PhantomTemplate> came = manager.shoutTest(shouter, shout);
			final boolean right = !came.isEmpty() && came.stream().allMatch(template -> rank(part, template) == 0);
			LOGGER.info(tag + (right ? "OK " : "WRONG ") + shouter.getName() + " (" + shouter.getLevel() + ") «" + shout + "»: " + told(came));
			ok += right ? 1 : 0;
			if (!right)
			{
				failed.add(shout);
			}

			final String without = "лфм, " + part.ru() + " не нужен";
			final List<PhantomTemplate> others = manager.shoutTest(shouter, without);
			final boolean clean = others.stream().noneMatch(template -> bars(part, template));
			LOGGER.info(tag + (clean ? "OK " : "WRONG ") + shouter.getName() + " «" + without + "»: " + told(others));
			ok += clean ? 1 : 0;
			if (!clean)
			{
				failed.add(without);
			}
		}
		LOGGER.info(tag + "done, " + ok + " ok, " + failed.size() + " wrong" + (skipped.isEmpty() ? "" : ", skipped " + skipped) + "." + (failed.isEmpty() ? "" : " " + failed));
	}

	private static String told(List<PhantomTemplate> came)
	{
		final List<String> names = new ArrayList<>();
		for (PhantomTemplate template : came)
		{
			names.add(template.getName() + " " + playerClass(template));
		}
		return names.isEmpty() ? "никто" : String.join(", ", names);
	}
}
