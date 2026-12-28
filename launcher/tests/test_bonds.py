# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Живые отношения (docs/PHANTOMS.md, §4.229): встреча в назначенный час, уговор словами, друзья вступаются. Настоящие модели, без сервера."""
import json
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

from l2hub import brain, worlds

try:
    from .test_hunter_market_chat import method, run_java, source
    from .test_new_year import java_command
except ImportError:
    from test_hunter_market_chat import method, run_java, source
    from test_new_year import java_command

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"

# Одна таблица на весь разбор: сцена | фраза | что решит | час (у опоздания — сколько минут ждать сверх срока, «?» — часа ещё нет).
# Сейчас среда, 23 декабря, 14:00. Сомнительное — «мозги»: лучше разговор, чем чужая встреча или сорванная своя.
# Сцены: «свежая» и «шёпот» — встречи нет; «час?» — пешка спросила о завтрашнем часе, «где?» — о месте на завтра 20:00;
# «уговор» — только что договорились на пятницу 20:00, «пятница» и «пятница шёпотом» — давно; «скоро» — шёпотом, встреча в 14:05, «скоро пати» — в одной пати;
# «уговор сегодня» — только что сказали «сегодня в восемь»; «вечер» — шёпотом, встреча сегодня в 20:00; «поздно» — не дождётся и спросила другое время, встреча в 14:05.
TABLE = """
# приказы и дела: ни в одном разговоре не о встрече
свежая | давайте бейте в одну цель | мозги
свежая | го качаться на час | мозги
свежая | давай на 2 часа | мозги
свежая | давай на 5 часов в каты | мозги
свежая | го на 3 этаж | мозги
свежая | давай в 3 руки | мозги
свежая | давай в два лица | мозги
свежая | го в два захода | мозги
свежая | давай в одну калитку | мозги
свежая | давай в один голос | мозги
свежая | бьём в один и тот же таргет, давай | мозги
свежая | встретимся в двух шагах от гк | назначает | ?
свежая | го на 80 лвл | мозги
свежая | давай 20 минут покачаемся | мозги
свежая | go kill it in 5 seconds | мозги
свежая | let's take 2 rooms | мозги
свежая | передвинься на 9 часов | мозги
свежая | жди меня через 5 минут | мозги
свежая | жди меня тут | мозги
свежая | сходи со мной в каты | мозги
час? | стой | мозги
час? | хил меня | мозги
час? | бафни | мозги
час? | за мной | мозги
час? | го ко мне в 3 руки | мозги
час? | давай ко мне на 2 часа | мозги
час? | кач тут на 2 часа | мозги
час? | я поведу | мозги
час? | дай лидера | мозги
час? | танцы магам | мозги
час? | attack my target | мозги
где? | бей | мозги
где? | проведи тут | мозги
где? | погнали качаться на час | мозги
уговор | погнали тут | мозги
уговор | хватит на сегодня | мозги
уговор | отбой | мозги
скоро пати | подожди меня | мозги
# просто слова
свежая | привет | мозги
свежая | увидимся! | мозги
свежая | nice to meet you | мозги
свежая | brb, meeting | мозги
свежая | sorry, i have a meeting | мозги
свежая | see you | мозги
свежая | если встречу его, убью | мозги
свежая | я завтра в 8 работаю | мозги
свежая | в восемь буду | мозги
свежая | продам меч за 8к | мозги
свежая | во сколько встречаемся? | мозги
свежая | не встретимся больше | мозги
свежая | давай сходим ещё | мозги
уговор | у меня завтра в 9 начинается работа | мозги
пятница | давай, где моб | мозги
час? | привет | мозги
час? | договорились | мозги
час? | не надо меня хилить | мозги
где? | тут мобы злые | мозги
где? | ща моба добью | мозги
# уговор
свежая | давай завтра в восемь у Гирана | назначает | 24 20:00
свежая | встретимся? | назначает | ?
свежая | встретимся в восемь, хорошо? | назначает | 23 20:00
свежая | встретимся в 8, ладно? | назначает | 23 20:00
свежая | встретимся в восемь вдвоём | назначает | 23 20:00
свежая | встретимся на 8 часов | назначает | 23 20:00
свежая | встретимся на 2 часа | назначает | ?
свежая | давай в девять с тобой у гирана | назначает | 23 21:00
свежая | давай в восемь, не опаздывай | назначает | 23 20:00
свежая | давай в 8 плиз | назначает | 23 20:00
свежая | го в восемь на рб | назначает | 23 20:00
свежая | давай в 9 вечера на рб | назначает | 23 21:00
свежая | давай завтра в восемь сбор | назначает | 24 20:00
свежая | го завтра покачаемся | назначает | ?
свежая | приходи через час в гиран | назначает | 23 15:00
свежая | увидимся завтра в восемь | назначает | 24 20:00
свежая | сходи со мной завтра в восемь | назначает | 24 20:00
свежая | давай в пятницу в полночь | назначает | 26 00:00
свежая | давай в среду в полночь | назначает | 24 00:00
свежая | let's meet up | назначает | ?
свежая | let's meet at 8 please | назначает | 23 20:00
свежая | let's meet tomorrow at 8 pm in Giran | назначает | 24 20:00
свежая | come at 9, ok? | назначает | 23 21:00
шёпот | жди меня завтра в 8 у гирана | назначает | 24 20:00
# ответы: пешка спросила, во сколько завтра
час? | в восемь | назначает | 24 20:00
час? | 8 | назначает | 24 20:00
час? | в восемь буду | назначает | 24 20:00
час? | к восьми подойду | назначает | 24 20:00
час? | в 8 смогу | назначает | 24 20:00
час? | в 9 хорошо | назначает | 24 21:00
час? | в девять тебя устроит? | назначает | 24 21:00
час? | давай на 9 часов | назначает | 24 21:00
час? | на 9 часов | назначает | 24 21:00
час? | на час | мозги
час? | в 21:30 | назначает | 24 21:30
час? | утром в 9 | назначает | 24 09:00
час? | at 8 is fine | мозги
час? | at 8 please | назначает | 24 20:00
час? | 9 pm | назначает | 24 21:00
час? | вечером | назначает | ?
час? | нет | раздумал
час? | забей | раздумал
час? | не, потом | раздумал
час? | передумал | раздумал
час? | nope | раздумал
где? | гиран | назначает | 24 20:00
где? | у гирана | назначает | 24 20:00
где? | тут | назначает | 24 20:00
где? | давай тут | назначает | 24 20:00
где? | можно у тебя | назначает | 24 20:00
где? | без разницы | назначает | 24 20:00
где? | у шпиля | назначает | 24 20:00
где? | не надо | раздумал
# имя пешки похоже на приказ
час? | Паровоз, в восемь | назначает | 24 20:00
где? | Паровоз, у гирана | назначает | 24 20:00
где? | Респ, тут | назначает | 24 20:00
где? | Бафер, в адене | назначает | 24 20:00
где? | Паровоз, бей | мозги
# переносы
уговор | нет, утром | назначает | 25 08:00
уговор | нет, в девять | назначает | 25 21:00
уговор | лучше в 21:30 | назначает | 25 21:30
уговор | нет, давай в адене | назначает | 25 20:00
пятница | давай лучше в девять | назначает | 25 21:00
пятница | давай перенесем на 9 часов | назначает | 25 21:00
пятница | давай перенесем на девять | назначает | 25 21:00
пятница | перенесём на субботу в 8 | назначает | 26 20:00
пятница | давай перенесем на 2 часа | мозги
пятница | не смогу в восемь, давай в девять | назначает | 25 21:00
пятница | let's meet at 9 instead | назначает | 25 21:00
вечер | давай лучше в 9 утра | назначает | 24 09:00
уговор сегодня | нет, утром | назначает | 24 08:00
уговор сегодня | нет, в 9 утра | назначает | 24 09:00
уговор сегодня | лучше в девять | назначает | 23 21:00
вечер | давай лучше в девять | назначает | 23 21:00
вечер | давай лучше завтра в 9 | назначает | 24 21:00
скоро | опаздываю, давай в 9 часов | назначает | 23 21:00
скоро | опоздаю, давай лучше в 21 час | назначает | 23 21:00
скоро | опоздаю на час, давай в девять | назначает | 23 21:00
скоро | running late, let's meet at 9 | назначает | 23 21:00
поздно | в десять | назначает | 23 22:00
поздно | завтра в 8 | назначает | 24 20:00
поздно | нет | раздумал
# опоздания: сколько минут ждать сверх срока
скоро | опаздываю | опоздает | 10
скоро | бегу | опоздает | 10
скоро | подожди меня, бегу | опоздает | 10
скоро | опоздаю на 20 минут | опоздает | 25
скоро | опоздаю, буду через 20 минут | опоздает | 20
скоро | опоздаю на полчаса | опоздает | 35
скоро | опоздаю на час | опоздает | 65
скоро | опоздаю, буду в 14:40 | опоздает | 40
скоро | опоздаю, буду в 3 часа | опоздает | 60
скоро | опоздаю на 2 часа | не дождётся
скоро | опоздаю, приду в 9 вечера | не дождётся
скоро | задержусь на полтора часа | не дождётся
скоро | running late, half an hour | опоздает | 35
скоро | running late, be there in 20 minutes | опоздает | 20
скоро | i'll be late by 2 hours | не дождётся
скоро | опаздываю на работу завтра | мозги
вечер | опоздаю на час | мозги
# отмены
пятница | отбой | мозги
пятница | не успею | мозги
пятница | не получится | мозги
пятница | отмена | мозги
пятница | передумал | мозги
пятница | завтра не смогу | мозги
пятница | не смогу хилить | мозги
пятница | отмени баф | мозги
пятница | отмени встречу | отменяет
пятница | в пятницу не смогу | отменяет
пятница | встреча отменяется | отменяет
пятница шёпотом | не смогу | отменяет
пятница шёпотом | отмена | отменяет
пятница шёпотом | извини, не приду | отменяет
пятница шёпотом | can't make it | отменяет
пятница шёпотом | завтра не смогу | мозги
скоро пати | не успею | отменяет
пятница | когда встречаемся? | напоминает
"""

