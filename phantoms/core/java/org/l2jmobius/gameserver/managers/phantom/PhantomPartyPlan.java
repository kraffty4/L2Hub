// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Как играть этой пачкой (раздел 4.221): по составу — стиль и обязанности. Одно правило на всех, кто бы пачку ни собрал: игрок, пешка-лидер или случай.
 * О мире ничего не знает: на входе состав и что за мобы, на выходе решение. Поэтому проверяется перебором всех составов от двух до девяти.
 */
final class PhantomPartyPlan
{
	/** Роль по классу. */
	enum Kind
	{
		TANK, WARRIOR, POLEARM, DAGGER, ARCHER, MAGE, SUMMONER, HEALER, ELDER, BUFFER, SHAMAN, BARD, DWARF
	}

	enum Style
	{
		/** Танк открывает и держит, остальные бьют его цель. */
		BEHIND_TANK,
		/** Танка нет: держит уроном воин, копейщик или слуга. */
		BEHIND_STURDY,
		/** Маги и лучники хором в одну цель, пока она бежит. */
		FROM_AFAR,
		/** Один собирает толпу, остальные молчат до команды. */
		TRAIN,
		/** Обычный кач: каждый своего, а на толстого слетаются ({@link PhantomPartyTargets}). Танк здесь просто один из бойцов. */
		SCATTERED,
		BOSS,
		/** Бить некому. */
		SUPPORTS_ONLY
	}

	/** Обязанность даёт пати, и она переходит: лёг один — берёт следующий по списку. */
	enum Duty
	{
		LEADS, OPENS, HOLDS, SECOND_HOLDS, COVERS_HEALER, CONTROLS, HEALS, SECOND_HEALS, RAISES, MANA, BUFFS, SPOILS
	}

	enum Monsters
	{
		WEAK, EVEN, HARD, BOSS
	}

	/**
	 * @param level уровень
	 * @param human живой игрок
	 * @param acts живой за последнюю минуту сам бил, агрил или лечил; у пешки всегда {@code true}
	 * @param aggro знает Агрессию
	 * @param armed саппорт с оружием: между бафами дерётся
	 * @param servitor боевой слуга жив
	 * @param raises знает Resurrection
	 * @param controls есть контроль с быстрым кастом
	 * @param spoils знает Spoil
	 */
	record Mate(int id, Kind kind, int level, boolean human, boolean acts, boolean aggro, boolean armed, boolean servitor, boolean raises, boolean controls, boolean spoils)
	{
	}

	/**
	 * @param word стиль, названный игроком, или {@code null}
	 * @param pawnsLead мобов выбирают пешки: своя пати или «веди»
	 * @param train всё сошлось для паровоза: мана полная, мобы кучно, чужих рядом нет
	 * @param level средний уровень мобов
	 */
	record Field(Style word, Monsters monsters, boolean pawnsLead, boolean train, int level)
	{
	}

	record Plan(Style style, Map<Duty, Mate> duties, int pull)
	{
		Mate who(Duty duty)
		{
			return duties.get(duty);
		}
	}

	/** До этого уровня дерутся все: у будущего лекаря те же удары, что у остальных. */
	private static final int EVERYBODY_FIGHTS = 20;
	/** Хилы профета не растут после 35-го, мага — после 14-го (деревья умений High Five). */
	private static final int BUFFER_HEALS = 50;
	private static final int MAGE_HEALS = 30;
	/** Танк ниже мобов на столько — уже не удержит. */
	private static final int TANK_GAP = 10;
	/** Паровоз раньше не работает: у варлорда нет Provoke. */
	private static final int TRAIN_LEVEL = 43;

	private PhantomPartyPlan()
	{
	}

