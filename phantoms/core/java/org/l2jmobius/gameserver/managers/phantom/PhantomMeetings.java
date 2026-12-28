// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomEvents.Drive;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Draft;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Facts;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Meeting;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Said;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Scene;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.State;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: встреча в назначенный час и уговор словами (docs/PHANTOMS.md, раздел 4.229; ключ {@code HunterMeetings}, по умолчанию выключен).
 * <ul>
 * <li>Живой говорит как есть: «давай завтра в восемь у Гирана». Чего не хватает — часа или места, — пешка переспросит. Мозги не нужны: фразу разбирает {@link PhantomMeetingModel}.</li>
 * <li>У пешки одна встреча. Лежит в глобальной переменной по имени пешки: видна и пока той нет в игре, и после перезапуска.</li>
 * <li>За десять минут пешка в игре, чем бы ни было её расписание, и напоминает; за три бросает кач и идёт. Занята с другим живым, в рейде или лежит — пишет, что опоздает.</li>
 * <li>Друг пришёл — тепло и благодарность. Не пришёл — обида, один раз. Не пришла сама — извиняется. Мир в этот час не работал — не виноват никто.</li>
 * <li>Теми же словами заключаются старые уговоры: ждать друга ({@link PhantomPact}) и «сходим ещё» ({@link PhantomPromises}), если включены их ключи.</li>
 * </ul>
 */
final class PhantomMeetings
{
	private static final Logger LOGGER = Logger.getLogger(PhantomMeetings.class.getName());

	static final String VARIABLE = "L2HubMeet_";
	/** Одного игрока ждут не больше стольких: пати. */
	private static final int LIMIT = 8;
	/** Обида сильнее этой — не договорится. */
	private static final double FRESH_GRUDGE = 1;
	/** Вопрос пешки ждёт ответа столько, мс; дважды не поняла — разговор идёт дальше. */
	private static final long DRAFT = 180000;
	private static final int ASKS = 2;
	/** Прохода не было дольше — мир или ключ были выключены, мс. */
	private static final long GAP = 300000;
	private static final long SAY_COOLDOWN = 60000;
	/** Позвали посреди боя с мобом: столько добивает, мс. */
	private static final long FIGHT_GRACE = 30000;
	/** Не дошла ногами за столько — появляется на месте, мс. */
	private static final long LOST = 60000;
	private static final int WALK = 3000;
	private static final int STAND = 70;
	private static final int ARRIVED = 200;
	private static final int NEAR = 600;
	private static final int GATE_RANGE = 7000;

	private static final String[] MADE_LINES = { "договорились: %s, %s. опоздаю — напишу", "ок, %s, %s. буду", "замётано: %s, %s" };
	private static final String[] ASK_TIME_LINES = { "давай. во сколько?", "я за. а час какой?" };
	private static final String[] ASK_PLACE_LINES = { "%s могу. где встречаемся?", "ок, %s. а где?" };
	private static final String[] CANCEL_LINES = { "ок, бывает. напиши, когда сможешь", "понял, тогда в другой раз" };
	private static final String[] WAIT_LINES = { "ок, жду", "давай, не спеши" };
	private static final String[] REMIND_LINES = { "через %s мин встречаемся, %s. не забудь)", "напоминаю: через %s мин, %s" };
	private static final String[] MEET_LINES = { "о, вот и ты) ну что, кидай пати", "привет) как договаривались. куда идём?" };
	private static final String[] MISSED_LINES = { "мы же договаривались, %s. я на месте, а тебя нет", "%s тебя так и не было. ну ок" };
	private static final String[] MISSED_ANGRY_LINES = { "договаривались же: %s. и где ты? такое я запоминаю", "%s, между прочим. ждать тебя больше не буду" };
	private static final String[] SORRY_LINES = { "извини, %s у меня не вышло прийти. давай ещё раз договоримся?", "%s не получилось, сорян. с меня причитается)" };
	private static final String DOWN_LINE = "%s не встретились, мир лежал. давай заново?";
	private static final String[] PACT_ASK_LINES = { "давай. мне без тебя совсем не качаться, качаться медленнее или просто не убегать далеко?" };

	/** Город из {@link PhantomErrandModel#town} и деревни → район карты. */
	private static final Map<String, String> REGIONS = Map.ofEntries(Map.entry("giran habor", "giran_habor"), Map.entry("giran castle", "giran_castle_town"), Map.entry("aden castle", "aden_town"), Map.entry("oren castle", "oren_castle_town"), Map.entry("dion castle", "dion_castle_town"), Map.entry("gludio castle", "gludio_castle_town"), Map.entry("gludin castle", "gludin_town"), Map.entry("goddard", "godard_town"), Map.entry("rune", "rune_town"),
		Map.entry("schuttgart", "town_of_schuttgart"), Map.entry("heine", "heiness_town"), Map.entry("hunters", "hunter_town"), Map.entry("floran", "floran_town"), Map.entry("dwarven", "dwarf_town"), Map.entry("talking island", "talking_island_town"), Map.entry("elven", "elf_town"), Map.entry("dark elven", "darkelf_town"), Map.entry("orc", "orc_town"), Map.entry("kamael", "kamael_town"));
	/** «В Гиране» для деревень, которых нет среди городов {@link PhantomErrandModel#spoken}. */
	private static final Map<String, String> VILLAGES = Map.of("talking island", "на Говорящем острове", "elven", "в деревне эльфов", "dark elven", "в деревне тёмных эльфов", "orc", "в деревне орков", "kamael", "в деревне камаэлей");

