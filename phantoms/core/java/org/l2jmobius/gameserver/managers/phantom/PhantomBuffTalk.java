// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Aim;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;

/**
 * L2Hub: просьбы саппорту о бафах словами (docs/PHANTOMS.md): «танцы магам», «песню на скорость», «без песен», «какие у тебя бафы?» — по-русски и по-английски, без мозгов.
 * Просто «бафни» по-прежнему разбирает {@link PhantomOrders}. Просят только в пати, спросить можно и шёпотом. Не о бафах — {@code null}, разговор идёт дальше.
 */
final class PhantomBuffTalk
{
	enum Kind
	{
		/** «Какие у тебя бафы?» */
		LIST,
		/** «Без песен», «не танцуй». */
		SILENT,
		/** «Танцы магам», «бафы только воинам», «песни всем». */
		ONLY,
		/** «Песню на скорость», «дай танец на крит». */
		NAMED,
		/** «Пой», «давай танцы». */
		SING,
		/** «Шамань»: чанты и боевые кличи шамана, варка и овера. */
		CHANT
	}

	/**
	 * @param words что осталось от просьбы: по ним ищется умение
	 * @param rest что во фразе ещё, кроме слов о бафах: «бафни всех и за мной» — «и за мной»
	 */
	record Ask(Kind kind, Aim aim, String words, String rest)
	{
	}

	/** Длиннее — уже разговор. */
	private static final int MAX_WORDS = 8;
	private static final String NOUN = "песн\\S*|песен\\S*|танц\\S*|танец\\S*|чант\\S*|songs?|dances?|chants?";
	private static final Pattern SONGS = words(NOUN);
	private static final Pattern BUFFS = words(NOUN + "|баф\\S*|бафф\\S*|buffs?");
	private static final Pattern SING = words("спой\\S*|пой|пойте|станцуй\\S*|танцуй\\S*|sing|dance");
	private static final Pattern CHANT = words("(?:по|за)?шамань\\S*|(?:по)?шаман(?:ь|им|ите)|чантани|чанть|chant me|do chants?|shaman(?:i|it)|shaman (?:up|buffs?|pls|please)");
	private static final Pattern GIVE = words("дай|дайте|кинь|кинуть|можешь|можно|давай|хочу|нужн\\S*|надо|есть|верни|включи|give|need|want|cast|can|please|pls");
	private static final String STOP = "без|хватит|выключи|отключи|убери|прекрати|перестань|стоп|no|stop|without|no more|enough";
	private static final String SINGING = NOUN + "|петь|танцевать|singing|dancing";
	/** Отказ — только явный оборот, где отрицание стоит вплотную: «песни не висят» и «не забудь песню» — жалоба и просьба. */
	private static final Pattern OFF = words("(?:" + STOP + ")(?: (?:уже|твоих|своих|этих|все|всех|your|the|those|any|with|more))? (?:" + SINGING + ")|не (?:пой|пойте|танцуй|танцуйте)|не (?:надо|нужно|нужны) (?:" + SINGING + ")|(?:" + NOUN + ") (?:не надо|не нужны|не нужно|выключи|отключи|убери|хватит|off)|(?:dont|don t|do not) (?:sing|dance|play songs)");
	/** Отрицание или жалоба: не просьба замолчать, но и не просьба спеть — это разговор. */
	private static final Pattern NO = words("не|ни|нет|без|no|not|dont|don|without|stop|стоп|хватит|почему|чего|зачем|why|where|где");
	private static final Pattern COMPLAINT = words("вис\\S*|вижу|видно|забудь\\S*|забывай\\S*|лег\\S*|спал\\S*|тяжело|плохо|почему|зачем|why|forget|have|see|hard");
	private static final Pattern WHAT = words("какие|какой|какая|что|че|чем|what|which|list|список");
	private static final Pattern CAN = words("умеешь|умеете|можешь|бафаешь|бафать|держишь|у тебя|у вас|есть|have|got|do|can|your|список|list");
	private static final Pattern MAGES = words("магам|магов|кастерам|кастеров|mages|casters|wizards|только мага|only mage");
	private static final Pattern FIGHTERS = words("воинам|воинов|бойцам|бойцов|физ(?:ам|ов|икам|иков)?(?! (?:деф|атак|ат|защит|урон|крит)\\S*)|мили|милишникам|милишников|лучникам|лучников|fighters|melee|warriors|archers|только (?:воина|бойца|лучника)");
	/** Одному человеку: «бафни мага» — разовая просьба, а не «бафай только магов». */
	private static final Pattern ONE = words("мага|магу|воина|воину|бойца|бойцу|лучника|лучнику|кастера|кастеру|mage|fighter|archer|warrior");
	private static final Pattern ALL = words("всем|всех|everyone|everybody|all");
	private static final Pattern FILLER = words("на|для|мне|нам|только|плиз|пожалуйста|of|the|for|me|us|a|only|song of|dance of");
	private static final Pattern AND = Pattern.compile("(?:и|and|а|потом|then) ");
	private static final int LISTED = 6;

