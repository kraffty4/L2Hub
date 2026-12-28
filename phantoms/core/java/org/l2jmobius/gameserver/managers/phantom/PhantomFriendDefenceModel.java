// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * L2Hub: друзья вступаются (docs/PHANTOMS.md, раздел 4.229; ключ {@code HunterFriendDefence}) — кто начал, кого защищают и кто решится. Без сервера.<br>
 * Чтобы одна стычка не втянула весь мир: защищают только того, кого ударили первым; за зачинщика и за самих заступников не вступаются; на одного зачинщика — не больше {@link #crowd}.
 */
final class PhantomFriendDefenceModel
{
	/** Пара не била друг друга столько — следующий удар начинает новую ссору, мс. */
	static final long QUIET = 60000;
	/** Стычка помнится столько после последнего удара зачинщика, мс. */
	static final long INCIDENT = 90000;
	/** Один и тот же заступник против того же зачинщика — не чаще, мс. */
	static final long AGAIN = 600000;
	/** Друзей смотрят снова, пока бьют, — вдруг подошёл ещё кто-то, мс. */
	private static final long LOOK = 8000;
	private static final int CROWD = 2;
	private static final int CROWD_PK = 4;
	private static final int LEVEL_GAP = 3;
	private static final double HP = 0.6;

	/** Зачинщик и те, кто против него. */
	static final class Incident
	{
		final int aggressor;
		final int victim;
		long last;
		long looked;
		final Set<Integer> helpers = new HashSet<>();
		final Set<Integer> asked = new HashSet<>();

		Incident(int aggressor, int victim)
		{
			this.aggressor = aggressor;
			this.victim = victim;
		}
	}

	private static final class Quarrel
	{
		int first;
		long last;
	}

	/** Пара (меньший, больший) → кто ударил первым. */
	private final Map<Long, Quarrel> _quarrels = new HashMap<>();
	/** Зачинщик → его стычка: одна за раз. */
	private final Map<Integer, Incident> _incidents = new HashMap<>();
	/** «Заступник:зачинщик» → когда можно снова. */
	private final Map<Long, Long> _again = new HashMap<>();

	/**
	 * Персонаж ударил персонажа.
	 * @param guilty жертва сама с кармой: за ПК не вступаются
	 * @return стычка, на которую пора посмотреть друзьям жертвы, или {@code null}
	 */
	synchronized Incident hit(int attacker, int target, boolean guilty, long now)
	{
		final Quarrel quarrel = _quarrels.computeIfAbsent(key(Math.min(attacker, target), Math.max(attacker, target)), id -> new Quarrel());
		if ((quarrel.first == 0) || ((now - quarrel.last) > QUIET))
		{
			quarrel.first = attacker;
		}
		quarrel.last = now;
		// Зачинщик и заступник бьются дальше, даже когда жертва уже лежит: это всё та же стычка, и новой из неё не выйдет.
		for (Incident incident : _incidents.values())
		{
			if (((now - incident.last) <= INCIDENT) && (((incident.aggressor == attacker) && incident.helpers.contains(target)) || ((incident.aggressor == target) && incident.helpers.contains(attacker))))
			{
				incident.last = now;
				return null;
			}
		}
		// Даёт сдачи — не зачинщик.
		if ((quarrel.first != attacker) || guilty)
		{
			return null;
		}
		final Incident against = live(target, now);
		if (against != null)
		{
			// Бьют зачинщика чужой ссоры: сам виноват.
			return null;
		}
		for (Incident incident : _incidents.values())
		{
			// Заступнику достаётся — за него самого уже никто не вступается.
			if (((now - incident.last) <= INCIDENT) && incident.helpers.contains(target))
			{
				return null;
			}
		}
		Incident incident = live(attacker, now);
		if (incident == null)
		{
			incident = new Incident(attacker, target);
			_incidents.put(attacker, incident);
		}
		else if (incident.victim != target)
		{
			return null;
		}
		incident.last = now;
		if ((now - incident.looked) < LOOK)
		{
			return null;
		}
		incident.looked = now;
		return incident;
	}

	private Incident live(int aggressor, long now)
	{
		final Incident incident = _incidents.get(aggressor);
		return (incident != null) && ((now - incident.last) <= INCIDENT) ? incident : null;
	}

	/** Сколько заступников выйдет против одного. */
	static int crowd(boolean pk)
	{
		return pk ? CROWD_PK : CROWD;
	}

	/**
	 * @param size сколько придёт с ним: за ведущим бьёт и его пати
	 * @return этого друга ещё не спрашивали, и место среди заступников есть всем, кто придёт
	 */
	synchronized boolean ask(Incident incident, int helper, int size, boolean pk, long now)
	{
		return ((incident.helpers.size() + size) <= crowd(pk)) && (now >= _again.getOrDefault(key(helper, incident.aggressor), 0L)) && incident.asked.add(helper);
	}

	/** Не вышло прямо сейчас (зачинщик ещё без флага, друг добивает моба): спросить снова. */
	synchronized void later(Incident incident, int helper)
	{
		incident.asked.remove(helper);
	}

	synchronized void joined(Incident incident, int helper, long now)
	{
		incident.helpers.add(helper);
		_again.put(key(helper, incident.aggressor), now + AGAIN);
	}

	/** @return {@code helper} вступился против {@code aggressor}, и тот начал сам */
	synchronized boolean deserved(int aggressor, int helper)
	{
		final Incident incident = _incidents.get(aggressor);
		return (incident != null) && incident.helpers.contains(helper);
	}

	/**
	 * Силы: не слабее зачинщика больше чем на {@value #LEVEL_GAP} уровня — с каждым уже вступившимся на два больше, — и цел.
	 * @param pk у зачинщика карма: на ПК идут смелее
	 */
	static boolean able(int level, int foe, double hp, int helpers, boolean pk)
	{
		return (hp >= HP) && (level >= (foe - LEVEL_GAP - (helpers * 2) - (pk ? 2 : 0)));
	}

	/**
	 * Характер и дружба: чем больше он должен другу и чем вспыльчивее, тем вернее бросится.
	 * @param gratitude благодарность другу, от 3
	 * @param temper вспыльчивость, около 1
	 * @return шанс, %
	 */
	static int chance(double gratitude, float temper)
	{
		return (int) Math.max(15, Math.min(95, 35 + (Math.min(8, gratitude) * 5) + ((temper - 1) * 50)));
	}

	synchronized void prune(long now)
	{
		_quarrels.values().removeIf(quarrel -> (now - quarrel.last) > QUIET);
		_again.values().removeIf(until -> now >= until);
		for (Iterator<Incident> it = _incidents.values().iterator(); it.hasNext();)
		{
			if ((now - it.next().last) > INCIDENT)
			{
				it.remove();
			}
		}
	}

	synchronized void clear()
	{
		_quarrels.clear();
		_incidents.clear();
		_again.clear();
	}

	private static long key(int a, int b)
	{
		return (((long) a) << 32) | (b & 0xFFFFFFFFL);
	}
}
