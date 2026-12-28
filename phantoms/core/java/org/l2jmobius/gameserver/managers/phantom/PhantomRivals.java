// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomRelations.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomRivalModel.Contest;
import org.l2jmobius.gameserver.managers.phantom.PhantomRivalModel.Mood;
import org.l2jmobius.gameserver.managers.phantom.PhantomRivalModel.Rivalry;
import org.l2jmobius.gameserver.managers.phantom.PhantomRivalModel.Stage;

/**
 * L2Hub: знакомый соперник (docs/PHANTOMS.md; ключ {@code HunterRivals}, по умолчанию выключен; правила — {@link PhantomRivalModel}).
 * Охотник раз за разом встречает ровесника на споте, за одним мобом, в дуэли или у одного босса, и тот становится соперником: у охотника он один, у живого — до {@value #LIVING_LIMIT}.
 * Счёт — дуэли, PvP, рейды и кто первым взял уровень. Кончается уважением, враждой или гаснет сам.
 * Соперники лежат в глобальных переменных мира, по записи на пару: они видны, даже когда второго нет в мире. Встречи до соперничества — у охотника в {@value #FACES}.
 */
public final class PhantomRivals
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRivals.class.getName());

	private static final String VARIABLE = "L2HubRival_";
	private static final String FACES = "L2HubRivalFaces";
	private static final long TICK = 60000;
	/** На людном споте за тик сравниваются не больше стольких охотников. */
	private static final int CROWD = 6;
	private static final int LIVING_LIMIT = 3;
	/** Встретил живого — ближе этого. */
	private static final int RANGE = 1500;
	/** Подначивает — ближе этого, и та же пара не чаще, мс. */
	private static final int NEAR = 1000;
	private static final long TAUNT_GAP = 2700000;
	private static final long NEWS_GAP = 1800000;
	private static final long SAY_GAP = 60000;

	private static final String[] LEADS_LINES = { "%1$s, счёт %2$s, догоняй)", "о, %1$s. %2$s в мою пользу, не забыл?", "%1$s, опять за мной по пятам? %2$s" };
	private static final String[] TRAILS_LINES = { "%1$s, рано радуешься, %2$s ещё отыграю", "о, %1$s. пока %2$s, но это пока", "%1$s, реванш за мной, счёт помню: %2$s" };
	private static final String[] EVEN_LINES = { "о, %1$s, опять ты) ну что, кто кого?", "%1$s, %2$s. кто следующий ошибётся?", "%1$s, ноздря в ноздрю идём)" };
	private static final String[] REPLY_LINES = { "ага, посмотрим ещё)", "мечтай)", "увидимся у следующего уровня" };

	/** «меньший_больший» objectId → соперничество, и законченное тоже, пока помнится. */
	private final Map<String, Rivalry> _rivals = new ConcurrentHashMap<>();
	private final Map<Integer, Map<Integer, long[]>> _faces = new ConcurrentHashMap<>();
	private final Map<String, Long> _tauntNext = new ConcurrentHashMap<>();
	private boolean _started;
	private long _newsNext;
	/** Пар охотников-соперников на мир — не больше: каждый десятый, а не все подряд. */
	private int _limit = 3;

	private PhantomRivals()
	{
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Rivalry r = PhantomRivalModel.decode(String.valueOf(entry.getValue()));
				if (r != null)
				{
					_rivals.put(key(r.low(), r.high()), r);
				}
			}
		}
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_RIVALS && PhantomHuntersConfig.HUNTER_RELATIONS;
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

	// ---------- Кто соперник ----------

	/** @return эти двое сейчас соперники */
	boolean are(Player one, Player two)
	{
		return enabled() && (active(one, two) != null);
	}

	/**
	 * Точка для будущего реванша на Олимпиаде: соперник охотника, где бы тот ни был.
	 * @return действующее соперничество охотника или {@code null}
	 */
	Rivalry of(Player hunter)
	{
		if (enabled())
		{
			for (Rivalry r : _rivals.values())
			{
				if (r.active() && ((r.low() == hunter.getObjectId()) || (r.high() == hunter.getObjectId())))
				{
					return r;
				}
			}
		}
		return null;
	}

	private Rivalry active(Player one, Player two)
	{
		final Rivalry r = (one == null) || (two == null) ? null : _rivals.get(key(one, two));
		return (r != null) && r.active() ? r : null;
	}

	/** Место для нового соперника: у охотника — один, у живого — {@value #LIVING_LIMIT}. */
	private boolean room(Player player)
	{
		int count = 0;
		for (Rivalry r : _rivals.values())
		{
			count += r.active() && ((r.low() == player.getObjectId()) || (r.high() == player.getObjectId())) ? 1 : 0;
		}
		return count < (PhantomNear.getInstance().isLive(player) ? LIVING_LIMIT : 1);
	}

	/** Соперничать могут два охотника или охотник с живым; напарники из .buddy и скрытые — нет. */
	private static boolean fit(Player one, Player two)
	{
		return (one != null) && (two != null) && (one != two) && (PhantomRelations.isHunter(one) || PhantomRelations.isHunter(two)) && person(one) && person(two);
	}

	private static boolean person(Player player)
	{
		return !PhantomManager.getInstance().isSecret(player) && (PhantomRelations.isHunter(player) || PhantomNear.getInstance().isLive(player));
	}

	/** Часы пары: с живым — настоящие, между охотниками — время мира. */
	private static long now(Player one, Player two)
	{
		return now(one.getName(), two.getName());
	}

	private static long now(String one, String two)
	{
		return (hunter(one) && hunter(two) ? PhantomWorldTime.now() : System.currentTimeMillis()) / 1000;
	}

	private static boolean hunter(String name)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
		return (template != null) && template.isHunter();
	}

	/** Живому — всегда; двум охотникам — пока соперников в мире немного. */
	private boolean allowed(Player one, Player two)
	{
		if (!room(one) || !room(two))
		{
			return false;
		}
		if (!PhantomRelations.isHunter(one) || !PhantomRelations.isHunter(two))
		{
			return true;
		}
		int count = 0;
		for (Rivalry r : _rivals.values())
		{
			count += r.active() && hunter(r.lowName()) && hunter(r.highName()) ? 1 : 0;
		}
		return count < _limit;
	}

	// ---------- Встречи и счёт ----------

	/**
	 * Ещё одна встреча ровесников.
	 * @param contest столкнулись в деле, а не просто рядом
	 */
	private void meet(Player one, Player two, boolean contest)
	{
		if (!fit(one, two))
		{
			return;
		}
		final long now = now(one, two);
		final String key = key(one, two);
		final Rivalry known = _rivals.get(key);
		if (known != null)
		{
			if (known.active())
			{
				put(known, known.seen(now));
				return;
			}
			if ((now - known.met()) < PhantomRivalModel.REST)
			{
				return;
			}
			drop(key);
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		if ((Math.abs(one.getLevel() - two.getLevel()) > PhantomRivalModel.PEER) || (one.isInParty() && (one.getParty() == two.getParty())) || PhantomHunterClans.clanmates(one, two) || relations.isEnemy(one, two) || relations.isEnemy(two, one))
		{
			return;
		}

		final boolean swap = !PhantomRelations.isHunter(one) || (PhantomRelations.isHunter(two) && (two.getObjectId() < one.getObjectId()));
		final Player holder = swap ? two : one;
		final Player other = swap ? one : two;
		final Map<Integer, long[]> faces = _faces.computeIfAbsent(holder.getObjectId(), id -> PhantomRivalModel.decodeFaces(holder.getVariables().getString(FACES, "")));
		final int meets;
		synchronized (faces)
		{
			meets = PhantomRivalModel.face(faces, other.getObjectId(), !PhantomRelations.isHunter(other), System.currentTimeMillis() / 1000, PhantomWorldTime.now() / 1000, contest);
			if (meets == 0)
			{
				return;
			}
			if ((meets >= PhantomHuntersConfig.HUNTER_RIVAL_MEETINGS) && allowed(one, two))
			{
				faces.remove(other.getObjectId());
			}
			// В базу — вместе с персонажем: потерять одну встречу не жалко.
			holder.getVariables().set(FACES, PhantomRivalModel.encodeFaces(faces));
			if (faces.containsKey(other.getObjectId()))
			{
				return;
			}
		}
		final Rivalry r = PhantomRivalModel.start(one.getObjectId(), one.getName(), two.getObjectId(), two.getName(), meets, Math.max(one.getLevel(), two.getLevel()), now);
		put(null, r);
		LOGGER.info(getClass().getSimpleName() + ": " + one.getName() + " (" + one.getLevel() + ") and " + two.getName() + " (" + two.getLevel() + ") are rivals after " + meets + " meetings.");
		news(PhantomSpeech.format("Соперники: %s и %s, кто кого", one.getName(), two.getName()), one);
	}

	/**
	 * Один победил другого: дуэль ({@link PhantomDuel}), арена ({@link PhantomEvents}), босс ({@link PhantomRaid}), убийство. Не соперники — просто встреча в деле.
	 */
	void contest(Player winner, Player loser, Contest contest)
	{
		if (!enabled() || !fit(winner, loser))
		{
			return;
		}
		if (active(winner, loser) == null)
		{
			meet(winner, loser, true);
		}
		final Rivalry r = active(winner, loser);
		if (r != null)
		{
			final Rivalry after = r.won(winner.getObjectId(), contest).seen(now(winner, loser));
			put(r, after);
			LOGGER.info(getClass().getSimpleName() + ": " + winner.getName() + " beats the rival " + loser.getName() + " (" + contest.name().toLowerCase(Locale.ROOT) + "), score " + PhantomRivalModel.score(after, winner.getObjectId()) + ".");
		}
	}

	/** Поступок засчитан в отношения ({@link PhantomRelations#record}): убийство — в счёт, отжатый моб — встреча. */
	void onRecord(Player hunter, Player other, Kind kind)
	{
		if (!enabled())
		{
			return;
		}
		if (kind == Kind.KILLED)
		{
			contest(other, hunter, Contest.PVP);
		}
		else if (kind == Kind.CONTESTED)
		{
			meet(hunter, other, true);
		}
	}

	// ---------- Тик ----------

	private void tick()
	{
		if (!enabled())
		{
			return;
		}
		try
		{
			final Map<HuntSpot, List<Player>> spots = new HashMap<>();
			int hunting = 0;
			for (Player player : World.getPlayers())
			{
				if (PhantomNear.getInstance().isLive(player))
				{
					for (Player hunter : World.getVisibleObjectsInRange(player, Player.class, RANGE))
					{
						if (PhantomRelations.isHunter(hunter) && PhantomHunterManager.getInstance().isHunting(hunter))
						{
							meet(hunter, player, false);
						}
					}
				}
				else if (PhantomRelations.isHunter(player) && PhantomHunterManager.getInstance().isHunting(player))
				{
					spots.computeIfAbsent(PhantomHunterManager.getInstance().huntSpot(player), k -> new ArrayList<>()).add(player);
					hunting++;
				}
			}
			_limit = Math.max(3, hunting / 20);
			for (List<Player> here : spots.values())
			{
				if (here.size() > CROWD)
				{
					Collections.shuffle(here);
				}
				final int count = Math.min(CROWD, here.size());
				for (int i = 0; i < count; i++)
				{
					for (int j = i + 1; j < count; j++)
					{
						meet(here.get(i), here.get(j), false);
					}
				}
			}
			for (Rivalry r : new ArrayList<>(_rivals.values()))
			{
				follow(r);
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + e, e);
		}
	}

	private void follow(Rivalry r)
	{
		final Player low = World.getPlayer(r.low());
		final Player high = World.getPlayer(r.high());
		final long now = now(r.lowName(), r.highName());
		if (!r.active())
		{
			if ((now - r.met()) > PhantomRivalModel.REST)
			{
				drop(key(r.low(), r.high()));
			}
			return;
		}
		if ((low == null) || (high == null))
		{
			// Второго нет — судить можно только о давности.
			if (PhantomRivalModel.lost(r, now))
			{
				finish(r, Stage.FADED, null, null);
			}
			return;
		}

		final Rivalry after = PhantomRivalModel.levels(r, low.getLevel(), high.getLevel());
		put(r, after);
		final PhantomRelations relations = PhantomRelations.getInstance();
		final Stage next = PhantomRivalModel.next(after, now, Math.abs(low.getLevel() - high.getLevel()), relations.isEnemy(low, high) || relations.isEnemy(high, low), PhantomHunterClans.clanmates(low, high));
		if (next != Stage.RIVAL)
		{
			finish(after, next, low, high);
			return;
		}
		if (!low.isDead() && !high.isDead() && (low.getInstanceId() == high.getInstanceId()) && (low.calculateDistance2D(high) <= NEAR))
		{
			taunt(after, low, high);
		}
	}

	private void finish(Rivalry r, Stage stage, Player low, Player high)
	{
		final Rivalry after = r.stage(stage, now(r.lowName(), r.highName()));
		put(r, after);
		LOGGER.info(getClass().getSimpleName() + ": the rivalry of " + r.lowName() + " and " + r.highName() + " is over: " + stage.name().toLowerCase(Locale.ROOT) + ", score " + PhantomRivalModel.score(r, r.low()) + ".");
		if ((low == null) || (high == null))
		{
			return;
		}
		if (stage == Stage.RESPECT)
		{
			for (Player[] pair : new Player[][]
			{
				{
					low,
					high
				},
				{
					high,
					low
				}
			})
			{
				if (PhantomRelations.isHunter(pair[0]))
				{
					PhantomRelations.getInstance().record(pair[0], pair[1], Kind.RESPECTED);
				}
			}
			news(PhantomSpeech.format("%s и %s больше не соперники: уважают друг друга, счёт %s", low.getName(), high.getName(), PhantomRivalModel.score(r, r.low())), low);
		}
		else if (stage == Stage.ENEMY)
		{
			news(PhantomSpeech.format("Соперничество %s и %s дошло до вражды", low.getName(), high.getName()), low);
		}
	}

	// ---------- Подначки ----------

	private void taunt(Rivalry r, Player low, Player high)
	{
		final Player hunter = !PhantomRelations.isHunter(high) || (PhantomRelations.isHunter(low) && Rnd.nextBoolean()) ? low : high;
		final Player other = hunter == low ? high : low;
		final long now = System.currentTimeMillis();
		final String key = key(low, high);
		if ((now < _tauntNext.getOrDefault(key, 0L)) || !PhantomBanter.audience(hunter) || !PhantomQuiet.getInstance().allowed(hunter, "RIVAL", now))
		{
			return;
		}
		_tauntNext.put(key, now + TAUNT_GAP);
		final String score = PhantomRivalModel.score(r, hunter.getObjectId());
		final Mood mood = PhantomRivalModel.mood(r, hunter.getObjectId(), hunter.getLevel(), other.getLevel());
		final String[] lines = mood == Mood.LEADS ? LEADS_LINES : mood == Mood.TRAILS ? TRAILS_LINES : EVEN_LINES;
		final String line = String.format(PhantomSpeech.line(lines[Rnd.get(lines.length)]), other.getName(), score);
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " teases the rival " + other.getName() + ", score " + score + ".");
		PhantomChat.getInstance().hunterEvent(hunter, other, "RIVAL", "рядом твой давний соперник " + PhantomHunterManager.describe(other) + ", счёт между вами " + score + " (первый — твой). Подначь его одной короткой репликой, без злобы", line, SAY_GAP);
		if (PhantomRelations.isHunter(other))
		{
			ThreadPool.schedule(() ->
			{
				if (!other.isDead() && (other.calculateDistance2D(hunter) <= NEAR))
				{
					PhantomChat.getInstance().hunterEvent(other, hunter, "RIVAL_REPLY", "твой соперник " + hunter.getName() + " только что подначил тебя вслух. Ответь одной короткой репликой, без злобы", PhantomSpeech.line(REPLY_LINES[Rnd.get(REPLY_LINES.length)]), SAY_GAP);
				}
			}, Rnd.get(3000, 6000));
		}
	}

	private void news(String text, Player at)
	{
		final long now = System.currentTimeMillis();
		if (PhantomStories.enabled() && (now >= _newsNext))
		{
			_newsNext = now + NEWS_GAP;
			PhantomNews.post("rival", text, at.getName(), at);
		}
	}

	// ---------- Для мозгов, стратега и окна ----------

	/** В блок игрока ({@link PhantomRelations#json}); законченное — тоже: «были соперниками». */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		final Rivalry r = !enabled() || (hunter == null) || (player == null) ? null : _rivals.get(key(hunter, player));
		if (r != null)
		{
			write(sb, r, hunter.getObjectId());
			sb.append(',');
		}
	}

	/** Стратегу и окну: соперник охотника, если есть. */
	void status(StringBuilder sb, Player hunter)
	{
		final Rivalry r = of(hunter);
		if (r != null)
		{
			sb.append(',');
			write(sb, r, hunter.getObjectId());
		}
	}

	private static void write(StringBuilder sb, Rivalry r, int id)
	{
		sb.append("\"rival\":{");
		FakePlayerBrain.field(sb, "name", r.otherName(id)).append(',');
		FakePlayerBrain.field(sb, "stage", r.stage().name().toLowerCase(Locale.ROOT)).append(',');
		FakePlayerBrain.field(sb, "score", PhantomRivalModel.score(r, id));
		for (Contest contest : Contest.values())
		{
			sb.append(",\"").append(contest.name().toLowerCase(Locale.ROOT)).append("\":\"").append(r.wins(id, contest)).append(':').append(r.wins(r.other(id), contest)).append('"');
		}
		final Player other = World.getPlayer(r.other(id));
		sb.append(",\"meets\":").append(r.meets()).append(",\"level\":").append(other == null ? 0 : other.getLevel()).append('}');
	}

	// ---------- Хранение ----------

	private static String key(Player one, Player two)
	{
		return key(one.getObjectId(), two.getObjectId());
	}

	private static String key(int one, int two)
	{
		return Math.min(one, two) + "_" + Math.max(one, two);
	}

	private void put(Rivalry old, Rivalry r)
	{
		if (r.equals(old))
		{
			return;
		}
		final String key = key(r.low(), r.high());
		_rivals.put(key, r);
		GlobalVariablesManager.getInstance().set(VARIABLE + key, PhantomRivalModel.encode(r));
		ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + key));
	}

	private void drop(String key)
	{
		_rivals.remove(key);
		GlobalVariablesManager.getInstance().remove(VARIABLE + key);
		ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + key));
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = RIVALS}, только на копии базы: два охотника-ровесника встречаются столько раз, сколько нужно, потом счёт, уровень, уважение. Запись пары после проверки снимается.
	 */
	void selfTest(List<Player> world)
	{
		final String tag = getClass().getSimpleName() + ": SelfTest RIVALS: ";
		final boolean keyWas = PhantomHuntersConfig.HUNTER_RIVALS;
		final int limitWas = _limit;
		PhantomHuntersConfig.HUNTER_RIVALS = true;
		_limit = Integer.MAX_VALUE;
		int failed = 0;
		try
		{
			Player a = null;
			Player b = null;
			search:
			for (Player one : world)
			{
				for (Player two : world)
				{
					if (fit(one, two) && (_rivals.get(key(one, two)) == null) && room(one) && room(two) && !PhantomHunterClans.clanmates(one, two) && !one.isInParty() && !two.isInParty() && (Math.abs(one.getLevel() - two.getLevel()) <= PhantomRivalModel.PEER) && !PhantomRelations.getInstance().isEnemy(one, two) && !PhantomRelations.getInstance().isEnemy(two, one))
					{
						a = one;
						b = two;
						break search;
					}
				}
			}
			if (a == null)
			{
				LOGGER.warning(tag + "no two free hunters of the same level.");
				return;
			}
			meet(a, b, false);
			meet(a, b, false);
			failed += check(tag, "standing together is one meeting, not rivals yet", !are(a, b));
			for (int i = 0; i < PhantomHuntersConfig.HUNTER_RIVAL_MEETINGS; i++)
			{
				meet(a, b, true);
			}
			failed += check(tag, a.getName() + " and " + b.getName() + " became rivals", are(a, b) && are(b, a));
			if (!are(a, b))
			{
				return;
			}
			contest(a, b, Contest.DUEL);
			contest(b, a, Contest.RAID);
			contest(a, b, Contest.PVP);
			failed += check(tag, "the score is 2:1", "2:1".equals(PhantomRivalModel.score(active(a, b), a.getObjectId())) && "1:2".equals(PhantomRivalModel.score(active(a, b), b.getObjectId())));
			failed += check(tag, "no room for a second rival", !room(a) && !room(b));
			final StringBuilder sb = new StringBuilder();
			status(sb, b);
			LOGGER.info(tag + "status of " + b.getName() + ": " + sb);
			// Записано — читается таким же.
			failed += check(tag, "the record survives a restart", active(a, b).equals(PhantomRivalModel.decode(GlobalVariablesManager.getInstance().getString(VARIABLE + key(a, b), ""))));
			drop(key(a, b));
		}
		finally
		{
			PhantomHuntersConfig.HUNTER_RIVALS = keyWas;
			_limit = limitWas;
			LOGGER.info(tag + "done, " + (failed == 0 ? "all OK." : failed + " WRONG."));
		}
	}

	private static int check(String tag, String what, boolean ok)
	{
		LOGGER.info(tag + what + ": " + (ok ? "OK." : "WRONG."));
		return ok ? 0 : 1;
	}

	public static PhantomRivals getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomRivals INSTANCE = new PhantomRivals();
	}
}
