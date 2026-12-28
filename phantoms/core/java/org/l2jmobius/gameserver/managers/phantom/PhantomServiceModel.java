// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L2Hub: услуги за адену ({@link PhantomServices}) — что просят словами, сколько это стоит и как делится плата, если дело не доведено. Без сервера.
 */
final class PhantomServiceModel
{
	/** Что пешка делает за деньги. */
	enum Kind
	{
		/** Довести до места: плата по прибытии. */
		GUIDE,
		/** Прийти и забафать. */
		BUFF,
		/** Помочь с опытом: бьёт мобов рядом, плата по минутам. */
		BOOST,
		/** Ходить следом и помогать, по минутам. */
		ESCORT,
		/** Беречь от других игроков, по минутам. */
		GUARD,
		/** Помочь убить монстра, плата за каждого. */
		HUNT,
		/** Побыть саппортом: свс, бд, пп, шаман или хилер в пати, по минутам. */
		SUPPORT;

		boolean timed()
		{
			return (this == BOOST) || (this == ESCORT) || (this == GUARD) || (this == SUPPORT);
		}
	}

	/** Чем кончилось. */
	enum End
	{
		DONE,
		/** Передумал или ушёл заказчик. */
		CUSTOMER,
		/** Не справился исполнитель: погиб, не нашёл дороги, не уберёг, не уложился в срок. */
		FAILED
	}

	/**
	 * @param object куда вести, кого убить, кто нужен (имя {@link PhantomPartyRoles.Part}); пусто — не сказано
	 * @param count сколько монстров
	 * @param minutes на сколько минут; 0 — не сказано
	 * @param price сколько предложил; 0 — не сказано
	 * @param hiring фраза ко всем: «ищу», «нужен», «кто»
	 */
	record Ask(Kind kind, String object, int count, int minutes, long price, boolean hiring)
	{
	}

	static final int MIN_MINUTES = 5;
	static final int MAX_MINUTES = 120;
	static final int USUAL_MINUTES = 30;
	static final int MAX_COUNT = 50;
	/** Ниже этой доли обычной цены не идёт. */
	private static final double LOWEST = 0.8;
	/** Во столько раз дороже обычного сразу не берёт: столько говорят по ошибке. */
	private static final int HIGHEST = 3;
	/** Отмена в пути: не больше этой доли, даже если осталось чуть-чуть. */
	private static final double GUIDE_CANCEL = 0.5;

