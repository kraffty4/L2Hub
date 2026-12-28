// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.Clock;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.ConfigLoader;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ITargetTypeHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.handler.TargetHandler;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Весь круг стойки на настоящем сервере: Player, Transform, Inventory, мобы, автобой и такт пешки свои, время виртуальное.<br>
 * Аргументы: профессия, уровень, сколько минут, вещи через запятую (надеть) и вещи в сумку.
 */
public class StanceCircle
{
	private static final long STEP = 50;
	private static final long TICK = 2000;

	private final PhantomHunterManager _manager = PhantomHunterManager.getInstance();
	private Monster _mob;
	private int _kills;
	private long _next;
	private Player _player;
	private Object _hunter;
	private Method _think;
	private HuntSpot _spot;
	private NpcTemplate _kind;
	private long _began;
	private PhantomClassCardModel.Card _card;
	/** Чем он воюет вне стойки и есть ли у стойки своё оружие. */
	private String _first;
	private boolean _second;
	private String _state = "";
	private int _cast;
	private boolean _sat;
	private long _apart;
	private long _resting;
	private int _entries;
	private int _reasons;
	private int _strikes;
	private int _mobStrikes;
	private int _fights;
	private int _sits;
	private boolean _off;
	private final Set<String> _bad = new LinkedHashSet<>();

	public static void main(String[] args) throws Exception
	{
		final Logger root = Logger.getLogger("");
		root.setLevel(Level.SEVERE);
		boot();
		PhantomHuntersConfig.HUNTER_FAR_LIFE = Boolean.getBoolean("far");
		final StanceCircle circle = new StanceCircle();
		circle.enter(Integer.parseInt(args[0]), Integer.parseInt(args[1]), args[3], args[4]);
		circle.circle(Integer.parseInt(args[2]));
		// Семь Печатей без базы падают при смене периода, к охоте это не относится.
		for (Throwable e : ThreadPool.ERRORS)
		{
			if (Arrays.stream(e.getStackTrace()).noneMatch(line -> line.getClassName().contains("SevenSigns")))
			{
				e.printStackTrace();
				circle.bad("ошибка в потоке: " + e);
			}
		}
		System.exit(circle._bad.isEmpty() ? 0 : 1);
	}

	/** Настройки, данные и умения сервера. Мир пуст. */
	static void boot() throws Exception
	{
		ConfigLoader.init();
		L2HubWorldConfig.load();
		World.init();
		// Боевые ключи — как в живом мире, а не по умолчанию.
		PhantomHuntersConfig.HUNTER_COMBAT_FIXES = true;
		PhantomHuntersConfig.HUNTER_MAGE_RETREAT = true;
		PhantomHuntersConfig.HUNTER_AREA_SKILLS = true;
		PhantomHuntersConfig.HUNTER_SPOIL = true;
		PhantomHuntersConfig.HUNTER_PLAY_STYLE = true;
		// Без HunterPartyLife ведомого в пати карточка не ведёт вовсе.
		PhantomHuntersConfig.HUNTER_PARTY_LIFE = true;
		PhantomPartyConfig.PHANTOM_PARTY_MIND = true;
		PhantomPartyConfig.PHANTOM_PARTY_TARGETS = true;
		PhantomPartyConfig.PHANTOM_PARTY_RETREAT = true;
		// Уровень за проверку не вырастет: иначе ушёл бы на другое место.
		RatesConfig.RATE_XP = 0.001f;
		RatesConfig.RATE_SP = 0.001f;
		handlers.EffectMasterHandler.main(null);
		final Path classes = Path.of(StanceCircle.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		for (String part : List.of("handlers/skill/targets", "handlers/items"))
		{
			try (var files = Files.walk(classes.resolve(part)))
			{
				for (Path file : files.filter(path -> path.toString().endsWith(".class") && !path.toString().contains("$")).toList())
				{
					final Object handler = Class.forName(classes.relativize(file).toString().replace(File.separatorChar, '.').replaceAll("\\.class$", "")).getDeclaredConstructor().newInstance();
					if (handler instanceof ITargetTypeHandler target)
					{
						TargetHandler.getInstance().registerHandler(target);
					}
					else if (handler instanceof IItemHandler item)
					{
						ItemHandler.getInstance().registerHandler(item);
					}
				}
			}
		}
	}

	/** Новый персонаж этой профессии и уровня со всеми её умениями, уже в мире. Клиента у него нет, как у пешки. */
	static Player create(String name, int classId, int level, Location place)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(classId), "stand", name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		player.setLang("en");
		// Как при загрузке из базы: в пустой руке у сервера кулаки.
		player.setFistsWeaponItem(player.findFistsWeaponItem(classId));
		player.getStat().addExp(ExperienceData.getInstance().getExpForLevel(level));
		player.giveAvailableSkills(true, true, true);
		player.setXYZInvisible(place.getX(), place.getY(), place.getZ());
		player.spawnMe(place.getX(), place.getY(), place.getZ());
		player.setOfflinePlay(true);
		player.setOnlineStatus(true, true);
		player.setRunning();
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		return player;
	}

