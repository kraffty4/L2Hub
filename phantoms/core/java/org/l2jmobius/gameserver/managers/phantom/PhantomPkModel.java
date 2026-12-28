// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Пешки с ПК-нравом ({@link PhantomPkNature}, docs/PHANTOMS.md, 4.246): решения без сервера — кто такой, из-за чего, на кого нельзя, сколько их разом и как часто. */
final class PhantomPkModel
{
	/** За что добивает: вылазка ПК или красный отбился. Кровь за кровь — без отметки. */
	enum Motive
	{
		PREY,
		DEFENCE
	}

	/** Повод вылазки, сильные первыми. */
	enum Reason
	{
		/** Личный враг. */
		ENEMY,
		/** Отжал моба или дроп, послал, обидел соклановца. */
		SCORE,
		/** Свой карман пуст, а место хлебное. */
		PLACE
	}

	/** Жертва младше его не больше чем на столько уровней, старше — не больше чем на столько. */
	static final int YOUNGER = 3;
	static final int OLDER = 2;
	/** Ниже этой доли HP сам не нападает и раненого не бьёт: это добивание. */
	static final double HEALTH = 0.7;
	/** Пати от стольких не трогает. */
	static final int PARTY = 3;
	static final long HOUR = 3600000;
	/** Одну и ту же жертву — не чаще; одного живого все вместе — не чаще. */
	static final long SAME_VICTIM = 72 * HOUR;
	static final long LIVING_GAP = 6 * HOUR;
	/** Живой вошёл в игру недавно или стоит без движения: его не трогают. */
	static final long FRESH = 600000;
	static final long IDLE = 180000;
	/** Угроза звучит за столько до удара. */
	static final long WARN_MIN = 5000;
	static final long WARN_MAX = 10000;
	/** Жертв за трое суток больше не бывает: чаще раза в час на вылазку не ходят. */
	private static final int REMEMBERED = 72;

	/** Нападающий сейчас. {@code last} — ещё одно убийство, и он теряет вещи; {@code busy} — не на каче, в пати, устал или его ждут; {@code bad} — город, осада, инстанс, стартовые земли. */
	record Killer(int level, double health, boolean last, boolean reckless, boolean busy, boolean bad)
	{
	}

	/**
	 * Кого выбрал.
	 * @param own свой: друг, клан, альянс, пати, война кланов
	 * @param busy мёртв, невидим, на ивенте, Олимпиаде, дуэли, в лавке или в сделке, с кем-то дерётся
	 * @param red сам красный: на него нападают без вылазки
	 * @param entered сколько живой в игре, мс
	 * @param idle сколько живой стоит на месте, мс
	 * @param hitAgo когда на этого живого нападали последний раз, мс назад
	 */
	record Victim(int level, double health, boolean living, int party, boolean blessed, boolean own, boolean busy, boolean bad, boolean red, boolean sitting, long entered, long idle, long hitAgo)
	{
	}

	private PhantomPkModel()
	{
	}

	/**
	 * Во сколько раз пешка вероятнее средней станет ПК: вспыльчивость и риск. Множитель подобран по таблице пешек High Five: при доле 3 % их выходит около трёх из ста, почти все горячие.
	 * @param gentle лекарь или бафер, осторожный или со своей историей: никогда
	 */
	static double weight(double temper, double risk, boolean gentle)
	{
		final double hot = temper * risk;
		return gentle || (hot < 1) ? 0 : 0.7 * hot * hot * hot * hot;
	}

	/** Постоянный отбор: решают имя и характер, поэтому при той же доле это всегда одни и те же пешки, а при большей к ним добавляются новые. */
	static boolean born(String name, double weight, double share)
	{
		return (share > 0) && ((draw(name) * 100) < (share * weight));
	}

	/** @return 0…1, для одного имени всегда одно */
	static double draw(String name)
	{
		long hash = 1125899906842597L;
		for (char c : name.toLowerCase(Locale.ROOT).toCharArray())
		{
			hash = (31 * hash) + c;
		}
		hash = (hash ^ (hash >>> 33)) * 0xff51afd7ed558ccdL;
		hash = (hash ^ (hash >>> 33)) * 0xc4ceb9fe1a85ec53L;
		return ((hash ^ (hash >>> 33)) >>> 11) * 0x1.0p-53;
	}

	/**
	 * Угроза прозвучала, а удара нет. Забрало чужое дело — вылазка не потрачена; жертва убежала или самому расхотелось — потрачена.
	 * @param mine отказ нападающего, {@code null} — он готов; {@code "gone"} — вышел из игры
	 * @param theirs отказ жертвы
	 * @param living жертва — живой: он услышал угрозу и ушёл, значит, она сработала
	 */
	static boolean taken(String mine, String theirs, boolean living)
	{
		return "busy".equals(mine) || "gone".equals(mine) || "wrong place".equals(mine) || (!living && ("busy".equals(theirs) || "gone".equals(theirs) || "peace zone or siege".equals(theirs) || "a party".equals(theirs)));
	}

