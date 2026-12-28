// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.custom.FakePlayersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.ChatBroadcastType;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * L2Hub: болтовня напарников (этап 4) — шёпот и чат пати, приказы словами, реплики на события.<br>
 * Шёпот напарнику ({@code ChatWhisper}) и чат пати с напарником ({@code ChatParty}) приходят сюда. Сначала {@link PhantomOrders}: понятный приказ своего владельца выполняется сразу, мозги ({@code launcher/l2hub/brain.py}) только отвечают в характере.
 * Остальное — в мозги; тег приказа в их ответе ({@code [[STAY]]}) выполняется, если говорил владелец.<br>
 * В чате пати без имени отвечает тот напарник, с которым игрок уже говорит, а если в пати кроме него только напарники — любой; с именем или прозвищем — названный.<br>
 * Общий (белый) чат рядом ({@code ChatGeneral}): напарники из пати, кто стоит рядом, слышат его так же, как чат пати, и отвечают вслух; охотник рядом — если назвали, а без имени изредка встревает сам.<br>
 * События (вступил в пати, новый уровень владельца, смерть, рес, отдых) — реплика с кулдауном и общим бюджетом в минуту; мозги недоступны — заготовка.<br>
 * Охотник заговаривает первым ({@link PhantomInitiative} решает, здесь — реплика): ответ игрока без имени уходит ему, как в разговоре.<br>
 * Все реплики вслух идут через {@link #sayNear} и записываются в {@link PhantomQuiet}: непрошеные (мысль вслух, обидчик мимо, встрял, заговорил первым) ждут тишины в округе.
 */
public class PhantomChat
{
	private static final Logger LOGGER = Logger.getLogger(PhantomChat.class.getName());

	/** Сообщение без имени в чате пати — продолжение разговора с напарником, который отвечал этому игроку не раньше этого. */
	private static final long CONVERSATION_WINDOW = 120000;
	/** Сколько слышно общий чат — как у игроков. */
	private static final int SAY_RANGE = 1250;
	private static final Pattern TAG = Pattern.compile("\\[\\[([A-Z]+)\\]\\]");
	/** «Разум 2.0», шаг 6: новая цена в лавке [[TRADE]] из ответа мозгов разговора (brain.py дописывает её в конец, ответ может быть одним тегом). */
	private static final Pattern PRICE = Pattern.compile("\\[\\[\\s*PRICE[\\s:]+(\\d{1,12})\\s*\\]\\]");
	/** События охотника, которые он говорит сам, без повода от игрока: ждут тишины в округе ({@link PhantomQuiet}). */
	private static final Set<String> UNSOLICITED_EVENTS = Set.of("GRUDGE");

	public enum Event
	{
		/** Вступил в пати. */
		JOINED(false, 1),
		/** Владелец получил уровень. */
		OWNER_LEVEL_UP(true, 1),
		/** Владелец погиб. */
		OWNER_DIED(true, 1),
		/** У владельца мало HP (говорит хилер). */
		OWNER_LOW_HP(true, 3),
		/** Напарника убили. */
		DIED(false, 1),
		/** Напарника подняли. */
		REVIVED(false, 1),
		/** Сел на MP. */
		REST(false, 2),
		/** Сказали качать, а вокруг пусто: повёл на другой спот. */
		HUNT_EMPTY(false, 1);

		/** Общее для пати владельца: из напарников говорит один. */
		final boolean partyWide;
		/** Кулдаун события — столько {@link PhantomPartyConfig#PHANTOM_EVENT_COOLDOWN}. */
		final int cooldownFactor;

		Event(boolean partyWide, int cooldownFactor)
		{
			this.partyWide = partyWide;
			this.cooldownFactor = cooldownFactor;
		}
	}

	private static final String[] CHAT_FALLBACK =
	{
		"ага",
		"угу",
		"щас, погоди",
		")"
	};

	private static final Map<Order, String> ORDER_FALLBACK = new EnumMap<>(Order.class);
	static
	{
		ORDER_FALLBACK.put(Order.FOLLOW, "иду");
		ORDER_FALLBACK.put(Order.STAY, "стою");
		ORDER_FALLBACK.put(Order.ASSIST, "понял");
		ORDER_FALLBACK.put(Order.BUFF, "бафаю");
		ORDER_FALLBACK.put(Order.HEAL, "хилю");
		ORDER_FALLBACK.put(Order.RES, "ща подниму");
		ORDER_FALLBACK.put(Order.SIT, "сажусь");
		ORDER_FALLBACK.put(Order.STAND, "встаю");
		ORDER_FALLBACK.put(Order.LEAVE, "ну пока, зови если что");
		ORDER_FALLBACK.put(Order.HUNT, "го, мочим всех");
		ORDER_FALLBACK.put(Order.LEAD, "го за мной, щас натаскаем");
	}

	/** Кто кому последним отвечал: (фантом, игрок) → время. */
	private final Map<Long, Long> _lastReply = new ConcurrentHashMap<>();
	/** Событие → не раньше чем. */
	private final Map<String, Long> _eventCooldowns = new ConcurrentHashMap<>();
	/** Последний крик в торговый чат по регионам: директор чата ({@link PhantomChatFlow}) не перебивает. */
	private final Map<Integer, Long> _lastShout = new ConcurrentHashMap<>();
	/** Запросы к мозгам на события за последнюю минуту. */
	private final Deque<Long> _eventCalls = new ArrayDeque<>();

	static
	{
		ORDER_FALLBACK.put(Order.MANA, "лью ману");
		ORDER_FALLBACK.put(Order.NOMANA, "ок, дальше просто лечу");
		ORDER_FALLBACK.put(Order.CUBICS, "ща кубики");
	}

	protected PhantomChat()
	{
	}

	/**
	 * Шёпот напарнику (из {@code ChatWhisper}): у фантома нет клиента, отвечает этот класс.
	 * @param speaker кто пишет
	 * @param phantom напарник
	 * @param text что написал
	 */
	/** Герою хозяина велено молчать ({@code HunterPilotTalk}). */
	private static boolean mute(Player phantom)
	{
		return !PhantomHuntersConfig.HUNTER_PILOT_TALK && PhantomGuests.is(phantom);
	}
	
	public void onWhisper(Player speaker, Player phantom, String text)
	{
		// Хозяин смотрит за своим героем: шёпот ему виден, как всегда.
		if (PhantomGuests.watched(phantom))
		{
			phantom.sendPacket(new CreatureSay(speaker, ChatType.WHISPER, speaker.getName(), text));
		}
		if (mute(phantom))
		{
			return;
		}
		PhantomFarLife.getInstance().wake(phantom, "whisper");
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		if (template == null)
		{
			return;
		}
		// Вторая проверка Танатоса (раздел 4.238): ответ ему на встрече и урок новичку.
		if (PhantomTrial.getInstance().heard(speaker, text, phantom))
		{
			return;
		}
		// Танатос (раздел 4.45, «Голос»): отвечает сам, редко.
		if (template.isReaper())
		{
			PhantomThanatos.getInstance().onWhisper(speaker, phantom, text);
			return;
		}
		if (PhantomOutcast.child(phantom))
		{
			PhantomOutcast.getInstance().talk(speaker, phantom, "whisper", text);
			return;
		}

		// «+» и «возьми» патилидеру, который только что кричал (раздел 4.236).
		if (template.isHunter() && PhantomPackCall.onWhisper(speaker, phantom, text))
		{
			return;
		}

		// Пешка у живого мастера: ответ на её просьбу и «готово».
		if (template.isHunter() && PhantomPlayerCrafter.onWhisper(speaker, phantom, text))
		{
			return;
		}

		if (template.isHunter() && (PhantomMarketDeals.onWhisper(speaker, phantom, text) || PhantomRepute.onWhisper(speaker, phantom, text) || PhantomWallet.onWhisper(speaker, phantom, template, text) || PhantomDreams.onWhisper(speaker, phantom, template, text) || PhantomHeroDream.onWhisper(speaker, phantom, text)))
		{
			return;
		}

		// «Чё красный?» (раздел 4.246). Встреча в назначенный час и уговоры словами (HunterMeetings): «завтра в восемь у Гирана».
		if (template.isHunter() && (PhantomRed.onChat(speaker, phantom, "whisper", text) || PhantomMeetings.getInstance().onChat(speaker, phantom, template, "whisper", text)))
		{
			return;
		}

		// Ответ на заданный охотником вопрос о споте: только оценка совета, не команда серверу.
		if (template.isHunter() && PhantomLearning.getInstance().onWhisper(speaker, phantom, text))
		{
			return;
		}

		// Общий квест (HunterQuestTogether): «го на квест» и ответ на приглашение охотника.
		if (template.isHunter() && PhantomQuestTogether.onWhisper(speaker, phantom, text))
		{
			return;
		}

		// Услуги за адену (раздел 4.205): «проведи до Dragon Valley за 50к», ответ на цену, отмена.
		if (template.isHunter() && PhantomServices.onWhisper(speaker, phantom, text))
		{
			return;
		}

		// Кланы охотников (раздел 4.50): «возьми в клан» — решает глава, слова — мозгам.
		if (template.isHunter() && PhantomHunterClans.getInstance().onWhisper(speaker, phantom, text))
		{
			return;
		}

		// Друг просит зайти вторым героем (раздел 4.188).
		if (template.isHunter() && PhantomPersons.getInstance().onWhisper(speaker, phantom, text))
		{
			return;
		}

		// Поручение напарнику (раздел 4.203): «сгоняй за сосками», ответ на его вопрос, отмена.
		if (PhantomErrands.onChat(speaker, Map.of(template, phantom), List.of(template), text))
		{
			return;
		}

		// Песни, танцы и бафы словами: «танцы магам», «какие у тебя бафы?».
		if (PhantomBuffTalk.onChat(speaker, Map.of(template, phantom), List.of(template), text, true))
		{
			return;
		}

		// Ответ тому, кто сам попросился в пати (HunterSupportCalls): «го», «нет». После всех, кто ждёт своего «ок»: услуги, мастера, встречи, квеста.
		if (template.isHunter() && PhantomSupportCalls.getInstance().onChat(speaker, phantom, template, "whisper", text, System.currentTimeMillis()))
		{
			return;
		}

		final List<Order> asked = PhantomOrders.parse(text);
		final List<Order> orders = asked.stream().filter(order -> PhantomCompanionManager.getInstance().mayOrder(speaker, template, order)).toList();
		if (orders.isEmpty() && asked.stream().anyMatch(order -> PhantomCompanionManager.getInstance().obeysAnother(speaker, template, order)))
		{
			PhantomCompanionManager.whisper(phantom, speaker, PhantomSpeech.format("тут %s рулит, скажи ему", phantom.getParty().getLeader().getName()));
			return;
		}
		final boolean owner = !orders.isEmpty() || PhantomCompanionManager.getInstance().obeys(speaker, template);
		final String note = execute(speaker, template, orders);
		talk(speaker, phantom, template, "whisper", text, orders, note, owner);
	}

	/**
	 * Сообщение в чат пати (из {@code ChatParty}): отвечает и выполняет приказы кто-то из напарников в этой пати.
	 * @param speaker кто пишет (живой игрок)
	 * @param text что написал
	 */
	public void onPartyChat(Player speaker, String text)
	{
		if (!speaker.isInParty() || PhantomManager.getInstance().isPhantom(speaker))
		{
			return;
		}
		if (CompanionRegroup.onPartyChat(speaker, text) || !PhantomsConfig.PHANTOMS_ENABLED)
		{
			return;
		}

		final Map<PhantomTemplate, Player> phantoms = new LinkedHashMap<>();
		boolean othersHuman = false;
		for (Player member : speaker.getParty().getMembers())
		{
			if (member == speaker)
			{
				continue;
			}

			final PhantomTemplate template = PhantomManager.getInstance().isPhantom(member) ? PhantomData.getInstance().getTemplate(member.getName()) : null;
			if (template != null)
			{
				phantoms.put(template, member);
			}
			else
			{
				othersHuman = true;
			}
		}

		route(speaker, text, phantoms, othersHuman, "party");
	}

	/**
	 * Сообщение в чат клана (из {@code ChatClan}): охотники клана в мире слышат его и отвечают туда же ({@link PhantomClans}, раздел 4.41) — как в пати:
	 * названный, без имени — тот, с кем игрок уже говорит, а если других живых в сети нет — любой.
	 * @param speaker кто пишет (живой игрок)
	 * @param text что написал
	 */
	public void onClanChat(Player speaker, String text)
	{
		final Clan clan = speaker.getClan();
		// Бой за форт: «собрались», «на командира», «отходим», «за мной» от живого главы.
		if (PhantomsConfig.PHANTOMS_ENABLED && (clan != null) && PhantomFort.getInstance().onClanChat(speaker, clan, text))
		{
			return;
		}
		if (!PhantomsConfig.PHANTOMS_ENABLED || !PhantomHuntersConfig.HUNTER_CLAN_JOIN || (clan == null) || (PhantomManager.getInstance().isPhantom(speaker) && !PhantomClans.getInstance().isTestPlayer(speaker)))
		{
			return;
		}

		// Дуэль кланов: «я в деле», «без меня», «вызываем …».
		if (PhantomClanDuels.getInstance().onClanChat(speaker, clan, text))
		{
			return;
		}
		// Зов на вылазку и отбой: отвечают те, кто идёт.
		if (PhantomSorties.getInstance().onClanCall(speaker, clan, text))
		{
			return;
		}

		final Map<PhantomTemplate, Player> phantoms = new LinkedHashMap<>();
		boolean othersHuman = false;
		for (ClanMember member : clan.getMembers())
		{
			final Player player = member.getPlayer();
			if ((player == null) || (player == speaker) || !player.isOnline())
			{
				continue;
			}

			final PhantomTemplate template = PhantomManager.getInstance().isPhantom(player) ? PhantomData.getInstance().getTemplate(player.getName()) : null;
			if (template != null)
			{
				if (template.isHunter() && !player.isDead())
				{
					phantoms.put(template, player);
				}
			}
			else if (!player.isInOfflineMode())
			{
				othersHuman = true;
			}
		}

		route(speaker, text, phantoms, othersHuman, "clan");
	}

	/**
	 * Сообщение в общий чат рядом (из {@code ChatGeneral}, если к нему не взялись фейки и «лфм»).<br>
	 * Напарники из пати говорящего, кто стоит рядом, слышат его как чат пати: слушаются приказов и отвечают вслух.
	 * Охотник рядом отвечает, если его назвали или он уже говорит с этим игроком; без этого изредка встревает сам — только когда рядом нет других живых игроков.
	 * @param speaker кто пишет (живой игрок)
	 * @param text что написал
	 */
	public void onGeneralChat(Player speaker, String text)
	{
		if (!PhantomsConfig.PHANTOMS_ENABLED || PhantomManager.getInstance().isPhantom(speaker))
		{
			return;
		}
		// История Танатоса слышит всегда: выключатель — о болтовне пешек, а не о том, что сказал живой.
		final boolean heard = PhantomOutcast.getInstance().heard(speaker, text);
		if (!PhantomPartyConfig.PHANTOM_GENERAL_CHAT)
		{
			return;
		}
		PhantomChatBank.getInstance().humanSpoke(speaker);
		if (heard)
		{
			return;
		}

		final Map<PhantomTemplate, Player> mates = new LinkedHashMap<>();
		final Map<PhantomTemplate, Player> strangers = new LinkedHashMap<>();
		boolean othersHuman = false;
		for (Player player : World.getVisibleObjectsInRange(speaker, Player.class, SAY_RANGE))
		{
			if (player == speaker)
			{
				continue;
			}

			final PhantomTemplate template = PhantomManager.getInstance().isPhantom(player) ? PhantomData.getInstance().getTemplate(player.getName()) : null;
			if (template == null)
			{
				othersHuman |= player.isOnline() && !player.isInOfflineMode();
			}
			else if (speaker.isInParty() && (player.getParty() == speaker.getParty()))
			{
				mates.put(template, player);
			}
			else
			{
				strangers.put(template, player);
			}
		}

		// «+» тому, кто рядом кричал (раздел 4.236). Со своими напарниками и посреди разговора с другим это просто слово.
		final PhantomTemplate listener = recentPartner(speaker, strangers);
		if (mates.isEmpty() && ((listener == null) || PhantomPackCall.calls(strangers.get(listener))) && PhantomPackCall.onShout(speaker, text, true))
		{
			return;
		}

		// Назван только кто-то чужой — отвечает он, а не напарники.
		final List<PhantomTemplate> named = PhantomOrders.addressed(text, strangers.keySet());

		// Без имён и приказов: игрок сейчас говорит с охотником (тот ему ответил или сам заговорил первым), а с напарниками разговора нет — отвечает охотник.
		if (named.isEmpty() && PhantomOrders.addressed(text, mates.keySet()).isEmpty() && PhantomOrders.parse(text).isEmpty() && (recentPartner(speaker, mates) == null))
		{
			final PhantomTemplate partner = recentPartner(speaker, strangers);
			if (partner != null)
			{
				talk(speaker, strangers.get(partner), partner, "say", text, List.of(), null, PhantomCompanionManager.getInstance().isOwner(speaker, partner));
				return;
			}
		}

		if ((named.isEmpty() || !PhantomOrders.addressed(text, mates.keySet()).isEmpty()) && route(speaker, text, mates, othersHuman, "say"))
		{
			return;
		}
		if ((named.isEmpty() && PhantomTownChat.onCall(speaker, text)) || strangers.isEmpty())
		{
			return;
		}

		PhantomTemplate replier = named.isEmpty() ? recentPartner(speaker, strangers) : named.get(0);
		if (replier != null)
		{
			talk(speaker, strangers.get(replier), replier, "say", text, List.of(), null, PhantomCompanionManager.getInstance().isOwner(speaker, replier));
			return;
		}

		// Без имени: изредка встревает кто-то свободный, если рядом нет других живых — в чужой разговор охотники не лезут.
		final long now = System.currentTimeMillis();
		final String speakerKey = "say:" + speaker.getObjectId();
		if (othersHuman || (Rnd.get(100) >= PhantomPartyConfig.PHANTOM_OVERHEAR_CHANCE) || (!brainEnabled() && !PhantomChatBank.getInstance().needed()) || !cooled(speakerKey, now))
		{
			return;
		}

		final List<PhantomTemplate> free = new ArrayList<>();
		for (Map.Entry<PhantomTemplate, Player> entry : strangers.entrySet())
		{
			// Усталый и настороженный не встревают; вокруг только что говорили — тоже нет (патч 0026).
			final Player phantom = entry.getValue();
			final PhantomMood mood = PhantomHunterManager.getInstance().mood(phantom);
			if (!phantom.isDead() && !phantom.isInCombat() && cooled("overhear:" + phantom.getObjectId(), now) && ((mood == null) || mood.overhears()) && PhantomQuiet.getInstance().allowed(phantom, PhantomQuiet.OVERHEARD, now))
			{
				free.add(entry.getKey());
			}
		}
		if (free.isEmpty() || !eventBudget(now))
		{
			return;
		}

		replier = free.get(Rnd.get(free.size()));
		final Player phantom = strangers.get(replier);
		_eventCooldowns.put(speakerKey, now + (PhantomPartyConfig.PHANTOM_OVERHEAR_PLAYER_COOLDOWN * 1000L));
		_eventCooldowns.put("overhear:" + phantom.getObjectId(), now + (PhantomPartyConfig.PHANTOM_OVERHEAR_COOLDOWN * 1000L));
		talk(speaker, phantom, replier, "overheard", text, List.of(), null, false);
	}

	/**
	 * Кто из фантомов отвечает и что выполняет. Приказы — только своим напарникам: названным, а без имени — тем, чья это работа (баф — бафферу, хил и рес — хилеру).
	 * Разговор — названному, без имени — тому, с кем игрок уже говорит, а если других живых рядом нет — любому.
	 * @param channel куда отвечать: {@code party} — в чат пати, {@code clan} — в чат клана, {@code say} — вслух рядом
	 * @return {@code true}, если кто-то взялся ответить
	 */
	private boolean route(Player speaker, String text, Map<PhantomTemplate, Player> phantoms, boolean othersHuman, String channel)
	{
		if (phantoms.isEmpty())
		{
			return false;
		}

		final List<PhantomTemplate> addressed = PhantomOrders.addressed(text, phantoms.keySet());
		if ("party".equals(channel) && (PhantomSiege.getInstance().onStay(speaker, text) || PhantomPackTown.onChat(speaker, text) || PhantomPartyLead.onChat(speaker, text)))
		{
			return true;
		}
		// «Отходим» и «держимся» (раздел 4.236): короткое слово посреди боя, раньше всяких разговоров.
		if (!"clan".equals(channel) && PhantomPartyRetreat.onChat(speaker, text))
		{
			return true;
		}
		if (!"clan".equals(channel) && (PhantomErrands.onChat(speaker, phantoms, addressed, text) || PhantomServices.onChat(speaker, phantoms, addressed, text)))
		{
			return true;
		}
		if (meets(speaker, phantoms, addressed, othersHuman, channel, text))
		{
			return true;
		}
		if ("party".equals(channel) && PhantomBuffTalk.onChat(speaker, phantoms, addressed, text, false))
		{
			return true;
		}

		final List<Order> orders = PhantomOrders.parse(text);
		if (!orders.isEmpty())
		{
			// Тактику слушают от того, кто командует, а лечить, бафать и лить ману просит любой живой.
			final Map<PhantomTemplate, List<Order>> assigned = new LinkedHashMap<>();
			PhantomTemplate refuses = null;
			for (Order order : orders)
			{
				final List<PhantomTemplate> able = new ArrayList<>();
				for (PhantomTemplate template : addressed.isEmpty() ? phantoms.keySet() : addressed)
				{
					if (PhantomCompanionManager.getInstance().mayOrder(speaker, template, order))
					{
						able.add(template);
					}
					else if ((refuses == null) && PhantomCompanionManager.getInstance().obeysAnother(speaker, template, order))
					{
						refuses = template;
					}
				}
				for (PhantomTemplate template : able.isEmpty() ? able : addressed.isEmpty() ? executors(order, able) : able)
				{
					assigned.computeIfAbsent(template, t -> new ArrayList<>()).add(order);
				}
			}
			if (assigned.isEmpty() && (refuses != null))
			{
				final Player phantom = phantoms.get(refuses);
				PhantomCompanionManager.partySay(phantom, PhantomSpeech.format("тут %s рулит, скажи ему", phantom.getParty().getLeader().getName()));
				return true;
			}

			// Ведёт пешка: приказов живого не слушают, но подсказывают, как взять управление.
			if (assigned.isEmpty() && "party".equals(channel) && orders.stream().anyMatch(PhantomOrders::tactical) && PhantomPartyLead.hint(speaker))
			{
				return true;
			}

			if (!assigned.isEmpty())
			{
				boolean replied = false;
				for (Map.Entry<PhantomTemplate, List<Order>> entry : assigned.entrySet())
				{
					final String note = execute(speaker, entry.getKey(), entry.getValue());
					if (!replied)
					{
						// Отвечает один — первый исполнитель; остальные выполняют молча.
						replied = true;
						talk(speaker, phantoms.get(entry.getKey()), entry.getKey(), channel, text, entry.getValue(), note, true);
					}
				}
				return true;
			}
		}

		PhantomTemplate replier = addressed.isEmpty() ? null : addressed.get(0);
		if (replier == null)
		{
			replier = recentPartner(speaker, phantoms);
		}
		if ((replier == null) && !othersHuman)
		{
			final List<PhantomTemplate> all = new ArrayList<>(phantoms.keySet());
			replier = all.get(Rnd.get(all.size()));
		}
		if (replier == null)
		{
			return false;
		}

		talk(speaker, phantoms.get(replier), replier, channel, text, List.of(), null, PhantomCompanionManager.getInstance().obeys(speaker, replier));
		return true;
	}

	/** Встреча и уговоры словами ({@link PhantomMeetings}): отвечает названный, без имени — с кем игрок уже говорит, а в пати без других живых — первый охотник. */
	private boolean meets(Player speaker, Map<PhantomTemplate, Player> phantoms, List<PhantomTemplate> addressed, boolean othersHuman, String channel, String text)
	{
		if (!PhantomMeetings.enabled())
		{
			return false;
		}
		PhantomTemplate one = addressed.isEmpty() ? recentPartner(speaker, phantoms) : addressed.get(0);
		if ((one == null) && !othersHuman && !"clan".equals(channel))
		{
			one = phantoms.keySet().stream().filter(PhantomTemplate::isHunter).findFirst().orElse(null);
		}
		return (one != null) && PhantomMeetings.getInstance().onChat(speaker, phantoms.get(one), one, channel, text);
	}

	/**
	 * Приказ кнопкой из окна .buddy: выполняется и озвучивается в чате пати так же, как сказанный словами.
	 * @param owner владелец
	 * @param template напарник
	 * @param order приказ
	 * @param said как он звучал бы словами — для мозгов («бафни»)
	 */
	public void command(Player owner, PhantomTemplate template, Order order, String said)
	{
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if (phantom == null)
		{
			return;
		}

		if (PhantomCompanionManager.getInstance().obeysAnother(owner, template, order))
		{
			PhantomCompanionManager.partySay(phantom, PhantomSpeech.format("тут %s рулит, скажи ему", phantom.getParty().getLeader().getName()));
			return;
		}
		if (PhantomOrders.tactical(order))
		{
			CompanionRegroup.cancel(owner);
		}
		final List<Order> orders = List.of(order);
		talk(owner, phantom, template, "party", said, orders, execute(owner, template, orders), true);
	}

	/**
	 * Реплика напарника на событие: с кулдауном и бюджетом в минуту; без мозгов — заготовка.
	 * @param phantom напарник
	 * @param owner владелец
	 * @param event событие
	 * @param what что случилось — для мозгов, от лица напарника («у тебя кончается MP, ты садишься отдохнуть»)
	 * @param fallback заготовка, если мозги недоступны; {@code null} — промолчать
	 */
	public void event(Player phantom, Player owner, Event event, String what, String fallback)
	{
		// Пати охотников (патч 0036): лидер — охотник, живых в пати нет — реплику в чат пати никто не услышит, модель не звать.
		if (PhantomManager.getInstance().isPhantom(owner))
		{
			return;
		}
		// Мозги знают Танатоса взрослым: пока растёт, говорит только своими строками.
		if (PhantomOutcast.child(phantom))
		{
			return;
		}

		final long now = System.currentTimeMillis();
		final String key = (event.partyWide ? "o" + owner.getObjectId() : "p" + phantom.getObjectId()) + ":" + event;
		final Long until = _eventCooldowns.get(key);
		if ((until != null) && (now < until))
		{
			return;
		}
		_eventCooldowns.put(key, now + (PhantomPartyConfig.PHANTOM_EVENT_COOLDOWN * 1000L * event.cooldownFactor));

		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		if ((template == null) || !brainEnabled() || !eventBudget(now))
		{
			sayEvent(phantom, owner, event, fallback);
			return;
		}

		final boolean isOwner = PhantomCompanionManager.getInstance().isOwner(owner, template);
		askPair(phantom, owner, request(owner, phantom, template, "event", what, null, isOwner), reply ->
		{
			final String text = TAG.matcher(reply).replaceAll("").strip();
			if (!text.isEmpty())
			{
				say(phantom, owner, "event", text);
			}
		}, () -> sayEvent(phantom, owner, event, fallback));
	}

	/**
	 * Мозгов нет, не ответили или кончился бюджет: строка банка реплик, нет её — заготовка.
	 */
	private static void sayEvent(Player phantom, Player owner, Event event, String fallback)
	{
		final String line = PhantomChatBank.getInstance().event(phantom, event, fallback);
		if (line != null)
		{
			say(phantom, owner, "event", line);
		}
	}

	/**
	 * Реплика охотника в общий чат рядом (ПвП: напали, убили, обидчик повержен, обидчик проходит мимо). Кулдаун — на пару «охотник — игрок» и вид события; без мозгов или сверх бюджета — заготовка.
	 * @param hunter охотник
	 * @param other игрок, о котором речь (он же собеседник для мозгов: событие попадает в память их разговора)
	 * @param kind вид события
	 * @param what что случилось — от лица охотника
	 * @param fallback заготовка или {@code null}
	 * @param cooldown не чаще, мс
	 */
	public void hunterEvent(Player hunter, Player other, String kind, String what, String fallback, long cooldown)
	{
		hunterEvent(hunter, other, kind, what, fallback, cooldown, false);
	}

	/**
	 * @param hunter охотник
	 * @param other игрок, о котором речь
	 * @param kind вид события
	 * @param what что случилось — от лица охотника
	 * @param fallback заготовка или {@code null}
	 * @param cooldown не чаще, мс
	 * @param whisper ответить игроку шёпотом (пати по крику), а не в общий чат рядом
	 */
	public void hunterEvent(Player hunter, Player other, String kind, String what, String fallback, long cooldown, boolean whisper)
	{
		if ("ATTACKED".equals(kind) && CombatEventPolicy.sanctioned(hunter, other)) return;
		// Шёпот не дойдёт — и модель звать незачем.
		if (whisper && ignores(other, hunter))
		{
			return;
		}
		// Обидчик мимо — непрошеная реплика: вокруг только что говорили — подождать.
		event(hunter, other, kind, what, fallback, cooldown, !whisper && UNSOLICITED_EVENTS.contains(kind), text -> sayHunter(hunter, other, kind, text, whisper));
	}

	/**
	 * Охотник говорит о клане в чат клана ({@link PhantomClans}: вступил, уходит). Кулдаун и бюджет — как у {@link #hunterEvent}.
	 * @param hunter охотник
	 * @param other игрок, о котором речь
	 * @param clan клан: уходящий говорит в чат клана, в котором уже не состоит
	 * @param kind вид события
	 * @param what что случилось — от лица охотника
	 * @param fallback заготовка или {@code null}
	 * @param cooldown не чаще, мс
	 */
	public void clanEvent(Player hunter, Player other, Clan clan, String kind, String what, String fallback, long cooldown)
	{
		event(hunter, other, kind, what, fallback, cooldown, false, text -> clan.broadcastCSToOnlineMembers(new CreatureSay(hunter, ChatType.CLAN, hunter.getName(), text), hunter));
	}

	/**
	 * @param unsolicited непрошеная реплика: вокруг только что говорили — промолчать (кулдаун не ставится, повод вернётся на следующем проходе)
	 * @param out куда сказать
	 */
	private void event(Player hunter, Player other, String kind, String what, String fallback, long cooldown, boolean unsolicited, Consumer<String> out)
	{
		if (mute(hunter))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final String key = CombatEventPolicy.key(hunter.getObjectId(), other.getObjectId(), kind);
		final Long until = _eventCooldowns.get(key);
		if ((until != null) && (now < until))
		{
			return;
		}
		if (PhantomOutcast.child(hunter))
		{
			return;
		}
		if (unsolicited && !PhantomQuiet.getInstance().allowed(hunter, kind, now))
		{
			return;
		}
		if (!CombatEventPolicy.reserve(_eventCooldowns, key, now, cooldown)) return;

		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		if ((template == null) || !brainEnabled() || !eventBudget(now))
		{
			sayHunterEvent(hunter, kind, fallback, out);
			return;
		}

		askPair(hunter, other, request(other, hunter, template, "event", what, null, false), reply ->
		{
			final String text = TAG.matcher(reply).replaceAll("").strip();
			if (!text.isEmpty())
			{
				out.accept(text);
			}
		}, () -> sayHunterEvent(hunter, kind, fallback, out));
	}

	/**
	 * Мозгов нет, не ответили или кончился бюджет: заготовка, изредка строка банка реплик.
	 */
	private static void sayHunterEvent(Player hunter, String kind, String fallback, Consumer<String> out)
	{
		final String line = PhantomChatBank.getInstance().hunterEvent(hunter, kind, fallback);
		if (line != null)
		{
			out.accept(line);
		}
	}

	private static void sayHunter(Player hunter, Player other, String kind, String text, boolean whisper)
	{
		// Отложенный ответ может прийти уже после входа пешки на арену.
		if ("ATTACKED".equals(kind) && CombatEventPolicy.sanctioned(hunter, other)) return;
		if (whisper)
		{
			if (other.isOnline() && !ignores(other, hunter))
			{
				LOGGER.info(PhantomChat.class.getSimpleName() + ": " + kind + " " + hunter.getName() + " whispers to " + other.getName() + ": «" + text + "»");
				other.sendPacket(new CreatureSay(hunter, ChatType.WHISPER, hunter.getName(), text));
			}
			return;
		}
		sayNear(hunter, text, kind);
	}

	/**
	 * Как в штатном {@code ChatWhisper}: слова пешки — такие же слова игрока, и глушить их живой вправе.
	 * @return слушатель занёс говорящего в чёрный список, отказался от всех сообщений или в режиме тишины
	 */
	static boolean ignores(Player listener, Player speaker)
	{
		return BlockList.isBlocked(listener, speaker) || listener.isSilenceMode(speaker.getObjectId());
	}

	/**
	 * Вслух в общий чат рядом; реплика записывается в тишину в округе ({@link PhantomQuiet}).
	 * @param topic тема или вид реплики
	 */
	private static void sayNear(Player speaker, String text, String topic)
	{
		PhantomChatBank.getInstance().spoke(speaker, topic);
		PhantomQuiet.getInstance().said(speaker, topic, System.currentTimeMillis());
		final CreatureSay say = new CreatureSay(speaker, ChatType.GENERAL, speaker.getName(), text);
		World.forEachVisibleObjectInRange(speaker, Player.class, 1250, player ->
		{
			if (!BlockList.isBlocked(player, speaker))
			{
				player.sendPacket(say);
			}
		});
		PhantomGestures.getInstance().onSaid(speaker, text);
	}

	/**
	 * Заготовка охотника вслух в общий чат рядом, без мозгов (дуэль охотников, {@link PhantomDuel}).
	 * @param topic тема или вид реплики
	 */
	void hunterSay(Player hunter, String text, String topic)
	{
		if (mute(hunter))
		{
			return;
		}
		sayNear(hunter, PhantomSpeech.line(text), topic);
	}

	/**
	 * Охотник заговаривает первым ({@link PhantomInitiative}): правила уже разрешили, здесь — реплика модели вслух в общий чат рядом, в общем бюджете событий.
	 * Модель промолчала, мозги недоступны или бюджет исчерпан — тишина, без заготовок: дежурное «привет» хуже молчания.
	 * @param hunter охотник
	 * @param player к кому он обращается
	 * @param template шаблон охотника
	 * @param what что он видит — для мозгов, от его лица
	 * @param onSaid охотник что-то сказал: ждать ответа
	 * @param onLeft освободить место, если кто-то вышел, пока ждали ответ
	 */
	void initiative(Player hunter, Player player, PhantomTemplate template, String what, Runnable onSaid, Runnable onLeft)
	{
		if (mute(hunter))
		{
			return;
		}
		if (PhantomOutcast.child(hunter))
		{
			return;
		}
		// Пока мозги отвечали «знакомы ли», рядом кто-то заговорил — промолчать (патч 0026).
		final long now = System.currentTimeMillis();
		if (!PhantomQuiet.getInstance().allowed(hunter, PhantomQuiet.INITIATIVE, now))
		{
			LOGGER.info(PhantomInitiative.class.getSimpleName() + ": " + hunter.getName() + " -> " + player.getName() + ": рядом только что говорили — промолчал.");
			return;
		}
		if (!brainEnabled() || !eventBudget(now))
		{
			return;
		}

		askPair(hunter, player, request(player, hunter, template, "initiative", what, null, false), reply ->
		{
			final String line = TAG.matcher(reply).replaceAll("").strip();
			if (line.isEmpty() || hunter.isDead())
			{
				return;
			}

			// Ответ игрока без имени уйдёт этому охотнику; сам охотник следом не встревает.
			final long saidAt = System.currentTimeMillis();
			_lastReply.put(pair(hunter, player), saidAt);
			_eventCooldowns.put("overhear:" + hunter.getObjectId(), saidAt + (PhantomPartyConfig.PHANTOM_OVERHEAR_COOLDOWN * 1000L));
			sayNear(hunter, line, PhantomQuiet.INITIATIVE);
			onSaid.run();
		}, () ->
		{
			// Мозги недоступны — охотник молчит и качается дальше.
		}, onLeft, 0);
	}

	/**
	 * Перепалка или привет между охотниками ({@link PhantomBanter} решил, патч 0033): первый говорит вслух, второй через 2–5 с отвечает в своём отношении.
	 * Без заготовок: мозги молчат или недоступны — тишина. Обе реплики — в бюджете событий и в памяти пары у мозгов.
	 * @param first кто начинает
	 * @param second к кому обращается
	 * @param template шаблон первого
	 * @param enemy первый видит во втором врага (иначе — друга)
	 */
	void banter(Player first, Player second, PhantomTemplate template, boolean enemy)
	{
		banter(first, second, template, "рядом " + PhantomHunterManager.describe(second) + " — такой же игрок, как ты, " + (enemy ? "ты на него в обиде" : "ты ему благодарен") + "; вокруг стоят и слышат другие игроки");
	}

	/**
	 * Охотник говорит другому охотнику вслух по ситуации (патч 0037: зовёт в пати, отжали моба), второй через 2–5 с отвечает в своём отношении.
	 * @param first кто говорит
	 * @param second кому
	 * @param template шаблон первого
	 * @param what ситуация — для мозгов, от лица первого
	 */
	void banter(Player first, Player second, PhantomTemplate template, String what)
	{
		dialogue(first, second, template, "banter", what, "say", null);
	}

	/**
	 * Предъява за моба (патч 0037, {@link PhantomNeighbors}): обиженный говорит, отжавший отвечает так, как решил сервер (бросок × вспыльчивость), — «сорян» или «пнх».
	 * Последствия ({@code after}) — после ответа; мозги молчат, недоступны или бюджет кончился — сразу, без слов.
	 * @param victim у кого отжали
	 * @param taker кто отжал
	 * @param template шаблон обиженного
	 * @param what ситуация — для мозгов, от лица обиженного
	 * @param rude отжавший посылает (иначе извиняется и уходит)
	 * @param after последствия: очко отношения, уход на другой спот, махач
	 */
	void warn(Player victim, Player taker, PhantomTemplate template, String what, boolean rude, Runnable after)
	{
		dialogue(victim, taker, template, "banter", what, rude ? "retort_rude" : "retort_sorry", after);
	}

	/**
	 * Две реплики вслух: первый по ситуации, второй через 2–5 с отвечает ему. {@code after} — ровно один раз: после ответа второго или сразу, если разговора не вышло.
	 */
	private void dialogue(Player first, Player second, PhantomTemplate template, String firstChannel, String what, String secondChannel, Runnable after)
	{
		if (PhantomOutcast.child(first) || PhantomOutcast.child(second))
		{
			if (after != null)
			{
				after.run();
			}
			return;
		}
		final Runnable done = after == null ? () ->
		{
		} : after;
		if (!brainEnabled() || !eventBudget(System.currentTimeMillis()))
		{
			done.run();
			return;
		}

		askPair(first, second, request(second, first, template, firstChannel, what, null, false), reply ->
		{
			final String line = TAG.matcher(reply).replaceAll("").strip();
			final PhantomTemplate secondTemplate = PhantomData.getInstance().getTemplate(second.getName());
			if (line.isEmpty() || first.isDead() || (secondTemplate == null))
			{
				if (!line.isEmpty() && !first.isDead())
				{
					sayNear(first, line, PhantomBanter.TOPIC);
				}
				done.run();
				return;
			}

			sayNear(first, line, PhantomBanter.TOPIC);
			LOGGER.info(PhantomBanter.class.getSimpleName() + ": " + first.getName() + " -> " + second.getName() + ": «" + line + "»");
			ThreadPool.schedule(() ->
			{
				if (!samePair(first, second) || second.isDead() || (second.calculateDistance2D(first) > SAY_RANGE) || !eventBudget(System.currentTimeMillis()))
				{
					done.run();
					return;
				}

				askPair(first, second, request(first, second, secondTemplate, secondChannel, line, null, false), answer ->
				{
					final String text = TAG.matcher(answer).replaceAll("").strip();
					if (!text.isEmpty() && !second.isDead())
					{
						sayNear(second, text, "say");
						LOGGER.info(PhantomBanter.class.getSimpleName() + ": " + second.getName() + " -> " + first.getName() + ": «" + text + "»");
					}
					done.run();
				}, done, done, 0);
			}, Rnd.get(2000, 5000));
		}, done, done, 0);
	}

	/**
	 * @param player игрок
	 * @param now текущее время
	 * @return с игроком сейчас разговаривает кто-то из фантомов (отвечал ему за последние {@value #CONVERSATION_WINDOW} мс)
	 */
	boolean inConversation(Player player, long now)
	{
		final long id = player.getObjectId() & 0xffffffffL;
		for (Map.Entry<Long, Long> entry : _lastReply.entrySet())
		{
			if (((entry.getKey() & 0xffffffffL) == id) && ((now - entry.getValue()) <= CONVERSATION_WINDOW))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Мысль охотника вслух (мозги-стратег) — в общий чат рядом, если вокруг тихо ({@link PhantomQuiet}).
	 * @param hunter охотник
	 * @param text что сказал
	 * @return сказал
	 */
	public boolean hunterSay(Player hunter, String text)
	{
		if (mute(hunter))
		{
			return false;
		}
		if (!PhantomQuiet.getInstance().allowed(hunter, PhantomQuiet.THOUGHT, System.currentTimeMillis()))
		{
			return false;
		}
		sayNear(hunter, text, PhantomQuiet.THOUGHT);
		return true;
	}

	/**
	 * Охотник ищет пати (мозги-стратег): с 20-го уровня — в торговый чат, как у игроков (свой регион или весь мир — по TradeChat в General.ini), младше — в общий чат рядом.
	 * @param hunter охотник
	 * @param text крик
	 * @return куда ушло — для лога
	 */
	public String hunterShout(Player hunter, String text)
	{
		final ChatBroadcastType trade = GeneralConfig.DEFAULT_TRADE_CHAT;
		if ((hunter.getLevel() < 20) || ((trade != ChatBroadcastType.ON) && (trade != ChatBroadcastType.GLOBAL)))
		{
			sayNear(hunter, PhantomSpeech.line(text), "lfp");
			return "general";
		}

		final CreatureSay say = new CreatureSay(hunter, ChatType.TRADE, hunter.getName(), text);
		final int region = MapRegionData.getInstance().getMapRegionLocId(hunter);
		_lastShout.put(trade == ChatBroadcastType.GLOBAL ? -1 : region, System.currentTimeMillis());
		// Готовая заготовка в английском мире уходит своим пакетом: строки выше — под патчем хроники, их не тронуть.
		final CreatureSay said = PhantomSpeech.en() ? new CreatureSay(hunter, ChatType.TRADE, hunter.getName(), PhantomSpeech.line(text)) : say;
		for (Player player : World.getPlayers())
		{
			if ((player != hunter) && !BlockList.isBlocked(player, hunter) && ((trade == ChatBroadcastType.GLOBAL) || ((region == MapRegionData.getInstance().getMapRegionLocId(player)) && (player.getInstanceId() == hunter.getInstanceId()))))
			{
				player.sendPacket(said);
			}
		}
		return "trade";
	}

	/**
	 * @param region регион торгового чата (-1 — весь мир при TradeChat = GLOBAL)
	 * @return когда в нём в последний раз кричали, мс; 0 — не кричали
	 */
	long lastShout(int region)
	{
		return _lastShout.getOrDefault(region, 0L);
	}

	/**
	 * Ответ охотника в торговый чат ({@link PhantomChatFlow}): только мозги и в их бюджете; мозги молчат, недоступны или бюджет кончился — тишина.
	 * @param other кому отвечает
	 * @param hunter кто отвечает
	 * @param channel канал мозгов: {@code banter} — сказать по ситуации, {@code say} — ответить на реплику
	 * @param what ситуация от его лица или реплика
	 * @param said что сказал, или {@code null}
	 */
	void tradeReply(Player other, Player hunter, String channel, String what, Consumer<String> said)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		if ((template == null) || !brainEnabled() || !eventBudget(System.currentTimeMillis()))
		{
			return;
		}

		// Канал для мозгов: торговый чат видит весь регион, а не только те, кто рядом.
		final String body = "{\"chat\":\"trade\"," + request(other, hunter, template, channel, what, null, false).substring(1);
		askPair(hunter, other, body, reply ->
		{
			final String line = TAG.matcher(reply).replaceAll("").strip();
			if (!line.isEmpty() && !hunter.isDead() && hunter.isOnline())
			{
				hunterShout(hunter, line);
				LOGGER.info(PhantomChatFlow.class.getSimpleName() + ": " + hunter.getName() + " -> " + other.getName() + ": «" + line + "»");
				if (said != null)
				{
					said.accept(line);
				}
			}
		}, () ->
		{
			// Мозги недоступны — ветки нет.
		});
	}

	/**
	 * Просьба ({@link PhantomFavors}) или письмо издалека ({@link PhantomFarWhisper}): правила уже разрешили, как у {@link #initiative}. Отличия: просит и мёртвый, письмо уходит шёпотом и не становится адресатом для ответа без имени.
	 * Модель промолчала, мозги недоступны или бюджет исчерпан — тишина, без заготовок.
	 * @param hunter охотник
	 * @param player к кому он обращается
	 * @param template шаблон охотника
	 * @param chat вид реплики для мозгов: {@code favor} или {@code far}
	 * @param what что нужно сказать — для мозгов, от его лица
	 * @param whisper шёпотом, а не в общий чат рядом
	 * @param onSaid охотник что-то сказал: ждать ответа
	 */
	void favor(Player hunter, Player player, PhantomTemplate template, String chat, String what, boolean whisper, Runnable onSaid)
	{
		if (PhantomOutcast.child(hunter))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (!whisper && !PhantomQuiet.getInstance().allowed(hunter, PhantomQuiet.INITIATIVE, now))
		{
			LOGGER.info(PhantomFavors.class.getSimpleName() + ": " + hunter.getName() + " -> " + player.getName() + ": рядом только что говорили — промолчал.");
			return;
		}
		if (!brainEnabled() || !eventBudget(now))
		{
			return;
		}

		final String body = "{\"chat\":\"" + chat + "\"," + request(player, hunter, template, "initiative", what, null, false).substring(1);
		askPair(hunter, player, body, reply ->
		{
			final String line = TAG.matcher(reply).replaceAll("").strip();
			if (line.isEmpty() || !hunter.isOnline() || !player.isOnline())
			{
				return;
			}

			final long saidAt = System.currentTimeMillis();
			if (whisper)
			{
				sayHunter(hunter, player, chat, line, true);
			}
			else
			{
				_lastReply.put(pair(hunter, player), saidAt);
				_eventCooldowns.put("overhear:" + hunter.getObjectId(), saidAt + (PhantomPartyConfig.PHANTOM_OVERHEAR_COOLDOWN * 1000L));
				LOGGER.info(PhantomFavors.class.getSimpleName() + ": " + hunter.getName() + " -> " + player.getName() + ": «" + line + "»");
				sayNear(hunter, line, PhantomQuiet.INITIATIVE);
			}
			onSaid.run();
		}, () ->
		{
			// Мозги недоступны — охотник молчит.
		});
	}

	/**
	 * Тревога охотника (Танатос рядом, раздел 4.45): крик в общий чат на весь регион карты, как «!» у игрока.
	 * @param hunter охотник
	 * @param text крик
	 */
	public void hunterAlarm(Player hunter, String text)
	{
		final CreatureSay say = new CreatureSay(hunter, ChatType.SHOUT, hunter.getName(), text);
		final int region = MapRegionData.getInstance().getMapRegionLocId(hunter);
		for (Player player : World.getPlayers())
		{
			if ((player != hunter) && !BlockList.isBlocked(player, hunter) && (region == MapRegionData.getInstance().getMapRegionLocId(player)) && (player.getInstanceId() == hunter.getInstanceId()))
			{
				player.sendPacket(say);
			}
		}
	}

	// ---------- Разговор ----------

	/**
	 * Выполнить приказы.
	 * @return что сделано — для мозгов («сделано: идёшь за ним следом; нельзя: у тебя нет хила»); {@code null}, если приказов нет
	 */
	private static String execute(Player owner, PhantomTemplate template, List<Order> orders)
	{
		if (orders.isEmpty())
		{
			return null;
		}

		final StringBuilder note = new StringBuilder();
		for (Order order : orders)
		{
			final String result = PhantomCompanionManager.getInstance().order(owner, template, order);
			if (note.length() > 0)
			{
				note.append("; ");
			}
			note.append(result);
			LOGGER.info(PhantomChat.class.getSimpleName() + ": " + owner.getName() + " -> " + template.getName() + ": " + order + " (" + result + ")");
		}
		return note.toString();
	}

	/**
	 * Без имени приказ получает тот, чья это работа: баф — баффер, хил и рес — хилер; такого в пати нет — все.
	 */
	private static List<PhantomTemplate> executors(Order order, List<PhantomTemplate> mine)
	{
		// Кубики — призывателям.
		if (order == Order.CUBICS)
		{
			final List<PhantomTemplate> able = mine.stream().filter(template -> PhantomSummoner.massCubic(PhantomManager.getInstance().getPhantom(template)) != null).toList();
			return able.isEmpty() ? mine.subList(0, 1) : able;
		}
		// «Лей ману» — тем, кто умеет: у Bishop нет Recharge.
		if ((order == Order.MANA) || (order == Order.NOMANA))
		{
			final List<PhantomTemplate> able = mine.stream().filter(template -> PersonalMana.able(PhantomManager.getInstance().getPhantom(template))).toList();
			return able.isEmpty() ? mine.subList(0, 1) : able;
		}
		final PhantomTemplate.Role role = order == Order.BUFF ? PhantomTemplate.Role.BUFFER : (order == Order.HEAL) || (order == Order.RES) ? PhantomTemplate.Role.HEALER : null;
		if (role == null)
		{
			return mine;
		}

		final List<PhantomTemplate> result = new ArrayList<>();
		for (PhantomTemplate template : mine)
		{
			final Player phantom = (order == Order.BUFF) && (template.getProfession() != null) ? PhantomManager.getInstance().getPhantom(template) : null;
			if ((template.getRole() == role) || ((phantom != null) && PhantomSupport.canBuff(phantom)))
			{
				result.add(template);
			}
		}
		return result.isEmpty() ? mine : result;
	}

	private PhantomTemplate recentPartner(Player speaker, Map<PhantomTemplate, Player> phantoms)
	{
		final long now = System.currentTimeMillis();
		PhantomTemplate best = null;
		long bestTime = 0;
		for (Map.Entry<PhantomTemplate, Player> entry : phantoms.entrySet())
		{
			final Long time = _lastReply.get(pair(entry.getValue(), speaker));
			if ((time != null) && ((now - time) <= CONVERSATION_WINDOW) && (time > bestTime))
			{
				best = entry.getKey();
				bestTime = time;
			}
		}
		return best;
	}

	private void talk(Player speaker, Player phantom, PhantomTemplate template, String channel, String text, List<Order> orders, String note, boolean owner)
	{
		// За твинка отвечает его хозяин: человек за клавиатурой один.
		final Player main = PhantomSecondWindow.isWindow(template.getName()) ? PhantomSecondWindow.mainOf(phantom) : null;
		if (main != null)
		{
			talk(speaker, main, PhantomData.getInstance().getTemplate(main.getName()), channel, text, orders, note, owner);
			return;
		}
		// Рядом сказал тому, с кем не в пати: встреча и уговоры (HunterMeetings).
		if (orders.isEmpty() && (note == null) && "say".equals(channel) && (PhantomRed.onChat(speaker, phantom, channel, text) || PhantomMeetings.getInstance().onChat(speaker, phantom, template, channel, text)
			|| (template.isHunter() && PhantomSupportCalls.getInstance().onChat(speaker, phantom, template, channel, text, System.currentTimeMillis()))))
		{
			return;
		}
		if (PhantomOutcast.child(phantom))
		{
			PhantomOutcast.getInstance().talk(speaker, phantom, channel, text);
			return;
		}
		// Спросили о Танатосе (раздел 4.227): пешка рассказывает то, что знает сама.
		final String gossip = orders.isEmpty() && (note == null) && !"overheard".equals(channel) ? PhantomOutcast.getInstance().answer(speaker, phantom, text) : null;
		if (gossip != null)
		{
			talk(speaker, phantom, template, channel, text, orders, "о том, про кого спросили, ты знаешь только это: «" + gossip + "». Перескажи своими словами, ничего не добавляй", owner, gossip);
			return;
		}
		// Биография (раздел 4.243): «расскажи о себе», «как мы познакомились?».
		final String story = template.isHunter() && orders.isEmpty() && (note == null) && !"overheard".equals(channel) ? PhantomBiography.getInstance().answer(speaker, phantom, template, text, !PhantomBiography.quiet(phantom, speaker, channel)) : null;
		if (story != null)
		{
			talk(speaker, phantom, template, channel, text, orders, "собеседник спросил о твоей жизни, а правда о ней такая: «" + story + "». Перескажи своими словами, ничего не добавляй", owner, story);
			return;
		}
		// Реки (раздел 4.95): понятную просьбу решает сервер, мозги только отвечают в характере.
		if (orders.isEmpty() && (note == null) && !"overheard".equals(channel) && PhantomRecs.getInstance().asks(speaker, phantom, template, text))
		{
			final PhantomRecs.Result result = PhantomRecs.getInstance().ask(phantom, speaker);
			talk(speaker, phantom, template, channel, text, orders, result.note, owner, PhantomSpeech.line(result.fallback));
			return;
		}
		// Ссоры: извинение, «за что» и просьбу за другого решает сервер.
		final PhantomQuarrels.Result quarrel = orders.isEmpty() && (note == null) && !"overheard".equals(channel) ? PhantomQuarrels.getInstance().talk(speaker, phantom, template, text) : null;
		if (quarrel != null)
		{
			talk(speaker, phantom, template, channel, text, orders, quarrel.note(), owner, quarrel.line());
			return;
		}
		talk(speaker, phantom, template, channel, text, orders, note, owner, null);
	}

	/**
	 * @param line что сказать без мозгов или если они промолчали; {@code null} — обычная заготовка
	 */
	private void talk(Player speaker, Player phantom, PhantomTemplate template, String channel, String text, List<Order> orders, String note, boolean owner, String line)
	{
		if (mute(phantom))
		{
			return;
		}
		if (!"overheard".equals(channel))
		{
			_lastReply.put(pair(phantom, speaker), System.currentTimeMillis());
			if (template.isHunter())
			{
				PhantomInitiative.getInstance().onSpoke(phantom, speaker);
				PhantomGestures.getInstance().heard(phantom, text);
				// «Разум 2.0»: разговор с живым — повод для фокуса.
				PhantomFocus.getInstance().talked(phantom, speaker);
				PhantomBiography.getInstance().talked(phantom, speaker);
			}
		}
		if (!brainEnabled())
		{
			fallback(speaker, phantom, channel, orders, note, line, text);
			return;
		}

		askPair(phantom, speaker, request(speaker, phantom, template, channel, text, note, owner), reply ->
		{
			// Тег приказа из ответа мозгов: только от владельца, только если правила приказ не нашли, LEAVE — только при прощании.
			final Matcher matcher = TAG.matcher(reply);
			final String tag = matcher.find() ? matcher.group(1) : "";
			final Order tagged = PhantomOrders.fromTag(tag);
			if (owner && orders.isEmpty() && (tagged != null) && PhantomCompanionManager.getInstance().isOwner(speaker, template) && ((tagged != Order.LEAVE) || PhantomOrders.confirmsLeave(text)))
			{
				execute(speaker, template, List.of(tagged));
			}

			// Реки (раздел 4.95): тег на длинную фразу, сервер проверяет те же правила. Не дали — вместо обещания мозгов отказ.
			final String refused = "REC".equals(tag) ? PhantomRecs.getInstance().onTag(phantom, speaker, template, text) : null;

			// «Разум 2.0», шаг 6: сторговались — новая цена в лавке [[TRADE]] этому игроку (сервер зажимает её в 50–300 % цены магазина).
			final long price = priceTag(reply);
			if (template.isHunter() && (price > 0))
			{
				PhantomNear.getInstance().price(phantom, speaker, price);
			}
			final String answer = refused != null ? refused : TAG.matcher(PRICE.matcher(reply).replaceAll(" ")).replaceAll("").replaceAll("\\s+", " ").strip();
			if (!answer.isEmpty())
			{
				_lastReply.put(pair(phantom, speaker), System.currentTimeMillis());
				say(phantom, speaker, channel, answer);
			}
			else if (line != null)
			{
				tell(phantom, speaker, channel, line);
			}
		}, () -> fallback(speaker, phantom, channel, orders, note, line, text), null, PhantomFocus.getInstance().of(phantom) != null ? FOCUS_TIMEOUT : 0);
	}

	/**
	 * @return цена из блока {@code [[PRICE N]]} в ответе мозгов или -1 — блока нет
	 */
	static long priceTag(String reply)
	{
		final Matcher matcher = PRICE.matcher(reply == null ? "" : reply);
		return matcher.find() ? Long.parseLong(matcher.group(1)) : -1;
	}

	/**
	 * Рассказ о событии мира от того, кем он там был, или слух.
	 * @return {@code false} — спросили не о том
	 */
	private static boolean legend(Player speaker, Player phantom, String channel, String text)
	{
		final String told = PhantomLegends.getInstance().answer(phantom, text);
		if (told != null)
		{
			tell(phantom, speaker, channel, told);
		}
		return told != null;
	}

	private static void fallback(Player speaker, Player phantom, String channel, List<Order> orders, String note, String line, String text)
	{
		// Новый год (HunterNewYear): на поздравление без мозгов отвечают заготовкой.
		final String wish = (line == null) && orders.isEmpty() ? PhantomNewYear.answer(text) : line;
		if (wish != null)
		{
			tell(phantom, speaker, channel, wish);
		}
		else if (orders.isEmpty() && !"overheard".equals(channel) && legend(speaker, phantom, channel, text))
		{
			// Спросили о событиях мира (HunterLegends): рассказано.
		}
		else if (orders.isEmpty() && PhantomSpeech.en() && "whisper".equals(channel))
		{
			// Английский мир: банка реплик нет, а шёпот без ответа не остаётся.
			tell(phantom, speaker, channel, PhantomSpeech.line(CHAT_FALLBACK[Rnd.get(CHAT_FALLBACK.length)]));
		}
		else if (!orders.isEmpty())
		{
			// Приказ не вышел — не поддакивать.
			tell(phantom, speaker, channel, PhantomSpeech.line((note != null) && note.startsWith("нельзя") ? "не, щас не могу" : ORDER_FALLBACK.get(orders.get(0))));
		}
		else
		{
			// Банк реплик (раздел 4.122): темы нет — промолчать; шёпот без ответа не остаётся.
			final String bank = PhantomChatBank.getInstance().reply(phantom, channel, text);
			if (bank != null)
			{
				tell(phantom, speaker, channel, bank);
			}
			else if ("whisper".equals(channel))
			{
				tell(phantom, speaker, channel, PhantomSpeech.line(CHAT_FALLBACK[Rnd.get(CHAT_FALLBACK.length)]));
			}
		}
	}

	/** Сказать готовой строкой: мозги её не писали, поэтому она запоминается ({@link PhantomSaid}). */
	private static void tell(Player phantom, Player speaker, String channel, String text)
	{
		say(phantom, speaker, channel, text);
		PhantomSaid.said(phantom, speaker, text);
	}

	/** Ответ сервера без мозгов: разговор продолжается с этим же игроком. */
	void reply(Player phantom, Player speaker, String channel, String text)
	{
		_lastReply.put(pair(phantom, speaker), System.currentTimeMillis());
		PhantomInitiative.getInstance().onSpoke(phantom, speaker);
		PhantomFocus.getInstance().talked(phantom, speaker);
		tell(phantom, speaker, channel, text);
	}

	/**
	 * Ответ туда, откуда спросили: шёпот — шёпотом, общий чат — вслух рядом, клан — в чат клана, пати и события — в чат пати (не в пати — шёпотом).
	 */
	private static void say(Player phantom, Player listener, String channel, String text)
	{
		if (text == null)
		{
			return;
		}
		if ("say".equals(channel) || "overheard".equals(channel))
		{
			sayNear(phantom, text, channel);
		}
		else if ("clan".equals(channel) && (phantom.getClan() != null))
		{
			phantom.getClan().broadcastCSToOnlineMembers(new CreatureSay(phantom, ChatType.CLAN, phantom.getName(), text), phantom);
		}
		else if (!"whisper".equals(channel) && phantom.isInParty())
		{
			phantom.getParty().broadcastCreatureSay(new CreatureSay(phantom, ChatType.PARTY, phantom.getName(), text), phantom);
		}
		else if ((listener != null) && listener.isOnline() && !ignores(listener, phantom))
		{
			listener.sendPacket(new CreatureSay(phantom, ChatType.WHISPER, phantom.getName(), text));
		}
	}

	/** Оба собеседника всё ещё в тех же сессиях. При перезаходе числовой id остаётся прежним. */
	private static boolean samePair(Player first, Player second)
	{
		return (World.getPlayer(first.getObjectId()) == first) && (World.getPlayer(second.getObjectId()) == second);
	}

	private static void askPair(Player first, Player second, String body, Consumer<String> onReply, Runnable onFail)
	{
		askPair(first, second, body, onReply, onFail, null, 0);
	}

	/** Если один из двоих вышел, только завершаем начатое действие без реплики и команд. */
	static void askPair(Player first, Player second, String body, Consumer<String> onReply, Runnable onFail, Runnable onLeft, int timeout)
	{
		final Runnable left = onLeft == null ? () ->
		{
		} : onLeft;
		if (!samePair(first, second))
		{
			left.run();
			return;
		}
		// Пока думали, хозяин мог забрать своего героя: чужими словами тот уже не говорит.
		final boolean guest = PhantomGuests.is(first);
		FakePlayerBrain.getInstance().send(body, reply ->
		{
			if (samePair(first, second) && (!guest || PhantomGuests.is(first)))
			{
				onReply.accept(reply);
			}
			else
			{
				left.run();
			}
		}, () -> (samePair(first, second) && (!guest || PhantomGuests.is(first)) ? onFail : left).run(), timeout);
	}

	static boolean brainEnabled()
	{
		return PhantomPartyConfig.PHANTOM_BRAIN && FakePlayersConfig.FAKE_PLAYER_BRAIN;
	}

	private boolean cooled(String key, long now)
	{
		final Long until = _eventCooldowns.get(key);
		return (until == null) || (now >= until);
	}

	private boolean eventBudget(long now)
	{
		synchronized (_eventCalls)
		{
			while (!_eventCalls.isEmpty() && ((now - _eventCalls.peekFirst()) > 60000))
			{
				_eventCalls.pollFirst();
			}

			if (_eventCalls.size() >= PhantomPartyConfig.PHANTOM_EVENTS_PER_MINUTE)
			{
				return false;
			}
			_eventCalls.addLast(now);
			return true;
		}
	}

	// ---------- Запрос к мозгам ----------

	/** «Разум 2.0»: ответ охотнику в фокусе ждать до стольких секунд — мозги думают с размышлением до 45 с. */
	static final int FOCUS_TIMEOUT = 50;

	/**
	 * Тело POST /chat для brain.py: {@code "kind":"phantom"}, кто говорит, состояние напарника и пати.
	 */
	private static String request(Player player, Player phantom, PhantomTemplate template, String channel, String message, String note, boolean owner)
	{
		final StringBuilder sb = new StringBuilder(1536);
		sb.append('{');
		FakePlayerBrain.field(sb, "kind", "phantom").append(',');
		FakePlayerBrain.field(sb, "fpc", phantom.getName()).append(',');
		// «Разум 2.0»: охотник рядом с живым игроком (PhantomFocus).
		final String focus = template.isHunter() ? PhantomFocus.getInstance().of(phantom) : null;
		if (focus != null)
		{
			FakePlayerBrain.field(sb, "focus", focus).append(',');
		}
		sb.append("\"npcId\":").append(phantom.getObjectId()).append(',');
		FakePlayerBrain.field(sb, "channel", channel).append(',');
		FakePlayerBrain.field(sb, "message", message).append(',');
		FakePlayerBrain.field(sb, "order", note != null ? note : "").append(',');
		// Что он сам сказал или сделал собеседнику без мозгов: позвал в пати, попросился, предложил.
		final long now = System.currentTimeMillis();
		PhantomSaid.json(sb, phantom, player, now);
		sb.append("\"waitsInvite\":").append(PhantomSupportCalls.getInstance().waitsFor(phantom, player, now)).append(',');
		sb.append("\"player\":{");
		FakePlayerBrain.field(sb, "name", player.getName()).append(',');
		sb.append("\"level\":").append(player.getLevel()).append(',');
		FakePlayerBrain.field(sb, "class", player.getPlayerClass().name()).append(',');
		FakePlayerBrain.field(sb, "race", player.getRace().name()).append(',');
		sb.append("\"female\":").append(player.getAppearance().isFemale()).append(',');
		FakePlayerBrain.field(sb, "clan", player.getClan() != null ? player.getClan().getName() : "").append(',');
		sb.append("\"gm\":").append(player.isGM()).append(',');
		// Собеседник — тоже охотник (перепалки охотников, патч 0033).
		sb.append("\"hunter\":").append(PhantomRelations.isHunter(player)).append(',');
		sb.append("\"owner\":").append(owner).append(',');
		sb.append("\"grudge\":").append(template.isHunter() ? PhantomHunterManager.grudge(phantom, player) : 0).append(',');
		if (template.isHunter())
		{
			// Отношение охотника к игроку (патч 0032): обида, благодарность, причины.
			PhantomRelations.getInstance().json(sb, phantom, player, channel);
		}
		if (template.isHunter())
		{
			// «Разум 2.0», шаг 6: что живой собеседник делает у охотника на глазах — кого бьёт, на том же ли споте.
			PhantomNear.getInstance().doing(sb, phantom, player, PhantomHunterManager.getInstance().huntSpot(phantom));
		}
		sb.append("\"hpPct\":").append(percent(player.getCurrentHp(), player.getMaxHp())).append(',');
		sb.append("\"dead\":").append(player.isDead()).append(',');
		sb.append("\"distance\":").append((int) phantom.calculateDistance2D(player));
		sb.append("},\"phantom\":{");
		// Шаг 6: охотник сидит лавкой [[TRADE]] для собеседника — вещь и цена, мозги торгуются и возвращают [[PRICE N]].
		PhantomNear.getInstance().tradeJson(sb, phantom, player, System.currentTimeMillis());
		// Реки (раздел 4.95): игрок заговорил о них в разговоре — можно ли кинуть, чтобы мозги не обещали зря.
		if ((note == null) && !"event".equals(channel) && !"overheard".equals(channel))
		{
			PhantomRecs.getInstance().json(sb, phantom, player, template, message);
		}
		FakePlayerBrain.field(sb, "role", template.getRole().name()).append(',');
		sb.append("\"hunter\":").append(template.isHunter()).append(',');
		final PhantomMood mood = template.isHunter() ? PhantomHunterManager.getInstance().mood(phantom) : null;
		FakePlayerBrain.field(sb, "mood", mood != null ? mood.getKey() : "").append(',');
		FakePlayerBrain.field(sb, "state", PhantomCompanionManager.getInstance().stateForBrain(template)).append(',');
		sb.append("\"level\":").append(phantom.getLevel()).append(',');
		FakePlayerBrain.field(sb, "class", phantom.getPlayerClass().name()).append(',');
		sb.append("\"armed\":").append(PersonalRoles.armed(phantom, template)).append(',');
		sb.append("\"hpPct\":").append(percent(phantom.getCurrentHp(), phantom.getMaxHp())).append(',');
		sb.append("\"mpPct\":").append(percent(phantom.getCurrentMp(), phantom.getMaxMp())).append(',');
		sb.append("\"inCombat\":").append(phantom.isInCombat()).append(',');
		sb.append("\"sitting\":").append(phantom.isSitting()).append(',');
		sb.append("\"dead\":").append(phantom.isDead()).append(',');
		final WorldObject target = phantom.getTarget();
		FakePlayerBrain.field(sb, "target", (target instanceof Creature) && (target != phantom) && !(target instanceof Player) ? target.getName() : "").append(',');
		FakePlayerBrain.field(sb, "town", PhantomReturnTown.name(phantom)).append(',');
		// Клан охотника (раздел 4.41): он в клане игрока — свой.
		FakePlayerBrain.field(sb, "clan", phantom.getClan() != null ? phantom.getClan().getName() : "").append(',');
		// Живые кланы (раздел 4.50): глава клана, клан охотников или клан живого игрока.
		sb.append("\"clanLeader\":").append(phantom.isClanLeader()).append(',');
		sb.append("\"hunterClan\":").append(PhantomHunterClans.isHunterClan(phantom.getClan())).append(',');
		final PhantomClanTrialModel.Style clanStyle = PhantomClanTemper.of(phantom.getClan());
		if (clanStyle != null)
		{
			FakePlayerBrain.field(sb, "clanTemper", PhantomClanTemper.word(clanStyle)).append(',');
		}
		final String[] clanWar = PhantomClanWars.getInstance().war(phantom.getClan());
		if (clanWar != null)
		{
			FakePlayerBrain.field(sb, "clanWar", clanWar[0]).append(',');
			FakePlayerBrain.field(sb, "clanWarScore", clanWar[1]).append(',');
			if (!clanWar[2].isEmpty())
			{
				sb.append("\"clanWarPlayer\":true,");
			}
		}
		sb.append("\"party\":[");
		if (phantom.isInParty())
		{
			boolean first = true;
			for (Player member : phantom.getParty().getMembers())
			{
				if (member == phantom)
				{
					continue;
				}

				if (!first)
				{
					sb.append(',');
				}
				first = false;
				sb.append('{');
				FakePlayerBrain.field(sb, "name", member.getName()).append(',');
				sb.append("\"level\":").append(member.getLevel()).append(',');
				FakePlayerBrain.field(sb, "class", member.getPlayerClass().name()).append(',');
				sb.append("\"hpPct\":").append(percent(member.getCurrentHp(), member.getMaxHp())).append(',');
				sb.append("\"dead\":").append(member.isDead()).append(',');
				sb.append("\"phantom\":").append(PhantomManager.getInstance().isPhantom(member));
				sb.append('}');
			}
		}
		sb.append("]},");
		final int time = GameTimeTaskManager.getInstance().getGameTime();
		FakePlayerBrain.field(sb, "gameTime", String.format("%02d:%02d", (time / 60) % 24, time % 60)).append(',');
		sb.append("\"night\":").append(GameTimeTaskManager.getInstance().isNight());
		sb.append('}');
		return sb.toString();
	}

	private static int percent(double current, double max)
	{
		return (int) ((current * 100) / Math.max(1, max));
	}

	private static long pair(Player phantom, Player player)
	{
		return ((long) phantom.getObjectId() << 32) | (player.getObjectId() & 0xffffffffL);
	}

	public static PhantomChat getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomChat INSTANCE = new PhantomChat();
	}
}