	private PhantomBuffTalk()
	{
	}

	private static Pattern words(String any)
	{
		return Pattern.compile("(?:^| )(?:" + any + ")(?= |$)");
	}

	/**
	 * @param clean нижний регистр без знаков и имён ({@link PhantomOrders#normalize})
	 * @return о чём просят; {@code null} — не о бафах
	 */
	static Ask parse(String clean)
	{
		if (clean.isEmpty() || (clean.split(" ").length > MAX_WORDS))
		{
			return null;
		}
		if (CHANT.matcher(clean).find() && !NO.matcher(clean).find())
		{
			return new Ask(Kind.CHANT, Aim.ALL, "", tidy(CHANT.matcher(clean).replaceAll(" ")));
		}
		final boolean songs = SONGS.matcher(clean).find();
		final boolean sing = SING.matcher(clean).find();
		final boolean off = OFF.matcher(clean).find();
		if (!sing && !off && !BUFFS.matcher(clean).find())
		{
			return null;
		}
		if (off && !COMPLAINT.matcher(clean).find())
		{
			return new Ask(Kind.SILENT, Aim.ALL, "", tidy(OFF.matcher(clean).replaceAll(" ")));
		}
		if (NO.matcher(clean).find())
		{
			return null;
		}
		if (WHAT.matcher(clean).find())
		{
			return CAN.matcher(clean).find() || (clean.split(" ").length <= 2) ? new Ask(Kind.LIST, Aim.ALL, "", "") : null;
		}
		final boolean mages = MAGES.matcher(clean).find();
		final boolean fighters = FIGHTERS.matcher(clean).find();
		final Aim aim = mages && fighters ? Aim.ALL : mages ? Aim.MAGE : fighters ? Aim.FIGHTER : ALL.matcher(clean).find() ? Aim.ALL : null;
		if (aim != null)
		{
			return new Ask(Kind.ONLY, aim, "", tidy(ALL.matcher(FIGHTERS.matcher(MAGES.matcher(asked(clean)).replaceAll(" ")).replaceAll(" ")).replaceAll(" ")));
		}
		if (ONE.matcher(clean).find())
		{
			return songs || sing ? new Ask(Kind.SING, Aim.ALL, "", tidy(ONE.matcher(asked(clean)).replaceAll(" "))) : null;
		}
		final String rest = tidy(asked(clean));
		if (!rest.isEmpty() && !AND.matcher(rest).lookingAt())
		{
			return new Ask(Kind.NAMED, Aim.ALL, rest, rest);
		}
		return songs || sing ? new Ask(Kind.SING, Aim.ALL, "", rest) : null;
	}

	/** Фраза без слов самой просьбы: «дай песню на скорость и за мной» — «скорость и за мной». */
	private static String asked(String clean)
	{
		return GIVE.matcher(BUFFS.matcher(SING.matcher(clean).replaceAll(" ")).replaceAll(" ")).replaceAll(" ");
	}

	private static String tidy(String text)
	{
		return FILLER.matcher(text.replaceAll(" +", " ").strip()).replaceAll(" ").replaceAll(" +", " ").strip();
	}

	/**
	 * Самое длинное совпадение: «скорость атаки» — не «скорость».
	 * @param words что просят
	 * @param stems как умение просят словами: начала слов через пробел
	 * @return длина совпадения, 0 — не о нём
	 */
	static int match(String words, List<String> stems)
	{
		return match(words, stems, null);
	}

