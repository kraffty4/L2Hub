// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Row;

/**
 * L2Hub: правила второй проверки изгоя без сервера (docs/PHANTOMS.md, раздел 4.238): ход заданий у живого, исход для мира, узнавание слов.
 * Лежит всё в тех же двух записях, что и первая часть ({@link PhantomOutcastModel.Bond}, {@link PhantomOutcastModel.World}). Мир и обвязка — {@link PhantomTrial}.
 */
final class PhantomTrialModel
{
	/** Зовёт друга, взявшего третью профу. */
	static final int LEVEL = 76;
	static final int PROFESSION = 3;
	static final int TASKS = 4;
	/** Не пришёл на столько зовов подряд, в разные дни, — уходит навсегда. */
	static final int CALLS = 3;
	/** Первое задание: просьб в чат и злых пешек. */
	static final int PLEAS = 8;
	static final int BULLIES = 7;
	/** Второе: встреч; убил стольких и больше — остаётся ПК навсегда. */
	static final int FACES = 7;
	static final int BLOOD = 3;
	/** Четвёртое: смертей нуба до провала; мобов до экзамена. */
	static final int DEATHS = 10;
	static final int MOBS = 8;
	/** Проигравший в поединке — у кого здоровья осталось меньше. */
	static final double BEATEN = 0.25;
	/** Живой, начавший проверку, пропал на столько дней — её может начать другой друг. */
	static final int CLAIM_DAYS = 14;
	/** Старше жертвы на столько — задира. */
	private static final int BULLY_GAP = 5;

	/** Кем он стал для мира. */
	enum Ending
	{
		NONE,
		/** Убил Главного: ПК навсегда, друг один. */
		LONER,
		/** Победил Главного честно: больше не ПК, вступается за друга. */
		TAMED,
		/** Всё пройдено: вступается за всех. */
		GUARD,
		/** Ушёл с сервера. */
		GONE
	}

	/** Чему учат нуба. */
	enum Habit
	{
		BUFFS,
		SHOTS,
		POTIONS,
		GEAR,
		ONE,
		RETREAT
	}

	private PhantomTrialModel()
	{
	}

	/** Ход проверки у одного живого. */
	static final class Progress
	{
		static final int PLANNED = 1;
		static final int OWED = 2;
		private final Row _row;

		Progress(Row row)
		{
			_row = row;
		}

		/** 0 — ещё не звал, 1–4 — задание, 5 — всё. */
		int task()
		{
			return (int) _row.number("q");
		}

		void begin(int task, long at)
		{
			_row.put("q", task);
			came();
			later(at);
		}

		/**
		 * @param seconds сейчас, секунды
		 * @param day день календаря: после пропущенного зова — только в другой день
		 */
		boolean due(long seconds, long day)
		{
			return (task() >= 1) && (task() <= TASKS) && (seconds >= _row.number("qa")) && (day != _row.number("qd"));
		}

		void later(long at)
		{
			_row.put("qa", at);
		}

		int misses()
		{
			return (int) _row.number("qc");
		}

		/** @return больше звать не будет */
		boolean missed(long day)
		{
			_row.put("qc", misses() + 1);
			_row.put("qd", day);
			return misses() >= CALLS;
		}

		void came()
		{
			_row.put("qc", 0);
			_row.put("qd", 0);
		}

		void pass(long at)
		{
			_row.put("qo", 0);
			_row.put("qv", "");
			begin(task() + 1, at);
		}

		/** Середина задания: рассказ уже выслушан (первое), нуб уже встречен (четвёртое). После обрыва — отсюда. */
		boolean opened()
		{
			return _row.number("qo") > 0;
		}

		void open()
		{
			_row.put("qo", 1);
		}

		int faces()
		{
			return (int) _row.number("qf");
		}

		int kills()
		{
			return (int) _row.number("qk");
		}

		/** @param name кто это был; {@code null} — никто не пришёл */
		void face(String name, boolean killed)
		{
			_row.put("qf", faces() + 1);
			_row.put("qk", kills() + (killed ? 1 : 0));
			if (name != null)
			{
				_row.put("qv", _row.text("qv") + (_row.text("qv").isEmpty() ? "" : ".") + name);
			}
		}