	private static final String COIN = "(?:\\s*(?:аден[а-я]*|adena|gold))";
	private static final Pattern MINUTES = pattern("(?:\\bна\\s+|\\bfor\\s+)?\\b(\\d{1,3})\\s*-?\\s*(?:минут[а-я]*|мин|minutes?|mins?)\\b");
	private static final Pattern HOURS = pattern("(?:\\bна\\s+|\\bfor\\s+)?\\b(\\d(?:[.,]5)?)\\s*-?\\s*(?:час[а-я]*|ч|hours?|h)\\b");
	private static final Pattern HOUR_AND_HALF = pattern("(?:\\bна\\s+|\\bfor\\s+)?\\b(?:полтора\\s+часа|an?\\s+hour\\s+and\\s+a\\s+half)\\b");
	private static final Pattern HALF_HOUR = pattern("(?:\\bна\\s+|\\bfor\\s+)?\\b(?:полчас[а-я]*|пол\\s+часа|half\\s+an\\s+hour)\\b");
	private static final Pattern HOUR = pattern("(?:\\bна\\s+|\\bfor\\s+)?\\b(?:час(?:ик|ок)?|an\\s+hour)\\b");
	private static final Pattern[] PRICES =
	{
		pattern("\\b(?:за|дам|даю|плачу|заплачу|оплачу|цена|оплата|бюджет|for|pay|paying|give|giving|offer|offering|price)\\s+(?:тебе\\s+|до\\s+|you\\s+)?" + PhantomErrandModel.NUM + COIN + "?"),
		pattern("\\b" + PhantomErrandModel.NUM + COIN),
		pattern("\\b(\\d{1,7}(?:[.,]\\d{1,2})?)\\s*(кк|kk|к|k|лям[а-я]*|тыс[а-я]*|тыщ[а-я]*)\\b")
	};
	private static final Pattern HIRING = pattern("\\b(?:ищу|нужен|нужна|нужны|нужно|нужон|найму|нанимаю|кто|куплю|looking\\s+for|need|hire|hiring|lf|wtb|who|anyone)\\b");
	private static final Pattern SELLING = pattern("\\b(?:продам|продаю|продается|wts|selling|sell|свит[а-я]*|scrolls?|книг[а-я]*|books?|spellbooks?)\\b");
	/** Предлагает своё, а не просит: «бафаю за 100к», «прикрою от пк». */
	private static final Pattern OFFERING = pattern("\\b(?:(?:за|пере|по|про)?баф+(?:аю|ну|аем|нем)|прикро(?:ю|ем)|(?:по)?охраня(?:ю|ем)|сопрово(?:жу|дим|ждаю|ждаем)|i(?:'ll|\\s+will|\\s+can)\\s+(?:re)?(?:buff|escort|boost|guide|guard|protect))\\b");
	/** То же, но за деньги и от живого ({@link #offer}). */
	private static final String I_WILL = "(?:i(?:'ll|\\s+will|\\s+can)\\s+)";
	private static final Pattern BUFFS = pattern("\\b(?:(?:за|пере|по|про)?баф+(?:аю|ну|аем|нем)|раздаю\\s+баф[а-я]*|buffing|" + I_WILL + "(?:re)?buff)\\b");
	private static final Pattern GUARDS = pattern("\\b(?:прикро(?:ю|ем)|прикрываю|(?:по)?охраня(?:ю|ем)|защищ(?:у|аю|аем)|" + I_WILL + "(?:guard|protect))\\b");
	private static final Pattern GUIDES = pattern("\\b(?:(?:про|до|от)вед(?:у|ем)|провожу|проводим|" + I_WILL + "(?:guide|lead|take))\\b");
	private static final Pattern FOR_MONEY = pattern("\\b(?:недорого|дешево|платно|за\\s+деньги|за\\s+адену|for\\s+adena|cheap)\\b");
	private static final Pattern GOODS = pattern("\\b(?:свит[а-я]*|scrolls?|книг[а-я]*|books?|spellbooks?)\\b");
	private static final Pattern PAYING = pattern("\\b(?:куплю|оплачу|заплачу|плачу|платн[а-я]*|за\\s+деньги|за\\s+адену|сколько|почем|pay|paid|paying|buy|wtb|how\\s+much)\\b");
	// Саппорта нанимают, только когда плата или срок названы прямо: «for 80+ party», «через 5 мин», «опыт 100к за моба» — не про деньги.
	private static final Pattern WAGE = pattern("\\b(?:плачу|заплачу|оплачу|платно|оплата|за\\s+(?:деньги|адену)|pay|paid|paying)\\b|\\b(?:за|дам|даю|плата|цена|for|offer|offering|give|giving)\\s+(?:тебе\\s+|you\\s+)?\\d[\\d.,]*\\s*(?:кк|kk|к|k|лям[а-я]*|тыс[а-я]*|тыщ[а-я]*|аден[а-я]*|adena)\\b(?!\\s*(?:опыт[а-я]*|exp|xp|хп|hp|сп|sp|урон[а-я]*|dmg)\\b)");
	private static final Pattern TERM = pattern("\\b(?:на|for)\\s+(?:\\d{1,3}(?:[.,]5)?\\s*-?\\s*(?:минут[а-я]*|мин|час[а-я]*|ч|minutes?|mins?|hours?|h)|полтора\\s+часа|полчас[а-я]*|пол\\s+часа|час(?:ик|ок)?|an?\\s+hour(?:\\s+and\\s+a\\s+half)?|half\\s+an\\s+hour)\\b");
	private static final Pattern TRADING = pattern("\\b(?:куплю|покупаю|продам|buy|buying|wtb|wts)\\b");
	private static final Pattern PARTY = pattern("\\b(?:пати|пт|party|pt)\\b");
	private static final Pattern NOT = pattern("\\b(?:не|not|don'?t|no)\\s+(?:надо\\s+|нужно\\s+|need\\s+)?$");