	/** Место: где и как о нём сказать. */
	private record Place(Location at, String words)
	{
	}

	/** Пешка в пути или уже стоит. */
	private static final class Walk
	{
		long fight;
		long since;
		boolean left;
		/** Сколько раз появлялась в стороне от места: не вышло дойти — дальше сразу на место. */
		int tries;
	}

	/** Имя пешки → встреча. */
	private final Map<String, Meeting> _meetings = new ConcurrentHashMap<>();
	/** Пара «пешка — игрок» → недоговорённое. */
	private final Map<Long, Draft> _drafts = new ConcurrentHashMap<>();
	/** Пара → до какого времени ждём ответа, как именно ждать друга. */
	private final Map<Long, Long> _pacts = new ConcurrentHashMap<>();
	private final Map<Integer, Walk> _walks = new ConcurrentHashMap<>();
	/** Пешка (objectId) → когда тик видел её занятой делом, которого отсюда не видно. */
	private final Map<Integer, Long> _called = new ConcurrentHashMap<>();
	/** Сколько раз пешка сама перенесла встречу из-за кармы. */
	private final Map<String, Integer> _moved = new ConcurrentHashMap<>();
	private static final int MOVES = 2;
	private long _last;
	/** Самопроверка BONDS: сколько ждать, мс, и кому не дают уйти. */
	volatile long _testWait;
	volatile int _testBusy;