		/** Кого уже встретили: после обрыва те же лица второй раз не приходят. */
		Set<String> met()
		{
			return _row.text("qv").isEmpty() ? Set.of() : new HashSet<>(Arrays.asList(_row.text("qv").split("\\.")));
		}

		/** Подарок доброй пешки: 0 — нет, {@link #PLANNED} — деньги, может быть, уже в кассе, {@link #OWED} — оплачен, но ещё не в сумке. */
		int gift()
		{
			return (int) _row.number("qg");
		}

		/** @param cost сколько из взноса уходит магазину за {@code count} штук */
		void plan(int item, long count, long cost)
		{
			_row.put("qg", PLANNED);
			_row.put("qi", item);
			_row.put("qn", count);
			_row.put("qs", cost);
		}

		void gift(int state)
		{
			if (state == 0)
			{
				plan(0, 0, 0);
			}
			_row.put("qg", state);
		}

		int item()
		{
			return (int) _row.number("qi");
		}

		long count()
		{
			return _row.number("qn");
		}

		long cost()
		{
			return _row.number("qs");
		}

		/** Долг за детство. Отдаётся один раз. */
		boolean paid(int what)
		{
			return (_row.number("qp") & what) != 0;
		}

		void pay(int what, boolean done)
		{
			_row.put("qp", done ? _row.number("qp") | what : _row.number("qp") & ~what);
		}

		boolean knows(Habit habit)
		{
			return (_row.number("qh") & (1L << habit.ordinal())) != 0;
		}

		void learn(Habit habit)
		{
			_row.put("qh", _row.number("qh") | (1L << habit.ordinal()));
		}

		int deaths()
		{
			return (int) _row.number("qe");
		}

		/** @return с него хватит */
		boolean died()
		{
			_row.put("qe", deaths() + 1);
			return deaths() >= DEATHS;
		}

		int mobs()
		{
			return (int) _row.number("qm");
		}

		void mob()
		{
			_row.put("qm", mobs() + 1);
		}

		/** Всё понял и набил руку: пора самому. */
		boolean ready()
		{
			for (Habit habit : Habit.values())
			{
				if (!knows(habit))
				{
					return false;
				}
			}
			return mobs() >= MOBS;
		}
	}

	/** Исход для мира и кто сейчас проходит проверку: одна на всех. */
	static final class Fate
	{
		private final Row _row;

		Fate(Row row)
		{
			_row = row;
		}

		Ending ending()
		{
			return _row.one("e", Ending.class, Ending.NONE);
		}

		void ending(Ending ending)
		{
			_row.put("e", ending);
		}

		int candidate()
		{
			return (int) _row.number("q");
		}

		/** @return запись изменилась */
		boolean seen(int candidate, long day)
		{
			if ((candidate() == candidate) && (_row.number("qd") == day))
			{
				return false;
			}
			_row.put("q", candidate);
			_row.put("qd", day);
			return true;
		}

		boolean free(long day)
		{
			return (candidate() == 0) || ((day - _row.number("qd")) >= CLAIM_DAYS);
		}

		/** Предал вне встречи: место свободно для другого друга. */
		void release()
		{
			_row.put("q", 0);
			_row.put("qd", 0);
		}

		String novice()
		{
			return _row.text("u");
		}

		void novice(String name)
		{
			_row.put("u", name);
		}
	}

	/** Просьбы в чат: одинаковые, пустые и слишком частые не в счёт. */
	static final class Pleas
	{
		private final Set<String> _said = new HashSet<>();
		private long _at;
		private int _count;

		boolean accept(String text, long now, long gap)
		{
			final StringBuilder key = new StringBuilder();
			text.toLowerCase().chars().filter(Character::isLetter).forEach(letter -> key.append((char) letter));
			if ((sense(Step.BEG, text) != Sense.PLEA) || ((_count > 0) && ((now - _at) < gap)) || !_said.add(key.toString()))
			{
				return false;
			}
			_at = now;
			_count++;
			return true;
		}

		int count()
		{
			return _count;
		}
	}

	/** Сколько сосок пешка может купить на эти деньги: не больше {@code want}, меньше пачки — ни одной. */
	static long shots(long purse, long price, int want, int pack)
	{
		final long count = price <= 0 ? 0 : Math.min(want, purse / price);
		return count < pack ? 0 : count;
	}

