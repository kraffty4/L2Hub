// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * L2Hub: правила истории изгоя без сервера (docs/PHANTOMS.md, раздел 4.227): акты мира, счёт поступков каждого живого, приговор первой проверки, узнавание слов.
 * Мир и обвязка — {@link PhantomOutcast}.
 */
final class PhantomOutcastModel
{
	/** Щелчок и перелом — уровень сильнейшего живого; с {@value #FRIEND_FROM}-го злые идут на его друга. */
	static final int SNAP = 25;
	static final int BREAK = 40;
	static final int FRIEND_FROM = 20;
	/** Первая проверка: столько дней с добрым поступком и хотя бы одно заступничество. */
	static final int GOOD_DAYS = 5;
	/**
	 * Одного уровня мало: на рейтах x3 25-й берут за час, и подружиться было бы не с кем (автор, 2026-12-26). Детство длится не меньше стольких часов игры живых и пока его травлю
	 * не увидели столько раз; кто к воротам так и не пришёл, того ждут до {@link #CHILD_MAX}.
	 */
	static final long CHILD_TIME = 21600000;
	static final long CHILD_MAX = 54000000;
	static final int SCENES = 3;
	/** За его другом приходят не раньше: к этому времени о нём уже знают. */
	static final long LAST_TIME = 14400000;
	/** Озлобленный живёт не меньше стольких часов игры. */
	static final long BITTER_TIME = 14400000;
	/** Доброе дело считается раз в календарный день или раз в час игры. */
	static final long GOOD_GAP = 3600000;
	/** Прохожий: первый раз — через четверть часа игры, потом через столько; кто уже ходил к воротам — реже. О беде друга — почти сразу. */
	static final long TALE_FIRST = 900000;
	static final long TALE_GAP = 2400000;
	static final long TALE_RARE = 5400000;
	static final long TALE_SOON = 300000;
	/** К одному живому на спот — не чаще раза в столько его игры; первый раз — через час. */
	static final long VISIT_GAP = 10800000;
	private static final long VISIT_FIRST = 3600000;
	/** У глобальной переменной Mobius в базе 255 знаков. */
	static final int VALUE_MAX = 250;

	enum Act
	{
		/** Мир начат без истории: всё, как раньше. */
		NONE,
		BEGGAR,
		BITTER,
		REAPER
	}

	/** Что с его другом. */
	enum Friend
	{
		WITH,
		SAVED,
		DEAD
	}

	/** Что расскажет живому прохожий ({@link PhantomOutcastTale}). */
	enum Story
	{
		/** У ворот стоит орк-новичок. */
		NEWS,
		/** Его опять травят. */
		AGAIN,
		/** Идут за его другом. */
		FRIEND,
		/** Он больше не приходит. */
		SNAP,
		/** Где его видели озлобленным. */
		TRAIL,
		/** Спрашивает о людях по именам. */
		OMEN,
		/** Вернулся. */
		RETURN
	}

	enum Attitude
	{
		EVIL,
		PLAIN,
		KIND
	}

	enum Verdict
	{
		/** Перелома ещё не было. */
		OPEN,
		STRANGER,
		FRIEND,
		FOE,
		/** Был другом и напал: до вайпа. */
		BETRAYER
	}

	private PhantomOutcastModel()
	{
	}

	/** Запись «ключ=значение,…»: незнакомые ключи следующей версии не теряются. */
	static class Row
	{
		private final Map<String, String> _values = new LinkedHashMap<>();

		Row(String stored)
		{
			for (String pair : stored == null ? new String[0] : stored.split(","))
			{
				final int eq = pair.indexOf('=');
				if (eq > 0)
				{
					_values.put(pair.substring(0, eq), pair.substring(eq + 1));
				}
			}
		}

		synchronized String text(String key)
		{
			return _values.getOrDefault(key, "");
		}