	/** @param left сюда — слова без совпавших; {@code null} — не нужно */
	private static int match(String words, List<String> stems, StringBuilder left)
	{
		final String[] said = words.split(" ");
		int best = 0;
		for (String stem : stems)
		{
			final String[] parts = stem.split(" ");
			for (int from = 0; (from + parts.length) <= said.length; from++)
			{
				boolean same = true;
				for (int i = 0; i < parts.length; i++)
				{
					same &= said[from + i].startsWith(parts[i]);
				}
				if (same && (stem.length() > best))
				{
					best = stem.length();
					if (left != null)
					{
						left.setLength(0);
						for (int i = 0; i < said.length; i++)
						{
							left.append((i < from) || (i >= (from + parts.length)) ? said[i] + " " : "");
						}
					}
				}
			}
		}
		return best;
	}

	/**
	 * Сказано в чат пати или шёпотом.
	 * @param phantoms кто слышит
	 * @param addressed к кому обратились по имени; пусто — ко всем
	 * @param whisper отвечать шёпотом
	 * @return {@code true} — это было о бафах, и ответ дан; {@code false} — не о них или во фразе есть ещё приказ («бафни всех и за мной»): просьба принята молча, остальное разбирает {@link PhantomOrders}
	 */
	static boolean onChat(Player speaker, Map<PhantomTemplate, Player> phantoms, Collection<PhantomTemplate> addressed, String text, boolean whisper)
	{
		if (!PhantomPartyBuffs.loaded())
		{
			return false;
		}
		final Ask ask = parse(PhantomOrders.withoutNames(PhantomOrders.normalize(text)));
		if (ask == null)
		{
			return false;
		}
		// Без имени — баферам, а нет их — лекарям; остальные промолчат.
		final List<Player> hearers = new ArrayList<>();
		for (PhantomTemplate.Role role : List.of(PhantomTemplate.Role.BUFFER, PhantomTemplate.Role.HEALER))
		{
			for (PhantomTemplate template : addressed.isEmpty() ? phantoms.keySet() : addressed)
			{
				final Player phantom = phantoms.get(template);
				if ((phantom != null) && (template.getRole() == role) && (template.getProfession() == null) && PhantomSupport.canBuff(phantom) && ((ask.kind() == Kind.LIST) || ((speaker.getParty() != null) && (speaker.getParty() == phantom.getParty()))))
				{
					hearers.add(phantom);
				}
			}
			if (!hearers.isEmpty() && addressed.isEmpty())
			{
				break;
			}
		}
		if (hearers.isEmpty())
		{
			return false;
		}
		if (ask.kind() == Kind.NAMED)
		{
			return named(speaker, hearers, ask.words(), whisper);
		}

		final boolean mixed = orders(ask.rest());
		boolean said = false;
		for (Player phantom : hearers)
		{
			final String answer = answer(phantom, ask);
			// Перечислить своё может каждый, а «ок» говорит один.
			if ((answer != null) && !mixed && (!said || (ask.kind() == Kind.LIST)))
			{
				say(phantom, speaker, answer, whisper);
				said = true;
			}
		}
		return said;
	}

	/** В остатке фразы есть приказ. */
	private static boolean orders(String rest)
	{
		return !rest.isEmpty() && !PhantomOrders.parse(rest).isEmpty();
	}

	private static String answer(Player phantom, Ask ask)
	{
		final boolean sings = sings(phantom);
		switch (ask.kind())
		{
			case LIST ->
			{
				return list(phantom);
			}
			case CHANT ->
			{
				if (PhantomPartyRoster.kindOf(phantom) != PhantomPartyPlan.Kind.SHAMAN)
				{
					return null;
				}
				PhantomPartyBuffs.silent(phantom, false);
				PhantomSupport.orderBuff(phantom);
				return PhantomSpeech.line("ща пошаманю");
			}
			case SILENT ->
			{
				if (!sings)
				{
					return null;
				}
				PhantomPartyBuffs.silent(phantom, true);
				return PhantomSpeech.line("ок, без песен и танцев");
			}
			case ONLY ->
			{
				PhantomPartyBuffs.only(phantom, ask.aim());
				PhantomPartyBuffs.silent(phantom, false);
				PhantomSupport.orderBuff(phantom);
				return PhantomSpeech.line(ask.aim() == Aim.MAGE ? "ок, бафаю магов" : ask.aim() == Aim.FIGHTER ? "ок, бафаю воинов" : "ок, бафаю всех");
			}
			default ->
			{
				if (!sings)
				{
					return null;
				}
				PhantomPartyBuffs.silent(phantom, false);
				PhantomSupport.orderBuff(phantom);
				return PhantomSpeech.line("ща будет");
			}
		}
	}