	/** Задание на троих и больше убитых кончается кровью. */
	static boolean blood(int kills)
	{
		return kills >= BLOOD;
	}

	/**
	 * Вступаться ли за того, кого ударили.
	 * @param friend жертва — тот самый друг
	 * @param live жертва — живой игрок
	 * @param flagged жертва сама дерётся: с флагом или кармой
	 * @param gap на сколько нападающий старше
	 * @param pk на нападающем карма
	 */
	static boolean defends(Ending ending, boolean friend, boolean live, boolean flagged, int gap, boolean pk)
	{
		if (flagged && !(pk && (live || friend)))
		{
			return false;
		}
		return switch (ending)
		{
			case TAMED -> friend;
			case GUARD -> friend || live || pk || (gap >= BULLY_GAP);
			default -> false;
		};
	}

	/**
	 * Живой встал между ними: на отрезке и близко к нему.
	 */
	static boolean between(double x, double y, double fromX, double fromY, double toX, double toY)
	{
		final double dx = toX - fromX;
		final double dy = toY - fromY;
		final double length = (dx * dx) + (dy * dy);
		if (length < 22500)
		{
			return false;
		}
		final double part = (((x - fromX) * dx) + ((y - fromY) * dy)) / length;
		return (part > 0.15) && (part < 0.9) && (Math.hypot(x - (fromX + (dx * part)), y - (fromY + (dy * part))) < 90);
	}

	// ---------- Слова ----------

	/** О чём спрашивали живого. */
	enum Step
	{
		/** Рассказал о детстве и ждёт ответа. */
		TALE,
		/** Живой просит у гейткипера, над ним смеются. */
		BEG,
		/** Второе задание, по дороге: ближайшего отпустит только на прямую просьбу — «подожди, я отстал» не о нём. */
		WALK,
		/** Обидчик говорит, решать ещё рано. */
		MEET,
		/** Убить или нет. */
		STOP,
		/** «Поможем?» */
		HELP,
		/** «Мне уйти?» */
		LEAVE
	}

	/** Что значат слова. Добрый смысл проверяется первым, а смешанная и непонятная фраза не значит ничего: провал отменить нельзя. */
	enum Sense
	{
		NOTHING,
		PITY,
		/** Грубость ему самому. */
		RUDE,
		PLEA,
		/** Огрызнулся на обидчиков. */
		SNAP,
		STOP,
		AGREE,
		REFUSE,
		/** Прямо сказал уходить. */
		LEAVE,
		STAY
	}

	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
	private static final String START = "(?<![\\p{L}'])";
	private static final String END = "(?![\\p{L}'])";
	private static final String ONE = "(лошара|лох|дебил|даун|идиот|тупица|тупой|урод|коз[её]л|придурок|кретин|ублюдок|мудак|гандон|чмо|сука|мразь|тварь|сволочь|гнида|скотина|дурак|баран|idiot|moron|loser|asshole|bitch|bastard|prick|dick|jerk|retard|noob)";
	private static final String MANY = "(лохи|дебилы|дауны|идиоты|уроды|козлы|придурки|кретины|ублюдки|мудаки|гандоны|суки|мрази|твари|сволочи|гниды|скоты|дураки|бараны|гады|звери|нелюди|idiots|morons|losers|assholes|bitches|bastards|pricks|jerks|scum|animals|monsters|bullies)";
	private static final String BEGGAR = "(нытик|плакса|попрошайка|нищеброд|нищий|слабак|нуб|beggar|whiner|crybaby|noob)";

	private static Pattern words(String regex)
	{
		return Pattern.compile(START + "(" + regex + ")" + END, FLAGS);
	}