CHECK = r"""
package org.l2jmobius.gameserver.managers.phantom;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.*;
final class Check
{
	// Среда, 23 декабря 2026, 14:00.
	static final ZoneId ZONE = ZoneId.of("America/Moncton");
	static ZonedDateTime now = ZonedDateTime.of(2026, 12, 23, 14, 0, 0, 0, ZONE);
	static int bad;
	static void is(Object want, Object got, String what)
	{
		if (!Objects.equals(want, got)) { bad++; System.err.println(what + ": нужно " + want + ", вышло " + got); }
	}
	static Said said(String text) { return PhantomMeetingModel.parse(text, List.of("Гром", "громыч"), now.toLocalDate(), false); }
	static Said answer(String text) { return PhantomMeetingModel.parse(text, List.of("Гром"), now.toLocalDate(), true); }
	static String at(Draft draft)
	{
		final long at = PhantomMeetingModel.resolve(draft, now);
		return at == 0 ? "?" : at == PhantomMeetingModel.PAST ? "прошло" : at == PhantomMeetingModel.FAR ? "далеко" : Instant.ofEpochMilli(at).atZone(ZONE).toLocalDateTime().toString().substring(5);
	}
	static String when(String... texts)
	{
		final Draft draft = new Draft();
		for (int i = 0; i < texts.length; i++) draft.add(i == 0 ? said(texts[i]) : answer(texts[i]), now.toInstant().toEpochMilli());
		return at(draft);
	}
	/** Что сделает пешка: слово, которого нет на карте, местом не станет. */
	static Intent intent(String text, Scene scene)
	{
		final Said s = scene.asked() ? answer(text) : said(text);
		final Intent intent = PhantomMeetingModel.intent(s, scene, now);
		return (intent == Intent.TALK) && scene.asked() && s.onlyPlace() && !s.place().startsWith("@") ? Intent.NONE : intent;
	}
	static Scene scene(String text, boolean asked, boolean agreed, boolean whisper, boolean mate, boolean hired, long mine)
	{
		return new Scene(PhantomMeetings.command(text, List.of("Гром", "громыч"), asked || agreed), asked, agreed, whisper, mate, hired, mine);
	}
	static boolean starts(String text) { return intent(text, scene(text, false, false, false, true, false, 0)) == Intent.TALK; }
	static long ms(int day, int hour, int minute) { return ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, ZONE).toInstant().toEpochMilli(); }

	public static void main(String[] args) throws Exception
	{
		hours();
		places();
		talk();
		table();
		vocabulary();
		pacts();
		course();
		storage();
		defence();
		if (bad > 0) System.exit(1);
	}

	static void hours()
	{
		is("12-24T20:00", when("Гром, давай завтра в восемь у Гирана"), "завтра в восемь");
		is("12-23T20:00", when("давай в 8"), "в 8 — ближайшие");
		is("12-23T20:00", when("давай сегодня в 20:00"), "сегодня");
		is("12-23T20:30", when("го в 20.30"), "точка вместо двоеточия");
		is("прошло", when("давай сегодня в 13:00"), "уже прошло");
		is("12-24T13:00", when("давай в 13:00"), "без дня — завтра");
		is("12-24T08:00", when("давай завтра в 8 утра"), "утра");
		is("12-24T11:00", when("давай завтра в 11"), "одиннадцать — утро");
		is("12-24T12:00", when("давай завтра в 12"), "полдень");
		is("12-24T00:00", when("давай сегодня в полночь"), "полночь");
		is("12-24T02:00", when("давай сегодня в 2 ночи"), "ночь — уже завтра");
		is("12-23T23:00", when("давай в 11 ночи"), "одиннадцать ночи");
		is("12-24T20:30", when("давай завтра в пол девятого вечера"), "половина");
		is("12-24T20:30", when("завтра в полдевятого встретимся"), "слитно");
		is("12-23T15:00", when("встретимся через час"), "через час");
		is("12-23T14:30", when("встретимся через полчаса"), "полчаса");
		is("12-23T15:30", when("встретимся через полтора часа"), "полтора");
		is("12-23T16:00", when("встретимся через пару часов"), "пара часов");
		is("12-23T14:20", when("встретимся минут через 20 минут"), "двадцать минут");
		is("12-23T14:05", when("встретимся через пять минут"), "словом");
		is("12-23T14:01", when("встретимся через минуту тут"), "минута");
		is("12-25T21:00", when("давай в пятницу в 9 вечера"), "пятница");
		is("12-23T21:00", when("давай в среду в 9 вечера"), "сегодня среда");
		is("12-30T13:00", when("давай в среду в 13:00"), "среда уже прошла — через неделю");
		is("12-25T19:00", when("давай послезавтра в семь вечера"), "послезавтра");
		is("12-25T18:00", when("давай через два дня в 18:00"), "через два дня");
		is("далеко", when("давай через 20 дней в 18:00"), "далеко");
		is("12-24T20:00", when("let's meet tomorrow at 8 pm in Giran"), "по-английски");
		is("12-23T16:00", when("let's meet in 2 hours here"), "через два часа, en");
		is("12-23T21:00", when("tonight at nine, let's party"), "tonight");
		is("12-24T21:00", when("давай не в восемь, а завтра в девять"), "последний из названных");
		is("12-26T00:00", when("давай в пятницу в полночь"), "полночь после пятницы");
		is("12-24T00:00", when("давай в среду в полночь"), "сегодня среда");
		is("12-25T00:00", when("давай завтра в 12 ночи"), "ночь после завтра");
		is("12-25T02:00", when("давай в пятницу в 2 ночи"), "два ночи — как сказано");
		is("12-24T13:00", when("давай завтра в час дня"), "час дня");
		is("12-23T20:00", when("го в восемь на рб"), "дело после часа");
		is("12-24T20:00", when("давай завтра в восемь сбор"), "с днём слово после часа любое");
		is(java.time.LocalDate.of(2026, 12, 25), PhantomMeetingModel.day(ms(26, 0, 0), now), "полночь — конец пятницы");
		is(java.time.LocalDate.of(2026, 12, 25), PhantomMeetingModel.day(ms(25, 20, 0), now), "вечер пятницы");
		// По кусочкам.
		is("?", when("давай завтра встретимся"), "час не назван");
		is("12-24T20:00", when("давай завтра встретимся", "в восемь"), "потом час");
		is("12-24T20:00", when("давай завтра встретимся", "8"), "голое число в ответ");
		is("12-24T20:00", when("давай завтра вечером", "восемь"), "вечер помнит");
		is("12-24T08:00", when("давай завтра в 8", "нет, утром"), "поправка: утром");
		is("12-24T21:30", when("давай завтра в 8", "лучше в 21:30"), "перенос");
		is("сегодня в 20:00", PhantomMeetingModel.when(now.withHour(20).toInstant().toEpochMilli(), now, false), "вслух сегодня");
		is("завтра в 08:05", PhantomMeetingModel.when(now.plusDays(1).withHour(8).withMinute(5).toInstant().toEpochMilli(), now, false), "вслух завтра");
		is("в воскресенье в 14:00", PhantomMeetingModel.when(now.plusDays(4).toInstant().toEpochMilli(), now, false), "вслух день недели");
		is("yesterday at 14:00", PhantomMeetingModel.when(now.minusDays(1).toInstant().toEpochMilli(), now, true), "вслух вчера");
		// Перевод часов: «завтра в восемь» остаётся восемью.
		final ZonedDateTime was = now;
		now = ZonedDateTime.of(2027, 3, 13, 22, 0, 0, 0, ZONE);
		is("03-14T20:00", when("давай завтра в восемь"), "ночь перевода часов");
		now = was;
	}

	static final Map<String, Intent> WANT = Map.of("мозги", Intent.NONE, "напоминает", Intent.STATUS, "раздумал", Intent.DROP, "отменяет", Intent.CANCEL, "опоздает", Intent.DELAY, "не дождётся", Intent.DELAY, "назначает", Intent.TALK);

	/** Как PhantomMeetings.meeting, только без карты и записи. */
	static void table() throws Exception
	{
		final long nowMs = now.toInstant().toEpochMilli(), friday = ms(25, 20, 0), soon = ms(23, 14, 5), evening = ms(23, 20, 0);
		int rows = 0;
		for (String row : java.nio.file.Files.readAllLines(java.nio.file.Path.of("table.txt")))
		{
			if (row.isBlank() || row.startsWith("#")) continue;
			rows++;
			final String[] cell = row.split(" \\| ");
			final String place = cell[0], text = cell[1];
			final boolean asked = Set.of("час?", "где?", "поздно").contains(place), agreed = place.startsWith("уговор"), whisper = Set.of("шёпот", "пятница шёпотом", "скоро", "вечер", "поздно").contains(place);
			final long mine = switch (place) { case "уговор", "пятница", "пятница шёпотом" -> friday; case "скоро", "скоро пати", "поздно" -> soon; case "вечер", "уговор сегодня" -> evening; default -> 0; };
			Draft draft = null;
			if (asked || agreed)
			{
				draft = mine > 0 ? Draft.of(mine, now) : new Draft();
				if (mine == 0) draft.day = now.toLocalDate().plusDays(1);
				if (place.equals("где?") || agreed) draft.minute = 1200;
				if (place.equals("уговор сегодня")) draft.add(PhantomMeetingModel.parse("сегодня в восемь", List.of(), now.toLocalDate(), true), nowMs);
				draft.agreed = agreed;
			}
			final List<String> names = List.of("Гром", "громыч", "паровоз", "респ", "бафер");
			final Said s = PhantomMeetingModel.parse(text, names, now.toLocalDate(), asked);
			final Scene scene = new Scene(PhantomMeetings.command(text, names, asked || agreed), asked, agreed, whisper, !whisper, false, mine);
			Intent got = PhantomMeetingModel.intent(s, scene, now);
			if ((got == Intent.TALK) && asked && s.onlyPlace() && !s.place().startsWith("@")) got = s.place().startsWith("шпил") ? got : Intent.NONE;
			is(WANT.get(cell[2]), got, row);
			if (got != WANT.get(cell[2])) continue;
			if (got == Intent.DELAY)
			{
				final Meeting m = new Meeting(7, "Друг", mine, 0, 0, 0, 0, "тут");
				final long arrival = PhantomMeetingModel.arrival(s, mine, now);
				is(cell[2].equals("не дождётся"), PhantomMeetingModel.tooLate(m, arrival), row);
				if (cell.length > 3) is(Long.parseLong(cell[3]), PhantomMeetingModel.extra(m, arrival, nowMs) / 60000, row);
			}
			if (got == Intent.TALK)
			{
				if (draft == null) draft = mine > 0 ? Draft.of(mine, now) : new Draft();
				draft.add(s, nowMs);
				final String at = at(draft);
				is(cell[3], at.length() > 3 ? at.substring(3).replace('T', ' ') : at, row);
			}
		}
		is(true, rows > 150, "строк в таблице " + rows);
	}

	static void places()
	{
		is("@town:giran castle", said("давай завтра в восемь у Гирана").place(), "у Гирана");
		is("@town:giran castle", said("завтра в 8 встретимся, гиран гк").place(), "без предлога");
		is("@town:giran habor", said("встретимся в порту гирана через час").place(), "порт");
		is("@town:aden castle", said("давай в 20:00 в адене").place(), "Аден");
		is(null, said("давай завтра в восемь, с меня 50к аден").place(), "адена — не город");
		is("@town:dark elven", said("встретимся через час у темных эльфов").place(), "деревня");
		is("@town:elven", said("встретимся через час в деревне эльфов").place(), "эльфы");
		is("@here", said("давай в 8 тут").place(), "тут");
		is("@yours", said("давай в 8 у тебя на споте").place(), "у тебя");
		is("@gate", said("давай в 8 у гк").place(), "у гк");
		is("dragon valley", said("let's meet at 8 pm near dragon valley").place(), "спот");
		is(null, said("давай завтра в восемь покачаемся").place(), "глагол — не место");
		is(null, said("давай завтра в восемь на рб").place(), "дело — не место");
		is("@town:giran castle", answer("гиран").place(), "ответ");
		is("@town:aden castle", answer("аден").place(), "ответ одним словом");
		is("@any", answer("без разницы").place(), "ответ: всё равно");
		is("дв", answer("в дв").place(), "ответ прозвищем");
	}

	static void talk()
	{
		for (String text : new String[] { "давай завтра в восемь у Гирана", "встретимся?", "го завтра покачаемся", "давай в 9 вечера на рб", "приходи через час в гиран", "let's meet up", "увидимся завтра в восемь" })
			is(true, starts(text), text);
		for (String text : new String[] { "привет", "увидимся!", "see you", "nice to meet you", "давай", "го в пати", "завтра на работу", "я завтра в 8 работаю", "давай в два лица", "го на 80 лвл", "давай сходим ещё", "во сколько встречаемся?", "если встречу его, убью", "не встретимся больше", "продам меч за 8к", "давай 20 минут покачаемся", "давайте бейте в одну цель", "го качаться на час", "давай на 2 часа", "го на 3 этаж", "давай в 3 руки", "давай в один голос", "го в два захода", "давай в одну калитку", "brb, meeting", "sorry, i have a meeting" })
			is(false, starts(text), text);
		is(Intent.STATUS, intent("когда встречаемся?", scene("когда встречаемся?", false, false, false, true, false, ms(25, 20, 0))), "спрашивает");
		is(Intent.NONE, intent("давай, где моб", scene("давай, где моб", false, false, false, true, false, ms(25, 20, 0))), "где моб — не о встрече");
		orders();
		answers();
		refusals();
		delays();
	}

	/** Живой в пати командует: ни в каком разговоре приказ не станет встречей и не отменит её. */
	static void orders()
	{
		for (String text : new String[] { "стой", "хил меня", "бафни", "бей", "за мной", "жди меня", "го", "сядь", "рес", "отбой", "я поведу", "дай лидера", "танцы магам", "покачай меня на час" })
			for (Scene scene : scenes(text, ms(25, 20, 0)))
				is(Intent.NONE, intent(text, scene), "«" + text + "» при " + scene);
	}
	static List<Scene> scenes(String text, long mine)
	{
		final List<Scene> all = new ArrayList<>();
		for (int i = 0; i < 24; i++) all.add(scene(text, (i % 3) == 1, (i % 3) == 2, (i & 8) != 0, (i & 8) == 0, (i & 8) != 0, (i & 4) != 0 ? mine : 0));
		return all;
	}

	/** Пешка спросила «а где?». */
	static void answers()
	{
		for (String text : new String[] { "у гирана", "гиран", "тут", "давай тут", "го тут", "можно у тебя", "у гк норм", "без разницы", "8", "в восемь", "завтра", "у шпиля", "вечером" }) is(Intent.TALK, intent(text, scene(text, true, false, false, true, false, 0)), text);
		for (String text : new String[] { "нет", "забей", "не надо", "передумал", "нет, потом" }) is(Intent.DROP, intent(text, scene(text, true, false, false, true, false, 0)), text);
		for (String text : new String[] { "привет", "ого дроп", "не надо меня хилить", "договорились", "ща моба добью", "тут пусто", "тут мобы злые" }) is(Intent.NONE, intent(text, scene(text, true, false, false, true, false, 0)), text);
		for (String text : new String[] { "нет, утром", "давай лучше в девять", "в 21:30", "нет, давай в адене" }) is(Intent.TALK, intent(text, scene(text, false, true, false, true, false, ms(25, 20, 0))), "поправка: " + text);
		is(Intent.NONE, intent("у меня завтра в 9 начинается работа", scene("у меня завтра в 9 начинается работа", false, true, false, true, false, ms(25, 20, 0))), "не поправка");
	}

	/** Встреча в пятницу, 25-го. */
	static void refusals()
	{
		final long friday = ms(25, 20, 0);
		for (String text : new String[] { "отбой", "не успею", "не получится", "не смогу", "отмена", "передумал", "завтра не смогу", "не смогу хилить" }) is(Intent.NONE, intent(text, scene(text, false, false, false, true, false, friday)), "в пати: " + text);
		for (String text : new String[] { "отмени встречу", "в пятницу не смогу", "не смогу в пятницу", "встреча отменяется" }) is(Intent.CANCEL, intent(text, scene(text, false, false, false, true, false, friday)), "в пати о встрече: " + text);
		for (String text : new String[] { "не смогу", "отмена", "извини, не приду", "can't make it", "передумал" }) is(Intent.CANCEL, intent(text, scene(text, false, false, true, false, false, friday)), "шёпотом: " + text);
		is(Intent.NONE, intent("завтра не смогу", scene("завтра не смогу", false, false, true, false, false, friday)), "другой день");
		is(Intent.NONE, intent("отмена", scene("отмена", false, false, true, false, true, friday)), "нанятому — про заказ");
		is(Intent.CANCEL, intent("не успею", scene("не успею", false, false, false, true, false, ms(23, 14, 30))), "за полчаса — о встрече");
		is(Intent.CANCEL, intent("в пятницу не смогу", scene("в пятницу не смогу", false, false, false, true, false, ms(26, 0, 0))), "полночь пятницы — это пятница");
		is(Intent.TALK, intent("не смогу в восемь, давай в девять", scene("не смогу в восемь, давай в девять", false, false, true, false, false, friday)), "перенос вместо отмены");
	}

	static void delays()
	{
		final long soon = ms(23, 14, 5);
		final Map<String, Integer> want = new LinkedHashMap<>();
		want.put("опаздываю", 0); want.put("опоздаю на полчаса", 30); want.put("опоздаю на 20 минут", 20); want.put("опоздаю на час", 60); want.put("опоздаю, буду через 20 минут", 20); want.put("задержусь на 2 часа", 120); want.put("задержусь на полтора часа", 90); want.put("running late, half an hour", 30); want.put("подожди меня, бегу", 0);
		want.forEach((text, minutes) ->
		{
			is(Intent.DELAY, intent(text, scene(text, false, false, true, false, false, soon)), text);
			is(minutes, said(text).delay(), text + ": минут");
		});
		is(Intent.NONE, intent("подожди меня", scene("подожди меня", false, false, false, true, false, soon)), "в пати это приказ стоять");
		is(Intent.NONE, intent("опоздаю на час", scene("опоздаю на час", false, false, true, false, false, ms(25, 20, 0))), "до встречи два дня");
	}

	static void pacts()
	{
		final Map<String, String> want = new LinkedHashMap<>();
		want.put("не качайся без меня", "pause"); want.put("Гром, без меня не качайся ок?", "pause"); want.put("don't level without me", "pause");
		want.put("качайся помедленнее", "slow"); want.put("не спеши с качем", "slow");
		want.put("не убегай сильно вперёд", "gap"); want.put("не обгоняй меня", "gap"); want.put("не отрывайся от меня по уровню", "gap");
		want.put("можешь меня не ждать", "free"); want.put("качайся как хочешь", "free"); want.put("качайся без меня", "free"); want.put("don't wait for me anymore", "free");
		want.put("давай дальше качаться вместе", "ask"); want.put("давай качаться наравне", "ask");
		want.put("давай ещё как-нибудь сходим", "again"); want.put("сходим ещё?", "again");
		for (String no : new String[] { "жди меня", "стой тут", "иди вперёд", "давай качаться", "не бей без меня", "подожди меня", "давай ещё одного моба", "привет" }) want.put(no, null);
		want.forEach((text, mode) -> is(mode, PhantomMeetingModel.pact(text, List.of("Гром"), false), text));
		is("slow", PhantomMeetingModel.pact("помедленнее", List.of(), true), "ответ: медленнее");
		is("gap", PhantomMeetingModel.pact("просто не убегай", List.of(), true), "ответ: не убегать");
		is("pause", PhantomMeetingModel.pact("совсем", List.of(), true), "ответ: совсем");
	}

	// ---------- Весь словарь приказов, бафов, услуг и лидерства ----------

	/** Случайная фраза по шаблону: альтернативы, необязательное, повторы, классы. Опережающие проверки пропускаются. */
	static final class Say
	{
		final String p; int i; final Random r;
		Say(String p, Random r) { this.p = p; this.r = r; }
		static String of(Pattern pattern, Random r) { return new Say(pattern.pattern(), r).any().replaceAll("\\s+", " ").strip(); }
		String any()
		{
			final List<String> all = new ArrayList<>(); all.add(seq());
			while ((i < p.length()) && (p.charAt(i) == '|')) { i++; all.add(seq()); }
			return all.get(r.nextInt(all.size()));
		}
		String seq()
		{
			final StringBuilder sb = new StringBuilder();
			while ((i < p.length()) && (p.charAt(i) != '|') && (p.charAt(i) != ')'))
			{
				if (p.startsWith("\\Q", i)) { final int e = p.indexOf("\\E", i); sb.append(p, i + 2, e); i = e + 2; continue; }
				final int from = i; atom(); final int to = i;
				int min = 1, max = 1;
				if (i < p.length())
				{
					final char q = p.charAt(i);
					if (q == '?') { min = 0; i++; } else if (q == '*') { min = 0; max = 2; i++; } else if (q == '+') { max = 2; i++; }
					else if (q == '{') { final int e = p.indexOf('}', i); final String[] v = p.substring(i + 1, e).split(","); min = Integer.parseInt(v[0]); max = v.length > 1 ? Math.min(min + 1, Integer.parseInt(v[1])) : min; i = e + 1; }
					if ((i < p.length()) && (p.charAt(i) == '?') && (to != i)) i++;
				}
				final int after = i;
				for (int n = min + r.nextInt((max - min) + 1); n > 0; n--) { i = from; sb.append(atom()); }
				i = after;
			}
			return sb.toString();
		}
		String atom()
		{
			final char c = p.charAt(i++);
			if (c == '(')
			{
				boolean look = false;
				if (p.startsWith("?:", i)) i += 2; else if (p.startsWith("?=", i) || p.startsWith("?!", i)) { i += 2; look = true; } else if (p.startsWith("?<", i)) { i += 3; look = true; }
				final String s = any(); i++; return look ? "" : s;
			}
			if (c == '[')
			{
				final int e = p.indexOf(']', i); final String set = p.substring(i, e); i = e + 1;
				return set.startsWith("а-я") ? String.valueOf("аеиоу".charAt(r.nextInt(5))) : set.startsWith("a-z") ? "e" : set.startsWith("\\") ? "1" : set.substring(0, 1);
			}
			if (c == '\\') { final char e = p.charAt(i++); return switch (e) { case 's' -> " "; case 'S' -> "а"; case 'd' -> String.valueOf(r.nextInt(9) + 1); case 'b' -> ""; default -> String.valueOf(e); }; }
			return (c == '^') || (c == '$') ? "" : c == '.' ? "а" : String.valueOf(c);
		}
	}

	static List<Pattern> patterns(Class<?> owner, String... names) throws Exception
	{
		final List<Pattern> out = new ArrayList<>();
		for (String name : names)
		{
			final java.lang.reflect.Field f = owner.getDeclaredField(name); f.setAccessible(true);
			final Object value = f.get(null);
			if (value instanceof Pattern one) out.add(one);
			else for (Object x : ((Map<?, ?>) value).values()) { if (x instanceof Pattern one) out.add(one); else for (Object w : (Set<?>) x) out.add(Pattern.compile(Pattern.quote((String) w))); }
		}
		return out;
	}

	static void vocabulary() throws Exception
	{
		final Random r = new Random(24);
		final Set<String> said = new LinkedHashSet<>();
		int samples = 0;
		// «Го», «погнали», «договорились» — приказ или согласие, только пока это вся фраза: «го тут» на вопрос «где?» — уже ответ.
		final Set<String> alone = new HashSet<>();
		final List<Pattern> whole = patterns(PhantomOrders.class, "WHOLE"); whole.addAll(patterns(PhantomServiceModel.class, "AGREE"));
		final List<Pattern> all = new ArrayList<>(patterns(PhantomOrders.class, "ANYWHERE", "WHOLE"));
		all.addAll(patterns(PhantomPartyLead.class, "WANTS_LEAD"));
		all.addAll(patterns(PhantomBuffTalk.class, "SING", "CHANT", "OFF", "SONGS", "BUFFS"));
		all.addAll(patterns(PhantomServiceModel.class, "GUIDE", "BOOST", "GUARD", "ESCORT", "BUFF", "HUNT", "ENOUGH", "CANCEL", "AGREE", "PROGRESS", "BUFFS", "GUARDS", "GUIDES"));
		for (Pattern pattern : all)
		{
			int right = 0;
			for (int n = 0; n < 80; n++)
			{
				final String phrase = Say.of(pattern, r);
				if (pattern.matcher(phrase).find()) { right++; said.add(phrase); if (whole.stream().anyMatch(one -> one.pattern().equals(pattern.pattern()))) alone.add(phrase); }
			}
			is(true, right > 0, "ни одной фразы по шаблону " + pattern); samples += right;
		}
		is(true, said.size() > 700, "фраз в словаре " + said.size());
		// Встреча в пятницу и встреча через пять минут: приказ не трогает ни ту, ни другую.
		int checked = 0;
		final List<String> variants = new ArrayList<>();
		for (String head : new String[] { "", "давай ", "го ", "ну ", "Гром, " })
			for (String tail : new String[] { "", " тут", " в одну цель", " на час", " на 2 часа", " в 3 руки", " за 50к", " плиз" }) variants.add(head + "|" + tail);
		for (String phrase : said)
		{
			// Сама фраза — всегда, с приставками и хвостами — случайная дюжина.
			Collections.shuffle(variants.subList(1, variants.size()), r);
			for (String variant : variants.subList(0, 13))
			{
				final String tail = variant.substring(variant.indexOf('|') + 1), text = variant.substring(0, variant.indexOf('|')) + phrase + tail;
				final Said free = said(text), reply = answer(text);
				final boolean command = PhantomMeetings.command(text, List.of("Гром", "громыч"), false), late = PhantomMeetings.command(text, List.of("Гром", "громыч"), true);
				check: for (long mine : new long[] { 0, ms(25, 20, 0), ms(23, 14, 5) })
					for (int k = 0; k < 6; k++)
					{
						final boolean whisper = k > 2, asked = (k % 3) == 1, agreed = (k % 3) == 2;
						if (asked && tail.equals(" тут") && alone.contains(phrase)) continue;
						final Said one = asked ? reply : free;
						final Scene scene = new Scene(asked || agreed ? late : command, asked, agreed, whisper, !whisper, whisper, mine);
						Intent got = PhantomMeetingModel.intent(one, scene, now);
						if ((got == Intent.TALK) && asked && one.onlyPlace() && !one.place().startsWith("@")) got = Intent.NONE;
						checked++;
						// «Отмена» на вопрос пешки — отказ договариваться: назначать ещё нечего. «Подожди, бегу» шёпотом тому, кто ждёт, — опоздание.
						if ((got != Intent.NONE) && !((got == Intent.DROP) && asked) && !((got == Intent.DELAY) && whisper))
						{
							is(Intent.NONE, got, "«" + text + "» при " + scene);
							if (bad > 60) return;
							break check;
						}
					}
				if (command) is(null, PhantomMeetingModel.pact(text, List.of("Гром"), false), "уговор вместо приказа: " + text);
			}
		}
		System.out.println("фраз " + said.size() + ", проверок " + checked);
	}

	static final long MIN = 60000, AT = 100000 * MIN, WAIT = 15 * MIN;
	static Meeting m(long made) { return new Meeting(7, "Друг", AT, made, 1, 2, 3, "у гейткипера в Гиране"); }
	static Facts f(boolean hunter, boolean busy, boolean player, boolean near, boolean party) { return new Facts(hunter, busy, player, near, party); }
	static List<Act> walk(Meeting m, long from, long to, Facts facts)
	{
		final List<Act> acts = new ArrayList<>();
		for (long t = from; t <= to; t += MIN / 6) { final Act act = PhantomMeetingModel.step(m, t, facts, WAIT); if (act != Act.NONE) acts.add(act); }
		return acts;
	}

	static void course()
	{
		final Facts both = f(true, false, true, false, false), alone = f(true, false, false, false, false);
		// Напоминает один раз; только что договорились — молчит.
		Meeting m = m(0);
		is(List.of(Act.REMIND), walk(m, AT - (30 * MIN), AT, both), "напоминание");
		is(List.of(), walk(m(AT - (20 * MIN)), AT - (20 * MIN), AT, both), "свежий уговор — без напоминания");
		// Расписание и дорога.
		is(false, PhantomMeetingModel.due(m, AT - (11 * MIN), WAIT), "ещё рано");
		is(true, PhantomMeetingModel.due(m, AT - (9 * MIN), WAIT), "пора в игру");
		is(false, PhantomMeetingModel.goes(m, AT - (4 * MIN), WAIT), "ещё не идёт");
		is(true, PhantomMeetingModel.goes(m, AT - (2 * MIN), WAIT), "идёт");
		// Пришёл друг.
		m.state = State.HERE; m.arrived = AT - MIN;
		is(List.of(Act.MEET, Act.PART), walk(m, AT, AT + (5 * MIN) + 10000, f(true, false, true, true, false)), "встретились, пати не вышло");
		m = m(0); m.state = State.HERE;
		is(Act.PARTY, PhantomMeetingModel.step(m, AT, f(true, false, true, true, true), WAIT), "сразу в пати");
		m = m(0); is(Act.PARTY, PhantomMeetingModel.step(m, AT, f(true, false, true, true, true), WAIT), "уже вместе");
		m = m(AT - (5 * MIN)); is(List.of(), walk(m, AT - (5 * MIN), AT - 10000, f(true, true, true, true, true)), "назначена в общей пати через пять минут — ещё впереди");
		m = m(0); is(Act.NONE, PhantomMeetingModel.step(m, AT - (60 * MIN), f(true, false, true, true, true), WAIT), "в пати за час — ещё не встреча");
		// Не пришёл: обида один раз, когда есть кому сказать.
		m = m(0); m.state = State.HERE; m.arrived = AT - MIN;
		is(List.of(), walk(m, AT, AT + (20 * MIN), alone), "друга нет в игре — сказать некому");
		is(State.MISSED, m.state, "не пришёл");
		is(false, PhantomMeetingModel.goes(m, AT + (20 * MIN), WAIT), "больше не стоит");
		is(Act.TELL_MISSED, PhantomMeetingModel.step(m, AT + (600 * MIN), both, WAIT), "сказала при встрече");
		is(Act.FORGET, PhantomMeetingModel.step(m, AT + (8 * 1440 * MIN), alone, WAIT), "через неделю забыла");
		// «Опоздаю на час», а через пятьдесят минут «бегу»: срок не сокращается, а под конец ещё и растёт.
		m = m(0); m.extra = PhantomMeetingModel.extra(m, AT + (60 * MIN), AT - (5 * MIN)); is(65 * MIN, m.extra, "опоздает на час");
		m.arrive(AT); m.extra = PhantomMeetingModel.extra(m, 0, AT + (50 * MIN)); is(65 * MIN, m.extra, "«бегу» срок не режет");
		is(List.of(), walk(m, AT + (50 * MIN), AT + (79 * MIN), alone), "ждёт"); is(State.HERE, m.state, "всё ещё на месте");
		m = m(0); is(24 * MIN, PhantomMeetingModel.extra(m, 0, AT + (14 * MIN)), "«бегу» на исходе — ещё десять минут от сказанного"); is(65 * MIN, PhantomMeetingModel.extra(m, 0, AT + (200 * MIN)), "но не без конца");
		// Предупредил, что в этот час не выйдет: не пришёл — забыли, без обиды.
		for (State state : new State[] { State.OPEN, State.HERE }) { m = m(0); m.state = state; m.arrived = AT; m.warned = true; is(List.of(Act.FORGET), walk(m, AT, AT + (15 * MIN) + 10000, alone), "предупредил, " + state); }
		// Увели с места: предупредила, не вернулась — виновата сама, а не пришедший друг.
		m = m(0); m.reminded = true; m.arrive(AT - (2 * MIN));
		is(List.of(Act.LATE), walk(m, AT - MIN, AT + (16 * MIN), f(true, true, true, false, false)), "увели — предупредила");
		is(State.SORRY, m.state, "увели — извинится");
		// Отвлеклась на полминуты: пришла вовремя.
		m = m(0); m.arrive(AT); PhantomMeetingModel.step(m, AT + (5 * MIN), f(true, true, true, false, false), WAIT); is(State.OPEN, m.state, "отошла");
		m.arrive(AT + (5 * MIN) + 30000); walk(m, AT + (6 * MIN), AT + (16 * MIN), both); is(State.MISSED, m.state, "вернулась сразу — не опоздала");
		// Просил подождать: лишние десять минут.
		m = m(0); m.state = State.HERE; m.arrived = AT; m.extra = PhantomMeetingModel.EXTRA;
		walk(m, AT, AT + (20 * MIN), both); is(State.HERE, m.state, "ждёт опоздавшего");
		walk(m, AT + (20 * MIN), AT + (26 * MIN), f(false, false, true, false, false)); is(State.MISSED, m.state, "и тот не пришёл");
		// Пешка занята: предупредила раз, не дошла, извинилась.
		m = m(0); m.reminded = true;
		is(List.of(Act.LATE), walk(m, AT - (5 * MIN), AT + (16 * MIN), f(true, true, true, false, false)), "предупредила");
		is(State.SORRY, m.state, "виновата сама");
		is(Act.NONE, PhantomMeetingModel.step(m, AT + (17 * MIN), f(true, true, true, false, false), WAIT), "ещё занята");
		is(Act.TELL_SORRY, PhantomMeetingModel.step(m, AT + (18 * MIN), both, WAIT), "извинилась");
		// Пришла поздно — на пустое место не обижается.
		m = m(0); m.state = State.HERE; m.arrived = AT + (10 * MIN); m.seen = true;
		walk(m, AT + (10 * MIN), AT + (16 * MIN), alone); is(State.SORRY, m.state, "опоздала сама");
		// Никого: друга не было в игре — не пришёл он, а если и она была занята — забыли оба.
		m = m(0); walk(m, AT, AT + (16 * MIN), f(false, false, false, false, false)); is(State.MISSED, m.state, "друга не было в игре");
		m = m(0); is(List.of(Act.FORGET), walk(m, AT, AT + (15 * MIN) + 10000, f(true, true, false, false, false)), "не вышло у обоих");
		// Перезапуск посреди ожидания — встаёт снова; простой на весь час — ничья вина.
		m = m(0); m.state = State.HERE; is(true, PhantomMeetingModel.resume(m, AT + MIN, WAIT), "идёт снова"); is(State.OPEN, m.state, "с начала");
		m = m(0); PhantomMeetingModel.resume(m, AT + (60 * MIN), WAIT); is(true, m.down && (m.state == State.SORRY), "мир спал");
		m = m(0); m.state = State.TOGETHER; is(false, PhantomMeetingModel.resume(m, AT + MIN, WAIT), "уже встретились — помнить нечего");
		m = m(0); m.state = State.MISSED; PhantomMeetingModel.resume(m, AT + (60 * MIN), WAIT); is(State.MISSED, m.state, "неявка помнится");
	}

	static void storage()
	{
		final Meeting m = new Meeting(7, "Друг", AT, 5, -10, 20, -3000, "у места «A: B»");
		m.state = State.HERE; m.late = true; m.seen = true; m.extra = PhantomMeetingModel.EXTRA;
		final String text = PhantomMeetingModel.encode(m);
		is(text, PhantomMeetingModel.encode(PhantomMeetingModel.decode(text)), "туда и обратно");
		is("у места «A: B»", PhantomMeetingModel.decode(text).place, "двоеточие в месте");
		m.extra = 65 * MIN; m.warned = true;
		is(true, PhantomMeetingModel.decode(PhantomMeetingModel.encode(m)).warned, "предупредил — помнится");
		is(65 * MIN, PhantomMeetingModel.decode(PhantomMeetingModel.encode(m)).extra, "сколько просил подождать");
		for (String junk : new String[] { null, "", "1:2", "x:a:1:1:1:1:1:o:0:m", "7:a:1:1:1:1:1:q:0:m", "0:a:1:1:1:1:1:o:0:m" }) is(null, PhantomMeetingModel.decode(junk), "мусор " + junk);
	}

	static void defence()
	{
		final PhantomFriendDefenceModel model = new PhantomFriendDefenceModel();
		final int foe = 1, victim = 2, friend = 3, second = 4, third = 5, pal = 6;
		long t = 1000000;
		final PhantomFriendDefenceModel.Incident i = model.hit(foe, victim, false, t);
		is(true, i != null, "напал — зовём друзей");
		is(null, model.hit(victim, foe, false, t + 100), "даёт сдачи — не зачинщик");
		is(null, model.hit(foe, victim, false, t + 200), "не на каждый удар");
		is(true, model.ask(i, friend, 1, false, t), "спросили");
		is(false, model.ask(i, friend, 1, false, t), "второй раз не спрашивают");
		model.joined(i, friend, t);
		is(true, model.deserved(foe, friend), "бьёт за дело");
		is(false, model.deserved(friend, foe), "а не наоборот");
		is(null, model.hit(friend, foe, false, t + 300), "за зачинщика не вступаются");
		is(null, model.hit(foe, friend, false, t + 400), "за заступника тоже");
		is(null, model.hit(pal, foe, false, t + 400), "и против случайного прохожего");
		is(true, model.ask(i, second, 1, false, t), "второй"); model.joined(i, second, t);
		is(false, model.ask(i, third, 1, false, t), "третий лишний");
		is(true, model.ask(i, third, 1, true, t), "против ПК — до четырёх");
		is(true, model.hit(foe, victim, false, t + 9000) == i, "та же стычка, посмотреть снова");
		is(null, model.hit(foe, pal, false, t + 9000), "одна стычка за раз");
		// Прошло — та же пара заново, но заступник отдыхает.
		t += 200000; model.prune(t);
		is(false, model.deserved(foe, friend), "стычка кончилась");
		final PhantomFriendDefenceModel.Incident next = model.hit(foe, victim, false, t);
		is(false, model.ask(next, friend, 1, false, t), "тот же друг — не чаще раза в десять минут");
		t += 700000; model.prune(t);
		// Сам начал и получил: за него не идут, пока ссора та же.
		is(true, model.hit(victim, foe, false, t) != null, "теперь зачинщик другой");
		is(null, model.hit(foe, victim, false, t + 100), "ответный удар");
		// Долгая драка с заступником: жертва давно лежит, а стычка всё та же.
		model.clear();
		final PhantomFriendDefenceModel.Incident longer = model.hit(foe, victim, false, t);
		model.joined(longer, friend, t);
		for (int k = 1; k <= 7; k++)
		{
			t += 30000; model.prune(t);
			is(null, model.hit(foe, friend, false, t), "обидчик бьёт заступника, " + (k * 30) + " с");
			is(null, model.hit(friend, foe, false, t + 1000), "заступник бьёт обидчика, " + (k * 30) + " с");
			is(true, model.deserved(foe, friend), "всё та же стычка, " + (k * 30) + " с");
		}
		// Ведущий с пачкой — это вся пачка.
		model.clear();
		final PhantomFriendDefenceModel.Incident packs = model.hit(foe, victim, false, t);
		is(false, model.ask(packs, friend, 9, false, t), "пачка против одного");
		is(true, model.ask(packs, second, 2, false, t), "двое — можно"); model.joined(packs, second, t); model.joined(packs, third, t);
		is(false, model.ask(packs, pal, 1, false, t), "и больше никого");
		model.clear();
		is(null, model.hit(foe, victim, true, t), "за ПК не вступаются");
		is(true, PhantomFriendDefenceModel.able(50, 53, 1, 0, false) && !PhantomFriendDefenceModel.able(50, 54, 1, 0, false) && PhantomFriendDefenceModel.able(50, 55, 1, 1, false) && !PhantomFriendDefenceModel.able(50, 50, 0.5, 0, false), "силы");
		is(true, PhantomFriendDefenceModel.chance(3, 1) == 50 && PhantomFriendDefenceModel.chance(8, 1.5f) == 95 && PhantomFriendDefenceModel.chance(3, 0.4f) < 25, "характер");
	}
}
"""


