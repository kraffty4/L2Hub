// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Крик патилидера и ответ «+» (раздел 4.236): что считать ответом, кого берут и как часто можно кричать. О мире не знает, обвязка — {@link PhantomPackCall}.
 */
final class PhantomPackCallModel
{
	enum Answer
	{
		TAKE,
		/** Опыт в такой пати не пойдёт. */
		LEVEL,
		/** Такой певец, танцор, шаман или профет уже есть. */
		ROLE,
		FULL,
		/** Он уже в другой пати. */
		PARTY,
		/** Вражда или ссора. */
		ENEMY
	}

	/** Опыт в пати делится и при большей разнице, но пачка собрана в этих пределах. */
	static final int LEVEL_GAP = 5;
	/** Крик живёт столько: дальше пачка занята качем и на «+» не смотрит. */
	static final long LIFE = 240000;
	/** Никто не пришёл — ещё раз, и всё. */
	static final long AGAIN = 90000;
	/** Между криками разных пачек, если его прочтёт тот, кому он подходит, и если только посторонние. */
	static final long GAP = 180000;
	static final long GAP_FOR_OTHERS = 900000;
	/** Пачка скоро разойдётся: звать людей уже незачем. */
	static final long MIN_LEFT = 1200000;

	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
	/** «+», «+1», «плюс», «+ хил 45», «+ я бд»; слово после плюса — только роль, её узнаёт словарь ({@link PhantomPartyRoles#wants}). «+16 продам» и «плюс он ещё хамит» — не ответ. */
	private static final Pattern PLUS = Pattern.compile("^(?:\\+{1,3}1?|плюс(?:ую)?|plus|\\+me)(?:[\\s,]+(?:я|i'?m|i am))?(?:[\\s,]+(\\p{L}{2,14}))?(?:[\\s,]+\\d{1,2}(?:\\s*(?:лвл|ур|lvl|lv)\\S*)?)?[!.)\\s]*$", FLAGS);
	private static final Pattern TRADE = Pattern.compile("куплю|продам|скупаю|меняю|wts|wtb|сосок|шмот|адена", FLAGS);
	/** Шёпотом тому, кто кричал, хватает и слов. */
	private static final Pattern ASKS = Pattern.compile("^(?:(?:можно|возьми(?:те|шь)?|возьм[её]шь|прими(?:те|шь)?)(?: мне| меня)?(?: к вам| к тебе| с вами| с собой| в пати| в пт)*|(?:дай(?:те)?|кинь(?:те)?)(?: мне)? (?:пати|пт|инвайт|инв)|(?:я )?(?:хочу|пойду|иду|го)(?: к вам| с вами| в пати| пати)?|я с вами|инвайт|инв|пати|пт|(?:can i |let me )?(?:join|come)|take me|inv(?:ite)?(?: me)?|pt(?: me)?)(?:[ ,]+(?:плз|пож|pls|plz))?(?:[ ,]+я \\p{L}{2,12}(?: \\d{1,2})?)?[?!.) ]*$", FLAGS);

	/**
	 * Кто отозвался.
	 * @param seat место баффера: певец, танцор, шаман, профет; у остальных пусто
	 */
	record Guest(int level, String seat, boolean inParty, boolean enemy)
	{
	}

	/** @param seats места бафферов, которые в пачке уже заняты */
	record Pack(int level, Set<String> seats, int free)
	{
	}

	private PhantomPackCallModel()
	{
	}

	static Answer answer(Guest guest, Pack pack)
	{
		return guest.enemy() ? Answer.ENEMY : guest.inParty() ? Answer.PARTY : Math.abs(guest.level() - pack.level()) > LEVEL_GAP ? Answer.LEVEL : pack.free() <= 0 ? Answer.FULL : !guest.seat().isEmpty() && pack.seats().contains(guest.seat()) ? Answer.ROLE : Answer.TAKE;
	}

	/**
	 * Крик «+» на весь мир.
	 * @param role знает ли словарь такую роль
	 */
	static boolean plus(String text, Predicate<String> role)
	{
		final Matcher matcher = PLUS.matcher(text == null ? "" : text.strip());
		return matcher.matches() && ((matcher.group(1) == null) || role.test(matcher.group(1)));
	}

	/** То же шёпотом тому, кто кричал. */
	static boolean asks(String text, Predicate<String> role)
	{
		return plus(text, role) || ((text != null) && ASKS.matcher(text.strip()).matches() && !TRADE.matcher(text).find());
	}

	/**
	 * @param listeners живые в игре
	 * @param fits кто-то из них подошёл бы этой пачке
	 * @param since сколько прошло с прошлого крика любой пачки
	 * @param left сколько пачке ещё ходить вместе
	 */
	static boolean mayShout(int listeners, boolean fits, long since, long left)
	{
		return (listeners > 0) && (left >= MIN_LEFT) && (since >= (fits ? GAP : GAP_FOR_OTHERS));
	}
}
