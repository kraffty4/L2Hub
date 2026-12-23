package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.TeleporterData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.teleporter.TeleportHolder;
import org.l2jmobius.gameserver.entity.teleporter.TeleportLocation;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompanionManager.Mode;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Reply;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Word;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Outcome;
import org.l2jmobius.gameserver.managers.phantom.PhantomServiceModel.Ask;
import org.l2jmobius.gameserver.managers.phantom.PhantomServiceModel.End;
import org.l2jmobius.gameserver.managers.phantom.PhantomServiceModel.Kind;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;

/**
 * L2Hub: рынок услуг (ключ {@code HunterServices}, High Five). Живой нанимает охотника словами — шёпотом или криком: проводить до места, забафать, покачать, сопроводить, прикрыть от ПК, помочь убить монстра.
 * <ul>
 * <li>Деньги заказчик отдаёт вперёд, но не охотнику, а в кассу ({@link PhantomEscrow}). Охотник получает своё, когда сделано: проводник — у цели, за время — раз в {@value #SLICE} мс отработанного, за монстров — по числу убитых.</li>
 * <li>Сколько заработано, решает {@link PhantomServiceModel#earned}. Доплата считается от того, что уже выдано, под блокировкой сделки: повтор после обрыва ничего не удвоит.</li>
 * <li>Сервер упал посреди дела — остаток возвращается заказчику: продолжить некому.</li>
 * <li>Приходит охотник так же, как на крик о пати, и работает обычным напарником; здесь только дорога проводника, счёт сделанного и деньги.</li>
 * <li>В тике и в чате — только память. База и поиск дороги — в рабочем потоке, база под {@link PhantomEscrow#DESK}.</li>
 * </ul>
 */
public final class PhantomServices
{
	private static final Logger LOGGER = Logger.getLogger(PhantomServices.class.getName());

	private static final String KIND = "service";
	private static final long ANSWER_TIME = 180000;
	private static final long COME_TIME = 200000;
	/** Охотник откликнулся и передумал: его фаза видна не сразу. */
	private static final long COME_CHECK = 15000;
	private static final long AWAY_TIME = 90000;
	private static final long BUFF_TIME = 90000;
	/** Новых бафов нет столько — все наложены. */
	private static final long BUFF_PAUSE = 12000;
	/** Проводник и охота на монстра дольше этого не длятся. */
	private static final long LONGEST = 2400000;
	/** Запас для кассы: сделка закроется сама, если её забыли. */
	private static final long TERM = 14400000;
	/** Плата за время — частями. */
	private static final long SLICE = 300000;
	private static final long RETRY = 10000;
	private static final long WORK_GAP = 30000;
	private static final long SHOUT_GAP = 20000;

	/** Пешком дальше этого не водит. */
	private static final int FAR = 32000;
	private static final int PATH_NODES = 90000;
	private static final int ARRIVED = 500;
	/** Отстал — ждёт, догнал — идёт дальше. */
	private static final int WAIT = 1000;
	private static final int RESUME = 450;
	private static final int GO_BACK = 2200;
	private static final int REACHED = 60;
	private static final int NEAR = 3000;
	/** Быстрее этого, единиц в секунду, не бегают: дальше — телепорт. */
	private static final int SPRINT = 400;
	private static final int JUMP = 2500;
	private static final long STUCK_TIME = 10000;
	private static final int REPLANS = 6;
	/** Столько до места не стало ближе: не пускают мобы или заказчик занят своим. */
	private static final long HELD = 360000;
	private static final int DANGER_RANGE = 3500;
	private static final int DANGER_LEVEL = 6;

	private enum Stage
	{
		ASK,
		PAY,
		COME,
		WORK,
		CLOSE
	}

	/** Место, куда водят: как зовётся, по-русски, где. */
	private record Place(String name, String local, Location at, boolean gate)
	{
	}

	/** Поля меняются под замком дела; {@code busy} — им занят рабочий поток. */
	private static final class Job
	{
		final Kind kind;
		final int customer;
		final int worker;
		final PhantomTemplate template;
		final Place place;
		/** Название места или монстра. */
		final String object;
		final int count;
		final int minutes;
		final long usual;
		final long started = System.currentTimeMillis();
		long price;
		Stage stage = Stage.ASK;
		long since = started;
		boolean busy;
		boolean cancelled;
		long deal;
		long retryAt;
		End end;
		// Работа.
		long tickAt;
		Location seat;
		boolean workerDied;
		boolean customerDied;
		long awaySince;
		long served;
		long paidFor;
		int done;
		/** Бафы этого охотника, которые уже посчитаны или висели до заказа. */
		final Set<BuffInfo> buffs = new HashSet<>();
		volatile long earned;
		long doneAt;
		int lastPrey;
		double startGap;
		double nearest;
		// Дорога проводника.
		double reached;
		long reachedAt;
		long fought;
		ArrayDeque<Location> route;
		boolean planning;
		boolean waiting;
		int replans;
		double toNext;
		long stepSince;
		long ledAt;

		Job(Kind kind, Player customer, Player worker, PhantomTemplate template, Place place, NpcTemplate prey, int count, int minutes, long usual)
		{
			this.kind = kind;
			this.customer = customer.getObjectId();
			this.worker = worker.getObjectId();
			this.template = template;
			this.place = place;
			this.object = place != null ? title(place) : prey != null ? prey.getName() : "";
			this.count = count;
			this.minutes = minutes;
			this.usual = usual;
			price = usual;
		}

		void go(Stage next)
		{
			stage = next;
			since = System.currentTimeMillis();
		}

		/** Какая часть работы сделана, от 0 до 1. */
		double part()
		{
			return switch (kind)
			{
				case GUIDE -> startGap <= 0 ? 0 : 1 - (nearest / startGap);
				case BUFF -> done > 0 ? 1 : 0;
				case HUNT -> (double) done / count;
				default -> (double) served / (minutes * 60000L);
			};
		}
	}

	/** Дела по заказчику: одно на человека. */
	private static final Map<Integer, Job> JOBS = new ConcurrentHashMap<>();
	private static final Map<Integer, Job> WORKERS = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> SHOUTS = new ConcurrentHashMap<>();
	private static final AtomicBoolean WORKING = new AtomicBoolean();
	private static final Object LISTENER = new Object();
	private static volatile List<Place> _places;
	private static volatile boolean _listening;
	private static volatile boolean _ready;
	private static volatile boolean _absent;
	private static volatile long _nextWork;
	private static long _warned;
	static
	{
		PhantomEscrow.voice(KIND, paid -> String.format(PhantomText.tr("Вернулось за услугу: %s аден."), paid.amount()));
	}

