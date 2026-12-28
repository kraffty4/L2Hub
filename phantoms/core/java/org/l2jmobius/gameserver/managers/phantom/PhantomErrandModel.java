// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L2Hub: поручение напарнику словами ({@link PhantomErrands}) — разбор фразы и расчёт, сколько брать денег и товара. Без мира и базы.
 */
final class PhantomErrandModel
{
	/** Больше этого за раз не поручают. */
	static final long MAX_COUNT = 1000000;

	/** Что купить. {@code NAMED} — по названию или прозвищу вещи ({@link PhantomMarketQuery#matches}). */
	enum Goods
	{
		SOULSHOT(1835, 1463, 1464, 1465, 1466, 1467),
		SPIRITSHOT(2509, 2510, 2511, 2512, 2513, 2514),
		BLESSED(3947, 3948, 3949, 3950, 3951, 3952),
		ARROW(17, 1341, 1342, 1343, 1344, 1345),
		BOLT(9632, 9633, 9634, 9635, 9636, 9637),
		HEALING,
		MANA,
		CP(5591),
		HASTE(734),
		ALACRITY(735),
		ESCAPE(736),
		RESURRECTION(737),
		NAMED;

		/** Номера вещей: по грейду (NG, D … S) или одна на все. */
		private final int[] _ids;

		Goods(int... ids)
		{
			_ids = ids;
		}

		/** @return зависит от грейда оружия */
		boolean graded()
		{
			return _ids.length > 1;
		}

		/**
		 * @param grade {@code CrystalType.getLevel()}: у S80 и S84 — заряды S
		 * @return номер вещи; 0 — выбирает {@link PhantomErrands}
		 */
		int id(int grade)
		{
			return _ids.length == 0 ? 0 : _ids[Math.clamp(grade, 0, _ids.length - 1)];
		}
	}

	/**
	 * @param sure сказано «купи» или «сгоняй»: незнакомую вещь переспросить, а не пропустить мимо ушей
	 * @param grade грейд зарядов; {@code -1} — по оружию хозяина
	 * @param name как названа вещь
	 * @param count сколько штук; 0 — не сказано
	 * @param limit дороже за штуку не брать; 0 — не сказано
	 * @param total на какую сумму; 0 — не сказано
	 * @param town часть названия города в {@code mapregion}; {@code null} — где ближе
	 */
	record Ask(boolean sure, Goods goods, int grade, String name, long count, long limit, long total, String town)
	{
	}

	enum Word
	{
		YES,
		NO,
		CANCEL,
		STATUS,
		NONE
	}

	/**
	 * @param number названное число или 0
	 * @param any «по любой», «сколько есть»
	 */
	record Reply(Word word, long number, boolean any)
	{
		/** «Нет» и «нет, 500 дорого» — отказ; «нет, давай 400» при цене 500 — торг. */
		boolean refuses(long price)
		{
			return (word == Word.NO) && ((number <= 0) || (number >= price));
		}

	}