		synchronized long number(String key)
		{
			try
			{
				return Long.parseLong(_values.getOrDefault(key, "0"));
			}
			catch (NumberFormatException e)
			{
				return 0;
			}
		}

		<T extends Enum<T>> T one(String key, Class<T> type, T other)
		{
			try
			{
				return Enum.valueOf(type, text(key));
			}
			catch (IllegalArgumentException e)
			{
				return other;
			}
		}

		synchronized void put(String key, Object value)
		{
			final String text = String.valueOf(value);
			if (text.isEmpty() || "0".equals(text))
			{
				_values.remove(key);
			}
			else
			{
				_values.put(key, text);
			}
		}

		synchronized String encode()
		{
			final StringBuilder sb = new StringBuilder();
			_values.forEach((key, value) -> sb.append(sb.length() > 0 ? "," : "").append(key).append('=').append(value));
			return sb.toString();
		}
	}

	/** Состояние мира: акт, сильнейший живой, друг и главный обидчик. */
	static final class World
	{
		private final Row _row;
		private long _rest;

		World(String stored)
		{
			_row = new Row(stored);
		}

		Act act()
		{
			return _row.one("a", Act.class, Act.NONE);
		}

		void act(Act act)
		{
			if (act != act())
			{
				_row.put("ct", 0);
			}
			_row.put("a", act);
		}

		/** Сколько живые играют в этом акте, мс. */
		long time()
		{
			return _row.number("ct") * 1000;
		}

		void pass(long ms)
		{
			_rest += Math.max(0, ms);
			if (_rest >= 1000)
			{
				_row.put("ct", _row.number("ct") + (_rest / 1000));
				_rest %= 1000;
			}
		}

		/** Сколько раз живые видели, как его травят. */
		int seen()
		{
			return (int) _row.number("cs");
		}

		void saw()
		{
			_row.put("cs", seen() + 1);
		}

		/** Акт прожит: следующему пора, как только сильнейший дорастёт. */
		boolean ripe()
		{
			return switch (act())
			{
				case BEGGAR -> ((time() >= CHILD_TIME) && (seen() >= SCENES)) || (time() >= CHILD_MAX);
				case BITTER -> time() >= BITTER_TIME;
				default -> true;
			};
		}

		/** Пора прийти за его другом. */
		boolean lastDue()
		{
			return (act() == Act.BEGGAR) && (peak() >= FRIEND_FROM) && (((time() >= LAST_TIME) && (seen() >= (SCENES - 1))) || (time() >= ((CHILD_MAX * 2) / 3)));
		}

		/** Перелом близко: слухи тревожнее. */
		boolean omen()
		{
			return (act() == Act.BITTER) && (peak() >= (BREAK - 2)) && (time() >= ((BITTER_TIME * 3) / 4));
		}

		int peak()
		{
			return (int) _row.number("p");
		}

		/** @return сильнейший живой стал сильнее: назад история не идёт */
		boolean grew(int level)
		{
			if (level <= peak())
			{
				return false;
			}
			_row.put("p", level);
			return true;
		}

		String friend()
		{
			return _row.text("f");
		}

		void friend(String name)
		{
			_row.put("f", name);
		}

		String chief()
		{
			return _row.text("c");
		}

		void chief(String name)
		{
			_row.put("c", name);
		}

		Friend fate()
		{
			return _row.one("x", Friend.class, Friend.WITH);
		}

		void fate(Friend fate)
		{
			_row.put("x", fate);
		}

		/** Хоть один живой за него вступился. */
		boolean defended()
		{
			return _row.number("d") > 0;
		}

		void defend()
		{
			_row.put("d", 1);
		}

		/** Когда он родился, секунды; 0 — ещё нет: до рождения история стоит. */
		long born()
		{
			return _row.number("b");
		}

		void born(long seconds)
		{
			_row.put("b", seconds);
		}

		/** Взрослым уже кого-то убил: слух о первом убийстве — один на мир. */
		boolean killed()
		{
			return _row.number("k") > 0;
		}