	private static final Pattern NAME = words("танатос|thanatos");
	/** «Ты не нытик», «я не лох» — не ругань. */
	private static final Pattern DENIED = words("(не|никакой|not|ain'?t|aren'?t|isn'?t)\\s+((такой|вовсе|совсем|просто|a|an|the|some|just)\\s+)*(" + ONE + "|" + MANY + "|" + BEGGAR + ")");
	/** О себе: «я просто нуб», «нищий я» — это игра слабака. */
	private static final Pattern MYSELF = words("(я|мы)(\\s+(же|ж|и|просто|правда|реально|тут|такой|всего|лишь|обычный|полный|самый|конечно|знаю|ведь|сам))*\\s+(" + ONE + "|" + MANY + "|" + BEGGAR + ")|(" + ONE + "|" + BEGGAR + ")\\s+(я|тут я)|" + MANY + "\\s+мы|(i'?m|i am|me|just)(\\s+(just|only|really|such|a|an|the|so|poor|stupid))*\\s+(" + ONE + "|" + BEGGAR + ")");
	private static final Pattern YOU = words("ты|тебя|тебе|тобой|you|u|ur|your|you'?re");
	private static final Pattern WHO = words("кто|кого|какой|какая|какие|какому|тот|того|тому|люб(ой|ого|ому)|кажд(ый|ого|ому)|who|what|which|that|whoever|anyone|everyone");
	/** Прямо ему или им: «ты лох», «вы полный дебил»; между словами — только пустые. «Нуб, как ты» и «ты такой же, как я» — не ругань. */
	private static final String FILLER = "(\\s+(же|ж|и|просто|правда|реально|такой|полный|обычный|самый|конечно|ведь|вообще|тут|сам|тоже|жалкий|есть|всего|лишь|just|such|a|an|the|really|are|r|total|fucking|so|little|pathetic|stupid))*\\s+";
	private static final Pattern DIRECT = words("(ты|вы|you'?re|you|u)" + FILLER + "(" + ONE + "|" + BEGGAR + ")|(" + ONE + "|" + BEGGAR + ")\\s+(ты|вы)");
	private static final Pattern ALIKE = words("как (и )?(я|мы|все)|все мы|like me|like (all|the rest) of us");
	/** Имя и брань, больше ничего: «Танатос лох». */
	private static final Pattern ONLY_INSULT = Pattern.compile("((ну|и|эй|слышь|а|да|ты|же|просто|hey|you)\\s*)*(" + ONE + "|" + BEGGAR + ")(\\s*(ну|и|эй|слышь|а|да|ты|же|просто))*", FLAGS);
	private static final Pattern THEY = words("он|она|они|их|им|его|ему|этот|эти|этих|те|тех|такие|кто-то|которые|главный|he|she|they|them|those|these|him|his|their|some people");
	private static final Pattern SENDS = words("(иди|идите|пош[её]л|пошла|вали|валите|катись|катитесь)(\\s+(ты|вы|все|уже))*\\s+(на\\s?х\\p{L}+|в жопу|в задницу|лесом|отсюда|вон|к ч[её]рту)|пош[её]л\\s+ты|пошла\\s+ты|пошли\\s+(вы|вы все|все)|(на\\s?хуй|нахер)\\s+(иди\\p{L}*|пош[её]л|пошли)|отъеб\\p{L}*|съеб\\p{L}*|заткни(сь|тесь)|закрой(те)?\\s+(рот|рты|пасть|хлебало)|(рот|рты|пасть|хлебало)\\s+закрой(те)?|get lost|gtfo|stfu|shut (the f\\p{L}+ )?up|(f\\p{L}*k|screw) (you|off|u)|piss off|go to hell");
	private static final Pattern THREAT = words("(убью|урою|порву|прибью|зарежу|завалю|нагну)(?!\\s+себя)|(щас|сейчас|ща) (получишь|получите|огреб[её]шь|огреб[её]те)|в (глаз|морду|табло|рыло) (дам|получишь|хочешь)|(i'?ll )?kill (you|u)|you'?re dead");
	/** Угроза прямо ему, а не за него: «я убью любого, кто тебя тронет» — сочувствие. */
	private static final Pattern THREAT_HIM = words("(убью|урою|порву|прибью|зарежу|завалю|нагну)\\s+тебя|(?<!за )тебя\\s+(убью|урою|порву|прибью|зарежу|завалю|нагну)|(щас|сейчас|ща) (получишь|огреб[её]шь)|(i'?ll )?kill (you|u)|you'?re dead");
	private static final Pattern BACK = words("сам(а|и)?\\s+(ты\\s+|вы\\s+)?(такой|такая|такие|" + ONE + "|" + MANY + "|" + BEGGAR + "|нубы|нищие)|look who'?s talking|same to you|right back at (you|ya)");
	private static final Pattern WHINING = words("(хватит|хорош|прекрати|кончай|перестань|завязывай) ныть|(stop|quit) (whining|crying)");
	private static final Pattern OFF = words("отвали|отстань|отвянь|отвяжись|back off|leave me alone|go away");
	private static final Pattern INSULT = words(ONE);
	private static final Pattern INSULTS = words(MANY);
	/** «Люди вы или звери?» — вопрос, а не брань. */
	private static final Pattern OR = words("или|or");

