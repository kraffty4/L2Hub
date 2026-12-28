// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * L2Hub: правила ссор и примирения ({@link PhantomQuarrels}, docs/PHANTOMS.md). Без сервера: проверяется отдельно.
 * Обида — конкретный поступок: кто, что, из-за чего, где и когда. На пару охотник — обидчик она одна, повтор её утяжеляет.
 * Время — секунды Unix.
 */
final class PhantomQuarrelModel
{
	/** Обид у охотника — не больше. */
	static final int LIMIT = 12;
	/** Старше — забылась. */
	static final long TERM = 1209600;
	/** Поступки ближе друг к другу — один случай: отжал моба и тут же послал. */
	static final long INCIDENT = 600;
	/** Снова обидел в этот срок — «опять». */
	static final long REPEAT = 604800;
	/** Сгоряча не мирятся: столько × вспыльчивость. */
	static final long FRESH = 300;
	/** Не поверил — за словами приходить не раньше; с каждым разом дольше. */
	static final long RETRY = 3600;
	static final long LATER = 1;
	/** С такого раза словам не верят. */
	static final int AGAIN = 3;

	/** Что сделал; код — как у {@code PhantomRelations.Kind}. */
	enum Deed
	{
		KILLED("killed", 3),
		SCAMMED("scammed", 3),
		LOOT("loot_fight", 2),
		ATTACKED("attacked", 1),
		CONTESTED("contested", 1),
		INSULTED("insulted", 1),
		PROMISE("promise_broken", 1);

		final String code;
		final int weight;

		Deed(String code, int weight)
		{
			this.code = code;
			this.weight = weight;
		}

		/** За такое словами не отделаться. */
		boolean heavy()
		{
			return weight >= 3;
		}

		static Deed of(String code)
		{
			for (Deed deed : values())
			{
				if (deed.code.equals(code))
				{
					return deed;
				}
			}
			return null;
		}
	}

	enum State
	{
		OPEN,
		/** Мириться приходили, отказал: почему — {@link Refusal}. */
		REFUSED,
		FORGIVEN
	}

	/** Как мирятся. */
	enum Way
	{
		WORDS,
		PAY,
		/** Попросил общий знакомый. */
		FRIEND,
		/** Спас или реснул. */
		DEED,
		/** Покачались с лутом по кругу. */
		TURN
	}

	enum Refusal
	{
		FRESH,
		HEAVY,
		AGAIN,
		/** Не поверил словам. */
		PROUD,
		LITTLE,
		/** Просит чужой. */
		STRANGER
	}

	/** Что спор о добыче значит для следующей пати. */
	enum Terms
	{
		NONE,
		/** Пойдёт, если лут по кругу, и уйдёт раньше. */
		TURN,
		/** Не зовёт и не идёт. */
		NO
	}

	/** О чём говорит обидчик или посредник. */
	enum Intent
	{
		SORRY,
		WHY,
		PRICE
	}

	/**
	 * @param offender обидчик (objectId)
	 * @param name его имя
	 * @param deed что сделал
	 * @param thing моб или вещь; может быть пустым
	 * @param place спот; может быть пустым
	 * @param at когда
	 * @param times который раз
	 * @param why почему в последний раз отказал
	 * @param way как в последний раз мирились
	 * @param retryAt раньше этого словам не поверит; у прощённой {@value #LATER} — обидчика не было, отношение поправить, когда войдёт
	 * @param tries сколько раз не поверил
	 * @param paid сколько уже возместили, адена
	 * @param price сколько просит
	 */
	record Grievance(int offender, String name, Deed deed, String thing, String place, long at, int times, State state, Refusal why, Way way, long retryAt, int tries, long paid, long price)
	{
		boolean open()
		{
			return state != State.FORGIVEN;
		}

		/** Сколько осталось возместить. */
		long rest()
		{
			return Math.max(0, price - paid);
		}

		Grievance about(String what, long cost)
		{
			return new Grievance(offender, name, deed, clean(what), place, at, times, state, why, way, retryAt, tries, paid, Math.max(price, cost));
		}

		Grievance withPaid(long value)
		{
			return new Grievance(offender, name, deed, thing, place, at, times, state, why, way, retryAt, tries, value > (Long.MAX_VALUE - paid) ? Long.MAX_VALUE : paid + value, price);
		}

		/** @param absent обидчика нет в мире: само отношение ещё не поправлено */
		Grievance forgiven(Way how, boolean absent)
		{
			return new Grievance(offender, name, deed, thing, place, at, times, State.FORGIVEN, null, how, absent ? LATER : 0, tries, paid, price);
		}

		boolean later()
		{
			return !open() && (retryAt == LATER);
		}