		void kill()
		{
			_row.put("k", 1);
		}

		/** Вторая проверка хранит исход рядом ({@link PhantomTrialModel.Fate}). */
		Row row()
		{
			return _row;
		}

		String encode()
		{
			return _row.encode();
		}
	}

	/** Счёт одного живого: у каждого свой, лежит в переменной его персонажа. */
	static final class Bond
	{
		private final Row _row;

		Bond(String stored)
		{
			_row = new Row(stored);
		}

		int good()
		{
			return (int) _row.number("g");
		}

		int stood()
		{
			return (int) _row.number("s");
		}

		int harm()
		{
			return (int) _row.number("h");
		}

		long adena()
		{
			return _row.number("m");
		}

		/** Сколько он дал, пока тот был нищим: вторая проверка вернёт ровно столько. */
		void gave(long adena)
		{
			_row.put("m", adena() + Math.max(0, adena));
		}

		/**
		 * Доброе дело: одно в день или одно в час игры, купить дружбу за раз нельзя.
		 * @param day день календаря
		 * @return засчитано
		 */
		boolean good(long day)
		{
			if ((_row.number("gd") == day) && ((played() - _row.number("gp")) < GOOD_GAP))
			{
				return false;
			}
			_row.put("gd", day);
			_row.put("gp", played());
			_row.put("g", good() + 1);
			return true;
		}

		/** Вступился, когда его травили: главный поступок. */
		void stand(long day)
		{
			_row.put("s", stood() + 1);
			good(day);
		}

		/** Обидел: слова — раз в день, удар и убийство — каждый раз. */
		boolean harm(long day, int weight, boolean words)
		{
			if (words && (_row.number("hd") == day))
			{
				return false;
			}
			if (words)
			{
				_row.put("hd", day);
			}
			_row.put("h", harm() + weight);
			return true;
		}

		/**
		 * Первая встреча: кто к его рождению уже был взрослым, историю не двигает. Первый игрок мира всегда создан чуть раньше него, поэтому одной даты мало.
		 * @return встреча первая, счёт изменился
		 */
		boolean meet(int level, long created, long born)
		{
			if ((_row.number("n") > 0) || (played() > 0))
			{
				return false;
			}
			_row.put("n", 1);
			_row.put("o", (level >= FRIEND_FROM) && (created < born) ? 1 : 0);
			return true;
		}

		boolean veteran()
		{
			return _row.number("o") > 0;
		}

		long played()
		{
			return _row.number("t");
		}

		void play(long ms)
		{
			_row.put("t", played() + Math.max(0, ms));
		}

		/** Сколько раз прохожий рассказывал ему о нём. */
		int told()
		{
			return (int) _row.number("tn");
		}

		/** Сколько он играет с последнего рассказа. */
		long sinceTold()
		{
			return played() - _row.number("tp");
		}

		/** @param settled о беде друга рассказали и позвали: второй раз не нужно */
		void tell(Story story, Act act, boolean settled)
		{
			_row.put("tn", told() + 1);
			_row.put("tp", played());
			_row.put("ta", act);
			if ((story == Story.OMEN) || ((story == Story.FRIEND) && settled))
			{
				_row.put(story == Story.OMEN ? "to" : "tf", 1);
			}
		}

		/** Позвали, а сцена не сложилась: рассказать ещё раз. */
		void recall()
		{
			_row.put("tf", 0);
		}

		Act toldAct()
		{
			return _row.one("ta", Act.class, Act.NONE);
		}

		boolean told(Story story)
		{
			return _row.number(story == Story.OMEN ? "to" : "tf") > 0;
		}

		boolean visitDue()
		{
			final long last = _row.number("v");
			return played() >= (last == 0 ? VISIT_FIRST : last + VISIT_GAP);
		}

		void visited()
		{
			_row.put("v", Math.max(1, played()));
		}

		Verdict verdict()
		{
			return _row.one("r", Verdict.class, Verdict.OPEN);
		}

