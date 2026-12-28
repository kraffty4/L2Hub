// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeroDreamModel.Dream;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeroDreamModel.Fight;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeroDreamModel.Outcome;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeroDreamModel.Step;
import org.l2jmobius.gameserver.mechanics.olympiad.Hero;
import org.l2jmobius.gameserver.mechanics.olympiad.Olympiad;

/**
 * L2Hub: мечта «стать героем» (docs/PHANTOMS.md, раздел 4.196; ключ {@code HunterHeroDream}, по умолчанию выключен) — мост между личной целью охотника и сезоном Олимпиады.
 * Мечтатель точит бижутерию и не рискует вещами посреди сезона, придерживает адену на свитки, на соревнования идёт без уговоров и первым. Запоминает, кому проиграл, и встаёт в ту же очередь, что обидчик.
 * Пару подбирает Mobius, поэтому реванш он ищет, а не назначает. Очков, побед и геройства мечта не даёт.
 * Всё, что нужно другим («Мечты»), — здесь: {@link #dreams}, {@link #step}, {@link #answer}. Хранится в глобальных переменных по имени охотника, как уговор ({@link PhantomPact}).
 */
public final class PhantomHeroDream
{
	private static final Logger LOGGER = Logger.getLogger(PhantomHeroDream.class.getName());

	private static final String VARIABLE = "L2HubHeroDream_";
	private static final long SAY_COOLDOWN = 600000;
	/** Berserker Spirit снижает защиту: против мага и кинжальщика мечтатель берёт у баффера арены другое. */
	private static final int BERSERKER = 4352;
	private static final int[] WIND_WALK = { 4342, 2 };
	private static final int[] GUIDANCE = { 4358, 3 };
	private static final Set<String> QUESTIONS = Set.of("о чем мечтаешь", "какая у тебя мечта", "мечта", "твоя мечта", "хочешь стать героем", "реванш", "what do you dream of", "what do you dream about", "what is your dream", "dream", "rematch");

	private static final String[] REVENGE_LINES = { "вот и реванш! теперь квиты", "ну наконец-то, должок вернул)", "а я говорил, что ещё встретимся" };
	private static final String[] LOST_LINES = { "запомнил тебя. ещё встретимся на оли", "ладно, твоя взяла. жди реванша", "неплохо. в следующий раз будет иначе" };
	private static final String[] AGAIN_LINES = { "опять ты... всё равно дожму", "второй раз подряд. ну ничего, готовлюсь", "да что ж такое, снова ты" };
	private static final String[] HERO_LINES = { "Я ГЕРОЙ! шёл к этому не один сезон", "геройство моё! спасибо всем, кто дрался", "ну всё, мечта сбылась, я герой)" };

	/** Бой, в котором охотник сейчас: счёт до него и кто напротив. */
	private static final class Match
	{
		final int won;
		final int lost;
		int opponent;
		String name = "";

		Match(int won, int lost)
		{
			this.won = won;
			this.lost = lost;
		}
	}

	/** Имя охотника → мечта; кривая запись сюда не попадает. */
	private final Map<String, Dream> _dreams = new ConcurrentHashMap<>();
	private final Map<Integer, Match> _matches = new ConcurrentHashMap<>();

