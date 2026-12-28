// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Attitude;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Bond;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Friend;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Verdict;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.IBaseEvent;
import org.l2jmobius.gameserver.mechanics.events.listeners.FunctionEventListener;
import org.l2jmobius.gameserver.mechanics.events.returns.TerminateReturn;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: история изгоя (docs/PHANTOMS.md, раздел 4.227; сценарий утверждён автором 2026-12-23). Правила — {@link PhantomOutcastModel}, взрослый — {@link PhantomThanatos}.<br>
 * Только в мире, который начат с нуля ({@link #start}). До перелома он — обычный охотник с первого уровня: качается, ходит в город и умирает на общих правилах
 * {@link PhantomHunterManager}, но в общие дела пешек (пати, рейды, кланы, консты) не входит. Здесь — сцены у ворот и на споте живого, слухи, счёт поступков
 * каждого живого и смена актов. После перелома его шаблон снова прежний и работает {@link PhantomThanatos}, а здесь остаётся, кого он не трогает и за кем придёт первым.<br>
 * Своего ключа нет (решение автора): выключены охотники — нет и его. База — только на старте и в фоне.
 */
final class PhantomOutcast
{
	private static final Logger LOGGER = Logger.getLogger(PhantomOutcast.class.getName());

	/** Акт и счёт мира; кто его травил; кто жалел — глобальные переменные. Счёт живого — переменная его персонажа. */
	private static final String WORLD = "L2HubOutcast";
	private static final String FOES = "L2HubOutcastFoes";
	private static final String KIND = "L2HubOutcastKind";
	private static final String BOND = "L2HubOutcastBond";
	private static final String CHARACTERS = "SELECT COUNT(*) FROM characters";

	/** У ворот Глудио, снаружи мирной зоны: южные, западные, северные. */
	private static final Location[] GATES =
	{
		new Location(-14170, 126760, -3150),
		new Location(-16800, 124180, -3115),
		new Location(-14600, 120860, -2985)
	};
	private static final int GATE_NEAR = 6000;
	/** Стоит у ворот столько; следующий раз — через столько, а живой рядом с воротами — раньше. */
	private static final long BEG_MIN = 480000;
	private static final long BEG_MAX = 720000;
	private static final long BEG_GAP_MIN = 2400000;
	private static final long BEG_GAP_MAX = 4200000;
	private static final long BEG_GAP_SEEN = 1200000;
	private static final long VISIT_TIME = 300000;
	private static final int VISIT_LEVELS = 12;
	private static final long LAST_TIME = 300000;
	/** Прохожий позвал живого к воротам: злые ждут его столько и выходят, когда он подошёл. */
	private static final long CALL_WAIT = 480000;
	private static final int CALL_NEAR = 1500;
	private static final long CALL_FRESH = 60000;
	/** За другом идут, а прохожий живого так и не нашёл: сцена начнётся без зова. */
	private static final long LAST_CALL = 1200000;
	/** Живой у ворот, а главного обидчика нет: мёртв или занят. Столько его ещё ждут, потом сцену откладывают. */
	private static final long CHIEF_WAIT = 300000;
	private static final long CONTROL_GAP = 10000;
	/** Сильнейший дорос до щелчка, а сцена с другом не сложилась: ждать её не дольше. */
	private static final long LAST_PATIENCE = 1800000;
	private static final int EVIL_MAX = 3;
	private static final int KIND_CHANCE = 40;
	private static final int HIT_CHANCE = 35;
	private static final int KILL_CHANCE = 3;
	/** Бьёт, только если старше его не больше чем на столько: иначе одним ударом убьёт. */
	private static final int HIT_LEVELS = 3;
	private static final long HIT_TIME = 6000;
	/** Не насмерть — до этой доли здоровья: тик редкий, а удар новичку тяжёлый. */
	private static final double HIT_HP = 0.7;
	private static final long KILL_TIME = 45000;
	private static final int HEAR = 1250;
	private static final int RUN_FROM = 1700;
	private static final int FAR = 3000;
	private static final long LOST = 25000;
	private static final long FIGHT_GRACE = 60000;
	/** Ответ на его вопрос ждёт столько; помнят, кто о нём рассказал, столько. */
	private static final long QUESTION = 120000;
	private static final long TOLD = 900000;
	private static final long GOSSIP_MIN = 2700000;
	private static final long GOSSIP_MAX = 4500000;
	private static final long RUMOR_LIFE = 900000;
	private static final long OBIT_GAP = 600000;
	private static final long SAVE_GAP = 300000;
	/** Друг задел его в свалке: столько ударов за столько времени — ещё не предательство. */
	private static final int STRAY_HITS = 4;
	private static final long STRAY_TIME = 60000;
	/** Личного врага он выбирает чаще, чем остальных живых. */
	private static final long FOE_GAP = 7200000;
	private static final int LAUGH = 10;
	private static final int SORROW = 13;

	// ---------- Слова ----------

	private static final String[] BEG_LINES =
	{
		"дайте адены плиз, хоть немного",
		"народ, подайте на соски...",
		"у кого есть лишняя пушка? ну пожалуйста",
		"я уже третий раз сегодня умер(",
		"возьмите кто-нибудь в пати, я научусь",
		"ну почему у всех получается, а у меня нет"
	};
	private static final String[] QUESTION_LINES =
	{
		"а куда идти качаться?",
		"а как вы так быстро бьёте?",
		"подскажите, где мобы попроще?",
		"а соски как включать, кто знает?"
	};
	private static final String[] MOCK_LINES =
	{
		"о, опять этот нытик",
		"слышь, попрошайка, иди мобов бей",
		"ахах, смотрите, он опять ноет",
		"вали отсюда, позоришь орков",
		"с твоими руками только у ворот стоять",
		"удали перса, не мучайся"
	};
	private static final String[] HIT_LINES =
	{
		"на тебе адены, держи",
		"щас научу играть",
		"стой ровно, не дёргайся"
	};
	private static final String[] HURT_LINES =
	{
		"не надо, ну за что",
		"я же ничего не сделал",
		"перестаньте...",
		"мне и так плохо, а вы ещё"
	};
	private static final String[] PITY_LINES =
	{
		"отстаньте вы от него, сами такими были",
		"не слушай их. у деревни волки слабые, там и начни",
		"чего на слабого насели, заняться нечем?"
	};
	private static final String[] FRIEND_LINES =
	{
		"я с ним, если что",
		"пойдём отсюда, а? они не отстанут",
		"он нормальный, просто не везёт"
	};
	private static final String[] FRIEND_LAST_LINES =
	{
		"отстаньте от него! он никому ничего не сделал",
		"хватит уже, каждый день одно и то же"
	};
	private static final String[] CHIEF_LINES =
	{
		"а это ещё кто? защитничек?",
		"ну раз сам встал, сам и получай"
	};
	private static final String[] DONE_LINES =
	{
		"минус один. следующий кто?",
		"вот и весь защитник"
	};
	private static final String[] VOW_LINES =
	{
		"...",
		"я всех вас запомнил. каждого",
		"вы ещё пожалеете"
	};
	private static final String[] CAUGHT_LINES =
	{
		"а, защитник лохов",
		"ой, нашёлся заступник. ладно, пошли",
		"да мы шутим, чё ты завёлся"
	};
	private static final String[] RESPECT_LINES =
	{
		"норм ты",
		"правильно, так их"
	};
	private static final String[] VISIT_LINES =
	{
		"о, тут кто-то есть. можно я рядом постою?",
		"ничего себе ты их раскидываешь",
		"меня тут бьют, а я даже не понял кто",
		"а можно с тобой? я мешать не буду"
	};
	private static final String[] MATE_LINES =
	{
		"это ещё кто? гони его, он сейчас всех соберёт",
		"опять этот нытик. только не корми его",
		"он же всех мобов на нас притащит"
	};
	private static final String[] BITTER_VISIT_LINES =
	{
		"смотрю, у тебя всё есть",
		"не бойся, я не просить",
		"тут мобы дохлые. у меня злее"
	};
	private static final String[] THANKS_LINES =
	{
		"...спасибо. никому не говори",
		"спасибо. правда. только не рассказывай, засмеют",
		"ты первый за сегодня, кто не заржал"
	};
	private static final String[] BITTER_THANKS_LINES =
	{
		"...зачем ты это. ладно",
		"я не просил. но запомню"
	};
	private static final String[] TALK_LINES =
	{
		"а ты не дашь немного адены?",
		"я только учусь, не ругайся",
		"научи играть, а?",
		"меня тут все гоняют",
		"я не ною, просто не везёт"
	};
	private static final String[] BITTER_TALK_LINES =
	{
		"чего надо",
		"отвали, я занят",
		"раньше надо было разговаривать",
		"иди к своим, они весёлые"
	};
	private static final String[] BITTER_INVITE_LINES =
	{
		"в пати? теперь? смешно",
		"не хожу я ни с кем. насмотрелся",
		"соло. и не зови больше"
	};
	private static final String[] FRIEND_GREET_LINES =
	{
		"это я, с ворот Глудио. ты один не смеялся. тебя не трону",
		"помнишь, ты за меня вступился? я помню. ходи спокойно"
	};
	private static final String[] FOE_GREET_LINES =
	{
		"помнишь меня? я тебя помню. жди",
		"у ворот было весело, да? теперь моя очередь"
	};
	private static final String[] FRIEND_TALK_LINES =
	{
		"слышу тебя. живой, и ладно",
		"тебя не трону. остальные пусть бегут",
		"я тут рядом. не ищи"
	};
	private static final String[] CALM_TALK_LINES =
	{
		"я тут. если что, зови громче",
		"раньше бы не ответил. привыкаю",
		"всё нормально. качайся спокойно"
	};
	private static final String[] STRAY_LINES =
	{
		"эй. это я. убери руки",
		"ты чего? мы же свои"
	};
	private static final String[] BETRAYED_LINES =
	{
		"и ты тоже. больше не подходи",
		"понял. такой же, как они"
	};

	// ---------- Слухи и ответы о нём ----------

	private static final String[] EARLY_RUMORS =
	{
		"опять этот нытик у ворот Глудио, дайте ему уже сотку, чтоб замолчал",
		"видели орка у Глудио? третий день адену клянчит",
		"у ворот Глудио опять того попрошайку гоняли, ржака"
	};
	private static final String[] FRIEND_RUMORS =
	{
		"слышали? %s у ворот Глудио положили. за того нытика полез и огрёб",
		"%s вчера убили прямо у Глудио, при всех. а тот нытик стоял и смотрел"
	};
	private static final String[] SNAP_RUMORS =
	{
		"тот чудик от ворот пропал. говорят, из катакомб не вылазит",
		"видел нытика из Глудио: лезет на мобов, которые сильнее его, и молчит"
	};
	private static final String[] BITTER_RUMORS =
	{
		"тот нытик теперь не ноет. здороваюсь, а он смотрит так, что не по себе",
		"позвал чудика из Глудио в пати, он только хмыкнул. жуткий стал",
		"кто-нибудь ещё помнит нытика? он качается как бешеный"
	};
	private static final String[] OMEN_RUMORS =
	{
		"с нытиком из Глудио что-то не то. кто с ним ругался, лучше помиритесь",
		"тот чудик спрашивал, кто где качается. по именам спрашивал",
		"не нравится мне тот орк из Глудио. добром это не кончится"
	};
	private static final String[] BREAK_RUMORS =
	{
		"нытик из Глудио пропал. вещи забрал, ни с кем не простился",
		"тот чудик ушёл. сказал, что скоро все про него вспомнят"
	};
	private static final String[] FIRST_RUMORS =
	{
		"слышали? тот нытик из Глудио %s положил. тот самый, да",
		"это же он, орк от ворот! он %s убил!"
	};
	private static final String[] OBIT_RUMORS =
	{
		"помните, нытик у ворот стоял, а %s его пинал? допинался",
		"%s лежит. тот, кого у ворот гоняли, помнит всех поимённо"
	};
	private static final String[] EXCUSE_LINES =
	{
		"да мы шутили, чё ты",
		"сам виноват, нечего было ныть",
		"ну пнул пару раз, и чё? все так делали"
	};
	private static final String[] AFRAID_LINES =
	{
		"да мы шутили тогда... он же не всерьёз, да?",
		"не говори никому, что я там был",
		"я его и не трогал почти. не напоминай"
	};
	private static final String[] SORRY_LINES =
	{
		"жалко его. ему бы хоть кто-то помог",
		"он не злой, его просто затравили",
		"я его жалел, а надо было вступиться"
	};
	private static final String[] IGNORANT_LINES =
	{
		"не, про такого не слышал",
		"без понятия, о ком ты"
	};

	private enum Kind
	{
		/** Просит у ворот. */
		BEG,
		/** Пришёл на спот живого. */
		VISIT,
		/** Злые приходят за его другом. */
		LAST
	}

	enum Role
	{
		SELF,
		FRIEND,
		EVIL,
		KIND
	}

	static final class Actor
	{
		final Role role;
		/** Раньше этого не идёт; {@code Long.MAX_VALUE} — ждёт, пока подойдёт позванный. */
		volatile long from;
		volatile boolean came;
		volatile boolean leaving;
		/** Не догнал — ждёт, а не появляется рядом. */
		boolean patient;
		int said;
		long fight;
		double best = Double.MAX_VALUE;
		long bestAt;

		Actor(Role role, long from)
		{
			this.role = role;
			this.from = from;
		}
	}

	private static final class Scene
	{
		final Kind kind;
		final int live;
		final Location place;
		volatile long until;
		final Map<Integer, Actor> actors = new ConcurrentHashMap<>();
		long nextLine;
		int lines;
		boolean hit;
		volatile int hitter;
		volatile int victim;
		volatile long hitUntil;
		volatile boolean kills;
		volatile boolean killed;
		volatile boolean defended;
		volatile long asked;
		boolean mates;
		/** Кого позвал прохожий и до какого времени его ждать; 0 — никого или уже дождались. */
		volatile int called;
		long hold;
		boolean seen;

		Scene(Kind kind, int live, Location place, long until)
		{
			this.kind = kind;
			this.live = live;
			this.place = place;
			this.until = until;
		}

		Player actor(Role role)
		{
			for (Map.Entry<Integer, Actor> entry : actors.entrySet())
			{
				if ((entry.getValue().role == role) && entry.getValue().came && !entry.getValue().leaving)
				{
					final Player player = World.getPlayer(entry.getKey());
					if (player != null)
					{
						return player;
					}
				}
			}
			return null;
		}
	}

	private static final class Rumor
	{
		final String[] lines;
		final String name;
		final long until;
		final Set<Integer> heard = new HashSet<>();

		Rumor(String[] lines, String name, long until)
		{
			this.lines = lines;
			this.name = name;
			this.until = until;
		}
	}

	/** Имя, пока он растёт; {@code null} — детства нет или оно кончилось. */
	private static volatile String _childName;

	private volatile PhantomOutcastModel.World _world = new PhantomOutcastModel.World("");
	private final Map<String, Integer> _foes = new ConcurrentHashMap<>();
	private final Map<String, Integer> _kind = new ConcurrentHashMap<>();
	private final Map<Integer, Bond> _bonds = new ConcurrentHashMap<>();
	/** Счёт изменился, но ещё не записан; {objectId живого: когда писали}. */
	private final Map<Integer, Long> _savedAt = new ConcurrentHashMap<>();
	private PhantomTemplate _child;
	private volatile Scene _scene;
	private long _bornAt;
	private long _lastBeg;
	private long _nextBeg;
	private long _nextGossip;
	private long _lastObit;
	private boolean _omen;
	private volatile long _livingAt;
	private long _controlAt;
	private final Deque<Rumor> _rumors = new ArrayDeque<>();
	/** Кто о нём рассказывал: имя. Кому и кто сказал последним: {пешка, когда}. */
	private final Set<String> _tellers = ConcurrentHashMap.newKeySet();
	private final Map<Integer, long[]> _told = new ConcurrentHashMap<>();
	private final Map<Integer, Integer> _asked = new ConcurrentHashMap<>();
	/** Удары друга: {сколько, с какого времени}. */
	private final Map<Integer, long[]> _strays = new ConcurrentHashMap<>();
	private volatile Test _test;
	private final PhantomOutcastTale _tales = new PhantomOutcastTale();
	/** Прохожий позвал: {кого, 1 — к его другу, когда}. */
	private volatile long[] _invite;
	/** Сколько ждали, пока о беде друга расскажет прохожий, и сколько живые играют с тех пор, как акт созрел: часы без живых и пока звать некуда не идут. */
	private long _lastWait;
	private long _ripeFor;
	private long _worldSavedAt;

	private PhantomOutcast()
	{
	}

	// ---------- Мир и рождение ----------

	/**
	 * Старт сервера, до подъёма фантомов. Мир новый, если истории в нём ещё нет и ни одного персонажа не создано: ни живого, ни пешки. Решается один раз.
	 */
	void start()
	{
		if (!PhantomCompat.OUTCAST_STORY || (PhantomData.getInstance().getReaper() == null))
		{
			return;
		}
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		final String stored = variables.getString(WORLD, null);
		if (stored == null)
		{
			final int characters = characters();
			if (characters < 0)
			{
				return;
			}
			_world.act(characters == 0 ? Act.BEGGAR : Act.NONE);
			save();
		}
		else
		{
			_world = new PhantomOutcastModel.World(stored);
			_foes.putAll(PhantomOutcastModel.names(variables.getString(FOES, "")));
			_kind.putAll(PhantomOutcastModel.names(variables.getString(KIND, "")));
		}
		dress();
		LOGGER.info(getClass().getSimpleName() + ": act " + _world.act() + ", " + _world.encode() + ".");
	}

	/** @return сколько персонажей в базе; -1 — база не ответила: решит следующий старт */
	private static int characters()
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(CHARACTERS);
			ResultSet rs = ps.executeQuery())
		{
			return rs.next() ? rs.getInt(1) : -1;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomOutcast.class.getSimpleName() + ": could not count characters.", e);
			return -1;
		}
	}

	/** Шаблон под акт: растёт — охотник с вещами сверстника своего класса, вырос — прежний, с вещами и для уровней до 76-го. */
	private void dress()
	{
		_childName = null;
		_child = null;
		PhantomTrial.getInstance().load(_world);
		final PhantomTemplate reaper = PhantomData.getInstance().getReaper();
		if (_world.act() == Act.NONE)
		{
			return;
		}
		final PhantomTemplate peer = PhantomData.getInstance().getHunters().stream().filter(reaper::sameClasses).findFirst().orElse(null);
		if (peer == null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": no hunter of his class in L2HubPhantoms.xml, the story does not go.");
			_world.act(Act.NONE);
			return;
		}
		final PhantomTemplate grown = reaper.grown(peer, PhantomThanatos.MIN_LEVEL);
		if (_world.act() == Act.REAPER)
		{
			PhantomData.getInstance().setReaper(grown, grown);
			return;
		}
		_child = reaper.child(peer);
		_child.setRisk(_world.act() == Act.BITTER ? 1.5f : 1);
		PhantomData.getInstance().setReaper(grown, _child);
		_childName = _child.getName();
	}

	/** @return он ещё растёт — для {@code PhantomHunterManager}; иначе {@code null} */
	PhantomTemplate template()
	{
		return _child;
	}

	static boolean child(Player player)
	{
		final String name = _childName;
		return (name != null) && (player != null) && name.equalsIgnoreCase(player.getName()) && PhantomManager.isPhantomAccount(player);
	}

	/** @return новость о нём, а он ещё растёт */
	static boolean named(String who, String text)
	{
		final String name = _childName;
		return (name != null) && (name.equals(who) || ((text != null) && text.contains(name)));
	}

	static boolean child(PhantomTemplate template)
	{
		return (template != null) && template.getName().equals(_childName);
	}

	/** Взрослый работает в старых мирах всегда, в этом — после перелома и пока в игре есть живой. */
	boolean grown(long now)
	{
		return (_world.act() == Act.NONE) || ((_world.act() == Act.REAPER) && mayPlay(now) && !PhantomTrial.getInstance().gone());
	}

	/** С какого уровня выходит взрослый: в старых мирах — как раньше. */
	int level(int old)
	{
		return _world.act() == Act.REAPER ? PhantomOutcastModel.BREAK : old;
	}

	/** Живёт, только пока в игре есть живой игрок; ГМ не в счёт. */
	boolean mayPlay(long now)
	{
		return (_world.act() == Act.NONE) || (_test != null) || ((_livingAt > 0) && ((now - _livingAt) < Math.max(60000L, PhantomHuntersConfig.HUNTERS_IDLE_TIMEOUT * 1000L)));
	}

	/** Вошёл в мир: выше потолка своего акта опыт ему не идёт. */
	void onEnter(Player player)
	{
		if (!child(player))
		{
			return;
		}
		_bornAt = System.currentTimeMillis();
		if (_world.born() == 0)
		{
			_world.born(_bornAt / 1000);
			save();
		}
		player.addListener(new FunctionEventListener(player, EventType.ON_PLAYABLE_EXP_CHANGED, (IBaseEvent event) -> player.getLevel() >= PhantomOutcastModel.cap(_world.act()) ? new TerminateReturn(true, true, true) : null, this));
	}

	void save()
	{
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		variables.set(WORLD, _world.encode());
		variables.set(FOES, PhantomOutcastModel.names(_foes));
		variables.set(KIND, PhantomOutcastModel.names(_kind));
		ThreadPool.execute(() -> PhantomGlobals.save(WORLD, FOES, KIND));
	}

	Bond bond(Player live)
	{
		return _bonds.computeIfAbsent(live.getObjectId(), id -> new Bond(live.getVariables().getString(BOND, "")));
	}

	void save(Player live, Bond bond)
	{
		synchronized (bond)
		{
			live.getVariables().set(BOND, bond.encode());
		}
		_savedAt.put(live.getObjectId(), System.currentTimeMillis());
		ThreadPool.execute(() -> live.getVariables().storeMe());
	}

	long day()
	{
		final Test test = _test;
		return LocalDate.now().toEpochDay() + (test == null ? 0 : test.days);
	}

	/** Чьи поступки в счёт: живой, не ГМ. */
	static boolean counts(Player player)
	{
		return PhantomNear.getInstance().isLive(player) && !player.isGM();
	}

	// ---------- Раз в 10 с ----------

	/**
	 * Из {@code PhantomHunterManager.control}: рост живых, смена акта, сцены и слухи.
	 * @param residents охотники в мире, живые
	 */
	void control(List<Player> residents, long now)
	{
		if (_world.act() == Act.NONE)
		{
			return;
		}
		final long passed = _controlAt == 0 ? 0 : Math.min(60000, now - _controlAt);
		_controlAt = now;
		final List<Player> lives = new ArrayList<>();
		final boolean born = _world.born() > 0;
		int peak = _test == null ? 0 : _test.peak;
		for (Player player : World.getPlayers())
		{
			if (!counts(player))
			{
				continue;
			}
			lives.add(player);
			final Bond bond = bond(player);
			synchronized (bond)
			{
				if (born && bond.meet(player.getLevel(), player.getCreateDate().getTimeInMillis() / 1000, _world.born()))
				{
					_savedAt.put(player.getObjectId(), 0L);
				}
				bond.play(born ? passed : 0);
			}
			if ((_test == null) && !bond.veteran())
			{
				peak = Math.max(peak, player.getLevel());
			}
			if ((now - _savedAt.computeIfAbsent(player.getObjectId(), id -> now)) > SAVE_GAP)
			{
				save(player, bond);
			}
		}
		if (!lives.isEmpty())
		{
			_livingAt = now;
		}
		// Ещё не родился — историю двигать некому.
		if (born)
		{
			// Часы считаются, пока он растёт: взрослому спешить некуда, и мир зря не пишется.
			final boolean grows = (_world.act() != Act.REAPER) && !lives.isEmpty();
			if (grows)
			{
				_world.pass(passed);
			}
			if (_world.grew(peak) || (grows && (_test == null) && ((now - _worldSavedAt) > SAVE_GAP)))
			{
				_worldSavedAt = now;
				save();
			}
			if (!lives.isEmpty() || (_test != null))
			{
				turn(passed, now);
			}
		}
		if (_world.act() == Act.REAPER)
		{
			greet(lives);
			PhantomTrial.getInstance().control(residents, lives, now);
		}
		else
		{
			final Player me = PhantomManager.getInstance().getPhantom(_child);
			if (me != null)
			{
				cast(me, residents, now);
				scenes(me, residents, lives, now);
				partied(me);
			}
			gossip(lives, now);
		}
		if (born && ((_test == null) || _test.tale))
		{
			// Самопроверке не ждать, пока он уйдёт от ворот, где стоит её живой.
			_tales.control(this, _test != null ? null : _world.act() == Act.REAPER ? PhantomThanatos.getInstance().get() : PhantomManager.getInstance().getPhantom(_child), residents, lives, now);
		}
		spread(residents, lives, now);
		if (_test != null)
		{
			testStep(residents, now);
		}
	}

	/** Смена акта. */
	private void turn(long passed, long now)
	{
		final Act act = _world.act();
		final boolean ripe = (_test != null) || _world.ripe();
		if ((act == Act.BEGGAR) && (_world.peak() >= PhantomOutcastModel.SNAP) && ripe)
		{
			_ripeFor += Math.max(1, passed);
		}
		final boolean waits = (_world.fate() == Friend.WITH) && !_world.friend().isEmpty() && !_world.chief().isEmpty() && (_ripeFor < LAST_PATIENCE);
		final Act next = PhantomOutcastModel.next(act, _world.peak(), _world.fate(), _world.defended(), waits, ripe);
		if (next == act)
		{
			return;
		}
		_world.act(next);
		save();
		LOGGER.info(getClass().getSimpleName() + ": act " + act + " -> " + next + ", strongest live " + _world.peak() + ", friend " + _world.fate() + ", defended " + _world.defended() + ".");
		if (next == Act.BITTER)
		{
			_child.setRisk(1.5f);
			_nextGossip = now + Rnd.get(GOSSIP_MIN, GOSSIP_MAX);
			rumor(SNAP_RUMORS, null, now);
			return;
		}
		// Вырос: из охотников уходит, дальше его ведёт PhantomThanatos.
		_scene = null;
		PhantomHunterManager.getInstance().releaseOutcast(_child);
		dress();
		rumor(BREAK_RUMORS, null, now);
	}

	/** Друг и главный обидчик выбираются один раз, когда мир заселился. */
	private void cast(Player me, List<Player> residents, long now)
	{
		if ((_world.friend().isEmpty() || _world.chief().isEmpty()) && ((now - _bornAt) > (_test == null ? 180000 : 10000)))
		{
			final List<Player> kind = new ArrayList<>();
			final List<Player> evil = new ArrayList<>();
			for (Player player : residents)
			{
				final Attitude attitude = attitude(player);
				if (attitude == Attitude.KIND)
				{
					kind.add(player);
				}
				else if (attitude == Attitude.EVIL)
				{
					evil.add(player);
				}
			}
			if (kind.isEmpty() || evil.isEmpty())
			{
				return;
			}
			final Comparator<Player> peers = Comparator.comparingInt(player -> Math.abs(player.getLevel() - me.getLevel()) + (ready(player, now) ? 0 : 1000));
			Collections.shuffle(kind);
			Collections.shuffle(evil);
			kind.sort(peers);
			// Обидчик — ближе к другу: иначе уложит его одним ударом, и вступиться никто не успеет.
			final int friend = kind.get(0).getLevel();
			evil.sort(Comparator.comparingInt(player -> Math.abs(player.getLevel() - friend) + (ready(player, now) ? 0 : 1000)));
			_world.friend(kind.get(0).getName());
			_world.chief(evil.get(0).getName());
			save();
			LOGGER.info(getClass().getSimpleName() + ": friend " + _world.friend() + ", chief " + _world.chief() + ".");
		}
	}

	/** @return характер охотника; самого, живых и напарников не бывает — {@code null} */
	static Attitude attitude(Player player)
	{
		if ((player == null) || child(player) || !PhantomRelations.isHunter(player) || PhantomNear.getInstance().isTestPlayer(player))
		{
			return null;
		}
		return PhantomOutcastModel.attitude(PhantomData.getInstance().getTemplate(player.getName()).getTemper());
	}

	// ---------- Сцены ----------

	private void scenes(Player me, List<Player> residents, List<Player> lives, long now)
	{
		final Scene scene = _scene;
		if (scene != null)
		{
			recruit(me, scene, residents, now);
			release(scene, now);
			final boolean gone = scene.actors.values().stream().noneMatch(actor -> actor.role == Role.SELF);
			if (gone && (scene.until > now))
			{
				scene.until = now;
			}
			if ((now >= scene.until) && (scene.actors.isEmpty() || (now > (scene.until + 30000))))
			{
				_scene = null;
				if (scene.kind == Kind.BEG)
				{
					_nextBeg = now + Rnd.get(BEG_GAP_MIN, BEG_GAP_MAX);
				}
			}
			return;
		}
		if (lives.isEmpty() || ((_test == null) && !PhantomHunterManager.getInstance().outcastFree(me, now)) || busy(me) || PhantomTrade.getInstance().holds(me) || (now < (_bornAt + (_test == null ? 300000 : 0))))
		{
			return;
		}
		if (_world.act() == Act.BEGGAR)
		{
			final long[] invite = _invite;
			_invite = null;
			final int guest = (invite != null) && ((now - invite[2]) < CALL_FRESH) ? (int) invite[0] : 0;
			final boolean due = _test != null ? _world.peak() >= PhantomOutcastModel.FRIEND_FROM : _world.lastDue();
			if (due && (_test == null) && callable(true, now))
			{
				_lastWait += CONTROL_GAP;
			}
			// Живой и так у ворот — сразу. Нет — сперва его позовёт прохожий; не нашёл — сцена начнётся сама.
			if ((_world.fate() == Friend.WITH) && due && ((_test != null) || ((guest != 0) && (invite[1] != 0)) || (_lastWait > LAST_CALL) || PhantomNear.watched(gate(), CALL_NEAR)) && last(me, residents, guest, now))
			{
				return;
			}
			if ((guest != 0) && (invite[1] == 0))
			{
				beg(me, residents, guest, now);
				return;
			}
			if ((_test != null) && !_test.beg)
			{
				if (_world.peak() >= PhantomOutcastModel.FRIEND_FROM)
				{
					// Самопроверке ждать занятых некогда: выбрать других.
					_world.friend("");
					_world.chief("");
				}
				return;
			}
			final boolean watched = PhantomNear.watched(gate(), GATE_NEAR);
			if ((_test != null) || (now >= _nextBeg) || (watched && ((now - _lastBeg) > BEG_GAP_SEEN)))
			{
				beg(me, residents, 0, now);
				return;
			}
		}
		for (Player live : lives)
		{
			if ((_test == null) && bond(live).visitDue() && visitable(live, me))
			{
				final Bond bond = bond(live);
				synchronized (bond)
				{
					bond.visited();
				}
				save(live, bond);
				final Scene visit = new Scene(Kind.VISIT, live.getObjectId(), null, now + VISIT_TIME);
				visit.actors.put(me.getObjectId(), new Actor(Role.SELF, now));
				_scene = visit;
				LOGGER.info(getClass().getSimpleName() + ": VISIT to " + live.getName() + ".");
				return;
			}
		}
	}

	/** Живого позвали, а обидчиков у ворот не осталось: разошлись или заняты. Придут другие. */
	private void recruit(Player me, Scene scene, List<Player> residents, long now)
	{
		if ((scene.called == 0) || (scene.kind != Kind.BEG) || scene.actors.values().stream().anyMatch(actor -> (actor.role == Role.EVIL) && !actor.leaving))
		{
			return;
		}
		final List<Player> evil = pick(residents, me, Attitude.EVIL, now);
		evil.removeIf(player -> scene.actors.containsKey(player.getObjectId()));
		for (Player player : evil.subList(0, Math.min(evil.size(), Rnd.get(1, EVIL_MAX))))
		{
			scene.actors.put(player.getObjectId(), new Actor(Role.EVIL, Long.MAX_VALUE));
		}
	}

	/** Позванный подошёл или ждать его больше нечего: злые выходят. */
	private void release(Scene scene, long now)
	{
		if (scene.called == 0)
		{
			return;
		}
		final Player guest = World.getPlayer(scene.called);
		final boolean here = (guest != null) && (guest.getInstanceId() == 0) && (guest.calculateDistance2D(scene.place) < CALL_NEAR);
		if (!here && (now < scene.hold))
		{
			return;
		}
		if (scene.kind == Kind.LAST)
		{
			// Без друга и главного обидчика играть нечего: подождать их, а не вышло — отложить, живому расскажут ещё раз.
			final Player friend = online(_world.friend());
			final Player chief = online(_world.chief());
			if ((friend == null) || (chief == null) || busy(friend) || busy(chief))
			{
				if (now >= (scene.hold + CHIEF_WAIT))
				{
					if (guest != null)
					{
						synchronized (bond(guest))
						{
							bond(guest).recall();
						}
					}
					_lastWait = 0;
					scene.called = 0;
					scene.until = now;
				}
				return;
			}
		}
		scene.called = 0;
		int turn = 0;
		for (Actor actor : scene.actors.values())
		{
			if (actor.from == Long.MAX_VALUE)
			{
				actor.from = now + 8000 + (turn++ * 6000L);
			}
			// Кто уже стоял и дразнил, начинает сначала: живой только подошёл.
			actor.said = Math.min(actor.said, 1);
		}
		scene.until = now + (scene.kind == Kind.LAST ? LAST_TIME : Rnd.get(BEG_MIN, BEG_MAX));
	}

	/** @return сцену у ворот можно начать прямо сейчас: он свободен, а для друга — свободны ещё и друг с обидчиком */
	boolean callable(boolean last, long now)
	{
		final Player me = _child == null ? null : PhantomManager.getInstance().getPhantom(_child);
		if ((_scene != null) || (me == null) || (_test != null) || (now < (_bornAt + 300000)) || !PhantomHunterManager.getInstance().outcastFree(me, now) || busy(me) || PhantomTrade.getInstance().holds(me))
		{
			return false;
		}
		final Player friend = last ? online(_world.friend()) : null;
		final Player chief = last ? online(_world.chief()) : null;
		return !last || ((friend != null) && (chief != null) && ready(friend, now) && ready(chief, now));
	}

	/**
	 * Прохожий хочет позвать живого к воротам.
	 * @param last к его другу, а не просто посмотреть
	 * @return он там есть или сейчас придёт
	 */
	boolean invites(int live, boolean last, long now)
	{
		final Scene scene = _scene;
		if (!last && (scene != null) && (scene.kind == Kind.BEG))
		{
			// Он уже у ворот: кто там есть, задержится, пока живой дойдёт, а разошлись — придут другие ({@link #recruit}).
			scene.hold = now + CALL_WAIT;
			scene.until = Math.max(scene.until, scene.hold + BEG_MIN);
			scene.called = live;
			return true;
		}
		if (!callable(last, now))
		{
			return false;
		}
		_invite = new long[]
		{
			live,
			last ? 1 : 0,
			now
		};
		return true;
	}

	/**
	 * Прохожий рассказал: его можно расспросить, а мозги знают, что говорил он сам.
	 * @param act чья это новость: пока он говорил, акт мог смениться
	 * @param called к воротам позвали, и туда уже идут
	 */
	void told(Player teller, Player live, PhantomOutcastModel.Story story, Act act, boolean called, long now)
	{
		final Bond bond = bond(live);
		synchronized (bond)
		{
			bond.tell(story, act, called);
		}
		save(live, bond);
		_tellers.add(teller.getName());
		_told.put(live.getObjectId(), new long[]
		{
			teller.getObjectId(),
			now
		});
		PhantomSaid.did(teller, live, "ты подошёл(ла) к " + live.getName() + " и рассказал(а) про орка, который просил адену у ворот Глудио");
		LOGGER.info(getClass().getSimpleName() + ": " + teller.getName() + " tells " + live.getName() + " " + story + ": " + bond.encode() + ".");
	}

	String name()
	{
		return _child != null ? _child.getName() : PhantomData.getInstance().getReaper().getName();
	}

	/** Где он сейчас качается; {@code null} — в дороге, в городе или его нет. */
	String spot()
	{
		final Player me = (_scene != null) || (_child == null) ? null : PhantomManager.getInstance().getPhantom(_child);
		final HuntSpotData.HuntSpot spot = me == null ? null : PhantomHunterManager.getInstance().huntSpot(me);
		if (spot == null)
		{
			return null;
		}
		final int side = spot.name.indexOf(" · ");
		final String town = MapRegionData.getInstance().getClosestTownName(me);
		return PhantomSpeech.en() ? (side < 0 ? spot.name : spot.name.substring(0, side)) + ", closest to " + town : spot.name + ", ближе всего " + town;
	}

	/** Живой видит, как его травят: детство кончится не раньше, чем это увидят. */
	private void watched(Scene scene, Player me)
	{
		if (scene.seen)
		{
			return;
		}
		for (Player player : World.getPlayers())
		{
			if (counts(player) && (player.getInstanceId() == me.getInstanceId()) && (player.calculateDistance3D(me) <= HEAR))
			{
				scene.seen = true;
				_world.saw();
				save();
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " sees it, " + _world.seen() + " scenes so far.");
				return;
			}
		}
	}

	/** Пока он просит милостыню, подойдёт и в городе, к живому любого уровня: на чужой спот новичок не дойдёт. */
	private boolean visitable(Player live, Player me)
	{
		final boolean town = live.isInsideZone(ZoneId.PEACE);
		return !live.isDead() && (live.getInstanceId() == 0) && (!town || (_world.act() == Act.BEGGAR)) && !live.isInsideZone(ZoneId.SIEGE) && !live.isInStoreMode() && !live.isInOlympiadMode() && !live.inObserverMode() && !live.isInDuel() && !live.isOnEvent()
			&& (town || (Math.abs(live.getLevel() - me.getLevel()) <= VISIT_LEVELS));
	}

	/** @param guest кого позвал прохожий: злые ждут его; 0 — никого */
	private void beg(Player me, List<Player> residents, int guest, long now)
	{
		final boolean test = _test != null;
		_lastBeg = now;
		final Scene scene = new Scene(Kind.BEG, 0, gate(), now + (test ? 150000 : (guest == 0 ? 0 : CALL_WAIT) + Rnd.get(BEG_MIN, BEG_MAX)));
		scene.called = guest;
		scene.hold = now + CALL_WAIT;
		scene.actors.put(me.getObjectId(), new Actor(Role.SELF, now));
		final List<Player> evil = pick(residents, me, Attitude.EVIL, now);
		for (Player player : evil.subList(0, Math.min(evil.size(), test ? EVIL_MAX : Rnd.get(1, EVIL_MAX))))
		{
			scene.actors.put(player.getObjectId(), new Actor(Role.EVIL, guest != 0 ? Long.MAX_VALUE : now + (test ? 5000 : Rnd.get(60000L, 180000L))));
		}
		final Player friend = resident(residents, _world.friend());
		if ((friend != null) && (_world.fate() != Friend.DEAD) && free(friend, now) && (test || Rnd.nextBoolean()))
		{
			scene.actors.put(friend.getObjectId(), new Actor(Role.FRIEND, now + (test ? 0 : 30000)));
		}
		final List<Player> kind = pick(residents, me, Attitude.KIND, now);
		if (!kind.isEmpty() && (test || (Rnd.get(100) < KIND_CHANCE)))
		{
			scene.actors.put(kind.get(0).getObjectId(), new Actor(Role.KIND, guest != 0 ? Long.MAX_VALUE : now + (test ? 5000 : 200000)));
		}
		_scene = scene;
		LOGGER.info(getClass().getSimpleName() + ": BEG at " + scene.place + ", " + (scene.actors.size() - 1) + " come.");
	}

	/**
	 * Злые приходят за другом.
	 * @param guest кого позвал прохожий: они ждут его; 0 — никого
	 * @return сцена началась
	 */
	private boolean last(Player me, List<Player> residents, int guest, long now)
	{
		final Player friend = resident(residents, _world.friend());
		final Player chief = resident(residents, _world.chief());
		if ((friend == null) || (chief == null) || !ready(friend, now) || !ready(chief, now))
		{
			return false;
		}
		final Scene scene = new Scene(Kind.LAST, 0, gate(), now + (guest == 0 ? 0 : CALL_WAIT) + LAST_TIME);
		scene.called = guest;
		scene.hold = now + CALL_WAIT;
		final long from = guest == 0 ? now + 10000 : Long.MAX_VALUE;
		scene.actors.put(me.getObjectId(), new Actor(Role.SELF, now));
		scene.actors.put(friend.getObjectId(), new Actor(Role.FRIEND, now));
		scene.actors.put(chief.getObjectId(), new Actor(Role.EVIL, from));
		for (Player player : pick(residents, me, Attitude.EVIL, now))
		{
			if ((player != chief) && (scene.actors.size() < 5))
			{
				scene.actors.put(player.getObjectId(), new Actor(Role.EVIL, from));
			}
		}
		_scene = scene;
		LOGGER.info(getClass().getSimpleName() + ": LAST at " + scene.place + ": " + chief.getName() + " comes for " + friend.getName() + ".");
		return true;
	}

	static Player resident(List<Player> residents, String name)
	{
		for (Player player : residents)
		{
			if (player.getName().equals(name))
			{
				return player;
			}
		}
		return null;
	}

	/** {@code World.getPlayer(String)} за тем, кого нет в мире, идёт в базу. */
	static Player online(String name)
	{
		for (Player player : World.getPlayers())
		{
			if (player.getName().equals(name))
			{
				return player;
			}
		}
		return null;
	}

	private static boolean free(Player player, long now)
	{
		return !player.isInCombat() && ready(player, now);
	}

	/** Дел, которых не бросают, нет; бой с мобом доведёт сам. */
	static boolean ready(Player player, long now)
	{
		return !busy(player) && (player.getInstanceId() == 0) && !PhantomNear.getInstance().isTestPlayer(player) && PhantomHunterManager.getInstance().festive(player, now);
	}

	/** Кто придёт: кто уже приходил — охотнее, дальше — ближе по уровню. Друга и живого самопроверки не звать. */
	List<Player> pick(List<Player> residents, Player me, Attitude attitude, long now)
	{
		final Map<String, Integer> known = attitude == Attitude.EVIL ? _foes : _kind;
		final List<Player> result = new ArrayList<>();
		for (Player player : residents)
		{
			if ((attitude(player) == attitude) && !player.getName().equals(_world.friend()) && free(player, now))
			{
				result.add(player);
			}
		}
		Collections.shuffle(result);
		result.sort(Comparator.comparingInt(player -> Math.abs(player.getLevel() - me.getLevel()) - (known.containsKey(player.getName()) ? 6 : 0)));
		return result;
	}

	/** @return точка у ворот: по геодате и вне мирной зоны; не нашлась — первые ворота */
	private static Location gate()
	{
		for (Location gate : GATES)
		{
			final int z = GeoEngine.getInstance().getHeight(gate.getX(), gate.getY(), gate.getZ());
			if (Math.abs(z - gate.getZ()) < 150)
			{
				return new Location(gate.getX(), gate.getY(), z);
			}
		}
		return GATES[0];
	}

	static boolean busy(Player player)
	{
		return player.isDead() || player.isInParty() || player.isInStoreMode() || player.isTeleporting() || player.isInDuel() || player.isOnEvent() || player.isInOlympiadMode() || (PhantomRaid.getInstance().raidOf(player) != null);
	}

	/**
	 * Тик участника сцены, из {@code PhantomHunterManager.think}.
	 * @param called позвали в пати, гонится за проклятым оружием или дерётся: это важнее
	 */
	PhantomEvents.Drive drive(Player player, long now, boolean called)
	{
		final PhantomEvents.Drive tale = _tales.drive(this, player, now, called);
		if (tale != PhantomEvents.Drive.NONE)
		{
			return tale;
		}
		if (_world.act() == Act.REAPER)
		{
			return PhantomTrial.getInstance().drive(player, now, called);
		}
		final Test test = _test;
		if ((test != null) && (player.getObjectId() == test.live))
		{
			stopHunting(player);
			if ((test.step == 6) && (_scene != null) && (_scene.kind == Kind.LAST) && (_scene.hitter != 0))
			{
				heard(player, "не трогайте его");
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		final Scene scene = _scene;
		final int id = player.getObjectId();
		final Actor actor = scene == null ? null : scene.actors.get(id);
		if (actor == null)
		{
			return PhantomEvents.Drive.NONE;
		}
		final Player live = scene.live == 0 ? null : World.getPlayer(scene.live);
		final boolean over = (now >= scene.until) || actor.leaving || ((scene.live != 0) && ((live == null) || !visitable(live, player)));
		final boolean busy = called || busy(player);
		// Ждёт позванного и живёт своей жизнью: умер, сел в лавку — ещё успеет освободиться.
		if (!over && (now < actor.from))
		{
			return PhantomEvents.Drive.NONE;
		}
		if (over || busy)
		{
			// Убили между тиками, и его тик раньше, чем у обидчика: отметить здесь, иначе он сойдёт за спасённого.
			if ((id == scene.victim) && scene.kills && player.isDead())
			{
				scene.killed = true;
			}
			scene.actors.remove(id, actor);
			if (scene.hitter == id)
			{
				scene.hitter = 0;
				stop(player);
			}
			return actor.came && !busy ? PhantomEvents.Drive.DONE : PhantomEvents.Drive.NONE;
		}
		// Открыл обмен с живым: стоит.
		if (PhantomTrade.getInstance().holds(player))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		// Пока бьёт, на своё место его не тянуть.
		if ((scene.hitter == id) && strike(player, scene, now))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		if (!actor.came && player.isInCombat())
		{
			if (actor.fight == 0)
			{
				actor.fight = now;
			}
			if ((now - actor.fight) < (test == null ? FIGHT_GRACE : 10000))
			{
				return PhantomEvents.Drive.NONE;
			}
		}
		// Мобы на споте живого его не щадят: отбивается, как умеет.
		if ((scene.kind == Kind.VISIT) && (PhantomDuel.attacker(player) != null))
		{
			if (!player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().startAutoPlay(player);
			}
		}
		else
		{
			stopHunting(player);
			if (!move(player, actor, live == null ? scene.place : live.getLocation(), now))
			{
				return PhantomEvents.Drive.FIGHTS;
			}
		}
		if ((actor.role == Role.SELF) && (now >= scene.nextLine))
		{
			scene.nextLine = now + (test != null ? 3000 : scene.kind == Kind.LAST ? 7000 : Rnd.get(18000, 35000));
			if (scene.kind == Kind.LAST)
			{
				playLast(player, scene, now);
			}
			else if (scene.kind == Kind.VISIT)
			{
				playVisit(player, live, scene, now);
			}
			else
			{
				playBeg(player, scene, now);
			}
		}
		return PhantomEvents.Drive.FIGHTS;
	}

	/** @return на месте */
	static boolean move(Player player, Actor actor, Location at, long now)
	{
		final int id = player.getObjectId();
		final double distance = player.calculateDistance2D(at);
		if (!actor.came || (distance > FAR))
		{
			actor.came = true;
			actor.bestAt = now;
			if (distance > FAR)
			{
				player.getAI().setIntentionActive();
				player.teleToLocation(arrival(at, id), true);
				return false;
			}
		}
		final double angle = (Math.floorMod(id, 12) * Math.PI) / 6;
		final int ring = actor.role == Role.SELF ? 60 : 110 + (Math.floorMod(id, 3) * 40);
		final Location place = new Location(at.getX() + (int) (Math.cos(angle) * ring), at.getY() + (int) (Math.sin(angle) * ring), at.getZ());
		final double gap = player.calculateDistance2D(place);
		if (gap <= 200)
		{
			actor.best = Double.MAX_VALUE;
			actor.bestAt = now;
			return true;
		}
		if (gap < (actor.best - 100))
		{
			actor.best = gap;
			actor.bestAt = now;
		}
		else if (((now - actor.bestAt) > LOST) && !actor.patient)
		{
			// Другой этаж, стена: появиться рядом.
			actor.best = Double.MAX_VALUE;
			actor.bestAt = now;
			player.getAI().setIntentionActive();
			player.teleToLocation(new Location(at.getX() + Rnd.get(-60, 60), at.getY() + Rnd.get(-60, 60), at.getZ()), true);
			return false;
		}
		if (player.isSitting())
		{
			player.standUp();
		}
		else if (!player.isMoving())
		{
			player.setRunning();
			PhantomHunterManager.runTo(player, place);
		}
		return false;
	}

	/** Откуда подбежит: в стороне, где есть прямая дорога. */
	private static Location arrival(Location at, int id)
	{
		for (int range : new int[]
		{
			RUN_FROM,
			900,
			400
		})
		{
			for (int i = 0; i < 8; i++)
			{
				final double angle = ((Math.floorMod(id, 8) + i) * Math.PI) / 4;
				final int x = at.getX() + (int) (Math.cos(angle) * range);
				final int y = at.getY() + (int) (Math.sin(angle) * range);
				final int z = GeoEngine.getInstance().getHeight(x, y, at.getZ());
				if ((Math.abs(z - at.getZ()) < 300) && PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), x, y, z, at.getX(), at.getY(), at.getZ(), 0))
				{
					return new Location(x, y, z);
				}
			}
		}
		return new Location(at.getX() + Rnd.get(-60, 60), at.getY() + Rnd.get(-60, 60), at.getZ());
	}

	static void stopHunting(Player player)
	{
		if (player.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
		}
	}

	static void stop(Player player)
	{
		player.abortAttack();
		player.setTarget(null);
		player.getAI().setIntentionActive();
	}

	/** Занят в сцене или встрече, пусть ещё и не дошёл до неё: ни дуэль, ни пачка, ни караван его не берут. */
	boolean plays(Player player)
	{
		final Scene scene = _scene;
		return ((scene != null) && scene.actors.containsKey(player.getObjectId())) || _tales.plays(player) || PhantomTrial.getInstance().plays(player);
	}

	/** На сцене бьют насмерть его, или бьёт он. Сдача — не повод уйти: иначе друг «спасается» сам, без заступника. */
	boolean doomed(Player player)
	{
		final Scene scene = _scene;
		return (scene != null) && scene.kills && !scene.defended && (scene.hitter != 0) && ((scene.hitter == player.getObjectId()) || (scene.victim == player.getObjectId()));
	}

	/** Обидчик бьёт. @return ещё бьёт */
	private static boolean strike(Player hitter, Scene scene, long now)
	{
		final Player victim = World.getPlayer(scene.victim);
		if (scene.defended || (victim == null) || victim.isDead() || victim.isInsideZone(ZoneId.PEACE) || (now >= scene.hitUntil) || (!scene.kills && (victim.getCurrentHp() < (victim.getMaxHp() * HIT_HP))))
		{
			// Время вышло, а убить обещано и никто не вступился: добивает.
			if (scene.kills && !scene.defended && (victim != null) && !victim.isDead() && (now >= scene.hitUntil) && (hitter.calculateDistance3D(victim) < 400))
			{
				victim.doDie(hitter);
			}
			scene.killed |= scene.kills && (victim != null) && victim.isDead();
			scene.hitter = 0;
			stop(hitter);
			return false;
		}
		if (hitter.getTarget() != victim)
		{
			hitter.setTarget(victim);
		}
		if (!hitter.isAttackingNow() && !hitter.isMoving())
		{
			hitter.setRunning();
			hitter.getAI().setIntentionAttack(victim);
		}
		return true;
	}

	private void playBeg(Player me, Scene scene, long now)
	{
		scene.lines++;
		final Player evil = scene.actor(Role.EVIL);
		if (evil == null)
		{
			ask(me, scene, now, (scene.lines % 3) == 0 ? QUESTION_LINES : BEG_LINES);
			gesture(me, SORROW);
			return;
		}
		watched(scene, me);
		final List<Player> here = new ArrayList<>();
		for (Map.Entry<Integer, Actor> entry : scene.actors.entrySet())
		{
			final Player player = entry.getValue().role != Role.SELF ? World.getPlayer(entry.getKey()) : null;
			if ((player != null) && entry.getValue().came && !entry.getValue().leaving && (player.calculateDistance2D(me) < HEAR))
			{
				here.add(player);
			}
		}
		here.sort(Comparator.comparingInt(player -> scene.actors.containsKey(player.getObjectId()) ? scene.actors.get(player.getObjectId()).said : 0));
		if (here.isEmpty() || ((scene.lines % 3) == 0))
		{
			say(me, HURT_LINES);
			gesture(me, SORROW);
			return;
		}
		final Player speaker = here.get(0);
		final Actor actor = scene.actors.get(speaker.getObjectId());
		if (actor == null)
		{
			return;
		}
		actor.said++;
		switch (actor.role)
		{
			case EVIL:
			{
				if (actor.said == 1)
				{
					_foes.merge(speaker.getName(), 1, Integer::sum);
					save();
				}
				if (!scene.hit && (_test == null) && (actor.said > 1) && ((speaker.getLevel() - me.getLevel()) <= HIT_LEVELS))
				{
					// Один бросок на сцену: чаще обходится словами.
					scene.hit = true;
					if (Rnd.get(100) < HIT_CHANCE)
					{
						hit(scene, speaker, me, Rnd.get(100) < KILL_CHANCE, now);
						say(speaker, HIT_LINES);
						return;
					}
				}
				say(speaker, MOCK_LINES);
				gesture(speaker, LAUGH);
				// Надоело: расходятся.
				actor.leaving = (actor.said >= 4) && (_test == null) && (scene.called == 0);
				break;
			}
			case KIND:
			{
				if (actor.said == 1)
				{
					_kind.merge(speaker.getName(), 1, Integer::sum);
					save();
				}
				say(speaker, PITY_LINES);
				break;
			}
			default:
			{
				say(speaker, FRIEND_LINES);
				break;
			}
		}
	}

	private static void hit(Scene scene, Player hitter, Player victim, boolean kills, long now)
	{
		scene.victim = victim.getObjectId();
		scene.kills = kills;
		scene.hitUntil = now + (kills ? KILL_TIME : HIT_TIME);
		scene.hitter = hitter.getObjectId();
	}

	/** Его друга убивают у него на глазах; вступился живой — не убивают. */
	private void playLast(Player me, Scene scene, long now)
	{
		final Player friend = online(_world.friend());
		final Player chief = online(_world.chief());
		if (scene.killed)
		{
			if (_world.fate() == Friend.WITH)
			{
				_world.fate(Friend.DEAD);
				_foes.merge(_world.chief(), 5, Integer::sum);
				save();
				LOGGER.info(getClass().getSimpleName() + ": " + _world.friend() + " is killed by " + _world.chief() + "; defended before: " + _world.defended() + ".");
				if (chief != null)
				{
					say(chief, DONE_LINES);
				}
				rumor(FRIEND_RUMORS, _world.friend(), now);
				scene.until = Math.min(scene.until, now + 30000);
				return;
			}
			say(me, VOW_LINES);
			gesture(me, SORROW);
			return;
		}
		if (scene.defended || (friend == null) || (chief == null) || !scene.actors.containsKey(friend.getObjectId()) || !scene.actors.containsKey(chief.getObjectId()))
		{
			if ((scene.hit || scene.defended) && (_world.fate() == Friend.WITH))
			{
				// Главного увели или остановили: друг жив, второй раз за ним не придут.
				_world.fate(Friend.SAVED);
				save();
				LOGGER.info(getClass().getSimpleName() + ": " + _world.friend() + " is saved.");
			}
			scene.until = Math.min(scene.until, now + 10000);
			return;
		}
		if (!scene.actors.get(friend.getObjectId()).came || !scene.actors.get(chief.getObjectId()).came || (chief.calculateDistance2D(friend) > HEAR))
		{
			return;
		}
		watched(scene, me);
		switch (scene.lines++)
		{
			case 0, 2 -> say(chief, MOCK_LINES);
			case 1 -> say(me, HURT_LINES);
			case 3, 5 -> say(friend, FRIEND_LAST_LINES);
			case 4 -> say(chief, CHIEF_LINES);
			default ->
			{
				if (!scene.hit)
				{
					scene.hit = true;
					say(chief, HIT_LINES);
					hit(scene, chief, friend, true, now);
				}
				else if (Rnd.get(3) == 0)
				{
					say(me, HURT_LINES);
				}
			}
		}
	}

	private void playVisit(Player me, Player live, Scene scene, long now)
	{
		scene.lines++;
		if (_world.act() == Act.BITTER)
		{
			if (scene.lines <= 2)
			{
				say(me, BITTER_VISIT_LINES);
			}
			return;
		}
		ask(me, scene, now, (scene.lines % 3) == 2 ? QUESTION_LINES : VISIT_LINES);
		// Напарник живого фыркает.
		if (!scene.mates && (scene.lines >= 2) && live.isInParty())
		{
			for (Player mate : live.getParty().getMembers())
			{
				if (PhantomManager.getInstance().isPhantom(mate) && !mate.isDead())
				{
					scene.mates = true;
					PhantomCompanionManager.partySay(mate, PhantomSpeech.line(MATE_LINES[Rnd.get(MATE_LINES.length)]));
					break;
				}
			}
		}
	}

	private static void ask(Player me, Scene scene, long now, String[] lines)
	{
		if (lines == QUESTION_LINES)
		{
			scene.asked = now;
		}
		say(me, lines);
	}

	static void say(Player player, String[] lines)
	{
		PhantomChat.getInstance().hunterSay(player, PhantomSpeech.line(lines[Rnd.get(lines.length)]), "outcast");
	}

	static void whisper(Player from, Player to, String[] lines)
	{
		if (to.isOnline())
		{
			to.sendPacket(new CreatureSay(from, ChatType.WHISPER, from.getName(), PhantomSpeech.line(lines[Rnd.get(lines.length)])));
		}
	}

	static void gesture(Player player, int action)
	{
		if (!player.isMoving() && !player.isCastingNow() && !player.isSitting() && !player.isDead())
		{
			player.broadcastPacket(new SocialAction(player.getObjectId(), action));
		}
	}

	// ---------- Поступки живых ----------

	private void good(Player live, Player me)
	{
		final Bond bond = bond(live);
		final boolean counted;
		synchronized (bond)
		{
			counted = bond.good(day());
		}
		save(live, bond);
		if (counted)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " is good to him: " + bond.encode() + ".");
			if ((bond.good() == 1) || (Rnd.get(100) < 40))
			{
				whisper(me, live, _world.act() == Act.BITTER ? BITTER_THANKS_LINES : THANKS_LINES);
			}
		}
	}

	private void harm(Player live, int weight, boolean words)
	{
		final Bond bond = bond(live);
		final boolean counted;
		synchronized (bond)
		{
			counted = bond.harm(day(), weight, words);
		}
		if (counted)
		{
			save(live, bond);
			LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " wrongs him: " + bond.encode() + ".");
		}
	}

	/** Поступок по отношению к нему ({@link PhantomRelations#record}): тот же счёт событий, что у всех охотников. */
	void deed(Player hunter, Player live, PhantomRelations.Kind kind)
	{
		if (!child(hunter) || !counts(live))
		{
			return;
		}
		switch (kind)
		{
			case HEALED, REVIVED, SAVED, HUNTED, BUFFED -> good(live, hunter);
			case KILLED -> harm(live, 2, false);
			case ATTACKED -> harm(live, 1, false);
			default ->
			{
				// Остальное на его счёт не идёт; подарок — в gift.
			}
		}
	}

	/** Подарок через обмен: доброе дело, а адена запоминается вся. */
	void gift(Player hunter, Player live, long adena)
	{
		if (child(hunter) && counts(live))
		{
			final Bond bond = bond(live);
			synchronized (bond)
			{
				bond.gave(adena);
			}
			good(live, hunter);
		}
	}

	/** Взял в пати: доброе дело дня. */
	private void partied(Player me)
	{
		if (me.isInParty())
		{
			for (Player member : me.getParty().getMembers())
			{
				if (counts(member))
				{
					good(member, me);
				}
			}
		}
	}

	private void stand(Player live, Scene scene, Player me)
	{
		synchronized (scene)
		{
			if (scene.defended)
			{
				return;
			}
			scene.defended = true;
		}
		// Удары прекращаются сразу. Кто бил и насмерть ли, не стирать: это закроет его тик и честно отметит, если уже поздно.
		final Player hitter = World.getPlayer(scene.hitter);
		if (hitter != null)
		{
			stop(hitter);
		}
		final Bond bond = bond(live);
		synchronized (bond)
		{
			bond.stand(day());
		}
		save(live, bond);
		_world.defend();
		save();
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " stands up for him: " + bond.encode() + ".");
		boolean answered = false;
		for (Map.Entry<Integer, Actor> entry : scene.actors.entrySet())
		{
			final Player player = entry.getValue().came ? World.getPlayer(entry.getKey()) : null;
			if ((player == null) || (entry.getValue().role == Role.SELF))
			{
				continue;
			}
			if (entry.getValue().role == Role.EVIL)
			{
				if (!answered)
				{
					answered = true;
					say(player, CAUGHT_LINES);
				}
				PhantomRelations.getInstance().record(player, live, PhantomRelations.Kind.INSULTED);
				ThreadPool.schedule(() -> entry.getValue().leaving = true, Rnd.get(4000, 9000));
			}
			else
			{
				ThreadPool.schedule(() -> say(player, RESPECT_LINES), Rnd.get(3000, 7000));
			}
		}
		ThreadPool.schedule(() -> whisper(me, live, THANKS_LINES), 8000);
	}

	/** Сцена, где его травят прямо сейчас, а живой рядом. */
	private Scene bullied(Player live)
	{
		final Scene scene = _scene;
		if ((scene == null) || scene.defended || (scene.kind == Kind.VISIT) || !counts(live))
		{
			return null;
		}
		final Player evil = scene.actor(Role.EVIL);
		return (evil != null) && (evil.getInstanceId() == live.getInstanceId()) && (evil.calculateDistance3D(live) <= HEAR) ? scene : null;
	}

	/**
	 * Живой сказал вслух рядом ({@code PhantomChat.onGeneralChat}).
	 * @return это было ему или о нём, другим пешкам отвечать незачем
	 */
	boolean heard(Player live, String text)
	{
		if (_world.act() == Act.REAPER)
		{
			return counts(live) && PhantomTrial.getInstance().heard(live, text, null);
		}
		final Scene scene = _scene;
		if ((scene == null) || !counts(live))
		{
			return false;
		}
		final Player me = scene.actor(Role.SELF);
		if ((me == null) || (me.getInstanceId() != live.getInstanceId()) || (me.calculateDistance3D(live) > HEAR))
		{
			return false;
		}
		final boolean defends = PhantomOutcastModel.defends(text);
		final boolean insults = PhantomOutcastModel.insults(text);
		final PhantomOutcastModel.To to = PhantomOutcastModel.to(text);
		if ((defends || insults) && (to == PhantomOutcastModel.To.DOUBT))
		{
			return true;
		}
		// Обидчики уже уходят, а он договаривает им вслед: тоже не ему.
		final boolean crowd = scene.actors.values().stream().anyMatch(actor -> (actor.role == Role.EVIL) && actor.came);
		if ((to == PhantomOutcastModel.To.HIM) ? defends || insults : insults && !crowd)
		{
			harm(live, 1, true);
			say(me, HURT_LINES);
			return true;
		}
		if (defends && (bullied(live) != null))
		{
			stand(live, scene, me);
			return true;
		}
		// Ругается с обидчиками: не зло, но и не заступничество.
		if (insults)
		{
			return true;
		}
		if ((scene.asked > 0) && ((System.currentTimeMillis() - scene.asked) < QUESTION) && PhantomOutcastModel.advice(text))
		{
			scene.asked = 0;
			good(live, me);
			return true;
		}
		return false;
	}

	/**
	 * Удар по охотнику ({@code PhantomHunterManager.onDamaged}).
	 * @return удар по сцене: он и его друг сдачи не дают
	 */
	boolean struck(Player hunter, Player enemy)
	{
		if (_world.act() == Act.REAPER)
		{
			return (enemy != null) && PhantomTrial.getInstance().struck(hunter, enemy);
		}
		final Scene scene = _scene;
		if ((scene == null) || (enemy == null))
		{
			return false;
		}
		if (hunter.getObjectId() == scene.victim)
		{
			final Actor by = scene.actors.get(enemy.getObjectId());
			// Не насмерть: остановить сразу после удара, следующий тик может опоздать.
			if (!scene.kills && (enemy.getObjectId() == scene.hitter) && (hunter.getCurrentHp() < (hunter.getMaxHp() * HIT_HP)))
			{
				scene.hitUntil = 0;
				stop(enemy);
			}
			return (by != null) && (by.role == Role.EVIL);
		}
		final Actor actor = scene.actors.get(hunter.getObjectId());
		final Player me = scene.actor(Role.SELF);
		if ((actor != null) && (actor.role == Role.EVIL) && (me != null) && (bullied(enemy) != null))
		{
			stand(enemy, scene, me);
		}
		return false;
	}

	/** Отвечает сам: мозги знают его взрослым, поэтому акт уходит в запросе; без них — заготовка. */
	void talk(Player speaker, Player me, String channel, String text)
	{
		if (counts(speaker) && PhantomOutcastModel.wrongs(text))
		{
			harm(speaker, 1, true);
		}
		final Scene scene = _scene;
		if ((scene != null) && counts(speaker) && (scene.asked > 0) && ((System.currentTimeMillis() - scene.asked) < QUESTION) && PhantomOutcastModel.advice(text))
		{
			scene.asked = 0;
			good(speaker, me);
		}
		final String[] lines = _world.act() == Act.BITTER ? BITTER_TALK_LINES : TALK_LINES;
		PhantomThanatos.voice(me, "whisper", speaker, text, 0, reply -> answer(speaker, me, channel, reply), () -> answer(speaker, me, channel, PhantomSpeech.line(lines[Rnd.get(lines.length)])));
	}

	private static void answer(Player speaker, Player me, String channel, String line)
	{
		if ("whisper".equals(channel))
		{
			if (speaker.isOnline())
			{
				speaker.sendPacket(new CreatureSay(me, ChatType.WHISPER, me.getName(), line));
			}
		}
		else if ("party".equals(channel) && me.isInParty())
		{
			PhantomCompanionManager.partySay(me, line);
		}
		else
		{
			PhantomChat.getInstance().hunterSay(me, line, "outcast");
		}
	}

	/** @return отказ на приглашение в пати или {@code null}: после щелчка ни с кем не ходит */
	String refusesParty(Player phantom)
	{
		return child(phantom) && (_world.act() == Act.BITTER) ? PhantomSpeech.line(BITTER_INVITE_LINES[Rnd.get(BITTER_INVITE_LINES.length)]) : null;
	}

	/** Для мозгов: кто он сейчас и кем приходится собеседнику. */
	String stage(Player player)
	{
		final Act act = _world.act();
		if ((act == Act.REAPER) && PhantomTrial.getInstance().calm())
		{
			return PhantomTrial.getInstance().guards() ? "guard" : "tamed";
		}
		return act == Act.BEGGAR ? "beggar" : act == Act.BITTER ? "bitter" : (act != Act.REAPER) || !counts(player) ? "" : switch (bond(player).verdict())
		{
			case FRIEND -> !friendly(player) ? "" : "friend";
			case FOE -> "foe";
			case BETRAYER -> "betrayed";
			default -> "";
		};
	}

	// ---------- Слухи ----------

	void rumor(String[] lines, String name, long now)
	{
		synchronized (_rumors)
		{
			_rumors.add(new Rumor(lines, name, now + RUMOR_LIFE));
		}
	}

	/** Фоновые слухи: пока он растёт, о нём изредка говорят; перед переломом — тревожнее. */
	private void gossip(List<Player> lives, long now)
	{
		if (lives.isEmpty() || (_test != null))
		{
			return;
		}
		if (!_omen && _world.omen())
		{
			_omen = true;
			_nextGossip = 0;
		}
		if (_nextGossip == 0)
		{
			_nextGossip = _omen ? now : now + Rnd.get(GOSSIP_MIN, GOSSIP_MAX);
		}
		if (now < _nextGossip)
		{
			return;
		}
		_nextGossip = now + Rnd.get(GOSSIP_MIN, GOSSIP_MAX);
		// Пока его не травили, говорить не о чем.
		if ((_world.act() != Act.BEGGAR) || !_foes.isEmpty())
		{
			rumor(_omen ? OMEN_RUMORS : _world.act() == Act.BITTER ? BITTER_RUMORS : EARLY_RUMORS, null, now);
		}
	}

	/** Слух доходит до каждого живого криком пешки из его края карты; её потом можно расспросить. */
	private void spread(List<Player> residents, List<Player> lives, long now)
	{
		synchronized (_rumors)
		{
			final Rumor rumor = _rumors.peek();
			if (rumor == null)
			{
				return;
			}
			for (Player live : lives)
			{
				if (rumor.heard.contains(live.getObjectId()))
				{
					continue;
				}
				final int region = MapRegionData.getInstance().getMapRegionLocId(live);
				Player teller = null;
				for (Player player : residents)
				{
					if ((attitude(player) != null) && !player.getName().equals(rumor.name) && !player.getName().equals(_world.chief()) && (player.getInstanceId() == live.getInstanceId()) && ((teller == null) || (player.calculateDistance2D(live) < teller.calculateDistance2D(live))) && ((_test != null) || (MapRegionData.getInstance().getMapRegionLocId(player) == region)))
					{
						teller = player;
					}
				}
				if (teller == null)
				{
					continue;
				}
				final String line = rumor.lines[Rnd.get(rumor.lines.length)];
				PhantomChat.getInstance().hunterAlarm(teller, rumor.name == null ? PhantomSpeech.line(line) : PhantomSpeech.format(line, rumor.name));
				_tellers.add(teller.getName());
				LOGGER.info(getClass().getSimpleName() + ": " + teller.getName() + " spreads a rumor.");
				// Крик слышит весь край: остальным живым оттуда второй раз не нужно.
				for (Player other : lives)
				{
					if (MapRegionData.getInstance().getMapRegionLocId(other) == region)
					{
						rumor.heard.add(other.getObjectId());
						_told.put(other.getObjectId(), new long[]
						{
							teller.getObjectId(),
							now
						});
					}
				}
			}
			if ((now >= rumor.until) || (!lives.isEmpty() && lives.stream().allMatch(live -> rumor.heard.contains(live.getObjectId()))))
			{
				_rumors.poll();
			}
		}
	}

	/**
	 * Спросили о нём. Пешка знает только своё: обидчик оправдывается, добрый жалеет, рассказчик выкладывает по кускам.
	 * @return ответ или {@code null} — спросили не о том
	 */
	String answer(Player speaker, Player phantom, String text)
	{
		if ((_world.act() == Act.NONE) || (attitude(phantom) == null))
		{
			return null;
		}
		final String name = phantom.getName();
		final long[] told = _told.get(speaker.getObjectId());
		final boolean follows = (told != null) && (told[0] == phantom.getObjectId()) && ((System.currentTimeMillis() - told[1]) < TOLD) && PhantomOutcastModel.asksMore(text);
		if (!follows && !PhantomOutcastModel.named(text))
		{
			return null;
		}
		// После перелома о нём знают все: кто истории не застал, ответит обычным разговором.
		final boolean knows = _foes.containsKey(name) || _kind.containsKey(name) || _tellers.contains(name);
		if (!knows && (_world.act() == Act.REAPER))
		{
			return null;
		}
		final int turn = _asked.merge(phantom.getObjectId(), 1, Integer::sum) - 1;
		if (_foes.containsKey(name) && ((turn % 2) == 0))
		{
			final String[] lines = _world.act() == Act.REAPER ? AFRAID_LINES : EXCUSE_LINES;
			return PhantomSpeech.line(lines[Rnd.get(lines.length)]);
		}
		if (_kind.containsKey(name) && ((turn % 2) == 0))
		{
			return PhantomSpeech.line(SORRY_LINES[Rnd.get(SORRY_LINES.length)]);
		}
		if (!knows)
		{
			return PhantomSpeech.line(IGNORANT_LINES[Rnd.get(IGNORANT_LINES.length)]);
		}
		final List<String> facts = facts(name);
		return facts.get(turn % facts.size());
	}

	/** Что известно миру: каждый раз — следующий кусок. */
	private List<String> facts(String teller)
	{
		final List<String> facts = new ArrayList<>();
		final String foe = PhantomOutcastModel.byCount(_foes).stream().filter(name -> !name.equals(teller)).findFirst().orElse(null);
		final String kind = PhantomOutcastModel.byCount(_kind).stream().filter(name -> !name.equals(teller)).findFirst().orElse(null);
		final Act act = _world.act();
		facts.add(PhantomSpeech.format("орк один, ник %s. у ворот Глудио стоял, адену просил", _child != null ? _child.getName() : PhantomData.getInstance().getReaper().getName()));
		final String spot = act == Act.REAPER ? null : spot();
		if (spot != null)
		{
			facts.add(PhantomSpeech.format("сейчас его видели тут: %s", spot));
		}
		if (foe != null)
		{
			facts.add(PhantomSpeech.format("%s его гонял больше всех, спроси у него", foe));
		}
		if ((_world.fate() == Friend.WITH) && !_world.friend().isEmpty())
		{
			facts.add(PhantomSpeech.format("ходит с ним один %s, такой же тихий", _world.friend()));
		}
		else if (_world.fate() == Friend.DEAD)
		{
			facts.add(PhantomSpeech.format("друг у него был, %s. %s его при всех положил", _world.friend(), _world.chief()));
		}
		else if (_world.fate() == Friend.SAVED)
		{
			facts.add(PhantomSpeech.format("за %s тогда вступились, обошлось", _world.friend()));
		}
		if (kind != null)
		{
			facts.add(PhantomSpeech.format("%s его жалел, больше вроде никто", kind));
		}
		facts.add(PhantomSpeech.line(act == Act.BEGGAR ? "у южных ворот Глудио его ищи, там и ноет" : act == Act.BITTER ? "видели его там, где мобы злее. один ходит, ни с кем не говорит" : "где он сейчас, не знаю и знать не хочу. где он, там трупы"));
		return facts;
	}

	// ---------- Взрослый ----------

	Verdict verdict(Player live)
	{
		final Bond bond = bond(live);
		if (bond.verdict() != Verdict.OPEN)
		{
			return bond.verdict();
		}
		synchronized (bond)
		{
			bond.judge();
		}
		save(live, bond);
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " is " + bond.verdict() + " to him: " + bond.encode() + ".");
		return bond.verdict();
	}

	/** Первая встреча после перелома: другу и личному врагу он пишет сам. */
	private void greet(List<Player> lives)
	{
		final Player me = PhantomThanatos.getInstance().get();
		if (me == null)
		{
			return;
		}
		for (Player live : lives)
		{
			final Verdict verdict = verdict(live);
			final Bond bond = bond(live);
			if (!bond.greeted())
			{
				synchronized (bond)
				{
					bond.greet();
				}
				save(live, bond);
				if ((verdict == Verdict.FRIEND) || (verdict == Verdict.FOE))
				{
					whisper(me, live, verdict == Verdict.FRIEND ? FRIEND_GREET_LINES : FOE_GREET_LINES);
				}
			}
		}
	}

	private boolean friendly(Player player)
	{
		return counts(player) && (verdict(player) == Verdict.FRIEND) && PhantomTrial.getInstance().keeps(player);
	}

	/** Кого взрослый не трогает сам: друга, его пати и тех, кто его жалел. */
	boolean spares(Player player)
	{
		if (_world.act() != Act.REAPER)
		{
			return false;
		}
		if (friendly(player) || (PhantomManager.getInstance().isPhantom(player) && (_kind.containsKey(player.getName()) || player.getName().equals(_world.friend()))))
		{
			return true;
		}
		if (player.isInParty())
		{
			for (Player member : player.getParty().getMembers())
			{
				if (friendly(member))
				{
					return true;
				}
			}
		}
		return false;
	}

	/** Из тех, кто рядом, первым — тот, кто его травил; {@code null} — таких нет. */
	Player first(List<Player> victims)
	{
		if (_world.act() == Act.REAPER)
		{
			for (Player player : victims)
			{
				if (PhantomManager.getInstance().isPhantom(player) ? _foes.containsKey(player.getName()) : personal(player))
				{
					return player;
				}
			}
		}
		return null;
	}

	private boolean personal(Player live)
	{
		return counts(live) && ((verdict(live) == Verdict.FOE) || (verdict(live) == Verdict.BETRAYER));
	}

	/** Через сколько он снова выберет этого живого. */
	long gap(Player live, long usual)
	{
		return (_world.act() == Act.REAPER) && personal(live) ? FOE_GAP : usual;
	}

	/**
	 * Взрослого ударил живой. Друг мог задеть в свалке: первые удары прощаются, дальше — предательство, до вайпа.
	 * @param overTime яд и кровотечение: удар был один, а урон приходит каждые несколько секунд
	 * @return сдачи не давать
	 */
	boolean forgives(Player live, Player me, boolean overTime)
	{
		if ((_world.act() != Act.REAPER) || !friendly(live))
		{
			return false;
		}
		if (overTime || PhantomTrial.getInstance().hit(live, me))
		{
			return true;
		}
		final long now = System.currentTimeMillis();
		final long[] stray = _strays.compute(live.getObjectId(), (id, old) -> (old == null) || ((now - old[1]) > STRAY_TIME) ? new long[]
		{
			1,
			now
		} : new long[]
		{
			old[0] + 1,
			old[1]
		});
		if (stray[0] == 1)
		{
			whisper(me, live, STRAY_LINES);
		}
		if (stray[0] <= STRAY_HITS)
		{
			return true;
		}
		final Bond bond = bond(live);
		synchronized (bond)
		{
			bond.betray();
		}
		save(live, bond);
		LOGGER.info(getClass().getSimpleName() + ": " + live.getName() + " betrays him.");
		whisper(me, live, BETRAYED_LINES);
		return false;
	}

	/** Взрослый убил: первый раз и обидчика — слух. */
	void killed(Player victim)
	{
		if (_world.act() != Act.REAPER)
		{
			return;
		}
		PhantomTrial.getInstance().killed(victim);
		final long now = System.currentTimeMillis();
		final boolean first = !_world.killed();
		if (first)
		{
			_world.kill();
			save();
		}
		if (_foes.containsKey(victim.getName()) && ((now - _lastObit) > OBIT_GAP))
		{
			_lastObit = now;
			rumor(OBIT_RUMORS, victim.getName(), now);
		}
		else if (first)
		{
			_lastObit = now;
			rumor(FIRST_RUMORS, victim.getName(), now);
		}
	}

	/** Без мозгов взрослый молчит всем, кроме друга. */
	void answerFriend(Player speaker, Player me)
	{
		final boolean calm = PhantomTrial.getInstance().calm();
		if ((_world.act() == Act.REAPER) && (friendly(speaker) || (calm && counts(speaker))))
		{
			whisper(me, speaker, calm ? CALM_TALK_LINES : FRIEND_TALK_LINES);
		}
	}

	/** Состояние мира и кто его травил — второй проверке ({@link PhantomTrial}). */
	PhantomOutcastModel.World world()
	{
		return _world;
	}

	Map<String, Integer> foes()
	{
		return _foes;
	}

	/** Самопроверка второй проверки: мир, где он уже вырос, а живой ему друг. */
	void grow(Player live, Map<String, Integer> foes, String friend, String chief)
	{
		_scene = null;
		_test = null;
		_world = new PhantomOutcastModel.World("");
		_world.act(Act.REAPER);
		_world.born(1);
		_world.friend(friend);
		_world.chief(chief);
		_foes.clear();
		_foes.putAll(foes);
		_strays.clear();
		final Bond bond = new Bond("");
		for (int day = 1; day <= PhantomOutcastModel.GOOD_DAYS; day++)
		{
			bond.stand(day);
		}
		bond.gave(1000);
		bond.judge();
		bond.greet();
		_bonds.put(live.getObjectId(), bond);
		dress();
		save();
		save(live, bond);
	}

	// ---------- Самопроверка ----------

	private static final class Test
	{
		final int live;
		final long started = System.currentTimeMillis();
		long since = started;
		volatile int step;
		int days;
		int peak = 1;
		boolean beg;
		boolean tale;
		int done;
		int ok;

		Test(int live)
		{
			this.live = live;
		}
	}

	/**
	 * OUTCAST ({@code HuntersSelfTest}, для разработки, только на копии базы): вся первая часть за несколько минут. Его персонаж удаляется и рождается заново, живого играет охотник.
	 * Шаги: рождение с 1-го уровня, сцена у ворот, заступничество, пять дней добрых дел, прохожий, расспросы, спасение друга, его гибель, щелчок, запись и чтение счёта, перелом и выход взрослого.
	 */
	void selfTest(List<Player> residents)
	{
		final long now = System.currentTimeMillis();
		Player live = null;
		for (Player player : residents)
		{
			if ((attitude(player) == Attitude.PLAIN) && free(player, now) && ((live == null) || (player.getLevel() < live.getLevel())))
			{
				live = player;
			}
		}
		if (!PhantomCompat.OUTCAST_STORY || (live == null) || (PhantomData.getInstance().getReaper() == null))
		{
			LOGGER.warning(getClass().getSimpleName() + ": SelfTest OUTCAST: no free hunter or no story here, WRONG.");
			return;
		}
		PhantomThanatos.getInstance().disable();
		PhantomManager.getInstance().despawn(PhantomData.getInstance().getReaper());
		_scene = null;
		_world = new PhantomOutcastModel.World("");
		_world.act(Act.BEGGAR);
		_foes.clear();
		_kind.clear();
		_lastWait = 0;
		_ripeFor = 0;
		_invite = null;
		_omen = false;
		_tellers.clear();
		_told.clear();
		_asked.clear();
		_strays.clear();
		synchronized (_rumors)
		{
			_rumors.clear();
		}
		live.getVariables().set(BOND, "");
		_bonds.remove(live.getObjectId());
		PhantomNear.getInstance().testPlayer(live);
		_test = new Test(live.getObjectId());
		dress();
		save();
		PhantomManager.getInstance().resetHunter(PhantomData.getInstance().getReaper());
		PhantomHunterManager.getInstance().adoptOutcast(_child);
		live.teleToLocation(new Location(gate().getX() + 250, gate().getY(), gate().getZ()), true);
		LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST: " + live.getName() + " plays the live one.");
	}

	private void check(String what, boolean ok)
	{
		_test.done++;
		_test.ok += ok ? 1 : 0;
		LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST: " + what + ": " + (ok ? "ok" : "WRONG") + ".");
	}

	private void testNext(long now)
	{
		_test.step++;
		_test.since = now;
	}

	private void testStep(List<Player> residents, long now)
	{
		final Test test = _test;
		final Player live = World.getPlayer(test.live);
		final boolean late = (now - test.since) > 300000;
		if (live == null)
		{
			LOGGER.warning(getClass().getSimpleName() + ": SelfTest OUTCAST: the live one left, WRONG.");
			test.step = 99;
		}
		final Player me = _child == null ? null : PhantomManager.getInstance().getPhantom(_child);
		switch (test.step)
		{
			case 0 ->
			{
				if ((me != null) || late)
				{
					check("born a plain hunter of level " + (me == null ? 0 : me.getLevel()), (me != null) && (me.getLevel() <= 2) && PhantomRelations.isHunter(me) && PhantomManager.getInstance().isSecret(me) && !PhantomThanatos.is(me));
					test.beg = true;
					testNext(now);
				}
			}
			case 1 ->
			{
				if ((!_foes.isEmpty() && (bullied(live) != null)) || late)
				{
					final boolean consumed = heard(live, "отстаньте от него");
					check("bullied by " + _foes.keySet() + ", stood up", consumed && (bond(live).stood() == 1) && _world.defended());
					test.beg = false;
					if (_scene != null)
					{
						_scene.until = Math.min(_scene.until, now + 15000);
					}
					testNext(now);
				}
			}
			case 2 ->
			{
				for (int i = 0; (i < 5) && (me != null); i++)
				{
					test.days++;
					gift(me, live, 100);
					gift(me, live, 100);
				}
				check("a good deed a day " + bond(live).encode(), (bond(live).good() >= PhantomOutcastModel.GOOD_DAYS) && (bond(live).adena() == 1000));
				testNext(now);
			}
			case 3 ->
			{
				// Прохожий сам находит живого и рассказывает.
				if (!test.tale)
				{
					test.tale = true;
					bond(live).play(PhantomOutcastModel.TALE_FIRST);
				}
				else if ((bond(live).told() > 0) || late)
				{
					check("a passer-by tells about him " + bond(live).encode(), (bond(live).told() == 1) && (_told.get(test.live) != null));
					test.tale = false;
					// Следующий шаг ждёт своего рассказчика, из слуха.
					_told.remove(test.live);
					testNext(now);
				}
			}
			case 4 ->
			{
				rumor(EARLY_RUMORS, null, now);
				testNext(now);
			}
			case 5 ->
			{
				final long[] told = _told.get(test.live);
				if ((told != null) || late)
				{
					final Player teller = told == null ? null : World.getPlayer((int) told[0]);
					final Player foe = _foes.isEmpty() ? null : online(PhantomOutcastModel.byCount(_foes).get(0));
					check("the teller explains: " + (teller == null ? null : answer(live, teller, "а кто он?")), (teller != null) && (answer(live, teller, "где он?") != null) && (answer(live, teller, "привет") == null));
					check("the bully answers: " + (foe == null ? null : answer(live, foe, "что за танатос?")), (foe != null) && (answer(live, foe, "нытика помнишь?") != null));
					test.peak = PhantomOutcastModel.FRIEND_FROM;
					testNext(now);
				}
			}
			case 6 ->
			{
				// Живой вступается, когда друга уже бьют (drive): тот должен уйти живым.
				if (((_world.fate() != Friend.WITH) && (_scene == null)) || late)
				{
					final Player friend = online(_world.friend());
					check("the friend " + _world.friend() + " is saved from " + _world.chief(), (_world.fate() == Friend.SAVED) && (friend != null) && !friend.isDead());
					// Второй раз — без заступника.
					_world.fate(Friend.WITH);
					testNext(now);
				}
			}
			case 7 ->
			{
				if ((_world.fate() != Friend.WITH) || late)
				{
					check("the friend " + _world.friend() + " is killed by " + _world.chief() + ", he waits for the snap", (_world.fate() == Friend.DEAD) && (_world.act() == Act.BEGGAR));
					test.peak = PhantomOutcastModel.SNAP;
					testNext(now);
				}
			}
			case 8 ->
			{
				if ((_world.act() == Act.BITTER) || late)
				{
					check("snapped, no parties", (_world.act() == Act.BITTER) && (me != null) && (refusesParty(me) != null) && _child.isReckless());
					final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
					final Bond stored = new Bond(live.getVariables().getString(BOND, ""));
					check("everything is stored", variables.getString(WORLD, "").equals(_world.encode()) && PhantomOutcastModel.names(variables.getString(FOES, "")).equals(_foes) && (stored.good() == bond(live).good()) && (stored.stood() == bond(live).stood()));
					test.peak = PhantomOutcastModel.BREAK;
					PhantomThanatos.getInstance().arrive();
					testNext(now);
				}
			}
			case 9 ->
			{
				final Player grown = PhantomThanatos.getInstance().get();
				if (((_world.act() == Act.REAPER) && (grown != null) && bond(live).greeted()) || late)
				{
					check("grown up, level " + (grown == null ? 0 : grown.getLevel()) + ", karma " + (grown == null ? 0 : PhantomCompat.karma(grown)), (grown != null) && (grown.getLevel() >= PhantomOutcastModel.BREAK) && (PhantomCompat.karma(grown) > 0) && !child(grown));
					check("the first trial: " + bond(live).verdict(), (bond(live).verdict() == Verdict.FRIEND) && spares(live));
					final Player foe = online(_world.chief());
					check("comes for the chief first", (foe != null) && (first(List.of(live, foe)) == foe) && !spares(foe));
					testNext(now);
				}
			}
			default ->
			{
				LOGGER.info(getClass().getSimpleName() + ": SelfTest OUTCAST: done, " + test.ok + " of " + test.done + " ok, " + ((now - test.started) / 1000) + " s.");
				PhantomNear.getInstance().testPlayer(null);
				_livingAt = now;
				_test = null;
			}
		}
	}

	static PhantomOutcast getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomOutcast INSTANCE = new PhantomOutcast();
	}
}