	/**
	 * Обычные мобы этих уровней: у которых здоровья столько же, сколько у большинства. Шаблон обманчив — толстым моба делает пассивное умение, и при одинаковом шаблоне настоящих HP бывает вшестеро больше.
	 */
	static List<NpcTemplate> usual(int from, int to, boolean aggressive)
	{
		final Map<NpcTemplate, Double> ratios = new LinkedHashMap<>();
		NpcData.getInstance().getTemplates(npc -> npc.isType("Monster") && (npc.getLevel() >= from) && (npc.getLevel() <= to) && (aggressive || !npc.isAggressive()) && (npc.getBaseHpMax() > 100)).stream().sorted(Comparator.comparingInt(NpcTemplate::getId))
			.forEach(npc -> ratios.put(npc, (double) (new Monster(npc).getMaxHp() / npc.getBaseHpMax())));
		final Map<Long, Integer> counts = new HashMap<>();
		ratios.values().forEach(ratio -> counts.merge(Math.round(ratio * 10), 1, Integer::sum));
		final long common = counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
		final List<NpcTemplate> kinds = ratios.keySet().stream().filter(npc -> Math.round(ratios.get(npc) * 10) == common).sorted(Comparator.comparingDouble(NpcTemplate::getBaseHpMax).thenComparingInt(NpcTemplate::getId)).toList();
		return kinds.subList((kinds.size() * 3) / 10, Math.max(((kinds.size() * 3) / 10) + 1, (kinds.size() * 7) / 10));
	}

	/** В воде сервер ни в какую стойку не пускает. */
	static boolean water(HuntSpot spot)
	{
		return ZoneManager.getInstance().getZones(spot.entry.getX(), spot.entry.getY(), spot.entry.getZ()).stream().anyMatch(WaterZone.class::isInstance);
	}

	private void enter(int classId, int level, String wear, String bag) throws Exception
	{
		_spot = HuntSpotData.getInstance().getSpots().stream().filter(spot -> (spot.min >= (level - 3)) && (spot.min <= level) && (spot.max >= level) && (spot.mobs > 8) && !water(spot)).max((a, b) -> Integer.compare(a.mobs, b.mobs)).orElseThrow();
		final List<NpcTemplate> kinds = usual(level - 2, level - 2, false);
		_kind = kinds.get(kinds.size() / 2);
		_player = create("Circle", classId, level, _spot.entry);
		for (String id : wear.split(","))
		{
			_player.getInventory().equipItem(_player.addItem(ItemProcessType.REWARD, Integer.parseInt(id), 1, null, false));
		}
		for (String item : bag.split(","))
		{
			final String[] pair = item.split(":");
			_player.addItem(ItemProcessType.REWARD, Integer.parseInt(pair[0]), Long.parseLong(pair[1]), null, false);
		}
		_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		_player.setCurrentCp(_player.getMaxCp());
		final PhantomTemplate template = new PhantomTemplate("Circle", List.of(16, 30, 43, 97, 105, 112).contains(classId) ? PhantomTemplate.Role.HEALER : PhantomTemplate.Role.TANK, false, (byte) 0, (byte) 0, (byte) 0, new int[] {classId}, _spot.entry, List.of(), "", "hunter", 1);
		final Class<?> type = Class.forName(PhantomHunterManager.class.getName() + "$Hunter");
		final Constructor<?> constructor = type.getDeclaredConstructor(PhantomTemplate.class, int.class);
		constructor.setAccessible(true);
		_hunter = constructor.newInstance(template, 0);
		set("guest", true);
		set("spot", _spot);
		set("level", level);
		set("lastTown", Clock.now);
		set("spotSince", Clock.now);
		table(_manager, "_hunters").put("circle", _hunter);
		table(PhantomManager.getInstance(), "_phantoms").put(_player.getObjectId(), template);
		_think = PhantomHunterManager.class.getDeclaredMethod("think", type, Player.class, long.class);
		_think.setAccessible(true);
		mobs();
		System.out.printf("%s %d ур., HP %d, MP %d; спот %s (%d-%d), вес %.0f; моб %s %d ур., HP %.0f%n", _player.getPlayerClass(), _player.getLevel(), (int) _player.getMaxHp(), (int) _player.getMaxMp(), _spot.name, _spot.min, _spot.max, PhantomSpotWeights.of(_spot).total(), _kind.getName(), _kind.getLevel(), _kind.getBaseHpMax());
		PhantomHunterOutfit.tune(_player);
		final Method own = PhantomClassCards.class.getDeclaredMethod("own", Player.class);
		own.setAccessible(true);
		_card = (PhantomClassCardModel.Card) own.invoke(null, _player);
	}