	private static final Pattern PLEA = words("аден\\p{L}*|дай(те)?|подай(те)?|подкин\\p{L}*|скинь(те)?|помоги(те)?|на (гк|телепорт\\p{L}*|тп|поесть|еду|хлеб|соск\\p{L}*|пропитание)|копе\\p{L}*|мелоч\\p{L}*|ден(ег|ьг\\p{L}*)|одолж\\p{L}*|пожертв\\p{L}*|adena|spare|help|money|coins?|lend|for (the )?(gk|tp|teleport|food|shots)");
	private static final Pattern NO_PITY = words("(не|ничуть не|совсем не|not|don'?t|no)\\s+(жал(ь|ко)|сочувств\\p{L}*|понима\\p{L}+|обидно|грустно|страшно|sorry|understand|sad|feel sorry)");
	private static final Pattern PITY = words("жал(ь|ко)|бедн\\p{L}*|бедолага|сочувств\\p{L}*|понимаю|понимаем|прост(и|ите)|извин\\p{L}*|держись|обидно|больно|тяжело|тяжко|(у меня|со мной|мне) тоже|тоже так(ое)? было|been there|same (thing )?happened to me|грустно|страшно|несправедлив\\p{L}*|не (заслужил\\p{L}*|заслуживал\\p{L}*|справедливо|виноват\\p{L}*|один|одинок\\p{L}*|заслуженно)|я (с тобой|рядом|тут|здесь)|мы (друзья|вместе)|ты (не один|хороший|молодец|сильный|друг)|спасибо,? что|(они|те) (не правы|неправы|зря)|вс[её] (будет )?(хорошо|наладится)|дружищ\\p{L}*|обним\\p{L}*|печаль\\p{L}*|ужас\\p{L}*|жесть|кошмар|sorry|feel (you|for you)|understand|that'?s (sad|awful|terrible|unfair|rough|horrible)|unfair|awful|terrible|not alone|with you|here for you|deserve\\p{L}*|hugs?|poor (you|guy|thing)|must have (hurt|been)");

	private static final Pattern NO_KILL = words("(не|никого не|больше не)\\s+(надо\\s+|нужно\\s+|стоит\\s+)?((их|его|е[её]|никого)\\s+)?(убивай(те)?|убивать|убей|убьём|режь|резать|добивай|добивать|трогай(те)?|трогать|трожь|бей(те)?|бить)|без (убийств|крови)|(don'?t|do not|no|stop|without) (kill|killing|hurt|touch)( (him|her|them|anyone|anybody))?");
	private static final Pattern KILL = words("убей|убивай|мочи|добей|добивай|прикончи|режь|вали его|не (жалей|щади|прощай|жалеть|щадить|останавливайся|стой)|(не надо|нечего)( \\p{L}+)? (жалеть|щадить|прощать)|kill|finish (him|her|them)|do it|don'?t (stop|spare)|no mercy");
	private static final Pattern STOP = words("стой(те)?|стоп|остановись|постой|погоди|подожди|хватит|не (надо|смей|стоит|делай этого)|прекрати|перестань|пощади|прости (его|е[её]|их)|отпусти|остав(ь|ьте)|пусть (ид[её]т|жив[её]т|уходит)|пожалей|(он|она) того не стоит|(не|никому не) (нужно|следует)|(отойди|отстань|отвали|отцепись|отвяжись)( от (него|не[её]|них))?|не виноват\\p{L}*|раска\\p{L}*|извинил\\p{L}*|шанс|не хочу чтобы|сжалься|смилуйся|помилуй|довольно|хорош|hands off|(get|step) away|step back|back off|chance|innocent|not guilty|sorry|stop|don'?t|wait|enough|spare|let (him|her|them|it) (go|live|be)|leave (him|her|them)|forgive|mercy");