	private static final Pattern GUIDE = pattern("\\b(?:(?:про|до|от)вед(?:и|ите|ешь|ете|ет|ут)|(?:про|до|от)вести|провод(?:и|ишь|ите|ник[а-я]*|ить)|проводк[а-я]*|guide|lead\\s+me|take\\s+me|walk\\s+me|bring\\s+me|escort\\s+me)\\b");
	private static final Pattern WHERE = pattern("\\b(?:до|к|ко|в|во|на|to|into|through)\\s+(.+)$");
	private static final Pattern BOOST = pattern("\\b(?:(?:по|про|под)?качай(?:те)?|(?:по|про)качаешь|(?:по|про)качать|(?:по|про)качает|прокачк[а-я]*|качни|паровоз[а-я]*|плвл|plvl|power\\s*le?ve?l[a-z]*|boost(?:\\s+me)?|level\\s+me)\\b");
	private static final Pattern GUARD = pattern("\\b(?:защити(?:те|шь)?|защит[аыу]\\s+от\\s+(?:пк|пвп|игроков|врагов|других)|прикро[а-я]*|охран[а-я]*|поохраня[а-я]*|телохранител[а-я]*|bodyguards?|protect\\s+me|protection\\s+from\\s+(?:pk|pvp|players)|guard\\s+me)\\b");
	private static final Pattern ESCORT = pattern("\\b(?:сопрово[а-я]*|(?:походи|побегай|побудь|сходи|пошли|пойдем)\\s+со\\s+мной|сопартиец|escort|come\\s+with\\s+me|stay\\s+with\\s+me|tag\\s+along)\\b");
	private static final Pattern BUFF = pattern("\\b(?:(?:за|пере|по)?баф+[а-я]*|re?buff?s?|buff?(?:s|ed|me)?)\\b");
	private static final Pattern HUNT = pattern("\\b(?:помо(?:ги|жешь|жет|щь|чь)(?:\\s+мне)?\\s+(?:убить|завалить|добить|забить|замочить|пройти\\s+квест[а-я]*|с\\s+квестом|по\\s+квесту|с\\s+(?:монстром|мобом|мобами|монстрами)|с)|(?:убей|завали|замочи|убьешь|завалишь)|help(?:\\s+me)?(?:\\s+to)?\\s+(?:kill|with(?:\\s+(?:a|the|my))?(?:\\s+(?:quest|mobs?|monsters?))?|quest))\\b[\\s:,-]*(.*)$");
	private static final Pattern THIS = pattern("^(?:его|ее|их|этого|эту|это|вот\\s+этого|моба|монстра|цель|мою\\s+цель|him|her|it|them|this(?:\\s+one)?|that|my\\s+target|target)$");
	private static final Pattern FILLER = pattern("\\b(?:мне|меня|нас|себя|плиз|плз|пж|пожалуйста|тут|там|уже|прямо|сейчас|ка|а|и|же|pls|please|me|us|now|here|there|and)\\b");
	private static final Pattern FIRST = pattern("^(\\d{1,3})\\s*(?:шт[а-я]*|x|х|раз[а-я]*)?\\s+(.+)$");
	private static final Pattern LAST = pattern("^(.+?)\\s+[xх]?(\\d{1,3})\\s*(?:шт[а-я]*|x|х|раз[а-я]*|times)?$");

	private static final Pattern ENOUGH = pattern("^(?:хватит|достаточно|закончили|заканчиваем|все\\s+хватит|все\\s+спасибо|спасибо\\s+хватит|свободен|свободна|дальше\\s+сам[а]?|enough|that'?s\\s+(?:enough|it|all)|we\\s+are\\s+done|you\\s+can\\s+go)(?:\\s+(?:спасибо|большое|тебе|пожалуй|все|пока|на\\s+сегодня|(?:я\\s+)?дальше(?:\\s+я)?\\s+сам[а]?|thanks|thank\\s+you|now|for\\s+(?:now|today)))*$");
	private static final Pattern CANCEL = pattern("^(?:(?:отмен(?:а|и|ить|ите|яй|яем)|отбой|расходимся|передумал[а]?|i\\s+changed\\s+my\\s+mind)\\b|(?:cancel|abort|never\\s*mind|forget(?:\\s+about)?\\s+it)(?:\\s+(?:it|that|this|all|everything|now|please|sorry|thanks|thank\\s+you|(?:the|my|our)\\s+(?:deal|job|order|contract|service)|i\\s+changed\\s+my\\s+mind))*$)");
	private static final Pattern AGREE = pattern("^(?:ид[её]т|договор(?:ились|)?|согласен|согласна|по\\s+рукам|го|погнали|поехали|лети|прилетай|хорошо|ладно|плюс|deal|agreed|let'?s\\s+go|come|fine)\\b|^\\+$");
	private static final Pattern PROGRESS = pattern("\\b(?:сколько\\s+(?:еще|осталось|времени)|долго\\s+еще|еще\\s+долго|далеко(?:\\s+еще)?|how\\s+(?:long|far|much\\s+(?:time|longer))|are\\s+we\\s+there)\\b");

