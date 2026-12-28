// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Attack;
import org.l2jmobius.gameserver.managers.phantom.PhantomClassCardModel.Card;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Самопроверка {@code HuntersSelfTest = CLASSCARDS} (раздел 4.251), только на копии мира и в молодом мире: смотрит {@value #MINUTES} минут, как дерутся пешки с карточкой класса.
 * Сама ничего не меняет. При выключенном ключе только меряет, какую часть времени каждый класс сидит и дерётся в одиночку. Ошибка — удар не под оружие в очереди, заклинание у воина, повторное замедление или стан того же моба, отдых при целом HP ради ненужной маны, удар по почти
 * мёртвому, маг с посохом против того, кто его не бьёт, заклинание, которое чаще срывается, чем проходит, призыватель, который бьёт раньше слуги или сидит, пока того убивают. {@code PASS} — ошибок нет, а дрались и маги,
 * и воины. В конце — сколько пешек каждой карточки видел: карточка без пешек не проверена.
 */
final class PhantomClassCardsTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClassCardsTest.class.getName());
	private static final String TAG = "SelfTest CLASSCARDS: ";
	private static final int MINUTES = 10;
	private static final long STEP = 500;
	/** Карточку сверяют раз в полсекунды: ошибка — то, что держится дольше. */
	private static final int LASTS = 6;
	/** Больше строк об одном и том же в журнал не пишет. */
	/** Примеров каждого вида ошибки в логе. */
	private static final int SHOWN = 5;
	/** Боёв в логе — у стольких первых пешек. */
	private static final int FOUGHT = 30;

	/**
	 * Сколько сверок подряд держится ошибка.
	 * @param step номер последней из них
	 * @param about о каком мобе речь; 0 — не о мобе
	 */
	private record Streak(int count, int step, int about)
	{
	}

	private static final class Seen
	{
		int casting;
		int target;
		/** Умения по нынешней цели. */
		final StringBuilder fight = new StringBuilder();
		int fights;
		int steps;
		int heals;
		int rests;
		/** Призыватель начал сам: слуга до моба не дошёл. Изредка можно. */
		int early;
		/** Удары, которые проходят только сбоку и сзади: сколько жал и сколько из них — мобу в морду. */
		int flanks;
		int faced;
		int escapes;
		boolean escaping;
		boolean sitting;
		boolean moved;
		/** Смотрели уже хоть раз: про то, что началось раньше, судить нельзя. */
		boolean known;
		/** Взглядов вне города и пати, из них сидя и в бою. */
		int looks;
		int sat;
		int busy;
		/** Номер последней сверки этой пешки. */
		int looked;
		final Map<String, Streak> lasting = new HashMap<>();
	}

	private final Supplier<List<Player>> _online;
	private final long _until = System.currentTimeMillis() + (MINUTES * 60000L);
	private final Map<Player, Seen> _seen = new HashMap<>();
	/** Ключ выключен: судить нечего, только меряем, сколько сидят. */
	private final boolean _cards = PhantomClassCards.enabled();
	private final Map<String, Integer> _kinds = new TreeMap<>();
	private int _wrong;
	/** Номер сверки: «подряд» — это соседние номера, а не просто столько раз. */
	private int _step;

	private PhantomClassCardsTest(Supplier<List<Player>> online)
	{
		_online = online;
	}

	static void start(Supplier<List<Player>> online)
	{
		LOGGER.info(TAG + "watching " + MINUTES + " minutes, in the world " + online.get().size() + ", with a card " + online.get().stream().filter(player -> PhantomClassCards.card(player) != null).count() + (PhantomClassCards.enabled() ? "." : ", HunterClassCards is off: only the time spent sitting."));
		ThreadPool.schedule(new PhantomClassCardsTest(online)::step, STEP);
	}

	private void step()
	{
		_step++;
		try
		{
			for (Player player : _online.get())
			{
				if (player.isDead() || PhantomFarLife.getInstance().isFar(player))
				{
					continue;
				}
				final Seen seen = _seen.computeIfAbsent(player, key -> new Seen());
				if (!player.isInParty() && !player.isInsideZone(ZoneId.PEACE))
				{
					seen.looks++;
					seen.sat += player.isSitting() ? 1 : 0;
					seen.busy += player.isInCombat() ? 1 : 0;
				}
				final Card card = _cards ? PhantomClassCards.card(player) : null;
				if (card != null)
				{
					// Мёртвого, далёкого и без карточки пропускали: что началось за это время, судить нельзя.
					seen.known &= seen.looked == (_step - 1);
					look(player, card, seen);
					seen.looked = _step;
					seen.known = true;
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, TAG + "WRONG, a step failed.", e);
			_wrong++;
		}
		if (System.currentTimeMillis() < _until)
		{
			ThreadPool.schedule(this::step, STEP);
			return;
		}
		report();
	}

	private void look(Player player, Card card, Seen seen)
	{
		final boolean caster = PhantomHunterOutfit.caster(player);
		final Monster target = (player.getTarget() instanceof Monster mob) && !mob.isAlikeDead() ? mob : null;
		final double hp = player.getCurrentHp() / Math.max(1, player.getMaxHp());
		// В пати и на поводу у чужого такта автобой молчит, и его очередь ничего не решает.
		final boolean led = player.isAutoPlaying() && (target != null);
		final int about = target == null ? 0 : target.getObjectId();
		for (Integer id : player.getAutoUseSettings().getAutoSkills())
		{
			final Skill skill = player.getKnownSkill(id);
			if (skill != null)
			{
				check(player, seen, "queues " + skill.getName() + " that the weapon in hand cannot use", led && !PhantomCompat.weaponFits(player, skill));
				check(player, seen, "is a fighter and queues the spell " + skill.getName(), led && !caster && skill.isMagic() && !card.names(id));
				check(player, seen, "queues " + skill.getName() + " that mostly fails on " + (target == null ? "" : target.getName()), about, led && caster && card.attacks().stream().noneMatch(line -> line.fresh() && (line.id() == id)) && (PhantomClassCards.failure(skill, target.getLevel()) >= 50));
			}
		}
		check(player, seen, "is a mage and goes at the mob with a staff", led && caster && player.getAutoUseSettings().getAutoActions().contains(2) && !PhantomClassCards.melee(player) && (PhantomHunterOutfit.meleeAttacker(player) == null) && !PhantomHunterOutfit.outOfMana(player));
		final Summon servitor = PhantomClassCards.servitorHeal(player) == 0 ? null : PhantomCompat.servitor(player);
		if (servitor != null)
		{
			check(player, seen, "sits while his servitor is dying", player.isSitting() && !servitor.isDead() && (servitor.getCurrentHp() < (servitor.getMaxHp() * 0.4)) && (player.getCurrentMp() > (player.getMaxMp() * 0.3)));
		}
		if (!caster && led && player.isInCombat())
		{
			final double share = (target.getCurrentHp() * 100) / Math.max(1, target.getMaxHp());
			check(player, seen, "wastes mana on a dying mob", about, player.getAutoUseSettings().getAutoSkills().stream().anyMatch(id -> share < card.attacks().stream().filter(line -> line.id() == (card.names(id) ? id : PhantomClassCardModel.ANY)).mapToInt(line -> line.term("targetAbove")).min().orElse(0)));
		}

		check(player, seen, "holds a queue his charges are not enough for", led && player.isInCombat() && (player.getAutoUseSettings().getAutoSkills().size() == 1) && (player.getKnownSkill(player.getAutoUseSettings().getAutoSkills().get(0)) instanceof Skill only) && (player.getCharges() < only.getChargeConsumeCount()));
		check(player, seen, "rests under a toggle that eats his HP or mana", player.isSitting() && card.toggles().stream().anyMatch(toggle -> toggle.costly() && player.isAffectedBySkill(toggle.id())));
		final boolean escaping = PhantomClassCards.escaping(player);
		seen.escapes += escaping && !seen.escaping ? 1 : 0;
		seen.escaping = escaping;
		check(player, seen, "is out of reach and fights on", escaping && player.isAutoPlaying());

		if (about != seen.target)
		{
			if (seen.fight.length() > 0)
			{
				seen.fights++;
				if ((seen.fights <= 3) && (_seen.size() <= FOUGHT))
				{
					LOGGER.info(TAG + who(player) + " fought with" + seen.fight + ".");
				}
				seen.fight.setLength(0);
			}
			seen.target = about;
		}
		final int casting = player.isCastingNow() ? PhantomCompat.castingSkillId(player) : 0;
		final boolean formed = (card.value("form", 0) != 0) && (PhantomCompat.formId(player) == card.value("form", 0));
		check(player, seen, "stands in his form and does not strike", about, led && formed && player.isInCombat() && (casting == 0) && !player.isAttackingNow() && !player.isMoving());
		if ((casting != 0) && (casting != seen.casting) && seen.known)
		{
			// Удары формы сервер держит отдельным списком.
			final Skill own = player.getKnownSkill(casting);
			final Skill skill = (own == null) && formed ? PhantomCompat.formSkill(player, casting) : own;
			if ((skill != null) && (target != null))
			{
				seen.fight.append(' ').append(skill.getName()).append(',');
				final List<Attack> lines = card.attacks().stream().filter(line -> line.id() == casting).toList();
				if (!lines.isEmpty() && lines.stream().allMatch(line -> line.is("notFront") || line.is("back")))
				{
					seen.flanks++;
					seen.faced += PhantomFlank.front(player, target) ? 1 : 0;
				}
				// В дороге меняется порядок, но метки только для толстых остаются под тем же запретом.
				if (!lines.isEmpty() && lines.stream().allMatch(line -> line.is("tough")) && !PhantomClassCards.tough(target) && !target.isRaid() && !player.isInDuel() && !player.isInOlympiadMode())
				{
					wrong(player, "casts " + skill.getName() + " meant for a tough mob on " + target.getName());
				}
				final boolean again = card.attacks().stream().anyMatch(line -> line.fresh() && (line.id() == casting) && target.isAffectedBySkill(line.mark() > 0 ? line.mark() : casting));
				if (again && !pauses(player, card, casting))
				{
					wrong(player, "casts " + skill.getName() + " on a mob that is already under it");
				}
				if ((servitor != null) && !servitor.isDead() && !target.isInCombat() && (target.getCurrentHp() >= target.getMaxHp()) && !skill.isToggle() && (skill.getCastRange() > 0) && card.names(casting))
				{
					seen.early++;
				}
			}
			else if (skill != null)
			{
				seen.heals++;
			}
		}
		seen.casting = casting;

		final boolean kiting = PhantomTactics.kiting(player, System.currentTimeMillis());
		seen.steps += kiting && !seen.moved ? 1 : 0;
		seen.moved = kiting;
		if (player.isSitting() && !seen.sitting)
		{
			seen.rests++;
			final PhantomClassCards.Mana mana = PhantomClassCards.mana(player);
			final double mp = player.getCurrentMp() / Math.max(1, player.getMaxMp());
			if (seen.known && !player.isInParty() && PhantomClassCards.furious(player, card) && ((hp * 100) > card.value("furyHp", 0)))
			{
				wrong(player, "sits down in his fury, HP " + (int) (hp * 100) + "%");
			}
			// В пати отдых объявляет ведущий. Порог — его же: лекарю со стойкой силы нужны на вход, он садится и при 80 %. Запас — на восстановление между посадкой и взглядом.
			final double rest = Math.max(0.7, PhantomHunterManager.restHp(player, PhantomData.getInstance().getTemplate(player.getName())) + 0.05);
			if (seen.known && !player.isInParty() && !player.isInsideZone(ZoneId.PEACE) && (hp > rest) && ((mana == null) || (mp > 0.55)))
			{
				wrong(player, "sits down for nothing, HP " + (int) (hp * 100) + "%, MP " + (int) (mp * 100) + "%");
			}
		}
		seen.sitting = player.isSitting();
	}

	/** Главный удар откатывается дольше, чем кастуется, и карточка велит заполнять паузу этим умением: тогда повтор по замедленному — не ошибка. */
	private static boolean pauses(Player player, Card card, int casting)
	{
		return card.attacks().stream().anyMatch(line -> line.filler() && (line.id() == casting)) && card.attacks().stream().filter(line -> !line.filler() && !line.fresh()).map(line -> player.getKnownSkill(line.id())).anyMatch(skill -> (skill != null) && (skill.getReuseDelay() > skill.getHitTime()));
	}

	/** Ошибка, если так подряд несколько сверок: оружие меняется раньше, чем очередь. */
	private void check(Player player, Seen seen, String what, boolean bad)
	{
		check(player, seen, what, 0, bad);
	}

	/**
	 * Счёт начинается заново, если сверку пропустили (сменил удар, нет слуги или цели, вышел из боя, автобой молчит) или речь уже о другом мобе: иначе шесть разных мобов по одному взгляду сошли бы за одну долгую ошибку.
	 * @param about о каком мобе речь; 0 — не о мобе
	 */
	private void check(Player player, Seen seen, String what, int about, boolean bad)
	{
		if (!bad)
		{
			seen.lasting.remove(what);
			return;
		}
		final Streak last = seen.lasting.get(what);
		if ((last != null) && (last.step() == _step))
		{
			return;
		}
		final Streak now = new Streak((last != null) && (last.step() == (_step - 1)) && (last.about() == about) ? last.count() + 1 : 1, _step, about);
		seen.lasting.put(what, now);
		if (now.count() == LASTS)
		{
			wrong(player, what);
		}
	}


	private void wrong(Player player, String what)
	{
		_wrong++;
		final String kind = what.replaceAll("\\d+", "#").replaceAll("(queues|casts|queues the spell) (?:[A-Z][\\w'-]* ?|of |the |to )+", "$1 … ").replaceAll("fails on .*", "fails");
		if (_kinds.merge(kind, 1, Integer::sum) <= SHOWN)
		{
			LOGGER.info(TAG + "WRONG " + who(player) + " " + what + "; MP " + (int) ((player.getCurrentMp() * 100) / Math.max(1, player.getMaxMp())) + "%, " + player.getAI().getIntention() + (player.isInParty() ? ", in a party" : "") + ", queue " + player.getAutoUseSettings().getAutoSkills() + ".");
		}
	}

	private static String who(Player player)
	{
		return player.getName() + " (" + player.getLevel() + ", " + player.getPlayerClass().name() + ")";
	}

	private void report()
	{
		final Map<String, int[]> sat = new TreeMap<>();
		for (Map.Entry<Player, Seen> entry : _seen.entrySet())
		{
			final Seen seen = entry.getValue();
			final int[] sum = sat.computeIfAbsent(entry.getKey().getPlayerClass().name(), key -> new int[4]);
			sum[0]++;
			sum[1] += seen.looks;
			sum[2] += seen.sat;
			sum[3] += seen.busy;
		}
		sat.forEach((name, sum) -> LOGGER.info(TAG + "alone in the field, " + name + " x" + sum[0] + ": sits " + ((sum[2] * 100) / Math.max(1, sum[1])) + "%, fights " + ((sum[3] * 100) / Math.max(1, sum[1])) + "% of the time."));
		if (!_cards)
		{
			LOGGER.info(TAG + "HunterClassCards is off, nothing to judge. " + TAG + "done.");
			return;
		}
		int mages = 0;
		int fighters = 0;
		int steps = 0;
		int heals = 0;
		int rests = 0;
		int early = 0;
		int opened = 0;
		int flanks = 0;
		int faced = 0;
		int escapes = 0;
		final Map<String, Integer> cards = new TreeMap<>();
		for (Map.Entry<Player, Seen> entry : _seen.entrySet())
		{
			final Seen seen = entry.getValue();
			final boolean caster = PhantomHunterOutfit.caster(entry.getKey());
			mages += caster && (seen.fights > 0) ? 1 : 0;
			fighters += !caster && (seen.fights > 0) ? 1 : 0;
			steps += seen.steps;
			heals += seen.heals;
			rests += seen.rests;
			early += seen.early;
			flanks += seen.flanks;
			faced += seen.faced;
			escapes += seen.escapes;
			opened += (PhantomClassCards.servitorHeal(entry.getKey()) > 0) ? seen.fights : 0;
			final Card card = PhantomClassCards.card(entry.getKey());
			if ((card != null) && (seen.fights > 0))
			{
				cards.merge(card.name(), 1, Integer::sum);
			}
		}
		if ((early * 5) > Math.max(5, opened))
		{
			_wrong++;
			LOGGER.info(TAG + "WRONG summoners opened " + early + " of " + opened + " fights themselves, before their servitors.");
		}
		if ((faced * 4) > Math.max(4, flanks))
		{
			_wrong++;
			LOGGER.info(TAG + "WRONG " + faced + " of " + flanks + " strikes in the back met the mob face to face.");
		}
		LOGGER.info(TAG + "strikes in the back " + flanks + ", of them in the face " + faced + "; escapes " + escapes + ".");
		LOGGER.info(TAG + "wrong by kind: " + _kinds + ".");
		LOGGER.info(TAG + "cards seen fighting: " + cards + ".");
		LOGGER.info(TAG + ((_wrong == 0) && (mages > 0) && (fighters > 0) ? "PASS" : "FAIL") + ": wrong " + _wrong + ", mages fought " + mages + ", fighters " + fighters + ", steps back " + steps + ", heals and buffs " + heals + ", rests " + rests + ". " + TAG + "done.");
	}
}