	static final String NUM = "(\\d{1,10}(?:[.,]\\d{1,2})?)(?:\\s*(кк|kk|к|k|м|m|тыс[а-я]*|тыщ[а-я]*|лям[а-я]*))?\\b";
	private static final String COIN = "(?:\\s+(?:аден[а-я]*|adena|gold))?";
	private static final String EACH = "(?:за\\s+(?:штуку|шт|одну|один|штучку)|каждая|каждый|each|apiece|a\\s+piece|per\\s+(?:one|item|unit|shot))";
	private static final Pattern BUY = pattern("\\b(?:купи|купишь|докупи|закупи|прикупи|buy|purchase|grab)\\b");
	private static final Pattern GO = pattern("\\b(?:сгоняй|сгоняешь|сбегай|сбегаешь|сходи|слетай|метнись|смотайся|съезди|run|go|fly|hop|head)\\b");
	private static final Pattern GET = pattern("\\b(?:возьми|принеси|привези|захвати|достань|get|bring|fetch)\\b");
	private static final Pattern FOR = pattern("\\b(?:за|for)\\b");
	private static final Pattern[] LIMITS =
	{
		pattern("\\bне\\s+(?:бери|покупай)\\s+дороже\\s+(?:чем\\s+)?(?:по\\s+)?" + NUM + COIN + "(?:\\s+" + EACH + ")?"),
		pattern("\\b(?:не\\s+)?дороже\\s+(?:чем\\s+)?(?:по\\s+)?" + NUM + COIN + "(?:\\s+" + EACH + ")?(?:\\s+не\\s+(?:бери|покупай|надо))?"),
		pattern("\\b(?:по|до|максимум|макс|не\\s+больше|не\\s+выше)\\s+" + NUM + COIN + "\\s+" + EACH),
		pattern("\\b(?:no|not)\\s+more\\s+than\\s+" + NUM + COIN + "(?:\\s+" + EACH + ")?"),
		pattern("\\b(?:at|max|up\\s+to|under|below|for)\\s+" + NUM + COIN + "\\s+" + EACH),
		pattern("\\b(?:по|до|at|max|up\\s+to|under|below)\\s+" + NUM + COIN)
	};
	private static final Pattern[] TOTALS =
	{
		pattern("\\b(?:потрать|трать)\\s+(?:не\\s+больше\\s+|максимум\\s+|до\\s+)?" + NUM + COIN),
		pattern("\\bна\\s+(?:все\\s+)?" + NUM + COIN),
		pattern("\\b(?:spend|worth)\\s+(?:up\\s+to\\s+|no\\s+more\\s+than\\s+)?" + NUM + COIN),
		pattern("\\bfor\\s+" + NUM + COIN + "\\s+(?:total|in\\s+total|in\\s+all)\\b")
	};
	private static final Pattern FIRST = pattern("^" + NUM + "\\s+(.+)$");
	private static final Pattern LAST = pattern("^(.+?)\\s+[xх]?" + NUM + "$");
	/** Число в ответе; время («через 5 минут», «1.5 часа») — не оно. */
	private static final Pattern NUMBER = pattern("(?<![\\p{L}\\d])" + NUM + "(?![.,]\\d|\\s*(?:минут[а-я]*|мин|час[а-я]*|ч|сек[а-я]*|minutes?|mins?|hours?|h|sec[a-z]*)\\b)");
	/** Слова между делом: к товару не относятся. */
	private static final Pattern FILLER = pattern("\\b(?:мне|нам|себе|плиз|плз|пж|пожалуйста|там|тут|еще|и|штук[а-я]*|шт|pls|please|me|us|some|more|there|and|pcs|pieces)\\b");
	private static final Pattern GRADE = pattern("(?:^|\\s)(ng|no\\s+grade|нг|без\\s+грейда|ноу\\s*грейд|[dд]|[cс]|[bбв]|[aа]|s)(?:[\\s-]*(?:грейд[а-я]*|grade|gr|г))?(?=\\s|$)");
	private static final Map<Pattern, String> TOWNS = new LinkedHashMap<>();
	/** Город в любой фразе ({@link #town}): с предлогом и без. */
	private static final Map<Pattern, String> TOWNS_AT = new LinkedHashMap<>();
	private static final Map<Pattern, String> TOWNS_BARE = new LinkedHashMap<>();
	/** Без предлога это чаще адена, год, руна, персонаж или телепорт, а не город. */
	private static final Pattern VAGUE_TOWN = pattern("аден[а-я]*|год|рун[а-я]*|гном[а-я]*|хантер[а-я]*|hunters?|порт[а-я]*");
	/** Как город называть вслух: в {@code mapregion} имена английские. */
	private static final Map<String, String> SPOKEN = Map.ofEntries(Map.entry("giran habor", "порту Гирана"), Map.entry("giran castle", "Гиране"), Map.entry("aden castle", "Адене"), Map.entry("oren castle", "Орене"), Map.entry("dion castle", "Дионе"), Map.entry("gludio castle", "Глудио"), Map.entry("gludin castle", "Глудине"), Map.entry("goddard", "Годдарде"), Map.entry("rune", "Руне"), Map.entry("schuttgart", "Шутгарте"), Map.entry("heine", "Хейне"), Map.entry("hunters", "деревне охотников"), Map.entry("floran", "Флоране"), Map.entry("dwarven", "деревне гномов"));
	private static final Map<Pattern, Goods> WARES = new LinkedHashMap<>();
	private static final Map<Pattern, String> WORDS = new LinkedHashMap<>();
	private static final Pattern CANCEL = pattern("^(?:отмена|отмени|отменить|отбой|вернись|возвращайся|не\\s+надо|забей|cancel|abort|come\\s+back|never\\s*mind|forget\\s+it)\\b");
	private static final Pattern YES = pattern("^(?:да|ага|угу|ок|окей|бери|берем|давай|покупай|норм|yes|yep|yeah|ok|okay|sure|buy|take\\s+it|go\\s+ahead)\\b");
	/** «Не дороже 500» — предел, а не отказ. */
	private static final Pattern CAP = pattern("^(?:не\\s+(?:дороже|больше|более|выше)|no\\s+more)\\b");
	private static final Pattern NO = pattern("^(?:нет|не|неа|дорого|no|nope|nah|don'?t|too\\s+(?:much|expensive))\\b");
	private static final Pattern STATUS = pattern("^(?:ну\\s+)?(?:как\\s+(?:там|дела\\s+с)\\s+(?:поручени[а-я]*|покупк[а-я]*|заказ[а-я]*)|(?:ты\\s+)?где\\s+ты|ты\\s+где|купил[а]?|(?:что|че|чё)\\s+(?:там\\s+)?с\\s+(?:поручени[а-я]*|покупк[а-я]*|заказ[а-я]*)|where\\s+are\\s+you|did\\s+you\\s+(?:buy|get)\\s+it|got\\s+it|errand|how\\s+is\\s+the\\s+errand)\\b");
	private static final Pattern ANY = pattern("\\b(?:по\\s+любой|любая|неважно|пофиг|сколько\\s+(?:есть|просят|стоит)|по\\s+рынку|как\\s+обычно|any(?:\\s+price)?|whatever|as\\s+usual)\\b");
	static
	{
		TOWNS.put(pattern("(?:гавань|порт)[а-я]*(?:\\s+гиран[а-я]*)?|giran\\s+harbou?r"), "giran habor");
		TOWNS.put(pattern("гиран[а-я]*|giran"), "giran castle");
		TOWNS.put(pattern("аден|адене|адена|aden"), "aden castle");
		TOWNS.put(pattern("орен[а-я]*|oren"), "oren castle");
		TOWNS.put(pattern("дион[а-я]*|dion"), "dion castle");
		TOWNS.put(pattern("глудио|gludio"), "gludio castle");
		TOWNS.put(pattern("глудин[а-я]*|gludin"), "gludin castle");
		TOWNS.put(pattern("год+ард[а-я]*|год|goddard"), "goddard");
		TOWNS.put(pattern("рун[а-я]*|rune"), "rune");
		TOWNS.put(pattern("шут+г?арт[а-я]*|schuttgart"), "schuttgart");
		TOWNS.put(pattern("хейн[а-я]*|хайн[а-я]*|heine"), "heine");
		TOWNS.put(pattern("хантер[а-я]*|деревн[а-я]*\\s+охотник[а-я]*|hunters?(?:\\s+village)?"), "hunters");
		TOWNS.put(pattern("флоран[а-я]*|floran"), "floran");
		TOWNS.put(pattern("гном[а-я]*(?:\\s+деревн[а-я]*)?|деревн[а-я]*\\s+гномов|dwarven(?:\\s+village)?"), "dwarven");
		TOWNS.forEach((town, name) ->
		{
			TOWNS_AT.put(pattern("(?<![\\p{L}\\d])(?:в|во|до|у|к|на|возле|около|рядом\\s+с|to|in|at|near|by)\\s+(?:город[а-я]*\\s+|town\\s+of\\s+)?(?:" + town.pattern() + ")(?![\\p{L}\\d])"), name);
			TOWNS_BARE.put(pattern("(?<![\\p{L}\\d])(?:" + town.pattern() + ")(?![\\p{L}\\d])"), name);
		});

		WARES.put(pattern("(?:мана|манн?ых|маны|мп|mana|mp)\\s+(?:бан(?:ок|ки|ка|ку)|зелий|potions?|pots?|drugs?)|(?:бан(?:ок|ки|ка|ку)|зелий)\\s+(?:маны|мп)"), Goods.MANA);
		WARES.put(pattern("(?:цп|cp)\\s+(?:бан(?:ок|ки|ка|ку)|зелий|potions?|pots?)|(?:бан(?:ок|ки|ка|ку)|зелий)\\s+цп"), Goods.CP);
		WARES.put(pattern("хаст[а-я]*|зели[а-я]*\\s+скорости|haste(?:\\s+(?:potions?|pots?))?"), Goods.HASTE);
		WARES.put(pattern("зели[а-я]*\\s+(?:атаки|проворства)|alacrity(?:\\s+(?:potions?|pots?))?"), Goods.ALACRITY);
		WARES.put(pattern("(?:(?:хп|hp)\\s+)?(?:бан(?:ок|ки|ка|ку)|хил(?:ок|ки|ка|ку))(?:\\s+(?:хп|hp))?|(?:healing|heal|health|hp)\\s+(?:potions?|pots?)"), Goods.HEALING);
		WARES.put(pattern("бсс|бсп|bss|bsps?|(?:блесс?[а-я]*|благословленн[а-я]*)\\s+(?:спирит[а-я]*|сп)|blessed\\s+spirit\\s*shots?"), Goods.BLESSED);
		WARES.put(pattern("спирит[а-я]*|сп(?:сок|ски)|spirit\\s*shots?|sps"), Goods.SPIRITSHOT);
		WARES.put(pattern("сос(?:ы|ов|ок|ки|ку|ка)?|соул[а-я]*|сс|soul\\s*shots?|ss"), Goods.SOULSHOT);
		WARES.put(pattern("стрел[а-я]*|arrows?"), Goods.ARROW);
		WARES.put(pattern("болт[а-я]*|bolts?"), Goods.BOLT);
		WARES.put(pattern("сое|со[еэ]ш(?:ек|ки|ка|ку)|свит[а-я]*\\s+(?:возврат[а-я]*|телепорт[а-я]*|побег[а-я]*|тп)|soes?|scrolls?\\s+(?:of\\s+)?escape"), Goods.ESCAPE);
		WARES.put(pattern("свит[а-я]*\\s+(?:рес[а-я]*|воскрешени[а-я]*)|рес\\s+свит[а-я]*|(?:res|rez)\\s+scrolls?|scrolls?\\s+(?:of\\s+)?res(?:urrection)?"), Goods.RESURRECTION);

		WORDS.put(pattern("\\bпар[уа]\\s+сотен\\b"), "200");
		WORDS.put(pattern("\\bпар[уа]\\s+(?:тысяч|тыщ)\\b"), "2000");
		WORDS.put(pattern("\\b(?:полтыщи|пятьсот)\\b"), "500");
		WORDS.put(pattern("\\b(?:сотню|сотка|сотку|сто)\\b"), "100");
		WORDS.put(pattern("\\b(?:тысячу|тыщу|косарь)\\b"), "1000");
	}

