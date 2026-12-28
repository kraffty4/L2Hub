// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L2Hub: роли в пати словами (docs/PHANTOMS.md, «Роли в пати»). Кого просят в крике («нужен свс», «лфм пп бд», «без хила»), кто под это подходит и как роль зовут в чате.
 * <p>
 * Без сервера: класс — имя {@code PlayerClass}, роль — имя {@code PhantomTemplate.Role}. Того же, но про живых и пешек в мире, — {@link PhantomRoles}.
 */
final class PhantomPartyRoles
{
	/** Слово целиком: до и после не буква. */
	private static final String START = "(?<![\\p{L}])";
	private static final String END = "(?![\\p{L}])";

	/**
	 * Кого можно попросить. Порядок важен: «шилен найт» — танк, а не «шилен», «оверлорд» — раньше «шамана».
	 */
	enum Part
	{
		SHILLIEN_KNIGHT("TANK", true, "шк", "sk", "SHILLIEN_KNIGHT|SHILLIEN_TEMPLAR", "шил+[иеэ]+н\\p{L}*\\s+(?:най?т\\p{L}*|рыцар\\p{L}*)|shillien\\s+knights?", "ск|sk"),
		TEMPLE_KNIGHT("TANK", true, "тк", "tk", "TEMPLE_KNIGHT|EVA_TEMPLAR", "темпл\\p{L}*\\s+най?т\\p{L}*|temple\\s+knights?", "тк|tk"),
		DARK_AVENGER("TANK", true, "да", "da", "DARK_AVENGER|HELL_KNIGHT", "дарк\\s*авенджер\\p{L}*|dark\\s*avengers?|дав", "да|da"),
		PALADIN("TANK", true, "паладин", "paladin", "PALADIN|PHOENIX_KNIGHT", "паладин\\p{L}*|paladins?|pal", null),
		TANK("TANK", true, "танк", "tank", null, "танк\\p{L}*|tank\\p{L}*", null),

		PROPHET("BUFFER", false, "пп", "pp", "PROPHET|HIEROPHANT", "профет\\p{L}*|пророк\\p{L}*|хиерофант\\p{L}*|иерофант\\p{L}*|prophets?|hierophants?", "пп|pp"),
		SINGER("BUFFER", false, "свс", "sws", "SWORD_?SINGER|SWORD_MUSE", "свс\\p{L}{0,2}|sws|пев(?:ец|ца|цу|цов|цы|цом)|певиц\\p{L}*|сонгер\\p{L}*|свордсингер\\p{L}*|sword\\s*singers?|sword\\s+muses?|singers?", null),
		DANCER("BUFFER", false, "бд", "bd", "BLADE_?DANCER|SPECTRAL_DANCER", "танцор\\p{L}*|танцовщи\\p{L}*|д[эе]нсер\\p{L}*|бл[эе]йд\\s*д[эеа]нсер\\p{L}*|blade\\s*dancers?|spectral\\s+dancers?|dancers?", "бд|bd"),
		OVERLORD("BUFFER", false, "ол", "ol", "OVERLORD|DOMINATOR", "оверлорд\\p{L}*|доминатор\\p{L}*|overlords?|dominators?", "ол|ol|овер|овера|оверов"),
		WARCRYER("BUFFER", false, "вк", "wc", "WARCRYER|DOOMCRYER", "вар\\s*кра[йе]\\p{L}*|думкра[йе]\\p{L}*|war\\s*cr(?:yer|ier)s?|doom\\s*cr(?:yer|ier)s?", "вк|wc"),
		SHAMAN("BUFFER", false, "шаман", "shaman", "OVERLORD|DOMINATOR|WARCRYER|DOOMCRYER|ORC_SHAMAN", "шаман(?!ск)\\p{L}*|shamans?", null),
		BUFFER("BUFFER", true, "бафер", "buffer", null, "баф+ер\\p{L}*|buff?ers?", null),

		ELDER("HEALER", true, "ее", "ee", "ELDER|EVA_SAINT", "эльв\\p{L}*\\s+элдер\\p{L}*|elven\\s+elders?", "ее|ee"),
		SHILLIEN_ELDER("HEALER", true, "се", "se", "SHILLIEN_ELDER|SHILLIEN_SAINT", "шил+[иеэ]+н\\p{L}*(?:\\s+[эе]лдер\\p{L}*)?|shillien\\s+elders?", "se"),
		BISHOP("HEALER", true, "биш", "bishop", "BISHOP|CARDINAL", "биш\\p{L}*|bish\\p{L}*|епископ\\p{L}*|кардинал\\p{L}*|бп|bp", null),
		HEALER("HEALER", true, "хил", "healer", null, "хил(?!к|пот|ый|ая|ое|ые|ого|ому|ым)\\p{L}*|heal(?!ing|th)\\p{L}*", null),
		/** Хилер, а нет его — баффер. */
		SUPPORT("HEALER|BUFFER", true, "саппорт", "support", null, "сап+орт\\p{L}*|support\\p{L}*", null),