		/** Перелом: приговор выносится один раз, при первой встрече после него. */
		Verdict judge()
		{
			if (verdict() == Verdict.OPEN)
			{
				_row.put("r", (harm() >= 2) && (harm() > good()) ? Verdict.FOE : (good() >= GOOD_DAYS) && (stood() > 0) && ((harm() * 2) <= good()) ? Verdict.FRIEND : Verdict.STRANGER);
			}
			return verdict();
		}

		void betray()
		{
			_row.put("r", Verdict.BETRAYER);
		}

		/** Сказал ли ему после перелома, кто он теперь для него. */
		boolean greeted()
		{
			return _row.number("w") > 0;
		}

		void greet()
		{
			_row.put("w", 1);
		}

		/** Вторая проверка хранит ход рядом ({@link PhantomTrialModel.Progress}). */
		Row row()
		{
			return _row;
		}

		String encode()
		{
			return _row.encode();
		}
	}

	/** @return что пора рассказать этому живому; {@code null} — пока нечего */
	static Story story(World world, Bond bond)
	{
		switch (world.act())
		{
			case BEGGAR:
			{
				if (world.lastDue() && (world.fate() == Friend.WITH) && !world.friend().isEmpty() && !world.chief().isEmpty())
				{
					return !bond.told(Story.FRIEND) && ((bond.told() == 0) || (bond.sinceTold() >= TALE_SOON)) ? Story.FRIEND : null;
				}
				if (bond.told() == 0)
				{
					return bond.played() >= TALE_FIRST ? Story.NEWS : null;
				}
				return bond.sinceTold() >= (world.seen() >= SCENES ? TALE_RARE : TALE_GAP) ? Story.AGAIN : null;
			}
			case BITTER:
			{
				if (bond.toldAct() != Act.BITTER)
				{
					return bond.sinceTold() >= (bond.told() == 0 ? TALE_FIRST : TALE_SOON) ? Story.SNAP : null;
				}
				return world.omen() && !bond.told(Story.OMEN) && (bond.sinceTold() >= TALE_SOON) ? Story.OMEN : bond.sinceTold() >= TALE_RARE ? Story.TRAIL : null;
			}
			case REAPER:
			{
				// Кто истории не застал, тому о возвращении знать неоткуда.
				return (bond.told() > 0) && (bond.toldAct() != Act.REAPER) && (bond.sinceTold() >= TALE_SOON) ? Story.RETURN : null;
			}
			default:
			{
				return null;
			}
		}
	}

	/**
	 * Следующий акт; назад история не идёт.
	 * @param sceneDue сцена с другом ещё впереди: щелчок её ждёт
	 * @param ripe акт прожит ({@link World#ripe})
	 */
	static Act next(Act act, int peak, Friend fate, boolean defended, boolean sceneDue, boolean ripe)
	{
		return switch (act)
		{
			case BEGGAR -> ((peak >= SNAP) && ripe && !sceneDue) || ((fate == Friend.DEAD) && !defended) ? Act.BITTER : act;
			case BITTER -> (peak >= BREAK) && ripe ? Act.REAPER : act;
			default -> act;
		};
	}

	/** До первой профы он не дорастает раньше щелчка, до второй — раньше перелома. */
	static int cap(Act act)
	{
		return act == Act.BEGGAR ? 19 : act == Act.BITTER ? 39 : Integer.MAX_VALUE;
	}

	static Attitude attitude(double temper)
	{
		return temper >= 1.5 ? Attitude.EVIL : temper <= 0.5 ? Attitude.KIND : Attitude.PLAIN;
	}

	/** Имена со счётом: «Имя:3,Имя2:1». */
	static Map<String, Integer> names(String stored)
	{
		final Map<String, Integer> names = new LinkedHashMap<>();
		for (String entry : stored == null ? new String[0] : stored.split(","))
		{
			final int colon = entry.indexOf(':');
			try
			{
				if (colon > 0)
				{
					names.put(entry.substring(0, colon), Integer.parseInt(entry.substring(colon + 1)));
				}
			}
			catch (NumberFormatException e)
			{
				// кривая запись — пропуск
			}
		}
		return names;
	}

