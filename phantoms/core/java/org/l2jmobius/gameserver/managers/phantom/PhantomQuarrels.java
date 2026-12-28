// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.Deed;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.Grievance;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.Intent;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.Refusal;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.State;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.Terms;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuarrelModel.Way;
import org.l2jmobius.gameserver.managers.phantom.PhantomRelations.Kind;

/**
 * L2Hub: ссоры и примирение (docs/PHANTOMS.md; ключ {@code HunterQuarrels}, по умолчанию выключен; правила — {@link PhantomQuarrelModel}).
 * Числа отношений ведёт {@link PhantomRelations}, здесь — из-за чего обида и чем кончились попытки помириться. Обиженный — всегда охотник, обидчик — живой или другой охотник.
 * Мирятся словами в чате, аденой или вещами через обычный обмен ({@link PhantomTrade}), через друга обиженного. Спор о добыче меняет следующую пати ({@link #bars}, {@link #byTurn}, {@link #inviteTerms}).
 * Хранится у обиженного в {@value #VARIABLE}. Ключ выключили — записи лежат, на поведение не влияют; включили снова — продолжаются.
 */
public final class PhantomQuarrels
{
	private static final Logger LOGGER = Logger.getLogger(PhantomQuarrels.class.getName());

	static final String VARIABLE = "L2HubQuarrels";
	private static final long TICK = 60000;
	/** Охотники проверяются по частям: каждый — раз в столько тиков. */
	private static final int SLICES = 5;
	/** Попыток помириться между охотниками за тик на весь мир. */
	private static final int TRIES_PER_TICK = 2;
	/** Обидчик-охотник идёт мириться к той же пешке не чаще, мс. */
	private static final long PAIR_GAP = 2400000;
	/** С долгом по добыче в пати живого — столько, мс, потом уходит: раньше, чем полчаса вместе сочтут миром ({@link Way#TURN}). */
	private static final long EARLY = 900000;
	/** Сказал, сколько должен, — обмен в ближайшие 10 минут считается возмещением, а не покупкой. */
	private static final long OFFER = 600000;
	/** Обида остыла до этого — дело забыто. */
	private static final double COOLED = 0.3;
	/** Помирились враги — новость не чаще, мс. */
	private static final long NEWS_GAP = 1800000;
	private static final long SAY_GAP = 60000;
	/** Слышно друг друга в общем чате. */
	private static final int NEAR = 1000;
	private static final int ADENA = 57;

	private static final String[] FORGIVE_LINES = { "ладно, проехали", "ок, мир. но больше так не надо", "забыли. бывает" };
	private static final String[] PAID_LINES = { "вот это разговор. в расчёте, зла не держу", "принято, забыли" };
	private static final String[] FRIEND_LINES = { "ради тебя, ладно. зла больше не держу", "ну раз ты просишь... проехали" };
	private static final String[] PEACE_WORDS = { "%s, давай мириться, хватит дуться", "%s, извини за тот раз, без обид?" };
	private static final String[] PEACE_PAY = { "%s, держи адену за тот раз, и мир", "%s, вот тебе за тот раз. в расчёте?" };

	/** Что решил сервер: пометка для мозгов и готовая реплика без них. */
	record Result(String note, String line)
	{
	}

	/** Охотник (objectId) → обидчик (objectId) → обида; из переменной при первом обращении. */
	private final Map<Integer, Map<Integer, Grievance>> _all = new ConcurrentHashMap<>();
	/** Обидчик → кто из охотников на него в обиде: чтобы и он мог рассказать своё. */
	private final Map<Integer, Set<Integer>> _victims = new ConcurrentHashMap<>();
	/** «Охотник:игрок» → до какого времени обмен — возмещение, мс. */
	private final Map<String, Long> _offers = new ConcurrentHashMap<>();
	private final Map<String, Long> _pairNext = PhantomCooldowns.track(new ConcurrentHashMap<>());
	/** Пары, которые рассчитываются прямо сейчас: тик и уговоры живого не заплатят дважды. */
	private final Set<String> _settling = ConcurrentHashMap.newKeySet();
	/** Охотник в пати живого, с которым спорил о добыче → с какого времени, мс. */
	private final Map<Integer, Long> _early = new ConcurrentHashMap<>();
	private boolean _started;
	private int _slice;
	private long _newsNext;

	private PhantomQuarrels()
	{
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_QUARRELS && PhantomHuntersConfig.HUNTER_RELATIONS;
	}

	/** Один таймер из {@link PhantomRelations#start()}, в том числе для включения без перезапуска. */
	synchronized void start()
	{
		if (!_started)
		{
			_started = true;
			ThreadPool.scheduleAtFixedRate(this::tick, TICK, TICK);
		}
	}

	// ---------- Поступок ----------