class Bonds(unittest.TestCase):
    def test_models(self):
        java = java_command()
        if not java:
            self.skipTest("Нужен JDK 17+")
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        files = [f"Phantom{x}.java" for x in ("ErrandModel", "MeetingModel", "FriendDefenceModel", "Orders", "ServiceModel", "PartyRoles")]
        for name in files:
            (root / name).write_text((CORE / name).read_text(encoding="utf8"), encoding="utf8")
        # Слова — настоящие, мир вокруг них не нужен.
        buffs, lead = source("BuffTalk"), source("PartyLead")
        words = {
            "PhantomBuffTalk": buffs[buffs.index("	enum Kind"):buffs.index("	/**\n	 * Самое длинное совпадение")].replace("Aim ", "PhantomBuffPlan.Aim ").replace("Aim.", "PhantomBuffPlan.Aim."),
            "PhantomPartyLead": lead[lead.index("	private static final Pattern WANTS_LEAD"):lead.index("	/** Что вокруг ведущего.")] + method("PartyLead", "static boolean wantsLead("),
            "PhantomMeetings": method("Meetings", "static boolean command("),
            "PhantomBuffPlan": "enum Aim { ALL, MAGE, FIGHTER }",
            "PhantomTemplate": 'List<String> getAliases() { return List.of("гром", "громыч", "паровоз", "респ", "бафер"); }',
            "PhantomData": "static PhantomData getInstance() { return new PhantomData(); } List<PhantomTemplate> getTemplates() { return List.of(new PhantomTemplate()); }",
        }
        for name, code in words.items():
            (root / f"{name}.java").write_text(f"package org.l2jmobius.gameserver.managers.phantom;\nimport java.util.*;\nimport java.util.regex.*;\nclass {name} {{\n{code}\n}}\n", encoding="utf8")
            files.append(f"{name}.java")
        (root / "Check.java").write_text(CHECK, encoding="utf8")
        (root / "table.txt").write_text(TABLE, encoding="utf8")
        r = subprocess.run([java.with_name("javac" + java.suffix), "-encoding", "UTF-8", "-d", ".", *files, "Check.java"], cwd=root, capture_output=True, timeout=90)
        self.assertEqual(r.returncode, 0, (r.stdout + r.stderr).decode("utf8", "replace"))
        r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", ".", "org.l2jmobius.gameserver.managers.phantom.Check"], cwd=root, capture_output=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace"))

    def test_lines_have_english(self):
        speech = (CORE / "PhantomSpeech.java").read_text(encoding="utf8")
        lines = set()
        for name in ("PhantomMeetings", "PhantomFriendDefence"):
            code = (CORE / f"{name}.java").read_text(encoding="utf8")
            lines |= {x for row in code.splitlines() if "_LINES = {" in row or "_LINE = " in row for x in re.findall(r'"([^"]+)"', row)}
            lines |= set(re.findall(r'(?:PhantomSpeech\.(?:line|format)|words)\("([^"]+)"', code))
            lines |= {x for row in code.splitlines() if "PhantomMeetingModel.PAST ?" in row or "hunter.isDead() ?" in row for x in re.findall(r'"([^"]*[а-я][^"]*)"', row)}
        self.assertGreater(len(lines), 40)
        self.assertEqual([x for x in sorted(lines) if f'EN.put("{x}", ' not in speech], [])

    def test_wiring(self):
        """Связки, без которых пешка не придёт, проспит или потеряет встречу."""
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        self.assertIn("PhantomPersons.expected(name, now) || PhantomMeetings.due(name, now)", manager)
        self.assertLess(manager.index("PhantomTraditions.getInstance().drive("), manager.index("PhantomMeetings.getInstance().drive("))
        self.assertIn("!PhantomMeetings.waits(name)", (CORE / "PhantomLifecycle.java").read_text(encoding="utf8"))
        persons = (CORE / "PhantomPersons.java").read_text(encoding="utf8")
        self.assertEqual(persons.count("PhantomMeetings.due("), 2)
        chat = (CORE / "PhantomChat.java").read_text(encoding="utf8")
        # «Сходи со мной завтра в восемь» — встреча, а не наём за адену.
        self.assertLess(chat.index("PhantomMeetings.getInstance().onChat(speaker, phantom, template, \"whisper\""), chat.index("PhantomServices.onWhisper("))
        self.assertTrue(any(v.startswith("L2HubMeet_") for v in worlds.PRIVATE_VARIABLES))

    def test_a_raid_keeps_its_members(self):
        """Рядовой рейда, караула, Рифта и Камалоки занят, а не только ведущий."""
        run_java(self, """class Player { final int id; Player(int i) { id = i; } int getObjectId() { return id; } }
class Raid { int leaderId = 1; Set<Integer> members = Set.of(2), players = Set.of(3); }
class Watch { int leaderId = 5; Set<Integer> members = Set.of(6); }
class PhantomRift { static PhantomRift getInstance() { return new PhantomRift(); } boolean inRun(Player p) { return p.id == 7; } }
class PhantomKamaloka { static PhantomKamaloka getInstance() { return new PhantomKamaloka(); } boolean inRun(Player p) { return p.id == 8; } }
public class Check { Raid _raid = new Raid(), _rival; Watch _watch = new Watch();
""" + method("Raid", "boolean takesPart(") + method("Raid", "private static boolean inRaid(") + """
public static void main(String[] a) { for (int id : new int[] { 1, 2, 3, 5, 6, 7, 8 }) assert new Check().takesPart(new Player(id)) : id; assert !new Check().takesPart(new Player(4)); } }""")
        self.assertIn("hunter.isInParty() && PhantomRaid.getInstance().takesPart(hunter)", method("Meetings", "private boolean busy("))

    def test_who_comes_first(self):
        """Кто кого перебивает: чужой инвайт, праздник, смерть от заступника, пачка заступника."""
        manager = source("HunterManager")
        self.assertIn("PhantomMeetings.due(player.getName(), System.currentTimeMillis()) && !PhantomMeetings.with(player, owner)", method("HunterManager", "String clanInviteRefusal("))
        invited = method("CompanionManager", "public synchronized void onInvited(")
        self.assertLess(invited.index("PhantomMeetings.due(phantom.getName(), System.currentTimeMillis()) && !PhantomMeetings.with(phantom, requestor)"), invited.index("_companions.get(key(template.getName()))"))
        self.assertRegex(manager, r"PhantomNewYear\.getInstance\(\)\.drive\(player, now, [^;]*PhantomMeetings\.goes\(player\.getName\(\), now\)\);")
        killed = method("HunterManager", "private void onKilled(")
        self.assertIn("deserved ? grudge(player, enemy) : addGrudge(player, enemy)", killed)
        self.assertIn("if (!deserved && (!hunterEnemy", killed)
        rally = method("FriendDefence", "private void rally(")
        self.assertLess(rally.index("PhantomPartyLead.leads(hunter) || (PhantomRaid.getInstance().raidOf(hunter) != null)"), rally.index("engagePk("))
        self.assertIn("hunter.getParty().getMemberCount()", rally)
        self.assertIn("for (Player one : hunter.isInParty() ? hunter.getParty().getMembers() : List.of(hunter))", rally)
        talk = method("Meetings", "private String meeting(")
        self.assertIn("moving(mine, clock)", talk)
        # Не дождётся — ждёт ответа о другом времени и помнит, что друг предупредил.
        late = talk[talk.index("PhantomMeetingModel.tooLate(mine, arrival)"):talk.index("mine.extra = PhantomMeetingModel.extra(")]
        self.assertIn("mine.warned = true;", late)
        self.assertIn("return ask(pair, other,", late)
        drop = talk[talk.index("case DROP:"):talk.index("case CANCEL:")]
        self.assertIn("draft.late", drop)
        self.assertIn("ок, тогда как договорились", drop)
        self.assertIn("asked && !command", method("Meetings", "private String pact("))

    def test_keys(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_bytes())["configs"]["game/config/Custom/PhantomHunters.ini"]
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        for key, switch in (("HunterMeetings", "huntermeetings"), ("HunterFriendDefence", "frienddefence")):
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertEqual(config[key], "True")
            row, = [s for s in modes["switches"] if s["id"] == switch]
            self.assertEqual((row["key"], row["chronicles"]), (key, ["ct26_highfive"]))

    def test_brain(self):
        fact = brain.meeting_fact({"when": "завтра в 20:00", "place": "у гейткипера в Гиране", "state": "open"})
        self.assertIn("завтра в 20:00, у гейткипера в Гиране", fact)
        for junk in (None, "", {}, {"when": "завтра", "place": "", "state": "open"}, {"when": "завтра", "place": "тут", "state": "x"}, {"when": 5, "place": "тут", "state": "open"}):
            self.assertEqual(brain.meeting_fact(junk), "")
        kinds = set(re.findall(r'^\t\t[A-Z_]+\("(\w+)", [\d.]+, [\d.]+\)', (CORE / "PhantomRelations.java").read_text(encoding="utf8"), re.M))
        self.assertLessEqual({"meeting_kept", "meeting_missed", "defended"}, kinds)
        self.assertLessEqual({"meeting_kept", "meeting_missed", "defended"}, set(brain.REASON_RU) & set(brain.REASON_SHORT))


if __name__ == "__main__":
    unittest.main()