		SOUL_BREAKER("DAMAGE", false, "соулбрейкер", "soulbreaker", "(?:MALE_|FEMALE_)?SOUL_?(?:BREAKER|HOUND)", "соул\\s*бр[еэ]й?кер\\p{L}*|соул\\s*хаунд\\p{L}*|soul\\s*breakers?|soul\\s*hounds?", "сб|sb"),
		NECROMANCER("DAMAGE", false, "некр", "necro", "NECROMANCER|SOULTAKER", null, "некр|некра|некров|некромант\\p{L}{0,3}|necro|necros|necromancers?"),
		SUMMONER("DAMAGE", false, "суммонер", "summoner", "WARLOCK|ARCANA_LORD|ELEMENTAL_SUMMONER|ELEMENTAL_MASTER|PHANTOM_SUMMONER|SPECTRAL_MASTER", null, "с[уа]м+онер\\p{L}{0,2}|summoners?|призывател\\p{L}{1,2}"),
		GLADIATOR("DAMAGE", false, "глад", "gladiator", "GLADIATOR|DUELIST", null, "глад|глада|гладов|гладиатор\\p{L}{0,2}|дуэлист\\p{L}{0,2}|gladiators?|duelists?"),
		WARLORD("DAMAGE", false, "варлорд", "warlord", "WARLORD|DREADNOUGHT", null, "варлорд\\p{L}{0,2}|дредноут\\p{L}{0,2}|warlords?|dreadnoughts?"),
		DESTROYER("DAMAGE", false, "дестр", "destroyer", "DESTROYER|TITAN", null, "дестр|дестра|дестров|дестроер\\p{L}{0,2}|destroyers?|destro"),
		TYRANT("DAMAGE", false, "тиран", "tyrant", "TYRANT|GRAND_KHAVATARI", null, "тиран\\p{L}{0,2}|tyrants?"),
		ARCHER("DAMAGE", true, "лук", "archer", "HAWKEYE|SAGITTARIUS|SILVER_RANGER|MOONLIGHT_SENTINEL|PHANTOM_RANGER|GHOST_SENTINEL|ARBALESTER|TRICKSTER|SOUL_RANGER", "лучник\\p{L}*|archer\\p{L}*|лук|лука|луки|луков", null),
		DAGGER("DAMAGE", true, "даггер", "dagger", "TREASURE_HUNTER|ADVENTURER|PLAINS_WALKER|WIND_RIDER|ABYSS_WALKER|GHOST_HUNTER", "даг+ер\\p{L}*|dagger\\p{L}*", null),
		MAGE("DAMAGE", true, "маг", "mage", "WIZARD|SORCERER|ARCHMAGE|NECROMANCER|SOULTAKER|ELVEN_WIZARD|SPELLSINGER|MYSTIC_MUSE|DARK_WIZARD|SPELLHOWLER|STORM_SCREAMER", "маг|мага|маги|магов|mage|нюкер\\p{L}*|nuker\\p{L}*", null),
		DAMAGE("DAMAGE", true, "дд", "dd", null, "дамаг\\p{L}*|damage\\p{L}*|дд|dd|dps", null);

		/** Роли, которые под просьбу годятся. */
		private final List<String> _roles;
		/** Нет такого класса — подойдёт любой этой роли. */
		private final boolean _loose;
		private final String _ru;
		private final String _en;
		private final Pattern _classes;
		private final String _words;
		private final String _codes;
		private final Pattern _plain;
		private final Pattern _code;

		Part(String roles, boolean loose, String ru, String en, String classes, String words, String codes)
		{
			_roles = List.of(roles.split("\\|"));
			_loose = loose;
			_ru = ru;
			_en = en;
			_classes = classes == null ? null : Pattern.compile(classes);
			_words = words;
			_codes = codes;
			_plain = compile(words);
			_code = compile(codes);
		}