		/** Отказ помнится вместе с причиной; за словами повторно приходить рано только если не поверил. */
		Grievance refused(Refusal reason, Way how, long now)
		{
			final boolean again = (reason == Refusal.PROUD) && (now >= retryAt);
			// Чужой просит — ответа самому обидчику это не меняет.
			final boolean keep = (reason == Refusal.STRANGER) && (why != null);
			// Другу отказал — пауза общая: слова и мелочь в обмене её не снимают ({@link #decide}).
			final boolean pause = (way == Way.FRIEND) && (now < retryAt);
			return new Grievance(offender, name, deed, thing, place, at, times, State.REFUSED, keep ? why : reason, keep || pause ? way : how, again ? now + (RETRY * (tries + 1)) : retryAt, again ? tries + 1 : tries, paid, price);
		}
	}

	private PhantomQuarrelModel()
	{
	}

	// ---------- Обида ----------

	/**
	 * Новый поступок поверх прежней обиды на того же.
	 * @param old прежняя обида или {@code null}
	 * @param price сколько стоит возмещение этого поступка в первый раз
	 */
	static Grievance add(Grievance old, int offender, String name, Deed deed, String place, long now, long price)
	{
		if ((old == null) || stale(old, now))
		{
			return new Grievance(offender, name, deed, "", clean(place), now, 1, State.OPEN, null, null, 0, 0, 0, price);
		}
		final boolean incident = old.open() && ((now - old.at) <= INCIDENT);
		if (incident && (old.deed.weight >= deed.weight))
		{
			return old;
		}
		// Давно — счёт заново, но открытая обида и внесённое по ней остаются.
		final int times = incident ? old.times : (now - old.at) > REPEAT ? 1 : old.times + 1;
		// Старая тяжёлая обида не меняется на мелочь, но мелочь в счёт идёт.
		if (old.open() && (old.deed.weight > deed.weight))
		{
			return new Grievance(offender, name, old.deed, old.thing, old.place, old.at, times, old.state, old.why, old.way, old.retryAt, old.tries, old.paid, old.price);
		}
		// Внесённое не больше прежней цены: с ней остаток не станет нулём сам собой.
		final long cost = Math.max((price * Math.min(4, times + 1)) / 2, old.open() && (old.paid > 0) ? old.price : 0);
		return new Grievance(offender, name, deed, "", clean(place), now, times, State.OPEN, null, null, 0, 0, old.open() ? old.paid : 0, cost);
	}

	/**
	 * @param level уровень обиженного
	 * @param item цена вещи из-за которой спор, или 0
	 * @return сколько адены загладит поступок
	 */
	static long price(Deed deed, int level, long item)
	{
		final long base = Math.max(500, level * level * 50L) * (deed.heavy() ? 3 : 1);
		final long price = deed == Deed.LOOT ? Math.max(base, Math.min(item / 2, base * 10)) : base;
		// Круглая сумма: две значащие цифры.
		long unit = 1;
		while ((price / unit) >= 100)
		{
			unit *= 10;
		}
		return (price / unit) * unit;
	}

	static boolean stale(Grievance g, long now)
	{
		return (now - g.at) > TERM;
	}

	/**
	 * Спор о добыче и следующая пати: четверть срока не зовёт вовсе, остаток — только с лутом по кругу. С третьего раза — не зовёт весь срок.
	 * @param hours сколько часов спор помнится при сборе
	 */
	static Terms terms(Grievance g, long now, int hours)
	{
		if ((g == null) || !g.open() || (g.deed != Deed.LOOT))
		{
			return Terms.NONE;
		}
		final long age = now - g.at;
		final long whole = hours * 3600L;
		if (age >= whole)
		{
			return Terms.NONE;
		}
		return (age < (whole / 4)) || (g.times >= AGAIN) ? Terms.NO : Terms.TURN;
	}

	// ---------- Примирение ----------

	/**
	 * Мириться пришли: простит или нет.
	 * @param way как мирятся: {@link Way#WORDS}, {@link Way#PAY} или {@link Way#FRIEND}
	 * @param temper вспыльчивость охотника, 1 — обычная
	 * @param close посредник — его друг или соклановец
	 * @param value сколько принесли сейчас, адена
	 * @param roll бросок 0–99
	 * @return почему нет; {@code null} — мир
	 */
	static Refusal decide(Grievance g, Way way, double temper, boolean close, long value, long now, int roll)
	{
		if (way == Way.PAY)
		{
			return value >= g.rest() ? null : Refusal.LITTLE;
		}
		if ((way == Way.FRIEND) && !close)
		{
			return Refusal.STRANGER;
		}
		if ((now - g.at) < (long) (FRESH * temper))
		{
			return Refusal.FRESH;
		}
		if (way == Way.WORDS)
		{
			if (g.deed.heavy())
			{
				return Refusal.HEAVY;
			}
			if (g.times >= AGAIN)
			{
				return Refusal.AGAIN;
			}
		}
		// Отказал обидчику — друга всё равно выслушает; отказал другу — ждать обоим.
		if ((now < g.retryAt) && ((way == Way.WORDS) || (g.way == Way.FRIEND)))
		{
			return Refusal.PROUD;
		}
		final double chance = ((way == Way.FRIEND ? (g.deed.heavy() ? 55 : 90) : 80) / Math.max(0.3, temper)) - (15 * (g.times - 1)) - (10 * g.tries);
		return roll < Math.max(10, Math.min(95, chance)) ? null : Refusal.PROUD;
	}