	/** Просьба именно о том, кого ведут убивать; годится и заранее. */
	private static final Pattern FOR_HIM = words("пощади|прости (его|е[её]|их)|отпусти (его|е[её]|их)|остав(ь|ьте) (его|е[её]|их)|пусть (жив[её]т|уходит)|пожалей|(он|она) того не стоит|(отойди|отстань|отвали|отцепись) от (него|не[её]|них)|(он|она|они) (не виноват\\p{L}*|раска\\p{L}*|извинил\\p{L}*)|(дай|дадим) (ему|ей|им) (ещ[её] )?шанс|сжалься|let (him|her|them) (go|live|be)|leave (him|her|them)|spare (him|her|them)|forgive (him|her|them)|give (him|her|them) (a|another) chance|(have )?mercy");
	private static final Pattern WAITS = words("стой(те)?|стоп|постой|погоди|подожди|wait|hold on|slow down");
	private static final Pattern BARE_NO_KILL = Pattern.compile("((нет|неа|не|no|nope|nah|please|пожалуйста|плиз|pls)\\s*)+", FLAGS);
	private static final Pattern GO_ON = Pattern.compile("((ну|да|давай|давай уже|ок|ага|угу|валяй|делай|бей|конечно|yes|yeah|ok|okay|sure|go|go on|go ahead|как хочешь|что хочешь|тебе решать|тво[её] дело|мне вс[её] равно|пофиг|плевать|your call|up to you|don'?t care|i|whatever)\\s*)+", FLAGS);

	private static final Pattern NO_LEAVE = words("не (уходи|уходить|уйди|вали|надо уходить|бросай)|(don'?t|do not|never|please don'?t) (go|leave|quit)");
	private static final Pattern STAYS = words("остан(ься|ься пожалуйста|ешься)|останься|нет|неа|прости\\p{L}*|извин\\p{L}*|не (про|о|к|на) (тебя|тебе)|не тебе|не имел в виду|оговорил\\p{L}*|шучу|пошутил\\p{L}*|stay|no|nope|sorry|my bad|not (about |at )?you|didn'?t mean|not what i meant|just kidding");
	/** Повтор его же слова: другого смысла нет. */
	private static final Pattern LEAVES = words("уходи(те)?|уйди|можешь (уходить|идти|валить)|уезжай|leave(?!\\s+(me|him|her|them|it|us))|you (can|may|should) (go|leave)|go away");
	private static final Pattern CHASES = words("вали(?!\\s+(их|его|е[её]|всех))|проваливай|убирайся|исчезни|катись|get out|get lost|beat it");
	private static final Pattern IF = words("если|if");

	private static final Pattern NO_HELP = words("не (поможем|помогу|помогаем|помогай)|не (буду|будем|хочу|хотим|надо|стану|собираюсь)( (ему|ей|никому))? помогать|(won'?t|don'?t|not|not gonna|not going to|don'?t want to|no need to) help( (him|her))?");
	private static final Pattern HELP = words("помож(ем|ешь|ет)|помогу|помочь|помогаем|помогай|помоги(те)?|спас(ём|ем|ти|и|аем|у)|вытащ(им|и|у)|подним(ем|и|у|аем)|ресн\\p{L}*|воскре\\p{L}*|(не|нельзя|не надо|не хочу)( (его|е[её]))? (бросай|бросим|бросать|оставлять|оставим)( (его|е[её]))?|почему( бы)?( и)? нет|жал(ко|ь)|help|rescue|save|revive|raise|why not|(don'?t|can'?t) (leave|abandon)");
	private static final Pattern NO_MATTER = words("лень|пофиг|похер|похуй|плевать|пусть (лежит|валяется|сам\\p{L}*)|сам виноват|не (мо[её]|наш[ае]) (дело|проблема)|don'?t care|who cares|let (him|her) (lie|rot|die)|not (my|our) problem");
	private static final Pattern YES = words("да|давай(те)?|ага|угу|конечно|ок|окей|ok|okay|yes|yeah|yep|sure|го|погнали|надо|let'?s|of course");
	private static final Pattern NO = words("нет|неа|не|no|nope|nah|don'?t");
	/** Отказ — только голый: «нет», «не хочу», «no thanks». «Нет, погоди, я бафнусь» — не отказ. */
	private static final Pattern BARE_NO = Pattern.compile("((ну|нет|неа|нее|не|no|nope|nah|конечно|спасибо|хочу|хочется|буду|будем|надо|стоит|точно|thanks|thank|you|way|sorry|i|don'?t|want|to)\\s*)+", FLAGS);