	private PhantomServices()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_SERVICES && PhantomEscrow.supported();
	}

	// ---------- Разговор ----------

	/** Шёпот охотнику: просьба, ответ на его цену, «отмена», «долго ещё?». */
	static boolean onWhisper(Player player, Player hunter, String text)
	{
		if (!enabled() || PhantomManager.getInstance().isPhantom(player) || !PhantomHunterManager.getInstance().isHunter(hunter))
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		return (template != null) && hear(player, hunter, template, text);
	}

	/** Чат пати и белый чат рядом: только о деле, которое уже идёт. */
	static boolean onChat(Player player, Map<PhantomTemplate, Player> phantoms, Collection<PhantomTemplate> addressed, String text)
	{
		final Job job = JOBS.get(player.getObjectId());
		// Названо имя другого — сказано не исполнителю.
		if ((job == null) || (!addressed.isEmpty() && !addressed.contains(job.template)))
		{
			return false;
		}
		final Player worker = phantoms.get(job.template);
		return (worker != null) && (job.stage != Stage.ASK) && answer(job, player, worker, text);
	}

	private static boolean hear(Player player, Player hunter, PhantomTemplate template, String text)
	{
		final Job job = JOBS.get(player.getObjectId());
		if ((job != null) && (job.worker == hunter.getObjectId()) && answer(job, player, hunter, text))
		{
			return true;
		}
		final Ask ask = PhantomServiceModel.parse(text, template.getAliases());
		// В пати с ним это приказ напарнику, а не заказ.
		if ((ask == null) || ((job == null) && PhantomCompanionManager.getInstance().isOwner(player, template)))
		{
			return false;
		}
		if (job != null)
		{
			final Player other = World.getPlayer(job.worker);
			say(hunter, player, job.worker == hunter.getObjectId() ? "Сначала закончим это. «Отмена» — и расходимся." : "У тебя уже договор: %s. Скажи ему «отмена», тогда поговорим.", other == null ? "" : other.getName());
			return true;
		}
		if (!offer(ask, false, player, hunter, template))
		{
			final String why = refusal(ask.kind(), player, hunter, template);
			say(hunter, player, why == null ? "Сейчас не могу, занят." : why);
		}
		return true;
	}

	/**
	 * Крик или торговый чат: «ищу проводника до Dragon Valley, 50к». Откликается один: с добрым именем раньше прочих.
	 * @return разобрались сами
	 */
	static boolean onShout(Player player, String text)
	{
		if (!enabled() || PhantomManager.getInstance().isPhantom(player) || JOBS.containsKey(player.getObjectId()))
		{
			return false;
		}
		final Ask ask = PhantomServiceModel.parse(text, List.of());
		if ((ask == null) || !(ask.hiring() || (ask.price() > 0)))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		if (now < SHOUTS.getOrDefault(player.getObjectId(), 0L))
		{
			return true;
		}
		final List<Player> ready = new ArrayList<>();
		for (PhantomTemplate template : PhantomData.getInstance().getHunters())
		{
			final Player hunter = PhantomManager.getInstance().getPhantom(template);
			if ((hunter != null) && (refusal(ask.kind(), player, hunter, template) == null))
			{
				ready.add(hunter);
			}
		}
		Collections.shuffle(ready);
		final List<Player> chosen = PhantomRepute.choose(player, ready, PhantomReputeModel.Kind.SERVICE);
		if (chosen.isEmpty())
		{
			return false;
		}
		SHOUTS.put(player.getObjectId(), now + SHOUT_GAP);
		ThreadPool.schedule(() ->
		{
			for (Player hunter : chosen)
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
				if ((template != null) && !JOBS.containsKey(player.getObjectId()) && (refusal(ask.kind(), player, hunter, template) == null))
				{
					offer(ask, true, player, hunter, template);
					return;
				}
			}
		}, Rnd.get(1500, 5000));
		return true;
	}

	/** @return почему этот охотник не возьмётся, или {@code null} — может */
	private static String refusal(Kind kind, Player customer, Player hunter, PhantomTemplate template)
	{
		if (WORKERS.containsKey(hunter.getObjectId()))
		{
			return "У меня уже есть заказ.";
		}
		if (away(customer))
		{
			return "Туда мне к тебе не попасть. Выйдешь — пиши.";
		}
		if (PhantomHunterManager.getInstance().slots(customer) <= 0)
		{
			return "У тебя пати полная или лидер не ты. Разберись и зови.";
		}
		if (PhantomQuarrels.getInstance().bars(hunter, customer))
		{
			return "С тобой я никуда не пойду.";
		}
		if (!PhantomHunterManager.getInstance().canAnswer(hunter, customer))
		{
			return "Сейчас не могу, занят.";
		}
		final int above = hunter.getLevel() - customer.getLevel();
		final boolean support = PhantomSupport.isSupport(template);
		return switch (kind)
		{
			case BUFF -> !support || !PhantomSupport.canBuff(hunter) ? "Я не баффер, поищи другого." : PhantomSupport.nothingToAdd(hunter, customer) ? "На тебе уже всё висит, мне добавить нечего." : null;
			case GUIDE, ESCORT -> above < -5 ? "Маловат я для такого, ищи кого постарше." : null;
			// В пати опыт у того, кто младше на десять уровней, почти пропадает.
			case BOOST -> support ? "Я лекарь, в драке от меня толку мало." : above < 0 ? "Маловат я для такого, ищи кого постарше." : above > 9 ? "Я тебя сильно старше: в пати со мной опыт почти не пойдёт." : null;
			case GUARD, HUNT -> support ? "Я лекарь, в драке от меня толку мало." : above < -3 ? "Маловат я для такого, ищи кого постарше." : null;
		};
	}

	/** Из инстанса, с олимпиады, ивента и осады нанимать некого: туда не попасть. */
	private static boolean away(Player customer)
	{
		return (customer.getInstanceId() != 0) || customer.isInOlympiadMode() || customer.isOnEvent() || customer.isInSiege() || customer.isInDuel() || customer.isDead();
	}

	private static void say(Player hunter, Player customer, String line, Object... args)
	{
		PhantomCompanionManager.whisper(hunter, customer, PhantomSpeech.format(line, args));
	}

	/**
	 * Назвать цену или сразу согласиться на предложенную.
	 * @param aloud просьба ко всем: сначала спросить, даже когда цена названа, — человек ещё не знает, кто откликнулся
	 * @return {@code false} — браться не стал и ничего не сказал
	 */
	private static boolean offer(Ask ask, boolean aloud, Player customer, Player hunter, PhantomTemplate template)
	{
		if (refusal(ask.kind(), customer, hunter, template) != null)
		{
			return false;
		}
		final double rate = PhantomMarket.rateFactor();
		final int level = hunter.getLevel();
		switch (ask.kind())
		{
			case GUIDE:
			{
				final Place place = find(ask.object(), customer);
				if (place == null)
				{
					say(hunter, customer, "Не знаю такого места. Назови, как у гейткипера.");
					return true;
				}
				// Дорога считается долго: не в чате.
				ThreadPool.execute(() -> guide(ask, aloud, place, customer, hunter, template));
				return true;
			}
			case HUNT:
			{
				final NpcTemplate prey = prey(ask, customer);
				if (prey == null)
				{
					say(hunter, customer, "Кого бьём? Возьми его в цель и повтори или напиши имя, как в игре.");
					return true;
				}
				if (!prey.isType("Monster") || (prey.getLevel() > (level + DANGER_LEVEL)))
				{
					say(hunter, customer, prey.isType("Monster") ? "%s мне не по зубам, ищи кого постарше." : "%s — не про меня, за такими собирают рейд.", prey.getName());
					return true;
				}
				final int count = ask.count();
				propose(ask, aloud, customer, hunter, new Job(Kind.HUNT, customer, hunter, template, null, prey, count, 0, PhantomServiceModel.usual(Kind.HUNT, level, rate, count)));
				return true;
			}
			case BUFF:
			{
				propose(ask, aloud, customer, hunter, new Job(Kind.BUFF, customer, hunter, template, null, null, 1, 0, PhantomServiceModel.usual(Kind.BUFF, level, rate, 1)));
				return true;
			}
			default:
			{
				final int minutes = ask.minutes() == 0 ? PhantomServiceModel.USUAL_MINUTES : Math.clamp(ask.minutes(), PhantomServiceModel.MIN_MINUTES, PhantomServiceModel.MAX_MINUTES);
				propose(ask, aloud, customer, hunter, new Job(ask.kind(), customer, hunter, template, null, null, 1, minutes, PhantomServiceModel.usual(ask.kind(), level, rate, minutes)));
				return true;
			}
		}
	}

	/** Цель названа по имени или взята в таргет. */
	private static NpcTemplate prey(Ask ask, Player customer)
	{
		if (!ask.object().isEmpty())
		{
			return NpcData.getInstance().getTemplateByName(ask.object());
		}
		return customer.getTarget() instanceof Monster monster ? monster.getTemplate() : null;
	}

	private static void guide(Ask ask, boolean aloud, Place place, Player customer, Player hunter, PhantomTemplate template)
	{
		final double distance = customer.calculateDistance2D(place.at);
		if (distance <= (ARRIVED * 2))
		{
			say(hunter, customer, "Так ты уже там.");
			return;
		}
		final HuntSpot danger = danger(place.at);
		if ((danger != null) && (danger.level > (hunter.getLevel() + DANGER_LEVEL)))
		{
			say(hunter, customer, "Там мобы %s уровня, меня самого съедят. Ищи кого постарше.", danger.level);
			return;
		}
		final List<Location> points = distance > FAR ? null : path(customer, place.at);
		if (points == null)
		{
			final Place gate = places().stream().filter(near -> near.gate && (gap(near.at, place.at) < FAR)).min(Comparator.comparingDouble(near -> gap(near.at, place.at))).orElse(null);
			if ((gate == null) || (customer.calculateDistance2D(gate.at) < ARRIVED))
			{
				say(hunter, customer, "Пешком отсюда туда не дойти.");
			}
			else
			{
				say(hunter, customer, gap(gate.at, place.at) < ARRIVED ? "Пешком отсюда туда не дойти. Туда возит гейткипер: %s." : "Пешком отсюда туда не дойти. Лети гейтом: %s, а оттуда доведу.", title(gate));
			}
			return;
		}
		double length = 0;
		double x = customer.getX();
		double y = customer.getY();
		for (Location point : points)
		{
			length += Math.hypot(point.getX() - x, point.getY() - y);
			x = point.getX();
			y = point.getY();
		}
		propose(ask, aloud, customer, hunter, new Job(Kind.GUIDE, customer, hunter, template, place, null, 1, 0, PhantomServiceModel.usual(Kind.GUIDE, hunter.getLevel(), PhantomMarket.rateFactor(), length)));
	}

	private static void propose(Ask ask, boolean aloud, Player customer, Player hunter, Job job)
	{
		synchronized (job)
		{
			if (WORKERS.putIfAbsent(job.worker, job) != null)
			{
				say(hunter, customer, "У меня уже есть заказ.");
				return;
			}
			if (JOBS.putIfAbsent(job.customer, job) != null)
			{
				WORKERS.remove(job.worker, job);
				return;
			}
			if ((ask.price() > 0) && (ask.price() < PhantomServiceModel.lowest(job.usual)))
			{
				say(hunter, customer, "За %s не пойду. Давай %s?", ask.price(), job.price);
				return;
			}
			// Втрое дороже обычного — оговорка или не та цифра: просит своё и ждёт ответа.
			if ((ask.price() > 0) && (ask.price() <= PhantomServiceModel.highest(job.usual)))
			{
				job.price = ask.price();
				if (!aloud)
				{
					take(job, customer, hunter);
					return;
				}
			}
			switch (job.kind)
			{
				case GUIDE -> say(hunter, customer, "Доведу за %s аден: %s. Деньги полежат в кассе, заберу, когда дойдём. Идёт?", job.price, job.object);
				case BUFF -> say(hunter, customer, "Прилечу и забафаю за %s аден. Идёт?", job.price);
				case BOOST -> say(hunter, customer, "Покачаю %s мин за %s аден. Уйдёшь раньше — остаток вернётся. Идёт?", job.minutes, job.price);
				case ESCORT -> say(hunter, customer, "Похожу с тобой %s мин за %s аден. Уйдёшь раньше — остаток вернётся. Идёт?", job.minutes, job.price);
				case GUARD -> say(hunter, customer, "Прикрою от ПК %s мин за %s аден. Не уберегу — последние минуты не считаю. Идёт?", job.minutes, job.price);
				case HUNT -> say(hunter, customer, "Помогу убить: %s, %s шт., за %s аден. Платишь за убитых. Идёт?", job.object, job.count, job.price);
			}
		}
	}

	/** Цена согласована — взять деньги в кассу. */
	private static void take(Job job, Player customer, Player hunter)
	{
		if (job.price > customer.getAdena())
		{
			forget(job);
			say(hunter, customer, "На это нужно %s аден, а у тебя столько нет.", job.price);
			return;
		}
		job.go(Stage.PAY);
		job(job, () -> pay(job, customer, hunter));
	}

	private static void forget(Job job)
	{
		JOBS.remove(job.customer, job);
		WORKERS.remove(job.worker, job);
	}

	private static boolean current(Job job)
	{
		return JOBS.get(job.customer) == job;
	}

	/** @return это было о деле */
	private static boolean answer(Job job, Player customer, Player hunter, String text)
	{
		final Collection<String> names = job.template.getAliases();
		final Reply reply = PhantomErrandModel.reply(text, names);
		synchronized (job)
		{
			if (!current(job))
			{
				return false;
			}
			// Деньги уже в кассе — только прямые слова: «вернись» и «не надо» говорят и проводнику, и соседу по пати.
			if (PhantomServiceModel.cancels(text, names) || PhantomServiceModel.enough(text, names) || ((job.stage == Stage.ASK) && (reply.word() == Word.CANCEL)))
			{
				if (job.stage == Stage.ASK)
				{
					forget(job);
					say(hunter, customer, "Ладно, как знаешь.");
				}
				else if (job.stage == Stage.PAY)
				{
					job.cancelled = true;
					say(hunter, customer, "Понял, отбой.");
				}
				else
				{
					finish(job, End.CUSTOMER);
				}
				return true;
			}
			if ((reply.word() == Word.STATUS) || PhantomServiceModel.progress(text, names))
			{
				status(job, customer, hunter);
				return true;
			}
			if (job.stage != Stage.ASK)
			{
				return false;
			}
			if (reply.refuses(job.price))
			{
				forget(job);
				say(hunter, customer, "Ладно, как знаешь.");
				return true;
			}
			if (reply.number() > 0)
			{
				if (reply.number() < PhantomServiceModel.lowest(job.usual))
				{
					say(hunter, customer, "За %s не пойду. Давай %s?", reply.number(), job.price);
					return true;
				}
				if (reply.number() > PhantomServiceModel.highest(job.usual))
				{
					status(job, customer, hunter);
					return true;
				}
				job.price = reply.number();
				take(job, customer, hunter);
				return true;
			}
			if ((reply.word() == Word.YES) || reply.any() || PhantomServiceModel.agrees(text, names))
			{
				take(job, customer, hunter);
				return true;
			}
			return false;
		}
	}

	private static void status(Job job, Player customer, Player hunter)
	{
		switch (job.stage)
		{
			case ASK -> say(hunter, customer, "Жду твоего слова: %s аден. Идёт?", job.price);
			case PAY, COME -> say(hunter, customer, "Уже лечу к тебе.");
			case CLOSE -> say(hunter, customer, "Всё, рассчитываемся.");
			default ->
			{
				switch (job.kind)
				{
					case GUIDE -> say(hunter, customer, "Прошли %s%% дороги.", Math.clamp((int) (job.part() * 100), 0, 99));
					case BUFF -> say(hunter, customer, "Бафаю, постой рядом.");
					case HUNT -> say(hunter, customer, "Убили %s из %s: %s.", job.done, job.count, job.object);
					default -> say(hunter, customer, "Отработал %s мин из %s.", job.served / 60000, job.minutes);
				}
			}
		}
	}

	// ---------- Место ----------

	private static String title(Place place)
	{
		return PhantomSpeech.en() || (place.local == null) ? place.name : place.local;
	}

	/** Куда возят гейткиперы и где стоят споты; имена — на обоих языках. */
	private static List<Place> places()
	{
		List<Place> places = _places;
		if (places != null)
		{
			return places;
		}
		final Map<String, String> local = new ConcurrentHashMap<>();
		try
		{
			final File file = new File("data/lang/ru/TeleportNameLocalisation.xml");
			final Matcher matcher = Pattern.compile("name=\"([^\"]+)\"\\s+translation=\"([^\"]+)\"").matcher(file.exists() ? Files.readString(file.toPath(), StandardCharsets.UTF_8) : "");
			while (matcher.find())
			{
				local.put(plain(matcher.group(1)), plain(matcher.group(2)));
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("PhantomServices: no local names of places. " + e.getMessage());
		}
		places = new ArrayList<>();
		for (Map<String, TeleportHolder> lists : TeleporterData.getInstance().getAllHolders().values())
		{
			for (TeleportHolder holder : lists.values())
			{
				for (TeleportLocation location : holder.getLocations())
				{
					if (location.getName() != null)
					{
						add(places, new Place(location.getName(), local.get(location.getName()), new Location(location.getX(), location.getY(), location.getZ()), true));
					}
				}
			}
		}
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			final String name = spot.name.split(" · ")[0];
			add(places, new Place(name, local.get(name), spot.entry, false));
		}
		_places = places;
		return places;
	}

	private static String plain(String text)
	{
		return text.replace("&apos;", "'").replace("&quot;", "\"").replace("&amp;", "&");
	}

	private static void add(List<Place> places, Place place)
	{
		if (places.stream().noneMatch(old -> old.name.equals(place.name) && (gap(old.at, place.at) < 300)))
		{
			places.add(place);
		}
	}

	private static Place find(String said, Player customer)
	{
		final String asked = PhantomServiceModel.place(said);
		double best = 0;
		Place found = null;
		for (Place place : places())
		{
			final double match = Math.max(PhantomServiceModel.match(asked, place.name), place.local == null ? 0 : PhantomServiceModel.match(asked, place.local));
			if ((match > best) || ((match > 0) && (match == best) && (customer.calculateDistance2D(place.at) < customer.calculateDistance2D(found.at))))
			{
				best = match;
				found = place;
			}
		}
		return found;
	}

	private static HuntSpot danger(Location at)
	{
		return HuntSpotData.getInstance().getSpots().stream().filter(spot -> gap(spot.entry, at) < DANGER_RANGE).min(Comparator.comparingDouble(spot -> gap(spot.entry, at))).orElse(null);
	}

	private static double gap(Location from, Location to)
	{
		return Math.hypot(from.getX() - to.getX(), from.getY() - to.getY());
	}

	private static List<Location> path(Player from, Location to)
	{
		return PhantomPath.find(from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ(), 0, from.getInstanceId(), PATH_NODES);
	}

	// ---------- Работа ----------

	/** Этот охотник сейчас ведёт заказчика: телепорт к нему — только совсем издалека. */
	static boolean leads(Player worker)
	{
		final Job job = WORKERS.get(worker.getObjectId());
		return (job != null) && (job.kind == Kind.GUIDE) && (job.stage == Stage.WORK);
	}

	/** Тик напарника: охотник жив, в пати с заказчиком и не в телепорте. Счёт сделанного. */
	static void tick(Player worker, Player customer, long now)
	{
		final Job job = WORKERS.get(worker.getObjectId());
		if ((job == null) || (job.customer != customer.getObjectId()))
		{
			return;
		}
		synchronized (job)
		{
			if ((job.stage == Stage.COME) && !job.busy)
			{
				begin(job, worker, customer, now);
			}
			if ((job.stage != Stage.WORK) || job.busy)
			{
				return;
			}
			final long passed = Math.clamp(now - job.tickAt, 0, 3000);
			final double moved = customer.calculateDistance2D(job.seat);
			final boolean jumped = moved > (JUMP + ((SPRINT * (now - job.tickAt)) / 1000));
			job.tickAt = now;
			job.seat = here(customer);
			job.workerDied = false;
			job.awaySince = 0;
			if (customer.isDead())
			{
				job.customerDied = true;
				return;
			}
			switch (job.kind)
			{
				case GUIDE ->
				{
					if (jumped)
					{
						// Погиб и ушёл в город — не довёл. Улетел сам — передумал.
						finish(job, job.customerDied ? End.FAILED : End.CUSTOMER);
						return;
					}
					job.customerDied = false;
					final double left = customer.calculateDistance2D(job.place.at);
					job.nearest = Math.min(job.nearest, left);
					if (left < (job.reached - 200))
					{
						job.reached = left;
						job.reachedAt = now;
						job.fought = 0;
					}
					// Ждёт, а кого-то из двоих держит бой: срок отодвигается, но не больше чем вдвое — сторожить чужую охоту проводник не нанимался.
					else if (job.waiting && (job.fought < HELD) && (customer.isInCombat() || worker.isInCombat()))
					{
						job.fought += passed;
						job.reachedAt += passed;
					}
					if ((left <= ARRIVED) && (worker.calculateDistance2D(customer) <= (ARRIVED * 3)))
					{
						finish(job, End.DONE);
					}
					else if ((now - job.reachedAt) > HELD)
					{
						// Проводник уже на месте, а заказчик встал в двух шагах от него — довёл.
						final boolean there = (left <= WAIT) && (worker.calculateDistance2D(job.place.at) <= ARRIVED);
						finish(job, there ? End.DONE : job.waiting ? End.CUSTOMER : End.FAILED);
					}
				}
				case BUFF ->
				{
					for (BuffInfo buff : PhantomSupport.buffsFrom(worker, customer))
					{
						if (job.buffs.add(buff))
						{
							job.done++;
							job.doneAt = now;
						}
					}
					if (((job.done > 0) && ((now - job.doneAt) > BUFF_PAUSE) && !worker.isCastingNow()) || ((now - job.since) > BUFF_TIME))
					{
						// Пока шёл, заказчика забафал кто-то другой — баффер не виноват.
						finish(job, job.done > 0 ? End.DONE : PhantomSupport.nothingToAdd(worker, customer) ? End.CUSTOMER : End.FAILED);
					}
				}
				case HUNT ->
				{
					if (job.done >= job.count)
					{
						finish(job, End.DONE);
					}
				}
				default ->
				{
					job.customerDied = false;
					if ((worker.getInstanceId() == customer.getInstanceId()) && (worker.calculateDistance2D(customer) <= NEAR))
					{
						job.served += passed;
					}
					if (job.served >= (job.minutes * 60000L))
					{
						finish(job, End.DONE);
					}
					else if (((job.served - job.paidFor) >= SLICE) && (now >= job.retryAt))
					{
						job(job, () -> slice(job));
					}
				}
			}
		}
	}

	/** Копия: {@code getLocation()} отдаёт живое место, и оно уходит вместе с игроком. */
	private static Location here(Player player)
	{
		return new Location(player.getX(), player.getY(), player.getZ());
	}

	private static void begin(Job job, Player worker, Player customer, long now)
	{
		job.go(Stage.WORK);
		job.tickAt = now;
		job.doneAt = now;
		job.seat = here(customer);
		final PhantomCompanionManager mates = PhantomCompanionManager.getInstance();
		mates.setMode(customer, job.template, job.kind == Kind.BOOST ? Mode.HUNT : Mode.ASSIST);
		switch (job.kind)
		{
			case GUIDE ->
			{
				job.startGap = job.nearest = job.reached = customer.calculateDistance2D(job.place.at);
				job.reachedAt = now;
				say(worker, customer, "Иду впереди, держись рядом. Отстанешь — подожду.");
			}
			case BUFF ->
			{
				job.buffs.addAll(PhantomSupport.buffsFrom(worker, customer));
				PhantomSupport.orderBuff(worker);
				say(worker, customer, "Стой рядом, бафаю.");
			}
			case HUNT -> say(worker, customer, "Я тут. Бей первым, я помогу: %s, %s шт.", job.object, job.count);
			case BOOST -> say(worker, customer, "Я тут, время пошло. Держись рядом, бью всё вокруг.");
			case GUARD -> say(worker, customer, "Я тут, время пошло. Держись рядом, полезут — отобьёмся.");
			case ESCORT -> say(worker, customer, "Я тут, время пошло. Куда идём?");
		}
		LOGGER.info("PhantomServices: " + worker.getName() + " starts " + job.kind + (job.object.isEmpty() ? "" : " (" + job.object + ")") + " for " + customer.getName() + ".");
	}

	/**
	 * Проводник идёт впереди, когда драться не с кем: вместо «держаться рядом».
	 * @return ведёт
	 */
	static boolean lead(Player worker, Player customer, long now)
	{
		final Job job = WORKERS.get(worker.getObjectId());
		if ((job == null) || (job.kind != Kind.GUIDE) || (job.stage != Stage.WORK) || (job.customer != customer.getObjectId()))
		{
			return false;
		}
		synchronized (job)
		{
			if (now > (job.ledAt + 3000))
			{
				// Дрался или стоял: время без движения не в счёт.
				job.stepSince = now;
			}
			job.ledAt = now;
			if (job.busy || job.planning || customer.isDead())
			{
				return true;
			}
			final double gap = worker.calculateDistance2D(customer);
			if (gap > (job.waiting ? RESUME : WAIT))
			{
				job.waiting = true;
				job.stepSince = now;
				if (gap <= GO_BACK)
				{
					if (worker.isMoving())
					{
						worker.stopMove(null);
					}
				}
				else if (!worker.isMoving())
				{
					worker.setRunning();
					worker.getAI().setIntentionMoveTo(customer.getLocation());
					job.route = null;
				}
				return true;
			}
			job.waiting = false;
			if (job.route == null)
			{
				job.planning = true;
				ThreadPool.execute(() -> plan(job, worker));
				return true;
			}
			while (!job.route.isEmpty() && (worker.calculateDistance2D(job.route.peekFirst()) <= REACHED))
			{
				job.route.removeFirst();
				job.toNext = Double.MAX_VALUE;
				job.stepSince = now;
			}
			final Location next = job.route.peekFirst();
			if (next == null)
			{
				return true;
			}
			final double left = worker.calculateDistance2D(next);
			if (left < (job.toNext - 40))
			{
				job.toNext = left;
				job.stepSince = now;
			}
			else if ((now - job.stepSince) > STUCK_TIME)
			{
				job.route = null;
				if (++job.replans > REPLANS)
				{
					finish(job, End.FAILED);
				}
				return true;
			}
			if (!worker.isMoving())
			{
				worker.setRunning();
				worker.getAI().setIntentionMoveTo(next);
			}
			return true;
		}
	}

	private static void plan(Job job, Player worker)
	{
		List<Location> points = null;
		try
		{
			points = path(worker, job.place.at);
		}
		catch (RuntimeException e)
		{
			LOGGER.warning("PhantomServices: no way for " + worker.getName() + ". " + e);
		}
		synchronized (job)
		{
			job.planning = false;
			job.stepSince = System.currentTimeMillis();
			job.toNext = Double.MAX_VALUE;
			if (points != null)
			{
				job.route = new ArrayDeque<>(points);
				return;
			}
			if (++job.replans > REPLANS)
			{
				finish(job, End.FAILED);
			}
		}
	}

	/** Монстр убит: чей удар, решает пати заказчика. Погиб заказчик — охране это в минус. */
	private static void onDeath(OnCreatureDeath event)
	{
		if (JOBS.isEmpty() || (event.getAttacker() == null))
		{
			return;
		}
		final Player killer = event.getAttacker().asPlayer();
		final Creature target = event.getTarget();
		if ((killer == null) || (target == null) || (killer == target))
		{
			return;
		}
		if (target instanceof Player victim)
		{
			final Job job = JOBS.get(victim.getObjectId());
			if ((job != null) && (job.kind == Kind.GUARD))
			{
				ThreadPool.execute(() -> missed(job, victim));
			}
			return;
		}
		for (Job job : JOBS.values())
		{
			if ((job.kind != Kind.HUNT) || (job.stage != Stage.WORK) || !(target instanceof Monster monster) || !monster.getName().equalsIgnoreCase(job.object))
			{
				continue;
			}
			final Player customer = World.getPlayer(job.customer);
			final Player worker = World.getPlayer(job.worker);
			final boolean ours = (killer == customer) || (killer == worker) || ((customer != null) && customer.isInParty() && customer.getParty().containsPlayer(killer));
			if (ours && (customer != null) && (worker != null) && (worker.calculateDistance2D(monster) <= NEAR))
			{
				ThreadPool.execute(() -> killed(job, monster.getObjectId()));
			}
		}
	}

	private static void killed(Job job, int prey)
	{
		synchronized (job)
		{
			// О смерти одного моба сервер сообщает и дважды.
			final long now = System.currentTimeMillis();
			if ((job.stage != Stage.WORK) || ((prey == job.lastPrey) && ((now - job.doneAt) < 5000)))
			{
				return;
			}
			job.lastPrey = prey;
			job.doneAt = now;
			job.done++;
		}
	}

	private static void missed(Job job, Player customer)
	{
		synchronized (job)
		{
			if ((job.stage != Stage.WORK) || job.customerDied)
			{
				return;
			}
			job.customerDied = true;
			job.served = Math.max(job.paidFor, job.served - SLICE);
			final Player worker = World.getPlayer(job.worker);
			if (worker != null)
			{
				say(worker, customer, "Не уберёг, извини. Последние минуты не считаю.");
			}
		}
	}

	/** Дело кончено: расчёт — в рабочем потоке, под замком дела не ходит в базу. */
	private static void finish(Job job, End end)
	{
		if (job.stage == Stage.CLOSE)
		{
			return;
		}
		job.end = end;
		job.go(Stage.CLOSE);
		job(job, () -> close(job));
	}

	// ---------- Деньги: рабочий поток ----------

	@FunctionalInterface
	private interface Step
	{
		void run() throws SQLException;
	}

	/** Один шаг с базой. Не ответила — повтор: каждый шаг сначала смотрит, что уже записано. */
	private static void job(Job job, Step step)
	{
		job.busy = true;
		ThreadPool.execute(() ->
		{
			synchronized (PhantomEscrow.DESK)
			{
				try
				{
					open();
					step.run();
				}
				catch (SQLException | RuntimeException e)
				{
					warn(e);
					synchronized (job)
					{
						job.retryAt = System.currentTimeMillis() + RETRY;
						if (job.stage == Stage.PAY)
						{
							// Взял ли деньги — неизвестно: проход разберётся и вернёт.
							forget(job);
							_nextWork = 0;
						}
					}
				}
				finally
				{
					synchronized (job)
					{
						job.busy = false;
					}
				}
			}
		});
	}

	private static void warn(Exception e)
	{
		final long now = System.currentTimeMillis();
		if (now >= _warned)
		{
			_warned = now + 300000;
			PhantomEscrow.warn("services", e);
		}
	}

	private static void open() throws SQLException
	{
		if (!_ready)
		{
			PhantomEscrow.create();
			_absent = false;
			_ready = true;
		}
	}

	private static Deal deal(int customer) throws SQLException
	{
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			if (deal.subject() == customer)
			{
				return deal;
			}
		}
		return null;
	}

	private static void pay(Job job, Player customer, Player hunter) throws SQLException
	{
		final long now = System.currentTimeMillis();
		// Прошлая сделка заказчика не закрыта — её остаток ему же, а не новому исполнителю.
		final Deal old = deal(job.customer);
		if (old != null)
		{
			PhantomEscrow.settle(old.id(), null, true, now);
			PhantomEscrow.tell(PhantomEscrow.payOut(now));
		}
		final boolean held = PhantomEscrow.hold(customer, job.price, KIND, job.customer, hunter.getName(), now + TERM, now);
		final Deal deal = deal(job.customer);
		if (!held || (deal == null))
		{
			forget(job);
			if (deal != null)
			{
				PhantomEscrow.settle(deal.id(), null, true, now);
			}
			say(hunter, customer, "Не вышло взять деньги. Закрой обмен или лавку и повтори.");
			return;
		}
		LOGGER.info("PhantomServices: " + customer.getName() + " hires " + hunter.getName() + " for " + job.kind + (job.object.isEmpty() ? "" : " (" + job.object + ")") + ", " + deal.total() + " adena in escrow.");
		synchronized (job)
		{
			job.deal = deal.id();
			if (!job.cancelled && PhantomHunterManager.getInstance().answerCall(hunter, customer, now))
			{
				job.go(Stage.COME);
				say(hunter, customer, "Договорились, %s аден в кассе. Лечу к тебе.", job.price);
				return;
			}
			job.end = job.cancelled ? End.CUSTOMER : End.FAILED;
			job.go(Stage.CLOSE);
		}
		close(job);
	}

	/**
	 * Довести выданное до заработанного. Сколько уже выдано, видно по остатку сделки, поэтому повтор после потерянного ответа базы не платит второй раз.
	 * @return сколько доплачено; {@code -1} — сделка уже закрыта
	 */
	private static long settle(Job job, long earned, boolean close, long now) throws SQLException
	{
		return PhantomEscrow.settle(job.deal, (con, total) ->
		{
			final long more = Math.min(total, earned - (job.price - total));
			return more > 0 ? List.of(new Share(job.worker, job.template.getName(), more)) : List.of();
		}, close, now);
	}

	/** Очередная часть платы за время. */
	private static void slice(Job job) throws SQLException
	{
		final long now = System.currentTimeMillis();
		final long served;
		final long earned;
		synchronized (job)
		{
			if (job.stage != Stage.WORK)
			{
				return;
			}
			served = job.served;
			earned = PhantomServiceModel.earned(job.kind, job.price, job.part(), End.CUSTOMER);
		}
		if (settle(job, earned, false, now) >= 0)
		{
			synchronized (job)
			{
				job.paidFor = served;
			}
			PhantomEscrow.tell(PhantomEscrow.payOut(now));
		}
	}

	private static void close(Job job) throws SQLException
	{
		// Отмена могла прийти, пока шла очередная выплата: расчёт в очереди дважды, рассчитаться — один раз.
		if (!current(job))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final long earned;
		synchronized (job)
		{
			earned = PhantomServiceModel.earned(job.kind, job.price, job.part(), job.end);
			job.earned = earned;
		}
		if (settle(job, earned, true, now) == 0)
		{
			PhantomEscrow.settle(job.deal, null, true, now);
		}
		forget(job);
		final Player customer = World.getPlayer(job.customer);
		final Player worker = World.getPlayer(job.worker);
		LOGGER.info("PhantomServices: " + job.template.getName() + ": " + job.kind + (job.object.isEmpty() ? "" : " (" + job.object + ")") + " is " + job.end + ", earned " + earned + " of " + job.price + ".");
		if ((worker != null) && (customer != null))
		{
			PhantomRepute.report(PhantomReputeModel.Kind.SERVICE, worker, customer, job.end == End.DONE ? Outcome.DONE : job.end == End.CUSTOMER ? Outcome.CUSTOMER : earned > 0 ? Outcome.RETURNED : Outcome.FAILED, earned, job.usual);
			farewell(job, customer, worker, earned);
		}
		if (worker != null)
		{
			ThreadPool.schedule(() -> leave(job), 3000);
		}
		PhantomEscrow.tell(PhantomEscrow.payOut(now));
	}

	private static void farewell(Job job, Player customer, Player worker, long earned)
	{
		final long back = job.price - earned;
		if (job.end == End.FAILED)
		{
			say(worker, customer, earned > 0 ? "Не вышло до конца, извини. Вернул %s аден." : "Не вышло, извини. Вернул все %s аден.", back);
		}
		else if (job.end == End.CUSTOMER)
		{
			say(worker, customer, earned > 0 ? "Ладно, расходимся. За сделанное взял %s, вернул %s." : "Ладно, расходимся. Вернул всё: %2$s.", earned, back);
		}
		else
		{
			switch (job.kind)
			{
				case GUIDE -> say(worker, customer, "Пришли. Спасибо, удачи тут!");
				case BUFF -> say(worker, customer, "Готово, бафы висят. Удачи!");
				case HUNT -> say(worker, customer, "Готово, всех убили: %s. Спасибо!", job.count);
				default -> say(worker, customer, "Время вышло, спасибо! Понадоблюсь — пиши.");
			}
		}
	}

	/** Отработал — из пати и обратно на кач; не долетел — тоже. */
	private static void leave(Job job)
	{
		final Player customer = World.getPlayer(job.customer);
		if ((customer != null) && PhantomCompanionManager.getInstance().isOwner(customer, job.template))
		{
			PhantomCompanionManager.getInstance().release(job.template, true);
		}
		else if (customer != null)
		{
			PhantomHunterManager.getInstance().dismissCall(job.template, customer);
		}
	}

	// ---------- Обрывы ----------

	/** Раз в 10 с: кто не пришёл, ушёл или пропал, и проход кассы. Работает и при выключенном ключе, пока в базе что-то лежит. */
	static void control(long now)
	{
		if (!PhantomEscrow.supported() || (_absent && !enabled()))
		{
			return;
		}
		if (enabled() && !_listening)
		{
			_listening = true;
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_DEATH, (OnCreatureDeath event) -> onDeath(event), LISTENER));
		}
		for (Job job : JOBS.values())
		{
			synchronized (job)
			{
				watch(job, now);
			}
		}
		if ((now >= _nextWork) && WORKING.compareAndSet(false, true))
		{
			_nextWork = now + WORK_GAP;
			ThreadPool.execute(() ->
			{
				synchronized (PhantomEscrow.DESK)
				{
					try
					{
						pass(now);
					}
					catch (SQLException | RuntimeException e)
					{
						warn(e);
					}
					finally
					{
						WORKING.set(false);
					}
				}
			});
		}
	}

	private static void watch(Job job, long now)
	{
		if (job.busy || !current(job))
		{
			return;
		}
		final Player customer = World.getPlayer(job.customer);
		final Player worker = World.getPlayer(job.worker);
		switch (job.stage)
		{
			case ASK ->
			{
				if (!enabled() || (customer == null) || (worker == null) || ((now - job.since) > ANSWER_TIME))
				{
					forget(job);
				}
			}
			case COME ->
			{
				if (!enabled() || (worker == null) || ((now - job.since) > COME_TIME))
				{
					finish(job, End.FAILED);
				}
				else if (customer == null)
				{
					finish(job, End.CUSTOMER);
				}
				else if (((now - job.since) > COME_CHECK) && !PhantomHunterManager.getInstance().coming(worker, customer) && !PhantomCompanionManager.getInstance().isOwner(customer, job.template))
				{
					finish(job, End.FAILED);
				}
			}
			case WORK ->
			{
				if ((worker != null) && worker.isDead())
				{
					job.workerDied = true;
				}
				if (!enabled() || (worker == null))
				{
					finish(job, End.FAILED);
				}
				else if (customer == null)
				{
					job.awaySince = job.awaySince == 0 ? now : job.awaySince;
					if ((now - job.awaySince) > AWAY_TIME)
					{
						finish(job, End.CUSTOMER);
					}
				}
				else if (!PhantomCompanionManager.getInstance().isOwner(customer, job.template))
				{
					// Погиб и не дождался реса — его беда; выгнали из пати — решение заказчика.
					finish(job, job.workerDied ? End.FAILED : End.CUSTOMER);
				}
				else if ((now - job.since) > (job.kind.timed() ? (job.minutes * 120000L) + 600000 : LONGEST))
				{
					finish(job, End.CUSTOMER);
				}
			}
			case CLOSE ->
			{
				if (now >= job.retryAt)
				{
					job(job, () -> close(job));
				}
			}
			default ->
			{
			}
		}
	}

	private static void pass(long now) throws SQLException
	{
		if (!_ready)
		{
			if (!enabled() && !PhantomEscrow.exists())
			{
				_absent = true;
				return;
			}
			open();
		}
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			final Job job = JOBS.get(deal.subject());
			if (((job == null) || (job.deal != deal.id())) && (PhantomEscrow.settle(deal.id(), null, true, now) >= 0))
			{
				LOGGER.info("PhantomServices: the job of " + deal.name() + " was interrupted, " + deal.total() + " adena go back.");
			}
		}
		PhantomEscrow.tell(PhantomEscrow.payOut(now));
	}

	// ---------- Мозгам ----------

	/** @return за что ему сейчас платят, для мозгов; {@code null} — заказа нет */
	static String activity(Player worker)
	{
		final Job job = WORKERS.get(worker.getObjectId());
		if ((job == null) || ((job.stage != Stage.COME) && (job.stage != Stage.WORK)))
		{
			return null;
		}
		final String what = switch (job.kind)
		{
			case GUIDE -> "ведёшь его к месту «" + job.object + "»";
			case BUFF -> "бафаешь его";
			case BOOST -> "качаешь его " + job.minutes + " мин";
			case ESCORT -> "ходишь с ним " + job.minutes + " мин";
			case GUARD -> "охраняешь его от ПК " + job.minutes + " мин";
			case HUNT -> "помогаешь ему убить: " + job.object + ", убито " + job.done + " из " + job.count;
		};
		return "он нанял тебя за " + job.price + " аден, ты " + what;
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = SERVICE}, только на копии базы. Заказчика играет охотник с деньгами: баф, дорога до места, отмена в пути, отмена работы по минутам и отпущенный из пати. Сверяются взятое, выданное и остатки кассы.
	 */
	static void selfTest(List<Player> online)
	{
		ThreadPool.execute(() -> runSelfTest(online));
	}

	private static void runSelfTest(List<Player> online)
	{
		final String tag = "SelfTest SERVICE: ";
		final List<String> failed = new ArrayList<>();
		int ok = 0;
		final List<Place> near = new ArrayList<>();
		Player boss = null;
		for (Player player : online)
		{
			if (player.isDead() || player.isInParty() || away(player) || player.isInCombat() || player.isInStoreMode() || (player.getAdena() < 3000000) || !PhantomEscrow.present(player))
			{
				continue;
			}
			near.clear();
			places().stream().filter(place -> (player.calculateDistance2D(place.at) > 3000) && (player.calculateDistance2D(place.at) < 12000) && (path(player, place.at) != null)).limit(1).forEach(near::add);
			if (!near.isEmpty())
			{
				boss = player;
				break;
			}
		}
		if (boss == null)
		{
			LOGGER.info(tag + "done: 0 ok, 1 wrong. [нет свободного охотника с деньгами и местом неподалёку]");
			return;
		}
		final Player customer = boss;
		final Place place = near.get(0);
		final Location home = here(customer);
		PhantomFavors.getInstance().freeze(customer);
		customer.stopMove(null);
		customer.setTarget(null);
		try
		{
			final int before = PhantomEscrow.audit(System.currentTimeMillis());
			LOGGER.info(tag + customer.getName() + " (" + customer.getLevel() + ") pays, place " + place.name + " at " + (int) customer.calculateDistance2D(place.at) + ".");
			long purse = customer.getAdena();

			// Охотник приходит с бафами из города: снять, иначе нанимать баффера не на что.
			customer.stopAllEffects();
			Job job = hire(customer, "забафай за деньги");
			boolean over = (job != null) && over(job, null, 300000);
			ok += check(failed, over && (job.end == End.DONE) && (job.earned == job.price) && (job.done > 0) && ((purse - customer.getAdena()) <= job.price), "1. баф: " + told(job, purse - customer.getAdena()));

			purse = customer.getAdena();
			job = hire(customer, "проведи до " + place.name);
			over = (job != null) && over(job, customer, 900000);
			ok += check(failed, over && (job.end == End.DONE) && (job.earned == job.price) && (customer.calculateDistance2D(place.at) <= (ARRIVED * 2)), "2. проводник: " + told(job, purse - customer.getAdena()) + ", до места " + (int) customer.calculateDistance2D(place.at));

			// Та же дорога ещё раз с начала: она уже пройдена, и мобы на ней не держат.
			customer.teleToLocation(home);
			until(() -> !customer.isTeleporting(), 10000);
			purse = customer.getAdena();
			final Job walk = hire(customer, "проведи до " + place.name);
			over = (walk != null) && until(() -> follow(walk, customer) && (walk.part() > 0.25), 420000);
			final Player guide = walk == null ? null : World.getPlayer(walk.worker);
			if (guide != null)
			{
				answer(walk, customer, guide, "отмена");
			}
			over = over && over(walk, null, 60000);
			ok += check(failed, over && (walk.end == End.CUSTOMER) && (walk.earned > 0) && (walk.earned <= (walk.price / 2)), "3. отмена в дороге: " + told(walk, purse - customer.getAdena()) + (customer.isDead() ? ", заказчик мёртв" : customer.isInCombat() ? ", заказчик в бою" : ""));

			purse = customer.getAdena();
			final Job boost = hire(customer, "сопроводи меня 10 минут");
			over = (boost != null) && until(() -> boost.served > 60000, 300000);
			final Player mate = boost == null ? null : World.getPlayer(boost.worker);
			if (mate != null)
			{
				answer(boost, customer, mate, "хватит");
			}
			over = over && over(boost, null, 60000);
			ok += check(failed, over && (boost.end == End.CUSTOMER) && (boost.earned >= (boost.price / 10)) && (boost.earned < (boost.price / 5)), "4. хватит через минуту из десяти: " + told(boost, purse - customer.getAdena()));

			purse = customer.getAdena();
			final Job kicked = hire(customer, "сопроводи меня 10 минут");
			over = (kicked != null) && until(() -> kicked.stage == Stage.WORK, 300000);
			if (kicked != null)
			{
				PhantomCompanionManager.getInstance().release(kicked.template, true);
			}
			over = over && over(kicked, null, 60000);
			ok += check(failed, over && (kicked.end == End.CUSTOMER) && (kicked.earned < (kicked.price / 10)), "5. выгнан из пати: " + told(kicked, purse - customer.getAdena()));

			final int after = PhantomEscrow.audit(System.currentTimeMillis());
			ok += check(failed, (after == before) && JOBS.isEmpty() && WORKERS.isEmpty(), "6. касса сходится: было " + before + ", стало " + after);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
		catch (SQLException | RuntimeException e)
		{
			failed.add("ошибка " + e);
			LOGGER.warning(tag + e);
		}
		finally
		{
			PhantomFavors.getInstance().unfreeze(customer);
			LOGGER.info(tag + "done: " + ok + " ok, " + failed.size() + " wrong." + (failed.isEmpty() ? "" : " " + failed));
		}
	}

	/** Спросить свободных охотников по очереди и согласиться на цену. */
	private static Job hire(Player customer, String text) throws InterruptedException
	{
		final Ask ask = PhantomServiceModel.parse(text, List.of());
		for (PhantomTemplate template : PhantomData.getInstance().getHunters())
		{
			final Player hunter = PhantomManager.getInstance().getPhantom(template);
			if ((ask == null) || (hunter == null) || (hunter == customer) || (refusal(ask.kind(), customer, hunter, template) != null) || !offer(ask, false, customer, hunter, template))
			{
				continue;
			}
			if (until(() -> JOBS.containsKey(customer.getObjectId()), 5000))
			{
				final Job job = JOBS.get(customer.getObjectId());
				if ((job != null) && answer(job, customer, hunter, "да"))
				{
					return job;
				}
			}
		}
		LOGGER.info("SelfTest SERVICE: nobody takes «" + text + "».");
		return null;
	}

	/** Дождаться расчёта; {@code walker} всё это время идёт за исполнителем. */
	private static boolean over(Job job, Player walker, long time) throws InterruptedException
	{
		return until(() -> ((walker == null) || follow(job, walker)) && !current(job), time);
	}

	private static boolean follow(Job job, Player customer)
	{
		final Player worker = World.getPlayer(job.worker);
		if ((worker != null) && !customer.isMoving() && !customer.isDead() && (customer.calculateDistance2D(worker) > 250) && (customer.calculateDistance2D(worker) < 3000))
		{
			customer.setRunning();
			customer.getAI().setIntentionMoveTo(worker.getLocation());
		}
		return true;
	}

	private static String told(Job job, long spent)
	{
		return job == null ? "никто не взялся" : job.template.getName() + ", " + job.end + ", цена " + job.price + ", заработал " + job.earned + ", у заказчика ушло " + spent;
	}

	private static int check(List<String> failed, boolean good, String what)
	{
		LOGGER.info("SelfTest SERVICE: " + (good ? "OK " : "WRONG ") + what);
		if (!good)
		{
			failed.add(what);
		}
		return good ? 1 : 0;
	}

	private static boolean until(BooleanSupplier condition, long time) throws InterruptedException
	{
		final long end = System.currentTimeMillis() + time;
		while (!condition.getAsBoolean())
		{
			if (System.currentTimeMillis() > end)
			{
				return false;
			}
			Thread.sleep(250);
		}
		return true;
	}
}