		/** Своё, а не {@link PhantomPartyRoles#pattern}: перечисление могут тронуть раньше класса, и тогда {@link #ANY} собиралась бы по пустому списку. */
		private static Pattern compile(String words)
		{
			return words == null ? null : Pattern.compile(START + "(?:" + words + ")" + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
		}

		String ru()
		{
			return _ru;
		}

		String en()
		{
			return _en;
		}

		/** Своё имя у ветки есть: это не просто «хил» или «дд». */
		boolean named()
		{
			return _classes != null;
		}

		/** Лечит или бафает. */
		boolean supports()
		{
			return _roles.contains("BUFFER") || _roles.contains("HEALER");
		}

		/** Саппорт этой ветки: у кого бафы, а не хил. */
		boolean buffs()
		{
			return _roles.contains("BUFFER") && !_roles.contains("HEALER");
		}
	}

	/** Любая роль словом, для правил «X не нужен» и «кому нужен X». */
	static final String ANY = any();
	/** Несколько ролей: «хил и танк». Запятая не соединяет: «без бд, свс» просит свс. */
	private static final String LIST = START + ANY + END + "(?:\\s*(?:/|\\+|\\bи\\b|\\bили\\b|\\bни\\b|\\band\\b|\\bor\\b)\\s*" + START + ANY + END + "(?!\\s+(?:нужен|нужна|нужны|need)))*";

	// Роль вычеркнута: «не нужен хил», «хилов не надо», «без бд», «no healer», «хил есть». «Без хила никуда» и «хил есть?» — наоборот.
	private static final Pattern NOT_NEEDED = pattern(START + "(?:"
		+ "(?:не|ни)\\s+(?:(?:нужен|нужна|нужны|нужно|надо|ищу|ищем|бер[её]м|беру|возьм[её]м|возьму|требу\\p{L}*)\\s+)?" + LIST
		+ "|" + LIST + "\\s+(?:уже\\s+|нам\\s+|больше\\s+)?не\\s+(?:нужен|нужна|нужны|нужно|надо|бер[её]м|беру|требу\\p{L}*)"
		+ "|(?:без|кроме)\\s+" + LIST + "(?!\\s+(?:не|ни|никуда|никак|скучно|тяжело|тяжко|плохо|туго|сложно|грустно|hard)" + END + ")"
		+ "|(?:no\\s+need\\s+(?:for|in)|do(?:n'?t|\\s+not)\\s+need|no|not|without|except|w/o)\\s+(?:an?\\s+|any\\s+)?" + LIST
		+ "|" + LIST + "\\s+(?:is\\s+)?not\\s+needed"
		+ "|" + LIST + "\\s+(?:у\\s+нас\\s+)?(?:уже\\s+)?есть" + END + "(?!\\s*\\?|\\s+(?:мест|слот))"
		+ "|(?:уже\\s+|у\\s+нас\\s+)есть\\s+" + LIST + "(?!\\s*\\?)"
		+ "|(?:we\\s+(?:have|got)|already\\s+(?:have|got))\\s+(?:an?\\s+)?" + LIST
		+ ")" + END);
	/** Ищет пати себе: «ищу пати», «нужна пати», «lfp». */
	private static final Pattern SELF = pattern(START + "(?:(?:ищ(?:у|ет|ем)|нужна|нужно)\\s+(?:себе\\s+|мне\\s+|какую-нибудь\\s+|любую\\s+)?(?:пати|пт|party|pt|группу|группа)|лфп|lfp|(?:need|lf|looking\\s+for)\\s+(?:an?\\s+)?(?:party|pt|group)|возьмите|примите)" + END);
	/** Назвал себя: «я пп», «мы пп и свс», «хил ищет». Это не те, кого ждут. */
	private static final Pattern SUBJECT = pattern(START + "(?:(?:я|мы|i|i'?m|i\\s+am|we|we'?re|we\\s+are)\\s+" + LIST + "|" + LIST + "(?:\\s+\\d+\\S*)?\\s+(?=ищ(?:у|ем|ет|ут)" + END + "))");
	/** А это уже просьба о людях, даже рядом с «ищу пати». */
	private static final Pattern NEEDS = pattern(START + "(?:нужен|нужна|нужны|нужно|need|лфм|lfm|ищ(?:у|ем|ут|ет)|возьму|возьм[её]м|бер[её]м|добер[её]м)" + END);