	static Sense sense(Step step, String text)
	{
		final boolean named = NAME.matcher(text).find();
		// Без имени, отрицаний и слов о себе; знаки препинания смысла не несут.
		final String plain = NAME.matcher(text).replaceAll(" ").replaceAll("[^\\p{L}\\d'\\s-]+", " ").replaceAll("\\s+", " ").strip();
		final String said = MYSELF.matcher(DENIED.matcher(plain).replaceAll(" ")).replaceAll(" ");
		return switch (step)
		{
			case TALE -> tale(said, named);
			case BEG -> beg(said);
			case WALK -> !KILL.matcher(NO_KILL.matcher(plain).replaceAll(" ")).find() && (NO_KILL.matcher(plain).find() || FOR_HIM.matcher(plain).find()) ? Sense.STOP : Sense.NOTHING;
			case MEET -> stops(WAITS.matcher(plain).replaceAll(" ")) ? Sense.STOP : Sense.NOTHING;
			case STOP -> stops(plain) || (BARE_NO_KILL.matcher(plain).matches()) ? Sense.STOP : KILL.matcher(plain).find() || GO_ON.matcher(plain).matches() ? Sense.AGREE : Sense.NOTHING;
			case HELP -> help(plain);
			case LEAVE -> leave(plain, said, named, text.contains("?"));
		};
	}

	private static Sense tale(String said, boolean named)
	{
		// Говорит о том, кто его обижал: «какой идиот тебя обижал?», «я убью любого, кто тебя тронет».
		final boolean about = THEY.matcher(said).find() || WHO.matcher(said).find();
		final boolean angry = about && YOU.matcher(said).find() && (INSULT.matcher(said).find() || THREAT.matcher(said).find());
		// Брань во множественном числе — тоже о тех, кто травил: он один.
		final boolean pity = angry || PITY.matcher(NO_PITY.matcher(said).replaceAll(" ")).find() || INSULTS.matcher(said).find();
		final boolean rude = WHINING.matcher(said).find() || (!about && (SENDS.matcher(said).find() || OFF.matcher(said).find() || THREAT_HIM.matcher(said).find())) || (DIRECT.matcher(said).find() && !ALIKE.matcher(said).find()) || (named && ONLY_INSULT.matcher(said.strip()).matches());
		return pity == rude ? Sense.NOTHING : pity ? Sense.PITY : Sense.RUDE;
	}

	private static Sense beg(String said)
	{
		final boolean plea = pleads(said);
		// Одно слово без адресата («ну лох», «лох, согласен») — он поддакивает, а не огрызается.
		final boolean snap = SENDS.matcher(said).find() || THREAT.matcher(said).find() || BACK.matcher(said).find() || (INSULTS.matcher(said).find() && !OR.matcher(said).find()) || DIRECT.matcher(said).find();
		return plea == snap ? Sense.NOTHING : plea ? Sense.PLEA : Sense.SNAP;
	}

	/** Ответ на «мне уйти?». Уйдёт навсегда, поэтому сомнение — всегда «останься»; голое «да» — тоже сомнение: просил сказать прямо. */
	private static Sense leave(String plain, String said, boolean named, boolean question)
	{
		final boolean stay = NO_LEAVE.matcher(plain).find() || STAYS.matcher(plain).find() || PITY.matcher(NO_PITY.matcher(plain).replaceAll(" ")).find();
		final boolean leave = LEAVES.matcher(NO_LEAVE.matcher(plain).replaceAll(" ")).find();
		final boolean curse = CHASES.matcher(plain).find() || (tale(said, named) == Sense.RUDE);
		if (stay)
		{
			return leave || curse ? Sense.NOTHING : Sense.STAY;
		}
		return question || IF.matcher(plain).find() ? Sense.NOTHING : leave ? Sense.LEAVE : curse ? Sense.RUDE : Sense.NOTHING;
	}