	static Plan plan(List<Mate> pack, Field field)
	{
		final Style style = style(pack, field);
		final Map<Duty, Mate> duties = new EnumMap<>(Duty.class);
		final Mate heals = best(pack, PhantomPartyPlan::healing, null);
		put(duties, Duty.HEALS, heals);
		put(duties, Duty.SECOND_HEALS, best(pack, PhantomPartyPlan::healing, heals));
		final Mate holds = (style == Style.FROM_AFAR) || (style == Style.SCATTERED) ? null : best(pack, mate -> free(mate, heals, pack) ? holding(mate, field) : 0, null);
		put(duties, Duty.HOLDS, holds);
		if (holds != null)
		{
			put(duties, Duty.SECOND_HOLDS, best(pack, mate -> free(mate, heals, pack) ? Math.max(holding(mate, field), mate.kind() == Kind.BARD ? 45 : 0) : 0, holds));
		}
		put(duties, Duty.OPENS, style == Style.FROM_AFAR ? best(pack, mate -> free(mate, heals, pack) ? shooting(mate) : 0, null)
			: style == Style.SUPPORTS_ONLY ? best(pack, mate -> mate.kind() == Kind.BUFFER ? 30 : mate.kind() == Kind.SHAMAN ? 20 : mate == heals ? 1 : 5, null) : holds);
		// Спины своей живой не видит: лекаря прикрывает пешка, даже когда танк — он.
		put(duties, Duty.COVERS_HEALER, heals == null ? null : best(pack, mate -> mate.human() || (mate == heals) || !fights(mate) ? 0 : (mate == holds) && (style == Style.BOSS) ? 1 : Math.max(5, holding(mate, field)), null));
		put(duties, Duty.CONTROLS, style == Style.TRAIN ? null : best(pack, mate -> !mate.controls() || (mate == holds) ? 0 : mate == heals ? 1 : mate.kind() == Kind.MAGE ? 30 : 10, null));
		put(duties, Duty.RAISES, best(pack, mate -> !mate.raises() ? 0 : mate.kind() == Kind.HEALER ? 40 : mate.kind() == Kind.ELDER ? 30 : 20, null));
		put(duties, Duty.MANA, best(pack, mate -> mate.kind() == Kind.ELDER ? mate == heals ? 1 : 10 : 0, null));
		put(duties, Duty.BUFFS, best(pack, mate -> mate.kind() == Kind.BUFFER ? 30 : mate.kind() == Kind.SHAMAN ? 25 : mate.kind() == Kind.BARD ? 20 : (mate.kind() == Kind.ELDER) || (mate.kind() == Kind.HEALER) ? 5 : 0, null));
		put(duties, Duty.SPOILS, best(pack, mate -> mate.spoils() ? 1 + mate.level() : 0, null));
		put(duties, Duty.LEADS, leader(pack, style, holds, heals));
		return new Plan(style, duties, pull(pack, field, style));
	}

	/** Первое подошедшее: слово, босс, бить некому, паровоз, обычный кач врассыпную; а на тяжёлых мобах — за танком, издалека, за крепким. */
	static Style style(List<Mate> pack, Field field)
	{
		final long damage = pack.stream().filter(PhantomPartyPlan::fights).count();
		final boolean tank = pack.stream().anyMatch(mate -> tank(mate, field));
		// Кто лечит, тот не держит, если рядом есть кому драться: у новичков лекарь тоже боец.
		final Mate heals = best(pack, PhantomPartyPlan::healing, null);
		final long strong = pack.stream().filter(mate -> free(mate, heals, pack) && (sturdy(mate) >= 60)).count();
		final long sturdy = pack.stream().filter(mate -> free(mate, heals, pack) && (sturdy(mate) > 0)).count();
		final long far = pack.stream().filter(mate -> fights(mate) && (shooting(mate) > 0)).count();
		final boolean healer = pack.stream().anyMatch(mate -> healing(mate) >= 20);
		final boolean collector = pack.stream().anyMatch(mate -> mate.kind() == Kind.POLEARM) || (tank && (pack.stream().filter(mate -> mate.kind() == Kind.MAGE).count() >= 2));

		if (field.word() != null)
		{
			final Style word = possible(field.word(), damage, tank, sturdy, far, collector || (strong > 0));
			if (word != null)
			{
				return word;
			}
		}
		if (field.monsters() == Monsters.BOSS)
		{
			return Style.BOSS;
		}
		if (damage == 0)
		{
			return Style.SUPPORTS_ONLY;
		}
		if ((field.word() == null) && field.pawnsLead() && field.train() && collector && healer && (field.monsters() != Monsters.HARD) && (pack.size() >= 3) && (field.level() >= TRAIN_LEVEL))
		{
			return Style.TRAIN;
		}
		// Тактика нужна тяжёлым мобам. На обычных все за одним танком — это толпа, которая бегает за полуживым мобом.
		if ((field.word() == null) && field.pawnsLead() && (field.monsters() != Monsters.HARD) && (damage >= 2))
		{
			return Style.SCATTERED;
		}
		if (tank)
		{
			return Style.BEHIND_TANK;
		}
		if (far > 0)
		{
			// Здоровенный дестр при лекаре держит сам, сколько бы магов ни стояло сзади. Кинжал или бард без лекаря магов не прикроет.
			if ((sturdy == 0) || ((strong == 0) && !healer && (far >= 2)) || ((strong > 0) && !healer && (far >= (3 * sturdy))))
			{
				return Style.FROM_AFAR;
			}
		}
		return Style.BEHIND_STURDY;
	}

	/** Названный стиль не всегда возможен: тогда решают правила, а ведущий говорит об этом. */
	private static Style possible(Style word, long damage, boolean tank, long sturdy, long far, boolean collector)
	{
		return switch (word)
		{
			case BEHIND_TANK -> tank ? word : null;
			case BEHIND_STURDY -> sturdy > 0 ? word : null;
			case FROM_AFAR -> far > 0 ? word : null;
			case TRAIN -> collector ? word : null;
			case SCATTERED -> damage > 0 ? word : null;
			default -> null;
		};
	}