	/** Не отличают одно место от другого. */
	private static final Set<String> SMALL = Set.of("the", "of", "to", "and", "in", "at", "near", "front", "entrance", "region", "в", "во", "на", "у", "из", "к", "до", "и", "вход", "перед", "входом", "город", "town", "village", "деревня", "деревню", "деревни", "зона", "зону", "локация", "локацию", "спот");
	/** Как места зовут в чате. */
	private static final String[][] SLANG =
	{
		{ "дв|dv", "dragon valley" },
		{ "лоа|loa", "antharas's lair" },
		{ "тои|toi", "tower of insolence" },
		{ "фотд|fotd", "forest of the dead" },
		{ "мос|mos", "monastery of silence" },
		{ "фог|fog", "forge of the gods" },
		{ "хс|hs|спрингс[а-я]*", "hot springs" },
		{ "воа|woa", "wall of argos" },
		{ "вос|vos", "valley of saints" },
		{ "сос|sos", "swamp of screams" },
		{ "кетр[а-я]*", "ketra orc outpost" },
		{ "варк[а-я]*", "varka silenos stronghold" },
		{ "каты|катакомбы", "catacomb" },
		{ "крум[а-я]*\\s+(?:тауэр|тавер|башн[а-я]*)", "cruma tower" },
		{ "суицид[а-я]*|гиганты|гигантов", "giant's cave" }
	};

	private PhantomServiceModel()
	{
	}

	private static Pattern pattern(String regex)
	{
		return Pattern.compile(regex, Pattern.UNICODE_CHARACTER_CLASS);
	}

	// ---------- О чём просят ----------

	/**
	 * @param names как зовут пешку: имя в начале или в конце — обращение
	 * @return просьба или {@code null} — сказано о другом
	 */
	static Ask parse(String text, Collection<String> names)
	{
		if ((text == null) || (text.length() > 200))
		{
			return null;
		}
		String line = PhantomErrandModel.clean(text, names);
		if (SELLING.matcher(line).find() || OFFERING.matcher(line).find())
		{
			return null;
		}
		final String whole = line;
		final boolean hiring = HIRING.matcher(line).find();
		final boolean paying = PAYING.matcher(line).find();

		final Terms terms = terms(line);
		final int minutes = terms.minutes;
		final long price = terms.price;
		line = terms.line;
		line = line.replaceAll("[.,'-]+(?=\\s|$)", " ").replaceAll("\\b(?:дам|даю|заплачу|плачу|оплачу|цена|оплата|pay|paying)\\b", " ").replaceAll("\\s+", " ").strip();

		final Matcher guide = GUIDE.matcher(line);
		if (guide.find() && !NOT.matcher(line.substring(0, guide.start())).find())
		{
			final Matcher where = WHERE.matcher(line.substring(guide.end()));
			if (where.find())
			{
				final String place = FILLER.matcher(where.group(1)).replaceAll(" ").replaceAll("\\s+", " ").strip();
				return place.isEmpty() ? null : new Ask(Kind.GUIDE, place, 1, minutes, price, hiring);
			}
		}
		if (says(GUARD, line))
		{
			return new Ask(Kind.GUARD, "", 1, minutes, price, hiring);
		}
		if (says(BOOST, line))
		{
			return new Ask(Kind.BOOST, "", 1, minutes, price, hiring);
		}
		if (says(ESCORT, line))
		{
			return new Ask(Kind.ESCORT, "", 1, minutes, price, hiring);
		}
		// «Нужен свс на час», «ищу пп, плачу 100к»: саппорт в пати по минутам. Без срока «на …» и платы — обычный сбор пати.
		final PhantomPartyRoles.Part support = HUNT.matcher(line).find() || TRADING.matcher(whole).find() ? null : PhantomPartyRoles.hired(whole);
		final boolean paid = paying || (price > 0);
		final boolean wage = WAGE.matcher(whole).find();
		final boolean term = TERM.matcher(whole).find();
		if ((support != null) && (term || (wage && !says(BUFF, line))) && !PhantomPartyRoles.gathers(whole) && (wage || !PARTY.matcher(whole).find()))
		{
			return new Ask(Kind.SUPPORT, support.name(), 1, minutes, price, hiring);
		}
		// Бесплатный баф просят и так: за услугу берётся, когда говорят о деньгах.
		if (says(BUFF, line) && paid)
		{
			return new Ask(Kind.BUFF, support == null ? "" : support.name(), 1, minutes, price, hiring);
		}
		final Matcher hunt = HUNT.matcher(line);
		if (hunt.find() && !NOT.matcher(line.substring(0, hunt.start())).find())
		{
			String target = FILLER.matcher(hunt.group(1)).replaceAll(" ").replaceAll("\\s+", " ").strip();
			int count = 1;
			final Matcher first = FIRST.matcher(target);
			final Matcher last = LAST.matcher(target);
			if (first.matches())
			{
				count = Integer.parseInt(first.group(1));
				target = first.group(2);
			}
			else if (last.matches())
			{
				count = Integer.parseInt(last.group(2));
				target = last.group(1);
			}
			else if (target.matches("\\d{1,3}"))
			{
				count = Integer.parseInt(target);
				target = "";
			}
			if (THIS.matcher(target).matches())
			{
				target = "";
			}
			else if (target.isEmpty() && (price == 0) && !hunt.group().matches("(?s)(?:пом|help).*"))
			{
				// «Убей себя» — не заказ.
				return null;
			}
			return new Ask(Kind.HUNT, target, Math.clamp(count, 1, MAX_COUNT), minutes, price, hiring);
		}
		return null;
	}