	@SuppressWarnings("unchecked")
	static Map<Object, Object> table(Object owner, String field) throws Exception
	{
		final Field f = owner.getClass().getDeclaredField(field);
		f.setAccessible(true);
		return (Map<Object, Object>) f.get(owner);
	}

	private Object get(String field) throws Exception
	{
		final Field f = _hunter.getClass().getDeclaredField(field);
		f.setAccessible(true);
		return f.get(_hunter);
	}

	private void set(String field, Object value) throws Exception
	{
		final Field f = _hunter.getClass().getDeclaredField(field);
		f.setAccessible(true);
		f.set(_hunter, value);
	}

	/** Моб всегда один: убитого через шесть секунд сменяет следующий, с другой стороны. */
	private void mobs()
	{
		if ((_mob != null) && !_mob.isDead())
		{
			return;
		}
		if (_mob != null)
		{
			_kills++;
			_mob = null;
			_next = Clock.now + 6000;
		}
		if (Clock.now < _next)
		{
			return;
		}
		final double angle = (_kills * Math.PI) / 3;
		_mob = new Monster(_kind);
		_mob.setCurrentHpMp(_mob.getMaxHp(), _mob.getMaxMp());
		_mob.spawnMe(_spot.entry.getX() + (int) (500 * Math.cos(angle)), _spot.entry.getY() + (int) (500 * Math.sin(angle)), _spot.entry.getZ());
	}


	private String at()
	{
		return String.format("%6.1f", (Clock.now - _began) / 1000.0);
	}

	private String hands()
	{
		final Item right = _player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		final Item left = _player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		return (right == null ? "—" : right.getName()) + " / " + (left == null ? "—" : left.getName());
	}

	private double hp()
	{
		return (_player.getCurrentHp() * 100) / _player.getMaxHp();
	}

	private double mp()
	{
		return (_player.getCurrentMp() * 100) / _player.getMaxMp();
	}

	private void bad(String what)
	{
		if (_bad.add(what))
		{
			System.out.printf("%s ПЛОХО: %s%n", at(), what);
		}
	}