	private PhantomErrandModel()
	{
	}

	private static Pattern pattern(String regex)
	{
		return Pattern.compile(regex, Pattern.UNICODE_CHARACTER_CLASS);
	}

	/** Строчные, без лишних знаков; «5 000» и «5,000» — одно число, «20-40 100к» — нет. */
	static String clean(String text, Collection<String> names)
	{
		String line = text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("(?<=\\d)(?<!\\d[-–]\\d{1,3})[ ,.'](?=\\d{3}(?!\\d))", "").replaceAll("(?<!\\d)[.,]|[.,](?!\\d)|[^\\p{L}\\d\\s.,'-]", " ").replaceAll("\\s+", " ").strip();
		for (String name : names)
		{
			line = line.replaceAll("(?<![\\p{L}\\d])" + Pattern.quote(name.toLowerCase(Locale.ROOT).replace('ё', 'е')) + "(?![\\p{L}\\d])", " ");
		}
		return line.replaceAll("\\s+", " ").strip();
	}

	static long number(String digits, String suffix)
	{
		final double value = Double.parseDouble(digits.replace(',', '.'));
		final double scale = suffix == null ? 1 : switch (suffix.charAt(0))
		{
			case 'к', 'k' -> suffix.length() > 1 ? 1e6 : 1e3;
			case 'т' -> 1e3;
			default -> 1e6;
		};
		return Math.round(value * scale);
	}