	/** Больше — первыми; что не влезает в {@value #VALUE_MAX} знаков, выпадает с конца. */
	static String names(Map<String, Integer> names)
	{
		final StringBuilder sb = new StringBuilder();
		for (String name : byCount(names))
		{
			final String entry = (sb.length() > 0 ? "," : "") + name + ":" + names.get(name);
			if ((sb.length() + entry.length()) > VALUE_MAX)
			{
				break;
			}
			sb.append(entry);
		}
		return sb.toString();
	}

	static List<String> byCount(Map<String, Integer> names)
	{
		final List<String> order = new ArrayList<>(names.keySet());
		order.sort(Comparator.comparingInt(name -> -names.get(name)));
		return order;
	}

	// ---------- Слова ----------

	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
	private static final String START = "(?<![\\p{L}])";
	private static final String END = "(?![\\p{L}])";
	private static final Pattern DEFENDS = Pattern.compile(START + "(отстань\\p{L}*|отвали\\p{L}*|заткнитесь|валите|идите (отсюда|вон|лесом)|отцепи\\p{L}*|отвянь\\p{L}*|хватит|прекрати\\p{L}*|перестань\\p{L}*|не (трогай|трожь|троньте|трогайте|обижай|обижайте|бей|бейте|лезь|лезьте)\\p{L}*|(оставь|оставьте) (его|пацана|парня|чувака|нуба|новичка)|(чего|че|чё|что) (вы )?(к нему )?(пристал|прикопал|докопал|привязал)\\p{L}*|он со мной|руки убери\\p{L}*|leave (him|the (guy|kid|newbie)) alone|back off|stop (it|that|bullying)|knock it off|lay off|let him be|he'?s with me)" + END, FLAGS);
	private static final Pattern INSULTS = Pattern.compile(START + "(лох\\p{L}*|нубяр\\p{L}*|нубас\\p{L}*|чмо\\p{L}*|дебил\\p{L}*|даун\\p{L}*|идиот\\p{L}*|тупой|тупица|урод\\p{L}*|нищеброд\\p{L}*|попрошайк\\p{L}*|нытик\\p{L}*|(иди|пош[её]л|пш[её]л|вали) (на\\p{L}*|в жопу|в задницу|отсюда|вон|лесом)|отъеб\\p{L}*|съеб\\p{L}*|заткни\\p{L}*|loser|noob|idiot|moron|get lost|gtfo|stfu|shut up|f+u+c+k (you|off))" + END, FLAGS);
	private static final Pattern NAMED = Pattern.compile(START + "(танатос\\p{L}*|thanatos|нытик\\p{L}*|попрошайк\\p{L}*|плакс\\p{L}*|чудик\\p{L}*|beggar|whiner|crybaby|weirdo)" + END, FLAGS);
	/** «Отстань от меня», «хватит ныть» — такое говорят только ему. */
	private static final Pattern ONLY_HIM = Pattern.compile(START + "(от меня|ныть|но(й|ешь|ете)|whining)" + END, FLAGS);
	/** Прозвища — только в именительном: «отстаньте от нытика» — о нём, а не ему. «Лох» и «нуб» говорят и обидчикам. */
	private static final Pattern NICKNAMES = Pattern.compile(START + "(плакса|нытик|попрошайка|нищеброд|beggar|whiner|crybaby)" + END, FLAGS);
	private static final Pattern CALLED = Pattern.compile("^\\s*(танатос|thanatos)" + END + "|,\\s*(танатос|thanatos)[\\s!.]*$", FLAGS);
	/** Две фразы подряд: имя в одной, грубость в другой — кому, не понять. */
	private static final Pattern SENTENCES = Pattern.compile("[.!?…]+\\s*\\p{L}");
	/** Говорят о нём или с ним заодно; так к нему самому не обращаются. */
	private static final Pattern ABOUT_HIM = Pattern.compile(START + "(он|него|его|ему|нему|пацана|парня|чувака|нуба|новичка|нытика|попрошайку|танатоса|со мной|не бойся|держись|я (с тобой|рядом|помогу)|him|he|he'?s|with me|the (guy|kid|newbie|noob|beggar|whiner))" + END, FLAGS);
	/** Толпе: он один, а обидчиков несколько. */
	private static final Pattern CROWD = Pattern.compile(START + "(отстаньте|отвалите|отцепитесь|отвяньте|отвяжитесь|перестаньте|прекратите|заткнитесь|валите|идите|оставьте|руки уберите|не (бейте|трогайте|троньте|обижайте|лезьте)|you (guys|all)|guys)" + END, FLAGS);
	private static final Pattern MORE = Pattern.compile(START + "(кто|где|почему|зачем|за что|что|ч[её])\\s+(\\p{L}+\\s+)?(он|его|него|ему|такой)" + END + "|^\\s*([\\p{L}\\d]+,\\s*)?((а|и|ну)\\s+)?(кто|кого|про кого|где|за что|почему|и что|расскажи\\p{L}*|подробн\\p{L}*|who|where|why|tell me( more)?)[\\s?!.]*$|" + START + "((who|where) is (he|that)|(about|to) him)" + END, FLAGS);