	/** Место уже разобранной роли в строке. */
	private static final char TAKEN = '\u2022';
	/** Явный сбор пати. */
	private static final Pattern GATHER = pattern(START + "(?:лфм|lfm|lf\\d|лф\\d|го\\s+(?:в|на)" + END + "|кто\\s+в\\s+пати|в\\s+пати\\s+к" + END + "|(?:собира|набира|добира)\\p{L}*|сбор" + END + ")");
	/** Рейд: туда зовут пати, а не нанимают. */
	private static final Pattern RAID = pattern("(?<!\\p{L})\\d*(?:рб|rb|рейд\\p{L}*|raids?|босс\\p{L}*|boss|эпик\\p{L}*|epic)" + END);
	/** Просьба о людях: роль ищется после неё, если между ними не другой предмет просьбы. */
	private static final Pattern CALL = pattern(START + "(?:нужен|нужна|нужны|нужно|ищу|ищем|ищет|ищут|need|lf|возьму|возьм[её]м|бер[её]м|найму|нанимаю|hire|hiring|лфм|lfm|lf\\d|лф\\d|го\\s+(?:в|на)|кто\\s+в\\s+пати|в\\s+пати\\s+к|(?:собира|набира|добира)\\p{L}*|сбор)" + END);
	private static final Pattern WORD = pattern("\\p{L}+");
	/** Слова, которые просьбу не меняют. */
	private static final Pattern FILLER = pattern("и|или|а|но|ещ[её]|нам|мне|нас|срочно|очень|норм|люб\\p{L}*|один|одна|одного|два|две|пара|пару|в|на|до|пати|пт|кач|фарм|спот|рб|рейд|люди|людей|and|or|an?|one|for|party|pt|also|still|people|(?!мо|сво|тво|нов|чуж)\\p{L}{2,}(?:ый|ий|ой|ые|ие|его|ого)");
	/** Просят вот это, а роль названа к слову: «нужен совет хилу», «ищу клан, свс 60», «нужна профа певца». */
	private static final String THINGS = "убить|завалить|kill|совет\\p{L}*|гайд\\p{L}*|помощ\\p{L}*|help|инф\\p{L}*|info|квест\\p{L}*|quests?|проф[аыуе]|клан\\p{L}*|clan|кп|cp|конст\\p{L}*|учител\\p{L}*|тренер\\p{L}*|мастер\\p{L}*|ник|сп|опыт\\p{L}*|магазин\\p{L}*|лавк\\p{L}*|моб\\p{L}*|баф+(?:ы|ов|а)?|buffs?|песн\\p{L}*|танцы|"
		+ "сет|сета|сеты|set|роб\\p{L}*|robes?|книг\\p{L}*|books?|свит\\p{L}*|scrolls?|рецепт\\p{L}*|recipes?|меч\\p{L}*|дуал\\p{L}*|посох\\p{L}*|staff|пушк\\p{L}*|пух\\p{L}*|биж\\p{L}*|шмот\\p{L}*|gear|оруж\\p{L}*|weapons?|армор\\p{L}*|armou?r|пот|поты|потов|potions?|банк\\p{L}*|скил+\\p{L}*|skills?|сервер\\p{L}*|server";
	private static final Pattern THING = pattern(THINGS);
	/** Сразу после роли — вещь или занятие: «маг лавка», «хил поты», «лук ц грейда». */
	private static final Pattern THING_AFTER = pattern("^\\s+(?:(?:\\p{L}\\s+)?грейд\\p{L}*|" + THINGS + ")" + END);
	/** Перед сокращением предлог или «мой»: «пишите в вк», «на сб», «my bd». «В пати пп» сюда не попадает. */
	private static final Pattern NOT_A_ROLE_BEFORE = pattern(START + "(?:на|в|во|до|из|с|со|к|от|по|через|про|мо[йяеё]|сво[йяеё]|наш\\p{L}?|админ\\p{L}*|групп\\p{L}*|скин\\p{L}*|кин\\p{L}*|in|on|at|my|the|via|to|from)\\s+$");
	/** После сокращения явно не роль: «sb to help», «вк.com», «бд не важен». */
	private static final Pattern NOT_A_ROLE_AFTER = pattern("^(?:[.:@]\\s*\\p{L}|\\s+(?:to|who|that|else|with|sells?|selling|групп\\p{L}*|group|id|айди|котор\\p{L}*|не(?!\\s+(?:хватает|доста[её]т)))" + END + ")");
	/** Обычные слова, которые бывают и ролью: «да», «так как», «сколько», «её», somebody. */
	private static final Pattern WEAK = pattern("да|da|тк|tk|ск|sk|сб|sb|ее|ee|se");
	/** Ролью они бывают, только если дальше ничего или понятное продолжение. */
	private static final Pattern WEAK_AFTER;
	/** «Да,» между запятыми — согласие. */
	private static final Pattern YES = pattern(",\\s*$");
	/** Somebody от соулбрейкера отличает уровень или другая роль рядом. */
	private static final Pattern NEAR_BEFORE = pattern("[\\d" + TAKEN + "](?:[\\s,/+&]|и" + END + "|and" + END + ")*$");
	private static final Pattern NEAR_AFTER = pattern("^(?:[\\s,/+&]|" + START + "(?:и|and)" + END + ")*[\\d" + TAKEN + "]");
	/** Столько незнакомых слов между просьбой и ролью ещё не меняют смысл: «нужен в крумы бафер». */
	private static final int STRANGERS = 2;

