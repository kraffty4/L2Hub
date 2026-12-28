// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcast.Actor;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcast.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Act;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Attitude;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Bond;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Friend;
import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.Story;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: прохожий, который рассказывает живому об изгое (docs/PHANTOMS.md, раздел 4.227). Слух криком легко пропустить, а этот подходит сам: «невзначай» здоровается, рассказывает,
 * что творится у ворот, говорит, где того найти прямо сейчас, и идёт дальше. Позвал к воротам — сцена начинается там же, и злые ждут, пока живой придёт.<br>
 * Рассказчик один на мир за раз; что и когда рассказать — {@link PhantomOutcastModel#story}.
 */
final class PhantomOutcastTale
{
	private static final Logger LOGGER = Logger.getLogger(PhantomOutcastTale.class.getName());

	/** Не нашёл, не дошёл, перебили — следующая попытка через столько. */
	private static final long RETRY = 300000;
	/** Не вышло несколько раз подряд — пробует всё реже, до получаса. */
	private static final int RETRY_MAX = 6;
	/** После этой фразы суть уже сказана: ушёл на полуслове — всё равно рассказал. */
	private static final int GIST = 3;
	/** Столько идёт к живому; тот всё время бежит — не догоняет. */
	private static final long CHASE = 120000;
	/** Ищет живого и рассказывает не дольше. */
	private static final long TIME = 420000;
	/** Живой дерётся — подождёт рядом столько. */
	private static final long PATIENCE = 60000;
	/** Он и так рядом с живым: рассказывать о нём незачем. */
	private static final int HIMSELF = 3000;
	/** Прохожего берут отсюда: выходит, что он и правда был рядом. */
	private static final int NEIGHBOR = 4000;

	// ---------- Слова ----------

	private static final String[] HELLO_LINES =
	{
		"о, живые люди. минутка есть?",
		"привет! я тут мимо, дай отдышаться",
		"хай. можно рядом постою, мана кончилась"
	};
	private static final String[][] NEWS_KIND =
	{
		{
			"у южных ворот Глудио орк один стоит, %s звать. новичок, адену просит",
			"а его гоняют все кому не лень. жалко, он же никому ничего не сделал"
		},
		{
			"знаешь %s? орк-новичок, у южных ворот Глудио побирается",
			"над ним там смеются толпой, а заступиться некому"
		}
	};
	private static final String[][] NEWS_PLAIN =
	{
		{
			"знаешь %s? орк-новичок, у южных ворот Глудио побирается",
			"его там каждый день гоняют, уже ходят смотреть, как в театр"
		}
	};
	private static final String[][] NEWS_EVIL =
	{
		{
			"ржака: у южных ворот Глудио орк %s адену клянчит",
			"мы его гоняем, а он всё равно приходит. вот упёртый"
		}
	};
	private static final String[][] AGAIN_KIND =
	{
		{
			"помнишь орка от ворот, %s? опять его там травят",
			"хоть бы кто вступился. одному ему не отбиться"
		},
		{
			"%s опять у ворот Глудио получает ни за что",
			"ему бы пару советов да пати на вечер, нормальный игрок бы вышел"
		}
	};
	private static final String[][] AGAIN_PLAIN =
	{
		{
			"%s опять у ворот Глудио стоит, помнишь его?",
			"странный он: бьют, а он всё равно приходит и просит"
		}
	};
	private static final String[][] AGAIN_EVIL =
	{
		{
			"%s опять у ворот ноет, помнишь его?",
			"никак не отучим. сам напрашивается"
		}
	};
	/** Имя друга, его имя, имя обидчика. */
	private static final String[] FRIEND_FIRST =
	{
		"слушай, беда. за %s идут, это друг %s, орка от ворот",
		"тут такое... %s убить хотят. единственный, кто с %s водится"
	};
	private static final String[] FRIEND_SECOND =
	{
		"%s обещает его прямо у ворот положить, при всех",
		"%s уже своих собирает. говорит, чтобы нытик смотрел"
	};
	private static final String[] FRIEND_CALL =
	{
		"они сейчас у южных ворот Глудио. если никто не влезет, ему конец",
		"южные ворота Глудио, прямо сейчас. скажи им хоть слово, они сдуются"
	};
	private static final String[] SNAP_FIRST =
	{
		"помнишь орка от ворот, %s? всё, не приходит больше",
		"%s от ворот пропал. никто его больше не видит с протянутой рукой"
	};
	private static final String[] SNAP_DEAD =
	{
		"друга его, %s, при всех убили. с тех пор он ни слова ни с кем"
	};
	private static final String[] SNAP_ALIVE =
	{
		"довели его. теперь смотрит так, что здороваться страшно",
		"был нытик, стал зверь. ни с кем не говорит, только мобов бьёт"
	};
	private static final String[][] TRAIL =
	{
		{
			"%s видели, орка того от ворот. качается как бешеный",
			"звали его в пати, только хмыкнул"
		},
		{
			"опять %s встретился. здороваешься, а он мимо проходит",
			"раньше хоть просил чего-то, а теперь молчит. уж лучше бы ныл"
		}
	};
	private static final String[][] OMEN =
	{
		{
			"с %s что-то не то. ходит и спрашивает, кто где качается. по именам",
			"кто его у ворот бил, те уже по двое ходят"
		}
	};
	private static final String[][] RETURN =
	{
		{
			"%s вернулся. помнишь, орк от ворот? только он больше не просит",
			"он всех, кто его гонял, поимённо помнит. и находит"
		}
	};
	private static final String[] GATE_KIND =
	{
		"он прямо сейчас там стоит. может, хоть ты за него скажешь?"
	};
	private static final String[] GATE_PLAIN =
	{
		"он сейчас там, у южных ворот Глудио. сходи глянь, если не лень"
	};
	private static final String[] GATE_EVIL =
	{
		"он сейчас там, у южных ворот. айда поржём"
	};
	private static final String[] SPOT_LINES =
	{
		"сейчас его видели тут: %s",
		"где-то здесь он сейчас: %s"
	};
	private static final String[] NOWHERE_LINES =
	{
		"где он сейчас, не знаю. обычно у южных ворот Глудио стоит"
	};
	private static final String[] BYE_LINES =
	{
		"ладно, мне бежать пора",
		"ну всё, я дальше. бывай",
		"пойду я, заболтались мы"
	};

	private static final class Tale
	{
		final int teller;
		final int live;
		final Story story;
		final Attitude attitude;
		final Actor actor;
		final Act act;
		final long until;
		final long started;
		boolean called;
		long cameAt;
		long nextLine;
		int stage;

		Tale(Player teller, Player live, Story story, Act act, long now)
		{
			this.teller = teller.getObjectId();
			this.live = live.getObjectId();
			this.story = story;
			this.act = act;
			started = now;
			attitude = PhantomOutcast.attitude(teller);
			actor = new Actor(Role.KIND, now);
			actor.patient = true;
			until = now + TIME;
		}
	}

	private volatile Tale _tale;
	/** Свободного прохожего нет: весь мир каждые десять секунд не перебирать. */
	private long _searchAt;
	/** Живой → {когда пробовать снова, сколько раз подряд сорвалось}: чужая неудача другим не мешает. */
	private final Map<Integer, long[]> _failed = new ConcurrentHashMap<>();
	private int[] _pick;

	/** Участвует в рассказе: другим делам он занят. */
	boolean plays(Player player)
	{
		final Tale tale = _tale;
		return (tale != null) && (tale.teller == player.getObjectId());
	}

	/** Живой может слушать: не лежит, не торгует, не на арене и не на осаде. */
	private static boolean listens(Player live)
	{
		return live.isOnline() && !live.isDead() && !live.isTeleporting() && (live.getInstanceId() == 0) && !live.isInStoreMode() && !live.isInOlympiadMode() && !live.isOnEvent() && !live.inObserverMode() && !live.isInsideZone(ZoneId.SIEGE);
	}

	/**
	 * Раз в 10 секунд: пора ли кому-то из живых услышать новость.
	 * @param me он сам или {@code null}: его нет в мире
	 */
	void control(PhantomOutcast outcast, Player me, List<Player> residents, List<Player> lives, long now)
	{
		final Tale running = _tale;
		if (running != null)
		{
			// Рассказчика увели или он пропал, и его тика больше нет.
			if (now >= (running.until + 10000))
			{
				_tale = null;
				failed(running.live, now);
			}
			return;
		}
		if (now < _searchAt)
		{
			return;
		}
		for (Player live : lives)
		{
			final long[] failed = _failed.get(live.getObjectId());
			if (!listens(live) || ((failed != null) && (now < failed[0])) || ((me != null) && (me.getInstanceId() == live.getInstanceId()) && (me.calculateDistance3D(live) < HIMSELF)))
			{
				continue;
			}
			final Bond bond = outcast.bond(live);
			final Story story = PhantomOutcastModel.story(outcast.world(), bond);
			// О беде друга — только когда к воротам и правда можно позвать.
			if ((story == null) || ((story == Story.FRIEND) && !outcast.callable(true, now)))
			{
				continue;
			}
			final Player teller = teller(outcast, residents, live, story, now);
			if (teller == null)
			{
				continue;
			}
			_pick = null;
			_tale = new Tale(teller, live, story, outcast.world().act(), now);
			LOGGER.info(getClass().getSimpleName() + ": " + teller.getName() + " goes to " + live.getName() + " with " + story + ".");
			return;
		}
		_searchAt = now + 30000;
	}

	private void failed(int live, long now)
	{
		_failed.compute(live, (id, was) ->
		{
			final long times = was == null ? 1 : Math.min(RETRY_MAX, was[1] + 1);
			return new long[]
			{
				now + (RETRY * times),
				times
			};
		});
	}

	/** Кто расскажет: лучше тот, кто и так рядом, иначе ближе по уровню. О беде друга злые не предупреждают. */
	private static Player teller(PhantomOutcast outcast, List<Player> residents, Player live, Story story, long now)
	{
		Player best = null;
		double rank = Double.MAX_VALUE;
		for (Player player : residents)
		{
			final Attitude attitude = PhantomOutcast.attitude(player);
			if ((attitude == null) || ((attitude == Attitude.EVIL) && (story == Story.FRIEND)) || outcast.plays(player) || player.isInCombat() || player.getName().equals(outcast.world().friend()) || player.getName().equals(outcast.world().chief())
				|| PhantomManager.getInstance().isSecret(player) || PhantomRelations.getInstance().isEnemy(player, live) || !PhantomOutcast.ready(player, now))
			{
				continue;
			}
			final double distance = player.getInstanceId() == live.getInstanceId() ? player.calculateDistance2D(live) : Double.MAX_VALUE;
			final double own = distance < NEIGHBOR ? distance / 1000 : 10 + Math.abs(player.getLevel() - live.getLevel()) + (Rnd.get(100) / 100.0);
			if (own < rank)
			{
				rank = own;
				best = player;
			}
		}
		return best;
	}

	/**
	 * Тик рассказчика.
	 * @param called позвали в пати или дерётся: это важнее
	 * @return {@code NONE} — он ничего не рассказывает
	 */
	PhantomEvents.Drive drive(PhantomOutcast outcast, Player player, long now, boolean called)
	{
		final Tale tale = _tale;
		if ((tale == null) || (tale.teller != player.getObjectId()))
		{
			return PhantomEvents.Drive.NONE;
		}
		final Player live = World.getPlayer(tale.live);
		final boolean busy = called || PhantomOutcast.busy(player);
		if (busy || (now >= tale.until) || (live == null) || !listens(live) || ((tale.cameAt == 0) && ((now - tale.started) > CHASE)))
		{
			_tale = null;
			if ((tale.stage >= GIST) && (live != null))
			{
				_failed.remove(tale.live);
				outcast.told(player, live, tale.story, tale.act, tale.called, now);
			}
			else
			{
				failed(tale.live, now);
			}
			return tale.actor.came && !busy ? PhantomEvents.Drive.DONE : PhantomEvents.Drive.NONE;
		}
		// Задел моб живого: отбивается и продолжает рассказ.
		if (PhantomDuel.attacker(player) != null)
		{
			if (!player.isAutoPlaying())
			{
				AutoPlayTaskManager.getInstance().startAutoPlay(player);
			}
			return PhantomEvents.Drive.FIGHTS;
		}
		if (PhantomTrade.getInstance().holds(player))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		PhantomOutcast.stopHunting(player);
		if (!PhantomOutcast.move(player, tale.actor, live.getLocation(), now))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		if (tale.cameAt == 0)
		{
			tale.cameAt = now;
		}
		if ((now < tale.nextLine) || ((tale.stage == 0) && live.isInCombat() && ((now - tale.cameAt) < PATIENCE)))
		{
			return PhantomEvents.Drive.FIGHTS;
		}
		final String line = line(outcast, tale, now);
		if (line != null)
		{
			PhantomChat.getInstance().hunterSay(player, line, "outcast");
			// Успеть прочитать: длинную строку ждут дольше.
			tale.nextLine = now + 3500 + (line.length() * 45L);
			tale.stage++;
			return PhantomEvents.Drive.FIGHTS;
		}
		_tale = null;
		_failed.remove(tale.live);
		outcast.told(player, live, tale.story, tale.act, tale.called, now);
		return PhantomEvents.Drive.DONE;
	}

	/** @return следующая фраза; {@code null} — рассказал */
	private String line(PhantomOutcast outcast, Tale tale, long now)
	{
		final String name = outcast.name();
		return switch (tale.stage)
		{
			case 0 -> any(HELLO_LINES);
			case 1 -> tale.story == Story.FRIEND ? any(FRIEND_FIRST, outcast.world().friend(), name) : tale.story == Story.SNAP ? any(SNAP_FIRST, name) : PhantomSpeech.format(body(tale)[0], name);
			case 2 -> tale.story == Story.FRIEND ? any(FRIEND_SECOND, outcast.world().chief()) : tale.story != Story.SNAP ? PhantomSpeech.line(body(tale)[1]) : outcast.world().fate() == Friend.DEAD ? any(SNAP_DEAD, outcast.world().friend()) : any(SNAP_ALIVE);
			case 3 -> where(outcast, tale, now);
			case 4 -> any(BYE_LINES);
			default -> null;
		};
	}

	/** Где он прямо сейчас: у ворот — и тогда сцена начнётся, на споте или неизвестно. */
	private static String where(PhantomOutcast outcast, Tale tale, long now)
	{
		final Act act = outcast.world().act();
		if ((act == Act.BEGGAR) && outcast.invites(tale.live, tale.story == Story.FRIEND, now))
		{
			tale.called = true;
			return tale.story == Story.FRIEND ? any(FRIEND_CALL) : any(tale.attitude == Attitude.KIND ? GATE_KIND : tale.attitude == Attitude.EVIL ? GATE_EVIL : GATE_PLAIN);
		}
		final String spot = act == Act.REAPER ? null : outcast.spot();
		return spot != null ? any(SPOT_LINES, spot) : act == Act.BEGGAR ? any(NOWHERE_LINES) : null;
	}

	/** Две фразы рассказа; какая пара, решается один раз. */
	private String[] body(Tale tale)
	{
		final String[][] all = switch (tale.story)
		{
			case NEWS -> tale.attitude == Attitude.KIND ? NEWS_KIND : tale.attitude == Attitude.EVIL ? NEWS_EVIL : NEWS_PLAIN;
			case AGAIN -> tale.attitude == Attitude.KIND ? AGAIN_KIND : tale.attitude == Attitude.EVIL ? AGAIN_EVIL : AGAIN_PLAIN;
			case OMEN -> OMEN;
			case RETURN -> RETURN;
			default -> TRAIL;
		};
		if (_pick == null)
		{
			_pick = new int[]
			{
				Rnd.get(all.length)
			};
		}
		return all[Math.min(_pick[0], all.length - 1)];
	}

	private static String any(String[] lines, Object... args)
	{
		final String line = lines[Rnd.get(lines.length)];
		return args.length == 0 ? PhantomSpeech.line(line) : PhantomSpeech.format(line, args);
	}

	/** Все фразы — проверке перевода. */
	static List<String> lines()
	{
		final List<String> all = new ArrayList<>();
		for (String[] some : List.of(HELLO_LINES, FRIEND_FIRST, FRIEND_SECOND, FRIEND_CALL, SNAP_FIRST, SNAP_DEAD, SNAP_ALIVE, GATE_KIND, GATE_PLAIN, GATE_EVIL, SPOT_LINES, NOWHERE_LINES, BYE_LINES))
		{
			all.addAll(List.of(some));
		}
		for (String[][] pairs : List.of(NEWS_KIND, NEWS_PLAIN, NEWS_EVIL, AGAIN_KIND, AGAIN_PLAIN, AGAIN_EVIL, TRAIL, OMEN, RETURN))
		{
			for (String[] pair : pairs)
			{
				all.addAll(List.of(pair));
			}
		}
		return all;
	}
}
