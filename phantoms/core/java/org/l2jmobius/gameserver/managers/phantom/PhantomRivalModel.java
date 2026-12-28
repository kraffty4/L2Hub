// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L2Hub: правила соперничества ({@link PhantomRivals}, docs/PHANTOMS.md). Без сервера: проверяется отдельно.
 * Одна запись на пару, стороны — по меньшему и большему objectId. Время — секунды по часам пары: у двух охотников это время мира, у пары с живым — настоящее.
 */
final class PhantomRivalModel
{
	/** Ровесники: уровни не дальше. */
	static final int PEER = 2;
	/** Разошлись дальше — соперничать не о чем. */
	static final int APART = 5;
	/** Встречи ближе друг к другу — одна встреча. */
	static final long MEET_GAP = 3600;
	/** Не виделись дольше — гаснет. */
	static final long LOST = 1209600;
	/** Уважение: столько побед на двоих, из них не за уровни — {@value #RESPECT_FIGHTS}, и столько времени соперничества. */
	static final int RESPECT_WINS = 6;
	static final int RESPECT_FIGHTS = 3;
	static final long RESPECT_AGE = 86400;
	/** Проигрывает с таким отрывом — это уже не соперники на равных. */
	static final int RESPECT_GAP = 4;
	/** Кончилось — столько пара снова соперниками не станет, и столько хранится итог. */
	static final long REST = 2592000;
	/** Знакомых лиц у охотника — не больше. */
	static final int FACES = 6;

	enum Stage
	{
		RIVAL,
		RESPECT,
		ENEMY,
		FADED
	}

	/** В чём счёт. */
	enum Contest
	{
		DUEL,
		PVP,
		RAID,
		/** Кто первым взял следующий уровень. */
		LEVEL
	}

	/** Как охотник видит счёт. */
	enum Mood
	{
		LEADS,
		TRAILS,
		EVEN
	}

	/**
	 * @param since с какого времени соперники
	 * @param met последняя встреча
	 * @param meets сколько было встреч
	 * @param top самый большой уровень, за который счёт уже решён
	 * @param score по два числа на каждый {@link Contest}: победы младшего id, победы старшего
	 */
	record Rivalry(int low, int high, String lowName, String highName, Stage stage, long since, long met, int meets, int top, List<Integer> score)
	{
		boolean active()
		{
			return stage == Stage.RIVAL;
		}

		int other(int id)
		{
			return id == low ? high : low;
		}

		String otherName(int id)
		{
			return id == low ? highName : lowName;
		}

		int wins(int id, Contest contest)
		{
			return score.get((contest.ordinal() * 2) + (id == low ? 0 : 1));
		}

		int wins(int id)
		{
			int sum = 0;
			for (Contest contest : Contest.values())
			{
				sum += wins(id, contest);
			}
			return sum;
		}

		Rivalry won(int id, Contest contest)
		{
			final List<Integer> next = new ArrayList<>(score);
			final int index = (contest.ordinal() * 2) + (id == low ? 0 : 1);
			next.set(index, next.get(index) + 1);
			return new Rivalry(low, high, lowName, highName, stage, since, met, meets, top, List.copyOf(next));
		}

		/** Встретились: в счёт — раз в {@value PhantomRivalModel#MEET_GAP} с. */
		Rivalry seen(long now)
		{
			return (now - met) < MEET_GAP ? this : new Rivalry(low, high, lowName, highName, stage, since, now, meets + 1, top, score);
		}

		Rivalry stage(Stage value, long now)
		{
			return new Rivalry(low, high, lowName, highName, value, since, now, meets, top, score);
		}

		private Rivalry top(int value)
		{
			return new Rivalry(low, high, lowName, highName, stage, since, met, meets, value, score);
		}
	}

	private PhantomRivalModel()
	{
	}

	static Rivalry start(int one, String oneName, int two, String twoName, int meets, int top, long now)
	{
		final boolean ordered = one < two;
		return new Rivalry(ordered ? one : two, ordered ? two : one, ordered ? oneName : twoName, ordered ? twoName : oneName, Stage.RIVAL, now, now, meets, top, List.of(0, 0, 0, 0, 0, 0, 0, 0));
	}

	/** Кто первым взял уровень, которого не было у обоих, — тому очко; взяли разом — никому. */
	static Rivalry levels(Rivalry r, int lowLevel, int highLevel)
	{
		final int best = Math.max(lowLevel, highLevel);
		if (best <= r.top)
		{
			return r;
		}
		final Rivalry next = r.top(best);
		return lowLevel == highLevel ? next : next.won(lowLevel > highLevel ? r.low : r.high, Contest.LEVEL);
	}

	/**
	 * @param gap разница уровней сейчас
	 * @param enemy один другому враг
	 * @param mates соклановцы
	 * @return во что соперничество перешло; {@link Stage#RIVAL} — продолжается
	 */
	static Stage next(Rivalry r, long now, int gap, boolean enemy, boolean mates)
	{
		if (enemy)
		{
			return Stage.ENEMY;
		}
		if ((gap > APART) || mates || lost(r, now))
		{
			return Stage.FADED;
		}
		final int low = r.wins(r.low);
		final int high = r.wins(r.high);
		final int fights = (low + high) - r.wins(r.low, Contest.LEVEL) - r.wins(r.high, Contest.LEVEL);
		return ((low + high) >= RESPECT_WINS) && (fights >= RESPECT_FIGHTS) && (Math.abs(low - high) <= RESPECT_GAP) && ((now - r.since) >= RESPECT_AGE) ? Stage.RESPECT : Stage.RIVAL;
	}

