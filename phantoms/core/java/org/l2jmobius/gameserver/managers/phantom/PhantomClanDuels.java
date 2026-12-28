// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.Duel;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.DuelManager;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.SiegeManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Cause;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Fighter;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Foe;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Look;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Pair;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Score;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanDuelModel.Seat;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Style;
import org.l2jmobius.gameserver.managers.phantom.PhantomEvents.Drive;
import org.l2jmobius.gameserver.mechanics.siege.Siege;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * Дуэль кланов у ворот города (ключ {@code HunterClanDuels}, раздел 4.239). Бой — штатная дуэль пати на пати Mobius: 5 минут, без флага, кармы, смерти и потери опыта, побеждённый
 * встаёт с одним HP, после боя всем возвращают HP, MP и CP. От официальной отличие одно: стороны не уносит на закрытую арену, они дерутся там, где стоят, — иначе смотреть было бы некому
 * ({@link PhantomCompat#fieldDuel}).
 * <ul>
 * <li>Повод — проигранная вылазка, война, обиды между людьми двух кланов, реванш или слово живого в клан-чате.</li>
 * <li>Стороны равны: пары «один против одного» по роли и уровню ({@link PhantomClanDuelModel#match}).</li>
 * <li>Живой встаёт за свой клан только сам: сказал в клан-чате, пришёл и принял окно пати. Не пришёл — дерётся тот, кого он заменил.</li>
 * <li>Зеваки сходятся, только если в игре есть живой, и не больше {@value #CROWD}.</li>
 * </ul>
 * Дуэль в мире одна. Состояние — в памяти: после перезапуска вызова нет, а счёт кланов и право на реванш лежат в переменной мира.
 */
public final class PhantomClanDuels
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClanDuels.class.getName());

	/** «меньший id_больший id» → {@link Score}. */
	private static final String VARIABLE = "L2HubClanDuel_";

	private static final long WARM_UP = 20 * 60000L;
	/** Ищут повод не чаще. */
	private static final long LOOK_GAP = 5 * 60000L;
	/** После дуэли мир отдыхает. */
	private static final long REST = 90 * 60000L;
	/** Отказали — этой паре снова предложат не раньше. */
	private static final long REFUSED = 6 * 3600000L;
	private static final long GRIEVANCE = 3600000L;
	/** Столько пар кланов сверяют на обиды за проход: считать всех со всеми дорого. */
	private static final int SAMPLE = 12;
	/** От вызова до боя. */
	private static final long NOTICE = 5 * 60000L;
	/** За столько до боя бросают дела и идут. */
	private static final long LEAVE = 100000;
	/** Столько ждут опоздавших. */
	private static final long PATIENCE = 120000;
	/** Не пришедшего живого меняют на запасного за столько до конца ожидания. */
	private static final long SUBSTITUTE = 60000;
	/** Отсчёт Mobius идёт секунд восемь; не началась за столько — отбой. */
	private static final long COUNTDOWN = 30000;
	/** Окно пати живому: столько раз и не чаще. Не принял — драться не хочет. */
	private static final int ASKS = 3;
	private static final long ASK_GAP = 25000;
	/** Собрались, а дуэль всё не заводится: столько после ожидания — и по домам. */
	private static final long GIVE_UP = 180000;
	/** Дуэль пати длится 5 минут; дольше — что-то сломалось. */
	private static final long LONGEST = 8 * 60000L;
	private static final int FIGHTER_LEVEL = 20;

	/** Стороны встают на столько от середины. */
	private static final int LINE = 350;
	private static final int STEP = 70;
	/** На месте — не дальше. */
	private static final int HERE = 900;
	/** Дальше пешки в бою не уходят. */
	private static final int LEASH = 900;
	/** Ушёл дальше — выбыл: дуэль один на один Mobius на таком расстоянии прекращает. */
	private static final int OUT = 1600;
	private static final int FAR = 2500;
	private static final int MELEE = 150;
	private static final long LOST = 25000;

	/** Зевак — не больше стольких, болельщиков у клана — не больше. */
	private static final int CROWD = 14;
	private static final int FANS = 5;
	private static final int[] RINGS = { 1050, 950, 850 };
	/** Слышно и видно живому. */
	private static final int AUDIENCE = 2500;

	private static final int BOW = 2;
	private static final int VICTORY = 3;
	private static final int APPLAUD = 11;

	/** Ровная площадка за воротами: вне мирной зоны и зоны осады, мобов рядом нет, от города есть дорога (проверено на штатной геодате High Five). */
	private record Field(String town, int from, int to, Location at)
	{
	}

	private static final Field[] FIELDS =
	{
		new Field("Глудио", 1, 45, new Location(-16388, 121252, -3152)),
		new Field("Диона", 20, 55, new Location(16844, 149041, -3344)),
		new Field("Гирана", 35, 99, new Location(76533, 146682, -3648)),
		new Field("Орена", 45, 99, new Location(77206, 56886, -2984)),
		new Field("Адена", 50, 99, new Location(146426, 32414, -2448)),
		new Field("Годдарда", 60, 99, new Location(146396, -60980, -3488)),
		new Field("Шутгарта", 60, 99, new Location(81420, -139236, -2296))
	};

	private static final String[] CALL_GRUDGE = { "%2$s, хватит в чате бегать. %1$s ждёт вас за воротами %3$s, %4$s на %4$s, через %5$s мин", "%2$s! %1$s вызывает на дуэль, стенка на стенку. за воротами %3$s, %4$s на %4$s, через %5$s мин" };
	private static final String[] CALL_WAR = { "%2$s, война войной, а давайте честно. %1$s ждёт за воротами %3$s, %4$s на %4$s, через %5$s мин" };
	private static final String[] CALL_REMATCH = { "%2$s, реванш! %1$s ждёт за воротами %3$s, %4$s на %4$s, через %5$s мин" };
	private static final String[] ACCEPT = { "%s принимает. приходите все, будет на что посмотреть", "%s будет. без баферов со стороны и без нытья потом" };
	/** Живому, когда его клану отказали. */
	private static final String NO = "они отказались. ну и сиди потом с такими";
	private static final String[] REFUSE = { "%s, не до вас. качаемся", "%s, в другой раз. дел полно" };
	private static final String[] WON = { "%1$s уделал %2$s за воротами %3$s! кто следующий?", "%2$s, учитесь. %1$s победил за воротами %3$s" };
	private static final String[] LOST_LINES = { "%s, это не конец. реванш за нами", "%s, в этот раз ваша взяла. отыграемся" };
	private static final String[] CHEER = { "давай, %s!", "%s, жми их!", "за %s! хила их ловите", "%s красавцы, так держать" };
	private static final String[] ARGUE = { "%s щас сольют, вот увидишь", "ставлю на %s", "да у %s хил спит" };
	private static final String[] ANSWER = { "ага, щас. смотри и учись", "ты вообще в пвп был?", "спорим?", "рано хоронишь" };
	private static final String[] NEUTRAL = { "вот это замес", "давно такого у ворот не было", "место занял, семечки есть", "кто кого вызвал-то?" };
	private static final String[] AFTER_WIN = { "говорил же, %s возьмут", "%s сильны, ничего не скажешь", "гг, %s. красиво" };
	private static final String[] AFTER_DRAW = { "ничья? да ну", "пять минут, и никто никого. ну вы даёте" };

	/** Сторона. */
	private static final class Side
	{
		final int clan;
		final String name;
		final Style style;
		/** Ведущий пати: всегда пешка. */
		int captain;
		/** Кого бьют всей стороной. */
		volatile int focus;
		volatile boolean gaveUp;

		Side(Clan clan)
		{
			this.clan = clan.getId();
			name = clan.getName();
			style = PhantomClanTrialModel.style(clan.getId());
		}
	}

	private static final class Bout
	{
		final Side a;
		final Side b;
		final Cause cause;
		final Field field;
		final long at;
		volatile List<Pair> pairs;
		/** Живой → кого он заменил; тот стоит рядом и вернётся, если живой не придёт. */
		final Map<Integer, Fighter> reserves = new ConcurrentHashMap<>();
		/** Зевака → за кого он (id клана, 0 — ни за кого). */
		final Map<Integer, Integer> crowd = new ConcurrentHashMap<>();
		final Map<Integer, Location> places = new ConcurrentHashMap<>();
		final Map<Integer, Long> stuck = new ConcurrentHashMap<>();
		/** Кто пошёл на место: этих потом вернуть на кач. */
		final Set<Integer> came = ConcurrentHashMap.newKeySet();
		/** Живой → {сколько раз звали в пати, когда в последний}. */
		final Map<Integer, long[]> asked = new ConcurrentHashMap<>();
		/** Кто вёл сторону: их пати — наша, даже когда сами они уже зеваки. */
		final Set<Integer> led = ConcurrentHashMap.newKeySet();
		/** Живые, принявшие пати. */
		final Set<Integer> joined = ConcurrentHashMap.newKeySet();
		/** Собирались, а на билет уже не хватает: сказать об этом в журнале один раз. */
		final Set<Integer> poor = ConcurrentHashMap.newKeySet();
		boolean gathered;
		volatile long launched;
		volatile boolean seen;
		volatile Side winner;
		volatile long watchedAt;
		long nextTalk;

		Bout(Side a, Side b, Cause cause, Field field, List<Pair> pairs, long at)
		{
			this.a = a;
			this.b = b;
			this.cause = cause;
			this.field = field;
			this.pairs = pairs;
			this.at = at;
		}

		List<Fighter> of(Side side)
		{
			return pairs.stream().map(pair -> side == a ? pair.a() : pair.b()).toList();
		}

		Side sideOf(int id)
		{
			for (Pair pair : pairs)
			{
				if (pair.a().id() == id)
				{
					return a;
				}
				if (pair.b().id() == id)
				{
					return b;
				}
			}
			return null;
		}

		Side other(Side side)
		{
			return side == a ? b : a;
		}
	}

	private record Grievance(int challenger, int other, long at)
	{
	}

	/** Где и кто против кого. */
	private record Plan(Field field, List<Pair> pairs)
	{
	}

	private volatile Bout _bout;
	private final Map<Long, Grievance> _grievances = new ConcurrentHashMap<>();
	private final Map<Long, Long> _refused = new ConcurrentHashMap<>();
	/** Кому пора назад на кач. */
	private final Set<Integer> _home = ConcurrentHashMap.newKeySet();
	private long _start;
	private long _nextLook;
	private volatile boolean _test;

	private PhantomClanDuels()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_DUELS && PhantomCompat.fieldDuels();
	}

	// ---------- Для остальных механик ----------

	/** Дерётся за клан или ждёт дуэли: в рейд, пати и махач не звать. Зеваку — можно, он уйдёт. */
	boolean fights(Player player)
	{
		final Bout bout = _bout;
		return (bout != null) && ((bout.sideOf(player.getObjectId()) != null) || reserve(bout, player.getObjectId()));
	}

	/** Занят дуэлью кланов, хотя бы как зевака: на свою дуэль один на один не зовёт и не идёт. */
	boolean holds(Player player)
	{
		return fights(player) || watches(player);
	}

	/** Зевака. */
	boolean watches(Player player)
	{
		final Bout bout = _bout;
		return (bout != null) && bout.crowd.containsKey(player.getObjectId());
	}

	private static boolean reserve(Bout bout, int id)
	{
		return !bout.reserves.isEmpty() && bout.reserves.values().stream().anyMatch(fighter -> fighter.id() == id);
	}

	/** Врезка в {@code DuelManager}: дуэль без арены заводит только модуль, а не пакет клиента. */
	public boolean starts(Player first, Player second)
	{
		final Bout bout = _bout;
		return (bout != null) && (bout.launched != 0) && !bout.seen && (first.getObjectId() == bout.a.captain) && (second.getObjectId() == bout.b.captain) && whole(bout, bout.a, first.getParty()) && whole(bout, bout.b, second.getParty());
	}

	/** В пати — все свои и ни одного лишнего. */
	private static boolean whole(Bout bout, Side side, Party party)
	{
		if (party == null)
		{
			return false;
		}
		final Set<Integer> ids = new HashSet<>();
		party.getMembers().forEach(member -> ids.add(member.getObjectId()));
		return ids.equals(ids(bout.of(side)));
	}

	private static Set<Integer> ids(Collection<Fighter> fighters)
	{
		final Set<Integer> ids = new HashSet<>();
		fighters.forEach(fighter -> ids.add(fighter.id()));
		return ids;
	}

	/** Вылазка клана не удалась ({@link PhantomSorties}): есть за что вызвать. */
	void grievance(int clan, int enemy, long now)
	{
		if (enabled())
		{
			_grievances.put(key(clan, enemy), new Grievance(clan, enemy, now));
		}
	}

	// ---------- Ход ----------

	/** Раз в 10 с из {@link PhantomHunterClans#control}. */
	synchronized void control(List<Player> hunters, long now)
	{
		final Bout bout = _bout;
		if (bout != null)
		{
			step(bout, hunters, now);
			return;
		}
		if (!enabled())
		{
			_start = 0;
			_grievances.clear();
			return;
		}
		if (_start == 0)
		{
			_start = now;
			_nextLook = now + WARM_UP;
		}
		if ((now < _nextLook) || !PhantomHuntersConfig.HUNTERS_SELF_TEST.isEmpty())
		{
			return;
		}
		_nextLook = now + LOOK_GAP;
		_grievances.values().removeIf(grievance -> (now - grievance.at()) > GRIEVANCE);
		_refused.values().removeIf(until -> now >= until);
		propose(now);
	}

	/** Повод есть у кого-то из кланов: вызывают самые злые. */
	private void propose(long now)
	{
		final List<Clan> clans = new ArrayList<>();
		for (Clan clan : ClanTable.getInstance().getClans())
		{
			if (PhantomHunterClans.isHunterClan(clan) && (clan.getId() != PhantomHunterClans.getInstance().testClanId()) && able(clan, now))
			{
				clans.add(clan);
			}
		}
		Collections.shuffle(clans);
		for (Grievance grievance : List.copyOf(_grievances.values()))
		{
			if (propose(clans, grievance.challenger(), grievance.other(), Cause.SORTIE, now))
			{
				_grievances.remove(key(grievance.challenger(), grievance.other()));
				return;
			}
		}
		for (Clan first : clans)
		{
			for (Clan second : clans)
			{
				if ((first != second) && PhantomClanDuelModel.rematch(score(first.getId(), second.getId()), first.getId(), now) && propose(clans, first.getId(), second.getId(), Cause.REMATCH, now))
				{
					return;
				}
			}
		}
		int looked = 0;
		for (int i = 0; i < clans.size(); i++)
		{
			for (int j = i + 1; j < clans.size(); j++)
			{
				final Clan first = clans.get(i);
				final Clan second = clans.get(j);
				if (PhantomClanWars.getInstance().warStart(first.getId(), second.getId()) != 0)
				{
					if (propose(clans, first.getId(), second.getId(), Cause.WAR, now))
					{
						return;
					}
				}
				else if (looked++ < SAMPLE)
				{
					final double ab = PhantomClanWars.grudges(first.getOnlineMembers(0), second.getOnlineMembers(0));
					final double ba = PhantomClanWars.grudges(second.getOnlineMembers(0), first.getOnlineMembers(0));
					final Clan angry = ab >= ba ? first : second;
					final Clan other = angry == first ? second : first;
					if (((ab + ba) >= PhantomClanDuelModel.patience(PhantomClanWars.patience(angry, other))) && propose(clans, angry.getId(), other.getId(), Cause.GRUDGE, now))
					{
						return;
					}
				}
			}
		}
	}

	/** Клану не до дуэлей: расходится, на осаде или она вот-вот, ушёл вылазкой. */
	private static boolean able(Clan clan, long now)
	{
		return !PhantomClanFate.closing(clan) && !PhantomSiege.soon(clan, now) && !PhantomSorties.getInstance().out(clan);
	}

	/** @return вызов брошен, приняли его или нет: за проход кричат один раз */
	private boolean propose(List<Clan> clans, int challenger, int other, Cause cause, long now)
	{
		final Clan first = clans.stream().filter(clan -> clan.getId() == challenger).findFirst().orElse(null);
		final Clan second = clans.stream().filter(clan -> clan.getId() == other).findFirst().orElse(null);
		if ((first == null) || (second == null) || PhantomClanPower.allied(first, second) || _refused.containsKey(key(challenger, other)) || (now < PhantomClanDuelModel.next(score(challenger, other), challenger)))
		{
			return false;
		}
		final Plan plan = plan(free(first, now), free(second, now), null);
		if (plan == null)
		{
			return false;
		}
		final String no = call(first, second, cause, plan, null, now);
		return (no == null) || no.equals(NO);
	}

	/** Свободные пешки клана. */
	private static List<Player> free(Clan clan, long now)
	{
		final List<Player> free = new ArrayList<>();
		for (Player member : clan.getOnlineMembers(0))
		{
			if (PhantomRelations.isHunter(member) && !PhantomCompanionManager.living(member) && (member.getLevel() >= FIGHTER_LEVEL) && (member.getInstanceId() == 0) && PhantomHunterManager.getInstance().festive(member, now))
			{
				free.add(member);
			}
		}
		return free;
	}

	/** Бойцы из этих пешек; {@code field} — только те, кому хватит доехать туда и вернуться (раздел 4.244), {@code null} — все. */
	private static List<Fighter> fighters(List<Player> players, Field field)
	{
		final List<Fighter> fighters = new ArrayList<>();
		for (Player player : players)
		{
			if ((field == null) || PhantomFares.bothWays(player, field.at()))
			{
				fighters.add(fighter(player, false));
			}
		}
		return fighters;
	}

	/**
	 * Место и составы — вместе: до одних ворот билет по карману одним, до других — другим.
	 * @param living живой, который зовёт сам: без него составов нет
	 * @return {@code null} — ни у каких ворот равных сторон не собрать
	 */
	private static Plan plan(List<Player> ours, List<Player> theirs, Player living)
	{
		final List<Field> fields = new ArrayList<>(List.of(FIELDS));
		Collections.shuffle(fields);
		for (Field field : fields)
		{
			final List<Pair> pairs = pairs(ours, theirs, living, field);
			if (!pairs.isEmpty() && ((living == null) || has(pairs, living)) && suits(field, pairs))
			{
				return new Plan(field, pairs);
			}
		}
		return null;
	}

	private static List<Pair> pairs(List<Player> ours, List<Player> theirs, Player living, Field field)
	{
		final List<Fighter> first = fighters(ours, field);
		if (living != null)
		{
			first.add(fighter(living, true));
		}
		return PhantomClanDuelModel.match(first, fighters(theirs, field));
	}

	private static boolean has(List<Pair> pairs, Player living)
	{
		return pairs.stream().anyMatch(pair -> pair.a().id() == living.getObjectId());
	}

	private static Fighter fighter(Player player, boolean first)
	{
		return new Fighter(player.getObjectId(), PhantomPartyRoster.kindOf(player), player.getLevel(), first);
	}

	/**
	 * Вызов брошен: второй клан решает, оба кричат.
	 * @param living живой, который позвал; {@code null} — решил сам клан
	 * @return {@code null} — вызов принят; иначе почему нет, строкой для живого
	 */
	private String call(Clan first, Clan second, Cause cause, Plan plan, Player living, long now)
	{
		final Field field = plan.field();
		final List<Pair> pairs = plan.pairs();
		final Bout bout = new Bout(new Side(first), new Side(second), cause, field, pairs, now + (_test ? 20000 : NOTICE));
		final Player captain = captain(bout, bout.a);
		final Player rival = captain(bout, bout.b);
		if ((captain == null) || (rival == null))
		{
			return "некому вести, наши все заняты";
		}
		final String text = lines(cause)[Rnd.get(lines(cause).length)];
		PhantomChat.getInstance().hunterShout(captain, PhantomSpeech.format(text, first.getName(), second.getName(), PhantomSpeech.line(field.town()), pairs.size(), NOTICE / 60000));
		final int chance = PhantomClanDuelModel.accepts(PhantomClanTemper.enabled() ? bout.b.style : null, cause);
		final boolean yes = _test || (Rnd.get(100) < chance);
		LOGGER.info(getClass().getSimpleName() + ": " + first.getName() + " challenges " + second.getName() + " (" + cause + (living == null ? "" : ", called by " + living.getName()) + ") " + pairs.size() + " on " + pairs.size() + " outside " + field.town() + " — " + (yes ? "accepted" : "refused") + " (chance " + chance + "%).");
		if (!yes)
		{
			_refused.put(key(first.getId(), second.getId()), now + REFUSED);
			PhantomChat.getInstance().hunterShout(rival, PhantomSpeech.format(REFUSE[Rnd.get(REFUSE.length)], first.getName()));
			return NO;
		}
		_bout = bout;
		ThreadPool.schedule(() -> PhantomChat.getInstance().hunterShout(rival, PhantomSpeech.format(ACCEPT[Rnd.get(ACCEPT.length)], second.getName())), 4000);
		PhantomNews.post("clan_war", PhantomSpeech.format("Клан «%s» вызвал клан «%s» на дуэль: %s на %s, за воротами %s", first.getName(), second.getName(), pairs.size(), pairs.size(), PhantomSpeech.line(field.town())), captain.getName(), captain);
		for (Side side : List.of(bout.a, bout.b))
		{
			final Clan clan = ClanTable.getInstance().getClan(side.clan);
			final Player voice = World.getPlayer(side.captain);
			say(clan, voice, "у твоего клана дуэль с кланом «" + bout.other(side).name + "» через " + (NOTICE / 60000) + " минут, за воротами: место — " + field.town() + ". Позови своих и скажи, что можно встать за клан, написав сюда «я в деле»", PhantomSpeech.format("у нас дуэль с %s за воротами %s через %s мин. кто хочет встать за клан — пишите «я в деле»", bout.other(side).name, PhantomSpeech.line(field.town()), NOTICE / 60000));
		}
		return null;
	}

	private static String[] lines(Cause cause)
	{
		return switch (cause)
		{
			case REMATCH -> CALL_REMATCH;
			case WAR, SORTIE -> CALL_WAR;
			default -> CALL_GRUDGE;
		};
	}

	/** Место бойцам по уровню, и осады там сейчас нет. */
	private static boolean suits(Field field, List<Pair> pairs)
	{
		final int level = (int) pairs.stream().mapToInt(pair -> pair.a().level()).average().orElse(0);
		return (level >= field.from()) && (level <= field.to()) && quiet(field);
	}

	/** Осада замка рядом с городом места не оставит. */
	private static boolean quiet(Field field)
	{
		final Siege siege = SiegeManager.getInstance().getSiege(field.at().getX(), field.at().getY(), field.at().getZ());
		return (siege == null) || !siege.isInProgress();
	}

	/** Ведёт глава, если он среди бойцов, иначе старший боец, а нет бойцов — старший. Только пешка. */
	private static Player captain(Bout bout, Side side)
	{
		// Живой уже принял пати от прежнего ведущего: сменить его — развалить пати.
		final Player current = World.getPlayer(side.captain);
		if ((current != null) && current.isInParty() && (bout.sideOf(side.captain) == side))
		{
			return current;
		}
		Player best = null;
		int rank = Integer.MAX_VALUE;
		for (Fighter fighter : bout.of(side))
		{
			final Player player = World.getPlayer(fighter.id());
			if ((player == null) || PhantomCompanionManager.living(player))
			{
				continue;
			}
			final int one = (player.isClanLeader() ? 0 : fighter.seat().fights() ? 1000 : 2000) - player.getLevel();
			if (one < rank)
			{
				rank = one;
				best = player;
			}
		}
		side.captain = best == null ? 0 : best.getObjectId();
		if (best != null)
		{
			bout.led.add(best.getObjectId());
		}
		return best;
	}

	/**
	 * Пати стороны ведёт её нынешний ведущий. Прежний выбыл — новый входит в ту же пати и становится во главе, поэтому живой, который уже принял окно, остаётся в строю.
	 */
	private static void mend(Bout bout, Side side)
	{
		final Player captain = captain(bout, side);
		if (captain == null)
		{
			return;
		}
		final Set<Integer> ids = ids(bout.of(side));
		if (!captain.isInParty())
		{
			for (int id : ids)
			{
				final Player member = World.getPlayer(id);
				final Party party = member == null ? null : member.getParty();
				if ((party != null) && PhantomCompanionManager.living(member) && ours(bout, ids, party) && PhantomCompat.acceptPartyJoin(party.getLeader(), captain, PartyDistributionType.FINDERS_KEEPERS))
				{
					party.setLeader(captain);
					LOGGER.info(PhantomClanDuels.class.getSimpleName() + ": " + captain.getName() + " leads the party of " + side.name + " now.");
					break;
				}
			}
		}
		final Party party = captain.getParty();
		if (party == null)
		{
			return;
		}
		for (Player member : List.copyOf(party.getMembers()))
		{
			if (PhantomCompanionManager.living(member))
			{
				bout.joined.add(member.getObjectId());
			}
			else if (!ids.contains(member.getObjectId()))
			{
				member.leaveParty();
			}
		}
	}

	/** Пати собрал ведущий этой стороны, и чужих в ней нет. */
	private static boolean ours(Bout bout, Set<Integer> ids, Party party)
	{
		boolean gathered = false;
		for (Player member : party.getMembers())
		{
			final int id = member.getObjectId();
			if (!ids.contains(id) && !bout.led.contains(id))
			{
				return false;
			}
			gathered |= bout.led.contains(id) || bout.joined.contains(id);
		}
		return gathered;
	}

	private void step(Bout bout, List<Player> hunters, long now)
	{
		if ((bout.launched != 0) && !bout.seen && !fighting(bout) && ((now - bout.launched) > COUNTDOWN))
		{
			// Отсчёт сорвался: кто-то вышел. Составы проверят заново.
			LOGGER.info(getClass().getSimpleName() + ": Mobius did not start it, once more.");
			bout.launched = 0;
		}
		if (bout.launched != 0)
		{
			if (over(bout, now))
			{
				finish(bout, now);
			}
			else
			{
				talk(bout, now);
			}
			return;
		}
		final Clan first = ClanTable.getInstance().getClan(bout.a.clan);
		final Clan second = ClanTable.getInstance().getClan(bout.b.clan);
		if (!enabled() || (first == null) || (second == null) || PhantomSiege.soon(first, now) || PhantomSiege.soon(second, now))
		{
			cancel(bout, "switched off, a siege or a clan is gone");
			return;
		}
		final long left = bout.at - now;
		if (!bout.gathered && (left <= LEAVE))
		{
			bout.gathered = true;
			crowd(bout, hunters, now);
		}
		if (left < -(PATIENCE + GIVE_UP))
		{
			cancel(bout, "it never started");
			return;
		}
		mend(bout, bout.a);
		mend(bout, bout.b);
		invite(bout, now);
		if (left <= (SUBSTITUTE - PATIENCE))
		{
			substitute(bout);
		}
		final int ready = PhantomClanDuelModel.trim(bout.pairs, id -> ready(bout, id)).size();
		final Act act = PhantomClanDuelModel.act(new Look(bout.pairs.size(), ready, false, false, left), PATIENCE);
		if (act == Act.OFF)
		{
			cancel(bout, "only " + ready + " pairs came");
			return;
		}
		if (act == Act.TRIM)
		{
			final List<Pair> here = PhantomClanDuelModel.keep(bout.pairs, id -> ready(bout, id));
			if (!PhantomClanDuelModel.playable(here))
			{
				cancel(bout, "those who came are no match");
				return;
			}
			LOGGER.info(getClass().getSimpleName() + ": " + (bout.pairs.size() - here.size()) + " pairs step aside, " + here.size() + " on " + here.size() + " now.");
			final List<Pair> before = bout.pairs;
			aside(bout, before, here);
			bout.pairs = here;
			parting(bout, before);
			mend(bout, bout.a);
			mend(bout, bout.b);
		}
		if ((act == Act.START) || (act == Act.TRIM))
		{
			launch(bout, now);
			return;
		}
		talk(bout, now);
	}

	// ---------- Живой ----------

	/**
	 * Живой пишет в клан-чат ({@link PhantomChat#onClanChat}): встаёт за клан, передумал или зовёт клан на вызов.
	 * @return ответ уже есть
	 */
	synchronized boolean onClanChat(Player speaker, Clan clan, String text)
	{
		if (!enabled() || (text == null))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final Bout bout = _bout;
		final Side side = bout == null ? null : bout.a.clan == clan.getId() ? bout.a : bout.b.clan == clan.getId() ? bout.b : null;
		if ((side != null) && (bout.launched == 0))
		{
			final Side own = bout.sideOf(speaker.getObjectId());
			if ((own != null) && PhantomClanDuelModel.isLeave(text))
			{
				stepAside(bout, speaker.getObjectId());
				tell(clan, side, speaker, PhantomSpeech.line("ок, тогда без тебя. приходи хоть посмотреть"));
				return true;
			}
			if (PhantomClanDuelModel.isJoin(text))
			{
				tell(clan, side, speaker, own != null ? PhantomSpeech.format("ты уже в составе. ждём за воротами %s", PhantomSpeech.line(bout.field.town())) : join(bout, side, speaker));
				return true;
			}
		}
		if (!PhantomClanDuelModel.isCall(text))
		{
			return false;
		}
		final Clan other = named(text, clan);
		if (other == null)
		{
			return false;
		}
		final Player voice = voice(clan);
		if (voice == null)
		{
			return false;
		}
		final String no = challenge(speaker, clan, other, now);
		if (no != null)
		{
			PhantomChat.getInstance().reply(voice, speaker, "clan", PhantomSpeech.line(no));
		}
		return true;
	}

	private static Clan named(String text, Clan own)
	{
		final Map<String, Clan> clans = new java.util.HashMap<>();
		for (Clan clan : ClanTable.getInstance().getClans())
		{
			if ((clan != own) && PhantomHunterClans.isHunterClan(clan))
			{
				clans.put(clan.getName(), clan);
			}
		}
		final String name = PhantomClanDuelModel.named(text, clans.keySet());
		return name == null ? null : clans.get(name);
	}

	/** Живой зовёт свой клан на вызов: сам он в составе первым. @return почему нет */
	private String challenge(Player living, Clan clan, Clan other, long now)
	{
		if (_bout != null)
		{
			return "сейчас уже одна дуэль назначена, давай после неё";
		}
		if (PhantomClanPower.allied(clan, other))
		{
			return "они же наши союзники, куда";
		}
		if (_refused.containsKey(key(clan.getId(), other.getId())))
		{
			return "мы их недавно звали, они струсили. пусть остынут";
		}
		if (now < PhantomClanDuelModel.next(score(clan.getId(), other.getId()), clan.getId()))
		{
			return "мы с ними недавно дрались, рано ещё";
		}
		if (!able(clan, now) || !able(other, now))
		{
			return "не до того сейчас: осада или вылазка";
		}
		if (living.isInParty())
		{
			return "выйди сначала из пати, на дуэль идут своим составом";
		}
		final List<Player> ours = free(clan, now);
		final List<Player> theirs = free(other, now);
		final List<Pair> pairs = pairs(ours, theirs, living, null);
		if (pairs.isEmpty())
		{
			return "равных составов не набрать: или наши заняты, или их нет в игре";
		}
		if (!has(pairs, living))
		{
			return "тебе там пары по уровню нет, а без тебя смысла звать нет";
		}
		final Plan plan = plan(ours, theirs, living);
		if (plan == null)
		{
			return List.of(FIELDS).stream().noneMatch(field -> suits(field, pairs)) ? "за воротами сейчас не протолкнуться, давай позже" : "народу на гейткипера не хватает, ни до каких ворот не доехать. давай, как подзаработаем";
		}
		final Cause cause = PhantomClanDuelModel.rematch(score(clan.getId(), other.getId()), clan.getId(), now) ? Cause.REMATCH : Cause.CALLED;
		return call(clan, other, cause, plan, living, now);
	}

	/** Живой встаёт за клан: на место пешки, против того же соперника. @return ответ ему */
	private static String join(Bout bout, Side side, Player living)
	{
		if (living.isInParty())
		{
			return PhantomSpeech.line("выйди сначала из пати, на дуэль идут своим составом");
		}
		final Fighter fighter = fighter(living, true);
		final int seat = PhantomClanDuelModel.seat(bout.pairs, fighter, side == bout.a);
		if (seat < 0)
		{
			return PhantomSpeech.line("ровни тебе там нет, стороны должны быть равные. приходи болеть");
		}
		final Pair old = bout.pairs.get(seat);
		final Fighter out = side == bout.a ? old.a() : old.b();
		final List<Pair> pairs = new ArrayList<>(bout.pairs);
		pairs.set(seat, side == bout.a ? new Pair(fighter, old.b()) : new Pair(old.a(), fighter));
		if (pairs.stream().map(pair -> side == bout.a ? pair.a() : pair.b()).allMatch(Fighter::first))
		{
			return PhantomSpeech.line("вести-то кому? один из наших останется, приходи болеть");
		}
		bout.reserves.put(fighter.id(), out);
		bout.pairs = List.copyOf(pairs);
		captain(bout, side);
		bout.places.clear();
		LOGGER.info(PhantomClanDuels.class.getSimpleName() + ": " + living.getName() + " stands for clan " + side.name + " instead of a hunter.");
		return PhantomSpeech.format("красава. за воротами %s, у места примешь пати", PhantomSpeech.line(bout.field.town()));
	}

	/** Живой передумал или не пришёл: на его месте снова тот, кого он заменил; заменять было некого — его пара садится. */
	private static void stepAside(Bout bout, int living)
	{
		final Side side = bout.sideOf(living);
		final Fighter back = bout.reserves.remove(living);
		final List<Pair> pairs = new ArrayList<>();
		for (Pair pair : bout.pairs)
		{
			final boolean own = (pair.a().id() == living) || (pair.b().id() == living);
			if (!own)
			{
				pairs.add(pair);
			}
			else if (back != null)
			{
				pairs.add(side == bout.a ? new Pair(back, pair.b()) : new Pair(pair.a(), back));
			}
		}
		aside(bout, bout.pairs, pairs);
		bout.pairs = List.copyOf(pairs);
		captain(bout, side);
	}

	/** Кто уже пришёл, а драться не выпало, остаётся смотреть. */
	private static void aside(Bout bout, List<Pair> before, List<Pair> after)
	{
		for (Pair pair : before)
		{
			if (!after.contains(pair))
			{
				for (Fighter fighter : List.of(pair.a(), pair.b()))
				{
					if (bout.came.contains(fighter.id()) && after.stream().noneMatch(kept -> (kept.a().id() == fighter.id()) || (kept.b().id() == fighter.id())))
					{
						bout.crowd.put(fighter.id(), fighter == pair.a() ? bout.a.clan : bout.b.clan);
					}
				}
			}
		}
		bout.places.clear();
	}

	private static void substitute(Bout bout)
	{
		for (int living : List.copyOf(bout.reserves.keySet()))
		{
			final Side side = bout.sideOf(living);
			if ((side != null) && !ready(bout, living))
			{
				LOGGER.info(PhantomClanDuels.class.getSimpleName() + ": the player did not come, the hunter is back in the line.");
				final Player back = World.getPlayer(bout.reserves.get(living).id());
				stepAside(bout, living);
				mend(bout, side);
				tell(bout, side, living, PhantomSpeech.format("не дождались тебя, дерётся %s. приходи болеть", back == null ? side.name : back.getName()));
			}
		}
	}

	/** После {@link PhantomClanDuelModel#keep}: пересаженному живому — новая замена, оставшемуся без места — слово, почему. */
	private static void parting(Bout bout, List<Pair> before)
	{
		for (Pair pair : before)
		{
			for (Fighter fighter : List.of(pair.a(), pair.b()))
			{
				if (!fighter.first() || bout.pairs.contains(pair))
				{
					continue;
				}
				final Side side = fighter == pair.a() ? bout.a : bout.b;
				final Fighter old = bout.reserves.remove(fighter.id());
				if (bout.sideOf(fighter.id()) == null)
				{
					tell(bout, side, fighter.id(), PhantomSpeech.line(bout.joined.contains(fighter.id()) ? "твой соперник не пришёл, а другой ровни нет. сорри, болей за нас" : "не дождались тебя, твоя пара села. приходи болеть"));
					continue;
				}
				// На чьё место сел: тот его и подменит, если что.
				final Fighter foe = bout.pairs.stream().filter(one -> (side == bout.a ? one.a() : one.b()).id() == fighter.id()).map(one -> side == bout.a ? one.b() : one.a()).findFirst().orElseThrow();
				before.stream().filter(one -> (side == bout.a ? one.b() : one.a()).id() == foe.id()).map(one -> side == bout.a ? one.a() : one.b()).findFirst().ifPresent(out -> bout.reserves.put(fighter.id(), out));
				if ((old != null) && bout.came.contains(old.id()))
				{
					bout.crowd.put(old.id(), side.clan);
				}
				tell(bout, side, fighter.id(), PhantomSpeech.line("твой соперник не пришёл, встанешь против другого"));
			}
		}
	}

	private static void tell(Bout bout, Side side, int living, String text)
	{
		final Player player = World.getPlayer(living);
		final Clan clan = ClanTable.getInstance().getClan(side.clan);
		if ((player != null) && (clan != null))
		{
			tell(clan, side, player, text);
		}
	}

	/** Живые у места получают окно пати от своего ведущего; приняв его, они согласились драться. */
	private static void invite(Bout bout, long now)
	{
		for (Side side : List.of(bout.a, bout.b))
		{
			final Player captain = World.getPlayer(side.captain);
			for (Fighter fighter : bout.of(side))
			{
				final Player player = World.getPlayer(fighter.id());
				if ((player != null) && (captain != null) && PhantomCompanionManager.living(player) && !player.isInParty() && !player.isDead() && near(bout, player) && near(bout, captain))
				{
					final long[] asked = bout.asked.computeIfAbsent(fighter.id(), id -> new long[2]);
					if ((asked[0] < ASKS) && (now >= asked[1]) && PhantomCompat.askJoinParty(captain, player))
					{
						PhantomSaid.invited(captain, player);
						asked[0]++;
						asked[1] = now + ASK_GAP;
					}
				}
			}
		}
	}

	private static boolean near(Bout bout, Player player)
	{
		return (player.getInstanceId() == 0) && (player.calculateDistance2D(bout.field.at()) <= HERE);
	}

	/** Стоит на месте и по правилам Mobius может на дуэль; живой — ещё и принял пати. */
	private static boolean ready(Bout bout, int id)
	{
		final Player player = World.getPlayer(id);
		final Side side = bout.sideOf(id);
		if ((player == null) || (side == null) || !player.isOnline() || engaged(player, System.currentTimeMillis()) || !near(bout, player) || (player.getPvpFlag() != 0) || !player.canDuel())
		{
			return false;
		}
		return together(side, player) && (player.isInParty() || !PhantomCompanionManager.living(player));
	}

	/** Пешка обещала живому встречу или меняется с ним: это важнее дуэли, её пара сядет. */
	private static boolean engaged(Player player, long now)
	{
		return !PhantomCompanionManager.living(player) && (PhantomMeetings.goes(player.getName(), now) || PhantomTrade.getInstance().holds(player));
	}

	/** Не в пати или уже в пати своей стороны. */
	private static boolean together(Side side, Player player)
	{
		final Player captain = World.getPlayer(side.captain);
		return !player.isInParty() || ((captain != null) && (player.getParty() == captain.getParty()));
	}

	// ---------- Бой ----------

	/** Две пати и штатная дуэль. Не сложилось — следующий проход попробует снова, пока не выйдет терпение. */
	private void launch(Bout bout, long now)
	{
		for (Side side : List.of(bout.a, bout.b))
		{
			final Player captain = World.getPlayer(side.captain);
			if ((captain == null) || (bout.sideOf(side.captain) != side))
			{
				if (captain(bout, side) == null)
				{
					cancel(bout, "nobody to lead");
				}
				return;
			}
			final Set<Integer> ids = ids(bout.of(side));
			if (captain.isInParty())
			{
				// Живой принял окно, а его пара села: лишних в пати дуэли нет.
				for (Player member : List.copyOf(captain.getParty().getMembers()))
				{
					if (!ids.contains(member.getObjectId()))
					{
						member.leaveParty();
					}
				}
			}
			for (int id : ids)
			{
				final Player member = World.getPlayer(id);
				if ((member != null) && (member != captain) && !member.isInParty())
				{
					PhantomCompat.acceptPartyJoin(captain, member, PartyDistributionType.FINDERS_KEEPERS);
				}
			}
			if (!whole(bout, side, captain.getParty()))
			{
				LOGGER.info(getClass().getSimpleName() + ": the party of " + side.name + " is not complete yet.");
				return;
			}
		}
		bout.launched = now;
		LOGGER.info(getClass().getSimpleName() + ": " + bout.a.name + " and " + bout.b.name + " start, " + names(bout, bout.a) + " against " + names(bout, bout.b) + ", crowd " + bout.crowd.size() + ".");
		PhantomCompat.fieldDuel(World.getPlayer(bout.a.captain), World.getPlayer(bout.b.captain));
	}

	private static String names(Bout bout, Side side)
	{
		final List<String> names = new ArrayList<>();
		for (Fighter fighter : bout.of(side))
		{
			final Player player = World.getPlayer(fighter.id());
			names.add((player == null ? "?" : player.getName()) + " " + fighter.kind() + " " + fighter.level());
		}
		return String.join(", ", names);
	}

	/** Раз в секунду, с тика любого бойца: исход Mobius держит несколько секунд, а живой мог уйти с поля. */
	private void watch(Bout bout, long now)
	{
		if ((now - bout.watchedAt) < 1000)
		{
			return;
		}
		bout.watchedAt = now;
		for (Side side : List.of(bout.a, bout.b))
		{
			int alive = 0;
			boolean living = false;
			for (Fighter fighter : bout.of(side))
			{
				final Player player = World.getPlayer(fighter.id());
				if ((player == null) || !player.isInDuel())
				{
					continue;
				}
				bout.seen = true;
				final int state = player.getDuelState();
				if (state == Duel.DUELSTATE_WINNER)
				{
					bout.winner = side;
				}
				if ((state == Duel.DUELSTATE_INTERRUPTED) || ((state == Duel.DUELSTATE_DUELLING) && ((player.calculateDistance2D(bout.field.at()) > OUT) || player.isInsideZone(ZoneId.PEACE))))
				{
					// Ушёл с поля или ударил NPC: выбыл, как побеждённый (посторонних игроков патч 0741 ударить не даёт).
					LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is out of the field.");
					DuelManager.getInstance().onPlayerDefeat(player);
				}
				else if (state == Duel.DUELSTATE_DUELLING)
				{
					alive++;
					living |= PhantomCompanionManager.living(player);
				}
			}
			if ((alive > 0) && (bout.winner == null) && !side.gaveUp)
			{
				final Player captain = World.getPlayer(side.captain);
				final int foes = standing(bout, bout.other(side)).size();
				if ((captain != null) && (captain.getDuelState() == Duel.DUELSTATE_DUELLING) && PhantomClanDuelModel.surrenders(side.style, alive, foes, living) && ((captain.getCurrentHp() * 2) < captain.getMaxHp()))
				{
					side.gaveUp = true;
					PhantomChat.getInstance().hunterSay(captain, "всё, хватит. ваша взяла", "DUEL");
					DuelManager.getInstance().doSurrender(captain);
				}
			}
		}
	}

	private static List<Player> standing(Bout bout, Side side)
	{
		final List<Player> standing = new ArrayList<>();
		for (Fighter fighter : bout.of(side))
		{
			final Player player = World.getPlayer(fighter.id());
			if ((player != null) && player.isInDuel() && (player.getDuelState() == Duel.DUELSTATE_DUELLING))
			{
				standing.add(player);
			}
		}
		return standing;
	}

	private void fight(Bout bout, Side side, Player player, PhantomTemplate template, long now)
	{
		if ((player.getDuelState() != Duel.DUELSTATE_DUELLING) || player.isCastingNow())
		{
			return;
		}
		if (player.isSitting())
		{
			player.standUp();
			return;
		}
		if (player.calculateDistance2D(bout.field.at()) > LEASH)
		{
			player.getAI().setIntentionMoveTo(bout.field.at());
			return;
		}
		if ((template != null) && (template.getRole() == PhantomTemplate.Role.HEALER) && PhantomSupport.duelAct(player, now))
		{
			return;
		}
		final List<Foe> foes = new ArrayList<>();
		Player close = null;
		for (Player foe : standing(bout, bout.other(side)))
		{
			final double distance = player.calculateDistance2D(foe);
			foes.add(new Foe(foe.getObjectId(), Seat.of(PhantomPartyRoster.kindOf(foe)), distance, (foe.getCurrentHp() * 100) / Math.max(1, foe.getMaxHp()), side.focus == foe.getObjectId()));
			if ((distance <= MELEE) && ((close == null) || (distance < player.calculateDistance2D(close))))
			{
				close = foe;
			}
		}
		if ((close != null) && PhantomTactics.kiteFrom(player, close, now))
		{
			return;
		}
		final int target = PhantomClanDuelModel.target(foes);
		final Player foe = target == 0 ? null : World.getPlayer(target);
		if (foe != null)
		{
			side.focus = target;
			PhantomCompanionManager.fight(player, foe);
		}
	}

	private boolean over(Bout bout, long now)
	{
		final boolean fighting = fighting(bout);
		if (fighting && ((now - bout.launched) > LONGEST))
		{
			final Player captain = World.getPlayer(bout.a.captain);
			if (captain != null)
			{
				DuelManager.getInstance().doSurrender(captain);
			}
			bout.winner = null;
			return (now - bout.launched) > (LONGEST + 60000);
		}
		return !fighting && bout.seen;
	}

	private static boolean fighting(Bout bout)
	{
		for (Pair pair : bout.pairs)
		{
			for (Fighter fighter : List.of(pair.a(), pair.b()))
			{
				final Player player = World.getPlayer(fighter.id());
				if ((player != null) && player.isInDuel())
				{
					return true;
				}
			}
		}
		return false;
	}

	// ---------- Конец ----------

	private void cancel(Bout bout, String why)
	{
		LOGGER.info(getClass().getSimpleName() + ": the duel of " + bout.a.name + " and " + bout.b.name + " is off: " + why + ".");
		final Player captain = World.getPlayer(bout.a.captain);
		if ((captain != null) && bout.gathered)
		{
			PhantomChat.getInstance().hunterSay(captain, "не собрались. в другой раз", "DUEL");
		}
		release(bout);
	}

	/** Все по домам: пати расходятся, на кач возвращаются те, кто пришёл. */
	private void release(Bout bout)
	{
		_bout = null;
		_nextLook = System.currentTimeMillis() + REST;
		final Set<Integer> ids = new HashSet<>();
		for (Side side : List.of(bout.a, bout.b))
		{
			for (Fighter fighter : bout.of(side))
			{
				ids.add(fighter.id());
				final Player player = World.getPlayer(fighter.id());
				if ((player != null) && !PhantomCompanionManager.living(player) && player.isInParty())
				{
					player.leaveParty();
				}
			}
		}
		for (int id : bout.led)
		{
			final Player player = World.getPlayer(id);
			// Бывшего ведущего за время дуэли мог позвать живой: чужую пати её конец не трогает.
			if ((player != null) && player.isInParty() && ours(bout, ids, player.getParty()))
			{
				player.leaveParty();
			}
		}
		_home.addAll(bout.came);
	}

	private void finish(Bout bout, long now)
	{
		final Side winner = bout.winner;
		final int low = Math.min(bout.a.clan, bout.b.clan);
		final Score old = score(bout.a.clan, bout.b.clan);
		final Score score = winner == null ? old.drawn(now) : old.won(winner.clan, winner.clan == low, bout.other(winner).clan, (bout.cause == Cause.REMATCH) && (winner == bout.b), now);
		final String variable = variable(bout.a.clan, bout.b.clan);
		GlobalVariablesManager.getInstance().set(variable, PhantomClanDuelModel.encode(score));
		ThreadPool.execute(() -> PhantomGlobals.save(variable));
		LOGGER.info(getClass().getSimpleName() + ": " + (winner == null ? "a draw between " + bout.a.name + " and " + bout.b.name : winner.name + " beats " + bout.other(winner).name) + " after " + ((now - bout.launched) / 1000) + " s.");
		remember(bout, winner);
		if (winner == null)
		{
			PhantomNews.post("pvp_result", PhantomSpeech.format("Дуэль кланов «%s» и «%s» кончилась вничью", bout.a.name, bout.b.name), null, null);
		}
		else
		{
			final Side loser = bout.other(winner);
			final Player proud = World.getPlayer(winner.captain);
			final Player sad = World.getPlayer(loser.captain);
			PhantomNews.post("pvp_result", PhantomSpeech.format("Дуэль кланов: «%s» победил «%s» за воротами %s", winner.name, loser.name, PhantomSpeech.line(bout.field.town())), proud == null ? null : proud.getName(), proud);
			if (proud != null)
			{
				PhantomChat.getInstance().hunterShout(proud, PhantomSpeech.format(WON[Rnd.get(WON.length)], winner.name, loser.name, PhantomSpeech.line(bout.field.town())));
				gesture(proud, VICTORY);
			}
			if (sad != null)
			{
				gesture(sad, BOW);
				if (score.rematch() == loser.clan)
				{
					ThreadPool.schedule(() -> PhantomChat.getInstance().hunterShout(sad, PhantomSpeech.format(LOST_LINES[Rnd.get(LOST_LINES.length)], winner.name)), 6000);
				}
			}
		}
		afterword(bout, winner);
		release(bout);
	}

	/** Каждый запоминает своего соперника, как после дуэли один на один: уважение и чуть-чуть обиды. */
	private static void remember(Bout bout, Side winner)
	{
		if (winner == null)
		{
			return;
		}
		for (Pair pair : bout.pairs)
		{
			final Player a = World.getPlayer(pair.a().id());
			final Player b = World.getPlayer(pair.b().id());
			if ((a == null) || (b == null))
			{
				continue;
			}
			if (PhantomRelations.isHunter(a) && !PhantomCompanionManager.living(a))
			{
				PhantomRelations.getInstance().record(a, b, winner == bout.a ? PhantomRelations.Kind.DUEL_LOSS : PhantomRelations.Kind.DUEL_WIN);
			}
			if (PhantomRelations.isHunter(b) && !PhantomCompanionManager.living(b))
			{
				PhantomRelations.getInstance().record(b, a, winner == bout.b ? PhantomRelations.Kind.DUEL_LOSS : PhantomRelations.Kind.DUEL_WIN);
			}
		}
	}

	static Score score(int clanA, int clanB)
	{
		return PhantomClanDuelModel.decode(GlobalVariablesManager.getInstance().getString(variable(clanA, clanB), ""));
	}

	static String variable(int clanA, int clanB)
	{
		return VARIABLE + Math.min(clanA, clanB) + "_" + Math.max(clanA, clanB);
	}

	private static long key(int a, int b)
	{
		return ((long) Math.min(a, b) << 32) | (Math.max(a, b) & 0xffffffffL);
	}

	// ---------- Зеваки ----------

	/** Есть живой в игре — есть кому смотреть вместе: сперва болельщики обоих кланов, потом ближние. */
	private void crowd(Bout bout, List<Player> hunters, long now)
	{
		if (!_test && (PhantomHunterManager.getInstance().getRealPlayers() == 0))
		{
			return;
		}
		final List<Player> free = new ArrayList<>();
		for (Player hunter : hunters)
		{
			if (!holds(hunter) && (hunter.getInstanceId() == 0) && !PhantomCompanionManager.living(hunter) && PhantomHunterManager.getInstance().festive(hunter, now))
			{
				free.add(hunter);
			}
		}
		// Кому не на что доехать и вернуться, того посмотреть не зовут.
		free.removeIf(hunter -> !PhantomFares.bothWays(hunter, bout.field.at()));
		free.sort(Comparator.comparingDouble(hunter -> hunter.calculateDistance2D(bout.field.at())));
		for (Side side : List.of(bout.a, bout.b))
		{
			free.stream().filter(hunter -> hunter.getClanId() == side.clan).limit(FANS).forEach(hunter -> bout.crowd.put(hunter.getObjectId(), side.clan));
		}
		for (Player hunter : free)
		{
			if (bout.crowd.size() >= CROWD)
			{
				break;
			}
			if ((hunter.getClanId() != bout.a.clan) && (hunter.getClanId() != bout.b.clan))
			{
				bout.crowd.put(hunter.getObjectId(), 0);
			}
		}
	}

	private void talk(Bout bout, long now)
	{
		if (bout.crowd.isEmpty() || (now < bout.nextTalk) || (!_test && !PhantomNear.watched(bout.field.at(), AUDIENCE)))
		{
			return;
		}
		bout.nextTalk = now + Rnd.get(8000, 20000);
		final Player one = watcher(bout, bout.launched != 0);
		if (one == null)
		{
			return;
		}
		final int fan = bout.crowd.getOrDefault(one.getObjectId(), 0);
		final Side side = fan == bout.a.clan ? bout.a : fan == bout.b.clan ? bout.b : null;
		if (side == null)
		{
			PhantomChat.getInstance().hunterSay(one, NEUTRAL[Rnd.get(NEUTRAL.length)], "DUEL");
			return;
		}
		// Каждый третий раз болельщики спорят между собой.
		final Player rival = Rnd.get(3) != 0 ? null : bout.crowd.entrySet().stream().filter(entry -> entry.getValue() == bout.other(side).clan).map(entry -> World.getPlayer(entry.getKey())).filter(player -> (player != null) && here(bout, player)).findAny().orElse(null);
		if (rival == null)
		{
			PhantomChat.getInstance().hunterSay(one, PhantomSpeech.format(CHEER[Rnd.get(CHEER.length)], side.name), "DUEL");
			gesture(one, APPLAUD);
			return;
		}
		PhantomChat.getInstance().hunterSay(one, PhantomSpeech.format(ARGUE[Rnd.get(ARGUE.length)], Rnd.nextBoolean() ? side.name : bout.other(side).name), "DUEL");
		ThreadPool.schedule(() -> PhantomChat.getInstance().hunterSay(rival, ANSWER[Rnd.get(ANSWER.length)], "DUEL"), 3500);
	}

	private static Player watcher(Bout bout, boolean any)
	{
		final List<Player> here = new ArrayList<>();
		for (int id : bout.crowd.keySet())
		{
			final Player player = World.getPlayer(id);
			if ((player != null) && here(bout, player))
			{
				here.add(player);
			}
		}
		return here.isEmpty() || (!any && Rnd.nextBoolean()) ? null : here.get(Rnd.get(here.size()));
	}

	private static boolean here(Bout bout, Player player)
	{
		return !player.isDead() && (player.getInstanceId() == 0) && (player.calculateDistance2D(bout.field.at()) <= OUT);
	}

	private void afterword(Bout bout, Side winner)
	{
		if (!_test && !PhantomNear.watched(bout.field.at(), AUDIENCE))
		{
			return;
		}
		final Player one = watcher(bout, true);
		if (one != null)
		{
			PhantomChat.getInstance().hunterSay(one, winner == null ? PhantomSpeech.line(AFTER_DRAW[Rnd.get(AFTER_DRAW.length)]) : PhantomSpeech.format(AFTER_WIN[Rnd.get(AFTER_WIN.length)], winner.name), "DUEL");
			gesture(one, APPLAUD);
		}
	}

	private static void gesture(Player player, int gesture)
	{
		if (!player.isDead() && !player.isMoving() && !player.isCastingNow() && !player.isSitting())
		{
			player.broadcastPacket(new SocialAction(player.getObjectId(), gesture));
		}
	}

	// ---------- Тик охотника ----------

	/**
	 * Из {@code PhantomHunterManager.think}.
	 * @param called позвали в пати, гонится за проклятым оружием или дерётся с персонажем: до боя это важнее
	 */
	Drive drive(Player player, PhantomTemplate template, long now, boolean called)
	{
		final int id = player.getObjectId();
		final Bout bout = _bout;
		final Side side = bout == null ? null : bout.sideOf(id);
		final boolean watcher = (bout != null) && (side == null) && (bout.crowd.containsKey(id) || reserve(bout, id));
		if ((side == null) && !watcher)
		{
			return !_home.isEmpty() && _home.remove(id) && !called && !player.isInParty() ? Drive.DONE : Drive.NONE;
		}
		if ((side != null) && (bout.launched != 0))
		{
			watch(bout, now);
			// Автоохота повела бы его на мобов, а удар по мобу выводит из дуэли.
			if (player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().stopAutoPlay(player);
			}
			if (player.isInDuel())
			{
				fight(bout, side, player, template, now);
			}
			return Drive.FIGHTS;
		}
		if (watcher && (called || player.isDead() || player.isInParty() || player.isInStoreMode() || (PhantomRaid.getInstance().raidOf(player) != null) || PhantomCaravan.busy(player) || PhantomHunterManager.booked(player) || PhantomMeetings.goes(player.getName(), now)))
		{
			// Позвали, наняли в караван или пора на встречу: досматривать некогда.
			bout.crowd.remove(id);
			bout.came.remove(id);
			return Drive.NONE;
		}
		// Сидит в лавке или попал в чужую пати — не тянуть: не освободится, сядет вместе со своей парой.
		if (called || player.isDead() || player.isTeleporting() || player.isInStoreMode() || ((bout.at - now) > LEAVE) || engaged(player, now) || ((side != null) && !together(side, player)))
		{
			return Drive.NONE;
		}
		final Location to = bout.places.computeIfAbsent(id, key -> place(bout, side, id));
		if ((player.calculateDistance2D(to) > FAR) && !PhantomFares.bothWays(player, bout.field.at()))
		{
			return stays(bout, player);
		}
		if (PhantomDuel.attacker(player) != null)
		{
			// Дорога к воротам не без мобов: отбивается, как умеет.
			if (!player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().startAutoPlay(player);
			}
			return Drive.FIGHTS;
		}
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
		if (!go(bout, player, to, side != null, now))
		{
			return stays(bout, player);
		}
		bout.came.add(id);
		return Drive.FIGHTS;
	}

	/** Пока собирались, деньги на дорогу ушли: остаётся при своих делах. Боец сядет вместе со своей парой, как не пришедший, зеваку больше не ждут. */
	private static Drive stays(Bout bout, Player player)
	{
		bout.crowd.remove(player.getObjectId());
		bout.came.remove(player.getObjectId());
		if (bout.poor.add(player.getObjectId()))
		{
			LOGGER.info(PhantomClanDuels.class.getSimpleName() + ": " + player.getName() + " (" + player.getAdena() + " adena) cannot pay the gatekeeper and stays.");
		}
		return Drive.NONE;
	}

	/** Своё место: бойцам — в линии напротив соперника, остальным — в кругу за полем. */
	private static Location place(Bout bout, Side side, int id)
	{
		final Location centre = bout.field.at();
		if (side != null)
		{
			int index = 0;
			for (Fighter fighter : bout.of(side))
			{
				if (fighter.id() == id)
				{
					break;
				}
				index++;
			}
			final int shift = (((index + 1) / 2) * STEP) * ((index % 2) == 0 ? 1 : -1);
			return ground(centre.getX() + (side == bout.a ? -LINE : LINE), centre.getY() + shift, centre.getZ());
		}
		for (int ring : RINGS)
		{
			// Зеваки стоят вдоль, а не за спинами бойцов.
			for (int turn = 0; turn < 4; turn++)
			{
				final double angle = Math.toRadians(((Math.floorMod(id, 9) * 10) - 40) + (((Math.floorMod(id, 2) + turn) % 2) == 0 ? 90 : 270));
				final Location at = ground(centre.getX() + (int) (Math.cos(angle) * ring), centre.getY() + (int) (Math.sin(angle) * ring), centre.getZ());
				if (PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), centre.getX(), centre.getY(), centre.getZ(), at.getX(), at.getY(), at.getZ(), 0))
				{
					return at;
				}
			}
		}
		return ground(centre.getX(), centre.getY() + 700, centre.getZ());
	}

	private static Location ground(int x, int y, int z)
	{
		return new Location(x, y, GeoEngine.getInstance().getHeight(x, y, z));
	}

	/**
	 * Идёт на место; издалека платит гейткиперу и появляется рядом, как на рейде и на встрече; застрял — появляется даром.
	 * @return {@code false} — на билет не хватило, никуда не перенесли
	 */
	private static boolean go(Bout bout, Player player, Location to, boolean fighter, long now)
	{
		final int id = player.getObjectId();
		final double distance = player.calculateDistance2D(to);
		if (distance <= STEP)
		{
			bout.stuck.remove(id);
			// Mobius начинает дуэль, только когда у всех больше половины HP и MP.
			if (fighter && !player.isSitting() && !player.isInCombat() && !player.isMoving() && ((player.getCurrentHp() < (player.getMaxHp() * 0.6)) || (player.getCurrentMp() < (player.getMaxMp() * 0.6))))
			{
				player.sitDown();
			}
			else if (player.isSitting() && (player.getCurrentHp() > (player.getMaxHp() * 0.9)) && (player.getCurrentMp() > (player.getMaxMp() * 0.9)))
			{
				player.standUp();
			}
			return true;
		}
		if (player.isSitting())
		{
			player.standUp();
			return true;
		}
		final long since = bout.stuck.computeIfAbsent(id, key -> now);
		if ((distance > FAR) || ((now - since) > LOST))
		{
			if ((distance > FAR) && PhantomFares.enabled() && !PhantomHunterManager.payTrip(player, bout.field.at()))
			{
				return false;
			}
			bout.stuck.put(id, now);
			player.getAI().setIntentionActive();
			player.teleToLocation(distance > FAR ? PhantomNewYear.arrival(to.getX(), to.getY(), to.getZ(), id) : to, false);
			return true;
		}
		if (!player.isMoving())
		{
			player.setRunning();
			PhantomHunterManager.runTo(player, to);
		}
		return true;
	}

	// ---------- Слова ----------

	private static Player voice(Clan clan)
	{
		for (Player member : clan.getOnlineMembers(0))
		{
			if (PhantomRelations.isHunter(member) && !PhantomCompanionManager.living(member) && !member.isDead())
			{
				return member;
			}
		}
		return null;
	}

	private static void tell(Clan clan, Side side, Player living, String text)
	{
		final Player captain = World.getPlayer(side.captain);
		final Player voice = captain != null ? captain : voice(clan);
		if (voice != null)
		{
			PhantomChat.getInstance().reply(voice, living, "clan", text);
		}
	}

	/** В клан-чат, если его читает живой. */
	private static void say(Clan clan, Player hunter, String what, String fallback)
	{
		if ((clan == null) || (hunter == null))
		{
			return;
		}
		for (ClanMember member : clan.getMembers())
		{
			if (PhantomClans.getInstance().living(member.getPlayer()))
			{
				PhantomChat.getInstance().clanEvent(hunter, member.getPlayer(), clan, "CLAN_DUEL", what, fallback, 60000);
				return;
			}
		}
	}

	// ---------- Самопроверка ----------

	/** Самопроверка CLANDUEL ({@link PhantomClanDuelsTest}): вызов без повода и без отказа, сбор через двадцать секунд. */
	synchronized String testCall(Clan first, Clan second, List<Player> a, List<Player> b, long now)
	{
		_test = true;
		final Plan plan = plan(a, b, null);
		return plan == null ? "no gates they all can get to" : call(first, second, Cause.GRUDGE, plan, null, now);
	}

	void testOver()
	{
		_test = false;
	}

	/** «идёт», «бой» или пусто. */
	String testState()
	{
		final Bout bout = _bout;
		return bout == null ? "" : bout.launched == 0 ? "gathers" : "fights";
	}

	int testCrowd()
	{
		final Bout bout = _bout;
		return bout == null ? 0 : bout.crowd.size();
	}

	public static PhantomClanDuels getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomClanDuels INSTANCE = new PhantomClanDuels();
	}
}