	/** Срок и цена, вынутые из фразы; {@code line} — что осталось. */
	private record Terms(String line, int minutes, long price)
	{
	}

	private static Terms terms(String text)
	{
		String line = text;
		// Время раньше цены: «за 30 минут» — не тридцать аден.
		int minutes = 0;
		final Matcher mins = MINUTES.matcher(line);
		final Matcher hours = HOURS.matcher(line);
		if (mins.find())
		{
			minutes = Integer.parseInt(mins.group(1));
			line = PhantomErrandModel.cut(line, mins);
		}
		else if (hours.find())
		{
			minutes = (int) (Double.parseDouble(hours.group(1).replace(',', '.')) * 60);
			line = PhantomErrandModel.cut(line, hours);
		}
		else
		{
			for (Object[] word : new Object[][] { { HOUR_AND_HALF, 90 }, { HALF_HOUR, 30 }, { HOUR, 60 } })
			{
				final Matcher matcher = ((Pattern) word[0]).matcher(line);
				if (matcher.find())
				{
					minutes = (Integer) word[1];
					line = PhantomErrandModel.cut(line, matcher);
					break;
				}
			}
		}
		long price = 0;
		for (Pattern pattern : PRICES)
		{
			final Matcher matcher = pattern.matcher(line);
			if (matcher.find())
			{
				price = PhantomErrandModel.number(matcher.group(1), matcher.group(2));
				line = PhantomErrandModel.cut(line, matcher);
				break;
			}
		}
		return new Terms(line, minutes, price);
	}

	/**
	 * Живой предлагает своё за адену: «бафаю за 20к», «проведу до Dragon Valley, 50к», «прикрою от пк на час за 100к». Без денег — не предложение, а дружеская помощь.
	 * @return что умеет, срок и цена, или {@code null}
	 */
	static Ask offer(String text, Collection<String> names)
	{
		if ((text == null) || (text.length() > 200) || text.contains("?"))
		{
			return null;
		}
		final String whole = PhantomErrandModel.clean(text, names);
		final Terms terms = terms(whole);
		if (((terms.price <= 0) && !FOR_MONEY.matcher(whole).find()) || GOODS.matcher(whole).find())
		{
			return null;
		}
		final String line = FOR_MONEY.matcher(terms.line).replaceAll(" ").replaceAll("[.,'-]+(?=\\s|$)", " ").replaceAll("\\s+", " ").strip();
		final Matcher guide = GUIDES.matcher(line);
		if (guide.find() && !NOT.matcher(line.substring(0, guide.start())).find())
		{
			final Matcher where = WHERE.matcher(line.substring(guide.end()));
			final String place = where.find() ? FILLER.matcher(where.group(1)).replaceAll(" ").replaceAll("\\s+", " ").strip() : "";
			return place.isEmpty() ? null : new Ask(Kind.GUIDE, place, 1, terms.minutes, terms.price, false);
		}
		return says(GUARDS, line) ? new Ask(Kind.GUARD, "", 1, terms.minutes, terms.price, false) : says(BUFFS, line) ? new Ask(Kind.BUFF, "", 1, terms.minutes, terms.price, false) : null;
	}