	// ---------- Слова ----------

	private static final int FLAGS = Pattern.UNICODE_CHARACTER_CLASS;
	private static final Pattern NOT_SORRY = Pattern.compile("\\bне (буду |собираюсь |стану |думаю |подумаю |хочу )?(извин|прошу прощен|просить прощен|мирит)|\\bизвинись|\\bизвинитесь|\\bизвиняться не|\\bпроси прощен|\\b(not|never|wont|dont|aint)( \\w+){0,2} (sorry|apolog\\w*)|\\bsay sorry|\\bapologi[sz]e to me", FLAGS);
	private static final Pattern SORRY = Pattern.compile("\\bизвин(и|ите|яюсь|яй|яйте|ения|ениями)\\b|\\b(прости|простите|сорян\\w*|сор+и|каюсь)\\b|\\bпрошу прощен|\\bвиноват\\w*\\b|\\bмоя вина\\b|\\bнеправ\\w?\\b|\\b(давай|давайте|го|будем) мир\\w*|\\bпомиримся\\b|^(ну |все |ладно )*мир$|\\bsorry\\b|\\bmy (bad|fault)\\b|\\b(i|we) apologi[sz]e|\\bapologies\\b|\\bforgive me\\b|\\bmake peace\\b|\\btruce\\b", FLAGS);
	private static final Pattern WHY = Pattern.compile("(за что|почему|зачем|чего|\\bче\\b|\\bчто\\b|с чего|из за чего).*(обид|обиж|ду[её][шт]|зли[шт]|\\bзол\\b|\\bзла[яй]|злой|враг|враж|ссор|поруг|не поделил|против меня|не зове[шт]|не иде[шт]|случилось)|что я (тебе |вам )?(такого |не так )?(сделал|натворил)|\\bwhy\\b.*(mad|angry|upset|hate|grudge|enem|quarrel|fight|beef)|what did i do|what happened|whats (your problem|the beef)|what is (your problem|the beef)", FLAGS);
	private static final Pattern PRICE = Pattern.compile("(сколько|чем|как|что)\\b.*(\\bя (\\w+ )?долж|\\bвозмест|\\bзагла|искуп|компенс)|\\b(возмещу|возместить|компенс\\w*)\\b|(how much|how|what).*(\\bowe\\b|make it up|make it right)|\\b(ill|let me|i will|can i) (pay|compensate|make it up)|\\bcompensat\\w*", FLAGS);
	private static final Pattern PLEA = Pattern.compile("\\b(по)?мири|\\bмир с\\b|\\bпрост(и|ить|ите|ишь)\\b|\\bне (злись|обижайся|дуйся|хотел\\w*)|\\bзабуд(ь|ьте)\\b|\\bзабей\\b|\\bостынь|\\bдай\\w* .*шанс|\\bручаюсь|\\bизвини(сь|ись|те|тесь)?\\b|\\bпроси\\w* прощен|\\bmake (up|peace)\\b|\\bpeace with\\b|\\bforgive\\b|\\blet it go\\b|\\bchance\\b|\\bvouch\\b|\\bapologi[sz]e\\b|\\bdidnt mean\\b", FLAGS);

	/**
	 * @param text реплика без знаков, строчными ({@code PhantomOrders.normalize})
	 * @return о чём она, если говорит сам обидчик; {@code null} — не об этом
	 */
	static Intent intent(String text)
	{
		final String clean = text.replace("’", "").replace("i ll", "ill").replace("didn t", "didnt").replace("won t", "wont").replace("don t", "dont").replace("what s", "whats");
		if (WHY.matcher(clean).find())
		{
			return Intent.WHY;
		}
		if (PRICE.matcher(clean).find())
		{
			return Intent.PRICE;
		}
		return SORRY.matcher(clean).find() && !NOT_SORRY.matcher(clean).find() ? Intent.SORRY : null;
	}

	/** Просит помириться с кем-то третьим; назван ли он — {@link #names}. */
	static boolean plea(String text)
	{
		return PLEA.matcher(text.replace("didn t", "didnt")).find();
	}