	private PhantomHeroDream()
	{
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Dream dream = PhantomHeroDreamModel.decode(String.valueOf(entry.getValue()));
				if (dream != null)
				{
					_dreams.put(entry.getKey().substring(VARIABLE.length()), dream);
				}
			}
		}
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_HERO_DREAM && PhantomHuntersConfig.HUNTER_OLYMPIAD;
	}

	/** @return охотник мечтает о геройстве. Начавший путь не бросает его, если долю мечтателей снизили. */
	public static boolean dreams(Player hunter)
	{
		return enabled() && (getInstance()._dreams.containsKey(hunter.getName()) || PhantomHeroDreamModel.chosen(hunter.getName(), PhantomHuntersConfig.HUNTER_HERO_DREAM_SHARE)) && PhantomRelations.isHunter(hunter) && !PhantomManager.getInstance().isSecret(hunter);
	}

	private Dream dream(Player hunter)
	{
		final int season = Olympiad.getInstance().getCurrentCycle();
		final Dream dream = _dreams.get(hunter.getName());
		return dream == null ? Dream.start(season) : dream.at(season);
	}

	private void put(String hunterName, Dream dream)
	{
		_dreams.put(hunterName, dream);
		GlobalVariablesManager.getInstance().set(VARIABLE + hunterName, PhantomHeroDreamModel.encode(dream));
		// Боёв немного, а терять счёт при сбое незачем.
		ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + hunterName));
	}

	/** Охотников сбросили: персонаж новый, счёт и обидчик прежнего к нему не относятся. */
	void onReset(Collection<String> names)
	{
		final List<String> gone = _dreams.keySet().stream().filter(name -> (names == null) || names.stream().anyMatch(name::equalsIgnoreCase)).toList();
		for (String name : gone)
		{
			_dreams.remove(name);
			GlobalVariablesManager.getInstance().remove(VARIABLE + name);
		}
		if (!gone.isEmpty())
		{
			PhantomGlobals.save(gone.stream().map(name -> VARIABLE + name).toArray(String[]::new));
		}
	}

	// ---------- Подготовка ----------

	/** Чего не хватает до геройства. Примерка покупок — не для тика. */
	public static Step step(Player hunter)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		return PhantomHeroDreamModel.step(Hero.getInstance().isUnclaimedHero(hunter.getObjectId()), hunter.isNoble(), hunter.getPlayerClass().level() >= 3, (template == null) || (PhantomHunterOutfit.want(hunter, template) == null), !PhantomHuntersConfig.HUNTER_ENCHANT || (PhantomEnchant.next(hunter, PhantomEnchant.temper(hunter.getName())) == null), Olympiad.getInstance().inCompPeriod());
	}

	/** Докуда точить эту вещь. Не мечтатель — как решил характер. */
	static int enchantGoal(Player player, int goal, int safe)
	{
		return dreams(player) ? PhantomHeroDreamModel.enchantGoal(goal, safe, Olympiad.getInstance().isOlympiadEnd() ? 0 : Olympiad.getInstance().getCompetitionDone(player.getObjectId())) : goal;
	}

	/** @return адена на недостающие свитки: на необязательное (казна клана, сезонные покупки) её не тратит */
	static long saving(Player player)
	{
		return PhantomHuntersConfig.HUNTER_ENCHANT && dreams(player) ? PhantomEnchant.left(player) : 0;
	}

	/** Баф арены под соперника. */
	int[] arenaBuff(Player hunter, Player rival, int[] buff)
	{
		if ((buff[0] != BERSERKER) || PhantomHunterOutfit.caster(hunter) || (rival == null) || !dreams(hunter))
		{
			return buff;
		}
		return PhantomHunterOutfit.caster(rival) ? WIND_WALK : (rival.getActiveWeaponItem() != null) && String.valueOf(rival.getActiveWeaponItem().getItemType()).toUpperCase(Locale.ROOT).contains("DAGGER") ? GUIDANCE : buff;
	}

	// ---------- Очередь и бой ----------

	/** @return в какой очереди сейчас ждёт обидчик ({@link PhantomCompat#olympiadQueue}) */
	int rivalQueue(Player hunter)
	{
		final Player rival = rival(hunter);
		return rival == null ? PhantomOlympiadQueueModel.NONE : PhantomCompat.olympiadQueue(rival);
	}

	Player rival(Player hunter)
	{
		final Dream dream = dreams(hunter) ? _dreams.get(hunter.getName()) : null;
		return (dream == null) || (dream.rival() == 0) ? null : World.getPlayer(dream.rival());
	}

	/** Охотник на стадионе. */
	void onStadium(Player hunter, Player opponent)
	{
		if (!dreams(hunter))
		{
			return;
		}
		final int id = hunter.getObjectId();
		final Match match = _matches.computeIfAbsent(id, key -> new Match(Olympiad.getInstance().getCompetitionWon(id), Olympiad.getInstance().getCompetitionLost(id)));
		if (opponent != null)
		{
			match.opponent = opponent.getObjectId();
			match.name = opponent.getName();
		}
	}

	/** Охотник не на стадионе: если только что был — Mobius уже записал исход. Ничью и неявку счёт побед и поражений не меняет, их не запоминает. */
	void offStadium(Player hunter)
	{
		final Match match = _matches.isEmpty() ? null : _matches.remove(hunter.getObjectId());
		if ((match == null) || !dreams(hunter))
		{
			return;
		}
		final boolean won = Olympiad.getInstance().getCompetitionWon(hunter.getObjectId()) > match.won;
		if (!won && (Olympiad.getInstance().getCompetitionLost(hunter.getObjectId()) <= match.lost))
		{
			return;
		}
		final Dream before = dream(hunter);
		final Fight fight = PhantomHeroDreamModel.after(before, won, match.opponent, match.name);
		put(hunter.getName(), fight.dream());
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + (won ? " beat " : " lost to ") + (match.name.isEmpty() ? "?" : match.name) + " (" + fight.outcome().name().toLowerCase(Locale.ROOT) + "), season " + fight.dream().wins() + "/" + fight.dream().fights() + (fight.dream().rival() > 0 ? ", wants a rematch with " + fight.dream().rivalName() : "") + ".");

		final Player opponent = match.opponent == 0 ? null : World.getPlayer(match.opponent);
		if (fight.outcome() == Outcome.REVENGE)
		{
			PhantomNews.post("olympiad", hunter.getName() + (PhantomSpeech.en() ? " got even with " + match.name + " at the Olympiad" : " берёт реванш у " + match.name + " на Олимпиаде"), hunter.getName(), hunter);
		}
		if ((opponent == null) || PhantomManager.getInstance().isPhantom(opponent))
		{
			return;
		}
		switch (fight.outcome())
		{
			case REVENGE -> say(hunter, opponent, "OLY_REVENGE", "раньше ты проиграл игроку " + match.name + " на Олимпиаде, а сейчас взял реванш. Скажи ему одну короткую реплику", REVENGE_LINES);
			case LOST -> say(hunter, opponent, "OLY_LOST", "ты только что проиграл игроку " + match.name + " бой на Олимпиаде и хочешь реванша. Скажи ему одну короткую реплику без злобы", LOST_LINES);
			case LOST_AGAIN -> say(hunter, opponent, "OLY_LOST", "ты снова проиграл игроку " + match.name + " на Олимпиаде и готовишься к реваншу. Скажи ему одну короткую реплику без злобы", AGAIN_LINES);
			default ->
			{
			}
		}
	}

	private static void say(Player hunter, Player player, String kind, String what, String[] lines)
	{
		PhantomChat.getInstance().hunterEvent(hunter, player, kind, what, lines[Rnd.get(lines.length)], SAY_COOLDOWN, true);
	}

	/** Геройство забрано у монумента ({@link PhantomHeroClaim}). */
	void fulfilled(Player hunter)
	{
		if (!dreams(hunter))
		{
			return;
		}
		final Dream dream = dream(hunter);
		final boolean over = Olympiad.getInstance().isOlympiadEnd();
		final int seasons = dream.tries() + (over ? 1 : 0);
		put(hunter.getName(), dream.hero(over));
		PhantomNews.post("olympiad", hunter.getName() + (PhantomSpeech.en() ? " became a hero" : " становится героем") + (seasons > 1 ? (PhantomSpeech.en() ? ", seasons on the way: " : ", сезонов в пути: ") + seasons : ""), hunter.getName(), hunter);
		PhantomChat.getInstance().hunterShout(hunter, HERO_LINES[Rnd.get(HERO_LINES.length)]);
	}

	// ---------- Рассказ ----------

	static boolean asks(String text)
	{
		return (text != null) && QUESTIONS.contains(text.strip().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceFirst("[?!.]+$", ""));
	}

	/** Обидчику, от которого ждёт реванша, пишет и сам: ему — как знакомому ({@link PhantomDreams#confides}). */
	static boolean confides(Player hunter, Player player)
	{
		return (getInstance().dream(hunter).rival() == player.getObjectId()) || PhantomDreams.confides(hunter, player);
	}

	/** «О чём мечтаешь?» — ответ без мозгов. */
	static boolean onWhisper(Player player, Player hunter, String text)
	{
		if (!asks(text) || !dreams(hunter))
		{
			return false;
		}
		if (PhantomWallet.mayAnswer(player, hunter))
		{
			PhantomCompanionManager.whisper(hunter, player, confides(hunter, player) ? answer(hunter, player) : PhantomDreams.joke());
		}
		return true;
	}

	/** Мечта, следующий шаг, счёт сезона и обидчик одной фразой. */
	public static String answer(Player hunter, Player player)
	{
		final boolean en = PhantomSpeech.en();
		final Dream dream = getInstance().dream(hunter);
		final boolean hero = Hero.getInstance().isHero(hunter.getObjectId());
		final StringBuilder sb = new StringBuilder(hero ? (en ? "I'm a hero, now I have to keep it. " : "Я герой, теперь надо удержать. ") : en ? "I want to become a hero. " : "Хочу стать героем. ");
		sb.append(switch (step(hunter))
		{
			case CLAIM -> en ? "I won the season, off to the monument." : "Сезон выиграл, иду к монументу.";
			case NOBLE -> en ? "First I need noblesse." : "Сначала нужно дворянство.";
			case PROFESSION -> en ? "First the third class." : "Сначала третья профа.";
			case GEAR -> en ? "Saving for gear." : "Коплю на шмот.";
			case ENCHANT -> en ? "Enchanting gear and jewelry." : "Точу вещи и бижу.";
			case FIGHT -> en ? "Fighting on the Olympiad." : "Дерусь на олимпиаде.";
			case WAIT -> en ? "Ready, waiting for the Olympiad to open." : "Готов, жду начала олимпиады.";
		});
		if (dream.fights() > 0)
		{
			sb.append(en ? " Wins this season: " : " Побед за сезон: ").append(dream.wins()).append(en ? " of " : " из ").append(dream.fights()).append('.');
		}
		if (dream.rival() > 0)
		{
			sb.append(dream.rival() == player.getObjectId() ? (en ? " And I still owe you a rematch." : " И тебе я ещё должен реванш.") : (en ? " Want a rematch with " : " Хочу реванша с ") + dream.rivalName() + ".");
		}
		return sb.toString();
	}

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}); не мечтает — ничего, чужому — только {@code "dreamSecret":true}. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		if ((hunter == null) || (player == null) || !dreams(hunter))
		{
			return;
		}
		if (!confides(hunter, player))
		{
			sb.append("\"dreamSecret\":true,");
			return;
		}
		final Dream dream = dream(hunter);
		sb.append("\"herodream\":{\"step\":\"").append(step(hunter).code).append("\",\"fights\":").append(dream.fights()).append(",\"wins\":").append(dream.wins()).append(",\"tries\":").append(dream.tries()).append(",\"losses\":").append(dream.losses()).append(",\"you\":").append((dream.rival() > 0) && (dream.rival() == player.getObjectId())).append(',');
		FakePlayerBrain.field(sb, "rival", dream.rivalName()).append("},");
	}

	public static PhantomHeroDream getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomHeroDream INSTANCE = new PhantomHeroDream();
	}
}
