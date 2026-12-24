package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomQuestTogetherModel.Deal;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/**
 * L2Hub: совместный квест с живым игроком на High Five (ключ {@code HunterQuestTogether}, по умолчанию выключен): «Into the Flame» (Q618) от Клейна до награды.<br>
 * У игрока и пешки свой прогресс, всё считает штатный скрипт Mobius: пешка говорит с NPC теми же ссылками диалога, руда падает с настоящих мобов, камень выдаёт скрипт.
 * Здесь — кто кого позвал, когда подойти к NPC, когда уступить добивание и как догнать пропущенный этап.<br>
 * Уговор лежит в переменной охотника, этап — в {@code character_quests}, поэтому выход игрока и перезапуск сервера ничего не теряют.
 */
public final class PhantomQuestTogether
{
	private static final Logger LOGGER = Logger.getLogger(PhantomQuestTogether.class.getName());

	static final String DEAL = "L2HubQuestTogether";
	private static final String LAST = "L2HubQuestTogetherLast";

	/** NPC, к которому пришла пати: дальше пешка подходит сама. */
	private static final int NEAR = 900;
	private static final int LAYER = 300;
	private static final int TALK_RANGE = 120;
	private static final int OFFER_RANGE = 1200;
	/** Обида сильнее этой — не пойдёт. */
	private static final double FRESH_GRUDGE = 1;
	private static final long OFFER_WAIT = 180000;
	private static final long OFFER_EVERY = 60000;
	private static final int OFFER_CHANCE = 20;
	/** Одного игрока на квест зовут не чаще. */
	private static final long OFFER_GAP = 3 * 3600000L;
	/** Друг прошёл разговор, а пешка нет: столько ждёт, прежде чем бежать к NPC. */
	private static final long LAG = 15000;
	/** Не управилась за столько — вернуться и попробовать позже. */
	private static final long ERRAND_TIME = 180000;
	private static final long ERRAND_PAUSE = 600000;
	private static final long YIELD_TIME = 15000;
	/** Пати распалась: столько ждёт, что позовут снова. */
	private static final long ALONE_AFTER = 120000;
	private static final long SAY = 60000;

	private static final String[] START_LINES = { "го) сначала к Клейну у Зала Пламени, потом к Хильде в Годдард", "давай, я в деле. берём у Клейна и к Хильде в Годдард" };
	private static final String[] OFFER_LINES = { "слушай, мне на Into the Flame надо, го вместе?", "не хочешь на квест сходить? Into the Flame, вдвоём быстрее" };
	private static final String[] LEVEL_LINES = { "туда с 60-го берут, рано ещё", "не, на этот квест нужен 60-й" };
	private static final String[] STRANGER_LINES = { "сорян, я с незнакомыми на квесты не хожу. покачаемся вместе, там видно будет", "давай сначала просто в пати походим, а там и на квест" };
	private static final String[] REFUSED_LINES = { "не, с тобой не пойду", "после того что было? сам иди" };
	private static final String[] BUSY_LINES = { "не могу щас, давай потом", "я сегодня уже находился по квестам, в другой раз" };
	private static final String[] MINE_FULL_LINES = { "у меня руды уже хватает, добивай ты, а то тебе не падает", "я набрал. последний удар теперь твой" };
	private static final String[] YOURS_FULL_LINES = { "у тебя уже полный набор, дай мне добивать, а то мне не падает", "мне ещё руда нужна, последний удар за мной ок?" };
	private static final String[] BOTH_FULL_LINES = { "всё, у обоих полный набор, погнали к Хильде", "набрали) теперь к Хильде в Годдард" };
	private static final String[] NO_FARE_LINES = { "мне к NPC надо, а на гейт не хватает. накоплю и съезжу", "на телепорт адены нет, к NPC потом сгоняю" };
	private static final String[] ERRAND_LINES = { "я у NPC не отметился, сбегаю и вернусь", "ща, я быстро до NPC и назад" };
	private static final String[] DONE_LINES = { "всё, сдал) спасибо за компанию", "готово, камень у меня. вдвоём и правда быстрее" };
	private static final String[] DROPPED_LINES = { "ну ладно, передумал так передумал", "ок, тогда без квеста" };

	/** Что делает охотник без пати на этом тике. */
	enum Drive
	{
		NONE,
		LEADS,
		DONE
	}

