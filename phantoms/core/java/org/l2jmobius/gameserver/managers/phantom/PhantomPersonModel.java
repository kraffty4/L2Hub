// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.PhantomRelations.Relation;

/**
 * L2Hub: правила «один человек — два героя» (docs/PHANTOMS.md, раздел 4.188) без сервера: подбор пар, запись, чья очередь играть, перенос отношений.
 * Мир, базу и чат держит {@link PhantomPersons}.
 */
final class PhantomPersonModel
{
	/** Одна смена, мс: за это время человек сам героя не меняет. */
	private static final long SHIFT = 3 * 3600000L;
	/** В стольких сменах из ста человек играет твинком. */
	private static final int TWIN_SHARE = 33;
	/** Герой наиграл сверх записанного больше стольких секунд — жил своей жизнью, пока ключ был выключен. Меньше — отставание сохранения. */
	private static final long OWN_LIFE = 900;
	private static final int DWARVEN_FIGHTER = 53;
	/** Сколько причин хранит отношение: как у {@link PhantomRelations}. */
	private static final int REASONS = 3;

	/** Чем герой полезен основному. {@code FIGHTER} — сам основной. */
	enum Kind
	{
		FIGHTER,
		HEALER,
		BUFFER,
		DWARF,
		TANK;

		static Kind of(PhantomTemplate template)
		{
			final PhantomTemplate.Role role = template.getRole();
			return template.getStartClassId() == DWARVEN_FIGHTER ? DWARF : role == PhantomTemplate.Role.HEALER ? HEALER : role == PhantomTemplate.Role.BUFFER ? BUFFER : role == PhantomTemplate.Role.TANK ? TANK : FIGHTER;
		}
	}

	private static final Kind[] USEFUL =
	{
		Kind.HEALER,
		Kind.BUFFER,
		Kind.DWARF,
		Kind.TANK
	};

	record Candidate(String name, Kind kind, boolean female)
	{
	}

	/**
	 * @param index номер человека: при меньшем {@code HunterPersonCount} играют первые
	 * @param main основной герой, он же имя человека
	 * @param twin второй герой
	 * @param hero кем играет: 0 — основной, 1 — твинк
	 * @param carrier чья память о людях свежая: кто играл последним; −1 — ещё не сводили
	 * @param idle сколько секунд наиграл другой, когда передал память
	 */
	record Person(int index, String main, String twin, int hero, int carrier, long idle)
	{
		String name(int which)
		{
			return which == 0 ? main : twin;
		}

		Person withHero(int now)
		{
			return new Person(index, main, twin, now, carrier, idle);
		}

		Person withCarrier(int now, long other)
		{
			return new Person(index, main, twin, hero, now, other);
		}
	}

	private PhantomPersonModel()
	{
	}

	// ---------- Запись ----------

	static String encode(Person p)
	{
		return p.index() + ":" + p.twin() + ":" + p.hero() + ":" + p.carrier() + ":" + p.idle();
	}

