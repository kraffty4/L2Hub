// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * L2Hub: какой групповой баф, песню или танец кастовать следующим (docs/PHANTOMS.md, бафы всех классов). Чистый расчёт без мира: что умеет бафер, кто рядом и на ком чего нет,
 * сколько маны и идёт ли бой. Снимок собирает {@link PhantomPartyBuffs}, он же кастует.
 */
final class PhantomBuffPlan
{
	/** Кому баф полезен. */
	enum Aim
	{
		FIGHTER, MAGE, SHIELD, ALL
	}

	/** Когда нужен: всегда, только против рейд-босса, только когда ранены. */
	enum When
	{
		ALWAYS, BOSS, HURT
	}

	/** До кого достаёт каст. */
	enum Reach
	{
		PARTY, PARTY_CLAN, CLAN
	}

	enum Do
	{
		NOTHING, CAST, WAIT
	}

	/**
	 * @param guard защитный: в тяжёлом бою раньше остальных
	 * @param type тип эффекта: два бафа одного типа вместе не висят
	 * @param level сила внутри типа
	 * @param closes типы, которые он снимает и не пускает
	 * @param cost сколько MP уйдёт сейчас, вместе с надбавкой за висящие песни; {@link #NOT_READY} — на откате
	 * @param mine уже висит на ком-то из своих от этого бафера
	 */
	record Buff(int id, boolean song, Aim aim, When when, boolean guard, String type, int level, Set<String> closes, Reach reach, int range, int cost, boolean mine)
	{
	}

	/**
	 * @param covered id бафов, которых ему не нужно: висит и не кончается, закрыт более сильным или занят чужим
	 * @param has id бафов, тип которых на нём уже висит: слота новый каст не займёт
	 * @param loses id бафов, каст которых заменил бы ему долгое коротким: тот же тип или все простые, которые сильный снимает; самому ему такой не нужен
	 */
	record Member(int id, boolean caster, boolean shield, boolean party, boolean clan, double distance, double hp, Set<Integer> covered, Set<Integer> has, Set<Integer> loses, boolean songSlot, boolean buffSlot)
	{
	}

	/**
	 * @param fight рядом кто-то из своих дерётся
	 * @param hard тяжёлый бой: рейд-босс или пати бьют всерьёз
	 * @param asked велено перебафать
	 * @param waited отставших уже ждали
	 * @param mp запас MP в процентах
	 * @param mpNow и сколько это
	 * @param only только этим: {@link Aim#ALL} — всем
	 * @param wishes id, о которых попросили словами
	 */
	record Scene(boolean fight, boolean hard, boolean boss, boolean asked, boolean waited, double mp, int mpNow, int mpMax, Aim only, Set<Integer> wishes)
	{
	}

	/** @param far кого ждать или к кому идти */
	record Step(Do what, int buff, List<Integer> far)
	{
		static final Step NOTHING = new Step(Do.NOTHING, 0, List.of());
	}

	static final int NOT_READY = Integer.MAX_VALUE;
	/** Ниже этого запаса долгий баф в спокойной обстановке ждёт. */
	static final int LONG_MIN_MP = 30;
	/** Кто-то при смерти: лечащий чант — почти до конца маны. */
	static final int DYING_MIN_MP = 10;
	/** Ради себя одного тратится, пока маны много: она нужна и на удары. */
	static final int ALONE_MIN_MP = 60;
	/** Песня дороже этой доли всей маны без нужды не поётся: каждая висящая прибавляет к цене половину. */
	static final int DEAR_SONG = 35;
	static final int HURT_HP = 70;
	static final int DYING_HP = 40;

	private PhantomBuffPlan()
	{
	}

	/**
	 * @param known что умеет и может сейчас, по приоритету
	 * @param self бафер
	 * @param others живые товарищи по пати поблизости, без него
	 */
	static Step next(List<Buff> known, Member self, List<Member> others, Scene scene)
	{
		return next(known, self, others, scene, Integer.MAX_VALUE);
	}

	/** Карточка барда может уменьшить число песен, но не поднять его выше доступного по мане. */
	static Step next(List<Buff> known, Member self, List<Member> others, Scene scene, int maxSongs)
	{
		final List<Member> all = new ArrayList<>(others);
		all.add(self);
		final boolean dying = all.stream().anyMatch(member -> member.hp() < DYING_HP);
		int songs = Math.min(maxSongs, songs(scene, others.isEmpty()));
		for (Buff buff : order(known, all, scene))
		{
			final boolean wished = scene.wishes().contains(buff.id());
			final List<Member> near = new ArrayList<>();
			final List<Integer> far = new ArrayList<>();
			boolean harm = false;
			for (Member member : all)
			{
				if ((member != self) && !reaches(buff, member))
				{
					continue;
				}
				final boolean inRange = (member == self) || (member.distance() <= buff.range());
				// Каст ложится на всех в радиусе, а не только на тех, кому он нужен.
				if (inRange && !wished && ((!member.has().contains(buff.id()) && !(buff.song() ? member.songSlot() : member.buffSlot())) || ((member != self) && member.loses().contains(buff.id()))))
				{
					harm = true;
					break;
				}
				if (member.covered().contains(buff.id()) || (!wished && member.loses().contains(buff.id())) || !wants(buff, member, scene, wished))
				{
					continue;
				}
				if (inRange)
				{
					near.add(member);
				}
				else
				{
					far.add(member.id());
				}
			}
			// Ради себя одного в пати не поёт, а долгий баф кастует, пока маны много.
			if (!wished && (near.size() == 1) && (near.get(0) == self) && ((buff.song() && !others.isEmpty()) || (!scene.asked() && (scene.mp() < ALONE_MIN_MP))))
			{
				near.clear();
			}
			final boolean needed = !near.isEmpty() || !far.isEmpty();
			// Песня, которую дал не он (бесплатный набор, второй бард), в его счёт не идёт.
			if (harm || (buff.song() && !wished && (needed || buff.mine()) && (--songs < 0)) || !needed || !affordable(buff, scene, wished, dying))
			{
				continue;
			}
			if (!far.isEmpty() && !scene.fight() && !scene.waited())
			{
				return new Step(Do.WAIT, buff.id(), far);
			}
			if (near.isEmpty())
			{
				continue;
			}
			return new Step(Do.CAST, buff.id(), List.of());
		}
		return Step.NOTHING;
	}