	/** Один шаг сервера и всё, что за него видно со стороны. */
	private void step() throws Exception
	{
		// Ушёл в город или на другое место — из стойки выходит и щит берёт сразу.
		final boolean hunts = "HUNT".equals(String.valueOf(get("phase")));
		ThreadPool.live(STEP);
		final int form = PhantomCompat.formId(_player);
		final String hands = hands();
		final int cast = _player.isCastingNow() ? PhantomCompat.castingSkillId(_player) : 0;
		if ((cast != _cast) && (cast != 0))
		{
			final Skill own = _player.getKnownSkill(cast);
			final Skill skill = own == null ? PhantomCompat.formSkill(_player, cast) : own;
			System.out.printf("%s   каст %d %s; HP %.0f%% MP %.0f%%%n", at(), cast, skill == null ? "?" : skill.getName(), hp(), mp());
			if (cast == _card.value("stance", 0))
			{
				_entries++;
				if (_entries > (_reasons + 1))
				{
					bad("вошёл в стойку " + _entries + "-й раз, а поводов выйти было " + _reasons);
				}
			}
			else if (cast == _card.value("cancel", 0))
			{
				// Поводов у карточки три: мало HP, мало маны, кончается её баф.
				if (!hunts || (hp() < _card.value("formHp", 0)) || (mp() < _card.value("formMp", 0)) || (hp() < _card.value("restHp", 0)) || (mp() < _card.value("restMp", 0)) || _card.buffs().stream().anyMatch(buff -> (_player.getKnownSkill(buff.id()) != null) && !PhantomSupport.covered(_player, _player.getKnownSkill(buff.id()))))
				{
					_reasons++;
				}
				else if (!_off)
				{
					bad(String.format("вышел из стойки без повода: HP %.0f%%, MP %.0f%%", hp(), mp()));
				}
			}
			else if (form != 0)
			{
				// Без карточек он секунд десять, до Switch Stance, бьёт в стойке обычными: сервер это разрешает.
				if ((own != null) && !_off)
				{
					bad("в стойке не своё умение: " + own.getName());
				}
				_strikes++;
				_mobStrikes++;
			}
		}
		_cast = cast;
		if (_second && hunts && !_off && (form != 0) && hands.equals(_first))
		{
			bad("в стойке с мечом и щитом");
		}
		// Сверка идёт раз в полсекунды: ни одного удара вторым оружием вне стойки.
		_apart = (form == 0) && (cast != _card.value("stance", 0)) && !hands.equals(_first) ? _apart + STEP : 0;
		if (_apart > 700)
		{
			bad("вышел из стойки, а в руках " + hands);
		}
		if (_player.isSitting() && !_sat)
		{
			_sits++;
			// Лекарь отдыхает и в стойке: вне её ему нечем бить. Рыцарю сперва вернуть щит.
			if (_second && (form != 0))
			{
				bad("рыцарь сел в стойке");
			}
		}
		// Отдых длится минутами и ничего нового не показывает: через двадцать секунд силы полные, встаёт он сам.
		_resting = _player.isSitting() ? _resting + STEP : 0;
		if (_resting == 20000)
		{
			_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		}
		_sat = _player.isSitting();
		if (_player.isDead())
		{
			bad("погиб");
		}
		final String state = "форма " + form + ", в руках " + hands + (_sat ? ", сидит" : "");
		if (!state.equals(_state))
		{
			System.out.printf("%s %s; HP %.0f%% MP %.0f%%%n", at(), state, hp(), mp());
			_state = state;
		}
	}

	/** Живёт столько тактов, сколько нужно. */
	private void live(long time, java.util.function.BooleanSupplier until) throws Exception
	{
		for (long t = 0; (t < time) && !until.getAsBoolean() && !_player.isDead(); t += TICK)
		{
			mobs();
			final long now = Clock.now;
			if (Boolean.getBoolean("trace"))
			{
				System.out.printf("%s     . %s, автобой %s, цель %s, в бою %s, фаза %s, очередь %s, до места %.0f%n", at(), _player.getAI().getIntention(), _player.isAutoPlaying(), _player.getTarget(), _player.isInCombat(), get("phase"), _player.getAutoUseSettings().getAutoSkills(), _player.calculateDistance2D(_spot.entry));
			}
			try
			{
				_think.invoke(_manager, _hunter, _player, now);
				PhantomClassCards.settle(_player, now);
			}
			catch (InvocationTargetException e)
			{
				e.getCause().printStackTrace();
				System.exit(2);
			}
			for (long s = 0; s < TICK; s += STEP)
			{
				step();
			}
		}
	}

	private boolean stands()
	{
		return PhantomCompat.formId(_player) == _card.value("form", 0);
	}

