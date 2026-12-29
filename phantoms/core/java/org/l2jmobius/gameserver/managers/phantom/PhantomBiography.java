// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.GrandBoss;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomBiographyModel.Ask;
import org.l2jmobius.gameserver.managers.phantom.PhantomBiographyModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomBiographyModel.Life;
import org.l2jmobius.gameserver.managers.phantom.PhantomBiographyModel.Line;
import org.l2jmobius.gameserver.managers.phantom.PhantomBiographyModel.Row;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/**
 * L2Hub: биография охотника (docs/PHANTOMS.md, раздел 4.243, ключ {@code HunterBiography}). Короткая история из того, что с ним было на самом деле: {@code .bio <ник>}
 * и имя в разделе «Пешки» доски Alt+B, ответ на «расскажи о себе» и «как мы познакомились?», выжимка мозгам.<br>
 * Лежит в переменной персонажа {@value #VARIABLE} и пишется вместе с ним, своих запросов к базе нет. Осады, эпики, геройство и рекорды при включённом {@code HunterLegends}
 * не повторяет, а читает из летописи; рождение — дата создания персонажа.
 */
public final class PhantomBiography implements IVoicedCommandHandler
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBiography.class.getName());

	static final String VARIABLE = "L2HubBiography";
	/** Когда ключ последний раз был выключен, мс: истории, начатые раньше, с пробелом. 0 — ни разу. */
	static final String GAP = "L2HubBiographyGap";
	/** Участники рейда — не дальше стольких от босса. */
	private static final int RAID_RANGE = 3000;
	private static final String COMMAND = "bio";
	/** Проход раз в 10 с, каждый охотник — раз в минуту. */
	private static final int SLICES = 6;
	private static final int PAGE_ROWS = 16;
	private static final int BORN_LEVEL = 5;
	private static final int TOLD = 3;
	/** Выжимка мозгам, знаков. */
	static final int DIGEST = 300;
	/** Первый большой дроп дороже обычного «ценного» во столько раз. */
	private static final int BIG_DROP = 3;

	private static final String[] OPEN_LINES = { "да запросто) ", "ну слушай. " };
	private static final String[] CALM_LINES = { "да чё рассказывать. ", "ну если коротко: " };
	private static final String[] HOT_LINES = { "коротко, я занят делом: ", "ладно, один раз: " };

	private final Object[] _locks = new Object[64];
	private int _slice;
	private boolean _started;
	private boolean _off;

	private PhantomBiography()
	{
		for (int i = 0; i < _locks.length; i++)
		{
			_locks[i] = new Object();
		}
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_BIOGRAPHY;
	}

	// ---------- Кого не выдавать ----------

	/** Секретный персонаж (Танатос, пока растёт и потом, и новичок): ни своей истории, ни места в чужих. */
	static boolean hidden(String name)
	{
		return PhantomManager.isSecret(name) || PhantomOutcast.named(name, null) || PhantomTrial.novice(name);
	}

	static boolean hiddenText(String text)
	{
		final PhantomTemplate reaper = PhantomData.getInstance().getReaper();
		return !text.isEmpty() && (PhantomOutcast.named(null, text) || ((reaper != null) && text.contains(reaper.getName())));
	}

	private static boolean has(Player hunter)
	{
		return enabled() && (hunter != null) && PhantomRelations.isHunter(hunter) && !PhantomManager.getInstance().isSecret(hunter) && !hidden(hunter.getName());
	}

	// ---------- Запись ----------

	/** Из общего тика охотников: сам осмотр — вне тика. */
	void control(List<Player> residents)
	{
		if (enabled() == _off)
		{
			_off = !enabled();
			// Историю никогда не вели — и пробела нет.
			if (GlobalVariablesManager.getInstance().getLong(GAP, -1) >= 0)
			{
				gap(System.currentTimeMillis());
			}
		}
		if (!enabled())
		{
			return;
		}
		if (GlobalVariablesManager.getInstance().getLong(GAP, -1) < 0)
		{
			gap(0);
		}
		if (!_started)
		{
			_started = true;
			if (VoicedCommandHandler.getInstance().getHandler(COMMAND) == null)
			{
				VoicedCommandHandler.getInstance().registerHandler(this);
			}
			PhantomCompat.addItemAddListener(this, this::onItemAdd);
			PhantomCompat.addAttackableKillListener(this, this::onKill);
		}
		final int slice = _slice = (_slice + 1) % SLICES;
		final List<Player> due = residents.stream().filter(hunter -> (hunter.getObjectId() % SLICES) == slice).toList();
		ThreadPool.execute(() -> due.forEach(this::review));
	}

	private static void gap(long at)
	{
		GlobalVariablesManager.getInstance().set(GAP, at);
		ThreadPool.execute(() -> PhantomGlobals.save(GAP));
	}

	private void review(Player hunter)
	{
		try
		{
			if (!has(hunter) || !hunter.isOnline())
			{
				return;
			}
			final Clan clan = hunter.getClan();
			final long now = System.currentTimeMillis();
			apply(hunter, life -> PhantomBiographyModel.observe(life, now, PhantomWorldTime.today(), hunter.getBaseClass(), className(hunter), clan == null ? 0 : clan.getId(), clan == null ? "" : clan.getName(), hunter.isClanLeader()));
			if (hunter.isInParty())
			{
				for (Player member : hunter.getParty().getMembers())
				{
					if ((member != hunter) && PhantomCompanionManager.living(member))
					{
						met(hunter, member, PhantomBiographyModel.PARTY, PhantomRelations.getInstance().since(hunter, member));
					}
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + hunter.getName() + ": " + e, e);
		}
	}

	/** На сабклассе профессия основного класса не меняется, и названия для неё не нужно. */
	private static String className(Player hunter)
	{
		return hunter.isSubClassActive() ? "" : PhantomUi.storedClassName(hunter);
	}

	private static Life life(Player hunter)
	{
		return PhantomBiographyModel.decode(hunter.getVariables().getString(VARIABLE, ""));
	}

	/** Меняет только переменную: в базу она уйдёт с обычным сохранением персонажа. */
	private void change(Player hunter, UnaryOperator<Life> what)
	{
		// Начало истории ищет имена в базе: событие могло прийти из общего тика.
		if (hunter.getVariables().getString(VARIABLE, "").isEmpty())
		{
			ThreadPool.execute(() -> apply(hunter, what));
		}
		else
		{
			apply(hunter, what);
		}
	}

	private void apply(Player hunter, UnaryOperator<Life> what)
	{
		synchronized (_locks[Math.floorMod(hunter.getObjectId(), _locks.length)])
		{
			final Life before = life(hunter);
			final Life after = what.apply(before == null ? begin(hunter) : before);
			if (after != before)
			{
				hunter.getVariables().set(VARIABLE, PhantomBiographyModel.encode(after));
			}
		}
	}

	/** Первая страница. У старого охотника — то, что о нём ещё помнят мечты и отношения; остального прошлого не выдумываем. */
	private static Life begin(Player hunter)
	{
		final List<Row> past = new ArrayList<>(PhantomDreams.getInstance().past(hunter));
		// Два героя одного человека помнят общее: чужое прошлое выдало бы второго.
		if (!PhantomPersons.paired(hunter.getName()))
		{
			for (PhantomRelations.Past one : PhantomRelations.getInstance().past(hunter))
			{
				final String name = CharInfoTable.getInstance().getNameById(one.who());
				final Kind kind = one.kind() == PhantomRelations.Kind.KILLED ? Kind.KILLED : one.kind() == PhantomRelations.Kind.MEETING_KEPT ? Kind.MEETING : helps(one.kind()) ? Kind.HELP : null;
				final boolean live = (name != null) && (PhantomData.getInstance().getTemplate(name) == null);
				if ((kind != null) && (name != null) && !hidden(name) && (live || (kind == Kind.KILLED)))
				{
					past.add(new Row(kind, one.at(), 0, one.who(), name, live, 0, ""));
				}
			}
		}
		final long now = System.currentTimeMillis();
		// Дата создания — только день, поэтому и по уровню: взрослым появившийся своё «первое» мог прожить без нас.
		final boolean born = (birth(hunter) > 0) && date(birth(hunter)).equals(date(now)) && (hunter.getLevel() <= BORN_LEVEL);
		final Clan clan = hunter.getClan();
		Life life = new Life(now, born && past.isEmpty() && (clan == null), java.util.Set.of(), clan == null ? 0 : clan.getId(), clan == null ? "" : clan.getName(), hunter.getBaseClass(), List.of());
		past.sort(Comparator.comparingLong(Row::at));
		for (Row row : past)
		{
			// Раньше рождения и позже сегодняшнего дня ничего быть не могло.
			final long at = row.at() == 0 ? 0 : Math.min(now, Math.max(birth(hunter), row.at()));
			life = PhantomBiographyModel.add(life, new Row(row.kind(), at, row.day(), row.who(), row.name(), row.live(), row.arg(), row.text()));
		}
		return life;
	}

	private static boolean helps(PhantomRelations.Kind kind)
	{
		return (kind == PhantomRelations.Kind.SAVED) || (kind == PhantomRelations.Kind.REVIVED) || (kind == PhantomRelations.Kind.DEFENDED);
	}

	private static long birth(Player hunter)
	{
		return hunter.getCreateDate() == null ? 0 : hunter.getCreateDate().getTimeInMillis();
	}

	private static LocalDate date(long at)
	{
		return java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
	}

	/** @param other с кем или {@code null} */
	private void note(Player hunter, Kind kind, Player other, long arg, String text)
	{
		if (!has(hunter) || ((other != null) && (PhantomManager.getInstance().isSecret(other) || hidden(other.getName()))) || hiddenText(text))
		{
			return;
		}
		final Row row = new Row(kind, System.currentTimeMillis(), PhantomWorldTime.today(), other == null ? 0 : other.getObjectId(), other == null ? "" : other.getName(), (other != null) && PhantomCompanionManager.living(other), arg, text);
		change(hunter, life -> PhantomBiographyModel.add(life, row));
	}

	/** @param since с какого времени они знакомы по отношениям, мс; 0 — раньше не встречались */
	private void met(Player hunter, Player player, int how, long since)
	{
		if (!has(hunter) || !PhantomCompanionManager.living(player) || PhantomManager.getInstance().isSecret(player) || hidden(player.getName()))
		{
			return;
		}
		// У двух героев одного человека отношения общие: их дата выдала бы, что игрок знаком с первым. Своей записи у этого нет — значит, известен только сегодняшний день.
		final boolean paired = PhantomPersons.paired(hunter.getName());
		final Row row = (since > 0) && !paired ? new Row(Kind.MET, since, 0, player.getObjectId(), player.getName(), true, PhantomBiographyModel.EARLIER, "")
			: new Row(Kind.MET, System.currentTimeMillis(), PhantomWorldTime.today(), player.getObjectId(), player.getName(), true, paired ? PhantomBiographyModel.EARLIER : how, "");
		change(hunter, life -> PhantomBiographyModel.add(life, row));
	}

	// ---------- События ----------

	/**
	 * Поступок засчитан ({@link PhantomRelations#record}).
	 * @param since с какого времени знакомы до него; 0 — с него всё и началось
	 */
	void deed(Player hunter, Player player, PhantomRelations.Kind kind, long since, boolean wasFriend, boolean wasEnemy)
	{
		if (!has(hunter))
		{
			return;
		}
		final boolean living = PhantomCompanionManager.living(player);
		final boolean fight = (kind == PhantomRelations.Kind.KILLED) || (kind == PhantomRelations.Kind.ATTACKED);
		final boolean aid = helps(kind) || (kind == PhantomRelations.Kind.HEALED) || (kind == PhantomRelations.Kind.BUFFED);
		if (living)
		{
			met(hunter, player, fight ? PhantomBiographyModel.FIGHT : aid ? PhantomBiographyModel.AID : kind == PhantomRelations.Kind.HUNTED ? PhantomBiographyModel.PARTY : PhantomBiographyModel.TALK, since);
		}
		if (living && helps(kind))
		{
			note(hunter, Kind.HELP, player, 0, "");
		}
		else if (living && (kind == PhantomRelations.Kind.MEETING_KEPT))
		{
			note(hunter, Kind.MEETING, player, 0, "");
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (!wasFriend && relations.isFriend(hunter, player))
		{
			note(hunter, Kind.FRIEND, player, 0, "");
		}
		if (!wasEnemy && relations.isEnemy(hunter, player))
		{
			note(hunter, Kind.QUARREL, player, 0, "");
		}
	}

	/** Случилось, но не записано: «первым» следующее такое уже не назвать. */
	private void miss(Player hunter, Kind kind)
	{
		if (has(hunter))
		{
			change(hunter, life -> life.miss(kind));
		}
	}

	/** Охотника убил персонаж ({@link PhantomHunterManager}): кто угодно и за что угодно, кроме арены. */
	void slain(Player hunter, Player killer)
	{
		if (hunter.isInOlympiadMode())
		{
			return;
		}
		// Секретного не называем, но и первой смертью следующую уже не считаем.
		if (PhantomManager.getInstance().isSecret(killer) || hidden(killer.getName()))
		{
			miss(hunter, Kind.KILLED);
			return;
		}
		note(hunter, Kind.KILLED, killer, 0, "");
	}

	void peace(Player hunter, Player player)
	{
		note(hunter, Kind.PEACE, player, 0, "");
	}

	/** @param kind {@link Kind#DREAM}, {@link Kind#DREAM_LOST} или {@link Kind#DREAM_FAIL} */
	void dream(Player hunter, Kind kind, String title, boolean hero)
	{
		// О геройстве расскажет летопись.
		if (hero && (kind == Kind.DREAM) && PhantomLegends.enabled())
		{
			return;
		}
		note(hunter, kind, null, 0, title);
	}

	/** Рейд охотников убил босса: его пати могли и не быть в одном канале. */
	void raid(Collection<Integer> hunters, Collection<Integer> players, String boss, boolean epic)
	{
		if (enabled())
		{
			final List<Player> team = new ArrayList<>();
			hunters.forEach(id -> team.add(World.getPlayer(id)));
			players.forEach(id -> team.add(World.getPlayer(id)));
			team.removeIf(java.util.Objects::isNull);
			boss(team, boss, epic);
		}
	}

	/** Убит любой моб. Рейд-босс с живым в обычной пати — тоже рейд, хоть его никто и не собирал. */
	private void onKill(Player killer, Attackable mob)
	{
		if (!enabled() || (killer == null) || (mob == null) || !mob.isRaid() || mob.isRaidMinion())
		{
			return;
		}
		final List<Player> team = new ArrayList<>(!killer.isInParty() ? List.of(killer) : killer.getParty().isInCommandChannel() ? killer.getParty().getCommandChannel().getMembers() : killer.getParty().getMembers());
		team.removeIf(player -> player.calculateDistance2D(mob) > RAID_RANGE);
		boss(team, mob.getName(), mob instanceof GrandBoss);
	}

	/** Эпика при включённых легендах запишет летопись. */
	private void boss(List<Player> team, String boss, boolean epic)
	{
		for (Player hunter : team)
		{
			if (!has(hunter))
			{
				continue;
			}
			if (!epic)
			{
				note(hunter, Kind.RAID, null, 0, boss);
			}
			else
			{
				// Эпик — тоже рейд-босс: обычный после него уже не первый.
				miss(hunter, Kind.RAID);
				if (!PhantomLegends.enabled())
				{
					note(hunter, Kind.EPIC, null, 0, boss);
				}
			}
			for (Player player : team)
			{
				if ((player != hunter) && PhantomCompanionManager.living(player) && (player.calculateDistance2D(hunter) <= RAID_RANGE))
				{
					note(hunter, Kind.RAID_WITH, player, 0, boss);
				}
			}
		}
	}

	/** Осада кончилась, а летопись легенд не ведёт. */
	void siege(Collection<PhantomLegendModel.Folk> folk, String castle, boolean held)
	{
		for (PhantomLegendModel.Folk one : folk)
		{
			final Player hunter = World.getPlayer(one.id());
			if (hunter != null)
			{
				note(hunter, Kind.SIEGE, null, (one.role() == PhantomLegendModel.Role.WINNER ? PhantomBiographyModel.WON : 0) + (held ? PhantomBiographyModel.HELD : 0), castle);
			}
		}
	}

	/** Событие не говорит, откуда вещь: дроп — это вне города и в бою, обмен и подарок в бою не делают. В одиночку, в пати с живым или в рейде — всё равно. */
	private void onItemAdd(Player player, Item item)
	{
		if (!enabled() || (item == null) || (item.getId() == Inventory.ADENA_ID) || item.isQuestItem() || player.isInsideZone(ZoneId.PEACE) || player.isOnEvent() || (item.getTemplate().getReferencePrice() < (BIG_DROP * PhantomMoments.valuable(player.getLevel()))) || !has(player))
		{
			return;
		}
		if (player.isInCombat())
		{
			note(player, Kind.DROP, null, item.getId(), item.getName());
		}
		else
		{
			// Подобрал после боя или получил от кого-то — не узнать.
			miss(player, Kind.DROP);
		}
	}

	// ---------- Чтение ----------

	/** Вся история по порядку: своя запись, летопись и рождение. Секретных в ней нет, даже если попали раньше. */
	static List<Row> story(Player hunter)
	{
		final Life life = has(hunter) ? life(hunter) : null;
		final List<Row> rows = new ArrayList<>();
		if (!has(hunter))
		{
			return rows;
		}
		if (birth(hunter) > 0)
		{
			rows.add(new Row(Kind.BIRTH, birth(hunter), 0, 0, "", false, 0, ""));
		}
		if (life != null)
		{
			rows.addAll(life.rows());
		}
		if (PhantomLegends.enabled())
		{
			for (PhantomLegendModel.Legend legend : PhantomLegends.getInstance().of(hunter.getObjectId(), PhantomLegends.LEGENDS_MAX))
			{
				final Row row = PhantomBiographyModel.legend(legend, hunter.getObjectId());
				if (row != null)
				{
					rows.add(row);
				}
			}
		}
		rows.removeIf(row -> (!row.name().isEmpty() && hidden(row.name())) || hiddenText(row.text()));
		return PhantomBiographyModel.ordered(rows);
	}

	/** С рождения и без пробелов. */
	private static boolean full(Life life)
	{
		return (life != null) && life.full() && (life.since() > GlobalVariablesManager.getInstance().getLong(GAP, 0));
	}

	private static boolean first(Life life, Kind kind)
	{
		return full(life) && life.first(kind);
	}

	/**
	 * Слышит ли это только собеседник: иначе личного ни вслух, ни мозгам. Шёпот — да, пати — пока в ней нет другого живого; клан, крик, вслух и события — нет.
	 */
	static boolean quiet(Player hunter, Player player, String channel)
	{
		return "whisper".equals(channel) || ("party".equals(channel) && hunter.isInParty() && hunter.getParty().getMembers().stream().allMatch(member -> (member == hunter) || (member == player) || !PhantomCompanionManager.living(member)));
	}

	private static String say(Line line)
	{
		return PhantomSpeech.format(line.text(), line.args());
	}

	private static String describe(Row row, boolean first, int listener)
	{
		final Line line = PhantomBiographyModel.line(row, first, listener);
		if (row.kind() == Kind.PROFESSION)
		{
			return PhantomSpeech.format(line.text(), PhantomClassNames.display(row.arg(), row.text()));
		}
		return say(line);
	}

	private static String dated(long at)
	{
		return at == 0 ? PhantomSpeech.line("когда-то") : PhantomHeraldModel.dated(at, java.time.ZoneId.systemDefault());
	}

	private static String told(Player hunter, List<Row> rows, int listener)
	{
		final Life life = life(hunter);
		final StringBuilder sb = new StringBuilder();
		for (Row row : rows)
		{
			sb.append(sb.length() > 0 ? "; " : "").append(dated(row.at())).append(" — ").append(describe(row, first(life, row.kind()), listener));
		}
		return sb.toString();
	}

	private static boolean close(Player hunter, Player player)
	{
		return PhantomRelations.getInstance().isFriend(hunter, player) && !PhantomRelations.getInstance().isEnemy(hunter, player);
	}

	/**
	 * «Расскажи о себе», «кто ты?», «как мы познакомились?».
	 * @param aloud слышат и другие: личного не говорит
	 * @return рассказ или {@code null} — спросили не о том
	 */
	String answer(Player player, Player hunter, PhantomTemplate template, String text, boolean aloud)
	{
		final Ask ask = has(hunter) && PhantomCompanionManager.living(player) ? PhantomBiographyModel.ask(PhantomOrders.withoutNames(PhantomOrders.normalize(text))) : Ask.NONE;
		if (ask == Ask.NONE)
		{
			return null;
		}
		if (PhantomRelations.getInstance().isEnemy(hunter, player))
		{
			return PhantomSpeech.line("тебе-то что? не твоё дело");
		}
		final int me = player.getObjectId();
		final List<Row> story = story(hunter);
		if (ask == Ask.MET)
		{
			final Row met = story.stream().filter(row -> (row.kind() == Kind.MET) && (row.who() == me)).findFirst().orElse(null);
			// Этим самым вопросом и познакомились.
			final Row before = (met == null) || ((System.currentTimeMillis() - met.at()) < 600000) ? null : met;
			final List<Row> ours = PhantomBiographyModel.pick(story.stream().filter(row -> (row.who() == me) && (row.kind() != Kind.MET)).toList(), false, me, TOLD - 1);
			return say(PhantomBiographyModel.met(ours.isEmpty() || (before != null) ? before : met, first(life(hunter), Kind.MET) && !PhantomPersons.paired(hunter.getName()), met == null ? "" : dated(met.at()))) + (ours.isEmpty() ? "" : ". " + PhantomSpeech.line("а потом") + ": " + told(hunter, ours, me));
		}
		final List<Row> picked = PhantomBiographyModel.pick(story, close(hunter, player) && !aloud, me, TOLD);
		final String rows = picked.isEmpty() ? PhantomSpeech.line("пока и вспомнить нечего") : told(hunter, picked, me);
		if (ask == Ask.WHO)
		{
			return PhantomSpeech.format("я %s, %s, %s ур.", hunter.getName(), PhantomUi.className(hunter), hunter.getLevel()) + " " + rows;
		}
		final String[] open = template.getTemper() >= 1.2 ? HOT_LINES : template.getSocial() >= 1 ? OPEN_LINES : CALM_LINES;
		return PhantomSpeech.line(open[Math.floorMod(hunter.getObjectId(), open.length)]) + rows;
	}

	/** С живым заговорили. */
	void talked(Player hunter, Player player)
	{
		if (has(hunter) && PhantomCompanionManager.living(player))
		{
			met(hunter, player, PhantomBiographyModel.TALK, PhantomRelations.getInstance().since(hunter, player));
		}
	}

	/** Мозгам: что пешка могла бы рассказать этому собеседнику, не длиннее {@value #DIGEST} знаков. */
	void json(StringBuilder sb, Player hunter, Player player, String channel)
	{
		if (!has(hunter) || PhantomRelations.getInstance().isEnemy(hunter, player))
		{
			return;
		}
		final List<Row> rows = new ArrayList<>(PhantomBiographyModel.pick(story(hunter), close(hunter, player) && quiet(hunter, player, channel), player.getObjectId(), TOLD));
		String text = told(hunter, rows, player.getObjectId());
		while ((text.length() > DIGEST) && !rows.isEmpty())
		{
			rows.remove(0);
			text = told(hunter, rows, player.getObjectId());
		}
		if (!text.isEmpty())
		{
			FakePlayerBrain.field(sb, "bio", text).append(',');
		}
	}

	// ---------- Страница ----------

	/** Имя в списке доски: ссылка на историю. */
	static String link(Player hunter)
	{
		return has(hunter) ? "<a action=\"bypass voice ." + COMMAND + " " + hunter.getName() + "\">" + hunter.getName() + "</a>" : hunter.getName();
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if ((player == null) || !player.isOnline() || !PhantomNear.getInstance().isLive(player))
		{
			return false;
		}
		if (!enabled())
		{
			player.sendMessage(tr("Истории пешек выключены."));
			return true;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate((params == null ? "" : params.strip()).split("\\s+")[0]);
		final Player hunter = template == null ? null : PhantomManager.getInstance().getPhantom(template);
		// О секретном — те же слова, что о несуществующем.
		if (!has(hunter))
		{
			player.sendMessage(tr("Такой пешки сейчас нет в игре."));
			return true;
		}
		player.sendPacket(new NpcHtmlMessage(page(player, hunter)));
		return true;
	}

	static String page(Player player, Player hunter)
	{
		final int me = player.getObjectId();
		final boolean close = close(hunter, player);
		final Life life = life(hunter);
		final List<Row> story = story(hunter);
		final List<Row> open = story.stream().filter(row -> PhantomBiographyModel.open(row, close, me)).toList();
		// Длинная история: важное остаётся, порядок по времени.
		final List<Row> shown = open.size() <= PAGE_ROWS ? open : open.stream().filter(open.stream().sorted(Comparator.comparingInt((Row row) -> -row.weight()).thenComparing(Comparator.comparingLong(Row::at).reversed())).limit(PAGE_ROWS).toList()::contains).toList();
		final StringBuilder html = new StringBuilder(4096);
		html.append("<html><body><center><font color=\"LEVEL\">").append(tr("История")).append(": ").append(hunter.getName()).append("</font><br1>").append(PhantomUi.className(hunter)).append(", ").append(hunter.getLevel()).append(tr(" ур."));
		if (hunter.getClan() != null)
		{
			html.append(", ").append(PhantomHeraldModel.clean(hunter.getClan().getName()));
		}
		html.append("</center><br><table width=270>");
		for (Row row : shown)
		{
			html.append("<tr><td width=80 valign=top><font color=\"B09878\">").append(dated(row.at()));
			if (row.day() > 0)
			{
				html.append("<br1>").append(tr("день ")).append(row.day());
			}
			html.append("</font></td><td width=190>").append(PhantomHeraldModel.clean(describe(row, first(life, row.kind()), me))).append("</td></tr>");
		}
		html.append("</table><br>");
		if (!full(life))
		{
			html.append("<font color=\"808080\">").append(tr("Раньше историю не вели: что было до неё, известно не всё.")).append("</font><br>");
		}
		if (open.size() < story.size())
		{
			html.append("<font color=\"808080\">").append(tr("Личное расскажет только другу.")).append("</font><br>");
		}
		if (PhantomCompat.heraldPage())
		{
			html.append("<a action=\"bypass ").append(PhantomHerald.command()).append(" who ").append(hunter.getObjectId()).append("\">").append(tr("Что писала газета")).append("</a>");
		}
		return html.append("</body></html>").toString();
	}

	@Override
	public String[] getCommandList()
	{
		return new String[]
		{
			COMMAND
		};
	}

	/** Для самопроверки: что записано. */
	static List<Kind> kinds(Player hunter, Player with)
	{
		return story(hunter).stream().filter(row -> row.who() == with.getObjectId()).map(Row::kind).toList();
	}

	public static PhantomBiography getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomBiography INSTANCE = new PhantomBiography();
	}
}