	private PhantomMeetings()
	{
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Meeting meeting = PhantomMeetingModel.decode(String.valueOf(entry.getValue()));
				if (meeting != null)
				{
					_meetings.put(entry.getKey().substring(VARIABLE.length()), meeting);
				}
			}
		}
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_MEETINGS;
	}

	/** Сколько ждать опоздавшего, мс. */
	private long patience()
	{
		return _testWait > 0 ? _testWait : PhantomHuntersConfig.HUNTER_MEETING_WAIT * 60000L;
	}

	// ---------- Для остальных механик ----------

	/** Скоро встреча или она идёт: пешке пора быть в игре, и никуда другого её не зовут. */
	static boolean due(String hunterName, long now)
	{
		if (!enabled())
		{
			return false;
		}
		final PhantomMeetings all = getInstance();
		final Meeting meeting = all._meetings.get(hunterName);
		return (meeting != null) && PhantomMeetingModel.due(meeting, now, all.patience());
	}

	/** За это время у неё встреча. */
	static boolean during(String hunterName, long from, long to)
	{
		final PhantomMeetings all = enabled() ? getInstance() : null;
		final Meeting meeting = all == null ? null : all._meetings.get(hunterName);
		return (meeting != null) && PhantomMeetingModel.during(meeting, from, to, all.patience());
	}

	/** Пора идти или уже стоит на месте: традиции и праздники её с этого времени не держат. */
	static boolean goes(String hunterName, long now)
	{
		if (!enabled())
		{
			return false;
		}
		final PhantomMeetings all = getInstance();
		final Meeting meeting = all._meetings.get(hunterName);
		return (meeting != null) && PhantomMeetingModel.goes(meeting, now, all.patience());
	}

	/** Кто-то ждёт встречи с этой пешкой: старение ({@link PhantomLifecycle}) её из мира не уводит. */
	static boolean waits(String hunterName)
	{
		return enabled() && getInstance()._meetings.containsKey(hunterName);
	}

	/** Договорились о встрече с этим живым: в пати к нему она идёт, как к другу. */
	static boolean with(Player hunter, Player player)
	{
		final Meeting meeting = enabled() ? getInstance()._meetings.get(hunter.getName()) : null;
		return (meeting != null) && meeting.open() && (meeting.player == player.getObjectId());
	}

	/** Идёт на встречу или стоит на месте. */
	boolean attends(Player hunter)
	{
		return !_walks.isEmpty() && _walks.containsKey(hunter.getObjectId());
	}

	/** Для самопроверки. */
	Meeting of(Player hunter)
	{
		return _meetings.get(hunter.getName());
	}

	/** Встречи этого игрока, ближняя первой ({@link PhantomTodayCommand}): имя пешки → встреча. */
	List<Map.Entry<String, Meeting>> mine(Player player)
	{
		return _meetings.entrySet().stream().filter(entry -> entry.getValue().open() && (entry.getValue().player == player.getObjectId())).sorted(Comparator.comparingLong(entry -> entry.getValue().at)).toList();
	}

	/** Отмена из окна: как «не смогу» словами. */
	boolean cancel(String hunterName, Player player)
	{
		final Meeting meeting = _meetings.get(hunterName);
		if ((meeting == null) || !meeting.open() || (meeting.player != player.getObjectId()))
		{
			return false;
		}
		remove(hunterName, "cancelled by " + player.getName());
		return true;
	}

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}): {@code "meeting":{"when":…,"place":…,"state":…},}; встречи нет — ничего. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		final Meeting meeting = !enabled() || (hunter == null) || (player == null) ? null : _meetings.get(hunter.getName());
		if ((meeting == null) || (meeting.player != player.getObjectId()))
		{
			return;
		}
		sb.append("\"meeting\":{");
		FakePlayerBrain.field(sb, "when", when(meeting)).append(',');
		FakePlayerBrain.field(sb, "place", meeting.place).append(',');
		FakePlayerBrain.field(sb, "state", meeting.state.name().toLowerCase()).append("},");
	}

	static String when(Meeting meeting)
	{
		return PhantomMeetingModel.when(meeting.at, ZonedDateTime.now(), PhantomSpeech.en());
	}

	// ---------- Разговор ----------

	/**
	 * Живой сказал что-то пешке: шёпотом, в пати, клане или рядом.
	 * @return ответили сами, мозги не нужны
	 */
	boolean onChat(Player player, Player hunter, PhantomTemplate template, String channel, String text)
	{
		if (!enabled() || (text == null) || (text.length() > 200) || !template.isHunter() || !PhantomCompanionManager.living(player) || !PhantomHunterManager.getInstance().isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final long pair = pair(hunter, player);
		final boolean command = command(text, template.getAliases(), _drafts.containsKey(pair) || _pacts.containsKey(pair));
		String answer;
		synchronized (this)
		{
			answer = meeting(player, hunter, template, channel, text, command, pair, now);
		}
		if (answer == null)
		{
			answer = pact(player, hunter, template, text, command, pair, now);
		}
		if (answer == null)
		{
			return false;
		}
		if (!answer.isEmpty())
		{
			PhantomChat.getInstance().reply(hunter, player, channel, answer);
		}
		return true;
	}

	/**
	 * Приказ, просьба о бафе, лидерстве или услуге: у таких фраз свои хозяева, встреча их не перехватывает.
	 * @param asked пешка ждёт ответа: тогда приказ слышен и в длинной фразе
	 */
	static boolean command(String text, Collection<String> names, boolean asked)
	{
		return (asked && PhantomOrders.mentions(text)) || PhantomPartyLead.wantsLead(text) || !PhantomOrders.parse(text).isEmpty() || (PhantomBuffTalk.parse(PhantomOrders.withoutNames(PhantomOrders.normalize(text))) != null) || (PhantomServiceModel.parse(text, names) != null) || PhantomServiceModel.enough(text, names);
	}

	/** @return что ответить; {@code null} — речь не о встрече */
	private String meeting(Player player, Player hunter, PhantomTemplate template, String channel, String text, boolean command, long pair, long now)
	{
		final Meeting old = _meetings.get(hunter.getName());
		final Meeting mine = (old != null) && (old.player == player.getObjectId()) && old.open() ? old : null;
		Draft draft = _drafts.get(pair);
		if ((draft != null) && ((now - draft.touched) > DRAFT))
		{
			_drafts.remove(pair);
			draft = null;
		}
		final boolean asked = (draft != null) && !draft.agreed;
		final ZonedDateTime clock = ZonedDateTime.now();
		final Said said = PhantomMeetingModel.parse(text, template.getAliases(), clock.toLocalDate(), asked);
		final boolean mate = player.isInParty() && (player.getParty() == hunter.getParty());
		switch (PhantomMeetingModel.intent(said, new Scene(command, asked, (draft != null) && draft.agreed, "whisper".equals(channel), mate, PhantomServices.hired(hunter), mine == null ? 0 : mine.at), clock))
		{
			case NONE:
			{
				return null;
			}
			case STATUS:
			{
				return PhantomSpeech.format("%s, %s. помню", when(mine), mine.place);
			}
			case DROP:
			{
				_drafts.remove(pair);
				if ((mine != null) && draft.late)
				{
					remove(hunter.getName(), player.getName() + " would be too late");
					return pick(CANCEL_LINES);
				}
				// Переносить раздумал — прежняя встреча в силе, и лучше сказать это вслух.
				return mine == null ? pick(CANCEL_LINES) : PhantomSpeech.format("ок, тогда как договорились: %s, %s", when(mine), mine.place);
			}
			case CANCEL:
			{
				_drafts.remove(pair);
				remove(hunter.getName(), "cancelled by " + player.getName());
				return pick(CANCEL_LINES);
			}
			case DELAY:
			{
				final long arrival = PhantomMeetingModel.arrival(said, mine.at, clock);
				if (PhantomMeetingModel.tooLate(mine, arrival))
				{
					mine.warned = true;
					save(hunter.getName());
					final Draft other = moving(mine, clock);
					other.late = true;
					other.touched = now;
					return ask(pair, other, "столько не прожду. давай тогда в другое время?");
				}
				mine.extra = PhantomMeetingModel.extra(mine, arrival, now);
				save(hunter.getName());
				return pick(WAIT_LINES);
			}
			default:
			{
				// Слово без предлога, которого нет на карте, — не место, а просто разговор: вопрос пешки ждёт дальше.
				if (asked && said.onlyPlace() && (place(said.place(), player, hunter) == null))
				{
					return null;
				}
				break;
			}
		}
		if (draft == null)
		{
			draft = mine == null ? new Draft() : moving(mine, clock);
		}
		draft.add(said, now);
		draft.agreed = false;

		final String no = refusal(hunter, player, 0);
		if (no != null)
		{
			_drafts.remove(pair);
			return no;
		}
		final long at = PhantomMeetingModel.resolve(draft, clock);
		if (at <= 0)
		{
			draft.minute = -1;
			draft.at = 0;
			return ask(pair, draft, at == PhantomMeetingModel.PAST ? "так это уже прошло) во сколько тогда?" : at == PhantomMeetingModel.FAR ? "так далеко не загадываю, давай на этой неделе" : pick(ASK_TIME_LINES));
		}
		final String later = refusal(hunter, player, at);
		if (later != null)
		{
			draft.day = null;
			draft.minute = -1;
			draft.at = 0;
			return ask(pair, draft, later);
		}
		final Place place = draft.place == null ? null : place(draft.place, player, hunter);
		if ((place == null) || (place.at == null))
		{
			// Не понятое слово в длинной фразе местом могло и не быть: просто спросить где.
			final boolean strange = asked && (said.place() != null);
			draft.place = null;
			return ask(pair, draft, place != null ? place.words : strange ? PhantomSpeech.line("не знаю такого места. назови город или скажи «тут»") : String.format(PhantomSpeech.line(ASK_PLACE_LINES[Rnd.get(ASK_PLACE_LINES.length)]), PhantomMeetingModel.when(at, clock, PhantomSpeech.en())));
		}

		// Запись — одна строка базы, 255 знаков.
		final Meeting meeting = new Meeting(player.getObjectId(), player.getName(), at, now, place.at.getX(), place.at.getY(), place.at.getZ(), place.words.length() > 120 ? place.words.substring(0, 120) : place.words);
		_meetings.put(hunter.getName(), meeting);
		save(hunter.getName());
		draft.agreed = true;
		draft.late = false;
		draft.asked = 0;
		draft.place = PhantomMeetingModel.HERE + meeting.x + ":" + meeting.y + ":" + meeting.z + ":" + meeting.place;
		_drafts.put(pair, draft);
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " meets " + player.getName() + " " + PhantomMeetingModel.when(at, clock, true) + ", " + meeting.x + ", " + meeting.y + ", " + meeting.z + ".");
		return String.format(PhantomSpeech.line(MADE_LINES[Rnd.get(MADE_LINES.length)]), when(meeting), meeting.place);
	}

	/** Назначенное переносят: место и день прежние, пока не названы другие. */
	private static Draft moving(Meeting mine, ZonedDateTime clock)
	{
		final Draft draft = Draft.of(mine.at, clock);
		draft.place = PhantomMeetingModel.HERE + mine.x + ":" + mine.y + ":" + mine.z + ":" + mine.place;
		return draft;
	}

	private String ask(long pair, Draft draft, String question)
	{
		if (draft.asked++ >= ASKS)
		{
			_drafts.remove(pair);
			return PhantomSpeech.line("давай потом решим, как соберёшься — напиши");
		}
		_drafts.put(pair, draft);
		return PhantomSpeech.line(question);
	}

	private static String pick(String[] lines)
	{
		return PhantomSpeech.line(lines[Rnd.get(lines.length)]);
	}

	/** @param at 0 — час ещё не назван */
	private String refusal(Player hunter, Player player, long at)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(hunter, player) || (relations.grudge(hunter, player) >= FRESH_GRUDGE))
		{
			return PhantomSpeech.line("после того что было? не");
		}
		final int gap = Math.abs(hunter.getLevel() - player.getLevel());
		if ((gap > PhantomRoles.BOND_LEVEL_GAP) && !relations.isFriend(hunter, player))
		{
			return PhantomSpeech.format("сорри, у нас %s ур. разницы, опыт в пати не пойдёт", gap);
		}
		final Meeting other = _meetings.get(hunter.getName());
		if ((other != null) && other.open() && (other.player != player.getObjectId()))
		{
			return PhantomSpeech.line("у меня уже одна встреча назначена, давай после неё");
		}
		if (((other == null) || (other.player != player.getObjectId())) && (_meetings.values().stream().filter(meeting -> meeting.open() && (meeting.player == player.getObjectId())).count() >= LIMIT))
		{
			return PhantomSpeech.line("да тебя и так целая толпа ждёт");
		}
		if (at > 0)
		{
			if (PhantomAbsence.enabled() && PhantomAbsence.away(hunter.getName(), at))
			{
				return PhantomSpeech.line("меня в этот день не будет, давай в другой");
			}
			if (PhantomConsta.due(hunter.getName(), at))
			{
				return PhantomSpeech.line("в это время у меня конста, давай в другой час");
			}
			if (PhantomRed.is(hunter) && (at < (System.currentTimeMillis() + PhantomRed.wash(hunter))))
			{
				return PhantomSpeech.line("я щас красный, сперва отмоюсь. давай попозже");
			}
			if (PhantomCaravan.leads(hunter, at))
			{
				return PhantomSpeech.line("я караван веду, раньше не дойду. давай попозже");
			}
		}
		return null;
	}

	/** @return {@code null} — такого места не знает; без точки — вместо неё ответ, почему там нельзя */
	private static Place place(String said, Player player, Player hunter)
	{
		if (said.startsWith(PhantomMeetingModel.HERE) && (said.length() > PhantomMeetingModel.HERE.length()))
		{
			final String[] parts = said.substring(PhantomMeetingModel.HERE.length()).split(":", 4);
			return new Place(new Location(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])), parts[3]);
		}
		if (said.equals(PhantomMeetingModel.HERE))
		{
			if ((player.getInstanceId() != 0) || player.isInOlympiadMode() || player.isOnEvent() || player.isFlying() || player.isInsideZone(ZoneId.WATER) || player.isInsideZone(ZoneId.SIEGE))
			{
				return new Place(null, PhantomSpeech.line("тут нормально не встретиться, давай в городе"));
			}
			return new Place(new Location(player.getX(), player.getY(), player.getZ()), PhantomSpeech.line("на том самом месте"));
		}
		if (said.equals(PhantomMeetingModel.YOURS))
		{
			final HuntSpot spot = PhantomHunterManager.getInstance().huntSpot(hunter);
			return spot == null ? null : new Place(spot.entry, PhantomSpeech.format("у меня на споте %s", PhantomText.spotName(spot.name)));
		}
		if (said.equals(PhantomMeetingModel.GATE))
		{
			final Npc gate = PhantomGates.nearest(player);
			return gate == null ? null : new Place(PhantomGates.stand(hunter, gate), PhantomSpeech.format("у гейткипера в %s", spokenTown(MapRegionData.getInstance().getClosestTownName(player))));
		}
		final String town = said.equals(PhantomMeetingModel.ANY) ? "giran castle" : said.startsWith(PhantomMeetingModel.TOWN) ? said.substring(PhantomMeetingModel.TOWN.length()) : null;
		if (town != null)
		{
			return town(town, hunter);
		}
		final Map.Entry<String, Location> named = PhantomServices.place(said, player);
		return named == null ? null : new Place(named.getValue(), PhantomSpeech.format("у места «%s»", named.getKey()));
	}

	private static Place town(String town, Player hunter)
	{
		final String region = REGIONS.get(town);
		final Location centre = region == null ? null : MapRegionData.getInstance().getSpawnLocByRegionName(region);
		if (centre == null)
		{
			return null;
		}
		// Игроки назначают у гейткипера: в городе это место знают все.
		Npc gate = null;
		double best = GATE_RANGE;
		for (Npc npc : PhantomGates.towns())
		{
			final double distance = Math.hypot(npc.getX() - centre.getX(), npc.getY() - centre.getY());
			if (distance < best)
			{
				best = distance;
				gate = npc;
			}
		}
		final String name = MapRegionData.getInstance().getMapRegionTown(region);
		if (gate == null)
		{
			return new Place(centre, words("в центре, %s", town, name));
		}
		return new Place(PhantomGates.stand(hunter, gate), words("у гейткипера %s", town, name));
	}

	/** @param pattern место в городе; город — с предлогом */
	private static String words(String pattern, String town, String name)
	{
		final String where = PhantomSpeech.en() ? "in " + name.replaceAll("\\s+(?:Castle\\s+)?Town$", "") : VILLAGES.getOrDefault(town, "в " + PhantomErrandModel.spoken(name));
		return PhantomSpeech.format(pattern, where);
	}

	private static String spokenTown(String name)
	{
		return PhantomSpeech.en() ? name.replaceAll("\\s+(?:Castle\\s+)?Town$", "") : PhantomErrandModel.spoken(name);
	}

	// ---------- Старые уговоры словами ----------

	/** «Не качайся без меня», «качайся помедленнее», «не убегай вперёд», «можешь не ждать», «давай ещё сходим». @return пусто — ответит сам уговор */
	private String pact(Player player, Player hunter, PhantomTemplate template, String text, boolean command, long pair, long now)
	{
		final Long until = _pacts.get(pair);
		final boolean asked = (until != null) && (now < until);
		final String said = PhantomMeetingModel.pact(text, template.getAliases(), asked && !command);
		if (said == null)
		{
			return null;
		}
		if ("again".equals(said))
		{
			return PhantomPromises.enabled() && PhantomPromises.getInstance().propose(hunter, player) ? "" : null;
		}
		if (!PhantomPact.enabled())
		{
			return null;
		}
		final PhantomPact pacts = PhantomPact.getInstance();
		if ("free".equals(said))
		{
			_pacts.remove(pair);
			return pacts.cancel(hunter.getName(), player) ? "" : null;
		}
		if ("ask".equals(said))
		{
			_pacts.put(pair, now + DRAFT);
			return pick(PACT_ASK_LINES);
		}
		_pacts.remove(pair);
		return switch (pacts.make(hunter, player, said))
		{
			case MANY -> PhantomSpeech.line("да тебя и так целая толпа ждёт");
			case OFF -> null;
			default -> "";
		};
	}

	// ---------- Ход встречи ----------

	/** Из {@code PhantomHunterManager.control}, раз в 10 с. */
	void control(long now)
	{
		if (!enabled())
		{
			return;
		}
		PhantomTodayCommand.register();
		if ((now - _last) > GAP)
		{
			// Первый проход после запуска или ключ был выключен.
			_meetings.forEach((name, meeting) ->
			{
				if (((_last == 0) || meeting.open()) && !PhantomMeetingModel.resume(meeting, now, patience()))
				{
					remove(name, "the world was off");
				}
				else
				{
					save(name);
				}
			});
		}
		_last = now;
		_drafts.values().removeIf(draft -> (now - draft.touched) > DRAFT);
		_pacts.values().removeIf(until -> now > until);
		_meetings.forEach((name, meeting) -> step(name, meeting, now));
	}

	private void step(String name, Meeting meeting, long now)
	{
		// Не World.getPlayer(имя): того, кого нет в игре, он каждый раз ищет в базе.
		final PhantomTemplate known = PhantomData.getInstance().getTemplate(name);
		final Player hunter = known == null ? null : PhantomManager.getInstance().getPhantom(known);
		final Player friend = World.getPlayer(meeting.player);
		final Player player = (friend != null) && friend.isOnline() && (!friend.isInOfflineMode() || PhantomCompanionManager.played(friend)) ? friend : null;
		final boolean both = (hunter != null) && (player != null);
		if (both && PhantomRed.is(hunter) && PhantomMeetingModel.due(meeting, now, patience()) && !(hunter.isInParty() && (hunter.getParty() == player.getParty())))
		{
			postpone(name, meeting, hunter, player, now);
			return;
		}
		final State state = meeting.state;
		final boolean reminded = meeting.reminded;
		final Act act = PhantomMeetingModel.step(meeting, now, new Facts(hunter != null, (hunter != null) && busy(hunter, meeting, now), player != null, both && (player.getInstanceId() == hunter.getInstanceId()) && (player.calculateDistance3D(hunter) <= NEAR), both && hunter.isInParty() && (hunter.getParty() == player.getParty())), patience());
		if (act == Act.NONE)
		{
			if ((meeting.state != state) || (meeting.reminded != reminded))
			{
				LOGGER.info(getClass().getSimpleName() + ": " + name + " and " + meeting.name + ": " + state + " -> " + meeting.state + ".");
				save(name);
			}
			return;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + name + " and " + meeting.name + ": " + act + ".");
		final PhantomChat chat = PhantomChat.getInstance();
		switch (act)
		{
			case REMIND:
			{
				whisper(hunter, player, String.format(pick(REMIND_LINES), Math.max(1, (meeting.at - now) / 60000), meeting.place));
				save(name);
				break;
			}
			case LATE:
			{
				whisper(hunter, player, PhantomSpeech.line(hunter.isDead() ? "меня убили, чуть опоздаю. подождёшь?" : hunter.isInParty() && !PhantomRaid.getInstance().takesPart(hunter) ? "я ещё в пати с человеком, чуть опоздаю" : "меня тут держат, чуть опоздаю. подождёшь?"));
				save(name);
				break;
			}
			case MEET:
			{
				PhantomRelations.getInstance().record(hunter, player, PhantomRelations.Kind.MEETING_KEPT);
				chat.hunterEvent(hunter, player, "MEETING", "вы с игроком " + player.getName() + " договаривались встретиться " + when(meeting) + ", и он пришёл. Поздоровайся одной короткой репликой и позови: пусть кидает пати", pick(MEET_LINES), SAY_COOLDOWN, true);
				save(name);
				break;
			}
			case PARTY:
			{
				PhantomRelations.getInstance().record(hunter, player, PhantomRelations.Kind.MEETING_KEPT);
				remove(name, "they are in one party");
				break;
			}
			case PART:
			{
				remove(name, "no party after all");
				if (both)
				{
					whisper(hunter, player, "ладно, я дальше качаться, удачи");
				}
				break;
			}
			case TELL_MISSED:
			{
				PhantomRelations.getInstance().record(hunter, player, PhantomRelations.Kind.MEETING_MISSED);
				chat.hunterEvent(hunter, player, "MEETING_MISSED", "вы с игроком " + player.getName() + " договаривались встретиться " + when(meeting) + " (" + meeting.place + "). Его не было. Скажи ему в личку одну короткую реплику, что ты недоволен, без грубости", String.format(pick(known.getTemper() >= 1.2 ? MISSED_ANGRY_LINES : MISSED_LINES), when(meeting)), SAY_COOLDOWN, true);
				remove(name, "the friend did not come");
				break;
			}
			case TELL_SORRY:
			{
				whisper(hunter, player, meeting.down ? PhantomSpeech.format(DOWN_LINE, when(meeting)) : String.format(pick(SORRY_LINES), when(meeting)));
				remove(name, meeting.down ? "the world was off" : "the hunter did not come");
				break;
			}
			default:
			{
				remove(name, "nothing to say");
			}
		}
	}

	/** Красной на людях нельзя (раздел 4.246): переносит сама и говорит другу. Не отмылась и к новому часу — просит договориться заново. */
	private void postpone(String name, Meeting meeting, Player hunter, Player player, long now)
	{
		if (_moved.merge(name, 1, Integer::sum) > MOVES)
		{
			whisper(hunter, player, "я всё ещё красный, не выходит. отмоюсь — договоримся заново");
			remove(name, "the hunter is still red");
			return;
		}
		final Meeting later = new Meeting(meeting.player, meeting.name, PhantomRedModel.later(meeting.at, now, PhantomRed.wash(hunter)), meeting.made, meeting.x, meeting.y, meeting.z, meeting.place);
		_meetings.put(name, later);
		_walks.remove(hunter.getObjectId());
		save(name);
		LOGGER.info(getClass().getSimpleName() + ": " + name + " is red, the meeting with " + meeting.name + " moves to " + PhantomMeetingModel.when(later.at, ZonedDateTime.now(), true) + ".");
		whisper(hunter, player, PhantomSpeech.format("я красный, на людях мне нельзя. давай %s, там же? не сможешь — напиши", when(later)));
	}

	private static void whisper(Player hunter, Player player, String text)
	{
		PhantomCompanionManager.whisper(hunter, player, text);
	}

	/** Не отойти: лежит, с другим живым в пати, рейд, ивент, дуэль, осада, обмен, драка с персонажем. */
	private boolean busy(Player hunter, Meeting meeting, long now)
	{
		if ((hunter.getObjectId() == _testBusy) || hunter.isDead() || PhantomRed.is(hunter) || ((now - _called.getOrDefault(hunter.getObjectId(), 0L)) < 5000) || hunter.isInDuel() || hunter.isInOlympiadMode() || hunter.isOnEvent() || PhantomEvents.getInstance().isBusy(hunter) || PhantomOlympiad.getInstance().isBusy(hunter) || (PhantomRaid.getInstance().raidOf(hunter) != null) || (hunter.isInParty() && PhantomRaid.getInstance().takesPart(hunter)) || PhantomSiege.getInstance().inBattle(hunter) || PhantomTrade.getInstance().holds(hunter))
		{
			return true;
		}
		if (hunter.isInParty())
		{
			for (Player member : hunter.getParty().getMembers())
			{
				if ((member != hunter) && PhantomCompanionManager.living(member))
				{
					return member.getObjectId() != meeting.player;
				}
			}
		}
		return hunter.isInCombat() && ((hunter.getPvpFlag() > 0) || ((hunter.getTarget() instanceof Player foe) && (foe != hunter)));
	}

	/**
	 * Тик пешки: пора — бросает кач и идёт, пришла — стоит и ждёт.
	 * @param called позвали в пати, гонится за проклятым оружием или дерётся с персонажем: это важнее
	 */
	Drive drive(Player player, long now, boolean called)
	{
		final int id = player.getObjectId();
		if (_meetings.isEmpty() && _walks.isEmpty())
		{
			return Drive.NONE;
		}
		if (called)
		{
			_called.put(id, now);
		}
		else
		{
			_called.remove(id);
		}
		final Meeting meeting = enabled() ? _meetings.get(player.getName()) : null;
		Walk walk = _walks.get(id);
		if ((meeting == null) || !PhantomMeetingModel.goes(meeting, now, patience()))
		{
			if (walk == null)
			{
				return Drive.NONE;
			}
			_walks.remove(id);
			return walk.left && !called && !player.isInParty() && !player.isDead() ? Drive.DONE : Drive.NONE;
		}
		// Друг уже позвал в пати: дальше ведёт пати.
		final boolean together = player.isInParty() && (World.getPlayer(meeting.player) != null) && (World.getPlayer(meeting.player).getParty() == player.getParty());
		if (called || together || player.isTeleporting() || busy(player, meeting, now))
		{
			if ((walk != null) && !player.isTeleporting())
			{
				walk.left = false;
				walk.since = now;
			}
			return Drive.NONE;
		}
		if (walk == null)
		{
			walk = new Walk();
			walk.fight = now;
			_walks.put(id, walk);
		}
		final Location at = new Location(meeting.x, meeting.y, meeting.z);
		if (!walk.left)
		{
			if (player.isInCombat() && ((now - walk.fight) < FIGHT_GRACE))
			{
				return Drive.NONE;
			}
			if (!PhantomFares.affords(player, at))
			{
				return cannotPay(player, meeting);
			}
			walk.left = true;
			walk.since = now;
			PhantomHunterManager.getInstance().leaveForMeeting(player, now);
		}

		// Место бывает и в поле: кого бьют, тот отбивается.
		if (!player.isInsideZone(ZoneId.PEACE) && (PhantomDuel.attacker(player) != null))
		{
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
		final double distance = player.calculateDistance2D(at);
		final boolean floor = Math.abs(player.getZ() - meeting.z) < 300;
		if ((distance <= ARRIVED) && floor)
		{
			walk.since = now;
			if (meeting.state == State.OPEN)
			{
				meeting.arrive(now);
				save(player.getName());
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " is at the place and waits for " + meeting.name + ".");
				final Player friend = World.getPlayer(meeting.player);
				if ((friend != null) && friend.isOnline() && (friend.calculateDistance3D(player) > NEAR))
				{
					whisper(player, friend, PhantomSpeech.format("я уже тут, %s", meeting.place));
				}
			}
			if ((distance > (STAND * 2)) && !player.isMoving())
			{
				go(player, at);
			}
			return Drive.FIGHTS;
		}
		if ((distance > WALK) || !floor)
		{
			// В другой город — за плату, как все (раздел 4.244); ближе билет ничего не стоит.
			if (PhantomFares.enabled() && !PhantomHunterManager.payTrip(player, at))
			{
				cannotPay(player, meeting);
				_walks.remove(id);
				return Drive.DONE;
			}
			player.getAI().setIntentionActive();
			player.teleToLocation(walk.tries++ < 2 ? PhantomNewYear.arrival(meeting.x, meeting.y, meeting.z, id) : at, false);
			walk.since = now;
		}
		else if ((now - walk.since) > LOST)
		{
			player.getAI().setIntentionActive();
			player.teleToLocation(at, false);
			walk.since = now;
		}
		else if (!player.isMoving())
		{
			go(player, at);
		}
		return Drive.FIGHTS;
	}

	/** На гейткипера не хватает: друг узнаёт об этом сразу. Его нет в игре — встреча остаётся, и потом она извинится, как за всякую неявку. */
	private Drive cannotPay(Player player, Meeting meeting)
	{
		final Player friend = World.getPlayer(meeting.player);
		if ((friend != null) && friend.isOnline())
		{
			whisper(player, friend, PhantomSpeech.format("не смогу приехать (%s): на гейткипера не хватает. давай в другой раз или поближе", meeting.place));
			_walks.remove(player.getObjectId());
			remove(player.getName(), "no money for the gatekeeper");
		}
		return Drive.NONE;
	}

	private static void go(Player player, Location at)
	{
		if (player.isSitting())
		{
			player.standUp();
			return;
		}
		player.setRunning();
		PhantomHunterManager.runTo(player, at);
	}

	// ---------- Хранение ----------

	private void save(String name)
	{
		final Meeting meeting = _meetings.get(name);
		if (meeting != null)
		{
			GlobalVariablesManager.getInstance().set(VARIABLE + name, PhantomMeetingModel.encode(meeting));
		}
		ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + name));
	}

	private void remove(String name, String why)
	{
		_moved.remove(name);
		if (_meetings.remove(name) != null)
		{
			GlobalVariablesManager.getInstance().remove(VARIABLE + name);
			ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + name));
			LOGGER.info(getClass().getSimpleName() + ": " + name + " has no meeting any more: " + why + ".");
		}
	}

	/** Самопроверка BONDS: перечитать встречу из записи, как после перезапуска. */
	boolean reload(Player hunter, long now)
	{
		final Meeting meeting = PhantomMeetingModel.decode(GlobalVariablesManager.getInstance().getString(VARIABLE + hunter.getName(), ""));
		if ((meeting == null) || !PhantomMeetingModel.resume(meeting, now, patience()))
		{
			return false;
		}
		_meetings.put(hunter.getName(), meeting);
		return true;
	}

	/** Самопроверка BONDS: убрать за собой. */
	void forget(List<Player> hunters)
	{
		for (Player hunter : hunters)
		{
			remove(hunter.getName(), "the self-test is over");
		}
		_drafts.clear();
	}

	private static long pair(Player hunter, Player player)
	{
		return (((long) hunter.getObjectId()) << 32) | (player.getObjectId() & 0xFFFFFFFFL);
	}

	static PhantomMeetings getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomMeetings INSTANCE = new PhantomMeetings();
	}
}
