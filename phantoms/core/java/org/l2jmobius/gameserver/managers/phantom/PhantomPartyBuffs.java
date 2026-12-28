// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Aim;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Buff;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Do;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Member;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Reach;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Scene;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomBuffPlan.When;
import org.l2jmobius.gameserver.managers.world.X10World;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: бафы всех классов (docs/PHANTOMS.md) — песни, танцы, чанты, Pa'agrio и одиночные бафы сверх таблицы {@link PhantomSupport}. Каталог — {@code data/L2HubPartyBuffs.xml}: в нём только то,
 * чего нет в самом умении (кому полезно, приоритет, когда нужно, как просят). Файла нет — саппорты хроники бафают как раньше. Что кастовать, решает {@link PhantomBuffPlan}.
 */
final class PhantomPartyBuffs
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPartyBuffs.class.getName());
	private static final String FILE = "data/L2HubPartyBuffs.xml";

	/** @param ask как просят словами: начала слов через пробел, варианты списком */
	record Entry(int id, String name, Aim aim, When when, boolean guard, Set<String> closes, List<String> ask)
	{
	}

	/** Дальше этого товарищ не в счёт: в городе, на другом споте. */
	private static final int GATHER_RANGE = 2500;
	private static final int FIGHT_RANGE = 1500;
	/** Своё обновляется за столько секунд до конца, но не раньше чем за восьмую часть срока. */
	private static final int LEAD_LONG = 60;
	private static final int LEAD_SONG = 15;
	/** В обычном бою между песнями бард ещё и бьёт. */
	private static final long FIGHT_GAP = 5000;
	/** Отставших ждёт столько, потом минуту бафает тех, кто рядом. */
	private static final long WAIT_TIME = 12000;
	private static final long NO_WAIT_TIME = 60000;
	private static final long SETTLE = 8000;
	private static final long GIVE_UP = 600000;
	private static final long BOSS_CHECK = 3000;
	/** Каст товарища того же типа ещё идёт: второй такой же не нужен. */
	private static final long CAST_TIME = 5000;
	/** Рядом соклановец вне пати, которому этот каст испортил бы бафы: проверить снова через столько. */
	private static final long HOLD_TIME = 30000;
	/** В бою каст сбивают удары: пауза растёт, но не дольше этого, и десяти минут ожидания нет. */
	private static final long FIGHT_SETTLE = 30000;
	/** Просьба «песню на скорость» держится столько. */
	private static final long WISH_TIME = 600000;
	private static final int SPIRIT_ORE = 3031;
	private static final long ORE_STOCK = 120;
	private static final long ORE_LOW = 40;

	/** Что бафер помнит между тиками. */
	private static final class Mood
	{
		volatile long nextAt;
		volatile long refreshUntil;
		final Set<Integer> refreshed = ConcurrentHashMap.newKeySet();
		final Map<Integer, long[]> attempts = new ConcurrentHashMap<>(); // умение → {кастов подряд без толку, не раньше чем}
		long waitSince;
		long waitedAt;
		long noWaitUntil;
		boolean fought;
		/** Что кастует сейчас: второй бафер пати возьмёт другое. */
		volatile String castType = "";
		volatile long castUntil;
		final Map<Integer, Long> held = new ConcurrentHashMap<>();
		volatile long bossAt;
		volatile boolean boss;
		volatile boolean silent;
		volatile Aim only = Aim.ALL;
		/** Забежал обкастовать ({@link PhantomSecondWindow}): кончающимся считает то, чему осталось столько секунд; 0 — как обычно. */
		volatile int early;
		final Map<Integer, Long> wishes = new ConcurrentHashMap<>();
		/** В какой пати просили: в новой просьбы прежних товарищей не действуют. */
		volatile Object party;
	}

	private static final Map<Integer, Mood> MOODS = new ConcurrentHashMap<>();
	private static volatile Map<Integer, Entry> _entries;
	/** Тип эффекта → типы сильных бафов, которые его закрывают. */
	private static volatile Map<String, Set<AbnormalType>> _closers = Map.of();
	/** Сильные бафы каталога: их немного, а спрашивают о каждом простом. */
	private static volatile List<Entry> _strong = List.of();

	private PhantomPartyBuffs()
	{
	}

	// ---------- Каталог ----------

	static Map<Integer, Entry> entries()
	{
		Map<Integer, Entry> entries = _entries;
		if (entries == null)
		{
			synchronized (PhantomPartyBuffs.class)
			{
				entries = _entries;
				if (entries == null)
				{
					entries = load(new File(ServerConfig.DATAPACK_ROOT, FILE));
					final Map<String, Set<AbnormalType>> closers = new HashMap<>();
					for (Entry entry : entries.values())
					{
						final Skill skill = entry.closes().isEmpty() ? null : SkillData.getInstance().getSkill(entry.id(), 1);
						if (skill != null)
						{
							entry.closes().forEach(type -> closers.computeIfAbsent(type, t -> new HashSet<>()).add(skill.getAbnormalType()));
						}
					}
					_closers = closers;
					_strong = entries.values().stream().filter(entry -> !entry.closes().isEmpty()).toList();
					_entries = entries;
				}
			}
		}
		return entries;
	}

	static Map<Integer, Entry> load(File file)
	{
		final Map<Integer, Entry> entries = new LinkedHashMap<>();
		if (!file.isFile())
		{
			return entries;
		}
		try
		{
			final NodeList nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("buff");
			for (int i = 0; i < nodes.getLength(); i++)
			{
				final Element element = (Element) nodes.item(i);
				final int id = Integer.parseInt(element.getAttribute("id"));
				final String when = element.getAttribute("when");
				entries.put(id, new Entry(id, element.getAttribute("name"), Aim.valueOf(element.getAttribute("for").toUpperCase()), when.isEmpty() ? When.ALWAYS : When.valueOf(when.toUpperCase()), "true".equals(element.getAttribute("guard")), Set.copyOf(split(element.getAttribute("closes"), ",")), split(element.getAttribute("ask"), "\\|")));
			}
			LOGGER.info(PhantomPartyBuffs.class.getSimpleName() + ": " + entries.size() + " buffs, songs and chants.");
		}
		catch (Exception e)
		{
			LOGGER.warning(PhantomPartyBuffs.class.getSimpleName() + ": could not read " + FILE + ": " + e.getMessage());
			entries.clear();
		}
		return entries;
	}

	private static List<String> split(String text, String by)
	{
		final List<String> result = new ArrayList<>();
		for (String part : text.split(by))
		{
			if (!part.isBlank())
			{
				result.add(part.strip());
			}
		}
		return List.copyOf(result);
	}

	static boolean loaded()
	{
		return !entries().isEmpty();
	}

	/** До кого достаёт групповой баф, по цели самого умения; {@code null} — одиночный. */
	static Reach reach(Skill skill)
	{
		return skill.getAffectRange() <= 0 ? null : switch (skill.getTargetType().name())
		{
			case "PARTY" -> Reach.PARTY;
			case "PARTY_CLAN" -> Reach.PARTY_CLAN;
			case "CLAN" -> Reach.CLAN;
			default -> null;
		};
	}

	/** Знает хоть одну песню, танец или чант. */
	static boolean knows(Player buffer)
	{
		for (Entry entry : entries().values())
		{
			final Skill skill = buffer.getKnownSkill(entry.id());
			if ((skill != null) && (reach(skill) != null))
			{
				return true;
			}
		}
		return false;
	}

	/** Одиночные бафы сверх старой таблицы: у охотников-баферов — всегда, у лекарей и напарников — по ключу. */
	static boolean full(Player buffer)
	{
		if (!loaded())
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(buffer.getName());
		return PhantomHuntersConfig.HUNTER_SUPPORT_FULL_BUFFS || ((template != null) && template.isHunter() && (template.getRole() == PhantomTemplate.Role.BUFFER));
	}

	/** Сколько держать руды: пророчества, War Chant и чанты на босса едят её. */
	static long oreNeed(Player buffer)
	{
		if (!full(buffer) && !knows(buffer))
		{
			return 0;
		}
		for (Entry entry : entries().values())
		{
			final Skill skill = buffer.getKnownSkill(entry.id());
			if ((skill != null) && (skill.getItemConsumeId() == SPIRIT_ORE))
			{
				return ORE_STOCK;
			}
		}
		return 0;
	}

	/** Сколько руды съест самый дорогой из обычных бафов: столько и нужно под рукой, когда её покупают на каждый каст ({@link PhantomSecondWindow}). */
	static long orePerCast(Player buffer)
	{
		long most = 0;
		for (Entry entry : entries().values())
		{
			final Skill skill = entry.when() == When.ALWAYS ? buffer.getKnownSkill(entry.id()) : null;
			if ((skill != null) && (skill.getItemConsumeId() == SPIRIT_ORE))
			{
				most = Math.max(most, skill.getItemConsumeCount());
			}
		}
		return most;
	}

	// ---------- Одиночные бафы ----------

	/**
	 * @param table старая таблица: воину или магу
	 * @return что проверять у этой цели, по приоритету; пусто — его сейчас не бафают («бафы только магам»)
	 */
	static int[] singles(Player buffer, Player member, boolean caster, int[] table)
	{
		if (!loaded())
		{
			return table;
		}
		final Mood mood = mood(buffer);
		if (!PhantomBuffPlan.suits(mood.only, caster, false))
		{
			return new int[0];
		}
		final long now = System.currentTimeMillis();
		final boolean all = full(buffer);
		if (!all && mood.wishes.isEmpty())
		{
			return table;
		}
		final boolean shield = shield(member);
		final boolean boss = all && boss(buffer, now);
		final List<Integer> ids = new ArrayList<>();
		for (int id : table)
		{
			ids.add(id);
		}
		for (Entry entry : entries().values())
		{
			final boolean wished = wished(mood, entry.id(), now);
			if (wished && ids.remove((Integer) entry.id()))
			{
				ids.add(0, entry.id());
				continue;
			}
			if (ids.contains(entry.id()) || (!wished && (!all || !PhantomBuffPlan.suits(entry.aim(), caster, shield) || (entry.when() == When.HURT) || ((entry.when() == When.BOSS) && !boss))))
			{
				continue;
			}
			final Skill skill = buffer.getKnownSkill(entry.id());
			if ((skill == null) || (reach(skill) != null) || !PhantomSupport.hasSkillSupply(buffer, skill) || (!wished && kit(member, entry, skill, true)) || ((info(member, skill) == null) && !PhantomCompat.buffSlotFree(member, false, member.getBuffCount(), member.getDanceCount())))
			{
				continue;
			}
			ids.add(wished ? 0 : ids.size(), entry.id());
		}
		return ids.stream().mapToInt(Integer::intValue).toArray();
	}

	/** Бафер знает более сильный баф, который закрыл бы слот этого, и цели он тоже полезен. */
	static boolean outclassed(Player buffer, Player member, int skillId)
	{
		return full(buffer) && (stronger(buffer, member, skillId) != 0);
	}

	/** Какой сильный баф он даст вместо этого простого; 0 — простой не закрыт. */
	static int stronger(Player buffer, Player member, int skillId)
	{
		final Skill plain = buffer.getKnownSkill(skillId);
		if (loaded() && (plain != null))
		{
			for (Entry entry : _strong)
			{
				if (entry.closes().contains(plain.getAbnormalType().name()) && (buffer.getKnownSkill(entry.id()) != null) && PhantomBuffPlan.suits(entry.aim(), PhantomHunterOutfit.caster(member), shield(member)))
				{
					return entry.id();
				}
			}
		}
		return 0;
	}

	/** Слот типа закрыт более сильным бафом, который уже висит: простой поверх не ляжет. */
	static boolean blocked(Player member, AbnormalType type)
	{
		entries();
		for (AbnormalType strong : _closers.getOrDefault(type.name(), Set.of()))
		{
			if (PhantomCompat.buffByAbnormal(member, strong) != null)
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Песни, танцы, чанты ----------

	/**
	 * Один групповой баф, если он сейчас нужен.
	 * @param phantom бафер: напарник, охотник в чужой пати, лидер или одиночка
	 * @return начал каст, встаёт или идёт к отставшим
	 */
	static boolean act(Player phantom, long now)
	{
		if (!loaded() || phantom.isDead() || phantom.isCastingNow() || X10World.inPveEvent(phantom) || !knows(phantom) || PhantomFarLife.getInstance().isFar(phantom))
		{
			return false;
		}
		final Mood mood = mood(phantom);
		if (now < mood.nextAt)
		{
			return false;
		}

		final List<Player> others = mates(phantom);
		boolean fight = phantom.isInCombat();
		int low = hp(phantom) < 50 ? 1 : 0;
		for (Player member : others)
		{
			fight |= member.isInCombat() && (phantom.calculateDistance2D(member) <= FIGHT_RANGE);
			low += hp(member) < 50 ? 1 : 0;
		}
		final boolean boss = boss(phantom, now);
		final boolean asked = now < mood.refreshUntil;
		mood.wishes.values().removeIf(until -> until < now);
		if ((mood.waitSince != 0) && ((now - mood.waitSince) > WAIT_TIME))
		{
			mood.waitSince = 0;
			mood.noWaitUntil = now + NO_WAIT_TIME;
		}

		// Бой кончился: сбитое ударами — не повод ждать.
		if (mood.fought && !fight)
		{
			mood.attempts.clear();
		}
		mood.fought = fight;

		final List<Buff> known = known(phantom, others, mood, boss, now);
		final Scene scene = new Scene(fight, fight && (boss || (low > 1)), boss, asked, now < mood.noWaitUntil, (phantom.getCurrentMp() * 100) / Math.max(1, phantom.getMaxMp()), (int) phantom.getCurrentMp(), (int) phantom.getMaxMp(), mood.only, Set.copyOf(mood.wishes.keySet()));
		final Member self = member(phantom, phantom, known, mood, asked);
		final List<Member> members = new ArrayList<>();
		for (Player other : others)
		{
			members.add(member(phantom, other, known, mood, asked));
		}
		for (Buff buff : known)
		{
			// Встал — прежние неудачи не в счёт.
			if (buff.mine() && self.covered().contains(buff.id()))
			{
				mood.attempts.remove(buff.id());
			}
		}

		final int songs = PhantomClassCards.songs(phantom, asked, boss || (fight && (low > 0)), scene.mp());
		final Step step = PhantomBuffPlan.next(known, self, members, scene, songs);
		if (step.what() == Do.WAIT)
		{
			if ((mood.waitSince == 0) || ((now - mood.waitedAt) > SETTLE))
			{
				mood.waitSince = now;
			}
			mood.waitedAt = now;
			return approach(phantom, others, step.far());
		}
		if (step.what() == Do.NOTHING)
		{
			if (asked)
			{
				mood.refreshUntil = 0;
			}
			return false;
		}

		mood.waitSince = 0;
		final Skill skill = phantom.getKnownSkill(step.buff());
		if (!scene.wishes().contains(step.buff()) && harmsClan(phantom, skill))
		{
			mood.held.put(skill.getId(), now + HOLD_TIME);
			return false;
		}
		final Boolean started = PhantomSupport.castAround(phantom, skill, now);
		if (started == null)
		{
			return true;
		}
		final long[] attempt = mood.attempts.computeIfAbsent(skill.getId(), id -> new long[2]);
		attempt[0]++;
		attempt[1] = now + (fight ? Math.min(FIGHT_SETTLE, SETTLE * attempt[0]) : attempt[0] >= 3 ? GIVE_UP : SETTLE);
		if (started)
		{
			mood.refreshed.add(skill.getId());
			mood.castType = skill.getAbnormalType().name();
			mood.castUntil = now + CAST_TIME;
			mood.nextAt = now + (scene.fight() && !scene.hard() && !asked ? FIGHT_GAP : 0);
		}
		return started;
	}

	private static List<Player> mates(Player phantom)
	{
		final List<Player> result = new ArrayList<>();
		if (phantom.isInParty())
		{
			for (Player member : phantom.getParty().getMembers())
			{
				if ((member != phantom) && member.isOnline() && !member.isDead() && (member.getInstanceId() == phantom.getInstanceId()) && (phantom.calculateDistance2D(member) <= GATHER_RANGE))
				{
					result.add(member);
				}
			}
		}
		return result;
	}

	/** Pa'agrio накрывает и соклановцев вне пати, которых в расчёте нет: у кого-то из них сбил бы долгий баф или вытеснил другой. Зовётся только перед самим кастом. */
	private static boolean harmsClan(Player phantom, Skill skill)
	{
		if ((phantom.getClanId() == 0) || (reach(skill) == Reach.PARTY))
		{
			return false;
		}
		final Entry entry = entries().get(skill.getId());
		for (Player other : World.getVisibleObjectsInRange(phantom, Player.class, skill.getAffectRange()))
		{
			if ((other == phantom) || other.isDead() || (other.getClanId() != phantom.getClanId()) || (phantom.isInParty() && (other.getParty() == phantom.getParty())))
			{
				continue;
			}
			final BuffInfo info = info(other, skill);
			if (loses(phantom, other, entry, skill, info) || ((info == null) && !PhantomCompat.buffSlotFree(other, false, other.getBuffCount(), other.getDanceCount())))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Каст заменил бы ему долгое коротким: чужой баф того же типа или простые, которые сильный снимает. Кому он полезен, тому простых не хватает хоть одного — сильный лучше;
	 * кому нет (Soul воину), тот не должен терять ни одного.
	 */
	private static boolean loses(Player buffer, Player member, Entry entry, Skill skill, BuffInfo info)
	{
		if ((info != null) && (info.getEffector() != buffer) && (info.getTime() > (skill.getAbnormalTime() + lead(skill))))
		{
			return true;
		}
		return (info == null) && kit(member, entry, skill, PhantomBuffPlan.suits(entry.aim(), PhantomHunterOutfit.caster(member), shield(member)));
	}

	/** Простые бафы, которые этот закрыл бы, висят на нём дольше него: все ({@code all}) или хоть один. */
	private static boolean kit(Player member, Entry entry, Skill skill, boolean all)
	{
		if (entry.closes().isEmpty())
		{
			return false;
		}
		for (String type : entry.closes())
		{
			final BuffInfo plain = PhantomCompat.buffByAbnormal(member, AbnormalType.valueOf(type));
			final boolean lasts = (plain != null) && (plain.getTime() > skill.getAbnormalTime());
			if (lasts != all)
			{
				return lasts;
			}
		}
		return all;
	}

	/** Рейд-босс у кого-то из своих в цели: бьют его или вот-вот начнут. Мир не обходит. */
	static boolean boss(Player phantom, long now)
	{
		final Mood mood = mood(phantom);
		if (now >= mood.bossAt)
		{
			mood.bossAt = now + BOSS_CHECK;
			boolean boss = targetsBoss(phantom);
			for (Player member : mates(phantom))
			{
				boss |= targetsBoss(member);
			}
			mood.boss = boss;
		}
		return mood.boss;
	}

	private static boolean targetsBoss(Player player)
	{
		return (player.getTarget() instanceof Monster monster) && monster.isRaid() && !monster.isAlikeDead() && (player.calculateDistance2D(monster) <= GATHER_RANGE);
	}

	private static List<Buff> known(Player phantom, List<Player> others, Mood mood, boolean boss, long now)
	{
		final List<Buff> known = new ArrayList<>();
		for (Entry entry : entries().values())
		{
			final Skill skill = phantom.getKnownSkill(entry.id());
			final Reach reach = skill == null ? null : reach(skill);
			final boolean wished = mood.wishes.containsKey(entry.id());
			if ((reach == null) || ((entry.when() == When.BOSS) && !boss && !wished) || (skill.isDance() && mood.silent && !wished) || !PhantomSupport.hasSkillSupply(phantom, skill) || !skill.checkCondition(phantom, phantom, false))
			{
				continue;
			}
			final long[] attempt = mood.attempts.get(entry.id());
			final String type = skill.getAbnormalType().name();
			final boolean ready = !phantom.isSkillDisabled(skill) && ((attempt == null) || (now >= attempt[1])) && (now >= mood.held.getOrDefault(entry.id(), 0L)) && !castsNow(others, type, now);
			boolean mine = mine(phantom, phantom, skill);
			for (Player other : others)
			{
				mine |= mine(phantom, other, skill);
			}
			known.add(new Buff(entry.id(), skill.isDance(), entry.aim(), entry.when(), entry.guard(), type, skill.getAbnormalLevel(), entry.closes(), reach, skill.getAffectRange(),
				ready ? phantom.getStat().getMpConsume(skill) + phantom.getStat().getMpInitialConsume(skill) : PhantomBuffPlan.NOT_READY, mine));
		}
		return known;
	}

	/** Другой бафер пати уже поёт то же самое. */
	private static boolean castsNow(List<Player> others, String type, long now)
	{
		if (type.equals("NONE"))
		{
			return false;
		}
		for (Player other : others)
		{
			final Mood mood = MOODS.get(other.getObjectId());
			if ((mood != null) && (now < mood.castUntil) && mood.castType.equals(type))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean mine(Player buffer, Player member, Skill skill)
	{
		final BuffInfo info = info(member, skill);
		return (info != null) && (info.getEffector() == buffer) && (info.getSkill().getId() == skill.getId());
	}

	private static Member member(Player phantom, Player member, List<Buff> known, Mood mood, boolean asked)
	{
		final Set<Integer> covered = new HashSet<>();
		final Set<Integer> has = new HashSet<>();
		final Set<Integer> loses = new HashSet<>();
		for (Buff buff : known)
		{
			final Skill skill = phantom.getKnownSkill(buff.id());
			final BuffInfo info = info(member, skill);
			if (loses(phantom, member, entries().get(buff.id()), skill, info))
			{
				loses.add(buff.id());
			}
			if (info != null)
			{
				has.add(buff.id());
				final boolean mine = info.getEffector() == phantom;
				if (mine && asked && !mood.refreshed.contains(buff.id()))
				{
					continue;
				}
			}
			if (covered(member, skill, info, mood.early))
			{
				covered.add(buff.id());
			}
		}
		return new Member(member.getObjectId(), PhantomHunterOutfit.caster(member), shield(member), member != phantom, (phantom.getClanId() != 0) && (member.getClanId() == phantom.getClanId()), member == phantom ? 0 : phantom.calculateDistance3D(member), hp(member), covered, has, loses,
			PhantomCompat.buffSlotFree(member, true, member.getBuffCount(), member.getDanceCount()), PhantomCompat.buffSlotFree(member, false, member.getBuffCount(), member.getDanceCount()));
	}

	private static boolean covered(Player member, Skill skill, BuffInfo info, int early)
	{
		if ((info != null) && ((info.getTime() > Math.max(lead(skill), Math.min(early, skill.getAbnormalTime() / 2))) || (info.getSkill().getAbnormalLevel() > skill.getAbnormalLevel())))
		{
			return true;
		}
		return blocked(member, skill.getAbnormalType());
	}

	private static int lead(Skill skill)
	{
		return skill.isDance() ? LEAD_SONG : Math.min(LEAD_LONG, Math.max(2, skill.getAbnormalTime() / 8));
	}

	private static BuffInfo info(Player member, Skill skill)
	{
		return skill.getAbnormalType() == AbnormalType.NONE ? member.getEffectList().getBuffInfoBySkillId(skill.getId()) : PhantomCompat.buffByAbnormal(member, skill.getAbnormalType());
	}

	/** Половина пати за пределами радиуса — идёт к ближнему из них; отстал один — просто ждёт. Лидера пати догонят сами. */
	private static boolean approach(Player phantom, List<Player> others, List<Integer> far)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		if (((far.size() * 2) < others.size()) || (template == null) || !companions.isCompanion(template) || companions.stays(phantom))
		{
			return false;
		}
		Player nearest = null;
		for (Player member : others)
		{
			if (far.contains(member.getObjectId()) && ((nearest == null) || (phantom.calculateDistance2D(member) < phantom.calculateDistance2D(nearest))))
			{
				nearest = member;
			}
		}
		if (nearest == null)
		{
			return false;
		}
		if (phantom.isSitting())
		{
			phantom.standUp();
			return true;
		}
		if (!phantom.isMoving())
		{
			phantom.setRunning();
			phantom.getAI().setIntentionMoveTo(nearest);
		}
		return true;
	}

	/** Напарнику руда на песни и пророчества даром, как вода и шоты; охотник закупает сам ({@link PhantomSupport#supplyNeeds}). */
	static void supply(Player phantom)
	{
		final PhantomTemplate template = loaded() ? PhantomData.getInstance().getTemplate(phantom.getName()) : null;
		if ((template != null) && !template.isHunter() && (phantom.getInventory().getInventoryItemCount(SPIRIT_ORE, -1) < ORE_LOW) && (oreNeed(phantom) > 0))
		{
			PhantomCompat.addItem(phantom, ItemProcessType.REWARD, SPIRIT_ORE, ORE_STOCK, null);
		}
	}

	// ---------- Просьбы и вопросы ----------

	/** «Бафни»: своё перекидывается заново, отложенное после неудач пробуется снова. */
	static void order(Player phantom, long until)
	{
		if (!loaded())
		{
			return;
		}
		final Mood mood = mood(phantom);
		mood.attempts.clear();
		mood.refreshed.clear();
		mood.nextAt = 0;
		mood.refreshUntil = until;
	}

	/** @param only {@link Aim#MAGE} — бафать только магов, {@link Aim#FIGHTER} — только воинов, {@link Aim#ALL} — как обычно */
	static void only(Player phantom, Aim only)
	{
		mood(phantom).only = only;
	}

	static void early(Player phantom, int seconds)
	{
		mood(phantom).early = seconds;
	}

	/** «Без песен» и обратно. */
	static void silent(Player phantom, boolean silent)
	{
		final Mood mood = mood(phantom);
		mood.silent = silent;
		if (silent)
		{
			mood.wishes.clear();
			mood.refreshUntil = 0;
		}
	}

	static void wish(Player phantom, int skillId, long now)
	{
		final Mood mood = mood(phantom);
		mood.attempts.remove(skillId);
		mood.nextAt = 0;
		mood.wishes.put(skillId, now + WISH_TIME);
	}

	private static boolean wished(Mood mood, int skillId, long now)
	{
		final Long until = mood.wishes.get(skillId);
		return (until != null) && (now < until);
	}

	/** Уже висит и не кончается: просить незачем. */
	static boolean has(Player buffer, Player member, int skillId)
	{
		final Skill skill = buffer.getKnownSkill(skillId);
		return (skill != null) && covered(member, skill, info(member, skill), mood(buffer).early);
	}

	/** Для самопроверки PARTYBUFFS: почему бафер не даёт этот баф. */
	static String why(Player buffer, int skillId, List<Player> all)
	{
		final Skill skill = buffer.getKnownSkill(skillId);
		final Entry entry = entries().get(skillId);
		if ((skill == null) || (entry == null))
		{
			return "unknown";
		}
		final Mood mood = mood(buffer);
		final long now = System.currentTimeMillis();
		final long[] attempt = mood.attempts.get(skillId);
		final StringBuilder sb = new StringBuilder(skill.getName());
		sb.append(": attempts ").append(attempt == null ? 0 : attempt[0]).append(attempt == null ? "" : " next in " + ((attempt[1] - now) / 1000)).append(", held ").append(Math.max(0, (mood.held.getOrDefault(skillId, 0L) - now) / 1000));
		sb.append(", asked ").append(now < mood.refreshUntil).append(", disabled ").append(buffer.isSkillDisabled(skill)).append(", combat ").append(buffer.isInCombat());
		for (Player member : all)
		{
			final BuffInfo info = info(member, skill);
			sb.append("; ").append(member.getName()).append(" suits ").append(PhantomBuffPlan.suits(entry.aim(), PhantomHunterOutfit.caster(member), shield(member))).append(", loses ").append(loses(buffer, member, entry, skill, info)).append(", blocked ").append(blocked(member, skill.getAbnormalType()));
			for (String type : entry.closes())
			{
				final BuffInfo plain = PhantomCompat.buffByAbnormal(member, AbnormalType.valueOf(type));
				sb.append(", ").append(type).append(' ').append(plain == null ? "-" : plain.getSkill().getName() + " " + plain.getTime() + " s");
			}
		}
		return sb.toString();
	}

	/** Добавит ли бафер этому человеку хоть одну песню или чант. */
	static boolean canHelp(Player buffer, Player member)
	{
		for (Entry entry : entries().values())
		{
			final Skill skill = buffer.getKnownSkill(entry.id());
			final Reach reach = skill == null ? null : reach(skill);
			if ((reach != null) && (entry.when() == When.ALWAYS) && ((reach != Reach.CLAN) || ((buffer.getClanId() != 0) && (buffer.getClanId() == member.getClanId()))) && PhantomBuffPlan.suits(entry.aim(), PhantomHunterOutfit.caster(member), shield(member)) && !has(buffer, member, entry.id()) && !kit(member, entry, skill, true))
			{
				return true;
			}
		}
		return false;
	}

	/** Песни и чанты на нём от этого бафера. */
	static List<BuffInfo> givenBy(Player buffer, Player member)
	{
		final List<BuffInfo> result = new ArrayList<>();
		for (Entry entry : entries().values())
		{
			final Skill skill = buffer.getKnownSkill(entry.id());
			if ((skill != null) && (reach(skill) != null) && mine(buffer, member, skill))
			{
				result.add(info(member, skill));
			}
		}
		return result;
	}

	/** Самопроверка PARTYBUFFS: что должно лечь по просьбе «бафни» посреди боя — чанты все, песен не больше {@code songs}. */
	static List<Integer> expected(Player buffer, List<Player> all, int songs)
	{
		final Mood mood = new Mood();
		final List<Buff> known = known(buffer, all, mood, false, System.currentTimeMillis());
		final List<Member> members = new ArrayList<>();
		for (Player player : all)
		{
			if (player != buffer)
			{
				members.add(member(buffer, player, known, mood, false));
			}
		}
		members.add(member(buffer, buffer, known, mood, false));
		final List<Integer> result = new ArrayList<>();
		for (Buff buff : PhantomBuffPlan.order(known, members, new Scene(true, false, false, true, true, 100, 0, 0, Aim.ALL, Set.of())))
		{
			if ((buff.when() == When.ALWAYS) && (!buff.song() || (--songs >= 0)))
			{
				result.add(buff.id());
			}
		}
		return result;
	}

	// ---------- Общее ----------

	static void resetOrders(Player phantom)
	{
		final Mood mood = MOODS.get(phantom.getObjectId());
		if (mood != null)
		{
			clearOrders(mood);
		}
	}

	private static void clearOrders(Mood mood)
	{
		mood.only = Aim.ALL;
		mood.silent = false;
		mood.wishes.clear();
		mood.refreshUntil = 0;
		mood.refreshed.clear();
	}

	private static Mood mood(Player phantom)
	{
		final Mood mood = MOODS.computeIfAbsent(phantom.getObjectId(), id -> new Mood());
		if (mood.party != phantom.getParty())
		{
			mood.party = phantom.getParty();
			clearOrders(mood);
		}
		return mood;
	}

	private static double hp(Player player)
	{
		return (player.getCurrentHp() * 100) / Math.max(1, player.getMaxHp());
	}

	private static boolean shield(Player player)
	{
		final Item left = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		return (left != null) && left.isArmor();
	}
}