	private static boolean says(Pattern pattern, String line)
	{
		final Matcher matcher = pattern.matcher(line);
		return matcher.find() && !NOT.matcher(line.substring(0, matcher.start())).find();
	}

	/** «Отмена», «передумал» — разорвать договор, когда работа уже идёт. По-английски — только вся фраза: «never mind the mobs» и «cancel him» (дебаф) — о другом. */
	static boolean cancels(String text, Collection<String> names)
	{
		return (text != null) && (text.length() <= 120) && CANCEL.matcher(PhantomErrandModel.clean(text, names)).find();
	}

	/** «Хватит», «дальше сам» — отпустить исполнителя. Только вся фраза целиком: «хватит бафать» и «свободен?» — о другом. */
	static boolean enough(String text, Collection<String> names)
	{
		return (text != null) && (text.length() <= 80) && !text.contains("?") && ENOUGH.matcher(PhantomErrandModel.clean(text, names)).find();
	}

	/** «Идёт», «договорились» в ответ на цену; простое «да» знает {@link PhantomErrandModel#reply}. */
	static boolean agrees(String text, Collection<String> names)
	{
		return (text != null) && (text.length() <= 80) && (AGREE.matcher(PhantomErrandModel.clean(text, names)).find() || "+".equals(text.strip()));
	}

	/** «Долго ещё?», «далеко?» */
	static boolean progress(String text, Collection<String> names)
	{
		return (text != null) && (text.length() <= 80) && PROGRESS.matcher(PhantomErrandModel.clean(text, names)).find();
	}

	// ---------- Место ----------

	/** Прозвище места — в его имя из игры. */
	static String place(String said)
	{
		final String line = said.toLowerCase(Locale.ROOT).replace('ё', 'е').strip();
		for (String[] slang : SLANG)
		{
			if (pattern(slang[0]).matcher(line).matches())
			{
				return slang[1];
			}
		}
		return line;
	}

	/**
	 * @param said как место назвал заказчик ({@link #place})
	 * @param name как оно зовётся в игре, на любом языке
	 * @return какая часть имени названа; 0 — это не то место
	 */
	static double match(String said, String name)
	{
		final List<String> asked = words(said);
		final List<String> rest = words(name);
		if (asked.isEmpty() || rest.isEmpty())
		{
			return 0;
		}
		final int size = rest.size();
		for (String word : asked)
		{
			int found = -1;
			for (int i = 0; (found < 0) && (i < rest.size()); i++)
			{
				if (alike(word, rest.get(i)))
				{
					found = i;
				}
			}
			if (found < 0)
			{
				return 0;
			}
			rest.remove(found);
		}
		return (double) asked.size() / size;
	}

	private static List<String> words(String text)
	{
		final List<String> words = new ArrayList<>();
		for (String word : text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("'s?\\b", "").split("[^\\p{L}\\d]+"))
		{
			if (!word.isEmpty() && !SMALL.contains(word))
			{
				words.add(word);
			}
		}
		return words;
	}

	/** Одно слово в разных падежах: «долины» и «долина», «крумы» и «крума». */
	private static boolean alike(String a, String b)
	{
		if (a.equals(b))
		{
			return true;
		}
		final int shorter = Math.min(a.length(), b.length());
		if ((shorter < 3) || (Math.abs(a.length() - b.length()) > 3) || Character.isDigit(a.charAt(0)) || Character.isDigit(b.charAt(0)))
		{
			return false;
		}
		int same = 0;
		while ((same < shorter) && (a.charAt(same) == b.charAt(same)))
		{
			same++;
		}
		return (same >= 3) && (same >= (shorter - 2)) && ((Math.max(a.length(), b.length()) - same) <= 3);
	}

	// ---------- Деньги ----------