	private PhantomPartyRoles()
	{
	}

	private static Pattern pattern(String regex)
	{
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	}

	private static String any()
	{
		final StringBuilder sb = new StringBuilder("(?:");
		for (Part part : Part.values())
		{
			for (String words : new String[]
			{
				part._words,
				part._codes
			})
			{
				if (words != null)
				{
					sb.append(sb.length() > 3 ? "|" : "").append(words);
				}
			}
		}
		return sb.append(')').toString();
	}

	// ---------- Кого просят ----------

	/**
	 * @return крик без вычеркнутых ролей: «хил не нужен», «без бд», «танк есть»
	 */
	static String requested(String text)
	{
		return NOT_NEEDED.matcher(text).replaceAll(" , ");
	}

	/**
	 * @return роли, которые в крике вычеркнуты
	 */
	static List<Part> rejected(String text)
	{
		final List<Part> parts = new ArrayList<>();
		final Matcher matcher = NOT_NEEDED.matcher(text);
		while (matcher.find())
		{
			for (Part part : find(matcher.group(), true))
			{
				if (!parts.contains(part))
				{
					parts.add(part);
				}
			}
		}
		return parts;
	}

	/**
	 * Кого зовёт крик о пати. Полное слово («профет», «танцор») — роль в любом месте; сокращение, которое бывает и другим словом («вк», «бд», «сб», «ол»), — только там, где просят людей.
	 * @param text крик, вычеркнутые роли снимаются здесь же
	 * @return роли в том порядке, как названы; пусто — роли не названы
	 */
	static List<Part> wants(String text)
	{
		if (text == null)
		{
			return List.of();
		}
		String line = requested(text);
		// «Пп 52 ищу пати», «нужна пати, бд 45» — это он сам пп и бд: люди нужны любые.
		if (SELF.matcher(line).find())
		{
			line = SELF.matcher(line).replaceAll(" , ");
			if (!NEEDS.matcher(line).find())
			{
				return List.of();
			}
		}
		return find(SUBJECT.matcher(line).replaceAll(" , "), false);
	}

	/** Явный сбор пати: «лфм», «собираем», «го в пати», поход на РБ. Наймом это не бывает. */
	static boolean gathers(String text)
	{
		return GATHER.matcher(text).find() || RAID.matcher(text).find();
	}

	/**
	 * Кого нанимают: единственный саппорт, названный сразу после «нужен», «ищу», «найму». Любое сомнение — {@code null}: речь о деньгах.
	 * @param line фраза без знаков препинания ({@link PhantomErrandModel#clean})
	 */
	static Part hired(String line)
	{
		final Matcher matcher = HIRED.matcher(line);
		if (!matcher.find() || THING_AFTER.matcher(line.substring(matcher.end())).find() || NOT_A_ROLE_AFTER.matcher(line.substring(matcher.end())).find())
		{
			return null;
		}
		final List<Part> named = find(matcher.group(1), true);
		final List<Part> all = wants(line);
		return (named.size() == 1) && named.get(0).supports() && all.equals(named) ? named.get(0) : null;
	}

	/** Прежние слова ролей слышны в любом месте крика; новые и сокращения — только там, где просят людей. */
	private static boolean known(Part part)
	{
		return (part != Part.SHILLIEN_KNIGHT) && (part != Part.SOUL_BREAKER) && !part.buffs();
	}

	private static List<Part> find(String text, boolean anywhere)
	{
		final List<Part> parts = new ArrayList<>();
		final List<Integer> places = new ArrayList<>();
		final StringBuilder line = new StringBuilder(text);
		// Сначала полные слова: «sword singer» — свс, а «шилен найт» — не «шилен».
		for (Part part : Part.values())
		{
			take(part, part._plain, line, parts, places, anywhere, true);
		}
		for (Part part : Part.values())
		{
			take(part, part._code, line, parts, places, anywhere, false);
		}
		return parts;
	}