	/** Что держать, в каком порядке: просьбы, защита в тяжёлом бою, полезное большинству, остальное. Из одного типа остаётся одно. */
	static List<Buff> order(List<Buff> known, List<Member> all, Scene scene)
	{
		final Map<Integer, Integer> takers = new HashMap<>();
		final Map<String, Buff> best = new HashMap<>();
		int hurt = 0;
		boolean dying = false;
		for (Member member : all)
		{
			hurt += member.hp() < HURT_HP ? 1 : 0;
			dying |= member.hp() < DYING_HP;
		}
		for (Buff buff : known)
		{
			final boolean wished = scene.wishes().contains(buff.id());
			if (!wished && (((buff.when() == When.BOSS) && !scene.boss()) || ((buff.when() == When.HURT) && !(scene.fight() && (dying || (hurt > 1))))
				|| (buff.song() && !scene.fight() && !scene.boss() && !scene.asked())))
			{
				continue;
			}
			int count = 0;
			for (Member member : all)
			{
				count += ((member == all.get(all.size() - 1)) || reaches(buff, member)) && wants(buff, member, scene, wished) ? 1 : 0;
			}
			if (count == 0)
			{
				continue;
			}
			takers.put(buff.id(), wished ? Integer.MAX_VALUE : count);
			if (!buff.type().equals("NONE"))
			{
				best.merge(buff.type(), buff, (a, b) ->
				{
					final int more = Integer.compare(takers.get(b.id()), takers.get(a.id()));
					return (more > 0) || ((more == 0) && (b.level() > a.level())) ? b : a;
				});
			}
		}
		// Сильный закрыл бы слот простого: простой не тратит ману.
		for (Buff strong : known)
		{
			if (takers.containsKey(strong.id()) && !strong.closes().isEmpty())
			{
				known.stream().filter(buff -> (takers.getOrDefault(buff.id(), Integer.MAX_VALUE) != Integer.MAX_VALUE) && strong.closes().contains(buff.type())).forEach(buff -> takers.remove(buff.id()));
			}
		}
		final List<Buff> result = new ArrayList<>();
		for (int turn = 0; turn < 4; turn++)
		{
			for (Buff buff : known)
			{
				final Integer count = takers.get(buff.id());
				if ((count == null) || (!buff.type().equals("NONE") && (best.get(buff.type()) != buff)))
				{
					continue;
				}
				final int place = count == Integer.MAX_VALUE ? 0 : scene.hard() && buff.guard() ? 1 : (count * 4) >= all.size() ? 2 : 3;
				if (place == turn)
				{
					result.add(buff);
				}
			}
		}
		return result;
	}

	/** Сколько песен и танцев держать при этом запасе маны. */
	static int songs(Scene scene, boolean alone)
	{
		final double mp = scene.mp();
		if (scene.hard() || scene.asked())
		{
			return mp >= 50 ? 8 : mp >= 25 ? 5 : mp >= 10 ? 3 : 0;
		}
		if (alone)
		{
			return mp >= ALONE_MIN_MP ? 2 : 0;
		}
		return mp >= 75 ? 5 : mp >= 50 ? 4 : mp >= 30 ? 2 : 0;
	}

	static boolean reaches(Buff buff, Member member)
	{
		return switch (buff.reach())
		{
			case PARTY -> member.party();
			case PARTY_CLAN -> member.party() || member.clan();
			case CLAN -> member.clan();
		};
	}

	static boolean suits(Aim aim, boolean caster, boolean shield)
	{
		return switch (aim)
		{
			case FIGHTER -> !caster;
			case MAGE -> caster;
			case SHIELD -> shield;
			case ALL -> true;
		};
	}

	private static boolean wants(Buff buff, Member member, Scene scene, boolean wished)
	{
		return wished || (suits(buff.aim(), member.caster(), member.shield()) && suits(scene.only(), member.caster(), member.shield()) && ((buff.when() != When.HURT) || (member.hp() < HURT_HP)));
	}

	private static boolean affordable(Buff buff, Scene scene, boolean wished, boolean dying)
	{
		if (buff.cost() > scene.mpNow())
		{
			return false;
		}
		// Лечащий чант держится 15 секунд: без порога он съел бы всю ману за один бой.
		if (!wished && (buff.when() == When.HURT))
		{
			return scene.mp() >= (dying ? DYING_MIN_MP : LONG_MIN_MP);
		}
		if (wished || scene.hard() || scene.asked())
		{
			return true;
		}
		return buff.song() ? (buff.cost() * 100L) <= ((long) scene.mpMax() * DEAR_SONG) : scene.mp() >= LONG_MIN_MP;
	}
}
