// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.Comparator;

/**
 * Осады фортов (ключи {@code HunterForts}, {@code HunterFortsPlayerOwned}, раздел 4.245): решения без мира. Запись, таймеры, командиров, флаги и смену владельца ведёт Mobius; здесь — кому и куда идти,
 * на какой форт, кто что делает в бою и кого бить первым. Обвязка — {@code PhantomFort}.
 */
final class PhantomFortModel
{
	/** Ниже этого уровня пешка на форт не идёт: стражу 72–80-го она не пробьёт. */
	static final int WARRIOR = 61;
	/** Свой поход клан пешек собирает, только если глава и пачка не ниже самой слабой стражи. */
	static final int CORE = 72;
	static final int CREW = 9;
	/** Взнос первого записавшегося (FortSiege.addAttacker). */
	static final long FEE = 250000;
	/** За столько до боя собираются у форта. */
	static final long GATHER = 300000;
	/** За столько до боя говорят, что идут. */
	static final long NOTICE = 600000;
	/** Тот же клан сам собирается не чаще. Это ритм мира, а не правило игры. */
	static final long REST = 86400000;
	/** Между походами кланов пешек: от двенадцати часов до суток, то есть один-два боя в сутки на весь мир. */
	static final long GAP_MIN = 43200000;
	static final long GAP_MAX = 86400000;
	/** Носителя флага видно издалека. */
	static final int CHASE = 2500;
	static final int ENGAGE = 900;

	/** Рядом живой с Resurrection — столько лежит и ждёт его. */
	static final long HELP = 40000;
	/** Помочь некому — встаёт сам через столько. */
	static final long THINK = 5000;
	/** Дорога по земле длиннее прямой: по геодате от телепортов до фортов чаще всего на 5–20 %. */
	private static final double BEND = 1.15;
	/** Добежать в городе до гейткипера. */
	private static final long TO_GATE = 10000;
	private static final long LONGEST = 300000;

	enum Stage
	{
		/** Ничего не ждём. */
		NONE,
		/** Записан, до боя ещё далеко. */
		WAIT,
		/** Пора сказать своим. */
		NOTICE,
		/** Собираются у форта. */
		GATHER,
		FIGHT
	}

	enum Act
	{
		/** Всей толпой на одного командира. */
		COMMANDER,
		/** Глава идёт за флагом. */
		PICK,
		/** Глава ставит флаг. */
		PLANT,
		/** Прикрывают главу. */
		GUARD,
		/** На крыше у флагштока ещё стража: пока она там, флаг не поставить. */
		ROOF,
		/** Главы рядом нет: держат зал с флагами. */
		FLAGS,
		/** Защитник у казарм. */
		BARRACKS,
		/** Защитник у флагштока. */
		POLE,
		/** Защитник бежит за чужим главой с флагом. */
		CHASE
	}

	/** Как встаёт погибший. */
	enum Rise
	{
		/** Лежит: его поднимают или вот-вот поднимут. */
		WAIT,
		/** Поднял лекарь. */
		HEALER,
		/** В лагере своего клана. */
		CAMP,
		/** В городе: назад — сам, за свои. */
		TOWN,
		/** Защитник — у себя в форте. */
		FORT
	}

	/** Почему клан сегодня никуда не идёт. */
	enum No
	{
		OFF,
		CLOSING,
		LEVEL,
		CASTLE,
		FORT,
		SIEGE,
		TEMPER,
		REST,
		LEADER,
		WEAK_LEADER,
		CREW,
		MONEY
	}

	/**
	 * @param minLevel с какого уровня клану можно на форт (FortSiege.ini)
	 * @param siege записан на осаду или она скоро
	 * @param willing по нраву клана или мечте главы
	 * @param last когда ходил в прошлый раз, 0 — никогда
	 * @param leader глава-пешка в игре и ничем не занят
	 * @param spare сколько адены у главы сверх нужного, вместе с дорогой к форту
	 * @param crew набралась полная пачка по ролям
	 */
	record Side(boolean closing, int level, int minLevel, boolean castle, boolean fort, boolean siege, boolean willing, long last, boolean leader, int leaderLevel, boolean crew, long spare)
	{
	}