	/** Сколько адены пешка этого уровня зарабатывает охотой за минуту: дешевле ей незачем бросать кач. */
	static double perMinute(int level, double rate)
	{
		return Math.max(100, 0.04 * level * level * level * rate);
	}

	/**
	 * Обычная цена.
	 * @param size для проводника — длина дороги, для времени — минуты, для монстров — сколько их
	 */
	static long usual(Kind kind, int level, double rate, double size)
	{
		final double minutes = switch (kind)
		{
			case GUIDE -> 2 + (size / 9000);
			case BUFF -> 1.5;
			case HUNT -> 2 + (size * 0.7);
			case BOOST, GUARD -> size;
			case ESCORT, SUPPORT -> size * 0.8;
		};
		return round(minutes * perMinute(level, rate));
	}

	/**
	 * Во сколько раз баф и саппорт этой ветки дороже обычного: песни и танцы живут две минуты, их поют без остановки, шамана в мире мало.
	 * @param seat {@link PhantomPartyRoles#seat}
	 */
	static double worth(String seat)
	{
		return switch (seat)
		{
			case "SINGER", "DANCER" -> 1.3;
			case "SHAMAN" -> 1.2;
			case "PROPHET" -> 1.1;
			default -> 1;
		};
	}

	/** Столько новых бафов от живого — вся плата; меньше — по числу. */
	static final int BUFFS_FULL = 4;
	/** Дороже стольких обычных цен пешка живого не нанимает и больше такой доли свободной адены не отдаёт. */
	private static final double DEAREST = 1.5;
	private static final double PURSE = 0.25;

	/** @return больше этого пешка за услугу живого не даст; 0 — не по карману даже полцены */
	static long most(long usual, long spare)
	{
		final long most = (long) Math.min(usual * DEAREST, spare * PURSE);
		return most * 2 < usual ? 0 : Math.max(1, round(most) > most ? most : round(most));
	}

	private static final Pattern LOW = pattern("\\b(?:мало|маловато|too\\s+(?:low|little)|not\\s+enough)\\b");

	/**
	 * Что ответил живой, которому платит пешка: он торгуется вверх. «Нет, 500 мало» — отказ, «нет, давай 800» — торг, «да, лвл 40» — согласие на предложенное.
	 * @param offered сколько предлагает пешка
	 * @return сколько он просит; 0 — цены не назвал; {@code -1} — отказ
	 */
	static long asks(PhantomErrandModel.Reply reply, String text, long offered)
	{
		final long number = reply.number();
		if ((reply.word() == PhantomErrandModel.Word.CANCEL) || ((reply.word() == PhantomErrandModel.Word.NO) && (number <= offered)) || ((number > 0) && (number <= offered) && LOW.matcher(text.toLowerCase(Locale.ROOT)).find()))
		{
			return -1;
		}
		// Число втрое меньше предложенного — не цена, а что-то своё; при «да» меньше предложенного не берут вовсе.
		return (number > offered) || ((reply.word() == PhantomErrandModel.Word.NONE) && ((number * 3) >= offered)) ? number : 0;
	}

	/** Круглое число, как называют в чате: две значащие цифры. */
	static long round(double price)
	{
		final double step = Math.pow(10, Math.max(0, Math.floor(Math.log10(Math.max(1, price))) - 1));
		return Math.max(1, (long) (Math.round(price / step) * step));
	}

	/** Дешевле этого — отказ. */
	static long lowest(long usual)
	{
		return Math.max(1, Math.round(usual * LOWEST));
	}

	/** Дороже этого — переспросить. */
	static long highest(long usual)
	{
		return usual * HIGHEST;
	}

	/**
	 * Сколько всего заработал исполнитель. Остальное из внесённого возвращается заказчику.
	 * @param price цена всей работы
	 * @param done какая часть сделана, от 0 до 1: дорога, минуты или монстры; для бафа 1 — наложен
	 */
	static long earned(Kind kind, long price, double done, End end)
	{
		final double part = Math.clamp(done, 0, 1);
		if (end == End.DONE)
		{
			return price;
		}
		return switch (kind)
		{
			// Довёл — всё, не довёл — ничего; передумал заказчик — за пройденное, но не больше половины.
			case GUIDE -> end == End.FAILED ? 0 : (long) (price * Math.min(GUIDE_CANCEL, part));
			case BUFF -> part >= 1 ? price : 0;
			default -> (long) (price * part);
		};
	}
}