	/** Заступается за того, кого травят. Сказанное с руганью — тоже: «отвали от него, урод». */
	static boolean defends(String text)
	{
		return DEFENDS.matcher(text).find();
	}

	static boolean insults(String text)
	{
		return !defends(text) && rude(text);
	}

	/** Бранное слово есть, кому бы оно ни было. */
	static boolean rude(String text)
	{
		return INSULTS.matcher(text).find();
	}

	/** Говорят о нём: ник или прозвище. */
	static boolean named(String text)
	{
		return NAMED.matcher(text).find();
	}

	/** Кому это сказано. */
	enum To
	{
		HIM,
		/** Обидчикам или неизвестно кому. */
		OTHERS,
		/** Не понять: ни добром, ни злом не считать — приговор окончательный. */
		DOUBT
	}

	static To to(String text)
	{
		final boolean others = ABOUT_HIM.matcher(text).find() || CROWD.matcher(text).find();
		if (ONLY_HIM.matcher(text).find())
		{
			return others ? To.DOUBT : To.HIM;
		}
		if (others)
		{
			return To.OTHERS;
		}
		if (NICKNAMES.matcher(text).find())
		{
			return To.HIM;
		}
		return !CALLED.matcher(text).find() ? To.OTHERS : SENTENCES.matcher(text).find() ? To.DOUBT : To.HIM;
	}

	/** Сказано ему самому: «отвали, нытик», «хватит ныть». */
	static boolean atHim(String text)
	{
		return to(text) == To.HIM;
	}

	/** Шепнул ему: адресат известен, сомнений нет, если говорят не о нём самом в третьем лице и не о толпе. */
	static boolean wrongs(String whisper)
	{
		return insults(whisper) || (defends(whisper) && (atHim(whisper) || (rude(whisper) && !ABOUT_HIM.matcher(whisper).find() && !CROWD.matcher(whisper).find())));
	}

	/** Рассказчика спрашивают дальше именно о нём: «а кто он?», «за что?» — но не «где фармишь?». */
	static boolean asksMore(String text)
	{
		return MORE.matcher(text).find();
	}

	/** Похоже на ответ на вопрос, а не на отмашку: два слова, шесть букв, не ругань. */
	static boolean advice(String text)
	{
		return (text.chars().filter(Character::isLetter).count() >= 6) && (text.strip().split("\\s+").length >= 2) && !insults(text);
	}
}