	private static void take(Part part, Pattern pattern, StringBuilder line, List<Part> parts, List<Integer> places, boolean anywhere, boolean plain)
	{
		if (pattern == null)
		{
			return;
		}
		final Matcher matcher = pattern.matcher(line.toString());
		while (matcher.find())
		{
			if (!anywhere && !(plain ? person(line, matcher.start(), matcher.end(), known(part)) : code(line, matcher.start(), matcher.end())))
			{
				continue;
			}
			if (!parts.contains(part))
			{
				int at = 0;
				while ((at < places.size()) && (places.get(at) < matcher.start()))
				{
					at++;
				}
				places.add(at, matcher.start());
				parts.add(at, part);
			}
			// Длина строки та же, а соседние сокращения видят, что тут роль.
			for (int i = matcher.start(); i < matcher.end(); i++)
			{
				line.setCharAt(i, TAKEN);
			}
		}
	}

	/** Полное слово — человек, а не «совет хилу», «профа певца» и «хил поты». */
	private static boolean person(CharSequence line, int start, int end, boolean known)
	{
		final String before = line.subSequence(0, start).toString();
		final String after = line.subSequence(end, line.length()).toString();
		if (THING_AFTER.matcher(after).find())
		{
			return false;
		}
		// Прежние слова: мешает только другой предмет просьбы. Новые: нужна сама просьба.
		return asked(before, STRANGERS) || AFTER.matcher(after).find() || (GATHER.matcher(line).find() ? !thing(before) : known && !thing(before));
	}

	/** Сокращение стоит там, где просят людей. */
	private static boolean code(CharSequence line, int start, int end)
	{
		final String before = line.subSequence(0, start).toString();
		final String code = line.subSequence(start, end).toString().toLowerCase();
		final String after = line.subSequence(end, line.length()).toString();
		if (NOT_A_ROLE_BEFORE.matcher(before).find() || NOT_A_ROLE_AFTER.matcher(after).find() || THING_AFTER.matcher(after).find())
		{
			return false;
		}
		final boolean weak = WEAK.matcher(code).matches();
		if (weak && (!WEAK_AFTER.matcher(after).find() || (code.equals("да") && YES.matcher(before).find()) || (code.equals("sb") && !NEAR_BEFORE.matcher(before).find() && !NEAR_AFTER.matcher(after).find())))
		{
			return false;
		}
		// При «лфм» между просьбой и сокращением бывает и место, без него — только роли, числа и служебные слова.
		return asked(before, weak || GATHER.matcher(line).find() ? STRANGERS : 0) || AFTER.matcher(after).find();
	}

	/** Перед ролью просьба о людях, и между ними не больше {@code strangers} незнакомых слов. */
	private static boolean asked(String before, int strangers)
	{
		final Matcher call = CALL.matcher(before);
		while (call.find())
		{
			if (strangers(before.substring(call.end())) <= strangers)
			{
				return true;
			}
		}
		return false;
	}

	/** Просили не человека: после последней просьбы названа вещь или занятие. */
	private static boolean thing(String before)
	{
		int from = -1;
		final Matcher call = CALL.matcher(before);
		while (call.find())
		{
			from = call.end();
		}
		return (from >= 0) && (strangers(before.substring(from)) >= THING_COST);
	}

	private static final int THING_COST = 100;

	/** Сколько незнакомых слов; вещь или занятие стоят {@value #THING_COST}. */
	private static int strangers(String between)
	{
		int count = 0;
		final Matcher word = WORD.matcher(CODES.matcher(between).replaceAll(" "));
		while (word.find())
		{
			final String one = word.group();
			count += THING.matcher(one).matches() ? THING_COST : FILLER.matcher(one).matches() ? 0 : 1;
		}
		return count;
	}

	private static final Pattern CODES = pattern(codes());
	private static final Pattern AFTER = pattern("^(?:\\s*(?:[,/+]|\\s(?:и|или|and|or)\\s|\\s)\\s*(?:" + codes() + "|" + TAKEN + "+))*[\\s,.!-]+(?:нужен|нужна|нужны|в\\s+(?:пати|пт)|needed|лфм|lfm)" + END + "(?!\\s+(?:" + THINGS + ")" + END + ")");
	/** «Нужен свс …», «найму хорошего пп …»: роль сразу после просьбы. */
	private static final Pattern HIRED = pattern(START + "(?:нужен|нужна|нужны|ищу|ищем|найму|нанимаю|need|hire|hiring|looking\\s+for)\\s+(?:(?:нам|мне|срочно|очень|один|одна|норм|люб\\p{L}*|an?|one|(?!мо|сво|тво)\\p{L}{2,}(?:ый|ий|ой|его|ого))\\s+)*(" + START + ANY + ")" + END);
	static
	{
		WEAK_AFTER = pattern("^\\s*(?:$|[^\\p{L}\\s]|\\d|(?:и|или|в|во|на|до|с|со|нужен|нужна|нужны|срочно|плиз|плз|пж|пожалуйста|лвл|ур\\p{L}*|for|and|or|in|lvl|pls|plz|please|лфм|lfm)" + END + "|" + codes() + ")");
	}

