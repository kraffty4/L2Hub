// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Locale;
import java.util.Set;

/**
 * L2Hub: совместный квест «Into the Flame» (Q618) без сервера (ключ {@code HunterQuestTogether}): где чей этап, кому к какому NPC и когда уступить добивание.
 * Этапы и предметы ведёт сам скрипт Mobius, здесь только решения пешки. Мир — в {@code PhantomQuestTogether}.
 */
final class PhantomQuestTogetherModel
{
	static final int QUEST = 618;
	static final String TITLE = "Into the Flame";
	static final int MIN_LEVEL = 60;
	static final int KLEIN = 31540;
	static final int HILDA = 31271;
	static final int ORE = 7265;
	static final int VACUALITE = 7266;
	static final int STONE = 7267;
	static final int ORE_NEEDED = 50;
	/** Бандерснатчи, куки и гренделы Garden of Beasts. */
	static final Set<Integer> MOBS = Set.of(21274, 21276, 21282, 21283, 21284, 21290, 21291, 21292);
	/** Друг пропал посреди квеста: столько пешка помнит уговор. */
	static final long KEEP = 3 * 86400000L;
	/** Один и тот же охотник идёт на квест не чаще. */
	static final long REST = 86400000L;
	/** Ниже этого здоровья моба, %, добивает тот, кому ещё нужна руда. */
	private static final int LAST_HIT = 35;

	private static final Set<String> YES = Set.of("да", "ага", "го", "давай", "погнали", "пошли", "можно", "ок", "окей", "хочу", "да давай", "ну давай", "го го", "yes", "y", "yep", "sure", "ok", "okay", "lets go", "go", "da", "davai");
	private static final Set<String> NO = Set.of("нет", "не", "неа", "не хочу", "не сейчас", "потом", "в другой раз", "no", "nope", "nah", "later", "not now", "net");

	/**
	 * Уговор пройти квест вместе.
	 * @param friend objectId живого игрока
	 * @param seen самый дальний этап, на котором его видели; {@value #FINISHED} — он уже всё сдал
	 * @param since когда договорились, мс
	 */
	record Deal(int friend, String name, int seen, long since)
	{
		Deal saw(int cond)
		{
			return new Deal(friend, name, cond, since);
		}

		String encode()
		{
			return friend + ";" + name + ";" + seen + ";" + since;
		}
	}

	static final int FINISHED = 5;

	private PhantomQuestTogetherModel()
	{
	}

	/** @return уговор из сохранения; пустая или кривая запись — {@code null} */
	static Deal decode(String saved)
	{
		final String[] fields = saved == null ? new String[0] : saved.split(";", -1);
		if (fields.length != 4)
		{
			return null;
		}
		try
		{
			final Deal deal = new Deal(Integer.parseInt(fields[0]), fields[1], Integer.parseInt(fields[2]), Long.parseLong(fields[3]));
			return (deal.friend > 0) && !deal.name.isEmpty() && (deal.seen >= 0) && (deal.seen <= FINISHED) ? deal : null;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	/**
	 * @param cond этап квеста: 0 — не взят
	 * @return к кому идти; 0 — собирать руду
	 */
	static int npc(int cond)
	{
		return switch (cond)
		{
			case 0, 4 -> KLEIN;
			case 1, 3 -> HILDA;
			default -> 0;
		};
	}

	/**
	 * Что видно про друга.
	 * @param cond его этап сейчас, 0 — квеста нет
	 * @return самый дальний его этап; {@link #FINISHED} — набрал всю руду и сдал, пусть и без нас; -1 — бросил квест на полпути
	 */
	static int progress(int seen, int cond)
	{
		if (cond > 0)
		{
			// Взял квест заново после сдачи — это уже другой поход.
			return seen == FINISHED ? FINISHED : cond;
		}
		return (seen == 0) || (seen == FINISHED) ? seen : seen >= 3 ? FINISHED : -1;
	}

	/** Друг этот разговор уже прошёл, а пешка нет: сбегать к NPC самой и вернуться. */
	static boolean behind(int mine, int friend)
	{
		return (npc(mine) != 0) && (friend > mine);
	}

	/**
	 * Скрипт не даёт руду никому, если добил тот, у кого её уже хватает. Поэтому закончивший сбор бережёт моба для другого.
	 * @param hp здоровье моба, %
	 */
	static boolean yields(int mine, int friend, int mob, double hp)
	{
		return (mine == 3) && (friend == 2) && MOBS.contains(mob) && (hp < LAST_HIT);
	}

	/**
	 * Этап квеста и предметы Mobius пишет в базу порознь: после аварии они могут разойтись, и тогда скрипт не пустит дальше.
	 * @return верный этап
	 */
	static int repair(int cond, long ore, long vacualite)
	{
		if ((cond < 2) || (cond > 4) || ((cond == 4) && (vacualite > 0)))
		{
			return cond;
		}
		return ore >= ORE_NEEDED ? 3 : 2;
	}

	static boolean expired(Deal deal, long now)
	{
		return (now < deal.since) || ((now - deal.since) > KEEP);
	}

	/** Перевели часы назад — старый поход не держит вечно. */
	static boolean rested(long last, long now)
	{
		return (last <= 0) || (now < last) || ((now - last) >= REST);
	}

	private static String clean(String text)
	{
		return text == null ? "" : text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("['’]", "").replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
	}

	/** Игрок зовёт пешку на этот квест. «Есть квест?» и «сделал квест» — ещё не зов. */
	static boolean asks(String text)
	{
		final String words = " " + clean(text) + " ";
		final boolean call = words.matches(".* (го|пошли|пойдем|давай|погнали|сходим|сходишь|поможешь|помоги|lets|let us|go|wanna|want to|come|help|join|do) .*");
		final boolean named = words.contains(" into the flame ") || words.contains(" в пламя ") || words.contains(" квест клейна ") || words.contains(" kleins quest ") || words.contains(" klein quest ");
		final boolean quest = words.matches(".* (квест|квестик|quest) .*");
		return call && !words.matches(".* (не|dont|not) .*") && (named || (quest && (words.strip().split(" ").length <= 6)));
	}

	/** @return согласие на приглашение пешки: {@code TRUE}, отказ: {@code FALSE}, о другом: {@code null} */
	static Boolean answer(String text)
	{
		final String words = clean(text);
		return YES.contains(words) ? Boolean.TRUE : NO.contains(words) ? Boolean.FALSE : null;
	}
}