	/** «Песню на скорость»: кто из слышащих умеет, тот и берётся. */
	private static boolean named(Player speaker, List<Player> hearers, String words, boolean whisper)
	{
		Player best = null;
		PhantomPartyBuffs.Entry wanted = null;
		int length = 0;
		int heard = 0;
		PhantomPartyBuffs.Entry meant = null;
		for (PhantomPartyBuffs.Entry entry : PhantomPartyBuffs.entries().values())
		{
			final int match = match(words, entry.ask());
			if (match > heard)
			{
				heard = match;
				meant = entry;
			}
			if (match <= length)
			{
				continue;
			}
			for (Player phantom : hearers)
			{
				if (phantom.getKnownSkill(entry.id()) != null)
				{
					best = phantom;
					wanted = entry;
					length = match;
					break;
				}
			}
		}
		if (meant == null)
		{
			return false;
		}
		final StringBuilder left = new StringBuilder();
		match(words, meant.ask(), left);
		final boolean mixed = orders(left.toString());
		// Просят точнее, чем он умеет («скорость атаки» у певца, который знает только бег), — это другое умение.
		if ((best == null) || (length < heard))
		{
			if (mixed)
			{
				return false;
			}
			say(hearers.get(0), speaker, PhantomSpeech.line("такого не умею"), whisper);
			return true;
		}
		// Простой баф закрыт сильным, который он кастует вместо него: его и обещает.
		if (PhantomSupport.outclassed(best, speaker, wanted.id()))
		{
			final PhantomPartyBuffs.Entry strong = PhantomPartyBuffs.entries().get(PhantomPartyBuffs.stronger(best, speaker, wanted.id()));
			wanted = strong == null ? wanted : strong;
		}
		if (mixed)
		{
			PhantomPartyBuffs.wish(best, wanted.id(), System.currentTimeMillis());
			return false;
		}
		if (PhantomPartyBuffs.has(best, speaker, wanted.id()))
		{
			say(best, speaker, PhantomSpeech.format("%s на тебе уже висит", wanted.name()), whisper);
			return true;
		}
		final Skill skill = best.getKnownSkill(wanted.id());
		if (!PhantomSupport.hasSkillSupply(best, skill))
		{
			say(best, speaker, PhantomSpeech.format("на %s руды нет", wanted.name()), whisper);
			return true;
		}
		PhantomPartyBuffs.wish(best, wanted.id(), System.currentTimeMillis());
		say(best, speaker, PhantomSpeech.format("ок, ща %s", wanted.name()), whisper);
		return true;
	}

	/** Короткий честный ответ: что умеет сейчас, главное — первым. */
	private static String list(Player phantom)
	{
		final List<String> names = new ArrayList<>();
		final boolean sings = PhantomPartyBuffs.knows(phantom);
		for (PhantomPartyBuffs.Entry entry : PhantomPartyBuffs.entries().values())
		{
			final Skill skill = phantom.getKnownSkill(entry.id());
			if ((skill != null) && ((PhantomPartyBuffs.reach(skill) != null) == sings))
			{
				names.add(entry.name());
			}
		}
		if (names.isEmpty())
		{
			return PhantomSpeech.line("бафов у меня пока нет");
		}
		final String first = String.join(", ", names.subList(0, Math.min(LISTED, names.size())));
		return names.size() <= LISTED ? PhantomSpeech.format("умею: %s", first) : PhantomSpeech.format("умею: %s и ещё %d", first, names.size() - LISTED);
	}

	private static boolean sings(Player phantom)
	{
		for (int id : PhantomPartyBuffs.entries().keySet())
		{
			final Skill skill = phantom.getKnownSkill(id);
			if ((skill != null) && skill.isDance())
			{
				return true;
			}
		}
		return false;
	}

	private static void say(Player phantom, Player speaker, String text, boolean whisper)
	{
		if (!whisper && phantom.isInParty() && (phantom.getParty() == speaker.getParty()))
		{
			phantom.getParty().broadcastCreatureSay(new CreatureSay(phantom, ChatType.PARTY, phantom.getName(), text), phantom);
			return;
		}
		speaker.sendPacket(new CreatureSay(phantom, ChatType.WHISPER, phantom.getName(), text));
	}
}