	/** Мобов нет, а сил мало: выйти или сесть, вернуть своё оружие, а отдохнув — в стойку к следующему бою. */
	private void drained(String what, double hp, double mp, boolean rests) throws Exception
	{
		// Без маны рыцарь в стойку не входит, а копить её между мобами ему некогда.
		_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		live(120000, () -> stands() && !_player.isSitting() && ((_mob == null) || _mob.isDead()));
		if (!stands())
		{
			bad(what + ": до этого в стойке не был");
			return;
		}
		// Дольше минуты без мобов он не ждёт, уходит на другое место.
		_next = Clock.now + 40000;
		System.out.printf("%s --- %s%n", at(), what);
		_player.setCurrentHp(_player.getMaxHp() * hp);
		_player.setCurrentMp(_player.getMaxMp() * mp);
		final int sits = _sits;
		live(20000, () -> _player.isSitting() || (!stands() && !_player.isCastingNow()));
		if (_second)
		{
			live(4000, () -> hands().equals(_first));
			if (stands() || !hands().equals(_first))
			{
				bad(what + ": не вышел из стойки или не вернул меч и щит, в руках " + hands());
			}
		}
		live(20000, () -> _sits > sits);
		if (rests && (_sits == sits))
		{
			bad(what + ": не сел");
		}
		live(24000, () -> !_player.isSitting());
		if (_player.isSitting())
		{
			bad(what + ": отдохнул и не встал");
		}
		_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		live(120000, () -> stands());
		if (!stands())
		{
			bad(what + ": в стойку больше не вошёл");
		}
	}


	/** Карточки выключили посреди боя в стойке: выходит, берёт меч и щит и дерётся дальше как без них. */
	private void switchedOff() throws Exception
	{
		_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		live(120000, () -> stands() && (_mob != null) && !_mob.isDead() && _mob.isInCombat());
		if (!stands())
		{
			bad("карточки выключать не на ком: не в стойке");
			return;
		}
		System.out.printf("%s --- карточки выключили%n", at());
		PhantomHuntersConfig.HUNTER_CLASS_CARDS = false;
		_reasons++;
		_off = true;
		live(20000, () -> false);
		if (stands() || !hands().equals(_first))
		{
			bad("карточки выключены, а он в стойке или без своего оружия: " + hands());
		}
		if (!_second)
		{
			// Лекарь без карточки бьёт чем попало, это уже не про стойку.
			return;
		}
		final int kills = _kills;
		live(120000, () -> _kills > kills);
		if (_kills == kills)
		{
			bad("без карточек никого не убил");
		}
	}

	/** Бои подряд: пока стоит в стойке, бьёт только её ударами. */
	private void hunt(long time) throws Exception
	{
		final long end = Clock.now + time;
		while ((Clock.now < end) && !_player.isDead())
		{
			live(60000, () -> (_mob != null) && !_mob.isDead());
			_mobStrikes = 0;
			final Monster mob = _mob;
			final boolean form = stands();
			final int entries = _entries;
			live(120000, () -> mob.isDead());
			if (!mob.isDead())
			{
				bad("моба за две минуты не убил");
				return;
			}
			if (form && stands() && (entries == _entries))
			{
				_fights++;
				if (_mobStrikes == 0)
				{
					bad("весь бой в стойке и ни одного её удара");
				}
			}
			live(TICK, () -> false);
		}
	}

	private void circle(int minutes) throws Exception
	{
		_began = Clock.now;
		_first = hands();
		_second = !_card.list("second").isEmpty();
		hunt((minutes * 60000L) / 2);
		if (_strikes < 10)
		{
			bad("ударов в стойке всего " + _strikes);
		}
		if (_fights < 2)
		{
			bad("целых боёв в стойке всего " + _fights);
		}
		// Паладин с маной вылечит себя сам, а рыцарь без маны воюет дальше мечом и щитом.
		drained("мало HP", 0.35, 0.8, false);
		drained("мало маны", 0.95, 0.12, !_second);
		drained("мало всего", 0.35, 0.03, true);
		hunt((minutes * 60000L) / 2);
		switchedOff();
		System.out.printf("итог: входов %d, поводов выйти %d, ударов в стойке %d, боёв в стойке %d, садился %d, мобов %d, минут %d%n", _entries, _reasons, _strikes, _fights, _sits, _kills, (Clock.now - _began) / 60000);
	}
}