	private static String codes()
	{
		final StringBuilder sb = new StringBuilder(START).append("(?:");
		boolean first = true;
		for (Part part : Part.values())
		{
			if (part._codes != null)
			{
				sb.append(first ? "" : "|").append(part._codes);
				first = false;
			}
		}
		return sb.append(')').append(END).toString();
	}

	// ---------- Кто подходит ----------

	/**
	 * @param role роль: HEALER, BUFFER, TANK, DAMAGE
	 * @param playerClass имя класса
	 * @return 0 — тот самый, 1 — на худой конец, -1 — не тот
	 */
	static int rank(Part want, String role, String playerClass)
	{
		if (want._classes != null)
		{
			return want._classes.matcher(playerClass).matches() ? 0 : want._loose && want._roles.contains(role) ? 1 : -1;
		}
		return want._roles.indexOf(role);
	}

	/**
	 * @return «без …» — это про него: без бд — только бд, без саппорта — и хилер, и баффер
	 */
	static boolean bars(Part part, String role, String playerClass)
	{
		final int rank = rank(part, role, playerClass);
		return (rank == 0) || ((rank > 0) && (part._classes == null));
	}

	/**
	 * Идёт ли он на такой крик: названа его роль, и она не вычеркнута. «Нужен баффер, пп не нужен» — не пп; «без хилов, но бп нужен» — бишоп идёт: его назвали прямо.
	 * @param anyone зовут на РБ: кроме названных нужны и остальные
	 */
	static boolean fits(boolean anyone, Collection<Part> wants, Collection<Part> rejected, String role, String playerClass)
	{
		return (anyone || wants.isEmpty() || wants.stream().anyMatch(part -> rank(part, role, playerClass) >= 0))
			&& (rejected.stream().noneMatch(part -> bars(part, role, playerClass)) || wants.stream().anyMatch(part -> part.named() && (rank(part, role, playerClass) == 0)));
	}

	/**
	 * @return роль живого по классу: младшие профессии — по ветке, если она уже видна
	 */
	static String role(String playerClass)
	{
		return HEALERS.matcher(playerClass).matches() ? "HEALER" : BUFFERS.matcher(playerClass).matches() ? "BUFFER" : TANKS.matcher(playerClass).matches() ? "TANK" : "DAMAGE";
	}

	private static final Pattern HEALERS = Pattern.compile("CLERIC|BISHOP|CARDINAL|(?:SHILLIEN_)?ORACLE|(?:SHILLIEN_)?ELDER|(?:EVA|SHILLIEN)_SAINT");
	private static final Pattern BUFFERS = Pattern.compile("PROPHET|HIEROPHANT|ORC_SHAMAN|OVERLORD|DOMINATOR|WARCRYER|DOOMCRYER|SWORD_?SINGER|SWORD_MUSE|BLADE_?DANCER|SPECTRAL_DANCER|INSPECTOR|JUDICATOR");
	private static final Pattern TANKS = Pattern.compile("(?:ELVEN_|PALUS_|TEMPLE_|SHILLIEN_|PHOENIX_|HELL_)?KNIGHT|PALADIN|DARK_AVENGER|(?:EVA|SHILLIEN)_TEMPLAR");

	/**
	 * @return ветка саппорта или хилера, соулбрейкер, танк с именем — или {@code null}: просто боец
	 */
	static Part branch(String playerClass)
	{
		for (Part part : Part.values())
		{
			if ((part._classes != null) && (part != Part.SHAMAN) && (part != Part.MAGE) && part._classes.matcher(playerClass).matches())
			{
				return part;
			}
		}
		return null;
	}

	/**
	 * Второго такого в пати не зовут: песни, танцы и чанты двух одинаковых не складываются.
	 * @param role роль
	 * @param playerClass имя класса
	 * @return HEALER, PROPHET, SINGER, DANCER, SHAMAN, BUFFER (ветка ещё не видна) или пустая строка — не саппорт
	 */
	static String seat(String role, String playerClass)
	{
		if ("HEALER".equals(role))
		{
			return role;
		}
		if (!"BUFFER".equals(role))
		{
			return "";
		}
		final Part branch = branch(playerClass);
		return (branch == Part.OVERLORD) || (branch == Part.WARCRYER) || "ORC_SHAMAN".equals(playerClass) ? "SHAMAN" : branch == null ? role : branch.name();
	}