	/**
	 * @param names как зовут напарника: имя в начале или в конце фразы — обращение, а не товар
	 * @return поручение или {@code null} — сказано о другом
	 */
	static Ask parse(String text, Collection<String> names)
	{
		if ((text == null) || (text.length() > 200))
		{
			return null;
		}
		String line = clean(text, names);
		for (Map.Entry<Pattern, String> word : WORDS.entrySet())
		{
			line = word.getKey().matcher(line).replaceAll(word.getValue());
		}
		final boolean buys = BUY.matcher(line).find();
		final boolean goes = GO.matcher(line).find();
		if (!buys && !goes && !GET.matcher(line).find())
		{
			return null;
		}

		long total = 0;
		for (Pattern pattern : TOTALS)
		{
			final Matcher matcher = pattern.matcher(line);
			if ((total == 0) && matcher.find())
			{
				total = number(matcher.group(1), matcher.group(2));
				line = cut(line, matcher);
			}
		}
		long limit = 0;
		for (Pattern pattern : LIMITS)
		{
			final Matcher matcher = pattern.matcher(line);
			if ((limit == 0) && matcher.find())
			{
				limit = number(matcher.group(1), matcher.group(2));
				line = cut(line, matcher);
			}
		}
		String town = null;
		for (Map.Entry<Pattern, String> entry : TOWNS.entrySet())
		{
			final Matcher matcher = pattern("\\b(?:в|во|до|из|to|in|from|at)\\s+(?:город[а-я]*\\s+)?(?:" + entry.getKey().pattern() + ")(?=\\s|$)").matcher(line);
			if (matcher.find())
			{
				town = entry.getValue();
				line = cut(line, matcher);
				break;
			}
		}

		// Товар — после последнего глагола покупки, а у «сгоняй» — после «за».
		int from = -1;
		for (Pattern verb : new Pattern[] { BUY, GET })
		{
			final Matcher matcher = verb.matcher(line);
			while ((from < 0) && matcher.find())
			{
				from = matcher.end();
			}
		}
		if (from < 0)
		{
			final Matcher go = GO.matcher(line);
			final Matcher what = FOR.matcher(line);
			if (!go.find() || !what.find(go.end()))
			{
				return null;
			}
			from = what.end();
		}
		String body = FILLER.matcher(line.substring(from)).replaceAll(" ").replaceAll("[.,'](?=\\s|$)", " ").replaceAll("\\s+", " ").strip();
		long count = 0;
		final Matcher first = FIRST.matcher(body);
		final Matcher last = LAST.matcher(body);
		if (first.matches())
		{
			count = number(first.group(1), first.group(2));
			body = first.group(3);
		}
		else if (last.matches())
		{
			count = number(last.group(2), last.group(3));
			body = last.group(1);
		}
		body = body.replaceFirst("^(?:of|the)\\s+", "").strip();
		if (body.isEmpty() || (count > MAX_COUNT))
		{
			return null;
		}
		final boolean sure = buys || goes;
		for (Map.Entry<Pattern, Goods> entry : WARES.entrySet())
		{
			final Matcher matcher = pattern("(?<![\\p{L}\\d])(?:" + entry.getKey().pattern() + ")(?![\\p{L}\\d])").matcher(body);
			if (!matcher.find())
			{
				continue;
			}
			String rest = cut(body, matcher);
			int grade = -1;
			final Matcher letter = GRADE.matcher(rest);
			if (entry.getValue().graded() && letter.find())
			{
				grade = switch (letter.group(1).charAt(0))
				{
					case 'd', 'д' -> 1;
					case 'c', 'с' -> 2;
					// «без грейда» начинается с той же буквы, что и «б».
					case 'b', 'в', 'б' -> letter.group(1).length() > 1 ? 0 : 3;
					case 'a', 'а' -> 4;
					case 's' -> 5;
					default -> 0;
				};
				rest = cut(rest, letter);
			}
			if (rest.isEmpty())
			{
				return new Ask(sure, entry.getValue(), grade, body, count, limit, total, town);
			}
		}
		return new Ask(sure, Goods.NAMED, -1, body, count, limit, total, town);
	}

