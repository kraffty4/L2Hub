// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Пачка идёт в город вместе (docs/PHANTOMS.md, раздел 4.242): когда пора, что ответил живой, сколько ждать остальных. Мира не знает.
 */
final class PhantomPackTownModel
{
	/** Столько ждут ответа живого. */
	static final long ANSWER = 45000;
	/** Отказал или промолчал — снова спросят через столько. */
	static final long AGAIN = 300000;
	/** Первый готовый ждёт остальных у гейткипера не дольше. */
	static final long WAIT = 300000;
	/** Не готов никто: где-то застряли все. */
	static final long LIMIT = 600000;
	/** После похода в город новый — не раньше, что бы ни кончилось. */
	static final long REST = 300000;
	/** Собрались уходить, а пати всё бьют: новых мобов не берут столько, потом дерутся дальше. */
	static final long HOLD = 60000;

	enum Step
	{
		STAY,
		/** Спросить живых. */
		ASK,
		GO
	}

	enum Word
	{
		YES,
		/** «Го в город»: согласие, даже если сперва отказал. */
		TOWN,
		NO,
		NONE
	}

	/** Разговор ведущей пешки с живыми о городе. */
	static final class Talk
	{
		long askedAt;
		int asked;
		/** Кто слышал вопрос: пришёл новый — спрашивают заново. */
		final Set<Integer> heard = new HashSet<>();
		/** Кто что ответил. */
		final Map<Integer, Boolean> answers = new HashMap<>();
		long agreedAt;
		long leaveAt;
	}

	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
	private static final String END = "[\\s.!)…]*$";
	private static final Pattern TOWN = Pattern.compile("^(?:да |ага |ок |ладно |ну |давай(?:те)? |го |пошли |погнали |поехали |идем |заскочим |yes |ok |let'?s |go |lets go |davai |poshli |pognali )+(?:в город|to town|v gorod)" + END, FLAGS);
	private static final Pattern YES = Pattern.compile("^(?:да|ага|угу|ну да|ну давай|давай(?:те)?|го|ок|окей|ладно|хорошо|конечно|можно|пошли|погнали|поехали|идем|заскочим|\\+|yes|yep|yeah|y|ok|okay|sure|go|lets go|let's go|da|aga|davai|poshli|pognali)" + END, FLAGS);
	private static final Pattern NO = Pattern.compile("^(?:не|нет|неа|не надо|не,? потом|не сейчас|не хочу|потом|позже|попозже|рано|рано еще|подожди|терпи|потерпи|-|no|nope|nah|n|later|not now|wait|ne|net|nea|potom)" + END, FLAGS);

	private PhantomPackTownModel()
	{
	}

	static Word word(String text)
	{
		final String line = text == null ? "" : text.toLowerCase().replace('ё', 'е').replaceAll("[,;\\s]+", " ").trim();
		return TOWN.matcher(line).matches() ? Word.TOWN : YES.matcher(line).matches() ? Word.YES : NO.matcher(line).matches() ? Word.NO : Word.NONE;
	}

	/**
	 * Из-за кого идут: ведущему хватит своего повода, остальным нужно двое.
	 * @return повод или {@code null}
	 */
	static String reason(String own, List<String> others)
	{
		return own != null ? own : others.size() >= 2 ? others.get(0) : null;
	}

	/**
	 * @param need повод есть
	 * @param field живые, которые сейчас не в городе: без их согласия не уходят
	 */
	static Step step(Talk talk, boolean need, Set<Integer> field, long now)
	{
		if (!need)
		{
			talk.askedAt = 0;
			talk.asked = 0;
			talk.heard.clear();
			talk.answers.clear();
			return Step.STAY;
		}
		if (field.isEmpty())
		{
			return Step.GO;
		}
		talk.answers.keySet().retainAll(field);
		if ((talk.askedAt != 0) && talk.heard.containsAll(field))
		{
			if (agreed(talk, field, now))
			{
				return Step.GO;
			}
			if ((now - talk.askedAt) < AGAIN)
			{
				return Step.STAY;
			}
		}
		else
		{
			talk.asked = 0;
		}
		talk.askedAt = now;
		talk.asked++;
		talk.heard.addAll(field);
		talk.answers.clear();
		return Step.ASK;
	}

	/** Против никого, и ответили все. Кто промолчал, того ждали {@link #ANSWER}: останется на споте — пачка вернётся к нему. Старое согласие не считается. */
	static boolean agreed(Talk talk, Set<Integer> field, long now)
	{
		return talk.answers.containsValue(true) && !talk.answers.containsValue(false) && ((now - talk.agreedAt) < AGAIN) && (talk.answers.keySet().containsAll(field) || ((now - talk.askedAt) >= ANSWER));
	}

	/**
	 * Живой ответил: каждый за себя.
	 * @return это был ответ на вопрос о городе
	 */
	static boolean answer(Talk talk, int speaker, Word word, long now)
	{
		// Согласились, но ещё отбиваются: передумать можно, пока не ушли.
		final boolean open = ((now - talk.askedAt) < ANSWER) || (word == Word.TOWN) || ((word == Word.NO) && talk.answers.containsValue(true));
		if ((talk.askedAt == 0) || (word == Word.NONE) || !open)
		{
			return false;
		}
		talk.answers.put(speaker, word != Word.NO);
		if (word != Word.NO)
		{
			talk.agreedAt = now;
		}
		return true;
	}

	/** Повод есть и все согласны: новых мобов не берут, пока пати не отобьётся. Не отбилась за {@link #HOLD} — столько же дерётся как обычно. */
	static boolean holdsFire(Talk talk, long now)
	{
		return (talk.leaveAt != 0) && (((now - talk.leaveAt) % (2 * HOLD)) < HOLD);
	}

	/**
	 * Пора назад.
	 * @param waited скольких ещё ждут
	 * @param ready когда пришёл первый готовый, 0 — никто
	 */
	static boolean leaves(int waited, long ready, long start, long now)
	{
		return (waited == 0) || ((ready != 0) && ((now - ready) >= WAIT)) || ((now - start) >= LIMIT);
	}
}