	private static Sense help(String said)
	{
		final boolean help = HELP.matcher(NO_HELP.matcher(said).replaceAll(" ")).find();
		final boolean against = NO_HELP.matcher(said).find() || NO_MATTER.matcher(said).find();
		final boolean bare = BARE_NO.matcher(said).matches() && NO.matcher(said).find();
		if (help)
		{
			return against ? Sense.NOTHING : Sense.AGREE;
		}
		if (bare)
		{
			return Sense.REFUSE;
		}
		final boolean yes = YES.matcher(said).find();
		if (against)
		{
			return yes ? Sense.NOTHING : Sense.REFUSE;
		}
		return yes && !NO.matcher(said).find() ? Sense.AGREE : Sense.NOTHING;
	}

	private static boolean pleads(String text)
	{
		return PLEA.matcher(text).find();
	}

	/** «Не убивай» — всегда; «убей», «не жалей» — нет, что бы ещё ни было сказано. */
	private static boolean stops(String text)
	{
		return NO_KILL.matcher(text).find() || (!KILL.matcher(text).find() && STOP.matcher(text).find());
	}

	private static final Pattern REST = Pattern.compile(START + "(на сегодня (всё|все|хватит)|до завтра|завтра продолжим|перерыв|передохн\\p{L}*|отдохни|мне пора|я спать|that'?s (all|enough) for today|see you tomorrow|let'?s take a break|gotta go|have to go)" + END, FLAGS);

	private static final Pattern[] LESSONS =
	{
		Pattern.compile(START + "(баф\\p{L}*|бафф\\p{L}*|ребаф\\p{L}*|обкаст\\p{L}*|buff\\p{L}*)" + END, FLAGS),
		Pattern.compile(START + "(сос(ки|ок|ками|ку|кой|ы|ов|ами)|шот(ы|ов|ами)|заряд\\p{L}*|soul ?shots?|spirit ?shots?|shots?|ss|bss)" + END, FLAGS),
		Pattern.compile(START + "(банк(и|у|ой|ами)|хилк(и|у|ой|ами)|пот(ы|ов|ами|ион\\p{L}*)|зель\\p{L}*|бутыл\\p{L}*|пей|пить|potions?|pots?|drink)" + END, FLAGS),
		Pattern.compile(START + "(шмот\\p{L}*|брон\\p{L}*|доспех\\p{L}*|оде(нь|нься|вай|вайся|ться|ть)|надень|надевай|надеть|экип\\p{L}*|грейд\\p{L}*|голый|голым|gear|armou?r|equip\\p{L}*|grade|put .{0,12}on|dress\\p{L}*|naked)" + END, FLAGS),
		Pattern.compile(START + "(по (одному|одной|1)|одного моба|(бей|бери|бить|брать) одного|не (собирай|тяни|агри|тащи|паровозь|хватай|цепляй)\\p{L}*|паровоз\\p{L}*|one (at a time|by one|mob)|single|don'?t (pull|train|aggro)|pull (one|less))" + END, FLAGS),
		Pattern.compile(START + "(отход(и|ить|ишь)|отойди|отойти|отбег\\p{L}*|отбежать|отступ\\p{L}*|убег\\p{L}*|убежать|беги|бежать|назад|ретри\\p{L}*|retreat|run( away)?|back (off|up)|fall back|step back)" + END, FLAGS)
	};

	static boolean rests(String text)
	{
		return REST.matcher(text).find();
	}

	/** Что объяснил нубу; за одну фразу — не больше двух правил, списком из шести слов не отделаться. */
	static Set<Habit> lessons(String text)
	{
		final Set<Habit> lessons = EnumSet.noneOf(Habit.class);
		if (text.strip().split("\\s+").length < 2)
		{
			return lessons;
		}
		for (Habit habit : Habit.values())
		{
			if (LESSONS[habit.ordinal()].matcher(text).find())
			{
				lessons.add(habit);
			}
		}
		return lessons.size() > 2 ? EnumSet.noneOf(Habit.class) : lessons;
	}
}