	/** Уговор охотника, пока он в мире. */
	private static final class Walk
	{
		Deal deal;
		long talkAt;
		long behindSince;
		long errandSince;
		long errandAfter;
		/** Свой этап на прошлом тике; -1 — ещё не смотрели. */
		int mine = -1;
		int mob;
		long mobSince;
		int spared;
		long aloneAt;

		Walk(Deal deal)
		{
			this.deal = deal;
		}
	}

	private record Offer(int hunter, long until)
	{
	}

	private static final Map<Integer, Walk> WALKS = new ConcurrentHashMap<>();
	/** Игрок → кто его позвал. */
	private static final Map<Integer, Offer> OFFERS = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> OFFERED = new ConcurrentHashMap<>();
	private static volatile boolean _command;
	private static volatile long _nextOffers;

	private PhantomQuestTogether()
	{
	}

	private static Quest quest()
	{
		return ScriptManager.getInstance().getQuest(PhantomQuestTogetherModel.QUEST);
	}

	private static int cond(Player player, Quest quest)
	{
		final QuestState state = player.getQuestState(quest.getName());
		return (state != null) && state.isStarted() ? state.getCond() : 0;
	}

	private static long count(Player player, int item)
	{
		return player.getInventory().getInventoryItemCount(item, -1);
	}

	private static String line(String[] lines)
	{
		return lines[Rnd.get(lines.length)];
	}

	private static void say(Player hunter, Player player, String kind, String what, String[] lines)
	{
		PhantomChat.getInstance().hunterEvent(hunter, player, "QUEST_" + kind, what + ". Скажи об этом одной короткой репликой", line(lines), SAY, true);
	}

	// ---------- Уговор ----------

	/** Раз в 10 с: приглашения живым и уборка. */
	static void control(long now)
	{
		WALKS.keySet().removeIf(id -> World.getPlayer(id) == null);
		if (!PhantomHuntersConfig.HUNTER_QUEST_TOGETHER)
		{
			return;
		}
		if (!_command)
		{
			_command = true;
			VoicedCommandHandler.getInstance().registerHandler(new Command());
		}
		if (now < _nextOffers)
		{
			return;
		}
		_nextOffers = now + OFFER_EVERY;
		OFFERS.values().removeIf(offer -> now > offer.until());
		OFFERED.values().removeIf(at -> (now - at) > OFFER_GAP);
		for (Player player : World.getPlayers())
		{
			if ((player.getLevel() >= PhantomQuestTogetherModel.MIN_LEVEL) && !OFFERED.containsKey(player.getObjectId()) && PhantomNear.getInstance().isLive(player) && !player.isInCombat() && !player.isDead() && (player.getInstanceId() == 0) && (!player.isInParty() || player.getParty().isLeader(player)) && (Rnd.get(100) < OFFER_CHANCE))
			{
				offer(player, now);
			}
		}
	}