	/**
	 * @param small три казармы, без пункта управления: большие Mobius отдаёт в обход правил, пешкам их не дают
	 * @param free на форт никто не записан, боя нет, и торговец на месте
	 * @param ours свой или союзный
	 * @param living форт клана, в котором есть живой
	 * @param home хозяин-живой в игре
	 * @param rebels до повстанцев меньше двух часов: запись закрыта
	 * @param war владелец — враг по войне
	 */
	record Target(int id, boolean small, boolean free, boolean ours, boolean living, boolean home, boolean rebels, boolean war, double distance)
	{
	}

	/**
	 * Бой глазами одного бойца.
	 * @param commanders сколько командиров живо
	 * @param leader он глава записавшегося клана
	 * @param flag флаг у него в руках
	 * @param head глава жив и в форте
	 * @param stolen чужой глава несёт флаг
	 * @param odd чётность бойца: защитники делятся между казармами и флагштоком
	 * @param roof у флагштока стоит стража
	 * @param carried флаг несёт глава-пешка: войско идёт к флагштоку впереди него
	 */
	record View(boolean attacker, int commanders, boolean leader, boolean flag, boolean head, boolean stolen, boolean odd, boolean roof, boolean carried)
	{
	}

	/**
	 * @param planting ставит флаг
	 * @param flag несёт флаг
	 * @param atHead бьёт нашего главу
	 */
	record Foe(int id, boolean planting, boolean flag, boolean atHead, double distance, boolean seen)
	{
	}

	/** @param health доля здоровья, 0–1 */
	record Commander(int id, double health, double distance, boolean shut)
	{
	}

	private PhantomFortModel()
	{
	}

	/**
	 * @param left до начала боя, мс
	 * @param registered на форт кто-то записан: дата без записи — это возвращение торговца
	 */
	static Stage stage(boolean fighting, boolean registered, long left)
	{
		if (fighting)
		{
			return Stage.FIGHT;
		}
		if (!registered || (left <= 0))
		{
			return Stage.NONE;
		}
		return left <= GATHER ? Stage.GATHER : left <= NOTICE ? Stage.NOTICE : Stage.WAIT;
	}

	/** Идёт ли эта пешка на форт вообще. Живой сюда не попадает никогда: его не ведут. */
	static boolean goes(Stage stage, int level, boolean living, boolean store)
	{
		return ((stage == Stage.GATHER) || (stage == Stage.FIGHT)) && (level >= WARRIOR) && !living && !store;
	}

	// ---------- Поход клана пешек ----------

	/** @return {@code null} — клан готов */
	static No refusal(Side side, long now)
	{
		if (side.closing())
		{
			return No.CLOSING;
		}
		if (side.level() < side.minLevel())
		{
			return No.LEVEL;
		}
		if (side.castle())
		{
			return No.CASTLE;
		}
		if (side.fort())
		{
			return No.FORT;
		}
		if (side.siege())
		{
			return No.SIEGE;
		}
		if (!side.willing())
		{
			return No.TEMPER;
		}
		if ((side.last() > 0) && ((now - side.last()) < REST))
		{
			return No.REST;
		}
		if (!side.leader())
		{
			return No.LEADER;
		}
		if (side.leaderLevel() < CORE)
		{
			return No.WEAK_LEADER;
		}
		if (!side.crew())
		{
			return No.CREW;
		}
		return side.spare() < FEE ? No.MONEY : null;
	}

	/**
	 * Пора ли миру нового похода.
	 * @param forts сколько фортов сейчас в осаде или ждёт её, чьей бы она ни была
	 * @param castles идёт осада замка или до неё меньше двух с половиной часов: бой за форт кончается через два часа после записи
	 * @param lands битва за земли идёт или до неё меньше двух часов: торговец никого не запишет
	 * @param next раньше этого никто не собирается
	 */
	static boolean open(int forts, boolean castles, boolean lands, long next, long now)
	{
		return (forts == 0) && !castles && !lands && (now >= next);
	}

	/** @param roll от 0 до 1 */
	static long next(long now, double roll)
	{
		return now + GAP_MIN + (long) ((GAP_MAX - GAP_MIN) * roll);
	}

