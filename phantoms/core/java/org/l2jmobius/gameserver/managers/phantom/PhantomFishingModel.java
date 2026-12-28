// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/**
 * L2Hub: вечер рыбака без сервера (ключ {@code HunterFishing}): кто рыбачит, что берёт с собой, чем тянет рыбу и как запоминает начатое.
 * Мир, предметы и сама рыбалка Mobius — в {@code PhantomFishing}.
 */
final class PhantomFishingModel
{
	/** Каждый двенадцатый охотник — рыбак. Выбор держится за именем. */
	static final int FISHER_PERCENT = 8;
	/** Между вечерами одного рыбака, мс настоящего времени. */
	static final long REST = 20 * 3600000L;
	/** До смены дня и ночи осталось меньше — сейчас не идёт, мин: дневная наживка ночью не клюёт, светящаяся — днём. */
	static final int MIN_PERIOD = 15;
	/** Ночь Mobius — до шести утра, минуты от полуночи. */
	private static final int DAWN = 360;
	/** Меньше стольких штук наживки вечер не начинают. */
	static final int MIN_LURES = 20;
	/** Пути навыка Mobius: Pumping и Reeling. */
	static final int PUMPING = 1313;
	static final int REELING = 1314;
	/** Рыбак ошибается с рывком, как живой, %. */
	static final int MISTAKE = 12;
	/** До какой ступени навыка удочка ещё вытягивает рыбу: сорта от NG до S. */
	private static final int[] SKILL_CAP =
	{
		12,
		20,
		27,
		27,
		27,
		27
	};

	/** Дела вечера по порядку. */
	enum Stage
	{
		/** Идёт к рыбаку и закупается. */
		SHOP,
		/** Идёт к воде. */
		SHORE,
		/** Удит. */
		FISH,
		/** Дерётся с тем, кого вытащил. */
		MONSTER,
		/** Несёт улов рыбаку. */
		SELL
	}

	/**
	 * Начатый вечер.
	 * @param npc рыбак-торговец
	 * @param weapon своё оружие (objectId), пока в руках удочка
	 * @param shield то, что было в левой руке, или 0
	 * @param until до какого времени удит, мс
	 */
	record Trip(Stage stage, int npc, int weapon, int shield, long started, long until, int caught, long spent, long earned)
	{
		Trip to(Stage next)
		{
			return new Trip(next, npc, weapon, shield, started, until, caught, spent, earned);
		}

		Trip armed(int hand, int off)
		{
			return new Trip(stage, npc, hand, off, started, until, caught, spent, earned);
		}

		Trip fishing(long end)
		{
			return new Trip(stage, npc, weapon, shield, started, end, caught, spent, earned);
		}

		Trip paid(long adena)
		{
			return new Trip(stage, npc, weapon, shield, started, until, caught, spent + adena, earned);
		}

		Trip fish()
		{
			return new Trip(stage, npc, weapon, shield, started, until, caught + 1, spent, earned);
		}

		Trip sold(long adena)
		{
			return new Trip(stage, npc, weapon, shield, started, until, caught, spent, earned + adena);
		}

		String encode()
		{
			return stage + ";" + npc + ";" + weapon + ";" + shield + ";" + started + ";" + until + ";" + caught + ";" + spent + ";" + earned;
		}
	}

	private PhantomFishingModel()
	{
	}

	/** @return вечер из сохранения; пустая или кривая запись — {@code null} */
	static Trip decode(String saved)
	{
		final String[] fields = saved == null ? new String[0] : saved.split(";", -1);
		if (fields.length != 9)
		{
			return null;
		}
		try
		{
			return new Trip(Stage.valueOf(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Long.parseLong(fields[4]), Long.parseLong(fields[5]), Integer.parseInt(fields[6]), Long.parseLong(fields[7]), Long.parseLong(fields[8]));
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
	}

	/** Рыбак ли он вообще. Безрассудным у воды скучно. */
	static boolean fisher(String name, boolean reckless)
	{
		return !reckless && (Math.floorMod((name.toLowerCase() + "/fishing").hashCode() * 31, 100) < FISHER_PERCENT);
	}

	/** Перевели часы назад — прошлый вечер не держит его вечно. */
	static boolean due(long last, long now)
	{
		return (last <= 0) || (now < last) || ((now - last) >= REST);
	}

	static boolean night(int gameMinutes)
	{
		return gameMinutes < DAWN;
	}

	/**
	 * @param gameMinutes время суток Mobius, минуты от полуночи; игровые сутки идут вшестеро быстрее настоящих
	 * @return сколько настоящих минут до рассвета или до ночи
	 */
	static int periodLeft(int gameMinutes)
	{
		return ((night(gameMinutes) ? DAWN : 1440) - gameMinutes) / 6;
	}

	/**
	 * Какую удочку взять: своя лучше, чем ничего, а новая — самая сильная по карману и по сорту.
	 * @param owned лучшая своя или -1
	 * @param grade до какого сорта он дорос
	 * @param prices цены удочек по сортам; 0 — не продаётся
	 * @param budget сколько готов отдать за вечер
	 * @return сорт удочки; -1 — не по карману
	 */
	static int rod(int owned, int grade, long[] prices, long budget)
	{
		if (owned >= 0)
		{
			return owned;
		}
		for (int i = Math.min(grade, prices.length - 1); i >= 0; i--)
		{
			if ((prices[i] > 0) && (prices[i] <= ((budget * 6) / 10)))
			{
				return i;
			}
		}
		return -1;
	}

	static int skillCap(int rod)
	{
		return SKILL_CAP[Math.max(0, Math.min(rod, SKILL_CAP.length - 1))];
	}

	/** Заброс, ожидание и борьба — около получаса на семьдесят забросов. */
	static int lures(int minutes)
	{
		return Math.max(MIN_LURES, (minutes * 23) / 10);
	}

	/** Рывок раз в две секунды, рыба сопротивляется не дольше тридцати. */
	static int shots(int lures)
	{
		return lures * 8;
	}

	/**
	 * Чем ответить рыбе. Живой видит её повадку на шкале, рыбак берёт её оттуда же и порой ошибается.
	 * @param mode 0 — рыба устала, 1 — упирается; меньше нуля — не разобрать
	 * @param deceptive рыба хитрит, и всё наоборот
	 * @param roll бросок 0–99
	 */
	static int pull(int mode, boolean deceptive, int roll)
	{
		if (mode < 0)
		{
			return roll < 60 ? PUMPING : REELING;
		}
		final boolean reel = ((mode == 1) != deceptive) != (roll < MISTAKE);
		return reel ? REELING : PUMPING;
	}

	/** Пора сматывать удочки: вышло время, наживка больше не клюёт, кончилась или некуда класть рыбу. */
	static String over(long now, long until, boolean night, boolean nightLure, long lures, boolean bagFull)
	{
		return now >= until ? "time is up" : night != nightLure ? "the lure is for another time of day" : lures <= 0 ? "no lures left" : bagFull ? "the bag is full" : null;
	}

	/**
	 * С чего продолжить после перезапуска сервера.
	 * @return этап; {@code null} — вечер забыть
	 */
	static Stage resume(Trip trip, long now, boolean fishInBag)
	{
		final boolean stale = (now < trip.started()) || ((now - trip.started()) > REST);
		if (stale)
		{
			return null;
		}
		return switch (trip.stage())
		{
			case SHOP -> Stage.SHOP;
			case SHORE, FISH, MONSTER -> now < trip.until() ? Stage.SHORE : fishInBag ? Stage.SELL : null;
			case SELL -> fishInBag ? Stage.SELL : null;
		};
	}
}