	/**
	 * @return человек или {@code null}: кривая запись
	 */
	static Person decode(String main, String stored)
	{
		final String[] parts = stored == null ? new String[0] : stored.split(":", -1);
		if ((parts.length != 5) || main.isEmpty() || parts[1].isEmpty() || parts[1].equalsIgnoreCase(main))
		{
			return null;
		}
		try
		{
			final Person p = new Person(Integer.parseInt(parts[0]), main, parts[1], Integer.parseInt(parts[2]), Integer.parseInt(parts[3]), Long.parseLong(parts[4]));
			return (p.index() < 0) || (p.hero() < 0) || (p.hero() > 1) || (p.carrier() < -1) || (p.carrier() > 1) || (p.idle() < 0) ? null : p;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	// ---------- Подбор ----------

	/**
	 * Порядок — из имён, а не из случая: на той же таблице люди те же. Основной — боец, твинк — полезный ему герой того же пола, виды по очереди.
	 * @param all кто годится: без лишних, ушедших и секретных
	 * @param taken кто уже в паре
	 * @param index номер первого нового
	 * @param count сколько набрать
	 */
	static List<Person> pick(List<Candidate> all, Set<String> taken, int index, int count)
	{
		final List<Candidate> mains = new ArrayList<>();
		final List<Candidate> twins = new ArrayList<>();
		for (Candidate c : all)
		{
			if (!taken.contains(c.name()))
			{
				(c.kind() == Kind.FIGHTER ? mains : twins).add(c);
			}
		}
		mains.sort(Comparator.comparingInt((Candidate c) -> mix(c.name(), 0, "main", Integer.MAX_VALUE)).thenComparing(Candidate::name));
		twins.sort(Comparator.comparingInt((Candidate c) -> mix(c.name(), 0, "twin", Integer.MAX_VALUE)).thenComparing(Candidate::name));

		final List<Person> found = new ArrayList<>();
		for (Candidate main : mains)
		{
			if (found.size() >= count)
			{
				break;
			}
			final int next = index + found.size();
			for (int i = 0; i < USEFUL.length; i++)
			{
				final Kind kind = USEFUL[(next + i) % USEFUL.length];
				final Candidate twin = twins.stream().filter(c -> (c.kind() == kind) && (c.female() == main.female())).findFirst().orElse(null);
				if (twin != null)
				{
					twins.remove(twin);
					found.add(new Person(next, main.name(), twin.name(), 0, -1, 0));
					break;
				}
			}
		}
		return found;
	}

	// ---------- Чья очередь ----------

	/**
	 * Кем человек хочет играть. Сначала то, что от него не зависит: герой ушёл насовсем — остаётся другой. Потом люди: у кого встреча, тот и нужен; просьба друга. Потом смены.
	 * @param can герой есть в мире (не ушёл насовсем, не сверх предела)
	 * @param meets герой договорился с тем, кто сейчас в игре
	 * @param asked о ком попросил друг; −1 — никто
	 * @return 0 — основной, 1 — твинк, −1 — некем
	 */
	static int choose(Person p, boolean[] can, boolean[] meets, int asked, long now)
	{
		if (can[0] != can[1])
		{
			return can[0] ? 0 : 1;
		}
		if (!can[0])
		{
			return -1;
		}
		if (meets[0] != meets[1])
		{
			return meets[0] ? 0 : 1;
		}
		if (meets[0])
		{
			return p.hero();
		}
		return asked >= 0 ? asked : shift(p.main(), now);
	}

	/** Смены у людей сдвинуты, чтобы не менялись все разом. */
	static int shift(String main, long now)
	{
		final long block = Math.floorDiv(now + (mix(main, 0, "offset", 180) * 60000L), SHIFT);
		return mix(main, block, "shift", 100) < TWIN_SHARE ? 1 : 0;
	}

	// ---------- Память о людях ----------

	/**
	 * Герой вошёл. Свежая память — у того, кто играл последним.
	 * @param me кто вошёл
	 * @param played сколько секунд наиграл он
	 * @param other сколько секунд наиграл другой
	 * @return 0 — оставить своё, 1 — взять у другого, 2 — свести обе: оба жили врозь
	 */
	static int handover(Person p, int me, long played, long other)
	{
		if (p.carrier() < 0)
		{
			return 2;
		}
		if (p.carrier() == me)
		{
			return other > (p.idle() + OWN_LIFE) ? 2 : 0;
		}
		return played > (p.idle() + OWN_LIFE) ? 2 : 1;
	}

	/**
	 * Отношения другого героя — вошедшему. Обиды остывают по часам игры, а часы у героев разные: возраст каждой записи остаётся прежним.
	 * @param own своё, на часах {@code ownHour}
	 * @param other другого героя, на часах {@code otherHour}
	 * @param how ответ {@link #handover}
	 * @param heroes оба героя: о себе самом человек не судит
	 */
	static Map<Integer, Relation> share(Map<Integer, Relation> own, double ownHour, Map<Integer, Relation> other, double otherHour, int how, Set<Integer> heroes)
	{
		final Map<Integer, Relation> result = new ConcurrentHashMap<>();
		// Другого сбросили, и помнить ему нечего: своё не терять. Сбросили этого — взять у другого.
		if ((how != 1) || other.isEmpty())
		{
			own.forEach((id, relation) -> result.put(id, copy(relation, relation.hour)));
		}
		if ((how != 0) || own.isEmpty())
		{
			for (Map.Entry<Integer, Relation> entry : other.entrySet())
			{
				final Relation moved = copy(entry.getValue(), ownHour - Math.max(0, otherHour - entry.getValue().hour));
				if (moved.grudgeAt(ownHour) > moved.gratitudeAt(ownHour))
				{
					// Обида выдала бы пару: «опять ты» и месть от героя, которого игрок видит впервые. Общим остаётся только холод.
					final Relation mine = own.get(entry.getKey());
					if (mine != null)
					{
						result.put(entry.getKey(), copy(mine, mine.hour));
					}
					cool(moved, ownHour);
				}
				result.merge(entry.getKey(), moved, (a, b) -> both(a, b, ownHour));
			}
		}
		result.keySet().removeAll(heroes);
		return result;
	}

	/** Столько обиды другого героя видно у этого: не враг, но звать его и договариваться с ним не будет ({@link PhantomPact}, {@link PhantomPromises}). */
	private static final double COLD = 1;

	private static void cool(Relation relation, double hour)
	{
		relation.grudge = Math.min(relation.grudgeAt(hour), COLD);
		relation.gratitude = relation.gratitudeAt(hour);
		relation.hour = hour;
		relation.kills = 0;
		relation.reasons.clear();
	}

	private static Relation copy(Relation from, double hour)
	{
		final Relation relation = new Relation();
		relation.grudge = from.grudge;
		relation.gratitude = from.gratitude;
		relation.kills = from.kills;
		relation.hour = hour;
		relation.reasons.addAll(from.reasons);
		return relation;
	}

	/** Не сумма: до выключения ключа история могла быть общей. */
	private static Relation both(Relation a, Relation b, double hour)
	{
		final Relation relation = new Relation();
		relation.grudge = Math.max(a.grudgeAt(hour), b.grudgeAt(hour));
		relation.gratitude = Math.max(a.gratitudeAt(hour), b.gratitudeAt(hour));
		relation.kills = Math.max(a.kills, b.kills);
		relation.hour = hour;
		final List<Object[]> reasons = new ArrayList<>(a.reasons);
		reasons.addAll(b.reasons);
		reasons.sort(Comparator.comparingLong(reason -> -(long) reason[1]));
		final Set<String> seen = new HashSet<>();
		for (Object[] reason : reasons)
		{
			if ((relation.reasons.size() < REASONS) && seen.add(reason[0] + "@" + reason[1]))
			{
				relation.reasons.addLast(reason);
			}
		}
		return relation;
	}

	/**
	 * Кому писал первым и кто не ответил ({@link PhantomInitiative}), «id:время:1|0»: о каждом — последнее из двух, свежие первыми.
	 * @param how ответ {@link #handover}: свежая память у одного — берём её целиком, иначе снятая пометка «не ответил» вернулась бы
	 */
	static String social(String own, String other, int how, int limit)
	{
		if ((how == 0) && !own.isBlank())
		{
			return own;
		}
		if ((how == 1) && !other.isBlank())
		{
			return other;
		}
		final Map<String, String> last = new LinkedHashMap<>();
		for (String entry : (own + ";" + other).split(";"))
		{
			if (time(entry) >= 0)
			{
				last.merge(entry.substring(0, entry.indexOf(':')), entry, (a, b) -> (time(b) > time(a)) || ((time(b) == time(a)) && b.endsWith(":0")) ? b : a);
			}
		}
		final List<String> rows = new ArrayList<>(last.values());
		rows.sort(Comparator.comparingLong(entry -> -time(entry)));
		return String.join(";", rows.subList(0, Math.min(rows.size(), limit)));
	}

	private static long time(String entry)
	{
		final String[] parts = entry.split(":");
		try
		{
			return parts.length == 3 ? Long.parseLong(parts[1]) : -1;
		}
		catch (NumberFormatException e)
		{
			return -1;
		}
	}

	// ---------- Просьба друга ----------

	/** Повеление или прямой вопрос. «Могу зайти», «ты заходил» и «не заходи» — не просьба. */
	private static final String COME = "(?:пере)?зайди(?:те)?|(?:пере)?заходи(?:те)?|(?:не )?(?:пере)?зайд[её](?:шь|те)|(?:не )?(?:можешь|можете|сможешь|мог бы|могла бы) (?:пере)?зайти|перелогинь(?:ся|тесь)?|смени(?:те)? (?:перса|чара|героя)|relog|(?:switch|swap) to|log (?:in|on)|(?:come|get|hop) (?:on )?(?:as|your)";
	/** Между глаголом и ролью — только служебные слова: «заходи к нам, у нас есть хил» — не просьба. */
	private static final String BETWEEN = "(?:\\s+(?:на|за|своим|своего|свою|своей|свой|твоим|твоего|твоей|другим|лучше|пожалуйста|плиз|пж|ка|ща|щас|сейчас|быстро|в игру|on|to|as|your|the|a|please|pls|now|with))*\\s+";

	/** Просьба зайти другим героем: глагол и роль. Просто «есть хил?» — не просьба. */
	private static final Pattern ASK = Pattern.compile("(?iU)\\b(?<!не )(?<!когда )(?<!not )(?<!n't )(?:" + COME + ")" + BETWEEN + "(?:(хил+(?:ом|а|ер[ао]м?)|лекар(?:ем|я)|heal(?:er)?(?! me| us))|(баф+(?:ом|а|ер[ао]м?)|buff(?:er)?(?! me| us))|(гном(?:ом|а|их(?:ой|у)|к(?:ой|у))|спойл(?:ом|ер(?:ом|а)?)|крафтер(?:ом|а)|dwarf|spoil(?:er)?|crafter)|(танк(?:ом|а)|tank)|(основ(?:ой|у|ным|ного)|мейн(?:ом|а)?|main))\\b");

	private static final Kind[] ASKED =
	{
		Kind.HEALER,
		Kind.BUFFER,
		Kind.DWARF,
		Kind.TANK,
		Kind.FIGHTER
	};

	/**
	 * @return кем просят зайти ({@code FIGHTER} — основным) или {@code null}: не просьба
	 */
	static Kind asked(String text)
	{
		final Matcher m = ASK.matcher(text);
		if (m.find())
		{
			for (int i = 0; i < ASKED.length; i++)
			{
				if (m.group(i + 1) != null)
				{
					return ASKED[i];
				}
			}
		}
		return null;
	}

	/** Жребий от имени и дня: одинаков после перезапуска. */
	static int mix(String name, long day, String salt, int bound)
	{
		long x = (name.toLowerCase(Locale.ROOT).hashCode() * 0x9E3779B97F4A7C15L) + (day * 0xD6E8FEB86659FD93L) + (salt.hashCode() * 0xC2B2AE3D27D4EB4FL);
		x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
		x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
		return (int) Long.remainderUnsigned(x ^ (x >>> 31), bound);
	}
}