	/** @return есть ли место ещё одному: всего не больше {@code max} и один на десять уровней */
	static boolean room(Collection<Integer> levels, int level, int max)
	{
		return (levels.size() < max) && levels.stream().noneMatch(other -> (other / 10) == (level / 10));
	}

	/** @return почему он сейчас не нападает, или {@code null} */
	static String refusal(Killer me)
	{
		return me.busy ? "busy" : me.bad ? "wrong place" : me.health < HEALTH ? "hurt" : me.last && !me.reckless ? "too many kills" : null;
	}

	/**
	 * @param least {@code HunterPkVictimLevel}: младше — новичок
	 * @param players {@code HunterPkPlayers}: можно ли на живых
	 * @return почему этого не трогают, или {@code null}
	 */
	static String refusal(Killer me, Victim it, int least, boolean players)
	{
		if (it.living && !players)
		{
			return "a player";
		}
		if ((it.level < least) || it.blessed)
		{
			return "a newbie";
		}
		if (it.busy)
		{
			return "busy";
		}
		if (it.bad)
		{
			return "peace zone or siege";
		}
		if (it.own)
		{
			return "a friend";
		}
		if (it.red)
		{
			return "red";
		}
		if (it.party >= PARTY)
		{
			return "a party";
		}
		if ((it.level < (me.level - YOUNGER)) || (it.level > (me.level + OLDER)))
		{
			return "level";
		}
		if (it.health < HEALTH)
		{
			return "hurt";
		}
		if (it.living && (it.sitting || (it.entered < FRESH) || (it.idle >= IDLE)))
		{
			return "resting, just entered or away";
		}
		return it.living && (it.hitAgo < LIVING_GAP) ? "attacked today" : null;
	}

	/** @return из-за чего, или {@code null} — повода нет, случайного прохожего не трогает */
	static Reason reason(boolean enemy, double grudge, double gratitude, boolean samePlace, boolean poor)
	{
		return enemy ? Reason.ENEMY : (grudge >= 1) && (grudge > gratitude) ? Reason.SCORE : samePlace && poor ? Reason.PLACE : null;
	}

	/** Жертва услышала угрозу: встретит или побежит. */
	static boolean stands(double temper, int gap, double health)
	{
		return (temper >= 0.8) && (gap <= OLDER) && (health >= 0.5);
	}

	// ---------- Память ----------

	/** Когда был на вылазке последний раз (часы игры пешки) и кого недавно убивал: номер жертвы → время, мс. */
	record Past(double hour, Map<Integer, Long> victims)
	{
		boolean rested(double hours, int gap)
		{
			return (hour < 0) || (hours < hour) || ((hours - hour) >= gap);
		}

		boolean knows(int victim, long now)
		{
			return (now - victims.getOrDefault(victim, Long.MIN_VALUE / 2)) < SAME_VICTIM;
		}

		Past after(double hours, int victim, long now)
		{
			final Map<Integer, Long> next = new LinkedHashMap<>(victims);
			// Забывается по времени, а не по числу: при коротком HunterPkGapHours шесть последних жертв менялись бы за шесть часов.
			next.values().removeIf(at -> (now - at) >= SAME_VICTIM);
			next.remove(victim);
			next.put(victim, now);
			final List<Integer> old = new ArrayList<>(next.keySet());
			for (int i = 0; i < (old.size() - REMEMBERED); i++)
			{
				next.remove(old.get(i));
			}
			return new Past(hours, next);
		}

		String encode()
		{
			// Вниз, а не к ближайшему: округлённый вверх час вылазки оказался бы в будущем, и rested принял бы это за переведённые часы.
			final StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "%.2f", Math.floor(hour * 100) / 100));
			victims.forEach((id, at) -> sb.append(';').append(id).append('@').append(at));
			return sb.toString();
		}

		/** Испорченная запись — как пустая. */
		static Past decode(String text)
		{
			final Map<Integer, Long> victims = new LinkedHashMap<>();
			double hour = -1;
			if ((text != null) && !text.isBlank())
			{
				try
				{
					final String[] parts = text.split(";");
					for (int i = 1; i < parts.length; i++)
					{
						final String[] pair = parts[i].split("@");
						victims.put(Integer.parseInt(pair[0]), Long.parseLong(pair[1]));
					}
					hour = Double.parseDouble(parts[0]);
				}
				catch (RuntimeException e)
				{
					victims.clear();
				}
			}
			return new Past(hour, victims);
		}
	}
}