	// ---------- Состав ----------

	/**
	 * @param roles роли тех, кто уже в пати
	 * @param buffs бесплатных бафов в мире нет: нужен и саппорт
	 * @return кого пати не хватает: TANK, HEALER, BUFFER
	 */
	static List<String> lacks(Collection<String> roles, boolean buffs)
	{
		final List<String> lacks = new ArrayList<>();
		for (String role : buffs ? List.of("TANK", "HEALER", "BUFFER") : List.of("TANK", "HEALER"))
		{
			if (!roles.contains(role))
			{
				lacks.add(role);
			}
		}
		return lacks;
	}

	/**
	 * Очередь в пати по ролям: хилер, танк, нужный саппорт — по одному, дальше бойцы по прежней очереди, за ними другие саппорты и остальные хилеры; там, где бафы бесплатные, бафферы последние.
	 * Второй такой же певец, танцор, шаман или профет выпадает совсем.
	 * @param queue кто мог бы пойти, лучшие первыми
	 * @param seat {@link #seat}
	 * @param leader кто ведёт: его роль уже занята
	 * @param buffs бесплатных бафов в мире нет
	 */
	static <T> List<T> team(List<T> queue, Function<T, String> role, Function<T, String> seat, T leader, boolean buffs)
	{
		final List<T> team = new ArrayList<>();
		final Set<String> seats = new HashSet<>();
		seats.add(seat.apply(leader));
		final List<String> lacks = lacks(List.of(role.apply(leader)), buffs);
		// Хилер первым: без него рейда нет вовсе.
		for (String need : List.of("HEALER", "TANK", "BUFFER"))
		{
			if (lacks.contains(need))
			{
				queue.stream().filter(one -> need.equals(role.apply(one))).findFirst().ifPresent(team::add);
			}
		}
		team.forEach(one -> seats.add(seat.apply(one)));
		for (int pass = 0; pass < 4; pass++)
		{
			for (T one : queue)
			{
				final String kind = role.apply(one);
				final int turn = "HEALER".equals(kind) ? 2 : !"BUFFER".equals(kind) ? 0 : buffs ? 1 : 3;
				if ((turn != pass) || team.contains(one) || ("BUFFER".equals(kind) && !seats.add(seat.apply(one))))
				{
					continue;
				}
				team.add(one);
			}
		}
		return team;
	}

	// ---------- Как зовут ----------

	/**
	 * @return как класс зовут в чате: «пп», «свс», «соулбрейкер»; прозвища нет — по роли
	 */
	static String word(String role, String playerClass)
	{
		final Part branch = "BUFFER".equals(role) || "DAMAGE".equals(role) ? branch(playerClass) : null;
		if ((branch != null) && (branch.buffs() || (branch == Part.SOUL_BREAKER)))
		{
			return branch.ru();
		}
		return switch (role)
		{
			case "HEALER" -> "хил";
			case "BUFFER" -> "баффер";
			case "TANK" -> "танк";
			default -> "дд";
		};
	}

	/**
	 * @return для мозгов: как зовут эту ветку, чтобы профета не звали магом, а оверлорда хилером; пусто — и так понятно. То же в {@code brain.py}, CLASS_NOTE
	 */
	static String note(String playerClass)
	{
		final Part branch = branch(playerClass);
		if (branch == null)
		{
			return "";
		}
		return switch (branch)
		{
			case PROPHET -> "профет, пп: бафер";
			case SINGER -> "певец, свс: бафер с мечом";
			case DANCER -> "танцор, бд: бафер с дуалами";
			case OVERLORD -> "оверлорд, ол: бафер, шаман";
			case WARCRYER -> "варкраер, вк: бафер, шаман";
			case SOUL_BREAKER -> "соулбрейкер: дд с рапирой";
			default -> "";
		};
	}

	/**
	 * «танк», «танк и баффер», «танк, хил и баффер».
	 */
	static String list(Collection<String> words, String and)
	{
		final List<String> all = new ArrayList<>(words);
		if (all.size() < 2)
		{
			return all.isEmpty() ? "" : all.get(0);
		}
		return String.join(", ", all.subList(0, all.size() - 1)) + " " + and + " " + all.get(all.size() - 1);
	}
}