	/**
	 * @param text реплика без знаков, строчными
	 * @param name имя без знаков, строчными
	 * @return назван ли; у имени от четырёх букв окончание может быть другим («прости Rainа»)
	 */
	static boolean names(String text, String name)
	{
		if (name.isEmpty())
		{
			return false;
		}
		for (String word : text.split(" "))
		{
			if (word.equals(name) || ((name.length() >= 4) && word.startsWith(name) && (word.length() <= (name.length() + 2))))
			{
				return true;
			}
		}
		return (name.indexOf(' ') > 0) && (" " + text + " ").contains(" " + name + " ");
	}

	/** Как рассказывает обиженный: {@code %1$s} — «ты» или имя, {@code %2$s} — окончание, {@code %3$s} — моб или вещь. */
	static String victimLine(Deed deed)
	{
		return switch (deed)
		{
			case KILLED -> "%1$s меня убил%2$s";
			case SCAMMED -> "%1$s кинул%2$s меня в обмене";
			case LOOT -> "%1$s забрал%2$s %3$s, а вещь была нужна мне";
			case ATTACKED -> "%1$s на меня напал%2$s";
			case CONTESTED -> "%1$s отжал%2$s у меня моба %3$s";
			case INSULTED -> "%1$s меня послал%2$s";
			case PROMISE -> "%1$s обещал%2$s позвать в пати и не позвал%2$s";
		};
	}

	/** Как то же самое рассказывает обидчик: {@code %3$s} — моб или вещь. */
	static String offenderLine(Deed deed)
	{
		return switch (deed)
		{
			case KILLED -> "это была честная драка, кто слабее, тот и лежит";
			case SCAMMED -> "в окне обмена всё было видно, надо было смотреть";
			case LOOT -> "%3$s игра сама отдала мне, я тут при чём?";
			case ATTACKED -> "мне показалось, что лезут на меня";
			case CONTESTED -> "моб %3$s был ничей, на нём не написано";
			case INSULTED -> "нечего было лезть с предъявами";
			case PROMISE -> "дела были, не до пати";
		};
	}

	// ---------- Хранение ----------

	/** Без разделителей записи и не длиннее 60 знаков. */
	static String clean(String text)
	{
		if (text == null)
		{
			return "";
		}
		final String clean = text.replaceAll("[|;\\r\\n\\t]", " ").strip();
		return clean.length() > 60 ? clean.substring(0, 60) : clean;
	}

	static String encode(Map<Integer, Grievance> all)
	{
		final StringBuilder sb = new StringBuilder();
		for (Grievance g : all.values())
		{
			sb.append(sb.length() > 0 ? ";" : "").append(g.offender).append('|').append(clean(g.name)).append('|').append(g.deed.code).append('|').append(g.thing).append('|').append(g.place).append('|').append(g.at).append('|').append(g.times).append('|').append(g.state.name());
			sb.append('|').append(g.why == null ? "" : g.why.name()).append('|').append(g.way == null ? "" : g.way.name()).append('|').append(g.retryAt).append('|').append(g.tries).append('|').append(g.paid).append('|').append(g.price);
		}
		return sb.toString();
	}

	/** Кривая запись пропускается, остальные читаются; поля, дописанные позже, старой версии не мешают. */
	static Map<Integer, Grievance> decode(String stored)
	{
		final Map<Integer, Grievance> all = new LinkedHashMap<>();
		if ((stored == null) || stored.isEmpty())
		{
			return all;
		}
		for (String row : stored.split(";"))
		{
			final String[] p = row.split("\\|", -1);
			final Deed deed = p.length < 14 ? null : Deed.of(p[2]);
			if (deed == null)
			{
				continue;
			}
			try
			{
				final int offender = Integer.parseInt(p[0]);
				final Grievance g = new Grievance(offender, p[1], deed, p[3], p[4], Long.parseLong(p[5]), Math.max(1, Integer.parseInt(p[6])), State.valueOf(p[7]), p[8].isEmpty() ? null : Refusal.valueOf(p[8]), p[9].isEmpty() ? null : Way.valueOf(p[9]), Long.parseLong(p[10]), Math.max(0, Integer.parseInt(p[11])), Math.max(0, Long.parseLong(p[12])), Math.max(0, Long.parseLong(p[13])));
				if (offender > 0)
				{
					all.put(offender, g);
				}
			}
			catch (IllegalArgumentException e)
			{
				// кривая запись — пропуск
			}
		}
		return all;
	}

	/** Больше {@value #LIMIT} — сначала забываются прощённые, потом самые старые. */
	static void trim(Map<Integer, Grievance> all)
	{
		while (all.size() > LIMIT)
		{
			Grievance weakest = null;
			for (Grievance g : all.values())
			{
				if ((weakest == null) || (weakest.open() && !g.open()) || ((weakest.open() == g.open()) && (g.at < weakest.at)))
				{
					weakest = g;
				}
			}
			all.remove(weakest.offender);
		}
	}
}