	/**
	 * @param line фраза после чистки: строчные, без «ё»
	 * @return город, о котором речь, — часть его названия в {@code mapregion}; {@code null} — не назван
	 */
	static String town(String line)
	{
		for (Map.Entry<Pattern, String> entry : TOWNS_AT.entrySet())
		{
			if (entry.getKey().matcher(line).find())
			{
				return entry.getValue();
			}
		}
		for (Map.Entry<Pattern, String> entry : TOWNS_BARE.entrySet())
		{
			final Matcher matcher = entry.getKey().matcher(line);
			if (matcher.find() && (!VAGUE_TOWN.matcher(matcher.group()).matches() || matcher.group().equals(line)))
			{
				return entry.getValue();
			}
		}
		return null;
	}

	/** @return «Гиране» — после «в»; незнакомый город — как в игре */
	static String spoken(String town)
	{
		final String key = town.toLowerCase(Locale.ROOT);
		return SPOKEN.entrySet().stream().filter(entry -> key.contains(entry.getKey())).map(Map.Entry::getValue).findFirst().orElse(town);
	}

	static String cut(String line, Matcher matcher)
	{
		return (line.substring(0, matcher.start()) + " " + line.substring(matcher.end())).replaceAll("\\s+", " ").strip();
	}

	/** Ответ на вопрос напарника, отмена или «как там?». */
	static Reply reply(String text, Collection<String> names)
	{
		final String line = (text == null) || (text.length() > 120) ? "" : clean(text, names);
		if (CANCEL.matcher(line).find())
		{
			return new Reply(Word.CANCEL, 0, false);
		}
		if (STATUS.matcher(line).find())
		{
			return new Reply(Word.STATUS, 0, false);
		}
		final Matcher matcher = NUMBER.matcher(line);
		final long number = matcher.find() ? number(matcher.group(1), matcher.group(2)) : 0;
		final Word word = CAP.matcher(line).find() ? Word.NONE : NO.matcher(line).find() ? Word.NO : YES.matcher(line).find() ? Word.YES : Word.NONE;
		return new Reply(word, number, ANY.matcher(line).find());
	}

	// ---------- Деньги ----------

	/**
	 * Сколько взять у хозяина вперёд.
	 * @return 0 — ещё нечего считать: не сказано сколько или по чём; {@code -1} — слишком много
	 */
	static long advance(long count, long limit, long total)
	{
		if ((count > 0) && (limit > 0))
		{
			if (limit > (Long.MAX_VALUE / count))
			{
				return -1;
			}
			return total > 0 ? Math.min(total, count * limit) : count * limit;
		}
		return total;
	}

	/** Сколько штук выйдет на эти деньги; не больше, чем просили. */
	static long affordable(long count, long price, long money)
	{
		final long fits = price <= 0 ? 0 : money / price;
		return Math.min(MAX_COUNT, count > 0 ? Math.min(count, fits) : fits);
	}
}