	/** Сперва форт врага, потом ближний. {@code null} — идти некуда. */
	static Target choose(Collection<Target> targets, boolean playerOwned)
	{
		return targets.stream().filter(target -> target.small() && target.free() && !target.ours() && !target.rebels() && (!target.living() || (playerOwned && target.home()))).min(Comparator.comparing((Target target) -> !target.war()).thenComparingDouble(Target::distance)).orElse(null);
	}

	// ---------- Бой ----------

	static Act act(View view)
	{
		if (!view.attacker())
		{
			return view.stolen() ? Act.CHASE : view.commanders() > 0 ? Act.BARRACKS : view.odd() ? Act.POLE : Act.FLAGS;
		}
		if (view.flag())
		{
			return Act.PLANT;
		}
		if (view.commanders() > 0)
		{
			return Act.COMMANDER;
		}
		if (view.roof())
		{
			return Act.ROOF;
		}
		// За флагом глава идёт под прикрытием всего войска. Главы нет — ждут его у флагштока.
		return view.leader() ? Act.PICK : view.head() && !view.carried() ? Act.GUARD : Act.POLE;
	}


	/** Кого бить первым: кто ставит флаг, кто его несёт, кто бьёт нашего главу, потом ближний. Флаг видно и сквозь стены, остальных — только глазами. */
	static Foe prey(Collection<Foe> foes)
	{
		return foes.stream().filter(foe -> foe.planting() || foe.flag() ? foe.distance() <= CHASE : foe.seen() && (foe.distance() <= ENGAGE)).min(Comparator.comparingInt(PhantomFortModel::rank).thenComparingDouble(Foe::distance)).orElse(null);
	}

	private static int rank(Foe foe)
	{
		return foe.planting() ? 0 : foe.flag() ? 1 : foe.atHead() ? 2 : 3;
	}

	/**
	 * Враг ли он: на форте разные нападающие друг другу не союзники, в отличие от замка. Зритель — никому.
	 * @param same один клан или союз
	 */
	static boolean enemy(boolean attacker, boolean hisAttacker, boolean hisDefender, boolean same)
	{
		return !same && (attacker ? hisDefender || hisAttacker : hisAttacker);
	}


	/** Флаг в руках держат только в бою и только глава: у бывшего главы он без толку. */
	static boolean drops(boolean carries, boolean fights, boolean leader)
	{
		return carries && !(fights && leader);
	}

	// ---------- Погибший ----------

	/**
	 * Как на официальном сервере: сперва лекарь, потом лагерь клана, нет лагеря — город; защитник — в форте.
	 * @param offered ему уже предложили встать
	 * @param casting на него кастуют Resurrection
	 * @param raiser рядом живой из его пати, который умеет поднимать
	 * @param camp лагерь его клана стоит, и погиб он на поле боя
	 * @param lies сколько лежит, мс
	 */
	static Rise rise(boolean attacker, boolean offered, boolean casting, boolean raiser, boolean camp, long lies)
	{
		if (offered)
		{
			return Rise.HEALER;
		}
		if (casting || (lies < (raiser ? HELP : THINK)))
		{
			return Rise.WAIT;
		}
		return !attacker ? Rise.FORT : camp ? Rise.CAMP : Rise.TOWN;
	}

	/**
	 * Сколько ему возвращаться из города: до гейткипера и от ближнего к форту телепорта до точки сбора бегом. Дальше — по дороге форта, уже на глазах.
	 * @param distance от телепорта до точки сбора по прямой
	 * @param speed скорость бега в секунду
	 */
	static long wayBack(double distance, double speed)
	{
		return Math.min(LONGEST, TO_GATE + (long) ((distance * BEND * 1000) / Math.max(1, speed)));
	}

	/**
	 * Ставить ли главе лагерь. Остальное проверит само умение.
	 * @param camps сколько лагерей у клана уже стоит
	 * @param ground место годится: поле боя, но не сам форт
	 * @param skill умение есть и не на откате
	 * @param flag в руках боевой флаг
	 */
	static boolean camps(boolean leader, int camps, int max, boolean ground, boolean skill, long gems, long price, boolean flag)
	{
		return leader && (camps < max) && ground && skill && (gems >= price) && !flag;
	}
}