	static boolean lost(Rivalry r, long now)
	{
		return (now - r.met) > LOST;
	}

	/** Счёт равный — судят по уровню. */
	static Mood mood(Rivalry r, int id, int level, int otherLevel)
	{
		final int diff = r.wins(id) - r.wins(r.other(id));
		final int by = diff != 0 ? diff : level - otherLevel;
		return by > 0 ? Mood.LEADS : by < 0 ? Mood.TRAILS : Mood.EVEN;
	}

	/** Счёт от лица {@code id}: «3:2». */
	static String score(Rivalry r, int id)
	{
		return r.wins(id) + ":" + r.wins(r.other(id));
	}

	static String encode(Rivalry r)
	{
		final StringBuilder sb = new StringBuilder();
		sb.append(r.low).append('|').append(r.high).append('|').append(r.lowName).append('|').append(r.highName).append('|').append(r.stage.name()).append('|').append(r.since).append('|').append(r.met).append('|').append(r.meets).append('|').append(r.top).append('|');
		for (int i = 0; i < r.score.size(); i++)
		{
			sb.append(i > 0 ? "," : "").append(r.score.get(i));
		}
		return sb.toString();
	}

	/** @return запись или {@code null} — кривая */
	static Rivalry decode(String stored)
	{
		final String[] p = stored == null ? new String[0] : stored.split("\\|", -1);
		if ((p.length < 10) || p[2].isEmpty() || p[3].isEmpty())
		{
			return null;
		}
		try
		{
			final int low = Integer.parseInt(p[0]);
			final int high = Integer.parseInt(p[1]);
			// Счёт прежней версии короче — недостающее нули.
			final List<Integer> score = new ArrayList<>();
			for (String value : p[9].split(","))
			{
				score.add(Math.max(0, Integer.parseInt(value)));
			}
			while (score.size() < (Contest.values().length * 2))
			{
				score.add(0);
			}
			return (low <= 0) || (high <= low) ? null : new Rivalry(low, high, p[2], p[3], Stage.valueOf(p[4]), Long.parseLong(p[5]), Long.parseLong(p[6]), Integer.parseInt(p[7]), Integer.parseInt(p[8]), List.copyOf(score));
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
	}

	// ---------- Знакомые лица: ещё не соперники ----------

	/**
	 * Ещё одна встреча.
	 * @param faces чужой objectId → {сколько встреч, последняя, 1 — живой}; меняется на месте
	 * @param living встретил живого
	 * @param real настоящее время: по нему — пары с живыми
	 * @param world время мира: по нему — пары охотников
	 * @param contest столкнулись в деле: паузы между встречами не ждать
	 * @return сколько встреч стало; 0 — эта не в счёт
	 */
	static int face(Map<Integer, long[]> faces, int other, boolean living, long real, long world, boolean contest)
	{
		final long now = living ? real : world;
		final long[] face = faces.get(other);
		if (face == null)
		{
			// Каждый — по часам своей пары: сравнивать время живого и охотника нельзя.
			faces.values().removeIf(seen -> ((seen[2] != 0 ? real : world) - seen[1]) > LOST);
			while (faces.size() >= FACES)
			{
				// Уходит тот, кого видел реже; поровну — давний; живой — последним.
				Map.Entry<Integer, long[]> least = null;
				for (Map.Entry<Integer, long[]> entry : faces.entrySet())
				{
					final long[] a = entry.getValue();
					final long[] b = least == null ? null : least.getValue();
					if ((b == null) || (a[2] < b[2]) || ((a[2] == b[2]) && (a[0] < b[0])))
					{
						least = entry;
					}
				}
				faces.remove(least.getKey());
			}
			faces.put(other, new long[]
			{
				1,
				now,
				living ? 1 : 0
			});
			return 1;
		}
		if (!contest && ((now - face[1]) < MEET_GAP))
		{
			return 0;
		}
		// Давно не виделись — знакомятся заново.
		face[0] = (now - face[1]) > LOST ? 1 : face[0] + 1;
		face[1] = now;
		// Порядок карты — порядок встреч.
		faces.remove(other);
		faces.put(other, face);
		return (int) face[0];
	}

	static String encodeFaces(Map<Integer, long[]> faces)
	{
		final StringBuilder sb = new StringBuilder();
		for (Map.Entry<Integer, long[]> entry : faces.entrySet())
		{
			sb.append(sb.length() > 0 ? ";" : "").append(entry.getKey()).append(':').append(entry.getValue()[0]).append(':').append(entry.getValue()[1]).append(entry.getValue()[2] != 0 ? ":1" : "");
		}
		return sb.toString();
	}

	static Map<Integer, long[]> decodeFaces(String stored)
	{
		final Map<Integer, long[]> faces = new LinkedHashMap<>();
		for (String row : (stored == null ? "" : stored).split(";"))
		{
			final String[] p = row.split(":");
			if (p.length < 3)
			{
				continue;
			}
			try
			{
				faces.put(Integer.parseInt(p[0]), new long[]
				{
					Math.max(1, Long.parseLong(p[1])),
					Long.parseLong(p[2]),
					(p.length > 3) && p[3].equals("1") ? 1 : 0
				});
			}
			catch (NumberFormatException e)
			{
				// кривая запись — пропуск
			}
		}
		return faces;
	}
}