	/** Сколько мобов разом по силам. Нет танка и нет лекаря — просто не прибавляем за них, а не отнимаем второй раз. */
	static int pull(List<Mate> pack, Field field, Style style)
	{
		final int damage = (int) pack.stream().filter(PhantomPartyPlan::fights).count();
		if ((field.monsters() == Monsters.HARD) || (field.monsters() == Monsters.BOSS) || (damage == 0))
		{
			return 1;
		}
		if (style == Style.TRAIN)
		{
			return 3;
		}
		if (style == Style.SCATTERED)
		{
			return damage;
		}
		final boolean tank = pack.stream().anyMatch(mate -> tank(mate, field));
		final boolean healer = pack.stream().anyMatch(mate -> healing(mate) >= 20);
		final boolean control = pack.stream().anyMatch(mate -> mate.controls() && (healing(mate) < 20));
		int pull = 1 + (tank ? 1 : 0) + (healer ? 1 : 0) + (control ? 1 : 0) + (damage >= 4 ? 1 : 0);
		pull = Math.max(pull, (int) pack.stream().filter(mate -> sturdy(mate) >= 60).count());
		return field.monsters() == Monsters.WEAK ? pull * 2 : pull;
	}

	// ---------- Кто на что годится ----------

	/** Бьёт мобов. Живой, который стоит без дела, в счёт не идёт. */
	static boolean fights(Mate mate)
	{
		if (!mate.acts())
		{
			return false;
		}
		return switch (mate.kind())
		{
			case HEALER, ELDER, BUFFER, SHAMAN -> mate.armed() || (mate.level() < EVERYBODY_FIGHTS);
			default -> true;
		};
	}

	/** Танк — кто удержит: знает Агрессию и не слишком мал для этих мобов. */
	static boolean tank(Mate mate, Field field)
	{
		return (mate.kind() == Kind.TANK) && mate.acts() && mate.aggro() && (mate.level() >= (field.level() - TANK_GAP));
	}

	/** Кто устоит перед мобом без Агрессии. От 60 — крепкий по-настоящему. */
	private static int sturdy(Mate mate)
	{
		if (!fights(mate))
		{
			return 0;
		}
		return switch (mate.kind())
		{
			case TANK -> 90;
			case SUMMONER -> mate.servitor() ? 80 : 0;
			case WARRIOR -> 75;
			case POLEARM -> 70;
			case DWARF -> 60;
			case BARD -> 50;
			case SHAMAN -> 40;
			case BUFFER, HEALER, ELDER -> mate.armed() ? 35 : 0;
			case DAGGER -> 30;
			default -> 0;
		};
	}

	private static int holding(Mate mate, Field field)
	{
		return tank(mate, field) ? 100 : sturdy(mate);
	}

	private static int shooting(Mate mate)
	{
		return switch (mate.kind())
		{
			case ARCHER -> 30;
			case MAGE -> 20;
			case SUMMONER -> mate.servitor() ? 0 : 10;
			// Новичок-мистик бьёт тем же, что маг, кем бы он потом ни стал.
			case HEALER, ELDER, BUFFER -> fights(mate) && !mate.armed() ? 5 : 0;
			default -> 0;
		};
	}

	/** Подмена лекаря по порядку: биш, старейшина, профет, пока его хилы чего-то стоят, шаман, маг новичков. От 20 — лечит всерьёз. */
	static int healing(Mate mate)
	{
		if (!mate.acts())
		{
			return 0;
		}
		return switch (mate.kind())
		{
			case HEALER -> 40;
			case ELDER -> 30;
			case BUFFER -> mate.level() <= BUFFER_HEALS ? 20 : 8;
			case SHAMAN -> 10;
			case MAGE -> mate.level() <= MAGE_HEALS ? 5 : 0;
			default -> 0;
		};
	}

	/** Лекарь не держит мобов и не открывает бой, если это может кто-то ещё. */
	private static boolean free(Mate mate, Mate heals, List<Mate> pack)
	{
		return (mate != heals) || pack.stream().noneMatch(other -> (other != heals) && fights(other));
	}

	private static Mate leader(List<Mate> pack, Style style, Mate holds, Mate heals)
	{
		if (holds != null)
		{
			return holds;
		}
		final Mate fighter = best(pack, mate -> !fights(mate) || (mate == heals) ? 0 : (style == Style.FROM_AFAR) && (shooting(mate) > 0) ? 200 + mate.level() : 100 + mate.level(), null);
		return fighter != null ? fighter : best(pack, mate -> 1 + mate.level(), null);
	}

	private interface Worth
	{
		int of(Mate mate);
	}

	/** Лучший; при равных — старший по уровню, потом первый по списку, чтобы обязанность не прыгала. */
	private static Mate best(List<Mate> pack, Worth worth, Mate except)
	{
		Mate best = null;
		for (Mate mate : pack)
		{
			final int value = mate == except ? 0 : worth.of(mate);
			if ((value > 0) && ((best == null) || (value > worth.of(best)) || ((value == worth.of(best)) && (mate.level() > best.level()))))
			{
				best = mate;
			}
		}
		return best;
	}

	private static void put(Map<Duty, Mate> duties, Duty duty, Mate mate)
	{
		if (mate != null)
		{
			duties.put(duty, mate);
		}
	}
}