	/**
	 * Поступок засчитан в отношения ({@link PhantomRelations#record}): плохой — обида с местом и временем, хороший — может её закрыть.
	 */
	void onRecord(Player hunter, Player other, Kind kind)
	{
		if (!enabled() || !PhantomRelations.isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter) || PhantomManager.getInstance().isSecret(other))
		{
			return;
		}
		final Deed deed = Deed.of(kind.key);
		if (deed != null)
		{
			final long now = now();
			final Map<Integer, Grievance> map = grievances(hunter);
			final Grievance made;
			synchronized (map)
			{
				final Grievance old = map.get(other.getObjectId());
				made = PhantomQuarrelModel.add(old, other.getObjectId(), other.getName(), deed, place(hunter), now, PhantomQuarrelModel.price(deed, hunter.getLevel(), 0));
				if (made == old)
				{
					return;
				}
				map.put(other.getObjectId(), made);
				PhantomQuarrelModel.trim(map);
			}
			_victims.computeIfAbsent(other.getObjectId(), id -> ConcurrentHashMap.newKeySet()).add(hunter.getObjectId());
			store(hunter, map, false);
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " holds a grievance against " + other.getName() + ": " + made.deed().code + " at " + made.place() + ", time " + made.times() + ", price " + made.price() + ".");
			return;
		}

		final Grievance open = open(hunter, other);
		if (open == null)
		{
			return;
		}
		switch (kind)
		{
			case APOLOGIZED ->
			{
				// «Сорян» на предъяву за моба: извинился сразу и ушёл со спота.
				if (open.deed() == Deed.CONTESTED)
				{
					forgive(hunter, other, open, Way.WORDS);
				}
			}
			case SAVED, REVIVED ->
			{
				if (!open.deed().heavy())
				{
					forgive(hunter, other, open, Way.DEED);
				}
			}
			case HUNTED ->
			{
				if ((open.deed() == Deed.LOOT) && hunter.isInParty() && turns(hunter.getParty()))
				{
					forgive(hunter, other, open, Way.TURN);
				}
			}
			default ->
			{
			}
		}
	}

	/**
	 * Из-за чего: моб или вещь. Зовут сразу после {@link PhantomRelations#record}; обида без вещи получает её один раз.
	 * @param worth цена вещи, или 0
	 */
	void about(Player hunter, Player other, Kind kind, String thing, long worth)
	{
		final Grievance g = open(hunter, other);
		if ((g == null) || !g.thing().isEmpty() || !g.deed().code.equals(kind.key))
		{
			return;
		}
		replace(hunter, g, g.about(thing, worth > 0 ? PhantomQuarrelModel.price(g.deed(), hunter.getLevel(), worth) : 0));
	}

	/** @return незакрытая обида охотника на этого игрока или {@code null} */
	Grievance open(Player hunter, Player other)
	{
		if (!enabled() || (hunter == null) || (other == null) || !PhantomRelations.isHunter(hunter))
		{
			return null;
		}
		final Grievance g = get(hunter, other.getObjectId());
		return (g != null) && g.open() && !PhantomQuarrelModel.stale(g, now()) ? g : null;
	}

	private static String place(Player hunter)
	{
		final HuntSpot spot = PhantomHunterManager.getInstance().huntSpot(hunter);
		return spot != null ? spot.name : String.valueOf(MapRegionData.getInstance().getClosestTownName(hunter));
	}

	// ---------- Пати после спора о добыче ----------

	private Terms terms(Player one, Player two)
	{
		final int hours = PhantomHuntersConfig.HUNTER_QUARREL_HOURS;
		final Terms a = PhantomQuarrelModel.terms(open(one, two), now(), hours);
		final Terms b = PhantomQuarrelModel.terms(open(two, one), now(), hours);
		return a.compareTo(b) >= 0 ? a : b;
	}

	/** Самое строгое условие между двумя пати (или одиночками). */
	private Terms worst(Player one, Player two)
	{
		Terms worst = Terms.NONE;
		for (Player a : side(one))
		{
			for (Player b : side(two))
			{
				final Terms terms = a == b ? Terms.NONE : terms(a, b);
				if (terms.compareTo(worst) > 0)
				{
					worst = terms;
				}
			}
		}
		return worst;
	}

	private static Collection<Player> side(Player player)
	{
		return player.isInParty() ? player.getParty().getMembers() : List.of(player);
	}

	/** Лут в этой пати по кругу. */
	static boolean turns(Party party)
	{
		return turns(party.getDistributionType());
	}

	private static boolean turns(PartyDistributionType type)
	{
		return (type == PartyDistributionType.BY_TURN) || (type == PartyDistributionType.BY_TURN_INCLUDING_SPOIL);
	}

	/**
	 * Охотникам в одну пати нельзя: спор о добыче свежий, или пати уже собрана, а лут в ней не по кругу.
	 */
	boolean bars(Player one, Player two)
	{
		if (!enabled())
		{
			return false;
		}
		final Terms terms = worst(one, two);
		return (terms == Terms.NO) || ((terms == Terms.TURN) && ((one.isInParty() && !turns(one.getParty())) || (two.isInParty() && !turns(two.getParty()))));
	}

	/** Новую пати этих двоих собирать только с лутом по кругу и ненадолго. */
	boolean byTurn(Player one, Player two)
	{
		return enabled() && (worst(one, two) == Terms.TURN);
	}

	/**
	 * Живой зовёт охотника, с которым не поделил добычу.
	 * @param type какой лут стоит в его приглашении; пати уже есть — смотрим её
	 * @return что ответить вместо согласия; {@code null} — идёт
	 */
	String inviteTerms(Player living, Player hunter, PartyDistributionType type)
	{
		if (!enabled())
		{
			return null;
		}
		// Только он сам: с остальными в его пати охотник разберётся на месте.
		final Terms terms = terms(living, hunter);
		if ((terms == Terms.NONE) || ((terms == Terms.TURN) && turns(living.isInParty() ? living.getParty().getDistributionType() : type)))
		{
			return null;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " declines the party of " + living.getName() + ": the loot dispute, " + (terms == Terms.NO ? "too fresh." : "wants loot by turn."));
		return PhantomSpeech.line(terms == Terms.NO ? "не, после той истории с дропом я с тобой пока не хожу" : "пойду, только если лут по очереди. поставь в пати и зови");
	}

	// ---------- Разговор ----------

	/**
	 * Живой сказал охотнику про ссору: извинился, спросил причину или цену, просит за другого.
	 * @return решение сервера; {@code null} — речь не об этом
	 */
	Result talk(Player speaker, Player hunter, PhantomTemplate template, String text)
	{
		if (!enabled() || (text == null) || !template.isHunter() || template.isReaper() || !PhantomNear.getInstance().isLive(speaker) || PhantomManager.getInstance().isSecret(hunter))
		{
			return null;
		}
		final String clean = PhantomOrders.normalize(text);
		final Intent intent = PhantomQuarrelModel.intent(clean);
		final boolean plea = PhantomQuarrelModel.plea(clean);
		if ((intent == null) && !plea)
		{
			return null;
		}

		// Просят за третьего или спрашивают о нём.
		for (Grievance g : list(hunter))
		{
			if (g.open() && (g.offender() != speaker.getObjectId()) && PhantomQuarrelModel.names(clean, PhantomOrders.normalize(g.name())))
			{
				return plea ? mediate(speaker, hunter, template, g) : intent == Intent.WHY ? told(victimStory(g, g.name(), female(g.offender())), "объясни, что у тебя с " + g.name()) : null;
			}
		}
		// Обиженный — другой охотник, а этот — обидчик: расскажет своё или пойдёт мириться.
		for (Integer id : _victims.getOrDefault(hunter.getObjectId(), Set.of()))
		{
			final Player victim = World.getPlayer(id);
			final Grievance g = open(victim, hunter);
			if ((g != null) && PhantomQuarrelModel.names(clean, PhantomOrders.normalize(victim.getName())))
			{
				return plea ? persuade(speaker, hunter, template, victim, g) : intent == Intent.WHY ? told(offenderStory(g), "объясни своё: " + victim.getName() + " на тебя в обиде") : null;
			}
		}

		final Grievance own = open(hunter, speaker);
		if ((own == null) || (intent == null))
		{
			return null;
		}
		return switch (intent)
		{
			case WHY -> told(victimStory(own, PhantomSpeech.line("ты"), speaker.getAppearance().isFemale()), "объясни, за что обижен");
			case PRICE -> offer(speaker, hunter, own);
			case SORRY -> sorry(speaker, hunter, template, own);
		};
	}

	private static Result told(String story, String what)
	{
		return new Result("сделано: " + what + ". Как было с твоей стороны: " + story, story);
	}

	private Result offer(Player speaker, Player hunter, Grievance g)
	{
		_offers.put(key(hunter, speaker.getObjectId()), System.currentTimeMillis() + OFFER);
		final String price = money(g.rest());
		return new Result("сделано: назови, чем загладить: " + price + " адены или вещами на столько же, через обмен рядом с тобой", PhantomSpeech.format("с тебя %s адены или вещами на столько же. кидай обмен, и забыли", price));
	}

	private Result sorry(Player speaker, Player hunter, PhantomTemplate template, Grievance g)
	{
		final Refusal why = PhantomQuarrelModel.decide(g, Way.WORDS, template.getTemper(), false, 0, now(), Rnd.get(100));
		if (why == null)
		{
			if (!forgive(hunter, speaker, g, Way.WORDS))
			{
				return no(Refusal.FRESH, g);
			}
			return new Result("сделано: ты принял извинения, мир", line(FORGIVE_LINES));
		}
		refuse(hunter, g, why, Way.WORDS, speaker.getName());
		if ((why == Refusal.HEAVY) || (why == Refusal.AGAIN))
		{
			// Сразу говорит, чего хочет: дальше обмен.
			_offers.put(key(hunter, speaker.getObjectId()), System.currentTimeMillis() + OFFER);
		}
		return no(why, g);
	}

	/** Друг охотника просит за обидчика; тот может быть и не в сети. */
	private Result mediate(Player speaker, Player hunter, PhantomTemplate template, Grievance g)
	{
		final Refusal why = PhantomQuarrelModel.decide(g, Way.FRIEND, template.getTemper(), close(hunter, speaker), 0, now(), Rnd.get(100));
		if (why == null)
		{
			if (!forgive(hunter, World.getPlayer(g.offender()), g, Way.FRIEND))
			{
				return no(Refusal.FRESH, g);
			}
			return new Result("сделано: ты помирился с " + g.name() + ", потому что попросил " + speaker.getName(), line(FRIEND_LINES));
		}
		refuse(hunter, g, why, Way.FRIEND, speaker.getName());
		return no(why, g);
	}

	/** Живой уговаривает обидчика-охотника пойти мириться: согласится, если не враг просящему, и пробует сразу. */
	private Result persuade(Player speaker, Player offender, PhantomTemplate template, Player victim, Grievance g)
	{
		if (PhantomRelations.getInstance().isEnemy(offender, speaker))
		{
			return new Result("нельзя: ты сам в обиде на того, кто просит, мириться не пойдёшь", PhantomSpeech.line("не тебе меня учить"));
		}
		final Way way = close(victim, speaker) ? Way.FRIEND : g.deed().heavy() || (g.times() >= PhantomQuarrelModel.AGAIN) ? Way.PAY : Way.WORDS;
		final Refusal why = approach(victim, offender, way, speaker);
		if (why == null)
		{
			return new Result("сделано: ты помирился с " + victim.getName(), PhantomSpeech.format("ок, с %s помирились", victim.getName()));
		}
		return new Result("нельзя: ты попробовал помириться, но " + victim.getName() + " не хочет", PhantomSpeech.format("да я пробовал, %s ни в какую", victim.getName()));
	}

	private static Result no(Refusal why, Grievance g)
	{
		final String rest = money(g.rest());
		return switch (why)
		{
			case FRESH -> new Result("нельзя: слишком свежо, ты ещё не остыл", PhantomSpeech.line("не сейчас, дай остыть"));
			case HEAVY -> new Result("нельзя: за такое словами не отделаться, нужно возместить " + rest + " адены", PhantomSpeech.format("за такое словами не отделаться. %s адены через обмен, тогда поговорим", rest));
			case AGAIN -> new Result("нельзя: это уже не первый раз, словам не веришь, нужно возместить " + rest + " адены", PhantomSpeech.format("это уже не первый раз, словам не верю. %s адены, и мир", rest));
			case PROUD -> new Result("нельзя: ты не веришь извинениям, пусть подойдёт позже или возместит", PhantomSpeech.line("не верю я в эти извинения. потом поговорим"));
			case LITTLE -> new Result("нельзя: этого мало, осталось " + rest + " адены", PhantomSpeech.format("этого мало, ещё %s, и забыли", rest));
			case STRANGER -> new Result("нельзя: ты не настолько знаком с тем, кто просит", PhantomSpeech.line("мы с тобой не так близко знакомы, чтобы за других просить"));
		};
	}

	/** Свой: друг, соклановец, в списке друзей. */
	private static boolean close(Player hunter, Player other)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		return !relations.isEnemy(hunter, other) && (relations.isFriend(hunter, other) || PhantomHunterClans.clanmates(hunter, other) || hunter.getFriendList().contains(other.getObjectId()));
	}

	// ---------- Возмещение ----------

	/**
	 * Обмен с этим игроком — возмещение: он враг с открытой обидой или только что спросил, сколько должен. За вещи охотник тогда не платит.
	 */
	boolean compensation(Player hunter, Player player)
	{
		final Grievance g = open(hunter, player);
		return (g != null) && (PhantomRelations.getInstance().isEnemy(hunter, player) || (System.currentTimeMillis() < _offers.getOrDefault(key(hunter, player.getObjectId()), 0L)));
	}

	/** Враг открыл обмен, ничего не спросив: охотник сразу говорит, что платить не будет и сколько ждёт сам. */
	String expects(Player hunter, Player player)
	{
		if (!compensation(hunter, player) || (System.currentTimeMillis() < _offers.getOrDefault(key(hunter, player.getObjectId()), 0L)))
		{
			return null;
		}
		return offer(player, hunter, open(hunter, player)).line();
	}

	/**
	 * Что лежит в окне обмена — в счёт обиды: во сколько оценено и хватит ли. Говорит сервер, не мозги: речь о вещах живого.
	 * @param value сколько это стоит в адене
	 * @return {@code null} — это не возмещение
	 */
	String counts(Player hunter, Player player, long value)
	{
		if (!compensation(hunter, player))
		{
			return null;
		}
		final Grievance g = open(hunter, player);
		if (g == null)
		{
			return null;
		}
		final long rest = g.rest();
		return generous(rest, value) ? PhantomSpeech.format("это всё в счёт той истории, не покупаю. тут на %s, а с тебя %s, сдачи не дам. точно отдаёшь?", money(value), money(rest)) : value >= rest ? PhantomSpeech.line("это в счёт той истории, хватит. жми ок, и мир") : PhantomSpeech.format("это в счёт той истории, тяну на %s. останется ещё %s", money(value), money(rest - value));
	}

	/** Несёт заметно больше, чем должен: без предупреждения такой обмен не подтверждать. */
	boolean generous(Player hunter, Player player, long value)
	{
		final Grievance g = compensation(hunter, player) ? open(hunter, player) : null;
		return (g != null) && generous(g.rest(), value);
	}

	private static boolean generous(long rest, long value)
	{
		return value > (rest + (rest / 4));
	}

	/**
	 * Обмен уже прошёл: адена и вещи у охотника. Мало — сумма запоминается, остаток меньше.
	 * @param value сколько это стоит в адене
	 * @return что сказать; {@code null} — обиды нет, это просто подарок
	 */
	Result paid(Player hunter, Player player, long value)
	{
		final Grievance after = credit(hunter, player, value);
		if (after == null)
		{
			return null;
		}
		if (!after.open())
		{
			_offers.remove(key(hunter, player.getObjectId()));
			return new Result("Игрок " + player.getName() + " возместил тебе обиду через обмен. Ты согласился: мир. Скажи ему это коротко.", line(PAID_LINES));
		}
		_offers.put(key(hunter, player.getObjectId()), System.currentTimeMillis() + OFFER);
		return new Result("Игрок " + player.getName() + " отдал тебе часть возмещения за обиду, осталось " + money(after.rest()) + " адены. Скажи ему это коротко.", no(Refusal.LITTLE, after).line());
	}

	/**
	 * Деньги уже отданы: засчитать той обиде, что записана сейчас, даже если она успела смениться.
	 * @return какой стала обида; {@code null} — открытой нет
	 */
	private Grievance credit(Player hunter, Player other, long value)
	{
		final Map<Integer, Grievance> map = grievances(hunter);
		final Grievance after;
		synchronized (map)
		{
			final Grievance g = open(hunter, other);
			if ((g == null) || (value <= 0))
			{
				return null;
			}
			final Refusal why = PhantomQuarrelModel.decide(g, Way.PAY, 1, false, value, now(), 0);
			after = why == null ? g.withPaid(value).forgiven(Way.PAY, false) : g.withPaid(value).refused(why, Way.PAY, now());
			map.put(other.getObjectId(), after);
		}
		store(hunter, map, true);
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " gets " + value + " adena worth from " + other.getName() + " for the grievance (" + after.deed().code + "), " + after.rest() + " left.");
		if (!after.open())
		{
			peace(hunter, other, after, Way.PAY);
		}
		return after;
	}

	// ---------- Исход ----------

	/** @param other обидчик или {@code null} — не в сети: число обиды тогда гаснет, когда он появится ({@link #tick})
	 * @return {@code false} — за это время обидел снова, простить нечего */
	private boolean forgive(Player hunter, Player other, Grievance g, Way way)
	{
		if (!replace(hunter, g, g.forgiven(way, other == null)))
		{
			return false;
		}
		peace(hunter, other, g, way);
		return true;
	}

	private void peace(Player hunter, Player other, Grievance g, Way way)
	{
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " forgives " + g.name() + " (" + g.deed().code + "): " + way.name().toLowerCase(Locale.ROOT) + ".");
		if (other == null)
		{
			return;
		}
		final boolean enemy = PhantomRelations.getInstance().isEnemy(hunter, other);
		PhantomRelations.getInstance().reconcile(hunter, other);
		final long now = System.currentTimeMillis();
		if (enemy && PhantomStories.enabled() && (now >= _newsNext))
		{
			_newsNext = now + NEWS_GAP;
			PhantomNews.post("peace", PhantomSpeech.format("Помирились: %s и %s", hunter.getName(), other.getName()), hunter.getName(), hunter);
		}
	}

	private void refuse(Player hunter, Grievance g, Refusal why, Way way, String who)
	{
		if (!replace(hunter, g, g.refused(why, way, now())))
		{
			return;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " does not forgive " + g.name() + " (" + g.deed().code + "), asked by " + who + ": " + why.name().toLowerCase(Locale.ROOT) + ".");
	}

	// ---------- Охотники между собой ----------

	private void tick()
	{
		if (!enabled())
		{
			_early.clear();
			return;
		}
		try
		{
			_slice = (_slice + 1) % SLICES;
			int tries = 0;
			for (Player hunter : World.getPlayers())
			{
				if (((hunter.getObjectId() % SLICES) != _slice) || !PhantomRelations.isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter))
				{
					continue;
				}
				final List<Grievance> list = list(hunter);
				if (list.isEmpty())
				{
					continue;
				}
				for (Grievance g : list)
				{
					final Player other = World.getPlayer(g.offender());
					if (fades(hunter, other, g) || (other == null) || !g.open() || (tries >= TRIES_PER_TICK) || !PhantomRelations.isHunter(other) || !ripe(hunter, other))
					{
						continue;
					}
					tries++;
					settle(hunter, other, g);
				}
				leaveEarly(hunter);
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + e, e);
		}
	}

	/** Срок вышел или обида остыла сама — запись не нужна. Помирились без него — отношение догоняет. */
	private boolean fades(Player hunter, Player other, Grievance g)
	{
		if (!PhantomQuarrelModel.stale(g, now()))
		{
			if (other == null)
			{
				return false;
			}
			if (!g.open())
			{
				// Простили, пока его не было. Один раз: дальше вражда — уже по новому поводу.
				if (g.later() && replace(hunter, g, g.forgiven(g.way(), false)))
				{
					PhantomRelations.getInstance().reconcile(hunter, other);
				}
				return false;
			}
			if ((PhantomRelations.getInstance().grudge(hunter, other) >= COOLED) || (PhantomQuarrelModel.terms(g, now(), PhantomHuntersConfig.HUNTER_QUARREL_HOURS) != Terms.NONE))
			{
				return false;
			}
		}
		final Map<Integer, Grievance> map = grievances(hunter);
		synchronized (map)
		{
			map.remove(g.offender(), g);
		}
		store(hunter, map, false);
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " forgets the grievance against " + g.name() + ".");
		return true;
	}

	/** Пора ли обидчику идти мириться: оба живы и свободны от боя, кланы не воюют, эта пара давно не пробовала. */
	private boolean ripe(Player hunter, Player other)
	{
		final long now = System.currentTimeMillis();
		final String key = key(hunter, other.getObjectId());
		if ((now < _pairNext.getOrDefault(key, 0L)) || hunter.isDead() || other.isDead() || hunter.isInCombat() || other.isInCombat() || PhantomCompat.atWar(hunter.getClan(), other.getClan()))
		{
			return false;
		}
		_pairNext.put(key, now + PAIR_GAP);
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(other.getName());
		// Вспыльчивый мириться идёт неохотно.
		return (template != null) && (Rnd.get(100) < (50 / Math.max(0.5, template.getTemper())));
	}

	private void settle(Player hunter, Player other, Grievance g)
	{
		final boolean words = !g.deed().heavy() && (g.times() < PhantomQuarrelModel.AGAIN);
		if (words && (g.why() != Refusal.PROUD))
		{
			approach(hunter, other, Way.WORDS, null);
			return;
		}
		final Player friend = mutual(hunter, other);
		if ((friend != null) && ((g.way() != Way.FRIEND) || (g.why() != Refusal.PROUD)))
		{
			approach(hunter, other, Way.FRIEND, friend);
		}
		else if (PhantomHunterOutfit.freeAdena(other) >= g.rest())
		{
			approach(hunter, other, Way.PAY, null);
		}
	}

	/** Общий знакомый в мире: свой обиженному, знает обидчика и сам с ним не враждует. */
	private static Player mutual(Player hunter, Player other)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		for (Player friend : World.getPlayers())
		{
			if ((friend != hunter) && (friend != other) && PhantomRelations.isHunter(friend) && close(hunter, friend) && (relations.isFriend(friend, other) || PhantomRegulars.knows(friend, other)) && !relations.isEnemy(friend, other))
			{
				return friend;
			}
		}
		return null;
	}

	/**
	 * Обидчик-охотник пришёл мириться.
	 * @param friend кто просит за него или уговорил; может быть {@code null}
	 * @return почему не простили; {@code null} — мир
	 */
	private Refusal approach(Player hunter, Player other, Way way, Player friend)
	{
		final String key = key(hunter, other.getObjectId());
		if (!_settling.add(key))
		{
			return Refusal.PROUD;
		}
		try
		{
			// Обида — какой она стала сейчас, а не когда её выбрали.
			final Grievance g = open(hunter, other);
			return g == null ? null : approach(hunter, other, g, way, friend);
		}
		finally
		{
			_settling.remove(key);
		}
	}

	private Refusal approach(Player hunter, Player other, Grievance g, Way way, Player friend)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		final long rest = g.rest();
		final boolean pays = way == Way.PAY;
		if ((template == null) || (pays && (PhantomHunterOutfit.freeAdena(other) < rest)))
		{
			return Refusal.LITTLE;
		}
		final boolean heard = say(other, hunter, "QUARREL_PEACE", "ты хочешь помириться с " + hunter.getName() + " после ссоры. Скажи ему одну короткую реплику", String.format(PhantomSpeech.line(pick(pays ? PEACE_PAY : PEACE_WORDS)), hunter.getName()));
		Refusal why = PhantomQuarrelModel.decide(g, way, template.getTemper(), (friend != null) && close(hunter, friend), rest, now(), Rnd.get(100));
		if (pays && (why == null))
		{
			// Сначала деньги, потом мир: авария между ними оставит обиду открытой, но адену не удвоит и не потеряет.
			if (!pay(other, hunter, rest))
			{
				why = Refusal.LITTLE;
			}
			else
			{
				final Grievance after = credit(hunter, other, rest);
				if ((after != null) && after.open())
				{
					// Пока платил, обидел снова: внесённое засчитано, остальное — в другой раз.
					return Refusal.LITTLE;
				}
			}
		}
		else if ((why == null) && !forgive(hunter, other, g, way))
		{
			return Refusal.FRESH;
		}
		final String who = friend != null ? friend.getName() : other.getName();
		final Result result;
		if (why == null)
		{
			result = new Result("ты помирился с " + other.getName() + ". Скажи ему одну короткую реплику", line(way == Way.PAY ? PAID_LINES : FORGIVE_LINES));
		}
		else
		{
			refuse(hunter, g, why, way, who);
			result = new Result(other.getName() + " хочет помириться, но " + no(why, g).note() + ". Откажи одной короткой репликой", no(why, g).line());
		}
		if (heard)
		{
			ThreadPool.schedule(() -> say(hunter, other, "QUARREL_REPLY", result.note(), result.line()), Rnd.get(3000, 6000));
		}
		return why;
	}

	/** Адена от охотника охотнику штатным переносом Mobius: стопка уходит и приходит одним действием. */
	private static boolean pay(Player from, Player to, long amount)
	{
		final Item adena = from.getInventory().getAdenaInstance();
		if ((amount <= 0) || (adena == null) || (adena.getCount() < amount) || PhantomTownStop.needsReload(from) || PhantomTownStop.needsReload(to) || from.isProcessingTransaction() || to.isProcessingTransaction() || from.isInStoreMode() || to.isInStoreMode())
		{
			return false;
		}
		// По кошельку получателя судить нельзя: он в это время подбирает и тратит.
		final boolean done = PhantomCompat.transferItem(from, adena.getObjectId(), amount, to) != null;
		LOGGER.info(PhantomQuarrels.class.getSimpleName() + ": " + from.getName() + " gives " + to.getName() + " " + amount + " adena to settle the quarrel" + (done ? "." : ", but it did not go through."));
		return done;
	}

	/**
	 * Вслух — только если они рядом, есть живой слушатель и вокруг тихо; ответ тишины не ждёт.
	 * @return сказал
	 */
	private static boolean say(Player speaker, Player other, String kind, String what, String line)
	{
		if (speaker.isDead() || (speaker.calculateDistance2D(other) > NEAR) || !PhantomBanter.audience(speaker) || (!"QUARREL_REPLY".equals(kind) && !PhantomQuiet.getInstance().allowed(speaker, kind, System.currentTimeMillis())))
		{
			return false;
		}
		PhantomChat.getInstance().hunterEvent(speaker, other, kind, what, line, SAY_GAP);
		return true;
	}

	/** В пати живого, с которым спорил о добыче, долго не сидит. */
	private void leaveEarly(Player hunter)
	{
		final Player leader = hunter.isInParty() ? hunter.getParty().getLeader() : null;
		if ((leader == null) || !PhantomNear.getInstance().isLive(leader) || (terms(hunter, leader) != Terms.TURN))
		{
			_early.remove(hunter.getObjectId());
			return;
		}
		final long now = System.currentTimeMillis();
		final Long since = _early.putIfAbsent(hunter.getObjectId(), now);
		if ((since == null) || ((now - since) < EARLY) || hunter.isInCombat())
		{
			return;
		}
		_early.remove(hunter.getObjectId());
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " leaves the party of " + leader.getName() + " early: the loot dispute.");
		PhantomChat.getInstance().hunterEvent(hunter, leader, "QUARREL_LEAVE", "ты согласился сходить с " + leader.getName() + " ненадолго после спора о дропе, и тебе пора. Скажи коротко, что уходишь, без новых претензий", "ладно, мне хватит на сегодня. спасибо, что по-честному", SAY_GAP, true);
		PhantomCompanionManager.getInstance().release(PhantomData.getInstance().getTemplate(hunter.getName()), true);
	}

	// ---------- Для мозгов и окна ----------

	/** В блок игрока ({@link PhantomRelations#json}): {@code quarrel} — его вина перед охотником, {@code fault} — вина охотника перед ним (он тоже охотник). */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		if (!enabled() || (hunter == null) || (player == null))
		{
			return;
		}
		json(sb, "quarrel", PhantomRelations.isHunter(hunter) ? get(hunter, player.getObjectId()) : null);
		json(sb, "fault", PhantomRelations.isHunter(player) ? get(player, hunter.getObjectId()) : null);
	}

	private static void json(StringBuilder sb, String field, Grievance g)
	{
		if ((g == null) || PhantomQuarrelModel.stale(g, now()))
		{
			return;
		}
		sb.append('"').append(field).append("\":{");
		FakePlayerBrain.field(sb, "deed", g.deed().code).append(',');
		FakePlayerBrain.field(sb, "thing", g.thing()).append(',');
		FakePlayerBrain.field(sb, "place", g.place()).append(',');
		FakePlayerBrain.field(sb, "state", g.state().name().toLowerCase(Locale.ROOT)).append(',');
		FakePlayerBrain.field(sb, "why", g.why() == null ? "" : g.why().name().toLowerCase(Locale.ROOT)).append(',');
		FakePlayerBrain.field(sb, "way", g.way() == null ? "" : g.way().name().toLowerCase(Locale.ROOT)).append(',');
		sb.append("\"ago\":").append(Math.max(0, now() - g.at())).append(",\"times\":").append(g.times()).append(",\"price\":").append(g.rest()).append("},");
	}

	/** В {@code L2HubHunters.json}: сколько у охотника открытых обид и последняя. Нет — ничего. */
	void status(StringBuilder sb, Player hunter)
	{
		if (!enabled())
		{
			return;
		}
		Grievance last = null;
		int count = 0;
		for (Grievance g : list(hunter))
		{
			if (g.open())
			{
				count++;
				last = (last == null) || (g.at() > last.at()) ? g : last;
			}
		}
		if (last != null)
		{
			sb.append(",\"quarrels\":{\"open\":").append(count).append(',');
			FakePlayerBrain.field(sb, "name", last.name()).append(',');
			FakePlayerBrain.field(sb, "deed", last.deed().code).append(',');
			FakePlayerBrain.field(sb, "thing", last.thing()).append(',');
			FakePlayerBrain.field(sb, "place", last.place()).append('}');
		}
	}

	// ---------- Слова ----------

	private String victimStory(Grievance g, String who, boolean female)
	{
		return story(PhantomQuarrelModel.victimLine(g.deed()), g, who, female, true);
	}

	private String offenderStory(Grievance g)
	{
		return story(PhantomQuarrelModel.offenderLine(g.deed()), g, "", false, false);
	}

	private static String story(String pattern, Grievance g, String who, boolean female, boolean details)
	{
		final String thing = !g.thing().isEmpty() ? g.thing() : g.deed() == Deed.LOOT ? PhantomSpeech.line("дроп") : "";
		final StringBuilder sb = new StringBuilder(PhantomSpeech.format(pattern, who, female ? "а" : "", thing).replaceAll(" {2,}", " ").replace(" ,", ","));
		if (details)
		{
			sb.append(g.place().isEmpty() ? "" : ", " + g.place()).append(", ").append(ago(now() - g.at()));
			sb.append(g.times() > 1 ? PhantomSpeech.line(", и не в первый раз") : "");
		}
		return sb.toString();
	}

	private static String ago(long seconds)
	{
		if (seconds < 3600)
		{
			return PhantomSpeech.line("только что");
		}
		if (seconds < 86400)
		{
			return PhantomSpeech.format("%s ч назад", seconds / 3600);
		}
		return PhantomSpeech.format("%s дн. назад", seconds / 86400);
	}

	/** 80000 → «80к», 1200000 → «1.2кк». */
	static String money(long value)
	{
		final boolean en = PhantomSpeech.en();
		if (value >= 1000000)
		{
			return String.format(Locale.ROOT, "%.1f", value / 1000000.0).replace(".0", "") + (en ? "kk" : "кк");
		}
		return value >= 1000 ? ((value + 999) / 1000) + (en ? "k" : "к") : String.valueOf(value);
	}

	private static boolean female(int id)
	{
		final Player player = World.getPlayer(id);
		return (player != null) && player.getAppearance().isFemale();
	}

	private static String pick(String[] lines)
	{
		return lines[Rnd.get(lines.length)];
	}

	private static String line(String[] lines)
	{
		return PhantomSpeech.line(pick(lines));
	}

	// ---------- Хранение ----------

	private static long now()
	{
		return System.currentTimeMillis() / 1000;
	}

	private static String key(Player hunter, int other)
	{
		return hunter.getObjectId() + ":" + other;
	}

	private Map<Integer, Grievance> grievances(Player hunter)
	{
		return _all.computeIfAbsent(hunter.getObjectId(), id ->
		{
			final Map<Integer, Grievance> map = PhantomQuarrelModel.decode(hunter.getVariables().getString(VARIABLE, ""));
			for (Integer offender : map.keySet())
			{
				_victims.computeIfAbsent(offender, k -> ConcurrentHashMap.newKeySet()).add(id);
			}
			return map;
		});
	}

	private Grievance get(Player hunter, int other)
	{
		final Map<Integer, Grievance> map = grievances(hunter);
		synchronized (map)
		{
			return map.get(other);
		}
	}

	private List<Grievance> list(Player hunter)
	{
		final Map<Integer, Grievance> map = grievances(hunter);
		synchronized (map)
		{
			return map.isEmpty() ? List.of() : new ArrayList<>(map.values());
		}
	}

	private void put(Player hunter, Grievance g)
	{
		final Map<Integer, Grievance> map = grievances(hunter);
		synchronized (map)
		{
			map.put(g.offender(), g);
		}
		store(hunter, map, false);
	}

	/** Заменить обиду, если она всё ещё та же: другой поток мог записать новую. */
	private boolean replace(Player hunter, Grievance old, Grievance g)
	{
		final Map<Integer, Grievance> map = grievances(hunter);
		synchronized (map)
		{
			if (!old.equals(map.get(old.offender())))
			{
				return false;
			}
			map.put(old.offender(), g);
		}
		store(hunter, map, false);
		return true;
	}

	private static void store(Player hunter, Map<Integer, Grievance> map, boolean atOnce)
	{
		synchronized (map)
		{
			hunter.getVariables().set(VARIABLE, PhantomQuarrelModel.encode(map));
		}
		ThreadPool.execute(() ->
		{
			try
			{
				if (atOnce)
				{
					hunter.getVariables().saveNow();
				}
				else
				{
					hunter.getVariables().storeMe();
				}
			}
			catch (RuntimeException e)
			{
				// В памяти запись есть, её положит следующее сохранение персонажа.
				LOGGER.log(Level.WARNING, PhantomQuarrels.class.getSimpleName() + ": " + hunter.getName() + " is not saved now: " + e.getMessage());
			}
		});
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = QUARRELS}, только на копии базы: два охотника без старых счётов. Спор о вещи, рассказы сторон, отказ от пати, лут по кругу, извинение сгоряча, посредник и возмещение аденой.
	 * Ключ и прежние обиды возвращаются, отношения этой пары — нет. Каждая строка — OK или WRONG.
	 */
	void selfTest(List<Player> world)
	{
		final String tag = getClass().getSimpleName() + ": SelfTest QUARRELS: ";
		final List<Player> free = new ArrayList<>();
		for (Player player : world)
		{
			if ((player.getLevel() >= 20) && !PhantomManager.getInstance().isSecret(player) && !player.isInParty() && !player.isInStoreMode() && list(player).isEmpty() && !_victims.containsKey(player.getObjectId()))
			{
				free.add(player);
			}
		}
		if (free.size() < 2)
		{
			LOGGER.warning(tag + "no two free hunters from level 20.");
			return;
		}

		final Player victim = free.get(0);
		final Player offender = free.get(1);
		final boolean keyWas = PhantomHuntersConfig.HUNTER_QUARRELS;
		int failed = 0;
		try
		{
			PhantomHuntersConfig.HUNTER_QUARRELS = true;
			PhantomRelations.getInstance().record(victim, offender, Kind.LOOT_FIGHT);
			about(victim, offender, Kind.LOOT_FIGHT, "Test Blade", 500000);
			final Grievance fresh = open(victim, offender);
			failed += check(tag, "the grievance has a deed, a thing and a place", (fresh != null) && (fresh.deed() == Deed.LOOT) && "Test Blade".equals(fresh.thing()) && !fresh.place().isEmpty());
			if (fresh == null)
			{
				return;
			}
			LOGGER.info(tag + victim.getName() + ": «" + victimStory(fresh, offender.getName(), offender.getAppearance().isFemale()) + "»; " + offender.getName() + ": «" + offenderStory(fresh) + "».");
			failed += check(tag, "no party right after the dispute", bars(victim, offender) && !byTurn(victim, offender) && (PhantomHunterParty.getInstance().stateRefusal(victim, offender, System.currentTimeMillis()) != null));
			failed += check(tag, "words do not work while it is fresh", approach(victim, offender, Way.WORDS, null) == Refusal.FRESH);

			// Прошла половина срока.
			final Grievance kept = get(victim, offender.getObjectId());
			put(victim, new Grievance(kept.offender(), kept.name(), kept.deed(), kept.thing(), kept.place(), now() - (PhantomHuntersConfig.HUNTER_QUARREL_HOURS * 1800L), 1, kept.state(), kept.why(), kept.way(), 0, 0, 0, kept.price()));
			failed += check(tag, "later only with loot by turn", !bars(victim, offender) && byTurn(victim, offender));

			final long price = open(victim, offender).rest();
			if (PhantomHunterOutfit.freeAdena(offender) < price)
			{
				LOGGER.info(tag + offender.getName() + " has no " + price + " adena, the payment is not checked.");
				forgive(victim, offender, open(victim, offender), Way.WORDS);
			}
			else
			{
				final long sum = victim.getAdena() + offender.getAdena();
				failed += check(tag, "paid " + price + " adena, nothing lost", (approach(victim, offender, Way.PAY, null) == null) && ((victim.getAdena() + offender.getAdena()) == sum));
				pay(victim, offender, price);
			}
			failed += check(tag, "peace: no grievance, not enemies, party allowed", (open(victim, offender) == null) && !PhantomRelations.getInstance().isEnemy(victim, offender) && !bars(victim, offender) && !byTurn(victim, offender));
		}
		finally
		{
			final Map<Integer, Grievance> map = grievances(victim);
			synchronized (map)
			{
				map.remove(offender.getObjectId());
			}
			store(victim, map, false);
			PhantomHuntersConfig.HUNTER_QUARRELS = keyWas;
			LOGGER.info(tag + "done, " + (failed == 0 ? "all OK." : failed + " WRONG."));
		}
	}

	private static int check(String tag, String what, boolean ok)
	{
		LOGGER.info(tag + what + ": " + (ok ? "OK." : "WRONG."));
		return ok ? 0 : 1;
	}

	public static PhantomQuarrels getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomQuarrels INSTANCE = new PhantomQuarrels();
	}
}