	/** Знакомый охотник рядом зовёт на квест сам. */
	private static void offer(Player player, long now)
	{
		for (Player hunter : World.getVisibleObjectsInRange(player, Player.class, OFFER_RANGE))
		{
			if (!PhantomHunterManager.getInstance().isHunter(hunter) || WALKS.containsKey(hunter.getObjectId()) || (refusal(hunter, player, now) != null) || !PhantomHunterManager.getInstance().acceptsInvite(PhantomData.getInstance().getTemplate(hunter.getName()), player) || !PhantomInitiative.getInstance().mayAddress(hunter, player, now))
			{
				continue;
			}
			PhantomInitiative.getInstance().book(hunter, player, now);
			OFFERED.put(player.getObjectId(), now);
			OFFERS.put(player.getObjectId(), new Offer(hunter.getObjectId(), now + OFFER_WAIT));
			say(hunter, player, "OFFER", "ты зовёшь знакомого, игрока " + player.getName() + ", вместе пройти квест " + PhantomQuestTogetherModel.TITLE + ": у Клейна взять, у Хильды в Годдарде уточнить, в Garden of Beasts набрать по 50 руды", OFFER_LINES);
			LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " offers the quest to " + player.getName() + ".");
			return;
		}
	}

	/** @return заготовки отказа или {@code null} — пойдёт */
	private static String[] refusal(Player hunter, Player player, long now)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(hunter, player) || (relations.grudge(hunter, player) >= FRESH_GRUDGE))
		{
			return REFUSED_LINES;
		}
		if (Math.min(hunter.getLevel(), player.getLevel()) < PhantomQuestTogetherModel.MIN_LEVEL)
		{
			return LEVEL_LINES;
		}
		final boolean together = hunter.isInParty() && (hunter.getParty() == player.getParty());
		if (together && !PhantomCompanionManager.getInstance().isOwner(player, PhantomData.getInstance().getTemplate(hunter.getName())))
		{
			// В этой пати он ходит за другим: с тобой на квест не уйдёт.
			return BUSY_LINES;
		}
		final boolean clan = (hunter.getClanId() != 0) && (hunter.getClanId() == player.getClanId());
		if (!together && !clan && !PhantomRegulars.knows(hunter, player) && !relations.isFriend(hunter, player) && (relations.gratitude(hunter, player) <= 0))
		{
			return STRANGER_LINES;
		}
		final Walk walk = WALKS.get(hunter.getObjectId());
		final boolean taken = (walk != null) && (walk.deal.friend() != player.getObjectId());
		return taken || PhantomEvents.getInstance().isBusy(hunter) || !PhantomQuestTogetherModel.rested(hunter.getVariables().getLong(LAST, 0), now) ? BUSY_LINES : null;
	}

	/** Игрок зовёт охотника: командой, шёпотом или ответом на приглашение. Отказ и согласие охотник говорит сам. */
	private static void ask(Player player, Player hunter, long now)
	{
		final Quest quest = quest();
		if ((quest == null) || !PhantomNear.getInstance().isLive(player))
		{
			return;
		}
		final String[] refused = refusal(hunter, player, now);
		if (refused != null)
		{
			say(hunter, player, "NO", player.getName() + " зовёт тебя на квест " + PhantomQuestTogetherModel.TITLE + ", а ты отказываешься: " + (refused == LEVEL_LINES ? "туда берут с 60-го уровня" : refused == STRANGER_LINES ? "вы почти не знакомы" : refused == BUSY_LINES ? "сейчас не можешь" : "у тебя на него обида"), refused);
			return;
		}
		if (!load(hunter, quest))
		{
			return;
		}
		if (!hunter.isInParty() || (hunter.getParty() != player.getParty()))
		{
			// Отказ в пати (дальний уровень, нет места) охотник или сервер скажет сам. Приглашение соклана бывает отложенным: его ведёт тик охотника, пати появится чуть позже.
			PhantomCompanionManager.getInstance().onInvited(player, hunter, PartyDistributionType.FINDERS_KEEPERS);
			if (!PhantomClanInvite.getInstance().pending(hunter) && (!hunter.isInParty() || (hunter.getParty() != player.getParty())))
			{
				return;
			}
		}
		OFFERS.remove(player.getObjectId());
		if (WALKS.containsKey(hunter.getObjectId()))
		{
			return;
		}
		final Walk walk = new Walk(new Deal(player.getObjectId(), player.getName(), cond(player, quest), now));
		WALKS.put(hunter.getObjectId(), walk);
		save(hunter, walk);
		LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " (" + hunter.getLevel() + ", step " + cond(hunter, quest) + ") goes for " + quest.getName() + " with " + player.getName() + " (" + player.getLevel() + ", step " + cond(player, quest) + ").");
		say(hunter, player, "START", "вы с игроком " + player.getName() + " договорились пройти квест " + PhantomQuestTogetherModel.TITLE + ": сначала к Клейну у Зала Пламени, потом к Хильде в Годдард", START_LINES);
	}

	/**
	 * Шёпот охотнику: зов на квест или ответ на его приглашение.
	 * @return слова обработаны, мозгам не передавать
	 */
	static boolean onWhisper(Player player, Player hunter, String text)
	{
		if (!PhantomHuntersConfig.HUNTER_QUEST_TOGETHER || !PhantomHunterManager.getInstance().isHunter(hunter))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final Offer offer = OFFERS.get(player.getObjectId());
		if ((offer != null) && (offer.hunter() == hunter.getObjectId()) && (now <= offer.until()))
		{
			final Boolean answer = PhantomQuestTogetherModel.answer(text);
			if (answer != null)
			{
				OFFERS.remove(player.getObjectId());
				if (answer)
				{
					ask(player, hunter, now);
				}
				// Отказ — обычная реплика: пусть ответит разговор.
				return answer;
			}
		}
		if (!PhantomQuestTogetherModel.asks(text))
		{
			return false;
		}
		ask(player, hunter, now);
		return true;
	}

	/** Этапы квеста из базы: вход охотника их не читает. Расхождение после аварии чинится здесь же. */
	private static boolean load(Player hunter, Quest quest)
	{
		try
		{
			final QuestState state = PhantomGuildResume.load(hunter, quest);
			if ((state != null) && state.isStarted())
			{
				final int right = PhantomQuestTogetherModel.repair(state.getCond(), count(hunter, PhantomQuestTogetherModel.ORE), count(hunter, PhantomQuestTogetherModel.VACUALITE));
				if (right != state.getCond())
				{
					LOGGER.info("PhantomQuestTogether: " + hunter.getName() + ": step " + state.getCond() + " does not match the items, back to " + right + ".");
					state.setCond(right);
				}
			}
			return state != null;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "PhantomQuestTogether: " + hunter.getName() + ": quest is not loaded: " + e.getMessage(), e);
			return false;
		}
	}

	private static void save(Player hunter, Walk walk)
	{
		hunter.getVariables().set(DEAL, walk.deal.encode());
	}

	/** Охотник вошёл в мир: уговор — в память, если ещё в силе. */
	static void restored(Player hunter, long now)
	{
		final String saved = hunter.getVariables().getString(DEAL, "");
		if (saved.isEmpty())
		{
			return;
		}
		final Deal deal = PhantomQuestTogetherModel.decode(saved);
		if (deal == null)
		{
			hunter.getVariables().remove(DEAL);
			return;
		}
		final Quest quest = quest();
		// Квест не прочитан — уговор остаётся в базе до следующего входа.
		if ((quest != null) && load(hunter, quest))
		{
			WALKS.put(hunter.getObjectId(), new Walk(deal));
			LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " remembers the quest with " + deal.name() + ", step " + cond(hunter, quest) + ".");
		}
	}

	/**
	 * Для смены героя ({@link PhantomPersons}).
	 * @param hero герой в мире или {@code null}
	 * @param saved уговор из базы, когда героя в мире нет
	 * @param except этого игрока не считать
	 * @return друг, с которым квест не закончен, сейчас в игре
	 */
	static boolean waitsOnline(Player hero, String saved, int except, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_QUEST_TOGETHER)
		{
			return false;
		}
		final Walk walk = hero == null ? null : WALKS.get(hero.getObjectId());
		final Deal deal = walk != null ? walk.deal : hero == null ? PhantomQuestTogetherModel.decode(saved) : null;
		final Player friend = (deal == null) || (deal.friend() == except) || PhantomQuestTogetherModel.expired(deal, now) ? null : World.getPlayer(deal.friend());
		return (friend != null) && friend.isOnline() && !friend.isInOfflineMode();
	}

	/** Конец уговора. Недособранный квест снимается, чтобы не висел в журнале. */
	private static void end(Player hunter, Quest quest, String why)
	{
		WALKS.remove(hunter.getObjectId());
		hunter.getVariables().remove(DEAL);
		final QuestState state = quest == null ? null : hunter.getQuestState(quest.getName());
		if ((state != null) && state.isStarted())
		{
			state.exitQuest(true);
		}
		LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " ends the quest: " + why + ".");
	}

	// ---------- В пати ----------

	/**
	 * Тик охотника в пати с тем, с кем договорился.
	 * @return занят квестом; иначе ходит и дерётся, как обычно в пати
	 */
	static boolean drive(Player hunter, Player owner, long now)
	{
		final Walk walk = PhantomHuntersConfig.HUNTER_QUEST_TOGETHER ? WALKS.get(hunter.getObjectId()) : null;
		final Quest quest = walk == null ? null : quest();
		if ((quest == null) || (walk.deal.friend() != owner.getObjectId()))
		{
			return false;
		}
		walk.aloneAt = 0;
		final int mine = cond(hunter, quest);
		int friend = PhantomQuestTogetherModel.progress(walk.deal.seen(), cond(owner, quest));
		if ((friend < 0) && (mine <= 2))
		{
			say(hunter, owner, "DROPPED", owner.getName() + " бросил квест, на который вы пошли вместе. Ты не в обиде", DROPPED_LINES);
			end(hunter, quest, owner.getName() + " gave the quest up");
			return false;
		}
		if (friend < 0)
		{
			// Своё пешка собрала: дальше только сдать.
			friend = PhantomQuestTogetherModel.FINISHED;
		}
		if (friend != walk.deal.seen())
		{
			walk.deal = walk.deal.saw(friend);
			save(hunter, walk);
			LOGGER.info("PhantomQuestTogether: " + owner.getName() + " is on step " + friend + ", " + hunter.getName() + " on " + mine + ".");
			if ((friend == 3) && (mine == 2))
			{
				say(hunter, owner, "YOURS_FULL", "вы с игроком " + owner.getName() + " собираете руду на квест. У него уже 50 из 50, у тебя " + count(hunter, PhantomQuestTogetherModel.ORE) + ". Пока мобов добивает он, тебе руда не падает, попроси давать последний удар тебе", YOURS_FULL_LINES);
			}
			else if ((friend == 3) && (mine == 3))
			{
				bothFull(hunter, owner);
			}
		}
		if ((walk.mine == 2) && (mine == 3))
		{
			LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " has all the ore.");
			if (friend == 2)
			{
				say(hunter, owner, "MINE_FULL", "вы с игроком " + owner.getName() + " собираете руду на квест. У тебя уже 50 из 50, у него ещё нет. Пока мобов добиваешь ты, ему руда не падает: скажи, что последний удар теперь его", MINE_FULL_LINES);
			}
			else if (friend == 3)
			{
				bothFull(hunter, owner);
			}
		}
		walk.mine = mine;
		if (spare(walk, hunter, mine, friend, now))
		{
			return true;
		}
		if (hunter.isInCombat() || hunter.isCastingNow() || hunter.isDead())
		{
			return false;
		}

		final int id = PhantomQuestTogetherModel.npc(mine);
		final Npc npc = id == 0 ? null : npc(id);
		if (npc == null)
		{
			walk.behindSince = 0;
			return false;
		}
		if (close(hunter, npc))
		{
			if ((walk.errandSince > 0) && ((now - walk.errandSince) > ERRAND_TIME))
			{
				walk.errandSince = 0;
				walk.errandAfter = now + ERRAND_PAUSE;
				LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " cannot talk to " + npc.getName() + ", back to the party.");
				return false;
			}
			if (now < walk.errandAfter)
			{
				return false;
			}
			if (walk.errandSince == 0)
			{
				walk.errandSince = now;
			}
			visit(walk, hunter, owner, quest, npc, now);
			return true;
		}
		walk.errandSince = 0;
		// Друг этот разговор уже прошёл, а пешка была не с ним.
		if (!PhantomQuestTogetherModel.behind(mine, friend) || (now < walk.errandAfter))
		{
			walk.behindSince = 0;
			return false;
		}
		if (walk.behindSince == 0)
		{
			walk.behindSince = now;
		}
		if ((now - walk.behindSince) < LAG)
		{
			return false;
		}
		walk.behindSince = 0;
		walk.errandSince = now;
		if (!ride(hunter, npc))
		{
			walk.errandSince = 0;
			walk.errandAfter = now + ERRAND_PAUSE;
			say(hunter, owner, "NO_FARE", "тебе надо к NPC вашего общего квеста, а на гейткипера не хватает адены. Скажи, что съездишь, когда накопишь", NO_FARE_LINES);
			return false;
		}
		say(hunter, owner, "ERRAND", "ты пропустил разговор с NPC на вашем общем квесте, сейчас сбегаешь к нему и вернёшься", ERRAND_LINES);
		return true;
	}

	private static void bothFull(Player hunter, Player owner)
	{
		say(hunter, owner, "BOTH_FULL", "вы с игроком " + owner.getName() + " оба набрали по 50 руды на квест, пора вместе к Хильде в Годдард", BOTH_FULL_LINES);
	}

	/** Своей руды хватает, а другу нет: последний удар — ему. */
	private static boolean spare(Walk walk, Player hunter, int mine, int friend, long now)
	{
		final WorldObject target = hunter.getTarget();
		if ((walk.mob == 0) && (target instanceof Monster monster) && !monster.isDead() && (monster.getObjectId() != walk.spared) && (hunter.getCurrentHpPercent() > 50) && PhantomQuestTogetherModel.yields(mine, friend, monster.getId(), monster.getCurrentHpPercent()))
		{
			walk.mob = monster.getObjectId();
			walk.mobSince = now;
			PhantomCompanionManager.calmDown(hunter);
			return true;
		}
		if (walk.mob == 0)
		{
			return false;
		}
		final WorldObject mob = World.findObject(walk.mob);
		if ((mob instanceof Monster monster) && !monster.isDead() && ((now - walk.mobSince) < YIELD_TIME) && (hunter.getCurrentHpPercent() > 50) && PhantomQuestTogetherModel.yields(mine, friend, monster.getId(), monster.getCurrentHpPercent()))
		{
			return true;
		}
		// Друг не добивает — не стоять же под ударами.
		walk.spared = walk.mob;
		walk.mob = 0;
		return false;
	}

	// ---------- К NPC ----------

	private static Npc npc(int id)
	{
		final Spawn spawn = SpawnTable.getInstance().getAnySpawn(id);
		final Npc npc = spawn == null ? null : spawn.getLastSpawn();
		return (npc != null) && npc.isSpawned() ? npc : null;
	}

	private static boolean close(Player hunter, Npc npc)
	{
		return (hunter.calculateDistance2D(npc) < NEAR) && (Math.abs(hunter.getZ() - npc.getZ()) < LAYER);
	}

	/**
	 * К далёкому NPC — телепортом за плату, как все.
	 * @return поехал; {@code false} — на билет не хватает
	 */
	private static boolean ride(Player hunter, Npc npc)
	{
		if (!PhantomHunterManager.payTrip(hunter, npc.getLocation()))
		{
			return false;
		}
		AutoPlayTaskManager.getInstance().stopAutoPlay(hunter);
		hunter.setTarget(null);
		if (hunter.isSitting())
		{
			hunter.standUp();
		}
		hunter.teleToLocation(new Location(npc.getX() + Rnd.get(-80, 80), npc.getY() + Rnd.get(-80, 80), npc.getZ()), false);
		return true;
	}

	/**
	 * Подойти и поговорить.
	 * @param owner с кем в пати; {@code null} — охотник один
	 */
	private static void visit(Walk walk, Player hunter, Player owner, Quest quest, Npc npc, long now)
	{
		if (hunter.calculateDistance2D(npc) > TALK_RANGE)
		{
			walk.talkAt = 0;
			if (hunter.isSitting())
			{
				hunter.standUp();
			}
			else if (!hunter.isMoving())
			{
				hunter.setRunning();
				hunter.getAI().setIntentionMoveTo(new Location(npc.getX() + Rnd.get(-60, 60), npc.getY() + Rnd.get(-60, 60), npc.getZ()));
			}
			return;
		}
		if (walk.talkAt == 0)
		{
			// Живой диалог тоже читает.
			walk.talkAt = now + Rnd.get(2500, 6000);
			return;
		}
		if (now < walk.talkAt)
		{
			return;
		}
		walk.talkAt = 0;
		final int before = cond(hunter, quest);
		final long stones = count(hunter, PhantomQuestTogetherModel.STONE);
		PhantomProfessionQuest.talk(quest, npc, hunter);
		final int after = cond(hunter, quest);
		if ((before == 4) && (after == 0) && (count(hunter, PhantomQuestTogetherModel.STONE) > stones))
		{
			WALKS.remove(hunter.getObjectId());
			hunter.getVariables().remove(DEAL);
			hunter.getVariables().set(LAST, now);
			PhantomCompat.store(hunter);
			LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " finishes " + quest.getName() + " and gets the reward.");
			final Player friend = owner != null ? owner : World.getPlayer(walk.deal.friend());
			if (friend != null)
			{
				say(hunter, friend, "DONE", "ты сдал Клейну квест, на который вы ходили с игроком " + friend.getName() + ", и получил летучий камень. Поблагодари за компанию", DONE_LINES);
			}
			return;
		}
		if (after != before)
		{
			walk.errandSince = 0;
			LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " talked to " + npc.getName() + ": step " + before + " -> " + after + ".");
			PhantomCompat.store(hunter);
		}
	}

	// ---------- Без пати ----------

	/**
	 * Тик охотника на каче: друг вышел или распустил пати. Собранное он сдаёт сам, недособранное ждёт друга {@link PhantomQuestTogetherModel#KEEP}.
	 */
	static Drive alone(Player hunter, long now)
	{
		final Walk walk = PhantomHuntersConfig.HUNTER_QUEST_TOGETHER ? WALKS.get(hunter.getObjectId()) : null;
		final Quest quest = (walk == null) || hunter.isInParty() ? null : quest();
		if (quest == null)
		{
			return Drive.NONE;
		}
		final int mine = cond(hunter, quest);
		if (mine < 3)
		{
			// Ещё ничего не взяли — договариваться заново легче, чем помнить. Соклана тик охотника ведёт в пати не сразу.
			if (PhantomQuestTogetherModel.expired(walk.deal, now) || ((mine == 0) && ((now - walk.deal.since()) > ALONE_AFTER)))
			{
				end(hunter, quest, "the friend is gone");
			}
			return Drive.NONE;
		}
		if (walk.aloneAt == 0)
		{
			walk.aloneAt = now + ALONE_AFTER;
			walk.errandSince = 0;
		}
		if ((now < walk.aloneAt) || hunter.isInCombat() || hunter.isCastingNow() || PhantomEvents.getInstance().isBusy(hunter))
		{
			return Drive.NONE;
		}
		final Npc npc = npc(PhantomQuestTogetherModel.npc(mine));
		if (npc == null)
		{
			return Drive.NONE;
		}
		if (walk.errandSince == 0)
		{
			walk.errandSince = now;
			LOGGER.info("PhantomQuestTogether: " + hunter.getName() + " finishes the quest without " + walk.deal.name() + ", step " + mine + ".");
		}
		if ((now - walk.errandSince) > ERRAND_TIME)
		{
			walk.errandSince = 0;
			walk.aloneAt = now + ERRAND_PAUSE;
			return Drive.DONE;
		}
		if (!close(hunter, npc))
		{
			if (!ride(hunter, npc))
			{
				walk.errandSince = 0;
				walk.aloneAt = now + ERRAND_PAUSE;
				return Drive.NONE;
			}
			return Drive.LEADS;
		}
		visit(walk, hunter, null, quest, npc, now);
		return WALKS.containsKey(hunter.getObjectId()) ? Drive.LEADS : Drive.DONE;
	}

	// ---------- Сведения ----------

	/** Для мозгов — в блок игрока: {@code "together":{"mine":2,"friend":3,"ore":17},}; уговора нет — ничего. */
	static void json(StringBuilder sb, Player hunter, Player player)
	{
		final Walk walk = !PhantomHuntersConfig.HUNTER_QUEST_TOGETHER || (hunter == null) || (player == null) ? null : WALKS.get(hunter.getObjectId());
		final Quest quest = (walk == null) || (walk.deal.friend() != player.getObjectId()) ? null : quest();
		if (quest != null)
		{
			sb.append("\"together\":{\"mine\":").append(cond(hunter, quest)).append(",\"friend\":").append(walk.deal.seen()).append(",\"ore\":").append(count(hunter, PhantomQuestTogetherModel.ORE)).append("},");
		}
	}

	/** {@code .quest} — позвать охотника в цели или по имени, согласиться на его приглашение, узнать, как дела, или передумать. */
	private static final class Command implements IVoicedCommandHandler
	{
		private static final String[] COMMANDS =
		{
			"quest"
		};

		@Override
		public boolean onCommand(String command, Player player, String params)
		{
			if (!PhantomHuntersConfig.HUNTER_QUEST_TOGETHER)
			{
				player.sendMessage(tr("Совместные квесты выключены (HunterQuestTogether)."));
				return true;
			}
			final String arg = params == null ? "" : params.strip();
			final long now = System.currentTimeMillis();
			if ("stop".equalsIgnoreCase(arg) || "стоп".equalsIgnoreCase(arg))
			{
				stop(player);
				return true;
			}
			final Offer offer = OFFERS.get(player.getObjectId());
			Player hunter = null;
			if (Boolean.TRUE.equals(PhantomQuestTogetherModel.answer(arg)))
			{
				hunter = offer == null ? null : World.getPlayer(offer.hunter());
			}
			else if (!arg.isEmpty())
			{
				hunter = World.getPlayer(arg);
			}
			else if ((player.getTarget() instanceof Player target) && (target != player))
			{
				hunter = target;
			}
			if ((hunter != null) && PhantomHunterManager.getInstance().isHunter(hunter) && !PhantomManager.getInstance().isSecret(hunter))
			{
				ask(player, hunter, now);
				return true;
			}
			show(player);
			return true;
		}

		private static void stop(Player player)
		{
			final Quest quest = quest();
			for (Map.Entry<Integer, Walk> entry : new ArrayList<>(WALKS.entrySet()))
			{
				final Player hunter = entry.getValue().deal.friend() == player.getObjectId() ? World.getPlayer(entry.getKey()) : null;
				if ((hunter != null) && (quest != null) && (cond(hunter, quest) < 3))
				{
					say(hunter, player, "DROPPED", player.getName() + " передумал идти с тобой на квест. Ты не в обиде", DROPPED_LINES);
					end(hunter, quest, player.getName() + " changed their mind");
				}
			}
			player.sendMessage(tr("Уговор о квесте снят. Кто уже набрал руду, сдаст её сам."));
		}

		private static void show(Player player)
		{
			final Quest quest = quest();
			boolean any = false;
			for (Map.Entry<Integer, Walk> entry : WALKS.entrySet())
			{
				final Player hunter = entry.getValue().deal.friend() == player.getObjectId() ? World.getPlayer(entry.getKey()) : null;
				if ((hunter != null) && (quest != null))
				{
					any = true;
					player.sendMessage("Into the Flame, " + hunter.getName() + ": " + step(cond(hunter, quest)) + ", " + tr("руды ") + count(hunter, PhantomQuestTogetherModel.ORE) + "/" + PhantomQuestTogetherModel.ORE_NEEDED);
				}
			}
			if (!any)
			{
				player.sendMessage(tr("Возьми знакомого охотника в цель и набери .quest или .quest имя: пойдёте вместе на Into the Flame (с 60-го уровня). .quest stop — передумать."));
			}
		}

		private static String step(int cond)
		{
			return switch (cond)
			{
				case 0 -> tr("взять квест у Клейна");
				case 1 -> tr("поговорить с Хильдой в Годдарде");
				case 2 -> tr("набрать руду в Garden of Beasts");
				case 3 -> tr("отнести руду Хильде");
				default -> tr("отнести минерал Клейну");
			};
		}

		@Override
		public String[] getCommandList()
		{
			return COMMANDS;
		}
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = QUESTTOGETHER}: один охотник проходит разговоры цепочки штатным скриптом, руду на проверку получает готовой. В конце камень и квест убираются.
	 * Живую пати и сбор руды проверяют в игре.
	 */
	static void selfTest(List<Player> world)
	{
		final Quest quest = quest();
		final Npc klein = npc(PhantomQuestTogetherModel.KLEIN);
		final Npc hilda = npc(PhantomQuestTogetherModel.HILDA);
		final Player hunter = world.stream().filter(player -> (player.getLevel() >= PhantomQuestTogetherModel.MIN_LEVEL) && !player.isDead() && !player.isInParty() && !WALKS.containsKey(player.getObjectId())).findFirst().orElse(null);
		if ((quest == null) || (klein == null) || (hilda == null) || (hunter == null) || !load(hunter, quest) || (cond(hunter, quest) != 0))
		{
			LOGGER.info("PhantomQuestTogether: self test WRONG: quest " + (quest != null) + ", Klein " + (klein != null) + ", Hilda " + (hilda != null) + ", hunter " + (hunter == null ? "none" : hunter.getName()) + ".");
			return;
		}
		final long stones = count(hunter, PhantomQuestTogetherModel.STONE);
		final List<Integer> steps = new ArrayList<>();
		PhantomProfessionQuest.talk(quest, klein, hunter);
		steps.add(cond(hunter, quest));
		PhantomProfessionQuest.talk(quest, hilda, hunter);
		steps.add(cond(hunter, quest));
		// Без руды Хильда камень не отдаёт.
		PhantomProfessionQuest.talk(quest, hilda, hunter);
		steps.add(cond(hunter, quest));
		hunter.addItem(ItemProcessType.QUEST, PhantomQuestTogetherModel.ORE, PhantomQuestTogetherModel.ORE_NEEDED, hunter, false);
		load(hunter, quest);
		steps.add(cond(hunter, quest));
		PhantomProfessionQuest.talk(quest, hilda, hunter);
		steps.add(cond(hunter, quest));
		PhantomProfessionQuest.talk(quest, klein, hunter);
		steps.add(cond(hunter, quest));
		final long reward = count(hunter, PhantomQuestTogetherModel.STONE) - stones;
		// Второй раз камень не дают.
		PhantomProfessionQuest.talk(quest, hilda, hunter);
		final long again = count(hunter, PhantomQuestTogetherModel.STONE) - stones;
		if (reward > 0)
		{
			hunter.destroyItemByItemId(ItemProcessType.QUEST, PhantomQuestTogetherModel.STONE, reward, hunter, false);
		}
		final QuestState state = hunter.getQuestState(quest.getName());
		if ((state != null) && state.isStarted())
		{
			state.exitQuest(true);
		}
		final boolean ok = steps.equals(List.of(1, 2, 2, 3, 4, 0)) && (reward == 1) && (again == 1);
		LOGGER.info("PhantomQuestTogether: self test " + (ok ? "OK" : "WRONG") + ": " + hunter.getName() + " steps " + steps + ", reward " + reward + ", after one more talk " + again + ".");
	}
}
